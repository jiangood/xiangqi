package com.happy.xiangqi.vision;

import org.opencv.core.Mat;

/**
 * The app's single board-reading entry point: recognise a frame exactly as it was captured, then
 * orient it for the player who is looking at it.
 *
 * <p>This is the step the share/gallery activity, the calibration screen and the capture service
 * all run. It lives here rather than inline in each of them so the JVM tests exercise the very
 * same call the app ships — that is what makes "a black-at-bottom capture is turned upright and
 * answered for black" a tested property instead of a convention. See
 * {@link BoardValidator#forPlayer(BoardReading)} for how the orientation is decided.
 *
 * <p>OpenCV-only, no Android types, so it runs in {@code app/src/test}.
 */
public final class Recognition {

    private Recognition() {
    }

    /**
     * Read {@code frame} and return the board as the player needs it: the orientation chosen from
     * the pieces and the side to move set to whoever is at the bottom of the capture.
     */
    public static BoardReading readForPlayer(BoardRecogniser recogniser, Mat frame,
                                             BoardGeometry geometry) {
        return BoardValidator.forPlayer(recogniser.recognise(frame, true, geometry, false));
    }
}
