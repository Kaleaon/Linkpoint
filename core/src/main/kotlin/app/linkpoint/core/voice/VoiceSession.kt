@file:Suppress("ktlint:standard:filename")

package app.linkpoint.core.voice

import app.linkpoint.core.BackgroundPowerProfile
import app.linkpoint.core.net.HttpStatusException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/**
 * One WebRTC voice channel session: one engine peer connection, one
 * "SLData" channel, one region (or one multiagent channel).
 *
 * Negotiation order is the mandatory sequence (official viewer
 * `llvoicewebrtc.cpp`): parcel info first for local channels, peer
 * connection created, "SLData" created BEFORE createOffer(), Opus-munged
 * offer, provision POST, answer applied, only then ICE trickle —
 * candidates gathered earlier are queued, never sent early (premature
 * trickle without a viewer_session is a known HTTP 400/500 cause).
 *
 * Threading: engine callbacks arrive on engine threads and only append
 * to the ICE deque (a small synchronized block — candidates are few and
 * small) or funnel onto the session scope. Nothing here runs on, or
 * allocates in, an audio callback; capture/render live inside the
 * engine. The fastest path is the 100 ms spatial ticker, which reads a
 * single-slot AtomicReference (latest position wins — backpressure by
 * construction).
 *
 * Trunk note: linkpoint-base uses kotlinx.atomicfu here (`AtomicRef`,
 * `SynchronizedObject`); the trunk is JVM-only, so this uses
 * `java.util.concurrent.atomic.AtomicReference` and plain `Any()` locks
 * with Kotlin's `synchronized` (the `SoundFetcher` idiom) — same
 * semantics, and `flushIce` assigns the batch directly through the
 * synchronized block.
 */
