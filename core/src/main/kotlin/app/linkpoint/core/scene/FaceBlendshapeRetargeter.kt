package app.linkpoint.core.scene

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

/** 3D head orientation in degrees extracted from MediaPipe's facial transformation matrix. */
data class FaceHeadEulerDeg(
    val pitchDeg: Float = 0f,
    val yawDeg: Float = 0f,
    val rollDeg: Float = 0f,
) {
    val isZero: Boolean
        get() = kotlin.math.abs(pitchDeg) < 0.1f &&
            kotlin.math.abs(yawDeg) < 0.1f &&
            kotlin.math.abs(rollDeg) < 0.1f

    companion object {
        val ZERO = FaceHeadEulerDeg()
    }
}

/**
 * Pure-Kotlin snapshot of a single on-device MediaPipe Face Landmarker inference frame:
 * 52 ARKit-compatible blendshape weights in `[0f, 1f]` plus optional 3D head orientation.
 */
data class FaceCaptureFrame(
    val blendshapes: Map<String, Float>,
    val headEulerDeg: FaceHeadEulerDeg = FaceHeadEulerDeg.ZERO,
)

/** Configuration for [FaceBlendshapeRetargeter.retarget]. */
data class FaceRetargetOptions(
    val mirrorCamera: Boolean = true,
    val smoothingAlpha: Float = DEFAULT_SMOOTHING_ALPHA,
    val includeHeadRotation: Boolean = true,
) {
    init {
        require(smoothingAlpha.isFinite() && smoothingAlpha > 0f && smoothingAlpha <= 1f) {
            "smoothingAlpha must be in (0, 1] (was $smoothingAlpha)"
        }
    }

    companion object {
        /** Responsive EMA smoothing factor for live camera frames (1f = no lag for single photos). */
        const val DEFAULT_SMOOTHING_ALPHA = 1f
        const val LIVE_STREAM_SMOOTHING_ALPHA = 0.4f
    }
}

/** Outcome of retargeting 52 blendshapes and head Euler angles onto Bento `mFace*` and `mHead` joints. */
data class FaceRetargetResult(
    val rotations: Map<String, BoneRotationDeg>,
    val positions: Map<String, BonePositionOffset>,
    val updatedBones: Set<String>,
    val activeBlendshapeCount: Int,
)

/**
 * Pure-Kotlin MediaPipe 52-blendshape to Second Life Bento facial rig retargeter.
 *
 * Maps ARKit/MediaPipe Face Landmarker blendshapes and 3D head Euler angles onto `mHead` and
 * Bento `mFace*` joint rotations (degrees) and millimeter position offsets (meters) in Second Life
 * avatar local space (`+X` forward, `+Y` left, `+Z` up).
 *
 * All rotations and position offsets are clamped to conservative Bento bounds so third-party
 * mesh heads (Lelutka, Genus, Catwa) do not distort or clip. Non-facial body joints already
 * present in `currentRotations` and `currentPositions` are preserved untouched.
 */
object FaceBlendshapeRetargeter {

    /** Conservative Bento facial joint rotation limit (degrees) to avoid mesh-head clipping. */
    const val MAX_FACE_JOINT_ROT_DEG = 24f

    /** Conservative jaw pitch range (degrees). */
    const val MIN_JAW_PITCH_DEG = -6f
    const val MAX_JAW_PITCH_DEG = 26f
    const val MAX_JAW_YAW_ROLL_DEG = 12f

    /** Conservative head rotation limits (degrees). */
    const val MAX_HEAD_PITCH_DEG = 35f
    const val MAX_HEAD_YAW_DEG = 50f
    const val MAX_HEAD_ROLL_DEG = 30f

    /** Conservative Bento facial position offset limit (±12 mm) safe across third-party mesh heads. */
    const val MAX_FACE_OFFSET_METERS = 0.012f

    private const val ACTIVE_BLENDSHAPE_THRESHOLD = 0.02f

