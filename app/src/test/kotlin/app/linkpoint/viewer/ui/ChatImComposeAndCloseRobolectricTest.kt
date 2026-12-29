package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ChatUnreadState
import app.linkpoint.core.model.DirPeopleResult
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.GridSearchState
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.ChatDraftKey
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.chat.ChatIntelligenceController
import kotlinx.coroutines.flow.MutableStateFlow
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
class ChatImComposeAndCloseRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<T>
        flow.value = value
    }

    private fun setSessionSelfId(session: ViewerSession, selfId: UUID) {
        val field = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        field.isAccessible = true
        field.set(session, selfId)
    }

    @Test
    fun emptyMessagesNewMessageOpensResidentPickerAndStartsConversation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val selfId = UUID.randomUUID()
        val friendId = UUID.randomUUID()
        val nearbyId = UUID.randomUUID()
        val directoryId = UUID.randomUUID()

        setSessionSelfId(host.session, selfId)
        setSessionFlow(
            host.session,
            "_friends",
            listOf(
                Friend(id = friendId, name = "Alice Friend", online = true, rightsGiven = FriendRights.ONLINE, rightsHas = FriendRights.ONLINE),
                Friend(id = selfId, name = "Self Avatar", online = true, rightsGiven = 0, rightsHas = 0),
            ),
        )
        setSessionFlow(
            host.session,
            "_nearby",
            listOf(
                NearbyAvatar(id = nearbyId, name = "Bob Nearby", x = 10, y = 10, z = 25, distance = 8.0),
            ),
        )
        setSessionFlow(
            host.session,
            "_gridSearch",
            GridSearchState(
                people = listOf(
                    DirPeopleResult(agentId = directoryId, firstName = "Cara", lastName = "Directory", online = true),
                ),
            ),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")

        composeRule.setContent {
            ChatScreen(host)
        }

        val emptyCta = composeRule.onNodeWithTag("linkpoint_state_block_primary_cta")
        val _ = emptyCta.assertIsDisplayed()
        val _ = emptyCta.assertHeightIsAtLeast(48.dp)
        val _ = emptyCta.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("im_compose_resident_sheet").assertIsDisplayed()
        val friendRow = composeRule.onNodeWithTag("im_compose_resident_row_$friendId")
        val _ = friendRow.assertIsDisplayed()
        val _ = friendRow.assertWidthIsAtLeast(48.dp)
        val _ = friendRow.assertHeightIsAtLeast(48.dp)
        val _ = friendRow.performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        val _ = friendRow.assertIsFocused()

        val nearbyRow = composeRule.onNodeWithTag("im_compose_resident_row_$nearbyId")
        val _ = nearbyRow.assertIsDisplayed()
        val _ = nearbyRow.assertWidthIsAtLeast(48.dp)
        val _ = nearbyRow.assertHeightIsAtLeast(48.dp)
        val _ = nearbyRow.performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        val _ = nearbyRow.assertIsFocused()

        composeRule.onNodeWithTag("im_compose_resident_row_$selfId").assertDoesNotExist()

        // Search query surfaces directory results too.
        composeRule.onNodeWithTag("im_compose_search_input").performTextInput("Cara")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_compose_resident_row_$directoryId").assertIsDisplayed()

        // Selecting a resident opens their 1-to-1 conversation immediately.
        val directoryRow = composeRule.onNodeWithTag("im_compose_resident_row_$directoryId")
        val _ = directoryRow.assertHeightIsAtLeast(48.dp)
        val _ = directoryRow.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("im_compose_resident_sheet").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("im_header_more_button").assertIsDisplayed()
        composeRule.onNodeWithTag("im_thread_switcher_strip").assertDoesNotExist()
        composeRule.onNodeWithTag("im_thread_chip_$directoryId").assertDoesNotExist()
        assertTrue(
            composeRule.onAllNodesWithText("Cara Directory").fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun closeFromRowChipAndHeaderRemovesThreadClearsDraftAndUnreadAndReopensOnNewerImOrLure() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val selfId = UUID.randomUUID()
        val peerA = UUID.randomUUID()
        val peerB = UUID.randomUUID()
        val sessionA = Messages.imSessionId(selfId, peerA)
        val sessionB = Messages.imSessionId(selfId, peerB)

        setSessionSelfId(host.session, selfId)
        val initialEntries = listOf(
            ChatEntry(
                id = 1L,
                kind = ChatKind.IM,
                fromId = peerA,
                fromName = "Alice Resident",
                text = "Hello Alice",
                sessionId = sessionA,
                outgoing = false,
                timestampMs = 1_000L,
            ),
            ChatEntry(
                id = 2L,
                kind = ChatKind.IM,
                fromId = peerB,
                fromName = "Bob Resident",
                text = "Hello Bob",
                sessionId = sessionB,
                outgoing = false,
                timestampMs = 2_000L,
            ),
        )
        setSessionFlow(host.session, "_chat", initialEntries)
        setSessionFlow(
            host.session,
            "_chatUnreadState",
            ChatUnreadState(imCounts = mapOf(sessionA to 3, sessionB to 1)),
        )
        host.chatDrafts.setDraft(ChatDraftKey.Im(peerA), "Unsent draft to Alice")
        host.chatDrafts.setDraft(ChatDraftKey.Im(peerB), "Unsent draft to Bob")
        host.imTarget.value = null
        host.groupTarget.value = null
        host.conferenceTarget.value = null
        host.chatTabTarget.value = null
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")

        composeRule.setContent {
            ChatScreen(host)
        }

        // Populated inbox exposes New message button and both threads.
        val headerNewMsg = composeRule.onNodeWithTag("im_inbox_new_message_button")
        val _ = headerNewMsg.assertIsDisplayed()
        val _ = headerNewMsg.assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("im_thread_row_$peerA").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("im_thread_row_$peerB").assertIsDisplayed()

        // Close peerA from its inbox row.
        val rowCloseA = composeRule.onNodeWithTag("im_thread_close_row_$peerA")
        val _ = rowCloseA.assertWidthIsAtLeast(48.dp)
        val _ = rowCloseA.assertHeightIsAtLeast(48.dp)
        val _ = rowCloseA.performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("im_thread_row_$peerA").assertDoesNotExist()
        composeRule.onNodeWithTag("im_thread_chip_$peerA").assertDoesNotExist()
        assertEquals("", host.chatDrafts.draftFor(ChatDraftKey.Im(peerA)))
        assertEquals(0, host.session.chatUnreadState.value.imCounts[sessionA] ?: 0)
        assertTrue(peerA in host.dismissedImThreads.dismissedAtMs.value)

        // Open peerB, then close it from the conversation header overflow menu and verify return to inbox.
        val _ = composeRule.onNodeWithTag("im_thread_row_$peerB").performClick()
        composeRule.waitForIdle()
        val headerMore = composeRule.onNodeWithTag("im_header_more_button")
        val _ = headerMore.assertIsDisplayed()
        val _ = headerMore.assertWidthIsAtLeast(48.dp)
        val _ = headerMore.assertHeightIsAtLeast(48.dp)
        val _ = headerMore.performClick()
        composeRule.waitForIdle()
        val headerClose = composeRule.onNodeWithTag("im_header_close_button")
        val _ = headerClose.assertIsDisplayed()
        val _ = headerClose.assertHeightIsAtLeast(48.dp)
        val _ = headerClose.performClick()
        composeRule.waitForIdle()

        assertEquals("", host.chatDrafts.draftFor(ChatDraftKey.Im(peerB)))
        assertEquals(0, host.session.chatUnreadState.value.imCounts[sessionB] ?: 0)
        val _ = composeRule.onNodeWithTag("im_empty_state").assertIsDisplayed()

        // A newer message from peerA automatically restores peerA to inbox and chip strip.
        composeRule.runOnUiThread {
            setSessionFlow(
                host.session,
                "_chat",
                initialEntries + ChatEntry(
                    id = 3L,
                    kind = ChatKind.IM,
                    fromId = peerA,
                    fromName = "Alice Resident",
                    text = "Are you still around?",
                    sessionId = sessionA,
                    outgoing = false,
                    timestampMs = 5_000L,
                ),
            )
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_thread_row_$peerA").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("im_thread_chip_$peerA").assertIsDisplayed()

        // Close peerA from the horizontal switcher chip.
        val chipCloseA = composeRule.onNodeWithTag("im_thread_close_chip_$peerA")
        val _ = chipCloseA.assertWidthIsAtLeast(48.dp)
        val _ = chipCloseA.assertHeightIsAtLeast(48.dp)
        val _ = chipCloseA.performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("im_thread_row_$peerA").assertDoesNotExist()
        composeRule.onNodeWithTag("im_thread_chip_$peerA").assertDoesNotExist()

        // A pending teleport lure from peerB automatically restores peerB.
        composeRule.runOnUiThread {
            setSessionFlow(
                host.session,
                "_offers",
                listOf(
                    PendingOffer.Lure(
                        id = UUID.randomUUID(),
                        fromName = "Bob Resident",
                        text = "Join me at Sandbox",
                        fromAgentId = peerB,
                    ),
                ),
            )
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_thread_row_$peerB").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("im_thread_chip_$peerB").assertIsDisplayed()
    }

    @Test
    fun openingUnreadImThreadTriggersCatchUpDigestBeforeClearingUnreadCount() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val sessionId = Messages.imSessionId(selfId, peerId)
        val threadKey = ChatIntelligenceController.imThreadKey(peerId.toString())

        setSessionSelfId(host.session, selfId)
        host.setChatAiDigestEnabled(true)
        host.setChatAiDigestUnreadThreshold(5)
        host.chatIntelligenceController.resetSessionState()

        val unreadEntries = (1..6).map { idx ->
            ChatEntry(
                id = idx.toLong(),
                kind = ChatKind.IM,
                fromId = peerId,
                fromName = "Alice Resident",
                text = if (idx == 3) "Meet at secondlife://Moonbay/64/64/25" else "Unread IM $idx?",
                sessionId = sessionId,
                outgoing = false,
                timestampMs = idx * 1_000L,
            )
        }
        setSessionFlow(host.session, "_chat", unreadEntries)
        setSessionFlow(
            host.session,
            "_chatUnreadState",
            ChatUnreadState(imCounts = mapOf(sessionId to 6)),
        )
        host.imTarget.value = null
        host.groupTarget.value = null
        host.conferenceTarget.value = null
        host.chatTabTarget.value = null
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")

        composeRule.setContent {
            ChatScreen(host)
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("im_thread_row_$peerId").performClick()
        composeRule.waitForIdle()
        val unreadAfter = host.session.chatUnreadState.value.imCounts[sessionId] ?: 0
        val digestState = host.chatIntelligenceController.digestStates.value[threadKey]
        assertEquals("Expected unread count to be cleared after ImUnreadCaptureEffect", 0, unreadAfter)
        assertTrue(
            "Expected catch-up digest to be triggered when opening unread IM thread, digestStates=${host.chatIntelligenceController.digestStates.value}, unreadAfter=$unreadAfter",
            digestState != null,
        )
    }
}
