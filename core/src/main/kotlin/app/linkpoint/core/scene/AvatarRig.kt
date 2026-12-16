package app.linkpoint.core.scene

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Full Second Life / OpenSim avatar skeleton hierarchy (base bones, Bento bones,
 * collision volumes), attachment point bone mappings, pose solver, and CPU linear-blend
 * mesh skinner.
 *
 * Coordinate convention matches Second Life avatar local space:
 * +X forward, +Y left, +Z up. All 4x4 matrices are column-major (translation in [12, 13, 14]),
 * matching `LlMesh.MeshSkin` and Filament's transform convention.
 */
object AvatarRig {
    const val REST_HEIGHT = 1.90f
    const val SOLE_TO_PELVIS = 1.09f

    /** Rest-pose vertical chain from `mPelvis` to `mEyeLeft`/`mEyeRight` (`0.084 + 0.205 + 0.251 + 0.076 + 0.079`). */
    const val PELVIS_TO_EYE = 0.695f

    data class JointDef(
        val name: String,
        val parent: String?,
        val pos: Vec3,
        val scale: Vec3 = Vec3(1f, 1f, 1f),
    )

    data class AttachAnchor(
        val bone: String?,
        val offset: Vec3 = Vec3.ZERO,
        val rotation: Quat = Quat.IDENTITY,
    )

    /**
     * Skeleton joints in topological parent-before-child order. Rest offsets are from
     * Second Life's official `avatar_skeleton.xml` (meters, Z-up, +X forward, +Y left).
     */
    val JOINTS: List<JointDef> = listOf(
        // Root & Spine
        JointDef("mPelvis", null, Vec3(0f, 0f, 0f)),
        JointDef("mSpine1", "mPelvis", Vec3(0f, 0f, 0.042f)),
        JointDef("mSpine2", "mSpine1", Vec3(0f, 0f, 0.042f)),
        JointDef("mTorso", "mPelvis", Vec3(0f, 0f, 0.084f)),
        JointDef("mSpine3", "mTorso", Vec3(0f, 0f, 0.102f)),
        JointDef("mSpine4", "mSpine3", Vec3(0f, 0f, 0.103f)),
        JointDef("mChest", "mTorso", Vec3(0f, 0f, 0.205f)),
        JointDef("mNeck", "mChest", Vec3(-0.010f, 0f, 0.251f)),
        JointDef("mHead", "mNeck", Vec3(0f, 0f, 0.076f)),
        JointDef("mSkull", "mHead", Vec3(0f, 0f, 0.079f)),
        JointDef("mEyeLeft", "mHead", Vec3(0.098f, 0.036f, 0.079f)),
        JointDef("mEyeRight", "mHead", Vec3(0.098f, -0.036f, 0.079f)),
        JointDef("mGroin", "mPelvis", Vec3(0.038f, 0f, -0.097f)),

        // Left arm
        JointDef("mCollarLeft", "mChest", Vec3(-0.021f, 0.085f, 0.165f)),
        JointDef("mShoulderLeft", "mCollarLeft", Vec3(0f, 0.079f, -0.010f)),
        JointDef("mElbowLeft", "mShoulderLeft", Vec3(0f, 0.248f, 0f)),
        JointDef("mWristLeft", "mElbowLeft", Vec3(0f, 0.205f, 0f)),

        // Right arm
        JointDef("mCollarRight", "mChest", Vec3(-0.021f, -0.085f, 0.165f)),
        JointDef("mShoulderRight", "mCollarRight", Vec3(0f, -0.079f, -0.010f)),
        JointDef("mElbowRight", "mShoulderRight", Vec3(0f, -0.248f, 0f)),
        JointDef("mWristRight", "mElbowRight", Vec3(0f, -0.205f, 0f)),

        // Left leg
        JointDef("mHipLeft", "mPelvis", Vec3(0.034f, 0.127f, -0.041f)),
        JointDef("mKneeLeft", "mHipLeft", Vec3(-0.001f, -0.046f, -0.491f)),
        JointDef("mAnkleLeft", "mKneeLeft", Vec3(-0.029f, 0.001f, -0.468f)),
        JointDef("mFootLeft", "mAnkleLeft", Vec3(0.112f, 0f, -0.061f)),
        JointDef("mToeLeft", "mFootLeft", Vec3(0.109f, 0f, 0f)),

        // Right leg
        JointDef("mHipRight", "mPelvis", Vec3(0.034f, -0.127f, -0.041f)),
        JointDef("mKneeRight", "mHipRight", Vec3(-0.001f, 0.046f, -0.491f)),
        JointDef("mAnkleRight", "mKneeRight", Vec3(-0.029f, -0.001f, -0.468f)),
        JointDef("mFootRight", "mAnkleRight", Vec3(0.112f, 0f, -0.061f)),
        JointDef("mToeRight", "mFootRight", Vec3(0.109f, 0f, 0f)),

        // Bento Left Hand
        JointDef("mHandThumb1Left", "mWristLeft", Vec3(0.031f, 0.026f, 0.004f)),
        JointDef("mHandThumb2Left", "mHandThumb1Left", Vec3(0.028f, 0.032f, -0.001f)),
        JointDef("mHandThumb3Left", "mHandThumb2Left", Vec3(0.023f, 0.031f, -0.001f)),
        JointDef("mHandIndex1Left", "mWristLeft", Vec3(0.038f, 0.097f, 0.015f)),
        JointDef("mHandIndex2Left", "mHandIndex1Left", Vec3(0.017f, 0.036f, -0.006f)),
        JointDef("mHandIndex3Left", "mHandIndex2Left", Vec3(0.014f, 0.032f, -0.006f)),
        JointDef("mHandMiddle1Left", "mWristLeft", Vec3(0.013f, 0.101f, 0.016f)),
        JointDef("mHandMiddle2Left", "mHandMiddle1Left", Vec3(-0.002f, 0.040f, -0.006f)),
        JointDef("mHandMiddle3Left", "mHandMiddle2Left", Vec3(-0.001f, 0.043f, -0.008f)),
        JointDef("mHandRing1Left", "mWristLeft", Vec3(-0.010f, 0.099f, 0.009f)),
        JointDef("mHandRing2Left", "mHandRing1Left", Vec3(-0.013f, 0.038f, -0.009f)),
        JointDef("mHandRing3Left", "mHandRing2Left", Vec3(-0.014f, 0.040f, -0.009f)),
        JointDef("mHandPinky1Left", "mWristLeft", Vec3(-0.031f, 0.095f, 0.003f)),
        JointDef("mHandPinky2Left", "mHandPinky1Left", Vec3(-0.024f, 0.025f, -0.006f)),
        JointDef("mHandPinky3Left", "mHandPinky2Left", Vec3(-0.015f, 0.018f, -0.004f)),

        // Bento Right Hand
        JointDef("mHandThumb1Right", "mWristRight", Vec3(0.031f, -0.026f, 0.004f)),
        JointDef("mHandThumb2Right", "mHandThumb1Right", Vec3(0.028f, -0.032f, -0.001f)),
        JointDef("mHandThumb3Right", "mHandThumb2Right", Vec3(0.023f, -0.031f, -0.001f)),
        JointDef("mHandIndex1Right", "mWristRight", Vec3(0.038f, -0.097f, 0.015f)),
        JointDef("mHandIndex2Right", "mHandIndex1Right", Vec3(0.017f, -0.036f, -0.006f)),
        JointDef("mHandIndex3Right", "mHandIndex2Right", Vec3(0.014f, -0.032f, -0.006f)),
        JointDef("mHandMiddle1Right", "mWristRight", Vec3(0.013f, -0.101f, 0.016f)),
        JointDef("mHandMiddle2Right", "mHandMiddle1Right", Vec3(-0.002f, -0.040f, -0.006f)),
        JointDef("mHandMiddle3Right", "mHandMiddle2Right", Vec3(-0.001f, -0.043f, -0.008f)),
        JointDef("mHandRing1Right", "mWristRight", Vec3(-0.010f, -0.099f, 0.009f)),
        JointDef("mHandRing2Right", "mHandRing1Right", Vec3(-0.013f, -0.038f, -0.009f)),
        JointDef("mHandRing3Right", "mHandRing2Right", Vec3(-0.014f, -0.040f, -0.009f)),
        JointDef("mHandPinky1Right", "mWristRight", Vec3(-0.031f, -0.095f, 0.003f)),
        JointDef("mHandPinky2Right", "mHandPinky1Right", Vec3(-0.024f, -0.025f, -0.006f)),
        JointDef("mHandPinky3Right", "mHandPinky2Right", Vec3(-0.015f, -0.018f, -0.004f)),

        // Bento Face
        JointDef("mFaceRoot", "mHead", Vec3(0.028f, 0f, 0.043f)),
        JointDef("mFaceJaw", "mFaceRoot", Vec3(0.005f, 0f, -0.044f)),
        JointDef("mFaceJawShaper", "mFaceRoot", Vec3(0.005f, 0f, -0.044f)),
        JointDef("mFaceChin", "mFaceJaw", Vec3(0.072f, 0f, -0.049f)),
        JointDef("mFaceTeethLower", "mFaceJaw", Vec3(0.032f, 0f, -0.026f)),
        JointDef("mFaceTeethUpper", "mFaceRoot", Vec3(0.032f, 0f, -0.056f)),
        JointDef("mFaceTongueBase", "mFaceTeethLower", Vec3(0.020f, 0f, 0.005f)),
        JointDef("mFaceTongueTip", "mFaceTongueBase", Vec3(0.028f, 0f, 0f)),
        JointDef("mFaceEar1Left", "mFaceRoot", Vec3(-0.028f, 0.068f, 0.008f)),
        JointDef("mFaceEar2Left", "mFaceEar1Left", Vec3(-0.012f, 0.018f, 0.008f)),
        JointDef("mFaceEar1Right", "mFaceRoot", Vec3(-0.028f, -0.068f, 0.008f)),
        JointDef("mFaceEar2Right", "mFaceEar1Right", Vec3(-0.012f, -0.018f, 0.008f)),
        JointDef("mFaceNoseBridge", "mFaceRoot", Vec3(0.070f, 0f, 0.030f)),
        JointDef("mFaceNoseCenter", "mFaceRoot", Vec3(0.088f, 0f, 0.004f)),
        JointDef("mFaceNoseBase", "mFaceRoot", Vec3(0.076f, 0f, -0.018f)),
        JointDef("mFaceNoseLeft", "mFaceRoot", Vec3(0.074f, 0.014f, -0.014f)),
        JointDef("mFaceNoseRight", "mFaceRoot", Vec3(0.074f, -0.014f, -0.014f)),
        JointDef("mFaceLipUpperCenter", "mFaceRoot", Vec3(0.080f, 0f, -0.040f)),
        JointDef("mFaceLipUpperLeft", "mFaceRoot", Vec3(0.076f, 0.015f, -0.040f)),
        JointDef("mFaceLipUpperRight", "mFaceRoot", Vec3(0.076f, -0.015f, -0.040f)),
        JointDef("mFaceLipCornerLeft", "mFaceRoot", Vec3(0.066f, 0.026f, -0.046f)),
        JointDef("mFaceLipCornerRight", "mFaceRoot", Vec3(0.066f, -0.026f, -0.046f)),
        JointDef("mFaceLipLowerCenter", "mFaceJaw", Vec3(0.076f, 0f, -0.010f)),
        JointDef("mFaceLipLowerLeft", "mFaceJaw", Vec3(0.072f, 0.015f, -0.010f)),
        JointDef("mFaceLipLowerRight", "mFaceJaw", Vec3(0.072f, -0.015f, -0.010f)),
        JointDef("mFaceEyeLidUpperLeft", "mFaceRoot", Vec3(0.066f, 0.034f, 0.040f)),
        JointDef("mFaceEyeLidLowerLeft", "mFaceRoot", Vec3(0.066f, 0.034f, 0.028f)),
        JointDef("mFaceEyeLidUpperRight", "mFaceRoot", Vec3(0.066f, -0.034f, 0.040f)),
        JointDef("mFaceEyeLidLowerRight", "mFaceRoot", Vec3(0.066f, -0.034f, 0.028f)),
        JointDef("mFaceEyebrowOuterLeft", "mFaceRoot", Vec3(0.060f, 0.052f, 0.056f)),
        JointDef("mFaceEyebrowCenterLeft", "mFaceRoot", Vec3(0.070f, 0.034f, 0.060f)),
        JointDef("mFaceEyebrowInnerLeft", "mFaceRoot", Vec3(0.074f, 0.014f, 0.056f)),
        JointDef("mFaceEyebrowOuterRight", "mFaceRoot", Vec3(0.060f, -0.052f, 0.056f)),
        JointDef("mFaceEyebrowCenterRight", "mFaceRoot", Vec3(0.070f, -0.034f, 0.060f)),
        JointDef("mFaceEyebrowInnerRight", "mFaceRoot", Vec3(0.074f, -0.014f, 0.056f)),
        JointDef("mFaceCheekUpperLeft", "mFaceRoot", Vec3(0.056f, 0.045f, 0.008f)),
        JointDef("mFaceCheekLowerLeft", "mFaceRoot", Vec3(0.052f, 0.042f, -0.028f)),
        JointDef("mFaceCheekUpperRight", "mFaceRoot", Vec3(0.056f, -0.045f, 0.008f)),
        JointDef("mFaceCheekLowerRight", "mFaceRoot", Vec3(0.052f, -0.042f, -0.028f)),
        JointDef("mFaceForeheadLeft", "mFaceRoot", Vec3(0.056f, 0.034f, 0.084f)),
        JointDef("mFaceForeheadCenter", "mFaceRoot", Vec3(0.066f, 0f, 0.088f)),
        JointDef("mFaceForeheadRight", "mFaceRoot", Vec3(0.056f, -0.034f, 0.084f)),
        JointDef("mFaceEyeAltLeft", "mFaceRoot", Vec3(0.070f, 0.036f, 0.036f)),
        JointDef("mFaceEyeAltRight", "mFaceRoot", Vec3(0.070f, -0.036f, 0.036f)),
        JointDef("mFaceEyecornerInnerLeft", "mFaceRoot", Vec3(0.075f, 0.017f, 0.032f)),
        JointDef("mFaceEyecornerInnerRight", "mFaceRoot", Vec3(0.075f, -0.017f, 0.032f)),

        // Bento Wings, Tail, Hind Limbs
        JointDef("mWingsRoot", "mChest", Vec3(-0.088f, 0f, 0.140f)),
        JointDef("mWing1Left", "mWingsRoot", Vec3(-0.04f, 0.08f, 0.04f)),
        JointDef("mWing2Left", "mWing1Left", Vec3(-0.06f, 0.22f, 0.10f)),
        JointDef("mWing3Left", "mWing2Left", Vec3(-0.04f, 0.26f, 0.02f)),
        JointDef("mWing4Left", "mWing3Left", Vec3(-0.02f, 0.24f, -0.06f)),
        JointDef("mWing4FanLeft", "mWing4Left", Vec3(-0.02f, 0.16f, -0.08f)),
        JointDef("mWing1Right", "mWingsRoot", Vec3(-0.04f, -0.08f, 0.04f)),
        JointDef("mWing2Right", "mWing1Right", Vec3(-0.06f, -0.22f, 0.10f)),
        JointDef("mWing3Right", "mWing2Right", Vec3(-0.04f, -0.26f, 0.02f)),
        JointDef("mWing4Right", "mWing3Right", Vec3(-0.02f, -0.24f, -0.06f)),
        JointDef("mWing4FanRight", "mWing4Right", Vec3(-0.02f, -0.16f, -0.08f)),
        JointDef("mTail1", "mPelvis", Vec3(-0.114f, 0f, -0.032f)),
        JointDef("mTail2", "mTail1", Vec3(-0.130f, 0f, -0.020f)),
        JointDef("mTail3", "mTail2", Vec3(-0.130f, 0f, -0.015f)),
        JointDef("mTail4", "mTail3", Vec3(-0.120f, 0f, -0.010f)),
        JointDef("mTail5", "mTail4", Vec3(-0.110f, 0f, 0f)),
        JointDef("mTail6", "mTail5", Vec3(-0.100f, 0f, 0.010f)),
        JointDef("mHindLimbsRoot", "mPelvis", Vec3(-0.20f, 0f, 0f)),
        JointDef("mHindLimb1Left", "mHindLimbsRoot", Vec3(-0.06f, 0.12f, -0.04f)),
        JointDef("mHindLimb2Left", "mHindLimb1Left", Vec3(-0.02f, -0.02f, -0.45f)),
        JointDef("mHindLimb3Left", "mHindLimb2Left", Vec3(-0.03f, 0f, -0.45f)),
        JointDef("mHindLimb4Left", "mHindLimb3Left", Vec3(0.08f, 0f, -0.08f)),
        JointDef("mHindLimb1Right", "mHindLimbsRoot", Vec3(-0.06f, -0.12f, -0.04f)),
        JointDef("mHindLimb2Right", "mHindLimb1Right", Vec3(-0.02f, 0.02f, -0.45f)),
        JointDef("mHindLimb3Right", "mHindLimb2Right", Vec3(-0.03f, 0f, -0.45f)),
        JointDef("mHindLimb4Right", "mHindLimb3Right", Vec3(0.08f, 0f, -0.08f)),

        // Fitted-mesh Collision Volumes (official avatar_skeleton.xml offsets & base scales)
        JointDef("PELVIS", "mPelvis", Vec3(0.01f, 0f, -0.02f), Vec3(0.12f, 0.16f, 0.16f)),
        JointDef("BUTT", "mPelvis", Vec3(-0.06f, 0f, -0.10f), Vec3(0.10f, 0.18f, 0.12f)),
        JointDef("BELLY", "mTorso", Vec3(0.028f, 0f, 0.040f), Vec3(0.11f, 0.14f, 0.12f)),
        JointDef("LOWER_BACK", "mTorso", Vec3(-0.015f, 0f, 0.010f), Vec3(0.10f, 0.12f, 0.10f)),
        JointDef("LEFT_HANDLE", "mTorso", Vec3(0f, 0.075f, 0.020f), Vec3(0.06f, 0.05f, 0.06f)),
        JointDef("RIGHT_HANDLE", "mTorso", Vec3(0f, -0.075f, 0.020f), Vec3(0.06f, 0.05f, 0.06f)),
        JointDef("CHEST", "mChest", Vec3(0.015f, 0f, 0.085f), Vec3(0.12f, 0.15f, 0.13f)),
        JointDef("UPPER_BACK", "mChest", Vec3(-0.020f, 0f, 0.100f), Vec3(0.10f, 0.14f, 0.12f)),
        JointDef("LEFT_PEC", "mChest", Vec3(0.082f, 0.082f, 0.042f), Vec3(0.05f, 0.05f, 0.05f)),
        JointDef("RIGHT_PEC", "mChest", Vec3(0.082f, -0.082f, 0.042f), Vec3(0.05f, 0.05f, 0.05f)),
        JointDef("NECK", "mNeck", Vec3(0.010f, 0f, 0.040f), Vec3(0.05f, 0.05f, 0.05f)),
        JointDef("HEAD", "mHead", Vec3(0.020f, 0f, 0.070f), Vec3(0.11f, 0.09f, 0.11f)),
        JointDef("L_CLAVICLE", "mCollarLeft", Vec3(0.020f, 0.020f, 0.020f), Vec3(0.05f, 0.07f, 0.05f)),
        JointDef("R_CLAVICLE", "mCollarRight", Vec3(0.020f, -0.020f, 0.020f), Vec3(0.05f, 0.07f, 0.05f)),
        JointDef("L_UPPER_ARM", "mShoulderLeft", Vec3(0f, 0.120f, 0.010f), Vec3(0.05f, 0.17f, 0.05f)),
        JointDef("R_UPPER_ARM", "mShoulderRight", Vec3(0f, -0.120f, 0.010f), Vec3(0.05f, 0.17f, 0.05f)),
        JointDef("L_LOWER_ARM", "mElbowLeft", Vec3(0f, 0.100f, 0f), Vec3(0.04f, 0.14f, 0.04f)),
        JointDef("R_LOWER_ARM", "mElbowRight", Vec3(0f, -0.100f, 0f), Vec3(0.04f, 0.14f, 0.04f)),
        JointDef("L_HAND", "mWristLeft", Vec3(0.010f, 0.050f, 0f), Vec3(0.05f, 0.08f, 0.03f)),
        JointDef("R_HAND", "mWristRight", Vec3(0.010f, -0.050f, 0f), Vec3(0.05f, 0.08f, 0.03f)),
        JointDef("L_UPPER_LEG", "mHipLeft", Vec3(-0.020f, 0f, -0.200f), Vec3(0.09f, 0.09f, 0.32f)),
        JointDef("R_UPPER_LEG", "mHipRight", Vec3(-0.020f, 0f, -0.200f), Vec3(0.09f, 0.09f, 0.32f)),
        JointDef("L_LOWER_LEG", "mKneeLeft", Vec3(-0.020f, 0f, -0.200f), Vec3(0.06f, 0.06f, 0.25f)),
        JointDef("R_LOWER_LEG", "mKneeRight", Vec3(-0.020f, 0f, -0.200f), Vec3(0.06f, 0.06f, 0.25f)),
        JointDef("L_FOOT", "mAnkleLeft", Vec3(0.077f, 0f, -0.041f), Vec3(0.11f, 0.05f, 0.05f)),
        JointDef("R_FOOT", "mAnkleRight", Vec3(0.077f, 0f, -0.041f), Vec3(0.11f, 0.05f, 0.05f)),
    )

