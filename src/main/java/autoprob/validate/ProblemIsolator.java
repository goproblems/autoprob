package autoprob.validate;

import java.awt.Point;
import java.text.DecimalFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import autoprob.KataBrain;
import autoprob.go.Board;
import autoprob.NodeAnalyzer;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.MoveInfo;

// takes a bare problem position and prepares it so katago can be effective at solving it:
// fills the rest of the board with static fortress stones, then balances komi so that
// the life and death result decides the game
public class ProblemIsolator {
    private static final DecimalFormat df = new DecimalFormat("0.00");
    private final Properties props;
    private final KataBrain brain;

    public static class IsolatedProblem {
        public Node problem; // fresh root with fortress board
        public Board filledStones = new Board(); // artificial stones we placed
        public int solverColor;
        public double komi;
        public KataAnalysisResult solvedKar; // analysis of the solved state (after the best first move)
        public KataAnalysisResult passKar;   // analysis after the solver passes
        public double targetLead; // black score the komi balance aims for with correct play
        public ArrayList<Point> stakes = new ArrayList<>(); // stones whose life depends on solving
        public ArrayList<String> warnings = new ArrayList<>();
        // with ko threats on: the points of the threat pattern, where the side to move may
        // play even though they are far from the problem, and whose threats they are
        public List<Point> threats = new ArrayList<>();
        public int threatColor;
        // the board people's play is asked on (the human policy net), when that is not the
        // problem's own: the same position in other surroundings, the same side to play. a
        // problem cut from a game is read behind walls, which is a board the net has never
        // seen, and asked about on the game's own. null for the problem's own board
        public Node humanRoot;
        private final java.util.Map<Node, Node> humanNodes = new java.util.IdentityHashMap<>();

        public boolean isFilled(int x, int y) {
            return filledStones.board[x][y].stone != Intersection.EMPTY;
        }

        // the node of the board people's play is asked on that holds the position of a node of
        // the problem's tree: the same moves played from humanRoot. the node itself when there
        // is no such board, or when a move cannot be played on it
        public Node humanNode(Node node) throws Exception {
            if (humanRoot == null) return node;
            if (node == problem) return humanRoot;
            Node known = humanNodes.get(node);
            if (known != null) return known;
            Node out = node;
            Point move = node.mom == null ? null : node.findMove();
            Node mom = node.mom == null ? null : humanNode(node.mom);
            if (move != null && mom != node.mom) {
                Node there = mom.getChildWithMove(move);
                boolean pass = move.x < 0 || move.x >= 19;
                if (there == null && (pass || mom.legalMove(move))) there = mom.addBasicMove(move.x, move.y);
                if (there != null) out = there;
            }
            humanNodes.put(node, out);
            return out;
        }
    }

    public ProblemIsolator(Properties props, KataBrain brain) {
        this.props = props;
        this.brain = brain;
    }

    // origRoot: parsed problem root, board holds the problem position, children define to-move
    public IsolatedProblem isolate(Node origRoot) throws Exception {
        IsolatedProblem iso = new IsolatedProblem();
        iso.solverColor = origRoot.getToMove();

        // fresh root with just the problem stones -- the original paths are excised
        Node problem = new Node(null);
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++)
                problem.board.board[x][y].stone = origRoot.board.board[x][y].stone;
        problem.defaultToMoveColor = iso.solverColor;
        problem.addXtraTag("PL", iso.solverColor == Intersection.BLACK ? "B" : "W");
        iso.problem = problem;

