package app.linkpoint.core.scene

import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Immutable, flat, allocation-free representation of synthesized joint overrides produced
 * from classic Second Life `.anim` metadata (`handPose` and `emoteName`).
 */
internal class SynthesizedPose(
    val rotJointIndices: IntArray,
    val rotJointNames: Array<String>,
    /** Flat `(x, y, z, w)` unit quaternions, length `rotJointIndices.size * 4`. */
    val rotQuats: FloatArray,
    val posJointIndices: IntArray,
    val posJointNames: Array<String>,
    /** Flat `(x, y, z)` meter offsets, length `posJointIndices.size * 3`. */
    val posVecs: FloatArray,
)

/**
 * Pure-Kotlin lookup tables mapping classic Second Life `.anim` `handPose` enum values
 * (`LLHandMotion::eHandPose`) onto the 30 Bento `mHand*` joints and standard Second Life
 * `emoteName` strings onto Bento `mFace*` joints.
 *
 * Coordinate convention matches [AvatarRig]: +X forward, +Y left, +Z up.
 */
internal object AvatarExpressionPoses {
    // LLHandMotion::eHandPose enum values
    const val HAND_POSE_SPREAD = 0
    const val HAND_POSE_RELAXED = 1
    const val HAND_POSE_POINT_BOTH = 2
    const val HAND_POSE_FIST = 3
    const val HAND_POSE_RELAXED_L = 4
    const val HAND_POSE_POINT_L = 5
    const val HAND_POSE_FIST_L = 6
    const val HAND_POSE_RELAXED_R = 7
    const val HAND_POSE_POINT_R = 8
    const val HAND_POSE_FIST_R = 9
    const val HAND_POSE_SALUTE_R = 10
    const val HAND_POSE_TYPING = 11
    const val HAND_POSE_PEACE_R = 12
    const val HAND_POSE_PALM_R = 13
    const val NUM_HAND_POSES = 14

    private class PoseBuilder {
        private val rotNames = ArrayList<String>()
        private val rotValues = ArrayList<Quat>()
        private val posNames = ArrayList<String>()
        private val posValues = ArrayList<Vec3>()

        fun rot(jointName: String, q: Quat) {
            rotNames.add(jointName)
            rotValues.add(q)
        }

        fun rotEuler(jointName: String, rxRad: Float, ryRad: Float, rzRad: Float) {
            rot(jointName, eulerXYZ(rxRad, ryRad, rzRad))
        }

        fun pos(jointName: String, x: Float, y: Float, z: Float) {
            posNames.add(jointName)
            posValues.add(Vec3(x, y, z))
        }

        fun build(): SynthesizedPose {
            val rotCount = rotNames.size
            val rotIdx = IntArray(rotCount)
            val rotNameArr = Array(rotCount) { i ->
                val name = rotNames[i]
                rotIdx[i] = AvatarRig.JOINT_INDEX.getValue(name)
                name
            }
            val rotFlat = FloatArray(rotCount * 4)
            for (i in 0 until rotCount) {
                val q = rotValues[i]
                val o = i * 4
                rotFlat[o] = q.x
                rotFlat[o + 1] = q.y
                rotFlat[o + 2] = q.z
                rotFlat[o + 3] = q.w
            }

            val posCount = posNames.size
            val posIdx = IntArray(posCount)
            val posNameArr = Array(posCount) { i ->
                val name = posNames[i]
                posIdx[i] = AvatarRig.JOINT_INDEX.getValue(name)
                name
            }
            val posFlat = FloatArray(posCount * 3)
            for (i in 0 until posCount) {
                val p = posValues[i]
                val o = i * 3
                posFlat[o] = p.x
                posFlat[o + 1] = p.y
                posFlat[o + 2] = p.z
            }

            return SynthesizedPose(
                rotJointIndices = rotIdx,
                rotJointNames = rotNameArr,
                rotQuats = rotFlat,
                posJointIndices = posIdx,
                posJointNames = posNameArr,
                posVecs = posFlat,
            )
        }
    }

