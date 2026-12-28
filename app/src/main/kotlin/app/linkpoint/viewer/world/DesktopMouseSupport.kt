package app.linkpoint.viewer.world

import android.view.InputDevice
import android.view.MotionEvent
import kotlin.math.hypot

/** Transient target resolved under a physical mouse cursor in the 3D viewport. */
data class ViewportHoverTarget(
    val label: String,
    val screenX: Float,
    val screenY: Float,
    val isInteractive: Boolean = true,
    val isHudPrim: Boolean = false,
    val localId: Long = 0L,
)

/**
 * Pure-Kotlin throttle for non-TalkBack `SOURCE_MOUSE` hover picking.
 *
 * Limits hover raycasts to at most 15 Hz ([minIntervalMs] >= 66 ms) and requires cursor
 * travel exceeding [minMovementPx] (6 px) after the initial hover enter/reset, keeping
 * viewport hover picking well within the frame budget.
 */
class MouseHoverThrottle(
    private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
    private val minMovementPx: Float = DEFAULT_MIN_MOVEMENT_PX,
) {
    private var hasLastSample = false
    private var lastX = 0f
    private var lastY = 0f
    private var lastDispatchMs = 0L

    fun shouldDispatch(x: Float, y: Float, eventTimeMs: Long): Boolean {
        if (!x.isFinite() || !y.isFinite()) return false
        if (!hasLastSample) {
            record(x, y, eventTimeMs)
            return true
        }
        val elapsedMs = eventTimeMs - lastDispatchMs
        if (elapsedMs < minIntervalMs) return false
        val movedPx = hypot((x - lastX).toDouble(), (y - lastY).toDouble()).toFloat()
        if (movedPx <= minMovementPx) return false
        record(x, y, eventTimeMs)
        return true
    }

    fun reset() {
        hasLastSample = false
        lastX = 0f
        lastY = 0f
        lastDispatchMs = 0L
    }

    private fun record(x: Float, y: Float, eventTimeMs: Long) {
        hasLastSample = true
        lastX = x
        lastY = y
        lastDispatchMs = eventTimeMs
    }

    companion object {
        /** ~15 Hz cap (66 ms minimum interval between hover raycasts). */
        const val DEFAULT_MIN_INTERVAL_MS: Long = 66L

        /** Minimum pointer displacement in pixels before re-picking under the cursor. */
        const val DEFAULT_MIN_MOVEMENT_PX: Float = 6f
    }
}

/**
 * Pure-Kotlin policy governing when `WorldSurfaceView` should hold hardware pointer capture
 * for first-person `CameraMode.MOUSELOOK`.
 */
object PointerCapturePolicy {
    fun shouldCapture(
        isMouselook: Boolean,
        worldActive: Boolean,
        windowHasFocus: Boolean,
        overlayOpen: Boolean,
        textInputFocused: Boolean,
        isInPip: Boolean = false,
        dockedPanelOpen: Boolean = false,
        theaterCockpitActive: Boolean = false,
    ): Boolean = isMouselook &&
        worldActive &&
        windowHasFocus &&
        !overlayOpen &&
        !dockedPanelOpen &&
        !textInputFocused &&
        !isInPip &&
        !theaterCockpitActive
}

/**
 * Scales raw captured-pointer `(dx, dy)` deltas by [sensitivity] and applies horizontal/vertical
 * look inversion preferences so captured mouse look matches gamepad look in `WorldInputController`.
 */
inline fun scaleCapturedPointerDelta(
    dx: Float,
    dy: Float,
    sensitivity: Float,
    invertLookX: Boolean,
    invertLookY: Boolean,
    onResult: (scaledDx: Float, scaledDy: Float) -> Unit,
) {
    val signedDx = if (invertLookX) -dx else dx
    val signedDy = if (invertLookY) -dy else dy
    onResult(signedDx * sensitivity, signedDy * sensitivity)
}

/**
 * Sums batched `SOURCE_MOUSE_RELATIVE` historical deltas across `0 until historySize`
 * together with the current `(currentX, currentY)` sample, ignoring any non-finite samples.
 */
inline fun sumRelativeMouseDeltas(
    historySize: Int,
    historicalX: (Int) -> Float,
    historicalY: (Int) -> Float,
    currentX: Float,
    currentY: Float,
    onResult: (dx: Float, dy: Float) -> Unit,
) {
    var totalDx = 0f
    var totalDy = 0f
    for (i in 0 until historySize) {
        val hx = historicalX(i)
        val hy = historicalY(i)
        if (hx.isFinite() && hy.isFinite()) {
            totalDx += hx
            totalDy += hy
        }
    }
    if (currentX.isFinite() && currentY.isFinite()) {
        totalDx += currentX
        totalDy += currentY
    }
    onResult(totalDx, totalDy)
}

