package com.limelight;

import org.junit.Test;
import static org.junit.Assert.*;

public class FullHdTvModeTest {
    @Test public void upgradesOnlyAnUndersizedTvOutputForFullHd60() {
        assertTrue(FullHdTvMode.preferFullHd60(true, 1920, 1080, 60, 1280, 720, false));
        assertFalse(FullHdTvMode.preferFullHd60(true, 1920, 1080, 60, 1920, 1080, false));
        assertFalse(FullHdTvMode.preferFullHd60(true, 1920, 1080, 60, 3840, 2160, true));
        assertFalse(FullHdTvMode.preferFullHd60(false, 1920, 1080, 60, 1280, 720, true));
        assertFalse(FullHdTvMode.preferFullHd60(true, 1280, 720, 60, 1280, 720, true));
        assertFalse(FullHdTvMode.preferFullHd60(true, 1920, 1080, 30, 1280, 720, true));
    }

    @Test public void miBox60AtFullResolutionStillSelectsTheClosest60HzMode() {
        assertTrue(FullHdTvMode.preferFullHd60(true, 1920, 1080, 60, 1920, 1080, true));
        for (float startingHz : new float[] {50, 75, 120}) {
            assertFalse(FullHdTvMode.isBetter(1920, 1080, startingHz, 0));
            assertTrue(FullHdTvMode.isBetter(1920, 1080, 59.94f, startingHz));
        }
    }

    @Test public void selectsTheClosestAdvertisedFullHd60Timing() {
        assertTrue(FullHdTvMode.isBetter(1920, 1080, 59.94f, 0));
        assertTrue(FullHdTvMode.isBetter(1920, 1080, 60, 59.94f));
        assertFalse(FullHdTvMode.isBetter(1920, 1080, 59.94f, 60));
        assertFalse(FullHdTvMode.isBetter(1920, 1080, 60, 60));
    }

    @Test public void keepsFullSizeVideoBuffersOnMatchingDirectTvOutput() {
        assertTrue(FullHdTvMode.useNativeVideoSurface(true, true, 1920, 1080, 1920, 1080));
        assertFalse(FullHdTvMode.useNativeVideoSurface(false, true, 1920, 1080, 1920, 1080));
        assertFalse(FullHdTvMode.useNativeVideoSurface(true, false, 1920, 1080, 1920, 1080));
    }

    @Test public void keepsExistingSurfacePolicyWhenVideoAndDisplaySizesDiffer() {
        assertFalse(FullHdTvMode.useNativeVideoSurface(true, true, 1920, 1080, 1280, 720));
        assertFalse(FullHdTvMode.useNativeVideoSurface(true, true, 1920, 1080, 3840, 2160));
        assertFalse(FullHdTvMode.useNativeVideoSurface(true, true, 1280, 720, 1920, 1080));
        assertFalse(FullHdTvMode.useNativeVideoSurface(true, true, 2560, 1080, 1920, 1080));
    }

    @Test public void rejectsNonMatchingTimingsAndSizes() {
        for (float hz : new float[] {24, 30, 50, 75}) {
            assertFalse(FullHdTvMode.isBetter(1920, 1080, hz, 0));
        }
        assertFalse(FullHdTvMode.isBetter(1280, 720, 60, 0));
        assertFalse(FullHdTvMode.isBetter(3840, 2160, 60, 0));
    }
}
