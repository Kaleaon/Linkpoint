package app.linkpoint.viewer.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Person
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import app.linkpoint.viewer.ChatDraftKey
import app.linkpoint.viewer.ChatDraftStore
import app.linkpoint.viewer.QuickReplySendFailure
import app.linkpoint.viewer.QuickReplySendResult
import app.linkpoint.viewer.QuickReplyToastCandidate
import app.linkpoint.viewer.QuickReplyToastContext
import app.linkpoint.viewer.QuickReplyToastController
import app.linkpoint.viewer.QuickReplyToastItem
import app.linkpoint.viewer.QuickReplyToastKind
import app.linkpoint.viewer.TestLinkpointApp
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class QuickReplyToastHostTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val peerId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val groupId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val confId = UUID.fromString("33333333-3333-3333-3333-333333333333")

    private fun offerToast(
        controller: QuickReplyToastController,
        kind: QuickReplyToastKind = QuickReplyToastKind.PRIVATE_IM,
        targetId: UUID? = peerId,
        conversationKey: String = when (kind) {
            QuickReplyToastKind.PRIVATE_IM -> "im:$peerId"
            QuickReplyToastKind.GROUP_IM -> "group:$groupId"
            QuickReplyToastKind.CONFERENCE_IM -> "conference:$confId"
        },
        title: String = "Ada Resident",
        text: String = "See you at the landing",
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val _ = controller.offer(
            candidate = QuickReplyToastCandidate(
                kind = kind,
                conversationKey = conversationKey,
                senderId = peerId.toString(),
                messageTimestampMs = nowMs,
            ),
            title = title,
            text = text,
            context = QuickReplyToastContext(
                nowMs = nowMs,
                appInForeground = true,
                doNotDisturb = false,
            ),
            replyTargetId = targetId,
        )
    }

    @Test
    fun `blank drafts cannot be sent`() {
        assertFalse(canSendQuickReply(""))
        assertFalse(canSendQuickReply("   "))
        assertFalse(canSendQuickReply("\n\t"))
        assertFalse(canSendQuickReply("hi", sendAvailable = false))
    }

    @Test
    fun `typed drafts can be sent`() {
        assertTrue(canSendQuickReply("hi"))
        assertTrue(canSendQuickReply("  hi there  "))
    }

    @Test
    fun `announcement is title then text for a single message`() {
        assertEquals(
            "Ada: see you at the landing",
            quickReplyAnnouncement("Ada", "see you at the landing", 1, null),
        )
    }

    @Test
    fun `announcement carries the folded count label`() {
        assertEquals(
            "Builders: meeting moved (3 new messages)",
            quickReplyAnnouncement("Builders", "meeting moved", 3, "3 new messages"),
        )
    }

    @Test
    fun `announcement drops empty parts and a missing count label`() {
        assertEquals(
            "just text",
            quickReplyAnnouncement("  ", "just text", 1, null),
        )
        assertEquals(
            "Ada: ping",
            quickReplyAnnouncement("Ada", "ping", 4, null),
        )
        assertEquals(
            "Ada: ping",
            quickReplyAnnouncement("Ada", "ping", 4, "  "),
        )
    }

    @Test
    fun `channel icons are distinct per toast kind`() {
        assertEquals(Icons.Filled.Person, quickReplyChannelIcon(QuickReplyToastKind.PRIVATE_IM))
        assertEquals(Icons.Filled.Groups, quickReplyChannelIcon(QuickReplyToastKind.GROUP_IM))
        assertEquals(Icons.Filled.Forum, quickReplyChannelIcon(QuickReplyToastKind.CONFERENCE_IM))
    }

    @Test
    fun `card renders distinct channel badges and icons for private group and conference`() {
        val controller = QuickReplyToastController()
        offerToast(controller, kind = QuickReplyToastKind.PRIVATE_IM, targetId = peerId, title = "Ada")
        offerToast(controller, kind = QuickReplyToastKind.GROUP_IM, targetId = groupId, title = "Builders")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                QuickReplyToastHost(
                    controller = controller,
                    onSend = { _, _ -> QuickReplySendResult.Sent },
                    onOpen = {},
                )
            }
        }

        composeRule.onNodeWithTag("quick_reply_channel_icon_im:$peerId").assertIsDisplayed()
        composeRule.onNodeWithTag("quick_reply_channel_badge_im:$peerId")
            .assertIsDisplayed()
            .assertTextContains("Direct IM")
        composeRule.onNodeWithTag("quick_reply_channel_icon_group:$groupId").assertIsDisplayed()
        composeRule.onNodeWithTag("quick_reply_channel_badge_group:$groupId")
            .assertIsDisplayed()
            .assertTextContains("Group")

        // Replace with conference toast to verify the third channel badge
        controller.clear()
        offerToast(controller, kind = QuickReplyToastKind.CONFERENCE_IM, targetId = confId, title = "Call")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("quick_reply_channel_icon_conference:$confId").assertIsDisplayed()
        composeRule.onNodeWithTag("quick_reply_channel_badge_conference:$confId")
            .assertIsDisplayed()
            .assertTextContains("Conference")
    }

    @Test
    fun `failed send shows polite inline error preserves draft and clears on edit or retry`() {
        val draftStore = ChatDraftStore()
        val controller = QuickReplyToastController(draftStore = draftStore)
        offerToast(controller, kind = QuickReplyToastKind.PRIVATE_IM, targetId = peerId)
        var nextResult: QuickReplySendResult = QuickReplySendFailure.TransportError("timeout")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                QuickReplyToastHost(
                    controller = controller,
                    draftStore = draftStore,
                    onSend = { _, _ -> nextResult },
                    onOpen = {},
                )
            }
        }

        val key = "im:$peerId"
        composeRule.onNodeWithTag("quick_reply_field_$key").performTextInput("On my way")
        assertEquals("On my way", draftStore.draftFor(ChatDraftKey.Im(peerId)))

        composeRule.onNodeWithTag("quick_reply_send_$key").performClick()
        composeRule.waitForIdle()

        // Card stays open with polite error and intact draft
        composeRule.onNodeWithTag("quick_reply_error_$key")
            .assertIsDisplayed()
            .assertTextContains("Could not send reply. Try again.")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertEquals("On my way", draftStore.draftFor(ChatDraftKey.Im(peerId)))
        assertEquals(1, controller.items.value.size)

        // Editing draft clears the prior error
        composeRule.onNodeWithTag("quick_reply_field_$key").performTextInput("!")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("quick_reply_error_$key").assertDoesNotExist()
        assertEquals("On my way!", draftStore.draftFor(ChatDraftKey.Im(peerId)))

        // Successful retry clears ChatDraftStore and dismisses the card
        nextResult = QuickReplySendResult.Sent
        composeRule.onNodeWithTag("quick_reply_send_$key").performClick()
        composeRule.waitForIdle()
        assertTrue(controller.items.value.isEmpty())
        assertEquals("", draftStore.draftFor(ChatDraftKey.Im(peerId)))
    }

    @Test
    fun `offline and rlva sendim unavailability disables send while allowing open and dismiss`() {
        val draftStore = ChatDraftStore()
        val controller = QuickReplyToastController(draftStore = draftStore)
        offerToast(controller, kind = QuickReplyToastKind.PRIVATE_IM, targetId = peerId)
        var openedItem: QuickReplyToastItem? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                QuickReplyToastHost(
                    controller = controller,
                    draftStore = draftStore,
                    onSend = { _, _ -> QuickReplySendResult.Sent },
                    onOpen = { item ->
                        openedItem = item
                        val _ = controller.dismiss(item.coalesceKey)
                    },
                    sendUnavailableReason = { QuickReplySendFailure.RlvaRestricted },
                )
            }
        }

        val key = "im:$peerId"
        composeRule.onNodeWithTag("quick_reply_field_$key").performTextInput("Cannot send yet")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("quick_reply_error_$key")
            .assertIsDisplayed()
            .assertTextContains("Blocked by RLVa @sendim restriction.")
        composeRule.onNodeWithTag("quick_reply_send_$key").assertIsNotEnabled()
        composeRule.onNodeWithTag("quick_reply_open_$key").assertIsEnabled()
        composeRule.onNodeWithTag("quick_reply_dismiss_$key").assertIsEnabled()

        // Tapping Open dismisses the toast while preserving the shared draft
        composeRule.onNodeWithTag("quick_reply_open_$key").performClick()
        composeRule.waitForIdle()
        assertEquals(peerId, openedItem?.replyTargetId)
        assertTrue(controller.items.value.isEmpty())
        assertEquals("Cannot send yet", draftStore.draftFor(ChatDraftKey.Im(peerId)))
    }

    @Test
    fun `horizontal swipe on card dismisses while preserving draft and text field drag does not dismiss`() {
        val draftStore = ChatDraftStore()
        val controller = QuickReplyToastController(draftStore = draftStore)
        offerToast(controller, kind = QuickReplyToastKind.GROUP_IM, targetId = groupId, title = "Builders")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                QuickReplyToastHost(
                    controller = controller,
                    draftStore = draftStore,
                    onSend = { _, _ -> QuickReplySendResult.Sent },
                    onOpen = {},
                )
            }
        }

        val key = "group:$groupId"
        composeRule.onNodeWithTag("quick_reply_field_$key").performTextInput("Keep this draft")
        composeRule.waitForIdle()

        // Horizontal drag inside ThemedTextField must not dismiss the toast
        composeRule.onNodeWithTag("quick_reply_field_$key").performTouchInput {
            swipeRight()
        }
        composeRule.waitForIdle()
        assertEquals(1, controller.items.value.size)

        // Horizontal swipe on the swipe area dismisses the card while keeping the draft
        composeRule.onNodeWithTag("quick_reply_swipe_area_$key").performTouchInput {
            swipeRight()
        }
        composeRule.waitForIdle()
        assertTrue(controller.items.value.isEmpty())
        assertEquals("Keep this draft", draftStore.draftFor(ChatDraftKey.Group(groupId)))
    }
}
