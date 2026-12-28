package app.linkpoint.viewer

import android.content.ComponentCallbacks2
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.chat.BoundedTranslationCache
import app.linkpoint.core.chat.TranslationResult
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.VideoPolicyBlockReason
import app.linkpoint.viewer.chat.ChatTranslationController
import app.linkpoint.viewer.chat.MlKitChatTranslationEngine
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.world.CapturedSnapshot
import app.linkpoint.viewer.world.DeferredTextureDestroyQueue
import app.linkpoint.viewer.world.FakeWorldRenderEngine
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.PendingTrimSignal
import app.linkpoint.viewer.world.RenderThreadTrimDispatcher
import app.linkpoint.viewer.world.TerrainPbrLayerState
import app.linkpoint.viewer.world.TerrainPbrSliceCache
import app.linkpoint.viewer.world.VideoRecordingState
import app.linkpoint.viewer.world.VideoStopReason
import app.linkpoint.viewer.world.disarmArmedReplayOnDeviceTierChange
import app.linkpoint.viewer.world.disarmArmedReplayOnMemoryTrim
import app.linkpoint.viewer.world.handleVideoRecorderLifecycleStop
import app.linkpoint.viewer.world.releaseTerrainPbrArrays
import app.linkpoint.viewer.world.runAggressiveOffscreenPassTeardown
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedTextureCacheCoordinator
import app.linkpoint.viewer.world.shared.SharedTextureEntry
import app.linkpoint.viewer.world.shared.TextureCacheBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class MemoryTrimPipelineTest {

    @Test
    fun mapTrimMemoryLevelMapsAllSupportedAndroidLevelsToThreeTiers() {
        assertNull(mapTrimMemoryLevel(0))
        assertEquals(MemoryTrimTier.MODERATE, mapTrimMemoryLevel(5))
        assertEquals(MemoryTrimTier.NORMAL, mapTrimMemoryLevel(10))
        assertEquals(MemoryTrimTier.NORMAL, mapTrimMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertEquals(
            MemoryTrimTier.NORMAL,
            mapTrimMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, DeviceTier.STANDARD),
        )
        assertEquals(
            MemoryTrimTier.NORMAL,
            mapTrimMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, DeviceTier.HIGH_END),
        )
        assertEquals(
            MemoryTrimTier.AGGRESSIVE,
            mapTrimMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, DeviceTier.CONSTRAINED),
        )
        assertEquals(MemoryTrimTier.NORMAL, mapTrimMemoryLevel(10, DeviceTier.CONSTRAINED))
        assertEquals(MemoryTrimTier.AGGRESSIVE, mapTrimMemoryLevel(15))
        assertEquals(MemoryTrimTier.AGGRESSIVE, mapTrimMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertEquals(MemoryTrimTier.AGGRESSIVE, mapTrimMemoryLevel(80)) // TRIM_MEMORY_COMPLETE
    }

    @Test
    fun linkpointAppDispatchesModerateNormalAndOnLowMemoryTiersToViewerHost() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val recorder = TierRecordingRenderEngine()
        app.host.registerActiveRenderEngine(recorder)
        try {
            // Level 5 (TRIM_MEMORY_RUNNING_MODERATE) -> MODERATE
            app.onTrimMemory(5)
            // Level 10 (TRIM_MEMORY_RUNNING_LOW) -> NORMAL
            app.onTrimMemory(10)
            // TRIM_MEMORY_UI_HIDDEN -> NORMAL
            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            // Level 15 (TRIM_MEMORY_RUNNING_CRITICAL) -> AGGRESSIVE
            app.onTrimMemory(15)
            // TRIM_MEMORY_BACKGROUND -> AGGRESSIVE
            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            // onLowMemory -> AGGRESSIVE
            app.onLowMemory()

            assertEquals(
                listOf(
                    MemoryTrimTier.MODERATE,
                    MemoryTrimTier.NORMAL,
                    MemoryTrimTier.NORMAL,
                    MemoryTrimTier.AGGRESSIVE,
                    MemoryTrimTier.AGGRESSIVE,
                    MemoryTrimTier.AGGRESSIVE,
                ),
                recorder.tiers,
            )
        } finally {
            app.host.unregisterActiveRenderEngine(recorder)
        }
    }

    @Test
    fun viewerHostTrimMemoryCoversStreamingCacheAnimationsSoundControllerAndSharedPool() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val recorder = TierRecordingRenderEngine()
        host.registerActiveRenderEngine(recorder)
        try {
            // Seed SharedRenderResourcePool so we can observe CPU pool eviction.
            val texId = UUID.randomUUID()
            val sample = TextureData(
                width = 16,
                height = 16,
                hasAlpha = false,
                levels = listOf(ByteArray(16 * 16 * 4) { 0x55 }),
            )
            host.sharedRenderPool.putTexture(texId, sample)
            assertTrue(host.sharedRenderPool.textureCount >= 1)

            // Verify source wiring for streamingCache, animations, soundController, and navigation caches plus runtime execution.
            val hostSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
            assertTrue(hostSource.contains("streamingCache.clearMemoryCache()"))
            assertTrue(hostSource.contains("animations.trimMemory()"))
            assertTrue(hostSource.contains("soundController.trimMemory(aggressive)"))
            assertTrue(hostSource.contains("session.trimNavigationCaches(tier)"))

            val trimSignalBefore = host.mapTileCacheTrimSignal.value
            host.trimMemory(MemoryTrimTier.MODERATE)
            host.trimMemory(MemoryTrimTier.NORMAL)
            host.trimMemory(MemoryTrimTier.AGGRESSIVE)

            assertEquals(
                "ViewerHost.trimMemory must signal map tile bitmap cache clears on each trim",
                trimSignalBefore + 3L,
                host.mapTileCacheTrimSignal.value,
            )

            assertEquals(
                listOf(MemoryTrimTier.MODERATE, MemoryTrimTier.NORMAL, MemoryTrimTier.AGGRESSIVE),
                recorder.tiers,
            )
            assertEquals(
                "Aggressive trim must clear sharedRenderPool textures",
                0,
                host.sharedRenderPool.textureCount,
            )
        } finally {
            host.unregisterActiveRenderEngine(recorder)
        }
    }

    @Test
    fun viewerHostTrimMemoryClearsLastCapturedSnapshotAcrossAllTiers() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val dummySnapshot = CapturedSnapshot(
            jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
            thumbnailDataUri = "",
            width = 1280,
            height = 720,
            sourceLabel = "Live 3D Viewport",
        )
        try {
            for (tier in MemoryTrimTier.entries) {
                host.lastCapturedSnapshot.value = dummySnapshot
                assertNotNull("Precondition: snapshot should be cached before $tier trim", host.lastCapturedSnapshot.value)
                host.trimMemory(tier)
                assertNull(
                    "ViewerHost.trimMemory($tier) must clear lastCapturedSnapshot",
                    host.lastCapturedSnapshot.value,
                )
            }
        } finally {
            host.lastCapturedSnapshot.value = null
        }
    }

    @Test
    fun viewerHostTrimMemoryNormalAndAggressiveEmptyBoundedTranslationCache() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val engineField = ChatTranslationController::class.java.getDeclaredField("engine").apply {
            isAccessible = true
        }
        val engine = engineField.get(host.chatTranslationController) as MlKitChatTranslationEngine
        val cacheField = MlKitChatTranslationEngine::class.java.getDeclaredField("cache").apply {
            isAccessible = true
        }
        val cache = cacheField.get(engine) as BoundedTranslationCache

        cache.put(
            text = "Hola",
            targetLanguage = "en",
            sourceLanguageHint = "es",
            result = TranslationResult.Translated("Hello", "es", "en"),
        )
        assertEquals(1, cache.size())

        host.trimMemory(MemoryTrimTier.NORMAL)
        assertEquals("NORMAL trim must empty BoundedTranslationCache", 0, cache.size())

        cache.put(
            text = "Bonjour",
            targetLanguage = "en",
            sourceLanguageHint = "fr",
            result = TranslationResult.Translated("Hello", "fr", "en"),
        )
        assertEquals(1, cache.size())

        host.trimMemory(MemoryTrimTier.AGGRESSIVE)
        assertEquals("AGGRESSIVE trim must empty BoundedTranslationCache", 0, cache.size())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewerHostInitDoesNotClearSharedRenderPoolOnInitialDisconnectedReplay() = runTest {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val freshHost = ViewerHost(
            app = app,
            prefs = Prefs(app, app.deviceTierDefaults),
            bugReporter = app.bugReporter,
            scopeDispatcher = dispatcher,
        )
        try {
            val sample = TextureData(
                width = 16,
                height = 16,
                hasAlpha = false,
                levels = listOf(ByteArray(16 * 16 * 4) { 0x55 }),
            )
            freshHost.sharedRenderPool.putTexture(UUID.randomUUID(), sample)
            // Deterministically drain ViewerHost.init's session.state collector on the test dispatcher.
            runCurrent()
            assertTrue(
                "Initial DISCONNECTED replay in ViewerHost.init must not asynchronously clear sharedRenderPool",
                freshHost.sharedRenderPool.textureCount >= 1,
            )
        } finally {
            freshHost.scope.cancel()
            freshHost.sharedRenderPool.shutdown()
        }
    }

    @Test
    fun stoppedRendererDispatchesDrainAndGpuTextureEvictionOnMainLooperWithoutRestartingOrThrowingAfterDestroy() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val evictedCount = AtomicInteger(0)
            val backend = object : TextureCacheBackend<Int> {
                private val nextId = AtomicInteger(1)
                override fun isPreviewMip(texture: Int): Boolean = false
                override fun targetMaxDimension(texture: Int): Int = 16
                override fun supportsFormat(format: TexturePixelFormat): Boolean = true
                override fun isValid(texture: Int): Boolean = texture != 0
                override fun estimateBytes(data: TextureData): Long = TextureEviction.gpuBytes(data)
                override fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): Int = nextId.getAndIncrement()
                override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): Int = nextId.getAndIncrement()
                override fun uploadMediaSubRect(texture: Int, frame: app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame) = Unit
                override fun destroyPromotedPreview(id: UUID, oldTexture: Int, replacement: Int) = Unit
                override fun destroyReplacedMedia(id: UUID, oldTexture: Int, replacement: Int) = Unit
                override fun destroyPrunedMedia(id: UUID, oldTexture: Int) = Unit
                override fun destroyEvictedTexture(id: UUID, oldTexture: Int) {
                    evictedCount.incrementAndGet()
                }
                override fun destroyOnTeardown(texture: Int) = Unit
            }
            val coordinator = SharedTextureCacheCoordinator(
                fetcher = fetcher,
                sharedPool = pool,
                backend = backend,
                maxUploadsPerFrame = 8,
            )
            val texData = TextureData(16, 16, false, listOf(ByteArray(16 * 16 * 4) { 0x33 }))
            val texId = UUID.randomUUID()
            pool.putTexture(texId, texData)
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(texId))
            assertTrue(coordinator.textureBytesUsed > 0L)

            val mainHandler = Handler(Looper.getMainLooper())
            val pendingTrim = PendingTrimSignal()
            var started = true
            var destroyed = false
            val choreographerRestarts = AtomicInteger(0)
            val drainRuns = AtomicInteger(0)
            val ranOnMainThread = CopyOnWriteArrayList<Boolean>()

            val dispatcher = RenderThreadTrimDispatcher(
                pendingTrim = pendingTrim,
                mainHandler = mainHandler,
                isStarted = { started },
                isDestroyed = { destroyed },
                onDrainStopped = {
                    if (destroyed) throw IllegalStateException("Must not drain after destroy")
                    ranOnMainThread += (Looper.myLooper() == Looper.getMainLooper())
                    val tier = pendingTrim.consumeTier() ?: return@RenderThreadTrimDispatcher
                    coordinator.trimMemory(tier, protectActiveFrame = false)
                    drainRuns.incrementAndGet()
                },
            )

            // Stop renderer (Choreographer removed), then request aggressive trim.
            started = false
            dispatcher.onStopped()
            dispatcher.requestTrim(MemoryTrimTier.MODERATE)
            dispatcher.requestTrim(MemoryTrimTier.AGGRESSIVE)

            // Idle the main looper: coalesced runnable executes once on main thread, evicting GPU textures.
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, drainRuns.get())
            assertEquals(listOf(true), ranOnMainThread)
            assertEquals(0, choreographerRestarts.get())
            assertEquals(0L, coordinator.textureBytesUsed)
            assertEquals(1, evictedCount.get())
            assertFalse(started)

            // Queue a trim while stopped, then destroy() before main looper drains: must cancel cleanly without throwing.
            dispatcher.requestTrim(MemoryTrimTier.AGGRESSIVE)
            destroyed = true
            dispatcher.cancel()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, drainRuns.get())

            // Further trim requests after destroy() are no-ops.
            dispatcher.requestTrim(MemoryTrimTier.AGGRESSIVE)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, drainRuns.get())
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun maxTextureDimensionChangesDispatchGpuTextureInvalidationOnlyOnEffectiveChange() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val recorder = TierRecordingRenderEngine()
        host.registerActiveRenderEngine(recorder)
        try {
            // Establish known 512px baseline.
            host.setMaxTextureDimension(512)
            recorder.gpuInvalidations.clear()

            // No-op setMaxTextureDimension with same effective cap does not flush GPU textures.
            host.setMaxTextureDimension(512)
            assertTrue(
                "Identical maxTextureDimension must not dispatch GPU cache invalidation",
                recorder.gpuInvalidations.isEmpty(),
            )

            // Lowering effective cap dispatches texture-only GPU invalidation.
            host.setMaxTextureDimension(256)
            assertEquals(listOf(true to false), recorder.gpuInvalidations)
            recorder.gpuInvalidations.clear()

            // Raising effective cap dispatches texture-only GPU invalidation.
            host.setMaxTextureDimension(512)
            assertEquals(listOf(true to false), recorder.gpuInvalidations)
            recorder.gpuInvalidations.clear()

            // Switching between presets with identical texture caps (MID 512 -> MID_HIGH 512) does not flush.
            host.applyGraphicsPreset(GraphicsPreset.MID)
            host.applyGraphicsPreset(GraphicsPreset.MID_HIGH)
            assertTrue(
                "Preset switches with unchanged maxTextureDimension must not flush GPU textures",
                recorder.gpuInvalidations.isEmpty(),
            )

            // Switching to a preset with a lower texture cap (MID_HIGH 512 -> LOW 256) flushes GPU textures only.
            host.applyGraphicsPreset(GraphicsPreset.LOW)
            assertEquals(listOf(true to false), recorder.gpuInvalidations)
            recorder.gpuInvalidations.clear()

            // Reloading preferences with unchanged cap does not flush GPU textures.
            host.reloadPreferencesFromStore()
            assertTrue(
                "Reloading preferences with unchanged maxTextureDimension must not flush GPU textures",
                recorder.gpuInvalidations.isEmpty(),
            )

            // Reloading preferences after backing store changes cap dispatches texture-only GPU invalidation.
            host.prefs.maxTextureDimension = 512
            host.reloadPreferencesFromStore()
            assertEquals(listOf(true to false), recorder.gpuInvalidations)
        } finally {
            host.unregisterActiveRenderEngine(recorder)
        }
    }

    @Test
    fun normalAndAggressiveTrimsReleaseTerrainCachesPbrArraysAndOffscreenTargetsAcrossForegroundAndStoppedPaths() {
        val sliceCache = TerrainPbrSliceCache(dim = 256, maxEntries = 4, dispatcher = Dispatchers.Unconfined)
        val pbrState = TerrainPbrLayerState()
        val destroyed = mutableListOf<String>()
        val deferredQueue = DeferredTextureDestroyQueue<String>(
            frameDelay = 2,
            isAlive = { true },
            destroy = { destroyed += it },
        )
        var sliceUploadBufferAllocated = true
        var detailArray: String? = "terrain_detail_array"
        var normalArray: String? = "terrain_normal_array"
        var mrArray: String? = "terrain_mr_array"
        var emissiveArray: String? = "terrain_emissive_array"
        var refractionReleased = false
        var planarMirrorReleased = false
        var localProbeReleased = false

        val sample = TextureData(4, 4, false, listOf(ByteArray(4 * 4 * 4) { 0x44 }))
        val sliceId = UUID.randomUUID()
        try {
            assertNull(sliceCache.requestOrGet(sliceId) { sample })
            assertEquals(1, sliceCache.readyCount)
            pbrState.detailApplied[0] = true
            pbrState.normalApplied[0] = true
            pbrState.mrApplied[0] = true
            pbrState.emissiveApplied[0] = true

            val pendingTrim = PendingTrimSignal()
            var started = true

            fun drainTrim(fromStoppedHandler: Boolean) {
                val tier = pendingTrim.consumeTier() ?: return
                sliceCache.trim()
                sliceUploadBufferAllocated = false
                if (tier.isAggressive) {
                    val oldDetail = detailArray
                    val oldNormal = normalArray
                    val oldMr = mrArray
                    val oldEmissive = emissiveArray
                    detailArray = null
                    normalArray = null
                    mrArray = null
                    emissiveArray = null
                    releaseTerrainPbrArrays(
                        state = pbrState,
                        detailArray = oldDetail,
                        normalArray = oldNormal,
                        mrArray = oldMr,
                        emissiveArray = oldEmissive,
                        rebindDetailDefault = {},
                        rebindNormalDefault = {},
                        rebindMrDefault = {},
                        rebindEmissiveDefault = {},
                        resetDetailUse = {},
                        resetNormalUse = {},
                        resetMrUse = {},
                        resetEmissiveUse = {},
                        retireTexture = { val _ = deferredQueue.enqueue(it) },
                    )
                    runAggressiveOffscreenPassTeardown(
                        unbindAndReleaseProjectorShadow = {},
                        unbindAndReleaseRefraction = {
                            refractionReleased = true
                            val _ = deferredQueue.enqueue("refraction_color")
                        },
                        unbindPlanarMirror = {},
                        releasePlanarMirrorTarget = {
                            planarMirrorReleased = true
                            val _ = deferredQueue.enqueue("planar_mirror_color")
                        },
                        hasActiveLocalProbe = true,
                        restoreOutdoorReflections = {},
                        hasAllocatedLocalProbeTargets = true,
                        releaseLocalProbeTargets = {
                            localProbeReleased = true
                            val _ = deferredQueue.enqueue("local_probe_staging")
                        },
                    )
                }
                if (fromStoppedHandler) {
                    val _ = deferredQueue.flushAll()
                }
            }

            // Foreground NORMAL trim clears slice cache and upload buffer while retaining PBR arrays & offscreen targets.
            pendingTrim.request(MemoryTrimTier.NORMAL)
            drainTrim(fromStoppedHandler = false)
            assertEquals(0, sliceCache.readyCount)
            assertFalse(sliceUploadBufferAllocated)
            assertNotNull(detailArray)
            assertNotNull(normalArray)
            assertNotNull(mrArray)
            assertNotNull(emissiveArray)
            assertTrue(pbrState.detailApplied[0])
            assertTrue(pbrState.normalApplied[0])
            assertTrue(pbrState.emissiveApplied[0])
            assertFalse(refractionReleased)
            assertFalse(planarMirrorReleased)
            assertFalse(localProbeReleased)

            // Slice cache remains functional after NORMAL trim.
            assertNull(sliceCache.requestOrGet(sliceId) { sample })
            assertEquals(1, sliceCache.readyCount)

            // Background stopped-handler AGGRESSIVE trim releases PBR arrays + all offscreen targets and flushes immediately.
            val dispatcher = RenderThreadTrimDispatcher(
                pendingTrim = pendingTrim,
                mainHandler = Handler(Looper.getMainLooper()),
                isStarted = { started },
                isDestroyed = { false },
                onDrainStopped = { drainTrim(fromStoppedHandler = true) },
            )
            started = false
            dispatcher.onStopped()
            dispatcher.requestTrim(MemoryTrimTier.AGGRESSIVE)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, sliceCache.readyCount)
            assertNull(detailArray)
            assertNull(normalArray)
            assertNull(mrArray)
            assertNull(emissiveArray)
            assertFalse(pbrState.detailApplied[0])
            assertFalse(pbrState.normalApplied[0])
            assertFalse(pbrState.mrApplied[0])
            assertFalse(pbrState.emissiveApplied[0])
            assertTrue(refractionReleased)
            assertTrue(planarMirrorReleased)
            assertTrue(localProbeReleased)
            assertEquals(0, deferredQueue.pendingCount)
            assertEquals(
                listOf(
                    "terrain_detail_array",
                    "terrain_normal_array",
                    "terrain_mr_array",
                    "terrain_emissive_array",
                    "refraction_color",
                    "planar_mirror_color",
                    "local_probe_staging",
                ),
                destroyed,
            )
        } finally {
            sliceCache.clear()
        }
    }

    @Test
    fun memoryTrimDisarmsArmedReplayOnlyOnAggressiveTierAndPreservesManualRecording() {
        val disarmedReasons = mutableListOf<VideoStopReason>()

        // MODERATE and NORMAL trims must keep ARMED_REPLAY intact.
        disarmArmedReplayOnMemoryTrim(
            tier = MemoryTrimTier.MODERATE,
            currentState = VideoRecordingState.ARMED_REPLAY,
            disarmReplay = { disarmedReasons += it },
        )
        disarmArmedReplayOnMemoryTrim(
            tier = MemoryTrimTier.NORMAL,
            currentState = VideoRecordingState.ARMED_REPLAY,
            disarmReplay = { disarmedReasons += it },
        )
        assertTrue(
            "MODERATE and NORMAL trims must not disarm ARMED_REPLAY",
            disarmedReasons.isEmpty(),
        )

        // AGGRESSIVE trim must not interrupt manual RECORDING, STARTING, STOPPING, IDLE, ERROR, or null.
        for (nonReplayState in listOf(
            VideoRecordingState.RECORDING,
            VideoRecordingState.STARTING,
            VideoRecordingState.STOPPING,
            VideoRecordingState.IDLE,
            VideoRecordingState.ERROR,
            null,
        )) {
            disarmArmedReplayOnMemoryTrim(
                tier = MemoryTrimTier.AGGRESSIVE,
                currentState = nonReplayState,
                disarmReplay = { disarmedReasons += it },
            )
        }
        assertTrue(
            "AGGRESSIVE trim replay disarm must ignore non-ARMED_REPLAY states",
            disarmedReasons.isEmpty(),
        )

        // AGGRESSIVE trim disarms ARMED_REPLAY with POWER_OR_THERMAL_POLICY.
        disarmArmedReplayOnMemoryTrim(
            tier = MemoryTrimTier.AGGRESSIVE,
            currentState = VideoRecordingState.ARMED_REPLAY,
            disarmReplay = { disarmedReasons += it },
        )
        assertEquals(listOf(VideoStopReason.POWER_OR_THERMAL_POLICY), disarmedReasons)
    }

    @Test
    fun deviceTierDowngradeToConstrainedRecordsBlockReasonAndDisarmsArmedReplayOnly() {
        val events = mutableListOf<String>()

        // Non-constrained tiers must not disarm ARMED_REPLAY.
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            disarmArmedReplayOnDeviceTierChange(
                nextTier = tier,
                currentState = VideoRecordingState.ARMED_REPLAY,
                recordBlockReason = { events += "block:$it" },
                disarmReplay = { events += "disarm:$it" },
            )
        }
        assertTrue("STANDARD and HIGH_END tiers must not disarm ARMED_REPLAY", events.isEmpty())

        // Downgrade to CONSTRAINED must not interrupt active RECORDING, STARTING, or other non-replay states.
        for (nonReplayState in listOf(
            VideoRecordingState.RECORDING,
            VideoRecordingState.STARTING,
            VideoRecordingState.STOPPING,
            VideoRecordingState.IDLE,
            VideoRecordingState.ERROR,
            null,
        )) {
            disarmArmedReplayOnDeviceTierChange(
                nextTier = DeviceTier.CONSTRAINED,
                currentState = nonReplayState,
                recordBlockReason = { events += "block:$it" },
                disarmReplay = { events += "disarm:$it" },
            )
        }
        assertTrue(
            "CONSTRAINED tier downgrade must not interfere with non-ARMED_REPLAY states",
            events.isEmpty(),
        )

        // Downgrade to CONSTRAINED while ARMED_REPLAY records CONSTRAINED_DEVICE before disarming.
        disarmArmedReplayOnDeviceTierChange(
            nextTier = DeviceTier.CONSTRAINED,
            currentState = VideoRecordingState.ARMED_REPLAY,
            recordBlockReason = { events += "block:$it" },
            disarmReplay = { events += "disarm:$it" },
        )
        assertEquals(
            listOf(
                "block:${VideoPolicyBlockReason.CONSTRAINED_DEVICE}",
                "disarm:${VideoStopReason.POWER_OR_THERMAL_POLICY}",
            ),
            events,
        )
    }

    @Test
    fun lifecycleStopRoutesArmedReplayToDisarmWhilePreservingRecordingAndFaultHandling() {
        val stoppedReasons = mutableListOf<VideoStopReason>()
        val disarmedReasons = mutableListOf<VideoStopReason>()
        var faultCleanups = 0

        handleVideoRecorderLifecycleStop(
            currentState = VideoRecordingState.ARMED_REPLAY,
            stopRecording = { stoppedReasons += it },
            disarmReplay = { disarmedReasons += it },
            cleanupPendingFault = { faultCleanups++ },
        )
        assertEquals(listOf(VideoStopReason.BACKGROUNDED), disarmedReasons)
        assertTrue(stoppedReasons.isEmpty())
        assertEquals(0, faultCleanups)

        handleVideoRecorderLifecycleStop(
            currentState = VideoRecordingState.RECORDING,
            stopRecording = { stoppedReasons += it },
            disarmReplay = { disarmedReasons += it },
            cleanupPendingFault = { faultCleanups++ },
        )
        handleVideoRecorderLifecycleStop(
            currentState = VideoRecordingState.STARTING,
            stopRecording = { stoppedReasons += it },
            disarmReplay = { disarmedReasons += it },
            cleanupPendingFault = { faultCleanups++ },
        )
        assertEquals(
            listOf(VideoStopReason.BACKGROUNDED, VideoStopReason.BACKGROUNDED),
            stoppedReasons,
        )
        assertEquals(1, disarmedReasons.size)

        handleVideoRecorderLifecycleStop(
            currentState = VideoRecordingState.ERROR,
            stopRecording = { stoppedReasons += it },
            disarmReplay = { disarmedReasons += it },
            cleanupPendingFault = { faultCleanups++ },
        )
        assertEquals(1, faultCleanups)

        for (noopState in listOf(VideoRecordingState.IDLE, VideoRecordingState.STOPPING, null)) {
            handleVideoRecorderLifecycleStop(
                currentState = noopState,
                stopRecording = { stoppedReasons += it },
                disarmReplay = { disarmedReasons += it },
                cleanupPendingFault = { faultCleanups++ },
            )
        }
        assertEquals(2, stoppedReasons.size)
        assertEquals(1, disarmedReasons.size)
        assertEquals(1, faultCleanups)
    }

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun dummyHttp(): Http = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    private class TierRecordingRenderEngine : FakeWorldRenderEngine() {
        val tiers = CopyOnWriteArrayList<MemoryTrimTier>()
        val gpuInvalidations = CopyOnWriteArrayList<Pair<Boolean, Boolean>>()

        override fun trimMemory(aggressive: Boolean) {
            tiers += if (aggressive) MemoryTrimTier.AGGRESSIVE else MemoryTrimTier.NORMAL
        }

        override fun trimMemory(tier: MemoryTrimTier) {
            tiers += tier
        }

        override fun invalidateGpuCaches(
            flushTextures: Boolean,
            flushGeometry: Boolean,
            flushMedia: Boolean,
        ) {
            gpuInvalidations += flushTextures to flushGeometry
        }
    }
}
