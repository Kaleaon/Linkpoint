package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stars (design §6, stars; session 211). The viewer renders the star field as a
 * separate additive pass on the sky dome (`class1/deferred/starsV.glsl` +
 * `starsF.glsl` at cf58687) — 1000 billboard quads, bloom texture, no dedicated
 * star texture. This pins `stars.mat`'s shaders against that source:
 *
 * - unlit additive dome pass, no depth write, device vertex domain;
 * - vertex colour + uv0 required; far-plane pin (`pos.z = pos.w` → `clip.xyww`);
 * - slow Z rotation by `uStarAngle` (renderStarsDeferred, `gFrameTimeSeconds*0.01f`);
 * - `screenpos` from the unrotated position × 15000, `mod(time, 1.25)`;
 * - the two bloom textures mixed by `uBlendFactor`, × vertex colour;
 * - `factor = smoothstep(0, 0.9, custom_alpha)`, `col.a = (col.a * factor) * 32.0`,
 *   `col.a *= twinkle()` with `twinkle() = abs(fract(screenpos.x + screenpos.y))`;
 * - premultiplied alpha under additive blending (the viewer's `BT_ADD_WITH_ALPHA`);
 * - NO `toneMapSky` (the star term is a small additive term over the already
 *   tone-mapped sky) and NO uniform named `star_alpha` (`custom_alpha` is the
 *   only alpha uniform).
 *
 * The materials dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials`
 * by the sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`).
 */
class StarMaterialTest {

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

    private val src get() = mat("stars.mat")

    @Test fun isUnlitAdditiveDomePass() {
        assertTrue("unlit shading model", src.contains("shadingModel : unlit"))
        assertTrue("additive blending", src.contains("blending : add"))
        assertTrue("no depth write", src.contains("depthWrite : false"))
        assertTrue("world vertex domain", src.contains("vertexDomain : world"))
        assertTrue("no culling", src.contains("culling : none"))
        assertTrue("vertex colour required", src.contains("requires : [ color, uv0 ]"))
    }

    @Test fun uniformsAreTheViewers() {
        // There is no uniform named star_alpha in either viewer shader —
        // custom_alpha is the only alpha uniform (starsF.glsl:37).
        assertTrue("custom_alpha uniform", src.contains("{ type : float,  name : uCustomAlpha }"))
        assertFalse("no star_alpha uniform", src.contains("name : uStarAlpha"))
        assertTrue("star time uniform", src.contains("{ type : float,  name : uStarTime }"))
        assertTrue("star angle uniform", src.contains("{ type : float,  name : uStarAngle }"))
        assertTrue("blend factor uniform", src.contains("{ type : float,  name : uBlendFactor }"))
        assertTrue("bloom sampler", src.contains("{ type : sampler2d, name : uBloom }"))
        assertTrue("next bloom sampler", src.contains("{ type : sampler2d, name : uBloomNext }"))
    }

    @Test fun vertexPinsToFarPlaneAndRotatesAboutZ() {
        // Project onto the 1050m sky dome via Filament's active projection matrix so depth
        // culling occludes stars behind foreground geometry on both OpenGL ES and Vulkan.
        assertTrue("hardware depth culling enabled", src.contains("depthCulling : true"))
        assertTrue("projection-derived 1050m dome", src.contains("getWorldCameraPosition() + p * 1050.0"))
        assertFalse("must not use OpenGL near-plane clip.xyww under reversed-Z", src.contains("clip.xyww"))
        // lldrawpoolwlsky.cpp:267 — rotatef(gFrameTimeSeconds*0.01f, 0, 0, 1).
        assertTrue("Z rotation by uStarAngle", src.contains("p.xy = mat2(c, s, -s, c) * p.xy;"))
        // starsV.glsl:50-51 — screenpos from the UNROTATED position.
        assertTrue(
            "screenpos from unrotated position",
            src.contains("material.starScreenPos = vec4(getPosition().xy * 15000.0 * vec2(t, t), 0.0, 0.0);"),
        )
        assertTrue("time wraps at 1.25", src.contains("float t = mod(materialParams.uStarTime, 1.25);"))
    }

    @Test fun fragmentMatchesStarsF() {
        // starsF.glsl:52-55 — mix the two bloom textures, × vertex colour.
        // getUV0()/getColor() are read in the fragment shader directly (as
        // particle.mat does) — matc 1.53.4 has no getUV0() in the vertex stage.
        assertTrue("bloom mix", src.contains("vec4 col = mix(colA, colB, materialParams.uBlendFactor);"))
        assertTrue("bloom samplers", src.contains("vec4 colA = texture(materialParams_uBloom, getUV0());"))
        assertTrue("bloom srgb decode", src.contains("col.rgb = srgbToLinear(col.rgb);"))
        assertTrue("vertex colour srgb decode and multiply", src.contains("col.rgb *= srgbToLinear(getColor().rgb);"))
        // starsF.glsl:57-60 — the alpha ramp and the twinkle.
        assertTrue("smoothstep ramp", src.contains("float factor = smoothstep(0.0, 0.9, materialParams.uCustomAlpha);"))
        assertTrue("times 32 clamped", src.contains("col.a = clamp((col.a * factor) * 32.0, 0.0, 1.0);"))
        assertTrue("twinkle fract", src.contains("float d = fract(variable_starScreenPos.x + variable_starScreenPos.y);"))
        assertTrue("twinkle abs", src.contains("col.a *= abs(d);"))
    }

    @Test fun alphaIsPremultipliedAndNotToneMapped() {
        // Filament's `add` blending is ONE/ONE, so the shader premultiplies to
        // reproduce the viewer's BT_ADD_WITH_ALPHA — and does NOT tone-map the
        // small additive term (gamma-lifting it would brighten faint stars far
        // past the viewer).
        assertTrue("premultiplied exposed alpha", src.contains("material.baseColor = vec4(col.rgb * getExposure() * col.a, col.a);"))
        // Assert on the call, not the name: the .mat's own comment mentions
        // toneMapSky (the s194 trap — a comment tripped the same assertion there).
        assertFalse("no tone mapping on the star term", src.contains("toneMapSky("))
        assertFalse("no atmosphere include", src.contains("atmosphere.glsl"))
    }
}
