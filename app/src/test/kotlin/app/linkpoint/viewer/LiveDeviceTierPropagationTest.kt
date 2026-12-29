package app.linkpoint.viewer

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.MemoryTrimTier
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.Friend
import app.linkpoint.core.scene.AssetStreamingTier
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.search.AppSearchIndexManager
import app.linkpoint.viewer.search.AppSearchSessionBackend
import app.linkpoint.viewer.search.AppSearchStorageKind
import app.linkpoint.viewer.ui.awaitSharedRenderBackendProbe
import app.linkpoint.viewer.world.ActiveRenderEngineRegistry
import app.linkpoint.viewer.world.FakeWorldRenderEngine
import app.linkpoint.viewer.world.MobileMaterialCompiler
import app.linkpoint.viewer.world.PendingDeviceTierSignal
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.VulkanCapabilityInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class LiveDeviceTierPropagationTest {

    @Test
    fun `applyRenderMemoryBudget forwards texture cache byte caps to TextureFetcher`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("live_tier_budget_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        val host = ViewerHost(app, prefs)

        host.applyRenderMemoryBudget(64)
        val expected = MemoryBudgetProfile.forAndroidContext(context = app, vramBudgetMb = 64)
        assertEquals(expected.textureDecodedCacheBytes, host.textures.maxDecodedCacheBytes)
        assertEquals(expected.textureMipCacheBytes, host.textures.maxMipCacheBytes)
        assertEquals(expected.textureStagedRawBytes, host.textures.maxStagedRawBytesLimit)
    }

    @Test
    fun `applyRuntimeDeviceTierReclassification updates TextureFetcher and active renderer even with persisted max_texture_dimension`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("live_tier_persisted_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        // Simulate a user who explicitly persisted a 1024px texture cap before weak GPU reclassification.
        prefs.maxTextureDimension = 1024
        assertTrue(prefs.hasPersistedKey("max_texture_dimension"))

        val host = ViewerHost(app, prefs)
        val engine = TierTrackingRenderEngine()
        host.registerActiveRenderEngine(engine)
        try {
            assertEquals(1024, host.textures.maxDimension)
            assertEquals(1024, host.textures.tierMaxDimension)

            host.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)

            // Stored user preference is preserved, while effective TextureFetcher ceilings are clamped to 256.
            assertEquals(1024, prefs.maxTextureDimension)
            assertEquals(256, host.textures.tierMaxDimension)
            assertEquals(256, host.textures.maxDimension)
            assertEquals(256, host.maxTextureDimension.value)
            assertEquals(DeviceTier.CONSTRAINED, host.deviceTier)
            assertEquals(DeviceTier.CONSTRAINED, host.deviceTierState.value)

            // Active registered renderer receives both GPU texture cache invalidation and live tier update.
            assertEquals(listOf(true to false), engine.flushCalls)
            assertEquals(listOf(DeviceTier.CONSTRAINED), engine.tierUpdates)
        } finally {
            host.unregisterActiveRenderEngine(engine)
        }
    }

    @Test
    fun `applyRuntimeDeviceTierReclassification updates all six fetchers and memoryBudgetProfile even with persisted vram_budget_mb`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("live_tier_vram_persisted_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        prefs.vramBudgetMb = 512
        assertTrue(prefs.hasPersistedKey("vram_budget_mb"))

        val host = ViewerHost(app, prefs)
        assertEquals(DeviceTier.STANDARD, host.memoryBudgetProfile.deviceTier)
        assertEquals(AssetStreamingTier.STANDARD.meshMaxConcurrent, host.meshes.maxConcurrent)

        host.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)

        // Persisted user preference is preserved, while runtime budget and all six non-texture fetchers scale down.
        assertEquals(512, prefs.vramBudgetMb)
        assertEquals(512, host.vramBudgetMb.value)
        assertEquals(DeviceTier.CONSTRAINED, host.memoryBudgetProfile.deviceTier)
        assertTrue(
            "Reclassified budget must shrink GPU geometry cache below 76 MiB",
            host.memoryBudgetProfile.totalGpuGeometryCacheBytes < 76L * 1024L * 1024L,
        )

        assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxConcurrent, host.meshes.maxConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxPriorityConcurrent, host.meshes.maxPriorityConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxDecodeConcurrent, host.meshes.maxDecodeConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxPriorityDecodeConcurrent, host.meshes.maxPriorityDecodeConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxResponseBytes, host.meshes.maxResponseBytes)
        assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxInflatedBytes, host.meshes.maxInflatedBytes)

        assertEquals(AssetStreamingTier.CONSTRAINED.sculptMaxConcurrent, host.sculpts.maxConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.sculptMaxPriorityConcurrent, host.sculpts.maxPriorityConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.sculptMaxResponseBytes, host.sculpts.maxResponseBytes)
        assertEquals(AssetStreamingTier.CONSTRAINED.sculptMaxSourcePixels, host.sculpts.maxSourcePixels)

        assertEquals(AssetStreamingTier.CONSTRAINED.materialMaxConcurrent, host.materials.maxConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.materialMaxPriorityConcurrent, host.materials.maxPriorityConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.materialMaxResponseBytes, host.materials.maxResponseBytes)

        assertEquals(AssetStreamingTier.CONSTRAINED.legacyMaterialMaxConcurrent, host.legacyMaterials.maxConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.legacyMaterialMaxBatchSize, host.legacyMaterials.maxBatchSize)
        assertEquals(AssetStreamingTier.CONSTRAINED.legacyMaterialMaxResponseBytes, host.legacyMaterials.maxResponseBytes)

        assertEquals(AssetStreamingTier.CONSTRAINED.animMaxConcurrent, host.animations.maxConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.animMaxPriorityConcurrent, host.animations.maxPriorityConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.animMaxResponseBytes, host.animations.maxResponseBytes)

        assertEquals(AssetStreamingTier.CONSTRAINED.soundMaxConcurrent, host.sounds.maxConcurrent)
        assertEquals(AssetStreamingTier.CONSTRAINED.soundMaxBytesPerSound, host.sounds.maxBytesPerSound)

        assertEquals(host.memoryBudgetProfile.legacyMaterialCacheEntries, host.legacyMaterials.maxEntries)
        assertEquals(host.memoryBudgetProfile.animCacheBytes, host.animations.maxCachedBytes)
        assertEquals(host.memoryBudgetProfile.soundRawCacheBytes, host.sounds.maxCacheBytes)
    }

    @Test
    fun `applyRuntimeDeviceTierReclassification propagates caps to all four app-private stores and AssetCacheManager accounts for them`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("live_tier_stores_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        val previousFilamatCap = MobileMaterialCompiler.maxCacheBytes
        val filamatDir = java.io.File(app.noBackupFilesDir, "filamat_cache")
        val testShader = java.io.File(
            filamatDir,
            "tier_test_opengl_v${MobileMaterialCompiler.FILAMENT_VERSION}_abcd.filamat",
        )
        val accountScope = prefs.canonicalAccountScope(Grid.AGNI.key, "Store Tier Resident")
        val outfitId = UUID.randomUUID()
        val host = ViewerHost(app, prefs)
        try {
            assertEquals(DeviceTierDefaults.DEFAULT_CHAT_LOG_MAX_BYTES, host.chatLogStore.maxLogBytes)
            assertEquals(DeviceTierDefaults.DEFAULT_CHAT_LOG_GLOBAL_MAX_BYTES, host.chatLogStore.maxGlobalLogBytes)
            assertEquals(DeviceTierDefaults.DEFAULT_OUTFIT_LOOKBOOK_MAX_BYTES, host.outfitLookbookStore.maxTotalBytes)
            assertEquals(
                DeviceTierDefaults.DEFAULT_OUTFIT_LOOKBOOK_MAX_FILES_PER_ACCOUNT,
                host.outfitLookbookStore.maxFilesPerAccount,
            )
            assertEquals(DeviceTierDefaults.DEFAULT_BUG_REPORTS_MAX_BYTES, host.bugReporter.maxReportsDirBytes)
            assertEquals(DeviceTierDefaults.DEFAULT_FILAMAT_CACHE_MAX_BYTES, MobileMaterialCompiler.maxCacheBytes)

            val _ = filamatDir.mkdirs()
            testShader.writeBytes(ByteArray(2_048) { 0x55 })
            assertTrue(host.outfitLookbookStore.saveThumbnailBytes(accountScope, outfitId, ByteArray(1_024) { 0x66 }))
            host.chatLogStore.append(
                accountScope,
                ChatLogRecord(1_700_000_000_000L, "local", "Local", "Alice", "hello store accounting", false),
            )

            val overview = host.caches.overview()
            assertTrue(
                "filamat_cache must be accounted in externalContributorBytes",
                (overview.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_FILAMAT_CACHE] ?: 0L) >= 2_048L,
            )
            assertTrue(
                "outfit_lookbook must be accounted in externalContributorBytes",
                (overview.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_OUTFIT_LOOKBOOK] ?: 0L) >= 1_024L,
            )
            assertTrue(
                "bug_reports contributor must be registered in externalContributorBytes",
                AssetCacheManager.CONTRIBUTOR_BUG_REPORTS in overview.externalContributorBytes,
            )
            assertTrue(
                "chat_logs must be accounted in externalContributorBytes",
                (overview.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_CHAT_LOGS] ?: 0L) > 0L,
            )

            host.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)

            assertEquals(DeviceTierDefaults.CONSTRAINED_CHAT_LOG_MAX_BYTES, host.chatLogStore.maxLogBytes)
            assertEquals(DeviceTierDefaults.CONSTRAINED_CHAT_LOG_GLOBAL_MAX_BYTES, host.chatLogStore.maxGlobalLogBytes)
            assertEquals(DeviceTierDefaults.CONSTRAINED_OUTFIT_LOOKBOOK_MAX_BYTES, host.outfitLookbookStore.maxTotalBytes)
            assertEquals(
                DeviceTierDefaults.CONSTRAINED_OUTFIT_LOOKBOOK_MAX_FILES_PER_ACCOUNT,
                host.outfitLookbookStore.maxFilesPerAccount,
            )
            assertEquals(DeviceTierDefaults.CONSTRAINED_BUG_REPORTS_MAX_BYTES, host.bugReporter.maxReportsDirBytes)
            assertEquals(DeviceTierDefaults.CONSTRAINED_FILAMAT_CACHE_MAX_BYTES, MobileMaterialCompiler.maxCacheBytes)
        } finally {
            val _ = testShader.delete()
            val _ = host.outfitLookbookStore.clearAccount(accountScope)
            host.chatLogStore.clear(accountScope)
            MobileMaterialCompiler.updateMaxCacheBytes(previousFilamatCap)
        }
    }

    @Test
    fun `applyRuntimeDeviceTierReclassification propagates AppSearch caps disables unset indexing and preserves explicit overrides`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()

        // Case 1: Unset KEY_SYSTEM_SEARCH_INDEXING_ENABLED turns off on CONSTRAINED, clearing and closing the session.
        val spUnset = app.getSharedPreferences("live_tier_appsearch_unset_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        spUnset.edit().clear().commit()
        val prefsUnset = Prefs(spUnset, DeviceTierDefaults.STANDARD)
        val hostUnset = ViewerHost(app, prefsUnset)
        val backendUnset = CountingAppSearchBackend()
        hostUnset.appSearchIndexManager = AppSearchIndexManager(
            context = null,
            ioDispatcher = Dispatchers.IO,
            backendFactory = { backendUnset },
            initialMaxLandmarks = prefsUnset.deviceTierDefaults.appSearchMaxLandmarks,
            initialMaxFriends = prefsUnset.deviceTierDefaults.appSearchMaxFriends,
        )
        assertEquals(AppSearchStorageKind.PLATFORM, hostUnset.appSearchIndexManager.initialize())
        assertTrue(hostUnset.systemSearchIndexingEnabled.value)

        hostUnset.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)

        assertFalse(hostUnset.systemSearchIndexingEnabled.value)
        assertFalse(prefsUnset.hasPersistedKey(Prefs.KEY_SYSTEM_SEARCH_INDEXING_ENABLED))
        assertEquals(DeviceTierDefaults.CONSTRAINED_APPSEARCH_MAX_LANDMARKS, hostUnset.appSearchIndexManager.maxLandmarks)
        assertEquals(DeviceTierDefaults.CONSTRAINED_APPSEARCH_MAX_FRIENDS, hostUnset.appSearchIndexManager.maxFriends)
        awaitCondition(backendUnset) { backendUnset.removeAllCalls.get() == 1 && backendUnset.closeCalls.get() == 1 }

        // Case 2: Explicitly persisted KEY_SYSTEM_SEARCH_INDEXING_ENABLED = true is preserved on downgrade.
        val spPersisted = app.getSharedPreferences("live_tier_appsearch_persisted_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        spPersisted.edit().clear().commit()
        val prefsPersisted = Prefs(spPersisted, DeviceTierDefaults.STANDARD)
        prefsPersisted.systemSearchIndexingEnabled = true
        assertTrue(prefsPersisted.hasPersistedKey(Prefs.KEY_SYSTEM_SEARCH_INDEXING_ENABLED))
        val hostPersisted = ViewerHost(app, prefsPersisted)
        val backendPersisted = CountingAppSearchBackend()
        hostPersisted.appSearchIndexManager = AppSearchIndexManager(
            context = null,
            ioDispatcher = Dispatchers.IO,
            backendFactory = { backendPersisted },
            initialMaxLandmarks = prefsPersisted.deviceTierDefaults.appSearchMaxLandmarks,
            initialMaxFriends = prefsPersisted.deviceTierDefaults.appSearchMaxFriends,
        )
        assertEquals(AppSearchStorageKind.PLATFORM, hostPersisted.appSearchIndexManager.initialize())

        hostPersisted.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)

        assertTrue(hostPersisted.systemSearchIndexingEnabled.value)
        assertTrue(prefsPersisted.systemSearchIndexingEnabled)
        assertEquals(DeviceTierDefaults.CONSTRAINED_APPSEARCH_MAX_LANDMARKS, hostPersisted.appSearchIndexManager.maxLandmarks)
        assertEquals(DeviceTierDefaults.CONSTRAINED_APPSEARCH_MAX_FRIENDS, hostPersisted.appSearchIndexManager.maxFriends)
        delay(50L)
        assertEquals(0, backendPersisted.removeAllCalls.get())
        assertEquals(0, backendPersisted.closeCalls.get())
    }

    @Test
    fun `applyRuntimeDeviceTierReclassification gates native ML Kit chat AI off and scales tracked-thread cap without persisting prefs`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("live_tier_chat_ai_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        val host = ViewerHost(app, prefs)

        assertTrue(host.chatAiModelGovernance.isNativeMlKitAllowed())
        assertEquals(
            DeviceTierDefaults.STANDARD_CHAT_AI_MAX_TRACKED_THREADS,
            host.chatIntelligenceController.currentMaxTrackedThreads,
        )
        assertTrue(host.chatAiDigestEnabled.value)
        assertTrue(host.chatAiSmartReplyEnabled.value)

        host.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)

        assertFalse(host.chatAiModelGovernance.isNativeMlKitAllowed())
        assertFalse(host.chatAiModelGovernance.canDownloadModel(allowMeteredOverride = true))
        assertEquals(
            DeviceTierDefaults.CONSTRAINED_CHAT_AI_MAX_TRACKED_THREADS,
            host.chatIntelligenceController.currentMaxTrackedThreads,
        )
        assertTrue(host.chatAiDigestEnabled.value)
        assertTrue(host.chatAiSmartReplyEnabled.value)
        assertFalse(prefs.hasPersistedKey(Prefs.KEY_CHAT_AI_DIGEST_ENABLED))
        assertFalse(prefs.hasPersistedKey(Prefs.KEY_CHAT_AI_SMART_REPLY_ENABLED))
    }

    @Test
    fun `trimMemory aggressive and setSystemSearchIndexingEnabled false close AppSearch session and AssetCacheManager tracks legacy dir`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("live_tier_appsearch_trim_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        val host = ViewerHost(app, prefs)
        val backend = CountingAppSearchBackend()
        host.appSearchIndexManager = AppSearchIndexManager(
            context = null,
            ioDispatcher = Dispatchers.IO,
            backendFactory = { backend },
        )

        // 1. Aggressive trimMemory closes the open AppSearch session.
        assertEquals(AppSearchStorageKind.PLATFORM, host.appSearchIndexManager.initialize())
        host.trimMemory(MemoryTrimTier.AGGRESSIVE)
        awaitCondition(backend) { backend.closeCalls.get() == 1 }
        assertEquals(AppSearchStorageKind.UNAVAILABLE, host.appSearchIndexManager.activeStorageKind)

        // 2. setSystemSearchIndexingEnabled(false) clears and closes the session.
        assertEquals(AppSearchStorageKind.PLATFORM, host.appSearchIndexManager.initialize())
        host.setSystemSearchIndexingEnabled(false)
        awaitCondition(backend) { backend.removeAllCalls.get() == 1 && backend.closeCalls.get() == 2 }

        // 3. AssetCacheManager accounts for and reclaims legacy filesDir/appsearch bytes.
        val legacyDir = AppSearchIndexManager.legacyLocalStorageDirectory(app)
        val legacyFile = File(legacyDir, "icing_legacy.bin")
        try {
            val _ = legacyDir.mkdirs()
            legacyFile.writeBytes(ByteArray(4_096) { 0x33 })
            val overview = host.caches.overview()
            assertTrue(
                "appsearch_index contributor must be accounted in externalContributorBytes",
                (overview.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_APPSEARCH_INDEX] ?: 0L) >= 4_096L,
            )
            val purged = AppSearchIndexManager.reclaimLegacyLocalStorageBytes(app, 4_096L)
            assertTrue(purged.bytesFreed >= 4_096L)
            assertEquals(0L, AppSearchIndexManager.legacyLocalStorageBytes(app))
        } finally {
            val _ = legacyDir.deleteRecursively()
        }
    }

    @Test
    fun `scheduleAppSearchFriendsSync debounces rapid presence emissions and skips unchanged capped projections`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("live_tier_appsearch_friends_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        val host = ViewerHost(app, prefs)
        val backend = CountingAppSearchBackend()
        host.appSearchIndexManager = AppSearchIndexManager(
            context = null,
            ioDispatcher = Dispatchers.IO,
            backendFactory = { backend },
            initialMaxLandmarks = 8,
            initialMaxFriends = 2,
        )
        host.appSearchFriendsSyncDebounceMs = 80L

        val alice = UUID.randomUUID()
        val bob = UUID.randomUUID()
        val charlie = UUID.randomUUID()

        // Burst of 3 rapid presence updates within the debounce window should trigger at most 1 write.
        host.scheduleAppSearchFriendsSync(
            accountScope = "agni_alice",
            friends = listOf(
                Friend(id = alice, rightsGiven = 0, rightsHas = 0, name = "Alice", online = false),
                Friend(id = bob, rightsGiven = 0, rightsHas = 0, name = "Bob", online = false),
                Friend(id = charlie, rightsGiven = 0, rightsHas = 0, name = "Charlie", online = false),
            ),
        )
        host.scheduleAppSearchFriendsSync(
            accountScope = "agni_alice",
            friends = listOf(
                Friend(id = alice, rightsGiven = 0, rightsHas = 0, name = "Alice", online = true),
                Friend(id = bob, rightsGiven = 0, rightsHas = 0, name = "Bob", online = false),
                Friend(id = charlie, rightsGiven = 0, rightsHas = 0, name = "Charlie", online = false),
            ),
        )
        host.scheduleAppSearchFriendsSync(
            accountScope = "agni_alice",
            friends = listOf(
                Friend(id = alice, rightsGiven = 0, rightsHas = 0, name = "Alice", online = true),
                Friend(id = bob, rightsGiven = 0, rightsHas = 0, name = "Bob", online = true),
                Friend(id = charlie, rightsGiven = 0, rightsHas = 0, name = "Charlie", online = false),
            ),
        )

        awaitCondition(backend) { backend.putCalls.get() == 1 }
        delay(120L)
        assertEquals("Rapid presence burst must coalesce into a single syncFriends write", 1, backend.putCalls.get())

        // Emitting again with identical capped projection (charlie is beyond cap=2) must skip rewrite.
        host.scheduleAppSearchFriendsSync(
            accountScope = "agni_alice",
            friends = listOf(
                Friend(id = alice, rightsGiven = 0, rightsHas = 0, name = "Alice", online = true),
                Friend(id = bob, rightsGiven = 0, rightsHas = 0, name = "Bob", online = true),
                Friend(id = charlie, rightsGiven = 0, rightsHas = 0, name = "Charlie Renamed", online = false),
            ),
        )
        delay(140L)
        assertEquals("Unchanged capped friend projection must not trigger a rewrite", 1, backend.putCalls.get())
    }

    // Event-driven wait: suspends on the backend's call-count flow instead of
    // wall-clock polling (NoWallClockPollingGuardrailTest). Same 2s bound.
    private suspend fun awaitCondition(
        backend: CountingAppSearchBackend,
        timeoutMs: Long = 2_000L,
        predicate: () -> Boolean,
    ) {
        try {
            withTimeout(timeoutMs) {
                val _ = backend.callCounts.first { predicate() }
            }
        } catch (_: TimeoutCancellationException) {
            assertTrue("Condition was not satisfied within ${timeoutMs}ms", predicate())
        }
    }

    private class CountingAppSearchBackend : AppSearchSessionBackend {
        override val storageKind: AppSearchStorageKind = AppSearchStorageKind.PLATFORM
        val putCalls = AtomicInteger(0)
        val removeAllCalls = AtomicInteger(0)
        val closeCalls = AtomicInteger(0)

        /** Bumped after every counted call so tests can await conditions event-driven. */
        val callCounts = MutableStateFlow(0)

        override suspend fun putDocuments(documents: List<Any>) {
            val _ = putCalls.incrementAndGet()
            callCounts.update { it + 1 }
        }

        override suspend fun removeByIds(namespace: String, ids: Set<String>) = Unit

        override suspend fun removeByNamespaces(namespaces: List<String>) = Unit

        override suspend fun removeAll() {
            val _ = removeAllCalls.incrementAndGet()
            callCounts.update { it + 1 }
        }

        override suspend fun queryDocumentIds(namespace: String): Set<String> = emptySet()

        override suspend fun search(
            query: String,
            namespaces: List<String>,
            limit: Int,
        ): List<androidx.appsearch.app.GenericDocument> = emptyList()

        override fun close() {
            val _ = closeCalls.incrementAndGet()
            callCounts.update { it + 1 }
        }
    }

    @Test
    fun `PendingDeviceTierSignal coalesces updates and ActiveRenderEngineRegistry dispatches updateDeviceTier`() {
        val signal = PendingDeviceTierSignal()
        assertFalse(signal.isPending)
        assertNull(signal.consume())

        signal.request(DeviceTier.STANDARD)
        signal.request(DeviceTier.CONSTRAINED)
        assertTrue(signal.isPending)
        assertEquals(DeviceTier.CONSTRAINED, signal.consume())
        assertFalse(signal.isPending)
        assertNull(signal.consume())

        val registry = ActiveRenderEngineRegistry()
        assertFalse(registry.dispatchUpdateDeviceTier(DeviceTier.CONSTRAINED))

        val engine = TierTrackingRenderEngine()
        registry.register(engine)
        assertTrue(registry.dispatchUpdateDeviceTier(DeviceTier.CONSTRAINED))
        assertEquals(listOf(DeviceTier.CONSTRAINED), engine.tierUpdates)

        registry.unregister(engine)
        assertFalse(registry.dispatchUpdateDeviceTier(DeviceTier.STANDARD))
    }

    @Test
    fun `awaitSharedRenderBackendProbe awaits completing probe job and falls back cleanly on bounded timeout`() = runBlocking {
        // 1. Completing job: awaits until finished and reuses the updated RenderBackendStatus.
        val statusFlow = MutableStateFlow(
            RenderBackendStatus(
                detectedGlesMajor = 3,
                detectedGlesMinor = 0,
                vulkanCapability = VulkanCapabilityInfo(gpuRenderer = ""),
            ),
        )
        val probeJob = launch(Dispatchers.Default) {
            delay(20L)
            statusFlow.value = RenderBackendStatus(
                detectedGlesMajor = 3,
                detectedGlesMinor = 2,
                vulkanCapability = VulkanCapabilityInfo(
                    supported = true,
                    major = 1,
                    minor = 3,
                    gpuRenderer = "PowerVR Rogue GE8320",
                ),
            )
        }
        val (major, minor, capability) = awaitSharedRenderBackendProbe(
            probeJob = probeJob,
            statusProvider = { statusFlow.value },
            timeoutMs = 500L,
        )
        assertEquals(3, major)
        assertEquals(2, minor)
        assertEquals("PowerVR Rogue GE8320", capability.gpuRenderer)

        // 2. Stalled job: returns after bounded timeout with existing non-blocking status.
        val gate = CompletableDeferred<Unit>()
        val stalledJob = launch(Dispatchers.Default) {
            gate.await()
        }
        val fallbackStatus = RenderBackendStatus(
            detectedGlesMajor = 3,
            detectedGlesMinor = 1,
            vulkanCapability = VulkanCapabilityInfo(supported = false, gpuRenderer = ""),
        )
        try {
            val (fbMajor, fbMinor, fbCap) = awaitSharedRenderBackendProbe(
                probeJob = stalledJob,
                statusProvider = { fallbackStatus },
                timeoutMs = 30L,
            )
            assertEquals(3, fbMajor)
            assertEquals(1, fbMinor)
            assertEquals("", fbCap.gpuRenderer)
            assertTrue("Stalled job should still be active after bounded timeout", stalledJob.isActive)
        } finally {
            gate.complete(Unit)
            stalledJob.cancel()
        }
    }

    private class TierTrackingRenderEngine(
        backend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
    ) : FakeWorldRenderEngine(backend) {
        val flushCalls = CopyOnWriteArrayList<Pair<Boolean, Boolean>>()
        val tierUpdates = CopyOnWriteArrayList<DeviceTier>()

        override fun updateDeviceTier(tier: DeviceTier) {
            tierUpdates.add(tier)
        }

        override fun invalidateGpuCaches(
            flushTextures: Boolean,
            flushGeometry: Boolean,
            flushMedia: Boolean,
        ) {
            flushCalls.add(flushTextures to flushGeometry)
        }
    }
}
