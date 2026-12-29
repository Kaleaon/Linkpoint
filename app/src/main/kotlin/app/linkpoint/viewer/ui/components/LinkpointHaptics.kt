package app.linkpoint.viewer.ui.components

import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import kotlin.math.roundToInt

/**
 * Semantic tactile feedback cues used across Linkpoint's 3D viewport, HUD controls,
 * and Settings screens. All cues dispatch through Android's system [View.performHapticFeedback]
 * pipeline so no `VIBRATE` permission is required and OS-level touch-feedback accessibility
 * settings are automatically respected.
 */
enum class HapticEffect {
    /** Switch or checkbox transitioned to ON. */
    TOGGLE_ON,

    /** Switch or checkbox transitioned to OFF. */
    TOGGLE_OFF,

    /** Radio option, preset pill, or segmented tab selected. */
    SELECTION_TICK,

    /** Discrete detent tick while scrubbing a stepped or continuous slider. */
    SLIDER_STEP,

    /** Compact HUD cockpit chip or toolbar pill tap. */
    CHIP_TAP,

    /** 3D viewport raycast picked an in-world object or avatar to inspect. */
    VIEWPORT_PICK,

    /** 3D viewport Quick-Touch dispatched directly to a scripted object face. */
    VIEWPORT_QUICK_TOUCH,

    /** Worn 3D HUD prim tapped inside the viewport. */
    HUD_TAP,

    /** D-pad movement, vertical flight, or single-pointer camera zoom tap/press. */
    MOVEMENT_PRESS,

    /** Two-finger pinch-zoom gesture engaged in the 3D viewport. */
    GESTURE_START,

    /** Explicit confirmation (snapshot saved, camera/HUD reset, preset saved). */
    CONFIRM,

    /** Rejected or failed action (snapshot failed, invalid input). */
    REJECT,
}

/**
 * CompositionLocal reflecting the user's "Tactile Haptic Feedback" preference from
 * Settings → Controls & Input (defaults to `true`).
 */
val LocalHapticsEnabled = staticCompositionLocalOf { true }

/**
 * Centralized, API-level-safe haptic feedback dispatcher.
 *
 * Uses Android's richer API 30 (`CONFIRM`, `REJECT`, `GESTURE_START`) and API 34
 * (`TOGGLE_ON`, `TOGGLE_OFF`, `SEGMENT_TICK`, `SEGMENT_FREQUENT_TICK`) constants when
 * available, degrading gracefully to API 26–compatible constants (`CONTEXT_CLICK`,
 * `CLOCK_TICK`, `VIRTUAL_KEY`, `KEYBOARD_TAP`, `LONG_PRESS`) on older devices.
 */
object LinkpointHaptics {
    // ABI-frozen AOSP HapticFeedbackConstants values for API 30+ / 34+ so resolution is
    // pure and JVM-testable across all API levels without triggering InlinedApi lint warnings.
    internal const val API30_GESTURE_START = 12
    internal const val API30_CONFIRM = 16
    internal const val API30_REJECT = 17
    internal const val API34_TOGGLE_ON = 21
    internal const val API34_TOGGLE_OFF = 22
    internal const val API34_SEGMENT_TICK = 26
    internal const val API34_SEGMENT_FREQUENT_TICK = 27

    /**
     * Resolves the richest Android [HapticFeedbackConstants] value for [effect] at [sdkInt].
     */
    fun resolveConstant(effect: HapticEffect, sdkInt: Int = Build.VERSION.SDK_INT): Int = when (effect) {
        HapticEffect.TOGGLE_ON ->
            if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                API34_TOGGLE_ON
            } else {
                HapticFeedbackConstants.CONTEXT_CLICK
            }

