package autoprob.fromgame;

import autoprob.KataBrain;
import autoprob.api.ProblemDraft;
import autoprob.fromgame.GameBacklog.Item;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.go.parse.Parser;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;

import java.awt.Point;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/** Consume the saved cuts without a chat session or a second pass through the games. */
final class GameProcessor {
    private final Properties props;
    private final GameBacklog backlog;
    private final GameDrafts drafts;
    private final int limit;
    private final boolean submit;
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().create();
    private int attempted, cursor;
    private boolean withDrafts;

    GameProcessor(Properties props, GameBacklog backlog, int limit, boolean submit) throws IOException {
        this.props = props;
        this.backlog = backlog;
        this.limit = limit;
        this.submit = submit;
        // Keep editor credentials out of the scanner, engine and stored findings.
        var editor = new Properties();
        if (submit) {
            String file = props.getProperty("fromgame.draft_config", "");
            if (file.isBlank()) editor.putAll(props);
            else try (var input = Files.newInputStream(Path.of(file))) {
                editor.load(input);
            }
            if (editor.getProperty("apikey", "").isBlank() || !editor.getProperty("baseurl", "").endsWith("/")
                    || !"api/v2/problem-drafts".equals(editor.getProperty("api.problem.drafts"))) {
                throw new IllegalArgumentException("Configure baseurl with trailing slash, apikey and api.problem.drafts=api/v2/problem-drafts");
            }
            editor.setProperty("debug", "false");
            editor.setProperty("curl", "false");
            editor.setProperty("api.debug", "false");
        }
        drafts = new GameDrafts(editor);
    }

    boolean full() { return limit > 0 && attempted >= limit; }
    int remaining() { return limit == 0 ? 0 : limit - attempted; }

    // A batch sees the backlog at the time it starts. Failed items are left in
    // their current stage for the next invocation, never retried in a tight loop.
    void drain(String stage) throws Exception {
        withDrafts = !stage.equals("build");
        if (withDrafts) {
            if (!submit) System.out.println("Draft preview only. No submissions.");
            for (Item item : backlog.items("ready", 0, remaining())) {
                attempted++;
                draft(item);
            }
        }
        if (stage.equals("draft") || full()) return;
        List<Item> items = backlog.items("queued", 0, remaining());
        if (items.isEmpty()) return;
        KataBrain brain = CachedBrain.open(props);
        try {
            for (Item item : items) {
                if (!brain.isAlive()) {
                    brain.stopKataBrain();
                    brain = CachedBrain.open(props);
                }
                process(item, brain);
            }
        } finally {
            brain.stopKataBrain();
        }
    }

    // In combined mode the scanner lends its engine between games.
    void buildNew(KataBrain brain) throws Exception {
        if (full()) return;
        for (Item item : backlog.items("queued", cursor, remaining())) process(item, brain);
    }

    private void process(Item item, KataBrain brain) throws Exception {
        attempted++;
        cursor = item.number();
        System.out.println("Building #" + item.number() + " " + item.source());
        Item ready;
        try {
            ready = build(item, brain);
        } catch (IllegalArgumentException ex) {
            backlog.note(item, "held", ex.getMessage());
            return;
        } catch (SQLException | InterruptedException ex) {
            throw ex;
        } catch (Exception ex) {
            backlog.note(item, "queued", "Build failed: " + ex.getMessage());
            return;
        }
        if (ready != null && withDrafts) draft(ready);
    }

