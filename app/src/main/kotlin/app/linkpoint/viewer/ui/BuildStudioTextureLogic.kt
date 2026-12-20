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
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.applyEdit
import app.linkpoint.core.scene.buildOverrideDocument
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.LocaleFormatters
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/** Mode toggle inside Build Studio's Texture tab. */
enum class TextureEditMode {
    LEGACY,
    PBR,
    MEDIA,
}

/** Result of validating Shared Media width/height pixel inputs against `0..2048`. */
internal data class MediaSizeValidation(
    val widthPx: Int?,
    val heightPx: Int?,
    val isValid: Boolean,
)

/** Power-of-two UV repeats and offsets computed for Shared Media face alignment. */
internal data class MediaUvAlignment(
    val repeatU: Float,
    val repeatV: Float,
    val offsetU: Float,
    val offsetV: Float,
)

/** Legacy TextureEntry mapping options (`TEM_TEX_GEN_MASK` in `lltextureentry.h`). */
internal enum class LegacyMappingOption(
    val wireValue: Int,
    @param:StringRes val labelRes: Int,
    val testTagSuffix: String,
) {
    DEFAULT(FaceAppearance.TEX_GEN_DEFAULT, R.string.world_build_studio_mapping_default, "default"),
    PLANAR(FaceAppearance.TEX_GEN_PLANAR, R.string.world_build_studio_mapping_planar, "planar"),
    ;

    companion object {
        fun fromWireValue(value: Int): LegacyMappingOption? {
            val masked = value and FaceAppearance.TEM_TEX_GEN_MASK
            return entries.firstOrNull { it.wireValue == masked }
        }
    }
}

/** Legacy TextureEntry specular shininess levels (`TEM_SHINY_SHIFT` / `TEM_SHINY_MASK`). */
internal enum class LegacyShininessOption(
    val wireValue: Int,
    @param:StringRes val labelRes: Int,
    val testTagSuffix: String,
) {
    NONE(0, R.string.world_build_studio_shininess_none, "none"),
    LOW(1, R.string.world_build_studio_shininess_low, "low"),
    MEDIUM(2, R.string.world_build_studio_shininess_medium, "medium"),
    HIGH(3, R.string.world_build_studio_shininess_high, "high"),
    ;

    companion object {
        fun fromWireValue(value: Int): LegacyShininessOption {
            val masked = value and FaceAppearance.TEM_SHINY_MASK
            return entries.firstOrNull { it.wireValue == masked } ?: NONE
        }
    }
}

/** Official Second Life procedural bumpiness presets (`TEM_BUMP_MASK` in `lltextureentry.h`). */
internal enum class LegacyBumpinessOption(
    val wireValue: Int,
    @param:StringRes val labelRes: Int,
    val testTagSuffix: String,
) {
    NONE(0, R.string.world_build_studio_bumpiness_none, "none"),
    BRIGHTNESS(1, R.string.world_build_studio_bumpiness_brightness, "brightness"),
    DARKNESS(2, R.string.world_build_studio_bumpiness_darkness, "darkness"),
    WOODGRAIN(3, R.string.world_build_studio_bumpiness_woodgrain, "woodgrain"),
    BARK(4, R.string.world_build_studio_bumpiness_bark, "bark"),
    BRICKS(5, R.string.world_build_studio_bumpiness_bricks, "bricks"),
    CHECKER(6, R.string.world_build_studio_bumpiness_checker, "checker"),
    CONCRETE(7, R.string.world_build_studio_bumpiness_concrete, "concrete"),
    CRUSTYTILE(8, R.string.world_build_studio_bumpiness_crustytile, "crustytile"),
    CUTSTONE(9, R.string.world_build_studio_bumpiness_cutstone, "cutstone"),
    DISKS(10, R.string.world_build_studio_bumpiness_disks, "disks"),
    GRAVEL(11, R.string.world_build_studio_bumpiness_gravel, "gravel"),
    PETRIDISH(12, R.string.world_build_studio_bumpiness_petridish, "petridish"),
    SIDING(13, R.string.world_build_studio_bumpiness_siding, "siding"),
    STONETILE(14, R.string.world_build_studio_bumpiness_stonetile, "stonetile"),
    STUCCO(15, R.string.world_build_studio_bumpiness_stucco, "stucco"),
    SUCTION(16, R.string.world_build_studio_bumpiness_suction, "suction"),
    WEAVE(17, R.string.world_build_studio_bumpiness_weave, "weave"),
    ;

    companion object {
        fun fromWireValue(value: Int): LegacyBumpinessOption? {
            val masked = value and FaceAppearance.TEM_BUMP_MASK
            return entries.firstOrNull { it.wireValue == masked }
        }
    }
}

