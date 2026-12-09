package com.limelight.binding.audio;

import org.junit.Test;
import static org.junit.Assert.*;

public class MicrophoneLevelTest {
    @Test public void reusedMeterHandlesFullScaleAndShortReads() {
        MicrophoneCaptureManager.SignalStats stats = new MicrophoneCaptureManager.SignalStats();
        MicrophoneCaptureManager.calculateSignalStats(new short[]{Short.MIN_VALUE, 0}, 2, stats);
        assertEquals(32768, stats.peak);
        assertEquals(32768 / Math.sqrt(2), stats.rms, 1e-6);
        MicrophoneCaptureManager.calculateSignalStats(new short[]{0, 100}, 1, stats);
        assertEquals(0, stats.peak);
        assertEquals(0, stats.rms, 0);
    }
}
