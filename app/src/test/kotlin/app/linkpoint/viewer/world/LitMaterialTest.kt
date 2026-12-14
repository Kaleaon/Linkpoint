package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AlphaMode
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
        assertEquals(0.8f, uColor[0], 1e-6f)
        assertEquals(0.6f, uColor[1], 1e-6f)
        assertEquals(0.4f, uColor[2], 1e-6f)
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
        assertEquals(0.4f, uColor[0], 1e-6f)
        assertEquals(0.3f, uColor[1], 1e-6f)
        assertEquals(0.2f, uColor[2], 1e-6f)
        assertEquals(0.3f, uColor[3], 1e-6f)
        assertTrue("baseColorFactor alpha below cutoff must remain below cutoff", uColor[3] < resolved.alphaCutoff)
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
                "$name: normal khrUv must transform unmodified post-TE uv",
                src.contains("vec2 nuv = khrUv(uv, materialParams.uKhrNormalXform, materialParams.uKhrNormalRotation);"),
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
        assertEquals(0.8f, uColor[0], 1e-6f)
        assertEquals(0.6f, uColor[1], 1e-6f)
        assertEquals(0.4f, uColor[2], 1e-6f)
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
        assertTrue(resolveDiffuseAlphaEmissiveMask(pbr = null, legacyMaterial = legacy, hud = false))
        assertFalse(resolveDiffuseAlphaEmissiveMask(pbr = null, legacyMaterial = legacy, hud = true))

        // Explicit glTF PBR (even with default metallic = 1.0f) strictly overrides legacy material.
        val explicitGltf = ResolvedPbr.resolve(null, null)
        assertEquals(1.0f, explicitGltf.metallic, 0f)
        val withGltf = resolveEffectiveFacePbr(pbr = explicitGltf, legacyMaterial = legacy)
        assertEquals(1.0f, withGltf.metallic, 0f)
        assertNull(resolveEffectiveNormalTextureId(pbr = explicitGltf, legacyMaterial = legacy))
        assertFalse(resolveDiffuseAlphaEmissiveMask(pbr = explicitGltf, legacyMaterial = legacy, hud = false))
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
    fun litShadersDeclareEmissiveMaskAndAddDiffuseAlphaEmissiveBeforeAssignment() {
        for (name in listOf("prim_lit.mat", "prim_lit_mask.mat", "prim_lit_blend.mat")) {
            val src = mat(name)
            assertTrue("$name: uEmissiveMask parameter", src.contains("{ type : float,  name : uEmissiveMask }"))
            val guardIdx = src.indexOf("if (materialParams.uEmissiveMask > 0.5)")
            val addIdx = src.indexOf("emissive += c.rgb * tex.a;")
            val assignIdx = src.indexOf("material.emissive = vec4(emissive, 0.0);")
            assertTrue("$name: uEmissiveMask guard present", guardIdx >= 0)
            assertTrue("$name: emissive += c.rgb * tex.a present after guard", addIdx > guardIdx)
            assertTrue("$name: emissive mask additive precedes material.emissive assignment", addIdx < assignIdx)
        }
    }
}
