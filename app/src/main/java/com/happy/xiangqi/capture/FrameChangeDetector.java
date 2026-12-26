package com.happy.xiangqi.capture;

/**
 * Cheap gate in front of full board recognition: compares a downsampled grayscale snapshot of
 * the board area with the previous sample and reports whether anything actually changed.
 *
 * <p>The first sample always counts as changed so a baseline gets recognised. Pure Java so the
 * threshold rules can be unit tested without OpenCV or Android.
 */
public final class FrameChangeDetector {

    /** Per-cell brightness change that counts as a real pixel difference (0-255 scale). */
    public static final int CELL_DELTA = 10;
    /** Number of differing cells needed to call the frame changed; one moved piece changes ~20. */
    public static final int MIN_CHANGED_CELLS = 4;

    private byte[] last;

    /** Forget the previous snapshot, e.g. when auto mode is restarted. */
    public void reset() {
        last = null;
    }

    /**
     * Compare {@code snapshot} with the previous one and make it the new baseline.
     *
     * @return true when there is no previous snapshot or at least
     *         {@link #MIN_CHANGED_CELLS} cells differ by {@link #CELL_DELTA} or more; empty/null
     *         input never triggers
     */
    public boolean observe(byte[] snapshot) {
        if (snapshot == null || snapshot.length == 0) {
            return false;
        }
        byte[] previous = last;
        last = snapshot.clone();
        if (previous == null || previous.length != snapshot.length) {
            return true;
        }
        int changed = 0;
        for (int i = 0; i < snapshot.length; i++) {
            int diff = (snapshot[i] & 0xFF) - (previous[i] & 0xFF);
            if (diff >= CELL_DELTA || diff <= -CELL_DELTA) {
                changed++;
                if (changed >= MIN_CHANGED_CELLS) {
                    return true;
                }
            }
        }
        return false;
    }
}
