package app.linkpoint.core.scene

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Articulated, anatomically proportioned humanoid system avatar body mesh aligned to
 * [AvatarRig]'s exact bind-pose skeleton and partitioned into Second Life's four classic
 * baked-texture regions (`HEAD`, `UPPER`, `LOWER`, `EYES`).
 *
 * Every vertex carries normalized 4-slot joint weights into [SKIN] (blending base skeleton
 * bones, fitted-mesh collision volumes, and regional Bento `mFace*` facial bones), so the
 * classic system body deforms through the exact same [MeshSkinner] pipeline as rigged mesh
 * attachments and responds to body-girth and facial shape sliders.
 */
object AvatarBodyMesh {
    const val FACE_HEAD = 0
    const val FACE_UPPER = 1
    const val FACE_LOWER = 2
    const val FACE_EYES = 3

    /** Maps each face index of [FACES] to its Second Life baked texture slot. */
    val FACE_TO_BAKED_SLOT: IntArray = intArrayOf(
        AvatarTextureSlots.HEAD_BAKED,
        AvatarTextureSlots.UPPER_BAKED,
        AvatarTextureSlots.LOWER_BAKED,
        AvatarTextureSlots.EYES_BAKED,
    )

    private val SKIN_JOINT_NAMES: List<String> = AvatarRig.JOINTS.map { it.name }

