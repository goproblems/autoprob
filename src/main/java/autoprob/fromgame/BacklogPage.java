package autoprob.fromgame;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** A local view of the active queue. No server, credentials or network requests. */
final class BacklogPage {
    static String render(Connection db, GameBacklog backlog) throws SQLException {
        List<GameBacklog.Item> queued = backlog.items("queued", 0, 0);
        List<GameBacklog.Item> ready = backlog.items("ready", 0, 0);
        String comparison = Files.isRegularFile(backlog.directory().resolve("compare.html"))
                ? "<a href=\"compare.html\" class=\"compare\">Blind review &#8594;</a>" : "";
        StringBuilder cards = new StringBuilder();
        for (var item : queued) card(cards, backlog.directory(), item, false);
        for (var item : ready) card(cards, backlog.directory(), item, true);
        if (cards.isEmpty()) cards.append("<p>Waiting for the next candidate.</p>");
        try (var s = db.createStatement(); var r = s.executeQuery("""
                SELECT count(*), (SELECT file FROM games ORDER BY rowid DESC LIMIT 1),
                (SELECT count(*) FROM candidates WHERE state='held') FROM games""")) {
            r.next();
            String last = r.getString(2);
            return """
                    <!doctype html><html lang=en><meta charset=utf-8><meta name=viewport content="width=device-width, initial-scale=1">
                    <meta http-equiv=refresh content=60><title>AutoProb · Candidate backlog</title>
                    <style>
                    body{font:16px/1.5 system-ui;color:#192d29;background:#f5f6f2;margin:6vh auto;padding:0 5vw;max-width:960px}
                    h1{font-size:clamp(26px,4vw,40px);letter-spacing:-.04em;margin:.25em 0 .7em}
                    small{font-size:12px;letter-spacing:.08em;text-transform:uppercase;color:#49645d;font-weight:650}
                    section{display:flex;flex-wrap:wrap;gap:1px;background:#dbe2da;border:1px solid #dbe2da;border-radius:12px;overflow:hidden}
                    section article{flex:1 0 130px;padding:16px 22px;background:white}section article:first-child{color:#fff;background:#145d49}
                    section b{display:block;font-size:32px;font-variant-numeric:tabular-nums}
                    p,footer{color:#49645d;font-size:14px;overflow-wrap:anywhere}
                    main{display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%%,350px),1fr));gap:22px;margin:24px 0}
                    main article{min-width:0;padding:16px;background:white;border:1px solid #dbe2da;border-radius:14px}
                    header,footer,h2{display:flex;align-items:center;flex-wrap:wrap;gap:8px 14px}
                    header,footer{justify-content:space-between}h2{font-size:17px;margin:0;gap:10px}
                    h2 span{color:#49645d;font-weight:500}h2 i{width:14px;height:14px;border-radius:50%%;border:1px solid #aaa}
                    i.Black{background:#192020;border-color:#192020}i.White{background:#fafafa}
                    .stage{background:#f1f3ef;color:#49645d;font-weight:600;font-size:13px;border-radius:20px;padding:3px 11px}
                    .ready{background:#e1f4e9;color:#145d49}em{color:#965220;font-size:13px}
                    .board{display:block;aspect-ratio:4/3;margin:14px 0;overflow:hidden;border-radius:8px;background:#e9bd7d;cursor:zoom-in}
                    .board img{display:block;width:100%%;height:100%%;object-fit:contain}
                    .board:hover,.board:focus-visible{outline:2px solid #145d49;outline-offset:2px}
                    a{color:#12634e;text-underline-offset:3px}footer a+a{margin-left:16px}
                    .compare{padding:9px 16px;color:white;background:#145d49;border-radius:9px;font-size:14px;font-weight:600;text-decoration:none}
                    </style><body><header><small>AutoProb &nbsp; / &nbsp; Games</small>%s</header><h1>Candidate backlog</h1>
                    <section><article><b>%d</b>Awaiting trees</article><article><b>%d</b>Ready for drafts</article>
                    <article><b>%d</b>Held for checks</article><article><b>%,d</b>Games scanned</article></section>
                    <p>Last completed game &nbsp; %s</p>
                    <main>%s</main>
                    <p>Refreshes every minute. Counts update after a game or a processing step finishes.</p></body></html>
                    """.formatted(comparison, queued.size(), ready.size(), r.getInt(3), r.getInt(1), last == null ? "—" : escape(last), cards);
        }
    }

    private static void card(StringBuilder out, Path directory, GameBacklog.Item item, boolean ready) {
        var v = item.finding();
        String player = "B".equals(v.get("mover").getAsString()) ? "Black" : "White";
        String task = player + " to " + escape(v.get("solver").getAsString());
        out.append("<article><header><h2><span>#").append(item.number()).append("</span><i class=\"")
                .append(player).append("\"></i>").append(task).append("</h2>")
                .append(ready ? "<span class=\"stage ready\">Ready" : "<span class=\"stage\">Queued");
        if (item.detail() != null) out.append(" <em title=\"").append(escape(item.detail())).append("\">Retry</em>");
        out.append("</span></header>");
        try {
            String url = escape(BacklogBoard.image(directory, item).toUri().toASCIIString());
            out.append("<a class=\"board\" target=\"_blank\" rel=\"noopener\" title=\"Open full-size board\" href=\"")
                    .append(url).append("\"><img loading=\"lazy\" decoding=\"async\" src=\"").append(url)
                    .append("\" alt=\"Starting position for #").append(item.number()).append(", ").append(task).append("\"></a>");
        } catch (Exception ex) {
            System.err.println("Unable to draw #" + item.number() + ": " + ex.getMessage());
            out.append("<p>Preview unavailable. Open the cut to see the position.</p>");
        }
        out.append("<footer><span>").append(escape(item.file())).append(" · move ").append(item.turn() + 1).append("</span><span>");
        link(out, Path.of(v.get("problem").getAsString()), "Cut");
        if (v.has("originalProblem")) link(out, Path.of(v.get("originalProblem").getAsString()), "Original");
        link(out, Path.of(v.get("game").getAsString()), "Game");
        if (ready) link(out, directory.resolve(item.tree()), "Tree");
        out.append("</span></footer></article>\n");
    }

    private static void link(StringBuilder out, Path path, String label) {
        out.append("<a href=\"").append(escape(path.toUri().toASCIIString())).append("\">").append(label).append("</a>");
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
