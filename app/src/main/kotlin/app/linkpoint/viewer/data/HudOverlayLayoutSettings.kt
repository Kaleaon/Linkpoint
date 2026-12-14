package app.linkpoint.viewer.data

import app.linkpoint.core.scene.HudLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Curated edge-padding presets for repositioning HUD overlays inward from screen edges,
 * notches, curved display bezels, and bottom controls.
 */
enum class HudOverlayPaddingPreset(
    val key: String,
    val horizontalPadding: Float,
    val topPadding: Float,
    val bottomPadding: Float,
) {
    NONE(
        key = "none",
        horizontalPadding = 0f,
        topPadding = 0f,
        bottomPadding = 0f,
    ),
    COMPACT(
        key = "compact",
        horizontalPadding = 0.04f,
        topPadding = 0.06f,
        bottomPadding = 0.08f,
    ),
    COMFORTABLE(
        key = "comfortable",
        horizontalPadding = 0.08f,
        topPadding = 0.12f,
        bottomPadding = 0.16f,
    ),
    SAFE_INSET(
        key = "safe_inset",
        horizontalPadding = 0.14f,
        topPadding = 0.18f,
        bottomPadding = 0.22f,
    ),
    ;

    companion object {
        fun fromKey(key: String?): HudOverlayPaddingPreset? =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) }
    }
}

/**
 * Persisted global HUD overlay scaling and edge-padding settings applied consistently to:
 * - Worn Second Life 3D HUD attachments (Filament + OpenGL ES renderers, ray picking, and TalkBack bounds).
 * - 2D World cockpit HUD overlay insets (bounded safely to protect touch targets and layout gutters).
 */
data class HudOverlayLayoutSettings(
    val globalScale: Float = DEFAULT_GLOBAL_SCALE,
    val horizontalPadding: Float = DEFAULT_PADDING,
    val topPadding: Float = DEFAULT_PADDING,
    val bottomPadding: Float = DEFAULT_PADDING,
) {
    /** Returns a copy with all fields validated and clamped within safe bounds. */
    fun normalized(): HudOverlayLayoutSettings = HudOverlayLayoutSettings(
        globalScale = if (globalScale.isFinite()) {
            globalScale.coerceIn(MIN_GLOBAL_SCALE, MAX_GLOBAL_SCALE)
        } else {
            DEFAULT_GLOBAL_SCALE
        },
        horizontalPadding = clampPadding(horizontalPadding),
        topPadding = clampPadding(topPadding),
        bottomPadding = clampPadding(bottomPadding),
    )

    val isDefault: Boolean
        get() = abs(globalScale - DEFAULT_GLOBAL_SCALE) < EPSILON &&
            horizontalPadding < EPSILON &&
            topPadding < EPSILON &&
            bottomPadding < EPSILON

    val globalScalePercent: Int
        get() = (normalized().globalScale * 100f).roundToInt()

    val horizontalPaddingPercent: Int
        get() = (normalized().horizontalPadding * 100f).roundToInt()

    val topPaddingPercent: Int
        get() = (normalized().topPadding * 100f).roundToInt()

    val bottomPaddingPercent: Int
        get() = (normalized().bottomPadding * 100f).roundToInt()

    /** Extra dp inset applied to 2D WorldScreen cockpit overlays along left/right edges (0..24dp). */
    val overlayExtraHorizontalInsetDp: Int
        get() = (normalized().horizontalPadding * OVERLAY_DP_MULTIPLIER).roundToInt()

    /** Extra dp inset applied to 2D WorldScreen top HUD overlays (0..24dp). */
    val overlayExtraTopInsetDp: Int
        get() = (normalized().topPadding * OVERLAY_DP_MULTIPLIER).roundToInt()

    /** Extra dp inset applied to 2D WorldScreen bottom HUD overlays (0..24dp). */
    val overlayExtraBottomInsetDp: Int
        get() = (normalized().bottomPadding * OVERLAY_DP_MULTIPLIER).roundToInt()

    /** Returns the matching [HudOverlayPaddingPreset], or `null` when custom slider values are active. */
    fun matchingPreset(): HudOverlayPaddingPreset? {
        val n = normalized()
        return HudOverlayPaddingPreset.entries.firstOrNull { preset ->
            abs(n.horizontalPadding - preset.horizontalPadding) <= PRESET_MATCH_TOLERANCE &&
                abs(n.topPadding - preset.topPadding) <= PRESET_MATCH_TOLERANCE &&
                abs(n.bottomPadding - preset.bottomPadding) <= PRESET_MATCH_TOLERANCE
        }
    }

    fun withPreset(preset: HudOverlayPaddingPreset): HudOverlayLayoutSettings = copy(
        horizontalPadding = preset.horizontalPadding,
        topPadding = preset.topPadding,
        bottomPadding = preset.bottomPadding,
    ).normalized()

    companion object {
        const val DEFAULT_GLOBAL_SCALE = 1.0f
        const val MIN_GLOBAL_SCALE = 0.50f
        const val MAX_GLOBAL_SCALE = 1.75f
        const val DEFAULT_PADDING = 0f
        const val MAX_PADDING = 0.30f
        private const val OVERLAY_DP_MULTIPLIER = 80f
        private const val EPSILON = 0.001f
        private const val PRESET_MATCH_TOLERANCE = 0.006f

        val DEFAULT = HudOverlayLayoutSettings()

        private fun clampPadding(value: Float): Float =
            if (value.isFinite()) {
                value.coerceIn(0f, minOf(MAX_PADDING, HudLayout.MAX_EDGE_PADDING))
            } else {
                DEFAULT_PADDING
            }
    }
}
