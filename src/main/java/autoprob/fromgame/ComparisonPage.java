package autoprob.fromgame;

import autoprob.fromgame.GameBacklog.Item;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.go.parse.Parser;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.awt.Point;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** A portable ballot. Render only frozen, audited SGFs, without any links to the answer key. */
final class ComparisonPage {
    private record Position(String board, String move, String comment, boolean right, List<Position> children) {}
    private record Pair(String id, String task, Position left, Position right) {}
    private record Key(int number, boolean editedLeft, String decision, String note) {}
    private record Study(String id, List<Pair> pairs, List<Key> key, JsonObject metrics) {}

    static void generate(GameBacklog backlog, int limit) throws Exception {
        var folder = backlog.directory();
        var panel = GameReview.json(folder.resolve("decisions.json"));
        var choices = panel.getAsJsonObject("choices");
        var edits = Files.exists(folder.resolve("edits.json")) ? GameReview.json(folder.resolve("edits.json")) : new JsonObject();
        int count = limit > 0 ? limit : 25;
        var items = backlog.items("ready", 0, count);
        if (items.size() != count) throw new IllegalArgumentException("Need " + count + " passing baselines");
        Path seedFile = folder.resolve("shuffle.txt");
        if (!Files.exists(seedFile)) {
            Files.writeString(seedFile, Long.toString(new SecureRandom().nextLong()));
        }
        var rng = new Random(Long.parseLong(Files.readString(seedFile).trim()));
        Collections.shuffle(items, rng);
        var pairs = new ArrayList<Pair>();
        var key = new ArrayList<Key>();
        int leftCount = (count + rng.nextInt(2)) / 2;
        for (Item item : items) {
            String n = String.valueOf(item.number());
            if (!choices.has(n)) throw new IllegalArgumentException("Missing editorial decision for #" + n);
            JsonObject choice = choices.getAsJsonObject(n);
            String decision = choice.get("decision").getAsString();
            String note = choice.get("note").getAsString();
            if (!List.of("keep", "edit", "reject").contains(decision) || note.isBlank()) {
                throw new IllegalArgumentException("Invalid decision for #" + n);
            }
            String original = verified(folder.resolve(item.tree()), item.digest(), item);
            String revision = original;
            if ("edit".equals(decision)) {
                var stem = GameReview.stem(item, edits.getAsJsonObject(n));
                var audit = GameReview.json(folder.resolve("reviewed/" + stem + ".json"));
                if (!audit.get("complete").getAsBoolean() || !audit.get("edit").equals(edits.get(n))) {
                    throw new IllegalArgumentException("Unconfirmed revision for #" + n);
                }
                revision = verified(folder.resolve("reviewed/" + stem + ".sgf"), audit.get("digest").getAsString(), item);
                if (original.equals(revision)) throw new IllegalArgumentException("No change for #" + n);
            }
            boolean left = rng.nextInt(count - pairs.size()) < leftCount;
            if (left) leftCount--;
            var a = position(new Parser().parse(original));
            var b = revision.equals(original) ? a : position(new Parser().parse(revision));
            var f = item.finding();
            String task = ("B".equals(f.get("mover").getAsString()) ? "Black" : "White") + " to " + f.get("solver").getAsString();
            String id = GameProcessor.digest(item.digest() + "/" + revision + "/" + left + "/" + decision).substring(0, 20);
            pairs.add(new Pair(id, task, left ? b : a, left ? a : b));
            key.add(new Key(item.number(), left, decision, note));
        }
        var id = GameProcessor.digest(String.join(",", pairs.stream().map(Pair::id).toList())).substring(0, 20);
        var data = new Study(id, pairs, key, panel.getAsJsonObject("metrics"));
        // Gson escapes HTML-sensitive characters, including '<' in any SGF comment.
        String page = resource("comparison.html")
                .replace("/* STYLE */", resource("comparison.css"))
                .replace("/* SCRIPT */", resource("comparison.js"))
                .replace("/* STUDY */", new Gson().toJson(data));
        GameProcessor.write(folder.resolve("compare.html"), page);
        backlog.refreshPage();
        System.out.println(count + " pairs saved to " + folder.resolve("compare.html"));
    }

    static String verified(Path tree, String digest, Item item) throws Exception {
        var audit = GameReview.json(tree.resolveSibling(tree.getFileName().toString().replaceFirst("\\.sgf$", ".json")));
        String sgf = Files.readString(tree);
        Node root = new Parser().parse(sgf);
        if (!audit.get("complete").getAsBoolean() || audit.get("candidate").getAsInt() != item.number()
                || !GameProcessor.digest(sgf).equals(digest) || !root.searchForTheTruth()
                || !item.source().equals("autoprob:" + root.getXtra("SO"))) {
            throw new IllegalArgumentException("Tree or audit changed for #" + item.number());
        }
        return sgf;
    }

    // Keep the same captures and legal continuations as the SGF parser, even when offline.
    private static Position position(Node node) {
        StringBuilder board = new StringBuilder(361);
        for (int y = 0; y < 19; y++) for (int x = 0; x < 19; x++) {
            var at = node.board.board[x][y];
            char c = at.stone == Intersection.BLACK ? 'B' : at.stone == Intersection.WHITE ? 'W' : '.';
            board.append(at.markup == Intersection.MARK_TRIANGLE ? Character.toLowerCase(c) : c);
        }
        Point move = node.findMove();
        return new Position(board.toString(), move == null ? "" : Engine.gtp(move),
                node.comment == null ? "" : node.comment.strip(), node.result == Intersection.RIGHT,
                node.babies.stream().map(ComparisonPage::position).toList());
    }

    private static String resource(String name) throws Exception {
        try (var in = ComparisonPage.class.getResourceAsStream("/fromgame/" + name)) {
            if (in == null) throw new IllegalStateException("Missing viewer resource " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
