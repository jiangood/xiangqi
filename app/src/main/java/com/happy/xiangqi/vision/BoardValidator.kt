package com.happy.xiangqi.vision

import com.happy.xiangqi.engine.Piece
import com.happy.xiangqi.engine.Position

/**
 * Checks a recognised board before it is handed to the engine.
 *
 * These are not style checks. Each one corresponds to a way the recognition can be wrong in
 * a way that still produces a syntactically valid FEN, and answering from such a position
 * would be worse than saying nothing:
 *
 *  - a missing general means a piece was missed or invented;
 *  - generals facing each other means the lattice is off, or a piece was read as empty;
 *  - a general, advisor or elephant off its own side of the board means the capture was read
 *    the wrong way round, which is otherwise a perfectly legal looking position.
 *
 * Free of Android and OpenCV, so it runs in the JVM test suite.
 */
object BoardValidator {

    fun validate(reading: BoardReading): List<String> {
        val problems = ArrayList<String>()
        val pos = Position()
        if (!pos.setFen(reading.toFen())) {
            problems += "棋盘数据异常"
            return problems
        }
        if (!pos.has(Piece.R_KING)) problems += "未找到红帅"
        if (!pos.has(Piece.B_KING)) problems += "未找到黑将"

        val total = ALL_PIECES.sumOf { pos.countOf(it) }
        if (total > 32) problems += "棋子数多于 32（识别到 $total）"
        if (pos.kingsFacing()) problems += "两个将帅在同一列，请调整识别"

        if (!homeRanksHold(reading.toFen())) {
            problems += "棋盘朝向可能反了，请在设置里确认「红方在下」"
        }
        if (reading.ambiguous.isNotEmpty()) {
            problems += "${reading.ambiguous.size} 个棋子置信度偏低"
        }
        return problems
    }

    /**
     * True when no piece stands where the rules say it can never stand.
     *
     * A mirrored read is otherwise a perfectly legal looking position, so the app needs one
     * asymmetry to test against, and only the pieces that really are confined provide one:
     *
     *  - general and advisors never leave their palace (red ranks 7-9, black ranks 0-2);
     *  - an elephant never crosses the river (red ranks 5-9, black ranks 0-4).
     *
     * Mirroring always drags one general into the opponent's palace, so this still catches a
     * flipped board while never firing on ordinary play.
     *
     * Rooks, cannons, horses and pawns must be excluded: they reach any square of the board
     * during normal play, and a red cannon on black's back rank is not evidence of anything.
     */
    fun homeRanksHold(fen: String): Boolean {
        val ranks = fen.substringBefore(' ').split('/')
        if (ranks.size != 10) return false
        for ((i, rank) in ranks.withIndex()) {
            for (c in rank) {
                if (!c.isLetter()) continue
                when (c) {
                    'K', 'A' -> if (i < 7) return false
                    'k', 'a' -> if (i > 2) return false
                    'B' -> if (i < 5) return false
                    'b' -> if (i > 4) return false
                }
            }
        }
        return true
    }

    private val ALL_PIECES = listOf(
        Piece.R_KING, Piece.B_KING,
        Piece.R_ADVISOR, Piece.B_ADVISOR,
        Piece.R_ELEPHANT, Piece.B_ELEPHANT,
        Piece.R_HORSE, Piece.B_HORSE,
        Piece.R_ROOK, Piece.B_ROOK,
        Piece.R_CANNON, Piece.B_CANNON,
        Piece.R_PAWN, Piece.B_PAWN
    )
}
