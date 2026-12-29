package app.linkpoint.core.scene

import app.linkpoint.core.DeviceTier

/**
 * Pure-JVM resolution ceiling mirror for viewport video recording.
 */
enum class VideoRecordingResolutionCap(
    val width: Int,
    val height: Int,
    val defaultBitrateBps: Int,
) {
    HD_720P(
        width = 1280,
        height = 720,
        defaultBitrateBps = 6_000_000,
    ),
    FHD_1080P(
        width = 1920,
        height = 1080,
        defaultBitrateBps = 12_000_000,
    ),
}

/**
 * Pure-JVM mirror of graded thermal pressure for video recording policy decisions.
 */
enum class VideoThermalLevel {
    NONE,
    ELEVATED,
    THROTTLING,
}

/**
 * Pure-JVM mirror of adaptive frame governor budget tiers for video recording policy decisions.
 */
enum class VideoBudgetTier {
    FULL,
    BALANCED,
    CONSERVE,
}

/**
 * Deterministic reason why viewport video recording is blocked by [VideoRecordingPolicy].
 */
enum class VideoPolicyBlockReason(val statusMessage: String) {
    CONSTRAINED_DEVICE("Video recording is disabled on constrained devices"),
    LOW_GRAPHICS_PRESET("Video recording is disabled on the Low graphics preset"),
    BATTERY_SAVER("Video recording is disabled while Battery Saver is active"),
    THERMAL_THROTTLING("Video recording is disabled while the device is thermally throttling"),
    CONSERVE_BUDGET("Video recording is disabled while the renderer is in Conserve mode"),
    GPU_OVERLOADED("Video recording is disabled while the GPU is overloaded"),
    INSUFFICIENT_STORAGE("Not enough free cache storage to start video recording"),
}

/**
 * Deterministic runtime trigger that stops an active viewport video recording session.
 */
enum class VideoPolicyStopTrigger {
    SEVERE_THERMAL,
    POWER_OR_THERMAL_POLICY,
    LOW_STORAGE,
    DURATION_LIMIT,
}

/**
 * Resolved viewport video recording policy decision for the current device, graphics preset,
 * power/thermal state, and adaptive governor tier.
 *
 * Pure-JVM model in `:core` with zero Android framework imports.
 */
data class VideoRecordingDecision(
    val allowed: Boolean,
    val blockReason: VideoPolicyBlockReason? = null,
    val maxResolution: VideoRecordingResolutionCap = VideoRecordingResolutionCap.HD_720P,
    val maxBitrateBps: Int = 0,
    val maxDurationMs: Long = 0L,
    val minFreeStorageBytes: Long = VideoRecordingPolicy.MIN_START_FREE_STORAGE_BYTES,
    val lowStorageStopFloorBytes: Long = VideoRecordingPolicy.MIN_ACTIVE_FREE_STORAGE_BYTES,
) {
    /** Clamp a requested resolution to [maxResolution]. */
    fun resolveResolution(requested: VideoRecordingResolutionCap): VideoRecordingResolutionCap = when {
        maxResolution == VideoRecordingResolutionCap.HD_720P &&
            requested == VideoRecordingResolutionCap.FHD_1080P -> VideoRecordingResolutionCap.HD_720P

        else -> requested
    }

    /** Resolve the effective encoder bitrate (bps) for [requestedResolution], clamped to [maxBitrateBps]. */
    fun resolveBitrateBps(requestedResolution: VideoRecordingResolutionCap): Int {
        if (!allowed || maxBitrateBps <= 0) return 0
        val effectiveRes = resolveResolution(requestedResolution)
        return minOf(effectiveRes.defaultBitrateBps, maxBitrateBps).coerceAtLeast(0)
    }
}

/**
 * Resolved viewport Instant Replay buffer policy decision for the current device, graphics
 * preset, power/thermal state, adaptive governor tier, and cache storage.
 *
 * Pure-JVM model in `:core` with zero Android framework imports.
 */
