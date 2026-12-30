package autoprob.fromgame;

import autoprob.KataBrain;
import autoprob.NodeAnalyzer;
import autoprob.fromgame.GameBacklog.Item;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.go.action.CommentAction;
import autoprob.go.parse.Parser;
import autoprob.validate.Levels;
import autoprob.validate.MoveClassifier;
import autoprob.validate.ProblemIsolator.IsolatedProblem;
import autoprob.validate.StatusJudge;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/** Re-read editorial proposals in isolation. Neither the cut nor the draft queue is updated. */
final class GameReview {
    private final Properties props;
    private final GameBacklog backlog;
    private final Path directory;

    GameReview(Properties props, GameBacklog backlog) {
        this.props = props;
        this.backlog = backlog;
        directory = backlog.directory();
    }

    private static boolean changesTree(JsonObject edit) {
        return edit.has("tenuki") || edit.has("finish") || edit.has("routine");
    }

    static String stem(Item item, JsonObject edit) throws Exception {
        String base = changesTree(edit) ? item.digest() : "";
        String id = GameProcessor.digest(item.finding() + "\n" + base + edit).substring(0, 16);
        return "#" + item.number() + "-" + id;
    }

    static JsonObject json(Path file) throws Exception {
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    void review() throws Exception {
        var edits = json(directory.resolve("edits.json"));
        var folder = Files.createDirectories(directory.resolve("reviewed"));
        int one = Integer.parseInt(props.getProperty("candidate", "0"));
        KataBrain brain = null;
        try {
            for (var entry : edits.entrySet()) {
                int number = Integer.parseInt(entry.getKey());
                if (one != 0 && one != number) continue;
                List<Item> items = backlog.items("ready", number - 1, 1);
                if (items.isEmpty() || items.get(0).number() != number) {
                    // A separately proposed cut may be read while its baseline is still building.
                    if (!Boolean.parseBoolean(props.getProperty("queued", "false"))) continue;
                    items = backlog.items("queued", number - 1, 1);
                    if (items.isEmpty() || items.get(0).number() != number) continue;
                }
                Item item = items.get(0);
                var edit = entry.getValue().getAsJsonObject();
                if (changesTree(edit) && item.tree() == null) continue;
                String name = stem(item, edit);
                Path audit = folder.resolve(name + ".json");
                if (Files.isRegularFile(audit) && !Boolean.parseBoolean(props.getProperty("retry", "false"))) continue;
                if (brain == null || !brain.isAlive()) {
                    if (brain != null) brain.stopKataBrain();
                    brain = CachedBrain.open(props);
                }
                long start = System.nanoTime();
                System.out.println("Reviewing " + name);
                var report = new LinkedHashMap<String, Object>();
                report.put("candidate", number);
                report.put("edit", edit);
                try {
                    String sgf = changesTree(edit) ? editTree(item, edit, brain, report)
                            : revised(item, edit, brain, report);
                    GameProcessor.write(folder.resolve(name + ".sgf"), sgf);
                    report.put("digest", GameProcessor.digest(sgf));
                    report.put("complete", true);
                } catch (IllegalArgumentException ex) {
                    report.put("complete", false);
                    report.put("reason", ex.getMessage());
                    System.out.println("Declined " + name + " " + ex.getMessage());
                } catch (InterruptedException ex) {
                    throw ex;
                } catch (Exception ex) {
                    System.err.println("Retry " + name + " " + ex.getMessage());
                    continue;
                }
                report.put("reviewSeconds", (System.nanoTime() - start) / 1_000_000_000);
                GameProcessor.write(audit, new Gson().toJson(report));
            }
        } finally {
            if (brain != null) brain.stopKataBrain();
        }
    }

    // Only a named opponent reply on a correct line may be removed. Preserve every
    // solver alternative above it and every sibling reply that still needs an answer.
    private String editTree(Item item, JsonObject edit, KataBrain brain, Map<String, Object> report) throws Exception {
        var e = GameProcessor.load(item).cut();
        var setup = edit.deepCopy();
        setup.remove("tenuki");
        setup.remove("finish");
        setup.remove("routine");
        String sgf;
        if (setup.size() == 0) {
            sgf = ComparisonPage.verified(directory.resolve(item.tree()), item.digest(), item);
        } else {
            String stem = stem(item, setup);
            var audit = json(directory.resolve("reviewed/" + stem + ".json"));
            if (!audit.get("complete").getAsBoolean()) throw new IllegalArgumentException("Setup failed validation");
            sgf = ComparisonPage.verified(directory.resolve("reviewed/" + stem + ".sgf"), audit.get("digest").getAsString(), item);
            GameProblems.edit(e, setup.has("take") ? setup.get("take").getAsString() : "",
                    setup.has("put") ? setup.get("put").getAsString() : "");
        }
        var root = new Parser().parse(sgf);
        var solver = Intersection.color2katagoname(e.solver);
        var checks = new LinkedHashMap<String, Object>();
        report.put("passChecks", checks);
        int changed = 0;
        if (edit.has("finish")) {
            var iso = new CutCheck(props, brain).alone(e);
            for (var entry : edit.getAsJsonObject("finish").entrySet()) {
                if (finish(e, root, iso, brain, entry.getKey(), entry.getValue().getAsString(), checks)) changed++;
            }
        }
        if (edit.has("tenuki") || edit.has("routine")) {
            var levels = new Levels(GameFrame.room(props, e), brain, sgf);
            if (levels.stakes() == 0) throw new IllegalArgumentException("No target for pass check");
            if (edit.has("tenuki")) changed += shorten(root, edit, levels, solver, checks);
            if (edit.has("routine")) {
                for (var line : edit.getAsJsonArray("routine")) {
                    if (routine(root, line.getAsString(), levels, checks)) changed++;
                }
            }
        }
        if (changed == 0) throw new IllegalArgumentException("No proposed tree change passed");
        var diff = new Difficulty(props, brain).estimate(root);
        report.put("difficulty", diff);
        root.setXtraTag("DIFF", diff.rank);
        root.setXtraTag("PL", solver);
        return ProblemBuilder.problemSgf(root);
    }

    // The editor can end a line just before a final forced capture. This is
    // distinct from tenuki. The solver would have to answer if play went on.
    private boolean routine(Node root, String line, Levels levels, Map<String, Object> checks) throws Exception {
        Node at = root;
        var path = new ArrayList<String>();
        for (String move : line.strip().split("\\s+")) {
            path.add(Intersection.color2katagoname(at.getToMove()) + " " + move);
            at = at.getChildWithMove(Intersection.gtp2point(move));
            if (at == null) throw new IllegalArgumentException("Missing continuation " + line);
        }
        if (path.size() < 5 || path.size() % 2 == 0 || at.result != Intersection.RIGHT
                || !at.babies.isEmpty() || at.mom.babies.size() != 1 || at.mom.mom.babies.size() != 1) {
            throw new IllegalArgumentException("Expected a single final exchange on a correct line");
        }
        var capture = at.mom.findMove();
        if (at.board.board[capture.x][capture.y].stone != Intersection.EMPTY) {
            throw new IllegalArgumentException("The last move does not capture the reply");
        }
        for (int i : new int[]{path.size() - 3, path.size() - 1}) {
            var level = levels.level(path.subList(0, i), path.get(i)).level;
            checks.put(String.join(" ", path.subList(0, i + 1)), level.name());
            if (level != MoveClassifier.Level.CLEAN) return false;
        }
        Node endpoint = at.mom.mom;
        endpoint.removeChildNode(at.mom);
        endpoint.result = Intersection.RIGHT;
        return true;
    }

    private int shorten(Node root, JsonObject edit, Levels levels, String solver, Map<String, Object> checks) throws Exception {
        int removed = 0;
        for (var line : edit.getAsJsonArray("tenuki")) {
            var path = new ArrayList<String>();
            Node at = root;
            for (String move : line.getAsString().strip().split("\\s+")) {
                path.add(Intersection.color2katagoname(at.getToMove()) + " " + move);
                at = at.getChildWithMove(Intersection.gtp2point(move));
                if (at == null) throw new IllegalArgumentException("Missing branch " + path);
            }
            if (path.isEmpty() || path.size() % 2 != 0 || !at.searchForTheTruth()) {
                throw new IllegalArgumentException("Expected a reply on a correct line " + path);
            }
            var verdict = levels.level(path, solver + " pass");
            checks.put(line.getAsString(), verdict.level.name());
            if (verdict.level != MoveClassifier.Level.CLEAN) continue;
            Node parent = at.mom;
            parent.removeChildNode(at);
            if (parent.babies.isEmpty()) parent.result = Intersection.RIGHT;
            if (!parent.searchForTheTruth()) throw new IllegalArgumentException("No correct continuation left");
            removed++;
        }
        return removed;
    }

    // A move outside the extracted pocket may still be the vital reply. Read
    // the actual pass and any named reply before explaining an unanswered try.
    private boolean finish(Extraction e, Node root, IsolatedProblem iso, KataBrain brain,
                           String move, String reply, Map<String, Object> checks) throws Exception {
        String[] path = move.strip().split("\\s+");
        if (path.length % 2 == 0) throw new IllegalArgumentException("Expected a solver move " + move);
        Node leaf = root, attempt = iso.problem, first = null;
        try {
            for (String name : path) {
                var point = Intersection.gtp2point(name);
                leaf = leaf.getChildWithMove(point);
                if (leaf == null || !attempt.legalMove(point)) {
                    throw new IllegalArgumentException("Missing or illegal continuation " + move);
                }
                attempt = attempt.addBasicMove(point.x, point.y);
                if (first == null) first = attempt;
            }
            if (leaf.searchForTheTruth() || !leaf.babies.isEmpty() || (leaf.comment != null && !leaf.comment.isBlank())) {
                throw new IllegalArgumentException("Expected an unanswered wrong move " + move);
            }
            double pass = share(e, iso, brain, attempt.addBasicMove(19, 19));
            checks.put(move + " pass", pass);
            if ("gote".equals(reply)) {
                if (pass > .1 || share(e, iso, brain, attempt) > .1) return false;
                leaf.addAct(new CommentAction(e.kills() ? "alive in gote" : "dead in gote"));
            } else {
                var answer = Intersection.gtp2point(reply);
                if (answer.x == 19 || !leaf.legalMove(answer) || !attempt.legalMove(answer)) {
                    throw new IllegalArgumentException("Illegal reply " + reply);
                }
                double answered = share(e, iso, brain, attempt.addBasicMove(answer.x, answer.y));
                checks.put(move + " " + reply, answered);
                if (pass < .9 || answered > .1) return false;
                leaf.addBasicMove(answer.x, answer.y);
            }
            return true;
        } finally {
            if (first != null) iso.problem.removeChildNode(first);
        }
    }

    private double share(Extraction e, IsolatedProblem iso, KataBrain brain, Node position) throws Exception {
        var read = new NodeAnalyzer(props).analyzeNode(brain, position, 4000, 2.1, true, iso.filledStones);
        if (read.isError()) throw new IllegalStateException("Pass check failed " + read.error);
        double got = 0, total = 0;
        for (var p : e.stakes) {
            int i = p.x + 19 * p.y;
            double base = iso.passKar.ownership.get(i);
            got += read.ownership.get(i) - base;
            total += iso.solvedKar.ownership.get(i) - base;
        }
        if (Math.abs(total) < e.stakes.size() || !Double.isFinite(got / total)) {
            throw new IllegalArgumentException("Unclear target for reply check");
        }
        return got / total;
    }

    private String revised(Item item, JsonObject edit, KataBrain brain, Map<String, Object> report) throws Exception {
        var saved = GameProcessor.load(item);
        var e = saved.cut();
        var finding = item.finding();
        var p = new Properties();
        p.putAll(props);
        if (finding.has("found") && finding.get("found").getAsBoolean()) {
            p.setProperty("fromgame.at", finding.get("first").getAsString().split(" ")[0]);
        }
        var expected = new HashSet<String>();
        for (var row : finding.getAsJsonArray("levels")) {
            var level = row.getAsJsonObject();
            if ("CLEAN".equals(level.get("level").getAsString())) expected.add(level.get("move").getAsString());
        }
        int attacker = e.attacker();
        var originalTarget = List.copyOf(e.stakes);
        var stakes = new HashSet<>(e.stakes);
        // Ordinary edits must retain every stone at stake. A tail may include
        // stones of the target. Require the editor to identify exactly which
        // ones go before comparing the retained fight on both boards.
        if (edit.has("trim")) {
            for (String name : edit.get("trim").getAsString().split(",")) {
                var at = Intersection.gtp2point(name.strip());
                if (!stakes.remove(at) || e.stone(at.x, at.y) == attacker) {
                    throw new IllegalArgumentException("Not a target stone: " + name);
                }
            }
            if (stakes.stream().noneMatch(at -> e.stone(at.x, at.y) != attacker)) {
                throw new IllegalArgumentException("Cannot remove the whole target");
            }
            report.put("retained", EnclosedCut.names(e.stakes.stream().filter(stakes::contains).toList()));
        }
        if (!GameProblems.edit(e, edit.has("take") ? edit.get("take").getAsString() : "",
                edit.has("put") ? edit.get("put").getAsString() : "") || expected.isEmpty()
                || e.attacker() != attacker || !stakes.equals(Set.copyOf(e.stakes))) {
            throw new IllegalArgumentException("Missing edit or changed target");
        }
        var engine = new Engine(brain);
        var a = new GameAnalyzer(p, engine).assess(saved.game(), item.turn());
        if (edit.has("focusTarget") && edit.get("focusTarget").getAsBoolean()) {
            // A new full-board assessment can pick a different fight. Read
            // both colors around the saved stones, with the same game history,
            // distance and visit settings. No move is prescribed.
            report.put("initialFocus", a.local == null ? "none" : a.local.best);
            a.local = LocalRead.read(p, engine, a, originalTarget);
        }
        if (a.local == null) throw new IllegalArgumentException("Could not recover the fight");
        e.from = a;
        e.local = a.local;
        var check = new CutCheck(p, brain);
        var result = check.check(e, expected.size());
        report.put("cut", result.describe());
        if ((!result.same && !"simpler".equals(result.verdict)) || !result.plain
                || !result.partial.isEmpty() || !expected.equals(Set.copyOf(result.working))
                || !stakes.equals(Set.copyOf(result.stakesOwn))) {
            throw new IllegalArgumentException("Changed target, answers, ko or partial result");
        }
        List<List<String>> lines = new ArrayList<>();
        var partial = check.deeper(e, result, lines);
        if (!partial.isEmpty()) {
            report.put("partial", partial);
            if (edit.has("trim") || !edit.has("compareReplies") || !edit.get("compareReplies").getAsBoolean()) {
                throw new IllegalArgumentException("A third move saves most of the group");
            }
            compareReplies(item, brain, check, result.own, lines, report);
        }
        var site = check.twins(e, result);
        if (site != null) report.put("site", site.rows(5));
        if (site == null || !site.asked || !site.notes.isEmpty() || !site.firsts.containsAll(expected)) {
            throw new IllegalStateException("Incomplete duplicate check");
        }
        if (!site.twins.isEmpty()) throw new IllegalArgumentException("Possible duplicate");
        check.levels(e, result);
        if (!expected.equals(Set.copyOf(result.clean))) throw new IllegalArgumentException("Changed clean solution");
        var builder = new ProblemBuilder(p, brain);
        builder.firstLevels(result.levels);
        var built = builder.build(saved.game(), item.turn(), e, "enclosed", "thorough", true, true);
        String reason = GameProcessor.incomplete(built, result.clean);
        report.putAll(GameProcessor.report(item, builder, built, site, reason));
        if (reason != null) throw new IllegalArgumentException(reason);
        return built.sgf;
    }

    // A correct first move can be followed by a mistake that loses one
    // chain while saving another. For an explicitly requested wall-only
    // comparison, require a clear failure losing exactly the same stones
    // before and after the edit. Never exempt partial first moves.
    private void compareReplies(Item item, KataBrain brain, CutCheck check, IsolatedProblem after,
                                List<List<String>> lines, Map<String, Object> report) throws Exception {
        var original = GameProcessor.load(item).cut();
        var before = check.alone(original);
        var readings = new LinkedHashMap<String, Object>();
        report.put("thirdMoves", readings);
        for (var line : lines) {
            var a = lostStones(original, before, line, brain);
            var b = lostStones(original, after, line, brain);
            readings.put(String.join(" ", line), Map.of("original", a, "edited", b));
            if (a.isEmpty() || !a.equals(b)) {
                throw new IllegalArgumentException("Different or unclear result after " + String.join(" ", line));
            }
        }
    }

    private List<String> lostStones(Extraction original, IsolatedProblem iso, List<String> line,
                                    KataBrain brain) throws Exception {
        Node n = iso.problem, first = null;
        try {
            for (String name : line) {
                var move = Intersection.gtp2point(name);
                if (!n.legalMove(move)) return List.of();
                n = n.addBasicMove(move.x, move.y);
                if (first == null) first = n;
            }
            var read = new NodeAnalyzer(props).analyzeNode(brain, n, 4000, 2.1, true, iso.filledStones);
            if (read.isError()) throw new IllegalStateException("Reply analysis failed " + read.error);
            var judge = new StatusJudge(iso, Integer.parseInt(props.getProperty("redo.status_stones", "2")));
            if (judge.status(n, read) != StatusJudge.Status.FAIL) return List.of();
            int sign = original.solver == Intersection.BLACK ? 1 : -1;
            var lost = new ArrayList<String>();
            for (var p : original.stakes) {
                double share = sign * read.ownership.get(p.x + 19 * p.y);
                if (!Double.isFinite(share) || Math.abs(share) < 0.7) return List.of();
                if (share < 0) lost.add(Engine.gtp(p));
            }
            return lost;
        } finally {
            if (first != null) iso.problem.removeChildNode(first);
        }
    }
}
