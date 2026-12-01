package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import autoprob.KataBrain;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.go.action.MoveAction;
import autoprob.go.action.TriangleAction;
import autoprob.katastruct.KataAnalysisResult;
import autoprob.validate.CandidateFeatures;
import autoprob.validate.ChoiceParams;
import autoprob.validate.DecisionFeatureExtractor;
import autoprob.validate.DecisionRecord;
import autoprob.validate.ProblemIsolator.IsolatedProblem;
import autoprob.validate.SolutionPathGenerator;
import autoprob.validate.StatusJudge;

// makes the whole problem from an extraction: the correct tree (the validator's generator),
// the wrong moves and their answers (RefutationGenerator), how hard the first move is for
// players of each rank, a check of the tree's first moves on the other frame, and the sgf.
//
// the settings are the validator's redo.* ones. how much is read comes in three depths (see
// DEPTHS), and any redo setting can be set for problems from games alone as
// fromgame.redo.<name>, which goes before the depth's.
public class ProblemBuilder {
    static final String[] LADDER = {"20k", "15k", "12k", "10k", "8k", "6k", "4k", "2k", "1d", "3d", "5d", "7d", "9d"};

    // how much a tree reads. the validator's own settings are made for judging a finished
    // problem against its author, an hour a problem; a tree made while someone waits has to
    // come in minutes, and can be made again deeper once it looks worth it. a line also stops
    // at max_moves: in a game a kill is often of a large group that has a dozen forcing moves
    // left in it, each with one answer, and by the validator's rule every one of them extends
    // the line (the first tree made here ran 19 moves). lines a limit stops are listed
    static final Map<String, String[][]> DEPTHS = Map.of(
            "quick", new String[][]{{"visits", "500"}, {"visits_root", "1200"}, {"pass_visits", "300"}, {"balance_visits", "800"},
                    {"max_moves", "7"}, {"max_tree_decisions", "14"}, {"scan_dist", "-1"}},
            "normal", new String[][]{{"visits", "800"}, {"visits_root", "2000"}, {"pass_visits", "500"}, {"balance_visits", "1200"},
                    {"max_moves", "9"}, {"max_tree_decisions", "28"}, {"scan_dist", "-1"}},
            // every point near the stones at stake gets a look as a solver's move as well: a
            // move that works and that nobody would think of is still marked wrong when the
            // tree lacks it
            "thorough", new String[][]{{"visits", "1000"}, {"visits_root", "2000"}, {"pass_visits", "1000"}, {"balance_visits", "1500"},
                    {"max_moves", "13"}, {"max_tree_decisions", "60"}, {"scan_dist", "2"}});

    private final Properties given;
    private Properties props;
    private String depth;
    private final KataBrain brain;
    private volatile SolutionPathGenerator running;
    private volatile RefutationGenerator refuting;
    private volatile boolean stopped;
    // the problem as read on the game's board, and the area it was read for: kept from
    // cutting the problem to checking it
    private IsolatedProblem gameRead;
    private int[] gameReadFor;

    public static class Built {
        public String frame;
        public String depth;
        public int widened; // stones that came into the problem's picture with the tree's lines
        public IsolatedProblem iso;
        public SolutionPathGenerator.GenResult gen;
        public RefutationGenerator refutations;
        public Map<String, Object> tree;
        public List<Map<String, Object>> difficulty = new ArrayList<>();
        // how hard the problem is likely to be on the site: what DIFF in the sgf says
        public Difficulty.Estimate diff;
        public List<Map<String, Object>> check = new ArrayList<>();
        public String checkFrame;
        public List<String> notes = new ArrayList<>();
        // the moves put into the correct tree after it was made (working), each as its line
        public List<String> added = new ArrayList<>();
        // the moves that passed at the tree's visits and went in as wrong moves, the deeper
        // look having found the answer that refutes them
        public List<String> refuted = new ArrayList<>();
        // the moves that are neither in the correct tree nor shown wrong, each with why: what
        // is left for someone to look at before the tree can be called complete
        public List<String> open = new ArrayList<>();
        // the moves the tree's generator had as correct that came out of the correct tree and
        // went in as wrong, the deeper look having found the answer that refutes them
        public List<String> taken = new ArrayList<>();
        // the moves in the correct tree that the deeper look could not settle, each with why
        public List<String> doubts = new ArrayList<>();
        // how far the trying of every point at every solver's turn got
        public RefutationGenerator.Audit tried;
        // whether every legal point was tried at every solver's turn of the correct tree and
        // none of them is left open: no valid answer is missing by the tree's own reading
        public boolean complete;
        public String sgf;
        public int rightLines, wrongMoves;
        public long seconds;
        public boolean stopped;
    }

    public ProblemBuilder(Properties props, KataBrain brain) {
        this.given = props;
        this.brain = brain;
    }

