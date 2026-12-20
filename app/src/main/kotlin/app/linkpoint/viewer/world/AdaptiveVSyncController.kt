package app.linkpoint.viewer.world

import androidx.annotation.StringRes
import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.R
import kotlin.math.roundToInt

/**
 * User-selectable V-Sync and frame-pacing policy for Linkpoint's Filament 3D viewport.
 */
enum class VSyncMode(
    val key: String,
    val label: String,
    val shortLabel: String,
    val summary: String,
    @param:StringRes val labelRes: Int,
    @param:StringRes val shortLabelRes: Int,
    @param:StringRes val summaryRes: Int,
) {
    ADAPTIVE(
        key = "adaptive",
        label = "Adaptive V-Sync",
        shortLabel = "Adaptive",
        summary = "Dynamically balances frame latency and tearing prevention from live display refresh rate, battery/thermal state, and GPU load",
        labelRes = R.string.enum_v_sync_mode_adaptive,
        shortLabelRes = R.string.enum_v_sync_mode_adaptive_short_label,
        summaryRes = R.string.enum_v_sync_mode_adaptive_summary,
    ),
    STRICT(
        key = "strict",
        label = "Strict V-Sync",
        shortLabel = "Strict",
        summary = "Locks every frame to display V-Sync with extra GPU headroom to prevent tearing and micro-stutter",
        labelRes = R.string.enum_v_sync_mode_strict,
        shortLabelRes = R.string.enum_v_sync_mode_strict_short_label,
        summaryRes = R.string.enum_v_sync_mode_strict_summary,
    ),
    LOW_LATENCY(
        key = "low_latency",
        label = "Low Latency",
        shortLabel = "Low Latency",
        summary = "Minimizes frame queuing and presentation headroom for fastest camera and touch response",
        labelRes = R.string.enum_v_sync_mode_low_latency,
        shortLabelRes = R.string.enum_v_sync_mode_low_latency_short_label,
        summaryRes = R.string.enum_v_sync_mode_low_latency_summary,
    ),
    ;

    companion object {
        val DEFAULT: VSyncMode = ADAPTIVE

        fun byKey(key: String?): VSyncMode = entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * Optional user-selected frame-rate ceiling decoupled from Battery Saver visual downgrades.
 */
enum class FrameRateCap(
    val key: String,
    /** Target FPS ceiling, or `null` for [AUTO] (no explicit user cap). */
    val targetFps: Int?,
    val shortLabel: String,
    @param:StringRes val shortLabelRes: Int,
) {
    AUTO(key = "auto", targetFps = null, shortLabel = "Auto", shortLabelRes = R.string.frame_rate_cap_auto),
    FPS_24(key = "24", targetFps = 24, shortLabel = "24 FPS", shortLabelRes = R.string.frame_rate_cap_24),
    FPS_30(key = "30", targetFps = 30, shortLabel = "30 FPS", shortLabelRes = R.string.frame_rate_cap_30),
    FPS_45(key = "45", targetFps = 45, shortLabel = "45 FPS", shortLabelRes = R.string.frame_rate_cap_45),
    FPS_60(key = "60", targetFps = 60, shortLabel = "60 FPS", shortLabelRes = R.string.frame_rate_cap_60),
    ;

    companion object {
        val DEFAULT: FrameRateCap = AUTO

        fun byKey(key: String?): FrameRateCap = entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * Continuous thermal headroom tier derived from `PowerManager.getThermalHeadroom(10)` (API 30+)
 * and `PowerManager.currentThermalStatus` (API 29+).
 */
enum class ThermalHeadroomTier {
    /** Headroom `< 0.75f` (or unavailable): full quality and target refresh rate. */
    NORMAL,

    /** Headroom in `0.75f..<0.90f`: step down dynamic resolution ceiling by 10% and cap optional post-FX. */
    PRE_THROTTLE,

    /** Headroom `>= 0.90f` or `THERMAL_STATUS_MODERATE`+: engage full thermal protection (FPS step-down + reduced scale). */
    THROTTLED,
}

/**
 * Graded thermal pressure level consumed by [app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor]
 * to step down GPU workloads proactively before OS throttling starts.
 */
enum class ThermalPressure {
    NONE,
    ELEVATED,
    THROTTLING,
}

/**
 * Android Game Dashboard / `GameManager` mode snapshot (API 31+), mapped to a pure-Kotlin enum
 * so frame pacing and render resolution policies remain JVM-testable.
 */
enum class AndroidGameMode(
    val key: String,
) {
    /** API < 31 or `GameManager.GAME_MODE_UNSUPPORTED`. */
    UNSUPPORTED(key = "unsupported"),

    /** `GameManager.GAME_MODE_STANDARD` — balanced default behavior. */
    STANDARD(key = "standard"),

    /** `GameManager.GAME_MODE_PERFORMANCE` — favors native refresh rate unless thermally constrained. */
    PERFORMANCE(key = "performance"),

    /** `GameManager.GAME_MODE_BATTERY` — enforces 30 FPS eco pacing and resolution caps. */
    BATTERY(key = "battery"),

    /** `GameManager.GAME_MODE_CUSTOM` (API 34+) — user-customized Game Dashboard profile. */
    CUSTOM(key = "custom"),
    ;

    companion object {
        const val PLATFORM_MODE_UNSUPPORTED = 0
        const val PLATFORM_MODE_STANDARD = 1
        const val PLATFORM_MODE_PERFORMANCE = 2
        const val PLATFORM_MODE_BATTERY = 3
        const val PLATFORM_MODE_CUSTOM = 4

        fun fromPlatformMode(platformMode: Int): AndroidGameMode = when (platformMode) {
            PLATFORM_MODE_STANDARD -> STANDARD
            PLATFORM_MODE_PERFORMANCE -> PERFORMANCE
            PLATFORM_MODE_BATTERY -> BATTERY
            PLATFORM_MODE_CUSTOM -> CUSTOM
            else -> UNSUPPORTED
        }
    }
}

/**
 * Snapshot of current device power and thermal conditions used by [AdaptiveVSyncController].
 */
data class DevicePowerState(
    val isCharging: Boolean = false,
    val batteryPercent: Int = 100,
    val osPowerSaveMode: Boolean = false,
    val thermalThrottling: Boolean = false,
    val isSevereThermal: Boolean = false,
    val appBatterySaver: Boolean = false,
    val inPictureInPicture: Boolean = false,
    val thermalHeadroom: Float? = null,
    val gameMode: AndroidGameMode = AndroidGameMode.UNSUPPORTED,
) {
    /** Validated thermal headroom forecast (`>= 0f`, finite), or `null` when unavailable/invalid. */
    val sanitizedThermalHeadroom: Float?
        get() = sanitizeThermalHeadroom(thermalHeadroom)

    /** Continuous thermal headroom tier combining OS thermal status and proactive headroom forecasting. */
    val thermalTier: ThermalHeadroomTier
        get() {
            if (thermalThrottling) return ThermalHeadroomTier.THROTTLED
            val headroom = sanitizedThermalHeadroom ?: return ThermalHeadroomTier.NORMAL
            return when {
                headroom >= THERMAL_HEADROOM_CRITICAL_THRESHOLD -> ThermalHeadroomTier.THROTTLED
                headroom >= THERMAL_HEADROOM_WARN_THRESHOLD -> ThermalHeadroomTier.PRE_THROTTLE
                else -> ThermalHeadroomTier.NORMAL
            }
        }

    /** Graded thermal pressure level derived from thermal headroom and OS thermal status. */
    val thermalPressure: ThermalPressure
        get() = when (thermalTier) {
            ThermalHeadroomTier.NORMAL -> ThermalPressure.NONE
            ThermalHeadroomTier.PRE_THROTTLE -> ThermalPressure.ELEVATED
            ThermalHeadroomTier.THROTTLED -> ThermalPressure.THROTTLING
        }

    /** True when headroom `>= 0.90f` or `THERMAL_STATUS_MODERATE`+ engages full thermal protection. */
    val isThermalProtectionActive: Boolean
        get() = thermalTier == ThermalHeadroomTier.THROTTLED

    /** True when headroom is in `0.75f..<0.90f`, triggering proactive resolution/post-FX step-down. */
    val isThermalPreThrottle: Boolean
        get() = thermalTier == ThermalHeadroomTier.PRE_THROTTLE

    /** True when Android Game Dashboard selected `GAME_MODE_BATTERY`. */
    val isGameModeBattery: Boolean
        get() = gameMode == AndroidGameMode.BATTERY

    /** True when Android Game Dashboard selected `GAME_MODE_PERFORMANCE`. */
    val isGameModePerformance: Boolean
        get() = gameMode == AndroidGameMode.PERFORMANCE

    /** True when OS/app power saving, Game Mode Battery, PiP mode, thermal pressure, or low unplugged battery warrants 30 FPS eco pacing. */
    val isPowerConstrained: Boolean
        get() = appBatterySaver ||
            inPictureInPicture ||
            osPowerSaveMode ||
            isGameModeBattery ||
            isThermalProtectionActive ||
            (!isCharging && batteryPercent in 1..LOW_BATTERY_THRESHOLD_PERCENT)

    /** True when running unplugged on normal battery without thermal or power-save pressure. */
    val isUnpluggedNormal: Boolean
        get() = !isCharging && !isPowerConstrained

    companion object {
        const val LOW_BATTERY_THRESHOLD_PERCENT = 20
        const val MODERATE_BATTERY_THRESHOLD_PERCENT = 40
        const val THERMAL_HEADROOM_WARN_THRESHOLD = 0.75f
        const val THERMAL_HEADROOM_CRITICAL_THRESHOLD = 0.90f

        fun sanitizeThermalHeadroom(raw: Float?): Float? = if (raw == null || raw.isNaN() || raw.isInfinite() || raw < 0f) null else raw
    }
}

/**
 * Resolved Filament + Android Surface presentation pacing parameters.
 */
data class VSyncDecision(
    val mode: VSyncMode,
    val displayRefreshHz: Float,
    /** Integer V-Sync divisor (`1` = full refresh, `2` = half refresh, `4` = 30 FPS on 120 Hz). */
    val vsyncInterval: Int,
    /** Effective presentation target in frames per second. */
    val targetFps: Float,
    /** Optional Android `Surface.setFrameRate` hint (0f leaves display refresh unchanged). */
    val surfaceFrameRateHint: Float,
    /** Filament `Renderer.FrameRateOptions.headRoomRatio`. */
    val headRoomRatio: Float,
    /** Filament `Renderer.FrameRateOptions.scaleRate`. */
    val scaleRate: Float,
    /** Filament `Renderer.FrameRateOptions.history`. */
    val historySize: Int,
    /** True requests `Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE` for strict tear-free cadence. */
    val fixedSourceCompatibility: Boolean,
    /** True when adaptive load backpressure stepped the interval down to prevent tearing/judder. */
    val steppedDownForLoad: Boolean,
    /** Compact telemetry tag for Settings and the 3D HUD strip. */
    val statusBadge: String,
)

/**
 * Pure, JVM-testable Adaptive V-Sync controller that balances input latency and tearing
 * prevention using:
 * 1. Live display refresh rate (60 / 90 / 120 / 144 Hz)
 * 2. Device power & thermal state (charging, battery %, OS Battery Saver, thermal status, app Battery Saver)
 * 3. Hysteresis-filtered GPU backpressure (`Renderer.hasGpuFallenBehind()`)
 */
class AdaptiveVSyncController(
    private val stepDownBehindFrames: Int = DEFAULT_STEP_DOWN_BEHIND_FRAMES,
    private val stepUpHealthyFrames: Int = DEFAULT_STEP_UP_HEALTHY_FRAMES,
    healthWindowFrames: Int = DEFAULT_HEALTH_WINDOW_FRAMES,
    minWindowSamples: Int = DEFAULT_MIN_WINDOW_SAMPLES,
    stepDownDropRatio: Float = DEFAULT_STEP_DOWN_DROP_RATIO,
    stepUpMaxDropRatio: Float = DEFAULT_STEP_UP_MAX_DROP_RATIO,
) {
    private val effectiveWindowSize: Int = healthWindowFrames.coerceIn(1, MAX_HEALTH_WINDOW_FRAMES)
    private val effectiveMinWindowSamples: Int = minWindowSamples.coerceIn(1, effectiveWindowSize)
    private val effectiveStepDownDropRatio: Float = stepDownDropRatio.coerceIn(0f, 1f)
    private val effectiveStepUpMaxDropRatio: Float = stepUpMaxDropRatio.coerceIn(0f, 1f)
    private val windowBitMask: Long =
        if (effectiveWindowSize == MAX_HEALTH_WINDOW_FRAMES) -1L else (1L shl effectiveWindowSize) - 1L

    private var consecutiveBehindFrames = 0
    private var consecutiveHealthyFrames = 0
    private var healthWindowBits: Long = 0L
    private var healthWindowSamples: Int = 0
    var isSteppedDownForLoad: Boolean = false
        private set

    /** Rolling fraction (`0f..1f`) of behind/skipped frames in the active sliding window. */
    val rollingBehindRatio: Float
        get() = if (healthWindowSamples == 0) 0f else healthWindowBits.countOneBits().toFloat() / healthWindowSamples.toFloat()

    /**
     * Records whether the GPU fell behind the target V-Sync deadline on the latest frame.
     * Returns `true` if the load step-down state transitioned (requiring a renderer update).
     */
    fun recordFrameHealth(gpuFallenBehind: Boolean): Boolean {
        healthWindowBits = ((healthWindowBits shl 1) or if (gpuFallenBehind) 1L else 0L) and windowBitMask
        if (healthWindowSamples < effectiveWindowSize) {
            healthWindowSamples++
        }
        val behindRatio = healthWindowBits.countOneBits().toFloat() / healthWindowSamples.toFloat()

        if (gpuFallenBehind) {
            consecutiveBehindFrames++
            consecutiveHealthyFrames = 0
            val sustainedWindowOverload =
                healthWindowSamples >= effectiveMinWindowSamples && behindRatio >= effectiveStepDownDropRatio
            if (!isSteppedDownForLoad && (consecutiveBehindFrames >= stepDownBehindFrames || sustainedWindowOverload)) {
                isSteppedDownForLoad = true
                consecutiveHealthyFrames = 0
                healthWindowBits = 0L
                healthWindowSamples = 0
                return true
            }
        } else {
            consecutiveBehindFrames = 0
            if (isSteppedDownForLoad) {
                if (behindRatio < effectiveStepUpMaxDropRatio) {
                    consecutiveHealthyFrames++
                    if (consecutiveHealthyFrames >= stepUpHealthyFrames) {
                        isSteppedDownForLoad = false
                        consecutiveHealthyFrames = 0
                        healthWindowBits = 0L
                        healthWindowSamples = 0
                        return true
                    }
                } else {
                    consecutiveHealthyFrames = 0
                }
            }
        }
        return false
    }

    /** Clears adaptive GPU-load hysteresis (e.g., when switching modes or resuming). */
    fun resetLoadState() {
        consecutiveBehindFrames = 0
        consecutiveHealthyFrames = 0
        healthWindowBits = 0L
        healthWindowSamples = 0
        isSteppedDownForLoad = false
    }

    /**
     * Resolves concrete Filament + Surface frame-pacing parameters for the active [mode],
     * [displayRefreshHz], [power] snapshot, optional [userFrameRateCap], and [deviceTier].
     *
     * On [DeviceTier.CONSTRAINED], [FrameRateCap.AUTO] enforces a 30 FPS ceiling to match planet
     * viewports and avoid startup pacing jitter and excess thermal load on high-refresh displays,
     * while still honoring explicit user overrides (such as [FrameRateCap.FPS_24],
     * [FrameRateCap.FPS_45], or [FrameRateCap.FPS_60]).
     */
    fun resolve(
        mode: VSyncMode,
        displayRefreshHz: Float,
        power: DevicePowerState,
        userFrameRateCap: FrameRateCap = FrameRateCap.AUTO,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
    ): VSyncDecision {
        val refreshHz = sanitizeRefreshHz(displayRefreshHz)

        // Picture-in-Picture, thermal protection, OS Battery Saver, in-app Battery Saver, and
        // Android Game Mode Battery all cap cleanly to 30 FPS regardless of V-Sync mode to keep
        // battery and thermal draw safe.
        val baseDecision = if (
            power.inPictureInPicture ||
            power.isThermalProtectionActive ||
            power.osPowerSaveMode ||
            power.appBatterySaver ||
            power.isGameModeBattery
        ) {
            val targetCapFps = if (power.inPictureInPicture) {
                WorldRenderOptimization.PIP_TARGET_FPS.toFloat()
            } else {
                WorldRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat()
            }
            val ecoDivisor = divisorForTarget(refreshHz, targetCapFps)
            val ecoFps = (refreshHz / ecoDivisor).coerceAtMost(targetCapFps)
            val badgePrefix = when {
                power.inPictureInPicture -> "PiP"
                power.isThermalProtectionActive -> "Thermal"
                power.osPowerSaveMode -> "Saver"
                power.appBatterySaver -> "Eco"
                else -> "Game Eco"
            }
            VSyncDecision(
                mode = mode,
                displayRefreshHz = refreshHz,
                vsyncInterval = ecoDivisor,
                targetFps = ecoFps,
                surfaceFrameRateHint = targetCapFps,
                headRoomRatio = 0.12f,
                scaleRate = 0.15f,
                historySize = 12,
                fixedSourceCompatibility = true,
                steppedDownForLoad = false,
                statusBadge = "$badgePrefix ${ecoFps.roundToInt()}Hz",
            )
        } else {
            when (mode) {
                VSyncMode.STRICT -> VSyncDecision(
                    mode = mode,
                    displayRefreshHz = refreshHz,
                    vsyncInterval = 1,
                    targetFps = refreshHz,
                    surfaceFrameRateHint = refreshHz,
                    headRoomRatio = 0.15f,
                    scaleRate = 0.125f,
                    historySize = 15,
                    fixedSourceCompatibility = true,
                    steppedDownForLoad = false,
                    statusBadge = "Strict ${refreshHz.roundToInt()}Hz",
                )

                VSyncMode.LOW_LATENCY -> VSyncDecision(
                    mode = mode,
                    displayRefreshHz = refreshHz,
                    vsyncInterval = 1,
                    targetFps = refreshHz,
                    surfaceFrameRateHint = 0f,
                    headRoomRatio = 0.0f,
                    scaleRate = 0.20f,
                    historySize = 5,
                    fixedSourceCompatibility = false,
                    steppedDownForLoad = false,
                    statusBadge = "Low-Lat ${refreshHz.roundToInt()}Hz",
                )

                VSyncMode.ADAPTIVE -> resolveAdaptive(refreshHz, power)
            }
        }

        val effectiveUserFrameRateCap =
            if (deviceTier == DeviceTier.CONSTRAINED && userFrameRateCap == FrameRateCap.AUTO) {
                FrameRateCap.FPS_30
            } else {
                userFrameRateCap
            }

        return applyUserFrameRateCap(baseDecision, power, effectiveUserFrameRateCap)
    }

    private fun applyUserFrameRateCap(
        baseDecision: VSyncDecision,
        power: DevicePowerState,
        userFrameRateCap: FrameRateCap,
    ): VSyncDecision {
        val capFps = userFrameRateCap.targetFps?.toFloat() ?: return baseDecision
        if (capFps >= baseDecision.targetFps) return baseDecision

        val clampedInterval = maxOf(
            baseDecision.vsyncInterval,
            capDivisorForTarget(baseDecision.displayRefreshHz, capFps),
        )
        val clampedSurfaceHint = if (baseDecision.surfaceFrameRateHint > 0f) {
            minOf(baseDecision.surfaceFrameRateHint, capFps)
        } else {
            capFps
        }
        val badgePrefix = when {
            power.inPictureInPicture -> "PiP"
            power.isThermalProtectionActive -> "Thermal"
            power.osPowerSaveMode -> "Saver"
            power.appBatterySaver -> "Eco"
            power.isGameModeBattery -> "Game Eco"
            baseDecision.mode == VSyncMode.STRICT -> "Strict"
            baseDecision.mode == VSyncMode.LOW_LATENCY -> "Low-Lat"
            else -> "Adapt"
        }
        return baseDecision.copy(
            vsyncInterval = clampedInterval,
            targetFps = capFps,
            surfaceFrameRateHint = clampedSurfaceHint,
            fixedSourceCompatibility = true,
            statusBadge = "$badgePrefix ${capFps.roundToInt()}Hz (cap)",
        )
    }

    private fun resolveAdaptive(
        refreshHz: Float,
        power: DevicePowerState,
    ): VSyncDecision {
        // 1. OS Battery Saver, thermal throttling, or low unplugged battery -> clean 30 FPS divisor.
        if (power.isPowerConstrained) {
            val divisor = divisorForTarget(refreshHz, WorldRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat())
            val fps = (refreshHz / divisor).coerceAtMost(WorldRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat())
            val reason = when {
                power.isThermalProtectionActive -> "thermal"
                power.osPowerSaveMode -> "saver"
                else -> "low-bat"
            }
            return VSyncDecision(
                mode = VSyncMode.ADAPTIVE,
                displayRefreshHz = refreshHz,
                vsyncInterval = divisor,
                targetFps = fps,
                surfaceFrameRateHint = WorldRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat(),
                headRoomRatio = 0.12f,
                scaleRate = 0.15f,
                historySize = 12,
                fixedSourceCompatibility = true,
                steppedDownForLoad = false,
                statusBadge = "Adapt ${fps.roundToInt()}Hz ($reason)",
            )
        }

        // 2. Unplugged normal battery: balance smoothness & power on high-refresh displays.
        //    When Android Game Dashboard selects Performance mode (and thermal/power protection
        //    is not active), skip battery-conservation downclocking and prefer native refresh rate.
        if (power.isUnpluggedNormal && !power.isGameModePerformance) {
            if (refreshHz >= HIGH_REFRESH_120_THRESHOLD_HZ) {
                // 120 Hz / 144 Hz on battery -> clean half-rate (60 / 72 FPS), or quarter-rate if GPU overloaded.
                val baseDivisor = 2
                val effectiveDivisor = if (isSteppedDownForLoad) {
                    divisorForTarget(refreshHz, WorldRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat()).coerceAtLeast(3)
                } else {
                    baseDivisor
                }
                val fps = refreshHz / effectiveDivisor
                return VSyncDecision(
                    mode = VSyncMode.ADAPTIVE,
                    displayRefreshHz = refreshHz,
                    vsyncInterval = effectiveDivisor,
                    targetFps = fps,
                    surfaceFrameRateHint = fps,
                    headRoomRatio = if (isSteppedDownForLoad) 0.12f else 0.10f,
                    scaleRate = 0.16f,
                    historySize = 10,
                    fixedSourceCompatibility = true,
                    steppedDownForLoad = isSteppedDownForLoad,
                    statusBadge = "Adapt ${fps.roundToInt()}Hz",
                )
            }

            if (refreshHz >= HIGH_REFRESH_90_THRESHOLD_HZ) {
                // 90 Hz on battery: step to tear-free 45 Hz when battery <= 40% or GPU behind;
                // otherwise hint 60 Hz for seamless LTPO/VRR panels while keeping clean native pacing.
                val stepHalf = isSteppedDownForLoad ||
                    power.batteryPercent in 1..DevicePowerState.MODERATE_BATTERY_THRESHOLD_PERCENT
                val divisor = if (stepHalf) 2 else 1
                val fps = refreshHz / divisor
                val surfaceHint = if (stepHalf) fps else 60f
                return VSyncDecision(
                    mode = VSyncMode.ADAPTIVE,
                    displayRefreshHz = refreshHz,
                    vsyncInterval = divisor,
                    targetFps = fps,
                    surfaceFrameRateHint = surfaceHint,
                    headRoomRatio = if (stepHalf) 0.12f else 0.09f,
                    scaleRate = 0.16f,
                    historySize = 10,
                    fixedSourceCompatibility = stepHalf,
                    steppedDownForLoad = isSteppedDownForLoad,
                    statusBadge = "Adapt ${fps.roundToInt()}Hz",
                )
            }

            // 60 Hz on battery: lock 60 FPS with balanced headroom, step to tear-free 30 FPS under GPU load.
            val divisor = if (isSteppedDownForLoad) 2 else 1
            val fps = refreshHz / divisor
            return VSyncDecision(
                mode = VSyncMode.ADAPTIVE,
                displayRefreshHz = refreshHz,
                vsyncInterval = divisor,
                targetFps = fps,
                surfaceFrameRateHint = fps,
                headRoomRatio = if (isSteppedDownForLoad) 0.12f else 0.08f,
                scaleRate = 0.16f,
                historySize = 9,
                fixedSourceCompatibility = isSteppedDownForLoad,
                steppedDownForLoad = isSteppedDownForLoad,
                statusBadge = "Adapt ${fps.roundToInt()}Hz",
            )
        }

        // 3. Plugged in & cool: favor low latency at native refresh rate, stepping cleanly to half-rate only if GPU falls behind.
        val divisor = if (isSteppedDownForLoad) 2 else 1
        val fps = refreshHz / divisor
        return VSyncDecision(
            mode = VSyncMode.ADAPTIVE,
            displayRefreshHz = refreshHz,
            vsyncInterval = divisor,
            targetFps = fps,
            surfaceFrameRateHint = fps,
            headRoomRatio = if (isSteppedDownForLoad) 0.12f else 0.06f,
            scaleRate = 0.18f,
            historySize = if (isSteppedDownForLoad) 11 else 7,
            fixedSourceCompatibility = isSteppedDownForLoad,
            steppedDownForLoad = isSteppedDownForLoad,
            statusBadge = if (isSteppedDownForLoad) "Adapt ${fps.roundToInt()}Hz (load)" else "Adapt ${fps.roundToInt()}Hz",
        )
    }

    companion object {
        const val DEFAULT_REFRESH_HZ = 60f
        const val MIN_REFRESH_HZ = 24f
        const val MAX_REFRESH_HZ = 240f
        const val HIGH_REFRESH_90_THRESHOLD_HZ = 85f
        const val HIGH_REFRESH_120_THRESHOLD_HZ = 110f
        const val DEFAULT_STEP_DOWN_BEHIND_FRAMES = 6
        const val DEFAULT_STEP_UP_HEALTHY_FRAMES = 90
        const val DEFAULT_HEALTH_WINDOW_FRAMES = 30
        const val MAX_HEALTH_WINDOW_FRAMES = 64
        const val DEFAULT_MIN_WINDOW_SAMPLES = 12
        const val DEFAULT_STEP_DOWN_DROP_RATIO = 0.25f
        const val DEFAULT_STEP_UP_MAX_DROP_RATIO = 0.10f
        const val FRAME_PACING_TOLERANCE_NS = 2_000_000L

        fun sanitizeRefreshHz(rawHz: Float): Float = if (rawHz.isNaN() || rawHz.isInfinite() || rawHz <= 0f) {
            DEFAULT_REFRESH_HZ
        } else {
            rawHz.coerceIn(MIN_REFRESH_HZ, MAX_REFRESH_HZ)
        }

        fun divisorForTarget(refreshHz: Float, targetFps: Float): Int {
            if (targetFps <= 0f) return 1
            return (refreshHz / targetFps).roundToInt().coerceIn(1, 8)
        }

        /**
         * Largest integer V-Sync divisor that does not pace slower than [targetFps], with a small
         * tolerance for fractional refresh rates (e.g., 59.94 Hz / 30 FPS -> 2). Non-divisor caps
         * like 45 FPS on 60 Hz keep divisor `1` and rely on [shouldRenderFrame] interval gating.
         */
        fun capDivisorForTarget(refreshHz: Float, targetFps: Float): Int {
            if (targetFps <= 0f) return 1
            return ((refreshHz / targetFps) + 0.05f).toInt().coerceIn(1, 8)
        }

        /**
         * Pure Choreographer frame gate honoring [decision.vsyncInterval] and [decision.targetFps]
         * across 60/90/120/144 Hz panels without causing double-skip judder.
         */
        fun shouldRenderFrame(
            frameTimeNanos: Long,
            lastRenderedFrameNanos: Long,
            decision: VSyncDecision,
            capturingCubemap: Boolean = false,
        ): Boolean {
            if (capturingCubemap || lastRenderedFrameNanos == 0L) {
                return true
            }
            val needsIntervalGating =
                decision.vsyncInterval > 1 || decision.targetFps + 0.5f < decision.displayRefreshHz
            if (!needsIntervalGating) {
                return true
            }
            val elapsedNs = frameTimeNanos - lastRenderedFrameNanos
            if (elapsedNs < 0L) return true
            val targetIntervalNs = (1_000_000_000.0 / decision.targetFps.coerceAtLeast(1f)).toLong()
            return elapsedNs >= (targetIntervalNs - FRAME_PACING_TOLERANCE_NS).coerceAtLeast(0L)
        }
    }
}
