package app.linkpoint.viewer.ui

import android.Manifest
import android.content.ComponentName
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.speech.RecognitionService
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupSessionParticipant
import app.linkpoint.core.net.Messages
import app.linkpoint.core.voice.VoiceController
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.ChatDraftKey
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.chat.ChatTranslationController
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalUiAudioFeedback
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.voice.ChatVoiceDictationController
import app.linkpoint.viewer.voice.SpeechRecognitionCallback
import app.linkpoint.viewer.voice.SpeechRecognizerClient
import app.linkpoint.viewer.voice.VoiceControllerMicCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ChatScreenChromeAndDictationRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeSpeechRecognizerClient : SpeechRecognizerClient {
        var activeCallback: SpeechRecognitionCallback? = null
        var startCount = 0
        var stopCount = 0
        var cancelCount = 0
        var destroyCount = 0

        override fun setCallback(callback: SpeechRecognitionCallback?) {
            this.activeCallback = callback
        }

        override fun startListening(languageTag: String?) {
            startCount++
            activeCallback?.onReadyForSpeech()
        }

        override fun stopListening() {
            stopCount++
        }

        override fun cancel() {
            cancelCount++
        }

        override fun destroy() {
            destroyCount++
        }
    }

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

    @Suppress("UNCHECKED_CAST")
    private fun setVoiceState(voice: VoiceController, state: VoiceSessionState) {
        val field = VoiceController::class.java.getDeclaredField("_state")
        field.isAccessible = true
        (field.get(voice) as MutableStateFlow<VoiceSessionState>).value = state
    }

    @Test
    fun shouldShowChatVoiceBarMatchesThreadAndVoiceStateContract() {
        // Declutter slice 2a (#2444): idle/closed/closing voice shows no permanent bar;
        // join remains discoverable via the shell header voice pill.
        assertFalse(shouldShowChatVoiceBar(voiceState = VoiceSessionState.IDLE))
        assertFalse(shouldShowChatVoiceBar(voiceState = VoiceSessionState.CLOSED))
        assertFalse(shouldShowChatVoiceBar(voiceState = VoiceSessionState.CLOSING))
        assertTrue(shouldShowChatVoiceBar(voiceState = VoiceSessionState.CONNECTING))
        assertTrue(shouldShowChatVoiceBar(voiceState = VoiceSessionState.CONNECTED))
        assertTrue(shouldShowChatVoiceBar(voiceState = VoiceSessionState.FAILED))
        assertTrue(shouldShowChatVoiceBar(voiceState = VoiceSessionState.CONNECTED, pttActive = true))
    }

    @Test
    fun openImThreadHidesStackedChromeAndExposesCompactOverflowActions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val sid = Messages.imSessionId(selfId, peerId)

        setSessionSelfId(host.session, selfId)
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setVoiceState(host.session.voice, VoiceSessionState.IDLE)
        setSessionFlow(
            host.session,
            "_chat",
            listOf(
                ChatEntry(
                    id = 1L,
                    kind = ChatKind.IM,
                    fromId = peerId,
                    fromName = "Aria Vale",
                    text = "Hey there!",
                    sessionId = sid,
                    outgoing = false,
                    timestampMs = 1_000L,
                ),
            ),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.width(360.dp).fillMaxSize()) {
                    ChatScreen(host)
                }
            }
        }

        // Inbox shows Presence/Logs bar and switcher strip; idle voice shows no voice bar (#2444).
        val _ = composeRule.onNodeWithTag("chat_open_logs_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_voice_bar").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("im_thread_switcher_strip").assertIsDisplayed()

        // Opening the IM thread collapses global chrome and switcher strip.
        val _ = composeRule.onNodeWithTag("im_thread_row_$peerId").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_open_logs_chip").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_voice_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("im_thread_switcher_strip").assertDoesNotExist()

        // Compact header controls maintain >= 48.dp touch targets.
        val callBtn = composeRule.onNodeWithTag("im_voice_call_button")
        val _ = callBtn.assertIsDisplayed()
        val _ = callBtn.assertWidthIsAtLeast(48.dp)
        val _ = callBtn.assertHeightIsAtLeast(48.dp)

        val profileBtn = composeRule.onNodeWithTag("im_open_profile_button")
        val _ = profileBtn.assertIsDisplayed()
        val _ = profileBtn.assertWidthIsAtLeast(48.dp)
        val _ = profileBtn.assertHeightIsAtLeast(48.dp)

        val moreBtn = composeRule.onNodeWithTag("im_header_more_button")
        val _ = moreBtn.assertIsDisplayed()
        val _ = moreBtn.assertWidthIsAtLeast(48.dp)
        val _ = moreBtn.assertHeightIsAtLeast(48.dp)

        // Voice state FAILED keeps ChatVoiceBar visible inside the open thread.
        composeRule.runOnUiThread {
            setVoiceState(host.session.voice, VoiceSessionState.FAILED)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("chat_voice_bar").assertIsDisplayed()

        // Voice state CLOSED hides ChatVoiceBar again.
        composeRule.runOnUiThread {
            setVoiceState(host.session.voice, VoiceSessionState.CLOSED)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_voice_bar").assertDoesNotExist()

        // Overflow menu exposes Auto-translate, Logs, Close, and Block.
        val _ = moreBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("im_header_more_menu").assertIsDisplayed()
        val autoTranslateItem = composeRule.onNodeWithTag("im_auto_translate_chip")
        val _ = autoTranslateItem.assertIsDisplayed()
        val _ = autoTranslateItem.assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("im_overflow_logs_item").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("im_header_close_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("im_overflow_block_item").assertIsDisplayed()

        val convId = ChatTranslationController.imConversationId(peerId.toString())
        assertFalse(convId in host.chatTranslationAutoThreadIds.value)
        val _ = autoTranslateItem.performClick()
        composeRule.waitForIdle()
        assertTrue(convId in host.chatTranslationAutoThreadIds.value)
    }

    @Test
    fun openGroupThreadHidesStackedChromeAndExposesSingleRowOverflowMenu() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val groupId = UUID.randomUUID()

        setVoiceState(host.session.voice, VoiceSessionState.IDLE)
        setSessionFlow(
            host.session,
            "_groups",
            listOf(GroupInfo(id = groupId, name = "Builders Guild", acceptNotices = true)),
        )
        setSessionFlow(host.session, "_activeGroupSessions", setOf(groupId))
        setSessionFlow(
            host.session,
            "_groupSessionRosters",
            emptyMap<UUID, Map<UUID, GroupSessionParticipant>>(),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.width(360.dp).fillMaxSize()) {
                    ChatScreen(host)
                }
            }
        }

        // Group list shows global bar and group switcher strip; idle voice shows no voice bar (#2444).
        val _ = composeRule.onNodeWithTag("chat_open_logs_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_voice_bar").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("group_thread_switcher_strip").assertIsDisplayed()

        // Open the lone group thread via switcher chip: single-group fixture still collapses the strip.
        val _ = composeRule.onNodeWithTag("group_thread_chip_$groupId").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_open_logs_chip").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_voice_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("group_thread_switcher_strip").assertDoesNotExist()

        // Single-row header promotes Roster toggle alongside Voice Call and More with >= 48.dp touch targets.
        val rosterBtn = composeRule.onNodeWithTag("group_roster_toggle")
        val _ = rosterBtn.assertIsDisplayed()
        val _ = rosterBtn.assertWidthIsAtLeast(48.dp)
        val _ = rosterBtn.assertHeightIsAtLeast(48.dp)
        val _ = rosterBtn.assertIsNotSelected()
        composeRule.onNodeWithTag("group_roster_count_badge", useUnmergedTree = true).assertDoesNotExist()

        // Once the live session roster arrives, the header toggle displays the live participant count.
        val participantA = UUID.randomUUID()
        val participantB = UUID.randomUUID()
        setSessionFlow(
            host.session,
            "_groupSessionRosters",
            mapOf(
                groupId to mapOf(
                    participantA to GroupSessionParticipant(agentId = participantA, name = "Alice Builder"),
                    participantB to GroupSessionParticipant(agentId = participantB, name = "Bob Builder"),
                ),
            ),
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_roster_count_badge", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("2")
        val _ = rosterBtn.assertContentDescriptionEquals("Roster, 2 active participants")

        // Tapping the header roster toggle opens LiveGroupRosterPanel in one tap.
        val _ = rosterBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_roster_sheet").assertIsDisplayed()
        val _ = rosterBtn.assertIsSelected()

        // Tapping again closes the roster sheet.
        val _ = rosterBtn.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_roster_sheet").assertDoesNotExist()
        val _ = rosterBtn.assertIsNotSelected()

        val voiceBtn = composeRule.onNodeWithTag("group_voice_call_button")
        val _ = voiceBtn.assertIsDisplayed()
        val _ = voiceBtn.assertWidthIsAtLeast(48.dp)
        val _ = voiceBtn.assertHeightIsAtLeast(48.dp)

        val moreBtn = composeRule.onNodeWithTag("group_header_more_button")
        val _ = moreBtn.assertIsDisplayed()
        val _ = moreBtn.assertWidthIsAtLeast(48.dp)
        val _ = moreBtn.assertHeightIsAtLeast(48.dp)

        // Open More overflow menu and verify all remaining secondary group actions exist.
        val _ = moreBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_header_more_menu").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_overflow_mute_item").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_auto_translate_chip").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_session_notices_toggle").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_overflow_logs_item").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_session_leave_button").assertIsDisplayed()

        // Mute/Snooze item opens mute options menu and applies 1h snooze.
        val _ = composeRule.onNodeWithTag("group_overflow_mute_item").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_mute_options_menu").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_mute_option_1h").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(host.isGroupMuted(groupId))
    }

    @Test
    fun openConferenceThreadHidesStackedChromeAndExposesOverflowLogs() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val confId = UUID.randomUUID()

        setVoiceState(host.session.voice, VoiceSessionState.IDLE)
        setSessionFlow(
            host.session,
            "_conferenceSessions",
            mapOf(
                confId to ConferenceSession(
                    sessionId = confId,
                    title = "Design Sync",
                    participantIds = setOf(UUID.randomUUID()),
                    participantNames = emptyMap(),
                    startedAtMs = 1_000L,
                ),
            ),
        )
        host.conferenceTarget.value = confId to "Design Sync"
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.width(360.dp).fillMaxSize()) {
                    ChatScreen(host)
                }
            }
        }

        composeRule.onNodeWithTag("chat_open_logs_chip").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_voice_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("im_thread_switcher_strip").assertDoesNotExist()

        val moreBtn = composeRule.onNodeWithTag("conference_header_more_button")
        val _ = moreBtn.assertIsDisplayed()
        val _ = moreBtn.assertWidthIsAtLeast(48.dp)
        val _ = moreBtn.assertHeightIsAtLeast(48.dp)
        val _ = moreBtn.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("conference_roster_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("conference_overflow_logs_item").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("conference_leave_button").assertIsDisplayed()
    }

    @Test
    fun composerDictationHidesMicWhenUnavailableAndMergesPartialFinalAndAutoSends() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val host = app.host
        val fakeClient = FakeSpeechRecognizerClient()
        val controller = ChatVoiceDictationController(
            clientFactory = { fakeClient },
            voiceMicCoordinator = VoiceControllerMicCoordinator(host.session.voice),
        )

        host.chatDrafts.clear(ChatDraftKey.Local)
        host.setAutoSendDictatedChat(false)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "local")

        var hooks by androidx.compose.runtime.mutableStateOf(
            ComposerDictationTestHooks(
                isAvailable = false,
                controllerFactory = { controller },
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalComposerDictationTestHooks provides hooks) {
                    ChatScreen(host)
                }
            }
        }

        // Hidden when speech recognition is unavailable.
        composeRule.onNodeWithTag("chat_composer_dictate").assertDoesNotExist()

        // Enable speech recognition and verify mic button + dictation flow.
        composeRule.runOnUiThread {
            hooks = ComposerDictationTestHooks(
                isAvailable = true,
                controllerFactory = { controller },
            )
            host.chatDrafts.setDraft(ChatDraftKey.Local, "Hello")
        }
        composeRule.waitForIdle()

        val micBtn = composeRule.onNodeWithTag("chat_composer_dictate")
        val _ = micBtn.assertIsDisplayed()
        val _ = micBtn.assertWidthIsAtLeast(48.dp)
        val _ = micBtn.assertHeightIsAtLeast(48.dp)

        // Start dictation -> partial -> final merges onto existing draft.
        val _ = micBtn.performClick()
        composeRule.waitForIdle()
        assertEquals(1, fakeClient.startCount)
        val _ = composeRule.onNodeWithTag("chat_composer_dictate_status").assertIsDisplayed()

        composeRule.runOnUiThread {
            fakeClient.activeCallback?.onPartialResults("world")
        }
        composeRule.waitForIdle()
        assertEquals("Hello world", host.chatDrafts.draftFor(ChatDraftKey.Local))

        composeRule.runOnUiThread {
            fakeClient.activeCallback?.onResults("world!")
        }
        composeRule.waitForIdle()
        assertEquals("Hello world!", host.chatDrafts.draftFor(ChatDraftKey.Local))
        composeRule.onNodeWithTag("chat_composer_dictate_status").assertDoesNotExist()

        // Enable autoSendDictatedChat + offline queue and verify final result auto-sends and clears draft.
        composeRule.runOnUiThread {
            setSessionSelfId(host.session, UUID.randomUUID())
            host.chatDrafts.clear(ChatDraftKey.Local)
            host.setAutoSendDictatedChat(true)
            setSessionFlow(host.session, "_state", ConnectionState.RECONNECTING)
        }
        composeRule.waitForIdle()
        val _ = micBtn.performClick()
        composeRule.waitForIdle()
        composeRule.runOnUiThread {
            fakeClient.activeCallback?.onResults("Hands free message")
        }
        composeRule.waitForIdle()
        assertEquals("", host.chatDrafts.draftFor(ChatDraftKey.Local))
        assertTrue(host.outboundChatQueue.pendingMessages.value.any { it.text == "Hands free message" })

        // Switching sub-view cancels active dictation cleanly.
        val _ = micBtn.performClick()
        composeRule.waitForIdle()
        assertEquals(3, fakeClient.startCount)
        composeRule.runOnUiThread {
            host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
        }
        composeRule.waitForIdle()
        assertTrue(fakeClient.destroyCount >= 1 || fakeClient.cancelCount >= 1)
    }

    @Test
    fun emptyMessagesAndGroupsProvideNavigationRecoveryActions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionFlow(host.session, "_chat", emptyList<ChatEntry>())
        setSessionFlow(host.session, "_groups", emptyList<GroupInfo>())
        setSessionFlow(host.session, "_activeGroupSessions", emptySet<UUID>())
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChatScreen(host)
            }
        }

        val _ = composeRule.onNodeWithTag("im_empty_state").assertIsDisplayed()
        val peopleBtn = composeRule.onNodeWithTag("linkpoint_state_block_secondary_cta")
        val _ = peopleBtn.assertIsDisplayed()
        val _ = peopleBtn.assertHeightIsAtLeast(48.dp)
        val _ = peopleBtn.performClick()
        composeRule.waitForIdle()
        assertEquals("PEOPLE", host.activeAppTab.value)

        // Switch to empty GroupsChat and verify Search CTA navigates to SEARCH.
        composeRule.runOnUiThread {
            host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_empty_state").assertIsDisplayed()
        val searchBtn = composeRule.onNodeWithTag("linkpoint_state_block_primary_cta")
        val _ = searchBtn.assertIsDisplayed()
        val _ = searchBtn.assertHeightIsAtLeast(48.dp)
        val _ = searchBtn.performClick()
        composeRule.waitForIdle()
        assertEquals("SEARCH", host.activeAppTab.value)
    }

    @Test
    fun localChatComposerShowsLiveChannelBadgeAndChannelAwareTalkBackDescription() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.chatDrafts.clear(ChatDraftKey.Local)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "local")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.width(360.dp).fillMaxSize()) {
                    ChatScreen(host)
                }
            }
        }

        val channelBadge = composeRule.onNodeWithTag("local_chat_channel_label")
        val input = composeRule.onNodeWithTag("chat_composer_input")
        val rangeSwitch = composeRule.onNodeWithTag("chat_shout_switch")

        // Default state: Ch 0, Say range, >= 48.dp range switch touch target.
        val _ = channelBadge.assertIsDisplayed().assertTextEquals("Ch 0")
        val _ = input.assertIsDisplayed()
            .assertContentDescriptionEquals("Local chat message on channel 0 (Say)")
        val _ = rangeSwitch.assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        // Positive channel prefix updates badge and TalkBack description live.
        input.performTextReplacement("/1 dance")
        composeRule.waitForIdle()
        val _ = channelBadge.assertTextEquals("Ch 1")
        val _ = input.assertContentDescriptionEquals("Local chat message on channel 1 (Say)")

        // Negative channel prefix updates badge and TalkBack description live.
        input.performTextReplacement("/-42 reset")
        composeRule.waitForIdle()
        val _ = channelBadge.assertTextEquals("Ch -42")
        val _ = input.assertContentDescriptionEquals("Local chat message on channel -42 (Say)")

        // Non-numeric slash commands keep Ch 0 and reflect range overrides in TalkBack description.
        input.performTextReplacement("/tp 128 128 30")
        composeRule.waitForIdle()
        val _ = channelBadge.assertTextEquals("Ch 0")
        val _ = input.assertContentDescriptionEquals("Local chat message on channel 0 (Say)")

        input.performTextReplacement("/shout hi")
        composeRule.waitForIdle()
        val _ = channelBadge.assertTextEquals("Ch 0")
        val _ = input.assertContentDescriptionEquals("Local chat message on channel 0 (Shout)")

        input.performTextReplacement("/whisper psst")
        composeRule.waitForIdle()
        val _ = channelBadge.assertTextEquals("Ch 0")
        val _ = input.assertContentDescriptionEquals("Local chat message on channel 0 (Whisper)")

        // Range switch still cycles Say -> Shout -> Whisper and updates TalkBack description.
        input.performTextReplacement("")
        composeRule.waitForIdle()
        val _ = rangeSwitch.performClick()
        composeRule.waitForIdle()
        val _ = channelBadge.assertTextEquals("Ch 0")
        val _ = input.assertContentDescriptionEquals("Local chat message on channel 0 (Shout)")

        // /say overrides Shout range back to Say in TalkBack description.
        input.performTextReplacement("/say hi")
        composeRule.waitForIdle()
        val _ = channelBadge.assertTextEquals("Ch 0")
        val _ = input.assertContentDescriptionEquals("Local chat message on channel 0 (Say)")

        // Long negative channel number renders on one line while preserving usable input width.
        input.performTextReplacement("/-2147483648 reset")
        composeRule.waitForIdle()
        val _ = channelBadge.assertIsDisplayed().assertTextEquals("Ch -2147483648")
        val _ = input.assertContentDescriptionEquals("Local chat message on channel -2147483648 (Shout)")
            .assertWidthIsAtLeast(48.dp)
    }

    @Test
    fun imAndConferenceComposersOmitLocalChannelBadgeAndRetainHintAccessibilityLabels() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val confId = UUID.randomUUID()
        val sid = Messages.imSessionId(selfId, peerId)

        setSessionSelfId(host.session, selfId)
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setVoiceState(host.session.voice, VoiceSessionState.IDLE)
        setSessionFlow(
            host.session,
            "_chat",
            listOf(
                ChatEntry(
                    id = 1L,
                    kind = ChatKind.IM,
                    fromId = peerId,
                    fromName = "Aria Vale",
                    text = "Hey there!",
                    sessionId = sid,
                    outgoing = false,
                    timestampMs = 1_000L,
                ),
            ),
        )
        setSessionFlow(
            host.session,
            "_conferenceSessions",
            mapOf(
                confId to ConferenceSession(
                    sessionId = confId,
                    title = "Design Sync",
                    participantIds = setOf(UUID.randomUUID()),
                    participantNames = emptyMap(),
                    startedAtMs = 1_000L,
                ),
            ),
        )
        host.conferenceTarget.value = null
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.width(360.dp).fillMaxSize()) {
                    ChatScreen(host)
                }
            }
        }

        // IM thread composer omits local_chat_channel_label and retains IM hint accessibility label.
        val _ = composeRule.onNodeWithTag("im_inbox_list")
            .performScrollToNode(hasTestTag("im_thread_row_$peerId"))
        val _ = composeRule.onNodeWithTag("im_thread_row_$peerId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("local_chat_channel_label").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("chat_composer_input")
            .assertIsDisplayed()
            .assertContentDescriptionEquals(app.getString(R.string.chat_message_hint, "Aria Vale"))

        // Conference thread composer omits local_chat_channel_label and retains conference hint label.
        composeRule.runOnUiThread {
            host.conferenceTarget.value = confId to "Design Sync"
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("local_chat_channel_label").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("chat_composer_input")
            .assertIsDisplayed()
            .assertContentDescriptionEquals(app.getString(R.string.chat_message_hint, "Design Sync"))
    }

    @Test
    fun groupComposerOmitsLocalChannelBadgeAndRetainsHintAccessibilityLabel() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val groupId = UUID.randomUUID()

        setVoiceState(host.session.voice, VoiceSessionState.IDLE)
        setSessionFlow(
            host.session,
            "_groups",
            listOf(GroupInfo(id = groupId, name = "Builders Guild", acceptNotices = true)),
        )
        setSessionFlow(host.session, "_activeGroupSessions", setOf(groupId))
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.width(360.dp).fillMaxSize()) {
                    ChatScreen(host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("group_thread_chip_$groupId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("local_chat_channel_label").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("chat_composer_input")
            .assertIsDisplayed()
            .assertContentDescriptionEquals(app.getString(R.string.chat_message_hint, "Builders Guild"))
    }

    @Test
    fun chatComposerDictateButtonSilencesTapAudioCue() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val host = app.host
        val fakeClient = FakeSpeechRecognizerClient()
        val controller = ChatVoiceDictationController(
            clientFactory = { fakeClient },
            voiceMicCoordinator = VoiceControllerMicCoordinator(host.session.voice),
        )
        val capturedSounds = mutableListOf<UiInteractionSound>()
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "local")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(
                    LocalUiAudioFeedback provides { capturedSounds += it },
                    LocalComposerDictationTestHooks provides ComposerDictationTestHooks(
                        isAvailable = true,
                        controllerFactory = { controller },
                    ),
                ) {
                    ChatScreen(host)
                }
            }
        }

        val micBtn = composeRule.onNodeWithTag("chat_composer_dictate")
        val _ = micBtn.assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, fakeClient.startCount)
        assertTrue(
            "chat_composer_dictate must not emit BUTTON_TAP or any interaction cue",
            capturedSounds.isEmpty(),
        )
    }

    @Test
    fun worldChatBarDictateButtonsSilenceTapAudioCueInStandardAndCompactLayouts() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val shadowPm = Shadows.shadowOf(app.packageManager)
        val serviceInfo = ServiceInfo().apply {
            packageName = app.packageName
            name = "app.linkpoint.viewer.FakeRecognitionService"
        }
        shadowPm.addOrUpdateService(serviceInfo)
        shadowPm.addIntentFilterForService(
            ComponentName(serviceInfo.packageName, serviceInfo.name),
            IntentFilter(RecognitionService.SERVICE_INTERFACE),
        )
        val host = app.host
        val capturedSounds = mutableListOf<UiInteractionSound>()
        var compactLayout by mutableStateOf(false)

        composeRule.setContent {
            val focusRequester = remember { FocusRequester() }
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { capturedSounds += it }) {
                    WorldChatBar(
                        host = host,
                        focusRequester = focusRequester,
                        onOpenFullChat = {},
                        compactLayout = compactLayout,
                    )
                }
            }
        }

        // Standard layout: tapping world_chat_dictate icon button emits no interaction sound.
        val standardMicBtn = composeRule.onNodeWithTag("world_chat_dictate")
        val _ = standardMicBtn.assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(
            "Standard world_chat_dictate icon button must not emit any interaction cue",
            emptyList<UiInteractionSound>(),
            capturedSounds,
        )

        // Compact layout: open overflow menu, clear any overflow toggle sound, then tap dictate item.
        composeRule.runOnUiThread {
            compactLayout = true
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_chat_overflow_toggle").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        capturedSounds.clear()

        val _ = composeRule.onNodeWithTag("world_chat_dictate").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(
            "Compact world_chat_dictate dropdown item must not emit any interaction cue",
            emptyList<UiInteractionSound>(),
            capturedSounds,
        )
    }
}
