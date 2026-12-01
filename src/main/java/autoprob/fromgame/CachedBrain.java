package autoprob.fromgame;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import com.google.gson.Gson;

import autoprob.KataBrain;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.KataQuery;

// a katago that keeps every answer on disk by its question, and gives the kept answer again
// without asking (fromgame.cache_dir). for working on what is made of katago's answers without
// waiting for them each time: a run whose questions were all asked before takes seconds, and
// comes out the same, where katago's own answers vary a little from run to run. everything
// that takes a KataBrain can be given this one, the validator's tree generator included.
//
// the engine itself is started only when a question comes that has no kept answer.
public class CachedBrain extends KataBrain {
    private final Properties props;
    private final File dir;
    private final Gson gson = new Gson();
    private KataBrain engine;
    // answers ready for getResult, by id and turn
    private final Map<String, KataAnalysisResult> ready = new HashMap<>();
    // where the answer of a question the engine was asked is to be kept, by id and turn
    private final Map<String, File> pending = new HashMap<>();
    private long asked = 0, kept = 0;
    private volatile long deadline;
    // off: questions go to the engine, and nothing is looked up or kept
    private volatile boolean keeping = true;
    // the files written since track(), or null when nothing is being followed
    private List<File> tracked;

    public CachedBrain(Properties props, File dir) {
        super();
        this.props = props;
        this.dir = dir;
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IllegalArgumentException("cannot make the cache folder " + dir);
        }
        this.modelPath = props.getProperty("kata.model", "").trim();
    }

    // a KataBrain for these settings: this one when fromgame.cache_dir is set, else katago itself
    public static KataBrain open(Properties props) throws Exception {
        String cache = props.getProperty("fromgame.cache_dir");
        if (cache == null || cache.isBlank()) return new KataBrain(props);
        return new CachedBrain(props, new File(cache.trim()));
    }

    private synchronized KataBrain engine() throws Exception {
        if (engine == null) {
            engine = new KataBrain(props);
            engine.setDeadline(deadline);
        }
        return engine;
    }

    // a question's name: everything asked but its id, for one of its turns
    private String key(KataQuery q, int turn) throws Exception {
        String id = q.id;
        List<Integer> turns = q.analyzeTurns;
        q.id = null;
        q.analyzeTurns = List.of(turn);
        String json = gson.toJson(q, KataQuery.class) + "|" + modelPath;
        q.id = id;
        q.analyzeTurns = turns;
        byte[] sha = MessageDigest.getInstance("SHA-1").digest(json.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) sb.append(String.format("%02x", sha[i]));
        return sb.toString();
    }

    // for questions whose answers are not worth the room on disk: a quick look at every
    // position of a game is hundreds of answers
    public void setKeeping(boolean keeping) {
        this.keeping = keeping;
    }

    // from here on the answers kept are remembered, to be dropped again with discard() or
    // left with keep(): a search keeps what it asked about a position only when the position
    // turns out worth showing
    public synchronized void track() {
        tracked = new ArrayList<>();
    }

    public synchronized void keep() {
        tracked = null;
    }

    public synchronized int discard() {
        int n = 0;
        if (tracked != null) for (File f : tracked) if (f.delete()) n++;
        tracked = null;
        return n;
    }

    @Override
    public void doQuery(KataQuery query) throws Exception {
        long end = deadline;
        if (end > 0 && System.currentTimeMillis() > end) throw new OutOfTime();
        if (!keeping) {
            engine().doQuery(query);
            return;
        }
        List<Integer> turns = query.analyzeTurns == null || query.analyzeTurns.isEmpty() ? List.of(0) : query.analyzeTurns;
        List<Integer> missing = new ArrayList<>();
        Map<Integer, File> files = new HashMap<>();
        for (int turn : turns) {
            File f = new File(dir, key(query, turn) + ".json");
            files.put(turn, f);
            if (f.isFile()) {
                KataAnalysisResult r = gson.fromJson(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), KataAnalysisResult.class);
                r.id = query.id;
                r.turnNumber = turn;
                synchronized (this) {
                    ready.put(query.id + turn, r);
                    kept++;
                }
            } else {
                missing.add(turn);
            }
        }
        if (missing.isEmpty()) return;
        synchronized (this) {
            for (int turn : missing) pending.put(query.id + turn, files.get(turn));
            asked += missing.size();
        }
        // only the turns with no kept answer are asked
        List<Integer> all = query.analyzeTurns;
        query.analyzeTurns = missing;
        try {
            engine().doQuery(query);
        } finally {
            query.analyzeTurns = all;
        }
    }

    @Override
    public KataAnalysisResult getResult(String id, int targetTurn) {
        File keep;
        synchronized (this) {
            KataAnalysisResult r = ready.remove(id + targetTurn);
            if (r != null) return r;
            keep = pending.remove(id + targetTurn);
        }
        KataAnalysisResult r;
        try {
            r = engine().getResult(id, targetTurn);
        } catch (Exception e) {
            r = new KataAnalysisResult();
            r.id = id;
            r.turnNumber = targetTurn;
            r.error = "could not start katago: " + e.getMessage();
            return r;
        }
        if (keep != null && !r.isError()) {
            try {
                Files.write(keep.toPath(), gson.toJson(r).getBytes(StandardCharsets.UTF_8));
                synchronized (this) {
                    if (tracked != null) tracked.add(keep);
                }
            } catch (Exception e) {
                System.out.println("could not keep an answer in " + keep + ": " + e.getMessage());
            }
        }
        return r;
    }

    @Override
    public boolean isAlive() {
        return engine == null || engine.isAlive();
    }

    @Override
    public void setDeadline(long deadline) {
        this.deadline = deadline;
        if (engine != null) engine.setDeadline(deadline);
    }

    @Override
    public void stopKataBrain() {
        if (engine != null) engine.stopKataBrain();
        engine = null;
    }

    // how many positions the engine was asked, and how many came from the cache
    public String counts() {
        return asked + " positions asked of katago, " + kept + " from the cache";
    }
}
