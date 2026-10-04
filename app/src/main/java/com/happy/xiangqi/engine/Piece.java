package com.happy.xiangqi.engine;

/**
 * Piece encoding.
 *
 * <p>Red = 1..7, Black = 8..14. {@link #color(int)} returns {@link #RED} or {@link #BLACK};
 * {@link #type(int)} returns the 1..7 type for either colour.
 */
public final class Piece {
    public static final int EMPTY = 0;

    // Red = 1..7, Black = 8..14
    public static final int R_KING = 1;
    public static final int R_ADVISOR = 2;
    public static final int R_ELEPHANT = 3;
    public static final int R_HORSE = 4;
    public static final int R_ROOK = 5;
    public static final int R_CANNON = 6;
    public static final int R_PAWN = 7;

    public static final int B_KING = 8;
    public static final int B_ADVISOR = 9;
    public static final int B_ELEPHANT = 10;
    public static final int B_HORSE = 11;
    public static final int B_ROOK = 12;
    public static final int B_CANNON = 13;
    public static final int B_PAWN = 14;

    public static final int RED = 0;
    public static final int BLACK = 1;

    public static final int KING = R_KING;
    public static final int ADVISOR = R_ADVISOR;
    public static final int ELEPHANT = R_ELEPHANT;
    public static final int HORSE = R_HORSE;
    public static final int ROOK = R_ROOK;
    public static final int CANNON = R_CANNON;
    public static final int PAWN = R_PAWN;

    private Piece() {
    }

    public static int color(int p) {
        return p >= B_KING ? BLACK : RED;
    }

    public static int other(int c) {
        return c ^ 1;
    }

    public static int type(int p) {
        return p >= B_KING ? p - 7 : p;
    }

    public static int of(int color, int type) {
        return color == RED ? type : type + 7;
    }

    public static boolean isRed(int p) {
        return p >= R_KING && p <= R_PAWN;
    }

    public static boolean isBlack(int p) {
        return p >= B_KING && p <= B_PAWN;
    }

    public static int opp(int p) {
        return isRed(p) ? p + 7 : p - 7;
    }

    /** Traditional glyphs used in the advice card. */
    public static String glyph(int p) {
        switch (p) {
            case R_KING: return "帥";
            case R_ADVISOR: return "仕";
            case R_ELEPHANT: return "相";
            case R_HORSE: return "傌";
            case R_ROOK: return "俥";
            case R_CANNON: return "炮";
            case R_PAWN: return "兵";
            case B_KING: return "將";
            case B_ADVISOR: return "士";
            case B_ELEPHANT: return "象";
            case B_HORSE: return "馬";
            case B_ROOK: return "車";
            case B_CANNON: return "砲";
            case B_PAWN: return "卒";
            default: return "·";
        }
    }

    public static String name(int p) {
        switch (p) {
            case R_KING: return "帅";
            case R_ADVISOR: return "仕";
            case R_ELEPHANT: return "相";
            case R_HORSE: return "马";
            case R_ROOK: return "车";
            case R_CANNON: return "炮";
            case R_PAWN: return "兵";
            case B_KING: return "将";
            case B_ADVISOR: return "士";
            case B_ELEPHANT: return "象";
            case B_HORSE: return "马";
            case B_ROOK: return "车";
            case B_CANNON: return "炮";
            case B_PAWN: return "卒";
            default: return "空";
        }
    }
}