        // fill the rest of the board: balanced static stones, or with ko threats, katrain's
        // tsumego frame (its threat only works inside its own fill). threats for the solver
        // make a ko the solver starts count as won, as a problem whose answer is a ko intends;
        // threats for the opponent make a solver move that needs to win a ko fail, so a clean
        // answer comes out ahead of a ko
        int gap = Integer.parseInt(props.getProperty("redo.gap", "4"));
        if (Boolean.parseBoolean(props.getProperty("redo.ko_threats", "false"))) {
            boolean forOpponent = props.getProperty("redo.ko_threats_for", "solver").equals("opponent");
            int opponent = iso.solverColor == Intersection.BLACK ? Intersection.WHITE : Intersection.BLACK;
            int threatColor = forOpponent ? opponent : iso.solverColor;
            iso.threats = new TsumegoFrame().build(problem.board, gap, threatColor, 7.5, true, iso.filledStones);
            iso.threatColor = threatColor;
            System.out.println("tsumego frame with ko threats for " + Intersection.color2name(threatColor)
                    + (forOpponent ? " (the opponent)" : "")
                    + (iso.threats.isEmpty() ? ": WARNING, no room for the threat pattern" : ""));
            if (iso.threats.isEmpty()) iso.warnings.add("no room for the ko threat pattern");
        } else {
            new BalancedFortress().build(problem.board, gap, iso.filledStones);
        }

        balanceKomi(iso);
        calcStakes(iso);

