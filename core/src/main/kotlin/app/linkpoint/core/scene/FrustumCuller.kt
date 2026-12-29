package app.linkpoint.core.scene

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.tan

/**
 * Lightweight 6-plane perspective view frustum culler in region space (Z-up).
 *
 * Allows `WorldRenderer` to skip bounding spheres that lie completely outside the camera
 * frustum, cutting GPU draw calls and CPU skinning/flexi updates in crowded regions.
 */
class FrustumCuller private constructor(
    // 6 planes * 4 floats (nx, ny, nz, d) where nx*x + ny*y + nz*z + d >= 0 means inside.
    private val planeData: FloatArray,
    private val frustumMinX: Float,
    private val frustumMinY: Float,
    private val frustumMinZ: Float,
    private val frustumMaxX: Float,
    private val frustumMaxY: Float,
    private val frustumMaxZ: Float,
) {
    /** True when the sphere `(center, radius)` intersects or lies inside the view frustum. */
    fun intersectsSphere(center: Vec3, radius: Float): Boolean = intersectsSphere(center.x, center.y, center.z, radius)

    /** Allocation-free sphere-frustum intersection test. */
    fun intersectsSphere(cx: Float, cy: Float, cz: Float, radius: Float): Boolean {
        val negR = -radius.coerceAtLeast(0f)
        val pd = planeData
        var i = 0
        while (i < 24) {
            if (pd[i] * cx + pd[i + 1] * cy + pd[i + 2] * cz + pd[i + 3] < negR) return false
            i += 4
        }
        return true
    }

    /**
     * True when the axis-aligned bounding box `[minX..maxX, minY..maxY, minZ..maxZ]` intersects or
     * lies inside the view frustum (uses frustum-bounds overlap plus positive p-vertex testing
     * against all 6 planes).
     */
    fun intersectsAabb(
        minX: Float,
        minY: Float,
        minZ: Float,
        maxX: Float,
        maxY: Float,
        maxZ: Float,
    ): Boolean {
        if (maxX < frustumMinX || minX > frustumMaxX ||
            maxY < frustumMinY || minY > frustumMaxY ||
            maxZ < frustumMinZ || minZ > frustumMaxZ
        ) {
            return false
        }
        val pd = planeData
        var i = 0
        while (i < 24) {
            val nx = pd[i]
            val ny = pd[i + 1]
            val nz = pd[i + 2]
            val px = if (nx >= 0f) maxX else minX
            val py = if (ny >= 0f) maxY else minY
            val pz = if (nz >= 0f) maxZ else minZ
            if (nx * px + ny * py + nz * pz + pd[i + 3] < 0f) return false
            i += 4
        }
        return true
    }

    companion object {
        /**
         * Construct the 6 frustum planes directly from a [CameraPose], viewport aspect ratio,
         * and near/far clip distances (meters).
         */
        fun fromCamera(
            pose: CameraPose,
            aspect: Float,
            near: Float = 0.1f,
            far: Float = 256f,
        ): FrustumCuller {
            val fwd = (pose.center - pose.eye).normalized(1e-6f, Vec3(1f, 0f, 0f))
            val right = fwd.cross(pose.up).normalized(1e-6f, Vec3(1f, 0f, 0f))
            val up = right.cross(fwd).normalized(1e-6f, Vec3(1f, 0f, 0f))

            val halfTan = tan(Math.toRadians((pose.fovYDegrees * 0.5).coerceIn(5.0, 85.0))).toFloat()
            val safeAspect = aspect.coerceAtLeast(0.2f)
            return buildFromBasis(
                origin = pose.eye,
                fwd = fwd,
                right = right,
                up = up,
                halfTan = halfTan,
                aspect = safeAspect,
                near = near,
                far = far,
            )
        }

        /**
         * Construct the 6 frustum planes for a [SpotProjector] matching `ProjectorShadowPass`
         * (`origin`, `axis`, `up`, `tanHalfFov`, `aspect`, `near`, and `far` clamped to `size`).
         */
        fun fromSpotProjector(projector: SpotProjector): FrustumCuller {
            val fwd = projector.axis.normalized(1e-6f, Vec3(1f, 0f, 0f))
            val right = fwd.cross(projector.up).normalized(1e-6f, Vec3(1f, 0f, 0f))
            val up = right.cross(fwd).normalized(1e-6f, Vec3(1f, 0f, 0f))

            val fovYDeg = Math.toDegrees(2.0 * atan(projector.tanHalfFov.toDouble().coerceAtLeast(1e-4)))
                .coerceIn(1.0, 179.0)
            val halfTan = tan(Math.toRadians(fovYDeg * 0.5)).toFloat()
            val safeAspect = projector.aspect.coerceIn(0.05f, 20f)
            val safeNear = projector.near.coerceAtLeast(1e-3f)
            val boundedFar = if (projector.size > 0f) minOf(projector.far, safeNear + projector.size) else projector.far
            val safeFar = maxOf(boundedFar, safeNear + 0.1f)
            return buildFromBasis(
                origin = projector.origin,
                fwd = fwd,
                right = right,
                up = up,
                halfTan = halfTan,
                aspect = safeAspect,
                near = safeNear,
                far = safeFar,
            )
        }

        private fun buildFromBasis(
            origin: Vec3,
            fwd: Vec3,
            right: Vec3,
            up: Vec3,
            halfTan: Float,
            aspect: Float,
            near: Float,
            far: Float,
        ): FrustumCuller {
            val halfV = far * halfTan
            val halfH = halfV * aspect
            val nearHalfV = near * halfTan
            val nearHalfH = nearHalfV * aspect
            val frontFar = fwd * far

            val nearCenter = origin + fwd * near
            val farCenter = origin + frontFar

            val data = FloatArray(24)
            writePlane(data, 0, nearCenter, fwd)
            writePlane(data, 4, farCenter, Vec3(-fwd.x, -fwd.y, -fwd.z))
            writePlane(data, 8, origin, (frontFar - right * halfH).cross(up).normalized(1e-6f, Vec3(1f, 0f, 0f)))
            writePlane(data, 12, origin, up.cross(frontFar + right * halfH).normalized(1e-6f, Vec3(1f, 0f, 0f)))
            writePlane(data, 16, origin, (frontFar + up * halfV).cross(right).normalized(1e-6f, Vec3(1f, 0f, 0f)))
            writePlane(data, 20, origin, right.cross(frontFar - up * halfV).normalized(1e-6f, Vec3(1f, 0f, 0f)))

            val absRx = abs(right.x)
            val absRy = abs(right.y)
            val absRz = abs(right.z)
            val absUx = abs(up.x)
            val absUy = abs(up.y)
            val absUz = abs(up.z)
            val nearExtX = absRx * nearHalfH + absUx * nearHalfV
            val nearExtY = absRy * nearHalfH + absUy * nearHalfV
            val nearExtZ = absRz * nearHalfH + absUz * nearHalfV
            val farExtX = absRx * halfH + absUx * halfV
            val farExtY = absRy * halfH + absUy * halfV
            val farExtZ = absRz * halfH + absUz * halfV

            return FrustumCuller(
                planeData = data,
                frustumMinX = minOf(nearCenter.x - nearExtX, farCenter.x - farExtX),
                frustumMinY = minOf(nearCenter.y - nearExtY, farCenter.y - farExtY),
                frustumMinZ = minOf(nearCenter.z - nearExtZ, farCenter.z - farExtZ),
                frustumMaxX = maxOf(nearCenter.x + nearExtX, farCenter.x + farExtX),
                frustumMaxY = maxOf(nearCenter.y + nearExtY, farCenter.y + farExtY),
                frustumMaxZ = maxOf(nearCenter.z + nearExtZ, farCenter.z + farExtZ),
            )
        }

        /**
         * Construct one conservative 6-plane frustum enclosing both [leftEye] and [rightEye]
         * stereo views by pulling the midpoint eye origin back along `-fwd` by
         * `halfIpd / tan(halfFovX)` and using [stereoAspect].
         */
        fun fromStereoEyes(
            leftEye: CameraPose,
            rightEye: CameraPose,
            stereoAspect: Float,
            near: Float = 0.1f,
            far: Float = 256f,
        ): FrustumCuller {
            val leftFwd = (leftEye.center - leftEye.eye).normalized(1e-6f, Vec3(1f, 0f, 0f))
            val rightFwd = (rightEye.center - rightEye.eye).normalized(1e-6f, leftFwd)
            val rotatedFwd = (leftFwd + rightFwd).normalized(1e-6f, leftFwd)
            val up = (leftEye.up + rightEye.up).normalized(1e-6f, leftEye.up)
            val midEye = Vec3(
                (leftEye.eye.x + rightEye.eye.x) * 0.5f,
                (leftEye.eye.y + rightEye.eye.y) * 0.5f,
                (leftEye.eye.z + rightEye.eye.z) * 0.5f,
            )
            val halfIpd = (rightEye.eye - leftEye.eye).length() * 0.5f
            val fovY = maxOf(leftEye.fovYDegrees, rightEye.fovYDegrees)
            val halfTanY = tan(Math.toRadians((fovY * 0.5).coerceIn(5.0, 85.0))).toFloat()
            val safeAspect = stereoAspect.coerceAtLeast(0.2f)
            val halfTanX = halfTanY * safeAspect
            val pullback = if (halfIpd > 0f && halfTanX > 1e-6f) halfIpd / halfTanX else 0f
            val enclosingEye = midEye - rotatedFwd * pullback
            val enclosingPose = CameraPose(
                eye = enclosingEye,
                center = enclosingEye + rotatedFwd,
                up = up,
                fovYDegrees = fovY,
            )
            return fromCamera(
                pose = enclosingPose,
                aspect = safeAspect,
                near = near + pullback,
                far = far + pullback,
            )
        }

        private fun writePlane(out: FloatArray, offset: Int, point: Vec3, normal: Vec3) {
            val n = normal.normalized(1e-6f, Vec3(1f, 0f, 0f))
            out[offset] = n.x
            out[offset + 1] = n.y
            out[offset + 2] = n.z
            out[offset + 3] = -(n.x * point.x + n.y * point.y + n.z * point.z)
        }
    }
}
