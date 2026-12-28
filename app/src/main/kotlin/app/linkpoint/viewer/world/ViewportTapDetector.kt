package app.linkpoint.viewer.world

import kotlin.math.hypot

/**
 * Pure state machine discriminating short single-finger taps from camera pan drags and
 * multi-finger pinch-zoom gestures on the 3D viewport.
 *
 * - Tracks explicit viewport-owned pointer IDs so a pointer landing on `WorldSurfaceView`
 *   starts a drag even when another pointer is already active on Compose controls, and
 *   unowned pointers never latch pinch-zoom or cancel an active viewport drag.
 * - Camera pan deltas ([MoveResult.panDx], [MoveResult.panDy]) remain zero while a single finger
 *   stays within [touchSlopPx] Euclidean distance of the initial down point, preventing micro-jitter
 *   during taps from jerking camera yaw/pitch.
 * - Crossing [touchSlopPx] latches the gesture into drag mode so looking around never triggers
 *   accidental object touches on lift.
 * - Any secondary viewport-owned finger permanently latches multi-touch for the remainder of the
 *   gesture so pinch-zooming never triggers an object pick or touch.
 */
class ViewportTapDetector(
    val touchSlopPx: Float = DEFAULT_TOUCH_SLOP_PX,
    val tapMaxDurationMs: Long = DEFAULT_TAP_MAX_DURATION_MS,
    val doubleTapTimeoutMs: Long = DEFAULT_DOUBLE_TAP_TIMEOUT_MS,
    val doubleTapSlopPx: Float = DEFAULT_DOUBLE_TAP_SLOP_PX,
) {
    enum class TapOutcome {
        NONE,
        SINGLE_TAP,
        DOUBLE_TAP,
    }

    data class MoveResult(
        val isDragging: Boolean,
        val isPinching: Boolean,
        val panDx: Float = 0f,
        val panDy: Float = 0f,
        val pinchRatio: Float = 1f,
    )

    private data class PointerPos(var x: Float, var y: Float)

    private val ownedPointers = LinkedHashMap<Int, PointerPos>(4)
    private var active = false
    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var lastPinchSpread = 0f
    private var hasLastMidpoint = false
    private var lastMidpointX = 0f
    private var lastMidpointY = 0f
    private var dragged = false
    private var multiTouch = false
    private var hasPreviousTap = false
    private var prevTapX = 0f
    private var prevTapY = 0f
    private var prevTapUpTimeMs = 0L

    /** Clear any recorded prior tap so the next tap cannot pair into a double-tap. */
    fun clearDoubleTapHistory() {
        hasPreviousTap = false
        prevTapX = 0f
        prevTapY = 0f
        prevTapUpTimeMs = 0L
    }

    /** Number of pointers currently owned by the 3D viewport. */
    val ownedPointerCount: Int
        get() = ownedPointers.size

    /** Snapshot of currently tracked viewport-owned pointer IDs. */
    fun ownedPointerIds(): Set<Int> = ownedPointers.keys.toSet()

    /** Refresh coordinates of an already-owned pointer (no-op for unowned pointers). */
    fun updateOwnedPointer(pointerId: Int, x: Float, y: Float) {
        val pos = ownedPointers[pointerId] ?: return
        pos.x = x
        pos.y = y
    }

    /**
     * Register a pointer landing on the 3D viewport.
     *
     * If no viewport pointer is currently active, this starts a new gesture owned by [pointerId]
     * (even when delivered via `ACTION_POINTER_DOWN` while another finger is on Compose controls).
     * Otherwise, adds [pointerId] as a secondary viewport pointer and initializes pinch spread.
     *
     * @return the number of viewport-owned pointers after this event.
     */
    fun onPointerDown(pointerId: Int, x: Float, y: Float, eventTimeMs: Long): Int {
        if (!active || ownedPointers.isEmpty()) {
            ownedPointers.clear()
            ownedPointers[pointerId] = PointerPos(x, y)
            active = true
            downX = x
            downY = y
            downTimeMs = eventTimeMs
            lastX = x
            lastY = y
            lastPinchSpread = 0f
            resetMidpoint()
            dragged = false
            multiTouch = false
            return ownedPointers.size
        }
        val existing = ownedPointers[pointerId]
        if (existing != null) {
            existing.x = x
            existing.y = y
        } else {
            ownedPointers[pointerId] = PointerPos(x, y)
            multiTouch = true
            dragged = true
            clearDoubleTapHistory()
        }
        if (ownedPointers.size >= 2) {
            lastPinchSpread = currentOwnedSpread().coerceAtLeast(1f)
            anchorMidpoint()
        }
        return ownedPointers.size
    }

    /**
     * Process a move event using only pointers owned by this viewport.
     *
     * [lookup] returns `(x, y)` for a requested viewport-owned `pointerId`, or `null` if absent.
     */
    fun onPointersMove(lookup: (pointerId: Int) -> Pair<Float, Float>?): MoveResult {
        if (!active || ownedPointers.isEmpty()) {
            return MoveResult(isDragging = false, isPinching = false)
        }
        var missingIds: MutableList<Int>? = null
        for ((id, pos) in ownedPointers) {
            val coords = lookup(id)
            if (coords != null) {
                pos.x = coords.first
                pos.y = coords.second
            } else {
                if (missingIds == null) missingIds = mutableListOf()
                missingIds.add(id)
            }
        }
        if (missingIds != null) {
            for (id in missingIds) {
                ownedPointers.remove(id)
            }
            if (ownedPointers.isEmpty()) {
                active = false
                lastPinchSpread = 0f
                resetMidpoint()
                return MoveResult(isDragging = false, isPinching = false)
            }
            val anchor = ownedPointers.values.first()
            lastX = anchor.x
            lastY = anchor.y
            if (ownedPointers.size >= 2) {
                lastPinchSpread = currentOwnedSpread().coerceAtLeast(1f)
                anchorMidpoint()
            } else {
                lastPinchSpread = 0f
                resetMidpoint()
            }
        }

        if (ownedPointers.size >= 2) {
            multiTouch = true
            dragged = true
            clearDoubleTapHistory()
            val curSpread = currentOwnedSpread().coerceAtLeast(1f)
            val ratio = if (lastPinchSpread > 0f) curSpread / lastPinchSpread else 1f
            lastPinchSpread = curSpread
            val curMidpoint = currentOwnedMidpoint()
            val panDx: Float
            val panDy: Float
            if (curMidpoint != null) {
                if (hasLastMidpoint) {
                    panDx = curMidpoint.first - lastMidpointX
                    panDy = curMidpoint.second - lastMidpointY
                } else {
                    panDx = 0f
                    panDy = 0f
                }
                lastMidpointX = curMidpoint.first
                lastMidpointY = curMidpoint.second
                hasLastMidpoint = true
            } else {
                panDx = 0f
                panDy = 0f
                resetMidpoint()
            }
            val primary = ownedPointers.values.first()
            lastX = primary.x
            lastY = primary.y
            return MoveResult(
                isDragging = true,
                isPinching = true,
                panDx = panDx,
                panDy = panDy,
                pinchRatio = ratio,
            )
        }

        resetMidpoint()

        val primary = ownedPointers.values.first()
        val x = primary.x
        val y = primary.y
        if (!dragged) {
            val dxTotal = x - downX
            val dyTotal = y - downY
            if (dxTotal * dxTotal + dyTotal * dyTotal > touchSlopPx * touchSlopPx) {
                dragged = true
                clearDoubleTapHistory()
                lastX = x
                lastY = y
                return MoveResult(isDragging = true, isPinching = false, panDx = 0f, panDy = 0f)
            }
            return MoveResult(isDragging = false, isPinching = false)
        }
        val dx = x - lastX
        val dy = y - lastY
        lastX = x
        lastY = y
        return MoveResult(isDragging = true, isPinching = false, panDx = dx, panDy = dy)
    }

    /**
     * Handle a pointer lifting from the viewport. Unowned pointers are ignored.
     *
     * @return [TapOutcome.DOUBLE_TAP] when this tap pairs with the prior tap within
     * [doubleTapTimeoutMs] and [doubleTapSlopPx], [TapOutcome.SINGLE_TAP] when it is a standalone
     * short single-finger tap within [touchSlopPx], or [TapOutcome.NONE] otherwise.
     */
    fun onPointerUpWithOutcome(pointerId: Int, x: Float, y: Float, eventTimeMs: Long): TapOutcome {
        if (!active || !ownedPointers.containsKey(pointerId)) return TapOutcome.NONE
        ownedPointers.remove(pointerId)
        if (ownedPointers.isNotEmpty()) {
            multiTouch = true
            dragged = true
            clearDoubleTapHistory()
            val remaining = ownedPointers.values.first()
            lastX = remaining.x
            lastY = remaining.y
            if (ownedPointers.size >= 2) {
                lastPinchSpread = currentOwnedSpread().coerceAtLeast(1f)
                anchorMidpoint()
            } else {
                lastPinchSpread = 0f
                resetMidpoint()
            }
            return TapOutcome.NONE
        }
        active = false
        lastPinchSpread = 0f
        resetMidpoint()
        return classifyCompletedTap(x, y, eventTimeMs)
    }

    /**
     * Handle a pointer lifting from the viewport. Unowned pointers are ignored.
     *
     * @return true iff [pointerId] was the sole viewport-owned pointer and ended as a short
     * single-finger tap (or double-tap) within [touchSlopPx].
     */
    fun onPointerUp(pointerId: Int, x: Float, y: Float, eventTimeMs: Long): Boolean = onPointerUpWithOutcome(pointerId, x, y, eventTimeMs) != TapOutcome.NONE

    fun onDown(x: Float, y: Float, eventTimeMs: Long) {
        ownedPointers.clear()
        onPointerDown(LEGACY_PRIMARY_POINTER_ID, x, y, eventTimeMs)
    }

    fun onPointerDown(spreadPx: Float) {
        if (!active) return
        multiTouch = true
        dragged = true
        val primary = ownedPointers[LEGACY_PRIMARY_POINTER_ID] ?: PointerPos(lastX, lastY).also {
            ownedPointers[LEGACY_PRIMARY_POINTER_ID] = it
        }
        ownedPointers[LEGACY_SECONDARY_POINTER_ID] = PointerPos(primary.x + spreadPx.coerceAtLeast(1f), primary.y)
        lastPinchSpread = spreadPx.coerceAtLeast(1f)
        anchorMidpoint()
    }

    fun onPointerUp(remainingX: Float, remainingY: Float) {
        if (!active) return
        multiTouch = true
        dragged = true
        ownedPointers.clear()
        ownedPointers[LEGACY_PRIMARY_POINTER_ID] = PointerPos(remainingX, remainingY)
        lastX = remainingX
        lastY = remainingY
        lastPinchSpread = 0f
        resetMidpoint()
    }

    fun onMove(
        x: Float,
        y: Float,
        pointerCount: Int = 1,
        spreadPx: Float = 0f,
    ): MoveResult {
        if (!active) return MoveResult(isDragging = false, isPinching = false)
        if (pointerCount >= 2) {
            multiTouch = true
            dragged = true
            val curSpread = spreadPx.coerceAtLeast(1f)
            val ratio = if (lastPinchSpread > 0f) curSpread / lastPinchSpread else 1f
            lastPinchSpread = curSpread
            lastX = x
            lastY = y
            ownedPointers[LEGACY_PRIMARY_POINTER_ID] = PointerPos(x, y)
            ownedPointers[LEGACY_SECONDARY_POINTER_ID] = PointerPos(x + curSpread, y)
            anchorMidpoint()
            return MoveResult(isDragging = true, isPinching = true, pinchRatio = ratio)
        }
        ownedPointers.remove(LEGACY_SECONDARY_POINTER_ID)
        resetMidpoint()
        val primary = ownedPointers[LEGACY_PRIMARY_POINTER_ID]
        if (primary != null) {
            primary.x = x
            primary.y = y
        } else {
            ownedPointers[LEGACY_PRIMARY_POINTER_ID] = PointerPos(x, y)
        }
        if (!dragged) {
            val dxTotal = x - downX
            val dyTotal = y - downY
            if (dxTotal * dxTotal + dyTotal * dyTotal > touchSlopPx * touchSlopPx) {
                dragged = true
                clearDoubleTapHistory()
                lastX = x
                lastY = y
                return MoveResult(isDragging = true, isPinching = false, panDx = 0f, panDy = 0f)
            }
            return MoveResult(isDragging = false, isPinching = false)
        }
        val dx = x - lastX
        val dy = y - lastY
        lastX = x
        lastY = y
        return MoveResult(isDragging = true, isPinching = false, panDx = dx, panDy = dy)
    }

    /** Returns [TapOutcome] for a legacy single-pointer gesture lift. */
    fun onUpWithOutcome(x: Float, y: Float, eventTimeMs: Long): TapOutcome {
        if (!active) return TapOutcome.NONE
        ownedPointers.clear()
        active = false
        lastPinchSpread = 0f
        resetMidpoint()
        return classifyCompletedTap(x, y, eventTimeMs)
    }

    /** Returns true iff this gesture ended as a short single-finger tap within [touchSlopPx]. */
    fun onUp(x: Float, y: Float, eventTimeMs: Long): Boolean = onUpWithOutcome(x, y, eventTimeMs) != TapOutcome.NONE

    fun onCancel() {
        ownedPointers.clear()
        active = false
        dragged = true
        multiTouch = false
        lastPinchSpread = 0f
        resetMidpoint()
        clearDoubleTapHistory()
    }

    private fun classifyCompletedTap(x: Float, y: Float, eventTimeMs: Long): TapOutcome {
        if (dragged || multiTouch) {
            clearDoubleTapHistory()
            return TapOutcome.NONE
        }
        val duration = eventTimeMs - downTimeMs
        if (duration < 0L || duration > tapMaxDurationMs) {
            clearDoubleTapHistory()
            return TapOutcome.NONE
        }
        val dx = x - downX
        val dy = y - downY
        if (dx * dx + dy * dy > touchSlopPx * touchSlopPx) {
            clearDoubleTapHistory()
            return TapOutcome.NONE
        }
        if (hasPreviousTap) {
            val gapMs = downTimeMs - prevTapUpTimeMs
            val ddx = x - prevTapX
            val ddy = y - prevTapY
            if (gapMs in 0L..doubleTapTimeoutMs && ddx * ddx + ddy * ddy <= doubleTapSlopPx * doubleTapSlopPx) {
                clearDoubleTapHistory()
                return TapOutcome.DOUBLE_TAP
            }
        }
        hasPreviousTap = true
        prevTapX = x
        prevTapY = y
        prevTapUpTimeMs = eventTimeMs
        return TapOutcome.SINGLE_TAP
    }

    private fun currentOwnedSpread(): Float {
        if (ownedPointers.size < 2) return 0f
        val iter = ownedPointers.values.iterator()
        val first = iter.next()
        val second = iter.next()
        return hypot((first.x - second.x).toDouble(), (first.y - second.y).toDouble()).toFloat()
    }

    private fun currentOwnedMidpoint(): Pair<Float, Float>? {
        if (ownedPointers.size < 2) return null
        val iter = ownedPointers.values.iterator()
        val first = iter.next()
        val second = iter.next()
        return (first.x + second.x) * 0.5f to (first.y + second.y) * 0.5f
    }

    private fun anchorMidpoint() {
        val midpoint = currentOwnedMidpoint()
        if (midpoint != null) {
            lastMidpointX = midpoint.first
            lastMidpointY = midpoint.second
            hasLastMidpoint = true
        } else {
            resetMidpoint()
        }
    }

    private fun resetMidpoint() {
        hasLastMidpoint = false
        lastMidpointX = 0f
        lastMidpointY = 0f
    }

    companion object {
        const val DEFAULT_TOUCH_SLOP_PX = 20f
        const val DEFAULT_TAP_MAX_DURATION_MS = 300L
        const val DEFAULT_DOUBLE_TAP_TIMEOUT_MS = 300L
        const val DEFAULT_DOUBLE_TAP_SLOP_PX = 80f
        private const val LEGACY_PRIMARY_POINTER_ID = -1
        private const val LEGACY_SECONDARY_POINTER_ID = -2
    }
}
