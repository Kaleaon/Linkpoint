package app.linkpoint.core.scene

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TexturePixelFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

class PlanarUvAndLegacySurfaceTest {
    private fun faceApp(
        texGen: Int = FaceAppearance.TEX_GEN_DEFAULT,
        shininess: Int = 0,
        bumpiness: Int = 0,
    ) = FaceAppearance(
        textureId = FaceAppearance.NULL_ID,
        color = floatArrayOf(1f, 1f, 1f, 1f),
        repeatU = 1f,
        repeatV = 1f,
        glow = 0f,
        bumpiness = bumpiness,
        shininess = shininess,
        texGen = texGen,
    )

    @Test
    fun planarBasisIsOrthonormalAndRightHandedAcrossPositiveAndNegativeBoxNormals() {
        val normals = listOf(
            floatArrayOf(1f, 0f, 0f),
            floatArrayOf(-1f, 0f, 0f),
            floatArrayOf(0f, 1f, 0f),
            floatArrayOf(0f, -1f, 0f),
            floatArrayOf(0f, 0f, 1f),
            floatArrayOf(0f, 0f, -1f),
        )
        val basis = FloatArray(6)
        for (n in normals) {
            PlanarUvProjector.computePlanarBasis(n[0], n[1], n[2], 4f, 2f, 3f, basis)
            val ux = basis[0]
            val uy = basis[1]
            val uz = basis[2]
            val vx = basis[3]
            val vy = basis[4]
            val vz = basis[5]

            // Unit length
            assertEquals(1f, sqrt(ux * ux + uy * uy + uz * uz), 1e-5f)
            assertEquals(1f, sqrt(vx * vx + vy * vy + vz * vz), 1e-5f)
            // Orthogonal to each other and to N
            assertEquals(0f, ux * vx + uy * vy + uz * vz, 1e-5f)
            assertEquals(0f, ux * n[0] + uy * n[1] + uz * n[2], 1e-5f)
            assertEquals(0f, vx * n[0] + vy * n[1] + vz * n[2], 1e-5f)
            // Right-handed: U x V == N
            val cx = uy * vz - uz * vy
            val cy = uz * vx - ux * vz
            val cz = ux * vy - uy * vx
            assertEquals(n[0], cx, 1e-5f)
            assertEquals(n[1], cy, 1e-5f)
            assertEquals(n[2], cz, 1e-5f)
        }
    }

