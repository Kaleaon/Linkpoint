package app.linkpoint.viewer

import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.viewer.audio.UiSoundEffect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Centralized state for the unified Privacy Shield.
 *
 * - [manualEnabled] reflects the user's explicit toggle (persisted in `Prefs`).
 * - [screenRecordingActive] reflects the live Android 15+ `WindowManager.addScreenRecordingCallback`
 *   state and is never persisted to user preferences.
 * - [screenshotNoticeVisible] surfaces a non-blocking reminder banner when Android 14+
 *   `Activity.ScreenCaptureCallback` fires while Privacy Shield is inactive.
 * - [isActive] is the effective privacy state (`manualEnabled || screenRecordingActive`).
 */
data class PrivacyShieldState(
    val manualEnabled: Boolean = false,
    val screenRecordingActive: Boolean = false,
    val screenshotNoticeVisible: Boolean = false,
) {
    val isActive: Boolean
        get() = manualEnabled || screenRecordingActive

    /**
     * Effective visibility of projected 3D object hover text without mutating the user's saved
     * `showHoverText` preference.
     */
    fun effectiveShowHoverText(savedShowHoverText: Boolean): Boolean = savedShowHoverText && !isActive

    /**
     * Effective visibility of projected 3D avatar nameplates without mutating the user's saved
     * `showAvatarNameplates` preference, while strictly preserving RLVa `@shownames` precedence.
     */
    fun effectiveShowAvatarNameplates(
        savedShowAvatarNameplates: Boolean,
        rlvaAllowsNames: Boolean,
    ): Boolean = savedShowAvatarNameplates && rlvaAllowsNames && !isActive

    /**
     * Effective location/SLURL hiding state, strictly preserving RLVa `@showloc` restrictions even
     * when Privacy Shield is turned off.
     */
    fun effectiveHideLocation(rlvaHidesLocation: Boolean): Boolean = rlvaHidesLocation || isActive

    /**
     * Formats the resident's L$ balance for top chrome, Account Hub, and Metro app bar, masking the
     * exact figure while Privacy Shield is active.
     */
    fun formatBalance(
        balance: Int?,
        maskedLabel: String = MASKED_BALANCE_FALLBACK,
    ): String = if (isActive) {
        maskedLabel
    } else {
        balance?.let { "L$ $it" } ?: "L$ —"
    }

    companion object {
        const val MASKED_BALANCE_FALLBACK = "L$ ••••"
    }
}

/** Pure policy helpers for alert chime suppression and toast redaction under Privacy Shield. */
object PrivacyShieldPolicy {
    const val DEFAULT_REDACTED_NOTIFICATION_TITLE = "Private notification"
    const val DEFAULT_REDACTED_NOTIFICATION_BODY = "Hidden while Privacy Shield is active"
    const val DEFAULT_REDACTED_CHAT_SENDER = "Private chat"
    const val DEFAULT_REDACTED_CHAT_BODY = "Message hidden while Privacy Shield is active"

    /**
     * Returns `true` when [effect] should be suppressed while Privacy Shield is active.
     * Suppresses financial ([UiSoundEffect.PAYMENT]), private messaging
     * ([UiSoundEffect.IM_RECEIVED]), keyword alert ([UiSoundEffect.KEYWORD_ALERT]), and group
     * notice ([UiSoundEffect.GROUP_NOTICE]) chimes.
     */
    fun shouldSuppressAlertSound(
        effect: UiSoundEffect,
        privacyShieldActive: Boolean,
    ): Boolean = privacyShieldActive && (
        effect == UiSoundEffect.PAYMENT ||
            effect == UiSoundEffect.IM_RECEIVED ||
            effect == UiSoundEffect.KEYWORD_ALERT ||
            effect == UiSoundEffect.GROUP_NOTICE
        )

