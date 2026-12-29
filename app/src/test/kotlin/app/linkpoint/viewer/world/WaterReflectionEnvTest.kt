package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Water reflection env (design §6, W-3; session 209). The viewer's
 * probes-disabled water samples a single cubemap environment map —
 * class2/deferred/reflectionProbeF.glsl at cf58687, NOT
 * class2/environment/waterF.glsl (that file does not exist; the s208 note's
 * path was wrong, corrected session 209):
 *
 * - `uniform samplerCube environmentMap` (:30), `uniform mat3 env_mat` (:32);
 * - `refnormpersp = normalize(reflect(pos.xyz, norm.xyz))` (:42),
 *   `env_vec = env_mat * refnormpersp` (:43),
 *   `glossenv = srgb_to_linear(texture(environmentMap, env_vec).rgb)` (:44);
 * - final mix in class3 waterF.glsl: `radiance *= df2.y` (:324),
 *   `color = mix(fb.rgb, radiance, min(1, df2.x)) + punctual.rgb` (:327).
 *
 * Trunk translation, pinned here:
 *
 * - the cubemap is sampled with the world-space `reflectDir` and `env_mat`
 *   is the identity (the viewer's reflect is eye-space; the trunk's is
 *   already world-space and the cubemap is generated in world space, the
 *   same texture the skybox samples) — so no `env_mat` uniform exists;
 *   since session 249 the sample goes through `textureLod` with the
 *   probe-mip `uReflectionLod` (class3 `reflectionProbeF.glsl:749`,
 *   `lod = (1-gloss)*reflection_lods`), not a plain `texture` fetch;
 * - NO sRGB decode on the sample: the viewer decodes because ITS env map
 *   is sRGB-encoded; the trunk cubemap is LINEAR (pinned in
 *   DynamicCubemapTest), so the sample is tone-mapped like the analytic
 *   path instead;
 * - the analytic `atmosphereColor` path stays as the fallback behind
 *   `uUseEnvironmentMap` — the viewer has no shader-side fallback (the
 *   sample is unconditional), so the flag is a trunk addition, not a viewer
 *   behaviour;
 * - the reflection mix shape is unchanged (the viewer's waterF:327 shape),
 *   and the sun/moon glint is still added after the mix — since session
 *   249 as the GGX `punctual` term (the old `pow(..., 220) * 3.0` placeholder
 *   is gone; see WaterGlintMaterialTest for the GGX pins).
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class WaterReflectionEnvTest {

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

    @Test fun environmentMapDeclaredAsCubemap() {
        // reflectionProbeF.glsl:30 — samplerCube, not sampler2d.
        assertTrue(
            "uEnvironmentMap must be a samplerCubemap",
            src.contains("{ type : samplerCubemap, name : uEnvironmentMap }"),
        )
        assertTrue(
            "uUseEnvironmentMap flag declared",
            src.contains("{ type : float,  name : uUseEnvironmentMap }"),
        )
    }

    @Test fun cubemapSampledWithWorldSpaceReflectDirAndNoEnvMat() {
        // reflectionProbeF.glsl:42-43 — env_vec = env_mat * reflect(pos, norm);
        // the trunk's reflectDir is already world-space, so env_mat is the
        // identity and no such uniform is ever read — the comments may cite
        // the viewer's formula, but the shader must not reference it.
        // Since session 249 the fetch is textureLod with the probe-mip
        // uReflectionLod (class3 reflectionProbeF.glsl:749).
        assertTrue(
            "cubemap sampled with reflectDir",
            src.contains("textureLod(materialParams_uEnvironmentMap, reflectDir, materialParams.uReflectionLod)"),
        )
        assertFalse(
            "no env_mat uniform read — identity in the trunk",
            src.contains("materialParams_env_mat"),
        )
        assertFalse(
            "no env_mat parameter declared",
            src.contains("name : env_mat"),
        )
    }

    @Test fun sampleIsLinearNoSrgbDecode() {
        // reflectionProbeF.glsl:44 decodes sRGB because the viewer's env map
        // is sRGB-encoded; the trunk cubemap is LINEAR (DynamicCubemapTest),
        // so water.mat must decode nothing.
        assertFalse(
            "no srgb_to_linear anywhere in water.mat",
            src.contains("srgb_to_linear"),
        )
        assertFalse(
            "no linear_to_srgb anywhere in water.mat",
            src.contains("linear_to_srgb"),
        )
    }

    @Test fun cubemapSampleAndAnalyticPathStayLinearWithoutToneMapSky() {
        // Both reflection sources are linear scene-referred radiance and must
        // not apply toneMapSky before Filament's main-view ColorGrading pass.
        assertTrue(
            "cubemap sample stays linear",
            src.contains("skyReflection = textureLod(materialParams_uEnvironmentMap, reflectDir, materialParams.uReflectionLod).rgb;"),
        )
        assertTrue(
            "analytic path stays linear",
            src.contains("skyReflection = atmosphereColor(reflectDir);"),
        )
        assertFalse("water.mat must not call toneMapSky", src.contains("toneMapSky("))
    }

    @Test fun analyticFallbackBehindTheFlag() {
        // The viewer has no shader-side fallback (unconditional sample); the
        // flag is a trunk addition, and the analytic path must still be there.
        assertTrue(
            "flag gates the cubemap branch",
            src.contains("if (materialParams.uUseEnvironmentMap > 0.5) {"),
        )
        val uses = Regex("materialParams\\.uUseEnvironmentMap").findAll(src).count()
        assertTrue("uUseEnvironmentMap read exactly once (the branch), found $uses", uses == 1)
        assertTrue(
            "analytic fallback in the else branch",
            src.contains("skyReflection = atmosphereColor(reflectDir);"),
        )
    }

    @Test fun reflectionMixShapeUnchanged() {
        // waterF.glsl:324/327 — radiance *= df2.y, then mix(fb, radiance,
        // min(1, df2.x)) + punctual; the trunk's reflectance/radianceScale
        // are the df2.x/df2.y pair (see WaterNormalMapTest).
        assertTrue(
            "reflection mixes refracted with skyReflection by reflectance",
            src.contains("mix(refracted, skyReflection * radianceScale, reflectance * shoreFade)"),
        )
        assertTrue(
            "GGX punctual added after the mix (session 249, no placeholder glint)",
            src.contains("vec3 punctual = clamp(nDotL * specTerm, vec3(0.0), vec3(10.0)) * materialParams.uLightColor;"),
        )
        assertTrue(
            "colour is the mix plus punctual",
            src.contains("vec3 color = (refractionActive ? mix(shoreSceneColor, waterSurface, shoreFade) : waterSurface) + punctual;"),
        )
        assertFalse(
            "old pow-220 * 3.0 glint placeholder is gone",
            src.contains("glint * 3.0"),
        )
    }
}
