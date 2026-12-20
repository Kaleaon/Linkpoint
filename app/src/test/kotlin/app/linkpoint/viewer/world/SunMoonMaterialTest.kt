package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Sun/moon discs (design §6, sun/moon discs; session 214). The viewer draws the
 * discs as textured quads (`LLDrawPoolWLSky::renderHeavenlyBodies()`,
 * `lldrawpoolwlsky.cpp:354-468`, cf58687) — sun cross-faded by `blend_factor`,
 * moon × `moon_brightness` with the horizon fade, both gated on the body being
 * up. Linkpoint samples the same textures on the sky dome with the viewer's
 * quad UV math (`llvosky.cpp:1100-1142`). This pins `sky.mat`'s disc section
 * against that source:
 *
 * - no procedural discs: the ×8.0 sun multiplier, the ×3.0 moon multiplier,
 *   the smoothstep disc edges and the `sunBloom` core are all struck;
 * - sun: `mix(texA, texB, uSunBlend)` as-is, gated on `uUseSunTexture` +
 *   `uSunUp`, no horizon fade (`sun_fade` is computed in `sunDiscV.glsl:45`
 *   but never applied);
 * - moon: texture × `uMoonBrightness`, alpha × `fade =
 *   clamp(moon_dir.z² × 4, 0, 1)` while above the horizon, gated on
 *   `uUseMoonTexture` + `uMoonUp`, no cross-fade, no discard (a discard in
 *   the dome shader would punch a hole in the sky);
 * - `discUV` is the viewer's quad math: tangent-plane projection, half-tangents
 *   0.05 × scale (sun) / 0.045 × scale (moon), horizon enlargement 1.3× / 1.2×,
 *   zenith fallback at `bodyDir.z > 0.99`.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class SunMoonMaterialTest {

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

    private val src get() = mat("sky.mat")

    @Test fun uniformsAreTheViewers() {
        assertTrue("sun scale uniform", src.contains("{ type : float,  name : uSunScale }"))
        assertTrue("moon scale uniform", src.contains("{ type : float,  name : uMoonScale }"))
        assertTrue("sun sampler", src.contains("{ type : sampler2d, name : uSunTexture }"))
        assertTrue("next sun sampler", src.contains("{ type : sampler2d, name : uSunTextureNext }"))
        assertTrue("moon sampler", src.contains("{ type : sampler2d, name : uMoonTexture }"))
        assertTrue("sun blend uniform", src.contains("{ type : float,  name : uSunBlend }"))
        assertTrue("sun use flag", src.contains("{ type : float,  name : uUseSunTexture }"))
        assertTrue("moon use flag", src.contains("{ type : float,  name : uUseMoonTexture }"))
        assertFalse("no sun radius uniform", src.contains("name : uSunRadius"))
        assertFalse("no moon radius uniform", src.contains("name : uMoonRadius"))
    }

    @Test fun proceduralDiscsAreStruck() {
        // The ×8.0 sun multiplier and the ×3.0 moon multiplier have no viewer
        // counterpart; the smoothstep disc edges and the sunBloom core were
        // procedural invention. Assert on code, not comments: the .mat's own
        // comments name the struck values (the s194 trap).
        assertFalse("no ×8 sun multiplier", src.contains("* 8.0"))
        assertFalse("no ×3 moon multiplier", src.contains("* 3.0"))
        assertFalse("no procedural sun disc", src.contains("sunDisc = smoothstep"))
        assertFalse("no procedural moon disc", src.contains("moonDisc = smoothstep"))
        assertFalse("no sunBloom core", src.contains("sunBloom"))
    }

    @Test fun sunIsTextureAsIsCrossFaded() {
        // sunDiscF.glsl:40-42 — c = mix(texA, texB, blend_factor), no multiplier.
        assertTrue(
            "sun cross-fade mix",
            src.contains("vec4 sunTex = mix(texture(materialParams_uSunTexture, sunUV), texture(materialParams_uSunTextureNext, sunUV), materialParams.uSunBlend);"),
        )
        assertTrue("sun added by alpha", src.contains("color += sunTex.rgb * sunTex.a * sunMask;"))
        assertTrue("sun gated on fetch flag", src.contains("if (materialParams.uUseSunTexture > 0.5 && materialParams.uSunUp > 0.5) {"))
        assertFalse("no sun horizon fade", src.contains("c.a *= sun_fade"))
    }

    @Test fun moonIsBrightnessTimesFadeNoCrossFade() {
        // moonF.glsl:40-54 — fade = clamp(moon_dir.z² × 4, 0, 1) while above the
        // horizon; c.rgb *= moon_brightness; c.a *= fade. No alternate texture,
        // no blend uniform on the moon path.
        assertTrue(
            "moon fade formula",
            src.contains("if (moonDir.z > 0.0) fade = clamp(moonDir.z * moonDir.z * 4.0, 0.0, 1.0);"),
        )
        assertTrue(
            "moon brightness and fade",
            src.contains("color += moonTex.rgb * materialParams.uMoonBrightness * moonTex.a * fade * moonMask;"),
        )
        assertTrue("moon gated on fetch flag", src.contains("if (materialParams.uUseMoonTexture > 0.5 && materialParams.uMoonUp > 0.5) {"))
        assertFalse("no moon next sampler", src.contains("name : uMoonTextureNext"))
        // No discard: the .mat's comment names it (s194 trap) — assert on the statement.
        assertFalse("no discard in the dome shader", src.contains("discard;"))
    }

    @Test fun discUvIsTheViewersQuadMath() {
        // llvosky.cpp:1100-1142 — tangent-plane projection of the quad.
        assertTrue(
            "discUV helper",
            src.contains("vec2 discUV(vec3 dir, vec3 bodyDir, float halfTanX, float halfTanY) {"),
        )
        assertTrue("sun half-tangent 0.05", src.contains("float sunHalf = 0.05 * materialParams.uSunScale;"))
        assertTrue("moon half-tangent 0.045", src.contains("float moonHalf = 0.045 * materialParams.uMoonScale;"))
        assertTrue("horizon widen", src.contains("float sunHoriz = 1.0 + (1.0 - sunDir.z) * 0.3;"))
        assertTrue("horizon stretch", src.contains("float sunVert = 1.0 + (1.0 - sunDir.z) * 0.2;"))
        assertTrue("zenith fallback", src.contains("if (bodyDir.z > 0.99) right = cross(bodyDir, vec3(0.0, 1.0, 0.0));"))
        assertTrue("behind-plane guard", src.contains("if (d < 0.000001) return vec2(2.0);"))
        assertTrue("ray-plane intersection", src.contains("vec3 p = (dir - bodyDir * d) / d;"))
        // The discs are part of the sky colour and emit bounded linear HDR radiance into Filament ColorGrading.
        assertFalse("sky.mat must not call toneMapSky", src.contains("toneMapSky("))
        assertTrue("sky radiance clamped for bounded bloom", src.contains("color = clamp(color, vec3(0.0), vec3(6.0));"))
        assertTrue("discs output linear HDR radiance with the sky", src.contains("material.baseColor = vec4(color * getExposure(), 1.0);"))
    }
}
