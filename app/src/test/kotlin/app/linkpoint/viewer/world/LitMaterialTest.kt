package app.linkpoint.viewer.world

import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LegacyAlphaMode
import app.linkpoint.core.scene.LegacyMaterial
import app.linkpoint.core.scene.MatFileParser
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.viewer.world.LitMaterial.LitVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * The lit/unlit selection rule (design §6, Lumiya P3 s31 splice step 5). Pure Kotlin
 * over FaceAppearance, so it runs on the JVM with no Filament or Android runtime.
 */
class LitMaterialTest {

    private fun app(
        color: FloatArray = floatArrayOf(1f, 1f, 1f, 1f),
        glow: Float = 0f,
        fullbright: Boolean = false,
    ) = FaceAppearance(UUID(0, 0), color, 1f, 1f, glow, fullbright = fullbright)

    @Test
    fun plainOpaqueFaceIsLit() {
        assertTrue(LitMaterial.shouldUseLit(app(), blend = false))
    }

    @Test
    fun fullbrightFaceStaysUnlit() {
        assertFalse(LitMaterial.shouldUseLit(app(fullbright = true), blend = false))
    }

    @Test
    fun glowingOpaqueFaceIsLit() {
        // Design §6, E-5 emissive-alpha + PASS_GLOW (session 258): the
        // viewer's both-passes shape — a glowing opaque face renders in the
        // normal pool AND the glow pass (llvovolume.cpp:6940–6950), so lit
        // shading is preserved and the TE glow is an emissive additive in
        // prim_lit.mat (uGlow). Glow no longer forces UNLIT for OPAQUE.
        assertEquals(LitVariant.OPAQUE, LitMaterial.litVariant(app(glow = 0.5f), blend = false, AlphaMode.OPAQUE))
        assertEquals(LitVariant.OPAQUE, LitMaterial.litVariant(app(glow = 1.0f), blend = false, AlphaMode.OPAQUE))
        assertTrue(LitMaterial.shouldUseLit(app(glow = 0.5f), blend = false))
        // A zero glow is no glow.
        assertTrue(LitMaterial.shouldUseLit(app(glow = 0f), blend = false))
        // Fullbright still wins over glow.
        assertEquals(LitVariant.UNLIT, LitMaterial.litVariant(app(glow = 0.5f, fullbright = true), blend = false, AlphaMode.OPAQUE))
    }

    @Test
    fun glowingMaskFaceStaysMaskedLit() {
        // prim_lit_mask.mat now carries uGlow as an emissive additive, so
        // glowing MASK faces keep lit PBR shading + alpha cutout instead of
        // falling back to UNLIT. Fullbright still routes UNLIT.
        assertEquals(LitVariant.MASKED, LitMaterial.litVariant(app(glow = 0.5f), blend = false, AlphaMode.MASK))
        assertEquals(LitVariant.MASKED, LitMaterial.litVariant(app(glow = 0.5f), blend = true, AlphaMode.MASK))
        assertEquals(LitVariant.UNLIT, LitMaterial.litVariant(app(glow = 0.5f, fullbright = true), blend = false, AlphaMode.MASK))
        // No glow, no exclusion: a plain mask is still masked-lit.
        assertEquals(LitVariant.MASKED, LitMaterial.litVariant(app(glow = 0f), blend = false, AlphaMode.MASK))
    }

    @Test
    fun glowingBlendFaceUsesLitBlendWhenLit() {
        // prim_lit_blend carries uGlow as an emissive additive, so glowing
        // BLEND faces stay on LitVariant.BLEND unless fullbright or
        // allowLitBlend is disabled (Battery Saver / Low-tier fallback).
        assertEquals(LitVariant.BLEND, LitMaterial.litVariant(app(glow = 0.5f), blend = false, AlphaMode.BLEND))
        assertEquals(LitVariant.BLEND, LitMaterial.litVariant(app(glow = 0.5f), blend = true, AlphaMode.BLEND))
        assertEquals(LitVariant.UNLIT, LitMaterial.litVariant(app(glow = 0.5f, fullbright = true), blend = true, AlphaMode.BLEND))
        assertEquals(LitVariant.UNLIT, LitMaterial.litVariant(app(glow = 0.5f), blend = true, AlphaMode.BLEND, allowLitBlend = false))
    }

    @Test
    fun transparentFaceUsesLitBlendUnlessDisabled() {
        assertEquals(LitVariant.BLEND, LitMaterial.litVariant(app(color = floatArrayOf(1f, 1f, 1f, 0.5f)), blend = false))
        assertEquals(LitVariant.BLEND, LitMaterial.litVariant(app(), blend = true))
        assertTrue(LitMaterial.shouldUseLit(app(color = floatArrayOf(1f, 1f, 1f, 0.5f)), blend = false))
        assertTrue(LitMaterial.shouldUseLit(app(), blend = true))
        // Alpha just under the opaque threshold routes to lit BLEND; exactly at it is lit OPAQUE.
        assertEquals(LitVariant.BLEND, LitMaterial.litVariant(app(color = floatArrayOf(1f, 1f, 1f, 0.98f)), blend = false))
        assertEquals(LitVariant.OPAQUE, LitMaterial.litVariant(app(color = floatArrayOf(1f, 1f, 1f, 0.99f)), blend = false))
        // Battery Saver / Low-tier override falls back to UNLIT.
        assertEquals(LitVariant.UNLIT, LitMaterial.litVariant(app(color = floatArrayOf(1f, 1f, 1f, 0.5f)), blend = false, allowLitBlend = false))
    }

    @Test
    fun defaultsAreTheDesignValues() {
        // Pinned by spec-capture (session 182): LLGLTFMaterial's constructor sets
        // mMetallicFactor = mRoughnessFactor = 1.f (official viewer, pinned commit
        // cf58687, indra/llprimitive/llgltfmaterial.cpp) — the glTF spec defaults.
        assertEquals(1.0f, LitMaterial.ROUGHNESS_DEFAULT)
        assertEquals(1.0f, LitMaterial.METALLIC_DEFAULT)
    }

    // ---- Alpha mode / cutoff / double-sided (design §6, step 6; session 192) ----

    @Test
    fun maskFaceTakesMaskedLitVariant() {
        // Pinned llvovolume.cpp:5932-5935 — MASK is forced into the opaque PBR
        // pool, regardless of the TE alpha: a MASK face is lit even when its
        // face colour is semi-transparent or its texture has alpha.
        assertEquals(LitVariant.MASKED, LitMaterial.litVariant(app(), blend = false, AlphaMode.MASK))
        assertEquals(LitVariant.MASKED, LitMaterial.litVariant(app(color = floatArrayOf(1f, 1f, 1f, 0.5f)), blend = true, AlphaMode.MASK))
    }

    @Test
    fun maskExclusionsStillApply() {
        // Fullbright is checked before the alpha mode and stays unlit; glowing
        // MASK faces stay on LitVariant.MASKED because prim_lit_mask declares uGlow.
        assertEquals(LitVariant.UNLIT, LitMaterial.litVariant(app(fullbright = true), blend = false, AlphaMode.MASK))
        assertEquals(LitVariant.MASKED, LitMaterial.litVariant(app(glow = 0.5f), blend = false, AlphaMode.MASK))
    }

    @Test
    fun blendFaceTakesLitBlendVariantUnlessFullbrightOrFallback() {
        // AlphaMode.BLEND routes to LitVariant.BLEND when lit so glass, tinted
        // windows, and translucent hair receive IBL reflections and directional
        // lighting; fullbright or Battery Saver / Low-tier override falls back
        // to LitVariant.UNLIT.
        assertEquals(LitVariant.BLEND, LitMaterial.litVariant(app(), blend = false, AlphaMode.BLEND))
        assertEquals(LitVariant.BLEND, LitMaterial.litVariant(app(), blend = true, AlphaMode.BLEND))
        assertEquals(LitVariant.UNLIT, LitMaterial.litVariant(app(fullbright = true), blend = false, AlphaMode.BLEND))
        assertEquals(LitVariant.UNLIT, LitMaterial.litVariant(app(fullbright = true), blend = true, AlphaMode.BLEND))
        assertEquals(LitVariant.UNLIT, LitMaterial.litVariant(app(), blend = true, AlphaMode.BLEND, allowLitBlend = false))
    }

