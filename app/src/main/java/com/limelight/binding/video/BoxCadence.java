package com.limelight.binding.video;

// Direct MediaCodec is already woken by output availability. Never poll twice or
// sleep here. V+ #995 / #1057 adapted to timed buffer release.
final class BoxCadence {
    private long lastPts, lastReady, lastTarget, burst, expiry, reserve;
    private boolean starved;

    void reset() {
        lastPts = lastReady = lastTarget = burst = expiry = reserve = 0;
        starved = false;
    }

    static boolean compatible(float hz) {
        return Math.abs(hz - 60f) < 0.11f;
    }

    long plan(long pts, long now, long target, long period, HostFrameTimeline.DisplayTiming timing,
              boolean recovery, boolean adaptive) {
        long dt = pts - lastPts;
        long elapsed = now - lastReady;
        boolean valid = period >= 16_000_000 && period <= 17_000_000 &&
                timing != null && timing.deadlineNs > 0 && timing.presentNs > timing.deadlineNs &&
                timing.presentNs - timing.deadlineNs <= period &&
                timing.presentNs - now <= 4 * period && now - timing.presentNs <= 2 * period;
        boolean regular = valid && lastReady != 0 && dt >= 12_000_000 && dt <= 21_000_000 &&
                elapsed >= 0 && elapsed < 4 * period;
        lastReady = now;
        lastPts = pts;
        if (!regular || !adaptive) {
            reserve = burst = expiry = 0;
            starved = false;
        } else {
            if (starved && elapsed < period / 2) {
                if (burst != 0 && now - burst <= 1_000_000_000L) expiry = now + 2_000_000_000L;
                burst = now;
            }
            starved = elapsed > period * 3 / 2;
            // Ease the reserve in and out. It never exceeds one refresh and never
            // grows when the source has a gap. This is an opt-in latency tradeoff.
            reserve = expiry > now ? Math.min(period, reserve + period / 8)
                    : Math.max(0, reserve - period / 16);
        }
        long candidate = target + reserve;
        if (regular && lastTarget > 0 && recovery && reserve == 0) {
            long lead = timing.presentNs - timing.deadlineNs;
            long earliest = now + lead + 1_000_000L;
            long slot = timing.presentNs;
            while (slot - period >= earliest) slot -= period;
            while (slot < earliest) slot += period;
            long next = lastTarget + period;
            // Only reclaim one available slot on a late output, preserving a half
            // refresh between targets. A past deadline is never an eligible slot.
            if (target > slot && target - slot < period / 4 && next <= slot &&
                    next > slot - period && slot - lastTarget >= period / 2) {
                candidate = Math.max(slot - period / 8, lastTarget + period / 2);
            }
            if (candidate < lastTarget + period / 2 && lastTarget + period / 2 <= target + period / 4)
                candidate = lastTarget + period / 2;
        }
        lastTarget = valid ? candidate : 0;
        return candidate;
    }
}
