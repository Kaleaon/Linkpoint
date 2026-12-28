package app.linkpoint.viewer.ui

import android.content.Context
import app.linkpoint.core.voice.VoiceActionResult
import app.linkpoint.core.voice.VoiceFailure
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Independent concurrency groups for network-backed voice actions so overlapping signaling
 * requests are blocked within a group while unrelated controls remain responsive.
 *
 * Local-only audio toggles (`setMicrophoneMuted`, `setPeerMuted`) intentionally bypass this
 * coordinator so they are never blocked by network signaling busy state.
 */
enum class VoiceActionGroup {
    CALL_SIGNALING,
    CHANNEL_SWITCH_OR_REJOIN,
    MODERATION,
}

/**
 * Snapshot of an action group's [AsyncActionFeedback] along with an optional [scopeKey]
 * (e.g. `"im:<uuid>"`, `"group:<uuid>"`, `"incoming"`) so surfaces sharing the
 * [VoiceActionGroup.CALL_SIGNALING] lock can render scoped banners without leaking errors
 * into unrelated chat threads.
 */
data class VoiceActionGroupState(
    val feedback: AsyncActionFeedback = AsyncActionFeedback.Idle,
    val scopeKey: String? = null,
    val lastFailure: VoiceFailure? = null,
) {
    val isBusy: Boolean get() = feedback is AsyncActionFeedback.Running

    fun feedbackForScope(expectedScopeKey: String?): AsyncActionFeedback = when {
        expectedScopeKey == null -> feedback
        scopeKey == expectedScopeKey -> feedback
        else -> AsyncActionFeedback.Idle
    }
}

/**
 * Shared coordinator for voice call signaling, channel switching / microphone rejoin, and
 * spatial voice moderation across [VoiceCockpitPill], [VoiceControlsSheet], [ChatVoiceBar],
 * [IncomingVoiceCallBanner], [ChatScreen], and [WorldScreen].
 */
class VoiceActionCoordinator {
    private val lock = Any()
    private val inFlightGroups = mutableSetOf<VoiceActionGroup>()

    private val states: Map<VoiceActionGroup, MutableStateFlow<VoiceActionGroupState>> =
        VoiceActionGroup.entries.associateWith { MutableStateFlow(VoiceActionGroupState()) }

    val callState: StateFlow<VoiceActionGroupState> =
        states.getValue(VoiceActionGroup.CALL_SIGNALING).asStateFlow()

    val channelState: StateFlow<VoiceActionGroupState> =
        states.getValue(VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN).asStateFlow()

    val moderationState: StateFlow<VoiceActionGroupState> =
        states.getValue(VoiceActionGroup.MODERATION).asStateFlow()

    fun stateFor(group: VoiceActionGroup): StateFlow<VoiceActionGroupState> = states.getValue(group).asStateFlow()

    fun isBusy(group: VoiceActionGroup): Boolean = synchronized(lock) {
        group in inFlightGroups
    }

    /** Dismiss a non-running feedback banner for [group] (optionally restricted to [scopeKey]). */
    fun dismiss(group: VoiceActionGroup, scopeKey: String? = null) {
        val flow = states.getValue(group)
        synchronized(lock) {
            if (group in inFlightGroups) return
            val current = flow.value
            if (scopeKey == null || current.scopeKey == scopeKey) {
                flow.value = VoiceActionGroupState()
            }
        }
    }

    /**
     * Synchronously acquires the busy lock for [group] and launches [action] in [scope].
     *
     * Returns `null` without launching if an action in [group] is already in flight, ensuring
     * rapid repeated taps on the same frame issue at most one signaling request.
     */
    fun tryLaunch(
        scope: CoroutineScope,
        group: VoiceActionGroup,
        runningLabel: String? = null,
        scopeKey: String? = null,
        formatFailure: (VoiceFailure) -> String,
        action: suspend () -> VoiceActionResult,
    ): Job? {
        val flow = states.getValue(group)
        val acquired = synchronized(lock) {
            if (inFlightGroups.add(group)) {
                flow.value = VoiceActionGroupState(
                    feedback = AsyncActionFeedback.Running(runningLabel),
                    scopeKey = scopeKey,
                )
                true
            } else {
                false
            }
        }
        if (!acquired) return null
        return try {
            scope.launch {
                executeAcquired(
                    group = group,
                    scopeKey = scopeKey,
                    formatFailure = formatFailure,
                    action = action,
                )
            }
        } catch (t: Throwable) {
            release(group, resetToIdle = true)
            throw t
        }
    }

