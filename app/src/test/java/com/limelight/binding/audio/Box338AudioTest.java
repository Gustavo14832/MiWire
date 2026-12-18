package com.limelight.binding.audio;
import org.junit.Test;
import static org.junit.Assert.*;
public class Box338AudioTest {
    @Test public void aggregateNewUnderrunsOnly() {
        BoxAudioHealth h = new BoxAudioHealth();
        h.sample(4); h.sample(4); h.sample(-1); h.sample(5);
        h.reopened(); h.sample(2); h.drop();
        assertArrayEquals(new int[]{7,0,1,1},h.snapshot());
    }
    @Test public void feedGapThresholdAndCooldown() {
        BoxAudioHealth h = new BoxAudioHealth();
        h.feed(200); h.feed(240); h.feed(281);
        assertEquals(1,h.snapshot()[1]);
        assertTrue(h.canReopen(500));
        assertFalse(h.canReopen(2499));
        assertTrue(h.canReopen(2500));
    }
}
