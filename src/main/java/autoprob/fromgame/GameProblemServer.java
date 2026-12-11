package autoprob.fromgame;

import java.awt.Point;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import autoprob.KataBrain;
import autoprob.go.Intersection;
import autoprob.katastruct.MoveInfo;

// cmd=game-problems: a local page for making problems from games. it shows a game at a move,
// what katago makes of the position (what changes hands with who moves first, the moves, and
// what players of each rank would play), the problem cut from it, which can be edited, and
// the tree made for it, to step through and save as an sgf.
//
//   bash gotool.sh cmd=game-problems path=sample_games
//
// path is a game or a folder of games; fromgame.port (8780). one game and one position at a
// time, and one engine, started when the first position is looked at. nothing is sent
// anywhere: the sgf is written to fromgame.output_dir (output) when asked.
public class GameProblemServer {
    private final Properties props;
    private final File source;
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().create();

    private KataBrain brain;
    private GameRecord game;
    private File gameFile;
    private int turn;
    private Assessment assessment;
    private Extraction extraction;
    // the cut read on its own and held against the game, or null: not yet, or edited since
    private CutCheck.Result checked;
    private ProblemBuilder.Built built;
    private String saved;
    private List<GameScanner.Turn> scan; // the open game gone through, or null

    // the one piece of work that may be running: looking at a position or making a tree
    private Thread job;
    private String jobKind;
    private String jobError;
    private long jobStarted;
    private ProblemBuilder builder;
    private final List<String> log = new ArrayList<>();
    private int logDropped = 0;

    public GameProblemServer(Properties props) {
        this.props = props;
        String path = props.getProperty("path", "sample_games");
        this.source = new File(path);
        if (!source.exists()) throw new IllegalArgumentException("no such file or folder: " + path);
    }

