package autoprob.fromgame;

import java.awt.Point;
import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import autoprob.go.Intersection;

// whether a problem cut from a game is on goproblems.com already, asked before a tree is made
// of it: a tree takes twenty minutes, and a problem the site has is not wanted a second time.
//
// the site's own test for that is a signature, the exact square of stones round the correct
// first move, and it misses a problem that is the same in all but a stone or two: the second
// problem made here (2010-02-23-290) shares no signature with site problem 47714 beyond the
// 3x3, and is that problem. so the site is only asked for the problems closest to the stones
// near the first move (similar-percentage: the problems that share the 3x3 round it, by their
// share of matching stones), and each of those is read and held against the cut here.
//
// a site problem is laid over the cut at the first move, in the best of the eight ways a
// board can be turned and mirrored, the sides taken by who is to solve and not by color.
// what is measured: how many of its stones are the cut's, as a share of the stones of the
// smaller of the two (a site problem often shows a third of the wall a cut has), and at how
// many points the 5x5 and the 9x9 round the first move differ, the edges of the board
// counting. then the correct lines of its tree are played on the cut and read by katago,
// for the problems near enough (most stones shared, the 5x5 close). it is the cut's twin when
//
// - it is the same fight and every correct line of its tree works on the cut, with an
//   answer to a move of the opponent's in at least one of them. "stones" when it is the
//   position itself besides (nearly every stone shared, the 5x5 the same and the 9x9 all
//   but the same), "answers" when it is another position; or
// - it has no line to read, one move and no more, and is the position itself. such a
//   problem gives no other evidence.
//
// the stones alone do not make a twin where there are lines to read: site problem 51713 has
// 23 of its 25 stones in the cut of 2010-01-24-9_m138, the same 5x5 and a 9x9 three points
// off, and not one of its five lines can be played there. A shared short sequence alone
// can also be a common tactic in a different fight. Compare the wider board and the
// stones at stake as well. A smaller presentation may omit much of the group: 47714
// has only 5 of the 12 at stake in its twin, but the surrounding positions agree.
//
// nothing of the game goes to the site: the stones within a few lines of the first move and
// the first move, no names, no key. a site that cannot be asked leaves a note and nothing
// else. the problems read are kept in a folder (fromgame.twins_cache) and not asked for again.
public class SiteTwins {
    // reads a line of moves on the cut alone, the solver's move first: "works", "fails",
    // "unclear", or "-" when a move of it cannot be played there
    public interface Lines {
        String read(String[] moves) throws Exception;
    }

    public static class Twin {
        public int id;
        public String url, rank, genre;
        public Double percent;      // the site's own share of matching stones
        public boolean sandbox;
        public int size, stones;    // its board and how many stones it has
        public int common;          // of them the cut's, laid over at the first move
        public double share;        // that, of the stones of the smaller of the two
        public int stakes, held;    // the cut's stones at stake, and how many of them it has
        public int differ, differWide; // points of the 5x5 and of the 9x9 round the first move that differ
        public String first, theirs; // the cut's first move and its own, which lie on each other
        public int lines, answers;  // its correct lines, and of them the ones that answer a move of the opponent's
        public List<String> here = new ArrayList<>();    // its correct lines as moves on the cut's board
        List<String[]> mapped = new ArrayList<>();       // the same, move by move: null for a line that cannot be played here
        public int read, working;   // of them looked at, and of those the ones that work here
        int answersRead;            // of the ones that work, those with an answer to a move of the opponent's
        public List<String> failing = new ArrayList<>(); // the ones that do not, with what came of them
        public boolean more;        // it has more lines than were read
        // "stones": the position itself. "answers": another position solved the same way.
        // A shared tactic alone has a reason but no duplicate kind.
        public String kind;
        public String why;