    // the validator's settings as a tree of this depth on this frame uses them. kills: whether
    // the problem is to kill
    static Properties settings(Properties given, String depth, String frame, boolean kills) {
        Properties p = new Properties();
        p.putAll(given);
        String[][] preset = DEPTHS.get(depth);
        if (preset == null) throw new IllegalArgumentException("no such depth: " + depth + " (quick, normal or thorough)");
        for (String[] kv : preset) p.setProperty("redo." + kv[0], kv[1]);
        // where a line ends: as review ended the lines of the crawl's suggestions (see
        // MissingVariationFinder.lineProps), which it cut back to where the result is plain
        // every time. a line ends where more moves work for the solver than a real try leaves
        // it, a try that many moves answer comes out again, an answer counts as found when any
        // of the moves that hold is, and a try only the human policy offers has to be one
        // people play. a single last try is still shown, as authors do in a tree of their own
        // (redo.routine_min_tries stays 2)
        p.setProperty("redo.many_work_ends", "true");
        p.setProperty("redo.routine_summed", "true");
        p.setProperty("redo.min_human_try", "0.1");
        p.setProperty("redo.prepared_goes_on", "true");
        // ...but never after a single move while the opponent has anything to try: the tree
        // made here is the whole problem, and one that is right at once shows nothing of how
        // the result is carried through (the user: "we almost never want to end a problem after
        // a single move. That should be an absolute last resort if we can't make any
        // follow-ups. Ending after a second move can be fine, however."). from the solver's
        // second move on the lines end as above
        p.setProperty("redo.first_goes_on", "true");
        // a group that lives inside has no use for a move outside it
        if (!kills) p.setProperty("redo.outside_owner", given.getProperty("missing.outside_owner", "0.7"));
        // no limit on the moves a solver's turn looks at: every move katago's search has is
        // listed, and every plausible one measured. the validator lists five and measures six,
        // which is enough to judge one found move against an author's tree; a tree made here
        // is the whole problem, and a valid answer it lacks is marked wrong on the site (the
        // user, of a tree that lacked one: "we shouldn't have that limit"). what the generator
        // still leaves out is found by trying every point (RefutationGenerator)
        p.setProperty("redo.katago_candidates", "0");
        p.setProperty("redo.solver_candidates", "0");
        // the human policy is kept to the problem (see HumanPlay): on the game's board most
        // of it is elsewhere, and the two boards a problem from a game is read on should say the
        // same of the same move. behind the validator's fortress it is as the validator has it
        p.setProperty("redo.human_local", String.valueOf(!frame.equals("fortress")));
        for (String name : given.stringPropertyNames()) {
            if (name.startsWith("fromgame.redo.")) p.setProperty(name.substring("fromgame.".length()), given.getProperty(name));
        }
        return p;
    }

    // asks the tree in the making to end its lines where they are
    public void stop() {
        stopped = true;
        SolutionPathGenerator g = running;
        if (g != null) g.setDeadline(System.currentTimeMillis() - 1, "stopped");
        RefutationGenerator r = refuting;
        if (r != null) r.stop();
    }

    // frame: game, standalone or fortress (GameFrame). depth: quick, normal or thorough.
    // wrong: add the wrong moves. check: look at the tree's first moves on the other board too
    public Built build(GameRecord game, int turn, Extraction e, String frame, String depth, boolean wrong, boolean check) throws Exception {
        long started = System.currentTimeMillis();
        Built b = new Built();
        // a group cut in its enclosure has no walls: on its own it stands behind the fortress
        if (frame.equals("standalone") && e.enclosed) frame = "enclosed";
        b.frame = frame;
        b.depth = depth;
        boolean inGame = frame.equals("game");
        this.depth = depth;
        props = settings(given, depth, frame, e.kills());
        if (frame.equals("standalone") && !e.framed()) {
            b.notes.add("the problem has no frame to be read in on its own");
            b.notes.addAll(e.frameNotes);
            b.seconds = (System.currentTimeMillis() - started) / 1000;
            return b;
        }
        b.iso = frame.equals("standalone") ? alone(e, b.notes) : GameFrame.of(frame, props, brain, e);
        b.notes.addAll(b.iso.warnings);
        if (b.iso.stakes.isEmpty()) {
            b.notes.add("nothing is at stake on this board: no tree was made");
            b.seconds = (System.currentTimeMillis() - started) / 1000;
            return b;
        }

        SolutionPathGenerator generator = new SolutionPathGenerator(props, brain, b.iso);
        long minutes = Long.parseLong(props.getProperty("fromgame.max_minutes", "90"));
        generator.setDeadline(started + minutes * 60_000, "out of time (" + minutes + " minutes)");
        running = generator;
        if (stopped) generator.setDeadline(System.currentTimeMillis() - 1, "stopped");
        b.gen = generator.generate();
        running = null;
        long treeDone = System.currentTimeMillis();

        // the wrong moves are read by the tree's own reader: a position the generator has read
        // is not asked of katago again
        b.refutations = new RefutationGenerator(props, brain, b.iso, generator.extractor());
        if (e.enclosed) {
            b.refutations.human().within(e.inside);
            List<Point> shut = b.refutations.human().shutIn();
            if (!shut.isEmpty()) {
                b.notes.add(names(shut) + (shut.size() == 1 ? " is an empty point" : " are empty points") + " the wall shuts in with the inside ones: "
                        + (shut.size() == 1 ? "it counts" : "they count") + " as part of the problem, and " + (shut.size() == 1 ? "is" : "are") + " tried with the rest");
            }
        }
        b.refutations.deadline(started + minutes * 60_000);
        refuting = b.refutations;
        b.refutations.frame();
        if (wrong && !stopped) {
            // the correct tree's own moves are held to the deeper look first, then every point
            // is tried at the turns that are left (working)
            b.refutations.gameMove(game.point(turn));
            working(b, generator, started + minutes * 60_000, minutes);
            b.wrongMoves = wrongNodes(b.iso.problem);
            String lines = wrongLines(b.iso.problem);
            if (lines != null) b.notes.add(lines);
            String on = b.refutations.wentOn();
            if (on != null) b.notes.add(on);
            // what the two parts cost: the tree as its generator makes it, and the rest, which is
            // every point tried, every move read with the answers to it, and the lines put in
            b.notes.add("time: the correct tree as first made " + (treeDone - started) / 1000 + " s; every point tried, every move read with the answers to it and the lines put in "
                    + (System.currentTimeMillis() - treeDone) / 1000 + " s");
        }
        // the generator's notes once nothing more goes into its tree. its count of branches cut
        // short was taken when it was done, so the lines are counted here
        for (String note : b.gen.notes) if (!note.endsWith(" cut short")) b.notes.add(note);
        List<SolutionPathGenerator.Cut> cuts = new ArrayList<>();
        for (SolutionPathGenerator.Cut cut : b.gen.cut) if (rightEnd(b.iso.problem, cut.at())) cuts.add(cut);
        if (!cuts.isEmpty()) b.notes.add(cuts.size() + " line" + (cuts.size() == 1 ? "" : "s") + " cut short");
        for (SolutionPathGenerator.Cut cut : cuts) b.notes.add("line cut short at " + DecisionRecord.key(cut.at()) + ": " + cut.why());
        if (b.refutations != null) b.notes.addAll(b.refutations.notes);
        if (!stopped) difficulty(b);
        List<Point> played = new ArrayList<>();
        moves(b.iso.problem, played);
        if (inGame) {
            // the problem's picture takes in wherever the lines went, and its walls move with it
            int[] before = e.bounds();
            b.widened = ProblemExtractor.widen(e, played);
            if (!java.util.Arrays.equals(before, e.bounds())) {
                new ProblemExtractor(props).square(e);
                b.notes.add("the lines go outside the area the problem was cut to: it was widened to take them in"
                        + (b.widened > 0 ? ", and shows " + b.widened + " more stone" + (b.widened == 1 ? "" : "s") + " of the game" : ""));
            }
        } else if (!e.enclosed) {
            // behind walls the lines cannot leave the area. one that is played on its last line
            // may have wanted to
            List<String> edge = new ArrayList<>();
            int[] r = e.bounds();
            for (Point m : played) {
                if (r == null || m.x < 0 || m.x >= 19) continue;
                boolean last = (m.x == r[0] && r[0] > 0) || (m.x == r[2] && r[2] < 18) || (m.y == r[1] && r[1] > 0) || (m.y == r[3] && r[3] < 18);
                String name = Intersection.toGTPloc(m.x, m.y, 19);
                if (last && !edge.contains(name)) edge.add(name);
            }
            if (!edge.isEmpty()) {
                b.notes.add("the lines are played right up to the wall (" + String.join(" ", edge) + "): the area may be a line too small there");
            }
        }
        b.notes.addAll(e.frameNotes);
        if (check && !stopped) check(b, e, frame);
        b.tree = tree(b);
        b.sgf = sgf(b, game, turn, e);
        b.stopped = stopped;
        b.seconds = (System.currentTimeMillis() - started) / 1000;
        return b;
    }

