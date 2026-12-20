package app.linkpoint.viewer.world.shared

import android.view.MotionEvent
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PoseBoneGroup
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ui.components.WorldHapticEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ViewportGizmoControllerTest {

    private val camera = CameraPose(
        eye = Vec3(10f, 4f, 2f),
        center = Vec3(10f, 10f, 1f),
        up = Vec3(0f, 0f, 1f),
    )

    private fun updateDefaultFrame(controller: ViewportGizmoController) {
        controller.updateFrame(
            pose = camera,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 256f,
            viewportWidth = 1080,
            viewportHeight = 1920,
            nowNanos = 1_000_000L,
            destroyed = false,
            cubemapPoseOverride = null,
            stereoPreviewEnabled = false,
            lastStereoEyes = null,
        )
    }

    @Test
    fun buildStudioTranslateDragStreamsThrottledUpdatesAndCommitsFinalWithHaptics() {
        val scene = SceneStore()
        val obj = SimObject(
            localId = 42L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(10f, 10f, 1f),
            rotation = Quat.IDENTITY,
            scale = Vec3(1f, 1f, 1f),
        )
        scene.putForTest(obj)

        var nowMs = 1_000L
        val applied = mutableListOf<Triple<List<GizmoBuildTransformUpdate>, Boolean, Map<Long, Vec3>>>()
        val haptics = mutableListOf<WorldHapticEvent>()
        val controller = ViewportGizmoController(
            scene = scene,
            ownLocalIdProvider = { null },
            clockMs = { nowMs },
            networkThrottleMs = 50L,
        )
        controller.setCallbacks(
            ViewportGizmoCallbacks(
                onBuildTransformApply = { updates, isFinal, before -> applied += Triple(updates, isFinal, before) },
                onHapticEvent = { haptics += it },
            ),
        )
        controller.configure(
            ViewportGizmoConfig(
                kind = ViewportGizmoKind.BUILD_STUDIO,
                mode = GizmoMode.TRANSLATE,
                coordFrame = GizmoCoordFrame.WORLD,
                snapEnabled = true,
                gridSnapMeters = 0.25f,
                selectedLocalIds = listOf(42L),
                density = 2f,
            ),
        )
        updateDefaultFrame(controller)

        val state = controller.gizmoState.value
        assertTrue(state.active)
        val xHandle = state.handles.first { it.axis == GizmoAxis.X }

        // Grab X handle.
        assertTrue(controller.onGizmoGrabDown(xHandle.tipX, xHandle.tipY, MotionEvent.TOOL_TYPE_FINGER))
        assertEquals(WorldHapticEvent.GizmoAxisSelect, haptics.first())

        // Drag right along X; first move sends immediately, second move 10ms later is throttled.
        controller.onGizmoGrabMove(xHandle.tipX + 120f, xHandle.tipY)
        nowMs += 10L
        controller.onGizmoGrabMove(xHandle.tipX + 200f, xHandle.tipY)
        assertEquals("Second move within 50ms throttle window should not emit a network update", 1, applied.size)
        assertFalse(applied.first().second)

        // Release always commits final transform with pre-drag beforePositions snapshot.
        nowMs += 10L
        controller.onGizmoGrabUp(xHandle.tipX + 240f, xHandle.tipY)
        assertEquals(2, applied.size)
        val (finalUpdates, isFinal, beforePositions) = applied.last()
        assertTrue(isFinal)
        assertEquals(Vec3(10f, 10f, 1f), beforePositions[42L])
        val movedPos = finalUpdates.first().position!!
        assertTrue("Object should have translated along +X", movedPos.x > 10.2f)
        assertNull(controller.gizmoState.value.activeHandle)
        assertNull(controller.gizmoState.value.deltaLabel)
        assertTrue("Snap crossing should emit GizmoSnapDetent", haptics.any { it is WorldHapticEvent.GizmoSnapDetent })
    }

    @Test
    fun buildStudioLockedObjectRejectsGizmoGrab() {
        val scene = SceneStore()
        scene.putForTest(
            SimObject(
                localId = 99L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3(10f, 10f, 1f),
            ),
        )
        val controller = ViewportGizmoController(scene = scene, ownLocalIdProvider = { null })
        controller.configure(
            ViewportGizmoConfig(
                kind = ViewportGizmoKind.BUILD_STUDIO,
                isObjectLocked = true,
                selectedLocalIds = listOf(99L),
            ),
        )
        updateDefaultFrame(controller)
        val xHandle = controller.gizmoState.value.handles.first { it.axis == GizmoAxis.X }
        assertFalse(controller.onGizmoGrabDown(xHandle.tipX, xHandle.tipY, MotionEvent.TOOL_TYPE_FINGER))
    }

    @Test
    fun poserModeSelectsJointPinAndDragsClampedRotationArc() {
        val scene = SceneStore()
        val avatar = SimObject(
            localId = 7L,
            fullId = UUID.randomUUID(),
            pcode = PCode.AVATAR,
            position = Vec3(10f, 10f, 1f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        scene.putForTest(avatar)

        val selectedBones = mutableListOf<String>()
        val poseDrags = mutableListOf<Triple<String, BoneRotationDeg, Boolean>>()
        val controller = ViewportGizmoController(
            scene = scene,
            ownLocalIdProvider = { 7L },
            avatarPoseProvider = { AvatarRig.computePose(1.8f) },
        )
        controller.setCallbacks(
            ViewportGizmoCallbacks(
                onPoserSelectBone = { selectedBones += it },
                onPoserBoneDrag = { bone, rot, isFinal -> poseDrags += Triple(bone, rot, isFinal) },
            ),
        )
        controller.configure(
            ViewportGizmoConfig(
                kind = ViewportGizmoKind.AVATAR_POSER,
                poserGroup = PoseBoneGroup.HEAD_SPINE,
                selectedBoneName = "mHead",
                avatarPoseState = AvatarPoseState(enabled = true),
                density = 2f,
            ),
        )
        updateDefaultFrame(controller)

        // Tap mChest pin to switch active bone.
        val chestPin = controller.gizmoState.value.jointPins.first { it.boneName == "mChest" }
        assertTrue(controller.onGizmoGrabDown(chestPin.screenX, chestPin.screenY, MotionEvent.TOOL_TYPE_STYLUS))
        assertEquals(listOf("mChest"), selectedBones)

        // Grab an arc point on the newly selected bone and drag, then release.
        val arcHandle = controller.gizmoState.value.handles.first()
        val startPt = arcHandle.arcPoints.first()
        val midPt = arcHandle.arcPoints[arcHandle.arcPoints.size / 4]
        assertTrue(controller.onGizmoGrabDown(startPt.first, startPt.second, MotionEvent.TOOL_TYPE_STYLUS))
        controller.onGizmoGrabMove(midPt.first, midPt.second)
        controller.onGizmoGrabUp(midPt.first, midPt.second)

        assertTrue(poseDrags.any { !it.third })
        assertTrue(poseDrags.last().third)
        val finalRot = poseDrags.last().second
        assertTrue(finalRot.pitchDeg in -120f..120f)
        assertTrue(finalRot.yawDeg in -120f..120f)
        assertTrue(finalRot.rollDeg in -120f..120f)
    }

    @Test
    fun stylusHoverHighlightsHandleAndClearsOnExit() {
        val scene = SceneStore()
        scene.putForTest(
            SimObject(
                localId = 10L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3(10f, 10f, 1f),
            ),
        )
        val controller = ViewportGizmoController(scene = scene, ownLocalIdProvider = { null })
        controller.configure(
            ViewportGizmoConfig(
                kind = ViewportGizmoKind.BUILD_STUDIO,
                selectedLocalIds = listOf(10L),
                density = 2f,
            ),
        )
        updateDefaultFrame(controller)
        val xHandle = controller.gizmoState.value.handles.first { it.axis == GizmoAxis.X }

        val hovered = controller.onStylusHover(MotionEvent.ACTION_HOVER_MOVE, xHandle.tipX, xHandle.tipY)
        assertNotNull(hovered)
        assertEquals(GizmoHandleId.Axis(GizmoAxis.X), controller.gizmoState.value.hoveredHandle)

        val exited = controller.onStylusHover(MotionEvent.ACTION_HOVER_EXIT, xHandle.tipX, xHandle.tipY)
        assertNull(exited)
        assertNull(controller.gizmoState.value.hoveredHandle)
    }
}
