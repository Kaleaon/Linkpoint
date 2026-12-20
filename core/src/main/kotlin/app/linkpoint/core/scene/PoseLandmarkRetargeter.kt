package app.linkpoint.core.scene

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Canonical 3D body landmark identifiers matching ML Kit Pose Detection (BlazePose 33-point topology)
 * for on-device camera/photo pose retargeting onto Second Life's [AvatarRig] skeleton.
 */
enum class BodyLandmarkType {
    NOSE,
    LEFT_EYE,
    RIGHT_EYE,
    LEFT_EAR,
    RIGHT_EAR,
    LEFT_SHOULDER,
    RIGHT_SHOULDER,
    LEFT_ELBOW,
    RIGHT_ELBOW,
    LEFT_WRIST,
    RIGHT_WRIST,
    LEFT_PINKY,
    RIGHT_PINKY,
    LEFT_INDEX,
    RIGHT_INDEX,
    LEFT_THUMB,
    RIGHT_THUMB,
    LEFT_HIP,
    RIGHT_HIP,
    LEFT_KNEE,
    RIGHT_KNEE,
    LEFT_ANKLE,
    RIGHT_ANKLE,
    LEFT_HEEL,
    RIGHT_HEEL,
    LEFT_FOOT_INDEX,
    RIGHT_FOOT_INDEX,
}

/**
 * 3D body landmark point in camera / ML Kit world coordinates:
 * - `+X`: image right (subject's left when facing camera)
 * - `+Y`: image down (gravity direction)
 * - `+Z`: away from camera (depth into screen; negative Z is closer to camera)
 *
 * [visibility] is in `[0f, 1f]` (e.g. ML Kit's `inFrameLikelihood`).
 */
data class BodyLandmark3D(
    val x: Float,
    val y: Float,
    val z: Float,
    val visibility: Float = 1f,
) {
    val isFinite: Boolean
        get() = x.isFinite() && y.isFinite() && z.isFinite() && visibility.isFinite()
}

/** Configuration for [PoseLandmarkRetargeter.retarget]. */
data class PoseRetargetOptions(
    val minVisibility: Float = DEFAULT_MIN_VISIBILITY,
    val mirrorCamera: Boolean = false,
) {
    init {
        require(minVisibility.isFinite() && minVisibility in 0f..1f) {
            "minVisibility must be in 0..1 (was $minVisibility)"
        }
    }

    companion object {
        const val DEFAULT_MIN_VISIBILITY = 0.5f
    }
}

/** Outcome of retargeting 3D body landmarks onto [AvatarPoser] joint rotations. */
data class PoseRetargetResult(
    val rotations: Map<String, BoneRotationDeg>,
    val updatedBones: Set<String>,
    val skippedBones: Set<String>,
    val averageConfidence: Float,
)

/**
 * Pure-Kotlin 3D body-landmark-to-skeleton retargeting solver for Avatar Poser Studio.
 *
 * Converts ML Kit / BlazePose 3D landmarks into clamped [BoneRotationDeg] values in Second Life
 * avatar local space (`+X` forward, `+Y` left, `+Z` up) for head, neck, chest, torso, pelvis,
 * shoulders, elbows, wrists, hips, knees, and ankles.
 *
 * Low-confidence or occluded landmarks below [PoseRetargetOptions.minVisibility] are filtered out
 * so occluded limbs keep their current rotation in `currentRotations` instead of snapping.
 */
object PoseLandmarkRetargeter {

    private const val MIN_SEGMENT_LENGTH = 1e-4f

    private val SL_UP = Vec3(0f, 0f, 1f)
    private val SL_DOWN = Vec3(0f, 0f, -1f)
    private val SL_FORWARD = Vec3(1f, 0f, 0f)
    private val SL_LEFT = Vec3(0f, 1f, 0f)
    private val SL_RIGHT = Vec3(0f, -1f, 0f)

