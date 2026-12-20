package com.limelight.preferences;

import android.content.SharedPreferences;
import android.content.Context;
import android.content.pm.PackageManager;
import android.preference.PreferenceManager;
import com.limelight.BuildConfig;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, instrumentedPackages = {"com.limelight.nvstream.jni"})
public class DirectBoxProfileTest {
    @Test public void releaseEntryPointAppliesProfileOnTvBeforeTheFirstStream() {
        Assume.assumeTrue(BuildConfig.DIRECT_BOX_PROFILE);
        Context context = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(context.getPackageManager()).setSystemFeature(PackageManager.FEATURE_LEANBACK, true);
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit();
        PreferenceConfiguration config = PreferenceConfiguration.readPreferences(context);
        assertEquals(80_000, config.bitrate);
        assertEquals(80_000, PreferenceConfiguration.getDefaultBitrate(context, "1920x1080", "60"));
        assertEquals(PreferenceConfiguration.VideoRendererOption.DIRECT, config.videoRenderer);
        assertFalse(config.stretchVideo);
        assertFalse(config.enablePerfOverlay);
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putBoolean("checkbox_enable_perf_overlay", true).commit();
        assertTrue(PreferenceConfiguration.readPreferences(context).enablePerfOverlay);
    }

    @Test public void freshInstallAndExisting333GetTheProfileOnlyOnce() {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(RuntimeEnvironment.getApplication());
        for (int saved : new int[] {0, 35_000, 96_000}) {
            prefs.edit().clear().commit();
            if (saved > 0) {
                prefs.edit().putBoolean("mibox_tv_gaming_defaults_v9", true)
                        .putInt("seekbar_bitrate_kbps", saved).putString("list_resolution_fps", "720p30")
                        .putString("frame_pacing", "balanced").putBoolean("checkbox_absolute_mouse_mode", true)
                        .putBoolean("checkbox_async_decode", true).putBoolean("checkbox_stretch_video", true).commit();
            }
            PreferenceConfiguration.seedTvGamingDefaultsIfNeeded(prefs, true);
            PreferenceConfiguration.applyDirectBoxProfile(prefs);
            PreferenceConfiguration c = PreferenceConfiguration.readPreferences(RuntimeEnvironment.getApplication());
            assertEquals(1920, c.width);
            assertEquals(1080, c.height);
            assertEquals(60, c.fps);
            assertEquals(Math.max(saved, 80_000), c.bitrate);
            assertEquals(PreferenceConfiguration.FormatOption.FORCE_HEVC, c.videoFormat);
            assertEquals(PreferenceConfiguration.VideoRendererOption.DIRECT, c.videoRenderer);
            assertEquals(PreferenceConfiguration.FRAME_PACING_MIBOX_60HZ, c.framePacing);
            assertFalse(c.stretchVideo || c.absoluteMouseMode || c.asyncDecode || c.asyncLfr || c.syncLfr);
            assertEquals(100, c.miBoxMouseSensitivity);
            prefs.edit().putInt("seekbar_bitrate_kbps", 72_000).apply();
            PreferenceConfiguration.applyDirectBoxProfile(prefs);
            assertEquals(72_000, prefs.getInt("seekbar_bitrate_kbps", 0));
        }
    }

    @Test public void tvMigrationPreservesValidLegacyMegabitsAndRejectsOverflow() {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(RuntimeEnvironment.getApplication());
        for (int legacyMbps : new int[] {95, Integer.MAX_VALUE}) {
            prefs.edit().clear().putInt("seekbar_bitrate", legacyMbps).commit();
            PreferenceConfiguration.seedTvGamingDefaultsIfNeeded(prefs, true);
            PreferenceConfiguration.applyDirectBoxProfile(prefs);
            assertEquals(legacyMbps == 95 ? 95_000 : 80_000, prefs.getInt("seekbar_bitrate_kbps", 0));
        }
    }
}
