package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import autoprob.KataBrain;
import autoprob.NodeAnalyzer;
import autoprob.go.Board;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.MoveInfo;
import autoprob.validate.Levels;
import autoprob.validate.MoveClassifier;
import autoprob.validate.ProblemIsolator.IsolatedProblem;

// whether a problem cut from a game is the game's problem, before any tree is made: the cut
// is read on its own (its stones behind the validator's fortress, as the crawl reads the
// site's problems) and held against the fight as it reads on the game's board (LocalRead).
//
// - the stones at stake have to be the same;
// - the first moves have to come out the same: katago's candidates on either board, and the
//   move the game was played on with, are each played on both boards and judged by what
//   becomes of the stones at stake, between what the best move makes of them and what a pass
//   does;
// - the result has to be plain: stones at stake that are half one side's after the best
//   move mean a ko or a seki, and so does a ko taken in katago's own line.
//
// costs about a dozen searches at fromgame.local_visits and two short ones for every first
// move looked at: a minute or two beside a running crawl.
public class CutCheck {
    private final Properties props;
    private final KataBrain brain;
    private final int visits, tryVisits, most;
    private final double near;

    public static class Result {
        public IsolatedProblem own;
        public String bestOwn, bestGame;
        public List<Point> stakesOwn = new ArrayList<>(), stakesGame = new ArrayList<>();
        // each first move looked at: move, game, own (works, fails or unclear), agrees
        public List<Map<String, Object>> moves = new ArrayList<>();
        public List<String> working = new ArrayList<>();
        public List<String> notes = new ArrayList<>();
        // same: the cut reads as the game does as far as this looked. simpler: the game's
        // answer is the cut's, and moves that also work in the game do not on its own.
        // different: another answer, other stones at stake, or an answer the game lacks
        public String verdict;
        // The first-move comparison by itself, before checking ownership.
        private String moveVerdict;
        public boolean same;
        public boolean plain; // no ko or seki seen
        // first moves that fail and still get most of the group: each with how much. a
        // problem with one is a vague one (the user, of the candidate where black's F19 saved
        // sixteen stones and J16 ten of the group's fourteen: "there are alternate paths, like
        // starting at J16, that live with the majority of the group. Even though they're not
        // ideal, it's still a kind of life. These are sort of nebulous problems that I try to
        // avoid")
        public List<String> partial = new ArrayList<>();
        public long seconds;
        // the cut held against the site's problems (twins): null when that was not asked
        public SiteTwins.Result twins;
        // what each working first move comes to with the opponent winning every ko (levels):
        // move, level (CLEAN, SEKI, KO or FAIL), answer, line, seconds. null when that was not
        // asked. clean: the working first moves that are clean by it
        public List<Map<String, Object>> levels;
        public List<String> clean = new ArrayList<>();
        // every look the check took at the cut on its own, the opponent to move in each: after
        // the best move, after a pass, and after each first move tried. what is the same side's
        // in all of them does not depend on what is played first (Clutter)
        public List<Clutter.Look> looks = new ArrayList<>();
        // the clumps of the group's own stones that are not at stake, and what was made of
        // each: null when that was not asked
        public List<Clutter.Clump> clumps;

        // read with the opponent winning every ko, and no first move left that works
        public boolean onlyKo() {
            return levels != null && clean.isEmpty();
        }

        // the verdict in a line
        public String said() {
            String v = "same".equals(verdict) ? "on its own the problem reads as it does on the game's board"
                    : "simpler".equals(verdict) ? "on its own the problem has the game's answer, and is simpler than the game: moves that also work there do not here"
                    : "on its own the problem is NOT the game's";
            return v + (plain ? "" : "; the result is not plain") + (partial.isEmpty() ? "" : "; a second-best first move still gets most of the group")
                    + (onlyKo() ? "; no first move works with the opponent winning every ko" : "");
        }

