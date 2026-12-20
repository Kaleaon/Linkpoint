package app.linkpoint.viewer.world

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import app.linkpoint.core.scene.CameraLookPreferences
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ViewportTouchControllerTest {

    private class RecordingView : View(null) {
        var performClickCount = 0

        override fun performClick(): Boolean {
            performClickCount++
            return true
        }
    }

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun pinchZoomRoutesThroughCameraRigZoomAndClampsToMinAndMaxDistance() {
        val rig = CameraRig().apply { distance = 50f }
        val controller = ViewportTouchController(cameraRig = rig, touchSlopPx = 16f)

        controller.handlePointerDown(pointerId = 0, x = 200f, y = 400f, eventTimeMs = 1_000L)
        controller.handlePointerDown(pointerId = 1, x = 400f, y = 400f, eventTimeMs = 1_010L)

        // Pinch together (spread 200 -> 100, ratio 0.5): would push to 100m, must clamp to MAX_DISTANCE (64f).
        controller.handlePointersMove { pid ->
            when (pid) {
                0 -> 250f to 400f
                1 -> 350f to 400f
                else -> null
            }
        }
        assertEquals(CameraRig.MAX_DISTANCE, rig.distance, 1e-4f)
        assertEquals(CameraMode.ORBIT, rig.mode)

        // Spread fingers wide (spread 100 -> 600, ratio 6.0) repeatedly to enter Mouselook via CameraRig.zoom.
        rig.distance = 2.0f
        controller.handlePointersMove { pid ->
            when (pid) {
                0 -> 100f to 400f
                1 -> 500f to 400f
                else -> null
            }
        }
        assertEquals(CameraRig.MIN_DISTANCE, rig.distance, 1e-4f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        // Smooth multi-frame pinch-out while in Mouselook exits back to ORBIT through CameraRig.zoom.
        var spread = 400f
        repeat(8) {
            spread *= 0.94f
            controller.handlePointersMove { pid ->
                when (pid) {
                    0 -> 300f - spread / 2f to 400f
                    1 -> 300f + spread / 2f to 400f
                    else -> null
                }
            }
        }
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertTrue(rig.distance >= CameraRig.MIN_DISTANCE)
    }

    @Test
    fun hudEditModeScalesAndPansHudWithoutMutatingCameraRig() {
        val rig = CameraRig().apply {
            distance = 8.0f
            yaw = 0.5f
        }
        var hudScale = 1.0f
        var hudOffsetX = 0f
        var hudOffsetY = 0f
        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            isHudEditActive = { true },
            onHudPinch = { ratio -> hudScale = (hudScale * ratio).coerceIn(0.4f, 1.9f) },
            onHudPan = { dx, dy, h ->
                val unit = h / 2f
                hudOffsetX = (hudOffsetX - dx / unit).coerceIn(-1.5f, 1.5f)
                hudOffsetY = (hudOffsetY - dy / unit).coerceIn(-1.5f, 1.5f)
            },
        )

        // Single-finger HUD pan leaves camera yaw unchanged.
        controller.handlePointerDown(pointerId = 0, x = 200f, y = 200f, eventTimeMs = 1_000L)
        controller.handlePointersMove(viewHeight = 1000) { if (it == 0) 225f to 200f else null }
        controller.handlePointersMove(viewHeight = 1000) { if (it == 0) 275f to 250f else null }
        assertEquals(0.5f, rig.yaw, 1e-5f)
        assertTrue(hudOffsetX < 0f)
        assertTrue(hudOffsetY < 0f)

        // Two-finger HUD pinch scales HUD within bounds and leaves camera distance unchanged.
        controller.handlePointerDown(pointerId = 1, x = 375f, y = 250f, eventTimeMs = 1_050L)
        controller.handlePointersMove(viewHeight = 1000) { pid ->
            when (pid) {
                0 -> 275f to 250f

                1 -> 575f to 250f

                // spread 100 -> 300 (ratio 3.0 -> clamped to 1.9)
                else -> null
            }
        }
        assertEquals(1.9f, hudScale, 1e-5f)
        assertEquals(8.0f, rig.distance, 1e-5f)
    }

    @Test
    fun performClickIsCalledOnTapAndNotOnDragOrPinchGestures() {
        val rig = CameraRig()
        var fallbackTapCount = 0
        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            tapMaxDurationMs = 300L,
            onFallbackTap = { _, _, _ -> fallbackTapCount++ },
        )
        val view = RecordingView()

        // 1. Short single-finger tap within touch slop invokes performClick().
        controller.handlePointerDown(pointerId = 0, x = 200f, y = 300f, eventTimeMs = 1_000L)
        controller.handlePointersMove { pid -> if (pid == 0) 204f to 303f else null }
        val tapped = controller.finishPointerUp(view, pointerId = 0, x = 204f, y = 303f, eventTimeMs = 1_120L)
        assertTrue("Short single-finger tap must be recognized", tapped)
        assertEquals("performClick() must be called once on tap", 1, view.performClickCount)
        assertEquals("Fallback tap callback must run for non-WorldSurfaceView", 1, fallbackTapCount)

        // 2. Single-finger drag exceeding touch slop must NOT invoke performClick().
        controller.handlePointerDown(pointerId = 0, x = 200f, y = 300f, eventTimeMs = 2_000L)
        controller.handlePointersMove { pid -> if (pid == 0) 240f to 300f else null }
        val dragTapped = controller.finishPointerUp(view, pointerId = 0, x = 240f, y = 300f, eventTimeMs = 2_100L)
        assertFalse("Drag gesture must not be recognized as tap", dragTapped)
        assertEquals("performClick() must not be called on drag", 1, view.performClickCount)
        assertEquals(1, fallbackTapCount)

        // 3. Two-finger pinch gesture must NOT invoke performClick() on either pointer lift.
        controller.handlePointerDown(pointerId = 0, x = 200f, y = 300f, eventTimeMs = 3_000L)
        controller.handlePointerDown(pointerId = 1, x = 400f, y = 300f, eventTimeMs = 3_020L)
        controller.handlePointersMove { pid ->
            when (pid) {
                0 -> 150f to 300f
                1 -> 450f to 300f
                else -> null
            }
        }
        val firstLiftTapped = controller.finishPointerUp(view, pointerId = 1, x = 450f, y = 300f, eventTimeMs = 3_080L)
        val secondLiftTapped = controller.finishPointerUp(view, pointerId = 0, x = 150f, y = 300f, eventTimeMs = 3_120L)
        assertFalse("Secondary pinch lift must not trigger tap", firstLiftTapped)
        assertFalse("Final pinch lift must not trigger tap", secondLiftTapped)
        assertEquals("performClick() must not be called on pinch", 1, view.performClickCount)
        assertEquals(1, fallbackTapCount)
    }

    @Test
    fun bothRenderersUseSharedViewportTouchControllerWithoutDirectDistanceMutation() {
        val filament = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val gles = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val surface = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldSurfaceView.kt")

        assertTrue("WorldRenderer must use shared ViewportTouchController", filament.contains("ViewportTouchController("))
        assertTrue("GlesWorldRenderer must use shared ViewportTouchController", gles.contains("ViewportTouchController("))
        assertFalse("WorldRenderer must not bypass CameraRig.zoom with 1.5f..80f", filament.contains(".coerceIn(1.5f, 80f)"))
        assertFalse("GlesWorldRenderer must not bypass CameraRig.zoom with 1.5f..80f", gles.contains(".coerceIn(1.5f, 80f)"))
        assertTrue(
            "WorldSurfaceView must override performClick() calling super.performClick()",
            surface.contains("override fun performClick(): Boolean") && surface.contains("super.performClick()"),
        )
    }

    @Test
    fun twoFingerParallelDragEntersFreePanAndUpdatesFreeOffsetWithoutTurningYaw() {
        val rig = CameraRig().apply {
            selectMode(CameraMode.ORBIT)
            distance = 10f
            yaw = 0.4f
        }
        val controller = ViewportTouchController(cameraRig = rig, touchSlopPx = 16f)

        controller.handlePointerDown(pointerId = 0, x = 200f, y = 300f, eventTimeMs = 1_000L)
        controller.handlePointerDown(pointerId = 1, x = 400f, y = 300f, eventTimeMs = 1_010L)

        // Small parallel drift inside deadzone does not switch out of ORBIT.
        controller.handlePointersMove { pid ->
            when (pid) {
                0 -> 206f to 304f
                1 -> 406f to 304f
                else -> null
            }
        }
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(0f, rig.freeOffset.x, 1e-5f)
        assertEquals(0f, rig.freeOffset.y, 1e-5f)
        assertEquals(0f, rig.freeOffset.z, 1e-5f)

        // Crossing deadzone engages two-finger pan into FREE_PAN and moves freeOffset.
        controller.handlePointersMove { pid ->
            when (pid) {
                0 -> 246f to 334f
                1 -> 446f to 334f
                else -> null
            }
        }
        assertEquals(CameraMode.FREE_PAN, rig.mode)
        assertEquals(0.4f, rig.yaw, 1e-5f)
        assertTrue(
            "Two-finger horizontal drag must move lateral freeOffset",
            kotlin.math.abs(rig.freeOffset.x) > 1e-3f || kotlin.math.abs(rig.freeOffset.y) > 1e-3f,
        )
        assertTrue("Two-finger vertical drag must move vertical freeOffset", rig.freeOffset.z > 1e-3f)
    }

    @Test
    fun pinchZoomWithSmallMidpointDriftPreservesOrbitAndEntersMouselook() {
        val rig = CameraRig().apply {
            selectMode(CameraMode.ORBIT)
            distance = 2.0f
        }
        val controller = ViewportTouchController(cameraRig = rig, touchSlopPx = 16f)

        // Initial midpoint (300, 400), spread 200.
        controller.handlePointerDown(pointerId = 0, x = 200f, y = 400f, eventTimeMs = 1_000L)
        controller.handlePointerDown(pointerId = 1, x = 400f, y = 400f, eventTimeMs = 1_010L)

        // Spread wide with 5px accidental midpoint drift (inside TWO_FINGER_PAN_DEADZONE_PX).
        controller.handlePointersMove { pid ->
            when (pid) {
                0 -> 105f to 403f
                1 -> 505f to 403f
                else -> null
            }
        }
        assertEquals(CameraRig.MIN_DISTANCE, rig.distance, 1e-4f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(0f, rig.freeOffset.x, 1e-5f)
        assertEquals(0f, rig.freeOffset.y, 1e-5f)
        assertEquals(0f, rig.freeOffset.z, 1e-5f)
    }

    @Test
    fun twoFingerPanInMouselookNeverEntersFreePan() {
        val rig = CameraRig().apply {
            selectMode(CameraMode.MOUSELOOK)
            distance = CameraRig.MIN_DISTANCE
        }
        val controller = ViewportTouchController(cameraRig = rig, touchSlopPx = 16f)

        controller.handlePointerDown(pointerId = 0, x = 200f, y = 300f, eventTimeMs = 1_000L)
        controller.handlePointerDown(pointerId = 1, x = 400f, y = 300f, eventTimeMs = 1_010L)

        // Large parallel two-finger pan while in MOUSELOOK must stay in MOUSELOOK.
        controller.handlePointersMove { pid ->
            when (pid) {
                0 -> 320f to 380f
                1 -> 520f to 380f
                else -> null
            }
        }
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(0f, rig.freeOffset.x, 1e-5f)
        assertEquals(0f, rig.freeOffset.y, 1e-5f)
        assertEquals(0f, rig.freeOffset.z, 1e-5f)
    }

    @Test
    fun hudEditModeIsolatesTwoFingerPanFromCameraRig() {
        val rig = CameraRig().apply {
            selectMode(CameraMode.ORBIT)
            distance = 8.0f
        }
        var pinchCalls = 0
        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            isHudEditActive = { true },
            onHudPinch = { pinchCalls++ },
        )

        controller.handlePointerDown(pointerId = 0, x = 200f, y = 300f, eventTimeMs = 1_000L)
        controller.handlePointerDown(pointerId = 1, x = 400f, y = 300f, eventTimeMs = 1_010L)
        controller.handlePointersMove { pid ->
            when (pid) {
                0 -> 300f to 380f
                1 -> 550f to 380f
                else -> null
            }
        }

        assertEquals(1, pinchCalls)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(8.0f, rig.distance, 1e-5f)
        assertEquals(0f, rig.freeOffset.x, 1e-5f)
        assertEquals(0f, rig.freeOffset.y, 1e-5f)
        assertEquals(0f, rig.freeOffset.z, 1e-5f)
    }

    @Test
    fun thirdPointerHandoffDoesNotJumpCameraFreeOffset() {
        val rig = CameraRig().apply {
            selectMode(CameraMode.ORBIT)
            distance = 10f
            yaw = 0f
        }
        val controller = ViewportTouchController(cameraRig = rig, touchSlopPx = 16f)

        controller.handlePointerDown(pointerId = 0, x = 100f, y = 200f, eventTimeMs = 1_000L)
        controller.handlePointerDown(pointerId = 1, x = 300f, y = 200f, eventTimeMs = 1_010L)

        // Engage pan with pointers (0, 1).
        controller.handlePointersMove { pid ->
            when (pid) {
                0 -> 140f to 220f
                1 -> 340f to 220f
                else -> null
            }
        }
        assertEquals(CameraMode.FREE_PAN, rig.mode)
        val offsetBeforeThird = rig.freeOffset

        // Add pointer 2 far away and lift pointer 0: midpoint re-anchors to (1, 2) with no jump.
        controller.handlePointerDown(pointerId = 2, x = 900f, y = 900f, eventTimeMs = 1_020L)
        controller.handlePointerUp(pointerId = 0, x = 140f, y = 220f, eventTimeMs = 1_030L)

        // Zero-movement frame after handoff leaves freeOffset identical.
        controller.handlePointersMove { pid ->
            when (pid) {
                1 -> 340f to 220f
                2 -> 900f to 900f
                else -> null
            }
        }
        assertEquals(offsetBeforeThird.x, rig.freeOffset.x, 1e-5f)
        assertEquals(offsetBeforeThird.y, rig.freeOffset.y, 1e-5f)
        assertEquals(offsetBeforeThird.z, rig.freeOffset.z, 1e-5f)
    }

    @Test
    fun secondaryPointerHudGrabCancelsActiveViewportDragWithoutCameraJumpOrTap() {
        val rig = CameraRig().apply {
            selectMode(CameraMode.ORBIT)
            distance = 10f
            yaw = 0.25f
        }
        val grabDownCoords = ArrayList<Pair<Float, Float>>()
        val grabMoveCoords = ArrayList<Pair<Float, Float>>()
        val grabUpCoords = ArrayList<Pair<Float, Float>>()
        var grabCancelCount = 0
        var fallbackTapCount = 0

        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            onHudGrabDown = { _, x, y ->
                if (x >= 700f) {
                    grabDownCoords += x to y
                    true
                } else {
                    false
                }
            },
            onHudGrabMove = { _, x, y -> grabMoveCoords += x to y },
            onHudGrabUp = { _, x, y -> grabUpCoords += x to y },
            onHudGrabCancel = { grabCancelCount++ },
            onFallbackTap = { _, _, _ -> fallbackTapCount++ },
        )
        val view = RecordingView()

        // Primary finger starts a 3D viewport drag.
        controller.dispatchDown(view, pointerId = 0, x = 200f, y = 400f, eventTimeMs = 1_000L)
        controller.dispatchMove(view, viewHeight = 900) { pid -> if (pid == 0) 240f to 400f else null }
        controller.dispatchMove(view, viewHeight = 900) { pid -> if (pid == 0) 300f to 400f else null }
        val yawAfterDrag = rig.yaw
        assertTrue("Primary viewport drag must rotate camera", kotlin.math.abs(yawAfterDrag - 0.25f) > 1e-4f)

        // Secondary finger lands on a HUD: starts HUD grab and cancels the active viewport drag.
        controller.dispatchPointerDown(view, pointerId = 1, x = 800f, y = 200f, eventTimeMs = 1_050L)
        assertEquals(listOf(800f to 200f), grabDownCoords)

        // Subsequent moves route exclusively to the HUD grab pointer and leave camera yaw untouched.
        controller.dispatchMove(view, viewHeight = 900) { pid ->
            when (pid) {
                0 -> 450f to 400f
                1 -> 825f to 215f
                else -> null
            }
        }
        assertEquals(listOf(825f to 215f), grabMoveCoords)
        assertEquals(yawAfterDrag, rig.yaw, 1e-5f)

        // Lifting the non-HUD primary finger neither ends the HUD grab nor fires a tap.
        controller.dispatchPointerUp(view, pointerId = 0, x = 450f, y = 400f, eventTimeMs = 1_080L)
        assertTrue(grabUpCoords.isEmpty())
        assertEquals(0, grabCancelCount)
        assertEquals(0, view.performClickCount)
        assertEquals(0, fallbackTapCount)

        // Lifting the HUD grab finger releases the HUD grab cleanly without firing a viewport tap.
        controller.dispatchUp(view, pointerId = 1, x = 830f, y = 220f, eventTimeMs = 1_120L)
        assertEquals(listOf(830f to 220f), grabUpCoords)
        assertEquals(0, grabCancelCount)
        assertEquals(0, view.performClickCount)
        assertEquals(0, fallbackTapCount)
        assertEquals(yawAfterDrag, rig.yaw, 1e-5f)
    }

    @Test
    fun missingHudGrabPointerOnMoveCancelsGrabAndAllowsRecovery() {
        val rig = CameraRig()
        var grabCancelCount = 0
        val grabMoveCoords = ArrayList<Pair<Float, Float>>()
        var fallbackTapCount = 0

        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            onHudGrabDown = { _, x, _ -> x >= 700f },
            onHudGrabMove = { _, x, y -> grabMoveCoords += x to y },
            onHudGrabCancel = { grabCancelCount++ },
            onFallbackTap = { _, _, _ -> fallbackTapCount++ },
        )
        val view = RecordingView()

        // Start HUD grab on pointer 1.
        controller.dispatchDown(view, pointerId = 1, x = 750f, y = 300f, eventTimeMs = 1_000L)

        // Pointer 1 vanishes during ACTION_MOVE (findPointerIndex returns -1 -> lookup returns null).
        controller.dispatchMove(view, viewHeight = 900) { null }
        assertEquals(1, grabCancelCount)
        assertTrue(grabMoveCoords.isEmpty())

        // Subsequent tap outside the HUD works normally once the stale grab is cleared.
        controller.dispatchDown(view, pointerId = 2, x = 200f, y = 300f, eventTimeMs = 2_000L)
        controller.dispatchUp(view, pointerId = 2, x = 202f, y = 301f, eventTimeMs = 2_050L)
        assertEquals(1, view.performClickCount)
        assertEquals(1, fallbackTapCount)
    }

    @Test
    fun mismatchedPointerOnActionUpCancelsHudGrabInsteadOfReleasingAtWrongCoords() {
        val rig = CameraRig()
        var grabUpCount = 0
        var grabCancelCount = 0

        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            onHudGrabDown = { _, _, _ -> true },
            onHudGrabUp = { _, _, _ -> grabUpCount++ },
            onHudGrabCancel = { grabCancelCount++ },
        )
        val view = RecordingView()

        // Start HUD grab on pointer 1, then receive ACTION_UP for a different pointer ID (0).
        controller.dispatchDown(view, pointerId = 1, x = 750f, y = 300f, eventTimeMs = 1_000L)
        controller.dispatchUp(view, pointerId = 0, x = 100f, y = 100f, eventTimeMs = 1_050L)
        assertEquals(0, grabUpCount)
        assertEquals(1, grabCancelCount)
    }

    @Test
    fun stylusPrimarySideButtonOpensContextMenuWithoutOrbitingOrClicking() {
        val rig = CameraRig().apply {
            yaw = 0.25f
            pitch = 0.10f
            distance = 6.0f
        }
        val contextClicks = mutableListOf<Pair<Float, Float>>()
        var fallbackTapCount = 0
        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            onFallbackTap = { _, _, _ -> fallbackTapCount++ },
            onStylusPrimaryButton = { _, x, y ->
                contextClicks += x to y
                true
            },
        )
        val view = RecordingView()

        // Press with TOOL_TYPE_STYLUS + BUTTON_STYLUS_PRIMARY, drag far past touch slop, then release.
        controller.dispatchDown(
            v = view,
            pointerId = 0,
            x = 320f,
            y = 480f,
            eventTimeMs = 1_000L,
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            buttonState = MotionEvent.BUTTON_STYLUS_PRIMARY,
        )
        controller.dispatchMove(view, viewHeight = 1000) { if (it == 0) 460f to 620f else null }
        controller.dispatchUp(view, pointerId = 0, x = 460f, y = 620f, eventTimeMs = 1_060L)

        assertEquals(listOf(320f to 480f), contextClicks)
        assertEquals(0.25f, rig.yaw, 1e-5f)
        assertEquals(0.10f, rig.pitch, 1e-5f)
        assertEquals(6.0f, rig.distance, 1e-5f)
        assertEquals(0, view.performClickCount)
        assertEquals(0, fallbackTapCount)

        // TOOL_TYPE_ERASER + BUTTON_STYLUS_PRIMARY also opens context menu without orbiting.
        controller.dispatchDown(
            v = view,
            pointerId = 1,
            x = 150f,
            y = 220f,
            eventTimeMs = 2_000L,
            toolType = MotionEvent.TOOL_TYPE_ERASER,
            buttonState = MotionEvent.BUTTON_STYLUS_PRIMARY,
        )
        controller.dispatchUp(view, pointerId = 1, x = 150f, y = 220f, eventTimeMs = 2_040L)
        assertEquals(listOf(320f to 480f, 150f to 220f), contextClicks)
        assertEquals(0, view.performClickCount)

        // Normal stylus drag without side button still orbits camera normally.
        controller.dispatchDown(
            v = view,
            pointerId = 2,
            x = 300f,
            y = 300f,
            eventTimeMs = 3_000L,
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
            buttonState = 0,
        )
        controller.dispatchMove(view, viewHeight = 1000) { if (it == 2) 340f to 300f else null }
        controller.dispatchMove(view, viewHeight = 1000) { if (it == 2) 420f to 300f else null }
        controller.dispatchUp(view, pointerId = 2, x = 420f, y = 300f, eventTimeMs = 3_120L)
        assertTrue(rig.yaw != 0.25f)
        assertEquals(2, contextClicks.size)
    }

    @Test
    fun doubleTapDefersAndSuppressesSingleTapPerformClick() {
        val rig = CameraRig()
        var fallbackTapCount = 0
        val doubleTaps = ArrayList<Pair<Float, Float>>()
        val scheduled = ArrayList<Pair<Long, Runnable>>()
        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            tapMaxDurationMs = 300L,
            doubleTapTimeoutMs = 300L,
            doubleTapSlopPx = 80f,
            isDoubleTapEnabled = { true },
            onFallbackTap = { _, _, _ -> fallbackTapCount++ },
            onFallbackDoubleTap = { _, x, y -> doubleTaps += x to y },
            postDelayedAction = { _, delayMs, runnable -> scheduled += delayMs to runnable },
            cancelDelayedAction = { _, runnable -> scheduled.removeAll { it.second === runnable } },
        )
        val view = RecordingView()

        // Tap 1: single-tap confirmation must be deferred, not dispatched immediately.
        controller.dispatchDown(view, pointerId = 0, x = 320f, y = 240f, eventTimeMs = 1_000L)
        controller.dispatchUp(view, pointerId = 0, x = 322f, y = 241f, eventTimeMs = 1_060L)
        assertEquals("First tap must be deferred while double-tap is enabled", 0, view.performClickCount)
        assertEquals(0, fallbackTapCount)
        assertEquals(1, scheduled.size)
        assertEquals(300L, scheduled[0].first)

        // Tap 2 within window: cancels pending single-tap and fires double-tap only.
        controller.dispatchDown(view, pointerId = 0, x = 326f, y = 244f, eventTimeMs = 1_200L)
        assertTrue("Second tap down must cancel pending single-tap runnable", scheduled.isEmpty())
        controller.dispatchUp(view, pointerId = 0, x = 326f, y = 244f, eventTimeMs = 1_250L)
        assertEquals("Single-tap performClick must NEVER fire during double-tap", 0, view.performClickCount)
        assertEquals(0, fallbackTapCount)
        assertEquals(1, doubleTaps.size)
        assertEquals(326f, doubleTaps[0].first, 1e-4f)
        assertEquals(244f, doubleTaps[0].second, 1e-4f)
    }

    @Test
    fun singleTapConfirmsAfterDoubleTapTimeoutAndZeroDelayWhenDisabled() {
        val rig = CameraRig()
        var doubleTapEnabled = true
        var fallbackTapCount = 0
        var doubleTapCount = 0
        val scheduled = ArrayList<Runnable>()
        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            tapMaxDurationMs = 300L,
            doubleTapTimeoutMs = 300L,
            isDoubleTapEnabled = { doubleTapEnabled },
            onFallbackTap = { _, _, _ -> fallbackTapCount++ },
            onFallbackDoubleTap = { _, _, _ -> doubleTapCount++ },
            postDelayedAction = { _, _, runnable -> scheduled += runnable },
            cancelDelayedAction = { _, runnable -> scheduled.removeAll { it === runnable } },
        )
        val view = RecordingView()

        // 1. With double-tap enabled, single tap fires once the timeout expires.
        controller.dispatchDown(view, pointerId = 0, x = 150f, y = 250f, eventTimeMs = 1_000L)
        controller.dispatchUp(view, pointerId = 0, x = 150f, y = 250f, eventTimeMs = 1_050L)
        assertEquals(0, view.performClickCount)
        assertEquals(1, scheduled.size)
        scheduled.removeAt(0).run()
        assertEquals(1, view.performClickCount)
        assertEquals(1, fallbackTapCount)
        assertEquals(0, doubleTapCount)

        // 2. With double-tap disabled (DoubleTapLandAction.NONE), single tap fires immediately with zero delay.
        doubleTapEnabled = false
        controller.dispatchDown(view, pointerId = 0, x = 150f, y = 250f, eventTimeMs = 1_120L)
        controller.dispatchUp(view, pointerId = 0, x = 150f, y = 250f, eventTimeMs = 1_160L)
        assertTrue("No delayed runnable should be posted when double-tap is disabled", scheduled.isEmpty())
        assertEquals(2, view.performClickCount)
        assertEquals(2, fallbackTapCount)
        assertEquals(0, doubleTapCount)
    }

    @Test
    fun hudGrabBypassesDoubleTapDeferralAndCancelClearsPendingSingleTap() {
        val rig = CameraRig()
        var hudIntercept = false
        var hudGrabUpCount = 0
        var doubleTapCount = 0
        val scheduled = ArrayList<Runnable>()
        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            doubleTapTimeoutMs = 300L,
            onHudGrabDown = { _, _, _ -> hudIntercept },
            onHudGrabUp = { _, _, _ -> hudGrabUpCount++ },
            isDoubleTapEnabled = { true },
            onFallbackDoubleTap = { _, _, _ -> doubleTapCount++ },
            postDelayedAction = { _, _, runnable -> scheduled += runnable },
            cancelDelayedAction = { _, runnable -> scheduled.removeAll { it === runnable } },
        )
        val view = RecordingView()

        // Single tap on world schedules deferred click; cancel clears it.
        controller.dispatchDown(view, pointerId = 0, x = 200f, y = 200f, eventTimeMs = 1_000L)
        controller.dispatchUp(view, pointerId = 0, x = 200f, y = 200f, eventTimeMs = 1_040L)
        assertEquals(1, scheduled.size)
        controller.dispatchCancel()
        assertTrue("Cancel must clear pending deferred single tap", scheduled.isEmpty())

        // HUD grab bypasses double-tap completely.
        hudIntercept = true
        controller.dispatchDown(view, pointerId = 0, x = 200f, y = 200f, eventTimeMs = 1_100L)
        controller.dispatchUp(view, pointerId = 0, x = 200f, y = 200f, eventTimeMs = 1_140L)
        assertEquals(1, hudGrabUpCount)
        assertTrue(scheduled.isEmpty())
        assertEquals(0, doubleTapCount)
    }

    @Test
    fun gizmoGrabCapturesPointerIdAndFallsThroughToCameraOrbitOnMiss() {
        val rig = CameraRig().apply { yaw = 0.25f }
        var gizmoIntercept = true
        val moveCoords = mutableListOf<Pair<Float, Float>>()
        var lastToolType = -1
        var grabUpCount = 0
        var grabCancelCount = 0
        val controller = ViewportTouchController(
            cameraRig = rig,
            touchSlopPx = 16f,
            onGizmoGrabDown = { _, _, _, toolType ->
                lastToolType = toolType
                gizmoIntercept
            },
            onGizmoGrabMove = { _, x, y -> moveCoords += x to y },
            onGizmoGrabUp = { _, _, _ -> grabUpCount++ },
            onGizmoGrabCancel = { grabCancelCount++ },
        )
        val view = RecordingView()

        // 1. Hit on gizmo claims pointer, forwards toolType & moves without mutating camera yaw, and ignores secondary pointer.
        controller.dispatchDown(
            v = view,
            pointerId = 5,
            x = 300f,
            y = 400f,
            eventTimeMs = 1_000L,
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
        )
        assertTrue(controller.isPointerGestureActive)
        assertEquals(MotionEvent.TOOL_TYPE_STYLUS, lastToolType)
        controller.dispatchPointerDown(view, pointerId = 6, x = 500f, y = 400f, eventTimeMs = 1_010L)
        controller.dispatchMove(view, viewHeight = 1000) { pid ->
            when (pid) {
                5 -> 340f to 410f
                6 -> 540f to 410f
                else -> null
            }
        }
        assertEquals(listOf(340f to 410f), moveCoords)
        assertEquals(0.25f, rig.yaw, 1e-5f)

        // Lifting non-owner pointer does not release gizmo grab; lifting owner releases it.
        controller.dispatchPointerUp(view, pointerId = 6, x = 540f, y = 410f, eventTimeMs = 1_020L)
        assertEquals(0, grabUpCount)
        assertTrue(controller.isPointerGestureActive)
        controller.dispatchUp(view, pointerId = 5, x = 340f, y = 410f, eventTimeMs = 1_030L)
        assertEquals(1, grabUpCount)
        assertFalse(controller.isPointerGestureActive)

        // 2. Cancel during gizmo grab invokes onGizmoGrabCancel cleanly.
        controller.dispatchDown(view, pointerId = 7, x = 300f, y = 400f, eventTimeMs = 2_000L)
        controller.dispatchCancel()
        assertEquals(1, grabCancelCount)
        assertFalse(controller.isPointerGestureActive)

        // 3. Miss on gizmo falls through to normal camera orbit.
        gizmoIntercept = false
        controller.dispatchDown(view, pointerId = 8, x = 100f, y = 100f, eventTimeMs = 3_000L)
        controller.dispatchMove(view, viewHeight = 1000) { if (it == 8) 140f to 100f else null }
        controller.dispatchMove(view, viewHeight = 1000) { if (it == 8) 200f to 100f else null }
        controller.dispatchUp(view, pointerId = 8, x = 200f, y = 100f, eventTimeMs = 3_080L)
        assertTrue("Missed gizmo drag must still orbit the camera", rig.yaw != 0.25f)
        assertEquals(1, grabUpCount)
    }

    @Test
    fun singleFingerTouchDragAndAltPrimaryMouseOrbitApplyLookPreferences() {
        val baseTouchRig = CameraRig().apply {
            yaw = 0f
            pitch = 0.2f
        }
        val invertedTouchRig = CameraRig().apply {
            yaw = 0f
            pitch = 0.2f
            lookPreferences = CameraLookPreferences(sensitivity = 2.0f, invertX = true, invertY = true)
        }
        val baseTouchController = ViewportTouchController(cameraRig = baseTouchRig, touchSlopPx = 8f)
        val invertedTouchController = ViewportTouchController(cameraRig = invertedTouchRig, touchSlopPx = 8f)

        for (controller in listOf(baseTouchController, invertedTouchController)) {
            controller.handlePointerDown(pointerId = 0, x = 200f, y = 200f, eventTimeMs = 1_000L)
            controller.handlePointersMove { pid -> if (pid == 0) 220f to 200f else null }
            controller.handlePointersMove { pid -> if (pid == 0) 260f to 230f else null }
        }

        val baseYawDelta = baseTouchRig.yaw
        val basePitchDelta = baseTouchRig.pitch - 0.2f
        assertTrue(baseYawDelta != 0f)
        assertTrue(basePitchDelta != 0f)
        assertEquals(-baseYawDelta * 2.0f, invertedTouchRig.yaw, 1e-4f)
        assertEquals(-basePitchDelta * 2.0f, invertedTouchRig.pitch - 0.2f, 1e-4f)

        // Desktop Alt+Primary orbit must apply identical sensitivity and X/Y inversion.
        val baseMouseRig = CameraRig().apply {
            yaw = 0f
            pitch = 0.2f
        }
        val invertedMouseRig = CameraRig().apply {
            yaw = 0f
            pitch = 0.2f
            lookPreferences = CameraLookPreferences(sensitivity = 2.0f, invertX = true, invertY = true)
        }
        val baseMouseController = ViewportTouchController(cameraRig = baseMouseRig, touchSlopPx = 8f)
        val invertedMouseController = ViewportTouchController(cameraRig = invertedMouseRig, touchSlopPx = 8f)

        val view = RecordingView()
        for (controller in listOf(baseMouseController, invertedMouseController)) {
            assertTrue(
                controller.dispatchMouseDown(
                    v = view,
                    pointerId = 0,
                    x = 200f,
                    y = 200f,
                    buttonState = MotionEvent.BUTTON_PRIMARY,
                    metaState = KeyEvent.META_ALT_ON,
                ),
            )
            controller.dispatchMouseMove(x = 240f, y = 230f)
        }

        assertEquals(CameraMode.FOCUS, baseMouseRig.mode)
        assertEquals(CameraMode.FOCUS, invertedMouseRig.mode)
        assertEquals(-baseMouseRig.yaw * 2.0f, invertedMouseRig.yaw, 1e-4f)
        assertEquals(-(baseMouseRig.pitch - 0.2f) * 2.0f, invertedMouseRig.pitch - 0.2f, 1e-4f)
    }
}
