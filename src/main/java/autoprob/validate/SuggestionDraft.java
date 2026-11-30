package autoprob.validate;

import java.awt.Point;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import autoprob.go.Intersection;
import autoprob.go.parse.SgfEdit;
import autoprob.go.parse.SmallBoard;

// a suggested edit of a problem, made from the finder's findings and kept until it is
// reviewed and sent: the problem's sgf as the site had it, the same with the missing lines
// added, and the comment. moves are on the problem's own board, as sgf ("B ka"); the finder
// plays smaller boards in a corner of 19x19 (boardSize, dx, dy say where)
public class SuggestionDraft {
    private static final String COLUMNS = "ABCDEFGHJKLMNOPQRST";

    // a position the suggestion adds lines at
    public static class Place {
        public List<String> at = new ArrayList<>();          // the moves to it from the start
        public List<String> moves = new ArrayList<>();       // the correct moves missing there
        public List<String> markedWrong = new ArrayList<>(); // of those, the ones the problem has as wrong
        public List<String> accepted = new ArrayList<>();    // the moves the problem accepts there
        public List<List<String>> lines = new ArrayList<>(); // the lines added, each from the position
        // of those, the ones a limit of the finder's generator stopped short, each with why
        public List<MissingVariationFinder.Cut> cut = new ArrayList<>();
        public String level;                                 // what the moves reach, the best there
        public Confidence confidence;                        // the least sure of its moves'
        public Map<String, Confidence> confidences = new LinkedHashMap<>(); // each move's
    }

    public int problemId;
    public String problem;
    public String difficulty;
    public int boardSize;
    public int dx, dy;
    public String originalSgf;
    public String suggestedSgf;
    public String comment;
    public int addedNodes;
    public List<Place> places = new ArrayList<>();
    public int version;   // the judging version the findings came from
    public String created;
    // when the finder's time ran out on the problem (missing.max_minutes): what that left
    // undone, for the review, since the suggestion may then be less than the whole
    public String unfinished;

    // the suggestion the findings make on the problem's sgf as the site has it, or null when
    // they have no missing move the problem lacks yet
    public static SuggestionDraft build(int problemId, String originalSgf, List<MissingVariationFinder.Finding> findings,
                                        int version) {
        return build(problemId, originalSgf, findings, version, new ArrayList<>());
    }

    // the same, saying in notes why a move or line was left out. a move's longest lines go in
    // first, so a shorter one that ends on a move a longer one goes through is there already
    public static SuggestionDraft build(int problemId, String originalSgf, List<MissingVariationFinder.Finding> findings,
                                        int version, List<String> notes) {
        SmallBoard.Embedded board = SmallBoard.toNineteen(originalSgf);
        SgfEdit edit = SgfEdit.parse(originalSgf);
        if (!SgfEdit.parse(edit.write()).write().equals(edit.write())) throw new IllegalStateException("the sgf does not read back the same");
        SuggestionDraft d = new SuggestionDraft();
        d.problemId = problemId;
        d.problem = "gp-" + problemId;
        d.boardSize = board.size();
        d.dx = board.dx();
        d.dy = board.dy();
        d.originalSgf = originalSgf;
        d.version = version;
        for (MissingVariationFinder.Finding f : findings) {
            if (f.moves == null || f.moves.isEmpty()) continue;
            if (d.difficulty == null) d.difficulty = f.difficulty;
            Place p = new Place();
            p.at = onBoard(f.at, board);
            if (f.accepted != null) p.accepted = onBoard(f.accepted, board);
            p.level = f.level == null ? null : f.level.name();
            for (MissingVariationFinder.FoundMove m : f.moves) {
                List<List<String>> lines = new ArrayList<>(m.lines == null || m.lines.isEmpty() ? List.of(List.of(m.move)) : m.lines);
                List<List<String>> longest = new ArrayList<>(lines);
                longest.sort((a, b) -> Integer.compare(b.size(), a.size()));
                List<List<String>> kept = new ArrayList<>();
                for (List<String> l : longest) {
                    try {
                        int added = edit.addLine(p.at, onBoard(l, board));
                        if (added == 0) continue;
                        d.addedNodes += added;
                        kept.add(l);
                    } catch (IllegalArgumentException e) {
                        notes.add(String.join(" ", l) + ": " + e.getMessage());
                    }
                }
                if (kept.isEmpty()) continue;
                // listed in the finder's order, its main line first
                for (List<String> l : lines) if (kept.remove(l)) p.lines.add(onBoard(l, board));
                if (m.cut != null) {
                    for (MissingVariationFinder.Cut c : m.cut) {
                        List<String> l = onBoard(c.line, board);
                        if (p.lines.contains(l)) p.cut.add(new MissingVariationFinder.Cut(l, c.why));
                    }
                }
                String move = onBoard(List.of(m.move), board).get(0);
                p.moves.add(move);
                if (m.inFileAsWrong) p.markedWrong.add(move);
                if (m.confidence != null) p.confidences.put(move, m.confidence);
                if (m.confidence != null && (p.confidence == null || m.confidence.low < p.confidence.low)) p.confidence = m.confidence;
            }
            if (!p.moves.isEmpty()) d.places.add(p);
        }
        if (d.places.isEmpty()) return null;
        d.suggestedSgf = edit.write();
        d.comment = d.comment();
        d.created = LocalDateTime.now().toString();
        return d;
    }

