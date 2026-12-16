package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MaterialEdit
import app.linkpoint.core.scene.MaterialEditorState
import app.linkpoint.core.scene.MaterialFaceState
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.applyEdit
import app.linkpoint.core.scene.buildOverrideDocument
import app.linkpoint.viewer.R
import java.util.UUID
import kotlin.math.roundToInt

/** Mode toggle inside Build Studio's Texture tab. */
enum class TextureEditMode {
    LEGACY,
    PBR,
}

/** Typed status banner state for Build Studio (distinguishes error vs success styling). */
internal data class BuildStudioStatus(
    val message: String,
    val isError: Boolean = false,
)

/** Result of preparing a live PBR override edit before sending it to the simulator. */
sealed interface PbrCommitPlan {
    data class Ready(
        val nextState: MaterialEditorState,
        val document: GltfMaterial,
    ) : PbrCommitPlan

    data class Blocked(val reason: PbrBlockReason) : PbrCommitPlan
}

enum class PbrBlockReason {
    IN_FLIGHT,
    MISSING_CAPABILITY,
    NOT_EDITABLE,
    NO_CHANGES,
}

/**
 * Pure, JVM-testable helpers for Build Studio's Texture tab (Legacy rotation + inline glTF PBR editing
 * + inventory asset picker filtering and transactional rollback).
 */
internal object BuildStudioTextureLogic {
    const val MODIFY_MATERIAL_PARAMS_CAP: String = "ModifyMaterialParams"
    const val DEFAULT_PRIM_FACE_COUNT: Int = SimObject.DEFAULT_MAX_FACES
    val ALL_PRIM_FACES: List<Int> = (0 until DEFAULT_PRIM_FACE_COUNT).toList()

    /**
     * Converts a radian angle (such as [app.linkpoint.core.scene.FaceAppearance.rotation] in `[0, 2π)`)
     * to normalized degrees in `[-180f, 180f]`.
     */
    fun radiansToNormalizedDegrees(radians: Float): Float {
        if (!radians.isFinite()) return 0f
        val deg = Math.toDegrees(radians.toDouble()).toFloat()
        var wrapped = ((deg + 180f) % 360f + 360f) % 360f - 180f
        if (wrapped == -180f && deg > 0f) wrapped = 180f
        return wrapped.coerceIn(-180f, 180f)
    }

    /** Converts degrees from the Legacy Rotation slider (`-180°..180°`) into radians. */
    fun degreesToRadians(degrees: Float): Float {
        if (!degrees.isFinite()) return 0f
        return Math.toRadians(degrees.coerceIn(-180f, 180f).toDouble()).toFloat()
    }

    /**
     * Expands the Texture tab's selected face index into non-negative face indices suitable for
     * [app.linkpoint.core.scene.MaterialWriter.isValid] (which rejects negative sides), bounded
     * by the object's resolved [faceCount].
     */
    fun resolveTargetFaces(faceIdx: Int, faceCount: Int = DEFAULT_PRIM_FACE_COUNT): List<Int> {
        val count = faceCount.coerceAtLeast(1)
        return if (faceIdx < 0) (0 until count).toList() else listOf(faceIdx.coerceIn(0, count - 1))
    }

    /**
     * Resolves which face index to inspect for PBR material state when `All Faces` (`faceIdx < 0`)
     * is selected: prefers the first face in `0 until faceCount` with an assigned non-NIL material ID, or `0`.
     */
    fun resolveInspectionFaceIndex(
        faceIdx: Int,
        materialIds: List<UUID>,
        faceCount: Int = DEFAULT_PRIM_FACE_COUNT,
    ): Int {
        val count = faceCount.coerceAtLeast(1)
        if (faceIdx >= 0) return faceIdx.coerceIn(0, count - 1)
        val firstAssigned = materialIds.indexOfFirst { it != Llsd.NIL_UUID }
        return if (firstAssigned in 0 until count) firstAssigned else 0
    }

    /** Returns the face's base glTF material ID, or null if absent or [Llsd.NIL_UUID]. */
    fun resolveFaceMaterialId(materialIds: List<UUID>, faceIndex: Int): UUID? {
        if (faceIndex < 0) return null
        val id = materialIds.getOrNull(faceIndex) ?: return null
        return id.takeIf { it != Llsd.NIL_UUID }
    }

