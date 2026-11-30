package autoprob.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import autoprob.go.parse.SgfEdit;

class CrawlSubmitterTest {
    static CrawlSubmitter.Approval approved(String comment) {
        CrawlSubmitter.Approval a = new CrawlSubmitter.Approval();
        a.decision = "approved";
        a.comment = comment;
        return a;
    }

    @Test
    void theCommentSentIsTheOneTypedInReviewOrElseTheSuggestionsOwnMadeNow() {
        // a suggestion the crawl wrote when the comment still listed the lines: its file has that one
        SuggestionDraft asMade = SuggestionDraft.build(62070, SuggestionDraftTest.GP62070, List.of(SuggestionDraftTest.r19()), 3);
        String summary = asMade.comment;
        String listed = summary.replace(" Found by", " Line added: B L13, W M13, B L10. Found by");
        asMade.comment = listed;
        // approved in bulk, or on the page with nothing typed
        assertEquals(summary, CrawlSubmitter.comment(approved(null), asMade, asMade));
        assertEquals(summary, CrawlSubmitter.comment(approved(" "), asMade, asMade));
        // approved on the page before only typed comments were kept: it has what the page showed
        assertEquals(summary, CrawlSubmitter.comment(approved(listed), asMade, asMade));
        // typed in review, it goes as typed
        assertEquals("L13 lives too.", CrawlSubmitter.comment(approved("L13 lives too."), asMade, asMade));
        // edited in review, the suggestion's own is of the tree as it goes
        SgfEdit e = SgfEdit.parse(asMade.suggestedSgf);
        e.add(List.of(), "B ma", true);
        SuggestionDraft edited = asMade.edited(e.write());
        String sent = CrawlSubmitter.comment(approved(null), asMade, edited);
        assertTrue(sent.startsWith("At the start, Black's N13 works too. After B M10, W M9, B L10, W M11, Black's L13 works too"), sent);
        assertEquals("L13 lives too.", CrawlSubmitter.comment(approved("L13 lives too."), asMade, edited));
    }
}
