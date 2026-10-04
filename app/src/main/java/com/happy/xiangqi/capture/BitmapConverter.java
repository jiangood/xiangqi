package com.happy.xiangqi.capture;

import android.graphics.Bitmap;
import android.media.Image;

import java.nio.ByteBuffer;

/** Image -&gt; Bitmap conversion for MediaProjection frames. */
public final class BitmapConverter {

    private BitmapConverter() {
    }

    public static Bitmap toBitmap(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int w = image.getWidth();
        int h = image.getHeight();
        int[] pixels = new int[w * h];
        ByteBuffer buffer = plane.getBuffer();
        buffer.rewind();

        // Read every pixel by explicit byte position, including the contiguous case. The
        // plane is RGBA while Bitmap.setPixels expects ARGB, and reading the buffer as ints
        // and passing them through does not convert between the two: the raw little-endian
        // int of an RGBA pixel has red in its low byte, so setPixels stores red and blue
        // swapped. After Utils.bitmapToMat (memory order = RGBA) and BoardRecogniser.toBgra
        // (RGBA2BGRA) that lands the recogniser on a red/blue-mirrored frame, which is the
        // "only a third of the pieces / missing general" failure seen on the floating button.
        // The byte loop below is the only path that cannot get the order wrong.
        byte[] row = new byte[rowStride];
        for (int y = 0; y < h; y++) {
            int start = y * rowStride;
            if (start >= buffer.limit()) {
                break;
            }
            buffer.position(start);
            int n = Math.min(rowStride, buffer.remaining());
            buffer.get(row, 0, n);
            for (int x = 0; x < w; x++) {
                int o = x * pixelStride;
                if (o + 3 >= n) {
                    continue;
                }
                int r = row[o] & 0xFF;
                int g = row[o + 1] & 0xFF;
                int b = row[o + 2] & 0xFF;
                int a = row[o + 3] & 0xFF;
                pixels[y * w + x] = (a << 24) | (r << 16) | (g << 8) | b;
            }
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, w, 0, 0, w, h);
        return bmp;
    }
}