data class ReplayBufferDecision(
    val allowed: Boolean,
    val blockReason: VideoPolicyBlockReason? = null,
    val maxResolution: VideoRecordingResolutionCap = VideoRecordingResolutionCap.HD_720P,
    val maxBitrateBps: Int = 0,
    val maxBufferBytes: Long = 0L,
    val minWindowSeconds: Int = VideoRecordingPolicy.MIN_REPLAY_WINDOW_SECONDS,
    val maxWindowSeconds: Int = VideoRecordingPolicy.MAX_REPLAY_WINDOW_SECONDS,
    val defaultWindowSeconds: Int = VideoRecordingPolicy.DEFAULT_REPLAY_WINDOW_SECONDS,
    val minFreeStorageBytes: Long = VideoRecordingPolicy.MIN_START_FREE_STORAGE_BYTES,
    val lowStorageStopFloorBytes: Long = VideoRecordingPolicy.MIN_ACTIVE_FREE_STORAGE_BYTES,
) {
    /** Clamp a requested resolution to [maxResolution]. */
    fun resolveResolution(requested: VideoRecordingResolutionCap): VideoRecordingResolutionCap = when {
        maxResolution == VideoRecordingResolutionCap.HD_720P &&
            requested == VideoRecordingResolutionCap.FHD_1080P -> VideoRecordingResolutionCap.HD_720P

        else -> requested
    }

    /** Resolve the effective encoder bitrate (bps) for [requestedResolution], clamped to [maxBitrateBps]. */
    fun resolveBitrateBps(requestedResolution: VideoRecordingResolutionCap): Int {
        if (!allowed || maxBitrateBps <= 0) return 0
        val effectiveRes = resolveResolution(requestedResolution)
        return minOf(effectiveRes.defaultBitrateBps, maxBitrateBps).coerceAtLeast(0)
    }

    /** Clamp a requested replay window duration into `[minWindowSeconds, maxWindowSeconds]`. */
    fun clampWindowSeconds(requestedSeconds: Int): Int = requestedSeconds.coerceIn(minWindowSeconds, maxWindowSeconds)
}

/**
 * Shared pure-JVM load, thermal, storage, and duration policy for viewport video recording.
 */
object VideoRecordingPolicy {
    /** Graphics preset level corresponding to `GraphicsPreset.LOW`. */
    const val LOW_GRAPHICS_PRESET_LEVEL: Int = 0

    /** Maximum bitrate (bps) permitted under `FULL` budget and normal thermal headroom. */
    const val FULL_MAX_BITRATE_BPS: Int = 12_000_000

    /** Reduced bitrate ceiling (bps) under `BALANCED` budget or `ELEVATED` thermal pressure. */
    const val CAPPED_MAX_BITRATE_BPS: Int = 4_000_000

    /** Maximum clip duration (ms) under `FULL` budget and normal thermal headroom (3 minutes). */
    const val FULL_MAX_DURATION_MS: Long = 180_000L

    /** Reduced maximum clip duration (ms) under `BALANCED` budget or `ELEVATED` thermal pressure (1 minute). */
    const val CAPPED_MAX_DURATION_MS: Long = 60_000L

    /** Minimum free cache storage (bytes) required before starting a recording (128 MiB). */
    const val MIN_START_FREE_STORAGE_BYTES: Long = 128L * 1024L * 1024L

    /** Minimum free cache storage safety floor (bytes) during active recording (64 MiB). */
    const val MIN_ACTIVE_FREE_STORAGE_BYTES: Long = 64L * 1024L * 1024L

    /** Minimum configurable Instant Replay window duration in seconds. */
    const val MIN_REPLAY_WINDOW_SECONDS: Int = 10

    /** Maximum configurable Instant Replay window duration in seconds. */
    const val MAX_REPLAY_WINDOW_SECONDS: Int = 30

    /** Default Instant Replay window duration in seconds. */
    const val DEFAULT_REPLAY_WINDOW_SECONDS: Int = 15

