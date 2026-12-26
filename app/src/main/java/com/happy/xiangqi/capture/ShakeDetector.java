package com.happy.xiangqi.capture;

/**
 * Turns raw accelerometer samples (m/s², gravity included) into shake triggers.
 *
 * <p>A single jolt is not enough: walking or tapping the phone produces isolated spikes. A
 * shake is several large sample-to-sample changes close together, followed by a cooldown so one
 * shake only fires once. Pure Java so the JVM tests can exercise it without a device.
 */
public final class ShakeDetector {

    /** Sum of the per-axis changes since the previous sample that counts as one jolt. */
    static final float JOLT_DELTA = 14f;
    /** Disturbances closer together than this are part of the same shake. */
    static final long WINDOW_MS = 800L;
    /** Jolts needed inside one window to fire. */
    static final int JOLTS_REQUIRED = 3;
    /** Minimum gap between two triggers. */
    static final long COOLDOWN_MS = 1500L;

    private boolean haveLast;
    private float lastX;
    private float lastY;
    private float lastZ;
    private int jolts;
    private long windowStart;
    private boolean triggeredBefore;
    private long lastTrigger;

    /** Forget the previous sample and any shake in progress. */
    public void reset() {
        haveLast = false;
        jolts = 0;
        windowStart = 0L;
        triggeredBefore = false;
        lastTrigger = 0L;
    }

    /**
     * Feed one accelerometer sample.
     *
     * @param nowMs monotonic time in milliseconds (e.g. {@code SystemClock.elapsedRealtime()})
     * @return true once per detected shake
     */
    public boolean onSample(float x, float y, float z, long nowMs) {
        if (!haveLast) {
            haveLast = true;
            lastX = x;
            lastY = y;
            lastZ = z;
            return false;
        }
        float delta = Math.abs(x - lastX) + Math.abs(y - lastY) + Math.abs(z - lastZ);
        lastX = x;
        lastY = y;
        lastZ = z;
        if (delta < JOLT_DELTA) {
            return false;
        }
        if (triggeredBefore && nowMs - lastTrigger < COOLDOWN_MS) {
            return false;
        }
        if (jolts == 0 || nowMs - windowStart > WINDOW_MS) {
            jolts = 1;
            windowStart = nowMs;
        } else {
            jolts++;
        }
        if (jolts >= JOLTS_REQUIRED) {
            jolts = 0;
            triggeredBefore = true;
            lastTrigger = nowMs;
            return true;
        }
        return false;
    }
}
