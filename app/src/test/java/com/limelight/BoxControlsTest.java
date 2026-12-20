package com.limelight;

import org.junit.Test;
import static org.junit.Assert.*;

public class BoxControlsTest {
    @Test public void fullHdBuffersOnIntegerScaleTvKeepTheOriginalOutputMode() {
        assertTrue(FullHdTvMode.directBoxSurface(true, true, 1920, 1080, 60, 3840, 2160));
        assertFalse(FullHdTvMode.directBoxSurface(true, false, 1920, 1080, 60, 3840, 2160));
        assertFalse(FullHdTvMode.directBoxSurface(false, true, 1920, 1080, 60, 3840, 2160));
        assertFalse(FullHdTvMode.directBoxSurface(true, true, 1920, 1080, 60, 4096, 2160));
        assertFalse(FullHdTvMode.directBoxSurface(true, true, 1280, 720, 60, 3840, 2160));
        assertFalse(FullHdTvMode.directBoxSurface(true, true, 1920, 1080, 30, 3840, 2160));
    }
    @Test public void integerCountsStayExactAtAllSensitivityLevels() {
        for (int p = 25; p <= 100; p++) {
            BoxPointer a = new BoxPointer();
            int x = 0, y = 0;
            for (int i = 1; i <= 10000; i++) {
                x += a.scaledX(1, p);
                y += a.scaledY(-1, p);
                assertEquals("horizontal at " + p, i * p / 100, x);
                assertEquals(-x, y);
            }
        }
    }

    @Test public void resetClearsFractionalMovementAndIgnoresInvalidValues() {
        BoxPointer a = new BoxPointer();
        assertEquals(0, a.scaledX(1, 75));
        assertEquals(0, a.scaledY(-1, 75));
        a.reset();
        assertEquals(0, a.scaledX(1, 25));
        assertEquals(0, a.scaledY(-1, 25));
        assertEquals(0, a.scaledX(Float.NaN, 100));
        assertEquals(0, a.scaledY(Float.NEGATIVE_INFINITY, 100));
        assertEquals(1, a.scaledX(1, 75));
        assertEquals(-1, a.scaledY(-1, 75));
        assertEquals(Short.MAX_VALUE, a.scaledX(Float.MAX_VALUE, 100));
        assertEquals(Short.MIN_VALUE, a.scaledY(-Float.MAX_VALUE, 100));
    }
}
