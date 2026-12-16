package app.linkpoint.core.worlds

/**
 * Cubesphere terrain mesh for a [PlanetParams] world.
 *
 * Positions/normals are f32 relative to the planet centre — that is the
 * camera-relative render-upload conversion; session state stays f64
 * (see WorldSession.kt precision rule). Vertex radius is exactly
 * `radius + heightAt(direction)`, so the rendered surface and the
 * collision surface are the same function and cannot disagree.
 */
class PlanetMesh(
    val positions: FloatArray, // xyz per vertex, metres from centre
    val normals: FloatArray, // xyz per vertex, unit
    val uvs: FloatArray, // uv per vertex (face-local, for material completeness)
    val indices: IntArray,
    val vertexCount: Int,
) {
    companion object {
        /** [resolution] quads per cube-face edge. 48 => 6*49*49 = 14,406 verts, 27,648 tris. */
        fun generate(session: WorldSession, resolution: Int = 48): PlanetMesh {
            require(resolution in 4..128) { "resolution out of range" }
            val params = session.params
            val vertsPerFace = (resolution + 1) * (resolution + 1)
            val positions = FloatArray(6 * vertsPerFace * 3)
            val normals = FloatArray(6 * vertsPerFace * 3)
            val uvs = FloatArray(6 * vertsPerFace * 2)
            val indices = IntArray(6 * resolution * resolution * 6)

            // Cube faces: (normal, tangentU, tangentV), right-handed.
            val faces = arrayOf(
                arrayOf(Vec3d.X, Vec3d.NEG_Z, Vec3d.Y),
                arrayOf(Vec3d(-1.0, 0.0, 0.0), Vec3d.Z, Vec3d.Y),
                arrayOf(Vec3d.Y, Vec3d.X, Vec3d.NEG_Z),
                arrayOf(Vec3d(0.0, -1.0, 0.0), Vec3d.X, Vec3d.Z),
                arrayOf(Vec3d.Z, Vec3d.X, Vec3d.Y),
                arrayOf(Vec3d.NEG_Z, Vec3d(-1.0, 0.0, 0.0), Vec3d.Y),
            )
            var vp = 0
            var up = 0
            for (f in 0 until 6) {
                val (n, tu, tv) = faces[f]
                for (j in 0..resolution) {
                    for (i in 0..resolution) {
                        val a = (i.toDouble() / resolution) * 2.0 - 1.0
                        val b = (j.toDouble() / resolution) * 2.0 - 1.0
                        val dir = (n + tu * a + tv * b).normalized(n)
                        val r = params.radius + session.heightAt(dir)
                        val p = dir * r
                        positions[vp] = p.x.toFloat()
                        positions[vp + 1] = p.y.toFloat()
                        positions[vp + 2] = p.z.toFloat()
                        // Radial normal: exact for the height function to first
                        // order and smooth across face seams (no seam shading).
                        normals[vp] = dir.x.toFloat()
                        normals[vp + 1] = dir.y.toFloat()
                        normals[vp + 2] = dir.z.toFloat()
                        vp += 3
                        uvs[up] = i.toFloat() / resolution
                        uvs[up + 1] = j.toFloat() / resolution
                        up += 2
                    }
                }
            }
            var ip = 0
            val row = resolution + 1
            for (f in 0 until 6) {
                val base = f * vertsPerFace
                for (j in 0 until resolution) {
                    for (i in 0 until resolution) {
                        val a = base + j * row + i
                        val b = a + 1
                        val c = a + row
                        val d = c + 1
                        indices[ip++] = a
                        indices[ip++] = b
                        indices[ip++] = c
                        indices[ip++] = b
                        indices[ip++] = d
                        indices[ip++] = c
                    }
                }
            }
            return PlanetMesh(positions, normals, uvs, indices, 6 * vertsPerFace)
        }
    }
}