    @Test
    fun opaqueVariantRoutesSemiTransparentToLitBlendWhenAllowed() {
        assertEquals(LitVariant.OPAQUE, LitMaterial.litVariant(app(), blend = false, AlphaMode.OPAQUE))
        assertEquals(LitVariant.BLEND, LitMaterial.litVariant(app(), blend = true, AlphaMode.OPAQUE))
        assertEquals(LitVariant.BLEND, LitMaterial.litVariant(app(color = floatArrayOf(1f, 1f, 1f, 0.5f)), blend = false, AlphaMode.OPAQUE))
        assertEquals(LitVariant.UNLIT, LitMaterial.litVariant(app(), blend = true, AlphaMode.OPAQUE, allowLitBlend = false))
        assertEquals(
            LitVariant.UNLIT,
            LitMaterial.litVariant(app(color = floatArrayOf(1f, 1f, 1f, 0.5f)), blend = false, AlphaMode.OPAQUE, allowLitBlend = false),
        )
    }

    @Test
    fun minimumAlphaIsCutoffOnlyForMask() {
        // Pinned llfetchedgltfmaterial.cpp bind (:88-94): MASK sends the cutoff
        // as minimum_alpha; OPAQUE and BLEND send -1.0, which can never discard.
        assertEquals(0.3f, LitMaterial.minimumAlpha(AlphaMode.MASK, 0.3f))
        assertEquals(0.5f, LitMaterial.minimumAlpha(AlphaMode.MASK, 0.5f))
        assertEquals(-1.0f, LitMaterial.minimumAlpha(AlphaMode.OPAQUE, 0.5f))
        assertEquals(-1.0f, LitMaterial.minimumAlpha(AlphaMode.BLEND, 0.5f))
    }

    // ---- Base-color alpha multiplication (uColor uniform) ----

    @Test
    fun resolveLitColorPreservesFaceColorForDefaultNonPbr() {
        val face = app(color = floatArrayOf(0.8f, 0.6f, 0.4f, 0.75f))
        val resolved = ResolvedPbr.resolve(null, null)
        val uColor = LitMaterial.resolveLitColor(face, resolved)
        assertEquals(DynamicSH.srgbToLinear(0.8).toFloat(), uColor[0], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(0.6).toFloat(), uColor[1], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(0.4).toFloat(), uColor[2], 1e-6f)
        assertEquals(0.75f, uColor[3], 1e-6f)
    }

    @Test
    fun resolveLitColorMultipliesMaskedBaseColorFactorAlpha() {
        val face = app(color = floatArrayOf(0.8f, 0.6f, 0.4f, 1.0f))
        val resolved = ResolvedPbr.resolve(
            base = null,
            override = MaterialOverride(
                baseColor = floatArrayOf(0.5f, 0.5f, 0.5f, 0.3f),
                alphaMode = AlphaMode.MASK,
                alphaCutoff = 0.5f,
            ),
        )
        val uColor = LitMaterial.resolveLitColor(face, resolved)
        assertEquals(DynamicSH.srgbToLinear(0.8).toFloat() * 0.5f, uColor[0], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(0.6).toFloat() * 0.5f, uColor[1], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(0.4).toFloat() * 0.5f, uColor[2], 1e-6f)
        assertEquals(0.3f, uColor[3], 1e-6f)
        assertTrue("baseColorFactor alpha below cutoff must remain below cutoff", uColor[3] < resolved.alphaCutoff)
    }

    @Test
    fun resolveLitColorLinearizesSrgbBoundariesAndClampsNegativeRgbWhileKeepingAlphaLinear() {
        val resolved = ResolvedPbr.resolve(null, null)

        val lowAndMid = LitMaterial.resolveLitColor(
            app(color = floatArrayOf(0.0f, 0.04045f, 0.5f, 0.5f)),
            resolved,
        )
        assertEquals(0.0f, lowAndMid[0], 1e-6f)
        assertEquals((0.04045 / 12.92).toFloat(), lowAndMid[1], 1e-6f)
        assertEquals(0.21404114f, lowAndMid[2], 1e-6f)
        assertEquals(0.5f, lowAndMid[3], 1e-6f)

        val highAndNegative = LitMaterial.resolveLitColor(
            app(color = floatArrayOf(1.0f, -0.25f, -1.0f, 0.04045f)),
            resolved,
        )
        assertEquals(1.0f, highAndNegative[0], 1e-6f)
        assertEquals(0.0f, highAndNegative[1], 1e-6f)
        assertEquals(0.0f, highAndNegative[2], 1e-6f)
        assertEquals(0.04045f, highAndNegative[3], 1e-6f)
    }

    @Test
    fun resolveLitColorMultipliesFaceAndMaterialAlphaTogether() {
        val face = app(color = floatArrayOf(1f, 1f, 1f, 0.8f))
        val resolved = ResolvedPbr.resolve(
            base = null,
            override = MaterialOverride(
                baseColor = floatArrayOf(1f, 1f, 1f, 0.5f),
                alphaMode = AlphaMode.MASK,
            ),
        )
        val uColor = LitMaterial.resolveLitColor(face, resolved)
        assertEquals(0.4f, uColor[3], 1e-6f)
    }

    @Test
    fun resolveLitColorPreservesHiddenFaceZeroAlpha() {
        val hidden = app(color = floatArrayOf(1f, 1f, 1f, 0f))
        val resolved = ResolvedPbr.resolve(null, null)
        val uColor = LitMaterial.resolveLitColor(hidden, resolved)
        assertEquals(0f, uColor[3], 1e-6f)
    }

    @Test
    fun resolveMirrorColorLinearizesSrgbTintsClampsBoundsAndFixesOpaqueAlpha() {
        // Mid-grey 0.5 sRGB decodes to ~0.2140 linear; alpha is always 1f for opaque prim_mirror.
        val midGrey = LitMaterial.resolveMirrorColor(
            app(color = floatArrayOf(0.5f, 0.5f, 0.5f, 0.25f)),
        )
        assertEquals(0.21404114f, midGrey[0], 1e-6f)
        assertEquals(0.21404114f, midGrey[1], 1e-6f)
        assertEquals(0.21404114f, midGrey[2], 1e-6f)
        assertEquals(1f, midGrey[3], 1e-6f)

        // Dark tints and low-end linear segment boundary decode accurately; zero face alpha still yields 1f.
        val darkTint = LitMaterial.resolveMirrorColor(
            app(color = floatArrayOf(0.2f, 0.04045f, 0.0f, 0.0f)),
        )
        assertEquals(DynamicSH.srgbToLinear(0.2).toFloat(), darkTint[0], 1e-6f)
        assertEquals((0.04045 / 12.92).toFloat(), darkTint[1], 1e-6f)
        assertEquals(0.0f, darkTint[2], 1e-6f)
        assertEquals(1.0f, darkTint[3], 1e-6f)

        // Pure white and black remain exact.
        val white = LitMaterial.resolveMirrorColor(app(color = floatArrayOf(1f, 1f, 1f, 1f)))
        assertEquals(1f, white[0], 1e-6f)
        assertEquals(1f, white[1], 1e-6f)
        assertEquals(1f, white[2], 1e-6f)
        assertEquals(1f, white[3], 1e-6f)

        val black = LitMaterial.resolveMirrorColor(app(color = floatArrayOf(0f, 0f, 0f, 0f)))
        assertEquals(0f, black[0], 1e-6f)
        assertEquals(0f, black[1], 1e-6f)
        assertEquals(0f, black[2], 1e-6f)
        assertEquals(1f, black[3], 1e-6f)

        // Out-of-range RGB values clamp to 0..1 without NaN or overshoot.
        val clamped = LitMaterial.resolveMirrorColor(
            app(color = floatArrayOf(-0.25f, 1.5f, -1.0f, 0.5f)),
        )
        assertEquals(0f, clamped[0], 1e-6f)
        assertFalse(clamped[0].isNaN())
        assertEquals(1f, clamped[1], 1e-6f)
        assertEquals(0f, clamped[2], 1e-6f)
        assertFalse(clamped[2].isNaN())
        assertEquals(1f, clamped[3], 1e-6f)
    }

