package app.linkpoint.core.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Behavioral unit tests for [MeshSkinner.skinFace], [MeshSkinner.skinFaceInto], and
 * [MeshSkinner.CpuSkinScratch]: inverse-transpose normal transforms under non-uniform scale,
 * degenerate matrix fallback safety, bit-for-bit parity, and scratch buffer reuse.
 */
class MeshSkinnerTest {
    private fun identity4(): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun scale4(sx: Float, sy: Float, sz: Float): FloatArray = floatArrayOf(
        sx, 0f, 0f, 0f,
        0f, sy, 0f, 0f,
        0f, 0f, sz, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun makeSkin(
        jointNames: List<String> = listOf("mPelvis", "CHEST"),
        bindShape: FloatArray = identity4(),
    ): LlMesh.MeshSkin = LlMesh.MeshSkin(
        jointNames = jointNames,
        bindShape = bindShape,
        inverseBind = List(jointNames.size) { identity4() },
        altInverseBind = null,
        pelvisOffset = null,
    )

    @Test
    fun skinFaceProducesOrthogonalInverseTransposeNormalsUnderNonUniformScale() {
        val skin = makeSkin(listOf("mPelvis"))
        val pose = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT)

        // Triangle on the slanted plane x + y = 1 (tangent1 = (-1, 1, 0), tangent2 = (0, 0, 1),
        // unit normal = (1/sqrt(2), 1/sqrt(2), 0)).
        val invSqrt2 = (1.0 / sqrt(2.0)).toFloat()
        val face = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(
                1f, 0f, 0f,
                0f, 1f, 0f,
                1f, 0f, 1f,
            ),
            normals = floatArrayOf(
                invSqrt2, invSqrt2, 0f,
                invSqrt2, invSqrt2, 0f,
                invSqrt2, invSqrt2, 0f,
            ),
            uvs = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
            indices = intArrayOf(0, 1, 2),
            skinJoints = intArrayOf(
                0, 0, 0, 0,
                0, 0, 0, 0,
                0, 0, 0, 0,
            ),
            skinWeights = floatArrayOf(
                1f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f,
            ),
        )

        // Strongly anisotropic fitted-mesh scale: (4x, 0.5x, 1x).
        val boneMatrix = scale4(4f, 0.5f, 1f)
        val skinned = MeshSkinner.skinFace(face, skin, pose, arrayOf(boneMatrix))

        // Deformed triangle edges:
        // e1 = v1 - v0 = (-4, 0.5, 0), e2 = v2 - v0 = (0, 0, 1)
        val e1x = skinned.positions[3] - skinned.positions[0]
        val e1y = skinned.positions[4] - skinned.positions[1]
        val e1z = skinned.positions[5] - skinned.positions[2]
        val e2x = skinned.positions[6] - skinned.positions[0]
        val e2y = skinned.positions[7] - skinned.positions[1]
        val e2z = skinned.positions[8] - skinned.positions[2]

        // Expected inverse-transpose normal: normalize((1/4, 1/0.5, 0)) = normalize((0.25, 2.0, 0)).
        val expectedLen = sqrt(0.25f * 0.25f + 2f * 2f)
        val expNx = 0.25f / expectedLen
        val expNy = 2f / expectedLen