    val JOINT_INDEX: Map<String, Int> = JOINTS.withIndex().associate { (i, j) -> j.name to i }

    internal val PARENT_INDEX: IntArray = IntArray(JOINTS.size) { i ->
        JOINTS[i].parent?.let { JOINT_INDEX[it] } ?: -1
    }

    private val REST_POS_FLAT: FloatArray = FloatArray(JOINTS.size * 3).also { out ->
        for (i in JOINTS.indices) {
            val p = JOINTS[i].pos
            val i3 = i * 3
            out[i3] = p.x
            out[i3 + 1] = p.y
            out[i3 + 2] = p.z
        }
    }

    private val IS_COLLISION_VOLUME: BooleanArray = BooleanArray(JOINTS.size) { i ->
        val s = JOINTS[i].scale
        s.x != 1f || s.y != 1f || s.z != 1f
    }

    private val IDX_PELVIS = JOINT_INDEX.getValue("mPelvis")
    private val IDX_TORSO = JOINT_INDEX.getValue("mTorso")
    private val IDX_CHEST = JOINT_INDEX.getValue("mChest")
    private val IDX_HEAD = JOINT_INDEX.getValue("mHead")
    private val IDX_COLLAR_LEFT = JOINT_INDEX.getValue("mCollarLeft")
    private val IDX_COLLAR_RIGHT = JOINT_INDEX.getValue("mCollarRight")
    private val IDX_SHOULDER_LEFT = JOINT_INDEX.getValue("mShoulderLeft")
    private val IDX_SHOULDER_RIGHT = JOINT_INDEX.getValue("mShoulderRight")
    private val IDX_ELBOW_LEFT = JOINT_INDEX.getValue("mElbowLeft")
    private val IDX_ELBOW_RIGHT = JOINT_INDEX.getValue("mElbowRight")
    private val IDX_HIP_LEFT = JOINT_INDEX.getValue("mHipLeft")
    private val IDX_HIP_RIGHT = JOINT_INDEX.getValue("mHipRight")
    private val IDX_KNEE_LEFT = JOINT_INDEX.getValue("mKneeLeft")
    private val IDX_KNEE_RIGHT = JOINT_INDEX.getValue("mKneeRight")
    private val IDX_ANKLE_LEFT = JOINT_INDEX.getValue("mAnkleLeft")
    private val IDX_ANKLE_RIGHT = JOINT_INDEX.getValue("mAnkleRight")

    private val LEG_LEFT_INDICES = intArrayOf(
        JOINT_INDEX.getValue("mHipLeft"),
        JOINT_INDEX.getValue("mKneeLeft"),
        JOINT_INDEX.getValue("mAnkleLeft"),
        JOINT_INDEX.getValue("mFootLeft"),
    )

    private val LEG_RIGHT_INDICES = intArrayOf(
        JOINT_INDEX.getValue("mHipRight"),
        JOINT_INDEX.getValue("mKneeRight"),
        JOINT_INDEX.getValue("mAnkleRight"),
        JOINT_INDEX.getValue("mFootRight"),
    )

    private val FOOT_LEFT_IDX = JOINT_INDEX.getValue("mFootLeft")
    private val FOOT_RIGHT_IDX = JOINT_INDEX.getValue("mFootRight")

    private val REST_PELVIS_TO_FOOT: Float = -(LEG_LEFT_INDICES.sumOf { JOINTS[it].pos.z.toDouble() }.toFloat())
    private val SOLE_THICKNESS: Float = SOLE_TO_PELVIS - REST_PELVIS_TO_FOOT

    /**
     * Exact parent bone + local offset + base rotation for all 48 body attachment points
     * (`AttachmentPoint` ids 1..30 and 39..55), matching Second Life's `avatar_lad.xml`
     * attachment table. Point 40 (`Avatar Center`) anchors to the avatar root (`bone = null`)
     * so attachments remain level during pelvis animations.
     */
    val ATTACHMENT_ANCHORS: Map<Int, AttachAnchor> = mapOf(
        1 to AttachAnchor("mChest", Vec3(0.06f, 0f, 0.08f)), // Chest
        2 to AttachAnchor("mSkull", Vec3(0f, 0f, 0.04f)), // Skull
        3 to AttachAnchor("mShoulderLeft", Vec3(0f, 0.02f, 0.04f), Quat.fromEulerDegrees(0f, 0f, 90f)), // Left Shoulder
        4 to AttachAnchor("mShoulderRight", Vec3(0f, -0.02f, 0.04f), Quat.fromEulerDegrees(0f, 0f, -90f)), // Right Shoulder
        5 to AttachAnchor("mWristLeft", Vec3(0f, 0.07f, 0f), Quat.fromEulerDegrees(0f, 0f, 90f)), // Left Hand
        6 to AttachAnchor("mWristRight", Vec3(0f, -0.07f, 0f), Quat.fromEulerDegrees(0f, 0f, -90f)), // Right Hand
        7 to AttachAnchor("mFootLeft", Vec3(0f, 0f, 0f)), // Left Foot
        8 to AttachAnchor("mFootRight", Vec3(0f, 0f, 0f)), // Right Foot
        9 to AttachAnchor("mChest", Vec3(-0.08f, 0f, 0.05f), Quat.fromEulerDegrees(0f, 0f, 180f)), // Spine
        10 to AttachAnchor("mPelvis", Vec3(0f, 0f, 0f)), // Pelvis
        11 to AttachAnchor("mHead", Vec3(0.10f, 0f, -0.01f)), // Mouth
        12 to AttachAnchor("mHead", Vec3(0.09f, 0f, -0.05f)), // Chin
        13 to AttachAnchor("mHead", Vec3(0f, 0.08f, 0.05f), Quat.fromEulerDegrees(0f, 0f, 90f)), // Left Ear
        14 to AttachAnchor("mHead", Vec3(0f, -0.08f, 0.05f), Quat.fromEulerDegrees(0f, 0f, -90f)), // Right Ear
        15 to AttachAnchor("mEyeLeft", Vec3(0f, 0f, 0f)), // Left Eyeball
        16 to AttachAnchor("mEyeRight", Vec3(0f, 0f, 0f)), // Right Eyeball
        17 to AttachAnchor("mHead", Vec3(0.11f, 0f, 0.04f)), // Nose
        18 to AttachAnchor("mShoulderRight", Vec3(0f, -0.12f, 0f), Quat.fromEulerDegrees(0f, 0f, -90f)), // R Upper Arm
        19 to AttachAnchor("mElbowRight", Vec3(0f, -0.10f, 0f), Quat.fromEulerDegrees(0f, 0f, -90f)), // R Forearm
        20 to AttachAnchor("mShoulderLeft", Vec3(0f, 0.12f, 0f), Quat.fromEulerDegrees(0f, 0f, 90f)), // L Upper Arm
        21 to AttachAnchor("mElbowLeft", Vec3(0f, 0.10f, 0f), Quat.fromEulerDegrees(0f, 0f, 90f)), // L Forearm
        22 to AttachAnchor("mHipRight", Vec3(0f, -0.06f, 0.02f), Quat.fromEulerDegrees(0f, 0f, -90f)), // Right Hip
        23 to AttachAnchor("mHipRight", Vec3(0f, 0f, -0.22f), Quat.fromEulerDegrees(0f, 0f, -90f)), // R Upper Leg
        24 to AttachAnchor("mKneeRight", Vec3(0f, 0f, -0.22f), Quat.fromEulerDegrees(0f, 0f, -90f)), // R Lower Leg
        25 to AttachAnchor("mHipLeft", Vec3(0f, 0.06f, 0.02f), Quat.fromEulerDegrees(0f, 0f, 90f)), // Left Hip
        26 to AttachAnchor("mHipLeft", Vec3(0f, 0f, -0.22f), Quat.fromEulerDegrees(0f, 0f, 90f)), // L Upper Leg
        27 to AttachAnchor("mKneeLeft", Vec3(0f, 0f, -0.22f), Quat.fromEulerDegrees(0f, 0f, 90f)), // L Lower Leg
        28 to AttachAnchor("mTorso", Vec3(0.08f, 0f, 0.04f)), // Stomach
        29 to AttachAnchor("mChest", Vec3(0.08f, 0.08f, 0.04f)), // Left Pec
        30 to AttachAnchor("mChest", Vec3(0.08f, -0.08f, 0.04f)), // Right Pec
        39 to AttachAnchor("mNeck", Vec3(0f, 0f, 0.04f)), // Neck
        40 to AttachAnchor(null, Vec3.ZERO, Quat.IDENTITY), // Avatar Center (avatar root)
        41 to AttachAnchor("mHandRing1Left", Vec3(0f, 0.02f, 0f), Quat.fromEulerDegrees(0f, 0f, 90f)), // Left Ring Finger
        42 to AttachAnchor("mHandRing1Right", Vec3(0f, -0.02f, 0f), Quat.fromEulerDegrees(0f, 0f, -90f)), // Right Ring Finger
        43 to AttachAnchor("mTail1", Vec3(0f, 0f, 0f), Quat.fromEulerDegrees(0f, 0f, 180f)), // Tail Base
        44 to AttachAnchor("mTail6", Vec3(0f, 0f, 0f), Quat.fromEulerDegrees(0f, 0f, 180f)), // Tail Tip
        45 to AttachAnchor("mWing1Left", Vec3(0f, 0f, 0f), Quat.fromEulerDegrees(0f, 0f, 90f)), // Left Wing
        46 to AttachAnchor("mWing1Right", Vec3(0f, 0f, 0f), Quat.fromEulerDegrees(0f, 0f, -90f)), // Right Wing
        47 to AttachAnchor("mFaceJaw", Vec3(0f, 0f, 0f)), // Jaw
        48 to AttachAnchor("mFaceEar1Left", Vec3(0f, 0f, 0f), Quat.fromEulerDegrees(0f, 0f, 90f)), // Alt Left Ear
        49 to AttachAnchor("mFaceEar1Right", Vec3(0f, 0f, 0f), Quat.fromEulerDegrees(0f, 0f, -90f)), // Alt Right Ear
        50 to AttachAnchor("mFaceEyeAltLeft", Vec3(0f, 0f, 0f)), // Alt Left Eye
        51 to AttachAnchor("mFaceEyeAltRight", Vec3(0f, 0f, 0f)), // Alt Right Eye
        52 to AttachAnchor("mFaceTongueTip", Vec3(0f, 0f, 0f)), // Tongue
        53 to AttachAnchor("mGroin", Vec3(0f, 0f, 0f)), // Groin
        54 to AttachAnchor("mHindLimb4Left", Vec3(0f, 0f, 0f)), // Left Hind Foot
        55 to AttachAnchor("mHindLimb4Right", Vec3(0f, 0f, 0f)), // Right Hind Foot
    )

