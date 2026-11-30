package autoprob.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import autoprob.go.parse.SgfEdit;
import autoprob.go.parse.SgfEditTest;
import autoprob.go.parse.SmallBoard;

class SuggestionDraftTest {
    static final String GP62070 = SgfEditTest.GP62070;

    // a finding as the finder writes it, on 19x19 (gp-62070 is a 13x13 board played with
    // columns +6)
    static MissingVariationFinder.Finding finding(List<String> at, List<String> accepted, String move, List<String> line) {
        MissingVariationFinder.Finding f = new MissingVariationFinder.Finding();
        f.problem = "gp-62070";
        f.difficulty = "18 kyu";
        f.at = at;
        f.accepted.addAll(accepted);
        f.level = MoveClassifier.Level.CLEAN;
        MissingVariationFinder.FoundMove m = new MissingVariationFinder.FoundMove();
        m.move = move;
        m.lines.add(line);
        m.confidence = Confidence.of(new Confidence.Evidence());
        f.moves.add(m);
        return f;
    }

    static MissingVariationFinder.Finding r19() {
        return finding(List.of("B S16", "W S15", "B R16", "W S17"), List.of("B R16"), "B R19", List.of("B R19", "W S19", "B R16"));
    }

    @Test
    void movesGoBackToTheProblemsOwnBoard() {
        SmallBoard.Embedded board = SmallBoard.toNineteen(GP62070);
        assertEquals(6, board.dx());
        assertEquals(0, board.dy());
        assertEquals(List.of("B ld", "W le", "B kd", "W lc"), SuggestionDraft.onBoard(List.of("B S16", "W S15", "B R16", "W S17"), board));
        assertThrows(IllegalArgumentException.class, () -> SuggestionDraft.onBoard(List.of("B A1"), board));
    }

    @Test
    void theDraftAddsTheLineAndSaysWhereWhatAndHowSure() {
        SuggestionDraft d = SuggestionDraft.build(62070, GP62070, List.of(r19()), 3);
        assertEquals(3, d.addedNodes);
        assertEquals(13, d.boardSize);
        assertEquals(3, d.version);
        assertEquals("18 kyu", d.difficulty);
        assertEquals(List.of("B M10", "W M9", "B L10", "W M11"), d.points(d.places.get(0).at));
        assertTrue(d.suggestedSgf.contains(";W[lc](;B[kd]C[RIGHT])(;B[ka];W[la];B[kd]C[RIGHT]))"), d.suggestedSgf);
        // where, what and how sure, and not the line: the site shows that
        Confidence c = d.confidence();
        assertEquals("After B M10, W M9, B L10, W M11, Black's L13 works too, with the same result as L10. "
                + "Found by autoprob, an automated checker (confidence: " + c.label + ", " + c.low + "-" + c.high + "%).", d.comment);
        assertEquals(GP62070, d.payload(d.comment).get("originalSgf").getAsString());
    }

    @Test
    void positionsAtTheStartAndDeeperGoInOneSuggestion() {
        // N13 at the start, an empty point (made up), with the deeper R19
        MissingVariationFinder.Finding start = finding(List.of(), List.of("B S16", "B R19"), "B T19", List.of("B T19"));
        SuggestionDraft d = SuggestionDraft.build(62070, GP62070, List.of(start, r19()), 3);
        assertEquals(4, d.addedNodes);
        assertEquals(2, d.places.size());
        assertTrue(d.suggestedSgf.endsWith("(;B[id];W[le];B[kd];W[ld])(;B[ma]C[RIGHT]))"), d.suggestedSgf);
        assertTrue(d.comment.startsWith("At the start, Black's N13 works too, with the same result as M10 and L13. "
                + "After B M10, W M9, B L10, W M11, Black's L13 works too, with the same result as L10. Found by autoprob"), d.comment);
    }

