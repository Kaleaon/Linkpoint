package app.linkpoint.viewer.ui.components

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.viewer.R
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalFocusRingShape
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.SyncDialogWindowSystemBars
import app.linkpoint.viewer.theme.linkpointFocusRingIndicator
import java.text.DecimalFormatSymbols
import java.util.Locale
import java.util.UUID
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * Supported domain value units for [ThemedLabeledSlider] so TalkBack announces real-world values
 * (`75%`, `15°`, `256 MB`, `64.0 mm`, `4.0 m`, `1.00x`) instead of raw normalized floats.
 */
enum class SliderValueUnit {
    PERCENT,
    DEGREES,
    MEGABYTES,
    MILLIMETERS,
    METERS,
    MULTIPLIER,
    INTEGER,
}

/**
 * Numeric input parsing mode for [ThemedLabeledSlider]'s optional inline value entry field.
 */
enum class SliderNumericInputMode {
    /** 0..100 integer mapped linearly to `0f..1f` normalized slider value. */
    INTEGER_0_TO_100,

    /** Signed meters in `-2.0..+2.0` mapped linearly to `0f..1f` normalized slider value (`PARAM_ID_HOVER`). */
    SIGNED_METERS_2M,
}

/**
 * Configuration enabling inline numeric entry on [ThemedLabeledSlider].
 */
data class SliderNumericInputConfig(
    val mode: SliderNumericInputMode = SliderNumericInputMode.INTEGER_0_TO_100,
    val worldInput: WorldInputController? = null,
    val onNumericCommit: (Float) -> Unit,
)

/**
 * Contrast-verified container, icon, and border colors for [MasterAudioMuteButton].
 */
data class MasterAudioMuteColors(
    val containerColor: Color,
    val effectiveBackground: Color,
    val iconTint: Color,
    val borderColor: Color,
)

/**
 * Contrast-verified foreground, icon, and border colors for a teleport milestone card.
 */
data class MilestoneAccessibleColors(
    val effectiveBackground: Color,
    val itemBackground: Color,
    val borderColor: Color,
    val iconTint: Color,
    val textTint: Color,
)

/**
 * Semantic tone for non-color status badges ([ThemedStatusBadge]).
 */
enum class StatusBadgeTone {
    NEUTRAL,
    PRIMARY,
    POSITIVE,
    WARNING,
    ERROR,
}

/**
 * Contrast-verified colors (`>= 4.5:1` text, `>= 3.0:1` icon and border) for [ThemedStatusBadge].
 */
data class StatusBadgeColors(
    val effectiveBackground: Color,
    val containerColor: Color,
    val borderColor: Color,
    val iconTint: Color,
    val textTint: Color,
)

/**
 * Visual button variant for [ThemedEntityActionButton].
 */
enum class EntityActionButtonStyle {
    FILLED,
    TONAL,
    OUTLINED,
    TEXT,
}

/**
 * Pure, JVM-testable formatting, semantics, live-region coalescing, and contrast helpers for
 * Linkpoint's accessible form controls and dynamic status surfaces.
 */
object AccessibleControlsDefaults {
    val MIN_CONTROL_ROW_HEIGHT: Dp = 48.dp
    const val CHAT_ANNOUNCE_THROTTLE_MS: Long = 1_500L

    fun formatPercent(normalizedValue: Float): String = "${(normalizedValue * 100f).roundToInt()}%"

    fun formatDegrees(degrees: Float): String = "${degrees.roundToInt()}°"

    fun formatMegabytes(megabytes: Float): String = "${megabytes.roundToInt()} MB"

    fun formatMillimeters(millimeters: Float): String = LocaleFormatters.formatMillimeters(millimeters)

    fun formatMeters(meters: Float): String = LocaleFormatters.formatMeters(meters)

    fun formatSignedMeters(meters: Float): String = LocaleFormatters.formatSignedMeters(meters)

    fun formatMultiplier(multiplier: Float): String = LocaleFormatters.formatMultiplier(multiplier)

    fun formatInteger(value: Float): String = "${value.roundToInt()}"

    fun formatSliderValue(value: Float, unit: SliderValueUnit): String = when (unit) {
        SliderValueUnit.PERCENT -> formatPercent(value)
        SliderValueUnit.DEGREES -> formatDegrees(value)
        SliderValueUnit.MEGABYTES -> formatMegabytes(value)
        SliderValueUnit.MILLIMETERS -> formatMillimeters(value)
        SliderValueUnit.METERS -> formatMeters(value)
        SliderValueUnit.MULTIPLIER -> formatMultiplier(value)
        SliderValueUnit.INTEGER -> formatInteger(value)
    }

    /** Format a normalized `0f..1f` value as an editable inline numeric string for [mode]. */
    fun formatSliderNumericInput(
        normalizedValue: Float,
        mode: SliderNumericInputMode,
        locale: Locale = Locale.getDefault(),
    ): String = when (mode) {
        SliderNumericInputMode.INTEGER_0_TO_100 -> "${(normalizedValue.coerceIn(0f, 1f) * 100f).roundToInt()}"

        SliderNumericInputMode.SIGNED_METERS_2M -> {
            val meters = (-2.0f + normalizedValue.coerceIn(0f, 1f) * 4.0f).let {
                if (kotlin.math.abs(it) < 0.016f) 0f else it
            }
            LocaleFormatters.formatDecimal(meters, decimals = 2, locale = locale)
        }
    }

    /**
     * Filter inline numeric text entry for [mode] while preserving localized digits, signs, and
     * decimal separators. Directional marks are stripped before enforcing the length cap so pasted
     * RTL numbers do not truncate early.
     */
    fun filterSliderNumericInput(
        raw: String,
        mode: SliderNumericInputMode,
        locale: Locale = Locale.getDefault(),
    ): String {
        val maxLen = if (mode == SliderNumericInputMode.SIGNED_METERS_2M) 7 else 5
        val symbols = DecimalFormatSymbols.getInstance(locale)
        val localeMinusSign = symbols.minusSign
        val localeDecimalSeparator = symbols.decimalSeparator
        return raw
            .filterNot(LocaleFormatters::isDirectionalMark)
            .filter { ch ->
                ch.isDigit() ||
                    ch == '-' ||
                    ch == '\u2212' ||
                    ch == localeMinusSign ||
                    (
                        mode == SliderNumericInputMode.SIGNED_METERS_2M &&
                            (
                                ch == '+' ||
                                    ch == '.' ||
                                    ch == ',' ||
                                    ch == '\u066B' ||
                                    ch == localeDecimalSeparator
                                )
                        )
            }
            .take(maxLen)
    }

    /**
     * Parse and clamp a user-entered string for [mode] into a normalized `0f..1f` float.
     * Returns `null` when [raw] is blank or cannot be parsed as a finite number.
     */
    fun parseSliderNumericInput(
        raw: String,
        mode: SliderNumericInputMode,
        locale: Locale = Locale.getDefault(),
    ): Float? {
        val parsed = LocaleFormatters.parseDecimalFloat(raw, locale) ?: return null
        return when (mode) {
            SliderNumericInputMode.INTEGER_0_TO_100 -> parsed.roundToInt().coerceIn(0, 100) / 100f
            SliderNumericInputMode.SIGNED_METERS_2M -> ((parsed.coerceIn(-2.0f, 2.0f) + 2.0f) / 4.0f).coerceIn(0f, 1f)
        }
    }