        return iso;
    }

    // after a generation run discovered value the isolation baseline missed (score
    // drift), rebuild the stakes and komi from the solved end position of that run.
    // endNode holds the board after the generated line was played out.
    // returns true if the baseline actually moved: a mid-line drift can be a
    // transient capture-phase dip, in which case regenerating is a waste.
    public boolean recalibrate(IsolatedProblem iso, Node endNode) throws Exception {
        int visits = Integer.parseInt(props.getProperty("redo.visits_root", "2000"));
        double threshold = Double.parseDouble(props.getProperty("redo.stake_threshold", "1.3"));
        NodeAnalyzer na = new NodeAnalyzer(props);

        KataAnalysisResult karEnd = na.analyzeNode(brain, endNode, visits);
        if (karEnd.isError()) {
            throw new RuntimeException("recalibration end analysis failed: " + karEnd.error);
        }
        Node passNode = iso.problem.addBasicMove(19, 19);
        KataAnalysisResult karPass = na.analyzeNode(brain, passNode, visits);
        iso.problem.removeChildNode(passNode);
        if (karPass.isError()) {
            throw new RuntimeException("recalibration pass analysis failed: " + karPass.error);
        }

        iso.solvedKar = karEnd;
        iso.stakes.clear();
        StringBuilder sb = new StringBuilder();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (iso.problem.board.board[x][y].stone == Intersection.EMPTY) continue;
                if (iso.isFilled(x, y)) continue;
                double od = karEnd.ownership.get(x + y * 19) - karPass.ownership.get(x + y * 19);
                if (Math.abs(od) > threshold) {
                    iso.stakes.add(new Point(x, y));
                    if (sb.length() > 0) sb.append(" ");
                    sb.append(Intersection.toGTPloc(x, y, 19));
                }
            }
        if (iso.stakes.isEmpty()) {
            for (Point p : areaStakes(iso, karEnd, karPass, threshold)) {
                iso.stakes.add(p);
                if (sb.length() > 0) sb.append(" ");
                sb.append(Intersection.toGTPloc(p.x, p.y, 19));
            }
        }
        double drift = karEnd.blackScore() - iso.targetLead;
        setKomi(iso, iso.komi + drift);
        System.out.println("recalibrated: komi " + iso.komi + ", stakes (" + iso.stakes.size() + "): " + sb
                + ", end drift " + df.format(drift));
        return Math.abs(drift) > 5;
    }

    // what is at stake when the solver wins every ko. on a board without threats katago counts
    // a ko as won by whoever takes it first, so in a problem whose answer is a ko the opponent
    // takes first, its solved state leaves the stones the ko decides alive for the opponent,
    // and they never come out at stake: in gp-36582 only the two stones the answer cuts off
    // did, while the corner its ko kills stayed black. katago does not even play the line on
    // to the ko, since it expects the opponent to take it. so the solver's starts (see
    // koStarts: the author's own first moves and lines, which can only add to what is at
    // stake, never decide what a move comes to) are played out with the solver winning
    // every ko, and the one that gains the solver the most of the problem area is the solved
    // state. when it gains the solver more than katago's own solved state, the stones of the
    // group it decides join the ones katago found at stake, and it is the solved state from
    // then on. this also steadies the isolation: katago's search at the start does not
    // always find the answer (gp-10330, where some runs had only the solver's stones inside at
    // stake and not the group the answer kills)
    public void settleUnderKos(IsolatedProblem iso, RegimeWalker walker, List<List<String>> hints) throws Exception {
        if (iso.passKar == null || iso.passKar.isError()) return;
        KataAnalysisResult adopted = koStakes(iso, walker, hints);
        // komi balanced on the new solved state, the solver just ahead there, so that katago
        // plays for that result too. a wider margin was tried, halfway between the solved and
        // the failed position, so that points would not sway it: but then katago, ahead by far
        // whatever it does, takes a line through a ko it expects to win as readily as a clean
        // one, and the regime takes the ko away (gp-32711's T19 and gp-36582's S17 came out a
        // level lower). just ahead, keeping the status is what keeps it winning
        if (adopted == null) return;
        setKomi(iso, iso.komi + adopted.blackScore() - iso.targetLead);
        System.out.println("komi " + iso.komi + ", balanced on that");
    }

    // the solved state with the solver winning every ko, when it puts more at stake than
    // katago's own (the stakes are taken from it then), or null
    private KataAnalysisResult koStakes(IsolatedProblem iso, RegimeWalker walker, List<List<String>> hints) throws Exception {
        int visits = Integer.parseInt(props.getProperty("redo.visits_root", "2000"));
        double threshold = Double.parseDouble(props.getProperty("redo.stake_threshold", "1.3"));
        String color = IsolationRecord.colorLetter(iso.solverColor);
        List<String> top = new ArrayList<>();
        KataAnalysisResult root = walker.analyze(List.of(), visits);
        if (!root.isError() && root.moveInfos != null) {
            for (MoveInfo mi : root.moveInfos) {
                if (top.size() >= 4) break;
                if (!mi.move.equalsIgnoreCase("pass")) top.add(color + " " + mi.move);
            }
        }
        Set<List<String>> starts = koStarts(top, hints, color);
        boolean[][] zone = RegimeWalker.zone(iso);
        int sign = iso.solverColor == Intersection.BLACK ? 1 : -1;
        KataAnalysisResult best = null;
        String bestMove = null;
        double bestArea = Double.NEGATIVE_INFINITY;
        for (List<String> start : starts) {
            if (start.isEmpty() || !start.get(0).startsWith(color) || walker.legalPrefix(start) < start.size()) continue;
            RegimeWalker.Walk w = walker.walk(start, iso.solverColor, visits);
            if (w.kar() == null || w.kar().isError() || w.kar().ownership == null) continue;
            double area = 0;
            for (int x = 0; x < 19; x++)
                for (int y = 0; y < 19; y++) {
                    if (zone[x][y]) area += sign * w.kar().ownership.get(x + y * 19);
                }
            System.out.println("  with the solver winning every ko, " + String.join(" ", start) + " comes to " + df.format(area)
                    + " of the problem area (" + w.exchanges() + " ko" + (w.exchanges() == 1 ? "" : "s") + " won on the way)");
            if (area > bestArea) {
                bestArea = area;
                best = w.kar();
                bestMove = String.join(" ", start);
            }
        }
        if (best == null) return null;
        double solvedArea = 0;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (zone[x][y]) solvedArea += sign * iso.solvedKar.ownership.get(x + y * 19);
            }
        System.out.println("  katago's own solved state comes to " + df.format(solvedArea));
        if (bestArea <= solvedArea + threshold) return null; // no more than katago found on its own
        // what the line decides, by color: the group the ko is for is the bulk of it, and the
        // other side's stones in it are the means, captured on the way or given up, which a
        // different line may well do without (gp-62121, where the author's line captures
        // white's stones inside black's eye space as black lives)
        List<Point> swing = new ArrayList<>();
        int black = 0, white = 0;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                int stone = iso.problem.board.board[x][y].stone;
                if (stone == Intersection.EMPTY || iso.isFilled(x, y)) continue;
                double od = best.ownership.get(x + y * 19) - iso.passKar.ownership.get(x + y * 19);
                if (Math.abs(od) <= threshold) continue;
                swing.add(new Point(x, y));
                if (stone == Intersection.BLACK) black++;
                else white++;
            }
        int bulk = black >= white ? Intersection.BLACK : Intersection.WHITE;
        List<Point> stakes = new ArrayList<>(iso.stakes);
        for (Point p : swing) {
            if (iso.problem.board.board[p.x][p.y].stone == bulk && !stakes.contains(p)) stakes.add(p);
        }
        if (stakes.size() == iso.stakes.size()) {
            // nothing more is at stake. but the stones at stake may have been found another
            // way (the opponent's area swinging, as in a seki) while katago's own solved state
            // leaves them to the opponent, the answer missed or its ko lost: then this one,
            // where they go the solver's way, is the solved state all the same, and komi is
            // balanced on it. left on katago's, the solver starts far behind its target and
            // every level is read from a position the problem is not about (gp-60164: katago's
            // first move at the start did not kill, so nothing swung and white's six stones
            // came out at stake through their area; the author's lines kill them, 27 points
            // better than katago's solved state, and a first-line crawl came out as good as
            // the author's answer)
            int held = 0;
            for (Point s : iso.stakes) {
                if (sign * (best.ownership.get(s.x + s.y * 19) - iso.solvedKar.ownership.get(s.x + s.y * 19)) > threshold) held++;
            }
            if (held * 2 <= iso.stakes.size()) return null;
            iso.solvedKar = best;
            String note = "with the solver winning every ko (after " + bestMove + "), " + held + " of the " + iso.stakes.size()
                    + " stones at stake go the solver's way, where katago's own solved state leaves them to the opponent";
            System.out.println(note);
            iso.warnings.add(note);
            return best;
        }
        StringBuilder sb = new StringBuilder();
        for (Point p : stakes) {
            if (sb.length() > 0) sb.append(" ");
            sb.append(Intersection.toGTPloc(p.x, p.y, 19));
        }
        iso.stakes.clear();
        iso.stakes.addAll(stakes);
        iso.solvedKar = best;
        String note = "with the solver winning every ko (after " + bestMove + "), more is at stake: " + stakes.size()
                + " stones, " + sb;
        System.out.println(note);
        iso.warnings.add(note);
        return best;
    }

    // the starts played out with the solver winning every ko, for what may be at stake: the
    // author's own first moves, each on its own with katago's play after it, and the author's
    // lines as they stand. what a problem is about is what its answer decides, so a first move
    // the author does not play adds nothing to it: where one gains the solver more than the
    // author's answer does, it wins a fight the problem never asks for. in gp-61269, on its
    // 13x13 board, the author's L10 kills six stones with no ko, as katago's own solved state
    // has it, while M10 played first wins a ko four times over and takes six stones more;
    // with those at stake the author's answer came out a failure and K10, which review had
    // approved, with it. a ko won that often is only played out since the walker presses on
    // (RegimeWalker.pressOn). katago's own top first moves stand in where the problem gives no
    // line. top: katago's first moves at the start, best first, with their color
    static Set<List<String>> koStarts(List<String> top, List<List<String>> hints, String color) {
        Set<List<String>> starts = new LinkedHashSet<>();
        Set<String> own = new LinkedHashSet<>();
        for (List<String> h : hints) {
            if (!h.isEmpty() && h.get(0).startsWith(color)) own.add(h.get(0));
        }
        if (own.isEmpty()) {
            for (String m : top) starts.add(List.of(m));
            return starts;
        }
        // in katago's order where it has them, so that a tie goes the way it did
        for (String m : top) if (own.contains(m)) starts.add(List.of(m));
        for (String m : own) starts.add(List.of(m));
        starts.addAll(hints);
        return starts;
    }

    // adjust komi so that with correct play the solver is slightly ahead:
    // solving decides the game, and any slack move loses
    private void balanceKomi(IsolatedProblem iso) throws Exception {
        int visits = Integer.parseInt(props.getProperty("redo.balance_visits", "1500"));
        double margin = Double.parseDouble(props.getProperty("redo.komi_margin", "2.5"));
        iso.targetLead = (iso.solverColor == Intersection.BLACK) ? margin : -margin;
        NodeAnalyzer na = new NodeAnalyzer(props);

        KataAnalysisResult kar = na.analyzeNode(brain, iso.problem, visits);
        if (kar.isError()) {
            throw new RuntimeException("komi balance analysis failed: " + kar.error);
        }
        double lead = kar.blackScore(); // black perspective
        double oldKomi = 7.5; // fresh problem root has no KM tag yet
        setKomi(iso, oldKomi + (lead - iso.targetLead));
        System.out.println("komi balance: lead " + df.format(lead) + " at komi " + oldKomi
                + " -> komi " + iso.komi + " (solver " + Intersection.color2name(iso.solverColor) + ")");
    }

    private void setKomi(IsolatedProblem iso, double komi) {
        komi = Math.round(komi * 2.0) / 2.0;
        if (Math.abs(komi) > 150) {
            System.out.println("WARNING: clamping komi " + komi + " to katago limit, the game will not be balanced");
            komi = Math.copySign(150, komi);
        }
        iso.problem.setXtraTag("KM", String.valueOf(komi));
        iso.komi = komi;
    }

    // figure out which stones are at stake: compare the solved state with the solver
    // passing. the solved side is anchored on the position after the best first move,
    // where the search is concentrated -- a diffuse root analysis can miss a hard
    // tesuji entirely and make the whole group look unconditionally settled.
    // retries with more visits when the result looks inconsistent.
    private void calcStakes(IsolatedProblem iso) throws Exception {
        int visits = Integer.parseInt(props.getProperty("redo.visits_root", "2000"));
        int minStones = Integer.parseInt(props.getProperty("redo.threat_stones", "4"));
        double scoreSwing = calcStakesPass(iso, visits);
        if (iso.stakes.isEmpty() || (iso.stakes.size() < minStones && Math.abs(scoreSwing) > 10)) {
            System.out.println("stakes look inconsistent (" + iso.stakes.size() + " stones, swing "
                    + df.format(scoreSwing) + "), retrying with more visits");
            calcStakesPass(iso, visits * 2);
            if (!iso.stakes.isEmpty()) {
                iso.warnings.add("stakes only settled on deeper retry, consider higher redo.visits_root");
            }
        }
        if (iso.stakes.isEmpty()) areaStakes(iso);
        if (iso.stakes.isEmpty()) {
            String warning = "no stones seem to be at stake -- position may already be settled";
            System.out.println("WARNING: " + warning);
            iso.warnings.add(warning);
        }

        // the first komi balance ran on the root analysis; if the solved state scores
        // differently (root search missed the solution), rebalance on the solved state
        double drift = iso.solvedKar.blackScore() - iso.targetLead;
        if (Math.abs(drift) > 5) {
            setKomi(iso, iso.komi + drift);
            String note = "komi rebalanced by " + df.format(drift)
                    + " to " + iso.komi + ": root analysis missed part of the solution value";
            System.out.println(note);
            iso.warnings.add(note);
        }
    }

    // a seki takes the opponent's eye space but leaves its stones alive, so when the answer is
    // a seki no stone swings between the solved state and the solver passing, only the area
    // does: then the stakes are the opponent's stones whose area it is (gp-62860, where black's
    // E2 leaves white alive only in seki). the judge tells the seki from the opponent living
    // outright (StatusJudge.seki)
    private void areaStakes(IsolatedProblem iso) {
        double threshold = Double.parseDouble(props.getProperty("redo.stake_threshold", "1.3"));
        List<Point> stakes = areaStakes(iso, iso.solvedKar, iso.passKar, threshold);
        if (stakes.isEmpty()) return;
        iso.stakes.addAll(stakes);
        StringBuilder sb = new StringBuilder();
        for (Point p : stakes) {
            if (sb.length() > 0) sb.append(" ");
            sb.append(Intersection.toGTPloc(p.x, p.y, 19));
        }
        String note = "only the opponent's area swings, as in a seki: its stones around it are at stake ("
                + stakes.size() + "): " + sb;
        System.out.println(note);
        iso.warnings.add(note);
    }

    // the opponent's stones reached from the empty points the solver gains, through what the
    // opponent owns when the solver passes
    static List<Point> areaStakes(IsolatedProblem iso, KataAnalysisResult solved, KataAnalysisResult pass, double threshold) {
        List<Point> out = new ArrayList<>();
        if (solved == null || pass == null || solved.ownership == null || pass.ownership == null) return out;
        int sign = iso.solverColor == Intersection.BLACK ? 1 : -1;
        int opponent = iso.solverColor == Intersection.BLACK ? Intersection.WHITE : Intersection.BLACK;
        boolean[][] seen = new boolean[19][19];
        Deque<Point> todo = new ArrayDeque<>();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (iso.problem.board.board[x][y].stone != Intersection.EMPTY || iso.isFilled(x, y)) continue;
                if (sign * (solved.ownership.get(x + y * 19) - pass.ownership.get(x + y * 19)) <= threshold) continue;
                seen[x][y] = true;
                todo.add(new Point(x, y));
            }
        while (!todo.isEmpty()) {
            Point p = todo.poll();
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int x = p.x + d[0], y = p.y + d[1];
                if (x < 0 || y < 0 || x >= 19 || y >= 19 || seen[x][y] || iso.isFilled(x, y)) continue;
                if (sign * pass.ownership.get(x + y * 19) > -StatusJudge.OWNED) continue; // not the opponent's
                seen[x][y] = true;
                todo.add(new Point(x, y));
            }
        }
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (seen[x][y] && iso.problem.board.board[x][y].stone == opponent) out.add(new Point(x, y));
            }
        return out;
    }

    // returns the score swing between the solved state and the solver passing
    private double calcStakesPass(IsolatedProblem iso, int visits) throws Exception {
        double threshold = Double.parseDouble(props.getProperty("redo.stake_threshold", "1.3"));
        NodeAnalyzer na = new NodeAnalyzer(props);

        KataAnalysisResult karRoot = na.analyzeNode(brain, iso.problem, visits);
        if (karRoot.isError()) {
            throw new RuntimeException("root analysis failed: " + karRoot.error);
        }

        // anchor the solved state on the best first move
        KataAnalysisResult karSolved = karRoot;
        if (!karRoot.moveInfos.isEmpty() && !karRoot.moveInfos.get(0).move.equals("pass")) {
            Point m1 = Intersection.gtp2point(karRoot.moveInfos.get(0).move);
            Node tike = iso.problem.addBasicMove(m1.x, m1.y);
            KataAnalysisResult karMove = na.analyzeNode(brain, tike, visits);
            iso.problem.removeChildNode(tike);
            if (!karMove.isError()) {
                karSolved = karMove;
            }
        }
        iso.solvedKar = karSolved;

        Node passNode = iso.problem.addBasicMove(19, 19);
        KataAnalysisResult karPass = na.analyzeNode(brain, passNode, visits);
        iso.problem.removeChildNode(passNode);
        if (karPass.isError()) {
            throw new RuntimeException("pass analysis failed: " + karPass.error);
        }

        iso.passKar = karPass;
        iso.stakes.clear();
        StringBuilder sb = new StringBuilder();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (iso.problem.board.board[x][y].stone == Intersection.EMPTY) continue;
                if (iso.isFilled(x, y)) continue;
                double od = karSolved.ownership.get(x + y * 19) - karPass.ownership.get(x + y * 19);
                if (Math.abs(od) > threshold) {
                    iso.stakes.add(new Point(x, y));
                    if (sb.length() > 0) sb.append(" ");
                    sb.append(Intersection.toGTPloc(x, y, 19));
                }
            }
        System.out.println("stakes (" + iso.stakes.size() + "): " + sb);
        return karSolved.blackScore() - karPass.blackScore();
    }
}
