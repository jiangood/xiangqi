package com.happy.xiangqi.engine;

import java.util.regex.Pattern;

/**
 * UCI move strings and the legality gate every engine recommendation passes.
 *
 * <p>Pikafish reports moves as {@code a0a1} (file letter, rank digit, both from the *red* side of
 * the board). Turning that into an engine move is where a bad recommendation would otherwise slip
 * through: a truncated line, an off-board square, a source square with no piece on it, or a move
 * the position simply does not allow. {@link #toMove} returns {@code null} for all of those, so the
 * caller ends up with "no move" rather than a move the player cannot make.
 *
 * <p>Split out of {@link PikafishEngine} (which needs an Android {@code Context}) purely so the JVM
 * tests can exercise it; the logic is the same code the app ships.
 */
public final class Uci {

    /** A well-formed UCI move: two file letters and two rank digits, e.g. {@code h2e2}. */
    private static final Pattern MOVE = Pattern.compile("^[a-i][0-9][a-i][0-9]$");

    private Uci() {
    }

    /** True when {@code token} is shaped like a UCI move, regardless of whether it is legal. */
    public static boolean isMove(String token) {
        return token != null && MOVE.matcher(token).matches();
    }

    /**
     * The move {@code uci} names in {@code pos}, or {@code null} when it is malformed, moves an
     * empty square, or is not one of the position's legal moves.
     *
     * <p>Membership in {@link Position#legalMoves()} is the gate, not {@link Position#isLegal}:
     * the latter only rejects a move that would leave the generals facing, and would happily
     * accept a rook moving diagonally or a zero-length move. Anything the engine emits that is not
     * really playable must come back {@code null} so the app says "no move" instead of drawing an
     * impossible one.
     */
    public static Integer toMove(String uci, Position pos) {
        if (!isMove(uci)) {
            return null;
        }
        int ff = uci.charAt(0) - 'a';
        int fr = 9 - (uci.charAt(1) - '0');
        int tf = uci.charAt(2) - 'a';
        int tr = 9 - (uci.charAt(3) - '0');
        int move = Move.make(Board.sq(ff, fr), Board.sq(tf, tr));
        for (int legal : pos.legalMoves()) {
            if (legal == move) {
                return move;
            }
        }
        return null;
    }
}
