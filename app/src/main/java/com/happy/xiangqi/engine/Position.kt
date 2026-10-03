package com.happy.xiangqi.engine

import kotlin.random.Random

/** Zobrist keys for the transposition table. */
object Zobrist {
    val pieceKey = Array(16) { LongArray(Board.SQUARES) }
    val sideKey: Long

    init {
        val rnd = Random(0x5EED_1234L)
        for (p in 1..14) for (s in 0 until Board.SQUARES) pieceKey[p][s] = rnd.nextLong()
        sideKey = rnd.nextLong()
    }
}

class Position {

    val board = IntArray(Board.SQUARES)
    var sideToMove = Piece.RED
        private set

    /** kingSq[RED], kingSq[BLACK] */
    val kingSq = IntArray(2)

    var hash = 0L
        private set

    /** Halfmove clock since the last capture / irreversible move. */
    var ply = 0
        private set

    /** Move number as it appears in FEN; incremented after Black moves. */
    var moveNumber = 1
        private set

    // ---- undo stacks
    private val undoFrom = IntArray(1024)
    private val undoTo = IntArray(1024)
    private val undoCaptured = IntArray(1024)
    private val undoHash = LongArray(1024)
    private val undoSide = IntArray(1024)
    private val undoPly = IntArray(1024)
    private val undoMoveNo = IntArray(1024)
    private var undoTop = 0

    // ---- piece lists (simple index stacks, rebuilt lazily)
    private val pieceSquares = Array(15) { IntArray(90) { -1 } }
    private val pieceCount = IntArray(15)

    init {
        clear()
    }

    fun clear() {
        board.fill(Piece.EMPTY)
        pieceCount.fill(0)
        for (t in 1..14) pieceSquares[t].fill(-1)
        sideToMove = Piece.RED
        hash = 0L
        ply = 0
        moveNumber = 1
        undoTop = 0
        kingSq[Piece.RED] = -1
        kingSq[Piece.BLACK] = -1
    }

    fun copyFrom(o: Position) {
        board.indices.forEach { board[it] = o.board[it] }
        sideToMove = o.sideToMove
        kingSq[Piece.RED] = o.kingSq[Piece.RED]
        kingSq[Piece.BLACK] = o.kingSq[Piece.BLACK]
        hash = o.hash
        ply = o.ply
        moveNumber = o.moveNumber
        undoTop = 0
        for (p in 1..14) {
            pieceCount[p] = o.pieceCount[p]
            System.arraycopy(o.pieceSquares[p], 0, pieceSquares[p], 0, 90)
        }
    }

    private fun addPiece(p: Int, s: Int) {
        pieceSquares[p][pieceCount[p]++] = s
    }

    private fun removePiece(p: Int, s: Int) {
        val n = pieceCount[p]
        for (i in 0 until n) {
            if (pieceSquares[p][i] == s) {
                for (j in i until n - 1) pieceSquares[p][j] = pieceSquares[p][j + 1]
                pieceSquares[p][n - 1] = -1
                pieceCount[p] = n - 1
                return
            }
        }
    }

    fun squaresOf(p: Int): IntArray = pieceSquares[p]
    fun countOf(p: Int): Int = pieceCount[p]
    fun has(p: Int): Boolean = pieceCount[p] > 0

    fun setFen(fen: String): Boolean {
        clear()
        val parts = fen.trim().split(" ")
        val rows = parts[0].split("/")
        if (rows.size != 10) return false
        for (ri in 0 until 10) {
            // FEN starts at Black's back rank, which is rank 0 on screen.
            val rank = ri
            var f = 0
            for (ch in rows[ri]) {
                when {
                    ch.isDigit() -> f += ch - '0'
                    else -> {
                        if (f > 8) return false
                        val p = fenCharToPiece(ch)
                        if (p == Piece.EMPTY) return false
                        place(p, Board.sq(f, rank))
                        f++
                    }
                }
            }
            if (f != 9) return false
        }
        sideToMove = if (parts.getOrNull(1)?.equals("b", true) == true) Piece.BLACK else Piece.RED
        moveNumber = parts.getOrNull(5)?.toIntOrNull()
            ?: parts.getOrNull(4)?.toIntOrNull()
            ?: 1
        hash = computeHash()
        kingSq[Piece.RED] = board.indexOfFirst { it == Piece.R_KING }
        kingSq[Piece.BLACK] = board.indexOfFirst { it == Piece.B_KING }
        return true
    }