    @Test
    fun planarBoxMaintainsConstantTexelDensityUnderNonUniformScale() {
        val boxFaces = PrimVolume.build(PrimParams()).faces
        assertTrue("Box should have 6 faces", boxFaces.size == 6)

        val smallScale = Vec3(0.5f, 0.5f, 0.5f)
        val stretchedScale = Vec3(4.0f, 2.0f, 1.5f)

        val planarEntry = TextureEntry(faceApp(texGen = FaceAppearance.TEX_GEN_PLANAR), emptyMap())
        val smallProjected = PlanarUvProjector.applyIfNeeded(boxFaces, smallScale, planarEntry)
        val stretchedProjected = PlanarUvProjector.applyIfNeeded(boxFaces, stretchedScale, planarEntry)

        // Default 0.5m box with PLANAR_UV_SCALE=2.0 spans [0, 1] on every face.
        for (face in smallProjected) {
            var minU = Float.MAX_VALUE
            var maxU = -Float.MAX_VALUE
            var minV = Float.MAX_VALUE
            var maxV = -Float.MAX_VALUE
            for (i in 0 until face.vertexCount) {
                val u = face.uvs[i * 2]
                val v = face.uvs[i * 2 + 1]
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            assertEquals(1.0f, maxU - minU, 1e-4f)
            assertEquals(1.0f, maxV - minV, 1e-4f)
            assertEquals(0.5f, (minU + maxU) * 0.5f, 1e-4f)
            assertEquals(0.5f, (minV + maxV) * 0.5f, 1e-4f)
        }

        // Stretched 4m x 2m x 1.5m box: UV span scales proportionally with each face's physical meters.
        for (face in stretchedProjected) {
            val nx = face.normals[0]
            val ny = face.normals[1]
            val nz = face.normals[2]
            var minU = Float.MAX_VALUE
            var maxU = -Float.MAX_VALUE
            var minV = Float.MAX_VALUE
            var maxV = -Float.MAX_VALUE
            for (i in 0 until face.vertexCount) {
                val u = face.uvs[i * 2]
                val v = face.uvs[i * 2 + 1]
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            val expectedSpanU: Float
            val expectedSpanV: Float
            when {
                abs(nz) > 0.9f -> {
                    expectedSpanU = stretchedScale.x * PlanarUvProjector.PLANAR_UV_SCALE
                    expectedSpanV = stretchedScale.y * PlanarUvProjector.PLANAR_UV_SCALE
                }

                abs(nx) > 0.9f -> {
                    expectedSpanU = stretchedScale.y * PlanarUvProjector.PLANAR_UV_SCALE
                    expectedSpanV = stretchedScale.z * PlanarUvProjector.PLANAR_UV_SCALE
                }

                else -> {
                    expectedSpanU = stretchedScale.x * PlanarUvProjector.PLANAR_UV_SCALE
                    expectedSpanV = stretchedScale.z * PlanarUvProjector.PLANAR_UV_SCALE
                }
            }
            assertEquals("face ${face.faceIndex} U span", expectedSpanU, maxU - minU, 1e-3f)
            assertEquals("face ${face.faceIndex} V span", expectedSpanV, maxV - minV, 1e-3f)
        }
    }

    @Test
    fun planarCylinderProjectsSideAndCapsFiniteAndScaled() {
        val cylParams = PrimParams(profileCurve = 0x00, pathCurve = 16)
        val cylFaces = PrimVolume.build(cylParams, detail = 24).faces
        assertTrue(cylFaces.size >= 3)

        val scale = Vec3(3.0f, 1.5f, 2.5f)
        val planarEntry = TextureEntry(faceApp(texGen = FaceAppearance.TEX_GEN_PLANAR), emptyMap())
        val projected = PlanarUvProjector.applyIfNeeded(cylFaces, scale, planarEntry)

        for (face in projected) {
            for (i in 0 until face.vertexCount) {
                val u = face.uvs[i * 2]
                val v = face.uvs[i * 2 + 1]
                assertTrue("u finite", u.isFinite())
                assertTrue("v finite", v.isFinite())
            }
        }

        // Top/bottom caps span X (3m * 2 = 6) and Y (1.5m * 2 = 3).
        val topCap = projected.first { it.normals.size >= 3 && it.normals[2] > 0.9f }
        var minU = Float.MAX_VALUE
        var maxU = -Float.MAX_VALUE
        var minV = Float.MAX_VALUE
        var maxV = -Float.MAX_VALUE
        for (i in 0 until topCap.vertexCount) {
            val u = topCap.uvs[i * 2]
            val v = topCap.uvs[i * 2 + 1]
            if (u < minU) minU = u
            if (u > maxU) maxU = u
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }
        assertEquals(6.0f, maxU - minU, 0.1f)
        assertEquals(3.0f, maxV - minV, 0.1f)

        // Cylinder side V spans Z height (2.5m * 2 = 5.0).
        val side = projected.first { it.normals.size >= 3 && abs(it.normals[2]) < 0.1f }
        var sideMinV = Float.MAX_VALUE
        var sideMaxV = -Float.MAX_VALUE
        for (i in 0 until side.vertexCount) {
            val v = side.uvs[i * 2 + 1]
            if (v < sideMinV) sideMinV = v
            if (v > sideMaxV) sideMaxV = v
        }
        assertEquals(5.0f, sideMaxV - sideMinV, 1e-3f)
    }

    @Test
    fun planarApplyIfNeededIsZeroAllocationNoOpForDefaultMappingAndSelectivePerFace() {
        val boxFaces = PrimVolume.build(PrimParams()).faces
        val defaultEntry = TextureEntry(faceApp(texGen = FaceAppearance.TEX_GEN_DEFAULT), emptyMap())
        assertSame(boxFaces, PlanarUvProjector.applyIfNeeded(boxFaces, Vec3(2f, 3f, 4f), defaultEntry))
        assertNull(PlanarUvProjector.cacheKey(defaultEntry, Vec3(2f, 3f, 4f)))

        // Only face 1 planar -> face 0 stays identical reference, face 1 gets projected UVs.
        val mixedEntry = defaultEntry.withFace(1, faceApp(texGen = FaceAppearance.TEX_GEN_PLANAR))
        val mixed = PlanarUvProjector.applyIfNeeded(boxFaces, Vec3(4f, 2f, 2f), mixedEntry)
        assertSame(boxFaces[0], mixed[0])
        assertTrue(mixed[1] !== boxFaces[1])

        // Cache key changes when scale or planar face assignment changes.
        val keyA = PlanarUvProjector.cacheKey(mixedEntry, Vec3(4f, 2f, 2f))
        val keyB = PlanarUvProjector.cacheKey(mixedEntry, Vec3(5f, 2f, 2f))
        val keyC = PlanarUvProjector.cacheKey(
            defaultEntry.withFace(2, faceApp(texGen = FaceAppearance.TEX_GEN_PLANAR)),
            Vec3(4f, 2f, 2f),
        )
        assertNotNull(keyA)
        assertNotEquals(keyA, keyB)
        assertNotEquals(keyA, keyC)
    }

    @Test
    fun mixedPlanarAndDefaultMultiFaceMeshProjectsOnlyPlanarFaces() {
        fun quadFace(faceIndex: Int, nx: Float, ny: Float, nz: Float) = MeshFace(
            faceIndex = faceIndex,
            positions = floatArrayOf(
                -0.5f, -0.5f, 0.5f,
                0.5f, -0.5f, 0.5f,
                0.5f, 0.5f, 0.5f,
                -0.5f, 0.5f, 0.5f,
            ),
            normals = floatArrayOf(
                nx, ny, nz,
                nx, ny, nz,
                nx, ny, nz,
                nx, ny, nz,
            ),
            uvs = floatArrayOf(0.25f, 0.25f, 0.75f, 0.25f, 0.75f, 0.75f, 0.25f, 0.75f),
            indices = intArrayOf(0, 1, 2, 0, 2, 3),
        )

        val meshFaces = listOf(
            quadFace(faceIndex = 0, nx = 0f, ny = 0f, nz = 1f),
            quadFace(faceIndex = 1, nx = 0f, ny = 0f, nz = 1f),
            quadFace(faceIndex = 2, nx = 0f, ny = 0f, nz = 1f),
        )
        val scale = Vec3(3f, 2f, 1f)

        // Default = TEX_GEN_DEFAULT, explicit faces 0 and 2 = TEX_GEN_PLANAR -> face 1 untouched.
        val defaultWithPlanarOverrides = TextureEntry(faceApp(texGen = FaceAppearance.TEX_GEN_DEFAULT), emptyMap())
            .withFace(0, faceApp(texGen = FaceAppearance.TEX_GEN_PLANAR))
            .withFace(2, faceApp(texGen = FaceAppearance.TEX_GEN_PLANAR))
        val projectedA = PlanarUvProjector.applyIfNeeded(meshFaces, scale, defaultWithPlanarOverrides)
        assertTrue(projectedA[0] !== meshFaces[0])
        assertSame(meshFaces[1], projectedA[1])
        assertTrue(projectedA[2] !== meshFaces[2])
        assertEquals(6f, projectedA[0].uvs[2] - projectedA[0].uvs[0], 1e-4f)
        assertEquals(4f, projectedA[2].uvs[5] - projectedA[2].uvs[1], 1e-4f)

        // Default = TEX_GEN_PLANAR, explicit face 1 = TEX_GEN_DEFAULT -> face 1 untouched, faces 0 and 2 projected.
        val planarWithDefaultOverride = TextureEntry(faceApp(texGen = FaceAppearance.TEX_GEN_PLANAR), emptyMap())
            .withFace(1, faceApp(texGen = FaceAppearance.TEX_GEN_DEFAULT))
        val projectedB = PlanarUvProjector.applyIfNeeded(meshFaces, scale, planarWithDefaultOverride)
        assertTrue(projectedB[0] !== meshFaces[0])
        assertSame(meshFaces[1], projectedB[1])
        assertTrue(projectedB[2] !== meshFaces[2])

        // Cache keys distinguish defaultPlanar + explicit overrides even for the same scale.
        assertNotEquals(
            PlanarUvProjector.cacheKey(defaultWithPlanarOverrides, scale),
            PlanarUvProjector.cacheKey(planarWithDefaultOverride, scale),
        )
    }

    @Test
    fun textureEntryTransformAppliesRepeatOffsetAndRotationOnPlanarUv() {
        val out = FloatArray(2)
        // Planar UV (1.5, 0.5) is +1.0 in U from center (0.5, 0.5).
        // Rotate +90 deg -> (0, +1), scale by (2, 3) -> (0, 3), + (0.5, 0.5) + offset (0.1, -0.2) -> (0.6, 3.3).
        PlanarUvProjector.applyTextureEntryTransform(
            u = 1.5f,
            v = 0.5f,
            repeatU = 2f,
            repeatV = 3f,
            offsetU = 0.1f,
            offsetV = -0.2f,
            rotation = (PI / 2.0).toFloat(),
            outUv = out,
        )
        assertEquals(0.6f, out[0], 1e-5f)
        assertEquals(3.3f, out[1], 1e-5f)
    }

    @Test
    fun legacyShininessMapsMonotonicallyToBoundedDielectricRoughness() {
        val r0 = LegacySurfaceMaterial.roughnessForShininess(LegacySurfaceMaterial.SHININESS_NONE)
        val r1 = LegacySurfaceMaterial.roughnessForShininess(LegacySurfaceMaterial.SHININESS_LOW)
        val r2 = LegacySurfaceMaterial.roughnessForShininess(LegacySurfaceMaterial.SHININESS_MEDIUM)
        val r3 = LegacySurfaceMaterial.roughnessForShininess(LegacySurfaceMaterial.SHININESS_HIGH)

        assertEquals(0.85f, r0, 1e-6f)
        assertTrue("r0 > r1 > r2 > r3", r0 > r1 && r1 > r2 && r2 > r3)
        assertTrue("bounded above minimum", r3 >= LegacyMaterial.MIN_DIELECTRIC_ROUGHNESS)
        assertTrue("bounded at most 1.0", r0 <= 1.0f)

        // Masking high bits works identically to TEM_SHINY_MASK.
        assertEquals(r2, LegacySurfaceMaterial.roughnessForShininess(0xFE), 1e-6f)
        assertNull(LegacySurfaceMaterial.toDielectricPbr(LegacySurfaceMaterial.SHININESS_NONE))
        val pbrHigh = LegacySurfaceMaterial.toDielectricPbr(LegacySurfaceMaterial.SHININESS_HIGH)
        assertNotNull(pbrHigh)
        assertEquals(0f, pbrHigh!!.metallic, 1e-6f)
        assertEquals(r3, pbrHigh.roughness, 1e-6f)
    }

    @Test
    fun all15ProceduralBumpPresetsGenerateValidDistinctNormalMaps() {
        assertNull(LegacySurfaceMaterial.generateProceduralBumpNormalMap(LegacySurfaceMaterial.BUMP_NONE))
        assertNull(LegacySurfaceMaterial.generateProceduralBumpNormalMap(LegacySurfaceMaterial.BUMP_BRIGHTNESS))
        assertNull(LegacySurfaceMaterial.generateProceduralBumpNormalMap(LegacySurfaceMaterial.BUMP_DARKNESS))
        assertNull(LegacySurfaceMaterial.generateProceduralBumpNormalMap(18))

        val hashes = HashSet<Int>()
        for (preset in LegacySurfaceMaterial.BUMP_WOODGRAIN..LegacySurfaceMaterial.BUMP_WEAVE) {
            assertTrue(LegacySurfaceMaterial.isProceduralBump(preset))
            assertTrue(LegacySurfaceMaterial.isSupportedBump(preset))
            val tex = LegacySurfaceMaterial.generateProceduralBumpNormalMap(preset, size = 32)
            assertNotNull("preset $preset should generate normal map", tex)
            assertEquals(32, tex!!.width)
            assertEquals(32, tex.height)
            assertEquals(TexturePixelFormat.RGBA8, tex.pixelFormat)
            val bytes = tex.levels[0]
            assertEquals(32 * 32 * 4, bytes.size)

            var nonFlatCount = 0
            for (i in 0 until 32 * 32) {
                val r = (bytes[i * 4].toInt() and 0xFF) / 255f * 2f - 1f
                val g = (bytes[i * 4 + 1].toInt() and 0xFF) / 255f * 2f - 1f
                val b = (bytes[i * 4 + 2].toInt() and 0xFF) / 255f * 2f - 1f
                val a = bytes[i * 4 + 3].toInt() and 0xFF
                assertEquals(255, a)
                assertTrue("preset $preset z > 0", b > 0f)
                val len = sqrt(r * r + g * g + b * b)
                assertEquals("preset $preset unit normal", 1f, len, 0.04f)
                if (abs(r) > 0.03f || abs(g) > 0.03f) nonFlatCount++
            }
            assertTrue("preset $preset must have visible normal relief", nonFlatCount > 100)
            val _ = hashes.add(bytes.contentHashCode())
        }
        assertEquals("all 15 presets should be distinct", 15, hashes.size)
    }

    @Test
    fun luminanceBumpBrightnessAndDarknessProduceInvertedNormalSlopes() {
        val w = 16
        val h = 16
        val pixels = ByteArray(w * h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val lum = if (x in 4..11) 240 else 20
                val off = (y * w + x) * 4
                pixels[off] = lum.toByte()
                pixels[off + 1] = lum.toByte()
                pixels[off + 2] = lum.toByte()
                pixels[off + 3] = 0xFF.toByte()
            }
        }
        val diffuse = TextureData(
            width = w,
            height = h,
            levels = listOf(pixels),
            hasAlpha = false,
            isFullyTransparent = false,
            pixelFormat = TexturePixelFormat.RGBA8,
            isTopDown = true,
        )

        val brightNorm = LegacySurfaceMaterial.generateLuminanceBumpNormalMap(diffuse, invert = false)
        val darkNorm = LegacySurfaceMaterial.generateLuminanceBumpNormalMap(diffuse, invert = true)
        assertNotNull(brightNorm)
        assertNotNull(darkNorm)
        assertTrue(brightNorm!!.isTopDown)
        assertTrue(darkNorm!!.isTopDown)

        // At the rising step edge x=4, BRIGHTNESS slopes left (nx < 0 -> R < 128) while DARKNESS slopes right (nx > 0 -> R > 128).
        val edgeOff = (8 * w + 4) * 4
        val brightR = brightNorm.levels[0][edgeOff].toInt() and 0xFF
        val darkR = darkNorm.levels[0][edgeOff].toInt() and 0xFF
        assertTrue("BRIGHTNESS rising edge R=$brightR should be < 120", brightR < 120)
        assertTrue("DARKNESS rising edge R=$darkR should be > 135", darkR > 135)
        assertFalse(LegacySurfaceMaterial.isProceduralBump(LegacySurfaceMaterial.BUMP_BRIGHTNESS))
        assertTrue(LegacySurfaceMaterial.isLuminanceBump(LegacySurfaceMaterial.BUMP_BRIGHTNESS))
        assertTrue(LegacySurfaceMaterial.isLuminanceBump(LegacySurfaceMaterial.BUMP_DARKNESS))
    }
}
