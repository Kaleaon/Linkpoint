package app.linkpoint.core

import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.effectiveBaseColorTexture
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Phase 4 PBR end-to-end, step 4 (design §6): the base-colour texture from a
 * resolved material replaces the face (TextureEntry) texture for rendering.
 * Pure Kotlin over ResolvedPbr; the renderer wiring (WorldRenderer.refreshTextures
 * + Materials.faceLit's KHR stage) is compile-verified against Filament, not
 * runnable on the JVM.
 */
class BaseColorTextureTest {
    private val faceTex = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val matTex = UUID.fromString("22222222-3333-4444-5555-666666666666")
    private val overrideTex = UUID.fromString("33333333-4444-5555-6666-777777777777")

    private fun assetWithBaseTex() = GltfMaterial(textures = mapOf(TextureSlot.BASE_COLOR to matTex))

    @Test fun materialTextureWinsOverFaceTexture() {
        val pbr = ResolvedPbr.resolve(assetWithBaseTex(), null)
        assertEquals(matTex, effectiveBaseColorTexture(pbr, faceTex))
    }

    @Test fun faceTextureIsTheFallback() {
        val pbr = ResolvedPbr.resolve(GltfMaterial(), null)
        assertEquals(faceTex, effectiveBaseColorTexture(pbr, faceTex))
    }

    @Test fun opaquePbrSkipsLegacyInvisibleFallbackTextures() {
        val opaquePbr = ResolvedPbr.resolve(GltfMaterial(alphaMode = AlphaMode.OPAQUE), null)
        assertNull(effectiveBaseColorTexture(opaquePbr, AvatarTextureSlots.IMG_INVISIBLE))
        assertNull(effectiveBaseColorTexture(opaquePbr, AvatarTextureSlots.IMG_TRANSPARENT))
        // Visible legacy diffuse texture still falls back normally on untextured opaque PBR.
        assertEquals(faceTex, effectiveBaseColorTexture(opaquePbr, faceTex))
        // Media texture override still wins over everything.
        val mediaTex = UUID.fromString("44444444-5555-6666-7777-888888888888")
        assertEquals(mediaTex, effectiveBaseColorTexture(opaquePbr, AvatarTextureSlots.IMG_INVISIBLE, mediaTex))
    }

    @Test fun nonOpaqueAndLegacyFacesKeepInvisibleFallbackTextures() {
        assertEquals(
            AvatarTextureSlots.IMG_INVISIBLE,
            effectiveBaseColorTexture(null, AvatarTextureSlots.IMG_INVISIBLE),
        )
        assertEquals(
            AvatarTextureSlots.IMG_TRANSPARENT,
            effectiveBaseColorTexture(null, AvatarTextureSlots.IMG_TRANSPARENT),
        )
        val blendPbr = ResolvedPbr.resolve(GltfMaterial(alphaMode = AlphaMode.BLEND), null)
        assertEquals(
            AvatarTextureSlots.IMG_INVISIBLE,
            effectiveBaseColorTexture(blendPbr, AvatarTextureSlots.IMG_INVISIBLE),
        )
        assertEquals(
            AvatarTextureSlots.IMG_TRANSPARENT,
            effectiveBaseColorTexture(blendPbr, AvatarTextureSlots.IMG_TRANSPARENT),
        )
        val maskPbr = ResolvedPbr.resolve(GltfMaterial(alphaMode = AlphaMode.MASK), null)
        assertEquals(
            AvatarTextureSlots.IMG_INVISIBLE,
            effectiveBaseColorTexture(maskPbr, AvatarTextureSlots.IMG_INVISIBLE),
        )
        assertEquals(
            AvatarTextureSlots.IMG_TRANSPARENT,
            effectiveBaseColorTexture(maskPbr, AvatarTextureSlots.IMG_TRANSPARENT),
        )
    }

    @Test fun neitherTextureIsNull() {
        assertNull(effectiveBaseColorTexture(null, null))
        assertNull(effectiveBaseColorTexture(ResolvedPbr.resolve(null, null), null))
    }

    @Test fun overrideTextureWinsOverBaseAsset() {
        val override = MaterialOverride(textures = listOf(overrideTex))
        val pbr = ResolvedPbr.resolve(assetWithBaseTex(), override)
        assertEquals(overrideTex, effectiveBaseColorTexture(pbr, faceTex))
    }

    @Test fun overrideWithoutTextureKeepsBaseAssetTexture() {
        val override = MaterialOverride(roughnessFactor = 0.5f)
        val pbr = ResolvedPbr.resolve(assetWithBaseTex(), override)
        assertEquals(matTex, effectiveBaseColorTexture(pbr, faceTex))
        assertEquals(0.5f, pbr.roughness, 0f)
    }

    /**
     * sDefault-fallback verification (design §6 open item, resolve-level half):
     * a face with no material id and no override resolves to the pinned
     * LLGLTFMaterial::sDefault values (session 182). The on-screen half is still
     * device-pending.
     */
    @Test fun noMaterialNoOverrideResolvesToSDefault() {
        val pbr = ResolvedPbr.resolve(null, null)
        assertEquals(1f, pbr.roughness, 0f)
        assertEquals(1f, pbr.metallic, 0f)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f, 1f), pbr.baseColor, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), pbr.emissive, 0f)
        assertEquals(app.linkpoint.core.scene.AlphaMode.OPAQUE, pbr.alphaMode)
        assertEquals(0.5f, pbr.alphaCutoff, 0f)
        assertFalse(pbr.doubleSided)
        assertTrue(pbr.textures.isEmpty())
        assertNull(effectiveBaseColorTexture(pbr, null))
    }

    @Test fun fingerprintIsStableForTheSameResolve() {
        val a = ResolvedPbr.resolve(assetWithBaseTex(), MaterialOverride(roughnessFactor = 0.25f))
        val b = ResolvedPbr.resolve(assetWithBaseTex(), MaterialOverride(roughnessFactor = 0.25f))
        assertEquals(a.fingerprint(), b.fingerprint())
    }

    @Test fun fingerprintMovesWhenTheAssetArrives() {
        val before = ResolvedPbr.resolve(null, null).fingerprint()
        val after = ResolvedPbr.resolve(assetWithBaseTex(), null).fingerprint()
        assertNotEquals(before, after)
    }

    @Test fun fingerprintMovesWhenAnOverrideLands() {
        val before = ResolvedPbr.resolve(assetWithBaseTex(), null).fingerprint()
        val after = ResolvedPbr.resolve(assetWithBaseTex(), MaterialOverride(metallicFactor = 0.1f)).fingerprint()
        assertNotEquals(before, after)
    }

    @Test fun fingerprintMovesWhenTheKhrTransformChanges() {
        val plain = GltfMaterial(
            textures = mapOf(TextureSlot.BASE_COLOR to matTex),
            transforms = mapOf(TextureSlot.BASE_COLOR to TextureTransform()),
        )
        val shifted = GltfMaterial(
            textures = mapOf(TextureSlot.BASE_COLOR to matTex),
            transforms = mapOf(TextureSlot.BASE_COLOR to TextureTransform(offsetU = 0.5f)),
        )
        assertNotEquals(
            ResolvedPbr.resolve(plain, null).fingerprint(),
            ResolvedPbr.resolve(shifted, null).fingerprint(),
        )
    }
}
