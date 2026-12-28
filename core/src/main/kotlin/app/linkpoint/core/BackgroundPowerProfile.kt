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
    val idleAgentUpdateIntervalMs: Long,
    val watchdogIntervalMs: Long,
    val circuitPingSilenceMs: Long,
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

        /** Idle `AgentUpdate` interval (ms) while foregrounded. */
        const val FOREGROUND_IDLE_AGENT_UPDATE_INTERVAL_MS: Long = 1_000L

        /**
         * Paused `AgentUpdate` interval (ms) while backgrounded: exceeds LTE/5G RRC inactivity
         * timers (typically 5–11s) so the cellular radio can enter idle dormancy, while staying
         * strictly below 30s UDP NAT binding lower bounds and the 60s silence timeout.
         */
        const val BACKGROUND_IDLE_AGENT_UPDATE_INTERVAL_MS: Long = 25_000L

        /** Session `watchdog()` polling interval (ms) while foregrounded. */
        const val FOREGROUND_WATCHDOG_INTERVAL_MS: Long = 5_000L

        /** Session `watchdog()` polling interval (ms) while background-paused. */
        const val BACKGROUND_WATCHDOG_INTERVAL_MS: Long = 25_000L

        /** `Circuit` inactivity silence window (ms) before probing `StartPingCheck` while foregrounded. */
        const val FOREGROUND_CIRCUIT_PING_SILENCE_MS: Long = 10_000L

        /**
         * `Circuit` inactivity silence window (ms) before probing `StartPingCheck` while
         * background-paused. With 3 retries at 5s `pingTimeoutMs`, circuit timeout still triggers
         * at 40s — strictly within the 60s `silenceTimeoutMs`.
         */
        const val BACKGROUND_CIRCUIT_PING_SILENCE_MS: Long = 25_000L

        /** Full foreground profile: standard bandwidth, uncapped draw distance, all background loops active. */
        val FOREGROUND = BackgroundPowerProfile(
            isBackgroundPaused = false,
            throttleBps = Messages.DEFAULT_THROTTLE,
            maxFarMeters = null,
            avatarPrefetchEnabled = true,
            aoStandCycleEnabled = true,
            spatialAudioTickEnabled = true,
            backgroundVoiceSpatialTickMs = BACKGROUND_VOICE_SPATIAL_TICK_MS,
            idleAgentUpdateIntervalMs = FOREGROUND_IDLE_AGENT_UPDATE_INTERVAL_MS,
            watchdogIntervalMs = FOREGROUND_WATCHDOG_INTERVAL_MS,
            circuitPingSilenceMs = FOREGROUND_CIRCUIT_PING_SILENCE_MS,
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
            idleAgentUpdateIntervalMs = BACKGROUND_IDLE_AGENT_UPDATE_INTERVAL_MS,
            watchdogIntervalMs = BACKGROUND_WATCHDOG_INTERVAL_MS,
            circuitPingSilenceMs = BACKGROUND_CIRCUIT_PING_SILENCE_MS,
        )

        /** Resolve the canonical [BackgroundPowerProfile] for a given [agentPaused] state. */
        fun forPausedState(agentPaused: Boolean): BackgroundPowerProfile = if (agentPaused) BACKGROUND_PAUSED else FOREGROUND
    }
}
