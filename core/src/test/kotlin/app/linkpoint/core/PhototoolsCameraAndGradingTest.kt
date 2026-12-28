package app.linkpoint.core

import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraBookmarkCodec
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CinematicLook
import app.linkpoint.core.scene.CinematicLookCodec
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.DofFocusMode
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
        assertTrue(graded.colorGradingActive)
        val weights = CinematicLook.threeWayWeights(graded)
        assertTrue("Cool shadows reduce red and boost blue", weights.shadows[0] < 1f && weights.shadows[2] > 1f)
        assertTrue("Warm highlights boost red and reduce blue", weights.highlights[0] > 1f && weights.highlights[2] < 1f)
        assertTrue("Shadow weight negative", weights.shadows[3] < 0f)
        assertTrue("Highlight weight positive", weights.highlights[3] > 0f)
    }

    @Test
    fun dofAloneKeepsColorGradingInactiveWhilePreservingActivePostFlag() {
        val dofOnly = CinematicLook.resolve(
            CinematicLookSettings(
                dofEnabled = true,
                dofFocusDistanceMeters = 8.5f,
                dofApertureFStop = 2.0f,
            ),
        )
        assertTrue("DoF still requires post-processing", dofOnly.active)
        assertFalse("DoF alone must not mark colorGradingActive", dofOnly.colorGradingActive)

        val withFilter = CinematicLook.resolve(
            CinematicLookSettings(
                dofEnabled = true,
                lookFilter = PhotoLookFilter.GOLDEN_FILM,
            ),
        )
        assertTrue(withFilter.active)
        assertTrue(withFilter.colorGradingActive)

        val withToneMapper = CinematicLook.resolve(
            CinematicLookSettings(
                dofEnabled = true,
                toneMapper = ToneMapperCurve.FILMIC,
            ),
        )
        assertTrue(withToneMapper.active)
        assertTrue(withToneMapper.colorGradingActive)

        val withExposure = CinematicLook.resolve(
            CinematicLookSettings(
                dofEnabled = true,
                exposureEv = 0.25f,
            ),
        )
        assertTrue(withExposure.active)
        assertTrue(withExposure.colorGradingActive)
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

    @Test
    fun vignetteAloneActivatesColorGradingAndClampsFeatherFloor() {
        val vignetteOnly = CinematicLook.resolve(
            CinematicLookSettings(
                vignetteEnabled = true,
                vignetteMidPoint = 0.65f,
                vignetteRoundness = 0.4f,
                vignetteFeather = 0.0f,
            ),
        )
        assertTrue("Vignette must activate post-processing", vignetteOnly.active)
        assertTrue("Vignette alone must activate colorGradingActive so post-processing stays enabled", vignetteOnly.colorGradingActive)
        assertTrue(vignetteOnly.vignetteEnabled)
        assertEquals(0.65f, vignetteOnly.vignetteMidPoint, 1e-5f)
        assertEquals(0.4f, vignetteOnly.vignetteRoundness, 1e-5f)
        assertEquals(0.05f, vignetteOnly.vignetteFeather, 1e-5f)

        val nonFinite = CinematicLookSettings(
            vignetteEnabled = true,
            vignetteMidPoint = Float.NaN,
            vignetteRoundness = Float.POSITIVE_INFINITY,
            vignetteFeather = Float.NEGATIVE_INFINITY,
        ).sanitized()
        assertEquals(0.5f, nonFinite.vignetteMidPoint, 1e-5f)
        assertEquals(0.5f, nonFinite.vignetteRoundness, 1e-5f)
        assertEquals(0.5f, nonFinite.vignetteFeather, 1e-5f)
    }

    @Test
    fun cinematicLookCodecRoundTripsVignetteAndDecodesLegacyPresetsToDisabledDefaults() {
        val withVignette = CinematicLookSettings(
            vignetteEnabled = true,
            vignetteMidPoint = 0.35f,
            vignetteRoundness = 0.8f,
            vignetteFeather = 0.25f,
        )
        val roundTripped = CinematicLookCodec.decodeSettings(CinematicLookCodec.encodeSettings(withVignette))
        assertEquals(withVignette, roundTripped)

        // Legacy preset JSON without vignette keys must decode cleanly to disabled defaults.
        val legacyJson = """{"lookFilter":"GOLDEN_FILM","toneMapper":"ACES","exposureEv":0.2,"dofEnabled":true}"""
        val decodedLegacy = CinematicLookCodec.decodeSettings(legacyJson)
        assertEquals(PhotoLookFilter.GOLDEN_FILM, decodedLegacy.lookFilter)
        assertEquals(ToneMapperCurve.ACES, decodedLegacy.toneMapper)
        assertTrue(decodedLegacy.dofEnabled)
        assertFalse(decodedLegacy.vignetteEnabled)
        assertEquals(0.5f, decodedLegacy.vignetteMidPoint, 1e-5f)
        assertEquals(0.5f, decodedLegacy.vignetteRoundness, 1e-5f)
        assertEquals(0.5f, decodedLegacy.vignetteFeather, 1e-5f)

        // Out-of-range vignette values are clamped on decode.
        val clamped = CinematicLookCodec.decodeSettings(
            """{"vignetteEnabled":true,"vignetteMidPoint":2.0,"vignetteRoundness":-1.0,"vignetteFeather":0.01}""",
        )
        assertTrue(clamped.vignetteEnabled)
        assertEquals(1.0f, clamped.vignetteMidPoint, 1e-5f)
        assertEquals(0.0f, clamped.vignetteRoundness, 1e-5f)
        assertEquals(0.05f, clamped.vignetteFeather, 1e-5f)
    }

    @Test
    fun bloomAnamorphismLensFlareAndModernToneMappersRoundTripClampAndPreserveLegacyDefaults() {
        for (curve in listOf(
            ToneMapperCurve.AGX,
            ToneMapperCurve.AGX_PUNCHY,
            ToneMapperCurve.AGX_GOLDEN,
            ToneMapperCurve.PBR_NEUTRAL,
        )) {
            val settings = CinematicLookSettings(
                toneMapper = curve,
                bloomAnamorphism = 2.25f,
                bloomLensFlare = true,
            )
            val roundTripped = CinematicLookCodec.decodeSettings(CinematicLookCodec.encodeSettings(settings))
            assertEquals(settings, roundTripped)
            val resolved = CinematicLook.resolve(roundTripped)
            assertEquals(curve, resolved.toneMapper)
            assertTrue("Non-neutral tone mapper $curve must activate colorGradingActive", resolved.colorGradingActive)
            assertEquals(2.25f, resolved.bloomAnamorphism, 1e-5f)
            assertTrue(resolved.bloomLensFlare)
        }

        // Bloom anamorphism/lens flare alone must not flip colorGradingActive on default NEUTRAL look.
        val bloomOptionsOnly = CinematicLook.resolve(
            CinematicLookSettings(
                bloomAnamorphism = 1.75f,
                bloomLensFlare = true,
            ),
        )
        assertFalse(bloomOptionsOnly.colorGradingActive)
        assertEquals(1.75f, bloomOptionsOnly.bloomAnamorphism, 1e-5f)
        assertTrue(bloomOptionsOnly.bloomLensFlare)

        // Non-finite and out-of-range bloomAnamorphism values sanitize safely.
        val nonFinite = CinematicLookSettings(bloomAnamorphism = Float.NaN).sanitized()
        assertEquals(1.0f, nonFinite.bloomAnamorphism, 1e-5f)
        val clampedLow = CinematicLookSettings(bloomAnamorphism = 0.01f).sanitized()
        assertEquals(0.25f, clampedLow.bloomAnamorphism, 1e-5f)
        val clampedHigh = CinematicLookSettings(bloomAnamorphism = 99.0f).sanitized()
        assertEquals(4.0f, clampedHigh.bloomAnamorphism, 1e-5f)

        // Legacy preset JSON without bloomAnamorphism / bloomLensFlare falls back to 1.0f and false.
        val legacyJson = """{"lookFilter":"NEUTRAL","toneMapper":"ACES","exposureEv":0.1}"""
        val decodedLegacy = CinematicLookCodec.decodeSettings(legacyJson)
        assertEquals(1.0f, decodedLegacy.bloomAnamorphism, 1e-5f)
        assertFalse(decodedLegacy.bloomLensFlare)

        // Out-of-range and non-numeric JSON values clamp or fall back safely.
        val decodedClamped = CinematicLookCodec.decodeSettings(
            """{"bloomAnamorphism":10.5,"bloomLensFlare":true}""",
        )
        assertEquals(4.0f, decodedClamped.bloomAnamorphism, 1e-5f)
        assertTrue(decodedClamped.bloomLensFlare)
        val decodedInvalid = CinematicLookCodec.decodeSettings(
            """{"bloomAnamorphism":"NaN","bloomLensFlare":false}""",
        )
        assertEquals(1.0f, decodedInvalid.bloomAnamorphism, 1e-5f)
        assertFalse(decodedInvalid.bloomLensFlare)
    }

    @Test
    fun dofFocusModeDefaultsToAutoSanitizesAndPreservesLegacyJsonPresets() {
        // Default focus mode is AUTO when DoF is enabled.
        val defaultDof = CinematicLookSettings(dofEnabled = true).sanitized()
        assertEquals(DofFocusMode.AUTO, defaultDof.dofFocusMode)
        val resolved = CinematicLook.resolve(defaultDof)
        assertEquals(DofFocusMode.AUTO, resolved.dofFocusMode)

        // All three focus modes round-trip through JSON codec and sanitize non-finite/out-of-range distances.
        for (mode in DofFocusMode.entries) {
            val s = CinematicLookSettings(
                dofEnabled = true,
                dofFocusMode = mode,
                dofFocusDistanceMeters = 7.25f,
            )
            val decoded = CinematicLookCodec.decodeSettings(CinematicLookCodec.encodeSettings(s))
            assertEquals(mode, decoded.dofFocusMode)
            assertEquals(7.25f, decoded.dofFocusDistanceMeters, 1e-4f)
        }

        // Legacy saved settings/presets without dofFocusMode decode safely to AUTO while keeping saved distance.
        val legacyJson = """{"dofEnabled":true,"dofFocusDistanceMeters":6.25,"dofApertureFStop":2.0}"""
        val decodedLegacy = CinematicLookCodec.decodeSettings(legacyJson)
        assertTrue(decodedLegacy.dofEnabled)
        assertEquals(DofFocusMode.AUTO, decodedLegacy.dofFocusMode)
        assertEquals(6.25f, decodedLegacy.dofFocusDistanceMeters, 1e-4f)

        val legacyPresetJson = """[{"id":"legacy-1","name":"Portrait","settings":$legacyJson}]"""
        val decodedPresets = CinematicLookCodec.decodePresets(legacyPresetJson)
        assertEquals(1, decodedPresets.size)
        assertEquals(DofFocusMode.AUTO, decodedPresets[0].settings.dofFocusMode)
        assertEquals(6.25f, decodedPresets[0].settings.dofFocusDistanceMeters, 1e-4f)

        // Unknown focus mode strings fall back safely to AUTO; non-finite distances sanitize to default.
        val unknownMode = CinematicLookCodec.decodeSettings("""{"dofEnabled":true,"dofFocusMode":"FUTURE_MODE"}""")
        assertEquals(DofFocusMode.AUTO, unknownMode.dofFocusMode)
        val nonFinite = CinematicLookSettings(
            dofEnabled = true,
            dofFocusMode = DofFocusMode.MANUAL,
            dofFocusDistanceMeters = Float.NaN,
        ).sanitized()
        assertEquals(DofFocusMode.MANUAL, nonFinite.dofFocusMode)
        assertEquals(CinematicLook.DEFAULT_DOF_FOCUS_DISTANCE_METERS, nonFinite.dofFocusDistanceMeters, 1e-4f)
    }

    @Test
    fun computeAutoFocusDistanceTracksTargetsAndClampsAcrossCameraModes() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val rig = CameraRig()

        // Follow (ORBIT) mode tracks eye-to-orbit-pivot distance across zoom changes.
        rig.mode = CameraMode.ORBIT
        rig.distance = 3.4f
        val orbitPose = rig.resolveMono(avatarPos)
        assertEquals(3.4f, CinematicLook.computeAutoFocusDistanceMeters(orbitPose), 1e-3f)
        rig.zoom(2.6f)
        val zoomedPose = rig.resolveMono(avatarPos)
        assertEquals(6.0f, CinematicLook.computeAutoFocusDistanceMeters(zoomedPose), 1e-3f)

        // Free Orbit (FOCUS) mode tracks eye-to-focus-target distance.
        val targetEntityPos = Vec3(135f, 130f, 27f)
        rig.focusOn(CameraFocusTarget(fallbackPosition = targetEntityPos, localId = 42L), focusDistance = 5.2f)
        val focusPose = rig.resolveMono(avatarPos)
        assertEquals(5.2f, CinematicLook.computeAutoFocusDistanceMeters(focusPose), 1e-3f)

        // Camera Pan (FREE_PAN) mode tracks eye-to-pan-pivot distance.
        rig.enterCameraOnlyPan()
        rig.distance = 8.5f
        rig.pan(deltaRight = 2.0f, deltaUp = 1.0f)
        val panPose = rig.resolveMono(avatarPos)
        assertEquals(8.5f, CinematicLook.computeAutoFocusDistanceMeters(panPose), 1e-3f)

        // Clamping to [0.5, 120] meters and degenerate/non-finite pose fallbacks.
        val nearPose = CameraPose(eye = Vec3(0f, 0f, 0f), center = Vec3(0.1f, 0f, 0f))
        assertEquals(CinematicLook.MIN_DOF_FOCUS_DISTANCE_METERS, CinematicLook.computeAutoFocusDistanceMeters(nearPose), 1e-4f)

        val farPose = CameraPose(eye = Vec3(0f, 0f, 0f), center = Vec3(500f, 0f, 0f))
        assertEquals(CinematicLook.MAX_DOF_FOCUS_DISTANCE_METERS, CinematicLook.computeAutoFocusDistanceMeters(farPose), 1e-4f)

        val degeneratePose = CameraPose(eye = Vec3(10f, 10f, 10f), center = Vec3(10f, 10f, 10f))
        assertEquals(4.5f, CinematicLook.computeAutoFocusDistanceMeters(degeneratePose, fallbackMeters = 4.5f), 1e-4f)

        val nanPose = CameraPose(eye = Vec3(Float.NaN, 0f, 0f), center = Vec3(1f, 0f, 0f))
        assertEquals(3.2f, CinematicLook.computeAutoFocusDistanceMeters(nanPose, fallbackMeters = 3.2f), 1e-4f)
    }

    @Test
    fun resolveLiveDofFocusDistanceRespectsModesAndUpdateThreshold() {
        val autoGrade = CinematicLook.resolve(
            CinematicLookSettings(dofEnabled = true, dofFocusMode = DofFocusMode.AUTO, dofFocusDistanceMeters = 4.0f),
        )
        assertEquals(7.8f, CinematicLook.resolveLiveDofFocusDistanceMeters(autoGrade, 7.8f), 1e-4f)
        assertEquals(4.0f, CinematicLook.resolveLiveDofFocusDistanceMeters(autoGrade, null), 1e-4f)

        val lockedGrade = CinematicLook.resolve(
            CinematicLookSettings(dofEnabled = true, dofFocusMode = DofFocusMode.LOCKED, dofFocusDistanceMeters = 3.4f),
        )
        assertEquals(3.4f, CinematicLook.resolveLiveDofFocusDistanceMeters(lockedGrade, 15.0f), 1e-4f)

        val manualGrade = CinematicLook.resolve(
            CinematicLookSettings(dofEnabled = true, dofFocusMode = DofFocusMode.MANUAL, dofFocusDistanceMeters = 9.5f),
        )
        assertEquals(9.5f, CinematicLook.resolveLiveDofFocusDistanceMeters(manualGrade, 2.0f), 1e-4f)

        // Update threshold suppresses sub-threshold jitter and triggers on first/significant changes.
        assertTrue(CinematicLook.shouldUpdateLiveDofFocusDistance(Float.NaN, 3.4f))
        assertFalse(CinematicLook.shouldUpdateLiveDofFocusDistance(3.4f, 3.405f))
        assertTrue(CinematicLook.shouldUpdateLiveDofFocusDistance(3.4f, 3.42f))
        assertFalse(CinematicLook.shouldUpdateLiveDofFocusDistance(3.4f, Float.NaN))
    }

    @Test
    fun cameraPassthroughBackdropSerializesAndDeserializesRoundTrip() {
        val original = CinematicLookSettings(
            isolateSelfOnly = true,
            studioBackdrop = StudioBackdropMode.CAMERA_PASSTHROUGH,
        )
        assertTrue(original.studioBackdrop.isTransparentPassthrough)
        assertTrue(original.studioBackdrop.overridesWorldSky)
        assertFalse(StudioBackdropMode.WORLD.isTransparentPassthrough)
        assertFalse(StudioBackdropMode.CHROMA_GREEN.isTransparentPassthrough)

        val encoded = CinematicLookCodec.encodeSettings(original)
        assertTrue(encoded.contains("CAMERA_PASSTHROUGH"))
        val decoded = CinematicLookCodec.decodeSettings(encoded)
        assertEquals(StudioBackdropMode.CAMERA_PASSTHROUGH, decoded.studioBackdrop)
        assertTrue(decoded.isolateSelfOnly)
    }

    @Test
    fun cameraRigPassthroughGesturesComposeWithGyroWithoutFightingImu() {
        val rig = CameraRig()
        rig.mode = CameraMode.ORBIT
        rig.yaw = 0.2f
        rig.pitch = 0.3f
        rig.distance = 4.0f
        rig.beginGyroViewfinder()

        // Touch horizontal drag rotates yaw + gyroAnchorYaw and switches to decoupled FOCUS mode.
        rig.adjustPassthroughFraming(deltaYawRad = 0.5f, deltaVerticalMeters = 0.35f)
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertEquals(0.7f, rig.yaw, 1e-4f)
        assertEquals(0.35f, rig.passthroughVerticalOffset, 1e-4f)

        // Subsequent IMU gyro update layers smoothly on top of the new yaw anchor instead of snapping back.
        rig.applyGyroViewfinderDelta(deltaYawRad = 0.15f, deltaPitchRad = 0.1f)
        assertEquals(0.85f, rig.yaw, 1e-4f)

        // Pinch-out enlarges subject (smaller distance) without entering MOUSELOOK.
        rig.scalePassthroughSubject(pinchRatio = 2.0f)
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertEquals(2.0f, rig.distance, 1e-4f)

        // Extreme pinch stays within passthrough tabletop distance clamps.
        rig.scalePassthroughSubject(pinchRatio = 10.0f)
        assertTrue(rig.distance >= CameraRig.MIN_PASSTHROUGH_DISTANCE_METERS)
        assertEquals(CameraMode.FOCUS, rig.mode)

        // Vertical offset shifts resolved orbit anchor Z.
        val avatar = Vec3(128f, 128f, 25f)
        val shiftedPose = rig.resolveMono(avatar)
        rig.recenterPassthroughFraming()
        assertEquals(0f, rig.passthroughVerticalOffset, 1e-4f)
        assertEquals(CameraRig.DEFAULT_PITCH, rig.pitch, 1e-4f)
        assertEquals(0f, rig.rollDegrees, 1e-4f)
        val recenteredPose = rig.resolveMono(avatar)
        assertTrue(shiftedPose.center.z > recenteredPose.center.z + 0.3f)
    }
}