    /** In-memory GOP ring buffer ceiling (bytes) under `FULL` budget and normal thermal headroom (32 MiB). */
    const val FULL_REPLAY_BUFFER_BYTES: Long = 32L * 1024L * 1024L

    /** In-memory GOP ring buffer ceiling (bytes) under `BALANCED` budget or `ELEVATED` thermal pressure (16 MiB). */
    const val BALANCED_REPLAY_BUFFER_BYTES: Long = 16L * 1024L * 1024L

    /**
     * Evaluate whether viewport video recording is permitted and compute resolution, bitrate,
     * duration, and storage ceilings.
     */
    fun evaluate(
        deviceTier: DeviceTier,
        graphicsPresetLevel: Int,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
        thermalLevel: VideoThermalLevel = VideoThermalLevel.NONE,
        budgetTier: VideoBudgetTier = VideoBudgetTier.FULL,
        availableStorageBytes: Long? = null,
    ): VideoRecordingDecision {
        val blockReason = evaluateBlockReason(
            deviceTier = deviceTier,
            graphicsPresetLevel = graphicsPresetLevel,
            powerPolicy = powerPolicy,
            thermalLevel = thermalLevel,
            budgetTier = budgetTier,
            availableStorageBytes = availableStorageBytes,
        )

        if (blockReason != null) {
            return VideoRecordingDecision(
                allowed = false,
                blockReason = blockReason,
                maxResolution = VideoRecordingResolutionCap.HD_720P,
                maxBitrateBps = 0,
                maxDurationMs = 0L,
                minFreeStorageBytes = MIN_START_FREE_STORAGE_BYTES,
                lowStorageStopFloorBytes = MIN_ACTIVE_FREE_STORAGE_BYTES,
            )
        }

        val capped = budgetTier == VideoBudgetTier.BALANCED || thermalLevel == VideoThermalLevel.ELEVATED
        return if (capped) {
            VideoRecordingDecision(
                allowed = true,
                blockReason = null,
                maxResolution = VideoRecordingResolutionCap.HD_720P,
                maxBitrateBps = CAPPED_MAX_BITRATE_BPS,
                maxDurationMs = CAPPED_MAX_DURATION_MS,
                minFreeStorageBytes = MIN_START_FREE_STORAGE_BYTES,
                lowStorageStopFloorBytes = MIN_ACTIVE_FREE_STORAGE_BYTES,
            )
        } else {
            VideoRecordingDecision(
                allowed = true,
                blockReason = null,
                maxResolution = VideoRecordingResolutionCap.FHD_1080P,
                maxBitrateBps = FULL_MAX_BITRATE_BPS,
                maxDurationMs = FULL_MAX_DURATION_MS,
                minFreeStorageBytes = MIN_START_FREE_STORAGE_BYTES,
                lowStorageStopFloorBytes = MIN_ACTIVE_FREE_STORAGE_BYTES,
            )
        }
    }