    /** Normalized XYZ Euler rotation quaternion in radians. */
    private fun eulerXYZ(rx: Float, ry: Float, rz: Float): Quat {
        val hx = rx * 0.5f
        val hy = ry * 0.5f
        val hz = rz * 0.5f
        val cx = cos(hx)
        val sx = sin(hx)
        val cy = cos(hy)
        val sy = sin(hy)
        val cz = cos(hz)
        val sz = sin(hz)
        // q = qz * qy * qx
        val x = sx * cy * cz - cx * sy * sz
        val y = cx * sy * cz + sx * cy * sz
        val z = cx * cy * sz - sx * sy * cz
        val w = cx * cy * cz + sx * sy * sz
        val len = sqrt(x * x + y * y + z * z + w * w)
        return if (len > 1e-6f) Quat(x / len, y / len, z / len, w / len) else Quat.IDENTITY
    }

    private fun PoseBuilder.addFingerCurl(
        side: String,
        finger: String,
        curl1: Float,
        curl2: Float,
        curl3: Float,
        splay1: Float = 0f,
    ) {
        // Left fingers extend along +Y (curl down toward -Z is -X rotation).
        // Right fingers extend along -Y (curl down toward -Z is +X rotation).
        val sign = if (side == "Left") -1f else 1f
        rotEuler("mHand${finger}1$side", sign * curl1, 0f, sign * splay1)
        rotEuler("mHand${finger}2$side", sign * curl2, 0f, 0f)
        rotEuler("mHand${finger}3$side", sign * curl3, 0f, 0f)
    }

    private fun PoseBuilder.addThumbPose(
        side: String,
        curl1: Float,
        curl2: Float,
        curl3: Float,
        oppose1: Float,
    ) {
        val sign = if (side == "Left") -1f else 1f
        rotEuler("mHandThumb1$side", sign * curl1, 0f, sign * oppose1)
        rotEuler("mHandThumb2$side", sign * curl2, 0f, sign * (oppose1 * 0.4f))
        rotEuler("mHandThumb3$side", sign * curl3, 0f, 0f)
    }

    private fun PoseBuilder.addRelaxedHand(side: String) {
        addThumbPose(side, curl1 = 0.18f, curl2 = 0.22f, curl3 = 0.16f, oppose1 = 0.28f)
        addFingerCurl(side, "Index", curl1 = 0.22f, curl2 = 0.32f, curl3 = 0.22f, splay1 = -0.04f)
        addFingerCurl(side, "Middle", curl1 = 0.28f, curl2 = 0.38f, curl3 = 0.26f)
        addFingerCurl(side, "Ring", curl1 = 0.34f, curl2 = 0.44f, curl3 = 0.30f, splay1 = 0.03f)
        addFingerCurl(side, "Pinky", curl1 = 0.40f, curl2 = 0.48f, curl3 = 0.34f, splay1 = 0.06f)
    }

    private fun PoseBuilder.addPointHand(side: String) {
        addThumbPose(side, curl1 = 0.48f, curl2 = 0.55f, curl3 = 0.38f, oppose1 = 0.62f)
        addFingerCurl(side, "Index", curl1 = 0.04f, curl2 = 0.04f, curl3 = 0.03f)
        addFingerCurl(side, "Middle", curl1 = 1.15f, curl2 = 1.35f, curl3 = 0.90f)
        addFingerCurl(side, "Ring", curl1 = 1.22f, curl2 = 1.40f, curl3 = 0.95f)
        addFingerCurl(side, "Pinky", curl1 = 1.26f, curl2 = 1.42f, curl3 = 0.96f)
    }

    private fun PoseBuilder.addFistHand(side: String) {
        addThumbPose(side, curl1 = 0.62f, curl2 = 0.78f, curl3 = 0.52f, oppose1 = 0.80f)
        addFingerCurl(side, "Index", curl1 = 1.28f, curl2 = 1.45f, curl3 = 1.00f)
        addFingerCurl(side, "Middle", curl1 = 1.32f, curl2 = 1.50f, curl3 = 1.04f)
        addFingerCurl(side, "Ring", curl1 = 1.34f, curl2 = 1.50f, curl3 = 1.04f)
        addFingerCurl(side, "Pinky", curl1 = 1.36f, curl2 = 1.48f, curl3 = 1.02f)
    }

