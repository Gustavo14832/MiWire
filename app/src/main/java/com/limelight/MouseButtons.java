package com.limelight;

import android.view.MotionEvent;
import com.limelight.nvstream.input.MouseButtonPacket;

/** Tracks only buttons sent by the pointer. The pad and keyboard have separate lifetimes. */
final class MouseButtons {
    interface Sink { void send(byte button, boolean pressed); }

    private final Sink sink;
    private int sent;

    MouseButtons(Sink sink) { this.sink = sink; }

    void update(int raw, boolean navigation) {
        int next = raw & (MotionEvent.BUTTON_PRIMARY | MotionEvent.BUTTON_SECONDARY | MotionEvent.BUTTON_TERTIARY);
        if (navigation) next |= raw & (MotionEvent.BUTTON_BACK | MotionEvent.BUTTON_FORWARD);
        if ((raw & MotionEvent.BUTTON_STYLUS_PRIMARY) != 0) next |= MotionEvent.BUTTON_SECONDARY;
        if ((raw & MotionEvent.BUTTON_STYLUS_SECONDARY) != 0) next |= MotionEvent.BUTTON_TERTIARY;
        int changed = sent ^ next;
        if (changed == 0) return;
        sent = next;
        emit(changed, MotionEvent.BUTTON_PRIMARY, MouseButtonPacket.BUTTON_LEFT);
        emit(changed, MotionEvent.BUTTON_SECONDARY, MouseButtonPacket.BUTTON_RIGHT);
        emit(changed, MotionEvent.BUTTON_TERTIARY, MouseButtonPacket.BUTTON_MIDDLE);
        emit(changed, MotionEvent.BUTTON_BACK, MouseButtonPacket.BUTTON_X1);
        emit(changed, MotionEvent.BUTTON_FORWARD, MouseButtonPacket.BUTTON_X2);
    }

    private void emit(int changed, int mask, byte button) {
        if ((changed & mask) != 0) sink.send(button, (sent & mask) != 0);
    }

    void release() { update(0, false); }
}