    @Test
    fun resolveLitColorLinearizesSrgbFaceTintsAndPreservesLinearBaseColor() {
        val defaultResolved = ResolvedPbr.resolve(null, null)

        // Mid-gray 0.5 sRGB decodes to ~0.2140 linear; alpha stays linear.
        val midGray = LitMaterial.resolveLitColor(
            app(color = floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f)),
            defaultResolved,
        )
        assertEquals(0.2140f, midGray[0], 1e-4f)
        assertEquals(0.2140f, midGray[1], 1e-4f)
        assertEquals(0.2140f, midGray[2], 1e-4f)
        assertEquals(0.5f, midGray[3], 1e-6f)

        // Boundary values 0 and 1 map cleanly to 0 and 1, and out-of-range floats clamp without NaN.
        val bounds = LitMaterial.resolveLitColor(
            app(color = floatArrayOf(0f, 1f, -0.25f, 1f)),
            defaultResolved,
        )
        assertEquals(0f, bounds[0], 1e-6f)
        assertEquals(1f, bounds[1], 1e-6f)
        assertEquals(0f, bounds[2], 1e-6f)
        assertFalse(bounds[2].isNaN())

        val upperClamp = LitMaterial.resolveLitColor(
            app(color = floatArrayOf(1.5f, 1f, 0f, 1f)),
            defaultResolved,
        )
        assertEquals(1f, upperClamp[0], 1e-6f)

