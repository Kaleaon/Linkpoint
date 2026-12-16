package app.linkpoint.viewer.world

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
    ): Boolean = isMouselook && worldActive && windowHasFocus && !overlayOpen && !textInputFocused && !isInPip
}