    private fun PoseBuilder.addSaluteHand(side: String) {
        addThumbPose(side, curl1 = 0.24f, curl2 = 0.32f, curl3 = 0.18f, oppose1 = 0.48f)
        addFingerCurl(side, "Index", curl1 = 0.02f, curl2 = 0.02f, curl3 = 0.02f, splay1 = 0.05f)
        addFingerCurl(side, "Middle", curl1 = 0.02f, curl2 = 0.02f, curl3 = 0.02f)
        addFingerCurl(side, "Ring", curl1 = 0.02f, curl2 = 0.02f, curl3 = 0.02f, splay1 = -0.04f)
        addFingerCurl(side, "Pinky", curl1 = 0.02f, curl2 = 0.02f, curl3 = 0.02f, splay1 = -0.08f)
    }

    private fun PoseBuilder.addTypingHand(side: String) {
        addThumbPose(side, curl1 = 0.20f, curl2 = 0.24f, curl3 = 0.16f, oppose1 = 0.36f)
        addFingerCurl(side, "Index", curl1 = 0.46f, curl2 = 0.68f, curl3 = 0.42f, splay1 = -0.04f)
        addFingerCurl(side, "Middle", curl1 = 0.52f, curl2 = 0.72f, curl3 = 0.46f)
        addFingerCurl(side, "Ring", curl1 = 0.50f, curl2 = 0.70f, curl3 = 0.44f, splay1 = 0.04f)
        addFingerCurl(side, "Pinky", curl1 = 0.44f, curl2 = 0.64f, curl3 = 0.40f, splay1 = 0.08f)
    }

    private fun PoseBuilder.addPeaceHand(side: String) {
        addThumbPose(side, curl1 = 0.58f, curl2 = 0.68f, curl3 = 0.42f, oppose1 = 0.72f)
        addFingerCurl(side, "Index", curl1 = 0.04f, curl2 = 0.04f, curl3 = 0.02f, splay1 = -0.18f)
        addFingerCurl(side, "Middle", curl1 = 0.04f, curl2 = 0.04f, curl3 = 0.02f, splay1 = 0.16f)
        addFingerCurl(side, "Ring", curl1 = 1.24f, curl2 = 1.42f, curl3 = 0.96f)
        addFingerCurl(side, "Pinky", curl1 = 1.28f, curl2 = 1.44f, curl3 = 0.98f)
    }

    private fun PoseBuilder.addOpenPalmHand(side: String) {
        addThumbPose(side, curl1 = -0.08f, curl2 = -0.05f, curl3 = 0.02f, oppose1 = -0.18f)
        addFingerCurl(side, "Index", curl1 = -0.06f, curl2 = -0.04f, curl3 = 0.02f, splay1 = -0.14f)
        addFingerCurl(side, "Middle", curl1 = -0.06f, curl2 = -0.04f, curl3 = 0.02f, splay1 = -0.02f)
        addFingerCurl(side, "Ring", curl1 = -0.06f, curl2 = -0.04f, curl3 = 0.02f, splay1 = 0.08f)
        addFingerCurl(side, "Pinky", curl1 = -0.06f, curl2 = -0.04f, curl3 = 0.02f, splay1 = 0.18f)
    }

    private fun buildPose(block: PoseBuilder.() -> Unit): SynthesizedPose = PoseBuilder().apply(block).build()