    // the least sure of the suggestion's moves' confidences
    public Confidence confidence() {
        Confidence least = null;
        for (Place p : places) {
            if (p.confidence != null && (least == null || p.confidence.low < least.low)) least = p.confidence;
        }
        return least;
    }

    // the most positions one sentence of the comment names, and the most sentences about
    // positions it has: past them it counts ("and 5 more"), since the site shows every one
    static final int SHOWN_PLACES = 3, SHOWN_GROUPS = 3;
    // how the comment starts what it says the problem makes of a move
    private static final String PROBLEM = "the problem ";

    // what the suggestion says, for whoever reviews it on the site, and in the problem's history
    // once it is approved: a summary a person reads in one go. which moves work where, what the
    // problem makes of them there, and how far to trust it. the lines added are not in it: the
    // site shows them node by node beside the comment, and written out they were a wall of
    // moves nobody read (gp-59938's ran to 30 lines). positions where the same moves work share
    // a sentence, the shallowest first: a move that works at one position often does at the
    // ones its line transposes to, and deeper on the same line. one paragraph, since not every
    // place the site shows it keeps line breaks
    public String comment() {
        List<String> said = new ArrayList<>();
        List<Place> byDepth = new ArrayList<>();
        for (Place p : places) if (p.moves != null && !p.moves.isEmpty()) byDepth.add(p);
        if (!byDepth.isEmpty()) {
            SgfEdit was = SgfEdit.parse(originalSgf);
            String solver = solver(was);
            byDepth.sort(Comparator.comparingInt(p -> p.at.size()));
            Map<Set<String>, List<Place>> groups = new LinkedHashMap<>();
            for (Place p : byDepth) groups.computeIfAbsent(new HashSet<>(p.moves), k -> new ArrayList<>()).add(p);
            int more = 0;
            for (List<Place> g : groups.values()) {
                if (said.size() < SHOWN_GROUPS) said.add(sentence(g, was, solver));
                else more += g.size();
            }
            if (more > 0) said.add("Other moves work too at " + more + " more position" + (more == 1 ? "" : "s") + ".");
        }
        Confidence c = confidence();
        said.add("Found by autoprob, an automated checker" + (c == null ? "" : " (confidence: " + c.label + ", " + c.low + "-" + c.high + "%)") + ".");
        return String.join(" ", said);
    }

