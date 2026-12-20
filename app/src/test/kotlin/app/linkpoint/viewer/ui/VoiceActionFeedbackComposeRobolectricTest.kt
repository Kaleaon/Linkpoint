package app.linkpoint.viewer.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.core.voice.VoiceActionResult
import app.linkpoint.core.voice.VoiceController
import app.linkpoint.core.voice.VoiceFailure
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class VoiceActionFeedbackComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun setSessionConnectionState(session: ViewerSession, state: ConnectionState) {
        val field = ViewerSession::class.java.getDeclaredField("_state")
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<ConnectionState>).value = state
    }

    @Suppress("UNCHECKED_CAST")
    private fun setVoiceState(
        voice: VoiceController,
        state: VoiceSessionState,
        isSpatial: Boolean = true,
        listenOnly: Boolean = false,
    ) {
        fun <T> setFlow(name: String, value: T) {
            val field = VoiceController::class.java.getDeclaredField(name)
            field.isAccessible = true
            (field.get(voice) as MutableStateFlow<T>).value = value
        }
        setFlow("_state", state)
        setFlow("_isSpatialChannel", isSpatial)
        setFlow("_listenOnly", listenOnly)
    }

    @Suppress("UNCHECKED_CAST")
    private fun setIncomingCall(voice: VoiceController, call: IncomingVoiceCall?) {
        val field = VoiceController::class.java.getDeclaredField("_incomingCall")
        field.isAccessible = true
        (field.get(voice) as MutableStateFlow<IncomingVoiceCall?>).value = call
    }

    @Test
    fun moderationControlsShowBusyStateErrorBannerAndDismiss() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("linkpoint")) {
                val moderationState by app.host.voiceActionCoordinator.moderationState.collectAsState()
                VoiceSpatialModerationSection(
                    busy = moderationState.isBusy,
                    feedback = moderationState.feedback,
                    onMuteAll = {},
                    onUnmuteAll = {},
                    onDismissFeedback = { app.host.voiceActionCoordinator.dismiss(VoiceActionGroup.MODERATION) },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("voice_spatial_moderation_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("voice_moderate_mute_all").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("voice_moderate_unmute_all").assertIsEnabled()

        // Simulate an in-flight moderation action.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gate = CompletableDeferred<VoiceActionResult>()
        val job = app.host.voiceActionCoordinator.tryLaunch(
            scope = scope,
            group = VoiceActionGroup.MODERATION,
            runningLabel = app.getString(R.string.voice_action_busy_moderating),
            formatFailure = { formatVoiceFailure(app, it, "Moderation failed") },
        ) { gate.await() }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("voice_moderate_mute_all").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("voice_moderate_unmute_all").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("voice_moderation_feedback_banner").assertIsDisplayed()

        // Complete with a typed failure and verify the localized banner appears and can be dismissed.
        gate.complete(VoiceActionResult.Failure(VoiceFailure.MissingCapability("SpatialVoiceModerationRequest")))
        composeRule.waitForIdle()

        val expectedError = app.getString(R.string.voice_error_missing_moderation_capability)
        val _ = composeRule.onNodeWithTag("voice_moderation_feedback_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(expectedError).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("voice_moderate_mute_all").assertIsEnabled()

        val _ = composeRule.onNodeWithText(app.getString(R.string.social_info_dismiss)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("voice_moderation_feedback_banner").assertDoesNotExist()

        job?.cancel()
        scope.cancel()
    }

    @Test
    fun moderationControlsStayHiddenDuringMultiagentCallAndForNonModerators() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        setSessionConnectionState(app.host.session, ConnectionState.CONNECTED)
        setVoiceState(
            voice = app.host.session.voice,
            state = VoiceSessionState.CONNECTED,
            isSpatial = false,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("linkpoint")) {
                VoiceControlsSheet(host = app.host, onClose = {})
            }
        }

        composeRule.onNodeWithTag("voice_spatial_moderation_bar").assertDoesNotExist()

        composeRule.runOnUiThread {
            setVoiceState(
                voice = app.host.session.voice,
                state = VoiceSessionState.CONNECTED,
                isSpatial = true,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("voice_spatial_moderation_bar").assertDoesNotExist()
    }

    @Test
    fun channelBusyDisablesChannelSwitcherButKeepsLocalMuteResponsive() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        setSessionConnectionState(app.host.session, ConnectionState.CONNECTED)
        setVoiceState(
            voice = app.host.session.voice,
            state = VoiceSessionState.CONNECTED,
            isSpatial = true,
            listenOnly = false,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("linkpoint")) {
                VoiceControlsSheet(host = app.host, onClose = {})
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gate = CompletableDeferred<VoiceActionResult>()
        val job = app.host.voiceActionCoordinator.tryLaunch(
            scope = scope,
            group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
            runningLabel = app.getString(R.string.voice_action_busy_switching),
            formatFailure = { formatVoiceFailure(app, it, "Switch failed") },
        ) { gate.await() }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("voice_leave_button").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("voice_channel_feedback_banner").assertIsDisplayed()
        // Local mute button must NOT be blocked by network channel busy state.
        val _ = composeRule.onNodeWithTag("voice_toggle_mic_button").assertIsEnabled()

        gate.complete(VoiceActionResult.Failure(VoiceFailure.SignalingError(httpCode = 500)))
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("voice_channel_feedback_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.voice_error_signaling_http, 500)).assertIsDisplayed()

        job?.cancel()
        scope.cancel()
    }

    @Test
    fun incomingCallBannerDisablesButtonsWhileBusyAndShowsScopedFailureBanner() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        setSessionConnectionState(app.host.session, ConnectionState.CONNECTED)
        setIncomingCall(
            app.host.session.voice,
            IncomingVoiceCall(
                callId = "call-1",
                sessionId = UUID.fromString("00000000-0000-4000-8000-000000000123"),
                callerId = UUID.fromString("00000000-0000-4000-8000-000000000456"),
                callerName = "Jordan",
                sessionName = "Jordan",
                isGroupCall = false,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("linkpoint")) {
                VoiceControlsSheet(host = app.host, onClose = {})
            }
        }

        val _ = composeRule.onNodeWithTag("voice_incoming_accept_button").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("voice_incoming_decline_button").assertIsEnabled()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gate = CompletableDeferred<VoiceActionResult>()
        val job = app.host.voiceActionCoordinator.tryLaunch(
            scope = scope,
            group = VoiceActionGroup.CALL_SIGNALING,
            runningLabel = app.getString(R.string.voice_action_busy_calling),
            scopeKey = "incoming",
            formatFailure = { formatVoiceFailure(app, it, "Accept failed", isCallAction = true) },
        ) { gate.await() }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("voice_incoming_accept_button").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("voice_incoming_decline_button").assertIsNotEnabled()

        gate.complete(VoiceActionResult.Failure(VoiceFailure.MissingCapability("ChatSessionRequest")))
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("voice_incoming_call_feedback_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.voice_error_missing_call_capability)).assertIsDisplayed()

        job?.cancel()
        scope.cancel()
    }

    @Test
    fun chatVoiceBarShowsChannelFailureBannerAndSupportsDismiss() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        setSessionConnectionState(app.host.session, ConnectionState.CONNECTED)
        setVoiceState(
            voice = app.host.session.voice,
            state = VoiceSessionState.CONNECTED,
            isSpatial = true,
            listenOnly = true,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("linkpoint")) {
                ChatVoiceBar(
                    host = app.host,
                    activeSubView = "local",
                    onOpenControls = {},
                )
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val job = app.host.voiceActionCoordinator.tryLaunch(
            scope = scope,
            group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
            runningLabel = app.getString(R.string.voice_action_busy_switching),
            formatFailure = { formatVoiceFailure(app, it, "Rejoin failed") },
        ) {
            VoiceActionResult.Failure(VoiceFailure.ListenOnlyFallback())
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("chat_voice_bar_feedback_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.voice_error_listen_only_fallback)).assertIsDisplayed()

        val _ = composeRule.onNodeWithText(app.getString(R.string.social_info_dismiss)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_voice_bar_feedback_banner").assertDoesNotExist()

        job?.cancel()
        scope.cancel()
    }
}
