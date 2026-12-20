package app.linkpoint.core.env

import app.linkpoint.core.DeviceTier
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Tier-resolved configuration for the local interactive 2D water ripple/wake simulation.
 *
 * When [enabled] is `false` (on [DeviceTier.CONSTRAINED], Low/Low-Mid graphics presets, Battery Saver,
 * thermal throttling, or adaptive frame-governor `CONSERVE` mode), no CPU simulation or GPU
 * texture allocation/upload occurs.
 */
data class WaterRippleTierConfig(
    val enabled: Boolean,
    val gridSize: Int,
    val worldSizeMeters: Float,
    val stepHz: Float,
    val normalStrength: Float,
) {
    val stepIntervalSeconds: Float
        get() = if (enabled && stepHz > 0f) 1f / stepHz else 0f

    companion object {
        val DISABLED = WaterRippleTierConfig(
            enabled = false,
            gridSize = 0,
            worldSizeMeters = 0f,
            stepHz = 0f,
            normalStrength = 0f,
        )

        val STANDARD = WaterRippleTierConfig(
            enabled = true,
            gridSize = 32,
            worldSizeMeters = 24f,
            stepHz = 20f,
            normalStrength = 0.28f,
        )

        val HIGH = WaterRippleTierConfig(
            enabled = true,
            gridSize = 64,
            worldSizeMeters = 24f,
            stepHz = 30f,
            normalStrength = 0.34f,
        )
    }
}

/**
 * Pure-JVM policy mapping [DeviceTier], 7-step graphics preset level (`0` = Low, `1` = Low-Mid,
 * `2` = Mid, `3` = Mid-High, `4` = High, `5` = High-Ultra, `6` = Ultra), and runtime
 * power/thermal/governor constraints to a [WaterRippleTierConfig].
 */
object WaterRipplePolicy {
    fun resolve(
        deviceTier: DeviceTier,
        presetLevel: Int,
        batterySaverEnabled: Boolean = false,
        thermalThrottling: Boolean = false,
        conserveMode: Boolean = false,
    ): WaterRippleTierConfig {
        if (
            deviceTier == DeviceTier.CONSTRAINED ||
            presetLevel <= 1 ||
            batterySaverEnabled ||
            thermalThrottling ||
            conserveMode
        ) {
            return WaterRippleTierConfig.DISABLED
        }
        return if (deviceTier == DeviceTier.HIGH_END && presetLevel >= 4) {
            WaterRippleTierConfig.HIGH
        } else {
            WaterRippleTierConfig.STANDARD
        }
    }
}

/**
 * Throttled avatar water-entry splash event emitted by [AvatarWaterInteractionTracker].
 * Ready for visual effects or any future world-SFX consumer without coupling to UI audio.
 */
data class WaterSplashEvent(
    val worldX: Float,
    val worldY: Float,
    val intensity: Float,
)

/**
 * Bounded, zero-allocation 2D damped wave-equation heightfield simulation covering a sliding
 * world-space square window (`worldSizeMeters x worldSizeMeters`) centered around a tracked
 * anchor (typically the local avatar or camera).
 *
 * Uses a CFL-clamped explicit finite-difference scheme so large frame deltas or fine grids
 * cannot diverge, and automatically enters a sleep state once peak field energy decays below
 * [SLEEP_EPSILON] so still water incurs zero CPU stepping and zero GPU texture uploads.
 */
