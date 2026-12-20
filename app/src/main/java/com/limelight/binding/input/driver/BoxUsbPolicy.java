package com.limelight.binding.input.driver;

// Adapted from the short timeout proposal by 871052165 (Axixi #85).
final class BoxUsbPolicy {
    private int failures;
    boolean disconnected(boolean experimental, int bytes, long elapsedMs) {
        if (!experimental || bytes > 0 || elapsedMs >= 55) failures = 0;
        if (bytes > 0) return false;
        return experimental ? elapsedMs < 55 && ++failures >= 50 : elapsedMs < 1000;
    }
}
