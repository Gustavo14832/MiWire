package com.limelight.binding.video;

import com.limelight.preferences.PreferenceConfiguration;
import org.junit.Test;

import static org.junit.Assert.*;

public class CodecRecoveryParticipantTest {
    @Test public void onlyAChoreographerThatReleasesCodecBuffersJoinsRecovery() {
        assertFalse(MediaCodecDecoderRenderer.choreographerUsesCodec(true,
                PreferenceConfiguration.FRAME_PACING_MIBOX_60HZ));
        assertTrue(MediaCodecDecoderRenderer.choreographerUsesCodec(true,
                PreferenceConfiguration.FRAME_PACING_BALANCED));
        assertFalse(MediaCodecDecoderRenderer.choreographerUsesCodec(false,
                PreferenceConfiguration.FRAME_PACING_BALANCED));
    }
}
