package autoprob.validate;

import java.util.Properties;

// the settings ChoiceRule uses to pick a move from a decision's candidates. built from
// the redo.* properties for live generation; the tuner overrides fields by name
// (the property name without the redo. prefix) to try alternatives offline.
public class ChoiceParams {
    public String extendMode;        // scan or primary
    public String responseCriterion; // testing, human, order or local
    public int threatStones;
    public double threatOwnershipThreshold;
    public double severeThreatRatio;
    public double testingBand;       // width of the human answer bands the testing criterion compares
    // how much the testing criterion favors natural resistances: their human policy times
    // this is taken off how easy they are to answer. 0 leaves naturalness a tie-break
    public double naturalnessWeight;
    // the line ends when every real try left is routine: katago is sure of the answer (its
    // prior on it at least routineAnswerPrior) and a human finds an answer that holds (at
    // least routineHumanAnswer of the time)
    public boolean endOnObvious;
    public double routineAnswerPrior;
    public double routineHumanAnswer;
    // ...and only when at least this many real tries are left: authors still show a single
    // last resistance, even an obvious one
    public int routineMinTries;
    // whether the engine's certainty of the answer is its prior summed over every answer that
    // holds (as the human's is) rather than its best answer's alone: two answers that both hold
    // split the prior between them, and the best one's alone takes such a try for a hard one
    public boolean routineSummed;
    // a try only the human policy offers (katago's search does not list it) counts as a
    // resistance from this human policy up: one below it is a move nobody plays
    public double minHumanTry;
    // whether a line goes on where the solver's answer to the opponent's first try is another
    // move that worked when its last move was chosen: that move only prepared the answer, and
    // the line has to show it
    public boolean preparedGoesOn;
    // whether a solver move that takes a ko is left out while one that takes none works: for a
    // line that shows a clean result, which no ko has to be taken for
    public boolean solverAvoidsKo;
    // whether a solver's turn where more than maxAnswers moves work ends the lines through it:
    // the result is plain there. after a try of the opponent's it means the try was no real
    // one, and after an answer the line was given, each of the moves ends its line
    public boolean manyWorkEnds;
    // whether a line goes on past its first move wherever the opponent has anything to try,
    // however routine the answer (ChoiceRule.afterFirst): for a tree that is the whole
    // problem, which is not to end after a single move
    public boolean firstGoesOn;
    public int threatRegionDist;     // only count threats near the stakes; -1 counts everywhere

    // solution tree branching. a solver move works when it reaches the life status the best
    // move does, whatever it costs in points (goproblems grades a standard problem by status
    // alone): at most statusStones stones change fate against the best move (a stone's
    // ownership moving more than statusThreshold), and fewer than half the stones at stake.
    // a lead more than statusScoreMargin behind the best is a status change no stone shows,
    // such as the opponent living somewhere new
    public double statusThreshold;
    public int statusStones;
    public double statusScoreMargin;
    public double altScoreTolerance; // older records without a status: a move works within this of the best lead
    public int altRegionDist;        // alternatives must be this close to a stake stone; -1 anywhere
    // most solver moves kept at one position (main plus alternatives); 0 keeps every move
    // that works, since on the site a correct move missing from the tree is marked wrong
    public int maxSolverMoves;
    // a solver move whose point the opponent keeps past this once the best move is played
    // (its pointOwner at most minus this) is played outside, where nothing the problem asks
    // is decided: left out while a move inside works. 0 off
    public double outsideOwner;
    public int opponentBranches;     // most opponent resistances kept at one position
    public int maxAnswers;           // a resistance this many solver answers handle is no real try; 0 off

    // candidate gathering. applied live by the extractor; offline they can only
    // narrow the recorded candidates, never add new ones
    public int visits;
    public int responseCandidates;
    public double minResponsePrior;
    public double minHumanPolicy;
    public boolean humanThreatExtends;
    public int scanDist;   // every legal point this close to a stake stone gets a quick look as a solver move; -1 off
    public int scanVisits; // the visits of that look

