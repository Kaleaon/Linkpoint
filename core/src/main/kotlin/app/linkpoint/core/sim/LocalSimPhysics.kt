package app.linkpoint.core.sim

import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.Messages
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure-Kotlin fixed-rate avatar physics step module for [LocalGridServer].
 *
 * Integrates walk, run, strafe, fly, turn-rate yaw, jump, crouch, continuous gravity,
 * sit/stand state, axis-sliding AABB prim collisions, and region boundary clamping
 * using a fixed tick interval [FIXED_DT] so avatar motion is independent of UDP packet rate.
 */
object LocalSimPhysics {
    const val TICK_HZ: Int = 20
    const val TICK_INTERVAL_MS: Long = 1000L / TICK_HZ
    const val FIXED_DT: Float = 1f / TICK_HZ

    const val AVATAR_RADIUS: Float = 0.35f
    const val STANDING_HALF_HEIGHT: Float = 1.0f
    const val CROUCH_HALF_HEIGHT: Float = 0.6f
    const val SIT_GROUND_HALF_HEIGHT: Float = 0.5f
    const val DEFAULT_SIT_CLEARANCE: Float = 0.5f

    const val WALK_SPEED: Float = 3.2f
    const val RUN_SPEED: Float = 5.2f
    const val CROUCH_SPEED: Float = 1.8f
    const val FLY_SPEED: Float = 8.0f
    const val FAST_FLY_SPEED: Float = 14.0f
    const val FLY_VERTICAL_SPEED: Float = 5.0f
    const val TURN_RATE_RAD_PER_SEC: Float = 1.8f

    const val JUMP_VELOCITY: Float = 6.0f
    const val GRAVITY: Float = 9.81f
    const val MAX_FALL_SPEED: Float = 45.0f

    const val REGION_MIN: Float = 1.0f
    const val REGION_MAX: Float = 255.0f
    const val MAX_ALTITUDE: Float = 4096.0f

    private const val VERTICAL_OVERLAP_EPSILON: Float = 0.05f

    data class PrimCollider(
        val localId: Long,
        val x: Float,
        val y: Float,
        val z: Float,
        val sx: Float,
        val sy: Float,
        val sz: Float,
    ) {
        val minX: Float get() = x - sx * 0.5f
        val maxX: Float get() = x + sx * 0.5f
        val minY: Float get() = y - sy * 0.5f
        val maxY: Float get() = y + sy * 0.5f
        val minZ: Float get() = z - sz * 0.5f
        val maxZ: Float get() = z + sz * 0.5f
    }

    data class AvatarPhysicsState(
        val x: Float,
        val y: Float,
        val z: Float,
        val vx: Float = 0f,
        val vy: Float = 0f,
        val vz: Float = 0f,
        val yaw: Float = 0f,
        val angularVelZ: Float = 0f,
        val flying: Boolean = false,
        val grounded: Boolean = true,
        val crouching: Boolean = false,
        val seatedOnLocalId: Long = 0L,
        val sittingOnGround: Boolean = false,
        val standX: Float = x,
        val standY: Float = y,
        val standZ: Float = z,
        val sitLocalX: Float = 0f,
        val sitLocalY: Float = 0f,
        val sitLocalZ: Float = 0f,
        val supportHeight: Float = 0f,
    ) {
        val isSeated: Boolean get() = seatedOnLocalId != 0L || sittingOnGround
        val halfHeight: Float
            get() = when {
                sittingOnGround -> SIT_GROUND_HALF_HEIGHT
                crouching -> CROUCH_HALF_HEIGHT
                else -> STANDING_HALF_HEIGHT
            }
    }

    data class AvatarControlInput(
        val controlFlags: Long = 0L,
        val alwaysRun: Boolean = false,
    )

    /** Returns true if an avatar AABB centered at ([x], [y], [z]) intersects any [PrimCollider]. */
    fun intersectsAnyCollider(
        x: Float,
        y: Float,
        z: Float,
        halfHeight: Float = STANDING_HALF_HEIGHT,
        colliders: List<PrimCollider>,
    ): Boolean {
        val aMinX = x - AVATAR_RADIUS
        val aMaxX = x + AVATAR_RADIUS
        val aMinY = y - AVATAR_RADIUS
        val aMaxY = y + AVATAR_RADIUS
        val aMinZ = z - halfHeight
        val aMaxZ = z + halfHeight
        return colliders.any { c ->
            aMaxX > c.minX && aMinX < c.maxX &&
                aMaxY > c.minY && aMinY < c.maxY &&
                aMaxZ > c.minZ && aMinZ < c.maxZ
        }
    }

