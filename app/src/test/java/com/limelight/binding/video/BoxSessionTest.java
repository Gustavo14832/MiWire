package com.limelight.binding.video;

import org.junit.Test;
import static org.junit.Assert.*;

public class BoxSessionTest {
    @Test public void emptyAndPausedPresentationHaveNoInventedGaps() {
        BoxSession s = new BoxSession();
        assertEquals(0, s.snapshot().surfacePairs);
        s.present(100000000);
        s.present(116666667);
        s.present(116666667);
        s.present(116000000);
        s.breakSurface();
        s.present(900000000);
        s.present(933333333);
        BoxSession.Snapshot a = s.snapshot();
        assertEquals(2, a.surfacePairs);
        assertEquals(1, a.surfaceSlow);
        assertEquals(40.0, a.surfaceFps(), 0.001);
    }

    @Test public void distinguishSourceReceiveAndLaterDelays() {
        BoxSession s = new BoxSession();
        s.input(1, 0, 100000, 1000000000);
        s.input(1, 16667, 116667, 1016666667);
        s.input(1, 50000, 150000, 1050000000);
        s.input(1, 66667, 210000, 1110000000);
        s.input(1, 83333, 226666, 1140000000);
        s.input(5, 166667, 310000, 1223333334);
        BoxSession.Snapshot a=s.snapshot();
        assertEquals(4,a.inputPairs);
        assertEquals(1,a.onTime);
        assertEquals(1,a.sourceSlow);
        assertEquals(1,a.receiveSlow);
        assertEquals(1,a.laterSlow);
        assertEquals(0,a.periodPairs);
    }

    @Test public void twoPeaksOnlyFormOnePairAndLossDoesNotTriggerIt() {
        BoxSession s=new BoxSession();
        for(int i=0;i<3;i++){
            long start=1000000L+i*30050000L;
            s.input(2,0,start,start*1000);
            s.input(i==2?3:1,16666,start+67000,(start+60000)*1000);
        }
        assertEquals(1,s.snapshot().periodPairs);
        assertEquals(30050000L,s.snapshot().lastPeriodUs);
    }

    @Test public void countsSurviveTraceWrapWithoutMixingFrames() {
        BoxTrace t=new BoxTrace();
        for(int i=-2000;i<8000;i++) {
            long ts=(i+2001L)*16667;
            t.receive(i,ts,ts,ts+10,ts*1000);
        }
        assertEquals(9999,t.summary().inputPairs);
        assertEquals(9999,t.summary().onTime);
    }
}
