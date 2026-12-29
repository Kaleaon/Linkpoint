package app.linkpoint.core.scene

import app.linkpoint.core.net.Incoming
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sin

/**
 * Second Life `EFollowCamAttributes` wire type IDs transmitted inside
 * `SetFollowCamProperties` (`Low 159`) `CameraProperty` blocks (`llfollowcam.h`).
 */
object FollowCamParam {
    const val PITCH = 0
    const val FOCUS_OFFSET = 1
    const val FOCUS_OFFSET_X = 2
    const val FOCUS_OFFSET_Y = 3
    const val FOCUS_OFFSET_Z = 4
    const val POSITION_LAG = 5
    const val FOCUS_LAG = 6
    const val DISTANCE = 7
    const val BEHINDNESS_ANGLE = 8
    const val BEHINDNESS_LAG = 9
    const val POSITION_THRESHOLD = 10
    const val FOCUS_THRESHOLD = 11
    const val ACTIVE = 12
    const val POSITION = 13
    const val POSITION_X = 14
    const val POSITION_Y = 15
    const val POSITION_Z = 16
    const val FOCUS = 17
    const val FOCUS_X = 18
    const val FOCUS_Y = 19
    const val FOCUS_Z = 20
    const val POSITION_LOCKED = 21
    const val FOCUS_LOCKED = 22

    const val MIN_PITCH_DEG = -45f
    const val MAX_PITCH_DEG = 80f
    const val MIN_DISTANCE = 0.5f
    const val MAX_DISTANCE = 50f
    const val MIN_FOCUS_OFFSET = -10f
    const val MAX_FOCUS_OFFSET = 10f
    const val MIN_LAG_SECONDS = 0f
    const val MAX_LAG_SECONDS = 3f
    const val MIN_THRESHOLD_METERS = 0f
    const val MAX_THRESHOLD_METERS = 4f
    const val MIN_BEHINDNESS_ANGLE_DEG = 0f
    const val MAX_BEHINDNESS_ANGLE_DEG = 180f
    const val MAX_WORLD_COORD = 65536f
}

/**
 * Immutable merged follow-camera parameter set for one scripted object (`objectId`).
 * Defaults and clamping ranges match Second Life's `LLFollowCamParams`.
 */
