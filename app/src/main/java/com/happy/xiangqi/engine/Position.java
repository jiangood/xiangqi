package com.happy.xiangqi.engine;

import java.util.Arrays;

public class Position {

    public final int[] board = new int[Board.SQUARES];
    private int sideToMove = Piece.RED;

    /** kingSq[RED], kingSq[BLACK] */
    public final int[] kingSq = new int[2];

    private long hash = 0L;

    /** Halfmove clock since the last capture / irreversible move. */
    private int ply = 0;

    /** Move number as it appears in FEN; incremented after Black moves. */
    private int moveNumber = 1;

    // ---- undo stacks
    private final int[] undoFrom = new int[1024];
    private final int[] undoTo = new int[1024];
    private final int[] undoCaptured = new int[1024];
    private final long[] undoHash = new long[1024];
    private final int[] undoSide = new int[1024];
    private final int[] undoPly = new int[1024];
    private final int[] undoMoveNo = new int[1024];
    private int undoTop = 0;

    // ---- piece lists (simple index stacks, rebuilt lazily)
    private final int[][] pieceSquares = new int[15][90];
    private final int[] pieceCount = new int[15];

    public Position() {
        clear();
    }

    public int getSideToMove() {
        return sideToMove;
    }

    public long getHash() {
        return hash;
    }

    public int getPly() {
        return ply;
    }

    public int getMoveNumber() {
        return moveNumber;
    }

    public void clear() {
        Arrays.fill(board, Piece.EMPTY);
        Arrays.fill(pieceCount, 0);
        for (int t = 1; t <= 14; t++) {
            Arrays.fill(pieceSquares[t], -1);
        }
        sideToMove = Piece.RED;
        hash = 0L;
        ply = 0;
        moveNumber = 1;
        undoTop = 0;
        kingSq[Piece.RED] = -1;
        kingSq[Piece.BLACK] = -1;
    }

    public void copyFrom(Position o) {
        System.arraycopy(o.board, 0, board, 0, board.length);
        sideToMove = o.sideToMove;
        kingSq[Piece.RED] = o.kingSq[Piece.RED];
        kingSq[Piece.BLACK] = o.kingSq[Piece.BLACK];
        hash = o.hash;
        ply = o.ply;
        moveNumber = o.moveNumber;
        undoTop = 0;
        for (int p = 1; p <= 14; p++) {
            pieceCount[p] = o.pieceCount[p];
            System.arraycopy(o.pieceSquares[p], 0, pieceSquares[p], 0, 90);
        }
    }

    private void addPiece(int p, int s) {
        pieceSquares[p][pieceCount[p]++] = s;
    }

    private void removePiece(int p, int s) {
        int n = pieceCount[p];
        for (int i = 0; i < n; i++) {
            if (pieceSquares[p][i] == s) {
                for (int j = i; j < n - 1; j++) {
                    pieceSquares[p][j] = pieceSquares[p][j + 1];
                }
                pieceSquares[p][n - 1] = -1;
                pieceCount[p] = n - 1;
                return;
            }
        }
    }

    public int[] squaresOf(int p) {
        return pieceSquares[p];
    }

    public int countOf(int p) {
        return pieceCount[p];
    }

    public boolean has(int p) {
        return pieceCount[p] > 0;
    }

    public boolean setFen(String fen) {
        clear();
        String[] parts = fen.trim().split(" ");
        if (parts.length == 0) {
            return false;
        }
        String[] rows = parts[0].split("/");
        if (rows.length != 10) {
            return false;
        }
        for (int ri = 0; ri < 10; ri++) {
            // FEN starts at Black's back rank, which is rank 0 on screen.
            int rank = ri;
            int f = 0;
            String row = rows[ri];
            for (int ci = 0; ci < row.length(); ci++) {
                char ch = row.charAt(ci);
                if (Character.isDigit(ch)) {
                    f += ch - '0';
                } else {
                    if (f > 8) {
                        return false;
                    }
                    int p = fenCharToPiece(ch);
                    if (p == Piece.EMPTY) {
                        return false;
                    }
                    place(p, Board.sq(f, rank));
                    f++;
                }
            }
            if (f != 9) {
                return false;
            }
        }
        sideToMove = parts.length > 1 && "b".equalsIgnoreCase(parts[1]) ? Piece.BLACK : Piece.RED;
        Integer mn = null;
        if (parts.length > 5) {
            mn = tryParseInt(parts[5]);
        }
        if (mn == null && parts.length > 4) {
            mn = tryParseInt(parts[4]);
        }
        moveNumber = mn != null ? mn : 1;
        hash = computeHash();
        kingSq[Piece.RED] = indexOfPiece(Piece.R_KING);
        kingSq[Piece.BLACK] = indexOfPiece(Piece.B_KING);
        return true;
    }

