package app.linkpoint.viewer.world.shared

import android.view.MotionEvent
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.PoseBoneGroup
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Ray3
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class ViewportGizmoProjectorTest {

    private val defaultCamera = CameraPose(
        eye = Vec3(0f, -6f, 2f),
        center = Vec3(0f, 0f, 1f),
        up = Vec3(0f, 0f, 1f),
    )

    @Test
    fun projectBuildGizmoWorldAndLocalFramesProjectAllThreeAxes() {
        val rot90Z = Quat(0f, 0f, sin(PI / 4.0).toFloat(), cos(PI / 4.0).toFloat())
        val worldGizmo = ViewportGizmoProjector.projectBuildGizmo(
            pivotWorld = Vec3(0f, 0f, 1f),
            pivotRotation = rot90Z,
            mode = GizmoMode.TRANSLATE,
            coordFrame = GizmoCoordFrame.WORLD,
            snapEnabled = false,
            locked = false,
            pose = defaultCamera,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 256f,
            width = 1080,
            height = 1920,
            density = 2f,
        )
        assertTrue(worldGizmo.active)
        assertEquals(3, worldGizmo.handles.size)
        val worldX = worldGizmo.handles.first { it.axis == GizmoAxis.X }
        assertEquals(1f, worldX.worldAxisDir.x, 1e-4f)
        assertEquals(0f, worldX.worldAxisDir.y, 1e-4f)

        val localGizmo = ViewportGizmoProjector.projectBuildGizmo(
            pivotWorld = Vec3(0f, 0f, 1f),
            pivotRotation = rot90Z,
            mode = GizmoMode.TRANSLATE,
            coordFrame = GizmoCoordFrame.LOCAL,
            snapEnabled = false,
            locked = false,
            pose = defaultCamera,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 256f,
            width = 1080,
            height = 1920,
            density = 2f,
        )
        val localX = localGizmo.handles.first { it.axis == GizmoAxis.X }
        assertEquals(0f, localX.worldAxisDir.x, 1e-4f)
        assertEquals(1f, localX.worldAxisDir.y, 1e-4f)
    }

    @Test
    fun projectBuildGizmoRotateModeGeneratesArcPolylines() {
        val state = ViewportGizmoProjector.projectBuildGizmo(
            pivotWorld = Vec3(0f, 0f, 1f),
            pivotRotation = Quat.IDENTITY,
            mode = GizmoMode.ROTATE,
            coordFrame = GizmoCoordFrame.WORLD,
            snapEnabled = true,
            locked = false,
            pose = defaultCamera,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 256f,
            width = 1080,
            height = 1920,
            density = 2f,
        )
        assertTrue(state.active)
        assertEquals(3, state.handles.size)
        for (handle in state.handles) {
            assertTrue("Rotation handle must contain arc polyline points", handle.arcPoints.size >= 16)
        }
    }

    @Test
    fun projectPoserGizmoEmitsJointPinsAndRotationArcsFromAvatarPose() {
        val avatarPose = AvatarRig.computePose(avatarScaleZ = 1.8f)
        val state = ViewportGizmoProjector.projectPoserGizmo(
            avatarWorldPos = Vec3(0f, 0f, 1f),
            avatarWorldRot = Quat.IDENTITY,
            avatarPose = avatarPose,
            boneGroup = PoseBoneGroup.HEAD_SPINE,
            selectedBoneName = "mHead",
            overriddenBones = setOf("mHead"),
            snapEnabled = false,
            pose = defaultCamera,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 256f,
            width = 1080,
            height = 1920,
            density = 2f,
        )
        assertTrue(state.active)
        assertTrue(state.isPoserMode)
        assertEquals(PoseBoneGroup.HEAD_SPINE.joints.size, state.jointPins.size)
        assertTrue(state.jointPins.first { it.boneName == "mHead" }.selected)
        assertTrue(state.jointPins.first { it.boneName == "mHead" }.hasOverride)
        assertEquals(3, state.handles.size)
        assertTrue(state.handles.all { it.arcPoints.size >= 16 })
    }

    @Test
    fun solveRayAxisParameterRecoversExactTranslationAlongAxis() {
        val pivot = Vec3(10f, 20f, 5f)
        val axisDir = Vec3(1f, 0f, 0f)
        val rayAtStart = Ray3(origin = Vec3(10f, 15f, 5f), dir = Vec3(0f, 1f, 0f))
        val rayAtPlusTwo = Ray3(origin = Vec3(12.5f, 15f, 5f), dir = Vec3(0f, 1f, 0f))

        val t0 = ViewportGizmoProjector.solveRayAxisParameter(rayAtStart, pivot, axisDir)
        val t1 = ViewportGizmoProjector.solveRayAxisParameter(rayAtPlusTwo, pivot, axisDir)

        assertNotNull(t0)
        assertNotNull(t1)
        assertEquals(0f, t0!!, 1e-4f)
        assertEquals(2.5f, t1!!, 1e-4f)
    }

    @Test
    fun solveRayPlaneAngleDegRecoversExactSignedRotationAroundPlaneNormal() {
        val pivot = Vec3(0f, 0f, 0f)
        val normal = Vec3(0f, 0f, 1f)
        val refTangent = Vec3(1f, 0f, 0f)

        val ray0 = Ray3(origin = Vec3(2f, 0f, 5f), dir = Vec3(0f, 0f, -1f))
        val ray90 = Ray3(origin = Vec3(0f, 2f, 5f), dir = Vec3(0f, 0f, -1f))
        val rayNeg45 = Ray3(origin = Vec3(2f, -2f, 5f), dir = Vec3(0f, 0f, -1f))

        assertEquals(0f, ViewportGizmoProjector.solveRayPlaneAngleDeg(ray0, pivot, normal, refTangent)!!, 1e-3f)
        assertEquals(90f, ViewportGizmoProjector.solveRayPlaneAngleDeg(ray90, pivot, normal, refTangent)!!, 1e-3f)
        assertEquals(-45f, ViewportGizmoProjector.solveRayPlaneAngleDeg(rayNeg45, pivot, normal, refTangent)!!, 1e-3f)
        assertEquals(90f, ViewportGizmoProjector.shortestAngleDeltaDeg(170f, -100f), 1e-3f)
    }

    @Test
    fun computeScaleRatioAndApplyAxisScaleRespectBoundsAndSnap() {
        val ratio = ViewportGizmoProjector.computeScaleRatio(deltaMeters = 0.5f, handleLengthMeters = 1.0f)
        assertEquals(1.5f, ratio, 1e-4f)

        val scaled = ViewportGizmoProjector.applyAxisScale(
            baseScale = Vec3(1f, 2f, 3f),
            axis = GizmoAxis.X,
            ratio = ratio,
            snapStep = 0.25f,
        )
        assertEquals(1.5f, scaled.x, 1e-4f)
        assertEquals(2f, scaled.y, 1e-4f)
        assertEquals(3f, scaled.z, 1e-4f)

        val clampedMax = ViewportGizmoProjector.applyAxisScale(
            baseScale = Vec3(50f, 1f, 1f),
            axis = GizmoAxis.X,
            ratio = 2f,
        )
        assertEquals(ViewportGizmoProjector.MAX_PRIM_SCALE_METERS, clampedMax.x, 1e-4f)

        val clampedMin = ViewportGizmoProjector.applyAxisScale(
            baseScale = Vec3(0.02f, 1f, 1f),
            axis = GizmoAxis.X,
            ratio = 0.05f,
        )
        assertEquals(ViewportGizmoProjector.MIN_PRIM_SCALE_METERS, clampedMin.x, 1e-4f)
    }

    @Test
    fun quantizeSnapAndZeroCrossingBehaveDeterministically() {
        val q1 = ViewportGizmoProjector.quantizeSnap(0.38f, 0.25f)
        assertEquals(0.5f, q1.value, 1e-4f)
        assertEquals(2, q1.stepIndex)

        val qZero = ViewportGizmoProjector.quantizeSnap(-0.05f, 0.25f)
        assertEquals(0f, qZero.value, 1e-4f)
        assertEquals(0, qZero.stepIndex)

        assertTrue(ViewportGizmoProjector.crossedZero(-2f, 1f))
        assertTrue(ViewportGizmoProjector.crossedZero(3f, 0f))
        assertFalse(ViewportGizmoProjector.crossedZero(0f, 2f))
        assertFalse(ViewportGizmoProjector.crossedZero(2f, 5f))
    }

    @Test
    fun hitTestEnforcesFinger48dpMinimumAndTighterStylusRadius() {
        val density = 2f
        val fingerRadius = ViewportGizmoProjector.hitRadiusPx(MotionEvent.TOOL_TYPE_FINGER, density)
        val stylusRadius = ViewportGizmoProjector.hitRadiusPx(MotionEvent.TOOL_TYPE_STYLUS, density)
        assertTrue("Finger radius must be >= 48dp", fingerRadius >= 48f * density)
        assertTrue("Stylus radius must be tighter than finger radius", stylusRadius < fingerRadius)

        val state = ViewportGizmoProjector.projectBuildGizmo(
            pivotWorld = Vec3(0f, 0f, 1f),
            pivotRotation = Quat.IDENTITY,
            mode = GizmoMode.TRANSLATE,
            coordFrame = GizmoCoordFrame.WORLD,
            snapEnabled = false,
            locked = false,
            pose = defaultCamera,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 256f,
            width = 1080,
            height = 1920,
            density = density,
        )
        val xHandle = state.handles.first { it.axis == GizmoAxis.X }
        // Point 35dp away from X tip: inside finger 48dp radius, outside stylus 22dp radius.
        val offsetPx = 35f * density
        val fingerHit = ViewportGizmoProjector.hitTestHandle(state, xHandle.tipX + offsetPx, xHandle.tipY, fingerRadius)
        val stylusHit = ViewportGizmoProjector.hitTestHandle(state, xHandle.tipX + offsetPx, xHandle.tipY, stylusRadius)
        val miss = ViewportGizmoProjector.hitTestHandle(state, 10f, 10f, fingerRadius)

        assertEquals(GizmoHandleId.Axis(GizmoAxis.X), fingerHit)
        assertNull(stylusHit)
        assertNull(miss)
    }
}