    private Item build(Item item, KataBrain brain) throws Exception {
        JsonObject finding = item.finding();
        SavedCut saved = load(item);
        GameRecord game = saved.game();
        Extraction e = saved.cut();
        if (!finding.has("levels")) throw new IllegalArgumentException("Search record lacks ko checks");
        List<Map<String, Object>> levels = gson.fromJson(finding.get("levels"), new TypeToken<List<Map<String, Object>>>() {}.getType());
        List<String> answers = new ArrayList<>();
        for (var row : levels) if ("CLEAN".equals(row.get("level"))) answers.add((String) row.get("move"));
        if (answers.isEmpty() || answers.size() > Integer.parseInt(props.getProperty("fromgame.search_max_answers", "2"))) {
            throw new IllegalArgumentException("Check the clean first moves " + answers);
        }
        // Repeat the site comparison, since a position can spend months in the queue.
        SiteTwins.Result site = new CutCheck(props, brain).twins(e, null, answers);
        if (!site.twins.isEmpty()) {
            backlog.note(item, "skipped", site.said());
            return null;
        }
        if (!site.asked || !site.notes.isEmpty() || !site.firsts.containsAll(answers)) {
            backlog.note(item, "queued", "Duplicate check incomplete. " + String.join(" ", site.notes));
            return null;
        }

        var builder = new ProblemBuilder(props, brain);
        builder.firstLevels(levels);
        var b = builder.build(game, item.turn(), e, "enclosed", "thorough", true, true);
        String reason = incomplete(b, answers);
        Map<String, Object> report = report(item, builder, b, site, reason);
        String source = finding.get(finding.has("originalProblem") ? "originalProblem" : "problem").getAsString();
        String stem = "#" + item.number() + "-" + Path.of(source).getFileName()
                .toString().replaceFirst("(?i)\\.sgf$", "") + "-auto";
        Path folder = backlog.directory().resolve(reason == null ? "trees" : "held");
        Files.createDirectories(folder);
        Path tree = folder.resolve(stem + ".sgf");
        if (b.sgf != null) write(tree, b.sgf);
        write(folder.resolve(stem + ".json"), gson.toJson(report));
        if (reason != null) {
            backlog.note(item, "held", reason);
            return null;
        }
        ProblemDraft draft = drafts.read(tree);
        if (!item.source().equals(draft.sourceId) || draft.rating == null) {
            throw new IllegalArgumentException("Source or estimated difficulty missing from the final SGF");
        }
        return backlog.built(item, tree, digest(draft.sgf), b.diff.rank);
    }

