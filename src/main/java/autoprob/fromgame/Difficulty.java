package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import autoprob.KataBrain;
import autoprob.QueryBuilder;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.go.action.MoveAction;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.KataQuery;

// how hard a problem will be on the site: the level its solvers are likely to give it there,
// which goes into the sgf as DIFF.
//
// the site rates a problem like a player, from who solves it and who fails, so its level is
// the level of the players who solve it half the time. no one has tried a new problem, so
// the human net stands in for them. a player of a rank is taken to play every move the way
// the net says players of that rank do, kept to the points near the problem's stones (told
// to solve a problem nobody plays elsewhere) and to the problem's own board, which is what
// a solver on the site sees. the problem answers as its tree does, and it is solved when
// the line reaches RIGHT: a move the tree lacks fails, as it does on the site. that gives a
// chance of solving it for each rank on the ladder, from 20 kyu to 9 dan.
//
// the chances are not what players of those ranks would do: the net plays its first
// thought, a solver reads, and the site's ranks are not the ranks the net was taught.
// so the one number made of them (the mean over the ladder of the log-odds of solving) is
// turned into a level by a fit to problems the site has rated. the fit has a second term,
// the solver's own moves down the longest correct line: with the chance alone, problems
// with long lines came out two to three levels too easy, the more so the longer (what has
// to be read grows faster than the chance of guessing it falls). it counts by its logarithm:
// that fitted best, and the lines of a tree made here run as long as the tree's depth lets
// them, which must not be worth a level a move. the numbers are in the properties below, and
// docs/from-games.md says what they were fitted on and how far off the estimate is likely
// to be (cmd=game-diff-sample makes the sample).
public class Difficulty {
    // a position where the solver chooses: its moves in the tree and what they lead to
    public static class Position {
        public Node node;
        public final List<Move> moves = new ArrayList<>();
    }

    public static class Move {
        public Point at;
        // a RIGHT can be reached after it
        public boolean right;
        // RIGHT is on the move itself
        public boolean solved;
        public final List<Reply> replies = new ArrayList<>();
    }

    // an answer of the problem's to a move that is right so far
    public static class Reply {
        public Point at;
        public boolean choice, right, solved;
        // the position it leads to, or -1; cut: there was one, past the most that are looked at
        public int next = -1;
        public boolean cut;
    }

    public static class Estimate {
        // the site's level with a fraction: 0 is 30 kyu, 21.5 halfway through 9 kyu, 30 is 1 dan
        public double level;
        // as the site names it, and as DIFF has it: 9k, 2d
        public String rank;
        // the site's elo at that level
        public int elo;
        // the mean over the ladder of the log-odds of solving
        public double odds;
        // the solver's own moves down the longest correct line
        public int moves;
        public int positions;
        public boolean cut;
        // how far off the fit was on the problems it was made from, in levels (root mean square)
        public double error;
        // rank, solves: the chance a player who plays as the net says that rank does solves it
        public final List<Map<String, Object>> byRank = new ArrayList<>();
        // each position where the solver chooses: after (the moves that lead to it), right (the
        // share of each rank's play there that is on a move the tree has as right), most (the
        // points played most there, over the ranks, a * on the right ones)
        public final List<Map<String, Object>> where = new ArrayList<>();
    }

    private final KataBrain brain;
    private final String[] ranks;
    private final int near;
    private final double floor;
    private final int maxPositions;
    private final int symmetries;
    private final double base, perOdds, perLogMoves, error;

    public Difficulty(Properties props, KataBrain brain) {
        this.brain = brain;
        this.ranks = props.getProperty("fromgame.diff_ranks", String.join(",", ProblemBuilder.LADDER)).split(",");
        this.near = Integer.parseInt(props.getProperty("fromgame.diff_near", "2"));
        this.floor = Double.parseDouble(props.getProperty("fromgame.diff_floor", "0.002"));
        this.maxPositions = Integer.parseInt(props.getProperty("fromgame.diff_max_positions", "200"));
        this.symmetries = Integer.parseInt(props.getProperty("fromgame.diff_symmetries", "8"));
        this.base = Double.parseDouble(props.getProperty("fromgame.diff_base", "9.52"));
        this.perOdds = Double.parseDouble(props.getProperty("fromgame.diff_per_odds", "-2.83"));
        this.perLogMoves = Double.parseDouble(props.getProperty("fromgame.diff_per_log_moves", "4.88"));
        this.error = Double.parseDouble(props.getProperty("fromgame.diff_error", "6.1"));
    }

