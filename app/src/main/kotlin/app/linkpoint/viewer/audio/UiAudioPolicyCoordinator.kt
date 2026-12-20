package app.linkpoint.viewer.audio

import android.content.Context

/**
 * Coordinates system audio policy checks ([SystemAudioPolicyGate]) and reference-counted
 * foreground UI chime focus leases ([AppAudioFocusCoordinator]) for [LocalUiSounds].
 *
 * Keeps interface chimes decoupled from 3D spatial audio and prevents self-ducking parcel music:
 * - Suppresses chimes and interaction cues when volume is muted/near-zero, the app is
 *   backgrounded, in-app voice, incoming call ringing, mic capture, speech dictation, notification
 *   tone preview, or spoken readout focus is active or transiently lost, Android is in
 *   call/communication/ringtone mode, ringer mode is silent/vibrate, or OS Do Not Disturb blocks
 *   alerts.
 * - Gates passive UI interaction cues on Android's system sound-effects preference
 *   (`Settings.System.SOUND_EFFECTS_ENABLED`) while allowing explicit user-initiated previews and
 *   viewer event chimes to respect ringer/DND/call/foreground/focus policy independently.
 * - Routes focus leases through [AppAudioFocusCoordinator], which co-mixes with parcel media when
 *   `isMediaFocusHeld` is true (keeping parcel music at 100% volume) and requests external
 *   `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` only when parcel media is idle.
 */
class UiAudioPolicyCoordinator internal constructor(
    private val policyGate: SystemAudioPolicyGate,
    private val audioFocusCoordinator: AppAudioFocusCoordinator,
    private val isAppInForeground: () -> Boolean,
    private val isVoiceActive: () -> Boolean,
) {
    constructor(
        context: Context,
        isAppInForeground: () -> Boolean,
        isVoiceActive: () -> Boolean,
        policyGate: SystemAudioPolicyGate = SystemAudioPolicyGate(context),
        audioFocusCoordinator: AppAudioFocusCoordinator = AppAudioFocusCoordinator(context),
    ) : this(
        policyGate = policyGate,
        audioFocusCoordinator = audioFocusCoordinator,
        isAppInForeground = isAppInForeground,
        isVoiceActive = isVoiceActive,
    )

    val isFocusHeld: Boolean
        get() = audioFocusCoordinator.isUiChimeFocusHeld

    val activeLeases: Int
        get() = audioFocusCoordinator.activeUiChimeLeases

    /**
     * Evaluates in-app and Android OS policy gates for viewer event chimes ([effect]) without
     * acquiring audio focus. Viewer event chimes are gated by foreground, voice/call/ringtone,
     * ringer mode, and OS Do Not Disturb state rather than the OS touch-sound preference.
     */
    fun canPlay(
        effect: UiSoundEffect,
        volume: Float,
        userInitiated: Boolean = false,
    ): Boolean {
        val _ = effect
        val _ = userInitiated
        return canPlayBase(volume, respectSoundEffectsSetting = false)
    }

    /**
     * Evaluates in-app and Android OS policy gates for UI interaction cues (taps, toggles, slider
     * detents, drawer/layout cues). Passive cues additionally respect Android's system sound-effects
     * preference (`Settings.System.SOUND_EFFECTS_ENABLED`), whereas explicit [userInitiated]
     * previews bypass the touch-sound toggle while still honoring foreground,
     * voice/call/ringtone/tone-preview/spoken-readout focus, ringer, and DND state.
     */
    fun canPlayInteraction(
        volume: Float,
        userInitiated: Boolean = false,
    ): Boolean = canPlayBase(volume, respectSoundEffectsSetting = !userInitiated)

    private fun canPlayBase(
        volume: Float,
        respectSoundEffectsSetting: Boolean,
    ): Boolean {
        if (volume <= MIN_VOLUME) return false
        if (!isAppInForeground()) return false
        if (isVoiceActive()) return false
        if (audioFocusCoordinator.hasHigherThanMediaFocus) return false
        return policyGate.allowsUiChime(respectSoundEffectsSetting = respectSoundEffectsSetting)
    }

    /**
     * Re-validates all policy gates and acquires a reference-counted UI chime focus lease through
     * [AppAudioFocusCoordinator].
     *
     * Returns `null` if any policy gate fails or focus is denied/preempted.
     * Callers must always release a non-null [FocusLease] via [releaseFocusLease] in a `finally` block.
     */
    fun acquireFocusLease(
        effect: UiSoundEffect,
        volume: Float,
        userInitiated: Boolean = false,
    ): FocusLease? {
        if (!canPlay(effect, volume, userInitiated)) return null
        val lease = audioFocusCoordinator.acquireUiChimeLease() ?: return null
        return FocusLease(lease)
    }

    /**
     * Releases a previously acquired [FocusLease]. Idempotent; abandons Android transient focus
     * only when the last active external lease for the current focus generation completes.
     */
    fun releaseFocusLease(lease: FocusLease) {
        audioFocusCoordinator.releaseUiChimeLease(lease.delegate)
    }

    /**
     * Immediately abandons any held UI chime transient focus and invalidates outstanding leases
     * without invalidating cached OS audio policy state (for foreground call/ringtone preemption).
     */
    fun abandonFocus() {
        audioFocusCoordinator.abandonUiChimeFocus()
    }

    /**
     * Immediately abandons any held UI chime transient focus when the app leaves the foreground,
     * invalidates cached OS audio policy state, and invalidates outstanding leases so late
     * `finally` releases do not double-abandon.
     */
    fun abandonFocusOnBackground() {
        abandonFocus()
        policyGate.invalidateCachedState()
    }

    /** Single-use reference-counted lease token returned by [acquireFocusLease]. */
    class FocusLease internal constructor(
        internal val delegate: AppAudioFocusCoordinator.UiChimeFocusLease,
    )

    companion object {
        const val MIN_VOLUME: Float = 0.001f
        const val DEFAULT_STATE_CACHE_TTL_MS: Long = SystemAudioPolicyGate.DEFAULT_STATE_CACHE_TTL_MS
    }
}
