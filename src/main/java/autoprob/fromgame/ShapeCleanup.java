package autoprob.fromgame;

import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.go.parse.Parser;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import java.awt.Point;
import java.util.*;

/** Geometric suggestions for the editor. Only GameReview can validate a new tree. */
final class ShapeCleanup {
    private static final int N = 19, EMPTY = Intersection.EMPTY;
    private static final int[][] ADJ = new int[N * N][];
    static {
        for (int i = 0; i < ADJ.length; i++) {
            var points = new ArrayList<Integer>(4);
            if (i >= N) points.add(i - N);
            if (i % N != 0) points.add(i - 1);
            if (i % N != N - 1) points.add(i + 1);
            if (i < N * (N - 1)) points.add(i + N);
            ADJ[i] = points.stream().mapToInt(x -> x).toArray();
        }
    }

    private record Suggestion(String change, int stones, List<String> blocks, JsonObject edit) {}
    private record Review(String source, String digest, int stones, List<String> blocks,
                          List<String> capturedSquares, List<Suggestion> suggestions) {}
    private final int[] board = new int[N * N];
    private final boolean[][] inside;
    private final int outside;
    private final Set<Integer> target = new HashSet<>(), moves = new HashSet<>(), locked = new HashSet<>();
    private final List<Integer> squares;
    private final List<String> captures = new ArrayList<>();
    private final List<Set<Integer>> groups = new ArrayList<>();
    private final Map<String, Suggestion> options = new LinkedHashMap<>();

    static void suggest(GameBacklog backlog, int candidate, int limit) throws Exception {
        var rows = new LinkedHashMap<Integer, Review>();
        var folder = backlog.directory();
        for (var item : backlog.items("ready", candidate > 0 ? candidate - 1 : 0, candidate > 0 ? 1 : limit)) {
            if (candidate > 0 && item.number() != candidate) break;
            var sgf = ComparisonPage.verified(folder.resolve(item.tree()), item.digest(), item);
            var cut = GameProcessor.load(item).cut();
            var cleanup = new ShapeCleanup(cut, new Parser().parse(sgf));
            var suggestions = cleanup.suggestions();
            rows.put(item.number(), new Review(item.source(), item.digest(), cut.stones(),
                    names(cleanup.squares), cleanup.captures, suggestions));
            System.out.printf("#%d  %d stones, %d blocks, %d captured intact, %d suggestions%n",
                    item.number(), cut.stones(), cleanup.squares.size(), cleanup.captures.size(), suggestions.size());
        }
        if (rows.isEmpty()) throw new IllegalArgumentException("No matching ready tree");
        var dest = folder.resolve(candidate > 0 ? "cleanup-" + candidate + ".json" : "cleanup.json");
        GameProcessor.write(dest, new GsonBuilder().setPrettyPrinting().create().toJson(rows));
        System.out.println("Proposals for review in " + dest);
    }

    private ShapeCleanup(Extraction cut, Node tree) {
        outside = cut.attacker();
        inside = cut.inside;
        for (int i = 0; i < board.length; i++) board[i] = cut.stone(i % N, i / N);
        for (Point p : cut.stakes) target.add(p.x + N * p.y);
        for (Node child : tree.babies) if (child.searchForTheTruth()) {
            Point p = child.findMove();
            moves.add(p.x + N * p.y);
        }
        var seen = new HashSet<Integer>();
        for (int p : target) {
            if (seen.contains(p)) continue;
            var group = chain(board, p);
            groups.add(group);
            seen.addAll(group);
        }
        squares = squares(board);
        for (int p : squares) {
            var four = block(p);
            if (chain(board, p).size() == 4 && captured(tree, four, board[p])) {
                captures.add(name(p));
                locked.addAll(four);
            }
        }
        // Preserve single-point eyes, including their corners. On the edge
        // just one changed diagonal can turn a real eye into a false one.
        for (int p = 0; p < board.length; p++) {
            if (board[p] != EMPTY) continue;
            int color = board[ADJ[p][0]];
            if (color == EMPTY || color == outside || Arrays.stream(ADJ[p]).anyMatch(q -> board[q] != color)) continue;
            for (int y = Math.max(0, p / N - 1); y <= Math.min(N - 1, p / N + 1); y++)
                for (int x = Math.max(0, p % N - 1); x <= Math.min(N - 1, p % N + 1); x++)
                    locked.add(x + N * y);
        }
    }

