package com.happy.xiangqi.vision;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.engine.Piece;
import com.happy.xiangqi.engine.Position;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The checks that stand between a misread board and a confidently wrong recommendation.
 *
 * <p>Each case here corresponds to a failure the 195 real captures actually produced: a missed
 * general, and captures taken with the board the other way round.
 */
public class BoardValidatorTest {

    private static int k(int file, int rank) {
        return file * 10 + rank;
    }

    private static void put(Map<Integer, String> m, int file, int rank, String code) {
        m.put(k(file, rank), code);
    }

    private BoardReading reading(Map<Integer, String> codes) {
        return reading(codes, false, Collections.<CellReading>emptyList());
    }

    private BoardReading reading(Map<Integer, String> codes, boolean flipped) {
        return reading(codes, flipped, Collections.<CellReading>emptyList());
    }

    private BoardReading reading(Map<Integer, String> codes, boolean flipped,
                                 List<CellReading> ambiguous) {
        List<CellReading> cells = new ArrayList<>(90);
        for (int rank = 0; rank < 10; rank++) {
            for (int file = 0; file < 9; file++) {
                cells.add(new CellReading(file, rank, codes.get(k(file, rank)),
                        0.9f, 0.9f, 0f, 0f, 0f, 0f));
            }
        }
        return new BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f, ambiguous, flipped);
    }

    private static boolean contains(List<String> problems, String needle) {
        for (String p : problems) {
            if (p.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private final Map<Integer, String> startPosition = buildStartPosition();

    private static Map<Integer, String> buildStartPosition() {
        Map<Integer, String> m = new HashMap<>();
        put(m, 0, 0, "b_ju");
        put(m, 1, 0, "b_ma");
        put(m, 2, 0, "b_xiang");
        put(m, 3, 0, "b_shi");
        put(m, 4, 0, "b_jiang");
        put(m, 5, 0, "b_shi");
        put(m, 6, 0, "b_xiang");
        put(m, 7, 0, "b_ma");
        put(m, 8, 0, "b_ju");
        put(m, 1, 2, "b_pao");
        put(m, 7, 2, "b_pao");
        put(m, 0, 3, "b_zu");
        put(m, 2, 3, "b_zu");
        put(m, 4, 3, "b_zu");
        put(m, 6, 3, "b_zu");
        put(m, 8, 3, "b_zu");
        put(m, 0, 6, "r_bing");
        put(m, 2, 6, "r_bing");
        put(m, 4, 6, "r_bing");
        put(m, 6, 6, "r_bing");
        put(m, 8, 6, "r_bing");
        put(m, 1, 7, "r_pao");
        put(m, 7, 7, "r_pao");
        put(m, 0, 9, "r_ju");
        put(m, 1, 9, "r_ma");
        put(m, 2, 9, "r_xiang");
        put(m, 3, 9, "r_shi");
        put(m, 4, 9, "r_jiang");
        put(m, 5, 9, "r_shi");
        put(m, 6, 9, "r_xiang");
        put(m, 7, 9, "r_ma");
        put(m, 8, 9, "r_ju");
        return m;
    }

    @Test
    public void theStartPositionPasses() {
        assertEquals(Collections.<String>emptyList(), BoardValidator.validate(reading(startPosition)));
    }

    @Test
    public void aMissingGeneralIsReported() {
        Map<Integer, String> missed = new HashMap<>(startPosition);
        missed.remove(k(4, 0));
        List<String> problems = BoardValidator.validate(reading(missed));
        assertTrue("expected the black general to be reported missing: " + problems,
                contains(problems, "黑将"));
    }

    @Test
    public void generalsFacingEachOtherAreReported() {
        // Black general walks up the e-file, and the red pawn that stood in the way is gone,
        // leaving the two generals looking down the file at each other.
        Map<Integer, String> facing = new HashMap<>(startPosition);
        facing.remove(k(4, 0));
        facing.remove(k(4, 6));
        put(facing, 4, 5, "b_jiang");
        List<String> problems = BoardValidator.validate(reading(facing));
        assertTrue("expected the facing generals to be reported: " + problems,
                contains(problems, "同一列"));
    }

    @Test
    public void aPieceBetweenTheGeneralsClearsTheFacingReport() {
        // Same as above but the red pawn is back on e6, which blocks the file.
        Map<Integer, String> blocked = new HashMap<>(startPosition);
        blocked.remove(k(4, 0));
        put(blocked, 4, 5, "b_jiang");
        List<String> problems = BoardValidator.validate(reading(blocked));
        assertFalse("a pawn on e6 between them makes this legal: " + problems,
                contains(problems, "同一列"));
    }

    @Test
    public void moreThan32PiecesIsReported() {
        Map<Integer, String> crowded = new HashMap<>(startPosition);
        put(crowded, 1, 5, "r_pao");
        put(crowded, 2, 5, "r_pao");
        List<String> problems = BoardValidator.validate(reading(crowded));
        assertTrue("expected a piece-count complaint: " + problems,
                contains(problems, "32"));
    }

    @Test
    public void aBoardReadUpsideDownIsReportedAsAFlippedOrientation() {
        // Same pieces, but the capture put red's back rank at the top, so the squares hold
        // red where black belongs. Reading it without saying so produces a legal-looking FEN.
        Map<Integer, String> mirrored = mirror(startPosition);
        List<String> asRead = BoardValidator.validate(reading(mirrored));
        assertTrue("expected an orientation complaint: " + asRead,
                contains(asRead, "朝向"));

        // Reading it the way it should be leaves nothing to report.
        assertEquals(Collections.<String>emptyList(),
                BoardValidator.validate(reading(mirrored, true)));
    }

    /**
     * The orientation is decided from the pieces, not declared by the user. Mirroring a
     * position always drags a general into the opponent's palace, so exactly one of the two
     * readings is a position a game can reach.
     */
    @Test
    public void aMirroredBoardIsTurnedTheRightWayUpAutomatically() {
        Map<Integer, String> mirrored = mirror(startPosition);

        BoardReading fixed = BoardValidator.oriented(reading(mirrored));
        assertTrue("the mirrored capture should have been flipped: " + fixed.toFen(), fixed.flipped);
        assertEquals("flipping must recover the standard start position",
                reading(startPosition).toFen(), fixed.toFen());
        assertEquals(Collections.<String>emptyList(), BoardValidator.validate(fixed));
    }

    @Test
    public void anUprightBoardIsLeftAlone() {
        BoardReading asRead = reading(startPosition);
        BoardReading oriented = BoardValidator.oriented(asRead);
        assertFalse("nothing to fix here", oriented.flipped);
        assertEquals(asRead.toFen(), oriented.toFen());
    }

    /**
     * Flipping only re-numbers the rows; it must never move a piece. If it did, the position
     * handed to the engine would no longer be the position on screen.
     */
    @Test
    public void orientationOnlyRenumbersTheRanksNeverTheSquares() {
        BoardReading asRead = reading(mirror(startPosition));
        BoardReading oriented = BoardValidator.oriented(asRead);

        assertTrue("the mirrored capture should have been flipped", oriented.flipped);
        assertEquals("flipping must return the very same squares that were read",
                asRead.cells, oriented.cells);
        assertEquals("and must produce the same position as reading it upright",
                reading(startPosition).toFen(), oriented.toFen());
    }

    /**
     * When the rule cannot tell — both readings legal, or neither — the reading is handed
     * back untouched rather than guessed at.
     */
    @Test
    public void anInconclusivePositionIsNotFlipped() {
        // Just the two generals, each already in its own palace: legal either way up.
        Map<Integer, String> ambiguous = new HashMap<>();
        put(ambiguous, 4, 0, "b_jiang");
        put(ambiguous, 4, 9, "r_jiang");
        BoardReading asRead = reading(ambiguous);
        assertTrue(BoardValidator.homeRanksHold(asRead.toFen()));
        assertEquals(asRead.toFen(), BoardValidator.oriented(asRead).toFen());

        // A position that is illegal however you read it is likewise left as-is, so whatever
        // the real problem is keeps being reported instead of being papered over by a flip.
        Map<Integer, String> broken = new HashMap<>();
        put(broken, 4, 4, "r_jiang");
        BoardReading asBroken = reading(broken);
        assertEquals(asBroken.toFen(), BoardValidator.oriented(asBroken).toFen());
    }

    /**
     * The side to move is the player looking at their own game, whose pieces sit at the bottom
     * of the capture. A constant side meant a player holding the black pieces was answered for
     * red — the UI came back with red notation (炮五进四) the black player had no piece for.
     */
    @Test
    public void theSideToMoveIsTheSideAtTheBottomOfTheCapture() {
        // Red's back rank at the top: black is at the bottom, so black is to move.
        BoardReading redAtTop = BoardValidator.forPlayer(reading(mirror(startPosition)));
        assertTrue("red-at-top should have been flipped: " + redAtTop.toFen(), redAtTop.flipped);
        assertTrue("black is at the bottom, so black is to move: " + redAtTop.toFen(),
                redAtTop.toFen().contains(" b "));
        assertEquals("setting the side must not move a piece",
                reading(startPosition).toFen().replace(" w ", " b "), redAtTop.toFen());

        // Red's back rank at the bottom: red is to move.
        BoardReading redAtBottom = BoardValidator.forPlayer(reading(startPosition));
        assertFalse("nothing to fix here", redAtBottom.flipped);
        assertTrue("red is at the bottom, so red is to move: " + redAtBottom.toFen(),
                redAtBottom.toFen().contains(" w "));
    }

    private static final String START_FEN =
            "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";

    /**
     * The side that just moved is read off the board change, which is what lets auto-advice wait
     * for the player's turn instead of re-answering while the opponent moves.
     */
    @Test
    public void aMoveIsAttributedToTheSideThatMadeIt() {
        Position red = new Position();
        red.setFen(START_FEN);
        assertTrue(red.applyUci("b2e2")); // 炮二平五
        assertEquals(Piece.RED, BoardValidator.sideThatMoved(START_FEN, red.fen()));

        Position black = new Position();
        black.setFen(START_FEN);
        assertTrue(black.applyUci("h7e7")); // 炮8平5
        assertEquals(Piece.BLACK, BoardValidator.sideThatMoved(START_FEN, black.fen()));
    }

    /** A capture changes squares of both colours; the capturer is still the side that moved. */
    @Test
    public void aCaptureIsAttributedToTheCapturer() {
        String prev = "4k4/9/9/9/r8/4p4/9/9/9/R3K4 w - - 0 1";
        Position pos = new Position();
        pos.setFen(prev);
        assertTrue(pos.applyUci("a0a5")); // red rook takes the black rook on the a-file
        assertEquals(Piece.RED, BoardValidator.sideThatMoved(prev, pos.fen()));
    }

    @Test
    public void anUnchangedOrMultiPlyBoardNamesNoMover() {
        // Same pieces, different side field: no move happened.
        assertEquals(-1, BoardValidator.sideThatMoved(
                START_FEN, START_FEN.replace(" w ", " b ")));

        // Two plies at once cannot be pinned to one side.
        Position both = new Position();
        both.setFen(START_FEN);
        assertTrue(both.applyUci("b2e2"));
        assertTrue(both.applyUci("h7e7"));
        assertEquals(-1, BoardValidator.sideThatMoved(START_FEN, both.fen()));
    }

    private static Map<Integer, String> mirror(Map<Integer, String> codes) {
        Map<Integer, String> out = new HashMap<>();
        for (Map.Entry<Integer, String> e : codes.entrySet()) {
            int key = e.getKey();
            int file = key / 10;
            int rank = key % 10;
            out.put(k(file, 9 - rank), e.getValue());
        }
        return out;
    }

    @Test
    public void lowConfidenceSquaresAreReported() {
        CellReading cell = new CellReading(4, 0, "b_jiang", 0.5f, 0.05f, 0f, 0f, 0f, 0f);
        List<String> problems = BoardValidator.validate(
                reading(startPosition, false, Arrays.asList(cell)));
        assertTrue("expected a confidence complaint: " + problems,
                contains(problems, "置信度"));
    }

    @Test
    public void homeRanksHoldKeepsConfinedPiecesOnTheirSide() {
        assertTrue(BoardValidator.homeRanksHold(
                "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1"));
        // a mirrored board drags red's general onto the black back rank
        assertFalse(BoardValidator.homeRanksHold("3K5/9/9/9/9/9/9/9/9/4k4 w - - 0 1"));
        // and black's general onto red's
        assertFalse(BoardValidator.homeRanksHold("4k4/9/9/9/9/9/9/9/9/3k5 w - - 0 1"));
        // not ten ranks
        assertFalse(BoardValidator.homeRanksHold("4k4/9/9 w - - 0 1"));
    }

    /**
     * Only the general, the advisors and the elephants are confined. A rook or a cannon that
     * has crossed into the opponent's camp is ordinary play; treating it as a flipped board
     * is what made a legal endgame position unreadable.
     */
    @Test
    public void rooksCannonsHorsesAndPawnsAreNotConfinedToTheirOwnSide() {
        // Red rook on rank 1, red cannons on ranks 2 and 4, black rook on rank 8, black
        // pawns deep in red's half: every one of these is reachable in a real game.
        String deep = "4k4/2N2R2/1cR6/1C2p4/1C6/9/9/3p5/2r1r4/3AKAB2 w - - 0 1";
        assertTrue("a rook or cannon in the opponent's half is not a flipped board: " + deep,
                BoardValidator.homeRanksHold(deep));
    }

    @Test
    public void advisorsAndElephantsStayOnTheirOwnSide() {
        // red advisor on rank 6, outside its palace
        assertFalse(BoardValidator.homeRanksHold(
                "4k4/9/9/9/9/9/4A4/9/9/3K1B3 w - - 0 1"));
        // red elephant past the river, on rank 4
        assertFalse(BoardValidator.homeRanksHold(
                "4k4/9/9/9/4B4/9/9/9/9/3K1B3 w - - 0 1"));
        // black elephant across the river, on rank 5
        assertFalse(BoardValidator.homeRanksHold(
                "4k4/9/9/9/9/4b4/9/9/9/3K1B3 w - - 0 1"));
    }

    /**
     * The endgame that motivated the rule: a red rook on black's back rank and red cannons
     * inside black's camp, with the red general still on its own palace. Reading it with the
     * correct orientation must not be reported as flipped, and reading it mirrored must be.
     */
    @Test
    public void aLegalDeepIntoTheCampEndgameIsAcceptedAndItsMirrorIsNot() {
        Map<Integer, String> endgame = new HashMap<>();
        put(endgame, 4, 0, "b_jiang");
        put(endgame, 5, 0, "b_pao");
        put(endgame, 3, 1, "b_ju");
        put(endgame, 7, 1, "r_ju");
        put(endgame, 5, 2, "b_shi");
        put(endgame, 4, 3, "b_zu");
        put(endgame, 8, 4, "r_pao");
        put(endgame, 7, 5, "r_pao");
        put(endgame, 3, 8, "b_zu");
        put(endgame, 5, 8, "b_zu");
        put(endgame, 6, 8, "b_zu");
        put(endgame, 4, 9, "r_jiang");
        assertEquals("red rook on rank 1 and red cannons on ranks 4-5 are legal play",
                Collections.<String>emptyList(), BoardValidator.validate(reading(endgame)));
        Map<Integer, String> mirrored = mirror(endgame);
        assertTrue("the mirror of that position is not a real position",
                contains(BoardValidator.validate(reading(mirrored)), "朝向"));
    }

    @Test
    public void aPositionMidGameIsAccepted() {
        Map<Integer, String> midGame = new HashMap<>();
        put(midGame, 4, 0, "b_jiang");
        put(midGame, 0, 0, "b_ju");
        put(midGame, 8, 0, "b_ju");
        put(midGame, 4, 2, "b_pao");
        put(midGame, 2, 2, "b_pao");
        put(midGame, 0, 3, "b_zu");
        put(midGame, 4, 3, "b_zu");
        put(midGame, 8, 3, "b_zu");
        put(midGame, 0, 6, "r_bing");
        put(midGame, 2, 6, "r_bing");
        put(midGame, 6, 6, "r_bing");
        put(midGame, 1, 7, "r_pao");
        put(midGame, 4, 9, "r_jiang");
        put(midGame, 0, 9, "r_ju");
        put(midGame, 2, 9, "r_xiang");
        put(midGame, 3, 9, "r_shi");
        put(midGame, 5, 9, "r_shi");
        put(midGame, 6, 9, "r_xiang");
        put(midGame, 7, 9, "r_ma");
        put(midGame, 8, 9, "r_ju");
        assertEquals(Collections.<String>emptyList(), BoardValidator.validate(reading(midGame)));
    }
}
