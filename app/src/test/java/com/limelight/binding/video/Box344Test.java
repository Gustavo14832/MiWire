package com.limelight.binding.video;

import com.limelight.preferences.PreferenceConfiguration;
import org.junit.Test;
import static org.junit.Assert.*;

public class Box344Test {
    @Test public void traceIsOptInAndStopsBetweenSessions() {
        BoxTrace.Toggle toggle = new BoxTrace.Toggle();
        assertNull(toggle.active());
        toggle.set(true);
        BoxTrace first = toggle.active();
        assertNotNull(first);
        toggle.set(true);
        assertSame(first, toggle.active());
        toggle.set(false);
        assertNull(toggle.active());
        toggle.set(true);
        assertNotSame(first, toggle.active());
    }

    private static final long P = 16666666L;
    private static final long MS = 1000000L;

    private static HostFrameTimeline create() {
        return new HostFrameTimeline(60, PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
    }

    static long afterBurst(boolean group, int lateFrame, boolean persistent) {
        HostFrameTimeline timeline = create();
        long lastReady = 0;
        long extra = 0;
        for (int i=0; i<lateFrame + 12; i++) {
            long pts = 20000000000L + i * P;
            long base = pts - 7000000000L;
            long later = i==lateFrame || (persistent && i>lateFrame) ? 50*MS : 0;
            lastReady = Math.max(lastReady + 3*MS, base + later);
            long t = timeline.onFrameDecoded(pts,lastReady,P,null,group);
            extra = t - base - P;
        }
        return extra;
    }

    @Test public void catchUpDoesNotTurnOnePauseIntoSustainedDelay() {
        assertEquals(10*MS, afterBurst(false,180,false));
        assertEquals(0, afterBurst(true,180,false));
    }

    @Test public void persistentCongestionStillRaisesTheCappedBudget() {
        assertEquals(10*MS, afterBurst(true,180,true));
    }

    @Test public void noChangeDuringWarmup() {
        assertEquals(afterBurst(false,18,false), afterBurst(true,18,false));
    }

    @Test public void ptsGapOrModeChangeEndsGrouping() {
        for (int mode = 0; mode < 3; mode++) {
            HostFrameTimeline h = create();
            long ready = 0;
            long extra = 0;
            for (int i = 1; i <= 192; i++) {
                long pts = i * P + (mode == 0 && i >= 181 ? P : 0);
                long gap = mode == 2 ? 110 * MS : 70 * MS;
                ready = Math.max(ready + 3 * MS, pts + (i == 180 ? gap : 0));
                boolean group = mode != 1 || i != 181;
                extra = h.onFrameDecoded(pts, ready, P, null, group) - pts - P;
            }
            // A PTS gap, disabling recovery, or more than four draining frames
            // must allow later samples to raise the estimate again.
            assertEquals("mode " + mode, 10 * MS, extra);
        }
    }

    @Test public void resetForgetsThePreviousStall() {
        HostFrameTimeline h = create();
        for(int i=1;i<=180;i++) h.onFrameDecoded(i*P,i*P+(i==180?50*MS:0),P,null,true);
        h.reset();
        assertEquals(182*P+42*MS,h.onFrameDecoded(181*P,181*P+42*MS,P,null,true));
    }
}
