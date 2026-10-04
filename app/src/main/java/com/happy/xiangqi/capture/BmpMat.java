package com.happy.xiangqi.capture;

import android.graphics.Bitmap;

import org.opencv.android.Utils;
import org.opencv.core.Mat;

/** Small holder so callers do not need to import OpenCV just to convert a bitmap. */
public final class BmpMat {

    private BmpMat() {
    }

    public static Mat toMat(Bitmap bmp) {
        Mat m = new Mat();
        Utils.bitmapToMat(bmp, m);
        return m;
    }
}
