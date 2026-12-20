package com.limelight.binding.video;

import com.limelight.preferences.PreferenceConfiguration;

import java.util.Arrays;

/**
 * Schedules frames for the direct (MediaCodec to SurfaceView) renderer in the "sync to host
 * frame timing" pacing mode. The Vulkan renderer does the same natively, with vsync phase
 * locking on top (see jni/vulkan/frame_pacer.h).
 *
 * Sunshine captures each frame as soon as the host desktop presents it and stamps it with
 * that present time, so the spacing of frame timestamps is the host display's real cadence.
 * The time from a frame's timestamp to its decode here (transit) is only encode, network and
 * decode delay. Scheduling each frame at timestamp + offset, where the offset covers nearly
 * every observed transit time, recreates the host's cadence with a constant delay. When the
 * host display runs slightly fast, the surplus frames get dropped one at a time instead of
 * building up a queue.
 */
class HostFrameTimeline {
    private static final long MAX_PTS_BACKSTEP_NS = 100_000_000L;
    private static final long MAX_PTS_GAP_NS = 5_000_000_000L;
    private static final int CAPACITY = 1024;
    private static final long MIBOX_MAX_JITTER_MARGIN_NS = 10_000_000L;
    private static final long MIBOX_MAX_PHASE_CORRECTION_NS = 4_000_000L;
    private static final long DISPLAY_SUBMISSION_MARGIN_NS = 1_000_000L;

    static final class DisplayTiming {
        long presentNs;
        long deadlineNs;

        DisplayTiming(long presentNs, long deadlineNs) {
            this.presentNs = presentNs;
            this.deadlineNs = deadlineNs;
        }
    }

    // The Choreographer thread owns the published pair. Only the decoder output
    // thread reads and reuses snapshot, synchronously, until its next read().
    static final class DisplayClock {
        private final DisplayTiming snapshot = new DisplayTiming(0, 0);
        private long presentNs, deadlineNs;

        synchronized void publish(long present, long deadline) {
            presentNs = present;
            deadlineNs = deadline;
        }

        synchronized void reset() { presentNs = deadlineNs = 0; }

        synchronized DisplayTiming read() {
            if (presentNs == 0) return null;
            snapshot.presentNs = presentNs;
            snapshot.deadlineNs = deadlineNs;
            return snapshot;
        }
    }

    // Ring buffer of recent samples
    private final long[] arrivalNs = new long[CAPACITY];
    private final long[] transitNs = new long[CAPACITY];
    // Same live samples in ascending order, for the minimum and the selected percentile.
    private final long[] sortedTransitNs = new long[CAPACITY];
    private int head;
    private int count;

    private final boolean miBoxRecovery;
    private long previousArrivalNs;
    private int catchUpRemaining;
    private long offsetNs;
    private long lastPtsNs;
    private long lastRenderTimestampNs;
    private long lastDisplaySlotNs;
    private long lastCadenceRecoveryNs;

    // The start of a stream, when its first frames arrive late (the first keyframe is large):
    // the buffer covers less of the transit times then, so those don't set it
    private static final long WARMUP_NS = 1_000_000_000L;
    private static final double WARMUP_COVERAGE = 0.9;
    private long startNs;
    private boolean warmedUp;
    private final long presentLatencyNs;
    void reset() {
        head = count = 0;
        previousArrivalNs = offsetNs = lastPtsNs = 0L;
        rejectedRelease();
    }

    void rejectedRelease() {
        catchUpRemaining = 0;
        lastDisplaySlotNs = 0;
        lastCadenceRecoveryNs = 0;
        lastRenderTimestampNs = 0;
    }

    // How much of the transit time variation to buffer for (see jni/vulkan/frame_pacer.cpp,
    // which these presets match)
    private final long windowNs;
    private final double coverage;
    private final long decayDivisor;

