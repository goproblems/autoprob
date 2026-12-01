package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Properties;

import autoprob.go.Intersection;
import autoprob.katastruct.KataAnalysisResult;

// cuts the problem out of a game's position, from what katago makes of it (Assessment).
//
// first it says which of the position's fights the problem is about (focus). that fight is
// then read with both sides kept to it (LocalRead, by GameAnalyzer), and the problem is cut
// from that reading as a group in its enclosure (EnclosedCut). the rest of this class is
// the other way to cut, for when no such reading was made (fromgame.cut=walls): an area of
// the board with walls taken from the game.
//
// there, what the problem is about is whatever changes hands with who moves first: the stones, and
// the empty points around them, that the mover owns after its best move and the opponent
// owns after the mover passes. those points are the core. the problem's area is the rectangle
// around the core with a margin of room, out to the edge of the board where that is near.
// the area then takes in the first moves of katago's own lines from the position, which
// say where the fight goes before any tree is made, and each side of it that is not on the
// edge of the board moves out, by a few lines at most, to where the game is settled: the
// wall that side gets (ProblemFrame) is a line of the game, and a line through a fight makes
// a wall of both colors turn about. the problem shows every stone of the game inside the area,
// plus the whole of each chain at stake. no engine is asked here, so another margin is tried
// at once. once a tree is made on the game's board the area is widened to wherever its
// lines went (widen).
//
// the old extraction took the stones whose owner the game's own move changed, their
// neighbors and the stones near katago's candidate moves. that needs the game's move to be
// the mistake, misses the wall a few points away, and with candidate moves all over the
// board (as when the position is lost or won anyway) it takes stones from all over the board.
public class ProblemExtractor {
    // how much of a stone has to change hands, of the 2 it can
    private final double stoneSwing;
    // and of an empty point: lower, since katago is never as sure of an empty point as of a
    // stone on it
    private final double pointSwing;
    private final int defaultMargin;
    // how many moves of katago's lines the area takes in, and how far from the area a move may
    // be and still belong to the problem: the first one further off ends the line
    private final int reachMoves, reachDist;
    // how many lines a side may move out to a more settled one, and what each costs, in the
    // measure of ProblemFrame.roughness
    private final int settleLines;
    private final double lineCost;
    private final ProblemFrame framer;
    private final Properties props;
    private final int minStones;

    // one fight of a position: the stones it is about (whole chains), and how it was found
    public static class Focus {
        public final List<Point> stones = new ArrayList<>();
        public String why;
        public double weight;
        // the other fights the position has
        public final List<Focus> others = new ArrayList<>();
    }

    public ProblemExtractor(Properties props) {
        this.props = props;
        minStones = Integer.parseInt(props.getProperty("fromgame.scan_min_stones", "4"));
        stoneSwing = Double.parseDouble(props.getProperty("fromgame.stone_swing", "1.0"));
        pointSwing = Double.parseDouble(props.getProperty("fromgame.point_swing", "0.7"));
        defaultMargin = Integer.parseInt(props.getProperty("fromgame.margin", "2"));
        reachMoves = Integer.parseInt(props.getProperty("fromgame.reach_moves", "6"));
        reachDist = Integer.parseInt(props.getProperty("fromgame.reach_dist", "3"));
        settleLines = Integer.parseInt(props.getProperty("fromgame.settle_lines", "3"));
        lineCost = Double.parseDouble(props.getProperty("fromgame.settle_line_cost", "1.5"));
        framer = new ProblemFrame(props);
    }

    public Extraction extract(Assessment a) {
        return extract(a, defaultMargin);
    }

