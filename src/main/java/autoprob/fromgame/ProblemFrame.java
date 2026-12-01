package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import autoprob.go.Intersection;

// what stands around a problem cut from a game when it is read on its own.
//
// the validator's fortress walls a problem in with stones of one color, the color that faces
// outward. that suits a composed problem, whose author drew the wall. a cut from a game has
// chains of both colors running out of it, and the game said which of them are safe out
// there: behind the fortress the ones of the other color have nothing behind them, half die,
// and become what the problem is about.
//
// so the cut gets its walls from the game. on the first line outside the area (the wall)
// every point takes a stone of whoever owned it in the game: a stone of the game that was
// not dead stays, a point clearly one side's gets that side's stone (a dead stone's point
// too), and a point the game left open goes to the attacker, as the outside of a problem
// does. the wall is drawn with the problem and saved with it: it is the game's verdict on
// the outside, one line thick, and it tells whoever solves the problem which of the stones at
// its edge are safe.
//
// behind the wall each point belongs to the wall point straight in from it (the corner's
// point has the whole corner), solid but for its eyes, so that every stretch of wall is
// alive whatever happens in the problem and nothing is left to play outside. each stretch
// has two eyes of its own right behind it where it has the room: by the rules a wall joined
// to eyes on the far side of the board is as safe, but one with its eyes behind it is what
// a net has seen. a stretch of one or two points has no room straight behind it for an eye.
// when it holds stones the game has alive (a chain that runs out of the cut between two
// walls of the other side) it also takes what lies behind the wall point on either side of
// it, which gives it the width; the stretches beside it are a point narrower from the second
// line on. a stretch with no room for two eyes even so cannot stand and is given to the
// other side, with a note.
// when one side ends up with far more of the board than the other, the far part of its share
// goes to the other, so that komi can still make the problem decide the game (katago takes
// a komi of 150 at most).
//
// nothing here asks the engine: the walls follow from the area and the game's ownership, and
// what is behind them follows from the walls alone.
public class ProblemFrame {
    // the eyes a stretch of wall gets behind it
    private static final int OWN_EYES = 2;
    // how sure the game has to be of a point's owner for the wall there to be that side's
    private final double clear;
    // a stone of the game on the wall's line stays unless it is this far gone
    private final double dead;
    // how many points more one side may have of the board before the far part changes hands
    private final int lopsided;
    // what a wall costs for each liberty a chain it bends is short of four
    private final double thinCost;

    public ProblemFrame(Properties props) {
        clear = Double.parseDouble(props.getProperty("fromgame.wall_clear", "0.5"));
        dead = Double.parseDouble(props.getProperty("fromgame.wall_dead", "0.3"));
        lopsided = Integer.parseInt(props.getProperty("fromgame.frame_lopsided", "60"));
        thinCost = Double.parseDouble(props.getProperty("fromgame.wall_thin_cost", "2.0"));
    }

