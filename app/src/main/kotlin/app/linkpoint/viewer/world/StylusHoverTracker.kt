package app.linkpoint.viewer.world

import android.view.MotionEvent
import kotlin.math.hypot

/**
 * Pure, JVM-testable stylus/eraser hover throttling and primary side-button edge tracker
 * used by [WorldSurfaceView] when TalkBack Touch Exploration is disabled.
 *
 * - Accepts only [MotionEvent.TOOL_TYPE_STYLUS] and [MotionEvent.TOOL_TYPE_ERASER].
 * - Throttles [MotionEvent.ACTION_HOVER_MOVE] callbacks to at most ~30 Hz ([minIntervalMs])
 *   and suppresses sub-pixel jitter ([minMoveDeltaPx]) so hover ray-casts never stall
 *   Filament or OpenGL ES frame pacing.
 * - Always forwards [MotionEvent.ACTION_HOVER_ENTER], [MotionEvent.ACTION_HOVER_EXIT],
 *   and [MotionEvent.BUTTON_STYLUS_PRIMARY] rising edges immediately.
 */
internal class StylusHoverTracker(
    private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
    private val minMoveDeltaPx: Float = DEFAULT_MIN_MOVE_DELTA_PX,
) {
    /** Dispatched hover update produced by [onHoverEvent]. */
    data class HoverDispatch(
        val action: Int,
        val x: Float,
        val y: Float,
        val buttonState: Int,
        val eventTimeMs: Long,
        val primaryButtonPressedEdge: Boolean,
    )

    private var hovering = false
    private var lastDispatchedTimeMs = Long.MIN_VALUE
    private var lastDispatchedX = Float.NaN
    private var lastDispatchedY = Float.NaN
    private var lastPrimaryButtonDown = false

    fun onHoverEvent(
        actionMasked: Int,
        toolType: Int,
        x: Float,
        y: Float,
        buttonState: Int,
        eventTimeMs: Long,
    ): HoverDispatch? {
        if (!isStylusToolType(toolType)) return null

        val primaryButtonDown = (buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
        val primaryButtonPressedEdge = primaryButtonDown && !lastPrimaryButtonDown

        return when (actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER -> {
                hovering = true
                lastPrimaryButtonDown = primaryButtonDown
                lastDispatchedTimeMs = eventTimeMs
                lastDispatchedX = x
                lastDispatchedY = y
                HoverDispatch(
                    action = MotionEvent.ACTION_HOVER_ENTER,
                    x = x,
                    y = y,
                    buttonState = buttonState,
                    eventTimeMs = eventTimeMs,
                    primaryButtonPressedEdge = primaryButtonPressedEdge,
                )
            }

            MotionEvent.ACTION_HOVER_MOVE -> {
                hovering = true
                lastPrimaryButtonDown = primaryButtonDown
                val elapsed = if (lastDispatchedTimeMs == Long.MIN_VALUE) {
                    Long.MAX_VALUE
                } else {
                    eventTimeMs - lastDispatchedTimeMs
                }
                val deltaPx = if (lastDispatchedX.isNaN() || lastDispatchedY.isNaN()) {
                    Float.POSITIVE_INFINITY
                } else {
                    hypot((x - lastDispatchedX).toDouble(), (y - lastDispatchedY).toDouble()).toFloat()
                }
                val shouldDispatch = primaryButtonPressedEdge ||
                    (elapsed >= minIntervalMs && deltaPx >= minMoveDeltaPx)
                if (!shouldDispatch) {
                    null
                } else {
                    lastDispatchedTimeMs = eventTimeMs
                    lastDispatchedX = x
                    lastDispatchedY = y
                    HoverDispatch(
                        action = MotionEvent.ACTION_HOVER_MOVE,
                        x = x,
                        y = y,
                        buttonState = buttonState,
                        eventTimeMs = eventTimeMs,
                        primaryButtonPressedEdge = primaryButtonPressedEdge,
                    )
                }
            }

            MotionEvent.ACTION_HOVER_EXIT -> {
                val wasHovering = hovering
                reset()
                if (!wasHovering) {
                    null
                } else {
                    HoverDispatch(
                        action = MotionEvent.ACTION_HOVER_EXIT,
                        x = x,
                        y = y,
                        buttonState = buttonState,
                        eventTimeMs = eventTimeMs,
                        primaryButtonPressedEdge = false,
                    )
                }
            }

            else -> null
        }
    }

    /**
     * Handles `ACTION_BUTTON_PRESS` from [android.view.View.onGenericMotionEvent] for styluses
     * that deliver hover side-button presses as generic motion button events.
     */
    fun onGenericButtonPress(
        toolType: Int,
        actionButton: Int,
    ): Boolean {
        if (!isStylusToolType(toolType)) return false
        if (actionButton != MotionEvent.BUTTON_STYLUS_PRIMARY) return false
        if (lastPrimaryButtonDown) return false
        lastPrimaryButtonDown = true
        return true
    }

    fun onGenericButtonRelease(
        toolType: Int,
        actionButton: Int,
    ) {
        if (!isStylusToolType(toolType)) return
        if (actionButton == MotionEvent.BUTTON_STYLUS_PRIMARY) {
            lastPrimaryButtonDown = false
        }
    }

    fun reset() {
        hovering = false
        lastDispatchedTimeMs = Long.MIN_VALUE
        lastDispatchedX = Float.NaN
        lastDispatchedY = Float.NaN
        lastPrimaryButtonDown = false
    }

    companion object {
        /** ~29.4 Hz cap (`<= 30 Hz`) so stylus hover ray-casts never stall frame pacing. */
        internal const val DEFAULT_MIN_INTERVAL_MS: Long = 34L

        /** Minimum pointer displacement in pixels between throttled hover ray-casts. */
        internal const val DEFAULT_MIN_MOVE_DELTA_PX: Float = 3f

        fun isStylusToolType(toolType: Int): Boolean = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
    }
}
