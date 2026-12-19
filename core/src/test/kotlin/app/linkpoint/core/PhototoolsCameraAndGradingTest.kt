package app.linkpoint.core

import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraBookmarkCodec
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CinematicLook
import app.linkpoint.core.scene.CinematicLookCodec
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.PhotoLookFilter
import app.linkpoint.core.scene.SavedLookPreset
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.scene.ToneMapperCurve
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class PhototoolsCameraAndGradingTest {

    @Test
    fun cameraRollRotatesUpAroundForwardAndStaysOrthogonal() {
        val rig = CameraRig()
        rig.mode = CameraMode.ORBIT
        rig.yaw = 0f
        rig.pitch = 0f
        rig.distance = 6f
        val avatar = Vec3(128f, 128f, 25f)

        // Default 0° roll returns exact Z-up.
        val poseZero = rig.resolveMono(avatar)
        assertEquals(Vec3(0f, 0f, 1f), poseZero.up)

        // +90° roll tilts up vector onto the camera's right vector (for +X forward in Z-up, right = (0, -1, 0)).
        rig.rollDegrees = 90f
        val pose90 = rig.resolveMono(avatar)
        assertEquals(0f, pose90.up.x, 1e-4f)
        assertEquals(-1f, pose90.up.y, 1e-4f)
        assertEquals(0f, pose90.up.z, 1e-4f)

        // -180° and +180° invert the up vector.
        rig.rollDegrees = 180f
        val pose180 = rig.resolveMono(avatar)
        assertEquals(0f, pose180.up.x, 1e-4f)
        assertEquals(0f, pose180.up.y, 1e-4f)
        assertEquals(-1f, pose180.up.z, 1e-4f)

        // Arbitrary tilted portrait angle (+15°) with non-zero pitch stays unit-length and orthogonal to forward.
        rig.yaw = 0.7f
        rig.pitch = 0.25f
        rig.rollDegrees = 15f
        val pose15 = rig.resolveMono(avatar)
        val fwd = pose15.center - pose15.eye
        val fwdLen = sqrt(fwd.x * fwd.x + fwd.y * fwd.y + fwd.z * fwd.z)
        val upLen = sqrt(pose15.up.x * pose15.up.x + pose15.up.y * pose15.up.y + pose15.up.z * pose15.up.z)
        val dot = (fwd.x * pose15.up.x + fwd.y * pose15.up.y + fwd.z * pose15.up.z) / fwdLen
        assertEquals(1f, upLen, 1e-4f)
        assertEquals(0f, dot, 1e-4f)
        assertTrue("15° roll should tilt up away from pure Z-up", abs(pose15.up.z) < 0.99f)
    }

    @Test
    fun cubemapPosesIgnoreRollDegreesToPreventPanoramaSeams() {
        val rig = CameraRig()
        rig.rollDegrees = 42f
        val origin = Vec3(100f, 100f, 30f)
        val faces = rig.cubemapPoses(origin)
        assertEquals(6, faces.size)
        // First 4 horizontal faces must remain strictly Z-up (0° roll).
        for (i in 0 until 4) {
            assertEquals(Vec3(0f, 0f, 1f), faces[i].up)
            assertEquals(90f, faces[i].fovYDegrees, 1e-4f)
        }
        assertEquals(Vec3(-1f, 0f, 0f), faces[4].up)
        assertEquals(Vec3(1f, 0f, 0f), faces[5].up)
    }

    @Test
    fun applyBookmarkRestoresFocusTargetFreeOffsetRollAndWideFov() {
        val rig = CameraRig()
        val focusBookmark = CameraBookmark(
            id = "b-focus",
            name = "Portrait Close (20°, +15°)",
            yaw = 1.2f,
            pitch = 0.15f,
            distance = 3.5f,
            fovDegrees = 20f,
            mode = CameraMode.FOCUS,
            focusTarget = Vec3(130f, 125f, 27.5f),
            freeOffset = Vec3(9f, 9f, 9f),
            rollDegrees = 15f,
        )
        rig.applyBookmark(focusBookmark)
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertEquals(CameraFocusTarget(fallbackPosition = Vec3(130f, 125f, 27.5f)), rig.focusTarget)
        assertEquals(Vec3.ZERO, rig.freeOffset)
        assertEquals(20f, rig.fovDegrees, 1e-4f)
        assertEquals(15f, rig.rollDegrees, 1e-4f)

        val panBookmark = CameraBookmark(
            id = "b-pan",
            name = "Plaza Wide (145°, -12°)",
            yaw = -0.8f,
            pitch = 0.22f,
            distance = 12f,
            fovDegrees = 145f,
            mode = CameraMode.FREE_PAN,
            focusTarget = Vec3(1f, 2f, 3f),
            freeOffset = Vec3(4.5f, -2.25f, 1.75f),
            rollDegrees = -12f,
        )
        rig.applyBookmark(panBookmark)
        assertEquals(CameraMode.FREE_PAN, rig.mode)
        assertNull(rig.focusTarget)
        assertEquals(Vec3(4.5f, -2.25f, 1.75f), rig.freeOffset)
        assertEquals(145f, rig.fovDegrees, 1e-4f)
        assertEquals(-12f, rig.rollDegrees, 1e-4f)

        // Reset Cam resets roll to 0° and FOV to 60°.
        rig.resetToDefault(0.5f)
        assertEquals(0f, rig.rollDegrees, 1e-4f)
        assertEquals(60f, rig.fovDegrees, 1e-4f)
        assertNull(rig.focusTarget)
        assertEquals(Vec3.ZERO, rig.freeOffset)
    }

    @Test
    fun copyFromPreservesRollDegrees() {
        val src = CameraRig().apply {
            fovDegrees = 135f
            rollDegrees = -22.5f
            mode = CameraMode.FOCUS
            focusTarget = CameraFocusTarget(fallbackPosition = Vec3(10f, 20f, 30f))
        }
        val dst = CameraRig()
        dst.copyFrom(src)
        assertEquals(135f, dst.fovDegrees, 1e-4f)
        assertEquals(-22.5f, dst.rollDegrees, 1e-4f)
        assertEquals(CameraFocusTarget(fallbackPosition = Vec3(10f, 20f, 30f)), dst.focusTarget)
    }

    @Test
    fun bookmarkCodecRoundTripsClampsAndCapsMalformedData() {
        val original = listOf(
            CameraBookmark(
                id = "id1",
                name = "Telephoto Portrait",
                yaw = 0.4f,
                pitch = 0.1f,
                distance = 2.8f,
                fovDegrees = 12f,
                mode = CameraMode.FOCUS,
                focusTarget = Vec3(128f, 129f, 26f),
                rollDegrees = 18f,
            ),
            CameraBookmark(
                id = "id2",
                name = "Ultra Wide Pan",
                yaw = -1.1f,
                pitch = 0.3f,
                distance = 14f,
                fovDegrees = 150f,
                mode = CameraMode.FREE_PAN,
                freeOffset = Vec3(2f, -3f, 1.5f),
                rollDegrees = -175f,
            ),
        )
        val encoded = CameraBookmarkCodec.encode(original)
        val decoded = CameraBookmarkCodec.decode(encoded)
        assertEquals(2, decoded.size)
        assertEquals(original[0], decoded[0])
        assertEquals(original[1], decoded[1])

        // Malformed / out-of-range JSON must never crash and must clamp safely.
        assertTrue(CameraBookmarkCodec.decode("{not-json").isEmpty())
        val extreme = """
            [
              {"id":"x","name":"Extreme","yaw":999,"pitch":99,"distance":-50,"fovDegrees":500,"rollDegrees":-999,"mode":"UNKNOWN","focusTarget":{"x":99999,"y":1,"z":2}},
              {"id":"bad","name":"   "}
            ]
        """.trimIndent()
        val parsed = CameraBookmarkCodec.decode(extreme)
        assertEquals(1, parsed.size)
        assertEquals(CameraRig.MAX_FOV_DEGREES, parsed[0].fovDegrees, 1e-4f)
        assertEquals(CameraRig.MIN_ROLL_DEGREES, parsed[0].rollDegrees, 1e-4f)
        assertEquals(CameraRig.MIN_DISTANCE, parsed[0].distance, 1e-4f)
        assertEquals(CameraMode.ORBIT, parsed[0].mode)
        assertNotNull(parsed[0].focusTarget)
        assertEquals(4096f, parsed[0].focusTarget!!.x, 1e-4f)

        // Cap count at MAX_SAVED_BOOKMARKS.
        val oversized = (1..50).map { i ->
            CameraBookmark(id = "id$i", name = "Shot $i", yaw = 0f, pitch = 0.2f, distance = 5f)
        }
        val capped = CameraBookmarkCodec.decode(CameraBookmarkCodec.encode(oversized))
        assertEquals(CameraBookmark.MAX_SAVED_BOOKMARKS, capped.size)
    }

    @Test
    fun cinematicLookResolvesTintAndThreeWayBalanceAndGatesPostProcessing() {
        // Default neutral look keeps post-processing inactive (zero GPU cost when glow is off).
        val neutral = CinematicLook.resolve(CinematicLookSettings.DEFAULT)
        assertFalse(neutral.active)
        val neutralWeights = CinematicLook.threeWayWeights(neutral)
        assertEquals(1f, neutralWeights.shadows[0], 1e-5f)
        assertEquals(0f, neutralWeights.shadows[3], 1e-5f)
        assertEquals(4, neutralWeights.ranges.size)

        // Adjusting only tint activates grading.
        val tinted = CinematicLook.resolve(CinematicLookSettings(tint = -0.15f))
        assertTrue(tinted.active)
        assertEquals(-0.15f, tinted.tint, 1e-5f)

        // Adjusting only 3-way balance activates grading and produces bounded weights.
        val graded = CinematicLook.resolve(
            CinematicLookSettings(
                shadowsBalance = -0.4f,
                midtonesBalance = 0.1f,
                highlightsBalance = 0.5f,
            ),
        )
        assertTrue(graded.active)
        val weights = CinematicLook.threeWayWeights(graded)
        assertTrue("Cool shadows reduce red and boost blue", weights.shadows[0] < 1f && weights.shadows[2] > 1f)
        assertTrue("Warm highlights boost red and reduce blue", weights.highlights[0] > 1f && weights.highlights[2] < 1f)
        assertTrue("Shadow weight negative", weights.shadows[3] < 0f)
        assertTrue("Highlight weight positive", weights.highlights[3] > 0f)
    }

    @Test
    fun cinematicLookCodecRoundTripsClampsAndCapsPresets() {
        val settings = CinematicLookSettings(
            lookFilter = PhotoLookFilter.GOLDEN_FILM,
            toneMapper = ToneMapperCurve.FILMIC,
            exposureEv = 0.35f,
            contrast = 1.15f,
            saturation = 1.2f,
            temperature = 0.26f,
            tint = -0.08f,
            shadowsBalance = -0.12f,
            midtonesBalance = 0.04f,
            highlightsBalance = 0.18f,
            dofEnabled = true,
            dofFocusDistanceMeters = 3.2f,
            dofApertureFStop = 2.0f,
            isolateSelfOnly = true,
            studioBackdrop = StudioBackdropMode.SOFT_SLATE,
        )
        val roundTripped = CinematicLookCodec.decodeSettings(CinematicLookCodec.encodeSettings(settings))
        assertEquals(settings, roundTripped)

        val presets = listOf(SavedLookPreset(id = "p1", name = "My Sunset", settings = settings))
        val decodedPresets = CinematicLookCodec.decodePresets(CinematicLookCodec.encodePresets(presets))
        assertEquals(1, decodedPresets.size)
        assertEquals("My Sunset", decodedPresets[0].name)
        assertEquals(settings, decodedPresets[0].settings)

        // Malformed JSON safely returns defaults/empty list.
        assertEquals(CinematicLookSettings.DEFAULT, CinematicLookCodec.decodeSettings("not-json"))
        assertTrue(CinematicLookCodec.decodePresets("not-json").isEmpty())

        // Out-of-range values are clamped.
        val clamped = CinematicLookCodec.decodeSettings(
            """{"exposureEv":99,"contrast":-5,"saturation":9,"temperature":5,"tint":-5,"shadowsBalance":4,"midtonesBalance":-4,"highlightsBalance":2}""",
        )
        assertEquals(2.0f, clamped.exposureEv, 1e-5f)
        assertEquals(0.4f, clamped.contrast, 1e-5f)
        assertEquals(2.0f, clamped.saturation, 1e-5f)
        assertEquals(1.0f, clamped.temperature, 1e-5f)
        assertEquals(-1.0f, clamped.tint, 1e-5f)
        assertEquals(1.0f, clamped.shadowsBalance, 1e-5f)
        assertEquals(-1.0f, clamped.midtonesBalance, 1e-5f)
        assertEquals(1.0f, clamped.highlightsBalance, 1e-5f)

        // Preset count is capped at MAX_SAVED_LOOK_PRESETS.
        val many = (1..40).map { i -> SavedLookPreset("id$i", "Look $i", settings) }
        assertEquals(
            SavedLookPreset.MAX_SAVED_LOOK_PRESETS,
            CinematicLookCodec.decodePresets(CinematicLookCodec.encodePresets(many)).size,
        )
    }

    @Test
    fun gyroViewfinderMapsYawPitchAndOptionalDutchRollOnlyWhileActive() {
        val rig = CameraRig()
        rig.mode = CameraMode.ORBIT
        rig.yaw = 0.5f
        rig.pitch = 0.3f
        rig.rollDegrees = 5f

        // Inactive rig ignores gyro deltas completely, leaving standard camera pose untouched.
        assertFalse(rig.gyroViewfinderActive)
        rig.applyGyroViewfinderDelta(deltaYawRad = 0.4f, deltaPitchRad = 0.2f, deltaRollDeg = 15f, applyRoll = true)
        assertEquals(0.5f, rig.yaw, 1e-5f)
        assertEquals(0.3f, rig.pitch, 1e-5f)
        assertEquals(5f, rig.rollDegrees, 1e-5f)

        // Activate Gyro Viewfinder: anchor captures (0.5, 0.3, 5°).
        rig.beginGyroViewfinder()
        assertTrue(rig.gyroViewfinderActive)

        // With applyRoll = false, yaw & pitch update (orbit pitch sign is inverted so +deltaPitch looks up),
        // while roll stays at anchor value.
        rig.applyGyroViewfinderDelta(deltaYawRad = 0.25f, deltaPitchRad = 0.15f, deltaRollDeg = 20f, applyRoll = false)
        assertEquals(0.75f, rig.yaw, 1e-5f)
        assertEquals(0.15f, rig.pitch, 1e-5f)
        assertEquals(5f, rig.rollDegrees, 1e-5f)

        // With applyRoll = true, Dutch-angle roll maps relative to anchor and clamps safely.
        rig.applyGyroViewfinderDelta(deltaYawRad = -0.1f, deltaPitchRad = -0.2f, deltaRollDeg = 12f, applyRoll = true)
        assertEquals(0.4f, rig.yaw, 1e-5f)
        assertEquals(0.5f, rig.pitch, 1e-5f)
        assertEquals(17f, rig.rollDegrees, 1e-5f)

        // Mouselook mode uses direct +deltaPitch for looking up.
        rig.mode = CameraMode.MOUSELOOK
        val mouselookAnchorPitch = rig.pitch
        rig.applyGyroViewfinderDelta(deltaYawRad = 0.1f, deltaPitchRad = 0.2f, deltaRollDeg = 0f, applyRoll = false)
        assertEquals(mouselookAnchorPitch + 0.2f, rig.pitch, 1e-5f)

        // Ending Gyro Viewfinder preserves the framed angle and restores standard touch drag behavior.
        val framedYaw = rig.yaw
        val framedPitch = rig.pitch
        val framedRoll = rig.rollDegrees
        rig.endGyroViewfinder()
        assertFalse(rig.gyroViewfinderActive)
        assertEquals(framedYaw, rig.yaw, 1e-5f)
        assertEquals(framedPitch, rig.pitch, 1e-5f)
        assertEquals(framedRoll, rig.rollDegrees, 1e-5f)

        // Standard touch orbit still works normally after Gyro Viewfinder is disabled.
        rig.handleTouchDrag(deltaXPx = -100f, deltaYPx = 0f)
        assertTrue("Standard touch drag must remain active when gyro is disabled", rig.yaw != framedYaw)
    }
}