class WaterRippleSimulation(
    val gridSize: Int,
    val worldSizeMeters: Float = 24f,
    private val waveSpeedMetersPerSec: Float = DEFAULT_WAVE_SPEED,
    private val dampingPerStep: Float = DEFAULT_DAMPING_PER_STEP,
) {
    init {
        require(gridSize in MIN_GRID_SIZE..MAX_GRID_SIZE) {
            "gridSize must be in $MIN_GRID_SIZE..$MAX_GRID_SIZE, got $gridSize"
        }
        require(worldSizeMeters.isFinite() && worldSizeMeters > 0f) {
            "worldSizeMeters must be finite and positive, got $worldSizeMeters"
        }
    }

    private val cellCount = gridSize * gridSize
    private var prev = FloatArray(cellCount)
    private var curr = FloatArray(cellCount)
    private var next = FloatArray(cellCount)
    private val shiftScratchPrev = FloatArray(cellCount)
    private val shiftScratchCurr = FloatArray(cellCount)

    val cellSizeMeters: Float = worldSizeMeters / gridSize.toFloat()
    val invWorldSizeMeters: Float = 1f / worldSizeMeters

    /** Grid-snapped world-space center X of the sliding ripple window. */
    var centerX: Float = 0f
        private set

    /** Grid-snapped world-space center Y of the sliding ripple window. */
    var centerY: Float = 0f
        private set

    private var originCellX: Int = 0
    private var originCellY: Int = 0
    private var anchorInitialized: Boolean = false
    private var stepAccumulatorSeconds: Float = 0f

    /** True while the heightfield has non-trivial wave energy and needs stepping/upload. */
    var isActive: Boolean = false
        private set

    /** Peak absolute height amplitude observed on the most recent step or impulse. */
    var peakAmplitude: Float = 0f
        private set

    /** Clears all wave energy and resets the sliding window anchor. */
    fun reset() {
        prev.fill(0f)
        curr.fill(0f)
        next.fill(0f)
        anchorInitialized = false
        stepAccumulatorSeconds = 0f
        isActive = false
        peakAmplitude = 0f
    }

    /**
     * Updates the grid-snapped sliding window center to follow ([worldX], [worldY]).
     * When the anchor moves by one or more whole cells, existing wave buffers are shifted
     * in place and newly exposed cells are zeroed so ripples stay anchored in world space
     * without wrap-around artifacts.
     */
    fun updateAnchor(worldX: Float, worldY: Float) {
        if (!worldX.isFinite() || !worldY.isFinite()) return
        val targetCellX = floor(worldX / cellSizeMeters).toInt()
        val targetCellY = floor(worldY / cellSizeMeters).toInt()
        if (!anchorInitialized) {
            originCellX = targetCellX
            originCellY = targetCellY
            centerX = (originCellX + 0.5f) * cellSizeMeters
            centerY = (originCellY + 0.5f) * cellSizeMeters
            anchorInitialized = true
            return
        }
        val dx = targetCellX - originCellX
        val dy = targetCellY - originCellY
        if (dx == 0 && dy == 0) return

        originCellX = targetCellX
        originCellY = targetCellY
        centerX = (originCellX + 0.5f) * cellSizeMeters
        centerY = (originCellY + 0.5f) * cellSizeMeters

        if (!isActive) return
        if (abs(dx) >= gridSize || abs(dy) >= gridSize) {
            prev.fill(0f)
            curr.fill(0f)
            isActive = false
            peakAmplitude = 0f
            return
        }

        shiftScratchPrev.fill(0f)
        shiftScratchCurr.fill(0f)
        for (y in 0 until gridSize) {
            val srcY = y + dy
            if (srcY !in 0 until gridSize) continue
            val dstRow = y * gridSize
            val srcRow = srcY * gridSize
            for (x in 0 until gridSize) {
                val srcX = x + dx
                if (srcX !in 0 until gridSize) continue
                shiftScratchPrev[dstRow + x] = prev[srcRow + srcX]
                shiftScratchCurr[dstRow + x] = curr[srcRow + srcX]
            }
        }
        System.arraycopy(shiftScratchPrev, 0, prev, 0, cellCount)
        System.arraycopy(shiftScratchCurr, 0, curr, 0, cellCount)
    }

    /**
     * Injects a smooth radial height impulse centered at ([worldX], [worldY]) with radius
     * [radiusMeters] and signed amplitude [strength] (clamped to [-1, 1]).
     */
    fun injectImpulse(
        worldX: Float,
        worldY: Float,
        radiusMeters: Float,
        strength: Float,
    ) {
        if (!worldX.isFinite() || !worldY.isFinite() || !radiusMeters.isFinite() || !strength.isFinite()) return
        val clampedStrength = strength.coerceIn(-MAX_IMPULSE_STRENGTH, MAX_IMPULSE_STRENGTH)
        if (abs(clampedStrength) < SLEEP_EPSILON) return
        if (!anchorInitialized) {
            updateAnchor(worldX, worldY)
        }
        val halfSpan = worldSizeMeters * 0.5f
        val relX = (worldX - (centerX - halfSpan)) / cellSizeMeters
        val relY = (worldY - (centerY - halfSpan)) / cellSizeMeters
        val radiusCells = (radiusMeters / cellSizeMeters).coerceIn(0.75f, gridSize * 0.25f)

        val minX = max(1, floor(relX - radiusCells).toInt())
        val maxX = min(gridSize - 2, floor(relX + radiusCells).toInt() + 1)
        val minY = max(1, floor(relY - radiusCells).toInt())
        val maxY = min(gridSize - 2, floor(relY + radiusCells).toInt() + 1)
        if (minX > maxX || minY > maxY) return

        val invRadius = 1f / radiusCells
        var touched = false
        for (y in minY..maxY) {
            val dy = (y + 0.5f) - relY
            val row = y * gridSize
            for (x in minX..maxX) {
                val dx = (x + 0.5f) - relX
                val distNorm = sqrt(dx * dx + dy * dy) * invRadius
                if (distNorm >= 1f) continue
                // Smooth raised-cosine kernel (zero slope at r = 0 and r = 1).
                val kernel = 0.5f * (1f + cos(distNorm * Math.PI.toFloat()))
                val idx = row + x
                val updated = (curr[idx] + clampedStrength * kernel).coerceIn(-MAX_HEIGHT, MAX_HEIGHT)
                curr[idx] = updated
                val absH = abs(updated)
                if (absH > peakAmplitude) peakAmplitude = absH
                touched = true
            }
        }
        if (touched) {
            isActive = true
        }
    }

    /**
     * Advances the simulation by [dtSeconds] using fixed-rate stepping at [stepIntervalSeconds]
     * (capped to at most [MAX_SUBSTEPS_PER_FRAME] substeps). Returns `true` if at least one
     * simulation step ran and the GPU slope texture should be refreshed.
     */
    fun advance(dtSeconds: Float, stepIntervalSeconds: Float): Boolean {
        if (!isActive || !dtSeconds.isFinite() || dtSeconds <= 0f || stepIntervalSeconds <= 0f) {
            return false
        }
        val clampedDt = dtSeconds.coerceAtMost(MAX_FRAME_DT_SECONDS)
        stepAccumulatorSeconds += clampedDt
        var steps = 0
        while (stepAccumulatorSeconds >= stepIntervalSeconds && steps < MAX_SUBSTEPS_PER_FRAME) {
            stepAccumulatorSeconds -= stepIntervalSeconds
            stepOnce(stepIntervalSeconds)
            steps++
            if (!isActive) {
                stepAccumulatorSeconds = 0f
                break
            }
        }
        return steps > 0
    }

    /**
     * Executes one CFL-clamped damped 2D wave-equation step.
     * Exposed internally for deterministic unit testing.
     */
    fun stepOnce(dtSeconds: Float) {
        if (!isActive) return
        val dt = dtSeconds.coerceIn(0.001f, 0.05f)
        // CFL stability bound: c^2 * dt^2 / dx^2 <= 0.45 (strictly below 0.5 for 2D 5-point stencil).
        val cRatio = (waveSpeedMetersPerSec * dt) / cellSizeMeters
        val c2 = (cRatio * cRatio).coerceAtMost(MAX_CFL_C2)
        val damp = dampingPerStep.coerceIn(0.85f, 0.99f)

        var maxAbs = 0f
        // Zero absorbing border ring to prevent boundary reflections/seams.
        for (x in 0 until gridSize) {
            next[x] = 0f
            next[(gridSize - 1) * gridSize + x] = 0f
        }
        for (y in 1 until gridSize - 1) {
            val row = y * gridSize
            next[row] = 0f
            next[row + gridSize - 1] = 0f
            for (x in 1 until gridSize - 1) {
                val idx = row + x
                val h = curr[idx]
                val laplacian = curr[idx - 1] + curr[idx + 1] + curr[idx - gridSize] + curr[idx + gridSize] - 4f * h
                val velocity = (h - prev[idx]) * damp
                val stepped = (h + velocity + c2 * laplacian) * HEIGHT_DECAY_PER_STEP
                val clamped = stepped.coerceIn(-MAX_HEIGHT, MAX_HEIGHT)
                next[idx] = clamped
                val a = abs(clamped)
                if (a > maxAbs) maxAbs = a
            }
        }

        val oldPrev = prev
        prev = curr
        curr = next
        next = oldPrev

        peakAmplitude = maxAbs
        if (maxAbs < SLEEP_EPSILON) {
            prev.fill(0f)
            curr.fill(0f)
            isActive = false
            peakAmplitude = 0f
        }
    }

    /** Returns the current height value at grid cell ([x], [y]). */
    fun heightAt(x: Int, y: Int): Float = curr[y * gridSize + x]

    /**
     * Packs central-difference surface slopes `(dh/dx, dh/dy)` into an `RGBA8` byte array of
     * length `gridSize * gridSize * 4`:
     * - `R`: encoded X slope `[-1, 1] -> [0, 255]`
     * - `G`: encoded Y slope `[-1, 1] -> [0, 255]`
     * - `B`: encoded height `[-1, 1] -> [0, 255]` (for optional foam/crest accents)
     * - `A`: `255`
     */
    fun packSlopeRgba8(out: ByteArray) {
        require(out.size >= cellCount * 4) {
            "Output buffer too small: ${out.size} < ${cellCount * 4}"
        }
        val slopeScale = 0.5f / cellSizeMeters
        for (y in 0 until gridSize) {
            val yDown = max(y - 1, 0)
            val yUp = min(y + 1, gridSize - 1)
            val row = y * gridSize
            val rowDown = yDown * gridSize
            val rowUp = yUp * gridSize
            for (x in 0 until gridSize) {
                val xLeft = max(x - 1, 0)
                val xRight = min(x + 1, gridSize - 1)
                val dhdx = ((curr[row + xRight] - curr[row + xLeft]) * slopeScale).coerceIn(-1f, 1f)
                val dhdy = ((curr[rowUp + x] - curr[rowDown + x]) * slopeScale).coerceIn(-1f, 1f)
                val h = curr[row + x].coerceIn(-1f, 1f)
                val base = (row + x) * 4
                out[base] = (((dhdx * 0.5f + 0.5f) * 255f).toInt().coerceIn(0, 255)).toByte()
                out[base + 1] = (((dhdy * 0.5f + 0.5f) * 255f).toInt().coerceIn(0, 255)).toByte()
                out[base + 2] = (((h * 0.5f + 0.5f) * 255f).toInt().coerceIn(0, 255)).toByte()
                out[base + 3] = 0xFF.toByte()
            }
        }
    }

    companion object {
        const val MIN_GRID_SIZE = 16
        const val MAX_GRID_SIZE = 128
        const val DEFAULT_WAVE_SPEED = 2.6f
        const val DEFAULT_DAMPING_PER_STEP = 0.94f
        const val HEIGHT_DECAY_PER_STEP = 0.985f
        const val MAX_CFL_C2 = 0.45f
        const val MAX_HEIGHT = 1.0f
        const val MAX_IMPULSE_STRENGTH = 1.0f
        const val SLEEP_EPSILON = 1e-4f
        const val MAX_FRAME_DT_SECONDS = 0.1f
        const val MAX_SUBSTEPS_PER_FRAME = 3
    }
}

