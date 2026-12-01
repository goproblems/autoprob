package autoprob.fromgame;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import autoprob.KataBrain;
import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.go.parse.Parser;
import autoprob.go.parse.SmallBoard;

// cmd=game-diff-sample: what players of each rank play in problems whose difficulty the site
// already knows, so that a new problem's difficulty can be estimated the way theirs would
// have been (Difficulty holds the estimate; tools/difficulty_fit.py reads the problems from
// the site, and makes the fit from what this writes).
//
// it reads a folder of problems laid out as the crawl keeps its own (diff.dir, difficulty:
// problems.jsonl with an id and the site's rank on each line, sgf/gp-<id>.sgf), and for
// each one walks the correct tree. at every position where the solver has to choose it asks
// the human net what players of each rank on the ladder play there, on the problem's own
// board as the site shows it. a line per problem goes to diff.out (sample.jsonl in the
// folder): the positions, which of their moves are right and what they lead to, and the
// policies, so that every way of turning them into one number can be tried without asking
// katago again. a problem already in the file is passed over, so a run can be taken up
// again; diff.max_nodes (24) is the most positions of a tree that are looked at, and a
// tree with more is marked as cut (measure those again with more room into the same file:
// the fit takes a problem's last line).
//
// the crawl's own folder will not do as a sample: its problems are a few months old and
// have had a handful of tries each, so the site's rank of them is still their author's.
//
// the problems go in turn by the site's rank, so that however far a run gets the ranks are
// evenly covered: the site has a dozen 30 kyu problems for every 6 dan one.
public class DifficultySample {
    private final Properties props;
    private final String[] ranks;
    private final int maxNodes;
    private final double keep;
    private final int symmetries;
    private final Gson gson = new Gson();

    public DifficultySample(Properties props) {
        this.props = props;
        this.ranks = props.getProperty("diff.ranks", String.join(",", ProblemBuilder.LADDER)).split(",");
        this.maxNodes = Integer.parseInt(props.getProperty("diff.max_nodes", "24"));
        this.keep = Double.parseDouble(props.getProperty("diff.keep_policy", "0.0005"));
        this.symmetries = Integer.parseInt(props.getProperty("diff.symmetries", "8"));
    }

    public void run() throws Exception {
        File dir = new File(props.getProperty("diff.dir", "difficulty"));
        File out = new File(props.getProperty("diff.out", new File(dir, "sample.jsonl").getPath()));
        int max = Integer.parseInt(props.getProperty("diff.max", "0"));
        Set<Integer> done = new HashSet<>();
        if (out.isFile()) {
            for (String line : Files.readAllLines(out.toPath())) {
                if (line.isBlank()) continue;
                try {
                    done.add(JsonParser.parseString(line).getAsJsonObject().get("id").getAsInt());
                } catch (Exception e) {
                    // a line cut short by a stopped run
                }
            }
        }
        List<int[]> order = order(dir);
        System.out.println("problems with a rank and an sgf: " + order.size() + ", sampled already: " + done.size());
        KataBrain brain = new KataBrain(props);
        long t0 = System.currentTimeMillis();
        int n = 0, failed = 0;
        long asked = 0;
        try (PrintWriter pw = new PrintWriter(new FileWriter(out, StandardCharsets.UTF_8, true))) {
            for (int[] p : order) {
                if (max > 0 && n >= max) break;
                if (done.contains(p[0])) continue;
                try {
                    Map<String, Object> row = sample(brain, new File(dir, "sgf/gp-" + p[0] + ".sgf"));
                    row.put("id", p[0]);
                    row.put("level", p[1]);
                    asked += ((List<?>) row.get("nodes")).size() * (long) ranks.length;
                    pw.println(gson.toJson(row));
                    pw.flush();
                    n++;
                } catch (Exception e) {
                    failed++;
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", p[0]);
                    row.put("level", p[1]);
                    row.put("error", String.valueOf(e.getMessage() == null ? e : e.getMessage()));
                    pw.println(gson.toJson(row));
                    pw.flush();
                    if (!brain.isAlive()) throw e;
                }
                if ((n + failed) % 25 == 0) {
                    long s = Math.max(1, (System.currentTimeMillis() - t0) / 1000);
                    System.out.println("sampled " + n + ", passed over " + failed + ", " + asked + " positions asked in " + s + " s (" + asked / s + " a second)");
                }
            }
        } finally {
            brain.stopKataBrain();
        }
        System.out.println("done: sampled " + n + ", passed over " + failed + ", in " + (System.currentTimeMillis() - t0) / 1000 + " s");
    }

