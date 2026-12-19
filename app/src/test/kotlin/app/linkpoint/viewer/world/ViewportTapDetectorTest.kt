package app.linkpoint.viewer.world

import org.junit.Assert.*
import org.junit.Test

class ViewportTapDetectorTest {

    @Test
    fun shortSingleFingerTapFiresWithoutCameraPan() {
        val detector = ViewportTapDetector(touchSlopPx = 20f, tapMaxDurationMs = 300L)
        detector.onDown(x = 200f, y = 300f, eventTimeMs = 1_000L)

        // Small finger micro-jitter inside touchSlopPx must not pan camera or cancel tap.
        val jitter1 = detector.onMove(x = 206f, y = 305f, pointerCount = 1)
        assertFalse(jitter1.isDragging)
        assertEquals(0f, jitter1.panDx, 0f)
        assertEquals(0f, jitter1.panDy, 0f)

        val jitter2 = detector.onMove(x = 210f, y = 308f, pointerCount = 1)
        assertFalse(jitter2.isDragging)
        assertEquals(0f, jitter2.panDx, 0f)
        assertEquals(0f, jitter2.panDy, 0f)

        assertTrue(detector.onUp(x = 210f, y = 308f, eventTimeMs = 1_140L))
    }

    @Test
    fun cameraDragPastSlopPansSmoothlyAndNeverFiresTap() {
        val detector = ViewportTapDetector(touchSlopPx = 20f, tapMaxDurationMs = 300L)
        detector.onDown(x = 100f, y = 100f, eventTimeMs = 2_000L)

        // Cross slop (dx = 25 > 20): anchors drag without jumping by 25px on the crossing event.
        val cross = detector.onMove(x = 125f, y = 100f, pointerCount = 1)
        assertTrue(cross.isDragging)
        assertFalse(cross.isPinching)
        assertEquals(0f, cross.panDx, 0f)
        assertEquals(0f, cross.panDy, 0f)

        // Next move emits exact incremental delta.
        val drag = detector.onMove(x = 140f, y = 112f, pointerCount = 1)
        assertTrue(drag.isDragging)
        assertEquals(15f, drag.panDx, 1e-5f)
        assertEquals(12f, drag.panDy, 1e-5f)

        // Even if the user drags back to the original down point within 300ms, it is NOT a tap!
        detector.onMove(x = 100f, y = 100f, pointerCount = 1)
        assertFalse(detector.onUp(x = 100f, y = 100f, eventTimeMs = 2_180L))
    }

    @Test
    fun twoFingerPinchZoomNeverFiresAccidentalTap() {
        val detector = ViewportTapDetector(touchSlopPx = 20f, tapMaxDurationMs = 300L)
        detector.onDown(x = 400f, y = 500f, eventTimeMs = 3_000L)
        detector.onPointerDown(spreadPx = 120f)

        val pinch = detector.onMove(x = 402f, y = 501f, pointerCount = 2, spreadPx = 180f)
        assertTrue(pinch.isDragging)
        assertTrue(pinch.isPinching)
        assertEquals(1.5f, pinch.pinchRatio, 1e-5f)

        detector.onPointerUp(remainingX = 401f, remainingY = 500f)
        // Quick release right at initial coordinates must NEVER fire tap after pinch!
        assertFalse(detector.onUp(x = 401f, y = 500f, eventTimeMs = 3_120L))
    }

    @Test
    fun longPressAndCancelNeverFireTap() {
        val detector = ViewportTapDetector(touchSlopPx = 20f, tapMaxDurationMs = 300L)

        // Long press (> 300ms) with zero movement does not fire tap.
        detector.onDown(x = 50f, y = 50f, eventTimeMs = 5_000L)
        assertFalse(detector.onUp(x = 50f, y = 50f, eventTimeMs = 5_450L))

        // Cancelled gesture does not fire tap.
        detector.onDown(x = 50f, y = 50f, eventTimeMs = 6_000L)
        detector.onCancel()
        assertFalse(detector.onUp(x = 50f, y = 50f, eventTimeMs = 6_050L))
    }