    fun buildSliderSemantics(
        label: String,
        formattedState: String,
    ): SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = label
        stateDescription = formattedState
    }

    fun buildPoliteStatusSemantics(
        announcement: String? = null,
    ): SemanticsPropertyReceiver.() -> Unit = {
        liveRegion = LiveRegionMode.Polite
        if (!announcement.isNullOrBlank()) {
            contentDescription = announcement
        }
    }

    fun buildAssertiveAlertSemantics(
        announcement: String? = null,
    ): SemanticsPropertyReceiver.() -> Unit = {
        liveRegion = LiveRegionMode.Assertive
        if (!announcement.isNullOrBlank()) {
            contentDescription = announcement
        }
    }

    /**
     * Exposes explicit button role, field [label] + [selectedValue], and expanded/collapsed
     * `stateDescription` for [ThemedDropdownSelector] (WCAG 2.2 SC 4.1.2, Technique G10).
     */
    fun buildDropdownSelectorSemantics(
        label: String,
        selectedValue: String,
        expanded: Boolean,
        expandedStateLabel: String = "Expanded",
        collapsedStateLabel: String = "Collapsed",
    ): SemanticsPropertyReceiver.() -> Unit = {
        role = Role.Button
        val cleanLabel = label.trim()
        val cleanValue = selectedValue.trim()
        contentDescription = when {
            cleanLabel.isNotEmpty() && cleanValue.isNotEmpty() -> "$cleanLabel: $cleanValue"
            cleanLabel.isNotEmpty() -> cleanLabel
            else -> cleanValue
        }
        stateDescription = if (expanded) expandedStateLabel else collapsedStateLabel
    }

    /**
     * Exposes overlay pane announcement and focus traversal grouping (`paneTitle` +
     * `isTraversalGroup = true`) for modal drawers and sheets (WCAG 2.2 SC 2.4.3, 4.1.2).
     */
    fun buildOverlayPaneSemantics(
        title: String,
    ): SemanticsPropertyReceiver.() -> Unit = {
        paneTitle = title
        isTraversalGroup = true
    }

    /**
     * Exposes programmatic TalkBack heading semantics (`SemanticsProperties.Heading`) without
     * clearing descendant semantics (WCAG 2.2 SC 1.3.1, SC 2.4.6, Technique G130).
     */
    fun buildHeadingSemantics(): SemanticsPropertyReceiver.() -> Unit = {
        heading()
    }

    /**
     * Exposes Android Autofill [ContentType] metadata (WCAG 2.2 SC 1.3.5 Identify Input Purpose).
     */
    fun buildAutofillSemantics(
        type: ContentType,
    ): SemanticsPropertyReceiver.() -> Unit = {
        contentType = type
    }

    /**
     * Exposes TalkBack field-level validation error state via `SemanticsProperties.Error`
     * (WCAG 2.2 SC 3.3.1 Error Identification, Technique ARIA21).
     */
    fun buildFieldErrorSemantics(
        errorMessage: String?,
    ): SemanticsPropertyReceiver.() -> Unit = {
        if (!errorMessage.isNullOrBlank()) {
            error(errorMessage)
        }
    }

    /**
     * Exposes a persistent TalkBack accessible name via `SemanticsProperties.ContentDescription`
     * when [accessibilityLabel] is non-blank (WCAG 2.2 SC 4.1.2 Name, Role, Value, Technique
     * G10 / G135, avoiding failures F68 and F111).
     */
    fun buildFieldLabelSemantics(
        accessibilityLabel: String?,
    ): SemanticsPropertyReceiver.() -> Unit = {
        if (!accessibilityLabel.isNullOrBlank()) {
            contentDescription = accessibilityLabel
        }
    }

    fun buildDeterminateProgressSemantics(
        percent: Int,
        description: String = "Teleport progress",
    ): SemanticsPropertyReceiver.() -> Unit = {
        val fraction = (percent.coerceIn(0, 100) / 100f).coerceIn(0f, 1f)
        contentDescription = description
        progressBarRangeInfo = ProgressBarRangeInfo(current = fraction, range = 0f..1f)
    }

    fun buildMilestoneSemantics(
        label: String,
        state: String,
    ): SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = "Milestone $label"
        stateDescription = state
    }

    /**
     * Formats an entity-qualified accessible name that ALWAYS begins with the exact visible
     * [action] label so Android Voice Access matches visible text (WCAG 2.2 SC 2.5.3 Label in Name,
     * G208) while TalkBack and Switch Access distinguish repeated row actions (SC 2.4.6, G131).
     */
    fun formatEntityActionLabel(
        action: String,
        entity: String?,
        fallbackEntity: String = "",
    ): String {
        val cleanAction = action.trim()
        val rawEntity = entity?.trim().orEmpty()
        val resolvedEntity = if (rawEntity.isNotEmpty() && rawEntity != "—") {
            rawEntity
        } else {
            fallbackEntity.trim()
        }
        if (resolvedEntity.isEmpty()) return cleanAction
        if (cleanAction.isEmpty()) return resolvedEntity
        return if (cleanAction.endsWith(resolvedEntity, ignoreCase = true)) {
            cleanAction
        } else {
            "$cleanAction, $resolvedEntity"
        }
    }

    /**
     * Builds programmatic name and state semantics (`contentDescription` + `stateDescription`)
     * for non-color status indicators (WCAG 2.2 SC 4.1.2, G135).
     */
    fun buildStatusSemantics(
        label: String,
        state: String,
    ): SemanticsPropertyReceiver.() -> Unit = {
        val cleanLabel = label.trim()
        if (cleanLabel.isNotEmpty()) {
            contentDescription = cleanLabel
        }
        stateDescription = state.trim()
    }

    /**
     * Computes contrast-safe colors (`>= 4.5:1` text, `>= 3.0:1` icon and border) for
     * [ThemedStatusBadge] across all palettes and layout packs (WCAG 2.2 G207).
     */
    fun resolveStatusBadgeColors(
        tone: StatusBadgeTone,
        surface: Color,
        surfaceVariant: Color,
        onSurface: Color,
        onSurfaceVariant: Color,
        primary: Color,
        error: Color,
        ok: Color,
        warn: Color,
        outlineVariant: Color,
    ): StatusBadgeColors {
        val accent = when (tone) {
            StatusBadgeTone.NEUTRAL -> onSurfaceVariant
            StatusBadgeTone.PRIMARY -> primary
            StatusBadgeTone.POSITIVE -> ok
            StatusBadgeTone.WARNING -> warn
            StatusBadgeTone.ERROR -> error
        }
        val blendFraction = if (tone == StatusBadgeTone.NEUTRAL) 0.35f else 0.16f
        val tintSource = if (tone == StatusBadgeTone.NEUTRAL) surfaceVariant else accent
        val containerColor = tintSource.copy(alpha = blendFraction)
        val effectiveBg = ColorContrast.blend(surface, tintSource, blendFraction)
        val rawBorder = if (tone == StatusBadgeTone.NEUTRAL) outlineVariant else accent
        val rawText = if (tone == StatusBadgeTone.NEUTRAL) onSurface else accent

        val safeBorder = ColorContrast.ensureMinContrastAgainstBoth(
            fg = rawBorder,
            bg1 = surface,
            bg2 = effectiveBg,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
        val safeIcon = ColorContrast.ensureMinContrast(
            fg = accent,
            bg = effectiveBg,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
        val safeText = ColorContrast.ensureMinContrast(
            fg = rawText,
            bg = effectiveBg,
            minRatio = ColorContrast.WCAG_AA_TEXT,
        )

        return StatusBadgeColors(
            effectiveBackground = effectiveBg,
            containerColor = containerColor,
            borderColor = safeBorder,
            iconTint = safeIcon,
            textTint = safeText,
        )
    }

    /**
     * Resolves `"Completed"`, `"In progress"`, `"Pending"`, or `"Failed"` for each teleport stage.
     */
    fun resolveTeleportMilestoneState(
        milestoneIndex: Int,
        milestoneThresholds: List<Int>,
        percent: Int,
        isFailed: Boolean,
    ): String {
        if (milestoneThresholds.isEmpty() || milestoneIndex !in milestoneThresholds.indices) {
            return if (isFailed) "Failed" else "Pending"
        }
        val clamped = percent.coerceIn(0, 100)
        val threshold = milestoneThresholds[milestoneIndex]
        val nextThreshold = milestoneThresholds.getOrNull(milestoneIndex + 1)

        if (!isFailed && clamped >= 100) {
            return "Completed"
        }

        // Determine which milestone is currently active: the highest threshold reached, or 0 while initiating (< first threshold).
        val highestReachedIndex = milestoneThresholds.indexOfLast { clamped >= it }
        val activeIndex = if (highestReachedIndex >= 0) highestReachedIndex else 0

        return when {
            milestoneIndex < activeIndex -> "Completed"

            milestoneIndex == activeIndex -> when {
                isFailed -> "Failed"
                nextThreshold != null && clamped >= nextThreshold -> "Completed"
                clamped >= threshold || milestoneIndex == 0 -> "In progress"
                else -> "Pending"
            }

            else -> "Pending"
        }
    }

    /**
     * Computes contrast-safe colors (`>= 4.5:1` text, `>= 3.0:1` border and icon) for a teleport
     * milestone tile against the modal surface across all 41 palettes × 8 layout packs.
     */
    fun resolveTeleportMilestoneColors(
        reached: Boolean,
        isFailed: Boolean,
        surface: Color,
        surfaceVariant: Color,
        onSurface: Color,
        onSurfaceVariant: Color,
        primary: Color,
        error: Color,
        outlineVariant: Color,
    ): MilestoneAccessibleColors {
        val itemBg = if (reached) surfaceVariant.copy(alpha = 0.5f) else Color.Transparent
        val effectiveBg = if (reached) {
            ColorContrast.blend(surface, surfaceVariant, 0.5f)
        } else {
            surface.copy(alpha = 1f)
        }
        val rawAccent = if (isFailed) error else primary
        val rawBorder = if (reached) rawAccent else outlineVariant
        val rawIcon = if (reached) rawAccent else onSurfaceVariant
        val rawText = if (reached) onSurface else onSurfaceVariant

        val safeBorder = ColorContrast.ensureMinContrastAgainstBoth(
            fg = rawBorder,
            bg1 = surface,
            bg2 = effectiveBg,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
        val safeIcon = ColorContrast.ensureMinContrast(
            fg = rawIcon,
            bg = effectiveBg,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
        val safeText = ColorContrast.ensureMinContrast(
            fg = rawText,
            bg = effectiveBg,
            minRatio = ColorContrast.WCAG_AA_TEXT,
        )

        return MilestoneAccessibleColors(
            effectiveBackground = effectiveBg,
            itemBackground = itemBg,
            borderColor = safeBorder,
            iconTint = safeIcon,
            textTint = safeText,
        )
    }

    /**
     * Non-color authorship prefix (`"You"` vs `"Incoming"`) so sender identity is never conveyed
     * by color alone (WCAG 1.4.1 / 1.3.1).
     */
    fun chatAuthorshipPrefix(entry: ChatEntry): String = if (entry.outgoing) "You" else "Incoming"

    const val MASTER_AUDIO_MUTE_LABEL: String = "Mute world audio"

    fun masterAudioMuteStateDescription(muted: Boolean): String = if (muted) "Muted" else "Unmuted"

    fun buildMasterAudioMuteSemantics(muted: Boolean): SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = MASTER_AUDIO_MUTE_LABEL
        stateDescription = masterAudioMuteStateDescription(muted)
        role = Role.Switch
    }

    /**
     * Resolves contrast-safe container, icon, and border colors for [MasterAudioMuteButton]
     * across all Linkpoint palettes and layout packs with zero hardcoded colors.
     */
    fun resolveMasterAudioMuteColors(
        muted: Boolean,
        surface: Color,
        surfaceContainer: Color,
        primary: Color,
        primaryContainer: Color,
        onPrimaryContainer: Color,
        onSurfaceVariant: Color,
        error: Color,
        outlineVariant: Color,
        tonalFloating: Boolean = false,
    ): MasterAudioMuteColors {
        val rawContainer = when {
            !muted && tonalFloating -> ColorContrast.blend(surface, primaryContainer, 0.25f).copy(alpha = 0.88f)
            !muted -> primaryContainer.copy(alpha = 0.25f)
            tonalFloating -> surface.copy(alpha = 0.82f)
            else -> surfaceContainer
        }
        val effectiveBg = if (rawContainer.alpha < 0.999f) {
            ColorContrast.blend(surface, rawContainer.copy(alpha = 1f), rawContainer.alpha)
        } else {
            rawContainer
        }
        val rawIcon = if (muted) error else primary
        val rawBorder = if (muted) outlineVariant else primary

        val safeIcon = ColorContrast.ensureMinContrast(
            fg = rawIcon,
            bg = effectiveBg,
            minRatio = ColorContrast.WCAG_AA_TEXT,
        )
        val safeBorder = ColorContrast.ensureMinContrastAgainstBoth(
            fg = rawBorder,
            bg1 = surface,
            bg2 = effectiveBg,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
        return MasterAudioMuteColors(
            containerColor = rawContainer,
            effectiveBackground = effectiveBg,
            iconTint = safeIcon,
            borderColor = safeBorder,
        )
    }

    fun formatChatSenderHeader(fromName: String, outgoing: Boolean): String {
        val prefix = if (outgoing) "You" else "Incoming"
        val sender = fromName.trim()
        return if (sender.isEmpty() || sender.equals(prefix, ignoreCase = true)) {
            prefix
        } else {
            "$prefix · $sender"
        }
    }

    fun formatChatSenderHeader(entry: ChatEntry): String = formatChatSenderHeader(fromName = entry.fromName, outgoing = entry.outgoing)

    fun formatChatBodyText(entry: ChatEntry): String = when {
        entry.kind == ChatKind.LOCAL && entry.chatType == 0 -> "(whispers) ${entry.text}"
        entry.kind == ChatKind.LOCAL && entry.chatType == 2 -> "(shouts) ${entry.text}"
        else -> entry.text
    }

    /**
     * Full single-stop spoken description for a 3-part chat message row (`authorship + sender`,
     * `timestamp`, `message body`).
     */
    fun formatChatRowAnnouncement(entry: ChatEntry, formattedTime: String): String {
        val header = formatChatSenderHeader(entry)
        val body = formatChatBodyText(entry)
        return "$header, $formattedTime: $body"
    }

    /**
     * Formats one or more newly arrived chat/IM entries coalesced within a single throttle window.
     */
    fun formatCoalescedChatAnnouncement(entries: List<ChatEntry>): String {
        if (entries.isEmpty()) return ""
        val latest = entries.last()
        val latestBody = formatChatBodyText(latest)
        val sender = latest.fromName.ifBlank { "Unknown" }
        if (entries.size == 1) {
            return when (latest.kind) {
                ChatKind.IM -> "Incoming message from $sender: $latestBody"
                ChatKind.SYSTEM -> "System notice: $latestBody"
                ChatKind.LOCAL, ChatKind.OBJECT_IM -> "Incoming from $sender: $latestBody"
            }
        }
        return "${entries.size} new messages. Latest from $sender: $latestBody"
    }

    /**
     * Formats one or more newly arrived [GroupChatEntry] messages coalesced within a single
     * throttle window (WCAG 2.2 SC 4.1.3 / Technique ARIA23).
     */
    fun formatCoalescedGroupChatAnnouncement(
        entries: List<GroupChatEntry>,
        groupNames: Map<UUID, String> = emptyMap(),
    ): String {
        if (entries.isEmpty()) return ""
        val latest = entries.last()
        val sender = latest.fromName.ifBlank { "Unknown" }
        val groupLabel = groupNames[latest.groupId]?.takeIf { it.isNotBlank() }
        if (entries.size == 1) {
            return if (groupLabel != null) {
                "Incoming in $groupLabel from $sender: ${latest.text}"
            } else {
                "Incoming group message from $sender: ${latest.text}"
            }
        }
        return if (groupLabel != null) {
            "${entries.size} new group messages. Latest in $groupLabel from $sender: ${latest.text}"
        } else {
            "${entries.size} new group messages. Latest from $sender: ${latest.text}"
        }
    }

    /**
     * Pure reduced-motion gate combining Android's [Settings.Global.ANIMATOR_DURATION_SCALE]
     * with the in-app `"Reduce motion"` preference (WCAG 2.2 SC 2.2.2 / SC 2.3.3).
     */
    fun isReducedMotionActive(
        animatorDurationScale: Float,
        inAppReduceMotion: Boolean = false,
    ): Boolean = inAppReduceMotion || animatorDurationScale <= 0f

    /**
     * Pure gate for decorative animations combining a caller's animation request,
     * the active reduced-motion preference (WCAG 2.2 SC 2.2.2 / SC 2.3.3), and the
     * live power/device-tier decorative motion policy (`LocalDecorativeMotionAllowed`).
     */
    fun shouldRunDecorativeAnimation(
        requested: Boolean,
        reducedMotion: Boolean,
        decorativeMotionAllowed: Boolean = true,
    ): Boolean = requested && !reducedMotion && decorativeMotionAllowed

    fun readSystemAnimatorDurationScale(context: Context): Float = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
    }.getOrDefault(1f)
}

/**
 * In-app `"Reduce motion"` preference propagated from [app.linkpoint.viewer.ViewerHost.reduceMotionEnabled].
 */
val LocalReduceMotionPreference = staticCompositionLocalOf { false }

/**
 * Live reduced-motion state backed by a [ContentObserver] on
 * [Settings.Global.ANIMATOR_DURATION_SCALE] plus the in-app [LocalReduceMotionPreference].
 * Responds immediately to system Remove Animations changes without restarting the activity.
 */
@Composable
fun rememberReducedMotionEnabled(): Boolean {
    val inAppReduceMotion = LocalReduceMotionPreference.current
    val context = LocalContext.current
    var animatorScale by remember(context) {
        mutableFloatStateOf(AccessibleControlsDefaults.readSystemAnimatorDurationScale(context))
    }

    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                animatorScale = AccessibleControlsDefaults.readSystemAnimatorDurationScale(context)
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val registered = uri != null && runCatching {
            resolver.registerContentObserver(uri, false, observer)
        }.isSuccess
        // Sync once after registering in case the setting changed between remember and effect.
        animatorScale = AccessibleControlsDefaults.readSystemAnimatorDurationScale(context)
        onDispose {
            if (registered) {
                val _ = runCatching { resolver.unregisterContentObserver(observer) }
            }
        }
    }

    return AccessibleControlsDefaults.isReducedMotionActive(
        animatorDurationScale = animatorScale,
        inAppReduceMotion = inAppReduceMotion,
    )
}

/**
 * Pure, JVM-testable order stabilizer for live-updating lists (WCAG 2.2 SC 2.2.2, Technique G186).
 *
 * - When [frozen] is `false`, returns [incoming] in live-sorted order and records the key sequence.
 * - When [frozen] is `true`, keeps existing items in their locked order (with refreshed payloads)
 *   and appends newly discovered items at the end without shifting earlier focused indices.
 */
class LiveListOrderStabilizer<K> {
    private var lockedKeys: List<K> = emptyList()

    fun <T> stabilize(
        incoming: List<T>,
        frozen: Boolean,
        keySelector: (T) -> K,
    ): List<T> {
        if (!frozen) {
            lockedKeys = incoming.map(keySelector)
            return incoming
        }
        if (incoming.isEmpty()) {
            lockedKeys = emptyList()
            return emptyList()
        }
        val byKey = LinkedHashMap<K, T>(incoming.size)
        for (item in incoming) {
            byKey[keySelector(item)] = item
        }
        val result = ArrayList<T>(incoming.size)
        val seen = HashSet<K>(incoming.size)
        for (key in lockedKeys) {
            val fresh = byKey[key]
            if (fresh != null && seen.add(key)) {
                result += fresh
            }
        }
        for (item in incoming) {
            val key = keySelector(item)
            if (seen.add(key)) {
                result += item
            }
        }
        lockedKeys = result.map(keySelector)
        return result
    }
}

/**
 * Remembers a [LiveListOrderStabilizer] so a live-updating list locks row order while [frozen]
 * is active (manual toggle, focus inside list, or active scroll).
 */
@Composable
fun <T, K> rememberFrozenOrderList(
    items: List<T>,
    frozen: Boolean,
    keySelector: (T) -> K,
    resetKey: Any? = Unit,
): List<T> {
    val stabilizer = remember(resetKey) { LiveListOrderStabilizer<K>() }
    return remember(items, frozen, stabilizer) {
        stabilizer.stabilize(items, frozen, keySelector)
    }
}

/**
 * Pure state machine that suppresses historical chat scrollback on mount, filters outgoing and
 * muted messages, and coalesces bursts of newly arrived chat/IM or group-chat messages into
 * rate-limited polite announcements (`throttleMs`, default 1.5s).
 */
class ChatAnnouncementCoalescer(
    val throttleMs: Long = AccessibleControlsDefaults.CHAT_ANNOUNCE_THROTTLE_MS,
) {
    private sealed class PendingItem {
        data class Chat(val entry: ChatEntry) : PendingItem()
        data class Group(val entry: GroupChatEntry, val groupName: String?) : PendingItem()
    }

    private var initialized = false
    private var lastSeenId: Long = Long.MIN_VALUE
    private var initializedGroup = false
    private val lastSeenGroupIds = HashMap<UUID, Long>()
    private var lastEmitMs: Long = Long.MIN_VALUE
    private val pending = ArrayList<PendingItem>()

    val hasPending: Boolean
        get() = pending.isNotEmpty()

    /** Clears any queued announcements without resetting the high-water marks. */
    fun discardPending() {
        pending.clear()
    }

    /**
     * Ingests the current transcript snapshot. On the first call, establishes the baseline high-water
     * mark so existing scrollback is not re-announced. When [suppress] is `true`, advances the
     * high-water mark and discards pending entries so suppressed messages are never replayed later.
     * Returns `true` when new announceable entries were queued.
     */
    fun ingest(
        entries: List<ChatEntry>,
        mutedIds: Set<UUID> = emptySet(),
        suppress: Boolean = false,
    ): Boolean {
        if (!initialized) {
            initialized = true
            lastSeenId = entries.filterNot { it.isHistorical }.maxOfOrNull { it.id } ?: Long.MIN_VALUE
            return false
        }
        var added = false
        for (entry in entries) {
            if (entry.isHistorical) continue
            if (entry.id <= lastSeenId) continue
            lastSeenId = entry.id
            if (suppress) continue
            if (entry.outgoing) continue
            if (entry.fromId != null && entry.fromId in mutedIds) continue
            if (entry.text.isBlank()) continue
            pending += PendingItem.Chat(entry)
            added = true
        }
        if (suppress) {
            pending.clear()
            return false
        }
        return added
    }

    /**
     * Ingests a group-chat transcript snapshot ([GroupChatEntry] list). On the first call,
     * establishes per-group high-water marks so scrollback is not re-announced.
     */
    fun ingestGroupChat(
        entries: List<GroupChatEntry>,
        groupNames: Map<UUID, String> = emptyMap(),
        mutedIds: Set<UUID> = emptySet(),
        suppress: Boolean = false,
    ): Boolean {
        if (!initializedGroup) {
            initializedGroup = true
            for (entry in entries) {
                if (entry.isHistorical) continue
                val prev = lastSeenGroupIds[entry.groupId] ?: Long.MIN_VALUE
                if (entry.id > prev) lastSeenGroupIds[entry.groupId] = entry.id
            }
            return false
        }
        var added = false
        for (entry in entries) {
            if (entry.isHistorical) continue
            val prev = lastSeenGroupIds[entry.groupId] ?: Long.MIN_VALUE
            if (entry.id <= prev) continue
            lastSeenGroupIds[entry.groupId] = entry.id
            if (suppress) continue
            if (entry.outgoing) continue
            if (entry.fromId != null && entry.fromId in mutedIds) continue
            if (entry.text.isBlank()) continue
            pending += PendingItem.Group(entry, groupNames[entry.groupId])
            added = true
        }
        if (suppress) {
            pending.clear()
            return false
        }
        return added
    }

    /**
     * Remaining delay in milliseconds before the next announcement may be emitted at [nowMs].
     */
    fun remainingDelayMs(nowMs: Long): Long {
        if (pending.isEmpty()) return 0L
        if (lastEmitMs == Long.MIN_VALUE) return throttleMs
        val elapsed = (nowMs - lastEmitMs).coerceAtLeast(0L)
        return (throttleMs - elapsed).coerceAtLeast(0L)
    }

    /**
     * Flushes all queued entries if the throttle window has elapsed (or when [force] is true after
     * a scheduled coroutine delay) and returns the coalesced polite announcement text.
     */
    fun flush(nowMs: Long, force: Boolean = false): String? {
        if (pending.isEmpty()) return null
        if (!force && lastEmitMs != Long.MIN_VALUE && (nowMs - lastEmitMs) < throttleMs) {
            return null
        }
        val snapshot = pending.toList()
        pending.clear()
        lastEmitMs = nowMs
        if (snapshot.all { it is PendingItem.Chat }) {
            val chatEntries = snapshot.map { (it as PendingItem.Chat).entry }
            return AccessibleControlsDefaults.formatCoalescedChatAnnouncement(chatEntries)
        }
        if (snapshot.all { it is PendingItem.Group }) {
            val groupEntries = snapshot.map { (it as PendingItem.Group).entry }
            val names = buildMap {
                for (item in snapshot) {
                    val g = item as PendingItem.Group
                    if (!g.groupName.isNullOrBlank()) put(g.entry.groupId, g.groupName)
                }
            }
            return AccessibleControlsDefaults.formatCoalescedGroupChatAnnouncement(groupEntries, names)
        }
        return when (val latest = snapshot.last()) {
            is PendingItem.Chat -> {
                val sender = latest.entry.fromName.ifBlank { "Unknown" }
                val body = AccessibleControlsDefaults.formatChatBodyText(latest.entry)
                "${snapshot.size} new messages. Latest from $sender: $body"
            }

            is PendingItem.Group -> {
                val sender = latest.entry.fromName.ifBlank { "Unknown" }
                "${snapshot.size} new messages. Latest from $sender: ${latest.entry.text}"
            }
        }
    }
}

/**
 * Pure transition-key and announcement helpers for Auto-Pilot and Mini-Map waypoint strips so
 * 10 Hz `distanceMeters` updates never re-trigger TalkBack speech (WCAG 2.2 SC 4.1.3).
 */
object AutoPilotAnnouncementHelper {
    data class TransitionSnapshot(
        val key: String,
        val active: Boolean,
        val activeAnnouncement: String?,
        val stoppedAnnouncement: String,
    )

    fun snapshotForAutoPilot(state: AutoPilotState): TransitionSnapshot = when (state) {
        AutoPilotState.Idle -> TransitionSnapshot(
            key = "autopilot:idle",
            active = false,
            activeAnnouncement = null,
            stoppedAnnouncement = "Auto-Pilot stopped",
        )

        is AutoPilotState.Following -> TransitionSnapshot(
            key = "autopilot:following:${state.targetId}",
            active = true,
            activeAnnouncement = "Following ${state.targetName}",
            stoppedAnnouncement = "Auto-Pilot stopped",
        )

        is AutoPilotState.WalkingTo -> TransitionSnapshot(
            key = "autopilot:walking:${state.label}:${state.targetX.roundToInt()}:${state.targetY.roundToInt()}",
            active = true,
            activeAnnouncement = "Walking to ${state.label}",
            stoppedAnnouncement = "Arrived at ${state.label}",
        )
    }

    fun snapshotForWaypoint(
        waypoint: WaypointTarget?,
        autoPilotState: AutoPilotState,
    ): TransitionSnapshot {
        if (waypoint != null) {
            val destLabel = waypoint.label?.takeIf { it.isNotBlank() }
                ?: "(${waypoint.x.roundToInt()}, ${waypoint.y.roundToInt()})"
            return TransitionSnapshot(
                key = "waypoint:$destLabel:${waypoint.x.roundToInt()}:${waypoint.y.roundToInt()}",
                active = true,
                activeAnnouncement = "Walking to waypoint $destLabel",
                stoppedAnnouncement = "Waypoint navigation ended",
            )
        }
        return snapshotForAutoPilot(autoPilotState)
    }
}

/**
 * Pure transition-keyed state machine that emits polite speech only when navigation transitions
 * between discrete states (start, target change, arrival/stop), ignoring 10 Hz distance ticks.
 */
class AutoPilotAnnouncementTracker {
    private var lastKey: String? = null
    private var wasActive: Boolean = false
    private var lastStoppedMessage: String = "Auto-Pilot stopped"

    fun onTransition(snapshot: AutoPilotAnnouncementHelper.TransitionSnapshot): String? {
        if (snapshot.key == lastKey) return null
        val prevWasActive = wasActive
        lastKey = snapshot.key
        wasActive = snapshot.active
        return if (snapshot.active) {
            lastStoppedMessage = snapshot.stoppedAnnouncement
            snapshot.activeAnnouncement
        } else if (prevWasActive) {
            lastStoppedMessage
        } else {
            null
        }
    }
}

/**
 * Shared transition-keyed polite announcer composable for discrete navigation or status changes.
 * Only renders/updates its polite live-region node when [announcement] is non-blank.
 */
@Composable
fun TransitionPoliteAnnouncer(
    announcement: String,
    modifier: Modifier = Modifier,
) {
    if (announcement.isNotBlank()) {
        Box(
            modifier = modifier
                .size(1.dp)
                .linkpointPoliteStatus(announcement),
        )
    }
}

/**
 * Transfers keyboard/TalkBack focus into a non-modal panel header when mounted or when [focusKey]
 * changes, and restores focus to [restoreFocusRequester] when disposed (WCAG 2.2 SC 2.4.3, G59).
 */
@Composable
fun NonModalPanelFocusEffect(
    panelFocusRequester: FocusRequester,
    restoreFocusRequester: FocusRequester? = null,
    focusKey: Any? = Unit,
) {
    LaunchedEffect(focusKey) {
        val _ = runCatching { panelFocusRequester.requestFocus() }
    }
    DisposableEffect(restoreFocusRequester) {
        onDispose {
            restoreFocusRequester?.let { requester ->
                val _ = runCatching { requester.requestFocus() }
            }
        }
    }
}

/**
 * Draws a WCAG 2.2 SC 2.4.7 / SC 1.4.11 / SC 2.4.13 two-color focus indicator (2 dp primary ring
 * backed by a 1 dp contrasting halo per Techniques G195 & C40) in the content draw phase when
 * [interactionSource] reports focus. Drawing via [drawWithContent] avoids layout shifts and
 * prevents clipping inside fixed-height rows.
 */
fun Modifier.linkpointFocusRing(
    interactionSource: InteractionSource,
    shape: Shape? = null,
    ringWidth: Dp = 2.dp,
    haloWidth: Dp = 1.dp,
): Modifier = linkpointFocusRingIndicator(
    interactionSource = interactionSource,
    shape = shape,
    ringWidth = ringWidth,
    haloWidth = haloWidth,
)

/**
 * Makes a non-clickable interactive surface or custom control keyboard/D-pad/Switch-Access
 * focusable with a contrast-verified two-color focus ring (WCAG 2.2 SC 2.4.7, SC 1.4.11, F78).
 */
fun Modifier.linkpointFocusable(
    shape: Shape? = null,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    ringWidth: Dp = 2.dp,
    haloWidth: Dp = 1.dp,
): Modifier = composed {
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    this
        .linkpointFocusRing(
            interactionSource = resolvedInteractionSource,
            shape = shape,
            ringWidth = ringWidth,
            haloWidth = haloWidth,
        )
        .focusable(
            enabled = enabled,
            interactionSource = resolvedInteractionSource,
        )
}

/**
 * Focus-managed panel or overlay heading composing [focusRequester], [linkpointFocusable], and
 * `semantics { heading() }` so initial focus landings from [NonModalPanelFocusEffect] and Tab
 * navigation always display a visible focus ring (WCAG 2.2 SC 2.4.3, SC 2.4.7).
 */
fun Modifier.linkpointFocusableHeader(
    focusRequester: FocusRequester,
    shape: Shape? = null,
    enabled: Boolean = true,
): Modifier = this
    .focusRequester(focusRequester)
    .linkpointFocusable(shape = shape, enabled = enabled)
    .semantics { heading() }

/**
 * Marks a visual title or section header as a programmatic TalkBack heading
 * (`SemanticsProperties.Heading`) without clearing descendant semantics
 * (WCAG 2.2 SC 1.3.1, SC 2.4.6, SC 2.4.10).
 */
fun Modifier.linkpointHeading(
    mergeDescendants: Boolean = false,
): Modifier = semantics(
    mergeDescendants = mergeDescendants,
    properties = AccessibleControlsDefaults.buildHeadingSemantics(),
)

/**
 * Attaches Android Autofill [ContentType] semantics to a form input (WCAG 2.2 SC 1.3.5).
 */
fun Modifier.linkpointAutofill(
    type: ContentType,
): Modifier = semantics(
    properties = AccessibleControlsDefaults.buildAutofillSemantics(type),
)

/**
 * Attaches TalkBack field-level error semantics (`SemanticsProperties.Error`) when [errorMessage]
 * is non-blank (WCAG 2.2 SC 3.3.1, Technique ARIA21).
 */
fun Modifier.linkpointFieldError(
    errorMessage: String?,
): Modifier = if (errorMessage.isNullOrBlank()) {
    this
} else {
    semantics(
        properties = AccessibleControlsDefaults.buildFieldErrorSemantics(errorMessage),
    )
}

/**
 * Attaches a persistent TalkBack accessible name (`SemanticsProperties.ContentDescription`) when
 * [accessibilityLabel] is non-blank (WCAG 2.2 SC 4.1.2, Technique G10 / G135).
 */
fun Modifier.linkpointFieldLabel(
    accessibilityLabel: String?,
): Modifier = if (accessibilityLabel.isNullOrBlank()) {
    this
} else {
    semantics(
        properties = AccessibleControlsDefaults.buildFieldLabelSemantics(accessibilityLabel),
    )
}

/**
 * Polite TalkBack live-region modifier (`LiveRegionMode.Polite`) for non-urgent status, filter
 * counts, validation feedback, and progress notices (WCAG 2.2 SC 4.1.3).
 */
fun Modifier.linkpointPoliteStatus(
    announcement: String? = null,
    mergeDescendants: Boolean = false,
): Modifier = semantics(
    mergeDescendants = mergeDescendants,
    properties = AccessibleControlsDefaults.buildPoliteStatusSemantics(announcement),
)

/**
 * Assertive TalkBack live-region modifier (`LiveRegionMode.Assertive`) for urgent security prompts
 * and failure alerts such as `ScriptPermissionSheetContent`, `LoginUi.Failed`, and teleport errors
 * (WCAG 2.2 SC 4.1.3, 3.3.1).
 */
fun Modifier.linkpointAssertiveAlert(
    announcement: String? = null,
    mergeDescendants: Boolean = false,
): Modifier = semantics(
    mergeDescendants = mergeDescendants,
    properties = AccessibleControlsDefaults.buildAssertiveAlertSemantics(announcement),
)

/**
 * Marks a modal drawer or sheet surface as an accessible overlay pane with a localized
 * [paneTitle] and focus traversal grouping (`isTraversalGroup = true`) so TalkBack announces
 * the pane when opened and groups focus traversal within it (WCAG 2.2 SC 2.4.3, 4.1.2).
 */
fun Modifier.accessibleOverlayPane(
    title: String,
): Modifier = semantics(
    properties = AccessibleControlsDefaults.buildOverlayPaneSemantics(title),
)

/**
 * Pure key-event predicate for dismissing a modal overlay hosted in [AccessibleModalOverlayHost]
 * on hardware Escape when dismissal is permitted (WCAG 2.2 SC 2.1.2, Technique G21).
 */
internal fun shouldDismissOverlayOnKeyEvent(
    key: Key,
    type: KeyEventType,
    canDismiss: Boolean,
): Boolean = canDismiss && type == KeyEventType.KeyDown && key == Key.Escape

/**
 * Shared modal overlay host backed by Compose [Dialog] so Android isolates keyboard, D-pad,
 * Switch Access, and TalkBack traversal from obscured background screens and `WorldSurfaceView`
 * (WCAG 2.2 SC 2.4.11, SC 2.4.7, SC 2.4.3, SC 2.1.2; Failures F85 & F78; Techniques G59 & G21).
 *
 * - Renders a touch-only backdrop scrim using [detectTapGestures] instead of a focusable
 *   `Role.Button` with `indication = null`, eliminating invisible keyboard focus stops while
 *   preserving pointer tap-outside dismissal.
 * - Moves initial focus to the panel heading bound via [Modifier.linkpointFocusableHeader] using
 *   [NonModalPanelFocusEffect] and marks the container with [Modifier.accessibleOverlayPane].
 * - Handles hardware `Key.Escape` and Android Back when [canDismiss] is `true`.
 */
@Composable
fun AccessibleModalOverlayHost(
    paneTitle: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    canDismiss: Boolean = true,
    scrimColor: Color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f),
    contentAlignment: Alignment = Alignment.Center,
    overlayTestTag: String? = null,
    scrimTestTag: String? = null,
    headerFocusRequester: FocusRequester = remember { FocusRequester() },
    restoreFocusRequester: FocusRequester? = null,
    focusKey: Any? = Unit,
    playTransitionSound: Boolean = true,
    content: @Composable BoxScope.(headerFocusRequester: FocusRequester, dismissOverlay: () -> Unit) -> Unit,
) {
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentCanDismiss by rememberUpdatedState(canDismiss)
    val performUiAudio = rememberUiAudioPerformer()
    var openCueEmitted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (playTransitionSound && !openCueEmitted) {
            openCueEmitted = true
            performUiAudio(UiInteractionSound.DRAWER_OPEN)
        }
    }
    var closeCueEmitted by remember { mutableStateOf(false) }
    val handleDismiss: () -> Unit = {
        if (currentCanDismiss) {
            if (playTransitionSound && !closeCueEmitted) {
                closeCueEmitted = true
                performUiAudio(UiInteractionSound.DRAWER_CLOSE)
            }
            currentOnDismiss()
        }
    }

    Dialog(
        onDismissRequest = {
            if (currentCanDismiss) {
                handleDismiss()
            }
        },
        properties = DialogProperties(
            dismissOnBackPress = canDismiss,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        SyncDialogWindowSystemBars()
        NonModalPanelFocusEffect(
            panelFocusRequester = headerFocusRequester,
            restoreFocusRequester = restoreFocusRequester,
            focusKey = focusKey,
        )

        Box(
            modifier = modifier
                .fillMaxSize()
                .imePadding()
                .then(if (overlayTestTag != null) Modifier.testTag(overlayTestTag) else Modifier)
                .accessibleOverlayPane(paneTitle)
                .onPreviewKeyEvent { keyEvent ->
                    if (shouldDismissOverlayOnKeyEvent(keyEvent.key, keyEvent.type, currentCanDismiss)) {
                        handleDismiss()
                        true
                    } else {
                        false
                    }
                },
            contentAlignment = contentAlignment,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimColor)
                    .pointerInput(Unit) {
                        detectTapGestures {
                            if (currentCanDismiss) {
                                handleDismiss()
                            }
                        }
                    }
                    .then(if (scrimTestTag != null) Modifier.testTag(scrimTestTag) else Modifier),
            )

            content(headerFocusRequester, handleDismiss)
        }
    }
}

