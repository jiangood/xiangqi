package com.happy.xiangqi.capture;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Auto mode must advise once per position on our turn, including when the opponent moved while
 * their own countdown was still showing, and must not fire on the tail of our own move.
 */
public class AutoTurnTrackerTest {

    private static final String START = "start";
    private static final String AFTER_OUR_MOVE = "afterOurMove";
    private static final String AFTER_OPPONENT_MOVE = "afterOpponentMove";

    @Test
    public void firstBoardIsOnlyABaseline() {
        AutoTurnTracker tracker = new AutoTurnTracker();
        assertFalse(tracker.observeRecognition(START, true));
        assertFalse(tracker.observeRecognition(START, true));
    }

    @Test
    public void opponentMoveSeenDuringOpponentTurnStillTriggersOnOurTurn() {
        AutoTurnTracker tracker = new AutoTurnTracker();
        assertFalse(tracker.observeRecognition(START, true));
        // Opponent's move is recognised while it is still their turn.
        assertFalse(tracker.observeRecognition(AFTER_OPPONENT_MOVE, false));
        // The board pixels do not change again when the countdown switches to us.
        assertFalse(tracker.observeUnchangedFrame(false));
        assertTrue(tracker.observeUnchangedFrame(true));
        // Once advised, the same position stays silent.
        assertFalse(tracker.observeUnchangedFrame(true));
    }

    @Test
    public void opponentMoveThatFlipsTurnImmediatelyTriggersOnce() {
        AutoTurnTracker tracker = new AutoTurnTracker();
        assertFalse(tracker.observeRecognition(START, true));
        assertFalse(tracker.observeUnchangedFrame(false));
        assertTrue(tracker.observeRecognition(AFTER_OPPONENT_MOVE, true));
        assertFalse(tracker.observeRecognition(AFTER_OPPONENT_MOVE, true));
        assertFalse(tracker.observeUnchangedFrame(true));
    }

    @Test
    public void staleCountdownAfterOurOwnMoveDoesNotAdvise() {
        AutoTurnTracker tracker = new AutoTurnTracker();
        assertFalse(tracker.observeRecognition(START, true));
        assertFalse(tracker.observeUnchangedFrame(false));
        assertTrue(tracker.observeRecognition(AFTER_OPPONENT_MOVE, true));

        // We move: the board changes but the bottom countdown is still visible for one tick.
        assertFalse(tracker.observeRecognition(AFTER_OUR_MOVE, true));
        // Next tick the UI has switched to the opponent; no advice.
        assertFalse(tracker.observeUnchangedFrame(false));
    }

    @Test
    public void veryFastOpponentReplyIsStillAdvisedOnTheConfirmingTick() {
        AutoTurnTracker tracker = new AutoTurnTracker();
        assertFalse(tracker.observeRecognition(START, true));
        // Our move and the opponent's reply both happen between two samples, so the turn signal
        // looks continuously ours. The changed board waits one tick, then the unchanged board
        // confirms it really is our turn on the new position.
        assertFalse(tracker.observeRecognition(AFTER_OPPONENT_MOVE, true));
        assertTrue(tracker.observeUnchangedFrame(true));
        assertFalse(tracker.observeUnchangedFrame(true));
    }

    @Test
    public void manualCaptureUpdatesBaselineWithoutBlockingLaterAutoAdvice() {
        AutoTurnTracker tracker = new AutoTurnTracker();
        // Manual capture during the opponent's turn must not mark that position as advised.
        tracker.noteSeen(START, false);
        assertFalse(tracker.observeRecognition(START, false));
        assertFalse(tracker.observeUnchangedFrame(false));
        assertFalse(tracker.observeRecognition(AFTER_OPPONENT_MOVE, false));
        assertTrue(tracker.observeUnchangedFrame(true));
    }

    @Test
    public void manualAdviceSuppressesDuplicateAutoAdviceForTheSamePosition() {
        AutoTurnTracker tracker = new AutoTurnTracker();
        tracker.noteAdvised(START);
        assertFalse(tracker.observeRecognition(START, true));
        assertFalse(tracker.observeUnchangedFrame(true));
    }

    @Test
    public void resetForgetsEverything() {
        AutoTurnTracker tracker = new AutoTurnTracker();
        assertFalse(tracker.observeRecognition(START, true));
        assertFalse(tracker.observeUnchangedFrame(false));
        assertTrue(tracker.observeRecognition(AFTER_OPPONENT_MOVE, true));
        tracker.reset();
        assertFalse(tracker.observeRecognition(AFTER_OPPONENT_MOVE, true));
    }
}
