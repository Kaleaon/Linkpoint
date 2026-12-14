package app.linkpoint.viewer.world

import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
