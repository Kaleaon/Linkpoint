package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.model.ScriptTeleportRequestEvent
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ScriptDialogInteractionUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun sampleDialog(buttons: List<String>) = ScriptDialog(
        objectId = UUID.randomUUID(),
        objectName = "Menu Kiosk",
        ownerName = "Kiosk Owner",
        message = "Choose an option",
        channel = -42,
        imageId = UUID(0, 0),
        buttons = buttons,
    )

    @Test
    fun twelveButtonDialogBuildsBottomToTopThreeColumnRowsPreservingWireIndices() {
        val labels = (0 until 12).map { "Btn $it" }
        val rows = ScriptDialogLayoutLogic.buildButtonRows(sampleDialog(labels))
        assertEquals(4, rows.size)
        assertEquals(listOf(9, 10, 11), rows[0].map { it.wireIndex })
        assertEquals(listOf(6, 7, 8), rows[1].map { it.wireIndex })
        assertEquals(listOf(3, 4, 5), rows[2].map { it.wireIndex })
        assertEquals(listOf(0, 1, 2), rows[3].map { it.wireIndex })
    }

    @Test
    fun twelveButtonDialogRendersBottomToTopAndDispatchesOriginalWireIndex() {
        val labels = (0 until 12).map { "Btn $it" }
        val dialog = sampleDialog(labels)
        val clickedIndices = mutableListOf<Int>()
        val worldInput = WorldInputController()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScriptDialogInteractionContent(
                    dialog = dialog,
                    worldInput = worldInput,
                    isConnected = true,
                    onSelectButton = { clickedIndices += it },
                    onSubmitText = { false },
                )
            }
        }

        // Row 0 (top) holds indices 9, 10, 11 and row 3 (bottom) holds indices 0, 1, 2.
        val topRowTop = composeRule.onNodeWithTag("script_dialog_button_9").fetchSemanticsNode().boundsInRoot.top
        val bottomRowTop = composeRule.onNodeWithTag("script_dialog_button_0").fetchSemanticsNode().boundsInRoot.top
        assertTrue(
            "Top row (index 9) must appear above bottom row (index 0): top=$topRowTop, bottom=$bottomRowTop",
            topRowTop < bottomRowTop,
        )

        val _ = composeRule.onNodeWithTag("script_dialog_button_11").performClick()
        val _ = composeRule.onNodeWithTag("script_dialog_button_0").performClick()
        val _ = composeRule.onNodeWithTag("script_dialog_button_5").performClick()
        assertEquals(listOf(11, 0, 5), clickedIndices)
    }

    @Test
    fun textBoxByteStateAllowsZeroThroughMaxBytesAndRejectsOverLimit() {
        assertTrue(ScriptTextBoxByteState(byteCount = 0).canSubmit)
        assertTrue(ScriptTextBoxByteState(byteCount = 1).canSubmit)
        assertTrue(ScriptTextBoxByteState(byteCount = ScriptDialog.MAX_REPLY_BYTES).canSubmit)
        assertFalse(ScriptTextBoxByteState(byteCount = ScriptDialog.MAX_REPLY_BYTES + 1).canSubmit)
        assertTrue(ScriptTextBoxByteState(byteCount = ScriptDialog.MAX_REPLY_BYTES + 1).isOverLimit)
    }

    @Test
    fun textBoxAllowsEmptySubmissionViaButtonAndImeSend() {
        val dialog = sampleDialog(listOf(ScriptDialog.TEXT_BOX_MARKER))
        val submitted = mutableListOf<String>()
        val worldInput = WorldInputController()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScriptDialogInteractionContent(
                    dialog = dialog,
                    worldInput = worldInput,
                    isConnected = true,
                    onSelectButton = {},
                    onSubmitText = { text ->
                        submitted += text
                        true
                    },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("script_dialog_textbox_submit").assertIsEnabled().performClick()
        composeRule.onNodeWithTag("script_dialog_textbox_input").performImeAction()
        assertEquals(listOf("", ""), submitted)
    }

    @Test
    fun textBoxCountsMultiByteUtf8DisablesSubmitOver254BytesAndShowsInlineError() {
        val dialog = sampleDialog(listOf(ScriptDialog.TEXT_BOX_MARKER))
        val submitted = mutableListOf<String>()
        val worldInput = WorldInputController()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScriptDialogInteractionContent(
                    dialog = dialog,
                    worldInput = worldInput,
                    isConnected = true,
                    onSelectButton = {},
                    onSubmitText = { text ->
                        submitted += text
                        true
                    },
                )
            }
        }

        // Empty input enables submit and shows 0 / 254 bytes.
        val _ = composeRule.onNodeWithTag("script_dialog_textbox_submit").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("script_dialog_textbox_byte_counter", useUnmergedTree = true)
            .assertTextContains("0 / 254 bytes")

        // 63 four-byte emoji = 252 UTF-8 bytes -> valid and enabled.
        val sixtyThreeEmoji = "\uD83D\uDE00".repeat(63)
        assertEquals(252, sixtyThreeEmoji.toByteArray(Charsets.UTF_8).size)
        composeRule.onNodeWithTag("script_dialog_textbox_input").performTextInput(sixtyThreeEmoji)
        val _ = composeRule.onNodeWithTag("script_dialog_textbox_byte_counter", useUnmergedTree = true)
            .assertTextContains("252 / 254 bytes")
        val _ = composeRule.onNodeWithTag("script_dialog_textbox_submit").assertIsEnabled()

        // Adding 1 more 4-byte emoji = 256 UTF-8 bytes -> over 254-byte limit, disabled + inline error.
        composeRule.onNodeWithTag("script_dialog_textbox_input").performTextInput("\uD83D\uDE00")
        val _ = composeRule.onNodeWithTag("script_dialog_textbox_byte_counter", useUnmergedTree = true)
            .assertTextContains("256 / 254 bytes")
        val _ = composeRule.onNodeWithTag("script_dialog_textbox_submit").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("script_dialog_textbox_error", useUnmergedTree = true)
            .assertIsDisplayed()
        assertTrue(submitted.isEmpty())
    }

    @Test
    fun disconnectedEmptyTextBoxStillDisablesSubmit() {
        val dialog = sampleDialog(listOf(ScriptDialog.TEXT_BOX_MARKER))
        val worldInput = WorldInputController()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScriptDialogInteractionContent(
                    dialog = dialog,
                    worldInput = worldInput,
                    isConnected = false,
                    onSelectButton = {},
                    onSubmitText = { false },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("script_dialog_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("script_dialog_textbox_submit").assertIsNotEnabled()
    }

    @Test
    fun disconnectedScriptDialogShowsReconnectingBannerAndDisablesControls() {
        val dialog = sampleDialog(listOf("Yes", "No"))
        val worldInput = WorldInputController()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScriptDialogInteractionContent(
                    dialog = dialog,
                    worldInput = worldInput,
                    isConnected = false,
                    onSelectButton = {},
                    onSubmitText = { false },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("script_dialog_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("script_dialog_button_0").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("script_dialog_button_1").assertIsNotEnabled()
    }

    @Test
    fun viewerHostRoutesScriptTeleportRequestToPendingMapDestinationAndMapTab() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.consumePendingMapDestination()

        host.handleScriptTeleportRequest(
            ScriptTeleportRequestEvent(
                objectName = "Venue Map Kiosk",
                simName = "Da Boom",
                x = 128,
                y = 64,
                z = 25,
            ),
        )

        val dest = host.pendingMapDestination.value
        assertEquals("Da Boom", dest?.region)
        assertEquals(128, dest?.x)
        assertEquals(64, dest?.y)
        assertEquals(25, dest?.z)
        assertEquals("MAP", host.activeAppTab.value)
        assertEquals("MAP", host.pendingTabNavigation.value?.second)
    }

    @Test
    fun dialogOfferAndPermissionCallbacksGuardDisconnectedSessionWithoutThrowing() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        assertFalse(session.isConnected())

        val dialog = sampleDialog(listOf("Open"))
        val textBox = sampleDialog(listOf(ScriptDialog.TEXT_BOX_MARKER))
        val offer = PendingOffer.Lure(UUID.randomUUID(), "Alex", "Join me")
        val permission = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Dance Ball",
            objectOwner = "Owner",
            questions = ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION,
        )

        val notices = mutableListOf<String>()
        val msg = "Reconnecting"
        assertFalse(runConnectedSessionAction(session, msg, notices::add) { val _ = session.answerDialog(dialog, 0) })
        assertFalse(runConnectedSessionAction(session, msg, notices::add) { val _ = session.answerDialogText(textBox, "hi") })
        assertFalse(runConnectedSessionAction(session, msg, notices::add) { session.acceptOffer(offer) })
        assertFalse(runConnectedSessionAction(session, msg, notices::add) { session.declineOffer(offer) })
        assertFalse(runConnectedSessionAction(session, msg, notices::add) { session.answerScriptPermission(permission, true) })
        assertEquals(5, notices.size)

        // Verify both SystemDialogSheetHost and NotificationCenterUi share ScriptDialogInteractionContent
        // and guard simulator-mutating callbacks with runConnectedSessionAction.
        val sheetHostSource = readAppSource("app/linkpoint/viewer/ui/SystemDialogSheetHost.kt")
        val notifCenterSource = readAppSource("app/linkpoint/viewer/ui/NotificationCenterUi.kt")
        assertTrue(sheetHostSource.contains("ScriptDialogInteractionContent("))
        assertTrue(notifCenterSource.contains("ScriptDialogInteractionContent("))
        assertTrue(sheetHostSource.contains("runConnectedSessionAction("))
        assertTrue(notifCenterSource.contains("runConnectedSessionAction("))
    }
}