    private fun place(p: Int, s: Int) {
        board[s] = p
        addPiece(p, s)
        if (p == Piece.R_KING) kingSq[Piece.RED] = s
        if (p == Piece.B_KING) kingSq[Piece.BLACK] = s
    }

    private fun computeHash(): Long {
        var h = 0L
        for (s in 0 until Board.SQUARES) {
            val p = board[s]
            if (p != Piece.EMPTY) h = h xor Zobrist.pieceKey[p][s]
        }
        if (sideToMove == Piece.BLACK) h = h xor Zobrist.sideKey
        return h
    }

    fun fen(): String {
        val sb = StringBuilder()
        for (r in 0 until 10) {
            var emptyRun = 0
            for (f in 0 until 9) {
                val p = board[Board.sq(f, r)]
                if (p == Piece.EMPTY) {
                    emptyRun++
                } else {
                    if (emptyRun > 0) { sb.append(emptyRun); emptyRun = 0 }
                    sb.append(pieceToFenChar(p))
                }
            }
            if (emptyRun > 0) sb.append(emptyRun)
            if (r < 9) sb.append('/')
        }
        sb.append(if (sideToMove == Piece.RED) " w" else " b")
        sb.append(" - - ")
        sb.append(moveNumber.toString())
        return sb.toString()
    }

    /** Compact position key used for caching. */
    fun positionKey(): String {
        val sb = StringBuilder(91)
        for (r in 0 until 10) for (f in 0 until 9) sb.append(pieceToFenChar(board[Board.sq(f, r)]))
        sb.append(if (sideToMove == Piece.RED) 'w' else 'b')
        return sb.toString()
    }

    // ------------------------------------------------------------------ moves
    fun makeMove(m: Int) {
        val from = Move.from(m)
        val to = Move.to(m)
        val piece = board[from]
        val captured = board[to]

        undoFrom[undoTop] = from
        undoTo[undoTop] = to
        undoCaptured[undoTop] = captured
        undoHash[undoTop] = hash
        undoSide[undoTop] = sideToMove
        undoPly[undoTop] = ply
        undoMoveNo[undoTop] = moveNumber
        undoTop++

        hash = hash xor Zobrist.pieceKey[piece][from] xor Zobrist.pieceKey[piece][to]
        if (captured != Piece.EMPTY) {
            hash = hash xor Zobrist.pieceKey[captured][to]
            removePiece(captured, to)
            ply = 0
        } else {
            ply++
        }
        board[from] = Piece.EMPTY
        board[to] = piece
        removePiece(piece, from)
        addPiece(piece, to)
        if (piece == Piece.R_KING) kingSq[Piece.RED] = to
        if (piece == Piece.B_KING) kingSq[Piece.BLACK] = to

        sideToMove = Piece.other(sideToMove)
        if (sideToMove == Piece.BLACK) moveNumber++
        hash = hash xor Zobrist.sideKey
    }

    fun unmakeMove() {
        undoTop--
        val from = undoFrom[undoTop]
        val to = undoTo[undoTop]
        val captured = undoCaptured[undoTop]
        val piece = board[to]

        sideToMove = undoSide[undoTop]
        hash = undoHash[undoTop]
        ply = undoPly[undoTop]
        moveNumber = undoMoveNo[undoTop]

        board[from] = piece
        board[to] = captured
        removePiece(piece, to)
        addPiece(piece, from)
        if (captured != Piece.EMPTY) addPiece(captured, to)
        if (piece == Piece.R_KING) kingSq[Piece.RED] = from
        if (piece == Piece.B_KING) kingSq[Piece.BLACK] = from
    }

