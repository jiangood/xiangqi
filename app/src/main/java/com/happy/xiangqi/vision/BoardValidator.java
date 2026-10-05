package com.happy.xiangqi.vision;

import com.happy.xiangqi.engine.Piece;
import com.happy.xiangqi.engine.Position;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Checks a recognised board before it is handed to the engine.
 *
 * <p>These are not style checks. Each one corresponds to a way the recognition can be wrong in
 * a way that still produces a syntactically valid FEN, and answering from such a position
 * would be worse than saying nothing:
 *
 * <ul>
 *   <li>a missing general means a piece was missed or invented;</li>
 *   <li>generals facing each other means the lattice is off, or a piece was read as empty;</li>
 *   <li>a general, advisor or elephant off its own side of the board means the capture was read
 *       the wrong way round, which is otherwise a perfectly legal looking position.</li>
 * </ul>
 *
 * <p>Free of Android and OpenCV, so it runs in the JVM test suite.
 */
public final class BoardValidator {

    private static final List<Integer> ALL_PIECES = Arrays.asList(
            Piece.R_KING, Piece.B_KING,
            Piece.R_ADVISOR, Piece.B_ADVISOR,
            Piece.R_ELEPHANT, Piece.B_ELEPHANT,
            Piece.R_HORSE, Piece.B_HORSE,
            Piece.R_ROOK, Piece.B_ROOK,
            Piece.R_CANNON, Piece.B_CANNON,
            Piece.R_PAWN, Piece.B_PAWN
    );

    private BoardValidator() {
    }

    public static List<String> validate(BoardReading reading) {
        List<String> problems = new ArrayList<>();
        Position pos = new Position();
        if (!pos.setFen(reading.toFen())) {
            problems.add("棋盘数据异常");
            return problems;
        }
        if (!pos.has(Piece.R_KING)) {
            problems.add("未找到红帅");
        }
        if (!pos.has(Piece.B_KING)) {
            problems.add("未找到黑将");
        }

        int total = 0;
        for (int p : ALL_PIECES) {
            total += pos.countOf(p);
        }
        if (total > 32) {
            problems.add("棋子数多于 32（识别到 " + total + "）");
        }
        if (pos.kingsFacing()) {
            problems.add("两个将帅在同一列，请调整识别");
        }

        if (!homeRanksHold(reading.toFen())) {
            problems.add("棋盘朝向无法判断（两种读法都不合法），请校准或重拍");
        }
        if (!reading.ambiguous.isEmpty()) {
            problems.add(reading.ambiguous.size() + " 个棋子置信度偏低");
        }
        return problems;
    }

    /**
     * The same reading, with the orientation chosen so the pieces land on their own side of the
     * board.
     *
     * <p>Which end of a capture is red is not something the user should have to declare: the
     * pieces say it. A general never leaves its own palace, and mirroring a position always
     * drags the general into the opponent's palace, so at most one of the two readings can be a
     * real game.
     *
     * <p>Only the two generals decide this. Advisors and elephants are also confined, but they
     * are also the pieces most prone to a same-colour glyph misread (an advisor and a rook look
     * alike), and letting one such misread into the orientation rule turns a single wrong square
     * into a whole flipped board. A general is the one piece per side that is unique, sharply
     * drawn, and pinned to the palace, so it is the safest thing to orient by. If the generals
     * cannot decide it (one missing, or both legitimately home), the reading is left untouched
     * rather than guessed.
     *
     * <p>Flipping here only changes how rows map onto the engine's ranks, never which squares
     * were read, so it costs nothing and cannot introduce a new misread.
     */
    public static BoardReading oriented(BoardReading reading) {
        if (orientationByGenerals(reading.toFen())) {
            return reading;
        }
        BoardReading flipped = reading.withFlipped(!reading.flipped);
        return orientationByGenerals(flipped.toFen()) ? flipped : reading;
    }