/**
 * Pure-Kotlin tracker converting local avatar position/motion relative to region water height
 * into bounded ripple/wake impulses and throttled [WaterSplashEvent]s.
 */
class AvatarWaterInteractionTracker(
    private val splashCooldownSeconds: Float = DEFAULT_SPLASH_COOLDOWN_SECONDS,
    private val wakeIntervalSeconds: Float = DEFAULT_WAKE_INTERVAL_SECONDS,
) {
    private var hasPrev: Boolean = false
    private var prevX: Float = 0f
    private var prevY: Float = 0f
    private var prevZ: Float = 0f
    private var wasInWaterBand: Boolean = false
    private var timeSinceLastSplash: Float = splashCooldownSeconds
    private var timeSinceLastWake: Float = wakeIntervalSeconds

    fun reset() {
        hasPrev = false
        wasInWaterBand = false
        timeSinceLastSplash = splashCooldownSeconds
        timeSinceLastWake = wakeIntervalSeconds
    }

    /**
     * Updates avatar tracking for one frame, injecting entry splash and wading/swimming wake
     * impulses into [simulation]. Returns a [WaterSplashEvent] only when an entry/plunge splash
     * passes the velocity and cooldown thresholds.
     */
    fun update(
        avatarX: Float,
        avatarY: Float,
        avatarZ: Float,
        waterHeight: Float,
        dtSeconds: Float,
        simulation: WaterRippleSimulation,
    ): WaterSplashEvent? {
        if (
            !avatarX.isFinite() ||
            !avatarY.isFinite() ||
            !avatarZ.isFinite() ||
            !waterHeight.isFinite() ||
            !dtSeconds.isFinite() ||
            dtSeconds <= 0f
        ) {
            return null
        }
        val safeDt = dtSeconds.coerceIn(0.001f, 0.25f)
        timeSinceLastSplash += safeDt
        timeSinceLastWake += safeDt

        simulation.updateAnchor(avatarX, avatarY)

        // Avatar center in SL is roughly waist/pelvis (~0.9m above feet), so the avatar intersects
        // the water surface when avatarZ is within [waterHeight - 1.4m, waterHeight + 1.1m].
        val inWaterBand = avatarZ in (waterHeight - SUBMERGED_BAND_BELOW_METERS)..(waterHeight + WADE_BAND_ABOVE_METERS)
        if (!hasPrev) {
            prevX = avatarX
            prevY = avatarY
            prevZ = avatarZ
            wasInWaterBand = inWaterBand
            hasPrev = true
            return null
        }

        val dx = avatarX - prevX
        val dy = avatarY - prevY
        val dz = avatarZ - prevZ
        val horizDist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        val horizSpeed = horizDist / safeDt
        val downSpeed = (-dz / safeDt).coerceAtLeast(0f)

        var splashEvent: WaterSplashEvent? = null

        // Teleport guard: ignore huge instantaneous jumps (> 12m in one frame).
        if (horizDist < TELEPORT_JUMP_THRESHOLD_METERS && abs(dz) < TELEPORT_JUMP_THRESHOLD_METERS) {
            val enteredWater = inWaterBand && !wasInWaterBand && prevZ > waterHeight - 0.5f
            val fastPlunge = inWaterBand && downSpeed >= MIN_SPLASH_VERTICAL_SPEED

            if ((enteredWater || fastPlunge) && timeSinceLastSplash >= splashCooldownSeconds) {
                val combinedSpeed = max(downSpeed, horizSpeed * 0.5f)
                val intensity = ((combinedSpeed - 0.4f) / 4.5f).coerceIn(0.35f, 1.0f)
                simulation.injectImpulse(
                    worldX = avatarX,
                    worldY = avatarY,
                    radiusMeters = SPLASH_RADIUS_METERS,
                    strength = -intensity * SPLASH_IMPULSE_SCALE,
                )
                timeSinceLastSplash = 0f
                timeSinceLastWake = 0f
                splashEvent = WaterSplashEvent(avatarX, avatarY, intensity)
            } else if (
                inWaterBand &&
                horizSpeed >= MIN_WAKE_HORIZONTAL_SPEED &&
                timeSinceLastWake >= wakeIntervalSeconds
            ) {
                val wakeStrength = (horizSpeed / 6.0f).coerceIn(0.12f, 0.55f)
                simulation.injectImpulse(
                    worldX = avatarX,
                    worldY = avatarY,
                    radiusMeters = WAKE_RADIUS_METERS,
                    strength = -wakeStrength * WAKE_IMPULSE_SCALE,
                )
                timeSinceLastWake = 0f
            }
        }

        prevX = avatarX
        prevY = avatarY
        prevZ = avatarZ
        wasInWaterBand = inWaterBand
        return splashEvent
    }

    companion object {
        const val SUBMERGED_BAND_BELOW_METERS = 1.4f
        const val WADE_BAND_ABOVE_METERS = 1.1f
        const val TELEPORT_JUMP_THRESHOLD_METERS = 12.0f
        const val MIN_SPLASH_VERTICAL_SPEED = 1.2f
        const val MIN_WAKE_HORIZONTAL_SPEED = 0.35f
        const val DEFAULT_SPLASH_COOLDOWN_SECONDS = 0.45f
        const val DEFAULT_WAKE_INTERVAL_SECONDS = 0.09f
        const val SPLASH_RADIUS_METERS = 1.35f
        const val WAKE_RADIUS_METERS = 0.85f
        const val SPLASH_IMPULSE_SCALE = 0.85f
        const val WAKE_IMPULSE_SCALE = 0.45f
    }
}