data class FollowCamParams(
    val sourceObjectId: UUID,
    val active: Boolean = false,
    val distance: Float = 3f,
    val pitchDegrees: Float = 0f,
    val focusOffset: Vec3 = Vec3.ZERO,
    val positionLag: Float = 0.1f,
    val focusLag: Float = 0.1f,
    val positionThreshold: Float = 1f,
    val focusThreshold: Float = 1f,
    val behindnessAngleDegrees: Float = 10f,
    val behindnessLag: Float = 0f,
    val explicitPosition: Vec3? = null,
    val explicitPositionSeq: Long = 0L,
    val explicitFocus: Vec3? = null,
    val explicitFocusSeq: Long = 0L,
    val positionLocked: Boolean = false,
    val focusLocked: Boolean = false,
) {
    /** Merge a single `(type, value)` wire property onto this parameter snapshot. */
    fun applyProperty(type: Int, value: Float): FollowCamParams {
        if (!value.isFinite()) return this
        return when (type) {
            FollowCamParam.PITCH -> copy(
                pitchDegrees = value.coerceIn(FollowCamParam.MIN_PITCH_DEG, FollowCamParam.MAX_PITCH_DEG),
            )

            FollowCamParam.FOCUS_OFFSET_X -> copy(
                focusOffset = focusOffset.copy(
                    x = value.coerceIn(FollowCamParam.MIN_FOCUS_OFFSET, FollowCamParam.MAX_FOCUS_OFFSET),
                ),
            )

            FollowCamParam.FOCUS_OFFSET_Y -> copy(
                focusOffset = focusOffset.copy(
                    y = value.coerceIn(FollowCamParam.MIN_FOCUS_OFFSET, FollowCamParam.MAX_FOCUS_OFFSET),
                ),
            )

            FollowCamParam.FOCUS_OFFSET_Z -> copy(
                focusOffset = focusOffset.copy(
                    z = value.coerceIn(FollowCamParam.MIN_FOCUS_OFFSET, FollowCamParam.MAX_FOCUS_OFFSET),
                ),
            )

            FollowCamParam.POSITION_LAG -> copy(
                positionLag = value.coerceIn(FollowCamParam.MIN_LAG_SECONDS, FollowCamParam.MAX_LAG_SECONDS),
            )

            FollowCamParam.FOCUS_LAG -> copy(
                focusLag = value.coerceIn(FollowCamParam.MIN_LAG_SECONDS, FollowCamParam.MAX_LAG_SECONDS),
            )

            FollowCamParam.DISTANCE -> copy(
                distance = value.coerceIn(FollowCamParam.MIN_DISTANCE, FollowCamParam.MAX_DISTANCE),
            )

            FollowCamParam.BEHINDNESS_ANGLE -> copy(
                behindnessAngleDegrees = value.coerceIn(
                    FollowCamParam.MIN_BEHINDNESS_ANGLE_DEG,
                    FollowCamParam.MAX_BEHINDNESS_ANGLE_DEG,
                ),
            )

            FollowCamParam.BEHINDNESS_LAG -> copy(
                behindnessLag = value.coerceIn(FollowCamParam.MIN_LAG_SECONDS, FollowCamParam.MAX_LAG_SECONDS),
            )

            FollowCamParam.POSITION_THRESHOLD -> copy(
                positionThreshold = value.coerceIn(
                    FollowCamParam.MIN_THRESHOLD_METERS,
                    FollowCamParam.MAX_THRESHOLD_METERS,
                ),
            )

            FollowCamParam.FOCUS_THRESHOLD -> copy(
                focusThreshold = value.coerceIn(
                    FollowCamParam.MIN_THRESHOLD_METERS,
                    FollowCamParam.MAX_THRESHOLD_METERS,
                ),
            )

            FollowCamParam.ACTIVE -> copy(active = value != 0f)

            FollowCamParam.POSITION_X -> {
                val base = explicitPosition ?: Vec3.ZERO
                copy(explicitPosition = base.copy(x = clampCoord(value)))
            }

            FollowCamParam.POSITION_Y -> {
                val base = explicitPosition ?: Vec3.ZERO
                copy(explicitPosition = base.copy(y = clampCoord(value)))
            }

            FollowCamParam.POSITION_Z -> {
                val base = explicitPosition ?: Vec3.ZERO
                copy(explicitPosition = base.copy(z = clampCoord(value)))
            }

            FollowCamParam.FOCUS_X -> {
                val base = explicitFocus ?: Vec3.ZERO
                copy(explicitFocus = base.copy(x = clampCoord(value)))
            }

            FollowCamParam.FOCUS_Y -> {
                val base = explicitFocus ?: Vec3.ZERO
                copy(explicitFocus = base.copy(y = clampCoord(value)))
            }

            FollowCamParam.FOCUS_Z -> {
                val base = explicitFocus ?: Vec3.ZERO
                copy(explicitFocus = base.copy(z = clampCoord(value)))
            }

            FollowCamParam.POSITION_LOCKED -> copy(positionLocked = value != 0f)

            FollowCamParam.FOCUS_LOCKED -> copy(focusLocked = value != 0f)

            else -> this
        }
    }

    /** Merge an ordered list of wire properties from one `SetFollowCamProperties` packet. */
    fun applyProperties(properties: List<Incoming.FollowCamProperty>): FollowCamParams {
        if (properties.isEmpty()) return this
        var updated = this
        var touchedPosition = false
        var touchedFocus = false
        for (prop in properties) {
            if (!prop.value.isFinite()) continue
            when (prop.type) {
                FollowCamParam.POSITION_X,
                FollowCamParam.POSITION_Y,
                FollowCamParam.POSITION_Z,
                -> touchedPosition = true

                FollowCamParam.FOCUS_X,
                FollowCamParam.FOCUS_Y,
                FollowCamParam.FOCUS_Z,
                -> touchedFocus = true
            }
            updated = updated.applyProperty(prop.type, prop.value)
        }
        if (touchedPosition) {
            updated = updated.copy(explicitPositionSeq = updated.explicitPositionSeq + 1L)
        }
        if (touchedFocus) {
            updated = updated.copy(explicitFocusSeq = updated.explicitFocusSeq + 1L)
        }
        return updated
    }

    companion object {
        private fun clampCoord(v: Float): Float = v.coerceIn(-FollowCamParam.MAX_WORLD_COORD, FollowCamParam.MAX_WORLD_COORD)
    }
}

