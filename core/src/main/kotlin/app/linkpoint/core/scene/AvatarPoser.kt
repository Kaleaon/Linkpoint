package app.linkpoint.core.scene

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Euler joint rotation override in degrees for the Black Dragon–inspired Avatar Poser Studio. */
@Serializable
data class BoneRotationDeg(
    val pitchDeg: Float = 0f,
    val yawDeg: Float = 0f,
    val rollDeg: Float = 0f,
) {
    val isZero: Boolean
        get() = kotlin.math.abs(pitchDeg) < 0.1f &&
            kotlin.math.abs(yawDeg) < 0.1f &&
            kotlin.math.abs(rollDeg) < 0.1f

    fun clamped(): BoneRotationDeg = BoneRotationDeg(
        pitchDeg = pitchDeg.coerceIn(-120f, 120f),
        yawDeg = yawDeg.coerceIn(-120f, 120f),
        rollDeg = rollDeg.coerceIn(-120f, 120f),
    )

    fun toQuat(): Quat {
        val degToHalfRad = (PI / 360.0).toFloat()
        val hp = pitchDeg * degToHalfRad
        val hy = yawDeg * degToHalfRad
        val hr = rollDeg * degToHalfRad
        val qPitch = Quat(0f, sin(hp), 0f, cos(hp))
        val qYaw = Quat(0f, 0f, sin(hy), cos(hy))
        val qRoll = Quat(sin(hr), 0f, 0f, cos(hr))
        val q = qYaw * qPitch * qRoll
        val len = sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
        return if (len > 1e-6f) Quat(q.x / len, q.y / len, q.z / len, q.w / len) else Quat.IDENTITY
    }

    companion object {
        val ZERO = BoneRotationDeg()
    }
}

/** Local-space joint position offset in meters (+X forward, +Y left, +Z up) for Bento poser tracks. */
@Serializable
data class BonePositionOffset(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
) {
    val isZero: Boolean
        get() = kotlin.math.abs(x) < ZERO_THRESHOLD_METERS &&
            kotlin.math.abs(y) < ZERO_THRESHOLD_METERS &&
            kotlin.math.abs(z) < ZERO_THRESHOLD_METERS

    fun clamped(maxMeters: Float = MAX_OFFSET_METERS): BonePositionOffset {
        val limit = maxMeters.coerceAtLeast(0f)
        return BonePositionOffset(
            x = (if (x.isFinite()) x else 0f).coerceIn(-limit, limit),
            y = (if (y.isFinite()) y else 0f).coerceIn(-limit, limit),
            z = (if (z.isFinite()) z else 0f).coerceIn(-limit, limit),
        )
    }

    fun toVec3(): Vec3 = Vec3(x, y, z)

    companion object {
        const val ZERO_THRESHOLD_METERS = 1e-4f
        const val MAX_OFFSET_METERS = 0.05f
        val ZERO = BonePositionOffset()
    }
}

/** Curated skeleton joint selectable inside the Avatar Poser Studio. */
data class PoseJointSpec(
    val boneName: String,
    val displayName: String,
    val mirrorBoneName: String? = null,
)

