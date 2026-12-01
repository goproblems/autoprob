package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayList;
import java.util.List;

import autoprob.go.Board;
import autoprob.go.Intersection;
import autoprob.go.Node;

// a problem cut from a position of a game: which part of the board it is about, which of the
// game's stones it shows, and the walls around it.
//
// the game's board is kept whole. the problem is the stones marked shown, with the walls
// (ProblemFrame) on the first line outside its area; everything else the game has on the
// board stays where it is for reading the position in its own surroundings
// (GameFrame.inGame).
public class Extraction {
    public final Board board;  // the game's position
    public final int solver;   // the side to play
    // what katago made of the position the problem was cut from: the walls are taken from it
    public Assessment from;
    // the points that change hands with who moves first, stones and empty points
    public final boolean[][] core = new boolean[19][19];
    // the problem's area: the core and the room around it
    public final boolean[][] region = new boolean[19][19];
    // the stones the problem shows
    public final boolean[][] shown = new boolean[19][19];
    // the stones that change hands
    public final List<Point> stakes = new ArrayList<>();
    // stones the problem has that the game does not: none as extracted, there for edits
    public final Board added = new Board();
    public int margin;
    public final List<String> notes = new ArrayList<>();

    // what stands around the problem when it is read on its own (ProblemFrame): every stone
    // outside the area
    public final Board frame = new Board();
    // the first line of it, the wall: drawn and saved with the problem
    public final boolean[][] wall = new boolean[19][19];
    // wall points whose color was set by hand
    public final Board wallSaid = new Board();
    public final List<String> frameNotes = new ArrayList<>();

    // cut as a group in its enclosure (EnclosedCut): no walls are drawn, the stones of the
    // other side around the group are the wall
    public boolean enclosed;
    // the fight read on its own, on the game's board, which the cut was made from
    public LocalRead local;
    // the points inside the enclosure: the stones at stake, what lies with them, and the
    // empty points the fight is played on
    public final boolean[][] inside = new boolean[19][19];
    // stones the wall got that the game does not have: they are in added too
    public final List<Point> patches = new ArrayList<>();
    // stones of the game's on the wall's side that the problem leaves out, since they only
    // stand behind the wall (EnclosedCut.trim)
    public final List<Point> trimmed = new ArrayList<>();
    // stones of the defender's near the group that the problem leaves out, and its chains
    // near the group that live whatever happens in the fight
    public final List<Point> leftOut = new ArrayList<>();
    public final List<Point> friends = new ArrayList<>();
    // chains of the defender's that would have been inside and were kept out because the
    // user said they are no part of the problem (fromgame.without)
    public final List<Point> without = new ArrayList<>();
    // stones at stake only because the fight was read with both sides kept to it: in the
    // game they get out
    public final List<Point> escapes = new ArrayList<>();
    // corners of the wall where the game has a living stone of the defender's: the wall is
    // cut there
    public final List<Point> cuts = new ArrayList<>();
    // the group is not shut in: it has a way out, or living stones of its own beside it
    public boolean open;

    public Extraction(Board board, int solver) {
        this.board = board;
        this.solver = solver;
    }

    public boolean empty() {
        return stakes.isEmpty();
    }

