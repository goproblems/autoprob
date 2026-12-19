package autoprob.collection;

import autoprob.go.Intersection;
import autoprob.go.Node;
import autoprob.go.action.MoveAction;

import java.util.List;

/**
 * Double Hane for an Eye (GoProblems 496). In 61840 the solver is X. The opponent
 * ataris 1 at 2, X bends round the same O at 3 and leaves 1 to be taken at 4.
 * Now 5 makes an eye at *, capturing the stone there if there is one.
 * Playing 3 directly would let O play 5 first. The opponent can also fill
 * the two liberties of 1 in the opposite order (574).
 *
 * <pre>
 *     O
 *   2 1 4
 * X 3 O X
 * X * 5
 * X X X
 * </pre>
 */
public final class DoubleHaneForAnEyeDetector implements CollectionDetector {
    @Override
    public String name() {
        return "double-hane-for-an-eye";
    }

    @Override
    public int siteCollection() {
        return 496;
    }

    @Override
    public MatchResult detect(Node startingPosition) {
        List<Node> right = SolutionTree.rightMoves(SolutionTree.firstChoice(startingPosition));
        if (right.isEmpty()) return MatchResult.noMatch("the tree marks no first move right");

        // Different move orders often reach the same shape. Require a line for
        // each correct opening, but report just the earliest example.
        Example earliest = null;
        for (Node move : right) {
            Example example = find(move, 1);
            if (example == null) {
                MoveAction action = move.getMoveAction();
                return MatchResult.noMatch("no double hane making an eye on the solution starting at "
                        + Intersection.toGTPloc(action.loc.x, action.loc.y, move.board.boardY));
            }
            if (earliest == null || example.ply < earliest.ply) earliest = example;
        }
        return MatchResult.match(earliest.reason);
    }

    private record Example(int ply, String reason) { }

    // A forcing exchange can come first (5356). Look under every right reply:
    // only one of the opponent's choices needs to put the sacrifice in atari.
    private Example find(Node first, int ply) {
        int solver = first.getMoveAction().stone;
        Example earliest = null;
        for (Node reply : SolutionTree.rightMoves(first)) {
            if (reply.getMoveAction().stone != Stones.other(solver)) continue;
            for (Node third : SolutionTree.rightMoves(reply)) {
                if (third.getMoveAction().stone != solver) continue;
                Example here = doubleHane(first, reply, third, ply);
                if (here != null) return here;
                if (earliest != null && earliest.ply == ply + 2) continue;
                Example later = find(third, ply + 2);
                if (later != null && (earliest == null || later.ply < earliest.ply)) earliest = later;
            }
        }
        return earliest;
    }

    private static int point(Stones board, Node move) {
        MoveAction action = move.getMoveAction();
        return board.point(action.loc.x, action.loc.y);
    }

    private Example doubleHane(Node first, Node reply, Node third, int ply) {
        MoveAction one = first.getMoveAction();
        MoveAction two = reply.getMoveAction();
        MoveAction three = third.getMoveAction();
        int dx = three.loc.x - one.loc.x, dy = three.loc.y - one.loc.y;
        if (Math.abs(dx) != 1 || Math.abs(dy) != 1
                || Math.abs(two.loc.x - one.loc.x) + Math.abs(two.loc.y - one.loc.y) != 1) return null;

        // Split the diagonal from 1 to 3 into a step along the two liberties
        // of 1, and one inward towards the eye. Either liberty can be 2.
        Stones board = Stones.of(first.mom.board);
        int a = point(board, first), b = point(board, reply), c = point(board, third);
        if (board.neighbors(a).length != 4 || board.neighbors(c).length != 4) return null;
        int along = two.loc.x == one.loc.x ? dy * board.width : dx;
        int inward = c - a - along;
        int take = a + (a - b), eye = c + inward, finish = eye - along;
        if (board.neighbors(eye).length != 4) return null;
        int solver = one.stone, opponent = Stones.other(solver);
        if (board.at(a - inward) != opponent || board.at(a + inward) != opponent
                || board.at(a + inward - along) != solver || board.at(c + along) != solver
                || board.at(eye) == solver || board.at(finish) != Stones.EMPTY) return null;

        Stones played = board.play(a, solver);
        if (played == null || played.captured().length != 0) return null;
        Stones atari = played.play(b, opponent);
        if (atari == null || atari.captured().length != 0) return null;
        Stones bent = atari.play(c, solver);
        if (bent == null || bent.captured().length != 0) return null;
        Stones taken = bent.play(take, opponent);
        if (taken == null || taken.captured().length != 1 || taken.captured()[0] != a) return null;
        Stones end = taken.play(finish, solver);
        if (end == null || end.at(eye) != Stones.EMPTY) return null;

        // The O between the hanes already occupies one diagonal. Require the
        // other three to be friendly to exclude false eyes such as 4690.
        if (end.at(eye + along) != solver || end.at(eye + inward) != solver
                || end.at(eye + inward - along) != solver || end.at(eye + inward + along) != solver) return null;

        // Some solutions stop at the second hane (28998). Complete only
        // unfinished lines, never replace the tree's answer with our own.
        Node fourth = answer(board, third, take, opponent);
        if (fourth == null && !endsSolution(third)) return null;
        Node fifth = fourth == null ? null : answer(board, fourth, finish, solver);
        if (fourth != null && fifth == null && !endsSolution(fourth)) return null;

        String suffix = fifth != null ? "" : fourth == null ? " (last two moves inferred)" : " (last move inferred)";
        return new Example(ply, Intersection.color2name(solver, true) + " plays " + board.name(a)
                + " on move " + ply + ", then answers the atari at " + board.name(b)
                + " with a second hane at " + board.name(c) + ". After " + board.name(take)
                + " takes " + board.name(a) + ", " + board.name(finish) + " makes an eye at "
                + board.name(eye) + suffix);
    }

    private boolean endsSolution(Node node) {
        return node.result == Intersection.RIGHT && node.babies.isEmpty();
    }

    private Node answer(Stones board, Node node, int move, int color) {
        for (Node child : SolutionTree.rightMoves(node)) {
            if (child.getMoveAction().stone == color && point(board, child) == move) return child;
        }
        return null;
    }
}