    private static String name(int i) { return Intersection.toGTPloc(i % N, i / N, N); }
    private static List<String> names(Collection<Integer> points) {
        return points.stream().sorted().map(ShapeCleanup::name).toList();
    }
    private static List<Integer> block(int p) { return List.of(p, p + 1, p + N, p + N + 1); }

    private static List<Integer> squares(int[] b) {
        var found = new ArrayList<Integer>();
        for (int p = 0; p < b.length - N; p++) {
            if (p % N == N - 1 || b[p] == EMPTY) continue;
            if (b[p] == b[p+1] && b[p] == b[p+N] && b[p] == b[p+N+1]) found.add(p);
        }
        return found;
    }

    // A four-stone sacrifice is meaningful. It must be exactly that chain at
    // capture time. A square buried in a larger captured string doesn't count.
    private static boolean captured(Node n, List<Integer> four, int color) {
        for (int p : four) {
            if (n.board.board[p % N][p / N].stone != color) return false;
        }
        boolean alone = true;
        for (int p : four) for (int q : ADJ[p]) {
            if (!four.contains(q) && n.board.board[q % N][q / N].stone == color) alone = false;
        }
        for (Node child : n.babies) {
            if (alone && four.stream().allMatch(p -> child.board.board[p % N][p / N].stone == EMPTY)) return true;
            if (captured(child, four, color)) return true;
        }
        return false;
    }

    private static Set<Integer> chain(int[] b, int start) {
        var seen = new HashSet<Integer>();
        var todo = new ArrayDeque<Integer>();
        seen.add(start);
        todo.add(start);
        while (!todo.isEmpty()) {
            int p = todo.remove();
            for (int q : ADJ[p]) if (b[q] == b[start] && seen.add(q)) todo.add(q);
        }
        return seen;
    }

    private static Set<Integer> liberties(int[] b, Set<Integer> group) {
        var free = new HashSet<Integer>();
        for (int p : group) for (int q : ADJ[p]) if (b[q] == EMPTY) free.add(q);
        return free;
    }

    private boolean nearMove(int p) {
        for (int q : moves) {
            if (Math.max(Math.abs(q % N - p % N), Math.abs(q / N - p / N)) <= 1) return true;
        }
        return false;
    }

    // Preserve connectivity and liberty count of each surviving target chain.
    // A distant, separate appendage may disappear entirely. Never lose a
    // capturing stone, shorten a chain in atari or join two target chains.
    private boolean viable(int[] b) {
        if (moves.stream().anyMatch(p -> b[p] != EMPTY) || locked.stream().anyMatch(p -> board[p] != b[p])) return false;
        boolean remains = false;
        for (var group : groups) {
            int first = -1, kept = 0;
            for (int p : group) {
                if (b[p] == board[p]) { first = p; kept++; }
                else if (nearMove(p) || board[p] == outside) return false;
            }
            if (kept == 0) {
                if (group.size() < 3 || liberties(board, group).size() <= 1) return false;
                continue;
            }
            remains |= board[first] != outside;
            var after = chain(b, first);
            if (after.size() != kept || !group.containsAll(after)) return false;
            var before = liberties(board, group);
            if (kept < group.size() && (kept < 2 || before.size() <= 1)) return false;
            if (liberties(b, after).size() != before.size()) return false;
        }
        if (!remains) return false;
        var seen = new HashSet<Integer>();
        for (int p = 0; p < b.length; p++) if (b[p] != EMPTY && !seen.contains(p)) {
            var group = chain(b, p);
            if (liberties(b, group).isEmpty()) return false;
            seen.addAll(group);
        }
        return true;
    }

