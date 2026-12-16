package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.terrain.Heightmap
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class GeometryOrientationTest {
    @Test
    fun mirrorMaskEncodesNegativeAxes() {
        assertEquals(0, Geometry.mirrorMask(1f, 1f, 1f))
        assertEquals(1, Geometry.mirrorMask(-1f, 1f, 1f))
        assertEquals(2, Geometry.mirrorMask(1f, -2f, 1f))
        assertEquals(4, Geometry.mirrorMask(1f, 1f, -0.5f))
        assertEquals(3, Geometry.mirrorMask(-1f, -1f, 1f))
        assertEquals(7, Geometry.mirrorMask(-1f, -1f, -1f))
    }

    @Test
    fun mirrorFaceKeepsOutwardNormalsAndValidWindingForAllMaskCombinations() {
        val cube = PrimVolume.build(PrimParams())
        for (mask in 0..7) {
            for (face in cube.faces) {
                val mirrored = Geometry.mirrorFace(face, mask)
                var t = 0
                while (t + 2 < mirrored.indices.size) {
                    val a = mirrored.indices[t] * 3
                    val b = mirrored.indices[t + 1] * 3
                    val c = mirrored.indices[t + 2] * 3
                    val ux = mirrored.positions[b] - mirrored.positions[a]
                    val uy = mirrored.positions[b + 1] - mirrored.positions[a + 1]
                    val uz = mirrored.positions[b + 2] - mirrored.positions[a + 2]
                    val vx = mirrored.positions[c] - mirrored.positions[a]
                    val vy = mirrored.positions[c + 1] - mirrored.positions[a + 1]
                    val vz = mirrored.positions[c + 2] - mirrored.positions[a + 2]
                    val gx = uy * vz - uz * vy
                    val gy = uz * vx - ux * vz
                    val gz = ux * vy - uy * vx
                    if (gx * gx + gy * gy + gz * gz > 1e-10f) {
                        val dot = gx * mirrored.normals[a] + gy * mirrored.normals[a + 1] + gz * mirrored.normals[a + 2]
                        assertTrue("mask=$mask face=${face.faceIndex} geometric normal opposes vertex normal ($dot)", dot > 0f)
                        val outward = mirrored.positions[a] * mirrored.normals[a] +
                            mirrored.positions[a + 1] * mirrored.normals[a + 1] +
                            mirrored.positions[a + 2] * mirrored.normals[a + 2]
                        assertTrue("mask=$mask face=${face.faceIndex} vertex normal not outward ($outward)", outward > 0f)
                    }
                    t += 3
                }
            }
        }
    }

    private data class DecodedFrame(
        val tx: Float,
        val ty: Float,
        val tz: Float,
        val bx: Float,
        val by: Float,
        val bz: Float,
        val nx: Float,
        val ny: Float,
        val nz: Float,
        val qwShort: Short,
        val handedness: Float,
    )

    /**
     * Decode a Filament `SHORT4` normalized tangent-frame quaternion identically to Filament's
     * vertex shader `toTangentFrame(q, n, t)` + `B = cross(N, T) * sign(q.w)`.
     */
    private fun decodeQuatShort4(buf: ByteBuffer, byteOffset: Int): DecodedFrame {
        val qxShort = buf.getShort(byteOffset)
        val qyShort = buf.getShort(byteOffset + 2)
        val qzShort = buf.getShort(byteOffset + 4)
        val qwShort = buf.getShort(byteOffset + 6)
        val qx = qxShort / 32767f
        val qy = qyShort / 32767f
        val qz = qzShort / 32767f
        val qw = qwShort / 32767f

        val qNorm = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
        assertEquals("Packed quaternion must be unit length", 1f, qNorm, 0.01f)

        // Column 0 of R(q) = T
        val tx = 1f - 2f * (qy * qy + qz * qz)
        val ty = 2f * (qx * qy + qz * qw)
        val tz = 2f * (qx * qz - qy * qw)

        // Column 2 of R(q) = N
        val nx = 2f * (qx * qz + qy * qw)
        val ny = 2f * (qy * qz - qx * qw)
        val nz = 1f - 2f * (qx * qx + qy * qy)

        val handedness = if (qwShort < 0) -1f else 1f
        // B = cross(N, T) * sign(q.w)
        val bx = (ny * tz - nz * ty) * handedness
        val by = (nz * tx - nx * tz) * handedness
        val bz = (nx * ty - ny * tx) * handedness

        return DecodedFrame(tx, ty, tz, bx, by, bz, nx, ny, nz, qwShort, handedness)
    }

    private fun decodeVertexFrame(packedVertices: ByteBuffer, vertexIndex: Int): DecodedFrame {
        val quatOffset = vertexIndex * Geometry.STRIDE + 12
        return decodeQuatShort4(packedVertices, quatOffset)
    }

    @Test
    fun `packDynamicVerticesInto aligns tangent and bitangent with UVs including rotated UVs`() {
        val positions = floatArrayOf(
            0f, 0f, 0f,
            1f, 0f, 0f,
            0f, 1f, 0f,
            1f, 1f, 0f,
        )
        val normals = floatArrayOf(
            0f, 0f, 1f,
            0f, 0f, 1f,
            0f, 0f, 1f,
            0f, 0f, 1f,
        )
        val indices = intArrayOf(0, 1, 3, 0, 3, 2)

        // 1. Standard axis-aligned UVs: +U -> +X, +V -> +Y, N -> +Z (right-handed).
        val standardUvs = floatArrayOf(
            0f,
            0f,
            1f,
            0f,
            0f,
            1f,
            1f,
            1f,
        )
        val buf = ByteBuffer.allocateDirect(4 * Geometry.STRIDE).order(ByteOrder.nativeOrder())
        val _ = Geometry.packDynamicVerticesInto(
            MeshFace(0, positions, normals, standardUvs, indices),
            buf,
        )
        for (v in 0 until 4) {
            val f = decodeVertexFrame(buf, v)
            assertEquals("Standard T.x at v=$v", 1f, f.tx, 1e-3f)
            assertEquals("Standard T.y at v=$v", 0f, f.ty, 1e-3f)
            assertEquals("Standard T.z at v=$v", 0f, f.tz, 1e-3f)
            assertEquals("Standard B.x at v=$v", 0f, f.bx, 1e-3f)
            assertEquals("Standard B.y at v=$v", 1f, f.by, 1e-3f)
            assertEquals("Standard B.z at v=$v", 0f, f.bz, 1e-3f)
            assertEquals("Standard N.z at v=$v", 1f, f.nz, 1e-3f)
            assertTrue("Right-handed qwShort must be >= 1", f.qwShort >= 1)
        }

        // 2. 90-degree rotated UVs: u = y, v = -x => +U -> +Y, +V -> -X (right-handed).
        val rotatedUvs = floatArrayOf(
            0f,
            0f,
            0f,
            -1f,
            1f,
            0f,
            1f,
            -1f,
        )
        val _ = Geometry.packDynamicVerticesInto(
            MeshFace(0, positions, normals, rotatedUvs, indices),
            buf,
        )
        for (v in 0 until 4) {
            val f = decodeVertexFrame(buf, v)
            assertEquals("Rotated T.x at v=$v", 0f, f.tx, 1e-3f)
            assertEquals("Rotated T.y at v=$v", 1f, f.ty, 1e-3f)
            assertEquals("Rotated T.z at v=$v", 0f, f.tz, 1e-3f)
            assertEquals("Rotated B.x at v=$v", -1f, f.bx, 1e-3f)
            assertEquals("Rotated B.y at v=$v", 0f, f.by, 1e-3f)
            assertEquals("Rotated B.z at v=$v", 0f, f.bz, 1e-3f)
            assertEquals("Rotated N.z at v=$v", 1f, f.nz, 1e-3f)
            assertTrue("Right-handed rotated qwShort must be >= 1", f.qwShort >= 1)
        }
    }

    @Test
    fun `mirrored UVs encode negative qw handedness and recover bitangent even at 180 degree rotation`() {
        val positions = floatArrayOf(
            0f, 0f, 0f,
            1f, 0f, 0f,
            0f, 1f, 0f,
            1f, 1f, 0f,
        )
        val normals = floatArrayOf(
            0f, 0f, 1f,
            0f, 0f, 1f,
            0f, 0f, 1f,
            0f, 0f, 1f,
        )
        val indices = intArrayOf(0, 1, 3, 0, 3, 2)

        // Mirrored in U: u = 1 - x, v = y => +U -> -X, +V -> +Y (left-handed, 180 deg around Z so qw ~ 0).
        val mirroredU = floatArrayOf(
            1f,
            0f,
            0f,
            0f,
            1f,
            1f,
            0f,
            1f,
        )
        val buf = ByteBuffer.allocateDirect(4 * Geometry.STRIDE).order(ByteOrder.nativeOrder())
        val _ = Geometry.packDynamicVerticesInto(
            MeshFace(0, positions, normals, mirroredU, indices),
            buf,
        )
        for (v in 0 until 4) {
            val f = decodeVertexFrame(buf, v)
            assertTrue("Mirrored UV must clamp qwShort <= -1, was ${f.qwShort}", f.qwShort <= -1)
            assertEquals("Mirrored handedness", -1f, f.handedness, 0f)
            assertEquals("Mirrored T.x at v=$v", -1f, f.tx, 1e-3f)
            assertEquals("Mirrored T.y at v=$v", 0f, f.ty, 1e-3f)
            assertEquals("Mirrored T.z at v=$v", 0f, f.tz, 1e-3f)
            assertEquals("Mirrored B.x at v=$v", 0f, f.bx, 1e-3f)
            assertEquals("Mirrored B.y at v=$v", 1f, f.by, 1e-3f)
            assertEquals("Mirrored B.z at v=$v", 0f, f.bz, 1e-3f)
            assertEquals("Mirrored N.z at v=$v", 1f, f.nz, 1e-3f)
        }

        // Mirrored in V: u = x, v = 1 - y => +U -> +X, +V -> -Y (left-handed, identity rotation so qw = -1).
        val mirroredV = floatArrayOf(
            0f,
            1f,
            1f,
            1f,
            0f,
            0f,
            1f,
            0f,
        )
        val _ = Geometry.packDynamicVerticesInto(
            MeshFace(0, positions, normals, mirroredV, indices),
            buf,
        )
        for (v in 0 until 4) {
            val f = decodeVertexFrame(buf, v)
            assertTrue("Mirrored-V qwShort must be <= -1, was ${f.qwShort}", f.qwShort <= -1)
            assertEquals("Mirrored-V T.x at v=$v", 1f, f.tx, 1e-3f)
            assertEquals("Mirrored-V B.y at v=$v", -1f, f.by, 1e-3f)
            assertEquals("Mirrored-V N.z at v=$v", 1f, f.nz, 1e-3f)
        }
    }

    @Test
    fun `flat and gently sloped terrain chunks have continuous UV-aligned tangents across abs(nz) = 0_999`() {
        val n = Heightmap.SIZE
        // Smooth gentle hill whose slope crosses abs(nz) = 0.999 (~2.56 degrees) inside chunk (1, 1).
        val heights = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            val dx = (x - 48f) * 0.08f
            val dy = (y - 48f) * 0.08f
            20f + 0.6f * cos(dx) * cos(dy)
        }
        val chunk = TerrainChunkGrid.buildChunkMesh(heights, cx = 1, cy = 1)
        val packed = ByteBuffer.allocateDirect(chunk.vertexCount * Geometry.STRIDE).order(ByteOrder.nativeOrder())
        val _ = Geometry.packDynamicVerticesInto(chunk, packed)

        var sawAboveThreshold = false
        var sawBelowThreshold = false
        for (v in 0 until chunk.vertexCount) {
            val nz = chunk.normals[v * 3 + 2]
            if (abs(nz) >= 0.999f) sawAboveThreshold = true else sawBelowThreshold = true

            val f = decodeVertexFrame(packed, v)
            // Terrain U increases along +X and V increases along +Y, so T must stay aligned with +X
            // and B with +Y continuously across the abs(nz) = 0.999 boundary (no axis flip).
            assertTrue(
                "Terrain tangent at v=$v (nz=$nz) must align with +X, got (${f.tx}, ${f.ty}, ${f.tz})",
                f.tx > 0.95f && abs(f.ty) < 0.05f,
            )
            assertTrue(
                "Terrain bitangent at v=$v (nz=$nz) must align with +Y, got (${f.bx}, ${f.by}, ${f.bz})",
                f.by > 0.95f && abs(f.bx) < 0.05f,
            )
            assertTrue("Terrain must remain right-handed at v=$v", f.qwShort >= 1)
        }
        assertTrue("Test heightmap must include vertices with abs(nz) >= 0.999", sawAboveThreshold)
        assertTrue("Test heightmap must include vertices with abs(nz) < 0.999", sawBelowThreshold)
    }

    @Test
    fun `degenerate UVs empty indices and parallel tangents fall back to packNormalToTangentQuatShort4`() {
        val positions = floatArrayOf(
            0f, 0f, 0f,
            1f, 0f, 0f,
            0f, 1f, 0f,
        )
        val normals = floatArrayOf(
            0f, 0f, 1f,
            0.3f, 0.4f, 0.866f,
            0f, 1f, 0f,
        )
        val degenerateUvs = floatArrayOf(
            0.5f,
            0.5f,
            0.5f,
            0.5f,
            0.5f,
            0.5f,
        )
        val validUvs = floatArrayOf(
            0f,
            0f,
            1f,
            0f,
            0f,
            1f,
        )
        val indices = intArrayOf(0, 1, 2)

        val expectedQuats = ByteBuffer.allocateDirect(3 * 8).order(ByteOrder.nativeOrder())
        for (v in 0 until 3) {
            Geometry.packNormalToTangentQuatShort4(
                normals[v * 3],
                normals[v * 3 + 1],
                normals[v * 3 + 2],
                expectedQuats,
            )
        }
        expectedQuats.flip()

        // 1. Degenerate UV area (det == 0)
        val degBuf = ByteBuffer.allocateDirect(3 * Geometry.STRIDE).order(ByteOrder.nativeOrder())
        val _ = Geometry.packDynamicVerticesInto(
            MeshFace(0, positions, normals, degenerateUvs, indices),
            degBuf,
        )
        for (v in 0 until 3) {
            for (b in 0 until 8) {
                assertEquals(
                    "Degenerate UV must match fallback quaternion byte $b at v=$v",
                    expectedQuats.get(v * 8 + b),
                    degBuf.get(v * Geometry.STRIDE + 12 + b),
                )
            }
        }

        // 2. Empty indices
        val emptyIdxBuf = ByteBuffer.allocateDirect(3 * Geometry.STRIDE).order(ByteOrder.nativeOrder())
        val _ = Geometry.packDynamicVerticesInto(
            MeshFace(0, positions, normals, validUvs, IntArray(0)),
            emptyIdxBuf,
        )
        for (v in 0 until 3) {
            for (b in 0 until 8) {
                assertEquals(
                    "Empty indices must match fallback quaternion byte $b at v=$v",
                    expectedQuats.get(v * 8 + b),
                    emptyIdxBuf.get(v * Geometry.STRIDE + 12 + b),
                )
            }
        }

        // 3. Direct packTangentFrameToShort4 with tangent parallel to N or zero tangent
        val fallbackBuf = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        val parallelBuf = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        val zeroBuf = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        Geometry.packNormalToTangentQuatShort4(0f, 0f, 1f, fallbackBuf)
        Geometry.packTangentFrameToShort4(0f, 0f, 1f, 0f, 0f, 2f, 1f, parallelBuf)
        Geometry.packTangentFrameToShort4(0f, 0f, 1f, 0f, 0f, 0f, -1f, zeroBuf)
        fallbackBuf.flip()
        parallelBuf.flip()
        zeroBuf.flip()
        for (b in 0 until 8) {
            assertEquals("Parallel T fallback byte $b", fallbackBuf.get(b), parallelBuf.get(b))
            assertEquals("Zero T fallback byte $b", fallbackBuf.get(b), zeroBuf.get(b))
        }
    }

    @Test
    fun `packTangentFrameToShort4 orthonormalizes non-orthogonal tangent against normal`() {
        val out = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        // N = (0, 0, 1), T_in = (1, 0, 5) (heavily tilted toward N)
        Geometry.packTangentFrameToShort4(0f, 0f, 1f, 1f, 0f, 5f, 1f, out)
        out.flip()
        val f = decodeQuatShort4(out, 0)
        assertEquals(1f, f.tx, 1e-3f)
        assertEquals(0f, f.ty, 1e-3f)
        assertEquals(0f, f.tz, 1e-3f)
        assertEquals(0f, f.nx, 1e-3f)
        assertEquals(0f, f.ny, 1e-3f)
        assertEquals(1f, f.nz, 1e-3f)
        assertEquals(0f, f.tx * f.nx + f.ty * f.ny + f.tz * f.nz, 1e-3f)
    }

    @Test
    fun `TerrainChunkGrid buildChunkIndices matches buildChunkMesh across all chunk shapes and distinguishes 32x33 from 33x32`() {
        val n = Heightmap.SIZE
        val heights = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            15f + 2f * sin(x * 0.05f) + 2f * cos(y * 0.05f)
        }
        val coords = listOf(2 to 3, 7 to 3, 2 to 7, 7 to 7)
        for ((cx, cy) in coords) {
            val bounds = TerrainChunkGrid.chunkBounds(cx, cy)
            val mesh = TerrainChunkGrid.buildChunkMesh(heights, cx, cy)
            val indices = TerrainChunkGrid.buildChunkIndices(bounds.width, bounds.height)
            assertArrayEquals("Chunk ($cx, $cy) indices mismatch", mesh.indices, indices)
        }

        val rightEdge = TerrainChunkGrid.buildChunkIndices(32, 33)
        val topEdge = TerrainChunkGrid.buildChunkIndices(33, 32)
        assertFalse(
            "32x33 and 33x32 chunks share vertex count 1056 but must have distinct index topology",
            rightEdge.contentEquals(topEdge),
        )
    }
}
