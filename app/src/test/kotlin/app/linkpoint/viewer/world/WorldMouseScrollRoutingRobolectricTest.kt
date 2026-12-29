package app.linkpoint.viewer.world

import android.content.Context
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.ui.consumeUnconsumedScrollEvents
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class WorldMouseScrollRoutingRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun obtainMouseScrollEvent(
        vscroll: Float,
        source: Int = InputDevice.SOURCE_MOUSE,
        x: Float = 100f,
        y: Float = 100f,
        eventTimeMs: Long = 1_000L,
    ): MotionEvent {
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_MOUSE
            },
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                setAxisValue(MotionEvent.AXIS_VSCROLL, vscroll)
            },
        )
        return MotionEvent.obtain(
            eventTimeMs,
            eventTimeMs,
            MotionEvent.ACTION_SCROLL,
            1,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            source,
            0,
        )
    }

    private fun obtainJoystickMoveEvent(
        axisX: Float = 0f,
        axisY: Float = 0f,
        source: Int = InputDevice.SOURCE_JOYSTICK,
        eventTimeMs: Long = 1_000L,
    ): MotionEvent {
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_UNKNOWN
            },
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                setAxisValue(MotionEvent.AXIS_X, axisX)
                setAxisValue(MotionEvent.AXIS_Y, axisY)
            },
        )
        return MotionEvent.obtain(
            eventTimeMs,
            eventTimeMs,
            MotionEvent.ACTION_MOVE,
            1,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            source,
            0,
        )
    }

    @Test
    fun worldInputOnGenericMotionEventIgnoresMouseScrollAndHandlesJoystickMove() = runTest {
        val input = WorldInputController(InputConfig.DEFAULT)
        input.worldActive = true
        val zooms = ArrayList<Float>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            input.mouseScrollZoom.collect { zooms += it }
        }

        val mouseScroll = obtainMouseScrollEvent(vscroll = 1.5f, source = InputDevice.SOURCE_MOUSE)
        try {
            assertFalse(input.onGenericMotionEvent(mouseScroll))
        } finally {
            mouseScroll.recycle()
        }

        val relMouseScroll = obtainMouseScrollEvent(vscroll = -1.0f, source = InputDevice.SOURCE_MOUSE_RELATIVE)
        try {
            assertFalse(input.onGenericMotionEvent(relMouseScroll))
        } finally {
            relMouseScroll.recycle()
        }
        assertTrue("Mouse ACTION_SCROLL must bypass WorldInputController.onGenericMotionEvent", zooms.isEmpty())

        val joystickMove = obtainJoystickMoveEvent(axisY = -1.0f)
        try {
            assertTrue(input.onGenericMotionEvent(joystickMove))
        } finally {
            joystickMove.recycle()
        }
        assertTrue("Joystick ACTION_MOVE must remain handled globally", input.axes.value.moveForward > 0.5f)

        collectJob.cancel()
    }

    @Test
    fun worldSurfaceViewOnGenericMotionEventRoutesMouseScrollToWorldInput() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(false)
        shadowOf(am).setTouchExplorationEnabled(false)

        val input = WorldInputController(InputConfig.DEFAULT)
        input.worldActive = true
        val zooms = ArrayList<Float>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            input.mouseScrollZoom.collect { zooms += it }
        }

        val view = WorldSurfaceView(ctx)
        view.layout(0, 0, 800, 600)
        view.onMouseScroll = { vscroll -> input.dispatchMouseScrollDirect(vscroll) }

        val scrollUp = obtainMouseScrollEvent(vscroll = 1.0f)
        try {
            assertTrue(view.onGenericMotionEvent(scrollUp))
        } finally {
            scrollUp.recycle()
        }
        assertEquals(1, zooms.size)
        assertTrue("Scroll up on WorldSurfaceView must zoom in (negative delta)", zooms[0] < 0f)

        // When a modal overlay is open, dispatchMouseScrollDirect rejects the scroll.
        input.overlayOpen = true
        val blockedScroll = obtainMouseScrollEvent(vscroll = -1.0f)
        try {
            assertFalse(view.onGenericMotionEvent(blockedScroll))
        } finally {
            blockedScroll.recycle()
        }
        assertEquals(1, zooms.size)

        collectJob.cancel()
    }

    @Test
    fun dockedPanelScrollBarrierAllowsChildScrollingAndBlocksUnconsumedLeaks() {
        var leakedUnconsumedScrolls = 0
        lateinit var scrollState: ScrollState

        composeRule.setContent {
            scrollState = rememberScrollState()

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                if (event.type == PointerEventType.Scroll &&
                                    event.changes.any { !it.isConsumed }
                                ) {
                                    leakedUnconsumedScrolls++
                                }
                            }
                        }
                    },
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp)
                            .testTag("open_viewport_area"),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(240.dp)
                            .consumeUnconsumedScrollEvents()
                            .testTag("docked_panel_container"),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("docked_panel_header"),
                        ) {
                            Text("Panel Header")
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(192.dp)
                                .verticalScroll(scrollState)
                                .testTag("docked_panel_body"),
                        ) {
                            repeat(30) { index ->
                                Text(
                                    text = "Row $index",
                                    modifier = Modifier.height(32.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Scrolling on the non-scrollable panel header must not leak unconsumed scroll events.
        composeRule.onNodeWithTag("docked_panel_header").performMouseInput {
            moveTo(center)
            scroll(delta = 2f)
        }
        composeRule.waitForIdle()
        assertEquals("Scroll on docked panel header must not leak", 0, leakedUnconsumedScrolls)

        // Scrolling on the scrollable panel body must scroll the child list without leaking.
        composeRule.onNodeWithTag("docked_panel_body").performMouseInput {
            moveTo(center)
            scroll(delta = 3f)
        }
        composeRule.waitForIdle()
        assertTrue("Scrollable docked panel body must scroll on mouse wheel (value=${scrollState.value})", scrollState.value > 0)
        assertEquals("Consumed body scroll must not leak", 0, leakedUnconsumedScrolls)

        // Scrolling back past the top edge (overscroll) must also be absorbed by the barrier.
        composeRule.onNodeWithTag("docked_panel_body").performMouseInput {
            moveTo(center)
            scroll(delta = -20f)
            scroll(delta = -5f)
        }
        composeRule.waitForIdle()
        assertEquals("Overscrolled docked panel body must not leak", 0, leakedUnconsumedScrolls)

        // Scrolling on the open viewport area outside the docked panel must pass through unconsumed.
        composeRule.onNodeWithTag("open_viewport_area").performMouseInput {
            moveTo(center)
            scroll(delta = 1f)
        }
        composeRule.waitForIdle()
        assertEquals("Scroll outside docked panel must pass through to viewport", 1, leakedUnconsumedScrolls)
    }
}