    // The outside needs one layer around the fight and its liberties. Also
    // protect the interior of small enclosed eyes, including their backing.
    private int[] peel(int[] b) {
        var pocket = new HashSet<>(moves);
        for (int p : target) if (b[p] == board[p]) {
            pocket.add(p);
            for (int q : ADJ[p]) if (b[q] == EMPTY) pocket.add(q);
        }
        // Keep room for a two-step connection through the original pocket.
        // An open-ended pocket need not contain the whole board's empty region.
        var visited = new HashSet<Integer>();
        for (int p : List.copyOf(pocket)) if (b[p] == EMPTY) {
            for (int q : ADJ[p]) if (b[q] == EMPTY && inside[q % N][q / N]) pocket.add(q);
            if (visited.contains(p)) continue;
            var space = chain(b, p);
            visited.addAll(space);
            if (space.size() <= 8) pocket.addAll(space);
        }
        for (int p : List.copyOf(pocket)) if (b[p] == EMPTY) {
            for (int q : ADJ[p]) if (b[q] == EMPTY && Arrays.stream(ADJ[q]).allMatch(r -> r == p || b[r] == outside))
                pocket.add(q);
        }
        var keep = new HashSet<>(pocket);
        for (int p : pocket) for (int q : ADJ[p]) keep.add(q);
        int[] out = b.clone();
        for (int p = 0; p < out.length; p++) {
            if (b[p] == EMPTY || keep.contains(p) || locked.contains(p)) continue;
            // Do not turn a one-stone-thick corner into a diagonal gap just
            // to reduce the count. Longer unsupported ends can still go.
            int links = 0;
            for (int q : ADJ[p]) if (keep.contains(q) && b[q] == b[p]) links++;
            if (links < 2) out[p] = EMPTY;
        }
        return out;
    }

    // A pocket ending against three wall stones needs those three stones,
    // but the two outer elbows often duplicate the support on either side.
    private void elbows() {
        int[] thin = board.clone();
        for (int p = 0; p < board.length; p++) {
            if (board[p] != EMPTY || ADJ[p].length != 4 || nearMove(p)) continue;
            if (Arrays.stream(ADJ[p]).filter(q -> board[q] == outside).count() != 3) continue;
            if (Arrays.stream(ADJ[p]).noneMatch(q -> board[q] == EMPTY && inside[q % N][q / N])) continue;
            for (int a : ADJ[p]) for (int b : ADJ[p]) {
                if (a % N != p % N || b / N != p / N || board[a] != outside || board[b] != outside) continue;
                int corner = a + b - p;
                if (board[corner] != outside || target.contains(corner) || nearMove(corner)) continue;
                if (Arrays.stream(ADJ[corner]).allMatch(q -> q == a || q == b || (board[q] == EMPTY && !inside[q % N][q / N])))
                    thin[corner] = EMPTY;
            }
        }
        offer("trim the outer corners of the wall", thin);
    }

    // Slice a long end off in each of the four directions. A former target
    // stone touching the surviving group becomes wall. Leave its liberties
    // empty and cap them one line farther out. A later check compares counts.
    private static int depth(int p, int side) {
        int d = side < 2 ? p % N : p / N;
        return side % 2 == 0 ? d : N - 1 - d;
    }

    private void tails(int[] b) {
        for (int side = 0; side < 4; side++) {
            int start = 0, end = 0;
            for (int p : moves) start = Math.max(start, depth(p, side) + 2);
            for (int p : target) if (b[p] == board[p]) end = Math.max(end, depth(p, side));
            for (int cut = start; cut <= end; cut++) {
                int[] shorter = b.clone();
                int removed = 0;
                boolean blocked = false;
                for (int p = 0; p < b.length; p++) if (depth(p, side) >= cut) {
                    if (target.contains(p) && b[p] == board[p]) {
                        if (b[p] == outside || locked.contains(p)) blocked = true;
                        removed++;
                    }
                    shorter[p] = EMPTY;
                }
                if (blocked || removed == 0 || (removed < 3 && squares.isEmpty())) continue;
                for (int p : target) if (shorter[p] == board[p]) {
                    for (int q : ADJ[p]) {
                        if (depth(q, side) == cut && b[q] != EMPTY) shorter[q] = outside;
                        if (b[q] != EMPTY) continue;
                        for (int r : ADJ[q]) {
                            if (depth(r, side) >= cut && (b[r] != EMPTY || depth(r, side) > cut))
                                shorter[r] = outside;
                        }
                    }
                }
                offer("shorten tail", shorter);
                offer("shorten tail and wall", peel(shorter));
                // If the lost end used to hold a liberty, leave an empty
                // point at the junction and move the cap one line back.
                for (int p : target) {
                    if (depth(p, side) != cut || shorter[p] != outside || b[p] == outside) continue;
                    if (Arrays.stream(ADJ[p]).noneMatch(q -> shorter[q] == b[p])) continue;
                    int[] open = shorter.clone();
                    open[p] = EMPTY;
                    for (int q : ADJ[p]) if (open[q] == EMPTY && depth(q, side) >= cut)
                        open[q] = outside;
                    offer("shorten tail with a replacement liberty", open);
                }
            }
        }
    }