    /**
     * Evaluate whether armed Instant Replay buffering is permitted and compute its resolution,
     * bitrate, memory ring-buffer ceiling, and storage gates.
     *
     * Blocks on `CONSTRAINED` devices, `LOW` graphics preset, Battery Saver, `THERMAL_THROTTLING`,
     * `CONSERVE` budget, GPU overload, or insufficient cache storage. Caps armed capture to
     * 720p @ 4 Mbps and 16 MiB RAM under `BALANCED` budget or `ELEVATED` thermal pressure, and
     * allows up to 1080p @ 12 Mbps and 32 MiB RAM under `FULL` budget and normal thermal headroom.
     */
    fun evaluateReplay(
        deviceTier: DeviceTier,
        graphicsPresetLevel: Int,
        powerPolicy: FilamentPowerLoadPolicy = FilamentPowerLoadPolicy(),
        thermalLevel: VideoThermalLevel = VideoThermalLevel.NONE,
        budgetTier: VideoBudgetTier = VideoBudgetTier.FULL,
        availableStorageBytes: Long? = null,
    ): ReplayBufferDecision {
        val blockReason = evaluateBlockReason(
            deviceTier = deviceTier,
            graphicsPresetLevel = graphicsPresetLevel,
            powerPolicy = powerPolicy,
            thermalLevel = thermalLevel,
            budgetTier = budgetTier,
            availableStorageBytes = availableStorageBytes,
        )

        if (blockReason != null) {
            return ReplayBufferDecision(
                allowed = false,
                blockReason = blockReason,
                maxResolution = VideoRecordingResolutionCap.HD_720P,
                maxBitrateBps = 0,
                maxBufferBytes = 0L,
                minFreeStorageBytes = MIN_START_FREE_STORAGE_BYTES,
                lowStorageStopFloorBytes = MIN_ACTIVE_FREE_STORAGE_BYTES,
            )
        }

        val capped = budgetTier == VideoBudgetTier.BALANCED || thermalLevel == VideoThermalLevel.ELEVATED
        return if (capped) {
            ReplayBufferDecision(
                allowed = true,
                blockReason = null,
                maxResolution = VideoRecordingResolutionCap.HD_720P,
                maxBitrateBps = CAPPED_MAX_BITRATE_BPS,
                maxBufferBytes = BALANCED_REPLAY_BUFFER_BYTES,
                minFreeStorageBytes = MIN_START_FREE_STORAGE_BYTES,
                lowStorageStopFloorBytes = MIN_ACTIVE_FREE_STORAGE_BYTES,
            )
        } else {
            ReplayBufferDecision(
                allowed = true,
                blockReason = null,
                maxResolution = VideoRecordingResolutionCap.FHD_1080P,
                maxBitrateBps = FULL_MAX_BITRATE_BPS,
                maxBufferBytes = FULL_REPLAY_BUFFER_BYTES,
                minFreeStorageBytes = MIN_START_FREE_STORAGE_BYTES,
                lowStorageStopFloorBytes = MIN_ACTIVE_FREE_STORAGE_BYTES,
            )
        }
    }

    private fun evaluateBlockReason(
        deviceTier: DeviceTier,
        graphicsPresetLevel: Int,
        powerPolicy: FilamentPowerLoadPolicy,
        thermalLevel: VideoThermalLevel,
        budgetTier: VideoBudgetTier,
        availableStorageBytes: Long?,
    ): VideoPolicyBlockReason? = when {
        deviceTier == DeviceTier.CONSTRAINED -> VideoPolicyBlockReason.CONSTRAINED_DEVICE

        graphicsPresetLevel <= LOW_GRAPHICS_PRESET_LEVEL -> VideoPolicyBlockReason.LOW_GRAPHICS_PRESET

        powerPolicy.batterySaverEnabled -> VideoPolicyBlockReason.BATTERY_SAVER

        thermalLevel == VideoThermalLevel.THROTTLING ||
            (thermalLevel != VideoThermalLevel.ELEVATED && powerPolicy.thermalThrottling) ->
            VideoPolicyBlockReason.THERMAL_THROTTLING

        budgetTier == VideoBudgetTier.CONSERVE || powerPolicy.conserveMode ->
            VideoPolicyBlockReason.CONSERVE_BUDGET

        powerPolicy.gpuOverloaded -> VideoPolicyBlockReason.GPU_OVERLOADED

        availableStorageBytes != null && availableStorageBytes < MIN_START_FREE_STORAGE_BYTES ->
            VideoPolicyBlockReason.INSUFFICIENT_STORAGE

        else -> null
    }