    // every move at a solver's turn of the correct tree that does not fail, and that the tree
    // lacks, goes into it with its line: every move that works has to be there, or the site
    // marks a correct answer wrong. the first tree shown to the user lacked his own try,
    // E14 A18 F16 D15 G14 at the first problem found in the 2010 games: the generator had
    // measured G14 as good as its own choice and dropped it for a ko in katago's line after it
    // (see RefutationGenerator), and the wrong moves' pass, which found that it does not fail,
    // only noted it as worth a look. the tree made after that put in what people play, and
    // lacked A17 after E14 A18, dropped the same way and played by nobody: "we should never
    // ever miss valid solutions". so every legal point is tried at every solver's turn
    // (RefutationGenerator), and what does not fail comes here.
    //
    // the lines of the moves put in have solver's turns of their own, where every point is
    // tried again, and what turns up there goes in too, until no turn of the tree has a point
    // left that was not tried. no count of rounds, of moves a turn or of moves in all stops
    // that: every move that works at a turn of the tree is in the tree.
    //
    // how far the lines of those moves are followed is another matter, and has a limit: a
    // harmless exchange (a throw-in the opponent takes) works at nearly every turn, each one
    // doubles the lines under it, and the first tree made without a limit was still growing
    // after an hour. the lines of the moves put in share fromgame.added_decisions decisions
    // past the tree as its generator made it, the moves at the earliest turns first; a move
    // put in once they are spent ends its line where it stands, marked right, and is listed
    // with the lines cut short. a limit may stop a line going deeper, never keep a move out.
    //
    // a move goes in only when it holds read at fromgame.added_visits, several times the
    // tree's, and after each of the opponent's fromgame.added_replies likeliest answers to it
    // (RefutationGenerator.shaky). the measure is the judge's, what the problem asks: a move
    // that lives goes in however many points it costs against the best one. a move an answer
    // refutes goes in as a wrong move with that answer. what is neither, a move the look could
    // not settle or had no time for, is listed (Built.open): the tree is not complete while
    // there is one.
    //
    // the moves the generator chose itself get the same look. it takes a move on one search
    // of the position after it and follows it with the one answer that tests the solver most,
    // which is not the answer that refutes it: that very A17 after E14 A18 was the main line
    // of the first tree made, with white's capture at A16 after it, and white plays F12
    // instead and takes six of the sixteen stones. such a move comes out of the correct tree
    // and goes in as a wrong one with the answer (refute); a turn that leaves no move that
    // works makes the opponent's move before it the answer to the solver's move before that
    //
    // until: the time the tree has to be done by
    private void working(Built b, SolutionPathGenerator generator, long until, long minutes) throws Exception {
        // the decisions the tree may come to: what its generator took, and those the lines
        // of the moves put in share
        int cap = b.gen.decisions.size() + Integer.parseInt(props.getProperty("fromgame.added_decisions", "30"));
        boolean own = Boolean.parseBoolean(props.getProperty("fromgame.hold_own", "true"));
        String color = b.iso.solverColor == Intersection.BLACK ? "B" : "W";
        // the solver's moves of the correct tree that have had the look
        java.util.Set<Node> held = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        int unheld = 0;
        // the turns the look has left without a move that works
        List<Node> bare = new ArrayList<>();
        running = generator;
        try {
            while (true) {
                boolean out = stopped || System.currentTimeMillis() > until;
                // the moves in the tree that have not had the look: the generator's own
                // a move is looked at once the solver's move before it has held: a line that
                // comes out takes its moves with it, and they need no reading
                List<Node> mine = new ArrayList<>();
                int waiting = 0;
                if (own) {
                    for (Node move : b.refutations.rightMoves()) {
                        if (held.contains(move)) continue;
                        waiting++;
                        Node before = move.mom.mom;
                        if (before == null || held.contains(before)) mine.add(move);
                    }
                }
                if (out) {
                    unheld = waiting;
                } else if (!mine.isEmpty()) {
                    List<RefutationGenerator.Works> ahead = new ArrayList<>();
                    for (Node move : mine) ahead.add(new RefutationGenerator.Works(move.mom, move.findMove(), 0));
                    b.refutations.lookAhead(ahead);
                    for (Node move : mine) {
                        // a line an earlier move of this round took out with it
                        if (!attached(b.iso.problem, move)) continue;
                        if (stopped || System.currentTimeMillis() > until) break;
                        held.add(move);
                        Node turn = move.mom;
                        Point p = move.findMove();
                        RefutationGenerator.Shaky shaky = b.refutations.shaky(turn, p);
                        if (shaky == null) continue;
                        String name = (turn.printPath2Here() + Intersection.toGTPloc(p.x, p.y, 19)).trim();
                        if (shaky.answer() == null) {
                            System.out.println("in the correct tree, and not settled: " + name + " (" + shaky.why() + ")");
                            b.doubts.add(name + " (" + shaky.why() + ")");
                            continue;
                        }
                        System.out.println("out of the correct tree: " + name + " (" + shaky.why() + ")");
                        refute(b, turn, move, shaky);
                        if (!turn.searchForTheTruth()) bare.add(turn);
                    }
                    continue;
                }
                // a turn left without a move that works: every point is tried there first, and
                // what does not fail goes through the look below like any other. only when it
                // has had that and is still without one does the line above it go
                boolean again = false;
                for (Node turn : new ArrayList<>(bare)) {
                    if (!attached(b.iso.problem, turn) || turn.searchForTheTruth()) {
                        bare.remove(turn);
                    } else if (out) {
                        break;
                    } else if (!b.refutations.triedEvery(turn)) {
                        b.refutations.tryEvery(turn);
                        again = true;
                    } else if (b.refutations.waiting() == 0) {
                        bare.remove(turn);
                        if (turn != b.iso.problem) {
                            Node above = upFrom(b, turn);
                            if (!above.searchForTheTruth()) bare.add(above);
                            again = true;
                        }
                    }
                }
                List<RefutationGenerator.Works> found = b.refutations.takeWorks();
                if (found.isEmpty()) {
                    if (again) continue;
                    // the turns of the lines put in since have their look, and what a line made
                    // again left without one
                    if (out || b.refutations.rest() == 0) break;
                    continue;
                }
                if (!out) b.refutations.lookAhead(found);
                // the earliest turns first: their moves' lines come before the budget is spent
                found.sort(java.util.Comparator.comparingInt(w -> depth(w.node())));
                for (RefutationGenerator.Works w : found) {
                    String at = Intersection.toGTPloc(w.move().x, w.move().y, 19);
                    String name = (w.node().printPath2Here() + at).trim();
                    // the turn may have gone with a line that came out of the tree
                    if (!attached(b.iso.problem, w.node()) || w.node().getChildWithMove(w.move()) != null) continue;
                    if (stopped || System.currentTimeMillis() > until) {
                        b.open.add(name + " (it does not fail at the tree's visits, and the tree's time was up before it was read deeper)");
                        continue;
                    }
                    RefutationGenerator.Shaky shaky = b.refutations.shaky(w.node(), w.move());
                    if (shaky != null && shaky.answer() != null) {
                        // the look found the answer that refutes it: a wrong move after all
                        b.refutations.wrongWith(w.node(), w.move(), w.human(), shaky);
                        b.refuted.add(name + " " + Intersection.toGTPloc(shaky.answer().x, shaky.answer().y, 19));
                        continue;
                    }
                    Node child = shaky == null ? generator.addSolverMove(w.node(), color + " " + at, Math.max(0, cap - b.gen.decisions.size()), true) : null;
                    if (child == null) {
                        String why = shaky != null ? shaky.why() : "it could not be measured against the turn's best move";
                        System.out.println("not put into the correct tree: " + name + " (" + why + ")");
                        b.open.add(name + " (it does not fail at the tree's visits; " + why + ")");
                        continue;
                    }
                    held.add(child);
                    b.added.add(name);
                }
            }
        } finally {
            running = null;
        }
        b.tried = b.refutations.audit();
        RefutationGenerator.Audit a = b.tried;
        b.complete = a.untried() == 0 && a.unread() == 0 && unheld == 0 && b.open.isEmpty() && b.doubts.isEmpty() && !stopped;
        if (!b.added.isEmpty()) {
            b.notes.add(b.added.size() + " move" + (b.added.size() == 1 ? "" : "s") + " went into the correct tree after it was made, since "
                    + (b.added.size() == 1 ? "it does" : "they do") + " not fail: " + some(b.added, 40));
        }
        if (!b.refuted.isEmpty()) {
            b.notes.add(b.refuted.size() + " move" + (b.refuted.size() == 1 ? "" : "s") + " passed at the tree's visits and went in as wrong, each with the answer the deeper look found: "
                    + some(b.refuted, 40));
        }
        if (!b.taken.isEmpty()) {
            b.notes.add(b.taken.size() + " move" + (b.taken.size() == 1 ? "" : "s") + " the tree's generator had as correct came out and went in as wrong, each with the answer the deeper look found: "
                    + some(b.taken, 40));
        }
        if (!b.iso.problem.searchForTheTruth()) {
            b.notes.add("NO FIRST MOVE WORKS once every move is read with the opponent's answers to it: the position is not a problem as it was cut");
        }
        if (!b.refutations.outside.isEmpty()) {
            b.notes.add("THE WALL IS NOT TIGHT: " + b.refutations.outside.size() + " move" + (b.refutations.outside.size() == 1 ? "" : "s")
                    + " outside the problem " + (b.refutations.outside.size() == 1 ? "does" : "do") + " not fail, read once at the tree's visits: "
                    + some(b.refutations.outside, 30) + ". " + (b.refutations.outside.size() == 1 ? "It is" : "They are")
                    + " not in the tree: a stone added to the wall there takes such a move away (fromgame.every_point_near_in=true puts them in instead)");
        }
        if (a.untried() < a.turns()) {
            b.notes.add("every legal point of the problem (" + (a.fewest() == a.most() ? String.valueOf(a.most()) : a.fewest() + " to " + a.most())
                    + " a turn) was tried at " + (a.untried() == 0 ? "each" : (a.turns() - a.untried()) + " of") + " of the " + a.turns()
                    + " solver's turns of the correct tree: " + a.reads() + " moves read, " + a.deeper() + " of them again at the deeper visits"
                    + (a.glanced() > 0 ? ", " + a.glanced() + " passed over at a quick look" : ""));
        }
        if (a.untried() > 0) {
            b.notes.add("NOT COMPLETE: " + a.untried() + " of the " + a.turns() + " solver's turns of the correct tree did not have every point tried"
                    + (stopped ? " (stopped)" : " (the tree's time, " + minutes + " minutes, was up)") + ": a move that works may be missing there");
        }
        if (unheld > 0) {
            b.notes.add("NOT COMPLETE: " + unheld + " move" + (unheld == 1 ? "" : "s") + " of the correct tree did not get the deeper look"
                    + (stopped ? " (stopped)" : " (the tree's time, " + minutes + " minutes, was up)") + ": one of them may fail to an answer the tree does not show");
        }
        if (a.unread() > 0) {
            b.notes.add("NOT COMPLETE: katago gave no reading of " + a.unread() + " move" + (a.unread() == 1 ? "" : "s") + " tried");
        }
        if (!b.open.isEmpty()) {
            b.notes.add("NOT COMPLETE: " + b.open.size() + " move" + (b.open.size() == 1 ? " is" : "s are")
                    + " neither in the correct tree nor shown wrong, worth a look: " + String.join("; ", b.open));
        }
        if (!b.doubts.isEmpty()) {
            b.notes.add("NOT COMPLETE: " + b.doubts.size() + " move" + (b.doubts.size() == 1 ? " is" : "s are")
                    + " in the correct tree and the deeper look could not settle " + (b.doubts.size() == 1 ? "it" : "them") + ", worth a look: " + String.join("; ", b.doubts));
        }
    }

