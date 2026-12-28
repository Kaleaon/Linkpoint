package app.linkpoint.viewer.world

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import app.linkpoint.core.scene.CameraLookPreferences
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.handleWindowFocusChanged
import app.linkpoint.viewer.input.CapturedInput
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.ui.ActiveWorldTool
import app.linkpoint.viewer.ui.WorldToolPresentationMode
import app.linkpoint.viewer.ui.isDockedViewportPanelOpen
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
            selectMode(CameraMode.ORBIT)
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
            selectMode(CameraMode.ORBIT)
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
        assertFalse(
            PointerCapturePolicy.shouldCapture(
                isMouselook = true,
                worldActive = true,
                windowHasFocus = true,
                overlayOpen = false,
                textInputFocused = false,
                isInPip = false,
                dockedPanelOpen = true,
            ),
        )
        assertFalse(
            "Pointer capture must be suppressed whenever Theater Mode cockpit is active (even before externalSurfaceReady)",
            PointerCapturePolicy.shouldCapture(
                isMouselook = true,
                worldActive = true,
                windowHasFocus = true,
                overlayOpen = false,
                textInputFocused = false,
                isInPip = false,
                dockedPanelOpen = false,
                theaterCockpitActive = true,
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

    @Test
    fun batchedRelativeMouseHistorySumsHistoricalAndCurrentDeltas() {
        val histX = floatArrayOf(1.5f, -0.5f, 3.0f)
        val histY = floatArrayOf(-2.0f, 0.5f, 1.5f)
        var summedDx = 0f
        var summedDy = 0f

        sumRelativeMouseDeltas(
            historySize = histX.size,
            historicalX = { i -> histX[i] },
            historicalY = { i -> histY[i] },
            currentX = 2.0f,
            currentY = -1.0f,
        ) { dx, dy ->
            summedDx = dx
            summedDy = dy
        }

        assertEquals(6.0f, summedDx, 1e-5f)
        assertEquals(-1.0f, summedDy, 1e-5f)

        val processor = CapturedPointerEventProcessor()
        val deltas = ArrayList<Pair<Float, Float>>()
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = summedDx,
                y = summedDy,
                buttonState = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertEquals(listOf(6.0f to -1.0f), deltas)

        // Zero history forwards current sample unchanged.
        sumRelativeMouseDeltas(
            historySize = 0,
            historicalX = { 0f },
            historicalY = { 0f },
            currentX = -4.25f,
            currentY = 2.75f,
        ) { dx, dy ->
            summedDx = dx
            summedDy = dy
        }
        assertEquals(-4.25f, summedDx, 1e-5f)
        assertEquals(2.75f, summedDy, 1e-5f)

        // Non-finite historical samples are skipped instead of poisoning the sum.
        val badHistX = floatArrayOf(Float.NaN, 2.0f, Float.POSITIVE_INFINITY)
        val badHistY = floatArrayOf(1.0f, -3.0f, 0.5f)
        sumRelativeMouseDeltas(
            historySize = badHistX.size,
            historicalX = { i -> badHistX[i] },
            historicalY = { i -> badHistY[i] },
            currentX = 1.5f,
            currentY = 0.5f,
        ) { dx, dy ->
            summedDx = dx
            summedDy = dy
        }
        assertEquals(3.5f, summedDx, 1e-5f)
        assertEquals(-2.5f, summedDy, 1e-5f)
    }

    @Test
    fun touchpadCapturedPointerTracksRelativeAnchorWithoutJumps() {
        val processor = CapturedPointerEventProcessor()
        val deltas = ArrayList<Pair<Float, Float>>()
        val primaryActions = ArrayList<Boolean>()

        // ACTION_DOWN at absolute touchpad coordinates seeds the anchor with zero delta.
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_DOWN,
                x = 640f,
                y = 480f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue("ACTION_DOWN must not emit a delta", deltas.isEmpty())

        // Subsequent ACTION_MOVE emits relative deltas from the anchor.
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 652f,
                y = 475f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 650f,
                y = 485f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertEquals(listOf(12f to -5f, -2f to 10f), deltas)

        // Lifting the finger clears the anchor so touching down elsewhere never jumps.
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_UP,
                x = 650f,
                y = 485f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_DOWN,
                x = 120f,
                y = 900f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 124f,
                y = 898f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
                onPrimaryAction = { primaryActions += it },
            ),
        )

        assertEquals(listOf(12f to -5f, -2f to 10f, 4f to -2f), deltas)
        assertTrue("Bare touchpad finger contact must not trigger primary actions", primaryActions.isEmpty())
    }

    @Test
    fun touchpadRestingFingerWhenCaptureStartsSeedsAnchorWithoutJump() {
        val processor = CapturedPointerEventProcessor()
        val deltas = ArrayList<Pair<Float, Float>>()

        // First ACTION_MOVE with no prior ACTION_DOWN seeds anchor with zero delta.
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 500f,
                y = 300f,
                buttonState = 0,
                pointerId = 2,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertTrue("First ACTION_MOVE without anchor must emit zero delta", deltas.isEmpty())

        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 508f,
                y = 294f,
                buttonState = 0,
                pointerId = 2,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertEquals(listOf(8f to -6f), deltas)
    }

    @Test
    fun touchpadMultiFingerPointerUpClearsOnlyTrackedPointerAnchor() {
        val processor = CapturedPointerEventProcessor()
        val deltas = ArrayList<Pair<Float, Float>>()

        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_DOWN,
                x = 200f,
                y = 200f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        // Second finger touches down at a different coordinate; tracked pointer 0 remains active.
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_POINTER_DOWN,
                x = 700f,
                y = 700f,
                buttonState = 0,
                pointerId = 1,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        // Lifting non-tracked pointer 1 preserves pointer 0's anchor.
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_POINTER_UP,
                x = 700f,
                y = 700f,
                buttonState = 0,
                pointerId = 1,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertEquals(0, processor.activeTouchpadPointerId)
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 205f,
                y = 197f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertEquals(listOf(5f to -3f), deltas)

        // Lifting tracked pointer 0 clears the anchor so pointer 1 re-seeds cleanly without jumping.
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_POINTER_UP,
                x = 205f,
                y = 197f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertEquals(MotionEvent.INVALID_POINTER_ID, processor.activeTouchpadPointerId)
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 710f,
                y = 705f,
                buttonState = 0,
                pointerId = 1,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertEquals("Re-seeding on pointer 1 must not emit a jump delta", listOf(5f to -3f), deltas)
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 716f,
                y = 702f,
                buttonState = 0,
                pointerId = 1,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertEquals(listOf(5f to -3f, 6f to -3f), deltas)
    }

    @Test
    fun capturedPointerPrimaryActionEnforcesButtonPrimaryTransitions() {
        val processor = CapturedPointerEventProcessor()
        val primaryActions = ArrayList<Boolean>()

        // Secondary button alone never triggers primary action.
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_DOWN,
                x = 0f,
                y = 0f,
                buttonState = MotionEvent.BUTTON_SECONDARY,
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_UP,
                x = 0f,
                y = 0f,
                buttonState = 0,
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(primaryActions.isEmpty())

        // Mouse left-click: ACTION_DOWN + ACTION_BUTTON_PRESS emits true once; release emits false once.
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_DOWN,
                x = 0f,
                y = 0f,
                buttonState = MotionEvent.BUTTON_PRIMARY,
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_BUTTON_PRESS,
                x = 0f,
                y = 0f,
                buttonState = MotionEvent.BUTTON_PRIMARY,
                onPrimaryAction = { primaryActions += it },
            ),
        )
        // Pressing and releasing secondary while primary stays held does not release primary.
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_BUTTON_PRESS,
                x = 0f,
                y = 0f,
                buttonState = MotionEvent.BUTTON_PRIMARY or MotionEvent.BUTTON_SECONDARY,
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_BUTTON_RELEASE,
                x = 0f,
                y = 0f,
                buttonState = MotionEvent.BUTTON_PRIMARY,
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(processor.isPrimaryActionPressed)
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_BUTTON_RELEASE,
                x = 0f,
                y = 0f,
                buttonState = 0,
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_UP,
                x = 0f,
                y = 0f,
                buttonState = 0,
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertEquals(listOf(true, false), primaryActions)
        assertFalse(processor.isPrimaryActionPressed)

        // Clickpad press during touchpad move transitions primary action cleanly, and ACTION_CANCEL releases it.
        primaryActions.clear()
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_DOWN,
                x = 300f,
                y = 300f,
                buttonState = 0,
                pointerId = 0,
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 302f,
                y = 301f,
                buttonState = MotionEvent.BUTTON_PRIMARY,
                pointerId = 0,
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_CANCEL,
                x = 302f,
                y = 301f,
                buttonState = MotionEvent.BUTTON_PRIMARY,
                pointerId = 0,
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertEquals(listOf(true, false), primaryActions)
        assertFalse(processor.isPrimaryActionPressed)
    }

    @Test
    fun capturedPointerResetClearsAnchorAndReleasesStuckPrimaryAction() {
        val processor = CapturedPointerEventProcessor()
        val deltas = ArrayList<Pair<Float, Float>>()
        val primaryActions = ArrayList<Boolean>()

        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_DOWN,
                x = 400f,
                y = 400f,
                buttonState = MotionEvent.BUTTON_PRIMARY,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
                onPrimaryAction = { primaryActions += it },
            ),
        )
        assertTrue(processor.isPrimaryActionPressed)

        // Losing pointer capture while primary is held releases it once and clears anchor.
        processor.reset { primaryActions += it }
        assertFalse(processor.isPrimaryActionPressed)
        assertEquals(MotionEvent.INVALID_POINTER_ID, processor.activeTouchpadPointerId)
        assertEquals(listOf(true, false), primaryActions)

        // Calling reset again is idempotent and does not emit duplicate false.
        processor.reset { primaryActions += it }
        assertEquals(listOf(true, false), primaryActions)

        // Next touchpad move after reset re-seeds anchor with zero delta.
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 50f,
                y = 50f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertTrue("Move after reset must re-seed anchor without jumping", deltas.isEmpty())
    }

    @Test
    fun capturedPointerGuardsNonFiniteInputsAndForwardsFiniteScroll() {
        val processor = CapturedPointerEventProcessor()
        val deltas = ArrayList<Pair<Float, Float>>()
        val scrolls = ArrayList<Float>()

        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = Float.NaN,
                y = 1f,
                buttonState = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 1f,
                y = Float.POSITIVE_INFINITY,
                buttonState = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = 0f,
                y = 0f,
                buttonState = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_DOWN,
                x = Float.NaN,
                y = 100f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_TOUCHPAD,
                actionMasked = MotionEvent.ACTION_MOVE,
                x = Float.NEGATIVE_INFINITY,
                y = 100f,
                buttonState = 0,
                pointerId = 0,
                onDelta = { dx, dy -> deltas += dx to dy },
            ),
        )
        assertTrue("Non-finite or zero inputs must not emit deltas", deltas.isEmpty())

        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_SCROLL,
                x = 0f,
                y = 0f,
                buttonState = 0,
                vscroll = Float.NaN,
                onScroll = { scrolls += it },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_SCROLL,
                x = 0f,
                y = 0f,
                buttonState = 0,
                vscroll = Float.POSITIVE_INFINITY,
                onScroll = { scrolls += it },
            ),
        )
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_SCROLL,
                x = 0f,
                y = 0f,
                buttonState = 0,
                vscroll = 1.5f,
                onScroll = { scrolls += it },
            ),
        )
        assertEquals(listOf(1.5f), scrolls)
    }

    @Test
    fun dockedViewportToolsAndCamControlsReleasePointerCapture() {
        val dockedTools = ActiveWorldTool.entries.filter {
            it.presentationMode == WorldToolPresentationMode.DOCKED_VIEWPORT
        }
        assertEquals(
            setOf(
                ActiveWorldTool.QUICK_PREFS,
                ActiveWorldTool.AO,
                ActiveWorldTool.PHOTOTOOLS,
                ActiveWorldTool.EEP_EDITOR,
                ActiveWorldTool.POSER,
                ActiveWorldTool.PLACES,
                ActiveWorldTool.BODY_SHAPE,
                ActiveWorldTool.OUTFITS,
                ActiveWorldTool.ANIMATION_EXPLORER,
                ActiveWorldTool.BUILD_STUDIO,
                ActiveWorldTool.SCRIPT_DEBUG,
            ),
            dockedTools.toSet(),
        )

        for (tool in dockedTools) {
            val dockedOpen = isDockedViewportPanelOpen(activeTool = tool, camControlsExpanded = false)
            assertTrue("Expected $tool to report dockedPanelOpen=true", dockedOpen)
            assertFalse(
                "Pointer capture must release when docked tool $tool is open",
                PointerCapturePolicy.shouldCapture(
                    isMouselook = true,
                    worldActive = true,
                    windowHasFocus = true,
                    overlayOpen = false,
                    textInputFocused = false,
                    dockedPanelOpen = dockedOpen,
                ),
            )
        }

        // Camera controls expanded releases capture even when no tool is active.
        val camControlsDocked = isDockedViewportPanelOpen(
            activeTool = ActiveWorldTool.NONE,
            camControlsExpanded = true,
        )
        assertTrue(camControlsDocked)
        assertFalse(
            PointerCapturePolicy.shouldCapture(
                isMouselook = true,
                worldActive = true,
                windowHasFocus = true,
                overlayOpen = false,
                textInputFocused = false,
                dockedPanelOpen = camControlsDocked,
            ),
        )

        // Closing docked tools and camera controls restores pointer capture.
        val closed = isDockedViewportPanelOpen(
            activeTool = ActiveWorldTool.NONE,
            camControlsExpanded = false,
        )
        assertFalse(closed)
        assertTrue(
            PointerCapturePolicy.shouldCapture(
                isMouselook = true,
                worldActive = true,
                windowHasFocus = true,
                overlayOpen = false,
                textInputFocused = false,
                dockedPanelOpen = closed,
            ),
        )
    }

    @Test
    fun scaleCapturedPointerDeltaAppliesInvertLookXAndInvertLookY() {
        var outDx = 0f
        var outDy = 0f

        scaleCapturedPointerDelta(
            dx = 10f,
            dy = -4f,
            sensitivity = 1.5f,
            invertLookX = false,
            invertLookY = false,
        ) { dx, dy ->
            outDx = dx
            outDy = dy
        }
        assertEquals(15f, outDx, 1e-5f)
        assertEquals(-6f, outDy, 1e-5f)

        scaleCapturedPointerDelta(
            dx = 10f,
            dy = -4f,
            sensitivity = 1.5f,
            invertLookX = true,
            invertLookY = false,
        ) { dx, dy ->
            outDx = dx
            outDy = dy
        }
        assertEquals(-15f, outDx, 1e-5f)
        assertEquals(-6f, outDy, 1e-5f)

        scaleCapturedPointerDelta(
            dx = 10f,
            dy = -4f,
            sensitivity = 1.5f,
            invertLookX = false,
            invertLookY = true,
        ) { dx, dy ->
            outDx = dx
            outDy = dy
        }
        assertEquals(15f, outDx, 1e-5f)
        assertEquals(6f, outDy, 1e-5f)

        scaleCapturedPointerDelta(
            dx = 10f,
            dy = -4f,
            sensitivity = 1.5f,
            invertLookX = true,
            invertLookY = true,
        ) { dx, dy ->
            outDx = dx
            outDy = dy
        }
        assertEquals(-15f, outDx, 1e-5f)
        assertEquals(6f, outDy, 1e-5f)

        // End-to-end check with CameraRig in MOUSELOOK: invertLookX reverses yaw sign.
        val normalRig = CameraRig().apply {
            selectMode(CameraMode.MOUSELOOK)
            yaw = 0f
            pitch = 0f
        }
        val invertedRig = CameraRig().apply {
            selectMode(CameraMode.MOUSELOOK)
            yaw = 0f
            pitch = 0f
        }
        scaleCapturedPointerDelta(
            dx = 20f,
            dy = 0f,
            sensitivity = 1.0f,
            invertLookX = false,
            invertLookY = false,
        ) { dx, dy ->
            normalRig.handleTouchDrag(dx, dy)
        }
        scaleCapturedPointerDelta(
            dx = 20f,
            dy = 0f,
            sensitivity = 1.0f,
            invertLookX = true,
            invertLookY = false,
        ) { dx, dy ->
            invertedRig.handleTouchDrag(dx, dy)
        }
        assertNotEquals(0f, normalRig.yaw)
        assertEquals(-normalRig.yaw, invertedRig.yaw, 1e-5f)
    }

    @Test
    fun genericMotionEventIgnoresUncapturedMouseScrollAndKeepsJoystickMove() = runTest {
        val input = WorldInputController(InputConfig.DEFAULT)
        input.worldActive = true
        val receivedZooms = ArrayList<Float>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            input.mouseScrollZoom.collect { receivedZooms += it }
        }

        // Uncaptured mouse ACTION_SCROLL must NOT be intercepted globally by WorldInputController.
        assertFalse(
            input.dispatchGenericMotionEventDirect(
                source = InputDevice.SOURCE_MOUSE,
                action = MotionEvent.ACTION_SCROLL,
                axisValue = { axis -> if (axis == MotionEvent.AXIS_VSCROLL) 1.0f else 0f },
            ),
        )
        assertFalse(
            input.dispatchGenericMotionEventDirect(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                action = MotionEvent.ACTION_SCROLL,
                axisValue = { axis -> if (axis == MotionEvent.AXIS_VSCROLL) -2.0f else 0f },
            ),
        )
        assertTrue("Global generic motion handler must not emit mouseScrollZoom", receivedZooms.isEmpty())

        // Joystick/gamepad ACTION_MOVE must continue to be intercepted globally.
        assertTrue(
            input.dispatchGenericMotionEventDirect(
                source = InputDevice.SOURCE_JOYSTICK,
                action = MotionEvent.ACTION_MOVE,
                axisValue = { axis -> if (axis == MotionEvent.AXIS_Y) -1.0f else 0f },
            ),
        )
        assertTrue("Joystick forward stick must update moveForward axis", input.axes.value.moveForward > 0.5f)

        assertTrue(
            input.dispatchGenericMotionEventDirect(
                source = InputDevice.SOURCE_GAMEPAD,
                action = MotionEvent.ACTION_MOVE,
                axisValue = { axis -> if (axis == MotionEvent.AXIS_X) 1.0f else 0f },
            ),
        )
        assertTrue("Gamepad strafe stick must update moveStrafe axis", input.axes.value.moveStrafe < -0.5f)

        collectJob.cancel()
    }

    @Test
    fun viewportMouseScrollCallbackRoutesToMouseScrollZoomAndIgnoresNonMouseEvents() = runTest {
        val input = WorldInputController(InputConfig.DEFAULT)
        input.worldActive = true
        val receivedZooms = ArrayList<Float>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            input.mouseScrollZoom.collect { receivedZooms += it }
        }
        val onMouseScroll: (Float) -> Boolean = { vscroll -> input.dispatchMouseScrollDirect(vscroll) }

        // Viewport-originated mouse ACTION_SCROLL routes to mouseScrollZoom.
        assertTrue(
            dispatchViewportMouseScroll(
                source = InputDevice.SOURCE_MOUSE,
                actionMasked = MotionEvent.ACTION_SCROLL,
                vscroll = 1.0f,
                onMouseScroll = onMouseScroll,
            ),
        )
        assertEquals(1, receivedZooms.size)
        assertTrue("Scroll up must emit negative zoom delta", receivedZooms[0] < 0f)

        // Non-mouse or non-scroll events do not trigger viewport mouse scroll.
        assertFalse(
            dispatchViewportMouseScroll(
                source = InputDevice.SOURCE_STYLUS,
                actionMasked = MotionEvent.ACTION_BUTTON_PRESS,
                vscroll = 1.0f,
                onMouseScroll = onMouseScroll,
            ),
        )
        assertFalse(
            dispatchViewportMouseScroll(
                source = InputDevice.SOURCE_MOUSE,
                actionMasked = MotionEvent.ACTION_HOVER_MOVE,
                vscroll = 1.0f,
                onMouseScroll = onMouseScroll,
            ),
        )
        assertFalse(
            dispatchViewportMouseScroll(
                source = InputDevice.SOURCE_MOUSE,
                actionMasked = MotionEvent.ACTION_SCROLL,
                vscroll = 0f,
                onMouseScroll = onMouseScroll,
            ),
        )
        assertFalse(
            dispatchViewportMouseScroll(
                source = InputDevice.SOURCE_MOUSE,
                actionMasked = MotionEvent.ACTION_SCROLL,
                vscroll = Float.NaN,
                onMouseScroll = onMouseScroll,
            ),
        )

        // Guards on dispatchMouseScrollDirect remain enforced.
        input.overlayOpen = true
        assertFalse(
            dispatchViewportMouseScroll(
                source = InputDevice.SOURCE_MOUSE,
                actionMasked = MotionEvent.ACTION_SCROLL,
                vscroll = -1.0f,
                onMouseScroll = onMouseScroll,
            ),
        )
        input.overlayOpen = false
        assertEquals(1, receivedZooms.size)

        collectJob.cancel()
    }

    @Test
    fun rawCapturedPointerDeltasRoutedToCameraRigApplyLookPreferencesOnceWithoutDoubleInversion() {
        val baseRig = CameraRig().apply {
            selectMode(CameraMode.MOUSELOOK)
            yaw = 0f
            pitch = 0f
        }
        val configuredRig = CameraRig().apply {
            selectMode(CameraMode.MOUSELOOK)
            yaw = 0f
            pitch = 0f
            lookPreferences = CameraLookPreferences(
                sensitivity = 1.75f,
                invertX = true,
                invertY = true,
            )
        }

        val processor = CapturedPointerEventProcessor()
        var capturedDx = 0f
        var capturedDy = 0f
        assertTrue(
            processor.process(
                source = InputDevice.SOURCE_MOUSE_RELATIVE,
                actionMasked = MotionEvent.ACTION_MOVE,
                pointerId = 0,
                x = 24f,
                y = -12f,
                buttonState = 0,
                onDelta = { dx, dy ->
                    capturedDx = dx
                    capturedDy = dy
                },
                onPrimaryAction = {},
            ),
        )

        // Passing raw deltas directly to CameraRig applies sensitivity and X/Y inversion once.
        baseRig.handleTouchDrag(capturedDx, capturedDy)
        configuredRig.handleTouchDrag(capturedDx, capturedDy)

        assertNotEquals(0f, baseRig.yaw)
        assertNotEquals(0f, baseRig.pitch)
        assertEquals(-baseRig.yaw * 1.75f, configuredRig.yaw, 1e-5f)
        assertEquals(-baseRig.pitch * 1.75f, configuredRig.pitch, 1e-5f)
    }
}
