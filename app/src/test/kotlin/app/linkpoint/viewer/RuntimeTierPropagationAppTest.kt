package app.linkpoint.viewer

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ConfigurationInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.DeviceTierThresholds
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.viewer.audio.AndroidSoundBackend
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.FakeWebViewProfileBackend
import app.linkpoint.viewer.data.GridWebViewStorageManager
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.StreamingCacheController
import app.linkpoint.viewer.world.ActiveRenderEngineRegistry
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderMemoryTrimmable
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor.BudgetTier
import app.linkpoint.viewer.world.shared.SharedFramePacingCoordinator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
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
import org.robolectric.annotation.LooperMode
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
class RuntimeTierPropagationAppTest {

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
        val _ = sp.edit().clear().commit()
        return sp
    }

    private fun configureStandardHardware(app: Application) {
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val shadowAm = shadowOf(am)
        val shadowPm = shadowOf(app.packageManager)
        shadowAm.setIsLowRamDevice(false)
        shadowAm.setMemoryClass(256)
        shadowAm.setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 6L * DeviceTierThresholds.BYTES_PER_GIB })
        shadowAm.setDeviceConfigurationInfo(ConfigurationInfo().apply { reqGlEsVersion = 0x00030002 })
        shadowPm.setSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, true)
    }

    @Test
    fun `ViewerHost runtime reclassification to CONSTRAINED propagates across all six live subsystems`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        configureStandardHardware(app)

        val sp = freshSharedPreferences("runtime_tier_propagation_all_six")
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        // Explicitly persist CRT and glass effects as true to verify UiEffectsPolicy still disables them on CONSTRAINED.
        prefs.crtEffectsEnabled = true
        prefs.glassEffectsEnabled = true

        // Start on STANDARD (fast probe override returns a capable GPU initially, then we invoke reclassification).
        RenderBackendProbe.gpuRendererEglProbeOverrideForTests = { "Adreno (TM) 740" }
        val probeDispatcher = StandardTestDispatcher()
        val host = ViewerHost(app, prefs, renderBackendProbeDispatcher = probeDispatcher)
        probeDispatcher.scheduler.advanceUntilIdle()
        assertNull(
            "async probe must not fail: ${host.renderBackendProbeFailure}",
            host.renderBackendProbeFailure,
        )
        assertEquals(DeviceTier.STANDARD, host.deviceTier)
        assertEquals(
            AssetCacheManager.DEFAULT_TOTAL_CACHE_MB.toLong() * AssetCacheManager.BYTES_PER_MIB,
            host.caches.totalLimitBytes(),
        )

        // Register a live RenderMemoryTrimmable observer to verify active 3D renderer dispatch.
        val receivedTiers = CopyOnWriteArrayList<DeviceTier>()
        val fakeRenderer = object : RenderMemoryTrimmable {
            override fun trimMemory(tier: MemoryTrimTier) {}
            override fun applyDeviceTier(tier: DeviceTier) {
                val _ = receivedTiers.add(tier)
            }
        }
        host.activeRenderEngineRegistry.register(fakeRenderer)

        // Verify uiEffectsState starts with CRT, glass, and decorative animations enabled on STANDARD.
        val beforeEffects = runBlocking { withTimeout(5_000L) { host.uiEffectsState.first() } }
        assertTrue(beforeEffects.crtEffectsEnabled)
        assertTrue(beforeEffects.glassEffectsEnabled)
        assertTrue(beforeEffects.decorativeAnimationsEnabled)

        // Seed > 300 local chat entries so we can verify ViewerSession trims them on downgrade.
        val peerId = UUID.randomUUID()
        host.session.hydrateChatHistory(
            (1..350).map { i ->
                ChatEntry(
                    id = -(400L - i),
                    kind = ChatKind.LOCAL,
                    fromId = peerId,
                    fromName = "Resident",
                    text = "line-$i",
                    timestampMs = i.toLong(),
                    isHistorical = true,
                )
            },
        )
        assertEquals(350, host.session.chat.value.size)

        // Trigger runtime tier downgrade to CONSTRAINED in place.
        host.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)
        runBlocking {
            host.lastCacheLimitReconfigureJob?.join()
            host.awaitGridCacheIdle()
        }

        // 1. Disk caches & streaming cache updated to CONSTRAINED 512 MiB without persisting cache_total_limit_mb.
        assertEquals(
            DeviceTierDefaults.CONSTRAINED.cacheTotalLimitMb.toLong() * AssetCacheManager.BYTES_PER_MIB,
            host.caches.totalLimitBytes(),
        )
        assertFalse(sp.contains("cache_total_limit_mb"))

        // 2. Storage managers tightened to CONSTRAINED caps.
        assertEquals(DeviceTierDefaults.CONSTRAINED.maxWebViewProfiles, host.webViewStorage.currentMaxProfiles)
        assertEquals(DeviceTierDefaults.CONSTRAINED.chatLogMaxBytes, host.chatLogStore.maxLogBytes)

        // 3. Asset fetchers & background/streaming caches resized via applyRenderMemoryBudget.
        val expectedBudget = MemoryBudgetProfile.forAndroidContext(
            context = app,
            vramBudgetMb = DeviceTierDefaults.CONSTRAINED.vramBudgetMb,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertEquals(
            minOf(expectedBudget.textureDecodedCacheBytes, host.textureMemoryTier.maxDecodedCacheBytes),
            host.textures.maxDecodedCacheBytes,
        )
        assertEquals(
            minOf(expectedBudget.textureMipCacheBytes, host.textureMemoryTier.maxMipCacheBytes),
            host.textures.maxMipCacheBytes,
        )
        assertEquals(expectedBudget.textureStagedRawBytes, host.textures.maxStagedRawBytes)
        assertEquals(expectedBudget.legacyMaterialCacheEntries, host.legacyMaterials.maxEntries)
        assertEquals(expectedBudget.animCacheBytes, host.animations.maxCachedBytes)
        assertEquals(expectedBudget.soundRawCacheBytes, host.sounds.maxCacheBytes)
        assertEquals(expectedBudget.soundPcmCacheBytes, host.soundController.maxPcmCacheBytes)
        assertEquals(expectedBudget.backgroundPendingWriteBytes, host.backgroundCache.maxPendingWriteBytes)
        assertEquals(expectedBudget.coilMemoryCacheBytes, host.streamingCache.memoryCacheLimitBytes())

        // 4. Active 3D renderer received applyDeviceTier(CONSTRAINED).
        assertEquals(listOf(DeviceTier.CONSTRAINED), receivedTiers.toList())

        // 5. ViewerSession updated its live tier defaults and trimmed retained chat to 300.
        assertEquals(DeviceTier.CONSTRAINED, host.session.deviceTier)
        assertEquals(DeviceTierDefaults.CONSTRAINED.maxChatEntries, host.session.chat.value.size)

        // 6. Reactive UI effects re-evaluated on CONSTRAINED: decorativeAnimationsEnabled turns off
        //    even though crt_effects_enabled and glass_effects_enabled are explicitly persisted as true.
        val afterEffects = runBlocking {
            withTimeout(5_000L) {
                host.uiEffectsState.first { !it.decorativeAnimationsEnabled }
            }
        }
        assertFalse(afterEffects.decorativeAnimationsEnabled)
        assertTrue(afterEffects.crtEffectsEnabled)
        assertTrue(afterEffects.glassEffectsEnabled)
        assertTrue(prefs.crtEffectsEnabled)
        assertTrue(prefs.glassEffectsEnabled)

        // When crt_effects_enabled and glass_effects_enabled are NOT persisted, reclassification disables all three.
        val unpersistedSp = freshSharedPreferences("runtime_tier_unpersisted_ui_effects")
        val unpersistedPrefs = Prefs(unpersistedSp, DeviceTierDefaults.STANDARD)
        val unpersistedProbeDispatcher = StandardTestDispatcher()
        val unpersistedHost = ViewerHost(
            app,
            unpersistedPrefs,
            renderBackendProbeDispatcher = unpersistedProbeDispatcher,
        )
        unpersistedProbeDispatcher.scheduler.advanceUntilIdle()
        assertNull(
            "async probe must not fail: ${unpersistedHost.renderBackendProbeFailure}",
            unpersistedHost.renderBackendProbeFailure,
        )
        val beforeUnpersisted = runBlocking { withTimeout(5_000L) { unpersistedHost.uiEffectsState.first() } }
        assertTrue(beforeUnpersisted.crtEffectsEnabled)
        assertTrue(beforeUnpersisted.glassEffectsEnabled)
        assertTrue(beforeUnpersisted.decorativeAnimationsEnabled)

        unpersistedHost.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)
        val afterUnpersisted = runBlocking {
            withTimeout(5_000L) {
                unpersistedHost.uiEffectsState.first {
                    !it.crtEffectsEnabled && !it.glassEffectsEnabled && !it.decorativeAnimationsEnabled
                }
            }
        }
        assertFalse(afterUnpersisted.crtEffectsEnabled)
        assertFalse(afterUnpersisted.glassEffectsEnabled)
        assertFalse(afterUnpersisted.decorativeAnimationsEnabled)
        assertFalse(unpersistedSp.contains("crt_effects_enabled"))
        assertFalse(unpersistedSp.contains("glass_effects_enabled"))
    }

    @Test
    fun `ViewerHost preserves user-persisted cache_total_limit_mb on runtime CONSTRAINED reclassification`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        configureStandardHardware(app)

        val sp = freshSharedPreferences("runtime_tier_persisted_cache_limit")
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        prefs.cacheTotalLimitMb = 1024

        RenderBackendProbe.gpuRendererEglProbeOverrideForTests = { "Adreno (TM) 740" }
        val probeDispatcher = StandardTestDispatcher()
        val host = ViewerHost(app, prefs, renderBackendProbeDispatcher = probeDispatcher)
        probeDispatcher.scheduler.advanceUntilIdle()
        assertNull(
            "async probe must not fail: ${host.renderBackendProbeFailure}",
            host.renderBackendProbeFailure,
        )
        assertEquals(1024L * AssetCacheManager.BYTES_PER_MIB, host.caches.totalLimitBytes())

        host.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)
        runBlocking {
            host.lastCacheLimitReconfigureJob?.join()
            host.awaitGridCacheIdle()
        }

        // User-persisted 1024 MiB limit must NOT be overwritten by CONSTRAINED's 512 MiB default.
        assertEquals(1024, prefs.cacheTotalLimitMb)
        assertEquals(1024L * AssetCacheManager.BYTES_PER_MIB, host.caches.totalLimitBytes())
    }

    @Test
    fun `ViewerHost updates unset pbrMaterialsEnabled on runtime CONSTRAINED reclassification without overwriting explicit user choice`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        configureStandardHardware(app)
        RenderBackendProbe.gpuRendererEglProbeOverrideForTests = { "Adreno (TM) 740" }

        val unsetSp = freshSharedPreferences("runtime_tier_unset_pbr")
        val unsetPrefs = Prefs(unsetSp, DeviceTierDefaults.STANDARD)
        val unsetDispatcher = StandardTestDispatcher()
        val unsetHost = ViewerHost(app, unsetPrefs, renderBackendProbeDispatcher = unsetDispatcher)
        unsetDispatcher.scheduler.advanceUntilIdle()
        assertNull(
            "async probe must not fail: ${unsetHost.renderBackendProbeFailure}",
            unsetHost.renderBackendProbeFailure,
        )
        assertTrue(unsetHost.pbrMaterialsEnabled.value)

        unsetHost.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)
        assertFalse(unsetHost.pbrMaterialsEnabled.value)
        assertFalse(unsetPrefs.pbrMaterialsEnabled)
        assertFalse("Tier reclassification must not persist pbr_materials_enabled", unsetSp.contains("pbr_materials_enabled"))

        val persistedSp = freshSharedPreferences("runtime_tier_persisted_pbr")
        val persistedPrefs = Prefs(persistedSp, DeviceTierDefaults.STANDARD)
        persistedPrefs.pbrMaterialsEnabled = true
        val persistedDispatcher = StandardTestDispatcher()
        val persistedHost = ViewerHost(app, persistedPrefs, renderBackendProbeDispatcher = persistedDispatcher)
        persistedDispatcher.scheduler.advanceUntilIdle()
        assertNull(
            "async probe must not fail: ${persistedHost.renderBackendProbeFailure}",
            persistedHost.renderBackendProbeFailure,
        )
        assertTrue(persistedHost.pbrMaterialsEnabled.value)

        persistedHost.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)
        assertTrue(persistedHost.pbrMaterialsEnabled.value)
        assertTrue(persistedPrefs.pbrMaterialsEnabled)
    }

    @Test
    fun `GridWebViewStorageManager updateMaxProfiles lowers cap and evicts excess inactive profiles`() {
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        backend.profiles.addAll(listOf("grid_agni", "grid_aditi", "grid_osgrid", "grid_kitely", "Default"))
        val manager = GridWebViewStorageManager(
            initialGridKey = Grid.AGNI.key,
            backend = backend,
            mainThreadExecutor = { r -> r.run() },
            maxProfiles = 4,
        )
        assertEquals(4, manager.currentMaxProfiles)

        manager.updateMaxProfiles(2)

        assertEquals(2, manager.currentMaxProfiles)
        val remainingGridProfiles = backend.profiles.filter { GridWebViewStorageManager.isGridProfileName(it) }
        assertEquals(2, remainingGridProfiles.size)
        assertTrue("Active grid profile must be preserved", "grid_agni" in backend.profiles)
        assertTrue("Default profile must be preserved", "Default" in backend.profiles)
    }

    @Test
    fun `ChatLogStore updateMaxLogBytes lowers cap and prunes older segments in active directories`() {
        val tempDir = Files.createTempDirectory("chat_log_runtime_tier_prune").toFile()
        try {
            val maxSegmentBytes = 4096L
            val store = ChatLogStore(
                rootDir = tempDir,
                maxLogBytes = 64L * 1024L,
                maxSegmentBytes = maxSegmentBytes,
            )
            val account = "agni_Tier_Prune"
            val payload = "z".repeat(400)
            for (i in 1..100) {
                store.append(
                    account,
                    ChatLogRecord(
                        timestampMs = 1_700_000_000_000L + i,
                        channelKey = ChatLogStore.CHANNEL_LOCAL,
                        channelLabel = "Local Chat",
                        senderName = "Resident",
                        message = "msg-$i-$payload",
                        outgoing = false,
                    ),
                )
            }
            val beforeBytes = store.totalBytesOnDisk(account)
            assertTrue("Expected > 20 KiB before pruning, got $beforeBytes", beforeBytes > 20L * 1024L)

            val tighterCap = 8L * 1024L
            store.updateMaxLogBytes(tighterCap)
            assertEquals(tighterCap, store.maxLogBytes)

            val afterBytes = store.totalBytesOnDisk(account)
            assertTrue(
                "Expected bytes ($afterBytes) <= $tighterCap + $maxSegmentBytes after updateMaxLogBytes",
                afterBytes <= tighterCap + maxSegmentBytes,
            )
            assertTrue("Newest record must survive pruning", store.loadAll(account).last().message.startsWith("msg-100-"))
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun `StreamingCacheController and AndroidSoundBackend updateCacheLimits update caps in place`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = Files.createTempDirectory("streaming_cache_limit_test").toFile()
        val sp = freshSharedPreferences("streaming_sound_limit_test")
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        val host = ViewerHost(app, prefs)
        try {
            val streaming = StreamingCacheController(
                context = app,
                initialRootDir = tempDir,
                initialStreamingLimitBytes = 32L * AssetCacheManager.BYTES_PER_MIB,
                initialDownloadsLimitBytes = 32L * AssetCacheManager.BYTES_PER_MIB,
                initialMemoryCacheBytes = 16L * 1024L * 1024L,
            )
            assertEquals(16L * 1024L * 1024L, streaming.memoryCacheLimitBytes())

            streaming.updateCacheLimits(maxMemoryCacheBytes = 6L * 1024L * 1024L)
            assertEquals(6L * 1024L * 1024L, streaming.memoryCacheLimitBytes())

            val soundBackend = AndroidSoundBackend(
                context = app,
                sounds = host.sounds,
                maxPcmCacheBytes = 16L * 1024L * 1024L,
            )
            assertEquals(16L * 1024L * 1024L, soundBackend.maxPcmCacheBytes)
            soundBackend.updateCacheLimits(maxPcmCacheBytes = 4L * 1024L * 1024L)
            assertEquals(4L * 1024L * 1024L, soundBackend.maxPcmCacheBytes)
            soundBackend.release()
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun `ActiveRenderEngineRegistry, AdaptiveFrameGovernor, and SharedFramePacingCoordinator handle runtime tier downgrade`() {
        val registry = ActiveRenderEngineRegistry()
        assertFalse(registry.dispatchDeviceTier(DeviceTier.CONSTRAINED))

        val delivered = CopyOnWriteArrayList<DeviceTier>()
        val engine = object : RenderMemoryTrimmable {
            override fun trimMemory(tier: MemoryTrimTier) {}
            override fun applyDeviceTier(tier: DeviceTier) {
                val _ = delivered.add(tier)
            }
        }
        registry.register(engine)
        assertTrue(registry.dispatchDeviceTier(DeviceTier.CONSTRAINED))
        assertEquals(listOf(DeviceTier.CONSTRAINED), delivered.toList())
        registry.unregister(engine)

        // AdaptiveFrameGovernor clamps FULL -> BALANCED immediately on CONSTRAINED and never promotes back to FULL.
        val gov = AdaptiveFrameGovernor(
            stepDownThresholdFrames = 2,
            stepUpThresholdFrames = 2,
            deviceTier = DeviceTier.STANDARD,
        )
        assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)

        val _ = gov.updateDeviceTier(DeviceTier.CONSTRAINED)
        assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)

        repeat(20) {
            val snap = gov.recordFrameTimeNanos(
                frameDurationNanos = 5_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
            )
            assertEquals(BudgetTier.BALANCED, snap.tier)
        }

        // SharedFramePacingCoordinator propagates tier update to its internal governor.
        val pacing = SharedFramePacingCoordinator(deviceTier = DeviceTier.STANDARD)
        assertEquals(BudgetTier.FULL, pacing.currentBudget.tier)
        val _ = pacing.updateDeviceTier(DeviceTier.CONSTRAINED)
        assertEquals(BudgetTier.BALANCED, pacing.currentBudget.tier)
    }
}
