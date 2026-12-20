package com.limelight.binding.video;

import com.limelight.preferences.PreferenceConfiguration;
import org.junit.Test;

import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

public class DirectBoxInputTest {
    @Test public void separateInputIsScopedToDirectBox1080p60() {
        PreferenceConfiguration p = new PreferenceConfiguration();
        p.width = 1920;
        p.height = 1080;
        p.fps = 60;
        p.videoRenderer = PreferenceConfiguration.VideoRendererOption.DIRECT;
        p.framePacing = PreferenceConfiguration.FRAME_PACING_MIBOX_60HZ;
        assertTrue(MediaCodecDecoderRenderer.useSeparateBoxInput(p));
        p.videoRenderer = PreferenceConfiguration.VideoRendererOption.VULKAN;
        assertFalse(MediaCodecDecoderRenderer.useSeparateBoxInput(p));
        p.videoRenderer = PreferenceConfiguration.VideoRendererOption.DIRECT;
        p.fps = 30;
        assertFalse(MediaCodecDecoderRenderer.useSeparateBoxInput(p));
        p.fps = 60;
        p.warpFactor = 2;
        assertFalse(MediaCodecDecoderRenderer.useSeparateBoxInput(p));
        p.warpFactor = 1;
        p.framePacing = PreferenceConfiguration.FRAME_PACING_BALANCED;
        assertFalse(MediaCodecDecoderRenderer.useSeparateBoxInput(p));
    }

    @Test public void busyOrStoppedHudNeverQueuesOrRunsWorkOnTheSubmitter() {
        ThreadPoolExecutor worker = MediaCodecDecoderRenderer.newOverlayWorker();
        AtomicBoolean ran = new AtomicBoolean();
        try {
            assertEquals(0, worker.getQueue().remainingCapacity());
            assertEquals(1, worker.getMaximumPoolSize());
            worker.getRejectedExecutionHandler().rejectedExecution(() -> ran.set(true), worker);
        } finally {
            worker.shutdownNow();
        }
        worker.execute(() -> ran.set(true));
        assertFalse(ran.get());
    }

    @Test public void surfaceRateCountsOnlyRealIntervalsIncludingSkippedRefreshes() {
        PacingStats stats = new PacingStats();
        long t = 1_000_000_000L;
        stats.recordPresent(t);
        for (int i = 1; i <= 60; i++) {
            if (i % 15 != 0) stats.recordPresent(t + i * 16_666_667L);
        }
        stats.recordPresent(t + 61 * 16_666_667L);
        PacingStats.Snapshot result = stats.snapshot(25f);
        assertEquals(57, result.sampleCount);
        assertEquals(56.066f, result.fps, 0.001f);
        assertEquals(4, result.longIntervalCount);
        assertEquals(16.667f, result.p50Ms, 0.001f);
        assertEquals(33.333f, result.p95Ms, 0.001f);
        assertEquals(33.333f, result.p99Ms, 0.001f);
        stats.reset();
        assertEquals(0f, stats.snapshot().fps, 0f);
        for (int i = 0; i <= 600; i++) stats.recordPresent(t + i * 16_666_667L);
        result = stats.snapshot(25f);
        assertEquals(PacingStats.WINDOW_SIZE, result.sampleCount);
        assertEquals(60f, result.fps, 0.001f);
        assertEquals(16.667f, result.p99Ms, 0.001f);
    }
}
