package com.limelight.binding.video;

import com.limelight.preferences.PreferenceConfiguration;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class HostFrameTimelineTest {
    private static final long MS = 1_000_000L;

    @Test
    public void rollingWindowEvictsOldMinimaAtCapacityAndAfterIdle() {
        HostFrameTimeline timeline = new HostFrameTimeline(60, PreferenceConfiguration.JITTER_BUFFER_SMOOTH, true);
        long period = 16_666_666L;
        long pts = 100 * MS;
        timeline.onFrameDecoded(pts, pts);
        // The floor limits the jitter budget to 10 ms until its sample leaves the ring.
        for (int i = 1; i < 1024; i++) {
            pts += period;
            assertEquals(pts + period + 10 * MS, timeline.onFrameDecoded(pts, pts + 20 * MS));
        }
        pts += period;
        assertEquals(pts + period + 20 * MS, timeline.onFrameDecoded(pts, pts + 20 * MS));
        // A local stall longer than the smooth preset's window expires every old sample.
        pts += period;
        assertEquals(pts + period + 31_000 * MS, timeline.onFrameDecoded(pts, pts + 31_000 * MS));
    }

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
            // Keep the burst within the Mi Box margin so this isolates the decay rate.
            long transit = i >= 3 * fps && i < 4 * fps ? 20 * MS : 10 * MS;
            long arrival = Math.max(previousArrival + 100_000L, pts + transit);
            previousArrival = arrival;
            long target = timeline.onFrameDecoded(pts, arrival);
            if (i >= 4 * fps && target - pts - 16_666_666L <= 11_250_000L) {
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

    @Test
    public void burstCannotReserveMoreThanTenMsAboveRecentMinimum() {
        HostFrameTimeline box = new HostFrameTimeline(60, PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        HostFrameTimeline other = new HostFrameTimeline(60, PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, false);
        long period = 16_666_666L;
        // Independent clock origins: the observed transit includes an arbitrary offset.
        long baseline = -7_000 * MS;
        long lastArrival = 0;
        for (int i = 0; i < 360; i++) {
            long pts = 10_000 * MS + i * period;
            long transit = baseline + (i >= 120 && i < 150 ? 40 * MS : 0);
            long now = Math.max(lastArrival + 100_000L, pts + transit);
            lastArrival = now;
            long boxTarget = box.onFrameDecoded(pts, now);
            long otherTarget = other.onFrameDecoded(pts, now);
            assertTrue(boxTarget <= pts + baseline + 10 * MS + period);
            if (i < 120) assertEquals(pts + baseline + period, boxTarget);
            if (i == 149) {
                assertEquals(pts + baseline + 10 * MS + period, boxTarget);
                assertEquals(pts + baseline + 40 * MS + period, otherTarget);
            }
        }
    }

    @Test
    public void updatesTheCapWhenTheBaselineImprovesOrExpires() {
        HostFrameTimeline box = new HostFrameTimeline(60, PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        long period = 16_666_666L;
        long pts = 0;
        for (int i = 0; i < 35; i++) {
            pts += 100 * MS;
            box.onFrameDecoded(pts, pts + 60 * MS);
        }
        pts += 100 * MS;
        assertEquals(pts + 30 * MS + period, box.onFrameDecoded(pts, pts + 20 * MS));
        // A sparse desktop can resume with a different baseline after the window expires.
        pts += 3_000 * MS;
        assertEquals(pts + 70 * MS + period, box.onFrameDecoded(pts, pts + 70 * MS));
    }

    @Test
    public void smallHostTimestampOscillationsDoNotAlternateDisplaySlots() {
        long period = 16_666_666L;
        HostFrameTimeline box = new HostFrameTimeline(60, PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        long previous = 0;
        for (int i = 0; i < 240; i++) {
            long pts = 10_000 * MS + i * period + (i % 2 == 0 ? MS : -MS);
            long timestamp = box.onFrameDecoded(pts, pts + 10 * MS, period);
            assertTrue(timestamp <= pts + 20 * MS + period);
            if (i > 65) {
                assertEquals(period, timestamp - previous);
            }
            previous = timestamp;
        }
    }

    @Test
    public void displayPhasePreventsCollisionsFromAlternatingHostTimestamps() {
        long period = 16_666_666L;
        long phase = 7_100_000L;
        HostFrameTimeline timeline = new HostFrameTimeline(60,
                PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        long previousSlot = 0;
        for (int i = 0; i < 240; i++) {
            long pts = 10_000 * MS + i * period + (i % 2 == 0 ? 3 * MS : -3 * MS);
            long decoded = pts + 10 * MS;
            long expectedPresent = displaySlot(decoded, phase, period) * period + phase + period;
            long target = timeline.onFrameDecoded(pts, decoded, period, new HostFrameTimeline.DisplayTiming(expectedPresent, 0L));
            long slot = displaySlot(target, phase, period);
            assertTrue(target <= pts + 20 * MS + period);
            assertTrue(target >= decoded + period / 2);
            if (i > 65) {
                assertEquals(previousSlot + 1, slot);
            }
            previousSlot = slot;
        }
    }

    @Test
    public void staleDisplayPhaseFallsBackToStreamTimestamps() {
        long period = 16_666_666L;
        HostFrameTimeline timeline = new HostFrameTimeline(60,
                PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        HostFrameTimeline fallback = new HostFrameTimeline(60,
                PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        for (int i = 0; i < 120; i++) {
            long pts = 10_000 * MS + i * period + (i % 2 == 0 ? MS : -MS);
            long decoded = pts + 10 * MS;
            assertEquals(fallback.onFrameDecoded(pts, decoded, period),
                    timeline.onFrameDecoded(pts, decoded, period, new HostFrameTimeline.DisplayTiming(decoded - 3 * period, 0L)));
        }
    }

    @Test
    public void displayPhaseDoesNotExtendSchedulingBudgetAfterASourcePause() {
        long period = 16_666_666L;
        long phase = 7_100_000L;
        HostFrameTimeline timeline = new HostFrameTimeline(60,
                PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        long pts = 10_000 * MS;
        for (int i = 0; i < 120; i++) {
            long decoded = pts + 10 * MS;
            long expectedPresent = displaySlot(decoded, phase, period) * period + phase + period;
            timeline.onFrameDecoded(pts, decoded, period, new HostFrameTimeline.DisplayTiming(expectedPresent, 0L));
            pts += period;
        }

        pts += 250 * MS;
        long decoded = pts + 10 * MS;
        long expectedPresent = displaySlot(decoded, phase, period) * period + phase + period;
        assertEquals(pts + 10 * MS + period,
                timeline.onFrameDecoded(pts, decoded, period, new HostFrameTimeline.DisplayTiming(expectedPresent, 0L)));
    }

    @Test
    public void displayPhaseDoesNotHoldALateDecodedFrameForAnotherRefresh() {
        long period = 16_666_666L;
        long phase = 7_100_000L;
        HostFrameTimeline timeline = new HostFrameTimeline(60,
                PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        long pts = 10_000 * MS;
        for (int i = 0; i < 120; i++) {
            long decoded = pts + 10 * MS;
            long expectedPresent = displaySlot(decoded, phase, period) * period + phase + period;
            timeline.onFrameDecoded(pts, decoded, period, new HostFrameTimeline.DisplayTiming(expectedPresent, 0L));
            pts += period;
        }

        long decoded = pts + 42 * MS;
        long expectedPresent = displaySlot(decoded, phase, period) * period + phase + period;
        assertTrue(timeline.onFrameDecoded(pts, decoded, period, new HostFrameTimeline.DisplayTiming(expectedPresent, 0L)) <= decoded);
    }

    @Test
    public void displayDeadlineRecoversSlotsAfterAnIsolatedDecodeSpike() {
        assertTrue(countMissedDisplaySlots(12_600_000L, 0L, 12 * MS, 4 * MS, 0L) > 0);
        assertEquals(0, countMissedDisplaySlots(12_600_000L, 0L, 12 * MS, 4 * MS, 4 * MS));
    }

    @Test
    public void displayDeadlineCanAdvanceAFrameByOneRefreshWhenHostTimestampsVary() {
        assertTrue(countMissedDisplaySlots(6_600_000L, 4 * MS, 0L, 4 * MS, 0L) > 0);
        assertEquals(0, countMissedDisplaySlots(6_600_000L, 4 * MS, 0L, 4 * MS, 4 * MS));
    }

    @Test
    public void displayDeadlineDoesNotAdvanceFramesThatCannotMeetIt() {
        long phaseNs = 6_100_000L;
        long leadNs = 11 * MS;
        int before = countMissedDisplaySlots(phaseNs, 4 * MS, 0L, leadNs, 0L);
        assertTrue(before > 0);
        // The late frame cannot move earlier. Give the following early frame its own
        // refresh instead. Check the actual deadline on each frame, not just gap counts.
        assertEquals(0, countMissedDisplaySlots(phaseNs, 4 * MS, 0L, leadNs, leadNs));
    }

    @Test
    public void repeatedCollisionsRecoverWithinTheOriginalJitterBudget() {
        for (long phase = 6_100_000L; phase <= 6_500_000L; phase += 100_000L) {
            assertEquals(0, countMissedDisplaySlots(phase, 4 * MS, 0L, 4 * MS, 4 * MS));
        }
    }

    private static int countMissedDisplaySlots(long phaseNs, long ptsVariationNs, long spikeNs,
                                               long deadlineLeadNs, long reportedLeadNs) {
        long period = 16_666_666L;
        HostFrameTimeline timeline = new HostFrameTimeline(60,
                PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        int missed = 0;
        long previousSlot = 0L;
        for (int i = 0; i < 400; i++) {
            long pts = 10_000 * MS + i * period + (i % 2 == 0 ? ptsVariationNs : -ptsVariationNs);
            long decoded = pts + 10 * MS + (i % 31 == 28 ? spikeNs : 0L);
            long expectedPresent = (displaySlot(decoded, phaseNs, period) + 1) * period + phaseNs;
            HostFrameTimeline.DisplayTiming timing = new HostFrameTimeline.DisplayTiming(expectedPresent,
                    reportedLeadNs > 0 ? expectedPresent - reportedLeadNs : 0L);
            long target = timeline.onFrameDecoded(pts, decoded, period, timing);
            assertTrue(target <= pts + 20 * MS + period);
            if (reportedLeadNs > 0 && spikeNs == 0 && i >= 65) {
                assertTrue(displaySlot(target, phaseNs, period) * period + phaseNs >= decoded + reportedLeadNs);
            }
            long slot = displaySlot(Math.max(target, decoded + deadlineLeadNs), phaseNs, period);
            if (i >= 65 && slot > previousSlot + 1) {
                missed += (int) (slot - previousSlot - 1);
            }
            previousSlot = slot;
        }
        return missed;
    }

    private static long displaySlot(long timestampNs, long phaseNs, long periodNs) {
        return -Math.floorDiv(phaseNs - timestampNs, periodNs);
    }

    @Test
    public void phaseCorrectionDoesNotHoldFramesAfterAnIdleGap() {
        long period = 16_666_666L;
        HostFrameTimeline box = new HostFrameTimeline(60, PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        long pts = 10_000 * MS;
        for (int i = 0; i < 90; i++) {
            box.onFrameDecoded(pts, pts + 10 * MS, period);
            pts += period;
        }
        pts += 250 * MS;
        assertEquals(pts + 10 * MS + period, box.onFrameDecoded(pts, pts + 10 * MS, period));
    }

    @Test
    public void lateFrameFallsBackToNormalSchedulingWhenThereIsTooLittleLead() {
        long period = 16_666_666L;
        HostFrameTimeline box = new HostFrameTimeline(60, PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
        long pts = 10_000 * MS;
        for (int i = 0; i < 90; i++) {
            box.onFrameDecoded(pts, pts + 10 * MS, period);
            pts += period;
        }
        long decoded = pts + 20 * MS;
        for (int i = 0; i < 3; i++) {
            box.onFrameDecoded(pts, decoded, period);
            pts += period;
            decoded += period;
        }
        assertEquals(pts + 20 * MS + period, box.onFrameDecoded(pts, decoded, period));
    }
}
