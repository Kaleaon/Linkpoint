package app.linkpoint.viewer.world.shared

import android.view.MotionEvent
import app.linkpoint.core.scene.AvatarPose
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.PoseBoneGroup
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Ray3
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldPicker
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Active manipulation mode for Build Studio 3D viewport gizmos. */
enum class GizmoMode {
    TRANSLATE,
    ROTATE,
    SCALE,
}

/** Coordinate space for Build Studio 3D viewport gizmo axes. */
enum class GizmoCoordFrame {
    WORLD,
    LOCAL,
}

/** Canonical primary axis of a 3D transform or joint rotation gizmo. */
enum class GizmoAxis {
    X,
    Y,
    Z,
}

/** Identifies a hit-testable handle in the screen-projected gizmo overlay. */
sealed interface GizmoHandleId {
    /** An X, Y, or Z axis handle (arrow, scale stem, or rotation arc). */
    data class Axis(val axis: GizmoAxis) : GizmoHandleId

    /** A projected avatar skeleton joint pin selectable in Avatar Poser mode. */
    data class JointPin(
        val boneName: String,
        val displayName: String,
    ) : GizmoHandleId
}

/** Screen-space projection of one X/Y/Z axis handle (linear stem or rotation arc). */
data class ProjectedAxisHandle(
    val axis: GizmoAxis,
    val originX: Float,
    val originY: Float,
    val tipX: Float,
    val tipY: Float,
    val arcPoints: List<Pair<Float, Float>> = emptyList(),
    val worldAxisDir: Vec3,
    val worldTangentRef: Vec3,
    val depth: Float,
)

/** Screen-space projection of one selectable Avatar Poser skeleton joint pin. */
data class ProjectedJointPin(
    val boneName: String,
    val displayName: String,
    val screenX: Float,
    val screenY: Float,
    val depth: Float,
    val selected: Boolean,
    val hasOverride: Boolean,
)

/**
 * Immutable snapshot of the active screen-projected gizmo published by [ViewportGizmoController]
 * and rendered by `ViewportGizmoOverlay` on both Filament (`WorldRenderer`) and OpenGL ES
 * (`GlesWorldRenderer`).
 */
data class ProjectedGizmoState(
    val active: Boolean = false,
    val isPoserMode: Boolean = false,
    val mode: GizmoMode = GizmoMode.TRANSLATE,
    val coordFrame: GizmoCoordFrame = GizmoCoordFrame.WORLD,
    val snapEnabled: Boolean = false,
    val pivotWorld: Vec3 = Vec3.ZERO,
    val pivotScreenX: Float = 0f,
    val pivotScreenY: Float = 0f,
    val pivotBasisRot: Quat = Quat.IDENTITY,
    val worldHandleLengthMeters: Float = 1f,
    val handles: List<ProjectedAxisHandle> = emptyList(),
    val jointPins: List<ProjectedJointPin> = emptyList(),
    val hoveredHandle: GizmoHandleId? = null,
    val activeHandle: GizmoHandleId? = null,
    val deltaLabel: String? = null,
    val selectedBoneName: String? = null,
    val locked: Boolean = false,
) {
    companion object {
        val INACTIVE = ProjectedGizmoState()
    }
}

/** Result of quantizing a continuous drag value to a discrete snap increment. */
data class GizmoSnapResult(
    val value: Float,
    val stepIndex: Int,
)

/**
 * Pure-Kotlin 3D-to-2D gizmo projection, screen-space hit-testing, and ray-space drag solver
 * shared identically by Filament (`WorldRenderer`) and OpenGL ES (`GlesWorldRenderer`).
 *
 * Uses [WorldLabelProjector.projectWorldPoint] for screen projection and [WorldPicker.screenToRay]
 * for pointer ray construction so no GPU shaders or backend-specific render passes are needed.
 */
