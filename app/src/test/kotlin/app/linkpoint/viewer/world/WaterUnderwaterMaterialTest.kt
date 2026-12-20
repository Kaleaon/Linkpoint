package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * gUnderWaterProgram surface variant (design §6, water bullet; session 249,
 * E-4). The viewer's `underWaterF.glsl` (87 lines) is the stripped variant
 * of the water program — no PBR, no atmospherics, no fresnel, no blur, no
 * reflection probes, no depth/shoreline fade — just bump distortion, the
 * exclusion mask, the framebuffer sample (or fog colour) and water fog
 * (`main()` :60-87). The trunk has no screenTex framebuffer copy and no
 * exclusionTex, so the trunk variant (`underwater.mat`) is the refracted
 * fog colour plus the WaterFog fog term in-shader, with no reflection, no
 * glint, no fresnel and no bump fetch.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`). Assertions target code
 * identifiers, not words: the header comment names the absent features, so a
 * naive word check would trip on the comment (the s209 lesson).
 */
class WaterUnderwaterMaterialTest {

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

    private val src get() = mat("underwater.mat")

    @Test fun underwaterMaterialIsUnlitTransparent() {
        assertTrue("name underwater", src.contains("name : underwater,"))
        assertTrue("unlit", src.contains("shadingModel : unlit,"))
        assertTrue("transparent", src.contains("blending : transparent,"))
    }

    @Test fun fogUniformsDeclared() {
        assertTrue("uFogColor", src.contains("{ type : float3, name : uFogColor }"))
        assertTrue("uFogDensity", src.contains("{ type : float,  name : uFogDensity }"))
        assertTrue("uFogKS", src.contains("{ type : float,  name : uFogKS }"))
        assertTrue("uWaterHeight", src.contains("{ type : float,  name : uWaterHeight }"))
        assertTrue("uSurfaceAmbient", src.contains("{ type : float3, name : uSurfaceAmbient }"))
        assertTrue("uLightColor", src.contains("{ type : float3, name : uLightColor }"))
        assertFalse("underwater.mat must not declare mono uCameraPos uniform", src.contains("uCameraPos"))
        assertTrue(
            "underwater.mat must use Filament per-view getWorldCameraPosition()",
            src.contains("getWorldCameraPosition()"),
        )
    }

    @Test fun fogTermPresent() {
        // getWaterFogViewNoClip (waterFogF.glsl:40-73), ported from
        // WaterFog.kt: F = 0.98, t1/t2/t3, L with the 1/1.7 exponent, D.
        assertTrue("t1", src.contains("float t1 = -kd * pow(0.98, ks * e0);"))
        assertTrue("t2 signed", src.contains("float t2 = kd + ks * es;"))
        assertFalse("t2 not clamped to positive 1e-4", src.contains("max(kd + ks * es, 1e-4)"))
        assertTrue("t3", src.contains("float t3 = pow(0.98, t2 * l) - 1.0;"))
        assertTrue("near-zero guard", src.contains("float inscatter = abs(t2) < 1e-4 ? t1 * l * log(0.98) : t1 / t2 * t3;"))
        assertTrue("L exponent 1/1.7", src.contains("pow(clamp(inscatter, 0.0, 1.0), 1.0 / 1.7)"))
        assertTrue("D attenuation", src.contains("float fogD = pow(0.98, l * kd);"))
        // Volumetric lighting (spec §3 `V`, Phase 5 track): the fog term
        // is scaled by 1 + V * volumetric — V = 0 (or absent) is exactly
        // this line's old form (factor 1.0), so the fog itself is
        // unchanged; WaterVolumetricMaterialTest pins the term.
        assertTrue(
            "colour fogged",
            src.contains("color = color * fogD + fogLinear * fogL * (1.0 + materialParams.uVolumetric * volumetric);"),
        )
        assertTrue(
            "refracted fog colour kept",
            src.contains("(materialParams.uSurfaceAmbient + materialParams.uLightColor * 0.6)"),
        )
    }

    @Test fun strippedVariantHasNoReflectionOrGlint() {
        // The stripped variant samples nothing: no env map, no normal map,
        // no roughness/specular/fresnel uniforms, no texture() call at all.
        assertFalse("no env-map uniform read", src.contains("materialParams_uEnvironmentMap"))
        assertFalse("no normal-map uniform read", src.contains("materialParams_uNormalMap"))
        assertFalse("no roughness uniform read", src.contains("materialParams_uRoughness"))
        assertFalse("no specular uniform read", src.contains("materialParams_uSpecular"))
        assertFalse("no fresnel uniform read", src.contains("materialParams_uFresnelScale"))
        assertFalse("no texture sample", src.contains("texture("))
        assertFalse("no textureLod sample", src.contains("textureLod("))
    }

    @Test fun upwardFacingNegatesViewDirZForClearZenith() {
        assertTrue(
            "underwater.mat computes facing from -viewDir.z so overhead zenith is translucent and grazing angles opaque",
            src.contains("float facing = max(-viewDir.z, 0.12);"),
        )
    }
}