/** Grouped body regions for ergonomic mobile posing without scrolling through 100+ Bento bones. */
enum class PoseBoneGroup(
    val label: String,
    val joints: List<PoseJointSpec>,
) {
    HEAD_SPINE(
        label = "Head & Spine",
        joints = listOf(
            PoseJointSpec("mHead", "Head"),
            PoseJointSpec("mNeck", "Neck"),
            PoseJointSpec("mChest", "Chest"),
            PoseJointSpec("mTorso", "Torso"),
            PoseJointSpec("mPelvis", "Pelvis"),
        ),
    ),
    FACE(
        label = "Bento Face",
        joints = listOf(
            PoseJointSpec("mFaceJaw", "Jaw"),
            PoseJointSpec("mFaceLipCornerLeft", "L Lip Corner", "mFaceLipCornerRight"),
            PoseJointSpec("mFaceLipCornerRight", "R Lip Corner", "mFaceLipCornerLeft"),
            PoseJointSpec("mFaceLipUpperCenter", "Upper Lip"),
            PoseJointSpec("mFaceLipLowerCenter", "Lower Lip"),
            PoseJointSpec("mFaceEyeLidUpperLeft", "L Upper Eyelid", "mFaceEyeLidUpperRight"),
            PoseJointSpec("mFaceEyeLidUpperRight", "R Upper Eyelid", "mFaceEyeLidUpperLeft"),
            PoseJointSpec("mFaceEyeLidLowerLeft", "L Lower Eyelid", "mFaceEyeLidLowerRight"),
            PoseJointSpec("mFaceEyeLidLowerRight", "R Lower Eyelid", "mFaceEyeLidLowerLeft"),
            PoseJointSpec("mFaceEyebrowInnerLeft", "L Inner Brow", "mFaceEyebrowInnerRight"),
            PoseJointSpec("mFaceEyebrowInnerRight", "R Inner Brow", "mFaceEyebrowInnerLeft"),
            PoseJointSpec("mFaceEyebrowCenterLeft", "L Center Brow", "mFaceEyebrowCenterRight"),
            PoseJointSpec("mFaceEyebrowCenterRight", "R Center Brow", "mFaceEyebrowCenterLeft"),
            PoseJointSpec("mFaceEyebrowOuterLeft", "L Outer Brow", "mFaceEyebrowOuterRight"),
            PoseJointSpec("mFaceEyebrowOuterRight", "R Outer Brow", "mFaceEyebrowOuterLeft"),
            PoseJointSpec("mFaceCheekUpperLeft", "L Upper Cheek", "mFaceCheekUpperRight"),
            PoseJointSpec("mFaceCheekUpperRight", "R Upper Cheek", "mFaceCheekUpperLeft"),
            PoseJointSpec("mFaceCheekLowerLeft", "L Lower Cheek", "mFaceCheekLowerRight"),
            PoseJointSpec("mFaceCheekLowerRight", "R Lower Cheek", "mFaceCheekLowerLeft"),
        ),
    ),
    LEFT_ARM(
        label = "Left Arm",
        joints = listOf(
            PoseJointSpec("mCollarLeft", "Left Collar", "mCollarRight"),
            PoseJointSpec("mShoulderLeft", "Left Shoulder", "mShoulderRight"),
            PoseJointSpec("mElbowLeft", "Left Elbow", "mElbowRight"),
            PoseJointSpec("mWristLeft", "Left Wrist", "mWristRight"),
        ),
    ),
    RIGHT_ARM(
        label = "Right Arm",
        joints = listOf(
            PoseJointSpec("mCollarRight", "Right Collar", "mCollarLeft"),
            PoseJointSpec("mShoulderRight", "Right Shoulder", "mShoulderLeft"),
            PoseJointSpec("mElbowRight", "Right Elbow", "mElbowLeft"),
            PoseJointSpec("mWristRight", "Right Wrist", "mWristLeft"),
        ),
    ),
    LEGS(
        label = "Legs",
        joints = listOf(
            PoseJointSpec("mHipLeft", "Left Hip", "mHipRight"),
            PoseJointSpec("mKneeLeft", "Left Knee", "mKneeRight"),
            PoseJointSpec("mAnkleLeft", "Left Ankle", "mAnkleRight"),
            PoseJointSpec("mHipRight", "Right Hip", "mHipLeft"),
            PoseJointSpec("mKneeRight", "Right Knee", "mKneeLeft"),
            PoseJointSpec("mAnkleRight", "Right Ankle", "mAnkleLeft"),
        ),
    ),
    HANDS(
        label = "Bento Hands",
        joints = listOf(
            PoseJointSpec("mHandIndex1Left", "L Index Finger", "mHandIndex1Right"),
            PoseJointSpec("mHandThumb1Left", "L Thumb", "mHandThumb1Right"),
            PoseJointSpec("mHandIndex1Right", "R Index Finger", "mHandIndex1Left"),
            PoseJointSpec("mHandThumb1Right", "R Thumb", "mHandThumb1Left"),
        ),
    ),
}

/** Named Avatar Poser preset persisted locally or bundled out of the box. */
@Serializable
data class PosePreset(
    val id: String,
    val name: String,
    val rotations: Map<String, BoneRotationDeg>,
    val positions: Map<String, BonePositionOffset> = emptyMap(),
    val builtIn: Boolean = false,
)

