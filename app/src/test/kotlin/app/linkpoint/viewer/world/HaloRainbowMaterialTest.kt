package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Halo/rainbow (design §6, halo/rainbow — W-8; session 221). The viewer adds
 * `rainbow(optic_d)` and `halo22(optic_d)` to the sky colour
 * (`class1/deferred/skyF.glsl:79-103`, call site `:204-209`, cf58687), where
 * `optic_d` is the view direction dotted with the light direction. This pins
 * `sky.mat`'s halo/rainbow section against that source:
 *
 * - `rainbow()`: the angle remap (`clamp(-0.575 - d, 0, 1)`, stretch above
 *   0.25 by 4.2857), the droplet column (`(droplet_radius - 5) / 1024 + 0.5`),
 *   `pow(..., 1.8) * moisture_level`;
 * - `halo22()`: `v = sqrt(1 - clamp(d, 0.1, 1)²)`, sampled at `(0, v)`,
 *   `* ice_level` — no pow, no 22° constant anywhere (the ring is baked
 *   into the halo texture; "22°" exists only in the function name);
 * - both terms share one `optic_d = dot(dir, uLightNorm)` and are added to
 *   linear HDR `color` before Filament's `ColorGrading` pass; neither texture
 *   cross-fades (no next samplers, no blend uniform — like the moon, unlike
 *   the sun);
 * - the viewer's ×2/clamp-5 post-scale is NOT reproduced — Filament's
 *   `ColorGrading` pipeline tone-maps the linear HDR dome once per frame;
 * - the no-light hobble (both levels zeroed when neither body is up,
 *   `lldrawpoolwlsky.cpp:197-202`) lives in the renderer, not the shader.
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class HaloRainbowMaterialTest {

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
        assertTrue("rainbow sampler", src.contains("{ type : sampler2d, name : uRainbowTexture }"))
        assertTrue("halo sampler", src.contains("{ type : sampler2d, name : uHaloTexture }"))
        assertTrue("moisture uniform", src.contains("{ type : float,  name : uMoistureLevel }"))
        assertTrue("droplet uniform", src.contains("{ type : float,  name : uDropletRadius }"))
        assertTrue("ice uniform", src.contains("{ type : float,  name : uIceLevel }"))
        assertTrue("rainbow use flag", src.contains("{ type : float,  name : uUseRainbowTexture }"))
        assertTrue("halo use flag", src.contains("{ type : float,  name : uUseHaloTexture }"))
        assertFalse("no rainbow next sampler", src.contains("name : uRainbowTextureNext"))
        assertFalse("no halo next sampler", src.contains("name : uHaloTextureNext"))
        assertFalse("no rainbow blend uniform", src.contains("name : uRainbowBlend"))
        assertFalse("no halo blend uniform", src.contains("name : uHaloBlend"))
    }

    @Test fun opticDIsTheViewDirectionDottedWithTheLight() {
        // skyF.glsl:141, :204 — optic_d = rel_pos_lightnorm_dot. The trunk's
        // uLightNorm is already the light direction (sun if up, else moon).
        assertTrue(
            "optic_d",
            src.contains("float optic_d = dot(dir, normalize(materialParams.uLightNorm));"),
        )
        assertTrue("terms share one optic_d", src.contains("if (materialParams.uUseRainbowTexture > 0.5 || materialParams.uUseHaloTexture > 0.5) {"))
    }

    @Test fun rainbowIsTheViewersRemapAndPow() {
        // skyF.glsl:79-96 — d = clamp(-0.575 - d, 0, 1); interior =
        // max(0, d - 0.25) * 4.2857; d = clamp(d, 0, 0.25) + interior;
        // rad = (droplet_radius - 5) / 1024; pow(texture(..., vec2(rad + 0.5, d)).rgb, 1.8) * moisture.
        assertTrue(
            "rainbow remap",
            src.contains("float rd = clamp(-0.575 - optic_d, 0.0, 1.0);"),
        )
        assertTrue(
            "rainbow stretch",
            src.contains("float interior = max(0.0, rd - 0.25) * 4.2857;"),
        )
        assertTrue(
            "rainbow coord",
            src.contains("float rcoord = clamp(rd, 0.0, 0.25) + interior;"),
        )
        assertTrue(
            "droplet column",
            src.contains("float rad = (materialParams.uDropletRadius - 5.0) / 1024.0;"),
        )
        assertTrue(
            "rainbow sample",
            src.contains("vec3 rainbowTex = texture(materialParams_uRainbowTexture, vec2(rad + 0.5, rcoord)).rgb;"),
        )
        assertTrue(
            "rainbow pow and moisture",
            src.contains("color += pow(rainbowTex, vec3(1.8)) * materialParams.uMoistureLevel;"),
        )
        assertTrue(
            "rainbow gated on fetch flag",
            src.contains("if (materialParams.uUseRainbowTexture > 0.5) {"),
        )
    }

    @Test fun haloIsTheViewersSineSample() {
        // skyF.glsl:98-103 — d = clamp(d, 0.1, 1.0); v = sqrt(1 - d²);
        // texture(halo_map, vec2(0, v)).rgb * ice_level. No pow, and no 22°
        // constant anywhere in the file — the ring is in the texture.
        assertTrue(
            "halo clamp",
            src.contains("float hd = clamp(optic_d, 0.1, 1.0);"),
        )
        assertTrue(
            "halo sine",
            src.contains("float hv = sqrt(clamp(1.0 - hd * hd, 0.0, 1.0));"),
        )
        assertTrue(
            "halo sample",
            src.contains("vec3 haloTex = texture(materialParams_uHaloTexture, vec2(0.0, hv)).rgb;"),
        )
        assertTrue(
            "halo ice level",
            src.contains("color += haloTex * materialParams.uIceLevel;"),
        )
        assertTrue(
            "halo gated on fetch flag",
            src.contains("if (materialParams.uUseHaloTexture > 0.5) {"),
        )
        assertFalse("no 22-degree constant", src.contains("22.0"))
        // The viewer's ×2/clamp-5 post-scale is not reproduced — the trunk
        // tone-maps instead. Assert on the statement, not the comment (the
        // .mat's own comment names the struck scale, the s194 trap).
        assertFalse("no times-two post-scale", src.contains("color.rgb *= 2"))
        assertFalse("no clamp-five post-scale", src.contains("clamp(color.rgb, vec3(0), vec3(5))"))
        // The terms join the linear HDR sky colour before Filament ColorGrading, like the discs.
        assertFalse("sky.mat must not call toneMapSky", src.contains("toneMapSky("))
        assertTrue("terms output linear HDR radiance with the sky", src.contains("material.baseColor = vec4(color * getExposure(), 1.0);"))
    }
}
