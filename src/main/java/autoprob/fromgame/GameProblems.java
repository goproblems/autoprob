package autoprob.fromgame;

import java.io.File;
import java.util.Properties;

import autoprob.KataBrain;
import autoprob.validate.CandidateFeatures;
import autoprob.validate.DecisionRecord;
import autoprob.validate.MovePath;

// the commands that make problems from games:
//   cmd=game-assess path=<game.sgf> [turn=<n>]   what katago makes of one position, printed
//   cmd=game-solve path=<game.sgf> [turn=<n>]    the problem cut from that position and its
//                                                tree, printed. tree=false for the cut alone
//                                                (simpler=true: and what Simplify would make
//                                                of it, not checked),
//                                                and with probe=true how it reads on its own,
//                                                held against the game (CutCheck). for a tree:
//                                                frame=standalone (on its own: behind the
//                                                fortress for a group cut in its enclosure,
//                                                behind its walls for an area), game (on the
//                                                game's board) or fortress, depth=quick, normal
//                                                or thorough, wrong=false for the correct tree
//                                                alone, check=true to read the first moves on
//                                                the other board too. put=WF18 and
//                                                take=D18 as for game-try: the tree of the
//                                                cut with a stone added or left out
//   cmd=game-try path=<game.sgf> try=<lines>     moves tried on the cut, read deeper than
//                                                the check reads them: try=A16,A17 for first
//                                                moves, try="A16 B10 B17" for a line (the
//                                                mover's move first). visits=<n> (4000).
//                                                take=D18,H11 leaves stones out of the cut and
//                                                put=WB18 adds one, to see what a stone is
//                                                there for. human=E14,F12 prints how often
//                                                players of each rank play those points at the
//                                                start, of their moves in the problem
//                                                (ranks=10k,5k,1d for other ranks than the ladder)
//   cmd=game-twins path=<game.sgf> [turn=<n>]    whether the site has the cut already
//                                                (SiteTwins): the cut is checked, then held
//                                                against the site's closest problems, each
//                                                listed with how near it is. first=T13 gives
//                                                the first move and leaves the check out;
//                                                put= and take= as for game-try
//   cmd=game-diff path=<problem.sgf or folder>   how hard a finished problem is likely to be
//                                                on the site (Difficulty): what DIFF in the
//                                                sgf of a problem made here says, for any
//                                                problem with a tree. detail=true lists
//                                                every position where the solver chooses:
//                                                how much of each rank's play is right there
//   cmd=game-diff-sample                         the sample the difficulty estimate is fitted
//                                                on (DifficultySample)
//   cmd=game-problems path=<game or folder>      the page (GameProblemServer)
// a file named ..._m<n>.sgf gives the turn in its name, as the sample games do
public class GameProblems {
    private final Properties props;

    public GameProblems(Properties props) {
        this.props = props;
    }

