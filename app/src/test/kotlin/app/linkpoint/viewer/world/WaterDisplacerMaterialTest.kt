package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Displacer cuts (Killer Frost water prims, spec §3 `d`/`x`/`k`; Phase 5
 * track, step (c)+(d)): a marked prim with the `d` token is a displacer,
 * not water — it cuts the water surface inside its world-XY footprint,
 * with the wake strength `k` (0..10) rippling the surface near the edge.
 *
 * Trunk translation, pinned here:
 *
 * - the CPU side ([WaterPrimRender.displacerCut] / [WaterPrimRender.cutsForLevel])
 *   resolves each displacer to a world AABB footprint + Z range and picks,
 *   per water level, the cuts whose Z range straddles that level — so the
 *   shader tests XY only and never sees a Z range;
 * - water.mat carries up to 4 cuts ([WaterPrimRender.MAX_DISPLACERS]) as
 *   `uDisplacerRect0..3` (minX, minY, maxX, maxY) + `uDisplacerWake0..3`,
 *   gated by `uDisplacerCount`, so an unused slot is never read;
 * - the cut is a `discard` before the normal fetch, so cut fragments skip
 *   the texture work; the wake perturbs the surface normal AND the IBL
 *   normal after they are computed, so both the reflection and the glint
 *   feel the ripple;
 * - the wake has no viewer formula in the spec — the 1 m band and the
 *   slope (up to 0.15 at k = 10, fading to nothing at the band's outer
 *   edge) are a trunk choice, pinned here so a later change is deliberate.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class WaterDisplacerMaterialTest {

    private fun materialsDir(): File {
        val prop = System.getProperty("linkpoint.materials.dir")
        val candidates = listOfNotNull(
            prop?.let { File(it) },
            File("materials"),
            File("../materials"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError("materials dir not found; tried: ${candidates.joinToString()}")
    }

    private fun mat(name: String): String {
        val f = File(materialsDir(), name)
        assertTrue("$name missing under ${materialsDir()}", f.isFile)
        return f.readText()
    }

    private val src get() = mat("water.mat")

    @Test fun displacerUniformsDeclared() {
        assertTrue(
            "uDisplacerCount declared",
            src.contains("{ type : float,  name : uDisplacerCount }"),
        )
        for (i in 0..3) {
            assertTrue(
                "uDisplacerRect$i declared as float4",
                src.contains("{ type : float4, name : uDisplacerRect$i }"),
            )
            assertTrue(
                "uDisplacerWake$i declared",
                src.contains("{ type : float,  name : uDisplacerWake$i }"),
            )
        }
    }

    @Test fun cutDiscardsInsideTheFootprint() {
        // The helper returns true inside the rect (distance to the edge is
        // zero there) and the caller discards; the count gates every slot.
        assertTrue(
            "helper returns true inside the footprint",
            src.contains("if (sd <= 0.0) return true;"),
        )
        assertTrue(
            "slot 0 discards when inside, gated by the count",
            src.contains("if (materialParams.uDisplacerCount > 0.5 && displacerCut(vWorld.xy, materialParams.uDisplacerRect0, materialParams.uDisplacerWake0, materialParams.uTime, wakeSlope)) discard;"),
        )
        assertTrue(
            "slot 3 discards when inside, gated by the count",
            src.contains("if (materialParams.uDisplacerCount > 3.5 && displacerCut(vWorld.xy, materialParams.uDisplacerRect3, materialParams.uDisplacerWake3, materialParams.uTime, wakeSlope)) discard;"),
        )
    }

    @Test fun cutHappensBeforeTheNormalFetch() {
        // The discard must run before the normal-map texture fetches, so cut
        // fragments skip the texture work — the displacer block sits above
        // the normal branch.
        val cutAt = src.indexOf("if (materialParams.uDisplacerCount > 0.5")
        val normalAt = src.indexOf("if (materialParams.uUseNormalMap > 0.5) {")
        assertTrue("displacer block present", cutAt >= 0)
        assertTrue("normal branch present", normalAt >= 0)
        assertTrue("cut precedes the normal fetch", cutAt < normalAt)
    }

    @Test fun wakeRipplesBothNormals() {
        // The wake is a trunk choice (no viewer formula in the spec): a 1 m
        // band, slope up to 0.15 at k = 10, fading to nothing at the band's
        // outer edge — and it perturbs the surface normal AND the IBL
        // normal, so reflection and glint both feel it.
        assertTrue(
            "wake band is 1 m",
            src.contains("if (wake > 0.0 && sd < 1.0) {"),
        )
        assertTrue(
            "wake slope scales with k/10 and tops at 0.15",
            src.contains("wakeSlope += dir * (wake / 10.0) * 0.15 * falloff * sin(sd * 6.0 - time * 3.0);"),
        )
        assertTrue(
            "wake perturbs the surface normal",
            src.contains("normal = normalize(vec3(normal.xy + wakeSlope, normal.z));"),
        )
        assertTrue(
            "wake perturbs the IBL normal",
            src.contains("normalIbl = normalize(vec3(normalIbl.xy + wakeSlope, normalIbl.z));"),
        )
    }

    @Test fun noZRangeTestInTheShader() {
        // The Z-range straddle test is CPU-side (cutsForLevel); the shader
        // must not reference a Z range at all.
        assertFalse(
            "no uDisplacerZ parameter",
            src.contains("uDisplacerZ"),
        )
        assertFalse(
            "no zMin/zMax in water.mat",
            src.contains("zMin") || src.contains("zMax"),
        )
    }
}
