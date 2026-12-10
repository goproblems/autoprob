package autoprob.analysis;

import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.KataQuery;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/** One cancellable search. Restarting a session starts fresh visits, never sums old searches. */
final class LiveAnalysis {
    private final Properties props;

    private static final class Options {
        Boolean includePolicy;
        Boolean includeOwnership;
        Boolean includeOwnershipStdev;
        Boolean includeMovesOwnership;
        Boolean includeMovesOwnershipStdev;
        Boolean includePVVisits;
        Boolean includeNoResultValue;
        Integer analysisPVLen;
        String perspective;
        Integer rootNumSymmetriesToSample;
        Double focusProb;
        List<Double> focusWeights;
        Integer maxVisits;
        Double maxTime;
    }

    LiveAnalysis(Properties props) { this.props = props; }

    JsonObject analyze(AnalysisTask task, AnalysisKataBrain brain, ReviewAnalysis.Progress progress) throws Exception {
        Gson gson = new Gson();
        KataQuery query = gson.fromJson(task.payload, KataQuery.class);
        Options options = task.payload.has("options")
            ? gson.fromJson(task.payload.get("options"), Options.class) : new Options();
        int size = task.payload.get("boardSize").getAsInt();
        int turn = query.moves.size();
        query.boardXSize = size;
        query.boardYSize = size;
        query.analyzeTurns = List.of(turn);
        query.id = "live:" + task.id + ":" + UUID.randomUUID() + ":";
        query.includeOwnership = !Boolean.FALSE.equals(options.includeOwnership);
        query.includePolicy = !Boolean.FALSE.equals(options.includePolicy);
        query.includeOwnershipStdev = options.includeOwnershipStdev;
        query.includeMovesOwnership = Boolean.TRUE.equals(options.includeMovesOwnership);
        query.includeMovesOwnershipStdev = options.includeMovesOwnershipStdev;
        query.includePVVisits = options.includePVVisits;
        query.includeNoResultValue = options.includeNoResultValue;
        query.analysisPVLen = options.analysisPVLen;
        query.focusProb = options.focusProb;
        query.focusWeights = options.focusWeights;
        int visitLimit = Integer.parseInt(props.getProperty("live.max_visits"));
        query.maxVisits = options.maxVisits == null ? visitLimit : Math.min(visitLimit, options.maxVisits);
        query.reportDuringSearchEvery = Double.parseDouble(props.getProperty("live.report_interval_seconds"));
        query.overrideSettings = new KataQuery.OverrideSettings();
        query.overrideSettings.ignorePreRootHistory = false;
        query.overrideSettings.humanSLProfile = "";
        query.overrideSettings.rootNumSymmetriesToSample = options.rootNumSymmetriesToSample;
        query.overrideSettings.reportAnalysisWinratesAs = "side-to-move".equals(options.perspective)
            ? "sidetomove" : options.perspective;
        if (!props.getProperty("kata.human_model", "").isBlank()) {
            query.overrideSettings.humanSLRootExploreProbWeightless = 0.0;
            query.overrideSettings.humanSLRootExploreProbWeightful = 0.0;
            query.overrideSettings.humanSLPlaExploreProbWeightful = 0.0;
            query.overrideSettings.humanSLOppExploreProbWeightful = 0.0;
        }
        long deadline = Instant.parse(task.payload.get("expiresAt").getAsString()).toEpochMilli();
        double secondsRemaining = Math.max(0.1, (deadline - System.currentTimeMillis()) / 1000.0);
        query.overrideSettings.maxTime = options.maxTime == null ? secondsRemaining : Math.min(secondsRemaining, options.maxTime);
        ReviewAnalysis normalizer = new ReviewAnalysis(props);
        BlockingQueue<KataAnalysisResult> updates = brain.streamQuery(query);
        int sequence = 0;
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Live analysis stopped");
            KataAnalysisResult result = updates.poll(1, TimeUnit.SECONDS);
            if (result == null) {
                if (!brain.isAlive()) throw new IllegalStateException("KataGo exited during live analysis");
                if (System.currentTimeMillis() > deadline + 10000) throw new IllegalStateException("Live analysis exceeded its time limit");
                continue;
            }
            if (result.isError() || result.rootInfo == null) throw new IllegalStateException("KataGo: " + result.error);
            if (query.includePolicy && result.policy == null) throw new IllegalStateException("KataGo live analysis has no Policy distribution");
            JsonObject position = normalizer.normalize(result, turn, size, query.analysisPVLen);
            String perspective = switch (options.perspective == null ? "black" : options.perspective) {
                case "side-to-move" -> "B".equals(result.rootInfo.currentPlayer) ? "black" : "white";
                case "white" -> "white";
                default -> "black";
            };
            if ("white".equals(perspective)) position.addProperty("perspective", perspective);
            JsonObject snapshot = normalizer.envelope(List.of(position), brain, perspective);
            if (task.payload.has("options")) snapshot.addProperty("optionsApplied", true);
            snapshot.addProperty("generation", task.generation);
            snapshot.addProperty("sequence", ++sequence);
            snapshot.addProperty("isDuringSearch", Boolean.TRUE.equals(result.isDuringSearch));
            if (!Boolean.TRUE.equals(result.isDuringSearch)) return snapshot;
            progress.accept(snapshot);
        }
    }
}
