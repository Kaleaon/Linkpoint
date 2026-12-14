package app.linkpoint.viewer.audio

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates system audio policy checks and reference-counted transient Android audio focus leases
 * (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`) for [LocalUiSounds].
 *
 * Keeps interface chimes decoupled from 3D spatial audio and WebRTC voice focus:
 * - Suppresses chimes when volume is muted/near-zero, the app is backgrounded, in-app voice is
 *   connecting/connected, Android is in call/communication/ringtone mode, ringer mode is
 *   silent/vibrate, or OS Do Not Disturb blocks alerts.
 * - Gates passive UI interaction cues on Android's system sound-effects preference
 *   (`Settings.System.SOUND_EFFECTS_ENABLED`) while allowing explicit user-initiated previews and
 *   viewer event chimes to respect ringer/DND/call/foreground policy independently.
 * - Never requests Android audio focus before every policy gate passes, so active WebRTC voice
 *   calls (`VoiceAudioFocusController`) never receive a ducking callback.
 * - Shares one transient focus request across overlapping foreground chimes and abandons focus once
 *   the final active chime finishes or when the app leaves the foreground.
 */
class UiAudioPolicyCoordinator internal constructor(
    private val bridge: SystemAudioBridge,
    private val isAppInForeground: () -> Boolean,
    private val isVoiceActive: () -> Boolean,
) {
    constructor(
        context: Context,
        isAppInForeground: () -> Boolean,
        isVoiceActive: () -> Boolean,
    ) : this(
        bridge = AndroidSystemAudioBridge(context.applicationContext),
        isAppInForeground = isAppInForeground,
        isVoiceActive = isVoiceActive,
    )

    private val lock = Any()
    private var activeLeaseCount: Int = 0
    private var focusHeld: Boolean = false
    private var focusGeneration: Long = 0L

    val isFocusHeld: Boolean
        get() = synchronized(lock) { focusHeld }

    val activeLeases: Int
        get() = synchronized(lock) { activeLeaseCount }

    /**
     * Evaluates in-app and Android OS policy gates for viewer event chimes ([effect]) without
     * acquiring audio focus. Viewer event chimes are gated by foreground, voice/call, ringer mode,
     * and OS Do Not Disturb state rather than the OS touch-sound preference.
     */
    fun canPlay(
        effect: UiSoundEffect,
        volume: Float,
        userInitiated: Boolean = false,
    ): Boolean {
        val _ = effect
        val _ = userInitiated
        return canPlayBase(volume)
    }

    /**
     * Evaluates in-app and Android OS policy gates for UI interaction cues (taps, toggles, slider
     * detents, drawer/layout cues). Passive cues additionally respect Android's system sound-effects
     * preference (`Settings.System.SOUND_EFFECTS_ENABLED`), whereas explicit [userInitiated]
     * previews bypass the touch-sound toggle while still honoring foreground, voice/call, ringer,
     * and DND state.
     */
    fun canPlayInteraction(
        volume: Float,
        userInitiated: Boolean = false,
    ): Boolean {
        if (!canPlayBase(volume)) return false
        if (!userInitiated) {
            val soundEffectsEnabled = runCatching { bridge.isSoundEffectsEnabled() }.getOrDefault(true)
            if (!soundEffectsEnabled) return false
        }
        return true
    }

    private fun canPlayBase(volume: Float): Boolean {
        if (volume <= MIN_VOLUME) return false
        if (!isAppInForeground()) return false
        if (isVoiceActive()) return false

        val audioMode = runCatching { bridge.getAudioMode() }.getOrDefault(AudioManager.MODE_NORMAL)
        if (audioMode != AudioManager.MODE_NORMAL) return false

        val ringerMode = runCatching { bridge.getRingerMode() }.getOrDefault(AudioManager.RINGER_MODE_NORMAL)
        if (ringerMode != AudioManager.RINGER_MODE_NORMAL) return false

        val interruptionFilter = runCatching { bridge.getCurrentInterruptionFilter() }
            .getOrDefault(NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
        if (
            interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            interruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        ) {
            return false
        }

        return true
    }

    /**
     * Re-validates all policy gates and acquires a reference-counted transient audio focus lease.
     *
     * Returns `null` if any policy gate fails or Android denies/delays the focus request.
     * Callers must always release a non-null [FocusLease] via [releaseFocusLease] in a `finally` block.
     */
    fun acquireFocusLease(
        effect: UiSoundEffect,
        volume: Float,
        userInitiated: Boolean = false,
    ): FocusLease? {
        if (!canPlay(effect, volume, userInitiated)) return null

        synchronized(lock) {
            if (!canPlay(effect, volume, userInitiated)) return null
            if (focusHeld) {
                activeLeaseCount++
                return FocusLease(focusGeneration)
            }
            val result = runCatching { bridge.requestTransientFocus() }
                .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                return null
            }
            focusHeld = true
            activeLeaseCount = 1
            return FocusLease(focusGeneration)
        }
    }

    /**
     * Releases a previously acquired [FocusLease]. Idempotent; abandons Android transient focus
     * only when the last active lease for the current focus generation completes.
     */
    fun releaseFocusLease(lease: FocusLease) {
        if (!lease.markReleased()) return
        val shouldAbandon = synchronized(lock) {
            if (lease.generation != focusGeneration || !focusHeld) {
                false
            } else {
                activeLeaseCount = (activeLeaseCount - 1).coerceAtLeast(0)
                if (activeLeaseCount == 0) {
                    focusHeld = false
                    true
                } else {
                    false
                }
            }
        }
        if (shouldAbandon) {
            val _ = runCatching { bridge.abandonTransientFocus() }
        }
    }

    /**
     * Immediately abandons any held transient focus when the app leaves the foreground, invalidates
     * cached OS audio policy state, and invalidates outstanding leases so late `finally` releases do
     * not double-abandon.
     */
    fun abandonFocusOnBackground() {
        val shouldAbandon = synchronized(lock) {
            val held = focusHeld
            focusHeld = false
            activeLeaseCount = 0
            focusGeneration++
            held
        }
        if (shouldAbandon) {
            val _ = runCatching { bridge.abandonTransientFocus() }
        }
        val _ = runCatching { bridge.invalidateCachedState() }
    }

    /** Single-use reference-counted lease token returned by [acquireFocusLease]. */
    class FocusLease internal constructor(
        internal val generation: Long,
    ) {
        private val released = AtomicBoolean(false)

        internal fun markReleased(): Boolean = released.compareAndSet(false, true)
    }

    internal interface SystemAudioBridge {
        fun getAudioMode(): Int
        fun getRingerMode(): Int
        fun getCurrentInterruptionFilter(): Int
        fun isSoundEffectsEnabled(): Boolean
        fun requestTransientFocus(): Int
        fun abandonTransientFocus()
        fun invalidateCachedState() = Unit
    }

    internal class AndroidSystemAudioBridge private constructor(
        private val audioManager: AudioManager?,
        private val audioModeProvider: () -> Int,
        private val ringerModeProvider: () -> Int,
        private val interruptionFilterProvider: () -> Int,
        private val soundEffectsEnabledProvider: () -> Boolean,
        private val clockMs: () -> Long,
        private val ttlMs: Long,
        private val refreshExecutor: Executor,
    ) : SystemAudioBridge {
        constructor(
            appContext: Context,
            clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
            ttlMs: Long = DEFAULT_STATE_CACHE_TTL_MS,
            refreshExecutor: Executor = Dispatchers.IO.asExecutor(),
        ) : this(
            audioManager = runCatching { appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull(),
            notificationManager = runCatching {
                appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            }.getOrNull(),
            appContext = appContext,
            clockMs = clockMs,
            ttlMs = ttlMs,
            refreshExecutor = refreshExecutor,
        )

        private constructor(
            audioManager: AudioManager?,
            notificationManager: NotificationManager?,
            appContext: Context,
            clockMs: () -> Long,
            ttlMs: Long,
            refreshExecutor: Executor,
        ) : this(
            audioManager = audioManager,
            audioModeProvider = {
                runCatching { audioManager?.mode ?: AudioManager.MODE_NORMAL }
                    .getOrDefault(AudioManager.MODE_NORMAL)
            },
            ringerModeProvider = {
                runCatching { audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL }
                    .getOrDefault(AudioManager.RINGER_MODE_NORMAL)
            },
            interruptionFilterProvider = {
                runCatching {
                    notificationManager?.currentInterruptionFilter
                        ?: NotificationManager.INTERRUPTION_FILTER_UNKNOWN
                }.getOrDefault(NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
            },
            soundEffectsEnabledProvider = {
                val resolver = appContext.contentResolver
                runCatching {
                    Settings.System.getInt(resolver, Settings.System.SOUND_EFFECTS_ENABLED, 1) != 0
                }.getOrDefault(true)
            },
            clockMs = clockMs,
            ttlMs = ttlMs,
            refreshExecutor = refreshExecutor,
        )

        internal constructor(
            audioModeProvider: () -> Int,
            ringerModeProvider: () -> Int,
            interruptionFilterProvider: () -> Int,
            soundEffectsEnabledProvider: () -> Boolean,
            clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
            ttlMs: Long = DEFAULT_STATE_CACHE_TTL_MS,
            refreshExecutor: Executor = Dispatchers.IO.asExecutor(),
        ) : this(
            audioManager = null,
            audioModeProvider = audioModeProvider,
            ringerModeProvider = ringerModeProvider,
            interruptionFilterProvider = interruptionFilterProvider,
            soundEffectsEnabledProvider = soundEffectsEnabledProvider,
            clockMs = clockMs,
            ttlMs = ttlMs,
            refreshExecutor = refreshExecutor,
        )

        private data class CachedAudioState(
            val audioMode: Int,
            val ringerMode: Int,
            val interruptionFilter: Int,
            val soundEffectsEnabled: Boolean,
            val fetchedAtMs: Long,
        )

        private val bridgeLock = Any()
        private var focusRequest: AudioFocusRequest? = null
        private val cachedState = AtomicReference<CachedAudioState?>(null)
        private val cacheGeneration = AtomicLong(0L)
        private val refreshInFlight = AtomicBoolean(false)

        override fun getAudioMode(): Int = getOrRefreshState().audioMode

        override fun getRingerMode(): Int = getOrRefreshState().ringerMode

        override fun getCurrentInterruptionFilter(): Int = getOrRefreshState().interruptionFilter

        override fun isSoundEffectsEnabled(): Boolean = getOrRefreshState().soundEffectsEnabled

        override fun invalidateCachedState() {
            val _ = cacheGeneration.incrementAndGet()
            cachedState.set(null)
        }

        private fun getOrRefreshState(): CachedAudioState {
            val now = clockMs()
            val current = cachedState.get()
            if (current != null) {
                if (now - current.fetchedAtMs >= ttlMs) {
                    triggerBackgroundRefresh()
                }
                return current
            }
            return refreshSynchronously()
        }

        private fun refreshSynchronously(): CachedAudioState {
            val generation = cacheGeneration.get()
            val snapshot = querySnapshot(clockMs())
            if (cacheGeneration.get() == generation) {
                cachedState.set(snapshot)
            }
            return snapshot
        }

        private fun triggerBackgroundRefresh() {
            if (!refreshInFlight.compareAndSet(false, true)) return
            val generation = cacheGeneration.get()
            try {
                refreshExecutor.execute {
                    try {
                        val snapshot = querySnapshot(clockMs())
                        if (cacheGeneration.get() == generation) {
                            cachedState.set(snapshot)
                        }
                    } finally {
                        refreshInFlight.set(false)
                    }
                }
            } catch (_: Exception) {
                refreshInFlight.set(false)
            }
        }

        private fun querySnapshot(fetchedAtMs: Long): CachedAudioState = CachedAudioState(
            audioMode = runCatching { audioModeProvider() }.getOrDefault(AudioManager.MODE_NORMAL),
            ringerMode = runCatching { ringerModeProvider() }.getOrDefault(AudioManager.RINGER_MODE_NORMAL),
            interruptionFilter = runCatching { interruptionFilterProvider() }
                .getOrDefault(NotificationManager.INTERRUPTION_FILTER_UNKNOWN),
            soundEffectsEnabled = runCatching { soundEffectsEnabledProvider() }.getOrDefault(true),
            fetchedAtMs = fetchedAtMs,
        )

        override fun requestTransientFocus(): Int {
            val am = audioManager ?: return AudioManager.AUDIOFOCUS_REQUEST_FAILED
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { /* transient UI chime */ }
                .build()
            val result = am.requestAudioFocus(req)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                synchronized(bridgeLock) {
                    focusRequest = req
                }
            }
            return result
        }

        override fun abandonTransientFocus() {
            val req = synchronized(bridgeLock) {
                val existing = focusRequest
                focusRequest = null
                existing
            } ?: return
            val _ = audioManager?.abandonAudioFocusRequest(req)
        }
    }

    companion object {
        const val MIN_VOLUME: Float = 0.001f
        const val DEFAULT_STATE_CACHE_TTL_MS: Long = 2_000L
    }
}