    /**
     * Retarget [landmarks] onto Second Life [BoneRotationDeg] values, preserving any bone's
     * entry in [currentRotations] when its required landmarks are missing or below
     * [PoseRetargetOptions.minVisibility].
     */
    fun retarget(
        landmarks: Map<BodyLandmarkType, BodyLandmark3D>,
        currentRotations: Map<String, BoneRotationDeg> = emptyMap(),
        options: PoseRetargetOptions = PoseRetargetOptions(),
    ): PoseRetargetResult {
        val validSl = HashMap<BodyLandmarkType, Vec3>(landmarks.size)
        val confidences = ArrayList<Float>(landmarks.size)
        for ((type, lm) in landmarks) {
            if (!lm.isFinite || lm.visibility < options.minVisibility) continue
            val mappedType = if (options.mirrorCamera) mirrorLandmarkType(type) else type
            val slX = -lm.z
            val slY = if (options.mirrorCamera) -lm.x else lm.x
            val slZ = -lm.y
            validSl[mappedType] = Vec3(slX, slY, slZ)
            confidences += lm.visibility.coerceIn(0f, 1f)
        }

        val out = HashMap<String, BoneRotationDeg>(currentRotations)
        val updated = LinkedHashSet<String>()
        val skipped = LinkedHashSet<String>()

        fun applyOrKeep(boneName: String, solved: BoneRotationDeg?) {
            if (solved == null) {
                skipped += boneName
                return
            }
            val clamped = solved.clamped()
            if (clamped.isZero) {
                out.remove(boneName)
            } else {
                out[boneName] = clamped
            }
            updated += boneName
        }

        fun currentQuat(boneName: String): Quat = (out[boneName] ?: BoneRotationDeg.ZERO).toQuat()

        val lHip = validSl[BodyLandmarkType.LEFT_HIP]
        val rHip = validSl[BodyLandmarkType.RIGHT_HIP]
        val lShoulder = validSl[BodyLandmarkType.LEFT_SHOULDER]
        val rShoulder = validSl[BodyLandmarkType.RIGHT_SHOULDER]

        val hipMid = midpoint(lHip, rHip)
        val shoulderMid = midpoint(lShoulder, rShoulder)

        // 1. Pelvis: derived from hip lateral axis (+Y left) and spine axis (+Z up)
        val pelvisSolved: BoneRotationDeg? = if (lHip != null && rHip != null) {
            val hipLeftDir = safeDir(rHip, lHip)
            val spineUpDir = if (hipMid != null && shoulderMid != null) safeDir(hipMid, shoulderMid) else SL_UP
            if (hipLeftDir != null && spineUpDir != null) {
                val qPelvis = basisToQuat(leftHint = hipLeftDir, upHint = spineUpDir)
                quatToBoneRotationDeg(qPelvis)
            } else {
                null
            }
        } else {
            null
        }
        applyOrKeep("mPelvis", pelvisSolved)
        val pelvisWorldQ = currentQuat("mPelvis")

        // 2. Torso & Chest: split spine bend/twist cleanly between mTorso and mChest
        val spineSolvedPair: Pair<BoneRotationDeg, BoneRotationDeg>? =
            if (hipMid != null && shoulderMid != null && lShoulder != null && rShoulder != null) {
                val spineDir = safeDir(hipMid, shoulderMid)
                val shoulderLeftDir = safeDir(rShoulder, lShoulder)
                if (spineDir != null && shoulderLeftDir != null) {
                    val torsoWorldQ = basisToQuat(leftHint = shoulderLeftDir, upHint = spineDir)
                    val spineLocalQ = (pelvisWorldQ.inverse() * torsoWorldQ).normalized()
                    val fullDeg = quatToBoneRotationDeg(spineLocalQ)
                    val torsoDeg = BoneRotationDeg(
                        pitchDeg = fullDeg.pitchDeg * 0.45f,
                        yawDeg = fullDeg.yawDeg * 0.45f,
                        rollDeg = fullDeg.rollDeg * 0.45f,
                    )
                    val chestDeg = BoneRotationDeg(
                        pitchDeg = fullDeg.pitchDeg * 0.55f,
                        yawDeg = fullDeg.yawDeg * 0.55f,
                        rollDeg = fullDeg.rollDeg * 0.55f,
                    )
                    torsoDeg to chestDeg
                } else {
                    null
                }
            } else {
                null
            }
        applyOrKeep("mTorso", spineSolvedPair?.first)
        val torsoWorldQ = (pelvisWorldQ * currentQuat("mTorso")).normalized()

        applyOrKeep("mChest", spineSolvedPair?.second)
        val chestWorldQ = (torsoWorldQ * currentQuat("mChest")).normalized()

        // 3. Neck & Head
        val nose = validSl[BodyLandmarkType.NOSE]
        val lEar = validSl[BodyLandmarkType.LEFT_EAR]
        val rEar = validSl[BodyLandmarkType.RIGHT_EAR]
        val lEye = validSl[BodyLandmarkType.LEFT_EYE]
        val rEye = validSl[BodyLandmarkType.RIGHT_EYE]
        val headCenter = midpoint(lEar, rEar) ?: midpoint(lEye, rEye) ?: nose

        val neckSolved: BoneRotationDeg? = if (shoulderMid != null && headCenter != null) {
            val neckDirWorld = safeDir(shoulderMid, headCenter)
            if (neckDirWorld != null) {
                val neckLocalDir = chestWorldQ.inverse().rotate(neckDirWorld).normalized()
                val qNeck = quatFromTo(SL_UP, neckLocalDir)
                val full = quatToBoneRotationDeg(qNeck)
                BoneRotationDeg(
                    pitchDeg = full.pitchDeg * 0.45f,
                    yawDeg = full.yawDeg * 0.45f,
                    rollDeg = full.rollDeg * 0.45f,
                )
            } else {
                null
            }
        } else {
            null
        }
        applyOrKeep("mNeck", neckSolved)
        val neckWorldQ = (chestWorldQ * currentQuat("mNeck")).normalized()

        val headSolved: BoneRotationDeg? = if (nose != null && ((lEar != null && rEar != null) || (lEye != null && rEye != null))) {
            val earMid = midpoint(lEar, rEar) ?: midpoint(lEye, rEye)
            val headLeftHint = if (lEar != null && rEar != null) safeDir(rEar, lEar) else safeDir(rEye!!, lEye!!)
            val headForwardHint = if (earMid != null) safeDir(earMid, nose) else null
            if (headLeftHint != null && headForwardHint != null) {
                val headWorldQ = basisFromForwardAndLeft(forwardHint = headForwardHint, leftHint = headLeftHint)
                val headLocalQ = (neckWorldQ.inverse() * headWorldQ).normalized()
                quatToBoneRotationDeg(headLocalQ)
            } else {
                null
            }
        } else if (shoulderMid != null && nose != null) {
            val dirWorld = safeDir(shoulderMid, nose)
            if (dirWorld != null) {
                val dirLocal = neckWorldQ.inverse().rotate(dirWorld).normalized()
                quatToBoneRotationDeg(quatFromTo(SL_UP, dirLocal))
            } else {
                null
            }
        } else {
            null
        }
        applyOrKeep("mHead", headSolved)

        // 4. Left Arm chain: mShoulderLeft -> mElbowLeft -> mWristLeft
        solveLimbChain(
            parentWorldQ = chestWorldQ,
            jointA = validSl[BodyLandmarkType.LEFT_SHOULDER],
            jointB = validSl[BodyLandmarkType.LEFT_ELBOW],
            jointC = validSl[BodyLandmarkType.LEFT_WRIST],
            jointD = midpoint(validSl[BodyLandmarkType.LEFT_INDEX], validSl[BodyLandmarkType.LEFT_PINKY])
                ?: validSl[BodyLandmarkType.LEFT_INDEX]
                ?: validSl[BodyLandmarkType.LEFT_THUMB],
            restUpper = SL_LEFT,
            restLower = SL_LEFT,
            restEnd = SL_LEFT,
            upperBone = "mShoulderLeft",
            lowerBone = "mElbowLeft",
            endBone = "mWristLeft",
            applyOrKeep = ::applyOrKeep,
            currentQuat = ::currentQuat,
        )

        // 5. Right Arm chain: mShoulderRight -> mElbowRight -> mWristRight
        solveLimbChain(
            parentWorldQ = chestWorldQ,
            jointA = validSl[BodyLandmarkType.RIGHT_SHOULDER],
            jointB = validSl[BodyLandmarkType.RIGHT_ELBOW],
            jointC = validSl[BodyLandmarkType.RIGHT_WRIST],
            jointD = midpoint(validSl[BodyLandmarkType.RIGHT_INDEX], validSl[BodyLandmarkType.RIGHT_PINKY])
                ?: validSl[BodyLandmarkType.RIGHT_INDEX]
                ?: validSl[BodyLandmarkType.RIGHT_THUMB],
            restUpper = SL_RIGHT,
            restLower = SL_RIGHT,
            restEnd = SL_RIGHT,
            upperBone = "mShoulderRight",
            lowerBone = "mElbowRight",
            endBone = "mWristRight",
            applyOrKeep = ::applyOrKeep,
            currentQuat = ::currentQuat,
        )

        // 6. Left Leg chain: mHipLeft -> mKneeLeft -> mAnkleLeft
        solveLimbChain(
            parentWorldQ = pelvisWorldQ,
            jointA = validSl[BodyLandmarkType.LEFT_HIP],
            jointB = validSl[BodyLandmarkType.LEFT_KNEE],
            jointC = validSl[BodyLandmarkType.LEFT_ANKLE],
            jointD = validSl[BodyLandmarkType.LEFT_FOOT_INDEX],
            restUpper = SL_DOWN,
            restLower = SL_DOWN,
            restEnd = SL_FORWARD,
            upperBone = "mHipLeft",
            lowerBone = "mKneeLeft",
            endBone = "mAnkleLeft",
            applyOrKeep = ::applyOrKeep,
            currentQuat = ::currentQuat,
        )

        // 7. Right Leg chain: mHipRight -> mKneeRight -> mAnkleRight
        solveLimbChain(
            parentWorldQ = pelvisWorldQ,
            jointA = validSl[BodyLandmarkType.RIGHT_HIP],
            jointB = validSl[BodyLandmarkType.RIGHT_KNEE],
            jointC = validSl[BodyLandmarkType.RIGHT_ANKLE],
            jointD = validSl[BodyLandmarkType.RIGHT_FOOT_INDEX],
            restUpper = SL_DOWN,
            restLower = SL_DOWN,
            restEnd = SL_FORWARD,
            upperBone = "mHipRight",
            lowerBone = "mKneeRight",
            endBone = "mAnkleRight",
            applyOrKeep = ::applyOrKeep,
            currentQuat = ::currentQuat,
        )

        val avgConf = if (confidences.isEmpty()) 0f else confidences.sum() / confidences.size
        return PoseRetargetResult(
            rotations = out,
            updatedBones = updated,
            skippedBones = skipped,
            averageConfidence = avgConf,
        )
    }

