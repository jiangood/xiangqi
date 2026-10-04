package com.happy.xiangqi.engine;

/**
 * Board geometry and piece encoding.
 *
 * <p>The board is 9 files x 10 ranks. Rank 0 is Black's back rank (top of the screen),
 * rank 9 is Red's back rank (bottom). Square index = rank * 9 + file, so
 * {@code sq % 9} is the file (0 = leftmost as seen on screen) and {@code sq / 9} is the rank.
 */
public final class Board {
    public static final int FILES = 9;
    public static final int RANKS = 10;
    public static final int SQUARES = FILES * RANKS;

    private Board() {
    }

    public static int file(int sq) {
        return sq % FILES;
    }

    public static int rank(int sq) {
        return sq / FILES;
    }

    public static int sq(int file, int rank) {
        return rank * FILES + file;
    }

    /** Palaces: files 3..5, ranks 0..2 (Black) and 7..9 (Red). */
    public static boolean inPalace(int sq) {
        int f = file(sq);
        int r = rank(sq);
        return f >= 3 && f <= 5 && (r <= 2 || r >= 7);
    }

    public static boolean inPalaceOf(int sq, boolean red) {
        int f = file(sq);
        int r = rank(sq);
        return f >= 3 && f <= 5 && (red ? r >= 7 : r <= 2);
    }

    /** True if {@code sq} is on Red's side of the river (ranks 7..9). */
    public static boolean redSide(int sq) {
        return rank(sq) >= 5;
    }

    public static boolean ownHalf(int sq, boolean red) {
        return red ? rank(sq) >= 5 : rank(sq) <= 4;
    }
}
