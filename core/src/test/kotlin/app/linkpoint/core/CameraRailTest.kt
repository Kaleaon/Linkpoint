package app.linkpoint.core

import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRail
import app.linkpoint.core.scene.CameraRailCodec
import app.linkpoint.core.scene.CameraRailEasing
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class CameraRailTest {

    private fun bookmark(
        id: String,
        yaw: Float,
        pitch: Float = 0.2f,
        distance: Float = 6f,
        fov: Float = 60f,
        roll: Float = 0f,
        mode: CameraMode = CameraMode.FOCUS,
        focusTarget: Vec3? = Vec3(128f, 128f, 25f),
        freeOffset: Vec3 = Vec3.ZERO,
    ) = CameraBookmark(
        id = id,
        name = "KF_$id",
        yaw = yaw,
        pitch = pitch,
        distance = distance,
        fovDegrees = fov,
        mode = mode,
        focusTarget = focusTarget,
        freeOffset = freeOffset,
        rollDegrees = roll,
    )

    @Test
    fun codecRoundTripsValidRailsAndDropsInvalidOrMalformedPayloads() {
        val valid = CameraRail(
            id = "rail-1",
            name = "Avatar Dolly",
            keyframes = listOf(
                bookmark("1", yaw = 0f, distance = 4f, fov = 50f, roll = -5f),
                bookmark("2", yaw = 1.2f, distance = 8f, fov = 70f, roll = 5f),
                bookmark("3", yaw = -2.4f, distance = 12f, fov = 45f, roll = 0f),
            ),
            durationSeconds = 12f,
            easing = CameraRailEasing.EASE_IN_OUT,
            recordOnPlay = true,
        )
        val tooFewKeyframes = CameraRail(
            id = "rail-bad",
            name = "Single",
            keyframes = listOf(bookmark("1", yaw = 0f)),
        )

        val encoded = CameraRailCodec.encode(listOf(valid, tooFewKeyframes))
        val decoded = CameraRailCodec.decode(encoded)

        assertEquals(1, decoded.size)
        assertEquals("rail-1", decoded[0].id)
        assertEquals("Avatar Dolly", decoded[0].name)
        assertEquals(3, decoded[0].keyframes.size)
        assertEquals(12f, decoded[0].durationSeconds, 1e-3f)
        assertEquals(CameraRailEasing.EASE_IN_OUT, decoded[0].easing)
        assertTrue(decoded[0].recordOnPlay)

        assertTrue(CameraRailCodec.decode(null).isEmpty())
        assertTrue(CameraRailCodec.decode("not valid json").isEmpty())
        assertTrue(CameraRailCodec.decode("{}").isEmpty())
    }

    @Test
    fun playerInterpolatesSmoothlyAcrossYawWrapBoundary() {
        val rig = CameraRig()
        val startYaw = (PI - 0.15).toFloat()
        val endYaw = (-PI + 0.15).toFloat()
        val rail = CameraRail(
            id = "wrap-rail",
            name = "Wrap Sweep",
            keyframes = listOf(
                bookmark("1", yaw = startYaw, distance = 4f, fov = 50f, roll = -10f, focusTarget = Vec3(10f, 20f, 30f)),
                bookmark("2", yaw = endYaw, distance = 10f, fov = 80f, roll = 10f, focusTarget = Vec3(20f, 30f, 40f)),
            ),
            durationSeconds = 2f,
            easing = CameraRailEasing.LINEAR,
        )

        var completedNaturally: Boolean? = null
        assertTrue(rig.startCameraRail(rail) { completedNaturally = it })
        assertTrue(rig.isRailPlaying)

        // Step in small increments and verify yaw stays near ±PI (shortest arc ~0.3 rad total, never crossing 0).
        var prevYaw = startYaw
        repeat(20) {
            assertTrue(rig.stepCameraRail(0.1f))
            val delta = abs(CameraRig.wrapAngle(rig.yaw - prevYaw))
            assertTrue("Yaw jump too large: $delta", delta < 0.25f)
            assertTrue("Shortest-arc yaw across ±PI should not pass through 0 (got ${rig.yaw})", abs(rig.yaw) > 2.5f)
            prevYaw = rig.yaw
        }

        assertFalse(rig.isRailPlaying)
        assertEquals(true, completedNaturally)
        assertEquals(10f, rig.distance, 1e-2f)
        assertEquals(80f, rig.fovDegrees, 1e-2f)
        assertEquals(10f, rig.rollDegrees, 1e-2f)
    }

    @Test
    fun playerEnforcesRlvaDistanceUnlockAndForcedMouselookLimits() {
        val rig = CameraRig()
        rig.applyDistanceLimits(minMeters = 3f, maxMeters = 6f, allowCameraUnlock = false)

        val rail = CameraRail(
            id = "rlva-rail",
            name = "Clamped Sweep",
            keyframes = listOf(
                bookmark("1", yaw = 0f, distance = 1.5f, mode = CameraMode.FOCUS),
                bookmark("2", yaw = 1f, distance = 20f, mode = CameraMode.FREE_PAN),
            ),
            durationSeconds = 2f,
            easing = CameraRailEasing.LINEAR,
        )

        assertTrue(rig.startCameraRail(rail))
        assertTrue(rig.stepCameraRail(0.5f))
        assertEquals("Decoupled mode must be clamped to ORBIT when @camunlock=n", CameraMode.ORBIT, rig.mode)
        assertTrue("Distance must respect @camdistmin/@camdistmax", rig.distance in 3f..6f)

        // Forced mouselook cancels playback immediately.
        rig.applyDistanceLimits(minMeters = null, maxMeters = 0.0f, allowCameraUnlock = false)
        assertFalse("Forced mouselook must cancel active rail immediately", rig.isRailPlaying)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertFalse("Starting a rail while mouselook is forced must be rejected", rig.startCameraRail(rail))
    }

    @Test
    fun manualOrbitPanZoomAndGyroCancelRailImmediately() {
        val rail = CameraRail(
            id = "cancel-rail",
            name = "Cancelable",
            keyframes = listOf(
                bookmark("1", yaw = 0f, distance = 5f),
                bookmark("2", yaw = 1f, distance = 9f),
            ),
            durationSeconds = 4f,
        )

        // Orbit cancels
        val rig1 = CameraRig()
        var completed1: Boolean? = null
        assertTrue(rig1.startCameraRail(rail) { completed1 = it })
        rig1.orbit(0.1f, 0.05f)
        assertFalse(rig1.isRailPlaying)
        assertEquals(false, completed1)

        // Pan cancels
        val rig2 = CameraRig()
        assertTrue(rig2.startCameraRail(rail))
        rig2.pan(0.5f, 0.2f)
        assertFalse(rig2.isRailPlaying)

        // Zoom cancels
        val rig3 = CameraRig()
        assertTrue(rig3.startCameraRail(rail))
        rig3.zoom(1.0f)
        assertFalse(rig3.isRailPlaying)

        // Gyro delta cancels
        val rig4 = CameraRig()
        assertTrue(rig4.startCameraRail(rail))
        rig4.applyGyroDelta(0.05f, 0.02f)
        assertFalse(rig4.isRailPlaying)
    }
}
