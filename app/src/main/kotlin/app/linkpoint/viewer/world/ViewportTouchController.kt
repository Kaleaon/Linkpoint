package app.linkpoint.viewer.world

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import kotlin.math.hypot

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
    doubleTapTimeoutMs: Long = ViewportTapDetector.DEFAULT_DOUBLE_TAP_TIMEOUT_MS,
    doubleTapSlopPx: Float = ViewportTapDetector.DEFAULT_DOUBLE_TAP_SLOP_PX,
    private val isHudEditActive: () -> Boolean = { false },
    private val onHudPinch: (pinchRatio: Float) -> Unit = {},
    private val onHudPan: (panDx: Float, panDy: Float, viewHeight: Int) -> Unit = { _, _, _ -> },
    private val onHudGrabDown: (view: View, x: Float, y: Float) -> Boolean = { _, _, _ -> false },
    private val onHudGrabMove: (view: View, x: Float, y: Float) -> Unit = { _, _, _ -> },
    private val onHudGrabUp: (view: View, x: Float, y: Float) -> Unit = { _, _, _ -> },
    private val onHudGrabCancel: () -> Unit = {},
    private val onGizmoGrabDown: (view: View, x: Float, y: Float, toolType: Int) -> Boolean = { _, _, _, _ -> false },
    private val onGizmoGrabMove: (view: View, x: Float, y: Float) -> Unit = { _, _, _ -> },
    private val onGizmoGrabUp: (view: View, x: Float, y: Float) -> Unit = { _, _, _ -> },
    private val onGizmoGrabCancel: () -> Unit = {},
    private val isHapticsEnabled: () -> Boolean = { true },
    private val isDoubleTapEnabled: () -> Boolean = { false },
    private val onFallbackTap: (view: View, x: Float, y: Float) -> Unit = { _, _, _ -> },
    private val onFallbackDoubleTap: (view: View, x: Float, y: Float) -> Unit = { _, _, _ -> },
    private val onStylusPrimaryButton: (view: View, x: Float, y: Float) -> Boolean = { _, _, _ -> false },
    private val postDelayedAction: (view: View, delayMs: Long, action: Runnable) -> Unit = { view, delayMs, action ->
        val _ = view.postDelayed(action, delayMs)
    },
    private val cancelDelayedAction: (view: View, action: Runnable) -> Unit = { view, action ->
        val _ = view.removeCallbacks(action)
    },
    private val onSecondaryClick: (view: View, x: Float, y: Float) -> Unit = { _, _, _ -> },
    private val onAltPrimaryFocusDown: (view: View, x: Float, y: Float) -> Boolean = { _, _, _ -> false },
    private val isCameraPassthroughActive: () -> Boolean = { false },
    private val onPassthroughDrag: (panDx: Float, panDy: Float, viewHeight: Int) -> Unit = { _, _, _ -> },
    private val onPassthroughPinch: (pinchRatio: Float) -> Unit = {},
    private val onPassthroughRecenterTap: () -> Unit = {},
) : View.OnTouchListener {
    private enum class ActiveMouseGesture {
        NONE,
        SECONDARY_CLICK,
        TERTIARY_PAN,
        ALT_PRIMARY_FOCUS_ORBIT,
    }

    private val touchSlopPx: Float = touchSlopPx.coerceAtLeast(1f)
    private val tapDetector =
        ViewportTapDetector(
            touchSlopPx = touchSlopPx,
            tapMaxDurationMs = tapMaxDurationMs,
            doubleTapTimeoutMs = doubleTapTimeoutMs,
            doubleTapSlopPx = doubleTapSlopPx,
        )

    private var lastDownTimeMs = 0L
    private var mouselookExitAccumMeters = 0f
    private var twoFingerPanAccumX = 0f
    private var twoFingerPanAccumY = 0f
    private var twoFingerPanEngaged = false
    private var hudGrabPointerId = MotionEvent.INVALID_POINTER_ID
    private var gizmoGrabPointerId = MotionEvent.INVALID_POINTER_ID
    private var stylusPrimaryButtonPointerId = MotionEvent.INVALID_POINTER_ID
    private var pendingSingleTapView: View? = null
    private var pendingSingleTapRunnable: Runnable? = null
    private var activeMouseGesture = ActiveMouseGesture.NONE
    private var mousePointerId = MotionEvent.INVALID_POINTER_ID
    private var mouseDownX = 0f
    private var mouseDownY = 0f
    private var mouseLastX = 0f
    private var mouseLastY = 0f
    private var mouseMovedBeyondSlop = false

    /** True while an active drag, pinch, HUD grab, gizmo grab, stylus side-button press, or mouse-button drag is in progress. */
    val isPointerGestureActive: Boolean
        get() = hudGrabPointerId != MotionEvent.INVALID_POINTER_ID ||
            gizmoGrabPointerId != MotionEvent.INVALID_POINTER_ID ||
            stylusPrimaryButtonPointerId != MotionEvent.INVALID_POINTER_ID ||
            activeMouseGesture != ActiveMouseGesture.NONE ||
            tapDetector.ownedPointerCount > 0

    override fun onTouch(
        v: View,
        e: MotionEvent,
    ): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val idx = e.actionIndex
                val pointerId = e.getPointerId(idx)
                val x = e.getX(idx)
                val y = e.getY(idx)
                val toolType = e.getToolType(idx)
                val buttonState = e.buttonState
                if (isStylusPrimaryButtonEvent(toolType, buttonState) ||
                    !dispatchMouseDown(v, pointerId, x, y, buttonState, e.metaState)
                ) {
                    dispatchDown(
                        v = v,
                        pointerId = pointerId,
                        x = x,
                        y = y,
                        eventTimeMs = e.eventTime,
                        toolType = toolType,
                        buttonState = buttonState,
                    )
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (activeMouseGesture != ActiveMouseGesture.NONE) return true
                val idx = e.actionIndex
                dispatchPointerDown(v, e.getPointerId(idx), e.getX(idx), e.getY(idx), e.eventTime) {
                    syncOwnedPointerCoords(e)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (activeMouseGesture != ActiveMouseGesture.NONE) {
                    val idx = e.findPointerIndex(mousePointerId)
                    if (idx >= 0) {
                        dispatchMouseMove(e.getX(idx), e.getY(idx))
                    }
                    return true
                }
                dispatchMove(v, viewHeight = v.height.coerceAtLeast(1)) { pid ->
                    val idx = e.findPointerIndex(pid)
                    if (idx >= 0) e.getX(idx) to e.getY(idx) else null
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (activeMouseGesture != ActiveMouseGesture.NONE) return true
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
                val pointerId = e.getPointerId(idx)
                val x = e.getX(idx)
                val y = e.getY(idx)
                if (activeMouseGesture != ActiveMouseGesture.NONE) {
                    dispatchMouseUp(v, pointerId, x, y)
                    return true
                }
                dispatchUp(v, pointerId, x, y, e.eventTime) {
                    v.performClick()
                }
            }
        }
        return true
    }

    /**
     * Pure JVM-testable mouse button gesture starter. Returns `true` if a desktop mouse-button
     * gesture (`BUTTON_SECONDARY`, `BUTTON_TERTIARY`, or `Alt + BUTTON_PRIMARY`) claimed the press.
     */
    internal fun dispatchMouseDown(
        v: View,
        pointerId: Int,
        x: Float,
        y: Float,
        buttonState: Int,
        metaState: Int,
    ): Boolean {
        val gesture = resolveMouseGesture(buttonState, metaState) ?: return false
        cancelPendingSingleTap()
        tapDetector.clearDoubleTapHistory()
        activeMouseGesture = gesture
        mousePointerId = pointerId
        mouseDownX = x
        mouseDownY = y
        mouseLastX = x
        mouseLastY = y
        mouseMovedBeyondSlop = false
        (v as? WorldSurfaceView)?.onViewportTouchDown?.invoke()
        if (gesture == ActiveMouseGesture.ALT_PRIMARY_FOCUS_ORBIT) {
            if (!onAltPrimaryFocusDown(v, x, y) && cameraRig.mode != CameraMode.FOCUS) {
                cameraRig.enterCameraOnlyOrbit()
            }
        }
        return true
    }

    /** Pure JVM-testable mouse button drag handler for active desktop mouse gestures. */
    internal fun dispatchMouseMove(x: Float, y: Float) {
        val gesture = activeMouseGesture
        if (gesture == ActiveMouseGesture.NONE) return
        val dx = x - mouseLastX
        val dy = y - mouseLastY
        mouseLastX = x
        mouseLastY = y
        if (!mouseMovedBeyondSlop && hypot((x - mouseDownX).toDouble(), (y - mouseDownY).toDouble()).toFloat() > touchSlopPx) {
            mouseMovedBeyondSlop = true
        }
        when (gesture) {
            ActiveMouseGesture.SECONDARY_CLICK -> Unit

            ActiveMouseGesture.TERTIARY_PAN -> {
                cameraRig.handleTwoFingerPan(dx, dy)
            }

            ActiveMouseGesture.ALT_PRIMARY_FOCUS_ORBIT -> {
                if (cameraRig.mode != CameraMode.FOCUS && !cameraRig.isMouselookForced()) {
                    cameraRig.enterCameraOnlyOrbit()
                }
                cameraRig.handleTouchDrag(dx, dy)
            }

            ActiveMouseGesture.NONE -> Unit
        }
    }

    /** Pure JVM-testable mouse button release handler for active desktop mouse gestures. */
    internal fun dispatchMouseUp(
        v: View,
        pointerId: Int,
        x: Float,
        y: Float,
    ) {
        val gesture = activeMouseGesture
        val movedBeyondSlop = mouseMovedBeyondSlop ||
            hypot((x - mouseDownX).toDouble(), (y - mouseDownY).toDouble()).toFloat() > touchSlopPx
        val matchesPointer = mousePointerId == pointerId || mousePointerId == MotionEvent.INVALID_POINTER_ID
        resetMouseGestureState()
        if (gesture == ActiveMouseGesture.SECONDARY_CLICK && matchesPointer && !movedBeyondSlop) {
            onSecondaryClick(v, x, y)
        }
    }

    private fun resolveMouseGesture(buttonState: Int, metaState: Int): ActiveMouseGesture? = when {
        (buttonState and MotionEvent.BUTTON_SECONDARY) != 0 -> ActiveMouseGesture.SECONDARY_CLICK

        (buttonState and MotionEvent.BUTTON_TERTIARY) != 0 -> ActiveMouseGesture.TERTIARY_PAN

        (buttonState and MotionEvent.BUTTON_PRIMARY) != 0 && (metaState and KeyEvent.META_ALT_ON) != 0 ->
            ActiveMouseGesture.ALT_PRIMARY_FOCUS_ORBIT

        else -> null
    }

    private fun resetMouseGestureState() {
        activeMouseGesture = ActiveMouseGesture.NONE
        mousePointerId = MotionEvent.INVALID_POINTER_ID
        mouseDownX = 0f
        mouseDownY = 0f
        mouseLastX = 0f
        mouseLastY = 0f
        mouseMovedBeyondSlop = false
    }

    internal fun dispatchDown(
        v: View,
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
        toolType: Int = MotionEvent.TOOL_TYPE_FINGER,
        buttonState: Int = 0,
    ) {
        cancelPendingSingleTap()
        val worldSv = v as? WorldSurfaceView
        if (isStylusPrimaryButtonEvent(toolType, buttonState)) {
            handleCancel()
            tapDetector.clearDoubleTapHistory()
            hudGrabPointerId = MotionEvent.INVALID_POINTER_ID
            if (gizmoGrabPointerId != MotionEvent.INVALID_POINTER_ID) {
                gizmoGrabPointerId = MotionEvent.INVALID_POINTER_ID
                onGizmoGrabCancel()
            }
            stylusPrimaryButtonPointerId = pointerId
            worldSv?.onViewportTouchDown?.invoke()
            val _ = onStylusPrimaryButton(v, x, y)
            return
        }
        stylusPrimaryButtonPointerId = MotionEvent.INVALID_POINTER_ID
        if (onHudGrabDown(v, x, y)) {
            tapDetector.clearDoubleTapHistory()
            hudGrabPointerId = pointerId
            gizmoGrabPointerId = MotionEvent.INVALID_POINTER_ID
            worldSv?.onViewportTouchDown?.invoke()
            return
        }
        hudGrabPointerId = MotionEvent.INVALID_POINTER_ID
        if (onGizmoGrabDown(v, x, y, toolType)) {
            tapDetector.clearDoubleTapHistory()
            gizmoGrabPointerId = pointerId
            worldSv?.onViewportTouchDown?.invoke()
            return
        }
        gizmoGrabPointerId = MotionEvent.INVALID_POINTER_ID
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
        if (stylusPrimaryButtonPointerId != MotionEvent.INVALID_POINTER_ID) return
        if (hudGrabPointerId != MotionEvent.INVALID_POINTER_ID) return
        if (gizmoGrabPointerId != MotionEvent.INVALID_POINTER_ID) return
        cancelPendingSingleTap()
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
        if (stylusPrimaryButtonPointerId != MotionEvent.INVALID_POINTER_ID) return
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
        if (gizmoGrabPointerId != MotionEvent.INVALID_POINTER_ID) {
            val coords = lookup(gizmoGrabPointerId)
            if (coords != null) {
                onGizmoGrabMove(v, coords.first, coords.second)
            } else {
                gizmoGrabPointerId = MotionEvent.INVALID_POINTER_ID
                onGizmoGrabCancel()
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
        if (stylusPrimaryButtonPointerId != MotionEvent.INVALID_POINTER_ID) {
            if (pointerId == stylusPrimaryButtonPointerId) {
                stylusPrimaryButtonPointerId = MotionEvent.INVALID_POINTER_ID
            }
            return
        }
        if (hudGrabPointerId != MotionEvent.INVALID_POINTER_ID) {
            if (pointerId == hudGrabPointerId) {
                hudGrabPointerId = MotionEvent.INVALID_POINTER_ID
                onHudGrabUp(v, x, y)
            }
            return
        }
        if (gizmoGrabPointerId != MotionEvent.INVALID_POINTER_ID) {
            if (pointerId == gizmoGrabPointerId) {
                gizmoGrabPointerId = MotionEvent.INVALID_POINTER_ID
                onGizmoGrabUp(v, x, y)
            }
            return
        }
        syncOwned()
        val _ = finishPointerUp(v, pointerId, x, y, eventTimeMs, invokePerformClick)
    }

    internal fun dispatchCancel() {
        stylusPrimaryButtonPointerId = MotionEvent.INVALID_POINTER_ID
        resetMouseGestureState()
        if (hudGrabPointerId != MotionEvent.INVALID_POINTER_ID) {
            hudGrabPointerId = MotionEvent.INVALID_POINTER_ID
            onHudGrabCancel()
        }
        if (gizmoGrabPointerId != MotionEvent.INVALID_POINTER_ID) {
            gizmoGrabPointerId = MotionEvent.INVALID_POINTER_ID
            onGizmoGrabCancel()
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
        if (stylusPrimaryButtonPointerId != MotionEvent.INVALID_POINTER_ID) {
            stylusPrimaryButtonPointerId = MotionEvent.INVALID_POINTER_ID
            handleCancel()
            return
        }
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
        if (gizmoGrabPointerId != MotionEvent.INVALID_POINTER_ID) {
            val isGrabPointer = pointerId == gizmoGrabPointerId
            gizmoGrabPointerId = MotionEvent.INVALID_POINTER_ID
            if (isGrabPointer) {
                onGizmoGrabUp(v, x, y)
            } else {
                onGizmoGrabCancel()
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
        val passthroughActive = !hudEditActive && isCameraPassthroughActive()
        val move = tapDetector.onPointersMove(lookup)
        if (move.isPinching) {
            if (hudEditActive) {
                onHudPinch(move.pinchRatio)
            } else if (passthroughActive) {
                onPassthroughPinch(move.pinchRatio)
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
            } else if (passthroughActive) {
                onPassthroughDrag(move.panDx, move.panDy, viewHeight.coerceAtLeast(1))
            } else {
                cameraRig.handleTouchDrag(move.panDx, move.panDy)
            }
        }
        return move
    }

    /** Pure JVM-testable entry point for pointer-up events returning full [ViewportTapDetector.TapOutcome]. */
    internal fun handlePointerUpWithOutcome(
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
    ): ViewportTapDetector.TapOutcome {
        val outcome = tapDetector.onPointerUpWithOutcome(pointerId, x, y, eventTimeMs)
        if (tapDetector.ownedPointerCount < 2) {
            mouselookExitAccumMeters = 0f
            resetTwoFingerPanState()
        }
        return outcome
    }

    /** Pure JVM-testable entry point for pointer-up events. Returns true iff a short tap occurred. */
    internal fun handlePointerUp(
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
    ): Boolean = handlePointerUpWithOutcome(pointerId, x, y, eventTimeMs) != ViewportTapDetector.TapOutcome.NONE

    /** Pure JVM-testable entry point for gesture cancellation. */
    internal fun handleCancel() {
        cancelPendingSingleTap()
        tapDetector.onCancel()
        mouselookExitAccumMeters = 0f
        resetTwoFingerPanState()
    }

    /** Cancel any deferred single-tap confirmation callback (e.g. on view detach, stop, or second tap). */
    internal fun cancelPendingSingleTap() {
        val view = pendingSingleTapView
        val runnable = pendingSingleTapRunnable
        pendingSingleTapView = null
        pendingSingleTapRunnable = null
        if (view != null && runnable != null) {
            cancelDelayedAction(view, runnable)
        }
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
     *
     * When [isDoubleTapEnabled] is true (and neither TalkBack touch exploration nor HUD layout
     * edit mode is active), single-tap confirmation is deferred by [ViewportTapDetector.doubleTapTimeoutMs]
     * so a second tap within the window triggers double-tap without firing single-tap `performClick`.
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
        val passthroughActive = !isHudEditActive() && isCameraPassthroughActive()
        val doubleTapActive = isDoubleTapEnabled() && !touchExploration && !isHudEditActive() && !passthroughActive
        if (!doubleTapActive) {
            cancelPendingSingleTap()
            tapDetector.clearDoubleTapHistory()
            if (!handlePointerUp(pointerId, x, y, upTimeMs)) {
                return false
            }
            if (passthroughActive) {
                LinkpointHaptics.perform(v, HapticEffect.CHIP_TAP, isHapticsEnabled())
                onPassthroughRecenterTap()
                return true
            }
            worldSv?.recordTapPosition(x, y)
            invokePerformClick()
            if (worldSv == null) {
                onFallbackTap(v, x, y)
            }
            return true
        }

        return when (handlePointerUpWithOutcome(pointerId, x, y, upTimeMs)) {
            ViewportTapDetector.TapOutcome.NONE -> false

            ViewportTapDetector.TapOutcome.DOUBLE_TAP -> {
                cancelPendingSingleTap()
                if (worldSv != null) {
                    val _ = worldSv.dispatchSurfaceDoubleTap(x, y)
                } else {
                    onFallbackDoubleTap(v, x, y)
                }
                true
            }

            ViewportTapDetector.TapOutcome.SINGLE_TAP -> {
                cancelPendingSingleTap()
                val runnable = Runnable {
                    pendingSingleTapView = null
                    pendingSingleTapRunnable = null
                    worldSv?.recordTapPosition(x, y)
                    invokePerformClick()
                    if (worldSv == null) {
                        onFallbackTap(v, x, y)
                    }
                }
                pendingSingleTapView = v
                pendingSingleTapRunnable = runnable
                postDelayedAction(v, tapDetector.doubleTapTimeoutMs, runnable)
                true
            }
        }
    }

    companion object {
        private const val MIN_PINCH_RATIO = 0.05f
        private const val MOUSELOOK_EXIT_THRESHOLD_METERS = 0.2f
        internal const val TWO_FINGER_PAN_DEADZONE_PX = 12f

        /**
         * Returns true when a stylus or eraser pointer has its primary side button pressed
         * (`BUTTON_STYLUS_PRIMARY`), which opens the object context menu instead of orbiting.
         */
        internal fun isStylusPrimaryButtonEvent(
            toolType: Int,
            buttonState: Int,
        ): Boolean = StylusHoverTracker.isStylusToolType(toolType) &&
            (buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0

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
