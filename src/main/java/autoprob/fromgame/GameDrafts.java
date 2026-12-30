package autoprob.fromgame;

import autoprob.ApiClient;
import autoprob.api.ProblemDraft;
import autoprob.go.Node;
import autoprob.go.parse.Parser;
import autoprob.problem.DifficultyEstimator;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

// Only the explicit game-draft command can send reviewed trees. The old detector's
// output.post2drafts switch is for Local Choice and can be on by default.
public final class GameDrafts {
    private final Properties props;
    private final ApiClient client = new ApiClient();
    private final Gson json = new Gson();

    public GameDrafts(Properties props) {
        this.props = props;
    }

    public void run(boolean submit) throws Exception {
        String path = props.getProperty("path");
        if (path == null || path.isBlank()) throw new IllegalArgumentException("Supply path=<finished SGF or directory>");
        Path input = Path.of(path);
        List<Path> files;
        if (Files.isDirectory(input)) {
            try (var paths = Files.list(input)) {
                files = paths.filter(Files::isRegularFile)
                        .filter(f -> f.toString().toLowerCase(Locale.ROOT).endsWith(".sgf")).sorted().toList();
            }
        } else {
            files = List.of(input);
        }
        if (files.isEmpty()) throw new IllegalArgumentException("No SGFs in " + input);

        if (!submit) System.out.println("Preview only. No requests will be made.");
        // Check the whole batch before making the first request.
        var drafts = new LinkedHashMap<Path, ProblemDraft>();
        var sources = new HashSet<String>();
        for (Path file : files) {
            ProblemDraft draft = read(file);
            if (!sources.add(draft.sourceId)) {
                throw new IllegalArgumentException(file + " repeats " + draft.sourceId + " in the same batch");
            }
            drafts.put(file, draft);
        }
        if (submit) {
            for (var entry : drafts.entrySet()) send(entry.getKey(), entry.getValue());
        }
    }

    ProblemDraft read(Path file) throws Exception {
        if (!file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".sgf")) {
            throw new IllegalArgumentException("Expected an SGF file: " + file);
        }
        String sgf = Files.readString(file);
        String tree = sgf.strip();
        if (!tree.startsWith("(") || !tree.endsWith(")")) {
            throw new IllegalArgumentException(file + " needs a complete SGF");
        }
        Node root = new Parser().parse(tree);
        if (root.babies.isEmpty() || !root.searchForTheTruth()) {
            throw new IllegalArgumentException(file + " needs a solution tree with RIGHT");
        }
        Path report = file.resolveSibling(file.getFileName().toString().replaceFirst("(?i)\\.sgf$", ".json"));
        if (Files.isRegularFile(report)) {
            JsonObject review = JsonParser.parseString(Files.readString(report)).getAsJsonObject();
            if (review.has("complete") && !review.get("complete").getAsBoolean()) {
                throw new IllegalArgumentException(file + " has an incomplete review");
            }
        }
        String source = root.getXtra("SO");
        if (source == null || !source.matches(".+, move [1-9][0-9]*")) {
            throw new IllegalArgumentException(file + " needs the game and move in SO");
        }
        String values = root.getXtra("GPVALS");
        JsonObject defaults = values == null ? new JsonObject()
                : JsonParser.parseString(values.replace("\\\\", "\\")).getAsJsonObject();
        String genre = defaults.has("genre") ? defaults.get("genre").getAsString() : "life and death";
        String rank = defaults.has("difficulty") ? defaults.get("difficulty").getAsString() : root.getXtra("DIFF");
        if (rank != null && !rank.matches("(?:[1-9]|[12][0-9]|30)k|[1-9]d")) {
            throw new IllegalArgumentException(file + " has an invalid difficulty: " + rank);
        }
        Integer rating = rank == null ? null : DifficultyEstimator.rankname2rank(rank);
        // SO survives renumbering and edits. An omitted category selects the editor queue.
        String sourceId = "autoprob:" + source;
        System.out.printf("%s  %s  %s  %s%n", file.getFileName(), sourceId, genre, rank == null ? "unrated" : rank);
        return new ProblemDraft(sgf, genre, sourceId, null, rating, null);
    }

    static class Rejected extends IOException {
        Rejected(int status, String message) {
            super("HTTP " + status + " " + message);
        }
    }

    JsonObject send(Path file, ProblemDraft draft) throws Exception {
        var response = client.makePostRequest("api.problem.drafts", null, json.toJson(draft), JsonObject.class, props);
        if (!response.isSuccess()) {
            int status = response.getStatusCode();
            if (status == 400 || status == 409 || status == 422) {
                throw new Rejected(status, file + ": " + response.getErrorMessage());
            }
            throw new IOException(file + ": HTTP " + response.getStatusCode() + " " + response.getErrorMessage());
        }
        JsonObject result = response.getData();
        int id = result.get("id").getAsInt();
        if (id <= 0) throw new IOException("Missing draft ID for " + file);
        JsonObject receipt = new JsonObject();
        receipt.addProperty("sourceId", draft.sourceId);
        receipt.addProperty("id", id);
        receipt.addProperty("status", result.get("status").getAsString());
        receipt.addProperty("url", props.getProperty("baseurl") + "problem-drafts/" + id + "/resolve");
        Files.writeString(file.resolveSibling(file.getFileName() + ".draft.json"), json.toJson(receipt) + "\n");
        System.out.println((response.getStatusCode() == 201 ? "Created " : "Existing ") + receipt);
        return receipt;
    }
}
