package com.limelight.nvstream.jni;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;

// Calls the real BridgeDrSubmitDecodeUnit on the host JVM with synthetic slices.
// No Android runtime, socket, rendering or device interaction.
public final class PictureBench {
    private static native int submit(byte[] input, int chunk, int variant, boolean box);
    private static ByteBuffer out;
    private static int calls;
    private static int direct;
    private static final byte MARK = 0x55;

    static int picture(byte[] legacy, int len, int type, int number, int frameType, char latency,
                       long receive, long enqueue, long pts, int[] missing, int[] starts, int partial) {
        calls++;
        if (number != 777 || pts != 123456 || receive != 100 || enqueue != 200 || latency != 35)
            throw new AssertionError("metadata");
        if (type == -1) {
            if (frameType != 0 || partial != 0) throw new AssertionError("eligibility");
            direct++;
            Arrays.fill(legacy, 0, len, MARK);
            if (!CodecPicture.write(out, legacy, len)) return -1;
            if (out.isDirect()) {
                for (int i=0; i<len; i++) check(legacy[i] == MARK);
            }
            return 0;
        }
        out.put(legacy, 0, len);
        return 0;
    }

    static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    static void verify(byte[] data, int chunk, boolean heap, int variant, boolean box) {
        ByteBuffer backing = heap ? ByteBuffer.allocate(data.length + 33) : ByteBuffer.allocateDirect(data.length + 33);
        for (int i=0; i<backing.capacity(); i++) backing.put(i, MARK);
        backing.position(3);
        out = backing.slice();
        out.position(9);
        out.limit(9 + data.length);
        int oldCalls = calls, oldDirect = direct;
        int result = submit(data, chunk, variant, box);
        check(result == 0 && calls == oldCalls + 1 && out.position() == 9 + data.length);
        check(direct == oldDirect + ((box && variant == 0) ? 1 : 0));
        for (int i=0; i<backing.capacity(); i++)
            check(backing.get(i) == (i >= 12 && i < 12 + data.length ? data[i-12] : MARK));
    }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        Random r = new Random(1401);
        for (int n : new int[]{1,23,1200,65000,166667,1048576,1048589}) {
            byte[] data = new byte[n];
            r.nextBytes(data);
            for (int k : new int[]{733,1200,1392,4096}) {
                verify(data,k,false,0,true);
                verify(data,k,true,0,true);
                verify(data,k,false,0,false);
                verify(data,k,false,1,true);
                verify(data,k,false,2,true);
            }
        }
        byte[] data = {1,2,3,4,5,6};
        for (int variant : new int[]{3,4,5,6}) {
            out=ByteBuffer.allocateDirect(16);
            int before=calls;
            check(submit(data,2,variant,true)==-1 && calls==before && out.position()==0);
        }
        out=ByteBuffer.allocateDirect(10);
        out.limit(5);
        check(submit(data,2,0,true)==-1 && out.position()==0);
        out=ByteBuffer.allocateDirect(10).asReadOnlyBuffer();
        check(submit(data,2,0,true)==-1 && out.position()==0);
        out=ByteBuffer.allocateDirect(10);
        check(!CodecPicture.write(out, data, data.length));
        check(out.position()==0);
        verify(data,1,false,0,true);
        check(!CodecPicture.write(out.clear(), data, data.length));
        check(out.position() == 0);
        System.out.println("OK 141 payload comparisons, rejection and recovery checks. Calls="+calls+" borrowed="+direct);
    }
}