    @Test
    fun pointerDownStartsViewportDragWhenAnotherPointerIsOnComposeControls() {
        val detector = ViewportTapDetector(touchSlopPx = 20f, tapMaxDurationMs = 300L)

        // Pointer 0 is held on Compose joystick; pointer 1 lands on the 3D viewport.
        assertEquals(1, detector.onPointerDown(pointerId = 1, x = 500f, y = 400f, eventTimeMs = 1_000L))

        // Move event contains both pointer 0 (joystick) and pointer 1 (viewport).
        // Detector must ONLY track owned pointer 1 and never latch pinch-zoom.
        val cross = detector.onPointersMove { pid ->
            when (pid) {
                1 -> 530f to 400f
                else -> null
            }
        }
        assertTrue(cross.isDragging)
        assertFalse(cross.isPinching)
        assertEquals(0f, cross.panDx, 0f)

        val drag = detector.onPointersMove { pid ->
            when (pid) {
                1 -> 555f to 415f
                else -> null
            }
        }
        assertTrue(drag.isDragging)
        assertFalse(drag.isPinching)
        assertEquals(25f, drag.panDx, 1e-5f)
        assertEquals(15f, drag.panDy, 1e-5f)

        // Unowned pointer 0 lifting must NOT cancel or end viewport pointer 1's drag.
        assertFalse(detector.onPointerUp(pointerId = 0, x = 80f, y = 700f, eventTimeMs = 1_100L))
        assertEquals(1, detector.ownedPointerCount)

        val dragAfterJoystickUp = detector.onPointersMove { pid ->
            when (pid) {
                1 -> 570f to 420f
                else -> null
            }
        }
        assertTrue(dragAfterJoystickUp.isDragging)
        assertFalse(dragAfterJoystickUp.isPinching)
        assertEquals(15f, dragAfterJoystickUp.panDx, 1e-5f)
        assertEquals(5f, dragAfterJoystickUp.panDy, 1e-5f)

        assertFalse(detector.onPointerUp(pointerId = 1, x = 570f, y = 420f, eventTimeMs = 1_150L))
        assertEquals(0, detector.ownedPointerCount)
    }

    @Test
    fun twoViewportOwnedPointersPinchAndHandOffCleanlyOnLift() {
        val detector = ViewportTapDetector(touchSlopPx = 20f, tapMaxDurationMs = 300L)

        assertEquals(1, detector.onPointerDown(pointerId = 2, x = 300f, y = 300f, eventTimeMs = 2_000L))
        assertEquals(2, detector.onPointerDown(pointerId = 5, x = 400f, y = 300f, eventTimeMs = 2_010L))

        val pinch = detector.onPointersMove { pid ->
            when (pid) {
                2 -> 250f to 300f
                5 -> 450f to 300f
                else -> null
            }
        }
        assertTrue(pinch.isPinching)
        assertEquals(2.0f, pinch.pinchRatio, 1e-5f)

        // Lift primary pointer 2; remaining pointer 5 stays anchored with no jump.
        detector.updateOwnedPointer(5, 450f, 300f)
        assertFalse(detector.onPointerUp(pointerId = 2, x = 250f, y = 300f, eventTimeMs = 2_050L))
        assertEquals(1, detector.ownedPointerCount)

        val handoffDrag = detector.onPointersMove { pid ->
            if (pid == 5) 462f to 308f else null
        }
        assertTrue(handoffDrag.isDragging)
        assertFalse(handoffDrag.isPinching)
        assertEquals(12f, handoffDrag.panDx, 1e-5f)
        assertEquals(8f, handoffDrag.panDy, 1e-5f)

        assertFalse(detector.onPointerUp(pointerId = 5, x = 462f, y = 308f, eventTimeMs = 2_080L))
        assertEquals(0, detector.ownedPointerCount)
    }

    @Test
    fun twoFingerParallelDragEmitsMidpointDeltasWithoutPinchChange() {
        val detector = ViewportTapDetector(touchSlopPx = 20f, tapMaxDurationMs = 300L)

        assertEquals(1, detector.onPointerDown(pointerId = 0, x = 200f, y = 300f, eventTimeMs = 1_000L))
        assertEquals(2, detector.onPointerDown(pointerId = 1, x = 400f, y = 300f, eventTimeMs = 1_010L))

        val pan1 = detector.onPointersMove { pid ->
            when (pid) {
                0 -> 230f to 315f
                1 -> 430f to 315f
                else -> null
            }
        }
        assertTrue(pan1.isDragging)
        assertTrue(pan1.isPinching)
        assertEquals(30f, pan1.panDx, 1e-5f)
        assertEquals(15f, pan1.panDy, 1e-5f)
        assertEquals(1.0f, pan1.pinchRatio, 1e-5f)

        val pan2 = detector.onPointersMove { pid ->
            when (pid) {
                0 -> 210f to 290f
                1 -> 410f to 290f
                else -> null
            }
        }
        assertTrue(pan2.isDragging)
        assertTrue(pan2.isPinching)
        assertEquals(-20f, pan2.panDx, 1e-5f)
        assertEquals(-25f, pan2.panDy, 1e-5f)
        assertEquals(1.0f, pan2.pinchRatio, 1e-5f)
    }

