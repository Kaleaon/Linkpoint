package app.linkpoint.core.scene

import app.linkpoint.core.llsd.Llsd
import java.util.UUID

/*
 * Live material editor state model (design §6, Phase 4 shell; pinned official
 * viewer cf58687 — indra/newview/llmaterialeditor.cpp, llpanelface.cpp,
 * indra/llprimitive/llgltfmaterial.{h,cpp}, indra/llcommon/indra_constants.cpp).
 * Pure Kotlin, JVM-testable. This is the editor's *state model* only: it resolves
 * what the editor shows for one face, tracks which fields the user changed, and
 * builds the merged override document the session queues. It has no UI and no
 * selection of its own — the Compose live-editor screen and the selection model
 * are follow-up chunks.
 *
 * Viewer rules carried here (spec-capture session 263, browser-task:210ee9da):
 * - The editor is the separate single-instance "live_material_editor" floater,
 *   launched from the Build floater's Texture tab PBR mode — NOT a tab.
 * - It displays the face's MERGED render material (override ?: base asset,
 *   LLTextureEntry::getGLTFRenderMaterial) and edits it live: every control
 *   commit applies immediately (applyToSelection → queueModify → flushUpdates,
 *   llmaterialeditor.cpp:3354-3406/:3330/:3380) — no Apply/OK in live mode.
 * - A face with no material (null id) or the blank-material sentinel shows
 *   blank defaults with every control DISABLED (setFromSelection :3477,
 *   setEnableEditing(false) :3496-3504). A face with a base material but no
 *   override IS editable; the first edit seeds a fresh default override.
 * - The outbound payload is a FULL merged override document per face (asJSON),
 *   but the merge is dirty-flag driven: only dirty-flagged fields change, the
 *   rest keep their previous override values.
 * - Transforms are never edited by the editor (getGLTFMaterial :3411 excludes
 *   them); they are carried through the merged document untouched.
 */

/** The blank-material sentinel asset id (viewer BLANK_MATERIAL_ASSET_ID, indra_constants.cpp:92). */
val BLANK_MATERIAL_ASSET_ID: UUID = UUID.fromString("968cbad0-4dad-d64e-71b5-72bf13ad051a")

/** Which material state a face is in, from the editor's point of view (viewer Q4). */
enum class MaterialFaceState {
    /** No material at all — the face's render-material id is null. */
    NO_MATERIAL,

    /** The blank-material sentinel id — defaults shown, editing disabled. */
    BLANK,

    /** A base material asset, no override yet — editable. */
    BASE_ONLY,

    /** A base material asset plus a per-face override — editable. */
    OVERRIDE,
}

/**
 * One editable field of the live material editor — mirrors the viewer's D_*
 * dirty bits (llmaterialeditor.cpp, LLRenderMaterialOverrideFunctor::apply).
 * Transparency shares the BASE_COLOR bit: it is baseColorFactor[3], not a
 * separate field (the viewer has no D_TRANSPARENCY bit).
 */
enum class EditorField {
    BASE_COLOR,
    BASE_COLOR_TEXTURE,
    METALLIC_FACTOR,
    ROUGHNESS_FACTOR,
    METALLIC_ROUGHNESS_TEXTURE,
    EMISSIVE_COLOR,
    EMISSIVE_TEXTURE,
    NORMAL_TEXTURE,
    DOUBLE_SIDED,
    ALPHA_MODE,
    ALPHA_CUTOFF,
}

/** One user edit to the live material editor — a single field plus its new value. */
sealed interface MaterialEdit {
    val field: EditorField

    /** Base colour RGB; the alpha channel is untouched (see [Transparency]). */
    data class BaseColor(val rgb: FloatArray) : MaterialEdit {
        override val field = EditorField.BASE_COLOR
    }

    /** Transparency spinner, 0..100 (viewer: alpha = 1 − transparency/100). */
    data class Transparency(val percent: Float) : MaterialEdit {
        override val field = EditorField.BASE_COLOR
    }

    /** Base-colour texture; null clears the slot. */
    data class BaseColorTexture(val id: UUID?) : MaterialEdit {
        override val field = EditorField.BASE_COLOR_TEXTURE
    }

    data class MetallicFactor(val value: Float) : MaterialEdit {
        override val field = EditorField.METALLIC_FACTOR
    }

    data class RoughnessFactor(val value: Float) : MaterialEdit {
        override val field = EditorField.ROUGHNESS_FACTOR
    }

    /** Metallic/roughness texture; null clears the slot (occlusion shares it). */
    data class MetallicRoughnessTexture(val id: UUID?) : MaterialEdit {
        override val field = EditorField.METALLIC_ROUGHNESS_TEXTURE
    }