    /** Bind-pose world (avatar-root) positions of every joint, unscaled (heightScale = 1, pelvis at origin). */
    val REST_POSITIONS: Array<Vec3> = Array(JOINTS.size) { Vec3.ZERO }.also { out ->
        for ((i, j) in JOINTS.withIndex()) {
            val pIdx = j.parent?.let { JOINT_INDEX[it] }
            out[i] = if (pIdx == null) j.pos else out[pIdx] + j.pos
        }
    }

    private const val MAX_JOINT_POS_OVERRIDE_METERS = 3.0f
    private const val JOINT_POS_OVERRIDE_EPSILON = 1e-4f

    /**
     * Extract per-joint local parent-relative position overrides from `alt_inverse_bind_matrix`
     * blocks (meshes uploaded with "Include joint positions", such as Bento mesh heads and
     * custom-proportioned bodies). Skips `mPelvis` (which uses `pelvisOffset`), collision volumes,
     * unknown joints, and unset/non-finite/out-of-range offsets.
     */
    fun extractJointPositionOverrides(skins: Iterable<LlMesh.MeshSkin>): Map<String, Vec3> {
        var out: HashMap<String, Vec3>? = null
        for (skin in skins) {
            val alt = skin.altInverseBind ?: continue
            if (alt.size != skin.jointNames.size) continue
            for (j in skin.jointNames.indices) {
                val name = skin.jointNames[j]
                if (name == "mPelvis") continue
                val idx = JOINT_INDEX[name] ?: continue
                val jDef = JOINTS[idx]
                // Skip collision volume bones: their offsets/scales belong to fitted-mesh morphs.
                if (jDef.scale.x != 1f || jDef.scale.y != 1f || jDef.scale.z != 1f) continue
                if (out != null && name in out) continue
                val m = alt[j]
                if (m.size < 16) continue
                val tx = m[12]
                val ty = m[13]
                val tz = m[14]
                if (!tx.isFinite() || !ty.isFinite() || !tz.isFinite()) continue
                if (kotlin.math.abs(tx) > MAX_JOINT_POS_OVERRIDE_METERS ||
                    kotlin.math.abs(ty) > MAX_JOINT_POS_OVERRIDE_METERS ||
                    kotlin.math.abs(tz) > MAX_JOINT_POS_OVERRIDE_METERS
                ) {
                    continue
                }
                val defaultLenSq = jDef.pos.x * jDef.pos.x + jDef.pos.y * jDef.pos.y + jDef.pos.z * jDef.pos.z
                if (tx == 0f && ty == 0f && tz == 0f && defaultLenSq > 1e-6f) continue
                if (kotlin.math.abs(tx - jDef.pos.x) > JOINT_POS_OVERRIDE_EPSILON ||
                    kotlin.math.abs(ty - jDef.pos.y) > JOINT_POS_OVERRIDE_EPSILON ||
                    kotlin.math.abs(tz - jDef.pos.z) > JOINT_POS_OVERRIDE_EPSILON
                ) {
                    val map = out ?: HashMap<String, Vec3>().also { out = it }
                    map[name] = Vec3(tx, ty, tz)
                }
            }
        }
        return out ?: emptyMap()
    }

    /** Convenience overload extracting joint position overrides from a single [LlMesh.MeshSkin]. */
    fun extractJointPositionOverrides(skin: LlMesh.MeshSkin): Map<String, Vec3> = if (skin.altInverseBind == null) emptyMap() else extractJointPositionOverrides(listOf(skin))

    /**
     * Procedural local rotations for [motion] at [phaseSeconds] — the locomotion
     * pose `.anim` blends start from (see [AnimationPlayer.evaluate]'s
     * `baseRotations`): idle breathing, walk/run swing, sit, fly, hover/fall/jump,
     * crouch. Joints not listed keep bind pose. Pure: the same inputs give the
     * same map. Factored out of [computePose] so callers can feed the procedural
     * pose to the player before the blended pose is applied.
     */
    fun proceduralLocalRotations(motion: AvatarMotionPose, phaseSeconds: Float): Map<String, Quat> {
        val localRot = HashMap<String, Quat>(18)
        when (motion) {
            AvatarMotionPose.STAND -> {
                val breath = sin(phaseSeconds * 1.4f)
                localRot["mTorso"] = euler(0f, 0.015f * breath, 0f)
                localRot["mChest"] = euler(0f, 0.02f * breath, 0f)
                localRot["mHead"] = euler(0f, -0.02f * breath, 0.025f * sin(phaseSeconds * 0.55f))
                // Natural relaxed arms down at the sides (rotated down from T-pose +/-Y toward -Z).
                localRot["mCollarLeft"] = euler(-0.14f, 0f, 0f)
                localRot["mCollarRight"] = euler(0.14f, 0f, 0f)
                localRot["mShoulderLeft"] = euler(-1.14f, -0.04f, -0.05f)
                localRot["mShoulderRight"] = euler(1.14f, -0.04f, 0.05f)
                localRot["mElbowLeft"] = euler(-0.10f, -0.18f, 0.14f)
                localRot["mElbowRight"] = euler(0.10f, -0.18f, -0.14f)
            }

            AvatarMotionPose.WALK, AvatarMotionPose.RUN -> {
                val freq = if (motion == AvatarMotionPose.RUN) 9.5f else 6.2f
                val stride = if (motion == AvatarMotionPose.RUN) 0.62f else 0.38f
                val armSwing = if (motion == AvatarMotionPose.RUN) 0.55f else 0.30f
                val s = sin(phaseSeconds * freq)
                localRot["mPelvis"] = euler(0f, if (motion == AvatarMotionPose.RUN) 0.12f else 0.04f, 0.06f * s)
                localRot["mChest"] = euler(0f, 0.04f, -0.08f * s)
                // Legs: negative Y rotation swings leg forward (+X); positive knee Y bends calf back (-X).
                localRot["mHipLeft"] = euler(0f, -stride * s, 0f)
                localRot["mHipRight"] = euler(0f, stride * s, 0f)
                localRot["mKneeLeft"] = euler(0f, (stride * 0.85f * (-s).coerceAtLeast(0f)) + 0.08f, 0f)
                localRot["mKneeRight"] = euler(0f, (stride * 0.85f * s.coerceAtLeast(0f)) + 0.08f, 0f)
                // Opposite arm swing
                localRot["mCollarLeft"] = euler(-0.14f, 0f, 0f)
                localRot["mCollarRight"] = euler(0.14f, 0f, 0f)
                localRot["mShoulderLeft"] = euler(-1.12f, armSwing * s, -0.05f)
                localRot["mShoulderRight"] = euler(1.12f, -armSwing * s, 0.05f)
                localRot["mElbowLeft"] = euler(-0.10f, if (motion == AvatarMotionPose.RUN) -0.95f else -0.35f, 0.12f)
                localRot["mElbowRight"] = euler(0.10f, if (motion == AvatarMotionPose.RUN) -0.95f else -0.35f, -0.12f)
            }

            AvatarMotionPose.SIT, AvatarMotionPose.SIT_GROUND -> {
                localRot["mTorso"] = euler(0f, 0.06f, 0f)
                localRot["mHipLeft"] = euler(0.06f, -1.48f, 0.08f)
                localRot["mHipRight"] = euler(-0.06f, -1.48f, -0.08f)
                localRot["mKneeLeft"] = euler(0f, if (motion == AvatarMotionPose.SIT_GROUND) 1.85f else 1.45f, 0f)
                localRot["mKneeRight"] = euler(0f, if (motion == AvatarMotionPose.SIT_GROUND) 1.85f else 1.45f, 0f)
                localRot["mCollarLeft"] = euler(-0.12f, 0f, 0f)
                localRot["mCollarRight"] = euler(0.12f, 0f, 0f)
                localRot["mShoulderLeft"] = euler(-1.05f, -0.22f, -0.08f)
                localRot["mShoulderRight"] = euler(1.05f, -0.22f, 0.08f)
                localRot["mElbowLeft"] = euler(-0.12f, -0.55f, 0.20f)
                localRot["mElbowRight"] = euler(0.12f, -0.55f, -0.20f)
            }

            AvatarMotionPose.FLY -> {
                val bob = sin(phaseSeconds * 2.1f)
                localRot["mPelvis"] = euler(0f, 0.52f, 0f)
                localRot["mChest"] = euler(0f, -0.15f, 0f)
                localRot["mHead"] = euler(0f, -0.32f, 0f)
                localRot["mHipLeft"] = euler(0f, 0.16f + 0.06f * bob, 0f)
                localRot["mHipRight"] = euler(0f, 0.24f - 0.06f * bob, 0f)
                localRot["mKneeLeft"] = euler(0f, 0.22f, 0f)
                localRot["mKneeRight"] = euler(0f, 0.34f, 0f)
                localRot["mShoulderLeft"] = euler(-0.85f, 0.28f, -0.15f)
                localRot["mShoulderRight"] = euler(0.85f, 0.28f, 0.15f)
                localRot["mElbowLeft"] = euler(-0.10f, -0.30f, 0.10f)
                localRot["mElbowRight"] = euler(0.10f, -0.30f, -0.10f)
            }

            AvatarMotionPose.HOVER, AvatarMotionPose.FALL, AvatarMotionPose.JUMP -> {
                val bob = sin(phaseSeconds * 2.2f)
                localRot["mHipLeft"] = euler(0f, -0.22f, 0f)
                localRot["mHipRight"] = euler(0f, 0.14f, 0f)
                localRot["mKneeLeft"] = euler(0f, 0.45f, 0f)
                localRot["mKneeRight"] = euler(0f, 0.28f, 0f)
                localRot["mShoulderLeft"] = euler(-0.88f, -0.05f, -0.10f)
                localRot["mShoulderRight"] = euler(0.88f, -0.05f, 0.10f)
                localRot["mElbowLeft"] = euler(-0.12f, -0.38f, 0.16f)
                localRot["mElbowRight"] = euler(0.12f, -0.38f, -0.16f)
            }

            AvatarMotionPose.CROUCH -> {
                localRot["mTorso"] = euler(0f, 0.25f, 0f)
                localRot["mHipLeft"] = euler(0f, -0.82f, 0f)
                localRot["mHipRight"] = euler(0f, -0.82f, 0f)
                localRot["mKneeLeft"] = euler(0f, 1.42f, 0f)
                localRot["mKneeRight"] = euler(0f, 1.42f, 0f)
                localRot["mAnkleLeft"] = euler(0f, -0.58f, 0f)
                localRot["mAnkleRight"] = euler(0f, -0.58f, 0f)
                localRot["mShoulderLeft"] = euler(-1.05f, -0.18f, -0.05f)
                localRot["mShoulderRight"] = euler(1.05f, -0.18f, 0.05f)
                localRot["mElbowLeft"] = euler(-0.10f, -0.45f, 0.14f)
                localRot["mElbowRight"] = euler(0.10f, -0.45f, -0.14f)
            }
        }
        return localRot
    }

    /**
     * Procedural pelvis-height offset for [motion] at [phaseSeconds], scaled by
     * [hScale] (avatar height / [REST_HEIGHT]). The only procedural term that
     * depends on the height scale, so it lives apart from
     * [proceduralLocalRotations]; the two halves must stay in sync — both are
     * the same motion spec, split by what they depend on.
     */
    fun proceduralPelvisOffsetZ(motion: AvatarMotionPose, phaseSeconds: Float, hScale: Float): Float = when (motion) {
        AvatarMotionPose.WALK, AvatarMotionPose.RUN -> {
            val freq = if (motion == AvatarMotionPose.RUN) 9.5f else 6.2f
            val c = cos(phaseSeconds * freq)
            kotlin.math.abs(c) * (if (motion == AvatarMotionPose.RUN) 0.05f else 0.025f) * hScale
        }

        AvatarMotionPose.SIT -> -0.30f * hScale

        AvatarMotionPose.SIT_GROUND -> -0.58f * hScale

        AvatarMotionPose.FLY -> 0.05f * sin(phaseSeconds * 2.1f) * hScale

        AvatarMotionPose.HOVER, AvatarMotionPose.FALL, AvatarMotionPose.JUMP ->
            0.04f * sin(phaseSeconds * 2.2f) * hScale

        AvatarMotionPose.CROUCH -> -0.32f * hScale

        else -> 0f
    }

    /**
     * Parametric vertical offset (meters) from the avatar's bounding-box center to eye level
     * in avatar-root space, matching [computePose] for standing, sitting, and crouching postures
     * without transient locomotion bobbing.
     */
    fun eyeOffsetZ(
        avatarScaleZ: Float,
        hoverZ: Float = 0f,
        motion: AvatarMotionPose = AvatarMotionPose.STAND,
    ): Float {
        val clampedH = if (avatarScaleZ.isFinite() && avatarScaleZ > 0.2f) avatarScaleZ.coerceIn(0.6f, 4.0f) else REST_HEIGHT
        val hScale = clampedH / REST_HEIGHT
        val clampedHover = if (hoverZ.isFinite()) hoverZ.coerceIn(-2f, 2f) else 0f
        val pelvisBaseZ = -0.5f * clampedH + SOLE_TO_PELVIS * hScale + clampedHover
        val staticPostureOffsetZ = when (motion) {
            AvatarMotionPose.SIT -> -0.30f * hScale
            AvatarMotionPose.CROUCH -> -0.32f * hScale
            AvatarMotionPose.SIT_GROUND -> -0.58f * hScale
            else -> 0f
        }
        return pelvisBaseZ + staticPostureOffsetZ + PELVIS_TO_EYE * hScale
    }

