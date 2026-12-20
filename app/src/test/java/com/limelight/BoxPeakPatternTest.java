package com.limelight;

import android.content.res.Resources;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class BoxPeakPatternTest {
    private static void check(long pairs, String expected, String interval) {
        Resources r = RuntimeEnvironment.getApplication().getResources();
        String text = Game.boxPeakPattern(r, pairs, 30_250_000L);
        assertTrue(text, text.contains(expected));
        assertTrue(text, text.contains(interval));
    }

    @Test @Config(qualifiers = "pt-rBR")
    public void brazilianPortuguese() {
        check(1, "1 par.", "30,25 s");
        check(2, "2 pares.", "30,25 s");
        check(1_000_000L, "1000000 pares.", "30,25 s");
    }

    @Test @Config(qualifiers = "en-rUS")
    public void english() {
        check(1, "1 pair.", "30.25 s");
        check(2, "2 pairs.", "30.25 s");
        check(4_294_967_297L, "4294967297 pairs.", "30.25 s");
        assertTrue(Game.boxPeakPattern(RuntimeEnvironment.getApplication().getResources(), 0, 0).isEmpty());
    }
}
