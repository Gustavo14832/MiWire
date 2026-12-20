package com.limelight.nvstream.jni;

import java.nio.ByteBuffer;

/** Only valid during a synchronous native picture submission on its originating thread. */
public final class CodecPicture {
    private CodecPicture() {}

    private static native int copy(ByteBuffer target, int position, int length, byte[] fallback);

    public static boolean write(ByteBuffer target, byte[] fallback, int length) {
        if (target == null || target.isReadOnly() || fallback == null ||
                length <= 0 || length > target.remaining() || length > fallback.length) return false;

        int position = target.position();
        int result = copy(target.isDirect() ? target : null, position, length, fallback);
        if (result == 1) target.position(position + length);
        else if (result == 0) target.put(fallback, 0, length);
        else return false;
        return true;
    }
}
