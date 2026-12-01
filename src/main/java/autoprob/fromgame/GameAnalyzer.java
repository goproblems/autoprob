package autoprob.fromgame;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

import autoprob.go.Intersection;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.KataQuery;

// asks the engine about positions of a game on the whole board
public class GameAnalyzer {
    private final Engine engine;
    private final int visits;
    private final String[] ranks;
    private final Properties props;

    public GameAnalyzer(Properties props, Engine engine) {
        this.props = props;
        this.engine = engine;
        this.visits = Integer.parseInt(props.getProperty("fromgame.assess_visits", "3000"));
        this.ranks = props.getProperty("fromgame.human_ranks", "15k,10k,5k,1d,5d,9d").split(",");
    }

    // one position in depth: the mover playing its best, the mover passing, the game's own
    // move, and what players of several ranks would play
    public Assessment assess(GameRecord game, int turn) throws Exception {
        Assessment a = new Assessment(game, turn);
        a.best = position(game, turn, null, visits);
        String mover = Intersection.color2katagoname(a.mover);
        a.pass = position(game, turn, List.of(Arrays.asList(mover, "pass")), visits);
        if (turn < game.turns()) a.played = position(game, turn + 1, null, visits);
        for (String rank : ranks) {
            a.human.put(rank.trim(), engine.humanPolicy(game.query(turn, null), rank));
        }
        // the fight the position is about, read with both sides kept to it: what the problem
        // is cut from. fromgame.cut=walls goes by the whole-board look alone, as before
        if (!props.getProperty("fromgame.cut", "enclosed").equals("walls")) {
            a.focus = new ProblemExtractor(props).focus(a);
            if (a.focus != null) a.local = LocalRead.read(props, engine, a, a.focus.stones);
        }
        return a;
    }

    public KataAnalysisResult position(GameRecord game, int turn, List<List<String>> more, int v) throws Exception {
        KataQuery q = game.query(turn, more);
        q.maxVisits = v;
        return engine.ask(q);
    }

    // the position after a move from a turn
    public KataAnalysisResult after(GameRecord game, int turn, int color, String gtp, int v) throws Exception {
        List<List<String>> more = new ArrayList<>();
        more.add(Arrays.asList(Intersection.color2katagoname(color), gtp));
        return position(game, turn, more, v);
    }
}
