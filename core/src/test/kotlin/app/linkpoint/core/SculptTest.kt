package app.linkpoint.core

import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.Sculpt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class SculptTest {
    private fun encodeMap(width: Int, height: Int, sample: (col: Int, rowFromBottom: Int) -> Triple<Float, Float, Float>): J2kImage {
        val data = ByteArray(width * height * 3)
        for (imageRow in 0 until height) {
            val rowFromBottom = height - 1 - imageRow
            for (col in 0 until width) {
                val (x, y, z) = sample(col, rowFromBottom)
                val o = (imageRow * width + col) * 3
                data[o] = Math.round(((x + 0.5f).coerceIn(0f, 1f)) * 255f).toByte()
                data[o + 1] = Math.round(((y + 0.5f).coerceIn(0f, 1f)) * 255f).toByte()
                data[o + 2] = Math.round(((z + 0.5f).coerceIn(0f, 1f)) * 255f).toByte()
            }
        }
        return J2kImage(width, height, 3, data)
    }

    private fun sphereMap(size: Int, duplicateSeamX: Boolean): J2kImage = encodeMap(size, size) { col, row ->
        val v = row / (size - 1f)
        val u = if (duplicateSeamX) col / (size - 1f) else col / size.toFloat()
        val phi = (v * PI).toFloat()
        val theta = (u * 2.0 * PI).toFloat()
        Triple(0.5f * sin(phi) * cos(theta), 0.5f * sin(phi) * sin(theta), -0.5f * cos(phi))
    }

    private fun cylinderMap(size: Int, duplicateSeamX: Boolean): J2kImage = encodeMap(size, size) { col, row ->
        val v = row / (size - 1f)
        val u = if (duplicateSeamX) col / (size - 1f) else col / size.toFloat()
        val theta = (u * 2.0 * PI).toFloat()
        Triple(0.5f * cos(theta), 0.5f * sin(theta), v - 0.5f)
    }

    private fun planeMap(size: Int): J2kImage = encodeMap(size, size) { col, row ->
        Triple(col / (size - 1f) - 0.5f, row / (size - 1f) - 0.5f, 0f)
    }

    private fun torusMap(size: Int, duplicateSeamX: Boolean, duplicateSeamY: Boolean): J2kImage = encodeMap(size, size) { col, row ->
        val u = if (duplicateSeamX) col / (size - 1f) else col / size.toFloat()
        val v = if (duplicateSeamY) row / (size - 1f) else row / size.toFloat()
        val theta = (u * 2.0 * PI).toFloat()
        val phi = (v * 2.0 * PI).toFloat()
        val major = 0.34f
        val minor = 0.14f
        val ring = major + minor * cos(phi)
        Triple(ring * cos(theta), ring * sin(theta), minor * sin(phi))
    }

    private fun assertMonotonicTriangleUvs(face: MeshFace, maxStepU: Float, maxStepV: Float) {
        assertTrue(face.indices.isNotEmpty())
        var i = 0
        while (i + 2 < face.indices.size) {
            val a = face.indices[i]
            val b = face.indices[i + 1]
            val c = face.indices[i + 2]
            val uSpan = maxOf(face.uvs[a * 2], face.uvs[b * 2], face.uvs[c * 2]) -
                minOf(face.uvs[a * 2], face.uvs[b * 2], face.uvs[c * 2])
            val vSpan = maxOf(face.uvs[a * 2 + 1], face.uvs[b * 2 + 1], face.uvs[c * 2 + 1]) -
                minOf(face.uvs[a * 2 + 1], face.uvs[b * 2 + 1], face.uvs[c * 2 + 1])
            assertTrue("UV U jumped across seam: span=$uSpan > $maxStepU", uSpan <= maxStepU)
            assertTrue("UV V jumped across seam: span=$vSpan > $maxStepV", vSpan <= maxStepV)
            i += 3
        }
    }

    @Test fun sphereDuplicatesOpenSeamAndPreservesPreDuplicatedSeam() {
        val open = Sculpt.build(sphereMap(16, duplicateSeamX = false), 1)
        assertEquals(17 * 16, open.vertexCount)
        assertEquals(16 * 15 * 6, open.indices.size)
        assertMonotonicTriangleUvs(open, maxStepU = 1f / 16f + 1e-4f, maxStepV = 1f / 15f + 1e-4f)

        // Duplicated seam column is included in south and north pole normal averaging and stays finite.
        for (row in listOf(0, 15)) {
            val first = row * 17
            val nx0 = open.normals[first * 3]
            val ny0 = open.normals[first * 3 + 1]
            val nz0 = open.normals[first * 3 + 2]
            for (x in 0 until 17) {
                val idx = (first + x) * 3
                assertEquals(nx0, open.normals[idx], 1e-4f)
                assertEquals(ny0, open.normals[idx + 1], 1e-4f)
                assertEquals(nz0, open.normals[idx + 2], 1e-4f)
            }
            val expectedSign = if (row == 0) -1f else 1f
            assertTrue("pole normal should point outward (nz=$nz0)", nz0 * expectedSign > 0.9f)
        }
        assertTrue(open.normals.all { it.isFinite() })

        val closed = Sculpt.build(sphereMap(16, duplicateSeamX = true), 1)
        assertEquals(16 * 16, closed.vertexCount)
        assertEquals(15 * 15 * 6, closed.indices.size)
        assertMonotonicTriangleUvs(closed, maxStepU = 1f / 15f + 1e-4f, maxStepV = 1f / 15f + 1e-4f)
    }

    @Test fun cylinderAndPlaneSeamBehavior() {
        val openCyl = Sculpt.build(cylinderMap(16, duplicateSeamX = false), 4)
        assertEquals(17 * 16, openCyl.vertexCount)
        assertMonotonicTriangleUvs(openCyl, maxStepU = 1f / 16f + 1e-4f, maxStepV = 1f / 15f + 1e-4f)
        for (y in 0 until 16) {
            val left = y * 17
            val right = left + 16
            assertEquals(0f, openCyl.uvs[left * 2], 1e-6f)
            assertEquals(1f, openCyl.uvs[right * 2], 1e-6f)
            for (k in 0..2) {
                assertEquals(openCyl.positions[left * 3 + k], openCyl.positions[right * 3 + k], 1e-6f)
                assertEquals(openCyl.normals[left * 3 + k], openCyl.normals[right * 3 + k], 1e-4f)
            }
        }

        val closedCyl = Sculpt.build(cylinderMap(16, duplicateSeamX = true), 4)
        assertEquals(16 * 16, closedCyl.vertexCount)

        val plane = Sculpt.build(planeMap(16), 3)
        assertEquals(16 * 16, plane.vertexCount)
        assertEquals(15 * 15 * 6, plane.indices.size)
        assertMonotonicTriangleUvs(plane, maxStepU = 1f / 15f + 1e-4f, maxStepV = 1f / 15f + 1e-4f)
    }

    @Test fun torusDuplicatesOpenSeamsAndAveragesCoincidentNormals() {
        val openTorus = Sculpt.build(torusMap(16, duplicateSeamX = false, duplicateSeamY = false), 2)
        assertEquals(17 * 17, openTorus.vertexCount)
        assertEquals(16 * 16 * 6, openTorus.indices.size)
        assertMonotonicTriangleUvs(openTorus, maxStepU = 1f / 16f + 1e-4f, maxStepV = 1f / 16f + 1e-4f)

        // Coincident row 0 and row 16 share averaged normals, while ring 0 and ring 15 stay distinct.
        for (x in 0 until 17) {
            val bottom = x
            val top = 16 * 17 + x
            val prevRing = 15 * 17 + x
            for (k in 0..2) {
                assertEquals(openTorus.positions[bottom * 3 + k], openTorus.positions[top * 3 + k], 1e-6f)
                assertEquals(openTorus.normals[bottom * 3 + k], openTorus.normals[top * 3 + k], 1e-4f)
            }
            val dotWithPrev = openTorus.normals[bottom * 3] * openTorus.normals[prevRing * 3] +
                openTorus.normals[bottom * 3 + 1] * openTorus.normals[prevRing * 3 + 1] +
                openTorus.normals[bottom * 3 + 2] * openTorus.normals[prevRing * 3 + 2]
            assertTrue("adjacent non-coincident rings should not share identical normals (dot=$dotWithPrev)", dotWithPrev < 0.99f)
        }

        val closedTorus = Sculpt.build(torusMap(16, duplicateSeamX = true, duplicateSeamY = true), 2)
        assertEquals(16 * 16, closedTorus.vertexCount)
        assertEquals(15 * 15 * 6, closedTorus.indices.size)
        assertMonotonicTriangleUvs(closedTorus, maxStepU = 1f / 15f + 1e-4f, maxStepV = 1f / 15f + 1e-4f)
    }

    @Test fun mirrorAndInvertFlagCombinationsPreserveUvOrientationAndWinding() {
        // Asymmetric cylinder so horizontal UV orientation is unambiguous across all four flag combinations.
        val map = encodeMap(16, 16) { col, row ->
            val u = col / 16f
            val v = row / 15f
            val theta = (u * 2.0 * PI).toFloat()
            val radius = 0.35f + 0.1f * cos(theta)
            Triple(radius * cos(theta), radius * sin(theta), v - 0.5f)
        }
        val normal = Sculpt.build(map, 4)
        val inverted = Sculpt.build(map, 4 or 0x40)
        val mirrored = Sculpt.build(map, 4 or 0x80)
        val mirroredInverted = Sculpt.build(map, 4 or 0x80 or 0x40)

        assertEquals(normal.vertexCount, inverted.vertexCount)
        assertEquals(normal.vertexCount, mirrored.vertexCount)
        assertEquals(normal.vertexCount, mirroredInverted.vertexCount)

        // Invert keeps identical positions and UVs (no horizontal texture mirroring) and flips normals inward.
        for (i in 0 until normal.vertexCount) {
            assertEquals(normal.uvs[i * 2], inverted.uvs[i * 2], 1e-6f)
            assertEquals(normal.uvs[i * 2 + 1], inverted.uvs[i * 2 + 1], 1e-6f)
            assertEquals(normal.positions[i * 3], inverted.positions[i * 3], 1e-6f)
            assertEquals(normal.positions[i * 3 + 1], inverted.positions[i * 3 + 1], 1e-6f)
            assertEquals(normal.positions[i * 3 + 2], inverted.positions[i * 3 + 2], 1e-6f)
            assertEquals(-normal.normals[i * 3], inverted.normals[i * 3], 1e-4f)
            assertEquals(-normal.normals[i * 3 + 1], inverted.normals[i * 3 + 1], 1e-4f)
            assertEquals(-normal.normals[i * 3 + 2], inverted.normals[i * 3 + 2], 1e-4f)

            // Mirror negates X only and preserves forward UVs.
            assertEquals(normal.uvs[i * 2], mirrored.uvs[i * 2], 1e-6f)
            assertEquals(-normal.positions[i * 3], mirrored.positions[i * 3], 1e-6f)
            assertEquals(normal.positions[i * 3 + 1], mirrored.positions[i * 3 + 1], 1e-6f)
            assertEquals(normal.positions[i * 3 + 2], mirrored.positions[i * 3 + 2], 1e-6f)

            // Mirror + Invert matches mirrored positions and UVs with inverted normals.
            assertEquals(mirrored.positions[i * 3], mirroredInverted.positions[i * 3], 1e-6f)
            assertEquals(mirrored.positions[i * 3 + 1], mirroredInverted.positions[i * 3 + 1], 1e-6f)
            assertEquals(mirrored.positions[i * 3 + 2], mirroredInverted.positions[i * 3 + 2], 1e-6f)
            assertEquals(-mirrored.normals[i * 3], mirroredInverted.normals[i * 3], 1e-4f)
            assertEquals(-mirrored.normals[i * 3 + 1], mirroredInverted.normals[i * 3 + 1], 1e-4f)
            assertEquals(-mirrored.normals[i * 3 + 2], mirroredInverted.normals[i * 3 + 2], 1e-4f)
        }

        fun radialDotMean(face: MeshFace): Float {
            var sum = 0f
            for (i in 0 until face.vertexCount) {
                val x = face.positions[i * 3]
                val y = face.positions[i * 3 + 1]
                val r = sqrt(x * x + y * y)
                sum += (x * face.normals[i * 3] + y * face.normals[i * 3 + 1]) / r
            }
            return sum / face.vertexCount
        }

        assertTrue("normal should face outward", radialDotMean(normal) > 0.8f)
        assertTrue("invert should face inward", radialDotMean(inverted) < -0.8f)
        assertTrue("mirror should face outward", radialDotMean(mirrored) > 0.8f)
        assertTrue("mirror+invert should face inward", radialDotMean(mirroredInverted) < -0.8f)
    }

    @Test fun maxGridStepsPreserveSeamsFlagsAndReduceTriangles() {
        val gridSizes = listOf(6, 8, 16, 32)
        val sphere = sphereMap(32, duplicateSeamX = false)
        val torus = torusMap(32, duplicateSeamX = false, duplicateSeamY = false)
        val cylinder = cylinderMap(32, duplicateSeamX = false)
        val plane = planeMap(32)

        var prevSphereTris = 0
        for (g in gridSizes) {
            val sf = Sculpt.build(sphere, 1, maxGrid = g)
            assertEquals((g + 1) * g, sf.vertexCount)
            assertEquals(g * (g - 1) * 6, sf.indices.size)
            assertTrue(sf.normals.all { it.isFinite() })
            assertMonotonicTriangleUvs(sf, maxStepU = 1f / g + 1e-4f, maxStepV = 1f / (g - 1f) + 1e-4f)
            assertTrue("sphere triangles must grow with maxGrid", sf.indices.size / 3 > prevSphereTris)
            prevSphereTris = sf.indices.size / 3

            val tf = Sculpt.build(torus, 2, maxGrid = g)
            assertEquals((g + 1) * (g + 1), tf.vertexCount)
            assertEquals(g * g * 6, tf.indices.size)
            assertMonotonicTriangleUvs(tf, maxStepU = 1f / g + 1e-4f, maxStepV = 1f / g + 1e-4f)

            val pf = Sculpt.build(plane, 3, maxGrid = g)
            assertEquals(g * g, pf.vertexCount)
            assertEquals((g - 1) * (g - 1) * 6, pf.indices.size)

            val cf = Sculpt.build(cylinder, 4, maxGrid = g)
            val cfInv = Sculpt.build(cylinder, 4 or 0x40, maxGrid = g)
            val cfMir = Sculpt.build(cylinder, 4 or 0x80, maxGrid = g)
            assertEquals(cf.vertexCount, cfInv.vertexCount)
            assertEquals(cf.vertexCount, cfMir.vertexCount)
            for (i in 0 until cf.vertexCount) {
                assertEquals(-cf.normals[i * 3], cfInv.normals[i * 3], 1e-4f)
                assertEquals(-cf.positions[i * 3], cfMir.positions[i * 3], 1e-6f)
            }
        }

        // Default maxGrid matches explicit maxGrid = 32.
        val defaultSphere = Sculpt.build(sphere, 1)
        val explicit32 = Sculpt.build(sphere, 1, maxGrid = 32)
        assertEquals(explicit32.vertexCount, defaultSphere.vertexCount)
        assertEquals(explicit32.indices.size, defaultSphere.indices.size)
    }
}