    /**
     * Evaluate whether an armed Instant Replay buffer must disarm automatically due to severe
     * thermal state, disallowed power/thermal/budget policy, live resolution/bitrate/memory caps
     * dropping below active armed settings, or low cache storage.
     */
    fun evaluateActiveReplayDisarmReason(
        decision: ReplayBufferDecision,
        availableStorageBytes: Long? = null,
        isSevereThermal: Boolean = false,
        lowStorageStopFloorBytes: Long = decision.lowStorageStopFloorBytes,
        activeResolution: VideoRecordingResolutionCap? = null,
        activeBitrateBps: Int = 0,
        activeBufferMaxBytes: Long = 0L,
    ): VideoPolicyStopTrigger? {
        if (isSevereThermal) return VideoPolicyStopTrigger.SEVERE_THERMAL
        if (!decision.allowed) {
            return if (decision.blockReason == VideoPolicyBlockReason.INSUFFICIENT_STORAGE) {
                VideoPolicyStopTrigger.LOW_STORAGE
            } else {
                VideoPolicyStopTrigger.POWER_OR_THERMAL_POLICY
            }
        }
        val exceedsResolution = activeResolution != null &&
            (
                activeResolution.width > decision.maxResolution.width ||
                    activeResolution.height > decision.maxResolution.height
                )
        val exceedsBitrate = activeBitrateBps > 0 &&
            decision.maxBitrateBps > 0 &&
            activeBitrateBps > decision.maxBitrateBps
        val exceedsBufferCeiling = activeBufferMaxBytes > 0L &&
            decision.maxBufferBytes > 0L &&
            activeBufferMaxBytes > decision.maxBufferBytes
        if (exceedsResolution || exceedsBitrate || exceedsBufferCeiling) {
            return VideoPolicyStopTrigger.POWER_OR_THERMAL_POLICY
        }
        if (availableStorageBytes != null && availableStorageBytes < lowStorageStopFloorBytes) {
            return VideoPolicyStopTrigger.LOW_STORAGE
        }
        return null
    }

    /**
     * Evaluate whether an in-progress recording must stop automatically due to severe thermal
     * state, disallowed runtime power/thermal/budget policy, live resolution or bitrate caps
     * dropping below active encoder settings, low cache storage, or elapsed clip duration limit.
     */
    fun evaluateActiveStopReason(
        decision: VideoRecordingDecision,
        activeMaxDurationMs: Long,
        elapsedMs: Long,
        availableStorageBytes: Long? = null,
        isSevereThermal: Boolean = false,
        lowStorageStopFloorBytes: Long = decision.lowStorageStopFloorBytes,
        activeResolution: VideoRecordingResolutionCap? = null,
        activeBitrateBps: Int = 0,
    ): VideoPolicyStopTrigger? {
        if (isSevereThermal) return VideoPolicyStopTrigger.SEVERE_THERMAL
        if (!decision.allowed) {
            return if (decision.blockReason == VideoPolicyBlockReason.INSUFFICIENT_STORAGE) {
                VideoPolicyStopTrigger.LOW_STORAGE
            } else {
                VideoPolicyStopTrigger.POWER_OR_THERMAL_POLICY
            }
        }
        val exceedsResolution = activeResolution != null &&
            (
                activeResolution.width > decision.maxResolution.width ||
                    activeResolution.height > decision.maxResolution.height
                )
        val exceedsBitrate = activeBitrateBps > 0 &&
            decision.maxBitrateBps > 0 &&
            activeBitrateBps > decision.maxBitrateBps
        if (exceedsResolution || exceedsBitrate) {
            return VideoPolicyStopTrigger.POWER_OR_THERMAL_POLICY
        }
        if (availableStorageBytes != null && availableStorageBytes < lowStorageStopFloorBytes) {
            return VideoPolicyStopTrigger.LOW_STORAGE
        }
        val effectiveMaxDurationMs = when {
            activeMaxDurationMs > 0L && decision.maxDurationMs > 0L ->
                minOf(activeMaxDurationMs, decision.maxDurationMs)

            activeMaxDurationMs > 0L -> activeMaxDurationMs

            else -> decision.maxDurationMs
        }
        if (effectiveMaxDurationMs > 0L && elapsedMs >= effectiveMaxDurationMs) {
            return VideoPolicyStopTrigger.DURATION_LIMIT
        }
        return null
    }
}
