package verify;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.engine.Move;
import com.happy.xiangqi.engine.Notation;
import com.happy.xiangqi.engine.Piece;
import com.happy.xiangqi.engine.Position;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardValidator;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;

/**
 * A player holding the black pieces sees them at the bottom of the screen, so the capture shows
 * red's back rank at the top. The orientation is decided from the generals and the side to move
 * follows the player at the bottom — black — so the engine is handed a black-to-move position
 * and the reply comes back as black notation. This is the path that used to read "未找到红帅" on
 * a real black-at-bottom capture; it has to end in a black move, not a red one the player cannot
 * play.
 *
 * <p>Only the rank axis is reversed: the game keeps the board's left-right orientation when it
 * puts black at the bottom (the board art is unchanged between the two views), so the
 * recogniser's file order is already correct. A non-symmetric capture cannot check that here
 * because the reference red-at-top capture is the file-symmetric start position; the black-side
 * advice itself is what this pins down.
 */
public class BlackAtTheBottomTest {

    @Test
    public void aRedAtTopCaptureIsTurnedUprightAndAdvisedForBlack() {
        File capture = new File(Fixtures.valDir(), "start_red_at_top.png");
        assertTrue("missing capture " + capture, capture.isFile());

        // Read the way the recogniser hands it over: red's back rank at the top.
        Fixtures.Reference raw = Fixtures.readCapture(capture);
        assertFalse("this capture is red-at-top, so the raw read must not be upright: "
                        + raw.reading.toFen(),
                BoardValidator.orientationByGenerals(raw.reading.toFen()));

        BoardReading forPlayer = BoardValidator.forPlayer(raw.reading);
        assertTrue("the red-at-top board must be turned upright: " + forPlayer.toFen(),
                forPlayer.flipped);
        assertTrue("black is at the bottom, so black is to move: " + forPlayer.toFen(),
                forPlayer.toFen().contains(" b "));
        assertTrue("no problems: " + Fixtures.problems(forPlayer),
                Fixtures.problems(forPlayer).isEmpty());

        // The engine searches engine coordinates; the recommended move is a black one and its
        // notation must be black's (Arabic file figures and step counts, forward = ranks down).
        Position pos = new Position();
        assertTrue("FEN must parse: " + forPlayer.toFen(), pos.setFen(forPlayer.toFen()));
        int[] moves = pos.legalMoves();
        assertTrue("black must have a legal move to recommend", moves.length > 0);
        for (int move : moves) {
            assertTrue("every legal move is black's: "
                            + Notation.toChinese(pos, move),
                    !Piece.isRed(pos.board[Move.from(move)]));
        }
        String chinese = Notation.toChinese(pos, moves[0]);
        assertFalse("black notation uses Arabic figures: " + chinese,
                chinese.matches(".*[一二三四五六七八九].*"));
    }

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }
}