    // Removing a junction can discard a short branch. Its former junction
    // supplies a liberty to replace the one lost at the far end of the branch.
    private int[] branch(int[] b, int p) {
        var old = chain(b, p);
        int[] cut = b.clone();
        cut[p] = EMPTY;
        Set<Integer> main = Set.of();
        for (int q : ADJ[p]) if (cut[q] == b[p]) {
            var part = chain(cut, q);
            if (part.size() > main.size()) main = part;
        }
        if (main.size() >= old.size() - 1 || main.size() < 2) return null;
        old.removeAll(main);
        old.remove(p);
        for (int q : old) cut[q] = EMPTY;
        for (int q : ADJ[p]) if (old.contains(q)) cut[q] = outside;
        return cut;
    }

    // Try each corner, including the case where a wall stone replaces
    // a target stone. Work through overlapping squares before ranking.
    private void corners(int[] b, int remaining) {
        if (remaining == 0) return;
        for (int corner : squares(b)) {
            if (block(corner).stream().allMatch(locked::contains)) continue;
            boolean possible = false;
            for (int p : block(corner)) {
                if (locked.contains(p) || nearMove(p) || (target.contains(p) && b[p] == outside)) continue;
                int[] thin = b.clone();
                thin[p] = b[p] == outside ? EMPTY : outside;
                if (viable(thin)) {
                    possible = true;
                    offer("thin block", thin);
                    offer("thin block and wall", peel(thin));
                    corners(thin, remaining - 1);
                }
                if (b[p] != outside) {
                    int[] shorter = branch(b, p);
                    if (shorter == null || !viable(shorter)) continue;
                    possible = true;
                    offer("remove branch", shorter);
                    offer("remove branch and wall", peel(shorter));
                    corners(shorter, remaining - 1);
                }
            }
            if (possible) break;
        }
    }

    private void offer(String change, int[] b) {
        if (Arrays.equals(b, board)) return;
        var blocks = squares(b);
        for (int p : blocks) if (!squares.contains(p) || board[p] != b[p]) return;
        var take = new ArrayList<String>();
        var put = new ArrayList<String>();
        var trim = new ArrayList<String>();
        int stones = 0;
        for (int p = 0; p < b.length; p++) {
            if (b[p] != EMPTY) stones++;
            if (board[p] == b[p]) continue;
            if (board[p] != EMPTY) take.add(name(p));
            if (b[p] != EMPTY) put.add((b[p] == Intersection.BLACK ? "B" : "W") + name(p));
            if (target.contains(p)) trim.add(name(p));
        }
        if (blocks.size() == squares.size() && take.size() - put.size() < 2) return;
        if (!viable(b)) return;
        var edit = new JsonObject();
        edit.addProperty("take", String.join(",", take));
        if (!put.isEmpty()) edit.addProperty("put", String.join(",", put));
        if (!trim.isEmpty()) edit.addProperty("trim", String.join(",", trim));
        options.putIfAbsent(edit.toString(), new Suggestion(change, stones, names(blocks), edit));
    }

    private List<Suggestion> suggestions() {
        offer("remove outside stones", peel(board));
        elbows();
        corners(board, 3);
        tails(board);
        return options.values().stream().sorted(Comparator
                .comparingInt((Suggestion o) -> o.blocks().size())
                .thenComparingInt(Suggestion::stones)).toList();
    }
}
