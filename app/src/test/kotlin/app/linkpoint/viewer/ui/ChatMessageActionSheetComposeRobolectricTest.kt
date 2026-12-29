package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ChatMessageActionSheetComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun actionSheetShowsSendImDirectlyBelowOpenProfileAndInvokesCallbackAndDismiss() {
        val peerId = UUID.randomUUID()
        var sentIm: Pair<UUID, String>? = null
        var dismissed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChatMessageActionSheet(
                    target = ChatMessageActionTarget(
                        messageId = 1L,
                        senderId = peerId,
                        senderName = "Alice Resident",
                        bodyText = "Hello there",
                        isOutgoing = false,
                        isObject = false,
                        canBlock = true,
                        isMuted = false,
                        canSendIm = true,
                    ),
                    onDismiss = { dismissed = true },
                    onOpenProfile = { _, _ -> },
                    onCopyMessage = {},
                    onToggleBlock = { _, _, _, _ -> },
                    onSendIm = { id, name -> sentIm = id to name },
                )
            }
        }

        val profileNode = composeRule.onNodeWithTag("chat_message_action_profile")
        val sendImNode = composeRule.onNodeWithTag("chat_message_action_send_im")
        val copyNode = composeRule.onNodeWithTag("chat_message_action_copy")

        val _ = profileNode.assertIsDisplayed()
        val _ = sendImNode.assertIsDisplayed()
        val _ = sendImNode.assertTextContains("Send IM")
        val _ = copyNode.assertIsDisplayed()

        val profileBounds = profileNode.getUnclippedBoundsInRoot()
        val sendImBounds = sendImNode.getUnclippedBoundsInRoot()
        val copyBounds = copyNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Send IM should appear below Open Profile",
            sendImBounds.top >= profileBounds.bottom,
        )
        assertTrue(
            "Send IM should appear above Copy Message",
            copyBounds.top >= sendImBounds.bottom,
        )

        val _ = sendImNode.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(peerId to "Alice Resident", sentIm)
        assertTrue("Tapping Send IM must dismiss the sheet", dismissed)
    }

    @Test
    fun actionSheetHidesSendImWhenDisabledOrCallbackOmitted() {
        val peerId = UUID.randomUUID()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChatMessageActionSheet(
                    target = ChatMessageActionTarget(
                        messageId = 2L,
                        senderId = peerId,
                        senderName = "Alice Resident",
                        bodyText = "Hello there",
                        isOutgoing = false,
                        isObject = false,
                        canBlock = true,
                        isMuted = false,
                        canSendIm = false,
                    ),
                    onDismiss = {},
                    onOpenProfile = { _, _ -> },
                    onCopyMessage = {},
                    onToggleBlock = { _, _, _, _ -> },
                    onSendIm = { _, _ -> },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("chat_message_action_profile").assertExists()
        composeRule.onNodeWithTag("chat_message_action_send_im").assertDoesNotExist()
    }

    @Test
    fun transcriptListShowsSendImOnlyForIncomingResidentMessagesWhenWired() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val objectId = UUID.randomUUID()
        var sentIm: Pair<UUID, String>? = null

        val messages = listOf(
            ChatEntry(
                id = 10L,
                kind = ChatKind.LOCAL,
                fromId = peerId,
                fromName = "Alice Resident",
                text = "Incoming resident line",
                outgoing = false,
                timestampMs = 1_000L,
            ).toTranscriptMessage(),
            ChatEntry(
                id = 11L,
                kind = ChatKind.LOCAL,
                fromId = selfId,
                fromName = "Me",
                text = "Outgoing self line",
                outgoing = true,
                timestampMs = 2_000L,
            ).toTranscriptMessage(),
            ChatEntry(
                id = 12L,
                kind = ChatKind.OBJECT_IM,
                fromId = objectId,
                fromName = "Greeter Prim",
                text = "Welcome!",
                outgoing = false,
                timestampMs = 3_000L,
            ).toTranscriptMessage(),
            ChatEntry(
                id = 13L,
                kind = ChatKind.SYSTEM,
                fromId = peerId,
                fromName = "System",
                text = "Region notice",
                outgoing = false,
                timestampMs = 4_000L,
            ).toTranscriptMessage(),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                TranscriptList(
                    messages = messages,
                    emptyMessage = "Empty",
                    clipboardLabel = "Chat Message",
                    rowTestTagPrefix = "chat_message_row_",
                    selfId = selfId,
                    onOpenProfile = { _, _ -> },
                    onSendIm = { id, name -> sentIm = id to name },
                )
            }
        }

        // Incoming resident message exposes Send IM and routes callback + dismisses sheet.
        val _ = composeRule.onNodeWithTag("chat_message_row_10")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("chat_message_action_send_im")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(peerId to "Alice Resident", sentIm)
        composeRule.onNodeWithTag("chat_message_action_sheet").assertDoesNotExist()

        // Outgoing message hides Send IM.
        val _ = composeRule.onNodeWithTag("chat_message_row_11")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("chat_message_action_sheet").assertExists()
        composeRule.onNodeWithTag("chat_message_action_send_im").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("chat_message_action_copy")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Object message hides Send IM.
        val _ = composeRule.onNodeWithTag("chat_message_row_12")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("chat_message_action_sheet").assertExists()
        composeRule.onNodeWithTag("chat_message_action_send_im").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("chat_message_action_copy")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // System message hides Send IM.
        val _ = composeRule.onNodeWithTag("chat_message_row_13")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("chat_message_action_sheet").assertExists()
        composeRule.onNodeWithTag("chat_message_action_send_im").assertDoesNotExist()
    }

    @Test
    fun transcriptListOmitsSendImWhenCallbackNotProvided() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val messages = listOf(
            ChatEntry(
                id = 20L,
                kind = ChatKind.IM,
                fromId = peerId,
                fromName = "Alice Resident",
                text = "Already in IM",
                outgoing = false,
                timestampMs = 1_000L,
            ).toTranscriptMessage(),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                TranscriptList(
                    messages = messages,
                    emptyMessage = "Empty",
                    clipboardLabel = "Chat Message",
                    rowTestTagPrefix = "chat_message_row_",
                    selfId = selfId,
                    onOpenProfile = { _, _ -> },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("chat_message_row_20").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("chat_message_action_profile").assertExists()
        composeRule.onNodeWithTag("chat_message_action_send_im").assertDoesNotExist()
    }
}
