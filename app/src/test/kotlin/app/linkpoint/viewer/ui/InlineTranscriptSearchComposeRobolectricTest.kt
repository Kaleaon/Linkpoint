package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.ui.components.InlineTranscriptSearchBar
import app.linkpoint.viewer.ui.components.shouldStackInlineTranscriptSearchControls
import kotlinx.coroutines.flow.MutableStateFlow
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
class InlineTranscriptSearchComposeRobolectricTest {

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
    fun localChatInlineSearchWorksWithDiskLogsDisabledAndEnablesHandoffWhenEnabled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val selfId = UUID.randomUUID()
        setSessionSelfId(host.session, selfId)
        host.setChatLogsEnabled(false)
        setSessionFlow(
            host.session,
            "_chat",
            listOf(
                ChatEntry(id = 1L, kind = ChatKind.LOCAL, fromId = UUID.randomUUID(), fromName = "Elena Vance", text = "Anyone around Cordova right now?", timestampMs = 1000L),
                ChatEntry(id = 2L, kind = ChatKind.LOCAL, fromId = selfId, fromName = "You", text = "Checking FPS now.", timestampMs = 2000L, outgoing = true),
                ChatEntry(id = 3L, kind = ChatKind.LOCAL, fromId = UUID.randomUUID(), fromName = "Marcus Thorne", text = "Meet at secondlife://Sandbox Cordova/128/128/25", timestampMs = 3000L),
            ),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "local")

        composeRule.setContent {
            ChatScreen(host)
        }

        val searchBtn = composeRule.onNodeWithTag("local_chat_search_button")
        val _ = searchBtn.assertIsDisplayed()
        val _ = searchBtn.assertWidthIsAtLeast(48.dp)
        val _ = searchBtn.assertHeightIsAtLeast(48.dp)
        val _ = searchBtn.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("local_chat_search_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("local_chat_search_prev").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("local_chat_search_next").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("local_chat_search_close").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        // Disk logs disabled -> "Search older logs" must not appear.
        assertEquals(0, composeRule.onAllNodesWithTag("local_chat_search_older_logs").fetchSemanticsNodes().size)

        // Typing a query matches live in-memory messages without disk logging.
        composeRule.onNodeWithTag("local_chat_search_input").performTextInput("Cordova")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("local_chat_search_counter").assertTextContains("2 / 2")

        val _ = composeRule.onNodeWithTag("local_chat_search_prev").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("local_chat_search_counter").assertTextContains("1 / 2")

        val _ = composeRule.onNodeWithTag("local_chat_search_next").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("local_chat_search_counter").assertTextContains("2 / 2")

        // Enabling disk logs exposes "Search older logs" and hands off to ChatLogHistorySheet
        // pre-populated with the active query.
        host.setChatLogsEnabled(true)
        composeRule.waitForIdle()
        val olderLogsBtn = composeRule.onNodeWithTag("local_chat_search_older_logs")
        val _ = olderLogsBtn.assertIsDisplayed()
        val _ = olderLogsBtn.assertHeightIsAtLeast(48.dp)
        composeRule.mainClock.autoAdvance = false
        val _ = olderLogsBtn.performClick()
        repeat(6) {
            composeRule.mainClock.advanceTimeBy(100L)
            composeRule.mainClock.advanceTimeByFrame()
        }
        val _ = composeRule.onNodeWithTag("chat_log_history_sheet").assertExists()
        val _ = composeRule.onNodeWithTag("chat_logs_search_input").assertTextContains("Cordova")
    }