    /**
     * Whether the generals are on the side the current rank order claims: red's general in ranks
     * 7-9, black's in ranks 0-2. Returns true when the position gives no reason to doubt it —
     * either both generals are home, or neither general was read at all — so that a caller only
     * flips on positive evidence, never on the absence of it.
     */
    public static boolean orientationByGenerals(String fen) {
        String[] ranks = fen.split(" ")[0].split("/");
        if (ranks.length != 10) {
            return false;
        }
        boolean redOutOfPlace = false;
        boolean blackOutOfPlace = false;
        for (int i = 0; i < ranks.length; i++) {
            for (int j = 0; j < ranks[i].length(); j++) {
                char c = ranks[i].charAt(j);
                if (c == 'K' && i < 7) {
                    redOutOfPlace = true;      // red general outside its palace (ranks 7-9)
                } else if (c == 'k' && i > 2) {
                    blackOutOfPlace = true;    // black general outside its palace (ranks 0-2)
                }
            }
        }
        // Any general on the wrong side is positive evidence the rank order is inverted. With
        // both home (or neither present) there is nothing to go on, so the caller's order stands.
        return !(redOutOfPlace || blackOutOfPlace);
    }

    /**
     * The reading as the player looking at the capture needs it: orientation decided from the
     * pieces, and the side to move set to whoever is at the bottom of the screen.
     *
     * <p>The player asking for advice is the one whose game this is, and their pieces are the
     * ones nearest the bottom of the screen. {@link #oriented(BoardReading)} already says which
     * end that is, so the side to move follows: with red at the bottom it is red to move, with
     * red at the top it is black. Without this the caller's constant stood — and it was red, so
     * a player holding the black pieces was answered for the other side (the move came back as
     * red notation the black player could not play).
     */
    public static BoardReading forPlayer(BoardReading reading) {
        BoardReading oriented = oriented(reading);
        return oriented.withRedSideToMove(!oriented.flipped);
    }

    /**
     * Which side's single move turns {@code prevFen}'s placement into {@code curFen}'s: the
     * move generation is run for both sides and the resulting board compared square by square.
     *
     * <p>Returns {@link Piece#RED} or {@link Piece#BLACK}, or {@code -1} when nothing can be
     * concluded — the two placements are equal, no legal move accounts for the change (a
     * misread, or more than one ply elapsed), or both sides could have produced it. Callers use
     * this to learn whose turn it is: the side that just moved is the side that is <em>not</em>
     * to move. Deriving the mover this way also gets captures right, where both colours change.
     */
    public static int sideThatMoved(String prevFen, String curFen) {
        String prev = placementOf(prevFen);
        String cur = placementOf(curFen);
        if (prev == null || cur == null || prev.equals(cur)) {
            return -1;
        }
        int found = -1;
        for (int side = Piece.RED; side <= Piece.BLACK; side++) {
            if (reachableInOneMove(prev, side, cur)) {
                if (found != -1) {
                    return -1; // both readings work: no evidence which side moved
                }
                found = side;
            }
        }
        return found;
    }

    private static String placementOf(String fen) {
        String[] parts = fen == null ? new String[0] : fen.trim().split(" ");
        return parts.length == 0 ? null : parts[0];
    }

    private static boolean reachableInOneMove(String prevPlacement, int side, String curPlacement) {
        Position pos = new Position();
        if (!pos.setFen(prevPlacement + (side == Piece.RED ? " w" : " b") + " - - 0 1")) {
            return false;
        }
        for (int move : pos.legalMoves()) {
            pos.makeMove(move);
            boolean match = curPlacement.equals(placementOf(pos.fen()));
            pos.unmakeMove();
            if (match) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when no piece stands where the rules say it can never stand.
     *
     * <ul>
     *   <li>general and advisors never leave their palace (red ranks 7-9, black ranks 0-2);</li>
     *   <li>an elephant never crosses the river (red ranks 5-9, black ranks 0-4).</li>
     * </ul>
     *
     * <p>Rooks, cannons, horses and pawns must be excluded: they reach any square of the board
     * during normal play, and a red cannon on black's back rank is not evidence of anything.
     */
    public static boolean homeRanksHold(String fen) {
        String[] ranks = fen.split(" ")[0].split("/");
        if (ranks.length != 10) {
            return false;
        }
        for (int i = 0; i < ranks.length; i++) {
            String rank = ranks[i];
            for (int j = 0; j < rank.length(); j++) {
                char c = rank.charAt(j);
                if (!Character.isLetter(c)) {
                    continue;
                }
                switch (c) {
                    case 'K':
                    case 'A':
                        if (i < 7) {
                            return false;
                        }
                        break;
                    case 'k':
                    case 'a':
                        if (i > 2) {
                            return false;
                        }
                        break;
                    case 'B':
                        if (i < 5) {
                            return false;
                        }
                        break;
                    case 'b':
                        if (i > 4) {
                            return false;
                        }
                        break;
                    default:
                        break;
                }
            }
        }
        return true;
    }
}