/**
 * Ordered per-object follow-camera source stack.
 *
 * Keeps separate merged [FollowCamParams] entries keyed by `objectId` so multiple scripts
 * (for example a combat HUD and a scripted seat) do not clobber each other. The most recently
 * updated entry with `active == true` is exposed as the active snapshot; clearing or deactivating
 * it automatically falls back to the previous active source.
 */
class FollowCamSourceStack(
    private val maxSources: Int = DEFAULT_MAX_SOURCES,
) {
    private val entries = LinkedHashMap<UUID, FollowCamParams>()

    /** Merge [properties] into [objectId]'s entry, promote it to top of stack, and return the active snapshot. */
    fun applyProperties(
        objectId: UUID,
        properties: List<Incoming.FollowCamProperty>,
    ): FollowCamParams? {
        val existing = entries.remove(objectId) ?: FollowCamParams(sourceObjectId = objectId)
        val merged = existing.applyProperties(properties)
        entries[objectId] = merged
        while (entries.size > maxSources) {
            val oldestKey = entries.entries.firstOrNull()?.key ?: break
            val _ = entries.remove(oldestKey)
        }
        return activeParams()
    }

    /** Remove [objectId] from the stack and return the remaining active snapshot (or null). */
    fun clearObject(objectId: UUID): FollowCamParams? {
        val _ = entries.remove(objectId)
        return activeParams()
    }

    /** Remove all [objectIds] from the stack and return the remaining active snapshot (or null). */
    fun clearObjects(objectIds: Collection<UUID>): FollowCamParams? {
        if (objectIds.isNotEmpty() && entries.isNotEmpty()) {
            for (objectId in objectIds) {
                val _ = entries.remove(objectId)
            }
        }
        return activeParams()
    }

    /**
     * Retain only entries whose source object ID is in [keepIds], preserving recency order of
     * surviving entries, and return the remaining active snapshot (or null).
     */
    fun retainObjects(keepIds: Set<UUID>): FollowCamParams? {
        if (keepIds.isEmpty()) {
            entries.clear()
            return null
        }
        val _ = entries.keys.retainAll(keepIds)
        return activeParams()
    }

    /** Clear all follow-camera sources from the stack. */
    fun clearAll() {
        entries.clear()
    }

    /** Return the most recently updated entry with [FollowCamParams.active] == true, or null. */
    fun activeParams(): FollowCamParams? {
        var result: FollowCamParams? = null
        for (params in entries.values) {
            if (params.active) {
                result = params
            }
        }
        return result
    }

    /** Snapshot of all tracked source object IDs currently in the registry. */
    fun objectIds(): Set<UUID> = LinkedHashSet(entries.keys)

    /** Number of tracked sources currently in the registry. */
    val size: Int
        get() = entries.size

    companion object {
        const val DEFAULT_MAX_SOURCES = 64
    }
}

/**
 * Pure-Kotlin stateful follow-camera controller owned by [CameraRig].
 *
 * Smoothly integrates scripted camera position and focus with frame `dt` (clamped to `[0, 0.1]s`)
 * respecting LSL distance, pitch, focus offset, explicit position/focus, lock flags, lag time
 * constants, threshold deadzones, behindness cone & lag, and RLVa distance limits.
 */