    private val HAND_POSES: Array<SynthesizedPose?> = arrayOfNulls<SynthesizedPose>(NUM_HAND_POSES).apply {
        // 0 = HAND_POSE_SPREAD (matches AvatarRig rest pose; treated as neutral no-op)
        this[HAND_POSE_SPREAD] = null
        this[HAND_POSE_RELAXED] = buildPose {
            addRelaxedHand("Left")
            addRelaxedHand("Right")
        }
        this[HAND_POSE_POINT_BOTH] = buildPose {
            addPointHand("Left")
            addPointHand("Right")
        }
        this[HAND_POSE_FIST] = buildPose {
            addFistHand("Left")
            addFistHand("Right")
        }
        this[HAND_POSE_RELAXED_L] = buildPose { addRelaxedHand("Left") }
        this[HAND_POSE_POINT_L] = buildPose { addPointHand("Left") }
        this[HAND_POSE_FIST_L] = buildPose { addFistHand("Left") }
        this[HAND_POSE_RELAXED_R] = buildPose { addRelaxedHand("Right") }
        this[HAND_POSE_POINT_R] = buildPose { addPointHand("Right") }
        this[HAND_POSE_FIST_R] = buildPose { addFistHand("Right") }
        this[HAND_POSE_SALUTE_R] = buildPose { addSaluteHand("Right") }
        this[HAND_POSE_TYPING] = buildPose {
            addTypingHand("Left")
            addTypingHand("Right")
        }
        this[HAND_POSE_PEACE_R] = buildPose { addPeaceHand("Right") }
        this[HAND_POSE_PALM_R] = buildPose { addOpenPalmHand("Right") }
    }

    private val SMILE_POSE = buildPose {
        rotEuler("mFaceJaw", 0f, 0.04f, 0f)
        rotEuler("mFaceLipCornerLeft", 0.16f, -0.10f, -0.12f)
        rotEuler("mFaceLipCornerRight", -0.16f, -0.10f, 0.12f)
        rotEuler("mFaceCheekUpperLeft", 0.06f, -0.06f, 0f)
        rotEuler("mFaceCheekUpperRight", -0.06f, -0.06f, 0f)
        pos("mFaceLipCornerLeft", -0.003f, 0.005f, 0.006f)
        pos("mFaceLipCornerRight", -0.003f, -0.005f, 0.006f)
        pos("mFaceLipUpperCenter", 0.001f, 0f, 0.002f)
        pos("mFaceCheekUpperLeft", 0.002f, 0.002f, 0.004f)
        pos("mFaceCheekUpperRight", 0.002f, -0.002f, 0.004f)
        pos("mFaceEyeLidLowerLeft", 0f, 0f, 0.002f)
        pos("mFaceEyeLidLowerRight", 0f, 0f, 0.002f)
    }

    private val TOOTH_SMILE_POSE = buildPose {
        rotEuler("mFaceJaw", 0f, 0.11f, 0f)
        rotEuler("mFaceLipCornerLeft", 0.22f, -0.12f, -0.16f)
        rotEuler("mFaceLipCornerRight", -0.22f, -0.12f, 0.16f)
        rotEuler("mFaceCheekUpperLeft", 0.08f, -0.08f, 0f)
        rotEuler("mFaceCheekUpperRight", -0.08f, -0.08f, 0f)
        pos("mFaceLipCornerLeft", -0.004f, 0.006f, 0.007f)
        pos("mFaceLipCornerRight", -0.004f, -0.006f, 0.007f)
        pos("mFaceLipUpperCenter", 0.002f, 0f, 0.004f)
        pos("mFaceLipLowerCenter", 0.001f, 0f, -0.003f)
        pos("mFaceCheekUpperLeft", 0.003f, 0.003f, 0.005f)
        pos("mFaceCheekUpperRight", 0.003f, -0.003f, 0.005f)
    }

    private val FROWN_POSE = buildPose {
        rotEuler("mFaceLipCornerLeft", -0.18f, 0.08f, 0.10f)
        rotEuler("mFaceLipCornerRight", 0.18f, 0.08f, -0.10f)
        rotEuler("mFaceEyebrowInnerLeft", -0.14f, 0.06f, 0f)
        rotEuler("mFaceEyebrowInnerRight", 0.14f, 0.06f, 0f)
        pos("mFaceLipCornerLeft", 0f, -0.002f, -0.006f)
        pos("mFaceLipCornerRight", 0f, 0.002f, -0.006f)
        pos("mFaceLipUpperCenter", 0f, 0f, -0.002f)
        pos("mFaceEyebrowInnerLeft", 0f, -0.002f, -0.003f)
        pos("mFaceEyebrowInnerRight", 0f, 0.002f, -0.003f)
        pos("mFaceForeheadCenter", 0f, 0f, -0.003f)
    }

