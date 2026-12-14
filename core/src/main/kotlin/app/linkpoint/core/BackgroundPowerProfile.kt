package app.linkpoint.core

import app.linkpoint.core.net.Messages

/**
 * Centralized power profile driven by [ViewerSession.agentPaused] so network throttling,
 * InterestList draw-distance clamping, avatar asset prefetching, spatial audio ticks, and
 * AO stand-cycling transition together between foreground and background-paused states.
 *
 * Kept free of Android framework dependencies so it can be unit-tested directly in `:core`.
 */
data class BackgroundPowerProfile(
    val isBackgroundPaused: Boolean,
    val throttleBps: List<Float>,
    val maxFarMeters: Float?,
    val avatarPrefetchEnabled: Boolean,
    val aoStandCycleEnabled: Boolean,
    val spatialAudioTickEnabled: Boolean,
    val backgroundVoiceSpatialTickMs: Long,
) {
    /**
     * Clamp [drawDistanceMeters] to [maxFarMeters] when a ceiling is active, without mutating
     * the caller's configured draw distance.
     */
    fun clampFarMeters(drawDistanceMeters: Float): Float {
        val ceiling = maxFarMeters ?: return drawDistanceMeters
        return minOf(drawDistanceMeters, ceiling)
    }

    companion object {
        /** Draw-distance ceiling (meters) advertised in `AgentUpdate.Far` during background pause. */
        const val BACKGROUND_MAX_FAR_METERS: Float = 32f

        /** Low-overhead spatial voice update interval (ms) while background-paused on an active voice call. */
        const val BACKGROUND_VOICE_SPATIAL_TICK_MS: Long = 500L

        /** Full foreground profile: standard bandwidth, uncapped draw distance, all background loops active. */
        val FOREGROUND = BackgroundPowerProfile(
            isBackgroundPaused = false,
            throttleBps = Messages.DEFAULT_THROTTLE,
            maxFarMeters = null,
            avatarPrefetchEnabled = true,
            aoStandCycleEnabled = true,
            spatialAudioTickEnabled = true,
            backgroundVoiceSpatialTickMs = BACKGROUND_VOICE_SPATIAL_TICK_MS,
        )

        /** Low-power background-paused profile: throttled bandwidth, clamped draw distance, prefetch/audio/AO suspended. */
        val BACKGROUND_PAUSED = BackgroundPowerProfile(
            isBackgroundPaused = true,
            throttleBps = Messages.BACKGROUND_THROTTLE,
            maxFarMeters = BACKGROUND_MAX_FAR_METERS,
            avatarPrefetchEnabled = false,
            aoStandCycleEnabled = false,
            spatialAudioTickEnabled = false,
            backgroundVoiceSpatialTickMs = BACKGROUND_VOICE_SPATIAL_TICK_MS,
        )

        /** Resolve the canonical [BackgroundPowerProfile] for a given [agentPaused] state. */
        fun forPausedState(agentPaused: Boolean): BackgroundPowerProfile = if (agentPaused) BACKGROUND_PAUSED else FOREGROUND
    }
}
