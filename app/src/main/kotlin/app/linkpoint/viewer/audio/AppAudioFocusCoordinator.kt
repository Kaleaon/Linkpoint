package app.linkpoint.viewer.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Effective playback focus state for shared parcel music and parcel audio media streams. */
enum class MediaFocusState {
    /** Full playback permitted (volume scale = 1.0f). */
    GAINED,

    /** Playback permitted at reduced volume (ducked for active voice or external transient duck). */
    DUCKED,

    /** Playback must pause because audio focus was lost transiently or permanently. */
    PAUSED,
}

/**
 * App-level Android audio focus coordinator arbitrating focus between WebRTC voice
 * (`AndroidWebRtcVoiceEngine` / `VoiceAudioFocusController`) and parcel audio streams
 * (`ParcelAudioPlayer` / `StreamPlayer`).
 *
 * Arbitration policy:
 * - Voice communication (`AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE`) always has priority over parcel
 *   media (`AUDIOFOCUS_GAIN`).
 * - While a voice session holds focus, parcel streams never request Android `AUDIOFOCUS_GAIN`;
 *   instead they stay ducked at [DUCK_VOLUME_MULTIPLIER] and restore when voice releases normally.
 * - When voice is idle, parcel music and parcel audio media share a single Android `AUDIOFOCUS_GAIN`
 *   grant so playing both streams together never causes one stream to pause the other.
 * - External `AUDIOFOCUS_LOSS` events pause parcel audio without stealing focus back from the
 *   external app.
 */
