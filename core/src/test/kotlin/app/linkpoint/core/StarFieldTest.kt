package app.linkpoint.core

import app.linkpoint.core.env.StarField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * Star field generation (design §6, stars — W-1, session 211). Pins the pure
 * geometry the renderer builds once from the viewer's rules
 * (`llvowlsky.cpp` `initStars` / `updateStarGeometry`, cf58687): 1000 stars on
 * the top half of the dome, colours R/B 0.75–1.0 with G 1.0, billboard quads
 * tangent to the sphere with the viewer's vertex order and texcoords.
 */
class StarFieldTest {

    @Test fun generatesOneThousandStars() {
        val stars = StarField.generate()
        assertEquals(StarField.STAR_COUNT, stars.size)
    }

    @Test fun generationIsDeterministic() {
        val a = StarField.generate()
        val b = StarField.generate()
        assertEquals(a.size, b.size)
        for (i in a.indices) {
            assertEquals(a[i].direction.toList(), b[i].direction.toList())
            assertEquals(a[i].color.toList(), b[i].color.toList())
            assertEquals(a[i].quadEdge, b[i].quadEdge, 0.0)
        }
        // A different seed gives a different sky.
        assertNotEquals(a[0].direction.toList(), StarField.generate(1234L)[0].direction.toList())
    }

    @Test fun directionsAreUnitAndTopHalfOnly() {
        for (star in StarField.generate()) {
            val n = sqrt(star.direction.sumOf { it * it })
            assertEquals(1.0, n, 1e-9)
            assertTrue("star below the horizon: z=${star.direction[2]}", star.direction[2] >= 0.0)
        }
    }

    @Test fun coloursAndEdgesMatchTheViewer() {
        for (star in StarField.generate()) {
            assertTrue("R out of range: ${star.color[0]}", star.color[0] in 0.75..1.0)
            assertEquals(1.0, star.color[1], 0.0)
            assertTrue("B out of range: ${star.color[2]}", star.color[2] in 0.75..1.0)
            assertTrue("edge out of range: ${star.quadEdge}", star.quadEdge in 16.0..<36.0)
        }
    }

    @Test fun quadsAreTangentBillboardsInViewerOrder() {
        val stars = StarField.generate()
        val quads = StarField.buildQuads(stars)
        assertEquals(stars.size * 6 * 3, quads.positions.size)
        assertEquals(stars.size * 6 * 4, quads.colors.size)
        assertEquals(stars.size * 6 * 2, quads.uvs.size)
        assertEquals(stars.size * 6, quads.indices.size)
        for (i in quads.indices.indices) assertEquals(i, quads.indices[i])
        // The viewer's texcoord order (updateStarGeometry): (1,0),(1,1),(0,1),(1,0),(0,1),(0,0).
        val expected = arrayOf(1.0f to 0.0f, 1.0f to 1.0f, 0.0f to 1.0f, 1.0f to 0.0f, 0.0f to 1.0f, 0.0f to 0.0f)
        for (v in 0 until 6) {
            assertEquals(expected[v].first, quads.uvs[v * 2], 0.0f)
            assertEquals(expected[v].second, quads.uvs[v * 2 + 1], 0.0f)
        }
        // Every vertex of a star's quad lies in the tangent plane at the star
        // direction (dot == 1 for a unit direction), and the quad edges have
        // the star's edge length in unit-dome terms.
        for ((i, star) in stars.withIndex()) {
            val dir = star.direction
            for (v in 0 until 6) {
                val base = (i * 6 + v) * 3
                val dot = quads.positions[base] * dir[0] + quads.positions[base + 1] * dir[1] + quads.positions[base + 2] * dir[2]
                assertEquals(1.0, dot, 1e-5)
            }
            val edge = star.quadEdge / StarField.DOME_RADIUS
            val b0 = i * 6 * 3
            val up = sqrt(
                (0 until 3).sumOf { k ->
                    val d = (quads.positions[b0 + 3 + k] - quads.positions[b0 + k]).toDouble()
                    d * d
                },
            )
            assertEquals(edge, up, 1e-5)
        }
    }

    @Test fun zenithStarStillGetsAQuad() {
        // The viewer's left = at × (0,0,1) collapses at the zenith and the quad
        // vanishes; the trunk's pole guard falls back to (0,1,0), so the quad
        // stays non-degenerate.
        val star = StarField.Star(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(1.0, 1.0, 1.0), 20.0)
        val quads = StarField.buildQuads(listOf(star))
        val b0 = 0
        val up = sqrt(
            (0 until 3).sumOf { k ->
                val d = (quads.positions[b0 + 3 + k] - quads.positions[b0 + k]).toDouble()
                d * d
            },
        )
        assertEquals(20.0 / StarField.DOME_RADIUS, up, 1e-5)
        assertTrue("zenith quad collapsed", up > 0.0)
    }
}