    // the fight a position is taken to be about. a position can have several, and a look at
    // the whole board shows them by size: the biggest is where katago plays, and where it
    // plays after a pass, so a smaller one shows in neither. the game's own move shows it:
    // the stones that were the mover's with the best move and are the opponent's after the
    // move the game was played on with. that is what the old detector went by, and what the
    // _m<n> in a sample game's name marks. so:
    //
    // - the stones the game's move gave up, when there are fromgame.scan_min_stones of them;
    // - else the stones that change hands with who moves first (a move the opponent then
    //   failed to punish gave nothing up, and the stones are still there to take).
    //
    // fromgame.about=lost or first asks for one of the two, and fromgame.at=<point> for the
    // fight nearest a point. null when no stone changes hands either way
    public Focus focus(Assessment a) {
        List<Focus> lost = a.played == null ? new ArrayList<>() : fights(a, a::lost, "the game's move gave them up");
        List<Focus> first = fights(a, a::swing, "they change hands with who moves first");
        List<Focus> all = new ArrayList<>(lost);
        for (Focus f : first) if (!overlaps(f, all)) all.add(f);
        if (all.isEmpty()) return null;
        String about = props.getProperty("fromgame.about", "auto"), at = props.getProperty("fromgame.at");
        Focus pick = null;
        if (at != null && !at.isBlank()) {
            Point p = Intersection.gtp2point(at.trim().toUpperCase());
            int bestDist = 99;
            for (Focus f : all) {
                for (Point q : f.stones) {
                    int d = Math.max(Math.abs(q.x - p.x), Math.abs(q.y - p.y));
                    if (d < bestDist) {
                        bestDist = d;
                        pick = f;
                    }
                }
            }
        } else if (about.equals("first")) {
            pick = first.isEmpty() ? null : first.get(0);
        } else if (about.equals("lost")) {
            pick = lost.isEmpty() ? null : lost.get(0);
        } else {
            pick = !lost.isEmpty() && lost.get(0).stones.size() >= minStones ? lost.get(0) : !first.isEmpty() ? first.get(0) : lost.get(0);
        }
        if (pick == null) return null;
        for (Focus f : all) if (f != pick && !overlaps(f, List.of(pick))) pick.others.add(f);
        return pick;
    }

