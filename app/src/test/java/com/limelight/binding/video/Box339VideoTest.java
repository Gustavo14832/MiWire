package com.limelight.binding.video;

import java.util.Collections;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class Box339VideoTest {
    @Test public void subMillisecondAssemblyIsKeptUntilFinalRounding() {
        VideoStats s = new VideoStats();
        assertEquals(0, s.averageClientMs());
        s.recordAssembly(1, 701);
        s.recordAssembly(2, 702);
        s.recordAssembly(100, 50);
        s.totalFramesReceived = 2;
        s.totalTimeUs += 8000;
        VideoStats copy = new VideoStats();
        copy.copy(s);
        s.clear();
        s.add(copy);
        assertEquals(9400L, s.totalTimeUs);
        assertEquals(5, s.averageClientMs());
    }

    @Test public void restartedClockResumesAtMeasuredDeltas() {
        BoxRtpClock clock = new BoxRtpClock();
        long last = 80_000_000L;
        long a = clock.forDecoder(0, last);
        assertEquals(last + 1, a);
        long b = clock.forDecoder(16667, a);
        assertEquals(16667, b - a);
        assertEquals(16666, clock.forDecoder(33333, b) - b);
    }

    @Test public void stalePacketDoesNotShiftNormalTimeline() {
        BoxRtpClock clock = new BoxRtpClock();
        long a = clock.forDecoder(800000, 2000000);
        assertEquals(2000001, a);
        assertEquals(2016667, clock.forDecoder(2016667, a));
    }

    @Test public void nearestRankOnExactBoundaries() {
        PacingStats s = new PacingStats();
        long n = 1000000;
        s.recordPresent(n);
        for (int i = 100; i > 0; --i) s.recordPresent(n += i * 1000000L);
        PacingStats.Snapshot snap = s.snapshot(95f);
        assertEquals(100, snap.sampleCount);
        assertEquals(50, snap.p50Ms, 0f);
        assertEquals(95, snap.p95Ms, 0f);
        assertEquals(99, snap.p99Ms, 0f);
        assertEquals(5, snap.longIntervalCount);
    }

    @Test public void slowFramesSurviveAndOldCallbacksCannotHideHostIdle() {
        PacingStats s = new PacingStats();
        s.recordPresent(1, 1, 60);
        s.recordPresent(1000000001L, 16667, 60);
        s.recordPresent(1500, 9999999, 60);
        s.recordPresent(2000000001L, 1000000, 60);
        assertEquals(1, s.snapshot().sampleCount);
        assertEquals(1, s.snapshot().fps, 0.001f);
        assertEquals(1, s.snapshot().over40);
        s.reset();
        s.recordPresent(1);
        s.recordPresent(1500000001L);
        assertEquals(1500, s.snapshot().maxMs, 0f);
    }

    @Test public void frameCounterWrapAndDuplicateHeaders() {
        FrameSequence seq = new FrameSequence();
        assertTrue(seq.advance(-1));
        assertTrue(seq.advance(0));
        assertEquals(0, seq.missing());
        assertTrue(seq.advance(3));
        assertEquals(2, seq.missing());
        assertFalse(seq.advance(3));
        assertEquals(0, seq.missing());
        assertTrue(seq.advance(1));
        assertEquals(0, seq.missing());
        assertTrue(seq.advance(2));
        assertEquals(0, seq.missing());
        assertTrue(new FrameSequence().advance(0));
    }

    @Test public void hudReenableDoesNotCreateFakePause() {
        FrameArrivalTiming a = new FrameArrivalTiming();
        a.record(20,1,1,1,1,-1);
        a.record(19,2,2,2,2,-1);
        assertEquals(0, a.takeLongest().frameStep());
        a.reset();
        a.record(99,100000,100000,100000,100000,-1);
        assertNull(a.takeLongest());
    }

    @Test public void totalsCannotOverflowSignedInt() {
        VideoStats s = new VideoStats();
        s.framesLost = s.totalFrames = Integer.MAX_VALUE;
        VideoStats other = new VideoStats();
        other.totalFrames = 1;
        s.add(other);
        assertEquals(2147483648L, s.totalFrames);
        assertEquals(100, s.framePercentage(s.framesLost), 0.01f);
    }

    @Test public void headerSizesUseWideArithmeticAndInputLimitIsFinal() {
        List<byte[]> h = Collections.singletonList(new byte[20]);
        assertEquals(2147483707L, DecoderInputBufferSizing.combinedBytes(Integer.MAX_VALUE,h,h,h));
        int cap = DecoderInputBufferSizing.MAX_INPUT_BYTES;
        assertEquals(cap, DecoderInputBufferSizing.initialInputBufferSize("video/hevc",
                Integer.MAX_VALUE,Integer.MAX_VALUE,1));
        assertEquals(-1, DecoderInputBufferSizing.expandedInputBufferSize(cap,cap));
        assertEquals(-1, DecoderInputBufferSizing.expandedInputBufferSize(1,cap+1));
    }

    @Test public void spsOnlyReadsBytesInActualPacket() {
        byte[] a = {0,0,0,1,103,1};
        assertEquals(4, DecoderInputBufferSizing.spsHeader(a,6));
        assertEquals(0, DecoderInputBufferSizing.spsHeader(a,5));
        assertEquals(0, DecoderInputBufferSizing.spsHeader(a,7));
        assertEquals(0, DecoderInputBufferSizing.spsHeader(null,6));
        assertEquals(3, DecoderInputBufferSizing.spsHeader(new byte[]{0,0,1,103,1},5));
        assertEquals(0, DecoderInputBufferSizing.spsHeader(new byte[]{1,0,1,103,1},5));
    }
}
