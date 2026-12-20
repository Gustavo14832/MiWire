package com.limelight.binding.input;
import org.junit.Test;
import static org.junit.Assert.*;
public class Box338InputTest {

    @Test public void allPressurePairs() {
        for (int a=0;a<256;a++) for (int b=0;b<256;b++)
            assertEquals(Math.max(a,b),BoxInput.trigger((byte)a,(byte)b)&255);
    }
    @Test public void noDirectionCorruption() {
        assertEquals(20000,BoxInput.axis((short)-12000,(short)20000));
        assertEquals(-20000,BoxInput.axis((short)12000,(short)-20000));
        assertEquals(Short.MIN_VALUE,BoxInput.axis(Short.MAX_VALUE,Short.MIN_VALUE));
        assertEquals(0,BoxInput.axis((short)0,(short)0));
    }
    @Test public void focusRejectsStaleEvents() {
        BoxInput.Focus f = new BoxInput.Focus();
        assertTrue(f.accepts(15));
        assertTrue(f.update(false,16));
        assertFalse(f.accepts(17));
        assertFalse(f.update(false,18));
        assertFalse(f.update(true,20));
        assertFalse(f.accepts(19));
        assertTrue(f.accepts(21));
    }
    @Test public void retryIsBounded() {
        assertTrue(BoxInput.retryCapture(11,true,true,false));
        assertFalse(BoxInput.retryCapture(12,true,true,false));
        assertFalse(BoxInput.retryCapture(0,false,true,false));
        assertFalse(BoxInput.retryCapture(0,true,false,false));
        assertFalse(BoxInput.retryCapture(0,true,true,true));
    }
    @Test public void remoteIsNotController() {
        assertTrue(BoxInput.tvRemote(false,false,false,true));
        assertFalse(BoxInput.tvRemote(false,true,false,true));
        assertFalse(BoxInput.tvRemote(false,false,true,true));
        assertFalse(BoxInput.tvRemote(true,false,false,true));
    }
}
