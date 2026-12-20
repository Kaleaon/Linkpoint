package app.linkpoint.viewer.world.shared

import android.view.MotionEvent
import app.linkpoint.core.scene.AvatarPose
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.PoseBoneGroup
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.WorldHapticEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Active tool context driving [ViewportGizmoController]. */
enum class ViewportGizmoKind {
    NONE,
    BUILD_STUDIO,
    AVATAR_POSER,
}

/** Configuration pushed from UI (`WorldScreen`) into [ViewportGizmoController]. */
data class ViewportGizmoConfig(
    val kind: ViewportGizmoKind = ViewportGizmoKind.NONE,
    val mode: GizmoMode = GizmoMode.TRANSLATE,
    val coordFrame: GizmoCoordFrame = GizmoCoordFrame.WORLD,
    val snapEnabled: Boolean = false,
    val gridSnapMeters: Float = DEFAULT_GRID_SNAP_METERS,
    val angleSnapDegrees: Float = DEFAULT_ANGLE_SNAP_DEGREES,
    val scaleSnapMeters: Float = DEFAULT_SCALE_SNAP_METERS,
    val isObjectLocked: Boolean = false,
    val buildEditLinkedMode: Boolean = false,
    val buildMultiSelectMode: Boolean = false,
    val selectedLocalIds: List<Long> = emptyList(),
    val poserGroup: PoseBoneGroup = PoseBoneGroup.HEAD_SPINE,
    val selectedBoneName: String = PoseBoneGroup.HEAD_SPINE.joints.first().boneName,
    val avatarPoseState: AvatarPoseState = AvatarPoseState.INACTIVE,
    val density: Float = 2f,
) {
    companion object {
        const val DEFAULT_GRID_SNAP_METERS: Float = 0.25f
        const val DEFAULT_ANGLE_SNAP_DEGREES: Float = 15f
        const val DEFAULT_SCALE_SNAP_METERS: Float = 0.05f
        val INACTIVE = ViewportGizmoConfig()
    }
}

/** Single object transform update emitted during or at the end of a Build Studio gizmo drag. */
data class GizmoBuildTransformUpdate(
    val localId: Long,
    val position: Vec3? = null,
    val rotation: Quat? = null,
    val scale: Vec3? = null,
)

/** Callbacks wired from `WorldScreen` to bridge gizmo edits to `ViewerSession`, `PoserDrawer`, and `WorldHapticEngine`. */
data class ViewportGizmoCallbacks(
    val onBuildTransformApply: (
        updates: List<GizmoBuildTransformUpdate>,
        isFinal: Boolean,
        beforePositions: Map<Long, Vec3>,
    ) -> Unit = { _, _, _ -> },
    val onPoserSelectBone: (boneName: String) -> Unit = {},
    val onPoserBoneDrag: (boneName: String, rotation: BoneRotationDeg, isFinal: Boolean) -> Unit = { _, _, _ -> },
    val onHapticEvent: (WorldHapticEvent) -> Unit = {},
)

/**
 * Shared, backend-agnostic gizmo state and drag controller composed by both Filament
 * (`WorldRenderer`) and OpenGL ES (`GlesWorldRenderer`).
 *
 * Projects Build Studio and Avatar Poser gizmos every frame via [ViewportGizmoProjector],
 * handles pointer-ID-scoped touch grabs from [app.linkpoint.viewer.world.ViewportTouchController],
 * hit-tests 30 Hz stylus hover updates from [app.linkpoint.viewer.world.StylusHoverTracker],
 * and emits throttled optimistic transform updates plus LRA haptic detents.
 */