    private fun solveLimbChain(
        parentWorldQ: Quat,
        jointA: Vec3?,
        jointB: Vec3?,
        jointC: Vec3?,
        jointD: Vec3?,
        restUpper: Vec3,
        restLower: Vec3,
        restEnd: Vec3,
        upperBone: String,
        lowerBone: String,
        endBone: String,
        applyOrKeep: (String, BoneRotationDeg?) -> Unit,
        currentQuat: (String) -> Quat,
    ) {
        val upperSolved: BoneRotationDeg? = if (jointA != null && jointB != null) {
            val dirWorld = safeDir(jointA, jointB)
            if (dirWorld != null) {
                val dirLocal = parentWorldQ.inverse().rotate(dirWorld).normalized()
                quatToBoneRotationDeg(quatFromTo(restUpper, dirLocal))
            } else {
                null
            }
        } else {
            null
        }
        applyOrKeep(upperBone, upperSolved)
        val upperWorldQ = (parentWorldQ * currentQuat(upperBone)).normalized()

        val lowerSolved: BoneRotationDeg? = if (jointB != null && jointC != null) {
            val dirWorld = safeDir(jointB, jointC)
            if (dirWorld != null) {
                val dirLocal = upperWorldQ.inverse().rotate(dirWorld).normalized()
                quatToBoneRotationDeg(quatFromTo(restLower, dirLocal))
            } else {
                null
            }
        } else {
            null
        }
        applyOrKeep(lowerBone, lowerSolved)
        val lowerWorldQ = (upperWorldQ * currentQuat(lowerBone)).normalized()

        val endSolved: BoneRotationDeg? = if (jointC != null && jointD != null) {
            val dirWorld = safeDir(jointC, jointD)
            if (dirWorld != null) {
                val dirLocal = lowerWorldQ.inverse().rotate(dirWorld).normalized()
                quatToBoneRotationDeg(quatFromTo(restEnd, dirLocal))
            } else {
                null
            }
        } else {
            null
        }
        applyOrKeep(endBone, endSolved)
    }

