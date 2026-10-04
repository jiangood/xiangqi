package com.happy.xiangqi.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Traditional Chinese xiangqi notation, e.g. 炮二平五 / 马8进7 / 前马进七.
 *
 * <p>Files are numbered from each player's own right-hand side, so Red counts
 * 8..0 as 九..一 and Black counts 0..8 as 1..9.
 */
public final class Notation {

    private static final char[] CN_DIGITS = {'一', '二', '三', '四', '五', '六', '七', '八', '九'};

    private Notation() {
    }

    /** File number as written for the given colour: 1..9, left-to-right from their right. */
    private static int fileNum(int file, boolean red) {
        return red ? 9 - file : file + 1;
    }

    private static String fileChar(int num, boolean red) {
        return red ? String.valueOf(CN_DIGITS[num - 1]) : String.valueOf(num);
    }

    /** Step counts use the mover's numeral system too: 一二三… for Red, 123… for Black. */
    private static String countChar(int n, boolean red) {
        return red ? String.valueOf(CN_DIGITS[n - 1]) : String.valueOf(n);
    }

    /**
     * Render {@code move} for the position it was made in.
     * {@code pos} must still hold the position *before* the move.
     *
     * <p>The number after 进/退/平 is the destination file, except when the piece stays on its
     * own file, in which case it is the number of ranks travelled. So 炮二平五 and 傌二进三
     * both name the destination file, while 兵九进一 counts the step.
     */
    public static String toChinese(Position pos, int move) {
        int from = Move.from(move);
        int to = Move.to(move);
        int piece = pos.board[from];
        boolean red = Piece.isRed(piece);
        int type = Piece.type(piece);

        String prefix = frontBackPrefix(pos, from, type, red);
        String name = Piece.glyph(piece);

        // Red advances toward rank 0, Black toward rank 9.
        int forward = red ? -1 : 1;
        int delta = (Board.rank(to) - Board.rank(from)) * forward;
        String dirWord;
        if (delta > 0) {
            dirWord = "进";
        } else if (delta < 0) {
            dirWord = "退";
        } else {
            dirWord = "平";
        }

        boolean sameFile = Board.file(to) == Board.file(from);
        String target = sameFile
                ? countChar(Math.abs(Board.rank(to) - Board.rank(from)), red)
                : fileChar(fileNum(Board.file(to), red), red);

        return prefix + name + fileChar(fileNum(Board.file(from), red), red) + dirWord + target;
    }

    /**
     * Disambiguate two identical pieces on one file with 前 / 后
     * (前 = the one closer to the enemy, 后 = the other one).
     */
    private static String frontBackPrefix(Position pos, int from, int type, boolean red) {
        int file = Board.file(from);
        int sameFile = 0;
        for (int r = 0; r < 10; r++) {
            int p = pos.board[Board.sq(file, r)];
            if (p != Piece.EMPTY && Piece.type(p) == type && Piece.isRed(p) == red) {
                sameFile++;
            }
        }
        if (sameFile < 2) {
            return "";
        }

        // order the two pieces from front (nearest the enemy) to back
        List<Integer> ranks = new ArrayList<>();
        for (int r = 0; r < 10; r++) {
            int p = pos.board[Board.sq(file, r)];
            if (p != Piece.EMPTY && Piece.type(p) == type && Piece.isRed(p) == red) {
                ranks.add(r);
            }
        }
        int myRank = Board.rank(from);
        // Red advances toward rank 0, Black toward rank 9.
        int frontRank = red ? Collections.min(ranks) : Collections.max(ranks);
        boolean isFront = myRank == frontRank;
        // With three or more on a file, 中 is used for the middle one.
        if (ranks.size() == 2) {
            return isFront ? "前" : "后";
        }
        List<Integer> sorted = new ArrayList<>(ranks);
        sorted.sort((a, b) -> Integer.compare(red ? a : -a, red ? b : -b));
        int idx = sorted.indexOf(myRank);
        if (idx == 0) {
            return "前";
        }
        if (idx == ranks.size() - 1) {
            return "后";
        }
        return "中";
    }

    /** Move as two coordinate pairs such as {@code h2e2}, matching UCI's xiangqi format. */
    public static String toUci(Position pos, int move) {
        return pos.toUci(move);
    }

    /** Human readable target description, e.g. "红方 炮二 平五". */
    public static String describe(Position pos, int move) {
        int piece = pos.board[Move.from(move)];
        String side = Piece.isRed(piece) ? "红方" : "黑方";
        int captured = pos.board[Move.to(move)];
        StringBuilder sb = new StringBuilder();
        sb.append(side).append(' ').append(toChinese(pos, move));
        if (captured != Piece.EMPTY) {
            sb.append("（吃").append(Piece.name(captured)).append("）");
        }
        return sb.toString();
    }
}