    @Test
    fun combinedTwoFingerPinchAndPanEmitsBothRatioAndMidpointDeltas() {
        val detector = ViewportTapDetector(touchSlopPx = 20f, tapMaxDurationMs = 300L)

        // Initial midpoint (300, 300), spread 200.
        assertEquals(1, detector.onPointerDown(pointerId = 0, x = 200f, y = 300f, eventTimeMs = 1_000L))
        assertEquals(2, detector.onPointerDown(pointerId = 1, x = 400f, y = 300f, eventTimeMs = 1_010L))

        // Spread expands 200 -> 300 (ratio 1.5), midpoint shifts (300, 300) -> (340, 325) (+40, +25).
        val move = detector.onPointersMove { pid ->
            when (pid) {
                0 -> 190f to 325f
                1 -> 490f to 325f
                else -> null
            }
        }
        assertTrue(move.isDragging)
        assertTrue(move.isPinching)
        assertEquals(1.5f, move.pinchRatio, 1e-5f)
        assertEquals(40f, move.panDx, 1e-5f)
        assertEquals(25f, move.panDy, 1e-5f)
    }

    @Test
    fun thirdPointerHandoffAndMissingPointerCleanupReanchorMidpointWithoutJump() {
        val detector = ViewportTapDetector(touchSlopPx = 20f, tapMaxDurationMs = 300L)

        assertEquals(1, detector.onPointerDown(pointerId = 0, x = 100f, y = 200f, eventTimeMs = 1_000L))
        assertEquals(2, detector.onPointerDown(pointerId = 1, x = 300f, y = 200f, eventTimeMs = 1_010L))
        assertEquals(3, detector.onPointerDown(pointerId = 2, x = 700f, y = 600f, eventTimeMs = 1_020L))

        // Lifting primary pointer 0 switches active pair to (1, 2) and re-anchors midpoint to (500, 400).
        assertFalse(detector.onPointerUp(pointerId = 0, x = 100f, y = 200f, eventTimeMs = 1_030L))
        assertEquals(2, detector.ownedPointerCount)

        val moveAfterLift = detector.onPointersMove { pid ->
            when (pid) {
                1 -> 310f to 205f
                2 -> 710f to 605f
                else -> null
            }
        }
        assertTrue(moveAfterLift.isPinching)
        assertEquals(10f, moveAfterLift.panDx, 1e-5f)
        assertEquals(5f, moveAfterLift.panDy, 1e-5f)
        assertEquals(1.0f, moveAfterLift.pinchRatio, 1e-5f)

        // Add pointer 3, then drop pointer 1 via missing lookup -> re-anchors to (2, 3) with zero jump.
        assertEquals(3, detector.onPointerDown(pointerId = 3, x = 900f, y = 800f, eventTimeMs = 1_040L))
        val missingCleanup = detector.onPointersMove { pid ->
            when (pid) {
                2 -> 720f to 610f
                3 -> 920f to 810f
                else -> null
            }
        }
        assertTrue(missingCleanup.isPinching)
        assertEquals(0f, missingCleanup.panDx, 1e-5f)
        assertEquals(0f, missingCleanup.panDy, 1e-5f)
        assertEquals(1.0f, missingCleanup.pinchRatio, 1e-5f)

        // Subsequent move emits exact delta from the re-anchored (2, 3) midpoint.
        val nextMove = detector.onPointersMove { pid ->
            when (pid) {
                2 -> 735f to 620f
                3 -> 935f to 820f
                else -> null
            }
        }
        assertEquals(15f, nextMove.panDx, 1e-5f)
        assertEquals(10f, nextMove.panDy, 1e-5f)

        // Cancel resets state so a fresh two-finger gesture never carries stale coordinates.
        detector.onCancel()
        assertEquals(1, detector.onPointerDown(pointerId = 10, x = 50f, y = 50f, eventTimeMs = 2_000L))
        assertEquals(2, detector.onPointerDown(pointerId = 11, x = 150f, y = 50f, eventTimeMs = 2_010L))
        val freshMove = detector.onPointersMove { pid ->
            when (pid) {
                10 -> 58f to 54f
                11 -> 158f to 54f
                else -> null
            }
        }
        assertEquals(8f, freshMove.panDx, 1e-5f)
        assertEquals(4f, freshMove.panDy, 1e-5f)
    }

