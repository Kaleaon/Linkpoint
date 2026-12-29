package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MatFileParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Hardware sRGB decode contract for Filament lit materials:
 *
 * - Filament uploads lit base-color, emissive, avatar, and spot-projector
 *   textures as hardware sRGB (`SRGB8_A8` or sRGB ASTC/ETC2) so the GPU
 *   texture sampler decodes sRGB→linear in hardware (with linear-space
 *   mipmap filtering) and lit fragment shaders MUST NOT apply a second
 *   software `srgbToLinear(...)` decode to texture samples.
 * - Normal and metallic-roughness maps are always uploaded LINEAR and
 *   sampled as-is.
 * - `uWaterFogColor` is a uniform (not a texture sampler), so lit PBR
 *   materials that compute underwater fog (`prim_lit`, `prim_lit_mask`,
 *   `prim_lit_blend`) still linearize `materialParams.uWaterFogColor` with
 *   the standard sRGB EOTF helper.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class SrgbDecodeTest {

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

    private fun allLitMats(): List<Pair<String, String>> = listOf(
        "prim_lit.mat",
        "prim_lit_mask.mat",
        "prim_lit_blend.mat",
    ).map { it to mat(it) }

    private fun waterFogLitMats(): List<Pair<String, String>> = listOf(
        "prim_lit.mat",
        "prim_lit_mask.mat",
        "prim_lit_blend.mat",
    ).map { it to mat(it) }

    @Test
    fun waterFogMaterialsKeepStandardSrgbEotfHelperForUniformColor() {
        for ((name, src) in waterFogLitMats()) {
            assertTrue("$name: srgbToLinear helper must be defined for uWaterFogColor", src.contains("vec3 srgbToLinear(vec3 c)"))
            assertEquals("$name: helper must be defined exactly once", 1, src.split("vec3 srgbToLinear(vec3 c)").size - 1)
            assertTrue("$name: low-range threshold 0.04045", src.contains("0.04045"))
            assertTrue("$name: low-range divisor 12.92", src.contains("12.92"))
            assertTrue("$name: high-range offset 0.055 / 1.055", src.contains("0.055") && src.contains("1.055"))
            assertTrue("$name: high-range exponent 2.4", src.contains("2.4"))
            assertTrue("$name: uWaterFogColor must remain linearized", src.contains("srgbToLinear(materialParams.uWaterFogColor)"))
        }
    }

    @Test
    fun litMaterialsDoNotSoftwareDecodeTextureSamples() {
        val guardedBaseDecode = Regex(
            """if\s*\(\s*materialParams\.uUseTexture\s*>\s*1\.5\s*\)\s*\{\s*tex\.rgb\s*=\s*srgbToLinear\(tex\.rgb\);\s*\}""",
        )
        val guardedProjDiffuseDecode = Regex(
            """if\s*\(\s*materialParams\.uUseProjector\s*>\s*1\.5\s*\)\s*\{\s*projPlcol\.rgb\s*=\s*srgbToLinear\(projPlcol\.rgb\);\s*\}""",
        )
        val guardedProjAmbDecode = Regex(
            """if\s*\(\s*materialParams\.uUseProjector\s*>\s*1\.5\s*\)\s*\{\s*projAmbTex\.rgb\s*=\s*srgbToLinear\(projAmbTex\.rgb\);\s*\}""",
        )
        for ((name, src) in allLitMats()) {
            assertEquals(
                "$name: base-colour software sRGB decode must appear strictly inside uUseTexture > 1.5 RGB565 guard",
                1,
                guardedBaseDecode.findAll(src).count(),
            )
            assertEquals(
                "$name: hardware SRGB8_A8 base-colour path must not apply unguarded srgbToLinear(tex.rgb)",
                1,
                src.split("srgbToLinear(tex.rgb)").size - 1,
            )
            assertFalse(
                "$name: alpha must never be decoded",
                src.contains("srgbToLinear(tex.a)") || src.contains("srgbToLinear(base.a") ||
                    src.contains("tex.a = srgbToLinear"),
            )
            assertFalse(
                "$name: emissive texture must not unconditionally software-decode sampler call",
                src.contains("srgbToLinear(texture(materialParams_uEmissiveMap"),
            )
            assertEquals(
                "$name: spot projector diffuse software sRGB decode must appear strictly inside uUseProjector > 1.5 guard",
                1,
                guardedProjDiffuseDecode.findAll(src).count(),
            )
            assertEquals(
                "$name: hardware sRGB projector diffuse path must not apply unguarded srgbToLinear(projPlcol.rgb)",
                1,
                src.split("srgbToLinear(projPlcol.rgb)").size - 1,
            )
            assertEquals(
                "$name: spot projector ambient software sRGB decode must appear strictly inside uUseProjector > 1.5 guard",
                1,
                guardedProjAmbDecode.findAll(src).count(),
            )
            assertEquals(
                "$name: hardware sRGB projector ambient path must not apply unguarded srgbToLinear(projAmbTex.rgb)",
                1,
                src.split("srgbToLinear(projAmbTex.rgb)").size - 1,
            )
            assertTrue(
                "$name: base colour multiplies factor uniform",
                src.contains("vec4 c = base * materialParams.uColor;"),
            )
        }
    }

    @Test
    fun emissiveTextureIsSampledDirectlyWithoutSoftwareDecode() {
        val guardedEmissiveDecode = Regex(
            """if\s*\(\s*materialParams\.uUseEmissiveMap\s*>\s*1\.5\s*\)\s*\{\s*emissiveTex\s*=\s*srgbToLinear\(emissiveTex\);\s*\}""",
        )
        for ((name, src) in allLitMats()) {
            assertTrue(
                "$name: emissive RGB must be sampled directly from texture before optional RGB565 guard",
                src.contains("vec3 emissiveTex = texture(materialParams_uEmissiveMap, euv).rgb;"),
            )
            assertEquals(
                "$name: emissive software sRGB decode must appear strictly inside uUseEmissiveMap > 1.5 RGB565 guard",
                1,
                guardedEmissiveDecode.findAll(src).count(),
            )
            assertTrue(
                "$name: emissive factor must multiply sampled emissiveTex",
                src.contains("emissive *= emissiveTex;"),
            )
        }
    }

    @Test
    fun normalAndMetallicRoughnessAreNeverDecoded() {
        for ((name, src) in allLitMats()) {
            for (line in src.lines()) {
                if (line.contains("uNormalMap") && line.contains("texture(")) {
                    assertFalse("$name: normal sample must not be decoded: $line", line.contains("srgbToLinear"))
                }
                if (line.contains("uMetallicRoughnessMap") && line.contains("texture(")) {
                    assertFalse("$name: MR sample must not be decoded: $line", line.contains("srgbToLinear"))
                }
            }
        }
    }

    @Test
    fun allLitMaterialsUseSoftwareSrgbOnlyForWaterFogColor() {
        val callPattern = Regex("""(?<!vec3\s)srgbToLinear\(([^)]*)\)""")
        val expectedCalls = listOf(
            "tex.rgb",
            "emissiveTex",
            "projPlcol.rgb",
            "projAmbTex.rgb",
            "materialParams.uWaterFogColor",
        ).sorted()
        for ((name, src) in allLitMats()) {
            val calls = callPattern.findAll(src).map { it.groupValues[1].trim() }.toList().sorted()
            assertEquals(
                "$name: srgbToLinear must be called strictly for fallback-guarded tex.rgb/emissiveTex/projPlcol.rgb/projAmbTex.rgb and uWaterFogColor",
                expectedCalls,
                calls,
            )
        }
    }
}
