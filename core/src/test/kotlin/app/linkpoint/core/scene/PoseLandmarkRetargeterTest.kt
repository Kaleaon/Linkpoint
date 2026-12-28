package app.linkpoint.core.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PoseLandmarkRetargeterTest {

    /**
     * Build a canonical upright T-pose fixture in ML Kit camera coordinates:
     * +X = subject's left, +Y = down, +Z = away from camera (-Z = forward toward camera).
     */
    private fun tPoseLandmarks(visibility: Float = 0.95f): MutableMap<BodyLandmarkType, BodyLandmark3D> = mutableMapOf(
        // Head facing camera (-Z)
        BodyLandmarkType.NOSE to BodyLandmark3D(0.0f, -0.68f, -0.10f, visibility),
        BodyLandmarkType.LEFT_EYE to BodyLandmark3D(0.04f, -0.71f, -0.08f, visibility),
        BodyLandmarkType.RIGHT_EYE to BodyLandmark3D(-0.04f, -0.71f, -0.08f, visibility),
        BodyLandmarkType.LEFT_EAR to BodyLandmark3D(0.08f, -0.68f, 0.0f, visibility),
        BodyLandmarkType.RIGHT_EAR to BodyLandmark3D(-0.08f, -0.68f, 0.0f, visibility),
        // Shoulders & Arms extended horizontally (T-pose: left arm along +X, right arm along -X)
        BodyLandmarkType.LEFT_SHOULDER to BodyLandmark3D(0.18f, -0.50f, 0.0f, visibility),
        BodyLandmarkType.LEFT_ELBOW to BodyLandmark3D(0.45f, -0.50f, 0.0f, visibility),
        BodyLandmarkType.LEFT_WRIST to BodyLandmark3D(0.70f, -0.50f, 0.0f, visibility),
        BodyLandmarkType.LEFT_INDEX to BodyLandmark3D(0.80f, -0.50f, 0.0f, visibility),
        BodyLandmarkType.RIGHT_SHOULDER to BodyLandmark3D(-0.18f, -0.50f, 0.0f, visibility),
        BodyLandmarkType.RIGHT_ELBOW to BodyLandmark3D(-0.45f, -0.50f, 0.0f, visibility),
        BodyLandmarkType.RIGHT_WRIST to BodyLandmark3D(-0.70f, -0.50f, 0.0f, visibility),
        BodyLandmarkType.RIGHT_INDEX to BodyLandmark3D(-0.80f, -0.50f, 0.0f, visibility),
        // Hips & Legs straight down (+Y) with feet pointing forward (-Z)
        BodyLandmarkType.LEFT_HIP to BodyLandmark3D(0.12f, 0.0f, 0.0f, visibility),
        BodyLandmarkType.LEFT_KNEE to BodyLandmark3D(0.12f, 0.45f, 0.0f, visibility),
        BodyLandmarkType.LEFT_ANKLE to BodyLandmark3D(0.12f, 0.90f, 0.0f, visibility),
        BodyLandmarkType.LEFT_FOOT_INDEX to BodyLandmark3D(0.12f, 0.90f, -0.15f, visibility),
        BodyLandmarkType.RIGHT_HIP to BodyLandmark3D(-0.12f, 0.0f, 0.0f, visibility),
        BodyLandmarkType.RIGHT_KNEE to BodyLandmark3D(-0.12f, 0.45f, 0.0f, visibility),
        BodyLandmarkType.RIGHT_ANKLE to BodyLandmark3D(-0.12f, 0.90f, 0.0f, visibility),
        BodyLandmarkType.RIGHT_FOOT_INDEX to BodyLandmark3D(-0.12f, 0.90f, -0.15f, visibility),
    )

    @Test
    fun tPoseLandmarksRetargetToNearZeroRotations() {
        val result = PoseLandmarkRetargeter.retarget(tPoseLandmarks())
        assertTrue("Expected updated bones from T-pose", result.updatedBones.size >= 15)
        assertTrue("Expected high average confidence", result.averageConfidence > 0.9f)

        val expectedZeroBones = listOf(
            "mPelvis",
            "mTorso",
            "mChest",
            "mNeck",
            "mHead",
            "mShoulderLeft",
            "mElbowLeft",
            "mWristLeft",
            "mShoulderRight",
            "mElbowRight",
            "mWristRight",
            "mHipLeft",
            "mKneeLeft",
            "mAnkleLeft",
            "mHipRight",
            "mKneeRight",
            "mAnkleRight",
        )
        for (bone in expectedZeroBones) {
            val rot = result.rotations[bone] ?: BoneRotationDeg.ZERO
            assertTrue("Expected near-zero pitch for $bone (was ${rot.pitchDeg})", abs(rot.pitchDeg) < 2f)
            assertTrue("Expected near-zero yaw for $bone (was ${rot.yawDeg})", abs(rot.yawDeg) < 2f)
            assertTrue("Expected near-zero roll for $bone (was ${rot.rollDeg})", abs(rot.rollDeg) < 2f)
        }
    }

    @Test
    fun raisedArmFixtureMapsShoulderRollIntoExpectedRanges() {
        val lm = tPoseLandmarks()
        // Raise left arm straight up (-Y in ML Kit -> +Z in SL): from rest +Y to +Z is +90 deg roll
        lm[BodyLandmarkType.LEFT_ELBOW] = BodyLandmark3D(0.18f, -0.78f, 0.0f, 0.95f)
        lm[BodyLandmarkType.LEFT_WRIST] = BodyLandmark3D(0.18f, -1.03f, 0.0f, 0.95f)
        lm[BodyLandmarkType.LEFT_INDEX] = BodyLandmark3D(0.18f, -1.13f, 0.0f, 0.95f)

        // Raise right arm straight up (-Y in ML Kit -> +Z in SL): from rest -Y to +Z is -90 deg roll
        lm[BodyLandmarkType.RIGHT_ELBOW] = BodyLandmark3D(-0.18f, -0.78f, 0.0f, 0.95f)
        lm[BodyLandmarkType.RIGHT_WRIST] = BodyLandmark3D(-0.18f, -1.03f, 0.0f, 0.95f)
        lm[BodyLandmarkType.RIGHT_INDEX] = BodyLandmark3D(-0.18f, -1.13f, 0.0f, 0.95f)

        val result = PoseLandmarkRetargeter.retarget(lm)
        val leftShoulder = result.rotations["mShoulderLeft"] ?: BoneRotationDeg.ZERO
        val rightShoulder = result.rotations["mShoulderRight"] ?: BoneRotationDeg.ZERO

        assertTrue(
            "Left shoulder should roll positive (+75..+105 deg) when raised up, was $leftShoulder",
            leftShoulder.rollDeg in 75f..105f,
        )
        assertTrue(
            "Right shoulder should roll negative (-105..-75 deg) when raised up, was $rightShoulder",
            rightShoulder.rollDeg in -105f..-75f,
        )
    }

    @Test
    fun seatedFixtureMapsHipAndKneePitchIntoExpectedRanges() {
        val lm = tPoseLandmarks()
        // Thighs horizontal forward (-Z in ML Kit -> +X in SL), shins straight down (+Y in ML Kit -> -Z in SL)
        lm[BodyLandmarkType.LEFT_KNEE] = BodyLandmark3D(0.12f, 0.0f, -0.45f, 0.95f)
        lm[BodyLandmarkType.LEFT_ANKLE] = BodyLandmark3D(0.12f, 0.45f, -0.45f, 0.95f)
        lm[BodyLandmarkType.LEFT_FOOT_INDEX] = BodyLandmark3D(0.12f, 0.45f, -0.60f, 0.95f)

        lm[BodyLandmarkType.RIGHT_KNEE] = BodyLandmark3D(-0.12f, 0.0f, -0.45f, 0.95f)
        lm[BodyLandmarkType.RIGHT_ANKLE] = BodyLandmark3D(-0.12f, 0.45f, -0.45f, 0.95f)
        lm[BodyLandmarkType.RIGHT_FOOT_INDEX] = BodyLandmark3D(-0.12f, 0.45f, -0.60f, 0.95f)

        val result = PoseLandmarkRetargeter.retarget(lm)
        val leftHip = result.rotations["mHipLeft"] ?: BoneRotationDeg.ZERO
        val leftKnee = result.rotations["mKneeLeft"] ?: BoneRotationDeg.ZERO
        val rightHip = result.rotations["mHipRight"] ?: BoneRotationDeg.ZERO
        val rightKnee = result.rotations["mKneeRight"] ?: BoneRotationDeg.ZERO

        assertTrue("Left hip should pitch forward (-105..-75 deg), was $leftHip", leftHip.pitchDeg in -105f..-75f)
        assertTrue("Left knee should bend back (+75..+105 deg), was $leftKnee", leftKnee.pitchDeg in 75f..105f)
        assertTrue("Right hip should pitch forward (-105..-75 deg), was $rightHip", rightHip.pitchDeg in -105f..-75f)
        assertTrue("Right knee should bend back (+75..+105 deg), was $rightKnee", rightKnee.pitchDeg in 75f..105f)
    }

    @Test
    fun lowConfidenceLandmarksPreserveCurrentRotationsInsteadOfSnapping() {
        val lm = tPoseLandmarks()
        // Mark right arm and right leg landmarks below visibility threshold
        lm[BodyLandmarkType.RIGHT_ELBOW] = BodyLandmark3D(-0.99f, 0.99f, 0.99f, visibility = 0.2f)
        lm[BodyLandmarkType.RIGHT_WRIST] = BodyLandmark3D(-0.99f, 0.99f, 0.99f, visibility = 0.1f)
        lm[BodyLandmarkType.RIGHT_KNEE] = BodyLandmark3D(0.5f, -0.5f, 0.5f, visibility = 0.3f)

        val preservedRightShoulder = BoneRotationDeg(pitchDeg = -22f, yawDeg = 18f, rollDeg = 72f)
        val preservedRightElbow = BoneRotationDeg(pitchDeg = -15f, yawDeg = 55f, rollDeg = 28f)
        val preservedRightHip = BoneRotationDeg(pitchDeg = -30f, yawDeg = 5f, rollDeg = -10f)
        val existing = mapOf(
            "mShoulderRight" to preservedRightShoulder,
            "mElbowRight" to preservedRightElbow,
            "mHipRight" to preservedRightHip,
        )

        val result = PoseLandmarkRetargeter.retarget(
            landmarks = lm,
            currentRotations = existing,
            options = PoseRetargetOptions(minVisibility = 0.5f),
        )

        assertEquals(preservedRightShoulder, result.rotations["mShoulderRight"])
        assertEquals(preservedRightElbow, result.rotations["mElbowRight"])
        assertEquals(preservedRightHip, result.rotations["mHipRight"])
        assertTrue(result.skippedBones.contains("mShoulderRight"))
        assertTrue(result.skippedBones.contains("mElbowRight"))
        assertTrue(result.skippedBones.contains("mHipRight"))
        assertFalse(result.updatedBones.contains("mShoulderRight"))
        assertTrue(result.updatedBones.contains("mShoulderLeft"))
    }
}
