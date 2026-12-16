package app.linkpoint.viewer.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/** Effective playback focus state for shared parcel music and parcel audio media streams. */
enum class MediaFocusState {
    /** Full playback permitted (volume scale = 1.0f). */
    GAINED,

    /** Playback permitted at reduced volume (ducked for active voice, ringtone, preview, or external transient duck). */
    DUCKED,

    /** Playback must pause because audio focus was lost transiently or permanently. */
    PAUSED,
}

/**
 * App-level Android audio focus coordinator arbitrating focus across all audio lanes:
 * WebRTC voice (`AndroidWebRtcVoiceEngine` / `VoiceAudioFocusController`), foreground incoming
 * call ringtones (`IncomingCallRingtoneController`), notification tone previews
 * (`NotificationTonePreviewController`), foreground UI chimes (`UiAudioPolicyCoordinator` /
 * `LocalUiSounds`), and parcel audio streams (`ParcelAudioPlayer` / `StreamPlayer`).
 *
 * Strict arbitration priority:
 * 1. Voice communication (`AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE`) overrides ringtones, tone
 *    previews, UI chimes, and parcel media.
 * 2. Foreground ringtone (`USAGE_NOTIFICATION_RINGTONE`, `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`)
 *    overrides tone previews, UI chimes, and parcel media.
 * 3. Notification tone preview (`USAGE_NOTIFICATION`, `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`)
 *    overrides parcel media and blocks UI chimes.
 * 4. Foreground UI chimes (`USAGE_ASSISTANCE_SONIFICATION`):
 *    - When parcel media holds focus (`isMediaFocusHeld`), grants an internal co-mixing lease
 *      without requesting raw Android `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`, keeping parcel music
 *      at 100% volume (`MediaFocusState.GAINED`).
 *    - When parcel media is idle, acquires a reference-counted external
 *      `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` focus request so external music apps duck cleanly.
 * 5. Parcel media (`AUDIOFOCUS_GAIN`) shares a single grant across music and audio media when
 *    higher-priority lanes are idle, ducks while voice/ringtone/tone preview is active, and
 *    respects external permanent `AUDIOFOCUS_LOSS`.
 */