    private val LAUGH_POSE = buildPose {
        rotEuler("mFaceJaw", 0f, 0.24f, 0f)
        rotEuler("mFaceLipCornerLeft", 0.24f, -0.14f, -0.18f)
        rotEuler("mFaceLipCornerRight", -0.24f, -0.14f, 0.18f)
        rotEuler("mFaceCheekUpperLeft", 0.10f, -0.10f, 0f)
        rotEuler("mFaceCheekUpperRight", -0.10f, -0.10f, 0f)
        rotEuler("mFaceEyeLidUpperLeft", 0f, 0.12f, 0f)
        rotEuler("mFaceEyeLidUpperRight", 0f, 0.12f, 0f)
        pos("mFaceLipCornerLeft", -0.005f, 0.006f, 0.007f)
        pos("mFaceLipCornerRight", -0.005f, -0.006f, 0.007f)
        pos("mFaceLipUpperCenter", 0.002f, 0f, 0.004f)
        pos("mFaceCheekUpperLeft", 0.003f, 0.003f, 0.006f)
        pos("mFaceCheekUpperRight", 0.003f, -0.003f, 0.006f)
        pos("mFaceEyeLidLowerLeft", 0f, 0f, 0.003f)
        pos("mFaceEyeLidLowerRight", 0f, 0f, 0.003f)
    }

    private val SURPRISE_POSE = buildPose {
        rotEuler("mFaceJaw", 0f, 0.26f, 0f)
        rotEuler("mFaceEyebrowCenterLeft", 0f, -0.16f, 0f)
        rotEuler("mFaceEyebrowCenterRight", 0f, -0.16f, 0f)
        rotEuler("mFaceEyeLidUpperLeft", 0f, -0.18f, 0f)
        rotEuler("mFaceEyeLidUpperRight", 0f, -0.18f, 0f)
        pos("mFaceEyebrowInnerLeft", 0f, 0f, 0.006f)
        pos("mFaceEyebrowCenterLeft", 0f, 0f, 0.007f)
        pos("mFaceEyebrowOuterLeft", 0f, 0f, 0.005f)
        pos("mFaceEyebrowInnerRight", 0f, 0f, 0.006f)
        pos("mFaceEyebrowCenterRight", 0f, 0f, 0.007f)
        pos("mFaceEyebrowOuterRight", 0f, 0f, 0.005f)
        pos("mFaceForeheadCenter", 0f, 0f, 0.005f)
        pos("mFaceLipCornerLeft", 0.002f, -0.004f, -0.002f)
        pos("mFaceLipCornerRight", 0.002f, 0.004f, -0.002f)
        pos("mFaceLipUpperCenter", 0.003f, 0f, 0.002f)
    }

    private val WINK_POSE = buildPose {
        rotEuler("mFaceEyeLidUpperLeft", 0f, 0.42f, 0f)
        rotEuler("mFaceEyeLidLowerLeft", 0f, -0.18f, 0f)
        rotEuler("mFaceEyebrowCenterLeft", 0f, 0.10f, 0f)
        rotEuler("mFaceLipCornerLeft", 0.18f, -0.10f, -0.12f)
        rotEuler("mFaceCheekUpperLeft", 0.08f, -0.08f, 0f)
        pos("mFaceEyeLidUpperLeft", 0f, 0f, -0.006f)
        pos("mFaceEyeLidLowerLeft", 0f, 0f, 0.004f)
        pos("mFaceEyebrowCenterLeft", 0f, 0f, -0.003f)
        pos("mFaceLipCornerLeft", -0.002f, 0.004f, 0.005f)
        pos("mFaceCheekUpperLeft", 0.002f, 0.002f, 0.004f)
    }

