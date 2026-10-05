package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.engine.Move;
import com.happy.xiangqi.engine.Notation;
import com.happy.xiangqi.engine.Piece;
import com.happy.xiangqi.engine.Position;
import com.happy.xiangqi.engine.Uci;
import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardValidator;
import com.happy.xiangqi.vision.Recognition;

import org.junit.BeforeClass;
import org.junit.Test;
import org.opencv.core.Mat;

import java.io.File;
import java.util.Collections;

/**
 * A player holding the black pieces sees them at the bottom of the screen, so the capture shows
 * red's back rank at the top. The app must turn every such capture upright and hand the engine a
 * black-to-move position, so the reply is a black move the player can actually make.
 *
 * <p>This is the path that used to read "未找到红帅" on a real black-at-bottom capture, and the path
 * that broke when the orientation step was dropped from the production call sites while the
 * orientation tests kept passing. So the check runs through {@link Recognition#readForPlayer} — the
 * exact call the share activity, the calibration screen and the capture service make — over every
 * red-at-top capture under {@code val/}, discovered from the reads themselves rather than a
 * hard-coded list.
 *
 * <p>A game that puts black at the bottom rotates the whole board 180&deg; (the file labels
 * reverse too, from 1..9 to 9..1), so both axes reverse when the capture is turned upright: the
 * recogniser's file order is not the engine's and {@link BoardReading#screenFile} bridges them.
 * Reading only the ranks — treating the capture as a mirror — leaves the engine analysing the
 * horizontally flipped position, which answers with black's file numbers reversed (車2平1 comes
 * back as 車8平9). See {@code BoardReadingTest.aRedAtTopCaptureIsRotatedNotMirrored}.
 */
public class BlackAtTheBottomTest {

    @Test
    public void everyRedAtTopCaptureIsTurnedUprightAndPlayableForBlack() {
        int checked = 0;
        for (File image : Fixtures.imageFiles(Fixtures.valDir())) {
            String name = image.getName();
            if (!name.endsWith(".png") && !name.endsWith(".jpg")) {
                continue;
            }
            if (name.startsWith("_dbg_")) {
                continue; // scratch dumps written by XIANGQI_DEBUG_CELL
            }

            BoardReading reading = readProduction(image);
            if (!reading.flipped) {
                continue; // red is already at the bottom; nothing to orient here
            }
            checked++;

            String fen = reading.toFen();
            assertTrue(name + ": black is at the bottom, so black is to move: " + fen,
                    fen.contains(" b "));
            assertEquals(name + ": must validate cleanly: " + BoardValidator.validate(reading),
                    Collections.<String>emptyList(), BoardValidator.validate(reading));

            Position pos = new Position();
            assertTrue(name + ": FEN must parse: " + fen, pos.setFen(fen));
            int[] moves = pos.legalMoves();
            assertTrue(name + ": black must have a legal move to recommend", moves.length > 0);
            for (int move : moves) {
                assertTrue(name + ": every legal move is black's: " + Notation.toChinese(pos, move),
                        !Piece.isRed(pos.board[Move.from(move)]));
            }

            // The move the app would show must survive the same UCI legality gate the engine's
            // output passes through; a recommendation that cannot be played is the bug this guards.
            int first = moves[0];
            String uci = pos.toUci(first);
            Integer parsed = Uci.toMove(uci, pos);
            assertNotNull(name + ": the app must be able to play " + uci, parsed);
            assertTrue(name + ": " + uci + " must be legal", pos.isLegal(parsed));
            assertFalse("black notation uses Arabic figures: " + Notation.toChinese(pos, first),
                    Notation.toChinese(pos, first).matches(".*[一二三四五六七八九].*"));
        }
        assertTrue("no red-at-top capture found under " + Fixtures.valDir(), checked > 0);
    }

    /** The production pipeline: recognise the frame, then orient it for the player. */
    private static BoardReading readProduction(File image) {
        Mat frame = Fixtures.decode(image);
        try {
            return Recognition.readForPlayer(Fixtures.recogniser(), frame, BoardGeometry.DEFAULT);
        } finally {
            frame.release();
        }
    }

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }
}