    /**
     * Suspending counterpart of [tryLaunch] for direct coroutine callers and tests.
     *
     * Returns `null` if [group] is already busy; otherwise returns the [VoiceActionResult].
     */
    suspend fun runAction(
        group: VoiceActionGroup,
        runningLabel: String? = null,
        scopeKey: String? = null,
        formatFailure: (VoiceFailure) -> String,
        action: suspend () -> VoiceActionResult,
    ): VoiceActionResult? {
        val flow = states.getValue(group)
        val acquired = synchronized(lock) {
            if (inFlightGroups.add(group)) {
                flow.value = VoiceActionGroupState(
                    feedback = AsyncActionFeedback.Running(runningLabel),
                    scopeKey = scopeKey,
                )
                true
            } else {
                false
            }
        }
        if (!acquired) return null
        return executeAcquired(
            group = group,
            scopeKey = scopeKey,
            formatFailure = formatFailure,
            action = action,
        )
    }

    private suspend fun executeAcquired(
        group: VoiceActionGroup,
        scopeKey: String?,
        formatFailure: (VoiceFailure) -> String,
        action: suspend () -> VoiceActionResult,
    ): VoiceActionResult {
        val flow = states.getValue(group)
        return try {
            val result = action()
            when (result) {
                is VoiceActionResult.Success -> {
                    flow.value = VoiceActionGroupState(
                        feedback = AsyncActionFeedback.Idle,
                        scopeKey = scopeKey,
                    )
                }

                is VoiceActionResult.Failure -> {
                    val message = formatFailure(result.reason)
                    flow.value = VoiceActionGroupState(
                        feedback = AsyncActionFeedback.Error(message),
                        scopeKey = scopeKey,
                        lastFailure = result.reason,
                    )
                }
            }
            result
        } catch (e: CancellationException) {
            flow.value = VoiceActionGroupState()
            throw e
        } catch (e: Exception) {
            val failure = VoiceFailure.SignalingError(detail = e.message?.takeIf { it.isNotBlank() })
            val message = formatFailure(failure)
            flow.value = VoiceActionGroupState(
                feedback = AsyncActionFeedback.Error(message),
                scopeKey = scopeKey,
                lastFailure = failure,
            )
            VoiceActionResult.Failure(failure)
        } finally {
            release(group, resetToIdle = false)
        }
    }

    private fun release(group: VoiceActionGroup, resetToIdle: Boolean) {
        synchronized(lock) {
            val _ = inFlightGroups.remove(group)
            if (resetToIdle) {
                states.getValue(group).value = VoiceActionGroupState()
            }
        }
    }
}

/**
 * Formats a typed [VoiceFailure] into a localized, actionable message stating what failed
 * and how the resident can recover, falling back to [fallbackMessage] when no more specific
 * cause applies.
 */
fun formatVoiceFailure(
    context: Context,
    failure: VoiceFailure,
    fallbackMessage: String,
    isCallAction: Boolean = false,
): String = when (failure) {
    is VoiceFailure.MissingCapability -> when (failure.capability) {
        "ChatSessionRequest" -> context.getString(R.string.voice_error_missing_call_capability)
        "SpatialVoiceModerationRequest" -> context.getString(R.string.voice_error_missing_moderation_capability)
        else -> context.getString(R.string.voice_error_missing_voice_capability)
    }

    is VoiceFailure.SignalingError -> {
        val code = failure.httpCode
        if (code != null) {
            context.getString(R.string.voice_error_signaling_http, code)
        } else {
            context.getString(R.string.voice_error_signaling_network)
        }
    }

    is VoiceFailure.NoActiveSession -> {
        if (isCallAction) {
            context.getString(R.string.voice_error_no_active_call)
        } else {
            context.getString(R.string.voice_error_no_active_session)
        }
    }

    is VoiceFailure.MissingVoiceEngine -> context.getString(R.string.voice_error_missing_engine)

    is VoiceFailure.ListenOnlyFallback -> context.getString(R.string.voice_error_listen_only_fallback)
}.ifBlank { fallbackMessage }
