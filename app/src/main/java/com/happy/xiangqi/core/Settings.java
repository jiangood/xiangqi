package com.happy.xiangqi.core;

import android.content.Context;
import android.content.SharedPreferences;

import com.happy.xiangqi.vision.BoardGeometry;

/** User-tunable settings, persisted in SharedPreferences. */
public class Settings {

    /** Default search depth when the user has not chosen one. */
    public static final int DEFAULT_SEARCH_DEPTH = 16;
    /** Bounds offered by the UI; {@link #getSearchDepth()} also clamps to them. */
    public static final int MIN_SEARCH_DEPTH = 10;
    /**
     * On a phone depth 20 already takes seconds, and each extra ply can double or triple that.
     * The default stays 16 so users do not accidentally pick a depth that never returns.
     */
    public static final int MAX_SEARCH_DEPTH = 30;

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

    /** Fixed-depth search budget. Higher is stronger and slower. */
    public int getSearchDepth() {
        return clampDepth(sp.getInt("depth", DEFAULT_SEARCH_DEPTH));
    }

    public void setSearchDepth(int v) {
        sp.edit().putInt("depth", clampDepth(v)).apply();
    }

    private static int clampDepth(int v) {
        return Math.max(MIN_SEARCH_DEPTH, Math.min(MAX_SEARCH_DEPTH, v));
    }

    /** Engine threads; 0 means "pick automatically from the core count". */
    public int getEngineThreads() {
        return sp.getInt("threads", 0);
    }

    public void setEngineThreads(int v) {
        sp.edit().putInt("threads", v).apply();
    }

    /** Whether the floating caption appends the recognised FEN. Default off. */
    public boolean isShowFen() {
        // Renamed from "show_fen" when the default changed from on to off, so an install that
        // never touched the switch does not keep showing the FEN after the upgrade.
        return sp.getBoolean("show_fen_v2", false);
    }

    public void setShowFen(boolean v) {
        sp.edit().putBoolean("show_fen_v2", v).apply();
    }

    /** Whether a capture should also draw the recognised pieces on screen. Default off. */
    public boolean isShowRecognition() {
        return sp.getBoolean("show_recognition", false);
    }

    public void setShowRecognition(boolean v) {
        sp.edit().putBoolean("show_recognition", v).apply();
    }

    /** Whether opening the app should immediately ask for capture and show the overlay. */
    public boolean isAutoStart() {
        return sp.getBoolean("auto_start", true);
    }

    public void setAutoStart(boolean v) {
        sp.edit().putBoolean("auto_start", v).apply();
    }

    /** Whether shaking the phone triggers a capture. Default off. */
    public boolean isShakeTrigger() {
        return sp.getBoolean("shake_trigger", false);
    }

    public void setShakeTrigger(boolean v) {
        sp.edit().putBoolean("shake_trigger", v).apply();
    }

    /**
     * Whether the screen is checked periodically and a capture is triggered only when a valid
     * board is detected and its position differs from the last one seen. Default off.
     */
    public boolean isAutoCapture() {
        // Renamed from the short-lived "timed_capture" option when it gained change detection,
        // so an install that already enabled it keeps it on.
        if (sp.contains("auto_capture")) {
            return sp.getBoolean("auto_capture", false);
        }
        return sp.getBoolean("timed_capture", false);
    }

    public void setAutoCapture(boolean v) {
        sp.edit().putBoolean("auto_capture", v).apply();
    }

    /**
     * Epoch millis of the last successful "is there a new release?" check; 0 means never. The
     * startup check runs at most once a day, and only a successful check moves this forward.
     */
    public long getLastUpdateCheck() {
        return sp.getLong("update_checked_at", 0L);
    }

    public void setLastUpdateCheck(long v) {
        sp.edit().putLong("update_checked_at", v).apply();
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