    @Test
    void theCommentSaysNothingOfTheLinesHoweverManyGoIn() {
        // N13 at the start (made up), with two answers to W M13, the other one longer than the
        // main line, and one to W L13: the main line comes first, as the finder has it
        MissingVariationFinder.Finding f = finding(List.of(), List.of("B S16", "B R19"), "B T19", List.of("B T19", "W S19", "B R19"));
        f.moves.get(0).lines.add(List.of("B T19", "W S19", "B Q19", "W P19", "B O19"));
        f.moves.get(0).lines.add(List.of("B T19", "W R19", "B S19"));
        SuggestionDraft d = SuggestionDraft.build(62070, GP62070, List.of(f), 3);
        assertEquals(8, d.addedNodes);
        assertEquals(List.of(List.of("B ma", "W la", "B ka"), List.of("B ma", "W la", "B ja", "W ia", "B ha"), List.of("B ma", "W ka", "B la")),
                d.places.get(0).lines);
        assertTrue(d.comment.startsWith("At the start, Black's N13 works too, with the same result as M10 and L13. Found by autoprob"), d.comment);
        // the same as with the move alone
        MissingVariationFinder.Finding alone = finding(List.of(), List.of("B S16", "B R19"), "B T19", List.of("B T19"));
        assertEquals(SuggestionDraft.build(62070, GP62070, List.of(alone), 3).comment, d.comment);
    }

    // a draft made by hand, for what the comment says of it: a 9x9 problem with one correct
    // line, five moves long, and one wrong move
    static SuggestionDraft byHand(SuggestionDraft.Place... places) {
        SuggestionDraft d = new SuggestionDraft();
        d.originalSgf = "(;SZ[9](;B[aa];W[bb];B[cc];W[dd];B[ee]C[RIGHT])(;B[ff];W[gg]))";
        d.boardSize = 9;
        d.places.addAll(List.of(places));
        return d;
    }

    static SuggestionDraft.Place place(List<String> at, List<String> moves, List<String> accepted) {
        SuggestionDraft.Place p = new SuggestionDraft.Place();
        p.at = at;
        p.moves = moves;
        p.accepted = accepted;
        return p;
    }

    static final String FOUND = " Found by autoprob, an automated checker.";

    @Test
    void aMoveTheProblemPlaysLaterIsSaidToBeAnotherOrder() {
        // C7 is the problem's next move after A9 and the answer to it
        assertEquals("At the start, Black's C7 works too, with the same result as A9; the problem plays it a move later." + FOUND,
                byHand(place(List.of(), List.of("B cc"), List.of("B aa"))).comment());
        // E5 comes two moves on
        assertEquals("At the start, Black's E5 works too, with the same result as A9; the problem plays it later in the line." + FOUND,
                byHand(place(List.of(), List.of("B ee"), List.of("B aa"))).comment());
        // of two moves, the one it holds for is named; H2 the problem plays nowhere
        assertEquals("At the start, Black's C7 and H2 work too, with the same result as A9; the problem plays C7 a move later." + FOUND,
                byHand(place(List.of(), List.of("B cc", "B hh"), List.of("B aa"))).comment());
        assertEquals("At the start, Black's C7 and E5 work too, with the same result as A9; the problem plays them later in the line." + FOUND,
                byHand(place(List.of(), List.of("B cc", "B ee"), List.of("B aa"))).comment());
        // only below the position: after A9 and B8, C7 is the problem's move there, and A9 is behind
        assertEquals("After B A9, W B8, Black's E5 works too, with the same result as C7; the problem plays it a move later." + FOUND,
                byHand(place(List.of("B aa", "W bb"), List.of("B ee"), List.of("B cc"))).comment());
        // F4 the problem has, on a wrong line: that is not playing it later
        SuggestionDraft.Place wrong = place(List.of(), List.of("B ff"), List.of("B aa"));
        wrong.markedWrong = List.of("B ff");
        assertEquals("At the start, Black's F4 works too (the problem has it as wrong), with the same result as A9." + FOUND, byHand(wrong).comment());
        // nor is the opponent's move, answered by a line added by hand
        assertEquals("After B A9, White's D6 is answered too." + FOUND, byHand(place(List.of("B aa"), List.of("W dd"), List.of())).comment());
    }