/**
 * Pure-Kotlin stateful processor for Android captured pointer events (`View.OnCapturedPointerListener`).
 *
 * - For [InputDevice.SOURCE_TOUCHPAD], tracks a per-pointer anchor so absolute touchpad coordinates
 *   are converted into relative `(dx, dy)` deltas without camera jumps on initial touch, capture
 *   acquisition while a finger is resting, or multi-finger pointer lift.
 * - For [InputDevice.SOURCE_MOUSE_RELATIVE], forwards finite non-zero `(dx, dy)` deltas directly.
 * - Enforces [MotionEvent.BUTTON_PRIMARY] transitions for primary actions so bare touchpad contact
 *   (`buttonState == 0`) never triggers unintended fire or pick actions, and releases any active
 *   primary action on `ACTION_CANCEL` or [reset].
 */
class CapturedPointerEventProcessor {
    private var hasTouchpadAnchor: Boolean = false
    private var lastTouchpadX: Float = 0f
    private var lastTouchpadY: Float = 0f

    var activeTouchpadPointerId: Int = MotionEvent.INVALID_POINTER_ID
        private set

    var isPrimaryActionPressed: Boolean = false
        private set

    fun process(
        source: Int,
        actionMasked: Int,
        x: Float,
        y: Float,
        buttonState: Int,
        vscroll: Float = 0f,
        pointerId: Int = MotionEvent.INVALID_POINTER_ID,
        onDelta: ((dx: Float, dy: Float) -> Unit)? = null,
        onPrimaryAction: ((pressed: Boolean) -> Unit)? = null,
        onScroll: ((vscroll: Float) -> Unit)? = null,
    ): Boolean {
        val isTouchpad = (source and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
        val isRelativeMouse = (source and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE

        return when (actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                syncPrimaryButton(buttonState, onPrimaryAction)
                if (isTouchpad) {
                    handleTouchpadMove(x, y, pointerId, onDelta)
                } else if (isRelativeMouse) {
                    if (x.isFinite() && y.isFinite() && (x != 0f || y != 0f)) {
                        onDelta?.invoke(x, y)
                    }
                }
                true
            }

            MotionEvent.ACTION_SCROLL -> {
                if (vscroll.isFinite() && vscroll != 0f) {
                    onScroll?.invoke(vscroll)
                }
                true
            }

            MotionEvent.ACTION_DOWN -> {
                if (isTouchpad) {
                    seedTouchpadAnchor(x, y, pointerId)
                }
                syncPrimaryButton(buttonState, onPrimaryAction)
                true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (isTouchpad && !hasTouchpadAnchor) {
                    seedTouchpadAnchor(x, y, pointerId)
                }
                syncPrimaryButton(buttonState, onPrimaryAction)
                true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (isTouchpad &&
                    (pointerId == activeTouchpadPointerId || pointerId == MotionEvent.INVALID_POINTER_ID)
                ) {
                    clearTouchpadAnchor()
                }
                syncPrimaryButton(buttonState, onPrimaryAction)
                true
            }

            MotionEvent.ACTION_UP -> {
                if (isTouchpad) {
                    clearTouchpadAnchor()
                }
                syncPrimaryButton(buttonState, onPrimaryAction)
                true
            }

            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                syncPrimaryButton(buttonState, onPrimaryAction)
                true
            }

            MotionEvent.ACTION_CANCEL -> {
                clearTouchpadAnchor()
                if (isPrimaryActionPressed) {
                    isPrimaryActionPressed = false
                    onPrimaryAction?.invoke(false)
                }
                true
            }

            else -> false
        }
    }

    fun reset(onPrimaryAction: ((pressed: Boolean) -> Unit)? = null) {
        clearTouchpadAnchor()
        if (isPrimaryActionPressed) {
            isPrimaryActionPressed = false
            onPrimaryAction?.invoke(false)
        }
    }

    private fun seedTouchpadAnchor(x: Float, y: Float, pointerId: Int) {
        if (!x.isFinite() || !y.isFinite()) {
            clearTouchpadAnchor()
            return
        }
        hasTouchpadAnchor = true
        lastTouchpadX = x
        lastTouchpadY = y
        activeTouchpadPointerId = pointerId
    }

    private fun handleTouchpadMove(
        x: Float,
        y: Float,
        pointerId: Int,
        onDelta: ((dx: Float, dy: Float) -> Unit)?,
    ) {
        if (!x.isFinite() || !y.isFinite()) return
        if (!hasTouchpadAnchor || pointerId != activeTouchpadPointerId) {
            seedTouchpadAnchor(x, y, pointerId)
            return
        }
        val dx = x - lastTouchpadX
        val dy = y - lastTouchpadY
        lastTouchpadX = x
        lastTouchpadY = y
        if (dx.isFinite() && dy.isFinite() && (dx != 0f || dy != 0f)) {
            onDelta?.invoke(dx, dy)
        }
    }

    private fun clearTouchpadAnchor() {
        hasTouchpadAnchor = false
        lastTouchpadX = 0f
        lastTouchpadY = 0f
        activeTouchpadPointerId = MotionEvent.INVALID_POINTER_ID
    }

    private fun syncPrimaryButton(
        buttonState: Int,
        onPrimaryAction: ((pressed: Boolean) -> Unit)?,
    ) {
        val primaryDown = (buttonState and MotionEvent.BUTTON_PRIMARY) != 0
        if (primaryDown != isPrimaryActionPressed) {
            isPrimaryActionPressed = primaryDown
            onPrimaryAction?.invoke(primaryDown)
        }
    }
}