    internal fun quatToBoneRotationDeg(q: Quat): BoneRotationDeg {
        val euler = q.normalized().toEulerDegrees()
        // Quat.toEulerDegrees returns Vec3(x = rollDeg, y = pitchDeg, z = yawDeg) for qZ(yaw)*qY(pitch)*qX(roll)
        return BoneRotationDeg(
            pitchDeg = euler.y,
            yawDeg = euler.z,
            rollDeg = euler.x,
        ).clamped()
    }

    internal fun quatFromTo(fromUnit: Vec3, toUnit: Vec3): Quat {
        val a = fromUnit.normalized()
        val b = toUnit.normalized()
        val dot = a.dot(b).coerceIn(-1f, 1f)
        if (dot > 1f - 1e-5f) return Quat.IDENTITY
        if (dot < -1f + 1e-5f) {
            val orthoSeed = if (abs(a.x) < 0.9f) SL_FORWARD else SL_UP
            val axis = a.cross(orthoSeed).normalized()
            return Quat(axis.x, axis.y, axis.z, 0f)
        }
        val cross = a.cross(b)
        val w = sqrt(a.dot(a) * b.dot(b)) + dot
        return Quat(cross.x, cross.y, cross.z, w).normalized()
    }

    /** Build an orthonormal SL rotation quaternion from approximate left (+Y) and up (+Z) directions. */
    private fun basisToQuat(leftHint: Vec3, upHint: Vec3): Quat {
        val zAxis = upHint.normalized()
        var xAxis = leftHint.cross(zAxis)
        if (xAxis.length() < MIN_SEGMENT_LENGTH) {
            return quatFromTo(SL_UP, zAxis)
        }
        xAxis = xAxis.normalized()
        val yAxis = zAxis.cross(xAxis).normalized()
        return rotMatrixToQuat(xAxis, yAxis, zAxis)
    }

