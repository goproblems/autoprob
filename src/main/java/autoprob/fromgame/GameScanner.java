package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import autoprob.go.Board;
import autoprob.go.Intersection;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.KataQuery;

// goes through a whole game for the positions a problem could be cut from, with one quick
// look at every position.
//
// the old search looked for a mistake: a move after which stones belong to someone else. that
// misses every position where the right move was played, and every one where the mover
// played elsewhere and the opponent did not punish it either.
//
// what marks a position is that something is there to be taken by whoever moves first, and
// that shows in the looks at the positions before and after it, since the side to move
// alternates. katago's ownership at a position is with its mover playing best. so:
//   - stones that are the mover's at this position and the opponent's at the next: the
//     mover's move in the game did not secure them (missed).
//   - stones that were the opponent's at the position before and are the mover's now: the
//     opponent's last move left them to be taken (open).
// a position with either is one where moving first decides those stones. where the stones
// were open and the game went on without losing them, the game's move was an answer, or a
// move elsewhere that the opponent had to answer or did not punish: two players can overlook
// a weakness for twenty moves, and every one of those positions is open. where the game's
// move let them go, it was a mistake.
public class GameScanner {
    private final Engine engine;
    private final int visits;
    private final double stoneSwing;
    private final int minStones;
    private KataAnalysisResult[] looks;

    // one position of the game, as the scan sees it
    public static class Turn {
        public int turn;
        public String mover;
        public String played;      // the game's move from here, or null at the end
        public String best;        // katago's first choice
        public double bestPrior;
        public double lead;        // the mover's
        public double loss;        // the points the game's move gave up
        public int missed;         // stones the mover has here and not after the game's move
        public int open;           // stones the opponent's last move left to be taken
        public List<String> stones = new ArrayList<>(); // those stones
        public List<String> let = new ArrayList<>();    // the stones the game's move let go
        // from a look at the position with the mover passing (first): the stones on the board
        // that are the mover's when it moves first and the opponent's when it passes, and what
        // moving first is worth in points. whether the game's move was right says nothing here
        public List<String> first = new ArrayList<>();
        public double gain;
        // how much of a player's play here goes to a move katago has within a few points of
        // its best one (the human policy at one rank): how likely the move is to be found. -1
        // when not asked
        public double human = -1;
        // the stones a search takes the position to be about: let, or first
        public List<String> about = new ArrayList<>();
        // open: stones are there to take, and the game went on without losing them. missed:
        // the game's move let them go. null: nothing much changes hands here
        public String kind;

        public int size() {
            return Math.max(missed, open);
        }
    }

    public GameScanner(Properties props, Engine engine) {
        this.engine = engine;
        this.visits = Integer.parseInt(props.getProperty("fromgame.scan_visits", "150"));
        this.stoneSwing = Double.parseDouble(props.getProperty("fromgame.stone_swing", "1.0"));
        this.minStones = Integer.parseInt(props.getProperty("fromgame.scan_min_stones", "4"));
    }

    // every position of the game; the ones worth a look have a kind
    public List<Turn> scan(GameRecord game) throws Exception {
        return scan(game, 0, visits);
    }

    // the positions from a turn on, each read at so many visits: a search for life and death
    // has no use for the opening, and gives every position a glance before it gives any a look
    public List<Turn> scan(GameRecord game, int first, int v) throws Exception {
        int n = game.turns();
        first = Math.max(0, Math.min(first, n));
        List<Integer> turns = new ArrayList<>();
        // the position before the first is needed for what its move left open
        for (int t = Math.max(0, first - 1); t <= n; t++) turns.add(t);
        KataAnalysisResult[] k = read(game, turns, v);
        looks = k;
        List<Turn> out = new ArrayList<>();
        for (int t = first; t <= n; t++) out.add(turn(game, t, k));
        return out;
    }

    // the looks the last scan took, by turn: for a caller that holds them against more looks
    public KataAnalysisResult[] looks() {
        return looks;
    }

    // the positions asked for, by turn; null where none was asked
    public KataAnalysisResult[] read(GameRecord game, java.util.Collection<Integer> turns, int v) throws Exception {
        KataQuery q = game.queryAll();
        q.analyzeTurns = new ArrayList<>(new java.util.TreeSet<>(turns));
        q.maxVisits = v;
        q.includePolicy = false;
        engine.brain.doQuery(q);
        KataAnalysisResult[] k = new KataAnalysisResult[game.turns() + 1];
        for (int t : q.analyzeTurns) {
            k[t] = engine.brain.getResult(q.id, t);
            if (k[t].isError()) throw new Engine.EngineException(k[t].error);
        }
        return k;
    }