    // the problem as it will be posted: its stones on the board of the root, the tree below it
    public Estimate estimate(Node root) throws Exception {
        boolean[] cut = new boolean[1];
        List<Position> positions = positions(root, maxPositions, cut);
        double[][][] human = ask(brain, positions, ranks, null, symmetries);
        Estimate out = new Estimate();
        out.positions = positions.size();
        out.cut = cut[0];
        out.moves = moves(positions, 0, new boolean[positions.size()]);
        double sum = 0;
        for (int r = 0; r < ranks.length; r++) {
            double p = solves(positions, human, r, 0, new HashMap<>());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rank", ranks[r].trim());
            row.put("solves", Math.round(p * 1000) / 1000.0);
            out.byRank.add(row);
            double q = Math.min(1 - floor, Math.max(floor, p));
            sum += Math.log(q / (1 - q));
        }
        for (int i = 0; i < positions.size(); i++) out.where.add(where(positions.get(i), human[i]));
        out.odds = sum / ranks.length;
        out.level = Math.min(38.99, Math.max(0, base + perOdds * out.odds + perLogMoves * Math.log(Math.max(1, out.moves))));
        out.rank = name(out.level);
        out.elo = (int) Math.round(elo(out.level));
        out.error = error;
        return out;
    }

    // the positions where the solver chooses, nearest the start first: the start, and each
    // position after an answer of the problem's to a move that is right so far
    public static List<Position> positions(Node root, int max, boolean[] cut) {
        List<Position> out = new ArrayList<>();
        Map<Node, Integer> index = new HashMap<>();
        Position first = new Position();
        first.node = root;
        out.add(first);
        index.put(root, 0);
        for (int i = 0; i < out.size(); i++) {
            Position pos = out.get(i);
            for (Node kid : pos.node.babies) {
                Point m = point(kid);
                if (m == null || kid.notThis) continue;
                Move move = new Move();
                move.at = m;
                move.right = kid.searchForTheTruth();
                move.solved = kid.result == Intersection.RIGHT;
                pos.moves.add(move);
                if (!move.right || move.solved) continue;
                for (Node answer : kid.babies) {
                    Point r = point(answer);
                    if (r == null || answer.notThis) continue;
                    Reply reply = new Reply();
                    reply.at = r;
                    reply.choice = answer.isChoice;
                    reply.right = answer.searchForTheTruth();
                    reply.solved = answer.result == Intersection.RIGHT;
                    if (reply.right && !reply.solved && !answer.babies.isEmpty()) {
                        Integer known = index.get(answer);
                        if (known != null) reply.next = known;
                        else if (out.size() < max) {
                            reply.next = out.size();
                            Position next = new Position();
                            next.node = answer;
                            out.add(next);
                            index.put(answer, reply.next);
                        } else {
                            reply.cut = true;
                            if (cut != null) cut[0] = true;
                        }
                    }
                    move.replies.add(reply);
                }
            }
        }
        return out;
    }

