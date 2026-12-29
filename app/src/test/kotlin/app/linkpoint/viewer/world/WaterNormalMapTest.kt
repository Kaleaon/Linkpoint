package app.linkpoint.viewer.world

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Water normal maps (design §6, water normal maps bullet; session 201). The
 * viewer's surface is the EEP normal map, not analytic waves — the mapping
 * lives in water.mat's fragment shader, so this pins the shader source
 * itself against the pinned viewer (cf58687, waterV.glsl + waterF.glsl):
 *
 * - the three scrolling coordinate sets use the viewer's recipe (big 0.04 /
 *   waveDir1 / 0.055, little A (0.45, 0.9) / waveDir2 / 0.13, little B
 *   (0.1, 0.2) / waveDir1 / 0.1) with phase time uTime * 0.5, gated by
 *   uDynamicWaves — the Killer Frost dynamic-waves key (spec §3, Y = 0
 *   freezes the wave field; Y = 1 reproduces the viewer's phase time
 *   exactly);
 * - six fetches (three per map), decoded * 2.0 - 1.0, each layer mixed
 *   current/next by uWaterBlend, combined (wave1 + wave2*0.4*(1+T) +
 *   wave3*0.6*(1+T))*0.5 — T is the Killer Frost turbulence key (spec §3,
 *   uTurbulence); T = 0 reproduces the viewer's 0.4/0.6 weights exactly.
 * - normScale touches only the reflection normal (waterF:226-228), never the
 *   main surface normal (waterF:230);
 * - per-layer fresnel (waterF:162-179): df3 squared, df2.x the mix weight,
 *   df2.y the unsquared radiance scale;
 * - the analytic four-wave shader stays as the fallback behind
 *   uUseNormalMap, untouched in behaviour.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class WaterNormalMapTest {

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

    @Test fun scrollRecipeMatchesTheViewer() {
        // waterV.glsl:101-104; time is the draw pool's phase time, elapsed * 0.5.
        assertTrue("big wave scale 0.04, waveDir1, 0.055", src.contains("vWorld.xy * vec2(0.04, 0.04) + materialParams.uWaveDir1 * t * 0.055"))
        assertTrue("little A scale (0.45, 0.9), waveDir2, 0.13", src.contains("vWorld.xy * vec2(0.45, 0.9) + materialParams.uWaveDir2 * t * 0.13"))
        assertTrue("little B scale (0.1, 0.2), waveDir1, 0.1", src.contains("vWorld.xy * vec2(0.1, 0.2) + materialParams.uWaveDir1 * t * 0.1"))
        assertTrue(
            "phase time is elapsed * 0.5, gated by uDynamicWaves (Y = 1 is the viewer's phase time)",
            src.contains("float t = materialParams.uTime * 0.5 * materialParams.uDynamicWaves;"),
        )
    }

    @Test fun sixFetchesMixedPerLayerByWaterBlend() {
        // waterF.glsl generateWaveNormals:142-160 — three coords x two maps.
        val fetches = Regex("texture\\(materialParams_uNormalMap2?, ").findAll(src).count()
        assertTrue("expected 6 normal-map fetches, found $fetches", fetches == 6)
        assertTrue("samples decode * 2.0 - 1.0", src.contains(").rgb * 2.0 - 1.0"))
        assertTrue(
            "each layer mixes current/next by uWaterBlend",
            src.contains("materialParams.uWaterBlend"),
        )
        assertTrue(
            "wavef combination (wave1 + wave2*0.4*(1+T) + wave3*0.6*(1+T))*0.5",
            src.contains("vec3 wavef = (wave1 + wave2 * 0.4 * (1.0 + materialParams.uTurbulence) + wave3 * 0.6 * (1.0 + materialParams.uTurbulence)) * 0.5;"),
        )
    }

    @Test fun normalScaleTouchesOnlyTheReflectionNormal() {
        // waterF:226-228 vs :230 — the main normal is the unscaled field.
        assertTrue("main normal is the unscaled field", src.contains("normal = normalize(wavef);"))
        assertTrue("IBL normal scales by uNormalScaleMap", src.contains("vec3 waveIbl = wavef * materialParams.uNormalScaleMap;"))
        assertTrue("IBL normal z *= 2.0", src.contains("waveIbl.z *= 2.0;"))
        val uses = Regex("materialParams\\.uNormalScaleMap").findAll(src).count()
        assertTrue("uNormalScaleMap must be read exactly once (the IBL normal), found $uses", uses == 1)
    }

    @Test fun fresnelIsPerLayerWithSquaredDf3() {
        // waterF calculateFresnelFactors:162-179 — layer 2 averages wave2+wave3.
        assertTrue(
            "layer 2 averages wave2 and wave3",
            src.contains("dot(viewDir, (wave2 + wave3) * 0.5)"),
        )
        assertTrue("df3 is squared", src.contains("df3 *= df3;"))
        assertTrue(
            "df2.x is the reflection mix weight",
            src.contains("reflectance = min(1.0, df3.x + df3.y + df3.z);"),
        )
        assertTrue(
            "df2.y is the unsquared radiance scale",
            src.contains("radianceScale = max(0.0, fo - fs * dot(viewDir, normalize(wavef)));"),
        )
        assertTrue(
            "sky reflection is scaled by the radiance scale",
            src.contains("mix(refracted, skyReflection * radianceScale, reflectance * shoreFade)"),
        )
    }

    @Test fun analyticPathRemainsTheFallbackBehindTheFlag() {
        assertTrue("uUseNormalMap gates the map path", src.contains("if (materialParams.uUseNormalMap > 0.5)"))
        assertTrue("analytic slope computation retained", src.contains("vec3(-slope * materialParams.uNormalScale, 1.0)"))
        assertTrue("analytic fresnel retained", src.contains("float f1 = clamp(materialParams.uFresnelOffset - materialParams.uFresnelScale * cosV, 0.0, 1.0);"))
        assertTrue("analytic branch sets radiance scale 1.0", src.contains("radianceScale = 1.0;"))
        assertTrue("samplers declared", src.contains("{ type : sampler2d, name : uNormalMap }") && src.contains("{ type : sampler2d, name : uNormalMap2 }"))
    }
}