    /**
     * Reset `workspace.localRot` to identity `(0, 0, 0, 1)` for all joints and clear animation
     * workspace outputs without writing procedural locomotion rotations.
     */
    fun resetWorkspaceLocalRotationsToIdentity(workspace: AvatarPoseWorkspace) {
        val localRot = workspace.localRot
        val count = JOINTS.size
        for (i in 0 until count) {
            val i4 = i * 4
            localRot[i4] = 0f
            localRot[i4 + 1] = 0f
            localRot[i4 + 2] = 0f
            localRot[i4 + 3] = 1f
        }
        workspace.clearAnimWorkspace()
    }

    /**
     * Reset `workspace.localRot` to identity `(0, 0, 0, 1)` for all joints, clear animation
     * workspace outputs, and write procedural locomotion rotations directly into
     * `workspace.localRot` without allocating a map or [Quat]s.
     */
    fun writeProceduralLocalRotationsInto(
        workspace: AvatarPoseWorkspace,
        motion: AvatarMotionPose,
        phaseSeconds: Float,
    ) {
        resetWorkspaceLocalRotationsToIdentity(workspace)
        writeProceduralLocalRotations(motion, phaseSeconds, workspace.localRot)
    }

    /** Write procedural local rotations directly into a flat quaternion buffer (`JOINTS.size * 4`). */
    private fun writeProceduralLocalRotations(motion: AvatarMotionPose, phaseSeconds: Float, outLocalRot: FloatArray) {
        when (motion) {
            AvatarMotionPose.STAND -> {
                val breath = sin(phaseSeconds * 1.4f)
                writeEuler(outLocalRot, IDX_TORSO, 0f, 0.015f * breath, 0f)
                writeEuler(outLocalRot, IDX_CHEST, 0f, 0.02f * breath, 0f)
                writeEuler(outLocalRot, IDX_HEAD, 0f, -0.02f * breath, 0.025f * sin(phaseSeconds * 0.55f))
                writeEuler(outLocalRot, IDX_COLLAR_LEFT, -0.14f, 0f, 0f)
                writeEuler(outLocalRot, IDX_COLLAR_RIGHT, 0.14f, 0f, 0f)
                writeEuler(outLocalRot, IDX_SHOULDER_LEFT, -1.14f, -0.04f, -0.05f)
                writeEuler(outLocalRot, IDX_SHOULDER_RIGHT, 1.14f, -0.04f, 0.05f)
                writeEuler(outLocalRot, IDX_ELBOW_LEFT, -0.10f, -0.18f, 0.14f)
                writeEuler(outLocalRot, IDX_ELBOW_RIGHT, 0.10f, -0.18f, -0.14f)
            }

            AvatarMotionPose.WALK, AvatarMotionPose.RUN -> {
                val freq = if (motion == AvatarMotionPose.RUN) 9.5f else 6.2f
                val stride = if (motion == AvatarMotionPose.RUN) 0.62f else 0.38f
                val armSwing = if (motion == AvatarMotionPose.RUN) 0.55f else 0.30f
                val s = sin(phaseSeconds * freq)
                writeEuler(outLocalRot, IDX_PELVIS, 0f, if (motion == AvatarMotionPose.RUN) 0.12f else 0.04f, 0.06f * s)
                writeEuler(outLocalRot, IDX_CHEST, 0f, 0.04f, -0.08f * s)
                writeEuler(outLocalRot, IDX_HIP_LEFT, 0f, -stride * s, 0f)
                writeEuler(outLocalRot, IDX_HIP_RIGHT, 0f, stride * s, 0f)
                writeEuler(outLocalRot, IDX_KNEE_LEFT, 0f, (stride * 0.85f * (-s).coerceAtLeast(0f)) + 0.08f, 0f)
                writeEuler(outLocalRot, IDX_KNEE_RIGHT, 0f, (stride * 0.85f * s.coerceAtLeast(0f)) + 0.08f, 0f)
                writeEuler(outLocalRot, IDX_COLLAR_LEFT, -0.14f, 0f, 0f)
                writeEuler(outLocalRot, IDX_COLLAR_RIGHT, 0.14f, 0f, 0f)
                writeEuler(outLocalRot, IDX_SHOULDER_LEFT, -1.12f, armSwing * s, -0.05f)
                writeEuler(outLocalRot, IDX_SHOULDER_RIGHT, 1.12f, -armSwing * s, 0.05f)
                writeEuler(outLocalRot, IDX_ELBOW_LEFT, -0.10f, if (motion == AvatarMotionPose.RUN) -0.95f else -0.35f, 0.12f)
                writeEuler(outLocalRot, IDX_ELBOW_RIGHT, 0.10f, if (motion == AvatarMotionPose.RUN) -0.95f else -0.35f, -0.12f)
            }

            AvatarMotionPose.SIT, AvatarMotionPose.SIT_GROUND -> {
                writeEuler(outLocalRot, IDX_TORSO, 0f, 0.06f, 0f)
                writeEuler(outLocalRot, IDX_HIP_LEFT, 0.06f, -1.48f, 0.08f)
                writeEuler(outLocalRot, IDX_HIP_RIGHT, -0.06f, -1.48f, -0.08f)
                val kneeBend = if (motion == AvatarMotionPose.SIT_GROUND) 1.85f else 1.45f
                writeEuler(outLocalRot, IDX_KNEE_LEFT, 0f, kneeBend, 0f)
                writeEuler(outLocalRot, IDX_KNEE_RIGHT, 0f, kneeBend, 0f)
                writeEuler(outLocalRot, IDX_COLLAR_LEFT, -0.12f, 0f, 0f)
                writeEuler(outLocalRot, IDX_COLLAR_RIGHT, 0.12f, 0f, 0f)
                writeEuler(outLocalRot, IDX_SHOULDER_LEFT, -1.05f, -0.22f, -0.08f)
                writeEuler(outLocalRot, IDX_SHOULDER_RIGHT, 1.05f, -0.22f, 0.08f)
                writeEuler(outLocalRot, IDX_ELBOW_LEFT, -0.12f, -0.55f, 0.20f)
                writeEuler(outLocalRot, IDX_ELBOW_RIGHT, 0.12f, -0.55f, -0.20f)
            }

            AvatarMotionPose.FLY -> {
                val bob = sin(phaseSeconds * 2.1f)
                writeEuler(outLocalRot, IDX_PELVIS, 0f, 0.52f, 0f)
                writeEuler(outLocalRot, IDX_CHEST, 0f, -0.15f, 0f)
                writeEuler(outLocalRot, IDX_HEAD, 0f, -0.32f, 0f)
                writeEuler(outLocalRot, IDX_HIP_LEFT, 0f, 0.16f + 0.06f * bob, 0f)
                writeEuler(outLocalRot, IDX_HIP_RIGHT, 0f, 0.24f - 0.06f * bob, 0f)
                writeEuler(outLocalRot, IDX_KNEE_LEFT, 0f, 0.22f, 0f)
                writeEuler(outLocalRot, IDX_KNEE_RIGHT, 0f, 0.34f, 0f)
                writeEuler(outLocalRot, IDX_SHOULDER_LEFT, -0.85f, 0.28f, -0.15f)
                writeEuler(outLocalRot, IDX_SHOULDER_RIGHT, 0.85f, 0.28f, 0.15f)
                writeEuler(outLocalRot, IDX_ELBOW_LEFT, -0.10f, -0.30f, 0.10f)
                writeEuler(outLocalRot, IDX_ELBOW_RIGHT, 0.10f, -0.30f, -0.10f)
            }

            AvatarMotionPose.HOVER, AvatarMotionPose.FALL, AvatarMotionPose.JUMP -> {
                writeEuler(outLocalRot, IDX_HIP_LEFT, 0f, -0.22f, 0f)
                writeEuler(outLocalRot, IDX_HIP_RIGHT, 0f, 0.14f, 0f)
                writeEuler(outLocalRot, IDX_KNEE_LEFT, 0f, 0.45f, 0f)
                writeEuler(outLocalRot, IDX_KNEE_RIGHT, 0f, 0.28f, 0f)
                writeEuler(outLocalRot, IDX_SHOULDER_LEFT, -0.88f, -0.05f, -0.10f)
                writeEuler(outLocalRot, IDX_SHOULDER_RIGHT, 0.88f, -0.05f, 0.10f)
                writeEuler(outLocalRot, IDX_ELBOW_LEFT, -0.12f, -0.38f, 0.16f)
                writeEuler(outLocalRot, IDX_ELBOW_RIGHT, 0.12f, -0.38f, -0.16f)
            }

            AvatarMotionPose.CROUCH -> {
                writeEuler(outLocalRot, IDX_TORSO, 0f, 0.25f, 0f)
                writeEuler(outLocalRot, IDX_HIP_LEFT, 0f, -0.82f, 0f)
                writeEuler(outLocalRot, IDX_HIP_RIGHT, 0f, -0.82f, 0f)
                writeEuler(outLocalRot, IDX_KNEE_LEFT, 0f, 1.42f, 0f)
                writeEuler(outLocalRot, IDX_KNEE_RIGHT, 0f, 1.42f, 0f)
                writeEuler(outLocalRot, IDX_ANKLE_LEFT, 0f, -0.58f, 0f)
                writeEuler(outLocalRot, IDX_ANKLE_RIGHT, 0f, -0.58f, 0f)
                writeEuler(outLocalRot, IDX_SHOULDER_LEFT, -1.05f, -0.18f, -0.05f)
                writeEuler(outLocalRot, IDX_SHOULDER_RIGHT, 1.05f, -0.18f, 0.05f)
                writeEuler(outLocalRot, IDX_ELBOW_LEFT, -0.10f, -0.45f, 0.14f)
                writeEuler(outLocalRot, IDX_ELBOW_RIGHT, 0.10f, -0.45f, -0.14f)
            }
        }
    }

    /**
     * Transform-only forward kinematics pass updating `workspace.worldPos` and
     * `workspace.worldRot` in-place from `workspace.localOffsets`, `workspace.extraPos`,
     * and `workspace.localRot`. Because [JOINTS] is in strict topological parent-before-child
     * order, starting at [startIdx] updates that joint and all of its descendants.
     */
    internal fun runTransformFk(
        workspace: AvatarPoseWorkspace,
        pelvisZ: Float,
        startIdx: Int = 0,
    ) {
        val worldPos = workspace.worldPos
        val worldRot = workspace.worldRot
        val localOffsets = workspace.localOffsets
        val localRot = workspace.localRot
        val extraPos = workspace.extraPos
        val hasExtra = workspace.hasExtraPos
        val parentIndex = PARENT_INDEX
        val count = JOINTS.size

        for (i in startIdx until count) {
            val i3 = i * 3
            val i4 = i * 4
            val ox: Float
            val oy: Float
            val oz: Float
            if (hasExtra) {
                ox = localOffsets[i3] + extraPos[i3]
                oy = localOffsets[i3 + 1] + extraPos[i3 + 1]
                oz = localOffsets[i3 + 2] + extraPos[i3 + 2]
            } else {
                ox = localOffsets[i3]
                oy = localOffsets[i3 + 1]
                oz = localOffsets[i3 + 2]
            }
            val lrx = localRot[i4]
            val lry = localRot[i4 + 1]
            val lrz = localRot[i4 + 2]
            val lrw = localRot[i4 + 3]

            val pIdx = parentIndex[i]
            if (pIdx < 0) {
                worldPos[i3] = ox
                worldPos[i3 + 1] = oy
                worldPos[i3 + 2] = pelvisZ + oz
                worldRot[i4] = lrx
                worldRot[i4 + 1] = lry
                worldRot[i4 + 2] = lrz
                worldRot[i4 + 3] = lrw
            } else {
                val p3 = pIdx * 3
                val p4 = pIdx * 4
                val pqx = worldRot[p4]
                val pqy = worldRot[p4 + 1]
                val pqz = worldRot[p4 + 2]
                val pqw = worldRot[p4 + 3]

                // pRot.rotate(offset): t = 2 * cross(u, v); out = v + w * t + cross(u, t)
                val tx = 2f * (pqy * oz - pqz * oy)
                val ty = 2f * (pqz * ox - pqx * oz)
                val tz = 2f * (pqx * oy - pqy * ox)
                worldPos[i3] = worldPos[p3] + ox + pqw * tx + (pqy * tz - pqz * ty)
                worldPos[i3 + 1] = worldPos[p3 + 1] + oy + pqw * ty + (pqz * tx - pqx * tz)
                worldPos[i3 + 2] = worldPos[p3 + 2] + oz + pqw * tz + (pqx * ty - pqy * tx)

                // (pRot * lRot).normalized()
                val rx = pqw * lrx + pqx * lrw + pqy * lrz - pqz * lry
                val ry = pqw * lry - pqx * lrz + pqy * lrw + pqz * lrx
                val rz = pqw * lrz + pqx * lry - pqy * lrx + pqz * lrw
                val rw = pqw * lrw - pqx * lrx - pqy * lry - pqz * lrz
                val len = sqrt(rx * rx + ry * ry + rz * rz + rw * rw)
                if (len > 1e-6f) {
                    val inv = 1f / len
                    worldRot[i4] = rx * inv
                    worldRot[i4 + 1] = ry * inv
                    worldRot[i4 + 2] = rz * inv
                    worldRot[i4 + 3] = rw * inv
                } else {
                    worldRot[i4] = 0f
                    worldRot[i4 + 1] = 0f
                    worldRot[i4 + 2] = 0f
                    worldRot[i4 + 3] = 1f
                }
            }
        }
    }

    /**
     * Reset [workspace] to a clean, undeformed rest bind pose with zero per-frame matrix allocations,
     * clearing any animation position offsets, poser rotations, and deformed joint position overrides.
     */
    fun resetWorkspaceToBindPose(
        workspace: AvatarPoseWorkspace,
        avatarScaleZ: Float = REST_HEIGHT,
        hoverZ: Float = 0f,
        shapeMorph: AvatarShapeMorph? = null,
    ): AvatarPose {
        workspace.extraPos.fill(0f)
        workspace.hasExtraPos = false
        workspace.overridePresent.fill(false)
        workspace.overridePos.fill(0f)
        workspace.clearAnimWorkspace()
        workspace.constraintStateCount = 0
        return computePoseInto(
            workspace = workspace,
            avatarScaleZ = avatarScaleZ,
            hoverZ = hoverZ,
            motion = AvatarMotionPose.STAND,
            phaseSeconds = 0f,
            blendedPose = null,
            shapeMorph = shapeMorph,
            jointPosOverrides = emptyMap(),
            poserOverrides = emptyMap(),
            collisionPlane = null,
            avatarWorldPos = null,
            proceduralRotations = null,
            indexedJointPosOverrides = IndexedJointPosOverrides.EMPTY,
        )
    }

