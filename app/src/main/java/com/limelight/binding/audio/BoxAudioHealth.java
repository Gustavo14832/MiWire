package com.limelight.binding.audio;

// Output counters are cumulative across AudioTrack replacements.
final class BoxAudioHealth {
    private volatile int underruns, recovered, drops, gaps;
    private int lastUnderruns;
    private long lastFeed, retryAfter;

    void feed(long nowMs) {
        if (lastFeed != 0 && nowMs - lastFeed > 40) gaps++;
        lastFeed = nowMs;
    }
    void sample(int value) {
        if (value < 0) return;
        underruns += Math.max(0, value - lastUnderruns);
        lastUnderruns = value;
    }
    void drop() { drops++; }
    boolean canReopen(long nowMs) {
        if (nowMs < retryAfter) return false;
        retryAfter = nowMs + 2000;
        return true;
    }
    void reopened() {
        lastUnderruns = 0;
        recovered++;
    }
    int[] snapshot() { return new int[]{underruns, gaps, drops, recovered}; }
}
