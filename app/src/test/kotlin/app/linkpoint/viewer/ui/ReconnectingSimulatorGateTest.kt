package app.linkpoint.viewer.ui

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.model.GridSearchTab
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.PaymentValidationResult
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.ClickAction
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.sim.LocalGridServer
import app.linkpoint.core.voice.VoiceSessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class ReconnectingSimulatorGateTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
            File("../app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun readResFile(relativePath: String): String {
        val candidates = listOf(
            File("src/main/res/$relativePath"),
            File("app/src/main/res/$relativePath"),
            File("../app/src/main/res/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun runConnectedSessionActionSkipsAndReportsWhenSessionIsNotConnected() {
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            assertFalse(session.isConnected())

            val reported = mutableListOf<String>()
            var executed = false
            val msg = "Reconnecting to simulator. Please wait until connected."

            val balanceOk = runConnectedSessionAction(session, msg, reported::add) {
                executed = true
                session.refreshBalance()
            }
            val contentsOk = runConnectedSessionAction(session, msg, reported::add) {
                executed = true
                session.requestTaskInventory(42L)
            }
            val scriptOk = runConnectedSessionAction(session, msg, reported::add) {
                executed = true
                session.setScriptRunning(UUID.randomUUID(), UUID.randomUUID(), false)
            }
            val estateOk = runConnectedSessionAction(session, msg, reported::add) {
                executed = true
                session.reclaimCurrentParcel()
            }

            assertFalse(balanceOk)
            assertFalse(contentsOk)
            assertFalse(scriptOk)
            assertFalse(estateOk)
            assertFalse("Action body must not run while not connected", executed)
            assertEquals(listOf(msg, msg, msg, msg), reported)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun runConnectedSessionActionRunsWhenConnectedAndCatchesDisconnectRaceCondition() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-reconnect-gate-test").toFile()
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).use { server ->
                server.start()
                val grid = Grid("local", "Linkpoint Local", server.endpoint.loginUrl)
                val login = LoginClient.login(http, LoginRequest(grid, "Gate Tester", "local", deviceId = "dev-gate"))
                session.connect(login)
                assertTrue(session.isConnected())

                // Normal connected dispatch succeeds without reporting disconnected status.
                var status: String? = null
                var optimisticRunning = true
                val succeeded = runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = "Disconnected",
                    onDisconnected = { status = it },
                ) {
                    session.refreshBalance()
                }
                assertTrue(succeeded)
                assertNull(status)

                // Race condition: socket drops mid-action and requireConnected() throws IllegalStateException.
                val raceResult = runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = "Reconnecting to simulator. Please wait until connected.",
                    onDisconnected = { status = it },
                ) {
                    throw IllegalStateException("Not connected to Second Life")
                }
                if (raceResult) {
                    optimisticRunning = false
                }
                assertFalse(raceResult)
                assertTrue("Optimistic UI state must not mutate when dispatch fails", optimisticRunning)
                assertEquals("Reconnecting to simulator. Please wait until connected.", status)

                // CancellationException must propagate for structured concurrency.
                var cancellationPropagated = false
                try {
                    val _ = runConnectedSessionAction(session, "Disconnected", { status = it }) {
                        throw CancellationException("Cancelled")
                    }
                } catch (_: CancellationException) {
                    cancellationPropagated = true
                }
                assertTrue("CancellationException must be rethrown", cancellationPropagated)

                session.logout()
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun rootAndBalanceDialogGateRefreshBalanceWhileKeepingCachedDialogOpenable() {
        val root = readAppSource("app/linkpoint/viewer/ui/Root.kt")
        val paymentModal = readAppSource("app/linkpoint/viewer/ui/LindenPaymentModal.kt")

        assertTrue(
            "Root.kt must derive isConnected from ConnectionState.CONNECTED",
            root.contains("val isConnected = state == ConnectionState.CONNECTED"),
        )
        assertTrue(
            "Root.kt onOpenBalancePill must guard session.refreshBalance() with runConnectedSessionAction",
            root.contains("if (isConnected) {\n                            val _ = runConnectedSessionAction(session) {\n                                session.refreshBalance()"),
        )
        assertTrue(
            "Root.kt onOpenBalancePill must still open BalanceAndPaymentsDialog",
            root.contains("showBalanceDialog = true"),
        )
        assertTrue(
            "BalanceAndPaymentsDialog must collect session.state",
            paymentModal.contains("val sessionState by session.state.collectAsState()"),
        )
        assertTrue(
            "BalanceAndPaymentsDialog must gate its refresh button on isConnected",
            paymentModal.contains("enabled = isConnected,"),
        )
    }

    @Test
    fun buildStudioSheetGatesSimulatorControlsAndShowsReconnectingBanner() {
        val buildStudio = readAppSource("app/linkpoint/viewer/ui/BuildStudioSheet.kt")

        assertTrue(
            "BuildStudioSheet must collect session.state",
            buildStudio.contains("val sessionState by session.state.collectAsState()"),
        )
        assertTrue(
            "BuildStudioSheet must derive isConnected",
            buildStudio.contains("val isConnected = sessionState == ConnectionState.CONNECTED"),
        )
        assertTrue(
            "BuildStudioSheet must show SimulatorReconnectingBanner when disconnected",
            buildStudio.contains("SimulatorReconnectingBanner(testTag = \"build_reconnecting_banner\")"),
        )
        assertTrue(
            "BuildStudioSheet must disable contents_retry when disconnected",
            buildStudio.contains("enabled = isConnected,") && buildStudio.contains(".testTag(\"contents_retry\")"),
        )
        assertTrue(
            "BuildStudioSheet must route simulator calls through runConnectedSessionAction",
            buildStudio.contains("runConnectedSessionAction("),
        )
        assertTrue(
            "BuildStudioPbrSection must gate controlsEnabled on isConnected",
            buildStudio.contains("isConnected && BuildStudioTextureLogic.canCommitPbrEdit("),
        )
    }

    @Test
    fun lslScriptEditorDialogGatesActionsAndAvoidsOptimisticRunningMutationOnFailure() {
        val lslEditor = readAppSource("app/linkpoint/viewer/ui/LslScriptEditorDialog.kt")

        assertTrue(
            "LslScriptEditorDialog must collect host.session.state",
            lslEditor.contains("val sessionState by host.session.state.collectAsState()"),
        )
        assertTrue(
            "LslScriptEditorDialog must show SimulatorReconnectingBanner when disconnected",
            lslEditor.contains("testTag = \"lsl_reconnecting_banner\""),
        )
        assertTrue(
            "LslScriptEditorDialog must guard queryScriptRunning in LaunchedEffect",
            lslEditor.contains("val _ = runConnectedSessionAction(host.session) {\n                host.session.queryScriptRunning(objectId, itemId)"),
        )
        assertTrue(
            "LslScriptEditorDialog must gate Save & Compile on isConnected",
            lslEditor.contains("enabled = isConnected && canSave,"),
        )
        val runningToggleBlock = lslEditor.substringAfter("selected = running,").substringBefore("leadingIcon =")
        assertTrue(
            "Running chip must be disabled when !isConnected",
            runningToggleBlock.contains("enabled = isConnected && canControlScript,"),
        )
        assertTrue(
            "Running state must only mutate after runConnectedSessionAction succeeds",
            runningToggleBlock.indexOf("runConnectedSessionAction(") < runningToggleBlock.indexOf("running = next"),
        )
    }

    @Test
    fun estateToolsSectionGatesSimulatorActionsAndKeepsBroadcastInputActive() {
        val estate = readAppSource("app/linkpoint/viewer/ui/EstateToolsSection.kt")
        val stringsShell = readResFile("values/strings_shell.xml")

        assertTrue(
            "EstateToolsSection must collect host.session.state",
            estate.contains("val sessionState by host.session.state.collectAsState()"),
        )
        assertTrue(
            "EstateToolsSection must show SimulatorReconnectingBanner when disconnected",
            estate.contains("SimulatorReconnectingBanner(testTag = \"estate_reconnecting_banner\")"),
        )
        assertTrue(
            "EstateToolsSection must gate broadcast button on isConnected && broadcastMsg.isNotBlank()",
            estate.contains("enabled = isConnected && broadcastMsg.isNotBlank(),"),
        )
        assertTrue(
            "EstateToolsSection must gate confirmation dialog confirmButton on isConnected",
            estate.contains("val confirmEnabled = isConnected && (act != \"BUY_PASS\" || passValidation is ParcelPurchaseValidationResult.Valid)"),
        )
        assertTrue(
            "EstateToolsSection must route simulator actions through runConnectedSessionAction",
            estate.contains("runConnectedSessionAction(host.session, disconnectedMsg, onStatus)"),
        )
        assertTrue(
            "strings_shell.xml must define shell_reconnecting_simulator_notice",
            stringsShell.contains("name=\"shell_reconnecting_simulator_notice\""),
        )
        assertTrue(
            "strings_shell.xml must define shell_reconnecting_action_unavailable",
            stringsShell.contains("name=\"shell_reconnecting_action_unavailable\""),
        )
    }

    @Test
    fun runConnectedSessionActionGuardsChatSearchTeleportAndPeopleActionsWhenDisconnected() = runBlocking {
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            assertFalse(session.isConnected())

            val reported = mutableListOf<String>()
            val msg = "Reconnecting to simulator. Please wait until connected."
            var draft = "unsent message"
            var drawerDismissed = false

            val imSent = runConnectedSessionAction(session, msg, reported::add) {
                session.sendInstantMessage(UUID.randomUUID(), draft)
            }
            if (imSent) draft = ""

            val groupSent = runConnectedSessionAction(session, msg, reported::add) {
                session.sendGroupChat(UUID.randomUUID(), draft)
            }
            if (groupSent) draft = ""

            val searchSent = runConnectedSessionAction(session, msg, reported::add) {
                session.searchDirectory(GridSearchTab.PLACES, "sandboxes")
            }
            val teleportSent = runConnectedSessionAction(session, msg, reported::add) {
                session.teleport("Sandbox", 128f, 128f, 25f)
            }
            val landmarkSent = runConnectedSessionAction(session, msg, reported::add) {
                session.teleportToLandmark(UUID.randomUUID(), "Home")
            }
            if (landmarkSent) drawerDismissed = true

            val friendOfferSent = runConnectedSessionAction(session, msg, reported::add) {
                session.offerTeleport(UUID.randomUUID(), "Come visit!")
            }

            assertFalse(imSent)
            assertFalse(groupSent)
            assertFalse(searchSent)
            assertFalse(teleportSent)
            assertFalse(landmarkSent)
            assertFalse(friendOfferSent)
            assertEquals("unsent message", draft)
            assertFalse("PlacesDrawer must not dismiss when teleportToLandmark fails", drawerDismissed)
            assertEquals(List(6) { msg }, reported)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun worldActionSheetGuardsMutatingActionsAndShowsReconnectingBanner() {
        val worldAction = readAppSource("app/linkpoint/viewer/ui/WorldActionSheet.kt")

        assertTrue(
            "WorldActionSheet must collect session.state",
            worldAction.contains("val sessionState by session.state.collectAsState()"),
        )
        assertTrue(
            "WorldActionSheet must show SimulatorReconnectingBanner when disconnected",
            worldAction.contains("SimulatorReconnectingBanner(testTag = \"world_action_reconnecting_banner\")"),
        )

        val requiredGuardedCalls = listOf(
            "session.touchObject(",
            "session.standUp()",
            "session.sitOn(",
            "session.detachSceneObject(",
            "session.attachWorldObject(",
            "session.takeObject(",
            "session.takeCopyObject(",
            "session.returnObject(",
            "session.muteEntity(",
            "session.trashObject(",
            "session.renameObject(",
            "session.deleteObject(",
        )
        for (call in requiredGuardedCalls) {
            val idx = worldAction.indexOf(call)
            assertTrue("Expected $call in WorldActionSheet.kt", idx >= 0)
            val prefix = worldAction.substring(maxOf(0, idx - 512), idx)
            assertTrue(
                "Expected $call to be guarded by runConnectedSessionAction",
                prefix.contains("runConnectedSessionAction("),
            )
        }
    }

    @Test
    fun chatScreenGatesActionsShowsBannerAndPreservesDraftsWhenDisconnected() {
        val chat = readAppSource("app/linkpoint/viewer/ui/ChatScreen.kt")

        assertTrue(
            "ChatScreen must collect host.session.state",
            chat.contains("val sessionState by host.session.state.collectAsState()"),
        )
        assertTrue(
            "ChatScreen must derive isConnected",
            chat.contains("val isConnected = sessionState == ConnectionState.CONNECTED"),
        )
        assertTrue(
            "ChatScreen must render SimulatorReconnectingBanner with chat_reconnecting_banner tag",
            chat.contains("testTag = \"chat_reconnecting_banner\""),
        )
        assertTrue(
            "ChatScreen must surface localized shell_reconnecting_action_unavailable message",
            chat.contains("stringResource(R.string.shell_reconnecting_action_unavailable)"),
        )
        // Drafts are cleared only through recordSentAndClearDraft (sent-history
        // record + clear), and only in a success branch: a successful
        // runConnectedSessionAction send, or a successful outbound-queue
        // enqueue. Disconnected (onDisconnected) and queue-full paths set an
        // error and must leave the draft untouched.
        assertTrue(
            "ChatScreen recordSentAndClearDraft must record sent history then clear the draft",
            chat.contains(
                listOf(
                    "private fun recordSentAndClearDraft(",
                    "    host: ViewerHost,",
                    "    key: ChatDraftKey,",
                    "    outgoingText: String,",
                    ") {",
                    "    host.chatSentHistory.record(key, outgoingText)",
                    "    host.chatDrafts.clear(key)",
                    "}",
                ).joinToString("\n"),
            ),
        )
        assertTrue(
            "ChatScreen IM composer must preserve draft unless runConnectedSessionAction succeeds",
            chat.contains(
                listOf(
                    "                    } else if (runConnectedSessionAction(",
                    "                            session = host.session,",
                    "                            disconnectedMessage = disconnectedMsg,",
                    "                            onDisconnected = { imError = it },",
                    "                        ) {",
                    "                            host.session.sendInstantMessage(id, payload, peerName = openName)",
                    "                        }",
                    "                    ) {",
                    "                        imError = null",
                    "                        recordSentAndClearDraft(host, imDraftKey, outgoingText)",
                    "                    }",
                ).joinToString("\n"),
            ) &&
                chat.contains(
                    listOf(
                        "                        val enqueued = host.enqueuePrivateIm(peerId = id, text = payload, peerName = openName)",
                        "                        if (enqueued != null) {",
                        "                            imError = null",
                        "                            recordSentAndClearDraft(host, imDraftKey, outgoingText)",
                        "                        } else {",
                        "                            imError = queueFullMsg",
                        "                        }",
                    ).joinToString("\n"),
                ),
        )
        assertTrue(
            "ChatScreen Group composer must preserve draft unless runConnectedSessionAction succeeds",
            chat.contains(
                listOf(
                    "                        } else if (runConnectedSessionAction(",
                    "                                session = host.session,",
                    "                                disconnectedMessage = disconnectedMsg,",
                    "                                onDisconnected = { groupError = it },",
                    "                            ) {",
                    "                                host.session.sendGroupChat(gid, payload)",
                    "                            }",
                    "                        ) {",
                    "                            groupError = null",
                    "                            recordSentAndClearDraft(host, groupDraftKey, outgoingText)",
                    "                        }",
                ).joinToString("\n"),
            ) &&
                chat.contains(
                    listOf(
                        "                            val enqueued = host.enqueueGroupChat(groupId = gid, text = payload, groupName = resolvedGroupName)",
                        "                            if (enqueued != null) {",
                        "                                groupError = null",
                        "                                recordSentAndClearDraft(host, groupDraftKey, outgoingText)",
                        "                            } else {",
                        "                                groupError = queueFullMsg",
                        "                            }",
                    ).joinToString("\n"),
                ),
        )
        assertTrue(
            "ChatScreen must gate group session startup on isConnected",
            chat.contains("LaunchedEffect(gid, isConnected)"),
        )
        assertTrue(
            "ChatScreen must route simulator actions through runConnectedSessionAction",
            chat.contains("runConnectedSessionAction("),
        )
    }

    @Test
    fun destinationScreensGateTransactionsRefreshAndTeleportActions() {
        val destinations = readAppSource("app/linkpoint/viewer/ui/DestinationScreens.kt")

        assertTrue(
            "TransactionsScreen must collect session.state",
            destinations.contains("val sessionState by session.state.collectAsState()"),
        )
        assertTrue(
            "DestinationScreens must render transactions_reconnecting_banner",
            destinations.contains("SimulatorReconnectingBanner(testTag = \"transactions_reconnecting_banner\")"),
        )
        assertTrue(
            "TransactionsScreen must key LaunchedEffect(isConnected) to auto-refresh balance on reconnect",
            destinations.contains("LaunchedEffect(isConnected) {\n        if (isConnected) {\n            val _ = runConnectedSessionAction(session) {\n                session.refreshBalance()"),
        )
        assertTrue(
            "DestinationScreens must route simulator actions through runConnectedSessionAction",
            destinations.contains("runConnectedSessionAction("),
        )
    }

    @Test
    fun gridSearchScreenGatesTabSwitchSubmitAndInspectorActions() {
        val gridSearch = readAppSource("app/linkpoint/viewer/ui/GridSearchScreen.kt")

        assertTrue(
            "GridSearchScreen must collect host.session.state",
            gridSearch.contains("val sessionState by host.session.state.collectAsState()"),
        )
        assertTrue(
            "GridSearchScreen must derive isConnected",
            gridSearch.contains("val isConnected = sessionState == ConnectionState.CONNECTED"),
        )
        assertTrue(
            "GridSearchScreen must render grid_search_reconnecting_banner",
            gridSearch.contains("SimulatorReconnectingBanner(testTag = \"grid_search_reconnecting_banner\")"),
        )
        assertTrue(
            "GridSearchScreen must surface shell_reconnecting_action_unavailable",
            gridSearch.contains("stringResource(R.string.shell_reconnecting_action_unavailable)"),
        )
        assertTrue(
            "GridSearchScreen must route directory search through runConnectedSessionAction",
            gridSearch.contains("host.session.searchDirectory(") &&
                gridSearch.contains("disconnectedMessage = disconnectedMsg,"),
        )
        assertTrue(
            "GridSearchScreen must route tab-switch and submit actions through submitSearch",
            gridSearch.contains("submitSearch(targetTab = tab, targetQueryStart = 0)") &&
                gridSearch.contains("submitSearch(targetQueryStart = 0)"),
        )
        assertTrue(
            "GridSearchScreen must gate Search and pagination buttons on isConnected",
            gridSearch.contains("enabled = isConnected && !searchState.searching") &&
                gridSearch.contains("enabled = isConnected && !searchState.searching && searchState.queryStart > 0") &&
                gridSearch.contains("enabled = isConnected && !searchState.searching && searchState.hasMore"),
        )
    }

    @Test
    fun peopleScreensGateFriendsAndRadarMutatingControls() {
        val people = readAppSource("app/linkpoint/viewer/ui/PeopleScreens.kt")

        assertTrue(
            "PeopleScreens must collect host.session.state",
            people.contains("val sessionState by host.session.state.collectAsState()"),
        )
        assertTrue(
            "PeopleScreens must derive isConnected",
            people.contains("val isConnected = sessionState == ConnectionState.CONNECTED"),
        )
        assertTrue(
            "FriendsScreen must render people_friends_reconnecting_banner",
            people.contains("testTag = \"people_friends_reconnecting_banner\""),
        )
        assertTrue(
            "RadarScreen must render people_radar_reconnecting_banner",
            people.contains("testTag = \"people_radar_reconnecting_banner\""),
        )
        assertTrue(
            "PeopleScreens must disable simulator-mutating switches and actions when disconnected",
            people.contains("enabled = isConnected,"),
        )
        assertTrue(
            "PeopleScreens must route friend and radar actions through runConnectedSessionAction",
            people.contains("runConnectedSessionAction(host.session)"),
        )
    }

    @Test
    fun mapScreenGatesSimulatorActionsWhileKeepingLocalControlsInteractive() {
        val map = readAppSource("app/linkpoint/viewer/ui/MapScreen.kt")

        assertTrue(
            "MapScreen must collect host.session.state",
            map.contains("val sessionState by host.session.state.collectAsState()"),
        )
        assertTrue(
            "MapScreen must derive isConnected",
            map.contains("val isConnected = sessionState == ConnectionState.CONNECTED"),
        )
        assertTrue(
            "MapScreen must render map_reconnecting_banner",
            map.contains("SimulatorReconnectingBanner(testTag = \"map_reconnecting_banner\")"),
        )
        assertTrue(
            "MapScreen must surface shell_reconnecting_action_unavailable",
            map.contains("stringResource(R.string.shell_reconnecting_action_unavailable)"),
        )
        assertTrue(
            "MapScreen must gate teleport and history buttons on isConnected",
            map.contains("enabled = isConnected && destination.isNotBlank()") &&
                map.contains("enabled = isConnected && teleportHistory.canGoBack"),
        )
        assertTrue(
            "MapScreen must route simulator actions through runConnectedSessionAction",
            map.contains("runConnectedSessionAction("),
        )
    }

    @Test
    fun placesDrawerGatesLandmarkTeleportAndPreservesDrawerOnFailure() {
        val places = readAppSource("app/linkpoint/viewer/ui/PlacesDrawer.kt")

        assertTrue(
            "PlacesDrawer must collect host.session.state",
            places.contains("val sessionState by host.session.state.collectAsState()"),
        )
        assertTrue(
            "PlacesDrawer must derive isConnected",
            places.contains("val isConnected = sessionState == ConnectionState.CONNECTED"),
        )
        assertTrue(
            "PlacesDrawer must render places_reconnecting_banner",
            places.contains("SimulatorReconnectingBanner(testTag = \"places_reconnecting_banner\")"),
        )
        assertTrue(
            "PlacesDrawer must key loadPlacesFolders on LaunchedEffect(isConnected)",
            places.contains("LaunchedEffect(isConnected)"),
        )
        assertTrue(
            "PlacesDrawer must only dismiss after runConnectedSessionAction succeeds for teleportToLandmark",
            Regex(
                """if\s*\(\s*runConnectedSessionAction\([\s\S]*?host\.session\.teleportToLandmark\(assetId,\s*item\.name\)\s*\}\s*\)\s*\{\s*onDismiss\(\)""",
            ).containsMatchIn(places),
        )
    }

    @Test
    fun buildStudioAddItemExcludesTrashAndPromptsBeforeNoCopyMove() {
        val rootId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val trashSubId = UUID.randomUUID()
        val libraryRootId = UUID.randomUUID()
        val libraryOwnerId = UUID.randomUUID()

        val normalItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = objectsId,
            name = "Working Script",
            assetType = 10,
            invType = 10,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val linkItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = objectsId,
            name = "Object Link",
            assetType = 24,
            invType = 6,
            description = "",
            assetId = normalItem.id,
        )
        val trashItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashId,
            name = "Discarded Note",
            assetType = 7,
            invType = 7,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val nestedTrashItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashSubId,
            name = "Old Box",
            assetType = 6,
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val libraryItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = libraryRootId,
            name = "Library Default Note",
            assetType = 7,
            invType = 7,
            description = "",
            assetId = UUID.randomUUID(),
            ownerId = libraryOwnerId,
        )

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libraryRootId,
            libraryOwnerId = libraryOwnerId,
            folders = listOf(
                InventoryFolder(rootId, null, "My Inventory", 8, 1),
                InventoryFolder(objectsId, rootId, "Objects", 6, 1),
                InventoryFolder(trashId, rootId, "Trash", 14, 1),
                InventoryFolder(trashSubId, trashId, "Old Folder", -1, 1),
                InventoryFolder(libraryRootId, null, "Library", 8, 1),
            ).associateBy { it.id },
            items = mapOf(
                objectsId to listOf(normalItem, linkItem),
                trashId to listOf(trashItem),
                trashSubId to listOf(nestedTrashItem),
                libraryRootId to listOf(libraryItem),
            ),
            loaded = setOf(rootId, objectsId, trashId, trashSubId, libraryRootId),
        )

        val candidates = filterAddToTaskInventoryCandidates(state, "")
        assertEquals(listOf(normalItem.id), candidates.map { it.id })

        val buildStudio = readAppSource("app/linkpoint/viewer/ui/BuildStudioSheet.kt")
        assertTrue(
            "BuildStudioSheet must guard no-copy moves with !invItem.canOwnerCopy",
            buildStudio.contains("if (!invItem.canOwnerCopy)"),
        )
        assertTrue(
            "BuildStudioSheet must expose no-copy move confirmation tag",
            buildStudio.contains("testTag(\"contents_move_no_copy_confirm\")"),
        )
        assertTrue(
            "BuildStudioSheet must rethrow CancellationException when copying task item to inventory",
            buildStudio.contains("host.copyTaskItemToInventory(selectedObject, item)") &&
                buildStudio.contains("if (err is CancellationException) throw err"),
        )

        val viewerHost = readAppSource("app/linkpoint/viewer/ViewerHost.kt")
        val copyFn = viewerHost.substringAfter("suspend fun copyTaskItemToInventory(").substringBefore("fun recordInventoryDelivery(")
        assertTrue(
            "ViewerHost.copyTaskItemToInventory must route via session.defaultFolderForAssetType(item.assetType)",
            copyFn.contains("session.defaultFolderForAssetType(item.assetType)"),
        )
        assertFalse(
            "ViewerHost.copyTaskItemToInventory must not swallow failures with runCatching",
            copyFn.contains("runCatching"),
        )
    }

    @Test
    fun runConnectedSessionActionGuardsTouchObjectWhileDisconnected() {
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            assertFalse(session.isConnected())

            val msg = "Reconnecting to simulator. Please wait until connected."
            var reported: String? = null
            val ok = runConnectedSessionAction(session, msg, { reported = it }) {
                val _ = session.touchObject(42L, 0, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO)
            }
            assertFalse(ok)
            assertEquals(msg, reported)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun dispatchQuickTouchSurfacesReconnectingNoticeInsteadOfRlvaBlockedWhenDisconnected() {
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val scene = SceneStore()
            val obj = SimObject(
                localId = 77L,
                fullId = UUID.randomUUID(),
                clickAction = ClickAction.TOUCH,
                position = Vec3(10f, 10f, 20f),
            )
            scene.putForTest(obj)
            val hit = PickHit(
                obj = obj,
                distance = 2.0f,
                worldPoint = obj.position,
                localPoint = Vec3.ZERO,
                faceIndex = 1,
                uv = Vec3(0.5f, 0.5f, 0f),
                isAvatar = false,
                fullId = obj.fullId,
            )

            val disconnectedMsg = "Reconnecting to simulator. Please wait until connected."
            var disconnectedBanner: String? = null
            val outcome = dispatchQuickTouch(
                hit = hit,
                liveObj = obj,
                scene = scene,
                label = "Door",
                rlvaEnabled = false,
                canSit = true,
                isSeated = false,
                canUnsit = true,
                onSit = { _, _ -> false },
                onTouch = {
                    var touched = false
                    val _ = runConnectedSessionAction(
                        session = session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = { disconnectedBanner = it },
                    ) {
                        touched = session.touchObject(
                            hit.obj.localId,
                            hit.faceIndex,
                            hit.worldPoint,
                            hit.uv,
                            hit.st,
                            hit.normal,
                            hit.binormal,
                        )
                    }
                    touched
                },
                disconnectedBannerProvider = { disconnectedBanner },
            )
            assertEquals(UiText.DynamicString(disconnectedMsg), outcome.bannerMessage)
            assertFalse(outcome.performHaptic)

            // Verify connected RLVa false return still shows "Touch blocked by RLVa".
            val rlvaOutcome = dispatchQuickTouch(
                hit = hit,
                liveObj = obj,
                scene = scene,
                label = "Door",
                rlvaEnabled = true,
                canSit = true,
                isSeated = false,
                canUnsit = true,
                onSit = { _, _ -> false },
                onTouch = { false },
                disconnectedBannerProvider = { null },
            )
            assertEquals(
                UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_touch_blocked_rlva_simple),
                rlvaOutcome.bannerMessage,
            )
            assertFalse(rlvaOutcome.performHaptic)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun canMutateTaskContentsRequiresConnectionAndPrimModifyPermission() {
        val agent = UUID.randomUUID()
        val other = UUID.randomUUID()
        val group = UUID.randomUUID()
        val objId = UUID.randomUUID()
        val modPrim = ObjectInspectInfo(
            objectId = objId,
            ownerId = agent,
            ownerMask = ObjectPermissionsLogic.PERM_MODIFY or ObjectPermissionsLogic.PERM_COPY,
        )
        val noModPrim = ObjectInspectInfo(
            objectId = objId,
            ownerId = other,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            groupId = group,
            groupMask = ObjectPermissionsLogic.PERM_COPY,
        )
        val groupModPrim = ObjectInspectInfo(
            objectId = objId,
            ownerId = other,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            groupId = group,
            groupMask = ObjectPermissionsLogic.PERM_MODIFY,
        )

        assertTrue(canMutateTaskContents(isConnected = true, inspectInfo = modPrim, agentId = agent, activeGroupId = null))
        assertFalse(canMutateTaskContents(isConnected = false, inspectInfo = modPrim, agentId = agent, activeGroupId = null))
        assertFalse(canMutateTaskContents(isConnected = true, inspectInfo = noModPrim, agentId = agent, activeGroupId = group))
        assertTrue(canMutateTaskContents(isConnected = true, inspectInfo = groupModPrim, agentId = agent, activeGroupId = group))
        assertTrue(canMutateTaskContents(isConnected = true, inspectInfo = null, agentId = agent, activeGroupId = null))
    }

    @Test
    fun paymentModalDefaultsGateAdvanceAndTransmitWhenDisconnected() {
        val valid = PaymentValidationResult.Valid(25)
        assertTrue(
            LindenPaymentModalDefaults.canAdvanceToConfirmation(
                step = PaymentModalStep.ENTRY,
                validation = valid,
                isConnected = true,
            ),
        )
        assertFalse(
            LindenPaymentModalDefaults.canAdvanceToConfirmation(
                step = PaymentModalStep.ENTRY,
                validation = valid,
                isConnected = false,
            ),
        )
        assertTrue(
            LindenPaymentModalDefaults.canTransmitMoneyTransfer(
                step = PaymentModalStep.CONFIRM,
                validation = valid,
                isConnected = true,
            ),
        )
        assertFalse(
            LindenPaymentModalDefaults.canTransmitMoneyTransfer(
                step = PaymentModalStep.CONFIRM,
                validation = valid,
                isConnected = false,
            ),
        )
    }

    @Test
    fun voicePreSessionFailuresPopulateFailureStateInsteadOfFailingSilently() = runBlocking {
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )

            // 1. Joining spatial voice with no voice engine installed populates voice.failure + FAILED state.
            assertFalse(session.switchToSpatialVoice())
            assertEquals("No voice engine installed", session.voice.failure.value)
            assertEquals(VoiceSessionState.FAILED, session.voice.state.value)

            // 2. Switching to an active call when none exists populates voice.failure.
            session.leaveVoice()
            assertNull(session.voice.failure.value)
            assertFalse(session.switchToActiveCall())
            assertEquals("No active voice call to switch to", session.voice.failure.value)
            assertEquals(VoiceSessionState.FAILED, session.voice.state.value)

            // 3. Rejoining active channel with microphone when no active channel exists populates voice.failure.
            session.leaveVoice()
            assertNull(session.voice.failure.value)
            assertFalse(session.voice.rejoinActiveWithMicrophone())
            assertNotNull(session.voice.failure.value)
            assertEquals("No active voice channel to rejoin", session.voice.failure.value)
            assertEquals(VoiceSessionState.FAILED, session.voice.state.value)
        } finally {
            scope.cancel()
        }
    }
}
