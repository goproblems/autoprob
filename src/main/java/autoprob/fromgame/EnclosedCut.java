package autoprob.fromgame;

import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import autoprob.go.Intersection;

// cuts a problem out of a game as a group in its enclosure: the stones whose life is at
// stake, what lies inside with them, and the stones of the other side that shut them in.
// nothing else of the game is shown, and no wall is drawn around it: the enclosing stones
// are the wall, as in a problem made by hand.
//
// what is what comes from the fight read on its own (LocalRead), with the mover playing
// first there and with the other side playing first:
//
// - at stake: the chains whose owner changes between the two. the side with the most of
//   them is the defender, the other the attacker.
// - the pocket: those chains, the empty points that change hands with them, their
//   liberties, and where katago's own lines play.
// - inside: a chain of the defender's that touches the pocket (along a line or over a few
//   empty points, not at a corner) and is not alive whoever moves first. dead stones inside are part of the fight (in the game this was written
//   on, the answer starts by extending two of them).
// - the wall: every stone of the attacker's within fromgame.margin lines of the pocket. the
//   rest of a wall stone's chain is not followed further (fromgame.wall_reach, 0 lines): the
//   first cuts followed it two lines on, and held against the problems the user had made by
//   hand from the same positions they had some twenty stones too many at the wall's far side.
// - left out: the defender's other stones. they stand outside the wall, and what they could
//   do there is not the problem: a group that needs them is not enclosed, which the note
//   says, and the problem as cut will then not read as the game does.
//
// the wall is then made whole where it was open at a corner. two wall stones that touch
// only diagonally across a stone of the defender's leave a point where the defender can cut
// with an atari, and in the game that point is often held by what is behind it; cut out,
// nothing is. such a point gets a stone of the attacker's (noted, and marked on the page),
// unless it is part of the fight itself: in the pocket, next to a stone of the defender's,
// or a point where a stone could not be played anyway.
//
// and it is cleared of the stones that do nothing for it (trim): every stone within the
// margin comes along, a stone that only stands behind another among them.
public class EnclosedCut {
    private final double stoneSwing, pointSwing, alive;
    private final int reachMoves;
    private final int defaultMargin;
    // how many lines beyond the margin the rest of a wall stone's chain is shown
    private final int wallReach;
    // whether stones that only stand behind the wall are left out, the liberties a chain of
    // the wall keeps a stone for, and the most points of an empty region that still counts as
    // shut in with the inside
    private final boolean trimWall;
    private final int trimLiberties, shutInMost;
    // which stones at a corner of the inside the wall keeps (fromgame.trim_corner): "joined",
    // the ones that have a stone of the wall between them and the inside, or "any". and which
    // stones round an opening of the wall (fromgame.trim_opening): "joined", the ones at a
    // corner of it that have a needed stone of the wall between, "none", "line" for the ones
    // next to it along a line, or "corner" for every stone within one point of it
    private final String trimCorner, trimOpening;
    // which stones shut an empty region in with the inside (fromgame.trim_shut_in): "needed",
    // the ones the wall needs, or "any". and how many needed stones a point of the wall's own
    // has to lie between for the others round it to stay (fromgame.trim_point_stones)
    private final String trimShutIn;
    private final int trimPointStones;
    private final String trimPoint;
    // whether a chain within reach that is the tail of living stones outside is left out
    // (fromgame.tail_out): off only to see what the rule changes
    private final boolean tailOut;
    // stones of the defender's that are no part of the problem (fromgame.without): a chain
    // with one of them in it stays out of the inside, however near the group it lies and
    // dead as it is, and so do the points and the wall that only it brought in. at the
    // candidate this was made for, five dead black stones lay beyond white's wall on the far
    // side of a black group to be saved; they came in as stones "inside", with a dozen empty
    // points round them and eight white stones that enclosed nothing else, and the user said
    // of them: "there are those few black stones on the outside that don't seem relevant.
    // Check if the problem holds if they are removed". it held, at 38 stones for 51
    private final List<Point> without = new ArrayList<>();

    public EnclosedCut(Properties props) {
        for (String s : props.getProperty("fromgame.without", "").split(",")) {
            if (!s.isBlank()) without.add(Intersection.gtp2point(s.trim().toUpperCase()));
        }
        stoneSwing = Double.parseDouble(props.getProperty("fromgame.stone_swing", "1.0"));
        pointSwing = Double.parseDouble(props.getProperty("fromgame.point_swing", "0.7"));
        alive = Double.parseDouble(props.getProperty("fromgame.alive", "0.5"));
        reachMoves = Integer.parseInt(props.getProperty("fromgame.reach_moves", "6"));
        defaultMargin = Integer.parseInt(props.getProperty("fromgame.margin", "2"));
        wallReach = Integer.parseInt(props.getProperty("fromgame.wall_reach", "0"));
        trimWall = Boolean.parseBoolean(props.getProperty("fromgame.trim_wall", "true"));
        trimLiberties = Integer.parseInt(props.getProperty("fromgame.trim_liberties", "4"));
        shutInMost = Integer.parseInt(props.getProperty("fromgame.shut_in_points", "6"));
        trimCorner = props.getProperty("fromgame.trim_corner", "joined");
        trimOpening = props.getProperty("fromgame.trim_opening", "joined");
        trimShutIn = props.getProperty("fromgame.trim_shut_in", "needed");
        trimPointStones = Integer.parseInt(props.getProperty("fromgame.trim_point_stones", "2"));
        trimPoint = props.getProperty("fromgame.trim_point", "joins");
        tailOut = Boolean.parseBoolean(props.getProperty("fromgame.tail_out", "true"));
    }

