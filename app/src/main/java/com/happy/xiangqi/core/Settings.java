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

    /** Keep the floating button on screen. */
    public boolean isFloatingButton() {
        return sp.getBoolean("floating", true);
    }

    public void setFloatingButton(boolean v) {
        sp.edit().putBoolean("floating", v).apply();
    }

    /** True once the floating button has been dragged, so its spot can be restored next time. */
    public boolean hasFloatingPosition() {
        return sp.contains("float_x") && sp.contains("float_y");
    }

    /** Top-left of the floating button, in absolute pixels, as last dragged. */
    public int getFloatingX() {
        return sp.getInt("float_x", 0);
    }

    public int getFloatingY() {
        return sp.getInt("float_y", 0);
    }

    public void setFloatingPosition(int x, int y) {
        sp.edit().putInt("float_x", x).putInt("float_y", y).apply();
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