    /** Build an orthonormal SL rotation quaternion from approximate forward (+X) and left (+Y) directions. */
    private fun basisFromForwardAndLeft(forwardHint: Vec3, leftHint: Vec3): Quat {
        val xAxis = forwardHint.normalized()
        var zAxis = xAxis.cross(leftHint)
        if (zAxis.length() < MIN_SEGMENT_LENGTH) {
            return quatFromTo(SL_FORWARD, xAxis)
        }
        zAxis = zAxis.normalized()
        val yAxis = zAxis.cross(xAxis).normalized()
        return rotMatrixToQuat(xAxis, yAxis, zAxis)
    }

    /** Convert column vectors (xAxis, yAxis, zAxis) of a 3x3 rotation matrix into a unit [Quat]. */
    private fun rotMatrixToQuat(x: Vec3, y: Vec3, z: Vec3): Quat {
        val m00 = x.x
        val m01 = y.x
        val m02 = z.x
        val m10 = x.y
        val m11 = y.y
        val m12 = z.y
        val m20 = x.z
        val m21 = y.z
        val m22 = z.z

        val trace = m00 + m11 + m22
        val q = when {
            trace > 0f -> {
                val s = sqrt(trace + 1f) * 2f
                Quat(
                    x = (m21 - m12) / s,
                    y = (m02 - m20) / s,
                    z = (m10 - m01) / s,
                    w = 0.25f * s,
                )
            }

            m00 > m11 && m00 > m22 -> {
                val s = sqrt(1f + m00 - m11 - m22) * 2f
                Quat(
                    x = 0.25f * s,
                    y = (m01 + m10) / s,
                    z = (m02 + m20) / s,
                    w = (m21 - m12) / s,
                )
            }

            m11 > m22 -> {
                val s = sqrt(1f + m11 - m00 - m22) * 2f
                Quat(
                    x = (m01 + m10) / s,
                    y = 0.25f * s,
                    z = (m12 + m21) / s,
                    w = (m02 - m20) / s,
                )
            }

            else -> {
                val s = sqrt(1f + m22 - m00 - m11) * 2f
                Quat(
                    x = (m02 + m20) / s,
                    y = (m12 + m21) / s,
                    z = 0.25f * s,
                    w = (m10 - m01) / s,
                )
            }
        }
        val n = q.normalized()
        return if (n.w < 0f) Quat(-n.x, -n.y, -n.z, -n.w) else n
    }