object ViewportGizmoProjector {
    /** Minimum touch target radius for finger inputs (`>= 48dp` accessibility/ergonomics floor). */
    const val FINGER_HIT_RADIUS_DP: Float = 48f

    /** Tighter precision hit radius for `TOOL_TYPE_STYLUS` / `TOOL_TYPE_ERASER` inputs and hover. */
    const val STYLUS_HIT_RADIUS_DP: Float = 22f

    /** Target screen-space length of linear Build Studio axis handles in dp. */
    const val BUILD_HANDLE_LENGTH_DP: Float = 76f

    /** Target screen-space radius of Build Studio rotation arcs in dp. */
    const val BUILD_ROTATE_RADIUS_DP: Float = 68f

    /** Target screen-space radius of Avatar Poser joint rotation arcs in dp. */
    const val POSER_ROTATE_RADIUS_DP: Float = 56f

    /** Number of line segments per projected 360-degree rotation ring. */
    const val ARC_SEGMENT_COUNT: Int = 28

    /** Minimum allowed prim scale dimension in meters (Second Life prim limit). */
    const val MIN_PRIM_SCALE_METERS: Float = 0.01f

    /** Maximum allowed prim scale dimension in meters (Second Life prim limit). */
    const val MAX_PRIM_SCALE_METERS: Float = 64f

    private const val MIN_WORLD_HANDLE_METERS: Float = 0.08f
    private const val MAX_WORLD_HANDLE_METERS: Float = 16f
    private const val EPSILON: Float = 1e-5f

    /**
     * Computes a world-space handle length in meters that projects to approximately
     * [targetScreenPx] pixels at [pivotWorld] for the current camera.
     */
    fun computeWorldHandleLength(
        pivotWorld: Vec3,
        pose: CameraPose,
        fovDegrees: Float,
        viewportHeight: Int,
        targetScreenPx: Float,
    ): Float {
        if (viewportHeight <= 0 || targetScreenPx <= 0f) return 0.5f
        val fwd = (pose.center - pose.eye).normalized(1e-6f, Vec3(1f, 0f, 0f))
        val depth = (pivotWorld - pose.eye).dot(fwd).coerceAtLeast(0.25f)
        val tanHalfFov = tan(Math.toRadians((fovDegrees * 0.5).coerceIn(5.0, 85.0))).toFloat()
        val worldHeightAtDepth = 2f * depth * tanHalfFov
        val worldLen = worldHeightAtDepth * (targetScreenPx / viewportHeight.toFloat())
        return worldLen.coerceIn(MIN_WORLD_HANDLE_METERS, MAX_WORLD_HANDLE_METERS)
    }

