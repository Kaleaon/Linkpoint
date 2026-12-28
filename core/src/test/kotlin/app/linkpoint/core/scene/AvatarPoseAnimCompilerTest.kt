package app.linkpoint.core.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AvatarPoseAnimCompilerTest {

    @Test
    fun compilesAll42PoseBoneGroupJointsAndRoundTripsThroughAnimDecoder() {
        val allJoints = PoseBoneGroup.entries.flatMap { it.joints }
        assertEquals(42, allJoints.size)

        val rotations = allJoints.mapIndexed { idx, joint ->
            val sign = if (idx % 2 == 0) 1f else -1f
            joint.boneName to BoneRotationDeg(
                pitchDeg = sign * (8f + (idx % 5) * 6f),
                yawDeg = -sign * (5f + (idx % 4) * 7f),
                rollDeg = sign * (10f + (idx % 6) * 5f),
            )
        }.toMap()

        val state = AvatarPoseState(
            enabled = true,
            rotations = rotations,
            activePresetName = "All 42 Joints",
        )
        val options = PoseAnimExportOptions(
            priority = 5,
            loop = true,
            durationSec = 2.5f,
            easeInSec = 0.4f,
            easeOutSec = 0.25f,
            handPose = AvatarExpressionPoses.HAND_POSE_PEACE_R,
        )

        val compiled = AvatarPoseAnimCompiler.compile(state, options)
        assertEquals(42, compiled.jointCount)
        assertEquals(5, compiled.priority)
        assertTrue(compiled.loop)
        assertEquals(2.5f, compiled.durationSec, 1e-4f)
        assertTrue(compiled.animBytes.isNotEmpty())

        // Verify payload also passes BvhToAnimCompiler.prepareForUpload and AnimDecoder.decode directly
        val prepared = BvhToAnimCompiler.prepareForUpload(compiled.animBytes)
        val decoded = AnimDecoder.decode(prepared)

        assertEquals(1, decoded.version)
        assertEquals(0, decoded.subVersion)
        assertEquals(5, decoded.basePriority)
        assertTrue(decoded.loop)
        assertEquals(2.5f, decoded.duration, 1e-4f)
        assertEquals(0f, decoded.loopInPoint, 1e-4f)
        assertEquals(2.5f, decoded.loopOutPoint, 1e-4f)
        assertEquals(0.4f, decoded.easeInDuration, 1e-4f)
        assertEquals(0.25f, decoded.easeOutDuration, 1e-4f)
        assertEquals(AvatarExpressionPoses.HAND_POSE_PEACE_R, decoded.handPose)
        assertEquals(42, decoded.joints.size)

        val tracksByName = decoded.joints.associateBy { it.name }
        for ((boneName, rotDeg) in rotations) {
            val track = tracksByName[boneName]
            assertTrue("Missing joint track for $boneName", track != null)
            assertEquals(5, track!!.priority)
            assertEquals(2, track.rotations.size)
            assertTrue(track.positions.isEmpty())

            val expectedQ = rotDeg.clamped().toQuat()
            val decodedStart = track.rotations.first().rotation
            val decodedEnd = track.rotations.last().rotation
            // Unit quaternions q and -q represent the same rotation; |dot| should be ~1.0 within U16 quantization
            assertTrue(
                "Start quaternion mismatch for $boneName: expected=$expectedQ decoded=$decodedStart",
                abs(expectedQ.dot(decodedStart)) > 0.9999f,
            )
            assertTrue(
                "End quaternion mismatch for $boneName: expected=$expectedQ decoded=$decodedEnd",
                abs(expectedQ.dot(decodedEnd)) > 0.9999f,
            )
        }
    }

    @Test
    fun respectsNonLoopingAndPriorityBounds() {
        val state = AvatarPoser.applyPreset(AvatarPoser.BUILT_IN_PRESETS.first())
        val options = PoseAnimExportOptions(
            priority = 6,
            loop = false,
            easeInSec = 0f,
            easeOutSec = 0.5f,
            handPose = AvatarExpressionPoses.HAND_POSE_FIST,
        )
        val compiled = AvatarPoseAnimCompiler.compile(state, options)
        val decoded = AnimDecoder.decode(compiled.animBytes)
        assertEquals(6, decoded.basePriority)
        assertFalse(decoded.loop)
        assertEquals(0f, decoded.easeInDuration, 1e-4f)
        assertEquals(0.5f, decoded.easeOutDuration, 1e-4f)
        assertEquals(AvatarExpressionPoses.HAND_POSE_FIST, decoded.handPose)
    }

    @Test
    fun rejectsEmptyPoseAndInvalidExportOptions() {
        assertThrows(IllegalArgumentException::class.java) {
            AvatarPoseAnimCompiler.compile(AvatarPoseState.INACTIVE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AvatarPoseAnimCompiler.compile(
                AvatarPoseState(
                    enabled = true,
                    rotations = mapOf("mHead" to BoneRotationDeg.ZERO),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PoseAnimExportOptions(priority = 7)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PoseAnimExportOptions(priority = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PoseAnimExportOptions(easeInSec = -0.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PoseAnimExportOptions(handPose = AvatarExpressionPoses.NUM_HAND_POSES)
        }
    }

    @Test
    fun rejectsUnanimatableJointsNonFiniteRotationsAndNulEmote() {
        fun stateWith(bone: String, rot: BoneRotationDeg) = AvatarPoseState(
            enabled = true,
            rotations = mapOf("mHead" to BoneRotationDeg(pitchDeg = 10f), bone to rot),
        )
        // Unknown joint name would upload as a track the grid cannot play.
        assertThrows(IllegalArgumentException::class.java) {
            AvatarPoseAnimCompiler.compile(stateWith("mNoSuchJoint", BoneRotationDeg(pitchDeg = 10f)))
        }
        // Attachment points are in the rig table but are not animatable joints.
        assertThrows(IllegalArgumentException::class.java) {
            AvatarPoseAnimCompiler.compile(stateWith("HEAD", BoneRotationDeg(pitchDeg = 10f)))
        }
        // NaN used to clamp/convert silently to an identity track.
        assertThrows(IllegalArgumentException::class.java) {
            AvatarPoseAnimCompiler.compile(stateWith("mNeck", BoneRotationDeg(pitchDeg = Float.NaN)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AvatarPoseAnimCompiler.compile(
                AvatarPoseState(
                    enabled = true,
                    positions = mapOf("mFaceJaw" to BonePositionOffset(x = Float.NaN)),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            AvatarPoseAnimCompiler.compile(
                AvatarPoseState(
                    enabled = true,
                    positions = mapOf("HEAD" to BonePositionOffset(z = 0.01f)),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PoseAnimExportOptions(emoteName = "wave\u0000junk")
        }
        // A zeroed leftover entry for an unknown name stays harmless.
        val compiled = AvatarPoseAnimCompiler.compile(stateWith("mNoSuchJoint", BoneRotationDeg.ZERO))
        assertEquals(1, compiled.jointCount)
    }
}