        for (v in 0 until 3) {
            val nx = skinned.normals[v * 3]
            val ny = skinned.normals[v * 3 + 1]
            val nz = skinned.normals[v * 3 + 2]
            assertEquals("nx mismatch at vertex $v", expNx, nx, 1e-5f)
            assertEquals("ny mismatch at vertex $v", expNy, ny, 1e-5f)
            assertEquals("nz mismatch at vertex $v", 0f, nz, 1e-5f)

            val dot1 = nx * e1x + ny * e1y + nz * e1z
            val dot2 = nx * e2x + ny * e2y + nz * e2z
            assertEquals("Normal must be orthogonal to edge 1", 0f, dot1, 1e-5f)
            assertEquals("Normal must be orthogonal to edge 2", 0f, dot2, 1e-5f)
        }
    }

    @Test
    fun skinFaceFallbackVerticesUseInverseTransposeNormalMatrix() {
        // Non-uniform bindShape scale with zero weights so vertices take the fallback path.
        val bindShape = scale4(3f, 0.5f, 2f)
        val skin = makeSkin(listOf("mPelvis"), bindShape = bindShape)
        val pose = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT)

        val invSqrt2 = (1.0 / sqrt(2.0)).toFloat()
        val face = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(
                1f, 0f, 0f,
                0f, 1f, 0f,
                1f, 0f, 1f,
            ),
            normals = floatArrayOf(
                invSqrt2, invSqrt2, 0f,
                invSqrt2, invSqrt2, 0f,
                invSqrt2, invSqrt2, 0f,
            ),
            uvs = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
            indices = intArrayOf(0, 1, 2),
            skinJoints = null,
            skinWeights = null,
        )

        val skinned = MeshSkinner.skinFace(face, skin, pose, arrayOf(identity4()))

        val e1x = skinned.positions[3] - skinned.positions[0]
        val e1y = skinned.positions[4] - skinned.positions[1]
        val e1z = skinned.positions[5] - skinned.positions[2]
        val e2x = skinned.positions[6] - skinned.positions[0]
        val e2y = skinned.positions[7] - skinned.positions[1]
        val e2z = skinned.positions[8] - skinned.positions[2]

        for (v in 0 until 3) {
            val nx = skinned.normals[v * 3]
            val ny = skinned.normals[v * 3 + 1]
            val nz = skinned.normals[v * 3 + 2]
            val len = sqrt(nx * nx + ny * ny + nz * nz)
            assertEquals("Fallback normal must be unit length", 1f, len, 1e-5f)
            assertEquals("Fallback normal must be orthogonal to edge 1", 0f, nx * e1x + ny * e1y + nz * e1z, 1e-5f)
            assertEquals("Fallback normal must be orthogonal to edge 2", 0f, nx * e2x + ny * e2y + nz * e2z, 1e-5f)
        }
    }

    @Test
    fun skinFaceHandlesSingularNearZeroAndNonFiniteMatricesWithoutNaN() {
        val skin = makeSkin(listOf("zero", "singular", "tiny", "nan"))
        val pose = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT)

        val zeroMat = FloatArray(16)
        val singularMat = scale4(2f, 0f, 3f) // det == 0, non-zero upper 3x3
        val tinyMat = scale4(1e-7f, 1e-7f, 1e-7f) // det == 1e-21 < 1e-12
        val nanMat = identity4().also {
            it[0] = Float.NaN
            it[5] = Float.POSITIVE_INFINITY
        }

        val face = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(
                1f, 0f, 0f,
                0f, 1f, 0f,
                0f, 0f, 1f,
                1f, 1f, 1f,
            ),
            normals = floatArrayOf(
                1f, 0f, 0f,
                1f, 0f, 0f,
                0f, 1f, 0f,
                0f, 0f, 1f,
            ),
            uvs = FloatArray(8),
            indices = intArrayOf(0, 1, 2, 1, 2, 3),
            skinJoints = intArrayOf(
                0, 0, 0, 0,
                1, 0, 0, 0,
                2, 0, 0, 0,
                3, 0, 0, 0,
            ),
            skinWeights = floatArrayOf(
                1f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f,
            ),
        )

        val skinned = MeshSkinner.skinFace(face, skin, pose, arrayOf(zeroMat, singularMat, tinyMat, nanMat))
        for (v in 0 until face.vertexCount) {
            val nx = skinned.normals[v * 3]
            val ny = skinned.normals[v * 3 + 1]
            val nz = skinned.normals[v * 3 + 2]
            assertTrue("nx must be finite at v=$v (got $nx)", nx.isFinite())
            assertTrue("ny must be finite at v=$v (got $ny)", ny.isFinite())
            assertTrue("nz must be finite at v=$v (got $nz)", nz.isFinite())
            val len = sqrt(nx * nx + ny * ny + nz * nz)
            assertEquals("Degenerate vertex $v must produce unit normal", 1f, len, 1e-5f)
        }
        // Zero and NaN bone matrices must fall back to unit Z normal (0, 0, 1).
        assertEquals(0f, skinned.normals[0], 1e-6f)
        assertEquals(0f, skinned.normals[1], 1e-6f)
        assertEquals(1f, skinned.normals[2], 1e-6f)
        assertEquals(0f, skinned.normals[9], 1e-6f)
        assertEquals(0f, skinned.normals[10], 1e-6f)
        assertEquals(1f, skinned.normals[11], 1e-6f)
        // Singular matrix with valid raw X normal (1, 0, 0) falls back to raw upper 3x3 -> (1, 0, 0).
        assertTrue(abs(skinned.normals[3] - 1f) < 1e-5f)
    }

    @Test
    fun skinFaceIntoMatchesSkinFaceBitForBitAndReusesScratchBuffers() {
        val skin = AvatarBodyMesh.SKIN
        val pose1 = AvatarRig.computePose(avatarScaleZ = 1.85f, motion = AvatarMotionPose.WALK, phaseSeconds = 0.25f)
        val pose2 = AvatarRig.computePose(avatarScaleZ = 1.85f, motion = AvatarMotionPose.RUN, phaseSeconds = 0.90f)

        val scratch = MeshSkinner.CpuSkinScratch()
        val flatPal = MeshSkinner.paletteInto(skin, pose1)
        val arrayPal = MeshSkinner.palette(skin, pose1)

        val face0 = AvatarBodyMesh.FACES.first()
        val expected0 = MeshSkinner.skinFace(face0, skin, pose1, arrayPal)
        val written0 = MeshSkinner.skinFaceInto(face0, skin, pose1, flatPal, scratch)
        assertEquals(face0.vertexCount, written0)

        for (i in 0 until face0.vertexCount * 3) {
            assertEquals(
                "Position bit mismatch at index $i",
                expected0.positions[i].toBits(),
                scratch.positions[i].toBits(),
            )
            assertEquals(
                "Normal bit mismatch at index $i",
                expected0.normals[i].toBits(),
                scratch.normals[i].toBits(),
            )
        }

        // Warm up across all faces so scratch grows to the largest face.
        for (face in AvatarBodyMesh.FACES) {
            val _ = MeshSkinner.skinFaceInto(face, skin, pose1, flatPal, scratch)
        }
        val posRef = scratch.positions
        val nrmRef = scratch.normals
        val nrmMatRef = scratch.normalMatrices

        // Subsequent frame with a new pose reuses every scratch array without reallocating.
        val flatPal2 = MeshSkinner.paletteInto(skin, pose2, flatPal)
        assertSame(flatPal, flatPal2)
        val arrayPal2 = MeshSkinner.palette(skin, pose2)
        for (face in AvatarBodyMesh.FACES) {
            val expected = MeshSkinner.skinFace(face, skin, pose2, arrayPal2)
            val written = MeshSkinner.skinFaceInto(face, skin, pose2, flatPal2, scratch)
            assertEquals(face.vertexCount, written)
            assertSame("positions scratch must be reused", posRef, scratch.positions)
            assertSame("normals scratch must be reused", nrmRef, scratch.normals)
            assertSame("normalMatrices scratch must be reused", nrmMatRef, scratch.normalMatrices)
            for (i in 0 until face.vertexCount * 3) {
                assertEquals(expected.positions[i].toBits(), scratch.positions[i].toBits())
                assertEquals(expected.normals[i].toBits(), scratch.normals[i].toBits())
            }
        }
    }
}