    /**
     * Projects Build Studio translate arrows, rotation arcs, or scale handles at [pivotWorld]
     * in either [GizmoCoordFrame.WORLD] or [GizmoCoordFrame.LOCAL] orientation.
     */
    fun projectBuildGizmo(
        pivotWorld: Vec3,
        pivotRotation: Quat,
        mode: GizmoMode,
        coordFrame: GizmoCoordFrame,
        snapEnabled: Boolean,
        locked: Boolean,
        pose: CameraPose,
        fovDegrees: Float,
        nearPlane: Float,
        farPlane: Float,
        width: Int,
        height: Int,
        density: Float,
        viewportOffsetX: Int = 0,
        viewportWidth: Int = width,
        hoveredHandle: GizmoHandleId? = null,
        activeHandle: GizmoHandleId? = null,
        deltaLabel: String? = null,
    ): ProjectedGizmoState {
        val originScreen = WorldLabelProjector.projectWorldPoint(
            worldPoint = pivotWorld,
            pose = pose,
            fovDegrees = fovDegrees,
            nearPlane = nearPlane,
            farPlane = farPlane,
            width = width,
            height = height,
            viewportOffsetX = viewportOffsetX,
            viewportWidth = viewportWidth,
        ) ?: return ProjectedGizmoState.INACTIVE

        val safeDensity = density.coerceAtLeast(1f)
        val targetDp = if (mode == GizmoMode.ROTATE) BUILD_ROTATE_RADIUS_DP else BUILD_HANDLE_LENGTH_DP
        val worldLen = computeWorldHandleLength(
            pivotWorld = pivotWorld,
            pose = pose,
            fovDegrees = fovDegrees,
            viewportHeight = height,
            targetScreenPx = targetDp * safeDensity,
        )
        val basisRot = if (coordFrame == GizmoCoordFrame.LOCAL) pivotRotation else Quat.IDENTITY
        val handles = buildAxisHandles(
            pivotWorld = pivotWorld,
            originScreen = originScreen,
            basisRot = basisRot,
            worldLen = worldLen,
            isRotateMode = mode == GizmoMode.ROTATE,
            pose = pose,
            fovDegrees = fovDegrees,
            nearPlane = nearPlane,
            farPlane = farPlane,
            width = width,
            height = height,
            viewportOffsetX = viewportOffsetX,
            viewportWidth = viewportWidth,
        )

        return ProjectedGizmoState(
            active = true,
            isPoserMode = false,
            mode = mode,
            coordFrame = coordFrame,
            snapEnabled = snapEnabled,
            pivotWorld = pivotWorld,
            pivotScreenX = originScreen.x,
            pivotScreenY = originScreen.y,
            pivotBasisRot = basisRot,
            worldHandleLengthMeters = worldLen,
            handles = handles,
            jointPins = emptyList(),
            hoveredHandle = hoveredHandle,
            activeHandle = activeHandle,
            deltaLabel = deltaLabel,
            selectedBoneName = null,
            locked = locked,
        )
    }

    /**
     * Projects Avatar Poser joint pins for [boneGroup] and Pitch/Yaw/Roll rotation arcs around
     * [selectedBoneName] using live transforms from [AvatarPose.jointPosition] and
     * [AvatarPose.jointRotation] transformed by the avatar's world transform.
     */
    fun projectPoserGizmo(
        avatarWorldPos: Vec3,
        avatarWorldRot: Quat,
        avatarPose: AvatarPose,
        boneGroup: PoseBoneGroup,
        selectedBoneName: String,
        overriddenBones: Set<String>,
        snapEnabled: Boolean,
        pose: CameraPose,
        fovDegrees: Float,
        nearPlane: Float,
        farPlane: Float,
        width: Int,
        height: Int,
        density: Float,
        viewportOffsetX: Int = 0,
        viewportWidth: Int = width,
        hoveredHandle: GizmoHandleId? = null,
        activeHandle: GizmoHandleId? = null,
        deltaLabel: String? = null,
    ): ProjectedGizmoState {
        val pins = ArrayList<ProjectedJointPin>(boneGroup.joints.size)
        var selectedWorldPos: Vec3? = null
        var selectedWorldRot: Quat = avatarWorldRot
        var selectedScreen: WorldLabelProjector.ScreenPoint? = null

        for (joint in boneGroup.joints) {
            val localPos = avatarPose.jointPosition(joint.boneName)
            val worldPos = avatarWorldPos + avatarWorldRot.rotate(localPos)
            val screen = WorldLabelProjector.projectWorldPoint(
                worldPoint = worldPos,
                pose = pose,
                fovDegrees = fovDegrees,
                nearPlane = nearPlane,
                farPlane = farPlane,
                width = width,
                height = height,
                viewportOffsetX = viewportOffsetX,
                viewportWidth = viewportWidth,
            )
            val isSelected = joint.boneName == selectedBoneName
            if (isSelected) {
                selectedWorldPos = worldPos
                selectedWorldRot = avatarWorldRot * avatarPose.jointRotation(joint.boneName)
                selectedScreen = screen
            }
            if (screen != null) {
                pins += ProjectedJointPin(
                    boneName = joint.boneName,
                    displayName = joint.displayName,
                    screenX = screen.x,
                    screenY = screen.y,
                    depth = screen.depth,
                    selected = isSelected,
                    hasOverride = joint.boneName in overriddenBones,
                )
            }
        }

        if (pins.isEmpty() && selectedScreen == null) {
            return ProjectedGizmoState.INACTIVE
        }

        val safeDensity = density.coerceAtLeast(1f)
        val pivotWorld = selectedWorldPos ?: avatarWorldPos
        val worldLen = computeWorldHandleLength(
            pivotWorld = pivotWorld,
            pose = pose,
            fovDegrees = fovDegrees,
            viewportHeight = height,
            targetScreenPx = POSER_ROTATE_RADIUS_DP * safeDensity,
        )
        val handles = if (selectedScreen != null) {
            buildAxisHandles(
                pivotWorld = pivotWorld,
                originScreen = selectedScreen,
                basisRot = selectedWorldRot,
                worldLen = worldLen,
                isRotateMode = true,
                pose = pose,
                fovDegrees = fovDegrees,
                nearPlane = nearPlane,
                farPlane = farPlane,
                width = width,
                height = height,
                viewportOffsetX = viewportOffsetX,
                viewportWidth = viewportWidth,
            )
        } else {
            emptyList()
        }

        val pivotScreenX = selectedScreen?.x ?: pins.firstOrNull()?.screenX ?: 0f
        val pivotScreenY = selectedScreen?.y ?: pins.firstOrNull()?.screenY ?: 0f

        return ProjectedGizmoState(
            active = true,
            isPoserMode = true,
            mode = GizmoMode.ROTATE,
            coordFrame = GizmoCoordFrame.LOCAL,
            snapEnabled = snapEnabled,
            pivotWorld = pivotWorld,
            pivotScreenX = pivotScreenX,
            pivotScreenY = pivotScreenY,
            pivotBasisRot = selectedWorldRot,
            worldHandleLengthMeters = worldLen,
            handles = handles,
            jointPins = pins,
            hoveredHandle = hoveredHandle,
            activeHandle = activeHandle,
            deltaLabel = deltaLabel,
            selectedBoneName = selectedBoneName,
            locked = false,
        )
    }

