package com.happy.xiangqi.engine;

import android.util.Log;

import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.core.Settings;

/**
 * Chooses between the server engine and the bundled one.
 *
 * <p>The server is opt-in: {@link #tryServer} returns {@code null} only when it is switched off or
 * has no address, and the caller then runs the local engine. Once the user has selected the
 * server, a failure is <em>not</em> swallowed — it propagates so the caller can say the server is
 * unavailable. Silently answering with the local engine would hide a broken server and make the
 * depth/strength settings lie.
 */
public final class EngineRouter {

    private static final String TAG = "EngineRouter";

    private EngineRouter() {
    }

    /**
     * Run the configured server search, or return {@code null} when the server is off/unconfigured.
     *
     * @throws IllegalStateException when the server is selected but the request fails; callers
     *                               must report it instead of falling back to the local engine
     */
    public static Analysis tryServer(String fen, int depth, int multiPv) {
        Settings settings = Advisor.getSettings();
        if (settings == null || !settings.isServerUsable()) {
            return null;
        }
        try {
            Analysis analysis = ServerEngine.analyse(
                    settings.getServerUrl(), fen, depth, multiPv, settings.getServerThreads());
            Log.i(TAG, "server engine answered: "
                    + (analysis.best != null ? analysis.best.uci : "no move")
                    + " depth=" + analysis.depth);
            return analysis;
        } catch (RuntimeException e) {
            Log.w(TAG, "server engine failed, not falling back to the local engine: "
                    + e.getMessage());
            throw e;
        }
    }

    /**
     * Wake the optional server engine in the background so the first 支招 does not pay the
     * cold start. Off/unconfigured servers are skipped, and every failure is only logged: the
     * real search still reports it, and the bundled engine is unaffected.
     */
    public static void warmUpInBackground() {
        Settings settings = Advisor.getSettings();
        if (settings == null || !settings.isServerUsable()) {
            return;
        }
        final String endpoint = settings.getServerUrl();
        final int threads = settings.getServerThreads();
        Thread thread = new Thread(() -> {
            try {
                long started = System.currentTimeMillis();
                ServerEngine.warmUp(endpoint, threads);
                Log.i(TAG, "server engine pre-warmed in "
                        + (System.currentTimeMillis() - started) + " ms");
            } catch (RuntimeException e) {
                Log.i(TAG, "server engine warm-up skipped: " + e.getMessage());
            }
        }, "server-warmup");
        thread.setDaemon(true);
        thread.start();
    }
}
