package app.linkpoint.core

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.llsd.LlsdBinary
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.LlMesh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/**
 * Pure-JVM benchmark for [LlMesh.decode] on a deterministic synthetic multi-face
 * zlib-compressed rigged Second Life mesh asset.
 */
class LlMeshDecodeBenchmarkTest {

    private fun deflate(raw: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        try {
            deflater.setInput(raw)
            deflater.finish()
            val out = ByteArrayOutputStream(raw.size)
            val buf = ByteArray(4096)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun putU16Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun buildSyntheticRiggedMeshAsset(
        faceCount: Int = 4,
        gridSide: Int = 16,
        jointCount: Int = 16,
    ): ByteArray {
        val vertCount = gridSide * gridSide
        val triCount = (gridSide - 1) * (gridSide - 1) * 2
        val submeshes = List(faceCount) { faceIdx ->
            val positions = ByteArray(vertCount * 6)
            val normals = ByteArray(vertCount * 6)
            val uvs = ByteArray(vertCount * 4)
            val weights = ByteArrayOutputStream(vertCount * 7)

            for (y in 0 until gridSide) {
                for (x in 0 until gridSide) {
                    val v = y * gridSide + x
                    val u16X = (x * 65535) / (gridSide - 1)
                    val u16Y = (y * 65535) / (gridSide - 1)
                    val u16Z = (((x + y + faceIdx * 3) % gridSide) * 65535) / (gridSide - 1)
                    putU16Le(positions, v * 6, u16X)
                    putU16Le(positions, v * 6 + 2, u16Y)
                    putU16Le(positions, v * 6 + 4, u16Z)

                    // Outward normal pointing near +Z
                    putU16Le(normals, v * 6, 32768)
                    putU16Le(normals, v * 6 + 2, 32768)
                    putU16Le(normals, v * 6 + 4, 65535)

                    putU16Le(uvs, v * 4, u16X)
                    putU16Le(uvs, v * 4 + 2, u16Y)

                    // Two joint influences + 0xFF terminator
                    val j0 = (faceIdx * 4 + (x % 4)) % jointCount
                    val j1 = (j0 + 1) % jointCount
                    val w0 = 45875 // ~0.70
                    val w1 = 19660 // ~0.30
                    weights.write(j0)
                    weights.write(w0 and 0xFF)
                    weights.write((w0 ushr 8) and 0xFF)
                    weights.write(j1)
                    weights.write(w1 and 0xFF)
                    weights.write((w1 ushr 8) and 0xFF)
                    weights.write(0xFF)
                }
            }

            val tris = ByteArray(triCount * 6)
            var tOffset = 0
            for (y in 0 until gridSide - 1) {
                for (x in 0 until gridSide - 1) {
                    val v00 = y * gridSide + x
                    val v10 = v00 + 1
                    val v01 = v00 + gridSide
                    val v11 = v01 + 1
                    putU16Le(tris, tOffset, v00)
                    putU16Le(tris, tOffset + 2, v10)
                    putU16Le(tris, tOffset + 4, v11)
                    tOffset += 6
                    putU16Le(tris, tOffset, v00)
                    putU16Le(tris, tOffset + 2, v11)
                    putU16Le(tris, tOffset + 4, v01)
                    tOffset += 6
                }
            }

            mapOf(
                "Position" to positions,
                "PositionDomain" to mapOf(
                    "Min" to listOf(-1.0, -1.0, -1.0),
                    "Max" to listOf(1.0, 1.0, 1.0),
                ),
                "Normal" to normals,
                "TexCoord0" to uvs,
                "TexCoord0Domain" to mapOf(
                    "Min" to listOf(0.0, 0.0),
                    "Max" to listOf(1.0, 1.0),
                ),
                "TriangleList" to tris,
                "Weights" to weights.toByteArray(),
            )
        }

        val highLodBlock = deflate(LlsdBinary.encode(submeshes))

        val jointNames = AvatarRig.JOINTS.take(jointCount).map { it.name }
        val identity = listOf(
            1.0, 0.0, 0.0, 0.0,
            0.0, 1.0, 0.0, 0.0,
            0.0, 0.0, 1.0, 0.0,
            0.0, 0.0, 0.0, 1.0,
        )
        val invBind = List(jointCount) { idx ->
            listOf(
                1.0, 0.0, 0.0, 0.0,
                0.0, 1.0, 0.0, 0.0,
                0.0, 0.0, 1.0, 0.0,
                0.0, 0.0, -0.05 * idx, 1.0,
            )
        }
        val skinBlock = deflate(
            LlsdBinary.encode(
                mapOf(
                    "joint_names" to jointNames,
                    "bind_shape_matrix" to identity,
                    "inverse_bind_matrix" to invBind,
                ),
            ),
        )

        val header = LlsdBinary.encode(
            mapOf(
                "high_lod" to mapOf("offset" to 0, "size" to highLodBlock.size),
                "skin" to mapOf("offset" to highLodBlock.size, "size" to skinBlock.size),
            ),
            includeSentinel = true,
        )

        val out = ByteArrayOutputStream(header.size + highLodBlock.size + skinBlock.size)
        out.write(header)
        out.write(highLodBlock)
        out.write(skinBlock)
        return out.toByteArray()
    }

    @Test
    fun benchmarkLlMeshDecodeRiggedMultiFace() {
        val asset = buildSyntheticRiggedMeshAsset()

        val sanity = LlMesh.decode(asset)
        assertEquals("high_lod", sanity.lod)
        assertEquals(4, sanity.faces.size)
        assertTrue(sanity.hasSkin)
        assertNotNull(sanity.skin)
        assertEquals(16, sanity.skin!!.jointNames.size)

        val warmupIters = 10
        val samples = 15
        val decodesPerSample = 5

        repeat(warmupIters) {
            val decoded = LlMesh.decode(asset)
            assertEquals(4, decoded.faces.size)
        }

        val decodeSamplesNs = LongArray(samples)
        var vertexChecksum = 0
        for (s in 0 until samples) {
            val t0 = System.nanoTime()
            repeat(decodesPerSample) {
                val decoded = LlMesh.decode(asset)
                vertexChecksum += decoded.faces.sumOf { it.vertexCount }
            }
            decodeSamplesNs[s] = System.nanoTime() - t0
        }

        assertTrue("Expected positive vertex checksum", vertexChecksum > 0)

        BenchmarkReporter.recordNanos(
            suite = "LlMeshDecodeBenchmarkTest",
            metric = "decode_rigged_4face_5ops",
            samplesNanos = decodeSamplesNs,
            unit = "ms",
        )
    }
}
