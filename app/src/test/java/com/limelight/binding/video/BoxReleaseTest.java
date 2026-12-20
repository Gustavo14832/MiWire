package com.limelight.binding.video;

import static org.junit.Assert.*;
import org.junit.Test;

public class BoxReleaseTest {
    @Test public void regularlyDecodedPictureWithClampedPtsKeepsItsOwnRefresh() {
        long p = 16666666L;
        HostFrameTimeline h = new HostFrameTimeline(60, 0, true);
        long pts = 2000000000L;
        for (int i = 0; i < 240; i++) {
            pts += i == 180 ? 1000L : p;
            long now = 10000000000L + i * p;
            long present = now + p + 5000000L;
            var timing = new HostFrameTimeline.DisplayTiming(present, present - 4000000L);
            long target = h.onFrameDecoded(pts, now, p, timing, true);
            assertTrue("target for " + i, target > present - p && target <= present);
        }
    }
    @Test public void timingSnapshotIsCoherentAndClearsOnCodecRestart() {
        HostFrameTimeline.DisplayClock clock = new HostFrameTimeline.DisplayClock();
        assertNull(clock.read());
        clock.publish(10000000, 6000000);
        HostFrameTimeline.DisplayTiming first = clock.read();
        clock.publish(26000000, 22000000);
        assertEquals(10000000, first.presentNs);
        assertEquals(6000000, first.deadlineNs);
        assertSame(first, clock.read());
        assertEquals(26000000, first.presentNs);
        assertEquals(22000000, first.deadlineNs);
        clock.reset();
        assertNull(clock.read());
    }
    @Test public void shortRtpRestartDoesNotCollapseSeveralPicturesIntoMicroseconds() {
        BoxRtpClock c = new BoxRtpClock();
        long last = 1000000;
        long a = c.forDecoder(930000, last);
        long b = c.forDecoder(946667, a);
        assertEquals(last + 1, a);
        assertEquals(16667, b - a);
        assertEquals(16666, c.forDecoder(963333, b) - b);
    }

    @Test public void duplicateAndOneStalePictureDoNotRebaseTheNextFrame() {
        BoxRtpClock c = new BoxRtpClock();
        long a = c.forDecoder(930000, 1000000);
        long b = c.forDecoder(930000, a);
        assertEquals(1000002, b);
        assertEquals(1016667, c.forDecoder(1016667, b));
    }

    @Test public void wrapAndLatePacketAcrossWrapDoNotChangeTimebase() {
        BoxRtpClock c = new BoxRtpClock();
        long end = (1L << 32) * 1000 / 90;
        long a = c.extend(end - 16667);
        long b = c.extend(0);
        assertEquals(16667, b-a, 1);
        assertEquals(a, c.extend(end-16667));
        assertEquals(b + 16666, c.extend(16666));
    }
}
