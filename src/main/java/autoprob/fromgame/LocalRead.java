package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

import autoprob.go.Intersection;
import autoprob.katastruct.AllowMove;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.KataQuery;

// how one fight of a game's position reads when both sides play only there: on the game's
// own board, with its history, and every point away from the fight closed to both sides for
// the whole search.
//
// a look at the whole board (Assessment) says what the biggest thing on it is, and a game
// has more than one thing going on. in the game this was written on, black's group on the
// left lives or dies with who plays first, the game's move there killed it, and katago's
// whole-board look shows none of that: a fight at the top is worth more, so its best move
// is there, its move after a pass is there, and the group on the left is half alive in
// both. kept to the fight, the same position says plainly what the first move there is
// worth and to which stones.
//
// komi is set so that the fight decides the game (the mover just ahead with its best move),
// as the validator does for a problem on its own: far ahead or far behind, katago plays
// for other things than the life of a group.
//
// everything is from the mover's view, as in Assessment.
public class LocalRead {
    public final Assessment a;
    // where both sides may play
    public final boolean[][] zone = new boolean[19][19];
    public double komi;
    public KataAnalysisResult root;   // the mover to play, in the zone
    public KataAnalysisResult solved; // after the mover's best move there
    public KataAnalysisResult pass;   // after the mover passes
    public String best;               // that best move, or "pass"
    public final List<String> notes = new ArrayList<>();

    private final Engine engine;
    private final int visits;
    private final int depth;
    private List<String> outside;

    private LocalRead(Properties props, Engine engine, Assessment a) {
        this.a = a;
        this.engine = engine;
        this.visits = Integer.parseInt(props.getProperty("fromgame.local_visits", "2000"));
        this.depth = Integer.parseInt(props.getProperty("fromgame.local_depth", "60"));
    }

