package com.limelight;

/** Carry the fraction in hundredths of a count. Integer deltas at integer
 * sensitivities never go through a rounded binary fraction like 0.26f. */
class BoxPointer {
    private double x, y;

    short scaledX(float dx, int percent) {
        if (Float.isNaN(dx) || Float.isInfinite(dx)) return 0;
        double total = x + (double) dx * percent;
        short sent = whole(total);
        x = remainder(total, sent);
        return sent;
    }

    short scaledY(float dy, int percent) {
        if (Float.isNaN(dy) || Float.isInfinite(dy)) return 0;
        double total = y + (double) dy * percent;
        short sent = whole(total);
        y = remainder(total, sent);
        return sent;
    }

    private static short whole(double total) {
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, total / 100));
    }

    private static double remainder(double total, short sent) {
        if (total > Short.MAX_VALUE * 100 || total < Short.MIN_VALUE * 100) return 0;
        return total - sent * 100;
    }

    short consumeX(float dx) { return scaledX(dx, 100); }
    short consumeY(float dy) { return scaledY(dy, 100); }
    void reset() { x = y = 0; }
}