    private val SAD_POSE = buildPose {
        rotEuler("mFaceJaw", 0f, 0.05f, 0f)
        rotEuler("mFaceLipCornerLeft", -0.20f, 0.10f, 0.12f)
        rotEuler("mFaceLipCornerRight", 0.20f, 0.10f, -0.12f)
        rotEuler("mFaceEyebrowInnerLeft", 0.18f, -0.08f, 0f)
        rotEuler("mFaceEyebrowInnerRight", -0.18f, -0.08f, 0f)
        rotEuler("mFaceEyebrowOuterLeft", -0.12f, 0.06f, 0f)
        rotEuler("mFaceEyebrowOuterRight", 0.12f, 0.06f, 0f)
        pos("mFaceLipCornerLeft", 0f, -0.002f, -0.007f)
        pos("mFaceLipCornerRight", 0f, 0.002f, -0.007f)
        pos("mFaceEyebrowInnerLeft", 0f, -0.002f, 0.004f)
        pos("mFaceEyebrowInnerRight", 0f, 0.002f, 0.004f)
        pos("mFaceEyebrowOuterLeft", 0f, 0f, -0.003f)
        pos("mFaceEyebrowOuterRight", 0f, 0f, -0.003f)
        pos("mFaceForeheadCenter", 0f, 0f, 0.002f)
    }

    private val ANGER_POSE = buildPose {
        rotEuler("mFaceJaw", 0f, 0.08f, 0f)
        rotEuler("mFaceEyebrowInnerLeft", -0.26f, 0.14f, 0.12f)
        rotEuler("mFaceEyebrowInnerRight", 0.26f, 0.14f, -0.12f)
        rotEuler("mFaceEyebrowCenterLeft", -0.16f, 0.10f, 0f)
        rotEuler("mFaceEyebrowCenterRight", 0.16f, 0.10f, 0f)
        rotEuler("mFaceLipCornerLeft", -0.16f, 0.10f, 0.08f)
        rotEuler("mFaceLipCornerRight", 0.16f, 0.10f, -0.08f)
        pos("mFaceEyebrowInnerLeft", 0.002f, -0.004f, -0.006f)
        pos("mFaceEyebrowInnerRight", 0.002f, 0.004f, -0.006f)
        pos("mFaceForeheadCenter", 0.001f, 0f, -0.005f)
        pos("mFaceNoseCenter", 0.001f, 0f, 0.002f)
        pos("mFaceLipUpperCenter", 0.002f, 0f, 0.002f)
        pos("mFaceLipCornerLeft", 0f, -0.002f, -0.005f)
        pos("mFaceLipCornerRight", 0f, 0.002f, -0.005f)
    }

    private val AFRAID_POSE = buildPose {
        rotEuler("mFaceJaw", 0f, 0.18f, 0f)
        rotEuler("mFaceEyebrowInnerLeft", 0.22f, -0.12f, 0f)
        rotEuler("mFaceEyebrowInnerRight", -0.22f, -0.12f, 0f)
        rotEuler("mFaceEyeLidUpperLeft", 0f, -0.20f, 0f)
        rotEuler("mFaceEyeLidUpperRight", 0f, -0.20f, 0f)
        rotEuler("mFaceLipCornerLeft", -0.14f, 0.08f, -0.10f)
        rotEuler("mFaceLipCornerRight", 0.14f, 0.08f, 0.10f)
        pos("mFaceEyebrowInnerLeft", 0f, -0.003f, 0.006f)
        pos("mFaceEyebrowInnerRight", 0f, 0.003f, 0.006f)
        pos("mFaceForeheadCenter", 0f, 0f, 0.005f)
        pos("mFaceLipCornerLeft", -0.003f, 0.004f, -0.004f)
        pos("mFaceLipCornerRight", -0.003f, -0.004f, -0.004f)
    }

    private val BORED_POSE = buildPose {
        rotEuler("mFaceEyeLidUpperLeft", 0f, 0.22f, 0f)
        rotEuler("mFaceEyeLidUpperRight", 0f, 0.22f, 0f)
        rotEuler("mFaceLipCornerLeft", -0.08f, 0.04f, 0f)
        rotEuler("mFaceLipCornerRight", 0.08f, 0.04f, 0f)
        pos("mFaceEyeLidUpperLeft", 0f, 0f, -0.003f)
        pos("mFaceEyeLidUpperRight", 0f, 0f, -0.003f)
        pos("mFaceLipCornerLeft", 0f, 0f, -0.002f)
        pos("mFaceLipCornerRight", 0f, 0f, -0.002f)
    }

