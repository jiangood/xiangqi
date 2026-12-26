package com.happy.xiangqi.capture;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The downsampled board diff must ignore noise/static frames and catch real changes. */
public class FrameChangeDetectorTest {

    private static byte[] grid(int value) {
        byte[] bytes = new byte[16 * 16];
        java.util.Arrays.fill(bytes, (byte) value);
        return bytes;
    }

    @Test
    public void firstSnapshotIsAChangeSoABaselineGetsRecognised() {
        FrameChangeDetector detector = new FrameChangeDetector();
        assertTrue(detector.observe(grid(120)));
    }

    @Test
    public void identicalSnapshotDoesNotTrigger() {
        FrameChangeDetector detector = new FrameChangeDetector();
        detector.observe(grid(120));
        assertFalse(detector.observe(grid(120)));
    }

    @Test
    public void smallNoiseBelowDeltaAndCountDoesNotTrigger() {
        FrameChangeDetector detector = new FrameChangeDetector();
        byte[] base = grid(120);
        detector.observe(base);
        byte[] noisy = base.clone();
        for (int i = 0; i < 20; i++) {
            noisy[i] = (byte) (120 + FrameChangeDetector.CELL_DELTA - 1);
        }
        assertFalse(detector.observe(noisy));
    }

    @Test
    public void enoughClearlyChangedCellsTrigger() {
        FrameChangeDetector detector = new FrameChangeDetector();
        byte[] base = grid(120);
        detector.observe(base);
        byte[] moved = base.clone();
        for (int i = 0; i < FrameChangeDetector.MIN_CHANGED_CELLS; i++) {
            moved[i + 40] = (byte) (120 - FrameChangeDetector.CELL_DELTA);
        }
        assertTrue(detector.observe(moved));
        // The changed frame is the new baseline, so seeing it again is silent.
        assertFalse(detector.observe(moved));
    }

    @Test
    public void fewerChangedCellsThanThresholdDoNotTrigger() {
        FrameChangeDetector detector = new FrameChangeDetector();
        byte[] base = grid(120);
        detector.observe(base);
        byte[] minor = base.clone();
        for (int i = 0; i < FrameChangeDetector.MIN_CHANGED_CELLS - 1; i++) {
            minor[i] = (byte) 200;
        }
        assertFalse(detector.observe(minor));
    }

    @Test
    public void nullOrEmptyNeverTriggersAndDifferentSizeDoes() {
        FrameChangeDetector detector = new FrameChangeDetector();
        assertFalse(detector.observe(null));
        assertFalse(detector.observe(new byte[0]));
        detector.observe(grid(120));
        assertTrue(detector.observe(new byte[4]));
    }

    @Test
    public void resetForgetsTheBaseline() {
        FrameChangeDetector detector = new FrameChangeDetector();
        byte[] base = grid(120);
        detector.observe(base);
        detector.reset();
        assertTrue(detector.observe(base));
    }
}
