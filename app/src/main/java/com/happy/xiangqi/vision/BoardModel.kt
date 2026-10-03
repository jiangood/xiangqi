package com.happy.xiangqi.vision

/** Geometry of the 9x10 xiangqi lattice in screen pixels. */
data class BoardGeometry(
    val originX: Double,
    val originY: Double,
    val stepX: Double,
    val stepY: Double
) {
    fun centreX(file: Int): Double = originX + stepX * file
    fun centreY(rank: Int): Double = originY + stepY * rank

    /** Board width/height in pixels, used to scale overlays. */
    val widthPx: Double get() = stepX * 8
    val heightPx: Double get() = stepY * 9

    fun copyOf() = BoardGeometry(originX, originY, stepX, stepY)

    companion object {
        /**
         * Layout of the reference 1080x2362 capture, expressed as fractions of the
         * screen so it scales to other resolutions. Overridable by the user in
         * CalibrationActivity, and refined from the actual capture at runtime.
         */
        val DEFAULT = BoardGeometry(
            originX = 70.5 / 1080.0,
            originY = 657.87 / 2362.0,
            stepX = 117.29 / 1080.0,
            stepY = 113.525 / 2362.0
        )

        fun fromFractions(w: Int, h: Int, g: BoardGeometry) = BoardGeometry(
            g.originX * w, g.originY * h, g.stepX * w, g.stepY * h
        )
    }
}

/** What the recogniser found for one intersection. */
data class CellReading(
    val file: Int,
    val rank: Int,
    val code: String?,        // null = no piece
    val score: Float,         // correlation of the winning template
    /**
     * How far the winning template is ahead of the best template belonging to a *different*
     * piece type. This, not [score], says whether the classification is trustworthy: a crop
     * can score poorly and still be unambiguous (see [BoardRecogniser.marginThreshold]),
     * whereas a genuine confusion sits right on top of the runner-up.
     */
    val margin: Float,
    val centreX: Float,
    val centreY: Float,
    val offsetX: Float,       // local refinement relative to the predicted lattice
    val offsetY: Float
)

/** A recognised board plus a confidence measure. */
data class BoardReading(
    val cells: List<CellReading>,
    val geometry: BoardGeometry,
    val redSideToMove: Boolean,
    val confidence: Float,
    val ambiguous: List<CellReading>,
    /**
     * True when the capture shows the board the other way round, i.e. red's back rank is at
     * the top of the screen. Rank 0 always means "top row of the screen"; this flag records
     * how that maps onto the engine's rank numbering.
     */
    val flipped: Boolean = false
) {
    fun pieceAt(file: Int, rank: Int): CellReading? =
        cells.firstOrNull { it.file == file && it.rank == rank }

    val pieceCount: Int get() = cells.count { it.code != null }

    /** Engine rank (0 = black's back rank) -> rank within this capture. */
    fun screenRank(engineRank: Int): Int = if (flipped) 9 - engineRank else engineRank

    /**
     * Build a FEN string from the recognised grid.
     *
     * A FEN lists red's back rank first, which is rank 9 of the engine's numbering. With the
     * normal layout (red at the bottom) that is the bottom row of the screen, so rank 0 is
     * written first; with a flipped board the top row is rank 9 and the order reverses.
     */
    fun toFen(): String {
        val board = (if (flipped) 9 downTo 0 else 0..9).joinToString("/") { r ->
            val sb = StringBuilder()
            var run = 0
            for (f in 0 until 9) {
                val code = cells.firstOrNull { it.file == f && it.rank == r }?.code
                if (code == null) {
                    run++
                } else {
                    if (run > 0) { sb.append(run); run = 0 }
                    sb.append(codeToFen(code))
                }
            }
            if (run > 0) sb.append(run)
            sb.toString()
        }
        return board + (if (redSideToMove) " w" else " b") + " - - 0 1"
    }

    companion object {
        /**
         * Template code -> FEN letter. The template files are named after the game
         * glyphs, so the mapping stays explicit and reviewable.
         */
        fun codeToFen(code: String): Char {
            val base = when (code.substringAfter('_')) {
                "ju" -> 'r'
                "ma" -> 'n'
                "xiang" -> 'b'
                "shi" -> 'a'
                "jiang" -> 'k'
                "pao" -> 'c'
                "bing", "zu" -> 'p'
                else -> 'p'
            }
            return if (code.startsWith("b_")) base else base.uppercaseChar()
        }
    }
}