    /** Parses a required UUID string (e.g. Legacy Texture UUID or Base Material UUID). Returns null if blank or malformed. */
    fun parseRequiredUuid(input: String): UUID? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { UUID.fromString(trimmed) }.getOrNull()
    }

    /**
     * Parses an optional PBR texture slot UUID string:
     * - Blank string -> `Result.success(null)` (clears the slot)
     * - Valid UUID -> `Result.success(uuid)`
     * - Invalid non-blank string -> `Result.failure(...)`
     */
    fun parseOptionalUuid(input: String): Result<UUID?> {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return Result.success(null)
        return runCatching { UUID.fromString(trimmed) }
    }

    /** True when the current region advertises the `ModifyMaterialParams` capability. */
    fun hasModifyMaterialCapability(capabilities: Map<String, String>): Boolean = !capabilities[MODIFY_MATERIAL_PARAMS_CAP].isNullOrBlank()

    /** True when PBR override controls should accept edits. */
    fun canCommitPbrEdit(
        editorState: MaterialEditorState,
        hasCapability: Boolean,
        commitInFlight: Boolean,
    ): Boolean = editorState.editable && hasCapability && !commitInFlight

    /**
     * Applies [edit] through [applyEdit] and builds the merged override document via
     * [buildOverrideDocument], enforcing the in-flight, capability, and editable guards.
     */
    fun preparePbrCommit(
        editorState: MaterialEditorState,
        edit: MaterialEdit,
        hasCapability: Boolean,
        commitInFlight: Boolean,
    ): PbrCommitPlan {
        if (commitInFlight) return PbrCommitPlan.Blocked(PbrBlockReason.IN_FLIGHT)
        if (!hasCapability) return PbrCommitPlan.Blocked(PbrBlockReason.MISSING_CAPABILITY)
        if (!editorState.editable) return PbrCommitPlan.Blocked(PbrBlockReason.NOT_EDITABLE)
        val nextState = applyEdit(editorState, edit)
        val doc = buildOverrideDocument(nextState)
            ?: return PbrCommitPlan.Blocked(PbrBlockReason.NO_CHANGES)
        return PbrCommitPlan.Ready(nextState = nextState, document = doc)
    }

    /**
     * Transactional outcome helper for optimistic PBR commits: keeps [nextState] when the
     * simulator confirmed the commit, otherwise restores [previousState].
     */
    fun resolvePbrCommitOutcome(
        previousState: MaterialEditorState,
        nextState: MaterialEditorState,
        succeeded: Boolean,
    ): MaterialEditorState = if (succeeded) nextState else previousState

    @StringRes
    fun faceStateLabelRes(state: MaterialFaceState): Int = when (state) {
        MaterialFaceState.NO_MATERIAL -> R.string.world_build_studio_pbr_state_no_material
        MaterialFaceState.BLANK -> R.string.world_build_studio_pbr_state_blank
        MaterialFaceState.BASE_ONLY -> R.string.world_build_studio_pbr_state_base_only
        MaterialFaceState.OVERRIDE -> R.string.world_build_studio_pbr_state_override
    }

    fun formatTargetFaceLabel(faceIdx: Int, faceCount: Int? = null): String = if (faceIdx < 0) {
        if (faceCount != null && faceCount > 0) {
            val noun = if (faceCount == 1) "face" else "faces"
            "All Faces ($faceCount $noun)"
        } else {
            "All Faces"
        }
    } else {
        "Face F$faceIdx"
    }

    fun channelTo255(value: Float): Int = (value.coerceIn(0f, 1f) * 255f).roundToInt()

    /**
     * Picks the best initial inventory folder for [assetType]:
     * - When [useLibrary] is true and [InventoryState.libraryRootId] is present, prefers a Library
     *   folder whose `typeDefault == assetType`, falling back to [InventoryState.libraryRootId].
     * - Otherwise prefers a personal (non-Library) system folder whose `typeDefault == assetType`
     *   (e.g., `0` Textures, `57` Materials), falling back to [InventoryState.rootId].
     */
    fun defaultFolderIdForAssetType(
        state: InventoryState,
        assetType: Int,
        useLibrary: Boolean = false,
    ): UUID? {
        if (useLibrary) {
            val libraryRoot = state.libraryRootId
            if (libraryRoot != null) {
                return state.folders.values.firstOrNull {
                    it.typeDefault == assetType && state.isLibraryFolder(it.id)
                }?.id ?: libraryRoot
            }
        }
        return state.folders.values.firstOrNull {
            it.typeDefault == assetType && !state.isLibraryFolder(it.id)
        }?.id ?: state.rootId
    }

    /** Resolves the real asset UUID for [item], unwrapping loaded `AT_LINK` items. */
    fun resolvePickerAssetId(state: InventoryState, item: InventoryItem): UUID? {
        val resolved = state.resolveItem(item)
        if (resolved.assetType == InventoryActionLogic.ASSET_LINK) return null
        return resolved.assetId?.takeIf { it != Llsd.NIL_UUID }
    }

    /**
     * Resolves the user-facing display name for [item] in inventory pickers, preferring the
     * resolved `AT_LINK` target's name when non-blank and falling back to [item.name].
     */
    fun resolvePickerDisplayName(state: InventoryState, item: InventoryItem): String {
        val resolved = state.resolveItem(item)
        return resolved.name.ifBlank { item.name }
    }

    /**
     * Resolves folders and asset-type-filtered items for the modal inventory asset picker:
     * - Excludes Trash folders, trashed items, and `AT_LINK` items whose target resides in Trash.
     * - When [query] is blank, shows direct non-Trash child folders and matching items in [currentFolderId].
     * - When [query] is non-blank, searches across loaded items in the active root (My Inventory or Library)
     *   matching [assetType] and [query] against resolved target name/description with fallback to link metadata.
     */
    fun filterPickerEntries(
        state: InventoryState,
        currentFolderId: UUID,
        assetType: Int,
        query: String,
    ): InventoryVisibleEntries {
        val trimmed = query.trim()
        val trashId = state.trashFolderId()
        val inLibrary = state.isLibraryFolder(currentFolderId)

        fun matchesAsset(item: InventoryItem): Boolean {
            if (state.isItemInTrash(item)) return false
            val resolved = state.resolveItem(item)
            if (state.isItemInTrash(resolved)) return false
            if (state.effectiveAssetTypeForResolved(resolved) != assetType) return false
            return resolvePickerAssetId(state, item) != null
        }

        return if (trimmed.isEmpty()) {
            InventoryVisibleEntries(
                isGlobalSearch = false,
                folders = state.children(currentFolderId).filterNot { folder ->
                    folder.id == trashId || state.isFolderInTrash(folder.id)
                },
                items = state.items[currentFolderId].orEmpty()
                    .filter(::matchesAsset)
                    .sortedBy { resolvePickerDisplayName(state, it).lowercase() },
            )
        } else {
            val needle = trimmed.lowercase()
            val matchingItems = state.items.entries
                .asSequence()
                .filter { (folderId, _) ->
                    folderId != trashId &&
                        !state.isFolderInTrash(folderId) &&
                        state.isLibraryFolder(folderId) == inLibrary
                }
                .flatMap { (_, list) -> list.asSequence() }
                .filter { item -> state.isLibraryItem(item) == inLibrary }
                .filter(::matchesAsset)
                .filter { item ->
                    val resolved = state.resolveItem(item)
                    val displayName = resolved.name.ifBlank { item.name }
                    val displayDescription = resolved.description.ifBlank { item.description }
                    displayName.lowercase().contains(needle) ||
                        displayDescription.lowercase().contains(needle)
                }
                .sortedBy { resolvePickerDisplayName(state, it).lowercase() }
                .toList()
            InventoryVisibleEntries(
                isGlobalSearch = true,
                folders = emptyList(),
                items = matchingItems,
            )
        }
    }

    /** Looks up a loaded non-Trash inventory item's name by its resolved [assetId], or returns null. */
    fun resolveAssetDisplayName(state: InventoryState, assetId: UUID?): String? {
        if (assetId == null || assetId == Llsd.NIL_UUID) return null
        if (assetId == FaceAppearance.BLANK_ID) return "Blank Texture"
        for (list in state.items.values) {
            for (item in list) {
                if (state.isItemInTrash(item)) continue
                val resolved = state.resolveItem(item)
                if (state.isItemInTrash(resolved)) continue
                val resolvedId = resolvePickerAssetId(state, item)
                if (resolvedId == assetId) {
                    return resolvePickerDisplayName(state, item).ifBlank { null }
                }
            }
        }
        return null
    }

    /** Cycle-safe breadcrumb path from root down to [folderId]. */
    fun breadcrumbPath(state: InventoryState, folderId: UUID): List<InventoryFolder> {
        val path = ArrayList<InventoryFolder>()
        val visited = HashSet<UUID>()
        var cur: UUID? = folderId
        while (cur != null && visited.add(cur)) {
            val folder = state.folders[cur] ?: break
            path += folder
            cur = folder.parentId
        }
        path.reverse()
        return path
    }
}
