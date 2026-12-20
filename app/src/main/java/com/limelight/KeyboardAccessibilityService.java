package com.limelight;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Passes physical keyboard shortcuts that Android would handle itself (Alt+Tab, Win and so on)
 * to the stream, so they reach the PC. It only reads key events while a stream is connected.
 * Ported from LavArtemis by Lavagnou.
 */
public class KeyboardAccessibilityService extends AccessibilityService {

    // Keys that stay with Android
    private static boolean isSystemKey(int key) {
        return key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN ||
                key == KeyEvent.KEYCODE_VOLUME_MUTE || key == KeyEvent.KEYCODE_POWER;
    }

    static KeyEvent normalizeEscape(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_BACK || event.getScanCode() != 1) {
            return event;
        }
        return new KeyEvent(event.getDownTime(), event.getEventTime(), event.getAction(), KeyEvent.KEYCODE_ESCAPE,
                event.getRepeatCount(), event.getMetaState(), event.getDeviceId(), event.getScanCode(),
                event.getFlags(), event.getSource());
    }

    @Override
    public boolean onKeyEvent(KeyEvent event) {
        int action = event.getAction();
        int keyCode = event.getKeyCode();

        android.view.InputDevice d = event.getDevice();
        // Keep TV navigation on Android. GAMEPAD alone also occurs on IR remotes.
        if (d != null && com.limelight.BuildConfig.DIRECT_BOX_PROFILE &&
                com.limelight.binding.input.BoxInput.tvRemote(d.isVirtual(),
                        d.supportsSource(android.view.InputDevice.SOURCE_JOYSTICK),
                        d.getKeyboardType() == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC,
                        d.supportsSource(android.view.InputDevice.SOURCE_DPAD))) return false;
        Game game = Game.instance;
        if (game != null && game.isConnected() && !isSystemKey(keyCode)) {
            if (action == KeyEvent.ACTION_DOWN) {
                return game.handleKeyDown(normalizeEscape(event));
            } else if (action == KeyEvent.ACTION_UP) {
                return game.handleKeyUp(normalizeEscape(event));
            }
        }

        return super.onKeyEvent(event);
    }

    @Override
    public void onServiceConnected() {
        LimeLog.info("Keyboard service is connected");
        AccessibilityServiceInfo info = new AccessibilityServiceInfo();
        info.packageNames = new String[] { BuildConfig.APPLICATION_ID };
        // Key filtering has its own callback. This service does not consume view or window events.
        info.eventTypes = 0;
        info.notificationTimeout = 100;
        info.flags = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_SPOKEN;
        setServiceInfo(info);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent accessibilityEvent) {
    }

    @Override
    public void onInterrupt() {
    }
}