    public static ChoiceParams fromProps(Properties props) {
        ChoiceParams p = new ChoiceParams();
        p.extendMode = props.getProperty("redo.extend_mode", "scan");
        p.responseCriterion = props.getProperty("redo.response_criterion", "testing");
        p.threatStones = Integer.parseInt(props.getProperty("redo.threat_stones", "4"));
        p.threatOwnershipThreshold = Double.parseDouble(props.getProperty("redo.threat_ownership_threshold", "1.1"));
        p.severeThreatRatio = Double.parseDouble(props.getProperty("redo.severe_threat_ratio", "0.6"));
        p.testingBand = Double.parseDouble(props.getProperty("redo.testing_band", "0.2"));
        p.naturalnessWeight = Double.parseDouble(props.getProperty("redo.naturalness_weight", "1"));
        p.endOnObvious = Boolean.parseBoolean(props.getProperty("redo.end_on_obvious", "true"));
        p.routineAnswerPrior = Double.parseDouble(props.getProperty("redo.routine_answer_prior", "0.8"));
        p.routineHumanAnswer = Double.parseDouble(props.getProperty("redo.routine_human_answer", "0.8"));
        p.routineMinTries = Integer.parseInt(props.getProperty("redo.routine_min_tries", "2"));
        p.routineSummed = Boolean.parseBoolean(props.getProperty("redo.routine_summed", "false"));
        p.preparedGoesOn = Boolean.parseBoolean(props.getProperty("redo.prepared_goes_on", "false"));
        p.solverAvoidsKo = Boolean.parseBoolean(props.getProperty("redo.solver_avoids_ko", "false"));
        p.manyWorkEnds = Boolean.parseBoolean(props.getProperty("redo.many_work_ends", "false"));
        p.firstGoesOn = Boolean.parseBoolean(props.getProperty("redo.first_goes_on", "false"));
        // redo.threat_region_dist is not applied to live generation yet (see docs/redo.md
        // known gaps); the tuner can try it offline first
        p.threatRegionDist = -1;
        p.statusThreshold = Double.parseDouble(props.getProperty("redo.status_threshold", "1.0"));
        p.statusStones = Integer.parseInt(props.getProperty("redo.status_stones", "2"));
        p.statusScoreMargin = Double.parseDouble(props.getProperty("redo.status_score_margin", "10"));
        p.altScoreTolerance = Double.parseDouble(props.getProperty("redo.alt_score_tolerance", "1.5"));
        p.altRegionDist = Integer.parseInt(props.getProperty("redo.alt_region_dist", "3"));
        p.maxSolverMoves = Integer.parseInt(props.getProperty("redo.max_solver_moves", "0"));
        p.outsideOwner = Double.parseDouble(props.getProperty("redo.outside_owner", "0"));
        p.opponentBranches = Integer.parseInt(props.getProperty("redo.opponent_branches", "1"));
        p.maxAnswers = Integer.parseInt(props.getProperty("redo.max_answers", "3"));
        p.visits = Integer.parseInt(props.getProperty("redo.visits", "1000"));
        p.responseCandidates = Integer.parseInt(props.getProperty("redo.response_candidates", "4"));
        p.minResponsePrior = Double.parseDouble(props.getProperty("redo.min_response_prior", "0.02"));
        p.minHumanPolicy = Double.parseDouble(props.getProperty("redo.min_human_policy", "0.03"));
        p.minHumanTry = Double.parseDouble(props.getProperty("redo.min_human_try", String.valueOf(p.minHumanPolicy)));
        p.humanThreatExtends = Boolean.parseBoolean(props.getProperty("redo.human_threat_extends", "true"));
        p.scanDist = Integer.parseInt(props.getProperty("redo.scan_dist", "-1"));
        p.scanVisits = Integer.parseInt(props.getProperty("redo.scan_visits", "150"));
        return p;
    }