/**
 * Per-field reference-counted focus handle backing [Modifier.worldTextInputFocus].
 *
 * Ensures [WorldInputController.textInputFocused] remains `true` while any tracked text field is
 * focused (including overlapping focus transfers where the next field focuses before the previous
 * field blurs or leaves composition), and immediately clears it once the last focused field blurs
 * or is disposed.
 */
internal class WorldTextInputFocusHandle(
    private val worldInput: WorldInputController,
) {
    private var focused: Boolean = false

    fun onFocusChanged(isFocused: Boolean) {
        if (isFocused == focused) return
        focused = isFocused
        if (isFocused) {
            acquire(worldInput)
        } else {
            release(worldInput)
        }
    }

    fun onDispose() {
        if (!focused) return
        focused = false
        release(worldInput)
    }

    companion object {
        private val lock = Any()
        private val activeCounts = WeakHashMap<WorldInputController, Int>()

        internal fun activeFocusCount(worldInput: WorldInputController): Int = synchronized(lock) { activeCounts[worldInput] ?: 0 }

        private fun acquire(worldInput: WorldInputController) {
            synchronized(lock) {
                val next = (activeCounts[worldInput] ?: 0) + 1
                activeCounts[worldInput] = next
                worldInput.textInputFocused = true
            }
        }

        private fun release(worldInput: WorldInputController) {
            synchronized(lock) {
                val next = ((activeCounts[worldInput] ?: 0) - 1).coerceAtLeast(0)
                if (next == 0) {
                    activeCounts.remove(worldInput)
                    worldInput.textInputFocused = false
                } else {
                    activeCounts[worldInput] = next
                    worldInput.textInputFocused = true
                }
            }
        }
    }
}

