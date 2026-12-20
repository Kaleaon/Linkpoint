package app.linkpoint.viewer.world

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StylusHoverTrackerTest {

    @Test
    fun ignoresNonStylusToolTypes() {
        val tracker = StylusHoverTracker()
        assertNull(
            tracker.onHoverEvent(
                actionMasked = MotionEvent.ACTION_HOVER_ENTER,
                toolType = MotionEvent.TOOL_TYPE_FINGER,
                x = 100f,
                y = 200f,
                buttonState = 0,
                eventTimeMs = 1_000L,
            ),
        )
        assertNull(
            tracker.onHoverEvent(
                actionMasked = MotionEvent.ACTION_HOVER_MOVE,
                toolType = MotionEvent.TOOL_TYPE_MOUSE,
                x = 120f,
                y = 220f,
                buttonState = 0,
                eventTimeMs = 1_100L,
            ),
        )
    }

    @Test
    fun forwardsStylusAndEraserHoverAndThrottlesMovesToAtMost30Hz() {
        val tracker = StylusHoverTracker(minIntervalMs = 34L, minMoveDeltaPx = 3f)

        val enter = tracker.onHoverEvent(
            actionMasked = MotionEvent.ACTION_HOVER_ENTER,
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            x = 100f,
            y = 100f,
            buttonState = 0,
            eventTimeMs = 1_000L,
        )
        assertNotNull(enter)
        assertEquals(MotionEvent.ACTION_HOVER_ENTER, enter!!.action)

        // Within 34ms throttle window -> suppressed
        assertNull(
            tracker.onHoverEvent(
                actionMasked = MotionEvent.ACTION_HOVER_MOVE,
                toolType = MotionEvent.TOOL_TYPE_STYLUS,
                x = 130f,
                y = 130f,
                buttonState = 0,
                eventTimeMs = 1_020L,
            ),
        )

        // Past 34ms window but below pixel delta -> suppressed
        assertNull(
            tracker.onHoverEvent(
                actionMasked = MotionEvent.ACTION_HOVER_MOVE,
                toolType = MotionEvent.TOOL_TYPE_STYLUS,
                x = 101f,
                y = 101f,
                buttonState = 0,
                eventTimeMs = 1_040L,
            ),
        )

        // Past 34ms window and past delta -> dispatched (also works for TOOL_TYPE_ERASER)
        val move = tracker.onHoverEvent(
            actionMasked = MotionEvent.ACTION_HOVER_MOVE,
            toolType = MotionEvent.TOOL_TYPE_ERASER,
            x = 120f,
            y = 115f,
            buttonState = 0,
            eventTimeMs = 1_040L,
        )
        assertNotNull(move)
        assertEquals(MotionEvent.ACTION_HOVER_MOVE, move!!.action)
        assertEquals(120f, move.x, 1e-4f)
        assertEquals(115f, move.y, 1e-4f)

        // Exit is always forwarded immediately, and duplicate exit is ignored
        val exit = tracker.onHoverEvent(
            actionMasked = MotionEvent.ACTION_HOVER_EXIT,
            toolType = MotionEvent.TOOL_TYPE_ERASER,
            x = 120f,
            y = 115f,
            buttonState = 0,
            eventTimeMs = 1_045L,
        )
        assertNotNull(exit)
        assertEquals(MotionEvent.ACTION_HOVER_EXIT, exit!!.action)
        assertNull(
            tracker.onHoverEvent(
                actionMasked = MotionEvent.ACTION_HOVER_EXIT,
                toolType = MotionEvent.TOOL_TYPE_ERASER,
                x = 120f,
                y = 115f,
                buttonState = 0,
                eventTimeMs = 1_050L,
            ),
        )
    }

    @Test
    fun primaryStylusButtonRisingEdgeBypassesThrottleAndDoesNotRepeatWhileHeld() {
        val tracker = StylusHoverTracker(minIntervalMs = 34L, minMoveDeltaPx = 3f)
        assertNotNull(
            tracker.onHoverEvent(
                actionMasked = MotionEvent.ACTION_HOVER_ENTER,
                toolType = MotionEvent.TOOL_TYPE_STYLUS,
                x = 200f,
                y = 200f,
                buttonState = 0,
                eventTimeMs = 2_000L,
            ),
        )

        // Button press 5ms later with 0px movement must still fire immediately
        val press = tracker.onHoverEvent(
            actionMasked = MotionEvent.ACTION_HOVER_MOVE,
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            x = 200f,
            y = 200f,
            buttonState = MotionEvent.BUTTON_STYLUS_PRIMARY,
            eventTimeMs = 2_005L,
        )
        assertNotNull(press)
        assertTrue(press!!.primaryButtonPressedEdge)

        // Continued move while button stays held does not re-fire the rising edge
        val heldMove = tracker.onHoverEvent(
            actionMasked = MotionEvent.ACTION_HOVER_MOVE,
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            x = 220f,
            y = 220f,
            buttonState = MotionEvent.BUTTON_STYLUS_PRIMARY,
            eventTimeMs = 2_050L,
        )
        assertNotNull(heldMove)
        assertFalse(heldMove!!.primaryButtonPressedEdge)

        // Generic button press deduplication
        assertFalse(tracker.onGenericButtonPress(MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.BUTTON_STYLUS_PRIMARY))
        tracker.onGenericButtonRelease(MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.BUTTON_STYLUS_PRIMARY)
        assertTrue(tracker.onGenericButtonPress(MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.BUTTON_STYLUS_PRIMARY))
        assertFalse(tracker.onGenericButtonPress(MotionEvent.TOOL_TYPE_FINGER, MotionEvent.BUTTON_STYLUS_PRIMARY))
    }
}
