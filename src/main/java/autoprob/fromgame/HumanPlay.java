package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import autoprob.KataBrain;
import autoprob.NodeAnalyzer;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.validate.ProblemIsolator.IsolatedProblem;

// what people play at a position of a problem, from katago's human policy net: for each rank,
// how likely a player of that rank is to play each point, given that they play in the problem
// at all.
//
// the net answers for the whole board, and on the board of a real game most of what it
// expects is elsewhere: at the position this was written on, a 5 kyu plays the killing move
// one time in a thousand, because four times in five he plays on the other side of the board.
// someone solving the problem has been told where to look. so the policy is kept to the
// points where the problem is fought and scaled to add up to 1 there, and how much of the
// whole it was is kept beside it (local): where that is tiny the net had almost nothing to
// say about the problem, and what is left is rougher.
//
// where the problem is fought: near a stone at stake, near a move already played in the
// line, and at the points the solver plays anywhere in the correct tree (the same moves in
// another order are the first thing anyone tries). not near every stone the problem shows:
// a problem cut from a game shows stones at its edges that belong to other fights, and at
// the position this was written on the move people played most "in the problem" was an
// extension from two stones of a fight in the center.
public class HumanPlay {
    private final KataBrain brain;
    private final IsolatedProblem iso;
    private final NodeAnalyzer na;
    private final double near;
    private final Map<String, Local> known = new LinkedHashMap<>();
    // the points the solver plays anywhere in the correct tree
    private final Set<Point> solverPoints = new HashSet<>();

    // the human policy of one rank at one position, kept to the problem: by point, adding up
    // to 1, with the share of the whole board's policy that was in the problem
    public static class Local {
        public final double[] policy = new double[361];
        public double local;
        // katago's own policy at the position, kept to the problem the same way: what a strong
        // player's eye falls on first
        public final double[] katago = new double[361];

        public double at(Point p) {
            return policy[p.x + p.y * 19];
        }

        // the points played at least min of the time, most likely first
        public List<Point> likely(double min) {
            return Engine.likely(policy, min);
        }
    }

    public HumanPlay(Properties props, KataBrain brain, IsolatedProblem iso) {
        this.brain = brain;
        this.iso = iso;
        this.na = new NodeAnalyzer(props);
        this.near = Double.parseDouble(props.getProperty("redo.near_dist", "2.1"));
        this.shutInMost = Integer.parseInt(props.getProperty("fromgame.shut_in_points", "6"));
    }

    // for a group cut in its enclosure: the points inside it. nothing beyond them is where
    // the problem is fought, however near a stone at stake: on the game's board the nets
    // have moves on the far side of the wall (at the position this was added for katago's
    // policy gave a third to a move outside it, which went into the tree as a wrong first
    // move), and on the problem's own board nothing is there
    private boolean[][] within;
    // empty points the wall shuts in together with the inside ones, which the inside set
    // leaves out: that set is grown from the stones at stake over the points that change
    // hands and the points of katago's lines, and a point neither does is still one a move
    // can be played at. at the first problem found in the 2010 games, F11 and G11 lie under
    // the inside points F12 and G12 with white's wall on their other three sides; white's
    // stones that come in at F12 or G12 are joined to the wall through them, black's G11
    // cuts one off, and after E14 A18 G14 G12 F12 F17 it is a move that works. such a point
    // is in the problem like any inside one
    private boolean[][] shutIn = new boolean[19][19];
    // the most points a region may have and still be one the wall shuts in: past that it is
    // the open board round the problem
    private final int shutInMost;

    public void within(boolean[][] inside) {
        this.within = inside;
        this.shutIn = shutIn(inside);
        known.clear();
    }

