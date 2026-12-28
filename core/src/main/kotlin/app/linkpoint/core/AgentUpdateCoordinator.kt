package app.linkpoint.core

import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Immutable camera pose snapshot transmitted inside outgoing `AgentUpdate` packets.
 *
 * Uses Second Life's Z-up right-handed region coordinate frame:
 * - [center]: camera origin in region coordinates (`CameraCenter`)
 * - [atAxis]: unit forward direction (`CameraAtAxis`)
 * - [leftAxis]: unit left direction (`CameraLeftAxis`, `up x at`)
 * - [upAxis]: unit camera-up direction (`CameraUpAxis`, `at x left`)
 * - [headRotation]: unit quaternion (`w >= 0`) representing the camera/head orientation
 * - [farMeters]: active draw distance / far clip plane in meters (`Far`)
 */
data class AgentCameraSnapshot(
    val center: Vec3,
    val atAxis: Vec3,
    val leftAxis: Vec3,
    val upAxis: Vec3,
    val headRotation: Quat,
    val farMeters: Float,
)

/**
 * Lock-free coordinator for outgoing `AgentUpdate` camera state.
 *
 * Holds the latest [AgentCameraSnapshot] via [AtomicReference] so the render thread can push
 * 60 FPS camera pose updates without blocking, while deduplicating redundant poses and
 * rate-limiting immediate UDP transmissions.
 */
