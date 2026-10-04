package com.happy.xiangqi.core;

import android.content.Context;

import com.happy.xiangqi.engine.Analysis;
import com.happy.xiangqi.vision.BoardReading;

/** Process-wide singletons shared by the activity, the service and the overlays. */
public final class Advisor {

    private static volatile Settings settings;
    private static volatile BoardReading lastReading;
    private static volatile Analysis lastAnalysis;

    private Advisor() {
    }

    public static synchronized void init(Context context) {
        if (settings == null) {
            settings = new Settings(context.getApplicationContext());
        }
    }

    public static Settings getSettings() {
        return settings;
    }

    public static BoardReading getLastReading() {
        return lastReading;
    }

    public static Analysis getLastAnalysis() {
        return lastAnalysis;
    }

    public static void publishReading(BoardReading r) {
        lastReading = r;
    }

    public static void publishAnalysis(Analysis a) {
        lastAnalysis = a;
    }
}