class FollowCamController {
    var activeParams: FollowCamParams? = null
        private set

    val isActive: Boolean
        get() = activeParams?.active == true

    private var initialized: Boolean = false
    private var currentPosition: Vec3 = Vec3.ZERO
    private var currentFocus: Vec3 = Vec3.ZERO
    private var appliedSourceId: UUID? = null
    private var appliedPositionSeq: Long = 0L
    private var appliedFocusSeq: Long = 0L

    /** Apply a new active [FollowCamParams] snapshot (or clear when null/inactive). */
    fun applyParams(params: FollowCamParams?) {
        if (params == null || !params.active) {
            clear()
            return
        }
        val sourceChanged = params.sourceObjectId != appliedSourceId
        activeParams = params
        if (sourceChanged) {
            appliedSourceId = params.sourceObjectId
            appliedPositionSeq = 0L
            appliedFocusSeq = 0L
            initialized = false
        }
    }

    /**
     * Reset damped integrator initialization without clearing [activeParams] or [appliedSourceId],
     * so resuming a suspended follow-camera re-anchors cleanly onto the avatar's current pose.
     */
    fun resetIntegrator() {
        initialized = false
    }

    /** Clear all active follow-camera parameters and damped state. */
    fun clear() {
        activeParams = null
        initialized = false
        currentPosition = Vec3.ZERO
        currentFocus = Vec3.ZERO
        appliedSourceId = null
        appliedPositionSeq = 0L
        appliedFocusSeq = 0L
    }

    /** Copy full follow-camera parameters and damped integrator state from [other] (e.g. backend swap). */
    fun copyFrom(other: FollowCamController) {
        activeParams = other.activeParams
        initialized = other.initialized
        currentPosition = other.currentPosition
        currentFocus = other.currentFocus
        appliedSourceId = other.appliedSourceId
        appliedPositionSeq = other.appliedPositionSeq
        appliedFocusSeq = other.appliedFocusSeq
    }