class AgentUpdateCoordinator(
    private val clock: () -> Long = System::currentTimeMillis,
    private val minUpdateIntervalMs: Long = DEFAULT_MIN_UPDATE_INTERVAL_MS,
    private val positionEpsilon: Float = DEFAULT_POSITION_EPSILON,
    private val axisDotThreshold: Float = DEFAULT_AXIS_DOT_THRESHOLD,
    private val farEpsilon: Float = DEFAULT_FAR_EPSILON,
) {
    private val latestSnapshot = AtomicReference<AgentCameraSnapshot?>(null)
    private val lastEmittedSnapshot = AtomicReference<AgentCameraSnapshot?>(null)
    private val lastEmittedAtMs = AtomicLong(Long.MIN_VALUE)

    @Volatile private var farMeters: Float = DEFAULT_FAR_METERS

    /** Current configured draw distance in meters. */
    val drawDistanceMeters: Float get() = farMeters

    /** Latest renderer-supplied camera snapshot, or `null` when headless / cleared. */
    val currentSnapshot: AgentCameraSnapshot?
        get() =
            latestSnapshot.get()?.let { snap ->
                val currentFar = farMeters
                if (snap.farMeters == currentFar) snap else snap.copy(farMeters = currentFar)
            }

    /**
     * Record a new camera pose from the renderer (lock-free).
     *
     * Always stores the latest derived [AgentCameraSnapshot] atomically. Returns `true` only when
     * the pose differs significantly from the last emitted snapshot AND [minUpdateIntervalMs] has
     * elapsed since the last emission, signalling the caller to transmit an `AgentUpdate`.
     */
    fun updateCameraPose(
        eye: Vec3,
        center: Vec3,
        up: Vec3 = DEFAULT_UP,
    ): Boolean {
        if (!eye.isFinite() || !center.isFinite() || !up.isFinite()) return false
        val next = buildSnapshot(eye = eye, target = center, up = up, farMeters = farMeters)
        latestSnapshot.set(next)

        val prev = lastEmittedSnapshot.get()
        if (prev != null && !isSignificantlyDifferent(prev, next)) return false

        val now = clock()
        val lastAt = lastEmittedAtMs.get()
        if (lastAt != Long.MIN_VALUE && now - lastAt < minUpdateIntervalMs) return false

        if (!lastEmittedAtMs.compareAndSet(lastAt, now)) return false
        lastEmittedSnapshot.set(next)
        return true
    }

    /**
     * Update the active draw distance / far clip plane in meters.
     *
     * Returns `true` when the clamped draw distance changed by at least [farEpsilon].
     */
    fun updateDrawDistance(meters: Float): Boolean {
        if (!meters.isFinite() || meters <= 0f) return false
        val clamped = meters.coerceIn(MIN_FAR_METERS, MAX_FAR_METERS)
        if (abs(clamped - farMeters) < farEpsilon) return false
        farMeters = clamped
        latestSnapshot.updateAndGet { it?.copy(farMeters = clamped) }
        return true
    }

    /**
     * Resolve the active [AgentCameraSnapshot] to send in `AgentUpdate`.
     *
     * When no renderer camera pose is available (e.g. headless session or immediately after a
     * region switch / teleport), falls back to [fallbackPosition] and a level [bodyYaw] basis
     * while preserving the configured [drawDistanceMeters].
     */
    fun resolveSnapshot(
        fallbackPosition: Vec3,
        bodyYaw: Float,
    ): AgentCameraSnapshot {
        currentSnapshot?.let { return it }
        return fallbackSnapshot(fallbackPosition, bodyYaw, farMeters)
    }

    /** Record that [snapshot] was just transmitted on the active circuit(s). */
    fun recordSent(snapshot: AgentCameraSnapshot) {
        lastEmittedSnapshot.set(snapshot)
        lastEmittedAtMs.set(clock())
    }

    /**
     * Clear the cached camera pose (e.g. on region switch, teleport, or session teardown) while
     * preserving the user's configured [drawDistanceMeters].
     */
    fun clearCameraPose() {
        latestSnapshot.set(null)
        lastEmittedSnapshot.set(null)
        lastEmittedAtMs.set(Long.MIN_VALUE)
    }

    private fun isSignificantlyDifferent(
        a: AgentCameraSnapshot,
        b: AgentCameraSnapshot,
    ): Boolean {
        val dx = a.center.x - b.center.x
        val dy = a.center.y - b.center.y
        val dz = a.center.z - b.center.z
        if (dx * dx + dy * dy + dz * dz >= positionEpsilon * positionEpsilon) return true
        if (a.atAxis.dot(b.atAxis) < axisDotThreshold) return true
        if (a.upAxis.dot(b.upAxis) < axisDotThreshold) return true
        if (abs(a.farMeters - b.farMeters) >= farEpsilon) return true
        return false
    }

    companion object {
        const val DEFAULT_FAR_METERS = 128f
        const val MIN_FAR_METERS = 1f
        const val MAX_FAR_METERS = 1024f
        const val DEFAULT_MIN_UPDATE_INTERVAL_MS = 100L
        const val DEFAULT_POSITION_EPSILON = 0.05f
        const val DEFAULT_AXIS_DOT_THRESHOLD = 0.9995f
        const val DEFAULT_FAR_EPSILON = 0.5f

        private val DEFAULT_AT = Vec3(1f, 0f, 0f)
        private val DEFAULT_LEFT = Vec3(0f, 1f, 0f)
        private val DEFAULT_UP = Vec3(0f, 0f, 1f)

        /**
         * Derive an orthonormal `(at, left, up)` basis and unit [Quat] (`w >= 0`) from camera
         * [eye], look-at [target], and reference [up] in Z-up region coordinates.
         */
        fun buildSnapshot(
            eye: Vec3,
            target: Vec3,
            up: Vec3 = DEFAULT_UP,
            farMeters: Float = DEFAULT_FAR_METERS,
        ): AgentCameraSnapshot {
            val at = (target - eye).normalized(eps = 1e-6f, fallback = DEFAULT_AT)
            val refUp = up.normalized(eps = 1e-6f, fallback = DEFAULT_UP)
            val rawLeft = refUp.cross(at)
            val left =
                if (rawLeft.length() > 1e-6f) {
                    rawLeft.normalized(eps = 1e-6f, fallback = DEFAULT_LEFT)
                } else {
                    // Looking nearly parallel to reference up: choose a stable orthogonal axis.
                    val altRef = if (abs(at.x) < 0.9f) DEFAULT_AT else DEFAULT_LEFT
                    altRef.cross(at).normalized(eps = 1e-6f, fallback = DEFAULT_LEFT)
                }
            val orthoUp = at.cross(left).normalized(eps = 1e-6f, fallback = DEFAULT_UP)
            val headRot = rotationFromBasis(at, left, orthoUp)
            return AgentCameraSnapshot(
                center = eye,
                atAxis = at,
                leftAxis = left,
                upAxis = orthoUp,
                headRotation = headRot,
                farMeters = farMeters,
            )
        }

        /** Build a level horizontal fallback snapshot from region position and facing yaw. */
        fun fallbackSnapshot(
            position: Vec3,
            bodyYaw: Float,
            farMeters: Float = DEFAULT_FAR_METERS,
        ): AgentCameraSnapshot {
            val yaw = Messages.wrapAngle(bodyYaw)
            val cosY = cos(yaw)
            val sinY = sin(yaw)
            return AgentCameraSnapshot(
                center = position,
                atAxis = Vec3(cosY, sinY, 0f),
                leftAxis = Vec3(-sinY, cosY, 0f),
                upAxis = DEFAULT_UP,
                headRotation = Quat(0f, 0f, sin(yaw / 2f), cos(yaw / 2f)),
                farMeters = farMeters,
            )
        }

        /**
         * Translate [snapshot]'s region-local `CameraCenter` from [rootRegionHandle] into
         * [targetRegionHandle]'s local coordinate frame using 64-bit integer handle origin
         * arithmetic so large grid coordinates retain full sub-meter precision.
         *
         * Returns [snapshot] unchanged when either handle is `0L` (unknown) or both handles match.
         */
        fun translateCameraForRegion(
            snapshot: AgentCameraSnapshot,
            rootRegionHandle: Long,
            targetRegionHandle: Long,
        ): AgentCameraSnapshot {
            if (rootRegionHandle == 0L || targetRegionHandle == 0L || rootRegionHandle == targetRegionHandle) {
                return snapshot
            }
            val rootOriginX = (rootRegionHandle ushr 32) and 0xFFFFFFFFL
            val rootOriginY = rootRegionHandle and 0xFFFFFFFFL
            val targetOriginX = (targetRegionHandle ushr 32) and 0xFFFFFFFFL
            val targetOriginY = targetRegionHandle and 0xFFFFFFFFL
            val deltaX = (rootOriginX - targetOriginX).toFloat()
            val deltaY = (rootOriginY - targetOriginY).toFloat()
            return snapshot.copy(
                center = Vec3(
                    x = snapshot.center.x + deltaX,
                    y = snapshot.center.y + deltaY,
                    z = snapshot.center.z,
                ),
            )
        }

        /**
         * Convert a non-zero horizontal `LookAt` direction vector into a wrapped yaw angle in
         * radians (`0` faces +X east, `pi/2` faces +Y north). Returns `null` for null, short,
         * non-finite, or zero-horizontal vectors.
         */
        fun lookAtToYaw(lookAt: FloatArray?): Float? {
            if (lookAt == null || lookAt.size < 2) return null
            val dx = lookAt[0]
            val dy = lookAt[1]
            if (!dx.isFinite() || !dy.isFinite()) return null
            if (dx * dx + dy * dy <= 1e-6f) return null
            return Messages.wrapAngle(atan2(dy.toDouble(), dx.toDouble()).toFloat())
        }

        /**
         * Convert a right-handed orthonormal basis whose columns are `[at, left, up]` into a
         * unit [Quat] with `w >= 0` (matching Second Life's packed quaternion wire representation).
         */
        internal fun rotationFromBasis(
            at: Vec3,
            left: Vec3,
            up: Vec3,
        ): Quat {
            val m00 = at.x
            val m01 = left.x
            val m02 = up.x
            val m10 = at.y
            val m11 = left.y
            val m12 = up.y
            val m20 = at.z
            val m21 = left.z
            val m22 = up.z
            val trace = m00 + m11 + m22
            val raw =
                when {
                    trace > 0f -> {
                        val s = sqrt(trace + 1f) * 2f
                        Quat(
                            x = (m21 - m12) / s,
                            y = (m02 - m20) / s,
                            z = (m10 - m01) / s,
                            w = 0.25f * s,
                        )
                    }

                    m00 > m11 && m00 > m22 -> {
                        val s = sqrt((1f + m00 - m11 - m22).coerceAtLeast(1e-12f)) * 2f
                        Quat(
                            x = 0.25f * s,
                            y = (m01 + m10) / s,
                            z = (m02 + m20) / s,
                            w = (m21 - m12) / s,
                        )
                    }

                    m11 > m22 -> {
                        val s = sqrt((1f + m11 - m00 - m22).coerceAtLeast(1e-12f)) * 2f
                        Quat(
                            x = (m01 + m10) / s,
                            y = 0.25f * s,
                            z = (m12 + m21) / s,
                            w = (m02 - m20) / s,
                        )
                    }

                    else -> {
                        val s = sqrt((1f + m22 - m00 - m11).coerceAtLeast(1e-12f)) * 2f
                        Quat(
                            x = (m02 + m20) / s,
                            y = (m12 + m21) / s,
                            z = 0.25f * s,
                            w = (m10 - m01) / s,
                        )
                    }
                }.normalized()
            return if (raw.w < 0f) Quat(-raw.x, -raw.y, -raw.z, -raw.w) else raw
        }

        private fun Vec3.isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()
    }
}
