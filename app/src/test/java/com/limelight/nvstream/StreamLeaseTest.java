package com.limelight.nvstream;

import java.util.concurrent.Semaphore;
import org.junit.Test;
import static org.junit.Assert.*;

public class StreamLeaseTest {
    @Test public void cancelledDuringHttpCannotTouchAnotherSession() throws Exception {
        Semaphore gate = new Semaphore(1);
        StreamLease live = new StreamLease(gate), waiting = new StreamLease(gate);
        assertTrue(live.acquire());
        assertFalse(waiting.cancel(() -> fail("foreign interrupt")));
        assertFalse(waiting.acquire());
        waiting.release();
        assertEquals(0, gate.availablePermits());
        live.release();
        assertEquals(1, gate.availablePermits());
    }

    @Test public void nativeFailureAndRepeatedStopReleaseOnce() throws Exception {
        Semaphore gate = new Semaphore(1);
        StreamLease first = new StreamLease(gate);
        assertTrue(first.acquire());
        assertTrue(first.cancel(() -> assertFalse(gate.tryAcquire())));
        first.release();
        StreamLease next = new StreamLease(gate);
        assertTrue(next.acquire());
        first.release();
        assertFalse(first.cancel(() -> fail("late interrupt")));
        assertFalse(first.ownsBridge());
        assertTrue(next.ownsBridge());
        assertEquals(0, gate.availablePermits());
        next.release();
        assertEquals(1, gate.availablePermits());
    }

    @Test public void cancelledWhileAcquiringReturnsPermit() throws Exception {
        StreamLease[] session = new StreamLease[1];
        Semaphore gate = new Semaphore(1) {
            @Override public void acquire() throws InterruptedException {
                super.acquire();
                assertFalse(session[0].cancel(() -> fail("early interrupt")));
            }
        };
        session[0] = new StreamLease(gate);
        assertFalse(session[0].acquire());
        assertEquals(1, gate.availablePermits());
    }
}