/**
 * Tracks focus on a Compose text input and updates [WorldInputController.textInputFocused] so
 * typing never triggers 3D movement keys (WASD / Space / E / C), while guaranteeing cleanup via
 * [DisposableEffect] if the field leaves composition while focused and guarding multi-field focus
 * handoffs with a reference counter.
 */
fun Modifier.worldTextInputFocus(worldInput: WorldInputController): Modifier = composed {
    val handle = remember(worldInput) { WorldTextInputFocusHandle(worldInput) }
    DisposableEffect(handle) {
        onDispose { handle.onDispose() }
    }
    onFocusChanged { focusState ->
        handle.onFocusChanged(focusState.isFocused)
    }
}

/**
 * Shared accessible >= 48.dp master audio mute toggle (`Role.Switch`, `"Mute world audio"`,
 * `"Muted"` / `"Unmuted"` `stateDescription`) used on `LoginScreen`, all `NavChrome` top bars,
 * and `WorldScreen` Zen mode (WCAG 2.2 SC 1.4.2 / Technique G170 / SC 4.1.2).
 */
@Composable
fun MasterAudioMuteButton(
    muted: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    tonalFloating: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val performUiAudio = rememberUiAudioPerformer()
    val colors = AccessibleControlsDefaults.resolveMasterAudioMuteColors(
        muted = muted,
        surface = cs.surface,
        surfaceContainer = cs.surfaceContainerHigh,
        primary = cs.primary,
        primaryContainer = cs.primaryContainer,
        onPrimaryContainer = cs.onPrimaryContainer,
        onSurfaceVariant = cs.onSurfaceVariant,
        error = cs.error,
        outlineVariant = cs.outlineVariant,
        tonalFloating = tonalFloating,
    )
    val shape = LocalLinkpointLook.current.buttonShape

    CompositionLocalProvider(LocalFocusRingShape provides shape) {
        Box(
            modifier = modifier
                .defaultMinSize(
                    minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                    minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                )
                .minimumInteractiveComponentSize()
                .clip(shape)
                .background(colors.containerColor, shape)
                .border(BorderStroke(1.dp, colors.borderColor), shape)
                .toggleable(
                    value = muted,
                    role = Role.Switch,
                    onValueChange = { nextMuted ->
                        LinkpointHaptics.performToggle(view, !nextMuted, hapticsEnabled)
                        onToggle()
                        LinkpointUiAudio.performToggle(performUiAudio, !nextMuted)
                    },
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = AccessibleControlsDefaults.MASTER_AUDIO_MUTE_LABEL
                    stateDescription = AccessibleControlsDefaults.masterAudioMuteStateDescription(muted)
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = null,
                tint = colors.iconTint,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * Accessible >= 48.dp setting row merging [title], optional [summary], and a Material 3 [Switch]
 * into a single `Role.Switch` TalkBack/Switch-Access focus stop (`onCheckedChange = null` on the
 * inner indicator).
 */
@Composable
fun ThemedSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
    titleAccessory: (@Composable () -> Unit)? = null,
    invertAudioCue: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val performUiAudio = rememberUiAudioPerformer()
    val rowShape = MaterialTheme.shapes.small
    CompositionLocalProvider(LocalFocusRingShape provides rowShape) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
                .clip(rowShape)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = { next ->
                        LinkpointHaptics.performToggle(view, next, hapticsEnabled)
                        onCheckedChange(next)
                        LinkpointUiAudio.performToggle(performUiAudio, if (invertAudioCue) !next else next)
                    },
                )
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            leadingContent?.invoke()
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    titleAccessory?.invoke()
                }
                if (!summary.isNullOrBlank()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            SkinSwitchIndicator(
                checked = checked,
                enabled = enabled,
            )
        }
    }
}

