package com.happy.xiangqi.engine

/**
 * Board geometry and piece encoding.
 *
 * The board is 9 files x 10 ranks. Rank 0 is Black's back rank (top of the screen),
 * rank 9 is Red's back rank (bottom). Square index = rank * 9 + file, so
 * `sq % 9` is the file (0 = leftmost as seen on screen) and `sq / 9` is the rank.
 */
object Board {
    const val FILES = 9
    const val RANKS = 10
    const val SQUARES = FILES * RANKS

    fun file(sq: Int): Int = sq % FILES
    fun rank(sq: Int): Int = sq / FILES
    fun sq(file: Int, rank: Int): Int = rank * FILES + file

    /** Palaces: files 3..5, ranks 0..2 (Black) and 7..9 (Red). */
    fun inPalace(sq: Int): Boolean {
        val f = file(sq)
        val r = rank(sq)
        return f in 3..5 && (r <= 2 || r >= 7)
    }

    fun inPalaceOf(sq: Int, red: Boolean): Boolean {
        val r = rank(sq)
        return file(sq) in 3..5 && if (red) r >= 7 else r <= 2
    }

    /** True if [sq] is on Red's side of the river (ranks 7..9). */
    fun redSide(sq: Int): Boolean = rank(sq) >= 5

    fun ownHalf(sq: Int, red: Boolean): Boolean =
        if (red) rank(sq) >= 5 else rank(sq) <= 4
}

object Piece {
    const val EMPTY = 0

    // Red = 1..7, Black = 8..14
    const val R_KING = 1
    const val R_ADVISOR = 2
    const val R_ELEPHANT = 3
    const val R_HORSE = 4
    const val R_ROOK = 5
    const val R_CANNON = 6
    const val R_PAWN = 7

    const val B_KING = 8
    const val B_ADVISOR = 9
    const val B_ELEPHANT = 10
    const val B_HORSE = 11
    const val B_ROOK = 12
    const val B_CANNON = 13
    const val B_PAWN = 14

    const val RED = 0
    const val BLACK = 1

    fun color(p: Int): Int = if (p >= B_KING) BLACK else RED
    fun other(c: Int): Int = c xor 1
    fun type(p: Int): Int = if (p >= B_KING) p - 7 else p
    fun of(color: Int, type: Int): Int = if (color == RED) type else type + 7
    fun isRed(p: Int): Boolean = p in R_KING..R_PAWN
    fun isBlack(p: Int): Boolean = p in B_KING..B_PAWN
    fun opp(p: Int): Int = if (isRed(p)) p + 7 else p - 7

    val KING = R_KING
    val ADVISOR = R_ADVISOR
    val ELEPHANT = R_ELEPHANT
    val HORSE = R_HORSE
    val ROOK = R_ROOK
    val CANNON = R_CANNON
    val PAWN = R_PAWN

    /** Traditional glyphs used in the advice card. */
    fun glyph(p: Int): String = when (p) {
        R_KING -> "帥"; R_ADVISOR -> "仕"; R_ELEPHANT -> "相"; R_HORSE -> "傌"
        R_ROOK -> "俥"; R_CANNON -> "炮"; R_PAWN -> "兵"
        B_KING -> "將"; B_ADVISOR -> "士"; B_ELEPHANT -> "象"; B_HORSE -> "馬"
        B_ROOK -> "車"; B_CANNON -> "砲"; B_PAWN -> "卒"
        else -> "·"
    }

    fun name(p: Int): String = when (p) {
        R_KING -> "帅"; R_ADVISOR -> "仕"; R_ELEPHANT -> "相"; R_HORSE -> "马"
        R_ROOK -> "车"; R_CANNON -> "炮"; R_PAWN -> "兵"
        B_KING -> "将"; B_ADVISOR -> "士"; B_ELEPHANT -> "象"; B_HORSE -> "马"
        B_ROOK -> "车"; B_CANNON -> "炮"; B_PAWN -> "卒"
        else -> "空"
    }
}

/** A move packed into a single Int: from in bits 0..6, to in bits 7..13. */
object Move {
    const val NONE = 0

    inline fun make(from: Int, to: Int): Int = from or (to shl 7)
    inline fun from(m: Int): Int = m and 0x7F
    inline fun to(m: Int): Int = (m ushr 7) and 0x7F
}