    /**
     * The only illegality in xiangqi is the two kings facing each other on one file
     * with nothing between them ("flying general").
     */
    fun kingsFacing(): Boolean {
        val r = kingSq[Piece.RED]
        val b = kingSq[Piece.BLACK]
        if (r < 0 || b < 0) return false
        val f = Board.file(r)
        if (f != Board.file(b)) return false
        // Only the squares on the shared file count, so walk ranks, not square indices.
        val a = minOf(Board.rank(r), Board.rank(b))
        val z = maxOf(Board.rank(r), Board.rank(b))
        for (rank in a + 1 until z) if (board[Board.sq(f, rank)] != Piece.EMPTY) return false
        return true
    }

    /**
     * Would [m] leave the mover's king facing the enemy king?
     * Only pieces on the shared king file can change that, so the common case is cheap.
     */
    fun leavesFacingKings(m: Int): Boolean {
        val from = Move.from(m)
        val to = Move.to(m)
        val piece = board[from]
        val me = Piece.color(piece)

        // the move is harmless unless it touches either king's file
        val ff = Board.file(from)
        val tf = Board.file(to)
        val touches = ff == tf || ff == Board.file(kingSq[me]) || tf == Board.file(kingSq[me]) ||
                ff == Board.file(kingSq[Piece.other(me)]) || tf == Board.file(kingSq[Piece.other(me)])
        if (!touches) return false

        makeMove(m)
        val bad = kingsFacing()
        unmakeMove()
        return bad
    }

    fun isLegal(m: Int): Boolean = !leavesFacingKings(m)

    // --------------------------------------------------------- move generation
    private val moveBuf = IntArray(128)

    fun generatePseudo(out: IntArray): Int {
        var n = 0
        val us = sideToMove
        for (type in 1..7) {
            val p = Piece.of(us, type)
            val cnt = pieceCount[p]
            if (cnt == 0) continue
            val list = pieceSquares[p]
            for (i in 0 until cnt) {
                val s = list[i]
                n = genPiece(p, s, out, n)
                if (n >= out.size) return n
            }
        }
        return n
    }

    fun generateLegal(out: IntArray): Int {
        val n = generatePseudo(out)
        var w = 0
        for (i in 0 until n) {
            val m = out[i]
            if (!leavesFacingKings(m)) out[w++] = m
        }
        return w
    }

    /**
     * Kings can never be captured in xiangqi: there is no check, so a position where the
     * enemy general is en prise is simply lost. Allowing the capture would both corrupt the
     * king squares and let perft walk into impossible positions, so it is filtered here.
     */
    private fun canLand(q: Int, us: Int): Boolean =
        q == Piece.EMPTY || (Piece.color(q) != us && !isKingPiece(q))

    private fun isKingPiece(p: Int): Boolean = p == Piece.R_KING || p == Piece.B_KING

    /** Sliding pieces may capture the first enemy piece, unless it is a king. */
    private fun canCapture(q: Int, us: Int): Boolean =
        q != Piece.EMPTY && Piece.color(q) != us && !isKingPiece(q)

