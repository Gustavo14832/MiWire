package com.limelight.binding.video;
import org.junit.Test;
import java.util.Random;
import static org.junit.Assert.*;
import com.limelight.preferences.PreferenceConfiguration;
public class BoxPhaseTest {
    private static final long P=16666666L;
    private static long pair(long now,long target,long deadline,boolean recovery,boolean adaptive){
        BoxCadence c=new BoxCadence();
        c.plan(P,73000000,100000000,P,new HostFrameTimeline.DisplayTiming(100000000,96000000),recovery,adaptive);
        return c.plan(2*P,now,target,P,new HostFrameTimeline.DisplayTiming(target,deadline),recovery,adaptive);
    }
    @Test public void insetPreservesMinimumSpacing(){
        long target=100000000+P/2;
        assertEquals(target,pair(90000000,target,target-4000000,true,false));
    }
    @Test public void doNotAlterUnavailableOrDisabledRecovery(){
        long t=100000000+P;
        assertEquals(t,pair(90000000,t,90500000,true,false)); // invalid lead
        assertEquals(t,pair(108000000,t,108500000,true,false)); // too late
        assertEquals(t,pair(90000000,t,t-4000000,false,false));
        assertEquals(t,pair(90000000,t,t-4000000,true,true));
        assertEquals(t-P/8,pair(90000000,t,t-4000000,true,false));
    }
    @Test public void isolatedPredictionSpikesDoNotSplitSteadySlots() {
        for(double hz:new double[]{60,60000.0/1001}){
            long p=(long)(1e9/hz);
            int errors=0;
            for(int k=0;k<32;k++){
                var h=new HostFrameTimeline((float)hz,PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY,true);
                var c=new BoxCadence();
                long phase=k*p/32, last=0;
                var random=new Random(177+k);
                for(int i=0;i<900;i++){
                    long pts=10000000000L+i*p;
                    long now=pts+10000000+(long)(random.nextDouble()*5000000);
                    long predicted=(1-Math.floorDiv(phase-now,p))*p+phase+(i%51==0?500000:0);
                    var timing=new HostFrameTimeline.DisplayTiming(predicted,predicted-4000000);
                    long t=h.onFrameDecoded(pts,now,p,timing);
                    long target=c.plan(pts,now,t,p,timing,true,false);
                    long slot=-Math.floorDiv(phase-Math.max(target,now+4000000),p);
                    if(i>=120 && slot!=last+1)errors++;
                    last=slot;
                }
            }
            assertEquals(0,errors);
        }
    }
}