    /**
     * Compute a live posed skeleton in avatar-root space, writing all joint transforms and
     * flat 4x4 matrices into [workspace] and returning `workspace.pose`.
     *
     * Callers owning a per-entity [AvatarPoseWorkspace] on the render thread avoid per-frame
     * matrix, vector, and quaternion allocations.
     */
    fun computePoseInto(
        workspace: AvatarPoseWorkspace,
        avatarScaleZ: Float,
        hoverZ: Float = 0f,
        motion: AvatarMotionPose = AvatarMotionPose.STAND,
        phaseSeconds: Float = 0f,
        blendedPose: BlendedPose? = null,
        shapeMorph: AvatarShapeMorph? = null,
        jointPosOverrides: Map<String, Vec3> = emptyMap(),
        poserOverrides: Map<String, Quat> = emptyMap(),
        collisionPlane: Vec4? = null,
        avatarWorldPos: Vec3? = null,
        proceduralRotations: Map<String, Quat>? = null,
        indexedJointPosOverrides: IndexedJointPosOverrides? = null,
        useWorkspaceAnim: Boolean = false,
    ): AvatarPose {
        val baseH = if (avatarScaleZ.isFinite() && avatarScaleZ > 0.2f) avatarScaleZ.coerceIn(0.6f, 4.0f) else REST_HEIGHT
        val visualParamsDriveHeight = shapeMorph?.hasVisualParams == true
        val morphHeightScale = if (visualParamsDriveHeight) {
            1f
        } else {
            shapeMorph?.heightScale?.takeIf { it.isFinite() && it > 0f } ?: 1f
        }
        val clampedH = (baseH * morphHeightScale).coerceIn(0.6f, 4.0f)
        val hScale = clampedH / REST_HEIGHT
        val fallbackZScale = if (visualParamsDriveHeight) 1f else hScale
        val resolvedHover = if (hoverZ.isFinite()) hoverZ.coerceIn(-2f, 2f) else 0f

        val count = JOINTS.size
        val parentIndex = PARENT_INDEX
        val worldScale = workspace.worldScale

        // Propagate morph scales topologically (parent before child).
        // Standard/Bento joints inherit parent worldScale; fitted-mesh collision volumes keep
        // unpropagated local shapeMorph scales so they do not double-scale.
        val indexedScales = shapeMorph?.indexedScales
        if (indexedScales == null) {
            worldScale.fill(1f)
        } else {
            val isCollisionVolume = IS_COLLISION_VOLUME
            for (i in 0 until count) {
                val i3 = i * 3
                val msx = indexedScales[i3]
                val msy = indexedScales[i3 + 1]
                val msz = indexedScales[i3 + 2]
                if (isCollisionVolume[i]) {
                    worldScale[i3] = msx
                    worldScale[i3 + 1] = msy
                    worldScale[i3 + 2] = msz
                } else {
                    val pIdx = parentIndex[i]
                    if (pIdx < 0) {
                        worldScale[i3] = msx
                        worldScale[i3 + 1] = msy
                        worldScale[i3 + 2] = msz
                    } else {
                        val p3 = pIdx * 3
                        worldScale[i3] = worldScale[p3] * msx
                        worldScale[i3 + 1] = worldScale[p3 + 1] * msy
                        worldScale[i3 + 2] = worldScale[p3 + 2] * msz
                    }
                }
            }
        }

        // Resolve dense joint position overrides (pre-indexed or sparsely populated from map).
        val overridePresent: BooleanArray?
        val overridePositions: FloatArray?
        if (indexedJointPosOverrides != null) {
            if (indexedJointPosOverrides.present.isNotEmpty()) {
                overridePresent = indexedJointPosOverrides.present
                overridePositions = indexedJointPosOverrides.positions
            } else {
                overridePresent = null
                overridePositions = null
            }
        } else if (jointPosOverrides.isNotEmpty()) {
            val pres = workspace.overridePresent
            val pos = workspace.overridePos
            pres.fill(false)
            for ((name, p) in jointPosOverrides) {
                val idx = JOINT_INDEX[name] ?: continue
                pres[idx] = true
                val i3 = idx * 3
                pos[i3] = p.x
                pos[i3 + 1] = p.y
                pos[i3 + 2] = p.z
            }
            overridePresent = pres
            overridePositions = pos
        } else {
            overridePresent = null
            overridePositions = null
        }

        // Per-joint local offsets in parent space (rest/override + shape morph + `.anim`
        // position tracks), scaled component-wise by parent worldScale.
        val localOffsets = workspace.localOffsets
        val restPos = REST_POS_FLAT
        val indexedOffsets = shapeMorph?.indexedOffsets
        for (i in 0 until count) {
            val i3 = i * 3
            val baseX: Float
            val baseY: Float
            val baseZ: Float
            if (overridePresent != null && overridePresent[i]) {
                baseX = overridePositions!![i3]
                baseY = overridePositions[i3 + 1]
                baseZ = overridePositions[i3 + 2]
            } else {
                baseX = restPos[i3]
                baseY = restPos[i3 + 1]
                baseZ = restPos[i3 + 2] * fallbackZScale
            }
            val offX: Float
            val offY: Float
            val offZ: Float
            if (indexedOffsets != null) {
                offX = baseX + indexedOffsets[i3]
                offY = baseY + indexedOffsets[i3 + 1]
                offZ = baseZ + indexedOffsets[i3 + 2]
            } else {
                offX = baseX
                offY = baseY
                offZ = baseZ
            }
            val pIdx = parentIndex[i]
            if (pIdx < 0) {
                localOffsets[i3] = offX
                localOffsets[i3 + 1] = offY
                localOffsets[i3 + 2] = offZ
            } else {
                val p3 = pIdx * 3
                localOffsets[i3] = offX * worldScale[p3]
                localOffsets[i3 + 1] = offY * worldScale[p3 + 1]
                localOffsets[i3 + 2] = offZ * worldScale[p3 + 2]
            }
        }

        // Derive effective pelvis-to-sole distance from static (non-anim) leg offsets so soles stay
        // grounded at `-0.5 * clampedH` for short and tall avatars under both VisualParams height
        // and fallback Z-only scaling.
        // Note: `localOffsets` currently holds the exact static (non-anim) scaled offsets!
        var leftLegZ = 0f
        for (idx in LEG_LEFT_INDICES) leftLegZ += localOffsets[idx * 3 + 2]
        var rightLegZ = 0f
        for (idx in LEG_RIGHT_INDICES) rightLegZ += localOffsets[idx * 3 + 2]
        val avgLegZ = -0.5f * (leftLegZ + rightLegZ)

        // Now add `.anim` position tracks sparsely on top of the static local offsets.
        var animControlsPelvisPos = false
        if (useWorkspaceAnim) {
            val animPosCount = workspace.animPosCount
            if (animPosCount > 0) {
                val animPosJointIndices = workspace.animPosJointIndices
                val animPos = workspace.animPos
                for (k in 0 until animPosCount) {
                    val idx = animPosJointIndices[k]
                    if (idx == IDX_PELVIS) animControlsPelvisPos = true
                    val i3 = idx * 3
                    val k3 = k * 3
                    val pIdx = parentIndex[idx]
                    if (pIdx < 0) {
                        localOffsets[i3] += animPos[k3]
                        localOffsets[i3 + 1] += animPos[k3 + 1]
                        localOffsets[i3 + 2] += animPos[k3 + 2]
                    } else {
                        val p3 = pIdx * 3
                        localOffsets[i3] += animPos[k3] * worldScale[p3]
                        localOffsets[i3 + 1] += animPos[k3 + 1] * worldScale[p3 + 1]
                        localOffsets[i3 + 2] += animPos[k3 + 2] * worldScale[p3 + 2]
                    }
                }
            }
        } else if (blendedPose != null && blendedPose.positions.isNotEmpty()) {
            for ((name, animOff) in blendedPose.positions) {
                val idx = JOINT_INDEX[name] ?: continue
                if (idx == IDX_PELVIS) animControlsPelvisPos = true
                val i3 = idx * 3
                val pIdx = parentIndex[idx]
                if (pIdx < 0) {
                    localOffsets[i3] += animOff.x
                    localOffsets[i3 + 1] += animOff.y
                    localOffsets[i3 + 2] += animOff.z
                } else {
                    val p3 = pIdx * 3
                    localOffsets[i3] += animOff.x * worldScale[p3]
                    localOffsets[i3 + 1] += animOff.y * worldScale[p3 + 1]
                    localOffsets[i3 + 2] += animOff.z * worldScale[p3 + 2]
                }
            }
        }

        val soleThicknessScale = if (visualParamsDriveHeight) {
            0.5f * (worldScale[FOOT_LEFT_IDX * 3 + 2] + worldScale[FOOT_RIGHT_IDX * 3 + 2])
        } else {
            fallbackZScale
        }
        val effectiveSoleToPelvis = (avgLegZ + SOLE_THICKNESS * soleThicknessScale).coerceAtLeast(0.2f)
        val legHeightScale = effectiveSoleToPelvis / SOLE_TO_PELVIS
        val defaultSoleZ = -0.5f * clampedH
        val groundedSoleZ = resolveGroundedSoleZ(
            defaultSoleZ = defaultSoleZ,
            clampedH = clampedH,
            motion = motion,
            collisionPlane = collisionPlane,
            avatarWorldPos = avatarWorldPos,
        )
        val pelvisBaseZ = groundedSoleZ + effectiveSoleToPelvis + resolvedHover

        val pelvisOffsetZ = proceduralPelvisOffsetZ(motion, phaseSeconds, legHeightScale)
        val effectivePelvisOffsetZ = if (animControlsPelvisPos) 0f else pelvisOffsetZ
        val pelvisZ = pelvisBaseZ + effectivePelvisOffsetZ

        // Reset local rotations to identity (0, 0, 0, 1) and apply procedural rotations,
        // unless `useWorkspaceAnim` is set (in which case `workspace.localRot` already holds
        // procedural rotations blended with normalized `.anim` rotations).
        val localRot = workspace.localRot
        if (!useWorkspaceAnim) {
            for (i in 0 until count) {
                val i4 = i * 4
                localRot[i4] = 0f
                localRot[i4 + 1] = 0f
                localRot[i4 + 2] = 0f
                localRot[i4 + 3] = 1f
            }
            if (proceduralRotations != null) {
                for ((jointName, q) in proceduralRotations) {
                    val idx = JOINT_INDEX[jointName] ?: continue
                    val i4 = idx * 4
                    localRot[i4] = q.x
                    localRot[i4 + 1] = q.y
                    localRot[i4 + 2] = q.z
                    localRot[i4 + 3] = q.w
                }
            } else {
                writeProceduralLocalRotations(motion, phaseSeconds, localRot)
            }

            // Layer real decoded `.anim` keyframe rotations on top of procedural locomotion.
            if (blendedPose != null && blendedPose.rotations.isNotEmpty()) {
                for ((jointName, q) in blendedPose.rotations) {
                    val idx = JOINT_INDEX[jointName] ?: continue
                    val i4 = idx * 4
                    val len = sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
                    if (len > 1e-6f) {
                        val inv = 1f / len
                        localRot[i4] = q.x * inv
                        localRot[i4 + 1] = q.y * inv
                        localRot[i4 + 2] = q.z * inv
                        localRot[i4 + 3] = q.w * inv
                    } else {
                        localRot[i4] = 0f
                        localRot[i4 + 1] = 0f
                        localRot[i4 + 2] = 0f
                        localRot[i4 + 3] = 1f
                    }
                }
            }
        }

        // Layer client-side Black Dragon–inspired Avatar Poser offsets on top of live animation.
        if (poserOverrides.isNotEmpty()) {
            for ((jointName, delta) in poserOverrides) {
                val idx = JOINT_INDEX[jointName] ?: continue
                val i4 = idx * 4
                val bx = localRot[i4]
                val by = localRot[i4 + 1]
                val bz = localRot[i4 + 2]
                val bw = localRot[i4 + 3]
                val dx = delta.x
                val dy = delta.y
                val dz = delta.z
                val dw = delta.w
                val rx = bw * dx + bx * dw + by * dz - bz * dy
                val ry = bw * dy - bx * dz + by * dw + bz * dx
                val rz = bw * dz + bx * dy - by * dx + bz * dw
                val rw = bw * dw - bx * dx - by * dy - bz * dz
                val len = sqrt(rx * rx + ry * ry + rz * rz + rw * rw)
                if (len > 1e-6f) {
                    val inv = 1f / len
                    localRot[i4] = rx * inv
                    localRot[i4 + 1] = ry * inv
                    localRot[i4 + 2] = rz * inv
                    localRot[i4 + 3] = rw * inv
                } else {
                    localRot[i4] = 0f
                    localRot[i4 + 1] = 0f
                    localRot[i4 + 2] = 0f
                    localRot[i4 + 3] = 1f
                }
            }
        }

        workspace.hasExtraPos = false
        runTransformFk(workspace, pelvisZ, startIdx = 0)

        // `.anim` joint constraints solve in-place AFTER the keyframed pose is known,
        // updating world positions and rotations without composing intermediate TRS matrices.
        if (useWorkspaceAnim) {
            if (workspace.animConstraints.isNotEmpty()) {
                AnimConstraints.applyInPlace(
                    workspace = workspace,
                    pelvisZ = pelvisZ,
                    constraints = workspace.animConstraints,
                    sampleTimesSec = workspace.animConstraintSampleTimes,
                    priorities = workspace.animConstraintPriorities,
                    sequenceIds = workspace.animConstraintSequenceIds,
                    trackWeights = workspace.animConstraintTrackWeights,
                    collisionPlane = collisionPlane,
                    avatarWorldPos = avatarWorldPos,
                )
            } else {
                workspace.constraintStateCount = 0
            }
        } else if (blendedPose != null && blendedPose.constraints.isNotEmpty()) {
            workspace.animJointPriority.fill(Int.MIN_VALUE)
            workspace.animJointWeight.fill(0f)
            if (blendedPose.jointPriorities.isNotEmpty()) {
                for ((jointName, pri) in blendedPose.jointPriorities) {
                    val idx = JOINT_INDEX[jointName] ?: continue
                    val w = blendedPose.jointWeights[jointName] ?: 0f
                    workspace.animJointPriority[idx] = pri
                    workspace.animJointWeight[idx] = if (w.isFinite()) w.coerceIn(0f, 1f) else 0f
                }
            }
            AnimConstraints.applyInPlace(
                workspace = workspace,
                pelvisZ = pelvisZ,
                applications = blendedPose.constraints,
                collisionPlane = collisionPlane,
                avatarWorldPos = avatarWorldPos,
            )
        } else {
            workspace.constraintStateCount = 0
        }

        // Compose all 157 column-major 4x4 TRS matrices once directly into the flat buffer.
        val worldPos = workspace.worldPos
        val worldRot = workspace.worldRot
        val worldMat = workspace.worldMat
        for (i in 0 until count) {
            val i3 = i * 3
            val i4 = i * 4
            composeTrsMatrixInto(
                worldPos[i3], worldPos[i3 + 1], worldPos[i3 + 2],
                worldRot[i4], worldRot[i4 + 1], worldRot[i4 + 2], worldRot[i4 + 3],
                worldScale[i3], worldScale[i3 + 1], worldScale[i3 + 2],
                worldMat, i * 16,
            )
        }

        val pose = workspace.pose
        pose.heightScale = hScale
        pose.pelvisZ = pelvisZ
        return pose
    }

