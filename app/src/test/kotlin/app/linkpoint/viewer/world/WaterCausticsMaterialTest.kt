package app.linkpoint.viewer.world

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Caustics (Killer Frost water prims, spec §3 `C`, 0-10; Phase 5 track,
 * step (c)+(d)): the description's caustics strength makes the water
 * shimmer where the wave field tilts the surface.
 *
 * Trunk translation, pinned here (the spec gives the key and range but no
 * formula):
 *
 * - the floor-projection form (light focused onto the floor below the
 *   surface) needs a light-projection pass the trunk does not have, so
 *   this is a surface form: the refracted colour is brightened where the
 *   wave field tilts the surface normal, `caustic = ((1 - normal.z) *
 *   4)^2`, so flat water (normal.z = 1) is untouched and the tilted
 *   facets shimmer as the waves move. The strength scales with C/10:
 *   `refracted *= 1.0 + uCaustics * 0.1 * caustic`, so C = 0 is today's
 *   colour exactly and C = 10 doubles the refracted colour at full tilt;
 * - the caustic term is computed once, after both wave paths, from the
 *   final surface normal (post-wake, so the wake tilt moves it too) —
 *   one code site, both paths, no new texture fetches;
 * - only the refracted colour is modulated — the sky reflection and the
 *   glint are not;
 * - rejected: a caustic pattern from the interference of the two
 *   small-wave layers — it would need its own pinned pattern and would
 *   only exist in the normal-mapped path, leaving the analytic fallback
 *   without one.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`). The region water
 * never sets the uniform and stays at the .mat default 0; the underwater
 * variant (underwater.mat) and the finite-box walls have no wave terms and
 * do not consume C.
 */
class WaterCausticsMaterialTest {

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

    @Test fun causticsUniformDeclared() {
        assertTrue(
            "uCaustics declared as float with default 0.0",
            src.contains("{ type : float,  name : uCaustics, default : 0.0 }"),
        )
    }

    @Test fun causticTermFromSurfaceNormal() {
        // The shimmer comes from the final surface normal's tilt: flat
        // water (normal.z = 1) gives caustic 0, tilted facets give up to 1.
        assertTrue(
            "caustic term from the surface normal tilt",
            src.contains("float caustic = pow(clamp((1.0 - normal.z) * 4.0, 0.0, 1.0), 2.0);"),
        )
    }

    @Test fun refractedModulatedByCaustics() {
        // The refracted colour is scaled by 1 + C/10 * caustic, after the
        // refracted colour is computed — so C = 0 reproduces today's
        // colour exactly.
        assertTrue(
            "refracted colour modulated by uCaustics",
            src.contains("refracted *= 1.0 + materialParams.uCaustics * 0.1 * caustic;"),
        )
        val refractedAt = src.indexOf("vec3 refracted = clamp(fogLinear")
        val causticAt = src.indexOf("float caustic = pow(clamp((1.0 - normal.z) * 4.0, 0.0, 1.0), 2.0);")
        val modulateAt = src.indexOf("refracted *= 1.0 + materialParams.uCaustics * 0.1 * caustic;")
        assertTrue("refracted colour present", refractedAt >= 0)
        assertTrue("caustic term present", causticAt >= 0)
        assertTrue("modulation present", modulateAt >= 0)
        assertTrue("caustic computed after refracted is defined", refractedAt < causticAt)
        assertTrue("modulation applied after the caustic term", causticAt < modulateAt)
    }

    @Test fun causticsReadInExactlyOnePlace() {
        // One application site — the refracted-colour modulation — and no
        // other consumer in water.mat (the sky reflection and the glint
        // are not modulated).
        val uses = Regex("materialParams\\.uCaustics").findAll(src).count()
        assertTrue("uCaustics read exactly once (refracted modulation), found $uses", uses == 1)
    }

    @Test fun primRendererSetsCausticsFromResolvedParams() {
        // WaterMaterialDriver sets uCaustics from params.caustics, and
        // WaterPrimRenderer forwards the resolved description value (absent = 0).
        val driver = File(
            materialsDir().parentFile,
            "app/src/main/kotlin/app/linkpoint/viewer/world/WaterMaterialDriver.kt",
        )
        assertTrue("WaterMaterialDriver.kt found under ${materialsDir().parentFile}", driver.isFile)
        assertTrue(
            "shared driver sets uCaustics from params",
            driver.readText().contains("waterMi.setParameter(\"uCaustics\", params.caustics)"),
        )
        val renderer = File(
            materialsDir().parentFile,
            "app/src/main/kotlin/app/linkpoint/viewer/world/WaterPrimRenderer.kt",
        )
        assertTrue("WaterPrimRenderer.kt found under ${materialsDir().parentFile}", renderer.isFile)
        assertTrue(
            "prim renderer forwards p.caustics to WaterMaterialDriver",
            renderer.readText().contains("caustics = p.caustics ?: 0f"),
        )
    }
}
