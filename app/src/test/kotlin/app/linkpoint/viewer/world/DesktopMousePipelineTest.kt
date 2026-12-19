package app.linkpoint.viewer.world

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.handleWindowFocusChanged
import app.linkpoint.viewer.input.CapturedInput
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.wrapKeyInterceptingWindowCallback
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopMousePipelineTest {

    private class RecordingView : View(null) {
        var performClickCount = 0

        override fun performClick(): Boolean {
            performClickCount++
            return true
        }
    }

    @Test
    fun mouseScrollZoomRoutesToCameraRigEntersAndExitsMouselook() = runTest {
        val input = WorldInputController(InputConfig.DEFAULT)
        input.worldActive = true
        val rig = CameraRig().apply { distance = 3.0f }
        val receivedDeltas = ArrayList<Float>()

        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            input.mouseScrollZoom.collect { delta ->
                receivedDeltas += delta
                rig.zoom(delta)
            }
        }

        // Scroll up (positive AXIS_VSCROLL) zooms in (negative deltaMeters).
        assertTrue(input.dispatchMouseScrollDirect(1.0f))
        assertEquals(1, receivedDeltas.size)
        assertTrue("Scroll up must produce negative zoom delta", receivedDeltas[0] < 0f)
        assertTrue("Camera distance must decrease on scroll up", rig.distance < 3.0f)

        // Repeated scroll-up ticks zoom past minimum distance into MOUSELOOK.
        repeat(6) {
            assertTrue(input.dispatchMouseScrollDirect(1.0f))
        }
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        // Scrolling back down (negative AXIS_VSCROLL) exits MOUSELOOK cleanly back to ORBIT.
        assertTrue(input.dispatchMouseScrollDirect(-1.0f))
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertTrue(rig.distance >= CameraRig.MIN_DISTANCE)

        // Works in FOCUS mode as well without forcing ORBIT.
        rig.enterCameraOnlyOrbit()
        val beforeFocusDist = rig.distance
        assertTrue(input.dispatchMouseScrollDirect(-1.0f))
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertTrue(rig.distance > beforeFocusDist)

        collectJob.cancel()
    }

    @Test
    fun mouseScrollIsBlockedWhenTextInputOverlayCaptureOrWorldInactive() = runTest {
        val input = WorldInputController(InputConfig.DEFAULT)
        val received = ArrayList<Float>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            input.mouseScrollZoom.collect { received += it }
        }

        // World inactive
        assertFalse(input.dispatchMouseScrollDirect(1.0f))

        // Active world, but zero / NaN scroll
        input.worldActive = true
        assertFalse(input.dispatchMouseScrollDirect(0f))
        assertFalse(input.dispatchMouseScrollDirect(Float.NaN))
        assertFalse(input.dispatchMouseScrollDirect(Float.POSITIVE_INFINITY))

        // Text input focused
        input.textInputFocused = true
        assertFalse(input.dispatchMouseScrollDirect(1.0f))
        input.textInputFocused = false

        // Modal overlay open
        input.overlayOpen = true
        assertFalse(input.dispatchMouseScrollDirect(-1.0f))
        input.overlayOpen = false

        // Key-rebind capture active
        input.captureListener = { _: CapturedInput -> }
        assertFalse(input.dispatchMouseScrollDirect(1.0f))
        input.captureListener = null

        assertTrue("No blocked scroll event should emit zoom deltas", received.isEmpty())

        // Unblocked scroll succeeds
        assertTrue(input.dispatchMouseScrollDirect(1.0f))
        assertEquals(1, received.size)

        collectJob.cancel()
    }

    @Test
    fun secondaryClickTriggersRadialMenuWithoutPrimaryTapOrCameraDrag() {
        val rig = CameraRig().apply {
            yaw = 0.25f
            pitch = 0.2f
        }
        val view = RecordingView()
        var secondaryClick: Pair<Float, Float>? = null
        var fallbackTapCount = 0
        var hudGrabDownCount = 0

        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            onHudGrabDown = { _, _, _ ->
                hudGrabDownCount++
                false
            },
            onFallbackTap = { _, _, _ -> fallbackTapCount++ },
            onSecondaryClick = { _, x, y -> secondaryClick = x to y },
        )

        assertTrue(
            controller.dispatchMouseDown(
                v = view,
                pointerId = 0,
                x = 320f,
                y = 240f,
                buttonState = MotionEvent.BUTTON_SECONDARY,
                metaState = 0,
            ),
        )
        assertTrue(controller.isPointerGestureActive)
        controller.dispatchMouseMove(324f, 242f)
        controller.dispatchMouseUp(view, pointerId = 0, x = 324f, y = 242f)

        assertEquals(324f to 242f, secondaryClick)
        assertEquals("Secondary click must not invoke performClick()", 0, view.performClickCount)
        assertEquals("Secondary click must not invoke primary fallback tap", 0, fallbackTapCount)
        assertEquals("Secondary click must not start a HUD grab", 0, hudGrabDownCount)
        assertEquals("Secondary click must not drag camera yaw", 0.25f, rig.yaw, 1e-5f)
        assertEquals("Secondary click must not drag camera pitch", 0.2f, rig.pitch, 1e-5f)
        assertFalse(controller.isPointerGestureActive)

        // Dragging right-click beyond slop suppresses secondary click.
        secondaryClick = null
        assertTrue(
            controller.dispatchMouseDown(
                v = view,
                pointerId = 0,
                x = 320f,
                y = 240f,
                buttonState = MotionEvent.BUTTON_SECONDARY,
                metaState = 0,
            ),
        )
        controller.dispatchMouseMove(400f, 240f)
        controller.dispatchMouseUp(view, pointerId = 0, x = 400f, y = 240f)
        assertEquals(null, secondaryClick)
    }

    @Test
    fun tertiaryDragPansCameraViaTwoFingerPanWithoutPrimaryTap() {
        val rig = CameraRig().apply {
            mode = CameraMode.ORBIT
            distance = 6.0f
            freeOffset = Vec3.ZERO
        }
        val view = RecordingView()
        val controller = ViewportTouchController(cameraRig = rig, touchSlopPx = 16f)

        assertTrue(
            controller.dispatchMouseDown(
                v = view,
                pointerId = 0,
                x = 500f,
                y = 500f,
                buttonState = MotionEvent.BUTTON_TERTIARY,
                metaState = 0,
            ),
        )
        assertTrue(controller.isPointerGestureActive)
        controller.dispatchMouseMove(560f, 440f)
        controller.dispatchMouseUp(view, pointerId = 0, x = 560f, y = 440f)

        assertEquals("Middle-click drag must enter FREE_PAN via handleTwoFingerPan", CameraMode.FREE_PAN, rig.mode)
        assertNotEquals("Middle-click drag must update camera freeOffset", Vec3.ZERO, rig.freeOffset)
        assertEquals("Middle-click drag must not trigger performClick()", 0, view.performClickCount)
        assertFalse(controller.isPointerGestureActive)
    }

    @Test
    fun altPrimaryDragOrbitsInFocusModeWithoutCouplingAvatarHeading() {
        val rig = CameraRig().apply {
            mode = CameraMode.ORBIT
            yaw = 0.0f
            pitch = 0.2f
        }
        val view = RecordingView()
        var focusDownCoords: Pair<Float, Float>? = null
        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            onAltPrimaryFocusDown = { _, x, y ->
                focusDownCoords = x to y
                rig.focusOn(Vec3(128f, 128f, 25f), focusDistance = 5.0f)
                true
            },
        )

        assertTrue(
            controller.dispatchMouseDown(
                v = view,
                pointerId = 0,
                x = 400f,
                y = 300f,
                buttonState = MotionEvent.BUTTON_PRIMARY,
                metaState = KeyEvent.META_ALT_ON,
            ),
        )
        assertEquals(400f to 300f, focusDownCoords)
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertFalse("FOCUS mode must not couple avatar heading", rig.mode.couplesAvatarHeading)

        controller.dispatchMouseMove(480f, 260f)
        controller.dispatchMouseUp(view, pointerId = 0, x = 480f, y = 260f)

        assertEquals(CameraMode.FOCUS, rig.mode)
        assertNotEquals("Alt+Left drag must orbit camera yaw", 0.0f, rig.yaw)
        assertNotEquals("Alt+Left drag must orbit camera pitch", 0.2f, rig.pitch)
        assertEquals("Alt+Left drag must not trigger performClick()", 0, view.performClickCount)
        assertFalse(controller.isPointerGestureActive)
    }

    @Test
    fun plainPrimaryPressDoesNotClaimDesktopMouseGesture() {
        val rig = CameraRig()
        val view = RecordingView()
        val controller = ViewportTouchController(cameraRig = rig, touchSlopPx = 16f)

        assertFalse(
            controller.dispatchMouseDown(
                v = view,
                pointerId = 0,
                x = 100f,
                y = 100f,
                buttonState = MotionEvent.BUTTON_PRIMARY,
                metaState = 0,
            ),
        )
        assertFalse(controller.isPointerGestureActive)
    }

    @Test
    fun pointerCapturePolicyEnforcesMouselookFocusAndOverlayGuards() {
        assertTrue(
            PointerCapturePolicy.shouldCapture(
                isMouselook = true,
                worldActive = true,
                windowHasFocus = true,
                overlayOpen = false,
                textInputFocused = false,
                isInPip = false,
            ),
        )
        assertFalse(
            PointerCapturePolicy.shouldCapture(
                isMouselook = false,
                worldActive = true,
                windowHasFocus = true,
                overlayOpen = false,
                textInputFocused = false,
            ),
        )
        assertFalse(
            PointerCapturePolicy.shouldCapture(
                isMouselook = true,
                worldActive = false,
                windowHasFocus = true,
                overlayOpen = false,
                textInputFocused = false,
            ),
        )
        assertFalse(
            PointerCapturePolicy.shouldCapture(
                isMouselook = true,
                worldActive = true,
                windowHasFocus = false,
                overlayOpen = false,
                textInputFocused = false,
            ),
        )
        assertFalse(
            PointerCapturePolicy.shouldCapture(
                isMouselook = true,
                worldActive = true,
                windowHasFocus = true,
                overlayOpen = true,
                textInputFocused = false,
            ),
        )
        assertFalse(
            PointerCapturePolicy.shouldCapture(
                isMouselook = true,
                worldActive = true,
                windowHasFocus = true,
                overlayOpen = false,
                textInputFocused = true,
            ),
        )
        assertFalse(
            PointerCapturePolicy.shouldCapture(
                isMouselook = true,
                worldActive = true,
                windowHasFocus = true,
                overlayOpen = false,
                textInputFocused = false,
                isInPip = true,
            ),
        )
    }

    @Test
    fun windowFocusLossAndPointerCaptureCallbackSynchronizeState() {
        val input = WorldInputController(InputConfig.DEFAULT)
        input.worldActive = true
        assertTrue(input.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertTrue(input.axes.value.moveForward > 0.5f)

        var baseCaptureState: Boolean? = null
        val baseCallback = Proxy.newProxyInstance(
            Window.Callback::class.java.classLoader,
            arrayOf(Window.Callback::class.java),
        ) { _, method, args ->
            if (method.name == "onPointerCaptureChanged" && args != null && args.isNotEmpty()) {
                baseCaptureState = args[0] as Boolean
                null
            } else {
                when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    else -> null
                }
            }
        } as Window.Callback

        val wrapped = wrapKeyInterceptingWindowCallback(
            baseCallback = baseCallback,
            onPointerCaptureChanged = { input.setPointerCaptured(it) },
            onKeyEvent = { false },
        )

        wrapped.onPointerCaptureChanged(true)
        assertTrue(input.pointerCaptured.value)
        assertEquals(true, baseCaptureState)

        var releaseCalls = 0
        handleWindowFocusChanged(
            hasFocus = false,
            worldInput = input,
            releasePointerCapture = { releaseCalls++ },
        )
        assertFalse(input.windowHasFocus.value)
        assertFalse(input.pointerCaptured.value)
        assertEquals(0f, input.axes.value.moveForward, 1e-5f)
        assertEquals(1, releaseCalls)

        handleWindowFocusChanged(
            hasFocus = true,
            worldInput = input,
            releasePointerCapture = { releaseCalls++ },
        )
        assertTrue(input.windowHasFocus.value)
        assertEquals(1, releaseCalls)
    }

    @Test
    fun mouseHoverThrottleEnforces15HzCapAnd6PxMovementThreshold() {
        val throttle = MouseHoverThrottle(
            minIntervalMs = MouseHoverThrottle.DEFAULT_MIN_INTERVAL_MS,
            minMovementPx = MouseHoverThrottle.DEFAULT_MIN_MOVEMENT_PX,
        )

        // First hover sample always dispatches.
        assertTrue(throttle.shouldDispatch(100f, 100f, eventTimeMs = 1_000L))

        // Large movement before 66 ms interval is throttled.
        assertFalse(throttle.shouldDispatch(150f, 150f, eventTimeMs = 1_030L))
        assertFalse(throttle.shouldDispatch(160f, 150f, eventTimeMs = 1_065L))

        // Micro-movement <= 6 px after 66 ms interval is suppressed.
        assertFalse(throttle.shouldDispatch(104f, 103f, eventTimeMs = 1_100L))
        assertFalse(throttle.shouldDispatch(106f, 100f, eventTimeMs = 1_200L))

        // Movement > 6 px and >= 66 ms after last dispatch fires.
        assertTrue(throttle.shouldDispatch(107f, 100f, eventTimeMs = 1_200L))

        // Immediate follow-up is throttled again.
        assertFalse(throttle.shouldDispatch(200f, 200f, eventTimeMs = 1_220L))

        // Reset (on ACTION_HOVER_EXIT or pointer capture) allows immediate next hover.
        throttle.reset()
        assertTrue(throttle.shouldDispatch(107f, 100f, eventTimeMs = 1_221L))
    }
}