    // becomes another cut of the same position: a cut that was made again (CutCheck.tidy) is
    // put into the one it replaces, so that whoever holds that one holds the new cut
    public void take(Extraction o) {
        from = o.from;
        local = o.local;
        enclosed = o.enclosed;
        margin = o.margin;
        open = o.open;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                core[x][y] = o.core[x][y];
                region[x][y] = o.region[x][y];
                shown[x][y] = o.shown[x][y];
                inside[x][y] = o.inside[x][y];
                wall[x][y] = o.wall[x][y];
                added.board[x][y].stone = o.added.board[x][y].stone;
                frame.board[x][y].stone = o.frame.board[x][y].stone;
                wallSaid.board[x][y].stone = o.wallSaid.board[x][y].stone;
            }
        put(stakes, o.stakes);
        put(patches, o.patches);
        put(trimmed, o.trimmed);
        put(leftOut, o.leftOut);
        put(friends, o.friends);
        put(without, o.without);
        put(escapes, o.escapes);
        put(cuts, o.cuts);
        put(notes, o.notes);
        put(frameNotes, o.frameNotes);
    }

    private static <T> void put(List<T> mine, List<T> theirs) {
        List<T> copy = new ArrayList<>(theirs);
        mine.clear();
        mine.addAll(copy);
    }

    // whether the problem is to kill: most of the stones at stake are the opponent's
    public boolean kills() {
        int own = 0, theirs = 0;
        for (Point p : stakes) {
            if (board.board[p.x][p.y].stone == solver) own++;
            else theirs++;
        }
        return theirs > own;
    }

    // the side that is after the stones at stake: the outside of a problem is its
    public int attacker() {
        int opponent = solver == Intersection.BLACK ? Intersection.WHITE : Intersection.BLACK;
        return kills() ? solver : opponent;
    }

    // the stone the problem has at a point: the game's when shown, or one added
    public int stone(int x, int y) {
        int a = added.board[x][y].stone;
        if (a != Intersection.EMPTY) return a;
        return shown[x][y] ? board.board[x][y].stone : Intersection.EMPTY;
    }

    // the wall's stone at a point, or EMPTY
    public int wall(int x, int y) {
        return wall[x][y] ? frame.board[x][y].stone : Intersection.EMPTY;
    }

    // the stone the problem's picture has at a point: its own, or the wall's
    public int drawn(int x, int y) {
        int s = stone(x, y);
        return s != Intersection.EMPTY ? s : wall(x, y);
    }

    public int stones() {
        int n = 0;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) if (stone(x, y) != Intersection.EMPTY) n++;
        return n;
    }

    public int wallStones() {
        int n = 0;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) if (wall(x, y) != Intersection.EMPTY && stone(x, y) == Intersection.EMPTY) n++;
        return n;
    }

    // the rectangle of the area, taking in every stone the problem has: x0, y0, x1, y1, or
    // null when there is none
    public int[] bounds() {
        int x0 = 19, y0 = 19, x1 = -1, y1 = -1;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (!region[x][y] && stone(x, y) == Intersection.EMPTY) continue;
                x0 = Math.min(x0, x);
                y0 = Math.min(y0, y);
                x1 = Math.max(x1, x);
                y1 = Math.max(y1, y);
            }
        return x1 < 0 ? null : new int[]{x0, y0, x1, y1};
    }

    public boolean inArea(int x, int y) {
        int[] r = bounds();
        return r != null && x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3];
    }

    // how many lines a point is from the area: 0 inside it
    public int distance(int x, int y) {
        int[] r = bounds();
        if (r == null) return 99;
        int dx = Math.max(0, Math.max(r[0] - x, x - r[2])), dy = Math.max(0, Math.max(r[1] - y, y - r[3]));
        return Math.max(dx, dy);
    }

    // the area and the stones shown, to put back later
    public boolean[][][] area() {
        boolean[][][] out = new boolean[2][19][19];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                out[0][x][y] = region[x][y];
                out[1][x][y] = shown[x][y];
            }
        return out;
    }

    public void area(boolean[][][] saved) {
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                region[x][y] = saved[0][x][y];
                shown[x][y] = saved[1][x][y];
            }
    }

    public void clearFrame() {
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                frame.board[x][y].stone = Intersection.EMPTY;
                wall[x][y] = false;
            }
        frameNotes.clear();
    }

    public boolean framed() {
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) if (frame.board[x][y].stone != Intersection.EMPTY) return true;
        return false;
    }

    // the problem as it is drawn and saved, on a board of its own: its stones and its walls,
    // the solver to play
    public Node problemRoot() {
        Node root = new Node(null);
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) root.board.board[x][y].stone = drawn(x, y);
        root.defaultToMoveColor = solver;
        root.addXtraTag("PL", solver == Intersection.BLACK ? "B" : "W");
        return root;
    }

    // the rows of the problem, top first: X and O its stones, . empty
    public List<String> rows() {
        return rows(false);
    }

    // the rows of its walls alone
    public List<String> wallRows() {
        return rows(true);
    }

    private List<String> rows(boolean walls) {
        List<String> out = new ArrayList<>();
        for (int y = 0; y < 19; y++) {
            StringBuilder sb = new StringBuilder();
            for (int x = 0; x < 19; x++) {
                int s = stone(x, y);
                if (walls) s = s != Intersection.EMPTY ? Intersection.EMPTY : wall(x, y);
                sb.append(s == Intersection.BLACK ? 'X' : s == Intersection.WHITE ? 'O' : '.');
            }
            out.add(sb.toString());
        }
        return out;
    }

    // for the console: the problem alone, as it is saved. X and O its stones, + after a stone
    // the game does not have, * after a stone at stake, a comma for an empty point inside
    public String alone() {
        StringBuilder sb = new StringBuilder("    A B C D E F G H J K L M N O P Q R S T\n");
        for (int y = 0; y < 19; y++) {
            sb.append(String.format("%3d ", 19 - y));
            for (int x = 0; x < 19; x++) {
                int s = drawn(x, y);
                char c = s == Intersection.BLACK ? 'X' : s == Intersection.WHITE ? 'O' : inside[x][y] ? ',' : '.';
                boolean extra = s != Intersection.EMPTY && board.board[x][y].stone != s;
                sb.append(c).append(extra ? '+' : stakes.contains(new Point(x, y)) ? '*' : ' ');
            }
            sb.append(19 - y).append('\n');
        }
        return sb.toString();
    }

    // for the console: the problem's stones as X and O, the game's other stones as x and o,
    // the stones at stake marked with a star after them, the area's empty points as a comma
    public String picture() {
        StringBuilder sb = new StringBuilder("    A B C D E F G H J K L M N O P Q R S T\n");
        for (int y = 0; y < 19; y++) {
            sb.append(String.format("%3d ", 19 - y));
            for (int x = 0; x < 19; x++) {
                int s = stone(x, y), g = board.board[x][y].stone;
                char c;
                if (s != Intersection.EMPTY) c = s == Intersection.BLACK ? 'X' : 'O';
                else if (g != Intersection.EMPTY) c = g == Intersection.BLACK ? 'x' : 'o';
                else c = region[x][y] ? ',' : '.';
                sb.append(c).append(stakes.contains(new Point(x, y)) ? '*' : ' ');
            }
            sb.append(19 - y).append('\n');
        }
        return sb.toString();
    }

    // for the console: the problem on its own. its stones as X and O, the walls as # (black)
    // and = (white), what stands behind them as x and o with its eyes left blank, the area's
    // empty points as a comma
    public String framePicture() {
        StringBuilder sb = new StringBuilder("    A B C D E F G H J K L M N O P Q R S T\n");
        for (int y = 0; y < 19; y++) {
            sb.append(String.format("%3d ", 19 - y));
            for (int x = 0; x < 19; x++) {
                int s = stone(x, y), f = frame.board[x][y].stone;
                char c;
                if (s != Intersection.EMPTY) c = s == Intersection.BLACK ? 'X' : 'O';
                else if (wall[x][y] && f != Intersection.EMPTY) c = f == Intersection.BLACK ? '#' : '=';
                else if (f != Intersection.EMPTY) c = f == Intersection.BLACK ? 'x' : 'o';
                else c = inArea(x, y) ? ',' : ' ';
                sb.append(c).append(stakes.contains(new Point(x, y)) ? '*' : ' ');
            }
            sb.append(19 - y).append('\n');
        }
        return sb.toString();
    }
}
