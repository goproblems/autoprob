package autoprob.validate;

import java.util.List;
import java.util.Properties;

import autoprob.KataBrain;
import autoprob.go.Node;
import autoprob.go.parse.Parser;
import autoprob.go.parse.SmallBoard;

// the level a move of a problem reaches by the missing-variations finder's classifier, for a
// caller outside the package: the problem is isolated and judged as cmd=levels judges the
// cases of its file (LevelChecker), with kos played out by the RegimeWalker, the opponent
// winning every one for a clean result.
//
// the check of a problem cut from a game asks it about the first moves that work there
// (autoprob.fromgame.CutCheck.levels): katago alone reads such a cut on a board without ko
// threats, where a ko the solver takes first counts as won.
public class Levels {
    private final MissingVariationFinder.Judging judging;

    // sgf: the problem, with the lines that are right in it marked RIGHT, as the site's are.
    // they say what may be at stake, never what a move comes to
    public Levels(Properties props, KataBrain brain, String sgf) throws Exception {
        Node root = new Parser().parse(SmallBoard.toNineteen(sgf).sgf());
        judging = new MissingVariationFinder(props).judging(brain, root, MovePath.extractRightPaths(root));
    }

    // how many stones the isolation found at stake: with none, no move can fail and a level
    // says nothing
    public int stakes() {
        return judging.iso().stakes.size();
    }

    // at: the moves from the start, each with its colour ("B F17", "W E16"), none for the
    // start; move: the solver's move judged there, the same way
    public MoveClassifier.Verdict level(List<String> at, String move) throws Exception {
        return judging.quick().classify(at, move);
    }
}
