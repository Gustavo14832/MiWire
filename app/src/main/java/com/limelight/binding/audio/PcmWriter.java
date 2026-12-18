package com.limelight.binding.audio;

interface PcmWriter<T> {
    int write(T samples, int offset, int count);

    default int writeAll(T samples, int length) {
        return writeAll(samples, length, null);
    }

    interface Recovery { boolean reopen(int error); }

    // A dead track can follow a positive partial write. Retry the outstanding
    // samples on the replacement once, without copying or replaying the prefix.
    default int writeAll(T samples, int length, Recovery recovery) {
        int offset = 0;
        while (offset < length) {
            int written;
            try {
                written = write(samples, offset, length - offset);
            } catch (IllegalStateException e) {
                if (recovery == null) throw e;
                written = Integer.MIN_VALUE;
            }
            if (written < 0 && recovery != null && recovery.reopen(written)) {
                recovery = null;
                continue;
            }
            if (written > length - offset) return -1;
            if (written <= 0) {
                return written;
            }
            offset += written;
        }
        return offset;
    }
}
