package com.happy.xiangqi.vision

/**
 * Supplies the piece templates to [BoardRecogniser].
 *
 * Kept separate so the recognition algorithm stays free of Android and can be run
 * against the real templates on a plain JVM.
 */
interface TemplateSource {

    /** Piece code (e.g. `r_ju`) -> template file names, in manifest order. */
    fun manifest(): Map<String, List<String>>

    /** Raw PNG bytes for one template file name. */
    fun read(name: String): ByteArray
}
