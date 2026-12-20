package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unlit prim materials (`prim.mat`, `prim_blend.mat`) decode raw sRGB diffuse
 * textures and face colours with `srgbToLinear`, compute lighting and water
 * fog in linear scene-referred space (no `pow(..., vec3(1.0 / 2.2))`), and
 * expose `uOutputLinear` (default `1.0`) so main-view faces output linear
 * radiance to Filament's post-processing pipeline while post-off `hudView`
 * faces set `uOutputLinear = 0.0` for direct sRGB output via `linearToSrgb`.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class UnlitSrgbTest {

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

    private fun unlitMats(): List<Pair<String, String>> = listOf("prim.mat", "prim_mask.mat", "prim_blend.mat", "prim_blend_2pass.mat").map { it to mat(it) }

    @Test
    fun unlitMaterialsDecodeSrgbTextureAndFaceColor() {
        for ((name, src) in unlitMats()) {
            assertTrue("$name: must define srgbToLinear", src.contains("vec3 srgbToLinear(vec3 c)"))
            assertTrue("$name: must define linearToSrgb for HUD output", src.contains("vec3 linearToSrgb(vec3 c)"))
            assertTrue(
                "$name: diffuse texture must rely on hardware sRGB for uUseTexture == 1.0 and decode RGB565 via srgbToLinear when > 1.5",
                src.contains("if (materialParams.uUseTexture > 1.5) {\n            tex.rgb = srgbToLinear(tex.rgb);\n        }") &&
                    src.contains("vec4 base = materialParams.uUseTexture > 0.5 ? tex : vec4(1.0);"),
            )
            assertTrue(
                "$name: face color must be decoded with srgbToLinear",
                src.contains("vec4 c = base * vec4(srgbToLinear(materialParams.uColor.rgb), materialParams.uColor.a);"),
            )
        }
    }

    @Test
    fun outputLinearUniformDefaultsToLinearAndGatesHudSrgbEncoding() {
        for ((name, src) in unlitMats()) {
            assertTrue(
                "$name: uOutputLinear parameter must default to 1.0",
                src.contains("{ type : float,  name : uOutputLinear, default : 1.0 }"),
            )
            assertTrue(
                "$name: uOutputLinear must gate linear vs linearToSrgb output",
                src.contains("materialParams.uOutputLinear > 0.5 ?") && src.contains("linearToSrgb("),
            )
        }
    }

    @Test
    fun noSrgbTextureFormatIsUsed() {
        // Unlit materials sample raw non-sRGB uploads and decode in-shader via srgbToLinear.
        for ((name, src) in unlitMats()) {
            assertFalse("$name: SRGB8 must not appear in unlit materials", src.contains("SRGB8"))
        }
    }

    @Test
    fun lightTermIsLinearWithoutDisplayGamma() {
        for ((name, src) in unlitMats()) {
            assertFalse(
                "$name: must not apply 1/2.2 gamma encoding",
                src.contains("vec3(1.0 / 2.2)"),
            )
            assertTrue(
                "$name: linear light term clamped to 1.0",
                src.contains("vec3 light = min(materialParams.uAmbientColor + diff * materialParams.uLightColor, vec3(1.0));"),
            )
            assertTrue(
                "$name: fullbright must still bypass lighting",
                src.contains("mix(light, vec3(1.0), materialParams.uFullbright)"),
            )
        }
    }

    @Test
    fun unlitWorldMaterialsApplyCameraExposureOnLinearOutputWhileKeepingHudUnaffected() {
        val prim = mat("prim.mat")
        assertTrue(
            "prim.mat must scale linear world output by getExposure() and leave HUD linearToSrgb unaffected",
            prim.contains("materialParams.uOutputLinear > 0.5 ? finalColor * getExposure() : linearToSrgb(finalColor)"),
        )

        val primMask = mat("prim_mask.mat")
        assertTrue(
            "prim_mask.mat must scale linear world output by getExposure() and leave HUD linearToSrgb unaffected",
            primMask.contains("materialParams.uOutputLinear > 0.5 ? finalColor * getExposure() : linearToSrgb(finalColor)"),
        )

        val primBlend = mat("prim_blend.mat")
        assertTrue(
            "prim_blend.mat must scale linear world output by getExposure() only when uOutputLinear > 0.5",
            primBlend.contains("if (materialParams.uOutputLinear > 0.5) outColor *= getExposure();"),
        )

        val sky = mat("sky.mat")
        assertTrue(
            "sky.mat must scale linear sky radiance by getExposure()",
            sky.contains("material.baseColor = vec4(color * getExposure(), 1.0);"),
        )

        val water = mat("water.mat")
        assertTrue(
            "water.mat must read getExposure(), un-expose refraction samples before fog mix, and apply cameraExposure once",
            water.contains("float cameraExposure = getExposure();") &&
                water.contains("sampled /= max(cameraExposure, 1e-4);") &&
                water.contains("color *= cameraExposure;"),
        )
    }

    @Test
    fun unlitEnvironmentMaterialsDecodeSrgbUniformsAndApplyExposure() {
        val envMats = listOf("aurora_sky.mat", "god_rays.mat", "weather_precip.mat").map { it to mat(it) }
        for ((name, src) in envMats) {
            assertTrue("$name: must define srgbToLinear", src.contains("vec3 srgbToLinear(vec3 c)"))
            assertTrue(
                "$name: srgbToLinear must clamp negative inputs before pow",
                src.contains("max(c, vec3(0.0))"),
            )
            assertTrue(
                "$name: must scale linear radiance by getExposure()",
                src.contains("getExposure()"),
            )
        }

        val aurora = mat("aurora_sky.mat")
        assertTrue(
            "aurora_sky.mat must decode mixed aurora color via srgbToLinear before exposure scaling",
            aurora.contains("auroraCol = srgbToLinear(auroraCol);") &&
                aurora.contains("material.baseColor = vec4(auroraCol * getExposure() * alpha, alpha);"),
        )

        val godRays = mat("god_rays.mat")
        assertTrue(
            "god_rays.mat must decode uRayColor via srgbToLinear before exposure scaling",
            godRays.contains("vec3 rayCol = srgbToLinear(materialParams.uRayColor);") &&
                godRays.contains("material.baseColor = vec4(rayCol * getExposure() * intensity, intensity);"),
        )

        val weatherPrecip = mat("weather_precip.mat")
        assertTrue(
            "weather_precip.mat must decode uTint via srgbToLinear before applying linear uLightningBoost",
            weatherPrecip.contains("vec3 baseTint = srgbToLinear(materialParams.uTint);") &&
                weatherPrecip.contains("vec3 litTint = baseTint * (1.0 + materialParams.uLightningBoost * 0.65);") &&
                weatherPrecip.contains("material.baseColor = vec4(litTint * getExposure() * finalAlpha, finalAlpha);"),
        )
    }
}