    /**
     * Resolves the hit-test radius in pixels for [toolType] and screen [density].
     * Enforces `>= 48dp` for finger touches while using a tighter `22dp` radius for stylus inputs.
     */
    fun hitRadiusPx(
        toolType: Int,
        density: Float,
    ): Float {
        val safeDensity = density.coerceAtLeast(1f)
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
        val dp = if (isStylus) STYLUS_HIT_RADIUS_DP else FINGER_HIT_RADIUS_DP
        return dp * safeDensity
    }

    /**
     * Hit-tests a screen point `(xPx, yPx)` against all active handles and joint pins in [state].
     * Returns the closest handle within [hitRadiusPx], or `null` when the pointer misses all
     * gizmo targets (allowing camera orbit/pinch/tap fall-through).
     */
    fun hitTestHandle(
        state: ProjectedGizmoState,
        xPx: Float,
        yPx: Float,
        hitRadiusPx: Float,
    ): GizmoHandleId? {
        if (!state.active || hitRadiusPx <= 0f) return null
        var bestHandle: GizmoHandleId? = null
        var bestDist = hitRadiusPx

        // In Poser mode, allow tapping another joint pin cleanly even if it sits near a rotation arc.
        for (pin in state.jointPins) {
            if (pin.selected) continue
            val d = hypot((xPx - pin.screenX).toDouble(), (yPx - pin.screenY).toDouble()).toFloat()
            if (d <= bestDist) {
                bestDist = d
                bestHandle = GizmoHandleId.JointPin(pin.boneName, pin.displayName)
            }
        }

        // Test axis handles (arrow stems or rotation arc polylines).
        for (handle in state.handles) {
            val d = if (handle.arcPoints.size >= 2) {
                distanceToPolylinePx(xPx, yPx, handle.arcPoints)
            } else {
                distanceToSegmentPx(
                    px = xPx,
                    py = yPx,
                    ax = handle.originX,
                    ay = handle.originY,
                    bx = handle.tipX,
                    by = handle.tipY,
                )
            }
            if (d <= bestDist) {
                bestDist = d
                bestHandle = GizmoHandleId.Axis(handle.axis)
            }
        }

        return bestHandle
    }