    // the problems, one of each rank in turn, the ones of a rank in an order that is the same
    // every run: {id, level}, level as the site counts them (0 is 30 kyu, 30 is 1 dan)
    private List<int[]> order(File dir) throws Exception {
        Map<Integer, List<Integer>> byLevel = new TreeMap<>();
        Pattern rank = Pattern.compile("(\\d+) (kyu|dan)");
        for (String line : Files.readAllLines(new File(dir, "problems.jsonl").toPath())) {
            if (line.isBlank()) continue;
            JsonObject o = JsonParser.parseString(line).getAsJsonObject();
            if (!o.has("difficulty") || o.get("difficulty").isJsonNull()) continue;
            Matcher m = rank.matcher(o.get("difficulty").getAsString());
            if (!m.find()) continue;
            int id = o.get("id").getAsInt();
            if (!new File(dir, "sgf/gp-" + id + ".sgf").isFile()) continue;
            int level = m.group(2).equals("kyu") ? 30 - Integer.parseInt(m.group(1)) : 29 + Integer.parseInt(m.group(1));
            List<Integer> ids = byLevel.computeIfAbsent(level, k -> new ArrayList<>());
            if (!ids.contains(id)) ids.add(id);
        }
        Random random = new Random(20261126);
        for (List<Integer> ids : byLevel.values()) {
            Collections.sort(ids);
            Collections.shuffle(ids, random);
        }
        List<int[]> out = new ArrayList<>();
        for (int round = 0; ; round++) {
            boolean any = false;
            for (Map.Entry<Integer, List<Integer>> e : byLevel.entrySet()) {
                if (round >= e.getValue().size()) continue;
                out.add(new int[]{e.getValue().get(round), e.getKey()});
                any = true;
            }
            if (!any) break;
        }
        return out;
    }

    // one problem: its positions where the solver chooses, and what each rank plays at them
    Map<String, Object> sample(KataBrain brain, File file) throws Exception {
        String sgf = Files.readString(file.toPath());
        SmallBoard.Embedded board = SmallBoard.toNineteen(sgf);
        Node root = new Parser().parse(board.sgf());
        if (root.babies.isEmpty() || !root.searchForTheTruth()) throw new IllegalArgumentException("no correct line in the tree");

        boolean[] cut = new boolean[1];
        List<Difficulty.Position> positions = Difficulty.positions(root, maxNodes, cut);
        double[][] katago = new double[positions.size()][];
        double[][][] human = Difficulty.ask(brain, positions, ranks, katago, symmetries);

        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < positions.size(); i++) {
            Difficulty.Position pos = positions.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("depth", depth(pos.node));
            row.put("board", stones(pos.node));
            row.put("toMove", pos.node.getToMove() == Intersection.BLACK ? "B" : "W");
            row.put("force", pos.node.forceMove);
            List<Map<String, Object>> kids = new ArrayList<>();
            for (Difficulty.Move move : pos.moves) {
                Map<String, Object> k = new LinkedHashMap<>();
                k.put("at", move.at.x + move.at.y * 19);
                k.put("right", move.right);
                k.put("solved", move.solved);
                if (move.right && !move.solved) {
                    List<Map<String, Object>> replies = new ArrayList<>();
                    for (Difficulty.Reply reply : move.replies) {
                        Map<String, Object> rp = new LinkedHashMap<>();
                        rp.put("at", reply.at.x + reply.at.y * 19);
                        rp.put("choice", reply.choice);
                        rp.put("right", reply.right);
                        rp.put("solved", reply.solved);
                        if (reply.cut) rp.put("cut", true);
                        rp.put("node", reply.next);
                        replies.add(rp);
                    }
                    k.put("replies", replies);
                }
                kids.add(k);
            }
            row.put("kids", kids);
            if (katago[i] != null) row.put("katago", sparse(katago[i]));
            Map<String, Object> byRank = new LinkedHashMap<>();
            for (int r = 0; r < ranks.length; r++) byRank.put(ranks[r].trim(), sparse(human[i][r]));
            row.put("human", byRank);
            rows.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("size", board.size());
        out.put("dx", board.dx());
        out.put("dy", board.dy());
        out.put("cut", cut[0]);
        out.put("nodes", rows);
        return out;
    }

    // a policy as {point: share} for the points with a share worth keeping, pass at 361
    private Map<String, Double> sparse(double[] policy) {
        Map<String, Double> out = new LinkedHashMap<>();
        for (int i = 0; i < policy.length && i <= 361; i++) {
            if (policy[i] >= keep) out.put(String.valueOf(i), Math.round(policy[i] * 10000) / 10000.0);
        }
        return out;
    }

    private static int depth(Node n) {
        int d = 0;
        for (Node m = n; m.mom != null; m = m.mom) d++;
        return d;
    }

    // the stones as 361 characters, row by row from the top: . X O
    static String stones(Node n) {
        StringBuilder sb = new StringBuilder(361);
        for (int y = 0; y < 19; y++)
            for (int x = 0; x < 19; x++) {
                int s = n.board.board[x][y].stone;
                sb.append(s == Intersection.BLACK ? 'X' : s == Intersection.WHITE ? 'O' : '.');
            }
        return sb.toString();
    }
}