    private val EMBARRASSED_POSE = buildPose {
        rotEuler("mFaceEyebrowInnerLeft", 0.14f, -0.06f, 0f)
        rotEuler("mFaceEyebrowInnerRight", -0.14f, -0.06f, 0f)
        rotEuler("mFaceLipCornerLeft", 0.08f, -0.04f, -0.08f)
        rotEuler("mFaceLipCornerRight", -0.08f, -0.04f, 0.08f)
        pos("mFaceLipCornerLeft", -0.002f, 0.003f, 0.002f)
        pos("mFaceLipCornerRight", -0.002f, -0.003f, 0.002f)
        pos("mFaceCheekUpperLeft", 0.002f, 0.002f, 0.002f)
        pos("mFaceCheekUpperRight", 0.002f, -0.002f, 0.002f)
    }

    private val DISDAIN_POSE = buildPose {
        rotEuler("mFaceEyeLidUpperLeft", 0f, 0.18f, 0f)
        rotEuler("mFaceEyeLidUpperRight", 0f, 0.18f, 0f)
        rotEuler("mFaceEyebrowOuterLeft", 0f, -0.10f, 0f)
        rotEuler("mFaceLipCornerLeft", 0.14f, -0.06f, -0.10f)
        pos("mFaceLipCornerLeft", -0.002f, 0.004f, 0.004f)
        pos("mFaceLipCornerRight", 0f, -0.001f, -0.002f)
        pos("mFaceNoseCenter", 0f, 0f, 0.002f)
    }

    private val REPULSED_POSE = buildPose {
        rotEuler("mFaceEyebrowInnerLeft", -0.18f, 0.10f, 0f)
        rotEuler("mFaceEyebrowInnerRight", 0.18f, 0.10f, 0f)
        rotEuler("mFaceLipUpperCenter", 0f, -0.12f, 0f)
        rotEuler("mFaceLipCornerLeft", -0.14f, 0.06f, 0f)
        rotEuler("mFaceLipCornerRight", 0.14f, 0.06f, 0f)
        pos("mFaceNoseCenter", 0.001f, 0f, 0.004f)
        pos("mFaceLipUpperCenter", 0.002f, 0f, 0.004f)
        pos("mFaceLipCornerLeft", 0f, 0f, -0.004f)
        pos("mFaceLipCornerRight", 0f, 0f, -0.004f)
    }

    private val SHRUG_POSE = buildPose {
        rotEuler("mFaceEyebrowCenterLeft", 0f, -0.12f, 0f)
        rotEuler("mFaceEyebrowCenterRight", 0f, -0.12f, 0f)
        rotEuler("mFaceLipCornerLeft", -0.10f, 0.06f, 0f)
        rotEuler("mFaceLipCornerRight", 0.10f, 0.06f, 0f)
        pos("mFaceEyebrowCenterLeft", 0f, 0f, 0.004f)
        pos("mFaceEyebrowCenterRight", 0f, 0f, 0.004f)
        pos("mFaceLipCornerLeft", 0f, -0.002f, -0.003f)
        pos("mFaceLipCornerRight", 0f, 0.002f, -0.003f)
    }

    private val KISS_POSE = buildPose {
        rotEuler("mFaceLipUpperCenter", 0f, -0.14f, 0f)
        rotEuler("mFaceLipLowerCenter", 0f, 0.14f, 0f)
        pos("mFaceLipUpperCenter", 0.006f, 0f, 0.001f)
        pos("mFaceLipUpperLeft", 0.005f, -0.003f, 0.001f)
        pos("mFaceLipUpperRight", 0.005f, 0.003f, 0.001f)
        pos("mFaceLipLowerCenter", 0.006f, 0f, -0.001f)
        pos("mFaceLipCornerLeft", 0.004f, -0.006f, 0f)
        pos("mFaceLipCornerRight", 0.004f, 0.006f, 0f)
    }

    private val OPEN_MOUTH_POSE = buildPose {
        rotEuler("mFaceJaw", 0f, 0.30f, 0f)
        pos("mFaceChin", 0f, 0f, -0.004f)
        pos("mFaceLipUpperCenter", 0.002f, 0f, 0.002f)
        pos("mFaceLipLowerCenter", 0.001f, 0f, -0.004f)
    }