    // makes the extraction's frame and walls anew, for the area as it is now
    public void build(Extraction e) {
        e.clearFrame();
        int[] r = e.bounds();
        if (e.from == null || r == null) return;
        int x0 = r[0], y0 = r[1], x1 = r[2], y1 = r[3];
        int attacker = e.attacker();

        // whose each point outside the area is; 0 inside it
        int[][] color = new int[19][19];
        List<Point> ring = ring(x0, y0, x1, y1);
        if (ring.isEmpty()) return; // the area is the board
        List<Point> open = new ArrayList<>();
        for (Point p : ring) {
            int c = wallColor(e, p.x, p.y);
            if (c == Intersection.EMPTY) {
                c = attacker;
                open.add(p);
            }
            color[p.x][p.y] = c;
        }
        // the stretches of the wall, numbered from 1 along it, and what lies behind each
        int[][] stretch = new int[19][19];
        int n = 0;
        for (int i = 0; i < ring.size(); i++) {
            Point p = ring.get(i), before = i > 0 ? ring.get(i - 1) : null;
            boolean on = before != null && color[before.x][before.y] == color[p.x][p.y]
                    && Math.abs(before.x - p.x) + Math.abs(before.y - p.y) == 1;
            stretch[p.x][p.y] = on ? n : ++n;
        }
        // the short stretches that hold living stones, or a stone set by hand: each takes what
        // lies behind the wall point next to either end of it
        int[] length = new int[n + 1];
        boolean[] kept = new boolean[n + 1];
        for (Point p : ring) {
            int of = stretch[p.x][p.y];
            length[of]++;
            if (e.board.board[p.x][p.y].stone == color[p.x][p.y] || e.wallSaid.board[p.x][p.y].stone != Intersection.EMPTY) kept[of] = true;
        }
        int[][] takes = new int[19][19]; // for a wall point, the stretch that has what is behind it
        for (int i = 0; i < ring.size(); i++) {
            Point w = ring.get(i);
            int of = stretch[w.x][w.y];
            if (length[of] >= 3 || !kept[of]) continue;
            for (int step : new int[]{-1, 1}) {
                Point v = ring.get((i + step + ring.size()) % ring.size());
                int theirs = stretch[v.x][v.y];
                if (Math.abs(v.x - w.x) + Math.abs(v.y - w.y) != 1 || theirs == of) continue;
                if (length[theirs] < 3 && kept[theirs]) continue; // one as short as this one
                takes[v.x][v.y] = of;
            }
        }
        int[] stretchColor = new int[n + 1];
        for (Point p : ring) stretchColor[stretch[p.x][p.y]] = color[p.x][p.y];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (x >= x0 && x <= x1 && y >= y0 && y <= y1) continue;
                int qx = clamp(x, x0 - 1, x1 + 1), qy = clamp(y, y0 - 1, y1 + 1);
                if (qx == x && qy == y) continue; // the wall itself
                int of = takes[qx][qy] != 0 ? takes[qx][qy] : stretch[qx][qy];
                color[x][y] = stretchColor[of];
                stretch[x][y] = of;
            }
        if (!open.isEmpty()) {
            e.frameNotes.add("the game leaves open whose " + stretches(ring, open) + " " + (open.size() == 1 ? "is" : "are")
                    + ": the wall there is " + name(attacker) + "'s, the attacker's");
        }

        // every stretch of wall has to live behind it
        int rounds = 0;
        while (true) {
            int[][] comp = new int[19][19];
            List<List<Point>> comps = components(color, comp);
            List<Point> weakest = null;
            for (List<Point> c : comps) {
                if (firstEyes(c, comp) != null) continue;
                if (weakest == null || c.size() < weakest.size()) weakest = c;
            }
            if (weakest == null) break;
            if (comps.size() < 2 || ++rounds > 40) {
                e.frameNotes.add("the area leaves no room around it for a frame: the problem is read with nothing around it");
                return;
            }
            int was = color[weakest.get(0).x][weakest.get(0).y], now = other(was);
            List<Point> walls = new ArrayList<>(), stones = new ArrayList<>();
            for (Point p : weakest) {
                color[p.x][p.y] = now;
                if (!ring.contains(p)) continue;
                walls.add(p);
                if (e.board.board[p.x][p.y].stone == was) stones.add(p);
            }
            if (!walls.isEmpty()) {
                e.frameNotes.add(name(was) + "'s wall at " + stretches(ring, walls) + " has no room behind it for two eyes: it was made "
                        + name(now) + "'s" + (stones.isEmpty() ? "" : " (the game has " + name(was) + " stones there, "
                        + stretches(ring, stones) + ": the stones they are joined to in the problem lose what they had)"));
            }
        }