    /** Default parent-local Z offset placing a seated avatar on top of [prim]. */
    fun defaultSitOffsetZ(prim: PrimCollider): Float = prim.sz * 0.5f + DEFAULT_SIT_CLEARANCE

    /** Transition an avatar into seated state parented to [prim]. */
    fun sitOnPrim(
        state: AvatarPhysicsState,
        prim: PrimCollider,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        offsetZ: Float = 0f,
    ): AvatarPhysicsState {
        val hasCustomOffset = offsetX != 0f || offsetY != 0f || offsetZ != 0f
        val localX = if (hasCustomOffset) offsetX else 0f
        val localY = if (hasCustomOffset) offsetY else 0f
        val localZ = if (hasCustomOffset) offsetZ else defaultSitOffsetZ(prim)
        val savedStandX = if (state.isSeated) state.standX else state.x
        val savedStandY = if (state.isSeated) state.standY else state.y
        val savedStandZ = if (state.isSeated) state.standZ else state.z
        return state.copy(
            x = prim.x + localX,
            y = prim.y + localY,
            z = prim.z + localZ,
            vx = 0f,
            vy = 0f,
            vz = 0f,
            angularVelZ = 0f,
            flying = false,
            grounded = true,
            crouching = false,
            seatedOnLocalId = prim.localId,
            sittingOnGround = false,
            standX = savedStandX,
            standY = savedStandY,
            standZ = savedStandZ,
            sitLocalX = localX,
            sitLocalY = localY,
            sitLocalZ = localZ,
            supportHeight = prim.maxZ,
        )
    }