    private fun genPiece(p: Int, s: Int, out: IntArray, n0: Int): Int {
        var n = n0
        val f0 = Board.file(s)
        val r0 = Board.rank(s)
        val us = Piece.color(p)
        val red = us == Piece.RED
        when (Piece.type(p)) {
            Piece.KING -> {
                for (d in ORTHO) {
                    val f = f0 + d[0]; val r = r0 + d[1]
                    if (f !in 0..8 || r !in 0..9) continue
                    if (!Board.inPalaceOf(Board.sq(f, r), red)) continue
                    if (!canLand(board[Board.sq(f, r)], us)) continue
                    out[n++] = Move.make(s, Board.sq(f, r))
                }
            }
            Piece.ADVISOR -> {
                for (d in DIAG) {
                    val f = f0 + d[0]; val r = r0 + d[1]
                    if (f !in 0..8 || r !in 0..9) continue
                    if (!Board.inPalaceOf(Board.sq(f, r), red)) continue
                    if (!canLand(board[Board.sq(f, r)], us)) continue
                    out[n++] = Move.make(s, Board.sq(f, r))
                }
            }
            Piece.ELEPHANT -> {
                for (d in DIAG) {
                    val f = f0 + d[0] * 2; val r = r0 + d[1] * 2
                    if (f !in 0..8 || r !in 0..9) continue
                    val t = Board.sq(f, r)
                    if (Board.ownHalf(t, red) != Board.ownHalf(s, red)) continue  // no river crossing
                    if (board[Board.sq(f0 + d[0], r0 + d[1])] != Piece.EMPTY) continue  // blocked eye
                    if (!canLand(board[t], us)) continue
                    out[n++] = Move.make(s, t)
                }
            }
            Piece.HORSE -> {
                for (d in HORSE) {
                    val lf = f0 + d[0]; val lr = r0 + d[1]
                    if (lf !in 0..8 || lr !in 0..9) continue
                    if (board[Board.sq(lf, lr)] != Piece.EMPTY) continue      // hobbled horse
                    val f = f0 + d[2]; val r = r0 + d[3]
                    if (f !in 0..8 || r !in 0..9) continue
                    val t = Board.sq(f, r)
                    if (!canLand(board[t], us)) continue
                    out[n++] = Move.make(s, t)
                }
            }
            Piece.ROOK -> {
                for (d in ORTHO) {
                    var f = f0 + d[0]; var r = r0 + d[1]
                    while (f in 0..8 && r in 0..9) {
                        val t = Board.sq(f, r)
                        val q = board[t]
                        if (q == Piece.EMPTY) { out[n++] = Move.make(s, t) }
                        else {
                            if (canCapture(q, us)) out[n++] = Move.make(s, t)
                            break
                        }
                        f += d[0]; r += d[1]
                    }
                }
            }
            Piece.CANNON -> {
                for (d in ORTHO) {
                    var f = f0 + d[0]; var r = r0 + d[1]
                    // phase 1: quiet moves, stop at the first piece (the screen)
                    while (f in 0..8 && r in 0..9) {
                        val t = Board.sq(f, r)
                        if (board[t] != Piece.EMPTY) break
                        out[n++] = Move.make(s, t)
                        f += d[0]; r += d[1]
                    }
                    if (f !in 0..8 || r !in 0..9) continue
                    // phase 2: jump the screen, take the first piece behind it
                    f += d[0]; r += d[1]
                    while (f in 0..8 && r in 0..9) {
                        val t = Board.sq(f, r)
                        val q = board[t]
                        if (q != Piece.EMPTY) {
                            if (canCapture(q, us)) out[n++] = Move.make(s, t)
                            break
                        }
                        f += d[0]; r += d[1]
                    }
                }
            }
            Piece.PAWN -> {
                val fr = r0 + if (red) -1 else 1
                if (fr in 0..9 && canLand(board[Board.sq(f0, fr)], us)) {
                    out[n++] = Move.make(s, Board.sq(f0, fr))
                }
                // sideways only after crossing the river
                if (if (red) r0 <= 4 else r0 >= 5) {
                    for (df in intArrayOf(-1, 1)) {
                        val f = f0 + df
                        if (f !in 0..8) continue
                        val t = Board.sq(f, r0)
                        if (!canLand(board[t], us)) continue
                        out[n++] = Move.make(s, t)
                    }
                }
            }
        }
        return n
    }

