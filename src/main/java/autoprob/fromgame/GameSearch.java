package autoprob.fromgame;

import java.awt.Point;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import autoprob.KataBrain;
import autoprob.go.Board;
import autoprob.go.Intersection;

// cmd=game-search path=<folder of games>: goes through a folder of game records for positions
// to make life and death problems from, and stops when it has found some.
//
// a game is gone through in three steps, each dearer than the one before and each given
// less to do:
//
// 1. a glance at every position (GameScanner at fromgame.search_glance_visits). the first
//    run of this search gave every position the scan's 150 visits, and that was half its
//    time: a minute and a half a game, for 31 games with no candidate.
// 2. the positions where the glance has the game's move letting stones go, and the ones
//    after them, read again at the scan's visits. what comes of that decides whether a
//    position is looked at in depth: enough stones, enough points lost, no ko, not the same
//    stones as an earlier position, and a group that is shut in. of the 39 positions the
//    first run looked at in depth, 24 were groups with living stones of their own beside
//    them, each found out after forty seconds of reading; six of those were then read in
//    full all the same, and none made a problem that stood on its own. so that is asked
//    here, of the board and of who owns what, before any reading (friendsNear).
// 3. the positions left, a few a game, in depth: the fight read with both sides kept to
//    it, the group cut out in its enclosure, and the cut read on its own and held against
//    the game (GameAnalyzer, EnclosedCut, CutCheck).
//
// a position is a candidate when the group is enclosed, the cut reads on its own as the
// game does (or simpler), the result is plain (no ko, no seki), one or two first moves
// work, no first move that fails still gets most of the group (CutCheck.Result.partial),
// the site does not have the problem already (SiteTwins), and a first move still works with
// the opponent winning every ko (CutCheck.levels: katago's own readings are made on a board
// without ko threats, and take a ko the solver captures first for a ko won). everything else
// is passed over, and the record says why.
//
// the record is a file in the games folder, one line of json for every game gone through:
// what was flagged, which positions were looked at and what came of each. a game in the
// record is not gone through again, so a run takes up where the last one stopped, whatever
// order the folder lists in and whatever was added to it. the old search kept a single number
// there (zpos, the place in the folder's listing, shared by both kinds of search): that file
// is read once, for where to start in a folder with no record yet, and never written.
//
// candidates are saved to fromgame.output_dir: the problem's stones as <game>_p<turn>.sgf, and
// the game under games/<game>_m<turn>.sgf, a name the page opens at that move.
public class GameSearch {
    // what a line of the record was made with. 3: the frame a cut is read behind takes less
    // room when its fill cannot balance (GameFrame.room), and a search goes on with a new
    // engine when katago dies. 4: a cut that would be a candidate is held against the site's
    // problems, and passed over when the site has it (the line's "site" says what was found).
    // 5: a cut where a first move that fails still gets most of the group is passed over.
    // (the same test one move deeper, CutCheck.deeper, is not part of it: see deepPartial)
    // 6: the first moves of a cut that would be a candidate are read with the opponent winning
    // every ko (CutCheck.levels), and a cut left without one is passed over (the line's
    // "levels" says what each came to, "answers" are the clean ones)
    // 7: a cut that passes the check has the group's own stones that are no part of the
    // problem left out (CutCheck.tidy: dead whatever is played first and apart from the
    // group), and the twins and the kos are asked of the cut that is kept (the line's
    // "leftOut" names them, "stonesBefore" is the cut's size as first made)
    // 8: a chain of the group's side that is not alive, only within reach of the pocket over
    // empty points, and has living stones of its side beside one of its liberties is left out
    // as theirs (EnclosedCut): it no longer comes inside and makes the group "not enclosed"
    // through those stones. of the 470 closer looks in the record before this, 212 ended as
    // not enclosed for touching living stones, some unknown part of them for such a chain
    // 9: with fromgame.search_any, a position goes on to a closer look when moving first
    // decides stones there, whether or not the game's move let them go (the line's "any";
    // a look's "found" says the game's move kept them, "first" and "gain" what the look with
    // the mover passing showed)
    // 10: keep the pocket and the stones at stake so the exact cut can be built later.
    // 11: reconsider a changed fight, check narrow connections in depth, and
    // distinguish a shared tactic from a duplicate of the whole position.
    static final int VERSION = 11;
    private final Properties props;
    private final File dir, record, out;
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().create();
    private final int minStones, perGame, stopAfter, maxGames, firstTurn, minTurns, maxAnswers, glance, reach;
    private final double minLoss;
    // whether a cut that would be a candidate is tested one move deeper for a second-best
    // line that still gets most of the group (CutCheck.deeper). off: it is not what the user
    // skips problems for. tried after the second candidate skipped as vague, it turned away
    // that one and also the first problem the user accepted and posted (after E14, white D15
    // has to be answered at F16, and A18, G14 and A17 there live with 13 of the 16 stones,
    // read at 4000 visits), and the one after it. what the user named was another first
    // move ("alternate paths, like starting at J16")
    private final boolean deepPartial;
    // fromgame.search_any: no mistake in the game is asked for. every position is also
    // looked at with its mover passing, and a position where that changes the owner of
    // stones goes on, whatever the game's move made of it. the user, after the search had
    // only ever taken positions where the game's move let stones go: "I want to try the
    // variant where we don't require a mistake in the game, but just find any position that
    // might be a good problem". anyAgain: the most positions of one game read a second time
    private final boolean any;
    private final int anyAgain, scanMin;
    // the most positions without a mistake looked at in one game, beside the ones with one:
    // counted apart, or a game's early fights use up its looks before its mistakes are come to
    // (the first game tried so had three looks at moves 44, 80 and 85 and none at the known
    // problem after move 118)
    private final int anyPerGame;
    // which of a game's positions without a mistake are looked at: the ones where the move is
    // hardest to find come first, by the human policy at this rank on the moves katago has
    // within anyNear points of its best. a fight is at stake through twenty moves and both
    // sides' turns, and the first of those positions is seldom the problem: tried in the
    // game's order, the first game had its look at move 94 (the move played was the obvious
    // one) and none at the same group's known problem after move 118
    private final String anyRank;
    private final double anyNear;