    public ChoiceParams copy() {
        ChoiceParams p = new ChoiceParams();
        p.extendMode = extendMode;
        p.responseCriterion = responseCriterion;
        p.threatStones = threatStones;
        p.threatOwnershipThreshold = threatOwnershipThreshold;
        p.severeThreatRatio = severeThreatRatio;
        p.testingBand = testingBand;
        p.naturalnessWeight = naturalnessWeight;
        p.endOnObvious = endOnObvious;
        p.routineAnswerPrior = routineAnswerPrior;
        p.routineHumanAnswer = routineHumanAnswer;
        p.routineMinTries = routineMinTries;
        p.routineSummed = routineSummed;
        p.minHumanTry = minHumanTry;
        p.preparedGoesOn = preparedGoesOn;
        p.solverAvoidsKo = solverAvoidsKo;
        p.manyWorkEnds = manyWorkEnds;
        p.firstGoesOn = firstGoesOn;
        p.threatRegionDist = threatRegionDist;
        p.statusThreshold = statusThreshold;
        p.statusStones = statusStones;
        p.statusScoreMargin = statusScoreMargin;
        p.altScoreTolerance = altScoreTolerance;
        p.altRegionDist = altRegionDist;
        p.maxSolverMoves = maxSolverMoves;
        p.outsideOwner = outsideOwner;
        p.opponentBranches = opponentBranches;
        p.maxAnswers = maxAnswers;
        p.visits = visits;
        p.responseCandidates = responseCandidates;
        p.minResponsePrior = minResponsePrior;
        p.minHumanPolicy = minHumanPolicy;
        p.humanThreatExtends = humanThreatExtends;
        p.scanDist = scanDist;
        p.scanVisits = scanVisits;
        return p;
    }

    // set a field by its property name without the redo. prefix
    public void set(String name, String value) {
        switch (name) {
            case "extend_mode" -> extendMode = value;
            case "response_criterion" -> responseCriterion = value;
            case "threat_stones" -> threatStones = Integer.parseInt(value);
            case "threat_ownership_threshold" -> threatOwnershipThreshold = Double.parseDouble(value);
            case "severe_threat_ratio" -> severeThreatRatio = Double.parseDouble(value);
            case "testing_band" -> testingBand = Double.parseDouble(value);
            case "naturalness_weight" -> naturalnessWeight = Double.parseDouble(value);
            case "end_on_obvious" -> endOnObvious = Boolean.parseBoolean(value);
            case "routine_answer_prior" -> routineAnswerPrior = Double.parseDouble(value);
            case "routine_human_answer" -> routineHumanAnswer = Double.parseDouble(value);
            case "routine_min_tries" -> routineMinTries = Integer.parseInt(value);
            case "routine_summed" -> routineSummed = Boolean.parseBoolean(value);
            case "min_human_try" -> minHumanTry = Double.parseDouble(value);
            case "prepared_goes_on" -> preparedGoesOn = Boolean.parseBoolean(value);
            case "solver_avoids_ko" -> solverAvoidsKo = Boolean.parseBoolean(value);
            case "many_work_ends" -> manyWorkEnds = Boolean.parseBoolean(value);
            case "first_goes_on" -> firstGoesOn = Boolean.parseBoolean(value);
            case "threat_region_dist" -> threatRegionDist = Integer.parseInt(value);
            case "status_threshold" -> statusThreshold = Double.parseDouble(value);
            case "status_stones" -> statusStones = Integer.parseInt(value);
            case "status_score_margin" -> statusScoreMargin = Double.parseDouble(value);
            case "alt_score_tolerance" -> altScoreTolerance = Double.parseDouble(value);
            case "alt_region_dist" -> altRegionDist = Integer.parseInt(value);
            case "max_solver_moves" -> maxSolverMoves = Integer.parseInt(value);
            case "outside_owner" -> outsideOwner = Double.parseDouble(value);
            case "opponent_branches" -> opponentBranches = Integer.parseInt(value);
            case "max_answers" -> maxAnswers = Integer.parseInt(value);
            case "response_candidates" -> responseCandidates = Integer.parseInt(value);
            case "min_response_prior" -> minResponsePrior = Double.parseDouble(value);
            case "min_human_policy" -> minHumanPolicy = Double.parseDouble(value);
            case "human_threat_extends" -> humanThreatExtends = Boolean.parseBoolean(value);
            default -> throw new IllegalArgumentException("not a tunable choice setting: " + name);
        }
    }
}