    // what players of each rank play at each position: [position][rank][point], pass at 361.
    // an evaluation of the human net each, all sent before any is waited for, so that katago
    // batches them. katago: filled with its own policy at each position when given.
    // symmetries: katago looks at a position turned or mirrored at random, and what the net
    // says differs a little each way: the same problem came out up to 0.7 of a level apart
    // from one run to the next. with 8 it looks all eight ways and takes the mean
    public static double[][][] ask(KataBrain brain, List<Position> positions, String[] ranks, double[][] katago, int symmetries) throws Exception {
        QueryBuilder qb = new QueryBuilder();
        List<KataQuery> queries = new ArrayList<>();
        for (int i = 0; i < positions.size(); i++) {
            Node node = positions.get(i).node;
            for (String rank : ranks) {
                KataQuery q;
                if (node.mom == null) {
                    q = qb.buildQuery(node);
                    q.analyzeTurns = new ArrayList<>();
                    q.analyzeTurns.add(0);
                } else {
                    q = qb.buildQueryFromMom(node);
                }
                q.id = "diff" + i + "_" + rank.trim() + "_" + Math.random();
                q.maxVisits = 1;
                q.includePolicy = true;
                q.includeOwnership = false;
                q.includeOwnershipStdev = false;
                KataQuery.OverrideSettings o = new KataQuery.OverrideSettings();
                o.humanSLProfile = "preaz_" + rank.trim();
                if (symmetries > 1) o.rootNumSymmetriesToSample = symmetries;
                q.setOverrideSettings(o);
                brain.doQuery(q);
                queries.add(q);
            }
        }
        double[][][] out = new double[positions.size()][ranks.length][362];
        int at = 0;
        for (int i = 0; i < positions.size(); i++) {
            for (int r = 0; r < ranks.length; r++) {
                KataQuery q = queries.get(at++);
                KataAnalysisResult res = brain.getResult(q.id, q.analyzeTurns.get(0));
                if (res.isError()) throw new RuntimeException("katago: " + res.error);
                if (res.humanPolicy == null) throw new RuntimeException("no human policy in the answer: is kata.human_model set?");
                for (int k = 0; k < 362 && k < res.humanPolicy.size(); k++) out[i][r][k] = Math.max(0, res.humanPolicy.get(k));
                if (katago != null && r == 0 && res.policy != null) {
                    katago[i] = new double[362];
                    for (int k = 0; k < 362 && k < res.policy.size(); k++) katago[i][k] = Math.max(0, res.policy.get(k));
                }
            }
        }
        return out;
    }

    // the chance of solving the problem from a position on, for one rank: each of the solver's
    // moves drawn from what the rank plays near the problem, the problem answering with any
    // of its answers, each as likely as another (the ones marked as its choice, if any are)
    private double solves(List<Position> positions, double[][][] human, int rank, int i, Map<Integer, Double> known) {
        Double got = known.get(i);
        if (got != null) return got;
        // a line that comes back to a position it has been at solves nothing more
        known.put(i, 0.0);
        Position pos = positions.get(i);
        boolean[] area = area(pos);
        double total = 0;
        for (int k = 0; k < 361; k++) if (area[k]) total += human[i][rank][k];
        double out = 0;
        if (total > 0) {
            for (Move move : pos.moves) {
                if (!move.right) continue;
                double p = human[i][rank][move.at.x + move.at.y * 19] / total;
                if (p <= 0) continue;
                double v = 1;
                if (!move.solved) {
                    List<Reply> pick = new ArrayList<>();
                    for (Reply r : move.replies) if (r.choice) pick.add(r);
                    if (pick.isEmpty()) pick = move.replies;
                    if (!pick.isEmpty()) {
                        v = 0;
                        for (Reply r : pick) {
                            if (r.solved) v += 1;
                            else if (!r.right) v += 0;
                            else if (r.next >= 0) v += solves(positions, human, rank, r.next, known);
                            else v += 1;
                        }
                        v /= pick.size();
                    }
                }
                out += p * v;
            }
        }
        known.put(i, out);
        return out;
    }

