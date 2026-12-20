package app.linkpoint.viewer.world.shared

import android.view.View
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.diagnostics.DiagnosticPickHit
import app.linkpoint.core.diagnostics.SceneDiagnosticsAnalyzer
import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldPicker
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.viewer.world.ViewportHoverTarget
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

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
    private val onWorldSecondaryPickProvider: () -> ((PickHit) -> Unit)? = { null },
    private val onDiagnosticPickProvider: () -> ((List<DiagnosticPickHit>) -> Unit)?,
    private val pickExecutor: Executor,
    private val heightmapProvider: () -> Heightmap? = { null },
    private val onWorldDoubleTapProvider: () -> ((Vec3) -> Unit)? = { null },
    private val onEmptyWorldTap: () -> Unit = {},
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
        onWorldSecondaryPickProvider: () -> ((PickHit) -> Unit)? = { null },
        onDiagnosticPickProvider: () -> ((List<DiagnosticPickHit>) -> Unit)?,
        onWorldDoubleTapProvider: () -> ((Vec3) -> Unit)? = { null },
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
        onWorldSecondaryPickProvider = onWorldSecondaryPickProvider,
        onDiagnosticPickProvider = onDiagnosticPickProvider,
        pickExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, threadName).apply { isDaemon = true }
        },
        heightmapProvider = { session.heightmap },
        onWorldDoubleTapProvider = onWorldDoubleTapProvider,
        onEmptyWorldTap = session::clearObjectMediaFocus,
    )

    private val pickGeneration = AtomicLong(0L)
    private val hoverGeneration = AtomicLong(0L)
    private val focusGeneration = AtomicLong(0L)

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
                riggedHalfExtentsProvider = pickingSupport::riggedHalfExtentsForObject,
                derenderedIds = blacklist.objectAndAvatarIds,
                selfAvatarId = selfAvatarIdProvider(),
            )
            if (!isDestroyed() && pickGeneration.get() == gen) {
                if (hit != null) {
                    val anchoredHit = hit.copy(screenX = tapX, screenY = tapY)
                    postToMainThread {
                        if (!isDestroyed()) onWorldPickProvider()?.invoke(anchoredHit)
                    }
                } else {
                    postToMainThread {
                        if (!isDestroyed()) onEmptyWorldTap()
                    }
                }
            }
        }
        return true
    }

    /**
     * Cast a picking ray at ([xPx], [yPx]) on the background pick executor and deliver the hit to
     * [onHit] on the main thread without triggering HUD touches or quick-touch actions.
     */
    fun dispatchStylusContextPick(
        hostView: View,
        xPx: Float,
        yPx: Float,
        onHit: (PickHit) -> Unit,
    ): Boolean = dispatchStylusContextPick(
        xPx = xPx,
        yPx = yPx,
        viewWidth = hostView.width,
        viewHeight = hostView.height,
        postToMainThread = { action -> hostView.post(action) },
        onHit = onHit,
    )

    fun dispatchStylusContextPick(
        xPx: Float,
        yPx: Float,
        viewWidth: Int,
        viewHeight: Int,
        postToMainThread: (() -> Unit) -> Unit,
        onHit: (PickHit) -> Unit,
    ): Boolean {
        if (viewWidth <= 0 || viewHeight <= 0) return false
        val gen = pickGeneration.incrementAndGet()
        pickExecutor.execute {
            if (isDestroyed() || pickGeneration.get() != gen) return@execute
            val hit = pickAtScreen(xPx, yPx, viewWidth, viewHeight) ?: return@execute
            if (!isDestroyed() && pickGeneration.get() == gen) {
                postToMainThread {
                    if (!isDestroyed()) onHit(hit)
                }
            }
        }
        return true
    }

    /**
     * Resolve a 3D viewport double-tap against both non-avatar world objects and the region
     * [Heightmap], selecting the closest surface hit and delivering its world coordinates to
     * [onWorldDoubleTapProvider] on the main thread.
     */
    fun dispatchViewportDoubleTap(
        hostView: View,
        tapX: Float,
        tapY: Float,
    ): Boolean = dispatchViewportDoubleTap(
        hostView = hostView,
        tapX = tapX,
        tapY = tapY,
        viewWidth = hostView.width,
        viewHeight = hostView.height,
        postToMainThread = { action -> hostView.post(action) },
    )

    fun dispatchViewportDoubleTap(
        hostView: View?,
        tapX: Float,
        tapY: Float,
        viewWidth: Int,
        viewHeight: Int,
        postToMainThread: (() -> Unit) -> Unit,
    ): Boolean {
        if (viewWidth <= 0 || viewHeight <= 0) return false
        if (isDiagnosticPickMode() || hudControls.isHudEditActive()) return false
        if (hudControls.hitsVisibleHud(tapX, tapY, viewWidth, viewHeight)) return false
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
            val objectHit = WorldPicker.pick(
                ray = ray,
                scene = scene,
                ignoreLocalId = ignoreId,
                geometryProvider = pickingSupport::cpuFacesForPick,
                transformProvider = pickingSupport::pickTransformForObject,
                isRiggedProvider = pickingSupport::isRiggedMeshObject,
                riggedHalfExtentsProvider = pickingSupport::riggedHalfExtentsForObject,
                derenderedIds = blacklist.objectAndAvatarIds,
                selfAvatarId = selfAvatarIdProvider(),
                ignoreAvatars = true,
            )
            val terrainHit = heightmapProvider()?.raycast(ray)
            val resolvedPoint = when {
                objectHit != null && terrainHit != null -> {
                    if (objectHit.distance <= terrainHit.distance) objectHit.worldPoint else terrainHit.worldPoint
                }

                objectHit != null -> objectHit.worldPoint

                terrainHit != null -> terrainHit.worldPoint

                else -> null
            }
            if (resolvedPoint != null && !isDestroyed() && pickGeneration.get() == gen) {
                postToMainThread {
                    if (!isDestroyed()) onWorldDoubleTapProvider()?.invoke(resolvedPoint)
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
            riggedHalfExtentsProvider = pickingSupport::riggedHalfExtentsForObject,
            derenderedIds = blacklist.objectAndAvatarIds,
            selfAvatarId = selfAvatarIdProvider(),
        )?.copy(screenX = xPx, screenY = yPx)
    }

    /** Cast a picking ray from screen pixel coordinates ([xPx], [yPx]) against the region heightmap. */
    fun pickTerrainAtScreen(
        xPx: Float,
        yPx: Float,
        widthPx: Int,
        heightPx: Int,
    ): Vec3? {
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
        return heightmapProvider()?.raycast(ray)?.worldPoint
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
            riggedHalfExtentsProvider = pickingSupport::riggedHalfExtentsForObject,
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

    /**
     * Dispatch a desktop right-click (`BUTTON_SECONDARY`) pick anchored at ([tapX], [tapY]),
     * checking worn HUD prims first and falling back to 3D world raycasting so `WorldRadialPieMenu`
     * opens directly at the pointer coordinates.
     */
    fun dispatchSecondaryPick(
        hostView: View,
        tapX: Float,
        tapY: Float,
    ): Boolean = dispatchSecondaryPick(
        tapX = tapX,
        tapY = tapY,
        viewWidth = hostView.width,
        viewHeight = hostView.height,
        postToMainThread = { action -> hostView.post(action) },
    )

    fun dispatchSecondaryPick(
        tapX: Float,
        tapY: Float,
        viewWidth: Int,
        viewHeight: Int,
        postToMainThread: (() -> Unit) -> Unit,
    ): Boolean {
        if (viewWidth <= 0 || viewHeight <= 0 || isDestroyed()) return false
        val hudHit = hudControls.pickVisibleHudAt(tapX, tapY, viewWidth, viewHeight)
        if (hudHit != null) {
            val hudObj = scene.get(hudHit.pick.localId) ?: scene.get(hudHit.hudRootId)
            if (hudObj != null) {
                val anchoredHit = PickHit(
                    obj = hudObj,
                    distance = 0f,
                    worldPoint = hudHit.position,
                    localPoint = Vec3.ZERO,
                    faceIndex = hudHit.pick.faceIndex,
                    uv = hudHit.pick.uv,
                    isAvatar = false,
                    fullId = hudObj.fullId,
                    st = hudHit.pick.st,
                    normal = hudHit.pick.normal,
                    binormal = hudHit.pick.binormal,
                    screenX = tapX,
                    screenY = tapY,
                )
                postToMainThread {
                    if (!isDestroyed()) {
                        (onWorldSecondaryPickProvider() ?: onWorldPickProvider())?.invoke(anchoredHit)
                    }
                }
                return true
            }
        }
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
                riggedHalfExtentsProvider = pickingSupport::riggedHalfExtentsForObject,
                derenderedIds = blacklist.objectAndAvatarIds,
                selfAvatarId = selfAvatarIdProvider(),
            )
            if (hit != null && !isDestroyed() && pickGeneration.get() == gen) {
                val anchoredHit = hit.copy(screenX = tapX, screenY = tapY)
                postToMainThread {
                    if (!isDestroyed()) {
                        (onWorldSecondaryPickProvider() ?: onWorldPickProvider())?.invoke(anchoredHit)
                    }
                }
            }
        }
        return true
    }

    /**
     * Begin desktop `Alt + BUTTON_PRIMARY` focus-orbit by entering [CameraMode.FOCUS] immediately
     * and asynchronously anchoring the focus target onto the picked 3D world point if hit.
     */
    fun dispatchAltFocusPick(
        hostView: View,
        tapX: Float,
        tapY: Float,
    ): Boolean = dispatchAltFocusPick(
        tapX = tapX,
        tapY = tapY,
        viewWidth = hostView.width,
        viewHeight = hostView.height,
        postToMainThread = { action -> hostView.post(action) },
    )

    fun dispatchAltFocusPick(
        tapX: Float,
        tapY: Float,
        viewWidth: Int,
        viewHeight: Int,
        postToMainThread: (() -> Unit) -> Unit,
    ): Boolean {
        if (cameraRig.isMouselookForced()) return false
        cameraRig.enterCameraOnlyOrbit()
        if (viewWidth <= 0 || viewHeight <= 0 || isDestroyed()) return true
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
        val gen = focusGeneration.incrementAndGet()
        val ignoreId = ownLocalIdProvider()
        pickExecutor.execute {
            if (isDestroyed() || focusGeneration.get() != gen) return@execute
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
                riggedHalfExtentsProvider = pickingSupport::riggedHalfExtentsForObject,
                derenderedIds = blacklist.objectAndAvatarIds,
                selfAvatarId = selfAvatarIdProvider(),
            ) ?: return@execute
            if (!isDestroyed() && focusGeneration.get() == gen) {
                val dx = hit.worldPoint.x - activePose.eye.x
                val dy = hit.worldPoint.y - activePose.eye.y
                val dz = hit.worldPoint.z - activePose.eye.z
                val focusDist = sqrt(dx * dx + dy * dy + dz * dz).coerceIn(1.2f, 48f)
                val target = CameraFocusTarget(
                    fallbackPosition = hit.worldPoint,
                    localId = hit.obj.localId,
                    fullId = hit.fullId ?: hit.obj.fullId,
                )
                postToMainThread {
                    if (!isDestroyed() && focusGeneration.get() == gen) {
                        cameraRig.focusOn(target, focusDistance = focusDist)
                    }
                }
            }
        }
        return true
    }

    /**
     * Dispatch a throttled non-TalkBack `SOURCE_MOUSE` hover pick, checking worn HUD prims first
     * and falling back to 3D world picking on [pickExecutor]. Uses its own generation counter so
     * hover queries never cancel user click picks.
     */
    fun dispatchViewportHover(
        hoverX: Float,
        hoverY: Float,
        viewWidth: Int,
        viewHeight: Int,
        resolveHudLabel: (localId: Long, hudRootId: Long) -> String,
        resolveWorldLabel: (PickHit) -> String,
        postToMainThread: (() -> Unit) -> Unit,
        onHoverTarget: (ViewportHoverTarget?) -> Unit,
    ) {
        if (viewWidth <= 0 || viewHeight <= 0 || isDestroyed()) {
            onHoverTarget(null)
            return
        }
        val gen = hoverGeneration.incrementAndGet()
        if (!hudControls.hudEditLayoutMode) {
            val hudHit = hudControls.pickVisibleHudAt(hoverX, hoverY, viewWidth, viewHeight)
            if (hudHit != null) {
                val label = resolveHudLabel(hudHit.pick.localId, hudHit.hudRootId)
                onHoverTarget(
                    ViewportHoverTarget(
                        label = label,
                        screenX = hoverX,
                        screenY = hoverY,
                        isInteractive = true,
                        isHudPrim = true,
                        localId = hudHit.pick.localId,
                    ),
                )
                return
            }
        }
        val pose = lastCameraPoseProvider()
        val fov = fovDegreesProvider()
        val stereoEyes = resolveStereoEyes(viewWidth)
        val eyeMap = cameraRig.resolveEyeViewport(
            xPx = hoverX,
            yPx = hoverY,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            stereoEnabled = isStereoPreviewEnabled(),
            monoPose = pose,
            stereoEyes = stereoEyes,
        )
        val activePose = eyeMap.pose
        val ignoreId = ownLocalIdProvider()
        pickExecutor.execute {
            if (isDestroyed() || hoverGeneration.get() != gen) return@execute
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
                riggedHalfExtentsProvider = pickingSupport::riggedHalfExtentsForObject,
                derenderedIds = blacklist.objectAndAvatarIds,
                selfAvatarId = selfAvatarIdProvider(),
            )
            if (!isDestroyed() && hoverGeneration.get() == gen) {
                val target = hit?.let {
                    ViewportHoverTarget(
                        label = resolveWorldLabel(it),
                        screenX = hoverX,
                        screenY = hoverY,
                        isInteractive = true,
                        isHudPrim = false,
                        localId = it.obj.localId,
                    )
                }
                postToMainThread {
                    if (!isDestroyed() && hoverGeneration.get() == gen) {
                        onHoverTarget(target)
                    }
                }
            }
        }
    }

    /** Cancel any in-flight hover raycast so stale results cannot re-populate a cleared tooltip. */
    fun clearHover() {
        hoverGeneration.incrementAndGet()
    }

    /** Invalidate any in-flight pick generation and immediately shut down the pick executor. */
    fun shutdown() {
        pickGeneration.incrementAndGet()
        hoverGeneration.incrementAndGet()
        focusGeneration.incrementAndGet()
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