/** Live local pose override state applied in [AvatarRig.computePose]. */
data class AvatarPoseState(
    val enabled: Boolean = false,
    val mirrorSymmetry: Boolean = false,
    val rotations: Map<String, BoneRotationDeg> = emptyMap(),
    val positions: Map<String, BonePositionOffset> = emptyMap(),
    val activePresetName: String? = null,
) {
    val activeBoneCount: Int
        get() {
            if (rotations.isEmpty() && positions.isEmpty()) return 0
            val active = HashSet<String>(rotations.size + positions.size)
            for ((bone, rot) in rotations) {
                if (!rot.isZero) active.add(bone)
            }
            for ((bone, pos) in positions) {
                if (!pos.isZero) active.add(bone)
            }
            return active.size
        }

    companion object {
        val INACTIVE = AvatarPoseState()
    }
}

/** Pure-Kotlin Black Dragon–inspired Avatar Poser solver, mirroring, and preset serializer. */
object AvatarPoser {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val mirrorPairs: Map<String, String> = PoseBoneGroup.entries
        .flatMap { it.joints }
        .mapNotNull { j -> j.mirrorBoneName?.let { j.boneName to it } }
        .toMap()

    val BUILT_IN_PRESETS: List<PosePreset> = listOf(
        PosePreset(
            id = "relaxed",
            name = "Relaxed Portrait",
            builtIn = true,
            rotations = mapOf(
                "mHead" to BoneRotationDeg(pitchDeg = -4f, yawDeg = 10f, rollDeg = 6f),
                "mTorso" to BoneRotationDeg(pitchDeg = 2f, yawDeg = -8f, rollDeg = 2f),
                "mShoulderLeft" to BoneRotationDeg(pitchDeg = 6f, yawDeg = 4f, rollDeg = 16f),
                "mShoulderRight" to BoneRotationDeg(pitchDeg = 4f, yawDeg = -6f, rollDeg = -18f),
                "mElbowRight" to BoneRotationDeg(pitchDeg = -14f, yawDeg = 0f, rollDeg = -8f),
            ),
        ),
        PosePreset(
            id = "wave",
            name = "Friendly Wave",
            builtIn = true,
            rotations = mapOf(
                "mHead" to BoneRotationDeg(pitchDeg = -5f, yawDeg = -8f, rollDeg = -5f),
                "mShoulderRight" to BoneRotationDeg(pitchDeg = -22f, yawDeg = 18f, rollDeg = 72f),
                "mElbowRight" to BoneRotationDeg(pitchDeg = -15f, yawDeg = 55f, rollDeg = 28f),
                "mWristRight" to BoneRotationDeg(pitchDeg = 0f, yawDeg = 0f, rollDeg = 15f),
                "mShoulderLeft" to BoneRotationDeg(pitchDeg = 4f, yawDeg = 0f, rollDeg = 12f),
            ),
        ),
        PosePreset(
            id = "heroic",
            name = "Heroic Stance",
            builtIn = true,
            rotations = mapOf(
                "mChest" to BoneRotationDeg(pitchDeg = -8f, yawDeg = 6f, rollDeg = 0f),
                "mHead" to BoneRotationDeg(pitchDeg = -6f, yawDeg = -6f, rollDeg = 0f),
                "mShoulderLeft" to BoneRotationDeg(pitchDeg = 8f, yawDeg = -14f, rollDeg = 32f),
                "mElbowLeft" to BoneRotationDeg(pitchDeg = -28f, yawDeg = -42f, rollDeg = -12f),
                "mShoulderRight" to BoneRotationDeg(pitchDeg = 8f, yawDeg = 14f, rollDeg = -32f),
                "mElbowRight" to BoneRotationDeg(pitchDeg = -28f, yawDeg = 42f, rollDeg = 12f),
                "mHipLeft" to BoneRotationDeg(pitchDeg = -6f, yawDeg = 0f, rollDeg = 8f),
                "mHipRight" to BoneRotationDeg(pitchDeg = 6f, yawDeg = 0f, rollDeg = -8f),
            ),
        ),
        PosePreset(
            id = "editorial",
            name = "Editorial Runway",
            builtIn = true,
            rotations = mapOf(
                "mPelvis" to BoneRotationDeg(pitchDeg = 0f, yawDeg = 18f, rollDeg = -6f),
                "mChest" to BoneRotationDeg(pitchDeg = -4f, yawDeg = -14f, rollDeg = 4f),
                "mHead" to BoneRotationDeg(pitchDeg = -4f, yawDeg = -6f, rollDeg = -4f),
                "mShoulderLeft" to BoneRotationDeg(pitchDeg = 12f, yawDeg = -10f, rollDeg = 26f),
                "mElbowLeft" to BoneRotationDeg(pitchDeg = -20f, yawDeg = -55f, rollDeg = -10f),
                "mHipRight" to BoneRotationDeg(pitchDeg = -14f, yawDeg = 6f, rollDeg = -4f),
                "mKneeRight" to BoneRotationDeg(pitchDeg = 18f, yawDeg = 0f, rollDeg = 0f),
            ),
        ),
    )

