package com.happy.xiangqi.engine;

import java.util.Random;

/** Zobrist keys for the transposition table. */
public final class Zobrist {
    public static final long[][] pieceKey = new long[16][Board.SQUARES];
    public static final long sideKey;

    static {
        Random rnd = new Random(0x5EED_1234L);
        for (int p = 1; p <= 14; p++) {
            for (int s = 0; s < Board.SQUARES; s++) {
                pieceKey[p][s] = rnd.nextLong();
            }
        }
        sideKey = rnd.nextLong();
    }

    private Zobrist() {
    }
}