    // the comment's sentence for the positions where the same moves work: one position is said
    // in full ("After B S19, W T19, Black's T17 works too, with the same result as S17."), two
    // side by side, and of more the first ones with a count of the rest
    private String sentence(List<Place> group, SgfEdit was, String solver) {
        Place first = group.get(0);
        boolean one = first.moves.size() == 1;
        // a line added by hand can start with the opponent's move: an answer to it
        boolean solvers = first.moves.get(0).startsWith(solver);
        String claim = (first.moves.get(0).startsWith("B") ? "Black" : "White") + "'s " + list(bare(points(first.moves)))
                + (solvers ? (one ? " works too" : " work too") : (one ? " is answered too" : " are answered too"));
        if (group.size() == 1) {
            String wrong = wrong(first), same = same(first), later = solvers ? later(first, was) : null;
            return (first.at.isEmpty() ? "At the start" : "After " + String.join(", ", points(first.at))) + ", " + claim
                    + (wrong == null ? "" : " (" + wrong + ")") + (same == null ? "" : ", with the " + same)
                    + (later == null ? "" : "; " + later) + ".";
        }
        List<String> where = new ArrayList<>();
        for (Place p : group) {
            List<String> notes = new ArrayList<>();
            String same = same(p), wrong = wrong(p), later = solvers ? later(p, was) : null;
            if (same != null) notes.add(same);
            // "the problem has it as wrong and plays it a move later"
            if (wrong != null && later != null) notes.add(wrong + " and " + later.substring(PROBLEM.length()));
            else if (wrong != null || later != null) notes.add(wrong != null ? wrong : later);
            where.add((p.at.isEmpty() ? "at the start" : "after " + String.join(", ", points(p.at)))
                    + (notes.isEmpty() ? "" : " (" + String.join(", ", notes) + ")"));
        }
        if (where.size() == 2) return claim + " " + where.get(0) + " and " + where.get(1) + ".";
        // the moves to a position have commas of their own, so the positions are set apart by more
        int shown = where.size() <= SHOWN_PLACES ? where.size() : SHOWN_PLACES - 1;
        return claim + " at " + where.size() + " positions: " + String.join("; ", where.subList(0, shown))
                + (shown < where.size() ? "; and " + (where.size() - shown) + " more" : "") + ".";
    }

    // "same result as J13": the moves the problem accepts at the position, which the missing
    // ones do as well as. null when it is not known what the problem accepts there (a position
    // of a line added by hand)
    private String same(Place p) {
        return p.accepted == null || p.accepted.isEmpty() ? null : "same result as " + list(bare(points(p.accepted)));
    }

    // "the problem has it as wrong": the missing moves the problem has there on a line that is
    // not correct, by name unless they are all of them. null with none
    private String wrong(Place p) {
        if (p.markedWrong == null || p.markedWrong.isEmpty()) return null;
        return PROBLEM + "has " + them(p.markedWrong, p.moves) + " as wrong";
    }

    // "the problem plays it a move later": the missing moves the problem plays itself further
    // down a correct line from the position, so that the suggestion is another order of its own
    // moves. a move later when it is the solver's very next move there, after an accepted move
    // and the answer to it. null with none
    private String later(Place p, SgfEdit was) {
        SgfEdit.SgfNode at = was.at(p.at);
        if (at == null) return null;
        List<String> moves = new ArrayList<>();
        boolean next = true;
        for (String m : p.moves) {
            int depth = playedBelow(at, m, 0);
            if (depth == 0) continue;
            moves.add(m);
            next &= depth == 3;
        }
        return moves.isEmpty() ? null : PROBLEM + "plays " + them(moves, p.moves) + (next ? " a move later" : " later in the line");
    }

    // how many moves below the node the problem first plays the move on a correct line; 0 when
    // it does not
    private static int playedBelow(SgfEdit.SgfNode node, String move, int depth) {
        int first = 0;
        for (SgfEdit.SgfNode c : node.children()) {
            if (!c.leadsRight()) continue;
            int found = move.equals(c.move()) ? depth + 1 : playedBelow(c, move, depth + 1);
            if (found > 0 && (first == 0 || found < first)) first = found;
        }
        return first;
    }

    // some of a position's moves as a sentence names them: "it" or "them" when they are all of
    // the moves, else each by its point
    private String them(List<String> some, List<String> all) {
        if (new HashSet<>(some).containsAll(all)) return all.size() == 1 ? "it" : "them";
        return list(bare(points(some)));
    }

    // "K13", "K13 and J11", "K13, J11 and H12"
    private static String list(List<String> items) {
        if (items.size() < 2) return String.join("", items);
        return String.join(", ", items.subList(0, items.size() - 1)) + " and " + items.get(items.size() - 1);
    }