    @Test
    void positionsWhereTheSameMoveWorksShareASentence() {
        SuggestionDraft.Place start = place(List.of(), List.of("B hh"), List.of("B aa"));
        SuggestionDraft.Place second = place(List.of("B aa", "W bb"), List.of("B hh"), List.of("B cc"));
        SuggestionDraft.Place third = place(List.of("B aa", "W bb", "B cc", "W dd"), List.of("B hh"), List.of("B ee"));
        SuggestionDraft.Place aside = place(List.of("B ff", "W gg"), List.of("B hh"), List.of());
        // two side by side, the shallower first whichever the draft has first
        String two = "Black's H2 works too at the start (same result as A9) and after B A9, W B8 (same result as C7)." + FOUND;
        assertEquals(two, byHand(start, second).comment());
        assertEquals(two, byHand(second, start).comment());
        assertEquals("Black's H2 works too at 3 positions: at the start (same result as A9); after B A9, W B8 (same result as C7); "
                + "after B A9, W B8, B C7, W D6 (same result as E5)." + FOUND, byHand(start, second, third).comment());
        // of more, the first two and how many there are besides; as deep as each other, they
        // come as the draft has them
        assertEquals("Black's H2 works too at 4 positions: at the start (same result as A9); after B A9, W B8 (same result as C7); and 2 more."
                + FOUND, byHand(third, second, aside, start).comment());
        assertEquals("Black's H2 works too at 4 positions: at the start (same result as A9); after B F4, W G3; and 2 more."
                + FOUND, byHand(third, aside, second, start).comment());
        // what holds at one of them only is said there
        start.markedWrong = List.of("B hh");
        SuggestionDraft.Place later = place(List.of("B aa", "W bb"), List.of("B ee"), List.of("B cc"));
        assertEquals("Black's H2 works too at the start (same result as A9, the problem has it as wrong) and after B A9, W B8 (same result as C7)."
                + FOUND, byHand(start, second).comment());
        assertEquals("At the start, Black's H2 works too (the problem has it as wrong), with the same result as A9. "
                + "After B A9, W B8, Black's E5 works too, with the same result as C7; the problem plays it a move later." + FOUND,
                byHand(later, start).comment());
        // both of a move at one position: said in one go
        SuggestionDraft.Place both = place(List.of(), List.of("B ee"), List.of("B aa"));
        both.markedWrong = List.of("B ee");
        assertEquals("Black's E5 works too at the start (same result as A9, the problem has it as wrong and plays it later in the line) "
                + "and after B A9, W B8 (same result as C7, the problem plays it a move later)." + FOUND, byHand(both, later).comment());
        // the same moves in another order are the same moves
        assertEquals("Black's H2 and E5 work too at the start (the problem plays E5 later in the line) and after B A9, W B8 "
                + "(the problem plays E5 a move later)." + FOUND,
                byHand(place(List.of(), List.of("B hh", "B ee"), List.of()), place(List.of("B aa", "W bb"), List.of("B ee", "B hh"), List.of())).comment());
    }

    @Test
    void aSuggestionAllOverTheProblemNamesItsFirstPositionsAndCountsTheRest() {
        SuggestionDraft d = byHand(
                place(List.of(), List.of("B hh"), List.of("B aa")),
                place(List.of("B aa", "W bb"), List.of("B gg"), List.of("B cc")),
                place(List.of("B aa", "W bb"), List.of("B hh", "B ii"), List.of("B cc")),
                place(List.of("B aa", "W bb", "B cc", "W dd"), List.of("B ff"), List.of("B ee")),
                place(List.of("B aa", "W bb", "B cc", "W dd"), List.of("B gg", "B hh"), List.of("B ee")),
                place(List.of("B ff", "W gg"), List.of("B ii"), List.of()));
        assertEquals("At the start, Black's H2 works too, with the same result as A9. "
                + "After B A9, W B8, Black's G3 works too, with the same result as C7. "
                + "After B A9, W B8, Black's H2 and J1 work too, with the same result as C7. "
                + "Other moves work too at 3 more positions." + FOUND, d.comment());
        // and the least sure of its moves says how sure it is
        Confidence.Evidence shaky = new Confidence.Evidence();
        shaky.kos = 2;
        d.places.get(0).confidence = Confidence.of(new Confidence.Evidence());
        d.places.get(5).confidence = Confidence.of(shaky);
        Confidence least = d.places.get(5).confidence;
        assertTrue(least.low < d.places.get(0).confidence.low);
        assertTrue(d.comment().endsWith(" Found by autoprob, an automated checker (confidence: " + least.label + ", " + least.low + "-" + least.high + "%)."),
                d.comment());
        // a draft with nothing in it says who it is from, and nothing fails
        assertEquals(FOUND.strip(), new SuggestionDraft().comment());
    }

