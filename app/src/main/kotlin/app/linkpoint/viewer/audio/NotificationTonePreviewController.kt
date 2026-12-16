package app.linkpoint.viewer.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import androidx.core.net.toUri
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Host-owned controller for on-demand notification tone previews in Sound settings.
 *
 * Enforces [SystemAudioPolicyGate] (OS Silent, Vibrate, DND, and call/communication modes),
 * suppresses playback during active voice calls or incoming call ringing, coordinates transient
 * preview audio focus via [AppAudioFocusCoordinator], and stops cleanly when paused, backgrounded,
 * launching the system ringtone picker, or preempted by voice/ringtone focus.
 */
class NotificationTonePreviewController internal constructor(
    private val scope: CoroutineScope,
    private val policyGate: SystemAudioPolicyGate,
    private val audioFocusCoordinator: AppAudioFocusCoordinator,
    private val isAppInForeground: () -> Boolean,
    private val isVoiceOrRingingActive: () -> Boolean,
    private val bridge: TonePreviewPlayerBridge,
    private val pollIntervalMs: Long = DEFAULT_COMPLETION_POLL_INTERVAL_MS,
    private val maxPreviewDurationMs: Long = DEFAULT_MAX_PREVIEW_DURATION_MS,
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        policyGate: SystemAudioPolicyGate,
        audioFocusCoordinator: AppAudioFocusCoordinator,
        isAppInForeground: () -> Boolean,
        isVoiceOrRingingActive: () -> Boolean,
    ) : this(
        scope = scope,
        policyGate = policyGate,
        audioFocusCoordinator = audioFocusCoordinator,
        isAppInForeground = isAppInForeground,
        isVoiceOrRingingActive = isVoiceOrRingingActive,
        bridge = AndroidTonePreviewPlayerBridge(context.applicationContext),
    )

    private val lock = Any()
    private var previewGeneration: Long = 0L
    private var activeFocusOwner: Any? = null
    private var activePlaybackToken: Long? = null
    private var completionJob: Job? = null
    private var focusAcquired: Boolean = false

    private val _isPreviewing = MutableStateFlow(false)

    /** True while a notification tone preview is actively playing. */
    val isPreviewing: StateFlow<Boolean> = _isPreviewing.asStateFlow()

    /**
     * Stops any active preview, validates foreground, voice/ringing, and OS policy gates, acquires
     * transient tone preview focus from [AppAudioFocusCoordinator], and plays [uriString] (falling
     * back to the default notification tone if null or unresolvable).
     */
    fun preview(
        uriString: String?,
        ringtoneType: Int = RingtoneManager.TYPE_NOTIFICATION,
    ): Boolean {
        stop()

        if (Prefs.isSilentNotificationTone(uriString)) return false
        if (!isAppInForeground()) return false
        if (isVoiceOrRingingActive()) return false
        if (!policyGate.allowsTonePreview()) return false

        val attemptFocusOwner = Any()
        val gen = synchronized(lock) {
            val nextGen = ++previewGeneration
            activeFocusOwner = attemptFocusOwner
            activePlaybackToken = nextGen
            focusAcquired = false
            nextGen
        }

        val focusResult = audioFocusCoordinator.requestTonePreviewFocus(attemptFocusOwner) { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> stopIfGeneration(gen, externalLoss = true)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> stopIfGeneration(gen, externalLoss = false, transientExternalLoss = true)
            }
        }
        if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            synchronized(lock) {
                if (previewGeneration == gen) {
                    activeFocusOwner = null
                    activePlaybackToken = null
                    focusAcquired = false
                    _isPreviewing.value = false
                }
            }
            return false
        }

        val stillCurrentBeforePlay = synchronized(lock) {
            if (previewGeneration == gen) {
                focusAcquired = true
                true
            } else {
                false
            }
        }
        if (!stillCurrentBeforePlay) {
            audioFocusCoordinator.abandonTonePreviewFocus(attemptFocusOwner)
            return false
        }

        val started = runCatching { bridge.play(gen, uriString, ringtoneType) }.getOrDefault(false)
        if (!started) {
            val shouldAbandon = synchronized(lock) {
                if (previewGeneration == gen) {
                    val held = focusAcquired
                    focusAcquired = false
                    activeFocusOwner = null
                    activePlaybackToken = null
                    _isPreviewing.value = false
                    held
                } else {
                    false
                }
            }
            if (shouldAbandon) {
                audioFocusCoordinator.abandonTonePreviewFocus(attemptFocusOwner)
            }
            return false
        }

        var stopOrphan = false
        synchronized(lock) {
            if (previewGeneration != gen) {
                stopOrphan = true
            } else {
                _isPreviewing.value = true
                completionJob = scope.launch {
                    var elapsedMs = 0L
                    while (isActive && elapsedMs < maxPreviewDurationMs) {
                        delay(pollIntervalMs)
                        elapsedMs += pollIntervalMs
                        val active = synchronized(lock) {
                            previewGeneration == gen && _isPreviewing.value
                        }
                        if (!active) return@launch
                        val playing = try {
                            bridge.isPlaying(gen)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                        if (!playing) {
                            stopIfGeneration(gen)
                            return@launch
                        }
                    }
                    stopIfGeneration(gen)
                }
            }
        }
        if (stopOrphan) {
            val _ = runCatching { bridge.stop(gen) }
            audioFocusCoordinator.abandonTonePreviewFocus(attemptFocusOwner)
            return false
        }
        return true
    }

    /** Stops any active preview playback and releases tone preview focus immediately. Idempotent. */
    fun stop() {
        val jobToCancel: Job?
        val tokenToStop: Long?
        val ownerToAbandon: Any?
        synchronized(lock) {
            val active = _isPreviewing.value || focusAcquired || completionJob != null
            tokenToStop = if (active) activePlaybackToken else null
            ownerToAbandon = if (focusAcquired) activeFocusOwner else null
            jobToCancel = completionJob
            completionJob = null
            activeFocusOwner = null
            activePlaybackToken = null
            focusAcquired = false
            previewGeneration++
            _isPreviewing.value = false
        }
        jobToCancel?.cancel()
        if (tokenToStop != null) {
            val _ = runCatching { bridge.stop(tokenToStop) }
        }
        if (ownerToAbandon != null) {
            audioFocusCoordinator.abandonTonePreviewFocus(ownerToAbandon, externalLoss = false)
        }
    }

    /** Releases active playback and focus on host shutdown. */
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
            if (previewGeneration != gen) return
            val active = _isPreviewing.value || focusAcquired || completionJob != null
            tokenToStop = if (active) activePlaybackToken else null
            ownerToAbandon = if (focusAcquired) activeFocusOwner else null
            jobToCancel = completionJob
            completionJob = null
            activeFocusOwner = null
            activePlaybackToken = null
            focusAcquired = false
            previewGeneration++
            _isPreviewing.value = false
        }
        jobToCancel?.cancel()
        if (tokenToStop != null) {
            val _ = runCatching { bridge.stop(tokenToStop) }
        }
        if (ownerToAbandon != null) {
            audioFocusCoordinator.abandonTonePreviewFocus(
                owner = ownerToAbandon,
                externalLoss = externalLoss,
                transientExternalLoss = transientExternalLoss,
            )
        }
    }

    internal interface TonePreviewPlayerBridge {
        fun play(
            token: Long,
            uriString: String?,
        ): Boolean
        fun play(
            token: Long,
            uriString: String?,
            ringtoneType: Int,
        ): Boolean = play(token, uriString)
        fun stop(token: Long)
        fun isPlaying(token: Long): Boolean
    }

    private class AndroidTonePreviewPlayerBridge(
        private val appContext: Context,
    ) : TonePreviewPlayerBridge {
        private val bridgeLock = Any()
        private val ringtones = LinkedHashMap<Long, Ringtone>()

        override fun play(
            token: Long,
            uriString: String?,
        ): Boolean = play(token, uriString, RingtoneManager.TYPE_NOTIFICATION)

        override fun play(
            token: Long,
            uriString: String?,
            ringtoneType: Int,
        ): Boolean {
            val defaultUri = runCatching {
                RingtoneManager.getDefaultUri(ringtoneType)
            }.getOrNull() ?: runCatching {
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            }.getOrNull()
            val requestedUri = uriString?.takeIf { it.isNotBlank() }?.let { raw ->
                runCatching { raw.toUri() }.getOrNull()
            }
            val ringtone = runCatching {
                requestedUri?.let { RingtoneManager.getRingtone(appContext, it) }
            }.getOrNull() ?: runCatching {
                defaultUri?.let { RingtoneManager.getRingtone(appContext, it) }
            }.getOrNull() ?: return false

            val usage = if (ringtoneType == RingtoneManager.TYPE_RINGTONE) {
                AudioAttributes.USAGE_NOTIFICATION_RINGTONE
            } else {
                AudioAttributes.USAGE_NOTIFICATION
            }
            ringtone.audioAttributes = AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            synchronized(bridgeLock) {
                val _ = ringtones.put(token, ringtone)
            }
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

        override fun isPlaying(token: Long): Boolean {
            val ringtone = synchronized(bridgeLock) { ringtones[token] } ?: return false
            return ringtone.isPlaying
        }
    }

    companion object {
        internal const val DEFAULT_COMPLETION_POLL_INTERVAL_MS: Long = 200L
        internal const val DEFAULT_MAX_PREVIEW_DURATION_MS: Long = 10_000L
    }
}