    public GameSearch(Properties props) {
        this.props = props;
        String path = props.getProperty("path");
        if (path == null) throw new IllegalArgumentException("pass the folder of games as path=<folder>");
        dir = new File(path);
        if (!dir.isDirectory()) throw new IllegalArgumentException("no such folder: " + path);
        record = new File(props.getProperty("fromgame.search_record", new File(dir, "autoprob_search.jsonl").getPath()));
        out = new File(props.getProperty("fromgame.output_dir", "output"));
        minStones = Integer.parseInt(props.getProperty("fromgame.search_min_stones", "5"));
        minLoss = Double.parseDouble(props.getProperty("fromgame.search_min_loss", "5"));
        perGame = Integer.parseInt(props.getProperty("fromgame.search_per_game", "3"));
        stopAfter = Integer.parseInt(props.getProperty("fromgame.search_stop_after", "1"));
        maxGames = Integer.parseInt(props.getProperty("fromgame.search_max_games", "0"));
        firstTurn = Integer.parseInt(props.getProperty("fromgame.search_first_turn", "30"));
        minTurns = Integer.parseInt(props.getProperty("fromgame.search_min_turns", "60"));
        maxAnswers = Integer.parseInt(props.getProperty("fromgame.search_max_answers", "2"));
        glance = Integer.parseInt(props.getProperty("fromgame.search_glance_visits", "24"));
        reach = Integer.parseInt(props.getProperty("fromgame.search_reach", "2"));
        deepPartial = Boolean.parseBoolean(props.getProperty("fromgame.search_deep_partial", "false"));
        any = Boolean.parseBoolean(props.getProperty("fromgame.search_any", "false"));
        anyAgain = Integer.parseInt(props.getProperty("fromgame.search_any_again", "80"));
        scanMin = Integer.parseInt(props.getProperty("fromgame.scan_min_stones", "4"));
        anyPerGame = Integer.parseInt(props.getProperty("fromgame.search_any_per_game", "4"));
        anyRank = props.getProperty("fromgame.search_any_rank", "5k").trim();
        anyNear = Double.parseDouble(props.getProperty("fromgame.search_any_near", "3"));
    }

    public void run() throws Exception {
        try (GameBacklog backlog = GameBacklog.forSearch(props)) {
            run(backlog, null);
        }
    }

    @FunctionalInterface
    interface OnCandidates {
        void found(KataBrain brain) throws Exception;
    }

