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
    private final int[] cadence = new int[6];
    private int periods, sumUs, next, lastPicture;
    private long lastOutputUs;
    private boolean havePicture;

    // A single stale PTS between ordered pictures must not collapse one slot
    // and then stretch the next. Predict only the first backstep, using the
    // last six measured periods. Keep the raw RTP history for confirmation.
    long forDecoder(long ptsUs, long lastUs, int picture) {
        boolean adjacent = havePicture && picture - lastPicture == 1 && lastUs == lastOutputUs;
        boolean predict = adjacent && periods == cadence.length && possibleResetUs < 0 &&
                ptsUs >= 0 && ptsUs + decoderOffsetUs < lastUs;
        long result = forDecoder(ptsUs, lastUs);
        long dt = result - lastUs;
        if (predict && dt == 1) {
            result = lastUs + (sumUs + periods / 2) / periods;
        }
        // Never train on a prediction, even when the same stale PTS repeats.
        if (adjacent && dt >= 16000 && dt <= 17300) {
            if (periods == cadence.length) sumUs -= cadence[next];
            else periods++;
            cadence[next] = (int) dt;
            sumUs += (int) dt;
            next = (next + 1) % cadence.length;
        } else {
            periods = sumUs = next = 0;
        }
        lastPicture = picture;
        havePicture = true;
        lastOutputUs = result;
        return result;
    }

    // Use only on picture buffers, after unwrapping. A server that restarts its
    // clock would otherwise leave the decoder advancing one microsecond per
    // picture until the old PTS was reached. Require a second advancing sample
    // to distinguish a reset from an isolated stale packet.
    long forDecoder(long ptsUs, long lastUs) {
        long adjusted = ptsUs + decoderOffsetUs;
        // Even a restart just a few frames behind can collapse the decoder
        // timeline. For a short backstep require another still-late picture
        // advancing at the Box stream rate. Ignore duplicates and lone stragglers.
        if (adjusted < lastUs) {
            long delta = ptsUs - possibleResetUs;
            boolean longReset = adjusted < lastUs - 100_000L && delta > 0 && delta <= 100_000L;
            boolean shortReset = delta >= 12_000L && delta <= 21_000L;
            if (possibleResetUs >= 0 && (longReset || shortReset)) {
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
