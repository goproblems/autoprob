package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import autoprob.KataBrain;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.MoveInfo;
import autoprob.validate.ChoiceParams;
import autoprob.validate.DecisionFeatureExtractor;
import autoprob.validate.KoLines;
import autoprob.validate.ProblemIsolator.IsolatedProblem;
import autoprob.validate.StatusJudge;

// the wrong half of a problem's tree: the moves people try that fail, each with the answer
// that shows why. and the half of the correct tree its generator leaves out.
//
// the validator's generator makes the correct tree. a problem on the site also needs the
// tempting mistakes in it, since a wrong move the tree does not have is turned away with no
// answer, and the solver never sees what was wrong with it. which mistakes are tempting is
// what the human policy net knows: at every position of the correct tree where the solver is
// to play, the moves players of the problem's ranks would play there (HumanPlay), and that
// fail, go in. katago's own first guesses that fail go in too (a move a strong player's eye
// falls on first), and the move the game was played on with, when it is in the problem.
//
// a move that does not fail is another matter: a correct move the tree lacks, which the site
// would mark wrong. no valid answer may be missing, so at every solver's turn of the correct
// tree every legal point of the problem is tried, each read on its own, whoever would or
// would not play it (fromgame.every_point). the generator cannot be left to find them. it
// leaves working moves out in five ways, and the first problem found in the 2010 games showed
// four of them in one tree:
// - it drops a move when katago's line after it fights a ko and another move's does not. the
//   ko was one in the corner that nobody needs, and it took out katago's own first choice
//   (three quarters of its policy) at one turn and a move as good in points as the one chosen
//   at another (A17 after E14 A18, which the user missed: "we should never ever miss valid
//   solutions");
// - it drops a move whose point the opponent holds after the best move, as one played
//   outside, though two moves that are miai for an eye each give the other's point away, and
//   a throw-in is played on a point the opponent then takes;
// - it lists katago's first five moves and measures six candidates a turn;
// - it measures a move only when katago or the human policy rates it: a move as good as the
//   best can have next to none of either (that same A17: nobody plays it there);
// - and the wrong moves' pass here used to read three tries a turn past the first move.
// what does not fail is handed back (takeWorks) and goes into the tree with its line, after a
// deeper look (shaky): see ProblemBuilder.working.
//
// each wrong move is answered by katago's best move, and the line goes on while the solver
// has a move to try that the opponent has to answer (goOn): a move people play there, that
// fails, and that would win the stones at stake back if the opponent passed. each such move
// gets its answer, and the line ends on an answer after which there is none. that is the
// old path creator's test (PathCreator.handleWrongMoveOption: a move over the policy bar
// for its depth that the opponent cannot pass on, calcPassDelta), with the human policy net
// in place of katago's policy: katago's rates moves as a strong player would and knows
// nothing of the mistakes weaker players make.
//
// until 2026-11-30 a line went on only "while the result was not plain", plain being
// katago's hold on the deciding stone, and after the answer katago picks that hold is -0.99
// every time: all 130 wrong moves of the first six trees made had their answer and nothing
// after it. the user: "it looks like it's only ever one move and one response, compared to
// my original code". what a solver can still try is the measure, not what katago knows.
public class RefutationGenerator {
    private final IsolatedProblem iso;
    private final DecisionFeatureExtractor extractor;
    private final StatusJudge judge;
    private final ChoiceParams params;
    private final HumanPlay human;
    private final String[] ranks;
    private final int visits;
    // a wrong move is tempting when this much of what a rank plays in the problem is it
    private final double minHuman;
    // at the first move the bar is far lower and every rank is asked, the weakest too. the
    // first tree made this way had three wrong first moves, the ones 10k, 5k or 1d play a
    // tenth of the time, and the user missed two he would have expected (one played 8.5% of
    // the time at 10k, the other 1.3%): "we need to be way more generous about adding paths
    // to the root especially. probably any human policy over 1%". a solver who tries a move
    // the tree lacks is turned away with no answer, and the first move is where every solver
    // tries something
    private final double minHumanFirst;
    private final String[] firstRanks;
    // whether the answer's own moves are tried at the first move, however few play them
    // there: a solver who has seen the shape and not the order plays one of them too soon,
    // and the human policy hardly knows such a move. at the first problem made, G14 is the
    // solver's second move in half the correct lines (E14 A18 G14) and fails when played
    // first; no rank plays it there more than 0.5% of the time, so the bar above left it out,
    // and the user asked: "how come we didn't add G14 as a first wrong move?"
    private final boolean ownFirst;
    // or when katago's own policy gives it this much
    private final double minPrior;
    // the solver goes on down a wrong line with the moves that are this much of what is
    // played there: by the solver's second, third and fourth move of the line, the last
    // counting for any later one. the bars are the old path creator's (paths.min_policy at
    // those depths), and rise so that deep in a line only the move everyone plays goes on
    private final double[] minContinue;
    // maxDepth: how many more of the solver's moves a wrong line gets after the wrong move
    private final int maxFirst, maxLater, maxDepth;
    // the most tries one turn of a wrong line takes, and the most moves a wrong move has
    // under it, itself and its answer counted (the most in the user's own problems is 16)
    private final int goOnMost, branchMost;
    // a try on a wrong line is one the opponent has to answer when, the opponent passing, the
    // problem would be solved after all or this many of the stones at stake would turn from
    // the opponent's to more the solver's than not (the old paths.life_mistake_stones)
    private final int threatStones;
    // from which of the solver's moves of a wrong line on a try has to have an answer a
    // solver could miss (routine): past this one. 2: the second move is answered whenever it
    // is a threat, the later ones only then. 0 for every move, 99 for none
    private final int routineFrom;
    // a reading is plain once the solver's hold on the deciding stone is this far gone: a
    // failure short of it is read again deeper (read)
    private final double plain;
    // whether every legal point of the problem is tried at each solver's turn of the correct
    // tree, and not only the moves people play
    private final boolean everyPoint;
    // the visits of a first quick look at a point nobody plays: one that fails plainly there
    // is not read at the tree's visits. 0 for none, so that every point gets the full reading
    private final int quick;
    // the deeper look a move that does not fail gets before it goes into the correct tree
    // (shaky): its visits, the hold on the deciding stone it has to keep, and how many of the
    // opponent's answers are each read by themselves
    private final int deep;
    private final double firm;
    private final int replies;
    // the visits of the reading that settles two that disagree
    private final int deepest;
    // the points round the problem that are not in it (HumanPlay.nearPoints) can be tried at
    // a solver's turn too, each after a quick look at this many visits that passes it over
    // when it fails plainly there: a move outside an enclosed group's wall is nearly always
    // one the opponent need not answer, and there are three times as many such points as
    // points inside. 0, the default: they are not tried. on, it took 27 minutes more at the
    // first problem found in the 2010 games (2481 quick looks, and 126 more deep readings of
    // moves the first reading did not settle) and listed 28 moves, all on the liberties of
    // three white stones on the left edge
    private final int nearVisits;
    // after an answer of the opponent's that no move in the problem holds against, the
    // points round it are looked at all the same, at this many visits first: an answer may
    // not be called a refutation while a move there has not been read
    private final int backNear;
    // whether such a move goes into the correct tree when it does not fail
    // (fromgame.every_point_near_in). off: it is listed (outside). a move outside the wall
    // that works means the wall can be attacked from outside, which is the cut's fault and
    // is mended with a stone, as the user mended the first problem; at the second problem
    // found, whose wall is thin at one corner, six such moves worked at one turn, each
    // brought lines of its own played outside, and the tree was still growing after half an
    // hour
    private final boolean nearIn;
    // the moves outside the problem that do not fail at a solver's turn of the correct tree,
    // each as its line
    public final List<String> outside = new ArrayList<>();
    // how many positions are asked of katago at once. a turn has a couple of dozen points to
    // try and a move half a dozen answers to read, none of which waits on another, and the
    // engine reads as many positions at a time as its config gives it threads
    // (numAnalysisThreads): one after another the points of a turn took a minute
    private final int together;

