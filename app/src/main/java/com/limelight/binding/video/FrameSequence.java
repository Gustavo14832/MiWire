package com.limelight.binding.video;

/** Frame numbers wrap modulo 2^32. Multiple IDR units share one number. */
final class FrameSequence {
    private boolean initialized;
    private int last;
    private int missing;

    boolean advance(int frame) {
        missing = 0;
        if (initialized) {
            int step = frame - last;
            if (step == 0) return false;
            // A backwards jump starts a fresh sequence, never a negative loss.
            if (step > 1) missing = step - 1;
        }
        initialized = true;
        last = frame;
        return true;
    }
    int missing() { return missing; }
}
