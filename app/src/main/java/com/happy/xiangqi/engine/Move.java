package com.happy.xiangqi.engine;

/** A move packed into a single int: from in bits 0..6, to in bits 7..13. */
public final class Move {
    public static final int NONE = 0;

    private Move() {
    }

    public static int make(int from, int to) {
        return from | (to << 7);
    }

    public static int from(int m) {
        return m & 0x7F;
    }

    public static int to(int m) {
        return (m >>> 7) & 0x7F;
    }
}