/**
 * Accessible >= 48.dp checkbox row merging [title], optional [summary], and a Material 3 [Checkbox]
 * into a single `Role.Checkbox` TalkBack/Switch-Access focus stop (`onCheckedChange = null` on the
 * inner indicator).
 */
@Composable
fun ThemedCheckboxRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val performUiAudio = rememberUiAudioPerformer()
    val rowShape = MaterialTheme.shapes.small
    CompositionLocalProvider(LocalFocusRingShape provides rowShape) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
                .clip(rowShape)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Checkbox,
                    onValueChange = { next ->
                        LinkpointHaptics.performToggle(view, next, hapticsEnabled)
                        onCheckedChange(next)
                        LinkpointUiAudio.performToggle(performUiAudio, next)
                    },
                )
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SkinCheckboxIndicator(
                checked = checked,
                enabled = enabled,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
                )
                if (!summary.isNullOrBlank()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Accessible >= 48.dp radio option row merging [title], optional [summary], optional [leadingPreview],
 * and a Material 3 [RadioButton] into a single `Role.RadioButton` focus stop (`onClick = null` on the
 * inner indicator). Wrap groups of [ThemedRadioRow] in `Modifier.selectableGroup()`.
 */
@Composable
fun ThemedRadioRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
    leadingPreview: (@Composable () -> Unit)? = null,
    titleAccessory: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    val performUiAudio = rememberUiAudioPerformer()
    val rowShape = MaterialTheme.shapes.small
    CompositionLocalProvider(LocalFocusRingShape provides rowShape) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
                .clip(rowShape)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = {
                        if (!selected) {
                            performHaptic(HapticEffect.SELECTION_TICK)
                            performUiAudio(UiInteractionSound.SELECTION_TICK)
                        }
                        onClick()
                    },
                )
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SkinRadioIndicator(
                selected = selected,
                enabled = enabled,
            )
            leadingPreview?.invoke()
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    titleAccessory?.invoke()
                }
                if (!summary.isNullOrBlank()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Single menu entry rendered inside [ThemedOverflowActionMenu] with guaranteed `48.dp` height,
 * semantic coloring for destructive actions, and preserved [testTag] for UI automation.
 */
data class OverflowMenuAction(
    val label: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    val testTag: String? = null,
)

/**
 * Shared progressive-disclosure overflow menu (`48.dp` trigger + themed [DropdownMenu]) so
 * headers and resident rows stay unclipped on `320.dp` viewports and at `200%` text scale
 * (WCAG 2.2 SC 1.4.4 / SC 1.4.10, Technique C31).
 */
@Composable
fun ThemedOverflowActionMenu(
    actions: List<OverflowMenuAction>,
    modifier: Modifier = Modifier,
    contentDescription: String = "More actions",
    icon: ImageVector = Icons.Filled.MoreVert,
    iconTint: Color = LocalContentColor.current,
    triggerTestTag: String? = null,
    menuTestTag: String? = null,
    playInteractionSound: Boolean = true,
) {
    if (actions.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        ThemedIconButton(
            onClick = { expanded = true },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .minimumInteractiveComponentSize()
                .then(if (triggerTestTag != null) Modifier.testTag(triggerTestTag) else Modifier),
            playInteractionSound = playInteractionSound,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = iconTint,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = if (menuTestTag != null) Modifier.testTag(menuTestTag) else Modifier,
        ) {
            for (action in actions) {
                val fg = when {
                    !action.enabled -> cs.onSurface.copy(alpha = 0.38f)
                    action.destructive -> cs.error
                    else -> cs.onSurface
                }
                val iconFg = when {
                    !action.enabled -> cs.onSurface.copy(alpha = 0.38f)
                    action.destructive -> cs.error
                    else -> cs.onSurfaceVariant
                }
                ThemedDropdownMenuItem(
                    text = {
                        Text(
                            text = action.label,
                            color = fg,
                        )
                    },
                    leadingIcon = action.icon?.let { vec ->
                        {
                            Icon(
                                imageVector = vec,
                                contentDescription = null,
                                tint = iconFg,
                            )
                        }
                    },
                    enabled = action.enabled,
                    onClick = {
                        expanded = false
                        action.onClick()
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .then(if (action.testTag != null) Modifier.testTag(action.testTag) else Modifier),
                    playInteractionSound = playInteractionSound,
                )
            }
        }
    }
}

/**
 * Shared wrapping action/chip container built on [FlowRow] so button bars and filter strips
 * reflow cleanly onto multiple lines at `320.dp` width and `200%` text scale (Technique C31).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThemedFlowActionRow(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 6.dp,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(horizontalSpacing),
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = horizontalArrangement,
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
        content = content,
    )
}

/**
 * Shared theme-aware inline status banner applying [Modifier.linkpointPoliteStatus]
 * (`LiveRegionMode.Polite`, default) or [Modifier.linkpointAssertiveAlert]
 * (`LiveRegionMode.Assertive`) per WCAG 2.2 SC 4.1.3 (Techniques ARIA19 & ARIA22), with optional
 * [trailingAction] (for inline refresh buttons) and [bottomAction] (for full-width retry or
 * override buttons) slots.
 */
@Composable
fun ThemedInlineStatusBanner(
    message: String,
    modifier: Modifier = Modifier,
    tone: StatusBadgeTone = StatusBadgeTone.ERROR,
    icon: ImageVector? = Icons.Filled.ErrorOutline,
    textStyle: TextStyle = MaterialTheme.typography.bodySmall,
    liveRegionMode: LiveRegionMode = LiveRegionMode.Polite,
    trailingAction: (@Composable () -> Unit)? = null,
    bottomAction: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val look = LocalLinkpointLook.current
    val (containerColor, borderColor, contentColor) = when (tone) {
        StatusBadgeTone.ERROR -> Triple(
            cs.errorContainer.copy(alpha = 0.45f),
            cs.error.copy(alpha = 0.6f),
            cs.error,
        )

        StatusBadgeTone.WARNING -> Triple(
            cs.surfaceContainerLow,
            lp.warn.copy(alpha = 0.7f),
            cs.onSurface,
        )

        StatusBadgeTone.POSITIVE -> Triple(
            cs.surfaceContainerLow,
            lp.ok.copy(alpha = 0.7f),
            cs.onSurface,
        )

        StatusBadgeTone.PRIMARY -> Triple(
            cs.primaryContainer.copy(alpha = 0.25f),
            cs.primary.copy(alpha = 0.5f),
            cs.primary,
        )

        StatusBadgeTone.NEUTRAL -> Triple(
            cs.surfaceContainerLow,
            cs.outlineVariant.copy(alpha = 0.7f),
            cs.onSurfaceVariant,
        )
    }
    val iconTint = when (tone) {
        StatusBadgeTone.WARNING -> lp.warn
        StatusBadgeTone.POSITIVE -> lp.ok
        else -> contentColor
    }
    val verticalPad = if (trailingAction != null && bottomAction == null) 6.dp else 10.dp
    val liveRegionModifier = when (liveRegionMode) {
        LiveRegionMode.Assertive -> Modifier.linkpointAssertiveAlert(mergeDescendants = true)
        else -> Modifier.linkpointPoliteStatus(mergeDescendants = true)
    }

    Surface(
        shape = look.tileShape,
        color = containerColor,
        border = BorderStroke(look.controlBorderWidth, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .then(liveRegionModifier),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = verticalPad),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = message,
                    style = textStyle,
                    color = contentColor,
                    modifier = Modifier.weight(1f),
                )
                trailingAction?.invoke()
            }
            bottomAction?.invoke()
        }
    }
}

