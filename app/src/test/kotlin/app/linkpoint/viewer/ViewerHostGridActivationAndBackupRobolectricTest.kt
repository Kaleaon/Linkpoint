package app.linkpoint.viewer

import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.mcp.AutomationRule
import app.linkpoint.core.mcp.AutomationTriggerType
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineIcon
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.tools.Contact
import app.linkpoint.viewer.data.PersistedGroupSilence
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupParseResult
import app.linkpoint.viewer.data.SettingsCategory
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
class ViewerHostGridActivationAndBackupRobolectricTest {

    private fun setRetainedGrid(host: ViewerHost, grid: Grid?) {
        val field = ViewerHost::class.java.getDeclaredField("retainedGrid")
        field.isAccessible = true
        field.set(host, grid)
    }

    private fun awaitGridCacheIdleBlocking(host: ViewerHost) {
        val done = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.awaitGridCacheIdle()
            done.complete(Unit)
        }
        runBlocking { withTimeout(10_000L) { done.await() } }
    }

    private fun awaitActiveGridCacheKey(host: ViewerHost, expectedScope: String) {
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.activeGridCacheKey.first { it == expectedScope }
            }
        }
        awaitGridCacheIdleBlocking(host)
    }

    @Test
    fun restoreResetAndRollbackGridsNavigationWhileDisconnectedSwitchesCachesAndPreferences() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val prefs = host.prefs

        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
        val agniAvatar = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val osgridAvatar = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val agniGroup = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val osgridGroup = UUID.fromString("44444444-4444-4444-8444-444444444444")
        val agniOutfit = UUID.fromString("55555555-5555-4555-8555-555555555555")
        val osgridOutfit = UUID.fromString("66666666-6666-4666-8666-666666666666")

        prefs.rememberedName = "Backup Tester"
        host.selectActiveGrid(Grid.AGNI.key)
        awaitGridCacheIdleBlocking(host)

        // Seed distinct AGNI and OSGRID scoped preferences.
        prefs.saveAvatarOverrides(mapOf(agniAvatar to AvatarRenderOverride.ALWAYS_RENDER), agniScope)
        prefs.saveAvatarOverrides(mapOf(osgridAvatar to AvatarRenderOverride.ALWAYS_JELLYDOLL), osgridScope)
        val agniContact = Contact(id = agniAvatar.toString(), name = "Agni Friend", savedAt = 1L, updatedAt = 1L)
        val osgridContact = Contact(id = osgridAvatar.toString(), name = "Osgrid Friend", savedAt = 2L, updatedAt = 2L)
        prefs.saveContacts(listOf(agniContact), agniScope)
        prefs.saveContacts(listOf(osgridContact), osgridScope)
        prefs.saveLastSyncedMaturityRating("M", agniScope)
        prefs.saveLastSyncedMaturityRating("A", osgridScope)
        prefs.saveChatTranslationAutoThreadIds(setOf("im:$agniAvatar"), agniScope)
        prefs.saveChatTranslationAutoThreadIds(setOf("im:$osgridAvatar"), osgridScope)
        prefs.saveGroupChatMuteRules(mapOf(agniGroup to PersistedGroupSilence.Indefinite), agniScope)
        prefs.saveGroupChatMuteRules(mapOf(osgridGroup to PersistedGroupSilence.Indefinite), osgridScope)
        prefs.saveRlvaTrustedOwners(setOf(agniAvatar), agniScope)
        prefs.saveRlvaTrustedOwners(setOf(osgridAvatar), osgridScope)
        prefs.saveLovenseTrustedOwners(setOf(agniAvatar), agniScope)
        prefs.saveLovenseTrustedOwners(setOf(osgridAvatar), osgridScope)

        val validSteps = BuiltInRoutines.ALL.first().steps
        val agniRoutine = QuickRoutine(
            id = "custom:agni",
            name = "Agni Routine",
            summary = "Agni summary",
            icon = QuickRoutineIcon.AUTO_AWESOME,
            steps = validSteps,
            isBuiltIn = false,
        )
        val osgridRoutine = QuickRoutine(
            id = "custom:osgrid",
            name = "Osgrid Routine",
            summary = "Osgrid summary",
            icon = QuickRoutineIcon.AUTO_AWESOME,
            steps = validSteps,
            isBuiltIn = false,
        )
        prefs.saveCustomRoutines(listOf(agniRoutine), agniScope)
        prefs.saveCustomRoutines(listOf(osgridRoutine), osgridScope)

        val agniRule = AutomationRule(
            id = "rule:agni",
            name = "Agni Rule",
            routineId = agniRoutine.id,
            triggerType = AutomationTriggerType.REGION_ENTER,
            matchValue = "Ahern",
            enabled = true,
            gridScope = agniScope,
        )
        val osgridRule = AutomationRule(
            id = "rule:osgrid",
            name = "Osgrid Rule",
            routineId = osgridRoutine.id,
            triggerType = AutomationTriggerType.REGION_ENTER,
            matchValue = "Plaza",
            enabled = true,
            gridScope = osgridScope,
        )
        prefs.saveAutomationRules(listOf(agniRule), agniScope)
        prefs.saveAutomationRules(listOf(osgridRule), osgridScope)

        val agniDefaultAccountKey = prefs.canonicalAccountScope(Grid.AGNI.key, "resident")
        val osgridAccountKey = prefs.canonicalAccountScope(Grid.OSGRID.key, "Backup Tester")
        val _ = host.outfitLookbookStore.togglePinned(agniDefaultAccountKey, agniOutfit)
        val _ = host.outfitLookbookStore.togglePinned(osgridAccountKey, osgridOutfit)

        // Export a backup targeting OSGRID.
        prefs.gridKey = Grid.OSGRID.key
        val backupJson = host.exportSettingsBackupJson(setOf(SettingsCategory.GRIDS_NAVIGATION))
        val parsed = SettingsBackupCodec.decode(backupJson)
        assertTrue("Expected valid backup JSON", parsed is SettingsBackupParseResult.Success)
        val backupDoc = (parsed as SettingsBackupParseResult.Success).document

        // Return to AGNI cleanly before importing.
        host.selectActiveGrid(Grid.AGNI.key)
        awaitGridCacheIdleBlocking(host)
        val agniRootDir = host.caches.rootDirectory()
        assertEquals(agniScope, host.caches.activeGridKey())

        // 1. Restore GRIDS_NAVIGATION -> OSGRID while disconnected.
        val _ = host.importSettingsBackup(backupDoc, setOf(SettingsCategory.GRIDS_NAVIGATION))
        awaitActiveGridCacheKey(host, osgridScope)

        assertEquals(Grid.OSGRID, host.activeGrid.value)
        assertEquals(osgridScope, prefs.activeGridCacheKey)
        assertEquals(osgridScope, host.activeGridCacheKey.value)
        assertEquals(osgridScope, host.caches.activeGridKey())
        assertEquals(host.caches.rootDirectory(), host.streamingCache.currentRootDir())
        assertNotEquals(agniRootDir, host.caches.rootDirectory())
        assertEquals(mapOf(osgridAvatar to AvatarRenderOverride.ALWAYS_JELLYDOLL), host.avatarOverrides.value)
        assertEquals(listOf(osgridContact), host.contacts.value)
        assertEquals("A", host.lastSyncedMaturityRating.value)
        assertEquals(setOf("im:$osgridAvatar"), host.chatTranslationAutoThreadIds.value)
        assertTrue("OSGRID group silence must be loaded", osgridGroup in host.groupChatSilence.value.persisted)
        assertEquals(setOf(osgridAvatar), host.rlvaTrustedOwners.value)
        assertEquals(setOf(osgridAvatar), host.lovenseConfig.value.trustedOwners)
        assertEquals(setOf(osgridOutfit), host.pinnedOutfitIds.value)
        assertEquals(listOf(osgridRoutine), host.customRoutinesState.value)
        assertEquals(listOf(osgridRule), host.automationRulesState.value)

        // 2. Reset GRIDS_NAVIGATION -> AGNI while disconnected.
        val resetRollback = host.resetSettingsCategories(setOf(SettingsCategory.GRIDS_NAVIGATION))
        awaitActiveGridCacheKey(host, agniScope)

        assertEquals(Grid.AGNI, host.activeGrid.value)
        assertEquals(agniScope, prefs.activeGridCacheKey)
        assertEquals(agniScope, host.activeGridCacheKey.value)
        assertEquals(agniScope, host.caches.activeGridKey())
        assertEquals(host.caches.rootDirectory(), host.streamingCache.currentRootDir())
        assertEquals(mapOf(agniAvatar to AvatarRenderOverride.ALWAYS_RENDER), host.avatarOverrides.value)
        assertEquals(listOf(agniContact), host.contacts.value)
        assertEquals(setOf(agniOutfit), host.pinnedOutfitIds.value)
        assertEquals(listOf(agniRoutine), host.customRoutinesState.value)
        assertEquals(listOf(agniRule), host.automationRulesState.value)

        // 3. Roll back the reset -> OSGRID while disconnected.
        host.restoreSettingsRollback(resetRollback)
        awaitActiveGridCacheKey(host, osgridScope)

        assertEquals(Grid.OSGRID, host.activeGrid.value)
        assertEquals(osgridScope, prefs.activeGridCacheKey)
        assertEquals(osgridScope, host.activeGridCacheKey.value)
        assertEquals(osgridScope, host.caches.activeGridKey())
        assertEquals(host.caches.rootDirectory(), host.streamingCache.currentRootDir())
        assertEquals(mapOf(osgridAvatar to AvatarRenderOverride.ALWAYS_JELLYDOLL), host.avatarOverrides.value)
        assertEquals(setOf(osgridOutfit), host.pinnedOutfitIds.value)
        assertEquals(listOf(osgridRoutine), host.customRoutinesState.value)
        assertEquals(listOf(osgridRule), host.automationRulesState.value)
    }

    @Test
    fun restoreGridsNavigationWhileConnectedPreservesSessionCacheUntilDisconnect() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val prefs = host.prefs

        // Export a backup targeting OSGRID.
        prefs.gridKey = Grid.OSGRID.key
        val backupJson = host.exportSettingsBackupJson(setOf(SettingsCategory.GRIDS_NAVIGATION))
        val backupDoc = (SettingsBackupCodec.decode(backupJson) as SettingsBackupParseResult.Success).document

        // Start cleanly on AGNI and simulate an active connected/working Linden session.
        host.selectActiveGrid(Grid.AGNI.key)
        awaitGridCacheIdleBlocking(host)
        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
        val agniRootDir = host.caches.rootDirectory()

        setRetainedGrid(host, Grid.AGNI)
        host.loginUi.value = LoginUi.Working

        // Import OSGRID while connected: active session cache namespace must stay on AGNI.
        val _ = host.importSettingsBackup(backupDoc, setOf(SettingsCategory.GRIDS_NAVIGATION))
        awaitGridCacheIdleBlocking(host)

        assertEquals(Grid.OSGRID.key, prefs.gridKey)
        assertEquals(Grid.AGNI, host.activeGrid.value)
        assertEquals(agniScope, prefs.activeGridCacheKey)
        assertEquals(agniScope, host.activeGridCacheKey.value)
        assertEquals(agniScope, host.caches.activeGridKey())
        assertEquals(agniRootDir, host.streamingCache.currentRootDir())

        // Once disconnected, caches and activeGrid must switch to the restored OSGRID namespace.
        host.logout()
        awaitActiveGridCacheKey(host, osgridScope)

        assertEquals(Grid.OSGRID, host.activeGrid.value)
        assertEquals(osgridScope, prefs.activeGridCacheKey)
        assertEquals(osgridScope, host.activeGridCacheKey.value)
        assertEquals(osgridScope, host.caches.activeGridKey())
        assertEquals(host.caches.rootDirectory(), host.streamingCache.currentRootDir())
    }

    @Test
    fun restoreGridsNavigationWhileInLocalWorldPreservesWorldCacheUntilLeaveWorld() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val prefs = host.prefs

        prefs.gridKey = Grid.KITELY.key
        val backupJson = host.exportSettingsBackupJson(setOf(SettingsCategory.GRIDS_NAVIGATION))
        val backupDoc = (SettingsBackupCodec.decode(backupJson) as SettingsBackupParseResult.Success).document

        val worldScope = GridCacheKey.fromGrid(Grid.MY_WORLD)
        val kitelyScope = GridCacheKey.fromGrid(Grid.KITELY)
        host.enterWorld(Grid.MY_WORLD, displayName = "World Traveller")
        awaitActiveGridCacheKey(host, worldScope)
        assertEquals(worldScope, host.caches.activeGridKey())

        // Restoring GRIDS_NAVIGATION while in a local world must keep the world cache active.
        val _ = host.importSettingsBackup(backupDoc, setOf(SettingsCategory.GRIDS_NAVIGATION))
        awaitGridCacheIdleBlocking(host)

        assertEquals(Grid.MY_WORLD, host.activeGrid.value)
        assertEquals(worldScope, prefs.activeGridCacheKey)
        assertEquals(worldScope, host.caches.activeGridKey())

        // Leaving the local world switches caches to the restored grid.
        host.leaveWorld()
        awaitActiveGridCacheKey(host, kitelyScope)

        assertEquals(Grid.KITELY, host.activeGrid.value)
        assertEquals(kitelyScope, prefs.activeGridCacheKey)
        assertEquals(kitelyScope, host.activeGridCacheKey.value)
        assertEquals(kitelyScope, host.caches.activeGridKey())
    }

    @Test
    fun switchToSavedAccountWithoutAutoLoginSwitchesGridCacheAndPreferences() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val prefs = host.prefs

        val kitelyScope = GridCacheKey.fromGrid(Grid.KITELY)
        val kitelyFriendId = UUID.fromString("77777777-7777-4777-8777-777777777777")
        val kitelyContact = Contact(id = kitelyFriendId.toString(), name = "Kitely Alt Friend", savedAt = 1L, updatedAt = 1L)
        prefs.saveContacts(listOf(kitelyContact), kitelyScope)
        prefs.saveAvatarOverrides(mapOf(kitelyFriendId to AvatarRenderOverride.ALWAYS_RENDER), kitelyScope)

        host.selectActiveGrid(Grid.AGNI.key)
        awaitGridCacheIdleBlocking(host)
        assertEquals(GridCacheKey.fromGrid(Grid.AGNI), host.caches.activeGridKey())

        // Saved alt on KITELY with no saved password and unaccepted ToS (auto-login skipped).
        val altProfile = SavedAccountProfile(
            gridKey = Grid.KITELY.key,
            gridLabel = Grid.KITELY.label,
            residentName = "NoPass Alt",
            startLocation = "home",
        )
        host.switchToSavedAccount(altProfile)
        awaitActiveGridCacheKey(host, kitelyScope)

        assertEquals(Grid.KITELY, host.activeGrid.value)
        assertEquals(kitelyScope, prefs.activeGridCacheKey)
        assertEquals(kitelyScope, host.activeGridCacheKey.value)
        assertEquals(kitelyScope, host.caches.activeGridKey())
        assertEquals(host.caches.rootDirectory(), host.streamingCache.currentRootDir())
        assertEquals(listOf(kitelyContact), host.contacts.value)
        assertEquals(mapOf(kitelyFriendId to AvatarRenderOverride.ALWAYS_RENDER), host.avatarOverrides.value)
    }

    @Test
    fun onDisconnectedTeleportAddCustomGridAndSelectActiveGridSynchronizeCaches() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val prefs = host.prefs

        host.selectActiveGrid(Grid.AGNI.key)
        awaitGridCacheIdleBlocking(host)

        // 1. Disconnected SLURL routing -> OSGRID.
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
        val handled = host.uriRouter.route("hop://login.osgrid.org/Plaza/128/128/25")
        awaitActiveGridCacheKey(host, osgridScope)
        assertTrue("SLURL route must be handled", handled)
        assertEquals(Grid.OSGRID, host.activeGrid.value)
        assertEquals(osgridScope, prefs.activeGridCacheKey)
        assertEquals(osgridScope, host.activeGridCacheKey.value)
        assertEquals(osgridScope, host.caches.activeGridKey())
        assertEquals(host.caches.rootDirectory(), host.streamingCache.currentRootDir())

        // 2. addCustomGrid -> custom grid cache namespace.
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/get_grid_info") { exchange ->
            val body = """
                <gridinfo>
                    <gridname>Isolated Custom Grid</gridname>
                    <login>http://127.0.0.1:${server.address.port}/</login>
                </gridinfo>
            """.trimIndent().toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val added = runBlocking {
                withTimeout(10_000L) {
                    host.addCustomGrid(
                        "http://127.0.0.1:${server.address.port}/",
                        customLabel = "Isolated Custom Grid",
                    )
                }
            }
            val customScope = GridCacheKey.fromGrid(added)
            awaitActiveGridCacheKey(host, customScope)
            assertEquals(added, host.activeGrid.value)
            assertEquals(customScope, prefs.activeGridCacheKey)
            assertEquals(customScope, host.activeGridCacheKey.value)
            assertEquals(customScope, host.caches.activeGridKey())
            assertEquals(host.caches.rootDirectory(), host.streamingCache.currentRootDir())
        } finally {
            server.stop(0)
        }

        // 3. LoginScreen grid selector path (selectActiveGrid) -> KITELY.
        val kitelyScope = GridCacheKey.fromGrid(Grid.KITELY)
        host.selectActiveGrid(Grid.KITELY.key)
        awaitActiveGridCacheKey(host, kitelyScope)
        assertEquals(Grid.KITELY, host.activeGrid.value)
        assertEquals(kitelyScope, prefs.activeGridCacheKey)
        assertEquals(kitelyScope, host.activeGridCacheKey.value)
        assertEquals(kitelyScope, host.caches.activeGridKey())
        assertEquals(host.caches.rootDirectory(), host.streamingCache.currentRootDir())
    }

    private fun awaitCacheOperationNotRunning(host: ViewerHost) {
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.cacheOperationState.first { it !is CacheOperationState.Running }
            }
        }
    }

    @Test
    fun restoreResetAndRollbackAdvancedStorageReconcilesCacheLocationAndDeletesPriorRoot() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val prefs = host.prefs
        val externalBase = requireNotNull(app.externalCacheDir) { "Robolectric test app must expose externalCacheDir" }
        val internalBaseRoot = File(app.cacheDir, "linkpoint_cache")
        val externalBaseRoot = File(externalBase, "linkpoint_cache")

        try {
            // Start cleanly on internal storage.
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            awaitGridCacheIdleBlocking(host)
            assertEquals(internalBaseRoot.absolutePath, host.caches.baseRootDirectory().absolutePath)
            assertFalse(host.cacheOverview.value.externalLocation)

            // Seed files on internal storage to verify cutover and old-root deletion.
            val internalGridRoot = host.caches.rootDirectory()
            val internalTexFile = File(File(internalGridRoot, CacheBucket.TEXTURES.dirName).apply { mkdirs() }, "tex.dat")
            val internalSoundFile = File(File(internalGridRoot, "sound_stage").apply { mkdirs() }, "clip.ogg")
            val internalStreamFile = File(File(internalGridRoot, CacheBucket.STREAMING.dirName).apply { mkdirs() }, "seg.ts")
            internalTexFile.writeBytes("tex-bytes".toByteArray())
            internalSoundFile.writeBytes("ogg-bytes".toByteArray())
            internalStreamFile.writeBytes("stream-bytes".toByteArray())
            assertTrue(internalBaseRoot.exists())

            // Export a backup of ADVANCED_STORAGE targeting external storage.
            prefs.cacheLocationExternal = true
            val externalBackupJson = host.exportSettingsBackupJson(setOf(SettingsCategory.ADVANCED_STORAGE))
            val parsed = SettingsBackupCodec.decode(externalBackupJson)
            assertTrue("Expected valid backup JSON", parsed is SettingsBackupParseResult.Success)
            val externalBackupDoc = (parsed as SettingsBackupParseResult.Success).document
            prefs.cacheLocationExternal = false

            // 1. Import backup -> migrates to external storage and removes prior internal root.
            val _ = host.importSettingsBackup(externalBackupDoc, setOf(SettingsCategory.ADVANCED_STORAGE))
            awaitGridCacheIdleBlocking(host)

            assertTrue(prefs.cacheLocationExternal)
            assertEquals(externalBaseRoot.absolutePath, host.caches.baseRootDirectory().absolutePath)
            assertTrue(host.caches.overview().externalLocation)
            assertTrue(host.cacheOverview.value.externalLocation)
            assertEquals(
                File(host.caches.rootDirectory(), "sound_stage").absolutePath,
                host.soundController.currentCacheDirectory().absolutePath,
            )
            assertEquals(
                host.caches.rootDirectory().absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )
            assertFalse("Prior internal cache root must be deleted after restore migration", internalBaseRoot.exists())

            // Re-importing the same location and storage settings must not trigger an unnecessary streaming cache reset.
            val generationBeforeNoOp = host.streamingCacheGeneration.value
            val _ = host.importSettingsBackup(externalBackupDoc, setOf(SettingsCategory.ADVANCED_STORAGE))
            awaitGridCacheIdleBlocking(host)
            assertEquals(
                "Same-root reload with unchanged streaming settings must not reset streamingCache",
                generationBeforeNoOp,
                host.streamingCacheGeneration.value,
            )

            // Seed a file on external storage before resetting back to defaults (internal).
            val externalTexFile = File(
                File(host.caches.rootDirectory(), CacheBucket.TEXTURES.dirName).apply { mkdirs() },
                "ext-tex.dat",
            )
            externalTexFile.writeBytes("ext-bytes".toByteArray())
            assertTrue(externalBaseRoot.exists())

            // 2. Reset ADVANCED_STORAGE -> migrates back to internal storage and deletes external root.
            val rollback = host.resetSettingsCategories(setOf(SettingsCategory.ADVANCED_STORAGE))
            awaitGridCacheIdleBlocking(host)

            assertFalse(prefs.cacheLocationExternal)
            assertEquals(internalBaseRoot.absolutePath, host.caches.baseRootDirectory().absolutePath)
            assertFalse(host.caches.overview().externalLocation)
            assertFalse(host.cacheOverview.value.externalLocation)
            assertEquals(
                File(host.caches.rootDirectory(), "sound_stage").absolutePath,
                host.soundController.currentCacheDirectory().absolutePath,
            )
            assertEquals(
                host.caches.rootDirectory().absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )
            assertFalse("Prior external cache root must be deleted after reset", externalBaseRoot.exists())

            // 3. Roll back the reset -> migrates back to external storage and deletes internal root.
            host.restoreSettingsRollback(rollback)
            awaitGridCacheIdleBlocking(host)

            assertTrue(prefs.cacheLocationExternal)
            assertEquals(externalBaseRoot.absolutePath, host.caches.baseRootDirectory().absolutePath)
            assertTrue(host.caches.overview().externalLocation)
            assertTrue(host.cacheOverview.value.externalLocation)
            assertEquals(
                File(host.caches.rootDirectory(), "sound_stage").absolutePath,
                host.soundController.currentCacheDirectory().absolutePath,
            )
            assertEquals(
                host.caches.rootDirectory().absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )
            assertFalse("Prior internal cache root must be deleted after rollback", internalBaseRoot.exists())
        } finally {
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            awaitGridCacheIdleBlocking(host)
        }
    }

    @Test
    fun restoreExternalStorageBackupWithoutExternalCacheDirFallsBackToInternalAndAppliesLimits() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val prefs = host.prefs
        val internalBaseRoot = File(app.cacheDir, "linkpoint_cache")
        val originalLimitMb = prefs.cacheTotalLimitMb
        val originalSoundsEnabled = prefs.isCacheBucketEnabled(CacheBucket.SOUNDS)

        try {
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            awaitGridCacheIdleBlocking(host)

            // Export a backup requesting external storage, lower cache limit, and disabled SOUNDS bucket.
            prefs.cacheLocationExternal = true
            prefs.cacheTotalLimitMb = AssetCacheManager.MIN_TOTAL_CACHE_MB
            prefs.setCacheBucketEnabled(CacheBucket.SOUNDS, false)
            val backupJson = host.exportSettingsBackupJson(setOf(SettingsCategory.ADVANCED_STORAGE))
            val backupDoc = (SettingsBackupCodec.decode(backupJson) as SettingsBackupParseResult.Success).document

            // Restore baseline prefs on internal storage.
            prefs.cacheLocationExternal = false
            prefs.cacheTotalLimitMb = AssetCacheManager.MIN_TOTAL_CACHE_MB * 2
            prefs.setCacheBucketEnabled(CacheBucket.SOUNDS, true)
            host.setCacheTotalLimitMb(AssetCacheManager.MIN_TOTAL_CACHE_MB * 2)
            host.setCacheBucketEnabled(CacheBucket.SOUNDS, true)
            awaitGridCacheIdleBlocking(host)

            // Simulate a device with no external cache directory.
            app.simulateNoExternalCacheDir = true
            assertFalse(host.hasExternalCacheDir)

            val _ = host.importSettingsBackup(backupDoc, setOf(SettingsCategory.ADVANCED_STORAGE))
            awaitGridCacheIdleBlocking(host)

            assertFalse("Unavailable external storage must persist cacheLocationExternal = false", prefs.cacheLocationExternal)
            assertEquals(internalBaseRoot.absolutePath, host.caches.baseRootDirectory().absolutePath)
            assertFalse(host.caches.overview().externalLocation)
            assertFalse(host.cacheOverview.value.externalLocation)
            assertEquals(AssetCacheManager.MIN_TOTAL_CACHE_MB, host.cacheTotalLimitMb.value)
            assertEquals(
                AssetCacheManager.MIN_TOTAL_CACHE_MB.toLong() * AssetCacheManager.BYTES_PER_MIB,
                host.caches.totalLimitBytes(),
            )
            assertFalse(host.caches.isBucketEnabled(CacheBucket.SOUNDS))
        } finally {
            app.simulateNoExternalCacheDir = false
            host.setCacheTotalLimitMb(originalLimitMb)
            host.setCacheBucketEnabled(CacheBucket.SOUNDS, originalSoundsEnabled)
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            awaitGridCacheIdleBlocking(host)
        }
    }

    @Test
    fun restoreLowerCacheLimitEnforcesGlobalBudgetBeforeUpdatingCacheOverview() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val prefs = host.prefs
        val originalLimitMb = prefs.cacheTotalLimitMb
        val minLimitMb = AssetCacheManager.MIN_TOTAL_CACHE_MB
        val highLimitMb = minLimitMb * 2

        try {
            host.selectActiveGrid(Grid.AGNI.key)
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            host.setCacheTotalLimitMb(highLimitMb)
            awaitGridCacheIdleBlocking(host)

            // Export a backup lowering cache_total_limit_mb to MIN_TOTAL_CACHE_MB (256 MiB).
            prefs.cacheTotalLimitMb = minLimitMb
            val lowBudgetBackupJson = host.exportSettingsBackupJson(setOf(SettingsCategory.ADVANCED_STORAGE))
            val lowBudgetDoc = (SettingsBackupCodec.decode(lowBudgetBackupJson) as SettingsBackupParseResult.Success).document
            prefs.cacheTotalLimitMb = highLimitMb

            // Seed OSGRID with a sparse file exceeding the 256 MiB restored budget, then switch to AGNI
            // so OSGRID becomes an inactive grid included in allGridsTotalBytesUsed().
            host.selectActiveGrid(Grid.OSGRID.key)
            awaitGridCacheIdleBlocking(host)
            val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
            val inactiveGridDir = host.caches.gridDirectory(osgridScope)
            val oversizedFile = File(File(inactiveGridDir, CacheBucket.TEXTURES.dirName).apply { mkdirs() }, "oversized.dat")
            val oversizedBytes = (minLimitMb + 64L) * AssetCacheManager.BYTES_PER_MIB
            RandomAccessFile(oversizedFile, "rw").use { it.setLength(oversizedBytes) }
            assertNotNull(oversizedFile.takeIf { it.exists() && it.length() == oversizedBytes })

            host.selectActiveGrid(Grid.AGNI.key)
            awaitGridCacheIdleBlocking(host)
            assertTrue(
                "Precondition: total bytes across grids must exceed restored limit",
                host.caches.allGridsTotalBytesUsed() > minLimitMb.toLong() * AssetCacheManager.BYTES_PER_MIB,
            )

            // Import the lower-budget backup: enforceGlobalBudget() must trim overflow before cacheOverview updates.
            val _ = host.importSettingsBackup(lowBudgetDoc, setOf(SettingsCategory.ADVANCED_STORAGE))
            awaitGridCacheIdleBlocking(host)

            val restoredLimitBytes = minLimitMb.toLong() * AssetCacheManager.BYTES_PER_MIB
            assertEquals(restoredLimitBytes, host.caches.totalLimitBytes())
            assertTrue(
                "Total cached bytes (${host.caches.allGridsTotalBytesUsed()}) must be <= restored limit ($restoredLimitBytes)",
                host.caches.allGridsTotalBytesUsed() <= restoredLimitBytes,
            )
            assertTrue(
                "cacheOverview.allGridsBytesUsed (${host.cacheOverview.value.allGridsBytesUsed}) must reflect enforced budget <= $restoredLimitBytes",
                host.cacheOverview.value.allGridsBytesUsed <= restoredLimitBytes,
            )
            assertFalse("Oversized inactive grid file should have been reclaimed", oversizedFile.exists())
        } finally {
            host.setCacheTotalLimitMb(originalLimitMb)
            awaitGridCacheIdleBlocking(host)
        }
    }
}