    /** Emissive colour RGB. */
    data class EmissiveColor(val rgb: FloatArray) : MaterialEdit {
        override val field = EditorField.EMISSIVE_COLOR
    }

    /** Emissive texture; null clears the slot. */
    data class EmissiveTexture(val id: UUID?) : MaterialEdit {
        override val field = EditorField.EMISSIVE_TEXTURE
    }

    /** Normal texture; null clears the slot. */
    data class NormalTexture(val id: UUID?) : MaterialEdit {
        override val field = EditorField.NORMAL_TEXTURE
    }

    data class DoubleSided(val value: Boolean) : MaterialEdit {
        override val field = EditorField.DOUBLE_SIDED
    }

    data class AlphaMode(val mode: app.linkpoint.core.scene.AlphaMode) : MaterialEdit {
        override val field = EditorField.ALPHA_MODE
    }

    data class AlphaCutoff(val value: Float) : MaterialEdit {
        override val field = EditorField.ALPHA_CUTOFF
    }
}

/**
 * The editor's state for one face: the merged display material, whether the
 * controls are enabled, which fields the user has changed since the state was
 * resolved, and the face's material identity. [material] is the merged render
 * material (override ?: base, sDefault values when the face has no material);
 * [dirty] is empty until the user edits a field.
 */
data class MaterialEditorState(
    val faceState: MaterialFaceState,
    val material: GltfMaterial,
    val baseMaterialId: UUID?,
    val hasOverride: Boolean,
    val dirty: Set<EditorField> = emptySet(),
) {
    /** The viewer's setEnableEditing rule: only a face with a real base material is editable. */
    val editable: Boolean get() = faceState == MaterialFaceState.BASE_ONLY || faceState == MaterialFaceState.OVERRIDE

    /** The viewer's mUnsavedChanges gate: nothing to send until a field changed. */
    val hasUnsavedChanges: Boolean get() = dirty.isNotEmpty()

    /** Transparency spinner value 0..100, derived from baseColorFactor[3]. */
    val transparency: Float get() = transparencyFromAlpha(material.baseColor.getOrElse(3) { 1f })
}

/** Viewer transparency rule (llmaterialeditor.cpp): alpha = 1 − transparency/100. */
fun alphaFromTransparency(percent: Float): Float = (1f - percent.coerceIn(0f, 100f) / 100f).coerceIn(0f, 1f)

/** Inverse of [alphaFromTransparency]: the spinner value for an alpha channel. */
fun transparencyFromAlpha(alpha: Float): Float = (1f - alpha.coerceIn(0f, 1f)) * 100f

/** The resolved PBR values for one face as a [GltfMaterial] (the editor's display document). */
fun ResolvedPbr.toGltfMaterial(): GltfMaterial = GltfMaterial(
    baseColor = baseColor.copyOf(),
    metallicFactor = metallic,
    roughnessFactor = roughness,
    emissive = emissive.copyOf(),
    alphaMode = alphaMode,
    alphaCutoff = alphaCutoff,
    doubleSided = doubleSided,
    textures = textures.toMap(),
    transforms = transforms.toMap(),
    normalScale = normalScale,
    occlusionStrength = occlusionStrength,
    emissiveStrength = emissiveStrength,
)

/**
 * Resolve what the live editor shows for one face (viewer setFromSelection,
 * llmaterialeditor.cpp:3477): the merged render material, or the blank defaults
 * with editing disabled when the face has no material or the blank sentinel.
 * [materialId] is the face's render-material id from the 0x80 block
 * (null UUID = no material); [base] is the fetched base asset (null when it has
 * not arrived yet — the editor shows defaults until the fetch lands, then the
 * shell re-resolves); [override] is the face's per-face override from the 0x4175
 * path (null = none).
 */
fun resolveEditorState(
    base: GltfMaterial?,
    override: MaterialOverride?,
    materialId: UUID?,
): MaterialEditorState {
    if (materialId == null || materialId == Llsd.NIL_UUID) {
        return MaterialEditorState(MaterialFaceState.NO_MATERIAL, GltfMaterial(), null, false)
    }
    if (materialId == BLANK_MATERIAL_ASSET_ID) {
        return MaterialEditorState(MaterialFaceState.BLANK, GltfMaterial(), materialId, false)
    }
    val merged = ResolvedPbr.resolve(base, override).toGltfMaterial()
    return MaterialEditorState(
        faceState = if (override != null) MaterialFaceState.OVERRIDE else MaterialFaceState.BASE_ONLY,
        material = merged,
        baseMaterialId = materialId,
        hasOverride = override != null,
    )
}

