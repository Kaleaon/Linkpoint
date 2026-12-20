package app.linkpoint.viewer.ui

import app.linkpoint.core.voice.VoiceActionResult
import app.linkpoint.core.voice.VoiceFailure
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class VoiceActionCoordinatorTest {

    @Test
    fun rapidDuplicateTapsInSameGroupIssueSingleAction() = runTest {
        val coordinator = VoiceActionCoordinator()
        val gate = CompletableDeferred<VoiceActionResult>()
        val invocations = AtomicInteger(0)

        val firstJob = coordinator.tryLaunch(
            scope = this,
            group = VoiceActionGroup.CALL_SIGNALING,
            runningLabel = "Connecting call…",
            scopeKey = "im:1",
            formatFailure = { "failed" },
        ) {
            invocations.incrementAndGet()
            gate.await()
        }
        assertNotNull(firstJob)
        assertTrue(coordinator.isBusy(VoiceActionGroup.CALL_SIGNALING))
        assertEquals(
            AsyncActionFeedback.Running("Connecting call…"),
            coordinator.callState.value.feedback,
        )

        val duplicateJob = coordinator.tryLaunch(
            scope = this,
            group = VoiceActionGroup.CALL_SIGNALING,
            runningLabel = "Connecting call…",
            scopeKey = "im:1",
            formatFailure = { "failed" },
        ) {
            invocations.incrementAndGet()
            VoiceActionResult.Success
        }
        assertNull(duplicateJob)

        gate.complete(VoiceActionResult.Success)
        firstJob?.join()

        assertEquals(1, invocations.get())
        assertFalse(coordinator.isBusy(VoiceActionGroup.CALL_SIGNALING))
        assertEquals(AsyncActionFeedback.Idle, coordinator.callState.value.feedback)
    }

    @Test
    fun independentGroupsCanRunConcurrently() = runTest {
        val coordinator = VoiceActionCoordinator()
        val callGate = CompletableDeferred<VoiceActionResult>()
        val modGate = CompletableDeferred<VoiceActionResult>()

        val callJob = coordinator.tryLaunch(
            scope = this,
            group = VoiceActionGroup.CALL_SIGNALING,
            runningLabel = "Calling…",
            formatFailure = { "call failed" },
        ) { callGate.await() }

        val modJob = coordinator.tryLaunch(
            scope = this,
            group = VoiceActionGroup.MODERATION,
            runningLabel = "Updating…",
            formatFailure = { "mod failed" },
        ) { modGate.await() }

        assertNotNull(callJob)
        assertNotNull(modJob)
        assertTrue(coordinator.isBusy(VoiceActionGroup.CALL_SIGNALING))
        assertTrue(coordinator.isBusy(VoiceActionGroup.MODERATION))
        assertFalse(coordinator.isBusy(VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN))

        callGate.complete(VoiceActionResult.Success)
        modGate.complete(VoiceActionResult.Failure(VoiceFailure.SignalingError(httpCode = 503)))
        callJob?.join()
        modJob?.join()

        assertEquals(AsyncActionFeedback.Idle, coordinator.callState.value.feedback)
        assertEquals(AsyncActionFeedback.Error("mod failed"), coordinator.moderationState.value.feedback)
        assertEquals(
            VoiceFailure.SignalingError(httpCode = 503),
            coordinator.moderationState.value.lastFailure,
        )
    }

    @Test
    fun scopedFeedbackIsolatesCallErrorsPerThreadAndSupportsDismiss() = runTest {
        val coordinator = VoiceActionCoordinator()
        val result = coordinator.runAction(
            group = VoiceActionGroup.CALL_SIGNALING,
            scopeKey = "im:alice",
            formatFailure = { "Alice call failed" },
        ) {
            VoiceActionResult.Failure(VoiceFailure.MissingCapability("ChatSessionRequest"))
        }

        assertTrue(result is VoiceActionResult.Failure)
        assertEquals(
            AsyncActionFeedback.Error("Alice call failed"),
            coordinator.callState.value.feedbackForScope("im:alice"),
        )
        assertEquals(
            AsyncActionFeedback.Idle,
            coordinator.callState.value.feedbackForScope("im:bob"),
        )

        // Dismissing a different scope key must not clear alice's banner.
        coordinator.dismiss(VoiceActionGroup.CALL_SIGNALING, "im:bob")
        assertEquals(
            AsyncActionFeedback.Error("Alice call failed"),
            coordinator.callState.value.feedbackForScope("im:alice"),
        )

        // Dismissing alice's scope key clears it.
        coordinator.dismiss(VoiceActionGroup.CALL_SIGNALING, "im:alice")
        assertEquals(AsyncActionFeedback.Idle, coordinator.callState.value.feedback)
    }

    @Test
    fun cancellationExceptionRethrowsAndReleasesBusyLock() = runTest {
        val coordinator = VoiceActionCoordinator()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<VoiceActionResult>()

        val job = launch {
            coordinator.runAction(
                group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
                runningLabel = "Switching…",
                formatFailure = { "should not surface error" },
            ) {
                started.complete(Unit)
                gate.await()
            }
        }
        started.await()
        assertTrue(coordinator.isBusy(VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN))

        job.cancel(CancellationException("user navigated away"))
        job.join()

        assertFalse(coordinator.isBusy(VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN))
        assertEquals(AsyncActionFeedback.Idle, coordinator.channelState.value.feedback)
    }

    @Test
    fun runActionReturnsNullWhileGroupIsBusy() = runTest {
        val coordinator = VoiceActionCoordinator()
        val gate = CompletableDeferred<VoiceActionResult>()
        val first = async {
            coordinator.runAction(
                group = VoiceActionGroup.MODERATION,
                formatFailure = { "err" },
            ) { gate.await() }
        }
        testScheduler.runCurrent()

        val second = coordinator.runAction(
            group = VoiceActionGroup.MODERATION,
            formatFailure = { "err" },
        ) { VoiceActionResult.Success }

        assertNull(second)
        gate.complete(VoiceActionResult.Success)
        assertEquals(VoiceActionResult.Success, first.await())
    }

    @Test
    fun formatVoiceFailureProducesLocalizedActionableMessages() {
        val ctx = RuntimeEnvironment.getApplication()
        val fallback = "Fallback failure"

        assertEquals(
            ctx.getString(R.string.voice_error_missing_call_capability),
            formatVoiceFailure(ctx, VoiceFailure.MissingCapability("ChatSessionRequest"), fallback, isCallAction = true),
        )
        assertEquals(
            ctx.getString(R.string.voice_error_missing_moderation_capability),
            formatVoiceFailure(ctx, VoiceFailure.MissingCapability("SpatialVoiceModerationRequest"), fallback),
        )
        assertEquals(
            ctx.getString(R.string.voice_error_missing_voice_capability),
            formatVoiceFailure(ctx, VoiceFailure.MissingCapability("ProvisionVoiceAccountRequest"), fallback),
        )
        assertEquals(
            ctx.getString(R.string.voice_error_signaling_http, 502),
            formatVoiceFailure(ctx, VoiceFailure.SignalingError(httpCode = 502), fallback),
        )
        assertEquals(
            ctx.getString(R.string.voice_error_signaling_network),
            formatVoiceFailure(ctx, VoiceFailure.SignalingError(detail = "timeout"), fallback),
        )
        assertEquals(
            ctx.getString(R.string.voice_error_no_active_call),
            formatVoiceFailure(ctx, VoiceFailure.NoActiveSession(), fallback, isCallAction = true),
        )
        assertEquals(
            ctx.getString(R.string.voice_error_no_active_session),
            formatVoiceFailure(ctx, VoiceFailure.NoActiveSession(), fallback, isCallAction = false),
        )
        assertEquals(
            ctx.getString(R.string.voice_error_missing_engine),
            formatVoiceFailure(ctx, VoiceFailure.MissingVoiceEngine(), fallback),
        )
        assertEquals(
            ctx.getString(R.string.voice_error_listen_only_fallback),
            formatVoiceFailure(ctx, VoiceFailure.ListenOnlyFallback(), fallback),
        )
    }
}
