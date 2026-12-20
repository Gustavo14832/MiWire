package com.limelight.binding.video;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.jcodec.codecs.h264.H264Utils;
import org.jcodec.codecs.h264.io.model.SeqParameterSet;
import org.jcodec.codecs.h264.io.model.VUIParameters;

import com.limelight.BuildConfig;
import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.StreamNetworkStatus;
import com.limelight.nvstream.av.video.VideoDecoderRenderer;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.utils.TrafficStatsHelper;

import android.app.Activity;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaCodec.BufferInfo;
import android.media.MediaCodec.CodecException;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.util.Range;
import android.view.Choreographer;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.widget.Toast;

public class MediaCodecDecoderRenderer extends VideoDecoderRenderer implements Choreographer.FrameCallback {

    private static final boolean USE_FRAME_RENDER_TIME = false;
    private static final boolean FRAME_RENDER_TIME_ONLY = USE_FRAME_RENDER_TIME && false;

    private MediaCodecInfo avcDecoder;
    private MediaCodecInfo hevcDecoder;
    private MediaCodecInfo av1Decoder;

    private final ArrayList<byte[]> vpsBuffers = new ArrayList<>();
    private final ArrayList<byte[]> spsBuffers = new ArrayList<>();
    private final ArrayList<byte[]> ppsBuffers = new ArrayList<>();
    private boolean submittedCsd;
    private byte[] currentHdrMetadata;

    private int nextInputBufferIndex = -1;
    private ByteBuffer nextInputBuffer;

    private Context context;
    private Activity activity;
    private MediaCodec videoDecoder;
    private Thread rendererThread;
    private boolean needsSpsBitstreamFixup, isExynos4;
    private boolean adaptivePlayback, directSubmit, fusedIdrFrame;
    private final boolean separateBoxInput;
    private final ThreadPoolExecutor overlayWorker;
    private boolean constrainedHighProfile;
    private boolean refFrameInvalidationAvc, refFrameInvalidationHevc, refFrameInvalidationAv1;
    private byte optimalSlicesPerFrame;
    private boolean refFrameInvalidationActive;
    private int initialWidth, initialHeight;
    private int videoFormat;
    private SurfaceHolder renderTarget;
    private volatile boolean stopping;
    private CrashListener crashListener;
    private boolean reportedCrash;
    private int consecutiveCrashCount;
    private String glRenderer;
    private boolean foreground = true;
    private PerfOverlayListener perfListener;

    private static final int CR_MAX_TRIES = 10;
    private static final int CR_RECOVERY_TYPE_NONE = 0;
    private static final int CR_RECOVERY_TYPE_FLUSH = 1;
    private static final int CR_RECOVERY_TYPE_RESTART = 2;
    private static final int CR_RECOVERY_TYPE_RESET = 3;
    private AtomicInteger codecRecoveryType = new AtomicInteger(CR_RECOVERY_TYPE_NONE);
    private final Object codecRecoveryMonitor = new Object();

    // Each thread that touches the MediaCodec object or any associated buffers must have a flag
    // here and must call doCodecRecoveryIfRequired() on a regular basis.
    private static final int CR_FLAG_INPUT_THREAD = 0x1;
    private static final int CR_FLAG_RENDER_THREAD = 0x2;
    private static final int CR_FLAG_CHOREOGRAPHER = 0x4;
    private static final int CR_FLAG_ALL = CR_FLAG_INPUT_THREAD | CR_FLAG_RENDER_THREAD | CR_FLAG_CHOREOGRAPHER;
    private int codecRecoveryThreadQuiescedFlags = 0;
    private int codecRecoveryAttempts = 0;

    private MediaFormat inputFormat;
    private MediaFormat outputFormat;
    private MediaFormat configuredFormat;

    private boolean needsBaselineSpsHack;
    private SeqParameterSet savedSps;

    private RendererException initialException;
    private long initialExceptionTimestamp;
    private static final int EXCEPTION_REPORT_DELAY_MS = 3000;

    private VideoStats activeWindowVideoStats;
    // Output and input run on different threads. Only the input thread rotates stats windows.
    private final AtomicInteger decodedCount = new AtomicInteger();
    private final BoxTrace.Toggle traceToggle = new BoxTrace.Toggle();
    public boolean supportsBoxDiagnostics() { return separateBoxInput; }
    public BoxTrace trace() { return traceToggle.active(); }
    public void traceSurface(boolean enabled) { traceToggle.set(separateBoxInput && enabled); }
    public boolean tracingSurface() { return trace() != null; }
    public PacingStats.Snapshot surfaceSample() {
        PacingStats surface = surfacePacingStats;
        return surface == null ? new PacingStats.Snapshot() : surface.snapshot();
    }
    private final AtomicInteger directFramesReleased = new AtomicInteger();
    private VideoStats lastWindowVideoStats;
    private VideoStats globalVideoStats;

    private long lastTimestampUs;
    private final BoxRtpClock boxRtpClock = new BoxRtpClock();
    private final FrameSequence frameSequence = new FrameSequence();
    private boolean windowStarted;
    private int refreshRate;
    private PreferenceConfiguration prefs;

    private final NetworkRateSample networkRate = new NetworkRateSample();
    private float smoothedFpsVariance = 0;
    private boolean fpsVarianceInitialized = false;
    private static final float VARIANCE_SMOOTHING_FACTOR = 0.7f;

    private LinkedBlockingQueue<Integer> outputBufferQueue = new LinkedBlockingQueue<>();
    private static final int OUTPUT_BUFFER_QUEUE_LIMIT = 2;

    // Artemide's V-Sync options and Sync LFR, used only by the direct renderer
    private static final int SYNC_LFR_MAX_DRAIN_PER_FRAME = 4;
    private final NanoPacer nanoPacer = new NanoPacer();
    private final NanoPacer.LatestOutput nanoLatest = new NanoPacer.LatestOutput();
    private volatile float displayRefreshRateHz;
    private final BoxCadence boxCadence = new BoxCadence();
    private volatile boolean boxRecovery, boxReserve;
    private volatile boolean boxProtectEdge = true;
    public void boxProtectEdge(boolean enabled) { boxProtectEdge = enabled; }
    public boolean boxProtectEdge() { return boxProtectEdge; }
    public void boxRecovery(boolean enabled) { boxRecovery = enabled; }
    public void boxReserve(boolean enabled) { boxReserve = enabled; }
    public boolean boxRecovery() { return boxRecovery; }
    public boolean boxReserve() { return boxReserve; }
    private float lastTimelineHz;
    public float boxHz() { return displayRefreshRateHz; }
    private final NanoPacer.OutputCallbacks nanoPacerCallbacks = new NanoPacer.OutputCallbacks() {
        @Override
        public int nextOutputIndex(BufferInfo info, int timeoutUs) {
            return dequeueOutput(info, timeoutUs);
        }

        @Override
        public void releaseOutputBuffer(int index, boolean render) {
            videoDecoder.releaseOutputBuffer(index, render);
        }

        @Override
        public void onDequeued(long presentationTimeUs, long dequeueNs) {
            // Decode latency is tracked for the frame that ends up shown
        }
    };

    // 1% low FPS (as in Moonlight V+): gaps between frames arriving from the host, last
    // FRAME_INTERVAL_SAMPLES frames (about 6 s at 165 FPS). Only touched on the submit thread.
    private static final int FRAME_INTERVAL_SAMPLES = 1000;
    private final long[] frameIntervalsNs = new long[FRAME_INTERVAL_SAMPLES];
    private int frameIntervalCount;
    private int frameIntervalNext;
    private long lastFrameArrivalNs;
    private boolean releaseStatsActive;
    private boolean measuringInputWork;
    private final FrameArrivalTiming frameArrivalTiming = new FrameArrivalTiming();

    private void recordFrameArrival(long nowNs) {
        if (lastFrameArrivalNs != 0) {
            long intervalNs = nowNs - lastFrameArrivalNs;
            // Keep long stalls in the arrival statistics, just like presentation intervals.
            if (intervalNs > 0) {
                frameIntervalsNs[frameIntervalNext] = intervalNs;
                frameIntervalNext = (frameIntervalNext + 1) % FRAME_INTERVAL_SAMPLES;
                frameIntervalCount = Math.min(frameIntervalCount + 1, FRAME_INTERVAL_SAMPLES);
            }
        }
        lastFrameArrivalNs = nowNs;
    }

    // The frame rate over the slowest 1% of frame gaps (their average, as benchmarks report
    // "1% lows"); 0 until there are enough frames
    static float onePercentLowFps(long[] intervalsNs, int count) {
        if (count < 20) {
            return 0;
        }
        long[] sorted = Arrays.copyOf(intervalsNs, count);
        Arrays.sort(sorted);

        int slowest = Math.max(1, count / 100);
        long totalNs = 0;
        for (int i = count - slowest; i < count; i++) {
            totalNs += sorted[i];
        }
        return 1_000_000_000f * slowest / totalNs;
    }

    // Async decode (from Artemide, opt-in): MediaCodec reports ready input and output buffers
    // through callbacks instead of being polled. The direct Mi Box pacer can consume either.
    private final AsyncCodecAdapter asyncCodec = new AsyncCodecAdapter();
    private volatile boolean useAsyncCodec;
    private boolean asyncRejectedByCodec;
    private final AsyncCodecAdapter.OutputRelease asyncOutputRelease =
            (codec, index) -> codec.releaseOutputBuffer(index, false);
    private final AsyncCodecAdapter.Callbacks asyncCallbacks = new AsyncCodecAdapter.Callbacks() {
        @Override
        public void onOutputFormatChanged(MediaCodec codec, MediaFormat format) {
            outputFormat = format;
            LimeLog.info("New output format: " + format);
        }

        @Override
        public void onCodecError(MediaCodec codec, CodecException e) {
            // Sync mode sees these as exceptions from dequeue calls; the decoder threads run the
            // recovery the next time they reach doCodecRecoveryIfRequired()
            handleDecoderException(e);
        }
    };

    private int dequeueInput(int timeoutUs) {
        return useAsyncCodec ? asyncCodec.dequeueInputIndex(timeoutUs) : videoDecoder.dequeueInputBuffer(timeoutUs);
    }

    // INFO_TRY_AGAIN_LATER in async mode too (the adapter returns -1, its value)
    private int dequeueOutput(BufferInfo info, int timeoutUs) {
        return useAsyncCodec ?
                asyncCodec.dequeueOutputIndex(videoDecoder, info, timeoutUs, asyncOutputRelease) :
                videoDecoder.dequeueOutputBuffer(info, timeoutUs);
    }
    private long lastRenderedFrameTimeNanos;
    private HandlerThread choreographerHandlerThread;
    private Handler choreographerHandler;

    private int numSpsIn;
    private int numPpsIn;
    private int numVpsIn;
    private int numFramesIn;
    private int numFramesOut;

    // PTS and decode sample windows share the submission tracker lock.
    private final DecoderSubmissionTimes submissionTimes = new DecoderSubmissionTimes();
    private final DecoderSubmissionTimes.Submit submitCodecBuffer = (ptsUs, flags) ->
            videoDecoder.queueInputBuffer(nextInputBufferIndex, 0, nextInputBuffer.position(), ptsUs, flags);
    private volatile long lastInputQueuedRealtimeMs;
    private final DecoderStallWatchdog stallWatchdog = new DecoderStallWatchdog();
    private volatile int requestedMaxInputSize;

    // Unified pipeline ADPF session and present-interval statistics (from LavArtemis)
    private volatile AdpfHelper adpfHelper;
    private final AtomicLong pendingInputWorkNs = new AtomicLong();
    private final AtomicLong pendingReleaseWorkNs = new AtomicLong();
    private long inputBufferWaitNs;
    private volatile PacingStats surfacePacingStats;
    private volatile String directOutputGeometry;
    private final PacingStats pacingStats = new PacingStats();

    // Vulkan renderer, when selected and it started on this device
    private boolean wantVulkan;
    private volatile VulkanRendererBridge vulkanRenderer;

    // A PyroWave stream: no MediaCodec, the Vulkan renderer decodes it
    private boolean pyrowave;
    // The PyroWave host advertised its bitstream revision, which the nonary host does: it sends
    // record framing and sites chroma at the center
    private boolean pyrowaveCenterChroma;
    private long pyrowaveDecodeNs;
    private long mediaCodecDecodeNs;
    private int mediaCodecDecodeSamples;
    private long mediaCodecPeakNs;

    // Direct renderer in the host frame timing pacing mode
    private HostFrameTimeline hostFrameTimeline;
    private long directCadencePeriodNs;
    private final HostFrameTimeline.DisplayClock displayClock = new HostFrameTimeline.DisplayClock();