    // what is known of each node that was added, for whoever shows the tree
    public final Map<Node, Info> info = new IdentityHashMap<>();
    public final List<String> notes = new ArrayList<>();
    // the moves at a solver's turn of the correct tree that do not fail and that the tree
    // lacks, as found since they were last taken (takeWorks)
    private final List<Works> works = new ArrayList<>();
    private int added = 0;
    private volatile boolean stopped;
    // the time nothing more is read after, 0 for none
    private volatile long until;
    private Point gameMove;
    // while a move outside the problem is read: no second, deeper reading (mistakes)
    private boolean once;

    // turns that have every point tried though no line of the correct tree runs through them
    // any more (tryEvery)
    private final Set<Node> forced = Collections.newSetFromMap(new IdentityHashMap<>());
    // the solver's turns that have had their look, and of them the ones every point was tried at
    private final Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Node> tried = Collections.newSetFromMap(new IdentityHashMap<>());
    // for the account of it (audit): moves read, of them read again deeper, passed over at the
    // quick look, and not read for an error; the fewest and most points a turn had
    private int reads, deeper, glanced, unread, fewest = Integer.MAX_VALUE, most;
    // positions read deeper, positions after an answer of the opponent's, and what the deeper
    // look made of a move, each by position: the same exchange played earlier or later in a
    // line comes to the same position, and is read once
    private final Map<String, KataAnalysisResult> deepReads = new HashMap<>();
    private final Map<String, KataAnalysisResult> deepestReads = new HashMap<>();
    private final Map<String, KataAnalysisResult> replyReads = new HashMap<>();
    // positions after a try on a wrong line and a pass of the opponent's (passed)
    private final Map<String, KataAnalysisResult> passReads = new HashMap<>();
    // the tries on wrong lines that went in with an answer, and the ones read that the
    // opponent need not answer (wentOn)
    private int wentOn, idle, plainTries;
    // the positions after the answers to wrong moves whose lines have not been gone on with
    // yet (goOn)
    private final List<Node> pending = new ArrayList<>();
    private final Map<String, Shaky> looked = new HashMap<>();
    private static final Shaky HOLDS = new Shaky(null, null, 0);

    public void stop() {
        stopped = true;
    }

    // the time the reading has to be done by: past it no further move is read, and the turns
    // left are counted (audit)
    public void deadline(long until) {
        this.until = until;
    }

    private boolean out() {
        return stopped || (until > 0 && System.currentTimeMillis() > until);
    }

    // node: the solver's turn. human: how much of what is played there the move is
    public record Works(Node node, Point move, double human) {}

    // a move read deeper before it goes into the correct tree: null when it holds, or what
    // is wrong with it. the judge passes a move once katago gives the solver the stones at
    // stake more likely than not, and at the tree's visits that takes in a move that lives
    // only through a ko katago has not found yet. at the position this was written for,
    // G13 after E14 A18 G14 G12 did not fail at 800 visits; white's F16 after it makes a ko
    // of six of the sixteen stones, and of two searches of 4000 visits one found F16 and one
    // did not. a wrong move that is in truth a ko costs little, and a ko marked right is a
    // wrong problem. so the move has to be a success still at deep visits, with the solver's
    // hold on the deciding stone (StatusJudge.margin) at least firm, and then again after
    // each of the opponent's likeliest answers to it (the replies katago's policy rates
    // highest, in the problem, and the move its deep search likes best), each read on its own
    // at the tree's visits with the solver to move: a search finds the one answer that spoils
    // a move only when it comes upon it. an answer that leaves the solver short at the tree's
    // visits is read again at the deep ones, and where the two readings differ once more at
    // the deepest (look)
    public Shaky shaky(Node node, Point p) throws Exception {
        Node tried = node.addBasicMove(p.x, p.y);
        try {
            String key = DecisionFeatureExtractor.positionKey(tried);
            Shaky known = looked.get(key);
            if (known == null) {
                known = look(tried);
                // a look the time ran out on says nothing of the position
                if (known != HOLDS || !out()) looked.put(key, known);
            }
            return known == HOLDS ? null : known;
        } finally {
            node.removeChildNode(tried);
        }
    }

    // what one reading makes of a position, for the solver: a firm success, a failure (a
    // seki counts as one), or a success the solver's hold on the deciding stone is not firm in
    private enum Says { HOLDS, FAILS, MURKY }

    private Says says(Node at, KataAnalysisResult kar) {
        if (judge.status(at, kar) != StatusJudge.Status.SUCCESS) return Says.FAILS;
        return judge.margin(at, kar) >= firm ? Says.HOLDS : Says.MURKY;
    }

    // readings of the same position do not always agree. after E14 A18 G14 G12 G13 and
    // white's F16, 800 visits had black failing and 4000 had it firmly alive, and another
    // search of 4000 had six stones lost: the position is a ko (black takes at F17, white
    // retakes at F16), and on a board with few threats katago's count of who wins it goes
    // either way. a problem asks for the stones alive, not alive if a ko is won, so a ko is
    // named from the lines themselves (ko) wherever the readings are not all firm, and the
    // move is wrong for it. with no ko in the lines, one reading may not overrule another:
    // the position is read once more at the deepest visits and that reading says. a move
    // goes in as right only when it holds there, as wrong only when it fails there, and is
    // left open when even that reading is not firm.
    //
    // the answers read by themselves are the opponent's likeliest by policy and the move each
    // search of the position went on with. an answer the solver's turn after it reads as a
    // firm success is no refutation; any other is one only when none of the solver's moves
    // after it holds (back)
    private Shaky look(Node tried) throws Exception {
        List<KataAnalysisResult> reads = new ArrayList<>();
        KataAnalysisResult first = extractor.after(tried);
        if (!first.isError()) reads.add(first);
        KataAnalysisResult second = deepRead(tried);
        if (second == null) return new Shaky("it could not be read at " + deep + " visits", null, 0);
        reads.add(second);
        // a deep reading of the move that is not a firm success: the answers decide, and the
        // answer that search plays is among those read
        boolean doubt = says(tried, second) != Says.HOLDS;
        List<MoveInfo> answers = new ArrayList<>(second.moveInfos);
        answers.sort((x, y) -> Double.compare(y.prior, x.prior));
        List<String> asked = new ArrayList<>();
        for (MoveInfo mi : answers) {
            if (asked.size() >= replies) break;
            if (answerable(tried, mi.move)) asked.add(mi.move);
        }
        for (KataAnalysisResult read : reads) {
            if (read.moveInfos.isEmpty()) continue;
            String best = read.moveInfos.get(0).move;
            if (!asked.contains(best) && answerable(tried, best)) asked.add(best);
            // and the answer a line with a ko in it starts with
            Ko ko = ko(tried, read, true);
            if (ko != null && !asked.contains(ko.first()) && answerable(tried, ko.first())) asked.add(ko.first());
        }
        List<Node> answers2 = new ArrayList<>();
        for (String move : asked) {
            Point q = Intersection.gtp2point(move);
            answers2.add(tried.addBasicMove(q.x, q.y));
        }
        try {
            // the positions after the answers, read side by side
            List<String> keys = new ArrayList<>();
            List<Callable<KataAnalysisResult>> jobs = new ArrayList<>();
            for (Node answered : answers2) {
                String key = DecisionFeatureExtractor.positionKey(answered);
                if (replyReads.containsKey(key) || keys.contains(key)) continue;
                keys.add(key);
                jobs.add(() -> extractor.analyzeNear(answered, visits));
            }
            if (out()) return new Shaky("it was not read through: the tree's time was up", null, 0);
            List<KataAnalysisResult> got = run(jobs);
            for (int i = 0; i < keys.size(); i++) {
                if (got.get(i) != null && !got.get(i).isError()) replyReads.put(keys.get(i), got.get(i));
            }
            String open = null;
            for (int i = 0; i < asked.size(); i++) {
                if (out()) return new Shaky("it was not read through: the tree's time was up", null, 0);
                String move = asked.get(i);
                Point q = Intersection.gtp2point(move);
                Node answered = answers2.get(i);
                KataAnalysisResult then = replyReads.get(DecisionFeatureExtractor.positionKey(answered));
                if (then == null) continue;
                if (says(answered, then) == Says.HOLDS) continue;
                // not a firm success with the solver to move. that reading alone does not
                // count against the move (see back): each of the solver's moves there is read
                Back back = back(answered);
                System.out.println("  after " + tried.printPath2Here().trim() + " " + move + ", " + says(answered, then) + " with the solver to move: "
                        + (back.holds() != null ? back.holds() + " holds" : back.ko() != null ? "a ko at " + back.ko() : back.open() != null ? back.open() + " is not settled" : "no move holds")
                        + " (" + back.tried() + " moves tried)");
                if (back.holds() != null) continue;
                int lost = judge.missed(then).size();
                if (back.ko() != null) {
                    return new Shaky("comes to a ko after the answer " + move + " (taken at " + back.ko() + ": no move of the " + back.tried()
                            + " tried there keeps the stones without it)", q, lost);
                }
                if (back.open() == null) {
                    // an answer after which no move holds refutes it
                    return new Shaky("fails after the answer " + move + " (none of the " + back.tried() + " moves tried there holds; " + lost + " of "
                            + iso.stakes.size() + " stones at stake lost by katago's own line)", q, lost);
                }
                // unless another answer refutes the move outright, it is left open
                if (open == null) open = "after the answer " + move + " no move holds firmly, and " + back.open() + " is not settled at " + deep + " visits";
            }
            if (open != null) return new Shaky(open, null, 0);
            if (doubt) {
                // no answer refutes it: the deepest reading of the move itself says
                KataAnalysisResult third = deepestRead(tried);
                KataAnalysisResult last = third != null ? third : second;
                if (says(tried, last) != Says.HOLDS) {
                    return new Shaky("read at " + (third != null ? deepest : deep) + " visits " + shortOf(tried, last)
                            + ", and no answer of the opponent's read by itself refutes it", null, 0);
                }
            }
            return HOLDS;
        } finally {
            for (Node answered : answers2) tried.removeChildNode(answered);
        }
    }