    // the places where stones change by a measure, biggest first
    private List<Focus> fights(Assessment a, Assessment.Value value, String why) {
        boolean[][] marked = new boolean[19][19];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                marked[x][y] = value.at(x, y) >= (a.stone(x, y) == Intersection.EMPTY ? pointSwing : stoneSwing);
            }
        List<Focus> out = new ArrayList<>();
        for (List<Point> c : clusters(marked, 2)) {
            Focus f = new Focus();
            f.why = why;
            boolean[][] seen = new boolean[19][19];
            for (Point p : c) {
                if (a.stone(p.x, p.y) == Intersection.EMPTY) continue;
                f.weight += value.at(p.x, p.y);
                if (!seen[p.x][p.y]) f.stones.addAll(chain(a, p, seen));
            }
            if (!f.stones.isEmpty()) out.add(f);
        }
        out.sort((p, q) -> Double.compare(q.weight, p.weight));
        return out;
    }

    private static boolean overlaps(Focus f, List<Focus> others) {
        for (Focus o : others) for (Point p : f.stones) if (o.stones.contains(p)) return true;
        return false;
    }

    public Extraction extract(Assessment a, int margin) {
        // a fight read on its own gives the group in its enclosure
        if (a.local != null) {
            Extraction cut = new EnclosedCut(props).cut(a, a.local, margin);
            if (a.focus != null) {
                cut.notes.add(0, "about " + EnclosedCut.names(a.focus.stones) + ": " + a.focus.why);
                for (Focus o : a.focus.others) {
                    cut.notes.add("another fight on the board, not this problem's: " + EnclosedCut.names(o.stones) + " (" + o.why + ")");
                }
            }
            return cut;
        }
        Extraction e = new Extraction(a.board, a.mover);
        e.from = a;
        e.margin = margin;

        // every point that changes hands, in groups: points no more than two apart belong
        // together, so that a group's eye space and the stones across it are one group
        boolean[][] swings = new boolean[19][19];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                double s = a.swing(x, y);
                swings[x][y] = s >= (a.stone(x, y) == Intersection.EMPTY ? pointSwing : stoneSwing);
            }
        List<List<Point>> clusters = clusters(swings, 2);
        // the group with the most stones changing hands is what the position is about
        List<Point> best = null;
        double bestWeight = 0;
        int others = 0;
        for (List<Point> c : clusters) {
            double w = 0;
            for (Point p : c) if (a.stone(p.x, p.y) != Intersection.EMPTY) w += a.swing(p.x, p.y);
            if (w > 0) others++;
            if (w > bestWeight) {
                bestWeight = w;
                best = c;
            }
        }
        if (best == null) {
            e.notes.add("no stone changes hands with who moves first: nothing here to make a life and death problem of");
            return e;
        }
        if (others > 1) e.notes.add((others - 1) + " more place" + (others == 2 ? "" : "s") + " on the board where stones change hands with who moves first");

        for (Point p : best) e.core[p.x][p.y] = true;
        // a chain lives or dies whole: every stone of a chain with a stone in the core is at stake
        boolean[][] seen = new boolean[19][19];
        for (Point p : best) {
            if (a.stone(p.x, p.y) == Intersection.EMPTY || seen[p.x][p.y]) continue;
            for (Point q : chain(a, p, seen)) {
                e.core[q.x][q.y] = true;
                e.stakes.add(q);
            }
        }

        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) e.shown[x][y] = e.core[x][y] && a.stone(x, y) != Intersection.EMPTY;
        cut(e, margin);
        reach(e, a);
        square(e);
        return e;
    }

    // the area's sides and its walls, after the area changed: each open side out to where the
    // game is settled, and the frame made for the area that comes of it
    public void square(Extraction e) {
        settleSides(e);
        framer.build(e);
    }

    // the walls alone, after one of them was set by hand or the area was put back
    public void frame(Extraction e) {
        framer.build(e);
    }

    // the area out to a point, as a hand says: its sides stay where that puts them
    public void extend(Extraction e, int x, int y) {
        int[] r = e.bounds();
        if (r == null) return;
        take(e, Math.min(r[0], x), Math.min(r[1], y), Math.max(r[2], x), Math.max(r[3], y));
        framer.build(e);
    }

    // the area and the stones shown, from the core: the rectangle around the core with the
    // margin of room on every side, out to an edge of the board that is within two lines of
    // it (nothing is played behind a problem that near the edge, and one that stops a line
    // short reads as if the board ended there). the problem shows every stone of the game in
    // the rectangle. a rectangle rather than the core's own outline: a ragged cut shows half
    // of a wall and leaves the rest to guess at
    static void cut(Extraction e, int margin) {
        int x0 = 19, y0 = 19, x1 = -1, y1 = -1;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (!e.core[x][y]) continue;
                x0 = Math.min(x0, x);
                y0 = Math.min(y0, y);
                x1 = Math.max(x1, x);
                y1 = Math.max(y1, y);
            }
        if (x1 < 0) return;
        take(e, Math.max(0, x0 - margin), Math.max(0, y0 - margin), Math.min(18, x1 + margin), Math.min(18, y1 + margin));
    }

    // makes the rectangle part of the area, and shows the game's stones in it
    static int take(Extraction e, int x0, int y0, int x1, int y1) {
        x0 = x0 <= 2 ? 0 : x0;
        y0 = y0 <= 2 ? 0 : y0;
        x1 = x1 >= 16 ? 18 : x1;
        y1 = y1 >= 16 ? 18 : y1;
        int stones = 0;
        for (int x = x0; x <= x1; x++)
            for (int y = y0; y <= y1; y++) {
                if (e.region[x][y]) continue;
                e.region[x][y] = true;
                if (e.board.board[x][y].stone != Intersection.EMPTY && !e.shown[x][y]) {
                    e.shown[x][y] = true;
                    stones++;
                }
            }
        return stones;
    }

    // the area takes in where katago's own lines go: the first moves of its best line from
    // the position, and of the opponent's with the mover having passed, each with a line of
    // room. a line is followed while it stays by the area: its first move further off is a move
    // elsewhere, and the rest of it is another matter
    private void reach(Extraction e, Assessment a) {
        List<String> taken = new ArrayList<>();
        for (KataAnalysisResult k : new KataAnalysisResult[]{a.best, a.pass}) {
            if (k == null || k.moveInfos == null || k.moveInfos.isEmpty() || k.moveInfos.get(0).pv == null) continue;
            int n = 0;
            for (String move : k.moveInfos.get(0).pv) {
                if (n++ >= reachMoves || move.equalsIgnoreCase("pass")) break;
                Point p = Intersection.gtp2point(move);
                if (e.distance(p.x, p.y) > reachDist) break;
                int[] before = e.bounds();
                widen(e, List.of(p));
                if (!java.util.Arrays.equals(before, e.bounds())) taken.add(move);
            }
        }
        if (!taken.isEmpty()) e.notes.add("the area takes in where katago's own lines go (" + String.join(" ", taken) + ")");
    }

    // moves each side of the area that is not on the edge of the board out to the line, of the
    // next few, where a wall stands best (ProblemFrame.roughness), a line further out costing
    // something for the stones it brings into the picture. a side that comes within two lines
    // of the board's edge goes to the edge
    private void settleSides(Extraction e) {
        int[] r = e.bounds();
        if (r == null || settleLines <= 0 || e.from == null) return;
        int x0 = r[0], y0 = r[1], x1 = r[2], y1 = r[3];
        int top = side(e, y0, -1, 0, false, k -> row(x0, x1, y0 - k - 1));
        int bottom = side(e, y1, 1, 0, false, k -> row(x0, x1, y1 + k + 1));
        int left = side(e, x0, -1, 0, true, k -> column(x0 - k - 1, y0, y1));
        int right = side(e, x1, 1, 0, true, k -> column(x1 + k + 1, y0, y1));
        if (top == y0 && bottom == y1 && left == x0 && right == x1) return;
        take(e, left, top, right, bottom);
        List<String> moved = new ArrayList<>();
        if (top != y0) moved.add("top");
        if (bottom != y1) moved.add("bottom");
        if (left != x0) moved.add("left");
        if (right != x1) moved.add("right");
        e.notes.add("the " + String.join(" and ", moved) + " of the area " + (moved.size() == 1 ? "was" : "were")
                + " moved out to where the game is settled");
    }

    private interface Line {
        List<Point> at(int out);
    }

    // where a side of the area goes: at is its line now, dir the way out (-1 up or left, 1
    // down or right), from the least it has to move, upright whether the side runs up and
    // down, and wall gives the line its wall would stand on with the side so many lines
    // further out
    private int side(Extraction e, int at, int dir, int from, boolean upright, Line wall) {
        if (at == 0 || at == 18) return at;
        int best = at;
        double bestCost = Double.MAX_VALUE;
        for (int k = from; k <= from + settleLines; k++) {
            int b = at + dir * k;
            boolean edge = dir < 0 ? b <= 2 : b >= 16;
            if (edge) {
                // the side goes to the edge of the board, and has no wall
                int lines = dir < 0 ? at : 18 - at;
                if ((lines - from) * lineCost < bestCost) best = dir < 0 ? 0 : 18;
                break;
            }
            double cost = framer.roughness(e, wall.at(k), upright ? -dir : 0, upright ? 0 : -dir, from > 0) + (k - from) * lineCost;
            if (cost < bestCost) {
                bestCost = cost;
                best = b;
            }
        }
        return best;
    }

    // moves the side of the area nearest the stones given out by a line at least, to the best
    // line of the next few: for when the problem on its own does not come out as the game has
    // it, and those are the stones it differs on. the side moved, or null when none can be
    public String pushOut(Extraction e, List<Point> stones) {
        int[] r = e.bounds();
        if (r == null || stones.isEmpty()) return null;
        int x0 = r[0], y0 = r[1], x1 = r[2], y1 = r[3];
        // how far the stones are from each side that has a wall
        int[] far = {99, 99, 99, 99};
        for (Point p : stones) {
            if (y0 > 0) far[0] = Math.min(far[0], Math.abs(p.y - y0));
            if (y1 < 18) far[1] = Math.min(far[1], Math.abs(y1 - p.y));
            if (x0 > 0) far[2] = Math.min(far[2], Math.abs(p.x - x0));
            if (x1 < 18) far[3] = Math.min(far[3], Math.abs(x1 - p.x));
        }
        int which = -1;
        for (int i = 0; i < 4; i++) if (far[i] < 99 && (which < 0 || far[i] < far[which])) which = i;
        if (which < 0) return null;
        int top = y0, bottom = y1, left = x0, right = x1;
        if (which == 0) top = side(e, y0, -1, 1, false, k -> row(x0, x1, y0 - k - 1));
        if (which == 1) bottom = side(e, y1, 1, 1, false, k -> row(x0, x1, y1 + k + 1));
        if (which == 2) left = side(e, x0, -1, 1, true, k -> column(x0 - k - 1, y0, y1));
        if (which == 3) right = side(e, x1, 1, 1, true, k -> column(x1 + k + 1, y0, y1));
        take(e, left, top, right, bottom);
        framer.build(e);
        return new String[]{"top", "bottom", "left", "right"}[which];
    }

    private static List<Point> row(int x0, int x1, int y) {
        List<Point> out = new ArrayList<>();
        for (int x = x0; x <= x1; x++) out.add(new Point(x, y));
        return out;
    }

    private static List<Point> column(int x, int y0, int y1) {
        List<Point> out = new ArrayList<>();
        for (int y = y0; y <= y1; y++) out.add(new Point(x, y));
        return out;
    }

    // widens the area to take in moves played outside it, with a line of room around each:
    // a tree's lines go where the fight goes, and the problem has to show the stones they
    // run into. the area stays one rectangle. how many stones came into view
    public static int widen(Extraction e, List<Point> moves) {
        int x0 = 19, y0 = 19, x1 = -1, y1 = -1;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (!e.region[x][y]) continue;
                x0 = Math.min(x0, x);
                y0 = Math.min(y0, y);
                x1 = Math.max(x1, x);
                y1 = Math.max(y1, y);
            }
        if (x1 < 0) return 0;
        boolean grew = false;
        for (Point m : moves) {
            if (m.x < 0 || m.y < 0 || m.x >= 19 || m.y >= 19) continue;
            if (m.x - 1 < x0 || m.x + 1 > x1 || m.y - 1 < y0 || m.y + 1 > y1) grew = true;
            x0 = Math.min(x0, Math.max(0, m.x - 1));
            y0 = Math.min(y0, Math.max(0, m.y - 1));
            x1 = Math.max(x1, Math.min(18, m.x + 1));
            y1 = Math.max(y1, Math.min(18, m.y + 1));
        }
        return grew ? take(e, x0, y0, x1, y1) : 0;
    }

    // the marked points in groups: two points belong together when they are no more than
    // reach apart, along a line or diagonally
    static List<List<Point>> clusters(boolean[][] marked, int reach) {
        List<List<Point>> out = new ArrayList<>();
        boolean[][] seen = new boolean[19][19];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (!marked[x][y] || seen[x][y]) continue;
                List<Point> c = new ArrayList<>();
                Deque<Point> todo = new ArrayDeque<>();
                todo.add(new Point(x, y));
                seen[x][y] = true;
                while (!todo.isEmpty()) {
                    Point p = todo.poll();
                    c.add(p);
                    for (int dx = -reach; dx <= reach; dx++)
                        for (int dy = -reach; dy <= reach; dy++) {
                            int nx = p.x + dx, ny = p.y + dy;
                            if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || !marked[nx][ny] || seen[nx][ny]) continue;
                            seen[nx][ny] = true;
                            todo.add(new Point(nx, ny));
                        }
                }
                out.add(c);
            }
        return out;
    }

    // the stones of the chain at a point
    static List<Point> chain(Assessment a, Point start, boolean[][] seen) {
        int color = a.stone(start.x, start.y);
        List<Point> out = new ArrayList<>();
        Deque<Point> todo = new ArrayDeque<>();
        todo.add(start);
        seen[start.x][start.y] = true;
        while (!todo.isEmpty()) {
            Point p = todo.poll();
            out.add(p);
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int nx = p.x + d[0], ny = p.y + d[1];
                if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || seen[nx][ny] || a.stone(nx, ny) != color) continue;
                seen[nx][ny] = true;
                todo.add(new Point(nx, ny));
            }
        }
        return out;
    }
}
