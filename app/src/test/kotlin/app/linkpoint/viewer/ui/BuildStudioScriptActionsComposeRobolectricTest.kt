package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ScriptRunStatus
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.SimObject
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BuildStudioScriptActionsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class LocalScriptSim : Closeable {
        val agentId: UUID = UUID.randomUUID()
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 50 }
        val setRunningCalls = CopyOnWriteArrayList<Triple<UUID, UUID, Boolean>>()
        val resetCalls = CopyOnWriteArrayList<Pair<UUID, UUID>>()

        @Volatile
        private var expectedSetCount: Int = Int.MAX_VALUE

        @Volatile
        private var setLatch: CountDownLatch? = null

        @Volatile
        private var expectedResetCount: Int = Int.MAX_VALUE

        @Volatile
        private var resetLatch: CountDownLatch? = null

        @Volatile
        private var running = true

        @Volatile
        private var client: SocketAddress? = null
        private var seq = 0

        fun awaitSetRunningCount(target: Int): Boolean {
            if (setRunningCalls.size >= target) return true
            val latch = CountDownLatch(1)
            expectedSetCount = target
            setLatch = latch
            if (setRunningCalls.size >= target) return true
            return latch.await(3, TimeUnit.SECONDS)
        }

        fun awaitResetCount(target: Int): Boolean {
            if (resetCalls.size >= target) return true
            val latch = CountDownLatch(1)
            expectedResetCount = target
            resetLatch = latch
            if (resetCalls.size >= target) return true
            return latch.await(3, TimeUnit.SECONDS)
        }

        private val thread = Thread {
            val buf = ByteArray(2048)
            while (running) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                client = dp.socketAddress
                val p = PacketCodec.decode(buf, dp.length)
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter().uuid(agentId).uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 30f).vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1001L * 256L)).u32(0).u16(0).toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                        send(
                            Outgoing(
                                Msg.RegionHandshake,
                                WireWriter().u32(0).u8(13).str1("UiTestSim").uuid(UUID.randomUUID())
                                    .bool(false).f32(20f).f32(1f).uuid(UUID.randomUUID())
                                    .also { w ->
                                        repeat(4) { w.uuid(UUID(0, 0)) }
                                        repeat(4) { w.uuid(UUID(9, it.toLong())) }
                                        repeat(4) { w.f32(10f + it) }
                                        repeat(4) { w.f32(40f) }
                                    }.toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.SetScriptRunning -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val objId = r.uuid()
                        val itemId = r.uuid()
                        val isRunning = r.bool()
                        setRunningCalls += Triple(objId, itemId, isRunning)
                        if (setRunningCalls.size >= expectedSetCount) {
                            setLatch?.countDown()
                        }
                    }

                    Msg.ScriptReset -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val objId = r.uuid()
                        val itemId = r.uuid()
                        resetCalls += (objId to itemId)
                        if (resetCalls.size >= expectedResetCount) {
                            resetLatch?.countDown()
                        }
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agentId).uuid(UUID.randomUUID()).u8(0).toByteArray(),
                                true,
                            ),
                        )
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        @Synchronized
        fun send(out: Outgoing, zero: Boolean = false) {
            val dest = client ?: return
            val flags = if (out.reliable) PacketFlags.RELIABLE else 0
            val s = ++seq
            val bytes = if (zero) {
                PacketCodec.encodeZeroCoded(s, flags, out.id, out.body)
            } else {
                PacketCodec.encode(s, flags, out.id, out.body)
            }
            socket.send(DatagramPacket(bytes, bytes.size, dest))
        }

        override fun close() {
            running = false
            socket.close()
            thread.join(1000)
        }
    }

    private fun loginResult(sim: LocalScriptSim) = LoginResult(
        agentId = sim.agentId.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 77,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Builder",
        lastName = "Ui",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun scriptItem(objId: UUID, name: String): TaskInventoryItem = TaskInventoryItem(
        itemId = UUID.randomUUID(),
        parentId = objId,
        assetId = UUID.randomUUID(),
        name = name,
        description = "",
        assetType = 10,
        invType = 10,
        ownerMask = 0x7fffffffL,
    )

    private fun notecardItem(objId: UUID, name: String): TaskInventoryItem = TaskInventoryItem(
        itemId = UUID.randomUUID(),
        parentId = objId,
        assetId = UUID.randomUUID(),
        name = name,
        description = "",
        assetType = 7,
        invType = 7,
        ownerMask = 0x7fffffffL,
    )

    @Test
    fun contentsWithZeroScriptsHidesScriptsActionStrip() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val selected = SimObject(localId = 10L, fullId = objId)
        val items = listOf(notecardItem(objId, "Readme"))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    BuildStudioContentsTab(
                        host = app.host,
                        selectedObject = selected,
                        inspectInfo = ObjectInspectInfo(objectId = objId, name = "Info Board"),
                        items = items,
                        loadState = TaskInventoryLoadState.Loaded(items),
                        scriptStatusMap = emptyMap(),
                        isConnected = true,
                        disconnectedMsg = "Disconnected",
                    )
                }
            }
        }

        composeRule.onNodeWithTag("contents_scripts_strip").assertDoesNotExist()
        composeRule.onNodeWithTag("contents_scripts_reset_all").assertDoesNotExist()
        composeRule.onNodeWithTag("contents_scripts_run_all").assertDoesNotExist()
        composeRule.onNodeWithTag("contents_scripts_stop_all").assertDoesNotExist()
        assertEquals(0, composeRule.onAllNodesWithTag("contents_script_toggle_running").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("contents_script_reset").fetchSemanticsNodes().size)
    }

    @Test
    fun disconnectedContentsDisablesAllBulkAndInlineScriptControls() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val selected = SimObject(localId = 11L, fullId = objId)
        val s1 = scriptItem(objId, "Door Opener")
        val s2 = scriptItem(objId, "Light Switch")
        val items = listOf(s1, s2)
        val statusMap = mapOf(
            (objId to s1.itemId) to ScriptRunStatus(objId, s1.itemId, running = true, mono = true),
            (objId to s2.itemId) to ScriptRunStatus(objId, s2.itemId, running = false, mono = true),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    BuildStudioContentsTab(
                        host = app.host,
                        selectedObject = selected,
                        inspectInfo = ObjectInspectInfo(objectId = objId, name = "Smart Door"),
                        items = items,
                        loadState = TaskInventoryLoadState.Loaded(items),
                        scriptStatusMap = statusMap,
                        isConnected = false,
                        disconnectedMsg = "Reconnecting",
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("contents_scripts_strip").assertExists()
        val _ = composeRule.onNodeWithTag("contents_scripts_reset_all")
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("contents_scripts_run_all")
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("contents_scripts_stop_all")
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)

        val toggleNodes = composeRule.onAllNodesWithTag("contents_script_toggle_running")
        assertEquals(2, toggleNodes.fetchSemanticsNodes().size)
        for (i in 0 until 2) {
            val _ = toggleNodes[i].assertIsNotEnabled().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        val resetNodes = composeRule.onAllNodesWithTag("contents_script_reset")
        assertEquals(2, resetNodes.fetchSemanticsNodes().size)
        for (i in 0 until 2) {
            val _ = resetNodes[i].assertIsNotEnabled().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun bulkActionsConfirmGuardsRunAllAndInlineControlsDispatchSimulatorCommands() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = ViewerHost(app = app, initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        val objId = UUID.randomUUID()
        val selected = SimObject(localId = 12L, fullId = objId)
        val s1 = scriptItem(objId, "Engine Core")
        val s2 = scriptItem(objId, "Horn Controller")
        val note = notecardItem(objId, "Manual")
        val items = listOf(s1, s2, note)
        val statusHistory = mutableListOf<Pair<String, Boolean>>()

        LocalScriptSim().use { sim ->
            runBlocking(Dispatchers.IO) {
                host.session.connect(loginResult(sim))
            }
            try {
                composeRule.setContent {
                    val liveScriptStatus by host.session.scriptRunningStates.collectAsState()
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            BuildStudioContentsTab(
                                host = host,
                                selectedObject = selected,
                                inspectInfo = ObjectInspectInfo(objectId = objId, name = "Speedboat"),
                                items = items,
                                loadState = TaskInventoryLoadState.Loaded(items),
                                scriptStatusMap = liveScriptStatus,
                                isConnected = true,
                                disconnectedMsg = "Disconnected",
                                onStatus = { msg, isErr -> statusHistory += (msg to isErr) },
                            )
                        }
                    }
                }

                // 1. Reset All opens confirmation dialog; cancel sends zero messages.
                val _ = composeRule.onNodeWithTag("contents_scripts_reset_all").assertIsEnabled().performClick()
                composeRule.waitForIdle()
                val _ = composeRule.onNodeWithText("2 scripts in Speedboat", substring = true).assertExists()
                val _ = composeRule.onNodeWithTag("contents_scripts_dismiss_action").performClick()
                composeRule.waitForIdle()
                assertEquals(0, sim.resetCalls.size)

                // 2. Confirming Reset All sends ScriptReset for every script and reports status.
                val _ = composeRule.onNodeWithTag("contents_scripts_reset_all").performClick()
                composeRule.waitForIdle()
                val _ = composeRule.onNodeWithTag("contents_scripts_confirm_action").performClick()
                composeRule.waitForIdle()
                assertTrue("Expected 2 ScriptReset packets", sim.awaitResetCount(2))
                assertEquals(listOf(objId to s1.itemId, objId to s2.itemId), sim.resetCalls.toList())
                assertTrue(statusHistory.last().first.contains("2") && statusHistory.last().first.contains("Speedboat"))

                // 3. Tapping Run All immediately sends SetScriptRunning(true) for every script.
                val _ = composeRule.onNodeWithTag("contents_scripts_run_all").performClick()
                composeRule.waitForIdle()
                assertTrue("Expected 2 SetScriptRunning packets for Run All", sim.awaitSetRunningCount(2))
                assertEquals(
                    listOf(Triple(objId, s1.itemId, true), Triple(objId, s2.itemId, true)),
                    sim.setRunningCalls.take(2),
                )
                assertTrue(statusHistory.last().first.contains("2") && statusHistory.last().first.contains("Speedboat"))
                // Live running status suffix renders on rows after state update.
                val _ = composeRule.onAllNodesWithTag("contents_script_toggle_running")[0].assertExists()
                assertEquals(2, composeRule.onAllNodesWithTag("contents_script_toggle_running").fetchSemanticsNodes().size)

                // 4. Stop All opens confirmation dialog; cancel sends zero extra packets; confirm stops all scripts.
                val _ = composeRule.onNodeWithTag("contents_scripts_stop_all").performClick()
                composeRule.waitForIdle()
                val _ = composeRule.onNodeWithText("2 scripts in Speedboat", substring = true).assertExists()
                val _ = composeRule.onNodeWithTag("contents_scripts_dismiss_action").performClick()
                composeRule.waitForIdle()
                assertEquals(2, sim.setRunningCalls.size)

                val _ = composeRule.onNodeWithTag("contents_scripts_stop_all").performClick()
                composeRule.waitForIdle()
                val _ = composeRule.onNodeWithTag("contents_scripts_confirm_action").performClick()
                composeRule.waitForIdle()
                assertTrue("Expected 4 SetScriptRunning packets after Stop All", sim.awaitSetRunningCount(4))
                assertEquals(
                    listOf(Triple(objId, s1.itemId, false), Triple(objId, s2.itemId, false)),
                    sim.setRunningCalls.subList(2, 4),
                )

                // 5. Inline Run/Stop toggle on the first script row starts that single script.
                val firstToggle = composeRule.onAllNodesWithTag("contents_script_toggle_running")[0]
                val _ = firstToggle.performScrollTo()
                val _ = firstToggle.performClick()
                composeRule.waitForIdle()
                assertTrue("Expected 5th SetScriptRunning packet from inline toggle", sim.awaitSetRunningCount(5))
                assertEquals(Triple(objId, s1.itemId, true), sim.setRunningCalls[4])
                val _ = composeRule.onNodeWithText("LSL Script · Running", substring = true).assertExists()
                val _ = composeRule.onNodeWithText("LSL Script · Stopped", substring = true).assertExists()

                // 6. Inline Reset on the second script row resets that single script.
                val secondReset = composeRule.onAllNodesWithTag("contents_script_reset")[1]
                val _ = secondReset.performScrollTo()
                val _ = secondReset.performClick()
                composeRule.waitForIdle()
                assertTrue("Expected 3rd ScriptReset packet from inline reset", sim.awaitResetCount(3))
                assertEquals(objId to s2.itemId, sim.resetCalls[2])
                assertTrue(statusHistory.last().first.contains("Horn Controller"))
            } finally {
                runBlocking(Dispatchers.IO) {
                    host.session.logout()
                }
            }
        }
    }

    @Test
    fun nullScriptRunStatusShowsCheckingOrUnknownAndDisablesRunToggleUntilResolved() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val selected = SimObject(localId = 13L, fullId = objId)
        val script = scriptItem(objId, "Pending Script")
        val items = listOf(script)

        var connected by mutableStateOf(true)
        var statusMap by mutableStateOf<Map<Pair<UUID, UUID>, ScriptRunStatus>>(emptyMap())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    BuildStudioContentsTab(
                        host = app.host,
                        selectedObject = selected,
                        inspectInfo = ObjectInspectInfo(objectId = objId, name = "Status Test Prim"),
                        items = items,
                        loadState = TaskInventoryLoadState.Loaded(items),
                        scriptStatusMap = statusMap,
                        isConnected = connected,
                        disconnectedMsg = "Disconnected",
                    )
                }
            }
        }

        // Connected with null runStatus -> shows checking status and disables toggle (not an enabled Play button).
        val _ = composeRule.onNodeWithText("LSL Script · Checking status…", substring = true).assertExists()
        val _ = composeRule.onNodeWithTag("contents_script_toggle_running")
            .assertIsNotEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Checking script status")

        // Disconnected with null runStatus -> shows unknown status and keeps toggle disabled.
        connected = false
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("LSL Script · Status unknown", substring = true).assertExists()
        val _ = composeRule.onNodeWithTag("contents_script_toggle_running")
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Script status unknown")

        // Once connected and runStatus resolves to stopped -> shows Stopped and enables Play button.
        connected = true
        statusMap = mapOf((objId to script.itemId) to ScriptRunStatus(objId, script.itemId, running = false, mono = true))
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("LSL Script · Stopped", substring = true).assertExists()
        val _ = composeRule.onNodeWithTag("contents_script_toggle_running")
            .assertIsEnabled()
            .assertContentDescriptionEquals("Run script")
    }
}
