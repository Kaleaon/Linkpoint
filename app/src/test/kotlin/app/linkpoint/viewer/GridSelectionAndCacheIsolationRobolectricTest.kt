package app.linkpoint.viewer

import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.mcp.AutomationRule
import app.linkpoint.core.mcp.AutomationTriggerType
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineIcon
import app.linkpoint.core.mcp.QuickRoutineStep
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.tools.Contact
import app.linkpoint.viewer.data.FakeWebViewProfileBackend
import app.linkpoint.viewer.data.NotecardDraft
import app.linkpoint.viewer.data.NotecardDraftKey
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.net.InetSocketAddress
import java.util.UUID

/**
 * Behavioral Robolectric tests verifying centralized active grid selection, preference reload,
 * and disk/streaming/WebView cache isolation across:
 * - Settings backup restore, category reset, and rollback while disconnected
 * - Active Linden session and local world session cache preservation until disconnect
 * - [ViewerHost.switchToSavedAccount] across grids when auto-login is skipped
 * - [ViewerHost.selectActiveGrid], [ViewerHost.addCustomGrid], and disconnected SLURL routing
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
class GridSelectionAndCacheIsolationRobolectricTest {

    private fun awaitGridCacheIdleBlocking(host: ViewerHost) {
        val done = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.awaitGridCacheIdle()
            done.complete(Unit)
        }
        runBlocking { withTimeout(10_000L) { done.await() } }
    }

    private fun awaitActiveGridCacheKey(host: ViewerHost, expectedKey: String) {
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.activeGridCacheKey.first { it == expectedKey }
            }
        }
        awaitGridCacheIdleBlocking(host)
    }

    private fun setRetainedGrid(host: ViewerHost, grid: Grid?) {
        val field = ViewerHost::class.java.getDeclaredField("retainedGrid")
        field.isAccessible = true
        field.set(host, grid)
    }

    private fun seedPerGridPreferences(
        host: ViewerHost,
        grid: Grid,
        residentName: String,
        avatarId: UUID,
        contactId: UUID,
        groupId: UUID,
        ownerId: UUID,
        pinnedOutfitId: UUID,
        maturityRating: String,
        routineId: String,
        ruleId: String,
    ) {
        val scope = GridCacheKey.fromGrid(grid)
        val prefs = host.prefs
        prefs.saveAvatarOverrides(mapOf(avatarId to AvatarRenderOverride.ALWAYS_JELLYDOLL), scope)
        prefs.saveContacts(
            listOf(Contact(id = contactId.toString(), name = "Contact ${grid.key}", savedAt = 1000L, updatedAt = 1000L)),
            scope,
        )
        prefs.saveLastSyncedMaturityRating(maturityRating, scope)
        prefs.saveChatTranslationAutoThreadIds(setOf("im:$contactId"), scope)
        prefs.saveGroupChatMuteRules(
            mapOf(groupId to PersistedGroupSilence.Indefinite),
            scope,
        )
        prefs.saveRlvaTrustedOwners(setOf(ownerId), scope)
        prefs.saveLovenseTrustedOwners(setOf(ownerId), scope)
        val validToolName = BuiltInRoutines.ALL.first().steps.first().toolName
        prefs.saveCustomRoutines(
            listOf(
                QuickRoutine(
                    id = routineId,
                    name = "Routine ${grid.key}",
                    summary = "Summary ${grid.key}",
                    icon = QuickRoutineIcon.AUTO_AWESOME,
                    steps = listOf(QuickRoutineStep(label = "Check", toolName = validToolName)),
                    isBuiltIn = false,
                ),
            ),
            scope,
        )
        prefs.saveAutomationRules(
            listOf(
                AutomationRule(
                    id = ruleId,
                    name = "Rule ${grid.key}",
                    routineId = routineId,
                    triggerType = AutomationTriggerType.REGION_ENTER,
                    gridScope = scope,
                ),
            ),
            scope,
        )
        val accountScope = prefs.canonicalAccountScope(grid.key, residentName)
        val _ = host.outfitLookbookStore.togglePinned(accountScope, pinnedOutfitId)
    }

    @Test
    fun restoreResetAndRollbackGridsNavigationWhileDisconnectedSwitchesCachesAndAllScopedPrefs() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val residentName = "Backup Resident"
            host.prefs.rememberedName = residentName

            val agniAvatar = UUID.randomUUID()
            val agniContact = UUID.randomUUID()
            val agniGroup = UUID.randomUUID()
            val agniOwner = UUID.randomUUID()
            val agniOutfit = UUID.randomUUID()

            val osgridAvatar = UUID.randomUUID()
            val osgridContact = UUID.randomUUID()
            val osgridGroup = UUID.randomUUID()
            val osgridOwner = UUID.randomUUID()
            val osgridOutfit = UUID.randomUUID()

            seedPerGridPreferences(
                host = host,
                grid = Grid.AGNI,
                residentName = residentName,
                avatarId = agniAvatar,
                contactId = agniContact,
                groupId = agniGroup,
                ownerId = agniOwner,
                pinnedOutfitId = agniOutfit,
                maturityRating = "M",
                routineId = "routine_agni",
                ruleId = "rule_agni",
            )
            seedPerGridPreferences(
                host = host,
                grid = Grid.OSGRID,
                residentName = residentName,
                avatarId = osgridAvatar,
                contactId = osgridContact,
                groupId = osgridGroup,
                ownerId = osgridOwner,
                pinnedOutfitId = osgridOutfit,
                maturityRating = "A",
                routineId = "routine_osgrid",
                ruleId = "rule_osgrid",
            )

            // Export a backup whose GRIDS_NAVIGATION points to OSGrid.
            host.selectActiveGrid(Grid.OSGRID.key)
            awaitGridCacheIdleBlocking(host)
            val osgridBackupJson = host.exportSettingsBackupJson(
                categories = setOf(SettingsCategory.GRIDS_NAVIGATION),
            )
            val parsed = SettingsBackupCodec.decode(osgridBackupJson)
            assertTrue("Expected valid backup parse, got $parsed", parsed is SettingsBackupParseResult.Success)
            val osgridBackup = (parsed as SettingsBackupParseResult.Success).document

            // Switch back to Agni before testing restore -> OSGrid.
            host.selectActiveGrid(Grid.AGNI.key)
            awaitGridCacheIdleBlocking(host)
            val agniCacheKey = GridCacheKey.fromGrid(Grid.AGNI)
            val osgridCacheKey = GridCacheKey.fromGrid(Grid.OSGRID)
            assertEquals(agniCacheKey, host.caches.activeGridKey())

            // 1) Restore GRIDS_NAVIGATION -> OSGrid
            val _ = host.importSettingsBackup(osgridBackup, setOf(SettingsCategory.GRIDS_NAVIGATION))
            awaitGridCacheIdleBlocking(host)

            assertEquals(Grid.OSGRID, host.activeGrid.value)
            assertEquals(osgridCacheKey, host.prefs.activeGridCacheKey)
            assertEquals(osgridCacheKey, host.activeGridCacheKey.value)
            assertEquals(osgridCacheKey, host.caches.activeGridKey())
            assertEquals(
                host.caches.rootDirectory().absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )
            assertEquals(mapOf(osgridAvatar to AvatarRenderOverride.ALWAYS_JELLYDOLL), host.avatarOverrides.value)
            assertEquals(
                listOf(Contact(id = osgridContact.toString(), name = "Contact osgrid", savedAt = 1000L, updatedAt = 1000L)),
                host.contacts.value,
            )
            assertEquals("A", host.lastSyncedMaturityRating.value)
            assertEquals(setOf("im:$osgridContact"), host.chatTranslationAutoThreadIds.value)
            assertEquals(PersistedGroupSilence.Indefinite, host.groupChatSilence.value.persisted[osgridGroup])
            assertEquals(setOf(osgridOwner), host.rlvaTrustedOwners.value)
            assertEquals(setOf(osgridOwner), host.lovenseConfig.value.trustedOwners)
            assertEquals(setOf(osgridOutfit), host.pinnedOutfitIds.value)
            assertEquals(listOf("routine_osgrid"), host.customRoutinesState.value.map { it.id })
            assertEquals(listOf("rule_osgrid"), host.automationRulesState.value.map { it.id })

            // 2) Reset GRIDS_NAVIGATION -> defaults back to Agni
            val resetRollback = host.resetSettingsCategories(setOf(SettingsCategory.GRIDS_NAVIGATION))
            awaitGridCacheIdleBlocking(host)

            assertEquals(Grid.AGNI, host.activeGrid.value)
            assertEquals(agniCacheKey, host.prefs.activeGridCacheKey)
            assertEquals(agniCacheKey, host.activeGridCacheKey.value)
            assertEquals(agniCacheKey, host.caches.activeGridKey())
            assertEquals(
                host.caches.rootDirectory().absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )
            assertEquals(mapOf(agniAvatar to AvatarRenderOverride.ALWAYS_JELLYDOLL), host.avatarOverrides.value)
            assertEquals(
                listOf(Contact(id = agniContact.toString(), name = "Contact agni", savedAt = 1000L, updatedAt = 1000L)),
                host.contacts.value,
            )
            assertEquals("", host.lastSyncedMaturityRating.value)
            assertEquals(setOf("im:$agniContact"), host.chatTranslationAutoThreadIds.value)
            assertEquals(PersistedGroupSilence.Indefinite, host.groupChatSilence.value.persisted[agniGroup])
            assertEquals(setOf(agniOwner), host.rlvaTrustedOwners.value)
            assertEquals(setOf(agniOwner), host.lovenseConfig.value.trustedOwners)
            assertEquals(emptySet<UUID>(), host.pinnedOutfitIds.value)
            assertEquals(listOf("routine_agni"), host.customRoutinesState.value.map { it.id })
            assertEquals(listOf("rule_agni"), host.automationRulesState.value.map { it.id })

            // 3) Rollback reset -> back to OSGrid
            host.restoreSettingsRollback(resetRollback)
            awaitGridCacheIdleBlocking(host)

            assertEquals(Grid.OSGRID, host.activeGrid.value)
            assertEquals(osgridCacheKey, host.prefs.activeGridCacheKey)
            assertEquals(osgridCacheKey, host.activeGridCacheKey.value)
            assertEquals(osgridCacheKey, host.caches.activeGridKey())
            assertEquals(
                host.caches.rootDirectory().absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )
            assertEquals(mapOf(osgridAvatar to AvatarRenderOverride.ALWAYS_JELLYDOLL), host.avatarOverrides.value)
            assertEquals("A", host.lastSyncedMaturityRating.value)
            assertEquals(setOf(osgridOutfit), host.pinnedOutfitIds.value)
            assertEquals(listOf("routine_osgrid"), host.customRoutinesState.value.map { it.id })
            assertEquals(listOf("rule_osgrid"), host.automationRulesState.value.map { it.id })
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @Test
    fun restoringGridsNavigationWhileConnectedPreservesSessionCacheUntilDisconnect() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
            val kitelyKey = GridCacheKey.fromGrid(Grid.KITELY)

            // Prepare backup targeting Kitely.
            host.selectActiveGrid(Grid.KITELY.key)
            awaitGridCacheIdleBlocking(host)
            val kitelyBackupJson = host.exportSettingsBackupJson(setOf(SettingsCategory.GRIDS_NAVIGATION))
            val kitelyBackup = (SettingsBackupCodec.decode(kitelyBackupJson) as SettingsBackupParseResult.Success).document

            // Establish an active Linden session pinned to OSGrid.
            host.selectActiveGrid(Grid.OSGRID.key)
            awaitGridCacheIdleBlocking(host)
            assertEquals(osgridKey, host.caches.activeGridKey())
            val osgridCacheRoot = host.caches.rootDirectory().absolutePath
            setRetainedGrid(host, Grid.OSGRID)
            host.loginUi.value = LoginUi.Working

            // Restore Kitely settings while connected: stored gridKey changes, but active session cache stays on OSGrid.
            val _ = host.importSettingsBackup(kitelyBackup, setOf(SettingsCategory.GRIDS_NAVIGATION))
            awaitGridCacheIdleBlocking(host)

            assertEquals(Grid.KITELY.key, host.prefs.gridKey)
            assertEquals(Grid.OSGRID, host.activeGrid.value)
            assertEquals(osgridKey, host.prefs.activeGridCacheKey)
            assertEquals(osgridKey, host.activeGridCacheKey.value)
            assertEquals(osgridKey, host.caches.activeGridKey())
            assertEquals(osgridCacheRoot, host.streamingCache.currentRootDir().absolutePath)

            // Once the session disconnects via logout(), cache and activeGrid switch to the restored Kitely grid.
            host.logout()
            awaitActiveGridCacheKey(host, kitelyKey)

            assertEquals(Grid.KITELY, host.activeGrid.value)
            assertEquals(kitelyKey, host.prefs.activeGridCacheKey)
            assertEquals(kitelyKey, host.activeGridCacheKey.value)
            assertEquals(kitelyKey, host.caches.activeGridKey())
            assertEquals(
                host.caches.rootDirectory().absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )
            assertNotEquals(osgridCacheRoot, host.streamingCache.currentRootDir().absolutePath)
        } finally {
            setRetainedGrid(host, null)
            host.loginUi.value = LoginUi.Idle
            host.webViewStorage.backend = originalBackend
        }
    }

    @Test
    fun restoringGridsNavigationWhileInLocalWorldPreservesWorldCacheUntilLeaveWorld() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val worldKey = GridCacheKey.fromGrid(Grid.MY_WORLD)
            val kitelyKey = GridCacheKey.fromGrid(Grid.KITELY)

            host.selectActiveGrid(Grid.KITELY.key)
            awaitGridCacheIdleBlocking(host)
            val kitelyBackupJson = host.exportSettingsBackupJson(setOf(SettingsCategory.GRIDS_NAVIGATION))
            val kitelyBackup = (SettingsBackupCodec.decode(kitelyBackupJson) as SettingsBackupParseResult.Success).document

            host.enterWorld(Grid.MY_WORLD, displayName = "Explorer")
            awaitActiveGridCacheKey(host, worldKey)
            assertEquals(worldKey, host.caches.activeGridKey())

            val _ = host.importSettingsBackup(kitelyBackup, setOf(SettingsCategory.GRIDS_NAVIGATION))
            awaitGridCacheIdleBlocking(host)

            assertEquals(Grid.KITELY.key, host.prefs.gridKey)
            assertEquals(Grid.MY_WORLD, host.activeGrid.value)
            assertEquals(worldKey, host.prefs.activeGridCacheKey)
            assertEquals(worldKey, host.caches.activeGridKey())

            host.leaveWorld()
            awaitActiveGridCacheKey(host, kitelyKey)

            assertEquals(Grid.KITELY, host.activeGrid.value)
            assertEquals(kitelyKey, host.prefs.activeGridCacheKey)
            assertEquals(kitelyKey, host.activeGridCacheKey.value)
            assertEquals(kitelyKey, host.caches.activeGridKey())
        } finally {
            host.leaveWorld()
            host.webViewStorage.backend = originalBackend
        }
    }

    @Test
    fun switchToSavedAccountWithoutAutoLoginSwitchesCachesAndGridScopedPreferences() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
            val kitelyKey = GridCacheKey.fromGrid(Grid.KITELY)
            val kitelyContactId = UUID.randomUUID()
            val kitelyAvatarId = UUID.randomUUID()

            host.prefs.saveContacts(
                listOf(Contact(id = kitelyContactId.toString(), name = "Kitely Friend", savedAt = 1000L, updatedAt = 1000L)),
                kitelyKey,
            )
            host.prefs.saveAvatarOverrides(mapOf(kitelyAvatarId to AvatarRenderOverride.ALWAYS_RENDER), kitelyKey)
            host.prefs.saveLastSyncedMaturityRating("A", kitelyKey)

            host.selectActiveGrid(Grid.AGNI.key)
            awaitGridCacheIdleBlocking(host)
            assertEquals(agniKey, host.caches.activeGridKey())

            // No saved password for this alt -> auto-login is skipped, must still switch caches & scoped prefs.
            val profile = SavedAccountProfile(
                gridKey = Grid.KITELY.key,
                gridLabel = Grid.KITELY.label,
                residentName = "NoPass Resident",
                startLocation = "home",
            )
            host.switchToSavedAccount(profile)
            awaitActiveGridCacheKey(host, kitelyKey)

            assertEquals(Grid.KITELY, host.activeGrid.value)
            assertEquals(Grid.KITELY.key, host.prefs.gridKey)
            assertEquals(kitelyKey, host.prefs.activeGridCacheKey)
            assertEquals(kitelyKey, host.activeGridCacheKey.value)
            assertEquals(kitelyKey, host.caches.activeGridKey())
            assertEquals(
                host.caches.rootDirectory().absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )
            assertEquals(
                listOf(Contact(id = kitelyContactId.toString(), name = "Kitely Friend", savedAt = 1000L, updatedAt = 1000L)),
                host.contacts.value,
            )
            assertEquals(mapOf(kitelyAvatarId to AvatarRenderOverride.ALWAYS_RENDER), host.avatarOverrides.value)
            assertEquals("A", host.lastSyncedMaturityRating.value)
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @Test
    fun disconnectedSlurlAddCustomGridAndSelectActiveGridSynchronizeCachesAndPrefs() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/get_grid_info") { exchange ->
            val body = """
                <gridinfo>
                    <gridname>Isolated Test Grid</gridname>
                    <login>http://127.0.0.1:${server.address.port}/</login>
                </gridinfo>
            """.trimIndent().toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            // 1) LoginScreen grid selector path -> selectActiveGrid(ADITI)
            val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
            host.selectActiveGrid(Grid.ADITI.key)
            awaitGridCacheIdleBlocking(host)
            assertEquals(Grid.ADITI, host.activeGrid.value)
            assertEquals(aditiKey, host.prefs.activeGridCacheKey)
            assertEquals(aditiKey, host.activeGridCacheKey.value)
            assertEquals(aditiKey, host.caches.activeGridKey())
            assertEquals(
                host.caches.rootDirectory().absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )

            // 2) Disconnected SLURL routing -> OSGrid
            val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
            val handled = host.uriRouter.route("hop://login.osgrid.org/Plaza/128/128/25")
            assertTrue("SLURL route should be handled", handled)
            awaitGridCacheIdleBlocking(host)
            assertEquals(Grid.OSGRID, host.activeGrid.value)
            assertEquals(osgridKey, host.prefs.activeGridCacheKey)
            assertEquals(osgridKey, host.activeGridCacheKey.value)
            assertEquals(osgridKey, host.caches.activeGridKey())
            assertEquals(
                host.caches.rootDirectory().absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )

            // 3) Adding a custom grid -> switches caches to the custom grid
            val added = runBlocking {
                withTimeout(10_000L) {
                    host.addCustomGrid("http://127.0.0.1:${server.address.port}/", customLabel = "Isolated Test Grid")
                }
            }
            awaitGridCacheIdleBlocking(host)
            val customKey = GridCacheKey.fromGrid(added)
            assertEquals(added, host.activeGrid.value)
            assertEquals(customKey, host.prefs.activeGridCacheKey)
            assertEquals(customKey, host.activeGridCacheKey.value)
            assertEquals(customKey, host.caches.activeGridKey())
            assertEquals(
                host.caches.rootDirectory().absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )

            // Clean up custom grid
            host.deleteCustomGrid(added.key)
            awaitGridCacheIdleBlocking(host)
        } finally {
            server.stop(0)
            host.webViewStorage.backend = originalBackend
        }
    }

    @Test
    fun deleteCustomGridPurgesNotecardDraftsAndOverviewAccountsForDraftBytes() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = FakeWebViewProfileBackend()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/get_grid_info") { exchange ->
            val body = "<gridinfo><gridname>Draft Test Grid</gridname><login>http://127.0.0.1:${server.address.port}/login</login></gridinfo>"
                .toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val added = runBlocking {
                withTimeout(10_000L) {
                    host.addCustomGrid("http://127.0.0.1:${server.address.port}/", customLabel = "Draft Test Grid")
                }
            }
            awaitGridCacheIdleBlocking(host)
            val customGridKey = GridCacheKey.fromGrid(added)
            val customScope = host.prefs.canonicalAccountScope(added.key, "Alice Resident")
            val agniScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
            val draftKey = NotecardDraftKey.Edit(UUID.randomUUID())
            val customDraft = NotecardDraft(draftKey, "Custom Note", "custom grid draft body", 100L)
            val agniDraft = NotecardDraft(draftKey, "Agni Note", "agni draft body", 200L)

            assertTrue(host.notecardDraftStore.save(customScope, draftKey, customDraft))
            assertTrue(host.notecardDraftStore.save(agniScope, draftKey, agniDraft))

            val overviewBefore = host.caches.overview()
            val expectedPerGrid = host.notecardDraftStore.perGridBytesOnDisk()
            val customBytes = expectedPerGrid[customGridKey] ?: 0L
            val agniBytes = expectedPerGrid[GridCacheKey.fromGrid(Grid.AGNI)] ?: 0L
            assertTrue("Custom grid draft bytes should be positive", customBytes > 0L)
            assertTrue("Agni draft bytes should be positive", agniBytes > 0L)
            assertEquals(
                customBytes + agniBytes,
                overviewBefore.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_NOTECARD_DRAFTS],
            )
            assertTrue(
                "Active custom grid total must include notecard draft bytes",
                overviewBefore.activeGridBytesUsed >= customBytes,
            )

            // Deleting the custom grid purges all notecard drafts under that grid and preserves Agni drafts.
            host.deleteCustomGrid(added.key)
            awaitGridCacheIdleBlocking(host)

            assertFalse(host.notecardDraftStore.exists(customScope, draftKey))
            assertEquals(agniDraft, host.notecardDraftStore.load(agniScope, draftKey))
            assertFalse(
                "Deleted grid must no longer appear in perGridBytesOnDisk",
                host.notecardDraftStore.perGridBytesOnDisk().containsKey(customGridKey),
            )
            val overviewAfter = host.caches.overview()
            assertEquals(
                agniBytes,
                overviewAfter.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_NOTECARD_DRAFTS],
            )
        } finally {
            server.stop(0)
            host.webViewStorage.backend = originalBackend
        }
    }
}
