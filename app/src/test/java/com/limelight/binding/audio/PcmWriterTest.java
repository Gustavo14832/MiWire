package com.limelight.binding.audio;

import org.junit.Test;
import static org.junit.Assert.*;

public class PcmWriterTest {
    @Test public void retriesOnlyUnwrittenSuffixAfterTrackReplacement() {
        int[] calls = {0}, repairs = {0};
        PcmWriter<short[]> writer = (data, offset, count) -> {
            if (calls[0]++ == 0) return 120;
            assertEquals(120, offset);
            assertEquals(360, count);
            return calls[0] == 2 ? -6 : count;
        };
        assertEquals(480, writer.writeAll(new short[480],480,e -> { repairs[0]++; return e == -6; }));
        assertEquals(3,calls[0]);
        assertEquals(1,repairs[0]);
    }

    @Test public void recoveryCannotLoopOrResendExpiredAudio() {
        int[] calls = {0}, repairs = {0};
        PcmWriter<float[]> writer = (data, offset, count) -> { calls[0]++; return -6; };
        assertEquals(-6,writer.writeAll(new float[240],240,e -> { repairs[0]++; return true; }));
        assertEquals(2,calls[0]);
        assertEquals(1,repairs[0]);
        assertEquals(-6,writer.writeAll(new float[240],240,e -> false));
        assertEquals(3,calls[0]);
    }

    @Test public void trackStateExceptionCanRecoverOnce() {
        int[] calls = {0};
        PcmWriter<float[]> writer = (data, offset, count) -> {
            if (calls[0]++ == 0) throw new IllegalStateException();
            return count;
        };
        assertEquals(20,writer.writeAll(new float[20],20,e -> e == Integer.MIN_VALUE));
        assertEquals(2,calls[0]);
    }

    @Test public void impossibleWriteLengthIsRejected() {
        PcmWriter<short[]> writer = (a,b,c) -> c+1;
        assertTrue(writer.writeAll(new short[2],2)<0);
    }

    @Test public void resumesAtFirstUnwrittenSample() {
        int[] calls = {0};
        PcmWriter<short[]> writer = (samples, offset, count) -> {
            assertEquals(calls[0]++ * 240, offset);
            assertEquals(samples.length - offset, count);
            return 240;
        };
        assertEquals(480, writer.writeAll(new short[480], 480));
        assertEquals(2, calls[0]);
    }

    @Test public void stopsAfterPartialWriteFollowedByZeroOrError() {
        for (int status : new int[]{0, -6}) {
            int[] calls = {0};
            PcmWriter<float[]> writer = (samples, offset, count) -> {
                assertTrue(++calls[0] <= 2);
                return offset == 0 ? 240 : status;
            };
            assertEquals(status, writer.writeAll(new float[480], 480));
            assertEquals(2, calls[0]);
        }
    }
}
