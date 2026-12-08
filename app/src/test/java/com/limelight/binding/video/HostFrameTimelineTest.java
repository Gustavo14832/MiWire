package com.limelight.binding.video;

import com.limelight.preferences.PreferenceConfiguration;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class HostFrameTimelineTest {
    private static final long MS = 1_000_000L;

    @Test
    public void ignoresBothSlowSamplesWhenWarmupEnds() {
        HostFrameTimeline timeline = new HostFrameTimeline(60,
                PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        long target = 0;
        for (int i = 0; i < 8; i++) {
            long pts = (i + 1) * 160 * MS;
            long transit = i == 0 ? 50 * MS : i == 1 ? 40 * MS : 10 * MS;
            target = timeline.onFrameDecoded(pts, pts + transit) - pts;
        }
        assertEquals(10 * MS + 16_666_666L, target);
    }

    private static double recoverySeconds(int fps, boolean box) {
        HostFrameTimeline timeline = new HostFrameTimeline(60,
                PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, box);
        long previousArrival = 0;
        for (int i = 0; i < 15 * fps; i++) {
            long pts = i * 1_000_000_000L / fps;
            long transit = i >= 3 * fps && i < 4 * fps ? 50 * MS : 10 * MS;
            long arrival = Math.max(previousArrival + 100_000L, pts + transit);
            previousArrival = arrival;
            long target = timeline.onFrameDecoded(pts, arrival);
            if (i >= 4 * fps && target - pts - 16_666_666L <= 15 * MS) {
                return (double) i / fps - 4;
            }
        }
        throw new AssertionError("scheduler did not settle");
    }

    @Test
    public void sparseDesktopRecoversInElapsedTimeAndSixtyFpsKeepsItsResponse() {
        assertTrue(recoverySeconds(13, false) - recoverySeconds(13, true) > 3.5);
        assertTrue(recoverySeconds(25, false) - recoverySeconds(25, true) > 1);
        assertEquals(recoverySeconds(60, false), recoverySeconds(60, true), 0.05);
    }
}
