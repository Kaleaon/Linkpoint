package app.linkpoint.core

import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.composeTrsMatrix
import app.linkpoint.core.scene.computeSmoothNormals
import app.linkpoint.core.scene.normalizeVec3Array
import app.linkpoint.core.scene.smoothstep
import kotlin.math.PI
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class MathTest {

    @Test
    fun vec3NormalizedRespectsDefaultAndCustomEpsilonAndFallback() {
        val v = Vec3(3f, 4f, 0f).normalized()
        assertEquals(0.6f, v.x, 1e-6f)
        assertEquals(0.8f, v.y, 1e-6f)
        assertEquals(0f, v.z, 1e-6f)

        // Default fallback is +Z with 1e-12f epsilon.
        assertEquals(Vec3(0f, 0f, 1f), Vec3.ZERO.normalized())
        assertEquals(Vec3(0f, 0f, 1f), Vec3(1e-13f, 0f, 0f).normalized())

        // Custom epsilon and fallback (+X).
        val tiny = Vec3(5e-7f, 0f, 0f)
        assertEquals(Vec3(1f, 0f, 0f), tiny.normalized(eps = 1e-6f, fallback = Vec3(1f, 0f, 0f)))
        assertEquals(Vec3(0f, -1f, 0f), Vec3(5e-6f, 0f, 0f).normalized(eps = 1e-5f, fallback = Vec3(0f, -1f, 0f)))
    }

    @Test
    fun quatNormalizedHandlesNonUnitAndNearZero() {
        val scaled = Quat(0f, 0f, 3f, 4f).normalized()
        assertEquals(0f, scaled.x, 1e-6f)
        assertEquals(0f, scaled.y, 1e-6f)
        assertEquals(0.6f, scaled.z, 1e-6f)
        assertEquals(0.8f, scaled.w, 1e-6f)

        // Near-zero falls back to Quat.IDENTITY by default.
        assertEquals(Quat.IDENTITY, Quat(0f, 0f, 0f, 0f).normalized())
        assertEquals(Quat.IDENTITY, Quat(1e-7f, 0f, 0f, 0f).normalized())

        // Custom fallback and epsilon.
        val customFallback = Quat(1f, 0f, 0f, 0f)
        assertEquals(customFallback, Quat(1e-4f, 0f, 0f, 0f).normalized(eps = 1e-3f, fallback = customFallback))
    }

    @Test
    fun quatSlerpHandlesMidpointHemisphereFlipAndSmallAngles() {
        val a = Quat.IDENTITY
        val b = Quat.aroundZ((PI / 2.0).toFloat())
        val mid = Quat.slerp(a, b, 0.5f)
        val expectedMid = Quat.aroundZ((PI / 4.0).toFloat())
        assertEquals(expectedMid.x, mid.x, 1e-5f)
        assertEquals(expectedMid.y, mid.y, 1e-5f)
        assertEquals(expectedMid.z, mid.z, 1e-5f)
        assertEquals(expectedMid.w, mid.w, 1e-5f)

        // Negated target represents the same orientation; slerp must take shortest path.
        val negatedB = Quat(-b.x, -b.y, -b.z, -b.w)
        val midNeg = Quat.slerp(a, negatedB, 0.5f)
        assertEquals(1f, kotlin.math.abs(midNeg.dot(expectedMid)), 1e-5f)

        // Near-identical quaternions take the nlerp path cleanly and stay unit-length.
        val tiny = Quat.aroundZ(1e-4f)
        val nearMid = Quat.slerp(a, tiny, 0.5f)
        assertEquals(1f, sqrt(nearMid.dot(nearMid)), 1e-6f)
    }

    @Test
    fun quatStepAngularVelocityAdvancesAndPreservesUnitLength() {
        var q = Quat.IDENTITY
        val omega = Vec3(0f, 0f, (PI / 2.0).toFloat()) // 90 deg/s around +Z
        repeat(100) {
            q = q.stepAngularVelocity(omega, 0.01f)
            assertEquals(1f, sqrt(q.dot(q)), 1e-5f)
        }
        val expected = Quat.aroundZ((PI / 2.0).toFloat())
        assertEquals(1f, kotlin.math.abs(q.dot(expected)), 1e-4f)

        // Zero dt or zero omega keeps orientation unchanged.
        assertEquals(1f, kotlin.math.abs(expected.stepAngularVelocity(Vec3.ZERO, 0.5f).dot(expected)), 1e-6f)
        assertEquals(1f, kotlin.math.abs(expected.stepAngularVelocity(omega, 0f).dot(expected)), 1e-6f)
    }

    @Test
    fun smoothstepEvaluatesCurveAndEqualEdgeGuard() {
        assertEquals(0f, smoothstep(0f, 1f, -0.5f), 1e-6f)
        assertEquals(0f, smoothstep(0f, 1f, 0f), 1e-6f)
        assertEquals(0.5f, smoothstep(0f, 1f, 0.5f), 1e-6f)
        assertEquals(1f, smoothstep(0f, 1f, 1f), 1e-6f)
        assertEquals(1f, smoothstep(0f, 1f, 2f), 1e-6f)

        // Quarter-point: t = 0.25 -> 0.0625 * (3 - 0.5) = 0.15625
        assertEquals(0.15625f, smoothstep(2f, 6f, 3f), 1e-6f)

        // Equal-edge guard: no NaN/Inf.
        assertEquals(0f, smoothstep(0.5f, 0.5f, 0.49f), 1e-6f)
        assertEquals(1f, smoothstep(0.5f, 0.5f, 0.5f), 1e-6f)
        assertEquals(1f, smoothstep(0.5f, 0.5f, 0.51f), 1e-6f)
    }

    @Test
    fun composeTrsMatrixMatchesColumnMajorTranslationRotationScale() {
        val pos = Vec3(10f, 20f, 30f)
        val rot = Quat.aroundZ((PI / 2.0).toFloat())
        val out = FloatArray(16)

        val returned = composeTrsMatrix(pos, rot, 2f, 3f, 4f, out)
        assertSame(out, returned)

        // 90° around Z maps +X -> +Y, +Y -> -X, +Z -> +Z, scaled by (2, 3, 4) and translated by (10, 20, 30).
        val expected = floatArrayOf(
            0f, 2f, 0f, 0f,
            -3f, 0f, 0f, 0f,
            0f, 0f, 4f, 0f,
            10f, 20f, 30f, 1f,
        )
        assertArrayEquals(expected, out, 1e-5f)

        // Scalar overload produces identical result.
        val scalar = composeTrsMatrix(pos.x, pos.y, pos.z, rot.x, rot.y, rot.z, rot.w, 2f, 3f, 4f)
        assertArrayEquals(expected, scalar, 1e-5f)

        // Uniform scale overload.
        val uniform = composeTrsMatrix(Vec3(1f, 2f, 3f), Quat.IDENTITY, 5f)
        assertArrayEquals(
            floatArrayOf(
                5f, 0f, 0f, 0f,
                0f, 5f, 0f, 0f,
                0f, 0f, 5f, 0f,
                1f, 2f, 3f, 1f,
            ),
            uniform,
            1e-6f,
        )
    }

    @Test
    fun normalizeVec3ArrayNormalizesInPlaceAndAppliesFallback() {
        val arr = floatArrayOf(
            3f, 4f, 0f,
            0f, 0f, 0f,
            1f, 1f, 1f,
        )
        val ret = normalizeVec3Array(arr, eps = 1e-6f, fallback = Vec3(0f, 1f, 0f))
        assertSame(arr, ret)
        val invSqrt3 = 1f / sqrt(3f)
        assertArrayEquals(
            floatArrayOf(
                0.6f, 0.8f, 0f,
                0f, 1f, 0f,
                invSqrt3, invSqrt3, invSqrt3,
            ),
            arr,
            1e-6f,
        )
    }

    @Test
    fun computeSmoothNormalsHandlesValidTrianglesOutOfBoundsAndFallbacks() {
        // Two triangles sharing an edge in the XY plane -> +Z normals; vertex 4 is unused (degenerate).
        val positions = floatArrayOf(
            0f, 0f, 0f,
            1f, 0f, 0f,
            0f, 1f, 0f,
            1f, 1f, 0f,
            5f, 5f, 5f,
        )
        val indices = intArrayOf(
            0, 1, 2,
            1, 3, 2,
            0, 99, 1, // out-of-bounds index safely skipped
            -1, 0, 1, // negative index safely skipped
        )

        val defaultNormals = computeSmoothNormals(positions, indices)
        assertEquals(positions.size, defaultNormals.size)
        for (v in 0 until 4) {
            assertEquals(0f, defaultNormals[v * 3], 1e-6f)
            assertEquals(0f, defaultNormals[v * 3 + 1], 1e-6f)
            assertEquals(1f, defaultNormals[v * 3 + 2], 1e-6f)
        }
        // Vertex 4 has no valid incident triangles -> default +Z fallback.
        assertEquals(0f, defaultNormals[12], 1e-6f)
        assertEquals(0f, defaultNormals[13], 1e-6f)
        assertEquals(1f, defaultNormals[14], 1e-6f)

        // Custom +Y fallback (as used by ColladaToGltfConverter).
        val yFallback = computeSmoothNormals(positions, indices, fallback = Vec3(0f, 1f, 0f))
        assertEquals(0f, yFallback[12], 1e-6f)
        assertEquals(1f, yFallback[13], 1e-6f)
        assertEquals(0f, yFallback[14], 1e-6f)

        // fallbackNormals (as used by DynamicPrimEffects) normalizes the fallback normal for degenerate vertices.
        val prevNormals = FloatArray(15)
        prevNormals[12] = 0f
        prevNormals[13] = 3f
        prevNormals[14] = 4f
        val withPrev = computeSmoothNormals(positions, indices, fallbackNormals = prevNormals)
        assertEquals(0f, withPrev[12], 1e-6f)
        assertEquals(0.6f, withPrev[13], 1e-6f)
        assertEquals(0.8f, withPrev[14], 1e-6f)
    }

    @Test
    fun quatEulerDegreesRoundTripsAndPackedXyzEnforcesNonNegativeW() {
        val cases = listOf(
            Vec3(0f, 0f, 0f),
            Vec3(0f, 0f, 45f),
            Vec3(30f, -20f, 60f),
            Vec3(-45f, 35f, -120f),
            Vec3(90f, 0f, 0f),
            Vec3(0f, 45f, 90f),
        )
        for (deg in cases) {
            val q = Quat.fromEulerDegrees(deg)
            val roundTripped = q.toEulerDegrees()
            assertEquals("X mismatch for $deg", deg.x, roundTripped.x, 1e-3f)
            assertEquals("Y mismatch for $deg", deg.y, roundTripped.y, 1e-3f)
            assertEquals("Z mismatch for $deg", deg.z, roundTripped.z, 1e-3f)

            // Verify packed XYZ reconstructs the exact same rotation via Quat.fromPacked (w >= 0).
            val packed = q.toPackedXyz()
            val unpacked = Quat.fromPacked(packed.x, packed.y, packed.z)
            assertEquals(true, unpacked.w >= 0f)
            val sampleVec = Vec3(1f, 2f, 3f)
            val rotatedOriginal = q.rotate(sampleVec)
            val rotatedUnpacked = unpacked.rotate(sampleVec)
            assertEquals(rotatedOriginal.x, rotatedUnpacked.x, 1e-4f)
            assertEquals(rotatedOriginal.y, rotatedUnpacked.y, 1e-4f)
            assertEquals(rotatedOriginal.z, rotatedUnpacked.z, 1e-4f)
        }

        // Negative w quaternion (e.g., 270 deg around Z has cos(135 deg) < 0) must negate XYZ when packed.
        val negW = Quat(0f, 0f, 0.70710677f, -0.70710677f)
        val packedNeg = negW.toPackedXyz()
        assertEquals(-0.70710677f, packedNeg.z, 1e-5f)
        val reconstructed = Quat.fromPacked(packedNeg.x, packedNeg.y, packedNeg.z)
        assertEquals(0.70710677f, reconstructed.w, 1e-5f)
        val v = Vec3(1f, 0f, 0f)
        assertEquals(negW.rotate(v).x, reconstructed.rotate(v).x, 1e-4f)
        assertEquals(negW.rotate(v).y, reconstructed.rotate(v).y, 1e-4f)
        assertEquals(negW.rotate(v).z, reconstructed.rotate(v).z, 1e-4f)
    }
}