    // the color the problem has the solver play, B or W, from its first move
    String solver() {
        return solver(SgfEdit.parse(originalSgf));
    }

    private static String solver(SgfEdit problem) {
        for (SgfEdit.SgfNode c : problem.root().children()) {
            if (c.move() != null) return c.move().substring(0, 1);
        }
        return "B";
    }

    // the suggestion as edited by hand in review: the sgf given, with its places worked out
    // again from the lines it adds, each a path from the start through a node the problem
    // lacks to a node marked right. a line goes to the deepest of the draft's own places on
    // its way whose missing move it starts with, keeping what the finder knew there (the moves
    // the problem accepts, the level, how sure), or else to the position before its first
    // added node
    public SuggestionDraft edited(String sgf) {
        SuggestionDraft d = new SuggestionDraft();
        d.problemId = problemId;
        d.problem = problem;
        d.difficulty = difficulty;
        d.boardSize = boardSize;
        d.dx = dx;
        d.dy = dy;
        d.originalSgf = originalSgf;
        d.suggestedSgf = sgf;
        d.version = version;
        d.created = created;
        d.unfinished = unfinished;
        SgfEdit was = SgfEdit.parse(originalSgf);
        List<List<String>> lines = new ArrayList<>();
        List<Integer> firsts = new ArrayList<>();
        d.addedNodes = addedLines(SgfEdit.parse(sgf).root(), was.root(), new ArrayList<>(), -1, lines, firsts);
        // the draft's places first, in their order, then any new ones
        Map<List<String>, Place> byAt = new LinkedHashMap<>();
        for (Place p : places) {
            Place q = new Place();
            q.at = p.at;
            q.accepted = p.accepted;
            q.level = p.level;
            byAt.put(p.at, q);
        }
        for (int i = 0; i < lines.size(); i++) {
            List<String> path = lines.get(i);
            int first = firsts.get(i);
            Place home = null;
            for (Place p : places) {
                int n = p.at.size();
                if (n <= first && path.subList(0, n).equals(p.at) && p.moves.contains(path.get(n))
                        && (home == null || n > home.at.size())) home = p;
            }
            List<String> at = home != null ? home.at : new ArrayList<>(path.subList(0, first));
            Place q = byAt.computeIfAbsent(at, a -> {
                Place p = new Place();
                p.at = a;
                return p;
            });
            List<String> line = new ArrayList<>(path.subList(at.size(), path.size()));
            q.lines.add(line);
            if (!q.moves.contains(line.get(0))) q.moves.add(line.get(0));
        }
        String solver = solver();
        for (Place q : byAt.values()) {
            if (q.lines.isEmpty()) continue;
            // the draft's own moves and lines in its order, the ones added by hand after them
            for (Place p : places) {
                if (!p.at.equals(q.at)) continue;
                q.moves.sort(Comparator.comparingInt(m -> rank(p.moves, m)));
                q.lines.sort(Comparator.comparingInt(l -> rank(p.lines, l)));
                // a line stopped short still says so, unless it was taken on or cut back by hand
                if (p.cut != null) for (MissingVariationFinder.Cut c : p.cut) if (q.lines.contains(c.line)) q.cut.add(c);
                // how sure: the least sure of the draft's own moves still there. a draft made
                // before each move's was kept has only the place's, which holds while its moves do
                if (p.confidences == null || p.confidences.isEmpty()) {
                    if (new HashSet<>(q.moves).equals(new HashSet<>(p.moves))) q.confidence = p.confidence;
                    continue;
                }
                for (String m : q.moves) if (p.confidences.containsKey(m)) q.confidences.put(m, p.confidences.get(m));
                q.confidence = q.confidences.values().stream().min(Comparator.comparingInt(c -> c.low)).orElse(null);
            }
            // a solver's move the problem has there, on a line that is not correct, it has as wrong
            SgfEdit.SgfNode at = was.at(q.at);
            for (String m : q.moves) {
                SgfEdit.SgfNode c = at == null ? null : at.child(m);
                if (m.startsWith(solver) && c != null && !c.leadsRight()) q.markedWrong.add(m);
            }
            d.places.add(q);
        }
        d.comment = d.comment();
        return d;
    }