    /** Advance avatar physics state by [dt] seconds under [input] against [colliders] and flat [terrainHeight]. */
    fun step(
        state: AvatarPhysicsState,
        input: AvatarControlInput,
        colliders: List<PrimCollider>,
        terrainHeight: Float,
        dt: Float = FIXED_DT,
    ): AvatarPhysicsState {
        if (!dt.isFinite() || dt <= 0f) return state
        val flags = input.controlFlags

        // 1. Handle STAND_UP first so seated avatars can always stand.
        if ((flags and AgentControl.STAND_UP) != 0L && state.isSeated) {
            val baseX = (if (state.seatedOnLocalId != 0L) state.standX else state.x).coerceIn(REGION_MIN, REGION_MAX)
            val baseY = (if (state.seatedOnLocalId != 0L) state.standY else state.y).coerceIn(REGION_MIN, REGION_MAX)
            val supportRefZ = if (state.seatedOnLocalId != 0L) state.standZ else state.z
            val supportRefHalfH = if (state.seatedOnLocalId != 0L) STANDING_HALF_HEIGHT else state.halfHeight
            val supportHeight = computeSupportHeight(baseX, baseY, supportRefZ, supportRefHalfH, terrainHeight, colliders)
            val ceilingHeight = computeCeilingHeight(baseX, baseY, supportHeight + VERTICAL_OVERLAP_EPSILON, 0f, colliders)
            val minStandZ = supportHeight + STANDING_HALF_HEIGHT
            val canStand = supportHeight + 2f * STANDING_HALF_HEIGHT <= ceilingHeight
            val canCrouch = supportHeight + 2f * CROUCH_HALF_HEIGHT <= ceilingHeight
            val crouchingAfterStand: Boolean
            val baseZ: Float
            val groundedAfterStand: Boolean
            if (canStand) {
                crouchingAfterStand = false
                val ceilingZ = max(minStandZ, ceilingHeight - STANDING_HALF_HEIGHT)
                baseZ = max(state.standZ, minStandZ).coerceAtMost(ceilingZ).coerceAtMost(MAX_ALTITUDE)
                groundedAfterStand = baseZ <= minStandZ + 0.01f
            } else if (canCrouch) {
                crouchingAfterStand = true
                baseZ = (supportHeight + CROUCH_HALF_HEIGHT).coerceAtMost(MAX_ALTITUDE)
                groundedAfterStand = true
            } else {
                crouchingAfterStand = true
                baseZ = min(minStandZ, max(supportHeight, ceilingHeight - CROUCH_HALF_HEIGHT)).coerceAtMost(MAX_ALTITUDE)
                groundedAfterStand = true
            }
            return state.copy(
                x = baseX,
                y = baseY,
                z = baseZ,
                vx = 0f,
                vy = 0f,
                vz = 0f,
                angularVelZ = 0f,
                flying = false,
                grounded = groundedAfterStand,
                crouching = crouchingAfterStand,
                seatedOnLocalId = 0L,
                sittingOnGround = false,
                standX = baseX,
                standY = baseY,
                standZ = baseZ,
                sitLocalX = 0f,
                sitLocalY = 0f,
                sitLocalZ = 0f,
                supportHeight = supportHeight,
            )
        }

        // 2. Handle SIT_ON_GROUND when grounded and not flying.
        if ((flags and AgentControl.SIT_ON_GROUND) != 0L &&
            !state.isSeated &&
            state.grounded &&
            !state.flying &&
            (flags and AgentControl.FLY) == 0L
        ) {
            val supportHeight = computeSupportHeight(state.x, state.y, state.z, state.halfHeight, terrainHeight, colliders)
            val groundSitZ = supportHeight + SIT_GROUND_HALF_HEIGHT
            return state.copy(
                z = groundSitZ,
                vx = 0f,
                vy = 0f,
                vz = 0f,
                angularVelZ = 0f,
                flying = false,
                grounded = true,
                crouching = false,
                seatedOnLocalId = 0L,
                sittingOnGround = true,
                standX = state.x,
                standY = state.y,
                standZ = max(state.z, supportHeight + STANDING_HALF_HEIGHT),
                sitLocalX = 0f,
                sitLocalY = 0f,
                sitLocalZ = 0f,
                supportHeight = supportHeight,
            )
        }

        // 3. While seated, locomotion is locked until STAND_UP.
        if (state.isSeated) {
            return if (state.vx != 0f || state.vy != 0f || state.vz != 0f || state.angularVelZ != 0f) {
                state.copy(vx = 0f, vy = 0f, vz = 0f, angularVelZ = 0f)
            } else {
                state
            }
        }

        // 4. Integrate turn-rate yaw from TURN_LEFT / TURN_RIGHT / YAW_POS / YAW_NEG.
        val turnLeft = (flags and (AgentControl.TURN_LEFT or AgentControl.YAW_POS)) != 0L
        val turnRight = (flags and (AgentControl.TURN_RIGHT or AgentControl.YAW_NEG)) != 0L
        val turnDir = (if (turnLeft) 1f else 0f) - (if (turnRight) 1f else 0f)
        val angularVelZ = turnDir * TURN_RATE_RAD_PER_SEC
        val yaw = if (turnDir != 0f) {
            Messages.wrapAngle(state.yaw + angularVelZ * dt)
        } else {
            state.yaw
        }

        // 5. Decode directional controls.
        val forward = (if ((flags and (AgentControl.AT_POS or AgentControl.NUDGE_AT_POS)) != 0L) 1f else 0f) -
            (if ((flags and (AgentControl.AT_NEG or AgentControl.NUDGE_AT_NEG)) != 0L) 1f else 0f)
        val strafe = (if ((flags and (AgentControl.LEFT_POS or AgentControl.NUDGE_LEFT_POS)) != 0L) 1f else 0f) -
            (if ((flags and (AgentControl.LEFT_NEG or AgentControl.NUDGE_LEFT_NEG)) != 0L) 1f else 0f)
        val up = (if ((flags and (AgentControl.UP_POS or AgentControl.NUDGE_UP_POS)) != 0L) 1f else 0f) -
            (if ((flags and (AgentControl.UP_NEG or AgentControl.NUDGE_UP_NEG)) != 0L) 1f else 0f)
        val flying = (flags and AgentControl.FLY) != 0L
        val fast = input.alwaysRun ||
            (flags and (AgentControl.FAST_AT or AgentControl.FAST_LEFT or AgentControl.FAST_UP)) != 0L

        // Normalize diagonal horizontal input so strafing + forward doesn't exceed max speed.
        val inputMag = hypot(forward, strafe)
        val normForward = if (inputMag > 1f) forward / inputMag else forward
        val normStrafe = if (inputMag > 1f) strafe / inputMag else strafe

        val cosY = cos(yaw)
        val sinY = sin(yaw)
        val worldDirX = normForward * cosY - normStrafe * sinY
        val worldDirY = normForward * sinY + normStrafe * cosY

        val prevHalfH = state.halfHeight
        var grounded = state.grounded
        var crouching = state.crouching
        var vz = state.vz
        var wantCrouch = false

        if (flying) {
            grounded = false
            crouching = false
            vz = up * FLY_VERTICAL_SPEED
        } else {
            val wantJump = (flags and (AgentControl.UP_POS or AgentControl.NUDGE_UP_POS)) != 0L
            wantCrouch = (flags and (AgentControl.UP_NEG or AgentControl.NUDGE_UP_NEG)) != 0L
            if (grounded) {
                val mustStayCrouched = if (state.crouching && !wantCrouch) {
                    val currentSupport = computeSupportHeight(state.x, state.y, state.z, prevHalfH, terrainHeight, colliders)
                    val currentCeiling = computeCeilingHeight(state.x, state.y, state.z, prevHalfH, colliders)
                    currentSupport + 2f * STANDING_HALF_HEIGHT > currentCeiling
                } else {
                    false
                }
                if (wantJump && !mustStayCrouched) {
                    vz = JUMP_VELOCITY
                    grounded = false
                    crouching = false
                } else {
                    crouching = wantCrouch || mustStayCrouched
                    vz = 0f
                }
            } else {
                crouching = false
                vz = (vz - GRAVITY * dt).coerceAtLeast(-MAX_FALL_SPEED)
            }
        }

        val speed = when {
            flying -> if (fast) FAST_FLY_SPEED else FLY_SPEED
            crouching -> CROUCH_SPEED
            fast -> RUN_SPEED
            else -> WALK_SPEED
        }
        var vx = worldDirX * speed
        var vy = worldDirY * speed

        var halfH = if (crouching) CROUCH_HALF_HEIGHT else STANDING_HALF_HEIGHT

        // 6. Horizontal integration with axis-sliding AABB prim collision resolution.
        var x = state.x + vx * dt
        var y = state.y

        // Resolve X axis first.
        for (c in colliders) {
            if (!verticalOverlaps(state.z, halfH, c)) continue
            if (horizontalOverlaps(x, y, c)) {
                x = resolveAxis(state.x, x, vx, c.minX, c.maxX)
                vx = 0f
            }
        }
        val clampedX = x.coerceIn(REGION_MIN, REGION_MAX)
        if (clampedX != x) {
            x = clampedX
            vx = 0f
        }

        // Resolve Y axis second (allows sliding along X-blocked faces and vice versa).
        y = state.y + vy * dt
        for (c in colliders) {
            if (!verticalOverlaps(state.z, halfH, c)) continue
            if (horizontalOverlaps(x, y, c)) {
                y = resolveAxis(state.y, y, vy, c.minY, c.maxY)
                vy = 0f
            }
        }
        val clampedY = y.coerceIn(REGION_MIN, REGION_MAX)
        if (clampedY != y) {
            y = clampedY
            vy = 0f
        }

        // 7. Vertical integration, prim-top support, ceiling clamping, and terrain landing.
        val supportHeight = computeSupportHeight(x, y, state.z, prevHalfH, terrainHeight, colliders)
        val ceilingHeight = computeCeilingHeight(x, y, state.z, prevHalfH, colliders)
        if (!flying && grounded && !wantCrouch && (state.crouching || crouching)) {
            crouching = supportHeight + 2f * STANDING_HALF_HEIGHT > ceilingHeight
            halfH = if (crouching) CROUCH_HALF_HEIGHT else STANDING_HALF_HEIGHT
        }
        val floorZ = supportHeight + halfH
        val ceilingZ = max(floorZ, ceilingHeight - halfH)
        var z: Float
        if (flying) {
            val nextZ = state.z + vz * dt
            z = nextZ.coerceIn(floorZ, ceilingZ)
            if (z <= floorZ && vz < 0f) vz = 0f
            if (nextZ >= ceilingZ && vz > 0f) {
                z = ceilingZ
                vz = 0f
            }
            grounded = false
        } else if (grounded) {
            // Check if the avatar walked off an elevated prim top.
            if (state.z - prevHalfH > floorZ - halfH + 0.05f) {
                grounded = false
                vz = (-GRAVITY * dt).coerceAtLeast(-MAX_FALL_SPEED)
                z = max(state.z + vz * dt, floorZ)
                if (z <= floorZ) {
                    z = floorZ
                    vz = 0f
                    grounded = true
                }
            } else {
                z = floorZ
                vz = 0f
            }
        } else {
            val nextZ = state.z + vz * dt
            if (vz <= 0f && nextZ <= floorZ) {
                z = floorZ
                vz = 0f
                grounded = true
            } else if (vz > 0f && nextZ >= ceilingZ) {
                z = ceilingZ
                vz = 0f
                grounded = false
            } else if (nextZ > MAX_ALTITUDE) {
                z = MAX_ALTITUDE
                vz = 0f
            } else {
                z = nextZ
                grounded = false
            }
        }

        return state.copy(
            x = x,
            y = y,
            z = z,
            vx = vx,
            vy = vy,
            vz = vz,
            yaw = yaw,
            angularVelZ = angularVelZ,
            flying = flying,
            grounded = grounded,
            crouching = crouching,
            standX = x,
            standY = y,
            standZ = z,
            supportHeight = supportHeight,
        )
    }

