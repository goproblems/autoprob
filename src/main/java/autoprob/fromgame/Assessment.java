package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import autoprob.go.Board;
import autoprob.go.Intersection;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.MoveInfo;

// what katago makes of one position of a game, on the whole board with the game's own komi
// and history: with the side to move playing its best, with it passing, and after the move
// the game went on with. the difference between the first two is what is at stake in the
// position, and the difference between the first and the last is what the game's move gave up.
//
// everything here is from the mover's view: an ownership of 1 is the mover's point, -1 the
// opponent's, and a lead is the mover's.
public class Assessment {
    public final GameRecord game;
    public final int turn;
    public final int mover;
    public final int sign; // katago reports for black: this turns its numbers into the mover's
    public final Board board;

    public KataAnalysisResult best;   // the mover to play
    public KataAnalysisResult pass;   // the mover has passed, the opponent to play
    public KataAnalysisResult played; // after the game's move; null at the end of the game
    // the fight the position is taken to be about (ProblemExtractor.focus), and how it reads
    // with both sides kept to it; null when the position has none
    public ProblemExtractor.Focus focus;
    public LocalRead local;
    // what a player of each rank would play: the human policy by rank, over the points
    public final Map<String, double[]> human = new LinkedHashMap<>();

    public Assessment(GameRecord game, int turn) {
        this.game = game;
        this.turn = turn;
        this.mover = game.toMove(turn);
        this.sign = mover == Intersection.BLACK ? 1 : -1;
        this.board = game.at(turn).board;
    }

    public double own(KataAnalysisResult k, int x, int y) {
        return sign * k.ownership.get(x + y * 19);
    }

    public double lead(KataAnalysisResult k) {
        return sign * k.rootInfo.scoreLead;
    }

    // how much of a point moving first gains the mover, 0 to 2
    public double swing(int x, int y) {
        return own(best, x, y) - own(pass, x, y);
    }

    // whose a point is whoever moves first, from black's view: 1 black's, -1 white's. away
    // from what changes hands the two looks agree, and this is the game's verdict on a point
    public double blackOwn(int x, int y) {
        return (best.ownership.get(x + y * 19) + pass.ownership.get(x + y * 19)) / 2;
    }

    // how much of a point the game's move gave up against the best move, 0 to 2
    public double lost(int x, int y) {
        return played == null ? 0 : own(best, x, y) - own(played, x, y);
    }

    public int stone(int x, int y) {
        return board.board[x][y].stone;
    }

    // the points moving first is worth
    public double value() {
        return lead(best) - lead(pass);
    }

    // the points the game's move lost
    public double loss() {
        return played == null ? 0 : lead(best) - lead(played);
    }

    public double humanPolicy(String rank, Point p) {
        double[] h = human.get(rank);
        return h == null ? 0 : h[p.x + p.y * 19];
    }

    // the stones whose owner changes with who moves first, by at least min of the 2 a stone
    // can change
    public List<Point> swingStones(double min) {
        List<Point> out = new ArrayList<>();
        for (int y = 0; y < 19; y++)
            for (int x = 0; x < 19; x++) {
                if (stone(x, y) != Intersection.EMPTY && Math.abs(swing(x, y)) >= min) out.add(new Point(x, y));
            }
        return out;
    }

    // a board of numbers for the console: v gives each point's value, shown from 0 to 9 for
    // 0 to top, stones and empty points alike. stones are X and O where the value rounds to 0
    public String picture(String title, Value v, double top) {
        StringBuilder sb = new StringBuilder(title).append('\n');
        sb.append("    A B C D E F G H J K L M N O P Q R S T\n");
        for (int y = 0; y < 19; y++) {
            sb.append(String.format("%3d ", 19 - y));
            for (int x = 0; x < 19; x++) {
                int s = stone(x, y);
                double val = v.at(x, y);
                int d = (int) Math.round(Math.min(1, Math.abs(val) / top) * 9);
                char c;
                if (d == 0) c = s == Intersection.BLACK ? 'X' : s == Intersection.WHITE ? 'O' : '.';
                else c = (char) ('0' + d);
                sb.append(c).append(val < 0 && d > 0 ? '-' : ' ');
            }
            sb.append(19 - y).append('\n');
        }
        return sb.toString();
    }

    public interface Value {
        double at(int x, int y);
    }

    public String describe() {
        StringBuilder sb = new StringBuilder();
        String who = Intersection.color2name(mover, true);
        sb.append(game.name).append(", turn ").append(turn).append(": ").append(who).append(" to play, komi ")
                .append(game.komi).append(" (").append(game.rules).append(")\n");
        List<String> gm = game.move(turn);
        sb.append(String.format("lead for %s: best %.1f, after a pass %.1f (moving first is worth %.1f)", who.toLowerCase(),
                lead(best), lead(pass), value()));
        if (played != null) sb.append(String.format(", after the game's %s %.1f (it lost %.1f)", gm.get(1), lead(played), loss()));
        sb.append('\n');
        sb.append("katago's moves:\n");
        int n = 0;
        for (MoveInfo mi : best.moveInfos) {
            if (n++ >= 8) break;
            sb.append(String.format("  %-4s visits %5d  lead %6.1f  prior %.3f", mi.move, mi.visits, sign * mi.scoreLead, mi.prior));
            if (!mi.move.equals("pass")) {
                Point p = Intersection.gtp2point(mi.move);
                for (String rank : human.keySet()) sb.append(String.format("  %s %.2f", rank, humanPolicy(rank, p)));
            }
            if (mi.pv != null) sb.append("  pv ").append(String.join(" ", mi.pv.subList(0, Math.min(8, mi.pv.size()))));
            sb.append('\n');
        }
        for (Map.Entry<String, double[]> e : human.entrySet()) {
            sb.append("  a ").append(e.getKey()).append(" plays:");
            for (Point p : Engine.likely(e.getValue(), 0.03)) {
                sb.append(String.format(" %s %.2f", Engine.gtp(p), e.getValue()[p.x + p.y * 19]));
            }
            sb.append('\n');
        }
        sb.append(picture("the position (X black, O white):", (x, y) -> 0, 1));
        sb.append(picture("who owns what with the best move (9 = the mover's, 9- = the opponent's):", (x, y) -> own(best, x, y), 1));
        sb.append(picture("what moving first gains, point by point (9 = changes hands outright):", this::swing, 2));
        if (played != null) sb.append(picture("what the game's move gave up:", this::lost, 2));
        if (focus != null) {
            sb.append("the fight this position is taken to be about: ").append(EnclosedCut.names(focus.stones)).append(" (").append(focus.why).append(")\n");
            for (ProblemExtractor.Focus o : focus.others) {
                sb.append("  another: ").append(EnclosedCut.names(o.stones)).append(" (").append(o.why).append(")\n");
            }
        }
        if (local != null) sb.append(local.describe());
        return sb.toString();
    }
}
