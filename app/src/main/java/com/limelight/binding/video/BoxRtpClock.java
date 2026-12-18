package com.limelight.binding.video;

/** Extend the native 32-bit, 90 kHz RTP timestamp after conversion to microseconds.
 * Called on the ordered decoder input thread. Multiple NALs can share a timestamp. */
final class BoxRtpClock {
    private static final long PERIOD_US = ((1L << 32) * 1000 + 45) / 90;
    private static final long WRAP_WINDOW_US = 5_000_000L;
    private long epochUs;
    private long previousUs;
    private long decoderOffsetUs;
    private long possibleResetUs = -1;

    // Use only on picture buffers, after unwrapping. A server that restarts its
    // clock would otherwise leave the decoder advancing one microsecond per
    // picture until the old PTS was reached. Require a second advancing sample
    // to distinguish a reset from an isolated stale packet.
    long forDecoder(long ptsUs, long lastUs) {
        long adjusted = ptsUs + decoderOffsetUs;
        if (adjusted < lastUs - 100_000L) {
            long delta = ptsUs - possibleResetUs;
            if (possibleResetUs >= 0 && delta > 0 && delta <= 100_000L) {
                decoderOffsetUs = lastUs + delta - ptsUs;
                adjusted = lastUs + delta;
                possibleResetUs = -1;
            } else {
                possibleResetUs = ptsUs;
            }
        } else {
            possibleResetUs = -1;
        }
        return Math.max(lastUs + 1, adjusted);
    }

    long extend(long rawUs) {
        if (rawUs < 0 || rawUs >= PERIOD_US) return rawUs;
        if (previousUs > PERIOD_US - WRAP_WINDOW_US && rawUs < WRAP_WINDOW_US) {
            epochUs += PERIOD_US;
        } else if (epochUs != 0 && previousUs < WRAP_WINDOW_US &&
                rawUs > PERIOD_US - WRAP_WINDOW_US) {
            // A stale pre-wrap unit must not move the clock forward by another epoch.
            return epochUs - PERIOD_US + rawUs;
        }
        previousUs = rawUs;
        return epochUs + rawUs;
    }
}