    /** Compute a live posed skeleton in avatar-root space. */
    fun computePose(
        avatarScaleZ: Float,
        hoverZ: Float = 0f,
        motion: AvatarMotionPose = AvatarMotionPose.STAND,
        phaseSeconds: Float = 0f,
        blendedPose: BlendedPose? = null,
        shapeMorph: AvatarShapeMorph? = null,
        jointPosOverrides: Map<String, Vec3> = emptyMap(),
        poserOverrides: Map<String, Quat> = emptyMap(),
        collisionPlane: Vec4? = null,
        avatarWorldPos: Vec3? = null,
    ): AvatarPose = computePoseInto(
        workspace = AvatarPoseWorkspace(),
        avatarScaleZ = avatarScaleZ,
        hoverZ = hoverZ,
        motion = motion,
        phaseSeconds = phaseSeconds,
        blendedPose = blendedPose,
        shapeMorph = shapeMorph,
        jointPosOverrides = jointPosOverrides,
        poserOverrides = poserOverrides,
        collisionPlane = collisionPlane,
        avatarWorldPos = avatarWorldPos,
    )

    /**
     * Compute a live rigged Animesh skeleton in object bind space, writing all joint transforms
     * and flat 4x4 matrices into [workspace] and returning `workspace.pose`.
     *
     * Unlike [computePoseInto], Animesh evaluation keeps unit scales, unscaled rest/override
     * joint positions, zero vertical pelvis grounding (`pelvisZ = 0f`, `heightScale = 1f`), and
     * identity bind-pose local rotations without humanoid procedural locomotion.
     */
    fun computeAnimeshPoseInto(
        workspace: AvatarPoseWorkspace,
        blendedPose: BlendedPose? = null,
        jointPosOverrides: Map<String, Vec3> = emptyMap(),
        indexedJointPosOverrides: IndexedJointPosOverrides? = null,
        useWorkspaceAnim: Boolean = false,
        collisionPlane: Vec4? = null,
        avatarWorldPos: Vec3? = null,
    ): AvatarPose {
        val count = JOINTS.size
        val worldScale = workspace.worldScale
        worldScale.fill(1f)

        // Resolve dense joint position overrides (pre-indexed or sparsely populated from map).
        val overridePresent: BooleanArray?
        val overridePositions: FloatArray?
        if (indexedJointPosOverrides != null) {
            if (indexedJointPosOverrides.present.isNotEmpty()) {
                overridePresent = indexedJointPosOverrides.present
                overridePositions = indexedJointPosOverrides.positions
            } else {
                overridePresent = null
                overridePositions = null
            }
        } else if (jointPosOverrides.isNotEmpty()) {
            val pres = workspace.overridePresent
            val pos = workspace.overridePos
            pres.fill(false)
            for ((name, p) in jointPosOverrides) {
                val idx = JOINT_INDEX[name] ?: continue
                pres[idx] = true
                val i3 = idx * 3
                pos[i3] = p.x
                pos[i3 + 1] = p.y
                pos[i3 + 2] = p.z
            }
            overridePresent = pres
            overridePositions = pos
        } else {
            overridePresent = null
            overridePositions = null
        }

        // Per-joint local offsets in parent space at unscaled 1f factor.
        val localOffsets = workspace.localOffsets
        val restPos = REST_POS_FLAT
        for (i in 0 until count) {
            val i3 = i * 3
            if (overridePresent != null && overridePresent[i]) {
                localOffsets[i3] = overridePositions!![i3]
                localOffsets[i3 + 1] = overridePositions[i3 + 1]
                localOffsets[i3 + 2] = overridePositions[i3 + 2]
            } else {
                localOffsets[i3] = restPos[i3]
                localOffsets[i3 + 1] = restPos[i3 + 1]
                localOffsets[i3 + 2] = restPos[i3 + 2]
            }
        }

        // Apply `.anim` position tracks sparsely on top of the bind-pose local offsets.
        if (useWorkspaceAnim) {
            val animPosCount = workspace.animPosCount
            if (animPosCount > 0) {
                val animPosJointIndices = workspace.animPosJointIndices
                val animPos = workspace.animPos
                for (k in 0 until animPosCount) {
                    val idx = animPosJointIndices[k]
                    val i3 = idx * 3
                    val k3 = k * 3
                    localOffsets[i3] += animPos[k3]
                    localOffsets[i3 + 1] += animPos[k3 + 1]
                    localOffsets[i3 + 2] += animPos[k3 + 2]
                }
            }
        } else if (blendedPose != null && blendedPose.positions.isNotEmpty()) {
            for ((name, animOff) in blendedPose.positions) {
                val idx = JOINT_INDEX[name] ?: continue
                val i3 = idx * 3
                localOffsets[i3] += animOff.x
                localOffsets[i3 + 1] += animOff.y
                localOffsets[i3 + 2] += animOff.z
            }
        }

        val pelvisZ = 0f

        // When `useWorkspaceAnim` is false, reset local rotations to identity (0, 0, 0, 1) and
        // layer only `blendedPose` rotations without humanoid procedural rotations.
        val localRot = workspace.localRot
        if (!useWorkspaceAnim) {
            for (i in 0 until count) {
                val i4 = i * 4
                localRot[i4] = 0f
                localRot[i4 + 1] = 0f
                localRot[i4 + 2] = 0f
                localRot[i4 + 3] = 1f
            }
            if (blendedPose != null && blendedPose.rotations.isNotEmpty()) {
                for ((jointName, q) in blendedPose.rotations) {
                    val idx = JOINT_INDEX[jointName] ?: continue
                    val i4 = idx * 4
                    val len = sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
                    if (len > 1e-6f) {
                        val inv = 1f / len
                        localRot[i4] = q.x * inv
                        localRot[i4 + 1] = q.y * inv
                        localRot[i4 + 2] = q.z * inv
                        localRot[i4 + 3] = q.w * inv
                    } else {
                        localRot[i4] = 0f
                        localRot[i4 + 1] = 0f
                        localRot[i4 + 2] = 0f
                        localRot[i4 + 3] = 1f
                    }
                }
            }
        }

        workspace.hasExtraPos = false
        runTransformFk(workspace, pelvisZ, startIdx = 0)

        if (useWorkspaceAnim) {
            if (workspace.animConstraints.isNotEmpty()) {
                AnimConstraints.applyInPlace(
                    workspace = workspace,
                    pelvisZ = pelvisZ,
                    constraints = workspace.animConstraints,
                    sampleTimesSec = workspace.animConstraintSampleTimes,
                    collisionPlane = collisionPlane,
                    avatarWorldPos = avatarWorldPos,
                )
            } else {
                workspace.constraintStateCount = 0
            }
        } else if (blendedPose != null && blendedPose.constraints.isNotEmpty()) {
            AnimConstraints.applyInPlace(
                workspace = workspace,
                pelvisZ = pelvisZ,
                applications = blendedPose.constraints,
                collisionPlane = collisionPlane,
                avatarWorldPos = avatarWorldPos,
            )
        } else {
            workspace.constraintStateCount = 0
        }

        val worldPos = workspace.worldPos
        val worldRot = workspace.worldRot
        val worldMat = workspace.worldMat
        for (i in 0 until count) {
            val i3 = i * 3
            val i4 = i * 4
            composeTrsMatrixInto(
                worldPos[i3], worldPos[i3 + 1], worldPos[i3 + 2],
                worldRot[i4], worldRot[i4 + 1], worldRot[i4 + 2], worldRot[i4 + 3],
                worldScale[i3], worldScale[i3 + 1], worldScale[i3 + 2],
                worldMat, i * 16,
            )
        }

        val pose = workspace.pose
        pose.heightScale = 1f
        pose.pelvisZ = pelvisZ
        return pose
    }

    /** Compute a rigged Animesh skeleton in object bind space. */
    fun computeAnimeshPose(
        blendedPose: BlendedPose? = null,
        jointPosOverrides: Map<String, Vec3> = emptyMap(),
        indexedJointPosOverrides: IndexedJointPosOverrides? = null,
        collisionPlane: Vec4? = null,
        avatarWorldPos: Vec3? = null,
    ): AvatarPose = computeAnimeshPoseInto(
        workspace = AvatarPoseWorkspace(),
        blendedPose = blendedPose,
        jointPosOverrides = jointPosOverrides,
        indexedJointPosOverrides = indexedJointPosOverrides,
        useWorkspaceAnim = false,
        collisionPlane = collisionPlane,
        avatarWorldPos = avatarWorldPos,
    )

    /** Write intrinsic Z * Y * X Euler angles (radians) as a unit quaternion into `out[jointIdx * 4 .. +3]`. */
    private fun writeEuler(out: FloatArray, jointIdx: Int, rx: Float, ry: Float, rz: Float) {
        val cx = cos(rx * 0.5f)
        val sx = sin(rx * 0.5f)
        val cy = cos(ry * 0.5f)
        val sy = sin(ry * 0.5f)
        val cz = cos(rz * 0.5f)
        val sz = sin(rz * 0.5f)
        val qx = sx * cy * cz - cx * sy * sz
        val qy = cx * sy * cz + sx * cy * sz
        val qz = cx * cy * sz - sx * sy * cz
        val qw = cx * cy * cz + sx * sy * sz
        val len = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
        val i4 = jointIdx * 4
        if (len > 1e-6f) {
            val inv = 1f / len
            out[i4] = qx * inv
            out[i4 + 1] = qy * inv
            out[i4 + 2] = qz * inv
            out[i4 + 3] = qw * inv
        } else {
            out[i4] = 0f
            out[i4 + 1] = 0f
            out[i4 + 2] = 0f
            out[i4 + 3] = 1f
        }
    }

    /**
     * Resolve the avatar's sole height in avatar-root local Z using the simulator's 4-float
     * collision plane `(nx, ny, nz, d)` (`n · p + d = 0`) when standing/walking/running/crouching
     * on a valid floor surface. Falls back to [defaultSoleZ] (`-0.5 * clampedH`) for invalid,
     * zero-normal, wall-normal, out-of-range, or airborne/seated states.
     */
    private fun resolveGroundedSoleZ(
        defaultSoleZ: Float,
        clampedH: Float,
        motion: AvatarMotionPose,
        collisionPlane: Vec4?,
        avatarWorldPos: Vec3?,
    ): Float {
        if (collisionPlane == null || avatarWorldPos == null) return defaultSoleZ
        when (motion) {
            AvatarMotionPose.STAND, AvatarMotionPose.WALK, AvatarMotionPose.RUN, AvatarMotionPose.CROUCH -> Unit
            else -> return defaultSoleZ
        }
        val nx = collisionPlane.x
        val ny = collisionPlane.y
        val nz = collisionPlane.z
        val d = collisionPlane.w
        if (!nx.isFinite() || !ny.isFinite() || !nz.isFinite() || !d.isFinite()) return defaultSoleZ
        val nLen = collisionPlane.normalLength()
        if (!nLen.isFinite() || nLen < 1e-4f) return defaultSoleZ
        // Floor normal must point substantially upward (reject walls/ceilings).
        if (nz / nLen < 0.2f) return defaultSoleZ
        val signedDist = nx * avatarWorldPos.x + ny * avatarWorldPos.y + nz * avatarWorldPos.z + d
        val groundLocalZ = -signedDist / nz
        if (!groundLocalZ.isFinite()) return defaultSoleZ
        // Reject stale/uninitialized planes (e.g. default (0,0,1,0) at z=25m) far from leg reach.
        if (kotlin.math.abs(groundLocalZ - defaultSoleZ) > 0.75f * clampedH) return defaultSoleZ
        return groundLocalZ
    }

    /** Intrinsic Z * Y * X Euler angles (radians) -> unit quaternion. */
    private fun euler(rx: Float, ry: Float, rz: Float): Quat {
        val cx = cos(rx * 0.5f)
        val sx = sin(rx * 0.5f)
        val cy = cos(ry * 0.5f)
        val sy = sin(ry * 0.5f)
        val cz = cos(rz * 0.5f)
        val sz = sin(rz * 0.5f)
        return Quat(
            sx * cy * cz - cx * sy * sz,
            cx * sy * cz + sx * cy * sz,
            cx * cy * sz - sx * sy * cz,
            cx * cy * cz + sx * sy * sz,
        ).normalized()
    }
}

/**
 * Dense joint-indexed position overrides extracted from `alt_inverse_bind_matrix` blocks.
 * Built once when an entity's rigged skins change so `AvatarRig.computePoseInto` reads
 * overrides by joint index without per-joint string map lookups.
 */
class IndexedJointPosOverrides private constructor(
    internal val present: BooleanArray,
    internal val positions: FloatArray,
) {
    companion object {
        val EMPTY = IndexedJointPosOverrides(BooleanArray(0), FloatArray(0))

        fun fromMap(overrides: Map<String, Vec3>): IndexedJointPosOverrides {
            if (overrides.isEmpty()) return EMPTY
            val count = AvatarRig.JOINTS.size
            val present = BooleanArray(count)
            val positions = FloatArray(count * 3)
            var any = false
            for ((name, pos) in overrides) {
                val idx = AvatarRig.JOINT_INDEX[name] ?: continue
                present[idx] = true
                val i3 = idx * 3
                positions[i3] = pos.x
                positions[i3 + 1] = pos.y
                positions[i3 + 2] = pos.z
                any = true
            }
            return if (any) IndexedJointPosOverrides(present, positions) else EMPTY
        }
    }
}

/**
 * Reusable flat primitive workspace for zero-allocation skeletal pose evaluation on the render
 * thread. Each active avatar or Animesh entity owns its own workspace; do not share one instance
 * across threads.
 */
class AvatarPoseWorkspace {
    private val jointCount = AvatarRig.JOINTS.size

    internal val worldPos = FloatArray(jointCount * 3)
    internal val worldRot = FloatArray(jointCount * 4)
    internal val worldScale = FloatArray(jointCount * 3) { 1f }
    internal val worldMat = FloatArray(jointCount * 16)
    internal val localOffsets = FloatArray(jointCount * 3)
    internal val localRot = FloatArray(jointCount * 4)
    internal val extraPos = FloatArray(jointCount * 3)
    internal var hasExtraPos: Boolean = false

    // Scratch tables used only when a caller supplies an un-indexed Map<String, Vec3>.
    internal val overridePresent = BooleanArray(jointCount)
    internal val overridePos = FloatArray(jointCount * 3)

    // Fixed scratch buffers for AnimConstraints.applyInPlace (MAX_APPLIED_CHAIN_LENGTH == 3).
    internal val chainIndices = IntArray(AnimConstraints.MAX_APPLIED_CHAIN_LENGTH + 1)
    internal val jointLengths = FloatArray(AnimConstraints.MAX_APPLIED_CHAIN_LENGTH)
    internal val fractions = FloatArray(AnimConstraints.MAX_APPLIED_CHAIN_LENGTH)
    internal val solvePos = FloatArray((AnimConstraints.MAX_APPLIED_CHAIN_LENGTH + 1) * 3)
    internal val solveVel = FloatArray(AnimConstraints.MAX_APPLIED_CHAIN_LENGTH * 3)

