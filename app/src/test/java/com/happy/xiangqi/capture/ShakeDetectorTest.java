package com.happy.xiangqi.capture;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The shake trigger must fire on a real shake and ignore ordinary handling of the phone. */
public class ShakeDetectorTest {

    @Test
    public void aStillPhoneNeverTriggers() {
        ShakeDetector detector = new ShakeDetector();
        for (int i = 0; i < 200; i++) {
            assertFalse(detector.onSample(0f, 0f, 9.8f, i * 20L));
        }
    }

    @Test
    public void gentleHandlingDoesNotTrigger() {
        ShakeDetector detector = new ShakeDetector();
        long t = 0;
        for (int i = 0; i < 100; i++) {
            float tilt = (i % 2 == 0) ? 0f : 2f;
            assertFalse(detector.onSample(tilt, 0f, 9.8f, t));
            t += 20L;
        }
    }

    @Test
    public void aShortShakeTriggersOnceAndThenCoolsDown() {
        ShakeDetector detector = new ShakeDetector();
        long t = 0;
        assertFalse(detector.onSample(0f, 0f, 9.8f, t));
        int triggers = 0;
        // Sustained shaking for several seconds at 50 Hz.
        for (int i = 0; i < 200; i++) {
            t += 20L;
            float x = (i % 2 == 0) ? 25f : -25f;
            if (detector.onSample(x, 0f, 9.8f, t)) {
                triggers++;
            }
        }
        assertTrue("a sustained shake should fire", triggers >= 1);
        // One fire per 1.5 s cooldown at most (4 s of shaking cannot produce 5 fires).
        assertTrue("cooldown should stop repeats: " + triggers, triggers <= 3);
    }

    @Test
    public void isolatedJoltsDoNotTrigger() {
        ShakeDetector detector = new ShakeDetector();
        long t = 0;
        assertFalse(detector.onSample(0f, 0f, 9.8f, t));
        for (int i = 1; i <= 10; i++) {
            t = i * 1000L;  // one jolt per second, each outside the shake window
            assertFalse(detector.onSample(20f, 0f, 9.8f, t));
            t += 20L;
            assertFalse(detector.onSample(0f, 0f, 9.8f, t));
        }
    }

    @Test
    public void resetForgetsPreviousSample() {
        ShakeDetector detector = new ShakeDetector();
        assertFalse(detector.onSample(0f, 0f, 9.8f, 0L));
        detector.reset();
        // The first sample after reset only establishes a baseline, never a jolt.
        assertFalse(detector.onSample(100f, 100f, 100f, 20L));
    }
}