    private static Integer tryParseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private int indexOfPiece(int p) {
        for (int s = 0; s < board.length; s++) {
            if (board[s] == p) {
                return s;
            }
        }
        return -1;
    }

    private void place(int p, int s) {
        board[s] = p;
        addPiece(p, s);
        if (p == Piece.R_KING) {
            kingSq[Piece.RED] = s;
        }
        if (p == Piece.B_KING) {
            kingSq[Piece.BLACK] = s;
        }
    }

    private long computeHash() {
        long h = 0L;
        for (int s = 0; s < Board.SQUARES; s++) {
            int p = board[s];
            if (p != Piece.EMPTY) {
                h = h ^ Zobrist.pieceKey[p][s];
            }
        }
        if (sideToMove == Piece.BLACK) {
            h = h ^ Zobrist.sideKey;
        }
        return h;
    }

    /**
     * Zobrist hash of the position, side to move included: the key the opening book is indexed
     * by. {@code makeMove}/{@code unmakeMove} keep it in step, so the same position always
     * produces the same value regardless of how it was reached or what the move counters say.
     */
    public long hash() {
        return hash;
    }

    public String fen() {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < 10; r++) {
            int emptyRun = 0;
            for (int f = 0; f < 9; f++) {
                int p = board[Board.sq(f, r)];
                if (p == Piece.EMPTY) {
                    emptyRun++;
                } else {
                    if (emptyRun > 0) {
                        sb.append(emptyRun);
                        emptyRun = 0;
                    }
                    sb.append(pieceToFenChar(p));
                }
            }
            if (emptyRun > 0) {
                sb.append(emptyRun);
            }
            if (r < 9) {
                sb.append('/');
            }
        }
        sb.append(sideToMove == Piece.RED ? " w" : " b");
        sb.append(" - - ");
        sb.append(moveNumber);
        return sb.toString();
    }

    /** Compact position key used for caching. */
    public String positionKey() {
        StringBuilder sb = new StringBuilder(91);
        for (int r = 0; r < 10; r++) {
            for (int f = 0; f < 9; f++) {
                sb.append(pieceToFenChar(board[Board.sq(f, r)]));
            }
        }
        sb.append(sideToMove == Piece.RED ? 'w' : 'b');
        return sb.toString();
    }

    // ------------------------------------------------------------------ moves
    public void makeMove(int m) {
        int from = Move.from(m);
        int to = Move.to(m);
        int piece = board[from];
        int captured = board[to];

        undoFrom[undoTop] = from;
        undoTo[undoTop] = to;
        undoCaptured[undoTop] = captured;
        undoHash[undoTop] = hash;
        undoSide[undoTop] = sideToMove;
        undoPly[undoTop] = ply;
        undoMoveNo[undoTop] = moveNumber;
        undoTop++;

        hash = hash ^ Zobrist.pieceKey[piece][from] ^ Zobrist.pieceKey[piece][to];
        if (captured != Piece.EMPTY) {
            hash = hash ^ Zobrist.pieceKey[captured][to];
            removePiece(captured, to);
            ply = 0;
        } else {
            ply++;
        }
        board[from] = Piece.EMPTY;
        board[to] = piece;
        removePiece(piece, from);
        addPiece(piece, to);
        if (piece == Piece.R_KING) {
            kingSq[Piece.RED] = to;
        }
        if (piece == Piece.B_KING) {
            kingSq[Piece.BLACK] = to;
        }

        sideToMove = Piece.other(sideToMove);
        if (sideToMove == Piece.BLACK) {
            moveNumber++;
        }
        hash = hash ^ Zobrist.sideKey;
    }

    public void unmakeMove() {
        undoTop--;
        int from = undoFrom[undoTop];
        int to = undoTo[undoTop];
        int captured = undoCaptured[undoTop];
        int piece = board[to];

        sideToMove = undoSide[undoTop];
        hash = undoHash[undoTop];
        ply = undoPly[undoTop];
        moveNumber = undoMoveNo[undoTop];

        board[from] = piece;
        board[to] = captured;
        removePiece(piece, to);
        addPiece(piece, from);
        if (captured != Piece.EMPTY) {
            addPiece(captured, to);
        }
        if (piece == Piece.R_KING) {
            kingSq[Piece.RED] = from;
        }
        if (piece == Piece.B_KING) {
            kingSq[Piece.BLACK] = from;
        }
    }

    /**
     * The only illegality in xiangqi is the two kings facing each other on one file
     * with nothing between them ("flying general").
     */
    public boolean kingsFacing() {
        int r = kingSq[Piece.RED];
        int b = kingSq[Piece.BLACK];
        if (r < 0 || b < 0) {
            return false;
        }
        int f = Board.file(r);
        if (f != Board.file(b)) {
            return false;
        }
        // Only the squares on the shared file count, so walk ranks, not square indices.
        int a = Math.min(Board.rank(r), Board.rank(b));
        int z = Math.max(Board.rank(r), Board.rank(b));
        for (int rank = a + 1; rank < z; rank++) {
            if (board[Board.sq(f, rank)] != Piece.EMPTY) {
                return false;
            }
        }
        return true;
    }

    /**
     * Would {@code m} leave the mover's king facing the enemy king?
     * Only pieces on the shared king file can change that, so the common case is cheap.
     */
    public boolean leavesFacingKings(int m) {
        int from = Move.from(m);
        int to = Move.to(m);
        int piece = board[from];
        int me = Piece.color(piece);

        // the move is harmless unless it touches either king's file
        int ff = Board.file(from);
        int tf = Board.file(to);
        boolean touches = ff == tf || ff == Board.file(kingSq[me]) || tf == Board.file(kingSq[me]) ||
                ff == Board.file(kingSq[Piece.other(me)]) || tf == Board.file(kingSq[Piece.other(me)]);
        if (!touches) {
            return false;
        }

        makeMove(m);
        boolean bad = kingsFacing();
        unmakeMove();
        return bad;
    }

    public boolean isLegal(int m) {
        return !leavesFacingKings(m);
    }

    // --------------------------------------------------------- move generation
    private final int[] moveBuf = new int[128];

    public int generatePseudo(int[] out) {
        int n = 0;
        int us = sideToMove;
        for (int type = 1; type <= 7; type++) {
            int p = Piece.of(us, type);
            int cnt = pieceCount[p];
            if (cnt == 0) {
                continue;
            }
            int[] list = pieceSquares[p];
            for (int i = 0; i < cnt; i++) {
                int s = list[i];
                n = genPiece(p, s, out, n);
                if (n >= out.length) {
                    return n;
                }
            }
        }
        return n;
    }

    public int generateLegal(int[] out) {
        int n = generatePseudo(out);
        int w = 0;
        for (int i = 0; i < n; i++) {
            int m = out[i];
            if (!leavesFacingKings(m)) {
                out[w++] = m;
            }
        }
        return w;
    }

    /**
     * Kings can never be captured in xiangqi: there is no check, so a position where the
     * enemy general is en prise is simply lost. Allowing the capture would both corrupt the
     * king squares and let perft walk into impossible positions, so it is filtered here.
     */
    private boolean canLand(int q, int us) {
        return q == Piece.EMPTY || (Piece.color(q) != us && !isKingPiece(q));
    }

    private boolean isKingPiece(int p) {
        return p == Piece.R_KING || p == Piece.B_KING;
    }

    /** Sliding pieces may capture the first enemy piece, unless it is a king. */
    private boolean canCapture(int q, int us) {
        return q != Piece.EMPTY && Piece.color(q) != us && !isKingPiece(q);
    }

    private int genPiece(int p, int s, int[] out, int n0) {
        int n = n0;
        int f0 = Board.file(s);
        int r0 = Board.rank(s);
        int us = Piece.color(p);
        boolean red = us == Piece.RED;
        switch (Piece.type(p)) {
            case Piece.KING: {
                for (int[] d : ORTHO) {
                    int f = f0 + d[0];
                    int r = r0 + d[1];
                    if (f < 0 || f > 8 || r < 0 || r > 9) {
                        continue;
                    }
                    if (!Board.inPalaceOf(Board.sq(f, r), red)) {
                        continue;
                    }
                    if (!canLand(board[Board.sq(f, r)], us)) {
                        continue;
                    }
                    out[n++] = Move.make(s, Board.sq(f, r));
                }
                break;
            }
            case Piece.ADVISOR: {
                for (int[] d : DIAG) {
                    int f = f0 + d[0];
                    int r = r0 + d[1];
                    if (f < 0 || f > 8 || r < 0 || r > 9) {
                        continue;
                    }
                    if (!Board.inPalaceOf(Board.sq(f, r), red)) {
                        continue;
                    }
                    if (!canLand(board[Board.sq(f, r)], us)) {
                        continue;
                    }
                    out[n++] = Move.make(s, Board.sq(f, r));
                }
                break;
            }
            case Piece.ELEPHANT: {
                for (int[] d : DIAG) {
                    int f = f0 + d[0] * 2;
                    int r = r0 + d[1] * 2;
                    if (f < 0 || f > 8 || r < 0 || r > 9) {
                        continue;
                    }
                    int t = Board.sq(f, r);
                    if (Board.ownHalf(t, red) != Board.ownHalf(s, red)) {
                        continue; // no river crossing
                    }
                    if (board[Board.sq(f0 + d[0], r0 + d[1])] != Piece.EMPTY) {
                        continue; // blocked eye
                    }
                    if (!canLand(board[t], us)) {
                        continue;
                    }
                    out[n++] = Move.make(s, t);
                }
                break;
            }
            case Piece.HORSE: {
                for (int[] d : HORSE) {
                    int lf = f0 + d[0];
                    int lr = r0 + d[1];
                    if (lf < 0 || lf > 8 || lr < 0 || lr > 9) {
                        continue;
                    }
                    if (board[Board.sq(lf, lr)] != Piece.EMPTY) {
                        continue; // hobbled horse
                    }
                    int f = f0 + d[2];
                    int r = r0 + d[3];
                    if (f < 0 || f > 8 || r < 0 || r > 9) {
                        continue;
                    }
                    int t = Board.sq(f, r);
                    if (!canLand(board[t], us)) {
                        continue;
                    }
                    out[n++] = Move.make(s, t);
                }
                break;
            }
            case Piece.ROOK: {
                for (int[] d : ORTHO) {
                    int f = f0 + d[0];
                    int r = r0 + d[1];
                    while (f >= 0 && f <= 8 && r >= 0 && r <= 9) {
                        int t = Board.sq(f, r);
                        int q = board[t];
                        if (q == Piece.EMPTY) {
                            out[n++] = Move.make(s, t);
                        } else {
                            if (canCapture(q, us)) {
                                out[n++] = Move.make(s, t);
                            }
                            break;
                        }
                        f += d[0];
                        r += d[1];
                    }
                }
                break;
            }
            case Piece.CANNON: {
                for (int[] d : ORTHO) {
                    int f = f0 + d[0];
                    int r = r0 + d[1];
                    // phase 1: quiet moves, stop at the first piece (the screen)
                    while (f >= 0 && f <= 8 && r >= 0 && r <= 9) {
                        int t = Board.sq(f, r);
                        if (board[t] != Piece.EMPTY) {
                            break;
                        }
                        out[n++] = Move.make(s, t);
                        f += d[0];
                        r += d[1];
                    }
                    if (f < 0 || f > 8 || r < 0 || r > 9) {
                        continue;
                    }
                    // phase 2: jump the screen, take the first piece behind it
                    f += d[0];
                    r += d[1];
                    while (f >= 0 && f <= 8 && r >= 0 && r <= 9) {
                        int t = Board.sq(f, r);
                        int q = board[t];
                        if (q != Piece.EMPTY) {
                            if (canCapture(q, us)) {
                                out[n++] = Move.make(s, t);
                            }
                            break;
                        }
                        f += d[0];
                        r += d[1];
                    }
                }
                break;
            }
            case Piece.PAWN: {
                int fr = r0 + (red ? -1 : 1);
                if (fr >= 0 && fr <= 9 && canLand(board[Board.sq(f0, fr)], us)) {
                    out[n++] = Move.make(s, Board.sq(f0, fr));
                }
                // sideways only after crossing the river
                if (red ? r0 <= 4 : r0 >= 5) {
                    for (int df : new int[]{-1, 1}) {
                        int f = f0 + df;
                        if (f < 0 || f > 8) {
                            continue;
                        }
                        int t = Board.sq(f, r0);
                        if (!canLand(board[t], us)) {
                            continue;
                        }
                        out[n++] = Move.make(s, t);
                    }
                }
                break;
            }
            default:
                break;
        }
        return n;
    }

    public boolean hasLegalMove() {
        int n = generatePseudo(moveBuf);
        for (int i = 0; i < n; i++) {
            if (!leavesFacingKings(moveBuf[i])) {
                return true;
            }
        }
        return false;
    }

    public int[] legalMoves() {
        int[] tmp = new int[160];
        int n = generateLegal(tmp);
        return Arrays.copyOf(tmp, n);
    }

    public boolean applyUci(String uci) {
        if (uci == null || uci.length() < 4) {
            return false;
        }
        int f = "abcdefghi".indexOf(uci.charAt(0));
        int r = uci.charAt(1) - '0';
        int t = "abcdefghi".indexOf(uci.charAt(2));
        int r2 = uci.charAt(3) - '0';
        if (f < 0 || t < 0) {
            return false;
        }
        int from = Board.sq(f, 9 - r);
        int to = Board.sq(t, 9 - r2);
        int m = Move.make(from, to);
        if (isLegal(m)) {
            makeMove(m);
            return true;
        }
        return false;
    }

    public String toUci(int m) {
        int f = Move.from(m);
        int t = Move.to(m);
        return "" + "abcdefghi".charAt(Board.file(f)) + (9 - Board.rank(f)) +
                "abcdefghi".charAt(Board.file(t)) + (9 - Board.rank(t));
    }

    /** Material value of a single piece, from Red's point of view. */
    public int pieceValue(int p) {
        return VALUES[Piece.type(p)];
    }

    public static final int[] VALUES = {0, 10000, 200, 200, 420, 900, 450, 100};

    private static final int[][] ORTHO = {
            {0, 1}, {0, -1}, {1, 0}, {-1, 0}
    };
    private static final int[][] DIAG = {
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    /**
     * Horse moves as [legFileDelta, legRankDelta, targetFileDelta, targetRankDelta].
     * The leg is the orthogonal step that must be clear; the target is the
     * diagonal step beyond it.
     */
    private static final int[][] HORSE = {
            {0, 1, 1, 2}, {0, 1, -1, 2},
            {0, -1, 1, -2}, {0, -1, -1, -2},
            {1, 0, 2, 1}, {1, 0, 2, -1},
            {-1, 0, -2, 1}, {-1, 0, -2, -1}
    };

    public static int fenCharToPiece(char ch) {
        switch (ch) {
            case 'K': return Piece.R_KING;
            case 'A': return Piece.R_ADVISOR;
            case 'B': return Piece.R_ELEPHANT;
            case 'N':
            case 'H': return Piece.R_HORSE;
            case 'R': return Piece.R_ROOK;
            case 'C': return Piece.R_CANNON;
            case 'P': return Piece.R_PAWN;
            case 'k': return Piece.B_KING;
            case 'a': return Piece.B_ADVISOR;
            case 'b': return Piece.B_ELEPHANT;
            case 'n':
            case 'h': return Piece.B_HORSE;
            case 'r': return Piece.B_ROOK;
            case 'c': return Piece.B_CANNON;
            case 'p': return Piece.B_PAWN;
            default: return Piece.EMPTY;
        }
    }

    public static char pieceToFenChar(int p) {
        switch (p) {
            case Piece.R_KING: return 'K';
            case Piece.R_ADVISOR: return 'A';
            case Piece.R_ELEPHANT: return 'B';
            case Piece.R_HORSE: return 'N';
            case Piece.R_ROOK: return 'R';
            case Piece.R_CANNON: return 'C';
            case Piece.R_PAWN: return 'P';
            case Piece.B_KING: return 'k';
            case Piece.B_ADVISOR: return 'a';
            case Piece.B_ELEPHANT: return 'b';
            case Piece.B_HORSE: return 'n';
            case Piece.B_ROOK: return 'r';
            case Piece.B_CANNON: return 'c';
            case Piece.B_PAWN: return 'p';
            default: return '.';
        }
    }

    public static final String START_FEN =
            "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR";
}