    // Flat animation position, ownership, and constraint scratch buffers populated by AnimationPlayer.evaluateInto.
    internal val animPosJointIndices = IntArray(jointCount)
    internal var animPosCount: Int = 0
    internal val animPos = FloatArray(jointCount * 3)
    internal val animJointPriority = IntArray(jointCount) { Int.MIN_VALUE }
    internal val animJointWeight = FloatArray(jointCount)
    internal val constraintJointPriority = IntArray(jointCount) { Int.MIN_VALUE }
    internal val constraintJointSeq = IntArray(jointCount) { Int.MIN_VALUE }
    internal val constraintJointWeight = FloatArray(jointCount)
    internal val animConstraints = ArrayList<KeyframeAnim.AnimConstraint>(INITIAL_ANIM_CONSTRAINT_CAPACITY)
    internal var animConstraintSampleTimes = FloatArray(INITIAL_ANIM_CONSTRAINT_CAPACITY)
    internal var animConstraintPriorities = IntArray(INITIAL_ANIM_CONSTRAINT_CAPACITY)
    internal var animConstraintSequenceIds = IntArray(INITIAL_ANIM_CONSTRAINT_CAPACITY)
    internal var animConstraintTrackWeights = FloatArray(INITIAL_ANIM_CONSTRAINT_CAPACITY)
    internal var constraintOrder = IntArray(INITIAL_ANIM_CONSTRAINT_CAPACITY)

    // Preallocated per-constraint smoothed reachability state (zero per-frame allocations).
    internal val constraintKeys = LongArray(AnimConstraints.MAX_TRACKED_CONSTRAINTS)
    internal val constraintReachWeights = FloatArray(AnimConstraints.MAX_TRACKED_CONSTRAINTS)
    internal val constraintLastFrame = IntArray(AnimConstraints.MAX_TRACKED_CONSTRAINTS)
    internal var constraintStateCount: Int = 0
    internal var constraintFrameStamp: Int = 0

    internal fun clearAnimWorkspace() {
        animPosCount = 0
        animConstraints.clear()
        animJointPriority.fill(Int.MIN_VALUE)
        animJointWeight.fill(0f)
    }

    internal fun recordAnimJointOwnership(jointIdx: Int, priority: Int, weight: Float) {
        val clamped = weight.coerceIn(0f, 1f)
        if (clamped <= 0f) return
        val curW = animJointWeight[jointIdx]
        val curPri = animJointPriority[jointIdx]
        if (curW <= 0f || priority > curPri) {
            animJointPriority[jointIdx] = priority
            animJointWeight[jointIdx] = clamped
        } else if (priority == curPri && clamped > curW) {
            animJointWeight[jointIdx] = clamped
        }
    }

    internal fun appendAnimConstraint(
        constraint: KeyframeAnim.AnimConstraint,
        sampleTimeSec: Float,
        priority: Int = 0,
        sequenceId: Int = 0,
        trackWeight: Float = 1f,
    ) {
        val idx = animConstraints.size
        if (idx >= animConstraintSampleTimes.size) {
            val newCap = maxOf(animConstraintSampleTimes.size * 2, idx + 1)
            animConstraintSampleTimes = animConstraintSampleTimes.copyOf(newCap)
            animConstraintPriorities = animConstraintPriorities.copyOf(newCap)
            animConstraintSequenceIds = animConstraintSequenceIds.copyOf(newCap)
            animConstraintTrackWeights = animConstraintTrackWeights.copyOf(newCap)
        }
        val _ = animConstraints.add(constraint)
        animConstraintSampleTimes[idx] = sampleTimeSec
        animConstraintPriorities[idx] = priority
        animConstraintSequenceIds[idx] = sequenceId
        animConstraintTrackWeights[idx] = trackWeight
    }

    /** Stable in-place sort of [animConstraints] and parallel buffers by descending `(priority, sequenceId)`. */
    internal fun sortAnimConstraints() {
        val count = animConstraints.size
        if (count <= 1) return
        for (i in 1 until count) {
            val c = animConstraints[i]
            val t = animConstraintSampleTimes[i]
            val p = animConstraintPriorities[i]
            val s = animConstraintSequenceIds[i]
            val w = animConstraintTrackWeights[i]
            var j = i - 1
            while (j >= 0 && (animConstraintPriorities[j] < p || (animConstraintPriorities[j] == p && animConstraintSequenceIds[j] < s))) {
                animConstraints[j + 1] = animConstraints[j]
                animConstraintSampleTimes[j + 1] = animConstraintSampleTimes[j]
                animConstraintPriorities[j + 1] = animConstraintPriorities[j]
                animConstraintSequenceIds[j + 1] = animConstraintSequenceIds[j]
                animConstraintTrackWeights[j + 1] = animConstraintTrackWeights[j]
                j--
            }
            animConstraints[j + 1] = c
            animConstraintSampleTimes[j + 1] = t
            animConstraintPriorities[j + 1] = p
            animConstraintSequenceIds[j + 1] = s
            animConstraintTrackWeights[j + 1] = w
        }
    }

    internal fun ensureConstraintOrderCapacity(needed: Int) {
        if (needed <= constraintOrder.size) return
        constraintOrder = constraintOrder.copyOf(maxOf(constraintOrder.size * 2, needed))
    }

    private companion object {
        private const val INITIAL_ANIM_CONSTRAINT_CAPACITY = 8
    }

    /** Reusable [AvatarPose] backed directly by this workspace's flat primitive buffers. */
    val pose: AvatarPose = AvatarPose(
        heightScale = 1f,
        pelvisZ = 0f,
        worldPos = worldPos,
        worldRot = worldRot,
        matricesFlat = worldMat,
        worldScale = worldScale,
    )
}

/** Posed joint transforms for one avatar in avatar-root space. */
class AvatarPose internal constructor(
    heightScale: Float,
    pelvisZ: Float,
    private val worldPos: FloatArray,
    private val worldRot: FloatArray,
    internal val matricesFlat: FloatArray,
    private val worldScale: FloatArray,
) {
    var heightScale: Float = heightScale
        internal set
    var pelvisZ: Float = pelvisZ
        internal set

    fun jointMatrix(name: String): FloatArray? = AvatarRig.JOINT_INDEX[name]?.let { idx ->
        val base = idx * 16
        matricesFlat.copyOfRange(base, base + 16)
    }

    fun pelvisMatrix(): FloatArray = matricesFlat.copyOfRange(0, 16)

    fun jointPosition(name: String): Vec3 {
        val i3 = (AvatarRig.JOINT_INDEX[name] ?: 0) * 3
        return Vec3(worldPos[i3], worldPos[i3 + 1], worldPos[i3 + 2])
    }

    fun jointRotation(name: String): Quat {
        val i4 = (AvatarRig.JOINT_INDEX[name] ?: 0) * 4
        return Quat(worldRot[i4], worldRot[i4 + 1], worldRot[i4 + 2], worldRot[i4 + 3])
    }

    fun jointScale(name: String): Vec3 {
        val i3 = (AvatarRig.JOINT_INDEX[name] ?: 0) * 3
        return Vec3(worldScale[i3], worldScale[i3 + 1], worldScale[i3 + 2])
    }

    /**
     * Local (avatar-root space) position and rotation of a body attachment point
     * ([AttachmentPoint] ids 1..30, 39..55). Unknown ids fall back to Avatar Center (avatar root).
     */
    fun attachmentTransform(pointId: Int): Pair<Vec3, Quat> {
        val anchor = AvatarRig.ATTACHMENT_ANCHORS[pointId] ?: AvatarRig.ATTACHMENT_ANCHORS.getValue(40)
        val boneName = anchor.bone ?: return anchor.offset to anchor.rotation
        val idx = AvatarRig.JOINT_INDEX[boneName] ?: 0
        val i3 = idx * 3
        val i4 = idx * 4
        val bonePos = Vec3(worldPos[i3], worldPos[i3 + 1], worldPos[i3 + 2])
        val boneRot = Quat(worldRot[i4], worldRot[i4 + 1], worldRot[i4 + 2], worldRot[i4 + 3])
        val scaledOff = Vec3(
            anchor.offset.x * worldScale[i3],
            anchor.offset.y * worldScale[i3 + 1],
            anchor.offset.z * worldScale[i3 + 2],
        )
        return (bonePos + boneRot.rotate(scaledOff)) to (boneRot * anchor.rotation)
    }
}

/**
 * Linear-blend CPU mesh skinner for both Second Life `LlMesh` rigged attachments
 * (mesh bodies, heads, hair, clothing) and the articulated system avatar body.
 */
object MeshSkinner {
    /** Column-major 4x4 matrix product `out = a * b`. */
    fun mul4(a: FloatArray, b: FloatArray, out: FloatArray = FloatArray(16)): FloatArray {
        for (col in 0..3) {
            val c = col * 4
            val b0 = b[c]
            val b1 = b[c + 1]
            val b2 = b[c + 2]
            val b3 = b[c + 3]
            out[c] = a[0] * b0 + a[4] * b1 + a[8] * b2 + a[12] * b3
            out[c + 1] = a[1] * b0 + a[5] * b1 + a[9] * b2 + a[13] * b3
            out[c + 2] = a[2] * b0 + a[6] * b1 + a[10] * b2 + a[14] * b3
            out[c + 3] = a[3] * b0 + a[7] * b1 + a[11] * b2 + a[15] * b3
        }
        return out
    }

    /**
     * Static per-skin bind invariants computed once per [LlMesh.MeshSkin]:
     * - [jointIndices]: index into [AvatarRig.JOINTS] for each skin joint, or `-1` for unknown/custom joints.
     * - [preparedBind]: flat `jointCount * 16` array storing `diag(scale) * inverseBind[j] * bindShape`
     *   (with `diag(scale)` baked when collision-volume rest scale applies, or plain `inverseBind[j] * bindShape`).
     * - [pelvisOffset]: finite pelvis Z offset (or `0f` when absent/non-finite).
     */
    internal class PreparedSkin(
        val jointIndices: IntArray,
        val preparedBind: FloatArray,
        val pelvisOffset: Float,
    )

    internal fun prepareSkin(skin: LlMesh.MeshSkin): PreparedSkin {
        val count = skin.jointNames.size
        val jointIndices = IntArray(count)
        val preparedBind = FloatArray(count * 16)
        val pelvisOff = skin.pelvisOffset?.takeIf { it.isFinite() } ?: 0f
        val referenceUnitScale = detectReferenceUnitScale(skin)
        val tmp = FloatArray(16)
        for (j in 0 until count) {
            val resolvedName = resolveJointAlias(skin.jointNames[j])
            val jointIdx = AvatarRig.JOINT_INDEX[resolvedName]
            jointIndices[j] = jointIdx ?: -1
            val ibm = skin.inverseBind[j]
            mul4(ibm, skin.bindShape, tmp)
            val base = j * 16
            if (jointIdx != null) {
                val jointDef = AvatarRig.JOINTS[jointIdx]
                if (shouldApplyCollisionVolumeBaseScale(jointDef, ibm, tmp, referenceUnitScale)) {
                    // Matrix multiplication is associative:
                    // (jointWorld * diag(sx, sy, sz, 1)) * combinedBind == jointWorld * (diag(sx, sy, sz, 1) * combinedBind).
                    val sx = jointDef.scale.x
                    val sy = jointDef.scale.y
                    val sz = jointDef.scale.z
                    for (col in 0..3) {
                        val c = col * 4
                        preparedBind[base + c] = tmp[c] * sx
                        preparedBind[base + c + 1] = tmp[c + 1] * sy
                        preparedBind[base + c + 2] = tmp[c + 2] * sz
                        preparedBind[base + c + 3] = tmp[c + 3]
                    }
                    continue
                }
            }
            System.arraycopy(tmp, 0, preparedBind, base, 16)
        }
        return PreparedSkin(jointIndices, preparedBind, pelvisOff)
    }

    /**
     * Multiply column-major 4x4 matrix at [aOffset] in [aFlat] by the 4x4 matrix at [bOffset]
     * in [bFlat], add [pelvisDeltaZ] to `out[outOffset + 14]`, and enforce affine row 3 `(0, 0, 0, 1)`.
     */
    private fun mul4AffineFromFlat(
        aFlat: FloatArray,
        aOffset: Int,
        bFlat: FloatArray,
        bOffset: Int,
        pelvisDeltaZ: Float,
        out: FloatArray,
        outOffset: Int,
    ) {
        val a0 = aFlat[aOffset]
        val a1 = aFlat[aOffset + 1]
        val a2 = aFlat[aOffset + 2]
        val a4 = aFlat[aOffset + 4]
        val a5 = aFlat[aOffset + 5]
        val a6 = aFlat[aOffset + 6]
        val a8 = aFlat[aOffset + 8]
        val a9 = aFlat[aOffset + 9]
        val a10 = aFlat[aOffset + 10]
        val a12 = aFlat[aOffset + 12]
        val a13 = aFlat[aOffset + 13]
        val a14 = aFlat[aOffset + 14]

        // Column 0
        var b0 = bFlat[bOffset]
        var b1 = bFlat[bOffset + 1]
        var b2 = bFlat[bOffset + 2]
        var b3 = bFlat[bOffset + 3]
        out[outOffset] = a0 * b0 + a4 * b1 + a8 * b2 + a12 * b3
        out[outOffset + 1] = a1 * b0 + a5 * b1 + a9 * b2 + a13 * b3
        out[outOffset + 2] = a2 * b0 + a6 * b1 + a10 * b2 + a14 * b3
        out[outOffset + 3] = 0f

        // Column 1
        b0 = bFlat[bOffset + 4]
        b1 = bFlat[bOffset + 5]
        b2 = bFlat[bOffset + 6]
        b3 = bFlat[bOffset + 7]
        out[outOffset + 4] = a0 * b0 + a4 * b1 + a8 * b2 + a12 * b3
        out[outOffset + 5] = a1 * b0 + a5 * b1 + a9 * b2 + a13 * b3
        out[outOffset + 6] = a2 * b0 + a6 * b1 + a10 * b2 + a14 * b3
        out[outOffset + 7] = 0f

        // Column 2
        b0 = bFlat[bOffset + 8]
        b1 = bFlat[bOffset + 9]
        b2 = bFlat[bOffset + 10]
        b3 = bFlat[bOffset + 11]
        out[outOffset + 8] = a0 * b0 + a4 * b1 + a8 * b2 + a12 * b3
        out[outOffset + 9] = a1 * b0 + a5 * b1 + a9 * b2 + a13 * b3
        out[outOffset + 10] = a2 * b0 + a6 * b1 + a10 * b2 + a14 * b3
        out[outOffset + 11] = 0f

        // Column 3
        b0 = bFlat[bOffset + 12]
        b1 = bFlat[bOffset + 13]
        b2 = bFlat[bOffset + 14]
        b3 = bFlat[bOffset + 15]
        out[outOffset + 12] = a0 * b0 + a4 * b1 + a8 * b2 + a12 * b3
        out[outOffset + 13] = a1 * b0 + a5 * b1 + a9 * b2 + a13 * b3
        out[outOffset + 14] = a2 * b0 + a6 * b1 + a10 * b2 + a14 * b3 + pelvisDeltaZ
        out[outOffset + 15] = 1f
    }

