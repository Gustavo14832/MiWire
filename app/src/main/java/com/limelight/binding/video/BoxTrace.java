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
    // One UI writer. Playback threads take a single snapshot per operation.
    static final class Toggle {
        private volatile BoxTrace active;
        BoxTrace active() { return active; }
        void set(boolean enabled) {
            if (!enabled) active = null;
            else if (active == null) active = new BoxTrace();
        }
    }

    private static final int SIZE = 4096;
    private static final int WIDTH = 20;
    private static final int CHUNK = 16;
    private final long[] data = new long[SIZE * WIDTH];
    private long sequence;
    private long previousReceive, previousPts;
    private int previousFrame;
    private long missing, bursts, late;
    private final BoxSession session = new BoxSession();
    public synchronized BoxSession.Snapshot summary() { return session.snapshot(); }
    synchronized void breakSurface() { session.breakSurface(); }
    private static int index(long seq) { return ((int)seq & (SIZE - 1)) * WIDTH; }

    void receive(int frame, long pts, long receive, long assembled, long submitted) {
        receive(frame, pts, receive, assembled, submitted, -1);
    }

    synchronized void receive(int frame, long pts, long receive, long assembled, long submitted,
                              long nativeSubmitUs) {
        long step = sequence == 0 ? 1 : Integer.toUnsignedLong(frame - previousFrame);
        session.input(step, pts, receive, submitted);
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
        Arrays.fill(data, row, row + 13, 0L);
        Arrays.fill(data, row + 15, row + WIDTH, -1L);
        data[row] = Integer.toUnsignedLong(frame);
        data[row + 1] = pts;
        data[row + 2] = receive;
        data[row + 3] = assembled;
        data[row + 4] = submitted;
        data[row + 10] = gap;
        data[row + 13] = FrameArrivalTiming.duration(receive, assembled);
        data[row + 14] = FrameArrivalTiming.duration(assembled, nativeSubmitUs);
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
    void output(long pts, long decoded, long time, long target, float hz) {
        output(pts, decoded, time, target, hz, -1, null, -1, -1);
    }

    synchronized void output(long pts, long decoded, long time, long target, float hz,
                             long ready, HostFrameTimeline.DisplayTiming timing, long inset, int modes) {
        int row = lookup(pts);
        if (row >= 0) {
            if (decoded != 0) data[row + 7] = decoded;
            data[row + 8] = time;
            data[row + 11] = target;
            data[row + 12] = Math.round(hz * 1000f);
            data[row + 15] = ready;
            data[row + 16] = timing == null ? -1 : timing.presentNs;
            data[row + 17] = timing == null ? -1 : timing.deadlineNs;
            data[row + 18] = inset;
            data[row + 19] = modes;
        }
    }

    synchronized void presented(long pts, long time) {
        session.present(time);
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
        out.write("frame,host_pts_us,first_rx_us,assembled_us,submit_ns,codec_pts_us,queue_ns,decoded_ns,released_ns,surface_ns,missing_before,target_ns,display_millihz,assembly_duration_us,handoff_duration_us,ready_ns,vsync_ns,deadline_ns,inset_ns,mode_bits\n");
        long[] copy = new long[CHUNK * WIDTH];
        StringBuilder line = new StringBuilder(WIDTH * 21 + 1);
        char[] chars = new char[WIDTH * 21 + 1];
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
                    if (col >= 13 ? value >= 0 : col < 5 || col == 10 || value != 0) line.append(value);
                }
                line.append('\n');
                // Keep the export compatible with the Box runtime, including API 34.
                for (int n = 0; n < line.length(); n++) chars[n] = line.charAt(n);
                out.write(chars, 0, line.length());
            }
        }
    }
}
