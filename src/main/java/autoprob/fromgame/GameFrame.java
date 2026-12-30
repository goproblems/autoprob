package autoprob.fromgame;

import java.awt.Point;
import java.text.DecimalFormat;
import java.util.Properties;

import autoprob.KataBrain;
import autoprob.NodeAnalyzer;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.validate.ProblemIsolator;
import autoprob.validate.ProblemIsolator.IsolatedProblem;

// the board katago reads an extracted problem on. the validator's machinery works on an
// IsolatedProblem: the problem's stones, the stones around them that only frame it (the
// fill), a komi that makes the problem decide the game, and the stones at stake. there are
// three ways to frame a problem cut from a game:
//
// standalone: the problem's stones with the walls the game gives them and what stands behind
// the walls (ProblemFrame). nothing of the game is left but its verdict on the outside: the
// chains that ran out of the cut alive are joined to walls that live, the rest is the
// attacker's, and there is nowhere to play but in the problem. this is the problem as it
// is drawn and saved.
//
// inGame: the game's own board, with every stone the problem does not show as the fill. the
// surroundings are exactly the game's. moves are still looked for near the problem's stones
// only.
//
// fortress: the problem as drawn (its stones and its walls) behind the validator's fortress
// (ProblemIsolator), as the crawl reads the site's problems. the fortress is of one color:
// the walls of the other color are left to live on their own in its gap.
//
// enclosed: a problem cut as a group in its enclosure (EnclosedCut) has no walls, and is read
// behind the fortress like any problem of the site's. what people play is asked on the
// game's board all the same.
//
// a problem is cut well when it reads on its own as it does in the game.
public class GameFrame {
    private static final DecimalFormat df = new DecimalFormat("0.00");

    public static IsolatedProblem of(String frame, Properties props, KataBrain brain, Extraction e) throws Exception {
        switch (frame) {
            case "game":
                return inGame(props, brain, e);
            case "standalone":
                return standalone(props, brain, e);
            case "fortress":
                return fortress(props, brain, e);
            case "enclosed":
                return enclosed(props, brain, e);
            default:
                throw new IllegalArgumentException("no such frame: " + frame + " (game, standalone, enclosed or fortress)");
        }
    }

    public static IsolatedProblem fortress(Properties props, KataBrain brain, Extraction e) throws Exception {
        return new ProblemIsolator(room(props, e), brain).isolate(e.problemRoot());
    }

    // the room the fortress leaves around the problem, when the validator's is too much.
    //
    // the fortress keeps redo.gap (4) empty lines around the rectangle the problem's stones
    // lie in, and counts all of it for the side whose wall is round the group. the rest of
    // the board is filled for both sides so that the score comes out near even, and komi
    // makes up what is left. for the small problems of the site that works. a group cut from
    // a game with its enclosure fills a quarter of the board: with four lines round it there
    // is little board left to fill, the fill cannot make up for the room, and komi would
    // have to make up 150 points and more, which is as far as katago's komi goes. past that
    // one side has won whatever happens to the group, and the cut reads as nothing at stake.
    // of the first twenty cuts a search turned away as "not the game's problem", twelve had
    // the komi at that limit, and the one candidate it had found stood at 138.
    //
    // so the room is the most, from redo.gap down to one line, that the fill can balance to
    // within fromgame.frame_imbalance points (60), or failing that the room it balances
    // best. one line is the least: a wall on the points next to the problem's own stones
    // would take their liberties.
    static Properties room(Properties props, Extraction e) {
        int most = Integer.parseInt(props.getProperty("redo.gap", "4"));
        int limit = Integer.parseInt(props.getProperty("fromgame.frame_imbalance", "60"));
        int best = most, off = Integer.MAX_VALUE, first = -1;
        for (int gap = most; gap >= 1; gap--) {
            autoprob.validate.BalancedFortress fill = new autoprob.validate.BalancedFortress();
            fill.quiet = true;
            fill.build(e.problemRoot().board, gap, new autoprob.go.Board());
            if (gap == most) first = fill.imbalance;
            if (fill.imbalance < off) {
                best = gap;
                off = fill.imbalance;
            }
            if (fill.imbalance <= limit) break;
        }
        if (best == most) return props;
        System.out.println("the fortress keeps " + best + " line" + (best == 1 ? "" : "s") + " of room around the problem, not " + most
                + ": with " + most + " its fill is " + first + " points off balance, with " + best + " it is " + off);
        Properties p = new Properties();
        p.putAll(props);
        p.setProperty("redo.gap", String.valueOf(best));
        return p;
    }

    public static IsolatedProblem enclosed(Properties props, KataBrain brain, Extraction e) throws Exception {
        IsolatedProblem iso = fortress(props, brain, e);
        iso.humanRoot = gameBoard(e);
        return iso;
    }