class VoiceChannelSession(
    private val signaling: VoiceSignaling,
    private val caps: () -> Map<String, String>,
    private val engine: VoiceEngine,
    parentScope: CoroutineScope,
    private val gridKey: () -> String?,
    private val trickleFlushIntervalMs: Long = TRICKLE_FLUSH_INTERVAL_MS,
    private val spatialIntervalMs: Long = SlData.POSITION_UPDATE_INTERVAL_MS,
    /**
     * The local user's id (U-62): needed to recognise a moderator-mute
     * aimed at us (self-muted event + mic cut). Null when the caller
     * does not know it — self-mute handling is then disabled and
     * `"m"` frames only fold into the participants map.
     */
    private val localAgentId: UUID? = null,
    /** The voice-processing settings to hand the engine at join time (U-62). */
    private val voiceProcessingSettings: () -> VoiceProcessingSettings = { VoiceProcessingSettings.DEFAULT },
    /** Cached ICE servers from a prior provision answer; empty falls back to grid STUN defaults. */
    private val initialIceServers: () -> List<IceServerConfig> = { emptyList() },
    /** Invoked when provisioning returns a non-empty list of ICE servers so the controller can cache them. */
    private val onIceServersProvisioned: (List<IceServerConfig>) -> Unit = {},
    /** Grace period after ICE enters DISCONNECTED before falling back to session re-provision. */
    private val iceDisconnectGraceMs: Long = ICE_DISCONNECT_GRACE_MS,
    /** Maximum duration for the trickle flush loop if `onIceGatheringComplete` never fires. */
    private val iceGatheringTimeoutMs: Long = ICE_GATHERING_TIMEOUT_MS,
    /** Invoked when ICE transitions to CONNECTED/COMPLETED so the controller can reset retry budgets. */
    private val onIceConnected: () -> Unit = {},
    /** Power profile driving foreground vs background-paused spatial update throttling. */
    private val powerProfile: StateFlow<BackgroundPowerProfile> = MutableStateFlow(BackgroundPowerProfile.FOREGROUND),
    /** Monotonic clock in milliseconds for spatial throttle deadlines. */
    private val monotonicClock: () -> Long = { System.nanoTime() / 1_000_000L },
    /**
     * Invoked synchronously inside ICE failure teardown before [state] transitions to [VoiceSessionState.FAILED],
     * allowing the controller to park offline recovery or schedule retries without racing state observers.
     */
    private val onIceFailed: () -> Unit = {},
) {
    private val scope: CoroutineScope =
        CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))

    private val _state = MutableStateFlow(VoiceSessionState.IDLE)
    val state: StateFlow<VoiceSessionState> = _state

    private val _failure = MutableStateFlow<String?>(null)

    /** Why the session reached FAILED, when it did. */
    val failure: StateFlow<String?> = _failure

    private val _participants = MutableStateFlow<Map<UUID, VoiceParticipant>>(emptyMap())
    val participants: StateFlow<Map<UUID, VoiceParticipant>> = _participants

    private val _parcelVoice = MutableStateFlow<ParcelVoiceInfo?>(null)

    /** The parcel voice info this session's join negotiated from, when it asked. */
    val parcelVoice: StateFlow<ParcelVoiceInfo?> = _parcelVoice

    private val _events = MutableSharedFlow<VoiceEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<VoiceEvent> = _events

    private val _hasMicrophoneCapture = MutableStateFlow(false)

    /** True when the active peer connection attached a microphone capture track; false when listen-only or idle. */
    val hasMicrophoneCapture: StateFlow<Boolean> = _hasMicrophoneCapture

    private val _listenOnly = MutableStateFlow(false)

    /** True when the peer joined without a microphone capture track (e.g. `RECORD_AUDIO` denied). */
    val listenOnly: StateFlow<Boolean> = _listenOnly

    private val _moderatorMuted = MutableStateFlow(false)

    /** True while a parcel/estate moderator has muted the local user on a spatial channel. */
    val moderatorMuted: StateFlow<Boolean> = _moderatorMuted

    /** Alias for [moderatorMuted] reflecting whether a moderator currently has the local user muted. */
    val selfModeratorMuted: StateFlow<Boolean> = _moderatorMuted

    private val _audioFocusSuspended = MutableStateFlow(false)

    /** True while platform audio focus has suspended local microphone capture and remote voice audio. */
    val audioFocusSuspended: StateFlow<Boolean> = _audioFocusSuspended

    private val audioFocusVersion = AtomicLong(0L)
    private val _audioFocusSuspendedVersioned = MutableStateFlow(0L to false)
    internal val audioFocusSuspendedVersioned: StateFlow<Pair<Long, Boolean>> = _audioFocusSuspendedVersioned

    private fun updateAudioFocusSuspended(suspended: Boolean) {
        _audioFocusSuspended.value = suspended
        _audioFocusSuspendedVersioned.value = audioFocusVersion.incrementAndGet() to suspended
    }

    @Volatile
    var isPrimary: Boolean = true
        private set

    @Volatile
    private var microphoneEnabled: Boolean = true

    @Volatile private var peer: VoicePeerConnection? = null

    @Volatile private var dataChannel: VoiceDataChannel? = null
    private var viewerSession: String? = null

    @Volatile private var remoteDescriptionSet = false

    @Volatile private var iceGatheringComplete = false

    @Volatile private var joinSent = false
    private val leaving = AtomicBoolean(false)
    private val iceFailureHandled = AtomicBoolean(false)
    private val iceGraceLock = Any()
    private var iceDisconnectGraceJob: Job? = null
    private var trickleFlushJob: Job? = null
    private val renegotiationMutex = Mutex()
    private val renegotiationPending = AtomicBoolean(false)

    /** Candidates gathered before the answer lands; drained by the flush loop. */
    private val pendingIce = ArrayDeque<VoiceCandidate>()
    private val pendingIceLock = Any()

    /** Whether this session joined the spatial (proximal) channel — moderation is spatial-only by construction. */
    @Volatile
    private var isSpatial: Boolean = false

    /** Whether a moderator currently has the local user muted (U-62); the event fires only on change. */
    @Volatile
    private var moderatorMutedSelf: Boolean = false

    /**
     * Moderator-mute flags that arrived before their participant's join
     * frame (U-62 — the viewer's 1.5 s retry, `llvoicewebrtc.cpp:3549-3572`:
     * an `"m"` frame can arrive before the join frame). Keyed by agent
     * id, applied when the participant joins; a later frame for the
     * same id overwrites. The gain frame has the same race in theory;
     * the viewer retries only `"m"`, so this map is mute-only.
     */
    private val pendingModeratorMute = mutableMapOf<UUID, Boolean>()
    private val pendingModeratorMuteLock = Any()

    private data class SpatialUpdate(
        val sp: SlData.GlobalPos,
        val sh: SlData.Heading,
        val lp: SlData.GlobalPos,
        val lh: SlData.Heading,
    )

    /** Latest spatial update awaiting the ticker; single slot, latest wins. */
    private val pendingSpatial: AtomicReference<SpatialUpdate?> = AtomicReference(null)
    private var lastSentSpatial: SpatialUpdate? = null
    private val spatialWake = Channel<Unit>(Channel.CONFLATED)
    private val _spatialTickerWakeCount = MutableStateFlow(0L)
    internal val spatialTickerWakeCount: Long get() = _spatialTickerWakeCount.value

    /** [spatialTickerWakeCount] as a flow, so tests await the emission instead of polling it. */
    internal val spatialTickerWakeCountFlow: StateFlow<Long> = _spatialTickerWakeCount.asStateFlow()

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    /**
     * Join [spec]. [availability] is the controller's current gate state:
     * an explicit non-WebRTC answer is a hard refusal; Unknown proceeds
     * and lets the parcel check (and ultimately the provision POST)
     * decide, for grids that never answer SimulatorFeatures.
     */
    suspend fun join(spec: VoiceChannelSpec, primary: Boolean = true, availability: VoiceAvailability) {
        check(_state.value == VoiceSessionState.IDLE) { "Voice session is not idle" }
        if (availability is VoiceAvailability.Unavailable) {
            fail(availability.reason)
            throw VoiceException(availability.reason, VoiceFailureKind.PERMANENT)
        }
        isPrimary = primary
        _state.value = VoiceSessionState.CONNECTING
        try {
            val provisionUrl = caps()["ProvisionVoiceAccountRequest"]
                ?: throw VoiceException(
                    message = "ProvisionVoiceAccountRequest cap not granted",
                    kind = VoiceFailureKind.PERMANENT,
                    failure = VoiceFailure.MissingCapability("ProvisionVoiceAccountRequest"),
                )
            val channelFields = LinkedHashMap<String, Any?>()
            isSpatial = spec is VoiceChannelSpec.Local

            when (spec) {
                is VoiceChannelSpec.Local -> {
                    channelFields["channel_type"] = "local"
                    var parcelId = spec.parcelLocalId
                    // Ask the parcel first — it can veto voice (empty
                    // channel_uri) and supplies the parcel id.
                    val parcelCap = caps()["ParcelVoiceInfoRequest"]
                    if (parcelCap != null) {
                        val info = signaling.parcelVoiceInfo(parcelCap)
                        if (info != null) {
                            _parcelVoice.value = info
                            if (info.voiceServerType.isNotEmpty() &&
                                info.voiceServerType != WEBRTC_VOICE_SERVER_TYPE
                            ) {
                                throw VoiceException(
                                    "Parcel voice server is ${info.voiceServerType}, not WebRTC",
                                    VoiceFailureKind.PERMANENT,
                                )
                            }
                            if (info.channelUri.isEmpty()) {
                                throw VoiceException("Voice is disabled on this parcel", VoiceFailureKind.PERMANENT)
                            }
                            if (parcelId == null && info.parcelLocalId != 0) {
                                parcelId = info.parcelLocalId
                            }
                        }
                    }
                    if (parcelId != null) {
                        channelFields["parcel_local_id"] = parcelId
                    }
                }

                is VoiceChannelSpec.Multiagent -> {
                    channelFields["channel_type"] = "multiagent"
                    channelFields["channel"] = spec.channel
                    channelFields["credentials"] = spec.credentials
                }
            }

            val cachedServers = initialIceServers()
            val iceServers = if (cachedServers.isNotEmpty()) {
                cachedServers
            } else {
                IceServerConfig.defaultStunServers(gridKey())
            }
            val pc = engine.createPeerConnection(iceServers)
            peer = pc
            pc.listener = peerListener
            // Hand the engine the voice-processing settings (U-62): the
            // engine applies them where its platform allows (WebRTC APM
            // / OS effect); the default engine implementation is a no-op.
            try {
                engine.applyVoiceProcessing(voiceProcessingSettings())
            } catch (e: Exception) { /* processing is best-effort; the join continues */ }

            // SLData BEFORE createOffer, or the offer has no SCTP m-line
            // and the voice server rejects spatial control.
            val dc = pc.createDataChannel("SLData")
            dataChannel = dc
            dc.listener = channelListener

            val micAttached = pc.addMicrophoneTrack()
            _hasMicrophoneCapture.value = micAttached
            _listenOnly.value = !micAttached
            if (!micAttached) {
                microphoneEnabled = false
            }
            pc.setMicrophoneEnabled(if (micAttached) microphoneEnabled else false)

            val offer = pc.createOffer()
            val munged = SdpMunger.mungeSecondLifeOpusSdp(offer)
            pc.setLocalDescription(munged)

            val answer = when (val provisionResult = signaling.provisionResult(provisionUrl, channelFields, munged)) {
                is VoiceSignaling.ProvisionResult.Success -> provisionResult.answer

                is VoiceSignaling.ProvisionResult.Failure -> throw VoiceException(
                    message = provisionResult.reason,
                    kind = if (provisionResult.retryable) VoiceFailureKind.TRANSIENT else VoiceFailureKind.PERMANENT,
                    httpStatus = provisionResult.httpCode,
                    failure = VoiceFailure.SignalingError(
                        httpCode = provisionResult.httpCode,
                        detail = provisionResult.reason,
                    ),
                )
            }
            viewerSession = answer.viewerSession
            if (answer.iceServers.isNotEmpty()) {
                onIceServersProvisioned(answer.iceServers)
                pc.updateIceServers(answer.iceServers)
            }
            pc.setRemoteDescription(answer.answerSdp)
            remoteDescriptionSet = true
            _state.value = VoiceSessionState.CONNECTED
            maybeSendJoin()
            startTrickleFlush()
            if (isSpatial) {
                startSpatialTicker()
            }
        } catch (e: CancellationException) {
            scope.cancel()
            closePeer()
            if (_state.value != VoiceSessionState.CLOSING) {
                _state.value = VoiceSessionState.CLOSED
            }
            throw e
        } catch (e: VoiceException) {
            fail(e.message ?: "Voice failed")
            scope.cancel()
            closePeer()
            throw e
        } catch (e: Exception) {
            val kind = when {
                e is HttpStatusException ->
                    if (e.isPermanentClientError) VoiceFailureKind.PERMANENT else VoiceFailureKind.TRANSIENT

                e is IOException || e is TimeoutException -> VoiceFailureKind.TRANSIENT

                else -> VoiceFailureKind.PERMANENT
            }
            val status = (e as? HttpStatusException)?.status
            fail(e.message ?: "Voice failed")
            scope.cancel()
            closePeer()
            throw VoiceException(e.message ?: "Voice failed", kind = kind, httpStatus = status, cause = e)
        }
    }

    /** Idempotent. Sends the SLData leave frame and the logout POST (404 benign), then frees the peer. */
    suspend fun leave() {
        when (_state.value) {
            VoiceSessionState.CLOSED, VoiceSessionState.CLOSING -> return
            else -> Unit
        }
        if (!leaving.compareAndSet(false, true)) return
        _state.value = VoiceSessionState.CLOSING
        val callerJob = coroutineContext[Job]
        // NonCancellable: a caller being cancelled mid-leave (a region
        // switch cancelling the caps job is the realistic case) must not
        // strand the engine peer half-closed.
        withContext(NonCancellable) {
            cancelIceDisconnectGraceTimer()
            cancelSessionCoroutines(callerJob)
            try {
                if (dataChannel?.isOpen == true) sendData(SlData.leaveFrame())
            } catch (e: Exception) { /* channel already gone */ }
            val session = viewerSession
            val provisionUrl = caps()["ProvisionVoiceAccountRequest"]
            if (session != null && provisionUrl != null) {
                try {
                    signaling.logout(provisionUrl, session)
                } catch (e: Exception) { /* teardown continues regardless */ }
            }
            closePeer()
            _state.value = VoiceSessionState.CLOSED
        }
    }

    private suspend fun cancelSessionCoroutines(callerJob: Job?) {
        val scopeJob = scope.coroutineContext[Job]
        val siblingJobs = scopeJob?.children?.filter { it !== callerJob }?.toList().orEmpty()
        scope.cancel()
        for (job in siblingJobs) {
            job.join()
        }
    }

    private fun fail(reason: String) {
        _failure.value = reason
        _state.value = VoiceSessionState.FAILED
    }

    private fun closePeer() {
        spatialWake.close()
        val dc = dataChannel
        val currentPeer = peer
        dataChannel = null
        peer = null
        try {
            dc?.close()
        } catch (e: Exception) { /* already gone */ }
        try {
            currentPeer?.close()
        } catch (e: Exception) { /* already gone */ }
        moderatorMutedSelf = false
        _hasMicrophoneCapture.value = false
        _listenOnly.value = false
        _moderatorMuted.value = false
        updateAudioFocusSuspended(false)
    }

    // ------------------------------------------------------------------
    // Controls (callable from any thread)
    // ------------------------------------------------------------------

    fun setMicrophoneEnabled(enabled: Boolean) {
        val currentPeer = peer
        if (enabled && (_listenOnly.value || moderatorMutedSelf || (currentPeer != null && !_hasMicrophoneCapture.value))) {
            microphoneEnabled = false
            currentPeer?.setMicrophoneEnabled(false)
            return
        }
        microphoneEnabled = enabled
        currentPeer?.setMicrophoneEnabled(enabled)
    }

    /**
     * Re-acquire platform audio focus and unmute remote speaker playback without
     * changing local microphone mute, listen-only, or moderator-mute state.
     *
     * @return `true` if audio focus is active (or was successfully reacquired), `false` if
     *   the session is not connected or the platform denied the focus request.
     */
    fun resumeAudioFocus(): Boolean {
        val currentPeer = peer ?: return false
        if (_state.value != VoiceSessionState.CONNECTED) return false
        val resumed = currentPeer.resumeAudioFocus()
        updateAudioFocusSuspended(!resumed)
        return resumed
    }

    /**
     * Trigger an ICE restart after a mobile network handover (e.g. Wi-Fi <-> cellular)
     * so an active voice call can re-establish media without tearing down the session.
     */
    fun onNetworkHandover() {
        if (_state.value != VoiceSessionState.CONNECTED) return
        scheduleIceRestart()
    }

    /** Region-crossing primary swap: a frame, not a renegotiation. */
    fun setPrimary(primary: Boolean) {
        if (isPrimary == primary) return
        isPrimary = primary
        joinSent = false
        maybeSendJoin()
    }

    fun setPeerMuted(agentId: UUID, muted: Boolean) {
        sendData(SlData.muteFrame(agentId, muted))
    }

    /** [initialJoin] selects the viewer's x200 join scale vs the x220 slider scale. */
    fun setPeerVolume(agentId: UUID, volume: Float, initialJoin: Boolean) {
        sendData(SlData.gainFrame(agentId, volume, initialJoin))
    }

    // ------------------------------------------------------------------
    // Moderation (U-62) — the outbound cap half. The caller must have
    // checked eligibility (VoiceModeration.isNearbyChatModerator) first;
    // these verbs only POST. Each returns false when the region never
    // granted SpatialVoiceModerationRequest or the POST itself failed —
    // the viewer likewise only logs the outcome; the result arrives
    // over SLData as "m" frames.
    // ------------------------------------------------------------------

    /** Mute one participant's voice (moderator action) with typed failure details. */
    suspend fun moderateMuteResult(agentId: UUID): VoiceActionResult = moderateResult(VoiceModeration.Operand.MUTE, agentId)

    /** Unmute one participant's voice (moderator action) with typed failure details. */
    suspend fun moderateUnmuteResult(agentId: UUID): VoiceActionResult = moderateResult(VoiceModeration.Operand.UNMUTE, agentId)

    /** Mute everyone's voice (sticky on the server — late joiners arrive muted) with typed failure details. */
    suspend fun moderateMuteAllResult(): VoiceActionResult = moderateResult(VoiceModeration.Operand.MUTE_ALL, null)

    /** Unmute everyone's voice with typed failure details. */
    suspend fun moderateUnmuteAllResult(): VoiceActionResult = moderateResult(VoiceModeration.Operand.UNMUTE_ALL, null)

    /** Mute one participant's voice (moderator action). */
    suspend fun moderateMute(agentId: UUID): Boolean = moderateMuteResult(agentId).isSuccess

    /** Unmute one participant's voice (moderator action). */
    suspend fun moderateUnmute(agentId: UUID): Boolean = moderateUnmuteResult(agentId).isSuccess

    /** Mute everyone's voice (sticky on the server — late joiners arrive muted). */
    suspend fun moderateMuteAll(): Boolean = moderateMuteAllResult().isSuccess

    /** Unmute everyone's voice. */
    suspend fun moderateUnmuteAll(): Boolean = moderateUnmuteAllResult().isSuccess

    private suspend fun moderateResult(operand: VoiceModeration.Operand, agentId: UUID?): VoiceActionResult {
        val cap = caps()["SpatialVoiceModerationRequest"]
            ?: return VoiceActionResult.Failure(
                VoiceFailure.MissingCapability("SpatialVoiceModerationRequest"),
            )
        return try {
            val reply = signaling.moderate(cap, operand, agentId)
            if (reply.successful) {
                VoiceActionResult.Success
            } else {
                VoiceActionResult.Failure(
                    VoiceFailure.SignalingError(
                        httpCode = reply.httpCode,
                        detail = "SpatialVoiceModerationRequest failed (HTTP ${reply.httpCode})",
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VoiceActionResult.Failure(
                VoiceFailure.SignalingError(detail = e.message?.takeIf { it.isNotBlank() }),
            )
        }
    }

    /** Hand new voice-processing settings to the engine mid-session (U-62); best-effort, like the join-time call. */
    fun applyVoiceProcessing(settings: VoiceProcessingSettings) {
        try {
            engine.applyVoiceProcessing(settings)
        } catch (e: Exception) { /* best-effort */ }
    }

    /**
     * Offer the latest spatial state. Cheap to call at render cadence:
     * one AtomicReference swap; the 100 ms ticker does the sending and
     * drops intermediate values by design (the viewer does the same).
     */
    fun updateSpatial(
        sp: SlData.GlobalPos,
        sh: SlData.Heading,
        lp: SlData.GlobalPos,
        lh: SlData.Heading,
    ) {
        if (!isSpatial) return
        val next = SpatialUpdate(sp, sh, lp, lh)
        val prev = pendingSpatial.getAndSet(next)
        if (prev != next) {
            val _ = spatialWake.trySend(Unit)
        }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun sendData(frame: String): Boolean {
        val dc = dataChannel ?: return false
        return try {
            if (!dc.isOpen) return false
            dc.send(frame)
        } catch (_: Exception) {
            false
        }
    }

    private fun maybeSendJoin() {
        if (joinSent || _state.value != VoiceSessionState.CONNECTED) return
        if (sendData(SlData.joinFrame(isPrimary))) {
            joinSent = true
        }
    }

    private fun startSpatialTicker() {
        if (!isSpatial) return
        scope.launch {
            var lastSentAtMs = Long.MIN_VALUE
            while (isActive) {
                val update = pendingSpatial.get()
                if (update == null || update == lastSentSpatial || dataChannel?.isOpen != true) {
                    val result = spatialWake.receiveCatching()
                    if (result.isClosed || !isActive) return@launch
                    continue
                }
                val profile = powerProfile.value
                val intervalMs = if (profile.isBackgroundPaused) {
                    profile.backgroundVoiceSpatialTickMs
                } else {
                    spatialIntervalMs
                }.coerceAtLeast(0L)
                if (lastSentAtMs != Long.MIN_VALUE && intervalMs > 0L) {
                    val remainingMs = (lastSentAtMs + intervalMs) - monotonicClock()
                    if (remainingMs > 0L) {
                        val profileChanged = withTimeoutOrNull(remainingMs) {
                            powerProfile.first { it.isBackgroundPaused != profile.isBackgroundPaused }
                        } != null
                        if (profileChanged) continue
                    }
                }
                val latest = pendingSpatial.get() ?: continue
                if (latest == lastSentSpatial) continue
                _spatialTickerWakeCount.update { it + 1L }
                if (sendData(SlData.spatialFrame(latest.sp, latest.sh, latest.lp, latest.lh))) {
                    lastSentSpatial = latest
                    lastSentAtMs = monotonicClock()
                }
            }
        }
    }

    private fun startTrickleFlush() {
        trickleFlushJob?.cancel()
        trickleFlushJob = scope.launch {
            val signalingUrl = caps()["VoiceSignalingRequest"]
            if (signalingUrl == null) {
                // Cap absent -> trickle is silently dropped, exactly the
                // viewer's behaviour. Media still flows for candidates
                // the server gathers itself; nothing to do.
                synchronized(pendingIceLock) { pendingIce.clear() }
                return@launch
            }
            val deadlineNanos = System.nanoTime() + iceGatheringTimeoutMs.coerceAtLeast(0L) * 1_000_000L
            while (isActive) {
                delay(trickleFlushIntervalMs)
                flushIce(signalingUrl)
                val timedOut = iceGatheringTimeoutMs > 0L && System.nanoTime() >= deadlineNanos
                if (iceGatheringComplete || timedOut) {
                    flushIce(signalingUrl)
                    val session = viewerSession ?: return@launch
                    val _ = signaling.trickle(signalingUrl, session, candidates = null, completed = true)
                    return@launch
                }
            }
        }
    }

    private suspend fun flushIce(signalingUrl: String) {
        val session = viewerSession ?: return
        val batch: List<VoiceCandidate> = synchronized(pendingIceLock) {
            if (pendingIce.isEmpty()) {
                emptyList()
            } else {
                val b = ArrayList(pendingIce)
                pendingIce.clear()
                b
            }
        }
        if (batch.isEmpty()) return
        if (!signaling.trickle(signalingUrl, session, batch, completed = false)) {
            // The viewer restarts the connection on trickle HTTP failure
            // (VOICE_STATE_SESSION_RETRY). Session-level retry policy
            // belongs to the app/client layer; here we only report it.
            _events.tryEmit(VoiceEvent.TrickleFailed("ICE trickle POST failed"))
        }
    }

    private fun onInbound(events: List<SlData.Inbound>) {
        for (e in events) {
            when (e) {
                is SlData.Inbound.PeerJoined -> {
                    val pending = synchronized(pendingModeratorMuteLock) { pendingModeratorMute.remove(e.agentId) }
                    _participants.update { it + (e.agentId to (it[e.agentId] ?: VoiceParticipant(e.agentId))) }
                    // A mute that arrived before the join frame (U-62):
                    // apply it now that the participant exists.
                    if (pending != null) applyModeratorMute(e.agentId, pending)
                }

                is SlData.Inbound.PeerLeft -> {
                    _participants.update { it - e.agentId }
                    synchronized(pendingModeratorMuteLock) { pendingModeratorMute.remove(e.agentId) }
                }

                is SlData.Inbound.PeerLevel ->
                    _participants.update {
                        val p = it[e.agentId] ?: VoiceParticipant(e.agentId)
                        it + (e.agentId to p.copy(level = e.level, speaking = e.speaking))
                    }

                is SlData.Inbound.ModeratorMute -> {
                    if (_participants.value.containsKey(e.agentId)) {
                        applyModeratorMute(e.agentId, e.muted)
                    } else {
                        // No participant yet — hold it for the join frame.
                        synchronized(pendingModeratorMuteLock) { pendingModeratorMute[e.agentId] = e.muted }
                    }
                }

                is SlData.Inbound.ModeratorGain ->
                    _participants.update {
                        val p = it[e.agentId] ?: VoiceParticipant(e.agentId)
                        it + (e.agentId to p.copy(gain = e.gain))
                    }
            }
        }
    }

    /**
     * Fold one moderator-mute flag into the participants map, and — when
     * it targets the local user on the spatial channel (U-62) — cut the
     * microphone and emit the self-muted event, on change only. The
     * unmute half never re-enables the microphone: the user presses
     * push-to-talk again, exactly as the viewer behaves
     * (`setMutedInfo` + `setUserPTTState(false)`).
     */
    private fun applyModeratorMute(agentId: UUID, muted: Boolean) {
        _participants.update {
            val p = it[agentId] ?: VoiceParticipant(agentId)
            it + (agentId to p.copy(muted = muted))
        }
        if (!isSpatial || agentId != localAgentId) return
        if (moderatorMutedSelf == muted) return
        moderatorMutedSelf = muted
        _moderatorMuted.value = muted
        if (muted) setMicrophoneEnabled(false)
        _events.tryEmit(VoiceEvent.SelfModeratorMuted(muted))
    }

    private fun scheduleIceRestart() {
        if (_state.value != VoiceSessionState.CONNECTED) return
        if (!renegotiationPending.compareAndSet(false, true)) return
        val _ = scope.launch {
            renegotiationMutex.withLock {
                renegotiationPending.set(false)
                restartIceInternal()
            }
        }
    }

    private suspend fun restartIceInternal() {
        val pc = peer ?: return
        if (_state.value != VoiceSessionState.CONNECTED || !remoteDescriptionSet) return
        val session = viewerSession ?: run {
            handleIceFailure("ICE restart failed: missing viewer session")
            return
        }
        val signalingUrl = caps()["VoiceSignalingRequest"] ?: run {
            handleIceFailure("ICE restart failed: VoiceSignalingRequest cap unavailable")
            return
        }
        startIceDisconnectGraceTimer()
        try {
            trickleFlushJob?.cancel()
            trickleFlushJob = null
            try {
                pc.restartIce()
            } catch (_: Exception) {
                // Peer may rely solely on createOffer(iceRestart = true).
            }
            val rawOffer = pc.createOffer(iceRestart = true)
            val mungedOffer = SdpMunger.mungeSecondLifeOpusSdp(rawOffer)
            synchronized(pendingIceLock) { pendingIce.clear() }
            iceGatheringComplete = false
            pc.setLocalDescription(mungedOffer)

            val answerSdp = signaling.reoffer(signalingUrl, session, mungedOffer)
            if (answerSdp.isNullOrBlank()) {
                handleIceFailure("ICE restart re-offer rejected by server")
                return
            }
            if (_state.value != VoiceSessionState.CONNECTED || peer !== pc) return
            pc.setRemoteDescription(answerSdp)
            startTrickleFlush()
            startIceDisconnectGraceTimer(reset = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleIceFailure("ICE restart renegotiation failed: ${e.message ?: e::class.simpleName}")
        }
    }

    private fun startIceDisconnectGraceTimer(reset: Boolean = false) {
        synchronized(iceGraceLock) {
            if (reset) {
                iceDisconnectGraceJob?.cancel()
                iceDisconnectGraceJob = null
            } else if (iceDisconnectGraceJob?.isActive == true) {
                return
            }
            iceDisconnectGraceJob = scope.launch {
                delay(iceDisconnectGraceMs)
                if (_state.value == VoiceSessionState.CONNECTED) {
                    handleIceFailure("ICE connection timed out after disconnect")
                }
            }
        }
    }

    private fun cancelIceDisconnectGraceTimer() {
        synchronized(iceGraceLock) {
            iceDisconnectGraceJob?.cancel()
            iceDisconnectGraceJob = null
        }
    }

    private suspend fun handleIceFailure(reason: String) {
        if (_state.value != VoiceSessionState.CONNECTED || !iceFailureHandled.compareAndSet(false, true)) return
        val callerJob = coroutineContext[Job]
        withContext(NonCancellable) {
            cancelIceDisconnectGraceTimer()
            onIceFailed()
            _events.tryEmit(VoiceEvent.IceConnectionFailed)
            fail(reason)
            cancelSessionCoroutines(callerJob)
            // The viewer logs the voice session out on ICE failure.
            val session = viewerSession
            val provisionUrl = caps()["ProvisionVoiceAccountRequest"]
            if (session != null && provisionUrl != null) {
                try {
                    signaling.logout(provisionUrl, session)
                } catch (e: Exception) { /* teardown continues */ }
            }
            closePeer()
        }
    }

    // ------------------------------------------------------------------
    // Engine callbacks (engine threads — enqueue only, never block)
    // ------------------------------------------------------------------

    private val peerListener = object : VoicePeerListener {
        override fun onIceCandidate(candidate: VoiceCandidate) {
            synchronized(pendingIceLock) { pendingIce.addLast(candidate) }
        }

        override fun onIceGatheringComplete() {
            iceGatheringComplete = true
        }

        override fun onIceConnectionDisconnected() {
            if (_state.value != VoiceSessionState.CONNECTED) return
            scheduleIceRestart()
        }

        override fun onIceConnectionConnected() {
            cancelIceDisconnectGraceTimer()
            onIceConnected()
        }

        override fun onIceConnectionFailed() {
            cancelIceDisconnectGraceTimer()
            scope.launch {
                handleIceFailure("ICE connection failed")
            }
        }

        override fun onAudioFocusSuspendedChanged(suspended: Boolean) {
            updateAudioFocusSuspended(suspended)
        }
    }

    private val channelListener = object : VoiceDataChannelListener {
        override fun onOpen() {
            scope.launch { maybeSendJoin() }
            val _ = spatialWake.trySend(Unit)
        }

        override fun onMessage(text: String) {
            val events = SlData.parseInbound(text)
            if (events.isNotEmpty()) onInbound(events)
        }
    }

    companion object {
        /** ICE batching window: candidates trickle in small batches. */
        const val TRICKLE_FLUSH_INTERVAL_MS: Long = 150L

        /** Grace window after ICE enters DISCONNECTED before escalating to re-provision. */
        const val ICE_DISCONNECT_GRACE_MS: Long = 5_000L

        /** Maximum time to keep polling the trickle flush loop if gathering never completes. */
        const val ICE_GATHERING_TIMEOUT_MS: Long = 15_000L
    }
}
