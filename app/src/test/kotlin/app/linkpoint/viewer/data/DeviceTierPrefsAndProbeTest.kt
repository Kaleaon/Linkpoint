package app.linkpoint.viewer.data

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.DeviceTierThresholds
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.scene.GLOW_DEFAULT
import app.linkpoint.core.scene.SHADOW_DETAIL_DEFAULT
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.world.DeviceCapabilityProbe
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.WorldRenderOptimization
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class DeviceTierPrefsAndProbeTest {

    private fun freshSharedPreferences(name: String): SharedPreferences {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sp = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        return sp
    }

    @Test
    fun `constrained tier defaults apply to empty SharedPreferences without writing keys`() {
        val sp = freshSharedPreferences("device_tier_constrained_test")
        val prefs = Prefs(sp, DeviceTierDefaults.CONSTRAINED)

        assertEquals(0, prefs.shadowDetail)
        assertEquals(SsaoQuality.OFF, prefs.ssaoQuality)
        assertFalse(prefs.glowOn)
        assertFalse(prefs.dynamicSkyIbl)
        assertEquals(64f, prefs.drawDistanceMeters, 0.001f)
        assertEquals(500, prefs.maxDrawnObjects)
        assertEquals(128, prefs.vramBudgetMb)
        assertFalse(prefs.predictiveTexturePreloading)
        assertFalse(prefs.keepWorldSceneInBackground)
        assertFalse(prefs.crtEffectsEnabled)
        assertFalse(prefs.glassEffectsEnabled)
        assertEquals(512, prefs.cacheTotalLimitMb)

        // Reading fallbacks must never write keys into SharedPreferences.
        assertTrue(sp.all.isEmpty())

        // Exporting settings backup must contain zero tier-default keys.
        val backup = prefs.exportSettingsBackup(appVersion = "test")
        assertTrue(backup.categories.values.all { it.isEmpty() })
    }

    @Test
    fun `high-end tier defaults preserve full flagship defaults without writing keys`() {
        val sp = freshSharedPreferences("device_tier_high_end_test")
        val prefs = Prefs(sp, DeviceTierDefaults.HIGH_END)

        assertEquals(SHADOW_DETAIL_DEFAULT, prefs.shadowDetail)
        assertEquals(SsaoQuality.MEDIUM, prefs.ssaoQuality)
        assertEquals(GLOW_DEFAULT, prefs.glowOn)
        assertTrue(prefs.dynamicSkyIbl)
        assertEquals(WorldRenderOptimization.DEFAULT_DRAW_DISTANCE_METERS, prefs.drawDistanceMeters, 0.001f)
        assertEquals(WorldRenderOptimization.DEFAULT_DRAWN_OBJECTS, prefs.maxDrawnObjects)
        assertEquals(256, prefs.vramBudgetMb)
        assertTrue(prefs.predictiveTexturePreloading)
        assertTrue(prefs.keepWorldSceneInBackground)
        assertTrue(prefs.crtEffectsEnabled)
        assertTrue(prefs.glassEffectsEnabled)
        assertEquals(AssetCacheManager.DEFAULT_TOTAL_CACHE_MB, prefs.cacheTotalLimitMb)

        assertTrue(sp.all.isEmpty())
        val backup = prefs.exportSettingsBackup(appVersion = "test")
        assertTrue(backup.categories.values.all { it.isEmpty() })
    }

    @Test
    fun `explicit user writes persist in SharedPreferences and override tier defaults across restarts`() {
        val sp = freshSharedPreferences("device_tier_override_test")
        val firstLaunch = Prefs(sp, DeviceTierDefaults.CONSTRAINED)
        firstLaunch.shadowDetail = 2
        firstLaunch.ssaoQuality = SsaoQuality.HIGH
        firstLaunch.glowOn = true
        firstLaunch.drawDistanceMeters = 192f
        firstLaunch.cacheTotalLimitMb = 1024

        // Simulated restart on the same constrained device.
        val secondLaunch = Prefs(sp, DeviceTierDefaults.CONSTRAINED)
        assertEquals(2, secondLaunch.shadowDetail)
        assertEquals(SsaoQuality.HIGH, secondLaunch.ssaoQuality)
        assertTrue(secondLaunch.glowOn)
        assertEquals(192f, secondLaunch.drawDistanceMeters, 0.001f)
        assertEquals(1024, secondLaunch.cacheTotalLimitMb)
        // Untouched keys still resolve to constrained defaults.
        assertFalse(secondLaunch.crtEffectsEnabled)
        assertFalse(secondLaunch.glassEffectsEnabled)
        assertEquals(500, secondLaunch.maxDrawnObjects)

        val backup = secondLaunch.exportSettingsBackup(appVersion = "test")
        val exportedKeys = backup.categories.values.flatMap { it.keys }.toSet()
        assertEquals(
            setOf(
                "shadow_detail",
                "ssao_quality",
                "glow_on",
                "draw_distance_meters",
                "cache_total_limit_mb",
            ),
            exportedKeys,
        )
    }

    @Test
    fun `DeviceCapabilityProbe classifies constrained, standard, and high-end ActivityManager profiles`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val shadowAm = shadowOf(am)

        // Low-RAM device -> CONSTRAINED.
        shadowAm.setIsLowRamDevice(true)
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 8L * DeviceTierThresholds.BYTES_PER_GIB })
        val lowRamProfile = DeviceCapabilityProbe.probeHardwareProfile(context)
        assertTrue(lowRamProfile.isLowRamDevice)
        assertEquals(DeviceTier.CONSTRAINED, DeviceCapabilityProbe.probeDeviceTier(context))

        // 3 GiB non-low-RAM device -> CONSTRAINED.
        shadowAm.setIsLowRamDevice(false)
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 3L * DeviceTierThresholds.BYTES_PER_GIB })
        assertEquals(DeviceTier.CONSTRAINED, DeviceCapabilityProbe.probeDeviceTier(context))

        // 6 GiB non-low-RAM device -> STANDARD.
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 6L * DeviceTierThresholds.BYTES_PER_GIB })
        assertEquals(DeviceTier.STANDARD, DeviceCapabilityProbe.probeDeviceTier(context))

        // 12 GiB non-low-RAM device -> HIGH_END.
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 12L * DeviceTierThresholds.BYTES_PER_GIB })
        assertEquals(DeviceTier.HIGH_END, DeviceCapabilityProbe.probeDeviceTier(context))
    }

    @Test
    fun `ViewerHost resetGraphicsToRecommended applies tier-specific GraphicsPreset`() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        val constrainedHost = ViewerHost(app, Prefs(freshSharedPreferences("host_constrained"), DeviceTierDefaults.CONSTRAINED))
        constrainedHost.applyGraphicsPreset(GraphicsPreset.ULTRA)
        constrainedHost.resetGraphicsToRecommended()
        assertEquals(GraphicsPreset.LOW, constrainedHost.recommendedGraphicsPreset)
        assertTrue(constrainedHost.currentGraphicsSnapshot().approxEquals(GraphicsPreset.LOW.toSnapshot()))

        val standardHost = ViewerHost(app, Prefs(freshSharedPreferences("host_standard"), DeviceTierDefaults.STANDARD))
        standardHost.applyGraphicsPreset(GraphicsPreset.ULTRA)
        standardHost.resetGraphicsToRecommended()
        assertEquals(GraphicsPreset.MID, standardHost.recommendedGraphicsPreset)
        assertTrue(standardHost.currentGraphicsSnapshot().approxEquals(GraphicsPreset.MID.toSnapshot()))

        val highEndHost = ViewerHost(app, Prefs(freshSharedPreferences("host_high_end"), DeviceTierDefaults.HIGH_END))
        highEndHost.applyGraphicsPreset(GraphicsPreset.LOW)
        highEndHost.resetGraphicsToRecommended()
        assertEquals(GraphicsPreset.HIGH, highEndHost.recommendedGraphicsPreset)
        assertTrue(highEndHost.currentGraphicsSnapshot().approxEquals(GraphicsPreset.HIGH.toSnapshot()))
    }
}