    static Map<String, Object> report(Item item, ProblemBuilder builder, ProblemBuilder.Built b,
                                      SiteTwins.Result site, String reason) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("candidate", item.number());
        report.put("complete", reason == null);
        report.put("reason", reason);
        report.put("levels", builder.firstLevels());
        report.put("site", site.rows(3));
        report.put("rightLines", b.rightLines);
        report.put("wrongMoves", b.wrongMoves);
        report.put("difficulty", b.diff);
        report.put("notes", b.notes);
        report.put("open", b.open);
        report.put("doubts", b.doubts);
        report.put("check", b.check);
        report.put("tree", b.tree);
        report.put("seconds", b.seconds);
        return report;
    }

    // Revisit one queued cut as it was saved. A fresh extraction can have
    // a different pocket even at the same move, so only borrow the reading
    // of the whole game and its living stones.
    void simplify(int number) throws Exception {
        if (number < 1) throw new IllegalArgumentException("Give a queued candidate number with candidate=<number>");
        List<Item> items = backlog.items("queued", number - 1, 1);
        if (items.isEmpty() || items.get(0).number() != number) throw new IllegalArgumentException("Not queued: #" + number);
        Item item = items.get(0);
        SavedCut saved = load(item);
        Extraction e = saved.cut();
        var finding = item.finding().deepCopy();
        if (finding.has("found") && finding.get("found").getAsBoolean()) {
            props.setProperty("fromgame.at", finding.get("first").getAsString().split(" ")[0]);
        }
        KataBrain brain = CachedBrain.open(props);
        try {
            Assessment a = new GameAnalyzer(props, new Engine(brain)).assess(saved.game(), item.turn());
            if (a.local == null) throw new IllegalStateException("Could not identify the fight in the game");
            Extraction original = new EnclosedCut(props).cut(a, a.local);
            e.from = a;
            e.local = a.local;
            for (int x = 0; x < 19; x++) System.arraycopy(original.living[x], 0, e.living[x], 0, 19);
            EnclosedCut.picture(e);
            int before = e.stones();
            List<Point> stakes = List.copyOf(e.stakes);
            var check = new CutCheck(props, brain);
            var first = check.check(e);
            if ((!first.same && !"simpler".equals(first.verdict)) || !first.plain || !first.partial.isEmpty()) {
                System.out.println(first.describe());
                System.out.println("Original no longer checks. Left #" + number + " unchanged.");
                return;
            }
            var result = check.simpler(e, first, first.working.size());
            System.out.println(result.describe());
            if (before <= e.stones() || !stakes.equals(e.stakes)) {
                System.out.println("No smaller equivalent setup. Left #" + number + " unchanged.");
                return;
            }
            if (Boolean.parseBoolean(props.getProperty("fromgame.search_deep_partial", "false")) && !check.deeper(e, result).isEmpty()) {
                System.out.println("A line still saves most of the group. Left #" + number + " unchanged.");
                return;
            }
            var site = check.twins(e, result);
            if (site == null || !site.asked || !site.twins.isEmpty() || !site.notes.isEmpty() || !site.firsts.containsAll(result.working)) {
                System.out.println("Duplicate or incomplete site check. Left #" + number + " unchanged.");
                return;
            }
            System.out.println(site.said());
            check.levels(e, result);
            System.out.println(result.leveled());
            Set<String> expected = new HashSet<>();
            for (JsonElement move : finding.getAsJsonArray("answers")) expected.add(move.getAsString());
            if (result.clean.isEmpty() || !expected.equals(new HashSet<>(result.clean)) || result.clean.size() != result.working.size()) {
                System.out.println("The clean answers changed. Left #" + number + " unchanged.");
                return;
            }
            String sgf = ProblemBuilder.bare(saved.game(), item.turn(), e);
            Path folder = backlog.directory().resolve("cuts");
            Files.createDirectories(folder);
            Path cut = folder.resolve("#" + number + "-compact-" + digest(sgf).substring(0, 12) + ".sgf");
            if (!finding.has("originalProblem")) finding.add("originalProblem", finding.get("problem"));
            finding.addProperty("problem", cut.toString());
            finding.addProperty("sgf", sgf);
            finding.addProperty("stonesBefore", before);
            finding.addProperty("stones", e.stones());
            finding.addProperty("verdict", result.verdict);
            finding.add("site", gson.toJsonTree(site.rows(3)));
            finding.add("notes", gson.toJsonTree(result.notes));
            finding.add("levels", gson.toJsonTree(result.levels));
            finding.add("answers", gson.toJsonTree(result.clean));
            Map<String, Object> geometry = new LinkedHashMap<>();
            GameSearch.geometry(e, geometry);
            finding.remove("turned");
            geometry.forEach((key, value) -> finding.add(key, gson.toJsonTree(value)));
            write(cut, sgf);
            load(new Item(number, item.file(), item.turn(), finding, null, null, null, null));
            backlog.simplified(item, finding);
            System.out.println("#" + number + " stays queued. " + before + " stones to " + e.stones() + " in " + cut);
        } finally {
            brain.stopKataBrain();
        }
    }

    // The SGF is the final cut after tidy and simplify. Its extra stones must
    // stay off the game's original board used for the human move probabilities.
    record SavedCut(GameRecord game, Extraction cut) {}

    static SavedCut load(Item item) throws Exception {
        var finding = item.finding();
        if (!finding.has("inside") || !finding.has("stakePoints")) {
            throw new IllegalArgumentException("Search record lacks the exact pocket or stakes");
        }
        GameRecord game = GameRecord.load(Path.of(finding.get("game").getAsString()).toFile());
        int turn = item.turn();
        if (turn < 0 || turn >= game.turns()) throw new IllegalArgumentException("Missing game position");
        var e = new Extraction(game.at(turn).board, game.toMove(turn));
        e.enclosed = true;
        Node cut = new Parser().parse(Files.readString(Path.of(finding.get("problem").getAsString())));
        if (!item.source().equals("autoprob:" + cut.getXtra("SO")) || !cut.babies.isEmpty()
                || e.solver != cut.getToMove()) {
            throw new IllegalArgumentException("Cut and game do not agree");
        }
        for (JsonElement pt : finding.getAsJsonArray("inside")) {
            Point p = Intersection.gtp2point(pt.getAsString());
            e.inside[p.x][p.y] = true;
        }
        List<String> turned = finding.has("turned") ? List.of(finding.get("turned").getAsString().split(" ")) : List.of();
        for (int x = 0; x < 19; x++) for (int y = 0; y < 19; y++) {
            int stone = cut.board.board[x][y].stone;
            e.region[x][y] = e.inside[x][y] || stone != Intersection.EMPTY;
            if (stone == Intersection.EMPTY) continue;
            if (stone == e.board.board[x][y].stone) e.shown[x][y] = true;
            else {
                Point p = new Point(x, y);
                e.added.board[x][y].stone = stone;
                if (turned.contains(Engine.gtp(p))) e.turned.add(p);
                else e.patches.add(p);
            }
        }
        for (JsonElement pt : finding.getAsJsonArray("stakePoints")) e.stakes.add(Intersection.gtp2point(pt.getAsString()));
        if (e.empty() || e.kills() != "kill".equals(finding.get("solver").getAsString())
                || !ProblemBuilder.bare(game, turn, e).equals(finding.get("sgf").getAsString())) {
            throw new IllegalArgumentException("Saved cut changed since scanning");
        }
        return new SavedCut(game, e);
    }

    static String incomplete(ProblemBuilder.Built b, List<String> answers) {
        if (b.stopped || !b.complete || !b.open.isEmpty() || !b.doubts.isEmpty()) return "Unresolved tree audit";
        if (b.cutShort != 0 || b.omitted != 0) return "Truncated or unplayable variations";
        if (b.rightLines == 0 || b.sgf == null || b.diff == null) return "Missing solution or difficulty";
        Set<String> right = new HashSet<>();
        for (Node child : b.iso.problem.babies) if (child.searchForTheTruth()) {
            Point p = child.findMove();
            right.add(Intersection.toGTPloc(p.x, p.y, 19));
        }
        if (!right.equals(new HashSet<>(answers))) return "First moves changed since scanning";
        if (b.check.size() != b.iso.problem.babies.size()
                || b.check.stream().anyMatch(row -> !Boolean.TRUE.equals(row.get("agrees")))) {
            return "Unconfirmed first moves on the game board";
        }
        return null;
    }

    private void draft(Item item) throws Exception {
        Path tree = backlog.directory().resolve(item.tree()).normalize();
        try {
            if (!tree.getParent().equals(backlog.directory().resolve("trees"))) throw new IllegalArgumentException("Unexpected tree path");
            ProblemDraft draft = drafts.read(tree);
            if (!item.source().equals(draft.sourceId) || !digest(draft.sgf).equals(item.digest())) {
                throw new IllegalArgumentException("Tree changed after automatic checks");
            }
            if (submit) backlog.submitted(item, drafts.send(tree, draft));
        } catch (IllegalArgumentException | GameDrafts.Rejected ex) {
            backlog.note(item, "held", ex.getMessage());
        } catch (SQLException | InterruptedException ex) {
            throw ex;
        } catch (Exception ex) {
            backlog.note(item, "ready", "Submission failed: " + ex.getMessage());
        }
    }

    static String digest(String sgf) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sgf.getBytes(StandardCharsets.UTF_8)));
    }

    static void write(Path path, String text) throws IOException {
        Path tmp = Files.createTempFile(path.getParent(), "building-", ".tmp");
        try {
            Files.writeString(tmp, text);
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