    private val TONGUE_OUT_POSE = buildPose {
        rotEuler("mFaceJaw", 0f, 0.22f, 0f)
        rotEuler("mFaceTongueBase", 0f, 0.12f, 0f)
        rotEuler("mFaceTongueTip", 0f, 0.18f, 0f)
        pos("mFaceTongueBase", 0.014f, 0f, -0.002f)
        pos("mFaceTongueTip", 0.018f, 0f, -0.004f)
        pos("mFaceLipLowerCenter", 0.002f, 0f, -0.003f)
    }

    private val WORRY_POSE = buildPose {
        rotEuler("mFaceEyebrowInnerLeft", 0.20f, -0.10f, 0f)
        rotEuler("mFaceEyebrowInnerRight", -0.20f, -0.10f, 0f)
        rotEuler("mFaceLipCornerLeft", -0.12f, 0.06f, 0f)
        rotEuler("mFaceLipCornerRight", 0.12f, 0.06f, 0f)
        pos("mFaceEyebrowInnerLeft", 0f, -0.003f, 0.005f)
        pos("mFaceEyebrowInnerRight", 0f, 0.003f, 0.005f)
        pos("mFaceForeheadCenter", 0f, 0f, 0.003f)
        pos("mFaceLipCornerLeft", 0f, 0f, -0.004f)
        pos("mFaceLipCornerRight", 0f, 0f, -0.004f)
    }

    private val EMOTE_POSES: Map<String, SynthesizedPose> = mapOf(
        "express_smile" to SMILE_POSE,
        "express_toothsmile" to TOOTH_SMILE_POSE,
        "express_frown" to FROWN_POSE,
        "express_laugh_short" to LAUGH_POSE,
        "express_laugh" to LAUGH_POSE,
        "express_surprise_emote" to SURPRISE_POSE,
        "express_surprise" to SURPRISE_POSE,
        "express_wink_emote" to WINK_POSE,
        "express_wink" to WINK_POSE,
        "express_sad_emote" to SAD_POSE,
        "express_sad" to SAD_POSE,
        "express_cry_emote" to SAD_POSE,
        "express_anger_emote" to ANGER_POSE,
        "express_anger" to ANGER_POSE,
        "express_afraid_emote" to AFRAID_POSE,
        "express_afraid" to AFRAID_POSE,
        "express_bored_emote" to BORED_POSE,
        "express_bored" to BORED_POSE,
        "express_embarrassed_emote" to EMBARRASSED_POSE,
        "express_embarrassed" to EMBARRASSED_POSE,
        "express_disdain" to DISDAIN_POSE,
        "express_repulsed_emote" to REPULSED_POSE,
        "express_repulsed" to REPULSED_POSE,
        "express_shrug_emote" to SHRUG_POSE,
        "express_shrug" to SHRUG_POSE,
        "express_kiss" to KISS_POSE,
        "express_open_mouth" to OPEN_MOUTH_POSE,
        "express_tongue_out" to TONGUE_OUT_POSE,
        "express_worry_emote" to WORRY_POSE,
        "express_worry" to WORRY_POSE,
    )

    /**
     * Returns the synthesized Bento `mHand*` pose for [handPose], or `null` if [handPose] is
     * neutral (`0` / [HAND_POSE_SPREAD]) or out of range.
     */
    fun handPoseFor(handPose: Int): SynthesizedPose? = if (handPose in 1 until HAND_POSES.size) HAND_POSES[handPose] else null

    /**
     * Returns the synthesized Bento `mFace*` expression pose for [emoteName], or `null` if
     * [emoteName] is blank or unrecognized.
     */
    fun emotePoseFor(emoteName: String): SynthesizedPose? {
        if (emoteName.isEmpty()) return null
        EMOTE_POSES[emoteName]?.let { return it }
        val normalized = emoteName.trim().lowercase(Locale.ROOT)
        return if (normalized.isEmpty()) null else EMOTE_POSES[normalized]
    }
}
