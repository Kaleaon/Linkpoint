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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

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
    private val ioDispatcher: CoroutineContext = EmptyCoroutineContext,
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
        ioDispatcher = Dispatchers.IO,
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
                _isPreviewing.value = true
                true
            } else {
                false
            }
        }
        if (!stillCurrentBeforePlay) {
            audioFocusCoordinator.abandonTonePreviewFocus(attemptFocusOwner)
            return false
        }

        val startMode = if (ioDispatcher === EmptyCoroutineContext) {
            CoroutineStart.UNDISPATCHED
        } else {
            CoroutineStart.DEFAULT
        }
        val job = scope.launch(context = ioDispatcher, start = startMode) {
            val started = try {
                val stillCurrent = synchronized(lock) { previewGeneration == gen }
                if (!stillCurrent) {
                    false
                } else {
                    val didStart = runCatching { bridge.play(gen, uriString, ringtoneType) }.getOrDefault(false)
                    if (didStart && synchronized(lock) { previewGeneration != gen }) {
                        val _ = runCatching { bridge.stop(gen) }
                        false
                    } else {
                        didStart
                    }
                }
            } catch (e: CancellationException) {
                val _ = runCatching { bridge.stop(gen) }
                audioFocusCoordinator.abandonTonePreviewFocus(attemptFocusOwner)
                throw e
            }

            if (!started) {
                val shouldAbandon = synchronized(lock) {
                    if (previewGeneration == gen) {
                        val held = focusAcquired
                        focusAcquired = false
                        activeFocusOwner = null
                        activePlaybackToken = null
                        completionJob = null
                        _isPreviewing.value = false
                        held
                    } else {
                        true
                    }
                }
                if (shouldAbandon) {
                    audioFocusCoordinator.abandonTonePreviewFocus(attemptFocusOwner)
                }
                return@launch
            }

            var stopOrphan = false
            synchronized(lock) {
                if (previewGeneration != gen) {
                    stopOrphan = true
                } else {
                    _isPreviewing.value = true
                }
            }
            if (stopOrphan) {
                val _ = runCatching { bridge.stop(gen) }
                audioFocusCoordinator.abandonTonePreviewFocus(attemptFocusOwner)
                return@launch
            }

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

        var stillCurrent = false
        synchronized(lock) {
            if (previewGeneration == gen && activePlaybackToken == gen) {
                completionJob = job
                stillCurrent = true
            }
        }
        if (!stillCurrent) {
            job.cancel()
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
            val active = _isPreviewing.value || focusAcquired || completionJob != null || activePlaybackToken != null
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
            val active = _isPreviewing.value || focusAcquired || completionJob != null || activePlaybackToken != null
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
        appContext: Context,
    ) : TonePreviewPlayerBridge {
        private val player = ManagedAndroidRingtonePlayer(appContext)

        override fun play(
            token: Long,
            uriString: String?,
        ): Boolean = play(token, uriString, RingtoneManager.TYPE_NOTIFICATION)

        override fun play(
            token: Long,
            uriString: String?,
            ringtoneType: Int,
        ): Boolean = player.play(
            token = token,
            uriString = uriString,
            ringtoneType = ringtoneType,
            looping = false,
            reuseExistingToken = false,
        )

        override fun stop(token: Long) = player.stop(token)

        override fun isPlaying(token: Long): Boolean = player.isPlaying(token)
    }

    companion object {
        internal const val DEFAULT_COMPLETION_POLL_INTERVAL_MS: Long = 200L
        internal const val DEFAULT_MAX_PREVIEW_DURATION_MS: Long = 10_000L
    }
}

/**
 * Shared synchronized Android [Ringtone] lifecycle helper for tone previews and incoming call
 * ringtones. Tracks active playback tokens, guards creation/play races with a bounded canceled
 * token set, rolls back active entries on `play()` failures, and always invokes `Ringtone.stop()`
 * outside [bridgeLock].
 */