    // focus: the stones the fight is about. the zone is every point within dist lines of one
    // of them, or of a dead stone next to them: stones the game has given up lie where the
    // fight's moves are (a group short of liberties has its enemy's dead stones beside it)
    public static LocalRead read(Properties props, Engine engine, Assessment a, List<Point> focus) throws Exception {
        LocalRead r = new LocalRead(props, engine, a);
        int dist = Integer.parseInt(props.getProperty("fromgame.local_dist", "2"));
        List<Point> about = new ArrayList<>(focus);
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                int s = a.stone(x, y);
                if (s == Intersection.EMPTY || !near(focus, x, y, 2)) continue;
                // a stone is dead when the other side has it whoever moves first
                int own = s == Intersection.BLACK ? 1 : -1;
                double best = own * a.best.ownership.get(x + y * 19), passed = own * a.pass.ownership.get(x + y * 19);
                if (Math.max(best, passed) <= -0.3 && (best + passed) / 2 <= -0.5) about.add(new Point(x, y));
            }
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) r.zone[x][y] = near(about, x, y, dist);
        // out to an edge of the board that is within two lines: a fight that near the edge is
        // played on the edge too, and a side that may not answer there loses what it has (with
        // the top two lines closed, three moves in the corner each came out as saving the group)
        boolean[][] z = new boolean[19][19];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (!r.zone[x][y]) continue;
                z[x][y] = true;
                if (y <= 2) for (int k = 0; k < y; k++) z[x][k] = true;
                if (y >= 16) for (int k = y + 1; k < 19; k++) z[x][k] = true;
                if (x <= 2) for (int k = 0; k < x; k++) z[k][y] = true;
                if (x >= 16) for (int k = x + 1; k < 19; k++) z[k][y] = true;
            }
        for (int x = 0; x < 19; x++) r.zone[x] = z[x];
        r.run();
        return r;
    }

    static boolean near(List<Point> points, int x, int y, int dist) {
        for (Point p : points) if (Math.max(Math.abs(p.x - x), Math.abs(p.y - y)) <= dist) return true;
        return false;
    }

    private void run() throws Exception {
        outside = new ArrayList<>();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) if (!zone[x][y]) outside.add(Intersection.toGTPloc(x, y, 19));
        double margin = 2.5 * a.sign;
        komi = a.game.komi;
        KataAnalysisResult first = ask(null, visits);
        // black's lead moves one for one with komi
        komi = clamp(Math.round((komi + first.rootInfo.scoreLead - margin) * 2) / 2.0);
        root = ask(null, visits);
        best = "pass";
        for (autoprob.katastruct.MoveInfo mi : root.moveInfos) {
            if (mi.order == 0) best = mi.move;
        }
        String mover = Intersection.color2katagoname(a.mover);
        solved = best.equalsIgnoreCase("pass") ? root : ask(List.of(Arrays.asList(mover, best)), visits);
        pass = ask(List.of(Arrays.asList(mover, "pass")), visits);
    }

    private static double clamp(double komi) {
        return Math.max(-150, Math.min(150, komi));
    }

    // the position with more moves played on from it, both sides kept to the zone
    public KataAnalysisResult ask(List<List<String>> more, int v) throws Exception {
        KataQuery q = a.game.query(a.turn, more);
        q.komi = komi;
        q.maxVisits = v;
        q.avoidMoves = new ArrayList<>();
        for (String player : new String[]{"B", "W"}) {
            AllowMove am = new AllowMove();
            am.player = player;
            am.untilDepth = depth;
            am.moves = outside;
            q.avoidMoves.add(am);
        }
        return engine.ask(q);
    }

    // after one move of the mover's
    public KataAnalysisResult after(String gtp, int v) throws Exception {
        return ask(List.of(Arrays.asList(Intersection.color2katagoname(a.mover), gtp)), v);
    }

    public double own(KataAnalysisResult k, int x, int y) {
        return a.sign * k.ownership.get(x + y * 19);
    }

    // how much of a point moving first here gains the mover, 0 to 2
    public double swing(int x, int y) {
        return own(solved, x, y) - own(pass, x, y);
    }

    // the first moves of a line katago gives, as points: its best line from a look
    public static List<Point> line(KataAnalysisResult k, int most) {
        List<Point> out = new ArrayList<>();
        if (k == null || k.moveInfos == null) return out;
        for (autoprob.katastruct.MoveInfo mi : k.moveInfos) {
            if (mi.order != 0 || mi.pv == null) continue;
            for (String move : mi.pv) {
                if (out.size() >= most) break;
                if (move.equalsIgnoreCase("pass")) continue;
                out.add(Intersection.gtp2point(move));
            }
        }
        return out;
    }

    public String describe() {
        StringBuilder sb = new StringBuilder();
        String who = Intersection.color2name(a.mover, true).toLowerCase();
        sb.append(String.format("kept to the fight (komi %.1f): %s's best move %s, lead %.1f; after a pass %.1f%n", komi, who, best,
                a.sign * solved.rootInfo.scoreLead, a.sign * pass.rootInfo.scoreLead));
        sb.append("katago's moves there:\n");
        int n = 0;
        List<autoprob.katastruct.MoveInfo> infos = new ArrayList<>(root.moveInfos);
        infos.sort((p, q) -> Integer.compare(p.order, q.order));
        for (autoprob.katastruct.MoveInfo mi : infos) {
            if (n++ >= 8) break;
            sb.append(String.format("  %-4s visits %5d  lead %6.1f  prior %.3f", mi.move, mi.visits, a.sign * mi.scoreLead, mi.prior));
            if (mi.pv != null) sb.append("  pv ").append(String.join(" ", mi.pv.subList(0, Math.min(10, mi.pv.size()))));
            sb.append('\n');
        }
        for (autoprob.katastruct.MoveInfo mi : pass.moveInfos) {
            if (mi.order != 0 || mi.pv == null) continue;
            sb.append("  after a pass: ").append(String.join(" ", mi.pv.subList(0, Math.min(10, mi.pv.size())))).append('\n');
        }
        sb.append(a.picture("who owns what after the best move there (9 = the mover's):", (x, y) -> zone[x][y] ? own(solved, x, y) : 0, 1));
        sb.append(a.picture("who owns what after a pass:", (x, y) -> zone[x][y] ? own(pass, x, y) : 0, 1));
        sb.append(a.picture("what moving first there gains (9 = changes hands outright):", (x, y) -> zone[x][y] ? swing(x, y) : 0, 2));
        return sb.toString();
    }
}