    @Test
    void aLineALimitStoppedSaysSoUntilItIsTakenOnByHand() {
        // N13 at the start (made up), its line through W L13 stopped at the tree's limit of
        // decisions
        MissingVariationFinder.Finding f = finding(List.of(), List.of("B S16", "B R19"), "B T19", List.of("B T19", "W S19", "B R19"));
        List<String> stopped = List.of("B T19", "W R19", "B S19");
        f.moves.get(0).lines.add(stopped);
        f.moves.get(0).cut.add(new MissingVariationFinder.Cut(stopped, "reached the tree limit of 60 decisions"));
        SuggestionDraft d = SuggestionDraft.build(62070, GP62070, List.of(f), 3);
        // it goes in as it is, the note on the problem's board
        assertEquals(List.of(List.of("B ma", "W la", "B ka"), List.of("B ma", "W ka", "B la")), d.places.get(0).lines);
        List<MissingVariationFinder.Cut> cut = d.places.get(0).cut;
        assertEquals(1, cut.size());
        assertEquals(List.of("B ma", "W ka", "B la"), cut.get(0).line);
        assertEquals("reached the tree limit of 60 decisions", cut.get(0).why);
        // unedited, it says so still
        assertEquals(cut.get(0).line, d.edited(d.suggestedSgf).places.get(0).cut.get(0).line);
        // taken on by hand, it no longer stops there
        SgfEdit e = SgfEdit.parse(GP62070);
        e.add(List.of(), "B ma", false);
        e.add(List.of("B ma"), "W la", false);
        e.add(List.of("B ma", "W la"), "B ka", true);
        e.add(List.of("B ma"), "W ka", false);
        e.add(List.of("B ma", "W ka"), "B la", false);
        e.add(List.of("B ma", "W ka", "B la"), "W ga", false);
        e.add(List.of("B ma", "W ka", "B la", "W ga"), "B ha", true);
        SuggestionDraft taken = d.edited(e.write());
        assertEquals(2, taken.places.get(0).lines.size());
        assertEquals(List.of(), taken.places.get(0).cut);
    }

    @Test
    void aMoveTheProblemHasAsWrongGoesOnPastTheRefutationAndSaysSo() {
        // M9 (S15 on 19x19) is wrong at the start, W M10 its refutation. the finder's lines: the
        // move alone, and on through the refutation; the longer goes in first, which leaves
        // the move alone there already
        MissingVariationFinder.Finding f = finding(List.of(), List.of("B S16", "B R19"), "B S15", List.of("B S15"));
        f.moves.get(0).lines.add(List.of("B S15", "W S16", "B R16"));
        f.moves.get(0).inFileAsWrong = true;
        List<String> notes = new java.util.ArrayList<>();
        SuggestionDraft d = SuggestionDraft.build(62070, GP62070, List.of(f), 3, notes);
        assertEquals(List.of(), notes);
        assertEquals(1, d.addedNodes);
        assertEquals(GP62070.replace("(;B[le];W[ld])", "(;B[le];W[ld];B[kd]C[RIGHT])"), d.suggestedSgf);
        assertTrue(d.comment.startsWith("At the start, Black's M9 works too (the problem has it as wrong), with the same result as M10 and L13. Found"),
                d.comment);
        // the move alone, ending on the author's wrong line, cannot be suggested: it says why
        MissingVariationFinder.Finding alone = finding(List.of(), List.of("B S16"), "B S15", List.of("B S15"));
        assertNull(SuggestionDraft.build(62070, GP62070, List.of(alone), 3, notes));
        assertEquals(1, notes.size());
        assertTrue(notes.get(0).contains("on a wrong line"), notes.get(0));
    }

    @Test
    void anEditedTreeIsReadBackIntoPositionsAndLines() {
        SuggestionDraft d = SuggestionDraft.build(62070, GP62070, List.of(r19()), 3);
        // unedited, it is the draft as made
        SuggestionDraft same = d.edited(d.suggestedSgf);
        assertEquals(d.addedNodes, same.addedNodes);
        assertEquals(d.places.get(0).lines, same.places.get(0).lines);
        assertEquals(d.places.get(0).moves, same.places.get(0).moves);
        assertEquals(d.comment, same.comment);
        // the line cut short, its new end marked right: the same position, what the finder knew
        // there kept
        List<String> at = d.places.get(0).at;
        SgfEdit cut = SgfEdit.parse(GP62070);
        cut.add(at, "B ka", true);
        SuggestionDraft shorter = d.edited(cut.write());
        assertEquals(1, shorter.addedNodes);
        assertEquals(List.of(List.of("B ka")), shorter.places.get(0).lines);
        // the comment is of the move, not its lines, so it says what it said
        assertEquals(d.comment, shorter.comment);
        // every line cut: nothing to add
        SuggestionDraft none = d.edited(GP62070);
        assertEquals(0, none.addedNodes);
        assertTrue(none.places.isEmpty());
    }