    // a move of the correct tree an answer of the opponent's refutes (shaky) comes out of it,
    // with its lines, and goes in as a wrong move with that answer. a turn it leaves without a
    // move that works is no turn of the correct tree any more: the opponent's move that led to
    // it is then the answer to the solver's move before, which is wrong for it, and so on up
    private void refute(Built b, Node turn, Node move, RefutationGenerator.Shaky shaky) throws Exception {
        Point p = move.findMove();
        String name = (turn.printPath2Here() + Intersection.toGTPloc(p.x, p.y, 19)).trim();
        turn.removeChildNode(move);
        b.refutations.wrongWith(turn, p, b.refutations.played(turn, p), shaky);
        b.taken.add(name + " " + Intersection.toGTPloc(shaky.answer().x, shaky.answer().y, 19));
    }

    // a turn with no move that works left, every point of it tried: the opponent's move that
    // led to it answers the solver's move before, which is wrong for it. that move comes out of
    // the correct tree with its other lines and stays as a wrong move with this answer. the
    // turn before it, which may now be left without a move itself
    private Node upFrom(Built b, Node t) throws Exception {
        Node before = t.mom; // after the solver's move, the opponent to play
        Point bp = before.findMove();
        Point tp = t.findMove();
        for (Node other : new ArrayList<>(before.babies)) if (other != t) before.removeChildNode(other);
        for (Node kid : new ArrayList<>(t.babies)) t.removeChildNode(kid);
        before.result = Intersection.INDETERMINATE;
        b.refutations.wrongLine(before, t, bp == null ? 0 : b.refutations.played(before.mom, bp));
        String line = (before.mom.printPath2Here() + (bp == null ? "" : Intersection.toGTPloc(bp.x, bp.y, 19))).trim();
        String answer = tp == null ? "?" : Intersection.toGTPloc(tp.x, tp.y, 19);
        System.out.println("out of the correct tree: " + line + " (no move works after the answer " + answer + ", every point tried there)");
        b.taken.add(line + " " + answer + " (no move works after it)");
        return before.mom;
    }