    @Test
    fun messagesInboxFilterNarrowsThreadsAndShowsResetWhenEmpty() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val selfId = UUID.randomUUID()
        val aliceId = UUID.randomUUID()
        val bobId = UUID.randomUUID()
        val confId = UUID.randomUUID()
        setSessionSelfId(host.session, selfId)
        setSessionFlow(
            host.session,
            "_chat",
            listOf(
                ChatEntry(
                    id = 10L,
                    kind = ChatKind.IM,
                    fromId = aliceId,
                    fromName = "Alice Builder",
                    text = "See you at Cordova",
                    timestampMs = 4000L,
                    sessionId = Messages.imSessionId(selfId, aliceId),
                ),
                ChatEntry(
                    id = 11L,
                    kind = ChatKind.IM,
                    fromId = bobId,
                    fromName = "Bob Explorer",
                    text = "Heading to Blake Sea",
                    timestampMs = 4100L,
                    sessionId = Messages.imSessionId(selfId, bobId),
                ),
            ),
        )
        setSessionFlow(
            host.session,
            "_conferenceSessions",
            mapOf(
                confId to ConferenceSession(
                    sessionId = confId,
                    title = "Skybox Crew",
                    participantIds = setOf(selfId, aliceId),
                    startedAtMs = 5000L,
                ),
            ),
        )
        setSessionFlow(
            host.session,
            "_conferenceChat",
            mapOf(
                confId to listOf(
                    ConferenceChatEntry(
                        id = 20L,
                        sessionId = confId,
                        fromId = aliceId,
                        fromName = "Alice Builder",
                        text = "Platform is rezzed",
                        timestampMs = 5100L,
                    ),
                ),
            ),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")

        composeRule.setContent {
            ChatScreen(host)
        }

        val _ = composeRule.onNodeWithTag("im_inbox_search_input").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("im_thread_row_$aliceId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("im_thread_row_$bobId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("conference_thread_row_$confId").assertIsDisplayed()

        // Filter by preview keyword "Blake" -> only Bob remains.
        composeRule.onNodeWithTag("im_inbox_search_input").performTextInput("Blake")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_thread_row_$bobId").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("im_thread_row_$aliceId").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("conference_thread_row_$confId").fetchSemanticsNodes().size)

        // Filter to non-matching query -> empty state + reset button restores threads.
        val _ = composeRule.onNodeWithTag("im_inbox_search_clear").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("im_inbox_search_input").performTextInput("NoSuchThreadXYZ")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_inbox_empty_filter_state").assertIsDisplayed()
        val resetBtn = composeRule.onNodeWithTag("im_inbox_filter_reset_button")
        val _ = resetBtn.assertHeightIsAtLeast(48.dp)
        val _ = resetBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_thread_row_$aliceId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("conference_thread_row_$confId").assertIsDisplayed()
    }

    @Test
    fun imConferenceAndGroupThreadsExposeSearchTriggerAndInlineBar() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val confId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        setSessionSelfId(host.session, selfId)
        setSessionFlow(
            host.session,
            "_chat",
            listOf(
                ChatEntry(
                    id = 30L,
                    kind = ChatKind.IM,
                    fromId = peerId,
                    fromName = "Elena Vance",
                    text = "Teleport to Cordova",
                    timestampMs = 5500L,
                    sessionId = Messages.imSessionId(selfId, peerId),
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
                    participantIds = setOf(selfId, peerId),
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
                        id = 31L,
                        sessionId = confId,
                        fromId = peerId,
                        fromName = "Elena Vance",
                        text = "Cordova staging pad ready",
                        timestampMs = 6100L,
                    ),
                ),
            ),
        )
        setSessionFlow(
            host.session,
            "_groups",
            listOf(GroupInfo(id = groupId, name = "Builders Collective", acceptNotices = true)),
        )
        setSessionFlow(
            host.session,
            "_activeGroupSessions",
            setOf(groupId),
        )
        setSessionFlow(
            host.session,
            "_groupChat",
            mapOf(
                groupId to listOf(
                    GroupChatEntry(
                        id = 32L,
                        groupId = groupId,
                        fromId = peerId,
                        fromName = "Elena Vance",
                        text = "Anyone around Cordova right now?",
                        timestampMs = 7000L,
                    ),
                    GroupChatEntry(
                        id = 33L,
                        groupId = groupId,
                        fromId = peerId,
                        fromName = "Marcus Thorne",
                        text = "Meet at secondlife://Sandbox Cordova/128/128/25",
                        timestampMs = 7100L,
                    ),
                ),
            ),
        )

