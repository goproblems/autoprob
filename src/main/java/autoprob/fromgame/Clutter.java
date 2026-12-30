package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import autoprob.go.Intersection;
import autoprob.katastruct.KataAnalysisResult;

// stones of the group's own side that are no part of the problem: dead stones away from the
// fight, which the cut takes in because they lie near the group and are not alive.
//
// the cut (EnclosedCut) takes every chain of the defender's that is within reach of the
// pocket and not alive whoever moves first as a stone "inside": dead stones beside a group
// are often what its life turns on. it goes by where a chain lies, and so takes in dead
// stones that only lie near. at the candidate this was written on (2010-02-24-286 after move
// 166, white to live in the middle with N14) two such clumps came in: four white stones in
// atari behind black's wall on the left with a fifth below them, and four more behind the
// wall on the right. with their liberties and the black stones round them they were 20 of
// the cut's 72 stones, and the user said of them: "There are two clumps of white stones that
// aren't connected to the middle and that are both dead in every correct and incorrect
// variation, so they're not part of the problem. They just add clutter."
//
// those are the two things asked of a clump here, both on the problem's own board:
//
// - dead whatever is played: the other side's in every look the check took at the cut (after
//   the best move, after a pass, after each first move it tried, the opponent to move in
//   each). the readings on the game's board will not do for this: there the clump on the left
//   is half alive, since it can run to white stones below that the cut leaves out.
// - apart from the group: it shares no liberty with a stone at stake, lies against no stone
//   at stake and not among them (inside the rectangle round the group's stones at stake), no
//   first move that works is played against it, none of its liberties changes hands between
//   the looks, and no chain of the other side beside it is anything but safe in all of them.
//   a third clump of that candidate is dead in every look too and stays: it is one point from
//   the group (Q13), and joining it is a move the solver can try.
//
// what this finds is only proposed. the cut is made again without it and checked again
// (CutCheck.tidy), and it stays out only when the problem then reads as it did. that second
// check is what the rule rests on, and the ownership above does not replace it: held
// against the earlier positions, two dead stones the answer extends (B11 C11 at
// 2010-01-24-9, a sacrifice) and four that take the liberties of black's cutting stones (N10
// O10 N9 O8 at 2010-02-23-325) are dead in every look with nothing unsettled beside them,
// and without them neither cut is the game's problem. the other way round the second check
// is not enough alone: two dead white stones in the middle of the group at 2010-01-24-91
// (K16 K15) can go and the first moves read the same, with a black stone put on K15 to mend
// the wall, which takes two of the game's stones out and puts one of its own in for nothing.
// those lie among the stones at stake, and stay.
public class Clutter {
    // one look at the cut on its own: black's share of every point, the opponent to move
    public static class Look {
        public final String what;
        public final List<Double> own;

        public Look(String what, KataAnalysisResult k) {
            this.what = what;
            this.own = k.ownership;
        }
    }

    // chains of the defender's that are not at stake and share liberties with each other
    public static class Clump {
        public final List<Point> stones = new ArrayList<>();
        // the most its own side has of it in any look, -1 (the other side's outright) to 1,
        // and the look that was
        public double most = -1;
        public String when = "";
        // the empty points between it and the nearest stone at stake of its own side, going
        // along lines and through its own side's stones: 99 when there is no way
        public int steps = 99;
        // the other side's in every look
        public boolean dead;
        // what makes it part of the fight: empty when it lies apart from the group
        public final List<String> ties = new ArrayList<>();
        private final Set<Point> shared = new LinkedHashSet<>();
        // numbers for a closer look: its liberties and the chains beside it, each with the
        // least and the most black has of it over the looks
        public final List<String> detail = new ArrayList<>();

        public boolean clutter() {
            return dead && ties.isEmpty();
        }

        // A single shared liberty stops tidy from just deleting the stones.
        // Simplify can instead try closing the wall on the far side of it.
        public Point sharedLiberty() {
            return dead && shared.size() == 1 && ties.size() == 1 ? shared.iterator().next() : null;
        }

        public String describe() {
            return EnclosedCut.names(stones) + ": " + (dead ? "dead whatever is played" : "not dead in every look") + String.format(" (at most %.2f its own, after %s)", most, when)
                    + ", " + (steps >= 99 ? "no way" : steps + (steps == 1 ? " point" : " points")) + " from the group"
                    + (ties.isEmpty() ? ", apart from the group" : ", with the group: " + String.join("; ", ties))
                    + (detail.isEmpty() ? "" : " [" + String.join(", ", detail) + "]");
        }
    }