    // the turn asked for: turn=, or the _m<n> at the end of the file's name; -1 for none
    static int turn(Properties props, File file) {
        String t = props.getProperty("turn");
        if (t != null && !t.isBlank()) return Integer.parseInt(t.trim());
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("_m(\\d+)\\.sgf$").matcher(file.getName());
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    File gameFile() {
        String path = props.getProperty("path");
        if (path == null) throw new IllegalArgumentException("pass the game as path=<file.sgf>");
        File f = new File(path);
        if (!f.isFile()) throw new IllegalArgumentException("no such file: " + path);
        return f;
    }

    // how hard finished problems are likely to be on the site: one sgf, or every sgf of a folder
    public void diff() throws Exception {
        String path = props.getProperty("path");
        if (path == null) throw new IllegalArgumentException("pass a problem or a folder of problems as path=");
        File at = new File(path);
        java.util.List<File> files = new java.util.ArrayList<>();
        if (at.isDirectory()) {
            File[] all = at.listFiles((d, name) -> name.endsWith(".sgf"));
            if (all != null) files.addAll(java.util.Arrays.asList(all));
            java.util.Collections.sort(files);
        } else if (at.isFile()) {
            files.add(at);
        } else {
            throw new IllegalArgumentException("no such file or folder: " + path);
        }
        KataBrain brain = CachedBrain.open(props);
        try {
            Difficulty difficulty = new Difficulty(props, brain);
            for (File file : files) {
                try {
                    String sgf = java.nio.file.Files.readString(file.toPath());
                    autoprob.go.Node root = new autoprob.go.parse.Parser().parse(autoprob.go.parse.SmallBoard.toNineteen(sgf).sgf());
                    if (root.babies.isEmpty() || !root.searchForTheTruth()) throw new IllegalArgumentException("no correct line in its tree");
                    Difficulty.Estimate e = difficulty.estimate(root);
                    String has = root.getXtra("DIFF");
                    StringBuilder by = new StringBuilder();
                    for (java.util.Map<String, Object> row : e.byRank) by.append(" ").append(row.get("rank")).append(" ").append(Math.round((double) row.get("solves") * 100)).append("%");
                    System.out.println(file.getName() + ": DIFF " + e.rank + (has == null ? "" : " (the file has " + has + ")")
                            + ", level " + String.format("%.1f", e.level) + ", elo " + e.elo + ", likely between "
                            + Difficulty.name(e.level - e.error) + " and " + Difficulty.name(e.level + e.error)
                            + " | log-odds " + String.format("%.2f", e.odds) + ", " + e.positions + " positions" + (e.cut ? " (more were left out)" : "")
                            + ", " + e.moves + " moves down the longest line | solves:" + by);
                    if (Boolean.parseBoolean(props.getProperty("detail", "false"))) {
                        // where the chance goes: each position, the share of each rank's play on a right move
                        for (java.util.Map<String, Object> w : e.where) {
                            System.out.println("   after " + (w.get("after").toString().isEmpty() ? "(the start)" : w.get("after")) + ": right " + w.get("right") + " | most played: " + w.get("most"));
                        }
                    }
                } catch (Exception ex) {
                    System.out.println(file.getName() + ": " + (ex.getMessage() == null ? ex : ex.getMessage()));
                }
            }
        } finally {
            brain.stopKataBrain();
        }
    }

    public void assess() throws Exception {
        File file = gameFile();
        GameRecord game = GameRecord.load(file);
        int turn = turn(props, file);
        if (turn < 0 || turn > game.turns()) {
            throw new IllegalArgumentException("pass turn=<n>, from 0 to " + game.turns() + " for this game");
        }
        KataBrain brain = CachedBrain.open(props);
        try {
            Engine engine = new Engine(brain);
            Assessment a = new GameAnalyzer(props, engine).assess(game, turn);
            System.out.println(a.describe());
            System.out.println(engine.queries() + " queries, " + engine.visits() + " visits");
            if (brain instanceof CachedBrain c) System.out.println(c.counts());
        } finally {
            brain.stopKataBrain();
        }
    }

    // moves tried on the cut, as it is or with stones taken out or put in
    public void tryMoves() throws Exception {
        File file = gameFile();
        GameRecord game = GameRecord.load(file);
        int turn = turn(props, file);
        if (turn < 0 || turn > game.turns()) {
            throw new IllegalArgumentException("pass turn=<n>, from 0 to " + game.turns() + " for this game");
        }
        String tries = props.getProperty("try", ""), people = props.getProperty("human", "");
        if (tries.isBlank() && people.isBlank()) throw new IllegalArgumentException("pass the moves as try=A16,A17 or try=\"A16 B10\", or human=A16,A17");
        int visits = Integer.parseInt(props.getProperty("visits", "4000"));
        KataBrain brain = CachedBrain.open(props);
        try {
            Engine engine = new Engine(brain);
            Assessment a = new GameAnalyzer(props, engine).assess(game, turn);
            Extraction e = new ProblemExtractor(props).extract(a);
            if (e.empty() || !e.enclosed) {
                for (String note : e.notes) System.out.println("note: " + note);
                System.out.println("there is no cut to try moves on");
                return;
            }
            CutCheck check = new CutCheck(props, brain);
            tidied(check, e);
            edit(e);
            for (String note : e.notes) if (note.contains("left out, with what only") || note.contains("all the same:")) System.out.println("note: " + note);
            System.out.println("the problem (+ a stone the game does not have, * at stake, a comma for a point inside):");
            System.out.println(e.alone());
            autoprob.validate.ProblemIsolator.IsolatedProblem iso = check.alone(e);
            for (String t : tries.split(",")) {
                if (t.isBlank()) continue;
                java.util.Map<String, Object> row = check.line(e, iso, t.trim().toUpperCase().split("\\s+"), visits);
                System.out.println(row.get("line") + " (" + visits + " visits)");
                System.out.println("  on its own:          " + said(row, "own"));
                System.out.println("  on the game's board: " + said(row, "game"));
            }
            if (!people.isBlank()) {
                // what the tree's wrong moves are chosen by: the human policy at the start, on the
                // game's board, kept to the points inside the problem and scaled to add up to 1
                iso.humanRoot = GameFrame.gameBoard(e);
                HumanPlay human = new HumanPlay(props, brain, iso);
                human.within(e.inside);
                java.util.List<java.awt.Point> points = new java.util.ArrayList<>();
                for (String t : people.split(",")) if (!t.isBlank()) points.add(autoprob.go.Intersection.gtp2point(t.trim().toUpperCase()));
                System.out.println("what players of each rank play at the start, of their moves in the problem (in brackets: how much of all they play is in the problem at all):");
                HumanPlay.Local last = null;
                String asked = props.getProperty("ranks");
                for (String rank : asked == null || asked.isBlank() ? ProblemBuilder.LADDER : asked.split(",")) {
                    HumanPlay.Local l = human.at(iso.problem, rank.trim());
                    last = l;
                    StringBuilder sb = new StringBuilder(String.format("  %-4s [%3.0f%%]", rank, l.local * 100));
                    for (java.awt.Point q : points) sb.append(String.format("  %s %4.1f%%", Engine.gtp(q), l.at(q) * 100));
                    sb.append("   | most:");
                    int n = 0;
                    for (java.awt.Point q : l.likely(0.04)) {
                        if (n++ >= 7) break;
                        sb.append(String.format(" %s %.0f%%", Engine.gtp(q), l.at(q) * 100));
                    }
                    System.out.println(sb);
                }
                if (last != null) {
                    StringBuilder sb = new StringBuilder("  katago's own policy, kept to the problem the same way:");
                    for (java.awt.Point q : points) sb.append(String.format("  %s %4.1f%%", Engine.gtp(q), last.katago[q.x + q.y * 19] * 100));
                    System.out.println(sb);
                }
            }
            if (brain instanceof CachedBrain c) System.out.println(c.counts());
        } finally {
            brain.stopKataBrain();
        }
    }

    // whether the site has the problem cut from a position already: the cut is checked, and
    // its first moves that work are what it is held against the site's problems by. first=T13
    // gives the first move and leaves the check out
    public void twins() throws Exception {
        File file = gameFile();
        GameRecord game = GameRecord.load(file);
        int turn = turn(props, file);
        if (turn < 0 || turn > game.turns()) {
            throw new IllegalArgumentException("pass turn=<n>, from 0 to " + game.turns() + " for this game");
        }
        KataBrain brain = CachedBrain.open(props);
        try {
            Engine engine = new Engine(brain);
            Assessment a = new GameAnalyzer(props, engine).assess(game, turn);
            Extraction e = new ProblemExtractor(props).extract(a);
            if (e.empty() || !e.enclosed) {
                for (String note : e.notes) System.out.println("note: " + note);
                System.out.println("there is no cut to hold against the site's problems");
                return;
            }
            CutCheck check = new CutCheck(props, brain);
            CutCheck.Result tidy = tidied(check, e);
            boolean edited = edit(e);
            for (String note : e.notes) if (note.contains("left out, with what only") || note.contains("all the same:")) System.out.println("note: " + note);
            System.out.println("the problem (+ a stone the game does not have, * at stake, a comma for a point inside):");
            System.out.println(e.alone());
            String first = props.getProperty("first", "");
            SiteTwins.Result t;
            if (first.isBlank()) {
                CutCheck.Result c = tidy != null && !edited ? tidy : check.check(e);
                System.out.println(c.describe());
                // asked whatever the check made of the cut
                t = c.working.isEmpty() ? check.twins(e, c.own, java.util.List.of(c.bestOwn)) : check.twins(e, c.own, c.working);
            } else {
                java.util.List<String> firsts = new java.util.ArrayList<>();
                for (String f : first.split(",")) if (!f.isBlank()) firsts.add(f.trim().toUpperCase());
                t = check.twins(e, null, firsts);
            }
            System.out.println(t.describe());
            System.out.println(t.table());
            if (brain instanceof CachedBrain c) System.out.println(c.counts());
        } finally {
            brain.stopKataBrain();
        }
    }

    // stones taken out of the cut (take=D18,H11) and put into it (put=WB18), as a click on
    // the page does it: to see what a stone is there for, or to make the tree of a cut that
    // was given a stone by hand
    // the cut as a problem is made of it: with the group's own stones that are no part of the
    // problem left out (CutCheck.tidy), which takes a check of the cut. gives the check of the
    // cut that is kept, or null when none was made: fromgame.tidy=false, or a cut that is no
    // enclosed group. before take= and put=, which are changes made by hand to that cut
    private CutCheck.Result tidied(CutCheck check, Extraction e) throws Exception {
        if (!Clutter.on(props) || e.empty() || !e.enclosed || e.open) return null;
        int before = e.stones();
        String was = e.alone();
        CutCheck.Result c = check.simpler(e, check.tidy(e, check.check(e), 0), 0);
        if (e.stones() != before) {
            System.out.println("the cut as it was made, " + before + " stones:");
            System.out.println(was);
        }
        return c;
    }

    // whether anything was changed
    private boolean edit(Extraction e) {
        return edit(e, props.getProperty("take", ""), props.getProperty("put", ""));
    }

    // the same for the page (/api/edit). a stone is taken before one is put, so that a stone
    // can go where the cut had one of the other color: put=BM16 with take=M16, which a click
    // on the page cannot do (there a point with a stone of the game's only shows or hides it).
    // what the change shuts off from the group is inside no more (Extraction.mend)
    static boolean edit(Extraction e, String take, String put) {
        if (take == null) take = "";
        if (put == null) put = "";
        if (take.isBlank() && put.isBlank()) return false;
        if (!e.enclosed) throw new IllegalArgumentException("take= and put= are for a group cut in its enclosure");
        e.remember();
        for (String t : take.split(",")) {
            if (t.isBlank()) continue;
            java.awt.Point q = autoprob.go.Intersection.gtp2point(t.trim().toUpperCase());
            if (e.stone(q.x, q.y) == autoprob.go.Intersection.EMPTY) throw new IllegalArgumentException("the cut has no stone at " + t.trim());
            e.added.board[q.x][q.y].stone = autoprob.go.Intersection.EMPTY;
            e.patches.remove(q);
            e.shown[q.x][q.y] = false;
        }
        for (String t : put.split(",")) {
            if (t.isBlank()) continue;
            String u = t.trim().toUpperCase();
            java.awt.Point q = autoprob.go.Intersection.gtp2point(u.substring(1));
            if (e.stone(q.x, q.y) != autoprob.go.Intersection.EMPTY) throw new IllegalArgumentException("the cut has a stone at " + u.substring(1));
            e.added.board[q.x][q.y].stone = u.charAt(0) == 'W' ? autoprob.go.Intersection.WHITE : autoprob.go.Intersection.BLACK;
            for (int dx = -1; dx <= 1; dx++)
                for (int dy = -1; dy <= 1; dy++) {
                    int nx = q.x + dx, ny = q.y + dy;
                    if (nx >= 0 && ny >= 0 && nx < 19 && ny < 19) e.region[nx][ny] = true;
                }
        }
        e.mend();
        return true;
    }

    private static String said(java.util.Map<String, Object> row, String board) {
        if ("-".equals(row.get(board))) return String.valueOf(row.get(board + "Why"));
        String stones = "";
        if (row.get(board + "Lost") != null && !row.get(board + "Lost").toString().isEmpty()) stones += "; lost: " + row.get(board + "Lost");
        if (row.get(board + "Hang") != null && !row.get(board + "Hang").toString().isEmpty()) stones += "; in the balance: " + row.get(board + "Hang");
        return row.get(board) + " (" + row.get(board + "Share") + " of the way from a pass to the best move); katago goes on " + row.get(board + "Line") + stones;
    }

    // the problem cut from a position, and the correct tree the validator's generator makes of it
    public void solve() throws Exception {
        File file = gameFile();
        GameRecord game = GameRecord.load(file);
        int turn = turn(props, file);
        if (turn < 0 || turn > game.turns()) {
            throw new IllegalArgumentException("pass turn=<n>, from 0 to " + game.turns() + " for this game");
        }
        String frame = props.getProperty("frame", "standalone");
        KataBrain brain = CachedBrain.open(props);
        try {
            Engine engine = new Engine(brain);
            Assessment a = new GameAnalyzer(props, engine).assess(game, turn);
            Extraction e = new ProblemExtractor(props).extract(a);
            CutCheck checker = new CutCheck(props, brain);
            // the cut alone (tree=false without probe=true) asks katago nothing more, and is
            // shown as it was made
            boolean more = !"false".equals(props.getProperty("tree")) || "true".equals(props.getProperty("probe"));
            CutCheck.Result tidy = more ? tidied(checker, e) : null;
            boolean edited = !e.empty() && edit(e);
            if (a.local != null) System.out.println(a.local.describe());
            System.out.println(e.picture());
            for (String note : e.notes) System.out.println("note: " + note);
            if (e.empty()) return;
            if (e.enclosed) {
                System.out.println("the problem (+ a stone the game does not have, * at stake, a comma for a point inside):");
                System.out.println(e.alone());
                if ("false".equals(props.getProperty("tree"))) {
                    // simpler=true with the cut alone: what Simplify would make of it, by where
                    // the stones stand and not checked (a look at the rule, which asks katago
                    // nothing)
                    if (!more && "true".equals(props.getProperty("simpler"))) {
                        Extraction s = new Simplify(props).propose(e);
                        if (s == null) System.out.println("made simpler: nothing to make simpler");
                        else {
                            System.out.println("made simpler, not checked: " + e.stones() + " stones before, " + s.stones() + " now; turned " + EnclosedCut.names(s.turned));
                            System.out.println(s.alone());
                        }
                    }
                    if ("true".equals(props.getProperty("probe"))) {
                        CutCheck check = checker;
                        CutCheck.Result c = tidy != null && !edited ? tidy : check.check(e);
                        check.twins(e, c);
                        // and the first moves read with the opponent winning every ko
                        if (c.twins == null || c.twins.twins.isEmpty()) check.levels(e, c);
                        System.out.println(c.describe());
                        // deep=true: the half-results one move deeper, as a search asks
                        if ("true".equals(props.getProperty("deep"))) {
                            java.util.List<String> deep = check.deeper(e, c);
                            System.out.println(deep.isEmpty() ? "one move deeper: no line that fails still gets most of the group"
                                    : "one move deeper, lines that fail and still get most of the group: " + String.join("; ", deep));
                        }
                    }
                    if (brain instanceof CachedBrain c) System.out.println(c.counts());
                    return;
                }
            }
            if (!e.enclosed) {
                System.out.println("on its own (# and = its walls, x and o what stands behind them):");
                System.out.println(e.framePicture());
                for (String note : e.frameNotes) System.out.println("note: " + note);
            }
            if ("false".equals(props.getProperty("tree"))) {
                // probe=true: how the cut reads on its own, moved out until it is the game's
                if (!"true".equals(props.getProperty("probe"))) return;
                java.util.List<String> notes = new java.util.ArrayList<>();
                long started = System.currentTimeMillis();
                autoprob.validate.ProblemIsolator.IsolatedProblem iso = new ProblemBuilder(props, brain).probe(e, props.getProperty("depth", "normal"), notes);
                System.out.println(e.framePicture());
                for (String note : notes) System.out.println("note: " + note);
                for (String note : e.frameNotes) System.out.println("note: " + note);
                System.out.println("on its own, " + (System.currentTimeMillis() - started) / 1000 + " s: " + iso.stakes.size() + " stones at stake, komi " + iso.komi);
                if (brain instanceof CachedBrain c) System.out.println(c.counts());
                return;
            }
            // before a tree is made: whether the site has the problem already. the tree is made
            // all the same, since it was asked for, and says so in its notes
            SiteTwins.Result site = null;
            if (e.enclosed && SiteTwins.on(props) && a.local != null && a.local.best != null) {
                site = new CutCheck(props, brain).twins(e, null, java.util.List.of(a.local.best));
                System.out.println(site.describe());
            }
            // and whether the first move works with the opponent winning every ko: katago's
            // own readings, which the tree is made from, take a ko the solver captures first for
            // a ko won. said before the tree and first in its notes
            java.util.List<java.util.Map<String, Object>> levels = null;
            if (e.enclosed && a.local != null && a.local.best != null && !a.local.best.equalsIgnoreCase("pass")) {
                levels = new CutCheck(props, brain).levels(e, java.util.List.of(a.local.best));
                if (levels != null) for (java.util.Map<String, Object> row : levels) System.out.println("level: " + CutCheck.leveled(row) + ", " + row.get("seconds") + " s");
            }
            // a first move the tree finds beside it is read the same way there, and one that is
            // only a ko beside a clean one goes in as a wrong move (ProblemBuilder.unclean)
            ProblemBuilder pb = new ProblemBuilder(props, brain);
            pb.firstLevels(levels);
            ProblemBuilder.Built b = pb.build(game, turn, e, frame,
                    props.getProperty("depth", "normal"), !"false".equals(props.getProperty("wrong")), "true".equals(props.getProperty("check")));
            if (site != null) b.notes.addAll(0, site.loud());
            b.notes.addAll(0, CutCheck.loud(pb.firstLevels() != null ? pb.firstLevels() : levels, b.unclean));
            System.out.println();
            System.out.println("the problem as it is shown:");
            System.out.println(e.framePicture());
            System.out.println("tree (" + b.frame + ", " + b.depth + "), " + b.seconds + " s: " + b.rightLines + " correct lines, " + b.wrongMoves + " wrong moves and answers");
            if (b.gen != null) {
                for (MovePath line : MovePath.extractRightPaths(b.iso.problem)) System.out.println("  right: " + line);
                printWrong(b.iso.problem, "");
                for (DecisionRecord rec : b.gen.decisions) {
                    System.out.println(rec.role + " at " + rec.key() + ": " + rec.chose + " " + rec.alternatives + " (" + rec.reason + ")");
                    for (CandidateFeatures c : rec.candidates) {
                        System.out.println("    " + c.move + " " + c.source + " prior " + c.prior + " visits " + c.visits + " human " + c.humanPolicy
                                + (c.afterLead != null ? " lead after " + String.format("%.1f", c.afterLead) : "")
                                + (c.threat != null ? " threat " + c.threat + " answers " + c.answers + " answer " + c.answer
                                + " human answers " + c.humanAnswers : "")
                                + (c.statusDeltas != null && !c.statusDeltas.isEmpty() ? " status " + worst(c) : ""));
                    }
                }
            }
            System.out.println("difficulty: " + b.difficulty);
            if (b.diff != null) {
                System.out.println("DIFF " + b.diff.rank + ": level " + String.format("%.1f", b.diff.level) + " on the site's scale (elo " + b.diff.elo
                        + "), likely between " + Difficulty.name(b.diff.level - b.diff.error) + " and " + Difficulty.name(b.diff.level + b.diff.error)
                        + "; mean log-odds of solving " + String.format("%.2f", b.diff.odds) + " over " + b.diff.positions + " positions, "
                        + b.diff.moves + " moves down the longest line; by rank " + b.diff.byRank);
            }
            if (b.checkFrame != null) System.out.println("read " + ProblemBuilder.where(b.checkFrame) + " too: " + b.check);
            for (String note : b.notes) System.out.println("note: " + note);
            System.out.println(b.sgf);
            if (brain instanceof CachedBrain c) System.out.println(c.counts());
        } finally {
            brain.stopKataBrain();
        }
    }

    // the lines of the tree that do not end RIGHT
    private static void printWrong(autoprob.go.Node node, String at) {
        for (autoprob.go.Node baby : node.babies) {
            String here = at + (at.isEmpty() ? "" : " ") + baby;
            if (!baby.searchForTheTruth() && baby.babies.isEmpty()) System.out.println("  wrong: " + here);
            printWrong(baby, here);
        }
    }

    // the biggest change for the worse among a candidate's stones
    private static String worst(CandidateFeatures c) {
        double min = 0;
        int n = 0;
        for (double d : c.statusDeltas.values()) {
            if (d < -1) n++;
            min = Math.min(min, d);
        }
        return n + " stones worse, worst " + String.format("%.2f", min);
    }
}
