package com.limelight.binding.video;
import org.junit.Test;
import static org.junit.Assert.*;
public class Box338VideoTest {

    private static final long P = 16666667L;
    private static HostFrameTimeline.DisplayTiming timing(long now) {
        return new HostFrameTimeline.DisplayTiming(now+P,now+P-4000000);
    }
    @Test public void traceMatchesCodecPtsOutOfOrder() {
        BoxTrace t = new BoxTrace();
        t.receive(1,100,200,300,400);
        t.queue(1,100,500);
        t.receive(3,33433,33533,33633,33733);
        t.queue(3,33433,34000);
        t.decoded(100,600); t.released(100,700,750,59.94f); t.presented(100,800);
        t.presented(555,1000);
        assertTrue(t.csv().contains("1,100,200,300,400,100,500,600,700,800,0,750,59940"));
        assertTrue(t.csv().contains("3,33433,33533,33633,33733,33433,34000,,,,1"));
        assertEquals(1,t.counts()[1]);
    }
    @Test public void traceRollsAndHandlesUintWrap() {
        BoxTrace t = new BoxTrace();
        for(int i=-10;i<5000;i++) t.receive(i,i*16667L,i*16667L,1,2);
        assertEquals(4097,t.csv().split("\n").length);
        assertEquals(0,t.counts()[1]);
    }
    @Test public void burstsDoNotCountHostPauses() {
        BoxTrace t = new BoxTrace();
        t.receive(1,100,200,300,400);
        t.receive(2,16767,30200,30201,30202);
        t.receive(3,33434,33500,33501,33502);
        t.receive(4,333434,333500,333501,333502);
        assertArrayEquals(new long[]{4,0,1,1},t.counts());
    }
    @Test public void alwaysTransparentWhenOff() {
        BoxCadence c = new BoxCadence();
        for(int i=1;i<1000;i++){
            long now=i*P+((i%3)*2000000);
            assertEquals(now+P,c.plan(i*P,now,now+P,P,timing(now),false,false));
        }
    }
    @Test public void reserveNeedsRepeatedBurstsThenExpires() {
        BoxCadence c = new BoxCadence();
        for(int i=1;i<180;i++){
            long now=i*P+((i==5 || i==10)?12000000:0);
            long delta=c.plan(i*P,now,now+P,P,timing(now),false,true)-now-P;
            assertTrue(delta>=0 && delta<=P);
            if(i<11 || i>155) assertEquals(0,delta);
            if(i==30) assertEquals(P,delta);
        }
    }
    @Test public void recoveryNeedsFreshContinuousInput() {
        BoxCadence c = new BoxCadence();
        c.plan(P,P,2*P,P,timing(P),true,false);
        assertTrue(c.plan(2*P,2*P,3*P+2000000,P,timing(2*P),true,false)<=3*P);
        assertEquals(7*P,c.plan(6*P,6*P,7*P,P,timing(6*P),true,false));
        assertEquals(8*P,c.plan(7*P,7*P,8*P,P,timing(P),true,false));
    }
    @Test public void validBoxModes() {
        assertTrue(BoxCadence.compatible(59.94f));
        assertTrue(BoxCadence.compatible(60f));
        assertFalse(BoxCadence.compatible(50f));
        assertFalse(BoxCadence.compatible(120f));
    }
    @Test public void twoSlowThresholds() {
        PacingStats s = new PacingStats();
        for(long ms:new long[]{1,18,51,101}) s.recordPresent(ms*1000000);
        assertEquals(2,s.snapshot().over25);
        assertEquals(1,s.snapshot().over40);
    }
    @Test public void independentRates() {
        VideoStats stats=new VideoStats();
        stats.totalFrames=60; stats.totalFramesReceived=57;
        stats.totalFramesDecoded=56; stats.totalFramesRendered=55;
        VideoStats all=new VideoStats();
        all.copy(stats); all.add(stats); stats.clear();
        VideoStatsFps fps=all.getFps(2000);
        assertEquals(56f,fps.decodedFps,0);
        assertEquals(55f,fps.renderedFps,0);
        assertEquals(0,stats.totalFramesDecoded);
    }
}
