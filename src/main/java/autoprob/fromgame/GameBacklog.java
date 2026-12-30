package autoprob.fromgame;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** A durable queue alongside the search journal. One writer per stage, concurrent readers. */
final class GameBacklog implements AutoCloseable {
    record Item(int number, String file, int turn, JsonObject finding, String tree, String digest, String detail, String reviewUrl) {
        String source() {
            return "autoprob:" + file.replaceFirst("(?i)(_m\\d+)?\\.sgf$", "") + ", move " + (turn + 1);
        }
    }

    private final Path path;
    private final Connection db;
    private final List<FileChannel> locks = new ArrayList<>();

    static GameBacklog forSearch(Properties props) throws Exception {
        if (props.getProperty("fromgame.backlog", "").isBlank() || !props.getProperty("fromgame.search_only", "").isBlank()) {
            return null;
        }
        return new GameBacklog(props, "scan");
    }

    GameBacklog(Properties props, String... stages) throws Exception {
        String configured = props.getProperty("fromgame.backlog", "");
        if (configured.isBlank()) throw new IllegalArgumentException("Set fromgame.backlog to the local SQLite file");
        path = Path.of(configured).toAbsolutePath().normalize();
        Files.createDirectories(path.getParent());
        db = DriverManager.getConnection("jdbc:sqlite:" + path);
        try (var s = db.createStatement()) {
            s.execute("PRAGMA busy_timeout=15000");
            s.execute("CREATE TABLE IF NOT EXISTS games(file TEXT PRIMARY KEY, scanned_at TEXT, candidates INTEGER NOT NULL)");
            s.execute("""
                    CREATE TABLE IF NOT EXISTS candidates(
                      number INTEGER PRIMARY KEY, file TEXT NOT NULL, turn INTEGER NOT NULL, finding TEXT NOT NULL,
                      state TEXT NOT NULL DEFAULT 'queued', detail TEXT, tree TEXT, digest TEXT, rank TEXT,
                      draft_id INTEGER, review_url TEXT, updated TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                      UNIQUE(file, turn))""");
            for (String stage : stages) {
                FileChannel channel = FileChannel.open(sidecar(stage + ".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                locks.add(channel);
                if (channel.tryLock() == null) throw new IOException("Backlog " + stage + " is already running");
            }
        } catch (Exception ex) {
            close();
            throw ex;
        }
    }

    Path directory() {
        return path.getParent();
    }

    private Path sidecar(String suffix) {
        return path.resolveSibling(path.getFileName() + "." + suffix);
    }

    boolean stopRequested() throws IOException {
        if (!Files.deleteIfExists(sidecar("stop"))) return false;
        System.out.println("Stopping before the next game.");
        return true;
    }

    private boolean scanning() throws IOException {
        try (var c = FileChannel.open(sidecar("scan.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = c.tryLock()) {
            return lock == null;
        } catch (java.nio.channels.OverlappingFileLockException ex) {
            return true;
        }
    }

    void requestStop() throws IOException {
        if (!scanning()) throw new IllegalStateException("No scanner running");
        Files.writeString(sidecar("stop"), "stop after this game\n");
        System.out.println("Stop requested after the current game.");
    }

    // Only the scanner or an explicit offline import owns the scan lock. Status
    // never opens a journal that the scanner may be in the middle of appending to.
    void sync(Path record) throws Exception {
        if (!Files.exists(record)) return;
        db.setAutoCommit(false);
        try (var lines = Files.newBufferedReader(record)) {
            for (String line; (line = lines.readLine()) != null; ) {
                if (!line.isBlank()) index(line);
            }
            db.commit();
        } catch (Exception ex) {
            db.rollback();
            throw ex;
        } finally {
            db.setAutoCommit(true);
        }
        refreshPage();
    }

    void record(String line) throws SQLException {
        db.setAutoCommit(false);
        try {
            index(line);
            db.commit();
        } catch (Exception ex) {
            db.rollback();
            throw ex;
        } finally {
            db.setAutoCommit(true);
        }
        refreshPage();
    }

    private void index(String line) throws SQLException {
        JsonObject game = JsonParser.parseString(line).getAsJsonObject();
        if (!game.has("file")) return;
        String file = game.get("file").getAsString();
        int count = game.has("candidates") ? game.get("candidates").getAsInt() : 0;
        try (var s = db.prepareStatement("INSERT INTO games VALUES(?,?,?) ON CONFLICT(file) DO NOTHING")) {
            s.setString(1, file);
            s.setString(2, game.has("at") ? game.get("at").getAsString() : "");
            s.setInt(3, count);
            s.executeUpdate();
        }
        if (!game.has("looked")) return;
        for (JsonElement value : game.getAsJsonArray("looked")) {
            JsonObject position = value.getAsJsonObject();
            if (!position.has("result") || !"candidate".equals(position.get("result").getAsString())) continue;
            try (var s = db.prepareStatement("""
                    INSERT INTO candidates(file,turn,finding) VALUES(?,?,?)
                    ON CONFLICT(file,turn) DO NOTHING RETURNING number""")) {
                s.setString(1, file);
                s.setInt(2, position.get("turn").getAsInt());
                s.setString(3, position.toString());
                try (var r = s.executeQuery()) {
                    if (r.next()) System.out.println("Queued #" + r.getInt(1) + " " + file + " after move " + position.get("turn"));
                }
            }
        }
    }

    void archive(int through) throws SQLException {
        if (through < 1) throw new IllegalArgumentException("Give the last candidate number as through=<number>");
        try (var s = db.prepareStatement("""
                UPDATE candidates SET state='archived',detail='Passed over',updated=CURRENT_TIMESTAMP
                WHERE state='queued' AND number<=?""")) {
            s.setInt(1, through);
            System.out.println("Archived " + s.executeUpdate() + " queued candidates through #" + through);
        }
        refreshPage();
    }

    List<Item> items(String state, int after, int limit) throws SQLException {
        var list = new ArrayList<Item>();
        try (var s = db.prepareStatement("SELECT * FROM candidates WHERE state=? AND number>? ORDER BY number LIMIT ?")) {
            s.setString(1, state);
            s.setInt(2, after);
            s.setInt(3, limit == 0 ? -1 : limit);
            try (var r = s.executeQuery()) {
                while (r.next()) list.add(new Item(r.getInt("number"), r.getString("file"), r.getInt("turn"),
                        JsonParser.parseString(r.getString("finding")).getAsJsonObject(), r.getString("tree"), r.getString("digest"),
                        r.getString("detail"), r.getString("review_url")));
            }
        }
        return list;
    }

    // Keep the scanner's journal and original SGF intact. A future sync never
    // replaces an existing finding for this game and turn.
    void simplified(Item item, JsonObject finding) throws SQLException {
        try (var s = db.prepareStatement("""
                UPDATE candidates SET finding=?,detail=NULL,updated=CURRENT_TIMESTAMP
                WHERE number=? AND state='queued'""")) {
            s.setString(1, finding.toString());
            s.setInt(2, item.number());
            if (s.executeUpdate() != 1) throw new SQLException("Candidate changed while simplifying #" + item.number());
        }
        refreshPage();
    }

    // The old state stays durable while the engine or the API is busy. Only
    // advance after the artifacts (or the site's receipt) have been saved.
    Item built(Item item, Path tree, String digest, String rank) throws SQLException {
        String name = directory().relativize(tree).toString().replace('\\', '/');
        try (var s = db.prepareStatement("""
                UPDATE candidates SET state='ready',tree=?,digest=?,rank=?,detail=NULL,updated=CURRENT_TIMESTAMP
                WHERE number=? AND state='queued'""")) {
            s.setString(1, name);
            s.setString(2, digest);
            s.setString(3, rank);
            s.setInt(4, item.number());
            if (s.executeUpdate() != 1) throw new SQLException("Candidate changed while building #" + item.number());
        }
        refreshPage();
        return new Item(item.number(), item.file(), item.turn(), item.finding(), name, digest, null, null);
    }

    void submitted(Item item, JsonObject receipt) throws SQLException {
        try (var s = db.prepareStatement("""
                UPDATE candidates SET state='submitted',draft_id=?,review_url=?,detail=NULL,updated=CURRENT_TIMESTAMP
                WHERE number=? AND state='ready'""")) {
            s.setInt(1, receipt.get("id").getAsInt());
            s.setString(2, receipt.get("url").getAsString());
            s.setInt(3, item.number());
            if (s.executeUpdate() != 1) throw new SQLException("Candidate changed while submitting #" + item.number());
        }
        refreshPage();
    }

    void note(Item item, String state, String detail) throws SQLException {
        try (var s = db.prepareStatement("""
                UPDATE candidates SET state=?,detail=?,updated=CURRENT_TIMESTAMP
                WHERE number=? AND state=?""")) {
            s.setString(1, state);
            s.setString(2, detail);
            s.setInt(3, item.number());
            s.setString(4, item.tree() == null ? "queued" : "ready");
            if (s.executeUpdate() != 1) throw new SQLException("Candidate changed while recording #" + item.number());
        }
        System.out.println("#" + item.number() + " " + state + " " + detail);
        refreshPage();
    }

    // The page is a disposable view. A locked or unavailable page must never
    // interrupt the scanner or cause a successful draft to be sent again.
    void refreshPage() {
        try {
            String name = path.getFileName().toString().replaceFirst("(?i)\\.sqlite$", "") + ".html";
            String html = BacklogPage.render(db, this);
            Path temp = Files.createTempFile(directory(), "backlog-", ".tmp");
            try {
                Files.writeString(temp, html);
                Files.move(temp, directory().resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (Exception ex) {
            System.err.println("Unable to update the local backlog page: " + ex.getMessage());
        }
    }

    void status() throws SQLException, IOException {
        try (var s = db.createStatement(); var r = s.executeQuery("""
                SELECT (SELECT count(*) FROM games),count(*),count(*) FILTER(WHERE state='queued'),
                       count(*) FILTER(WHERE state='ready'),max(number) FROM candidates""")) {
            r.next();
            System.out.printf("Backlog: %d queued for trees, %d ready for drafts. Scanner %s. %d games recorded, %d candidates total, next #%d.%n",
                    r.getInt(3), r.getInt(4), scanning() ? "running" : "idle", r.getInt(1), r.getInt(2), r.getInt(5) + 1);
        }
        try (var s = db.createStatement(); var r = s.executeQuery("SELECT state,count(*) FROM candidates GROUP BY state ORDER BY state")) {
            while (r.next()) System.out.println(r.getString(1) + " " + r.getInt(2));
        }
    }

    @Override public void close() throws Exception {
        try {
            db.close();
        } finally {
            for (var lock : locks) lock.close();
        }
    }
}
