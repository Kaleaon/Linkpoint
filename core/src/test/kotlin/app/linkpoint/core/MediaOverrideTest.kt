package app.linkpoint.core

import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.effectiveBaseColorTexture
import app.linkpoint.core.scene.effectiveSlotTexture
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/**
 * Phase 4 PBR end-to-end, media rule (design §6): a media texture on a face
 * replaces ONLY the base-colour and emissive textures — normal and
 * metallic-roughness are never overridden — and changes no transform or factor.
 * Pure Kotlin over ResolvedPbr; the renderer wiring (WorldRenderer.refreshTextures
 * fetching the media id through GpuTextures, Materials.faceLit's unchanged KHR
 * stage) is compile-verified against Filament, not runnable on the JVM.
 *
 * Pinned official viewer cf58687, llfetchedgltfmaterial.cpp bind :84–86:
 * `baseColorTex = media_tex ? media_tex : render_texture(BASE_COLOR, ...)` and
 * `emissiveTex = media_tex ? media_tex : render_texture(EMISSIVE, ...)`; normal
 * and MR (:81–82) have no media branch. The asymmetry: bind runs only on a bound
 * material, so with no material there is no emissive slot for media to take — but
 * the media texture already sits on the face's DIFFUSE_MAP slot (rebuildGeom
 * llvovolume.cpp :5851–5867 skips the whole block when there is no material), so
 * it IS the sampled base colour for a material-less face too.
 */
class MediaOverrideTest {
    private val faceTex = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val matBaseTex = UUID.fromString("22222222-3333-4444-5555-666666666666")
    private val matNormalTex = UUID.fromString("33333333-4444-5555-6666-777777777777")
    private val matMrTex = UUID.fromString("44444444-5555-6666-7777-888888888888")
    private val matEmissiveTex = UUID.fromString("55555555-6666-7777-8888-999999999999")
    private val mediaTex = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa")

    private fun assetWithAllSlots() = GltfMaterial(
        textures = mapOf(
            TextureSlot.BASE_COLOR to matBaseTex,
            TextureSlot.NORMAL to matNormalTex,
            TextureSlot.METALLIC_ROUGHNESS to matMrTex,
            TextureSlot.EMISSIVE to matEmissiveTex,
        ),
    )

    @Test fun mediaWinsOverMaterialBaseColour() {
        val pbr = ResolvedPbr.resolve(assetWithAllSlots(), null)
        assertEquals(mediaTex, effectiveBaseColorTexture(pbr, faceTex, mediaTex))
    }

    @Test fun mediaWinsOverFaceTextureWithNoMaterial() {
        // No material: the media texture already sits on DIFFUSE_MAP, so it is
        // the sampled base colour — the legacy path renders it as the diffuse
        // texture (viewer registerFace else-branch / rebuildGeom skip).
        assertEquals(mediaTex, effectiveBaseColorTexture(null, faceTex, mediaTex))
        assertEquals(mediaTex, effectiveBaseColorTexture(ResolvedPbr.resolve(null, null), faceTex, mediaTex))
    }

    @Test fun mediaWinsOverMaterialEmissive() {
        val pbr = ResolvedPbr.resolve(assetWithAllSlots(), null)
        assertEquals(mediaTex, effectiveSlotTexture(pbr, TextureSlot.EMISSIVE, mediaTex))
    }

    @Test fun mediaDoesNotOverrideNormal() {
        val pbr = ResolvedPbr.resolve(assetWithAllSlots(), null)
        assertEquals(matNormalTex, effectiveSlotTexture(pbr, TextureSlot.NORMAL, mediaTex))
    }

    @Test fun mediaDoesNotOverrideMetallicRoughness() {
        val pbr = ResolvedPbr.resolve(assetWithAllSlots(), null)
        assertEquals(matMrTex, effectiveSlotTexture(pbr, TextureSlot.METALLIC_ROUGHNESS, mediaTex))
    }

    @Test fun noMaterialHasNoEmissiveSlotForMedia() {
        // bind() runs only on a bound material: with no material there is no
        // EMISSIVE_MAP slot, so media cannot take it — unlike base colour, where
        // the media texture is already the DIFFUSE_MAP texture. The no-material
        // signal is a null pbr — that is what WorldRenderer.resolvePbr returns
        // for a face with no material id and no override, and what
        // refreshTextures passes here. (A sDefault resolve is a bound material as
        // far as this function can tell, so it is not asserted here.)
        assertNull(effectiveSlotTexture(null, TextureSlot.EMISSIVE, mediaTex))
    }

    @Test fun noMediaLeavesTheMaterialRulesUnchanged() {
        val pbr = ResolvedPbr.resolve(assetWithAllSlots(), null)
        assertEquals(matBaseTex, effectiveBaseColorTexture(pbr, faceTex))
        assertEquals(matBaseTex, effectiveBaseColorTexture(pbr, faceTex, null))
        assertEquals(matEmissiveTex, effectiveSlotTexture(pbr, TextureSlot.EMISSIVE))
        assertEquals(matEmissiveTex, effectiveSlotTexture(pbr, TextureSlot.EMISSIVE, null))
        assertEquals(matNormalTex, effectiveSlotTexture(pbr, TextureSlot.NORMAL, null))
        assertEquals(matMrTex, effectiveSlotTexture(pbr, TextureSlot.METALLIC_ROUGHNESS, null))
    }

    @Test fun noMediaNoMaterialFallsBackToFaceTexture() {
        assertEquals(faceTex, effectiveBaseColorTexture(null, faceTex))
        assertEquals(faceTex, effectiveBaseColorTexture(ResolvedPbr.resolve(null, null), faceTex, null))
        assertNull(effectiveSlotTexture(null, TextureSlot.EMISSIVE, null))
    }
}
