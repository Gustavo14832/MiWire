package com.limelight.binding.video;

import java.util.Arrays;

/**
 * Rolling window of present-to-present intervals used to measure pacing smoothness via
 * p50/p95/p99 percentiles (from LavArtemis, Lavagnou).
 */
public final class PacingStats {
    public static final int WINDOW_SIZE = 512;

    private final float[] deltasMs = new float[WINDOW_SIZE];
    private int writeIndex;
    private int count;
    private long lastPresentNs;
    private long lastHostPtsUs;

    public static final class Snapshot {
        public float fps;
        public float p50Ms;
        public float p95Ms;
        public float p99Ms;
        public int sampleCount;
        public int longIntervalCount;
        public float maxMs;
        public int over25, over40;
    }

    public synchronized void recordPresent(long presentTimeNs) {
        recordPresent(presentTimeNs, 0L, 0);
    }

    public synchronized void recordPresent(long presentTimeNs, long hostPtsUs, int targetFps) {
        if (presentTimeNs <= lastPresentNs) {
            return;
        }
        boolean hostIdlePause = hostPtsUs > 0L && lastHostPtsUs > 0L && targetFps > 0
                && (hostPtsUs - lastHostPtsUs) > (2_500_000L / targetFps);
        if (!hostIdlePause && lastPresentNs != 0L) {
            long deltaNs = presentTimeNs - lastPresentNs;
            if (deltaNs > 0L) {
                deltasMs[writeIndex] = deltaNs / 1_000_000.0f;
                writeIndex = (writeIndex + 1) % WINDOW_SIZE;
                if (count < WINDOW_SIZE) {
                    count++;
                }
            }
        }
        lastPresentNs = presentTimeNs;
        lastHostPtsUs = hostPtsUs;
    }

    public Snapshot snapshot() {
        return snapshot(Float.POSITIVE_INFINITY);
    }

    public Snapshot snapshot(float longIntervalMs) {
        Snapshot snap = new Snapshot();
        float[] sorted;
        synchronized (this) {
            if (count == 0) {
                return snap;
            }
            sorted = Arrays.copyOf(deltasMs, count);
        }
        // Sorting the snapshot must not hold the lock used on each frame.
        int count = sorted.length;
        snap.sampleCount = count;
        double elapsedMs = 0;
        for (float deltaMs : sorted) {
            elapsedMs += deltaMs;
            if (deltaMs > 25f) snap.over25++;
            if (deltaMs > 40f) snap.over40++;
        }
        snap.fps = (float) (count * 1000.0 / elapsedMs);
        Arrays.sort(sorted);
        // Nearest rank: ceil(n * percentile / 100) - 1, including exact boundaries.
        snap.p50Ms = sorted[(count * 50 - 1) / 100];
        snap.p95Ms = sorted[(count * 95 - 1) / 100];
        snap.p99Ms = sorted[(count * 99 - 1) / 100];
        snap.maxMs = sorted[count - 1];
        for (int i = count - 1; i >= 0 && sorted[i] > longIntervalMs; i--) {
            snap.longIntervalCount++;
        }
        return snap;
    }

    public synchronized void reset() {
        writeIndex = 0;
        count = 0;
        lastPresentNs = 0L;
        lastHostPtsUs = 0L;
    }
}