class ViewportGizmoController(
    private val scene: SceneStore,
    private val ownLocalIdProvider: () -> Long?,
    private val avatarPoseProvider: (Long) -> AvatarPose? = { null },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val networkThrottleMs: Long = DEFAULT_NETWORK_THROTTLE_MS,
) {
    private data class CameraSnapshot(
        val pose: CameraPose,
        val fovDegrees: Float,
        val nearPlane: Float,
        val farPlane: Float,
        val viewportWidth: Int,
        val viewportHeight: Int,
        val activeViewportWidth: Int,
        val viewportOffsetX: Int,
        val nowNanos: Long,
    )

    private data class BuildObjectBaseline(
        val localId: Long,
        val parentId: Long,
        val parentWorldRot: Quat,
        val localPosition: Vec3,
        val worldPosition: Vec3,
        val localRotation: Quat,
        val worldRotation: Quat,
        val scale: Vec3,
    )

    private data class ActiveBuildDrag(
        val mode: GizmoMode,
        val axis: GizmoAxis,
        val pivotWorld: Vec3,
        val axisDir: Vec3,
        val tangentRef: Vec3,
        val handleLengthMeters: Float,
        val startParam: Float,
        val baselines: List<BuildObjectBaseline>,
        var lastSnappedStepIndex: Int? = null,
        var lastRawValue: Float = 0f,
        var lastNetworkSendMs: Long = 0L,
        var latestUpdates: List<GizmoBuildTransformUpdate> = emptyList(),
    )

    private data class ActivePoserDrag(
        val boneName: String,
        val axis: GizmoAxis,
        val pivotWorld: Vec3,
        val axisDir: Vec3,
        val tangentRef: Vec3,
        val startAngleDeg: Float,
        val baselineRotation: BoneRotationDeg,
        var lastSnappedStepIndex: Int? = null,
        var lastRawAngleDeg: Float = 0f,
        var latestRotation: BoneRotationDeg = baselineRotation,
    )

    private val lock = Any()
    private val _gizmoState = MutableStateFlow(ProjectedGizmoState.INACTIVE)
    val gizmoState: StateFlow<ProjectedGizmoState> = _gizmoState.asStateFlow()

    @Volatile private var config: ViewportGizmoConfig = ViewportGizmoConfig.INACTIVE

    @Volatile private var callbacks: ViewportGizmoCallbacks = ViewportGizmoCallbacks()

    private var lastCamera: CameraSnapshot? = null
    private var hoveredHandle: GizmoHandleId? = null
    private var activeHandle: GizmoHandleId? = null
    private var activeDeltaLabel: String? = null
    private var activeBuildDrag: ActiveBuildDrag? = null
    private var activePoserDrag: ActivePoserDrag? = null

    fun configure(next: ViewportGizmoConfig) {
        synchronized(lock) {
            val kindChanged = config.kind != next.kind
            config = next
            if (kindChanged || next.kind == ViewportGizmoKind.NONE) {
                activeBuildDrag = null
                activePoserDrag = null
                activeHandle = null
                activeDeltaLabel = null
                hoveredHandle = null
            }
            if (next.kind == ViewportGizmoKind.NONE) {
                _gizmoState.value = ProjectedGizmoState.INACTIVE
                return
            }
            reprojectLocked()
        }
    }

    fun setCallbacks(next: ViewportGizmoCallbacks?) {
        callbacks = next ?: ViewportGizmoCallbacks()
    }

    fun reset() {
        synchronized(lock) {
            lastCamera = null
            hoveredHandle = null
            activeHandle = null
            activeDeltaLabel = null
            activeBuildDrag = null
            activePoserDrag = null
            if (_gizmoState.value.active) {
                _gizmoState.value = ProjectedGizmoState.INACTIVE
            }
        }
    }

    /** Called once per rendered frame from both Filament and OpenGL ES renderers. */
    fun updateFrame(
        pose: CameraPose,
        fovDegrees: Float,
        nearPlane: Float,
        farPlane: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        nowNanos: Long,
        destroyed: Boolean,
        cubemapPoseOverride: CameraPose?,
        stereoPreviewEnabled: Boolean,
        lastStereoEyes: Pair<CameraPose, CameraPose>?,
    ) {
        synchronized(lock) {
            if (destroyed || cubemapPoseOverride != null || viewportWidth <= 0 || viewportHeight <= 0) {
                if (_gizmoState.value.active) {
                    _gizmoState.value = ProjectedGizmoState.INACTIVE
                }
                return
            }
            val isStereo = stereoPreviewEnabled && viewportWidth >= 2
            val activePose = if (isStereo) lastStereoEyes?.first ?: pose else pose
            val vpWidth = if (isStereo) (viewportWidth / 2).coerceAtLeast(1) else viewportWidth
            lastCamera = CameraSnapshot(
                pose = activePose,
                fovDegrees = fovDegrees,
                nearPlane = nearPlane,
                farPlane = farPlane,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                activeViewportWidth = vpWidth,
                viewportOffsetX = 0,
                nowNanos = nowNanos,
            )
            if (config.kind == ViewportGizmoKind.NONE) {
                if (_gizmoState.value.active) {
                    _gizmoState.value = ProjectedGizmoState.INACTIVE
                }
                return
            }
            reprojectLocked()
        }
    }

    /**
     * Hit-tests a 30 Hz stylus hover event against the currently projected gizmo handles and
     * updates [ProjectedGizmoState.hoveredHandle] immediately without full-scene raycasting.
     */
    fun onStylusHover(
        action: Int,
        xPx: Float,
        yPx: Float,
    ): GizmoHandleId? = synchronized(lock) {
        val state = _gizmoState.value
        if (!state.active || action == MotionEvent.ACTION_HOVER_EXIT) {
            if (hoveredHandle != null) {
                hoveredHandle = null
                _gizmoState.value = state.copy(hoveredHandle = null)
            }
            return@synchronized null
        }
        val radius = ViewportGizmoProjector.hitRadiusPx(MotionEvent.TOOL_TYPE_STYLUS, config.density)
        val hit = ViewportGizmoProjector.hitTestHandle(state, xPx, yPx, radius)
        if (hit != hoveredHandle) {
            hoveredHandle = hit
            _gizmoState.value = state.copy(hoveredHandle = hit)
        }
        hit
    }

    /**
     * Touch-down handler wired into [app.linkpoint.viewer.world.ViewportTouchController.onGizmoGrabDown].
     * Returns `true` if a gizmo handle or joint pin claimed the pointer; `false` allows camera
     * orbit, pinch zoom, and tap picking to proceed normally.
     */
    fun onGizmoGrabDown(
        xPx: Float,
        yPx: Float,
        toolType: Int = MotionEvent.TOOL_TYPE_FINGER,
    ): Boolean {
        val hapticToDispatch: WorldHapticEvent?
        var boneToSelect: String? = null
        val claimed = synchronized(lock) {
            val state = _gizmoState.value
            val cam = lastCamera ?: return@synchronized false
            if (!state.active) return@synchronized false
            if (!state.isPoserMode && (state.locked || config.isObjectLocked)) return@synchronized false

            val radius = ViewportGizmoProjector.hitRadiusPx(toolType, config.density)
            val hit = ViewportGizmoProjector.hitTestHandle(state, xPx, yPx, radius)
                ?: return@synchronized false

            when (hit) {
                is GizmoHandleId.JointPin -> {
                    boneToSelect = hit.boneName
                    config = config.copy(selectedBoneName = hit.boneName)
                    activeHandle = null
                    activeDeltaLabel = null
                    reprojectLocked()
                    return@synchronized true
                }

                is GizmoHandleId.Axis -> {
                    val handle = state.handles.firstOrNull { it.axis == hit.axis }
                        ?: return@synchronized false
                    val ray = ViewportGizmoProjector.pointerRay(
                        xPx = xPx,
                        yPx = yPx,
                        pose = cam.pose,
                        fovDegrees = cam.fovDegrees,
                        viewportWidth = cam.activeViewportWidth,
                        viewportHeight = cam.viewportHeight,
                        viewportOffsetX = cam.viewportOffsetX,
                    )
                    if (state.isPoserMode) {
                        val startAngle = ViewportGizmoProjector.solveRayPlaneAngleDeg(
                            ray = ray,
                            pivot = state.pivotWorld,
                            planeNormal = handle.worldAxisDir,
                            refTangent = handle.worldTangentRef,
                        ) ?: return@synchronized false
                        val boneName = state.selectedBoneName ?: config.selectedBoneName
                        val baseRot = config.avatarPoseState.rotations[boneName] ?: BoneRotationDeg.ZERO
                        activePoserDrag = ActivePoserDrag(
                            boneName = boneName,
                            axis = hit.axis,
                            pivotWorld = state.pivotWorld,
                            axisDir = handle.worldAxisDir,
                            tangentRef = handle.worldTangentRef,
                            startAngleDeg = startAngle,
                            baselineRotation = baseRot,
                            lastSnappedStepIndex = null,
                            lastRawAngleDeg = 0f,
                            latestRotation = baseRot,
                        )
                        activeBuildDrag = null
                        activeHandle = hit
                        activeDeltaLabel = formatAngleDelta(0f)
                        _gizmoState.value = state.copy(activeHandle = hit, deltaLabel = activeDeltaLabel)
                        return@synchronized true
                    } else {
                        val baselines = captureBuildBaselinesLocked(cam.nowNanos)
                        if (baselines.isEmpty()) return@synchronized false
                        val startParam = if (state.mode == GizmoMode.ROTATE) {
                            ViewportGizmoProjector.solveRayPlaneAngleDeg(
                                ray = ray,
                                pivot = state.pivotWorld,
                                planeNormal = handle.worldAxisDir,
                                refTangent = handle.worldTangentRef,
                            )
                        } else {
                            ViewportGizmoProjector.solveRayAxisParameter(
                                ray = ray,
                                pivot = state.pivotWorld,
                                axisDir = handle.worldAxisDir,
                            )
                        } ?: return@synchronized false
                        activeBuildDrag = ActiveBuildDrag(
                            mode = state.mode,
                            axis = hit.axis,
                            pivotWorld = state.pivotWorld,
                            axisDir = handle.worldAxisDir,
                            tangentRef = handle.worldTangentRef,
                            handleLengthMeters = state.worldHandleLengthMeters,
                            startParam = startParam,
                            baselines = baselines,
                            lastNetworkSendMs = 0L,
                        )
                        activePoserDrag = null
                        activeHandle = hit
                        activeDeltaLabel = initialDeltaLabel(state.mode)
                        _gizmoState.value = state.copy(activeHandle = hit, deltaLabel = activeDeltaLabel)
                        return@synchronized true
                    }
                }
            }
        }

        if (!claimed) return false
        hapticToDispatch = WorldHapticEvent.GizmoAxisSelect
        boneToSelect?.let { callbacks.onPoserSelectBone(it) }
        callbacks.onHapticEvent(hapticToDispatch)
        return true
    }

    /** Touch-move handler wired into [app.linkpoint.viewer.world.ViewportTouchController.onGizmoGrabMove]. */
    fun onGizmoGrabMove(
        xPx: Float,
        yPx: Float,
    ) {
        var buildUpdatesToSend: List<GizmoBuildTransformUpdate>? = null
        var beforePositions: Map<Long, Vec3> = emptyMap()
        var poserUpdateToSend: Pair<String, BoneRotationDeg>? = null
        var detentHaptic: WorldHapticEvent? = null

        synchronized(lock) {
            val cam = lastCamera ?: return
            val ray = ViewportGizmoProjector.pointerRay(
                xPx = xPx,
                yPx = yPx,
                pose = cam.pose,
                fovDegrees = cam.fovDegrees,
                viewportWidth = cam.activeViewportWidth,
                viewportHeight = cam.viewportHeight,
                viewportOffsetX = cam.viewportOffsetX,
            )

            val poserDrag = activePoserDrag
            if (poserDrag != null) {
                val curAngle = ViewportGizmoProjector.solveRayPlaneAngleDeg(
                    ray = ray,
                    pivot = poserDrag.pivotWorld,
                    planeNormal = poserDrag.axisDir,
                    refTangent = poserDrag.tangentRef,
                ) ?: return
                val rawDelta = ViewportGizmoProjector.shortestAngleDeltaDeg(poserDrag.startAngleDeg, curAngle)
                val effectiveDelta = if (config.snapEnabled) {
                    val snap = ViewportGizmoProjector.quantizeSnap(rawDelta, config.angleSnapDegrees)
                    if (poserDrag.lastSnappedStepIndex != null && snap.stepIndex != poserDrag.lastSnappedStepIndex) {
                        detentHaptic = WorldHapticEvent.GizmoSnapDetent(isZeroCrossing = snap.stepIndex == 0)
                    }
                    poserDrag.lastSnappedStepIndex = snap.stepIndex
                    snap.value
                } else {
                    if (ViewportGizmoProjector.crossedZero(poserDrag.lastRawAngleDeg, rawDelta)) {
                        detentHaptic = WorldHapticEvent.GizmoSnapDetent(isZeroCrossing = true)
                    }
                    rawDelta
                }
                poserDrag.lastRawAngleDeg = rawDelta

                val updatedRot = applyPoserAxisDelta(poserDrag.baselineRotation, poserDrag.axis, effectiveDelta).clamped()
                poserDrag.latestRotation = updatedRot
                val axisValue = when (poserDrag.axis) {
                    GizmoAxis.X -> updatedRot.rollDeg
                    GizmoAxis.Y -> updatedRot.pitchDeg
                    GizmoAxis.Z -> updatedRot.yawDeg
                }
                activeDeltaLabel = formatAngleDelta(axisValue)
                config = config.copy(
                    avatarPoseState = config.avatarPoseState.copy(
                        enabled = true,
                        rotations = config.avatarPoseState.rotations + (poserDrag.boneName to updatedRot),
                    ),
                )
                poserUpdateToSend = poserDrag.boneName to updatedRot
                reprojectLocked()
                return@synchronized
            }

            val buildDrag = activeBuildDrag ?: return
            val updates = solveBuildDragLocked(buildDrag, ray) { haptic -> detentHaptic = haptic } ?: return
            buildDrag.latestUpdates = updates
            applyOptimisticLocalUpdates(updates)
            reprojectLocked()

            val nowMs = clockMs()
            if (buildDrag.lastNetworkSendMs == 0L || (nowMs - buildDrag.lastNetworkSendMs) >= networkThrottleMs) {
                buildDrag.lastNetworkSendMs = nowMs
                buildUpdatesToSend = updates
                beforePositions = buildDrag.baselines.associate { it.localId to it.localPosition }
            }
        }

        detentHaptic?.let { callbacks.onHapticEvent(it) }
        poserUpdateToSend?.let { (bone, rot) -> callbacks.onPoserBoneDrag(bone, rot, false) }
        buildUpdatesToSend?.let { updates ->
            callbacks.onBuildTransformApply(updates, false, beforePositions)
        }
    }

    /** Touch-up handler wired into [app.linkpoint.viewer.world.ViewportTouchController.onGizmoGrabUp]. */
    fun onGizmoGrabUp(
        xPx: Float,
        yPx: Float,
    ) {
        // Process final pointer coordinates before releasing.
        onGizmoGrabMove(xPx, yPx)

        var finalBuildUpdates: List<GizmoBuildTransformUpdate>? = null
        var beforePositions: Map<Long, Vec3> = emptyMap()
        var finalPoserUpdate: Pair<String, BoneRotationDeg>? = null

        synchronized(lock) {
            val buildDrag = activeBuildDrag
            if (buildDrag != null) {
                if (buildDrag.latestUpdates.isNotEmpty()) {
                    finalBuildUpdates = buildDrag.latestUpdates
                    beforePositions = buildDrag.baselines.associate { it.localId to it.localPosition }
                }
                activeBuildDrag = null
            }
            val poserDrag = activePoserDrag
            if (poserDrag != null) {
                finalPoserUpdate = poserDrag.boneName to poserDrag.latestRotation
                activePoserDrag = null
            }
            activeHandle = null
            activeDeltaLabel = null
            reprojectLocked()
        }

        finalBuildUpdates?.let { updates ->
            callbacks.onBuildTransformApply(updates, true, beforePositions)
        }
        finalPoserUpdate?.let { (bone, rot) ->
            callbacks.onPoserBoneDrag(bone, rot, true)
        }
    }

    /** Cancel handler wired into [app.linkpoint.viewer.world.ViewportTouchController.onGizmoGrabCancel]. */
    fun onGizmoGrabCancel() {
        var restorePoser: Pair<String, BoneRotationDeg>? = null
        synchronized(lock) {
            val buildDrag = activeBuildDrag
            if (buildDrag != null) {
                val restoreUpdates = buildDrag.baselines.map { base ->
                    GizmoBuildTransformUpdate(
                        localId = base.localId,
                        position = base.localPosition,
                        rotation = base.localRotation,
                        scale = base.scale,
                    )
                }
                applyOptimisticLocalUpdates(restoreUpdates)
                activeBuildDrag = null
            }
            val poserDrag = activePoserDrag
            if (poserDrag != null) {
                restorePoser = poserDrag.boneName to poserDrag.baselineRotation
                activePoserDrag = null
            }
            activeHandle = null
            activeDeltaLabel = null
            reprojectLocked()
        }
        restorePoser?.let { (bone, rot) ->
            callbacks.onPoserBoneDrag(bone, rot, false)
        }
    }

    private fun solveBuildDragLocked(
        drag: ActiveBuildDrag,
        ray: app.linkpoint.core.scene.Ray3,
        onDetent: (WorldHapticEvent) -> Unit,
    ): List<GizmoBuildTransformUpdate>? = when (drag.mode) {
        GizmoMode.TRANSLATE -> {
            val curT = ViewportGizmoProjector.solveRayAxisParameter(ray, drag.pivotWorld, drag.axisDir)
                ?: return null
            val rawDelta = curT - drag.startParam
            val effectiveDelta = resolveSnappedDelta(
                drag = drag,
                rawDelta = rawDelta,
                snapStep = config.gridSnapMeters,
                onDetent = onDetent,
            )
            val worldDelta = drag.axisDir * effectiveDelta
            activeDeltaLabel = formatMetersDelta(effectiveDelta)
            drag.baselines.map { base ->
                val localDelta = if (base.parentId != 0L) {
                    base.parentWorldRot.inverse().rotate(worldDelta)
                } else {
                    worldDelta
                }
                GizmoBuildTransformUpdate(
                    localId = base.localId,
                    position = base.localPosition + localDelta,
                )
            }
        }

        GizmoMode.ROTATE -> {
            val curAngle = ViewportGizmoProjector.solveRayPlaneAngleDeg(
                ray = ray,
                pivot = drag.pivotWorld,
                planeNormal = drag.axisDir,
                refTangent = drag.tangentRef,
            ) ?: return null
            val rawDelta = ViewportGizmoProjector.shortestAngleDeltaDeg(drag.startParam, curAngle)
            val effectiveDelta = resolveSnappedDelta(
                drag = drag,
                rawDelta = rawDelta,
                snapStep = config.angleSnapDegrees,
                onDetent = onDetent,
            )
            val deltaQuat = axisAngleQuat(drag.axisDir, (effectiveDelta * PI / 180.0).toFloat())
            activeDeltaLabel = formatAngleDelta(effectiveDelta)
            val multiSelect = drag.baselines.size > 1
            drag.baselines.map { base ->
                val newWorldRot = (deltaQuat * base.worldRotation).normalized()
                val newLocalRot = if (base.parentId != 0L) {
                    (base.parentWorldRot.inverse() * newWorldRot).normalized()
                } else {
                    newWorldRot
                }
                val newPos = if (multiSelect) {
                    val rotatedOffset = deltaQuat.rotate(base.worldPosition - drag.pivotWorld)
                    val newWorldPos = drag.pivotWorld + rotatedOffset
                    if (base.parentId != 0L) {
                        base.localPosition + base.parentWorldRot.inverse().rotate(newWorldPos - base.worldPosition)
                    } else {
                        newWorldPos
                    }
                } else {
                    null
                }
                GizmoBuildTransformUpdate(
                    localId = base.localId,
                    position = newPos,
                    rotation = newLocalRot,
                )
            }
        }

        GizmoMode.SCALE -> {
            val curT = ViewportGizmoProjector.solveRayAxisParameter(ray, drag.pivotWorld, drag.axisDir)
                ?: return null
            val rawDelta = curT - drag.startParam
            val effectiveDelta = resolveSnappedDelta(
                drag = drag,
                rawDelta = rawDelta,
                snapStep = config.scaleSnapMeters,
                onDetent = onDetent,
            )
            val ratio = ViewportGizmoProjector.computeScaleRatio(effectiveDelta, drag.handleLengthMeters)
            val snapStep = if (config.snapEnabled) config.scaleSnapMeters else 0f
            activeDeltaLabel = formatScaleRatio(ratio)
            drag.baselines.map { base ->
                GizmoBuildTransformUpdate(
                    localId = base.localId,
                    scale = ViewportGizmoProjector.applyAxisScale(base.scale, drag.axis, ratio, snapStep),
                )
            }
        }
    }

    private fun resolveSnappedDelta(
        drag: ActiveBuildDrag,
        rawDelta: Float,
        snapStep: Float,
        onDetent: (WorldHapticEvent) -> Unit,
    ): Float {
        val result = if (config.snapEnabled && snapStep > 0f) {
            val snap = ViewportGizmoProjector.quantizeSnap(rawDelta, snapStep)
            if (drag.lastSnappedStepIndex != null && snap.stepIndex != drag.lastSnappedStepIndex) {
                onDetent(WorldHapticEvent.GizmoSnapDetent(isZeroCrossing = snap.stepIndex == 0))
            }
            drag.lastSnappedStepIndex = snap.stepIndex
            snap.value
        } else {
            if (ViewportGizmoProjector.crossedZero(drag.lastRawValue, rawDelta)) {
                onDetent(WorldHapticEvent.GizmoSnapDetent(isZeroCrossing = true))
            }
            rawDelta
        }
        drag.lastRawValue = rawDelta
        return result
    }

    private fun applyOptimisticLocalUpdates(updates: List<GizmoBuildTransformUpdate>) {
        for (update in updates) {
            scene.updateObjectLocal(update.localId) { obj ->
                obj.copy(
                    position = update.position ?: obj.position,
                    rotation = update.rotation ?: obj.rotation,
                    scale = update.scale ?: obj.scale,
                )
            }
        }
    }

    private fun captureBuildBaselinesLocked(nowNanos: Long): List<BuildObjectBaseline> {
        val targets = resolveBuildTargetObjectsLocked()
        return targets.map { obj ->
            val wt = scene.interpolatedWorldTransform(obj, nowNanos) ?: scene.worldTransform(obj)
            val worldPos = wt?.first ?: obj.position
            val worldRot = wt?.second ?: obj.rotation
            val parentRot = if (obj.parentId != 0L) {
                val parent = scene.get(obj.parentId)
                parent?.let { scene.interpolatedWorldTransform(it, nowNanos)?.second ?: scene.worldTransform(it)?.second }
                    ?: Quat.IDENTITY
            } else {
                Quat.IDENTITY
            }
            BuildObjectBaseline(
                localId = obj.localId,
                parentId = obj.parentId,
                parentWorldRot = parentRot,
                localPosition = obj.position,
                worldPosition = worldPos,
                localRotation = obj.rotation,
                worldRotation = worldRot,
                scale = obj.scale,
            )
        }
    }

    private fun resolveBuildTargetObjectsLocked(): List<SimObject> {
        val ids = config.selectedLocalIds
        if (ids.isEmpty()) return emptyList()
        val resolved = LinkedHashMap<Long, SimObject>(ids.size)
        for (id in ids) {
            val obj = scene.get(id) ?: continue
            if (obj.isAvatar) continue
            val target = if (config.buildEditLinkedMode && !config.buildMultiSelectMode) {
                obj
            } else {
                scene.linksetRoot(obj) ?: obj
            }
            resolved[target.localId] = target
        }
        return resolved.values.toList()
    }

    private fun reprojectLocked() {
        val cam = lastCamera ?: return
        val cfg = config
        val nextState = when (cfg.kind) {
            ViewportGizmoKind.NONE -> ProjectedGizmoState.INACTIVE

            ViewportGizmoKind.BUILD_STUDIO -> {
                val targets = resolveBuildTargetObjectsLocked()
                if (targets.isEmpty()) {
                    ProjectedGizmoState.INACTIVE
                } else {
                    var sumX = 0f
                    var sumY = 0f
                    var sumZ = 0f
                    var primaryRot = Quat.IDENTITY
                    for ((index, obj) in targets.withIndex()) {
                        val wt = scene.interpolatedWorldTransform(obj, cam.nowNanos) ?: scene.worldTransform(obj)
                        val pos = wt?.first ?: obj.position
                        sumX += pos.x
                        sumY += pos.y
                        sumZ += pos.z
                        if (index == targets.lastIndex) {
                            primaryRot = wt?.second ?: obj.rotation
                        }
                    }
                    val invCount = 1f / targets.size.toFloat()
                    val centroid = Vec3(sumX * invCount, sumY * invCount, sumZ * invCount)
                    ViewportGizmoProjector.projectBuildGizmo(
                        pivotWorld = centroid,
                        pivotRotation = primaryRot,
                        mode = cfg.mode,
                        coordFrame = cfg.coordFrame,
                        snapEnabled = cfg.snapEnabled,
                        locked = cfg.isObjectLocked,
                        pose = cam.pose,
                        fovDegrees = cam.fovDegrees,
                        nearPlane = cam.nearPlane,
                        farPlane = cam.farPlane,
                        width = cam.viewportWidth,
                        height = cam.viewportHeight,
                        density = cfg.density,
                        viewportOffsetX = cam.viewportOffsetX,
                        viewportWidth = cam.activeViewportWidth,
                        hoveredHandle = hoveredHandle,
                        activeHandle = activeHandle,
                        deltaLabel = activeDeltaLabel,
                    )
                }
            }

            ViewportGizmoKind.AVATAR_POSER -> {
                val selfId = ownLocalIdProvider()
                val selfAvatar = selfId?.let { scene.get(it) }
                if (selfAvatar == null) {
                    ProjectedGizmoState.INACTIVE
                } else {
                    val wt = scene.interpolatedWorldTransform(selfAvatar, cam.nowNanos)
                        ?: scene.worldTransform(selfAvatar)
                    val avPos = wt?.first ?: selfAvatar.position
                    val avRot = wt?.second ?: selfAvatar.rotation
                    val avPose = avatarPoseProvider(selfAvatar.localId)
                        ?: AvatarRig.computePose(selfAvatar.scale.z)
                    val overriddenBones = cfg.avatarPoseState.rotations.entries
                        .filter { !it.value.isZero }
                        .map { it.key }
                        .toSet()
                    ViewportGizmoProjector.projectPoserGizmo(
                        avatarWorldPos = avPos,
                        avatarWorldRot = avRot,
                        avatarPose = avPose,
                        boneGroup = cfg.poserGroup,
                        selectedBoneName = cfg.selectedBoneName,
                        overriddenBones = overriddenBones,
                        snapEnabled = cfg.snapEnabled,
                        pose = cam.pose,
                        fovDegrees = cam.fovDegrees,
                        nearPlane = cam.nearPlane,
                        farPlane = cam.farPlane,
                        width = cam.viewportWidth,
                        height = cam.viewportHeight,
                        density = cfg.density,
                        viewportOffsetX = cam.viewportOffsetX,
                        viewportWidth = cam.activeViewportWidth,
                        hoveredHandle = hoveredHandle,
                        activeHandle = activeHandle,
                        deltaLabel = activeDeltaLabel,
                    )
                }
            }
        }
        _gizmoState.value = nextState
    }

    private fun applyPoserAxisDelta(
        base: BoneRotationDeg,
        axis: GizmoAxis,
        deltaDeg: Float,
    ): BoneRotationDeg = when (axis) {
        GizmoAxis.X -> base.copy(rollDeg = base.rollDeg + deltaDeg)
        GizmoAxis.Y -> base.copy(pitchDeg = base.pitchDeg + deltaDeg)
        GizmoAxis.Z -> base.copy(yawDeg = base.yawDeg + deltaDeg)
    }

    private fun initialDeltaLabel(mode: GizmoMode): String = when (mode) {
        GizmoMode.TRANSLATE -> formatMetersDelta(0f)
        GizmoMode.ROTATE -> formatAngleDelta(0f)
        GizmoMode.SCALE -> formatScaleRatio(1f)
    }

    private fun formatMetersDelta(meters: Float): String {
        val sign = if (meters > 0.0005f) "+" else ""
        return "$sign${LocaleFormatters.formatDecimal(meters, decimals = 2)} m"
    }

    private fun formatAngleDelta(degrees: Float): String {
        val sign = if (degrees > 0.05f) "+" else ""
        return "$sign${LocaleFormatters.formatDecimal(degrees, decimals = 1)}\u00B0"
    }

    private fun formatScaleRatio(ratio: Float): String = "${LocaleFormatters.formatDecimal(ratio, decimals = 2)}\u00D7"

    private fun axisAngleQuat(axis: Vec3, radians: Float): Quat {
        val unit = axis.normalized(1e-6f, Vec3(0f, 0f, 1f))
        val half = radians * 0.5f
        val s = sin(half)
        val c = cos(half)
        return Quat(unit.x * s, unit.y * s, unit.z * s, c).normalized()
    }

    private fun Quat.normalized(): Quat {
        val len = sqrt(x * x + y * y + z * z + w * w)
        return if (len > 1e-6f) Quat(x / len, y / len, z / len, w / len) else Quat.IDENTITY
    }

    companion object {
        /** ~20 Hz network update cadence while dragging; final release always sends immediately. */
        const val DEFAULT_NETWORK_THROTTLE_MS: Long = 50L
    }
}
