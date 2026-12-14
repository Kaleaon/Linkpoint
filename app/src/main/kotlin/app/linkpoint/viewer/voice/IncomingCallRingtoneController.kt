package app.linkpoint.viewer.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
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
 * Foreground incoming-call ringtone controller backed by Android's [RingtoneManager] using
 * [AudioAttributes.USAGE_NOTIFICATION_RINGTONE].
 *
 * - On API 28+ (`Build.VERSION_CODES.P`), uses native `Ringtone.isLooping = true`.
 * - On API 26–27, uses a coroutine replay fallback that restarts playback whenever the ringtone
 *   finishes a cycle while still active.
 * - Integrates with [AppAudioFocusCoordinator] so active ringing ducks parcel music/audio streams
 *   and restores them cleanly when ringing stops without accepting the call.
 */
class IncomingCallRingtoneController internal constructor(
    private val scope: CoroutineScope,
    private val audioFocusCoordinator: AppAudioFocusCoordinator?,
    private val bridge: RingtonePlayerBridge,
    private val replayPollIntervalMs: Long = DEFAULT_REPLAY_POLL_INTERVAL_MS,
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        audioFocusCoordinator: AppAudioFocusCoordinator? = null,
    ) : this(
        scope = scope,
        audioFocusCoordinator = audioFocusCoordinator,
        bridge = AndroidRingtonePlayerBridge(context.applicationContext),
    )

    private val lock = Any()
    private val focusOwner = Any()
    private var activeCallId: String? = null
    private var replayJob: Job? = null

    private val _isRinging = MutableStateFlow(false)

    /** True while the foreground ringtone is actively playing for an incoming voice call. */
    val isRinging: StateFlow<Boolean> = _isRinging.asStateFlow()

    /**
     * Start looping the device ringtone for [callId]. Idempotent if already ringing for [callId].
     */
    fun start(callId: String) {
        val jobToCancel: Job?
        synchronized(lock) {
            if (_isRinging.value && activeCallId == callId) return
            jobToCancel = replayJob
            replayJob = null
            activeCallId = callId
        }
        jobToCancel?.cancel()

        val _ = audioFocusCoordinator?.requestRingtoneFocus(focusOwner) { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                stop()
            }
        }

        val started = runCatching { bridge.play() }.getOrDefault(false)
        if (!started) {
            audioFocusCoordinator?.abandonRingtoneFocus(focusOwner)
            synchronized(lock) {
                if (activeCallId == callId) {
                    activeCallId = null
                    _isRinging.value = false
                }
            }
            return
        }

        synchronized(lock) {
            if (activeCallId != callId) {
                // Stopped concurrently while starting.
                val _ = runCatching { bridge.stop() }
                audioFocusCoordinator?.abandonRingtoneFocus(focusOwner)
                return
            }
            _isRinging.value = true
            if (!bridge.isNativeLoopingSupported) {
                replayJob = scope.launch {
                    while (isActive) {
                        delay(replayPollIntervalMs)
                        val stillActive = synchronized(lock) { _isRinging.value && activeCallId == callId }
                        if (!stillActive) break
                        val playing = try {
                            bridge.isPlaying()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                        if (!playing) {
                            try {
                                val _ = bridge.play()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                break
                            }
                        }
                    }
                }
            }
        }
    }

    /** Stop any active foreground ringtone playback and release ringtone audio focus. Idempotent. */
    fun stop() {
        val jobToCancel: Job?
        val wasRinging: Boolean
        synchronized(lock) {
            wasRinging = _isRinging.value || activeCallId != null || replayJob != null
            jobToCancel = replayJob
            replayJob = null
            activeCallId = null
            _isRinging.value = false
        }
        jobToCancel?.cancel()
        if (!wasRinging) return
        val _ = runCatching { bridge.stop() }
        audioFocusCoordinator?.abandonRingtoneFocus(focusOwner)
    }

    /** Cleanly stop playback and release resources on host shutdown. */
    fun release() = stop()

    internal interface RingtonePlayerBridge {
        val isNativeLoopingSupported: Boolean
        fun play(): Boolean
        fun stop()
        fun isPlaying(): Boolean
    }

    private class AndroidRingtonePlayerBridge(
        private val appContext: Context,
    ) : RingtonePlayerBridge {
        private val bridgeLock = Any()
        private var currentRingtone: Ringtone? = null

        override val isNativeLoopingSupported: Boolean
            get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

        override fun play(): Boolean {
            val ringtone = synchronized(bridgeLock) {
                currentRingtone ?: createRingtone()?.also { currentRingtone = it }
            } ?: return false
            if (!ringtone.isPlaying) {
                ringtone.play()
            }
            return true
        }

        override fun stop() {
            val ringtone = synchronized(bridgeLock) {
                val existing = currentRingtone
                currentRingtone = null
                existing
            } ?: return
            if (ringtone.isPlaying) {
                ringtone.stop()
            }
        }

        override fun isPlaying(): Boolean {
            val ringtone = synchronized(bridgeLock) { currentRingtone } ?: return false
            return ringtone.isPlaying
        }

        private fun createRingtone(): Ringtone? {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                ?: return null
            val ringtone = RingtoneManager.getRingtone(appContext, uri) ?: return null
            ringtone.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ringtone.isLooping = true
            }
            return ringtone
        }
    }

    companion object {
        internal const val DEFAULT_REPLAY_POLL_INTERVAL_MS: Long = 400L
    }
}
