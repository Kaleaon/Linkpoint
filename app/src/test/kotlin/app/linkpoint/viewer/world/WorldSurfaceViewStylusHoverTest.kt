package app.linkpoint.viewer.world

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class WorldSurfaceViewStylusHoverTest {

    private fun obtainHoverEvent(
        action: Int,
        toolType: Int,
        x: Float,
        y: Float,
        eventTimeMs: Long,
        buttonState: Int = 0,
    ): MotionEvent {
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                this.toolType = toolType
            },
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
            },
        )
        return MotionEvent.obtain(
            eventTimeMs,
            eventTimeMs,
            action,
            1,
            props,
            coords,
            0,
            buttonState,
            1f,
            1f,
            0,
            0,
            android.view.InputDevice.SOURCE_STYLUS,
            0,
        )
    }

    @Test
    fun stylusAndEraserHoverForwardWhenTalkBackIsDisabledAndClearOnExit() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(false)
        shadowOf(am).setTouchExplorationEnabled(false)

        val view = WorldSurfaceView(ctx)
        view.layout(0, 0, 800, 600)

        val hoverEvents = mutableListOf<Triple<Int, Float, Float>>()
        val sideButtonClicks = mutableListOf<Pair<Float, Float>>()
        view.onStylusHover = { action, x, y -> hoverEvents += Triple(action, x, y) }
        view.onStylusHoverPrimaryButton = { x, y -> sideButtonClicks += x to y }

        // Finger hover is ignored when TalkBack is off
        val fingerEnter = obtainHoverEvent(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_FINGER, 50f, 50f, 1_000L)
        assertFalse(view.dispatchGenericMotionEvent(fingerEnter))
        fingerEnter.recycle()
        assertTrue(hoverEvents.isEmpty())

        // Stylus hover enter + throttled move + side button + exit
        val stylusEnter = obtainHoverEvent(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_STYLUS, 100f, 150f, 1_100L)
        assertTrue(view.dispatchGenericMotionEvent(stylusEnter))
        stylusEnter.recycle()

        val fastMove = obtainHoverEvent(MotionEvent.ACTION_HOVER_MOVE, MotionEvent.TOOL_TYPE_STYLUS, 140f, 180f, 1_110L)
        assertTrue(view.dispatchGenericMotionEvent(fastMove))
        fastMove.recycle()

        val throttledMove = obtainHoverEvent(
            MotionEvent.ACTION_HOVER_MOVE,
            MotionEvent.TOOL_TYPE_ERASER,
            160f,
            200f,
            1_150L,
            buttonState = MotionEvent.BUTTON_STYLUS_PRIMARY,
        )
        assertTrue(view.dispatchGenericMotionEvent(throttledMove))
        throttledMove.recycle()

        val exit = obtainHoverEvent(MotionEvent.ACTION_HOVER_EXIT, MotionEvent.TOOL_TYPE_ERASER, 160f, 200f, 1_160L)
        assertTrue(view.dispatchGenericMotionEvent(exit))
        exit.recycle()

        assertEquals(3, hoverEvents.size)
        assertEquals(Triple(MotionEvent.ACTION_HOVER_ENTER, 100f, 150f), hoverEvents[0])
        assertEquals(Triple(MotionEvent.ACTION_HOVER_MOVE, 160f, 200f), hoverEvents[1])
        assertEquals(Triple(MotionEvent.ACTION_HOVER_EXIT, 160f, 200f), hoverEvents[2])
        assertEquals(listOf(160f to 200f), sideButtonClicks)
    }

    @Test
    fun talkBackTouchExplorationPreservesExploreByTouchHelperOverStylusHover() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)
        shadowOf(am).setTouchExplorationEnabled(true)

        val view = WorldSurfaceView(ctx)
        view.layout(0, 0, 800, 600)
        view.virtualNodesProvider = { _, _ ->
            listOf(
                VirtualWorldNode(
                    virtualId = WorldSurfaceView.sceneVirtualId(77L),
                    boundsInParent = Rect(80, 80, 220, 220),
                    label = "Chair",
                    isHudPrim = false,
                    localId = 77L,
                    centerXPx = 150f,
                    centerYPx = 150f,
                ),
            )
        }

        val stylusEvents = mutableListOf<Triple<Int, Float, Float>>()
        view.onStylusHover = { action, x, y -> stylusEvents += Triple(action, x, y) }

        val hoverOverNode = obtainHoverEvent(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.TOOL_TYPE_STYLUS, 150f, 150f, 2_000L)
        assertTrue(view.dispatchGenericMotionEvent(hoverOverNode))
        hoverOverNode.recycle()

        assertTrue("Non-TalkBack stylus hover callback must not run while TalkBack Touch Exploration is enabled", stylusEvents.isEmpty())
    }
}