    void run(GameBacklog backlog, OnCandidates consumer) throws Exception {
        String[] listed = dir.list((d, n) -> n.toLowerCase().endsWith(".sgf"));
        if (listed == null || listed.length == 0) throw new IllegalArgumentException("no sgf files in " + dir);
        List<String> names = new ArrayList<>(Arrays.asList(listed));
        names.sort(null);
        // fromgame.search_only: just these games, by file name (comma separated, or @<file>
        // with a name a line). for reading games the record has again, to see what a change
        // makes of positions that were turned away: so into a record of its own, never the
        // folder's
        String only = props.getProperty("fromgame.search_only");
        if (only != null && !only.isBlank()) {
            if (props.getProperty("fromgame.search_record") == null) {
                throw new IllegalArgumentException("fromgame.search_only reads games again: give it a record of its own (fromgame.search_record)");
            }
            Set<String> wanted = new HashSet<>();
            if (only.trim().startsWith("@")) {
                for (String l : Files.readAllLines(new File(only.trim().substring(1)).toPath(), StandardCharsets.UTF_8)) if (!l.isBlank()) wanted.add(l.trim());
            } else {
                for (String l : only.split(",")) if (!l.isBlank()) wanted.add(l.trim());
            }
            names.retainAll(wanted);
            if (names.isEmpty()) throw new IllegalArgumentException("none of the games of fromgame.search_only is in " + dir);
        } else {
            only = null;
        }
        if (backlog != null) backlog.sync(record.toPath());
        Set<String> done = new HashSet<>();
        String last = null;
        if (record.isFile()) {
            for (String line : Files.readAllLines(record.toPath(), StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                Object file = gson.fromJson(line, Map.class).get("file");
                if (file == null) continue;
                done.add(file.toString());
                last = file.toString();
            }
        }
        int start = only != null ? 0 : start(names, last);
        System.out.println(names.size() + " games in " + dir + ", " + done.size() + " in the record (" + record.getName() + "); starting at "
                + (start < names.size() ? names.get(start) + " (" + (start + 1) + " of " + names.size() + ")" : "the end"));
        KataBrain brain = CachedBrain.open(props);
        Engine engine = new Engine(brain);
        int found = 0, games = 0;
        long began = System.currentTimeMillis();
        try {
            for (int i = start; i < names.size(); i++) {
                String name = names.get(i);
                if (done.contains(name)) continue;
                if (maxGames > 0 && games >= maxGames) break;
                if (backlog != null && backlog.stopRequested()) break;
                // katago can die under a search that runs for hours (a cuda error ended it in the
                // sixth game of one run): the game it died in is gone through again with a new
                // engine, twice at most, so that a search left alone is still going
                Map<String, Object> line;
                for (int restarts = 0; ; restarts++) {
                    try {
                        line = game(engine, brain, new File(dir, name));
                        break;
                    } catch (Exception ex) {
                        if (brain.isAlive() || restarts >= 2) throw ex;
                        System.out.println("katago died in " + name + " (" + String.valueOf(ex.getMessage()).split("\n")[0] + "): starting it again");
                        brain.stopKataBrain();
                        brain = CachedBrain.open(props);
                        engine = new Engine(brain);
                    }
                }
                String json = gson.toJson(line);
                Files.writeString(record.toPath(), json + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                // The completed game's record is durable first. On restart sync() can
                // finish an interrupted enqueue without allocating a second number.
                if (backlog != null) backlog.record(json);
                games++;
                int count = ((Number) line.getOrDefault("candidates", 0)).intValue();
                found += count;
                System.out.println(said(line));
                if (count > 0 && consumer != null) consumer.found(brain);
                if (stopAfter > 0 && found >= stopAfter) break;
            }
        } finally {
            brain.stopKataBrain();
        }
        System.out.println(games + " games gone through in " + (System.currentTimeMillis() - began) / 1000 + " s, " + found + " candidate" + (found == 1 ? "" : "s"));
    }

    // where to begin: fromgame.search_from when given; else after the last game in the record;
    // else, in a folder the old search kept its place in, after that place; else the first game
    private int start(List<String> names, String last) throws Exception {
        String from = props.getProperty("fromgame.search_from");
        if (from != null && !from.isBlank()) {
            int at = java.util.Collections.binarySearch(names, from.trim());
            return at >= 0 ? at : -at - 1;
        }
        if (last != null) {
            int at = java.util.Collections.binarySearch(names, last);
            return at >= 0 ? at + 1 : -at - 1;
        }
        File zpos = new File(dir, "zpos");
        if (zpos.isFile()) {
            // the old search's place: an index into the folder's whole listing
            String[] all = dir.list();
            Arrays.sort(all);
            int z = Integer.parseInt(new String(Files.readAllBytes(zpos.toPath()), StandardCharsets.UTF_8).trim());
            if (z >= 0 && z < all.length) {
                System.out.println("the old search stood at " + z + " (" + all[z] + "): going on after it");
                int at = java.util.Collections.binarySearch(names, all[z]);
                return at >= 0 ? at + 1 : -at - 1;
            }
        }
        return 0;
    }

    // one game: its line for the record
    private Map<String, Object> game(Engine engine, KataBrain brain, File file) throws Exception {
        long started = System.currentTimeMillis();
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("file", file.getName());
        line.put("at", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        line.put("version", VERSION);
        if (any) line.put("any", true);
        GameRecord game;
        try {
            game = GameRecord.load(file);
        } catch (Exception ex) {
            line.put("skipped", "cannot be read: " + ex.getMessage());
            return line;
        }
        line.put("turns", game.turns());
        if (game.turns() < minTurns) {
            line.put("skipped", "short");
            return line;
        }
        // the looks at every position are not kept on disk: hundreds of answers a game
        CachedBrain cache = brain instanceof CachedBrain c ? c : null;
        if (cache != null) cache.setKeeping(false);
        int flagged = 0;
        List<GameScanner.Turn> chosen = new ArrayList<>();
        List<String> passed = new ArrayList<>();
        List<Integer> again = new ArrayList<>();
        autoprob.katastruct.KataAnalysisResult[] second = null, secondPassed = null;
        try {
            GameScanner scanner = new GameScanner(props, engine);
            List<GameScanner.Turn> glanced = scanner.scan(game, firstTurn, glance);
            // without asking for a mistake: every position once more with its mover passing.
            // what that changes hands is what moving first decides there
            autoprob.katastruct.KataAnalysisResult[] own = null, pass = null;
            if (any) {
                List<Integer> turns = new ArrayList<>();
                for (GameScanner.Turn t : glanced) if (t.turn < game.turns()) turns.add(t.turn);
                own = scanner.looks();
                pass = scanner.readPassed(game, turns, glance);
            }
            int open = 0, more = 0;
            for (GameScanner.Turn t : glanced) {
                if (t.kind != null) flagged++;
                boolean go = "missed".equals(t.kind);
                if (!go && any && t.turn < game.turns()) {
                    scanner.first(game, t, own[t.turn], pass[t.turn]);
                    if (t.first.size() >= scanMin) {
                        open++;
                        // of those only the ones that look shut in get a second read: a group
                        // is at stake through every move of a fight, long before it is enclosed
                        go = friendsNear(game.at(t.turn).board, t.first, own[t.turn], pass[t.turn], reach).isEmpty();
                        if (go && again.size() >= anyAgain) {
                            go = false;
                            more++;
                        }
                    }
                }
                if (!go) continue;
                if (ko(game, t.turn)) passed.add(t.turn + " (a ko)");
                else again.add(t.turn);
            }
            if (any) {
                line.put("open", open);
                if (more > 0) line.put("notRead", more);
            }
            line.put("glanceSeconds", (System.currentTimeMillis() - started) / 1000);
            if (!again.isEmpty()) {
                Set<Integer> turns = new HashSet<>();
                for (int t : again) {
                    turns.add(t);
                    turns.add(t + 1);
                }
                autoprob.katastruct.KataAnalysisResult[] k = scanner.read(game, turns, scanner.visits());
                second = k;
                if (any) secondPassed = scanner.readPassed(game, again, scanner.visits());
                // the positions where the game's move let stones go first, chosen as they have
                // always been: nothing the other kind brings may cost one of these
                List<GameScanner.Turn> others = new ArrayList<>();
                for (int at : again) {
                    GameScanner.Turn t = scanner.turn(game, at, k);
                    boolean mistake = t.missed >= minStones && t.loss >= minLoss;
                    if (any && !mistake) {
                        others.add(t);
                        continue;
                    }
                    t.about = t.let;
                    String why = null;
                    if (t.missed < minStones) why = t.missed + " stones at a second look";
                    else if (t.loss < minLoss) why = "the move lost " + String.format("%.1f", t.loss) + " points";
                    else if (same(game, chosen, t)) why = "the same fight as an earlier one";
                    else {
                        List<String> friends = friendsNear(game.at(at).board, t.let, k[at], k[at + 1], reach);
                        if (!friends.isEmpty()) why = "not shut in: living stones of its own at " + String.join(" ", friends);
                        else if (chosen.size() >= perGame) why = "more than " + perGame + " in this game";
                    }
                    if (why != null) passed.add(at + " (" + why + ")");
                    else chosen.add(t);
                }
                // then the positions with no mistake, where moving first decides stones all the
                // same: the ones that pass the quick tests, hardest to find first
                List<GameScanner.Turn> open2 = new ArrayList<>();
                for (GameScanner.Turn t : others) {
                    int at = t.turn;
                    scanner.first(game, t, k[at], secondPassed[at]);
                    t.about = t.first;
                    String why = null;
                    if (t.first.size() < minStones) why = t.first.size() + " stones at a second look";
                    else if (t.gain < minLoss) why = "moving first is worth " + String.format("%.1f", t.gain) + " points";
                    else {
                        List<String> friends = friendsNear(game.at(at).board, t.first, k[at], secondPassed[at], reach);
                        if (!friends.isEmpty()) why = "not shut in: living stones of its own at " + String.join(" ", friends);
                    }
                    if (why != null) passed.add(at + " (" + why + ")");
                    else {
                        t.human = humanRight(engine, game, t, k[at]);
                        open2.add(t);
                    }
                }
                open2.sort((p, q) -> p.human != q.human ? Double.compare(p.human, q.human) : Integer.compare(p.turn, q.turn));
                int founds = 0;
                for (GameScanner.Turn t : open2) {
                    String why = same(game, chosen, t) ? "the same fight as another one" : founds >= anyPerGame ? "more than " + anyPerGame + " without a mistake in this game" : null;
                    if (why != null) passed.add(t.turn + " (" + why + String.format(", found by %.0f%%", t.human * 100) + ")");
                    else {
                        chosen.add(t);
                        founds++;
                    }
                }
                chosen.sort((p, q) -> Integer.compare(p.turn, q.turn));
            }
        } finally {
            if (cache != null) cache.setKeeping(true);
        }
        line.put("again", again.size());
        line.put("flagged", flagged);
        if (!passed.isEmpty()) line.put("passed", passed);
        line.put("scanSeconds", (System.currentTimeMillis() - started) / 1000);
        List<Map<String, Object>> looked = new ArrayList<>();
        int candidates = 0;
        for (GameScanner.Turn t : chosen) {
            // the look that stands for the opponent moving first: after the game's move where
            // that let the stones go, after a pass where it did not
            boolean found = any && t.about == t.first;
            Map<String, Object> l = look(engine, brain, cache, game, file, t, second[t.turn], found ? secondPassed[t.turn] : second[t.turn + 1]);
            looked.add(l);
            if ("candidate".equals(l.get("result"))) candidates++;
        }
        line.put("looked", looked);
        line.put("candidates", candidates);
        line.put("seconds", (System.currentTimeMillis() - started) / 1000);
        return line;
    }

    // how likely a player of the rank asked is to find the move at a position: the share of
    // the human policy on the moves katago's look has within anyNear points of its best
    private double humanRight(Engine engine, GameRecord game, GameScanner.Turn t, autoprob.katastruct.KataAnalysisResult here) throws Exception {
        double[] policy = engine.humanPolicy(game.query(t.turn, null), anyRank);
        int sign = game.toMove(t.turn) == Intersection.BLACK ? 1 : -1;
        double best = Double.NEGATIVE_INFINITY;
        for (autoprob.katastruct.MoveInfo mi : here.moveInfos) if (mi.order != null && mi.order == 0) best = sign * mi.scoreLead;
        double sum = 0;
        for (autoprob.katastruct.MoveInfo mi : here.moveInfos) {
            if (mi.move == null || mi.move.equalsIgnoreCase("pass")) continue;
            boolean top = mi.order != null && mi.order == 0;
            if (!top && (sign * mi.scoreLead < best - anyNear || mi.visits < 2)) continue;
            Point p = Intersection.gtp2point(mi.move);
            sum += policy[p.x + p.y * 19];
        }
        return Math.min(1, sum);
    }

    // whether the move just played, or the game's move from here, takes a ko: a position in
    // the middle of one is passed over, as the old search passed it over
    private static boolean ko(GameRecord game, int turn) {
        Point last = turn > 0 ? game.point(turn - 1) : null, next = game.point(turn);
        return (last != null && game.at(turn - 1).board.isKoShape(last)) || (next != null && game.at(turn).board.isKoShape(next));
    }

    // A fight may resume with the same stones at stake but a different vital
    // point. Require a change on the board as well as in KataGo's first choice:
    // moves elsewhere and fluctuations in ownership alone should not split it.
    private static boolean same(GameRecord game, List<GameScanner.Turn> chosen, GameScanner.Turn t) {
        for (GameScanner.Turn c : chosen) {
            if (!c.mover.equals(t.mover)) continue;
            List<String> shared = new ArrayList<>(t.about);
            shared.retainAll(c.about);
            if (shared.size() * 2 < Math.min(c.about.size(), t.about.size())) continue;
            if (Objects.equals(c.best, t.best) || !reshaped(game.at(c.turn).board, game.at(t.turn).board, shared)) return true;
        }
        return false;
    }

    // Two exchanges' worth of changed intersections in the immediate vicinity
    // of the shared stones. This also counts captures, in either time order.
    private static boolean reshaped(Board a, Board b, List<String> shared) {
        Set<Integer> changed = new HashSet<>();
        for (String name : shared) {
            Point p = Intersection.gtp2point(name);
            for (int x = Math.max(0, p.x - 1); x <= Math.min(18, p.x + 1); x++)
                for (int y = Math.max(0, p.y - 1); y <= Math.min(18, p.y + 1); y++) {
                    if (a.board[x][y].stone != b.board[x][y].stone) changed.add(x + 19 * y);
                    if (changed.size() >= 4) return true;
                }
        }
        return false;
    }

    // the living stones of the side that is losing stones which lie within reach of the
    // stones it is losing: next to one of their liberties, or so many empty points on from
    // one. a group with such stones beside it is not shut in: it lives by joining them, or
    // dies by being cut from them, and cut out without them it is another problem. living:
    // its own side's by both looks, before the game's move and after it. stones of that side
    // that are not living count as part of the group. empty when the group is shut in
    static List<String> friendsNear(Board board, List<String> stones, autoprob.katastruct.KataAnalysisResult here,
                                    autoprob.katastruct.KataAnalysisResult next, int reach) {
        int black = 0, white = 0;
        List<Point> start = new ArrayList<>();
        for (String name : stones) {
            Point p = Intersection.gtp2point(name);
            start.add(p);
            if (board.board[p.x][p.y].stone == Intersection.BLACK) black++;
            else white++;
        }
        int side = black >= white ? Intersection.BLACK : Intersection.WHITE;
        int sign = side == Intersection.BLACK ? 1 : -1;
        int[][] depth = new int[19][19]; // 0 not seen, 1 a stone of the group, 1 + n an empty point n steps out
        java.util.ArrayDeque<Point> todo = new java.util.ArrayDeque<>();
        for (Point p : start) {
            if (board.board[p.x][p.y].stone != side || depth[p.x][p.y] != 0) continue;
            depth[p.x][p.y] = 1;
            todo.add(p);
        }
        List<String> found = new ArrayList<>();
        while (!todo.isEmpty()) {
            Point p = todo.poll();
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int x = p.x + d[0], y = p.y + d[1];
                if (x < 0 || y < 0 || x >= 19 || y >= 19 || depth[x][y] != 0) continue;
                int stone = board.board[x][y].stone;
                if (stone == Intersection.EMPTY) {
                    if (depth[p.x][p.y] > reach) continue;
                    // A route across two or more empty points can run through
                    // a cut between two enemy stones. Leave that route to the
                    // local reading. Still follow every direct liberty and
                    // every other path to the living chain.
                    if (depth[p.x][p.y] > 1 && flanked(board, x, y, GameRecord.other(side))) continue;
                    depth[x][y] = depth[p.x][p.y] + 1;
                    todo.add(new Point(x, y));
                } else if (stone == side) {
                    boolean living = sign * here.ownership.get(x + y * 19) >= 0.5 && sign * next.ownership.get(x + y * 19) >= 0.5;
                    if (living) {
                        // seen from an empty point: a living stone right against the group's
                        // own stones would be the group's
                        String name = Intersection.toGTPloc(x, y, 19);
                        if (depth[p.x][p.y] > 1 && !found.contains(name)) found.add(name);
                    } else {
                        // a stone of the group's side that is not living goes with the group
                        depth[x][y] = depth[p.x][p.y] > 1 ? depth[p.x][p.y] : 1;
                        todo.add(new Point(x, y));
                    }
                }
            }
        }
        return found;
    }

    private static boolean flanked(Board b, int x, int y, int enemy) {
        return (x > 0 && x < 18 && b.board[x - 1][y].stone == enemy && b.board[x + 1][y].stone == enemy)
                || (y > 0 && y < 18 && b.board[x][y - 1].stone == enemy && b.board[x][y + 1].stone == enemy);
    }

    // one position in depth: what came of it. here, next: the second look at the position and
    // at the one after the game's move
    private Map<String, Object> look(Engine engine, KataBrain brain, CachedBrain cache, GameRecord game, File file, GameScanner.Turn t,
                                     autoprob.katastruct.KataAnalysisResult here, autoprob.katastruct.KataAnalysisResult next) throws Exception {
        long started = System.currentTimeMillis();
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("turn", t.turn);
        l.put("mover", t.mover);
        l.put("played", t.played);
        l.put("missed", t.missed);
        l.put("let", String.join(" ", t.let));
        l.put("loss", Math.round(t.loss * 10) / 10.0);
        l.put("prior", Math.round(t.bestPrior * 100) / 100.0);
        // a position taken for what moving first decides, with no mistake in the game: the
        // game's move kept the stones (or was played elsewhere and went unpunished)
        boolean found = t.about == t.first && !t.first.isEmpty();
        if (found) {
            l.put("found", true);
            l.put("first", String.join(" ", t.first));
            l.put("gain", Math.round(t.gain * 10) / 10.0);
            l.put("human", Math.round(t.human * 100) / 100.0);
        }
        // what is asked of katago for this position is kept only if it turns out a candidate,
        // so that the page can show it again without asking
        if (cache != null) cache.track();
        String result;
        try {
            // first the fight alone, about the stones the second look has the move letting go,
            // with that look standing in for the three long looks at the whole board: most
            // positions end here, a quarter of a minute in, with nothing at stake when both
            // sides are kept to the fight or a group that is not shut in
            Assessment light = new Assessment(game, t.turn);
            light.best = here;
            light.pass = next;
            light.played = next;
            light.focus = new ProblemExtractor.Focus();
            light.focus.why = found ? "they change hands with who moves first" : "the game's move gave them up";
            boolean[][] seen = new boolean[19][19];
            for (String name : t.about) {
                Point p = Intersection.gtp2point(name);
                if (!seen[p.x][p.y]) light.focus.stones.addAll(ProblemExtractor.chain(light, p, seen));
            }
            light.local = LocalRead.read(props, engine, light, light.focus.stones);
            Extraction first = new EnclosedCut(props).cut(light, light.local);
            Assessment a = null;
            Extraction e = first;
            if (!first.empty() && !first.open) {
                // the long look is about the same fight: where the game's move was right it
                // gave nothing up, and the biggest thing on the board may be another
                Properties p = props;
                if (found) {
                    p = new Properties();
                    p.putAll(props);
                    p.setProperty("fromgame.at", t.about.get(0));
                }
                a = new GameAnalyzer(p, engine).assess(game, t.turn);
                e = new ProblemExtractor(p).extract(a);
            }
            if (first.empty()) {
                result = "nothing at stake with both sides kept to the fight";
            } else if (a != null && a.local == null) {
                result = "nothing changes hands at a closer look";
            } else if (e.empty()) {
                result = "nothing at stake with both sides kept to the fight";
            } else if (found && !e.open && e.stakes.size() < minStones) {
                // a position taken for what a pass changes on the whole board: kept to the
                // fight, most of that is not at stake. the check would say so two minutes on
                result = "only " + e.stakes.size() + " stones at stake at a closer look";
            } else {
                if (a == null) a = light;
                l.put("best", a.local.best);
                l.put("stakes", e.stakes.size());
                // the cut as it was made, for looking at what was passed over without asking
                // katago again
                l.put("sgf", ProblemBuilder.bare(game, t.turn, e));
                l.put("stones", e.stones());
                l.put("added", EnclosedCut.names(e.patches));
                l.put("solver", e.kills() ? "kill" : "live");
                // a chain left out as the tail of living stones outside (EnclosedCut): said, so
                // that a record shows where that rule decided
                for (String note : e.notes) if (note.contains("taken as theirs")) l.put("tail", note);
                if (e.open) {
                    result = "not enclosed";
                    for (String note : e.notes) if (note.startsWith("not enclosed")) l.put("why", note);
                } else {
                    CutCheck check = new CutCheck(props, brain);
                    CutCheck.Result c = check.check(e, maxAnswers);
                    l.put("verdict", c.verdict);
                    l.put("answers", c.working);
                    if (!c.notes.isEmpty()) l.put("notes", c.notes);
                    if (!"same".equals(c.verdict) && !"simpler".equals(c.verdict)) result = "on its own not the game's problem";
                    else if (!c.plain) result = "the result is not plain (a ko or a seki)";
                    else if (c.working.size() > maxAnswers) result = c.working.size() + " first moves work";
                    // a first move that fails and still gets most of the group: the user
                    // skips such problems ("nebulous")
                    else if (!c.partial.isEmpty()) result = "a second-best first move still gets most of the group (" + String.join("; ", c.partial) + ")";
                    else {
                        // a cut that is a problem: the group's own stones that are no part of
                        // it are left out before anything more is asked (CutCheck.tidy), and
                        // the record has the cut that is kept
                        int before = e.stones();
                        c = check.tidy(e, c, maxAnswers);
                        // Check smaller enclosures before looking for site duplicates.
                        c = check.simpler(e, c, maxAnswers);
                        if (!e.turned.isEmpty()) l.put("turned", EnclosedCut.names(e.turned));
                        if (e.stones() != before) {
                            l.put("sgf", ProblemBuilder.bare(game, t.turn, e));
                            l.put("stones", e.stones());
                            l.put("stonesBefore", before);
                            l.put("added", EnclosedCut.names(e.patches));
                            l.put("leftOut", EnclosedCut.names(e.without));
                            l.put("verdict", c.verdict);
                            l.put("answers", c.working);
                        }
                        if (!c.notes.isEmpty()) l.put("notes", c.notes);
                        // a problem the site has already is passed over. a site that cannot be
                        // asked leaves the candidate one, with a note in the record
                        SiteTwins.Result site = check.twins(e, c);
                        if (site != null) l.put("site", site.rows(3));
                        if (site != null && !site.twins.isEmpty()) {
                            List<String> ids = new ArrayList<>();
                            for (SiteTwins.Twin w : site.twins) ids.add(String.valueOf(w.id));
                            result = "on the site already (problem " + String.join(", ", ids) + ")";
                        } else {
                            // the same half-result one move deeper, where that is asked for
                            List<String> deep = deepPartial ? check.deeper(e, c) : List.of();
                            if (!deep.isEmpty()) {
                                l.put("deeper", deep);
                                result = "a second-best line still gets most of the group (" + String.join("; ", deep.subList(0, Math.min(3, deep.size()))) + ")";
                            } else {
                                // whether a first move is left with the opponent winning every ko:
                                // read last, it takes minutes a move. a move that is only a ko is
                                // no answer, and a cut with none left is no problem
                                List<Map<String, Object>> levels = check.levels(e, c);
                                if (levels != null) {
                                    l.put("levels", levels);
                                    l.put("answers", c.clean);
                                }
                                if (c.onlyKo()) {
                                    // "F17 KO after E16": the line is in the record's "levels"
                                    List<String> said = new ArrayList<>();
                                    for (Map<String, Object> row : levels) {
                                        said.add(row.get("move") + " " + row.get("level") + (row.get("answer") != null ? " after " + row.get("answer") : ""));
                                    }
                                    result = "no first move works with the opponent winning every ko (" + String.join("; ", said) + ")";
                                } else {
                                    result = "candidate";
                                    l.put("finds", finds(a, levels != null ? c.clean : c.working));
                                    save(game, file, t.turn, e, l);
                                }
                            }
                        }
                    }
                }
            }
        } catch (Engine.EngineException ex) {
            if (!brain.isAlive()) throw ex;
            result = "failed: " + ex.getMessage();
        }
        if (cache != null) {
            if ("candidate".equals(result)) cache.keep();
            else cache.discard();
        }
        l.put("result", result);
        l.put("seconds", (System.currentTimeMillis() - started) / 1000);
        return l;
    }

    // how often a player of each rank plays one of the answers, of the moves that rank plays
    // in the fight: the human policy on the game's board, over the points both sides were kept to
    private static Map<String, Object> finds(Assessment a, List<String> answers) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, double[]> h : a.human.entrySet()) {
            double local = 0, right = 0;
            for (int x = 0; x < 19; x++)
                for (int y = 0; y < 19; y++) {
                    if (a.local.zone[x][y] && a.stone(x, y) == Intersection.EMPTY) local += h.getValue()[x + y * 19];
                }
            for (String m : answers) {
                Point p = Intersection.gtp2point(m);
                right += h.getValue()[p.x + p.y * 19];
            }
            out.put(h.getKey(), local < 1e-6 ? 0 : Math.round(right / local * 100) / 100.0);
        }
        return out;
    }

