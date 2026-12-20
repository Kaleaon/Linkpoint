package app.linkpoint.core.scene

import app.linkpoint.core.voice.VoiceParticipant
import java.util.UUID

/**
 * Ephemeral live facial bone overrides (rotations as quaternions and millimeter position offsets
 * in meters) layered onto avatars during rendering without mutating Poser Studio's
 * [AvatarPoseState] or undo history.
 */
data class LiveFacialOverride(
    val rotations: Map<String, Quat> = emptyMap(),
    val positions: Map<String, Vec3> = emptyMap(),
) {
    val isEmpty: Boolean
        get() = rotations.isEmpty() && positions.isEmpty()

    companion object {
        val EMPTY = LiveFacialOverride()

        fun fromEulerAndOffsets(
            rotations: Map<String, BoneRotationDeg>,
            positions: Map<String, BonePositionOffset>,
        ): LiveFacialOverride {
            val quats = if (rotations.isEmpty()) {
                emptyMap()
            } else {
                buildMap(rotations.size) {
                    for ((bone, rot) in rotations) {
                        if (!rot.isZero) put(bone, rot.toQuat())
                    }
                }
            }
            val vecs = if (positions.isEmpty()) {
                emptyMap()
            } else {
                buildMap(positions.size) {
                    for ((bone, pos) in positions) {
                        if (!pos.isZero) put(bone, pos.toVec3())
                    }
                }
            }
            return if (quats.isEmpty() && vecs.isEmpty()) {
                EMPTY
            } else {
                LiveFacialOverride(rotations = quats, positions = vecs)
            }
        }
    }
}

/**
 * Pure-Kotlin Euler/offset result produced by [VoiceLipSyncMapper] before quaternion conversion.
 */
data class VoiceLipSyncResult(
    val rotations: Map<String, BoneRotationDeg> = emptyMap(),
    val positions: Map<String, BonePositionOffset> = emptyMap(),
) {
    val isEmpty: Boolean
        get() = rotations.isEmpty() && positions.isEmpty()

    fun toLiveFacialOverride(): LiveFacialOverride = LiveFacialOverride.fromEulerAndOffsets(rotations, positions)

    companion object {
        val EMPTY = VoiceLipSyncResult()
    }
}

/**
 * Pure-Kotlin mapper converting live WebRTC [VoiceParticipant] telemetry (`level`, `speaking`,
 * `muted`) into conservative Bento jaw and lip bone deltas (`mFaceJaw`, `mFaceChin`, `mFaceLip*`).
 *
 * All rotations and offsets are clamped within [FaceBlendshapeRetargeter] bounds so third-party
 * mesh heads (Lelutka, Genus, Catwa) never clip or distort during voice chat.
 */
object VoiceLipSyncMapper {

    /** Minimum normalized voice meter level required to drive visible mouth movement. */
    const val MIN_SPEAKING_LEVEL = 0.02f

    /** Conservative peak jaw pitch (degrees) driven by voice amplitude (well within [FaceBlendshapeRetargeter.MAX_JAW_PITCH_DEG]). */
    const val MAX_VOICE_JAW_PITCH_DEG = 16f

    /** Bento facial bones driven by voice lip-sync. */
    val LIP_SYNC_BONES: Set<String> = setOf(
        "mFaceJaw",
        "mFaceChin",
        "mFaceLipUpperCenter",
        "mFaceLipUpperLeft",
        "mFaceLipUpperRight",
        "mFaceLipLowerCenter",
        "mFaceLipLowerLeft",
        "mFaceLipLowerRight",
        "mFaceLipCornerLeft",
        "mFaceLipCornerRight",
    )