    /**
     * Returns a redacted copy of [record] for floating toast presentation so sender names,
     * sender identifiers, subjects, and message previews are not leaked on screen while Privacy
     * Shield is active.
     */
    fun redactNotificationToast(
        record: NotificationRecord,
        redactedTitle: String = DEFAULT_REDACTED_NOTIFICATION_TITLE,
        redactedBody: String = DEFAULT_REDACTED_NOTIFICATION_BODY,
    ): NotificationRecord = record.copy(
        title = redactedTitle,
        subtitle = "",
        body = redactedBody,
        senderName = null,
        senderId = null,
    )
}

/**
 * Stateful controller backing [ViewerHost.privacyShieldState].
 *
 * Persists only [PrivacyShieldState.manualEnabled] via [persistManualEnabled]; automatic screen
 * recording protection never overwrites saved user preferences.
 */
class PrivacyShieldController(
    initialManualEnabled: Boolean,
    private val persistManualEnabled: (Boolean) -> Unit,
    private val onStateChanged: (PrivacyShieldState) -> Unit = {},
) {
    private val _state = MutableStateFlow(
        PrivacyShieldState(manualEnabled = initialManualEnabled),
    )
    val state: StateFlow<PrivacyShieldState> = _state.asStateFlow()

    val isActive: Boolean
        get() = _state.value.isActive

    fun setManualEnabled(enabled: Boolean) {
        persistManualEnabled(enabled)
        var updated = _state.value
        _state.update { current ->
            updated = current.copy(
                manualEnabled = enabled,
                screenshotNoticeVisible = if (enabled) false else current.screenshotNoticeVisible,
            )
            updated
        }
        onStateChanged(updated)
    }

    fun toggleManualEnabled(): Boolean {
        val next = !_state.value.manualEnabled
        setManualEnabled(next)
        return next
    }

    /**
     * Updates automatic protection from Android 15+ `WindowManager.addScreenRecordingCallback`.
     * Never mutates persisted preferences; when [recordingVisible] becomes `false`, the effective
     * state automatically returns to the user's prior [PrivacyShieldState.manualEnabled] setting.
     */
    fun onScreenRecordingStateChanged(recordingVisible: Boolean) {
        var changed = false
        var updated = _state.value
        _state.update { current ->
            if (current.screenRecordingActive == recordingVisible) {
                changed = false
                updated = current
                return@update current
            }
            changed = true
            updated = current.copy(
                screenRecordingActive = recordingVisible,
                screenshotNoticeVisible = if (recordingVisible) false else current.screenshotNoticeVisible,
            )
            updated
        }
        if (changed) {
            onStateChanged(updated)
        }
    }

    /**
     * Invoked when Android 14+ `Activity.ScreenCaptureCallback` detects a screenshot.
     * Shows a non-blocking privacy banner only when Privacy Shield is currently inactive.
     */
    fun onScreenCaptured() {
        _state.update { current ->
            if (current.isActive || current.screenshotNoticeVisible) {
                current
            } else {
                current.copy(screenshotNoticeVisible = true)
            }
        }
    }

    fun dismissScreenshotNotice() {
        _state.update { current ->
            if (!current.screenshotNoticeVisible) current else current.copy(screenshotNoticeVisible = false)
        }
    }

    /** Syncs persisted manual preference after a settings backup restore or reset. */
    fun syncFromPersistedManualEnabled(manualEnabled: Boolean) {
        var changed = false
        var updated = _state.value
        _state.update { current ->
            if (current.manualEnabled == manualEnabled) {
                changed = false
                updated = current
                return@update current
            }
            changed = true
            updated = current.copy(
                manualEnabled = manualEnabled,
                screenshotNoticeVisible = if (manualEnabled) false else current.screenshotNoticeVisible,
            )
            updated
        }
        if (changed) {
            onStateChanged(updated)
        }
    }

    /** Clears transient UI banners on session disconnect/logout/account switch. */
    fun resetTransientNotices() {
        dismissScreenshotNotice()
    }
}
