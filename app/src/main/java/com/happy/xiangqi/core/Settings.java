package com.happy.xiangqi.core;

import android.content.Context;
import android.content.SharedPreferences;

import com.happy.xiangqi.vision.BoardGeometry;

/** User-tunable settings, persisted in SharedPreferences. */
public class Settings {
    private final SharedPreferences sp;

    public Settings(Context ctx) {
        this.sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    /** Analysis budget per tap, in milliseconds. */
    public int getThinkTimeMs() {
        return sp.getInt("think_ms", 1200);
    }

    public void setThinkTimeMs(int v) {
        sp.edit().putInt("think_ms", Math.max(300, Math.min(10000, v))).apply();
    }

    /**
     * Whether red's back rank is at the bottom of the capture. Games played with the board
     * the other way round (for example when the app rotates the position) have to be read
     * with this off, otherwise the FEN comes out as the position mirrored top to bottom.
     */
    public boolean isRedAtBottom() {
        return sp.getBoolean("red_bottom", true);
    }

    public void setRedAtBottom(boolean v) {
        sp.edit().putBoolean("red_bottom", v).apply();
    }

    /** Keep the floating button on screen. */
    public boolean isFloatingButton() {
        return sp.getBoolean("floating", true);
    }

    public void setFloatingButton(boolean v) {
        sp.edit().putBoolean("floating", v).apply();
    }

    public boolean isShowAlternatives() {
        return sp.getBoolean("alternatives", true);
    }

    public void setShowAlternatives(boolean v) {
        sp.edit().putBoolean("alternatives", v).apply();
    }

    /** Keep analysing every time a screenshot is taken, or only when tapped. */
    public boolean isAutoAnalyse() {
        return sp.getBoolean("auto", false);
    }

    public void setAutoAnalyse(boolean v) {
        sp.edit().putBoolean("auto", v).apply();
    }

    public int getEngineThreads() {
        return sp.getInt("threads", 0);
    }

    public void setEngineThreads(int v) {
        sp.edit().putInt("threads", v).apply();
    }

    /** Calibration overrides, stored as fractions; null means use the built-in default. */
    public BoardGeometry getCustomGeometry() {
        if (!sp.contains("geo")) {
            return null;
        }
        return new BoardGeometry(
                sp.getFloat("gx", 0f),
                sp.getFloat("gy", 0f),
                sp.getFloat("gw", 0f),
                sp.getFloat("gh", 0f)
        );
    }

    public void setCustomGeometry(BoardGeometry v) {
        if (v == null) {
            sp.edit().remove("geo").remove("gx").remove("gy").remove("gw").remove("gh").apply();
        } else {
            sp.edit()
                    .putFloat("gx", (float) v.originX)
                    .putFloat("gy", (float) v.originY)
                    .putFloat("gw", (float) v.stepX)
                    .putFloat("gh", (float) v.stepY)
                    .putBoolean("geo", true)
                    .apply();
        }
    }

    public BoardGeometry geometry() {
        BoardGeometry custom = getCustomGeometry();
        return custom != null ? custom : BoardGeometry.DEFAULT;
    }
}
