package com.happy.xiangqi.engine;

import android.util.Log;

import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.core.Settings;

/**
 * Chooses between the server engine and the bundled one.
 *
 * <p>The server is strictly best-effort: {@link #tryServer} returns {@code null} for every failure
 * (disabled, blank URL, timeout, HTTP error, illegal move), and the caller then runs the local
 * engine exactly as before. That keeps the off-by-default promise that the app works with no
 * network, and it means a server bug can never take away the local recommendation.
 */
public final class EngineRouter {

    private static final String TAG = "EngineRouter";

    private EngineRouter() {
    }

    /**
     * Run the configured server search, or return {@code null} when the server is off/unreachable.
     * This method never throws: an exception here would skip the local engine, which is the one
     * outcome the fallback exists to prevent.
     */
    public static Analysis tryServer(String fen, int depth, int multiPv) {
        Settings settings = Advisor.getSettings();
        if (settings == null || !settings.isServerUsable()) {
            return null;
        }
        try {
            Analysis analysis = ServerEngine.analyse(
                    settings.getServerUrl(), fen, depth, multiPv);
            Log.i(TAG, "server engine answered: "
                    + (analysis.best != null ? analysis.best.uci : "no move")
                    + " depth=" + analysis.depth);
            return analysis;
        } catch (Throwable t) {
            Log.w(TAG, "server engine failed, using the local engine: " + t.getMessage());
            return null;
        }
    }
}
