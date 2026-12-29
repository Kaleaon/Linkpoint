package app.linkpoint.core.voice

import app.linkpoint.core.BackgroundPowerProfile
import app.linkpoint.core.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * The app-facing voice surface of a [app.linkpoint.core.ViewerSession]:
 * one active voice channel, the region's voice gate, and the controls an
 * app wires to its UI. Apps observe the StateFlows and call the join /
 * leave / control functions; they never touch caps or SDP.
 *
 * The platform media engine is installed by assigning [engine] (see
 * [VoiceEngine] for the contract). Until then, joins fail cleanly.
 *
 * One active session is a deliberate simplification of this chunk: the
 * official viewer keeps one session per neighbouring region and swaps
 * the primary flag on crossings. [VoiceChannelSession] is reusable per
 * region, so a multi-region client layer can be built on it later; here,
 * entering a new region leaves the previous region's session.
 *
 * Trunk note: linkpoint-base uses kotlinx.atomicfu nowhere here; the
 * only trunk substitution in this file is `app.linkpoint.base.Uuid` →
 * `java.util.UUID` (and bare `@Volatile`, trunk style).
 */
class VoiceController(
    http: Http,
    private val scope: CoroutineScope,
    private val isOnline: () -> Boolean = { true },
    private val iceDisconnectGraceMs: Long = VoiceChannelSession.ICE_DISCONNECT_GRACE_MS,
    private val iceRetryBaseBackoffMs: Long = DEFAULT_ICE_RETRY_BASE_BACKOFF_MS,
    private val incomingCallTimeoutMs: Long = DEFAULT_INCOMING_CALL_TIMEOUT_MS,
    private val powerProfile: StateFlow<BackgroundPowerProfile> = MutableStateFlow(BackgroundPowerProfile.FOREGROUND),
    private val capabilities: () -> Map<String, String>,
) {
    private val signaling = VoiceSignaling(http)

    /** The platform WebRTC engine; null until the app installs one. */
    @Volatile
    var engine: VoiceEngine? = null

    /** The grid's x-grid-info name ("agni", "aditi", …) for STUN defaults; set by the app from its login request. */
    @Volatile
    var gridKey: String? = null

    /**
     * The local user's id (U-62): the session needs it to recognise a
     * moderator-mute aimed at us. Set by the session at login; null
     * until then (self-mute handling stays disabled).
     */
    @Volatile
    var localAgentId: UUID? = null

    /**
     * The voice-processing settings supplier (U-62): the session hands
     * the current settings to the engine at join time. Defaults to the
     * viewer defaults; the session replaces it with its settings flow.
     */
    var voiceProcessingSettings: () -> VoiceProcessingSettings = { VoiceProcessingSettings.DEFAULT }

    private val _events = MutableSharedFlow<VoiceEvent>(extraBufferCapacity = 16)

    /** Session events (self-moderator-mute, trickle/ICE failures); the session is the source, this mirrors it. */
    val events: SharedFlow<VoiceEvent> = _events

    private val _availability = MutableStateFlow<VoiceAvailability>(VoiceAvailability.Unknown)

    /** The region's voice gate state, from SimulatorFeatures. */
    val availability: StateFlow<VoiceAvailability> = _availability

    private val _state = MutableStateFlow(VoiceSessionState.IDLE)

    /** The active session's state (IDLE when there is none). */
    val state: StateFlow<VoiceSessionState> = _state

    private val _voiceContinuityActive = MutableStateFlow(false)

    /**
     * Whether voice continuity intent is active across live sessions, transient region/parcel
     * transitions, ICE reprovision retries, or deferred offline handover recovery.
     */
    val voiceContinuityActive: StateFlow<Boolean> = _voiceContinuityActive

    private val _failure = MutableStateFlow<String?>(null)

    /** Why the last session failed, when it did. */
    val failure: StateFlow<String?> = _failure

    private val _participants = MutableStateFlow<Map<UUID, VoiceParticipant>>(emptyMap())

    /** Participants of the active channel, with live speaking levels. */
    val participants: StateFlow<Map<UUID, VoiceParticipant>> = _participants

    private val _parcelVoice = MutableStateFlow<ParcelVoiceInfo?>(null)

    /** The current parcel's voice info, once asked (by a join or [refreshParcelVoice]). */
    val parcelVoice: StateFlow<ParcelVoiceInfo?> = _parcelVoice

    private val _isSpatialChannel = MutableStateFlow(false)

    /** Whether the active channel is the spatial (proximal) one — set at join (U-62: moderation is spatial-only). */
    val isSpatialChannel: StateFlow<Boolean> = _isSpatialChannel

    private val _incomingCall = MutableStateFlow<IncomingVoiceCall?>(null)

    /** Pending incoming WebRTC voice call/session invite awaiting Accept or Reject, or null. */
    val incomingCall: StateFlow<IncomingVoiceCall?> = _incomingCall

    private val _activeCallLabel = MutableStateFlow<String?>(null)

    /** Human-readable label for the current voice channel/call (e.g. "Spatial Voice" or caller/group name). */
    val activeCallLabel: StateFlow<String?> = _activeCallLabel

    @Volatile
    private var session: VoiceChannelSession? = null
    private var mirrorJobs = mutableListOf<Job>()
    private var iceRetryJob: Job? = null
    private var incomingCallTimeoutJob: Job? = null
    private val incomingCallLock = Any()
    private val sessionStateLock = Any()

    @Volatile
    private var cachedIceServers: List<IceServerConfig> = emptyList()

    @Volatile
    private var activeSpec: VoiceChannelSpec? = null

    @Volatile
    private var activeChannelUri: String? = null

    @Volatile
    private var spatialJoinDesired: Boolean = false

    @Volatile
    private var pendingParcelForRejoin: ParcelVoiceInfo? = null

    @Volatile
    private var pendingMultiagentForRejoin: VoiceChannelSpec.Multiagent? = null

    private data class PendingOfflineRecovery(
        val spec: VoiceChannelSpec,
        val primary: Boolean,
        val regionGeneration: Long,
        val sessionGeneration: Long,
    )

    private val offlineRecoveryLock = Any()

    @Volatile
    private var pendingOfflineRecovery: PendingOfflineRecovery? = null

    private val regionGeneration = AtomicLong(0L)
    private val sessionGeneration = AtomicLong(0L)
    private val networkHandoverEpoch = AtomicLong(0L)
    private val networkHandoverSignal = MutableSharedFlow<Long>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    internal var simulatorFeaturesRetryBaseBackoffMs: Long = DEFAULT_SIMULATOR_FEATURES_RETRY_BASE_BACKOFF_MS

    internal var resolveAvailability: (Map<String, Any?>?) -> VoiceAvailability = VoiceAvailability::fromFeatures

    internal fun hasPendingParcelForRejoinForTesting(): Boolean = pendingParcelForRejoin != null

    internal fun hasPendingMultiagentForRejoinForTesting(): Boolean = pendingMultiagentForRejoin != null

    internal fun activeMirrorJobCountForTesting(): Int = synchronized(sessionStateLock) {
        mirrorJobs.count { it.isActive }
    }

    private fun isRecoveryGenerationCurrent(
        spec: VoiceChannelSpec,
        expectedRegionGeneration: Long,
        expectedSessionGeneration: Long,
    ): Boolean = when (spec) {
        is VoiceChannelSpec.Multiagent -> sessionGeneration.get() == expectedSessionGeneration

        is VoiceChannelSpec.Local ->
            sessionGeneration.get() == expectedSessionGeneration &&
                regionGeneration.get() == expectedRegionGeneration
    }

    private val _microphoneMuted = MutableStateFlow(false)

    /** Whether the local microphone is muted; updated by user toggles, PTT, listen-only capture, audio focus suspension, and inbound moderator mutes. */
    val microphoneMuted: StateFlow<Boolean> = _microphoneMuted

    private val _audioFocusSuspended = MutableStateFlow(false)

    /** Whether platform audio focus has currently suspended local microphone capture and remote voice audio. */
    val audioFocusSuspended: StateFlow<Boolean> = _audioFocusSuspended

    private val _hasMicrophoneCapture = MutableStateFlow(false)

    /** Whether the active session has an attached microphone capture track; false when idle or listen-only. */
    val hasMicrophoneCapture: StateFlow<Boolean> = _hasMicrophoneCapture

    private val _listenOnly = MutableStateFlow(false)

    /** Whether the active voice session joined without a microphone capture track (listen-only). */
    val listenOnly: StateFlow<Boolean> = _listenOnly

    private val _moderatorMuted = MutableStateFlow(false)

    /** Whether a moderator currently has the local user muted on a spatial voice channel. */
    val moderatorMuted: StateFlow<Boolean> = _moderatorMuted

    /** Alias for [moderatorMuted] reflecting whether a spatial-channel moderator currently has the local user muted. */
    val selfModeratorMuted: StateFlow<Boolean> = _moderatorMuted

    private val _pttEnabled = MutableStateFlow(false)

    /** Whether Push-to-Talk mode is enabled (`mUsePTT` in official viewer `llvoiceclient.cpp`). */
    val pttEnabled: StateFlow<Boolean> = _pttEnabled

    private val _pttToggleMode = MutableStateFlow(false)

    /** When [pttEnabled] is true: false = Hold-to-Talk, true = Toggle PTT (`mPTTIsToggle`). */
    val pttToggleMode: StateFlow<Boolean> = _pttToggleMode

    private val _pttActive = MutableStateFlow(false)

    /** Whether Push-to-Talk is currently engaged/transmitting (`mUserPTTState`). */
    val pttActive: StateFlow<Boolean> = _pttActive

    /** Open-mic mute preference preserved when switching out of PTT mode (`mMuteMic`). */
    @Volatile
    private var openMicMuted: Boolean = false

    private val _peerVolumes = MutableStateFlow<Map<UUID, Float>>(emptyMap())

    /** Persisted per-participant normalized volume overrides in `[0f, 1f]`, keyed by agent UUID. */
    val peerVolumes: StateFlow<Map<UUID, Float>> = _peerVolumes

    private val knownSessionParticipants = HashSet<UUID>()
    private val knownParticipantsLock = Any()

    // ------------------------------------------------------------------
    // Region lifecycle (driven by ViewerSession)
    // ------------------------------------------------------------------

    private fun clearContinuityIfNoActiveSessionOrRecovery(expectedRegionGen: Long) {
        if (regionGeneration.get() != expectedRegionGen) return
        val hasPendingOffline = synchronized(offlineRecoveryLock) { pendingOfflineRecovery != null }
        synchronized(sessionStateLock) {
            if (regionGeneration.get() != expectedRegionGen) return
            val hasActiveSession = session != null &&
                (_state.value == VoiceSessionState.CONNECTING || _state.value == VoiceSessionState.CONNECTED)
            val hasActiveRecovery = iceRetryJob?.isActive == true || hasPendingOffline
            if (!hasActiveSession && !hasActiveRecovery) {
                _voiceContinuityActive.value = false
            }
        }
    }

    /**
     * Fetch SimulatorFeatures from the region's seed capability and
     * apply the gate. Called on every region entry: active [VoiceChannelSpec.Multiagent]
     * calls are preserved across crossings/teleports, while spatial [VoiceChannelSpec.Local]
     * sessions disconnect cleanly while keeping rejoin intent until SimulatorFeatures
     * and ParcelProperties arrive for the new region.
     */
    suspend fun onRegionEntered(
        seedUrl: String,
        prefetchedFeatures: Map<String, Any?>? = null,
        featuresCapUrl: String? = null,
        seedAlreadyFetched: Boolean = false,
    ) {
        val gen = regionGeneration.incrementAndGet()
        pendingParcelForRejoin = null
        val hasPendingMultiagentOffline = synchronized(offlineRecoveryLock) {
            if (pendingOfflineRecovery?.spec !is VoiceChannelSpec.Multiagent) {
                pendingOfflineRecovery = null
                false
            } else {
                true
            }
        }
        if (activeSpec !is VoiceChannelSpec.Multiagent && !hasPendingMultiagentOffline) {
            leaveInternal(clearSpatialIntent = false)
        }
        _availability.value = VoiceAvailability.Unknown
        _parcelVoice.value = null
        if (seedUrl.isBlank() && prefetchedFeatures == null && featuresCapUrl.isNullOrBlank()) {
            pendingParcelForRejoin = null
            pendingMultiagentForRejoin = null
            clearContinuityIfNoActiveSessionOrRecovery(gen)
            return
        }
        val features = when {
            prefetchedFeatures != null -> prefetchedFeatures

            !featuresCapUrl.isNullOrBlank() -> fetchSimulatorFeaturesFromCapWithRetry(featuresCapUrl, gen)

            seedAlreadyFetched -> null

            else -> try {
                signaling.simulatorFeatures(seedUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        if (regionGeneration.get() != gen) return
        if (features == null) {
            pendingParcelForRejoin = null
            pendingMultiagentForRejoin = null
            clearContinuityIfNoActiveSessionOrRecovery(gen)
            return
        }
        val resolvedAvailability = resolveAvailability(features)
        _availability.value = resolvedAvailability
        if (resolvedAvailability !is VoiceAvailability.WebRtc) {
            pendingParcelForRejoin = null
            pendingMultiagentForRejoin = null
            clearContinuityIfNoActiveSessionOrRecovery(gen)
            return
        }
        val pendingMulti = pendingMultiagentForRejoin
        if (pendingMulti != null) {
            if (!isOnline() &&
                parkPendingOfflineRecovery(
                    spec = pendingMulti,
                    primary = true,
                    expectedRegionGeneration = gen,
                    expectedSessionGeneration = sessionGeneration.get(),
                    requiredSession = null,
                )
            ) {
                if (pendingMultiagentForRejoin === pendingMulti) {
                    pendingMultiagentForRejoin = null
                }
                return
            }
            if (regionGeneration.get() != gen) return
            var attemptSessionGen = sessionGeneration.get()
            try {
                joinInternal(
                    spec = pendingMulti,
                    primary = true,
                    iceRetryAttempt = 0,
                    isRecovery = true,
                    expectedRecoveryRegionGeneration = gen,
                    onSessionGenerationAssigned = { newSessionGen, _ ->
                        attemptSessionGen = newSessionGen
                    },
                )
                if (pendingMultiagentForRejoin === pendingMulti) {
                    pendingMultiagentForRejoin = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (pendingMultiagentForRejoin === pendingMulti) {
                    pendingMultiagentForRejoin = null
                }
                if (!isRecoveryGenerationCurrent(pendingMulti, gen, attemptSessionGen)) {
                    return
                }
                val retryable = (e as? VoiceException)?.isRetryable == true
                if (!retryable) {
                    terminateRecoveryContinuity(pendingMulti, gen, attemptSessionGen)
                } else if (!isOnline() &&
                    parkPendingOfflineRecovery(
                        spec = pendingMulti,
                        primary = true,
                        expectedRegionGeneration = gen,
                        expectedSessionGeneration = attemptSessionGen,
                        requiredSession = null,
                    )
                ) {
                    // Recovery parked until connectivity returns via onNetworkHandover().
                } else if (isRecoveryGenerationCurrent(pendingMulti, gen, attemptSessionGen)) {
                    launchRecovery(
                        spec = pendingMulti,
                        primary = true,
                        expectedRegionGeneration = gen,
                        expectedSessionGeneration = attemptSessionGen,
                        requiredSession = null,
                        initialAttempt = 1,
                        immediateFirstAttempt = false,
                        resetBudgetOnFirstAttemptSuccess = true,
                    )
                }
            }
            return
        }
        val pendingInfo = pendingParcelForRejoin
        if (pendingInfo != null &&
            spatialJoinDesired &&
            activeSpec !is VoiceChannelSpec.Multiagent
        ) {
            try {
                applyParcelVoiceForSpatial(pendingInfo, gen)
                if (pendingParcelForRejoin === pendingInfo) {
                    pendingParcelForRejoin = null
                }
            } catch (e: CancellationException) {
                throw e
            }
        } else if (pendingInfo != null && pendingParcelForRejoin === pendingInfo) {
            pendingParcelForRejoin = null
        }
        if (!spatialJoinDesired) {
            clearContinuityIfNoActiveSessionOrRecovery(gen)
        }
    }

    private suspend fun fetchSimulatorFeaturesFromCapWithRetry(
        featuresCapUrl: String,
        expectedRegionGen: Long,
    ): Map<String, Any?>? {
        for (attempt in 0 until MAX_SIMULATOR_FEATURES_FETCH_ATTEMPTS) {
            if (regionGeneration.get() != expectedRegionGen) return null
            val epochBeforeAttempt = networkHandoverEpoch.get()
            val result = try {
                signaling.simulatorFeaturesFromCapUrl(featuresCapUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (result != null) return result
            if (attempt + 1 >= MAX_SIMULATOR_FEATURES_FETCH_ATTEMPTS) return null
            if (regionGeneration.get() != expectedRegionGen) return null
            val backoffMs = simulatorFeaturesRetryBaseBackoffMs * (1L shl attempt.coerceAtMost(3))
            if (backoffMs > 0L && networkHandoverEpoch.get() == epochBeforeAttempt) {
                withTimeoutOrNull(backoffMs) {
                    networkHandoverSignal.first { it > epochBeforeAttempt }
                }
            }
        }
        return null
    }

    /**
     * The session is going away (logout or involuntary disconnect). Fire-and-forget teardown.
     * When [preserveIntent] is `true` (involuntary disconnect that may trigger auto-reconnect),
     * spatial and multiagent rejoin intent is retained while still closing the dead peer cleanly.
     */
    fun onDisconnected(preserveIntent: Boolean = false) {
        regionGeneration.incrementAndGet()
        sessionGeneration.incrementAndGet()
        synchronized(offlineRecoveryLock) {
            pendingOfflineRecovery = null
        }
        if (preserveIntent) {
            when (val current = activeSpec) {
                is VoiceChannelSpec.Multiagent -> {
                    pendingMultiagentForRejoin = current
                    spatialJoinDesired = false
                }

                is VoiceChannelSpec.Local -> {
                    spatialJoinDesired = true
                    pendingMultiagentForRejoin = null
                }

                null -> Unit
            }
            pendingParcelForRejoin = null
        } else {
            spatialJoinDesired = false
            pendingParcelForRejoin = null
            pendingMultiagentForRejoin = null
            _activeCallLabel.value = null
        }
        cachedIceServers = emptyList()
        clearIncomingCall()
        _peerVolumes.value = emptyMap()
        _pttActive.value = false
        _microphoneMuted.value = if (_pttEnabled.value) true else openMicMuted
        val (disconnectedSession, jobsToCancel) = detachActiveSession(clearSpatialIntent = !preserveIntent, currentJob = null)
        if (disconnectedSession != null || jobsToCancel.isNotEmpty()) {
            scope.launch {
                withContext(NonCancellable) {
                    for (job in jobsToCancel) {
                        job.join()
                    }
                }
                try {
                    disconnectedSession?.leave()
                } catch (e: Exception) { /* already tearing down */ }
            }
        }
        _availability.value = VoiceAvailability.Unknown
        _parcelVoice.value = null
    }

    /** Notify the active voice session of a network handover so it can restart ICE, or recover a deferred offline failure. */
    fun onNetworkHandover() {
        val handoverEpoch = networkHandoverEpoch.incrementAndGet()
        val _ = networkHandoverSignal.tryEmit(handoverEpoch)
        val pending = synchronized(offlineRecoveryLock) {
            val current = pendingOfflineRecovery
            if (current != null && isOnline()) {
                pendingOfflineRecovery = null
                if (isRecoveryGenerationCurrent(current.spec, current.regionGeneration, current.sessionGeneration)) {
                    current
                } else {
                    null
                }
            } else {
                null
            }
        }
        if (pending != null) {
            launchRecovery(
                spec = pending.spec,
                primary = pending.primary,
                expectedRegionGeneration = pending.regionGeneration,
                expectedSessionGeneration = pending.sessionGeneration,
                requiredSession = null,
                initialAttempt = 1,
                immediateFirstAttempt = true,
                resetBudgetOnFirstAttemptSuccess = true,
            )
            return
        }
        session?.onNetworkHandover()
    }

    private fun parkPendingOfflineRecovery(
        spec: VoiceChannelSpec,
        primary: Boolean,
        expectedRegionGeneration: Long,
        expectedSessionGeneration: Long,
        requiredSession: VoiceChannelSession? = null,
    ): Boolean = synchronized(offlineRecoveryLock) {
        if (!isRecoveryGenerationCurrent(spec, expectedRegionGeneration, expectedSessionGeneration) ||
            (requiredSession != null && session !== requiredSession) ||
            isOnline()
        ) {
            false
        } else {
            pendingOfflineRecovery = PendingOfflineRecovery(
                spec = spec,
                primary = primary,
                regionGeneration = expectedRegionGeneration,
                sessionGeneration = expectedSessionGeneration,
            )
            _voiceContinuityActive.value = true
            true
        }
    }

    private fun terminateRecoveryContinuity(
        spec: VoiceChannelSpec,
        expectedRegionGeneration: Long,
        expectedSessionGeneration: Long,
    ) {
        synchronized(offlineRecoveryLock) {
            if (isRecoveryGenerationCurrent(spec, expectedRegionGeneration, expectedSessionGeneration)) {
                pendingOfflineRecovery = null
            }
        }
        synchronized(sessionStateLock) {
            if (isRecoveryGenerationCurrent(spec, expectedRegionGeneration, expectedSessionGeneration)) {
                _voiceContinuityActive.value = false
            }
        }
    }

    private fun launchRecovery(
        spec: VoiceChannelSpec,
        primary: Boolean,
        expectedRegionGeneration: Long,
        expectedSessionGeneration: Long,
        requiredSession: VoiceChannelSession?,
        initialAttempt: Int,
        immediateFirstAttempt: Boolean,
        resetBudgetOnFirstAttemptSuccess: Boolean,
    ) {
        val job: Job
        synchronized(sessionStateLock) {
            iceRetryJob?.cancel()
            var jobRef: Job? = null
            job = scope.launch(start = CoroutineStart.LAZY) {
                var currentSessionGen = expectedSessionGeneration
                var currentRequiredSession = requiredSession
                var attempt = initialAttempt
                var backoffStep = 0
                try {
                    while (attempt <= MAX_ICE_REPROVISION_ATTEMPTS) {
                        val immediate = (attempt == initialAttempt) && immediateFirstAttempt
                        val backoffMs = if (immediate) {
                            0L
                        } else {
                            val delayMs = iceRetryBaseBackoffMs * (1L shl backoffStep.coerceAtMost(4))
                            backoffStep++
                            delayMs
                        }
                        if (backoffMs > 0L) {
                            delay(backoffMs)
                        }
                        if (!isRecoveryGenerationCurrent(spec, expectedRegionGeneration, currentSessionGen) ||
                            (currentRequiredSession != null && session !== currentRequiredSession)
                        ) {
                            return@launch
                        }
                        if (!isOnline()) {
                            if (parkPendingOfflineRecovery(
                                    spec = spec,
                                    primary = primary,
                                    expectedRegionGeneration = expectedRegionGeneration,
                                    expectedSessionGeneration = currentSessionGen,
                                    requiredSession = currentRequiredSession,
                                )
                            ) {
                                return@launch
                            }
                            if (!isRecoveryGenerationCurrent(spec, expectedRegionGeneration, currentSessionGen) ||
                                (currentRequiredSession != null && session !== currentRequiredSession)
                            ) {
                                return@launch
                            }
                        }
                        val joinAttemptBudget = if (attempt == initialAttempt && resetBudgetOnFirstAttemptSuccess) {
                            0
                        } else {
                            attempt
                        }
                        try {
                            joinInternal(
                                spec = spec,
                                primary = primary,
                                iceRetryAttempt = joinAttemptBudget,
                                isRecovery = true,
                                expectedRecoveryRegionGeneration = expectedRegionGeneration,
                                onSessionGenerationAssigned = { newSessionGen, newSession ->
                                    currentSessionGen = newSessionGen
                                    currentRequiredSession = newSession
                                },
                            )
                            return@launch
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (!isRecoveryGenerationCurrent(spec, expectedRegionGeneration, currentSessionGen)) {
                                return@launch
                            }
                            val retryable = (e as? VoiceException)?.isRetryable == true
                            if (!retryable) {
                                terminateRecoveryContinuity(spec, expectedRegionGeneration, currentSessionGen)
                                return@launch
                            }
                            if (!isOnline()) {
                                if (parkPendingOfflineRecovery(
                                        spec = spec,
                                        primary = primary,
                                        expectedRegionGeneration = expectedRegionGeneration,
                                        expectedSessionGeneration = currentSessionGen,
                                        requiredSession = currentRequiredSession,
                                    )
                                ) {
                                    return@launch
                                }
                                if (!isRecoveryGenerationCurrent(spec, expectedRegionGeneration, currentSessionGen) ||
                                    (currentRequiredSession != null && session !== currentRequiredSession)
                                ) {
                                    return@launch
                                }
                            }
                            if (attempt >= MAX_ICE_REPROVISION_ATTEMPTS) {
                                terminateRecoveryContinuity(spec, expectedRegionGeneration, currentSessionGen)
                                return@launch
                            }
                            attempt++
                        }
                    }
                } finally {
                    synchronized(sessionStateLock) {
                        if (iceRetryJob === jobRef) {
                            iceRetryJob = null
                        }
                    }
                }
            }
            jobRef = job
            iceRetryJob = job
        }
        job.start()
    }

    /**
     * Reset grid-scoped voice state when switching grids so cached ICE servers, region
     * availability, parcel voice info, and active sessions from the prior grid never leak.
     * Same-grid reconnects preserve saved voice rejoin intent.
     */
    fun resetForGridSwitch(newGridKey: String?) {
        val previous = gridKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val next = newGridKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        gridKey = newGridKey
        if (previous != null && previous != next) {
            onDisconnected(preserveIntent = false)
        }
    }

    // ------------------------------------------------------------------
    // App-facing API
    // ------------------------------------------------------------------

    /**
     * Ask the current parcel about its voice channel. When spatial voice is desired
     * (and no Multiagent call is active), automatically rejoins after region entry,
     * switches channels when `channelUri` changes, or disconnects cleanly when parcel
     * voice is disabled while keeping rejoin intent.
     */
    suspend fun refreshParcelVoice(): ParcelVoiceInfo? {
        val gen = regionGeneration.get()
        val cap = capabilities()["ParcelVoiceInfoRequest"] ?: return null
        val info = signaling.parcelVoiceInfo(cap) ?: return null
        if (regionGeneration.get() != gen) return info
        _parcelVoice.value = info
        if (activeSpec is VoiceChannelSpec.Multiagent || !spatialJoinDesired) return info
        when (_availability.value) {
            VoiceAvailability.Unknown -> {
                pendingParcelForRejoin = info
            }

            VoiceAvailability.WebRtc -> {
                applyParcelVoiceForSpatial(info, gen)
            }

            is VoiceAvailability.Unavailable -> {
                if (activeSpec is VoiceChannelSpec.Local) {
                    leaveInternal(clearSpatialIntent = false)
                }
                _voiceContinuityActive.value = false
            }
        }
        return info
    }

    /** Join spatial (region/parcel) voice. [primary] marks this the rendered channel. */
    suspend fun joinLocal(parcelLocalId: Int? = null, primary: Boolean = true) = join(VoiceChannelSpec.Local(parcelLocalId), primary, callLabel = "Spatial Voice")

    /** Join a group / conference / P2P call whose channel + credentials came from ChatSessionRequest. */
    suspend fun joinMultiagent(channel: String, credentials: String, callLabel: String? = null) = join(VoiceChannelSpec.Multiagent(channel, credentials), primary = true, callLabel = callLabel)

    suspend fun join(spec: VoiceChannelSpec, primary: Boolean = true, callLabel: String? = null) {
        spatialJoinDesired = spec is VoiceChannelSpec.Local
        pendingParcelForRejoin = null
        pendingMultiagentForRejoin = null
        synchronized(offlineRecoveryLock) {
            pendingOfflineRecovery = null
        }
        val resolvedLabel = callLabel?.takeIf { it.isNotBlank() } ?: when (spec) {
            is VoiceChannelSpec.Local -> "Spatial Voice"
            is VoiceChannelSpec.Multiagent -> "Voice Call"
        }
        _activeCallLabel.value = resolvedLabel
        joinInternal(spec, primary, iceRetryAttempt = 0)
    }

    // ------------------------------------------------------------------
    // Incoming call lifecycle (P2P / group / conference WebRTC invites)
    // ------------------------------------------------------------------

    /**
     * Record an incoming WebRTC voice call/session invite and start the ring timeout.
     * Replacing an existing invite cancels the previous timeout cleanly.
     */
    fun onIncomingCallInvite(call: IncomingVoiceCall) {
        synchronized(incomingCallLock) {
            incomingCallTimeoutJob?.cancel()
            _incomingCall.value = call
            if (incomingCallTimeoutMs > 0L) {
                incomingCallTimeoutJob = scope.launch {
                    delay(incomingCallTimeoutMs)
                    val expired = synchronized(incomingCallLock) {
                        val current = _incomingCall.value
                        if (current?.callId == call.callId) {
                            _incomingCall.value = null
                            incomingCallTimeoutJob = null
                            current
                        } else {
                            null
                        }
                    }
                    if (expired != null) {
                        _events.tryEmit(VoiceEvent.IncomingCallTimedOut(expired))
                    }
                }
            }
        }
    }

    /**
     * Accept the pending incoming voice call (optionally matched by [callId]), dismiss the
     * ringing state immediately, and join the multiagent WebRTC voice channel.
     * If the invite did not carry inline `channelUri`/`channelCredentials`, [resolveCredentials]
     * is invoked to obtain them (e.g. via `ChatSessionRequest`).
     */
    suspend fun acceptIncomingCall(
        callId: String? = null,
        resolveCredentials: (suspend (IncomingVoiceCall) -> Pair<String, String>?)? = null,
    ): Boolean {
        val call = synchronized(incomingCallLock) {
            val current = _incomingCall.value ?: return false
            if (callId != null && current.callId != callId) return false
            _incomingCall.value = null
            incomingCallTimeoutJob?.cancel()
            incomingCallTimeoutJob = null
            current
        }
        val (channelUri, credentials) = if (call.channelUri.isNotBlank()) {
            call.channelUri to call.channelCredentials
        } else {
            val resolved = resolveCredentials?.invoke(call) ?: return false
            if (resolved.first.isBlank()) return false
            resolved
        }
        val label = when {
            call.isGroupCall && call.sessionName.isNotBlank() -> call.sessionName
            call.callerName.isNotBlank() && call.callerName != "—" -> call.callerName
            call.sessionName.isNotBlank() -> call.sessionName
            else -> "Voice Call"
        }
        joinMultiagent(channelUri, credentials, callLabel = label)
        return true
    }

    /**
     * Reject the pending incoming voice call (optionally matched by [callId]), dismiss the
     * ringing state immediately, emit [VoiceEvent.IncomingCallRejected], and invoke [onReject].
     */
    fun rejectIncomingCall(
        callId: String? = null,
        onReject: ((IncomingVoiceCall) -> Unit)? = null,
    ): Boolean {
        val call = synchronized(incomingCallLock) {
            val current = _incomingCall.value ?: return false
            if (callId != null && current.callId != callId) return false
            _incomingCall.value = null
            incomingCallTimeoutJob?.cancel()
            incomingCallTimeoutJob = null
            current
        }
        _events.tryEmit(VoiceEvent.IncomingCallRejected(call))
        onReject?.invoke(call)
        return true
    }

    /** Dismiss any ringing incoming call without joining or emitting rejection. */
    fun clearIncomingCall() {
        synchronized(incomingCallLock) {
            _incomingCall.value = null
            incomingCallTimeoutJob?.cancel()
            incomingCallTimeoutJob = null
        }
    }

    private suspend fun applyParcelVoiceForSpatial(info: ParcelVoiceInfo, gen: Long) {
        if (regionGeneration.get() != gen || !spatialJoinDesired || activeSpec is VoiceChannelSpec.Multiagent) return
        val voiceDisabled = info.channelUri.isEmpty() ||
            (info.voiceServerType.isNotEmpty() && info.voiceServerType != WEBRTC_VOICE_SERVER_TYPE)
        if (voiceDisabled) {
            if (activeSpec is VoiceChannelSpec.Local) {
                leaveInternal(clearSpatialIntent = false)
            }
            _voiceContinuityActive.value = false
            return
        }
        val curSession = session
        val alreadyOnChannel = activeSpec is VoiceChannelSpec.Local &&
            curSession != null &&
            curSession.state.value == VoiceSessionState.CONNECTED &&
            activeChannelUri == info.channelUri
        if (alreadyOnChannel) return
        try {
            joinInternal(
                spec = VoiceChannelSpec.Local(info.parcelLocalId.takeIf { it != 0 }),
                primary = true,
                iceRetryAttempt = 0,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Failure is reflected in state/failure flows; spatialJoinDesired stays true for future crossings.
        }
    }

    /** Record a pre-session or UI-visible voice failure so controls can surface it. */
    fun reportFailure(message: String) {
        val clean = message.trim().ifEmpty { return }
        synchronized(sessionStateLock) {
            _failure.value = clean
            if (session == null) {
                _state.value = VoiceSessionState.FAILED
            }
        }
    }

    private suspend fun joinInternal(
        spec: VoiceChannelSpec,
        primary: Boolean,
        iceRetryAttempt: Int,
        isRecovery: Boolean = false,
        expectedRecoveryRegionGeneration: Long? = null,
        onSessionGenerationAssigned: ((Long, VoiceChannelSession) -> Unit)? = null,
    ) {
        val eng = engine ?: run {
            val msg = "No voice engine installed"
            reportFailure(msg)
            throw VoiceException(
                message = msg,
                kind = VoiceFailureKind.PERMANENT,
                failure = VoiceFailure.MissingVoiceEngine(msg),
            )
        }
        leaveInternal(clearSpatialIntent = false)
        _failure.value = null
        currentCoroutineContext().ensureActive()
        if (isRecovery &&
            expectedRecoveryRegionGeneration != null &&
            spec is VoiceChannelSpec.Local &&
            regionGeneration.get() != expectedRecoveryRegionGeneration
        ) {
            throw CancellationException("Stale local voice recovery after region change")
        }
        val startedWithCachedIceServers = cachedIceServers.isNotEmpty()
        val retryTriggered = AtomicBoolean(false)
        val joinRegionGen = regionGeneration.get()
        val joinSessionGen = sessionGeneration.incrementAndGet()
        var currentIceRetryAttempt = iceRetryAttempt
        var continuityTerminated = false
        activeSpec = spec
        _isSpatialChannel.value = spec is VoiceChannelSpec.Local
        lateinit var s: VoiceChannelSession
        s = VoiceChannelSession(
            signaling = signaling,
            caps = capabilities,
            engine = eng,
            parentScope = scope,
            gridKey = { gridKey },
            localAgentId = localAgentId,
            voiceProcessingSettings = voiceProcessingSettings,
            initialIceServers = { cachedIceServers },
            onIceServersProvisioned = { servers ->
                if (servers.isNotEmpty()) cachedIceServers = servers
            },
            iceDisconnectGraceMs = iceDisconnectGraceMs,
            onIceConnected = {
                currentIceRetryAttempt = 0
            },
            powerProfile = powerProfile,
            onIceFailed = {
                if (session === s) {
                    _events.tryEmit(VoiceEvent.IceConnectionFailed)
                }
                if (session === s &&
                    isRecoveryGenerationCurrent(spec, joinRegionGen, joinSessionGen)
                ) {
                    val parkedOffline = !isOnline() && parkPendingOfflineRecovery(
                        spec = spec,
                        primary = primary,
                        expectedRegionGeneration = joinRegionGen,
                        expectedSessionGeneration = joinSessionGen,
                        requiredSession = s,
                    )
                    if (!parkedOffline &&
                        session === s &&
                        isRecoveryGenerationCurrent(spec, joinRegionGen, joinSessionGen)
                    ) {
                        if (currentIceRetryAttempt < MAX_ICE_REPROVISION_ATTEMPTS &&
                            retryTriggered.compareAndSet(false, true)
                        ) {
                            val immediateTurnRetry = currentIceRetryAttempt == 0 &&
                                !startedWithCachedIceServers &&
                                cachedIceServers.isNotEmpty()
                            launchRecovery(
                                spec = spec,
                                primary = primary,
                                expectedRegionGeneration = joinRegionGen,
                                expectedSessionGeneration = joinSessionGen,
                                requiredSession = s,
                                initialAttempt = currentIceRetryAttempt + 1,
                                immediateFirstAttempt = immediateTurnRetry,
                                resetBudgetOnFirstAttemptSuccess = false,
                            )
                        } else if (currentIceRetryAttempt >= MAX_ICE_REPROVISION_ATTEMPTS) {
                            synchronized(offlineRecoveryLock) {
                                pendingOfflineRecovery = null
                            }
                            synchronized(sessionStateLock) {
                                if (session === s) {
                                    continuityTerminated = true
                                    _voiceContinuityActive.value = false
                                }
                            }
                        }
                    }
                }
            },
        )
        session = s
        onSessionGenerationAssigned?.invoke(joinSessionGen, s)
        synchronized(knownParticipantsLock) { knownSessionParticipants.clear() }
        mirrorJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            s.state.collect {
                synchronized(sessionStateLock) {
                    if (session !== s) return@synchronized
                    val latestState = s.state.value
                    _state.value = latestState
                    if (!continuityTerminated && (latestState == VoiceSessionState.CONNECTING || latestState == VoiceSessionState.CONNECTED)) {
                        _voiceContinuityActive.value = true
                    }
                }
            }
        }
        mirrorJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            s.failure.collect {
                synchronized(sessionStateLock) {
                    if (session !== s) return@synchronized
                    _failure.value = s.failure.value
                }
            }
        }
        mirrorJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            s.participants.collect { current ->
                if (session !== s) return@collect
                _participants.value = current
                val newlyJoined = synchronized(knownParticipantsLock) {
                    val added = current.keys.filter { it !in knownSessionParticipants }
                    knownSessionParticipants.clear()
                    knownSessionParticipants.addAll(current.keys)
                    added
                }
                if (newlyJoined.isNotEmpty()) {
                    val overrides = _peerVolumes.value
                    for (agentId in newlyJoined) {
                        val saved = overrides[agentId] ?: continue
                        s.setPeerVolume(agentId, saved, initialJoin = true)
                    }
                }
            }
        }
        mirrorJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            s.hasMicrophoneCapture.collect { hasCapture ->
                if (session !== s) return@collect
                _hasMicrophoneCapture.value = hasCapture
                if (!hasCapture && s.state.value == VoiceSessionState.CONNECTED) {
                    _microphoneMuted.value = true
                }
            }
        }
        mirrorJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            s.listenOnly.collect { isListenOnly ->
                if (session !== s) return@collect
                _listenOnly.value = isListenOnly
                if (isListenOnly) _microphoneMuted.value = true
            }
        }
        mirrorJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            s.moderatorMuted.collect {
                if (session !== s) return@collect
                _moderatorMuted.value = it
            }
        }
        mirrorJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var first = true
            s.audioFocusSuspendedVersioned.collect { (_, suspended) ->
                if (session !== s) return@collect
                _audioFocusSuspended.value = suspended
                if (!first || suspended) {
                    reconcileMicrophoneMutedForFocus(suspended)
                }
                first = false
            }
        }
        mirrorJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            s.parcelVoice.collect { info ->
                if (session !== s) return@collect
                if (info != null) {
                    _parcelVoice.value = info
                    activeChannelUri = info.channelUri.ifEmpty { null }
                }
            }
        }
        mirrorJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            s.events.collect { event ->
                if (session !== s || event is VoiceEvent.IceConnectionFailed) return@collect
                if (event is VoiceEvent.SelfModeratorMuted) {
                    _moderatorMuted.value = event.muted
                    if (event.muted) {
                        _pttActive.value = false
                        openMicMuted = true
                        _microphoneMuted.value = true
                        s.setMicrophoneEnabled(false)
                    }
                }
                _events.tryEmit(event)
            }
        }
        s.setMicrophoneEnabled(!_microphoneMuted.value)
        try {
            s.join(spec, primary, _availability.value)
            synchronized(sessionStateLock) {
                if (session === s) {
                    val joinedState = s.state.value
                    _state.value = joinedState
                    if (!continuityTerminated && (joinedState == VoiceSessionState.CONNECTING || joinedState == VoiceSessionState.CONNECTED)) {
                        _voiceContinuityActive.value = true
                    }
                }
            }
            val hasCapture = s.hasMicrophoneCapture.value
            _hasMicrophoneCapture.value = hasCapture
            _listenOnly.value = s.listenOnly.value
            if (!hasCapture || s.listenOnly.value) {
                _microphoneMuted.value = true
            }
            _moderatorMuted.value = s.moderatorMuted.value
            val initialFocusSuspended = s.audioFocusSuspended.value
            _audioFocusSuspended.value = initialFocusSuspended
            if (initialFocusSuspended) {
                reconcileMicrophoneMutedForFocus(true)
            }
            s.parcelVoice.value?.let { info ->
                _parcelVoice.value = info
                activeChannelUri = info.channelUri.ifEmpty { null }
            }
        } catch (e: CancellationException) {
            val jobsToJoin = detachSessionIfCurrent(s)
            if (jobsToJoin.isNotEmpty()) {
                val currentJob = currentCoroutineContext()[Job]
                withContext(NonCancellable) {
                    for (job in jobsToJoin) {
                        if (job !== currentJob) {
                            job.join()
                        }
                    }
                }
            }
            throw e
        } catch (e: Exception) {
            // The session object stays reachable through the flows so the
            // app can read the failure; a later join replaces it.
            // Recovery-driven joins defer continuity decisions to launchRecovery().
            synchronized(sessionStateLock) {
                if (session === s) {
                    _failure.value = s.failure.value
                        ?: e.message?.takeIf { it.isNotBlank() }
                        ?: "Voice connection failed"
                    _state.value = s.state.value
                    if (!isRecovery) {
                        val hasPendingOffline = synchronized(offlineRecoveryLock) { pendingOfflineRecovery != null }
                        if (!hasPendingOffline && iceRetryJob?.isActive != true) {
                            continuityTerminated = true
                            _voiceContinuityActive.value = false
                        }
                    }
                }
            }
            throw e
        }
    }

    /** Leave the active channel, if any, and clear spatial auto-rejoin intent. Idempotent. */
    suspend fun leave() {
        leaveInternal(clearSpatialIntent = true)
    }

    private fun detachSessionIfCurrent(expected: VoiceChannelSession): List<Job> {
        synchronized(sessionStateLock) {
            if (session !== expected) return emptyList()
            sessionGeneration.incrementAndGet()
            session = null
            activeSpec = null
            activeChannelUri = null
            val jobsToCancel = mirrorJobs.toList()
            mirrorJobs.clear()
            jobsToCancel.forEach { it.cancel() }
            _isSpatialChannel.value = false
            _hasMicrophoneCapture.value = false
            _pttActive.value = false
            _microphoneMuted.value = if (_pttEnabled.value) true else openMicMuted
            _listenOnly.value = false
            _moderatorMuted.value = false
            _audioFocusSuspended.value = false
            synchronized(knownParticipantsLock) { knownSessionParticipants.clear() }
            _state.value = VoiceSessionState.IDLE
            _participants.value = emptyMap()
            return jobsToCancel
        }
    }

    private fun detachActiveSession(
        clearSpatialIntent: Boolean,
        currentJob: Job?,
    ): Pair<VoiceChannelSession?, List<Job>> {
        val s: VoiceChannelSession?
        val jobsToCancel: List<Job>
        synchronized(sessionStateLock) {
            sessionGeneration.incrementAndGet()
            val retryJob = iceRetryJob
            if (retryJob != null && retryJob !== currentJob) {
                retryJob.cancel()
                iceRetryJob = null
            }
            s = session
            session = null
            activeSpec = null
            activeChannelUri = null
            jobsToCancel = mirrorJobs.toList()
            mirrorJobs.clear()
            jobsToCancel.forEach { it.cancel() }
            if (clearSpatialIntent) {
                spatialJoinDesired = false
                pendingParcelForRejoin = null
                pendingMultiagentForRejoin = null
                synchronized(offlineRecoveryLock) {
                    pendingOfflineRecovery = null
                }
                _voiceContinuityActive.value = false
            }
            _isSpatialChannel.value = false
            if (clearSpatialIntent) {
                _activeCallLabel.value = null
                _failure.value = null
            }
            _hasMicrophoneCapture.value = false
            _pttActive.value = false
            _microphoneMuted.value = if (_pttEnabled.value) true else openMicMuted
            _listenOnly.value = false
            _moderatorMuted.value = false
            _audioFocusSuspended.value = false
            synchronized(knownParticipantsLock) { knownSessionParticipants.clear() }
            if (s != null) {
                _state.value = VoiceSessionState.IDLE
                _participants.value = emptyMap()
                if (clearSpatialIntent) {
                    _activeCallLabel.value = null
                }
            }
        }
        return s to jobsToCancel
    }

    private suspend fun leaveInternal(clearSpatialIntent: Boolean) {
        val currentJob = currentCoroutineContext()[Job]
        val (s, jobsToCancel) = detachActiveSession(clearSpatialIntent = clearSpatialIntent, currentJob = currentJob)
        withContext(NonCancellable) {
            for (job in jobsToCancel) {
                if (job !== currentJob) {
                    job.join()
                }
            }
        }
        if (s != null) {
            s.leave()
            if (session == null) {
                _state.value = VoiceSessionState.IDLE
                _participants.value = emptyMap()
                if (clearSpatialIntent) {
                    _activeCallLabel.value = null
                }
            }
        }
    }

    /** Swap which channel is primary (region crossings): a frame, not a renegotiation. */
    fun setPrimary(primary: Boolean) {
        session?.setPrimary(primary)
    }

    private fun reconcileMicrophoneMutedForFocus(suspended: Boolean) {
        if (suspended) {
            if (_pttEnabled.value && _pttActive.value) {
                session?.setMicrophoneEnabled(false)
            }
            _pttActive.value = false
            _microphoneMuted.value = true
            return
        }
        val currentSession = session
        val effectiveMuted = when {
            _listenOnly.value -> true

            _moderatorMuted.value -> true

            currentSession != null &&
                currentSession.state.value == VoiceSessionState.CONNECTED &&
                !_hasMicrophoneCapture.value -> true

            _pttEnabled.value -> !_pttActive.value

            else -> openMicMuted
        }
        _microphoneMuted.value = effectiveMuted
        if (effectiveMuted) {
            currentSession?.setMicrophoneEnabled(false)
        }
    }

    /**
     * Re-acquire platform audio focus and unmute remote voice audio for the active
     * connected session without changing microphone mute, PTT, listen-only, or
     * moderator-mute state.
     *
     * @return `true` if audio focus is active (or was successfully reacquired), `false` if
     *   no connected voice session exists or the platform denied the focus request.
     */
    fun resumeAudioFocus(): Boolean {
        val currentSession = session ?: return false
        if (currentSession.state.value != VoiceSessionState.CONNECTED) return false
        val resumed = currentSession.resumeAudioFocus()
        _audioFocusSuspended.value = !resumed
        reconcileMicrophoneMutedForFocus(suspended = !resumed)
        return resumed
    }

    fun setMicrophoneMuted(muted: Boolean) {
        val currentSession = session
        if (!muted && (_listenOnly.value || _moderatorMuted.value || (currentSession != null && !_hasMicrophoneCapture.value))) {
            _pttActive.value = false
            _microphoneMuted.value = true
            currentSession?.setMicrophoneEnabled(false)
            return
        }
        if (_pttEnabled.value) {
            _pttActive.value = !muted
            currentSession?.setMicrophoneEnabled(!muted)
            if (!muted && currentSession?.audioFocusSuspended?.value == true) {
                _pttActive.value = false
                _microphoneMuted.value = true
            } else {
                _microphoneMuted.value = muted
            }
        } else {
            openMicMuted = muted
            currentSession?.setMicrophoneEnabled(!muted)
            if (!muted && currentSession?.audioFocusSuspended?.value == true) {
                _microphoneMuted.value = true
            } else {
                _microphoneMuted.value = muted
            }
        }
    }

    /** Enable or disable Push-to-Talk mode (`setUsePTT` in official viewer `llvoiceclient.cpp`). */
    fun setPttEnabled(enabled: Boolean) {
        _pttEnabled.value = enabled
        _pttActive.value = false
        val currentSession = session
        val effectiveMuted = if (
            enabled ||
            _listenOnly.value ||
            _moderatorMuted.value ||
            _audioFocusSuspended.value ||
            (currentSession != null && !_hasMicrophoneCapture.value)
        ) {
            true
        } else {
            openMicMuted
        }
        _microphoneMuted.value = effectiveMuted
        currentSession?.setMicrophoneEnabled(!effectiveMuted)
    }

    /** Select Hold-to-Talk (`false`) vs Toggle Push-to-Talk (`true`) (`setPTTIsToggle`). */
    fun setPttToggleMode(toggle: Boolean) {
        if (_pttToggleMode.value == toggle) return
        _pttToggleMode.value = toggle
        if (_pttEnabled.value && !toggle && _pttActive.value) {
            // Switching back to Hold-to-Talk releases any latched toggle transmission.
            setUserPttState(false)
        }
    }

    /**
     * Set active Push-to-Talk transmission state (`setUserPTTState` in official viewer `llvoiceclient.cpp`).
     * In Hold-to-Talk mode, press passes `true` and release passes `false`.
     */
    fun setUserPttState(active: Boolean) {
        val currentSession = session
        if (active && (_listenOnly.value || _moderatorMuted.value || (currentSession != null && !_hasMicrophoneCapture.value))) {
            _pttActive.value = false
            _microphoneMuted.value = true
            currentSession?.setMicrophoneEnabled(false)
            return
        }
        _pttActive.value = active
        if (_pttEnabled.value) {
            currentSession?.setMicrophoneEnabled(active)
            if (active && currentSession?.audioFocusSuspended?.value == true) {
                _pttActive.value = false
                _microphoneMuted.value = true
            } else {
                _microphoneMuted.value = !active
            }
        }
    }

    /** Toggle active Push-to-Talk transmission state (`toggleUserPTTState` in official viewer `llvoiceclient.cpp`). */
    fun toggleUserPttState() {
        if (_pttEnabled.value) {
            setUserPttState(!_pttActive.value)
        } else {
            setMicrophoneMuted(!_microphoneMuted.value)
        }
    }

    /**
     * Resolve the normalized `[0f, 1f]` volume for [participant]: saved user override first,
     * else server-reported [VoiceParticipant.gain] normalized against [SlData.SET_GAIN_SCALE],
     * else [DEFAULT_PEER_VOLUME] (0.5f).
     */
    fun peerVolumeFor(participant: VoiceParticipant): Float {
        _peerVolumes.value[participant.agentId]?.let { return it }
        val reportedGain = participant.gain
        if (reportedGain != null) {
            return (reportedGain.toFloat() / SlData.SET_GAIN_SCALE.toFloat()).coerceIn(0f, 1f)
        }
        return DEFAULT_PEER_VOLUME
    }

    /**
     * Rejoin the currently active voice channel with microphone capture enabled
     * (used when `RECORD_AUDIO` is granted mid-call while in listen-only mode),
     * returning a typed [VoiceActionResult] and populating [failure] on any failure or
     * listen-only fallback.
     */
    suspend fun rejoinActiveWithMicrophoneResult(): VoiceActionResult {
        val spec = activeSpec ?: run {
            val failure = VoiceFailure.NoActiveSession("No active voice channel to rejoin")
            reportFailure(failure.toStatusMessage())
            return VoiceActionResult.Failure(failure)
        }
        val primary = session?.isPrimary ?: true
        _listenOnly.value = false
        _hasMicrophoneCapture.value = false
        if (!_pttEnabled.value) {
            openMicMuted = false
        }
        _microphoneMuted.value = if (_pttEnabled.value) !_pttActive.value else false
        try {
            joinInternal(spec, primary, iceRetryAttempt = 0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = e.toVoiceFailure()
            if (_failure.value.isNullOrBlank()) {
                reportFailure(failure.toStatusMessage())
            }
            return VoiceActionResult.Failure(failure)
        }
        if (!_hasMicrophoneCapture.value || _listenOnly.value) {
            val failure = VoiceFailure.ListenOnlyFallback(
                "Microphone capture unavailable; staying in listen-only mode",
            )
            reportFailure(failure.toStatusMessage())
            return VoiceActionResult.Failure(failure)
        }
        return VoiceActionResult.Success
    }

    /**
     * Rejoin the currently active voice channel with microphone capture enabled
     * (used when `RECORD_AUDIO` is granted mid-call while in listen-only mode).
     */
    suspend fun rejoinActiveWithMicrophone(): Boolean = rejoinActiveWithMicrophoneResult().isSuccess

    fun setPeerMuted(agentId: UUID, muted: Boolean) {
        session?.setPeerMuted(agentId, muted)
    }

    // ------------------------------------------------------------------
    // Moderation (U-62) — the outbound cap half. The app checks
    // eligibility first (ViewerSession.moderationContext +
    // VoiceModeration.isNearbyChatModerator); these only POST, and return
    // typed failures with no session or no cap.
    // ------------------------------------------------------------------

    /** Mute one participant's voice (moderator action) with typed failure details. */
    suspend fun moderateMuteResult(agentId: UUID): VoiceActionResult = session?.moderateMuteResult(agentId) ?: VoiceActionResult.Failure(VoiceFailure.NoActiveSession("No active voice session"))

    /** Unmute one participant's voice (moderator action) with typed failure details. */
    suspend fun moderateUnmuteResult(agentId: UUID): VoiceActionResult = session?.moderateUnmuteResult(agentId) ?: VoiceActionResult.Failure(VoiceFailure.NoActiveSession("No active voice session"))

    /** Mute everyone's voice (sticky on the server) with typed failure details. */
    suspend fun moderateMuteAllResult(): VoiceActionResult = session?.moderateMuteAllResult() ?: VoiceActionResult.Failure(VoiceFailure.NoActiveSession("No active voice session"))

    /** Unmute everyone's voice with typed failure details. */
    suspend fun moderateUnmuteAllResult(): VoiceActionResult = session?.moderateUnmuteAllResult() ?: VoiceActionResult.Failure(VoiceFailure.NoActiveSession("No active voice session"))

    /** Mute one participant's voice (moderator action). */
    suspend fun moderateMute(agentId: UUID): Boolean = moderateMuteResult(agentId).isSuccess

    /** Unmute one participant's voice (moderator action). */
    suspend fun moderateUnmute(agentId: UUID): Boolean = moderateUnmuteResult(agentId).isSuccess

    /** Mute everyone's voice (sticky on the server). */
    suspend fun moderateMuteAll(): Boolean = moderateMuteAllResult().isSuccess

    /** Unmute everyone's voice. */
    suspend fun moderateUnmuteAll(): Boolean = moderateUnmuteAllResult().isSuccess

    /** Hand new voice-processing settings to the engine mid-session (U-62); no-op with no session. */
    fun applyVoiceProcessing(settings: VoiceProcessingSettings) {
        session?.applyVoiceProcessing(settings)
    }

    /** [initialJoin] selects the viewer's x200 join scale vs the x220 slider scale. */
    fun setPeerVolume(agentId: UUID, volume: Float, initialJoin: Boolean = false) {
        val clamped = volume.coerceIn(0f, 1f)
        _peerVolumes.update { it + (agentId to clamped) }
        session?.setPeerVolume(agentId, clamped, initialJoin)
    }

    /** Offer the latest spatial state (speaker + listener, global centimetres / scaled quaternions). */
    fun updateSpatial(
        sp: SlData.GlobalPos,
        sh: SlData.Heading,
        lp: SlData.GlobalPos,
        lh: SlData.Heading,
    ) {
        session?.updateSpatial(sp, sh, lp, lh)
    }

    companion object {
        /** Default incoming voice call ringing timeout before automatic dismissal (45 seconds). */
        const val DEFAULT_INCOMING_CALL_TIMEOUT_MS: Long = 45_000L

        /** Maximum consecutive automatic ICE re-provision attempts before giving up. */
        const val MAX_ICE_REPROVISION_ATTEMPTS: Int = 3

        /** Base exponential backoff delay for bounded ICE re-provision retries. */
        const val DEFAULT_ICE_RETRY_BASE_BACKOFF_MS: Long = 1_000L

        /** Maximum attempts for fetching SimulatorFeatures from a capability URL on transient failure. */
        const val MAX_SIMULATOR_FEATURES_FETCH_ATTEMPTS: Int = 4

        /** Base exponential backoff delay for retrying transient SimulatorFeatures capability fetches. */
        const val DEFAULT_SIMULATOR_FEATURES_RETRY_BASE_BACKOFF_MS: Long = 500L
        const val DEFAULT_PEER_VOLUME: Float = 0.5f
    }
}
