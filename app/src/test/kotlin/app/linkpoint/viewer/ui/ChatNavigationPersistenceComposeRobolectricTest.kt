package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ChatNavigationPersistenceComposeRobolectricTest {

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
    fun openImAndGroupThreadsAndTranscriptSearchSurviveSubTabAndDestinationSwitches() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.chatNavigationState.clearAll()

        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        setSessionSelfId(host.session, selfId)
        setSessionFlow(
            host.session,
            "_chat",
            listOf(
                ChatEntry(
                    id = 1L,
                    kind = ChatKind.LOCAL,
                    fromId = peerId,
                    fromName = "Elena Vance",
                    text = "Meet at Cordova",
                    timestampMs = 1000L,
                ),
                ChatEntry(
                    id = 2L,
                    kind = ChatKind.LOCAL,
                    fromId = selfId,
                    fromName = "You",
                    text = "Heading to Cordova now",
                    timestampMs = 2000L,
                    outgoing = true,
                ),
                ChatEntry(
                    id = 3L,
                    kind = ChatKind.IM,
                    fromId = peerId,
                    fromName = "Elena Vance",
                    text = "Teleport to Cordova",
                    timestampMs = 3000L,
                    sessionId = Messages.imSessionId(selfId, peerId),
                ),
            ),
        )
        setSessionFlow(
            host.session,
            "_groups",
            listOf(GroupInfo(id = groupId, name = "Builders Collective", acceptNotices = true)),
        )
        setSessionFlow(host.session, "_activeGroupSessions", setOf(groupId))
        setSessionFlow(
            host.session,
            "_groupChat",
            mapOf(
                groupId to listOf(
                    GroupChatEntry(
                        id = 10L,
                        groupId = groupId,
                        fromId = peerId,
                        fromName = "Elena Vance",
                        text = "Cordova build meeting",
                        timestampMs = 4000L,
                    ),
                ),
            ),
        )

        var showChatScreen by mutableStateOf(true)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "local")

        composeRule.setContent {
            if (showChatScreen) {
                ChatScreen(host)
            }
        }
        composeRule.waitForIdle()

        // 1. Open Local transcript search, type query, select older match (1 / 2).
        val _ = composeRule.onNodeWithTag("local_chat_search_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("local_chat_search_input").performTextInput("Cordova")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("local_chat_search_prev").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("local_chat_search_counter").assertTextContains("1 / 2")

        // 2. Switch to IM tab, open Elena's IM thread, and open IM transcript search.
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_thread_row_$peerId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_search_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("im_search_input").performTextInput("Teleport")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_search_counter").assertTextContains("1 / 1")

        // 3. Switch to Group tab and open Builders Collective.
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_chat_item_$groupId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_session_view").assertIsDisplayed()

        // 4. Unmount ChatScreen (simulating navigation to World/People/Inventory) and remount.
        showChatScreen = false
        composeRule.waitForIdle()
        showChatScreen = true
        composeRule.waitForIdle()

        // Group thread is still open directly without returning to group list.
        val _ = composeRule.onNodeWithTag("group_session_view").assertIsDisplayed()

        // Switching back to IM restores Elena's open IM thread and its transcript search query.
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_search_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("im_search_input").assertTextContains("Teleport")
        val _ = composeRule.onNodeWithTag("im_search_counter").assertTextContains("1 / 1")

        // Switching back to Local restores Local transcript search with exact 1 / 2 match.
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "local")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("local_chat_search_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("local_chat_search_input").assertTextContains("Cordova")
        val _ = composeRule.onNodeWithTag("local_chat_search_counter").assertTextContains("1 / 2")

        // Closing Local search explicitly clears it.
        val _ = composeRule.onNodeWithTag("local_chat_search_close").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("local_chat_search_bar").fetchSemanticsNodes().size)
    }

    @Test
    fun groupFiltersInboxFilterAndConferenceThreadSurviveNavigationAndResetOnClearAll() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.chatNavigationState.clearAll()

        val selfId = UUID.randomUUID()
        val aliceId = UUID.randomUUID()
        val confId = UUID.randomUUID()
        val groupA = UUID.randomUUID()
        val groupB = UUID.randomUUID()
        setSessionSelfId(host.session, selfId)
        setSessionFlow(
            host.session,
            "_chat",
            listOf(
                ChatEntry(
                    id = 20L,
                    kind = ChatKind.IM,
                    fromId = aliceId,
                    fromName = "Alice Builder",
                    text = "Ready to test",
                    timestampMs = 5000L,
                    sessionId = Messages.imSessionId(selfId, aliceId),
                ),
            ),
        )
        setSessionFlow(
            host.session,
            "_conferenceSessions",
            mapOf(
                confId to ConferenceSession(
                    sessionId = confId,
                    title = "Build Review",
                    participantIds = setOf(selfId, aliceId),
                    startedAtMs = 6000L,
                ),
            ),
        )
        setSessionFlow(
            host.session,
            "_conferenceChat",
            mapOf(
                confId to listOf(
                    ConferenceChatEntry(
                        id = 21L,
                        sessionId = confId,
                        fromId = aliceId,
                        fromName = "Alice Builder",
                        text = "Conference message",
                        timestampMs = 6100L,
                    ),
                ),
            ),
        )
        setSessionFlow(
            host.session,
            "_groups",
            listOf(
                GroupInfo(id = groupA, name = "Alpha Builders", acceptNotices = true),
                GroupInfo(id = groupB, name = "Zeta Explorers", acceptNotices = true),
            ),
        )

        var showChatScreen by mutableStateOf(true)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")

        composeRule.setContent {
            if (showChatScreen) {
                ChatScreen(host)
            }
        }
        composeRule.waitForIdle()

        // Filter group list and switch sort mode.
        composeRule.onNodeWithTag("group_chat_search_input").performTextInput("Alpha")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_chat_sort_chip_alphabetical").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_chat_item_$groupA").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("group_chat_item_$groupB").fetchSemanticsNodes().size)

        // Switch to IM tab, filter inbox, then open conference thread.
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("im_inbox_search_input").performTextInput("Build")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("conference_thread_row_$confId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("conference_search_button").assertIsDisplayed()

        // Unmount and remount ChatScreen.
        showChatScreen = false
        composeRule.waitForIdle()
        showChatScreen = true
        composeRule.waitForIdle()

        // Conference thread is restored.
        val _ = composeRule.onNodeWithTag("conference_search_button").assertIsDisplayed()
        assertEquals(confId, host.chatNavigationState.state.value.activeConferenceId)

        // Switching back to Groups restores group search query and sort mode.
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_chat_search_input").assertTextContains("Alpha")
        assertEquals(GroupListSortMode.ALPHABETICAL, host.chatNavigationState.state.value.groupSortMode)
        val _ = composeRule.onNodeWithTag("group_chat_item_$groupA").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("group_chat_item_$groupB").fetchSemanticsNodes().size)

        // Clearing state (as on user-initiated logout) resets open threads and filters.
        host.chatNavigationState.clearAll()
        composeRule.waitForIdle()
        assertNull(host.chatNavigationState.state.value.activeConferenceId)
        assertEquals("", host.chatNavigationState.state.value.groupSearchQuery)
        assertEquals(GroupListSortMode.RECENT_ACTIVITY, host.chatNavigationState.state.value.groupSortMode)
        val _ = composeRule.onNodeWithTag("group_chat_item_$groupB").assertIsDisplayed()
    }
}
