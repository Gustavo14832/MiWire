package com.limelight.binding.video;

import org.junit.Test;
import static org.junit.Assert.*;

public class BoxContinuityTest {
    static long stamp(int i, long p) { return 1000000 + i * p / 1000; }

    static long warm(BoxRtpClock c, long p, int base) {
        long last = 0;
        for (int i=0; i<32; i++) last=c.forDecoder(stamp(i,p),last,base+i);
        return last;
    }

    @Test public void oneBadTimestampBetweenAdjacentPicturesKeepsTheMeasuredRate() {
        for (long p : new long[]{16666666,16683333}) {
            BoxRtpClock c = new BoxRtpClock();
            int base = Integer.MAX_VALUE - 31;
            long last = warm(c,p,base);
            long a=c.forDecoder(stamp(32,p)-80000,last,base+32);
            assertEquals(stamp(32,p),a,1);
            assertEquals(stamp(33,p),c.forDecoder(stamp(33,p),a,base+33));
        }
    }

    @Test public void sustainedClockRestartGetsOnePredictionThenTracksRealSpacing() {
        BoxRtpClock c = new BoxRtpClock();
        long p=16666666;
        long last=warm(c,p,0);
        for(int i=32;i<300;i++){
            long next=c.forDecoder(stamp(i,p)-80000,last,i);
            assertEquals(stamp(i,p),next,1);
            last=next;
        }
    }

    @Test public void noSyntheticPeriodForDroppedRepeatedOrIrregularPictures() {
        for(int id:new int[]{30,31,33,200}) {
            BoxRtpClock c=new BoxRtpClock();
            long last=warm(c,16666666,0);
            assertEquals(last+1,c.forDecoder(last-80000,last,id));
        }
        BoxRtpClock c=new BoxRtpClock();
        long last=warm(c,33333333,0);
        assertEquals(last+1,c.forDecoder(last-80000,last,32));
    }

    @Test public void aRunOfStaleDuplicatesCannotAccumulateInventedFrames() {
        BoxRtpClock c = new BoxRtpClock();
        long last=warm(c,16666666,0);
        long a=c.forDecoder(last-80000,last,32);
        for(int i=33;i<40;i++) {
            long b=c.forDecoder(last-80000,a,i);
            assertEquals(a+1,b);
            a=b;
        }
    }
}