    // whether the solver has a move after an answer of the opponent's (at: the position after
    // it, the solver to play). a search of that position does not say: on a board whose score
    // is balanced to a point (the frame's komi), a solver the answer has cost a point or two
    // is behind, and katago then plays to win the game, not to keep the stones. after E14 F12
    // at the position this was written for, black lives plainly with F16 or with F13, each
    // read at 12000 visits, and searches of 4000 and 12000 visits with black to move went for
    // a ko at F16 and F17 instead and showed six stones lost; the look had E14, the problem's
    // answer, down as refuted. so every legal point of the problem is played there and read
    // with the opponent to move, where what katago wants and what tests the solver are the
    // same thing. holds: a move that holds (a firm success at the tree's visits, or at the
    // deep ones where the first reading was not firm), and not by taking a ko. ko: failing
    // that, the move that takes a ko, when the stones stand through it, or the move a ko in
    // its lines follows. open: failing both, a move whose readings stay short of firm. tried:
    // how many moves were read
    private record Back(String holds, String ko, String open, int tried) {}

    private Back back(Node at) throws Exception {
        List<Point> inside = new ArrayList<>();
        for (Point p : human.everyPoint(at)) if (at.legalMove(p)) inside.add(p);
        Back in = back(at, inside);
        if (in.holds() != null) return in;
        // no move in the problem holds: one round it may (the wall's outside liberties)
        List<Point> round = nearWorthReading(at, backNear);
        if (round.isEmpty()) return in;
        Back out = back(at, round);
        if (out.holds() != null) return new Back(out.holds(), null, null, in.tried() + out.tried());
        return new Back(null, in.ko() != null ? in.ko() : out.ko(), in.open() != null ? in.open() : out.open(), in.tried() + out.tried());
    }

    private Back back(Node at, List<Point> points) throws Exception {
        List<Node> kids = new ArrayList<>();
        for (Point p : points) kids.add(at.addBasicMove(p.x, p.y));
        try {
            List<Callable<KataAnalysisResult>> jobs = new ArrayList<>();
            for (Node kid : kids) jobs.add(() -> extractor.after(kid));
            List<KataAnalysisResult> got = run(jobs);
            String ko = null, open = null;
            List<Integer> murky = new ArrayList<>();
            // what each move came to, printed when none holds
            List<String> seen = new ArrayList<>();
            for (int i = 0; i < kids.size(); i++) {
                KataAnalysisResult kar = got.get(i);
                if (kar == null || kar.isError()) continue;
                Node kid = kids.get(i);
                String name = Intersection.toGTPloc(points.get(i).x, points.get(i).y, 19);
                Says says = says(kid, kar);
                seen.add(name + " " + what(kid, kar) + (kid.getKo() != null ? " (takes a ko)" : ""));
                if (says == Says.FAILS) continue;
                // a move that takes a ko keeps the stones only while the ko is won
                if (kid.getKo() != null) {
                    if (ko == null) ko = name;
                    continue;
                }
                if (says == Says.HOLDS) return new Back(name, null, null, kids.size());
                murky.add(i);
            }
            // not firm at the tree's visits: read deeper, and a ko in the lines is why
            for (int i : murky) {
                if (out()) break;
                Node kid = kids.get(i);
                String name = Intersection.toGTPloc(points.get(i).x, points.get(i).y, 19);
                KataAnalysisResult deeper = deepRead(kid);
                if (deeper == null) continue;
                Says says = says(kid, deeper);
                seen.add(name + " at " + deep + " visits " + what(kid, deeper));
                if (says == Says.HOLDS) return new Back(name, null, null, kids.size());
                if (says == Says.FAILS) continue;
                Ko fight = ko(kid, deeper, true);
                if (fight != null) {
                    if (ko == null) ko = fight.taken();
                } else if (open == null) {
                    open = name;
                }
            }
            System.out.println("    after " + at.printPath2Here().trim() + " no move holds: " + String.join(", ", seen));
            return new Back(null, ko, open, kids.size());
        } finally {
            for (Node kid : kids) at.removeChildNode(kid);
        }
    }

    // a reading in a few words: what the judge makes of it and the solver's hold on the
    // deciding stone
    private String what(Node at, KataAnalysisResult kar) {
        StatusJudge.Status status = judge.status(at, kar);
        return (status == StatusJudge.Status.SUCCESS ? "lives" : status == StatusJudge.Status.SEKI ? "seki" : "fails") + String.format(" %.2f", judge.margin(at, kar));
    }

    // a move an answer of the opponent's makes a ko of
    private Shaky ofKo(String answer, Point q, Ko ko, KataAnalysisResult read, int at) {
        int lost = judge.missed(read).size();
        return new Shaky("comes to a ko after the answer " + answer + " (taken at " + ko.taken() + (lost > 0 ? ", " + lost + " of " + iso.stakes.size() + " stones at stake hang on it" : "")
                + ", read at " + at + " visits)", q, lost);
    }

    // a ko that a reading's lines fight over (KoLines.koFight: taken, and taken again within a
    // few moves): the move its line starts with, and the move that takes it. any: in the line
    // of any answer the search took seriously (a tenth of its first choice's visits), for a
    // position where the opponent is to play and picks; else in the search's own first line,
    // for one where the solver is, and a ko in a line it need not play says nothing
    private record Ko(String first, String taken) {}

    private Ko ko(Node at, KataAnalysisResult kar, boolean any) throws Exception {
        if (kar == null || kar.moveInfos == null || kar.moveInfos.isEmpty() || kar.moveInfos.get(0).visits == null) return null;
        int top = kar.moveInfos.get(0).visits;
        String toMove = at.getToMove() == Intersection.BLACK ? "B" : "W";
        for (MoveInfo mi : kar.moveInfos) {
            if (mi.pv == null || mi.visits == null || mi.visits < 0.1 * top) continue;
            List<String> line = new ArrayList<>();
            String color = toMove;
            for (String move : mi.pv) {
                if (move.equalsIgnoreCase("pass")) break;
                line.add(color + " " + move);
                color = color.equals("B") ? "W" : "B";
            }
            if (!line.isEmpty()) {
                String taken = KoLines.koFight(at, List.of(line), Set.of());
                if (taken != null) return new Ko(line.get(0).substring(2), taken.substring(2));
            }
            if (!any) break;
        }
        return null;
    }

