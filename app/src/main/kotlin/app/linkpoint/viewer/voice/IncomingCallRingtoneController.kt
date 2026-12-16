package app.linkpoint.viewer.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import androidx.core.net.toUri
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.SystemAudioPolicyGate
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
) {
    constructor(
        context: Context,
        audioFocusCoordinator: AppAudioFocusCoordinator? = null,
        policyGate: SystemAudioPolicyGate = SystemAudioPolicyGate(context),
        ringtoneUriProvider: () -> String? = { null },
    ) : this(
        audioFocusCoordinator = audioFocusCoordinator,
        bridge = AndroidRingtonePlayerBridge(context.applicationContext),
        policyGate = policyGate,
        ringtoneUriProvider = ringtoneUriProvider,
    )

    private val lock = Any()
    private var ringtoneGeneration: Long = 0L
    private var activeCallId: String? = null
    private var activeFocusOwner: Any? = null
    private var activePlaybackToken: Long? = null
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
        val previousTokenToStop: Long?
        val previousOwnerToAbandon: Any?
        val gen: Long
        synchronized(lock) {
            if (_isRinging.value && activeCallId == callId) return
            val hadActive = _isRinging.value || activeCallId != null
            previousTokenToStop = if (hadActive) activePlaybackToken else null
            previousOwnerToAbandon = if (focusAcquired) activeFocusOwner else null
            focusAcquired = false
            _isRinging.value = false
            gen = ++ringtoneGeneration
            activeCallId = callId
            activeFocusOwner = attemptFocusOwner
            activePlaybackToken = gen
        }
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

        val started = runCatching { bridge.play(gen, configuredUri) }.getOrDefault(false)
        if (!started) {
            val shouldAbandon = synchronized(lock) {
                if (ringtoneGeneration == gen) {
                    val held = focusAcquired
                    activeCallId = null
                    activeFocusOwner = null
                    activePlaybackToken = null
                    focusAcquired = false
                    _isRinging.value = false
                    held
                } else {
                    false
                }
            }
            if (shouldAbandon) {
                audioFocusCoordinator?.abandonRingtoneFocus(attemptFocusOwner, externalLoss = false)
            }
            return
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

    /** Stop any active foreground ringtone playback and release ringtone audio focus. Idempotent. */
    fun stop() {
        val tokenToStop: Long?
        val ownerToAbandon: Any?
        synchronized(lock) {
            val wasRinging = _isRinging.value || activeCallId != null
            tokenToStop = if (wasRinging) activePlaybackToken else null
            ownerToAbandon = if (wasRinging) activeFocusOwner else null
            activeCallId = null
            activeFocusOwner = null
            activePlaybackToken = null
            focusAcquired = false
            ringtoneGeneration++
            _isRinging.value = false
        }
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
        val tokenToStop: Long?
        val ownerToAbandon: Any?
        synchronized(lock) {
            if (ringtoneGeneration != gen) return
            val wasRinging = _isRinging.value || activeCallId != null
            tokenToStop = if (wasRinging) activePlaybackToken else null
            ownerToAbandon = if (wasRinging) activeFocusOwner else null
            activeCallId = null
            activeFocusOwner = null
            activePlaybackToken = null
            focusAcquired = false
            ringtoneGeneration++
            _isRinging.value = false
        }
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
        private val appContext: Context,
    ) : RingtonePlayerBridge {
        private val bridgeLock = Any()
        private val ringtones = LinkedHashMap<Long, Ringtone>()

        override fun play(token: Long, uriString: String?): Boolean {
            val existing = synchronized(bridgeLock) { ringtones[token] }
            val ringtone = if (existing != null) {
                existing
            } else {
                val created = createRingtone(uriString) ?: return false
                synchronized(bridgeLock) {
                    val _ = ringtones.put(token, created)
                }
                created
            }
            if (!ringtone.isPlaying) {
                try {
                    ringtone.play()
                } catch (t: Throwable) {
                    synchronized(bridgeLock) {
                        if (ringtones[token] === ringtone) {
                            val _ = ringtones.remove(token)
                        }
                    }
                    throw t
                }
            }
            return true
        }

        override fun stop(token: Long) {
            val ringtone = synchronized(bridgeLock) {
                ringtones.remove(token)
            } ?: return
            if (ringtone.isPlaying) {
                ringtone.stop()
            }
        }

        private fun createRingtone(uriString: String?): Ringtone? {
            if (Prefs.isSilentNotificationTone(uriString)) return null
            val requestedUri = Prefs.normalizeNotificationToneUri(uriString)?.let { raw ->
                runCatching { raw.toUri() }.getOrNull()
            }
            val defaultUri = runCatching {
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            }.getOrNull() ?: runCatching {
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            }.getOrNull()
            val ringtone = runCatching {
                requestedUri?.let { RingtoneManager.getRingtone(appContext, it) }
            }.getOrNull() ?: runCatching {
                defaultUri?.let { RingtoneManager.getRingtone(appContext, it) }
            }.getOrNull() ?: return null
            ringtone.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            ringtone.isLooping = true
            return ringtone
        }
    }
}