    /**
     * Compute one column-major 4x4 skinning matrix per joint in [skin] and write them into a
     * contiguous flat buffer (`skin.jointNames.size * 16` floats). Reuses [outFlat] when non-null
     * and large enough; otherwise allocates a new array.
     */
    fun paletteInto(skin: LlMesh.MeshSkin, pose: AvatarPose, outFlat: FloatArray? = null): FloatArray {
        val prepared = skin.prepared
        val jointIndices = prepared.jointIndices
        val preparedBind = prepared.preparedBind
        val count = jointIndices.size
        val needed = count * 16
        val dst = if (outFlat != null && outFlat.size >= needed) outFlat else FloatArray(needed)
        val poseMatrices = pose.matricesFlat
        val pelvisDeltaZ = if (prepared.pelvisOffset != 0f) prepared.pelvisOffset * pose.heightScale else 0f
        for (j in 0 until count) {
            val idx = jointIndices[j]
            val aOffset = if (idx >= 0) idx * 16 else 0
            val base = j * 16
            mul4AffineFromFlat(poseMatrices, aOffset, preparedBind, base, pelvisDeltaZ, dst, base)
        }
        return dst
    }

    /**
     * Precompute one column-major 4x4 skinning matrix per joint in [skin]:
     * `M[j] = JointWorld[j] * InverseBind[j] * BindShape`.
     *
     * For Second Life fitted-mesh collision volumes (`PELVIS`, `CHEST`, `LEFT_PEC`, etc.),
     * `inverseBind[j]` embeds the inverse of the collision volume's `avatar_skeleton.xml` rest
     * scale (`1 / j.scale`, ~3.1x..33x). When detected via row norms of `inverseBind[j]`, the
     * joint's rest scale `j.scale` is applied to `JointWorld[j]` so fitted mesh bodies and
     * clothing cancel out to 1:1 size and deform smoothly with shape sliders.
     *
     * Unknown/custom joints fall back to the pelvis while retaining their inverse-bind transform,
     * so their vertices remain in the mesh's authored bind pose.
     */
    fun palette(skin: LlMesh.MeshSkin, pose: AvatarPose): Array<FloatArray> {
        val prepared = skin.prepared
        val jointIndices = prepared.jointIndices
        val preparedBind = prepared.preparedBind
        val poseMatrices = pose.matricesFlat
        val pelvisDeltaZ = if (prepared.pelvisOffset != 0f) prepared.pelvisOffset * pose.heightScale else 0f
        return Array(jointIndices.size) { j ->
            val idx = jointIndices[j]
            val aOffset = if (idx >= 0) idx * 16 else 0
            val mat = FloatArray(16)
            mul4AffineFromFlat(poseMatrices, aOffset, preparedBind, j * 16, pelvisDeltaZ, mat, 0)
            mat
        }
    }

    private fun resolveJointAlias(name: String): String = when (name) {
        "BACK" -> "UPPER_BACK"
        else -> name
    }

    private fun rowNorm(m: FloatArray, row: Int): Float {
        val a = m[row]
        val b = m[4 + row]
        val c = m[8 + row]
        return sqrt(a * a + b * b + c * c)
    }

    /**
     * Infer the unit scale `u` embedded in [skin]'s `inverseBind` matrices (e.g. `1.0` for meters,
     * `0.01` for cm-authored Maya/3dsMax/ZBrush meshes, `0.0254` for inches):
     * 1. Prefer the median mean-row-norm of standard skeleton (`m*`) joints in the same skin, whose
     *    rest scale is `(1, 1, 1)`.
     * 2. If the mesh is weighted solely to collision volumes, detect non-uniform collision volumes
     *    whose row-norm anisotropy collapses to ~1.0 when multiplied by `jointDef.scale`, yielding `u`
     *    for both anisotropic and isotropic (`LEFT_PEC`/`RIGHT_PEC`/`NECK`) collision volumes in the
     *    same skin.
     */
    private fun detectReferenceUnitScale(skin: LlMesh.MeshSkin): Float {
        val standardScales = ArrayList<Float>()
        val inferredScales = ArrayList<Float>()
        for (j in skin.jointNames.indices) {
            val resolvedName = resolveJointAlias(skin.jointNames[j])
            val jointIdx = AvatarRig.JOINT_INDEX[resolvedName] ?: continue
            val jDef = AvatarRig.JOINTS[jointIdx]
            val ibm = skin.inverseBind[j]
            val r0 = rowNorm(ibm, 0)
            val r1 = rowNorm(ibm, 1)
            val r2 = rowNorm(ibm, 2)
            if (!r0.isFinite() || !r1.isFinite() || !r2.isFinite()) continue
            val sx = jDef.scale.x
            val sy = jDef.scale.y
            val sz = jDef.scale.z
            if (sx == 1f && sy == 1f && sz == 1f) {
                val mean = (r0 + r1 + r2) / 3f
                if (mean > 1e-5f) standardScales += mean
            } else {
                val rawMin = minOf(r0, minOf(r1, r2))
                val rawMax = maxOf(r0, maxOf(r1, r2))
                if (rawMin > 1e-6f) {
                    val rawRatio = rawMax / rawMin
                    val s0 = r0 * sx
                    val s1 = r1 * sy
                    val s2 = r2 * sz
                    val scaledMin = minOf(s0, minOf(s1, s2))
                    val scaledMax = maxOf(s0, maxOf(s1, s2))
                    val scaledRatio = if (scaledMin > 1e-6f) scaledMax / scaledMin else Float.MAX_VALUE
                    if (rawRatio >= 1.12f && scaledRatio < rawRatio * 0.90f && scaledRatio <= 1.20f) {
                        val inferred = (s0 + s1 + s2) / 3f
                        if (inferred > 1e-5f) inferredScales += inferred
                    }
                }
            }
        }
        val source = if (standardScales.isNotEmpty()) standardScales else inferredScales
        if (source.isEmpty()) return 0f
        source.sort()
        return source[source.size / 2]
    }

    /**
     * Detect whether a collision volume's `inverseBind` matrix carries the baked inverse of its
     * `avatar_skeleton.xml` rest scale (`u * S_base^-1 * R^T * T^-1`). Non-collision bones and
     * unit-scale inverse-bind matrices return false regardless of meter/cm/inch authoring units.
     */
    private fun shouldApplyCollisionVolumeBaseScale(
        jointDef: AvatarRig.JointDef,
        inverseBind: FloatArray,
        combinedBind: FloatArray,
        referenceUnitScale: Float,
    ): Boolean {
        val sx = jointDef.scale.x
        val sy = jointDef.scale.y
        val sz = jointDef.scale.z
        if (sx == 1f && sy == 1f && sz == 1f) return false
        val r0 = rowNorm(inverseBind, 0)
        val r1 = rowNorm(inverseBind, 1)
        val r2 = rowNorm(inverseBind, 2)
        val maxRaw = maxOf(r0, maxOf(r1, r2))
        return if (referenceUnitScale > 0f) {
            maxRaw > referenceUnitScale * 1.5f
        } else {
            val maxCombined = maxOf(
                rowNorm(combinedBind, 0),
                maxOf(rowNorm(combinedBind, 1), rowNorm(combinedBind, 2)),
            )
            maxRaw > 1.5f || (maxCombined > 1.5f && maxRaw < 0.8f)
        }
    }

    /**
     * A rigged [MeshFace] whose per-vertex joint indices have been remapped into a compact
     * local palette (`0 until activeJointIndices.size`) containing only joints weighted by this face.
     */
    data class CompactedRiggedFace(
        val face: MeshFace,
        val activeJointIndices: IntArray,
    ) {
        val boneCount: Int get() = activeJointIndices.size
    }

    /**
     * Compact the active weighted joints of [face] into a contiguous `0..N-1` local palette so
     * Bento meshes and `AvatarBodyMesh` parts whose whole-skeleton joint count exceeds a GPU
     * backend's uniform limit (e.g. 56 on OpenGL ES 3.0 or 24 on ES 2.0) can still run on GPU
     * skinning whenever the face itself references at most [maxBones] distinct joints.
     *
     * Returns `null` if [face] is not rigged, [maxBones] <= 0, or the face references more than
     * [maxBones] distinct weighted joints (in which case that face stays on CPU skinning).
     */
    fun compactFaceJoints(
        face: MeshFace,
        skinJointCount: Int,
        maxBones: Int,
    ): CompactedRiggedFace? {
        val joints = face.skinJoints ?: return null
        val weights = face.skinWeights ?: return null
        if (skinJointCount <= 0 || maxBones <= 0 || face.vertexCount <= 0) return null
        val n = face.vertexCount
        if (joints.size < n * 4 || weights.size < n * 4) return null

        val oldToNew = IntArray(skinJointCount) { -1 }
        val active = IntArray(minOf(skinJointCount, maxBones))
        var activeCount = 0

        for (v in 0 until n) {
            val base = v * 4
            for (k in 0 until 4) {
                val w = weights[base + k]
                if (w <= 1e-6f) continue
                val orig = joints[base + k]
                if (orig !in 0 until skinJointCount) continue
                if (oldToNew[orig] < 0) {
                    if (activeCount >= maxBones) return null
                    oldToNew[orig] = activeCount
                    active[activeCount++] = orig
                }
            }
        }

        if (activeCount == 0) {
            oldToNew[0] = 0
            active[0] = 0
            activeCount = 1
        }

        val remappedJoints = IntArray(joints.size)
        for (v in 0 until n) {
            val base = v * 4
            for (k in 0 until 4) {
                val w = weights[base + k]
                if (w > 1e-6f) {
                    val orig = joints[base + k]
                    remappedJoints[base + k] = if (orig in 0 until skinJointCount && oldToNew[orig] >= 0) {
                        oldToNew[orig]
                    } else {
                        0
                    }
                } else {
                    remappedJoints[base + k] = 0
                }
            }
        }

        val compactedFace = MeshFace(
            faceIndex = face.faceIndex,
            positions = face.positions,
            normals = face.normals,
            uvs = face.uvs,
            indices = face.indices,
            skinJoints = remappedJoints,
            skinWeights = weights,
        )
        return CompactedRiggedFace(
            face = compactedFace,
            activeJointIndices = active.copyOf(activeCount),
        )
    }

    /**
     * Flatten a joint matrix [palette] into a contiguous column-major float array (`count * 16` floats)
     * ready for Filament's `RenderableManager.setBonesAsMatrices(...)` GPU hardware skinning.
     */
    fun flattenPalette(palette: Array<FloatArray>, out: FloatArray = FloatArray(palette.size * 16)): FloatArray {
        val count = minOf(palette.size, out.size / 16)
        for (j in 0 until count) {
            System.arraycopy(palette[j], 0, out, j * 16, 16)
        }
        return out
    }

    /**
     * Gather only [activeJointIndices] from a full [fullPalette] into a contiguous column-major
     * float array (`activeJointIndices.size * 16` floats) for per-face compacted GPU skinning.
     */
    fun flattenCompactedPalette(
        fullPalette: Array<FloatArray>,
        activeJointIndices: IntArray,
        out: FloatArray? = null,
    ): FloatArray {
        val needed = activeJointIndices.size * 16
        val dst = if (out != null && out.size >= needed) out else FloatArray(needed)
        for (i in activeJointIndices.indices) {
            val srcIdx = activeJointIndices[i]
            if (srcIdx in fullPalette.indices) {
                System.arraycopy(fullPalette[srcIdx], 0, dst, i * 16, 16)
            }
        }
        return dst
    }

    /**
     * Gather only [activeJointIndices] from a flat [flatPalette] (`jointCount * 16` floats) into a
     * contiguous column-major float array (`activeJointIndices.size * 16` floats) for per-face
     * compacted GPU skinning.
     */
    fun flattenCompactedPalette(
        flatPalette: FloatArray,
        activeJointIndices: IntArray,
        out: FloatArray? = null,
    ): FloatArray {
        val needed = activeJointIndices.size * 16
        val dst = if (out != null && out.size >= needed) out else FloatArray(needed)
        val jointCount = flatPalette.size / 16
        for (i in activeJointIndices.indices) {
            val srcIdx = activeJointIndices[i]
            if (srcIdx in 0 until jointCount) {
                System.arraycopy(flatPalette, srcIdx * 16, dst, i * 16, 16)
            }
        }
        return dst
    }

    /**
     * Deform one rigged [MeshFace] into avatar-root space using [pose] and [skin].
     * If the face is unrigged, transforms rigidly by `PelvisWorld * BindShape` when [skin] is present.
     */
    fun skinFace(face: MeshFace, skin: LlMesh.MeshSkin, pose: AvatarPose, palette: Array<FloatArray> = palette(skin, pose)): MeshFace {
        val n = face.vertexCount
        val outPos = FloatArray(n * 3)
        val outNrm = FloatArray(n * 3)
        val joints = face.skinJoints
        val weights = face.skinWeights
        val fallback = mul4(pose.pelvisMatrix(), skin.bindShape)
        val pelvisOff = skin.pelvisOffset?.takeIf { it.isFinite() } ?: 0f
        if (pelvisOff != 0f) {
            fallback[14] += pelvisOff * pose.heightScale
        }

        for (v in 0 until n) {
            val p3 = v * 3
            val vx = face.positions[p3]
            val vy = face.positions[p3 + 1]
            val vz = face.positions[p3 + 2]
            val nx = face.normals[p3]
            val ny = face.normals[p3 + 1]
            val nz = face.normals[p3 + 2]

            var rx = 0f
            var ry = 0f
            var rz = 0f
            var rnx = 0f
            var rny = 0f
            var rnz = 0f
            var wSum = 0f

            if (joints != null && weights != null) {
                val base = v * 4
                for (k in 0 until 4) {
                    val w = weights[base + k]
                    if (w <= 1e-6f) continue
                    val jIdx = joints[base + k]
                    if (jIdx !in palette.indices) continue
                    val m = palette[jIdx]
                    rx += w * (m[0] * vx + m[4] * vy + m[8] * vz + m[12])
                    ry += w * (m[1] * vx + m[5] * vy + m[9] * vz + m[13])
                    rz += w * (m[2] * vx + m[6] * vy + m[10] * vz + m[14])
                    rnx += w * (m[0] * nx + m[4] * ny + m[8] * nz)
                    rny += w * (m[1] * nx + m[5] * ny + m[9] * nz)
                    rnz += w * (m[2] * nx + m[6] * ny + m[10] * nz)
                    wSum += w
                }
            }

            if (wSum <= 1e-5f) {
                val m = fallback
                rx = m[0] * vx + m[4] * vy + m[8] * vz + m[12]
                ry = m[1] * vx + m[5] * vy + m[9] * vz + m[13]
                rz = m[2] * vx + m[6] * vy + m[10] * vz + m[14]
                rnx = m[0] * nx + m[4] * ny + m[8] * nz
                rny = m[1] * nx + m[5] * ny + m[9] * nz
                rnz = m[2] * nx + m[6] * ny + m[10] * nz
            } else if (wSum < 0.999f || wSum > 1.001f) {
                val inv = 1f / wSum
                rx *= inv
                ry *= inv
                rz *= inv
            }

            outPos[p3] = rx
            outPos[p3 + 1] = ry
            outPos[p3 + 2] = rz
            val nLen = sqrt(rnx * rnx + rny * rny + rnz * rnz)
            if (nLen > 1e-6f) {
                outNrm[p3] = rnx / nLen
                outNrm[p3 + 1] = rny / nLen
                outNrm[p3 + 2] = rnz / nLen
            } else {
                outNrm[p3] = 0f
                outNrm[p3 + 1] = 0f
                outNrm[p3 + 2] = 1f
            }
        }
        return MeshFace(face.faceIndex, outPos, outNrm, face.uvs, face.indices, joints, weights)
    }
}