    @Test
    void cuttingAMoveLeavesHowSureTheOthersAre() {
        MissingVariationFinder.Finding f = r19();
        Confidence.Evidence sure = new Confidence.Evidence();
        sure.missing = true;
        sure.authorAgrees = true;
        MissingVariationFinder.FoundMove n19 = new MissingVariationFinder.FoundMove();
        n19.move = "B N19";
        n19.lines.add(List.of("B N19"));
        n19.confidence = Confidence.of(sure);
        f.moves.add(n19);
        Confidence r19 = f.moves.get(0).confidence;
        assertNotEquals(r19.low, n19.confidence.low);
        SuggestionDraft d = SuggestionDraft.build(62070, GP62070, List.of(f), 3);
        assertEquals(Math.min(r19.low, n19.confidence.low), d.places.get(0).confidence.low);
        // R19's line cut, N19's (G13 on the problem's board) left
        SgfEdit e = SgfEdit.parse(GP62070);
        e.add(d.places.get(0).at, "B ga", true);
        SuggestionDraft edited = d.edited(e.write());
        assertEquals(List.of("B ga"), edited.places.get(0).moves);
        assertEquals(n19.confidence.low, edited.places.get(0).confidence.low);
    }

    @Test
    void aLineAddedByHandElsewhereMakesAPositionOfItsOwn() {
        SuggestionDraft d = SuggestionDraft.build(62070, GP62070, List.of(r19()), 3);
        SgfEdit e = SgfEdit.parse(d.suggestedSgf);
        e.add(List.of(), "B ma", true);
        // and an answer to a white move the problem lacks, after M10
        e.add(List.of("B ld"), "W lc", false);
        e.add(List.of("B ld", "W lc"), "B le", true);
        SuggestionDraft edited = d.edited(e.write());
        assertEquals(6, edited.addedNodes);
        // the draft's position first, then the new ones in the tree's order
        assertEquals(3, edited.places.size());
        assertEquals(List.of("B ld"), edited.places.get(1).at);
        assertEquals(List.of("W lc"), edited.places.get(1).moves);
        assertEquals(List.of(), edited.places.get(2).at);
        assertEquals(List.of("B ma"), edited.places.get(2).moves);
        // the comment goes from the start down, whatever the order they were added in
        assertTrue(edited.comment.startsWith("At the start, Black's N13 works too. After B M10, White's M11 is answered too. "
                + "After B M10, W M9, B L10, W M11, Black's L13 works too, with the same result as L10. Found by autoprob"), edited.comment);
    }

    @Test
    void anEditedLineThroughTheProblemsWrongMoveStillSaysSo() {
        MissingVariationFinder.Finding f = finding(List.of(), List.of("B S16", "B R19"), "B S15", List.of("B S15", "W S16", "B R16"));
        f.moves.get(0).inFileAsWrong = true;
        SuggestionDraft d = SuggestionDraft.build(62070, GP62070, List.of(f), 3);
        SuggestionDraft same = d.edited(d.suggestedSgf);
        assertEquals(List.of("B le"), same.places.get(0).markedWrong);
        assertEquals(d.comment, same.comment);
    }

    @Test
    void linesTheProblemHasAlreadyMakeNoSuggestion() {
        // the author's own retake at R16
        MissingVariationFinder.Finding own = finding(List.of("B S16", "W S15", "B R16", "W S17"), List.of("B R16"), "B R16", List.of("B R16"));
        assertNull(SuggestionDraft.build(62070, GP62070, List.of(own), 3));
        MissingVariationFinder.Finding none = r19();
        none.moves.clear();
        assertNull(SuggestionDraft.build(62070, GP62070, List.of(none), 3));
    }

    @Test
    void theProblemIsTheSameButForTheDifficultyOurDownloadsAdd() {
        String local = GP62070.replace("(;FF[4]", "(;DI[18 kyu]FF[4]");
        assertTrue(SuggestionDraft.sameProblem(GP62070, local));
        assertFalse(SuggestionDraft.sameProblem(GP62070, local.replace("C[NOTTHIS]", "")));
    }
}