    /**
     * @param displayRefreshHz current display refresh rate. SurfaceFlinger shows a buffer at
     *                         the first vsync whose expected present time is at or after the
     *                         buffer's timestamp, which is about a frame after we release it,
     *                         so targets are pushed out by one refresh period.
     */
    HostFrameTimeline(float displayRefreshHz, int jitterBuffer, boolean miBoxRecovery) {
        this.miBoxRecovery = miBoxRecovery;
        presentLatencyNs = displayRefreshHz > 1 ? (long) (1e9 / displayRefreshHz) : 16_666_667L;

        switch (jitterBuffer) {
            case PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY:
                windowNs = 2_000_000_000L;
                coverage = 0.98;
                decayDivisor = 32;
                break;
            case PreferenceConfiguration.JITTER_BUFFER_LOWEST_LATENCY:
                windowNs = 2_000_000_000L;
                coverage = 0.90;
                decayDivisor = 32;
                break;
            case PreferenceConfiguration.JITTER_BUFFER_SMOOTH:
                windowNs = 30_000_000_000L;
                coverage = 0.999;
                decayDivisor = 4096;
                break;
            case PreferenceConfiguration.JITTER_BUFFER_BALANCED:
            default:
                windowNs = 10_000_000_000L;
                coverage = 0.99;
                decayDivisor = 512;
                break;
        }
    }

    /**
     * Records a decoded frame and returns the System.nanoTime() at which it should be shown,
     * for MediaCodec.releaseOutputBuffer(index, renderTimestampNs).
     */
    long onFrameDecoded(long hostPtsNs, long nowNs) {
        return onFrameDecoded(hostPtsNs, nowNs, 0L);
    }

    long onFrameDecoded(long hostPtsNs, long nowNs, long cadencePeriodNs) {
        return onFrameDecoded(hostPtsNs, nowNs, cadencePeriodNs, null);
    }

    long onFrameDecoded(long hostPtsNs, long nowNs, long cadencePeriodNs, DisplayTiming displayTiming) {
        return onFrameDecoded(hostPtsNs, nowNs, cadencePeriodNs, displayTiming, false);
    }