    /**
     * Advance damped follow-camera position and focus by [dtSeconds].
     * Clamps [dtSeconds] to `[0f, MAX_DT_SECONDS]` and ignores non-finite inputs so background
     * pauses or bad telemetry never produce NaN or exploding poses.
     */
    fun step(
        dtSeconds: Float,
        avatarPos: Vec3,
        avatarEyeHeight: Float,
        avatarHeadingRad: Float,
        minDistanceLimit: Float? = null,
        maxDistanceLimit: Float? = null,
    ) {
        val params = activeParams?.takeIf { it.active } ?: return
        val dt = if (dtSeconds.isFinite()) dtSeconds.coerceIn(0f, MAX_DT_SECONDS) else 0f
        val safeHeading = if (avatarHeadingRad.isFinite()) CameraRig.wrapAngle(avatarHeadingRad) else 0f
        val head = safeHead(avatarPos, avatarEyeHeight)
        val targetFocus = head + rotateHorizontal(params.focusOffset, safeHeading)
        val effDistance = clampDistance(params.distance, minDistanceLimit, maxDistanceLimit)
        val pitchRad = params.pitchDegrees * DEG_TO_RAD

        if (!initialized) {
            val explicitFocus = params.explicitFocus
            currentFocus = if (explicitFocus != null && (params.focusLocked || params.explicitFocusSeq != appliedFocusSeq)) {
                explicitFocus
            } else {
                targetFocus
            }
            val explicitPos = params.explicitPosition
            currentPosition = if (explicitPos != null && (params.positionLocked || params.explicitPositionSeq != appliedPositionSeq)) {
                explicitPos
            } else {
                trailingPosition(
                    focus = currentFocus,
                    yaw = safeHeading,
                    pitchRad = pitchRad,
                    distance = effDistance,
                )
            }
            appliedPositionSeq = params.explicitPositionSeq
            appliedFocusSeq = params.explicitFocusSeq
            initialized = true
            return
        }

        // Apply one-shot or locked explicit focus updates.
        val explicitFocus = params.explicitFocus
        if (explicitFocus != null && (params.focusLocked || params.explicitFocusSeq != appliedFocusSeq)) {
            currentFocus = explicitFocus
            appliedFocusSeq = params.explicitFocusSeq
        } else if (!params.focusLocked) {
            currentFocus = stepTowardWithThreshold(
                current = currentFocus,
                target = targetFocus,
                threshold = params.focusThreshold,
                lagSeconds = params.focusLag,
                dt = dt,
            )
        }

        // Apply one-shot or locked explicit position updates.
        val explicitPos = params.explicitPosition
        if (explicitPos != null && (params.positionLocked || params.explicitPositionSeq != appliedPositionSeq)) {
            currentPosition = explicitPos
            appliedPositionSeq = params.explicitPositionSeq
        } else if (!params.positionLocked) {
            val horizDeltaX = currentFocus.x - currentPosition.x
            val horizDeltaY = currentFocus.y - currentPosition.y
            val currentCamYaw = if (horizDeltaX * horizDeltaX + horizDeltaY * horizDeltaY > 1e-8f) {
                atan2(horizDeltaY, horizDeltaX)
            } else {
                safeHeading
            }

            // 1. Translational tracking toward trailing distance/pitch at current yaw (subject to positionThreshold & positionLag).
            val desiredPos = trailingPosition(
                focus = currentFocus,
                yaw = currentCamYaw,
                pitchRad = pitchRad,
                distance = effDistance,
            )
            currentPosition = stepTowardWithThreshold(
                current = currentPosition,
                target = desiredPos,
                threshold = params.positionThreshold,
                lagSeconds = params.positionLag,
                dt = dt,
            )

            // 2. Behindness rotation around currentFocus (independent of translational positionThreshold).
            val postDeltaX = currentFocus.x - currentPosition.x
            val postDeltaY = currentFocus.y - currentPosition.y
            if (postDeltaX * postDeltaX + postDeltaY * postDeltaY > 1e-8f) {
                val postCamYaw = atan2(postDeltaY, postDeltaX)
                val coneRad = params.behindnessAngleDegrees * DEG_TO_RAD
                val angleDiff = CameraRig.wrapAngle(safeHeading - postCamYaw)
                if (abs(angleDiff) > coneRad) {
                    val targetYaw = CameraRig.wrapAngle(safeHeading - sign(angleDiff) * coneRad)
                    val yawAlpha = dampingAlpha(dt, params.behindnessLag)
                    val deltaYaw = CameraRig.wrapAngle(targetYaw - postCamYaw) * yawAlpha
                    val rel = currentPosition - currentFocus
                    currentPosition = currentFocus + rotateHorizontal(rel, deltaYaw)
                }
            }
        }
    }

    /**
     * Resolve the current follow-camera [CameraPose] (or null when inactive), enforcing active
     * RLVa distance limits on the resolved eye-to-center distance.
     */
    fun resolvePose(
        avatarPos: Vec3,
        avatarEyeHeight: Float,
        fallbackHeadingRad: Float,
        fovDegrees: Float,
        minDistanceLimit: Float? = null,
        maxDistanceLimit: Float? = null,
    ): CameraPose? {
        val params = activeParams?.takeIf { it.active } ?: return null
        if (!initialized) {
            step(
                dtSeconds = 0f,
                avatarPos = avatarPos,
                avatarEyeHeight = avatarEyeHeight,
                avatarHeadingRad = fallbackHeadingRad,
                minDistanceLimit = minDistanceLimit,
                maxDistanceLimit = maxDistanceLimit,
            )
        }

        val center = if (isFiniteVec(currentFocus)) currentFocus else safeHead(avatarPos, avatarEyeHeight)
        var eye = if (isFiniteVec(currentPosition)) {
            currentPosition
        } else {
            val effDist = clampDistance(params.distance, minDistanceLimit, maxDistanceLimit)
            trailingPosition(center, fallbackHeadingRad, params.pitchDegrees * DEG_TO_RAD, effDist)
        }

        // Enforce active RLVa distance bounds on the resolved eye-to-focus distance.
        if (minDistanceLimit != null || maxDistanceLimit != null) {
            val hi = maxDistanceLimit?.coerceIn(0f, CameraRig.MAX_DISTANCE) ?: CameraRig.MAX_DISTANCE
            val lo = minOf(minDistanceLimit?.coerceIn(0f, CameraRig.MAX_DISTANCE) ?: 0f, hi)
            val offset = eye - center
            val dist = offset.length()
            val clampedDist = dist.coerceIn(lo, hi)
            if (abs(clampedDist - dist) > 1e-4f) {
                val safeHeading = if (fallbackHeadingRad.isFinite()) fallbackHeadingRad else 0f
                val dir = offset.normalized(1e-6f, Vec3(-cos(safeHeading), -sin(safeHeading), 0f))
                eye = center + dir * clampedDist
            }
        }

        return CameraPose(
            eye = eye,
            center = center,
            fovYDegrees = fovDegrees,
        )
    }

