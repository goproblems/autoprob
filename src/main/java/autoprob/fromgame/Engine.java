package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayList;
import java.util.List;

import autoprob.KataBrain;
import autoprob.go.Intersection;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.KataQuery;

// asks katago one position at a time and waits for the answer, with the one retry the
// validator's analyzer gives a query the engine stalled on
public class Engine {
    public final KataBrain brain;
    private long queries = 0;
    private long visits = 0;

    public Engine(KataBrain brain) {
        this.brain = brain;
    }

    public KataAnalysisResult ask(KataQuery q) throws Exception {
        int turn = q.analyzeTurns.get(0);
        brain.doQuery(q);
        KataAnalysisResult r = brain.getResult(q.id, turn);
        if (r.isError() && brain.isAlive()) {
            q.id = q.id + "r";
            brain.doQuery(q);
            r = brain.getResult(q.id, turn);
        }
        if (r.isError()) throw new EngineException(r.error);
        queries++;
        if (r.rootInfo != null && r.rootInfo.visits != null) visits += r.rootInfo.visits;
        return r;
    }

    // what a player of a rank would play here: the human policy over the board's points, pass
    // last, from one evaluation of the human net. rank as katago names its profiles' ranks,
    // such as 5k or 3d
    public double[] humanPolicy(KataQuery q, String rank) throws Exception {
        q.maxVisits = 1;
        q.includeOwnership = false;
        q.includePolicy = true;
        q.overrideSettings = new KataQuery.OverrideSettings();
        q.overrideSettings.humanSLProfile = profile(rank);
        KataAnalysisResult r = ask(q);
        if (r.humanPolicy == null) throw new EngineException("no human policy in the answer: is kata.human_model set?");
        double[] out = new double[r.humanPolicy.size()];
        for (int i = 0; i < out.length; i++) out[i] = Math.max(0, r.humanPolicy.get(i));
        return out;
    }

    // the human net's profile for a rank: players of that rank in recent years
    public static String profile(String rank) {
        return "rank_" + rank.trim();
    }

    public long queries() {
        return queries;
    }

    public long visits() {
        return visits;
    }

    public static class EngineException extends Exception {
        public EngineException(String message) {
            super(message);
        }
    }

    // the points of a policy at least min, most likely first
    public static List<Point> likely(double[] policy, double min) {
        List<Point> out = new ArrayList<>();
        for (int i = 0; i < 361 && i < policy.length; i++) {
            if (policy[i] >= min) out.add(new Point(i % 19, i / 19));
        }
        out.sort((a, b) -> Double.compare(policy[b.x + b.y * 19], policy[a.x + a.y * 19]));
        return out;
    }

    public static String gtp(Point p) {
        return Intersection.toGTPloc(p.x, p.y, 19);
    }
}