        // the levels, a line each
        public String leveled() {
            if (levels == null) return "";
            StringBuilder sb = new StringBuilder();
            for (Map<String, Object> l : levels) sb.append("level: ").append(CutCheck.leveled(l)).append(", ").append(l.get("seconds")).append(" s\n");
            return sb.toString();
        }

        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append("on the game's board: best move ").append(bestGame).append(", at stake ").append(EnclosedCut.names(stakesGame)).append('\n');
            sb.append("on its own:          best move ").append(bestOwn).append(", at stake ").append(EnclosedCut.names(stakesOwn))
                    .append(", komi ").append(own == null ? "?" : own.komi).append('\n');
            sb.append("first moves (game's board / on its own):\n");
            for (Map<String, Object> m : moves) {
                sb.append(String.format("  %-4s %-8s %-8s %s%s%n", m.get("move"), m.get("game"), m.get("own"),
                        Boolean.TRUE.equals(m.get("agrees")) ? "" : "DIFFERS", m.get("what") == null ? "" : "  (" + m.get("what") + ")"));
                if (m.get("gameLine") != null) sb.append("         game ").append(m.get("gameShare")).append(": ").append(m.get("gameLine")).append("\n");
                if (m.get("ownLine") != null) sb.append("         own  ").append(m.get("ownShare")).append(": ").append(m.get("ownLine")).append("\n");
            }
            for (String n : notes) sb.append("note: ").append(n).append('\n');
            sb.append(said()).append(", ").append(seconds).append(" s\n");
            if (clumps != null) for (Clutter.Clump c : clumps) sb.append("clump: ").append(c.describe()).append('\n');
            if (twins != null) sb.append(twins.describe());
            sb.append(leveled());
            return sb.toString();
        }
    }

    public CutCheck(Properties props, KataBrain brain) {
        this.props = props;
        this.brain = brain;
        visits = Integer.parseInt(props.getProperty("fromgame.local_visits", "2000"));
        tryVisits = Integer.parseInt(props.getProperty("fromgame.try_visits", "600"));
        most = Integer.parseInt(props.getProperty("fromgame.try_moves", "10"));
        near = Double.parseDouble(props.getProperty("redo.near_dist", "2.1"));
    }

    // the cut on its own, behind the validator's fortress
    public IsolatedProblem alone(Extraction e) throws Exception {
        Properties p = new Properties();
        p.putAll(props);
        p.setProperty("redo.visits_root", String.valueOf(visits));
        return GameFrame.fortress(p, brain, e);
    }

    // one line read on both boards with as many visits as asked: a first move, or a first
    // move with the answers after it (the mover's move first). for a question the check's
    // short looks do not settle, such as what a stone of the cut is there for: the same
    // line is read on the cut as it is and on the cut with that stone taken out. iso: the
    // cut on its own (alone)
    public Map<String, Object> line(Extraction e, IsolatedProblem iso, String[] moves, int v) throws Exception {
        LocalRead r = e.local;
        Assessment a = r.a;
        int sign = a.sign;
        double gameSolved = 0, gamePass = 0, ownSolved = 0, ownPass = 0;
        for (Point s : e.stakes) {
            gameSolved += r.own(r.solved, s.x, s.y);
            gamePass += r.own(r.pass, s.x, s.y);
            ownSolved += sign * iso.solvedKar.ownership.get(s.x + s.y * 19);
            ownPass += sign * iso.passKar.ownership.get(s.x + s.y * 19);
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("line", String.join(" ", moves));
        NodeAnalyzer na = new NodeAnalyzer(props);

        // on its own
        Node node = iso.problem, first = null;
        String illegal = null;
        for (String move : moves) {
            Point m = Intersection.gtp2point(move);
            if (node.board.board[m.x][m.y].stone != Intersection.EMPTY || !node.legalMove(m)) {
                illegal = move;
                break;
            }
            node = node.addBasicMove(m.x, m.y);
            if (first == null) first = node;
        }
        if (illegal != null) {
            row.put("own", "-");
            row.put("ownWhy", illegal + " cannot be played there");
        } else {
            KataAnalysisResult after = na.analyzeNode(brain, node, v, near, true, iso.filledStones);
            if (after.isError()) throw new RuntimeException("analysis failed: " + after.error);
            double got = 0;
            for (Point s : e.stakes) got += sign * after.ownership.get(s.x + s.y * 19);
            row.put("own", verdict(got, ownSolved, ownPass));
            row.put("ownShare", share(got, ownSolved, ownPass));
            row.put("ownLine", String.join(" ", head(pv(after), 12)));
            // stone by stone: which of the stones at stake the line leaves short of what the
            // best move makes of them. a share between failing and working is a ko, a seki,
            // or a part of the group given up, and this says which stones
            List<Point> lost = new ArrayList<>(), hang = new ArrayList<>();
            for (Point s : e.stakes) {
                double best = sign * iso.solvedKar.ownership.get(s.x + s.y * 19), none = sign * iso.passKar.ownership.get(s.x + s.y * 19);
                double f = Math.abs(best - none) < 1e-6 ? 1 : (sign * after.ownership.get(s.x + s.y * 19) - none) / (best - none);
                if (f <= 0.3) lost.add(s);
                else if (f < 0.7) hang.add(s);
            }
            row.put("ownLost", EnclosedCut.names(lost));
            row.put("ownHang", EnclosedCut.names(hang));
        }
        if (first != null) iso.problem.removeChildNode(first);

        // on the game's board, both sides kept to the fight
        List<List<String>> more = new ArrayList<>();
        int color = a.mover;
        illegal = null;
        Board b = (Board) a.board.clone();
        for (String move : moves) {
            Point m = Intersection.gtp2point(move);
            if (!r.zone[m.x][m.y] || b.board[m.x][m.y].stone != Intersection.EMPTY || !b.makeMove(m.x, m.y, color)) {
                illegal = move;
                break;
            }
            more.add(java.util.Arrays.asList(Intersection.color2katagoname(color), move));
            color = GameRecord.other(color);
        }
        if (illegal != null) {
            row.put("game", "-");
            row.put("gameWhy", illegal + " cannot be played there");
        } else {
            KataAnalysisResult after = r.ask(more, v);
            double got = 0;
            for (Point s : e.stakes) got += r.own(after, s.x, s.y);
            row.put("game", verdict(got, gameSolved, gamePass));
            row.put("gameShare", share(got, gameSolved, gamePass));
            row.put("gameLine", String.join(" ", head(pv(after), 12)));
        }
        return row;
    }

    // a line read on the cut alone, the solver's move first: "works", "fails" or "unclear" by
    // what becomes of the stones at stake, between a pass and the best move, and "-" when a
    // move of it cannot be played there. the line should end with a move of the solver's: with
    // the solver to move katago gambles on a ko as soon as it is a point behind, and what it
    // then says of the stones says nothing sure. iso: the cut on its own (alone)
    public String reads(Extraction e, IsolatedProblem iso, String[] moves, int v) throws Exception {
        int sign = e.local != null ? e.local.a.sign : e.solver == Intersection.BLACK ? 1 : -1;
        double solved = 0, pass = 0;
        for (Point s : e.stakes) {
            solved += sign * iso.solvedKar.ownership.get(s.x + s.y * 19);
            pass += sign * iso.passKar.ownership.get(s.x + s.y * 19);
        }
        Node node = iso.problem, first = null;
        try {
            for (String move : moves) {
                Point m = Intersection.gtp2point(move);
                if (node.board.board[m.x][m.y].stone != Intersection.EMPTY || !node.legalMove(m)) return "-";
                node = node.addBasicMove(m.x, m.y);
                if (first == null) first = node;
            }
            KataAnalysisResult after = new NodeAnalyzer(props).analyzeNode(brain, node, v, near, true, iso.filledStones);
            if (after.isError()) throw new RuntimeException("analysis failed: " + after.error);
            double got = 0;
            for (Point s : e.stakes) got += sign * after.ownership.get(s.x + s.y * 19);
            return verdict(got, solved, pass);
        } finally {
            if (first != null) iso.problem.removeChildNode(first);
        }
    }

    // whether the site has the cut already (SiteTwins), asked once a check has found it to be
    // a problem: the game's, or a simpler one, with a first move that works. the answer is
    // kept in the check's result. null when it is not asked
    public SiteTwins.Result twins(Extraction e, Result r) {
        if (!SiteTwins.on(props) || r == null || r.own == null || r.working.isEmpty()) return null;
        if (!"same".equals(r.verdict) && !"simpler".equals(r.verdict)) return null;
        r.twins = twins(e, r.own, r.working);
        return r.twins;
    }

    // the same for a cut with the first moves given. iso: the cut on its own, or null to
    // have it made when a line has to be read
    public SiteTwins.Result twins(Extraction e, IsolatedProblem iso, List<String> firsts) {
        int v = Integer.parseInt(props.getProperty("fromgame.twins_visits", String.valueOf(tryVisits)));
        IsolatedProblem[] own = {iso};
        return new SiteTwins(props).find(SiteTwins.stones(e), e.solver, e.stakes, firsts, moves -> {
            if (own[0] == null) own[0] = alone(e);
            return reads(e, own[0], moves, v);
        });
    }

    // whether the first moves that work still work with the opponent winning every ko: the
    // level each reaches by the validator's classifier (autoprob.validate.Levels), asked like
    // the twins once a check has found the cut to be a problem. the answer is kept in the
    // check's result. null when it is not asked (fromgame.check_levels=false)
    //
    // katago reads the cut on a board without ko threats, where a ko the solver takes first is
    // a ko won, so the check's own readings cannot tell a ko from life. the candidate cut from
    // 2010-02-24-250 after move 58 has black living with F17 at 4,000 visits, and after
    // white's E16 only through F19 E18 E17 H19 C19 E19 G19 F18 and the ko taken at J19: retaken
    // at H19, two stones are in atari and the group dies (the user, shown the candidate: "i
    // think this leads to ko after F17, E16"). the ko is the eleventh move of the line, past
    // the ten the check looks for one in (ko), and no reading on the way is anything but
    // firm. the classifier plays every answer near the stones out under both regimes and
    // calls F17 a ko in under a minute.
    //
    // the problems made from games before this was built, read the same way: D2 and E4 at the
    // move-196 sample, T13 at 2010-02-23-290 and F19 at 2010-02-23-31 are clean; E14 at
    // 2010-02-23-247 is a ko (white throws in at F16, black's only answer is to take at F17,
    // and taken back there the stone beside it is in atari; connecting at G15 instead loses
    // everything). its tree has A18 as white's only answer to E14. the ko came with the white
    // stone put in at F18 to stop F17 as a side move: beside it the stone that captures at F17
    // has one liberty. with the stone at G18 instead E14 is clean.
    public List<Map<String, Object>> levels(Extraction e, Result r) throws Exception {
        if (r == null || r.working.isEmpty()) return null;
        if (!"same".equals(r.verdict) && !"simpler".equals(r.verdict)) return null;
        List<Map<String, Object>> rows = levels(e, r.working);
        if (rows == null) return null;
        r.clean.clear();
        for (Map<String, Object> row : rows) if ("CLEAN".equals(row.get("level"))) r.clean.add((String) row.get("move"));
        r.levels = rows;
        return rows;
    }

    // the same for first moves that are given: before a tree is made from the command line,
    // which runs no check. the problem is given as the site's are: its stones, and each first
    // move asked about as a line marked right. costs a minute to six a move, so it is asked
    // last
    public List<Map<String, Object>> levels(Extraction e, List<String> firsts) throws Exception {
        return levels(e, List.of(), firsts);
    }

    // the same for moves of the solver's below the first: path is the moves that lead to the
    // turn, from the start, the solver's and the opponent's by turns (none for the first
    // move), and each of moves is asked about there. the tree's builder reads every turn
    // that has more than one move this way (ProblemBuilder.unclean)
    public List<Map<String, Object>> levels(Extraction e, List<String> path, List<String> firsts) throws Exception {
        if (!Boolean.parseBoolean(props.getProperty("fromgame.check_levels", "true")) || firsts.isEmpty()) return null;
        String color = e.solver == Intersection.BLACK ? "B" : "W", other = e.solver == Intersection.BLACK ? "W" : "B";
        StringBuilder sgf = new StringBuilder("(").append(e.problemRoot().outputSGF(true));
        List<String> at = new ArrayList<>();
        for (int i = 0; i < path.size(); i++) {
            String c = i % 2 == 0 ? color : other;
            Point p = Intersection.gtp2point(path.get(i));
            sgf.append(';').append(c).append('[').append((char) ('a' + p.x)).append((char) ('a' + p.y)).append(']');
            at.add(c + " " + path.get(i));
        }
        for (String m : firsts) {
            Point p = Intersection.gtp2point(m);
            sgf.append("(;").append(color).append('[').append((char) ('a' + p.x)).append((char) ('a' + p.y)).append("]C[RIGHT])");
        }
        sgf.append(')');
        // behind the frame the cut itself is read behind (GameFrame.room), not the validator's
        // own four lines of room: a large cut cannot be balanced with those. the candidate cut
        // from 2010-02-24-286 after move 166 (52 stones) would take a komi of 232 with them,
        // katago's stops at 150, and its first move was called clean on a board black had won
        // by eighty points whatever became of the group. the side that far ahead need not
        // find the answer that makes a ko
        Levels levels = new Levels(GameFrame.room(props, e), brain, sgf.toString());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String m : firsts) {
            long started = System.currentTimeMillis();
            MoveClassifier.Verdict v = levels.level(at, color + " " + m);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("move", m);
            row.put("level", v.level.name());
            // the line that shows it, without the colours: the first move is the solver's. the
            // walk gives the side that wins the kos an exchange far from the problem before it
            // takes one back: said as that, not as two points of the frame
            if (v.line != null && v.level != MoveClassifier.Level.CLEAN) {
                List<String> line = new ArrayList<>();
                for (String s : v.line) {
                    String name = s.replaceFirst("^[BW] ", "");
                    Point q = name.equalsIgnoreCase("pass") ? null : Intersection.gtp2point(name);
                    line.add(q == null || e.region[q.x][q.y] ? name : "elsewhere");
                }
                // below the first move the classifier's line starts at the start of the problem:
                // the moves that lead to the turn come off, so that it begins with the move
                // asked about and its answer, as a first move's does
                if (!path.isEmpty() && line.size() > path.size() && line.subList(0, path.size()).equals(path)) {
                    line = new ArrayList<>(line.subList(path.size(), line.size()));
                }
                row.put("line", String.join(" ", line).replace("elsewhere elsewhere", "(an exchange elsewhere)"));
                // the opponent's answer the line goes by, when the classifier names none: its
                // own line showed the result, with no answer of its search needed
                if (v.refutation == null && line.size() > 1 && !line.get(1).equals("elsewhere")) row.put("answer", line.get(1));
            }
            if (v.refutation != null) row.put("answer", v.refutation.replaceFirst("^[BW] ", ""));
            row.put("seconds", (System.currentTimeMillis() - started) / 1000);
            rows.add(row);
        }
        return rows;
    }

    // the levels that are not clean, as notes for a tree that is made all the same
    public static List<String> loud(List<Map<String, Object>> levels) {
        return loud(levels, null);
    }

    // except: the first moves the tree has taken out of its correct lines for it and put in as
    // wrong ones (ProblemBuilder.unclean), which need no warning
    public static List<String> loud(List<Map<String, Object>> levels, List<String> except) {
        List<String> out = new ArrayList<>();
        if (levels == null) return out;
        for (Map<String, Object> row : levels) {
            if ("CLEAN".equals(row.get("level")) || (except != null && except.contains(String.valueOf(row.get("move"))))) continue;
            out.add("NOT CLEAN: " + leveled(row));
        }
        return out;
    }

    // a level's row in words: "F17 is only a ko with the opponent winning every ko: the answer
    // is E16 (F17 E16 F19 ...)"
    public static String leveled(Map<String, Object> row) {
        String level = String.valueOf(row.get("level"));
        if (level.equals("CLEAN")) return row.get("move") + " works with the opponent winning every ko";
        return row.get("move") + " is " + (level.equals("KO") ? "only a ko" : level.equals("SEKI") ? "only a seki" : "no answer") + " with the opponent winning every ko"
                + (row.get("answer") != null ? ": the answer is " + row.get("answer") : "") + (row.get("line") != null ? " (" + row.get("line") + ")" : "");
    }

    public Result check(Extraction e) throws Exception {
        return check(e, 0);
    }

    // most: for a search, which only wants to know whether the cut will do. the check ends
    // as soon as it will not: when other stones are at stake on its own than in the game, and
    // when more first moves than this have turned out to work. 0: the whole check, as the
    // page shows it
    //
    // A second layer of the outside wall is never a repair for a failed
    // reading. Judge the board the solver will actually see.
    public Result check(Extraction e, int most) throws Exception {
        Result out = once(e, most);
        out.clumps = new Clutter(props).clumps(e, out.looks, out.working);
        return out;
    }

    private static int rank(Result r) {
        return "same".equals(r.verdict) ? 2 : "simpler".equals(r.verdict) ? 1 : 0;
    }

    // the group's own stones that are no part of the problem are left out (Clutter): the clumps
    // that are dead whatever is played first and lie apart from the group, each with the points
    // and the wall stones that only it brought in. the first check only proposes them. the cut
    // is made again without them and checked again, and takes the place of the first when it
    // reads as the first did and has fewer stones; otherwise they stay, with a note that says
    // why. all of them are tried at once, and failing that one clump at a time.
    //
    // e: the cut, which becomes the one that is kept. first: the check of e as it is. most: as
    // for check. returns the check of the cut that is kept. a cut that is no problem as it is
    // (not the game's, or without an answer) is left alone: there is nothing to hold a
    // smaller one against.
    //
    // costs a second check for a cut that has such a clump, a minute or two
    public Result tidy(Extraction e, Result first, int most) throws Exception {
        if (!Clutter.on(props) || first == null || first.clumps == null || e.from == null) return first;
        if (rank(first) == 0 || first.working.isEmpty()) return first;
        List<Clutter.Clump> found = new ArrayList<>();
        for (Clutter.Clump c : first.clumps) if (c.clutter()) found.add(c);
        if (found.isEmpty()) return first;
        String their = Intersection.color2name(GameRecord.other(e.attacker()), true).toLowerCase();
        List<List<Clutter.Clump>> sets = new ArrayList<>();
        sets.add(found);
        if (found.size() > 1) for (Clutter.Clump c : found) sets.add(List.of(c));
        Result kept = first;
        for (int i = 0; i < sets.size(); i++) {
            List<Point> gone = new ArrayList<>();
            for (Clutter.Clump c : sets.get(i)) gone.addAll(c.stones);
            List<Point> without = new ArrayList<>(e.without);
            without.addAll(gone);
            Properties p = new Properties();
            p.putAll(props);
            p.setProperty("fromgame.without", EnclosedCut.names(without).replace(' ', ','));
            Extraction smaller = new ProblemExtractor(p).extract(e.from, e.margin);
            long seconds = 0;
            String why;
            Result second = null;
            if (smaller.empty() || !smaller.enclosed || smaller.open) why = "without them the group is not enclosed";
            else if (smaller.stones() >= e.stones()) why = "the problem gets no smaller without them";
            else {
                second = once(smaller, most);
                second.clumps = new Clutter(props).clumps(smaller, second.looks, second.working);
                seconds = second.seconds;
                why = differs(kept, second);
            }
            String names = EnclosedCut.names(gone), are = gone.size() == 1 ? "is" : "are";
            if (why == null) {
                String note;
                // whoever shows the cut meanwhile (the page) reads it under the same lock
                synchronized (e) {
                    int before = e.stones();
                    e.take(smaller);
                    note = names + " of " + their + "'s " + are + " left out, with what only " + (gone.size() == 1 ? "it" : "they") + " brought in (" + before
                            + " stones before, " + e.stones() + " now): dead whatever is played first and apart from the group, and the problem reads the same without "
                            + (gone.size() == 1 ? "it" : "them");
                    e.notes.removeIf(n -> n.contains("kept out of the problem as asked"));
                    e.notes.add(note);
                }
                second.notes.add(note);
                second.seconds += kept.seconds;
                kept = second;
                // all of them went at once: nothing is left to try
                if (i == 0) break;
            } else {
                // said once: for all of them together when there is one clump, and for each
                // clump that stays when they were tried one at a time
                kept.seconds += seconds;
                if (sets.size() > 1 && i == 0) continue;
                String note = names + " of " + their + "'s " + are + " dead whatever is played first and apart from the group, and " + (gone.size() == 1 ? "stays" : "stay")
                        + " all the same: " + why;
                e.notes.add(note);
                kept.notes.add(note);
            }
        }
        return kept;
    }

    // the cut made simpler (Simplify): the group's stones that hold no liberty of their own
    // become stones of the wall, and the wall is made again round what is left. like the
    // stones left out by tidy this is only proposed by where the stones stand: the simpler
    // cut is checked as it is, and takes the place of the first when it reads as the first
    // did and has fewer stones. otherwise the cut stays as it was, with a note that says why.
    //
    // e: the cut, which becomes the one that is kept. first: the check of e as it is. most: as
    // for check. returns the check of the cut that is kept. a cut that is no problem as it is,
    // or was changed by hand, is left alone.
    //
    // New positions already have the wall trimmed. For a saved position
    // from an older scan, deal with its extra layer before editing the fight.
    public Result simpler(Extraction e, Result first, int most) throws Exception {
        if (!Simplify.on(props) || first == null || e.from == null) return first;
        if (rank(first) == 0 || first.working.isEmpty()) return first;
        Simplify simplify = new Simplify(props);
        boolean allowOutside = first.plain && first.partial.isEmpty() && !e.byHand() && e.enclosed && !e.open
                && Boolean.parseBoolean(props.getProperty("fromgame.simplify_outside", "true"));
        if (allowOutside) {
            Extraction thin = simplify.thinWall(e);
            if (thin != null) {
                return tryOutside(e, first, thin, "trim " + EnclosedCut.names(thin.trimmed), true);
            }
        }
        if (allowOutside && first.clumps != null) {
            // Only spend an extra reading on the largest saving.
            Extraction best = null;
            Point shared = null;
            for (Clutter.Clump clump : first.clumps) {
                Extraction proposal = simplify.close(e, clump);
                if (proposal == null || (best != null && proposal.stones() >= best.stones())) continue;
                best = proposal;
                shared = clump.sharedLiberty();
            }
            if (best != null) {
                Result closed = tryOutside(e, first, best, "close the wall beyond " + Engine.gtp(shared), false);
                if (closed != first) return closed;
            }
        }
        return turnTails(e, first, simplify.propose(e), most);
    }

    private Result turnTails(Extraction e, Result first, Extraction smaller, int most) throws Exception {
        if (smaller == null) return first;
        String their = Intersection.color2name(GameRecord.other(e.attacker()), true).toLowerCase();
        String wall = Intersection.color2name(e.attacker(), true).toLowerCase();
        // the stones of the group's that are gone: the ones that are wall stones now, and the
        // ones the wall did not need there either
        List<Point> gone = new ArrayList<>(), walls = new ArrayList<>(smaller.turned);
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (e.inside[x][y] && e.stone(x, y) != Intersection.EMPTY && !smaller.inside[x][y]) gone.add(new Point(x, y));
            }
        Result second = once(smaller, most);
        second.clumps = new Clutter(props).clumps(smaller, second.looks, second.working);
        String why = differs(first, second);
        if (why == null) why = answered(e, first, smaller, second);
        String names = EnclosedCut.names(gone), hold = gone.size() == 1 ? "holds" : "hold";
        if (why == null) {
            String note;
            synchronized (e) {
                int before = e.stones();
                e.take(smaller);
                note = names + " of " + their + "'s " + hold + " no liberty of " + (gone.size() == 1 ? "its" : "their") + " own: the problem has "
                        + (walls.isEmpty() ? "none of them" : wall + "'s wall there (" + EnclosedCut.names(walls) + ")") + ", and the wall is made again round what is left ("
                        + before + " stones before, " + e.stones() + " now). The problem reads the same";
                e.notes.add(note);
            }
            second.notes.add(note);
            second.seconds += first.seconds;
            return second;
        }
        String note = names + " of " + their + "'s " + hold + " no liberty of " + (gone.size() == 1 ? "its" : "their") + " own and " + (gone.size() == 1 ? "stays" : "stay")
                + " all the same: " + why.replace("without them", "with the wall there");
        e.notes.add(note);
        first.notes.add(note);
        first.seconds += second.seconds;
        return first;
    }

    // Keep the original until the proposed board has passed both comparisons.
    private Result tryOutside(Extraction e, Result first, Extraction smaller, String change, boolean wallOnly) throws Exception {
        if (Boolean.parseBoolean(props.getProperty("simpler", "false"))) {
            System.out.println("trying to " + change + ", " + smaller.stones() + " stones:");
            System.out.println(smaller.alone());
        }
        Result second = once(smaller, wallOnly ? 0 : first.working.size());
        String why = differs(first, second);
        // On a pure exterior trim the original and new cuts can get completely
        // different artificial surroundings. If only the stakes disagree, hold
        // the surrounding stones constant and recompute the whole reading.
        // Both frames must still agree on the first moves and replies.
        if (wallOnly && !second.stakesOwn.isEmpty() && !new HashSet<>(second.stakesOwn).equals(new HashSet<>(e.stakes))
                && first.moveVerdict.equals(second.moveVerdict)
                && second.plain && second.partial.isEmpty()
                && new HashSet<>(second.working).equals(new HashSet<>(first.working))
                && answered(e, first, smaller, second) == null) {
            Result fixed = once(smaller, first.working.size(), first.own);
            fixed.seconds += second.seconds;
            fixed.notes.add("the automatic frame changed the stones at stake to " + EnclosedCut.names(second.stakesOwn)
                    + ". Rechecked the thinner wall in the original surroundings");
            second = fixed;
            why = differs(first, second);
        }
        if (why == null) why = answered(e, first, smaller, second);
        if (why != null) {
            String reason = why;
            for (String note : second.notes) if (note.startsWith("the stones at stake differ")) reason = note;
            first.notes.add("did not " + change + ": " + reason);
            first.seconds += second.seconds;
            return first;
        }
        String note = "can " + change + ", keeping the same stones at stake and answers ("
                + e.stones() + " stones before, " + smaller.stones() + " now)";
        second.clumps = new Clutter(props).clumps(smaller, second.looks, second.working);
        smaller.notes.add(note);
        synchronized (e) {
            e.take(smaller);
        }
        second.notes.add(note);
        second.seconds += first.seconds;
        return second;
    }

    // one move deeper than the first moves: after each first move that works, every point
    // inside as the opponent's answer, read on both cuts. where the one has the solver still
    // getting there and the other has it failing, the simpler cut is another problem: said,
    // or null when they agree everywhere. the first moves alone would not show a wall stone
    // that changes what the opponent can do after the right move. a reading that is unclear
    // on either cut says nothing (the solver is to move in these, and katago then gambles on
    // a ko where it is a little behind). costs two short readings for every point inside
    private String answered(Extraction was, Result first, Extraction now, Result second) throws Exception {
        if (first.own == null || second.own == null) return null;
        for (String move : second.working) {
            for (int y = 0; y < 19; y++)
                for (int x = 0; x < 19; x++) {
                    if (!now.inside[x][y] || now.stone(x, y) != Intersection.EMPTY) continue;
                    String answer = Intersection.toGTPloc(x, y, 19);
                    if (answer.equals(move)) continue;
                    String[] line = {move, answer};
                    String a = reads(was, first.own, line, tryVisits), b = reads(now, second.own, line, tryVisits);
                    if ((a.equals("works") && b.equals("fails")) || (a.equals("fails") && b.equals("works"))) {
                        return "with the wall there " + move + " " + answer + " " + b + " for " + Intersection.color2name(now.solver, true).toLowerCase()
                                + ", and as the cut was it " + a;
                    }
                }
        }
        return null;
    }

    // how a cut made smaller reads differently from the cut it was made from, or null when it
    // reads the same: the game's problem as much as it was, the same first moves working, a
    // result as plain, and no second-best first move that was not there before
    private static String differs(Result was, Result now) {
        if (rank(now) < rank(was)) return "without them " + now.said();
        if (!new java.util.HashSet<>(now.working).equals(new java.util.HashSet<>(was.working))) {
            return "without them other first moves work (" + (now.working.isEmpty() ? "none" : String.join(" ", now.working)) + ", not " + String.join(" ", was.working) + ")";
        }
        if (was.plain && !now.plain) return "without them the result is not plain";
        if (was.partial.isEmpty() && !now.partial.isEmpty()) return "without them a second-best first move still gets most of the group (" + String.join(", ", now.partial) + ")";
        return null;
    }

    private Result once(Extraction e, int most) throws Exception {
        return once(e, most, null);
    }

    private Result once(Extraction e, int most, IsolatedProblem reference) throws Exception {
        long started = System.currentTimeMillis();
        Result out = new Result();
        LocalRead r = e.local;
        if (r == null) throw new IllegalStateException("the cut was not made from a fight read on the game's board");
        Assessment a = r.a;
        IsolatedProblem iso = reference == null ? alone(e) : GameFrame.sameSurroundings(props, brain, e, reference);
        out.own = iso;
        out.notes.addAll(iso.warnings);
        out.looks.add(new Clutter.Look("the best move", iso.solvedKar));
        out.looks.add(new Clutter.Look("a pass", iso.passKar));
        NodeAnalyzer na = new NodeAnalyzer(props);
        KataAnalysisResult root = na.analyzeNode(brain, iso.problem, visits, near, true, iso.filledStones);
        if (root.isError()) throw new RuntimeException("root analysis failed: " + root.error);
        out.bestOwn = first(root);
        out.bestGame = r.best;
        out.stakesGame.addAll(e.stakes);
        // whole chains, as the game's are
        boolean[][] seen = new boolean[19][19];
        for (Point s : iso.stakes) {
            if (seen[s.x][s.y]) continue;
            out.stakesOwn.addAll(chain(iso.problem.board, s, seen));
        }
        int sign = a.sign;
        if (most > 0 && !new java.util.HashSet<>(out.stakesOwn).equals(new java.util.HashSet<>(out.stakesGame))) {
            out.notes.add("the stones at stake differ: on the game's board " + EnclosedCut.names(out.stakesGame) + ", on its own " + EnclosedCut.names(out.stakesOwn));
            out.verdict = "different";
            out.plain = true;
            out.seconds = (System.currentTimeMillis() - started) / 1000;
            return out;
        }

        // what the stones at stake come to on each board with the best move and with a pass
        double gameSolved = 0, gamePass = 0, ownSolved = 0, ownPass = 0;
        for (Point s : e.stakes) {
            gameSolved += r.own(r.solved, s.x, s.y);
            gamePass += r.own(r.pass, s.x, s.y);
            ownSolved += sign * iso.solvedKar.ownership.get(s.x + s.y * 19);
            ownPass += sign * iso.passKar.ownership.get(s.x + s.y * 19);
        }
        int n = e.stakes.size();
        out.plain = true;
        double gs = held(e, r.solved), gp = held(e, r.pass), os = held(e, iso.solvedKar), op = held(e, iso.passKar);
        if (Math.min(Math.min(gs, gp), Math.min(os, op)) < 0.7) {
            out.plain = false;
            out.notes.add(String.format("the result is not plain: the stones at stake are %.0f%% settled after the best move and %.0f%% after a pass"
                    + " on the game's board, %.0f%% and %.0f%% on its own (a ko, a seki or stones that get out leave them in between)", gs * 100, gp * 100, os * 100, op * 100));
        }
        for (String[] line : new String[][]{{"the game's board", ko(a.board, a.mover, pv(r.root))}, {"the game's board after a pass", ko(a.board, GameRecord.other(a.mover), pv(r.pass))},
                {"its own", ko(iso.problem.board, a.mover, pv(root), e.region)}}) {
            if (line[1] == null) continue;
            out.plain = false;
            out.notes.add("katago's line on " + line[0] + " takes a ko at " + line[1]);
        }

        // the first moves worth a look
        Set<String> tries = new LinkedHashSet<>();
        if (!r.best.equalsIgnoreCase("pass")) tries.add(r.best);
        if (!out.bestOwn.equalsIgnoreCase("pass")) tries.add(out.bestOwn);
        Point played = a.game.point(a.turn);
        if (played != null) tries.add(Intersection.toGTPloc(played.x, played.y, 19));
        List<MoveInfo> g = sorted(r.root), o = sorted(root);
        for (int i = 0; i < Math.max(g.size(), o.size()) && tries.size() < most; i++) {
            if (i < g.size() && !g.get(i).move.equalsIgnoreCase("pass")) tries.add(g.get(i).move);
            if (i < o.size() && !o.get(i).move.equalsIgnoreCase("pass") && tries.size() < most) tries.add(o.get(i).move);
        }
        // a move that works on one board and not on the other. one that works only in the
        // game was helped by something the cut leaves out or closes, and the cut is a simpler
        // problem for it; one that works only on its own is an answer the game does not have
        List<Map<String, Object>> onlyGame = new ArrayList<>(), onlyOwn = new ArrayList<>();
        for (String move : tries) {
            if (most > 0 && out.working.size() > most) break;
            Point m = Intersection.gtp2point(move);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("move", move);
            String game = "-", own = "-";
            if (r.zone[m.x][m.y] && a.stone(m.x, m.y) == Intersection.EMPTY) {
                KataAnalysisResult after = r.after(move, tryVisits);
                double got = 0;
                for (Point s : e.stakes) got += r.own(after, s.x, s.y);
                game = verdict(got, gameSolved, gamePass);
                row.put("gameShare", share(got, gameSolved, gamePass));
                row.put("gameLine", String.join(" ", head(pv(after), 8)));
            }
            if (iso.problem.board.board[m.x][m.y].stone == Intersection.EMPTY && iso.problem.legalMove(m)) {
                Node tried = iso.problem.addBasicMove(m.x, m.y);
                KataAnalysisResult after = na.analyzeNode(brain, tried, tryVisits, near, true, iso.filledStones);
                iso.problem.removeChildNode(tried);
                if (!after.isError()) {
                    out.looks.add(new Clutter.Look(move, after));
                    double got = 0;
                    for (Point s : e.stakes) got += sign * after.ownership.get(s.x + s.y * 19);
                    own = verdict(got, ownSolved, ownPass);
                    mostOfIt(iso, after, move, row, out);
                    row.put("ownShare", share(got, ownSolved, ownPass));
                    row.put("ownLine", String.join(" ", head(pv(after), 8)));
                }
            }
            boolean agrees = game.equals("-") || own.equals("-") || game.equals("works") == own.equals("works");
            if (!agrees) (game.equals("works") ? onlyGame : onlyOwn).add(row);
            if (own.equals("works")) out.working.add(move);
            row.put("game", game);
            row.put("own", own);
            row.put("agrees", agrees);
            if (played != null && move.equals(Intersection.toGTPloc(played.x, played.y, 19))) row.put("what", "the game's move");
            out.moves.add(row);
        }

        // every other empty point inside, on the problem's own board: a problem has to say how
        // many answers it has, and katago's candidates are only the moves it thought of. one
        // that works there is then looked at on the game's board as well
        int others = 0, othersFail = 0;
        for (int y = 0; y < 19; y++)
            for (int x = 0; x < 19; x++) {
                String move = Intersection.toGTPloc(x, y, 19);
                Point m = new Point(x, y);
                if (most > 0 && out.working.size() > most) continue;
                if (!e.inside[x][y] || tries.contains(move) || iso.problem.board.board[x][y].stone != Intersection.EMPTY || !iso.problem.legalMove(m)) continue;
                others++;
                Node tried = iso.problem.addBasicMove(x, y);
                KataAnalysisResult after = na.analyzeNode(brain, tried, tryVisits, near, true, iso.filledStones);
                iso.problem.removeChildNode(tried);
                if (after.isError()) continue;
                out.looks.add(new Clutter.Look(move, after));
                double got = 0;
                for (Point s : e.stakes) got += sign * after.ownership.get(s.x + s.y * 19);
                String own = verdict(got, ownSolved, ownPass);
                if (own.equals("fails")) {
                    othersFail++;
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("move", move);
                row.put("ownShare", share(got, ownSolved, ownPass));
                row.put("ownLine", String.join(" ", head(pv(after), 8)));
                mostOfIt(iso, after, move, row, out);
                String game = "-";
                if (r.zone[x][y] && a.stone(x, y) == Intersection.EMPTY) {
                    KataAnalysisResult there = r.after(move, tryVisits);
                    double g2 = 0;
                    for (Point s : e.stakes) g2 += r.own(there, s.x, s.y);
                    game = verdict(g2, gameSolved, gamePass);
                    row.put("gameShare", share(g2, gameSolved, gamePass));
                    row.put("gameLine", String.join(" ", head(pv(there), 8)));
                }
                boolean agrees = game.equals("-") || game.equals("works") == own.equals("works");
                if (!agrees) (game.equals("works") ? onlyGame : onlyOwn).add(row);
                if (own.equals("works")) out.working.add(move);
                row.put("game", game);
                row.put("own", own);
                row.put("agrees", agrees);
                out.moves.add(row);
            }
        if (others > 0) {
            out.notes.add(othersFail == others ? "every other point inside was tried on its own too (" + others + "): none works"
                    : "of the other " + others + " points inside, tried on its own, " + othersFail + " fail");
        }

        if (!out.partial.isEmpty()) {
            out.notes.add(String.join(", ", out.partial) + (out.partial.size() == 1 ? " fails and still gets" : " fail and still get")
                    + " most of the group: a second-best result that is a kind of success, which makes this a vague problem");
        }
        boolean stakesSame = new java.util.HashSet<>(out.stakesOwn).equals(new java.util.HashSet<>(out.stakesGame));
        if (!stakesSame) out.notes.add("the stones at stake differ: on the game's board " + EnclosedCut.names(out.stakesGame) + ", on its own " + EnclosedCut.names(out.stakesOwn));
        if (!onlyOwn.isEmpty()) {
            out.notes.add(moves(onlyOwn) + (onlyOwn.size() == 1 ? " works" : " work") + " on its own and not on the game's board: the cut has an answer the game does not");
        }
        if (!onlyGame.isEmpty()) {
            // where the opponent answers them in the game says what helped
            Set<String> answers = new LinkedHashSet<>();
            boolean outside = true;
            for (Map<String, Object> row : onlyGame) {
                String line = (String) row.get("gameLine");
                if (line == null || line.isBlank()) continue;
                String answer = line.split(" ")[0];
                if (answer.equalsIgnoreCase("pass")) continue;
                answers.add(answer);
                Point at = Intersection.gtp2point(answer);
                if (e.inside[at.x][at.y]) outside = false;
            }
            out.notes.add(moves(onlyGame) + (onlyGame.size() == 1 ? " works" : " work") + " on the game's board and not on its own"
                    + (answers.isEmpty() ? "" : ": in the game the answer to " + (onlyGame.size() == 1 ? "it" : "them") + " is " + String.join(" or ", answers)
                    + (outside ? ", outside the group, where the cut has a wall stone or nothing to defend" : "")));
        }
        boolean bests = out.bestOwn.equals(out.bestGame) || out.working.contains(out.bestGame);
        if (!bests) out.notes.add("the game's best move " + out.bestGame + " is not the answer on its own (" + out.bestOwn + " is)");
        if (out.working.size() > 1) out.notes.add("more than one first move works on its own: " + String.join(" ", out.working));
        if (out.working.isEmpty()) out.notes.add("no first move looked at works on its own");
        out.moveVerdict = !bests || !onlyOwn.isEmpty() || out.working.isEmpty() ? "different" : onlyGame.isEmpty() ? "same" : "simpler";
        out.verdict = n == 0 || !stakesSame ? "different" : out.moveVerdict;
        out.same = out.verdict.equals("same");
        out.seconds = (System.currentTimeMillis() - started) / 1000;
        return out;
    }

    private static String moves(List<Map<String, Object>> rows) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> row : rows) out.add((String) row.get("move"));
        return String.join(" ", out);
    }

    // how settled the stones at stake are in a look, 0 to 1: how far each is one side's or
    // the other's, on average
    private static double held(Extraction e, KataAnalysisResult k) {
        double sum = 0;
        for (Point s : e.stakes) sum += Math.abs(k.ownership.get(s.x + s.y * 19));
        return sum / Math.max(1, e.stakes.size());
    }

    // whether a move of the solver's fails and still gets most of the group, on the problem's
    // own board (after: the position after it, the opponent to move): by the tree's own judge
    // it leaves the solver short of more stones at stake than a move that works may
    // (redo.status_stones, and never half of them), yet of the group's own stones (the side
    // whose life it is) more than half end as the best move leaves them. such a move is no
    // answer, and a solver who plays it has still saved or taken most of what there was: a
    // result the problem cannot call right or wrong plainly. how much it gets, or null
    private String mostOf(IsolatedProblem iso, KataAnalysisResult after) {
        if (after == null || after.isError() || after.ownership == null || iso.stakes.isEmpty()) return null;
        autoprob.validate.StatusJudge judge = new autoprob.validate.StatusJudge(iso, Integer.parseInt(props.getProperty("redo.status_stones", "2")));
        List<String> missed = judge.missed(after);
        int allowed = Math.min(Integer.parseInt(props.getProperty("redo.status_stones", "2")), (iso.stakes.size() - 1) / 2);
        if (missed.size() <= allowed) return null;
        int groupColor = autoprob.validate.StatusJudge.kills(iso) ? GameRecord.other(iso.solverColor) : iso.solverColor;
        int group = 0, kept = 0;
        for (Point s : iso.stakes) {
            if (iso.problem.board.board[s.x][s.y].stone != groupColor) continue;
            group++;
            if (!missed.contains(Intersection.toGTPloc(s.x, s.y, 19))) kept++;
        }
        return group == 0 || kept * 2 <= group ? null : kept + " of the group's " + group + " stones";
    }

    // the same of a first move: noted on the move's row and in the result (partial)
    private void mostOfIt(IsolatedProblem iso, KataAnalysisResult after, String move, Map<String, Object> row, Result out) {
        String what = mostOf(iso, after);
        if (what == null) return;
        row.put("mostOfIt", what);
        String said = move + " (" + what + ")";
        if (!out.partial.contains(said)) out.partial.add(said);
    }

    // the same one move deeper: after each first move that works, the opponent's likeliest
    // replies (katago's first fromgame.partial_replies inside the problem), and after each of
    // those the solver's likeliest replies (its first fromgame.partial_answers), each read
    // with the opponent to move. the lines whose last move fails and still gets most of the
    // group. the first moves alone do not show it: at 2010-02-23-325 after move 172 white's P11
    // is the only first move and every other fails outright, but after P11, black P8 white has
    // to play R8, and N12, O7 and P7 there still save 11 of the 15 stones (the four below
    // go). the user skipped that candidate for it. costs up to replies times answers short
    // readings for each first move: a minute or two, so only a search asks, of a cut that has
    // passed everything else
    public List<String> deeper(Extraction e, Result r) throws Exception {
        return deeper(e, r, new ArrayList<>());
    }

    List<String> deeper(Extraction e, Result r, List<List<String>> partialLines) throws Exception {
        List<String> out = new ArrayList<>();
        IsolatedProblem iso = r.own;
        if (iso == null || r.working.isEmpty()) return out;
        int replies = Integer.parseInt(props.getProperty("fromgame.partial_replies", "6"));
        int answers = Integer.parseInt(props.getProperty("fromgame.partial_answers", "5"));
        NodeAnalyzer na = new NodeAnalyzer(props);
        for (String first : r.working) {
            Point a = Intersection.gtp2point(first);
            if (iso.problem.board.board[a.x][a.y].stone != Intersection.EMPTY || !iso.problem.legalMove(a)) continue;
            Node n1 = iso.problem.addBasicMove(a.x, a.y);
            try {
                KataAnalysisResult k1 = na.analyzeNode(brain, n1, tryVisits, near, true, iso.filledStones);
                if (k1.isError()) continue;
                for (String reply : likely(e, n1, k1, replies)) {
                    Point b = Intersection.gtp2point(reply);
                    Node n2 = n1.addBasicMove(b.x, b.y);
                    KataAnalysisResult k2 = na.analyzeNode(brain, n2, tryVisits, near, true, iso.filledStones);
                    if (k2.isError()) continue;
                    for (String answer : likely(e, n2, k2, answers)) {
                        Point c = Intersection.gtp2point(answer);
                        Node n3 = n2.addBasicMove(c.x, c.y);
                        KataAnalysisResult k3 = na.analyzeNode(brain, n3, tryVisits, near, true, iso.filledStones);
                        String most = mostOf(iso, k3);
                        if (most != null) {
                            partialLines.add(List.of(first, reply, answer));
                            out.add(first + " " + reply + " " + answer + " (" + most + ")");
                        }
                    }
                }
            } finally {
                iso.problem.removeChildNode(n1);
            }
        }
        return out;
    }

    // katago's first moves at a position that are inside the problem and can be played
    private static List<String> likely(Extraction e, Node node, KataAnalysisResult k, int most) {
        List<MoveInfo> infos = new ArrayList<>(k.moveInfos);
        infos.sort(java.util.Comparator.comparingInt(mi -> mi.order == null ? Integer.MAX_VALUE : mi.order));
        List<String> out = new ArrayList<>();
        for (MoveInfo mi : infos) {
            if (out.size() >= most) break;
            if (mi.move == null || mi.move.equalsIgnoreCase("pass")) continue;
            Point p = Intersection.gtp2point(mi.move);
            if (!e.inside[p.x][p.y] || node.board.board[p.x][p.y].stone != Intersection.EMPTY || !node.legalMove(p)) continue;
            out.add(mi.move);
        }
        return out;
    }

    // where a move leaves the stones at stake, between a pass (0) and the best move (1)
    private static double share(double got, double solved, double pass) {
        if (Math.abs(solved - pass) < 1e-6) return 0;
        return Math.round((got - pass) / (solved - pass) * 100) / 100.0;
    }

    private static String verdict(double got, double solved, double pass) {
        double f = share(got, solved, pass);
        return f >= 0.7 ? "works" : f <= 0.3 ? "fails" : "unclear";
    }

    private static String first(KataAnalysisResult k) {
        for (MoveInfo mi : k.moveInfos) if (mi.order == 0) return mi.move;
        return "pass";
    }

    private static List<String> pv(KataAnalysisResult k) {
        for (MoveInfo mi : k.moveInfos) if (mi.order == 0 && mi.pv != null) return mi.pv;
        return List.of();
    }

    private static List<String> head(List<String> line, int most) {
        return line.subList(0, Math.min(most, line.size()));
    }

    private static List<MoveInfo> sorted(KataAnalysisResult k) {
        List<MoveInfo> out = new ArrayList<>(k.moveInfos);
        out.sort((p, q) -> Integer.compare(p.order, q.order));
        return out;
    }

    // the first move of a line that takes a ko, or null: a single stone captured by a stone
    // that could be taken back at once. the first ten moves are looked at
    static String ko(Board start, int color, List<String> line) throws Exception {
        return ko(start, color, line, null);
    }

    // On the isolated board, a ko in the artificial fill can occur after
    // play leaves the problem. Replay it, but only flag a ko if the capture
    // or recapture is in the cut (including its margin). The game board has
    // no artificial fill and the separate opponent-wins-every-ko check stays.
    private static String ko(Board start, int color, List<String> line, boolean[][] region) throws Exception {
        Board b = (Board) start.clone();
        int n = 0;
        for (String move : line) {
            if (n++ >= 10) break;
            if (move.equalsIgnoreCase("pass")) {
                color = GameRecord.other(color);
                continue;
            }
            Point p = Intersection.gtp2point(move);
            int before = count(b, GameRecord.other(color));
            if (!b.makeMove(p.x, p.y, color)) return null;
            int taken = before - count(b, GameRecord.other(color));
            if (taken == 1) {
                int friends = 0, libs = 0;
                boolean local = region == null || region[p.x][p.y];
                for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    int nx = p.x + d[0], ny = p.y + d[1];
                    if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19) continue;
                    if (b.board[nx][ny].stone == color) friends++;
                    if (b.board[nx][ny].stone == Intersection.EMPTY) {
                        libs++;
                        if (region != null && region[nx][ny]) local = true;
                    }
                }
                if (local && friends == 0 && libs == 1) return move;
            }
            color = GameRecord.other(color);
        }
        return null;
    }

    private static int count(Board b, int color) {
        int n = 0;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) if (b.board[x][y].stone == color) n++;
        return n;
    }

    private static List<Point> chain(Board b, Point start, boolean[][] seen) {
        int color = b.board[start.x][start.y].stone;
        List<Point> out = new ArrayList<>();
        java.util.ArrayDeque<Point> todo = new java.util.ArrayDeque<>();
        todo.add(start);
        seen[start.x][start.y] = true;
        while (!todo.isEmpty()) {
            Point p = todo.poll();
            out.add(p);
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int nx = p.x + d[0], ny = p.y + d[1];
                if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || seen[nx][ny] || b.board[nx][ny].stone != color) continue;
                seen[nx][ny] = true;
                todo.add(new Point(nx, ny));
            }
        }
        return out;
    }
}
