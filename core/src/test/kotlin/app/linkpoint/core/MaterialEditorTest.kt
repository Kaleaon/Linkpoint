package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.BLANK_MATERIAL_ASSET_ID
import app.linkpoint.core.scene.EditorField
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MaterialEdit
import app.linkpoint.core.scene.MaterialEditorState
import app.linkpoint.core.scene.MaterialFaceState
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.TextureTransformOverride
import app.linkpoint.core.scene.alphaFromTransparency
import app.linkpoint.core.scene.applyEdit
import app.linkpoint.core.scene.buildOverrideDocument
import app.linkpoint.core.scene.resolveEditorState
import app.linkpoint.core.scene.transparencyFromAlpha
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Live material editor state model (design §6, Phase 4 shell; pinned official
 * viewer cf58687, llmaterialeditor.cpp + llgltfmaterial.{h,cpp}): the editor
 * shows the face's merged render material (override ?: base), disables every
 * control for a face with no material or the blank sentinel, tracks one dirty
 * bit per edited field, and builds the full merged override document only when
 * something changed; transparency is baseColorFactor[3] (alpha =
 * 1 − transparency/100); transforms are never edited and survive the merge.
 */
class MaterialEditorTest {
    private val materialId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val baseTex = UUID.fromString("22222222-3333-4444-5555-666666666666")
    private val emissiveTex = UUID.fromString("33333333-4444-5555-6666-777777777777")

    private fun baseMaterial() = GltfMaterial(
        baseColor = floatArrayOf(0.2f, 0.4f, 0.6f, 0.8f),
        metallicFactor = 0.3f,
        roughnessFactor = 0.7f,
        textures = mapOf(TextureSlot.BASE_COLOR to baseTex),
    )