    private void save(GameRecord game, File file, int turn, Extraction e, Map<String, Object> l) throws Exception {
        File games = new File(out, "games");
        if (!games.isDirectory() && !games.mkdirs()) throw new java.io.IOException("cannot make " + games);
        String base = file.getName().replaceAll("(?i)\\.sgf$", "");
        File problem = new File(out, base + "_p" + turn + ".sgf");
        String setup = ProblemBuilder.bare(game, turn, e);
        Files.writeString(problem.toPath(), setup, StandardCharsets.UTF_8);
        // Save the final setup and count together after all simplifications.
        l.put("sgf", setup);
        l.put("stones", e.stones());
        File copy = new File(games, base + "_m" + turn + ".sgf");
        Files.copy(file.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        l.put("problem", problem.getPath());
        l.put("game", copy.getPath());
        geometry(e, l);
        System.out.println("candidate: " + file.getName() + " after move " + turn + ", " + (e.solver == Intersection.BLACK ? "Black" : "White") + " to "
                + (e.kills() ? "kill" : "live") + ", " + e.stakes.size() + " stones at stake");
        System.out.println(e.alone());
    }

    static void geometry(Extraction e, Map<String, Object> l) {
        List<String> inside = new ArrayList<>();
        for (int x = 0; x < 19; x++) for (int y = 0; y < 19; y++) {
            if (e.inside[x][y]) inside.add(Intersection.toGTPloc(x, y, 19));
        }
        l.put("inside", inside);
        l.put("stakePoints", e.stakes.stream().map(p -> Intersection.toGTPloc(p.x, p.y, 19)).toList());
        l.put("stakes", e.stakes.size());
        l.put("added", EnclosedCut.names(e.patches));
        if (!e.turned.isEmpty()) l.put("turned", EnclosedCut.names(e.turned));
    }

    // a game's line for the console
    @SuppressWarnings("unchecked")
    private static String said(Map<String, Object> line) {
        StringBuilder sb = new StringBuilder(line.get("file") + ": ");
        if (line.get("skipped") != null) return sb.append("skipped (").append(line.get("skipped")).append(")").toString();
        sb.append(line.get("turns")).append(" moves, ").append(line.get("flagged")).append(" positions flagged, ").append(line.get("again")).append(" read again");
        for (Map<String, Object> l : (List<Map<String, Object>>) line.get("looked")) {
            boolean found = Boolean.TRUE.equals(l.get("found"));
            sb.append("; after ").append(l.get("turn")).append(" (").append(found ? String.valueOf(l.get("first")).split(" ").length + " stones, no mistake" : l.get("missed") + " stones")
                    .append("): ").append(l.get("result"));
            if ("candidate".equals(l.get("result"))) sb.append(" ").append(l.get("answers"));
        }
        return sb.append("; ").append(line.get("seconds")).append(" s").toString();
    }
}