        HapticEffect.TOGGLE_OFF ->
            if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                API34_TOGGLE_OFF
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }

        HapticEffect.SELECTION_TICK ->
            if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                API34_SEGMENT_TICK
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }

        HapticEffect.SLIDER_STEP ->
            if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                API34_SEGMENT_FREQUENT_TICK
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }

        HapticEffect.CHIP_TAP -> HapticFeedbackConstants.CONTEXT_CLICK

        HapticEffect.VIEWPORT_PICK ->
            if (sdkInt >= Build.VERSION_CODES.R) {
                API30_CONFIRM
            } else {
                HapticFeedbackConstants.CONTEXT_CLICK
            }

        HapticEffect.VIEWPORT_QUICK_TOUCH -> HapticFeedbackConstants.CONTEXT_CLICK

        HapticEffect.HUD_TAP -> HapticFeedbackConstants.VIRTUAL_KEY

        HapticEffect.MOVEMENT_PRESS -> HapticFeedbackConstants.KEYBOARD_TAP

        HapticEffect.GESTURE_START ->
            if (sdkInt >= Build.VERSION_CODES.R) {
                API30_GESTURE_START
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }

        HapticEffect.CONFIRM ->
            if (sdkInt >= Build.VERSION_CODES.R) {
                API30_CONFIRM
            } else {
                HapticFeedbackConstants.CONTEXT_CLICK
            }

        HapticEffect.REJECT ->
            if (sdkInt >= Build.VERSION_CODES.R) {
                API30_REJECT
            } else {
                HapticFeedbackConstants.LONG_PRESS
            }
    }

    /**
     * Dispatches [effect] on [view] when [enabled] is `true`. Returns `true` if Android
     * accepted and performed the feedback, or `false` when disabled or [view] is null.
     */
    fun perform(
        view: View?,
        effect: HapticEffect,
        enabled: Boolean = true,
    ): Boolean {
        if (!enabled || view == null) return false
        return view.performHapticFeedback(resolveConstant(effect, Build.VERSION.SDK_INT))
    }

    /**
     * Convenience helper for boolean toggles (switches and checkboxes).
     */
    fun performToggle(
        view: View?,
        checked: Boolean,
        enabled: Boolean = true,
    ): Boolean = perform(
        view = view,
        effect = if (checked) HapticEffect.TOGGLE_ON else HapticEffect.TOGGLE_OFF,
        enabled = enabled,
    )
}

/**
 * Pure, JVM-testable detent tracker for sliders.
 *
 * - For stepped sliders (`steps > 0`, e.g., the 7-tier Second Life graphics quality slider
 *   with `steps = 5`), emits a crisp tick whenever the user crosses into a new discrete notch.
 * - For continuous sliders (`steps <= 0`), quantizes the range into [continuousDetents]
 *   buckets (default 20 = 5% steps) and rate-limits ticks to prevent excessive vibration
 *   during rapid scrubbing.
 */
class SliderHapticTracker(
    initialValue: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    private val continuousDetents: Int = DEFAULT_CONTINUOUS_DETENTS,
    private val steppedMinIntervalMs: Long = DEFAULT_STEPPED_INTERVAL_MS,
    private val continuousMinIntervalMs: Long = DEFAULT_CONTINUOUS_INTERVAL_MS,
) {
    private var lastBucket: Int = computeBucket(initialValue, valueRange, steps, continuousDetents)
    private var lastEmitMs: Long = Long.MIN_VALUE

    /**
     * Resynchronizes the tracked bucket without emitting feedback (e.g., when an external
     * preset button updates the slider value programmatically).
     */
    fun sync(value: Float, valueRange: ClosedFloatingPointRange<Float>, steps: Int) {
        lastBucket = computeBucket(value, valueRange, steps, continuousDetents)
    }

    /**
     * Evaluates a user-initiated slider change at [nowMs] and returns `true` when a tactile
     * detent tick should fire.
     */
    fun onUserValueChange(
        value: Float,
        valueRange: ClosedFloatingPointRange<Float>,
        steps: Int,
        nowMs: Long = SystemClock.uptimeMillis(),
    ): Boolean {
        val bucket = computeBucket(value, valueRange, steps, continuousDetents)
        if (bucket == lastBucket) return false
        lastBucket = bucket
        val minInterval = if (steps > 0) steppedMinIntervalMs else continuousMinIntervalMs
        if (lastEmitMs != Long.MIN_VALUE && (nowMs - lastEmitMs) < minInterval) {
            return false
        }
        lastEmitMs = nowMs
        return true
    }

    companion object {
        const val DEFAULT_CONTINUOUS_DETENTS = 20
        const val DEFAULT_STEPPED_INTERVAL_MS = 20L
        const val DEFAULT_CONTINUOUS_INTERVAL_MS = 40L

        fun computeBucket(
            value: Float,
            valueRange: ClosedFloatingPointRange<Float>,
            steps: Int,
            continuousDetents: Int = DEFAULT_CONTINUOUS_DETENTS,
        ): Int {
            val span = valueRange.endInclusive - valueRange.start
            if (span <= 0f) return 0
            val normalized = ((value - valueRange.start) / span).coerceIn(0f, 1f)
            val segments = if (steps > 0) steps + 1 else continuousDetents.coerceAtLeast(1)
            return (normalized * segments).roundToInt().coerceIn(0, segments)
        }
    }
}

/**
 * Returns a remembered callback that performs [HapticEffect] on the current Compose [LocalView]
 * when [LocalHapticsEnabled] is active.
 */
@Composable
fun rememberHapticPerformer(): (HapticEffect) -> Unit {
    val view = LocalView.current
    val enabled = LocalHapticsEnabled.current
    return remember(view, enabled) {
        { effect -> LinkpointHaptics.perform(view, effect, enabled) }
    }
}
