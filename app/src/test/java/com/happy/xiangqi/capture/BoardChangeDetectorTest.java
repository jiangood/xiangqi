package com.happy.xiangqi.capture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Auto mode must only fire on a real position change, never on a repeated read or reset. */
public class BoardChangeDetectorTest {

    private static final String START = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";
    private static final String AFTER_MOVE = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C2C3C/9/RNBAKABNR w - - 0 1";

    @Test
    public void theFirstBoardIsOnlyTheBaseline() {
        BoardChangeDetector detector = new BoardChangeDetector();
        assertNull(detector.lastFen());
        assertFalse(detector.observe(START));
        assertEquals(START, detector.lastFen());
    }

    @Test
    public void seeingTheSameBoardAgainDoesNotTrigger() {
        BoardChangeDetector detector = new BoardChangeDetector();
        detector.observe(START);
        for (int i = 0; i < 10; i++) {
            assertFalse(detector.observe(START));
        }
        assertEquals(START, detector.lastFen());
    }

    @Test
    public void aDifferentPositionTriggersOnceAndBecomesTheNewBaseline() {
        BoardChangeDetector detector = new BoardChangeDetector();
        detector.observe(START);
        assertTrue(detector.observe(AFTER_MOVE));
        assertEquals(AFTER_MOVE, detector.lastFen());
        assertFalse(detector.observe(AFTER_MOVE));
        assertTrue(detector.observe(START));
        assertEquals(START, detector.lastFen());
    }

    @Test
    public void resetForgetsTheBaseline() {
        BoardChangeDetector detector = new BoardChangeDetector();
        detector.observe(START);
        detector.reset();
        assertNull(detector.lastFen());
        assertFalse(detector.observe(AFTER_MOVE));
    }

    @Test
    public void emptyInputIsIgnored() {
        BoardChangeDetector detector = new BoardChangeDetector();
        detector.observe(START);
        assertFalse(detector.observe(null));
        assertFalse(detector.observe(""));
        assertEquals(START, detector.lastFen());
    }
}
