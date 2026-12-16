package app.linkpoint.viewer.world.shared

import android.view.View
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaImplState
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ui.SharedMediaLogic
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import app.linkpoint.viewer.ui.runConnectedSessionAction
import app.linkpoint.viewer.world.HudLayoutTransform
import app.linkpoint.viewer.world.HudOption
import app.linkpoint.viewer.world.HudPickHit
import app.linkpoint.viewer.world.MultiHudState
import app.linkpoint.viewer.world.VirtualWorldNode
import app.linkpoint.viewer.world.WorldSurfaceView
import java.util.UUID

/**
 * Shared HUD control, layout, tap-dispatch, focused-prim activation, and touch-grab coordinator
 * used by both Filament (`WorldRenderer`) and OpenGL ES (`GlesWorldRenderer`).
 */
class SharedHudControlCoordinator(
    val multiHudState: MultiHudState,
    private val wornHudTracker: SharedWornHudTracker,
    private val isDestroyed: () -> Boolean,
    private val isStereoPreviewEnabled: () -> Boolean,
    private val isDiagnosticPickMode: () -> Boolean,
    private val surfaceProvider: () -> WorldSurfaceView?,
    private val invalidateVirtualNodes: () -> Unit,
    private val performHaptic: (View?, HapticEffect) -> Unit,
    private val focusedHudNodeProvider: () -> VirtualWorldNode?,
    private val surfaceSizeProvider: () -> Pair<Int, Int>,
    private val pickAt: (x: Float, y: Float, viewWidth: Int, viewHeight: Int) -> HudPickHit?,
    private val pickHud: (hudRootId: Long, x: Float, y: Float, viewWidth: Int, viewHeight: Int) -> HudPickHit?,
    private val onTap: (x: Float, y: Float, viewWidth: Int, viewHeight: Int) -> Boolean,
    private val activateVirtualPrim: (localId: Long, centerX: Float, centerY: Float, viewWidth: Int, viewHeight: Int) -> Boolean,
    private val beginTouchObject: (localId: Long, faceIndex: Int, position: Vec3, uv: Vec3, st: Vec3, normal: Vec3, binormal: Vec3) -> Boolean,
    private val updateTouchObject: (localId: Long, faceIndex: Int, position: Vec3, uv: Vec3, st: Vec3, normal: Vec3, binormal: Vec3) -> Unit,
    private val endTouchObject: (localId: Long, faceIndex: Int, position: Vec3, uv: Vec3, st: Vec3, normal: Vec3, binormal: Vec3) -> Unit,
    private val sceneObjectProvider: (Long) -> SimObject? = { null },
    private val linksetRootProvider: (SimObject) -> SimObject? = { null },
    private val mediaImplProvider: (UUID, Int) -> MediaImplState? = { _, _ -> null },
    private val onHudMediaPickProvider: () -> ((PickHit) -> Unit)? = { null },
    private val onHudClickActionProvider: () -> ((PickHit, Int) -> Unit)? = { null },
) {
    constructor(
        session: ViewerSession,
        multiHudState: MultiHudState,
        isDestroyed: () -> Boolean,
        isStereoPreviewEnabled: () -> Boolean,
        isDiagnosticPickMode: () -> Boolean,
        isHapticsEnabled: () -> Boolean,
        surfaceProvider: () -> WorldSurfaceView?,
        pickAt: (x: Float, y: Float, viewWidth: Int, viewHeight: Int) -> HudPickHit?,
        pickHud: (hudRootId: Long, x: Float, y: Float, viewWidth: Int, viewHeight: Int) -> HudPickHit?,
        onTap: (x: Float, y: Float, viewWidth: Int, viewHeight: Int) -> Boolean,
        activateVirtualPrim: (localId: Long, centerX: Float, centerY: Float, viewWidth: Int, viewHeight: Int) -> Boolean,
        onHudMediaPickProvider: () -> ((PickHit) -> Unit)? = { null },
        onHudClickActionProvider: () -> ((PickHit, Int) -> Unit)? = { null },
    ) : this(
        multiHudState = multiHudState,
        wornHudTracker = SharedWornHudTracker(session.scene, session::knownName),
        isDestroyed = isDestroyed,
        isStereoPreviewEnabled = isStereoPreviewEnabled,
        isDiagnosticPickMode = isDiagnosticPickMode,
        surfaceProvider = surfaceProvider,
        invalidateVirtualNodes = { surfaceProvider()?.invalidateVirtualNodes() },
        performHaptic = { view, effect -> LinkpointHaptics.perform(view, effect, isHapticsEnabled()) },
        focusedHudNodeProvider = { surfaceProvider()?.focusedVirtualNode()?.takeIf { it.isHudPrim } },
        surfaceSizeProvider = {
            val sv = surfaceProvider()
            if (sv == null) 0 to 0 else sv.width to sv.height
        },
        pickAt = pickAt,
        pickHud = pickHud,
        onTap = onTap,
        activateVirtualPrim = activateVirtualPrim,
        beginTouchObject = { localId, faceIndex, position, uv, st, normal, binormal ->
            var started = false
            val _ = runConnectedSessionAction(session) {
                started = session.beginTouchObject(localId, faceIndex, position, uv, st, normal, binormal)
            }
            started
        },
        updateTouchObject = { localId, faceIndex, position, uv, st, normal, binormal ->
            val _ = runConnectedSessionAction(session) {
                val _ = session.updateTouchObject(localId, faceIndex, position, uv, st, normal, binormal)
            }
        },
        endTouchObject = { localId, faceIndex, position, uv, st, normal, binormal ->
            val _ = session.endTouchObject(localId, faceIndex, position, uv, st, normal, binormal)
        },
        sceneObjectProvider = { localId -> session.scene.get(localId) },
        linksetRootProvider = session.scene::linksetRoot,
        mediaImplProvider = { fullId, faceIndex -> session.mediaImplFor(fullId, faceIndex) },
        onHudMediaPickProvider = onHudMediaPickProvider,
        onHudClickActionProvider = onHudClickActionProvider,
    )

    @Volatile
    var wornHuds: List<HudOption> = emptyList()
        private set

    @Volatile
    var hudEditLayoutMode: Boolean = false

    @Volatile
    var activeHudGrab: HudPickHit? = null
        private set

    val visibleHudIds: List<Long> get() = multiHudState.visibleHudIds
    val hudStateRevision: Long get() = multiHudState.stateRevision
    val displayedHudId: Long? get() = multiHudState.displayedHudId
    val hudScaleFactor: Float get() = multiHudState.activeTransform().scaleFactor
    val hudOffsetX: Float get() = multiHudState.activeTransform().offsetX
    val hudOffsetY: Float get() = multiHudState.activeTransform().offsetY

    fun hudTransformFor(id: Long): HudLayoutTransform = multiHudState.transformFor(id)
    fun hudLayoutSnapshots(): Map<Long, HudLayoutTransform> = multiHudState.layoutSnapshots()

    fun selectHud(id: Long?) {
        multiHudState.selectHud(id)
        if (displayedHudId == null) {
            hudEditLayoutMode = false
            cancelActiveHudGrab()
        }
        invalidateVirtualNodes()
    }

    fun setHudVisible(id: Long, visible: Boolean) {
        if (multiHudState.setVisible(id, visible)) {
            if (!visible && activeHudGrab?.hudRootId == id) cancelActiveHudGrab()
            if (visibleHudIds.isEmpty()) hudEditLayoutMode = false
            invalidateVirtualNodes()
        }
    }

    fun toggleHudVisibility(id: Long) {
        val wasVisible = id in visibleHudIds
        setHudVisible(id, !wasVisible)
    }

    fun showAllHuds() {
        if (multiHudState.showAll(wornHuds.map { it.localId })) {
            invalidateVirtualNodes()
        }
    }

    fun hideAllHuds() {
        if (multiHudState.hideAll()) {
            hudEditLayoutMode = false
            cancelActiveHudGrab()
            invalidateVirtualNodes()
        }
    }

    fun suppressAllHudsTemporarily(): MultiHudState.HudVisibilitySnapshot {
        val snapshot = multiHudState.suppressAllTemporarily()
        if (snapshot.visibleIds.isNotEmpty() || snapshot.activeEditHudId != null) {
            hudEditLayoutMode = false
            cancelActiveHudGrab()
            invalidateVirtualNodes()
        }
        return snapshot
    }

    fun restoreTemporaryHudSuppression(snapshot: MultiHudState.HudVisibilitySnapshot) {
        if (multiHudState.restoreTemporarySuppression(snapshot)) {
            invalidateVirtualNodes()
        }
    }

    fun startEditingHud(id: Long) {
        cancelActiveHudGrab()
        multiHudState.focusForEdit(id)
        hudEditLayoutMode = true
        invalidateVirtualNodes()
    }

    fun adjustHudScale(delta: Float) {
        val res = multiHudState.adjustScale(delta)
        if (res != null && res.second) {
            performHaptic(surfaceProvider(), HapticEffect.SLIDER_STEP)
        }
        invalidateVirtualNodes()
    }

    fun nudgeHudOffset(deltaX: Float, deltaY: Float) {
        multiHudState.nudgeOffset(deltaX, deltaY)
        invalidateVirtualNodes()
    }

    fun resetHudLayout() {
        multiHudState.resetActiveLayout()
        performHaptic(surfaceProvider(), HapticEffect.CONFIRM)
        invalidateVirtualNodes()
    }

    fun setGlobalHudLayout(
        globalScale: Float,
        paddingH: Float,
        paddingTop: Float,
        paddingBottom: Float,
    ) {
        if (multiHudState.setGlobalLayout(globalScale, paddingH, paddingTop, paddingBottom)) {
            invalidateVirtualNodes()
        }
    }

    fun restoreHudLayout(
        displayedHudId: Long?,
        scaleFactor: Float,
        offsetX: Float,
        offsetY: Float,
        visibleHudIds: List<Long> = listOfNotNull(displayedHudId),
        layouts: Map<Long, HudLayoutTransform> = emptyMap(),
        knownWornHudIds: List<Long> = emptyList(),
    ) {
        multiHudState.restore(
            displayedHudId = displayedHudId,
            scaleFactor = scaleFactor,
            offsetX = offsetX,
            offsetY = offsetY,
            visibleIds = visibleHudIds,
            savedLayouts = layouts,
            knownWornIds = knownWornHudIds,
        )
        if (this.displayedHudId == null) hudEditLayoutMode = false
        invalidateVirtualNodes()
    }

    fun cancelActiveHudGrab() {
        val grab = activeHudGrab ?: return
        activeHudGrab = null
        endTouchObject(
            grab.pick.localId,
            grab.pick.faceIndex,
            grab.position,
            grab.pick.uv,
            grab.pick.st,
            grab.pick.normal,
            grab.pick.binormal,
        )
    }

    fun updateWornHuds(ownLocalId: Long?) {
        wornHudTracker.updateMultiHud(
            ownLocalId = ownLocalId,
            multiHudState = multiHudState,
            onWornHudsChanged = { wornHuds = it },
            onVisibilityChanged = ::handleWornHudVisibilityChanged,
        )
    }

    fun handleWornHudVisibilityChanged() {
        val activeGrab = activeHudGrab
        if (activeGrab != null && activeGrab.hudRootId !in visibleHudIds) {
            cancelActiveHudGrab()
        }
        if (visibleHudIds.isEmpty()) hudEditLayoutMode = false
        invalidateVirtualNodes()
    }

    /** Activate the currently accessibility-focused HUD prim or a HUD prim under the viewport center. */
    fun activateFocusedHudPrim(): Boolean {
        if (isDestroyed() || isStereoPreviewEnabled()) return false
        if (visibleHudIds.isEmpty()) return false
        val (w, h) = surfaceSizeProvider()
        if (w <= 0 || h <= 0) return false
        val focused = focusedHudNodeProvider()
        if (focused != null) {
            val handled = activateVirtualPrim(focused.localId, focused.centerXPx, focused.centerYPx, w, h)
            if (handled) performHaptic(surfaceProvider(), HapticEffect.HUD_TAP)
            return handled
        }
        if (!hudEditLayoutMode && onTap(w * 0.5f, h * 0.5f, w, h)) {
            performHaptic(surfaceProvider(), HapticEffect.HUD_TAP)
            return true
        }
        return false
    }

    /** Hit-test visible worn HUDs at screen coordinates ([x], [y]), or return null when none hit. */
    fun pickVisibleHudAt(
        x: Float,
        y: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): HudPickHit? {
        if (isDestroyed() || isStereoPreviewEnabled() || visibleHudIds.isEmpty() || viewWidth <= 0 || viewHeight <= 0) {
            return null
        }
        return pickAt(x, y, viewWidth, viewHeight)
    }

    /**
     * Attempt to handle a viewport tap on visible HUDs.
     *
     * Returns:
     * - `true` if a HUD prim consumed the tap,
     * - `false` if Adjust HUD mode suppressed the tap,
     * - `null` if no HUD consumed the tap and the caller should fall through to 3D world picking.
     */
    fun dispatchHudTap(
        hostView: View?,
        tapX: Float,
        tapY: Float,
        viewWidth: Int,
        viewHeight: Int,
        isDiagnosticPick: Boolean,
    ): Boolean? {
        if (!isDiagnosticPick && !isStereoPreviewEnabled() && visibleHudIds.isNotEmpty()) {
            if (hudEditLayoutMode) return false
            if (onTap(tapX, tapY, viewWidth, viewHeight)) {
                performHaptic(hostView, HapticEffect.HUD_TAP)
                return true
            }
        }
        return null
    }

    fun dispatchHudTap(
        hostView: View,
        tapX: Float,
        tapY: Float,
        isDiagnosticPick: Boolean,
    ): Boolean? = dispatchHudTap(hostView, tapX, tapY, hostView.width, hostView.height, isDiagnosticPick)

    // ---- ViewportTouchController HUD callbacks -------------------------------------------------

    fun hitsVisibleHud(x: Float, y: Float, viewWidth: Int, viewHeight: Int): Boolean {
        if (isStereoPreviewEnabled() || visibleHudIds.isEmpty() || viewWidth <= 0 || viewHeight <= 0) {
            return false
        }
        return pickAt(x, y, viewWidth, viewHeight) != null
    }

    fun isHudEditActive(): Boolean = displayedHudId != null && hudEditLayoutMode

    fun onHudPinch(ratio: Float) {
        multiHudState.multiplyScale(ratio)
    }

    fun onHudPan(panDx: Float, panDy: Float, viewHeight: Int) {
        val unit = viewHeight.coerceAtLeast(1) / 2f
        multiHudState.nudgeOffset(-panDx / unit, -panDy / unit)
    }

    fun onHudGrabDown(view: View, x: Float, y: Float): Boolean = onHudGrabDown(view, view.width, view.height, x, y)

    fun onHudGrabDown(view: View?, viewWidth: Int, viewHeight: Int, x: Float, y: Float): Boolean {
        val hudEditActive = isHudEditActive()
        if (!hudEditActive && !isDiagnosticPickMode() && !isStereoPreviewEnabled() && visibleHudIds.isNotEmpty() && viewWidth > 0 && viewHeight > 0) {
            val hit = pickAt(x, y, viewWidth, viewHeight)
            if (hit != null) {
                val liveObj = sceneObjectProvider(hit.pick.localId)
                if (liveObj != null) {
                    val onMediaPick = onHudMediaPickProvider()
                    if (onMediaPick != null) {
                        val mediaImpl = liveObj.fullId?.let { mediaImplProvider(it, hit.pick.faceIndex) }
                        val resolved = SharedMediaLogic.shouldOpenSharedMediaOnFirstClick(
                            obj = liveObj,
                            pickedFaceIndex = hit.pick.faceIndex,
                            mediaImpl = mediaImpl,
                            settingAllows = true,
                        )
                        if (resolved != null) {
                            cancelActiveHudGrab()
                            performHaptic(view, HapticEffect.HUD_TAP)
                            onMediaPick(
                                buildHudMediaPickHit(
                                    obj = liveObj,
                                    faceIndex = resolved.faceIndex,
                                    position = hit.position,
                                    localPos = hit.pick.position,
                                    uv = hit.pick.uv,
                                    st = hit.pick.st,
                                    normal = hit.pick.normal,
                                    binormal = hit.pick.binormal,
                                ),
                            )
                            return true
                        }
                    }
                    val fallbackRoot = if (hit.hudRootId != liveObj.localId) {
                        sceneObjectProvider(hit.hudRootId)
                    } else {
                        null
                    }
                    val effectiveAction = resolveEffectiveHudClickAction(
                        obj = liveObj,
                        linksetRootProvider = linksetRootProvider,
                        fallbackRoot = fallbackRoot,
                    )
                    when (classifyHudClickAction(effectiveAction)) {
                        HudClickActionDisposition.SUPPRESS -> {
                            cancelActiveHudGrab()
                            return false
                        }

                        HudClickActionDisposition.ROUTE_CALLBACK -> {
                            cancelActiveHudGrab()
                            val onClickAction = onHudClickActionProvider() ?: return false
                            performHaptic(view, HapticEffect.HUD_TAP)
                            onClickAction(
                                buildHudMediaPickHit(
                                    obj = liveObj,
                                    faceIndex = hit.pick.faceIndex,
                                    position = hit.position,
                                    localPos = hit.pick.position,
                                    uv = hit.pick.uv,
                                    st = hit.pick.st,
                                    normal = hit.pick.normal,
                                    binormal = hit.pick.binormal,
                                ),
                                effectiveAction,
                            )
                            return true
                        }

                        HudClickActionDisposition.TOUCH -> Unit
                    }
                }
            }
            val started = if (hit != null) {
                try {
                    beginTouchObject(
                        hit.pick.localId,
                        hit.pick.faceIndex,
                        hit.position,
                        hit.pick.uv,
                        hit.pick.st,
                        hit.pick.normal,
                        hit.pick.binormal,
                    )
                } catch (_: IllegalStateException) {
                    false
                }
            } else {
                false
            }
            if (hit != null && started) {
                activeHudGrab = hit
                performHaptic(view, HapticEffect.HUD_TAP)
                return true
            } else {
                activeHudGrab = null
                return false
            }
        } else {
            cancelActiveHudGrab()
            return false
        }
    }

    fun onHudGrabMove(view: View, x: Float, y: Float) {
        onHudGrabMove(view.width, view.height, x, y)
    }

    fun onHudGrabMove(viewWidth: Int, viewHeight: Int, x: Float, y: Float) {
        val grab = activeHudGrab ?: return
        val repick = if (viewWidth > 0 && viewHeight > 0) {
            pickHud(grab.hudRootId, x, y, viewWidth, viewHeight)
                ?.takeIf { it.pick.localId == grab.pick.localId }
        } else {
            null
        }
        val nextPos = repick?.position ?: run {
            val transform = hudTransformFor(grab.hudRootId)
            HudLayout.touchPosition(
                point = grab.point,
                touchX = x,
                touchY = y,
                viewportWidth = viewWidth.coerceAtLeast(1).toFloat(),
                viewportHeight = viewHeight.coerceAtLeast(1).toFloat(),
                userScale = transform.scaleFactor,
                offsetH = transform.offsetX,
                offsetV = transform.offsetY,
                paddingH = transform.paddingH,
                paddingTop = transform.paddingTop,
                paddingBottom = transform.paddingBottom,
            )
        }
        val nextFace = repick?.pick?.faceIndex ?: grab.pick.faceIndex
        val nextUv = repick?.pick?.uv ?: grab.pick.uv
        val nextSt = repick?.pick?.st ?: grab.pick.st
        val nextNormal = repick?.pick?.normal ?: grab.pick.normal
        val nextBinormal = repick?.pick?.binormal ?: grab.pick.binormal
        activeHudGrab = repick ?: grab.copy(position = nextPos)
        updateTouchObject(grab.pick.localId, nextFace, nextPos, nextUv, nextSt, nextNormal, nextBinormal)
    }

    fun onHudGrabUp(view: View, x: Float, y: Float) {
        onHudGrabUp(view.width, view.height, x, y)
    }

    fun onHudGrabUp(viewWidth: Int, viewHeight: Int, x: Float, y: Float) {
        val grab = activeHudGrab ?: return
        activeHudGrab = null
        val repick = if (viewWidth > 0 && viewHeight > 0) {
            pickHud(grab.hudRootId, x, y, viewWidth, viewHeight)
                ?.takeIf { it.pick.localId == grab.pick.localId }
        } else {
            null
        }
        val endPos = repick?.position ?: run {
            val transform = hudTransformFor(grab.hudRootId)
            HudLayout.touchPosition(
                point = grab.point,
                touchX = x,
                touchY = y,
                viewportWidth = viewWidth.coerceAtLeast(1).toFloat(),
                viewportHeight = viewHeight.coerceAtLeast(1).toFloat(),
                userScale = transform.scaleFactor,
                offsetH = transform.offsetX,
                offsetV = transform.offsetY,
                paddingH = transform.paddingH,
                paddingTop = transform.paddingTop,
                paddingBottom = transform.paddingBottom,
            )
        }
        val endFace = repick?.pick?.faceIndex ?: grab.pick.faceIndex
        val endUv = repick?.pick?.uv ?: grab.pick.uv
        val endSt = repick?.pick?.st ?: grab.pick.st
        val endNormal = repick?.pick?.normal ?: grab.pick.normal
        val endBinormal = repick?.pick?.binormal ?: grab.pick.binormal
        endTouchObject(grab.pick.localId, endFace, endPos, endUv, endSt, endNormal, endBinormal)
    }

    fun onHudGrabCancel() {
        cancelActiveHudGrab()
    }
}
