package com.happy.xiangqi.capture;

/**
 * Decides when auto mode should ask the engine for advice, separating "the board position
 * changed" from "the bottom player's turn became active".
 *
 * <p>The pixel gate only watches the board lattice, so a turn transition alone (the countdown
 * circle switching to the bottom player after the opponent already moved) must not be hidden by
 * an unchanged board. Conversely, right after the user's own move the countdown circle can stay
 * visible for a frame or two, which must not make the app analyse a position that now belongs to
 * the opponent. This class tracks the last seen position and the last position actually advised,
 * and only advises once the turn signal has settled on our turn.
 *
 * <p>Pure Java, no Android or OpenCV types, so the timing rules are covered by unit tests.
 */
public final class AutoTurnTracker {

    private boolean initialised;
    private String lastSeenFen;
    private String lastAdvisedFen;
    private boolean lastOurTurn;

    /** Forget all state, e.g. when auto mode is turned off or restarted. */
    public synchronized void reset() {
        initialised = false;
        lastSeenFen = null;
        lastAdvisedFen = null;
        lastOurTurn = false;
    }

    /**
     * Feed a freshly recognised valid board. The first board only establishes a baseline.
     *
     * @return true when the position is ours to move and has not been advised yet; the caller
     *         should ask the engine and show the advice
     */
    public synchronized boolean observeRecognition(String fen, boolean ourTurn) {
        if (fen == null || fen.isEmpty()) {
            return false;
        }
        if (!initialised) {
            initialised = true;
            lastSeenFen = fen;
            lastAdvisedFen = fen;
            lastOurTurn = ourTurn;
            return false;
        }
        boolean boardChanged = !fen.equals(lastSeenFen);
        boolean wasOurTurn = lastOurTurn;
        lastSeenFen = fen;
        lastOurTurn = ourTurn;
        if (!ourTurn || fen.equals(lastAdvisedFen)) {
            return false;
        }
        if (boardChanged && wasOurTurn) {
            // The board changed while our countdown was already showing: most likely our own
            // move with the UI still catching up. Leave it unadvised; if it was actually a very
            // fast opponent reply the next unchanged tick will confirm and advise it.
            return false;
        }
        lastAdvisedFen = fen;
        return true;
    }

    /**
     * Feed the turn signal on a tick whose board pixels did not change, using the cached board.
     * This is what catches the opponent moving during their own turn and then the countdown
     * switching to us without any further board change.
     */
    public synchronized boolean observeUnchangedFrame(boolean ourTurn) {
        lastOurTurn = ourTurn;
        if (!initialised || lastSeenFen == null || !ourTurn
                || lastSeenFen.equals(lastAdvisedFen)) {
            return false;
        }
        lastAdvisedFen = lastSeenFen;
        return true;
    }

    /** Record a valid board from a manual capture without suppressing later auto advice. */
    public synchronized void noteSeen(String fen, boolean ourTurn) {
        if (fen == null || fen.isEmpty()) {
            return;
        }
        initialised = true;
        lastSeenFen = fen;
        lastOurTurn = ourTurn;
    }

    /** Record that a manual capture already gave advice for {@code fen}. */
    public synchronized void noteAdvised(String fen) {
        if (fen == null || fen.isEmpty()) {
            return;
        }
        initialised = true;
        lastAdvisedFen = fen;
        lastSeenFen = fen;
        lastOurTurn = true;
    }
}