    // the game's own position, the solver to play: the board people's play is asked on. where
    // the cut was changed by hand the same changes are made on it (Extraction.asked): the
    // game's board would be asked about a position the problem no longer is
    public static Node gameBoard(Extraction e) {
        Node game = new Node(null);
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) game.board.board[x][y].stone = e.asked(x, y);
        game.defaultToMoveColor = e.solver;
        game.addXtraTag("PL", e.solver == Intersection.BLACK ? "B" : "W");
        return game;
    }

    // what people play is asked on the game's board even so: the walls and what stands behind
    // them are nothing the human policy net has seen. on the first tree made behind walls
    // the moves it called natural were ones nobody plays in the real position, and the ones
    // people do try there were missing
    public static IsolatedProblem standalone(Properties props, KataBrain brain, Extraction e) throws Exception {
        IsolatedProblem iso = new IsolatedProblem();
        iso.problem = board(e, e.frame, iso);
        iso.humanRoot = board(e, e.board, null);
        settle(props, brain, iso, "on its own");
        return iso;
    }

    // For comparing two cuts that differ only by stones behind the wall.
    // Changing the outermost row can move the isolator's artificial stones.
    // Reuse only the fill, never the deleted stones or the old ownership.
    static IsolatedProblem sameSurroundings(Properties props, KataBrain brain, Extraction e,
                                            IsolatedProblem reference) throws Exception {
        IsolatedProblem iso = new IsolatedProblem();
        iso.problem = board(e, reference.filledStones, iso);
        settle(props, brain, iso, "with the original surroundings");
        return iso;
    }

    public static IsolatedProblem inGame(Properties props, KataBrain brain, Extraction e) throws Exception {
        IsolatedProblem iso = new IsolatedProblem();
        iso.problem = board(e, e.board, iso);
        settle(props, brain, iso, "in the game");
        return iso;
    }

    // the problem's stones, and around them every stone of the board given that is on a point
    // the problem has no stone on: the fill, when iso is there to take it
    private static Node board(Extraction e, autoprob.go.Board around, IsolatedProblem iso) {
        if (iso != null) iso.solverColor = e.solver;
        Node problem = new Node(null);
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                int own = e.stone(x, y), fill = around.board[x][y].stone;
                if (own != Intersection.EMPTY) {
                    problem.board.board[x][y].stone = own;
                } else if (fill != Intersection.EMPTY) {
                    problem.board.board[x][y].stone = fill;
                    if (iso != null) iso.filledStones.board[x][y].stone = fill;
                }
            }
        problem.defaultToMoveColor = e.solver;
        problem.addXtraTag("PL", e.solver == Intersection.BLACK ? "B" : "W");
        return problem;
    }

    // komi and stakes, as the isolator finds them for its fortress, but with every look
    // kept to the problem: on the game's board the best move anywhere may be far away
    private static void settle(Properties props, KataBrain brain, IsolatedProblem iso, String name) throws Exception {
        int visits = Integer.parseInt(props.getProperty("redo.visits_root", "2000"));
        double margin = Double.parseDouble(props.getProperty("redo.komi_margin", "2.5"));
        double threshold = Double.parseDouble(props.getProperty("redo.stake_threshold", "1.3"));
        double near = Double.parseDouble(props.getProperty("redo.near_dist", "2.1"));
        NodeAnalyzer na = new NodeAnalyzer(props);
        iso.targetLead = iso.solverColor == Intersection.BLACK ? margin : -margin;

        setKomi(iso, 7.5);
        KataAnalysisResult root = na.analyzeNode(brain, iso.problem, visits, near, true, iso.filledStones);
        if (root.isError()) throw new RuntimeException("root analysis failed: " + root.error);
        setKomi(iso, 7.5 + root.blackScore() - iso.targetLead);

        root = na.analyzeNode(brain, iso.problem, visits, near, true, iso.filledStones);
        if (root.isError()) throw new RuntimeException("root analysis failed: " + root.error);
        KataAnalysisResult solved = root;
        String first = root.moveInfos.isEmpty() ? "pass" : root.moveInfos.get(0).move;
        if (!first.equals("pass")) {
            Point p = Intersection.gtp2point(first);
            Node tike = iso.problem.addBasicMove(p.x, p.y);
            KataAnalysisResult after = na.analyzeNode(brain, tike, visits, near, true, iso.filledStones);
            iso.problem.removeChildNode(tike);
            if (!after.isError()) solved = after;
        }
        Node passNode = iso.problem.addBasicMove(19, 19);
        KataAnalysisResult pass = na.analyzeNode(brain, passNode, visits, near, true, iso.filledStones);
        iso.problem.removeChildNode(passNode);
        if (pass.isError()) throw new RuntimeException("pass analysis failed: " + pass.error);
        iso.solvedKar = solved;
        iso.passKar = pass;

        StringBuilder sb = new StringBuilder();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (iso.problem.board.board[x][y].stone == Intersection.EMPTY || iso.isFilled(x, y)) continue;
                double od = solved.ownership.get(x + y * 19) - pass.ownership.get(x + y * 19);
                if (Math.abs(od) > threshold) {
                    iso.stakes.add(new Point(x, y));
                    sb.append(sb.length() > 0 ? " " : "").append(Intersection.toGTPloc(x, y, 19));
                }
            }
        double drift = solved.blackScore() - iso.targetLead;
        if (Math.abs(drift) > 5) setKomi(iso, iso.komi + drift);
        System.out.println(name + ": best move " + first + ", komi " + iso.komi + ", stakes (" + iso.stakes.size() + "): " + sb
                + ", lead solved " + df.format(solved.blackScore()) + ", passed " + df.format(pass.blackScore()));
        if (iso.stakes.isEmpty()) iso.warnings.add("no stones seem to be at stake");
    }

    private static void setKomi(IsolatedProblem iso, double komi) {
        komi = Math.round(komi * 2.0) / 2.0;
        if (Math.abs(komi) > 150) komi = Math.copySign(150, komi);
        iso.problem.setXtraTag("KM", String.valueOf(komi));
        iso.komi = komi;
    }
}
