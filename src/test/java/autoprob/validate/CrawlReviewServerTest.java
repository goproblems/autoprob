package autoprob.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CrawlReviewServerTest {
    @TempDir
    Path tmp;

    CrawlReviewServer server() {
        Properties props = new Properties();
        props.setProperty("crawl.dir", tmp.toString());
        return new CrawlReviewServer(props);
    }

    static SuggestionDraft draft(int id) {
        SuggestionDraft d = new SuggestionDraft();
        d.problemId = id;
        d.problem = "gp-" + id;
        return d;
    }

    static MissingVariationFinder.Finding finding(MoveClassifier.Level level, String... at) {
        MissingVariationFinder.Finding f = new MissingVariationFinder.Finding();
        f.at = List.of(at);
        f.level = level;
        return f;
    }

    @Test
    void theHeadlineSaysWhatTheCrawlMadeOfTheProblemsCorrectLines() throws Exception {
        Files.writeString(tmp.resolve("problems.jsonl"), """
                {"id":4,"status":"found","result":"seki"}
                {"id":5,"status":"found"}
                {"id":4,"status":"found","result":"kill"}
                """);
        // a later line replaces an earlier
        assertEquals(Map.of("text", "kill"), server().result(draft(4)));
        // judged before the crawl kept it: the shallowest finding's level, where live and kill are one
        Files.createDirectories(tmp.resolve("findings"));
        Files.writeString(tmp.resolve("findings/gp-5.json"), RunRecorder.GSON.toJson(List.of(
                finding(MoveClassifier.Level.KO, "B E2", "W F2"), finding(MoveClassifier.Level.CLEAN, "B E2"))));
        assertEquals(Map.of("text", "live or kill", "old", true), server().result(draft(5)));
        Files.writeString(tmp.resolve("findings/gp-5.json"), RunRecorder.GSON.toJson(List.of(
                finding(MoveClassifier.Level.SEKI), finding(MoveClassifier.Level.KO, "B E2", "W F2"))));
        assertEquals(Map.of("text", "seki", "old", true), server().result(draft(5)));
        // nothing kept and no findings: nothing to say
        assertNull(server().result(draft(6)));
    }

    @Test
    void approvingAllApprovesOnlyWhatIsWaitingForReview() throws Exception {
        assertEquals(List.of(), server().approveAll());
        Files.createDirectories(tmp.resolve("suggestions"));
        for (int id : new int[] {1, 2, 3, 4, 5}) {
            Files.writeString(tmp.resolve("suggestions/gp-" + id + ".json"), RunRecorder.GSON.toJson(draft(id)));
        }
        CrawlReviewServer s = server();
        s.decide("gp-2", "{\"decision\":\"rejected\",\"note\":\"outside peep\"}");
        s.decide("gp-3", "{\"decision\":\"approved\",\"comment\":\"typed\"}");
        Files.createDirectories(tmp.resolve("submitted"));
        Files.writeString(tmp.resolve("submitted/gp-4.json"), "{}");
        assertEquals(List.of("gp-1", "gp-5"), s.approveAll());
        CrawlSubmitter.Approval a = RunRecorder.GSON.fromJson(Files.readString(tmp.resolve("approvals/gp-1.json")), CrawlSubmitter.Approval.class);
        assertEquals("approved", a.decision);
        // the comment stays the draft's, which crawl-submit sends when the review left none
        assertNull(a.comment);
        assertEquals("approved in bulk (cmd=crawl-approve-all)", a.note);
        // the decisions made by hand stand, and a sent one gets none
        assertEquals("rejected", RunRecorder.GSON.fromJson(Files.readString(tmp.resolve("approvals/gp-2.json")), CrawlSubmitter.Approval.class).decision);
        assertEquals("typed", RunRecorder.GSON.fromJson(Files.readString(tmp.resolve("approvals/gp-3.json")), CrawlSubmitter.Approval.class).comment);
        assertFalse(Files.exists(tmp.resolve("approvals/gp-4.json")));
        // nothing left waiting
        assertEquals(List.of(), s.approveAll());
    }
}