    /**
     * Constructs a world-space pointer ray at pixel `(xPx, yPx)` using [WorldPicker.screenToRay],
     * matching the stereo-aware viewport bounds used for projection.
     */
    fun pointerRay(
        xPx: Float,
        yPx: Float,
        pose: CameraPose,
        fovDegrees: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        viewportOffsetX: Int = 0,
    ): Ray3 {
        val safeW = viewportWidth.coerceAtLeast(1)
        val safeH = viewportHeight.coerceAtLeast(1)
        val normX = ((xPx - viewportOffsetX) / safeW.toFloat()).coerceIn(0f, 1f)
        val normY = (yPx / safeH.toFloat()).coerceIn(0f, 1f)
        val aspect = (safeW.toFloat() / safeH.toFloat()).coerceAtLeast(0.2f)
        return WorldPicker.screenToRay(
            normX = normX,
            normY = normY,
            eye = pose.eye,
            lookAt = pose.center,
            upHint = pose.up,
            fovYDegrees = fovDegrees,
            aspect = aspect,
        )
    }

    /**
     * Solves the closest parameter `t` along the 3D axis line `L(t) = pivot + t * axisDir` to
     * pointer [ray]. Returns `null` when the ray is nearly parallel to the axis.
     */
    fun solveRayAxisParameter(
        ray: Ray3,
        pivot: Vec3,
        axisDir: Vec3,
    ): Float? {
        val d1 = axisDir.normalized(EPSILON, Vec3.ZERO)
        if (d1.dot(d1) < EPSILON) return null
        val d2 = ray.dir.normalized(EPSILON, Vec3.ZERO)
        if (d2.dot(d2) < EPSILON) return null

        val r = pivot - ray.origin
        val b = d1.dot(d2)
        val denom = 1f - b * b
        if (denom < 1e-4f) return null
        val c = d1.dot(r)
        val f = d2.dot(r)
        val t = (b * f - c) / denom
        return if (t.isFinite()) t else null
    }

    /**
     * Intersects [ray] with the rotation plane `(pivot, planeNormal)` and returns the signed angle
     * in degrees `(-180f..180f]` relative to [refTangent] around [planeNormal].
     * Returns `null` when the ray is nearly parallel to the plane or hits behind the ray origin.
     */
    fun solveRayPlaneAngleDeg(
        ray: Ray3,
        pivot: Vec3,
        planeNormal: Vec3,
        refTangent: Vec3,
    ): Float? {
        val n = planeNormal.normalized(EPSILON, Vec3.ZERO)
        if (n.dot(n) < EPSILON) return null
        val denom = ray.dir.dot(n)
        if (abs(denom) < 1e-4f) return null
        val rayT = (pivot - ray.origin).dot(n) / denom
        if (!rayT.isFinite() || rayT <= 0f) return null

        val hitPoint = ray.origin + ray.dir * rayT
        val radial = hitPoint - pivot
        // Project radial vector onto the plane orthogonal to n.
        val projected = radial - n * radial.dot(n)
        if (projected.dot(projected) < 1e-8f) return null

        val u = (refTangent - n * refTangent.dot(n)).normalized(EPSILON, Vec3.ZERO)
        if (u.dot(u) < EPSILON) return null
        val v = n.cross(u).normalized(EPSILON, Vec3.ZERO)
        if (v.dot(v) < EPSILON) return null

        val angleRad = atan2(projected.dot(v).toDouble(), projected.dot(u).toDouble())
        val angleDeg = (angleRad * 180.0 / PI).toFloat()
        return if (angleDeg.isFinite()) angleDeg else null
    }