        // 1. Open 1:1 IM thread and verify search bar.
        host.imTarget.value = peerId to "Elena Vance"
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
        composeRule.setContent {
            ChatScreen(host)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_search_button").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("im_search_input").performTextInput("Cordova")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_search_counter").assertTextContains("1 / 1")
        val _ = composeRule.onNodeWithTag("im_search_close").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("im_search_bar").fetchSemanticsNodes().size)

        // 2. Open Conference thread and verify search bar.
        host.conferenceTarget.value = confId to "Build Review"
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("conference_search_button").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conference_search_input").performTextInput("Cordova")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("conference_search_counter").assertTextContains("1 / 1")

        // 3. Open Group Chat thread and verify search bar + match cycling.
        host.groupTarget.value = groupId to "Builders Collective"
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_search_button").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_search_input").performTextInput("Cordova")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_search_counter").assertTextContains("2 / 2")
        val _ = composeRule.onNodeWithTag("group_search_prev").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_search_counter").assertTextContains("1 / 2")
    }

    @Test
    fun searchFieldsRetainPersistentAccessibleLabelsWhenNonEmpty() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val selfId = UUID.randomUUID()
        val aliceId = UUID.randomUUID()
        setSessionSelfId(host.session, selfId)
        setSessionFlow(
            host.session,
            "_chat",
            listOf(
                ChatEntry(
                    id = 40L,
                    kind = ChatKind.LOCAL,
                    fromId = aliceId,
                    fromName = "Alice Builder",
                    text = "Meet at Cordova",
                    timestampMs = 8000L,
                ),
                ChatEntry(
                    id = 41L,
                    kind = ChatKind.IM,
                    fromId = aliceId,
                    fromName = "Alice Builder",
                    text = "Heading to Blake Sea",
                    timestampMs = 8100L,
                    sessionId = Messages.imSessionId(selfId, aliceId),
                ),
            ),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "local")

        composeRule.setContent {
            ChatScreen(host)
        }

        val _ = composeRule.onNodeWithTag("local_chat_search_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("local_chat_search_input").performTextInput("Cordova")
        composeRule.waitForIdle()

        val inlineInputNode = composeRule.onNodeWithTag("local_chat_search_input").fetchSemanticsNode()
        val inlineDescriptions = inlineInputNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertTrue(
            "Inline transcript search input must retain persistent ContentDescription when non-empty, got: $inlineDescriptions",
            inlineDescriptions.contains(app.getString(R.string.chat_inline_search_placeholder)),
        )

        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("im_inbox_search_input").performTextInput("Blake")
        composeRule.waitForIdle()

        val inboxInputNode = composeRule.onNodeWithTag("im_inbox_search_input").fetchSemanticsNode()
        val inboxDescriptions = inboxInputNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertTrue(
            "IM inbox filter input must retain persistent ContentDescription when non-empty, got: $inboxDescriptions",
            inboxDescriptions.contains(app.getString(R.string.chat_im_inbox_filter_placeholder)),
        )
    }

    @Test
    fun transcriptSearchHeaderButtonExposesExpandedStateAndTogglesDescription() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "local")

        composeRule.setContent {
            ChatScreen(host)
        }

        val collapsedNode = composeRule.onNodeWithTag("local_chat_search_button").fetchSemanticsNode()
        assertEquals(
            app.getString(R.string.a11y_state_collapsed),
            collapsedNode.config.getOrNull(SemanticsProperties.StateDescription),
        )
        val collapsedDescriptions = collapsedNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertTrue(
            "Closed search header button must announce open action, got: $collapsedDescriptions",
            collapsedDescriptions.contains(app.getString(R.string.chat_inline_search_open_cd)),
        )

        val _ = composeRule.onNodeWithTag("local_chat_search_button").performClick()
        composeRule.waitForIdle()

        val expandedNode = composeRule.onNodeWithTag("local_chat_search_button").fetchSemanticsNode()
        assertEquals(
            app.getString(R.string.a11y_state_expanded),
            expandedNode.config.getOrNull(SemanticsProperties.StateDescription),
        )
        val expandedDescriptions = expandedNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertTrue(
            "Open search header button must announce close action, got: $expandedDescriptions",
            expandedDescriptions.contains(app.getString(R.string.chat_inline_search_close_cd)),
        )

        val _ = composeRule.onNodeWithTag("local_chat_search_button").performClick()
        composeRule.waitForIdle()

        val reopenedCollapsedNode = composeRule.onNodeWithTag("local_chat_search_button").fetchSemanticsNode()
        assertEquals(
            app.getString(R.string.a11y_state_collapsed),
            reopenedCollapsedNode.config.getOrNull(SemanticsProperties.StateDescription),
        )
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp", application = TestLinkpointApp::class)
    fun inlineTranscriptSearchBarReflowsAtNarrowWidthWithUsableInputAnd48dpControls() {
        var query by mutableStateOf("Cordova")
        val worldInput = WorldInputController()

        composeRule.setContent {
            MaterialTheme {
                InlineTranscriptSearchBar(
                    visible = true,
                    query = query,
                    onQueryChange = { query = it },
                    activeMatchIndex = 11,
                    totalMatches = 120,
                    onPrevious = {},
                    onNext = {},
                    onClose = {},
                    worldInput = worldInput,
                    testTagPrefix = "local_chat",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("local_chat_search_input")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(150.dp)
        val _ = composeRule.onNodeWithTag("local_chat_search_clear")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("local_chat_search_prev")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("local_chat_search_next")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("local_chat_search_close")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("local_chat_search_counter")
            .assertIsDisplayed()
            .assertTextContains("12 / 120")

        val inputBounds = composeRule.onNodeWithTag("local_chat_search_input").getUnclippedBoundsInRoot()
        val counterBounds = composeRule.onNodeWithTag("local_chat_search_counter").getUnclippedBoundsInRoot()
        val prevBounds = composeRule.onNodeWithTag("local_chat_search_prev").getUnclippedBoundsInRoot()

        assertTrue(
            "Expected counter (${counterBounds.top}) to stack below search input (${inputBounds.bottom}) at w320dp",
            counterBounds.top >= inputBounds.bottom,
        )
        assertTrue(
            "Expected counter (${counterBounds.right}) not to overlap previous button (${prevBounds.left}) at w320dp",
            counterBounds.right <= prevBounds.left + 1.dp,
        )
    }

    @Test
    fun inlineTranscriptSearchBarReflowsAt200PercentFontScaleWithoutCounterOverlap() {
        assertTrue(shouldStackInlineTranscriptSearchControls(maxWidth = 379.dp, fontScale = 1.0f))
        assertFalse(shouldStackInlineTranscriptSearchControls(maxWidth = 380.dp, fontScale = 1.0f))
        assertFalse(shouldStackInlineTranscriptSearchControls(maxWidth = 411.dp, fontScale = 1.29f))
        assertTrue(shouldStackInlineTranscriptSearchControls(maxWidth = 411.dp, fontScale = 1.3f))

        var query by mutableStateOf("Cordova")
        val worldInput = WorldInputController()

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MaterialTheme {
                    InlineTranscriptSearchBar(
                        visible = true,
                        query = query,
                        onQueryChange = { query = it },
                        activeMatchIndex = 11,
                        totalMatches = 120,
                        onPrevious = {},
                        onNext = {},
                        onClose = {},
                        worldInput = worldInput,
                        testTagPrefix = "local_chat",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("local_chat_search_counter")
            .assertIsDisplayed()
            .assertTextContains("12 / 120")
        val _ = composeRule.onNodeWithTag("local_chat_search_prev")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("local_chat_search_next")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("local_chat_search_close")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        val inputBounds = composeRule.onNodeWithTag("local_chat_search_input").getUnclippedBoundsInRoot()
        val counterBounds = composeRule.onNodeWithTag("local_chat_search_counter").getUnclippedBoundsInRoot()
        val prevBounds = composeRule.onNodeWithTag("local_chat_search_prev").getUnclippedBoundsInRoot()

        assertTrue(
            "Expected counter (${counterBounds.top}) to stack below search input (${inputBounds.bottom}) at 200% font scale",
            counterBounds.top >= inputBounds.bottom,
        )
        assertTrue(
            "Expected counter (${counterBounds.right}) not to overlap previous button (${prevBounds.left}) at 200% font scale",
            counterBounds.right <= prevBounds.left + 1.dp,
        )
    }
}