    // a position read at the deepest visits, once: what settles readings that disagree
    private KataAnalysisResult deepestRead(Node at) throws Exception {
        if (deepest <= deep) return null;
        String key = DecisionFeatureExtractor.positionKey(at);
        KataAnalysisResult kar = deepestReads.get(key);
        if (kar == null) {
            if (out()) return null;
            kar = extractor.analyzeNear(at, deepest);
            if (kar.isError()) return null;
            deepestReads.put(key, kar);
        }
        return kar;
    }

    // the positions after these moves read at the deep visits side by side, ahead of the look
    // each of them gets (shaky): the reading is the longest part of a look, and no move's waits
    // on another's
    public void lookAhead(List<Works> moves) throws Exception {
        if (together <= 1 || moves.size() <= 1 || out()) return;
        List<Node> kids = new ArrayList<>();
        try {
            List<String> keys = new ArrayList<>();
            List<Callable<KataAnalysisResult>> jobs = new ArrayList<>();
            for (Works w : moves) {
                if (!w.node().legalMove(w.move())) continue;
                Node kid = w.node().addBasicMove(w.move().x, w.move().y);
                kids.add(kid);
                String key = DecisionFeatureExtractor.positionKey(kid);
                if (deepReads.containsKey(key) || looked.containsKey(key) || keys.contains(key)) continue;
                keys.add(key);
                jobs.add(() -> extractor.analyzeNear(kid, deep));
            }
            List<KataAnalysisResult> got = run(jobs);
            for (int i = 0; i < keys.size(); i++) {
                if (got.get(i) != null && !got.get(i).isError()) deepReads.put(keys.get(i), got.get(i));
            }
        } finally {
            for (Node kid : kids) kid.mom.removeChildNode(kid);
        }
    }

    // the solver's moves of the correct tree as it stands, each as its node: the generator's
    // own and the ones put in since
    public List<Node> rightMoves() {
        List<Node> turns = new ArrayList<>();
        solverTurns(iso.problem, turns);
        List<Node> out = new ArrayList<>();
        for (Node turn : turns) {
            for (Node baby : turn.babies) if (baby.searchForTheTruth() && baby.findMove() != null) out.add(baby);
        }
        return out;
    }

    // how much of what is played at a solver's turn a move is, at most over the ranks
    public double played(Node turn, Point p) throws Exception {
        return human.most(turn, turn == iso.problem ? firstRanks : ranks).at(p);
    }

    // a solver's move of the correct tree that has no answer left under it: the opponent's
    // move after it (answer) leaves the solver no move that works, by the deeper look at each
    // of them, so the move is a wrong one and that its answer
    public void wrongLine(Node move, Node answer, double humanShare) throws Exception {
        Info wi = new Info();
        wi.kind = "wrong";
        wi.human = humanShare;
        Point a = answer.findMove();
        wi.why = "fails after the answer " + (a == null ? "?" : Intersection.toGTPloc(a.x, a.y, 19))
                + ": no move works after it, each one read with the opponent's answers to it";
        info.put(move, wi);
        Info ai = new Info();
        ai.kind = "refutes";
        info.put(answer, ai);
        pending.add(answer);
        goOn();
    }

    // an answer of the opponent's that can be read by itself: any move katago's search has,
    // which it plays near the problem's stones only. not just a move inside an enclosed
    // group's wall: white's answers at the second problem found are on the wall's outside
    // liberties
    private boolean answerable(Node tried, String move) {
        if (move.equals("pass")) return false;
        Point q = Intersection.gtp2point(move);
        return q.x >= 0 && q.x < 19 && q.y >= 0 && q.y < 19 && tried.legalMove(q);
    }

    // of the points round the problem at a node, the ones a quick look does not have failing
    // plainly: these are read like the points in it
    private List<Point> nearWorthReading(Node node, int nearVisits) throws Exception {
        List<Point> out = new ArrayList<>();
        if (nearVisits <= 0 || out()) return out;
        List<Point> points = new ArrayList<>();
        for (Point p : human.nearPoints(node)) if (node.getChildWithMove(p) == null && node.legalMove(p)) points.add(p);
        List<Node> kids = new ArrayList<>();
        for (Point p : points) kids.add(node.addBasicMove(p.x, p.y));
        try {
            List<Callable<KataAnalysisResult>> jobs = new ArrayList<>();
            for (Node kid : kids) jobs.add(() -> extractor.analyzeNear(kid, nearVisits));
            List<KataAnalysisResult> got = run(jobs);
            for (int i = 0; i < kids.size(); i++) {
                KataAnalysisResult kar = got.get(i);
                glanced++;
                if (kar == null || kar.isError()) {
                    unread++;
                    continue;
                }
                Node kid = kids.get(i);
                if (judge.status(kid, kar) == StatusJudge.Status.FAIL && judge.margin(kid, kar) <= -plain) continue;
                out.add(points.get(i));
            }
        } finally {
            for (Node kid : kids) node.removeChildNode(kid);
        }
        return out;
    }

    // a position read at the deep visits, once
    private KataAnalysisResult deepRead(Node at) throws Exception {
        String key = DecisionFeatureExtractor.positionKey(at);
        KataAnalysisResult kar = deepReads.get(key);
        if (kar == null) {
            kar = extractor.analyzeNear(at, deep);
            if (kar.isError()) return null;
            deepReads.put(key, kar);
        }
        return kar;
    }

    // why a move does not go into the correct tree. answer: the opponent's move after which
    // it fails outright or comes to a ko, when the look found one, with the stones at stake
    // lost then; why then says what the move does ("fails after the answer F12 ...")
    public record Shaky(String why, Point answer, int lost) {}

    // what a position is short of a firm success by, or null
    private String shortOf(Node at, KataAnalysisResult kar) {
        StatusJudge.Status status = judge.status(at, kar);
        if (status != StatusJudge.Status.SUCCESS) return status == StatusJudge.Status.SEKI ? "it is a seki" : "it fails";
        double margin = judge.margin(at, kar);
        if (margin < firm) return String.format("the solver's hold on the stones at stake is %.2f of 1, a ko or a seki most likely", margin);
        return null;
    }

    // a move that passed at the tree's visits and that the deeper look found an answer to
    // (shaky): it is a wrong move after all, and goes in with that answer
    public void wrongWith(Node node, Point p, double humanShare, Shaky found) throws Exception {
        wrongWith(node, p, humanShare, found, null, null);
    }

    // ko, say: for a move that is only a ko (ProblemBuilder.unclean), the moves the reading
    // goes on with after the answer, the solver's first, on its way to the solver's capture
    // that takes the ko, and what the file is to say there. they go in under the answer as
    // far as the first move of the solver's that takes a ko, which gets that comment and
    // nothing after it, when they can be played and one of them does take a ko: the solver
    // who plays the move, gets the answer and takes the ko is told what the move came to,
    // where a capture the tree lacks would be off the path on the site and tell nothing. they
    // go in ahead of the line's other tries, which leave a move that takes a ko out (goOn).
    // returns the capture when it went in
    public Node wrongWith(Node node, Point p, double humanShare, Shaky found, List<Point> ko, String say) throws Exception {
        Node tried = node.addBasicMove(p.x, p.y);
        Info wi = new Info();
        wi.kind = "wrong";
        wi.human = humanShare;
        wi.why = found.why() + ": a search of the move alone passed it";
        info.put(tried, wi);
        Node answered = tried.addBasicMove(found.answer().x, found.answer().y);
        Info ai = new Info();
        ai.kind = "refutes";
        info.put(answered, ai);
        added += 2;
        System.out.println("wrong move " + node.printPath2Here() + Intersection.toGTPloc(p.x, p.y, 19) + String.format(": played %.2f, ", humanShare) + wi.why);
        Node taken = null;
        if (ko != null) {
            // the way to the capture, the solver's moves and the opponent's by turns
            List<Node> way = new ArrayList<>();
            Node at = answered;
            for (int i = 0; i < ko.size() && taken == null; i++) {
                Point q = ko.get(i);
                if (!at.legalMove(q)) break;
                at = at.addBasicMove(q.x, q.y);
                way.add(at);
                if (i % 2 == 0 && at.getKo() != null) taken = at;
            }
            if (taken == null) {
                if (!way.isEmpty()) answered.removeChildNode(way.get(0));
            } else {
                for (int i = 0; i < way.size(); i++) {
                    Node n = way.get(i);
                    Info ki = new Info();
                    ki.kind = i % 2 == 0 ? "wrong" : "refutes";
                    if (i % 2 == 0) ki.human = played(n.mom, ko.get(i));
                    if (n == taken) {
                        ki.why = "takes the ko, which the opponent takes back after a threat; the line ends here";
                        ki.say = say;
                    } else if (i % 2 == 0) {
                        ki.why = "on the way to the ko the move comes to";
                    }
                    info.put(n, ki);
                    added++;
                }
                System.out.println("ko end " + taken.mom.printPath2Here() + Intersection.toGTPloc(taken.findMove().x, taken.findMove().y, 19) + ": \"" + say + "\"");
            }
        }
        pending.add(answered);
        goOn();
        return taken;
    }

