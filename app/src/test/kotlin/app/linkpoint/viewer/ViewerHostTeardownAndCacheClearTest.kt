package app.linkpoint.viewer

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.ParsedLandmarkAsset
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.FakeWebViewProfileBackend
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.ui.InventoryClipboardItem
import app.linkpoint.viewer.voice.VoiceCaptionSegment
import app.linkpoint.viewer.voice.VoiceCaptionState
import app.linkpoint.viewer.voice.VoiceLiveCaptionController
import app.linkpoint.viewer.world.CapturedSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ViewerHostTeardownAndCacheClearTest {

    private val createdHosts = mutableListOf<ViewerHost>()

    @After
    fun tearDownHosts() {
        for (host in createdHosts) {
            host.close()
        }
        createdHosts.clear()
    }

    private fun createHost(name: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("teardown_cache_${name}_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        return ViewerHost(app, Prefs(sp, DeviceTierDefaults.STANDARD)).also { createdHosts += it }
    }

    private fun landmarkCache(host: ViewerHost): Any {
        val field = host.session.javaClass.getDeclaredField("landmarkAssetCache")
        field.isAccessible = true
        return checkNotNull(field.get(host.session))
    }

    private fun putLandmarkCacheEntry(cache: Any, assetId: UUID, entry: ParsedLandmarkAsset) {
        val put = cache.javaClass.getDeclaredMethod("put", Any::class.java, Any::class.java)
        put.isAccessible = true
        val _ = put.invoke(cache, assetId, entry)
    }

    private fun getLandmarkCacheEntry(cache: Any, assetId: UUID): Any? {
        val get = cache.javaClass.getDeclaredMethod("get", Any::class.java)
        get.isAccessible = true
        return get.invoke(cache, assetId)
    }

    private fun seedAllSixTransientUiFlows(host: ViewerHost) {
        val peerId = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        val folderId = UUID.randomUUID()
        host.imTarget.value = peerId to "Prior Grid Resident"
        host.lastCapturedSnapshot.value = CapturedSnapshot(
            jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
            width = 64,
            height = 64,
            thumbnailDataUri = "data:image/jpeg;base64,/9j/2Q==",
        )
        host.pendingInventoryReveal.value = PendingInventoryRevealRequest(
            requestId = 1L,
            itemId = itemId,
            fallbackName = "Old Item",
        )
        host.pendingBuildStudioEdit.value = PendingBuildStudioEditRequest(
            requestId = 2L,
            localId = 9001L,
        )
        host.pendingEepEditorSettingsItem.value = InventoryItem(
            id = itemId,
            parentId = folderId,
            name = "Old Sky",
            assetType = 56,
            invType = 25,
            description = "",
            assetId = UUID.randomUUID(),
        )
        host.pendingOpenEepEditor.value = true
        host.focusCameraTarget.value = CameraFocusTarget(fallbackPosition = Vec3(128f, 128f, 30f))
    }

    private fun assertAllSixTransientUiFlowsCleared(host: ViewerHost) {
        assertNull(host.imTarget.value)
        assertNull(host.lastCapturedSnapshot.value)
        assertNull(host.pendingInventoryReveal.value)
        assertNull(host.pendingBuildStudioEdit.value)
        assertNull(host.pendingEepEditorSettingsItem.value)
        assertFalse(host.pendingOpenEepEditor.value)
        assertNull(host.focusCameraTarget.value)
    }

    @Test
    fun logoutResetsAllSixSessionScopedUiFlowsAndClearsDisconnectNotice() {
        val host = createHost("logout_ui_flows")
        seedAllSixTransientUiFlows(host)
        host.lastDisconnectNotice.value = DisconnectNotice(reason = "Timed out", regionName = "Agni")

        host.logout()

        assertAllSixTransientUiFlowsCleared(host)
        assertNull(host.lastDisconnectNotice.value)
    }

    @Test
    fun nonUserInitiatedTransientClearResetsAllSixUiFlowsWhilePreservingDisconnectNotice() {
        val host = createHost("unexpected_disconnect_ui_flows")
        seedAllSixTransientUiFlows(host)
        val notice = DisconnectNotice(reason = "Simulator stopped responding", regionName = "Sandbox")
        host.lastDisconnectNotice.value = notice

        val method = ViewerHost::class.java.getDeclaredMethod("clearSessionTransientState", Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        val _ = method.invoke(host, false)

        assertAllSixTransientUiFlowsCleared(host)
        assertEquals(notice, host.lastDisconnectNotice.value)
    }

    @Test
    fun clearedLastCapturedSnapshotFallsBackSafelyToNullForBugReportAndOutfitCapture() = runBlocking(Dispatchers.IO) {
        val host = createHost("snapshot_null_fallback")
        seedAllSixTransientUiFlows(host)
        host.activeWorldCaptureHook = null

        host.logout()

        assertNull(host.lastCapturedSnapshot.value)
        val bugBundle = host.captureFullSceneForBugReport(includeScene = false, includeSnapshot = true)
        assertNull(bugBundle.snapshot)
        assertNull(host.captureOutfitCandidateBitmap())
    }

    @Test
    fun clearInMemoryAssetCachesClearsLandmarkAssetCache() {
        val host = createHost("clear_in_memory_caches")
        val assetId = UUID.randomUUID()
        val cache = landmarkCache(host)
        putLandmarkCacheEntry(
            cache,
            assetId,
            ParsedLandmarkAsset(
                regionId = UUID.randomUUID(),
                localX = 128,
                localY = 128,
                localZ = 25,
                regionHandle = 42L,
            ),
        )
        assertNotNull(getLandmarkCacheEntry(cache, assetId))

        val method = ViewerHost::class.java.getDeclaredMethod("clearInMemoryAssetCaches", Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        val _ = method.invoke(host, false)

        assertNull(getLandmarkCacheEntry(cache, assetId))
    }

    @Test
    fun clearCacheBucketMeshesAssetsClearsLandmarkAssetCache() = runBlocking(Dispatchers.IO) {
        val host = createHost("clear_meshes_assets_bucket")
        val assetId = UUID.randomUUID()
        val cache = landmarkCache(host)
        putLandmarkCacheEntry(
            cache,
            assetId,
            ParsedLandmarkAsset(
                regionId = UUID.randomUUID(),
                localX = 100,
                localY = 200,
                localZ = 30,
                regionHandle = 99L,
            ),
        )
        assertNotNull(getLandmarkCacheEntry(cache, assetId))

        host.clearCacheBucket(CacheBucket.MESHES_ASSETS)
        val _ = withTimeout(5_000L) {
            host.cacheOperationState.first { it !is CacheOperationState.Idle && it !is CacheOperationState.Running }
        }

        assertNull(getLandmarkCacheEntry(cache, assetId))
    }

    private fun seedVoiceLiveCaptions(host: ViewerHost) {
        val stateField = VoiceLiveCaptionController::class.java.getDeclaredField("_state")
        stateField.isAccessible = true

        @Suppress("UNCHECKED_CAST")
        val captionStateFlow = stateField.get(host.voiceLiveCaptions) as MutableStateFlow<VoiceCaptionState>
        val enabledField = VoiceLiveCaptionController::class.java.getDeclaredField("enabled")
        enabledField.isAccessible = true
        enabledField.setBoolean(host.voiceLiveCaptions, true)
        val speakerId = UUID.randomUUID()
        captionStateFlow.value = VoiceCaptionState(
            supported = true,
            enabled = true,
            active = false,
            activeSpeakerName = "Prior Grid Speaker",
            segments = listOf(
                VoiceCaptionSegment(
                    id = 1L,
                    speakerId = speakerId,
                    speakerName = "Prior Grid Speaker",
                    text = "Prior session voice transcript",
                    timestampMs = 1_700_000_000_000L,
                    isFinal = true,
                ),
            ),
            partialSegment = VoiceCaptionSegment(
                id = 2L,
                speakerId = speakerId,
                speakerName = "Prior Grid Speaker",
                text = "Partial line",
                timestampMs = 1_700_000_001_000L,
                isFinal = false,
            ),
        )
        assertTrue(host.voiceLiveCaptions.state.value.hasTranscript)
    }

    private fun assertVoiceLiveCaptionsClearedPreservingEnabled(host: ViewerHost) {
        val state = host.voiceLiveCaptions.state.value
        assertTrue("enabled preference must be preserved across reset", state.enabled)
        assertTrue("supported flag must be preserved across reset", state.supported)
        assertFalse(state.active)
        assertNull(state.activeSpeakerName)
        assertTrue("finalized segments must be cleared", state.segments.isEmpty())
        assertNull("partial segment must be cleared", state.partialSegment)
        assertFalse(state.hasTranscript)
    }

    @Test
    fun clearSessionTransientStateAndLogoutClearVoiceLiveCaptionsPreservingEnabled() {
        val host = createHost("voice_captions_transient_and_logout")
        seedVoiceLiveCaptions(host)

        val clearMethod = ViewerHost::class.java.getDeclaredMethod(
            "clearSessionTransientState",
            Boolean::class.javaPrimitiveType,
        )
        clearMethod.isAccessible = true
        val _ = clearMethod.invoke(host, false)
        assertVoiceLiveCaptionsClearedPreservingEnabled(host)

        seedVoiceLiveCaptions(host)
        host.logout()
        assertVoiceLiveCaptionsClearedPreservingEnabled(host)
    }

    @Test
    fun switchToSavedAccountClearsVoiceLiveCaptionsPreservingEnabled() {
        val host = createHost("voice_captions_switch_account")
        seedVoiceLiveCaptions(host)

        host.switchToSavedAccount(
            SavedAccountProfile(
                gridKey = Grid.OSGRID.key,
                gridLabel = Grid.OSGRID.label,
                residentName = "Alt Resident",
                startLocation = "last",
            ),
        )

        assertVoiceLiveCaptionsClearedPreservingEnabled(host)
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun switchActiveGridCacheClearsVoiceLiveCaptionsPreservingEnabled() {
        val host = createHost("voice_captions_grid_switch")
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        try {
            val targetGrid = if (host.caches.activeGridKey() == Grid.OSGRID.key) Grid.ADITI else Grid.OSGRID
            seedVoiceLiveCaptions(host)

            val done = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.switchActiveGridCache(targetGrid)
                done.complete(Unit)
            }
            runBlocking { withTimeout(10_000L) { done.await() } }

            assertVoiceLiveCaptionsClearedPreservingEnabled(host)
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @Test
    fun enterWorldClearsVoiceLiveCaptionsPreservingEnabled() {
        val host = createHost("voice_captions_enter_world")
        seedVoiceLiveCaptions(host)

        host.enterWorld(Grid.MY_WORLD, displayName = "Explorer")

        assertVoiceLiveCaptionsClearedPreservingEnabled(host)
    }

    @Test
    fun cancelLoginClearsVoiceLiveCaptionsPreservingEnabled() {
        val host = createHost("voice_captions_cancel_login")
        seedVoiceLiveCaptions(host)

        host.cancelLogin()

        assertVoiceLiveCaptionsClearedPreservingEnabled(host)
    }

    @Test
    fun nonReconnectingDisconnectClearsVoiceLiveCaptionsPreservingEnabled() {
        val host = createHost("voice_captions_non_reconnecting_disconnect")
        host.setAutoReconnect(false)
        val stateField = host.session.javaClass.getDeclaredField("_state").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val sessionStateFlow = stateField.get(host.session) as MutableStateFlow<ConnectionState>
        sessionStateFlow.value = ConnectionState.CONNECTING
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.bugReporter.breadcrumbRevision.first {
                    host.bugReporter.recentBreadcrumbs().lastOrNull { crumb ->
                        crumb.category == "session"
                    }?.message == "Connection state -> CONNECTING"
                }
            }
        }
        seedVoiceLiveCaptions(host)

        sessionStateFlow.value = ConnectionState.DISCONNECTED
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.voiceLiveCaptions.state.first { it.segments.isEmpty() }
            }
        }

        assertVoiceLiveCaptionsClearedPreservingEnabled(host)
    }

    @Test
    fun autoReconnectDisconnectKeepsFinalizedVoiceLiveCaptionsIntact() {
        val host = createHost("voice_captions_auto_reconnect_keeps_segments")
        host.setAutoReconnect(true)
        val userWantsField = ViewerHost::class.java.getDeclaredField("_userWantsConnected").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val userWantsFlow = userWantsField.get(host) as MutableStateFlow<Boolean>
        userWantsFlow.value = true
        val retainedGridField = ViewerHost::class.java.getDeclaredField("retainedGrid").apply { isAccessible = true }
        retainedGridField.set(host, Grid.AGNI)
        val retainedNameField = ViewerHost::class.java.getDeclaredField("retainedName").apply { isAccessible = true }
        retainedNameField.set(host, "Test Resident")
        val retainedSecretField = ViewerHost::class.java.getDeclaredField("retainedSecret").apply { isAccessible = true }
        retainedSecretField.set(host, "secret")

        val stateField = host.session.javaClass.getDeclaredField("_state").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val sessionStateFlow = stateField.get(host.session) as MutableStateFlow<ConnectionState>
        sessionStateFlow.value = ConnectionState.CONNECTED
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.bugReporter.breadcrumbRevision.first {
                    host.bugReporter.recentBreadcrumbs().lastOrNull { crumb ->
                        crumb.category == "session"
                    }?.message == "Connection state -> CONNECTED"
                }
            }
        }
        seedVoiceLiveCaptions(host)

        sessionStateFlow.value = ConnectionState.DISCONNECTED
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.bugReporter.breadcrumbRevision.first {
                    host.bugReporter.recentBreadcrumbs().lastOrNull { crumb ->
                        crumb.category == "session"
                    }?.message == "Connection state -> DISCONNECTED"
                }
            }
        }

        val state = host.voiceLiveCaptions.state.value
        assertEquals(1, state.segments.size)
        assertEquals("Prior session voice transcript", state.segments.single().text)
        assertTrue(state.enabled)
        host.cancelLogin()
        assertVoiceLiveCaptionsClearedPreservingEnabled(host)
    }

    @Test
    fun repeatedViewerHostCreationAndCloseUnderPausedLooperLeaksZeroAudioThreads() {
        fun countLiveAudioThreads(): Int = Thread.getAllStackTraces().keys.count { thread ->
            thread.isAlive && (thread.name == "BinauralAudioRender" || thread.name == "SoundBackendCallbacks")
        }

        val baseline = countLiveAudioThreads()
        repeat(5) { idx ->
            val host = createHost("audio_thread_leak_$idx")
            assertEquals(
                "Creating ViewerHost #$idx without playing audio must not spawn audio threads",
                baseline,
                countLiveAudioThreads(),
            )
            host.close()
            assertEquals(
                "Closing ViewerHost #$idx must leave zero leaked audio threads",
                baseline,
                countLiveAudioThreads(),
            )
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun clearGridCacheAndClearAllGridCachesDeleteOutfitThumbnailsAndPreserveChatLogs() {
        val host = createHost("clear_grid_lookbook_preserve_chat")
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        try {
            val activeGrid = host.caches.activeGridKey()
            val inactiveGrid = if (activeGrid == Grid.OSGRID.key) Grid.ADITI.key else Grid.OSGRID.key

            val activeAccount = host.prefs.canonicalAccountScope(activeGrid, "Active Tester")
            val inactiveAccount = host.prefs.canonicalAccountScope(inactiveGrid, "Inactive Tester")
            val activeOutfitId = UUID.randomUUID()
            val inactiveOutfitId = UUID.randomUUID()
            val thumbBytes = ByteArray(1024) { 0x33 }

            // Seed asset bucket, outfit thumbnails, and chat logs on both active and inactive grids.
            host.caches.textures.putImmediate("active-tex", ByteArray(2048) { 0x1A })
            assertTrue(host.outfitLookbookStore.saveThumbnailBytes(activeAccount, activeOutfitId, thumbBytes))
            assertTrue(host.outfitLookbookStore.saveThumbnailBytes(inactiveAccount, inactiveOutfitId, thumbBytes))
            host.chatLogStore.append(
                accountKey = activeAccount,
                record = ChatLogRecord(
                    timestampMs = 1_700_000_000_000L,
                    channelKey = "local",
                    channelLabel = "Local Chat",
                    senderName = "Active Tester",
                    outgoing = true,
                    message = "Preserved active grid chat log",
                ),
            )
            host.chatLogStore.append(
                accountKey = inactiveAccount,
                record = ChatLogRecord(
                    timestampMs = 1_700_000_001_000L,
                    channelKey = "local",
                    channelLabel = "Local Chat",
                    senderName = "Inactive Tester",
                    outgoing = true,
                    message = "Preserved inactive grid chat log",
                ),
            )

            val before = host.caches.overview()
            assertTrue(before.activeGridReclaimableBytes >= 3072L)
            assertTrue(before.activeGridPreservedBytes > 0L)
            val inactiveBefore = before.gridEntries.first { it.gridKey == inactiveGrid }
            assertEquals(1024L, inactiveBefore.reclaimableBytes)
            assertTrue(inactiveBefore.preservedBytes > 0L)

            // 1. Clear inactive grid -> deletes inactive lookbook thumbnail, preserves inactive chat logs and active grid data.
            host.clearGridCache(inactiveGrid)
            runBlocking {
                withTimeout(10_000L) {
                    val _ = host.cacheOperationState.first {
                        it is CacheOperationState.Succeeded || it is CacheOperationState.Failed
                    }
                }
            }
            assertFalse(host.outfitLookbookStore.hasThumbnail(inactiveAccount, inactiveOutfitId))
            assertTrue(host.outfitLookbookStore.hasThumbnail(activeAccount, activeOutfitId))
            assertTrue(host.chatLogStore.totalBytesOnDisk(inactiveAccount) > 0L)

            val afterInactiveClear = host.caches.overview()
            val inactiveAfter = afterInactiveClear.gridEntries.first { it.gridKey == inactiveGrid }
            assertEquals(0L, inactiveAfter.reclaimableBytes)
            assertTrue(inactiveAfter.preservedBytes > 0L)

            // 2. Clear active grid -> deletes active lookbook thumbnail and buckets, reduces active reclaimable bytes to 0, preserves chat logs.
            host.cacheOperationCoordinator.setStateForTest(CacheOperationState.Idle)
            host.clearAllCaches()
            runBlocking {
                withTimeout(10_000L) {
                    val _ = host.cacheOperationState.first {
                        it is CacheOperationState.Succeeded || it is CacheOperationState.Failed
                    }
                }
            }
            assertFalse(host.outfitLookbookStore.hasThumbnail(activeAccount, activeOutfitId))
            assertTrue(host.chatLogStore.totalBytesOnDisk(activeAccount) > 0L)

            val afterActiveClear = host.caches.overview()
            assertEquals(0L, afterActiveClear.activeGridReclaimableBytes)
            assertTrue(afterActiveClear.activeGridPreservedBytes > 0L)

            // 3. Re-seed both grids and clear all grids -> deletes all lookbook thumbnails while preserving all chat logs.
            assertTrue(host.outfitLookbookStore.saveThumbnailBytes(activeAccount, activeOutfitId, thumbBytes))
            assertTrue(host.outfitLookbookStore.saveThumbnailBytes(inactiveAccount, inactiveOutfitId, thumbBytes))
            host.cacheOperationCoordinator.setStateForTest(CacheOperationState.Idle)
            host.clearAllGridCaches()
            runBlocking {
                withTimeout(10_000L) {
                    val _ = host.cacheOperationState.first {
                        it is CacheOperationState.Succeeded || it is CacheOperationState.Failed
                    }
                }
            }
            assertEquals(0L, host.outfitLookbookStore.totalBytesOnDisk())
            assertTrue(host.chatLogStore.totalBytesOnDisk(activeAccount) > 0L)
            assertTrue(host.chatLogStore.totalBytesOnDisk(inactiveAccount) > 0L)

            val afterAllClear = host.caches.overview()
            assertEquals(0L, afterAllClear.allGridsReclaimableBytes)
            assertTrue(afterAllClear.allGridsPreservedBytes > 0L)
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    private fun seedTransientClipboardsAndTargets(host: ViewerHost) {
        val sampleId = UUID.randomUUID()
        seedAllSixTransientUiFlows(host)
        host.inventoryClipboard.value = listOf(
            InventoryClipboardItem(
                itemId = sampleId,
                assetType = 7,
                invType = 7,
                name = "Grid A Notecard",
                description = "Scoped item",
                canOwnerCopy = true,
                gridCacheKey = host.activeGridCacheKey.value,
                agentId = UUID.randomUUID(),
            ),
        )
        host.buildTransformClipboard.value = BuildTransformClipboard(
            position = Vec3(10f, 20f, 30f),
            size = Vec3(1f, 2f, 3f),
        )
        host.profileTarget.value = sampleId to "Grid A Resident"
    }

    private fun assertTransientClipboardsAndTargetsCleared(host: ViewerHost) {
        assertAllSixTransientUiFlowsCleared(host)
        assertTrue("inventoryClipboard must be cleared", host.inventoryClipboard.value.isEmpty())
        assertEquals(
            "buildTransformClipboard must be cleared",
            BuildTransformClipboard(),
            host.buildTransformClipboard.value,
        )
        assertNull("profileTarget must be cleared", host.profileTarget.value)
    }

    @Test
    fun nonReconnectingDisconnectClearsClipboardsAndTargetsPreservingDisconnectNotice() {
        val host = createHost("disconnect_clears_clipboards_preserving_notice")
        host.setAutoReconnect(false)
        val stateField = host.session.javaClass.getDeclaredField("_state").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val sessionStateFlow = stateField.get(host.session) as MutableStateFlow<ConnectionState>
        sessionStateFlow.value = ConnectionState.CONNECTING
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.bugReporter.breadcrumbRevision.first {
                    host.bugReporter.recentBreadcrumbs().lastOrNull { crumb ->
                        crumb.category == "session"
                    }?.message == "Connection state -> CONNECTING"
                }
            }
        }
        seedTransientClipboardsAndTargets(host)
        val expectedNotice = DisconnectNotice(
            reason = "Simulator stopped responding",
            regionName = "Sandbox",
        )
        host.lastDisconnectNotice.value = expectedNotice

        sessionStateFlow.value = ConnectionState.DISCONNECTED
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.inventoryClipboard.first { it.isEmpty() }
            }
        }

        assertTransientClipboardsAndTargetsCleared(host)
        assertEquals(
            "Unexpected disconnect must preserve lastDisconnectNotice",
            expectedNotice,
            host.lastDisconnectNotice.value,
        )
    }

    @Test
    fun autoReconnectingDisconnectPreservesClipboards() {
        val host = createHost("auto_reconnect_preserves_clipboards")
        host.setAutoReconnect(true)
        val userWantsField = ViewerHost::class.java.getDeclaredField("_userWantsConnected").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val userWantsFlow = userWantsField.get(host) as MutableStateFlow<Boolean>
        userWantsFlow.value = true
        ViewerHost::class.java.getDeclaredField("retainedGrid").apply { isAccessible = true }.set(host, Grid.AGNI)
        ViewerHost::class.java.getDeclaredField("retainedName").apply { isAccessible = true }.set(host, "Test Resident")
        ViewerHost::class.java.getDeclaredField("retainedSecret").apply { isAccessible = true }.set(host, "secret")

        val stateField = host.session.javaClass.getDeclaredField("_state").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val sessionStateFlow = stateField.get(host.session) as MutableStateFlow<ConnectionState>
        sessionStateFlow.value = ConnectionState.CONNECTED
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.bugReporter.breadcrumbRevision.first {
                    host.bugReporter.recentBreadcrumbs().lastOrNull { crumb ->
                        crumb.category == "session"
                    }?.message == "Connection state -> CONNECTED"
                }
            }
        }
        seedTransientClipboardsAndTargets(host)
        val expectedClipboard = host.inventoryClipboard.value
        val expectedBuildClipboard = host.buildTransformClipboard.value

        sessionStateFlow.value = ConnectionState.DISCONNECTED
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.bugReporter.breadcrumbRevision.first {
                    host.bugReporter.recentBreadcrumbs().lastOrNull { crumb ->
                        crumb.category == "session"
                    }?.message == "Connection state -> DISCONNECTED"
                }
            }
        }

        assertEquals(expectedClipboard, host.inventoryClipboard.value)
        assertEquals(expectedBuildClipboard, host.buildTransformClipboard.value)
        host.cancelLogin()
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun switchActiveGridCacheClearsClipboardsAndTargets() {
        val host = createHost("grid_switch_clears_clipboards")
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        try {
            val targetGrid = if (host.caches.activeGridKey() == Grid.OSGRID.key) Grid.ADITI else Grid.OSGRID
            seedTransientClipboardsAndTargets(host)

            val done = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.switchActiveGridCache(targetGrid)
                done.complete(Unit)
            }
            runBlocking { withTimeout(10_000L) { done.await() } }

            assertTransientClipboardsAndTargetsCleared(host)
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @Test
    fun enterWorldClearsClipboardsAndTargets() {
        val host = createHost("enter_world_clears_clipboards")
        seedTransientClipboardsAndTargets(host)

        host.enterWorld(Grid.MY_WORLD, displayName = "Explorer")

        assertTransientClipboardsAndTargetsCleared(host)
    }
}
