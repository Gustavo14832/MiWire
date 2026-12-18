package com.limelight;

import android.view.MotionEvent;
import org.junit.Test;
import static org.junit.Assert.*;

public class MouseButtonsTest {
    @Test public void focusLossReleasesOnlySentButtonsOnce() {
        StringBuilder log = new StringBuilder();
        MouseButtons buttons = new MouseButtons((b, down) -> log.append(down ? "+" : "-").append(b));
        int mask = MotionEvent.BUTTON_PRIMARY | MotionEvent.BUTTON_BACK;
        for (int i = 0; i < 1000; i++) buttons.update(mask, false);
        buttons.release();
        buttons.release();
        buttons.update(mask, true);
        buttons.update(mask, false);
        buttons.release();
        assertEquals("+1-1+1+4-4-1", log.toString());
    }

    @Test public void sharedStylusAndPointerButtonsDoNotGenerateDuplicatePresses() {
        StringBuilder log = new StringBuilder();
        MouseButtons buttons = new MouseButtons((b, down) -> log.append(down ? "+" : "-").append(b));
        buttons.update(MotionEvent.BUTTON_SECONDARY, true);
        buttons.update(MotionEvent.BUTTON_STYLUS_PRIMARY, true);
        buttons.update(MotionEvent.BUTTON_STYLUS_SECONDARY | MotionEvent.BUTTON_FORWARD, true);
        buttons.release();
        assertEquals("+3-3+2+5-2-5", log.toString());
    }
}
