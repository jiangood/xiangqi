package com.happy.xiangqi.capture;

/**
 * Tracks the last valid board FEN the auto mode has seen, so it can tell a real move from a
 * periodic re-read of the same position. Pure Java so the baseline/change rules have JVM tests.
 */
public final class BoardChangeDetector {

    private String lastFen;

    /** Forget the baseline, e.g. when auto mode is turned off or restarted. */
    public void reset() {
        lastFen = null;
    }

    /** The last recorded valid board FEN, or null if none has been seen yet. */
    public String lastFen() {
        return lastFen;
    }

    /**
     * Record a valid board position.
     *
     * @return true only when it differs from a previously recorded position; the first position
     *         just becomes the baseline and returns false
     */
    public boolean observe(String fen) {
        if (fen == null || fen.isEmpty()) {
            return false;
        }
        String previous = lastFen;
        if (fen.equals(previous)) {
            return false;
        }
        lastFen = fen;
        return previous != null;
    }
}