    public int visits() {
        return visits;
    }

    // the positions asked for with their mover passing, by turn; null where none was asked,
    // and where katago gave no answer (a pass that ends the game)
    public KataAnalysisResult[] readPassed(GameRecord game, java.util.Collection<Integer> turns, int v) throws Exception {
        KataAnalysisResult[] k = new KataAnalysisResult[game.turns() + 1];
        java.util.Map<Integer, KataQuery> asked = new java.util.TreeMap<>();
        for (int t : new java.util.TreeSet<>(turns)) {
            KataQuery q = game.query(t, List.of(java.util.Arrays.asList(Intersection.color2katagoname(game.toMove(t)), "pass")));
            q.maxVisits = v;
            q.includePolicy = false;
            engine.brain.doQuery(q);
            asked.put(t, q);
        }
        for (java.util.Map.Entry<Integer, KataQuery> a : asked.entrySet()) {
            KataAnalysisResult r = engine.brain.getResult(a.getValue().id, a.getValue().analyzeTurns.get(0));
            if (r.isError()) {
                if (!engine.brain.isAlive()) throw new Engine.EngineException(r.error);
                continue;
            }
            k[a.getKey()] = r;
        }
        return k;
    }

    // what moving first decides at a position, from its own look and the look with its mover
    // passing: put into the turn
    public void first(GameRecord game, Turn turn, KataAnalysisResult here, KataAnalysisResult passed) {
        turn.first.clear();
        turn.gain = 0;
        if (here == null || passed == null) return;
        int sign = game.toMove(turn.turn) == Intersection.BLACK ? 1 : -1;
        for (Point p : flips(game.at(turn.turn).board, here, passed, sign)) turn.first.add(Intersection.toGTPloc(p.x, p.y, 19));
        turn.gain = sign * (here.rootInfo.scoreLead - passed.rootInfo.scoreLead);
    }

    // one position as the scan sees it, from its own look and the looks at the positions on
    // either side of it, where those were taken
    public Turn turn(GameRecord game, int t, KataAnalysisResult[] k) {
        int n = game.turns();
        Turn turn = new Turn();
        turn.turn = t;
        int mover = game.toMove(t);
        int sign = mover == Intersection.BLACK ? 1 : -1;
        turn.mover = Intersection.color2katagoname(mover);
        turn.lead = sign * k[t].rootInfo.scoreLead;
        if (!k[t].moveInfos.isEmpty()) {
            turn.best = k[t].moveInfos.get(0).move;
            turn.bestPrior = k[t].moveInfos.get(0).prior;
        }
        Board board = game.at(t).board;
        List<Point> missed = new ArrayList<>(), open = new ArrayList<>();
        if (t < n) turn.played = game.move(t).get(1);
        if (t < n && k[t + 1] != null) {
            turn.loss = turn.lead - sign * k[t + 1].rootInfo.scoreLead;
            missed = flips(board, k[t], k[t + 1], sign);
        }
        if (t > 0 && k[t - 1] != null) open = flips(board, k[t], k[t - 1], sign);
        turn.missed = missed.size();
        turn.open = open.size();
        for (Point p : missed) turn.let.add(Intersection.toGTPloc(p.x, p.y, 19));
        for (Point p : missed.size() >= open.size() ? missed : open) turn.stones.add(Intersection.toGTPloc(p.x, p.y, 19));
        if (turn.size() >= minStones) turn.kind = turn.missed >= minStones ? "missed" : "open";
        return turn;
    }

    // the stones on the board that are the mover's by the first look and not by the second
    private List<Point> flips(Board board, KataAnalysisResult here, KataAnalysisResult there, int sign) {
        List<Point> out = new ArrayList<>();
        for (int y = 0; y < 19; y++)
            for (int x = 0; x < 19; x++) {
                if (board.board[x][y].stone == Intersection.EMPTY) continue;
                double d = sign * (here.ownership.get(x + y * 19) - there.ownership.get(x + y * 19));
                if (d >= stoneSwing) out.add(new Point(x, y));
            }
        return out;
    }
}
