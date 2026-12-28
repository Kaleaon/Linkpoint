package app.linkpoint.viewer.ui

import android.Manifest
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.voice.VoiceParticipant
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class ChatVoiceBarTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun resolveChatVoiceChannelLabelUsesActiveCallWhenConnectedAndTabFallbacksOtherwise() {
        assertEquals(
            "Builders Guild Call",
            resolveChatVoiceChannelLabel(
                voiceState = VoiceSessionState.CONNECTED,
                activeCallLabel = "Builders Guild Call",
                activeSubView = "local",
                regionName = "Heliotrope",
                imTargetName = "Aria Vale",
                groupTargetName = "Builders Guild",
                spatialLabel = "Spatial Voice",
                directLabel = "Direct Voice",
                groupLabel = "Group Voice",
            ),
        )
        assertEquals(
            "Spatial Voice · Heliotrope",
            resolveChatVoiceChannelLabel(
                voiceState = VoiceSessionState.IDLE,
                activeCallLabel = "Ignored While Idle",
                activeSubView = "local",
                regionName = "Heliotrope",
                imTargetName = "Aria Vale",
                groupTargetName = "Builders Guild",
                spatialLabel = "Spatial Voice",
                directLabel = "Direct Voice",
                groupLabel = "Group Voice",
            ),
        )
        assertEquals(
            "Direct Voice · Aria Vale",
            resolveChatVoiceChannelLabel(
                voiceState = VoiceSessionState.CONNECTED,
                activeCallLabel = null,
                activeSubView = "im",
                regionName = "Heliotrope",
                imTargetName = "Aria Vale",
                groupTargetName = "Builders Guild",
                spatialLabel = "Spatial Voice",
                directLabel = "Direct Voice",
                groupLabel = "Group Voice",
            ),
        )
        assertEquals(
            "Group Voice · Builders Guild",
            resolveChatVoiceChannelLabel(
                voiceState = VoiceSessionState.IDLE,
                activeCallLabel = null,
                activeSubView = "group",
                regionName = "Heliotrope",
                imTargetName = null,
                groupTargetName = "Builders Guild",
                spatialLabel = "Spatial Voice",
                directLabel = "Direct Voice",
                groupLabel = "Group Voice",
            ),
        )
        assertEquals(
            "Spatial Voice",
            resolveChatVoiceChannelLabel(
                voiceState = VoiceSessionState.IDLE,
                activeCallLabel = null,
                activeSubView = "local",
                regionName = null,
                imTargetName = null,
                groupTargetName = null,
                spatialLabel = "Spatial Voice",
                directLabel = "Direct Voice",
                groupLabel = "Group Voice",
            ),
        )
    }

    @Test
    fun modeResolutionAndCycleRespectRestrictions() {
        assertEquals(
            ChatVoiceMode.MUTED,
            resolveChatVoiceMode(pttEnabled = false, micMuted = true, listenOnly = false, moderatorMuted = false),
        )
        assertEquals(
            ChatVoiceMode.SPEAKING,
            resolveChatVoiceMode(pttEnabled = false, micMuted = false, listenOnly = false, moderatorMuted = false),
        )
        assertEquals(
            ChatVoiceMode.PTT_READY,
            resolveChatVoiceMode(pttEnabled = true, micMuted = true, listenOnly = false, moderatorMuted = false),
        )
        assertEquals(
            ChatVoiceMode.MUTED,
            resolveChatVoiceMode(pttEnabled = true, micMuted = false, listenOnly = false, moderatorMuted = true),
        )
        assertEquals(
            ChatVoiceMode.MUTED,
            resolveChatVoiceMode(pttEnabled = false, micMuted = false, listenOnly = true, moderatorMuted = false),
        )

        assertEquals(ChatVoiceMode.SPEAKING, nextChatVoiceMode(ChatVoiceMode.MUTED))
        assertEquals(ChatVoiceMode.PTT_READY, nextChatVoiceMode(ChatVoiceMode.SPEAKING))
        assertEquals(ChatVoiceMode.MUTED, nextChatVoiceMode(ChatVoiceMode.PTT_READY))

        assertTrue(shouldUseChatBarHoldToTalk(pttEnabled = true, pttToggleMode = false, listenOnly = false, moderatorMuted = false))
        assertFalse(shouldUseChatBarHoldToTalk(pttEnabled = true, pttToggleMode = true, listenOnly = false, moderatorMuted = false))
        assertFalse(shouldUseChatBarHoldToTalk(pttEnabled = true, pttToggleMode = false, listenOnly = true, moderatorMuted = false))
        assertFalse(shouldUseChatBarHoldToTalk(pttEnabled = true, pttToggleMode = false, listenOnly = false, moderatorMuted = true))
    }

    @Test
    fun speakingDetectionReflectsLocalAndRemoteParticipantsAndModeration() {
        val remoteId = UUID.randomUUID()
        val speakingRemote = mapOf(
            remoteId to VoiceParticipant(
                agentId = remoteId,
                speaking = true,
                level = 0.8f,
            ),
        )
        assertTrue(
            isChatVoiceSpeaking(
                voiceState = VoiceSessionState.CONNECTED,
                micMuted = true,
                listenOnly = true,
                moderatorMuted = true,
                pttEnabled = false,
                pttActive = false,
                participants = speakingRemote,
            ),
        )
        assertTrue(
            isChatVoiceSpeaking(
                voiceState = VoiceSessionState.IDLE,
                micMuted = false,
                listenOnly = false,
                moderatorMuted = false,
                pttEnabled = true,
                pttActive = true,
                participants = emptyMap(),
            ),
        )
        assertTrue(
            isChatVoiceSpeaking(
                voiceState = VoiceSessionState.CONNECTED,
                micMuted = false,
                listenOnly = false,
                moderatorMuted = false,
                pttEnabled = false,
                pttActive = false,
                participants = emptyMap(),
            ),
        )
        assertFalse(
            isChatVoiceSpeaking(
                voiceState = VoiceSessionState.CONNECTED,
                micMuted = false,
                listenOnly = false,
                moderatorMuted = true,
                pttEnabled = false,
                pttActive = false,
                participants = emptyMap(),
            ),
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun setVoiceState(
        voice: app.linkpoint.core.voice.VoiceController,
        state: VoiceSessionState,
    ) {
        val field = app.linkpoint.core.voice.VoiceController::class.java.getDeclaredField("_state")
        field.isAccessible = true
        (field.get(voice) as kotlinx.coroutines.flow.MutableStateFlow<VoiceSessionState>).value = state
    }

    @Test
    fun chatScreenRendersPersistentChatVoiceBarAcrossLocalImAndGroupTabsOnCompactPhone() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.imTarget.value = null
        host.conferenceTarget.value = null
        host.groupTarget.value = null
        setVoiceState(host.session.voice, VoiceSessionState.IDLE)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "local")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.width(360.dp).fillMaxSize()) {
                    ChatScreen(host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("chat_voice_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("chat_voice_channel_button").assertTextContains("Spatial Voice", substring = true)

        // Open IM thread with idle voice: ChatVoiceBar is collapsed to maximize transcript height.
        composeRule.runOnUiThread {
            host.imTarget.value = UUID.randomUUID() to "Aria Vale"
            host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_voice_bar").assertDoesNotExist()

        // Active voice keeps ChatVoiceBar visible above the open IM thread.
        composeRule.runOnUiThread {
            setVoiceState(host.session.voice, VoiceSessionState.CONNECTED)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("chat_voice_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("chat_voice_channel_button").assertTextContains("Direct Voice · Aria Vale", substring = true)

        // Open Group thread with active voice keeps ChatVoiceBar visible.
        composeRule.runOnUiThread {
            host.groupTarget.value = UUID.randomUUID() to "Builders Guild"
            host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("chat_voice_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("chat_voice_channel_button").assertTextContains("Group Voice · Builders Guild", substring = true)

        // Returning voice to IDLE hides ChatVoiceBar inside the open Group thread.
        composeRule.runOnUiThread {
            setVoiceState(host.session.voice, VoiceSessionState.IDLE)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_voice_bar").assertDoesNotExist()
    }

    @Test
    fun chatVoiceBarModeButtonCyclesMutedSpeakingAndPttReady() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val host = app.host
        host.setVoicePttEnabled(false)
        host.session.voice.setMicrophoneMuted(true)
        // Mode cycling is gated on an active voice channel; mount the bar
        // in the connected state it is shown in during a call.
        setVoiceState(host.session.voice, VoiceSessionState.CONNECTED)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChatVoiceBar(
                    host = host,
                    activeSubView = "local",
                    onOpenControls = {},
                )
            }
        }

        val modeButton = composeRule.onNodeWithTag("chat_voice_mode_button")
        val _ = modeButton.assertIsDisplayed()
        val _ = modeButton.assertTextContains("MUTED", substring = true)

        // MUTED -> SPEAKING
        val _ = modeButton.performClick()
        composeRule.waitForIdle()
        assertFalse(host.session.voice.pttEnabled.value)
        assertFalse(host.session.voice.microphoneMuted.value)
        val _ = modeButton.assertTextContains("SPEAKING", substring = true)

        // SPEAKING -> PTT READY
        val _ = modeButton.performClick()
        composeRule.waitForIdle()
        assertTrue(host.session.voice.pttEnabled.value)
        assertTrue(host.session.voice.microphoneMuted.value)
        val _ = modeButton.assertTextContains("PTT READY", substring = true)

        // PTT READY -> MUTED
        val _ = modeButton.performClick()
        composeRule.waitForIdle()
        assertFalse(host.session.voice.pttEnabled.value)
        assertTrue(host.session.voice.microphoneMuted.value)
        val _ = modeButton.assertTextContains("MUTED", substring = true)
        setVoiceState(host.session.voice, VoiceSessionState.IDLE)
    }

    @Test
    fun chatVoiceBarHoldToTalkTransmitsAndReleasesAndMeets48dpTouchTargets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setVoicePttToggleMode(false)
        host.setVoicePttEnabled(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.width(360.dp)) {
                    ChatVoiceBar(
                        host = host,
                        activeSubView = "local",
                        onOpenControls = {},
                    )
                }
            }
        }

        val modeNode = composeRule.onNodeWithTag("chat_voice_mode_button")
        val channelNode = composeRule.onNodeWithTag("chat_voice_channel_button")
        val holdNode = composeRule.onNodeWithTag("chat_voice_hold_to_talk_button")

        val _ = modeNode.assertHeightIsAtLeast(48.dp)
        val _ = channelNode.assertHeightIsAtLeast(48.dp)
        val _ = holdNode.assertHeightIsAtLeast(48.dp)

        assertNotNull(modeNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription))
        assertNotNull(modeNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        assertNotNull(channelNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription))
        assertNotNull(channelNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        assertNotNull(holdNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription))
        assertNotNull(holdNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))

        assertFalse(host.session.voice.pttActive.value)
        val _ = holdNode.performTouchInput { down(center) }
        composeRule.waitForIdle()
        assertTrue(host.session.voice.pttActive.value)

        val _ = holdNode.performTouchInput { up() }
        composeRule.waitForIdle()
        assertFalse(host.session.voice.pttActive.value)
    }

    @Test
    fun chatVoiceBarMuteButtonTogglesMicrophoneWhenNotInPttHoldMode() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val host = app.host
        host.setVoicePttEnabled(false)
        host.session.voice.setMicrophoneMuted(true)
        setVoiceState(host.session.voice, VoiceSessionState.CONNECTED)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChatVoiceBar(
                    host = host,
                    activeSubView = "local",
                    onOpenControls = {},
                )
            }
        }

        val muteButton = composeRule.onNodeWithTag("chat_voice_mute_button")
        val _ = muteButton.assertIsDisplayed()
        val _ = muteButton.assertHeightIsAtLeast(48.dp)
        val _ = muteButton.assertTextContains("UNMUTE", substring = true)

        val _ = muteButton.performClick()
        composeRule.waitForIdle()
        assertFalse(host.session.voice.microphoneMuted.value)
        val _ = muteButton.assertTextContains("MUTE", substring = true)

        val _ = muteButton.performClick()
        composeRule.waitForIdle()
        assertTrue(host.session.voice.microphoneMuted.value)
        setVoiceState(host.session.voice, VoiceSessionState.IDLE)
    }

    @Test
    fun chatScreenChannelTapOpensVoiceControlsSheetWithoutLeavingChat() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "local")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ChatScreen(host)
            }
        }

        val _ = composeRule.onNodeWithTag("chat_voice_channel_button").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("chat_voice_controls_sheet").assertExists()
        val _ = composeRule.onNodeWithTag("voice_controls_sheet").assertExists()
        val _ = composeRule.onNodeWithTag("chat_voice_bar").assertExists()
    }

    @Test
    fun voiceActivityMeterSupportsReducedMotionStateDescription() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VoiceActivityMeter(
                    isSpeaking = true,
                    reducedMotion = true,
                )
            }
        }

        val meterNode = composeRule.onNodeWithTag("chat_voice_activity_meter")
        val _ = meterNode.assertIsDisplayed()
        val stateDesc = meterNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
        assertEquals("Voice activity detected", stateDesc)
    }
}
