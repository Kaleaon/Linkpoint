package app.linkpoint.core

import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.AvatarPoseAnimCompiler
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BonePositionOffset
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.FaceBlendshapeRetargeter
import app.linkpoint.core.scene.FaceCaptureFrame
import app.linkpoint.core.scene.FaceHeadEulerDeg
import app.linkpoint.core.scene.FaceRetargetOptions
import app.linkpoint.core.scene.PoseAnimExportOptions
import app.linkpoint.core.scene.PoseBoneGroup
import app.linkpoint.core.scene.PosePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class FaceBlendshapeRetargeterTest {

    @Test
    fun faceBoneGroupExposesCuratedBentoJointsWithValidMirrorPairs() {
        val faceJoints = PoseBoneGroup.FACE.joints
        assertTrue("Expected curated Bento mFace* joints", faceJoints.size >= 15)
        val byName = faceJoints.associateBy { it.boneName }
        for (joint in faceJoints) {
            assertTrue("Joint ${joint.boneName} must exist in AvatarRig", AvatarRig.JOINT_INDEX.containsKey(joint.boneName))
            joint.mirrorBoneName?.let { mirror ->
                val twin = byName[mirror]
                assertNotNull("Mirror twin $mirror must exist in PoseBoneGroup.FACE", twin)
                assertEquals(joint.boneName, twin!!.mirrorBoneName)
            }
        }
    }

    @Test
    fun smileBrowRaiseWinkAndJawRetargetToBentoRotationsAndPositions() {
        val frame = FaceCaptureFrame(
            blendshapes = mapOf(
                "mouthSmileLeft" to 0.85f,
                "mouthSmileRight" to 0.85f,
                "jawOpen" to 0.6f,
                "browOuterUpLeft" to 0.9f,
                "eyeBlinkRight" to 0.95f,
                "cheekPuff" to 0.5f,
            ),
            headEulerDeg = FaceHeadEulerDeg(pitchDeg = -8f, yawDeg = 14f, rollDeg = 6f),
        )

        val result = FaceBlendshapeRetargeter.retarget(
            frame = frame,
            options = FaceRetargetOptions(mirrorCamera = false, smoothingAlpha = 1f),
        )

        assertTrue(result.activeBlendshapeCount >= 6)
        assertTrue(result.updatedBones.contains("mHead"))
        assertTrue(result.updatedBones.contains("mFaceJaw"))
        assertTrue(result.updatedBones.contains("mFaceLipCornerLeft"))
        assertTrue(result.updatedBones.contains("mFaceLipCornerRight"))
        assertTrue(result.updatedBones.contains("mFaceEyeLidUpperRight"))
        assertTrue(result.updatedBones.contains("mFaceEyebrowOuterLeft"))

        assertEquals(-8f, result.rotations["mHead"]!!.pitchDeg, 0.1f)
        assertEquals(14f, result.rotations["mHead"]!!.yawDeg, 0.1f)
        assertTrue("Jaw should pitch open", (result.rotations["mFaceJaw"]?.pitchDeg ?: 0f) > 10f)
        assertTrue("Left lip corner should lift (+Z)", (result.positions["mFaceLipCornerLeft"]?.z ?: 0f) > 0.004f)
        assertTrue("Right upper eyelid should close (+pitch)", (result.rotations["mFaceEyeLidUpperRight"]?.pitchDeg ?: 0f) > 15f)
        assertTrue("Left outer brow should lift (+Z)", (result.positions["mFaceEyebrowOuterLeft"]?.z ?: 0f) > 0.004f)
    }

    @Test
    fun mirroringFrontCameraSwapsLeftRightFaceJointsAndFlipsHeadYawRoll() {
        val asymmetricFrame = FaceCaptureFrame(
            blendshapes = mapOf(
                "eyeBlinkLeft" to 1.0f,
                "mouthSmileLeft" to 0.9f,
                "browOuterUpRight" to 0.8f,
            ),
            headEulerDeg = FaceHeadEulerDeg(pitchDeg = 5f, yawDeg = 15f, rollDeg = 10f),
        )

        val unmirrored = FaceBlendshapeRetargeter.retarget(
            frame = asymmetricFrame,
            options = FaceRetargetOptions(mirrorCamera = false),
        )
        val mirrored = FaceBlendshapeRetargeter.retarget(
            frame = asymmetricFrame,
            options = FaceRetargetOptions(mirrorCamera = true),
        )

        // Head yaw and roll negate when mirrored; pitch stays the same
        assertEquals(5f, mirrored.rotations["mHead"]!!.pitchDeg, 0.1f)
        assertEquals(-15f, mirrored.rotations["mHead"]!!.yawDeg, 0.1f)
        assertEquals(-10f, mirrored.rotations["mHead"]!!.rollDeg, 0.1f)

        // Left blink becomes right blink when mirrored
        assertTrue((unmirrored.rotations["mFaceEyeLidUpperLeft"]?.pitchDeg ?: 0f) > 15f)
        assertEquals(0f, unmirrored.rotations["mFaceEyeLidUpperRight"]?.pitchDeg ?: 0f, 0.1f)
        assertTrue((mirrored.rotations["mFaceEyeLidUpperRight"]?.pitchDeg ?: 0f) > 15f)
        assertEquals(0f, mirrored.rotations["mFaceEyeLidUpperLeft"]?.pitchDeg ?: 0f, 0.1f)

        // Left smile becomes right smile (with opposite Y lateral sign)
        val unmirroredLeftLip = unmirrored.positions["mFaceLipCornerLeft"]!!
        val mirroredRightLip = mirrored.positions["mFaceLipCornerRight"]!!
        assertEquals(unmirroredLeftLip.x, mirroredRightLip.x, 1e-5f)
        assertEquals(-unmirroredLeftLip.y, mirroredRightLip.y, 1e-5f)
        assertEquals(unmirroredLeftLip.z, mirroredRightLip.z, 1e-5f)
    }

    @Test
    fun extremeBlendshapesAndHeadAnglesAreClampedToSafeBentoBounds() {
        val extreme = FaceCaptureFrame(
            blendshapes = mapOf(
                "jawOpen" to 99f,
                "mouthSmileLeft" to 50f,
                "mouthPucker" to Float.POSITIVE_INFINITY,
                "eyeBlinkLeft" to Float.NaN,
                "browInnerUp" to 10f,
                "cheekPuff" to 10f,
            ),
            headEulerDeg = FaceHeadEulerDeg(pitchDeg = 180f, yawDeg = -200f, rollDeg = 120f),
        )

        val result = FaceBlendshapeRetargeter.retarget(
            frame = extreme,
            options = FaceRetargetOptions(mirrorCamera = false),
        )

        val head = result.rotations["mHead"]!!
        assertEquals(FaceBlendshapeRetargeter.MAX_HEAD_PITCH_DEG, head.pitchDeg, 0.01f)
        assertEquals(-FaceBlendshapeRetargeter.MAX_HEAD_YAW_DEG, head.yawDeg, 0.01f)
        assertEquals(FaceBlendshapeRetargeter.MAX_HEAD_ROLL_DEG, head.rollDeg, 0.01f)

        for ((bone, rot) in result.rotations) {
            if (bone == "mHead") continue
            val maxAllowed = if (bone == "mFaceJaw") {
                FaceBlendshapeRetargeter.MAX_JAW_PITCH_DEG
            } else {
                FaceBlendshapeRetargeter.MAX_FACE_JOINT_ROT_DEG
            }
            assertTrue("$bone pitch out of bounds: ${rot.pitchDeg}", abs(rot.pitchDeg) <= maxAllowed + 0.01f)
            assertTrue("$bone yaw out of bounds: ${rot.yawDeg}", abs(rot.yawDeg) <= maxAllowed + 0.01f)
            assertTrue("$bone roll out of bounds: ${rot.rollDeg}", abs(rot.rollDeg) <= maxAllowed + 0.01f)
        }
        for ((bone, pos) in result.positions) {
            val maxM = FaceBlendshapeRetargeter.MAX_FACE_OFFSET_METERS
            assertTrue("$bone x out of bounds: ${pos.x}", abs(pos.x) <= maxM + 1e-6f)
            assertTrue("$bone y out of bounds: ${pos.y}", abs(pos.y) <= maxM + 1e-6f)
            assertTrue("$bone z out of bounds: ${pos.z}", abs(pos.z) <= maxM + 1e-6f)
        }
    }

    @Test
    fun mergingFaceCapturePreservesExistingBodyJointsAndSupportsTemporalSmoothing() {
        val existingBodyRot = mapOf(
            "mShoulderRight" to BoneRotationDeg(pitchDeg = -20f, yawDeg = 15f, rollDeg = 70f),
            "mElbowRight" to BoneRotationDeg(pitchDeg = -15f, yawDeg = 50f, rollDeg = 25f),
            "mFaceJaw" to BoneRotationDeg(pitchDeg = 0f, yawDeg = 0f, rollDeg = 0f),
        )
        val frame = FaceCaptureFrame(
            blendshapes = mapOf("jawOpen" to 1.0f, "mouthSmileLeft" to 1.0f),
        )

        val smoothed = FaceBlendshapeRetargeter.retarget(
            frame = frame,
            currentRotations = existingBodyRot,
            options = FaceRetargetOptions(mirrorCamera = false, smoothingAlpha = 0.5f),
        )
        val full = FaceBlendshapeRetargeter.retarget(
            frame = frame,
            currentRotations = existingBodyRot,
            options = FaceRetargetOptions(mirrorCamera = false, smoothingAlpha = 1.0f),
        )

        // Body limbs are untouched
        assertEquals(existingBodyRot["mShoulderRight"], smoothed.rotations["mShoulderRight"])
        assertEquals(existingBodyRot["mElbowRight"], smoothed.rotations["mElbowRight"])
        // Smoothed jaw pitch is half of full step from 0
        assertEquals(full.rotations["mFaceJaw"]!!.pitchDeg * 0.5f, smoothed.rotations["mFaceJaw"]!!.pitchDeg, 0.2f)
    }

    @Test
    fun extractHeadEulerDegParsesColumnMajorTransformationMatrix() {
        val yawRad = Math.toRadians(20.0).toFloat()
        val c = cos(yawRad)
        val s = sin(yawRad)
        // Column-major Y rotation matrix
        val mat = floatArrayOf(
            c, 0f, -s, 0f,
            0f, 1f, 0f, 0f,
            s, 0f, c, 0f,
            0f, 0f, 0f, 1f,
        )
        val euler = FaceBlendshapeRetargeter.extractHeadEulerDeg(mat)
        assertEquals(0f, euler.pitchDeg, 0.5f)
        assertEquals(20f, euler.yawDeg, 0.5f)
        assertEquals(0f, euler.rollDeg, 0.5f)
    }

    @Test
    fun legacyPresetJsonWithoutPositionsDeserializesCleanlyAndNewPresetsRoundTripPositions() {
        val legacyJson = """
            [{"id":"legacy1","name":"Classic","rotations":{"mHead":{"pitchDeg":-5.0,"yawDeg":10.0,"rollDeg":0.0}}}]
        """.trimIndent()
        val parsedLegacy = AvatarPoser.parsePresets(legacyJson)
        assertEquals(1, parsedLegacy.size)
        assertEquals("Classic", parsedLegacy.first().name)
        assertTrue(parsedLegacy.first().positions.isEmpty())

        val presetWithFace = PosePreset(
            id = "face1",
            name = "Big Smile",
            rotations = mapOf("mFaceJaw" to BoneRotationDeg(pitchDeg = 12f)),
            positions = mapOf("mFaceLipCornerLeft" to BonePositionOffset(x = -0.003f, y = 0.005f, z = 0.006f)),
            builtIn = false,
        )
        val encoded = AvatarPoser.serializePresets(listOf(presetWithFace))
        val decoded = AvatarPoser.parsePresets(encoded)
        assertEquals(1, decoded.size)
        assertEquals(presetWithFace.positions["mFaceLipCornerLeft"], decoded.first().positions["mFaceLipCornerLeft"])
    }

    @Test
    fun avatarRigComputePoseIntoAppliesBentoPoserPositionOffsets() {
        val neutral = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT)
        val state = AvatarPoseState(
            enabled = true,
            rotations = mapOf("mFaceJaw" to BoneRotationDeg(pitchDeg = 15f)),
            positions = mapOf(
                "mFaceLipCornerLeft" to BonePositionOffset(x = 0.002f, y = 0.005f, z = 0.007f),
                "mFaceEyebrowCenterLeft" to BonePositionOffset(x = 0f, y = 0f, z = 0.006f),
            ),
        )
        val posed = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            poserOverrides = AvatarPoser.toQuaternionMap(state),
            poserPositionOverrides = AvatarPoser.toPositionOffsetMap(state),
        )

        val neutralLip = neutral.jointPosition("mFaceLipCornerLeft")
        val posedLip = posed.jointPosition("mFaceLipCornerLeft")
        val neutralBrow = neutral.jointPosition("mFaceEyebrowCenterLeft")
        val posedBrow = posed.jointPosition("mFaceEyebrowCenterLeft")

        // Lip corner and brow should have moved noticeably in +Z
        assertTrue("Expected lip corner Z offset > 4mm", (posedLip.z - neutralLip.z) > 0.004f)
        assertTrue("Expected brow Z offset > 4mm", (posedBrow.z - neutralBrow.z) > 0.004f)
        // Verify non-facial limb did not move
        assertEquals(neutral.jointPosition("mElbowLeft").z, posed.jointPosition("mElbowLeft").z, 1e-4f)
    }

    @Test
    fun animCompilerEmitsPositionAndRotationTracksAndRoundTripsThroughAnimDecoder() {
        val state = AvatarPoseState(
            enabled = true,
            rotations = mapOf(
                "mHead" to BoneRotationDeg(pitchDeg = -5f, yawDeg = 8f, rollDeg = 3f),
                "mFaceJaw" to BoneRotationDeg(pitchDeg = 14f),
            ),
            positions = mapOf(
                "mFaceLipCornerLeft" to BonePositionOffset(x = -0.003f, y = 0.006f, z = 0.007f),
                "mFaceLipCornerRight" to BonePositionOffset(x = -0.003f, y = -0.006f, z = 0.007f),
                "mFaceForeheadCenter" to BonePositionOffset(x = 0f, y = 0f, z = 0.005f),
            ),
        )

        val compiled = AvatarPoseAnimCompiler.compile(
            state = state,
            options = PoseAnimExportOptions(
                priority = 4,
                loop = true,
                emoteName = "express_smile",
            ),
        )
        val decoded = AnimDecoder.decode(compiled.animBytes)
        assertEquals("express_smile", decoded.emoteName)
        assertEquals(5, decoded.joints.size)

        val lipLeft = decoded.joints.first { it.name == "mFaceLipCornerLeft" }
        assertTrue("Expected position keyframes on mFaceLipCornerLeft", lipLeft.positions.size == 2)
        assertEquals(-0.003f, lipLeft.positions[0].position.x, 0.001f)
        assertEquals(0.006f, lipLeft.positions[0].position.y, 0.001f)
        assertEquals(0.007f, lipLeft.positions[0].position.z, 0.001f)

        val forehead = decoded.joints.first { it.name == "mFaceForeheadCenter" }
        assertTrue("Position-only joint should have empty rotations", forehead.rotations.isEmpty())
        assertEquals(2, forehead.positions.size)
        assertEquals(0.005f, forehead.positions[0].position.z, 0.001f)

        // Verify position-only state also compiles without throwing
        val posOnlyState = AvatarPoseState(
            enabled = true,
            positions = mapOf("mFaceForeheadCenter" to BonePositionOffset(z = 0.005f)),
        )
        assertEquals(1, posOnlyState.activeBoneCount)
        val posOnlyCompiled = AvatarPoseAnimCompiler.compile(posOnlyState)
        assertFalse(posOnlyCompiled.animBytes.isEmpty())
        assertEquals(1, posOnlyCompiled.jointCount)
    }

    @Test
    fun liveStreamSmoothingAlphaProducesSmoothConsecutiveTransitionsAndPreservesBodyBones() {
        val bodyRotations = mapOf(
            "mTorso" to BoneRotationDeg(pitchDeg = 12f, yawDeg = -8f, rollDeg = 4f),
            "mElbowLeft" to BoneRotationDeg(pitchDeg = -30f, yawDeg = 20f, rollDeg = 0f),
        )
        val bodyPositions = mapOf(
            "mPelvis" to BonePositionOffset(x = 0.01f, y = 0f, z = 0.02f),
        )
        val options = FaceRetargetOptions(
            mirrorCamera = false,
            smoothingAlpha = FaceRetargetOptions.LIVE_STREAM_SMOOTHING_ALPHA,
            includeHeadRotation = true,
        )
        val openFrame = FaceCaptureFrame(
            blendshapes = mapOf("jawOpen" to 1.0f, "mouthSmileLeft" to 0.8f),
            headEulerDeg = FaceHeadEulerDeg(pitchDeg = 10f, yawDeg = 20f, rollDeg = 5f),
        )

        val frame1 = FaceBlendshapeRetargeter.retarget(
            frame = openFrame,
            currentRotations = bodyRotations,
            currentPositions = bodyPositions,
            options = options,
        )
        val frame2 = FaceBlendshapeRetargeter.retarget(
            frame = openFrame,
            currentRotations = frame1.rotations,
            currentPositions = frame1.positions,
            options = options,
        )
        val frame3 = FaceBlendshapeRetargeter.retarget(
            frame = openFrame,
            currentRotations = frame2.rotations,
            currentPositions = frame2.positions,
            options = options,
        )

        val alpha = FaceRetargetOptions.LIVE_STREAM_SMOOTHING_ALPHA
        assertEquals(0.4f, alpha, 1e-6f)

        val jaw1 = frame1.rotations["mFaceJaw"]!!.pitchDeg
        val jaw2 = frame2.rotations["mFaceJaw"]!!.pitchDeg
        val jaw3 = frame3.rotations["mFaceJaw"]!!.pitchDeg
        assertEquals(22f * alpha, jaw1, 0.2f)
        assertTrue("Consecutive EMA frames must approach target monotonically", jaw1 < jaw2 && jaw2 < jaw3 && jaw3 < 22f)

        val head1 = frame1.rotations["mHead"]!!.yawDeg
        val head2 = frame2.rotations["mHead"]!!.yawDeg
        assertEquals(20f * alpha, head1, 0.2f)
        assertTrue("Head yaw must converge smoothly", head2 > head1 && head2 < 20f)

        val lip1 = frame1.positions["mFaceLipCornerLeft"]!!.z
        val lip2 = frame2.positions["mFaceLipCornerLeft"]!!.z
        assertTrue("Facial position offsets must converge smoothly", lip1 > 0f && lip2 > lip1)

        // Non-facial body bones remain completely untouched across all live frames
        assertEquals(bodyRotations["mTorso"], frame3.rotations["mTorso"])
        assertEquals(bodyRotations["mElbowLeft"], frame3.rotations["mElbowLeft"])
        assertEquals(bodyPositions["mPelvis"], frame3.positions["mPelvis"])
    }
}
