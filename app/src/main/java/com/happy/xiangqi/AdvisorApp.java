package com.happy.xiangqi;

import android.app.Application;
import android.util.Log;

import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.engine.EngineRouter;

import org.opencv.android.OpenCVLoader;

/**
 * Process-wide initialisation.
 *
 * <p>OpenCV is loaded here and nowhere else, because every path that reads a board goes through
 * it: the share activity, the calibration screen, and the floating-button capture service.
 * The service has no Activity of its own to load it from, so when the two screens each did
 * their own {@code initLocal()} a cold start straight to the floating button reached
 * {@code Mat} with no native library behind it and died with
 * {@code UnsatisfiedLinkError: No implementation found for ... n_Mat()}. The overlay renders
 * that as a bare "no impl", which is what a user sees.
 *
 * <p>{@code Advisor.init} lives here for the same reason: it is a process-wide singleton, not
 * per-screen state.
 */
public class AdvisorApp extends Application {

    private static final String TAG = "AdvisorApp";

    private static volatile AdvisorApp instance;

    public static AdvisorApp getInstance() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;

        // Synchronous, idempotent and cheap after the first call. If it fails there is no
        // useful fallback: recognition and the engine both need it, so say so loudly rather
        // than let every later Mat throw.
        if (!OpenCVLoader.initLocal()) {
            Log.e(TAG, "OpenCV native library failed to load; board recognition cannot work");
        }

        Advisor.init(this);
        // Best-effort: wake the optional server engine so the first 支招 does not wait for the
        // NNUE to load. Does nothing when the server switch is off, and logs (never throws)
        // when the server is unreachable.
        EngineRouter.warmUpInBackground();
    }
}
