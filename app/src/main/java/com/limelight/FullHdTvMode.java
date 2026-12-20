package com.limelight;

final class FullHdTvMode {
    private FullHdTvMode() {}

    // Keep the decoded 1080p buffer independent of the TV's logical UI size.
    // A 2160p output can scale it by exactly two without switching HDMI modes.
    static boolean directBoxSurface(boolean tv, boolean boxDirect, int streamWidth, int streamHeight,
                                    int fps, int displayWidth, int displayHeight) {
        return tv && boxDirect && streamWidth == 1920 && streamHeight == 1080 && fps == 60
                && displayWidth == 3840 && displayHeight == 2160;
    }

    static boolean preferFullHd60(boolean tv, int streamWidth, int streamHeight, int fps,
                                  int width, int height, boolean directMiBox60) {
        return tv && streamWidth == 1920 && streamHeight == 1080 && fps == 60 &&
                width <= 1920 && height <= 1080 && (width < 1920 || height < 1080 || directMiBox60);
    }

    static boolean useNativeVideoSurface(boolean tv, boolean direct, int streamWidth, int streamHeight,
                                         int displayWidth, int displayHeight) {
        return tv && direct && streamWidth == 1920 && streamHeight == 1080 &&
                displayWidth == streamWidth && displayHeight == streamHeight;
    }

    // Accept both NTSC fractional and integer 60 Hz timings. Prefer the closest to the stream.
    static boolean isBetter(int width, int height, float hz, float bestHz) {
        float error = Math.abs(hz - 60f);
        return width == 1920 && height == 1080 && error <= 0.1f && error < Math.abs(bestHz - 60f);
    }
}