/**
 * Shared accessible dropdown selector wrapping a clickable [Surface] and [DropdownMenu] with
 * `Role.Button`, explicit field [label] and [selectedValue] semantics, `"Expanded"` / `"Collapsed"`
 * `stateDescription` (WCAG 2.2 SC 4.1.2, Technique G10), `48.dp` minimum height, and
 * [Modifier.linkpointFocusRingIndicator] (WCAG 2.2 SC 2.4.7, Techniques G195 & C40).
 */
@Composable
fun ThemedDropdownSelector(
    label: String,
    selectedValue: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    expandedStateLabel: String = "Expanded",
    collapsedStateLabel: String = "Collapsed",
    menuContent: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val resolvedShape = look.inputShape
    Box(modifier = Modifier.fillMaxWidth()) {
        ThemedClickableSurface(
            onClick = { onExpandedChange(!expanded) },
            enabled = enabled,
            shape = resolvedShape,
            color = look.inputContainer,
            border = BorderStroke(
                width = look.controlBorderWidth,
                color = if (expanded) look.inputFocusedBorder else look.inputUnfocusedBorder,
            ),
            modifier = modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
                .semantics(
                    mergeDescendants = true,
                    properties = AccessibleControlsDefaults.buildDropdownSelectorSemantics(
                        label = label,
                        selectedValue = selectedValue,
                        expanded = expanded,
                        expandedStateLabel = expandedStateLabel,
                        collapsedStateLabel = collapsedStateLabel,
                    ),
                ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = selectedValue,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (enabled) look.inputTextColor else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            content = menuContent,
        )
    }
}

/**
 * Accessible labeled [Slider] exposing `contentDescription = label` and domain-formatted
 * `stateDescription` (`%`, `°`, `MB`, `mm`, `m`, `x`) so TalkBack announces both the control's
 * name and real-world value instead of raw normalized floats (WCAG 2.2 SC 4.1.2, ARIA6).
 *
 * When precision options ([precisionStep], [allowDirectInput], [defaultValue]) are supplied,
 * renders flanking 48dp `-` / `+` micro-steppers, a tappable bordered value readout pill that
 * opens a numeric entry [ThemedDialog], and double-tap reset to [defaultValue]. All precision
 * options default to disabled so compact non-studio callers preserve their existing layout.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ThemedLabeledSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    sliderModifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true,
    unit: SliderValueUnit = SliderValueUnit.PERCENT,
    valueFormatter: ((Float) -> String)? = null,
    summary: String? = null,
    showHeader: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    precisionStep: Float? = null,
    defaultValue: Float? = null,
    allowDirectInput: Boolean = false,
    worldInput: WorldInputController? = null,
    testTagPrefix: String? = null,
    numericInputConfig: SliderNumericInputConfig? = null,
    onResetToBaseline: (() -> Unit)? = null,
    valueChipTestTag: String? = null,
    numericFieldTestTag: String? = null,
    resetButtonTestTag: String? = null,
    titleAccessory: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    val performUiAudio = rememberUiAudioPerformer()
    val hapticTracker = remember(valueRange, steps) {
        SliderHapticTracker(initialValue = value, valueRange = valueRange, steps = steps)
    }
    SideEffect {
        hapticTracker.sync(value, valueRange, steps)
    }
    val formattedValue = valueFormatter?.invoke(value)
        ?: AccessibleControlsDefaults.formatSliderValue(value, unit)
    val useValuePill = allowDirectInput || defaultValue != null
    val inputScale = if (
        unit == SliderValueUnit.PERCENT &&
        valueFormatter == null &&
        valueRange.start >= -0.0001f &&
        valueRange.endInclusive <= 1.0001f
    ) {
        100f
    } else {
        1f
    }
    var showNumericDialog by remember { mutableStateOf(false) }

    fun applyDiscreteValue(target: Float, effect: HapticEffect) {
        val clamped = target.coerceIn(valueRange.start, valueRange.endInclusive)
        performHaptic(effect)
        if (effect == HapticEffect.SLIDER_STEP) {
            performUiAudio(UiInteractionSound.SLIDER_DETENT)
        } else {
            performUiAudio(UiInteractionSound.BUTTON_TAP)
        }
        onValueChange(clamped)
        onValueChangeFinished?.invoke()
    }

    if (numericInputConfig == null && onResetToBaseline == null) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (showHeader) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        titleAccessory?.invoke()
                    }
                    Spacer(Modifier.width(8.dp))
                    if (useValuePill) {
                        val pillCd = stringResource(R.string.shell_slider_value_pill_cd, label, formattedValue)
                        val resetActionLabel = stringResource(R.string.shell_slider_reset_default_action, label)
                        val pillTagModifier = if (testTagPrefix != null) {
                            Modifier.testTag("${testTagPrefix}_value_pill")
                        } else {
                            Modifier
                        }
                        Box(
                            contentAlignment = Alignment.CenterEnd,
                            modifier = Modifier
                                .defaultMinSize(
                                    minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                    minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                )
                                .then(pillTagModifier)
                                .combinedClickable(
                                    enabled = enabled,
                                    role = Role.Button,
                                    onClick = {
                                        if (allowDirectInput) {
                                            performHaptic(HapticEffect.CHIP_TAP)
                                            performUiAudio(UiInteractionSound.BUTTON_TAP)
                                            showNumericDialog = true
                                        }
                                    },
                                    onDoubleClick = if (defaultValue != null) {
                                        {
                                            applyDiscreteValue(defaultValue, HapticEffect.CONFIRM)
                                        }
                                    } else {
                                        null
                                    },
                                )
                                .semantics(mergeDescendants = true) {
                                    contentDescription = pillCd
                                    stateDescription = formattedValue
                                    if (defaultValue != null && enabled) {
                                        customActions = listOf(
                                            CustomAccessibilityAction(resetActionLabel) {
                                                applyDiscreteValue(defaultValue, HapticEffect.CONFIRM)
                                                true
                                            },
                                        )
                                    }
                                },
                        ) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = cs.surfaceContainerLowest,
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (enabled) cs.outlineVariant else cs.outlineVariant.copy(alpha = 0.5f),
                                ),
                            ) {
                                Text(
                                    text = formattedValue,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (enabled) cs.primary else cs.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    } else {
                        Text(
                            text = formattedValue,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (enabled) cs.primary else cs.onSurfaceVariant,
                        )
                    }
                }
            }
            if (!summary.isNullOrBlank()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
            if (precisionStep != null && precisionStep > 0f) {
                val canDecrease = enabled && value > valueRange.start + 1e-5f
                val canIncrease = enabled && value < valueRange.endInclusive - 1e-5f
                val decCd = stringResource(R.string.shell_slider_decrease_cd, label)
                val incCd = stringResource(R.string.shell_slider_increase_cd, label)
                val decTagModifier = if (testTagPrefix != null) {
                    Modifier.testTag("${testTagPrefix}_step_dec")
                } else {
                    Modifier
                }
                val incTagModifier = if (testTagPrefix != null) {
                    Modifier.testTag("${testTagPrefix}_step_inc")
                } else {
                    Modifier
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = cs.surfaceContainer,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (canDecrease) cs.outlineVariant else cs.outlineVariant.copy(alpha = 0.4f),
                        ),
                    ) {
                        ThemedIconButton(
                            onClick = {
                                val next = stepPrecisionSliderValue(value, -precisionStep, valueRange)
                                applyDiscreteValue(next, HapticEffect.SLIDER_STEP)
                            },
                            enabled = canDecrease,
                            modifier = Modifier
                                .defaultMinSize(
                                    minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                    minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                )
                                .then(decTagModifier),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Remove,
                                contentDescription = decCd,
                                tint = if (canDecrease) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    SkinSlider(
                        value = value,
                        onValueChange = { next ->
                            if (hapticTracker.onUserValueChange(next, valueRange, steps)) {
                                performHaptic(HapticEffect.SLIDER_STEP)
                                performUiAudio(UiInteractionSound.SLIDER_DETENT)
                            }
                            onValueChange(next)
                        },
                        valueRange = valueRange,
                        steps = steps,
                        enabled = enabled,
                        onValueChangeFinished = onValueChangeFinished,
                        modifier = sliderModifier
                            .weight(1f)
                            .semantics(
                                properties = AccessibleControlsDefaults.buildSliderSemantics(
                                    label = label,
                                    formattedState = formattedValue,
                                ),
                            ),
                    )
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = cs.surfaceContainer,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (canIncrease) cs.outlineVariant else cs.outlineVariant.copy(alpha = 0.4f),
                        ),
                    ) {
                        ThemedIconButton(
                            onClick = {
                                val next = stepPrecisionSliderValue(value, precisionStep, valueRange)
                                applyDiscreteValue(next, HapticEffect.SLIDER_STEP)
                            },
                            enabled = canIncrease,
                            modifier = Modifier
                                .defaultMinSize(
                                    minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                    minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                )
                                .then(incTagModifier),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = incCd,
                                tint = if (canIncrease) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            } else {
                SkinSlider(
                    value = value,
                    onValueChange = { next ->
                        if (hapticTracker.onUserValueChange(next, valueRange, steps)) {
                            performHaptic(HapticEffect.SLIDER_STEP)
                            performUiAudio(UiInteractionSound.SLIDER_DETENT)
                        }
                        onValueChange(next)
                    },
                    valueRange = valueRange,
                    steps = steps,
                    enabled = enabled,
                    onValueChangeFinished = onValueChangeFinished,
                    modifier = sliderModifier
                        .fillMaxWidth()
                        .semantics(
                            properties = AccessibleControlsDefaults.buildSliderSemantics(
                                label = label,
                                formattedState = formattedValue,
                            ),
                        ),
                )
            }
        }
        if (showNumericDialog && allowDirectInput) {
            SliderNumericEntryDialog(
                label = label,
                currentValue = value,
                valueRange = valueRange,
                inputScale = inputScale,
                worldInput = worldInput,
                testTagPrefix = testTagPrefix,
                onDismiss = { showNumericDialog = false },
                onConfirm = { newValue ->
                    showNumericDialog = false
                    applyDiscreteValue(newValue, HapticEffect.CONFIRM)
                },
            )
        }
        return
    }

    var editing by remember { mutableStateOf(false) }
    var draftText by remember { mutableStateOf("") }
    var hadFocus by remember(editing) { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(editing) {
        if (editing) {
            focusRequester.requestFocus()
        }
    }

    fun commitNumericDraft() {
        if (!editing) return
        val config = numericInputConfig ?: return
        val parsed = AccessibleControlsDefaults.parseSliderNumericInput(draftText, config.mode)
        editing = false
        if (parsed != null) {
            config.onNumericCommit(parsed)
        }
    }

    val chipDisplayText = if (numericInputConfig != null && numericInputConfig.mode == SliderNumericInputMode.INTEGER_0_TO_100) {
        AccessibleControlsDefaults.formatSliderNumericInput(value, numericInputConfig.mode)
    } else {
        formattedValue
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (showHeader) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!summary.isNullOrBlank()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
            if (precisionStep != null && precisionStep > 0f) {
                val canDecrease = enabled && value > valueRange.start + 1e-5f
                val canIncrease = enabled && value < valueRange.endInclusive - 1e-5f
                val decCd = stringResource(R.string.shell_slider_decrease_cd, label)
                val incCd = stringResource(R.string.shell_slider_increase_cd, label)
                val decTagModifier = if (testTagPrefix != null) {
                    Modifier.testTag("${testTagPrefix}_step_dec")
                } else {
                    Modifier
                }
                val incTagModifier = if (testTagPrefix != null) {
                    Modifier.testTag("${testTagPrefix}_step_inc")
                } else {
                    Modifier
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = cs.surfaceContainer,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (canDecrease) cs.outlineVariant else cs.outlineVariant.copy(alpha = 0.4f),
                        ),
                    ) {
                        ThemedIconButton(
                            onClick = {
                                if (editing) editing = false
                                val next = stepPrecisionSliderValue(value, -precisionStep, valueRange)
                                applyDiscreteValue(next, HapticEffect.SLIDER_STEP)
                            },
                            enabled = canDecrease,
                            modifier = Modifier
                                .defaultMinSize(
                                    minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                    minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                )
                                .then(decTagModifier),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Remove,
                                contentDescription = decCd,
                                tint = if (canDecrease) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    SkinSlider(
                        value = value,
                        onValueChange = { next ->
                            if (editing) {
                                editing = false
                            }
                            if (hapticTracker.onUserValueChange(next, valueRange, steps)) {
                                performHaptic(HapticEffect.SLIDER_STEP)
                                performUiAudio(UiInteractionSound.SLIDER_DETENT)
                            }
                            onValueChange(next)
                        },
                        valueRange = valueRange,
                        steps = steps,
                        enabled = enabled,
                        onValueChangeFinished = onValueChangeFinished,
                        modifier = sliderModifier
                            .weight(1f)
                            .semantics(
                                properties = AccessibleControlsDefaults.buildSliderSemantics(
                                    label = label,
                                    formattedState = formattedValue,
                                ),
                            ),
                    )
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = cs.surfaceContainer,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (canIncrease) cs.outlineVariant else cs.outlineVariant.copy(alpha = 0.4f),
                        ),
                    ) {
                        ThemedIconButton(
                            onClick = {
                                if (editing) editing = false
                                val next = stepPrecisionSliderValue(value, precisionStep, valueRange)
                                applyDiscreteValue(next, HapticEffect.SLIDER_STEP)
                            },
                            enabled = canIncrease,
                            modifier = Modifier
                                .defaultMinSize(
                                    minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                    minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                )
                                .then(incTagModifier),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = incCd,
                                tint = if (canIncrease) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            } else {
                SkinSlider(
                    value = value,
                    onValueChange = { next ->
                        if (editing) {
                            editing = false
                        }
                        if (hapticTracker.onUserValueChange(next, valueRange, steps)) {
                            performHaptic(HapticEffect.SLIDER_STEP)
                            performUiAudio(UiInteractionSound.SLIDER_DETENT)
                        }
                        onValueChange(next)
                    },
                    valueRange = valueRange,
                    steps = steps,
                    enabled = enabled,
                    onValueChangeFinished = onValueChangeFinished,
                    modifier = sliderModifier
                        .fillMaxWidth()
                        .semantics(
                            properties = AccessibleControlsDefaults.buildSliderSemantics(
                                label = label,
                                formattedState = formattedValue,
                            ),
                        ),
                )
            }
        }

        if (numericInputConfig != null) {
            if (editing && enabled) {
                val inputCd = stringResource(R.string.settings_outfits_appearance_slider_numeric_input_cd, label)
                val baseFieldModifier = Modifier
                    .widthIn(
                        min = if (numericInputConfig.mode == SliderNumericInputMode.SIGNED_METERS_2M) 84.dp else 68.dp,
                        max = if (numericInputConfig.mode == SliderNumericInputMode.SIGNED_METERS_2M) 104.dp else 84.dp,
                    )
                    .defaultMinSize(
                        minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                        minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                    )
                    .focusRequester(focusRequester)
                    .then(
                        if (numericInputConfig.worldInput != null) {
                            Modifier.worldTextInputFocus(numericInputConfig.worldInput)
                        } else {
                            Modifier
                        },
                    )
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused) {
                            hadFocus = true
                        } else if (hadFocus) {
                            commitNumericDraft()
                        }
                    }
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type == KeyEventType.KeyDown && keyEvent.key == Key.Escape) {
                            editing = false
                            true
                        } else {
                            false
                        }
                    }
                    .then(numericFieldTestTag?.let { Modifier.testTag(it) } ?: Modifier)

                ThemedTextField(
                    value = draftText,
                    onValueChange = { next ->
                        draftText = AccessibleControlsDefaults.filterSliderNumericInput(next, numericInputConfig.mode)
                    },
                    accessibilityLabel = inputCd,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.labelMedium.copy(
                        textAlign = TextAlign.Center,
                        fontFeatureSettings = "tnum",
                    ),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (numericInputConfig.mode == SliderNumericInputMode.SIGNED_METERS_2M) {
                            KeyboardType.Decimal
                        } else {
                            KeyboardType.Number
                        },
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { commitNumericDraft() },
                    ),
                    modifier = baseFieldModifier,
                )
            } else {
                val editCd = stringResource(R.string.settings_outfits_appearance_edit_slider_value_cd, label)
                ThemedClickableSurface(
                    onClick = {
                        if (enabled) {
                            draftText = AccessibleControlsDefaults.formatSliderNumericInput(value, numericInputConfig.mode)
                            editing = true
                        }
                    },
                    enabled = enabled,
                    shape = MaterialTheme.shapes.medium,
                    color = cs.surfaceContainerHigh,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    modifier = Modifier
                        .defaultMinSize(
                            minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                            minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                        )
                        .semantics {
                            role = Role.Button
                            contentDescription = editCd
                            stateDescription = formattedValue
                        }
                        .then(valueChipTestTag?.let { Modifier.testTag(it) } ?: Modifier),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = chipDisplayText,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (onResetToBaseline != null) {
            ThemedEntityIconButton(
                icon = Icons.Filled.RestartAlt,
                actionLabel = stringResource(R.string.settings_outfits_appearance_reset_slider_action),
                entityName = label,
                onClick = {
                    editing = false
                    onResetToBaseline()
                },
                enabled = enabled,
                tint = if (enabled) cs.onSurfaceVariant else cs.onSurfaceVariant.copy(alpha = 0.38f),
                modifier = Modifier
                    .border(BorderStroke(1.dp, cs.outlineVariant), CircleShape)
                    .background(cs.surfaceContainerHigh, CircleShape)
                    .then(resetButtonTestTag?.let { Modifier.testTag(it) } ?: Modifier),
            )
        } else if (numericInputConfig != null) {
            Spacer(Modifier.size(AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT))
        }
    }
}

internal fun stepPrecisionSliderValue(
    current: Float,
    delta: Float,
    valueRange: ClosedFloatingPointRange<Float>,
): Float {
    val raw = (current + delta).coerceIn(valueRange.start, valueRange.endInclusive)
    // Snap cleanly to avoid IEEE-754 drift (e.g. 0.01f + 0.02f = 0.030000001f).
    val stepAbs = kotlin.math.abs(delta)
    if (stepAbs <= 0f) return raw
    val scaled = kotlin.math.round((raw - valueRange.start) / stepAbs) * stepAbs + valueRange.start
    return scaled.coerceIn(valueRange.start, valueRange.endInclusive)
}

@Composable
private fun SliderNumericEntryDialog(
    label: String,
    currentValue: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    inputScale: Float,
    worldInput: WorldInputController?,
    testTagPrefix: String?,
    onDismiss: () -> Unit,
    onConfirm: (Float) -> Unit,
) {
    val performHaptic = rememberHapticPerformer()
    val minDisplay = valueRange.start * inputScale
    val maxDisplay = valueRange.endInclusive * inputScale
    val maxDecimals = if (inputScale >= 100f || (maxDisplay - minDisplay) >= 20f) 0 else 2
    val initialText = remember(currentValue, inputScale) {
        LocaleFormatters.formatTrimmedDecimal((currentValue * inputScale).toDouble(), maxDecimals = maxDecimals)
    }
    var text by remember(initialText) { mutableStateOf(initialText) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val minText = LocaleFormatters.formatTrimmedDecimal(minDisplay.toDouble(), maxDecimals = maxDecimals)
    val maxText = LocaleFormatters.formatTrimmedDecimal(maxDisplay.toDouble(), maxDecimals = maxDecimals)
    val invalidError = stringResource(R.string.shell_slider_numeric_error_invalid)
    val rangeError = stringResource(R.string.shell_slider_numeric_error_range, minText, maxText)
    val inputTagModifier = if (testTagPrefix != null) {
        Modifier.testTag("${testTagPrefix}_numeric_input")
    } else {
        Modifier.testTag("slider_numeric_input")
    }
    val confirmTagModifier = if (testTagPrefix != null) {
        Modifier.testTag("${testTagPrefix}_numeric_confirm")
    } else {
        Modifier.testTag("slider_numeric_confirm")
    }

    ThemedDialog(
        title = stringResource(R.string.shell_slider_numeric_dialog_title, label),
        subtitle = stringResource(R.string.shell_slider_numeric_dialog_range, minText, maxText),
        onDismissRequest = onDismiss,
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier.defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT),
            ) {
                Text(stringResource(R.string.shell_cancel_action))
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = {
                    val parsed = text.trim().replace(',', '.').toFloatOrNull()
                    when {
                        parsed == null || parsed.isNaN() || parsed.isInfinite() -> {
                            errorMessage = invalidError
                            performHaptic(HapticEffect.REJECT)
                        }

                        parsed < minDisplay - 1e-4f || parsed > maxDisplay + 1e-4f -> {
                            errorMessage = rangeError
                            performHaptic(HapticEffect.REJECT)
                        }

                        else -> {
                            val internalValue = (parsed / inputScale).coerceIn(
                                valueRange.start,
                                valueRange.endInclusive,
                            )
                            onConfirm(internalValue)
                        }
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
                    .then(confirmTagModifier),
            ) {
                Text(stringResource(R.string.shell_apply_action))
            }
        },
    ) {
        ThemedTextField(
            value = text,
            onValueChange = {
                text = it
                if (errorMessage != null) errorMessage = null
            },
            label = { Text(stringResource(R.string.shell_slider_numeric_dialog_label)) },
            singleLine = true,
            isError = errorMessage != null,
            supportingText = errorMessage?.let { err -> { Text(err) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier
                .fillMaxWidth()
                .then(if (worldInput != null) Modifier.worldTextInputFocus(worldInput) else Modifier)
                .then(inputTagModifier),
        )
    }
}

/**
 * Shared 48dp Undo and Redo icon buttons for [ThemedToolPanel] `headerActions` across
 * Avatar Poser Studio, Body Shape Studio, and Build Studio.
 */
@Composable
fun ThemedUndoRedoHeaderActions(
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    undoTestTag: String,
    redoTestTag: String,
    modifier: Modifier = Modifier,
) {
    val performHaptic = rememberHapticPerformer()
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedIconButton(
            onClick = {
                performHaptic(HapticEffect.CHIP_TAP)
                onUndo()
            },
            enabled = canUndo,
            modifier = Modifier
                .defaultMinSize(
                    minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                    minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                )
                .testTag(undoTestTag),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Undo,
                contentDescription = stringResource(R.string.shell_undo_action),
            )
        }
        ThemedIconButton(
            onClick = {
                performHaptic(HapticEffect.CHIP_TAP)
                onRedo()
            },
            enabled = canRedo,
            modifier = Modifier
                .defaultMinSize(
                    minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                    minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                )
                .testTag(redoTestTag),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Redo,
                contentDescription = stringResource(R.string.shell_redo_action),
            )
        }
    }
}

