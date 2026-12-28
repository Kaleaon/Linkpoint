package app.linkpoint.core

import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.FaceBlendshapeRetargeter
import app.linkpoint.core.scene.VoiceLipSyncMapper
import app.linkpoint.core.voice.VoiceParticipant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.abs

class VoiceLipSyncMapperTest {

    @Test
    fun lipSyncBonesAreValidFacialRigJoints() {
        for (bone in VoiceLipSyncMapper.LIP_SYNC_BONES) {
            assertTrue("Bone $bone must exist in AvatarRig", AvatarRig.JOINT_INDEX.containsKey(bone))
            assertTrue("Bone $bone must be in FACIAL_BONES", FaceBlendshapeRetargeter.FACIAL_BONES.contains(bone))
        }
    }

    @Test
    fun mutedOrNotSpeakingParticipantReturnsZeroOverrides() {
        val id = UUID.randomUUID()

        val notSpeaking = VoiceLipSyncMapper.map(
            VoiceParticipant(agentId = id, level = 0.85f, speaking = false, muted = false),
        )
        assertTrue("Non-speaking participant must return empty overrides", notSpeaking.isEmpty)

        val muted = VoiceLipSyncMapper.map(
            VoiceParticipant(agentId = id, level = 0.9f, speaking = true, muted = true),
        )
        assertTrue("Muted participant must return empty overrides", muted.isEmpty)

        val zeroLevel = VoiceLipSyncMapper.map(
            VoiceParticipant(agentId = id, level = 0f, speaking = true, muted = false),
        )
        assertTrue("Zero-level participant must return empty overrides", zeroLevel.isEmpty)

        val nanLevel = VoiceLipSyncMapper.map(
            VoiceParticipant(agentId = id, level = Float.NaN, speaking = true, muted = false),
        )
        assertTrue("NaN-level participant must return empty overrides", nanLevel.isEmpty)
    }

    @Test
    fun speakingLevelMapsMonotonicallyWithinFaceBlendshapeBounds() {
        val id = UUID.randomUUID()
        val quiet = VoiceLipSyncMapper.map(VoiceParticipant(agentId = id, level = 0.25f, speaking = true, muted = false))
        val loud = VoiceLipSyncMapper.map(VoiceParticipant(agentId = id, level = 0.9f, speaking = true, muted = false))
        val extreme = VoiceLipSyncMapper.map(VoiceParticipant(agentId = id, level = 50f, speaking = true, muted = false))

        assertFalse(quiet.isEmpty)
        assertFalse(loud.isEmpty)
        assertFalse(extreme.isEmpty)

        val quietJaw = quiet.rotations["mFaceJaw"]!!.pitchDeg
        val loudJaw = loud.rotations["mFaceJaw"]!!.pitchDeg
        val extremeJaw = extreme.rotations["mFaceJaw"]!!.pitchDeg

        assertTrue("Loud speech must open jaw further than quiet speech", loudJaw > quietJaw)
        assertTrue("Extreme level must saturate at conservative jaw pitch", extremeJaw >= loudJaw)
        assertTrue("Jaw pitch must stay within MAX_JAW_PITCH_DEG", extremeJaw <= FaceBlendshapeRetargeter.MAX_JAW_PITCH_DEG)
        assertTrue("Jaw pitch must stay above MIN_JAW_PITCH_DEG", extremeJaw >= FaceBlendshapeRetargeter.MIN_JAW_PITCH_DEG)

        for ((bone, rot) in extreme.rotations) {
            assertTrue("Unexpected bone $bone", VoiceLipSyncMapper.LIP_SYNC_BONES.contains(bone))
            val maxAllowed = if (bone == "mFaceJaw") {
                FaceBlendshapeRetargeter.MAX_JAW_PITCH_DEG
            } else {
                FaceBlendshapeRetargeter.MAX_FACE_JOINT_ROT_DEG
            }
            assertTrue("$bone pitch out of bounds: ${rot.pitchDeg}", abs(rot.pitchDeg) <= maxAllowed + 0.01f)
            assertTrue("$bone yaw out of bounds: ${rot.yawDeg}", abs(rot.yawDeg) <= maxAllowed + 0.01f)
            assertTrue("$bone roll out of bounds: ${rot.rollDeg}", abs(rot.rollDeg) <= maxAllowed + 0.01f)
        }
        for ((bone, pos) in extreme.positions) {
            assertTrue("Unexpected bone $bone", VoiceLipSyncMapper.LIP_SYNC_BONES.contains(bone))
            val maxM = FaceBlendshapeRetargeter.MAX_FACE_OFFSET_METERS
            assertTrue("$bone x out of bounds: ${pos.x}", abs(pos.x) <= maxM + 1e-6f)
            assertTrue("$bone y out of bounds: ${pos.y}", abs(pos.y) <= maxM + 1e-6f)
            assertTrue("$bone z out of bounds: ${pos.z}", abs(pos.z) <= maxM + 1e-6f)
        }
    }

    @Test
    fun mapParticipantsIncludesOnlyActiveUnmutedSpeakers() {
        val speakerA = UUID.randomUUID()
        val speakerB = UUID.randomUUID()
        val mutedSpeaker = UUID.randomUUID()
        val silentListener = UUID.randomUUID()

        val mapped = VoiceLipSyncMapper.mapParticipants(
            mapOf(
                speakerA to VoiceParticipant(agentId = speakerA, level = 0.6f, speaking = true, muted = false),
                speakerB to VoiceParticipant(agentId = speakerB, level = 0.35f, speaking = true, muted = false),
                mutedSpeaker to VoiceParticipant(agentId = mutedSpeaker, level = 0.8f, speaking = true, muted = true),
                silentListener to VoiceParticipant(agentId = silentListener, level = 0.4f, speaking = false, muted = false),
            ),
        )

        assertEquals(setOf(speakerA, speakerB), mapped.keys)
        assertFalse(mapped[speakerA]!!.isEmpty)
        assertFalse(mapped[speakerB]!!.isEmpty)
        assertTrue(mapped[speakerA]!!.rotations.containsKey("mFaceJaw"))
        assertTrue(mapped[speakerB]!!.positions.containsKey("mFaceLipLowerCenter"))
    }
}