    public Extraction cut(Assessment a, LocalRead r) {
        return cut(a, r, defaultMargin);
    }

    public Extraction cut(Assessment a, LocalRead r, int margin) {
        Extraction e = new Extraction(a.board, a.mover);
        e.from = a;
        e.local = r;
        e.enclosed = true;
        e.margin = margin;

        // the chains at stake: their stones change hands, taken together, with who moves first
        boolean[][] seen = new boolean[19][19];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (!r.zone[x][y] || a.stone(x, y) == Intersection.EMPTY || seen[x][y]) continue;
                List<Point> chain = ProblemExtractor.chain(a, new Point(x, y), seen);
                double swing = 0;
                for (Point p : chain) swing += r.swing(p.x, p.y);
                if (swing / chain.size() < stoneSwing) continue;
                e.stakes.addAll(chain);
            }
        if (e.stakes.isEmpty()) {
            e.notes.add("no stone changes hands here with who moves first: nothing to make a life and death problem of");
            return e;
        }
        // a chain that is at stake only because both sides are kept here. the fight read on
        // its own stops at the edge of its zone, which shuts in a chain that in the game runs
        // out past it: on the whole board such a chain is its own side's whoever moves first
        // (in the game this was added for, four stones beside the nine that die get away up
        // the side). the group is not enclosed then, and the cut is not the game's problem
        int attacker = e.attacker(), defender = GameRecord.other(attacker);
        boolean[][] seenStake = new boolean[19][19];
        for (Point s : e.stakes) {
            // the defender's only: a chain of the attacker's inside is taken or not with the
            // group, and the whole board says nothing of it while the fight is not played
            if (seenStake[s.x][s.y] || a.stone(s.x, s.y) != defender) continue;
            List<Point> chain = ProblemExtractor.chain(a, s, seenStake);
            boolean about = false;
            if (a.focus != null) for (Point p : chain) if (a.focus.stones.contains(p)) about = true;
            if (about) continue;
            int own = a.stone(s.x, s.y) == Intersection.BLACK ? 1 : -1;
            double safe = 0;
            for (Point p : chain) safe += Math.min(own * a.best.ownership.get(p.x + p.y * 19), own * a.pass.ownership.get(p.x + p.y * 19));
            if (safe / chain.size() >= alive) e.escapes.addAll(chain);
        }
        // the look in which the attacker moved first: the defender's stones that are still
        // its own there are alive whatever happens in the fight
        autoprob.katastruct.KataAnalysisResult hard = e.kills() ? r.solved : r.pass;
        int defenderSign = (defender == a.mover ? 1 : -1);
        boolean[][] living = e.living, seenLiving = new boolean[19][19];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (a.stone(x, y) != defender || seenLiving[x][y]) continue;
                List<Point> chain = ProblemExtractor.chain(a, new Point(x, y), seenLiving);
                double own = 0;
                for (Point p : chain) own += defenderSign * r.own(hard, p.x, p.y);
                if (own / chain.size() >= alive) for (Point p : chain) living[p.x][p.y] = true;
            }

        // the pocket, grown from the stones at stake: points that change hands and points of
        // katago's own lines join it when they are next to it. next to, not near: a point
        // across the wall is not inside, however close (in the game this was written on white
        // connects at F15 in katago's line, on the far side of its own wall)
        boolean[][] pocket = e.inside;
        for (Point p : e.stakes) {
            pocket[p.x][p.y] = true;
            e.core[p.x][p.y] = true;
        }
        liberties(a, e.stakes, pocket);
        boolean[][] may = new boolean[19][19];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                may[x][y] = r.zone[x][y] && a.stone(x, y) == Intersection.EMPTY && r.swing(x, y) >= pointSwing;
            }
        for (Point p : LocalRead.line(r.root, reachMoves)) if (a.stone(p.x, p.y) == Intersection.EMPTY) may[p.x][p.y] = true;
        for (Point p : LocalRead.line(r.pass, reachMoves)) if (a.stone(p.x, p.y) == Intersection.EMPTY) may[p.x][p.y] = true;
        boolean grew = true;
        boolean[][] chained = new boolean[19][19];
        // chains of the defender's within reach that are left out as the tail of living stones
        // outside (below)
        List<Point> tails = new ArrayList<>();
        while (grew) {
            grew = false;
            for (int x = 0; x < 19; x++)
                for (int y = 0; y < 19; y++) {
                    if (may[x][y] && !pocket[x][y] && beside(pocket, x, y)) {
                        pocket[x][y] = true;
                        e.core[x][y] = true;
                        grew = true;
                    }
                }
            // the defender's chains that touch the pocket: inside when they are not alive
            // whoever moves first, living stones of its own otherwise
            // touching means along a line, or across a few empty points: a stone at a corner
            // of the pocket is across the wall (a dead stone lodged in the wall's far side came
            // in that way, its liberties with it, and the group was called open for what lay
            // beyond them), while stones in a side pocket a couple of points off are inside
            // (two dead stones between the group and its eye space at the edge were dropped
            // when only stones right beside the pocket counted, and a wall stone put on one)
            boolean[][] reach = reach(a, pocket, 3);
            for (int x = 0; x < 19; x++)
                for (int y = 0; y < 19; y++) {
                    if (a.stone(x, y) != defender || pocket[x][y] || chained[x][y] || !(beside(pocket, x, y) || beside(reach, x, y))) continue;
                    List<Point> chain = ProblemExtractor.chain(a, new Point(x, y), chained);
                    // a chain the problem is to do without: not inside, and no living stone
                    // of the group's own either
                    boolean unwanted = false;
                    for (Point p : chain) if (without.contains(p)) unwanted = true;
                    if (unwanted) {
                        e.without.addAll(chain);
                        continue;
                    }
                    double own = 0;
                    for (Point p : chain) own += defenderSign * r.own(hard, p.x, p.y);
                    if (own / chain.size() >= alive) {
                        e.friends.addAll(chain);
                        continue;
                    }
                    // a chain that is only within reach of the pocket, over empty points, and has
                    // living stones of its own side beside one of its liberties is theirs: the
                    // tail of a group outside, not a stone inside. taken in, its liberties are
                    // the pocket's, the living stones beside them "touch the group", and the
                    // group is called not enclosed for a stone it has nothing to do with. the
                    // candidate from 2010-02-24-286 after move 166, which the user took, was
                    // turned away so when the search was run on its game again: a point of
                    // katago's line on the top edge (K18) had joined the pocket that time, which
                    // put a half-dead white stone behind black's wall (H16) within three points
                    // of it, and the living white stone at G15 stands beside H16's liberty. the
                    // chain is looked at again when the pocket has grown: right beside the
                    // pocket it is the group's after all, and living stones beside it then do
                    // mean the group is not shut in
                    boolean direct = false;
                    for (Point p : chain) if (beside(pocket, p.x, p.y)) direct = true;
                    if (tailOut && !direct && tail(a, chain, living)) {
                        for (Point p : chain) {
                            chained[p.x][p.y] = false;
                            if (!tails.contains(p)) tails.add(p);
                        }
                        continue;
                    }
                    tails.removeAll(chain);
                    for (Point p : chain) pocket[p.x][p.y] = true;
                    liberties(a, chain, pocket);
                    grew = true;
                }
        }

        // what the problem shows: the pocket's stones, and the attacker's around it
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (a.stone(x, y) != Intersection.EMPTY && pocket[x][y]) e.shown[x][y] = true;
            }
        boolean[][] walled = new boolean[19][19];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (a.stone(x, y) != attacker || walled[x][y] || pocket[x][y] || !near(pocket, x, y, margin)) continue;
                for (Point p : ProblemExtractor.chain(a, new Point(x, y), walled)) {
                    if (near(pocket, p.x, p.y, margin + wallReach)) e.shown[p.x][p.y] = true;
                }
            }
        // the defender's stones near the pocket that the problem leaves out
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (a.stone(x, y) == defender && !e.shown[x][y] && near(pocket, x, y, margin)) e.leftOut.add(new Point(x, y));
            }

        patch(e, attacker, defender, living);
        if (trimWall) trim(e, attacker);

        picture(e);

        String their = Intersection.color2name(defender, true).toLowerCase(), wall = Intersection.color2name(attacker, true).toLowerCase();
        wallNotes(e);
        if (!e.escapes.isEmpty()) {
            e.notes.add("not enclosed: " + names(e.escapes) + (e.escapes.size() == 1 ? " is" : " are") + " at stake only with both sides kept to this part of the board. "
                    + "On the whole board " + (e.escapes.size() == 1 ? "it is" : "they are") + " safe whoever moves first: " + (e.escapes.size() == 1 ? "it gets" : "they get")
                    + " out, and the problem as cut is not the game's");
        }
        List<Point> touching = new ArrayList<>();
        for (Point p : e.friends) if (beside(pocket, p.x, p.y)) touching.add(p);
        e.open = !e.escapes.isEmpty() || !touching.isEmpty();
        // said, and no more: whether it matters is for the check to find
        if (!e.cuts.isEmpty()) {
            e.notes.add("the wall is open at a corner at " + names(e.cuts) + ", where " + their + " has " + (e.cuts.size() == 1 ? "a stone that lives" : "stones that live")
                    + " whatever happens here: the cut leaves " + (e.cuts.size() == 1 ? "that point" : "those points") + " empty");
        }
        if (!touching.isEmpty()) {
            e.notes.add("not enclosed: the group touches stones of " + their + "'s that live whatever happens here (" + names(touching)
                    + "). they are left out, so the problem as cut may not be the game's");
        }
        if (!e.leftOut.isEmpty()) {
            e.notes.add(count(e.leftOut.size(), "stone") + " of " + their + "'s outside the wall " + (e.leftOut.size() == 1 ? "is" : "are")
                    + " left out (" + names(e.leftOut) + ")");
        }
        if (!tails.isEmpty()) {
            e.notes.add(names(tails) + " of " + their + "'s " + (tails.size() == 1 ? "is" : "are") + " not alive and within reach of the group over empty points only, with living stones of "
                    + their + "'s beside " + (tails.size() == 1 ? "it" : "them") + ": taken as theirs and left out");
        }
        if (!e.without.isEmpty()) {
            e.notes.add(names(e.without) + " of " + their + "'s " + (e.without.size() == 1 ? "is" : "are") + " kept out of the problem as asked (fromgame.without), "
                    + "with what only " + (e.without.size() == 1 ? "it" : "they") + " brought in");
        }
        return e;
    }

    // the picture: around everything shown and the pocket, with a line of room
    static void picture(Extraction e) {
        boolean[][] pocket = e.inside;
        int x0 = 19, y0 = 19, x1 = -1, y1 = -1;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                e.region[x][y] = false;
                if (!pocket[x][y] && e.stone(x, y) == Intersection.EMPTY) continue;
                x0 = Math.min(x0, x);
                y0 = Math.min(y0, y);
                x1 = Math.max(x1, x);
                y1 = Math.max(y1, y);
            }
        x0 = x0 - 1 <= 2 ? 0 : x0 - 1;
        y0 = y0 - 1 <= 2 ? 0 : y0 - 1;
        x1 = x1 + 1 >= 16 ? 18 : x1 + 1;
        y1 = y1 + 1 >= 16 ? 18 : y1 + 1;
        for (int x = x0; x <= x1; x++)
            for (int y = y0; y <= y1; y++) e.region[x][y] = true;
    }

    // what was done to the wall, said: the stones it got and the stones left out. said again
    // when the wall is made again for a cut made simpler (Simplify)
    static void wallNotes(Extraction e) {
        String wall = Intersection.color2name(e.attacker(), true).toLowerCase();
        e.notes.removeIf(n -> n.contains("'s wall got ") || n.contains("behind the wall and"));
        if (!e.patches.isEmpty()) {
            e.notes.add(wall + "'s wall got " + count(e.patches.size(), "stone") + " the game does not have (" + names(e.patches)
                    + "): it was open there at a corner, across a stone of the group");
        }
        if (!e.trimmed.isEmpty()) {
            e.notes.add(names(e.trimmed) + " of " + wall + "'s " + (e.trimmed.size() == 1 ? "stands" : "stand") + " behind the wall and "
                    + (e.trimmed.size() == 1 ? "is" : "are") + " left out: no stone of the wall needs " + (e.trimmed.size() == 1 ? "it" : "them"));
        }
    }

    // the wall made whole where two of its stones touch only at a corner across a stone of
    // the defender's
    void patch(Extraction e, int attacker, int defender, boolean[][] living) {
        boolean again = true;
        while (again) {
            again = false;
            int[][] chain = chains(e);
            for (int x = 0; x < 19 && !again; x++)
                for (int y = 0; y < 19 && !again; y++) {
                    if (e.stone(x, y) != defender) continue;
                    for (int[] d : new int[][]{{1, 1}, {1, -1}, {-1, 1}, {-1, -1}}) {
                        int px = x + d[0], py = y + d[1];
                        if (px < 0 || py < 0 || px >= 19 || py >= 19) continue;
                        // the two points next to both: the wall's stones
                        if (e.stone(px, y) != attacker || e.stone(x, py) != attacker || chain[px][y] == chain[x][py]) continue;
                        if (e.stone(px, py) != Intersection.EMPTY || e.inside[px][py]) continue;
                        // where the game has a living stone of the defender's at that corner, no
                        // stone of the attacker's goes where the defender's stood: the point is
                        // left empty, and noted
                        if (e.board.board[px][py].stone == defender && living[px][py]) {
                            Point cut = new Point(px, py);
                            if (!e.cuts.contains(cut)) e.cuts.add(cut);
                            continue;
                        }
                        // next to a stone of the defender's the point is part of the fight, and
                        // with no open point beside it nothing can be played there
                        boolean fight = false, open = false;
                        for (int[] n : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                            int nx = px + n[0], ny = py + n[1];
                            if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19) continue;
                            if (e.stone(nx, ny) == defender) fight = true;
                            if (e.stone(nx, ny) == Intersection.EMPTY) open = true;
                        }
                        if (fight || !open) continue;
                        e.added.board[px][py].stone = attacker;
                        e.patches.add(new Point(px, py));
                        again = true;
                        break;
                    }
                }
        }
    }

    // stones of the wall that do nothing for it are left out. the wall is every stone of the
    // attacker's within the margin of the pocket, so a stone that only stands behind another
    // comes along: L12 at the first problem found in the 2010 games, behind K12, which the
    // user called "super ugly and unnecessary". not the fewest stones that would do, though
    // ("there's a balance between making a clear problem without extra cutting points and
    // having completely unnecessary stones"): a wall should stay clear. so a stone stays when it
    // - lies against the inside: next to a point of it along a line;
    // - stands at a corner of the inside with a stone of the wall between: of the two points
    //   that are next to both it and that inside point, one holds a stone of the wall. the
    //   stone at a corner is what makes two stones of the wall one chain, and there is no
    //   peep at it. (until 2026-12-10 any stone within one point of the inside stayed, and so
    //   did every stone within one point of an opening, an empty point outside that is next
    //   to the inside. at the cut of 2010-02-25-272 that kept three stones two lines below the
    //   wall: the point T6 on the edge is inside, since katago's line plays there, and S5
    //   stands at its corner with nothing between, R5 at the corner of the opening S6 beside
    //   it, and Q5 held them to the wall. the user: "all the white stones on row 5 can be
    //   removed ... It just simplifies the problem without any downside". fromgame.trim_corner
    //   and fromgame.trim_opening bring the old rules back);
    // - stands round a point of the wall's own that the defender cannot play at: an empty
    //   point with nothing but wall stones next to it joins them as surely as a stone would,
    //   and with one of them gone it is a cutting point (D9 at the first sample position: it
    //   is all that keeps black out of D10, between two stones of the wall). that holds where
    //   the point is what joins the stones the wall needs there. where those are one chain
    //   already through the stone at the corner between them, the point joins nothing and
    //   the others round it are there for no reason (fromgame.trim_point=joins; "any" keeps
    //   them whether the point joins or not, as it was until 2026-12-10). at the cut of
    //   2010-02-25-391, made simpler, the point G16 lies between F16 and G15, which F15 holds
    //   together: G17 and H16 on its other two sides touched nothing, and stayed, and F17 and
    //   H15 stayed to hold those two;
    // - holds such stones together: without it they would be one chain no longer;
    // - or its chain would be short of liberties without it (fromgame.trim_liberties), which
    //   makes a wall the defender can attack from outside.
    // the inside is the pocket and the empty points shut in with it. the stones the problem
    // was given (the corner patches, a stone put in by hand) are not the game's to leave out.
    //
    // held against the three problems the user made by hand from sample positions, this
    // leaves out ten stones, none of which the hand-made problems have (H11 at 2010-01-24-9;
    // D15 D14 D13 D12 F8 N10 S12 at 2010-01-24-91; H7 and N11 at 2019-04-01-123), and keeps
    // every stone of the game's that they have. a first version that went by touching the
    // inside alone left out five of theirs: D9, H2, M7, M8 and P12.
    //
    // The check judges the trimmed cut. Stones behind the wall stay out
    // even if that means passing over the candidate.
    void trim(Extraction e, int attacker) {
        // the inside as the wall has it: the pocket, and the empty points shut in with it.
        // what is shut in depends on which stones are needed and the other way round, so both
        // are grown together until nothing changes
        boolean[][] inner = new boolean[19][19], needed = new boolean[19][19];
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) inner[x][y] = e.inside[x][y];
        boolean grew = true;
        while (grew) {
            grew = false;
            // the openings: empty points outside that are next to the inside
            boolean[][] opening = new boolean[19][19];
            for (int x = 0; x < 19; x++)
                for (int y = 0; y < 19; y++) {
                    opening[x][y] = !inner[x][y] && e.stone(x, y) == Intersection.EMPTY && beside(inner, x, y);
                }
            boolean marked = false;
            for (int x = 0; x < 19; x++)
                for (int y = 0; y < 19; y++) {
                    if (needed[x][y] || e.stone(x, y) != attacker || e.inside[x][y]) continue;
                    // a stone the problem was given. one that was a stone of the group's until the
                    // cut was made simpler (Simplify) is no such stone: it is a stone of the wall
                    // like the game's, and goes when the wall does not need it
                    boolean given = e.added.board[x][y].stone != Intersection.EMPTY && !e.turned.contains(new Point(x, y));
                    boolean bounds = trimOpening.equals("corner") ? near(opening, x, y, 1) : trimOpening.equals("line") ? beside(opening, x, y)
                            : trimOpening.equals("joined") && lengthens(e, opening, needed, x, y);
                    if (touches(e, inner, x, y, attacker) || bounds || given) {
                        needed[x][y] = true;
                        marked = true;
                    }
                }
            if (marked) grew = true;
            // the stones round a point of the wall's own: all of them are needed when the
            // point lies between stones that are (fromgame.trim_point_stones of them, 2) and
            // is what joins those. looked at once the stones that touch are all found, since
            // whether the point joins anything depends on them
            for (int x = 0; x < 19 && !marked; x++)
                for (int y = 0; y < 19; y++) {
                    if (e.stone(x, y) != Intersection.EMPTY || inner[x][y]) continue;
                    boolean own = true, all = true;
                    int some = 0;
                    for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                        int nx = x + d[0], ny = y + d[1];
                        if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19) continue;
                        if (e.stone(nx, ny) != attacker || e.inside[nx][ny]) own = false;
                        else if (needed[nx][ny]) some++;
                        else all = false;
                    }
                    if (!own || some < trimPointStones || all) continue;
                    if (trimPoint.equals("joins") && joined(e, attacker, needed, x, y)) continue;
                    for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                        int nx = x + d[0], ny = y + d[1];
                        if (nx >= 0 && ny >= 0 && nx < 19 && ny < 19) needed[nx][ny] = true;
                    }
                    grew = true;
                }
            if (shutIn(e, attacker, inner, needed)) grew = true;
        }
        List<Point> behind = new ArrayList<>();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (e.stone(x, y) != attacker || e.inside[x][y]) continue;
                if (!needed[x][y] || (e.shown[x][y] && !beside(inner, x, y))) behind.add(new Point(x, y));
            }
        // the farthest from the inside first
        behind.sort((p, q) -> Integer.compare(far(inner, q.x, q.y), far(inner, p.x, p.y)));
        boolean again = true;
        while (again) {
            again = false;
            for (Point p : behind) {
                if (e.stone(p.x, p.y) != attacker) continue;
                // A diagonal or an opening can mark both rows of a solid
                // wall. Only peel the exposed side, and only while the
                // other three stones still connect around this point.
                if (needed[p.x][p.y] && !outerCorner(e, inner, p.x, p.y, attacker)) continue;
                // a stone that was the group's (Simplify) is in the problem as a stone put
                // in: left out, the point is empty, and the game's stone there stays unshown
                boolean was = e.turned.contains(p);
                int[][] before = chains(e);
                int id = before[p.x][p.y];
                int had = liberties(e, before, id);
                if (was) e.added.board[p.x][p.y].stone = Intersection.EMPTY;
                else e.shown[p.x][p.y] = false;
                int[][] after = chains(e);
                // the stones of its chain that are needed: one chain still, with liberties enough
                int one = 0;
                boolean ok = true;
                for (int x = 0; x < 19 && ok; x++)
                    for (int y = 0; y < 19 && ok; y++) {
                        if (!needed[x][y] || before[x][y] != id || (x == p.x && y == p.y)) continue;
                        if (one == 0) one = after[x][y];
                        else if (after[x][y] != one) ok = false;
                    }
                if (ok && one != 0) {
                    int has = liberties(e, after, one);
                    if (has < trimLiberties && has < had) ok = false;
                }
                if (ok) {
                    needed[p.x][p.y] = false;
                    if (was) e.turned.remove(p);
                    else e.trimmed.add(p);
                    again = true;
                } else if (was) {
                    e.added.board[p.x][p.y].stone = attacker;
                } else {
                    e.shown[p.x][p.y] = true;
                }
            }
        }
    }

    // A corner of a 2x2 block facing empty space outside the pocket.
    // No point of the block may belong to the fight itself.
    private static boolean outerCorner(Extraction e, boolean[][] inner, int x, int y, int wall) {
        for (int dx : new int[]{-1, 1}) for (int dy : new int[]{-1, 1}) {
            int u = x + dx, v = y + dy;
            if (u < 0 || u >= 19 || v < 0 || v >= 19) continue;
            if (inner[u][y] || inner[x][v] || inner[u][v]) continue;
            if (e.stone(u, y) != wall || e.stone(x, v) != wall || e.stone(u, v) != wall) continue;
            if (outside(e, inner, x - dx, y) || outside(e, inner, x, y - dy)) return true;
        }
        return false;
    }

    private static boolean outside(Extraction e, boolean[][] inner, int x, int y) {
        return x >= 0 && x < 19 && y >= 0 && y < 19 && !inner[x][y] && !beside(inner, x, y)
                && e.stone(x, y) == Intersection.EMPTY;
    }

    // whether the stones the wall needs round an empty point are one chain already without
    // the point: through needed stones among the eight points round it, which for two that
    // stand on sides next to each other is the stone at the corner between them. two on
    // opposite sides are never joined that way: what could join them there is the stones on
    // the other two sides, which are the ones in question
    private static boolean joined(Extraction e, int attacker, boolean[][] needed, int x, int y) {
        boolean[][] ring = new boolean[3][3], seen = new boolean[3][3];
        java.util.ArrayDeque<int[]> todo = new java.util.ArrayDeque<>();
        int sides = 0, reached = 0;
        for (int dx = -1; dx <= 1; dx++)
            for (int dy = -1; dy <= 1; dy++) {
                int nx = x + dx, ny = y + dy;
                if ((dx == 0 && dy == 0) || nx < 0 || ny < 0 || nx >= 19 || ny >= 19) continue;
                if (e.stone(nx, ny) != attacker || e.inside[nx][ny] || !needed[nx][ny]) continue;
                ring[dx + 1][dy + 1] = true;
                if (dx == 0 || dy == 0) {
                    sides++;
                    if (todo.isEmpty()) {
                        todo.add(new int[]{dx + 1, dy + 1});
                        seen[dx + 1][dy + 1] = true;
                    }
                }
            }
        while (!todo.isEmpty()) {
            int[] c = todo.poll();
            if (c[0] == 1 || c[1] == 1) reached++;
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int cx = c[0] + d[0], cy = c[1] + d[1];
                if (cx < 0 || cy < 0 || cx > 2 || cy > 2 || (cx == 1 && cy == 1) || !ring[cx][cy] || seen[cx][cy]) continue;
                seen[cx][cy] = true;
                todo.add(new int[]{cx, cy});
            }
        }
        return sides > 0 && reached == sides;
    }

    // whether a stone stands at a corner of an opening with a stone the wall needs between:
    // it takes the wall one stone on past the opening's side
    private static boolean lengthens(Extraction e, boolean[][] opening, boolean[][] needed, int x, int y) {
        for (int[] d : new int[][]{{1, 1}, {1, -1}, {-1, 1}, {-1, -1}}) {
            int cx = x + d[0], cy = y + d[1];
            if (cx < 0 || cy < 0 || cx >= 19 || cy >= 19 || !opening[cx][cy]) continue;
            if (needed[cx][y] || needed[x][cy]) return true;
        }
        return false;
    }

    // whether a stone of the wall touches the inside: next to it along a line, or at a corner
    // of it with a stone of the wall on one of the two points between (fromgame.trim_corner=any:
    // at a corner whatever is between)
    private boolean touches(Extraction e, boolean[][] inner, int x, int y, int attacker) {
        if (beside(inner, x, y)) return true;
        for (int[] d : new int[][]{{1, 1}, {1, -1}, {-1, 1}, {-1, -1}}) {
            int cx = x + d[0], cy = y + d[1];
            if (cx < 0 || cy < 0 || cx >= 19 || cy >= 19 || !inner[cx][cy]) continue;
            if (trimCorner.equals("any")) return true;
            if (e.stone(cx, y) == attacker && !e.inside[cx][y]) return true;
            if (e.stone(x, cy) == attacker && !e.inside[x][cy]) return true;
        }
        return false;
    }

    // the empty points shut in with the pocket join the inside: an empty region beside the
    // inside that is small (fromgame.shut_in_points). the open board round the problem is one
    // region, and large. what shuts a region in is the stones the wall needs
    // (fromgame.trim_shut_in=needed): a stone that touches nothing but the region does not
    // make it one. at the cut of 2010-02-25-272 three points below the wall (Q6 R6 S6) lay
    // between the wall, the edge point T6 that katago's line plays on, and four white stones
    // further out (P6 Q5 R5 S5); taken as shut in, they kept those four in the problem, which
    // were there for nothing else. with "any" every stone shuts in, as it was until
    // 2026-12-10. whether anything joined
    private boolean shutIn(Extraction e, int attacker, boolean[][] inner, boolean[][] needed) {
        boolean changed = false;
        boolean[][] seen = new boolean[19][19];
        for (int x0 = 0; x0 < 19; x0++)
            for (int y0 = 0; y0 < 19; y0++) {
                if (seen[x0][y0] || !open(e, attacker, inner, needed, x0, y0)) continue;
                List<Point> region = new ArrayList<>();
                java.util.ArrayDeque<Point> todo = new java.util.ArrayDeque<>();
                todo.add(new Point(x0, y0));
                seen[x0][y0] = true;
                boolean touches = false;
                while (!todo.isEmpty()) {
                    Point p = todo.poll();
                    region.add(p);
                    for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                        int x = p.x + d[0], y = p.y + d[1];
                        if (x < 0 || y < 0 || x >= 19 || y >= 19) continue;
                        if (inner[x][y]) touches = true;
                        else if (!seen[x][y] && open(e, attacker, inner, needed, x, y)) {
                            seen[x][y] = true;
                            todo.add(new Point(x, y));
                        }
                    }
                }
                if (!touches || region.size() > shutInMost) continue;
                for (Point p : region) {
                    if (e.stone(p.x, p.y) != Intersection.EMPTY) continue;
                    inner[p.x][p.y] = true;
                    changed = true;
                }
            }
        return changed;
    }

    // a point an empty region runs over: empty and not inside, or (trim_shut_in=needed) a
    // stone of the wall that nothing needs
    private boolean open(Extraction e, int attacker, boolean[][] inner, boolean[][] needed, int x, int y) {
        if (inner[x][y]) return false;
        int s = e.stone(x, y);
        if (s == Intersection.EMPTY) return true;
        return trimShutIn.equals("needed") && s == attacker && !e.inside[x][y] && !needed[x][y];
    }

    // how many lines a point is from the nearest point of a set
    private static int far(boolean[][] set, int x, int y) {
        for (int d = 0; d < 19; d++) if (near(set, x, y, d)) return d;
        return 19;
    }

    // the empty points next to a chain of the problem's stones
    static int liberties(Extraction e, int[][] chain, int id) {
        boolean[][] seen = new boolean[19][19];
        int n = 0;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                if (chain[x][y] != id) continue;
                for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    int nx = x + d[0], ny = y + d[1];
                    if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || seen[nx][ny] || e.stone(nx, ny) != Intersection.EMPTY) continue;
                    seen[nx][ny] = true;
                    n++;
                }
            }
        return n;
    }

    // the chain each stone of the problem belongs to, numbered from 1
    static int[][] chains(Extraction e) {
        int[][] out = new int[19][19];
        int n = 0;
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) {
                int color = e.stone(x, y);
                if (color == Intersection.EMPTY || out[x][y] != 0) continue;
                n++;
                java.util.ArrayDeque<Point> todo = new java.util.ArrayDeque<>();
                todo.add(new Point(x, y));
                out[x][y] = n;
                while (!todo.isEmpty()) {
                    Point p = todo.poll();
                    for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                        int nx = p.x + d[0], ny = p.y + d[1];
                        if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || out[nx][ny] != 0 || e.stone(nx, ny) != color) continue;
                        out[nx][ny] = n;
                        todo.add(new Point(nx, ny));
                    }
                }
            }
        return out;
    }

    // the empty points next to the stones join the set
    private static void liberties(Assessment a, List<Point> stones, boolean[][] set) {
        for (Point p : stones) {
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int nx = p.x + d[0], ny = p.y + d[1];
                if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || a.stone(nx, ny) != Intersection.EMPTY) continue;
                set[nx][ny] = true;
            }
        }
    }

    // whether a chain has a living stone of its own side beside one of its liberties: a move
    // there joins the two
    private static boolean tail(Assessment a, List<Point> chain, boolean[][] living) {
        for (Point p : chain) {
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int nx = p.x + d[0], ny = p.y + d[1];
                if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || a.stone(nx, ny) != Intersection.EMPTY) continue;
                if (beside(living, nx, ny)) return true;
            }
        }
        return false;
    }

    // the empty points outside a set that can be come to from it over at most so many empty
    // points, along lines
    private static boolean[][] reach(Assessment a, boolean[][] set, int hops) {
        boolean[][] out = new boolean[19][19];
        List<Point> edge = new ArrayList<>();
        for (int x = 0; x < 19; x++)
            for (int y = 0; y < 19; y++) if (set[x][y]) edge.add(new Point(x, y));
        for (int h = 0; h < hops; h++) {
            List<Point> next = new ArrayList<>();
            for (Point p : edge) {
                for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    int nx = p.x + d[0], ny = p.y + d[1];
                    if (nx < 0 || ny < 0 || nx >= 19 || ny >= 19 || set[nx][ny] || out[nx][ny] || a.stone(nx, ny) != Intersection.EMPTY) continue;
                    out[nx][ny] = true;
                    next.add(new Point(nx, ny));
                }
            }
            edge = next;
        }
        return out;
    }

    // whether a point has one of the set next to it along a line
    static boolean beside(boolean[][] set, int x, int y) {
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            int nx = x + d[0], ny = y + d[1];
            if (nx >= 0 && ny >= 0 && nx < 19 && ny < 19 && set[nx][ny]) return true;
        }
        return false;
    }

    static boolean near(boolean[][] set, int x, int y, int dist) {
        for (int dx = -dist; dx <= dist; dx++)
            for (int dy = -dist; dy <= dist; dy++) {
                int nx = x + dx, ny = y + dy;
                if (nx >= 0 && ny >= 0 && nx < 19 && ny < 19 && set[nx][ny]) return true;
            }
        return false;
    }

    static String names(List<Point> points) {
        List<String> out = new ArrayList<>();
        for (Point p : points) out.add(Intersection.toGTPloc(p.x, p.y, 19));
        return String.join(" ", out);
    }

    static String count(int n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }
}