    // how many moves a node is from the start
    private static int depth(Node node) {
        int n = 0;
        for (Node m = node; m.mom != null; m = m.mom) n++;
        return n;
    }

    // whether a node is still in the tree under root
    private static boolean attached(Node root, Node node) {
        for (Node n = node; n != root; n = n.mom) {
            if (n == null || n.mom == null || !n.mom.babies.contains(n)) return false;
        }
        return true;
    }

    // the first few of a list of lines, and how many more there are
    private static String some(List<String> lines, int most) {
        if (lines.size() <= most) return String.join("; ", lines);
        return String.join("; ", lines.subList(0, most)) + "; and " + (lines.size() - most) + " more";
    }

    // the problem on its own, cut so that it is the game's: the stones the position was cut
    // for at stake behind its walls, and none beside them that the game has settled.
    //
    // a wall makes the stones it runs through safe for good, and where the game had them
    // thin that changes the fight beside them (see ProblemFrame.roughness): at the position
    // this was written on, the first cut put a chain next to the nine stones at stake too, and
    // two more first moves killed. so when stones by the fight differ, the side of the area
    // nearest them moves out and the problem is looked at again, fromgame.agree_tries times
    // at most; each look is four searches of the position. a bigger area is not always a
    // better one, so the cut that differed least is the one kept.
    //
    // stones far from the fight that change hands on its own are another matter. a closed
    // board has nothing else to play, so whatever the game left lying, a group dead but for a
    // liberty somebody would have to fill, is taken up there by whoever moves first. the
    // problem is not about them: what is at stake is what the game says is, and they are noted.
    //
    // the stones at stake in the game are first the ones the position was cut for, which
    // costs nothing. those come of a look at the whole board, though, and where the two
    // differ the game's board is read the way the problem is, near the problem only, so that
    // like is held against like
    IsolatedProblem alone(Extraction e, List<String> notes) throws Exception {
        int tries = Integer.parseInt(props.getProperty("fromgame.agree_tries", "2"));
        ProblemExtractor extractor = new ProblemExtractor(props);
        IsolatedProblem best = null;
        boolean[][][] bestArea = null;
        int bestBad = Integer.MAX_VALUE;
        String bestWhat = null;
        List<String> moves = new ArrayList<>();
        while (true) {
            IsolatedProblem iso = GameFrame.standalone(props, brain, e);
            List<Point> inGame = e.stakes;
            if (!same(iso.stakes, inGame)) inGame = onGameBoard(e).stakes;
            List<Point> beside = new ArrayList<>(), aside = new ArrayList<>(), fewer = new ArrayList<>(inGame);
            fewer.removeAll(iso.stakes);
            for (Point p : iso.stakes) {
                if (inGame.contains(p)) continue;
                boolean near = false;
                for (Point g : inGame) if (Math.max(Math.abs(g.x - p.x), Math.abs(g.y - p.y)) <= 2) near = true;
                (near ? beside : aside).add(p);
            }
            // a stone next to one that is by the fight is by the fight too: chains hang together
            boolean grew = true;
            while (grew) {
                grew = false;
                for (java.util.Iterator<Point> it = aside.iterator(); it.hasNext();) {
                    Point p = it.next();
                    for (Point q : beside) {
                        if (Math.abs(q.x - p.x) + Math.abs(q.y - p.y) != 1) continue;
                        beside.add(p);
                        it.remove();
                        grew = true;
                        break;
                    }
                    if (grew) break;
                }
            }
            String what = "on its own " + (beside.isEmpty() ? "" : names(beside) + (beside.size() == 1 ? " is" : " are") + " at stake too")
                    + (beside.isEmpty() || fewer.isEmpty() ? "" : " and ") + (fewer.isEmpty() ? "" : names(fewer) + (fewer.size() == 1 ? " is" : " are") + " not at stake")
                    + ", which is not how the game has it";
            int bad = beside.size() + fewer.size();
            if (bad < bestBad) {
                best = iso;
                bestArea = e.area();
                bestBad = bad;
                bestWhat = what;
                if (bad == 0) {
                    if (!aside.isEmpty()) {
                        notes.add("on its own " + names(aside) + (aside.size() == 1 ? " changes" : " change") + " hands too with who moves first, away from the fight: "
                                + "the game left " + (aside.size() == 1 ? "it" : "them") + " as " + (aside.size() == 1 ? "it was" : "they were")
                                + ", and the problem is not about " + (aside.size() == 1 ? "it" : "them"));
                        iso.stakes.clear();
                        iso.stakes.addAll(inGame);
                    }
                    for (String m : moves) notes.add(m);
                    return iso;
                }
            }
            List<Point> differ = new ArrayList<>(beside);
            differ.addAll(fewer);
            String moved = tries-- > 0 && !stopped ? extractor.pushOut(e, differ) : null;
            if (moved == null) {
                // the cut that differed least stands
                e.area(bestArea);
                extractor.frame(e);
                notes.add(bestWhat + ": the problem as cut is not the game's");
                return best;
            }
            String note = what + ": the " + moved + " of the area was moved out";
            System.out.println(note);
            moves.add(note);
        }
    }