    private static <T> int rank(List<T> list, T x) {
        int i = list.indexOf(x);
        return i < 0 ? Integer.MAX_VALUE : i;
    }

    // each path from the start to a node marked right through a node the original lacks, with
    // where on it the first such node is; how many nodes the original lacks
    private static int addedLines(SgfEdit.SgfNode now, SgfEdit.SgfNode was, List<String> path, int first,
                                  List<List<String>> lines, List<Integer> firsts) {
        int added = 0;
        for (SgfEdit.SgfNode c : now.children()) {
            SgfEdit.SgfNode w = was == null ? null : was.child(c.move());
            path.add(c.move());
            int f = first >= 0 ? first : w == null ? path.size() - 1 : -1;
            if (w == null) added++;
            if (f >= 0 && c.right()) {
                lines.add(new ArrayList<>(path));
                firsts.add(f);
            }
            added += addedLines(c, w, path, f, lines, firsts);
            path.remove(path.size() - 1);
        }
        return added;
    }

    // what the site takes, with the comment as it stands after review
    public JsonObject payload(String comment) {
        JsonObject body = new JsonObject();
        body.addProperty("problemId", problemId);
        body.addProperty("comment", comment);
        body.addProperty("originalSgf", originalSgf);
        body.addProperty("suggestedSgf", suggestedSgf);
        return body;
    }

    // why the site's suggestions on the problem stand in the way of this one, or null: one
    // that is open, since approving either would undo the other (unless force), or one made
    // before, approved or rejected, that has a line of this one already
    public String blockedBy(GoproblemsSite site, boolean force) throws Exception {
        JsonArray entries = site.suggestions(problemId);
        for (JsonElement e : entries) {
            JsonObject s = e.getAsJsonObject();
            String sid = s.get("id").getAsString();
            String status = s.has("status") && !s.get("status").isJsonNull() ? s.get("status").getAsString() : "?";
            if (status.equals("open") && !force) return "suggestion #" + sid + " is open on the problem";
            JsonObject full = site.suggestion(Integer.parseInt(sid));
            JsonElement sgf = full == null ? null : full.get("suggestedSgf");
            if (sgf == null || sgf.isJsonNull()) continue;
            SgfEdit theirs = SgfEdit.parse(sgf.getAsString());
            for (Place p : places) {
                for (List<String> l : p.lines) {
                    if (theirs.has(p.at, l)) return "suggestion #" + sid + " (" + status + ") has " + String.join(" ", points(l)) + " already";
                }
            }
        }
        return null;
    }

    // whether two sgfs are the same problem: the same tree, node for node, but for the
    // difficulty our downloads add to the root
    static boolean sameProblem(String site, String local) {
        return SgfEdit.parse(site).write().equals(SgfEdit.parse(local.replaceFirst("DI\\[[^\\]]*\\]", "")).write());
    }

    // moves the finder played on 19x19 ("B R19"), as sgf moves on the problem's own board ("B ka")
    static List<String> onBoard(List<String> moves, SmallBoard.Embedded board) {
        List<String> out = new ArrayList<>();
        for (String m : moves) {
            Point p = Intersection.gtp2point(m.substring(2));
            int x = p.x - board.dx(), y = p.y - board.dy();
            if (x < 0 || y < 0 || x >= board.size() || y >= board.size()) {
                throw new IllegalArgumentException(m + " is off the problem's " + board.size() + "x" + board.size() + " board");
            }
            out.add(m.charAt(0) + " " + (char) ('a' + x) + (char) ('a' + y));
        }
        return out;
    }

    // sgf moves as a player reads them on the problem's board ("B L13")
    public List<String> points(List<String> moves) {
        List<String> out = new ArrayList<>();
        for (String m : moves) {
            int x = m.charAt(2) - 'a', y = m.charAt(3) - 'a';
            out.add(m.charAt(0) + " " + COLUMNS.charAt(x) + (boardSize - y));
        }
        return out;
    }

    private static List<String> bare(List<String> points) {
        return points.stream().map(p -> p.substring(2)).toList();
    }
}