    fun withBoneRotation(
        state: AvatarPoseState,
        boneName: String,
        rotation: BoneRotationDeg,
    ): AvatarPoseState {
        val clamped = rotation.clamped()
        val next = HashMap(state.rotations)
        if (clamped.isZero) next.remove(boneName) else next[boneName] = clamped
        if (state.mirrorSymmetry) {
            mirrorPairs[boneName]?.let { twin ->
                val mirrored = BoneRotationDeg(
                    pitchDeg = clamped.pitchDeg,
                    yawDeg = -clamped.yawDeg,
                    rollDeg = -clamped.rollDeg,
                )
                if (mirrored.isZero) next.remove(twin) else next[twin] = mirrored
            }
        }
        return state.copy(enabled = true, rotations = next, activePresetName = null)
    }

    fun withBonePosition(
        state: AvatarPoseState,
        boneName: String,
        offset: BonePositionOffset,
    ): AvatarPoseState {
        val clamped = offset.clamped()
        val next = HashMap(state.positions)
        if (clamped.isZero) next.remove(boneName) else next[boneName] = clamped
        if (state.mirrorSymmetry) {
            mirrorPairs[boneName]?.let { twin ->
                val mirrored = BonePositionOffset(
                    x = clamped.x,
                    y = -clamped.y,
                    z = clamped.z,
                )
                if (mirrored.isZero) next.remove(twin) else next[twin] = mirrored
            }
        }
        return state.copy(enabled = true, positions = next, activePresetName = null)
    }

    fun resetBone(state: AvatarPoseState, boneName: String): AvatarPoseState {
        val rotCleared = withBoneRotation(state, boneName, BoneRotationDeg.ZERO)
        return withBonePosition(rotCleared, boneName, BonePositionOffset.ZERO)
    }

    fun applyPreset(preset: PosePreset, mirrorSymmetry: Boolean = false): AvatarPoseState = AvatarPoseState(
        enabled = true,
        mirrorSymmetry = mirrorSymmetry,
        rotations = preset.rotations.mapValues { it.value.clamped() },
        positions = preset.positions.mapValues { it.value.clamped() },
        activePresetName = preset.name,
    )

    fun toQuaternionMap(state: AvatarPoseState): Map<String, Quat> {
        if (!state.enabled || state.rotations.isEmpty()) return emptyMap()
        val out = HashMap<String, Quat>(state.rotations.size)
        for ((bone, deg) in state.rotations) {
            if (!deg.isZero) {
                out[bone] = deg.toQuat()
            }
        }
        return out
    }

    fun toPositionOffsetMap(state: AvatarPoseState): Map<String, Vec3> {
        if (!state.enabled || state.positions.isEmpty()) return emptyMap()
        val out = HashMap<String, Vec3>(state.positions.size)
        for ((bone, pos) in state.positions) {
            if (!pos.isZero) {
                out[bone] = pos.clamped().toVec3()
            }
        }
        return out
    }

    fun serializePresets(presets: List<PosePreset>): String = runCatching { json.encodeToString(presets.filter { !it.builtIn }) }.getOrDefault("[]")

    fun parsePresets(raw: String): List<PosePreset> {
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<PosePreset>>(raw) }.getOrDefault(emptyList())
    }
}