/**
 * Apply one user edit to the editor state (the viewer's per-control commit,
 * before the live apply): the field changes in the display material and its
 * dirty bit is set. Returns the state unchanged when it is not editable —
 * the controls are disabled, so no edit can land. Factors, alpha and
 * transparency are clamped to their ranges; a null texture id clears the slot.
 * Transforms are never touched (the editor does not edit them).
 */
fun applyEdit(state: MaterialEditorState, edit: MaterialEdit): MaterialEditorState {
    if (!state.editable) return state
    val m = state.material
    val next = when (edit) {
        is MaterialEdit.BaseColor -> {
            val rgb = FloatArray(3) { edit.rgb.getOrElse(it) { 1f }.coerceIn(0f, 1f) }
            val bc = m.baseColor.copyOf()
            bc[0] = rgb[0]
            bc[1] = rgb[1]
            bc[2] = rgb[2]
            m.copy(baseColor = bc)
        }

        is MaterialEdit.Transparency -> {
            val bc = m.baseColor.copyOf()
            bc[3] = alphaFromTransparency(edit.percent)
            m.copy(baseColor = bc)
        }

        is MaterialEdit.BaseColorTexture -> m.copy(textures = setTexture(m.textures, TextureSlot.BASE_COLOR, edit.id))

        is MaterialEdit.MetallicFactor -> m.copy(metallicFactor = edit.value.coerceIn(0f, 1f))

        is MaterialEdit.RoughnessFactor -> m.copy(roughnessFactor = edit.value.coerceIn(0f, 1f))

        is MaterialEdit.MetallicRoughnessTexture -> {
            val prevMr = m.textures[TextureSlot.METALLIC_ROUGHNESS]
            val prevOcc = m.textures[TextureSlot.OCCLUSION]
            val wasPackedOrm = prevMr != null && prevOcc != null && prevMr == prevOcc
            var nextTextures = setTexture(m.textures, TextureSlot.METALLIC_ROUGHNESS, edit.id)
            val nextOccStrength = if (wasPackedOrm) {
                nextTextures = setTexture(nextTextures, TextureSlot.OCCLUSION, edit.id)
                if (edit.id != null) m.occlusionStrength else 0f
            } else {
                m.occlusionStrength
            }
            m.copy(textures = nextTextures, occlusionStrength = nextOccStrength)
        }

        is MaterialEdit.EmissiveColor -> {
            val rgb = FloatArray(3) { edit.rgb.getOrElse(it) { 0f }.coerceIn(0f, 1f) }
            m.copy(emissive = rgb)
        }

        is MaterialEdit.EmissiveTexture -> m.copy(textures = setTexture(m.textures, TextureSlot.EMISSIVE, edit.id))

        is MaterialEdit.NormalTexture -> m.copy(textures = setTexture(m.textures, TextureSlot.NORMAL, edit.id))

        is MaterialEdit.DoubleSided -> m.copy(doubleSided = edit.value)

        is MaterialEdit.AlphaMode -> m.copy(alphaMode = edit.mode)

        is MaterialEdit.AlphaCutoff -> m.copy(alphaCutoff = edit.value.coerceIn(0f, 1f))
    }
    return state.copy(material = next, dirty = state.dirty + edit.field)
}

private fun setTexture(
    textures: Map<TextureSlot, UUID>,
    slot: TextureSlot,
    id: UUID?,
): Map<TextureSlot, UUID> {
    val next = textures.toMutableMap()
    if (id == null) next.remove(slot) else next[slot] = id
    return next
}

/**
 * Build the override document to queue (the viewer's merged override,
 * LLRenderMaterialOverrideFunctor::apply + asJSON): the full merged display
 * material, with the user's dirty-flagged edits applied and the untouched
 * fields at their previous override/base values, transforms carried through
 * from the resolved material. Returns null when the state is not editable or
 * nothing changed — the viewer's `mUnsavedChanges != 0` gate (applyToSelection
 * returns without queueing) — so a clean state never sends.
 *
 * Recorded deviation (design §6): the trunk emits the full merged display
 * document, so an edit freezes the displayed base values for untouched fields
 * into the override; whether the viewer's asJSON omits non-overridden fields
 * was NOT pinned by the spec-capture, so a presence-aware serializer is a
 * queued follow-up, not guessed here.
 */
fun buildOverrideDocument(state: MaterialEditorState): GltfMaterial? {
    if (!state.editable || !state.hasUnsavedChanges) return null
    return state.material
}