    @Test fun noMaterialShowsDefaultsAndIsNotEditable() {
        val state = resolveEditorState(null, null, null)
        assertEquals(MaterialFaceState.NO_MATERIAL, state.faceState)
        assertFalse(state.editable)
        assertFalse(state.hasOverride)
        assertFalse(state.hasUnsavedChanges)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f, 1f), state.material.baseColor, 0.001f)
        assertNull(buildOverrideDocument(state))
    }

    @Test fun nilUuidIsNoMaterial() {
        val state = resolveEditorState(null, null, Llsd.NIL_UUID)
        assertEquals(MaterialFaceState.NO_MATERIAL, state.faceState)
        assertFalse(state.editable)
    }

    @Test fun blankMaterialShowsDefaultsAndIsNotEditable() {
        val state = resolveEditorState(null, null, BLANK_MATERIAL_ASSET_ID)
        assertEquals(MaterialFaceState.BLANK, state.faceState)
        assertFalse(state.editable)
        assertEquals(BLANK_MATERIAL_ASSET_ID, state.baseMaterialId)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f, 1f), state.material.baseColor, 0.001f)
    }

    @Test fun baseOnlyShowsBaseValuesAndIsEditable() {
        val state = resolveEditorState(baseMaterial(), null, materialId)
        assertEquals(MaterialFaceState.BASE_ONLY, state.faceState)
        assertTrue(state.editable)
        assertFalse(state.hasOverride)
        assertEquals(0.3f, state.material.metallicFactor, 0.001f)
        assertEquals(0.7f, state.material.roughnessFactor, 0.001f)
        assertArrayEquals(floatArrayOf(0.2f, 0.4f, 0.6f, 0.8f), state.material.baseColor, 0.001f)
        assertEquals(20f, state.transparency, 0.001f)
        assertEquals(baseTex, state.material.textures[TextureSlot.BASE_COLOR])
    }

    @Test fun overrideMergesOverBase() {
        val override = MaterialOverride(
            baseColor = floatArrayOf(1f, 0f, 0f, 1f),
            metallicFactor = 0.9f,
        )
        val state = resolveEditorState(baseMaterial(), override, materialId)
        assertEquals(MaterialFaceState.OVERRIDE, state.faceState)
        assertTrue(state.editable)
        assertTrue(state.hasOverride)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 1f), state.material.baseColor, 0.001f)
        assertEquals(0.9f, state.material.metallicFactor, 0.001f)
        assertEquals(0.7f, state.material.roughnessFactor, 0.001f)
        assertEquals(baseTex, state.material.textures[TextureSlot.BASE_COLOR])
    }

    @Test fun overrideWithNoBaseShowsOverrideValues() {
        val override = MaterialOverride(metallicFactor = 0.4f)
        val state = resolveEditorState(null, override, materialId)
        assertEquals(MaterialFaceState.OVERRIDE, state.faceState)
        assertTrue(state.editable)
        assertEquals(0.4f, state.material.metallicFactor, 0.001f)
        assertEquals(1f, state.material.roughnessFactor, 0.001f)
    }

    @Test fun editSetsDirtyBitAndValue() {
        val state = resolveEditorState(baseMaterial(), null, materialId)
        val edited = applyEdit(state, MaterialEdit.MetallicFactor(0.5f))
        assertEquals(setOf(EditorField.METALLIC_FACTOR), edited.dirty)
        assertTrue(edited.hasUnsavedChanges)
        assertEquals(0.5f, edited.material.metallicFactor, 0.001f)
        assertEquals(0.7f, edited.material.roughnessFactor, 0.001f)
        assertEquals(0.3f, state.material.metallicFactor, 0.001f)
    }

    @Test fun editOnNonEditableIsNoop() {
        val state = resolveEditorState(null, null, BLANK_MATERIAL_ASSET_ID)
        val edited = applyEdit(state, MaterialEdit.MetallicFactor(0.5f))
        assertEquals(state, edited)
        assertTrue(edited.dirty.isEmpty())
        assertNull(buildOverrideDocument(edited))
    }

    @Test fun transparencyRoundTrip() {
        assertEquals(0.25f, alphaFromTransparency(75f), 0.001f)
        assertEquals(75f, transparencyFromAlpha(0.25f), 0.001f)
        assertEquals(1f, alphaFromTransparency(0f), 0.001f)
        assertEquals(0f, alphaFromTransparency(100f), 0.001f)
        val state = resolveEditorState(baseMaterial(), null, materialId)
        val edited = applyEdit(state, MaterialEdit.Transparency(25f))
        assertEquals(0.75f, edited.material.baseColor[3], 0.001f)
        assertEquals(25f, edited.transparency, 0.001f)
        assertEquals(setOf(EditorField.BASE_COLOR), edited.dirty)
    }

    @Test fun baseColorEditKeepsAlpha() {
        val state = resolveEditorState(baseMaterial(), null, materialId)
        val edited = applyEdit(state, MaterialEdit.BaseColor(floatArrayOf(1f, 0f, 0f)))
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 0.8f), edited.material.baseColor, 0.001f)
    }

    @Test fun buildOverrideDocumentReturnsNullWhenClean() {
        val state = resolveEditorState(baseMaterial(), null, materialId)
        assertNull(buildOverrideDocument(state))
    }

    @Test fun buildOverrideDocumentReturnsMergedDocWhenDirty() {
        val override = MaterialOverride(metallicFactor = 0.9f)
        val state = resolveEditorState(baseMaterial(), override, materialId)
        val edited = applyEdit(state, MaterialEdit.RoughnessFactor(0.1f))
        val doc = buildOverrideDocument(edited)
        assertNotNull(doc)
        assertEquals(0.1f, doc!!.roughnessFactor, 0.001f)
        assertEquals(0.9f, doc.metallicFactor, 0.001f)
        assertEquals(baseTex, doc.textures[TextureSlot.BASE_COLOR])
    }

    @Test fun textureClearRemovesSlot() {
        val state = resolveEditorState(baseMaterial(), null, materialId)
        val edited = applyEdit(state, MaterialEdit.BaseColorTexture(null))
        assertNull(edited.material.textures[TextureSlot.BASE_COLOR])
        assertEquals(setOf(EditorField.BASE_COLOR_TEXTURE), edited.dirty)
    }

    @Test fun textureSetAddsSlot() {
        val state = resolveEditorState(baseMaterial(), null, materialId)
        val edited = applyEdit(state, MaterialEdit.EmissiveTexture(emissiveTex))
        assertEquals(emissiveTex, edited.material.textures[TextureSlot.EMISSIVE])
        assertEquals(setOf(EditorField.EMISSIVE_TEXTURE), edited.dirty)
    }

    @Test fun doubleSidedAndAlphaModeEdits() {
        val state = resolveEditorState(baseMaterial(), null, materialId)
        var edited = applyEdit(state, MaterialEdit.DoubleSided(true))
        edited = applyEdit(edited, MaterialEdit.AlphaMode(AlphaMode.MASK))
        edited = applyEdit(edited, MaterialEdit.AlphaCutoff(0.3f))
        assertTrue(edited.material.doubleSided)
        assertEquals(AlphaMode.MASK, edited.material.alphaMode)
        assertEquals(0.3f, edited.material.alphaCutoff, 0.001f)
        assertEquals(
            setOf(EditorField.DOUBLE_SIDED, EditorField.ALPHA_MODE, EditorField.ALPHA_CUTOFF),
            edited.dirty,
        )
    }

    @Test fun transformsSurviveTheMerge() {
        val override = MaterialOverride(
            transforms = mapOf(TextureSlot.NORMAL to TextureTransformOverride(scaleU = 2f, scaleV = 3f)),
        )
        val state = resolveEditorState(baseMaterial(), override, materialId)
        assertEquals(2f, state.material.transforms[TextureSlot.NORMAL]!!.scaleU, 0.001f)
        val edited = applyEdit(state, MaterialEdit.MetallicFactor(0.2f))
        val doc = buildOverrideDocument(edited)
        assertNotNull(doc)
        assertEquals(2f, doc!!.transforms[TextureSlot.NORMAL]!!.scaleU, 0.001f)
        assertEquals(3f, doc.transforms[TextureSlot.NORMAL]!!.scaleV, 0.001f)
    }

    @Test fun factorsAreClamped() {
        val state = resolveEditorState(baseMaterial(), null, materialId)
        var edited = applyEdit(state, MaterialEdit.MetallicFactor(2f))
        assertEquals(1f, edited.material.metallicFactor, 0.001f)
        edited = applyEdit(edited, MaterialEdit.RoughnessFactor(-1f))
        assertEquals(0f, edited.material.roughnessFactor, 0.001f)
        edited = applyEdit(edited, MaterialEdit.AlphaCutoff(5f))
        assertEquals(1f, edited.material.alphaCutoff, 0.001f)
    }

    @Test fun multipleEditsAccumulateDirtyBits() {
        val state = resolveEditorState(baseMaterial(), null, materialId)
        var edited = applyEdit(state, MaterialEdit.MetallicFactor(0.5f))
        edited = applyEdit(edited, MaterialEdit.EmissiveColor(floatArrayOf(0.1f, 0.2f, 0.3f)))
        assertEquals(
            setOf(EditorField.METALLIC_FACTOR, EditorField.EMISSIVE_COLOR),
            edited.dirty,
        )
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f), edited.material.emissive, 0.001f)
    }
}