    fun hasLegalMove(): Boolean {
        val n = generatePseudo(moveBuf)
        for (i in 0 until n) if (!leavesFacingKings(moveBuf[i])) return true
        return false
    }

    fun legalMoves(): IntArray {
        val tmp = IntArray(160)
        val n = generateLegal(tmp)
        return tmp.copyOf(n)
    }

    fun applyUci(uci: String): Boolean {
        val f = uci.getOrNull(0)?.let { "abcdefghi".indexOf(it) } ?: return false
        val r = uci.getOrNull(1)?.minus('0') ?: return false
        val t = uci.getOrNull(2)?.let { "abcdefghi".indexOf(it) } ?: return false
        val r2 = uci.getOrNull(3)?.minus('0') ?: return false
        val from = Board.sq(f, 9 - r)
        val to = Board.sq(t, 9 - r2)
        val m = Move.make(from, to)
        return if (isLegal(m)) { makeMove(m); true } else false
    }

    fun toUci(m: Int): String {
        val f = Move.from(m); val t = Move.to(m)
        return "" + "abcdefghi"[Board.file(f)] + (9 - Board.rank(f)) +
                "abcdefghi"[Board.file(t)] + (9 - Board.rank(t))
    }

    /** Material value of a single piece, from Red's point of view. */
    fun pieceValue(p: Int): Int = VALUES[Piece.type(p)]

    companion object {
        val VALUES = intArrayOf(0, 10000, 200, 200, 420, 900, 450, 100)

        private val ORTHO = arrayOf(
            intArrayOf(0, 1), intArrayOf(0, -1), intArrayOf(1, 0), intArrayOf(-1, 0)
        )
        private val DIAG = arrayOf(
            intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1)
        )

        /**
         * Horse moves as [legFileDelta, legRankDelta, targetFileDelta, targetRankDelta].
         * The leg is the orthogonal step that must be clear; the target is the
         * diagonal step beyond it.
         */
        private val HORSE = arrayOf(
            intArrayOf(0, 1, 1, 2), intArrayOf(0, 1, -1, 2),
            intArrayOf(0, -1, 1, -2), intArrayOf(0, -1, -1, -2),
            intArrayOf(1, 0, 2, 1), intArrayOf(1, 0, 2, -1),
            intArrayOf(-1, 0, -2, 1), intArrayOf(-1, 0, -2, -1)
        )

        fun fenCharToPiece(ch: Char): Int = when (ch) {
            'K' -> Piece.R_KING; 'A' -> Piece.R_ADVISOR; 'B' -> Piece.R_ELEPHANT
            'N', 'H' -> Piece.R_HORSE; 'R' -> Piece.R_ROOK; 'C' -> Piece.R_CANNON
            'P' -> Piece.R_PAWN
            'k' -> Piece.B_KING; 'a' -> Piece.B_ADVISOR; 'b' -> Piece.B_ELEPHANT
            'n', 'h' -> Piece.B_HORSE; 'r' -> Piece.B_ROOK; 'c' -> Piece.B_CANNON
            'p' -> Piece.B_PAWN
            else -> Piece.EMPTY
        }

        fun pieceToFenChar(p: Int): Char = when (p) {
            Piece.R_KING -> 'K'; Piece.R_ADVISOR -> 'A'; Piece.R_ELEPHANT -> 'B'
            Piece.R_HORSE -> 'N'; Piece.R_ROOK -> 'R'; Piece.R_CANNON -> 'C'; Piece.R_PAWN -> 'P'
            Piece.B_KING -> 'k'; Piece.B_ADVISOR -> 'a'; Piece.B_ELEPHANT -> 'b'
            Piece.B_HORSE -> 'n'; Piece.B_ROOK -> 'r'; Piece.B_CANNON -> 'c'; Piece.B_PAWN -> 'p'
            else -> '.'
        }

        const val START_FEN = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR"
    }
}
