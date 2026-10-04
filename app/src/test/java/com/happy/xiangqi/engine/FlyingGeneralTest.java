package com.happy.xiangqi.engine;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The flying-general rule, which stands between a legal position and an illegal one the
 * engine would happily search.
 */
public class FlyingGeneralTest {

    private Position position(String fen) {
        Position p = new Position();
        if (!p.setFen(fen)) {
            throw new IllegalArgumentException("bad FEN: " + fen);
        }
        return p;
    }

    @Test
    public void generalsOnTheSameOpenFileAreFacing() {
        Position p = position("4k4/9/9/9/9/9/9/9/9/4K4 w - - 0 1");
        assertTrue(p.kingsFacing());
    }

    @Test
    public void aPieceOnTheSharedFileBlocksTheGenerals() {
        assertFalse(position("4k4/9/9/9/9/9/4r4/9/9/4K4 w - - 0 1").kingsFacing());
        assertFalse(position("4k4/9/9/9/4p4/9/9/9/9/4K4 w - - 0 1").kingsFacing());
    }

    @Test
    public void generalsOnDifferentFilesNeverFace() {
        assertFalse(position("3k5/9/9/9/9/9/9/9/9/4K4 w - - 0 1").kingsFacing());
    }

    /**
     * Regression: the between-squares check walked square indices rather than the shared
     * file, so a piece on any neighbouring file between the two generals was mistaken for a
     * blocker. This is the case that hid the facing generals.
     */
    @Test
    public void aPieceBesideTheFileDoesNotBlockTheGenerals() {
        // Black general on e6, red general on e1, black pawns on the neighbouring d-file at
        // ranks in between. Nothing is on the e-file, so the generals do face each other.
        Position p = position("4k4/3p5/3p5/9/3p5/3p5/9/3p5/3p5/4K4 b - - 0 1");
        assertTrue("pawns on the d-file must not count as blocking", p.kingsFacing());
    }

    @Test
    public void theStartPositionIsNotAFacingGeneralsCase() {
        // Pawns on e3 and e6 stand between the generals, so this is a legal position. Worth
        // pinning down: it is the one position a user is most likely to check the rule on.
        Position p = position(Position.START_FEN);
        assertFalse(p.kingsFacing());
    }
}