        Map<String, Object> row() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("url", url);
            m.put("kind", kind);
            m.put("rank", rank);
            m.put("genre", genre);
            m.put("percent", percent);
            m.put("sandbox", sandbox);
            m.put("size", size);
            m.put("stones", stones);
            m.put("common", common);
            m.put("share", Math.round(share * 100) / 100.0);
            m.put("stakes", stakes);
            m.put("held", held);
            m.put("differ", differ);
            m.put("differWide", differWide);
            m.put("first", first);
            m.put("theirs", theirs);
            m.put("lines", lines);
            m.put("answers", answers);
            m.put("here", here);
            m.put("read", read);
            m.put("working", working);
            m.put("failing", failing);
            m.put("why", why);
            return m;
        }

        // "12 of its 15 stones are the cut's, the 7 at stake among them"
        String shared() {
            return common + " of its " + stones + " stones are the cut's"
                    + (stakes == 0 ? "" : held == stakes ? ", the " + stakes + " at stake among them" : ", " + held + " of the " + stakes + " at stake among them");
        }
    }

    public static class Result {
        public boolean asked;       // the site answered
        public int stones;          // the cut's
        public List<String> firsts = new ArrayList<>();
        public List<Twin> twins = new ArrayList<>(); // the problems the cut is taken to be
        public List<Twin> close = new ArrayList<>(); // every problem looked at, the closest first
        public List<String> notes = new ArrayList<>();
        public long seconds;

        // in a line
        public String said() {
            if (!asked) return "the site was not asked whether it has this problem";
            if (twins.isEmpty()) return "not on the site, as far as its " + close.size() + " closest problems show";
            List<String> ids = new ArrayList<>();
            for (Twin t : twins) ids.add(String.valueOf(t.id));
            return "ON THE SITE ALREADY: problem " + String.join(", ", ids);
        }

        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append("held against the site (first move ").append(String.join(", ", firsts)).append(", ").append(stones).append(" stones): ").append(said())
                    .append(", ").append(seconds).append(" s\n");
            for (Twin t : close) if (t.why != null) sb.append("  ").append(t.why).append("\n  ").append(t.url).append('\n');
            for (String n : notes) sb.append("note: ").append(n).append('\n');
            return sb.toString();
        }

        // the twins as notes for a tree that is made all the same
        public List<String> loud() {
            List<String> out = new ArrayList<>();
            for (Twin t : twins) out.add("ON THE SITE ALREADY: " + t.why + " (" + t.url + ")");
            return out;
        }

        // every problem looked at, for the console
        public String table() {
            StringBuilder sb = new StringBuilder(" id      site%  rank  board  stones  common  of smaller  at stake  5x5  9x9  lines  work here  first there  what\n");
            for (Twin t : close) {
                sb.append(String.format(" %-7d %-6s %-5s %-6d %-7d %-7d %3.0f%%        %-9s %-4d %-4d %-6d %-10s %-12s %s%n", t.id, t.percent == null ? "-" : String.valueOf(t.percent),
                        t.rank == null ? "-" : t.rank, t.size, t.stones, t.common, t.share * 100, t.held + " of " + t.stakes, t.differ, t.differWide, t.lines,
                        t.read == 0 ? "-" : t.working + " of " + t.read + (t.more ? "+" : ""), t.theirs, t.kind == null ? "" : "TWIN (" + t.kind + ")"));
                if (!t.here.isEmpty()) sb.append("           here: ").append(String.join("; ", t.here)).append('\n');
                if (!t.failing.isEmpty()) sb.append("           not working: ").append(String.join("; ", t.failing)).append('\n');
            }
            return sb.toString();
        }

        // for the page and the search's record: the twins, and the closest others
        public Map<String, Object> rows(int others) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("asked", asked);
            m.put("said", said());
            List<Map<String, Object>> tw = new ArrayList<>(), cl = new ArrayList<>();
            for (Twin t : twins) tw.add(t.row());
            for (Twin t : close) {
                if (t.kind != null) continue;
                if (cl.size() >= others) break;
                cl.add(t.row());
            }
            m.put("twins", tw);
            m.put("close", cl);
            m.put("looked", close.size());
            m.put("notes", notes);
            m.put("seconds", seconds);
            return m;
        }
    }

    private final String site;
    private final File cache;
    private final int window, limit, mostFirsts, mostLines, mostRead, stonesDiffer, stonesWide, answersDiffer;
    private final double stonesShare, answersShare;
    private final long delay;
    private final Gson gson = new Gson();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build();

    public SiteTwins(Properties props) {
        String url = props.getProperty("fromgame.site_url", props.getProperty("baseurl", "https://www.goproblems.com/")).trim();
        site = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        cache = new File(props.getProperty("fromgame.twins_cache", "site_problems"));
        window = Integer.parseInt(props.getProperty("fromgame.twins_window", "4"));
        limit = Integer.parseInt(props.getProperty("fromgame.twins_limit", "30"));
        mostFirsts = Integer.parseInt(props.getProperty("fromgame.twins_firsts", "3"));
        mostLines = Integer.parseInt(props.getProperty("fromgame.twins_lines", "12"));
        mostRead = Integer.parseInt(props.getProperty("fromgame.twins_read", "8"));
        stonesShare = Double.parseDouble(props.getProperty("fromgame.twins_stones_share", "0.9"));
        stonesDiffer = Integer.parseInt(props.getProperty("fromgame.twins_stones_differ", "0"));
        stonesWide = Integer.parseInt(props.getProperty("fromgame.twins_stones_wide", "4"));
        answersShare = Double.parseDouble(props.getProperty("fromgame.twins_answers_share", "0.7"));
        answersDiffer = Integer.parseInt(props.getProperty("fromgame.twins_answers_differ", "4"));
        delay = Long.parseLong(props.getProperty("api.delay_ms", "200"));
    }

    public static boolean on(Properties props) {
        return Boolean.parseBoolean(props.getProperty("fromgame.twins", "true"));
    }

    // the cut's stones as the problem shows them, by point
    public static int[][] stones(Extraction e) {
        int[][] out = new int[19][19];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) out[x][y] = e.drawn(x, y);
        return out;
    }

    // ours: the cut's stones. stakes: the ones at stake. firsts: its first moves that work.
    // lines: reads a line on the cut, or null when there is no engine to ask (then no problem
    // is a twin by its answers)
    public Result find(int[][] ours, int solver, List<Point> stakes, List<String> firsts, Lines lines) {
        long started = System.currentTimeMillis();
        Result out = new Result();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) if (ours[x][y] != Intersection.EMPTY) out.stones++;
        List<Point> at = new ArrayList<>();
        for (String f : firsts) {
            if (f == null || f.equalsIgnoreCase("pass") || at.size() >= mostFirsts) continue;
            at.add(Intersection.gtp2point(f));
            out.firsts.add(f);
        }
        if (at.isEmpty()) {
            out.notes.add("no first move to hold the cut against the site's problems by");
            return out;
        }
        // the problems the site has closest to the stones round each first move
        Map<Integer, Double> entries = new LinkedHashMap<>();
        try {
            for (Point f : at) {
                JsonObject body = new JsonObject();
                body.addProperty("pattern", pattern(ours, solver, f));
                body.add("excludedIds", new JsonArray());
                body.addProperty("limit", limit);
                JsonObject answer = gson.fromJson(call("/api/v2/problems/similar-percentage", body.toString()), JsonObject.class);
                if (answer == null || !answer.has("entries") || !answer.get("entries").isJsonArray()) continue;
                for (JsonElement el : answer.getAsJsonArray("entries")) {
                    JsonObject o = el.getAsJsonObject();
                    Double pct = o.has("matchPercentage") && !o.get("matchPercentage").isJsonNull() ? o.get("matchPercentage").getAsDouble() : null;
                    entries.putIfAbsent(o.get("id").getAsInt(), pct);
                }
            }
            out.asked = true;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            out.notes.add("the site could not be asked whether it has this problem (" + said(ex) + ")");
            out.seconds = (System.currentTimeMillis() - started) / 1000;
            return out;
        }
        int unread = 0;
        for (Map.Entry<Integer, Double> en : entries.entrySet()) {
            try {
                JsonObject p = problem(en.getKey());
                if (p == null || !p.has("sgf") || p.get("sgf").isJsonNull()) {
                    unread++;
                    continue;
                }
                // a problem taken off the site is no reason to pass a new one over
                if (p.has("alive") && p.get("alive").isJsonPrimitive() && !p.get("alive").getAsBoolean()) continue;
                Twin t = lay(ours, solver, stakes, at, new SiteProblem(p.get("sgf").getAsString()));
                if (t == null) continue;
                t.id = en.getKey();
                t.url = site + "/problems/" + t.id;
                t.percent = en.getValue();
                t.rank = rank(p);
                t.genre = p.has("genre") && p.get("genre").isJsonPrimitive() ? p.get("genre").getAsString() : null;
                t.sandbox = p.has("sandbox") && p.get("sandbox").isJsonPrimitive() && p.get("sandbox").getAsBoolean();
                out.close.add(t);
            } catch (Exception ex) {
                if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    break;
                }
                unread++;
            }
        }
        if (unread > 0) out.notes.add(unread + " of the site's " + entries.size() + " closest problems could not be read");

        // Spend the reading budget on possible duplicates first. Other similar
        // shapes are informative, but leaving them unread cannot hide a twin.
        List<Twin> near = new ArrayList<>();
        for (Twin t : out.close) if (near(t)) near.add(t);
        near.sort(Comparator.comparing((Twin t) -> !sameFight(t))
                .thenComparingInt(t -> t.differ).thenComparingDouble(t -> -t.share));
        long possible = near.stream().filter(this::sameFight).count();
        int reads = 0;
        for (Twin t : near) {
            if (lines == null || reads >= mostRead) break;
            reads++;
            try {
                read(t, firsts, lines);
            } catch (Exception ex) {
                if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
                out.notes.add("the lines of site problem " + t.id + " could not be read on the cut (" + said(ex) + ")");
                t.read = t.working = t.answersRead = 0;
                t.failing.clear();
            }
        }
        long pending = possible - reads;
        if (pending > 0) {
            out.notes.add(pending + (pending == 1 ? " possible duplicate remains unread" : " possible duplicates remain unread")
                    + (lines == null ? "" : " (fromgame.twins_read)"));
        }
        // the lines decide wherever there are any: site problem 51713 has all but two of its
        // stones in the cut of 2010-01-24-9_m138 and the same 5x5 round the first move, and
        // not one of its five lines can be played there. a problem that has none to read (one
        // move and no more), or whose lines were not read, is a twin as the position itself
        for (Twin t : out.close) {
            boolean position = itself(t), worked = t.read > 0 && t.working == t.read;
            String linesSaid = t.read == 0 ? null : (t.more ? "the " + t.read + " of its " + t.lines + " correct lines that were read all work"
                    : t.read == 1 ? "its correct line works" : t.read == 2 ? "both its correct lines work" : "its " + t.read + " correct lines all work")
                    + " on the cut (" + String.join("; ", t.here.subList(0, t.read)) + ")";
            if (position && (t.read == 0 || worked)) {
                t.kind = "stones";
                t.why = "site problem " + t.id + " is this position: " + t.shared() + ", laid over at " + t.first + ", round the first move the 5x5 "
                        + (t.differ == 0 ? "is the same" : "differs at " + t.differ + " point" + (t.differ == 1 ? "" : "s")) + " and the 9x9 "
                        + (t.differWide == 0 ? (t.differ == 0 ? "too" : "no further") : "differs at " + t.differWide + " point" + (t.differWide == 1 ? "" : "s"))
                        + (linesSaid == null ? (t.answers == 0 ? " (it has one move and no line to read)" : " (its lines were not read)") : ", and " + linesSaid);
            } else if (worked && t.answersRead > 0 && !sameFight(t)) {
                t.why = "Shared tactic with site problem " + t.id + ". " + t.shared()
                        + ". The wider position differs at " + t.differWide + " points.";
            } else if (worked && t.answersRead > 0) {
                t.kind = "answers";
                t.why = "site problem " + t.id + " is solved the same way: " + t.shared() + ", laid over at " + t.first
                        + " (the 5x5 round the first move differs at " + t.differ + " point" + (t.differ == 1 ? "" : "s") + "), and " + linesSaid;
            }
        }

        out.close.sort(Comparator.comparingInt((Twin t) -> "stones".equals(t.kind) ? 0 : t.kind != null ? 1 : t.why != null ? 2 : 3)
                .thenComparingDouble(t -> -t.share).thenComparingInt(t -> t.differ));
        for (Twin t : out.close) if (t.kind != null) out.twins.add(t);
        out.seconds = (System.currentTimeMillis() - started) / 1000;
        return out;
    }

    // near enough to be the position itself, by its stones alone
    private boolean itself(Twin t) {
        return t.share >= stonesShare && t.differ <= stonesDiffer && t.differWide <= stonesWide;
    }

    // near enough for its lines to be read
    private boolean near(Twin t) {
        return t.answers > 0 && t.share >= answersShare && t.differ <= answersDiffer;
    }

    // A common tactic in a small part of a much larger fight is insufficient
    // evidence. Require either half the stones at stake or the configured
    // share of agreement across the wider square (including board edges).
    private boolean sameFight(Twin t) {
        int width = 2 * window + 1;
        return itself(t) || 2 * t.held >= t.stakes || 1.0 - (double) t.differWide / (width * width) >= answersShare;
    }

    // the site problem's correct lines read on the cut. a line of one move that is a first
    // move of the cut's is known to work: the check has tried it
    private void read(Twin t, List<String> firsts, Lines lines) throws Exception {
        int n = 0;
        for (String[] line : t.mapped) {
            if (n >= mostLines) {
                t.more = true;
                break;
            }
            n++;
            String said = line == null ? "-" : line.length == 1 && firsts.contains(line[0]) ? "works" : lines.read(line);
            t.read++;
            if (line != null && line.length > 1 && "works".equals(said)) t.answersRead++;
            if ("works".equals(said)) t.working++;
            else t.failing.add(t.here.get(n - 1) + ("-".equals(said) ? " (cannot be played here)" : " (" + said + ")"));
        }
    }

    // a site problem laid over the cut the best way: over each of the cut's first moves at each
    // of its own correct first moves, turned and mirrored the eight ways. the best is the one
    // near enough to be the position itself, then the one near enough to have its lines read,
    // then the one with most stones in common
    private Twin lay(int[][] ours, int solver, List<Point> stakes, List<Point> firsts, SiteProblem theirs) {
        int n = 0;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) if (ours[x][y] != Intersection.EMPTY) n++;
        Twin best = null;
        long bestKey = Long.MIN_VALUE;
        for (SiteProblem.Tn k : theirs.root.kids) {
            if (k.move == null || !k.right()) continue;
            for (Point f : firsts) {
                for (int t = 0; t < 8; t++) {
                    Twin w = new Twin();
                    Set<Point> shared = new HashSet<>();
                    for (Map.Entry<Point, Integer> s : theirs.stones.entrySet()) {
                        Point o = over(s.getKey(), k.move, f, t);
                        if (o.x < 0 || o.y < 0 || o.x >= 19 || o.y >= 19 || ours[o.x][o.y] == Intersection.EMPTY) continue;
                        if ((ours[o.x][o.y] == solver) == (s.getValue() == k.color)) shared.add(o);
                    }
                    w.size = theirs.size;
                    w.stones = theirs.stones.size();
                    w.common = shared.size();
                    w.share = (double) w.common / Math.max(1, Math.min(w.stones, n));
                    w.stakes = stakes == null ? 0 : stakes.size();
                    if (stakes != null) for (Point s : stakes) if (shared.contains(s)) w.held++;
                    w.differ = differ(ours, solver, theirs, k, f, t, 2);
                    w.differWide = differ(ours, solver, theirs, k, f, t, window);
                    w.first = Intersection.toGTPloc(f.x, f.y, 19);
                    w.theirs = name(k.move, theirs.size);
                    // its correct lines on the cut's board
                    int playable = 0;
                    Set<String> seen = new LinkedHashSet<>();
                    for (List<SiteProblem.Tn> line : theirs.lines) {
                        List<String> names = new ArrayList<>();
                        boolean ok = true;
                        for (int i = 0; i < line.size(); i++) {
                            SiteProblem.Tn m = line.get(i);
                            // the sides take turns, the solver first
                            if (m.move == null || (m.color == k.color) != (i % 2 == 0)) {
                                ok = false;
                                break;
                            }
                            Point o = over(m.move, k.move, f, t);
                            if (o.x < 0 || o.y < 0 || o.x >= 19 || o.y >= 19) {
                                ok = false;
                                break;
                            }
                            names.add(Intersection.toGTPloc(o.x, o.y, 19));
                        }
                        String key = ok ? String.join(" ", names) : line(line, theirs.size) + " there";
                        if (!seen.add(key)) continue;
                        if (line.size() > 1) w.answers++;
                        if (ok) playable++;
                        w.mapped.add(ok ? names.toArray(new String[0]) : null);
                        w.here.add(key);
                    }
                    w.lines = w.mapped.size();
                    int match = itself(w) ? 3 : !near(w) ? 0 : sameFight(w) ? 2 : 1;
                    long key = match * 1_000_000_000L + w.common * 1_000_000L + (99 - Math.min(99, w.differ)) * 10_000L + Math.min(9_999, playable);
                    if (key <= bestKey) continue;
                    bestKey = key;
                    best = w;
                }
            }
        }
        return best;
    }

    // a point of the site problem's board on the cut's: its place from the problem's first
    // move (g), turned the t-th way, from the cut's first move (f)
    private static Point over(Point q, Point g, Point f, int t) {
        int dx = q.x - g.x, dy = q.y - g.y;
        if (t >= 4) {
            int h = dx;
            dx = dy;
            dy = h;
        }
        if ((t & 1) != 0) dx = -dx;
        if ((t & 2) != 0) dy = -dy;
        return new Point(f.x + dx, f.y + dy);
    }

    // at how many points of the square of so many lines round the first move the two differ:
    // off the board, empty, a stone of the solver's, a stone of the opponent's
    private static int differ(int[][] ours, int solver, SiteProblem theirs, SiteProblem.Tn k, Point f, int t, int lines) {
        int n = 0;
        for (int ex = -lines; ex <= lines; ex++)
            for (int ey = -lines; ey <= lines; ey++) {
                Point q = new Point(k.move.x + ex, k.move.y + ey), o = over(q, k.move, f, t);
                int a = o.x < 0 || o.y < 0 || o.x >= 19 || o.y >= 19 ? -1 : ours[o.x][o.y] == Intersection.EMPTY ? 0 : ours[o.x][o.y] == solver ? 1 : 2;
                Integer s = theirs.stones.get(q);
                int b = q.x < 0 || q.y < 0 || q.x >= theirs.size || q.y >= theirs.size ? -1 : s == null ? 0 : s == k.color ? 1 : 2;
                if (a != b) n++;
            }
        return n;
    }

    // the stones within a few lines of the first move, with the first move as the answer:
    // what the site is asked with
    private String pattern(int[][] ours, int solver, Point f) {
        StringBuilder ab = new StringBuilder(), aw = new StringBuilder();
        for (int y = 0; y < 19; y++)
            for (int x = 0; x < 19; x++) {
                if (ours[x][y] == Intersection.EMPTY || Math.max(Math.abs(x - f.x), Math.abs(y - f.y)) > window) continue;
                (ours[x][y] == Intersection.BLACK ? ab : aw).append('[').append((char) ('a' + x)).append((char) ('a' + y)).append(']');
            }
        char c = solver == Intersection.BLACK ? 'B' : 'W';
        return "(;SZ[19]" + (ab.length() > 0 ? "AB" + ab : "") + (aw.length() > 0 ? "AW" + aw : "") + "PL[" + c + "](;" + c + "[" + (char) ('a' + f.x) + (char) ('a' + f.y) + "]C[RIGHT]))";
    }

    // a problem of the site's by its id, as the site gives it: from the folder when it was
    // read before. null when the site has none
    private JsonObject problem(int id) throws Exception {
        File kept = new File(cache, id + ".json");
        if (kept.isFile()) return gson.fromJson(Files.readString(kept.toPath(), StandardCharsets.UTF_8), JsonObject.class);
        if (delay > 0) Thread.sleep(delay);
        String body = call("/api/v2/problems/" + id, null);
        if (body == null) return null;
        JsonObject p = gson.fromJson(body, JsonObject.class);
        if (p != null && p.has("sgf")) {
            if (!cache.isDirectory() && !cache.mkdirs()) throw new java.io.IOException("cannot make " + cache);
            Files.write(kept.toPath(), body.getBytes(StandardCharsets.UTF_8));
        }
        return p;
    }

    // a call of the site's public api: the answer's text, null for a problem that is not there
    private String call(String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(site + path)).timeout(Duration.ofSeconds(60)).header("Accept", "application/json");
        if (body == null) b.GET();
        else b.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (body == null && (r.statusCode() == 404 || r.statusCode() == 403 || r.statusCode() == 410)) return null;
        if (r.statusCode() / 100 != 2) throw new java.io.IOException("http " + r.statusCode() + " from " + path);
        return r.body();
    }

    private static String said(Exception ex) {
        String m = ex.getMessage();
        return ex.getClass().getSimpleName() + (m == null || m.isBlank() ? "" : ": " + m.split("\n")[0]);
    }

    // 5 kyu as 5k
    private static String rank(JsonObject p) {
        if (!p.has("rank") || !p.get("rank").isJsonObject()) return null;
        JsonObject r = p.getAsJsonObject("rank");
        if (!r.has("value") || !r.get("value").isJsonPrimitive() || !r.has("unit") || !r.get("unit").isJsonPrimitive()) return null;
        String unit = r.get("unit").getAsString();
        return r.get("value").getAsInt() + (unit.isEmpty() ? "" : unit.substring(0, 1).toLowerCase());
    }

    private static String name(Point p, int size) {
        return "ABCDEFGHJKLMNOPQRST".charAt(Math.max(0, Math.min(18, p.x))) + String.valueOf(size - p.y);
    }

    private static String line(List<SiteProblem.Tn> line, int size) {
        List<String> names = new ArrayList<>();
        for (SiteProblem.Tn m : line) names.add(m.move == null ? "pass" : name(m.move, size));
        return String.join(" ", names);
    }

    // a problem of the site's as its sgf gives it: the board's size, the stones it starts with,
    // and the tree. its own small reader: the stones stay where they are on a board of any
    // size, and no move is played
    static class SiteProblem {
        static class Tn {
            final Map<String, List<String>> props = new LinkedHashMap<>();
            final List<Tn> kids = new ArrayList<>();
            int color;  // of the node's move, or 0
            Point move; // null for none and for a pass

            boolean marked() {
                for (String c : props.getOrDefault("C", List.of())) if (c.contains("RIGHT")) return true;
                return false;
            }

            // whether a correct line goes through the node
            boolean right() {
                if (marked()) return true;
                for (Tn k : kids) if (k.right()) return true;
                return false;
            }
        }

        final String sgf;
        int at;
        int size = 19;
        final Map<Point, Integer> stones = new LinkedHashMap<>();
        Tn root;
        // the correct lines: the moves down to every node marked RIGHT, each ending with a
        // move of the solver's (a line that ends on the opponent's move is read with the
        // solver to move, and such a reading says nothing sure)
        final List<List<Tn>> lines = new ArrayList<>();

        SiteProblem(String sgf) {
            this.sgf = sgf;
            while (at < sgf.length() && sgf.charAt(at) != '(') at++;
            at++;
            root = seq();
            if (root == null) root = new Tn();
            List<String> sz = root.props.get("SZ");
            if (sz != null && !sz.isEmpty()) {
                try {
                    size = Integer.parseInt(sz.get(0).split(":")[0].trim());
                } catch (NumberFormatException ex) {
                    size = 19;
                }
            }
            moves(root);
            setup(root);
            // some files put the stones in a node of their own after the first: the tree
            // starts where the moves do
            while (root.kids.size() == 1 && root.kids.get(0).color == 0) {
                root = root.kids.get(0);
                setup(root);
            }
            for (Tn k : root.kids) walk(k, new ArrayList<>());
        }

        private static Point point(String v) {
            return new Point(v.charAt(0) - 'a', v.charAt(1) - 'a');
        }

        // the stones a node puts on the board
        private void setup(Tn n) {
            for (String[] tag : new String[][]{{"AB", "B"}, {"AW", "W"}}) {
                int color = tag[1].equals("B") ? Intersection.BLACK : Intersection.WHITE;
                for (String v : n.props.getOrDefault(tag[0], List.of())) {
                    if (v.length() == 2) stones.put(point(v), color);
                    else if (v.length() == 5 && v.charAt(2) == ':') {
                        // a rectangle of points
                        Point a = point(v.substring(0, 2)), b = point(v.substring(3));
                        for (int x = Math.min(a.x, b.x); x <= Math.max(a.x, b.x); x++)
                            for (int y = Math.min(a.y, b.y); y <= Math.max(a.y, b.y); y++) stones.put(new Point(x, y), color);
                    }
                }
            }
        }

        private void moves(Tn n) {
            for (String[] tag : new String[][]{{"B", "B"}, {"W", "W"}}) {
                List<String> v = n.props.get(tag[0]);
                if (v == null || v.isEmpty()) continue;
                n.color = tag[1].equals("B") ? Intersection.BLACK : Intersection.WHITE;
                if (v.get(0).length() == 2) {
                    Point p = point(v.get(0));
                    if (p.x >= 0 && p.y >= 0 && p.x < size && p.y < size) n.move = p;
                }
                break;
            }
            for (Tn k : n.kids) moves(k);
        }

        private void walk(Tn n, List<Tn> path) {
            if (!n.right()) return;
            List<Tn> here = new ArrayList<>(path);
            if (n.color != 0) here.add(n);
            if (n.marked() && !here.isEmpty()) {
                List<Tn> line = new ArrayList<>(here);
                int solver = line.get(0).color;
                while (line.size() > 1 && line.get(line.size() - 1).color != solver) line.remove(line.size() - 1);
                lines.add(line);
            }
            for (Tn k : n.kids) walk(k, here);
        }

        // a sequence of nodes, each the child of the one before, with the variations that follow
        // it hanging on its last
        private Tn seq() {
            Tn first = null, last = null;
            List<Tn> kids = new ArrayList<>();
            while (at < sgf.length()) {
                char c = sgf.charAt(at);
                if (c == ';') {
                    at++;
                    Tn n = node();
                    if (last == null) first = n;
                    else last.kids.add(n);
                    last = n;
                } else if (c == '(') {
                    at++;
                    Tn k = seq();
                    if (k != null) kids.add(k);
                } else if (c == ')') {
                    at++;
                    break;
                } else {
                    at++;
                }
            }
            if (last != null) last.kids.addAll(kids);
            else if (!kids.isEmpty()) {
                first = new Tn();
                first.kids.addAll(kids);
            }
            return first;
        }

        private Tn node() {
            Tn n = new Tn();
            while (at < sgf.length()) {
                char c = sgf.charAt(at);
                if (c == ';' || c == '(' || c == ')') break;
                if (!Character.isLetter(c)) {
                    at++;
                    continue;
                }
                // a property: its name (old files spell it out, AddBlack for AB: the capitals
                // are the name) and its values
                StringBuilder id = new StringBuilder();
                while (at < sgf.length() && Character.isLetter(sgf.charAt(at))) {
                    if (Character.isUpperCase(sgf.charAt(at))) id.append(sgf.charAt(at));
                    at++;
                }
                List<String> values = new ArrayList<>();
                while (true) {
                    int j = at;
                    while (j < sgf.length() && Character.isWhitespace(sgf.charAt(j))) j++;
                    if (j >= sgf.length() || sgf.charAt(j) != '[') break;
                    at = j + 1;
                    StringBuilder v = new StringBuilder();
                    while (at < sgf.length() && sgf.charAt(at) != ']') {
                        if (sgf.charAt(at) == '\\' && at + 1 < sgf.length()) at++;
                        v.append(sgf.charAt(at++));
                    }
                    at++;
                    values.add(v.toString());
                }
                if (id.length() > 0 && !values.isEmpty()) n.props.computeIfAbsent(id.toString(), x -> new ArrayList<>()).addAll(values);
            }
            return n;
        }
    }
}
