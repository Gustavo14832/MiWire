package com.limelight.binding.audio;

import com.limelight.LimeLog;
import com.limelight.R;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;

/**
 * Sends the microphone to a VBAN receiver on the PC (VB-Audio's VBAN-Receptor or Voicemeeter),
 * which plays it into a virtual microphone such as VB-Cable. Works whatever host the PC runs.
 *
 * VBAN is plain PCM over UDP: a 28-byte header ("VBAN", sample rate, samples per packet, channels,
 * sample format, stream name, frame counter) followed by up to 256 samples. See
 * https://vb-audio.com/Voicemeeter/VBANProtocol_Specifications.pdf. It isn't encrypted or
 * authenticated: anyone on the network can listen to it or send their own. So this is only the
 * "Not encrypted" option, for Voicemeeter and other VBAN apps, and Starwire only sends it to a PC
 * on the home network or a private VPN. Starwire's own receiver gets the same packets encrypted
 * (securemic.SecureVbanSender).
 */
public final class VbanSender implements MicrophoneSink {
    public static final int DEFAULT_PORT = 6980;
    public static final String DEFAULT_STREAM_NAME = "Stream1";

    static final int HEADER_SIZE = 28;
    static final int SAMPLES_PER_PACKET = 256;
    static final int STREAM_NAME_SIZE = 16;
    // Index of 48000 Hz in VBAN's sample rate list; the protocol bits (audio = 0) are zero
    static final int SAMPLE_RATE_48000 = 3;
    // 16-bit signed integer samples; the codec bits (PCM = 0) are zero
    static final int FORMAT_INT16 = 1;

    private final InetAddress address;
    private final int port;
    private final String streamName;
    volatile VbanPacketizer packetizer;
    private DatagramSocket socket;

    public VbanSender(InetAddress address, int port, String streamName) {
        this.address = address;
        this.port = port;
        this.streamName = streamName;
    }

    /**
     * Addresses the microphone may go to, encrypted or not: private home-network ranges,
     * link-local, this device, and the ranges private VPNs like Tailscale use (100.64.0.0/10 and
     * fc00::/7). This is a filter, not a security boundary: everyone on the network has such an
     * address, a sender's address is easy to fake, and 100.64.0.0/10 is also carrier-grade NAT
     * space shared with other customers of a mobile or internet provider.
     */
    public static boolean isHomeNetworkAddress(InetAddress address) {
        if (address == null) {
            return false;
        }
        if (address.isSiteLocalAddress() || address.isLinkLocalAddress() || address.isLoopbackAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            return (bytes[0] & 0xFF) == 100 && (bytes[1] & 0xC0) == 64;
        }
        if (address instanceof Inet6Address) {
            return (bytes[0] & 0xFE) == 0xFC;
        }
        return false;
    }

    @Override
    public synchronized int open() {
        if (socket != null) return 0;
        DatagramPacket packet = new DatagramPacket(new byte[0], 0, address, port);
        final DatagramSocket target;
        try {
            target = new DatagramSocket();
        } catch (SocketException e) {
            LimeLog.warning("Couldn't open a socket for VBAN: " + e.getMessage());
            return R.string.microphone_vban_failed;
        }
        // Give each generation its own PCM buffer, packet and socket. A writer still
        // unwinding after close must never touch the next generation's microphone.
        socket = target;
        packetizer = new VbanPacketizer(streamName, new VbanPacketizer.PacketSink() {
            private boolean sendFailureLogged;
            @Override public void onPacket(byte[] buffer, int length) {
                if (target.isClosed()) return;
                packet.setData(buffer, 0, length);
                try {
                    target.send(packet);
                } catch (IOException e) {
                    if (!target.isClosed() && !sendFailureLogged) {
                        sendFailureLogged = true;
                        LimeLog.warning("VBAN send failed: " + e.getMessage());
                    }
                }
            }
        });
        LimeLog.info("Sending the microphone to VBAN receiver " + address.getHostAddress() + ":" + port);
        return 0;
    }

    @Override
    public void write(short[] pcm, int samples) {
        VbanPacketizer current = packetizer;
        if (current != null) current.write(pcm, samples);
    }

    @Override
    public synchronized void close() {
        packetizer = null;
        if (socket != null) {
            socket.close();
            socket = null;
        }
    }

    /** Writes a VBAN audio header for 48 kHz mono 16-bit PCM. */
    static void writeHeader(byte[] buffer, int samples, int frameNumber, byte[] streamName) {
        buffer[0] = 'V';
        buffer[1] = 'B';
        buffer[2] = 'A';
        buffer[3] = 'N';
        buffer[4] = SAMPLE_RATE_48000;
        buffer[5] = (byte) (samples - 1);
        buffer[6] = 0; // channels - 1
        buffer[7] = FORMAT_INT16;
        System.arraycopy(streamName, 0, buffer, 8, STREAM_NAME_SIZE);
        buffer[24] = (byte) frameNumber;
        buffer[25] = (byte) (frameNumber >> 8);
        buffer[26] = (byte) (frameNumber >> 16);
        buffer[27] = (byte) (frameNumber >> 24);
    }

    /** The stream name as VBAN sends it: ASCII, cut or padded with zeros to 16 bytes. */
    static byte[] streamNameBytes(String name) {
        byte[] out = new byte[STREAM_NAME_SIZE];
        if (name == null || name.trim().isEmpty()) {
            name = DEFAULT_STREAM_NAME;
        }
        byte[] ascii = name.trim().getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(ascii, 0, out, 0, Math.min(ascii.length, STREAM_NAME_SIZE));
        return out;
    }
}