    private MediaCodecInfo findAvcDecoder() {
        MediaCodecInfo decoder = MediaCodecHelper.findProbableSafeDecoder("video/avc", MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
        if (decoder == null) {
            decoder = MediaCodecHelper.findFirstDecoder("video/avc");
        }
        return decoder;
    }

    private boolean decoderCanMeetPerformancePoint(MediaCodecInfo.VideoCapabilities caps, PreferenceConfiguration prefs) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaCodecInfo.VideoCapabilities.PerformancePoint targetPerfPoint = new MediaCodecInfo.VideoCapabilities.PerformancePoint(prefs.width, prefs.height, prefs.fps);
            List<MediaCodecInfo.VideoCapabilities.PerformancePoint> perfPoints = caps.getSupportedPerformancePoints();
            if (perfPoints != null) {
                for (MediaCodecInfo.VideoCapabilities.PerformancePoint perfPoint : perfPoints) {
                    // If we find a performance point that covers our target, we're good to go
                    if (perfPoint.covers(targetPerfPoint)) {
                        return true;
                    }
                }

                // We had performance point data but none met the specified streaming settings
                return false;
            }

            // Fall-through to try the Android M API if there's no performance point data
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                // We'll ask the decoder what it can do for us at this resolution and see if our
                // requested frame rate falls below or inside the range of achievable frame rates.
                Range<Double> fpsRange = caps.getAchievableFrameRatesFor(prefs.width, prefs.height);
                if (fpsRange != null) {
                    return prefs.fps <= fpsRange.getUpper();
                }

                // Fall-through to try the Android L API if there's no performance point data
            } catch (IllegalArgumentException e) {
                // Video size not supported at any frame rate
                return false;
            }
        }

        // As a last resort, we will use areSizeAndRateSupported() which is explicitly NOT a
        // performance metric, but it can work at least for the purpose of determining if
        // the codec is going to die when given a stream with the specified settings.
        return caps.areSizeAndRateSupported(prefs.width, prefs.height, prefs.fps);
    }

    private boolean decoderCanMeetPerformancePointWithHevcAndNotAvc(MediaCodecInfo hevcDecoderInfo, MediaCodecInfo avcDecoderInfo, PreferenceConfiguration prefs) {
        MediaCodecInfo.VideoCapabilities avcCaps = avcDecoderInfo.getCapabilitiesForType("video/avc").getVideoCapabilities();
        MediaCodecInfo.VideoCapabilities hevcCaps = hevcDecoderInfo.getCapabilitiesForType("video/hevc").getVideoCapabilities();

        return !decoderCanMeetPerformancePoint(avcCaps, prefs) && decoderCanMeetPerformancePoint(hevcCaps, prefs);
    }

    private boolean decoderCanMeetPerformancePointWithAv1AndNotHevc(MediaCodecInfo av1DecoderInfo, MediaCodecInfo hevcDecoderInfo, PreferenceConfiguration prefs) {
        MediaCodecInfo.VideoCapabilities av1Caps = av1DecoderInfo.getCapabilitiesForType("video/av01").getVideoCapabilities();
        MediaCodecInfo.VideoCapabilities hevcCaps = hevcDecoderInfo.getCapabilitiesForType("video/hevc").getVideoCapabilities();

        return !decoderCanMeetPerformancePoint(hevcCaps, prefs) && decoderCanMeetPerformancePoint(av1Caps, prefs);
    }

    private boolean decoderCanMeetPerformancePointWithAv1AndNotAvc(MediaCodecInfo av1DecoderInfo, MediaCodecInfo avcDecoderInfo, PreferenceConfiguration prefs) {
        MediaCodecInfo.VideoCapabilities avcCaps = avcDecoderInfo.getCapabilitiesForType("video/avc").getVideoCapabilities();
        MediaCodecInfo.VideoCapabilities av1Caps = av1DecoderInfo.getCapabilitiesForType("video/av01").getVideoCapabilities();

        return !decoderCanMeetPerformancePoint(avcCaps, prefs) && decoderCanMeetPerformancePoint(av1Caps, prefs);
    }

    private MediaCodecInfo findHevcDecoder(PreferenceConfiguration prefs, boolean meteredNetwork, boolean requestedHdr) {
        // Don't return anything if H.264 is forced
        if (prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_H264) {
            return null;
        }

        // We don't try the first HEVC decoder. We'd rather fall back to hardware accelerated AVC instead
        //
        // We need HEVC Main profile, so we could pass that constant to findProbableSafeDecoder, however
        // some decoders (at least Qualcomm's Snapdragon 805) don't properly report support
        // for even required levels of HEVC.
        MediaCodecInfo hevcDecoderInfo = MediaCodecHelper.findProbableSafeDecoder("video/hevc", -1);
        if (hevcDecoderInfo != null) {
            if (!MediaCodecHelper.decoderIsWhitelistedForHevc(hevcDecoderInfo)) {
                LimeLog.info("Found HEVC decoder, but it's not whitelisted - "+hevcDecoderInfo.getName());

                // Force HEVC enabled if the user asked for it
                if (prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_HEVC) {
                    LimeLog.info("Forcing HEVC enabled despite non-whitelisted decoder");
                }
                // HDR implies HEVC forced on, since HEVCMain10HDR10 is required for HDR.
                else if (requestedHdr) {
                    LimeLog.info("Forcing HEVC enabled for HDR streaming");
                }
                // > 4K streaming also requires HEVC, so force it on there too.
                else if (prefs.width > 4096 || prefs.height > 4096) {
                    LimeLog.info("Forcing HEVC enabled for over 4K streaming");
                }
                // Use HEVC if the H.264 decoder is unable to meet the performance point
                else if (avcDecoder != null && decoderCanMeetPerformancePointWithHevcAndNotAvc(hevcDecoderInfo, avcDecoder, prefs)) {
                    LimeLog.info("Using non-whitelisted HEVC decoder to meet performance point");
                }
                else {
                    return null;
                }
            }
        }

        return hevcDecoderInfo;
    }

    private MediaCodecInfo findAv1Decoder(PreferenceConfiguration prefs) {
        // For now, don't use AV1 unless explicitly requested
        if (prefs.videoFormat != PreferenceConfiguration.FormatOption.FORCE_AV1) {
            return null;
        }

        MediaCodecInfo decoderInfo = MediaCodecHelper.findProbableSafeDecoder("video/av01", -1);
        if (decoderInfo != null) {
            if (!MediaCodecHelper.isDecoderWhitelistedForAv1(decoderInfo)) {
                LimeLog.info("Found AV1 decoder, but it's not whitelisted - "+decoderInfo.getName());

                // Force HEVC enabled if the user asked for it
                if (prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_AV1) {
                    LimeLog.info("Forcing AV1 enabled despite non-whitelisted decoder");
                }
                // Use AV1 if the HEVC decoder is unable to meet the performance point
                else if (hevcDecoder != null && decoderCanMeetPerformancePointWithAv1AndNotHevc(decoderInfo, hevcDecoder, prefs)) {
                    LimeLog.info("Using non-whitelisted AV1 decoder to meet performance point");
                }
                // Use AV1 if the H.264 decoder is unable to meet the performance point and we have no HEVC decoder
                else if (hevcDecoder == null && decoderCanMeetPerformancePointWithAv1AndNotAvc(decoderInfo, avcDecoder, prefs)) {
                    LimeLog.info("Using non-whitelisted AV1 decoder to meet performance point");
                }
                else {
                    return null;
                }
            }
        }

        return decoderInfo;
    }

    public void setRenderTarget(SurfaceHolder renderTarget) {
        this.renderTarget = renderTarget;
    }

    public MediaCodecDecoderRenderer(Activity activity, PreferenceConfiguration prefs,
                                     CrashListener crashListener, int consecutiveCrashCount,
                                     boolean meteredData, boolean requestedHdr,
                                     String glRenderer, PerfOverlayListener perfListener) {
        //dumpDecoders();

        this.context = activity;
        this.activity = activity;
        this.prefs = prefs;
        this.crashListener = crashListener;
        this.consecutiveCrashCount = consecutiveCrashCount;
        this.glRenderer = glRenderer;
        this.perfListener = perfListener;

        // Decide on the driver before anything probes Vulkan, since the loader is opened once
        VulkanRendererBridge.configureCustomDriver(context,
                prefs.customVulkanDriver ? prefs.customVulkanDriverPath : null, prefs.customVulkanDriverSha256);

        // The Vulkan renderer is experimental, so Automatic keeps the direct renderer for now.
        // It needs Android 10 for the NDK image reader and Choreographer APIs it uses.
        wantVulkan = prefs.videoRenderer == PreferenceConfiguration.VideoRendererOption.VULKAN &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                VulkanRendererBridge.isSupported();
        if (prefs.videoRenderer == PreferenceConfiguration.VideoRendererOption.VULKAN && !wantVulkan) {
            LimeLog.warning("Vulkan renderer unsupported on this device; using the direct renderer");
        }

        // Only used if the direct renderer ends up in use
        if (PreferenceConfiguration.isHostTimedPacing(prefs.framePacing)) {
            int jb = prefs.framePacing == PreferenceConfiguration.FRAME_PACING_MIBOX_60HZ
                    ? PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY : prefs.jitterBuffer;
            hostFrameTimeline = new HostFrameTimeline(getDisplayRefreshRate(), jb,
                    prefs.framePacing == PreferenceConfiguration.FRAME_PACING_MIBOX_60HZ);
        }

        this.activeWindowVideoStats = new VideoStats();
        this.lastWindowVideoStats = new VideoStats();
        this.globalVideoStats = new VideoStats();

        avcDecoder = findAvcDecoder();
        if (avcDecoder != null) {
            LimeLog.info("Selected AVC decoder: "+avcDecoder.getName());
        }
        else {
            LimeLog.warning("No AVC decoder found");
        }

        hevcDecoder = findHevcDecoder(prefs, meteredData, requestedHdr);
        if (hevcDecoder != null) {
            LimeLog.info("Selected HEVC decoder: "+hevcDecoder.getName());
        }
        else {
            LimeLog.info("No HEVC decoder found");
        }

        av1Decoder = findAv1Decoder(prefs);
        if (av1Decoder != null) {
            LimeLog.info("Selected AV1 decoder: "+av1Decoder.getName());
        }
        else {
            LimeLog.info("No AV1 decoder found");
        }

        // Set attributes that are queried in getCapabilities(). This must be done here
        // because getCapabilities() may be called before setup() in current versions of the common
        // library. The limitation of this is that we don't know whether we're using HEVC or AVC.
        int avcOptimalSlicesPerFrame = 0;
        int hevcOptimalSlicesPerFrame = 0;
        int av1OptimalSlicesPerFrame = 0;
        if (avcDecoder != null) {
            directSubmit = MediaCodecHelper.decoderCanDirectSubmit(avcDecoder.getName());
            refFrameInvalidationAvc = MediaCodecHelper.decoderSupportsRefFrameInvalidationAvc(avcDecoder.getName(), prefs.height);
            avcOptimalSlicesPerFrame = MediaCodecHelper.getDecoderOptimalSlicesPerFrame(avcDecoder.getName());

            if (directSubmit) {
                LimeLog.info("Decoder "+avcDecoder.getName()+" will use direct submit");
            }
            if (refFrameInvalidationAvc) {
                LimeLog.info("Decoder "+avcDecoder.getName()+" will use reference frame invalidation for AVC");
            }
            LimeLog.info("Decoder "+avcDecoder.getName()+" wants "+avcOptimalSlicesPerFrame+" slices per frame");
        }

        if (hevcDecoder != null) {
            boolean hevcDirectSubmit = MediaCodecHelper.decoderCanDirectSubmit(hevcDecoder.getName());
            if (hevcDirectSubmit) {
                LimeLog.info("Decoder "+hevcDecoder.getName()+" will use direct submit");
            }
            if (avcDecoder == null || prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_HEVC) {
                directSubmit = hevcDirectSubmit;
            }
            else if (prefs.videoFormat != PreferenceConfiguration.FormatOption.FORCE_H264) {
                directSubmit = directSubmit && hevcDirectSubmit;
            }

            refFrameInvalidationHevc = MediaCodecHelper.decoderSupportsRefFrameInvalidationHevc(hevcDecoder);
            hevcOptimalSlicesPerFrame = MediaCodecHelper.getDecoderOptimalSlicesPerFrame(hevcDecoder.getName());

            if (refFrameInvalidationHevc) {
                LimeLog.info("Decoder "+hevcDecoder.getName()+" will use reference frame invalidation for HEVC");
            }

            LimeLog.info("Decoder "+hevcDecoder.getName()+" wants "+hevcOptimalSlicesPerFrame+" slices per frame");
        }

        if (av1Decoder != null) {
            if (prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_AV1) {
                directSubmit = MediaCodecHelper.decoderCanDirectSubmit(av1Decoder.getName());
            }

            refFrameInvalidationAv1 = MediaCodecHelper.decoderSupportsRefFrameInvalidationAv1(av1Decoder);
            av1OptimalSlicesPerFrame = MediaCodecHelper.getDecoderOptimalSlicesPerFrame(av1Decoder.getName());

            if (refFrameInvalidationAv1) {
                LimeLog.info("Decoder "+av1Decoder.getName()+" will use reference frame invalidation for AV1");
            }

            LimeLog.info("Decoder "+av1Decoder.getName()+" wants "+av1OptimalSlicesPerFrame+" slices per frame");
        }

        // Direct submit hands frames over on the receive thread, which for MediaCodec is just
        // queuing a buffer. PyroWave decodes, and may even present, as frames are handed over,
        // and that would keep the receive thread from draining the socket: packets overflow and
        // whole frames are lost. getCapabilities() comes before the codec is known, so this
        // goes by whether PyroWave was asked for.
        if (directSubmit && prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE &&
                isPyrowaveSupported()) {
            directSubmit = false;
            LimeLog.info("Not using direct submit, since the stream may be PyroWave");
        }

        // Direct presentation can still use the native VideoDec thread. A codec stall
        // must not stop VideoRecv from draining the UDP socket during the next burst.
        separateBoxInput = useSeparateBoxInput(prefs);
        boxRecovery = separateBoxInput;
        if (separateBoxInput) {
            directSubmit = false;
            LimeLog.info("Mi Box 60 Hz: separate video receive and decoder input");
        }
        overlayWorker = separateBoxInput ? newOverlayWorker() : null;

        // Use the largest slices per frame preference across the candidate decoders
        optimalSlicesPerFrame = (byte)Math.max(avcOptimalSlicesPerFrame, Math.max(hevcOptimalSlicesPerFrame, av1OptimalSlicesPerFrame));
        LimeLog.info("Requesting "+optimalSlicesPerFrame+" slices per frame");

        if (consecutiveCrashCount % 2 == 1) {
            refFrameInvalidationAvc = refFrameInvalidationHevc = false;
            LimeLog.warning("Disabling RFI due to previous crash");
        }
    }

    public boolean isHevcSupported() {
        return hevcDecoder != null;
    }

    public boolean isAvcSupported() {
        return avcDecoder != null;
    }

    public static boolean isHevcHdrProfileSupported(int profile, int sdkInt) {
        return (sdkInt >= Build.VERSION_CODES.N && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                        profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10) ||
                (sdkInt >= Build.VERSION_CODES.Q && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus);
    }

    public static boolean isAv1HdrProfileSupported(int profile, int sdkInt, boolean allowGenericMain10) {
        if (sdkInt < Build.VERSION_CODES.Q || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return false;
        }
        return profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10 ||
                profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10Plus ||
                (allowGenericMain10 && profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10);
    }

    public boolean isHevcMain10Hdr10Supported() {
        if (hevcDecoder == null) {
            return false;
        }

        // TODO: Temporarily force HDR on so we can get 10-bit SDR (need to add a preference for this)
        if (prefs.enableHdr) {
            return true;
        }

        for (MediaCodecInfo.CodecProfileLevel profileLevel : hevcDecoder.getCapabilitiesForType("video/hevc").profileLevels) {
            if (isHevcHdrProfileSupported(profileLevel.profile, Build.VERSION.SDK_INT)) {
                LimeLog.info("HEVC decoder "+hevcDecoder.getName()+" supports HEVC Main10 HDR10/HDR10+");
                return true;
            }
        }

        return false;
    }

    // The renderer the stream will use: "Vulkan" or "Direct". Vulkan can still fall back to
    // direct if it fails to start when the decoder is set up.
    public String getRendererName() {
        return wantVulkan || vulkanRenderer != null ? "Vulkan" : "Direct";
    }

    public boolean isAv1Supported() {
        return av1Decoder != null;
    }

    // PyroWave decodes in the Vulkan renderer, whichever renderer is selected for other codecs
    public boolean isPyrowaveSupported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && VulkanRendererBridge.isPyrowaveSupported();
    }

    public boolean isAv1Main10Supported() {
        if (av1Decoder == null) {
            return false;
        }

        boolean allowGenericMain10 = prefs.enableHdr && prefs.hdrCompatMode;
        for (MediaCodecInfo.CodecProfileLevel profileLevel : av1Decoder.getCapabilitiesForType("video/av01").profileLevels) {
            if (isAv1HdrProfileSupported(profileLevel.profile, Build.VERSION.SDK_INT, allowGenericMain10)) {
                LimeLog.info("AV1 decoder "+av1Decoder.getName()+" supports AV1 Main 10 HDR");
                return true;
            }
        }

        return false;
    }

    public int getPreferredColorSpace() {
        // Default to Rec 709 which is probably better supported on modern devices.
        //
        // We are sticking to Rec 601 on older devices unless the device has an HEVC decoder
        // to avoid possible regressions (and they are < 5% of installed devices). If we have
        // an HEVC decoder, we will use Rec 709 (even for H.264) since we can't choose a
        // colorspace by codec (and it's probably safe to say a SoC with HEVC decoding is
        // plenty modern enough to handle H.264 VUI colorspace info).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O || hevcDecoder != null || av1Decoder != null) {
            return MoonBridge.COLORSPACE_REC_709;
        }
        else {
            return MoonBridge.COLORSPACE_REC_601;
        }
    }

    public int getPreferredColorRange() {
        if (prefs.fullRange) {
            return MoonBridge.COLOR_RANGE_FULL;
        }
        else {
            return MoonBridge.COLOR_RANGE_LIMITED;
        }
    }

    public void notifyVideoForeground() {
        foreground = true;
    }

    public void notifyVideoBackground() {
        foreground = false;
    }

    public int getActiveVideoFormat() {
        return this.videoFormat;
    }

    public void setDirectOutputGeometry(int surfaceWidth, int surfaceHeight, int screenWidth, int screenHeight) {
        if (surfaceWidth > 0 && surfaceHeight > 0) {
            directOutputGeometry = context.getString(R.string.perf_overlay_direct_output,
                    surfaceWidth, surfaceHeight, screenWidth, screenHeight);
        }
    }

    private MediaFormat createBaseMediaFormat(String mimeType) {
        MediaFormat videoFormat = MediaFormat.createVideoFormat(mimeType, initialWidth, initialHeight);

        // Avoid setting KEY_FRAME_RATE on Lollipop and earlier to reduce compatibility risk
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            videoFormat.setInteger(MediaFormat.KEY_FRAME_RATE, refreshRate);
        }

        // Populate keys for adaptive playback
        if (adaptivePlayback) {
            videoFormat.setInteger(MediaFormat.KEY_MAX_WIDTH, initialWidth);
            videoFormat.setInteger(MediaFormat.KEY_MAX_HEIGHT, initialHeight);
        }

        // Android 7.0 adds color options to the MediaFormat
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            videoFormat.setInteger(MediaFormat.KEY_COLOR_RANGE,
                    getPreferredColorRange() == MoonBridge.COLOR_RANGE_FULL ?
                    MediaFormat.COLOR_RANGE_FULL : MediaFormat.COLOR_RANGE_LIMITED);

            // If the stream is HDR-capable, the decoder will detect transitions in color standards
            // rather than us hardcoding them into the MediaFormat.
            if ((getActiveVideoFormat() & MoonBridge.VIDEO_FORMAT_MASK_10BIT) == 0) {
                // Set color format keys when not in HDR mode, since we know they won't change
                videoFormat.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                switch (getPreferredColorSpace()) {
                    case MoonBridge.COLORSPACE_REC_601:
                        videoFormat.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC);
                        break;
                    case MoonBridge.COLORSPACE_REC_709:
                        videoFormat.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
                        break;
                    case MoonBridge.COLORSPACE_REC_2020:
                        videoFormat.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020);
                        break;
                }
            }
        }

        return videoFormat;
    }

    private float getDisplayRefreshRate() {
        return activity.getWindowManager().getDefaultDisplay().getRefreshRate();
    }

    // App-specific external storage, which adb can pull from without root:
    // /sdcard/Android/data/<package>/files/pacer-traces
    private String getPacerTraceDirectory() {
        java.io.File directory = activity.getExternalFilesDir("pacer-traces");
        return directory != null ? directory.getAbsolutePath() : null;
    }

    private VulkanRendererBridge createVulkanRenderer(Surface outputSurface) {
        int ditherMode;
        switch (prefs.spatialDithering) {
            case LOW:
                ditherMode = 1;
                break;
            case HIGH:
                ditherMode = 2;
                break;
            default:
                ditherMode = 0;
                break;
        }

        int sharpenMode;
        switch (prefs.vulkanSharpening) {
            case BALANCED:
                sharpenMode = 1;
                break;
            case CRISP:
                sharpenMode = 2;
                break;
            default:
                sharpenMode = 0;
                break;
        }

        VulkanRendererBridge renderer = VulkanRendererBridge.create(outputSurface,
                initialWidth, initialHeight, refreshRate, prefs.framePacing, prefs.jitterBuffer, ditherMode,
                sharpenMode, getPreferredColorSpace(),
                getPreferredColorRange() == MoonBridge.COLOR_RANGE_FULL,
                (videoFormat & MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0,
                pyrowave, pyrowaveCenterChroma, prefs.pyrowaveLateFrames, getDisplayRefreshRate(),
                getPacerTraceDirectory());
        if (renderer != null) {
            LimeLog.info("Using Vulkan renderer");
            if (currentHdrMetadata != null) {
                renderer.setHdrMode(true, currentHdrMetadata);
            }
            // Only PyroWave runs on the custom driver; the MediaCodec path uses the system one
            if (pyrowave && prefs.customVulkanDriver && prefs.customVulkanDriverToast &&
                    VulkanRendererBridge.isCustomDriverActive()) {
                final String name = VulkanRendererBridge.getCustomDriverName();
                final String sha256 = VulkanRendererBridge.getCustomDriverSha256();
                final String message = activity.getString(R.string.custom_vulkan_driver_loaded,
                        name != null ? name : "custom driver",
                        sha256 != null ? sha256.substring(0, Math.min(16, sha256.length())) : "?");
                activity.runOnUiThread(() -> Toast.makeText(activity, message, Toast.LENGTH_LONG).show());
            }
        }
        return renderer;
    }

    private void configureAndStartDecoder(MediaFormat format) {
        // Set HDR metadata if present
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (currentHdrMetadata != null) {
                ByteBuffer hdrStaticInfo = ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN);
                ByteBuffer hdrMetadata = ByteBuffer.wrap(currentHdrMetadata).order(ByteOrder.LITTLE_ENDIAN);

                // Create a HDMI Dynamic Range and Mastering InfoFrame as defined by CTA-861.3
                hdrStaticInfo.put((byte) 0); // Metadata type
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // RX
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // RY
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // GX
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // GY
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // BX
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // BY
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // White X
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // White Y
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // Max mastering luminance
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // Min mastering luminance
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // Max content luminance
                hdrStaticInfo.putShort(hdrMetadata.getShort()); // Max frame average luminance

                hdrStaticInfo.rewind();
                format.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO, hdrStaticInfo);
            }
            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                format.removeKey(MediaFormat.KEY_HDR_STATIC_INFO);
            }
        }

        LimeLog.info("Configuring with format: "+format);

        Surface outputSurface = renderTarget.getSurface();

        // The Vulkan renderer lives as long as this object, so a decoder restart (for codec
        // recovery or an HDR change) renders into the same surface
        if (wantVulkan && vulkanRenderer == null) {
            vulkanRenderer = createVulkanRenderer(outputSurface);
            if (vulkanRenderer == null) {
                LimeLog.warning("Vulkan renderer failed to start; using the direct renderer");
                wantVulkan = false;
            }
        }

        Surface decoderSurface = vulkanRenderer != null ? vulkanRenderer.getDecoderSurface() : outputSurface;

        useAsyncCodec = false;
        if (prefs.asyncDecode && !asyncRejectedByCodec &&
                supportsAsyncDecode(prefs.framePacing, vulkanRenderer != null, Build.VERSION.SDK_INT)) {
            asyncCodec.setPreferLowerDelays(usesAsyncLfr(prefs.asyncLfr, prefs.framePacing));
            useAsyncCodec = asyncCodec.attachIfNeeded(videoDecoder, Process.THREAD_PRIORITY_URGENT_DISPLAY,
                    asyncCallbacks, asyncOutputRelease);
            if (!useAsyncCodec) {
                asyncRejectedByCodec = true;
                LimeLog.warning("Async callback unavailable, using synchronous decode");
            }
        }

        try {
            configureAndStartMediaCodec(format, decoderSurface, outputSurface);
        } catch (IllegalArgumentException | IllegalStateException e) {
            if (!useAsyncCodec) throw e;
            LimeLog.warning("Codec rejected async setup, retrying synchronously: " + e);
            detachAsyncCodec();
            useAsyncCodec = false;
            asyncRejectedByCodec = true;
            videoDecoder.reset();
            configureAndStartMediaCodec(format, decoderSurface, outputSurface);
        }

        MediaCodecHelper.applyLowLatencyAfterStart(videoDecoder);
        if (useAsyncCodec) {
            LimeLog.info("Async decode enabled" + (usesAsyncLfr(prefs.asyncLfr, prefs.framePacing) ? " with LFR" : ""));
        }
        surfacePacingStats = null;
        surfaceListenerRequested = false;
        updateSurfaceListener();
    }

    // Only the codec setup and output threads change the listener. The UI just publishes
    // the new preference. Avoid callbacks while the HUD is off and discard old samples.
    private boolean surfaceListenerRequested;

    private void updateSurfaceListener() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || USE_FRAME_RENDER_TIME ||
                vulkanRenderer != null || hostFrameTimeline == null) return;
        BoxTrace boxTrace = trace();
        boolean requested = boxTrace != null || (prefs.enablePerfOverlay && !prefs.enablePerfOverlayLite);
        if (requested == surfaceListenerRequested) return;
        surfaceListenerRequested = requested;
        surfacePacingStats = null;
        if (boxTrace != null) boxTrace.breakSurface();
        try {
            if (!requested) {
                videoDecoder.setOnFrameRenderedListener(null, null);
                return;
            }
            PacingStats surface = new PacingStats();
            videoDecoder.setOnFrameRenderedListener((codec, ptsUs, renderedNs) -> {
                if (ptsUs != Long.MAX_VALUE && surface == surfacePacingStats) {
                    surface.recordPresent(renderedNs);
                    BoxTrace current = trace();
                    if (current != null) current.presented(ptsUs, renderedNs);
                }
            }, null);
            surfacePacingStats = surface;
        } catch (IllegalStateException | IllegalArgumentException e) {
            // An unsupported metric must not interrupt playback or retry on every frame.
            LimeLog.warning("Surface timing unavailable: " + e);
        }
    }

    static boolean useSeparateBoxInput(PreferenceConfiguration config) {
        return config.framePacing == PreferenceConfiguration.FRAME_PACING_MIBOX_60HZ &&
                config.videoRenderer == PreferenceConfiguration.VideoRendererOption.DIRECT &&
                config.width == 1920 && config.height == 1080 && config.fps == 60 &&
                config.warpFactor == 1 && config.videoFormat != PreferenceConfiguration.FormatOption.FORCE_PYROWAVE;
    }

    // No pending work and no caller-runs fallback. Skip a stale HUD tick if the previous
    // sample is still busy. The worker exits automatically when the panel is hidden.
    static ThreadPoolExecutor newOverlayWorker() {
        return new ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS, new SynchronousQueue<>(),
                task -> new Thread(() -> {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    task.run();
                }, "MiWire-HUD"), new ThreadPoolExecutor.DiscardPolicy());
    }

    static boolean supportsAsyncDecode(int framePacing, boolean vulkan, int sdk) {
        return sdk >= Build.VERSION_CODES.M && !vulkan &&
                framePacing != PreferenceConfiguration.FRAME_PACING_HOST_TIMED;
    }

    static boolean usesAsyncLfr(boolean enabled, int framePacing) {
        return enabled && !PreferenceConfiguration.isHostTimedPacing(framePacing);
    }

    private void configureAndStartMediaCodec(MediaFormat format, Surface decoderSurface, Surface outputSurface) {
        videoDecoder.configure(format, decoderSurface, null, 0);

        // The stream's frame rate on the surface, for the direct renderer. The Vulkan renderer paces
        // frames against the display's full refresh rate, which Game asks for: at the stream's
        // rate, a 60 FPS stream on a 120 Hz display drops the display to 60 Hz, and every vsync
        // of present delay costs twice as much.
        if (vulkanRenderer == null) {
            try { applySurfaceFrameRate(outputSurface, this.refreshRate); } catch (Throwable ignored) {};
        }

        configuredFormat = format;

        // After reconfiguration, we must resubmit CSD buffers
        submittedCsd = false;
        vpsBuffers.clear();
        spsBuffers.clear();
        ppsBuffers.clear();

        inputFormat = videoDecoder.getInputFormat();
        LimeLog.info("Input format: " + inputFormat);
        videoDecoder.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT);
        videoDecoder.start();
    }

    private boolean tryConfigureDecoder(MediaCodecInfo selectedDecoderInfo, MediaFormat format, boolean throwOnCodecError) {
        boolean configured = false;
        try {
            videoDecoder = MediaCodec.createByCodecName(selectedDecoderInfo.getName());
            configureAndStartDecoder(format);
            LimeLog.info("Using codec " + selectedDecoderInfo.getName() + " for hardware decoding " + format.getString(MediaFormat.KEY_MIME));
            configured = true;
        } catch (IllegalArgumentException e) {
            e.printStackTrace();
            if (throwOnCodecError) {
                throw e;
            }
        } catch (IllegalStateException e) {
            e.printStackTrace();
            if (throwOnCodecError) {
                throw e;
            }
        } catch (IOException e) {
            e.printStackTrace();
            if (throwOnCodecError) {
                throw new RuntimeException(e);
            }
        } finally {
            if (!configured && videoDecoder != null) {
                detachAsyncCodec();
                useAsyncCodec = false;
                videoDecoder.release();
                videoDecoder = null;
            }
        }
        return configured;
    }

    public int initializeDecoder(boolean throwOnCodecError) {
        String mimeType;
        MediaCodecInfo selectedDecoderInfo;

        if ((videoFormat & MoonBridge.VIDEO_FORMAT_MASK_H264) != 0) {
            mimeType = "video/avc";
            selectedDecoderInfo = avcDecoder;

            if (avcDecoder == null) {
                LimeLog.severe("No available AVC decoder!");
                return -1;
            }

            if (initialWidth > 4096 || initialHeight > 4096) {
                LimeLog.severe("> 4K streaming only supported on HEVC");
                return -1;
            }

            // These fixups only apply to H264 decoders
            needsSpsBitstreamFixup = MediaCodecHelper.decoderNeedsSpsBitstreamRestrictions(selectedDecoderInfo.getName());
            needsBaselineSpsHack = MediaCodecHelper.decoderNeedsBaselineSpsHack(selectedDecoderInfo.getName());
            constrainedHighProfile = MediaCodecHelper.decoderNeedsConstrainedHighProfile(selectedDecoderInfo.getName());
            isExynos4 = MediaCodecHelper.isExynos4Device();
            if (needsSpsBitstreamFixup) {
                LimeLog.info("Decoder "+selectedDecoderInfo.getName()+" needs SPS bitstream restrictions fixup");
            }
            if (needsBaselineSpsHack) {
                LimeLog.info("Decoder "+selectedDecoderInfo.getName()+" needs baseline SPS hack");
            }
            if (constrainedHighProfile) {
                LimeLog.info("Decoder "+selectedDecoderInfo.getName()+" needs constrained high profile");
            }
            if (isExynos4) {
                LimeLog.info("Decoder "+selectedDecoderInfo.getName()+" is on Exynos 4");
            }

            refFrameInvalidationActive = refFrameInvalidationAvc;
        }
        else if ((videoFormat & MoonBridge.VIDEO_FORMAT_MASK_H265) != 0) {
            mimeType = "video/hevc";
            selectedDecoderInfo = hevcDecoder;

            if (hevcDecoder == null) {
                LimeLog.severe("No available HEVC decoder!");
                return -2;
            }

            refFrameInvalidationActive = refFrameInvalidationHevc;
        }
        else if ((videoFormat & MoonBridge.VIDEO_FORMAT_MASK_AV1) != 0) {
            mimeType = "video/av01";
            selectedDecoderInfo = av1Decoder;

            if (av1Decoder == null) {
                LimeLog.severe("No available AV1 decoder!");
                return -2;
            }

            refFrameInvalidationActive = refFrameInvalidationAv1;
        }
        else {
            // Unknown format
            LimeLog.severe("Unknown format");
            return -3;
        }

        adaptivePlayback = MediaCodecHelper.decoderSupportsAdaptivePlayback(selectedDecoderInfo, mimeType);
        fusedIdrFrame = MediaCodecHelper.decoderSupportsFusedIdrFrame(selectedDecoderInfo, mimeType);

        MediaCodecHelper.resetLog();
        requestedMaxInputSize = DecoderInputBufferSizing.initialInputBufferSize(
                mimeType, initialWidth, initialHeight, prefs.bitrate);

        for (int tryNumber = 0;; tryNumber++) {
            LimeLog.info("Decoder configuration try: "+tryNumber);

            MediaFormat mediaFormat = createBaseMediaFormat(mimeType);
            if (tryNumber == 0 && requestedMaxInputSize > 0) {
                mediaFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, requestedMaxInputSize);
            }

            // This will try low latency options until we find one that works (or we give up).
            boolean newFormat = MediaCodecHelper.setDecoderLowLatencyOptions(mediaFormat, selectedDecoderInfo, prefs.enableUltraLowLatency, tryNumber);

            // Throw the underlying codec exception on the last attempt if the caller requested it
            if (tryConfigureDecoder(selectedDecoderInfo, mediaFormat, !newFormat && throwOnCodecError)) {
                // Success!
                break;
            }

            if (!newFormat) {
                // We couldn't even configure a decoder without any low latency options
                return -5;
            }
        }

        LimeLog.info(MediaCodecHelper.getMediaFormatLog());

        if (USE_FRAME_RENDER_TIME && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            videoDecoder.setOnFrameRenderedListener(new MediaCodec.OnFrameRenderedListener() {
                @Override
                public void onFrameRendered(MediaCodec mediaCodec, long presentationTimeUs, long renderTimeNanos) {
                    long delta = (renderTimeNanos / 1000000L) - (presentationTimeUs / 1000);
                    if (delta >= 0 && delta < 1000) {
                        if (USE_FRAME_RENDER_TIME) {
                            activeWindowVideoStats.totalTimeUs += delta * 1000L;
                        }
                    }
                }
            }, null);
        }

        return 0;
    }

    @Override
    public int setup(int format, int width, int height, int redrawRate) {
        this.initialWidth = width;
        this.initialHeight = height;
        this.videoFormat = format;
        this.refreshRate = redrawRate;

        if ((format & MoonBridge.VIDEO_FORMAT_MASK_PYROWAVE) != 0) {
            return setupPyrowave();
        }

        return initializeDecoder(false);
    }

    private int setupPyrowave() {
        pyrowave = true;

        // Only the nonary host says which PyroWave it encodes with, and it sites 4:2:0 chroma at
        // the center
        String bitstreamId = MoonBridge.getHostPyroWaveBitstreamId();
        pyrowaveCenterChroma = bitstreamId != null && !bitstreamId.isEmpty();
        if (pyrowaveCenterChroma) {
            LimeLog.info("PyroWave host bitstream revision: " + bitstreamId);
        }

        Surface outputSurface = renderTarget.getSurface();
        vulkanRenderer = createVulkanRenderer(outputSurface);
        if (vulkanRenderer == null) {
            LimeLog.severe("PyroWave decoding failed to start");
            return -4;
        }
        LimeLog.info("Decoding PyroWave in the Vulkan renderer");
        return 0;
    }

    static boolean choreographerUsesCodec(boolean threadStarted, int framePacing) {
        return threadStarted && framePacing == PreferenceConfiguration.FRAME_PACING_BALANCED;
    }

    // All threads that interact with the MediaCodec instance must call this function regularly!
    private boolean doCodecRecoveryIfRequired(int quiescenceFlag) {
        // NB: We cannot check 'stopping' here because we could end up bailing in a partially
        // quiesced state that will cause the quiesced threads to never wake up.
        if (codecRecoveryType.get() == CR_RECOVERY_TYPE_NONE) {
            // Common case
            return false;
        }

        // We need some sort of recovery, so quiesce all threads before starting that
        synchronized (codecRecoveryMonitor) {
            if (codecRecoveryType.get() == CR_RECOVERY_TYPE_NONE) {
                return false;
            }
            if (!choreographerUsesCodec(choreographerHandlerThread != null, prefs.framePacing)) {
                // The direct Mi Box VSYNC sampler only reads display timing.
                codecRecoveryThreadQuiescedFlags |= CR_FLAG_CHOREOGRAPHER;
            }

            codecRecoveryThreadQuiescedFlags |= quiescenceFlag;

            // This is the final thread to quiesce, so let's perform the codec recovery now.
            if (codecRecoveryThreadQuiescedFlags == CR_FLAG_ALL) {
                // Input and output buffers are invalidated by stop() and reset().
                nextInputBuffer = null;
                nextInputBufferIndex = -1;
                outputBufferQueue.clear();
                submissionTimes.clear();
                if (separateBoxInput && hostFrameTimeline != null) {
                    hostFrameTimeline.reset();
                    boxCadence.reset();
                    displayClock.reset();
                }
                boolean flushed = false;

                // Async decode: drop the buffer indices the callbacks queued, as Artemide does
                if (useAsyncCodec) {
                    try { asyncCodec.quiesceAndRelease(videoDecoder, asyncOutputRelease); } catch (Throwable ignored) { }
                }

                // If we just need a flush, do so now with all threads quiesced.
                if (codecRecoveryType.get() == CR_RECOVERY_TYPE_FLUSH) {
                    LimeLog.warning("Flushing decoder");
                    try {
                        videoDecoder.flush();

                        // In async mode the codec only resumes its callbacks after start(). The
                        // adapter takes buffers again only from then, so none from before the
                        // flush is handed out.
                        if (useAsyncCodec) {
                            asyncCodec.resumeAfterFlush();
                            videoDecoder.start();
                        }
                        flushed = true;
                        codecRecoveryType.set(CR_RECOVERY_TYPE_NONE);
                    } catch (IllegalStateException e) {
                        e.printStackTrace();

                        // Something went wrong during the restart, let's use a bigger hammer
                        // and try a reset instead.
                        codecRecoveryType.set(CR_RECOVERY_TYPE_RESTART);
                    }
                }

                // We don't count flushes as codec recovery attempts
                if (codecRecoveryType.get() != CR_RECOVERY_TYPE_NONE) {
                    codecRecoveryAttempts++;
                    LimeLog.info("Codec recovery attempt: "+codecRecoveryAttempts);
                }

                // For "recoverable" exceptions, we can just stop, reconfigure, and restart.
                if (codecRecoveryType.get() == CR_RECOVERY_TYPE_RESTART) {
                    LimeLog.warning("Trying to restart decoder after CodecException");
                    try {
                        // stop() can silently drop async callbacks on some devices, so detach
                        // and let configureAndStartDecoder() install them again (from Artemide)
                        detachAsyncCodec();
                        videoDecoder.stop();
                        configureAndStartDecoder(configuredFormat);
                        codecRecoveryType.set(CR_RECOVERY_TYPE_NONE);
                    } catch (IllegalArgumentException e) {
                        e.printStackTrace();

                        // Our Surface is probably invalid, so just stop
                        stopping = true;
                        codecRecoveryType.set(CR_RECOVERY_TYPE_NONE);
                    } catch (IllegalStateException e) {
                        e.printStackTrace();

                        // Something went wrong during the restart, let's use a bigger hammer
                        // and try a reset instead.
                        codecRecoveryType.set(CR_RECOVERY_TYPE_RESET);
                    }
                }

                // For "non-recoverable" exceptions on L+, we can call reset() to recover
                // without having to recreate the entire decoder again.
                if (codecRecoveryType.get() == CR_RECOVERY_TYPE_RESET) {
                    LimeLog.warning("Trying to reset decoder after CodecException");
                    try {
                        // As above: reset() also clears async callbacks
                        detachAsyncCodec();
                        videoDecoder.reset();
                        configureAndStartDecoder(configuredFormat);
                        codecRecoveryType.set(CR_RECOVERY_TYPE_NONE);
                    } catch (IllegalArgumentException e) {
                        e.printStackTrace();

                        // Our Surface is probably invalid, so just stop
                        stopping = true;
                        codecRecoveryType.set(CR_RECOVERY_TYPE_NONE);
                    } catch (IllegalStateException e) {
                        e.printStackTrace();

                        // Something went wrong during the reset, we'll have to resort to
                        // releasing and recreating the decoder now.
                    }
                }

                // If we _still_ haven't managed to recover, go for the nuclear option and just
                // throw away the old decoder and reinitialize a new one from scratch.
                if (codecRecoveryType.get() == CR_RECOVERY_TYPE_RESET) {
                    LimeLog.warning("Trying to recreate decoder after CodecException");
                    detachAsyncCodec();
                    videoDecoder.release();

                    try {
                        int err = initializeDecoder(true);
                        if (err != 0) {
                            throw new IllegalStateException("Decoder reset failed: " + err);
                        }
                        codecRecoveryType.set(CR_RECOVERY_TYPE_NONE);
                    } catch (IllegalArgumentException e) {
                        e.printStackTrace();

                        // Our Surface is probably invalid, so just stop
                        stopping = true;
                        codecRecoveryType.set(CR_RECOVERY_TYPE_NONE);
                    } catch (IllegalStateException e) {
                        // If we failed to recover after all of these attempts, just crash
                        if (!reportedCrash) {
                            reportedCrash = true;
                            crashListener.notifyCrash(e);
                        }
                        throw new RendererException(this, e);
                    }
                }

                // Wake all quiesced threads and allow them to begin work again
                stallWatchdog.onRecovery(flushed, SystemClock.elapsedRealtime());
                codecRecoveryThreadQuiescedFlags = 0;
                codecRecoveryMonitor.notifyAll();
            }
            else {
                // If we haven't quiesced all threads yet, wait to be signalled after recovery.
                // The final thread to be quiesced will handle the codec recovery.
                while (codecRecoveryType.get() != CR_RECOVERY_TYPE_NONE) {
                    try {
                        LimeLog.info("Waiting to quiesce decoder threads: "+codecRecoveryThreadQuiescedFlags);
                        codecRecoveryMonitor.wait(1000);
                    } catch (InterruptedException e) {
                        e.printStackTrace();

                        // InterruptedException clears the thread's interrupt status. Since we can't
                        // handle that here, we will re-interrupt the thread to set the interrupt
                        // status back to true.
                        Thread.currentThread().interrupt();

                        break;
                    }
                }
            }
        }

        return true;
    }

    // Removes the async callbacks and releases what they queued; nothing to do in sync mode
    private void detachAsyncCodec() {
        if (useAsyncCodec) {
            try { asyncCodec.detach(videoDecoder, asyncOutputRelease); } catch (Throwable ignored) { }
        }
    }

    // Returns true if the exception is transient
    private boolean handleDecoderException(IllegalStateException e) {
        // Eat decoder exceptions if we're in the process of stopping
        if (stopping) {
            return false;
        }

        if (e instanceof CodecException) {
            CodecException codecExc = (CodecException) e;

            if (codecExc.isTransient()) {
                // We'll let transient exceptions go
                LimeLog.warning(codecExc.getDiagnosticInfo());
                return true;
            }

            LimeLog.severe(codecExc.getDiagnosticInfo());

            // We can attempt a recovery or reset at this stage to try to start decoding again
            if (codecRecoveryAttempts < CR_MAX_TRIES) {
                // If the exception is non-recoverable or we already require a reset, perform a reset.
                // If we have no prior unrecoverable failure, we will try a restart instead.
                if (codecExc.isRecoverable()) {
                    if (codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_NONE, CR_RECOVERY_TYPE_RESTART)) {
                        LimeLog.info("Decoder requires restart for recoverable CodecException");
                        e.printStackTrace();
                    }
                    else if (codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_FLUSH, CR_RECOVERY_TYPE_RESTART)) {
                        LimeLog.info("Decoder flush promoted to restart for recoverable CodecException");
                        e.printStackTrace();
                    }
                    else if (codecRecoveryType.get() != CR_RECOVERY_TYPE_RESET && codecRecoveryType.get() != CR_RECOVERY_TYPE_RESTART) {
                        throw new IllegalStateException("Unexpected codec recovery type: " + codecRecoveryType.get());
                    }
                }
                else if (!codecExc.isRecoverable()) {
                    if (codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_NONE, CR_RECOVERY_TYPE_RESET)) {
                        LimeLog.info("Decoder requires reset for non-recoverable CodecException");
                        e.printStackTrace();
                    }
                    else if (codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_FLUSH, CR_RECOVERY_TYPE_RESET)) {
                        LimeLog.info("Decoder flush promoted to reset for non-recoverable CodecException");
                        e.printStackTrace();
                    }
                    else if (codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_RESTART, CR_RECOVERY_TYPE_RESET)) {
                        LimeLog.info("Decoder restart promoted to reset for non-recoverable CodecException");
                        e.printStackTrace();
                    }
                    else if (codecRecoveryType.get() != CR_RECOVERY_TYPE_RESET) {
                        throw new IllegalStateException("Unexpected codec recovery type: " + codecRecoveryType.get());
                    }
                }

                // The recovery will take place when all threads reach doCodecRecoveryIfRequired().
                return false;
            }
        }
        else {
            // IllegalStateException was primarily used prior to the introduction of CodecException.
            // Recovery from this requires a full decoder reset.
            //
            // NB: CodecException is an IllegalStateException, so we must check for it first.
            if (codecRecoveryAttempts < CR_MAX_TRIES) {
                if (codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_NONE, CR_RECOVERY_TYPE_RESET)) {
                    LimeLog.info("Decoder requires reset for IllegalStateException");
                    e.printStackTrace();
                }
                else if (codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_FLUSH, CR_RECOVERY_TYPE_RESET)) {
                    LimeLog.info("Decoder flush promoted to reset for IllegalStateException");
                    e.printStackTrace();
                }
                else if (codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_RESTART, CR_RECOVERY_TYPE_RESET)) {
                    LimeLog.info("Decoder restart promoted to reset for IllegalStateException");
                    e.printStackTrace();
                }
                else if (codecRecoveryType.get() != CR_RECOVERY_TYPE_RESET) {
                    throw new IllegalStateException("Unexpected codec recovery type: " + codecRecoveryType.get());
                }

                return false;
            }
        }

        // Only throw if we're not in the middle of codec recovery
        if (codecRecoveryType.get() == CR_RECOVERY_TYPE_NONE) {
            //
            // There seems to be a race condition with decoder/surface teardown causing some
            // decoders to to throw IllegalStateExceptions even before 'stopping' is set.
            // To workaround this while allowing real exceptions to propagate, we will eat the
            // first exception. If we are still receiving exceptions 3 seconds later, we will
            // throw the original exception again.
            //
            if (initialException != null) {
                // This isn't the first time we've had an exception processing video
                if (SystemClock.uptimeMillis() - initialExceptionTimestamp >= EXCEPTION_REPORT_DELAY_MS) {
                    // It's been over 3 seconds and we're still getting exceptions. Throw the original now.
                    if (!reportedCrash) {
                        reportedCrash = true;
                        crashListener.notifyCrash(initialException);
                    }
                    throw initialException;
                }
            }
            else {
                // This is the first exception we've hit
                initialException = new RendererException(this, e);
                initialExceptionTimestamp = SystemClock.uptimeMillis();
            }
        }

        // Not transient
        return false;
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        // Do nothing if we're stopping
        if (stopping) {
            return;
        }

        final AdpfHelper adpf = adpfHelper;
        if (adpf != null) {
            adpf.registerCurrentThread();
        }

        frameTimeNanos -= activity.getWindowManager().getDefaultDisplay().getAppVsyncOffsetNanos();

        // Don't render unless a new frame is due. This prevents microstutter when streaming
        // at a frame rate that doesn't match the display (such as 60 FPS on 120 Hz).
        long actualFrameTimeDeltaNs = frameTimeNanos - lastRenderedFrameTimeNanos;
        long expectedFrameTimeDeltaNs = 800000000 / refreshRate; // within 80% of the next frame
        if (actualFrameTimeDeltaNs >= expectedFrameTimeDeltaNs) {
            // Render up to one frame when in frame pacing mode.
            //
            // NB: Since the queue limit is 2, we won't starve the decoder of output buffers
            // by holding onto them for too long. This also ensures we will have that 1 extra
            // frame of buffer to smooth over network/rendering jitter.
            Integer nextOutputBuffer = outputBufferQueue.poll();
            if (nextOutputBuffer != null) {
                final long releaseStartNs = System.nanoTime();
                try {
                    videoDecoder.releaseOutputBuffer(nextOutputBuffer, frameTimeNanos);

                    lastRenderedFrameTimeNanos = frameTimeNanos;
                    directFramesReleased.incrementAndGet();
                    pacingStats.recordPresent(frameTimeNanos);
                    if (adpf != null) {
                        pendingReleaseWorkNs.addAndGet(Math.max(0L, System.nanoTime() - releaseStartNs));
                    }
                } catch (IllegalStateException ignored) {
                    try {
                        // Try to avoid leaking the output buffer by releasing it without rendering
                        videoDecoder.releaseOutputBuffer(nextOutputBuffer, false);
                    } catch (IllegalStateException e) {
                        // This will leak nextOutputBuffer, but there's really nothing else we can do
                        e.printStackTrace();
                        handleDecoderException(e);
                    }
                }
            }
        }

        // Attempt codec recovery even if we have nothing to render right now. Recovery can still
        // be required even if the codec died before giving any output.
        doCodecRecoveryIfRequired(CR_FLAG_CHOREOGRAPHER);

        // Request another callback for next frame
        Choreographer.getInstance().postFrameCallback(this);
    }

    private void startChoreographerThread() {
        boolean sampleDirectDisplay = (directCadencePeriodNs > 0 || separateBoxInput) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
        if (vulkanRenderer != null || (!sampleDirectDisplay &&
                prefs.framePacing != PreferenceConfiguration.FRAME_PACING_BALANCED)) {
            return;
        }

        // We use a separate thread to avoid any main thread delays from delaying rendering
        choreographerHandlerThread = new HandlerThread("Video - Choreographer", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        choreographerHandlerThread.start();

        // Start the frame callbacks
        choreographerHandler = new Handler(choreographerHandlerThread.getLooper());
        choreographerHandler.post(new Runnable() {
            @Override
            public void run() {
                if (sampleDirectDisplay) {
                    startDirectDisplaySampling();
                } else {
                    Choreographer.getInstance().postFrameCallback(MediaCodecDecoderRenderer.this);
                }
            }
        });
    }

    private void startDirectDisplaySampling() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        Choreographer choreographer = Choreographer.getInstance();
        choreographer.postVsyncCallback(new Choreographer.VsyncCallback() {
            private int ticks;
            @Override
            public void onVsync(Choreographer.FrameData frameData) {
                // Publish a coherent copy of this callback's timing. The decoder thread
                // still submits each buffer.
                if (!stopping) {
                    if (separateBoxInput && ++ticks >= 30) {
                        ticks = 0;
                        float hz = getDisplayRefreshRate();
                        if (hz > 1f && hz < 500f) displayRefreshRateHz = hz;
                    }
                    Choreographer.FrameTimeline timeline = frameData.getPreferredFrameTimeline();
                    displayClock.publish(
                            timeline.getExpectedPresentationTimeNanos(), timeline.getDeadlineNanos());
                    choreographer.postVsyncCallback(this);
                }
            }
        });
    }

    private void startRendererThread()
    {
        nanoPacer.reset();
        pacingStats.reset();
        pendingInputWorkNs.set(0L);
        pendingReleaseWorkNs.set(0L);
        mediaCodecDecodeNs = 0;
        mediaCodecDecodeSamples = 0;
        mediaCodecPeakNs = 0;
        long nowRt = SystemClock.elapsedRealtime();
        stallWatchdog.onOutput(nowRt);
        lastInputQueuedRealtimeMs = 0L;
        displayRefreshRateHz = getDisplayRefreshRate();
        if (!(displayRefreshRateHz > 1f)) {
            displayRefreshRateHz = 60f;
        }
        // Restrict 1:1 correction to Mi Box sessions whose reported mode is close to 60 Hz.
        directCadencePeriodNs = vulkanRenderer == null &&
                prefs.framePacing == PreferenceConfiguration.FRAME_PACING_MIBOX_60HZ &&
                refreshRate == 60 && (separateBoxInput ? BoxCadence.compatible(displayRefreshRateHz) : Math.abs(displayRefreshRateHz - refreshRate) < 1f)
                ? (long) (1_000_000_000d / displayRefreshRateHz) : 0L;
        boxCadence.reset();
        lastTimelineHz = displayRefreshRateHz;
        displayClock.reset();
        final AdpfHelper adpf = new AdpfHelper(context, AdpfHelper.DEFAULT_CPU_TARGET_NS);
        adpfHelper = adpf;

        rendererThread = new Thread() {
            @Override
            public void run() {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY);
                adpf.registerCurrentThread();
                BufferInfo info = new BufferInfo();
                try {
                while (!stopping) {
                    try {
                        // Try to output a frame
                        // Async decode hands frames it dropped back here for release, keeping
                        // binder calls off the codec callback thread
                        if (useAsyncCodec) {
                            asyncCodec.drainNoRenderReleaseQueue(videoDecoder, asyncOutputRelease);
                        }

                        int outIndex = dequeueOutput(info, 50000);
                        if (outIndex >= 0) {
                            long dequeueDoneNs = System.nanoTime();
                            long presentationTimeUs = info.presentationTimeUs;
                            int lastIndex = outIndex;
                            boolean statsUpdated = false;
                            stallWatchdog.onOutput(SystemClock.elapsedRealtime());

                            numFramesOut++;

                            if (vulkanRenderer != null) {
                                // The Vulkan renderer paces frames itself, so hand each ready decoded buffer
                                // over immediately without waiting for outer loop iterations.
                                updateDecodeLatencyStats(presentationTimeUs, dequeueDoneNs);
                                videoDecoder.releaseOutputBuffer(lastIndex, true);
                                for (int extra = 0; extra < 3; extra++) {
                                    int nextOut = dequeueOutput(info, 0);
                                    if (nextOut >= 0) {
                                        dequeueDoneNs = System.nanoTime();
                                        numFramesOut++;
                                        presentationTimeUs = info.presentationTimeUs;
                                        updateDecodeLatencyStats(presentationTimeUs, dequeueDoneNs);
                                        videoDecoder.releaseOutputBuffer(nextOut, true);
                                    }
                                    else {
                                        if (nextOut == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                            outputFormat = videoDecoder.getOutputFormat();
                                            LimeLog.info("New output format: " + outputFormat);
                                        }
                                        break;
                                    }
                                }
                                statsUpdated = true;
                            }
                            else if (hostFrameTimeline != null) {
                                decodedCount.incrementAndGet();
                                updateSurfaceListener();
                                // Show each frame at its host timestamp plus a constant delay.
                                // SurfaceFlinger holds a frame until then and skips any that a
                                // newer frame has replaced by the time it's due.
                                float hz = displayRefreshRateHz;
                                if (separateBoxInput && Math.abs(lastTimelineHz - hz) > 0.01f) {
                                    hostFrameTimeline = new HostFrameTimeline(hz,
                                            PreferenceConfiguration.JITTER_BUFFER_LOW_LATENCY, true);
                                    boxCadence.reset();
                                    lastTimelineHz = hz;
                                    directCadencePeriodNs = BoxCadence.compatible(hz) && refreshRate == 60 ?
                                            (long)(1e9 / hz) : 0;
                                }
                                long period = directCadencePeriodNs;
                                HostFrameTimeline.DisplayTiming timing = period > 0 ? displayClock.read() : null;
                                long readyNs = System.nanoTime();
                                boolean recovery = separateBoxInput && boxRecovery;
                                boolean reserve = separateBoxInput && boxReserve;
                                long renderTimeNs = hostFrameTimeline.onFrameDecoded(
                                        presentationTimeUs * 1000, readyNs, period, timing, recovery && !reserve);
                                BoxTrace boxTrace = trace();
                                int modeBits = 0;
                                if (separateBoxInput) {
                                    boolean edge = boxProtectEdge;
                                    modeBits = (recovery ? 1 : 0) | (reserve ? 2 : 0) | (edge ? 4 : 0);
                                    renderTimeNs = boxCadence.plan(presentationTimeUs * 1000, readyNs,
                                            renderTimeNs, period, timing, recovery, reserve, edge);
                                }
                                try {
                                    videoDecoder.releaseOutputBuffer(lastIndex, renderTimeNs);
                                } catch (IllegalStateException e) {
                                    if (boxTrace != null) boxTrace.decoded(presentationTimeUs, dequeueDoneNs);
                                    hostFrameTimeline.rejectedRelease();
                                    boxCadence.reset();
                                    throw e;
                                }
                                boolean trackReleases = !separateBoxInput ||
                                        (prefs.enablePerfOverlay && !prefs.enablePerfOverlayLite);
                                if (boxTrace != null || trackReleases) {
                                    long releasedNs = System.nanoTime();
                                    if (boxTrace != null) boxTrace.output(presentationTimeUs, dequeueDoneNs,
                                            releasedNs, renderTimeNs, hz, readyNs, timing, boxCadence.insetNs(), modeBits);
                                    if (trackReleases) pacingStats.recordPresent(releasedNs, presentationTimeUs, prefs.fps);
                                }
                                if (!trackReleases && releaseStatsActive) pacingStats.reset();
                                releaseStatsActive = trackReleases;
                                directFramesReleased.incrementAndGet();
                            }
                            // Render the latest frame now if frame pacing isn't in balanced mode
                            else if (prefs.framePacing != PreferenceConfiguration.FRAME_PACING_BALANCED) {
                                // Get the last output buffer in the queue
                                while ((outIndex = dequeueOutput(info, 0)) >= 0) {
                                    dequeueDoneNs = System.nanoTime();
                                    markPtsDequeuedWithoutRender(presentationTimeUs);
                                    videoDecoder.releaseOutputBuffer(lastIndex, false);

                                    numFramesOut++;

                                    lastIndex = outIndex;
                                    presentationTimeUs = info.presentationTimeUs;
                                }

                                if (prefs.vsyncMode == PreferenceConfiguration.VSYNC_FAST &&
                                        prefs.framePacing == PreferenceConfiguration.FRAME_PACING_MIN_LATENCY) {
                                    // Fast V-Sync (Artemide's nano pacer): when the stream runs 1:1 with
                                    // the display, wait for this frame's evenly spaced slot, swapping in
                                    // any newer frame that's decoded while waiting
                                    nanoPacer.updatePacingMode(true, refreshRate, displayRefreshRateHz);
                                    nanoLatest.index = lastIndex;
                                    nanoLatest.ptsUs = presentationTimeUs;
                                    nanoLatest.flags = info.flags;
                                    nanoLatest.dequeueNs = dequeueDoneNs;
                                    numFramesOut += nanoPacer.waitAndDrainLatest(info, nanoLatest, nanoPacerCallbacks);
                                    dequeueDoneNs = System.nanoTime();
                                    lastIndex = nanoLatest.index;
                                    if (nanoLatest.ptsUs != presentationTimeUs) {
                                        markPtsDequeuedBefore(nanoLatest.ptsUs);
                                    }
                                    presentationTimeUs = nanoLatest.ptsUs;
                                }

                                if (prefs.framePacing == PreferenceConfiguration.FRAME_PACING_MAX_SMOOTHNESS ||
                                        prefs.framePacing == PreferenceConfiguration.FRAME_PACING_CAP_FPS) {
                                    // In max smoothness or cap FPS mode, we want to never drop frames
                                    // Use a PTS that will cause this frame to never be dropped
                                    videoDecoder.releaseOutputBuffer(lastIndex, 0);
                                }
                                else if (prefs.vsyncMode == PreferenceConfiguration.VSYNC_ON) {
                                    // V-Sync: hold the frame for the next display refresh rather than the
                                    // current one, so every frame waits a whole refresh (more latency,
                                    // steadier timing)
                                    videoDecoder.releaseOutputBuffer(lastIndex,
                                            System.nanoTime() + (long) (1_000_000_000d / displayRefreshRateHz));
                                }
                                else {
                                    // Use a PTS that will cause this frame to be dropped if another comes in within
                                    // the same V-sync period
                                    videoDecoder.releaseOutputBuffer(lastIndex, System.nanoTime());
                                }

                                pacingStats.recordPresent(System.nanoTime(), presentationTimeUs, prefs.fps);
                                directFramesReleased.incrementAndGet();
                            }
                            else {
                                // For balanced frame pacing case, the Choreographer callback will handle rendering.
                                // We just put all frames into the output buffer queue and let it handle things.

                                if (!useAsyncCodec && prefs.syncLfr) {
                                    // Sync LFR (from Artemide): if newer frames are already decoded, this
                                    // one is stale, so keep only the newest. Bounded so the renderer can't
                                    // chase a decoder that keeps producing frames.
                                    for (int drained = 0; drained < SYNC_LFR_MAX_DRAIN_PER_FRAME; drained++) {
                                        int newerIndex = dequeueOutput(info, 0);
                                        if (newerIndex >= 0) {
                                            dequeueDoneNs = System.nanoTime();
                                            markPtsDequeuedWithoutRender(presentationTimeUs);
                                            videoDecoder.releaseOutputBuffer(lastIndex, false);
                                            numFramesOut++;
                                            lastIndex = newerIndex;
                                            presentationTimeUs = info.presentationTimeUs;
                                        }
                                        else if (newerIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                            outputFormat = videoDecoder.getOutputFormat();
                                            LimeLog.info("New output format: " + outputFormat);
                                        }
                                        else {
                                            break;
                                        }
                                    }
                                }

                                // Discard the oldest buffer if we've exceeded our limit.
                                //
                                // NB: We have to do this on the producer side because the consumer may not
                                // run for a while (if there is a huge mismatch between stream FPS and display
                                // refresh rate).
                                if (outputBufferQueue.size() == OUTPUT_BUFFER_QUEUE_LIMIT) {
                                    try {
                                        videoDecoder.releaseOutputBuffer(outputBufferQueue.take(), false);
                                    } catch (InterruptedException e) {
                                        // We're shutting down, so we can just drop this buffer on the floor
                                        // and it will be reclaimed when the codec is released.
                                        return;
                                    }
                                }

                                // Add this buffer
                                outputBufferQueue.add(lastIndex);
                            }

                            // Update decode latency stats using real enqueue->dequeue time
                            if (!statsUpdated) {
                                updateDecodeLatencyStats(presentationTimeUs, dequeueDoneNs);
                            }
                            if (adpf.isAvailable()) {
                                long outputCpuWorkNs = Math.max(0L, System.nanoTime() - dequeueDoneNs);
                                adpf.reportFrameWorkDuration(
                                        pendingInputWorkNs.getAndSet(0L) + pendingReleaseWorkNs.getAndSet(0L) + outputCpuWorkNs);
                            }
                        } else {
                            switch (outIndex) {
                                case MediaCodec.INFO_TRY_AGAIN_LATER:
                                    checkForOutputStall();
                                    break;
                                case MediaCodec.INFO_OUTPUT_FORMAT_CHANGED:
                                    LimeLog.info("Output format changed");
                                    outputFormat = videoDecoder.getOutputFormat();
                                    LimeLog.info("New output format: " + outputFormat);
                                    break;
                                default:
                                    break;
                            }
                        }
                    } catch (IllegalStateException e) {
                        handleDecoderException(e);
                    } finally {
                        doCodecRecoveryIfRequired(CR_FLAG_RENDER_THREAD);
                    }
                }
                } finally {
                    adpf.close();
                }
            }
        };
        rendererThread.setName("Video - Renderer (MediaCodec)");
        rendererThread.setPriority(Thread.MAX_PRIORITY);
        rendererThread.start();
    }

    private boolean fetchNextInputBuffer() {
        return fetchNextInputBuffer(false);
    }

    private final CodecInputPoller inputPoller = new CodecInputPoller(this::dequeueInput,
            () -> !stopping && codecRecoveryType.get() == CR_RECOVERY_TYPE_NONE, SystemClock::uptimeMillis);

    private boolean fetchNextInputBuffer(boolean prefetch) {
        long startTime;
        boolean codecRecovered;

        if (nextInputBuffer != null) {
            // We already have an input buffer
            return true;
        }

        startTime = SystemClock.uptimeMillis();

        try {
            // Both codec modes must allow the output watchdog to quiesce the input thread.
            if (nextInputBufferIndex < 0) {
                long waitStartNs = measuringInputWork ? System.nanoTime() : 0;
                nextInputBufferIndex = inputPoller.next(prefetch, startTime);
                if (measuringInputWork) inputBufferWaitNs += Math.max(0L, System.nanoTime() - waitStartNs);
            }

            // Get the backing ByteBuffer for the input buffer index
            if (nextInputBufferIndex >= 0) {
                // Using the new getInputBuffer() API on Lollipop allows
                // the framework to do some performance optimizations for us
                nextInputBuffer = videoDecoder.getInputBuffer(nextInputBufferIndex);
                if (nextInputBuffer == null) {
                    // According to the Android docs, getInputBuffer() can return null "if the
                    // index is not a dequeued input buffer". I don't think this ever should
                    // happen but if it does, let's try to get a new input buffer next time.
                    nextInputBufferIndex = -1;
                }
            }
        } catch (IllegalStateException e) {
            handleDecoderException(e);
            return false;
        } finally {
            codecRecovered = doCodecRecoveryIfRequired(CR_FLAG_INPUT_THREAD);
        }

        // If codec recovery is required, always return false to ensure the caller will request
        // an IDR frame to complete the codec recovery.
        if (codecRecovered) {
            return false;
        }

        int deltaMs = (int)(SystemClock.uptimeMillis() - startTime);

        if (deltaMs >= 20) {
            LimeLog.warning("Dequeue input buffer ran long: " + deltaMs + " ms");
        }

        if (nextInputBuffer == null) {
            if (prefetch || stopping) {
                return !stopping && prefetch;
            }
            // We've been hung for 5 seconds and no other exception was reported,
            // so generate a decoder hung exception
            if (deltaMs >= CodecInputPoller.HANG_TIMEOUT_MS && initialException == null) {
                DecoderHungException decoderHungException = new DecoderHungException(deltaMs);
                if (!reportedCrash) {
                    reportedCrash = true;
                    crashListener.notifyCrash(decoderHungException);
                }
                throw new RendererException(this, decoderHungException);
            }

            return false;
        }

        return true;
    }

    @Override
    public void start() {
        // PyroWave frames are decoded as they're submitted, and the renderer paces them
        if (pyrowave) {
            return;
        }

        startRendererThread();
        startChoreographerThread();
    }

    // !!! May be called even if setup()/start() fails !!!
    public void prepareForStop() {
        // Let the decoding code know to ignore codec exceptions now
        stopping = true;

        if (overlayWorker != null) overlayWorker.shutdownNow();

        // Halt the rendering thread
        if (rendererThread != null) {
            rendererThread.interrupt();
        }

        // Stop any active codec recovery operations
        synchronized (codecRecoveryMonitor) {
            codecRecoveryType.set(CR_RECOVERY_TYPE_NONE);
            codecRecoveryMonitor.notifyAll();
        }

        // The output surface may be about to go away, so stop presenting to it now
        if (vulkanRenderer != null) {
            vulkanRenderer.stop();
        }

        // Post a quit message to the Choreographer looper (if we have one)
        if (choreographerHandler != null) {
            choreographerHandler.post(new Runnable() {
                @Override
                public void run() {
                    // Don't allow any further messages to be queued
                    choreographerHandlerThread.quit();

                    // Deregister the frame callback (if registered)
                    Choreographer.getInstance().removeFrameCallback(MediaCodecDecoderRenderer.this);
                }
            });
        }
    }

    @Override
    public void stop() {
        // May be called already, but we'll call it now to be safe
        prepareForStop();

        // Wait for the Choreographer looper to shut down (if we have one)
        if (choreographerHandlerThread != null) {
            try {
                choreographerHandlerThread.join();
            } catch (InterruptedException e) {
                e.printStackTrace();

                // InterruptedException clears the thread's interrupt status. Since we can't
                // handle that here, we will re-interrupt the thread to set the interrupt
                // status back to true.
                Thread.currentThread().interrupt();
            }
        }

        // Wait for the renderer thread to shut down
        try {
            if (rendererThread != null) {
                rendererThread.join();
            }
        } catch (InterruptedException e) {
            e.printStackTrace();

            // InterruptedException clears the thread's interrupt status. Since we can't
            // handle that here, we will re-interrupt the thread to set the interrupt
            // status back to true.
            Thread.currentThread().interrupt();
        }

        final AdpfHelper adpf = adpfHelper;
        if (adpf != null) {
            adpf.close();
        }
    }

    @Override
    public void cleanup() {
        if (videoDecoder != null) {
            // Stops the async callback thread too
            detachAsyncCodec();
            videoDecoder.release();
        }

        // Only once the decoder has let go of the renderer's surface
        if (vulkanRenderer != null) {
            vulkanRenderer.destroy();
            vulkanRenderer = null;
        }
    }

    @Override
    public void setHdrMode(boolean enabled, byte[] hdrMetadata) {
        // The Vulkan renderer switches its output between SDR and HDR10 itself
        if (vulkanRenderer != null) {
            vulkanRenderer.setHdrMode(enabled, hdrMetadata);
        }

        // There's no MediaCodec to restart for PyroWave
        if (pyrowave) {
            return;
        }

        // HDR metadata is only supported in Android 7.0 and later, so don't bother
        // restarting the codec on anything earlier than that.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (currentHdrMetadata != null && (!enabled || hdrMetadata == null)) {
                currentHdrMetadata = null;
            }
            else if (enabled && hdrMetadata != null && !Arrays.equals(currentHdrMetadata, hdrMetadata)) {
                currentHdrMetadata = hdrMetadata;
            }
            else {
                // Nothing to do
                return;
            }

            // If we reach this point, we need to restart the MediaCodec instance to
            // pick up the HDR metadata change. This will happen on the next input
            // or output buffer.

            // HACK: Reset codec recovery attempt counter, since this is an expected "recovery"
            codecRecoveryAttempts = 0;

            // Promote None/Flush to Restart and leave Reset alone
            if (!codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_NONE, CR_RECOVERY_TYPE_RESTART)) {
                codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_FLUSH, CR_RECOVERY_TYPE_RESTART);
            }
        }
    }

    private boolean queueNextInputBuffer(long timestampUs, int codecFlags) {
        boolean codecRecovered;

        try {
            if ((codecFlags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                submissionTimes.submit(timestampUs, codecFlags, System.nanoTime(), submitCodecBuffer);
                lastInputQueuedRealtimeMs = SystemClock.elapsedRealtime();
            } else {
                submitCodecBuffer.queue(timestampUs, codecFlags);
            }

            // We need a new buffer now
            nextInputBufferIndex = -1;
            nextInputBuffer = null;
        } catch (IllegalStateException e) {
            if (handleDecoderException(e)) {
                // We encountered a transient error. In this case, just hold onto the buffer
                // (to avoid leaking it), clear it, and keep it for the next frame. We'll return
                // false to trigger an IDR frame to recover.
                nextInputBuffer.clear();
            }
            else {
                // We encountered a non-transient error. In this case, we will simply leak the
                // buffer because we cannot be sure we will ever succeed in queuing it.
                nextInputBufferIndex = -1;
                nextInputBuffer = null;
            }
            return false;
        } finally {
            codecRecovered = doCodecRecoveryIfRequired(CR_FLAG_INPUT_THREAD);
        }

        // If codec recovery is required, always return false to ensure the caller will request
        // an IDR frame to complete the codec recovery.
        if (codecRecovered) {
            return false;
        }

        // Fetch a new input buffer now while we have some time between frames
        // to have it ready immediately when the next frame arrives.
        //
        // We must propagate the return value here in order to properly handle
        // codec recovery happening in fetchNextInputBuffer(). If we don't, we'll
        // never get an IDR frame to complete the recovery process.
        // Only probe here. If nothing is ready, the next real submit waits normally.
        boolean prefetch = (separateBoxInput || (directSubmit && vulkanRenderer != null &&
                prefs.framePacing == PreferenceConfiguration.FRAME_PACING_MIBOX_60HZ)) &&
                (codecFlags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0;
        return fetchNextInputBuffer(prefetch);
    }

    private void doProfileSpecificSpsPatching(SeqParameterSet sps) {
        // Some devices benefit from setting constraint flags 4 & 5 to make this Constrained
        // High Profile which allows the decoder to assume there will be no B-frames and
        // reduce delay and buffering accordingly. Some devices (Marvell, Exynos 4) don't
        // like it so we only set them on devices that are confirmed to benefit from it.
        if (sps.profileIdc == 100 && constrainedHighProfile) {
            LimeLog.info("Setting constraint set flags for constrained high profile");
            sps.constraintSet4Flag = true;
            sps.constraintSet5Flag = true;
        }
        else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            // Force the constraints unset otherwise (some may be set by default)
            sps.constraintSet4Flag = false;
            sps.constraintSet5Flag = false;
        }
    }

    @Override
    public int submitDecodeUnit(byte[] decodeUnitData, int decodeUnitLength, int decodeUnitType,
                                int frameNumber, int frameType, char frameHostProcessingLatency,
                                long receiveTimeUs, long enqueueTimeUs, long presentationTimeUs,
                                int[] missingRanges, int[] recordStarts, int partialKind) {
        final AdpfHelper adpf = adpfHelper;
        if (adpf == null || pyrowave || !adpf.isAvailable()) {
            return submitDecodeUnitInternal(decodeUnitData, decodeUnitLength, decodeUnitType,
                    frameNumber, frameType, frameHostProcessingLatency, receiveTimeUs, enqueueTimeUs,
                    presentationTimeUs, missingRanges, recordStarts, partialKind);
        }

        adpf.registerCurrentThread();
        inputBufferWaitNs = 0L;
        measuringInputWork = true;
        final long submitStartNs = System.nanoTime();
        try {
            return submitDecodeUnitInternal(decodeUnitData, decodeUnitLength, decodeUnitType,
                    frameNumber, frameType, frameHostProcessingLatency, receiveTimeUs, enqueueTimeUs,
                    presentationTimeUs, missingRanges, recordStarts, partialKind);
        } finally {
            measuringInputWork = false;
            pendingInputWorkNs.addAndGet(Math.max(0L, System.nanoTime() - submitStartNs - inputBufferWaitNs));
        }
    }

    private void formatOverlay(VideoStats lastTwo, VideoStatsFps fps, String decoder,
                               float decodeTimeMs, long rttInfo, FrameArrivalTiming.Gap longestArrivalGap,
                               long[] frameIntervalsNs, int frameIntervalCount, float smoothedFpsVariance,
                               VulkanRendererBridge vulkan) {
        // Network bandwidth in Mbps since the last update (unknown on the first one)
        int uid = Process.myUid();
        float realtimeNetData = networkRate.update(TrafficStatsHelper.getPackageRxBytes(uid),
                TrafficStatsHelper.getPackageTxBytes(uid), SystemClock.elapsedRealtime());

        float droppedPercent = lastTwo.framePercentage(lastTwo.framesLost);

        if (prefs.enablePerfOverlay && prefs.enablePerfOverlayLite) {
            // Artemide's Lite mode: one line of data rate, ping, decode time, dropped frames and FPS
            StringBuilder lite = new StringBuilder();
            if (realtimeNetData >= 0) {
                lite.append(context.getString(R.string.perf_overlay_lite_bandwidth, realtimeNetData)).append(" \u00b7 ");
            }
            lite.append(StreamNetworkStatus.formatRtt(context, rttInfo, true, decodeTimeMs)).append(" \u00b7 ");
            lite.append(context.getString(R.string.perf_overlay_lite_loss, droppedPercent)).append(" \u00b7 ");
            lite.append(context.getString(R.string.perf_overlay_lite_fps, separateBoxInput ? fps.renderedFps : fps.totalFps));
            float low = onePercentLowFps(frameIntervalsNs, frameIntervalCount);
            if (low > 0) {
                lite.append(context.getString(R.string.perf_overlay_lite_one_percent_low, low));
            }
            if (perfListener != null) {
                perfListener.onPerfUpdate(lite.toString());
            }
        }
        else {
            // The renderer's fixed details go with the decoder's on the first line, and its
            // pacing numbers on the last
            String rendererText = vulkan != null ? vulkan.getRendererText() : null;
            String pacingText = vulkan != null ? vulkan.getPacingText() : null;

            StringBuilder sb = new StringBuilder();
            sb.append(context.getString(R.string.perf_overlay_decoder, decoder));
            if (rendererText != null && !rendererText.isEmpty()) {
                sb.append(" \u00b7 ").append(rendererText);
            }
            sb.append('\n');
            sb.append(context.getString(separateBoxInput ? R.string.box_total : R.string.perf_overlay_streamdetails, initialWidth + "x" + initialHeight, fps.totalFps)).append('\n');
            String outputGeometry = directOutputGeometry;
            if (vulkan == null && !pyrowave && outputGeometry != null) {
                sb.append(outputGeometry).append('\n');
            }
            int fpsLabel = vulkan == null ? R.string.perf_overlay_direct_fps : R.string.perf_overlay_fps;
            if (separateBoxInput) {
                sb.append(context.getString(R.string.box_pipeline, fps.receivedFps, fps.decodedFps, fps.renderedFps));
            } else {
                sb.append(context.getString(fpsLabel, fps.receivedFps, fps.renderedFps, smoothedFpsVariance));
            }
            float low = onePercentLowFps(frameIntervalsNs, frameIntervalCount);
            if (low > 0) {
                sb.append(context.getString(R.string.perf_overlay_one_percent_low, low));
            }
            sb.append('\n');
            if (longestArrivalGap != null) {
                sb.append(context.getString(R.string.perf_overlay_arrival_gap,
                        longestArrivalGap.hostUs() < 0 ? "—" :
                                String.format(Locale.US, "%.1f", longestArrivalGap.hostUs() / 1000.0),
                        longestArrivalGap.receiveUs() / 1000.0, longestArrivalGap.assembledUs() / 1000.0,
                        longestArrivalGap.submitUs() / 1000.0, longestArrivalGap.frameStep())).append('\n');
                if (longestArrivalGap.assemblyDurationUs() >= 0 && longestArrivalGap.handoffDurationUs() >= 0) {
                    sb.append(context.getString(R.string.box_frame_durations,
                            longestArrivalGap.assemblyDurationUs() / 1000.0,
                            longestArrivalGap.handoffDurationUs() / 1000.0)).append('\n');
                }
            }
            if (pyrowave) {
                // Only PyroWave delivers frames with gaps in them
                sb.append(context.getString(R.string.perf_overlay_netdrops_partial,
                        droppedPercent,
                        lastTwo.framePercentage(lastTwo.framesPartial))).append('\n');
            }
            else {
                sb.append(context.getString(R.string.perf_overlay_netdrops, droppedPercent)).append('\n');
            }
            sb.append(StreamNetworkStatus.formatRtt(context, rttInfo, false, decodeTimeMs)).append('\n');

            if (realtimeNetData >= 0) {
                sb.append(context.getString(R.string.perf_overlay_bandwidth, realtimeNetData)).append('\n');
            }

            if (lastTwo.framesWithHostProcessingLatency > 0) {
                sb.append(context.getString(R.string.perf_overlay_hostprocessinglatency,
                        (float)lastTwo.minHostProcessingLatency / 10,
                        (float)lastTwo.maxHostProcessingLatency / 10,
                        (float)lastTwo.totalHostProcessingLatency / 10 / lastTwo.framesWithHostProcessingLatency)).append('\n');
            }
            if (!pyrowave) {
                int mode = !useAsyncCodec ? R.string.perf_overlay_codec_sync :
                        usesAsyncLfr(prefs.asyncLfr, prefs.framePacing)
                                ? R.string.perf_overlay_codec_async_lfr : R.string.perf_overlay_codec_async;
                sb.append(context.getString(mode)).append('\n');
            }
            if (!pyrowave && lastTwo.decoderSamples == 0) {
                sb.append(context.getString(R.string.perf_overlay_codec_wait));
            } else if (!pyrowave) {
                sb.append(context.getString(R.string.perf_overlay_codec_samples, decodeTimeMs,
                        lastTwo.decoderPeakNs / 1_000_000.0, lastTwo.decoderSamples));
            } else {
                sb.append(context.getString(R.string.perf_overlay_dectime, decodeTimeMs));
            }
            if (pacingText != null) {
                // The buffer on the pacing line, and the lock state and skipped frames below
                // it, like the stream details below the decoder
                int split = pacingText.indexOf('\n');
                String headline = split >= 0 ? pacingText.substring(0, split) : pacingText;
                String details = split >= 0 ? pacingText.substring(split + 1) : "";
                if (!headline.isEmpty()) {
                    sb.append('\n').append(context.getString(R.string.perf_overlay_pacing, headline));
                    if (!details.isEmpty()) {
                        sb.append('\n').append(context.getString(R.string.perf_overlay_pacing_details, details));
                    }
                }
                else if (!details.isEmpty()) {
                    sb.append('\n').append(context.getString(R.string.perf_overlay_pacing, details));
                }
            }
            else {
                PacingStats.Snapshot pacingSnap = pacingStats.snapshot();
                if (pacingSnap.sampleCount >= 16) {
                    sb.append('\n').append(context.getString(hostFrameTimeline != null && vulkan == null
                            ? R.string.perf_overlay_release_intervals : R.string.perf_overlay_pacing,
                            String.format(Locale.US, "p50/95/99 %.1f/%.1f/%.1f ms",
                                    pacingSnap.p50Ms, pacingSnap.p95Ms, pacingSnap.p99Ms)));
                }
            }
            PacingStats surface = surfacePacingStats;
            if (surface != null) {
                float hz = displayRefreshRateHz > 1f ? displayRefreshRateHz : 60f;
                PacingStats.Snapshot shown = surface.snapshot(1500f / hz);
                if (shown.sampleCount >= 16) {
                    sb.append('\n').append(context.getString(R.string.perf_overlay_surface_intervals,
                            shown.p50Ms, shown.p95Ms, shown.p99Ms, shown.sampleCount, shown.fps));
                    sb.append('\n').append(context.getString(R.string.perf_overlay_surface_gaps,
                            shown.longIntervalCount, shown.maxMs));
                    if (separateBoxInput) sb.append(context.getString(R.string.box_slow, shown.over25, shown.over40));
                }
            }
            if (perfListener != null) {
                perfListener.onPerfUpdate(sb.toString());
            }
        }
    }

    @Override
    public boolean supportsBoxPicture() {
        return separateBoxInput && !pyrowave && vulkanRenderer == null &&
                videoFormat == MoonBridge.VIDEO_FORMAT_H265 && !useAsyncCodec;
    }

    @SuppressWarnings("deprecation")
    private int submitDecodeUnitInternal(byte[] decodeUnitData, int decodeUnitLength, int decodeUnitType,
                                         int frameNumber, int frameType, char frameHostProcessingLatency,
                                         long receiveTimeUs, long enqueueTimeUs, long presentationTimeUs,
                                         int[] missingRanges, int[] recordStarts, int partialKind) {
        if (stopping) {
            // Don't bother if we're stopping
            return MoonBridge.DR_OK;
        }

        if (decodeUnitData == null || decodeUnitLength < 0 || decodeUnitLength > decodeUnitData.length)
            return MoonBridge.DR_NEED_IDR;
        boolean borrowed = decodeUnitType == MoonBridge.BUFFER_TYPE_BOX_PICTURE;
        if (borrowed && (!supportsBoxPicture() || frameType != MoonBridge.FRAME_TYPE_PFRAME ||
                partialKind != MoonBridge.PARTIAL_KIND_NONE || missingRanges != null || recordStarts != null)) {
            return MoonBridge.DR_NEED_IDR;
        }
        if (separateBoxInput) {
            presentationTimeUs = boxRtpClock.extend(presentationTimeUs);
        }
        boolean newFrame = frameSequence.advance(frameNumber);
        if (!windowStarted) {
            windowStarted = true;
            activeWindowVideoStats.measurementStartTimestamp = SystemClock.uptimeMillis();
        }
        int missing = frameSequence.missing();
        if (missing > 0) {
            activeWindowVideoStats.framesLost += missing;
            activeWindowVideoStats.totalFrames += missing;
            activeWindowVideoStats.frameLossEvents++;
        }

        // Reset CSD data for each IDR frame
        if (newFrame && frameType == MoonBridge.FRAME_TYPE_IDR) {
            vpsBuffers.clear();
            spsBuffers.clear();
            ppsBuffers.clear();
        }

        if (newFrame) {
            BoxTrace boxTrace = trace();
            boolean trackArrival = !separateBoxInput || prefs.enablePerfOverlay;
            long nowNs = trackArrival || boxTrace != null ? System.nanoTime() : 0L;
            boolean fullOverlay = prefs.enablePerfOverlay && !prefs.enablePerfOverlayLite && vulkanRenderer == null && !pyrowave;
            long nativeSubmitUs = separateBoxInput && (boxTrace != null || fullOverlay) ? MoonBridge.nativeVideoTimeUs() : -1;
            if (trackArrival) {
                recordFrameArrival(nowNs);
            } else if (lastFrameArrivalNs != 0) {
                // Never include a period with a hidden HUD in the next 1% low.
                lastFrameArrivalNs = 0;
                frameIntervalNext = frameIntervalCount = 0;
            }
            if (boxTrace != null) boxTrace.receive(frameNumber, presentationTimeUs,
                    receiveTimeUs, enqueueTimeUs, nowNs, nativeSubmitUs);
            if (fullOverlay) {
                frameArrivalTiming.record(frameNumber, presentationTimeUs, receiveTimeUs, enqueueTimeUs, nowNs / 1000L, nativeSubmitUs);
            } else {
                frameArrivalTiming.reset();
            }
        }


        // Flip stats windows roughly every second
        long windowEndMs = SystemClock.uptimeMillis();
        if (windowEndMs >= activeWindowVideoStats.measurementStartTimestamp + 1000) {
            FrameArrivalTiming.Gap longestArrivalGap = frameArrivalTiming.takeLongest();
            if (vulkanRenderer != null) {
                activeWindowVideoStats.totalFramesRendered += vulkanRenderer.takePresentedFrames();
                if (pyrowave) {
                    addPyrowaveDecodeTime(vulkanRenderer.takeDecodedNs());
                }
            } else {
                activeWindowVideoStats.totalFramesRendered = directFramesReleased.getAndSet(0);
                activeWindowVideoStats.totalFramesDecoded = decodedCount.getAndSet(0);
            }

            if (!pyrowave) {
                synchronized (submissionTimes) {
                    long elapsedMs = mediaCodecDecodeNs / 1_000_000L;
                    mediaCodecDecodeNs %= 1_000_000L;
                    activeWindowVideoStats.decoderTimeMs += elapsedMs;
                    activeWindowVideoStats.decoderSamples += mediaCodecDecodeSamples;
                    activeWindowVideoStats.decoderPeakNs = mediaCodecPeakNs;
                    mediaCodecPeakNs = 0;
                    if (!USE_FRAME_RENDER_TIME) {
                        activeWindowVideoStats.totalTimeUs += elapsedMs * 1000L;
                    }
                    mediaCodecDecodeSamples = 0;
                }
            }
            if (prefs.enablePerfOverlay && perfListener != null) {
                VideoStats lastTwo = new VideoStats();
                lastTwo.add(lastWindowVideoStats);
                lastTwo.add(activeWindowVideoStats);
                VideoStatsFps fps = lastTwo.getFps(windowEndMs);
                String decoder;

                if ((videoFormat & MoonBridge.VIDEO_FORMAT_MASK_H264) != 0) {
                    decoder = avcDecoder.getName();
                } else if ((videoFormat & MoonBridge.VIDEO_FORMAT_MASK_H265) != 0) {
                    decoder = hevcDecoder.getName();
                } else if ((videoFormat & MoonBridge.VIDEO_FORMAT_MASK_AV1) != 0) {
                    decoder = av1Decoder.getName();
                } else if (pyrowave) {
                    decoder = "PyroWave";
                } else {
                    decoder = "(Unknown decoder)";
                }

                float decodeTimeMs = lastTwo.averageDecodeMs(pyrowave);
                long rttInfo = MoonBridge.getEstimatedRttInfo();

                // Calculate FPS variance and apply exponential moving average for smoothing (only calculate when variance >= 1 FPS to ignore normal minor fluctuation)
                float renderedFpsVariance = (fps.receivedFps > 0) ? (fps.renderedFps - fps.receivedFps) : 0;
                float rawFpsVariance = (Math.abs(renderedFpsVariance) >= 1) ? renderedFpsVariance / fps.receivedFps * 100 : 0;
                if (!fpsVarianceInitialized) {
                    smoothedFpsVariance = rawFpsVariance;
                    fpsVarianceInitialized = true;
                } else {
                    smoothedFpsVariance = (VARIANCE_SMOOTHING_FACTOR * rawFpsVariance) + ((1 - VARIANCE_SMOOTHING_FACTOR) * smoothedFpsVariance);
                }

                if (overlayWorker != null) {
                    long[] intervals = Arrays.copyOf(frameIntervalsNs, frameIntervalCount);
                    float variance = smoothedFpsVariance;
                    overlayWorker.execute(() -> {
                        if (!stopping && prefs.enablePerfOverlay) {
                            formatOverlay(lastTwo, fps, decoder, decodeTimeMs, rttInfo, longestArrivalGap,
                                    intervals, intervals.length, variance, null);
                        }
                    });
                } else {
                    formatOverlay(lastTwo, fps, decoder, decodeTimeMs, rttInfo, longestArrivalGap,
                            frameIntervalsNs, frameIntervalCount, smoothedFpsVariance, vulkanRenderer);
                }
            }
            else {
                networkRate.reset();
            }

            globalVideoStats.add(activeWindowVideoStats);
            lastWindowVideoStats.copy(activeWindowVideoStats);
            activeWindowVideoStats.clear();
            activeWindowVideoStats.measurementStartTimestamp = windowEndMs;
        }

        if (pyrowave) {
            return submitPyrowaveFrame(decodeUnitData, decodeUnitLength, frameHostProcessingLatency,
                    receiveTimeUs, enqueueTimeUs, presentationTimeUs, missingRanges, recordStarts, partialKind);
        }

        boolean csdSubmittedForThisFrame = false;

        // IDR frames require special handling for CSD buffer submission
        if (frameType == MoonBridge.FRAME_TYPE_IDR) {
            // H264 SPS
            if (decodeUnitType == MoonBridge.BUFFER_TYPE_SPS && (videoFormat & MoonBridge.VIDEO_FORMAT_MASK_H264) != 0) {
                numSpsIn++;

                int startSeqLen = DecoderInputBufferSizing.spsHeader(decodeUnitData, decodeUnitLength);
                if (startSeqLen == 0) return MoonBridge.DR_NEED_IDR;
                ByteBuffer spsBuf = ByteBuffer.wrap(decodeUnitData, 0, decodeUnitLength).slice();

                // Skip to the start of the NALU data
                spsBuf.position(startSeqLen + 1);

                // The H264Utils.readSPS function safely handles
                // Annex B NALUs (including NALUs with escape sequences)
                SeqParameterSet sps;
                try {
                    sps = H264Utils.readSPS(spsBuf);
                } catch (RuntimeException invalidSps) {
                    return MoonBridge.DR_NEED_IDR;
                }
                if (sps == null) return MoonBridge.DR_NEED_IDR;

                // Some decoders rely on H264 level to decide how many buffers are needed
                // Since we only need one frame buffered, we'll set the level as low as we can
                // for known resolution combinations. Reference frame invalidation may need
                // these, so leave them be for those decoders.
                if (!refFrameInvalidationActive && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                    if (initialWidth <= 720 && initialHeight <= 480 && refreshRate <= 60) {
                        // Max 5 buffered frames at 720x480x60
                        LimeLog.info("Patching level_idc to 31");
                        sps.levelIdc = 31;
                    }
                    else if (initialWidth <= 1280 && initialHeight <= 720 && refreshRate <= 60) {
                        // Max 5 buffered frames at 1280x720x60
                        LimeLog.info("Patching level_idc to 32");
                        sps.levelIdc = 32;
                    }
                    else if (initialWidth <= 1920 && initialHeight <= 1080 && refreshRate <= 60) {
                        // Max 4 buffered frames at 1920x1080x64
                        LimeLog.info("Patching level_idc to 42");
                        sps.levelIdc = 42;
                    }
                    else {
                        // Leave the profile alone (currently 5.0)
                    }
                }

                // TI OMAP4 requires a reference frame count of 1 to decode successfully. Exynos 4
                // also requires this fixup.
                //
                // I'm doing this fixup for all devices because I haven't seen any devices that
                // this causes issues for. At worst, it seems to do nothing and at best it fixes
                // issues with video lag, hangs, and crashes.
                //
                // It does break reference frame invalidation, so we will not do that for decoders
                // where we've enabled reference frame invalidation.
                if (!refFrameInvalidationActive) {
                    LimeLog.info("Patching num_ref_frames in SPS");
                    sps.numRefFrames = 1;
                }

                // GFE 2.5.11 changed the SPS to add additional extensions. Some devices don't like these
                // so we remove them here on old devices unless these devices also support HEVC.
                // See getPreferredColorSpace() for further information.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O &&
                        sps.vuiParams != null &&
                        hevcDecoder == null &&
                        av1Decoder == null) {
                    sps.vuiParams.videoSignalTypePresentFlag = false;
                    sps.vuiParams.colourDescriptionPresentFlag = false;
                    sps.vuiParams.chromaLocInfoPresentFlag = false;
                }

                // Some older devices used to choke on a bitstream restrictions, so we won't provide them
                // unless explicitly whitelisted. For newer devices, leave the bitstream restrictions present.
                if (needsSpsBitstreamFixup || isExynos4 || Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    // The SPS that comes in the current H264 bytestream doesn't set bitstream_restriction_flag
                    // or max_dec_frame_buffering which increases decoding latency on Tegra.

                    // If the encoder didn't include VUI parameters in the SPS, add them now
                    if (sps.vuiParams == null) {
                        LimeLog.info("Adding VUI parameters");
                        sps.vuiParams = new VUIParameters();
                    }

                    // GFE 2.5.11 started sending bitstream restrictions
                    if (sps.vuiParams.bitstreamRestriction == null) {
                        LimeLog.info("Adding bitstream restrictions");
                        sps.vuiParams.bitstreamRestriction = new VUIParameters.BitstreamRestriction();
                        sps.vuiParams.bitstreamRestriction.motionVectorsOverPicBoundariesFlag = true;
                        sps.vuiParams.bitstreamRestriction.maxBytesPerPicDenom = 2;
                        sps.vuiParams.bitstreamRestriction.maxBitsPerMbDenom = 1;
                        sps.vuiParams.bitstreamRestriction.log2MaxMvLengthHorizontal = 16;
                        sps.vuiParams.bitstreamRestriction.log2MaxMvLengthVertical = 16;
                        sps.vuiParams.bitstreamRestriction.numReorderFrames = 0;
                    }
                    else {
                        LimeLog.info("Patching bitstream restrictions");
                    }

                    // Some devices throw errors if maxDecFrameBuffering < numRefFrames
                    sps.vuiParams.bitstreamRestriction.maxDecFrameBuffering = sps.numRefFrames;

                    // These values are the defaults for the fields, but they are more aggressive
                    // than what GFE sends in 2.5.11, but it doesn't seem to cause picture problems.
                    // We'll leave these alone for "modern" devices just in case they care.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                        sps.vuiParams.bitstreamRestriction.maxBytesPerPicDenom = 2;
                        sps.vuiParams.bitstreamRestriction.maxBitsPerMbDenom = 1;
                    }

                    // log2_max_mv_length_horizontal and log2_max_mv_length_vertical are set to more
                    // conservative values by GFE 2.5.11. We'll let those values stand.
                }
                else if (sps.vuiParams != null) {
                    // Devices that didn't/couldn't get bitstream restrictions before GFE 2.5.11
                    // will continue to not receive them now
                    sps.vuiParams.bitstreamRestriction = null;
                }

                // If we need to hack this SPS to say we're baseline, do so now
                if (needsBaselineSpsHack) {
                    LimeLog.info("Hacking SPS to baseline");
                    sps.profileIdc = 66;
                    savedSps = sps;
                }

                // Patch the SPS constraint flags
                doProfileSpecificSpsPatching(sps);

                // The H264Utils.writeSPS function safely handles
                // Annex B NALUs (including NALUs with escape sequences)
                ByteBuffer escapedNalu;
                try {
                    escapedNalu = H264Utils.writeSPS(sps, decodeUnitLength);
                } catch (RuntimeException invalidSps) {
                    return MoonBridge.DR_NEED_IDR;
                }

                // Construct the patched SPS
                byte[] naluBuffer = new byte[startSeqLen + 1 + escapedNalu.limit()];
                System.arraycopy(decodeUnitData, 0, naluBuffer, 0, startSeqLen + 1);
                escapedNalu.get(naluBuffer, startSeqLen + 1, escapedNalu.limit());

                // Batch this to submit together with other CSD per AOSP docs
                spsBuffers.add(naluBuffer);
                return MoonBridge.DR_OK;
            }
            else if (decodeUnitType == MoonBridge.BUFFER_TYPE_VPS) {
                numVpsIn++;

                // Batch this to submit together with other CSD per AOSP docs
                byte[] naluBuffer = new byte[decodeUnitLength];
                System.arraycopy(decodeUnitData, 0, naluBuffer, 0, decodeUnitLength);
                vpsBuffers.add(naluBuffer);
                return MoonBridge.DR_OK;
            }
            // Only the HEVC SPS hits this path (H.264 is handled above)
            else if (decodeUnitType == MoonBridge.BUFFER_TYPE_SPS) {
                numSpsIn++;

                // Batch this to submit together with other CSD per AOSP docs
                byte[] naluBuffer = new byte[decodeUnitLength];
                System.arraycopy(decodeUnitData, 0, naluBuffer, 0, decodeUnitLength);
                spsBuffers.add(naluBuffer);
                return MoonBridge.DR_OK;
            }
            else if (decodeUnitType == MoonBridge.BUFFER_TYPE_PPS) {
                numPpsIn++;

                // Batch this to submit together with other CSD per AOSP docs
                byte[] naluBuffer = new byte[decodeUnitLength];
                System.arraycopy(decodeUnitData, 0, naluBuffer, 0, decodeUnitLength);
                ppsBuffers.add(naluBuffer);
                return MoonBridge.DR_OK;
            }
            else if ((videoFormat & (MoonBridge.VIDEO_FORMAT_MASK_H264 | MoonBridge.VIDEO_FORMAT_MASK_H265)) != 0) {
                // If this is the first CSD blob or we aren't supporting fused IDR frames, we will
                // submit the CSD blob in a separate input buffer for each IDR frame.
                if (!submittedCsd || !fusedIdrFrame) {
                    if (!fetchNextInputBuffer()) {
                        return MoonBridge.DR_NEED_IDR;
                    }

                    // Submit all CSD when we receive the first non-CSD blob in an IDR frame
                    if (!ensureCodecSpace(DecoderInputBufferSizing.combinedBytes(0,
                            vpsBuffers, spsBuffers, ppsBuffers))) return MoonBridge.DR_NEED_IDR;
                    for (byte[] vpsBuffer : vpsBuffers) {
                        nextInputBuffer.put(vpsBuffer);
                    }
                    for (byte[] spsBuffer : spsBuffers) {
                        nextInputBuffer.put(spsBuffer);
                    }
                    for (byte[] ppsBuffer : ppsBuffers) {
                        nextInputBuffer.put(ppsBuffer);
                    }

                    if (!queueNextInputBuffer(0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)) {
                        return MoonBridge.DR_NEED_IDR;
                    }

                    // Remember that we already submitted CSD for this frame, so we don't do it
                    // again in the fused IDR case below.
                    csdSubmittedForThisFrame = true;

                    // Remember that we submitted CSD globally for this MediaCodec instance
                    submittedCsd = true;

                    if (needsBaselineSpsHack) {
                        needsBaselineSpsHack = false;

                        if (!replaySps()) {
                            return MoonBridge.DR_NEED_IDR;
                        }

                        LimeLog.info("SPS replay complete");
                    }
                }
            }
        }

        recordFrameReceived(frameHostProcessingLatency, receiveTimeUs, enqueueTimeUs);

        if (!fetchNextInputBuffer()) {
            return MoonBridge.DR_NEED_IDR;
        }

        int codecFlags = 0;

        if (frameType == MoonBridge.FRAME_TYPE_IDR) {
            codecFlags |= MediaCodec.BUFFER_FLAG_SYNC_FRAME;

            // If we are using fused IDR frames, submit the CSD with each IDR frame
            if (fusedIdrFrame && !csdSubmittedForThisFrame) {
                if (!ensureCodecSpace(DecoderInputBufferSizing.combinedBytes(decodeUnitLength,
                        vpsBuffers, spsBuffers, ppsBuffers))) return MoonBridge.DR_NEED_IDR;
                for (byte[] vpsBuffer : vpsBuffers) {
                    nextInputBuffer.put(vpsBuffer);
                }
                for (byte[] spsBuffer : spsBuffers) {
                    nextInputBuffer.put(spsBuffer);
                }
                for (byte[] ppsBuffer : ppsBuffers) {
                    nextInputBuffer.put(ppsBuffer);
                }
            }
        }

        long timestampUs = separateBoxInput
                ? boxRtpClock.forDecoder(presentationTimeUs, lastTimestampUs, frameNumber) : presentationTimeUs;
        if (timestampUs <= lastTimestampUs) {
            // We can't submit multiple buffers with the same timestamp
            // so bump it up by one before queuing
            timestampUs = lastTimestampUs + 1;
        }
        lastTimestampUs = timestampUs;

        numFramesIn++;

        if (!ensureCodecSpace(decodeUnitLength)) return MoonBridge.DR_NEED_IDR;

        // Only write to a buffer we currently own. Never retain a packet chain
        // across queueInputBuffer, a decoder reset, or a callback return.
        if (borrowed) {
            if (!com.limelight.nvstream.jni.CodecPicture.write(nextInputBuffer, decodeUnitData, decodeUnitLength))
                return MoonBridge.DR_NEED_IDR;
        } else {
            nextInputBuffer.put(decodeUnitData, 0, decodeUnitLength);
        }

        VulkanRendererBridge vulkan = vulkanRenderer;
        if (vulkan != null) {
            vulkan.noteFrameReceived(timestampUs, receiveTimeUs, enqueueTimeUs, frameHostProcessingLatency);
        }

        BoxTrace queuedTrace = trace();
        if (queuedTrace != null) queuedTrace.queue(frameNumber, timestampUs, System.nanoTime());
        if (!queueNextInputBuffer(timestampUs, codecFlags)) {
            return MoonBridge.DR_NEED_IDR;
        }

        return MoonBridge.DR_OK;
    }

    private void recordFrameReceived(char frameHostProcessingLatency, long receiveTimeUs, long enqueueTimeUs) {
        if (frameHostProcessingLatency != 0) {
            if (activeWindowVideoStats.minHostProcessingLatency != 0) {
                activeWindowVideoStats.minHostProcessingLatency = (char) Math.min(activeWindowVideoStats.minHostProcessingLatency, frameHostProcessingLatency);
            } else {
                activeWindowVideoStats.minHostProcessingLatency = frameHostProcessingLatency;
            }
            activeWindowVideoStats.framesWithHostProcessingLatency += 1;
        }
        activeWindowVideoStats.maxHostProcessingLatency = (char) Math.max(activeWindowVideoStats.maxHostProcessingLatency, frameHostProcessingLatency);
        activeWindowVideoStats.totalHostProcessingLatency += frameHostProcessingLatency;

        activeWindowVideoStats.totalFramesReceived++;
        activeWindowVideoStats.totalFrames++;

        if (!FRAME_RENDER_TIME_ONLY) {
            // Count time from first packet received to enqueue time as receive time
            // We will count DU queue time as part of decoding, because it is directly
            // caused by a slow decoder.
            activeWindowVideoStats.recordAssembly(receiveTimeUs, enqueueTimeUs);
        }
    }

    private int submitPyrowaveFrame(byte[] decodeUnitData, int decodeUnitLength, char frameHostProcessingLatency,
                                    long receiveTimeUs, long enqueueTimeUs, long presentationTimeUs,
                                    int[] missingRanges, int[] recordStarts, int partialKind) {
        recordFrameReceived(frameHostProcessingLatency, receiveTimeUs, enqueueTimeUs);
        numFramesIn++;

        // A frame that lost packets or was cut short still arrives in sequence, so it isn't a
        // frame loss
        if (partialKind != MoonBridge.PARTIAL_KIND_NONE) {
            activeWindowVideoStats.framesPartial++;
        }

        VulkanRendererBridge vulkan = vulkanRenderer;
        if (vulkan == null) {
            return MoonBridge.DR_OK;
        }
        vulkan.noteFrameReceived(presentationTimeUs, receiveTimeUs, enqueueTimeUs, frameHostProcessingLatency);

        // Decoding finishes on the GPU later, so its time is taken from the renderer as the stats
        // window flips
        vulkan.submitPyrowaveFrame(decodeUnitData, decodeUnitLength, presentationTimeUs, enqueueTimeUs,
                missingRanges, recordStarts, partialKind);

        // Every frame decodes on its own, so a frame that couldn't be decoded needs no IDR
        // frame to recover from
        return MoonBridge.DR_OK;
    }

    // What decoding frames took, without waits (see VulkanRendererBridge.takeDecodedNs()). Kept in
    // nanoseconds, so the remainder under 1 ms carries over to the next window.
    private void addPyrowaveDecodeTime(long decodedNs) {
        pyrowaveDecodeNs += decodedNs;
        long decodeMs = pyrowaveDecodeNs / 1_000_000L;
        pyrowaveDecodeNs -= decodeMs * 1_000_000L;
        activeWindowVideoStats.decoderTimeMs += decodeMs;
        if (!USE_FRAME_RENDER_TIME) {
            activeWindowVideoStats.totalTimeUs += decodeMs * 1000L;
        }
    }

    private boolean ensureCodecSpace(long decodeUnitLength) {
        if (decodeUnitLength > nextInputBuffer.remaining()) {
            long total = nextInputBuffer.position() + decodeUnitLength;
            int requiredBytes = (int) Math.min(Integer.MAX_VALUE, total);
            int currentLimit = Math.max(requestedMaxInputSize, nextInputBuffer.limit());
            int expandedSize = DecoderInputBufferSizing.expandedInputBufferSize(currentLimit, requiredBytes);
            if (expandedSize > nextInputBuffer.limit() && codecRecoveryAttempts < CR_MAX_TRIES) {
                LimeLog.warning("Decode unit length " + decodeUnitLength + " exceeded input buffer " +
                        nextInputBuffer.limit() + "; restarting decoder with " + expandedSize + " bytes");
                requestedMaxInputSize = expandedSize;
                if (configuredFormat != null) {
                    configuredFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, expandedSize);
                }
                nextInputBuffer.clear();
                if (!codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_NONE, CR_RECOVERY_TYPE_RESTART)) {
                    codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_FLUSH, CR_RECOVERY_TYPE_RESTART);
                }
                doCodecRecoveryIfRequired(CR_FLAG_INPUT_THREAD);
                return false;
            }
            IllegalArgumentException exception = new IllegalArgumentException(
                    "Decode unit length "+decodeUnitLength+" too large for input buffer "+nextInputBuffer.limit());
            if (!reportedCrash) {
                reportedCrash = true;
                crashListener.notifyCrash(exception);
            }
            throw new RendererException(this, exception);
        }

        return true;
    }

    private boolean replaySps() {
        if (!fetchNextInputBuffer()) {
            return false;
        }

        // Switch the H264 profile back to high
        savedSps.profileIdc = 100;

        // Patch the SPS constraint flags
        doProfileSpecificSpsPatching(savedSps);

        // The H264Utils.writeSPS function safely handles
        // Annex B NALUs (including NALUs with escape sequences)
        ByteBuffer escapedNalu = H264Utils.writeSPS(savedSps, 128);
        if (!ensureCodecSpace(5L + escapedNalu.remaining())) return false;
        nextInputBuffer.put(new byte[]{0x00, 0x00, 0x00, 0x01, 0x67});
        nextInputBuffer.put(escapedNalu);

        // No need for the SPS anymore
        savedSps = null;

        // Queue the new SPS
        return queueNextInputBuffer(0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG);
    }

    @Override
    public int getCapabilities() {
        int capabilities = 0;

        // Request the optimal number of slices per frame for this decoder
        capabilities |= MoonBridge.CAPABILITY_SLICES_PER_FRAME(optimalSlicesPerFrame);

        // Enable reference frame invalidation on supported hardware
        if (refFrameInvalidationAvc) {
            capabilities |= MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_AVC;
        }
        if (refFrameInvalidationHevc) {
            capabilities |= MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_HEVC;
        }
        if (refFrameInvalidationAv1) {
            capabilities |= MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_AV1;
        }

        // Enable direct submit on supported hardware
        if (directSubmit) {
            capabilities |= MoonBridge.CAPABILITY_DIRECT_SUBMIT;
        }

        // PyroWave frames stand alone, so one that lost packets can still be decoded from the
        // blocks that arrived, with some blur where they're missing, rather than dropped
        if (prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE && isPyrowaveSupported()) {
            capabilities |= MoonBridge.CAPABILITY_PARTIAL_FRAMES;
        }

        return capabilities;
    }

    public int getAverageEndToEndLatency() {
        return globalVideoStats.averageClientMs();
    }

    public int getAverageDecoderLatency() {
        return Math.round(globalVideoStats.averageDecodeMs(pyrowave));
    }

    private void markPtsDequeuedWithoutRender(long presentationTimeUs) {
        submissionTimes.discard(presentationTimeUs, useAsyncCodec);
    }

    private void markPtsDequeuedBefore(long latestPtsUs) {
        submissionTimes.discardBefore(latestPtsUs);
    }

    // Update stats using real decode time: enqueue->dequeue, excluding downstream render/swap time.
    private void updateDecodeLatencyStats(long presentationTimeUs, long dequeueDoneNs) {
        synchronized (submissionTimes) {
            long decNs = submissionTimes.takeElapsedNs(presentationTimeUs, dequeueDoneNs);
            if (decNs >= 0 && decNs < 1_000_000_000L) {
                mediaCodecDecodeNs += decNs;
                mediaCodecPeakNs = Math.max(mediaCodecPeakNs, decNs);
                mediaCodecDecodeSamples++;
            }
        }
    }

    // Escalating 3-stage stall watchdog (1200 ms pending >= 4 frames -> IDR -> Flush -> Restart)
    private void checkForOutputStall() {
        if (stopping || pyrowave || codecRecoveryType.get() != CR_RECOVERY_TYPE_NONE) {
            return;
        }
        int pendingCount = submissionTimes.size();
        DecoderStallWatchdog.Action action = stallWatchdog.poll(
                SystemClock.elapsedRealtime(), pendingCount, lastInputQueuedRealtimeMs);
        if (action == DecoderStallWatchdog.Action.REQUEST_IDR) {
            LimeLog.warning("Decoder output stalled with " + pendingCount + " queued frames; requesting IDR");
            MoonBridge.requestIdrFrame();
        }
        else if (action == DecoderStallWatchdog.Action.FLUSH) {
            LimeLog.warning("Decoder output still stalled after IDR; flushing decoder");
            codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_NONE, CR_RECOVERY_TYPE_FLUSH);
            MoonBridge.requestIdrFrame();
        }
        else if (action == DecoderStallWatchdog.Action.RESTART) {
            if (codecRecoveryAttempts < CR_MAX_TRIES) {
                LimeLog.warning("Decoder output stalled after flush; restarting decoder");
                if (!codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_NONE, CR_RECOVERY_TYPE_RESTART)) {
                    codecRecoveryType.compareAndSet(CR_RECOVERY_TYPE_FLUSH, CR_RECOVERY_TYPE_RESTART);
                }
                MoonBridge.requestIdrFrame();
            }
        }
    }

    static class DecoderHungException extends RuntimeException {
        private int hangTimeMs;

        DecoderHungException(int hangTimeMs) {
            this.hangTimeMs = hangTimeMs;
        }

        public String toString() {
            String str = "";

            str += "Hang time: "+hangTimeMs+" ms"+ RendererException.DELIMITER;
            str += super.toString();

            return str;
        }
    }

    static class RendererException extends RuntimeException {
        private static final long serialVersionUID = 8985937536997012406L;
        protected static final String DELIMITER = BuildConfig.DEBUG ? "\n" : " | ";

        private String text;

        RendererException(MediaCodecDecoderRenderer renderer, Exception e) {
            this.text = generateText(renderer, e);
        }

        public String toString() {
            return text;
        }

        private String generateText(MediaCodecDecoderRenderer renderer, Exception originalException) {
            String str;

            if (renderer.numVpsIn == 0 && renderer.numSpsIn == 0 && renderer.numPpsIn == 0) {
                str = "PreSPSError";
            }
            else if (renderer.numSpsIn > 0 && renderer.numPpsIn == 0) {
                str = "PrePPSError";
            }
            else if (renderer.numPpsIn > 0 && renderer.numFramesIn == 0) {
                str = "PreIFrameError";
            }
            else if (renderer.numFramesIn > 0 && renderer.outputFormat == null) {
                str = "PreOutputConfigError";
            }
            else if (renderer.outputFormat != null && renderer.numFramesOut == 0) {
                str = "PreOutputError";
            }
            else if (renderer.numFramesOut <= renderer.refreshRate * 30) {
                str = "EarlyOutputError";
            }
            else {
                str = "ErrorWhileStreaming";
            }

            str += "Format: "+String.format("%x", renderer.videoFormat)+DELIMITER;
            str += "AVC Decoder: "+((renderer.avcDecoder != null) ? renderer.avcDecoder.getName():"(none)")+DELIMITER;
            str += "HEVC Decoder: "+((renderer.hevcDecoder != null) ? renderer.hevcDecoder.getName():"(none)")+DELIMITER;
            str += "AV1 Decoder: "+((renderer.av1Decoder != null) ? renderer.av1Decoder.getName():"(none)")+DELIMITER;
            if (renderer.avcDecoder != null) {
                Range<Integer> avcWidthRange = renderer.avcDecoder.getCapabilitiesForType("video/avc").getVideoCapabilities().getSupportedWidths();
                str += "AVC supported width range: "+avcWidthRange+DELIMITER;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    try {
                        Range<Double> avcFpsRange = renderer.avcDecoder.getCapabilitiesForType("video/avc").getVideoCapabilities().getAchievableFrameRatesFor(renderer.initialWidth, renderer.initialHeight);
                        str += "AVC achievable FPS range: "+avcFpsRange+DELIMITER;
                    } catch (IllegalArgumentException e) {
                        str += "AVC achievable FPS range: UNSUPPORTED!"+DELIMITER;
                    }
                }
            }
            if (renderer.hevcDecoder != null) {
                Range<Integer> hevcWidthRange = renderer.hevcDecoder.getCapabilitiesForType("video/hevc").getVideoCapabilities().getSupportedWidths();
                str += "HEVC supported width range: "+hevcWidthRange+DELIMITER;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    try {
                        Range<Double> hevcFpsRange = renderer.hevcDecoder.getCapabilitiesForType("video/hevc").getVideoCapabilities().getAchievableFrameRatesFor(renderer.initialWidth, renderer.initialHeight);
                        str += "HEVC achievable FPS range: " + hevcFpsRange + DELIMITER;
                    } catch (IllegalArgumentException e) {
                        str += "HEVC achievable FPS range: UNSUPPORTED!"+DELIMITER;
                    }
                }
            }
            if (renderer.av1Decoder != null) {
                Range<Integer> av1WidthRange = renderer.av1Decoder.getCapabilitiesForType("video/av01").getVideoCapabilities().getSupportedWidths();
                str += "AV1 supported width range: "+av1WidthRange+DELIMITER;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    try {
                        Range<Double> av1FpsRange = renderer.av1Decoder.getCapabilitiesForType("video/av01").getVideoCapabilities().getAchievableFrameRatesFor(renderer.initialWidth, renderer.initialHeight);
                        str += "AV1 achievable FPS range: " + av1FpsRange + DELIMITER;
                    } catch (IllegalArgumentException e) {
                        str += "AV1 achievable FPS range: UNSUPPORTED!"+DELIMITER;
                    }
                }
            }
            str += "Configured format: "+renderer.configuredFormat+DELIMITER;
            str += "Input format: "+renderer.inputFormat+DELIMITER;
            str += "Output format: "+renderer.outputFormat+DELIMITER;
            str += "Adaptive playback: "+renderer.adaptivePlayback+DELIMITER;
            str += "GL Renderer: "+renderer.glRenderer+DELIMITER;
            //str += "Build fingerprint: "+Build.FINGERPRINT+DELIMITER;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                str += "SOC: "+Build.SOC_MANUFACTURER+" - "+Build.SOC_MODEL+DELIMITER;
                str += "Performance class: "+Build.VERSION.MEDIA_PERFORMANCE_CLASS+DELIMITER;
                /*str += "Vendor params: ";
                List<String> params = renderer.videoDecoder.getSupportedVendorParameters();
                if (params.isEmpty()) {
                    str += "NONE";
                }
                else {
                    for (String param : params) {
                        str += param + " ";
                    }
                }
                str += DELIMITER;*/
            }
            str += "Consecutive crashes: "+renderer.consecutiveCrashCount+DELIMITER;
            str += "RFI active: "+renderer.refFrameInvalidationActive+DELIMITER;
            str += "Using modern SPS patching: "+(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)+DELIMITER;
            str += "Fused IDR frames: "+renderer.fusedIdrFrame+DELIMITER;
            str += "Video dimensions: "+renderer.initialWidth+"x"+renderer.initialHeight+DELIMITER;
            str += "FPS target: "+renderer.refreshRate+DELIMITER;
            str += "Bitrate: "+renderer.prefs.bitrate+" Kbps"+DELIMITER;
            str += "CSD stats: "+renderer.numVpsIn+", "+renderer.numSpsIn+", "+renderer.numPpsIn+DELIMITER;
            str += "Frames in-out: "+renderer.numFramesIn+", "+renderer.numFramesOut+DELIMITER;
            str += "Total frames received: "+renderer.globalVideoStats.totalFramesReceived+DELIMITER;
            str += "Total frames rendered: "+renderer.globalVideoStats.totalFramesRendered+DELIMITER;
            str += "Frame losses: "+renderer.globalVideoStats.framesLost+" in "+renderer.globalVideoStats.frameLossEvents+" loss events"+DELIMITER;
            if (renderer.pyrowave) {
                str += "Partial frames: "+renderer.globalVideoStats.framesPartial+DELIMITER;
            }
            str += "Average end-to-end client latency: "+renderer.getAverageEndToEndLatency()+"ms"+DELIMITER;
            str += "Average hardware decoder latency: "+renderer.getAverageDecoderLatency()+"ms"+DELIMITER;
            str += "Frame pacing mode: "+renderer.prefs.framePacing+DELIMITER;
            str += "Video renderer: "+(renderer.vulkanRenderer != null ? "Vulkan" : "Direct")+DELIMITER;

            if (originalException instanceof CodecException) {
                CodecException ce = (CodecException) originalException;

                str += "Diagnostic Info: " + ce.getDiagnosticInfo() + DELIMITER;
                str += "Recoverable: " + ce.isRecoverable() + DELIMITER;
                str += "Transient: " + ce.isTransient() + DELIMITER;

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    str += "Codec Error Code: " + ce.getErrorCode() + DELIMITER;
                }
            }

            str += originalException.toString();

            return str;
        }
    }

    private void applySurfaceFrameRate(android.view.Surface surface, float surfaceFrameRate) {
        if (surface == null) return;
        try {
            // API 31+ supports seamless-only fixed source frame rate switching; API 30 supports
            // fixed source without the change strategy flag.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                surface.setFrameRate(surfaceFrameRate,
                        android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                        android.view.Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
                LimeLog.info("Applied Surface frame rate (S+): " + surfaceFrameRate + " Hz");
            }
            else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                surface.setFrameRate(surfaceFrameRate,
                        android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
                LimeLog.info("Applied Surface frame rate: " + surfaceFrameRate + " Hz");
            }
        } catch (Throwable t) {
            // best-effort
        }
    }
}