    private static boolean same(List<Point> a, List<Point> b) {
        return new java.util.HashSet<>(a).equals(new java.util.HashSet<>(b));
    }

    // the problem read on the game's board, for the area as it is: read once
    private IsolatedProblem onGameBoard(Extraction e) throws Exception {
        int[] r = e.bounds();
        if (gameRead == null || !java.util.Arrays.equals(r, gameReadFor)) {
            gameRead = GameFrame.inGame(settings(given, depthOf(), "game", e.kills()), brain, e);
            gameReadFor = r;
        }
        return gameRead;
    }

    private String depthOf() {
        return depth == null ? "normal" : depth;
    }

    private static String names(List<Point> points) {
        List<String> out = new ArrayList<>();
        for (Point p : points) out.add(Intersection.toGTPloc(p.x, p.y, 19));
        return String.join(" ", out);
    }

    // the problem on its own as alone() cuts it, without a tree: for looking at a cut
    public IsolatedProblem probe(Extraction e, String depth, List<String> notes) throws Exception {
        this.depth = depth;
        props = settings(given, depth, "standalone", e.kills());
        return alone(e, notes);
    }

    // the nodes of the tree that are on no correct line: the wrong moves and their answers
    private static int wrongNodes(Node node) {
        int n = 0;
        for (Node baby : node.babies) {
            if (!baby.searchForTheTruth()) n++;
            n += wrongNodes(baby);
        }
        return n;
    }

    // how long the wrong lines are: every move that leaves the correct tree starts one, and
    // its length is the longest run of moves from it to an end, itself counted. by length,
    // how many there are
    private static void wrongLines(Node node, java.util.Map<Integer, Integer> byLength) {
        for (Node baby : node.babies) {
            if (baby.searchForTheTruth()) wrongLines(baby, byLength);
            else byLength.merge(longest(baby), 1, Integer::sum);
        }
    }

    private static int longest(Node node) {
        int most = 0;
        for (Node baby : node.babies) most = Math.max(most, longest(baby));
        return most + 1;
    }