    companion object {
        const val MAX_DT_SECONDS = 0.1f
        private const val DEG_TO_RAD = (PI / 180.0).toFloat()

        internal fun dampingAlpha(dt: Float, lagSeconds: Float): Float {
            if (lagSeconds <= 1e-4f) return 1f
            if (dt <= 0f) return 0f
            return (1.0 - exp((-dt / lagSeconds).toDouble())).toFloat().coerceIn(0f, 1f)
        }

        private fun stepTowardWithThreshold(
            current: Vec3,
            target: Vec3,
            threshold: Float,
            lagSeconds: Float,
            dt: Float,
        ): Vec3 {
            val delta = target - current
            val dist = delta.length()
            if (!dist.isFinite() || dist <= threshold || dist <= 1e-6f) {
                return current
            }
            val goal = if (threshold > 0f) {
                target - delta * (threshold / dist)
            } else {
                target
            }
            val alpha = dampingAlpha(dt, lagSeconds)
            return current + (goal - current) * alpha
        }

        private fun trailingPosition(
            focus: Vec3,
            yaw: Float,
            pitchRad: Float,
            distance: Float,
        ): Vec3 {
            val horiz = distance * cos(pitchRad)
            return Vec3(
                x = focus.x - cos(yaw) * horiz,
                y = focus.y - sin(yaw) * horiz,
                z = focus.z + distance * sin(pitchRad),
            )
        }

        private fun rotateHorizontal(v: Vec3, headingRad: Float): Vec3 {
            if (v == Vec3.ZERO) return Vec3.ZERO
            val c = cos(headingRad)
            val s = sin(headingRad)
            return Vec3(
                x = v.x * c - v.y * s,
                y = v.x * s + v.y * c,
                z = v.z,
            )
        }

        private fun clampDistance(
            requested: Float,
            minDistanceLimit: Float?,
            maxDistanceLimit: Float?,
        ): Float {
            val hi = maxDistanceLimit?.coerceIn(0f, CameraRig.MAX_DISTANCE) ?: FollowCamParam.MAX_DISTANCE
            val lo = minOf(
                minDistanceLimit?.coerceIn(0f, CameraRig.MAX_DISTANCE) ?: FollowCamParam.MIN_DISTANCE,
                hi,
            )
            return requested.coerceIn(lo, hi)
        }

        private fun safeHead(avatarPos: Vec3, avatarEyeHeight: Float): Vec3 {
            val x = if (avatarPos.x.isFinite()) avatarPos.x else 0f
            val y = if (avatarPos.y.isFinite()) avatarPos.y else 0f
            val z = if (avatarPos.z.isFinite()) avatarPos.z else 0f
            val eyeZ = if (avatarEyeHeight.isFinite()) avatarEyeHeight else 1.62f
            return Vec3(x, y, z + eyeZ)
        }

        private fun isFiniteVec(v: Vec3): Boolean = v.x.isFinite() && v.y.isFinite() && v.z.isFinite()
    }
}