    /** Canonical Bento facial joints driven by this retargeter. */
    val FACIAL_BONES: Set<String> = setOf(
        "mFaceJaw",
        "mFaceChin",
        "mFaceLipCornerLeft",
        "mFaceLipCornerRight",
        "mFaceLipUpperCenter",
        "mFaceLipUpperLeft",
        "mFaceLipUpperRight",
        "mFaceLipLowerCenter",
        "mFaceLipLowerLeft",
        "mFaceLipLowerRight",
        "mFaceEyeLidUpperLeft",
        "mFaceEyeLidUpperRight",
        "mFaceEyeLidLowerLeft",
        "mFaceEyeLidLowerRight",
        "mFaceEyeAltLeft",
        "mFaceEyeAltRight",
        "mFaceEyebrowInnerLeft",
        "mFaceEyebrowInnerRight",
        "mFaceEyebrowCenterLeft",
        "mFaceEyebrowCenterRight",
        "mFaceEyebrowOuterLeft",
        "mFaceEyebrowOuterRight",
        "mFaceForeheadCenter",
        "mFaceForeheadLeft",
        "mFaceForeheadRight",
        "mFaceCheekUpperLeft",
        "mFaceCheekUpperRight",
        "mFaceCheekLowerLeft",
        "mFaceCheekLowerRight",
        "mFaceNoseLeft",
        "mFaceNoseRight",
    )

    private val LEFT_RIGHT_BLENDSHAPE_PAIRS: Map<String, String> = buildMap {
        val prefixes = listOf(
            "browDown",
            "browOuterUp",
            "cheekSquint",
            "eyeBlink",
            "eyeLookDown",
            "eyeLookIn",
            "eyeLookOut",
            "eyeLookUp",
            "eyeSquint",
            "eyeWide",
            "jaw",
            "mouth",
            "mouthDimple",
            "mouthFrown",
            "mouthLowerDown",
            "mouthPress",
            "mouthSmile",
            "mouthStretch",
            "mouthUpperUp",
            "noseSneer",
        )
        for (prefix in prefixes) {
            val left = "${prefix}Left"
            val right = "${prefix}Right"
            put(left, right)
            put(right, left)
        }
    }

    /**
     * Extract 3D head Euler angles (degrees) from MediaPipe's 4x4 column-major facial
     * transformation matrix (`FaceLandmarkerResult.facialTransformationMatrixes()`).
     *
     * MediaPipe camera space is right-handed (+X right, +Y up, +Z toward camera).
     * Second Life `mHead` Euler convention matches [BoneRotationDeg]:
     * - `pitchDeg`: +nod down, -tilt up
     * - `yawDeg`: +turn left, -turn right
     * - `rollDeg`: +tilt right ear down, -tilt left ear down
     */
    fun extractHeadEulerDeg(matrix4x4: FloatArray): FaceHeadEulerDeg {
        if (matrix4x4.size < 16) return FaceHeadEulerDeg.ZERO
        for (i in 0 until 16) {
            if (!matrix4x4[i].isFinite()) return FaceHeadEulerDeg.ZERO
        }
        // Column-major 4x4 matrix: element (row r, col c) is matrix4x4[c * 4 + r]
        val r00 = matrix4x4[0]
        val r10 = matrix4x4[1]
        val r20 = matrix4x4[2]
        val r21 = matrix4x4[6]
        val r22 = matrix4x4[10]

        val radToDeg = (180.0 / PI).toFloat()
        // Camera-space XYZ rotation extraction
        val sy = sqrt(r00 * r00 + r10 * r10)
        val pitchRad: Float
        val yawRad: Float
        val rollRad: Float
        if (sy > 1e-5f) {
            pitchRad = atan2(r21, r22)
            yawRad = asin((-r20).coerceIn(-1f, 1f))
            rollRad = atan2(r10, r00)
        } else {
            pitchRad = atan2(-matrix4x4[9], matrix4x4[5])
            yawRad = asin((-r20).coerceIn(-1f, 1f))
            rollRad = 0f
        }
        return FaceHeadEulerDeg(
            pitchDeg = (-pitchRad * radToDeg).coerceIn(-MAX_HEAD_PITCH_DEG, MAX_HEAD_PITCH_DEG),
            yawDeg = (yawRad * radToDeg).coerceIn(-MAX_HEAD_YAW_DEG, MAX_HEAD_YAW_DEG),
            rollDeg = (-rollRad * radToDeg).coerceIn(-MAX_HEAD_ROLL_DEG, MAX_HEAD_ROLL_DEG),
        )
    }