    // the wrong moves and answers added so far
    public int count() {
        return added;
    }

    // the moves found that have not been taken yet
    public int waiting() {
        return works.size();
    }

    public List<Works> takeWorks() {
        List<Works> out = new ArrayList<>(works);
        works.clear();
        return out;
    }

    public static class Info {
        public String kind;      // wrong (a solver's mistake) or refutes (the answer to one)
        public Double human;     // how much of what is played in the problem the move is, at most over the ranks
        public Double prior;     // katago's policy for it
        public String why;       // what the judge makes of it
        public boolean game;     // the move the game went on with
        public String say;       // comment at the move in the file, e.g. "only ko" or "dead in gote"
    }

    public RefutationGenerator(Properties props, KataBrain brain, IsolatedProblem iso) {
        this(props, brain, iso, null);
    }

    // extractor: the correct tree's own reader of positions (SolutionPathGenerator.extractor),
    // so that a position the tree's generator has read is not read again here, nor the other
    // way round. null for one of its own
    public RefutationGenerator(Properties props, KataBrain brain, IsolatedProblem iso, DecisionFeatureExtractor extractor) {
        this.iso = iso;
        this.params = ChoiceParams.fromProps(props);
        this.extractor = extractor != null ? extractor : new DecisionFeatureExtractor(props, brain, iso, params);
        this.judge = new StatusJudge(iso, params.statusStones);
        this.human = new HumanPlay(props, brain, iso);
        this.ranks = props.getProperty("fromgame.wrong_ranks", "10k,5k,1d").split(",");
        this.visits = Integer.parseInt(props.getProperty("redo.visits", "1000"));
        this.minHuman = Double.parseDouble(props.getProperty("fromgame.wrong_min_human", "0.05"));
        this.minHumanFirst = Double.parseDouble(props.getProperty("fromgame.wrong_min_human_first", "0.01"));
        this.firstRanks = props.getProperty("fromgame.wrong_ranks_first", "20k,15k,12k,10k,8k,6k,4k,2k,1d,3d,5d,7d,9d").split(",");
        this.ownFirst = Boolean.parseBoolean(props.getProperty("fromgame.wrong_own_first", "true"));
        this.minPrior = Double.parseDouble(props.getProperty("fromgame.wrong_min_prior", "0.10"));
        String[] bars = props.getProperty("fromgame.wrong_min_continue", "0.10,0.15,0.40").split(",");
        this.minContinue = new double[bars.length];
        for (int i = 0; i < bars.length; i++) minContinue[i] = Double.parseDouble(bars[i].trim());
        this.maxFirst = Integer.parseInt(props.getProperty("fromgame.wrong_max_first", "0"));
        this.maxLater = Integer.parseInt(props.getProperty("fromgame.wrong_max_later", "3"));
        this.maxDepth = Integer.parseInt(props.getProperty("fromgame.wrong_depth", "3"));
        this.goOnMost = Integer.parseInt(props.getProperty("fromgame.wrong_tries", "3"));
        this.branchMost = Integer.parseInt(props.getProperty("fromgame.wrong_branch", "16"));
        this.threatStones = Integer.parseInt(props.getProperty("fromgame.wrong_threat_stones", "4"));
        this.routineFrom = Integer.parseInt(props.getProperty("fromgame.wrong_routine_from", "2"));
        this.plain = Double.parseDouble(props.getProperty("fromgame.wrong_plain", "0.8"));
        this.everyPoint = Boolean.parseBoolean(props.getProperty("fromgame.every_point", "true"));
        this.quick = Integer.parseInt(props.getProperty("fromgame.every_point_quick", "0"));
        this.deep = Integer.parseInt(props.getProperty("fromgame.added_visits", "4000"));
        this.firm = Double.parseDouble(props.getProperty("fromgame.added_firm", "0.8"));
        this.replies = Integer.parseInt(props.getProperty("fromgame.added_replies", "6"));
        this.deepest = Integer.parseInt(props.getProperty("fromgame.added_visits_most", "12000"));
        this.together = Integer.parseInt(props.getProperty("fromgame.read_together", "8"));
        this.nearVisits = Integer.parseInt(props.getProperty("fromgame.every_point_near", "0"));
        this.nearIn = Boolean.parseBoolean(props.getProperty("fromgame.every_point_near_in", "false"));
        this.backNear = Integer.parseInt(props.getProperty("fromgame.back_near", "50"));
    }

