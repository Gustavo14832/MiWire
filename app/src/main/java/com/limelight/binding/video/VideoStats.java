package com.limelight.binding.video;

class VideoStats {

    long decoderTimeMs;
    int decoderSamples;
    long decoderPeakNs;
    long totalTimeUs;
    long totalFrames;
    int totalFramesReceived;
    int totalFramesRendered;
    int totalFramesDecoded;
    int frameLossEvents;
    long framesLost;
    int framesPartial;
    char minHostProcessingLatency;
    char maxHostProcessingLatency;
    long totalHostProcessingLatency;
    int framesWithHostProcessingLatency;
    long measurementStartTimestamp;

    void recordAssembly(long receiveUs, long enqueueUs) {
        if (enqueueUs >= receiveUs) totalTimeUs += enqueueUs - receiveUs;
    }

    int averageClientMs() {
        return totalFramesReceived == 0 ? 0 : Math.round(totalTimeUs / (1000f * totalFramesReceived));
    }

    float averageDecodeMs(boolean pyrowave) {
        // PyroWave reports aggregate GPU time per window. MediaCodec reports matched output samples.
        int count = pyrowave ? totalFramesReceived : decoderSamples;
        return count == 0 ? 0f : (float) decoderTimeMs / count;
    }

    void add(VideoStats other) {
        this.decoderTimeMs += other.decoderTimeMs;
        this.decoderSamples += other.decoderSamples;
        this.decoderPeakNs = Math.max(this.decoderPeakNs, other.decoderPeakNs);
        this.totalTimeUs += other.totalTimeUs;
        this.totalFrames += other.totalFrames;
        this.totalFramesReceived += other.totalFramesReceived;
        this.totalFramesRendered += other.totalFramesRendered;
        this.totalFramesDecoded += other.totalFramesDecoded;
        this.frameLossEvents += other.frameLossEvents;
        this.framesLost += other.framesLost;
        this.framesPartial += other.framesPartial;

        if (this.minHostProcessingLatency == 0) {
            this.minHostProcessingLatency = other.minHostProcessingLatency;
        } else if (other.minHostProcessingLatency != 0) {
            this.minHostProcessingLatency = (char) Math.min(this.minHostProcessingLatency, other.minHostProcessingLatency);
        }
        this.maxHostProcessingLatency = (char) Math.max(this.maxHostProcessingLatency, other.maxHostProcessingLatency);
        this.totalHostProcessingLatency += other.totalHostProcessingLatency;
        this.framesWithHostProcessingLatency += other.framesWithHostProcessingLatency;

        if (this.measurementStartTimestamp == 0) {
            this.measurementStartTimestamp = other.measurementStartTimestamp;
        }

        assert other.measurementStartTimestamp >= this.measurementStartTimestamp;
    }

    void copy(VideoStats other) {
        this.decoderTimeMs = other.decoderTimeMs;
        this.decoderSamples = other.decoderSamples;
        this.decoderPeakNs = other.decoderPeakNs;
        this.totalTimeUs = other.totalTimeUs;
        this.totalFrames = other.totalFrames;
        this.totalFramesReceived = other.totalFramesReceived;
        this.totalFramesRendered = other.totalFramesRendered;
        this.totalFramesDecoded = other.totalFramesDecoded;
        this.frameLossEvents = other.frameLossEvents;
        this.framesLost = other.framesLost;
        this.framesPartial = other.framesPartial;
        this.minHostProcessingLatency = other.minHostProcessingLatency;
        this.maxHostProcessingLatency = other.maxHostProcessingLatency;
        this.totalHostProcessingLatency = other.totalHostProcessingLatency;
        this.framesWithHostProcessingLatency = other.framesWithHostProcessingLatency;
        this.measurementStartTimestamp = other.measurementStartTimestamp;
    }

    void clear() {
        this.decoderTimeMs = 0;
        this.decoderSamples = 0;
        this.decoderPeakNs = 0;
        this.totalTimeUs = 0;
        this.totalFrames = 0;
        this.totalFramesReceived = 0;
        this.totalFramesRendered = 0;
        this.totalFramesDecoded = 0;
        this.frameLossEvents = 0;
        this.framesLost = 0;
        this.framesPartial = 0;
        this.minHostProcessingLatency = 0;
        this.maxHostProcessingLatency = 0;
        this.totalHostProcessingLatency = 0;
        this.framesWithHostProcessingLatency = 0;
        this.measurementStartTimestamp = 0;
    }

    float framePercentage(long frameCount) {
        return totalFrames > 0 ? frameCount * 100f / totalFrames : 0f;
    }

    VideoStatsFps getFps(long windowEndMs) {
        float elapsed = (windowEndMs - this.measurementStartTimestamp) / (float) 1000;

        VideoStatsFps fps = new VideoStatsFps();
        if (elapsed > 0) {
            fps.totalFps = this.totalFrames / elapsed;
            fps.receivedFps = this.totalFramesReceived / elapsed;
            fps.renderedFps = this.totalFramesRendered / elapsed;
            fps.decodedFps = this.totalFramesDecoded / elapsed;
        }
        return fps;
    }
}

class VideoStatsFps {

    float totalFps;
    float receivedFps;
    float renderedFps;
    float decodedFps;
}
