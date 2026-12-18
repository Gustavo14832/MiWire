package com.limelight.binding.input;

// Trigger pressure is unsigned. Stick direction belongs to the selected sample.
// V+ #1034 (qiin2333), Artemide bfdadbb and MiWire.
public final class BoxInput {
    private BoxInput() {}
    static byte trigger(byte a, byte b) {
        return (byte) Math.max(a & 255, b & 255);
    }
    static short axis(short a, short b) {
        return Math.abs((int)a) > Math.abs((int)b) ? a : b;
    }
    public static boolean tvRemote(boolean virtual, boolean joystick, boolean alphabetic, boolean dpad) {
        return !virtual && !joystick && !alphabetic && dpad;
    }
    public static boolean retryCapture(int attempt, boolean focused, boolean listening, boolean captured) {
        return attempt < 12 && focused && listening && !captured;
    }
    static final class Focus {
        boolean active = true;
        long since;
        boolean update(boolean value, long time) {
            if (active == value) return false;
            active = value;
            since = time;
            return !value;
        }
        boolean accepts(long timestamp) { return active && timestamp >= since; }
    }
}
