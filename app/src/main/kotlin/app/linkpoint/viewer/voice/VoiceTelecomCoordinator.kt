package app.linkpoint.viewer.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.telecom.DisconnectCause
import androidx.core.net.toUri
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlResult
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallsManager
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.core.voice.VoiceSessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/** Testable representation of a Telecom `CallEndpointCompat`. */
internal data class TelecomCallEndpoint(
    val id: String,
    val name: String,
    val type: Int,
    val rawEndpoint: CallEndpointCompat? = null,
)

/** Parameters for registering a voice call with Jetpack `core-telecom`. */
internal data class TelecomCallRequest(
    val callId: String,
    val displayName: String,
    val addressUri: String,
    val direction: Int,
    val isSpatial: Boolean,
)

/** Testable handle over an active `CallControlScope`. */
internal interface TelecomCallSessionHandle {
    val currentEndpoint: Flow<TelecomCallEndpoint>
    val availableEndpoints: Flow<List<TelecomCallEndpoint>>
    val isMuted: Flow<Boolean>

    suspend fun setActive(): Boolean
    suspend fun setInactive(): Boolean
    suspend fun answerAudio(): Boolean
    suspend fun disconnect(causeCode: Int): Boolean
    suspend fun requestEndpointChange(endpoint: TelecomCallEndpoint): Boolean
}

/** Platform bridge over Jetpack `CallsManager` and `AudioManager` device classification. */
internal interface TelecomCallsBridge {
    fun registerAppWithTelecom()

    suspend fun addCall(
        request: TelecomCallRequest,
        onAnswer: suspend (Int) -> Unit,
        onDisconnect: suspend (Int) -> Unit,
        onSetActive: suspend () -> Unit,
        onSetInactive: suspend () -> Unit,
        onSessionReady: suspend (TelecomCallSessionHandle) -> Unit,
    )

    fun getHearingAidProductNames(): Set<String> = emptySet()

    fun getUsbHeadsetProductNames(): Set<String> = emptySet()
}

/**
 * Coordinates all Second Life WebRTC voice calls (incoming/outgoing peer & group calls and
 * spatial region/parcel voice) with Jetpack `androidx.core:core-telecom`.
 *
 * - Registers the app with `CallsManager` on startup, falling back gracefully to raw
 *   `VoiceAudioFocusController` if the OS or a restricted/work profile rejects Telecom.
 * - Maps OS/headset/Android Auto/Wear OS commands (`onAnswer`, `onDisconnect`, `onSetActive`,
 *   `onSetInactive`, and `isMuted`) to Linkpoint's voice host and WebRTC engine.
 * - Projects `CallControlScope` audio endpoints (`currentCallEndpoint`, `availableEndpoints`)
 *   into [VoiceAudioRoutingState] including `HEARING_AID` (`TYPE_HEARING_AID`) and accurate
 *   `isHeadsetActive` state for `SoundController` head-tracking gating.
 * - Reuses the active spatial Telecom session across region teleports and parcel transitions
 *   instead of hanging up and re-registering.
 */
