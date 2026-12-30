package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import autoprob.go.Intersection;

// a cut made simpler: stones of the group's that hold no liberty of their own become stones
// of the wall, and the wall is then made again round what is left.
//
// the cut (EnclosedCut) takes the group as the game has it, every stone of its chains. a
// chain often runs on past the fight: a tail lodged in the other side's wall, every point
// next to it a stone. such stones give the group nothing. the liberties are the same without
// them, no eye is made beside them, and the wall that goes round them is so many stones more
// to draw. the candidate from 2010-02-25-272 after move 181 (black to live with T9, 52
// stones) had three of them out to the left (K10 L10 L9), two below (O7 P7) and one more
// (M8), and with them gone eighteen of its 34 white stones had nothing left to do. the user
// said of it:
//
//   "On the left side, the black stones extend out too far to the left without doing anything
//   useful. I think every black stone from the L line left, which is three stones, can be
//   removed from the problem, and it should be the same. The white stones that were covering
//   them can move inwards too. These kinds of simplifications are just good in general for
//   making better-looking problems."
//   "... removing the two black stones on row 7 and putting the white wall where they used to
//   be. Let's see if we can create some general logic around this that can be applied to all
//   problems in the future."
//
// the rule: a stone of the group's is turned into a stone of the wall when the problem is the
// same game without it. taken one stone at a time, from the ends of a chain inwards, a stone
// goes when
//
// - nothing but its own chain, the wall, the edge and empty points inside is next to it: no
//   stone of the other side's that is part of the fight, which a wall stone there would join
//   to the wall. a stone of the wall is one that is the other side's whoever moves first in
//   the fight (fromgame.alive): a stone of theirs that is at stake, or dead inside the group,
//   is not;
// - every empty point next to it stays a liberty of its chain (another stone of the chain is
//   next to that point too) and has a stone of the wall next to it already: the other side
//   can play there joined to its wall as it is, so that nothing changes for it either;
// - no point of the inside at one of its corners could be an eye: each is a stone of the
//   group's, or an empty point with a stone of the wall next to it. a stone at the corner of
//   an eye is what makes the eye real;
// - its chain stays one chain without it, and keeps two stones at least: a chain of two cut
//   to one is taken as a single stone where it was taken as two, and that can be a ko;
// - its chain has two liberties or more. a chain in atari is about to be taken, and how many
//   stones are taken then is part of what follows (at 2010-02-25-375 after move 181 six dead
//   black stones in atari run into white's wall; four of them hold no liberty, and are left);
// - the chains of the wall next to it are safe from outside, with as many liberties as the
//   wall is kept at (fromgame.trim_liberties). as a stone of the group's it takes a liberty
//   from each, and as a stone of the wall it joins them: for a chain that was short of
//   liberties that is another fight. at 2010-02-25-34 white's S16 holds no liberty, and beside
//   it black's T16 stands alone on the edge with two, one of them inside: an atari white has
//   there, which would be gone.
//
// L10 at that cut has an empty point beside it (M10), which M9 holds too and which white's
// M11 lies against: no eye, and black's liberty as before. M9 behind it stays: without it M10
// would be nobody's liberty.
//
// the wall is then made again by the cut's own rules: the stones it got at a corner (patch)
// are taken off and given anew, the stones left out as standing behind it (trim) are looked
// at anew, and the stones turned are stones of the wall like any other, so that one with
// nothing of the inside near it is left out too (K10). the wall stones that stood round the
// tails go that way: none of them touches the inside any more.
//
// what this makes is only proposed. the cut is checked again as it is then
// (CutCheck.simpler), and takes the place of the first when it reads as the first did and
// has fewer stones.
//
// not done here: a tail that has liberties of its own. the cut of 2010-02-25-232 had four
// stones of the group's running up to the top edge, which the user took off by hand and gave
// the group the liberties it had lost another way; that changes what the group can do there,
// and has to be thought out for each problem (take= and put=).
public class Simplify {
    private final EnclosedCut cutter;
    private final boolean trimWall;
    private final int keeps, wallLiberties;
    private final double alive;

    public Simplify(Properties props) {
        cutter = new EnclosedCut(props);
        trimWall = Boolean.parseBoolean(props.getProperty("fromgame.trim_wall", "true"));
        // the stones a chain keeps at least when stones of it are turned
        keeps = Integer.parseInt(props.getProperty("fromgame.simplify_chain", "2"));
        alive = Double.parseDouble(props.getProperty("fromgame.alive", "0.5"));
        wallLiberties = Integer.parseInt(props.getProperty("fromgame.trim_liberties", "4"));
    }