    // the empty regions outside the inside set that touch it, are no bigger than shutInMost
    // and reach neither a stone of the frame's fill nor past that size
    private boolean[][] shutIn(boolean[][] inside) {
        boolean[][] out = new boolean[19][19];
        boolean[][] seen = new boolean[19][19];
        autoprob.go.Intersection[][] board = iso.problem.board.board;
        for (int x0 = 0; x0 < 19; x0++)
            for (int y0 = 0; y0 < 19; y0++) {
                if (seen[x0][y0] || inside[x0][y0] || board[x0][y0].stone != Intersection.EMPTY) continue;
                List<Point> region = new ArrayList<>();
                java.util.ArrayDeque<Point> todo = new java.util.ArrayDeque<>();
                todo.add(new Point(x0, y0));
                seen[x0][y0] = true;
                boolean touches = false, open = false;
                while (!todo.isEmpty()) {
                    Point p = todo.poll();
                    region.add(p);
                    for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                        int x = p.x + d[0], y = p.y + d[1];
                        if (x < 0 || y < 0 || x >= 19 || y >= 19) continue;
                        if (inside[x][y]) {
                            touches = true;
                        } else if (board[x][y].stone != Intersection.EMPTY) {
                            if (iso.isFilled(x, y)) open = true;
                        } else if (!seen[x][y]) {
                            seen[x][y] = true;
                            todo.add(new Point(x, y));
                        }
                    }
                }
                if (touches && !open && region.size() <= shutInMost) for (Point p : region) out[p.x][p.y] = true;
            }
        return out;
    }

    // the points the wall shuts in with the inside ones, for whoever reports them
    public List<Point> shutIn() {
        List<Point> out = new ArrayList<>();
        for (int y = 0; y < 19; y++)
            for (int x = 0; x < 19; x++) if (shutIn[x][y]) out.add(new Point(x, y));
        return out;
    }

    // the points the solver plays in the correct tree: part of the problem wherever they are
    public void solverPoints(Collection<Point> points) {
        solverPoints.addAll(points);
        known.clear();
    }

    public Local at(Node node, String rank) throws Exception {
        String key = autoprob.validate.DecisionFeatureExtractor.positionKey(node) + rank;
        Local known = this.known.get(key);
        if (known != null) return known;
        // asked on the game's board when the problem is read behind walls (IsolatedProblem.humanRoot)
        KataAnalysisResult kar = na.analyzeNode(brain, iso.humanNode(node), 1, null, rank.trim());
        if (kar.isError() || kar.humanPolicy == null) {
            throw new RuntimeException("no human policy: " + (kar.isError() ? kar.error : "is kata.human_model set?"));
        }
        Local out = new Local();
        double sum = 0, ksum = 0;
        for (int y = 0; y < 19; y++)
            for (int x = 0; x < 19; x++) {
                if (!inProblem(node, x, y)) continue;
                double p = Math.max(0, kar.humanPolicy.get(x + y * 19));
                out.policy[x + y * 19] = p;
                sum += p;
                if (kar.policy != null) {
                    double k = Math.max(0, kar.policy.get(x + y * 19));
                    out.katago[x + y * 19] = k;
                    ksum += k;
                }
            }
        out.local = sum;
        if (sum > 0) for (int i = 0; i < 361; i++) out.policy[i] /= sum;
        if (ksum > 0) for (int i = 0; i < 361; i++) out.katago[i] /= ksum;
        this.known.put(key, out);
        return out;
    }

    // for each point, the most any of the ranks plays it: a move is natural when players of
    // some rank the problem is for would play it
    public Local most(Node node, String[] ranks) throws Exception {
        Local out = new Local();
        for (String rank : ranks) {
            Local l = at(node, rank);
            out.local = Math.max(out.local, l.local);
            for (int i = 0; i < 361; i++) {
                out.policy[i] = Math.max(out.policy[i], l.policy[i]);
                out.katago[i] = l.katago[i];
            }
        }
        return out;
    }

    // an empty point where the problem is fought at this node
    public boolean inProblem(Node node, int x, int y) {
        if (node.board.board[x][y].stone != Intersection.EMPTY) return false;
        if (solverPoints.contains(new Point(x, y))) return true;
        if (within != null && !within[x][y] && !shutIn[x][y]) return false;
        int d = (int) Math.floor(near);
        for (Point s : iso.stakes) {
            if (node.board.board[s.x][s.y].stone != Intersection.EMPTY && Math.max(Math.abs(s.x - x), Math.abs(s.y - y)) <= d) return true;
        }
        for (Node n = node; n != null && n.mom != null; n = n.mom) {
            Point m = n.findMove();
            if (m != null && m.x >= 0 && m.x < 19 && Math.max(Math.abs(m.x - x), Math.abs(m.y - y)) <= d) return true;
        }
        return false;
    }

    // every empty point a move of the problem can be played at, at this node: for a group cut
    // in its enclosure the points inside it, however far from a stone at stake or from the
    // moves played, and the ones the solver plays in the correct tree; else the points the
    // problem is fought at. for trying every one of them, where what people play does not
    // come into it
    public List<Point> everyPoint(Node node) {
        List<Point> out = new ArrayList<>();
        for (int y = 0; y < 19; y++)
            for (int x = 0; x < 19; x++) {
                if (node.board.board[x][y].stone != Intersection.EMPTY) continue;
                Point p = new Point(x, y);
                if (within != null ? within[x][y] || shutIn[x][y] || solverPoints.contains(p) : inProblem(node, x, y)) out.add(p);
            }
        return out;
    }

    // the other empty points a move can be played at: within the near distance of a stone of
    // the problem (not of the frame's fill), which is where katago itself may play its first
    // move. for an enclosed group these lie round the outside of its wall, and a move there
    // is nearly always one the opponent need not answer; where the wall is thin it is part of
    // the fight (at the second problem found in the 2010 games white's wall has three
    // liberties, two of them outside, and the lines are played on them)
    public List<Point> nearPoints(Node node) {
        List<Point> every = everyPoint(node);
        List<Point> out = new ArrayList<>();
        int d = (int) Math.floor(near);
        for (int y = 0; y < 19; y++)
            for (int x = 0; x < 19; x++) {
                if (node.board.board[x][y].stone != Intersection.EMPTY) continue;
                Point p = new Point(x, y);
                if (every.contains(p)) continue;
                boolean by = false;
                for (int dx = -d; dx <= d && !by; dx++)
                    for (int dy = -d; dy <= d && !by; dy++) {
                        int sx = x + dx, sy = y + dy;
                        if (sx < 0 || sy < 0 || sx >= 19 || sy >= 19) continue;
                        if (node.board.board[sx][sy].stone != Intersection.EMPTY && !iso.isFilled(sx, sy)) by = true;
                    }
                if (by) out.add(p);
            }
        return out;
    }

    public List<Point> points(Node node) {
        List<Point> out = new ArrayList<>();
        for (int y = 0; y < 19; y++)
            for (int x = 0; x < 19; x++) if (inProblem(node, x, y)) out.add(new Point(x, y));
        return out;
    }
}
