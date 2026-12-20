package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MatFileParser
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * TE glow as an emissive additive in the lit materials (design §6, E-5
 * emissive-alpha + PASS_GLOW; session 258). All three unified lit materials
 * (`prim_lit.mat`, `prim_lit_mask.mat`, and `prim_lit_blend.mat`) declare
 * `uGlow` and add `c.rgb * materialParams.uGlow` into `material.emissive` so
 * glowing opaque, masked, and blended faces preserve lit PBR shading while
 * triggering Filament bloom.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class GlowFaceMaterialTest {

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

    private val litMaterials
        get() = listOf(
            "prim_lit.mat" to mat("prim_lit.mat"),
            "prim_lit_mask.mat" to mat("prim_lit_mask.mat"),
            "prim_lit_blend.mat" to mat("prim_lit_blend.mat"),
        )

    @Test fun glowParameterDeclaredInAllLitMaterials() {
        for ((name, src) in litMaterials) {
            assertTrue("$name: uGlow parameter", src.contains("{ type : float,  name : uGlow }"))
        }
    }

    @Test fun glowAdditiveFeedsEmissiveInAllLitMaterials() {
        // The face colour times the TE glow, added to the resolved emissive
        // (factor × map) before it is assigned to material.emissive.
        // prim_lit_blend premultiplies RGB by alpha for Filament transparent blending.
        for ((name, src) in litMaterials) {
            val expectedLine = if (name == "prim_lit_blend.mat") {
                "emissive += c.rgb * c.a * materialParams.uGlow;"
            } else {
                "emissive += c.rgb * materialParams.uGlow;"
            }
            assertTrue("$name: glow additive", src.contains(expectedLine))
            val additive = src.indexOf(expectedLine)
            val assignment = src.indexOf("material.emissive = vec4(emissive, 1.0);")
            assertTrue("$name: additive precedes the emissive assignment", additive in 0 until assignment)
        }
    }

    @Test fun unlitMaterialsAddLinearEmissiveAndGlowBeforeLinearToSrgbAndPremultiply() {
        val unlitMaterials = listOf(
            "prim.mat" to mat("prim.mat"),
            "prim_mask.mat" to mat("prim_mask.mat"),
            "prim_blend.mat" to mat("prim_blend.mat"),
            "prim_blend_2pass.mat" to mat("prim_blend_2pass.mat"),
        )
        for ((name, src) in unlitMaterials) {
            val khrIdx = src.indexOf("vec2 euv = khrUv(uv, materialParams.uKhrEmissiveXform, materialParams.uKhrEmissiveRotation);")
            val sampleIdx = src.indexOf("vec3 emissiveTex = texture(materialParams_uEmissiveMap, euv).rgb;")
            val srgbIdx = src.indexOf("emissiveTex = srgbToLinear(emissiveTex);")
            val finalIdx = src.indexOf("vec3 finalColor = c.rgb * light + c.rgb * materialParams.uGlow + emissive;")
            val toSrgbIdx = src.indexOf("linearToSrgb(", startIndex = finalIdx.coerceAtLeast(0))
            val baseColorIdx = src.indexOf("material.baseColor =", startIndex = finalIdx.coerceAtLeast(0))

            assertTrue("$name: must transform emissive UV with khrUv", khrIdx >= 0)
            assertTrue("$name: must sample uEmissiveMap after khrUv", sampleIdx > khrIdx)
            assertTrue("$name: must decode sRGB emissiveTex when uUseEmissiveMap > 1.5", srgbIdx > sampleIdx)
            assertTrue("$name: must add linear uGlow and emissive to finalColor", finalIdx > srgbIdx)
            assertTrue("$name: finalColor must precede linearToSrgb", toSrgbIdx > finalIdx)
            assertTrue("$name: linearToSrgb must precede material.baseColor assignment", baseColorIdx > toSrgbIdx)
            if (name.startsWith("prim_blend")) {
                val premultIdx = src.indexOf("material.baseColor = vec4(outColor * c.a, c.a);")
                assertTrue("$name: must premultiply alpha after linearToSrgb", premultIdx > toSrgbIdx)
            }
        }
    }
}