    private fun verticalOverlaps(z: Float, halfH: Float, c: PrimCollider): Boolean {
        val aMinZ = z - halfH
        val aMaxZ = z + halfH
        return aMaxZ > c.minZ + VERTICAL_OVERLAP_EPSILON && aMinZ < c.maxZ - VERTICAL_OVERLAP_EPSILON
    }

    private fun horizontalOverlaps(x: Float, y: Float, c: PrimCollider): Boolean = (x + AVATAR_RADIUS) > c.minX && (x - AVATAR_RADIUS) < c.maxX &&
        (y + AVATAR_RADIUS) > c.minY && (y - AVATAR_RADIUS) < c.maxY

    private fun resolveAxis(oldPos: Float, newPos: Float, vel: Float, cMin: Float, cMax: Float): Float = when {
        vel > 0f -> min(newPos, cMin - AVATAR_RADIUS)

        vel < 0f -> max(newPos, cMax + AVATAR_RADIUS)

        else -> {
            val pushNeg = abs(oldPos - (cMin - AVATAR_RADIUS))
            val pushPos = abs(oldPos - (cMax + AVATAR_RADIUS))
            if (pushNeg <= pushPos) cMin - AVATAR_RADIUS else cMax + AVATAR_RADIUS
        }
    }

    /** Highest walkable floor surface (terrain or top face of any prim currently under the avatar's feet). */
    private fun computeSupportHeight(
        x: Float,
        y: Float,
        currentZ: Float,
        currentHalfH: Float,
        terrainHeight: Float,
        colliders: List<PrimCollider>,
    ): Float {
        var support = terrainHeight
        val feetZ = currentZ - currentHalfH
        for (i in colliders.indices) {
            val c = colliders[i]
            if (horizontalOverlaps(x, y, c) && feetZ >= c.maxZ - VERTICAL_OVERLAP_EPSILON) {
                support = max(support, c.maxZ)
            }
        }
        return support
    }

    /** Lowest overhead ceiling surface (bottom face of any prim currently above the avatar's head), or [MAX_ALTITUDE]. */
    private fun computeCeilingHeight(
        x: Float,
        y: Float,
        currentZ: Float,
        currentHalfH: Float,
        colliders: List<PrimCollider>,
    ): Float {
        var ceiling = MAX_ALTITUDE
        val headZ = currentZ + currentHalfH
        for (i in colliders.indices) {
            val c = colliders[i]
            if (horizontalOverlaps(x, y, c) && headZ <= c.minZ + VERTICAL_OVERLAP_EPSILON) {
                ceiling = min(ceiling, c.minZ)
            }
        }
        return ceiling
    }
}