    /**
     * Map a single [VoiceParticipant] snapshot into bounded Bento jaw and lip deltas.
     *
     * Returns [VoiceLipSyncResult.EMPTY] whenever [VoiceParticipant.muted] is true,
     * [VoiceParticipant.speaking] is false, or [VoiceParticipant.level] is non-finite or below
     * [MIN_SPEAKING_LEVEL].
     */
    fun map(participant: VoiceParticipant): VoiceLipSyncResult {
        if (participant.muted || !participant.speaking) return VoiceLipSyncResult.EMPTY
        val rawLevel = participant.level
        if (!rawLevel.isFinite()) return VoiceLipSyncResult.EMPTY
        val level = rawLevel.coerceIn(0f, 1f)
        if (level < MIN_SPEAKING_LEVEL) return VoiceLipSyncResult.EMPTY

        val maxFaceRot = FaceBlendshapeRetargeter.MAX_FACE_JOINT_ROT_DEG
        val maxOffset = FaceBlendshapeRetargeter.MAX_FACE_OFFSET_METERS

        val rotations = HashMap<String, BoneRotationDeg>(4)
        val positions = HashMap<String, BonePositionOffset>(10)

        fun addRot(bone: String, pitch: Float, minPitch: Float = -maxFaceRot, maxPitch: Float = maxFaceRot) {
            val rot = BoneRotationDeg(pitchDeg = pitch.coerceIn(minPitch, maxPitch))
            if (!rot.isZero) rotations[bone] = rot
        }

        fun addPos(bone: String, x: Float = 0f, y: Float = 0f, z: Float = 0f) {
            val pos = BonePositionOffset(x = x, y = y, z = z).clamped(maxOffset)
            if (!pos.isZero) positions[bone] = pos
        }

        // Jaw & chin drop open proportionally to speaking level
        addRot(
            bone = "mFaceJaw",
            pitch = level * MAX_VOICE_JAW_PITCH_DEG,
            minPitch = FaceBlendshapeRetargeter.MIN_JAW_PITCH_DEG,
            maxPitch = FaceBlendshapeRetargeter.MAX_JAW_PITCH_DEG,
        )
        addPos(bone = "mFaceJaw", z = -level * 0.002f)
        addPos(bone = "mFaceChin", z = -level * 0.0025f)

        // Upper lip lifts slightly and rounds forward
        addRot(bone = "mFaceLipUpperCenter", pitch = -level * 6f)
        addPos(bone = "mFaceLipUpperCenter", x = level * 0.002f, z = level * 0.003f)
        addPos(bone = "mFaceLipUpperLeft", z = level * 0.0025f)
        addPos(bone = "mFaceLipUpperRight", z = level * 0.0025f)

        // Lower lip drops slightly and rounds forward
        addRot(bone = "mFaceLipLowerCenter", pitch = level * 7f)
        addPos(bone = "mFaceLipLowerCenter", x = level * 0.002f, z = -level * 0.0035f)
        addPos(bone = "mFaceLipLowerLeft", z = -level * 0.003f)
        addPos(bone = "mFaceLipLowerRight", z = -level * 0.003f)

        // Lip corners draw slightly inward to form a natural vowel aperture
        addPos(bone = "mFaceLipCornerLeft", x = level * 0.0015f, y = -level * 0.002f)
        addPos(bone = "mFaceLipCornerRight", x = level * 0.0015f, y = level * 0.002f)

        return if (rotations.isEmpty() && positions.isEmpty()) {
            VoiceLipSyncResult.EMPTY
        } else {
            VoiceLipSyncResult(rotations = rotations, positions = positions)
        }
    }

    /**
     * Map all currently speaking, unmuted participants into per-avatar [LiveFacialOverride]s.
     * Silent or muted participants are omitted from the returned map.
     */
    fun mapParticipants(participants: Map<UUID, VoiceParticipant>): Map<UUID, LiveFacialOverride> {
        if (participants.isEmpty()) return emptyMap()
        val out = HashMap<UUID, LiveFacialOverride>(participants.size)
        for ((agentId, participant) in participants) {
            val mapped = map(participant)
            if (!mapped.isEmpty) {
                val override = mapped.toLiveFacialOverride()
                if (!override.isEmpty) {
                    out[agentId] = override
                }
            }
        }
        return out
    }
}
