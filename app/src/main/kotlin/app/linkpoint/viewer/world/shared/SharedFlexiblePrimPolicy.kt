package app.linkpoint.viewer.world.shared

import app.linkpoint.core.env.WeatherFrame
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.ThermalPressure
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Render-thread-owned reusable scratch arrays for allocation-free flexible prim deformation
 * and dynamic vertex packing.
 *
 * Each renderer instance (`WorldRenderer` / `GlesWorldRenderer`) must own its own instance and
 * never share it across threads.
 */
internal class FlexiScratchBuffers {
    var positions: FloatArray = FloatArray(0)
        private set
    var normals: FloatArray = FloatArray(0)
        private set
    var tangents: FloatArray = FloatArray(0)
        private set
    var bitangents: FloatArray = FloatArray(0)
        private set
    val boundsMinMax: FloatArray = FloatArray(6)

    fun ensureCapacity(vertexCount: Int) {
        val needed = vertexCount * 3
        if (positions.size < needed) {
            positions = FloatArray(needed)
            normals = FloatArray(needed)
            tangents = FloatArray(needed)
            bitangents = FloatArray(needed)
        }
    }
}

/**
 * Shared pure-Kotlin distance culling, frustum gating, bend-radius padding, and governor-scaled
 * cadence staggering policy for CPU flexible prim deformation across both Filament
 * ([app.linkpoint.viewer.world.WorldRenderer]) and OpenGL ES
 * ([app.linkpoint.viewer.world.gles.GlesWorldRenderer]).
 */
object SharedFlexiblePrimPolicy {
    /** Match Filament `WorldRenderer.AVATAR_SKIN_DISTANCE` and GLES `AVATAR_SKIN_DISTANCE`. */
    const val MAX_FLEXI_DISTANCE_METERS = 48f
    const val MAX_FLEXI_DISTANCE_SQ = MAX_FLEXI_DISTANCE_METERS * MAX_FLEXI_DISTANCE_METERS

    /** 8 m near-camera frustum guard matching [SharedSceneCuller.NEAR_GUARD_DIST_SQ]. */
    const val NEAR_CAMERA_GUARD_DIST_SQ = SharedSceneCuller.NEAR_GUARD_DIST_SQ
    const val MIN_FRUSTUM_RADIUS = 0.5f

    const val FULL_STEP_DIVISOR = 1
    const val BALANCED_STEP_DIVISOR = 2
    const val CONSERVE_STEP_DIVISOR = 3
    const val BATTERY_SAVER_STEP_DIVISOR = 4

    /**
     * Resolve the flexible prim update cadence divisor from [tier], [batterySaverEnabled], and
     * [thermalPressure].
     *
     * - `FULL`: every frame (`1`)
     * - `BALANCED`: every 2nd frame (`2`)
     * - `CONSERVE` or `THROTTLING`: every 3rd frame (`3`)
     * - `batterySaverEnabled`: every 4th frame (`4`)
     */
    fun resolveStepDivisor(
        tier: AdaptiveFrameGovernor.BudgetTier,
        batterySaverEnabled: Boolean = false,
        thermalPressure: ThermalPressure = ThermalPressure.NONE,
    ): Int {
        val tierDivisor = when (tier) {
            AdaptiveFrameGovernor.BudgetTier.FULL -> FULL_STEP_DIVISOR
            AdaptiveFrameGovernor.BudgetTier.BALANCED -> BALANCED_STEP_DIVISOR
            AdaptiveFrameGovernor.BudgetTier.CONSERVE -> CONSERVE_STEP_DIVISOR
        }
        return when {
            batterySaverEnabled -> maxOf(tierDivisor, BATTERY_SAVER_STEP_DIVISOR)
            thermalPressure == ThermalPressure.THROTTLING -> maxOf(tierDivisor, CONSERVE_STEP_DIVISOR)
            else -> tierDivisor
        }
    }