class AppAudioFocusCoordinator internal constructor(
    private val bridge: FocusBridge,
) {
    constructor(context: Context) : this(AndroidFocusBridge(context.applicationContext))

    private val lock = Any()
    private var voiceFocusOwner: Any? = null
    private var voiceFocusListener: ((Int) -> Unit)? = null
    private var voiceFocusActive: Boolean = false
    private var voiceFocusGeneration: Long = 0L

    private var ringtoneFocusOwner: Any? = null
    private var ringtoneFocusListener: ((Int) -> Unit)? = null
    private var ringtoneFocusActive: Boolean = false
    private var ringtoneFocusGeneration: Long = 0L

    private var mediaWanted: Boolean = false
    private var mediaFocusHeld: Boolean = false
    private var mediaLostPermanently: Boolean = false
    private var mediaFocusGeneration: Long = 0L

    private val _mediaFocusState = MutableStateFlow(MediaFocusState.GAINED)

    /** Observable focus state applied to parcel music and parcel audio media streams. */
    val mediaFocusState: StateFlow<MediaFocusState> = _mediaFocusState

    val isVoiceFocusActive: Boolean
        get() = synchronized(lock) { voiceFocusActive }

    val isRingtoneFocusActive: Boolean
        get() = synchronized(lock) { ringtoneFocusActive }

    val isMediaFocusHeld: Boolean
        get() = synchronized(lock) { mediaFocusHeld }

    /**
     * Request voice communication focus (`AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE`).
     * Abandons any held parcel media focus first and ducks active parcel streams so Android
     * never fires a self-inflicted focus loss on voice.
     */
    fun requestVoiceFocus(
        owner: Any,
        onFocusChange: (Int) -> Unit,
    ): Int {
        val abandonMedia: Boolean
        val abandonPreviousVoice: Boolean
        val gen: Long
        synchronized(lock) {
            abandonMedia = mediaFocusHeld
            if (mediaFocusHeld) {
                mediaFocusHeld = false
                mediaFocusGeneration++
            }
            if (mediaWanted) {
                _mediaFocusState.value = MediaFocusState.DUCKED
            }
            abandonPreviousVoice = voiceFocusActive || voiceFocusOwner != null
            voiceFocusActive = false
            gen = ++voiceFocusGeneration
            voiceFocusOwner = owner
            voiceFocusListener = onFocusChange
        }

        if (abandonMedia) {
            val _ = runCatching { bridge.abandonMediaFocus() }
        }
        if (abandonPreviousVoice) {
            val _ = runCatching { bridge.abandonVoiceFocus() }
        }

        val result = runCatching {
            bridge.requestVoiceFocus { change -> onVoiceFocusChange(gen, change) }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        synchronized(lock) {
            if (voiceFocusGeneration == gen) {
                if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    voiceFocusActive = true
                    if (mediaWanted) {
                        _mediaFocusState.value = MediaFocusState.DUCKED
                    }
                } else {
                    voiceFocusActive = false
                    if (voiceFocusOwner === owner) {
                        voiceFocusOwner = null
                        voiceFocusListener = null
                    }
                    if (mediaWanted) {
                        mediaLostPermanently = true
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                }
            }
        }
        return result
    }

    /**
     * Abandon voice communication focus for [owner].
     *
     * When [externalLoss] is `false` (normal call end / release), parcel media focus is restored
     * if parcel streams still want playback. When [externalLoss] is `true` (another app took
     * `AUDIOFOCUS_LOSS`), parcel media stays paused so Linkpoint does not steal focus back.
     */
    fun abandonVoiceFocus(
        owner: Any,
        externalLoss: Boolean = false,
    ) {
        val shouldRestoreMedia: Boolean
        synchronized(lock) {
            if (voiceFocusOwner !== owner) return
            voiceFocusOwner = null
            voiceFocusListener = null
            voiceFocusActive = false
            voiceFocusGeneration++
            if (externalLoss) {
                if (mediaWanted) {
                    mediaLostPermanently = true
                    _mediaFocusState.value = MediaFocusState.PAUSED
                }
                shouldRestoreMedia = false
            } else {
                shouldRestoreMedia = mediaWanted && !mediaLostPermanently && !ringtoneFocusActive
            }
        }

        val _ = runCatching { bridge.abandonVoiceFocus() }

        if (shouldRestoreMedia) {
            val _ = requestMediaFocusIfIdle()
        }
    }

    /**
     * Request transient ringtone focus (`USAGE_NOTIFICATION_RINGTONE`, `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`)
     * for foreground incoming call ringing. Abandons any held parcel media focus and ducks active
     * parcel streams until [abandonRingtoneFocus] is called.
     */
    fun requestRingtoneFocus(
        owner: Any,
        onFocusChange: (Int) -> Unit = {},
    ): Int {
        val abandonMedia: Boolean
        val abandonPreviousRingtone: Boolean
        val gen: Long
        synchronized(lock) {
            abandonMedia = mediaFocusHeld
            if (mediaFocusHeld) {
                mediaFocusHeld = false
                mediaFocusGeneration++
            }
            if (mediaWanted) {
                _mediaFocusState.value = MediaFocusState.DUCKED
            }
            abandonPreviousRingtone = ringtoneFocusActive || ringtoneFocusOwner != null
            ringtoneFocusActive = false
            gen = ++ringtoneFocusGeneration
            ringtoneFocusOwner = owner
            ringtoneFocusListener = onFocusChange
        }

        if (abandonMedia) {
            val _ = runCatching { bridge.abandonMediaFocus() }
        }
        if (abandonPreviousRingtone) {
            val _ = runCatching { bridge.abandonRingtoneFocus() }
        }

        val result = runCatching {
            bridge.requestRingtoneFocus { change -> onRingtoneFocusChange(gen, change) }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        synchronized(lock) {
            if (ringtoneFocusGeneration == gen) {
                if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    ringtoneFocusActive = true
                    if (mediaWanted) {
                        _mediaFocusState.value = MediaFocusState.DUCKED
                    }
                } else {
                    ringtoneFocusActive = false
                    if (ringtoneFocusOwner === owner) {
                        ringtoneFocusOwner = null
                        ringtoneFocusListener = null
                    }
                }
            }
        }
        return result
    }

    /**
     * Abandon foreground ringtone focus for [owner] and restore parcel media focus when neither
     * voice communication nor permanent external focus loss is active.
     */
    fun abandonRingtoneFocus(owner: Any) {
        val shouldRestoreMedia: Boolean
        synchronized(lock) {
            if (ringtoneFocusOwner !== owner) return
            ringtoneFocusOwner = null
            ringtoneFocusListener = null
            ringtoneFocusActive = false
            ringtoneFocusGeneration++
            shouldRestoreMedia = mediaWanted && !mediaLostPermanently && !voiceFocusActive
        }

        val _ = runCatching { bridge.abandonRingtoneFocus() }

        if (shouldRestoreMedia) {
            val _ = requestMediaFocusIfIdle()
        }
    }

    /**
     * Update whether any parcel stream (music and/or audio media) currently wants playback.
     * Shares a single Android `AUDIOFOCUS_GAIN` grant across both streams when voice is idle,
     * and never requests `AUDIOFOCUS_GAIN` while voice holds focus.
     */
    fun setMediaPlaybackWanted(wanted: Boolean): MediaFocusState {
        val abandonMedia: Boolean
        val needRequest: Boolean
        val currentState: MediaFocusState
        synchronized(lock) {
            val wasWanted = mediaWanted
            mediaWanted = wanted
            if (!wanted) {
                mediaLostPermanently = false
                abandonMedia = mediaFocusHeld
                if (mediaFocusHeld) {
                    mediaFocusHeld = false
                    mediaFocusGeneration++
                }
                _mediaFocusState.value = MediaFocusState.GAINED
                needRequest = false
                currentState = MediaFocusState.GAINED
            } else if (voiceFocusActive || ringtoneFocusActive) {
                mediaLostPermanently = false
                abandonMedia = false
                needRequest = false
                _mediaFocusState.value = MediaFocusState.DUCKED
                currentState = MediaFocusState.DUCKED
            } else if (mediaFocusHeld) {
                abandonMedia = false
                needRequest = false
                currentState = _mediaFocusState.value
            } else if (wasWanted && mediaLostPermanently) {
                // External app took permanent focus while parcel audio remained configured on;
                // do not steal focus back until the user explicitly restarts/reconnects playback.
                abandonMedia = false
                needRequest = false
                _mediaFocusState.value = MediaFocusState.PAUSED
                currentState = MediaFocusState.PAUSED
            } else {
                mediaLostPermanently = false
                abandonMedia = false
                needRequest = true
                currentState = _mediaFocusState.value
            }
        }

        if (abandonMedia) {
            val _ = runCatching { bridge.abandonMediaFocus() }
        }
        return if (needRequest) {
            requestMediaFocusIfIdle()
        } else {
            currentState
        }
    }

    /**
     * Explicitly recover parcel media focus after an external `AUDIOFOCUS_LOSS` (e.g. user tapped
     * reconnect or Play Media). Still respects active voice priority.
     */
    fun requestMediaFocusRecovery(): MediaFocusState {
        val shouldRequest: Boolean
        val currentState: MediaFocusState
        synchronized(lock) {
            mediaLostPermanently = false
            if (!mediaWanted) {
                shouldRequest = false
                currentState = _mediaFocusState.value
            } else if (voiceFocusActive || ringtoneFocusActive) {
                shouldRequest = false
                _mediaFocusState.value = MediaFocusState.DUCKED
                currentState = MediaFocusState.DUCKED
            } else if (mediaFocusHeld) {
                shouldRequest = false
                _mediaFocusState.value = MediaFocusState.GAINED
                currentState = MediaFocusState.GAINED
            } else {
                shouldRequest = true
                currentState = _mediaFocusState.value
            }
        }
        return if (shouldRequest) requestMediaFocusIfIdle() else currentState
    }

    /** Abandon all held voice, ringtone, and media audio focus requests cleanly. Idempotent. */
    fun release() {
        val abandonVoice: Boolean
        val abandonRingtone: Boolean
        val abandonMedia: Boolean
        synchronized(lock) {
            abandonVoice = voiceFocusActive || voiceFocusOwner != null
            abandonRingtone = ringtoneFocusActive || ringtoneFocusOwner != null
            abandonMedia = mediaFocusHeld
            voiceFocusOwner = null
            voiceFocusListener = null
            voiceFocusActive = false
            voiceFocusGeneration++
            ringtoneFocusOwner = null
            ringtoneFocusListener = null
            ringtoneFocusActive = false
            ringtoneFocusGeneration++
            mediaWanted = false
            mediaFocusHeld = false
            mediaLostPermanently = false
            mediaFocusGeneration++
            _mediaFocusState.value = MediaFocusState.GAINED
        }
        if (abandonVoice) {
            val _ = runCatching { bridge.abandonVoiceFocus() }
        }
        if (abandonRingtone) {
            val _ = runCatching { bridge.abandonRingtoneFocus() }
        }
        if (abandonMedia) {
            val _ = runCatching { bridge.abandonMediaFocus() }
        }
    }

    private fun requestMediaFocusIfIdle(): MediaFocusState {
        val gen: Long
        synchronized(lock) {
            if (!mediaWanted) return MediaFocusState.GAINED
            if (voiceFocusActive || ringtoneFocusActive) {
                _mediaFocusState.value = MediaFocusState.DUCKED
                return MediaFocusState.DUCKED
            }
            if (mediaFocusHeld) return _mediaFocusState.value
            gen = ++mediaFocusGeneration
        }

        val result = runCatching {
            bridge.requestMediaFocus { change -> onMediaFocusChange(gen, change) }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        var abandonBecauseSuperseded = false
        val state = synchronized(lock) {
            if (gen != mediaFocusGeneration) {
                abandonBecauseSuperseded = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                _mediaFocusState.value
            } else if (voiceFocusActive || ringtoneFocusActive) {
                abandonBecauseSuperseded = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                mediaFocusHeld = false
                _mediaFocusState.value = MediaFocusState.DUCKED
                MediaFocusState.DUCKED
            } else if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                mediaFocusHeld = true
                mediaLostPermanently = false
                _mediaFocusState.value = MediaFocusState.GAINED
                MediaFocusState.GAINED
            } else {
                mediaFocusHeld = false
                _mediaFocusState.value = MediaFocusState.PAUSED
                MediaFocusState.PAUSED
            }
        }

        if (abandonBecauseSuperseded) {
            val _ = runCatching { bridge.abandonMediaFocus() }
        }
        return state
    }

    private fun onVoiceFocusChange(
        gen: Long,
        focusChange: Int,
    ) {
        val listener = synchronized(lock) {
            if (gen != voiceFocusGeneration || !voiceFocusActive) return
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    voiceFocusActive = false
                    if (mediaWanted) {
                        mediaLostPermanently = true
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    if (mediaWanted) {
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                AudioManager.AUDIOFOCUS_GAIN,
                -> {
                    if (mediaWanted) {
                        _mediaFocusState.value = MediaFocusState.DUCKED
                    }
                }
            }
            voiceFocusListener
        }
        listener?.invoke(focusChange)
    }

    private fun onRingtoneFocusChange(
        gen: Long,
        focusChange: Int,
    ) {
        val listener = synchronized(lock) {
            if (gen != ringtoneFocusGeneration || !ringtoneFocusActive) return
            if (focusChange == AudioManager.AUDIOFOCUS_LOSS || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                ringtoneFocusActive = false
            }
            ringtoneFocusListener
        }
        listener?.invoke(focusChange)
    }

    private fun onMediaFocusChange(
        gen: Long,
        focusChange: Int,
    ) {
        var abandonMedia = false
        synchronized(lock) {
            if (gen != mediaFocusGeneration || voiceFocusActive || ringtoneFocusActive) return
            when (focusChange) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    mediaFocusHeld = true
                    mediaLostPermanently = false
                    _mediaFocusState.value = MediaFocusState.GAINED
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    _mediaFocusState.value = MediaFocusState.DUCKED
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    _mediaFocusState.value = MediaFocusState.PAUSED
                }

                AudioManager.AUDIOFOCUS_LOSS -> {
                    mediaFocusHeld = false
                    mediaLostPermanently = true
                    mediaFocusGeneration++
                    _mediaFocusState.value = MediaFocusState.PAUSED
                    abandonMedia = true
                }
            }
        }
        if (abandonMedia) {
            val _ = runCatching { bridge.abandonMediaFocus() }
        }
    }

    internal interface FocusBridge {
        fun requestVoiceFocus(onFocusChange: (Int) -> Unit): Int
        fun abandonVoiceFocus()
        fun requestRingtoneFocus(onFocusChange: (Int) -> Unit): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        fun abandonRingtoneFocus() = Unit
        fun requestMediaFocus(onFocusChange: (Int) -> Unit): Int
        fun abandonMediaFocus()
    }

    private class AndroidFocusBridge(
        appContext: Context,
    ) : FocusBridge {
        private val audioManager: AudioManager? =
            appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        private val bridgeLock = Any()
        private var voiceRequest: AudioFocusRequest? = null
        private var ringtoneRequest: AudioFocusRequest? = null
        private var mediaRequest: AudioFocusRequest? = null

        override fun requestVoiceFocus(onFocusChange: (Int) -> Unit): Int {
            val am = audioManager ?: return AudioManager.AUDIOFOCUS_REQUEST_FAILED
            val previous = synchronized(bridgeLock) {
                val existing = voiceRequest
                voiceRequest = null
                existing
            }
            if (previous != null) {
                val _ = am.abandonAudioFocusRequest(previous)
            }
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { change -> onFocusChange(change) }
                .build()
            synchronized(bridgeLock) {
                voiceRequest = req
            }
            val result = try {
                am.requestAudioFocus(req)
            } catch (t: Throwable) {
                synchronized(bridgeLock) {
                    if (voiceRequest === req) {
                        voiceRequest = null
                    }
                }
                throw t
            }
            if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                synchronized(bridgeLock) {
                    if (voiceRequest === req) {
                        voiceRequest = null
                    }
                }
            }
            return result
        }

        override fun abandonVoiceFocus() {
            val req = synchronized(bridgeLock) {
                val existing = voiceRequest
                voiceRequest = null
                existing
            } ?: return
            val _ = audioManager?.abandonAudioFocusRequest(req)
        }

        override fun requestRingtoneFocus(onFocusChange: (Int) -> Unit): Int {
            val am = audioManager ?: return AudioManager.AUDIOFOCUS_REQUEST_FAILED
            val previous = synchronized(bridgeLock) {
                val existing = ringtoneRequest
                ringtoneRequest = null
                existing
            }
            if (previous != null) {
                val _ = am.abandonAudioFocusRequest(previous)
            }
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { change -> onFocusChange(change) }
                .build()
            synchronized(bridgeLock) {
                ringtoneRequest = req
            }
            val result = try {
                am.requestAudioFocus(req)
            } catch (t: Throwable) {
                synchronized(bridgeLock) {
                    if (ringtoneRequest === req) {
                        ringtoneRequest = null
                    }
                }
                throw t
            }
            if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                synchronized(bridgeLock) {
                    if (ringtoneRequest === req) {
                        ringtoneRequest = null
                    }
                }
            }
            return result
        }

        override fun abandonRingtoneFocus() {
            val req = synchronized(bridgeLock) {
                val existing = ringtoneRequest
                ringtoneRequest = null
                existing
            } ?: return
            val _ = audioManager?.abandonAudioFocusRequest(req)
        }

        override fun requestMediaFocus(onFocusChange: (Int) -> Unit): Int {
            val am = audioManager ?: return AudioManager.AUDIOFOCUS_REQUEST_FAILED
            val previous = synchronized(bridgeLock) {
                val existing = mediaRequest
                mediaRequest = null
                existing
            }
            if (previous != null) {
                val _ = am.abandonAudioFocusRequest(previous)
            }
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener { change -> onFocusChange(change) }
                .build()
            synchronized(bridgeLock) {
                mediaRequest = req
            }
            val result = try {
                am.requestAudioFocus(req)
            } catch (t: Throwable) {
                synchronized(bridgeLock) {
                    if (mediaRequest === req) {
                        mediaRequest = null
                    }
                }
                throw t
            }
            if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                synchronized(bridgeLock) {
                    if (mediaRequest === req) {
                        mediaRequest = null
                    }
                }
            }
            return result
        }

        override fun abandonMediaFocus() {
            val req = synchronized(bridgeLock) {
                val existing = mediaRequest
                mediaRequest = null
                existing
            } ?: return
            val _ = audioManager?.abandonAudioFocusRequest(req)
        }
    }

    companion object {
        /** Volume multiplier applied to parcel streams while ducked for voice or external transient ducking. */
        const val DUCK_VOLUME_MULTIPLIER: Float = 0.2f
    }
}
