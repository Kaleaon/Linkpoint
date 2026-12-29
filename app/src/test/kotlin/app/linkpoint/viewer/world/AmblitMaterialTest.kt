package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MatFileParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The analytic amblit term in the lit materials (design §6, E-6 remainder;
 * session 262). The mapping lives entirely in the two lit materials'
 * fragment shaders, so this pins the shader source itself:
 *
 * - the three per-frame uniforms are declared (`uAmblitGrey`,
 *   `uAmblitLightDir`, `uAmblitWeight` — the precomputed mix weight, 1 − s,
 *   0 at the default probe scale);
 * - the term ACCUMULATES into `postLightingColor` (`+=`) AFTER the
 *   projector block's plain `=` assignment — it must never overwrite the
 *   projector term (the session-260 wiring detail);
 * - the per-fragment factor is the viewer's `ambientLighting(norm,
 *   light_dir)` (atmosphericsFuncs.glsl:137-144: min(|dot|, 1) * 0.5,
 *   squared, 1 − that) applied to the (already normal-mapped)
 *   `material.normal`, and the term is the Lambertian forward analogue
 *   (`baseColor / π`);
 * - the term is NOT emissive (amblit is dim irradiance, never trips bloom)
 *   and does NOT touch `material.ambientOcclusion` (that already carries
 *   the ORM occlusion);
 * - the unlit materials carry no amblit term — their ambient is the
 *   hand-rolled `uAmbientColor`, and fullbright faces must stay untouched
 *   by the analytic term.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class AmblitMaterialTest {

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
        val dir = materialsDir()
        val f = File(dir, name)
        assertTrue("$name missing under $dir", f.isFile)
        return MatFileParser.expandIncludes(f.readText()) { includePath ->
            File(File(dir, "include"), includePath).takeIf { it.isFile }?.readText()
                ?: File(dir, includePath).takeIf { it.isFile }?.readText()
        }
    }

    private val lit = listOf(
        "prim_lit.mat",
        "prim_lit_mask.mat",
        "prim_lit_blend.mat",
        "prim_lit_blend_2pass.mat",
        "terrain.mat",
    )

    @Test
    fun allStaticLitMaterialsDeclareTheAmblitUniforms() {
        for (name in lit) {
            val src = mat(name)
            assertTrue("$name: uAmblitGrey must be declared", src.contains("{ type : float,  name : uAmblitGrey }"))
            assertTrue("$name: uAmblitLightDir must be declared", src.contains("{ type : float3, name : uAmblitLightDir }"))
            assertTrue("$name: uAmblitWeight must be declared", src.contains("{ type : float,  name : uAmblitWeight }"))
            // No probe-scale uniform: the mix weight is precomputed on the CPU
            // (Amblit.resolveBind), so the shader stays dumb.
            assertFalse("$name: no uAmblitProbeScale may exist", src.contains("uAmblitProbeScale"))
        }
    }

    @Test
    fun amblitTermAccumulatesAfterTheProjectorTerm() {
        for (name in lit) {
            val src = mat(name)
            val postAddInit = src.indexOf("vec3 postAdd = vec3(0.0);")
            assertTrue("$name: postAdd must be initialized to zero", postAddInit >= 0)
            val projector = src.indexOf("postAdd += projDiffuse + projSpec + projAmb;")
            assertTrue("$name: the projector term must accumulate into postAdd", projector > postAddInit)
            val amblit = src.indexOf("postAdd += amblitTerm;")
            assertTrue("$name: the amblit term must accumulate into postAdd", amblit > projector)
            val postLightingWrite = src.indexOf("material.postLightingColor =", amblit)
            assertTrue("$name: postLightingColor must be written after amblit accumulation", postLightingWrite > amblit)
        }
    }

    @Test
    fun amblitTermUsesWorldNormalAndBaseColorOverPi() {
        for (name in lit) {
            val src = mat(name)
            val prepareIdx = src.indexOf("prepareMaterial(material);")
            val worldNormalIdx = src.indexOf("vec3 worldNormal = getWorldNormalVector();")
            assertTrue("$name: getWorldNormalVector must follow prepareMaterial", worldNormalIdx > prepareIdx && prepareIdx >= 0)
            assertTrue(
                "$name: the normal factor must be ambientLighting (min(|dot|,1)*0.5, squared, 1-that) using worldNormal",
                src.contains("float amblitDot = min(abs(dot(worldNormal, materialParams.uAmblitLightDir)), 1.0) * 0.5;") &&
                    src.contains("float amblitFactor = 1.0 - amblitDot * amblitDot;"),
            )
            assertFalse("$name: amblitDot must not dot tangent-space material.normal", src.contains("dot(material.normal, materialParams.uAmblitLightDir)"))
            val start = src.indexOf("float amblitDot = ")
            val end = src.indexOf("postAdd += amblitTerm;", start)
            assertTrue("$name: the amblit block must exist", start >= 0 && end > start)
            val block = src.substring(start, end)
            assertTrue(
                "$name: the term must be grey * factor * weight * baseColor/pi * (1 - metallic) * ambientOcclusion",
                block.contains("vec3 amblitTerm = materialParams.uAmblitGrey * amblitFactor * materialParams.uAmblitWeight") &&
                    block.contains("(material.baseColor.rgb / 3.14159265)") &&
                    block.contains("(1.0 - material.metallic)") &&
                    block.contains("material.ambientOcclusion"),
            )
        }
    }

    @Test
    fun amblitTermIsNeitherEmissiveNorOcclusion() {
        val occlusionAssignPattern = Regex("""\bmaterial\.ambientOcclusion\s*[-+*/]?=""")
        for (name in lit) {
            val src = mat(name)
            // The amblit block must not write material.emissive (that feeds the
            // bloom threshold) or assign material.ambientOcclusion (that already
            // carries the ORM occlusion) — it reads material.ambientOcclusion
            // and only accumulates into postAdd / postLightingColor.
            // Anchor on the block's first line (the parameter comment above
            // shares its title, so it cannot anchor the block).
            val start = src.indexOf("float amblitDot = ")
            assertTrue("$name: the amblit block must exist", start >= 0)
            val end = src.indexOf("postAdd += amblitTerm;", start)
            assertTrue("$name: the amblit accumulation must exist", end >= 0)
            val block = src.substring(start, end)
            assertFalse("$name: the amblit block must not touch material.emissive", block.contains("material.emissive"))
            assertFalse(
                "$name: the amblit block must not assign material.ambientOcclusion",
                occlusionAssignPattern.containsMatchIn(block),
            )
            assertTrue(
                "$name: the amblit block must read material.ambientOcclusion",
                block.contains("material.ambientOcclusion"),
            )
        }
    }

    @Test
    fun unlitMaterialsCarryNoAmblitTerm() {
        for (name in listOf("prim.mat", "prim_mask.mat", "prim_blend.mat")) {
            val src = mat(name)
            assertFalse("$name: the unlit path must not carry the amblit term", src.contains("uAmblit"))
        }
    }
}
