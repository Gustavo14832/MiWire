package com.limelight.binding.input.driver;
import org.junit.Test;
import static org.junit.Assert.*;
public class Box338UsbTest {
    @Test public void idleTimeoutIsNotADisconnect() {
        BoxUsbPolicy p = new BoxUsbPolicy();
        for (int i=0;i<100;i++) assertFalse(p.disconnected(true,-1,64));
        assertFalse(p.disconnected(false,-1,3000));
        assertTrue(p.disconnected(false,0,5));
    }
    @Test public void shortPollToleratesTransientFailures() {
        BoxUsbPolicy p = new BoxUsbPolicy();
        for (int i=0;i<49;i++) assertFalse(p.disconnected(true,-1,1));
        assertFalse(p.disconnected(true,8,2));
        for (int i=0;i<49;i++) assertFalse(p.disconnected(true,-1,1));
        assertTrue(p.disconnected(true,0,1));
    }
}