    /**
     * Retarget [frame] onto Bento `mFace*` and `mHead` joints, merging onto [currentRotations]
     * and [currentPositions] without overwriting non-facial body joints.
     */
    fun retarget(
        frame: FaceCaptureFrame,
        currentRotations: Map<String, BoneRotationDeg> = emptyMap(),
        currentPositions: Map<String, BonePositionOffset> = emptyMap(),
        options: FaceRetargetOptions = FaceRetargetOptions(),
    ): FaceRetargetResult {
        val weights = normalizeWeights(frame.blendshapes, options.mirrorCamera)
        val activeCount = weights.count { (k, v) -> k != "_neutral" && v >= ACTIVE_BLENDSHAPE_THRESHOLD }

        fun w(name: String): Float = weights[name] ?: 0f

        val targetRot = HashMap<String, BoneRotationDeg>(24)
        val targetPos = HashMap<String, BonePositionOffset>(28)

        fun addRot(bone: String, pitch: Float, yaw: Float, roll: Float, maxDeg: Float = MAX_FACE_JOINT_ROT_DEG) {
            val clamped = BoneRotationDeg(
                pitchDeg = pitch.coerceIn(-maxDeg, maxDeg),
                yawDeg = yaw.coerceIn(-maxDeg, maxDeg),
                rollDeg = roll.coerceIn(-maxDeg, maxDeg),
            )
            if (!clamped.isZero) targetRot[bone] = clamped
        }

        fun addPos(bone: String, x: Float, y: Float, z: Float) {
            val clamped = BonePositionOffset(x, y, z).clamped(MAX_FACE_OFFSET_METERS)
            if (!clamped.isZero) targetPos[bone] = clamped
        }

        // 1. Head orientation (mHead)
        if (options.includeHeadRotation) {
            val h = frame.headEulerDeg
            val yaw = if (options.mirrorCamera) -h.yawDeg else h.yawDeg
            val roll = if (options.mirrorCamera) -h.rollDeg else h.rollDeg
            val headRot = BoneRotationDeg(
                pitchDeg = (if (h.pitchDeg.isFinite()) h.pitchDeg else 0f).coerceIn(-MAX_HEAD_PITCH_DEG, MAX_HEAD_PITCH_DEG),
                yawDeg = (if (yaw.isFinite()) yaw else 0f).coerceIn(-MAX_HEAD_YAW_DEG, MAX_HEAD_YAW_DEG),
                rollDeg = (if (roll.isFinite()) roll else 0f).coerceIn(-MAX_HEAD_ROLL_DEG, MAX_HEAD_ROLL_DEG),
            )
            if (!headRot.isZero) {
                targetRot["mHead"] = headRot
            }
        }

        // 2. Jaw & Chin
        val jawOpen = (w("jawOpen") - w("mouthClose") * 0.45f).coerceIn(0f, 1f)
        val jawLeft = w("jawLeft")
        val jawRight = w("jawRight")
        val jawForward = w("jawForward")
        val jawPitch = (jawOpen * 22f).coerceIn(MIN_JAW_PITCH_DEG, MAX_JAW_PITCH_DEG)
        val jawYaw = ((jawLeft - jawRight) * 10f).coerceIn(-MAX_JAW_YAW_ROLL_DEG, MAX_JAW_YAW_ROLL_DEG)
        if (kotlin.math.abs(jawPitch) >= 0.1f || kotlin.math.abs(jawYaw) >= 0.1f) {
            targetRot["mFaceJaw"] = BoneRotationDeg(pitchDeg = jawPitch, yawDeg = jawYaw, rollDeg = 0f)
        }
        addPos(
            "mFaceJaw",
            x = jawForward * 0.005f,
            y = (jawLeft - jawRight) * 0.004f,
            z = -jawOpen * 0.002f,
        )
        addPos(
            "mFaceChin",
            x = jawForward * 0.003f,
            y = (jawLeft - jawRight) * 0.003f,
            z = -jawOpen * 0.003f,
        )

        // 3. Lip Corners (Left & Right)
        val mouthPucker = w("mouthPucker")
        val mouthFunnel = w("mouthFunnel")
        val mouthShiftY = (w("mouthLeft") - w("mouthRight")) * 0.004f

        for (isLeft in listOf(true, false)) {
            val side = if (isLeft) "Left" else "Right"
            val sign = if (isLeft) 1f else -1f
            val smile = w("mouthSmile$side")
            val frown = w("mouthFrown$side")
            val dimple = w("mouthDimple$side")
            val stretch = w("mouthStretch$side")
            val press = w("mouthPress$side")

            addRot(
                bone = "mFaceLipCorner$side",
                pitch = (frown - smile) * 8f,
                yaw = sign * (-smile * 9f + frown * 5f - stretch * 4f + mouthPucker * 7f),
                roll = sign * (smile * 11f - frown * 10f),
            )
            addPos(
                bone = "mFaceLipCorner$side",
                x = -smile * 0.004f - dimple * 0.003f + mouthPucker * 0.006f + mouthFunnel * 0.004f,
                y = sign * (smile * 0.006f + stretch * 0.005f + dimple * 0.003f - mouthPucker * 0.006f - mouthFunnel * 0.003f) + mouthShiftY,
                z = smile * 0.007f - frown * 0.006f - press * 0.002f,
            )
        }

        // 4. Upper & Lower Lips
        val upperUpL = w("mouthUpperUpLeft")
        val upperUpR = w("mouthUpperUpRight")
        val upperUpAvg = 0.5f * (upperUpL + upperUpR)
        val lowerDownL = w("mouthLowerDownLeft")
        val lowerDownR = w("mouthLowerDownRight")
        val lowerDownAvg = 0.5f * (lowerDownL + lowerDownR)
        val rollUpper = w("mouthRollUpper")
        val rollLower = w("mouthRollLower")
        val shrugUpper = w("mouthShrugUpper")
        val shrugLower = w("mouthShrugLower")

        addRot(
            bone = "mFaceLipUpperCenter",
            pitch = -upperUpAvg * 10f + rollUpper * 12f - mouthFunnel * 8f,
            yaw = 0f,
            roll = 0f,
        )
        addPos(
            bone = "mFaceLipUpperCenter",
            x = mouthPucker * 0.007f + mouthFunnel * 0.006f - rollUpper * 0.004f + upperUpAvg * 0.002f,
            y = mouthShiftY,
            z = upperUpAvg * 0.005f + shrugUpper * 0.004f - rollUpper * 0.002f,
        )
        addPos(
            bone = "mFaceLipUpperLeft",
            x = mouthPucker * 0.005f + mouthFunnel * 0.004f - rollUpper * 0.003f,
            y = -mouthPucker * 0.003f + mouthShiftY,
            z = upperUpL * 0.005f + shrugUpper * 0.003f,
        )
        addPos(
            bone = "mFaceLipUpperRight",
            x = mouthPucker * 0.005f + mouthFunnel * 0.004f - rollUpper * 0.003f,
            y = mouthPucker * 0.003f + mouthShiftY,
            z = upperUpR * 0.005f + shrugUpper * 0.003f,
        )

        addRot(
            bone = "mFaceLipLowerCenter",
            pitch = lowerDownAvg * 10f - rollLower * 12f + mouthFunnel * 8f,
            yaw = 0f,
            roll = 0f,
        )
        addPos(
            bone = "mFaceLipLowerCenter",
            x = mouthPucker * 0.007f + mouthFunnel * 0.006f - rollLower * 0.004f + lowerDownAvg * 0.002f,
            y = mouthShiftY,
            z = -lowerDownAvg * 0.005f + shrugLower * 0.004f + rollLower * 0.002f,
        )
        addPos(
            bone = "mFaceLipLowerLeft",
            x = mouthPucker * 0.005f + mouthFunnel * 0.004f - rollLower * 0.003f,
            y = -mouthPucker * 0.003f + mouthShiftY,
            z = -lowerDownL * 0.005f + shrugLower * 0.003f,
        )
        addPos(
            bone = "mFaceLipLowerRight",
            x = mouthPucker * 0.005f + mouthFunnel * 0.004f - rollLower * 0.003f,
            y = mouthPucker * 0.003f + mouthShiftY,
            z = -lowerDownR * 0.005f + shrugLower * 0.003f,
        )

        // 5. Eyelids & Eye Gaze
        for (isLeft in listOf(true, false)) {
            val side = if (isLeft) "Left" else "Right"
            val sign = if (isLeft) 1f else -1f
            val blink = w("eyeBlink$side")
            val squint = w("eyeSquint$side")
            val wide = w("eyeWide$side")
            val lookUp = w("eyeLookUp$side")
            val lookDown = w("eyeLookDown$side")
            val lookIn = w("eyeLookIn$side")
            val lookOut = w("eyeLookOut$side")

            addRot(
                bone = "mFaceEyeLidUpper$side",
                pitch = blink * 22f + squint * 7f - wide * 12f,
                yaw = 0f,
                roll = 0f,
            )
            addPos(
                bone = "mFaceEyeLidUpper$side",
                x = 0f,
                y = 0f,
                z = -blink * 0.006f - squint * 0.002f + wide * 0.004f,
            )
            addRot(
                bone = "mFaceEyeLidLower$side",
                pitch = -squint * 8f - blink * 4f + wide * 4f,
                yaw = 0f,
                roll = 0f,
            )
            addPos(
                bone = "mFaceEyeLidLower$side",
                x = 0f,
                y = 0f,
                z = squint * 0.004f + blink * 0.002f - wide * 0.002f,
            )
            // Eye gaze on mFaceEyeAltLeft / mFaceEyeAltRight
            val gazePitch = (lookDown - lookUp) * 14f
            val gazeYaw = sign * (lookOut - lookIn) * 16f
            addRot(
                bone = "mFaceEyeAlt$side",
                pitch = gazePitch,
                yaw = gazeYaw,
                roll = 0f,
            )
        }

        // 6. Eyebrows & Forehead
        val browInnerUp = w("browInnerUp")
        val browDownL = w("browDownLeft")
        val browDownR = w("browDownRight")
        val browOuterUpL = w("browOuterUpLeft")
        val browOuterUpR = w("browOuterUpRight")

        for (isLeft in listOf(true, false)) {
            val side = if (isLeft) "Left" else "Right"
            val sign = if (isLeft) 1f else -1f
            val down = if (isLeft) browDownL else browDownR
            val outerUp = if (isLeft) browOuterUpL else browOuterUpR

            addRot(
                bone = "mFaceEyebrowInner$side",
                pitch = down * 8f - browInnerUp * 8f,
                yaw = 0f,
                roll = sign * (browInnerUp * 10f - down * 10f),
            )
            addPos(
                bone = "mFaceEyebrowInner$side",
                x = 0f,
                y = -sign * down * 0.003f,
                z = browInnerUp * 0.007f - down * 0.005f,
            )
            addRot(
                bone = "mFaceEyebrowCenter$side",
                pitch = down * 7f - (browInnerUp * 0.5f + outerUp * 0.5f) * 9f,
                yaw = 0f,
                roll = sign * (outerUp * 6f - down * 6f),
            )
            addPos(
                bone = "mFaceEyebrowCenter$side",
                x = 0f,
                y = 0f,
                z = (browInnerUp * 0.55f + outerUp * 0.65f) * 0.007f - down * 0.005f,
            )
            addRot(
                bone = "mFaceEyebrowOuter$side",
                pitch = down * 5f - outerUp * 8f,
                yaw = 0f,
                roll = sign * (outerUp * 8f - down * 5f),
            )
            addPos(
                bone = "mFaceEyebrowOuter$side",
                x = 0f,
                y = 0f,
                z = outerUp * 0.007f - down * 0.004f,
            )
            addPos(
                bone = "mFaceForehead$side",
                x = 0f,
                y = 0f,
                z = (browInnerUp * 0.4f + outerUp * 0.5f) * 0.004f - down * 0.003f,
            )
        }
        val avgBrowDown = 0.5f * (browDownL + browDownR)
        addPos(
            bone = "mFaceForeheadCenter",
            x = 0f,
            y = 0f,
            z = browInnerUp * 0.005f - avgBrowDown * 0.004f,
        )

        // 7. Cheeks & Nose
        val cheekPuff = w("cheekPuff")
        for (isLeft in listOf(true, false)) {
            val side = if (isLeft) "Left" else "Right"
            val sign = if (isLeft) 1f else -1f
            val cheekSquint = w("cheekSquint$side")
            val noseSneer = w("noseSneer$side")
            val smile = w("mouthSmile$side")

            addRot(
                bone = "mFaceCheekUpper$side",
                pitch = -(cheekSquint + smile * 0.4f) * 5f,
                yaw = 0f,
                roll = sign * (cheekSquint * 5f + smile * 3f),
            )
            addPos(
                bone = "mFaceCheekUpper$side",
                x = cheekPuff * 0.004f + cheekSquint * 0.003f,
                y = sign * (cheekPuff * 0.005f + cheekSquint * 0.003f),
                z = cheekSquint * 0.005f + smile * 0.003f + noseSneer * 0.002f,
            )
            addPos(
                bone = "mFaceCheekLower$side",
                x = cheekPuff * 0.006f,
                y = sign * cheekPuff * 0.007f,
                z = cheekSquint * 0.002f,
            )
            addPos(
                bone = "mFaceNose$side",
                x = 0f,
                y = sign * noseSneer * 0.002f,
                z = noseSneer * 0.005f,
            )
        }

        // Merge facial updates onto existing body pose with optional temporal EMA smoothing.
        val alpha = options.smoothingAlpha
        val mergedRot = HashMap(currentRotations)
        val mergedPos = HashMap(currentPositions)
        val updated = LinkedHashSet<String>()

        val managedBones = if (options.includeHeadRotation) FACIAL_BONES + "mHead" else FACIAL_BONES
        for (bone in managedBones) {
            val rawRot = targetRot[bone] ?: BoneRotationDeg.ZERO
            val prevRot = currentRotations[bone] ?: BoneRotationDeg.ZERO
            val nextRot = if (alpha >= 0.999f) {
                rawRot
            } else {
                BoneRotationDeg(
                    pitchDeg = lerp(prevRot.pitchDeg, rawRot.pitchDeg, alpha),
                    yawDeg = lerp(prevRot.yawDeg, rawRot.yawDeg, alpha),
                    rollDeg = lerp(prevRot.rollDeg, rawRot.rollDeg, alpha),
                )
            }
            if (nextRot.isZero) {
                if (mergedRot.remove(bone) != null) updated.add(bone)
            } else {
                mergedRot[bone] = nextRot
                updated.add(bone)
            }

            if (bone != "mHead") {
                val rawPos = targetPos[bone] ?: BonePositionOffset.ZERO
                val prevPos = currentPositions[bone] ?: BonePositionOffset.ZERO
                val nextPos = if (alpha >= 0.999f) {
                    rawPos
                } else {
                    BonePositionOffset(
                        x = lerp(prevPos.x, rawPos.x, alpha),
                        y = lerp(prevPos.y, rawPos.y, alpha),
                        z = lerp(prevPos.z, rawPos.z, alpha),
                    ).clamped(MAX_FACE_OFFSET_METERS)
                }
                if (nextPos.isZero) {
                    if (mergedPos.remove(bone) != null) updated.add(bone)
                } else {
                    mergedPos[bone] = nextPos
                    updated.add(bone)
                }
            }
        }

        return FaceRetargetResult(
            rotations = mergedRot,
            positions = mergedPos,
            updatedBones = updated,
            activeBlendshapeCount = activeCount,
        )
    }

    private fun normalizeWeights(
        raw: Map<String, Float>,
        mirrorCamera: Boolean,
    ): Map<String, Float> {
        if (raw.isEmpty()) return emptyMap()
        val out = HashMap<String, Float>(raw.size)
        for ((name, score) in raw) {
            if (!score.isFinite()) continue
            val clamped = score.coerceIn(0f, 1f)
            val mappedName = if (mirrorCamera) LEFT_RIGHT_BLENDSHAPE_PAIRS[name] ?: name else name
            out[mappedName] = clamped
        }
        return out
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