internal class ManagedAndroidRingtonePlayer internal constructor(
    private val ringtoneFactory: (uriString: String?, ringtoneType: Int, looping: Boolean) -> RingtoneHandle?,
) {
    constructor(appContext: Context) : this(
        ringtoneFactory = { uriString, ringtoneType, looping ->
            createAndroidRingtoneHandle(
                appContext = appContext.applicationContext,
                uriString = uriString,
                ringtoneType = ringtoneType,
                looping = looping,
            )
        },
    )

    internal interface RingtoneHandle {
        val isPlaying: Boolean
        fun play()
        fun stop()
    }

    private class AndroidRingtoneHandle(
        private val ringtone: Ringtone,
    ) : RingtoneHandle {
        override val isPlaying: Boolean
            get() = ringtone.isPlaying

        override fun play() {
            ringtone.play()
        }

        override fun stop() {
            ringtone.stop()
        }
    }

    private val bridgeLock = Any()
    private val ringtones = LinkedHashMap<Long, RingtoneHandle>()
    private val canceledTokens = LinkedHashSet<Long>()

    fun play(
        token: Long,
        uriString: String?,
        ringtoneType: Int,
        looping: Boolean,
        reuseExistingToken: Boolean,
    ): Boolean {
        val canceledBeforeCreate = synchronized(bridgeLock) {
            canceledTokens.remove(token)
        }
        if (canceledBeforeCreate) return false

        val existing = if (reuseExistingToken) {
            synchronized(bridgeLock) { ringtones[token] }
        } else {
            null
        }
        val ringtone = if (existing != null) {
            existing
        } else {
            if (Prefs.isSilentNotificationTone(uriString)) return false
            val created = ringtoneFactory(uriString, ringtoneType, looping) ?: return false
            val canceledDuringCreate = synchronized(bridgeLock) {
                if (canceledTokens.remove(token)) {
                    true
                } else {
                    val _ = ringtones.put(token, created)
                    false
                }
            }
            if (canceledDuringCreate) {
                val _ = runCatching { created.stop() }
                return false
            }
            created
        }

        val shouldCallPlay = !(reuseExistingToken && ringtone.isPlaying)
        if (shouldCallPlay) {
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

        val removedDuringPlay = synchronized(bridgeLock) { ringtones[token] !== ringtone }
        if (removedDuringPlay) {
            val _ = runCatching { ringtone.stop() }
            return false
        }
        return true
    }

    fun stop(token: Long) {
        val ringtone = synchronized(bridgeLock) {
            val existing = ringtones.remove(token)
            if (existing == null) {
                val _ = canceledTokens.add(token)
                while (canceledTokens.size > MAX_CANCELED_TOKENS) {
                    val oldest = canceledTokens.iterator().next()
                    val _ = canceledTokens.remove(oldest)
                }
            }
            existing
        } ?: return
        if (ringtone.isPlaying) {
            ringtone.stop()
        }
    }

    fun isPlaying(token: Long): Boolean {
        val ringtone = synchronized(bridgeLock) { ringtones[token] } ?: return false
        return ringtone.isPlaying
    }

    internal companion object {
        internal const val MAX_CANCELED_TOKENS: Int = 32

        private fun createAndroidRingtoneHandle(
            appContext: Context,
            uriString: String?,
            ringtoneType: Int,
            looping: Boolean,
        ): RingtoneHandle? {
            if (Prefs.isSilentNotificationTone(uriString)) return null
            val requestedUri = Prefs.normalizeNotificationToneUri(uriString)?.let { raw ->
                runCatching { raw.toUri() }.getOrNull()
            }
            val defaultUri = runCatching {
                RingtoneManager.getDefaultUri(ringtoneType)
            }.getOrNull() ?: runCatching {
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            }.getOrNull()
            val ringtone = runCatching {
                requestedUri?.let { RingtoneManager.getRingtone(appContext, it) }
            }.getOrNull() ?: runCatching {
                defaultUri?.let { RingtoneManager.getRingtone(appContext, it) }
            }.getOrNull() ?: return null

            val usage = if (ringtoneType == RingtoneManager.TYPE_RINGTONE) {
                AudioAttributes.USAGE_NOTIFICATION_RINGTONE
            } else {
                AudioAttributes.USAGE_NOTIFICATION
            }
            ringtone.audioAttributes = AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (looping) {
                ringtone.isLooping = true
            }
            return AndroidRingtoneHandle(ringtone)
        }
    }
}