    public void run() throws Exception {
        int port = Integer.parseInt(props.getProperty("fromgame.port", "8780"));
        // under WSL only wildcard binds are forwarded to windows localhost
        String host = props.getProperty("fromgame.host", System.getenv("WSL_DISTRO_NAME") != null ? "0.0.0.0" : "127.0.0.1");
        captureOutput();
        HttpServer server = HttpServer.create(new InetSocketAddress(host, port), 0);
        server.createContext("/api/games", ex -> handle(ex, this::games));
        server.createContext("/api/state", ex -> handle(ex, () -> state(intParam(ex, "log", 0))));
        server.createContext("/api/open", ex -> act(ex, () -> open(query(ex).get("file"), intParam(ex, "turn", -1))));
        server.createContext("/api/assess", ex -> act(ex, this::assess));
        server.createContext("/api/scan", ex -> act(ex, this::scan));
        server.createContext("/api/extract", ex -> act(ex, () -> extract(intParam(ex, "margin", -1))));
        server.createContext("/api/without", ex -> act(ex, () -> without(query(ex).getOrDefault("stones", ""))));
        server.createContext("/api/toggle", ex -> act(ex, () -> toggle(intParam(ex, "x", -1), intParam(ex, "y", -1), query(ex).get("color"))));
        server.createContext("/api/edit", ex -> act(ex, () -> edit(query(ex).get("take"), query(ex).get("put"))));
        server.createContext("/api/check", ex -> act(ex, this::check));
        server.createContext("/api/solve", ex -> act(ex, () -> solve(query(ex).getOrDefault("frame", "standalone"),
                query(ex).getOrDefault("depth", "normal"), !"false".equals(query(ex).get("wrong")), !"false".equals(query(ex).get("check")))));
        server.createContext("/api/stop", ex -> act(ex, this::stop));
        server.createContext("/api/save", ex -> act(ex, this::save));
        server.createContext("/", this::serveStatic);
        server.setExecutor(Executors.newFixedThreadPool(4));
        // katago goes when the server does
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            KataBrain b = brain;
            if (b != null) b.stopKataBrain();
        }));
        server.start();
        System.out.println("problems from the games in " + source + ": open http://localhost:" + port + "/  (ctrl-c to stop)");
    }

    // everything printed goes to the console as before and into the page's log
    private void captureOutput() {
        PrintStream console = System.out;
        System.setOut(new PrintStream(new OutputStream() {
            private final ByteArrayOutputStream line = new ByteArrayOutputStream();

            @Override
            public synchronized void write(int b) {
                console.write(b);
                if (b == '\n') {
                    String s = line.toString(StandardCharsets.UTF_8).stripTrailing();
                    line.reset();
                    if (!s.isEmpty()) addLog(s);
                } else {
                    line.write(b);
                }
            }
        }, true, StandardCharsets.UTF_8));
    }

    private void addLog(String s) {
        synchronized (log) {
            log.add(s.length() > 400 ? s.substring(0, 400) + "..." : s);
            while (log.size() > 3000) {
                log.remove(0);
                logDropped++;
            }
        }
    }

    // ---- what the page asks ----

    synchronized Object games() throws Exception {
        List<Map<String, Object>> out = new ArrayList<>();
        File[] files = source.isFile() ? new File[]{source} : source.listFiles((d, n) -> n.toLowerCase().endsWith(".sgf"));
        if (files != null) {
            Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (File f : files) {
                Map<String, Object> g = new LinkedHashMap<>();
                g.put("file", f.getName());
                int t = GameProblems.turn(new Properties(), f);
                if (t >= 0) g.put("turn", t);
                try {
                    GameRecord r = GameRecord.load(f);
                    g.put("moves", r.turns());
                    g.put("black", player(r, "PB", "BR"));
                    g.put("white", player(r, "PW", "WR"));
                    g.put("date", r.info("DT"));
                    g.put("result", r.info("RE"));
                } catch (Exception e) {
                    g.put("error", String.valueOf(e.getMessage()));
                }
                out.add(g);
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("source", source.getPath());
        m.put("games", out);
        return m;
    }

    private static String player(GameRecord r, String name, String rank) {
        String n = r.info(name), k = r.info(rank);
        return (n == null ? "?" : n) + (k == null || k.isBlank() ? "" : " " + k);
    }

    synchronized void open(String file, int t) throws Exception {
        busy();
        File f = source.isFile() ? source : new File(source, new File(file).getName());
        if (!f.isFile()) throw new IllegalArgumentException("no such game: " + file);
        if (!f.equals(gameFile)) scan = null;
        // stones kept out of one game's problem are nothing to the next
        props.remove("fromgame.without");
        game = GameRecord.load(f);
        gameFile = f;
        if (t < 0) t = GameProblems.turn(new Properties(), f);
        turn = Math.max(0, Math.min(game.turns(), t < 0 ? game.turns() / 2 : t));
        assessment = null;
        extraction = null;
        checked = null;
        built = null;
        saved = null;
    }

    synchronized void assess() throws Exception {
        busy();
        if (game == null) throw new IllegalArgumentException("no game is open");
        built = null;
        saved = null;
        start("looking at the position", () -> {
            Engine engine = new Engine(brain());
            Assessment a = new GameAnalyzer(props, engine).assess(game, turn);
            Extraction e = new ProblemExtractor(props).extract(a);
            synchronized (this) {
                assessment = a;
                extraction = e;
                checked = null;
            }
            System.out.println(String.format("turn %d: moving first is worth %.1f points, %d stones change hands", turn, a.value(), e.stakes.size()));
            if (e.enclosed && !e.empty()) checking(e, true);
        });
    }

    // the cut as it is now, read on its own and held against the game
    synchronized void check() throws Exception {
        busy();
        Extraction e = extraction;
        if (e == null || e.empty() || !e.enclosed) throw new IllegalArgumentException("there is no cut to check");
        checked = null;
        start("checking the cut", () -> checking(e, false));
    }

    // tidy: the group's own stones that are no part of the problem are left out (CutCheck.tidy).
    // asked when a position is first cut, not when the cut is checked again from the page: by
    // then its stones are as the user has put them. the stones left out stay out when the cut
    // is made again (another margin) and come back with an empty /api/without
    private void checking(Extraction e, boolean tidy) throws Exception {
        CutCheck check = new CutCheck(props, brain());
        CutCheck.Result c = check.check(e);
        if (tidy && !e.open) {
            int before = e.stones();
            c = check.tidy(e, c, 0);
            synchronized (this) {
                if (e == extraction && e.stones() != before) {
                    props.setProperty("fromgame.without", EnclosedCut.names(e.without).replace(' ', ','));
                    System.out.println("left out as no part of the problem: " + EnclosedCut.names(e.without) + " (" + before + " stones before, " + e.stones() + " now)");
                }
            }
            // and made simpler: the group's stones that hold no liberty become the wall
            // (CutCheck.simpler)
            int tidied = e.stones();
            c = check.simpler(e, c, 0);
            if (e.stones() != tidied) System.out.println("made simpler: " + tidied + " stones before, " + e.stones() + " now");
        }
        synchronized (this) {
            if (e == extraction) checked = c;
        }
        // then whether the site has the problem already: the page shows the check meanwhile
        check.twins(e, c);
        // and whether its first moves still work with the opponent winning every ko, which
        // takes minutes: asked last, and not of a problem the site has
        if (c.twins == null || c.twins.twins.isEmpty()) check.levels(e, c);
        System.out.println(c.describe());
    }

    // a quick look at every position of the game, for the ones a problem could be cut from
    synchronized void scan() throws Exception {
        busy();
        if (game == null) throw new IllegalArgumentException("no game is open");
        GameRecord g = game;
        start("going through the game", () -> {
            List<GameScanner.Turn> turns = new GameScanner(props, new Engine(brain())).scan(g);
            synchronized (this) {
                if (g == game) scan = turns;
            }
            long found = turns.stream().filter(t -> t.kind != null).count();
            System.out.println(turns.size() + " positions gone through, " + found + " where stones change hands with who moves first");
        });
    }

    synchronized void extract(int margin) throws Exception {
        busy();
        if (assessment == null) throw new IllegalArgumentException("the position has not been looked at yet");
        extraction = margin < 0 ? new ProblemExtractor(props).extract(assessment) : new ProblemExtractor(props).extract(assessment, margin);
        checked = null;
        built = null;
        saved = null;
    }

    // stones of the group's side that are no part of the problem (EnclosedCut, fromgame.without):
    // the cut is made again without them and without what only they brought in. for the game
    // that is open: another game starts with none. an empty list puts them back
    synchronized void without(String stones) throws Exception {
        busy();
        if (assessment == null) throw new IllegalArgumentException("the position has not been looked at yet");
        if (stones == null || stones.isBlank()) props.remove("fromgame.without");
        else props.setProperty("fromgame.without", stones.trim());
        extract(-1);
    }

    // a click on the problem's board. in its area: a stone it shows goes, a stone of the
    // game it does not show comes back, and an empty point gets a stone of the color given.
    // on its wall: the stone changes color, and back to what the game says at the next click.
    // beyond the wall: the area is widened to the point
    synchronized void toggle(int x, int y, String color) throws Exception {
        busy();
        if (extraction == null) throw new IllegalArgumentException("there is no problem to edit yet");
        if (x < 0 || y < 0 || x >= 19 || y >= 19) throw new IllegalArgumentException("off the board");
        Extraction e = extraction;
        checked = null;
        if (e.enclosed) {
            // no walls and no area to widen: a stone goes or comes wherever the click is
            e.remember();
            if (e.added.board[x][y].stone != Intersection.EMPTY) {
                e.added.board[x][y].stone = Intersection.EMPTY;
                e.patches.remove(new Point(x, y));
            } else if (e.board.board[x][y].stone != Intersection.EMPTY) {
                e.shown[x][y] = !e.shown[x][y];
            } else {
                e.added.board[x][y].stone = "W".equals(color) ? Intersection.WHITE : Intersection.BLACK;
            }
            for (int dx = -1; dx <= 1; dx++)
                for (int dy = -1; dy <= 1; dy++) {
                    int nx = x + dx, ny = y + dy;
                    if (nx >= 0 && ny >= 0 && nx < 19 && ny < 19) e.region[nx][ny] = true;
                }
            // what the change shuts off from the group is inside no more
            e.mend();
        } else if (e.wall[x][y] && e.stone(x, y) == Intersection.EMPTY) {
            int now = e.frame.board[x][y].stone;
            boolean said = e.wallSaid.board[x][y].stone != Intersection.EMPTY;
            e.wallSaid.board[x][y].stone = said ? Intersection.EMPTY : now == Intersection.BLACK ? Intersection.WHITE : Intersection.BLACK;
            new ProblemExtractor(props).frame(e);
        } else if (!e.inArea(x, y)) {
            new ProblemExtractor(props).extend(e, x, y);
        } else if (e.added.board[x][y].stone != Intersection.EMPTY) {
            e.added.board[x][y].stone = Intersection.EMPTY;
        } else if (e.board.board[x][y].stone != Intersection.EMPTY) {
            e.shown[x][y] = !e.shown[x][y];
        } else {
            e.added.board[x][y].stone = "W".equals(color) ? Intersection.WHITE : Intersection.BLACK;
        }
        built = null;
        saved = null;
    }

    // stones taken out of the cut and put into it by name, as cmd=game-try does it
    // (GameProblems.edit): take=N19,O18 and put=BM16,WB12. a stone is taken before one is
    // put, so one can go where the cut had a stone of the other color, which a click cannot do
    synchronized void edit(String take, String put) throws Exception {
        busy();
        if (extraction == null) throw new IllegalArgumentException("there is no problem to edit yet");
        checked = null;
        GameProblems.edit(extraction, take, put);
        built = null;
        saved = null;
    }

    synchronized void solve(String frame, String depth, boolean wrong, boolean check) throws Exception {
        busy();
        if (extraction == null || extraction.empty()) throw new IllegalArgumentException("there is no problem to make a tree for");
        if (!ProblemBuilder.DEPTHS.containsKey(depth)) throw new IllegalArgumentException("no such depth: " + depth);
        built = null;
        saved = null;
        Extraction e = extraction;
        start("making the tree", () -> {
            ProblemBuilder pb = new ProblemBuilder(props, brain());
            builder = pb;
            // what the cut's check made of its first moves with the opponent winning every ko:
            // one that is only a ko beside one that is clean goes into the tree as a wrong move
            CutCheck.Result before;
            synchronized (this) {
                before = e == extraction ? checked : null;
            }
            if (before != null) pb.firstLevels(before.levels);
            ProblemBuilder.Built b = pb.build(game, turn, e, frame, depth, wrong, check);
            synchronized (this) {
                // a tree made of a problem the site has says so first of all
                CutCheck.Result c = e == extraction ? checked : null;
                if (c != null && c.twins != null) b.notes.addAll(0, c.twins.loud());
                // and so does one with a first move left in it as correct that is only a ko
                // with the opponent winning them
                b.notes.addAll(0, CutCheck.loud(pb.firstLevels() != null ? pb.firstLevels() : c == null ? null : c.levels, b.unclean));
                built = b;
            }
            System.out.println("tree made in " + b.seconds + " s: " + b.rightLines + " correct lines, " + b.wrongMoves + " wrong moves and answers");
        });
    }

    synchronized void stop() {
        ProblemBuilder pb = builder;
        if (job != null && job.isAlive() && pb != null) {
            pb.stop();
            System.out.println("stopping: the lines end where they are");
        }
    }

    // the problem with its tree, or its stones alone when no tree was made yet
    synchronized void save() throws Exception {
        boolean tree = built != null && built.sgf != null;
        if (!tree && (extraction == null || extraction.empty())) throw new IllegalArgumentException("there is no problem to save");
        File dir = new File(props.getProperty("fromgame.output_dir", "output"));
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot make " + dir);
        String base = gameFile.getName().replaceAll("(_m\\d+)?\\.sgf$", "");
        File out = new File(dir, base + "_p" + turn + ".sgf");
        String sgf = tree ? built.sgf : ProblemBuilder.bare(game, turn, extraction);
        Files.write(out.toPath(), sgf.getBytes(StandardCharsets.UTF_8));
        saved = out.getPath();
        System.out.println("wrote " + saved);
    }

    // ---- the work ----

    private interface Work {
        void run() throws Exception;
    }

    private void busy() {
        if (job != null && job.isAlive()) throw new IllegalStateException("still " + jobKind + ": wait for it, or stop it");
    }

    private void start(String kind, Work work) {
        jobKind = kind;
        jobError = null;
        jobStarted = System.currentTimeMillis();
        builder = null;
        job = new Thread(() -> {
            try {
                work.run();
            } catch (Throwable t) {
                t.printStackTrace();
                jobError = t.getMessage() == null ? t.toString() : t.getMessage();
                System.out.println("failed: " + jobError);
            }
        }, "fromgame-job");
        job.setDaemon(true);
        job.start();
    }

    private synchronized KataBrain brain() throws Exception {
        if (brain == null || !brain.isAlive()) {
            if (brain != null) brain.stopKataBrain();
            System.out.println("starting katago...");
            brain = CachedBrain.open(props);
        }
        return brain;
    }

    // ---- what the page is shown ----

    synchronized Object state(int logFrom) {
        Map<String, Object> s = new LinkedHashMap<>();
        Map<String, Object> j = new LinkedHashMap<>();
        boolean running = job != null && job.isAlive();
        j.put("running", running);
        j.put("kind", jobKind);
        j.put("error", jobError);
        j.put("seconds", running ? (System.currentTimeMillis() - jobStarted) / 1000 : 0);
        synchronized (log) {
            int from = Math.max(0, logFrom - logDropped);
            j.put("log", new ArrayList<>(log.subList(Math.min(from, log.size()), log.size())));
            j.put("logAt", logDropped + log.size());
        }
        s.put("job", j);
        if (game == null) return s;

        Map<String, Object> g = new LinkedHashMap<>();
        g.put("file", gameFile.getName());
        g.put("turn", turn);
        g.put("turns", game.turns());
        g.put("black", player(game, "PB", "BR"));
        g.put("white", player(game, "PW", "WR"));
        g.put("date", game.info("DT"));
        g.put("result", game.info("RE"));
        g.put("komi", game.komi);
        g.put("rules", game.rules);
        g.put("mover", Intersection.color2katagoname(game.toMove(turn)));
        g.put("rows", rows(game.at(turn).board));
        if (scan != null) {
            List<Map<String, Object>> turns = new ArrayList<>();
            for (GameScanner.Turn t : scan) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("turn", t.turn);
                m.put("mover", t.mover);
                m.put("played", t.played);
                m.put("best", t.best);
                m.put("loss", round(t.loss));
                m.put("missed", t.missed);
                m.put("open", t.open);
                m.put("kind", t.kind);
                turns.add(m);
            }
            g.put("scan", turns);
        }
        if (turn > 0) g.put("last", game.move(turn - 1));
        if (game.move(turn) != null) g.put("next", game.move(turn));
        s.put("game", g);

        Assessment a = assessment;
        if (a != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("best", round(a.lead(a.best)));
            m.put("pass", round(a.lead(a.pass)));
            m.put("value", round(a.value()));
            if (a.played != null) {
                m.put("played", round(a.lead(a.played)));
                m.put("loss", round(a.loss()));
            }
            List<Map<String, Object>> moves = new ArrayList<>();
            for (MoveInfo mi : a.best.moveInfos) {
                if (moves.size() >= 8) break;
                Map<String, Object> mv = new LinkedHashMap<>();
                mv.put("move", mi.move);
                mv.put("visits", mi.visits);
                mv.put("lead", round(a.sign * mi.scoreLead));
                mv.put("prior", round(mi.prior));
                if (!mi.move.equals("pass")) {
                    Point p = Intersection.gtp2point(mi.move);
                    Map<String, Object> h = new LinkedHashMap<>();
                    for (String rank : a.human.keySet()) h.put(rank, round(a.humanPolicy(rank, p)));
                    mv.put("human", h);
                }
                if (mi.pv != null) mv.put("pv", mi.pv.subList(0, Math.min(10, mi.pv.size())));
                moves.add(mv);
            }
            m.put("moves", moves);
            Map<String, Object> human = new LinkedHashMap<>();
            for (Map.Entry<String, double[]> e : a.human.entrySet()) {
                List<Map<String, Object>> top = new ArrayList<>();
                for (Point p : Engine.likely(e.getValue(), 0.03)) {
                    Map<String, Object> t = new LinkedHashMap<>();
                    t.put("move", Engine.gtp(p));
                    t.put("p", round(e.getValue()[p.x + p.y * 19]));
                    top.add(t);
                }
                human.put(e.getKey(), top);
            }
            m.put("human", human);
            double[] swing = new double[361], own = new double[361];
            for (int y = 0; y < 19; y++)
                for (int x = 0; x < 19; x++) {
                    swing[x + y * 19] = Math.round(a.swing(x, y) * 50.0) / 100.0; // 0 to 1
                    own[x + y * 19] = Math.round(a.sign * a.own(a.best, x, y) * 100.0) / 100.0; // black's
                }
            m.put("swing", swing);
            m.put("own", own);
            s.put("assessment", m);
        }

        Extraction e = extraction;
        // a job may be putting a smaller cut in its place (CutCheck.tidy): read whole, under its lock
        if (e != null) synchronized (e) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("margin", e.margin);
            x.put("rows", e.rows());
            x.put("walls", e.wallRows());
            x.put("frame", rows(e.frame));
            x.put("wallStones", e.wallStones());
            x.put("frameNotes", e.frameNotes);
            List<String> region = new ArrayList<>(), added = new ArrayList<>(), stakes = new ArrayList<>(), said = new ArrayList<>();
            for (int y = 0; y < 19; y++) {
                StringBuilder sb = new StringBuilder();
                for (int xx = 0; xx < 19; xx++) {
                    sb.append(e.region[xx][y] ? '1' : '0');
                    if (e.added.board[xx][y].stone != Intersection.EMPTY) added.add(Intersection.toGTPloc(xx, y, 19));
                    if (e.wall[xx][y] && e.wallSaid.board[xx][y].stone != Intersection.EMPTY) said.add(Intersection.toGTPloc(xx, y, 19));
                }
                region.add(sb.toString());
            }
            x.put("said", said);
            for (Point p : e.stakes) stakes.add(Intersection.toGTPloc(p.x, p.y, 19));
            x.put("region", region);
            x.put("stakes", stakes);
            x.put("added", added);
            x.put("stones", e.stones());
            x.put("kills", e.kills());
            x.put("solver", Intersection.color2katagoname(e.solver));
            x.put("notes", e.notes);
            x.put("enclosed", e.enclosed);
            x.put("sgf", ProblemBuilder.bare(game, turn, e));
            List<String> inside = new ArrayList<>(), patches = new ArrayList<>(), leftOut = new ArrayList<>();
            for (int y = 0; y < 19; y++) {
                StringBuilder sb = new StringBuilder();
                for (int xx = 0; xx < 19; xx++) sb.append(e.inside[xx][y] ? '1' : '0');
                inside.add(sb.toString());
            }
            for (Point p : e.patches) patches.add(Intersection.toGTPloc(p.x, p.y, 19));
            // the stones that were the group's and are the wall's (Simplify) are stones the
            // game does not have either
            for (Point p : e.turned) patches.add(Intersection.toGTPloc(p.x, p.y, 19));
            for (Point p : e.leftOut) leftOut.add(Intersection.toGTPloc(p.x, p.y, 19));
            x.put("inside", inside);
            x.put("patches", patches);
            x.put("leftOut", leftOut);
            List<String> without = new ArrayList<>();
            for (Point p : e.without) without.add(Intersection.toGTPloc(p.x, p.y, 19));
            x.put("without", without);
            x.put("open", e.open);
            if (e.local != null) {
                Map<String, Object> l = new LinkedHashMap<>();
                l.put("best", e.local.best);
                l.put("komi", e.local.komi);
                l.put("solved", round(a == null ? 0 : a.sign * e.local.solved.rootInfo.scoreLead));
                l.put("pass", round(a == null ? 0 : a.sign * e.local.pass.rootInfo.scoreLead));
                // what changes hands in this fight, 0 to 1, where both sides could play
                double[] swing = new double[361];
                for (int y = 0; y < 19; y++)
                    for (int xx = 0; xx < 19; xx++) {
                        if (e.local.zone[xx][y]) swing[xx + y * 19] = Math.round(e.local.swing(xx, y) * 50.0) / 100.0;
                    }
                l.put("swing", swing);
                x.put("local", l);
            }
            CutCheck.Result c = checked;
            if (c != null) {
                Map<String, Object> k = new LinkedHashMap<>();
                k.put("verdict", c.verdict);
                k.put("said", c.said());
                k.put("plain", c.plain);
                k.put("bestGame", c.bestGame);
                k.put("bestOwn", c.bestOwn);
                k.put("working", c.working);
                k.put("moves", c.moves);
                k.put("notes", c.notes);
                k.put("seconds", c.seconds);
                k.put("komi", c.own == null ? null : c.own.komi);
                // held against the site's problems: the twins, and the nearest others
                SiteTwins.Result site = c.twins;
                if (site != null) k.put("site", site.rows(4));
                // read with the opponent winning every ko: each working first move's level
                if (c.levels != null) {
                    k.put("levels", c.levels);
                    k.put("clean", c.clean);
                }
                x.put("check", k);
            }
            s.put("extraction", x);
        }

        ProblemBuilder.Built b = built;
        if (b != null) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("frame", b.frame);
            t.put("depth", b.depth);
            t.put("tree", b.tree);
            t.put("difficulty", b.difficulty);
            if (b.diff != null) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("rank", b.diff.rank);
                d.put("level", Math.round(b.diff.level * 10) / 10.0);
                d.put("elo", b.diff.elo);
                d.put("odds", Math.round(b.diff.odds * 100) / 100.0);
                d.put("moves", b.diff.moves);
                d.put("positions", b.diff.positions);
                d.put("cut", b.diff.cut);
                d.put("error", b.diff.error);
                d.put("low", Difficulty.name(b.diff.level - b.diff.error));
                d.put("high", Difficulty.name(b.diff.level + b.diff.error));
                d.put("byRank", b.diff.byRank);
                d.put("where", b.diff.where);
                t.put("diff", d);
            }
            t.put("check", b.check);
            t.put("checkFrame", b.checkFrame);
            t.put("notes", b.notes);
            t.put("sgf", b.sgf);
            t.put("rightLines", b.rightLines);
            t.put("wrongMoves", b.wrongMoves);
            t.put("seconds", b.seconds);
            t.put("stopped", b.stopped);
            // whether every point was tried at every solver's turn and nothing is left open
            t.put("complete", b.complete);
            t.put("added", b.added);
            t.put("refuted", b.refuted);
            t.put("open", b.open);
            t.put("taken", b.taken);
            t.put("doubts", b.doubts);
            t.put("unclean", b.unclean);
            if (b.tried != null) {
                Map<String, Object> au = new LinkedHashMap<>();
                au.put("turns", b.tried.turns());
                au.put("untried", b.tried.untried());
                au.put("reads", b.tried.reads());
                au.put("deeper", b.tried.deeper());
                au.put("unread", b.tried.unread());
                au.put("fewest", b.tried.fewest());
                au.put("most", b.tried.most());
                t.put("tried", au);
            }
            List<String> stakes = new ArrayList<>();
            for (Point p : b.iso.stakes) stakes.add(Intersection.toGTPloc(p.x, p.y, 19));
            t.put("stakes", stakes);
            t.put("komi", b.iso.komi);
            t.put("saved", saved);
            s.put("built", t);
        }
        return s;
    }

    private static List<String> rows(autoprob.go.Board board) {
        List<String> out = new ArrayList<>();
        for (int y = 0; y < 19; y++) {
            StringBuilder sb = new StringBuilder();
            for (int x = 0; x < 19; x++) {
                int st = board.board[x][y].stone;
                sb.append(st == Intersection.BLACK ? 'X' : st == Intersection.WHITE ? 'O' : '.');
            }
            out.add(sb.toString());
        }
        return out;
    }

    private static double round(double d) {
        return Math.round(d * 1000.0) / 1000.0;
    }

    // ---- http ----

    private interface Call {
        Object run() throws Exception;
    }

    private interface Action {
        void run() throws Exception;
    }

    // something the page does: the answer is the state after it, with the log from where the
    // page has it
    private void act(HttpExchange ex, Action action) throws IOException {
        handle(ex, () -> {
            action.run();
            return state(intParam(ex, "log", 0));
        });
    }

    private void handle(HttpExchange ex, Call call) throws IOException {
        int code = 200;
        Object body;
        try {
            body = call.run();
        } catch (IllegalArgumentException | IllegalStateException e) {
            code = 400;
            body = Map.of("error", String.valueOf(e.getMessage()));
        } catch (Exception e) {
            e.printStackTrace();
            code = 500;
            body = Map.of("error", e.getMessage() == null ? e.toString() : e.getMessage());
        }
        byte[] bytes = gson.toJson(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> out = new HashMap<>();
        String q = ex.getRequestURI().getRawQuery();
        if (q == null) return out;
        for (String part : q.split("&")) {
            int i = part.indexOf('=');
            if (i < 0) continue;
            out.put(URLDecoder.decode(part.substring(0, i), StandardCharsets.UTF_8), URLDecoder.decode(part.substring(i + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    private static int intParam(HttpExchange ex, String name, int fallback) {
        String v = query(ex).get(name);
        if (v == null || v.isBlank()) return fallback;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " is not a number: " + v);
        }
    }

    // the page's files, from the working tree when it is there, so that an edit shows at the
    // next reload, and from the classpath otherwise
    private void serveStatic(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        if (path.equals("/")) path = "/index.html";
        if (path.contains("..")) {
            ex.sendResponseHeaders(404, -1);
            return;
        }
        byte[] bytes = null;
        File local = new File("src/main/resources/fromgame" + path);
        if (local.isFile()) {
            bytes = Files.readAllBytes(local.toPath());
        } else {
            try (InputStream in = GameProblemServer.class.getResourceAsStream("/fromgame" + path)) {
                if (in != null) bytes = in.readAllBytes();
            }
        }
        if (bytes == null) {
            ex.sendResponseHeaders(404, -1);
            return;
        }
        String type = path.endsWith(".html") ? "text/html; charset=utf-8" : path.endsWith(".js") ? "text/javascript; charset=utf-8"
                : path.endsWith(".css") ? "text/css; charset=utf-8" : "application/octet-stream";
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