        // Linear glTF baseColorFactor is not double-decoded when multiplied with white face tint.
        val linearPbr = ResolvedPbr.resolve(
            base = null,
            override = MaterialOverride(
                baseColor = floatArrayOf(0.5f, 0.25f, 0.1f, 0.8f),
            ),
        )
        val whiteFaceWithLinearPbr = LitMaterial.resolveLitColor(
            app(color = floatArrayOf(1f, 1f, 1f, 1f)),
            linearPbr,
        )
        assertEquals(0.5f, whiteFaceWithLinearPbr[0], 1e-6f)
        assertEquals(0.25f, whiteFaceWithLinearPbr[1], 1e-6f)
        assertEquals(0.1f, whiteFaceWithLinearPbr[2], 1e-6f)
        assertEquals(0.8f, whiteFaceWithLinearPbr[3], 1e-6f)
    }

    // ---- Static PBR shader KHR_texture_transform UV independence ----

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

    @Test
    fun staticLitShadersPreservePostTeUvBeforeSecondaryKhrTransforms() {
        val uvOverwritePattern = Regex("""\buv\s*=\s*khrUv\(""")
        for (name in listOf("prim_lit.mat", "prim_lit_mask.mat", "prim_lit_blend.mat")) {
            val src = mat(name)
            assertFalse(
                "$name: base-color khrUv must not overwrite post-TE uv in place",
                uvOverwritePattern.containsMatchIn(src),
            )
            assertTrue(
                "$name: base-color khrUv must be stored in baseUv",
                src.contains("vec2 baseUv = khrUv(uv, materialParams.uKhrXform, materialParams.uKhrRotation);"),
            )
            assertTrue(
                "$name: uTexture must sample with baseUv",
                src.contains("vec4 tex = texture(materialParams_uTexture, baseUv);"),
            )
            assertTrue(
                "$name: metallic-roughness khrUv must transform unmodified post-TE uv",
                src.contains("vec2 mruv = khrUv(uv, materialParams.uKhrMrXform, materialParams.uKhrMrRotation);"),
            )
            assertTrue(
                "$name: emissive khrUv must transform unmodified post-TE uv",
                src.contains("vec2 euv = khrUv(uv, materialParams.uKhrEmissiveXform, materialParams.uKhrEmissiveRotation);"),
            )
            assertTrue(
                "$name: uLegacyNormalUv parameter must be declared",
                src.contains("{ type : float,  name : uLegacyNormalUv }"),
            )
            assertTrue(
                "$name: teUv helper must use Second Life TextureEntry center pivot and (-sin, +sin) rotation",
                src.contains("return vec2(centered.x * cs - centered.y * sn, centered.x * sn + centered.y * cs) * repeat + vec2(0.5) + offset;"),
            )
            assertTrue(
                "$name: raw getUV0() must be preserved in rawUv before diffuse TE transform",
                src.contains("vec2 rawUv = getUV0();"),
            )
            assertTrue(
                "$name: legacy normal map must transform rawUv with teUv",
                src.contains("teUv(rawUv, materialParams.uKhrNormalXform.zw, materialParams.uKhrNormalXform.xy, materialParams.uKhrNormalRotation)"),
            )
            assertTrue(
                "$name: glTF normal khrUv must transform unmodified post-TE uv",
                src.contains("khrUv(uv, materialParams.uKhrNormalXform, materialParams.uKhrNormalRotation);"),
            )
            assertTrue(
                "$name: normal UV selection must branch on uLegacyNormalUv > 0.5",
                src.contains("vec2 nuv = materialParams.uLegacyNormalUv > 0.5"),
            )
            assertTrue(
                "$name: khrUv must use glTF KHR_texture_transform rotation matrix sign",
                src.contains("return vec2(kuv.x * kcs + kuv.y * ksn, -kuv.x * ksn + kuv.y * kcs) + xform.xy;"),
            )
        }
    }

    @Test
    fun legacyPrimPbrFallbackIsMatteDielectricAndPreservesFaceColor() {
        val fallback = LitMaterial.LEGACY_PRIM_PBR
        assertEquals(0.0f, fallback.metallic, 0f)
        assertTrue("Legacy prim fallback must be matte dielectric", fallback.roughness in 0.5f..1.0f)
        assertEquals(AlphaMode.OPAQUE, fallback.alphaMode)

        val face = app(color = floatArrayOf(0.8f, 0.6f, 0.4f, 0.75f))
        val uColor = LitMaterial.resolveLitColor(face, fallback)
        assertEquals(DynamicSH.srgbToLinear(0.8).toFloat(), uColor[0], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(0.6).toFloat(), uColor[1], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(0.4).toFloat(), uColor[2], 1e-6f)
        assertEquals(0.75f, uColor[3], 1e-6f)
    }

    @Test
    fun worldRendererResolvesNonPbrStaticFacesToDielectricWhilePreservingGltfPrecedence() {
        // Static non-PBR face without legacy material -> dielectric LEGACY_PRIM_PBR (metallic = 0.0f).
        val staticNonPbr = resolveEffectiveFacePbr(pbr = null, legacyMaterial = null, isBom = false, isGpuSkinned = false, hud = false)
        assertEquals(0.0f, staticNonPbr.metallic, 0f)
        assertEquals(LitMaterial.LEGACY_PRIM_PBR.roughness, staticNonPbr.roughness, 0f)

        // BoM / GPU-skinned non-PBR face without legacy material -> AVATAR_SKIN_PBR (metallic = 0.0f).
        val bomNonPbr = resolveEffectiveFacePbr(pbr = null, legacyMaterial = null, isBom = true, isGpuSkinned = false, hud = false)
        assertEquals(0.0f, bomNonPbr.metallic, 0f)
        assertEquals(LitMaterial.AVATAR_SKIN_PBR.roughness, bomNonPbr.roughness, 0f)

        // Non-PBR face with legacy Blinn-Phong material -> converted dielectric PBR with NormMap + roughness.
        val legacyNorm = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val legacyNormXform = TextureTransform(offsetU = 0.25f, scaleU = 2f, scaleV = 2f)
        val legacy = LegacyMaterial(
            diffuseAlphaMode = LegacyAlphaMode.EMISSIVE,
            normMap = legacyNorm,
            normTransform = legacyNormXform,
            specExp = 200,
            envIntensity = 80,
        )
        val fromLegacy = resolveEffectiveFacePbr(pbr = null, legacyMaterial = legacy)
        assertEquals(0.0f, fromLegacy.metallic, 0f)
        assertEquals(legacyNorm, fromLegacy.textures[TextureSlot.NORMAL])
        assertEquals(legacyNormXform, fromLegacy.transforms[TextureSlot.NORMAL])
        assertEquals(legacyNorm, resolveEffectiveNormalTextureId(pbr = null, legacyMaterial = legacy))
        assertNull(resolveEffectiveNormalTextureId(pbr = null, legacyMaterial = legacy, hud = true))
        assertTrue(resolveDiffuseAlphaEmissiveMask(pbr = null, legacyMaterial = legacy, hud = false))
        assertFalse(resolveDiffuseAlphaEmissiveMask(pbr = null, legacyMaterial = legacy, hud = true))
        assertTrue(resolveLegacyNormalUv(pbr = null, legacyMaterial = legacy, hud = false))
        assertFalse(resolveLegacyNormalUv(pbr = null, legacyMaterial = legacy, hud = true))
        assertFalse(resolveLegacyNormalUv(pbr = null, legacyMaterial = LegacyMaterial(normMap = null), hud = false))
        assertFalse(resolveLegacyNormalUv(pbr = null, legacyMaterial = null, hud = false))

        // Explicit glTF PBR (even with default metallic = 1.0f) strictly overrides legacy material.
        val explicitGltf = ResolvedPbr.resolve(null, null)
        assertEquals(1.0f, explicitGltf.metallic, 0f)
        val withGltf = resolveEffectiveFacePbr(pbr = explicitGltf, legacyMaterial = legacy)
        assertEquals(1.0f, withGltf.metallic, 0f)
        assertNull(resolveEffectiveNormalTextureId(pbr = explicitGltf, legacyMaterial = legacy))
        assertFalse(resolveDiffuseAlphaEmissiveMask(pbr = explicitGltf, legacyMaterial = legacy, hud = false))
        assertFalse(resolveLegacyNormalUv(pbr = explicitGltf, legacyMaterial = legacy, hud = false))
    }

    @Test
    fun hudFacesWithLegacyMaterialsUseUnlitAlphaRoutingWithoutLegacyNormalOrSpecularMaps() {
        val legacyNorm = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444")
        val legacySpec = UUID.fromString("bbbbbbbb-1111-2222-3333-444444444444")
        val legacyMask = LegacyMaterial(
            diffuseAlphaMode = LegacyAlphaMode.MASK,
            alphaMaskCutoff = 128,
            normMap = legacyNorm,
            specMap = legacySpec,
            specExp = 200,
            envIntensity = 128,
        )
        val legacyNone = legacyMask.copy(diffuseAlphaMode = LegacyAlphaMode.NONE)
        val legacyEmissive = legacyMask.copy(diffuseAlphaMode = LegacyAlphaMode.EMISSIVE)

        // Legacy normal and specular maps are skipped on HUD faces, and effective PBR stays matte fallback.
        assertNull(resolveEffectiveNormalTextureId(pbr = null, legacyMaterial = legacyMask, hud = true))
        assertNull(resolveEffectiveMrOrSpecTextureId(pbr = null, legacyMaterial = legacyMask, hud = true))
        assertFalse(resolveLegacySpecularMode(pbr = null, legacyMaterial = legacyMask, hud = true))
        assertFalse(resolveDiffuseAlphaEmissiveMask(pbr = null, legacyMaterial = legacyEmissive, hud = true))
        assertFalse(resolveLegacyNormalUv(pbr = null, legacyMaterial = legacyMask, hud = true))
        assertEquals(
            LitMaterial.LEGACY_PRIM_PBR,
            resolveEffectiveFacePbr(pbr = null, legacyMaterial = legacyMask, hud = true),
        )

        // Legacy HUD alpha modes route strictly to Filament's unlit HUD shader permutations.
        val opaqueResolved = AlphaResolver.resolve(
            hud = true,
            faceAlpha = 1f,
            textureHasAlpha = true,
            legacyAlphaMode = legacyNone.diffuseAlphaMode,
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE,
            WorldRenderOptimization.selectFilamentFaceShader(
                resolvedAlpha = opaqueResolved,
                fullbright = false,
                glow = 0f,
                hud = true,
                allowLitBlend = true,
                allowLit = true,
            ),
        )

        val maskResolved = AlphaResolver.resolve(
            hud = true,
            faceAlpha = 1f,
            textureHasAlpha = true,
            legacyAlphaMode = legacyMask.diffuseAlphaMode,
            legacyAlphaCutoff = legacyMask.normalizedAlphaCutoff,
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_MASK,
            WorldRenderOptimization.selectFilamentFaceShader(
                resolvedAlpha = maskResolved,
                fullbright = false,
                glow = 0f,
                hud = true,
                allowLitBlend = true,
                allowLit = true,
            ),
        )
        assertEquals(128f / 255f, maskResolved.alphaCutoff, 1e-6f)

        val emissiveResolved = AlphaResolver.resolve(
            hud = true,
            faceAlpha = 1f,
            textureHasAlpha = true,
            legacyAlphaMode = legacyEmissive.diffuseAlphaMode,
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE,
            WorldRenderOptimization.selectFilamentFaceShader(
                resolvedAlpha = emissiveResolved,
                fullbright = false,
                glow = 0f,
                hud = true,
                allowLitBlend = true,
                allowLit = true,
            ),
        )
    }

    @Test
    fun resolveFaceDoubleSidedAlwaysEnablesDoubleSidedForHudAndPreservesPbrFlagForWorldFaces() {
        assertTrue(resolveFaceDoubleSided(hud = true, effectivePbrDoubleSided = false))
        assertTrue(resolveFaceDoubleSided(hud = true, effectivePbrDoubleSided = true))
        assertFalse(resolveFaceDoubleSided(hud = false, effectivePbrDoubleSided = false))
        assertTrue(resolveFaceDoubleSided(hud = false, effectivePbrDoubleSided = true))
    }

    @Test
    fun litMaterialKeysSeparateEmissiveMaskInstancesAcrossOpaqueMaskedAndBlend() {
        val face = app()
        val pbr = LitMaterial.LEGACY_PRIM_PBR
        val xform = TextureTransform()

        val opaqueOff = LitMaterialKey.ofOpaque(face, 1L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, emissiveMask = false)
        val opaqueOn = LitMaterialKey.ofOpaque(face, 1L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, emissiveMask = true)
        assertNotEquals(opaqueOff, opaqueOn)

        val maskedOff = LitMaterialKey.ofMasked(face, 1L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, cutoff = 0.5f, emissiveMask = false)
        val maskedOn = LitMaterialKey.ofMasked(face, 1L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, cutoff = 0.5f, emissiveMask = true)
        assertNotEquals(maskedOff, maskedOn)

        val blendOff = LitMaterialKey.ofBlend(face, 1L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, emissiveMask = false)
        val blendOn = LitMaterialKey.ofBlend(face, 1L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, emissiveMask = true)
        assertNotEquals(blendOff, blendOn)
    }

    @Test
    fun litMaterialKeysSeparateLegacyNormalUvInstancesAcrossOpaqueMaskedAndBlend() {
        val face = app()
        val pbr = LitMaterial.LEGACY_PRIM_PBR
        val xform = TextureTransform(offsetU = 0.1f, scaleU = 2f, scaleV = 3f, rotation = 0.5f)

        val opaqueGltf = LitMaterialKey.ofOpaque(face, 1L, pbr, xform, 2L, xform, 0L, xform, 0L, xform, legacyNormalUv = false)
        val opaqueLegacy = LitMaterialKey.ofOpaque(face, 1L, pbr, xform, 2L, xform, 0L, xform, 0L, xform, legacyNormalUv = true)
        assertNotEquals(opaqueGltf, opaqueLegacy)

        val maskedGltf = LitMaterialKey.ofMasked(face, 1L, pbr, xform, 2L, xform, 0L, xform, 0L, xform, cutoff = 0.5f, legacyNormalUv = false)
        val maskedLegacy = LitMaterialKey.ofMasked(face, 1L, pbr, xform, 2L, xform, 0L, xform, 0L, xform, cutoff = 0.5f, legacyNormalUv = true)
        assertNotEquals(maskedGltf, maskedLegacy)

        val blendGltf = LitMaterialKey.ofBlend(face, 1L, pbr, xform, 2L, xform, 0L, xform, 0L, xform, legacyNormalUv = false)
        val blendLegacy = LitMaterialKey.ofBlend(face, 1L, pbr, xform, 2L, xform, 0L, xform, 0L, xform, legacyNormalUv = true)
        assertNotEquals(blendGltf, blendLegacy)
    }

    @Test
    fun litShadersDeclareEmissiveMaskAndAddDiffuseAlphaEmissiveBeforeAssignment() {
        for (name in listOf("prim_lit.mat", "prim_lit_mask.mat", "prim_lit_blend.mat")) {
            val src = mat(name)
            assertTrue("$name: uEmissiveMask parameter", src.contains("{ type : float,  name : uEmissiveMask }"))
            val guardIdx = src.indexOf("if (materialParams.uEmissiveMask > 0.5)")
            val addIdx = src.indexOf("emissive += c.rgb * tex.a;")
            val assignIdx = src.indexOf("material.emissive = vec4(emissive, 1.0);")
            assertTrue("$name: uEmissiveMask guard present", guardIdx >= 0)
            assertTrue("$name: emissive += c.rgb * tex.a present after guard", addIdx > guardIdx)
            assertTrue("$name: emissive mask additive precedes material.emissive assignment", addIdx < assignIdx)
        }
    }

    @Test
    fun litMaterialKeysSeparateDistinctNormalOcclusionAndEmissiveScalars() {
        val face = app()
        val xform = TextureTransform()
        val basePbr = ResolvedPbr.resolve(null, null)
        val scaledNormal = basePbr.copy(normalScale = 0.25f)
        val scaledOcclusion = basePbr.copy(occlusionStrength = 0.4f)
        val scaledEmissive = basePbr.copy(emissiveStrength = 3.0f)

        assertNotEquals(
            LitMaterialKey.ofOpaque(face, 1L, basePbr, xform, 2L, xform, 3L, xform, 4L, xform),
            LitMaterialKey.ofOpaque(face, 1L, scaledNormal, xform, 2L, xform, 3L, xform, 4L, xform),
        )
        assertNotEquals(
            LitMaterialKey.ofOpaque(face, 1L, basePbr, xform, 2L, xform, 3L, xform, 4L, xform),
            LitMaterialKey.ofOpaque(face, 1L, scaledOcclusion, xform, 2L, xform, 3L, xform, 4L, xform),
        )
        assertNotEquals(
            LitMaterialKey.ofOpaque(face, 1L, basePbr, xform, 2L, xform, 3L, xform, 4L, xform),
            LitMaterialKey.ofOpaque(face, 1L, scaledEmissive, xform, 2L, xform, 3L, xform, 4L, xform),
        )

        assertNotEquals(
            LitMaterialKey.ofMasked(face, 1L, basePbr, xform, 2L, xform, 3L, xform, 4L, xform, cutoff = 0.5f),
            LitMaterialKey.ofMasked(face, 1L, scaledNormal, xform, 2L, xform, 3L, xform, 4L, xform, cutoff = 0.5f),
        )
        assertNotEquals(
            LitMaterialKey.ofMasked(face, 1L, basePbr, xform, 2L, xform, 3L, xform, 4L, xform, cutoff = 0.5f),
            LitMaterialKey.ofMasked(face, 1L, scaledOcclusion, xform, 2L, xform, 3L, xform, 4L, xform, cutoff = 0.5f),
        )
        assertNotEquals(
            LitMaterialKey.ofMasked(face, 1L, basePbr, xform, 2L, xform, 3L, xform, 4L, xform, cutoff = 0.5f),
            LitMaterialKey.ofMasked(face, 1L, scaledEmissive, xform, 2L, xform, 3L, xform, 4L, xform, cutoff = 0.5f),
        )

        assertNotEquals(
            LitMaterialKey.ofBlend(face, 1L, basePbr, xform, 2L, xform, 3L, xform, 4L, xform),
            LitMaterialKey.ofBlend(face, 1L, scaledNormal, xform, 2L, xform, 3L, xform, 4L, xform),
        )
        assertNotEquals(
            LitMaterialKey.ofBlend(face, 1L, basePbr, xform, 2L, xform, 3L, xform, 4L, xform),
            LitMaterialKey.ofBlend(face, 1L, scaledOcclusion, xform, 2L, xform, 3L, xform, 4L, xform),
        )
        assertNotEquals(
            LitMaterialKey.ofBlend(face, 1L, basePbr, xform, 2L, xform, 3L, xform, 4L, xform),
            LitMaterialKey.ofBlend(face, 1L, scaledEmissive, xform, 2L, xform, 3L, xform, 4L, xform),
        )
    }

    @Test
    fun resolveLitEmissiveAppliesHdrEmissiveStrengthOnCpu() {
        val pbr = ResolvedPbr.resolve(null, null).copy(
            emissive = floatArrayOf(0.5f, 0.25f, 1.0f),
            emissiveStrength = 4.0f,
        )
        val uEmissive = LitMaterial.resolveLitEmissive(pbr)
        assertEquals(2.0f, uEmissive[0], 1e-6f)
        assertEquals(1.0f, uEmissive[1], 1e-6f)
        assertEquals(4.0f, uEmissive[2], 1e-6f)

        val negativeStrength = pbr.copy(emissiveStrength = -2.0f)
        val clamped = LitMaterial.resolveLitEmissive(negativeStrength)
        assertEquals(0f, clamped[0], 1e-6f)
        assertEquals(0f, clamped[1], 1e-6f)
        assertEquals(0f, clamped[2], 1e-6f)
    }

    @Test
    fun litShadersApplyNormalScaleBeforeNormalizeAndMixOcclusionStrength() {
        for (name in listOf("prim_lit.mat", "prim_lit_mask.mat", "prim_lit_blend.mat")) {
            val src = mat(name)
            assertTrue("$name: uNormalScale parameter", src.contains("{ type : float,  name : uNormalScale }"))
            assertTrue("$name: uOcclusionStrength parameter", src.contains("{ type : float,  name : uOcclusionStrength }"))
            val scaleIdx = src.indexOf("n.xy *= materialParams.uNormalScale;")
            val normIdx = src.indexOf("material.normal = normalize(n);")
            assertTrue("$name: normal XY scaling present", scaleIdx >= 0)
            assertTrue("$name: normal XY scaling precedes normalize(n)", normIdx > scaleIdx)
            assertTrue(
                "$name: occlusion mixes with uOcclusionStrength",
                src.contains("material.ambientOcclusion = mix(1.0, packedOcc, materialParams.uOcclusionStrength);") &&
                    src.contains("material.ambientOcclusion = mix(1.0, occSample, materialParams.uOcclusionStrength);"),
            )
        }
    }

    @Test
    fun legacySpecularRoutingRespectsGltfPrecedenceAndHudExclusion() {
        val legacySpecUuid = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444")
        val gltfMrUuid = UUID.fromString("bbbbbbbb-5555-6666-7777-888888888888")
        val specXform = TextureTransform(offsetU = 0.2f, offsetV = -0.1f, scaleU = 3f, scaleV = 2f, rotation = 0.5f)
        val legacy = LegacyMaterial(
            specMap = legacySpecUuid,
            specTransform = specXform,
            specColorR = 0.8f,
            specColorG = 0.5f,
            specColorB = 0.2f,
            specExp = 180,
            envIntensity = 96,
        )

        // Non-HUD legacy face routes SpecMap into the MR slot and enables legacy specular mode.
        assertEquals(legacySpecUuid, resolveEffectiveMrOrSpecTextureId(pbr = null, legacyMaterial = legacy, hud = false))
        assertTrue(resolveLegacySpecularMode(pbr = null, legacyMaterial = legacy, hud = false))
        val fromLegacy = resolveEffectiveFacePbr(pbr = null, legacyMaterial = legacy, hud = false)
        assertEquals(legacySpecUuid, fromLegacy.legacySpecular?.specMap)
        assertEquals(specXform, fromLegacy.legacySpecular?.specTransform)

        // HUD faces skip legacy specular resolution entirely.
        assertNull(resolveEffectiveMrOrSpecTextureId(pbr = null, legacyMaterial = legacy, hud = true))
        assertFalse(resolveLegacySpecularMode(pbr = null, legacyMaterial = legacy, hud = true))
        assertNull(resolveEffectiveFacePbr(pbr = null, legacyMaterial = legacy, hud = true).legacySpecular)

        // Explicit glTF PBR (with or without MR texture) strictly overrides legacy SpecMap.
        val gltfNoMr = ResolvedPbr.resolve(null, null)
        assertNull(resolveEffectiveMrOrSpecTextureId(pbr = gltfNoMr, legacyMaterial = legacy, hud = false))
        assertFalse(resolveLegacySpecularMode(pbr = gltfNoMr, legacyMaterial = legacy, hud = false))
        assertNull(resolveEffectiveFacePbr(pbr = gltfNoMr, legacyMaterial = legacy, hud = false).legacySpecular)

        val gltfWithMr = gltfNoMr.copy(textures = mapOf(TextureSlot.METALLIC_ROUGHNESS to gltfMrUuid))
        assertEquals(gltfMrUuid, resolveEffectiveMrOrSpecTextureId(pbr = gltfWithMr, legacyMaterial = legacy, hud = false))
        assertFalse(resolveLegacySpecularMode(pbr = gltfWithMr, legacyMaterial = legacy, hud = false))
    }

    @Test
    fun litMaterialKeysSeparateLegacySpecularInstancesAcrossOpaqueMaskedAndBlend() {
        val face = app()
        val xform = TextureTransform(offsetU = 0.1f, scaleU = 2f, scaleV = 2f)
        val gltfPbr = LitMaterial.LEGACY_PRIM_PBR
        val legacyBase = LegacyMaterial(
            specColorR = 1.0f,
            specColorG = 0.8f,
            specColorB = 0.6f,
            specExp = 128,
            envIntensity = 64,
        )
        val legacyPbr = legacyBase.toDielectricPbr()
        val legacyDiffColor = legacyBase.copy(specColorB = 0.2f).toDielectricPbr()
        val legacyDiffExp = legacyBase.copy(specExp = 220).toDielectricPbr()
        val legacyDiffEnv = legacyBase.copy(envIntensity = 200).toDielectricPbr()

        // Opaque cache separation
        val opaqueGltf = LitMaterialKey.ofOpaque(face, 1L, gltfPbr, xform, 0L, xform, 5L, xform, 0L, xform)
        val opaqueLegacy = LitMaterialKey.ofOpaque(face, 1L, legacyPbr, xform, 0L, xform, 5L, xform, 0L, xform)
        assertNotEquals(opaqueGltf, opaqueLegacy)
        assertNotEquals(opaqueLegacy, LitMaterialKey.ofOpaque(face, 1L, legacyDiffColor, xform, 0L, xform, 5L, xform, 0L, xform))
        assertNotEquals(opaqueLegacy, LitMaterialKey.ofOpaque(face, 1L, legacyDiffExp, xform, 0L, xform, 5L, xform, 0L, xform))
        assertNotEquals(opaqueLegacy, LitMaterialKey.ofOpaque(face, 1L, legacyDiffEnv, xform, 0L, xform, 5L, xform, 0L, xform))

        // Masked cache separation
        val maskedGltf = LitMaterialKey.ofMasked(face, 1L, gltfPbr, xform, 0L, xform, 5L, xform, 0L, xform, cutoff = 0.5f)
        val maskedLegacy = LitMaterialKey.ofMasked(face, 1L, legacyPbr, xform, 0L, xform, 5L, xform, 0L, xform, cutoff = 0.5f)
        assertNotEquals(maskedGltf, maskedLegacy)
        assertNotEquals(maskedLegacy, LitMaterialKey.ofMasked(face, 1L, legacyDiffColor, xform, 0L, xform, 5L, xform, 0L, xform, cutoff = 0.5f))
        assertNotEquals(maskedLegacy, LitMaterialKey.ofMasked(face, 1L, legacyDiffExp, xform, 0L, xform, 5L, xform, 0L, xform, cutoff = 0.5f))
        assertNotEquals(maskedLegacy, LitMaterialKey.ofMasked(face, 1L, legacyDiffEnv, xform, 0L, xform, 5L, xform, 0L, xform, cutoff = 0.5f))

        // Blend cache separation
        val blendGltf = LitMaterialKey.ofBlend(face, 1L, gltfPbr, xform, 0L, xform, 5L, xform, 0L, xform)
        val blendLegacy = LitMaterialKey.ofBlend(face, 1L, legacyPbr, xform, 0L, xform, 5L, xform, 0L, xform)
        assertNotEquals(blendGltf, blendLegacy)
        assertNotEquals(blendLegacy, LitMaterialKey.ofBlend(face, 1L, legacyDiffColor, xform, 0L, xform, 5L, xform, 0L, xform))
        assertNotEquals(blendLegacy, LitMaterialKey.ofBlend(face, 1L, legacyDiffExp, xform, 0L, xform, 5L, xform, 0L, xform))
        assertNotEquals(blendLegacy, LitMaterialKey.ofBlend(face, 1L, legacyDiffEnv, xform, 0L, xform, 5L, xform, 0L, xform))
    }

    @Test
    fun litMaterialKeyFactoriesDifferOnlyInMaskedBlendedAndCutoff() {
        val face = FaceAppearance(
            textureId = UUID(1, 2),
            color = floatArrayOf(0.2f, 0.4f, 0.6f, 0.8f),
            repeatU = 2.5f,
            repeatV = 3.5f,
            glow = 0.35f,
            offsetU = 0.15f,
            offsetV = -0.25f,
            rotation = 0.75f,
        )
        val legacySpec = LegacyMaterial(
            specColorR = 0.9f,
            specColorG = 0.7f,
            specColorB = 0.5f,
            specExp = 192,
            envIntensity = 80,
        )
        val pbr = ResolvedPbr.resolve(null, null).copy(
            roughness = 0.33f,
            metallic = 0.77f,
            baseColor = floatArrayOf(0.11f, 0.22f, 0.33f, 0.44f),
            emissive = floatArrayOf(0.55f, 0.66f, 0.77f),
            doubleSided = true,
            normalScale = 0.6f,
            occlusionStrength = 0.45f,
            emissiveStrength = 2.5f,
            legacySpecular = legacySpec.toDielectricPbr().legacySpecular,
        )
        val khrBase = TextureTransform(offsetU = 0.1f, offsetV = 0.2f, scaleU = 1.5f, scaleV = 2.5f, rotation = 0.3f)
        val khrNormal = TextureTransform(offsetU = 0.3f, offsetV = 0.4f, scaleU = 2.0f, scaleV = 3.0f, rotation = 0.6f)
        val khrMr = TextureTransform(offsetU = 0.5f, offsetV = 0.6f, scaleU = 2.5f, scaleV = 3.5f, rotation = 0.9f)
        val khrEmissive = TextureTransform(offsetU = 0.7f, offsetV = 0.8f, scaleU = 3.0f, scaleV = 4.0f, rotation = 1.2f)
        val khrOcclusion = TextureTransform(offsetU = 0.2f, offsetV = 0.3f, scaleU = 1.2f, scaleV = 1.8f, rotation = 0.4f)

        val opaque = LitMaterialKey.ofOpaque(
            app = face,
            textureNative = 11L,
            resolved = pbr,
            khrBase = khrBase,
            normalNative = 22L,
            khrNormal = khrNormal,
            mrNative = 33L,
            khrMr = khrMr,
            emissiveNative = 44L,
            khrEmissive = khrEmissive,
            emissiveMask = true,
            legacyNormalUv = true,
            normalMapIsRg8 = true,
            baseTextureRequiresShaderSrgbDecode = true,
            emissiveTextureRequiresShaderSrgbDecode = true,
            isolationKey = 99L,
            occlusionNative = 55L,
            khrOcclusion = khrOcclusion,
        )
        val masked = LitMaterialKey.ofMasked(
            app = face,
            textureNative = 11L,
            resolved = pbr,
            khrBase = khrBase,
            normalNative = 22L,
            khrNormal = khrNormal,
            mrNative = 33L,
            khrMr = khrMr,
            emissiveNative = 44L,
            khrEmissive = khrEmissive,
            cutoff = 0.42f,
            emissiveMask = true,
            legacyNormalUv = true,
            normalMapIsRg8 = true,
            baseTextureRequiresShaderSrgbDecode = true,
            emissiveTextureRequiresShaderSrgbDecode = true,
            isolationKey = 99L,
            occlusionNative = 55L,
            khrOcclusion = khrOcclusion,
        )
        val blend = LitMaterialKey.ofBlend(
            app = face,
            textureNative = 11L,
            resolved = pbr,
            khrBase = khrBase,
            normalNative = 22L,
            khrNormal = khrNormal,
            mrNative = 33L,
            khrMr = khrMr,
            emissiveNative = 44L,
            khrEmissive = khrEmissive,
            emissiveMask = true,
            legacyNormalUv = true,
            normalMapIsRg8 = true,
            baseTextureRequiresShaderSrgbDecode = true,
            emissiveTextureRequiresShaderSrgbDecode = true,
            isolationKey = 99L,
            occlusionNative = 55L,
            khrOcclusion = khrOcclusion,
        )

        assertFalse(opaque.masked)
        assertFalse(opaque.blended)
        assertEquals(0f, opaque.cutoff, 0f)
        assertTrue(opaque.legacySpecularMode)
        assertTrue(opaque.baseTextureRequiresShaderSrgbDecode)
        assertTrue(opaque.emissiveTextureRequiresShaderSrgbDecode)
        assertEquals(55L, opaque.occlusionNative)
        assertEquals(khrOcclusion, opaque.khrOcclusion)

        assertTrue(masked.masked)
        assertFalse(masked.blended)
        assertEquals(0.42f, masked.cutoff, 0f)

        assertFalse(blend.masked)
        assertTrue(blend.blended)
        assertEquals(0f, blend.cutoff, 0f)

        assertEquals(opaque, masked.copy(masked = false, cutoff = 0f))
        assertEquals(opaque, blend.copy(blended = false))

        // Short arrays and null legacySpecular fallbacks remain identical across all three factories.
        val shortFace = app(color = floatArrayOf(0.25f))
        val shortPbr = ResolvedPbr.resolve(null, null).copy(
            baseColor = floatArrayOf(),
            emissive = floatArrayOf(0.5f),
            legacySpecular = null,
        )
        val xform = TextureTransform()
        val shortOpaque = LitMaterialKey.ofOpaque(shortFace, 1L, shortPbr, xform, 2L, xform, 3L, xform, 4L, xform)
        val shortMasked = LitMaterialKey.ofMasked(shortFace, 1L, shortPbr, xform, 2L, xform, 3L, xform, 4L, xform, cutoff = 0.6f)
        val shortBlend = LitMaterialKey.ofBlend(shortFace, 1L, shortPbr, xform, 2L, xform, 3L, xform, 4L, xform)

        assertEquals(0.25f, shortOpaque.colorR, 0f)
        assertEquals(1f, shortOpaque.colorG, 0f)
        assertEquals(1f, shortOpaque.baseColorR, 0f)
        assertEquals(0.5f, shortOpaque.emissiveR, 0f)
        assertEquals(0f, shortOpaque.emissiveG, 0f)
        assertFalse(shortOpaque.legacySpecularMode)
        assertEquals(1f, shortOpaque.specColorR, 0f)
        assertEquals(0f, shortOpaque.specExp, 0f)
        assertEquals(0f, shortOpaque.envIntensity, 0f)
        assertEquals(shortOpaque, shortMasked.copy(masked = false, cutoff = 0f))
        assertEquals(shortOpaque, shortBlend.copy(blended = false))
    }

    @Test
    fun litShadersReuseMetallicRoughnessSlotForLegacySpecularWithinSevenSamplerBudget() {
        val samplerRegex = Regex("""type\s*:\s*sampler2d\b""")
        for (name in listOf("prim_lit.mat", "prim_lit_mask.mat", "prim_lit_blend.mat")) {
            val src = mat(name)
            val samplerCount = samplerRegex.findAll(src).count()
            assertTrue("$name must stay within <= 10 sampler2d FL1 budget (found $samplerCount)", samplerCount <= 10)
            assertEquals("$name expected exactly 7 sampler2d parameters", 7, samplerCount)

            assertTrue("$name: uLegacySpecularMode uniform", src.contains("{ type : float,  name : uLegacySpecularMode }"))
            assertTrue("$name: uSpecColor uniform", src.contains("{ type : float3, name : uSpecColor }"))
            assertTrue("$name: uSpecExp uniform", src.contains("{ type : float,  name : uSpecExp }"))
            assertTrue("$name: uEnvIntensity uniform", src.contains("{ type : float,  name : uEnvIntensity }"))

            // Normal-map alpha glossiness must be captured before prepareMaterial(material).
            val normalAlphaIdx = src.indexOf("normalAlpha = normalSample.a;")
            val prepareIdx = src.indexOf("prepareMaterial(material);")
            assertTrue("$name: normalAlpha captured from normalSample.a", normalAlphaIdx >= 0)
            assertTrue("$name: normalAlpha captured before prepareMaterial", normalAlphaIdx < prepareIdx)

            // Legacy specular branch must reuse uMetallicRoughnessMap with teUv and clamp roughness >= 0.08.
            assertTrue("$name: uLegacySpecularMode branch present", src.contains("if (materialParams.uLegacySpecularMode > 0.5)"))
            assertTrue(
                "$name: legacy spec UV uses teUv with uKhrMrXform/uKhrMrRotation",
                src.contains("vec2 specUv = teUv(rawUv, materialParams.uKhrMrXform.zw, materialParams.uKhrMrXform.xy, materialParams.uKhrMrRotation);"),
            )
            assertTrue(
                "$name: legacy roughness clamps at MIN_DIELECTRIC_ROUGHNESS (0.08)",
                src.contains("material.roughness = clamp((1.0 - gloss) * (1.0 - 0.5 * env), 0.08, 1.0);"),
            )
            assertTrue(
                "$name: legacy reflectance computed from specPeak and env",
                src.contains("material.reflectance = clamp(0.5 * specPeak + 0.5 * env, 0.0, 1.0);"),
            )
        }

        // Translucent underwater fog must scale computed reflectance instead of overwriting it.
        val blendSrc = mat("prim_lit_blend.mat")
        assertTrue("prim_lit_blend.mat: underwater fog multiplies material.reflectance by sqrt(D)", blendSrc.contains("material.reflectance *= sqrt(D);"))
        assertFalse("prim_lit_blend.mat: underwater fog must not overwrite material.reflectance", blendSrc.contains("material.reflectance = 0.5 * sqrt(D);"))
    }

    @Test
    fun resolveOcclusionModeSelectsNonePackedOrmOrSeparate() {
        val id = TextureTransform()
        val scaled = TextureTransform(scaleU = 2f, scaleV = 2f)

        // No occlusion texture -> NONE.
        assertEquals(
            LitMaterial.OCCLUSION_MODE_NONE,
            LitMaterial.resolveOcclusionMode(
                hasLegacySpecular = false,
                occlusionStrength = 1f,
                mrNative = 10L,
                khrMr = id,
                occlusionNative = 0L,
                khrOcclusion = id,
            ),
            0f,
        )

        // Zero strength -> NONE.
        assertEquals(
            LitMaterial.OCCLUSION_MODE_NONE,
            LitMaterial.resolveOcclusionMode(
                hasLegacySpecular = false,
                occlusionStrength = 0f,
                mrNative = 10L,
                khrMr = id,
                occlusionNative = 10L,
                khrOcclusion = id,
            ),
            0f,
        )

        // Legacy specular disables glTF occlusion -> NONE.
        assertEquals(
            LitMaterial.OCCLUSION_MODE_NONE,
            LitMaterial.resolveOcclusionMode(
                hasLegacySpecular = true,
                occlusionStrength = 1f,
                mrNative = 10L,
                khrMr = id,
                occlusionNative = 10L,
                khrOcclusion = id,
            ),
            0f,
        )

        // Packed ORM (same texture handle and transform) -> PACKED_ORM.
        assertEquals(
            LitMaterial.OCCLUSION_MODE_PACKED_ORM,
            LitMaterial.resolveOcclusionMode(
                hasLegacySpecular = false,
                occlusionStrength = 0.8f,
                mrNative = 10L,
                khrMr = scaled,
                occlusionNative = 10L,
                khrOcclusion = scaled,
            ),
            0f,
        )

        // Same texture handle but different transform -> SEPARATE.
        assertEquals(
            LitMaterial.OCCLUSION_MODE_SEPARATE,
            LitMaterial.resolveOcclusionMode(
                hasLegacySpecular = false,
                occlusionStrength = 0.8f,
                mrNative = 10L,
                khrMr = id,
                occlusionNative = 10L,
                khrOcclusion = scaled,
            ),
            0f,
        )

        // Distinct occlusion texture handle -> SEPARATE.
        assertEquals(
            LitMaterial.OCCLUSION_MODE_SEPARATE,
            LitMaterial.resolveOcclusionMode(
                hasLegacySpecular = false,
                occlusionStrength = 1f,
                mrNative = 10L,
                khrMr = id,
                occlusionNative = 20L,
                khrOcclusion = id,
            ),
            0f,
        )

        // Standalone occlusion texture (mrNative == 0L) -> SEPARATE.
        assertEquals(
            LitMaterial.OCCLUSION_MODE_SEPARATE,
            LitMaterial.resolveOcclusionMode(
                hasLegacySpecular = false,
                occlusionStrength = 1f,
                mrNative = 0L,
                khrMr = id,
                occlusionNative = 20L,
                khrOcclusion = id,
            ),
            0f,
        )
    }

    @Test
    fun litMaterialKeysSeparateOcclusionTextureAndTransformAcrossVariants() {
        val face = app()
        val id = TextureTransform()
        val altXf = TextureTransform(offsetU = 0.25f, scaleU = 2f, scaleV = 2f)
        val pbr = ResolvedPbr.resolve(null, null).copy(occlusionStrength = 0.9f)

        val oBase = LitMaterialKey.ofOpaque(face, 1L, pbr, id, 2L, id, 3L, id, 4L, id, occlusionNative = 5L, khrOcclusion = id)
        assertNotEquals(oBase, LitMaterialKey.ofOpaque(face, 1L, pbr, id, 2L, id, 3L, id, 4L, id, occlusionNative = 6L, khrOcclusion = id))
        assertNotEquals(oBase, LitMaterialKey.ofOpaque(face, 1L, pbr, id, 2L, id, 3L, id, 4L, id, occlusionNative = 5L, khrOcclusion = altXf))

        val mBase = LitMaterialKey.ofMasked(face, 1L, pbr, id, 2L, id, 3L, id, 4L, id, occlusionNative = 5L, khrOcclusion = id, cutoff = 0.5f)
        assertNotEquals(mBase, LitMaterialKey.ofMasked(face, 1L, pbr, id, 2L, id, 3L, id, 4L, id, occlusionNative = 6L, khrOcclusion = id, cutoff = 0.5f))
        assertNotEquals(mBase, LitMaterialKey.ofMasked(face, 1L, pbr, id, 2L, id, 3L, id, 4L, id, occlusionNative = 5L, khrOcclusion = altXf, cutoff = 0.5f))

        val bBase = LitMaterialKey.ofBlend(face, 1L, pbr, id, 2L, id, 3L, id, 4L, id, occlusionNative = 5L, khrOcclusion = id)
        assertNotEquals(bBase, LitMaterialKey.ofBlend(face, 1L, pbr, id, 2L, id, 3L, id, 4L, id, occlusionNative = 6L, khrOcclusion = id))
        assertNotEquals(bBase, LitMaterialKey.ofBlend(face, 1L, pbr, id, 2L, id, 3L, id, 4L, id, occlusionNative = 5L, khrOcclusion = altXf))
    }

    @Test
    fun allLitMaterialsEnableSpecularAaBentNormalAoAndPreservePostLightingBlending() {
        val expectedPostLightingBlending = mapOf(
            "prim_lit.mat" to "transparent",
            "prim_lit_mask.mat" to "transparent",
            "prim_lit_blend.mat" to "add",
            "prim_lit_blend_2pass.mat" to "add",
            "terrain.mat" to "transparent",
            "prim_mirror.mat" to "add",
            "water_lit.mat" to null,
        )

        for ((name, expectedPostBlend) in expectedPostLightingBlending) {
            val parsed = MatFileParser.parse(mat(name))
            assertEquals("$name must use lit shadingModel", "lit", parsed.shadingModel)
            assertTrue("$name must enable specularAntiAliasing", parsed.specularAntiAliasing)
            assertEquals("$name must use canonical bentNormals specularAmbientOcclusion", "bentNormals", parsed.specularAmbientOcclusion)
            assertTrue("$name must enable multiBounceAmbientOcclusion", parsed.multiBounceAmbientOcclusion)
            assertEquals("$name must preserve postLightingBlending", expectedPostBlend, parsed.postLightingBlending)
        }

        val allMatFiles = materialsDir().listFiles { f -> f.isFile && f.extension == "mat" }.orEmpty()
        assertTrue("Expected at least 5 lit materials in materials/", allMatFiles.size >= expectedPostLightingBlending.size)
        for (file in allMatFiles) {
            if (file.name in expectedPostLightingBlending) continue
            val parsed = MatFileParser.parse(mat(file.name))
            assertNotEquals("${file.name} should not be an unlisted lit material", "lit", parsed.shadingModel)
            assertFalse("${file.name} (unlit) must not enable specularAntiAliasing", parsed.specularAntiAliasing)
            assertNull("${file.name} (unlit) must not declare specularAmbientOcclusion", parsed.specularAmbientOcclusion)
            assertFalse("${file.name} (unlit) must not enable multiBounceAmbientOcclusion", parsed.multiBounceAmbientOcclusion)
        }
    }
}
