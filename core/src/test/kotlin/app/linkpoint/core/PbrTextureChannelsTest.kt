package app.linkpoint.core

import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.effectiveBaseColorTexture
import app.linkpoint.core.scene.effectiveSlotTexture
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Phase 4 PBR end-to-end, step 5 (design §6): the normal / metallic-roughness /
 * emissive texture channels from a resolved material. Spec-capture (pinned official
 * viewer cf58687, llfetchedgltfmaterial.cpp bind): each channel samples the
 * material's own texture with its own KHR transform — there is NO face-texture
 * fallback for these slots (the TE texture feeds base colour only), and the
 * emissive factor multiplies the sampled emissive texture while the MR texture's
 * G (roughness) and B (metallic) channels multiply their factors. Pure Kotlin
 * over ResolvedPbr; the renderer wiring (WorldRenderer.refreshTextures per-channel
 * applied ids + Materials.faceLit's three samplers) is compile-verified against
 * Filament, not runnable on the JVM.
 */
class PbrTextureChannelsTest {
    private val faceTex = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val normalTex = UUID.fromString("44444444-5555-6666-7777-888888888888")
    private val mrTex = UUID.fromString("55555555-6666-7777-8888-999999999999")
    private val emissiveTex = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa")
    private val overrideNormalTex = UUID.fromString("77777777-8888-9999-aaaa-bbbbbbbbbbbb")

    private fun assetWithAllTextures() = GltfMaterial(
        textures = mapOf(
            TextureSlot.NORMAL to normalTex,
            TextureSlot.METALLIC_ROUGHNESS to mrTex,
            TextureSlot.EMISSIVE to emissiveTex,
        ),
    )

    @Test fun materialTextureReturnedPerSlot() {
        val pbr = ResolvedPbr.resolve(assetWithAllTextures(), null)
        assertEquals(normalTex, effectiveSlotTexture(pbr, TextureSlot.NORMAL))
        assertEquals(mrTex, effectiveSlotTexture(pbr, TextureSlot.METALLIC_ROUGHNESS))
        assertEquals(emissiveTex, effectiveSlotTexture(pbr, TextureSlot.EMISSIVE))
    }

    @Test fun noFaceTextureFallbackForTheThreeSlots() {
        // The TE texture feeds base colour only; a face texture must never leak
        // into the normal / MR / emissive channels.
        val pbr = ResolvedPbr.resolve(GltfMaterial(), null)
        assertNull(effectiveSlotTexture(pbr, TextureSlot.NORMAL))
        assertNull(effectiveSlotTexture(pbr, TextureSlot.METALLIC_ROUGHNESS))
        assertNull(effectiveSlotTexture(pbr, TextureSlot.EMISSIVE))
        // And the base-colour path still falls back, so the test is not vacuous.
        assertEquals(faceTex, effectiveBaseColorTexture(pbr, faceTex))
        assertNull(effectiveSlotTexture(null, TextureSlot.NORMAL))
    }

    @Test fun overrideTextureWinsPerSlot() {
        // Override `tex` is indexed by TextureSlot order (BASE_COLOR, NORMAL,
        // METALLIC_ROUGHNESS, EMISSIVE); a null entry leaves that slot untouched.
        val override = MaterialOverride(textures = listOf(null, overrideNormalTex, null, null))
        val pbr = ResolvedPbr.resolve(assetWithAllTextures(), override)
        assertEquals(overrideNormalTex, effectiveSlotTexture(pbr, TextureSlot.NORMAL))
        assertEquals(mrTex, effectiveSlotTexture(pbr, TextureSlot.METALLIC_ROUGHNESS))
        assertEquals(emissiveTex, effectiveSlotTexture(pbr, TextureSlot.EMISSIVE))
    }

    @Test fun overrideWithoutTextureKeepsBaseAssetTexture() {
        val override = MaterialOverride(roughnessFactor = 0.5f)
        val pbr = ResolvedPbr.resolve(assetWithAllTextures(), override)
        assertEquals(normalTex, effectiveSlotTexture(pbr, TextureSlot.NORMAL))
        assertEquals(mrTex, effectiveSlotTexture(pbr, TextureSlot.METALLIC_ROUGHNESS))
        assertEquals(emissiveTex, effectiveSlotTexture(pbr, TextureSlot.EMISSIVE))
    }

    @Test fun emissiveFactorResolvesOverrideThenAssetThenSDefault() {
        val asset = GltfMaterial(emissive = floatArrayOf(0.1f, 0.2f, 0.3f))
        assertArrayEquals(
            floatArrayOf(0.1f, 0.2f, 0.3f),
            ResolvedPbr.resolve(asset, null).emissive,
            0f,
        )
        val override = MaterialOverride(emissive = floatArrayOf(0.9f, 0.8f, 0.7f))
        assertArrayEquals(
            floatArrayOf(0.9f, 0.8f, 0.7f),
            ResolvedPbr.resolve(asset, override).emissive,
            0f,
        )
        assertArrayEquals(
            floatArrayOf(0f, 0f, 0f),
            ResolvedPbr.resolve(null, null).emissive,
            0f,
        )
    }

    @Test fun fingerprintMovesWhenASlotTextureChanges() {
        val before = ResolvedPbr.resolve(assetWithAllTextures(), null).fingerprint()
        val after = ResolvedPbr.resolve(
            GltfMaterial(
                textures = mapOf(
                    TextureSlot.NORMAL to overrideNormalTex,
                    TextureSlot.METALLIC_ROUGHNESS to mrTex,
                    TextureSlot.EMISSIVE to emissiveTex,
                ),
            ),
            null,
        ).fingerprint()
        assertNotEquals(before, after)
    }

    @Test fun fingerprintMovesWhenASlotTransformChanges() {
        val plain = GltfMaterial(
            textures = mapOf(TextureSlot.EMISSIVE to emissiveTex),
            transforms = mapOf(TextureSlot.EMISSIVE to TextureTransform()),
        )
        val rotated = GltfMaterial(
            textures = mapOf(TextureSlot.EMISSIVE to emissiveTex),
            transforms = mapOf(TextureSlot.EMISSIVE to TextureTransform(rotation = 1.5f)),
        )
        assertNotEquals(
            ResolvedPbr.resolve(plain, null).fingerprint(),
            ResolvedPbr.resolve(rotated, null).fingerprint(),
        )
    }

    @Test fun fingerprintIsStableForTheSameResolve() {
        val a = ResolvedPbr.resolve(assetWithAllTextures(), MaterialOverride(roughnessFactor = 0.25f))
        val b = ResolvedPbr.resolve(assetWithAllTextures(), MaterialOverride(roughnessFactor = 0.25f))
        assertEquals(a.fingerprint(), b.fingerprint())
    }

    @Test fun perSlotTransformsResolveIndependently() {
        // Each slot keeps its own KHR transform (pinned pbropaqueV.glsl: one varying
        // per channel); a transform on NORMAL must not move the EMISSIVE one.
        val asset = GltfMaterial(
            textures = mapOf(TextureSlot.NORMAL to normalTex, TextureSlot.EMISSIVE to emissiveTex),
            transforms = mapOf(
                TextureSlot.NORMAL to TextureTransform(offsetU = 0.5f),
                TextureSlot.EMISSIVE to TextureTransform(),
            ),
        )
        val pbr = ResolvedPbr.resolve(asset, null)
        assertEquals(0.5f, pbr.transforms[TextureSlot.NORMAL]?.offsetU ?: -1f, 0f)
        assertEquals(0f, pbr.transforms[TextureSlot.EMISSIVE]?.offsetU ?: -1f, 0f)
    }
}
