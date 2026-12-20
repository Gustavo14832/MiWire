package com.limelight.binding.video;

/** Matches the longest gap at decoder submission to the same frame pair at earlier stages. */
final class FrameArrivalTiming {
    record Gap(long hostUs, long receiveUs, long assembledUs, long submitUs, long frameStep,
               long assemblyDurationUs, long handoffDurationUs) {}

    static long duration(long from, long to) {
        return from >= 0 && to >= from ? to - from : -1;
    }

    private int previousFrame;
    private long previousPtsUs;
    private long previousReceiveUs;
    private long previousEnqueueUs;
    private long previousSubmitUs;
    private long longestSubmitUs;
    private Gap longest;

    // Called only by the submit thread, once per frame, including the first NAL of an IDR.
    void record(int frame, long ptsUs, long receiveUs, long enqueueUs, long submitUs, long nativeSubmitUs) {
        long submitGapUs = submitUs - previousSubmitUs;
        if (previousSubmitUs != 0 && submitGapUs > longestSubmitUs) {
            longestSubmitUs = submitGapUs;
            long hostGapUs = ptsUs > previousPtsUs ? ptsUs - previousPtsUs : -1;
            long receiveGapUs = receiveUs - previousReceiveUs;
            long enqueueGapUs = enqueueUs - previousEnqueueUs;
            long frameStep = Math.max(0, frame - previousFrame);
            longest = new Gap(hostGapUs, receiveGapUs, enqueueGapUs, submitGapUs, frameStep,
                    duration(receiveUs, enqueueUs), duration(enqueueUs, nativeSubmitUs));
        }
        previousFrame = frame;
        previousPtsUs = ptsUs;
        previousReceiveUs = receiveUs;
        previousEnqueueUs = enqueueUs;
        previousSubmitUs = submitUs;
    }

    void reset() {
        previousSubmitUs = 0;
        longestSubmitUs = 0;
        longest = null;
    }

    Gap takeLongest() {
        Gap result = longest;
        longest = null;
        longestSubmitUs = 0;
        return result;
    }
}