    /**
     * Unwraps the shortest signed angular delta in degrees from [fromDeg] to [toDeg] into `(-180, 180]`.
     */
    fun shortestAngleDeltaDeg(fromDeg: Float, toDeg: Float): Float {
        var delta = (toDeg - fromDeg) % 360f
        if (delta > 180f) delta -= 360f
        if (delta <= -180f) delta += 360f
        return delta
    }

    /**
     * Computes a clamped positive scale ratio from an axis drag delta along a handle of
     * [handleLengthMeters].
     */
    fun computeScaleRatio(
        deltaMeters: Float,
        handleLengthMeters: Float,
    ): Float {
        val denom = handleLengthMeters.coerceAtLeast(MIN_WORLD_HANDLE_METERS)
        return (1f + deltaMeters / denom).coerceIn(0.05f, 16f)
    }

    /**
     * Applies scale [ratio] to the specified [axis] of [baseScale], clamping to Second Life's
     * `[0.01m, 64m]` prim dimension bounds.
     */
    fun applyAxisScale(
        baseScale: Vec3,
        axis: GizmoAxis,
        ratio: Float,
        snapStep: Float = 0f,
    ): Vec3 {
        fun scaledComponent(base: Float): Float {
            val raw = base * ratio
            val snapped = if (snapStep > 0f) quantizeSnap(raw, snapStep).value else raw
            return snapped.coerceIn(MIN_PRIM_SCALE_METERS, MAX_PRIM_SCALE_METERS)
        }
        return when (axis) {
            GizmoAxis.X -> baseScale.copy(x = scaledComponent(baseScale.x))
            GizmoAxis.Y -> baseScale.copy(y = scaledComponent(baseScale.y))
            GizmoAxis.Z -> baseScale.copy(z = scaledComponent(baseScale.z))
        }
    }

    /**
     * Quantizes [value] to the nearest multiple of [step] when `step > 0f`.
     * Returns both the quantized value and integer step index for detent detection.
     */
    fun quantizeSnap(
        value: Float,
        step: Float,
    ): GizmoSnapResult {
        if (!value.isFinite() || step <= 0f || !step.isFinite()) {
            return GizmoSnapResult(value = if (value.isFinite()) value else 0f, stepIndex = 0)
        }
        val idx = (value / step).roundToInt()
        return GizmoSnapResult(value = idx * step, stepIndex = idx)
    }

    /** Returns `true` when moving from [previous] to [current] crosses or lands on zero. */
    fun crossedZero(previous: Float, current: Float): Boolean {
        if (abs(previous) < 1e-4f) return false
        return abs(current) < 1e-4f || (previous < 0f && current > 0f) || (previous > 0f && current < 0f)
    }

    /** Returns the canonical unit vector for [axis]. */
    fun axisUnitVector(axis: GizmoAxis): Vec3 = when (axis) {
        GizmoAxis.X -> Vec3(1f, 0f, 0f)
        GizmoAxis.Y -> Vec3(0f, 1f, 0f)
        GizmoAxis.Z -> Vec3(0f, 0f, 1f)
    }

    /** Returns an orthogonal reference tangent vector for [axis] (used for rotation rings). */
    fun axisTangentVector(axis: GizmoAxis): Vec3 = when (axis) {
        GizmoAxis.X -> Vec3(0f, 1f, 0f)
        GizmoAxis.Y -> Vec3(0f, 0f, 1f)
        GizmoAxis.Z -> Vec3(1f, 0f, 0f)
    }

