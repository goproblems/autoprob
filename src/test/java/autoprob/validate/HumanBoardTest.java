package autoprob.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.awt.Point;

import org.junit.jupiter.api.Test;

import autoprob.go.Intersection;
import autoprob.go.Node;

// the board people's play is asked on, when it is not the problem's own
// (ProblemIsolator.IsolatedProblem.humanRoot): a node of the problem's tree is the same moves
// played on that board
class HumanBoardTest {
    // a black stone at C3 with white around it, black to play, on both boards. the problem's
    // board has a wall on row 5 that the other board does not; the other board has a white
    // stone at E4, where the problem's is empty
    private static ProblemIsolator.IsolatedProblem problem(boolean otherBoard) {
        ProblemIsolator.IsolatedProblem iso = new ProblemIsolator.IsolatedProblem();
        iso.solverColor = Intersection.BLACK;
        iso.problem = board();
        for (String s : new String[]{"A5", "B5", "C5", "D5", "E5"}) {
            Point p = Intersection.gtp2point(s);
            iso.problem.board.board[p.x][p.y].stone = Intersection.BLACK;
            iso.filledStones.board[p.x][p.y].stone = Intersection.BLACK;
        }
        if (otherBoard) {
            iso.humanRoot = board();
            put(iso.humanRoot, "E4", Intersection.WHITE);
        }
        return iso;
    }

    private static Node board() {
        Node n = new Node(null);
        put(n, "C3", Intersection.BLACK);
        put(n, "B3", Intersection.WHITE);
        put(n, "D3", Intersection.WHITE);
        put(n, "C2", Intersection.WHITE);
        n.defaultToMoveColor = Intersection.BLACK;
        n.addXtraTag("PL", "B");
        return n;
    }

    private static void put(Node n, String gtp, int color) {
        Point p = Intersection.gtp2point(gtp);
        n.board.board[p.x][p.y].stone = color;
    }

    private static Node play(Node n, String gtp) throws Exception {
        Point p = Intersection.gtp2point(gtp);
        return n.addBasicMove(p.x, p.y);
    }

    private static int at(Node n, String gtp) {
        Point p = Intersection.gtp2point(gtp);
        return n.board.board[p.x][p.y].stone;
    }

    @Test
    void theProblemsOwnBoardWhenNoOtherIsNamed() throws Exception {
        ProblemIsolator.IsolatedProblem iso = problem(false);
        Node move = play(iso.problem, "B4");
        assertSame(iso.problem, iso.humanNode(iso.problem));
        assertSame(move, iso.humanNode(move));
    }

    @Test
    void theSameMovesOnTheOtherBoard() throws Exception {
        ProblemIsolator.IsolatedProblem iso = problem(true);
        Node first = play(iso.problem, "B4"), second = play(first, "D4");
        assertSame(iso.humanRoot, iso.humanNode(iso.problem));
        Node there = iso.humanNode(second);
        assertNotSame(second, there);
        // the moves are on it, in their colors, in its own surroundings: no wall, its white stone
        assertEquals(Intersection.BLACK, at(there, "B4"));
        assertEquals(Intersection.WHITE, at(there, "D4"));
        assertEquals(Intersection.EMPTY, at(there, "A5"));
        assertEquals(Intersection.WHITE, at(there, "E4"));
        // the problem's own node is as it was
        assertEquals(Intersection.BLACK, at(second, "A5"));
        assertEquals(Intersection.EMPTY, at(second, "E4"));
        // asked again it is the same node, and another move from the same position starts
        // from the same node there
        assertSame(there, iso.humanNode(second));
        assertSame(there.mom, iso.humanNode(play(first, "C4")).mom);
    }

    @Test
    void aMoveTheOtherBoardDoesNotAllowIsAskedOnTheProblemsOwn() throws Exception {
        ProblemIsolator.IsolatedProblem iso = problem(true);
        // white's E4 can be played in the problem, and not where a stone stands already
        Node first = play(iso.problem, "B4"), taken = play(first, "E4");
        assertNotSame(first, iso.humanNode(first));
        assertSame(taken, iso.humanNode(taken));
        // and so is everything played after it
        Node after = play(taken, "C4");
        assertSame(after, iso.humanNode(after));
    }
}