    public static boolean on(Properties props) {
        return Boolean.parseBoolean(props.getProperty("fromgame.simplify", "true"));
    }

    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] CORNERS = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    // the cut made simpler, as a cut of its own, or null when nothing can be: e is left as it
    // is. a cut that was changed by hand is left alone, as is one that is no enclosed group
    public Extraction propose(Extraction e) {
        if (!e.enclosed || e.open || e.empty() || e.byHand() || e.local == null) return null;
        Extraction c = new Extraction(e.board, e.solver);
        c.take(e);
        int attacker = c.attacker(), defender = GameRecord.other(attacker);
        List<Point> turned = tails(c, attacker, defender);
        // the side that is after the stones is told by the stones at stake: with fewer of
        // the group's among them it must still be the same side
        if (turned.isEmpty() || c.empty() || c.attacker() != attacker) return null;

        return rewall(e, c);
    }

    // A dead clump can still share a liberty with the group. Deleting it
    // would open an escape. Instead bring the wall up to that liberty, keeping
    // the point itself empty. The clump's other liberties fall outside unless
    // the remaining stones can reach them through the original pocket.
    Extraction close(Extraction e, Clutter.Clump clump) {
        Point shared = clump.sharedLiberty();
        if (shared == null || !trimWall || !e.enclosed || e.open || e.empty() || e.byHand() || e.local == null) return null;
        Extraction c = new Extraction(e.board, e.solver);
        c.take(e);
        int attacker = c.attacker();
        for (Point p : clump.stones) {
            if (!c.inside[p.x][p.y] || c.stakes.contains(p) || c.stone(p.x, p.y) != GameRecord.other(attacker)) return null;
            c.shown[p.x][p.y] = false;
            c.added.board[p.x][p.y].stone = attacker;
            c.inside[p.x][p.y] = false;
            c.core[p.x][p.y] = false;
            c.turned.add(p);
        }

        boolean[][] keep = new boolean[19][19];
        ArrayDeque<Point> todo = new ArrayDeque<>();
        for (int x = 0; x < 19; x++) for (int y = 0; y < 19; y++) {
            if (c.inside[x][y] && c.stone(x, y) != Intersection.EMPTY) {
                keep[x][y] = true;
                todo.add(new Point(x, y));
            }
        }
        while (!todo.isEmpty()) {
            Point p = todo.remove();
            for (int[] d : SIDES) {
                int x = p.x + d[0], y = p.y + d[1];
                if (x < 0 || x >= 19 || y < 0 || y >= 19 || keep[x][y] || !c.inside[x][y]) continue;
                keep[x][y] = true;
                todo.add(new Point(x, y));
            }
        }
        for (int x = 0; x < 19; x++) for (int y = 0; y < 19; y++) {
            if (c.inside[x][y] && !keep[x][y]) c.inside[x][y] = c.core[x][y] = false;
        }
        if (!keep[shared.x][shared.y] || rewall(e, c) == null) return null;
        // No new opening into the old pocket, nor a new stone on a liberty.
        for (int x = 0; x < 19; x++) for (int y = 0; y < 19; y++) {
            if (!EnclosedCut.beside(keep, x, y)) continue;
            if ((e.stone(x, y) == Intersection.EMPTY) != (c.stone(x, y) == Intersection.EMPTY)) return null;
        }
        return c;
    }

    private Extraction rewall(Extraction e, Extraction c) {
        int attacker = c.attacker(), defender = GameRecord.other(attacker);
        for (Point p : c.patches) c.added.board[p.x][p.y].stone = Intersection.EMPTY;
        c.patches.clear();
        c.cuts.clear();
        for (Point p : c.trimmed) c.shown[p.x][p.y] = true;
        c.trimmed.clear();
        cutter.patch(c, attacker, defender, c.living);
        if (trimWall) cutter.trim(c, attacker);
        EnclosedCut.picture(c);
        EnclosedCut.wallNotes(c);
        return c.stones() < e.stones() ? c : null;
    }

    // Saved cuts may predate the single-layer rule. Give them exactly the
    // same trim as new positions, including corner and liberty protection.
    Extraction thinWall(Extraction e) {
        if (!trimWall || e.byHand() || !e.enclosed || e.open || !e.trimmed.isEmpty()) return null;
        Extraction c = new Extraction(e.board, e.solver);
        c.take(e);
        cutter.trim(c, c.attacker());
        if (c.trimmed.isEmpty() || !wallIntact(e, EnclosedCut.chains(e), c)) return null;
        EnclosedCut.wallNotes(c);
        EnclosedCut.picture(c);
        return c;
    }

    private boolean wallIntact(Extraction e, int[][] before, Extraction c) {
        int[][] after = EnclosedCut.chains(c);
        int[] kept = new int[19 * 19 + 1];
        int attacker = e.attacker();
        for (int x = 0; x < 19; x++) for (int y = 0; y < 19; y++) {
            if (c.stone(x, y) != attacker) continue;
            int id = before[x][y], now = after[x][y];
            if (kept[id] == 0) {
                kept[id] = now;
                int min = Math.min(wallLiberties, EnclosedCut.liberties(e, before, id));
                if (EnclosedCut.liberties(c, after, now) < min) return false;
            } else if (kept[id] != now) return false;
        }
        return true;
    }

    // the stones of the group's that hold no liberty of their own, turned into stones of the
    // wall one at a time until none is left: the stones that were turned, in that order
    private List<Point> tails(Extraction c, int attacker, int defender) {
        List<Point> out = new ArrayList<>();
        boolean again = true;
        while (again) {
            again = false;
            int[][] chain = EnclosedCut.chains(c);
            for (int x = 0; x < 19 && !again; x++)
                for (int y = 0; y < 19 && !again; y++) {
                    if (c.stone(x, y) != defender || !c.inside[x][y] || !tail(c, chain, x, y, attacker, defender)) continue;
                    Point p = new Point(x, y);
                    c.shown[x][y] = false;
                    c.added.board[x][y].stone = attacker;
                    c.inside[x][y] = false;
                    c.core[x][y] = false;
                    c.stakes.remove(p);
                    c.turned.add(p);
                    out.add(p);
                    again = true;
                }
        }
        return out;
    }

    // a stone of the wall: the attacker's, not inside and not at stake, and the attacker's
    // whoever moves first in the fight as the game has it. a stone the wall was given, or one
    // turned before, is one
    private boolean wall(Extraction c, int x, int y, int attacker) {
        Point p = new Point(x, y);
        if (c.stone(x, y) != attacker || c.inside[x][y] || c.stakes.contains(p)) return false;
        if (c.turned.contains(p) || c.patches.contains(p)) return true;
        if (c.board.board[x][y].stone != attacker) return false;
        LocalRead r = c.local;
        int sign = attacker == r.a.mover ? 1 : -1;
        return Math.min(sign * r.own(r.solved, x, y), sign * r.own(r.pass, x, y)) >= alive;
    }

    private boolean wallBeside(Extraction c, int x, int y, int attacker) {
        for (int[] d : SIDES) {
            int nx = x + d[0], ny = y + d[1];
            if (nx >= 0 && ny >= 0 && nx < 19 && ny < 19 && wall(c, nx, ny, attacker)) return true;
        }
        return false;
    }

    private boolean tail(Extraction c, int[][] chain, int x, int y, int attacker, int defender) {
        int id = chain[x][y], size = 0;
        for (int i = 0; i < 19; i++)
            for (int j = 0; j < 19; j++) if (chain[i][j] == id) size++;
        if (size - 1 < keeps || EnclosedCut.liberties(c, chain, id) < 2) return false;
        Point first = null;
        for (int[] d : SIDES) {
            int nx = x + d[0], ny = y + d[1];
            if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19) continue;
            int s = c.stone(nx, ny);
            if (s == defender) {
                if (first == null) first = new Point(nx, ny);
            } else if (s == attacker) {
                if (!wall(c, nx, ny, attacker) || EnclosedCut.liberties(c, chain, chain[nx][ny]) < wallLiberties) return false;
            } else {
                // an empty point: inside, the wall against it already, and a liberty of the
                // chain's without this stone
                if (!c.inside[nx][ny] || !wallBeside(c, nx, ny, attacker)) return false;
                boolean held = false;
                for (int[] k : SIDES) {
                    int mx = nx + k[0], my = ny + k[1];
                    if (mx < 0 || my < 0 || mx >= 19 || my >= 19 || (mx == x && my == y)) continue;
                    if (chain[mx][my] == id) held = true;
                }
                if (!held) return false;
            }
        }
        if (first == null) return false;
        // the corners: no point there that could be an eye, and no stone of the fight's
        for (int[] d : CORNERS) {
            int nx = x + d[0], ny = y + d[1];
            if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19) continue;
            int s = c.stone(nx, ny);
            if (s == attacker && !wall(c, nx, ny, attacker)) return false;
            if (s == Intersection.EMPTY && c.inside[nx][ny] && !wallBeside(c, nx, ny, attacker)) return false;
        }
        // one chain still without it
        boolean[][] seen = new boolean[19][19];
        java.util.ArrayDeque<Point> todo = new java.util.ArrayDeque<>();
        todo.add(first);
        seen[first.x][first.y] = true;
        int reached = 0;
        while (!todo.isEmpty()) {
            Point p = todo.poll();
            reached++;
            for (int[] d : SIDES) {
                int nx = p.x + d[0], ny = p.y + d[1];
                if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || seen[nx][ny] || chain[nx][ny] != id || (nx == x && ny == y)) continue;
                seen[nx][ny] = true;
                todo.add(new Point(nx, ny));
            }
        }
        return reached == size - 1;
    }
}