    // runs readings side by side, together at a time, and gives their results in order: null
    // for one that threw (the tree's time being up, say)
    private <T> List<T> run(List<Callable<T>> jobs) {
        List<T> out = new ArrayList<>();
        if (together <= 1 || jobs.size() <= 1) {
            for (Callable<T> job : jobs) {
                try {
                    out.add(job.call());
                } catch (Exception e) {
                    out.add(null);
                }
            }
            return out;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(together, jobs.size()));
        try {
            List<Future<T>> waits = new ArrayList<>();
            for (Callable<T> job : jobs) waits.add(pool.submit(job));
            for (Future<T> wait : waits) {
                try {
                    out.add(wait.get());
                } catch (ExecutionException e) {
                    out.add(null);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    out.add(null);
                }
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    // the positions after each of these moves at a turn, read at the tree's visits side by
    // side. they are kept by position (DecisionFeatureExtractor.after), so each move's own
    // reading afterwards finds its position read
    private void readAhead(Node node, List<Point> points) throws Exception {
        if (together <= 1 || out()) return;
        List<Node> kids = new ArrayList<>();
        for (Point p : points) {
            if (node.getChildWithMove(p) != null || !node.legalMove(p)) continue;
            kids.add(node.addBasicMove(p.x, p.y));
        }
        try {
            List<Callable<KataAnalysisResult>> jobs = new ArrayList<>();
            for (Node kid : kids) jobs.add(() -> extractor.after(kid));
            run(jobs);
        } finally {
            for (Node kid : kids) node.removeChildNode(kid);
        }
    }

    public HumanPlay human() {
        return human;
    }

    // adds the wrong moves at every solver's turn of the tree under iso.problem, and tries
    // every other point there. gameMove: the move the game went on with from the problem's
    // position, or null
    public int generate(Point gameMove) throws Exception {
        this.gameMove = gameMove;
        rest();
        return added;
    }

    // the move the game went on with, for the look the first turn gets (rest)
    public void gameMove(Point gameMove) {
        this.gameMove = gameMove;
    }

    // the same at every solver's turn of the correct tree that has not had its look: the turns
    // of the lines put into it since. how many turns that was
    public int rest() throws Exception {
        List<Node> turns = new ArrayList<>();
        solverTurns(iso.problem, turns);
        frame();
        int n = 0;
        for (Node node : turns) {
            if (out()) break;
            if (seen.contains(node)) continue;
            boolean first = node == iso.problem;
            mistakes(node, first ? gameMove : null, first ? maxFirst : maxLater);
            n++;
        }
        ownFirst();
        // the wrong moves of every turn looked at are in, each with its answer: their lines
        // go on together
        goOn();
        return n;
    }

    // the answer's own moves at the first move (fromgame.wrong_own_first): every point the
    // solver plays somewhere in the correct tree, tried as a first move, goes in as a wrong
    // one with its answer when it fails there, whoever plays it. asked again after every
    // round of lines put into the correct tree, since those bring moves of their own; a point
    // the first move's look has in the tree already, or one taken at the start, is passed over
    private void ownFirst() throws Exception {
        Node root = iso.problem;
        if (!ownFirst || !seen.contains(root) || out()) return;
        List<Point> own = new ArrayList<>();
        solverMoves(root, own);
        HumanPlay.Local played = null;
        for (Point p : new LinkedHashSet<>(own)) {
            if (out()) return;
            if (root.getChildWithMove(p) != null || !root.legalMove(p) || !human.inProblem(root, p.x, p.y)) continue;
            if (played == null) played = human.most(root, firstRanks);
            if (wrong(root, p, played.at(p), played.katago[p.x + p.y * 19], false, true)) {
                Info wi = info.get(root.getChildWithMove(p));
                if (wi != null) wi.why += "; a move of the answer, played too soon";
            }
        }
    }

    // every point tried at a turn that has lost its only move to the deeper look: before the
    // line above it is called wrong, any other move that works there has to have had its chance
    public void tryEvery(Node turn) throws Exception {
        forced.add(turn);
        frame();
        mistakes(turn, null, maxLater);
        goOn();
    }

    public boolean triedEvery(Node turn) {
        return tried.contains(turn);
    }

    // how far the trying of every point got. turns: the solver's turns of the correct tree as
    // it stands; untried: the ones of them not every point was tried at (the time ran out, or
    // the trying is off); reads: moves read; deeper: of them read again at the deep visits,
    // their first reading being neither a success nor a plain failure; glanced: passed over
    // as plain failures at the quick look; unread: moves katago gave no reading of; fewest
    // and most: the legal points a turn had
    public record Audit(int turns, int untried, int reads, int deeper, int glanced, int unread, int fewest, int most) {}

    public Audit audit() {
        List<Node> turns = new ArrayList<>();
        solverTurns(iso.problem, turns);
        int untried = 0;
        for (Node t : turns) if (!tried.contains(t)) untried++;
        return new Audit(turns.size(), untried, reads, deeper, glanced, unread, fewest == Integer.MAX_VALUE ? 0 : fewest, most);
    }

    // tells the human policy where the correct tree has the solver play (HumanPlay.solverPoints).
    // the tree has to be there already
    public void frame() {
        List<Point> points = new ArrayList<>();
        solverMoves(iso.problem, points);
        human.solverPoints(points);
    }

    private void solverMoves(Node node, List<Point> out) {
        for (Node baby : node.babies) {
            if (!baby.searchForTheTruth()) continue;
            Point p = baby.findMove();
            if (p != null && p.x >= 0 && p.x < 19 && node.getToMove() == iso.solverColor) out.add(p);
            solverMoves(baby, out);
        }
    }

    // the nodes of the correct tree where the solver is to play: the root, and after every
    // answer of the opponent's
    private void solverTurns(Node node, List<Node> out) {
        if (node.getToMove() == iso.solverColor && !node.babies.isEmpty()) out.add(node);
        for (Node baby : new ArrayList<>(node.babies)) {
            if (baby.searchForTheTruth()) solverTurns(baby, out);
        }
    }

    // the tempting moves at a solver's turn that the tree does not have, each with its answer,
    // and every other legal point of the problem there, read to see whether it works
    private void mistakes(Node node, Point gameMove, int most) throws Exception {
        boolean first = node == iso.problem;
        HumanPlay.Local played = human.most(node, first ? firstRanks : ranks);
        Set<Point> tries = new LinkedHashSet<>();
        if (gameMove != null && human.inProblem(node, gameMove.x, gameMove.y)) tries.add(gameMove);
        for (Point p : played.likely(first ? minHumanFirst : minHuman)) tries.add(p);
        // katago's first guesses count at the first move, where the solver has every move to choose from
        if (first) for (Point p : Engine.likely(played.katago, minPrior)) tries.add(p);
        // whether every point is tried here: at a turn of the correct tree
        boolean every = everyPoint && (node.searchForTheTruth() || forced.contains(node));
        // the positions after every move read here, asked of katago together
        List<Point> ahead = new ArrayList<>(tries);
        if (every && quick <= 0) for (Point p : human.everyPoint(node)) if (!tries.contains(p)) ahead.add(p);
        readAhead(node, ahead);
        int n = 0;
        for (Point p : tries) {
            if (out()) return;
            if (node.getChildWithMove(p) != null || !node.legalMove(p)) continue;
            // most: the wrong moves a turn takes, 0 for as many as there are. a try past them
            // is read all the same: one that does not fail has to go into the correct tree
            boolean room = most <= 0 || n < most || p.equals(gameMove);
            if (wrong(node, p, played.at(p), played.katago[p.x + p.y * 19], p.equals(gameMove), room)) n++;
        }
        seen.add(node);
        if (!every) return;
        int points = 0;
        for (Point p : human.everyPoint(node)) {
            if (out()) return;
            if (!node.legalMove(p)) continue;
            points++;
            if (tries.contains(p) || node.getChildWithMove(p) != null) continue;
            wrong(node, p, played.at(p), played.katago[p.x + p.y * 19], false, false);
        }
        // and the points round the problem that a quick look does not have failing plainly
        List<Point> round = nearWorthReading(node, nearVisits);
        readAhead(node, round);
        for (Point p : round) {
            if (out()) return;
            if (tries.contains(p) || node.getChildWithMove(p) != null || !node.legalMove(p)) continue;
            int before = works.size();
            // a move outside is only listed: one reading at the tree's visits will do, and a
            // reading that is not plain is not read again deeper (126 such readings took a
            // quarter of an hour at the first problem made)
            once = true;
            try {
                wrong(node, p, played.at(p), played.katago[p.x + p.y * 19], false, false);
            } finally {
                once = false;
            }
            if (!nearIn && works.size() > before) {
                // it does not fail: listed, not put in
                works.remove(works.size() - 1);
                outside.add((node.printPath2Here() + Intersection.toGTPloc(p.x, p.y, 19)).trim());
            }
        }
        tried.add(node);
        fewest = Math.min(fewest, points);
        this.most = Math.max(this.most, points);
        System.out.println("every point tried at " + (first ? "the first move" : node.printPath2Here().trim()) + ": " + points + " legal points, "
                + works.size() + " waiting to go into the correct tree");
    }

    // what a move comes to: the position after it as katago reads it, and what the judge
    // makes of that
    private record Read(KataAnalysisResult after, StatusJudge.Status status, double margin) {}

    // the position after a move, read at the tree's visits. a reading that is neither a
    // success nor a plain failure (the solver's hold on the deciding stone not yet gone past
    // plain) is one katago has not settled, so the position is read again at the deep visits
    // and that reading counts: a move that works may not be taken for one that fails because
    // the first search fell short. glance: a point nobody plays may be passed over at a quick
    // look when it fails plainly there (fromgame.every_point_quick). null when katago gave
    // no reading
    private Read read(Node tried, boolean glance) throws Exception {
        return read(tried, glance, true);
    }

    // audit: whether the reading counts in the account of every point tried (audit). a try
    // on a wrong line is no point of a solver's turn of the correct tree
    private Read read(Node tried, boolean glance, boolean audit) throws Exception {
        if (audit) reads++;
        if (glance && quick > 0 && quick < visits) {
            KataAnalysisResult q = extractor.analyzeNear(tried, quick);
            if (!q.isError() && judge.status(tried, q) == StatusJudge.Status.FAIL && judge.margin(tried, q) <= -plain) {
                glanced++;
                return new Read(q, StatusJudge.Status.FAIL, judge.margin(tried, q));
            }
        }
        KataAnalysisResult after = extractor.after(tried);
        if (after.isError()) {
            if (audit) unread++;
            return null;
        }
        StatusJudge.Status status = judge.status(tried, after);
        double margin = judge.margin(tried, after);
        if (status != StatusJudge.Status.SUCCESS && margin > -plain && deep > visits && !once && !out()) {
            KataAnalysisResult again = deepRead(tried);
            if (again != null) {
                if (audit) deeper++;
                after = again;
                status = judge.status(tried, again);
                margin = judge.margin(tried, again);
            }
        }
        return new Read(after, status, margin);
    }

    // plays a move the solver might try and katago's answer to it, when the move fails, and
    // the rest of the wrong line after that answer (goOn). false when it does not fail, and
    // nothing is added. add: whether a failing move goes into the tree; one nobody plays is
    // only read, to see whether it works
    private boolean wrong(Node node, Point p, double humanShare, Double prior, boolean game, boolean add) throws Exception {
        String name = node.printPath2Here() + Intersection.toGTPloc(p.x, p.y, 19);
        Node tried = node.addBasicMove(p.x, p.y);
        Read read = read(tried, !add);
        if (read == null) {
            node.removeChildNode(tried);
            return false;
        }
        StatusJudge.Status status = read.status();
        if (status == StatusJudge.Status.SUCCESS) {
            // not a mistake by this reading. at a turn of the correct tree it is a correct move
            // the tree lacks
            node.removeChildNode(tried);
            if (node.searchForTheTruth() || forced.contains(node)) works.add(new Works(node, p, humanShare));
            else notes.add(name.trim() + " seems to work after all: the wrong line it is on may not be wrong");
            return false;
        }
        if (!add) {
            node.removeChildNode(tried);
            return false;
        }
        KataAnalysisResult after = read.after();
        Info wi = new Info();
        wi.kind = "wrong";
        wi.human = humanShare;
        wi.prior = prior;
        wi.game = game;
        wi.why = status == StatusJudge.Status.SEKI ? "seki" : "fails (" + judge.missed(after).size() + " of " + iso.stakes.size() + " stones at stake lost)";
        info.put(tried, wi);
        added++;
        System.out.println("wrong move " + name + (game ? " (the game's)" : "") + String.format(": played %.2f, prior %s, %s", humanShare,
                prior == null ? "-" : String.format("%.2f", prior), wi.why));

        // A missing reading is no evidence that the opponent can pass.
        if (after.moveInfos == null || after.moveInfos.isEmpty()) return true;
        String answer = null;
        for (MoveInfo mi : after.moveInfos) {
            if (!mi.move.equals("pass")) {
                answer = mi.move;
                break;
            }
        }
        Point ap = answer == null ? null : Intersection.gtp2point(answer);
        if (ap != null && !tried.legalMove(ap)) return true;
        // The wrong move stands alone when the opponent passes or plays away.
        if (ap == null || !human.inProblem(tried, ap.x, ap.y)) {
            wi.why += ap == null ? "; katago passes" : "; the opponent need not answer it (katago plays " + answer + ", away from the problem)";
            if (status == StatusJudge.Status.FAIL && !out() && tried.getKo() == null && !StatusJudge.kills(iso)
                    && allLost(after) && allLost(passed(List.of(tried)).get(0))) {
                wi.say = "dead in gote";
            }
            return true;
        }
        Node answered = tried.addBasicMove(ap.x, ap.y);
        Info ai = new Info();
        ai.kind = "refutes";
        info.put(answered, ai);
        added++;
        pending.add(answered);
        return true;
    }

    // Failing to save enough stones can still be a partial save. For "dead in gote"
    // the whole group must be plainly lost even with the solver to play again.
    private boolean allLost(KataAnalysisResult kar) {
        if (kar == null || kar.ownership == null || iso.stakes.isEmpty()) return false;
        int sign = iso.solverColor == Intersection.BLACK ? 1 : -1;
        return iso.stakes.stream().allMatch(s -> sign * kar.ownership.get(s.x + s.y * 19) <= -plain);
    }

    // the rest of the wrong lines whose wrong move and answer are in (pending). after an
    // answer the solver goes on with the moves people play there, by the human policy at the
    // bar for how far down the line it is, that fail and that the opponent has to answer
    // (threat); each gets katago's answer, and after that answer the same again. a line ends
    // on an answer after which the solver has no such move. that is what makes a result
    // plain to the solver: an answer katago is sure of says nothing to someone who still
    // sees a move to try.
    //
    // every line is taken one turn deeper at a time, all of them together (level), so that
    // their positions are read side by side: one line at a time took a minute for each wrong
    // first move of a problem of 52 stones. within a wrong move's branch that also spends the
    // most it may hold (branchMost) on the turns nearest the wrong move first. a line ends
    // too where the opponent has just taken a ko: what follows is a fight over it on a board
    // without threats, and the wrong move has had its answer. a try that takes a ko is left
    // out for the same reason. a try that does not fail at all, on a line that is wrong, is
    // read again deeper, and when it still does not fail it is left out and noted: the
    // answer before it is then no refutation, or one of the readings is short
    private void goOn() throws Exception {
        List<Turn> level = new ArrayList<>();
        for (Node first : pending) level.add(new Turn(first, 2, new int[]{2}));
        pending.clear();
        if (maxDepth <= 0) return;
        while (!level.isEmpty() && !out()) level = goOn(level);
    }

    // a turn of a wrong line: the position after an answer, the solver to play. move: which
    // of the solver's moves of the line comes here, 2 for the second. under: how many moves
    // the wrong move this is under has so far, itself counted, shared by its whole branch
    private record Turn(Node node, int move, int[] under) {}

    private record Try(Turn turn, Node node, double human, Double prior) {}

    // the lines one turn deeper: the turns after the answers that went in
    private List<Turn> goOn(List<Turn> level) throws Exception {
        List<Turn> next = new ArrayList<>();
        List<Try> tries = new ArrayList<>();
        Set<Node> kept = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            for (Turn t : level) {
                if (out()) return next;
                Node node = t.node();
                if (t.under()[0] + 2 > branchMost || node.getKo() != null) continue;
                HumanPlay.Local played = human.most(node, ranks);
                int n = 0;
                for (Point q : played.likely(minContinue[Math.min(t.move() - 2, minContinue.length - 1)])) {
                    if (n >= goOnMost) break;
                    if (!node.legalMove(q) || node.getChildWithMove(q) != null) continue;
                    Node tried = node.addBasicMove(q.x, q.y);
                    if (tried.getKo() != null) {
                        node.removeChildNode(tried);
                        continue;
                    }
                    tries.add(new Try(t, tried, played.at(q), played.katago[q.x + q.y * 19]));
                    n++;
                }
            }
            // the position after each try, read at the tree's visits side by side
            List<Callable<KataAnalysisResult>> jobs = new ArrayList<>();
            for (Try t : tries) jobs.add(() -> extractor.after(t.node()));
            List<KataAnalysisResult> after = run(jobs);
            // read again deeper: a try that does not fail, and one whose failure is not plain
            // (as any move's is, see read)
            List<Integer> again = new ArrayList<>();
            Set<Integer> readDeeper = new java.util.HashSet<>();
            for (int i = 0; i < tries.size(); i++) {
                KataAnalysisResult kar = after.get(i);
                if (kar == null || kar.isError()) {
                    after.set(i, null);
                    continue;
                }
                Node tried = tries.get(i).node();
                if (deep > visits && (judge.status(tried, kar) == StatusJudge.Status.SUCCESS || judge.margin(tried, kar) > -plain)) again.add(i);
            }
            if (!again.isEmpty() && !out()) {
                List<String> keys = new ArrayList<>();
                jobs = new ArrayList<>();
                for (int i : again) {
                    Node tried = tries.get(i).node();
                    String key = DecisionFeatureExtractor.positionKey(tried);
                    keys.add(key);
                    KataAnalysisResult known = deepReads.get(key);
                    jobs.add(known != null ? () -> known : () -> extractor.analyzeNear(tried, deep));
                }
                List<KataAnalysisResult> deeper = run(jobs);
                for (int j = 0; j < again.size(); j++) {
                    KataAnalysisResult kar = deeper.get(j);
                    if (kar == null || kar.isError()) continue;
                    deepReads.put(keys.get(j), kar);
                    after.set(again.get(j), kar);
                    readDeeper.add(again.get(j));
                }
            }
            // the tries that fail and that katago answers in the problem
            List<Integer> failing = new ArrayList<>();
            List<Node> nodes = new ArrayList<>();
            List<Point> answers = new ArrayList<>();
            for (int i = 0; i < tries.size(); i++) {
                KataAnalysisResult kar = after.get(i);
                if (kar == null) continue;
                Node tried = tries.get(i).node();
                if (judge.status(tried, kar) == StatusJudge.Status.SUCCESS) {
                    notes.add("CHECK: " + tried.printPath2Here().trim() + " does not fail" + (readDeeper.contains(i) ? " at " + deep + " visits" : " at " + visits + " visits")
                            + ", on a line that is wrong: the answer before it may be no refutation");
                    continue;
                }
                Point ap = answer(tried, kar);
                if (ap == null) {
                    idle++;
                    continue;
                }
                // past the solver's second move of the line a try is worth its place only
                // when its answer is one a solver could miss
                if (tries.get(i).turn().move() > routineFrom && routine(tried, kar)) {
                    plainTries++;
                    continue;
                }
                failing.add(i);
                nodes.add(tried);
                answers.add(ap);
            }
            // what each would come to if the opponent passed, read side by side
            List<KataAnalysisResult> passed = passed(nodes);
            for (int j = 0; j < failing.size(); j++) {
                Try t = tries.get(failing.get(j));
                Node tried = t.node();
                KataAnalysisResult kar = after.get(failing.get(j));
                String why = threat(tried, kar, passed.get(j));
                if (why == null) {
                    idle++;
                    continue;
                }
                int[] under = t.turn().under();
                if (under[0] + 2 > branchMost) continue;
                Info wi = new Info();
                wi.kind = "wrong";
                wi.human = t.human();
                wi.prior = t.prior();
                wi.why = (judge.status(tried, kar) == StatusJudge.Status.SEKI ? "seki" : "fails (" + judge.missed(kar).size() + " of " + iso.stakes.size() + " stones at stake lost)")
                        + "; the opponent has to answer it: " + why;
                info.put(tried, wi);
                Node answered = tried.addBasicMove(answers.get(j).x, answers.get(j).y);
                Info ai = new Info();
                ai.kind = "refutes";
                info.put(answered, ai);
                kept.add(tried);
                added += 2;
                under[0] += 2;
                wentOn++;
                System.out.println("wrong line goes on " + tried.printPath2Here().trim() + String.format(": played %.2f, ", wi.human) + wi.why
                        + ", answered " + Intersection.toGTPloc(answers.get(j).x, answers.get(j).y, 19));
                if (t.turn().move() <= maxDepth) next.add(new Turn(answered, t.turn().move() + 1, under));
            }
            return next;
        } finally {
            for (Try t : tries) if (!kept.contains(t.node())) t.turn().node().removeChildNode(t.node());
        }
    }

    // whether the answer to a try is one anyone finds: katago's policy is at least
    // redo.routine_answer_prior on the answers that hold (the moves its search took seriously
    // that score within redo.alt_score_tolerance of its best), and players of every rank
    // asked play one of them at least redo.routine_human_answer of the time. the validator
    // ends a correct line on such a try (ChoiceRule.routineEnd), which came of the user's
    // "variations going on too long" and "trivial ataris at the end"; here it ends a wrong
    // line past the solver's second move of it. the second move itself is answered whenever
    // it is a threat: that exchange is what the user's own problems nearly always have
    private boolean routine(Node tried, KataAnalysisResult kar) throws Exception {
        if (kar.moveInfos == null || kar.moveInfos.isEmpty() || kar.moveInfos.get(0).visits == null) return false;
        int top = kar.moveInfos.get(0).visits;
        int sign = iso.solverColor == Intersection.BLACK ? -1 : 1; // the opponent's lead
        double best = Double.NEGATIVE_INFINITY;
        for (MoveInfo mi : kar.moveInfos) {
            if (mi.move.equals("pass") || mi.visits == null || mi.scoreLead == null || mi.visits < 0.1 * top) continue;
            best = Math.max(best, sign * mi.scoreLead);
        }
        List<Point> holding = new ArrayList<>();
        double prior = 0;
        for (MoveInfo mi : kar.moveInfos) {
            if (mi.move.equals("pass") || mi.visits == null || mi.scoreLead == null || mi.visits < 0.1 * top) continue;
            if (sign * mi.scoreLead < best - params.altScoreTolerance) continue;
            holding.add(Intersection.gtp2point(mi.move));
            if (mi.prior != null) prior += mi.prior;
        }
        if (holding.isEmpty() || prior < params.routineAnswerPrior) return false;
        for (String rank : ranks) {
            HumanPlay.Local played = human.at(tried, rank);
            double sum = 0;
            for (Point p : holding) sum += played.at(p);
            if (sum < params.routineHumanAnswer) return false;
        }
        return true;
    }

    // katago's answer to a move, from the reading of the position after it: its first choice,
    // when that is a move where the problem is fought. null when it passes or plays away: by
    // its own reading the move needs no answer
    private Point answer(Node tried, KataAnalysisResult after) {
        if (after.moveInfos == null || after.moveInfos.isEmpty()) return null;
        String move = after.moveInfos.get(0).move;
        if (move.equals("pass")) return null;
        Point ap = Intersection.gtp2point(move);
        return tried.legalMove(ap) && human.inProblem(tried, ap.x, ap.y) ? ap : null;
    }

    // the positions after each of these moves and a pass of the opponent's, the solver to
    // move again, read at the tree's visits side by side. null for one that was not read
    private List<KataAnalysisResult> passed(List<Node> kids) throws Exception {
        List<Node> passes = new ArrayList<>();
        for (Node kid : kids) passes.add(kid.addBasicMove(19, 19));
        try {
            List<String> keys = new ArrayList<>();
            List<Callable<KataAnalysisResult>> jobs = new ArrayList<>();
            for (Node pass : passes) {
                String key = DecisionFeatureExtractor.positionKey(pass);
                keys.add(key);
                KataAnalysisResult known = passReads.get(key);
                jobs.add(known != null ? () -> known : () -> extractor.analyzeNear(pass, visits));
            }
            List<KataAnalysisResult> got = run(jobs);
            for (int i = 0; i < got.size(); i++) {
                KataAnalysisResult kar = got.get(i);
                if (kar == null) continue;
                if (kar.isError() || kar.ownership == null) got.set(i, null);
                else passReads.put(keys.get(i), kar);
            }
            return got;
        } finally {
            for (int i = 0; i < kids.size(); i++) kids.get(i).removeChildNode(passes.get(i));
        }
    }

    // why the opponent has to answer a move of the solver's on a wrong line, or null when it
    // need not. answered: the reading after the move, the opponent to play and playing its
    // best. passed: the reading after the move and a pass. the move is a threat when, left
    // alone, it would solve the problem after all, or would turn enough of the stones at
    // stake: the opponent's by the first reading, more the solver's than not by the second.
    // the old path creator asked the same of every stone on the board (calcPassDelta); the
    // stones at stake are what the problem is about
    private String threat(Node tried, KataAnalysisResult answered, KataAnalysisResult passed) {
        if (passed == null || answered.ownership == null) return null;
        if (judge.status(tried, passed) == StatusJudge.Status.SUCCESS) return "passed on, it works after all";
        int sign = iso.solverColor == Intersection.BLACK ? 1 : -1;
        int turned = 0;
        for (Point s : iso.stakes) {
            int i = s.x + s.y * 19;
            if (sign * answered.ownership.get(i) <= -0.5 && sign * passed.ownership.get(i) > 0) turned++;
        }
        if (turned < Math.min(threatStones, iso.stakes.size())) return null;
        return "passed on, it turns " + turned + " of the " + iso.stakes.size() + " stones at stake";
    }

    // how the wrong lines went on, for the notes: the tries that got an answer, and the ones
    // read that the opponent need not answer. null when no line could go on
    public String wentOn() {
        if (maxDepth <= 0) return null;
        return "wrong lines went on at " + wentOn + " move" + (wentOn == 1 ? "" : "s") + " the opponent has to answer; " + idle
                + " other" + (idle == 1 ? " try" : " tries") + " read on them need" + (idle == 1 ? "s" : "") + " no answer"
                + (plainTries > 0 ? ", and " + plainTries + " past the solver's second move of a line " + (plainTries == 1 ? "has" : "have") + " an answer anyone finds" : "");
    }
}
