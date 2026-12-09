package com.limelight;

import android.view.InputDevice;
import android.view.KeyEvent;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class KeyboardAccessibilityShortcutTest {
    @Test public void remappedEscapeKeepsPhysicalKeyboardAndModifiers() {
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            KeyEvent event = new KeyEvent(10, 30, action, KeyEvent.KEYCODE_BACK, 2, KeyEvent.META_ALT_ON,
                    17, 1, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD);
            KeyEvent esc = KeyboardAccessibilityService.normalizeEscape(event);
            assertEquals(KeyEvent.KEYCODE_ESCAPE, esc.getKeyCode());
            assertEquals(event.getAction(), esc.getAction());
            assertEquals(event.getDeviceId(), esc.getDeviceId());
            assertEquals(event.getSource(), esc.getSource());
            assertEquals(event.getMetaState(), esc.getMetaState());
            assertEquals(event.getRepeatCount(), esc.getRepeatCount());
            assertEquals(event.getDownTime(), esc.getDownTime());
            assertEquals(event.getEventTime(), esc.getEventTime());
            assertSame(esc, KeyboardAccessibilityService.normalizeEscape(esc));
        }
    }
}