    long onFrameDecoded(long hostPtsNs, long nowNs, long cadencePeriodNs, DisplayTiming displayTiming,
                        boolean groupCatchUp) {
        long ptsIntervalNs = hostPtsNs - lastPtsNs;
        // A 1 us step is the decoder's monotonic clamp on duplicate/backward
        // timestamps. When pictures still arrive one refresh apart, the old
        // transit window would schedule the new picture one refresh too early.
        // Re-anchor only on that sentinel, never on an actual burst or stall.
        if (groupCatchUp && miBoxRecovery && count > 0 && ptsIntervalNs == 1_000L &&
                cadencePeriodNs >= 16_000_000L && cadencePeriodNs <= 17_000_000L &&
                Math.abs((nowNs - previousArrivalNs) - cadencePeriodNs) <= cadencePeriodNs / 4) {
            count = 0;
        }
        if (count > 0 && (hostPtsNs < lastPtsNs - MAX_PTS_BACKSTEP_NS || hostPtsNs > lastPtsNs + MAX_PTS_GAP_NS)) {
            // The stream restarted
            count = 0;
        }
        lastPtsNs = hostPtsNs;

        long cutoffNs = nowNs - windowNs;
        // A long idle period expires the whole window. Skip removing its entries individually.
        if (count > 0 && arrivalNs[(head + count - 1) % CAPACITY] < cutoffNs) {
            count = 0;
        }
        boolean first = count == 0;
        if (first) {
            rejectedRelease();
            startNs = nowNs;
            warmedUp = false;
        }
        boolean warmingUp = nowNs - startNs < WARMUP_NS;
        while (count > 0 && (count == CAPACITY || arrivalNs[head] < cutoffNs)) {
            int removed = Arrays.binarySearch(sortedTransitNs, 0, count, transitNs[head]);
            System.arraycopy(sortedTransitNs, removed + 1, sortedTransitNs, removed, count - removed - 1);
            head = (head + 1) % CAPACITY;
            count--;
        }
        long transit = nowNs - hostPtsNs;
        // Keep the first late sample. The decoder draining that same backlog can
        // otherwise turn one pause into several independent percentile outliers.
        // Only the estimator skips samples. Every frame still gets a timestamp.
        long elapsed = nowNs - previousArrivalNs;
        boolean regular = groupCatchUp && miBoxRecovery && !warmingUp && count >= 8 &&
                cadencePeriodNs >= 16_000_000L && cadencePeriodNs <= 17_000_000L &&
                ptsIntervalNs >= 12_000_000L && ptsIntervalNs <= 21_000_000L;
        if (regular && catchUpRemaining > 0 && elapsed >= 0 && elapsed < cadencePeriodNs / 2 &&
                transit > offsetNs + cadencePeriodNs / 4) {
            catchUpRemaining--;
        } else {
            catchUpRemaining = regular && elapsed >= 2 * cadencePeriodNs &&
                    elapsed <= 8 * cadencePeriodNs ? 4 : 0;
            int tail = (head + count) % CAPACITY;
            arrivalNs[tail] = nowNs;
            transitNs[tail] = transit;
            int found = Arrays.binarySearch(sortedTransitNs, 0, count, transit);
            int insert = found >= 0 ? found : -(found + 1);
            System.arraycopy(sortedTransitNs, insert, sortedTransitNs, insert + 1, count - insert);
            sortedTransitNs[insert] = transit;
            count++;
        }
        // Once there are enough samples for a percentile, leave out at least the two slowest:
        // with few samples, the percentile is otherwise just the slowest frame
        int index = count - 1;
        if (count >= 8) {
            double effectiveCoverage = Math.min(coverage, 1.0 - 2.0 / count);
            if (warmingUp) {
                effectiveCoverage = Math.min(effectiveCoverage, WARMUP_COVERAGE);
            }
            index = Math.min(count - 3, (int) Math.ceil(effectiveCoverage * (count - 1)));
        }
        long target = sortedTransitNs[index];

        // Take more delay right away when frames start arriving later, and give it back slowly
        if (first || target > offsetNs) {
            offsetNs = target;
        }
        else if (!warmingUp && !warmedUp) {
            // End of the warm-up: straight to what the stream has shown since
            offsetNs = target;
        }
        else if (miBoxRecovery && offsetNs > target) {
            // Retain 31/32 of the excess per 60 Hz interval, also on sparse desktops.
            double intervals = Math.max(0L, nowNs - previousArrivalNs) * 60e-9;
            offsetNs = target + Math.round((offsetNs - target) * Math.pow(31.0 / 32.0, intervals));
        }
        else {
            offsetNs -= (offsetNs - target) / decayDivisor;
        }
        if (miBoxRecovery) {
            // The fastest transit in this window includes the clock offset between devices.
            // Bound only the extra jitter margin, including any excess left over from a burst.
            offsetNs = Math.min(offsetNs, sortedTransitNs[0] + MIBOX_MAX_JITTER_MARGIN_NS);
        }
        previousArrivalNs = nowNs;
        if (!warmingUp) {
            warmedUp = true;
        }

        long renderTimestampNs = hostPtsNs + offsetNs + presentLatencyNs;
        long expectedPresentNs = displayTiming == null ? 0L : displayTiming.presentNs;
        if (miBoxRecovery && cadencePeriodNs > 0 && expectedPresentNs > 0 &&
                expectedPresentNs - nowNs <= 4 * cadencePeriodNs &&
                nowNs - expectedPresentNs <= 2 * cadencePeriodNs) {
            long slotNs = nextDisplaySlot(renderTimestampNs, expectedPresentNs, cadencePeriodNs);
            long deadlineLeadNs = expectedPresentNs - displayTiming.deadlineNs;
            boolean validDeadline = displayTiming.deadlineNs > 0 && deadlineLeadNs > 0 &&
                    deadlineLeadNs <= cadencePeriodNs;
            // Allow greater source variance only with a fresh, short compositor lead.
            // Longer leads leave too little time for a safe phase adjustment.
            // A stable 60.00/59.94 mismatch is clock drift. Leave it to the normal
            // scheduler instead of gradually pushing frames into later slots.
            boolean correctJitter = validDeadline && deadlineLeadNs <= cadencePeriodNs / 2 &&
                    Math.abs(ptsIntervalNs - cadencePeriodNs) > cadencePeriodNs / 16;
            long toleranceNs = correctJitter ? cadencePeriodNs * 3 / 4 : cadencePeriodNs / 2;
            if (!first && !warmingUp && lastDisplaySlotNs != 0L &&
                    Math.abs(ptsIntervalNs - cadencePeriodNs) < toleranceNs) {
                // Project the last slot onto the current phase. The expected presentation
                // time moves as Android delivers fresh VSYNC callbacks.
                long nextSlotNs = nextDisplaySlot(lastDisplaySlotNs + cadencePeriodNs / 2,
                        expectedPresentNs, cadencePeriodNs);
                long candidateNs = nextSlotNs - cadencePeriodNs / 8;
                long latestNs = hostPtsNs + sortedTransitNs[0] + MIBOX_MAX_JITTER_MARGIN_NS + presentLatencyNs;
                // Two timestamps can fall just inside the same refresh. Aim inside the
                // following slot without waiting all the way to its far edge. Require
                // clearance from the boundary and keep the original latency limits.
                // Let the phase settle for 250 ms after warmup. Then an early frame
                // can avoid the first collision without waiting for a missed slot.
                boolean correctingCollision = nextSlotNs == slotNs + cadencePeriodNs && validDeadline &&
                        ((correctJitter && nowNs - startNs >= WARMUP_NS + 250_000_000L) ||
                        (lastCadenceRecoveryNs != 0 && nowNs - lastCadenceRecoveryNs < windowNs));
                if (correctingCollision) {
                    long boundedNs = Math.min(latestNs, renderTimestampNs + cadencePeriodNs / 2);
                    if (boundedNs >= slotNs + DISPLAY_SUBMISSION_MARGIN_NS) {
                        candidateNs = Math.min(candidateNs, boundedNs);
                    }
                }
                boolean canRecoverSlot = Math.abs(candidateNs - renderTimestampNs) <= cadencePeriodNs / 2 &&
                        candidateNs - nowNs >= cadencePeriodNs / 2;
                if (!canRecoverSlot && nextSlotNs == slotNs - cadencePeriodNs && validDeadline) {
                    // The timeline gives the app deadline for its preferred slot. Translate
                    // that deadline to the target slot and leave time to hand off the buffer.
                    long displayDeadlineNs = nextSlotNs - deadlineLeadNs - DISPLAY_SUBMISSION_MARGIN_NS;
                    // Only move earlier when the current frame fits and the observed transit
                    // budget still leaves room for the following frames to keep that phase.
                    // For a jittered PTS the normal 1/4-period estimate is too pessimistic.
                    // Retain 1/8 period plus the submission margin and check actual readiness.
                    long expectedReadyWithReserveNs = hostPtsNs + offsetNs + cadencePeriodNs / (correctJitter ? 8 : 4);
                    canRecoverSlot = Math.max(nowNs, expectedReadyWithReserveNs) <= displayDeadlineNs;
                }
                if (validDeadline && nextSlotNs < slotNs &&
                        nowNs + (correctJitter ? DISPLAY_SUBMISSION_MARGIN_NS : 1L) > nextSlotNs - deadlineLeadNs) {
                    canRecoverSlot = false;
                }
                if (nextSlotNs != slotNs && canRecoverSlot && candidateNs <= latestNs) {
                    // Give this frame its own refresh, leaving room for phase measurement
                    // error. Keep the existing queue budget and avoid scheduling late output.
                    renderTimestampNs = candidateNs;
                    slotNs = nextSlotNs;
                    if (correctingCollision) lastCadenceRecoveryNs = nowNs;
                }
                if (slotNs > nextSlotNs) lastCadenceRecoveryNs = nowNs;
            } else {
                lastCadenceRecoveryNs = 0L;
            }
            lastDisplaySlotNs = slotNs;
        } else if (miBoxRecovery && cadencePeriodNs > 0 && !first && !warmingUp &&
                Math.abs(ptsIntervalNs - cadencePeriodNs) <= cadencePeriodNs / 4) {
            lastDisplaySlotNs = 0L;
            lastCadenceRecoveryNs = 0L;
            // A small shift around a VSYNC boundary may leave one slot empty and send two
            // buffers to the next slot. Preserve the previous phase when the frame is ready
            // with useful lead time and the correction stays inside the existing jitter cap.
            long nextTimestampNs = lastRenderTimestampNs + cadencePeriodNs;
            long latestTimestampNs = hostPtsNs + sortedTransitNs[0] + MIBOX_MAX_JITTER_MARGIN_NS + presentLatencyNs;
            if (Math.abs(nextTimestampNs - renderTimestampNs) <= MIBOX_MAX_PHASE_CORRECTION_NS &&
                    nextTimestampNs - nowNs >= cadencePeriodNs / 2 && nextTimestampNs <= latestTimestampNs) {
                renderTimestampNs = nextTimestampNs;
            }
        } else {
            lastDisplaySlotNs = 0L;
            lastCadenceRecoveryNs = 0L;
        }
        lastRenderTimestampNs = renderTimestampNs;
        return renderTimestampNs;
    }

    private static long nextDisplaySlot(long targetNs, long phaseNs, long periodNs) {
        long remainderNs = (targetNs - phaseNs) % periodNs;
        if (remainderNs == 0L) {
            return targetNs;
        }
        return targetNs - remainderNs + (remainderNs > 0L ? periodNs : 0L);
    }
}