    @Test
    fun doubleTapFiresWithinTimeoutAndSpatialSlopAndResetsOnThirdTap() {
        val detector = ViewportTapDetector(
            touchSlopPx = 20f,
            tapMaxDurationMs = 300L,
            doubleTapTimeoutMs = 300L,
            doubleTapSlopPx = 60f,
        )

        // Tap 1: short single tap at (300, 400).
        assertEquals(1, detector.onPointerDown(pointerId = 0, x = 300f, y = 400f, eventTimeMs = 1_000L))
        assertEquals(
            ViewportTapDetector.TapOutcome.SINGLE_TAP,
            detector.onPointerUpWithOutcome(pointerId = 0, x = 302f, y = 401f, eventTimeMs = 1_080L),
        )

        // Tap 2: lands 180ms later (<= 300ms) and 35px away (<= 60px) -> DOUBLE_TAP.
        assertEquals(1, detector.onPointerDown(pointerId = 0, x = 330f, y = 420f, eventTimeMs = 1_260L))
        assertEquals(
            ViewportTapDetector.TapOutcome.DOUBLE_TAP,
            detector.onPointerUpWithOutcome(pointerId = 0, x = 330f, y = 420f, eventTimeMs = 1_320L),
        )

        // Tap 3: immediate 3rd tap starts fresh as SINGLE_TAP (not a second DOUBLE_TAP).
        assertEquals(1, detector.onPointerDown(pointerId = 0, x = 330f, y = 420f, eventTimeMs = 1_400L))
        assertEquals(
            ViewportTapDetector.TapOutcome.SINGLE_TAP,
            detector.onPointerUpWithOutcome(pointerId = 0, x = 330f, y = 420f, eventTimeMs = 1_450L),
        )
    }

    @Test
    fun doubleTapDoesNotFireOutsideTimeoutOrSpatialSlop() {
        val detector = ViewportTapDetector(
            touchSlopPx = 20f,
            tapMaxDurationMs = 300L,
            doubleTapTimeoutMs = 250L,
            doubleTapSlopPx = 50f,
        )

        // Tap 1 at (200, 200).
        detector.onPointerDown(pointerId = 0, x = 200f, y = 200f, eventTimeMs = 1_000L)
        assertEquals(
            ViewportTapDetector.TapOutcome.SINGLE_TAP,
            detector.onPointerUpWithOutcome(pointerId = 0, x = 200f, y = 200f, eventTimeMs = 1_060L),
        )

        // Tap 2 lands 300ms after Tap 1 lifted (> 250ms timeout) -> SINGLE_TAP.
        detector.onPointerDown(pointerId = 0, x = 205f, y = 205f, eventTimeMs = 1_360L)
        assertEquals(
            ViewportTapDetector.TapOutcome.SINGLE_TAP,
            detector.onPointerUpWithOutcome(pointerId = 0, x = 205f, y = 205f, eventTimeMs = 1_410L),
        )

        // Tap 3 lands within timeout (100ms) but 90px away (> 50px slop) -> SINGLE_TAP.
        detector.onPointerDown(pointerId = 0, x = 295f, y = 205f, eventTimeMs = 1_510L)
        assertEquals(
            ViewportTapDetector.TapOutcome.SINGLE_TAP,
            detector.onPointerUpWithOutcome(pointerId = 0, x = 295f, y = 205f, eventTimeMs = 1_560L),
        )
    }

    @Test
    fun dragPinchLongPressAndCancelClearDoubleTapHistory() {
        val detector = ViewportTapDetector(
            touchSlopPx = 20f,
            tapMaxDurationMs = 300L,
            doubleTapTimeoutMs = 300L,
            doubleTapSlopPx = 80f,
        )

        // Tap 1 -> Drag -> Tap 2 must NOT produce DOUBLE_TAP.
        detector.onPointerDown(pointerId = 0, x = 100f, y = 100f, eventTimeMs = 1_000L)
        assertEquals(
            ViewportTapDetector.TapOutcome.SINGLE_TAP,
            detector.onPointerUpWithOutcome(pointerId = 0, x = 100f, y = 100f, eventTimeMs = 1_050L),
        )
        detector.onPointerDown(pointerId = 0, x = 100f, y = 100f, eventTimeMs = 1_100L)
        detector.onPointersMove { if (it == 0) 140f to 100f else null }
        assertEquals(
            ViewportTapDetector.TapOutcome.NONE,
            detector.onPointerUpWithOutcome(pointerId = 0, x = 140f, y = 100f, eventTimeMs = 1_160L),
        )
        detector.onPointerDown(pointerId = 0, x = 100f, y = 100f, eventTimeMs = 1_200L)
        assertEquals(
            ViewportTapDetector.TapOutcome.SINGLE_TAP,
            detector.onPointerUpWithOutcome(pointerId = 0, x = 100f, y = 100f, eventTimeMs = 1_240L),
        )

        // Cancel clears prior tap history.
        detector.onCancel()
        detector.onPointerDown(pointerId = 0, x = 100f, y = 100f, eventTimeMs = 1_300L)
        assertEquals(
            ViewportTapDetector.TapOutcome.SINGLE_TAP,
            detector.onPointerUpWithOutcome(pointerId = 0, x = 100f, y = 100f, eventTimeMs = 1_340L),
        )
    }
}
