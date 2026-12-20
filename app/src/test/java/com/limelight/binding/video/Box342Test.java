package com.limelight.binding.video;

import org.junit.Test;
import static org.junit.Assert.*;

public class Box342Test {
    @Test public void sessionSwitchAlwaysRestoresOriginalTiming() {
        long p=16666666L;
        BoxCadence c=new BoxCadence();
        for(int i=1;i<=100;i++){
            long t=100000000+i*p;
            boolean enabled=(i%2)==0;
            long result=c.plan(i*p,t-p,t,p,new HostFrameTimeline.DisplayTiming(t,t-4000000),
                    true,false,enabled);
            assertEquals(enabled?p/8:0,c.insetNs());
            assertEquals(t-c.insetNs(),result);
        }
        c.reset();
        assertEquals(0,c.insetNs());
    }

    @Test public void csvKeepsMissingTimingDistinctFromZeroAndSurvivesWrap() {
        BoxTrace trace=new BoxTrace();
        for(int i=0;i<4097;i++){
            trace.receive(i,i+1,200,300,400,340);
            trace.queue(i,i+1,500);
            if(i==4096)continue;
            trace.output(i+1,600,700,750,60,650,
                    i==2?null:new HostFrameTimeline.DisplayTiming(800,680),i==2?0:12,i==2?0:5);
        }
        String[] lines=trace.csv().split("\n");
        assertEquals(4097,lines.length);
        assertTrue(lines[0].endsWith(",ready_ns,vsync_ns,deadline_ns,inset_ns,mode_bits"));
        assertTrue(lines[1].endsWith(",650,800,680,12,5"));
        assertTrue(lines[2].endsWith(",650,,,0,0"));
        assertTrue(lines[4096].endsWith(",100,40,,,,,"));
    }
}
