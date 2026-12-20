package app.linkpoint.viewer

import android.content.Context
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.ui.components.LocaleFormatters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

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
        locale: Locale = Locale.getDefault(),
    ): String = if (isActive) {
        LocaleFormatters.isolateLtr(maskedLabel, locale)
    } else {
        balance?.let { LocaleFormatters.formatLinden(it, locale = locale) }
            ?: LocaleFormatters.lindenFallback(locale)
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

    /**
     * Returns a redacted spoken announcement when Privacy Shield is active so sender names,
     * message bodies, object names, and dialog choices are never spoken aloud. Returns `null`
     * for channels that should be suppressed entirely under Privacy Shield (private IMs and
     * keyword alerts).
     */
    fun redactSpokenReadout(
        channel: app.linkpoint.viewer.audio.SpokenReadoutChannel,
        soundEffect: UiSoundEffect?,
        privacyShieldActive: Boolean,
        redactedLocalMessage: String = DEFAULT_REDACTED_SPOKEN_LOCAL_CHAT,
        redactedGroupMessage: String = DEFAULT_REDACTED_SPOKEN_GROUP_CHAT,
        redactedRadarMessage: String = DEFAULT_REDACTED_SPOKEN_RADAR_ALERT,
        redactedDialogMessage: String = DEFAULT_REDACTED_SPOKEN_SCRIPT_DIALOG,
    ): String? {
        if (!privacyShieldActive) return null
        if (soundEffect != null && shouldSuppressAlertSound(soundEffect, privacyShieldActive = true)) {
            return null
        }
        return when (channel) {
            app.linkpoint.viewer.audio.SpokenReadoutChannel.PRIVATE_IM -> null
            app.linkpoint.viewer.audio.SpokenReadoutChannel.LOCAL_CHAT -> redactedLocalMessage
            app.linkpoint.viewer.audio.SpokenReadoutChannel.GROUP_CHAT -> redactedGroupMessage
            app.linkpoint.viewer.audio.SpokenReadoutChannel.RADAR_ALERTS -> redactedRadarMessage
            app.linkpoint.viewer.audio.SpokenReadoutChannel.SCRIPT_DIALOGS -> redactedDialogMessage
        }
    }

    const val DEFAULT_REDACTED_SPOKEN_LOCAL_CHAT = "New local message"
    const val DEFAULT_REDACTED_SPOKEN_GROUP_CHAT = "New group message"
    const val DEFAULT_REDACTED_SPOKEN_RADAR_ALERT = "Radar presence alert"
    const val DEFAULT_REDACTED_SPOKEN_SCRIPT_DIALOG = "New script dialog"

    /** Outcome of tapping the top-bar active Privacy Shield pill. */
    enum class HeaderTapOutcome {
        NO_OP,
        DISABLED_MANUAL,
        SHOW_RECORDING_LOCKED_NOTICE,
    }

    /**
     * Resolves a tap on the top-bar active Privacy Shield pill.
     *
     * - When [state] is inactive, returns [HeaderTapOutcome.NO_OP].
     * - When [PrivacyShieldState.screenRecordingActive] is true, keeps protection active without
     *   mutating saved manual preferences and returns [HeaderTapOutcome.SHOW_RECORDING_LOCKED_NOTICE].
     * - Otherwise invokes [onDisableManual] and returns [HeaderTapOutcome.DISABLED_MANUAL].
     */
    fun handleHeaderPillTap(
        state: PrivacyShieldState,
        onDisableManual: () -> Unit,
    ): HeaderTapOutcome = when {
        !state.isActive -> HeaderTapOutcome.NO_OP

        state.screenRecordingActive -> HeaderTapOutcome.SHOW_RECORDING_LOCKED_NOTICE

        else -> {
            onDisableManual()
            HeaderTapOutcome.DISABLED_MANUAL
        }
    }
}

/**
 * Localized redacted spoken-readout notices for [PrivacyShieldPolicy.redactSpokenReadout] so pure
 * JVM unit tests remain deterministic while Android resolves all strings via
 * [LocalizedContextProvider]. English defaults match the policy's DEFAULT_REDACTED_SPOKEN_* seams.
 */
data class PrivacyShieldRedactedSpokenStrings(
    val localMessage: String = PrivacyShieldPolicy.DEFAULT_REDACTED_SPOKEN_LOCAL_CHAT,
    val groupMessage: String = PrivacyShieldPolicy.DEFAULT_REDACTED_SPOKEN_GROUP_CHAT,
    val radarMessage: String = PrivacyShieldPolicy.DEFAULT_REDACTED_SPOKEN_RADAR_ALERT,
    val dialogMessage: String = PrivacyShieldPolicy.DEFAULT_REDACTED_SPOKEN_SCRIPT_DIALOG,
) {
    companion object {
        fun fromContext(context: Context): PrivacyShieldRedactedSpokenStrings {
            val localized = LocalizedContextProvider.wrap(context)
            return PrivacyShieldRedactedSpokenStrings(
                localMessage = localized.getString(R.string.privacy_shield_redacted_spoken_local_chat),
                groupMessage = localized.getString(R.string.privacy_shield_redacted_spoken_group_chat),
                radarMessage = localized.getString(R.string.privacy_shield_redacted_spoken_radar_alert),
                dialogMessage = localized.getString(R.string.privacy_shield_redacted_spoken_script_dialog),
            )
        }
    }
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

    private val activeRecordingSourcesLock = Any()
    private val activeRecordingSources = mutableSetOf<Any>()
    private val defaultRecordingSourceToken = Any()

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
     * Updates automatic protection from Android 15+ `WindowManager.addScreenRecordingCallback` for
     * a specific activity/window [sourceToken]. Never mutates persisted preferences;
     * [PrivacyShieldState.screenRecordingActive] remains `true` while any registered token reports
     * active recording, and automatically returns to the user's prior
     * [PrivacyShieldState.manualEnabled] setting once the last active token stops recording.
     */
    fun onScreenRecordingStateChanged(
        sourceToken: Any,
        recordingVisible: Boolean,
    ) {
        var changed = false
        var updated = _state.value
        synchronized(activeRecordingSourcesLock) {
            if (recordingVisible) {
                activeRecordingSources += sourceToken
            } else {
                activeRecordingSources -= sourceToken
            }
            val anyRecordingVisible = activeRecordingSources.isNotEmpty()
            _state.update { current ->
                if (current.screenRecordingActive == anyRecordingVisible) {
                    changed = false
                    updated = current
                    return@update current
                }
                changed = true
                updated = current.copy(
                    screenRecordingActive = anyRecordingVisible,
                    screenshotNoticeVisible = if (anyRecordingVisible) false else current.screenshotNoticeVisible,
                )
                updated
            }
        }
        if (changed) {
            onStateChanged(updated)
        }
    }

    /**
     * Updates automatic protection from Android 15+ `WindowManager.addScreenRecordingCallback`
     * using a default source token for callers that do not pass a per-window token.
     */
    fun onScreenRecordingStateChanged(recordingVisible: Boolean) {
        onScreenRecordingStateChanged(defaultRecordingSourceToken, recordingVisible)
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
