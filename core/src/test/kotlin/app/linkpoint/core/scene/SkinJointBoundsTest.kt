package app.linkpoint.core.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Behavioral unit tests for [MeshSkinner.JointBounds], [MeshSkinner.computeJointBounds],
 * [MeshSkinner.evaluatePosedBounds], [LlMesh.Decoded.jointBounds], and [AvatarBodyMesh.JOINT_BOUNDS].
 */
class SkinJointBoundsTest {

    private fun identity4(): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun makeTestSkin(
        jointNames: List<String>,
        inverseBind: List<FloatArray> = List(jointNames.size) { identity4() },
        bindShape: FloatArray = identity4(),
        pelvisOffset: Float? = null,
    ): LlMesh.MeshSkin = LlMesh.MeshSkin(
        jointNames = jointNames,
        bindShape = bindShape,
        inverseBind = inverseBind,
        altInverseBind = null,
        pelvisOffset = pelvisOffset,
    )

    private fun assertEnclosesSkinnedFaces(
        faces: List<MeshFace>,
        skin: LlMesh.MeshSkin,
        pose: AvatarPose,
        jointBounds: MeshSkinner.JointBounds,
        margin: Float = 0f,
        eps: Float = 1e-4f,
    ) {
        val flatPal = MeshSkinner.paletteInto(skin, pose)
        val out = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)
        assertTrue("evaluatePosedBounds must succeed", MeshSkinner.evaluatePosedBounds(jointBounds, flatPal, out, margin = margin))

        val bMinX = out[0] - out[3] - eps
        val bMinY = out[1] - out[4] - eps
        val bMinZ = out[2] - out[5] - eps
        val bMaxX = out[0] + out[3] + eps
        val bMaxY = out[1] + out[4] + eps
        val bMaxZ = out[2] + out[5] + eps

