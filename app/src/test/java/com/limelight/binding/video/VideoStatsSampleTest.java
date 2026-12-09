package com.limelight.binding.video;

import org.junit.Test;
import static org.junit.Assert.*;

public class VideoStatsSampleTest {
    @Test public void emptyWindowsAndLongSessionTotalsRemainValid() {
        VideoStats stats = new VideoStats();
        assertEquals(0f, stats.framePercentage(0), 0f);
        stats.totalFrames = 200;
        assertEquals(1.5f, stats.framePercentage(3), 0f);
        stats.totalHostProcessingLatency = Integer.MAX_VALUE;
        VideoStats next = new VideoStats();
        next.totalHostProcessingLatency = 17;
        stats.add(next);
        assertEquals((long) Integer.MAX_VALUE + 17, stats.totalHostProcessingLatency);
    }
    @Test public void fpsUsesTheSharedWindowBoundary() {
        VideoStats window = new VideoStats();
        window.measurementStartTimestamp = 25_000;
        window.totalFrames = window.totalFramesReceived = 120;
        window.totalFramesRendered = 118;
        VideoStatsFps fps = window.getFps(27_000);
        assertEquals(60f, fps.receivedFps, 0f);
        assertEquals(59f, fps.renderedFps, 0f);
        assertEquals(0f, window.getFps(25_000).renderedFps, 0f);
    }

    @Test public void unmeasuredFramesDoNotLowerTheMediaCodecMean() {
        VideoStats window = new VideoStats();
        window.totalFramesReceived = 10;
        window.decoderSamples = 6;
        window.decoderTimeMs = 60;
        window.decoderPeakNs = 12_000_000;
        window.minHostProcessingLatency = 40;
        VideoStats total = new VideoStats();
        total.copy(window);
        window.decoderPeakNs = 11_000_000;
        total.add(window);
        window.clear();
        assertEquals(0, window.decoderPeakNs);
        assertEquals(12_000_000, total.decoderPeakNs);
        total.add(window);
        assertEquals(10f, total.averageDecodeMs(false), 0f);
        assertEquals(6f, total.averageDecodeMs(true), 0f);
        assertEquals(40, total.minHostProcessingLatency);
        assertEquals(0f, window.averageDecodeMs(false), 0f);
    }
}
