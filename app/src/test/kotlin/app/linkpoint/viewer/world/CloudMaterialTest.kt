package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Clouds (design §6, clouds bullet; session 204). The viewer renders clouds as a
 * procedural shader layer on the sky dome (class1/deferred/cloudsV.glsl +
 * cloudsF.glsl at cf58687) — no puffs, no wind drift. This pins clouds.mat's
 * fragment shader against that source:
 *
 * - unlit transparent dome pass, no depth write, device vertex domain;
 * - discard when cloud_scale < 0.001 (cloudsF:146);
 * - dome UVs planar ((-z+1)/2, (-x+1)/2), flipped horizontally (SL-13084),
 *   scaled about 0.5 by cloud_scale; self-shadow offset from the light
 *   direction, small layer at 16x (cloudsV.glsl);
 * - altitude blend clamp((rel.z+512)/14400, 0, 1) with the max_y / -32000
 *   rel_pos clamps, 0 below the horizon (SL-11589, cloudsF:171-192);
 * - cloudDensity = 2 * (cloud_shadow - 0.25) (cloudsF:323); alpha1 with the
 *   *10*d1.z ramp and double 1-x^2 smoothing, alpha2 with *2.5*d1.z
 *   (cloudsF:358-388);
 * - colour (cloudColorSun*(1-alpha2) + cloudColorAmbient), clamped, *2.0,
 *   output as linear HDR radiance scaled by getExposure() (cloudsF:395-399);
 * - the two noise textures mixed by uBlendFactor (cloudsF cloudNoise:127-139).
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class CloudMaterialTest {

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

    private val src get() = mat("clouds.mat")

    @Test fun isUnlitTransparentDomePass() {
        assertTrue("unlit shading model", src.contains("shadingModel : unlit"))
        assertTrue("transparent blending", src.contains("blending : transparent"))
        assertTrue("no depth write", src.contains("depthWrite : false"))
        assertTrue("world vertex domain", src.contains("vertexDomain : world"))
        assertTrue("no culling", src.contains("culling : none"))
    }

    @Test fun discardsBelowMinimumCloudScale() {
        // cloudsF.glsl:147 — no cloud layer at all below this scale.
        assertTrue("discard threshold", src.contains("if (materialParams.uCloudScale < 0.001)"))
        assertTrue("discard", src.contains("discard;"))
    }

    @Test fun domeUvsMatchTheViewer() {
        // Z-up overhead cloud dome projection, horizontal flip (SL-13084), scale about 0.5.
        assertTrue("Z-up dome projection", src.contains("vec2 domePlane = dir.xy / (dir.z + 0.35);"))
        assertTrue("planar dome UVs", src.contains("vec2 uv = domePlane * 0.5 + 0.5;"))
        assertTrue("horizontal flip", src.contains("vec2 uv1 = vec2(-uv.x, uv.y);"))
        assertTrue("scale about 0.5 by cloud_scale", src.contains("uv1 = (uv1 - 0.5) / max(materialParams.uCloudScale, 0.05) + 0.5;"))
        assertTrue(
            "self-shadow offset from the light direction",
            src.contains("vec2 uv2 = uv1 + vec2(materialParams.uLightNorm.x, materialParams.uLightNorm.y) * 0.0125;"),
        )
        assertTrue("small layer at 16x", src.contains("vec2 uv3 = uv1 * 16.0;"))
        assertTrue("small self-shadow layer at 16x", src.contains("vec2 uv4 = uv2 * 16.0;"))
    }

    @Test fun altitudeBlendAndRelPosClamps() {
        // cloudsF.glsl:169-191, z-up as in atmosphere.glsl, with below-horizon discard.
        assertTrue("below-horizon discard", src.contains("if (dir.z <= 0.02)"))
        assertTrue("horizon fade", src.contains("float horizonFade = smoothstep(0.02, 0.18, dir.z);"))
        assertTrue("altitude blend", src.contains("float altitudeBlend = clamp(relPos.z / 14400.0, 0.0, 1.0);"))
        assertTrue("dome clamp", src.contains("relPos *= 14400.0 / max(relPos.z, 1.0);"))
    }

    @Test fun alphaFormulasMatchTheViewer() {
        // cloudsF.glsl:324, :359-389.
        assertTrue("cloud density", src.contains("float cloudDensity = 2.0 * (materialParams.uCloudShadow - 0.25);"))
        assertTrue(
            "alpha1 noise terms",
            src.contains("float alpha1 = (cloudNoise(uv1).x - 0.5) + (cloudNoise(uv3).x - 0.5) * materialParams.uCloudPosDensity2.z;"),
        )
        assertTrue(
            "alpha1 ramp *10*d1.z",
            src.contains("alpha1 = min(max(alpha1 + cloudDensity, 0.0) * 10.0 * materialParams.uCloudPosDensity1.z, 1.0);"),
        )
        assertTrue("alpha1 double smoothing", src.contains("alpha1 = 1.0 - alpha1 * alpha1;"))
        assertTrue("alpha1 takes the altitude blend and horizon fade", src.contains("alpha1 *= altitudeBlend * horizonFade;"))
        assertTrue("alpha2 noise term", src.contains("float alpha2 = cloudNoise(uv2).x - 0.5;"))
        assertTrue(
            "alpha2 ramp *2.5*d1.z",
            src.contains("alpha2 = min(max(alpha2 + cloudDensity, 0.0) * 2.5 * materialParams.uCloudPosDensity1.z, 1.0);"),
        )
    }

    @Test fun colourAndOutputMatchTheViewer() {
        // cloudsF.glsl:396-400 — sun-lit where unshadowed, ambient elsewhere, *2.0.
        assertTrue(
            "sun/ambient mix",
            src.contains("vec3 color = cloudColorSun * (1.0 - alpha2) + cloudColorAmbient;"),
        )
        assertTrue("colour clamped", src.contains("color = clamp(color, vec3(0.0), vec3(1.0));"))
        assertTrue("colour doubled", src.contains("color *= 2.0;"))
        assertTrue("hardware depth culling enabled", src.contains("depthCulling : true"))
        assertFalse("clouds.mat must not call toneMapSky", src.contains("toneMapSky("))
        assertTrue(
            "premultiplied exposed linear HDR output for Filament transparent blending",
            src.contains("material.baseColor = vec4(color * getExposure() * alpha1, alpha1);"),
        )
    }

    @Test fun noiseTexturesMixByBlendFactor() {
        // cloudsF.glsl cloudNoise:128-140.
        val fetches = Regex("texture\\(materialParams_uCloudNoise2?, ").findAll(src).count()
        assertTrue("expected 1 current-noise fetch in cloudNoise, found $fetches", fetches == 1)
        val nextFetches = Regex("texture\\(materialParams_uCloudNoiseNext, ").findAll(src).count()
        assertTrue("expected 1 next-noise fetch in cloudNoise, found $nextFetches", nextFetches == 1)
        assertTrue("mix by uBlendFactor", src.contains("return mix(a, b, materialParams.uBlendFactor);"))
    }

    @Test fun disturbanceAndDensityVarianceMatchTheViewer() {
        // cloudsF.glsl:334-353 — the *0.2 IS in the viewer, on uv1 only (session 207
        // spec-capture corrected the s206 gap text, which had it backwards).
        assertTrue(
            "disturbance definition",
            src.contains("vec2 disturbance = vec2(cloudNoise(uv1 / 8.0).x, cloudNoise((uv3 + uv1) / 16.0).x)"),
        )
        assertTrue(
            "disturbance2 definition",
            src.contains("vec2 disturbance2 = vec2(cloudNoise((uv1 + uv3) / 4.0).x, cloudNoise((uv4 + uv2) / 8.0).x)"),
        )
        assertTrue(
            "variance scale tail",
            src.contains("* materialParams.uCloudVariance * (1.0 - materialParams.uCloudScale * 0.25);"),
        )
        assertTrue(
            "uv1 takes d1.xy + disturbance * 0.2",
            src.contains("uv1 += materialParams.uCloudPosDensity1.xy + disturbance * 0.2;"),
        )
        assertTrue(
            "uv2 takes d1.xy only, no disturbance",
            src.contains("uv2 += materialParams.uCloudPosDensity1.xy;"),
        )
        assertTrue(
            "uv3 takes d2.xy only, no disturbance",
            src.contains("uv3 += materialParams.uCloudPosDensity2.xy;"),
        )
        assertTrue(
            "uv4 takes d2.xy only, no disturbance",
            src.contains("uv4 += materialParams.uCloudPosDensity2.xy;"),
        )
        // disturbance2 displaces no uv: it is used only in the density variance.
        // (The uv2/uv3/uv4 offset lines, between the uv1 offset and the density variance.)
        val offsets = src.substringAfter("uv1 += materialParams.uCloudPosDensity1.xy + disturbance * 0.2;")
            .substringBefore("float densityVariance")
        assertTrue("disturbance2 must not appear in any uv offset", !offsets.contains("disturbance2"))
        assertTrue(
            "density variance from the disturbance components, no fresh fetch",
            src.contains("float densityVariance = min(1.0, (disturbance.x * 2.0 + disturbance.y * 2.0 + disturbance2.x + disturbance2.y) * 4.0);"),
        )
        assertTrue(
            "density variance modulates cloudDensity",
            src.contains("cloudDensity *= 1.0 - densityVariance * densityVariance;"),
        )
    }

    @Test fun moonTermUsesTheViewerRuleNoDimming() {
        // cloudsF.glsl:205/:297 — sunlight is the full sunlight colour in both places;
        // getSunlightColor() returns mSunlightColor unscaled (llsettingssky.cpp:2169-2172)
        // and llsettingsvo.cpp:782-786 binds it straight. There is no *0.7 anywhere in
        // the cloud path; night kills the sun term via haze_glow = 0 (uSunMoonGlow < 1.0).
        assertTrue("no 0.7 moon dimming anywhere in the cloud shader", !src.contains("* 0.7"))
        assertTrue(
            "sunlight taken straight from the uniform (below-cloud)",
            src.contains("vec3 sunlight = materialParams.uSunlight;"),
        )
        assertTrue(
            "sunlight reset straight from the uniform (cloud section)",
            src.contains("sunlight = materialParams.uSunlight;"),
        )
    }
}