class VoiceTelecomCoordinator internal constructor(
    private val scope: CoroutineScope,
    private val bridge: TelecomCallsBridge,
    private val onTelecomAnswerIncoming: (callId: String) -> Unit = {},
    private val onTelecomRejectIncoming: (callId: String) -> Unit = {},
    private val onTelecomHangUp: () -> Unit = {},
    private val onTelecomMuteChanged: (muted: Boolean) -> Unit = {},
    private val onTelecomHoldChanged: (held: Boolean) -> Unit = {},
    private val onTelecomOwnershipChanged: (owned: Boolean) -> Unit = {},
    private val onTelecomRoutingChanged: (availableRoutes: List<VoiceAudioRoute>, activeRoute: VoiceAudioRoute?) -> Unit = { _, _ -> },
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        onTelecomAnswerIncoming: (callId: String) -> Unit = {},
        onTelecomRejectIncoming: (callId: String) -> Unit = {},
        onTelecomHangUp: () -> Unit = {},
        onTelecomMuteChanged: (muted: Boolean) -> Unit = {},
        onTelecomHoldChanged: (held: Boolean) -> Unit = {},
        onTelecomOwnershipChanged: (owned: Boolean) -> Unit = {},
        onTelecomRoutingChanged: (availableRoutes: List<VoiceAudioRoute>, activeRoute: VoiceAudioRoute?) -> Unit = { _, _ -> },
    ) : this(
        scope = scope,
        bridge = AndroidTelecomCallsBridge(context.applicationContext),
        onTelecomAnswerIncoming = onTelecomAnswerIncoming,
        onTelecomRejectIncoming = onTelecomRejectIncoming,
        onTelecomHangUp = onTelecomHangUp,
        onTelecomMuteChanged = onTelecomMuteChanged,
        onTelecomHoldChanged = onTelecomHoldChanged,
        onTelecomOwnershipChanged = onTelecomOwnershipChanged,
        onTelecomRoutingChanged = onTelecomRoutingChanged,
    )

    private class ActiveSession(
        val callId: String,
        val isIncoming: Boolean,
        val isSpatial: Boolean,
        @Volatile var displayName: String,
        @Volatile var answered: Boolean = !isIncoming,
        @Volatile var markedActive: Boolean = false,
        @Volatile var disconnectCauseCode: Int = DisconnectCause.LOCAL,
        @Volatile var availableEndpoints: List<TelecomCallEndpoint> = emptyList(),
        @Volatile var currentEndpoint: TelecomCallEndpoint? = null,
        @Volatile var lastMuted: Boolean? = null,
        val disconnected: AtomicBoolean = AtomicBoolean(false),
        val disconnectSent: AtomicBoolean = AtomicBoolean(false),
        val handleDeferred: CompletableDeferred<TelecomCallSessionHandle> = CompletableDeferred(),
        var job: Job? = null,
    )

    private val lock = Any()
    private var activeSession: ActiveSession? = null
    private var pendingIncomingSession: ActiveSession? = null

    @Volatile
    private var latestEndpoints: List<TelecomCallEndpoint> = emptyList()

    @Volatile
    private var latestCurrentEndpoint: TelecomCallEndpoint? = null

    @Volatile
    private var lastReportedMute: Boolean? = null

    @Volatile
    private var telecomOwned: Boolean = false

    private val _isTelecomRegistered = MutableStateFlow(false)
    val isTelecomRegistered: StateFlow<Boolean> = _isTelecomRegistered.asStateFlow()

    private val _hasActiveTelecomCall = MutableStateFlow(false)
    val hasActiveTelecomCall: StateFlow<Boolean> = _hasActiveTelecomCall.asStateFlow()

    private val _isCallOnHold = MutableStateFlow(false)
    val isCallOnHold: StateFlow<Boolean> = _isCallOnHold.asStateFlow()

    private val _activeCallDisplayName = MutableStateFlow<String?>(null)
    val activeCallDisplayName: StateFlow<String?> = _activeCallDisplayName.asStateFlow()

    private val _telecomRoutingState = MutableStateFlow(VoiceAudioRoutingState())
    val telecomRoutingState: StateFlow<VoiceAudioRoutingState> = _telecomRoutingState.asStateFlow()

    /**
     * Registers Linkpoint with Android Telecom via `CallsManager.registerAppWithTelecom`.
     * Returns `true` if registration succeeded, or `false` if unavailable/rejected so callers
     * fall back cleanly to `VoiceAudioFocusController`.
     */
    fun registerAppOnStartup(): Boolean {
        if (_isTelecomRegistered.value) return true
        val ok = runCatching {
            bridge.registerAppWithTelecom()
            true
        }.getOrDefault(false)
        _isTelecomRegistered.value = ok
        return ok
    }

    /**
     * Registers a ringing [IncomingVoiceCall] with Android Telecom so Bluetooth headsets,
     * Android Auto, and Wear OS can answer or decline it, without disconnecting any live
     * [activeSession] (e.g. spatial voice or an ongoing multiagent call).
     */
    fun registerIncomingCall(call: IncomingVoiceCall) {
        if (!_isTelecomRegistered.value) return
        val stalePendingToDisconnect: ActiveSession? = synchronized(lock) {
            val currentActive = activeSession
            if (currentActive != null && !currentActive.disconnected.get() && currentActive.callId == call.callId) {
                return
            }
            val currentPending = pendingIncomingSession
            if (currentPending != null && !currentPending.disconnected.get() && currentPending.callId == call.callId) {
                return
            }
            currentPending
        }
        if (stalePendingToDisconnect != null) {
            disconnectSessionAsync(stalePendingToDisconnect, DisconnectCause.CANCELED)
        }
        startTelecomCall(
            callId = call.callId,
            displayName = call.label.ifBlank { DEFAULT_CALL_LABEL },
            direction = CallAttributesCompat.DIRECTION_INCOMING,
            isSpatial = false,
            asPendingIncoming = true,
        )
    }

    /**
     * Reconciles live Linkpoint voice state (incoming invite, outgoing multiagent call, active
     * spatial session, and cross-region teleport continuity) with Android Telecom.
     */
    fun syncVoiceSession(
        voiceState: VoiceSessionState,
        voiceContinuityActive: Boolean,
        isSpatialChannel: Boolean,
        activeCallLabel: String?,
        regionName: String?,
        incomingCall: IncomingVoiceCall?,
    ) {
        if (!_isTelecomRegistered.value) return

        // Always reconcile ringing incoming invites against pendingIncomingSession regardless of
        // whether spatial/multiagent voice or teleport continuity is currently live.
        if (incomingCall != null) {
            registerIncomingCall(incomingCall)
        } else {
            val stalePending = synchronized(lock) { pendingIncomingSession }
            if (stalePending != null && !stalePending.disconnected.get() && !stalePending.answered) {
                disconnectSessionAsync(stalePending, DisconnectCause.CANCELED)
            }
        }

        val isVoiceLive = voiceState == VoiceSessionState.CONNECTING ||
            voiceState == VoiceSessionState.CONNECTED ||
            voiceContinuityActive

        if (!isVoiceLive) {
            val current = synchronized(lock) { activeSession }
            if (current != null && !current.disconnected.get()) {
                val cause = if (current.isIncoming && !current.answered) {
                    DisconnectCause.CANCELED
                } else {
                    DisconnectCause.LOCAL
                }
                disconnectSessionAsync(current, cause)
            }
            return
        }

        val resolvedDisplayName = formatDisplayName(
            isSpatial = isSpatialChannel,
            activeCallLabel = activeCallLabel,
            regionName = regionName,
        )

        val (current, pending) = synchronized(lock) { activeSession to pendingIncomingSession }
        val isConnectingOrConnected = voiceState == VoiceSessionState.CONNECTING ||
            voiceState == VoiceSessionState.CONNECTED

        // Promote a pending incoming session into activeSession once voice transitions to a
        // multiagent channel (either from idle or after answering during spatial/multiagent voice).
        if (
            pending != null &&
            !pending.disconnected.get() &&
            !isSpatialChannel &&
            isConnectingOrConnected &&
            (pending.answered || current == null)
        ) {
            promotePendingIncomingSession(
                pending = pending,
                resolvedDisplayName = resolvedDisplayName,
                voiceState = voiceState,
            )
            return
        }

        if (current != null && !current.disconnected.get()) {
            // Case 1: Spatial session continuing across a region teleport / parcel transition.
            val spatialReuse = current.isSpatial && (isSpatialChannel || voiceContinuityActive)
            // Case 2: Incoming multiagent call answered and transitioning to connected.
            val incomingReuse = current.isIncoming && !isSpatialChannel
            // Case 3: Outgoing multiagent call already registered.
            val outgoingMultiagentReuse = !current.isSpatial && !current.isIncoming && !isSpatialChannel

            if (spatialReuse || incomingReuse || outgoingMultiagentReuse) {
                current.displayName = resolvedDisplayName
                _activeCallDisplayName.value = resolvedDisplayName
                if (incomingReuse && !current.answered) {
                    current.answered = true
                    scope.launch {
                        val handle = awaitHandleOrNull(current) ?: return@launch
                        if (!current.disconnected.get()) {
                            val _ = runCatching { handle.answerAudio() }
                        }
                    }
                }
                if (voiceState == VoiceSessionState.CONNECTED && !current.markedActive) {
                    current.markedActive = true
                    scope.launch {
                        val handle = awaitHandleOrNull(current) ?: return@launch
                        if (!current.disconnected.get()) {
                            val _ = runCatching { handle.setActive() }
                        }
                    }
                }
                return
            }

            // Switching call mode (e.g. spatial -> multiagent or multiagent -> spatial).
            disconnectSessionAsync(current, DisconnectCause.LOCAL)
        }

        val callId = if (isSpatialChannel) {
            SPATIAL_CALL_ID
        } else {
            "multiagent-${System.nanoTime()}"
        }
        startTelecomCall(
            callId = callId,
            displayName = resolvedDisplayName,
            direction = CallAttributesCompat.DIRECTION_OUTGOING,
            isSpatial = isSpatialChannel,
            markActiveImmediately = voiceState == VoiceSessionState.CONNECTED,
        )
    }

    /** Notifies Telecom that the user answered a ringing incoming call in-app or via notification. */
    fun onLocalCallAnswered(callId: String) {
        val target = synchronized(lock) {
            findMatchingSession(pendingIncomingSession, callId)
                ?: findMatchingSession(activeSession, callId)
        } ?: return
        target.answered = true
        scope.launch {
            val handle = awaitHandleOrNull(target) ?: return@launch
            if (!target.disconnected.get()) {
                val _ = runCatching { handle.answerAudio() }
            }
        }
    }

    /** Notifies Telecom that a ringing incoming call was rejected locally. */
    fun onIncomingCallRejectedLocally(callId: String? = null) {
        val target = synchronized(lock) {
            findUnansweredIncomingSession(pendingIncomingSession, callId)
                ?: findUnansweredIncomingSession(activeSession, callId)
        } ?: return
        disconnectSessionAsync(target, DisconnectCause.REJECTED)
    }

    /** Notifies Telecom that a ringing incoming call timed out without being answered. */
    fun onIncomingCallTimedOut(callId: String? = null) {
        val target = synchronized(lock) {
            findUnansweredIncomingSession(pendingIncomingSession, callId)
                ?: findUnansweredIncomingSession(activeSession, callId)
        } ?: return
        disconnectSessionAsync(target, DisconnectCause.MISSED)
    }

    /**
     * Tears down an answered pending incoming Telecom session when accepting the invite fails
     * (e.g. credential resolution failed), leaving any live [activeSession] untouched.
     */
    fun onIncomingCallAcceptFailed(callId: String) {
        val target = synchronized(lock) {
            findMatchingSession(pendingIncomingSession, callId)
        } ?: return
        disconnectSessionAsync(target, DisconnectCause.LOCAL)
    }

    /** Notifies Telecom that the local user hung up the active voice call. */
    fun onLocalHangUp() {
        val target = synchronized(lock) {
            val current = activeSession?.takeIf { !it.disconnected.get() }
            current ?: pendingIncomingSession?.takeIf { !it.disconnected.get() && it.answered }
        } ?: return
        disconnectSessionAsync(target, DisconnectCause.LOCAL)
    }

    /**
     * Requests a Telecom audio endpoint change matching [deviceType].
     * Returns `true` when a matching endpoint is available and the switch request was dispatched.
     */
    fun requestEndpointChange(deviceType: Int): Boolean {
        val current = synchronized(lock) {
            activeSession?.takeIf { !it.disconnected.get() }
                ?: pendingIncomingSession?.takeIf { !it.disconnected.get() }
        } ?: return false
        val hearingAidNames = runCatching { bridge.getHearingAidProductNames() }.getOrDefault(emptySet())
        val usbHeadsetNames = runCatching { bridge.getUsbHeadsetProductNames() }.getOrDefault(emptySet())
        val target = latestEndpoints.firstOrNull { endpoint ->
            projectEndpoint(endpoint, hearingAidNames, usbHeadsetNames)?.deviceType == deviceType
        } ?: return false
        scope.launch {
            val handle = awaitHandleOrNull(current) ?: return@launch
            if (!current.disconnected.get()) {
                val _ = runCatching { handle.requestEndpointChange(target) }
            }
        }
        return true
    }

    /**
     * Requests Android Telecom to reactivate the current call (`CallControlScope.setActive()`).
     * Returns `true` when an active, non-disconnected Telecom session exists and the request was
     * dispatched. Hold state clears and [onTelecomHoldChanged] (`false`) fires only after Telecom
     * confirms `setActive()` succeeded.
     */
    fun requestResumeCall(): Boolean {
        val current = synchronized(lock) { activeSession } ?: return false
        if (current.disconnected.get()) return false
        scope.launch {
            val handle = awaitHandleOrNull(current) ?: return@launch
            if (current.disconnected.get()) return@launch
            val activated = runCatching { handle.setActive() }.getOrDefault(false)
            if (activated && !current.disconnected.get() && synchronized(lock) { activeSession === current }) {
                current.markedActive = true
                _isCallOnHold.value = false
                onTelecomHoldChanged(false)
            }
        }
        return true
    }

    /** Disconnects any active or pending incoming Telecom calls and releases resources cleanly. */
    fun close() {
        val sessions = synchronized(lock) {
            listOfNotNull(activeSession, pendingIncomingSession).distinct()
        }
        sessions.forEach { session ->
            disconnectSessionAsync(session, DisconnectCause.LOCAL)
        }
    }

    private fun findMatchingSession(session: ActiveSession?, callId: String): ActiveSession? = session?.takeIf { !it.disconnected.get() && it.callId == callId }

    private fun findUnansweredIncomingSession(session: ActiveSession?, callId: String?): ActiveSession? = session?.takeIf {
        it.isIncoming &&
            !it.answered &&
            !it.disconnected.get() &&
            (callId == null || it.callId == callId)
    }

    private fun isPrimarySession(session: ActiveSession): Boolean = synchronized(lock) {
        activeSession === session || (activeSession == null && pendingIncomingSession === session)
    }

    private fun promotePendingIncomingSession(
        pending: ActiveSession,
        resolvedDisplayName: String,
        voiceState: VoiceSessionState,
    ) {
        val superseded: ActiveSession? = synchronized(lock) {
            if (pendingIncomingSession !== pending || pending.disconnected.get()) {
                return
            }
            val previousActive = activeSession
            activeSession = pending
            pendingIncomingSession = null
            previousActive
        }

        if (superseded != null && superseded !== pending && !superseded.disconnected.get()) {
            disconnectSessionAsync(superseded, DisconnectCause.LOCAL)
        }

        pending.displayName = resolvedDisplayName
        _activeCallDisplayName.value = resolvedDisplayName
        _hasActiveTelecomCall.value = true

        if (superseded != null) {
            if (_isCallOnHold.value) {
                _isCallOnHold.value = false
                onTelecomHoldChanged(false)
            }
            latestEndpoints = pending.availableEndpoints
            latestCurrentEndpoint = pending.currentEndpoint
            if (latestEndpoints.isNotEmpty() || latestCurrentEndpoint != null) {
                publishProjectedRouting()
            }
            val pendingMuted = pending.lastMuted
            if (pendingMuted != null && lastReportedMute != pendingMuted) {
                lastReportedMute = pendingMuted
                onTelecomMuteChanged(pendingMuted)
            }
        }

        if (!pending.answered) {
            pending.answered = true
            scope.launch {
                val handle = awaitHandleOrNull(pending) ?: return@launch
                if (!pending.disconnected.get()) {
                    val _ = runCatching { handle.answerAudio() }
                }
            }
        }
        if (voiceState == VoiceSessionState.CONNECTED && !pending.markedActive) {
            pending.markedActive = true
            scope.launch {
                val handle = awaitHandleOrNull(pending) ?: return@launch
                if (!pending.disconnected.get()) {
                    val _ = runCatching { handle.setActive() }
                }
            }
        }
    }

    private fun startTelecomCall(
        callId: String,
        displayName: String,
        direction: Int,
        isSpatial: Boolean,
        markActiveImmediately: Boolean = false,
        asPendingIncoming: Boolean = false,
    ) {
        val isIncoming = direction == CallAttributesCompat.DIRECTION_INCOMING
        val session = ActiveSession(
            callId = callId,
            isIncoming = isIncoming,
            isSpatial = isSpatial,
            displayName = displayName,
            answered = !isIncoming,
            markedActive = markActiveImmediately,
        )
        val shouldUpdatePrimaryUiState = synchronized(lock) {
            if (asPendingIncoming) {
                pendingIncomingSession = session
                activeSession == null
            } else {
                activeSession = session
                true
            }
        }
        _hasActiveTelecomCall.value = true
        if (shouldUpdatePrimaryUiState) {
            _activeCallDisplayName.value = displayName
            _isCallOnHold.value = false
            lastReportedMute = null
        }

        val request = TelecomCallRequest(
            callId = callId,
            displayName = displayName,
            addressUri = buildTelecomAddressUri(callId),
            direction = direction,
            isSpatial = isSpatial,
        )

        session.job = scope.launch {
            val collectorJobs = mutableListOf<Job>()
            try {
                bridge.addCall(
                    request = request,
                    onAnswer = { _ ->
                        if (session.disconnected.get()) return@addCall
                        val wasAnswered = session.answered
                        session.answered = true
                        if (!wasAnswered && session.isIncoming) {
                            onTelecomAnswerIncoming(session.callId)
                        }
                    },
                    onDisconnect = { _ ->
                        session.disconnectSent.set(true)
                        val firstDisconnect = session.disconnected.compareAndSet(false, true)
                        val wasPendingAlongsideActive = synchronized(lock) {
                            pendingIncomingSession === session &&
                                activeSession != null &&
                                activeSession !== session
                        }
                        clearSessionIfCurrent(session)
                        if (firstDisconnect) {
                            if (session.isIncoming && !session.answered) {
                                onTelecomRejectIncoming(session.callId)
                            } else if (!wasPendingAlongsideActive) {
                                onTelecomHangUp()
                            }
                        }
                    },
                    onSetActive = {
                        if (session.disconnected.get()) return@addCall
                        session.markedActive = true
                        if (isPrimarySession(session)) {
                            _isCallOnHold.value = false
                            onTelecomHoldChanged(false)
                        }
                    },
                    onSetInactive = {
                        if (session.disconnected.get()) return@addCall
                        if (isPrimarySession(session)) {
                            _isCallOnHold.value = true
                            onTelecomHoldChanged(true)
                        }
                    },
                    onSessionReady = { handle ->
                        if (session.disconnected.get()) {
                            if (session.disconnectSent.compareAndSet(false, true)) {
                                withContext(NonCancellable) {
                                    val _ = runCatching { handle.disconnect(session.disconnectCauseCode) }
                                }
                            }
                            val _ = session.handleDeferred.complete(handle)
                            return@addCall
                        }
                        val _ = session.handleDeferred.complete(handle)
                        if (session.disconnected.get()) {
                            if (session.disconnectSent.compareAndSet(false, true)) {
                                withContext(NonCancellable) {
                                    val _ = runCatching { handle.disconnect(session.disconnectCauseCode) }
                                }
                            }
                            return@addCall
                        }
                        setTelecomOwnership(true)
                        if (markActiveImmediately) {
                            val _ = runCatching { handle.setActive() }
                        }
                        collectorJobs += launch {
                            handle.availableEndpoints.collect { endpoints ->
                                if (session.disconnected.get()) return@collect
                                session.availableEndpoints = endpoints
                                if (isPrimarySession(session)) {
                                    latestEndpoints = endpoints
                                    publishProjectedRouting()
                                }
                            }
                        }
                        collectorJobs += launch {
                            handle.currentEndpoint.collect { endpoint ->
                                if (session.disconnected.get()) return@collect
                                session.currentEndpoint = endpoint
                                if (isPrimarySession(session)) {
                                    latestCurrentEndpoint = endpoint
                                    publishProjectedRouting()
                                }
                            }
                        }
                        collectorJobs += launch {
                            handle.isMuted.collect { muted ->
                                if (session.disconnected.get()) return@collect
                                session.lastMuted = muted
                                if (isPrimarySession(session) && lastReportedMute != muted) {
                                    lastReportedMute = muted
                                    onTelecomMuteChanged(muted)
                                }
                            }
                        }
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Telecom rejected addCall (e.g., restricted/work profile): fall back gracefully.
                session.handleDeferred.cancel()
            } finally {
                collectorJobs.forEach { it.cancel() }
                session.disconnected.set(true)
                if (session.handleDeferred.isCompleted &&
                    !session.handleDeferred.isCancelled &&
                    session.disconnectSent.compareAndSet(false, true)
                ) {
                    withContext(NonCancellable) {
                        val handle = runCatching { session.handleDeferred.await() }.getOrNull()
                        if (handle != null) {
                            val _ = runCatching { handle.disconnect(session.disconnectCauseCode) }
                        }
                    }
                }
                clearSessionIfCurrent(session)
            }
        }
    }

    private fun disconnectSessionAsync(session: ActiveSession, causeCode: Int) {
        val shouldDisconnect = synchronized(lock) {
            if (session.disconnected.get()) {
                false
            } else {
                session.disconnectCauseCode = causeCode
                session.disconnected.compareAndSet(false, true)
            }
        }
        if (!shouldDisconnect) return
        clearSessionIfCurrent(session)
        scope.launch {
            val handle = withTimeoutOrNull(PRE_READY_DISCONNECT_TIMEOUT_MS) {
                awaitHandleOrNull(session)
            }
            if (handle != null && session.disconnectSent.compareAndSet(false, true)) {
                withContext(NonCancellable) {
                    val _ = runCatching { handle.disconnect(session.disconnectCauseCode) }
                }
            }
            session.job?.cancel()
        }
    }

    private suspend fun awaitHandleOrNull(session: ActiveSession): TelecomCallSessionHandle? = runCatching {
        session.handleDeferred.await()
    }.getOrNull()

    private fun clearSessionIfCurrent(session: ActiveSession) {
        var clearedActive = false
        var clearedPending = false
        var remainingSession: ActiveSession? = null
        synchronized(lock) {
            if (activeSession === session) {
                activeSession = null
                clearedActive = true
            }
            if (pendingIncomingSession === session) {
                pendingIncomingSession = null
                clearedPending = true
            }
            remainingSession = activeSession ?: pendingIncomingSession
        }
        if (!clearedActive && !clearedPending) return

        val remaining = remainingSession
        if (remaining == null) {
            latestEndpoints = emptyList()
            latestCurrentEndpoint = null
            lastReportedMute = null
            _hasActiveTelecomCall.value = false
            _isCallOnHold.value = false
            _activeCallDisplayName.value = null
            _telecomRoutingState.value = VoiceAudioRoutingState()
            setTelecomOwnership(false)
        } else if (clearedActive) {
            _activeCallDisplayName.value = remaining.displayName
            _hasActiveTelecomCall.value = true
            if (_isCallOnHold.value) {
                _isCallOnHold.value = false
                onTelecomHoldChanged(false)
            }
            latestEndpoints = remaining.availableEndpoints
            latestCurrentEndpoint = remaining.currentEndpoint
            publishProjectedRouting()
            val remainingMuted = remaining.lastMuted
            if (remainingMuted != null && lastReportedMute != remainingMuted) {
                lastReportedMute = remainingMuted
                onTelecomMuteChanged(remainingMuted)
            }
        }
    }

    private fun setTelecomOwnership(owned: Boolean) {
        if (telecomOwned == owned) return
        telecomOwned = owned
        onTelecomOwnershipChanged(owned)
    }

    private fun publishProjectedRouting() {
        val hearingAidNames = runCatching { bridge.getHearingAidProductNames() }.getOrDefault(emptySet())
        val usbHeadsetNames = runCatching { bridge.getUsbHeadsetProductNames() }.getOrDefault(emptySet())
        val projected = projectRoutingState(
            availableEndpoints = latestEndpoints,
            currentEndpoint = latestCurrentEndpoint,
            hearingAidProductNames = hearingAidNames,
            usbHeadsetProductNames = usbHeadsetNames,
        )
        _telecomRoutingState.value = projected
        onTelecomRoutingChanged(projected.availableRoutes, projected.activeRoute)
    }

    private class AndroidTelecomCallsBridge(
        private val appContext: Context,
    ) : TelecomCallsBridge {
        private val callsManager: CallsManager = CallsManager(appContext)
        private val audioManager: AudioManager? =
            appContext.getSystemService(AudioManager::class.java)

        override fun registerAppWithTelecom() {
            callsManager.registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE)
        }

        override suspend fun addCall(
            request: TelecomCallRequest,
            onAnswer: suspend (Int) -> Unit,
            onDisconnect: suspend (Int) -> Unit,
            onSetActive: suspend () -> Unit,
            onSetInactive: suspend () -> Unit,
            onSessionReady: suspend (TelecomCallSessionHandle) -> Unit,
        ) {
            val attributes = CallAttributesCompat(
                displayName = request.displayName,
                address = request.addressUri.toUri(),
                direction = request.direction,
                callType = CallAttributesCompat.CALL_TYPE_AUDIO_CALL,
                callCapabilities = CallAttributesCompat.SUPPORTS_SET_INACTIVE,
            )
            callsManager.addCall(
                callAttributes = attributes,
                onAnswer = onAnswer,
                onDisconnect = { cause -> onDisconnect(cause.code) },
                onSetActive = onSetActive,
                onSetInactive = onSetInactive,
            ) {
                val handle = AndroidCallSessionHandle(this)
                launch {
                    onSessionReady(handle)
                }
            }
        }

        @SuppressLint("InlinedApi")
        override fun getHearingAidProductNames(): Set<String> = queryDeviceProductNames(AudioDeviceInfo.TYPE_HEARING_AID)

        override fun getUsbHeadsetProductNames(): Set<String> = queryDeviceProductNames(AudioDeviceInfo.TYPE_USB_HEADSET)

        private fun queryDeviceProductNames(targetType: Int): Set<String> {
            val am = audioManager ?: return emptySet()
            val names = LinkedHashSet<String>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { am.availableCommunicationDevices }.getOrDefault(emptyList())
                    .asSequence()
                    .filter { it.type == targetType }
                    .mapNotNull { it.productName?.toString()?.trim()?.takeIf { n -> n.isNotEmpty() } }
                    .forEach { val _ = names.add(it) }
            }
            runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }
                .getOrDefault(emptyList())
                .asSequence()
                .filter { it.type == targetType }
                .mapNotNull { it.productName?.toString()?.trim()?.takeIf { n -> n.isNotEmpty() } }
                .forEach { val _ = names.add(it) }
            return names
        }
    }

    private class AndroidCallSessionHandle(
        private val scope: CallControlScope,
    ) : TelecomCallSessionHandle {
        override val currentEndpoint: Flow<TelecomCallEndpoint> = scope.currentCallEndpoint.map { it.toModel() }

        override val availableEndpoints: Flow<List<TelecomCallEndpoint>> =
            scope.availableEndpoints.map { list -> list.map { it.toModel() } }

        override val isMuted: Flow<Boolean> = scope.isMuted

        override suspend fun setActive(): Boolean = scope.setActive() is CallControlResult.Success

        override suspend fun setInactive(): Boolean = scope.setInactive() is CallControlResult.Success

        override suspend fun answerAudio(): Boolean = scope.answer(CallAttributesCompat.CALL_TYPE_AUDIO_CALL) is CallControlResult.Success

        override suspend fun disconnect(causeCode: Int): Boolean = scope.disconnect(DisconnectCause(causeCode)) is CallControlResult.Success

        override suspend fun requestEndpointChange(endpoint: TelecomCallEndpoint): Boolean {
            val raw = endpoint.rawEndpoint ?: return false
            return scope.requestEndpointChange(raw) is CallControlResult.Success
        }

        private fun CallEndpointCompat.toModel(): TelecomCallEndpoint = TelecomCallEndpoint(
            id = identifier.toString(),
            name = name.toString(),
            type = type,
            rawEndpoint = this,
        )
    }

    companion object {
        internal const val SPATIAL_CALL_ID: String = "spatial-voice"
        internal const val PRE_READY_DISCONNECT_TIMEOUT_MS: Long = 2_000L
        private const val DEFAULT_CALL_LABEL: String = "Voice Call"
        private const val DEFAULT_SPATIAL_LABEL: String = "Spatial Voice"

        internal fun buildTelecomAddressUri(callId: String): String {
            val sanitized = callId.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
                .ifEmpty { "voice" }
            return "sip:$sanitized@linkpoint.app"
        }

        internal fun formatDisplayName(
            isSpatial: Boolean,
            activeCallLabel: String?,
            regionName: String?,
        ): String {
            if (isSpatial) {
                val cleanRegion = regionName?.trim()?.takeIf { it.isNotEmpty() }
                return if (cleanRegion != null) {
                    "$DEFAULT_SPATIAL_LABEL · $cleanRegion"
                } else {
                    activeCallLabel?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_SPATIAL_LABEL
                }
            }
            return activeCallLabel?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CALL_LABEL
        }

        internal fun isHearingAidEndpoint(
            endpointName: String,
            hearingAidProductNames: Set<String>,
        ): Boolean {
            val clean = endpointName.trim()
            if (hearingAidProductNames.any { it.equals(clean, ignoreCase = true) }) {
                return true
            }
            val lower = clean.lowercase()
            return lower.contains("hearing aid") ||
                lower.contains("hearingaid") ||
                lower.contains("asha")
        }

        @SuppressLint("InlinedApi")
        internal fun projectEndpoint(
            endpoint: TelecomCallEndpoint,
            hearingAidProductNames: Set<String> = emptySet(),
            usbHeadsetProductNames: Set<String> = emptySet(),
        ): VoiceAudioRoute? {
            val cleanName = endpoint.name.trim().takeIf { it.isNotEmpty() }
            return when (endpoint.type) {
                CallEndpointCompat.TYPE_SPEAKER -> VoiceAudioRoute(
                    deviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                    kind = VoiceAudioRouteKind.SPEAKER,
                    productName = null,
                )

                CallEndpointCompat.TYPE_EARPIECE -> VoiceAudioRoute(
                    deviceType = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                    kind = VoiceAudioRouteKind.EARPIECE,
                    productName = null,
                )

                CallEndpointCompat.TYPE_WIRED_HEADSET -> {
                    val isUsb = cleanName != null &&
                        usbHeadsetProductNames.any { it.equals(cleanName, ignoreCase = true) }
                    if (isUsb) {
                        VoiceAudioRoute(
                            deviceType = AudioDeviceInfo.TYPE_USB_HEADSET,
                            kind = VoiceAudioRouteKind.USB_HEADSET,
                            productName = cleanName,
                        )
                    } else {
                        VoiceAudioRoute(
                            deviceType = AudioDeviceInfo.TYPE_WIRED_HEADSET,
                            kind = VoiceAudioRouteKind.WIRED_HEADSET,
                            productName = cleanName,
                        )
                    }
                }

                CallEndpointCompat.TYPE_BLUETOOTH -> {
                    if (isHearingAidEndpoint(endpoint.name, hearingAidProductNames)) {
                        VoiceAudioRoute(
                            deviceType = AudioDeviceInfo.TYPE_HEARING_AID,
                            kind = VoiceAudioRouteKind.HEARING_AID,
                            productName = cleanName,
                        )
                    } else {
                        VoiceAudioRoute(
                            deviceType = AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                            kind = VoiceAudioRouteKind.BLUETOOTH,
                            productName = cleanName,
                        )
                    }
                }

                else -> null
            }
        }

        internal fun projectRoutingState(
            availableEndpoints: List<TelecomCallEndpoint>,
            currentEndpoint: TelecomCallEndpoint?,
            hearingAidProductNames: Set<String> = emptySet(),
            usbHeadsetProductNames: Set<String> = emptySet(),
        ): VoiceAudioRoutingState {
            val routesByType = LinkedHashMap<Int, VoiceAudioRoute>()
            for (endpoint in availableEndpoints) {
                val route = projectEndpoint(endpoint, hearingAidProductNames, usbHeadsetProductNames)
                    ?: continue
                val existing = routesByType[route.deviceType]
                if (existing == null || (existing.productName == null && route.productName != null)) {
                    routesByType[route.deviceType] = route
                }
            }
            val activeRoute = currentEndpoint?.let { current ->
                projectEndpoint(current, hearingAidProductNames, usbHeadsetProductNames)?.let { projected ->
                    routesByType[projected.deviceType] ?: projected
                }
            }
            return VoiceAudioRoutingState(
                availableRoutes = routesByType.values.toList(),
                activeRoute = activeRoute,
            )
        }
    }
}
