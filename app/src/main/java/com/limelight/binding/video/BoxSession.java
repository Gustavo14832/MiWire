package com.limelight.binding.video;

// Owned by BoxTrace. Its monitor already serializes receive and presentation.
// Keep counters for one stream only, without retaining frame IDs or addresses.
public final class BoxSession {
    private long pts, receive, submit, surface, peakUs;
    private boolean started, hasPeak;
    private long inputPairs, onTime, sourceSlow, receiveSlow, laterSlow;
    private long surfacePairs, surfaceSlow, elapsedNs, maxNs, periodPairs, lastPeriodUs;

    void input(long step, long ptsUs, long rxUs, long submitNs) {
        if (started && step == 1 && submitNs > submit) {
            long gapNs = submitNs - submit;
            long hostUs = ptsUs - pts;
            long gapUs = rxUs - receive;
            inputPairs++;
            // Integer bounds for 1/60 s +/- 1 ms.
            if (gapNs >= 15666667L && gapNs <= 17666666L) onTime++;
            if (gapNs > 25000000L) {
                if (hostUs > 25000L) sourceSlow++;
                else if (gapUs > 25000L) receiveSlow++;
                else laterSlow++;
            }
            // Count matching pairs as observations, never as proof of a periodic cause.
            if (hostUs >= 12000 && hostUs <= 21000 && gapUs >= 45000) {
                long interval = rxUs - peakUs;
                if (hasPeak && interval >= 29750000L && interval <= 30250000L) {
                    periodPairs++;
                    lastPeriodUs = interval;
                }
                peakUs = rxUs;
                hasPeak = true;
            }
        }
        pts = ptsUs;
        receive = rxUs;
        submit = submitNs;
        started = true;
    }

    void breakSurface() { surface = 0; }

    void present(long ns) {
        if (ns <= surface) return;
        if (surface != 0) {
            long dt = ns - surface;
            surfacePairs++;
            elapsedNs += dt;
            if (dt > 25000000L) surfaceSlow++;
            maxNs = Math.max(maxNs, dt);
        }
        surface = ns;
    }

    public static final class Snapshot {
        public final long inputPairs, onTime, sourceSlow, receiveSlow, laterSlow;
        public final long surfacePairs, surfaceSlow, elapsedNs, maxNs, periodPairs, lastPeriodUs;

        private Snapshot(BoxSession s) {
            inputPairs = s.inputPairs;
            onTime = s.onTime;
            sourceSlow = s.sourceSlow;
            receiveSlow = s.receiveSlow;
            laterSlow = s.laterSlow;
            surfacePairs = s.surfacePairs;
            surfaceSlow = s.surfaceSlow;
            elapsedNs = s.elapsedNs;
            maxNs = s.maxNs;
            periodPairs = s.periodPairs;
            lastPeriodUs = s.lastPeriodUs;
        }

        public double surfaceFps() { return elapsedNs > 0 ? surfacePairs * 1e9 / elapsedNs : 0; }
    }

    Snapshot snapshot() { return new Snapshot(this); }
}
