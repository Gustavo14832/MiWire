package com.limelight.binding.video;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

// Local session trace inspired by Moonlight X. Never capture keys, IPs, names or logcat.
// Keep the native monotonic microsecond clock separate from System.nanoTime().
public final class BoxTrace {
    private static final int SIZE = 4096;
    private static final int WIDTH = 13;
    private static final int CHUNK = 16;
    private final long[] data = new long[SIZE * WIDTH];
    private long sequence;
    private long previousReceive, previousPts;
    private int previousFrame;
    private long missing, bursts, late;
    private static int index(long seq) { return ((int)seq & (SIZE - 1)) * WIDTH; }

    synchronized void receive(int frame, long pts, long receive, long assembled, long submitted) {
        long step = sequence == 0 ? 1 : Integer.toUnsignedLong(frame - previousFrame);
        long gap = step > 1 && step < 0x80000000L ? step - 1 : 0;
        missing += gap;
        long dt = receive - previousReceive;
        boolean regular = step == 1 && pts - previousPts >= 12000 && pts - previousPts <= 21000;
        if (sequence > 0 && regular && dt >= 0 && dt < 8000) bursts++;
        if (sequence > 0 && regular && dt > 25000) late++;
        previousFrame = frame;
        previousReceive = receive;
        previousPts = pts;
        int row = index(sequence++);
        Arrays.fill(data, row, row + WIDTH, 0L);
        data[row] = Integer.toUnsignedLong(frame);
        data[row + 1] = pts;
        data[row + 2] = receive;
        data[row + 3] = assembled;
        data[row + 4] = submitted;
        data[row + 10] = gap;
    }

    synchronized void queue(int frame, long pts, long now) {
        if (sequence == 0) return;
        int row = index(sequence - 1);
        if (data[row] == Integer.toUnsignedLong(frame)) {
            data[row + 5] = pts;
            data[row + 6] = now;
        }
    }

    private int lookup(long pts) {
        for (long i = sequence - 1; i >= Math.max(0, sequence - 128); i--) {
            int row = index(i);
            if (data[row + 5] == pts && data[row + 6] != 0) return row;
        }
        return -1;
    }

    synchronized void decoded(long pts, long time) {
        int row = lookup(pts);
        if (row >= 0) data[row + 7] = time;
    }

    void released(long pts, long time, long target, float hz) {
        output(pts, 0, time, target, hz);
    }

    // Only one lookup after MediaCodec releases its output. Never take the
    // diagnostics lock between the dequeue and release of a successful frame.
    synchronized void output(long pts, long decoded, long time, long target, float hz) {
        int row = lookup(pts);
        if (row >= 0) {
            if (decoded != 0) data[row + 7] = decoded;
            data[row + 8] = time;
            data[row + 11] = target;
            data[row + 12] = Math.round(hz * 1000f);
        }
    }

    synchronized void presented(long pts, long time) {
        int row = lookup(pts);
        if (row >= 0 && time > 0) data[row + 9] = time;
    }

    public synchronized long[] counts() { return new long[]{sequence, missing, bursts, late}; }

    public void writeCsv(OutputStream output) throws IOException {
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
        writeRows(writer);
        writer.flush();
    }

    String csv() {
        StringWriter writer = new StringWriter();
        try {
            writeRows(writer);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return writer.toString();
    }

    private void writeRows(Writer out) throws IOException {
        long end;
        synchronized (this) { end = sequence; }
        out.write("frame,host_pts_us,first_rx_us,assembled_us,submit_ns,codec_pts_us,queue_ns,decoded_ns,released_ns,surface_ns,missing_before,target_ns,display_millihz\n");
        long[] copy = new long[CHUNK * WIDTH];
        StringBuilder line = new StringBuilder(288);
        char[] chars = new char[288];
        long seq = Math.max(0, end - SIZE);
        while (seq < end) {
            int rows;
            // Copy at most 16 contiguous records. No formatting or I/O under lock.
            synchronized (this) {
                seq = Math.max(seq, sequence - SIZE);
                if (seq >= end) break;
                int offset = index(seq);
                rows = (int) Math.min(end - seq, Math.min(CHUNK, (data.length - offset) / WIDTH));
                System.arraycopy(data, offset, copy, 0, rows * WIDTH);
                seq += rows;
            }
            for (int i = 0; i < rows; i++) {
                line.setLength(0);
                for (int col = 0; col < WIDTH; col++) {
                    if (col > 0) line.append(',');
                    long value = copy[i * WIDTH + col];
                    if (col < 5 || col == 10 || value != 0) line.append(value);
                }
                line.append('\n');
                // Keep the export compatible with the Box runtime, including API 34.
                for (int n = 0; n < line.length(); n++) chars[n] = line.charAt(n);
                out.write(chars, 0, line.length());
            }
        }
    }
}
