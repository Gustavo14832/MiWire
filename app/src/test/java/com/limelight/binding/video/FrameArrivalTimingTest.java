package com.limelight.binding.video;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class FrameArrivalTimingTest {
    @Test
    public void reportsAllStagesForTheSameFramePairEvenWithDifferentClockOrigins() {
        FrameArrivalTiming timing = new FrameArrivalTiming();
        timing.record(1, 1_000, 100_000, 101_000, 1_000_000, -1);
        timing.record(2, 17_667, 116_667, 117_667, 1_040_000, -1);
        timing.record(3, 34_334, 150_000, 151_000, 1_041_000, -1);
        assertEquals(new FrameArrivalTiming.Gap(16_667, 16_667, 16_667, 40_000, 1, 1_000, -1),
                timing.takeLongest());
        assertNull(timing.takeLongest());
    }

    @Test
    public void carriesFrameBaselineAcrossWindowsAndMarksClockDiscontinuity() {
        FrameArrivalTiming timing = new FrameArrivalTiming();
        timing.record(-2, 30_000, 100_000, 101_000, 1_000_000, -1);
        assertNull(timing.takeLongest());
        timing.record(1, 1_000, 150_000, 155_000, 1_060_000, -1);
        assertEquals(new FrameArrivalTiming.Gap(-1, 50_000, 54_000, 60_000, 3, 5_000, -1),
                timing.takeLongest());
    }
}