    /**
     * Resolve the world-space wind direction for flexible prims from an evaluated [WeatherFrame].
     *
     * Falls back to [FlexibleParams.DEFAULT_WIND_DIR] when weather wind drift is inactive or zero
     * so clear-weather frames allocate nothing.
     */
    fun resolveWorldWindDir(weatherFrame: WeatherFrame?): Vec3 {
        if (weatherFrame == null) return FlexibleParams.DEFAULT_WIND_DIR
        val dx = weatherFrame.windDriftX
        val dy = weatherFrame.windDriftY
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-6f || !lenSq.isFinite()) return FlexibleParams.DEFAULT_WIND_DIR
        val invLen = 1f / sqrt(lenSq)
        return Vec3(dx * invLen, dy * invLen, 0f)
    }

    /**
     * Compute a conservative, rotation-invariant world-space bounding sphere radius covering the
     * prim's rest extents plus maximum possible [FlexibleParams] spine bend under any prim
     * orientation (including when world gravity rotates onto local X or Y axes).
     */
    fun expandedBoundingRadius(
        worldHalfExtents: Vec3,
        scale: Vec3,
        flex: FlexibleParams,
    ): Float {
        val baseRadius = worldHalfExtents.length()
        val flexScale = ((flex.softness.coerceIn(0, 3) + 1) * 0.08f) / flex.tension.coerceAtLeast(0.25f)
        val absWind = abs(flex.wind)
        val maxWorldForceX = abs(flex.force.x)
        val maxWorldForceY = abs(flex.force.y)
        val maxWorldForceZ = abs(flex.gravity) * 0.45f + abs(flex.force.z)
        val staticForceMag = sqrt(
            maxWorldForceX * maxWorldForceX +
                maxWorldForceY * maxWorldForceY +
                maxWorldForceZ * maxWorldForceZ,
        )
        val maxLocalBend = (absWind + staticForceMag) * flexScale
        val maxScale = maxOf(abs(scale.x), abs(scale.y), abs(scale.z)).coerceAtLeast(0.01f)
        return (baseRadius + maxLocalBend * maxScale).coerceAtLeast(MIN_FRUSTUM_RADIUS)
    }

    /**
     * Deterministic per-object slot staggering so staggered flexible prim updates spread evenly
     * across [stepDivisor] consecutive frames without per-object state maps.
     */
    fun shouldStepOnFrame(
        localId: Long,
        frameIndex: Long,
        stepDivisor: Int,
    ): Boolean {
        val divisor = stepDivisor.coerceAtLeast(1)
        if (divisor == 1) return true
        val slot = Math.floorMod(localId, divisor.toLong())
        val phase = Math.floorMod(frameIndex, divisor.toLong())
        return slot == phase
    }

    /**
     * Evaluate whether the flexible prim identified by [localId] at [worldCenterPos] should deform
     * and upload vertices on [frameIndex].
     *
     * 1. Rejects prims beyond [maxDistanceMeters] (48 m default).
     * 2. Rejects prims outside [frustumCuller] using [expandedBoundingRadius], except within the
     *    8 m near-camera guard ([NEAR_CAMERA_GUARD_DIST_SQ]).
     * 3. Applies deterministic staggered cadence via [shouldStepOnFrame].
     */
    fun shouldUpdateFlexiPrim(
        localId: Long,
        worldCenterPos: Vec3,
        worldHalfExtents: Vec3,
        scale: Vec3,
        flex: FlexibleParams,
        camX: Float,
        camY: Float,
        camZ: Float,
        frustumCuller: FrustumCuller?,
        frameIndex: Long,
        stepDivisor: Int,
        maxDistanceMeters: Float = MAX_FLEXI_DISTANCE_METERS,
    ): Boolean {
        val dx = worldCenterPos.x - camX
        val dy = worldCenterPos.y - camY
        val dz = worldCenterPos.z - camZ
        val distSq = dx * dx + dy * dy + dz * dz
        val maxDistSq = maxDistanceMeters * maxDistanceMeters
        if (distSq > maxDistSq) return false
        if (frustumCuller != null && distSq > NEAR_CAMERA_GUARD_DIST_SQ) {
            val radius = expandedBoundingRadius(worldHalfExtents, scale, flex)
            if (!frustumCuller.intersectsSphere(worldCenterPos, radius)) return false
        }
        return shouldStepOnFrame(localId, frameIndex, stepDivisor)
    }
}
