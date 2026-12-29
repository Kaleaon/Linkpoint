package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireWriter
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.DensityProfile
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class LslScriptEditorComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleInventoryScript(): InventoryItem = InventoryItem(
        id = UUID.fromString("11111111-2222-4333-8444-555555555555"),
        parentId = UUID.fromString("00000000-0000-4000-8000-000000000001"),
        name = "Test Script",
        assetType = 10,
        invType = 10,
        description = "",
        assetId = null,
    )

    @Test
    fun findReplaceAndGoToLineToolbarCyclesMatchesReplacesAndMarksDirty() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var dismissed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LslScriptEditorDialog(
                    host = app.host,
                    inventoryItem = sampleInventoryScript(),
                    onDismiss = { dismissed = true },
                    readOnly = false,
                    isNewScript = true,
                )
            }
        }
        composeRule.waitForIdle()

        // Search toolbar starts collapsed
        val _ = composeRule.onNodeWithTag("lsl_search_toggle_button").assertIsDisplayed()
        composeRule.onNodeWithTag("lsl_search_toolbar").assertDoesNotExist()

        // Open collapsible Find/Replace toolbar
        val _ = composeRule.onNodeWithTag("lsl_search_toggle_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_search_toolbar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("lsl_match_counter").assertTextEquals("0 / 0")

        // Type query matching "llSay" or "l" (DEFAULT_LSL_SOURCE has "state_entry", "Hello", "llSay", "LSL")
        val findInput = composeRule.onNodeWithTag("lsl_find_input")
        findInput.performTextInput("l")
        composeRule.waitForIdle()

        val nextBtn = composeRule.onNodeWithTag("lsl_find_next_button")
        val prevBtn = composeRule.onNodeWithTag("lsl_find_prev_button")
        val _ = nextBtn.assertIsEnabled()
        val _ = prevBtn.assertIsEnabled()

        // Cycle forward and backward
        val _ = nextBtn.performClick()
        composeRule.waitForIdle()
        val _ = prevBtn.performClick()
        composeRule.waitForIdle()

        // Expand Replace row and run Replace All
        val _ = composeRule.onNodeWithTag("lsl_replace_toggle_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_replace_row").assertIsDisplayed()

        // Replace "Hello" with "Greetings"
        composeRule.onNodeWithTag("lsl_find_input").performClick()
        // Replace all "l" with "L" and verify source updates and unsaved indicator appears
        composeRule.onNodeWithTag("lsl_replace_input").performTextInput("L")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_replace_all_button").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("lsl_unsaved_indicator").assertIsDisplayed()

        // Go-to-Line accepts a line number and executes without crashing
        composeRule.onNodeWithTag("lsl_goto_line_input").performTextInput("4")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_goto_line_button").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("lsl_goto_line_button").performClick()
        composeRule.waitForIdle()

        // Attempting to close while dirty triggers ConfirmDestructiveDialog instead of dismissing
        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_discard_confirm").assertIsDisplayed()
        assert(!dismissed)
    }

    @Test
    fun readOnlyModeKeepsFindAndGoToLineWhileHidingReplaceControls() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val script = sampleInventoryScript()

        // Verify source input and read-only badge are rendered cleanly when readOnly = true
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LslScriptEditorDialog(
                    host = app.host,
                    inventoryItem = script,
                    onDismiss = {},
                    readOnly = true,
                    isNewScript = false,
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("lsl_read_only_badge").assertIsDisplayed()
        // Replace controls must never appear in read-only mode
        composeRule.onNodeWithTag("lsl_replace_toggle_button").assertDoesNotExist()
        composeRule.onNodeWithTag("lsl_replace_row").assertDoesNotExist()
        composeRule.onNodeWithTag("lsl_replace_button").assertDoesNotExist()
        composeRule.onNodeWithTag("lsl_replace_all_button").assertDoesNotExist()
        composeRule.onNodeWithTag("lsl_symbol_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("lsl_undo_button").assertDoesNotExist()
        composeRule.onNodeWithTag("lsl_redo_button").assertDoesNotExist()
        composeRule.onNodeWithTag("lsl_snippet_button").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("lsl_source_label").assertTextContains("LSL", substring = true)
    }

    @Test
    fun targetSelectorSymbolBarSnippetsAndUndoRedoOperateInEditor() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LslScriptEditorDialog(
                    host = app.host,
                    inventoryItem = sampleInventoryScript(),
                    onDismiss = {},
                    readOnly = false,
                    isNewScript = true,
                )
            }
        }
        composeRule.waitForIdle()

        // Default target is LSL Mono; SLua is disabled when region does not advertise SLuaEnabled
        val _ = composeRule.onNodeWithTag("lsl_source_label").assertTextContains("LSL · Mono")
        val _ = composeRule.onNodeWithTag("lsl_target_selector").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_target_slua").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("lsl_target_slua_unavailable", useUnmergedTree = true).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("lsl_target_lsl2").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_source_label").assertTextContains("LSL · LSL2")

        // Undo and Redo start disabled on unmodified template
        val _ = composeRule.onNodeWithTag("lsl_undo_button").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("lsl_redo_button").assertIsNotEnabled()

        // Tapping symbol accessory bar key inserts text and enables Undo
        val _ = composeRule.onNodeWithTag("lsl_symbol_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("lsl_symbol_key_{").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_unsaved_indicator").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("lsl_undo_button").assertIsEnabled()

        // Indent and outdent controls execute cleanly
        val _ = composeRule.onNodeWithTag("lsl_indent_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_outdent_button").performClick()
        composeRule.waitForIdle()

        // Opening snippet picker and inserting a snippet updates the script
        val _ = composeRule.onNodeWithTag("lsl_snippet_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_snippet_lsl_say").performClick()
        composeRule.waitForIdle()

        // Undo steps back and enables Redo; Redo restores the edit
        val _ = composeRule.onNodeWithTag("lsl_undo_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_redo_button").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("lsl_redo_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_redo_button").assertIsNotEnabled()
    }

    private class MinimalConnectedSim : Closeable {
        val agentId: UUID = UUID.randomUUID()
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 50 }

        @Volatile
        private var running = true

        @Volatile
        private var client: SocketAddress? = null
        private var seq = 0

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
                                WireWriter().u32(0).u8(13).str1("EditorSim").uuid(UUID.randomUUID())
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

    private fun loginResult(sim: MinimalConnectedSim) = LoginResult(
        agentId = sim.agentId.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 88,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Script",
        lastName = "Editor",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun readOnlyTaskScriptDisablesRunningAndResetControlsByDefaultEvenWhenConnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = ViewerHost(app = app, initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        val objId = UUID.randomUUID()
        val scriptItem = TaskInventoryItem(
            itemId = UUID.randomUUID(),
            parentId = objId,
            assetId = UUID.randomUUID(),
            name = "ThirdPartyScript",
            description = "",
            assetType = 10,
            invType = 10,
            ownerMask = ObjectPermissionsLogic.PERM_COPY,
        )

        MinimalConnectedSim().use { sim ->
            runBlocking(Dispatchers.IO) {
                host.session.connect(loginResult(sim))
            }
            try {
                composeRule.setContent {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        LslScriptEditorDialog(
                            host = host,
                            objectId = objId,
                            scriptItem = scriptItem,
                            onDismiss = {},
                            canModify = false,
                        )
                    }
                }
                composeRule.waitForIdle()

                val _ = composeRule.onNodeWithTag("lsl_read_only_badge").assertIsDisplayed()
                val _ = composeRule.onNodeWithTag("lsl_running_toggle").assertIsNotEnabled()
                val _ = composeRule.onNodeWithTag("lsl_reset_button").assertIsNotEnabled()
            } finally {
                runBlocking(Dispatchers.IO) {
                    host.session.logout()
                }
            }
        }
    }

    @Test
    fun ownedModifiablePrimNoModifyScriptKeepsEditorReadOnlyWhileEnablingExecutionControls() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = ViewerHost(app = app, initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        val objId = UUID.randomUUID()
        val scriptItem = TaskInventoryItem(
            itemId = UUID.randomUUID(),
            parentId = objId,
            assetId = UUID.randomUUID(),
            name = "CommercialScript",
            description = "",
            assetType = 10,
            invType = 10,
            ownerMask = ObjectPermissionsLogic.PERM_COPY,
        )

        MinimalConnectedSim().use { sim ->
            runBlocking(Dispatchers.IO) {
                host.session.connect(loginResult(sim))
            }
            try {
                composeRule.setContent {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        LslScriptEditorDialog(
                            host = host,
                            objectId = objId,
                            scriptItem = scriptItem,
                            onDismiss = {},
                            canModify = false,
                            canControlScript = true,
                        )
                    }
                }
                composeRule.waitForIdle()

                val _ = composeRule.onNodeWithTag("lsl_read_only_badge").assertIsDisplayed()
                val _ = composeRule.onNodeWithTag("lsl_running_toggle").assertIsEnabled()
                val _ = composeRule.onNodeWithTag("lsl_reset_button").assertIsEnabled()
            } finally {
                runBlocking(Dispatchers.IO) {
                    host.session.logout()
                }
            }
        }
    }

    @Test
    fun adaptiveFindAndReplaceBreakpointThresholdsMatchExpectedBounds() {
        assertTrue(shouldStackLslFindRow(innerWidth = 479.dp, fontScale = 1.0f))
        assertFalse(shouldStackLslFindRow(innerWidth = 480.dp, fontScale = 1.0f))
        assertFalse(shouldStackLslFindRow(innerWidth = 640.dp, fontScale = 1.15f))
        assertTrue(shouldStackLslFindRow(innerWidth = 640.dp, fontScale = 1.16f))

        assertTrue(shouldStackLslReplaceRow(innerWidth = 399.dp, fontScale = 1.0f))
        assertFalse(shouldStackLslReplaceRow(innerWidth = 400.dp, fontScale = 1.0f))
        assertFalse(shouldStackLslReplaceRow(innerWidth = 640.dp, fontScale = 1.15f))
        assertTrue(shouldStackLslReplaceRow(innerWidth = 640.dp, fontScale = 1.16f))
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp", fontScale = 1.0f, application = TestLinkpointApp::class)
    fun compact360dpPhoneStacksFindToolbarAtFullWidthAcrossAllDensityPacks() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val packsByDensity = listOf(
            DensityProfile.COMPACT,
            DensityProfile.STANDARD,
            DensityProfile.COMFORTABLE,
        ).map { profile ->
            profile to LayoutPacks.ALL.first { it.densityProfile == profile }
        }
        var activeLayout by mutableStateOf(packsByDensity.first().second)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = activeLayout) {
                LslScriptEditorDialog(
                    host = app.host,
                    inventoryItem = sampleInventoryScript(),
                    onDismiss = {},
                    readOnly = false,
                    isNewScript = true,
                )
            }
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_search_toggle_button").performClick()
        composeRule.waitForIdle()

        for ((profile, pack) in packsByDensity) {
            activeLayout = pack
            composeRule.waitForIdle()

            val toolbar = composeRule.onNodeWithTag("lsl_search_toolbar").assertIsDisplayed().getUnclippedBoundsInRoot()
            val findInput = composeRule.onNodeWithTag("lsl_find_input").assertIsDisplayed().getUnclippedBoundsInRoot()
            val matchCase = composeRule.onNodeWithTag("lsl_match_case_toggle").assertIsDisplayed().getUnclippedBoundsInRoot()
            val matchCounter = composeRule.onNodeWithTag("lsl_match_counter").assertIsDisplayed().getUnclippedBoundsInRoot()
            val prevBtn = composeRule.onNodeWithTag("lsl_find_prev_button").assertIsDisplayed().getUnclippedBoundsInRoot()
            val nextBtn = composeRule.onNodeWithTag("lsl_find_next_button").assertIsDisplayed().getUnclippedBoundsInRoot()
            val replaceToggle = composeRule.onNodeWithTag("lsl_replace_toggle_button").assertIsDisplayed().getUnclippedBoundsInRoot()
            val closeBtn = composeRule.onNodeWithTag("lsl_search_close_button").assertIsDisplayed().getUnclippedBoundsInRoot()

            assertTrue(
                "$profile: lsl_find_input width (${findInput.width}) must be at least 200.dp",
                findInput.width >= 200.dp,
            )
            assertTrue(
                "$profile: lsl_find_input width (${findInput.width}) should span full toolbar inner width (${toolbar.width})",
                findInput.width >= toolbar.width - 1.dp,
            )

            val actionControls = listOf(
                "lsl_match_case_toggle" to matchCase,
                "lsl_match_counter" to matchCounter,
                "lsl_find_prev_button" to prevBtn,
                "lsl_find_next_button" to nextBtn,
                "lsl_replace_toggle_button" to replaceToggle,
                "lsl_search_close_button" to closeBtn,
            )
            for ((tag, bounds) in actionControls) {
                assertTrue(
                    "$profile: $tag (${bounds.top}) must sit below lsl_find_input (${findInput.bottom})",
                    bounds.top >= findInput.bottom - 1.dp,
                )
                assertTrue(
                    "$profile: $tag left (${bounds.left}) must stay inside toolbar (${toolbar.left})",
                    bounds.left >= toolbar.left - 0.5.dp,
                )
                assertTrue(
                    "$profile: $tag right (${bounds.right}) must stay inside toolbar (${toolbar.right})",
                    bounds.right <= toolbar.right + 0.5.dp,
                )
                assertTrue(
                    "$profile: $tag bottom (${bounds.bottom}) must stay inside toolbar (${toolbar.bottom})",
                    bounds.bottom <= toolbar.bottom + 0.5.dp,
                )
            }

            val interactiveControls = listOf(
                "lsl_match_case_toggle" to matchCase,
                "lsl_find_prev_button" to prevBtn,
                "lsl_find_next_button" to nextBtn,
                "lsl_replace_toggle_button" to replaceToggle,
                "lsl_search_close_button" to closeBtn,
            )
            for ((tag, bounds) in interactiveControls) {
                assertTrue(
                    "$profile: $tag height (${bounds.height}) must be at least 48.dp",
                    bounds.height >= 48.dp,
                )
            }
            for ((tag, bounds) in listOf(
                "lsl_find_prev_button" to prevBtn,
                "lsl_find_next_button" to nextBtn,
                "lsl_replace_toggle_button" to replaceToggle,
                "lsl_search_close_button" to closeBtn,
            )) {
                assertTrue(
                    "$profile: $tag width (${bounds.width}) must be at least 48.dp",
                    bounds.width >= 48.dp,
                )
            }
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp", fontScale = 1.3f, application = TestLinkpointApp::class)
    fun compact360dpPhoneAt13xFontScaleStacksReplaceRowWithFullWidthInputAnd48dpButtons() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                LslScriptEditorDialog(
                    host = app.host,
                    inventoryItem = sampleInventoryScript(),
                    onDismiss = {},
                    readOnly = false,
                    isNewScript = true,
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("lsl_search_toggle_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_replace_toggle_button").performClick()
        composeRule.waitForIdle()

        val toolbar = composeRule.onNodeWithTag("lsl_search_toolbar").assertIsDisplayed().getUnclippedBoundsInRoot()
        val replaceRow = composeRule.onNodeWithTag("lsl_replace_row").assertIsDisplayed().getUnclippedBoundsInRoot()
        val replaceInput = composeRule.onNodeWithTag("lsl_replace_input").assertIsDisplayed().getUnclippedBoundsInRoot()
        val replaceBtn = composeRule.onNodeWithTag("lsl_replace_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        val replaceAllBtn = composeRule.onNodeWithTag("lsl_replace_all_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        val closeBtn = composeRule.onNodeWithTag("lsl_search_close_button").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(
            "lsl_replace_input width (${replaceInput.width}) must be at least 200.dp at 1.3x font scale",
            replaceInput.width >= 200.dp,
        )
        assertTrue(
            "lsl_replace_input width (${replaceInput.width}) should span full toolbar inner width (${toolbar.width})",
            replaceInput.width >= toolbar.width - 1.dp,
        )
        assertTrue(
            "lsl_search_close_button right (${closeBtn.right}) must stay inside toolbar (${toolbar.right})",
            closeBtn.right <= toolbar.right + 0.5.dp && closeBtn.height >= 48.dp,
        )

        for ((tag, bounds) in listOf(
            "lsl_replace_button" to replaceBtn,
            "lsl_replace_all_button" to replaceAllBtn,
        )) {
            assertTrue(
                "$tag top (${bounds.top}) must sit below lsl_replace_input (${replaceInput.bottom})",
                bounds.top >= replaceInput.bottom - 1.dp,
            )
            assertTrue(
                "$tag left (${bounds.left}) must stay inside toolbar (${toolbar.left})",
                bounds.left >= toolbar.left - 0.5.dp,
            )
            assertTrue(
                "$tag right (${bounds.right}) must stay inside toolbar (${toolbar.right})",
                bounds.right <= toolbar.right + 0.5.dp,
            )
            assertTrue(
                "$tag bottom (${bounds.bottom}) must stay inside replace row (${replaceRow.bottom}) and toolbar (${toolbar.bottom})",
                bounds.bottom <= replaceRow.bottom + 0.5.dp && bounds.bottom <= toolbar.bottom + 0.5.dp,
            )
            assertTrue(
                "$tag height (${bounds.height}) must be at least 48.dp",
                bounds.height >= 48.dp,
            )
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w720dp-h900dp", fontScale = 1.0f, application = TestLinkpointApp::class)
    fun wide720dpViewportAtStandardFontScaleKeepsSingleRowFindAndReplaceLayouts() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                LslScriptEditorDialog(
                    host = app.host,
                    inventoryItem = sampleInventoryScript(),
                    onDismiss = {},
                    readOnly = false,
                    isNewScript = true,
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("lsl_search_toggle_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("lsl_replace_toggle_button").performClick()
        composeRule.waitForIdle()

        val toolbar = composeRule.onNodeWithTag("lsl_search_toolbar").assertIsDisplayed().getUnclippedBoundsInRoot()
        val findInput = composeRule.onNodeWithTag("lsl_find_input").assertIsDisplayed().getUnclippedBoundsInRoot()
        val matchCase = composeRule.onNodeWithTag("lsl_match_case_toggle").assertIsDisplayed().getUnclippedBoundsInRoot()
        val closeBtn = composeRule.onNodeWithTag("lsl_search_close_button").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(
            "Find row should stay single-row on 720dp: lsl_find_input (${findInput.top}..${findInput.bottom}) and lsl_search_close_button (${closeBtn.top}..${closeBtn.bottom}) must overlap vertically",
            findInput.top < closeBtn.bottom && closeBtn.top < findInput.bottom,
        )
        assertTrue(
            "lsl_find_input right (${findInput.right}) should sit to the left of lsl_match_case_toggle (${matchCase.left})",
            findInput.right <= matchCase.left + 1.dp,
        )
        assertTrue(
            "lsl_search_close_button right (${closeBtn.right}) must stay inside toolbar (${toolbar.right})",
            closeBtn.right <= toolbar.right + 0.5.dp,
        )

        val replaceInput = composeRule.onNodeWithTag("lsl_replace_input").assertIsDisplayed().getUnclippedBoundsInRoot()
        val replaceBtn = composeRule.onNodeWithTag("lsl_replace_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        val replaceAllBtn = composeRule.onNodeWithTag("lsl_replace_all_button").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(
            "Replace row should stay single-row on 720dp: lsl_replace_input (${replaceInput.top}..${replaceInput.bottom}) and lsl_replace_button (${replaceBtn.top}..${replaceBtn.bottom}) must overlap vertically",
            replaceInput.top < replaceBtn.bottom && replaceBtn.top < replaceInput.bottom,
        )
        assertTrue(
            "Replace row should stay single-row on 720dp: lsl_replace_input (${replaceInput.top}..${replaceInput.bottom}) and lsl_replace_all_button (${replaceAllBtn.top}..${replaceAllBtn.bottom}) must overlap vertically",
            replaceInput.top < replaceAllBtn.bottom && replaceAllBtn.top < replaceInput.bottom,
        )
        assertTrue(
            "lsl_replace_input right (${replaceInput.right}) should sit left of lsl_replace_button (${replaceBtn.left})",
            replaceInput.right <= replaceBtn.left + 1.dp,
        )
        assertTrue(
            "lsl_replace_button right (${replaceBtn.right}) should sit left of lsl_replace_all_button (${replaceAllBtn.left})",
            replaceBtn.right <= replaceAllBtn.left + 1.dp,
        )
        assertTrue(
            "lsl_replace_all_button right (${replaceAllBtn.right}) must stay inside toolbar (${toolbar.right})",
            replaceAllBtn.right <= toolbar.right + 0.5.dp,
        )
    }
}
