package app.linkpoint.viewer.world.shared

import android.view.View
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.diagnostics.DiagnosticPickHit
import app.linkpoint.core.diagnostics.SceneDiagnosticsAnalyzer
import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldPicker
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Stateful viewport tap dispatch, center reticle picking, diagnostic center picking, and pick
 * executor coordinator shared identically by Filament (`WorldRenderer`) and OpenGL ES
 * (`GlesWorldRenderer`).
 */
class SharedViewportPickCoordinator(
    private val scene: SceneStore,
    private val cameraRig: CameraRig,
    private val hudControls: SharedHudControlCoordinator,
    private val pickingSupport: SharedWorldPickingSupport,
    private val isDestroyed: () -> Boolean,
    private val isStereoPreviewEnabled: () -> Boolean,
    private val isStereoHeadTrackingPaused: () -> Boolean,
    private val lastStereoEyesProvider: () -> Pair<CameraPose, CameraPose>?,
    private val lastCameraPoseProvider: () -> CameraPose,
    private val targetProvider: () -> Vec3,
    private val fovDegreesProvider: () -> Float,
    private val isDiagnosticPickMode: () -> Boolean,
    private val setDiagnosticPickMode: (Boolean) -> Unit,
    private val ownLocalIdProvider: () -> Long?,
    private val selfAvatarIdProvider: () -> UUID?,
    private val assetBlacklistProvider: () -> AssetBlacklistSnapshot,
    private val buildDiagnosticRayTargets: (CameraPose, Float) -> List<SharedPendingRayTarget>,
    private val onWorldPickProvider: () -> ((PickHit) -> Unit)?,
    private val onDiagnosticPickProvider: () -> ((List<DiagnosticPickHit>) -> Unit)?,
    private val pickExecutor: Executor,
) {
    constructor(
        threadName: String,
        session: ViewerSession,
        cameraRig: CameraRig,
        hudControls: SharedHudControlCoordinator,
        pickingSupport: SharedWorldPickingSupport,
        isDestroyed: () -> Boolean,
        isStereoPreviewEnabled: () -> Boolean,
        isStereoHeadTrackingPaused: () -> Boolean,
        lastStereoEyesProvider: () -> Pair<CameraPose, CameraPose>?,
        lastCameraPoseProvider: () -> CameraPose,
        targetProvider: () -> Vec3,
        fovDegreesProvider: () -> Float,
        isDiagnosticPickMode: () -> Boolean,
        setDiagnosticPickMode: (Boolean) -> Unit,
        ownLocalIdProvider: () -> Long?,
        assetBlacklistProvider: () -> AssetBlacklistSnapshot,
        buildDiagnosticRayTargets: (CameraPose, Float) -> List<SharedPendingRayTarget>,
        onWorldPickProvider: () -> ((PickHit) -> Unit)?,
        onDiagnosticPickProvider: () -> ((List<DiagnosticPickHit>) -> Unit)?,
    ) : this(
        scene = session.scene,
        cameraRig = cameraRig,
        hudControls = hudControls,
        pickingSupport = pickingSupport,
        isDestroyed = isDestroyed,
        isStereoPreviewEnabled = isStereoPreviewEnabled,
        isStereoHeadTrackingPaused = isStereoHeadTrackingPaused,
        lastStereoEyesProvider = lastStereoEyesProvider,
        lastCameraPoseProvider = lastCameraPoseProvider,
        targetProvider = targetProvider,
        fovDegreesProvider = fovDegreesProvider,
        isDiagnosticPickMode = isDiagnosticPickMode,
        setDiagnosticPickMode = setDiagnosticPickMode,
        ownLocalIdProvider = ownLocalIdProvider,
        selfAvatarIdProvider = { session.selfId },
        assetBlacklistProvider = assetBlacklistProvider,
        buildDiagnosticRayTargets = buildDiagnosticRayTargets,
        onWorldPickProvider = onWorldPickProvider,
        onDiagnosticPickProvider = onDiagnosticPickProvider,
        pickExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, threadName).apply { isDaemon = true }
        },
    )

    private val pickGeneration = AtomicLong(0L)

    fun dispatchViewportTap(
        hostView: View,
        tapX: Float,
        tapY: Float,
    ): Boolean = dispatchViewportTap(
        hostView = hostView,
        tapX = tapX,
        tapY = tapY,
        viewWidth = hostView.width,
        viewHeight = hostView.height,
        postToMainThread = { action -> hostView.post(action) },
    )

    fun dispatchViewportTap(
        hostView: View?,
        tapX: Float,
        tapY: Float,
        viewWidth: Int,
        viewHeight: Int,
        postToMainThread: (() -> Unit) -> Unit,
    ): Boolean {
        if (viewWidth <= 0 || viewHeight <= 0) return false
        val isDiagPick = isDiagnosticPickMode()
        hudControls.dispatchHudTap(hostView, tapX, tapY, viewWidth, viewHeight, isDiagPick)?.let { return it }
        val pose = lastCameraPoseProvider()
        val fov = fovDegreesProvider()
        val stereoEyes = resolveStereoEyes(viewWidth)
        val eyeMap = cameraRig.resolveEyeViewport(
            xPx = tapX,
            yPx = tapY,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            stereoEnabled = isStereoPreviewEnabled(),
            monoPose = pose,
            stereoEyes = stereoEyes,
        )
        val activePose = eyeMap.pose
        val gen = pickGeneration.incrementAndGet()

        if (isDiagPick) {
            val targets = buildDiagnosticRayTargets(activePose, fov)
            pickExecutor.execute {
                if (isDestroyed() || pickGeneration.get() != gen) return@execute
                val ray = WorldPicker.screenToRay(
                    normX = eyeMap.normX,
                    normY = eyeMap.normY,
                    eye = activePose.eye,
                    lookAt = activePose.center,
                    upHint = activePose.up,
                    fovYDegrees = fov,
                    aspect = eyeMap.aspect,
                )
                val hydrated = targets.map { (entity, simObj, distMeters) ->
                    val faces = if (simObj != null) pickingSupport.cpuFacesForPick(simObj, distMeters) else null
                    entity.copy(faces = faces)
                }
                val hits = SceneDiagnosticsAnalyzer.intersectDiagnosticEntities(ray, hydrated)
                if (!isDestroyed() && pickGeneration.get() == gen) {
                    postToMainThread {
                        if (!isDestroyed()) onDiagnosticPickProvider()?.invoke(hits)
                    }
                }
            }
            return true
        }

        val ignoreId = ownLocalIdProvider()
        pickExecutor.execute {
            if (isDestroyed() || pickGeneration.get() != gen) return@execute
            val ray = WorldPicker.screenToRay(
                normX = eyeMap.normX,
                normY = eyeMap.normY,
                eye = activePose.eye,
                lookAt = activePose.center,
                upHint = activePose.up,
                fovYDegrees = fov,
                aspect = eyeMap.aspect,
            )
            val blacklist = assetBlacklistProvider()
            val hit = WorldPicker.pick(
                ray = ray,
                scene = scene,
                ignoreLocalId = ignoreId,
                geometryProvider = pickingSupport::cpuFacesForPick,
                transformProvider = pickingSupport::pickTransformForObject,
                isRiggedProvider = pickingSupport::isRiggedMeshObject,
                derenderedIds = blacklist.objectAndAvatarIds,
                selfAvatarId = selfAvatarIdProvider(),
            )
            if (hit != null && !isDestroyed() && pickGeneration.get() == gen) {
                val anchoredHit = hit.copy(screenX = tapX, screenY = tapY)
                postToMainThread {
                    if (!isDestroyed()) onWorldPickProvider()?.invoke(anchoredHit)
                }
            }
        }
        return true
    }

    /** Cast a picking ray from screen pixel coordinates ([xPx], [yPx]) against the live scene. */
    fun pickAtScreen(
        xPx: Float,
        yPx: Float,
        widthPx: Int,
        heightPx: Int,
    ): PickHit? {
        if (widthPx <= 0 || heightPx <= 0) return null
        val stereoEyes = resolveStereoEyes(widthPx)
        val eyeMap = cameraRig.resolveEyeViewport(
            xPx = xPx,
            yPx = yPx,
            viewWidth = widthPx,
            viewHeight = heightPx,
            stereoEnabled = isStereoPreviewEnabled(),
            monoPose = lastCameraPoseProvider(),
            stereoEyes = stereoEyes,
        )
        val ray = WorldPicker.screenToRay(
            normX = eyeMap.normX,
            normY = eyeMap.normY,
            eye = eyeMap.pose.eye,
            lookAt = eyeMap.pose.center,
            upHint = eyeMap.pose.up,
            fovYDegrees = fovDegreesProvider(),
            aspect = eyeMap.aspect,
        )
        val blacklist = assetBlacklistProvider()
        return WorldPicker.pick(
            ray = ray,
            scene = scene,
            ignoreLocalId = ownLocalIdProvider(),
            geometryProvider = pickingSupport::cpuFacesForPick,
            transformProvider = pickingSupport::pickTransformForObject,
            isRiggedProvider = pickingSupport::isRiggedMeshObject,
            derenderedIds = blacklist.objectAndAvatarIds,
            selfAvatarId = selfAvatarIdProvider(),
        )?.copy(screenX = xPx, screenY = yPx)
    }

    /** Cast a picking ray straight through the center reticle (Mouselook / Gamepad interact). */
    fun pickCenter(
        viewportWidth: Int,
        viewportHeight: Int,
        aspect: Float,
    ): PickHit? {
        val stereoEyes = resolveStereoEyes(viewportWidth)
        val pose = stereoEyes?.first ?: lastCameraPoseProvider()
        val pickAspect = if (stereoEyes != null && viewportWidth >= 2) {
            (viewportWidth / 2).toFloat() / viewportHeight.coerceAtLeast(1).toFloat()
        } else {
            aspect
        }.coerceAtLeast(0.2f)
        val ray = WorldPicker.centerRay(pose.eye, pose.center, fovDegreesProvider(), pickAspect)
        val blacklist = assetBlacklistProvider()
        return WorldPicker.pick(
            ray = ray,
            scene = scene,
            ignoreLocalId = ownLocalIdProvider(),
            geometryProvider = pickingSupport::cpuFacesForPick,
            transformProvider = pickingSupport::pickTransformForObject,
            isRiggedProvider = pickingSupport::isRiggedMeshObject,
            derenderedIds = blacklist.objectAndAvatarIds,
            selfAvatarId = selfAvatarIdProvider(),
        )
    }

    /** Cast a diagnostic ray through the active reticle center and deliver hits to `onDiagnosticPick`. */
    fun pickDiagnosticCenter(surface: View?): Boolean {
        val sv = surface ?: return false
        return pickDiagnosticCenter(
            hostView = sv,
            viewWidth = sv.width,
            viewHeight = sv.height,
            postToMainThread = { action -> sv.post(action) },
        )
    }

    fun pickDiagnosticCenter(
        hostView: View?,
        viewWidth: Int,
        viewHeight: Int,
        postToMainThread: (() -> Unit) -> Unit,
    ): Boolean {
        if (viewWidth <= 0 || viewHeight <= 0) return false
        val centerX = if (isStereoPreviewEnabled() && viewWidth >= 2) viewWidth * 0.25f else viewWidth * 0.5f
        val centerY = viewHeight * 0.5f
        val wasDiag = isDiagnosticPickMode()
        setDiagnosticPickMode(true)
        return try {
            dispatchViewportTap(hostView, centerX, centerY, viewWidth, viewHeight, postToMainThread)
        } finally {
            setDiagnosticPickMode(wasDiag)
        }
    }

    /** Invalidate any in-flight pick generation and immediately shut down the pick executor. */
    fun shutdown() {
        pickGeneration.incrementAndGet()
        (pickExecutor as? ExecutorService)?.shutdownNow()
    }

    private fun resolveStereoEyes(viewWidth: Int): Pair<CameraPose, CameraPose>? = if (isStereoPreviewEnabled() && viewWidth >= 2) {
        lastStereoEyesProvider() ?: cameraRig.resolveStereoEyes(
            targetProvider(),
            headTrackingPaused = isStereoHeadTrackingPaused(),
        )
    } else {
        null
    }
}