/**
 * Accessible >= 48.dp icon button whose `contentDescription` starts with [actionLabel] followed by
 * [entityName] so repeated row icons are uniquely identified by TalkBack and Voice Access
 * (WCAG 2.2 SC 2.4.6, 2.5.3).
 */
@Composable
fun ThemedEntityIconButton(
    icon: ImageVector,
    actionLabel: String,
    entityName: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
    iconSize: Dp = 20.dp,
    fallbackEntity: String = "",
    playInteractionSound: Boolean = true,
) {
    val spokenLabel = AccessibleControlsDefaults.formatEntityActionLabel(
        action = actionLabel,
        entity = entityName,
        fallbackEntity = fallbackEntity,
    )
    ThemedIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(
            minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
            minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
        ),
        playInteractionSound = playInteractionSound,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = spokenLabel,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

/**
 * Accessible >= 48.dp text/action button whose accessible name starts with the exact visible
 * [actionLabel] followed by [entityName] (WCAG 2.2 SC 2.4.6, 2.5.3).
 */
@Composable
fun ThemedEntityActionButton(
    actionLabel: String,
    entityName: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: EntityActionButtonStyle = EntityActionButtonStyle.OUTLINED,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    colors: ButtonColors? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    fallbackEntity: String = "",
) {
    val spokenLabel = AccessibleControlsDefaults.formatEntityActionLabel(
        action = actionLabel,
        entity = entityName,
        fallbackEntity = fallbackEntity,
    )
    val buttonModifier = modifier
        .defaultMinSize(
            minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
            minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
        )
        .semantics(mergeDescendants = true) {
            contentDescription = spokenLabel
        }
    val buttonContent: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = actionLabel,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
    val variant = when (style) {
        EntityActionButtonStyle.FILLED -> ThemedButtonVariant.PRIMARY
        EntityActionButtonStyle.TONAL -> ThemedButtonVariant.TONAL
        EntityActionButtonStyle.OUTLINED -> ThemedButtonVariant.OUTLINED
        EntityActionButtonStyle.TEXT -> ThemedButtonVariant.TEXT
    }
    ThemedButton(
        onClick = onClick,
        modifier = buttonModifier,
        variant = variant,
        enabled = enabled,
        colors = colors,
        contentPadding = contentPadding,
        content = buttonContent,
    )
}

/**
 * Accessible >= 48.dp entity-qualified [ThemedChip] with a non-color check indicator when selected
 * and an accessible name starting with [label] followed by [entityName] (WCAG 2.2 SC 1.4.1, 2.4.6, 2.5.3).
 */
@Composable
fun ThemedEntityFilterChip(
    label: String,
    entityName: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showSelectedCheck: Boolean = true,
    fallbackEntity: String = "",
) {
    val spokenLabel = AccessibleControlsDefaults.formatEntityActionLabel(
        action = label,
        entity = entityName,
        fallbackEntity = fallbackEntity,
    )
    ThemedChip(
        onClick = onClick,
        label = {
            Text(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics {},
            )
        },
        modifier = modifier
            .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
            .semantics(mergeDescendants = true) {
                contentDescription = spokenLabel
            },
        selected = selected,
        enabled = enabled,
        leadingIcon = if (selected && showSelectedCheck) {
            {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        } else {
            null
        },
    )
}

/**
 * Non-color status pill combining a contrast-verified border, optional icon, text label, and
 * programmatic `stateDescription` semantics (WCAG 2.2 SC 1.4.1, 4.1.2, G14, G182, G207).
 */
@Composable
fun ThemedStatusBadge(
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: StatusBadgeTone = StatusBadgeTone.NEUTRAL,
    stateDescriptionText: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val colors = AccessibleControlsDefaults.resolveStatusBadgeColors(
        tone = tone,
        surface = cs.surface,
        surfaceVariant = cs.surfaceVariant,
        onSurface = cs.onSurface,
        onSurfaceVariant = cs.onSurfaceVariant,
        primary = cs.primary,
        error = cs.error,
        ok = lp.ok,
        warn = lp.warn,
        outlineVariant = cs.outlineVariant,
    )
    Surface(
        modifier = modifier.semantics(
            mergeDescendants = true,
            properties = AccessibleControlsDefaults.buildStatusSemantics(
                label = label,
                state = stateDescriptionText ?: label,
            ),
        ),
        shape = LocalLinkpointLook.current.badgeShape,
        color = colors.containerColor,
        border = BorderStroke(1.dp, colors.borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.iconTint,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textTint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Pure, JVM-testable accessibility and keyboard-hold helper for [ThemedHoldActionButton]
 * (WCAG 2.2 SC 2.1.1 Keyboard, SC 2.4.7 Focus Visible, SC 4.1.2 Name, Role, Value).
 */
object HoldActionAccessibility {
    val ACTIVATION_KEYS: Set<Key> = setOf(
        Key.Enter,
        Key.NumPadEnter,
        Key.Spacebar,
        Key.DirectionCenter,
    )

    fun isActivationKey(key: Key): Boolean = key in ACTIVATION_KEYS

    /**
     * Handles press-and-hold key events on a focused hold-action control.
     * - Consumes `KeyDown` for activation keys, invoking [onHoldStart] on the initial press (ignoring repeats).
     * - Consumes `KeyUp` for activation keys, invoking [onHoldEnd] when [active] is `true`.
     * - Returns `false` for non-activation keys so focus navigation (Tab, arrows, Escape) works normally.
     */
    fun handleHoldKeyEvent(
        key: Key,
        type: KeyEventType,
        active: Boolean,
        onHoldStart: () -> Unit,
        onHoldEnd: () -> Unit,
    ): Boolean {
        if (!isActivationKey(key)) return false
        return when (type) {
            KeyEventType.KeyDown -> {
                if (!active) {
                    onHoldStart()
                }
                true
            }

            KeyEventType.KeyUp -> {
                if (active) {
                    onHoldEnd()
                }
                true
            }

            else -> false
        }
    }

    /**
     * Releases any keyboard-held action immediately when the control loses focus so active states
     * never stick across focus transfers or dialog openings.
     */
    fun handleFocusChanged(
        isFocused: Boolean,
        keyboardHeld: Boolean,
        onRelease: () -> Unit,
    ) {
        if (!isFocused && keyboardHeld) {
            onRelease()
        }
    }

    /**
     * Builds programmatic button semantics (`Role.Button`, `contentDescription`, `stateDescription`,
     * and TalkBack/Switch `onClick` fallback) for [ThemedHoldActionButton].
     */
    fun buildHoldActionSemantics(
        contentDescription: String,
        stateDescription: String,
        onAccessibleActivate: () -> Unit,
        clickLabel: String = contentDescription,
    ): SemanticsPropertyReceiver.() -> Unit = {
        role = Role.Button
        this.contentDescription = contentDescription
        this.stateDescription = stateDescription
        onClick(label = clickLabel) {
            onAccessibleActivate()
            true
        }
    }

    /**
     * Resolves a WCAG 2.2 AA (`>= 3.0:1`) contrast-verified focus indicator color against the
     * surrounding [surface] (paired with a surface-colored separation halo per WCAG 2.2 G195).
     */
    fun resolveFocusIndicatorColor(
        preferredFocusColor: Color,
        surface: Color,
    ): Color = ColorContrast.ensureMinContrast(
        fg = preferredFocusColor.copy(alpha = 1f),
        bg = surface.copy(alpha = 1f),
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )
}

/**
 * Shared accessible press-and-hold action button supporting:
 * 1. Touch press-and-hold (`pointerInput` down -> up/cancel with guaranteed release).
 * 2. Keyboard and D-pad press-and-hold (`focusable`, `onKeyEvent` on Enter/NumPadEnter/Space/D-pad Center,
 *    and automatic release on focus loss or composition disposal).
 * 3. Assistive activation (`semantics(mergeDescendants = true)` with `Role.Button`, `contentDescription`,
 *    `stateDescription`, and `onClick` fallback for TalkBack and single-switch users).
 * 4. Contrast-verified visible keyboard focus indicator using [LocalLinkpointLook] and [LocalLinkpointLayout].
 */
@Composable
fun ThemedHoldActionButton(
    active: Boolean,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onAccessibleActivate: () -> Unit,
    contentDescription: String,
    stateDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = LocalLinkpointLook.current.chipShape,
    containerColor: Color = if (active) {
        LocalLinkpointLook.current.primaryButtonContainer
    } else {
        LocalLinkpointLook.current.tonalButtonContainer
    },
    contentColor: Color = if (active) {
        LocalLinkpointLook.current.primaryButtonContent
    } else {
        LocalLinkpointLook.current.tonalButtonContent
    },
    border: BorderStroke? = null,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = 0.dp,
    pointerInputKey: Any? = Unit,
    clickLabel: String = contentDescription,
    playInteractionSound: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val performUiAudio = rememberUiAudioPerformer()
    val interactionSource = remember { MutableInteractionSource() }
    var keyboardHeld by remember { mutableStateOf(false) }
    var pointerHeld by remember { mutableStateOf(false) }

    val currentActive by rememberUpdatedState(active)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentPlayInteractionSound by rememberUpdatedState(playInteractionSound)
    val currentPerformUiAudio by rememberUpdatedState(performUiAudio)
    val currentOnHoldStart by rememberUpdatedState(onHoldStart)
    val currentOnHoldEnd by rememberUpdatedState(onHoldEnd)
    val currentOnAccessibleActivate by rememberUpdatedState(onAccessibleActivate)

    DisposableEffect(Unit) {
        onDispose {
            if (keyboardHeld || pointerHeld || currentActive) {
                keyboardHeld = false
                pointerHeld = false
                currentOnHoldEnd()
            }
        }
    }

    CompositionLocalProvider(LocalFocusRingShape provides shape) {
        Surface(
            shape = shape,
            color = containerColor,
            contentColor = contentColor,
            border = border,
            tonalElevation = tonalElevation,
            shadowElevation = shadowElevation,
            modifier = modifier
                .defaultMinSize(
                    minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                    minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                )
                .indication(interactionSource = interactionSource, indication = LocalIndication.current)
                .onFocusChanged { focusState ->
                    HoldActionAccessibility.handleFocusChanged(
                        isFocused = focusState.isFocused,
                        keyboardHeld = keyboardHeld,
                        onRelease = {
                            keyboardHeld = false
                            currentOnHoldEnd()
                        },
                    )
                }
                .focusable(enabled = enabled, interactionSource = interactionSource)
                .onKeyEvent { event ->
                    if (!currentEnabled) {
                        false
                    } else {
                        HoldActionAccessibility.handleHoldKeyEvent(
                            key = event.key,
                            type = event.type,
                            active = keyboardHeld,
                            onHoldStart = {
                                keyboardHeld = true
                                if (currentPlayInteractionSound) {
                                    currentPerformUiAudio(UiInteractionSound.BUTTON_TAP)
                                }
                                currentOnHoldStart()
                            },
                            onHoldEnd = {
                                keyboardHeld = false
                                currentOnHoldEnd()
                            },
                        )
                    }
                }
                .semantics(
                    mergeDescendants = true,
                    properties = HoldActionAccessibility.buildHoldActionSemantics(
                        contentDescription = contentDescription,
                        stateDescription = stateDescription,
                        onAccessibleActivate = {
                            if (currentEnabled) {
                                if (currentPlayInteractionSound) {
                                    currentPerformUiAudio(UiInteractionSound.BUTTON_TAP)
                                }
                                currentOnAccessibleActivate()
                            }
                        },
                        clickLabel = clickLabel,
                    ),
                )
                .pointerInput(pointerInputKey) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        if (!currentEnabled) return@awaitEachGesture
                        pointerHeld = true
                        if (currentPlayInteractionSound) {
                            currentPerformUiAudio(UiInteractionSound.BUTTON_TAP)
                        }
                        currentOnHoldStart()
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                change.consume()
                                if (!change.pressed) {
                                    break
                                }
                            }
                        } finally {
                            pointerHeld = false
                            currentOnHoldEnd()
                        }
                    }
                },
        ) {
            Box(
                contentAlignment = Alignment.Center,
                content = content,
            )
        }
    }
}