    private static String wrongLines(Node root) {
        java.util.Map<Integer, Integer> byLength = new java.util.TreeMap<>();
        wrongLines(root, byLength);
        if (byLength.isEmpty()) return null;
        List<String> parts = new ArrayList<>();
        int all = 0;
        for (java.util.Map.Entry<Integer, Integer> en : byLength.entrySet()) {
            all += en.getValue();
            parts.add(en.getValue() + " of " + en.getKey() + " move" + (en.getKey() == 1 ? "" : "s"));
        }
        return "the wrong lines, " + all + " by their longest run: " + String.join(", ", parts);
    }

    // whether the moves from the root are in the tree and end a correct line there
    private static boolean rightEnd(Node root, List<String> at) {
        Node n = root;
        for (String move : at) {
            n = n.getChildWithMove(Intersection.gtp2point(move.substring(2)));
            if (n == null) return false;
        }
        return n.result == Intersection.RIGHT;
    }

    private static void moves(Node node, List<Point> out) {
        for (Node baby : node.babies) {
            Point p = baby.findMove();
            if (p != null) out.add(p);
            moves(baby, out);
        }
    }

    // how likely a player of each rank is to play a first move that works, given a move in
    // the problem, and how much of that rank's play on the whole board is in the problem
    private void difficulty(Built b) throws Exception {
        List<Point> right = new ArrayList<>();
        for (Node baby : b.iso.problem.babies) {
            if (baby.searchForTheTruth()) right.add(baby.findMove());
        }
        if (right.isEmpty()) return;
        HumanPlay human = b.refutations.human();
        for (String rank : LADDER) {
            HumanPlay.Local l = human.at(b.iso.problem, rank);
            double p = 0;
            for (Point m : right) p += l.at(m);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rank", rank);
            row.put("finds", round(p));
            row.put("local", round(l.local));
            b.difficulty.add(row);
        }
    }

    // the tree's first moves on the other board: a problem is cut well when the game's board
    // and the problem on its own agree on which of them work
    private void check(Built b, Extraction e, String frame) throws Exception {
        b.checkFrame = given.getProperty("fromgame.check_frame", !frame.equals("game") ? "game" : e.enclosed ? "enclosed" : "standalone");
        if (b.checkFrame.equals("standalone") && !e.framed()) {
            b.notes.add("the problem has no frame to be checked in on its own");
            return;
        }
        IsolatedProblem other;
        try {
            other = b.checkFrame.equals("game") ? onGameBoard(e)
                    : GameFrame.of(b.checkFrame, settings(given, b.depth, b.checkFrame, e.kills()), brain, e);
        } catch (Exception ex) {
            b.notes.add("the check " + where(b.checkFrame) + " failed: " + ex.getMessage());
            return;
        }
        if (other.stakes.isEmpty()) {
            b.notes.add(where(b.checkFrame) + " nothing is at stake: the problem as cut does not stand as the game has it");
            return;
        }
        ChoiceParams params = ChoiceParams.fromProps(props);
        DecisionFeatureExtractor extractor = new DecisionFeatureExtractor(props, brain, other, params);
        StatusJudge judge = new StatusJudge(other, params.statusStones);
        int differ = 0;
        for (Node baby : b.iso.problem.babies) {
            Point p = baby.findMove();
            if (p == null || !other.problem.legalMove(p)) continue;
            Node tried = other.problem.addBasicMove(p.x, p.y);
            KataAnalysisResult after = extractor.after(tried);
            StatusJudge.Status status = after.isError() ? null : judge.status(tried, after);
            other.problem.removeChildNode(tried);
            boolean right = baby.searchForTheTruth();
            boolean agrees = status != null && (status == StatusJudge.Status.SUCCESS) == right;
            if (!agrees) differ++;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("move", Intersection.toGTPloc(p.x, p.y, 19));
            row.put("tree", right ? "right" : "wrong");
            row.put("other", status == null ? "error" : status.name().toLowerCase());
            row.put("agrees", agrees);
            b.check.add(row);
        }
        List<String> stakes = new ArrayList<>(), mine = new ArrayList<>();
        for (Point s : other.stakes) stakes.add(Intersection.toGTPloc(s.x, s.y, 19));
        for (Point s : b.iso.stakes) mine.add(Intersection.toGTPloc(s.x, s.y, 19));
        if (!new java.util.HashSet<>(stakes).equals(new java.util.HashSet<>(mine))) {
            b.notes.add("the stones at stake differ: here " + String.join(" ", mine) + ", " + where(b.checkFrame) + " " + String.join(" ", stakes));
        }
        if (differ > 0) {
            b.notes.add(differ + " first move" + (differ == 1 ? " comes" : "s come") + " out differently " + where(b.checkFrame)
                    + ": the two boards do not hold the same problem");
        }
    }

    static String where(String frame) {
        return frame.equals("game") ? "on the game's board" : frame.equals("fortress") ? "behind the validator's fortress" : "on its own";
    }

    // the tree for the page: every node with its move, whether it is on a correct line, and
    // what is known about it
    private Map<String, Object> tree(Built b) throws Exception {
        Map<String, DecisionRecord> decisions = new HashMap<>();
        for (DecisionRecord rec : b.gen.decisions) decisions.putIfAbsent(rec.key(), rec);
        return node(b, b.iso.problem, new ArrayList<>(), decisions);
    }

