package com.happy.xiangqi.engine

/**
 * Traditional Chinese xiangqi notation, e.g. 炮二平五 / 马8进7 / 前马进七.
 *
 * Files are numbered from each player's own right-hand side, so Red counts
 * 8..0 as 九..一 and Black counts 0..8 as 1..9.
 */
object Notation {

    private val CN_DIGITS = charArrayOf('一', '二', '三', '四', '五', '六', '七', '八', '九')

    /** File number as written for the given colour: 1..9, left-to-right from their right. */
    private fun fileNum(file: Int, red: Boolean): Int =
        if (red) 9 - file else file + 1

    private fun fileChar(num: Int, red: Boolean): String =
        if (red) CN_DIGITS[num - 1].toString() else num.toString()

    /** Step counts use the mover's numeral system too: 一二三… for Red, 123… for Black. */
    private fun countChar(n: Int, red: Boolean): String =
        if (red) CN_DIGITS[n - 1].toString() else n.toString()

    /**
     * Render [move] for the position it was made in.
     * [pos] must still hold the position *before* the move.
     *
     * The number after 进/退/平 is the destination file, except when the piece stays on its
     * own file, in which case it is the number of ranks travelled. So 炮二平五 and 傌二进三
     * both name the destination file, while 兵九进一 counts the step.
     */
    fun toChinese(pos: Position, move: Int): String {
        val from = Move.from(move)
        val to = Move.to(move)
        val piece = pos.board[from]
        val red = Piece.isRed(piece)
        val type = Piece.type(piece)

        val prefix = frontBackPrefix(pos, from, type, red)
        val name = Piece.glyph(piece).toString()

        // Red advances toward rank 0, Black toward rank 9.
        val forward = if (red) -1 else 1
        val delta = (Board.rank(to) - Board.rank(from)) * forward
        val dirWord = when {
            delta > 0 -> "进"
            delta < 0 -> "退"
            else -> "平"
        }

        val sameFile = Board.file(to) == Board.file(from)
        val target = if (sameFile) {
            countChar(Math.abs(Board.rank(to) - Board.rank(from)), red)
        } else {
            fileChar(fileNum(Board.file(to), red), red)
        }

        return prefix + name + fileChar(fileNum(Board.file(from), red), red) + dirWord + target
    }

    /**
     * Disambiguate two identical pieces on one file with 前 / 后
     * (前 = the one closer to the enemy, 后 = the other one).
     */
    private fun frontBackPrefix(pos: Position, from: Int, type: Int, red: Boolean): String {
        val file = Board.file(from)
        var sameFile = 0
        for (r in 0 until 10) {
            val p = pos.board[Board.sq(file, r)]
            if (p != Piece.EMPTY && Piece.type(p) == type && Piece.isRed(p) == red) sameFile++
        }
        if (sameFile < 2) return ""

        // order the two pieces from front (nearest the enemy) to back
        val ranks = (0 until 10).filter {
            val p = pos.board[Board.sq(file, it)]
            p != Piece.EMPTY && Piece.type(p) == type && Piece.isRed(p) == red
        }
        val myRank = Board.rank(from)
        // Red advances toward rank 0, Black toward rank 9.
        val frontRank = if (red) ranks.min() else ranks.max()
        val isFront = myRank == frontRank
        // With three or more on a file, 中 is used for the middle one.
        if (ranks.size == 2) return if (isFront) "前" else "后"
        val sorted = ranks.sortedBy { if (red) it else -it }
        val idx = sorted.indexOf(myRank)
        return when {
            idx == 0 -> "前"
            idx == ranks.size - 1 -> "后"
            else -> "中"
        }
    }

    /** Move as two coordinate pairs such as `h2e2`, matching UCI's xiangqi format. */
    fun toUci(pos: Position, move: Int): String = pos.toUci(move)

    /** Human readable target description, e.g. "红方 炮二 平五". */
    fun describe(pos: Position, move: Int): String {
        val piece = pos.board[Move.from(move)]
        val side = if (Piece.isRed(piece)) "红方" else "黑方"
        val captured = pos.board[Move.to(move)]
        val sb = StringBuilder()
        sb.append(side).append(' ').append(toChinese(pos, move))
        if (captured != Piece.EMPTY) sb.append("（吃").append(Piece.name(captured)).append("）")
        return sb.toString()
    }
}
