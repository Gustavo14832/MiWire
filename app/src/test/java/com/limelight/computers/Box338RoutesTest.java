package com.limelight.computers;
import org.junit.Test;
import static org.junit.Assert.*;
public class Box338RoutesTest {

    @Test public void addressesAreLimited() {
        assertTrue(BoxRoutes.valid("10.0.0.5",47989));
        assertTrue(BoxRoutes.valid("2001:db8::7",47989));
        assertTrue(BoxRoutes.valid("pc.local",65535));
        assertFalse(BoxRoutes.valid("pc.local",65536));
        assertFalse(BoxRoutes.valid("pc.local",0));
        assertFalse(BoxRoutes.valid("http://host/path",47989));
        assertFalse(BoxRoutes.valid("",47989));
    }
}