    private fun safeDir(from: Vec3, to: Vec3): Vec3? {
        val delta = to - from
        val len = delta.length()
        if (!len.isFinite() || len < MIN_SEGMENT_LENGTH) return null
        return Vec3(delta.x / len, delta.y / len, delta.z / len)
    }

    private fun midpoint(a: Vec3?, b: Vec3?): Vec3? {
        if (a == null || b == null) return null
        return Vec3((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f, (a.z + b.z) * 0.5f)
    }

    private fun mirrorLandmarkType(type: BodyLandmarkType): BodyLandmarkType = when (type) {
        BodyLandmarkType.NOSE -> BodyLandmarkType.NOSE
        BodyLandmarkType.LEFT_EYE -> BodyLandmarkType.RIGHT_EYE
        BodyLandmarkType.RIGHT_EYE -> BodyLandmarkType.LEFT_EYE
        BodyLandmarkType.LEFT_EAR -> BodyLandmarkType.RIGHT_EAR
        BodyLandmarkType.RIGHT_EAR -> BodyLandmarkType.LEFT_EAR
        BodyLandmarkType.LEFT_SHOULDER -> BodyLandmarkType.RIGHT_SHOULDER
        BodyLandmarkType.RIGHT_SHOULDER -> BodyLandmarkType.LEFT_SHOULDER
        BodyLandmarkType.LEFT_ELBOW -> BodyLandmarkType.RIGHT_ELBOW
        BodyLandmarkType.RIGHT_ELBOW -> BodyLandmarkType.LEFT_ELBOW
        BodyLandmarkType.LEFT_WRIST -> BodyLandmarkType.RIGHT_WRIST
        BodyLandmarkType.RIGHT_WRIST -> BodyLandmarkType.LEFT_WRIST
        BodyLandmarkType.LEFT_PINKY -> BodyLandmarkType.RIGHT_PINKY
        BodyLandmarkType.RIGHT_PINKY -> BodyLandmarkType.LEFT_PINKY
        BodyLandmarkType.LEFT_INDEX -> BodyLandmarkType.RIGHT_INDEX
        BodyLandmarkType.RIGHT_INDEX -> BodyLandmarkType.LEFT_INDEX
        BodyLandmarkType.LEFT_THUMB -> BodyLandmarkType.RIGHT_THUMB
        BodyLandmarkType.RIGHT_THUMB -> BodyLandmarkType.LEFT_THUMB
        BodyLandmarkType.LEFT_HIP -> BodyLandmarkType.RIGHT_HIP
        BodyLandmarkType.RIGHT_HIP -> BodyLandmarkType.LEFT_HIP
        BodyLandmarkType.LEFT_KNEE -> BodyLandmarkType.RIGHT_KNEE
        BodyLandmarkType.RIGHT_KNEE -> BodyLandmarkType.LEFT_KNEE
        BodyLandmarkType.LEFT_ANKLE -> BodyLandmarkType.RIGHT_ANKLE
        BodyLandmarkType.RIGHT_ANKLE -> BodyLandmarkType.LEFT_ANKLE
        BodyLandmarkType.LEFT_HEEL -> BodyLandmarkType.RIGHT_HEEL
        BodyLandmarkType.RIGHT_HEEL -> BodyLandmarkType.LEFT_HEEL
        BodyLandmarkType.LEFT_FOOT_INDEX -> BodyLandmarkType.RIGHT_FOOT_INDEX
        BodyLandmarkType.RIGHT_FOOT_INDEX -> BodyLandmarkType.LEFT_FOOT_INDEX
    }
}