        val pal = MeshSkinner.palette(skin, pose)
        for (face in faces) {
            val skinned = MeshSkinner.skinFace(face, skin, pose, pal)
            for (v in 0 until skinned.vertexCount) {
                val x = skinned.positions[v * 3]
                val y = skinned.positions[v * 3 + 1]
                val z = skinned.positions[v * 3 + 2]
                assertTrue("Vertex x=$x outside [$bMinX, $bMaxX]", x in bMinX..bMaxX)
                assertTrue("Vertex y=$y outside [$bMinY, $bMaxY]", y in bMinY..bMaxY)
                assertTrue("Vertex z=$z outside [$bMinZ, $bMaxZ]", z in bMinZ..bMaxZ)
            }
        }
    }

    @Test
    fun riggedMeshJointBoundsConservativelyEncloseCpuSkinnedVertices() {
        val skin = makeTestSkin(listOf("mPelvis", "mTorso", "mWing1Left", "mWing1Right"))
        // Wide rigged wings spanning +/- 4.5m in Y with multi-joint blended vertices.
        val positions = floatArrayOf(
            0f, 0f, 0f,
            0.3f, 0.2f, 0.5f,
            -0.2f, 4.5f, 1.2f,
            0.4f, 3.0f, 0.8f,
            -0.2f, -4.5f, 1.2f,
            0.4f, -3.0f, 0.8f,
        )
        val normals = FloatArray(positions.size) { if (it % 3 == 2) 1f else 0f }
        val uvs = FloatArray((positions.size / 3) * 2)
        val indices = intArrayOf(0, 1, 2, 0, 3, 4, 1, 4, 5)
        val joints = intArrayOf(
            0, 0, 0, 0,
            0, 1, 0, 0,
            2, 1, 0, 0,
            2, 0, 0, 0,
            3, 1, 0, 0,
            3, 0, 0, 0,
        )
        val weights = floatArrayOf(
            1f, 0f, 0f, 0f,
            0.4f, 0.6f, 0f, 0f,
            0.8f, 0.2f, 0f, 0f,
            0.5f, 0.5f, 0f, 0f,
            0.8f, 0.2f, 0f, 0f,
            0.5f, 0.5f, 0f, 0f,
        )
        val face = MeshFace(0, positions, normals, uvs, indices, joints, weights)
        val decoded = LlMesh.Decoded("high_lod", listOf(face), hasSkin = true, skin = skin)
        val jb = decoded.jointBounds
        assertNotNull(jb)
        jb!!
        assertEquals(4, jb.activeJointCount)
        assertNull(jb.uninfluencedMinMax)

        // Pose with rotated/translated joints (sweeping wing animation + offset pelvis).
        val pose = AvatarRig.computePose(
            avatarScaleZ = 2.1f,
            motion = AvatarMotionPose.FLY,
            phaseSeconds = 3.7f,
            blendedPose = BlendedPose(
                rotations = mapOf(
                    "mPelvis" to Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (PI / 3.0).toFloat()),
                    "mWing1Left" to Quat.fromAxisAngle(Vec3(1f, 0f, 0f), 0.7f),
                    "mWing1Right" to Quat.fromAxisAngle(Vec3(1f, 0f, 0f), -0.7f),
                ),
                positions = mapOf(
                    "mPelvis" to Vec3(1.5f, -2.0f, 0.9f),
                ),
                hasActiveKeyframeTracks = true,
            ),
        )

        assertEnclosesSkinnedFaces(listOf(face), skin, pose, jb, margin = 0f)

        val out = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)
        assertTrue(MeshSkinner.evaluatePosedBounds(jb, MeshSkinner.paletteInto(skin, pose), out))
        // Posed wings must exceed the old hardcoded 2.2m XY half-extent.
        assertTrue("Expected wide wing half-extent > 3.0m, got (${out[3]}, ${out[4]})", maxOf(out[3], out[4]) > 3.0f)
    }

    @Test
    fun largeAnimeshJointBoundsEncloseSweepingAnimationAndExceedDefaultBounds() {
        val skin = makeTestSkin(listOf("mPelvis", "mTail1", "mTail4", "mNeck", "mHead"))
        // 10m-long dragon body in bind space: tail at -5m X, head at +5m X, height 3.5m Z.
        val positions = floatArrayOf(
            0f, -1.0f, 0f,
            0f, 1.0f, 2.0f,
            -5.0f, -0.5f, 0.5f,
            -3.0f, 0.5f, 1.0f,
            3.5f, 0f, 2.5f,
            5.0f, 0f, 3.5f,
        )
        val normals = FloatArray(positions.size) { if (it % 3 == 2) 1f else 0f }
        val uvs = FloatArray((positions.size / 3) * 2)
        val indices = intArrayOf(0, 1, 2, 2, 3, 4, 3, 4, 5)
        val joints = intArrayOf(
            0, 0, 0, 0,
            0, 0, 0, 0,
            2, 1, 0, 0,
            1, 0, 0, 0,
            3, 0, 0, 0,
            4, 3, 0, 0,
        )
        val weights = floatArrayOf(
            1f, 0f, 0f, 0f,
            1f, 0f, 0f, 0f,
            0.7f, 0.3f, 0f, 0f,
            0.6f, 0.4f, 0f, 0f,
            1f, 0f, 0f, 0f,
            0.8f, 0.2f, 0f, 0f,
        )
        val face = MeshFace(0, positions, normals, uvs, indices, joints, weights)
        val decoded = LlMesh.Decoded("high_lod", listOf(face), hasSkin = true, skin = skin)
        val jb = decoded.jointBounds!!

        val pose = AvatarRig.computeAnimeshPose(
            blendedPose = BlendedPose(
                rotations = mapOf(
                    "mTail1" to Quat.fromAxisAngle(Vec3(0f, 0f, 1f), 0.8f),
                    "mTail4" to Quat.fromAxisAngle(Vec3(0f, 0f, 1f), 1.1f),
                    "mHead" to Quat.fromAxisAngle(Vec3(0f, 1f, 0f), -0.5f),
                ),
                positions = mapOf(
                    "mPelvis" to Vec3(0f, 0f, 1.2f),
                ),
                hasActiveKeyframeTracks = true,
            ),
        )

        assertEnclosesSkinnedFaces(listOf(face), skin, pose, jb, margin = 0f)

        val out = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)
        assertTrue(MeshSkinner.evaluatePosedBounds(jb, MeshSkinner.paletteInto(skin, pose), out))
        assertTrue("Large Animesh X half-extent should be > 4.0m, got ${out[3]}", out[3] > 4.0f)
    }

    @Test
    fun avatarBodyMeshJointBoundsEncloseCpuSkinnedBodyUnderRestAndSeatedPoses() {
        val jb = AvatarBodyMesh.JOINT_BOUNDS
        assertTrue("AvatarBodyMesh must have active weighted joints", jb.activeJointCount > 10)

        val standingPose = AvatarRig.computePose(avatarScaleZ = 2.4f)
        assertEnclosesSkinnedFaces(AvatarBodyMesh.FACES, AvatarBodyMesh.SKIN, standingPose, jb, margin = 0f)

        val offsetSeatedPose = AvatarRig.computePose(
            avatarScaleZ = 1.9f,
            motion = AvatarMotionPose.SIT,
            phaseSeconds = 2.0f,
            blendedPose = BlendedPose(
                rotations = mapOf(
                    "mPelvis" to Quat.fromAxisAngle(Vec3(0f, 1f, 0f), 0.35f),
                    "mShoulderLeft" to Quat.fromAxisAngle(Vec3(1f, 0f, 0f), 1.2f),
                    "mShoulderRight" to Quat.fromAxisAngle(Vec3(1f, 0f, 0f), -1.2f),
                ),
                positions = mapOf(
                    "mPelvis" to Vec3(2.5f, -1.8f, 1.4f),
                ),
                hasActiveKeyframeTracks = true,
            ),
        )
        assertEnclosesSkinnedFaces(AvatarBodyMesh.FACES, AvatarBodyMesh.SKIN, offsetSeatedPose, jb, margin = 0f)
    }

    @Test
    fun uninfluencedZeroWeightVerticesArePreservedInFallbackStaticBox() {
        val positions = floatArrayOf(
            0f, 0f, 0f,
            1f, 0f, 0f,
            // Zero-weight vertex far at +6m Z: must not be dropped.
            0f, 0f, 6f,
        )
        val normals = FloatArray(9) { if (it % 3 == 2) 1f else 0f }
        val uvs = FloatArray(6)
        val indices = intArrayOf(0, 1, 2)
        val joints = intArrayOf(
            0, 0, 0, 0,
            0, 0, 0, 0,
            0, 0, 0, 0,
        )
        val weights = floatArrayOf(
            1f, 0f, 0f, 0f,
            1f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f,
        )
        val face = MeshFace(0, positions, normals, uvs, indices, joints, weights)
        val jb = MeshSkinner.computeJointBounds(listOf(face), skinJointCount = 1)!!
        assertEquals(1, jb.activeJointCount)
        assertNotNull(jb.uninfluencedMinMax)

        val out = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)
        assertTrue(MeshSkinner.evaluatePosedBounds(jb, identity4(), out, margin = 0f))
        val maxZ = out[2] + out[5]
        assertTrue("Uninfluenced vertex at z=6 must be enclosed (maxZ=$maxZ)", maxZ >= 5.999f)
    }

    @Test
    fun nonFiniteJointTransformsAreSkippedAndExtentsAreClampedSafely() {
        val positions = floatArrayOf(
            0f, 0f, 0f,
            1f, 1f, 1f,
            2f, 2f, 2f,
        )
        val normals = FloatArray(9) { if (it % 3 == 2) 1f else 0f }
        val uvs = FloatArray(6)
        val indices = intArrayOf(0, 1, 2)
        val joints = intArrayOf(
            0, 0, 0, 0,
            0, 0, 0, 0,
            1, 0, 0, 0,
        )
        val weights = floatArrayOf(
            1f, 0f, 0f, 0f,
            1f, 0f, 0f, 0f,
            1f, 0f, 0f, 0f,
        )
        val face = MeshFace(0, positions, normals, uvs, indices, joints, weights)
        val jb = MeshSkinner.computeJointBounds(listOf(face), skinJointCount = 2)!!

        // Joint 0 valid, Joint 1 contains NaN -> must still succeed using Joint 0.
        val paletteWithNaN = FloatArray(32)
        identity4().copyInto(paletteWithNaN, 0)
        identity4().copyInto(paletteWithNaN, 16)
        paletteWithNaN[16 + 12] = Float.NaN

        val out = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)
        assertTrue(MeshSkinner.evaluatePosedBounds(jb, paletteWithNaN, out, margin = 0f))
        for (i in 0 until MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE) {
            assertTrue("Output[$i] must be finite", out[i].isFinite())
        }
        assertEquals(0.5f, out[0], 1e-4f)
        assertEquals(0.5f, out[3], 1e-4f)

        // All joints non-finite -> returns false cleanly.
        paletteWithNaN[0] = Float.POSITIVE_INFINITY
        assertFalse(MeshSkinner.evaluatePosedBounds(jb, paletteWithNaN, out))

        // Extreme scale clamps half-extents to MAX_POSED_HALF_EXTENT.
        val hugePal = identity4().apply {
            this[0] = 1000f
            this[5] = 1000f
            this[10] = 1000f
        }
        val hugePalette2 = FloatArray(32)
        hugePal.copyInto(hugePalette2, 0)
        hugePal.copyInto(hugePalette2, 16)
        assertTrue(MeshSkinner.evaluatePosedBounds(jb, hugePalette2, out, margin = 0f))
        assertEquals(MeshSkinner.MAX_POSED_HALF_EXTENT, out[3], 1e-4f)
        assertEquals(MeshSkinner.MAX_POSED_HALF_EXTENT, out[4], 1e-4f)
        assertEquals(MeshSkinner.MAX_POSED_HALF_EXTENT, out[5], 1e-4f)

        // Degenerate zero-size point clamps half-extents to MIN_POSED_HALF_EXTENT.
        val degFace = MeshFace(
            0,
            floatArrayOf(0f, 0f, 0f),
            floatArrayOf(0f, 0f, 1f),
            floatArrayOf(0f, 0f),
            intArrayOf(0),
            intArrayOf(0, 0, 0, 0),
            floatArrayOf(1f, 0f, 0f, 0f),
        )
        val degJb = MeshSkinner.computeJointBounds(listOf(degFace), 1)!!
        assertTrue(MeshSkinner.evaluatePosedBounds(degJb, identity4(), out, margin = 0f))
        assertEquals(MeshSkinner.MIN_POSED_HALF_EXTENT, out[3], 1e-5f)

        // Empty or all-NaN face returns null.
        val nanFace = MeshFace(0, floatArrayOf(Float.NaN, 0f, 0f), floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f), intArrayOf(0))
        assertNull(MeshSkinner.computeJointBounds(listOf(nanFace), 1))
    }

    @Test
    fun rotatedBoxTransformMatchesExactCornerExtrema() {
        val angle = 0.73f
        val c = cos(angle)
        val s = sin(angle)
        // Column-major rotation about Z + translation (3, -2, 1).
        val m = floatArrayOf(
            c, s, 0f, 0f,
            -s, c, 0f, 0f,
            0f, 0f, 1f, 0f,
            3f, -2f, 1f, 1f,
        )
        val face = MeshFace(
            0,
            floatArrayOf(-1f, -2f, 0f, 2f, 3f, 4f),
            floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
            floatArrayOf(0f, 0f, 1f, 1f),
            intArrayOf(0, 1, 0),
            intArrayOf(0, 0, 0, 0, 0, 0, 0, 0),
            floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f),
        )
        val jb = MeshSkinner.computeJointBounds(listOf(face), 1)!!
        val out = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)
        assertTrue(MeshSkinner.evaluatePosedBounds(jb, m, out, margin = 0f))

        // Compare against brute-force 8-corner transform of [-1, 2] x [-2, 3] x [0, 4].
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        for (x in floatArrayOf(-1f, 2f)) {
            for (y in floatArrayOf(-2f, 3f)) {
                for (z in floatArrayOf(0f, 4f)) {
                    val tx = m[0] * x + m[4] * y + m[8] * z + m[12]
                    val ty = m[1] * x + m[5] * y + m[9] * z + m[13]
                    val tz = m[2] * x + m[6] * y + m[10] * z + m[14]
                    if (tx < minX) minX = tx
                    if (ty < minY) minY = ty
                    if (tz < minZ) minZ = tz
                    if (tx > maxX) maxX = tx
                    if (ty > maxY) maxY = ty
                    if (tz > maxZ) maxZ = tz
                }
            }
        }
        assertEquals((minX + maxX) * 0.5f, out[0], 1e-4f)
        assertEquals((minY + maxY) * 0.5f, out[1], 1e-4f)
        assertEquals((minZ + maxZ) * 0.5f, out[2], 1e-4f)
        assertEquals((maxX - minX) * 0.5f, out[3], 1e-4f)
        assertEquals((maxY - minY) * 0.5f, out[4], 1e-4f)
        assertEquals((maxZ - minZ) * 0.5f, out[5], 1e-4f)
    }
}