/**
 * In-session clipboard snapshot of legacy face appearance parameters.
 * Deliberately excludes per-face Shared Media (`hasMedia`, `mediaReservedFlags`) and `materialId`
 * so pasting onto a target face never overwrites its media or Blinn-Phong material assignment.
 */
internal data class CopiedFaceParameters(
    val textureId: UUID,
    val color: FloatArray,
    val repeatU: Float,
    val repeatV: Float,
    val offsetU: Float,
    val offsetV: Float,
    val rotation: Float,
    val glow: Float,
    val fullbright: Boolean,
    val bumpiness: Int,
    val shininess: Int,
    val texGen: Int,
) {
    override fun equals(other: Any?): Boolean = other is CopiedFaceParameters &&
        textureId == other.textureId &&
        color.contentEquals(other.color) &&
        repeatU == other.repeatU &&
        repeatV == other.repeatV &&
        offsetU == other.offsetU &&
        offsetV == other.offsetV &&
        rotation == other.rotation &&
        glow == other.glow &&
        fullbright == other.fullbright &&
        bumpiness == other.bumpiness &&
        shininess == other.shininess &&
        texGen == other.texGen

    override fun hashCode(): Int {
        var result = textureId.hashCode()
        result = 31 * result + color.contentHashCode()
        result = 31 * result + repeatU.hashCode()
        result = 31 * result + repeatV.hashCode()
        result = 31 * result + offsetU.hashCode()
        result = 31 * result + offsetV.hashCode()
        result = 31 * result + rotation.hashCode()
        result = 31 * result + glow.hashCode()
        result = 31 * result + fullbright.hashCode()
        result = 31 * result + bumpiness
        result = 31 * result + shininess
        result = 31 * result + texGen
        return result
    }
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
    const val OBJECT_MEDIA_CAP: String = "ObjectMedia"
    const val DEFAULT_PRIM_FACE_COUNT: Int = SimObject.DEFAULT_MAX_FACES
    val ALL_PRIM_FACES: List<Int> = (0 until DEFAULT_PRIM_FACE_COUNT).toList()
    val MEDIA_RESOLUTION_PRESETS: List<Pair<Int, Int>> = listOf(
        1024 to 1024,
        1280 to 720,
        1024 to 512,
    )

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

    /** True when the current region advertises the `ObjectMedia` capability. */
    fun hasObjectMediaCapability(capabilities: Map<String, String>): Boolean = !capabilities[OBJECT_MEDIA_CAP].isNullOrBlank()

    /** True when Shared Media authoring controls should accept mutations. */
    fun canAuthorMedia(
        isConnected: Boolean,
        canModifyObject: Boolean,
        hasObjectMediaCap: Boolean,
        inFlight: Boolean,
    ): Boolean = isConnected && canModifyObject && hasObjectMediaCap && !inFlight

    /**
     * Validates a Shared Media Home URL: must be non-blank, contain no whitespace, and parse as an
     * `http://` or `https://` URI with a non-blank host.
     */
    fun isValidMediaUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme ?: return false
        if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) return false
        return !uri.host.isNullOrBlank()
    }

    /**
     * Parses and validates Shared Media width/height pixel inputs against
     * [ObjectMediaPlayback.isValidEntrySize] (`0..2048`).
     */
    fun validateMediaPixelSize(widthInput: String, heightInput: String): MediaSizeValidation {
        val w = widthInput.trim().toIntOrNull()
        val h = heightInput.trim().toIntOrNull()
        val valid = w != null && h != null && ObjectMediaPlayback.isValidEntrySize(w, h)
        return MediaSizeValidation(widthPx = w, heightPx = h, isValid = valid)
    }

    /** Toggles [bit] inside a `MediaEntry` permission bitmask (`PERM_OWNER` / `PERM_GROUP` / `PERM_ANYONE`). */
    fun togglePermissionBit(mask: Int, bit: Int): Int = (mask xor bit) and ObjectMediaPlayback.PERM_ALL

    /**
     * Computes power-of-two UV repeats and centered offsets for a Shared Media surface of
     * [widthPx] x [heightPx] using [ObjectMediaPlayback.nextPowerOfTwo].
     */
    fun computeMediaUvAlignment(widthPx: Int, heightPx: Int): MediaUvAlignment {
        val effectiveW = (if (widthPx > 0) widthPx else ObjectMediaPlayback.DEFAULT_TEXTURE_SIZE)
            .coerceIn(1, ObjectMediaPlayback.MAX_TEXTURE_SIZE)
        val effectiveH = (if (heightPx > 0) heightPx else ObjectMediaPlayback.DEFAULT_TEXTURE_SIZE)
            .coerceIn(1, ObjectMediaPlayback.MAX_TEXTURE_SIZE)
        val texW = ObjectMediaPlayback.nextPowerOfTwo(effectiveW)
            .coerceAtMost(ObjectMediaPlayback.MAX_TEXTURE_SIZE)
        val texH = ObjectMediaPlayback.nextPowerOfTwo(effectiveH)
            .coerceAtMost(ObjectMediaPlayback.MAX_TEXTURE_SIZE)
        val repeatU = effectiveW.toFloat() / texW.toFloat()
        val repeatV = effectiveH.toFloat() / texH.toFloat()
        val offsetU = -(1f - repeatU) / 2f
        val offsetV = -(1f - repeatV) / 2f
        return MediaUvAlignment(
            repeatU = repeatU,
            repeatV = repeatV,
            offsetU = offsetU,
            offsetV = offsetV,
        )
    }

    /**
     * Writes [alignment] repeats and offsets onto [faceIdx] (or All Faces when `faceIdx < 0`) of
     * [entry], preserving every face's `hasMedia`, `textureId`, color, and untouched faces.
     */
    fun applyMediaUvAlignmentToEntry(
        entry: TextureEntry,
        faceIdx: Int,
        alignment: MediaUvAlignment,
        faceCount: Int = DEFAULT_PRIM_FACE_COUNT,
    ): TextureEntry {
        fun alignFace(face: FaceAppearance): FaceAppearance = face.copy(
            repeatU = alignment.repeatU,
            repeatV = alignment.repeatV,
            offsetU = alignment.offsetU,
            offsetV = alignment.offsetV,
        )
        if (faceIdx >= 0) {
            return entry.withFace(faceIdx, alignFace(entry.face(faceIdx)))
        }
        val newDefault = alignFace(entry.default)
        val preservedExplicit = LinkedHashMap<Int, FaceAppearance>()
        val targetIndices = (0 until faceCount.coerceAtLeast(1)).toSet() + entry.explicitFaces
        for (idx in targetIndices) {
            val aligned = alignFace(entry.face(idx))
            if (aligned != newDefault) {
                preservedExplicit[idx] = aligned
            }
        }
        return TextureEntry(newDefault, preservedExplicit)
    }

    /**
     * Resolves which [MediaEntry] to load into the Media editor form: for a single face returns
     * `mediaEntries[faceIdx]`; for `All Faces` (`faceIdx < 0`) returns the first non-null entry
     * in `0 until faceCount`, or null if absent.
     */
    fun resolveInspectionMediaEntry(
        faceIdx: Int,
        mediaEntries: List<MediaEntry?>,
        faceCount: Int = DEFAULT_PRIM_FACE_COUNT,
    ): MediaEntry? {
        val count = faceCount.coerceAtLeast(1)
        if (faceIdx >= 0) {
            return mediaEntries.getOrNull(faceIdx.coerceIn(0, count - 1))
        }
        for (i in 0 until count) {
            val candidate = mediaEntries.getOrNull(i)
            if (candidate != null) return candidate
        }
        return null
    }

    /** True when any target face has Shared Media assigned in [mediaEntries] or [textureEntry]. */
    fun hasMediaOnTargetFaces(
        faceIdx: Int,
        mediaEntries: List<MediaEntry?>,
        textureEntry: TextureEntry?,
        faceCount: Int = DEFAULT_PRIM_FACE_COUNT,
    ): Boolean {
        val targets = resolveTargetFaces(faceIdx, faceCount)
        return targets.any { idx ->
            mediaEntries.getOrNull(idx) != null || textureEntry?.face(idx)?.hasMedia == true
        }
    }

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

    fun formatTargetFaceLabel(faceIdx: Int, faceCount: Int? = null): UiText = if (faceIdx < 0) {
        if (faceCount != null && faceCount > 0) {
            UiText.PluralResource(R.plurals.world_build_studio_all_faces_count, faceCount, faceCount)
        } else {
            UiText.StringResource(R.string.world_build_studio_all_faces)
        }
    } else {
        UiText.StringResource(R.string.world_build_studio_face_indexed, faceIdx)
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
        return state.personalSystemFolderId(assetType) ?: state.rootId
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
        locale: Locale = Locale.getDefault(),
    ): InventoryVisibleEntries {
        val trimmed = query.trim()
        val trashId = state.trashFolderId()
        val inLibrary = state.isLibraryFolder(currentFolderId)

        fun collectMatchingItems(
            source: List<InventoryItem>,
            needle: String?,
            checkLibraryItem: Boolean,
            outItems: ArrayList<InventoryItem>,
            resolvedNames: HashMap<UUID, String>,
        ) {
            for (i in 0 until source.size) {
                val item = source[i]
                if (checkLibraryItem && state.isLibraryItem(item) != inLibrary) continue
                if (state.isItemInTrash(item)) continue
                val resolved = state.resolveItem(item)
                if (state.isItemInTrash(resolved)) continue
                if (resolved.assetType == InventoryActionLogic.ASSET_LINK) continue
                if (state.effectiveAssetTypeForResolved(resolved) != assetType) continue
                val assetId = resolved.assetId
                if (assetId == null || assetId == Llsd.NIL_UUID) continue

                val displayName = if (resolved === item) item.name else resolved.name.ifBlank { item.name }
                if (needle != null) {
                    val displayDescription =
                        if (resolved === item) item.description else resolved.description.ifBlank { item.description }
                    if (!displayName.contains(needle, ignoreCase = true) &&
                        !displayDescription.contains(needle, ignoreCase = true)
                    ) {
                        continue
                    }
                }
                val _ = outItems.add(item)
                if (resolved !== item && displayName != item.name) {
                    resolvedNames[item.id] = displayName
                }
            }
        }

        fun sortPickerItems(
            items: ArrayList<InventoryItem>,
            resolvedNames: HashMap<UUID, String>,
        ) {
            if (items.size <= 1) return
            if (resolvedNames.isEmpty()) {
                items.sortWith(InventoryActionLogic.itemNameComparator(locale = locale))
            } else {
                val nameComparator = LocaleFormatters.stringComparator(locale = locale)
                items.sortWith { a, b ->
                    val nameA = resolvedNames[a.id] ?: a.name
                    val nameB = resolvedNames[b.id] ?: b.name
                    nameComparator.compare(nameA, nameB)
                }
            }
        }

        return if (trimmed.isEmpty()) {
            val folderItems = state.items[currentFolderId].orEmpty()
            val matchedItems = ArrayList<InventoryItem>(folderItems.size)
            val resolvedNames = HashMap<UUID, String>()
            collectMatchingItems(
                source = folderItems,
                needle = null,
                checkLibraryItem = false,
                outItems = matchedItems,
                resolvedNames = resolvedNames,
            )
            sortPickerItems(matchedItems, resolvedNames)
            InventoryVisibleEntries(
                isGlobalSearch = false,
                folders = InventoryActionLogic.directChildren(state, currentFolderId, locale).filterNot { folder ->
                    folder.id == trashId || state.isFolderInTrash(folder.id)
                },
                items = matchedItems,
            )
        } else {
            val matchingItems = ArrayList<InventoryItem>()
            val resolvedNames = HashMap<UUID, String>()
            for ((folderId, list) in state.items.entries) {
                if (folderId == trashId || state.isFolderInTrash(folderId)) continue
                if (state.isLibraryFolder(folderId) != inLibrary) continue
                val checkOrphanLibrary = folderId !in state.folders
                collectMatchingItems(
                    source = list,
                    needle = trimmed,
                    checkLibraryItem = checkOrphanLibrary,
                    outItems = matchingItems,
                    resolvedNames = resolvedNames,
                )
            }
            sortPickerItems(matchingItems, resolvedNames)
            InventoryVisibleEntries(
                isGlobalSearch = true,
                folders = emptyList(),
                items = matchingItems,
            )
        }
    }

    /** Runs [filterPickerEntries] off the main thread on [dispatcher] (defaults to [Dispatchers.Default]). */
    suspend fun filterPickerEntriesOffMainThread(
        state: InventoryState,
        currentFolderId: UUID,
        assetType: Int,
        query: String,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        locale: Locale = Locale.getDefault(),
    ): InventoryVisibleEntries = withContext(dispatcher) {
        filterPickerEntries(
            state = state,
            currentFolderId = currentFolderId,
            assetType = assetType,
            query = query,
            locale = locale,
        )
    }

    /**
     * Builds an `assetId -> displayName` lookup map across all loaded non-Trash inventory items,
     * resolving each item at most once and preserving first-match-wins semantics.
     */
    fun buildAssetDisplayNameMap(state: InventoryState): Map<UUID, String> {
        if (state.items.isEmpty()) return emptyMap()
        val trashId = state.trashFolderId()
        val nameByAssetId = HashMap<UUID, String>()
        for ((folderId, list) in state.items.entries) {
            if (folderId == trashId || state.isFolderInTrash(folderId)) continue
            for (i in 0 until list.size) {
                val item = list[i]
                if (item.parentId != folderId && state.isItemInTrash(item)) continue
                val resolved = state.resolveItem(item)
                if (state.isItemInTrash(resolved)) continue
                if (resolved.assetType == InventoryActionLogic.ASSET_LINK) continue
                val resolvedId = resolved.assetId
                if (resolvedId == null || resolvedId == Llsd.NIL_UUID) continue
                if (resolvedId in nameByAssetId) continue
                val displayName = if (resolved === item) item.name else resolved.name.ifBlank { item.name }
                if (displayName.isNotBlank()) {
                    nameByAssetId[resolvedId] = displayName
                }
            }
        }
        return nameByAssetId
    }

    /** Runs [buildAssetDisplayNameMap] off the main thread on [dispatcher] (defaults to [Dispatchers.Default]). */
    suspend fun buildAssetDisplayNameMapOffMainThread(
        state: InventoryState,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): Map<UUID, String> = withContext(dispatcher) {
        buildAssetDisplayNameMap(state)
    }

    /**
     * O(1) display-name lookup using a precomputed [assetDisplayNames] map, preserving
     * `"Blank Texture"` for [FaceAppearance.BLANK_ID] and `null` for `null` / [Llsd.NIL_UUID].
     */
    fun resolveAssetDisplayName(assetDisplayNames: Map<UUID, String>, assetId: UUID?): String? {
        if (assetId == null || assetId == Llsd.NIL_UUID) return null
        if (assetId == FaceAppearance.BLANK_ID) return "Blank Texture"
        return assetDisplayNames[assetId]
    }

    /** Looks up a loaded non-Trash inventory item's name by its resolved [assetId], or returns null. */
    fun resolveAssetDisplayName(state: InventoryState, assetId: UUID?): String? {
        if (assetId == null || assetId == Llsd.NIL_UUID) return null
        if (assetId == FaceAppearance.BLANK_ID) return "Blank Texture"
        val trashId = state.trashFolderId()
        for ((folderId, list) in state.items.entries) {
            if (folderId == trashId || state.isFolderInTrash(folderId)) continue
            for (i in 0 until list.size) {
                val item = list[i]
                if (item.parentId != folderId && state.isItemInTrash(item)) continue
                val resolved = state.resolveItem(item)
                if (state.isItemInTrash(resolved)) continue
                if (resolved.assetType == InventoryActionLogic.ASSET_LINK) continue
                val resolvedId = resolved.assetId?.takeIf { it != Llsd.NIL_UUID }
                if (resolvedId == assetId) {
                    val displayName = if (resolved === item) item.name else resolved.name.ifBlank { item.name }
                    return displayName.ifBlank { null }
                }
            }
        }
        return null
    }

    /** Captures legacy appearance parameters from [face] into an in-session clipboard snapshot. */
    fun copyFaceParameters(face: FaceAppearance): CopiedFaceParameters = CopiedFaceParameters(
        textureId = face.textureId,
        color = floatArrayOf(
            face.color.getOrNull(0) ?: 1f,
            face.color.getOrNull(1) ?: 1f,
            face.color.getOrNull(2) ?: 1f,
            face.color.getOrNull(3) ?: 1f,
        ),
        repeatU = face.repeatU,
        repeatV = face.repeatV,
        offsetU = face.offsetU,
        offsetV = face.offsetV,
        rotation = face.rotation,
        glow = face.glow,
        fullbright = face.fullbright,
        bumpiness = face.bumpiness and FaceAppearance.TEM_BUMP_MASK,
        shininess = face.shininess and FaceAppearance.TEM_SHINY_MASK,
        texGen = face.texGen and FaceAppearance.TEM_TEX_GEN_MASK,
    )

    /**
     * Pastes [clipboard] legacy appearance parameters onto [target], preserving [target]'s
     * `hasMedia`, `mediaReservedFlags`, and `materialId`.
     */
    fun pasteFaceParameters(
        target: FaceAppearance,
        clipboard: CopiedFaceParameters,
    ): FaceAppearance = target.copy(
        textureId = clipboard.textureId,
        color = floatArrayOf(
            clipboard.color.getOrNull(0) ?: 1f,
            clipboard.color.getOrNull(1) ?: 1f,
            clipboard.color.getOrNull(2) ?: 1f,
            clipboard.color.getOrNull(3) ?: 1f,
        ),
        repeatU = clipboard.repeatU,
        repeatV = clipboard.repeatV,
        offsetU = clipboard.offsetU,
        offsetV = clipboard.offsetV,
        rotation = clipboard.rotation,
        glow = clipboard.glow,
        fullbright = clipboard.fullbright,
        bumpiness = clipboard.bumpiness and FaceAppearance.TEM_BUMP_MASK,
        shininess = clipboard.shininess and FaceAppearance.TEM_SHINY_MASK,
        texGen = clipboard.texGen and FaceAppearance.TEM_TEX_GEN_MASK,
    )

    /**
     * Applies [updatedFace] to [entry] at [faceIdx] (single face when `faceIdx >= 0`, or All Faces
     * when `faceIdx < 0`). When applying to All Faces, each explicit face's `hasMedia`,
     * `mediaReservedFlags`, and `materialId` are preserved instead of wiped.
     */
    fun applyLegacyFaceToEntry(
        entry: TextureEntry,
        faceIdx: Int,
        updatedFace: FaceAppearance,
    ): TextureEntry {
        if (faceIdx >= 0) {
            return entry.withFace(faceIdx, updatedFace)
        }
        val params = copyFaceParameters(updatedFace)
        return pasteFaceParametersToEntry(entry, faceIdx = -1, clipboard = params)
    }

    /**
     * Pastes [clipboard] onto a single face (`faceIdx >= 0`) or All Faces (`faceIdx < 0`) of
     * [entry], preserving every target face's `hasMedia`, `mediaReservedFlags`, and `materialId`.
     */
    fun pasteFaceParametersToEntry(
        entry: TextureEntry,
        faceIdx: Int,
        clipboard: CopiedFaceParameters,
    ): TextureEntry {
        if (faceIdx >= 0) {
            return entry.withFace(faceIdx, pasteFaceParameters(entry.face(faceIdx), clipboard))
        }
        val newDefault = pasteFaceParameters(entry.default, clipboard)
        val preservedExplicit = LinkedHashMap<Int, FaceAppearance>()
        for (idx in entry.explicitFaces) {
            val updatedExplicit = pasteFaceParameters(entry.face(idx), clipboard)
            if (updatedExplicit != newDefault) {
                preservedExplicit[idx] = updatedExplicit
            }
        }
        return TextureEntry(newDefault, preservedExplicit)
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
