package app.linkpoint.viewer.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.ManagedAndroidRingtonePlayer
import app.linkpoint.viewer.audio.SystemAudioPolicyGate
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Foreground incoming-call ringtone controller backed by Android's [RingtoneManager] using
 * [AudioAttributes.USAGE_NOTIFICATION_RINGTONE].
 *
 * - Enforces [SystemAudioPolicyGate] (OS Silent, Vibrate, Do Not Disturb, and active call mode)
 *   before requesting ringtone focus or starting playback so parcel music is never ducked when
 *   ringing is suppressed.
 * - Uses native `Ringtone.isLooping = true` on all supported Android versions (minSdk 29+).
 * - Integrates with [AppAudioFocusCoordinator] so active ringing ducks parcel music/audio streams
 *   and restores them cleanly when ringing stops without accepting the call.
 */
class IncomingCallRingtoneController internal constructor(
    private val audioFocusCoordinator: AppAudioFocusCoordinator?,
    private val bridge: RingtonePlayerBridge,
    private val policyGate: SystemAudioPolicyGate? = null,
    private val ringtoneUriProvider: () -> String? = { null },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    private val ioDispatcher: CoroutineContext = EmptyCoroutineContext,
) {
    constructor(
        context: Context,
        audioFocusCoordinator: AppAudioFocusCoordinator? = null,
        policyGate: SystemAudioPolicyGate = SystemAudioPolicyGate(context),
        ringtoneUriProvider: () -> String? = { null },
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(
        audioFocusCoordinator = audioFocusCoordinator,
        bridge = AndroidRingtonePlayerBridge(context.applicationContext),
        policyGate = policyGate,
        ringtoneUriProvider = ringtoneUriProvider,
        scope = scope,
        ioDispatcher = Dispatchers.IO,
    )

    private val lock = Any()
    private var ringtoneGeneration: Long = 0L
    private var activeCallId: String? = null
    private var activeFocusOwner: Any? = null
    private var activePlaybackToken: Long? = null
    private var startJob: Job? = null
    private var focusAcquired: Boolean = false

    private val _isRinging = MutableStateFlow(false)

    /** True while the foreground ringtone is actively playing for an incoming voice call. */
    val isRinging: StateFlow<Boolean> = _isRinging.asStateFlow()

    /**
     * Start looping the device ringtone for [callId]. Idempotent if already ringing for [callId].
     */
    fun start(callId: String) {
        val configuredUri = Prefs.normalizeNotificationToneUri(ringtoneUriProvider())
        if (Prefs.isSilentNotificationTone(configuredUri)) {
            stop()
            return
        }
        if (policyGate != null && !policyGate.allowsIncomingRingtone()) {
            stop()
            return
        }

        val attemptFocusOwner = Any()
        val previousJobToCancel: Job?
        val previousTokenToStop: Long?
        val previousOwnerToAbandon: Any?
        val gen: Long
        synchronized(lock) {
            if ((_isRinging.value || startJob?.isActive == true) && activeCallId == callId) return
            val hadActive = _isRinging.value || activeCallId != null || startJob != null
            previousJobToCancel = startJob
            startJob = null
            previousTokenToStop = if (hadActive) activePlaybackToken else null
            previousOwnerToAbandon = if (focusAcquired) activeFocusOwner else null
            focusAcquired = false
            _isRinging.value = false
            gen = ++ringtoneGeneration
            activeCallId = callId
            activeFocusOwner = attemptFocusOwner
            activePlaybackToken = gen
        }
        previousJobToCancel?.cancel()
        if (previousTokenToStop != null) {
            val _ = runCatching { bridge.stop(previousTokenToStop) }
        }
        if (previousOwnerToAbandon != null) {
            audioFocusCoordinator?.abandonRingtoneFocus(previousOwnerToAbandon, externalLoss = false)
        }

        val focusResult = audioFocusCoordinator?.requestRingtoneFocus(attemptFocusOwner) { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> stopIfGeneration(gen, externalLoss = true)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> stopIfGeneration(gen, externalLoss = false, transientExternalLoss = true)
            }
        }
        if (focusResult != null && focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            synchronized(lock) {
                if (ringtoneGeneration == gen) {
                    activeCallId = null
                    activeFocusOwner = null
                    activePlaybackToken = null
                    focusAcquired = false
                    _isRinging.value = false
                }
            }
            return
        }

        val stillCurrentBeforePlay = synchronized(lock) {
            if (ringtoneGeneration == gen) {
                focusAcquired = focusResult != null
                true
            } else {
                false
            }
        }
        if (!stillCurrentBeforePlay) {
            if (focusResult != null) {
                audioFocusCoordinator.abandonRingtoneFocus(attemptFocusOwner, externalLoss = false)
            }
            return
        }

        val startMode = if (ioDispatcher === EmptyCoroutineContext) {
            CoroutineStart.UNDISPATCHED
        } else {
            CoroutineStart.DEFAULT
        }
        val job = scope.launch(context = ioDispatcher, start = startMode) {
            val started = try {
                val stillCurrent = synchronized(lock) {
                    ringtoneGeneration == gen && activeCallId == callId
                }
                if (!stillCurrent) {
                    false
                } else {
                    val didStart = runCatching { bridge.play(gen, configuredUri) }.getOrDefault(false)
                    if (didStart && synchronized(lock) { ringtoneGeneration != gen || activeCallId != callId }) {
                        val _ = runCatching { bridge.stop(gen) }
                        false
                    } else {
                        didStart
                    }
                }
            } catch (e: CancellationException) {
                val _ = runCatching { bridge.stop(gen) }
                audioFocusCoordinator?.abandonRingtoneFocus(attemptFocusOwner, externalLoss = false)
                throw e
            }

            if (!started) {
                val shouldAbandon = synchronized(lock) {
                    if (ringtoneGeneration == gen) {
                        val held = focusAcquired
                        activeCallId = null
                        activeFocusOwner = null
                        activePlaybackToken = null
                        startJob = null
                        focusAcquired = false
                        _isRinging.value = false
                        held
                    } else {
                        true
                    }
                }
                if (shouldAbandon) {
                    audioFocusCoordinator?.abandonRingtoneFocus(attemptFocusOwner, externalLoss = false)
                }
                return@launch
            }

            var stoppedConcurrently = false
            synchronized(lock) {
                if (ringtoneGeneration != gen || activeCallId != callId) {
                    stoppedConcurrently = true
                } else {
                    _isRinging.value = true
                }
            }
            if (stoppedConcurrently) {
                val _ = runCatching { bridge.stop(gen) }
                audioFocusCoordinator?.abandonRingtoneFocus(attemptFocusOwner, externalLoss = false)
            }
        }

        var cancelJob = false
        synchronized(lock) {
            if (ringtoneGeneration == gen && activeCallId == callId) {
                startJob = job
            } else {
                cancelJob = true
            }
        }
        if (cancelJob) {
            job.cancel()
        }
    }

    /** Stop any active foreground ringtone playback and release ringtone audio focus. Idempotent. */
    fun stop() {
        val jobToCancel: Job?
        val tokenToStop: Long?
        val ownerToAbandon: Any?
        synchronized(lock) {
            val wasRinging = _isRinging.value || activeCallId != null || startJob != null
            jobToCancel = startJob
            startJob = null
            tokenToStop = if (wasRinging) activePlaybackToken else null
            ownerToAbandon = if (wasRinging) activeFocusOwner else null
            activeCallId = null
            activeFocusOwner = null
            activePlaybackToken = null
            focusAcquired = false
            ringtoneGeneration++
            _isRinging.value = false
        }
        jobToCancel?.cancel()
        if (tokenToStop != null) {
            val _ = runCatching { bridge.stop(tokenToStop) }
        }
        if (ownerToAbandon != null) {
            audioFocusCoordinator?.abandonRingtoneFocus(ownerToAbandon, externalLoss = false)
        }
    }

    /** Cleanly stop playback and release resources on host shutdown. */
    fun release() = stop()

    private fun stopIfGeneration(
        gen: Long,
        externalLoss: Boolean = false,
        transientExternalLoss: Boolean = false,
    ) {
        val jobToCancel: Job?
        val tokenToStop: Long?
        val ownerToAbandon: Any?
        synchronized(lock) {
            if (ringtoneGeneration != gen) return
            val wasRinging = _isRinging.value || activeCallId != null || startJob != null
            jobToCancel = startJob
            startJob = null
            tokenToStop = if (wasRinging) activePlaybackToken else null
            ownerToAbandon = if (wasRinging) activeFocusOwner else null
            activeCallId = null
            activeFocusOwner = null
            activePlaybackToken = null
            focusAcquired = false
            ringtoneGeneration++
            _isRinging.value = false
        }
        jobToCancel?.cancel()
        if (tokenToStop != null) {
            val _ = runCatching { bridge.stop(tokenToStop) }
        }
        if (ownerToAbandon != null) {
            audioFocusCoordinator?.abandonRingtoneFocus(
                owner = ownerToAbandon,
                externalLoss = externalLoss,
                transientExternalLoss = transientExternalLoss,
            )
        }
    }

    internal interface RingtonePlayerBridge {
        fun play(token: Long, uriString: String? = null): Boolean
        fun stop(token: Long)
    }

    private class AndroidRingtonePlayerBridge(
        appContext: Context,
    ) : RingtonePlayerBridge {
        private val player = ManagedAndroidRingtonePlayer(appContext)

        override fun play(token: Long, uriString: String?): Boolean = player.play(
            token = token,
            uriString = uriString,
            ringtoneType = RingtoneManager.TYPE_RINGTONE,
            looping = true,
            reuseExistingToken = true,
        )

        override fun stop(token: Long) = player.stop(token)
    }
}