        // neither side far ahead on the board
        int lead = lead(e, color);
        if (Math.abs(lead) > lopsided) {
            int rich = lead > 0 ? Intersection.BLACK : Intersection.WHITE;
            int[][] best = null;
            int bestLead = lead;
            for (int t = 18; t >= 4; t--) {
                int[][] trial = new int[19][19];
                int flipped = 0;
                for (int x = 0; x < 19; x++)
                    for (int y = 0; y < 19; y++) {
                        trial[x][y] = color[x][y];
                        if (color[x][y] == rich && distance(x, y, r) >= t) {
                            trial[x][y] = other(rich);
                            flipped++;
                        }
                    }
                if (flipped == 0 || !allLive(trial)) continue;
                int l = lead(e, trial);
                if (Math.abs(l) < Math.abs(bestLead)) {
                    bestLead = l;
                    best = trial;
                }
            }
            if (best != null) color = best;
        }

        int[][] comp = new int[19][19];
        boolean[][] eye = new boolean[19][19];
        for (List<Point> c : components(color, comp)) {
            for (Point p : eyes(c, comp, stretch, r)) eye[p.x][p.y] = true;
        }
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (color[x][y] != 0 && !eye[x][y]) e.frame.board[x][y].stone = color[x][y];
            }
        for (Point p : ring) e.wall[p.x][p.y] = true;
    }

    // whose the wall is at a point by the game: a hand's say first, then a stone of the game
    // that is not dead, then whoever clearly owns the point. EMPTY where the game leaves it open
    int wallColor(Extraction e, int x, int y) {
        int said = e.wallSaid.board[x][y].stone;
        if (said != Intersection.EMPTY) return said;
        int stone = e.board.board[x][y].stone;
        double own = e.from.blackOwn(x, y);
        if (stone != Intersection.EMPTY && (stone == Intersection.BLACK ? own : -own) > -dead) return stone;
        if (Math.abs(own) >= clear) return own > 0 ? Intersection.BLACK : Intersection.WHITE;
        return Intersection.EMPTY;
    }

    // how badly a line of the board would serve as a wall: the points on it the game is not
    // sure of, each by how unsure, half a point for every change of color along it, two for
    // every stretch between two others that is too short to stand (under three points), and
    // the thin chains it bends. a wall is best cut where the game is settled; a line through a
    // fight has stones of both sides one after the other and is the worst.
    //
    // a wall bends a chain of the game when it makes it something it was not: a chain with a
    // stone on the wall's line becomes part of a wall that cannot die, and a chain inside
    // with a liberty on the line has that liberty filled, by a friend or by the other side.
    // for a chain with liberties to spare that changes nothing. a chain with three or fewer
    // was alive in the game only as long as nobody pressed it, and the fight beside it may
    // turn on just that: the first cut made here ran along a line with a black chain of two
    // liberties on it, and behind a wall those stones could cut where in the game they could
    // not, which put four more stones at stake and made two more first moves work.
    // inX, inY: the step from a point of the line to the area. thin: whether the thin chains
    // count. they do not for the first cut, which stays as small as the game's own lines
    // allow: a bigger area is more of the game to go wrong, and at the position this was
    // tried on, moving a side three lines out past a thin chain brought a second fight into
    // the problem. they count once a side has to move anyway
    double roughness(Extraction e, List<Point> line, int inX, int inY, boolean thin) {
        int attacker = e.attacker();
        double cost = 0;
        int[] colors = new int[line.size()];
        Set<Point> bent = new java.util.HashSet<>();
        for (int i = 0; i < colors.length; i++) {
            Point p = line.get(i);
            cost += Math.max(0, 1 - Math.abs(e.from.blackOwn(p.x, p.y)) / clear);
            int c = wallColor(e, p.x, p.y);
            colors[i] = c == Intersection.EMPTY ? attacker : c;
            if (!thin) continue;
            // the chain on the line here, or the one inside that has its liberty here
            int stone = e.board.board[p.x][p.y].stone;
            Point at = stone != Intersection.EMPTY ? p : new Point(p.x + inX, p.y + inY);
            if (at.x < 0 || at.y < 0 || at.x >= 19 || at.y >= 19) continue;
            int s = e.board.board[at.x][at.y].stone;
            if (s == Intersection.EMPTY || (stone != Intersection.EMPTY && c != stone)) continue;
            double own = e.from.blackOwn(at.x, at.y);
            if ((s == Intersection.BLACK ? own : -own) <= -dead) continue; // dead as it stands
            List<Point> chain = new ArrayList<>();
            int libs = liberties(e, at, chain);
            Point first = chain.get(0);
            for (Point q : chain) if (q.x * 19 + q.y < first.x * 19 + first.y) first = q;
            if (libs < 4 && bent.add(first)) cost += (4 - libs) * thinCost;
        }
        int start = 0;
        for (int i = 1; i <= colors.length; i++) {
            if (i < colors.length && colors[i] == colors[start]) continue;
            if (i < colors.length) cost += 0.5;
            if (start > 0 && i < colors.length && i - start < 3) cost += 2;
            start = i;
        }
        return cost;
    }

    // the liberties of the game's chain at a point, and its stones
    static int liberties(Extraction e, Point start, List<Point> chain) {
        int color = e.board.board[start.x][start.y].stone;
        Set<Point> seen = new java.util.HashSet<>(), libs = new java.util.HashSet<>();
        Deque<Point> todo = new ArrayDeque<>();
        todo.add(start);
        seen.add(start);
        while (!todo.isEmpty()) {
            Point p = todo.poll();
            chain.add(p);
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                Point q = new Point(p.x + d[0], p.y + d[1]);
                if (q.x < 0 || q.y < 0 || q.x >= 19 || q.y >= 19) continue;
                int s = e.board.board[q.x][q.y].stone;
                if (s == Intersection.EMPTY) libs.add(q);
                else if (s == color && seen.add(q)) todo.add(q);
            }
        }
        return libs.size();
    }

    // the points of the first line outside the rectangle that are on the board, in order
    // round it from the top left
    static List<Point> ring(int x0, int y0, int x1, int y1) {
        Set<Point> out = new LinkedHashSet<>();
        for (int x = x0 - 1; x <= x1 + 1; x++) add(out, x, y0 - 1);
        for (int y = y0; y <= y1; y++) add(out, x1 + 1, y);
        for (int x = x1 + 1; x >= x0 - 1; x--) add(out, x, y1 + 1);
        for (int y = y1; y >= y0; y--) add(out, x0 - 1, y);
        return new ArrayList<>(out);
    }

    private static void add(Set<Point> out, int x, int y) {
        if (x >= 0 && y >= 0 && x < 19 && y < 19) out.add(new Point(x, y));
    }

    // black's points more than white's on the whole board: the frame's, and the area's as the
    // game has them with the mover playing its best, which is the state komi is balanced on
    private static int lead(Extraction e, int[][] color) {
        double lead = 0;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (color[x][y] == 0) lead += e.from.best.ownership.get(x + y * 19);
                else lead += color[x][y] == Intersection.BLACK ? 1 : -1;
            }
        return (int) Math.round(lead);
    }

    private static int distance(int x, int y, int[] r) {
        return Math.max(Math.max(0, Math.max(r[0] - x, x - r[2])), Math.max(0, Math.max(r[1] - y, y - r[3])));
    }

    // the points outside the area in groups of one color that touch along a line. comp gets
    // each point's group, from 1
    private static List<List<Point>> components(int[][] color, int[][] comp) {
        List<List<Point>> out = new ArrayList<>();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (color[x][y] == 0 || comp[x][y] != 0) continue;
                int id = out.size() + 1;
                List<Point> c = new ArrayList<>();
                Deque<Point> todo = new ArrayDeque<>();
                todo.add(new Point(x, y));
                comp[x][y] = id;
                while (!todo.isEmpty()) {
                    Point p = todo.poll();
                    c.add(p);
                    for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                        int nx = p.x + d[0], ny = p.y + d[1];
                        if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || comp[nx][ny] != 0 || color[nx][ny] != color[x][y]) continue;
                        comp[nx][ny] = id;
                        todo.add(new Point(nx, ny));
                    }
                }
                out.add(c);
            }
        return out;
    }

    private static boolean allLive(int[][] color) {
        int[][] comp = new int[19][19];
        for (List<Point> c : components(color, comp)) {
            if (firstEyes(c, comp) == null) return false;
        }
        return true;
    }

    // the points of a group that can be left empty as an eye: every point around it, along a
    // line or diagonally, is the group's too (or off the board), so that the group stays one
    // chain with the point taken out and nothing else touches the eye
    private static List<Point> eyeRoom(List<Point> c, int[][] comp) {
        List<Point> out = new ArrayList<>();
        int id = comp[c.get(0).x][c.get(0).y];
        for (Point p : c) {
            boolean room = true;
            for (int dx = -1; dx <= 1 && room; dx++)
                for (int dy = -1; dy <= 1; dy++) {
                    int nx = p.x + dx, ny = p.y + dy;
                    if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19) continue;
                    if (comp[nx][ny] != id) {
                        room = false;
                        break;
                    }
                }
            if (room) out.add(p);
        }
        return out;
    }

    // two eyes of a group that do not touch, or null when it has no room for them
    private static Point[] firstEyes(List<Point> c, int[][] comp) {
        List<Point> room = eyeRoom(c, comp);
        for (int i = 0; i < room.size(); i++)
            for (int j = i + 1; j < room.size(); j++) {
                if (apart(room.get(i), room.get(j))) return new Point[]{room.get(i), room.get(j)};
            }
        return null;
    }

    // the eyes a group is given: for each stretch of wall in it two behind that stretch, as
    // near the wall as there is room, none touching another; and two of its own for a group
    // that got none that way
    private static List<Point> eyes(List<Point> c, int[][] comp, int[][] stretch, int[] r) {
        List<Point> room = eyeRoom(c, comp);
        room.sort(java.util.Comparator.comparingInt((Point p) -> distance(p.x, p.y, r)).thenComparingInt(p -> p.x * 19 + p.y));
        List<Point> out = new ArrayList<>();
        java.util.Map<Integer, Integer> have = new java.util.HashMap<>();
        for (Point p : room) {
            int of = stretch[p.x][p.y];
            // only what is still that stretch's by the wall: its far part may have changed hands
            if (have.getOrDefault(of, 0) >= OWN_EYES) continue;
            boolean free = true;
            for (Point q : out) if (!apart(p, q)) free = false;
            if (!free) continue;
            out.add(p);
            have.merge(of, 1, Integer::sum);
        }
        if (out.size() >= 2) return out;
        Point[] two = firstEyes(c, comp);
        return two == null ? new ArrayList<>() : List.of(two[0], two[1]);
    }

    private static boolean apart(Point a, Point b) {
        return Math.max(Math.abs(a.x - b.x), Math.abs(a.y - b.y)) >= 2;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int other(int color) {
        return color == Intersection.BLACK ? Intersection.WHITE : Intersection.BLACK;
    }

    private static String name(int color) {
        return color == Intersection.BLACK ? "black" : "white";
    }

    // points of the wall as stretches along it: A12, L10-L6
    static String stretches(List<Point> ring, List<Point> points) {
        List<String> out = new ArrayList<>();
        int start = -1;
        for (int i = 0; i <= ring.size(); i++) {
            boolean in = i < ring.size() && points.contains(ring.get(i));
            if (in && start < 0) start = i;
            if (!in && start >= 0) {
                Point a = ring.get(start), b = ring.get(i - 1);
                String from = Intersection.toGTPloc(a.x, a.y, 19), to = Intersection.toGTPloc(b.x, b.y, 19);
                out.add(from.equals(to) ? from : from + "-" + to);
                start = -1;
            }
        }
        return String.join(", ", out);
    }
}