    private fun buildAxisHandles(
        pivotWorld: Vec3,
        originScreen: WorldLabelProjector.ScreenPoint,
        basisRot: Quat,
        worldLen: Float,
        isRotateMode: Boolean,
        pose: CameraPose,
        fovDegrees: Float,
        nearPlane: Float,
        farPlane: Float,
        width: Int,
        height: Int,
        viewportOffsetX: Int,
        viewportWidth: Int,
    ): List<ProjectedAxisHandle> {
        val result = ArrayList<ProjectedAxisHandle>(3)
        for (axis in GizmoAxis.entries) {
            val worldDir = basisRot.rotate(axisUnitVector(axis)).normalized(EPSILON, axisUnitVector(axis))
            val worldTangent = basisRot.rotate(axisTangentVector(axis)).normalized(EPSILON, axisTangentVector(axis))
            if (isRotateMode) {
                val bitangent = worldDir.cross(worldTangent).normalized(EPSILON, Vec3(0f, 0f, 1f))
                val arcPts = ArrayList<Pair<Float, Float>>(ARC_SEGMENT_COUNT + 1)
                var tipX = originScreen.x
                var tipY = originScreen.y
                for (i in 0..ARC_SEGMENT_COUNT) {
                    val theta = (i.toFloat() / ARC_SEGMENT_COUNT.toFloat()) * (2.0 * PI)
                    val c = cos(theta).toFloat()
                    val s = sin(theta).toFloat()
                    val ringPoint = pivotWorld + (worldTangent * c + bitangent * s) * worldLen
                    val proj = WorldLabelProjector.projectWorldPoint(
                        worldPoint = ringPoint,
                        pose = pose,
                        fovDegrees = fovDegrees,
                        nearPlane = nearPlane,
                        farPlane = farPlane,
                        width = width,
                        height = height,
                        viewportOffsetX = viewportOffsetX,
                        viewportWidth = viewportWidth,
                    )
                    if (proj != null) {
                        arcPts += proj.x to proj.y
                        if (i == 0) {
                            tipX = proj.x
                            tipY = proj.y
                        }
                    }
                }
                if (arcPts.size >= 2) {
                    result += ProjectedAxisHandle(
                        axis = axis,
                        originX = originScreen.x,
                        originY = originScreen.y,
                        tipX = tipX,
                        tipY = tipY,
                        arcPoints = arcPts,
                        worldAxisDir = worldDir,
                        worldTangentRef = worldTangent,
                        depth = originScreen.depth,
                    )
                }
            } else {
                val tipWorld = pivotWorld + worldDir * worldLen
                val tipScreen = WorldLabelProjector.projectWorldPoint(
                    worldPoint = tipWorld,
                    pose = pose,
                    fovDegrees = fovDegrees,
                    nearPlane = nearPlane,
                    farPlane = farPlane,
                    width = width,
                    height = height,
                    viewportOffsetX = viewportOffsetX,
                    viewportWidth = viewportWidth,
                ) ?: continue
                result += ProjectedAxisHandle(
                    axis = axis,
                    originX = originScreen.x,
                    originY = originScreen.y,
                    tipX = tipScreen.x,
                    tipY = tipScreen.y,
                    arcPoints = emptyList(),
                    worldAxisDir = worldDir,
                    worldTangentRef = worldTangent,
                    depth = tipScreen.depth,
                )
            }
        }
        return result
    }

    private fun distanceToPolylinePx(
        px: Float,
        py: Float,
        points: List<Pair<Float, Float>>,
    ): Float {
        var minDist = Float.POSITIVE_INFINITY
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val d = distanceToSegmentPx(px, py, a.first, a.second, b.first, b.second)
            if (d < minDist) minDist = d
        }
        return minDist
    }

    private fun distanceToSegmentPx(
        px: Float,
        py: Float,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
    ): Float {
        val abx = bx - ax
        val aby = by - ay
        val lenSq = abx * abx + aby * aby
        if (lenSq < 1e-6f) {
            return hypot((px - ax).toDouble(), (py - ay).toDouble()).toFloat()
        }
        val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
        val cx = ax + t * abx
        val cy = ay + t * aby
        val dx = px - cx
        val dy = py - cy
        return sqrt(dx * dx + dy * dy)
    }
}