    private Map<String, Object> node(Built b, Node n, List<String> at, Map<String, DecisionRecord> decisions) throws Exception {
        Map<String, Object> out = new LinkedHashMap<>();
        boolean good = n.searchForTheTruth();
        if (!at.isEmpty()) {
            String move = at.get(at.size() - 1);
            out.put("move", move);
            boolean solver = move.startsWith(b.iso.solverColor == Intersection.BLACK ? "B" : "W");
            out.put("by", solver ? "solver" : "opponent");
            DecisionRecord rec = decisions.get(DecisionRecord.key(at.subList(0, at.size() - 1)));
            CandidateFeatures c = rec == null ? null : rec.candidate(move);
            RefutationGenerator.Info ri = b.refutations.info.get(n);
            List<String> facts = new ArrayList<>();
            if (ri != null) {
                out.put("kind", ri.kind);
                if (ri.game) facts.add("the move played in the game");
                if (ri.human != null && ri.kind.equals("wrong")) facts.add(pct(ri.human) + " of what players of the rank that tries it most play here");
                if (ri.prior != null && ri.kind.equals("wrong")) facts.add("katago's policy " + pct(ri.prior));
                if (ri.why != null) facts.add(ri.why);
            } else {
                out.put("kind", good ? "right" : "open");
                if (c != null) {
                    if (c.prior != null) facts.add("katago's policy " + pct(c.prior));
                    if (c.humanPolicy != null) facts.add("human policy " + pct(c.humanPolicy));
                    if (c.afterLead != null) facts.add(String.format("lead after it %.1f", c.afterLead));
                    if (c.threat != null) facts.add("threatens " + c.threat + " stones if ignored");
                    if (c.answers != null) facts.add(c.answers + " answer" + (c.answers == 1 ? "" : "s") + " hold" + (c.answers == 1 ? "s" : ""));
                    if (c.humanAnswers != null) facts.add("a human finds an answer " + pct(c.humanAnswers));
                    if ("scan".equals(c.source)) facts.add("found by looking at every point near the stones at stake");
                    if ("measured".equals(c.source)) facts.add("put in after the tree was made: every point is tried at a solver's turn, and this one does not fail");
                }
                if (rec != null && move.equals(rec.chose) && rec.reason != null) facts.add(rec.reason);
            }
            if (solver && n.mom != null && !stopped) {
                Point p = n.findMove();
                List<String> by = new ArrayList<>();
                for (String rank : props.getProperty("fromgame.wrong_ranks", "10k,5k,1d").split(",")) {
                    by.add(rank.trim() + " " + pct(b.refutations.human().at(n.mom, rank).at(p)));
                }
                facts.add("played in the problem by " + String.join(", ", by));
            }
            out.put("facts", facts);
        }
        out.put("good", good);
        out.put("right", n.result == Intersection.RIGHT);
        List<Map<String, Object>> kids = new ArrayList<>();
        // the correct lines first
        for (int pass = 0; pass < 2; pass++) {
            for (Node baby : n.babies) {
                if (baby.searchForTheTruth() != (pass == 0)) continue;
                MoveAction ma = baby.getMoveAction();
                if (ma == null) continue;
                List<String> next = new ArrayList<>(at);
                next.add((ma.stone == Intersection.BLACK ? "B " : "W ") + Intersection.toGTPloc(ma.loc.x, ma.loc.y, 19));
                kids.add(node(b, baby, next, decisions));
            }
        }
        out.put("kids", kids);
        return out;
    }

    // the problem's stones as an sgf with no tree, and where it came from
    static String bare(GameRecord game, int turn, Extraction e) {
        return "(" + root(game, turn, e).outputSGF(true) + ")";
    }

    private static Node root(GameRecord game, int turn, Extraction e) {
        Node root = e.problemRoot();
        root.addXtraTag("AP", "goproblems autoextractor");
        for (String tag : new String[]{"GN", "PB", "PW", "BR", "WR", "DT", "PC"}) {
            String v = game.info(tag);
            if (v != null && !v.isBlank()) root.addXtraTag(tag, value(v));
        }
        // without the _m<n> a game's name carries when the file says which move to open at
        root.addXtraTag("SO", value(game.name.replaceAll("(_m\\d+)?\\.sgf$", "") + ", move " + (turn + 1)));
        // the move the game had just played, when the problem shows it
        if (turn > 0) {
            Point last = game.point(turn - 1);
            if (last != null && e.stone(last.x, last.y) != Intersection.EMPTY) root.addAct(new TriangleAction(last.x, last.y));
        }
        return root;
    }

    // the problem as an sgf: its stones alone, the tree with RIGHT on the ends of the correct
    // lines, and where it came from
    private String sgf(Built b, GameRecord game, int turn, Extraction e) throws Exception {
        Node root = root(game, turn, e);
        int[] counts = new int[2];
        graft(b, b.iso.problem, root, counts);
        b.rightLines = counts[0];
        if (counts[1] > 0) b.notes.add(counts[1] + " move" + (counts[1] == 1 ? "" : "s") + " of the tree cannot be played on the problem's own board, and were left out of the sgf");
        // how hard it is likely to be on the site, from the tree as it goes into the file: the
        // old tool wrote the same tag, and whoever posts the problem has a level to give it
        if (counts[0] > 0) {
            try {
                b.diff = new Difficulty(given, brain).estimate(root);
                root.addXtraTag("DIFF", b.diff.rank);
            } catch (Exception ex) {
                b.notes.add("no difficulty was estimated: " + (ex.getMessage() == null ? ex : ex.getMessage()));
            }
        }
        return "(" + root.outputSGF(true) + ")";
    }

    // a property value as it can stand in an sgf whoever reads it: the tree's own writer puts
    // values out as they are, and a ] in one (fox names its files [black]vs[white]) would end
    // the property there
    static String value(String v) {
        return v.replace('[', '(').replace(']', ')').replace("\\", "/").trim();
    }

    private void graft(Built b, Node from, Node to, int[] counts) throws Exception {
        for (Node baby : from.babies) {
            Point p = baby.findMove();
            if (p == null || p.x < 0 || p.x >= 19 || !to.legalMove(p)) {
                counts[1]++;
                continue;
            }
            Node copy = to.addBasicMove(p.x, p.y);
            if (baby.result == Intersection.RIGHT) {
                copy.result = Intersection.RIGHT;
                counts[0]++;
            }
            graft(b, baby, copy, counts);
        }
    }

    private static String pct(double d) {
        return d < 0.005 && d > 0 ? "<1%" : Math.round(d * 100) + "%";
    }

    private static double round(double d) {
        return Math.round(d * 1000.0) / 1000.0;
    }
}
