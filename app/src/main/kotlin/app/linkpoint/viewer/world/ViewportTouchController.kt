package app.linkpoint.viewer.world

import android.view.MotionEvent
import android.view.View
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointHaptics

/**
 * Shared 3D viewport touch controller used by both Filament (`WorldRenderer`) and
 * OpenGL ES (`GlesWorldRenderer`) renderers.
 *
 * - Delegates pointer-ID-scoped tap/drag/pinch discrimination to [ViewportTapDetector] so
 *   two-thumb play works in either touch order without Compose joystick touches triggering
 *   pinch-zoom or dropping viewport drags.
 * - Routes viewport pinch-zoom through [CameraRig.zoom] so `MIN_DISTANCE..MAX_DISTANCE` (64f),
 *   RLVa camera limits, and Mouselook transitions stay consistent across renderers.
 * - Preserves `HUD_SCALE_MIN..HUD_SCALE_MAX` pinch scaling and HUD panning while
 *   `hudEditLayoutMode` is active.
 * - Preserves `WorldSurfaceView` accessibility tap handling (`TouchExploration`,
 *   `recordTapPosition`, and `performClick`).
 */
class ViewportTouchController(
    private val cameraRig: CameraRig,
    touchSlopPx: Float = ViewportTapDetector.DEFAULT_TOUCH_SLOP_PX,
    tapMaxDurationMs: Long = ViewportTapDetector.DEFAULT_TAP_MAX_DURATION_MS,
    private val isHudEditActive: () -> Boolean = { false },
    private val onHudPinch: (pinchRatio: Float) -> Unit = {},
    private val onHudPan: (panDx: Float, panDy: Float, viewHeight: Int) -> Unit = { _, _, _ -> },
    private val onHudGrabDown: (view: View, x: Float, y: Float) -> Boolean = { _, _, _ -> false },
    private val onHudGrabMove: (view: View, x: Float, y: Float) -> Unit = { _, _, _ -> },
    private val onHudGrabUp: (view: View, x: Float, y: Float) -> Unit = { _, _, _ -> },
    private val onHudGrabCancel: () -> Unit = {},
    private val isHapticsEnabled: () -> Boolean = { true },
    private val onFallbackTap: (view: View, x: Float, y: Float) -> Unit = { _, _, _ -> },
) : View.OnTouchListener {
    private val tapDetector =
        ViewportTapDetector(
            touchSlopPx = touchSlopPx,
            tapMaxDurationMs = tapMaxDurationMs,
        )

    private var lastDownTimeMs = 0L
    private var mouselookExitAccumMeters = 0f
    private var twoFingerPanAccumX = 0f
    private var twoFingerPanAccumY = 0f
    private var twoFingerPanEngaged = false
    private var hudGrabPointerId = MotionEvent.INVALID_POINTER_ID

    override fun onTouch(
        v: View,
        e: MotionEvent,
    ): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val idx = e.actionIndex
                dispatchDown(v, e.getPointerId(idx), e.getX(idx), e.getY(idx), e.eventTime)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = e.actionIndex
                dispatchPointerDown(v, e.getPointerId(idx), e.getX(idx), e.getY(idx), e.eventTime) {
                    syncOwnedPointerCoords(e)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                dispatchMove(v, viewHeight = v.height.coerceAtLeast(1)) { pid ->
                    val idx = e.findPointerIndex(pid)
                    if (idx >= 0) e.getX(idx) to e.getY(idx) else null
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val idx = e.actionIndex
                dispatchPointerUp(
                    v = v,
                    pointerId = e.getPointerId(idx),
                    x = e.getX(idx),
                    y = e.getY(idx),
                    eventTimeMs = e.eventTime,
                    syncOwned = { syncOwnedPointerCoords(e) },
                ) {
                    v.performClick()
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                dispatchCancel()
            }

            MotionEvent.ACTION_UP -> {
                val idx = e.actionIndex
                dispatchUp(v, e.getPointerId(idx), e.getX(idx), e.getY(idx), e.eventTime) {
                    v.performClick()
                }
            }
        }
        return true
    }

    internal fun dispatchDown(
        v: View,
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
    ) {
        val worldSv = v as? WorldSurfaceView
        if (onHudGrabDown(v, x, y)) {
            hudGrabPointerId = pointerId
            worldSv?.onViewportTouchDown?.invoke()
            return
        }
        hudGrabPointerId = MotionEvent.INVALID_POINTER_ID
        val ownedCount = handlePointerDown(pointerId, x, y, eventTimeMs)
        if (ownedCount == 1) {
            worldSv?.onViewportTouchDown?.invoke()
        }
    }

    internal fun dispatchPointerDown(
        v: View,
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
        syncOwned: () -> Unit = {},
    ) {
        if (hudGrabPointerId != MotionEvent.INVALID_POINTER_ID) return
        val worldSv = v as? WorldSurfaceView
        if (onHudGrabDown(v, x, y)) {
            handleCancel()
            hudGrabPointerId = pointerId
            worldSv?.onViewportTouchDown?.invoke()
            return
        }
        syncOwned()
        val ownedCount = handlePointerDown(pointerId, x, y, eventTimeMs)
        if (ownedCount == 1) {
            worldSv?.onViewportTouchDown?.invoke()
        } else if (ownedCount == 2) {
            LinkpointHaptics.perform(v, HapticEffect.GESTURE_START, isHapticsEnabled())
        }
    }

    internal fun dispatchMove(
        v: View,
        viewHeight: Int = v.height.coerceAtLeast(1),
        lookup: (pointerId: Int) -> Pair<Float, Float>?,
    ) {
        if (hudGrabPointerId != MotionEvent.INVALID_POINTER_ID) {
            val coords = lookup(hudGrabPointerId)
            if (coords != null) {
                onHudGrabMove(v, coords.first, coords.second)
            } else {
                hudGrabPointerId = MotionEvent.INVALID_POINTER_ID
                onHudGrabCancel()
            }
            return
        }
        val _ = handlePointersMove(viewHeight = viewHeight.coerceAtLeast(1), lookup = lookup)
    }

    internal fun dispatchPointerUp(
        v: View,
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
        syncOwned: () -> Unit = {},
        invokePerformClick: () -> Unit = { v.performClick() },
    ) {
        if (hudGrabPointerId != MotionEvent.INVALID_POINTER_ID) {
            if (pointerId == hudGrabPointerId) {
                hudGrabPointerId = MotionEvent.INVALID_POINTER_ID
                onHudGrabUp(v, x, y)
            }
            return
        }
        syncOwned()
        val _ = finishPointerUp(v, pointerId, x, y, eventTimeMs, invokePerformClick)
    }

    internal fun dispatchCancel() {
        if (hudGrabPointerId != MotionEvent.INVALID_POINTER_ID) {
            hudGrabPointerId = MotionEvent.INVALID_POINTER_ID
            onHudGrabCancel()
        }
        handleCancel()
    }

    internal fun dispatchUp(
        v: View,
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
        invokePerformClick: () -> Unit = { v.performClick() },
    ) {
        if (hudGrabPointerId != MotionEvent.INVALID_POINTER_ID) {
            val isGrabPointer = pointerId == hudGrabPointerId
            hudGrabPointerId = MotionEvent.INVALID_POINTER_ID
            if (isGrabPointer) {
                onHudGrabUp(v, x, y)
            } else {
                onHudGrabCancel()
            }
            handleCancel()
            return
        }
        val _ = finishPointerUp(v, pointerId, x, y, eventTimeMs, invokePerformClick)
    }

    /** Pure JVM-testable entry point for pointer-down events. Returns viewport-owned pointer count. */
    internal fun handlePointerDown(
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
    ): Int {
        val ownedCount = tapDetector.onPointerDown(pointerId, x, y, eventTimeMs)
        if (ownedCount == 1) {
            lastDownTimeMs = eventTimeMs
            mouselookExitAccumMeters = 0f
        }
        resetTwoFingerPanState()
        return ownedCount
    }

    /** Pure JVM-testable entry point for pointer-move events. */
    internal fun handlePointersMove(
        viewHeight: Int = 1000,
        lookup: (pointerId: Int) -> Pair<Float, Float>?,
    ): ViewportTapDetector.MoveResult {
        val hudEditActive = isHudEditActive()
        val move = tapDetector.onPointersMove(lookup)
        if (move.isPinching) {
            if (hudEditActive) {
                onHudPinch(move.pinchRatio)
            } else {
                val startedInMouselook = cameraRig.mode == CameraMode.MOUSELOOK
                applyPinchZoom(move.pinchRatio)
                if (!startedInMouselook && cameraRig.mode != CameraMode.MOUSELOOK) {
                    applyTwoFingerPan(move.panDx, move.panDy)
                } else {
                    resetTwoFingerPanState()
                }
            }
        } else if (move.isDragging && (move.panDx != 0f || move.panDy != 0f)) {
            mouselookExitAccumMeters = 0f
            resetTwoFingerPanState()
            if (hudEditActive) {
                onHudPan(move.panDx, move.panDy, viewHeight.coerceAtLeast(1))
            } else {
                cameraRig.handleTouchDrag(move.panDx, move.panDy)
            }
        }
        return move
    }

    /** Pure JVM-testable entry point for pointer-up events. Returns true iff a short tap occurred. */
    internal fun handlePointerUp(
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
    ): Boolean {
        val tapped = tapDetector.onPointerUp(pointerId, x, y, eventTimeMs)
        if (tapDetector.ownedPointerCount < 2) {
            mouselookExitAccumMeters = 0f
            resetTwoFingerPanState()
        }
        return tapped
    }

    /** Pure JVM-testable entry point for gesture cancellation. */
    internal fun handleCancel() {
        tapDetector.onCancel()
        mouselookExitAccumMeters = 0f
        resetTwoFingerPanState()
    }

    /** Refresh an already-owned pointer's coordinates prior to secondary down/up handoff. */
    internal fun updateOwnedPointer(
        pointerId: Int,
        x: Float,
        y: Float,
    ) {
        tapDetector.updateOwnedPointer(pointerId, x, y)
    }

    private fun applyPinchZoom(pinchRatio: Float) {
        val safeRatio = pinchRatio.coerceAtLeast(MIN_PINCH_RATIO)
        val deltaMeters = pinchRatioToDeltaMeters(cameraRig.distance, safeRatio)
        if (cameraRig.mode == CameraMode.MOUSELOOK) {
            if (deltaMeters > 0f) {
                mouselookExitAccumMeters += deltaMeters
                if (mouselookExitAccumMeters > MOUSELOOK_EXIT_THRESHOLD_METERS) {
                    val exitDelta = mouselookExitAccumMeters
                    mouselookExitAccumMeters = 0f
                    cameraRig.zoom(exitDelta)
                }
            } else {
                mouselookExitAccumMeters = 0f
            }
        } else {
            mouselookExitAccumMeters = 0f
            cameraRig.zoom(deltaMeters)
        }
    }

    private fun applyTwoFingerPan(
        panDx: Float,
        panDy: Float,
    ) {
        if (panDx == 0f && panDy == 0f) return
        if (!twoFingerPanEngaged) {
            twoFingerPanAccumX += panDx
            twoFingerPanAccumY += panDy
            val distSq = twoFingerPanAccumX * twoFingerPanAccumX + twoFingerPanAccumY * twoFingerPanAccumY
            if (distSq <= TWO_FINGER_PAN_DEADZONE_PX * TWO_FINGER_PAN_DEADZONE_PX) {
                return
            }
            twoFingerPanEngaged = true
        }
        cameraRig.handleTwoFingerPan(panDx, panDy)
    }

    private fun resetTwoFingerPanState() {
        twoFingerPanAccumX = 0f
        twoFingerPanAccumY = 0f
        twoFingerPanEngaged = false
    }

    private fun syncOwnedPointerCoords(e: MotionEvent) {
        for (pid in tapDetector.ownedPointerIds()) {
            val idx = e.findPointerIndex(pid)
            if (idx >= 0) {
                tapDetector.updateOwnedPointer(pid, e.getX(idx), e.getY(idx))
            }
        }
    }

    /**
     * Complete a pointer-up event against [v], invoking [View.performClick] (via [invokePerformClick])
     * iff [tapDetector] recognizes a single-finger tap.
     */
    internal fun finishPointerUp(
        v: View,
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
        invokePerformClick: () -> Unit = { v.performClick() },
    ): Boolean {
        val worldSv = v as? WorldSurfaceView
        val touchExploration = worldSv?.isTouchExplorationEnabled() == true
        val upTimeMs = if (touchExploration) lastDownTimeMs else eventTimeMs
        if (!handlePointerUp(pointerId, x, y, upTimeMs)) {
            return false
        }
        worldSv?.recordTapPosition(x, y)
        invokePerformClick()
        if (worldSv == null) {
            onFallbackTap(v, x, y)
        }
        return true
    }

    companion object {
        private const val MIN_PINCH_RATIO = 0.05f
        private const val MOUSELOOK_EXIT_THRESHOLD_METERS = 0.2f
        internal const val TWO_FINGER_PAN_DEADZONE_PX = 12f

        /**
         * Convert a multiplicative [pinchRatio] (`curSpread / lastSpread`) into an additive
         * delta in meters for [CameraRig.zoom]. Spreading fingers (`pinchRatio > 1f`) yields a
         * negative delta (zoom in); pinching together (`pinchRatio < 1f`) yields a positive delta.
         */
        fun pinchRatioToDeltaMeters(
            currentDistance: Float,
            pinchRatio: Float,
        ): Float {
            val safeRatio = pinchRatio.coerceAtLeast(MIN_PINCH_RATIO)
            val baseDistance = currentDistance.coerceAtLeast(CameraRig.MIN_DISTANCE)
            return baseDistance * (1f / safeRatio - 1f)
        }
    }
}