    /** Bind-pose skin matching [AvatarRig.REST_POSITIONS]: identity bindShape + inverse-bind translations. */
    val SKIN: LlMesh.MeshSkin by lazy {
        val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        val invBind = AvatarRig.REST_POSITIONS.map { p ->
            floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, -p.x, -p.y, -p.z, 1f)
        }
        LlMesh.MeshSkin(SKIN_JOINT_NAMES, identity, invBind, null, null)
    }

    /** The four bind-pose system avatar faces (`HEAD`, `UPPER`, `LOWER`, `EYES`). */
    val FACES: List<MeshFace> by lazy {
        listOf(
            buildHeadFace(),
            buildUpperFace(),
            buildLowerFace(),
            buildEyesFace(),
        )
    }

    /** Precomputed compact per-joint bind-space bounding boxes for [FACES] and [SKIN]. */
    val JOINT_BOUNDS: MeshSkinner.JointBounds by lazy(LazyThreadSafetyMode.PUBLICATION) {
        MeshSkinner.computeJointBounds(FACES, SKIN.jointNames.size)
            ?: MeshSkinner.JointBounds(IntArray(0), FloatArray(0), floatArrayOf(-0.35f, -0.35f, -1.0f, 0.35f, 0.35f, 1.0f))
    }

    /** Skin the four system avatar body faces for [pose]. */
    fun skinFor(pose: AvatarPose): List<MeshFace> {
        val pal = MeshSkinner.palette(SKIN, pose)
        return FACES.map { MeshSkinner.skinFace(it, SKIN, pose, pal) }
    }

    // ---- mesh builder helper ------------------------------------------------------------------

    private fun jIdx(name: String): Int = AvatarRig.JOINT_INDEX.getValue(name)

    private data class SkinWeights(
        val j0: Int,
        val w0: Float,
        val j1: Int = 0,
        val w1: Float = 0f,
        val j2: Int = 0,
        val w2: Float = 0f,
        val j3: Int = 0,
        val w3: Float = 0f,
    )

    private class Builder(private val faceIndex: Int) {
        private val pos = ArrayList<Float>()
        private val uvs = ArrayList<Float>()
        private val idx = ArrayList<Int>()
        private val joints = ArrayList<Int>()
        private val weights = ArrayList<Float>()

        fun vertex(
            x: Float,
            y: Float,
            z: Float,
            u: Float,
            v: Float,
            j0: Int,
            w0: Float,
            j1: Int = 0,
            w1: Float = 0f,
            j2: Int = 0,
            w2: Float = 0f,
            j3: Int = 0,
            w3: Float = 0f,
        ): Int {
            val id = pos.size / 3
            pos += x
            pos += y
            pos += z
            uvs += u.coerceIn(0f, 1f)
            uvs += v.coerceIn(0f, 1f)
            val cw0 = w0.coerceAtLeast(0f)
            val cw1 = w1.coerceAtLeast(0f)
            val cw2 = w2.coerceAtLeast(0f)
            val cw3 = w3.coerceAtLeast(0f)
            val sum = (cw0 + cw1 + cw2 + cw3).coerceAtLeast(1e-6f)
            joints += j0
            joints += j1
            joints += j2
            joints += j3
            weights += cw0 / sum
            weights += cw1 / sum
            weights += cw2 / sum
            weights += cw3 / sum
            return id
        }

        fun vertex(x: Float, y: Float, z: Float, u: Float, v: Float, sw: SkinWeights): Int = vertex(x, y, z, u, v, sw.j0, sw.w0, sw.j1, sw.w1, sw.j2, sw.w2, sw.j3, sw.w3)

        fun tri(a: Int, b: Int, c: Int) {
            idx += a
            idx += b
            idx += c
        }

        fun quad(a: Int, b: Int, c: Int, d: Int) {
            tri(a, b, c)
            tri(a, c, d)
        }

        fun build(): MeshFace {
            val pArr = pos.toFloatArray()
            val iArr = idx.toIntArray()
            val nArr = computeSmoothNormals(pArr, iArr, eps = 1e-8f)
            return MeshFace(
                faceIndex = faceIndex,
                positions = pArr,
                normals = nArr,
                uvs = uvs.toFloatArray(),
                indices = iArr,
                skinJoints = joints.toIntArray(),
                skinWeights = weights.toFloatArray(),
            )
        }
    }

    private data class Ring(
        val cx: Float,
        val cy: Float,
        val cz: Float,
        val rx: Float,
        val ry: Float,
        val v: Float,
        val j0: Int,
        val w0: Float,
        val j1: Int = 0,
        val w1: Float = 0f,
        val j2: Int = 0,
        val w2: Float = 0f,
        val j3: Int = 0,
        val w3: Float = 0f,
    ) {
        fun defaultWeights(): SkinWeights = SkinWeights(j0, w0, j1, w1, j2, w2, j3, w3)
    }

    /**
     * Loft a closed vertical tube along +Z from bottom ring to top ring.
     * Angle theta = 0 faces +X (front); CCW around +Z produces outward-facing triangles.
     */
    private fun loftZ(
        b: Builder,
        rings: List<Ring>,
        segs: Int,
        capBottom: Boolean,
        capTop: Boolean,
        uvMap: (theta: Float, v: Float) -> Pair<Float, Float>,
        radialDeform: ((ringIdx: Int, theta: Float, rx: Float, ry: Float) -> Pair<Float, Float>)? = null,
        weightOverride: ((ringIdx: Int, theta: Float, ring: Ring) -> SkinWeights)? = null,
    ) {
        val grid = Array(rings.size) { IntArray(segs + 1) }
        for ((rIdx, r) in rings.withIndex()) {
            for (s in 0..segs) {
                // Start seam at back (-X, theta = PI) so front face (+X, theta = 0) has continuous UVs.
                val frac = s.toFloat() / segs
                val theta = (-PI + frac * 2.0 * PI).toFloat()
                val (drx, dry) = radialDeform?.invoke(rIdx, theta, r.rx, r.ry) ?: (r.rx to r.ry)
                val x = r.cx + drx * cos(theta)
                val y = r.cy + dry * sin(theta)
                val (u, v) = uvMap(theta, r.v)
                val sw = weightOverride?.invoke(rIdx, theta, r) ?: r.defaultWeights()
                grid[rIdx][s] = b.vertex(x, y, r.cz, u, v, sw)
            }
        }
        for (r in 0 until rings.size - 1) {
            for (s in 0 until segs) {
                b.quad(grid[r][s], grid[r][s + 1], grid[r + 1][s + 1], grid[r + 1][s])
            }
        }
        if (capBottom) {
            val first = rings.first()
            val (cu, cv) = uvMap(0f, first.v)
            val center = b.vertex(first.cx, first.cy, first.cz, cu, cv, first.defaultWeights())
            for (s in 0 until segs) b.tri(center, grid[0][s + 1], grid[0][s])
        }
        if (capTop) {
            val last = rings.last()
            val (cu, cv) = uvMap(0f, last.v)
            val center = b.vertex(last.cx, last.cy, last.cz, cu, cv, last.defaultWeights())
            val top = rings.size - 1
            for (s in 0 until segs) b.tri(center, grid[top][s], grid[top][s + 1])
        }
    }

    /**
     * Loft a limb along the Y axis (left arm: dir = +1 along +Y; right arm: dir = -1 along -Y).
     */
    private fun loftY(
        b: Builder,
        rings: List<Ring>,
        segs: Int,
        dirY: Float,
        capStart: Boolean,
        capEnd: Boolean,
        uRange: Pair<Float, Float>,
    ) {
        val grid = Array(rings.size) { IntArray(segs + 1) }
        for ((rIdx, r) in rings.withIndex()) {
            for (s in 0..segs) {
                val frac = s.toFloat() / segs
                val theta = (frac * 2.0 * PI).toFloat()
                // Flip Z sign for +Y vs -Y so triangle winding is always outward-facing.
                val x = r.cx + r.rx * cos(theta)
                val z = r.cz + (if (dirY > 0f) -r.ry else r.ry) * sin(theta)
                val u = uRange.first + frac * (uRange.second - uRange.first)
                grid[rIdx][s] = b.vertex(x, r.cy, z, u, r.v, r.defaultWeights())
            }
        }
        for (r in 0 until rings.size - 1) {
            for (s in 0 until segs) {
                b.quad(grid[r][s], grid[r][s + 1], grid[r + 1][s + 1], grid[r + 1][s])
            }
        }
        if (capStart) {
            val first = rings.first()
            val c = b.vertex(first.cx, first.cy, first.cz, (uRange.first + uRange.second) * 0.5f, first.v, first.defaultWeights())
            for (s in 0 until segs) b.tri(c, grid[0][s + 1], grid[0][s])
        }
        if (capEnd) {
            val last = rings.last()
            val c = b.vertex(last.cx, last.cy, last.cz, (uRange.first + uRange.second) * 0.5f, last.v, last.defaultWeights())
            val end = rings.size - 1
            for (s in 0 until segs) b.tri(c, grid[end][s], grid[end][s + 1])
        }
    }

    // ---- Face 0: Head & Neck (TEX_HEAD_BAKED) -------------------------------------------------

    private fun buildHeadFace(): MeshFace {
        val b = Builder(FACE_HEAD)
        val neck = jIdx("mNeck")
        val head = jIdx("mHead")
        val skull = jIdx("mSkull")
        val neckVol = jIdx("NECK")
        val headVol = jIdx("HEAD")
        val faceJaw = jIdx("mFaceJaw")
        val faceChin = jIdx("mFaceChin")
        val faceNose = jIdx("mFaceNoseCenter")
        val faceCheekL = jIdx("mFaceCheekUpperLeft")
        val faceCheekR = jIdx("mFaceCheekUpperRight")
        val faceLip = jIdx("mFaceLipUpperCenter")
        val faceForehead = jIdx("mFaceForeheadCenter")

        val rings = listOf(
            // Neck base (overlaps collar cleanly) -> neck -> jaw -> chin -> mouth -> nose -> brow -> cranium -> crown
            Ring(-0.008f, 0f, 0.510f, 0.058f, 0.056f, 0.08f, neck, 0.45f, neckVol, 0.45f, head, 0.10f),
            Ring(-0.006f, 0f, 0.555f, 0.052f, 0.050f, 0.17f, neck, 0.35f, neckVol, 0.40f, head, 0.25f),
            Ring(0.000f, 0f, 0.592f, 0.056f, 0.054f, 0.25f, head, 0.45f, neckVol, 0.25f, neck, 0.15f, headVol, 0.15f),
            Ring(0.022f, 0f, 0.618f, 0.072f, 0.064f, 0.34f, head, 0.55f, headVol, 0.35f, neck, 0.10f),
            Ring(0.026f, 0f, 0.652f, 0.088f, 0.074f, 0.46f, head, 0.55f, headVol, 0.40f, skull, 0.05f),
            Ring(0.022f, 0f, 0.688f, 0.095f, 0.080f, 0.58f, head, 0.45f, headVol, 0.30f, skull, 0.25f),
            Ring(0.016f, 0f, 0.725f, 0.098f, 0.082f, 0.70f, skull, 0.45f, headVol, 0.35f, head, 0.20f),
            Ring(0.008f, 0f, 0.764f, 0.092f, 0.078f, 0.81f, skull, 0.55f, headVol, 0.35f, head, 0.10f),
            Ring(0.002f, 0f, 0.794f, 0.068f, 0.060f, 0.91f, skull, 0.65f, headVol, 0.35f),
            Ring(0.000f, 0f, 0.812f, 0.026f, 0.024f, 0.98f, skull, 0.65f, headVol, 0.35f),
        )
        // SL Head UV template: front face (+X, theta = 0) centered at u = 0.5; sides wrap toward 0 and 1.
        loftZ(
            b,
            rings,
            segs = 20,
            capBottom = false,
            capTop = true,
            uvMap = { theta, v ->
                val u = 0.5f + (theta / (2.0 * PI).toFloat())
                u to v
            },
            radialDeform = { rIdx, theta, rx, ry ->
                // Subtle nose bridge/tip contour on the front (+X) at nose/brow rings.
                val front = cos(theta).coerceAtLeast(0f)
                val nose = if (rIdx == 4 || rIdx == 5) 0.012f * front * front * front else 0f
                (rx + nose) to ry
            },
            weightOverride = { rIdx, theta, ring ->
                val front = cos(theta)
                val sideY = sin(theta)
                val cheek = if (sideY >= 0f) faceCheekL else faceCheekR
                when (rIdx) {
                    2 -> if (front > 0.20f) {
                        SkinWeights(head, 0.35f, headVol, 0.20f, faceJaw, 0.30f, neckVol, 0.15f)
                    } else {
                        ring.defaultWeights()
                    }

                    3 -> if (front > 0.50f) {
                        SkinWeights(head, 0.30f, headVol, 0.20f, faceChin, 0.30f, faceJaw, 0.20f)
                    } else if (front > 0.10f) {
                        SkinWeights(head, 0.35f, headVol, 0.25f, faceJaw, 0.30f, neck, 0.10f)
                    } else {
                        ring.defaultWeights()
                    }

                    4 -> if (front > 0.60f) {
                        SkinWeights(head, 0.30f, headVol, 0.20f, faceLip, 0.35f, faceJaw, 0.15f)
                    } else if (front > 0.10f) {
                        SkinWeights(head, 0.35f, headVol, 0.25f, cheek, 0.25f, faceJaw, 0.15f)
                    } else {
                        ring.defaultWeights()
                    }

                    5 -> if (front > 0.65f) {
                        SkinWeights(head, 0.30f, headVol, 0.20f, faceNose, 0.40f, skull, 0.10f)
                    } else if (front > 0.10f) {
                        SkinWeights(head, 0.35f, headVol, 0.25f, cheek, 0.30f, skull, 0.10f)
                    } else {
                        ring.defaultWeights()
                    }

                    6 -> if (front > 0.25f) {
                        SkinWeights(skull, 0.30f, headVol, 0.20f, faceForehead, 0.35f, head, 0.15f)
                    } else {
                        ring.defaultWeights()
                    }

                    else -> ring.defaultWeights()
                }
            },
        )
        return b.build()
    }

    // ---- Face 1: Upper Body & Arms (TEX_UPPER_BAKED) ------------------------------------------

    private fun buildUpperFace(): MeshFace {
        val b = Builder(FACE_UPPER)
        val pelvis = jIdx("mPelvis")
        val torso = jIdx("mTorso")
        val chest = jIdx("mChest")
        val neck = jIdx("mNeck")
        val wristL = jIdx("mWristLeft")
        val wristR = jIdx("mWristRight")

        // Fitted-mesh collision volumes for upper body & arms (21 total active joints <= 24 for ES2 compaction).
        val bellyVol = jIdx("BELLY")
        val lowerBackVol = jIdx("LOWER_BACK")
        val leftHandleVol = jIdx("LEFT_HANDLE")
        val rightHandleVol = jIdx("RIGHT_HANDLE")
        val chestVol = jIdx("CHEST")
        val upperBackVol = jIdx("UPPER_BACK")
        val leftPecVol = jIdx("LEFT_PEC")
        val rightPecVol = jIdx("RIGHT_PEC")
        val neckVol = jIdx("NECK")
        val clavLVol = jIdx("L_CLAVICLE")
        val upperArmLVol = jIdx("L_UPPER_ARM")
        val lowerArmLVol = jIdx("L_LOWER_ARM")
        val clavRVol = jIdx("R_CLAVICLE")
        val upperArmRVol = jIdx("R_UPPER_ARM")
        val lowerArmRVol = jIdx("R_LOWER_ARM")

        val torsoRings = listOf(
            // Waist-pelvis join -> waist -> lower ribcage -> chest -> upper chest -> shoulders -> neck collar
            Ring(0.004f, 0f, 0.020f, 0.112f, 0.154f, 0.04f, pelvis, 0.35f, torso, 0.15f, bellyVol, 0.50f),
            Ring(0.006f, 0f, 0.095f, 0.104f, 0.136f, 0.14f, torso, 0.35f, bellyVol, 0.55f, pelvis, 0.10f),
            Ring(0.008f, 0f, 0.175f, 0.108f, 0.142f, 0.23f, torso, 0.30f, chest, 0.20f, bellyVol, 0.30f, chestVol, 0.20f),
            Ring(0.012f, 0f, 0.265f, 0.124f, 0.162f, 0.33f, chest, 0.40f, chestVol, 0.45f, torso, 0.15f),
            Ring(0.010f, 0f, 0.355f, 0.128f, 0.178f, 0.42f, chest, 0.40f, chestVol, 0.60f),
            Ring(-0.004f, 0f, 0.435f, 0.105f, 0.184f, 0.48f, chest, 0.40f, chestVol, 0.40f, neck, 0.20f),
            Ring(-0.010f, 0f, 0.492f, 0.076f, 0.112f, 0.52f, neck, 0.35f, neckVol, 0.35f, chest, 0.15f, chestVol, 0.15f),
            Ring(-0.010f, 0f, 0.532f, 0.058f, 0.058f, 0.55f, neck, 0.45f, neckVol, 0.45f, chest, 0.10f),
        )
        // SL Upper Body UV template: front torso occupies left half (u 0.04..0.48), back occupies right half (u 0.52..0.96).
        loftZ(
            b,
            torsoRings,
            segs = 20,
            capBottom = true,
            capTop = false,
            uvMap = { theta, v ->
                val isFront = abs(theta) <= (PI * 0.5).toFloat()
                val u = if (isFront) {
                    val t = (theta / (PI * 0.5).toFloat()) * 0.5f + 0.5f // 0..1 across front (viewer left -> right)
                    0.06f + t * 0.40f
                } else {
                    val backAng = if (theta > 0f) theta - (PI * 0.5).toFloat() else theta + (1.5 * PI).toFloat()
                    val t = (backAng / PI.toFloat()).coerceIn(0f, 1f)
                    0.54f + t * 0.40f
                }
                u to v
            },
            weightOverride = { rIdx, theta, ring ->
                val front = cos(theta)
                val sideY = sin(theta)
                val handle = if (sideY >= 0f) leftHandleVol else rightHandleVol
                val pec = if (sideY >= 0f) leftPecVol else rightPecVol
                val clav = if (sideY >= 0f) clavLVol else clavRVol
                when (rIdx) {
                    0 -> when {
                        front >= 0.25f -> SkinWeights(pelvis, 0.35f, torso, 0.15f, bellyVol, 0.50f)
                        front <= -0.25f -> SkinWeights(pelvis, 0.35f, torso, 0.15f, lowerBackVol, 0.50f)
                        else -> SkinWeights(pelvis, 0.35f, torso, 0.15f, handle, 0.50f)
                    }

                    1 -> when {
                        front >= 0.25f -> SkinWeights(torso, 0.35f, bellyVol, 0.55f, pelvis, 0.10f)
                        front <= -0.25f -> SkinWeights(torso, 0.35f, lowerBackVol, 0.55f, pelvis, 0.10f)
                        else -> SkinWeights(torso, 0.35f, handle, 0.55f, pelvis, 0.10f)
                    }

                    2 -> when {
                        front >= 0.25f -> SkinWeights(torso, 0.30f, chest, 0.20f, bellyVol, 0.30f, chestVol, 0.20f)
                        front <= -0.25f -> SkinWeights(torso, 0.30f, chest, 0.20f, lowerBackVol, 0.30f, upperBackVol, 0.20f)
                        else -> SkinWeights(torso, 0.30f, chest, 0.20f, handle, 0.30f, chestVol, 0.20f)
                    }

                    3 -> when {
                        front >= 0.25f -> SkinWeights(chest, 0.25f, chestVol, 0.25f, pec, 0.50f)
                        front <= -0.25f -> SkinWeights(chest, 0.35f, upperBackVol, 0.50f, torso, 0.15f)
                        else -> ring.defaultWeights()
                    }

                    4 -> when {
                        front >= 0.20f -> SkinWeights(chest, 0.20f, chestVol, 0.25f, pec, 0.55f)
                        front <= -0.25f -> SkinWeights(chest, 0.35f, upperBackVol, 0.65f)
                        else -> ring.defaultWeights()
                    }

                    5 -> when {
                        front <= -0.25f -> SkinWeights(chest, 0.35f, upperBackVol, 0.45f, neck, 0.20f)
                        else -> SkinWeights(chest, 0.35f, chestVol, 0.35f, clav, 0.20f, neck, 0.10f)
                    }

                    else -> ring.defaultWeights()
                }
            },
        )

        // Left arm (along +Y, from collar y=0.12 out to fingertips y=0.77)
        val armZ = 0.444f // mShoulderLeft Z = 0.084 + 0.205 + 0.165 - 0.010 = 0.444
        val leftArm = listOf(
            Ring(-0.018f, 0.120f, armZ + 0.006f, 0.064f, 0.068f, 0.58f, clavLVol, 0.60f, upperArmLVol, 0.40f),
            Ring(-0.020f, 0.175f, armZ, 0.058f, 0.060f, 0.64f, upperArmLVol, 0.85f, clavLVol, 0.15f),
            Ring(-0.021f, 0.285f, armZ, 0.049f, 0.051f, 0.72f, upperArmLVol, 0.90f, lowerArmLVol, 0.10f),
            Ring(-0.021f, 0.412f, armZ, 0.044f, 0.045f, 0.79f, lowerArmLVol, 0.65f, upperArmLVol, 0.35f),
            Ring(-0.020f, 0.520f, armZ, 0.040f, 0.041f, 0.86f, lowerArmLVol, 0.85f, wristL, 0.15f),
            Ring(-0.018f, 0.617f, armZ, 0.032f, 0.028f, 0.91f, wristL, 0.90f, lowerArmLVol, 0.10f),
            Ring(-0.014f, 0.695f, armZ, 0.042f, 0.018f, 0.95f, wristL, 1.0f),
            Ring(-0.012f, 0.768f, armZ, 0.028f, 0.011f, 0.99f, wristL, 1.0f),
        )
        loftY(b, leftArm, segs = 14, dirY = 1f, capStart = true, capEnd = true, uRange = 0.06f to 0.46f)

        // Right arm (mirrored along -Y)
        val rightArm = listOf(
            Ring(-0.018f, -0.120f, armZ + 0.006f, 0.064f, 0.068f, 0.58f, clavRVol, 0.60f, upperArmRVol, 0.40f),
            Ring(-0.020f, -0.175f, armZ, 0.058f, 0.060f, 0.64f, upperArmRVol, 0.85f, clavRVol, 0.15f),
            Ring(-0.021f, -0.285f, armZ, 0.049f, 0.051f, 0.72f, upperArmRVol, 0.90f, lowerArmRVol, 0.10f),
            Ring(-0.021f, -0.412f, armZ, 0.044f, 0.045f, 0.79f, lowerArmRVol, 0.65f, upperArmRVol, 0.35f),
            Ring(-0.020f, -0.520f, armZ, 0.040f, 0.041f, 0.86f, lowerArmRVol, 0.85f, wristR, 0.15f),
            Ring(-0.018f, -0.617f, armZ, 0.032f, 0.028f, 0.91f, wristR, 0.90f, lowerArmRVol, 0.10f),
            Ring(-0.014f, -0.695f, armZ, 0.042f, 0.018f, 0.95f, wristR, 1.0f),
            Ring(-0.012f, -0.768f, armZ, 0.028f, 0.011f, 0.99f, wristR, 1.0f),
        )
        loftY(b, rightArm, segs = 14, dirY = -1f, capStart = true, capEnd = true, uRange = 0.54f to 0.94f)

        return b.build()
    }

    // ---- Face 2: Lower Body & Feet (TEX_LOWER_BAKED) ------------------------------------------

    private fun buildLowerFace(): MeshFace {
        val b = Builder(FACE_LOWER)
        val pelvis = jIdx("mPelvis")
        val pelvisVol = jIdx("PELVIS")
        val buttVol = jIdx("BUTT")
        val hipL = jIdx("mHipLeft")
        val kneeL = jIdx("mKneeLeft")
        val ankleL = jIdx("mAnkleLeft")
        val footL = jIdx("mFootLeft")
        val toeL = jIdx("mToeLeft")
        val hipR = jIdx("mHipRight")
        val kneeR = jIdx("mKneeRight")
        val ankleR = jIdx("mAnkleRight")
        val footR = jIdx("mFootRight")
        val toeR = jIdx("mToeRight")
        val upperLegLVol = jIdx("L_UPPER_LEG")
        val lowerLegLVol = jIdx("L_LOWER_LEG")
        val footLVol = jIdx("L_FOOT")
        val upperLegRVol = jIdx("R_UPPER_LEG")
        val lowerLegRVol = jIdx("R_LOWER_LEG")
        val footRVol = jIdx("R_FOOT")

        val uvLower: (Float, Float) -> Pair<Float, Float> = { theta, v ->
            val isFront = abs(theta) <= (PI * 0.5).toFloat()
            val u = if (isFront) {
                val t = (theta / (PI * 0.5).toFloat()) * 0.5f + 0.5f
                0.06f + t * 0.40f
            } else {
                val backAng = if (theta > 0f) theta - (PI * 0.5).toFloat() else theta + (1.5 * PI).toFloat()
                val t = (backAng / PI.toFloat()).coerceIn(0f, 1f)
                0.54f + t * 0.40f
            }
            u to v
        }

        // Pelvis / Hips block (z = -0.14 up to z = +0.045 overlapping lower torso cleanly)
        val hipRings = listOf(
            Ring(-0.002f, 0f, -0.135f, 0.114f, 0.172f, 0.66f, pelvis, 0.40f, pelvisVol, 0.60f),
            Ring(0.002f, 0f, -0.055f, 0.122f, 0.178f, 0.78f, pelvis, 0.40f, pelvisVol, 0.60f),
            Ring(0.004f, 0f, 0.035f, 0.114f, 0.156f, 0.92f, pelvis, 0.40f, pelvisVol, 0.60f),
        )
        loftZ(
            b,
            hipRings,
            segs = 20,
            capBottom = true,
            capTop = true,
            uvMap = uvLower,
            weightOverride = { rIdx, theta, ring ->
                val front = cos(theta)
                if (front < -0.15f) {
                    when (rIdx) {
                        0 -> SkinWeights(pelvis, 0.25f, pelvisVol, 0.25f, buttVol, 0.50f)
                        1 -> SkinWeights(pelvis, 0.20f, pelvisVol, 0.25f, buttVol, 0.55f)
                        else -> SkinWeights(pelvis, 0.30f, pelvisVol, 0.40f, buttVol, 0.30f)
                    }
                } else {
                    ring.defaultWeights()
                }
            },
        )

        // Left & right legs + feet
        fun addLeg(
            side: Float,
            hip: Int,
            knee: Int,
            ankle: Int,
            foot: Int,
            toe: Int,
            upperLegVol: Int,
            lowerLegVol: Int,
            footVol: Int,
        ) {
            val hy = 0.108f * side
            val ky = 0.088f * side
            val ay = 0.086f * side
            val legRings = listOf(
                // Sole / ankle bottom -> ankle -> calf -> knee -> thigh -> hip join
                Ring(0.004f, ay, -1.065f, 0.052f, 0.044f, 0.08f, ankle, 0.35f, foot, 0.35f, footVol, 0.30f),
                Ring(0.004f, ay, -0.995f, 0.044f, 0.040f, 0.16f, ankle, 0.50f, lowerLegVol, 0.35f, knee, 0.15f),
                Ring(0.008f, ay, -0.780f, 0.062f, 0.056f, 0.30f, knee, 0.40f, lowerLegVol, 0.45f, ankle, 0.15f),
                Ring(0.030f, ky, -0.532f, 0.064f, 0.060f, 0.44f, knee, 0.30f, hip, 0.25f, lowerLegVol, 0.25f, upperLegVol, 0.20f),
                Ring(0.032f, (ky + hy) * 0.5f, -0.295f, 0.084f, 0.082f, 0.58f, hip, 0.40f, upperLegVol, 0.50f, knee, 0.10f),
                Ring(0.024f, hy, -0.060f, 0.092f, 0.090f, 0.72f, hip, 0.35f, upperLegVol, 0.35f, pelvis, 0.15f, pelvisVol, 0.15f),
            )
            loftZ(b, legRings, segs = 14, capBottom = true, capTop = true, uvMap = uvLower)

            // Sculpted foot extending forward along +X from heel (-0.04) to toes (+0.23), sole at z = -1.09
            val footRings = listOf(
                Ring(-0.020f, ay, -1.065f, 0.044f, 0.034f, 0.05f, ankle, 0.40f, foot, 0.30f, footVol, 0.30f),
                Ring(0.055f, ay, -1.066f, 0.054f, 0.040f, 0.04f, foot, 0.45f, footVol, 0.45f, ankle, 0.10f),
                Ring(0.135f, ay, -1.072f, 0.052f, 0.034f, 0.03f, foot, 0.35f, footVol, 0.35f, toe, 0.30f),
                Ring(0.215f, ay, -1.078f, 0.036f, 0.018f, 0.01f, toe, 0.70f, footVol, 0.30f),
            )
            // Loft foot along +X using cross-sections in (Y, Z)
            val segs = 12
            val grid = Array(footRings.size) { IntArray(segs + 1) }
            for ((rIdx, r) in footRings.withIndex()) {
                for (s in 0..segs) {
                    val frac = s.toFloat() / segs
                    val theta = (frac * 2.0 * PI).toFloat()
                    // Angle in Y-Z plane: (y = rx * cos, z = ry * sin); tangent x (+X) = (-sin, cos) -> outward!
                    val y = r.cy + r.rx * cos(theta)
                    val z = (r.cz + r.ry * sin(theta)).coerceAtLeast(-AvatarRig.SOLE_TO_PELVIS)
                    val u = if (side > 0f) 0.35f - frac * 0.25f else 0.90f - frac * 0.25f
                    grid[rIdx][s] = b.vertex(r.cx, y, z, u, r.v, r.defaultWeights())
                }
            }
            for (r in 0 until footRings.size - 1) {
                for (s in 0 until segs) {
                    b.quad(grid[r][s], grid[r][s + 1], grid[r + 1][s + 1], grid[r + 1][s])
                }
            }
            val heel = footRings.first()
            val hc = b.vertex(heel.cx, heel.cy, heel.cz, 0.2f, heel.v, heel.defaultWeights())
            for (s in 0 until segs) b.tri(hc, grid[0][s + 1], grid[0][s])
            val tip = footRings.last()
            val tc = b.vertex(tip.cx, tip.cy, tip.cz, 0.2f, tip.v, tip.defaultWeights())
            val last = footRings.size - 1
            for (s in 0 until segs) b.tri(tc, grid[last][s], grid[last][s + 1])
        }

        addLeg(1f, hipL, kneeL, ankleL, footL, toeL, upperLegLVol, lowerLegLVol, footLVol)
        addLeg(-1f, hipR, kneeR, ankleR, footR, toeR, upperLegRVol, lowerLegRVol, footRVol)
        return b.build()
    }

    // ---- Face 3: Eyes (TEX_EYES_BAKED) --------------------------------------------------------

    private fun buildEyesFace(): MeshFace {
        val b = Builder(FACE_EYES)
        val eyeL = jIdx("mEyeLeft")
        val eyeR = jIdx("mEyeRight")

        fun addEye(jointIdx: Int) {
            val center = AvatarRig.REST_POSITIONS[jointIdx]
            val radius = 0.0155f
            val stacks = 8
            val slices = 12
            val grid = Array(stacks + 1) { IntArray(slices + 1) }
            for (st in 0..stacks) {
                // Parameterize poles along +X (front iris center) -> -X (back sclera) so azimuthal UV
                // mapping is non-mirrored and monotonic across the entire eyeball without back-side fold-over.
                val alpha = (PI * st / stacks).toFloat()
                val ca = cos(alpha)
                val sa = sin(alpha)
                val uvRadius = (alpha / PI.toFloat()) * 0.46f
                for (sl in 0..slices) {
                    val beta = (2.0 * PI * sl / slices).toFloat()
                    val cb = cos(beta)
                    val sb = sin(beta)
                    val nx = ca
                    val ny = sa * cb
                    val nz = sa * sb
                    val u = (0.5f + uvRadius * cb).coerceIn(0.02f, 0.98f)
                    val v = (0.5f + uvRadius * sb).coerceIn(0.02f, 0.98f)
                    grid[st][sl] = b.vertex(
                        center.x + radius * nx,
                        center.y + radius * ny,
                        center.z + radius * nz,
                        u,
                        v,
                        jointIdx,
                        1f,
                    )
                }
            }
            for (st in 0 until stacks) {
                for (sl in 0 until slices) {
                    b.quad(grid[st][sl], grid[st + 1][sl], grid[st + 1][sl + 1], grid[st][sl + 1])
                }
            }
        }

        addEye(eyeL)
        addEye(eyeR)
        return b.build()
    }
}
