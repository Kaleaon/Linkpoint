package app.linkpoint.viewer.data

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ConfigurationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.DeviceTierThresholds
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.image.TextureMemoryTier
import app.linkpoint.core.scene.AvatarComplexity
import app.linkpoint.core.scene.GLOW_DEFAULT
import app.linkpoint.core.scene.SHADOW_DETAIL_DEFAULT
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.resolveDetectedTierLabelRes
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.DeviceCapabilityProbe
import app.linkpoint.viewer.world.FilamentBackendApi
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.VulkanCapabilityInfo
import app.linkpoint.viewer.world.WorldRenderOptimization
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class DeviceTierPrefsAndProbeTest {

    @Before
    fun setUp() {
        (ApplicationProvider.getApplicationContext<Context>() as? LinkpointApp)?.let { app ->
            runBlocking {
                app.host.renderBackendProbeJob?.join()
            }
        }
        RenderBackendProbe.resetGpuRendererCacheForTests()
    }

    @After
    fun tearDown() {
        RenderBackendProbe.resetGpuRendererCacheForTests()
    }

    private fun freshSharedPreferences(name: String): SharedPreferences {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sp = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        return sp
    }

    @Test
    fun `constrained tier defaults apply to empty SharedPreferences and ViewerHost without writing keys`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = freshSharedPreferences("device_tier_constrained_test")
        val prefs = Prefs(sp, DeviceTierDefaults.CONSTRAINED)

        assertEquals(0, prefs.shadowDetail)
        assertEquals(SsaoQuality.OFF, prefs.ssaoQuality)
        assertFalse(prefs.glowOn)
        assertFalse(prefs.dynamicSkyIbl)
        assertEquals(64f, prefs.drawDistanceMeters, 0.001f)
        assertEquals(350, prefs.maxDrawnObjects)
        assertEquals(64, prefs.vramBudgetMb)
        assertEquals(256, prefs.maxTextureDimension)
        assertEquals(0.75f, prefs.lodFactor, 0.001f)
        assertEquals(35_000, prefs.maxAvatarComplexity)
        assertEquals(AntiAliasingMode.NONE, prefs.antiAliasingMode)
        assertEquals(0.5f, prefs.shadowResolutionScale, 0.001f)
        assertEquals(FrameRateCap.FPS_30.key, prefs.frameRateCapKey)
        assertFalse(prefs.predictiveTexturePreloading)
        assertFalse(prefs.keepWorldSceneInBackground)
        assertFalse(prefs.auroraGodRaysEnabled)
        assertFalse(prefs.auroraSkyEnabled)
        assertFalse(prefs.pbrMaterialsEnabled)
        assertFalse(prefs.crtEffectsEnabled)
        assertFalse(prefs.glassEffectsEnabled)
        assertFalse(prefs.systemSearchIndexingEnabled)
        assertEquals(512, prefs.cacheTotalLimitMb)

        // Reading fallbacks must never write keys into SharedPreferences.
        assertTrue(sp.all.isEmpty())

        // Exporting settings backup must contain zero tier-default keys.
        val backup = prefs.exportSettingsBackup(appVersion = "test")
        assertTrue(backup.categories.values.all { it.isEmpty() })

        val host = ViewerHost(app, prefs)
        assertFalse(host.pbrMaterialsEnabled.value)
        assertEquals(256, host.maxTextureDimension.value)
        assertEquals(256, host.textures.maxDimension)
        assertEquals(64, host.vramBudgetMb.value)
        assertEquals(350, host.maxDrawnObjects.value)
        assertEquals(0.75f, host.lodFactor.value, 0.001f)
        assertEquals(35_000, host.maxAvatarComplexity.value)
        assertEquals(AntiAliasingMode.NONE, host.antiAliasingMode.value)
        assertEquals(0.5f, host.shadowResolutionScale.value, 0.001f)
        assertEquals(FrameRateCap.FPS_30, host.frameRateCap.value)
        assertFalse(host.auroraSettings.value.godRaysEnabled)
        assertFalse(host.auroraSettings.value.skyAuroraEnabled)
        assertFalse(host.systemSearchIndexingEnabled.value)
        assertEquals(DeviceTierDefaults.CONSTRAINED_APPSEARCH_MAX_LANDMARKS, host.appSearchIndexManager.maxLandmarks)
        assertEquals(DeviceTierDefaults.CONSTRAINED_APPSEARCH_MAX_FRIENDS, host.appSearchIndexManager.maxFriends)
        assertFalse(sp.contains("max_texture_dimension"))
        assertFalse(sp.contains("vram_budget_mb"))
        assertFalse(sp.contains("max_drawn_objects"))
        assertFalse(sp.contains("mesh_lod_factor"))
        assertFalse(sp.contains("max_avatar_complexity"))
        assertFalse(sp.contains("anti_aliasing_mode"))
        assertFalse(sp.contains("shadow_resolution_scale"))
        assertFalse(sp.contains("frame_rate_cap"))
        assertFalse(sp.contains("aurora_god_rays_enabled"))
        assertFalse(sp.contains("aurora_sky_enabled"))
        assertFalse(sp.contains(Prefs.KEY_SYSTEM_SEARCH_INDEXING_ENABLED))
    }

    @Test
    fun `standard and high-end tier defaults preserve full flagship defaults without writing keys`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        for (defaults in listOf(DeviceTierDefaults.STANDARD, DeviceTierDefaults.HIGH_END)) {
            val sp = freshSharedPreferences("device_tier_${defaults.tier.name.lowercase()}_test")
            val prefs = Prefs(sp, defaults)
            val expectedShadowDetail = if (defaults.tier == DeviceTier.STANDARD) 1 else SHADOW_DETAIL_DEFAULT
            val expectedShadowScale = if (defaults.tier == DeviceTier.STANDARD) 0.75f else 1.0f

            assertEquals(expectedShadowDetail, prefs.shadowDetail)
            assertEquals(SsaoQuality.MEDIUM, prefs.ssaoQuality)
            assertEquals(GLOW_DEFAULT, prefs.glowOn)
            assertTrue(prefs.dynamicSkyIbl)
            assertEquals(WorldRenderOptimization.DEFAULT_DRAW_DISTANCE_METERS, prefs.drawDistanceMeters, 0.001f)
            assertEquals(WorldRenderOptimization.DEFAULT_DRAWN_OBJECTS, prefs.maxDrawnObjects)
            assertEquals(256, prefs.vramBudgetMb)
            assertEquals(WorldRenderOptimization.DEFAULT_MAX_TEXTURE_DIMENSION, prefs.maxTextureDimension)
            assertEquals(WorldRenderOptimization.DEFAULT_LOD_FACTOR, prefs.lodFactor, 0.001f)
            assertEquals(AvatarComplexity.DEFAULT_MAX_COMPLEXITY, prefs.maxAvatarComplexity)
            assertEquals(AntiAliasingMode.FXAA, prefs.antiAliasingMode)
            assertEquals(expectedShadowScale, prefs.shadowResolutionScale, 0.001f)
            assertEquals(FrameRateCap.AUTO.key, prefs.frameRateCapKey)
            assertTrue(prefs.predictiveTexturePreloading)
            assertTrue(prefs.keepWorldSceneInBackground)
            assertTrue(prefs.auroraGodRaysEnabled)
            assertTrue(prefs.auroraSkyEnabled)
            assertTrue(prefs.crtEffectsEnabled)
            assertTrue(prefs.glassEffectsEnabled)
            assertTrue(prefs.systemSearchIndexingEnabled)
            assertEquals(AssetCacheManager.DEFAULT_TOTAL_CACHE_MB, prefs.cacheTotalLimitMb)

            assertTrue(sp.all.isEmpty())
            val backup = prefs.exportSettingsBackup(appVersion = "test")
            assertTrue(backup.categories.values.all { it.isEmpty() })

            val host = ViewerHost(app, prefs)
            assertEquals(expectedShadowDetail, host.shadowDetail.value)
            assertEquals(512, host.maxTextureDimension.value)
            assertEquals(512, host.textures.maxDimension)
            assertEquals(AntiAliasingMode.FXAA, host.antiAliasingMode.value)
            assertTrue(host.auroraSettings.value.godRaysEnabled)
            assertTrue(host.auroraSettings.value.skyAuroraEnabled)
            assertEquals(WorldRenderOptimization.DEFAULT_LOD_FACTOR, host.lodFactor.value, 0.001f)
            assertEquals(AvatarComplexity.DEFAULT_MAX_COMPLEXITY, host.maxAvatarComplexity.value)
            assertEquals(expectedShadowScale, host.shadowResolutionScale.value, 0.001f)
            assertEquals(FrameRateCap.AUTO, host.frameRateCap.value)
            if (defaults.tier == DeviceTier.STANDARD) {
                val snapshot = host.currentGraphicsSnapshot()
                assertEquals(GraphicsPreset.MID, WorldRenderOptimization.matchingPreset(snapshot))
                assertTrue(snapshot.approxEquals(GraphicsPreset.MID.toSnapshot()))
            }
            assertFalse(sp.contains("max_texture_dimension"))
            assertFalse(sp.contains("mesh_lod_factor"))
            assertFalse(sp.contains("max_avatar_complexity"))
            assertFalse(sp.contains("shadow_resolution_scale"))
            assertFalse(sp.contains("frame_rate_cap"))
            assertTrue(host.systemSearchIndexingEnabled.value)
            assertFalse(sp.contains(Prefs.KEY_SYSTEM_SEARCH_INDEXING_ENABLED))
        }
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
        firstLaunch.lodFactor = 1.5f
        firstLaunch.maxAvatarComplexity = 180_000
        firstLaunch.shadowResolutionScale = 1.25f
        firstLaunch.frameRateCapKey = FrameRateCap.FPS_60.key

        // Simulated restart on the same constrained device.
        val secondLaunch = Prefs(sp, DeviceTierDefaults.CONSTRAINED)
        assertEquals(2, secondLaunch.shadowDetail)
        assertEquals(SsaoQuality.HIGH, secondLaunch.ssaoQuality)
        assertTrue(secondLaunch.glowOn)
        assertEquals(192f, secondLaunch.drawDistanceMeters, 0.001f)
        assertEquals(1024, secondLaunch.cacheTotalLimitMb)
        assertEquals(1.5f, secondLaunch.lodFactor, 0.001f)
        assertEquals(180_000, secondLaunch.maxAvatarComplexity)
        assertEquals(1.25f, secondLaunch.shadowResolutionScale, 0.001f)
        assertEquals(FrameRateCap.FPS_60.key, secondLaunch.frameRateCapKey)
        // Untouched keys still resolve to constrained defaults.
        assertFalse(secondLaunch.crtEffectsEnabled)
        assertFalse(secondLaunch.glassEffectsEnabled)
        assertEquals(350, secondLaunch.maxDrawnObjects)
        assertEquals(64, secondLaunch.vramBudgetMb)
        assertEquals(256, secondLaunch.maxTextureDimension)
        assertEquals(AntiAliasingMode.NONE, secondLaunch.antiAliasingMode)
        assertFalse(secondLaunch.auroraGodRaysEnabled)
        assertFalse(secondLaunch.auroraSkyEnabled)

        val backup = secondLaunch.exportSettingsBackup(appVersion = "test")
        val exportedKeys = backup.categories.values.flatMap { it.keys }.toSet()
        assertEquals(
            setOf(
                "shadow_detail",
                "ssao_quality",
                "glow_on",
                "draw_distance_meters",
                "cache_total_limit_mb",
                "mesh_lod_factor",
                "max_avatar_complexity",
                "shadow_resolution_scale",
                "frame_rate_cap",
            ),
            exportedKeys,
        )
    }

    @Test
    fun `DeviceCapabilityProbe classifies constrained, standard, and high-end hardware profiles`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val shadowAm = shadowOf(am)
        val shadowPm = shadowOf(context.packageManager)

        // Start from a capable baseline (GLES 3.2 + Vulkan + 256 MiB memory class).
        shadowAm.setMemoryClass(256)
        shadowAm.setDeviceConfigurationInfo(ConfigurationInfo().apply { reqGlEsVersion = 0x00030002 })
        shadowPm.setSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, true)

        // Low-RAM device -> CONSTRAINED.
        shadowAm.setIsLowRamDevice(true)
        shadowAm.setMemoryClass(256)
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 8L * DeviceTierThresholds.BYTES_PER_GIB })
        val lowRamProfile = DeviceCapabilityProbe.probeHardwareProfile(context)
        assertTrue(lowRamProfile.isLowRamDevice)
        assertEquals(3, lowRamProfile.glesMajor)
        assertEquals(2, lowRamProfile.glesMinor)
        assertTrue(lowRamProfile.vulkanSupported)
        assertEquals(DeviceTier.CONSTRAINED, DeviceCapabilityProbe.probeDeviceTier(context))

        // 4 GiB non-low-RAM device -> CONSTRAINED.
        shadowAm.setIsLowRamDevice(false)
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 4L * DeviceTierThresholds.BYTES_PER_GIB })
        assertEquals(DeviceTier.CONSTRAINED, DeviceCapabilityProbe.probeDeviceTier(context))

        // 6 GiB device with memoryClass <= 192 -> CONSTRAINED.
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 6L * DeviceTierThresholds.BYTES_PER_GIB })
        shadowAm.setMemoryClass(192)
        assertEquals(DeviceTier.CONSTRAINED, DeviceCapabilityProbe.probeDeviceTier(context))
        shadowAm.setMemoryClass(256)

        // 6 GiB capable Vulkan device -> STANDARD.
        assertEquals(DeviceTier.STANDARD, DeviceCapabilityProbe.probeDeviceTier(context))

        // 6 GiB device with OpenGL ES 2.0 -> CONSTRAINED.
        shadowAm.setDeviceConfigurationInfo(ConfigurationInfo().apply { reqGlEsVersion = 0x00020000 })
        assertEquals(DeviceTier.CONSTRAINED, DeviceCapabilityProbe.probeDeviceTier(context))
        shadowAm.setDeviceConfigurationInfo(ConfigurationInfo().apply { reqGlEsVersion = 0x00030002 })

        // 6 GiB device with no Vulkan support -> CONSTRAINED.
        shadowPm.setSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, false)
        assertEquals(DeviceTier.CONSTRAINED, DeviceCapabilityProbe.probeDeviceTier(context))
        shadowPm.setSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, true)

        // 12 GiB non-low-RAM device -> HIGH_END.
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 12L * DeviceTierThresholds.BYTES_PER_GIB })
        assertEquals(DeviceTier.HIGH_END, DeviceCapabilityProbe.probeDeviceTier(context))

        // 12 GiB device with cached weak GPU renderer -> CONSTRAINED without EGL probe.
        val appPrefs = Prefs(context)
        try {
            appPrefs.cachedGpuRenderer = "PowerVR Rogue GE8320"
            appPrefs.cachedGpuRendererFingerprint = Build.FINGERPRINT.orEmpty().trim()
            RenderBackendProbe.resetGpuRendererCacheForTests()
            val weakGpuProfile = DeviceCapabilityProbe.probeHardwareProfile(context)
            assertEquals("PowerVR Rogue GE8320", weakGpuProfile.gpuRenderer)
            assertEquals(DeviceTier.CONSTRAINED, DeviceCapabilityProbe.probeDeviceTier(context))
        } finally {
            appPrefs.cachedGpuRenderer = ""
            appPrefs.cachedGpuRendererFingerprint = ""
            RenderBackendProbe.resetGpuRendererCacheForTests()
        }
    }

    @Test
    fun `ViewerHost derives textureMemoryTier from deviceTier without re-probing ActivityManager`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val shadowAm = shadowOf(am)

        // Configure ActivityManager as a flagship device, then verify a CONSTRAINED host still gets CONSTRAINED.
        shadowAm.setIsLowRamDevice(false)
        shadowAm.setMemoryClass(512)
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 12L * DeviceTierThresholds.BYTES_PER_GIB })
        val constrainedHost = ViewerHost(app, Prefs(freshSharedPreferences("tex_tier_constrained"), DeviceTierDefaults.CONSTRAINED))
        assertEquals(TextureMemoryTier.CONSTRAINED, constrainedHost.textureMemoryTier)
        assertEquals(TextureMemoryTier.fromDeviceTier(constrainedHost.deviceTier), constrainedHost.textureMemoryTier)
        assertTrue(
            "CONSTRAINED ViewerHost must clamp decoded cache <= 12 MiB even with large heap",
            constrainedHost.textures.maxDecodedCacheBytes <= TextureMemoryTier.CONSTRAINED.maxDecodedCacheBytes,
        )
        assertTrue(
            "CONSTRAINED ViewerHost must clamp mip cache <= 3 MiB even with large heap",
            constrainedHost.textures.maxMipCacheBytes <= TextureMemoryTier.CONSTRAINED.maxMipCacheBytes,
        )

        // Configure ActivityManager as a low-RAM device, then verify STANDARD and HIGH_END hosts still get STANDARD.
        shadowAm.setIsLowRamDevice(true)
        shadowAm.setMemoryClass(128)
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 2L * DeviceTierThresholds.BYTES_PER_GIB })
        val standardHost = ViewerHost(app, Prefs(freshSharedPreferences("tex_tier_standard"), DeviceTierDefaults.STANDARD))
        assertEquals(TextureMemoryTier.STANDARD, standardHost.textureMemoryTier)
        assertEquals(TextureMemoryTier.fromDeviceTier(standardHost.deviceTier), standardHost.textureMemoryTier)

        val highEndHost = ViewerHost(app, Prefs(freshSharedPreferences("tex_tier_high_end"), DeviceTierDefaults.HIGH_END))
        assertEquals(TextureMemoryTier.STANDARD, highEndHost.textureMemoryTier)
        assertEquals(TextureMemoryTier.fromDeviceTier(highEndHost.deviceTier), highEndHost.textureMemoryTier)
    }

    @Test
    fun `Prefs(context) inherits LinkpointApp deviceTierDefaults without writing to SharedPreferences`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val constrainedApp = object : LinkpointApp() {
            override fun probeDeviceHardwareProfile(): DeviceHardwareProfile = DeviceHardwareProfile(
                isLowRamDevice = false,
                totalRamBytes = 4L * DeviceTierThresholds.BYTES_PER_GIB,
                memoryClassMb = 256,
                largeMemoryClassMb = 512,
                maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            )

            override fun initNativeGraphics() {}

            override fun getApplicationContext(): Context = this

            fun attachAndCreate(base: Context) {
                attachBaseContext(base)
                onCreate()
            }
        }
        constrainedApp.attachAndCreate(baseContext)
        assertEquals(DeviceTier.CONSTRAINED, constrainedApp.deviceTier)
        assertEquals(DeviceTierDefaults.CONSTRAINED, constrainedApp.deviceTierDefaults)

        val sp = constrainedApp.getSharedPreferences("linkpoint", Context.MODE_PRIVATE)
        sp.edit().clear().commit()

        val secondaryPrefs = Prefs(ContextWrapper(constrainedApp))
        assertEquals(DeviceTierDefaults.CONSTRAINED, secondaryPrefs.deviceTierDefaults)
        assertEquals(DeviceTierDefaults.CONSTRAINED, Prefs(constrainedApp).deviceTierDefaults)
        assertEquals(0, secondaryPrefs.shadowDetail)
        assertEquals(SsaoQuality.OFF, secondaryPrefs.ssaoQuality)
        assertFalse(secondaryPrefs.glowOn)
        assertFalse(secondaryPrefs.dynamicSkyIbl)
        assertEquals(64f, secondaryPrefs.drawDistanceMeters, 0.001f)
        assertEquals(350, secondaryPrefs.maxDrawnObjects)
        assertEquals(64, secondaryPrefs.vramBudgetMb)
        assertEquals(256, secondaryPrefs.maxTextureDimension)
        assertEquals(AntiAliasingMode.NONE, secondaryPrefs.antiAliasingMode)
        assertFalse(secondaryPrefs.auroraGodRaysEnabled)
        assertFalse(secondaryPrefs.auroraSkyEnabled)
        assertFalse(secondaryPrefs.pbrMaterialsEnabled)
        assertFalse(secondaryPrefs.predictiveTexturePreloading)
        assertFalse(secondaryPrefs.keepWorldSceneInBackground)
        assertFalse(secondaryPrefs.crtEffectsEnabled)
        assertFalse(secondaryPrefs.glassEffectsEnabled)
        assertEquals(512, secondaryPrefs.cacheTotalLimitMb)
        assertTrue(sp.all.isEmpty())
    }

    @Test
    fun `ViewerHost resetGraphicsToRecommended applies tier-specific GraphicsPreset`() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        val constrainedHost = ViewerHost(app, Prefs(freshSharedPreferences("host_constrained"), DeviceTierDefaults.CONSTRAINED))
        assertEquals(DeviceTier.CONSTRAINED, constrainedHost.session.deviceTier)
        constrainedHost.applyGraphicsPreset(GraphicsPreset.ULTRA)
        constrainedHost.resetGraphicsToRecommended()
        assertEquals(GraphicsPreset.LOW, constrainedHost.recommendedGraphicsPreset)
        assertFalse(constrainedHost.pbrMaterialsEnabled.value)
        assertTrue(constrainedHost.currentGraphicsSnapshot().approxEquals(GraphicsPreset.LOW.toSnapshot()))

        val standardHost = ViewerHost(app, Prefs(freshSharedPreferences("host_standard"), DeviceTierDefaults.STANDARD))
        assertEquals(DeviceTier.STANDARD, standardHost.session.deviceTier)
        standardHost.applyGraphicsPreset(GraphicsPreset.ULTRA)
        standardHost.resetGraphicsToRecommended()
        assertEquals(GraphicsPreset.MID, standardHost.recommendedGraphicsPreset)
        assertTrue(standardHost.pbrMaterialsEnabled.value)
        assertTrue(standardHost.currentGraphicsSnapshot().approxEquals(GraphicsPreset.MID.toSnapshot()))

        val highEndHost = ViewerHost(app, Prefs(freshSharedPreferences("host_high_end"), DeviceTierDefaults.HIGH_END))
        assertEquals(DeviceTier.HIGH_END, highEndHost.session.deviceTier)
        highEndHost.applyGraphicsPreset(GraphicsPreset.LOW)
        assertFalse(highEndHost.pbrMaterialsEnabled.value)
        highEndHost.resetGraphicsToRecommended()
        assertEquals(GraphicsPreset.HIGH, highEndHost.recommendedGraphicsPreset)
        assertTrue(highEndHost.pbrMaterialsEnabled.value)
        assertTrue(highEndHost.currentGraphicsSnapshot().approxEquals(GraphicsPreset.HIGH.toSnapshot()))
    }

    @Test
    fun `LinkpointApp onCreate and ViewerHost construction perform zero synchronous EGL probes on main thread`() {
        val mainThread = Thread.currentThread()
        val mainThreadProbeCalled = AtomicBoolean(false)
        val probeCount = AtomicInteger(0)
        RenderBackendProbe.gpuRendererEglProbeOverrideForTests = {
            if (Thread.currentThread() === mainThread) {
                mainThreadProbeCalled.set(true)
            }
            probeCount.incrementAndGet()
            "Adreno (TM) 642L"
        }

        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val testApp = object : LinkpointApp() {
            override fun initNativeGraphics() {}
            override fun getApplicationContext(): Context = this
            fun attachAndCreate(base: Context) {
                attachBaseContext(base)
                onCreate()
            }
        }
        testApp.attachAndCreate(baseContext)
        assertFalse(
            "Cold startup (LinkpointApp.onCreate + ViewerHost construction) must never probe EGL on the main thread",
            mainThreadProbeCalled.get(),
        )
        runBlocking {
            testApp.host.renderBackendProbeJob?.join()
        }
        assertFalse(mainThreadProbeCalled.get())
    }

    @Test
    fun `constrained ViewerHost clamps 1024px backup restore and runtime updates to 256px while preserving stored preference`() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        // Export a 1024px graphics backup from a STANDARD device.
        val sourceSp = freshSharedPreferences("device_tier_backup_source")
        val sourcePrefs = Prefs(sourceSp, DeviceTierDefaults.STANDARD)
        sourcePrefs.maxTextureDimension = 1024
        val backup = sourcePrefs.exportSettingsBackup(
            appVersion = "test",
            categories = setOf(SettingsCategory.GRAPHICS_PHOTOTOOLS),
        )

        // Restore onto a CONSTRAINED device.
        val constrainedSp = freshSharedPreferences("device_tier_backup_constrained")
        val constrainedPrefs = Prefs(constrainedSp, DeviceTierDefaults.CONSTRAINED)
        constrainedPrefs.graphicsAutoTierApplied = true
        val constrainedHost = ViewerHost(app, constrainedPrefs)
        assertEquals(256, constrainedHost.textures.maxDimension)
        assertEquals(256, constrainedHost.maxTextureDimension.value)

        val importResult = constrainedHost.importSettingsBackup(
            document = backup,
            selectedCategories = setOf(SettingsCategory.GRAPHICS_PHOTOTOOLS),
        )
        assertTrue(importResult.appliedEntryCount > 0)
        // Stored preference stays 1024 for lossless re-export, while effective cap stays 256.
        assertEquals(1024, constrainedPrefs.maxTextureDimension)
        assertEquals(256, constrainedHost.textures.maxDimension)
        assertEquals(256, constrainedHost.maxTextureDimension.value)

        // Runtime attempt to raise to 1024 stays capped at 256.
        constrainedHost.setMaxTextureDimension(1024)
        assertEquals(1024, constrainedPrefs.maxTextureDimension)
        assertEquals(256, constrainedHost.textures.maxDimension)
        assertEquals(256, constrainedHost.maxTextureDimension.value)

        // Runtime lowering to 128 still works on CONSTRAINED devices.
        constrainedHost.setMaxTextureDimension(128)
        assertEquals(128, constrainedPrefs.maxTextureDimension)
        assertEquals(128, constrainedHost.textures.maxDimension)
        assertEquals(128, constrainedHost.maxTextureDimension.value)

        // STANDARD devices keep the full 1024px ceiling.
        val standardSp = freshSharedPreferences("device_tier_backup_standard")
        val standardPrefs = Prefs(standardSp, DeviceTierDefaults.STANDARD)
        standardPrefs.graphicsAutoTierApplied = true
        val standardHost = ViewerHost(app, standardPrefs)
        standardHost.setMaxTextureDimension(1024)
        assertEquals(1024, standardHost.textures.maxDimension)
        assertEquals(1024, standardHost.maxTextureDimension.value)
    }

    @Test
    fun `DeviceCapabilityProbe probeHardwareProfile avoids EGL probe on cold startup and reads warm cache`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val shadowAm = shadowOf(am)
        val shadowPm = shadowOf(context.packageManager)

        shadowAm.setIsLowRamDevice(false)
        shadowAm.setMemoryClass(512)
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 12L * DeviceTierThresholds.BYTES_PER_GIB })
        shadowAm.setDeviceConfigurationInfo(ConfigurationInfo().apply { reqGlEsVersion = 0x00030002 })
        shadowPm.setSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, true)

        val appPrefs = Prefs(context)
        try {
            // Cold cache: no persisted GPU renderer. probeHardwareProfile(context) must keep allowEglProbe = false
            // and never populate cachedGpuRenderer via EGL on startup.
            appPrefs.cachedGpuRenderer = ""
            appPrefs.cachedGpuRendererFingerprint = ""
            RenderBackendProbe.resetGpuRendererCacheForTests()

            val coldProfile = DeviceCapabilityProbe.probeHardwareProfile(context)
            assertEquals(3, coldProfile.glesMajor)
            assertEquals(2, coldProfile.glesMinor)
            assertEquals("", coldProfile.gpuRenderer)
            assertEquals("", appPrefs.cachedGpuRenderer)
            assertEquals(DeviceTier.HIGH_END, DeviceCapabilityProbe.probeDeviceTier(context))

            // Warm cache: when a weak GPU renderer is already cached for this Build.FINGERPRINT,
            // probeHardwareProfile(context) still reads it without touching EGL.
            appPrefs.cachedGpuRenderer = "PowerVR Rogue GE8320"
            appPrefs.cachedGpuRendererFingerprint = Build.FINGERPRINT.orEmpty().trim()
            RenderBackendProbe.resetGpuRendererCacheForTests()

            val warmProfile = DeviceCapabilityProbe.probeHardwareProfile(context)
            assertEquals("PowerVR Rogue GE8320", warmProfile.gpuRenderer)
            assertEquals(DeviceTier.CONSTRAINED, DeviceCapabilityProbe.probeDeviceTier(context))
        } finally {
            appPrefs.cachedGpuRenderer = ""
            appPrefs.cachedGpuRendererFingerprint = ""
            RenderBackendProbe.resetGpuRendererCacheForTests()
        }
    }

    @Test
    fun `async weak GPU probe reclassifies 6 GiB device to CONSTRAINED and preserves user-persisted keys`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val shadowAm = shadowOf(am)
        val shadowPm = shadowOf(app.packageManager)
        shadowAm.setIsLowRamDevice(false)
        shadowAm.setMemoryClass(256)
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 6L * DeviceTierThresholds.BYTES_PER_GIB })
        shadowAm.setDeviceConfigurationInfo(ConfigurationInfo().apply { reqGlEsVersion = 0x00030002 })
        shadowPm.setSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, true)

        for (weakGpu in listOf("PowerVR Rogue GE8320", "Mali-G71")) {
            RenderBackendProbe.resetGpuRendererCacheForTests()
            val sp = freshSharedPreferences("async_weak_gpu_${weakGpu.replace(" ", "_").lowercase()}")
            val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
            // Explicitly persist two user keys to verify user preference precedence.
            prefs.drawDistanceMeters = 192f
            prefs.glowOn = true

            RenderBackendProbe.gpuRendererEglProbeOverrideForTests = { weakGpu }
            val probeDispatcher = StandardTestDispatcher()
            val host = ViewerHost(app, prefs, renderBackendProbeDispatcher = probeDispatcher)
            probeDispatcher.scheduler.advanceUntilIdle()
            assertNull(
                "async probe/reclassification must not fail for weakGpu=$weakGpu: " +
                    "${host.renderBackendProbeFailure}",
                host.renderBackendProbeFailure,
            )
            assertTrue(
                "probe job must complete for weakGpu=$weakGpu " +
                    "completed=${host.renderBackendProbeJob?.isCompleted} " +
                    "cancelled=${host.renderBackendProbeJob?.isCancelled}",
                host.renderBackendProbeJob?.isCompleted == true &&
                    host.renderBackendProbeJob?.isCancelled == false,
            )

            // Cached GL_RENDERER in Prefs and reclassified runtime tier to CONSTRAINED.
            assertEquals(weakGpu, prefs.cachedGpuRenderer)
            assertEquals(DeviceTier.CONSTRAINED, host.deviceTier)
            assertEquals(DeviceTier.CONSTRAINED, host.deviceTierState.value)
            assertEquals(GraphicsPreset.LOW, host.recommendedGraphicsPreset)
            assertEquals(TextureMemoryTier.CONSTRAINED, host.textureMemoryTier)

            // Propagated CONSTRAINED caps to TextureFetcher, SharedRenderResourcePool, and unset StateFlows.
            assertEquals(256, host.maxTextureDimension.value)
            assertEquals(256, host.textures.maxDimension)
            assertEquals(64, host.vramBudgetMb.value)
            val expectedBudget = MemoryBudgetProfile.forAndroidContext(
                context = app,
                vramBudgetMb = 64,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            assertEquals(expectedBudget.sharedTexturePoolBytes, host.sharedRenderPool.maxTexturePoolBytes)
            assertEquals(350, host.maxDrawnObjects.value)
            assertEquals(35_000, host.maxAvatarComplexity.value)
            assertEquals(AntiAliasingMode.NONE, host.antiAliasingMode.value)
            assertEquals(SsaoQuality.OFF, host.ssaoQuality.value)
            assertEquals(FrameRateCap.FPS_30, host.frameRateCap.value)
            assertFalse(
                "godRays must turn off for weakGpu=$weakGpu tier=${host.deviceTier} " +
                    "prefsGodRays=${prefs.auroraGodRaysEnabled} " +
                    "persistedGodRaysKey=${sp.contains("aurora_god_rays_enabled")} " +
                    "probeCompleted=${host.renderBackendProbeJob?.isCompleted} " +
                    "probeCancelled=${host.renderBackendProbeJob?.isCancelled} spKeys=${sp.all.keys}",
                host.auroraSettings.value.godRaysEnabled,
            )
            assertFalse(
                "skyAurora must turn off for weakGpu=$weakGpu tier=${host.deviceTier} " +
                    "prefsSkyAurora=${prefs.auroraSkyEnabled} " +
                    "persistedSkyKey=${sp.contains("aurora_sky_enabled")} spKeys=${sp.all.keys}",
                host.auroraSettings.value.skyAuroraEnabled,
            )
            assertFalse(
                "predictiveTexturePreloading must turn off for weakGpu=$weakGpu " +
                    "tier=${host.deviceTier} spKeys=${sp.all.keys}",
                host.predictiveTexturePreloading.value,
            )
            assertFalse(
                "keepWorldSceneInBackground must turn off for weakGpu=$weakGpu " +
                    "tier=${host.deviceTier} spKeys=${sp.all.keys}",
                host.keepWorldSceneInBackground.value,
            )

            // User-persisted keys remain untouched.
            assertEquals(
                "user-persisted draw distance must survive weakGpu=$weakGpu reclassification",
                192f,
                host.drawDistanceMeters.value,
                0.001f,
            )
            assertTrue(
                "user-persisted glow must survive weakGpu=$weakGpu reclassification",
                host.glowOn.value,
            )

            // Unset graphics keys were never written into SharedPreferences.
            assertFalse(
                "unset key max_texture_dimension must not be persisted for weakGpu=$weakGpu spKeys=${sp.all.keys}",
                sp.contains("max_texture_dimension"),
            )
            assertFalse(
                "unset key vram_budget_mb must not be persisted for weakGpu=$weakGpu spKeys=${sp.all.keys}",
                sp.contains("vram_budget_mb"),
            )
            assertFalse(
                "unset key max_drawn_objects must not be persisted for weakGpu=$weakGpu spKeys=${sp.all.keys}",
                sp.contains("max_drawn_objects"),
            )
            assertFalse(
                "unset key max_avatar_complexity must not be persisted for weakGpu=$weakGpu spKeys=${sp.all.keys}",
                sp.contains("max_avatar_complexity"),
            )
            assertFalse(
                "unset key anti_aliasing_mode must not be persisted for weakGpu=$weakGpu spKeys=${sp.all.keys}",
                sp.contains("anti_aliasing_mode"),
            )
            assertFalse(
                "unset key aurora_god_rays_enabled must not be persisted for weakGpu=$weakGpu spKeys=${sp.all.keys}",
                sp.contains("aurora_god_rays_enabled"),
            )
            assertFalse(
                "unset key aurora_sky_enabled must not be persisted for weakGpu=$weakGpu spKeys=${sp.all.keys}",
                sp.contains("aurora_sky_enabled"),
            )

            // Isolate iterations: stop this host's collectors/probe scope before the next GPU.
            host.scope.cancel()
        }
    }

    @Test
    fun `GraphicsSettings tier label and recommended preset derive consistently from canonical DeviceTier`() {
        assertEquals(R.string.settings_graphics_tier_low_ram, resolveDetectedTierLabelRes(DeviceTier.CONSTRAINED, isLowRamDevice = true))
        assertEquals(R.string.settings_graphics_tier_budget, resolveDetectedTierLabelRes(DeviceTier.CONSTRAINED, isLowRamDevice = false))
        assertEquals(R.string.settings_graphics_tier_mid_range, resolveDetectedTierLabelRes(DeviceTier.STANDARD, isLowRamDevice = false))
        assertEquals(R.string.settings_graphics_tier_high_end, resolveDetectedTierLabelRes(DeviceTier.HIGH_END, isLowRamDevice = false))

        assertEquals(GraphicsPreset.LOW, GraphicsPreset.byKey(DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED).recommendedGraphicsPresetKey))
        assertEquals(GraphicsPreset.MID, GraphicsPreset.byKey(DeviceTierDefaults.forTier(DeviceTier.STANDARD).recommendedGraphicsPresetKey))
        assertEquals(GraphicsPreset.HIGH, GraphicsPreset.byKey(DeviceTierDefaults.forTier(DeviceTier.HIGH_END).recommendedGraphicsPresetKey))
    }

    @Test
    fun `Vulkan Auto mode denylists budget Mali and Adreno GPUs while allowing stronger GPUs`() {
        val budgetRenderers = listOf(
            "Mali-T720 MP2",
            "Mali-G31",
            "Mali-G51",
            "Mali-G52 MC2",
            "Adreno (TM) 308",
            "Adreno 308",
            "Adreno (TM) 610",
            "Adreno 610",
        )
        for (renderer in budgetRenderers) {
            val capability = VulkanCapabilityInfo(
                supported = true,
                versionRaw = RenderBackendProbe.VULKAN_1_1_VERSION,
                major = 1,
                minor = 1,
                patch = 0,
                hardwareLevel = 1,
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                gpuRenderer = renderer,
            )
            assertTrue("Expected Vulkan denylist match for $renderer", RenderBackendProbe.isVulkanDriverDenylisted(capability))
            val status = RenderBackendProbe.evaluatePreFlight(
                requested = RenderEngineBackend.FILAMENT,
                glesMajor = 3,
                glesMinor = 2,
                filamentApiPreference = FilamentGraphicsApi.AUTO,
                vulkanCapability = capability,
            )
            assertEquals(
                "Expected OpenGL ES in Auto mode for denylisted $renderer",
                FilamentBackendApi.OPENGL_ES,
                status.activeFilamentApi,
            )
            assertFalse(status.fallbackOccurred)
        }

        val capableRenderers = listOf(
            "Adreno (TM) 619",
            "Adreno (TM) 650",
            "Mali-G68 MC4",
        )
        for (renderer in capableRenderers) {
            val capability = VulkanCapabilityInfo(
                supported = true,
                versionRaw = RenderBackendProbe.VULKAN_1_1_VERSION,
                major = 1,
                minor = 1,
                patch = 0,
                hardwareLevel = 1,
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                gpuRenderer = renderer,
            )
            assertFalse("Expected $renderer not to be Vulkan-denylisted", RenderBackendProbe.isVulkanDriverDenylisted(capability))
            val status = RenderBackendProbe.evaluatePreFlight(
                requested = RenderEngineBackend.FILAMENT,
                glesMajor = 3,
                glesMinor = 2,
                filamentApiPreference = FilamentGraphicsApi.AUTO,
                vulkanCapability = capability,
            )
            assertEquals(
                "Expected Vulkan in Auto mode for capable $renderer",
                FilamentBackendApi.VULKAN,
                status.activeFilamentApi,
            )
            assertFalse(status.fallbackOccurred)
        }
    }
}