    private final double deadAt, safeAt, swingAt;

    public Clutter(Properties props) {
        // a clump is dead in a look when the other side has this much of it; a chain beside
        // it is safe when its own side has this much of it in every look; a liberty changes
        // hands when its owner moves by this much between looks
        deadAt = Double.parseDouble(props.getProperty("fromgame.clutter_dead", "0.7"));
        safeAt = Double.parseDouble(props.getProperty("fromgame.clutter_safe", "0.7"));
        swingAt = Double.parseDouble(props.getProperty("fromgame.clutter_swing", "0.7"));
    }

    public static boolean on(Properties props) {
        return Boolean.parseBoolean(props.getProperty("fromgame.tidy", "true"));
    }

    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    // the clumps of a cut, each with what the looks make of it. answers: the first moves that
    // work on the cut
    public List<Clump> clumps(Extraction e, List<Look> looks, List<String> answers) {
        int attacker = e.attacker(), defender = GameRecord.other(attacker);
        int sign = defender == Intersection.BLACK ? 1 : -1;
        int[][] chain = EnclosedCut.chains(e);
        boolean[][] stake = new boolean[19][19];
        for (Point p : e.stakes) stake[p.x][p.y] = true;
        Set<Integer> stakeChains = new LinkedHashSet<>();
        for (Point p : e.stakes) if (chain[p.x][p.y] != 0) stakeChains.add(chain[p.x][p.y]);

        // the defender's chains that are not at stake, joined into clumps where two of them
        // have a liberty in common
        Map<Integer, Integer> clumpOf = new LinkedHashMap<>();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                int id = chain[x][y];
                if (id != 0 && e.stone(x, y) == defender && !stakeChains.contains(id)) clumpOf.putIfAbsent(id, id);
            }
        boolean joined = true;
        while (joined) {
            joined = false;
            for (int x = 0; x < 19; x++)
                for (int y = 0; y < 19; y++) {
                    if (e.stone(x, y) != Intersection.EMPTY) continue;
                    int first = 0;
                    for (int[] d : SIDES) {
                        int nx = x + d[0], ny = y + d[1];
                        if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || !clumpOf.containsKey(chain[nx][ny])) continue;
                        int c = clumpOf.get(chain[nx][ny]);
                        if (first == 0) first = c;
                        else if (c != first) {
                            for (Map.Entry<Integer, Integer> en : clumpOf.entrySet()) if (en.getValue() == c) en.setValue(first);
                            joined = true;
                        }
                    }
                }
        }
        Map<Integer, Clump> byId = new LinkedHashMap<>();
        for (int y = 0; y < 19; y++)
            for (int x = 0; x < 19; x++) {
                Integer c = clumpOf.get(chain[x][y]);
                if (c != null) byId.computeIfAbsent(c, k -> new Clump()).stones.add(new Point(x, y));
            }

        // how far each point is from the defender's stones at stake, in empty points
        int[][] steps = steps(e, defender, stake);
        // the rectangle round the defender's stones at stake: what lies in it lies among them
        int x0 = 19, y0 = 19, x1 = -1, y1 = -1;
        for (Point p : e.stakes) {
            if (e.stone(p.x, p.y) != defender) continue;
            x0 = Math.min(x0, p.x);
            y0 = Math.min(y0, p.y);
            x1 = Math.max(x1, p.x);
            y1 = Math.max(y1, p.y);
        }
        List<Clump> out = new ArrayList<>(byId.values());
        for (Clump c : out) {
            for (Point p : c.stones) c.steps = Math.min(c.steps, steps[p.x][p.y]);
            List<Point> among = new ArrayList<>();
            for (Point p : c.stones) if (p.x >= x0 && p.x <= x1 && p.y >= y0 && p.y <= y1) among.add(p);
            if (!among.isEmpty()) c.ties.add(EnclosedCut.names(among) + (among.size() == 1 ? " lies" : " lie") + " among the stones at stake");
            // dead: the other side's in every look
            c.dead = !looks.isEmpty();
            for (Look l : looks) {
                double own = 0;
                for (Point p : c.stones) own += sign * l.own.get(p.x + p.y * 19);
                own /= c.stones.size();
                if (own > c.most || c.when.isEmpty()) {
                    c.most = own;
                    c.when = l.what;
                }
            }
            if (c.most > -deadAt) c.dead = false;

            // its liberties, and the chains of the other side beside it
            Set<Point> libs = new LinkedHashSet<>();
            Set<Integer> beside = new LinkedHashSet<>();
            for (Point p : c.stones) {
                for (int[] d : SIDES) {
                    int nx = p.x + d[0], ny = p.y + d[1];
                    if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19) continue;
                    int s = e.stone(nx, ny);
                    if (s == Intersection.EMPTY) libs.add(new Point(nx, ny));
                    else if (s == attacker) beside.add(chain[nx][ny]);
                }
            }
            for (Point q : libs) {
                // a liberty the group has too: the two are a move apart
                for (int[] d : SIDES) {
                    int nx = q.x + d[0], ny = q.y + d[1];
                    if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || !stake[nx][ny]) continue;
                    if (c.shared.add(q)) c.ties.add("it shares the liberty " + Engine.gtp(q) + " with " + Engine.gtp(new Point(nx, ny)) + ", which is at stake");
                }
                // a first move that works is played against it
                if (answers != null && answers.contains(Engine.gtp(q))) c.ties.add("the answer " + Engine.gtp(q) + " is played against it");
                double[] range = range(looks, List.of(q));
                c.detail.add(String.format("%s %.2f..%.2f", Engine.gtp(q), range[0], range[1]));
                if (range[1] - range[0] >= swingAt) c.ties.add(String.format("its liberty %s changes hands with what is played (black's share from %.2f to %.2f)", Engine.gtp(q), range[0], range[1]));
            }
            for (int id : beside) {
                List<Point> stones = new ArrayList<>();
                boolean atStake = false;
                for (int x = 0; x < 19; x++)
                    for (int y = 0; y < 19; y++) {
                        if (chain[x][y] != id) continue;
                        stones.add(new Point(x, y));
                        if (stake[x][y]) atStake = true;
                    }
                double[] range = range(looks, stones);
                // the attacker's share of its own chain at the least
                double least = sign > 0 ? -range[1] : range[0];
                c.detail.add(String.format("%s(%d) %.2f..%.2f", Engine.gtp(stones.get(0)), stones.size(), range[0], range[1]));
                if (atStake) c.ties.add("it lies against " + Engine.gtp(stones.get(0)) + ", which is at stake");
                else if (least < safeAt) c.ties.add(String.format("the stones at %s beside it are not safe in every look (their side has %.2f of them at the least)", Engine.gtp(stones.get(0)), least));
            }
        }
        return out;
    }

    // the least and the most black has of some points over the looks, taken together
    private static double[] range(List<Look> looks, List<Point> points) {
        double min = 1, max = -1;
        for (Look l : looks) {
            double own = 0;
            for (Point p : points) own += l.own.get(p.x + p.y * 19);
            own /= points.size();
            min = Math.min(min, own);
            max = Math.max(max, own);
        }
        return looks.isEmpty() ? new double[]{0, 0} : new double[]{min, max};
    }

    // for every point of the cut, the least number of empty points on a way from it to a
    // stone at stake of the defender's: along lines, through the defender's stones at no
    // cost, never through a stone of the attacker's. 99 where there is no way
    private static int[][] steps(Extraction e, int defender, boolean[][] stake) {
        int[][] out = new int[19][19];
        java.util.ArrayDeque<Point> todo = new java.util.ArrayDeque<>();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                out[x][y] = 99;
                if (stake[x][y] && e.stone(x, y) == defender) {
                    out[x][y] = 0;
                    todo.add(new Point(x, y));
                }
            }
        // stones cost nothing, so a point can be reached again by a shorter way: relaxed until
        // nothing changes
        while (!todo.isEmpty()) {
            Point p = todo.poll();
            for (int[] d : SIDES) {
                int nx = p.x + d[0], ny = p.y + d[1];
                if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19) continue;
                int s = e.stone(nx, ny);
                if (s != Intersection.EMPTY && s != defender) continue;
                int cost = out[p.x][p.y] + (s == Intersection.EMPTY ? 1 : 0);
                if (cost >= out[nx][ny]) continue;
                out[nx][ny] = cost;
                todo.add(new Point(nx, ny));
            }
        }
        return out;
    }
}
