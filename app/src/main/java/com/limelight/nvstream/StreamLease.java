package com.limelight.nvstream;

import java.util.concurrent.Semaphore;

/** One-shot ownership of the process-wide native bridge. No lock is held while waiting
 * for the previous session, doing HTTP, starting the decoder or stopping a stream. */
final class StreamLease {
    private final Semaphore gate;
    private boolean cancelled;
    private boolean owner;

    StreamLease(Semaphore gate) { this.gate = gate; }

    synchronized boolean cancelled() { return cancelled; }

    boolean acquire() throws InterruptedException {
        if (cancelled()) return false;
        gate.acquire();
        synchronized (this) {
            if (!cancelled) {
                owner = true;
                return true;
            }
            gate.release();
            return false;
        }
    }

    // Keep the permit until the interrupt returns. A stale stop must never interrupt
    // the next session, including when LiStartConnection fails concurrently.
    synchronized boolean cancel(Runnable interrupt) {
        if (cancelled) return false;
        cancelled = true;
        if (!owner) return false;
        interrupt.run();
        return true;
    }

    synchronized boolean ownsBridge() { return owner; }

    synchronized void release() {
        if (owner) {
            owner = false;
            gate.release();
        }
    }
}
