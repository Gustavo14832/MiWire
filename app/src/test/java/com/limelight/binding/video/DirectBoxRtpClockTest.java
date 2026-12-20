package com.limelight.binding.video;

import org.junit.Test;
import static org.junit.Assert.*;

public class DirectBoxRtpClockTest {
    private static long raw(long tick) {
        return (tick & 0xffffffffL) * 1000L / 90;
    }

    @Test public void sixtyFpsSurvivesWrapAndRepeatedNalTimestamps() {
        BoxRtpClock clock = new BoxRtpClock();
        long start = (1L << 32) - 1_500L * 1800 - 7;
        long last = clock.extend(raw(start));
        for (int i = 1; i <= 3600; i++) {
            long timestamp = raw(start + 1500L * i);
            long now = clock.extend(timestamp);
            assertEquals(16_666.667, (double) (now - last), 1.1);
            assertEquals(now, clock.extend(timestamp));
            last = now;
        }
        assertEquals(60_000_000L, last - raw(start), 1.0);
    }

    @Test public void backstepAndLatePacketDoNotAddEpochs() {
        BoxRtpClock clock = new BoxRtpClock();
        assertEquals(10_000_000, clock.extend(10_000_000));
        assertEquals(9_999_999, clock.extend(9_999_999));
        long before = clock.extend(raw(-1500L));
        long after = clock.extend(0);
        assertEquals(16_667, after - before, 1.0);
        assertEquals(before, clock.extend(raw(-1500L)));
        assertEquals(16_667, clock.extend(raw(1500L)) - after, 1.0);
    }
}
