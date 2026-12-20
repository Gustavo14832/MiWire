package com.limelight.binding.video;

import com.limelight.preferences.PreferenceConfiguration;
import java.io.ByteArrayOutputStream;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class Box340Test {
    private static final long MS = 1000000L;
    private static long slot(long t, long phase, long period) {
        return -Math.floorDiv(phase - t, period);
    }

    @Test public void jitteredFramesRetainDistinctSlotsWithShortDisplayLead() {
        for (double hz : new double[]{60,60000.0/1001}) {
            long p = (long)(1e9 / hz);
            int gaps = 0;
            for (int k = 0; k < 24; k++) {
                HostFrameTimeline timeline = new HostFrameTimeline((float)hz,
                        PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY,true);
                Random random = new Random(919134+k);
                long phase = p*k/24, prev = 0, ready = 0;
                for (int i=0; i<1800; i++) {
                    long pts = 10000*MS + i*p + (long)(random.nextGaussian()*1.6*MS);
                    ready = Math.max(ready + 200000, pts + 10*MS);
                    long present = (slot(ready,phase,p)+1)*p+phase;
                    long target = timeline.onFrameDecoded(pts,ready,p,
                            new HostFrameTimeline.DisplayTiming(present,present-4*MS));
                    long actual = slot(Math.max(target,ready+4*MS),phase,p);
                    assertTrue(target <= pts + 20*MS + p);
                    if (i > 90) {
                        assertTrue(actual > prev);
                        gaps += actual-prev-1;
                    }
                    prev = Math.max(prev,actual);
                }
            }
            assertTrue(gaps <= 1);
        }
    }

    @Test public void decoderResetDropsOldTransitAndPhase() {
        long p = 16666666;
        HostFrameTimeline timeline = new HostFrameTimeline(60,
                PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY,true);
        for (int i=0; i<100; i++) timeline.onFrameDecoded(i*p,i*p+10*MS,p);
        timeline.reset();
        long ready = 100*p + 48*MS;
        assertEquals(ready+p,timeline.onFrameDecoded(100*p,ready,p));
    }

    @Test public void afterExpiredWindowFirstSampleEstablishesNewClock() {
        long p = 16666666;
        HostFrameTimeline timeline = new HostFrameTimeline(60,
                PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY,true);
        for (int i=0; i<100; i++) timeline.onFrameDecoded(i*p,i*p+10*MS,p);
        long ready = 100*p + 2400*MS;
        assertEquals(ready+p,timeline.onFrameDecoded(100*p,ready,p));
        assertEquals(ready+2*p+2*MS,timeline.onFrameDecoded(101*p,ready+p+2*MS,p));
    }

    @Test public void traceExportsChronologicalRowsAcrossWrapAndWithoutStaleFields() throws Exception {
        BoxTrace trace = new BoxTrace();
        for (int i=0; i<4113; i++) {
            trace.receive(i,i+1,i+2,i+3,i+4);
            trace.queue(i,i+1,i+5);
            if (i != 4112) {
                trace.presented(i+1,i+8);
                trace.output(i+1,i+6,i+7,i+9,59.94f);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        trace.writeCsv(out);
        String text = out.toString("UTF-8");
        String[] rows = text.split("\n");
        assertEquals(4097,rows.length);
        assertEquals("17,18,19,20,21,18,22,23,24,25,0,26,59940,1,,,,,,",rows[1]);
        assertEquals("4112,4113,4114,4115,4116,4113,4117,,,,0,,,1,,,,,,",rows[4096]);
        assertEquals(trace.csv(),text);
    }

    @Test public void exportHandlesExtremeSignedAndUnsignedValues() throws Exception {
        BoxTrace trace = new BoxTrace();
        trace.receive(-1,Long.MIN_VALUE,Long.MIN_VALUE,Long.MIN_VALUE,Long.MIN_VALUE);
        trace.queue(-1,Long.MIN_VALUE,Long.MAX_VALUE);
        trace.output(Long.MIN_VALUE,Long.MAX_VALUE,Long.MAX_VALUE,Long.MAX_VALUE,60);
        assertTrue(trace.csv().contains("4294967295,-9223372036854775808,"));
    }
}