    // what the ranks play at one position, for looking at where a problem's chance goes
    private Map<String, Object> where(Position pos, double[][] human) {
        boolean[] area = area(pos);
        List<String> after = new ArrayList<>();
        for (Node n = pos.node; n.mom != null; n = n.mom) {
            Point m = point(n);
            after.add(0, m == null ? "pass" : Intersection.toGTPloc(m.x, m.y, 19));
        }
        boolean[] right = new boolean[361];
        for (Move m : pos.moves) if (m.right) right[m.at.x + m.at.y * 19] = true;
        double[] mean = new double[361];
        List<Double> shares = new ArrayList<>();
        for (int r = 0; r < ranks.length; r++) {
            double total = 0, on = 0;
            for (int k = 0; k < 361; k++) if (area[k]) total += human[r][k];
            for (int k = 0; k < 361; k++) {
                if (!area[k] || total <= 0) continue;
                mean[k] += human[r][k] / total / ranks.length;
                if (right[k]) on += human[r][k] / total;
            }
            shares.add(Math.round(on * 1000) / 1000.0);
        }
        List<String> most = new ArrayList<>();
        for (Point p : Engine.likely(mean, 0.03)) {
            if (most.size() >= 6) break;
            most.add(Intersection.toGTPloc(p.x, p.y, 19) + (right[p.x + p.y * 19] ? "*" : "") + " " + Math.round(mean[p.x + p.y * 19] * 100) + "%");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("after", String.join(" ", after));
        out.put("right", shares);
        out.put("most", String.join(", ", most));
        return out;
    }

    // where a solver looks at a position: the empty points within a few lines of a stone, and
    // the tree's own moves there wherever they are
    private boolean[] area(Position pos) {
        boolean[] out = new boolean[361];
        Intersection[][] b = pos.node.board.board;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (b[x][y].stone == Intersection.EMPTY) continue;
                for (int dx = -near; dx <= near; dx++)
                    for (int dy = -near; dy <= near; dy++) {
                        int px = x + dx, py = y + dy;
                        if (px < 0 || px > 18 || py < 0 || py > 18) continue;
                        if (b[px][py].stone == Intersection.EMPTY) out[px + py * 19] = true;
                    }
            }
        for (Move m : pos.moves) out[m.at.x + m.at.y * 19] = true;
        return out;
    }

    // the solver's own moves down the longest correct line from a position
    private static int moves(List<Position> positions, int i, boolean[] on) {
        if (on[i]) return 0;
        on[i] = true;
        int best = 0;
        for (Move move : positions.get(i).moves) {
            if (!move.right) continue;
            int d = 1;
            if (!move.solved) {
                for (Reply r : move.replies) {
                    if (r.right && r.next >= 0) d = Math.max(d, 1 + moves(positions, r.next, on));
                }
            }
            best = Math.max(best, d);
        }
        on[i] = false;
        return best;
    }

    static Point point(Node n) {
        MoveAction ma = n.getMoveAction();
        if (ma == null || ma.loc == null) return null;
        if (ma.loc.x < 0 || ma.loc.x > 18 || ma.loc.y < 0 || ma.loc.y > 18) return null;
        return ma.loc;
    }

    // the site's levels (its elo.ts and EloLevelInterface): the elo each level starts at. 0 is
    // 30 kyu, 29 is 1 kyu, 30 is 1 dan, 38 is 9 dan. 28 points a level, with the first three
    // spread wider and the top four set by hand
    static double[] cutoffs() {
        double[] c = new double[39];
        for (int level = 1; level < 39; level++) {
            c[level] = level < 3 ? 700 - 3 * 70 + 28 * 3 + level * 70 : 700 + level * 28;
        }
        c[35] = 1730;
        c[36] = 1800;
        c[37] = 1930;
        c[38] = 2007;
        return c;
    }

    // a level as the site names it, the way DIFF has always had it: 9k, 2d
    public static String name(double level) {
        int l = (int) Math.max(0, Math.min(38, Math.floor(level)));
        return l < 30 ? (30 - l) + "k" : (l - 29) + "d";
    }

    public static double elo(double level) {
        double[] c = cutoffs();
        double l = Math.max(0, Math.min(38.99, level));
        int lo = (int) Math.floor(l);
        double hi = lo < 38 ? c[lo + 1] : c[38] + 77;
        return c[lo] + (l - lo) * (hi - c[lo]);
    }

    // an elo as a level with a fraction
    public static double level(double elo) {
        double[] c = cutoffs();
        if (elo >= c[38]) return 38 + Math.min(0.99, (elo - c[38]) / 77);
        for (int level = 37; level >= 0; level--) {
            if (elo >= c[level]) return level + (elo - c[level]) / (c[level + 1] - c[level]);
        }
        return 0;
    }
}