class AppAudioFocusCoordinator internal constructor(
    private val bridge: FocusBridge,
) {
    constructor(context: Context) : this(AndroidFocusBridge(context.applicationContext))

    private val lock = Any()
    private var voiceFocusOwner: Any? = null
    private var voiceFocusListener: ((Int) -> Unit)? = null
    private var voiceFocusActive: Boolean = false
    private var voiceFocusTransientlyLost: Boolean = false
    private var voiceFocusGeneration: Long = 0L
    private var voiceFocusRequestToken: Long? = null

    private var ringtoneFocusOwner: Any? = null
    private var ringtoneFocusListener: ((Int) -> Unit)? = null
    private var ringtoneFocusActive: Boolean = false
    private var ringtoneFocusTransientlyLost: Boolean = false
    private var ringtoneFocusGeneration: Long = 0L
    private var ringtoneFocusRequestToken: Long? = null

    private var tonePreviewFocusOwner: Any? = null
    private var tonePreviewFocusListener: ((Int) -> Unit)? = null
    private var tonePreviewFocusActive: Boolean = false
    private var tonePreviewFocusTransientlyLost: Boolean = false
    private var tonePreviewFocusGeneration: Long = 0L
    private var tonePreviewFocusRequestToken: Long? = null

    private var uiChimeExternalFocusHeld: Boolean = false
    private var uiChimeExternalLeaseCount: Int = 0
    private var uiChimeCoMixLeaseCount: Int = 0
    private var uiChimeFocusGeneration: Long = 0L
    private var uiChimeRequestSeq: Long = 0L
    private var uiChimeFocusRequestToken: Long? = null

    private var mediaWanted: Boolean = false
    private var mediaFocusHeld: Boolean = false
    private var mediaLostPermanently: Boolean = false
    private var mediaFocusGeneration: Long = 0L
    private var mediaFocusRequestToken: Long? = null

    private val _mediaFocusState = MutableStateFlow(MediaFocusState.GAINED)

    /** Observable focus state applied to parcel music and parcel audio media streams. */
    val mediaFocusState: StateFlow<MediaFocusState> = _mediaFocusState

    val isVoiceFocusActive: Boolean
        get() = synchronized(lock) { voiceFocusActive }

    val isRingtoneFocusActive: Boolean
        get() = synchronized(lock) { ringtoneFocusActive }

    val isTonePreviewFocusActive: Boolean
        get() = synchronized(lock) { tonePreviewFocusActive }

    val isUiChimeFocusHeld: Boolean
        get() = synchronized(lock) { uiChimeExternalFocusHeld || uiChimeCoMixLeaseCount > 0 }

    val isUiChimeExternalFocusHeld: Boolean
        get() = synchronized(lock) { uiChimeExternalFocusHeld }

    val activeUiChimeLeases: Int
        get() = synchronized(lock) { uiChimeExternalLeaseCount + uiChimeCoMixLeaseCount }

    val isMediaFocusHeld: Boolean
        get() = synchronized(lock) { mediaFocusHeld }

    private fun hasHigherThanMediaFocusLocked(): Boolean = voiceFocusActive ||
        ringtoneFocusActive ||
        ringtoneFocusTransientlyLost ||
        tonePreviewFocusActive ||
        tonePreviewFocusTransientlyLost

    private fun higherThanMediaFocusStateLocked(): MediaFocusState = if (voiceFocusTransientlyLost || ringtoneFocusTransientlyLost || tonePreviewFocusTransientlyLost) {
        MediaFocusState.PAUSED
    } else {
        MediaFocusState.DUCKED
    }

    /**
     * Request voice communication focus (`AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE`).
     * Preempts any active ringtone, tone preview, external UI chime focus, and parcel media focus
     * so Android never fires a self-inflicted focus loss on voice.
     */
    fun requestVoiceFocus(
        owner: Any,
        onFocusChange: (Int) -> Unit,
    ): Int {
        val mediaTokenToAbandon: Long?
        val previousVoiceTokenToAbandon: Long?
        val ringtoneTokenToAbandon: Long?
        val preemptedRingtoneListener: ((Int) -> Unit)?
        val tonePreviewTokenToAbandon: Long?
        val preemptedTonePreviewListener: ((Int) -> Unit)?
        val uiChimeTokenToAbandon: Long?
        val gen: Long
        synchronized(lock) {
            mediaTokenToAbandon = if (mediaFocusHeld) mediaFocusRequestToken else null
            if (mediaFocusHeld) {
                mediaFocusHeld = false
                mediaFocusRequestToken = null
                mediaFocusGeneration++
            }
            if (mediaWanted && !mediaLostPermanently) {
                _mediaFocusState.value = MediaFocusState.DUCKED
            }
            val abandonRingtone = ringtoneFocusActive || ringtoneFocusTransientlyLost || ringtoneFocusOwner != null
            ringtoneTokenToAbandon = if (abandonRingtone) ringtoneFocusRequestToken else null
            preemptedRingtoneListener = if (ringtoneFocusActive) ringtoneFocusListener else null
            if (abandonRingtone) {
                ringtoneFocusActive = false
                ringtoneFocusTransientlyLost = false
                ringtoneFocusOwner = null
                ringtoneFocusListener = null
                ringtoneFocusRequestToken = null
                ringtoneFocusGeneration++
            }
            val abandonTonePreview = tonePreviewFocusActive || tonePreviewFocusTransientlyLost || tonePreviewFocusOwner != null
            tonePreviewTokenToAbandon = if (abandonTonePreview) tonePreviewFocusRequestToken else null
            preemptedTonePreviewListener = if (tonePreviewFocusActive) tonePreviewFocusListener else null
            if (abandonTonePreview) {
                tonePreviewFocusActive = false
                tonePreviewFocusTransientlyLost = false
                tonePreviewFocusOwner = null
                tonePreviewFocusListener = null
                tonePreviewFocusRequestToken = null
                tonePreviewFocusGeneration++
            }
            uiChimeTokenToAbandon = if (uiChimeExternalFocusHeld) uiChimeFocusRequestToken else null
            if (uiChimeExternalFocusHeld || uiChimeCoMixLeaseCount > 0) {
                uiChimeExternalFocusHeld = false
                uiChimeExternalLeaseCount = 0
                uiChimeCoMixLeaseCount = 0
                uiChimeFocusRequestToken = null
            }
            uiChimeFocusGeneration++
            previousVoiceTokenToAbandon = if (voiceFocusActive || voiceFocusOwner != null) {
                voiceFocusRequestToken
            } else {
                null
            }
            voiceFocusActive = false
            voiceFocusTransientlyLost = false
            gen = ++voiceFocusGeneration
            voiceFocusOwner = owner
            voiceFocusListener = onFocusChange
            voiceFocusRequestToken = gen
        }

        preemptedRingtoneListener?.invoke(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        preemptedTonePreviewListener?.invoke(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        if (ringtoneTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonRingtoneFocus(ringtoneTokenToAbandon) }
        }
        if (tonePreviewTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonTonePreviewFocus(tonePreviewTokenToAbandon) }
        }
        if (uiChimeTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonUiChimeFocus(uiChimeTokenToAbandon) }
        }
        if (mediaTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonMediaFocus(mediaTokenToAbandon) }
        }
        if (previousVoiceTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonVoiceFocus(previousVoiceTokenToAbandon) }
        }

        val result = runCatching {
            bridge.requestVoiceFocus(gen) { change -> onVoiceFocusChange(gen, change) }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        var abandonSuperseded = false
        val effectiveResult = synchronized(lock) {
            if (voiceFocusGeneration != gen) {
                abandonSuperseded = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                AudioManager.AUDIOFOCUS_REQUEST_FAILED
            } else if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                voiceFocusActive = true
                if (mediaWanted && !mediaLostPermanently) {
                    _mediaFocusState.value = MediaFocusState.DUCKED
                }
                result
            } else {
                voiceFocusActive = false
                if (voiceFocusOwner === owner) {
                    voiceFocusOwner = null
                    voiceFocusListener = null
                }
                if (voiceFocusRequestToken == gen) {
                    voiceFocusRequestToken = null
                }
                if (mediaWanted) {
                    mediaLostPermanently = true
                    _mediaFocusState.value = MediaFocusState.PAUSED
                }
                result
            }
        }
        if (abandonSuperseded) {
            val _ = runCatching { bridge.abandonVoiceFocus(gen) }
        }
        return effectiveResult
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
        val tokenToAbandon: Long?
        val shouldRestoreMedia: Boolean
        synchronized(lock) {
            if (voiceFocusOwner !== owner) return
            tokenToAbandon = voiceFocusRequestToken
            voiceFocusOwner = null
            voiceFocusListener = null
            voiceFocusActive = false
            voiceFocusTransientlyLost = false
            voiceFocusRequestToken = null
            voiceFocusGeneration++
            if (externalLoss) {
                if (mediaWanted) {
                    mediaLostPermanently = true
                    _mediaFocusState.value = MediaFocusState.PAUSED
                }
                shouldRestoreMedia = false
            } else {
                shouldRestoreMedia = mediaWanted && !mediaLostPermanently && !hasHigherThanMediaFocusLocked()
            }
        }

        if (tokenToAbandon != null) {
            val _ = runCatching { bridge.abandonVoiceFocus(tokenToAbandon) }
        }

        if (shouldRestoreMedia) {
            val _ = requestMediaFocusIfIdle()
        }
    }

    /**
     * Request transient ringtone focus (`USAGE_NOTIFICATION_RINGTONE`, `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`)
     * for foreground incoming call ringing. Denied if voice communication focus is active;
     * preempts any active tone preview, external UI chime focus, and parcel media focus.
     */
    fun requestRingtoneFocus(
        owner: Any,
        onFocusChange: (Int) -> Unit = {},
    ): Int {
        val mediaTokenToAbandon: Long?
        val previousRingtoneTokenToAbandon: Long?
        val tonePreviewTokenToAbandon: Long?
        val preemptedTonePreviewListener: ((Int) -> Unit)?
        val uiChimeTokenToAbandon: Long?
        val gen: Long
        synchronized(lock) {
            if (voiceFocusActive) {
                return AudioManager.AUDIOFOCUS_REQUEST_FAILED
            }
            mediaTokenToAbandon = if (mediaFocusHeld) mediaFocusRequestToken else null
            if (mediaFocusHeld) {
                mediaFocusHeld = false
                mediaFocusRequestToken = null
                mediaFocusGeneration++
            }
            if (mediaWanted && !mediaLostPermanently) {
                _mediaFocusState.value = MediaFocusState.DUCKED
            }
            val abandonTonePreview = tonePreviewFocusActive || tonePreviewFocusTransientlyLost || tonePreviewFocusOwner != null
            tonePreviewTokenToAbandon = if (abandonTonePreview) tonePreviewFocusRequestToken else null
            preemptedTonePreviewListener = if (tonePreviewFocusActive) tonePreviewFocusListener else null
            if (abandonTonePreview) {
                tonePreviewFocusActive = false
                tonePreviewFocusTransientlyLost = false
                tonePreviewFocusOwner = null
                tonePreviewFocusListener = null
                tonePreviewFocusRequestToken = null
                tonePreviewFocusGeneration++
            }
            uiChimeTokenToAbandon = if (uiChimeExternalFocusHeld) uiChimeFocusRequestToken else null
            if (uiChimeExternalFocusHeld || uiChimeCoMixLeaseCount > 0) {
                uiChimeExternalFocusHeld = false
                uiChimeExternalLeaseCount = 0
                uiChimeCoMixLeaseCount = 0
                uiChimeFocusRequestToken = null
            }
            uiChimeFocusGeneration++
            previousRingtoneTokenToAbandon = if (ringtoneFocusActive || ringtoneFocusTransientlyLost || ringtoneFocusOwner != null) {
                ringtoneFocusRequestToken
            } else {
                null
            }
            ringtoneFocusActive = false
            ringtoneFocusTransientlyLost = false
            gen = ++ringtoneFocusGeneration
            ringtoneFocusOwner = owner
            ringtoneFocusListener = onFocusChange
            ringtoneFocusRequestToken = gen
        }

        preemptedTonePreviewListener?.invoke(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        if (tonePreviewTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonTonePreviewFocus(tonePreviewTokenToAbandon) }
        }
        if (uiChimeTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonUiChimeFocus(uiChimeTokenToAbandon) }
        }
        if (mediaTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonMediaFocus(mediaTokenToAbandon) }
        }
        if (previousRingtoneTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonRingtoneFocus(previousRingtoneTokenToAbandon) }
        }

        val result = runCatching {
            bridge.requestRingtoneFocus(gen) { change -> onRingtoneFocusChange(gen, change) }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        var abandonSuperseded = false
        var restoreMedia = false
        val effectiveResult = synchronized(lock) {
            if (ringtoneFocusGeneration != gen || voiceFocusActive) {
                abandonSuperseded = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (ringtoneFocusGeneration == gen && ringtoneFocusOwner === owner) {
                    ringtoneFocusOwner = null
                    ringtoneFocusListener = null
                    ringtoneFocusActive = false
                    ringtoneFocusRequestToken = null
                }
                AudioManager.AUDIOFOCUS_REQUEST_FAILED
            } else if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                ringtoneFocusActive = true
                if (mediaWanted && !mediaLostPermanently) {
                    _mediaFocusState.value = MediaFocusState.DUCKED
                }
                result
            } else {
                ringtoneFocusActive = false
                if (ringtoneFocusOwner === owner) {
                    ringtoneFocusOwner = null
                    ringtoneFocusListener = null
                }
                if (ringtoneFocusRequestToken == gen) {
                    ringtoneFocusRequestToken = null
                }
                restoreMedia = mediaTokenToAbandon != null && mediaWanted && !mediaLostPermanently && !hasHigherThanMediaFocusLocked()
                if (!restoreMedia && mediaWanted && !mediaFocusHeld && !hasHigherThanMediaFocusLocked()) {
                    _mediaFocusState.value = MediaFocusState.PAUSED
                }
                result
            }
        }
        if (abandonSuperseded) {
            val _ = runCatching { bridge.abandonRingtoneFocus(gen) }
        }
        if (restoreMedia) {
            val _ = requestMediaFocusIfIdle()
        }
        return effectiveResult
    }

    /**
     * Abandon foreground ringtone focus for [owner] and restore parcel media focus when neither
     * voice communication, tone preview, permanent external focus loss, nor transient external
     * focus loss is active.
     *
     * When [externalLoss] is `true` (another app took `AUDIOFOCUS_LOSS`), parcel media stays
     * paused so Linkpoint does not steal focus back. When [transientExternalLoss] is `true` (or
     * transient external loss was recorded on the ringtone lane) and parcel media wants playback,
     * the interrupted focus token stays parked until Android delivers `AUDIOFOCUS_GAIN` or
     * `AUDIOFOCUS_LOSS`, keeping parcel media paused during the interruption.
     */
    fun abandonRingtoneFocus(
        owner: Any,
        externalLoss: Boolean = false,
        transientExternalLoss: Boolean = false,
    ) {
        val tokenToAbandon: Long?
        val shouldRestoreMedia: Boolean
        synchronized(lock) {
            if (ringtoneFocusOwner !== owner) return
            val isTransientLoss = !externalLoss && (transientExternalLoss || ringtoneFocusTransientlyLost)
            if (isTransientLoss && mediaWanted && !mediaLostPermanently && ringtoneFocusRequestToken != null) {
                ringtoneFocusOwner = null
                ringtoneFocusListener = null
                ringtoneFocusActive = false
                ringtoneFocusTransientlyLost = true
                _mediaFocusState.value = MediaFocusState.PAUSED
                tokenToAbandon = null
                shouldRestoreMedia = false
            } else {
                tokenToAbandon = ringtoneFocusRequestToken
                ringtoneFocusOwner = null
                ringtoneFocusListener = null
                ringtoneFocusActive = false
                ringtoneFocusTransientlyLost = false
                ringtoneFocusRequestToken = null
                ringtoneFocusGeneration++
                if (externalLoss) {
                    if (mediaWanted) {
                        mediaLostPermanently = true
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                    shouldRestoreMedia = false
                } else if (isTransientLoss) {
                    if (mediaWanted) {
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                    shouldRestoreMedia = false
                } else {
                    shouldRestoreMedia = mediaWanted && !mediaLostPermanently && !hasHigherThanMediaFocusLocked()
                }
            }
        }

        if (tokenToAbandon != null) {
            val _ = runCatching { bridge.abandonRingtoneFocus(tokenToAbandon) }
        }

        if (shouldRestoreMedia) {
            val _ = requestMediaFocusIfIdle()
        }
    }

    /**
     * Request transient notification tone preview focus (`USAGE_NOTIFICATION`,
     * `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`). Denied while voice communication or foreground
     * ringtone focus is active; ducks parcel media until [abandonTonePreviewFocus] is called.
     */
    fun requestTonePreviewFocus(
        owner: Any,
        onFocusChange: (Int) -> Unit = {},
    ): Int {
        val mediaTokenToAbandon: Long?
        val parkedRingtoneTokenToAbandon: Long?
        val previousPreviewTokenToAbandon: Long?
        val preemptedPreviewListener: ((Int) -> Unit)?
        val uiChimeTokenToAbandon: Long?
        val gen: Long
        synchronized(lock) {
            if (voiceFocusActive || ringtoneFocusActive) {
                return AudioManager.AUDIOFOCUS_REQUEST_FAILED
            }
            mediaTokenToAbandon = if (mediaFocusHeld) mediaFocusRequestToken else null
            if (mediaFocusHeld) {
                mediaFocusHeld = false
                mediaFocusRequestToken = null
                mediaFocusGeneration++
            }
            if (mediaWanted && !mediaLostPermanently) {
                _mediaFocusState.value = MediaFocusState.DUCKED
            }
            parkedRingtoneTokenToAbandon = if (ringtoneFocusTransientlyLost) {
                val token = ringtoneFocusRequestToken
                ringtoneFocusOwner = null
                ringtoneFocusListener = null
                ringtoneFocusActive = false
                ringtoneFocusTransientlyLost = false
                ringtoneFocusRequestToken = null
                ringtoneFocusGeneration++
                token
            } else {
                null
            }
            uiChimeTokenToAbandon = if (uiChimeExternalFocusHeld) uiChimeFocusRequestToken else null
            if (uiChimeExternalFocusHeld || uiChimeCoMixLeaseCount > 0) {
                uiChimeExternalFocusHeld = false
                uiChimeExternalLeaseCount = 0
                uiChimeCoMixLeaseCount = 0
                uiChimeFocusRequestToken = null
            }
            uiChimeFocusGeneration++
            previousPreviewTokenToAbandon = if (tonePreviewFocusActive || tonePreviewFocusTransientlyLost || tonePreviewFocusOwner != null) {
                tonePreviewFocusRequestToken
            } else {
                null
            }
            preemptedPreviewListener = if (tonePreviewFocusActive && tonePreviewFocusOwner !== owner) {
                tonePreviewFocusListener
            } else {
                null
            }
            tonePreviewFocusActive = false
            tonePreviewFocusTransientlyLost = false
            gen = ++tonePreviewFocusGeneration
            tonePreviewFocusOwner = owner
            tonePreviewFocusListener = onFocusChange
            tonePreviewFocusRequestToken = gen
        }

        preemptedPreviewListener?.invoke(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        if (parkedRingtoneTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonRingtoneFocus(parkedRingtoneTokenToAbandon) }
        }
        if (uiChimeTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonUiChimeFocus(uiChimeTokenToAbandon) }
        }
        if (mediaTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonMediaFocus(mediaTokenToAbandon) }
        }
        if (previousPreviewTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonTonePreviewFocus(previousPreviewTokenToAbandon) }
        }

        val result = runCatching {
            bridge.requestTonePreviewFocus(gen) { change -> onTonePreviewFocusChange(gen, change) }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        var abandonSuperseded = false
        var restoreMedia = false
        val effectiveResult = synchronized(lock) {
            if (tonePreviewFocusGeneration != gen || voiceFocusActive || ringtoneFocusActive) {
                abandonSuperseded = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (tonePreviewFocusGeneration == gen && tonePreviewFocusOwner === owner) {
                    tonePreviewFocusOwner = null
                    tonePreviewFocusListener = null
                    tonePreviewFocusActive = false
                    tonePreviewFocusRequestToken = null
                }
                AudioManager.AUDIOFOCUS_REQUEST_FAILED
            } else if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                tonePreviewFocusActive = true
                if (mediaWanted && !mediaLostPermanently) {
                    _mediaFocusState.value = MediaFocusState.DUCKED
                }
                result
            } else {
                tonePreviewFocusActive = false
                if (tonePreviewFocusOwner === owner) {
                    tonePreviewFocusOwner = null
                    tonePreviewFocusListener = null
                }
                if (tonePreviewFocusRequestToken == gen) {
                    tonePreviewFocusRequestToken = null
                }
                restoreMedia = mediaTokenToAbandon != null && mediaWanted && !mediaLostPermanently && !hasHigherThanMediaFocusLocked()
                if (!restoreMedia && mediaWanted && !mediaFocusHeld && !hasHigherThanMediaFocusLocked()) {
                    _mediaFocusState.value = MediaFocusState.PAUSED
                }
                result
            }
        }
        if (abandonSuperseded) {
            val _ = runCatching { bridge.abandonTonePreviewFocus(gen) }
        }
        if (restoreMedia) {
            val _ = requestMediaFocusIfIdle()
        }
        return effectiveResult
    }

    /**
     * Abandon notification tone preview focus for [owner] and restore parcel media focus when
     * higher-priority lanes are idle and neither permanent nor transient external focus loss is
     * active.
     *
     * When [externalLoss] is `true` (another app took `AUDIOFOCUS_LOSS`), parcel media stays
     * paused so Linkpoint does not steal focus back. When [transientExternalLoss] is `true` (or
     * transient external loss was recorded on the tone preview lane) and parcel media wants
     * playback, the interrupted focus token stays parked until Android delivers `AUDIOFOCUS_GAIN`
     * or `AUDIOFOCUS_LOSS`, keeping parcel media paused during the interruption.
     */
    fun abandonTonePreviewFocus(
        owner: Any,
        externalLoss: Boolean = false,
        transientExternalLoss: Boolean = false,
    ) {
        val tokenToAbandon: Long?
        val shouldRestoreMedia: Boolean
        synchronized(lock) {
            if (tonePreviewFocusOwner !== owner) return
            val isTransientLoss = !externalLoss && (transientExternalLoss || tonePreviewFocusTransientlyLost)
            if (isTransientLoss && mediaWanted && !mediaLostPermanently && tonePreviewFocusRequestToken != null) {
                tonePreviewFocusOwner = null
                tonePreviewFocusListener = null
                tonePreviewFocusActive = false
                tonePreviewFocusTransientlyLost = true
                _mediaFocusState.value = MediaFocusState.PAUSED
                tokenToAbandon = null
                shouldRestoreMedia = false
            } else {
                tokenToAbandon = tonePreviewFocusRequestToken
                tonePreviewFocusOwner = null
                tonePreviewFocusListener = null
                tonePreviewFocusActive = false
                tonePreviewFocusTransientlyLost = false
                tonePreviewFocusRequestToken = null
                tonePreviewFocusGeneration++
                if (externalLoss) {
                    if (mediaWanted) {
                        mediaLostPermanently = true
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                    shouldRestoreMedia = false
                } else if (isTransientLoss) {
                    if (mediaWanted) {
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                    shouldRestoreMedia = false
                } else {
                    shouldRestoreMedia = mediaWanted && !mediaLostPermanently && !hasHigherThanMediaFocusLocked()
                }
            }
        }

        if (tokenToAbandon != null) {
            val _ = runCatching { bridge.abandonTonePreviewFocus(tokenToAbandon) }
        }

        if (shouldRestoreMedia) {
            val _ = requestMediaFocusIfIdle()
        }
    }

    /**
     * Acquire a reference-counted foreground UI chime focus lease.
     *
     * - Returns `null` when voice, ringtone, or tone preview focus is active.
     * - When parcel media already holds focus ([isMediaFocusHeld]), grants an internal co-mixing
     *   lease without requesting raw Android `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`, keeping parcel
     *   music at 100% volume (`MediaFocusState.GAINED`).
     * - When parcel media is idle, acquires a single shared Android
     *   `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` request so external music apps duck cleanly.
     */
    fun acquireUiChimeLease(): UiChimeFocusLease? {
        val gen: Long
        val requestToken: Long
        synchronized(lock) {
            if (hasHigherThanMediaFocusLocked()) return null
            if (mediaFocusHeld) {
                uiChimeCoMixLeaseCount++
                return UiChimeFocusLease(generation = uiChimeFocusGeneration, externalFocus = false)
            }
            if (uiChimeExternalFocusHeld) {
                uiChimeExternalLeaseCount++
                return UiChimeFocusLease(generation = uiChimeFocusGeneration, externalFocus = true)
            }
            gen = uiChimeFocusGeneration
            requestToken = ++uiChimeRequestSeq
        }

        val result = runCatching { bridge.requestUiChimeFocus(requestToken) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return null
        }

        var abandonSuperseded = false
        val lease = synchronized(lock) {
            if (uiChimeFocusGeneration != gen || hasHigherThanMediaFocusLocked()) {
                abandonSuperseded = true
                null
            } else if (mediaFocusHeld) {
                // Parcel media acquired AUDIOFOCUS_GAIN while the UI chime request was in flight;
                // abandon the transient external request and co-mix directly with parcel media.
                abandonSuperseded = true
                uiChimeCoMixLeaseCount++
                UiChimeFocusLease(generation = uiChimeFocusGeneration, externalFocus = false)
            } else if (uiChimeExternalFocusHeld) {
                // Another concurrent idle UI chime request already established external focus in
                // this generation; abandon our redundant OS token and share the active grant.
                abandonSuperseded = true
                uiChimeExternalLeaseCount++
                UiChimeFocusLease(generation = gen, externalFocus = true)
            } else {
                uiChimeExternalFocusHeld = true
                uiChimeFocusRequestToken = requestToken
                uiChimeExternalLeaseCount++
                UiChimeFocusLease(generation = gen, externalFocus = true)
            }
        }
        if (abandonSuperseded) {
            val _ = runCatching { bridge.abandonUiChimeFocus(requestToken) }
        }
        return lease
    }

    /**
     * Releases a previously acquired [UiChimeFocusLease]. Idempotent; abandons Android transient
     * focus only when the final active external lease completes.
     */
    fun releaseUiChimeLease(lease: UiChimeFocusLease) {
        if (!lease.markReleased()) return
        val tokenToAbandon = synchronized(lock) {
            if (lease.generation != uiChimeFocusGeneration) {
                null
            } else if (!lease.externalFocus) {
                uiChimeCoMixLeaseCount = (uiChimeCoMixLeaseCount - 1).coerceAtLeast(0)
                null
            } else if (!uiChimeExternalFocusHeld) {
                null
            } else {
                uiChimeExternalLeaseCount = (uiChimeExternalLeaseCount - 1).coerceAtLeast(0)
                if (uiChimeExternalLeaseCount == 0) {
                    val token = uiChimeFocusRequestToken
                    uiChimeExternalFocusHeld = false
                    uiChimeFocusRequestToken = null
                    token
                } else {
                    null
                }
            }
        }
        if (tokenToAbandon != null) {
            val _ = runCatching { bridge.abandonUiChimeFocus(tokenToAbandon) }
        }
    }

    /**
     * Immediately abandons any held UI chime transient focus (e.g. on background transition) and
     * invalidates outstanding leases so late `finally` releases do not double-abandon.
     */
    fun abandonUiChimeFocus() {
        val tokenToAbandon = synchronized(lock) {
            val token = if (uiChimeExternalFocusHeld) uiChimeFocusRequestToken else null
            uiChimeExternalFocusHeld = false
            uiChimeExternalLeaseCount = 0
            uiChimeCoMixLeaseCount = 0
            uiChimeFocusRequestToken = null
            uiChimeFocusGeneration++
            token
        }
        if (tokenToAbandon != null) {
            val _ = runCatching { bridge.abandonUiChimeFocus(tokenToAbandon) }
        }
    }

    /**
     * Update whether any parcel stream (music and/or audio media) currently wants playback.
     * Shares a single Android `AUDIOFOCUS_GAIN` grant across both streams when higher-priority
     * lanes are idle, and never requests `AUDIOFOCUS_GAIN` while voice, ringtone, or tone preview
     * holds focus.
     */
    fun setMediaPlaybackWanted(wanted: Boolean): MediaFocusState {
        val mediaTokenToAbandon: Long?
        val parkedRingtoneTokenToAbandon: Long?
        val parkedTonePreviewTokenToAbandon: Long?
        val needRequest: Boolean
        val currentState: MediaFocusState
        synchronized(lock) {
            val wasWanted = mediaWanted
            mediaWanted = wanted
            if (!wanted) {
                mediaLostPermanently = false
                mediaTokenToAbandon = if (mediaFocusHeld) mediaFocusRequestToken else null
                if (mediaFocusHeld) {
                    mediaFocusHeld = false
                    mediaFocusRequestToken = null
                    mediaFocusGeneration++
                }
                parkedRingtoneTokenToAbandon = if (ringtoneFocusTransientlyLost && !ringtoneFocusActive && ringtoneFocusOwner == null) {
                    val token = ringtoneFocusRequestToken
                    ringtoneFocusTransientlyLost = false
                    ringtoneFocusRequestToken = null
                    ringtoneFocusGeneration++
                    token
                } else {
                    null
                }
                parkedTonePreviewTokenToAbandon = if (tonePreviewFocusTransientlyLost && !tonePreviewFocusActive && tonePreviewFocusOwner == null) {
                    val token = tonePreviewFocusRequestToken
                    tonePreviewFocusTransientlyLost = false
                    tonePreviewFocusRequestToken = null
                    tonePreviewFocusGeneration++
                    token
                } else {
                    null
                }
                _mediaFocusState.value = MediaFocusState.GAINED
                needRequest = false
                currentState = MediaFocusState.GAINED
            } else if (wasWanted && mediaLostPermanently) {
                // External app took permanent focus or output became noisy while parcel audio
                // remained configured on; do not steal focus back or un-pause until the user
                // explicitly restarts/reconnects playback.
                mediaTokenToAbandon = null
                parkedRingtoneTokenToAbandon = null
                parkedTonePreviewTokenToAbandon = null
                needRequest = false
                _mediaFocusState.value = MediaFocusState.PAUSED
                currentState = MediaFocusState.PAUSED
            } else if (hasHigherThanMediaFocusLocked()) {
                mediaLostPermanently = false
                mediaTokenToAbandon = null
                parkedRingtoneTokenToAbandon = null
                parkedTonePreviewTokenToAbandon = null
                needRequest = false
                val state = higherThanMediaFocusStateLocked()
                _mediaFocusState.value = state
                currentState = state
            } else if (mediaFocusHeld) {
                mediaTokenToAbandon = null
                parkedRingtoneTokenToAbandon = null
                parkedTonePreviewTokenToAbandon = null
                needRequest = false
                currentState = _mediaFocusState.value
            } else {
                mediaLostPermanently = false
                mediaTokenToAbandon = null
                parkedRingtoneTokenToAbandon = null
                parkedTonePreviewTokenToAbandon = null
                needRequest = true
                currentState = _mediaFocusState.value
            }
        }

        if (parkedRingtoneTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonRingtoneFocus(parkedRingtoneTokenToAbandon) }
        }
        if (parkedTonePreviewTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonTonePreviewFocus(parkedTonePreviewTokenToAbandon) }
        }
        if (mediaTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonMediaFocus(mediaTokenToAbandon) }
        }
        return if (needRequest) {
            requestMediaFocusIfIdle()
        } else {
            currentState
        }
    }

    /**
     * Handle a noisy audio output disconnect (e.g. headphones unplugged or Bluetooth disconnected)
     * reported by [StreamPlayer]. Abandons held `AUDIOFOCUS_GAIN` and moves parcel media into
     * permanent pause state until the user explicitly resumes playback or media becomes unwanted.
     */
    fun onMediaAudioBecomingNoisy() {
        val mediaTokenToAbandon: Long?
        val parkedRingtoneTokenToAbandon: Long?
        val parkedTonePreviewTokenToAbandon: Long?
        synchronized(lock) {
            if (!mediaWanted) return
            mediaLostPermanently = true
            mediaTokenToAbandon = if (mediaFocusHeld) mediaFocusRequestToken else null
            mediaFocusHeld = false
            mediaFocusRequestToken = null
            mediaFocusGeneration++
            parkedRingtoneTokenToAbandon = if (ringtoneFocusTransientlyLost && !ringtoneFocusActive && ringtoneFocusOwner == null) {
                val token = ringtoneFocusRequestToken
                ringtoneFocusTransientlyLost = false
                ringtoneFocusRequestToken = null
                ringtoneFocusGeneration++
                token
            } else {
                null
            }
            parkedTonePreviewTokenToAbandon = if (tonePreviewFocusTransientlyLost && !tonePreviewFocusActive && tonePreviewFocusOwner == null) {
                val token = tonePreviewFocusRequestToken
                tonePreviewFocusTransientlyLost = false
                tonePreviewFocusRequestToken = null
                tonePreviewFocusGeneration++
                token
            } else {
                null
            }
            _mediaFocusState.value = MediaFocusState.PAUSED
        }
        if (parkedRingtoneTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonRingtoneFocus(parkedRingtoneTokenToAbandon) }
        }
        if (parkedTonePreviewTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonTonePreviewFocus(parkedTonePreviewTokenToAbandon) }
        }
        if (mediaTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonMediaFocus(mediaTokenToAbandon) }
        }
    }

    /**
     * Explicitly recover parcel media focus after an external `AUDIOFOCUS_LOSS` (e.g. user tapped
     * reconnect or Play Media). Still respects active voice, ringtone, and tone preview priority.
     */
    fun requestMediaFocusRecovery(): MediaFocusState {
        val shouldRequest: Boolean
        val currentState: MediaFocusState
        synchronized(lock) {
            mediaLostPermanently = false
            if (!mediaWanted) {
                shouldRequest = false
                currentState = _mediaFocusState.value
            } else if (hasHigherThanMediaFocusLocked()) {
                shouldRequest = false
                val state = higherThanMediaFocusStateLocked()
                _mediaFocusState.value = state
                currentState = state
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

    /** Abandon all held voice, ringtone, tone preview, UI chime, and media audio focus requests cleanly. Idempotent. */
    fun release() {
        val voiceTokenToAbandon: Long?
        val ringtoneTokenToAbandon: Long?
        val tonePreviewTokenToAbandon: Long?
        val uiChimeTokenToAbandon: Long?
        val mediaTokenToAbandon: Long?
        synchronized(lock) {
            voiceTokenToAbandon = if (voiceFocusActive || voiceFocusOwner != null) voiceFocusRequestToken else null
            ringtoneTokenToAbandon = if (ringtoneFocusActive || ringtoneFocusTransientlyLost || ringtoneFocusOwner != null) {
                ringtoneFocusRequestToken
            } else {
                null
            }
            tonePreviewTokenToAbandon = if (tonePreviewFocusActive || tonePreviewFocusTransientlyLost || tonePreviewFocusOwner != null) {
                tonePreviewFocusRequestToken
            } else {
                null
            }
            uiChimeTokenToAbandon = if (uiChimeExternalFocusHeld) uiChimeFocusRequestToken else null
            mediaTokenToAbandon = if (mediaFocusHeld) mediaFocusRequestToken else null
            voiceFocusOwner = null
            voiceFocusListener = null
            voiceFocusActive = false
            voiceFocusTransientlyLost = false
            voiceFocusRequestToken = null
            voiceFocusGeneration++
            ringtoneFocusOwner = null
            ringtoneFocusListener = null
            ringtoneFocusActive = false
            ringtoneFocusTransientlyLost = false
            ringtoneFocusRequestToken = null
            ringtoneFocusGeneration++
            tonePreviewFocusOwner = null
            tonePreviewFocusListener = null
            tonePreviewFocusActive = false
            tonePreviewFocusTransientlyLost = false
            tonePreviewFocusRequestToken = null
            tonePreviewFocusGeneration++
            uiChimeExternalFocusHeld = false
            uiChimeExternalLeaseCount = 0
            uiChimeCoMixLeaseCount = 0
            uiChimeFocusRequestToken = null
            uiChimeFocusGeneration++
            mediaWanted = false
            mediaFocusHeld = false
            mediaLostPermanently = false
            mediaFocusRequestToken = null
            mediaFocusGeneration++
            _mediaFocusState.value = MediaFocusState.GAINED
        }
        if (voiceTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonVoiceFocus(voiceTokenToAbandon) }
        }
        if (ringtoneTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonRingtoneFocus(ringtoneTokenToAbandon) }
        }
        if (tonePreviewTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonTonePreviewFocus(tonePreviewTokenToAbandon) }
        }
        if (uiChimeTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonUiChimeFocus(uiChimeTokenToAbandon) }
        }
        if (mediaTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonMediaFocus(mediaTokenToAbandon) }
        }
    }

    private fun requestMediaFocusIfIdle(): MediaFocusState {
        val gen: Long
        val uiChimeTokenToAbandon: Long?
        synchronized(lock) {
            if (!mediaWanted) return MediaFocusState.GAINED
            if (hasHigherThanMediaFocusLocked()) {
                val state = higherThanMediaFocusStateLocked()
                _mediaFocusState.value = state
                return state
            }
            if (mediaFocusHeld) return _mediaFocusState.value
            uiChimeTokenToAbandon = if (uiChimeExternalFocusHeld) uiChimeFocusRequestToken else null
            if (uiChimeExternalFocusHeld) {
                uiChimeExternalFocusHeld = false
                uiChimeExternalLeaseCount = 0
                uiChimeFocusRequestToken = null
                uiChimeFocusGeneration++
            }
            gen = ++mediaFocusGeneration
        }

        if (uiChimeTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonUiChimeFocus(uiChimeTokenToAbandon) }
        }

        val result = runCatching {
            bridge.requestMediaFocus(gen) { change -> onMediaFocusChange(gen, change) }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        var abandonBecauseSuperseded = false
        val state = synchronized(lock) {
            if (gen != mediaFocusGeneration) {
                abandonBecauseSuperseded = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                _mediaFocusState.value
            } else if (hasHigherThanMediaFocusLocked()) {
                abandonBecauseSuperseded = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                mediaFocusHeld = false
                mediaFocusRequestToken = null
                val state = higherThanMediaFocusStateLocked()
                _mediaFocusState.value = state
                state
            } else if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                mediaFocusHeld = true
                mediaFocusRequestToken = gen
                mediaLostPermanently = false
                _mediaFocusState.value = MediaFocusState.GAINED
                MediaFocusState.GAINED
            } else {
                mediaFocusHeld = false
                mediaFocusRequestToken = null
                _mediaFocusState.value = MediaFocusState.PAUSED
                MediaFocusState.PAUSED
            }
        }

        if (abandonBecauseSuperseded) {
            val _ = runCatching { bridge.abandonMediaFocus(gen) }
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
                    voiceFocusTransientlyLost = false
                    if (mediaWanted) {
                        mediaLostPermanently = true
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    voiceFocusTransientlyLost = true
                    if (mediaWanted) {
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                AudioManager.AUDIOFOCUS_GAIN,
                -> {
                    voiceFocusTransientlyLost = false
                    if (mediaWanted && !mediaLostPermanently) {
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
        var tokenToAbandon: Long? = null
        var shouldRestoreMedia = false
        val listener = synchronized(lock) {
            if (gen != ringtoneFocusGeneration || (!ringtoneFocusActive && !ringtoneFocusTransientlyLost)) return
            val isParked = !ringtoneFocusActive && ringtoneFocusTransientlyLost && ringtoneFocusOwner == null
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    ringtoneFocusActive = false
                    ringtoneFocusTransientlyLost = false
                    if (mediaWanted) {
                        mediaLostPermanently = true
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                    if (isParked) {
                        tokenToAbandon = ringtoneFocusRequestToken
                        ringtoneFocusListener = null
                        ringtoneFocusRequestToken = null
                        ringtoneFocusGeneration++
                    }
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    ringtoneFocusActive = false
                    ringtoneFocusTransientlyLost = true
                    if (mediaWanted) {
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                }

                AudioManager.AUDIOFOCUS_GAIN -> {
                    if (ringtoneFocusTransientlyLost) {
                        ringtoneFocusTransientlyLost = false
                        if (isParked) {
                            tokenToAbandon = ringtoneFocusRequestToken
                            ringtoneFocusListener = null
                            ringtoneFocusRequestToken = null
                            ringtoneFocusGeneration++
                            shouldRestoreMedia = mediaWanted && !mediaLostPermanently && !hasHigherThanMediaFocusLocked()
                        }
                    }
                }
            }
            ringtoneFocusListener
        }
        if (tokenToAbandon != null) {
            val _ = runCatching { bridge.abandonRingtoneFocus(tokenToAbandon) }
        }
        if (shouldRestoreMedia) {
            val _ = requestMediaFocusIfIdle()
        }
        listener?.invoke(focusChange)
    }

    private fun onTonePreviewFocusChange(
        gen: Long,
        focusChange: Int,
    ) {
        var tokenToAbandon: Long? = null
        var shouldRestoreMedia = false
        val listener = synchronized(lock) {
            if (gen != tonePreviewFocusGeneration || (!tonePreviewFocusActive && !tonePreviewFocusTransientlyLost)) return
            val isParked = !tonePreviewFocusActive && tonePreviewFocusTransientlyLost && tonePreviewFocusOwner == null
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    tonePreviewFocusActive = false
                    tonePreviewFocusTransientlyLost = false
                    if (mediaWanted) {
                        mediaLostPermanently = true
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                    if (isParked) {
                        tokenToAbandon = tonePreviewFocusRequestToken
                        tonePreviewFocusListener = null
                        tonePreviewFocusRequestToken = null
                        tonePreviewFocusGeneration++
                    }
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    tonePreviewFocusActive = false
                    tonePreviewFocusTransientlyLost = true
                    if (mediaWanted) {
                        _mediaFocusState.value = MediaFocusState.PAUSED
                    }
                }

                AudioManager.AUDIOFOCUS_GAIN -> {
                    if (tonePreviewFocusTransientlyLost) {
                        tonePreviewFocusTransientlyLost = false
                        if (isParked) {
                            tokenToAbandon = tonePreviewFocusRequestToken
                            tonePreviewFocusListener = null
                            tonePreviewFocusRequestToken = null
                            tonePreviewFocusGeneration++
                            shouldRestoreMedia = mediaWanted && !mediaLostPermanently && !hasHigherThanMediaFocusLocked()
                        }
                    }
                }
            }
            tonePreviewFocusListener
        }
        if (tokenToAbandon != null) {
            val _ = runCatching { bridge.abandonTonePreviewFocus(tokenToAbandon) }
        }
        if (shouldRestoreMedia) {
            val _ = requestMediaFocusIfIdle()
        }
        listener?.invoke(focusChange)
    }

    private fun onMediaFocusChange(
        gen: Long,
        focusChange: Int,
    ) {
        var mediaTokenToAbandon: Long? = null
        synchronized(lock) {
            if (gen != mediaFocusGeneration || hasHigherThanMediaFocusLocked()) return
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
                    mediaTokenToAbandon = mediaFocusRequestToken ?: gen
                    mediaFocusHeld = false
                    mediaFocusRequestToken = null
                    mediaLostPermanently = true
                    mediaFocusGeneration++
                    _mediaFocusState.value = MediaFocusState.PAUSED
                }
            }
        }
        if (mediaTokenToAbandon != null) {
            val _ = runCatching { bridge.abandonMediaFocus(mediaTokenToAbandon) }
        }
    }

    /** Single-use reference-counted lease token returned by [acquireUiChimeLease]. */
    class UiChimeFocusLease internal constructor(
        internal val generation: Long,
        internal val externalFocus: Boolean,
    ) {
        private val released = AtomicBoolean(false)

        internal fun markReleased(): Boolean = released.compareAndSet(false, true)
    }

    internal interface FocusBridge {
        fun requestVoiceFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int
        fun abandonVoiceFocus(token: Long)
        fun requestRingtoneFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        fun abandonRingtoneFocus(token: Long) = Unit
        fun requestTonePreviewFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        fun abandonTonePreviewFocus(token: Long) = Unit
        fun requestUiChimeFocus(token: Long): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        fun abandonUiChimeFocus(token: Long) = Unit
        fun requestMediaFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int
        fun abandonMediaFocus(token: Long)
    }

    private class AndroidFocusBridge(
        appContext: Context,
    ) : FocusBridge {
        private val audioManager: AudioManager? =
            appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        private val bridgeLock = Any()
        private val voiceRequests = LinkedHashMap<Long, AudioFocusRequest>()
        private val ringtoneRequests = LinkedHashMap<Long, AudioFocusRequest>()
        private val tonePreviewRequests = LinkedHashMap<Long, AudioFocusRequest>()
        private val uiChimeRequests = LinkedHashMap<Long, AudioFocusRequest>()
        private val mediaRequests = LinkedHashMap<Long, AudioFocusRequest>()

        private fun requestFocusForLane(
            requests: LinkedHashMap<Long, AudioFocusRequest>,
            token: Long,
            req: AudioFocusRequest,
        ): Int {
            val am = audioManager ?: return AudioManager.AUDIOFOCUS_REQUEST_FAILED
            val result = am.requestAudioFocus(req)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                synchronized(bridgeLock) {
                    val _ = requests.put(token, req)
                }
            }
            return result
        }

        private fun abandonFocusForLane(
            requests: LinkedHashMap<Long, AudioFocusRequest>,
            token: Long,
        ) {
            val req = synchronized(bridgeLock) {
                requests.remove(token)
            } ?: return
            val _ = audioManager?.abandonAudioFocusRequest(req)
        }

        override fun requestVoiceFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { change -> onFocusChange(change) }
                .build()
            return requestFocusForLane(voiceRequests, token, req)
        }

        override fun abandonVoiceFocus(token: Long) {
            abandonFocusForLane(voiceRequests, token)
        }

        override fun requestRingtoneFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { change -> onFocusChange(change) }
                .build()
            return requestFocusForLane(ringtoneRequests, token, req)
        }

        override fun abandonRingtoneFocus(token: Long) {
            abandonFocusForLane(ringtoneRequests, token)
        }

        override fun requestTonePreviewFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { change -> onFocusChange(change) }
                .build()
            return requestFocusForLane(tonePreviewRequests, token, req)
        }

        override fun abandonTonePreviewFocus(token: Long) {
            abandonFocusForLane(tonePreviewRequests, token)
        }

        override fun requestUiChimeFocus(token: Long): Int {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { /* transient UI chime */ }
                .build()
            return requestFocusForLane(uiChimeRequests, token, req)
        }

        override fun abandonUiChimeFocus(token: Long) {
            abandonFocusForLane(uiChimeRequests, token)
        }

        override fun requestMediaFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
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
            return requestFocusForLane(mediaRequests, token, req)
        }

        override fun abandonMediaFocus(token: Long) {
            abandonFocusForLane(mediaRequests, token)
        }
    }

    companion object {
        /** Volume multiplier applied to parcel streams while ducked for voice, ringtone, tone preview, or external transient ducking. */
        const val DUCK_VOLUME_MULTIPLIER: Float = 0.2f
    }
}
