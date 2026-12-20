package com.limelight.binding.input.virtual_controller;

import android.view.MotionEvent;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AnalogStickAxisTest {
    @Test public void verticalCenterLineAndDiagonalsUseTheSameDirection() {
        AnalogStick stick = new AnalogStick(null, RuntimeEnvironment.getApplication(), 1);
        stick.layout(0, 0, 240, 240);
        float[] axis = new float[2];
        stick.addAnalogStickListener(new AnalogStick.AnalogStickListener() {
            public void onMovement(float x, float y) { axis[0] = x; axis[1] = y; }
            public void onClick() {}
            public void onDoubleClick() {}
            public void onRevoke() {}
        });
        send(stick, MotionEvent.ACTION_DOWN, 120, 120);
        send(stick, MotionEvent.ACTION_MOVE, 120, 0);
        assertEquals(0f, axis[0], 0);
        assertEquals(1f, axis[1], 0.0001f);
        send(stick, MotionEvent.ACTION_MOVE, 120, 240);
        assertEquals(-1f, axis[1], 0.0001f);
        send(stick, MotionEvent.ACTION_MOVE, 240, 0);
        assertEquals(Math.sqrt(0.5), axis[0], 0.0001);
        assertEquals(axis[0], axis[1], 0.0001f);
        send(stick, MotionEvent.ACTION_CANCEL, 120, 120);
        assertEquals(0f, axis[0], 0);
        assertEquals(0f, axis[1], 0);
    }

    private static void send(AnalogStick stick, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(100, 300, action, x, y, 0);
        try {
            assertTrue(stick.onElementTouchEvent(event));
        } finally {
            event.recycle();
        }
    }
}
