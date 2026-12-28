package app.linkpoint.core.env

import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The star field (design §6, stars — W-1, session 211; official viewer cf58687).
 *
 * The viewer (`llvowlsky.cpp` `initStars` / `updateStarGeometry`, `lldrawpoolwlsky.cpp`
 * `renderStarsDeferred`) draws 1000 stars as camera-facing billboard quads on a sphere
 * of radius `DOME_RADIUS` 15000, top half only: each star is a uniform-cube sample
 * `[-0.5, 0.5]² × [0, 0.5]`, normalized onto the sphere. Each quad is built from the
 * star direction `at`: `left = at × (0,0,1)`, `up = at × left`, edge scale
 * `sc = 16 + ll_frand()*20` world units at radius 15000, vertices
 * `p, p+up, p+left+up, p, p+left+up, p+left` with texcoords
 * `(1,0), (1,1), (0,1), (1,0), (0,1), (0,0)`. Colours are R/B `0.75–1.0`, G `1.0`, A `1.0`.
 *
 * Trunk differences, all deliberate and documented:
 * - The viewer uses unseeded `ll_frand()` — a fresh random sky every launch. The trunk
 *   generates from a fixed seed so the field is stable across launches and testable;
 *   the sky is random either way, only the trunk's is reproducible.
 * - Positions are unit-sphere directions: the trunk dome is a unit icosphere pinned to
 *   the far plane (`vertexDomain : device`, `worldPosition = clip.xyww`), so the quad
 *   edge is `sc / DOME_RADIUS` in unit terms — the same angular size as the viewer's.
 * - The viewer's per-star intensity (`min(pow(ll_frand(),2)+0.1, 1)`) feeds only the
 *   alpha jitter in `updateStarColors`, and the deferred `starsF.glsl` never reads
 *   `vertex_color.a` — so the intensity has no visible effect in the deferred path
 *   and the trunk omits it rather than carrying a dead field.
 * - Pole guard: at the zenith the viewer's `left = at × (0,0,1)` collapses to zero and
 *   the quad vanishes; the trunk falls back to `(0,1,0)` as the reference axis so
 *   zenith stars still render.
 */
object StarField {
    /** Star count (`LLVOWLSky::getStarsNumVerts`, llvowlsky.cpp:61-64). */
    const val STAR_COUNT = 1000

    /** Dome radius (`LLSettingsSky::DOME_RADIUS`, indra/llinventory/llsettingssky.cpp:140-141). */
    const val DOME_RADIUS = 15000.0

    /** Billboard edge scale range in world units at [DOME_RADIUS] (updateStarGeometry). */
    const val QUAD_MIN = 16.0
    const val QUAD_SPAN = 20.0

    /** Fixed seed: the field is stable across launches (see the header note). */
    const val SEED = 0x53544152L

    /** One star: a unit direction (top half of the dome, z >= 0) and an RGB colour. */
    class Star(val direction: DoubleArray, val color: DoubleArray, val quadEdge: Double)

    /** Generate the field: directions, colours and quad edges, in viewer order (x, y, z, colour, edge). */
    fun generate(seed: Long = SEED): List<Star> {
        val rng = Random(seed)
        return List(STAR_COUNT) {
            val x = rng.nextDouble() - 0.5
            val y = rng.nextDouble() - 0.5
            val z = rng.nextDouble() / 2.0
            val v = doubleArrayOf(x, y, z)
            val n = sqrt(v.sumOf { it * it })
            val dir = DoubleArray(3) { v[it] / n }
            // Colours are drawn after the position (viewer order: position, intensity, colour);
            // intensity is omitted (header note), so the colour draws follow the position.
            val color = doubleArrayOf(0.75 + rng.nextDouble() * 0.25, 1.0, 0.75 + rng.nextDouble() * 0.25)
            val edge = QUAD_MIN + rng.nextDouble() * QUAD_SPAN
            Star(dir, color, edge)
        }
    }

    /** The built billboard geometry: 6 vertices per star (positions, RGBA colours, UVs, indices). */
    class Quads(
        val positions: FloatArray,
        val colors: FloatArray,
        val uvs: FloatArray,
        val indices: IntArray,
    )

    /** Build the camera-facing billboard quads for [stars] (viewer vertex order and texcoords). */
    fun buildQuads(stars: List<Star>): Quads {
        val positions = FloatArray(stars.size * 6 * 3)
        val colors = FloatArray(stars.size * 6 * 4)
        val uvs = FloatArray(stars.size * 6 * 2)
        val indices = IntArray(stars.size * 6) { it }
        val tex = arrayOf(
            1.0f to 0.0f,
            1.0f to 1.0f,
            0.0f to 1.0f,
            1.0f to 0.0f,
            0.0f to 1.0f,
            0.0f to 0.0f,
        )
        fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
            a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0],
        )
        fun unit(v: DoubleArray): DoubleArray {
            val n = sqrt(v.sumOf { it * it })
            return if (n > 1e-9) DoubleArray(3) { v[it] / n } else doubleArrayOf(0.0, 0.0, 1.0)
        }
        for ((i, star) in stars.withIndex()) {
            val at = unit(star.direction)
            var left = cross(at, doubleArrayOf(0.0, 0.0, 1.0))
            // Pole guard (viewer has none — its quad collapses at the zenith).
            if (sqrt(left.sumOf { it * it }) < 1e-6) left = cross(at, doubleArrayOf(0.0, 1.0, 0.0))
            left = unit(left)
            val up = unit(cross(at, left))
            val s = star.quadEdge / DOME_RADIUS
            val l = DoubleArray(3) { left[it] * s }
            val u = DoubleArray(3) { up[it] * s }
            val verts = arrayOf(
                at,
                DoubleArray(3) { at[it] + u[it] },
                DoubleArray(3) { at[it] + l[it] + u[it] },
                at,
                DoubleArray(3) { at[it] + l[it] + u[it] },
                DoubleArray(3) { at[it] + l[it] },
            )
            for (v in 0 until 6) {
                val base = (i * 6 + v)
                for (k in 0 until 3) positions[base * 3 + k] = verts[v][k].toFloat()
                for (k in 0 until 3) colors[base * 4 + k] = star.color[k].toFloat()
                colors[base * 4 + 3] = 1.0f
                uvs[base * 2] = tex[v].first
                uvs[base * 2 + 1] = tex[v].second
            }
        }
        return Quads(positions, colors, uvs, indices)
    }
}
