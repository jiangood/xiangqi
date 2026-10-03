package com.happy.xiangqi.capture

import android.graphics.Bitmap
import android.media.Image
import org.opencv.android.Utils
import org.opencv.core.Mat

/** Image -> Bitmap conversion for MediaProjection frames. */
object BitmapConverter {

    fun toBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val w = image.width
        val h = image.height
        val pixels = IntArray(w * h)
        val buffer = plane.buffer
        buffer.rewind()

        if (pixelStride == 4 && rowStride == w * 4) {
            buffer.asIntBuffer().get(pixels, 0, minOf(w * h, buffer.remaining() / 4))
        } else {
            val row = ByteArray(rowStride)
            for (y in 0 until h) {
                if (!buffer.hasRemaining()) break
                buffer.position(y * rowStride)
                val n = minOf(rowStride, buffer.remaining())
                buffer.get(row, 0, n)
                for (x in 0 until w) {
                    val o = x * pixelStride
                    if (o + 3 >= n) continue
                    val r = row[o].toInt() and 0xFF
                    val g = row[o + 1].toInt() and 0xFF
                    val b = row[o + 2].toInt() and 0xFF
                    val a = row[o + 3].toInt() and 0xFF
                    pixels[y * w + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }
}

/** Small holder so callers do not need to import OpenCV just to convert a bitmap. */
object BmpMat {
    fun toMat(bmp: Bitmap): Mat {
        val m = Mat()
        Utils.bitmapToMat(bmp, m)
        return m
    }
}
