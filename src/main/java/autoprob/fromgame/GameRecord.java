package autoprob.fromgame;

import java.awt.Point;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import autoprob.QueryBuilder;
import autoprob.go.Board;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.go.action.MoveAction;
import autoprob.go.parse.Parser;
import autoprob.katastruct.KataQuery;

// a game record as the engine needs it: the main line with the position after every move,
// the moves in katago's form, and the komi and rules the game was played under.
//
// turn t is the position after t moves, as katago numbers them, so the move played from
// turn t is move t + 1 of the game.
public class GameRecord {
    public final String name;
    public final Node root;
    public final double komi;
    public final String rules;
    // line.get(t): the node after t moves; moves.get(t): the move played from turn t
    private final List<Node> line = new ArrayList<>();
    private final List<List<String>> moves = new ArrayList<>();
    private int asked = 0;

    public static GameRecord load(File file) throws Exception {
        String sgf = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        return new GameRecord(file.getName(), new Parser().parse(sgf));
    }

    public GameRecord(String name, Node root) {
        this.name = name;
        this.root = root;
        if (root.board.boardX != 19 || root.board.boardY != 19) {
            throw new IllegalArgumentException("only 19x19 games are read, this one is " + root.board.boardX + "x" + root.board.boardY);
        }
        this.komi = komi(root.getXtra("KM"));
        this.rules = rules(root.getXtra("RU"));
        line.add(root);
        int color = root.getToMove();
        for (Node n = root.favoriteSon(); n != null; n = n.favoriteSon()) {
            MoveAction ma = n.getMoveAction();
            if (ma == null) continue; // a node with no move: nothing to play
            boolean pass = ma.loc.x < 0 || ma.loc.y < 0 || ma.loc.x >= 19 || ma.loc.y >= 19;
            // a pass in the record comes without its color
            if (!pass) color = ma.stone;
            moves.add(Arrays.asList(Intersection.color2katagoname(color),
                    pass ? "pass" : Intersection.toGTPloc(ma.loc.x, ma.loc.y, 19)));
            line.add(n);
            color = other(color);
        }
    }

    // komi in points, as katago takes it: whole and half points only (see
    // QueryBuilder.komiPoints for fox's hundredths)
    static double komi(String km) {
        return Math.round(QueryBuilder.komiPoints(km) * 2) / 2.0;
    }

    static String rules(String ru) {
        String r = ru == null ? "" : ru.trim().toLowerCase();
        if (r.startsWith("jap") || r.equals("jp")) return "japanese";
        if (r.startsWith("kor") || r.equals("kr")) return "korean";
        if (r.startsWith("aga")) return "aga";
        if (r.startsWith("nz") || r.startsWith("new zealand")) return "new-zealand";
        return "chinese";
    }

    public static int other(int color) {
        return color == Intersection.BLACK ? Intersection.WHITE : Intersection.BLACK;
    }

    // how many moves the game has: its turns run from 0 to this
    public int turns() {
        return moves.size();
    }

    public Node at(int turn) {
        return line.get(turn);
    }

    // the move played from a turn as {color, point}, or null at the end of the game
    public List<String> move(int turn) {
        return turn < moves.size() ? moves.get(turn) : null;
    }

    // the move played from a turn as a board point, or null for none or a pass
    public Point point(int turn) {
        List<String> m = move(turn);
        if (m == null || m.get(1).equals("pass")) return null;
        return Intersection.gtp2point(m.get(1));
    }

    public int toMove(int turn) {
        if (turn < moves.size()) return moves.get(turn).get(0).equals("B") ? Intersection.BLACK : Intersection.WHITE;
        if (turn == 0) return root.getToMove();
        return moves.get(turn - 1).get(0).equals("B") ? Intersection.WHITE : Intersection.BLACK;
    }

    public String info(String tag) {
        return root.getXtra(tag);
    }

    // a query for the position at a turn with the game's whole history, so that katago knows
    // the ko and what was just played, with more moves played on from there when given.
    // analyzeTurns is the one position; the caller sets visits and what to report
    public KataQuery query(int turn, List<List<String>> more) {
        KataQuery q = new KataQuery();
        q.id = "game" + turn + "_" + (asked++) + "_" + Long.toHexString(Double.doubleToLongBits(Math.random())).substring(4, 10);
        q.rules = rules;
        q.komi = komi;
        q.initialStones = stones(root.board);
        q.initialPlayer = Intersection.color2katagoname(toMove(0));
        q.moves = new ArrayList<>(moves.subList(0, turn));
        if (more != null) q.moves.addAll(more);
        q.analyzeTurns = new ArrayList<>();
        q.analyzeTurns.add(q.moves.size());
        q.includeOwnership = true;
        q.includeOwnershipStdev = false;
        q.includeMovesOwnership = false;
        q.includePolicy = true;
        return q;
    }

    // a query for every position of the game at once, for the scan
    public KataQuery queryAll() {
        KataQuery q = query(moves.size(), null);
        q.analyzeTurns = new ArrayList<>();
        for (int t = 0; t <= moves.size(); t++) q.analyzeTurns.add(t);
        return q;
    }

    public static List<List<String>> stones(Board b) {
        List<List<String>> out = new ArrayList<>();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                int s = b.board[x][y].stone;
                if (s == Intersection.BLACK) out.add(Arrays.asList("B", Intersection.toGTPloc(x, y, 19)));
                else if (s == Intersection.WHITE) out.add(Arrays.asList("W", Intersection.toGTPloc(x, y, 19)));
            }
        return out;
    }
}
