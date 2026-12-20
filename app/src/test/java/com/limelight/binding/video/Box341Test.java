package com.limelight.binding.video;

import org.junit.Test;
import static org.junit.Assert.*;

public class Box341Test {
    @Test public void sameFrameDurationsAreIndependentOfInterFrameGaps() {
        FrameArrivalTiming t = new FrameArrivalTiming();
        t.record(9, 1, 100000, 103000, 8000000, 104000);
        t.record(10, 16668, 140000, 148000, 8046000, 150000);
        t.record(11, 33335, 155000, 165000, 8062000, 166000);
        assertEquals(new FrameArrivalTiming.Gap(16667, 40000, 45000, 46000, 1, 8000, 2000),
                t.takeLongest());
        assertNull(t.takeLongest());
    }

    @Test public void handoffSpikeWithoutNetworkSpike() {
        FrameArrivalTiming t = new FrameArrivalTiming();
        t.record(101, 1, 100000, 103000, 8000000, 104000);
        t.record(102, 16668, 116667, 119667, 8040000, 144000);
        assertEquals(new FrameArrivalTiming.Gap(16667, 16667, 16667, 40000, 1, 3000, 24333),
                t.takeLongest());
    }

    @Test public void exportPreservesZeroAndLeavesUnavailableTimesBlank() {
        BoxTrace trace = new BoxTrace();
        trace.receive(1, 0, 100, 100, 85000000000L, 100);
        trace.receive(2, 16667, 30100, 38500, 85040000000L, 38821);
        trace.receive(3, 33334, 40100, 40000, 85042000000L, -1);
        String[] rows = trace.csv().split("\n");
        assertTrue(rows[0].contains(",assembly_duration_us,handoff_duration_us,"));
        assertTrue(rows[1].endsWith(",0,0,,,,,"));
        assertTrue(rows[2].endsWith(",8400,321,,,,,"));
        assertEquals("", rows[3].split(",", -1)[13]);
        assertEquals("", rows[3].split(",", -1)[14]);
    }
}
