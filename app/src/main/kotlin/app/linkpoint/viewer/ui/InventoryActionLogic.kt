package app.linkpoint.viewer.ui

import app.linkpoint.core.env.EnvironmentSettingsKind
import app.linkpoint.core.env.ParsedEnvironmentSettings
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventorySortOrder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.OutfitLinkDiff
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import app.linkpoint.core.model.computeOutfitLinkDiff as coreComputeOutfitLinkDiff

sealed interface InventoryTarget {
    val id: UUID
    val name: String

    data class Folder(
        val folder: InventoryFolder,
    ) : InventoryTarget {
        override val id: UUID get() = folder.id
        override val name: String get() = folder.name
    }

    data class Item(
        val item: InventoryItem,
    ) : InventoryTarget {
        override val id: UUID get() = item.id
        override val name: String get() = item.name
    }
}

enum class InventoryPrimaryTapDecision {
    OPEN_LANDMARK_TELEPORT_CONFIRM,
    OPEN_NOTECARD_READER,
    OPEN_TEXTURE_PREVIEW,
    OPEN_LINKED_FOLDER,
    OPEN_SCRIPT_EDITOR,
    OPEN_ACTION_SHEET,
}

enum class InventoryViewMode(val label: String) {
    ALL("All"),
    RECENT("Recent"),
}

enum class RecentTimeWindow(
    val label: String,
    val durationSeconds: Long?,
) {
    SINCE_LOGIN("Since login", null),
    LAST_24H("24h", 86_400L),
    LAST_7D("7d", 7L * 86_400L),
    LAST_30D("30d", 30L * 86_400L),
    ;

    fun cutoffEpochSec(nowEpochSec: Long, loginEpochSec: Long?): Int {
        val raw = when (val dur = durationSeconds) {
            null -> loginEpochSec ?: 0L
            else -> (nowEpochSec - dur).coerceAtLeast(0L)
        }
        return raw.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
}

data class AssetTypeFilterChip(
    val label: String,
    val assetType: Int,
)

enum class InventoryTab {
    ALL,
    RECENT,
    WORN,
    INBOX,
}
enum class InventoryAssetFilter(
    val label: String,
    val assetTypes: Set<Int>,
) {
    ALL("All", emptySet()),
    CLOTHING("Clothing", setOf(InventoryActionLogic.ASSET_CLOTHING, InventoryActionLogic.ASSET_BODY_PART)),
    OBJECTS("Objects", setOf(InventoryActionLogic.ASSET_OBJECT, InventoryActionLogic.ASSET_MESH)),
    LANDMARKS("Landmarks", setOf(InventoryActionLogic.ASSET_LANDMARK)),
    NOTECARDS("Notecards", setOf(InventoryActionLogic.ASSET_NOTECARD)),
    TEXTURES("Textures", setOf(InventoryActionLogic.ASSET_TEXTURE)),
    ANIMATIONS("Animations", setOf(InventoryActionLogic.ASSET_ANIMATION, InventoryActionLogic.ASSET_GESTURE)),
    SETTINGS("Settings", setOf(InventoryActionLogic.ASSET_SETTINGS)),
}

enum class InventoryPermissionFilter {
    TRANSFERABLE,
    COPYABLE,
    MODIFIABLE,
}

data class InventoryFilterState(
    val tab: InventoryTab = InventoryTab.ALL,
    val assetFilter: InventoryAssetFilter = InventoryAssetFilter.ALL,
    val permissionFilters: Set<InventoryPermissionFilter> = emptySet(),
    val includeTrash: Boolean = false,
) {
    val hasActiveItemFilter: Boolean
        get() = assetFilter != InventoryAssetFilter.ALL || permissionFilters.isNotEmpty()
}
data class InventoryActionCapabilities(
    val isProtectedSystemFolder: Boolean,
    val isTrashRootFolder: Boolean,
    val canCreateSubfolder: Boolean,
    val canRename: Boolean,
    val canMove: Boolean,
    val canCopy: Boolean,
    val canCreateLink: Boolean,
    val canRestoreFromTrash: Boolean,
    val canMoveToTrash: Boolean,
    val canDeletePermanentlyWithConfirm: Boolean,
    val canEmptyTrashWithConfirm: Boolean,
    val canShare: Boolean = false,
    val requiresNoCopyTransferConfirm: Boolean = false,
    val canViewProperties: Boolean = false,
    val canUseItemActions: Boolean = false,
)

data class InventoryVisibleEntries(
    val isGlobalSearch: Boolean,
    val folders: List<InventoryFolder>,
    val items: List<InventoryItem>,
    val isRecentView: Boolean = false,
    val unloadedFolderCount: Int = 0,
)

/**
 * Pure immutable multi-select state for `InventoryScreen`.
 */
data class InventorySelectionState(
    val isMultiSelectMode: Boolean = false,
    val selectedIds: Set<UUID> = emptySet(),
) {
    val selectedCount: Int get() = selectedIds.size
    val hasSelection: Boolean get() = selectedIds.isNotEmpty()

    fun enterMultiSelect(initialId: UUID? = null): InventorySelectionState = copy(
        isMultiSelectMode = true,
        selectedIds = if (initialId != null) selectedIds + initialId else selectedIds,
    )

    fun exitMultiSelect(): InventorySelectionState = InventorySelectionState(
        isMultiSelectMode = false,
        selectedIds = emptySet(),
    )

    fun toggle(id: UUID): InventorySelectionState = copy(
        isMultiSelectMode = true,
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id,
    )

    fun selectAll(visibleIds: Collection<UUID>): InventorySelectionState = copy(
        isMultiSelectMode = true,
        selectedIds = visibleIds.toSet(),
    )

    fun clearSelection(): InventorySelectionState = copy(
        selectedIds = emptySet(),
    )

    fun retainValid(validIds: Set<UUID>): InventorySelectionState {
        val pruned = selectedIds.intersect(validIds)
        return if (pruned.size == selectedIds.size) this else copy(selectedIds = pruned)
    }
}

/**
 * Intersection of allowed bulk actions for a set of selected inventory targets.
 */
data class InventoryBulkCapabilities(
    val selectedCount: Int = 0,
    val canMove: Boolean = false,
    val canMoveToTrash: Boolean = false,
    val canRestoreFromTrash: Boolean = false,
    val canDeletePermanently: Boolean = false,
    val canWearOrAdd: Boolean = false,
    val canDetach: Boolean = false,
    val canShare: Boolean = false,
    val requiresNoCopyTransferConfirm: Boolean = false,
    val hasProtectedSelection: Boolean = false,
) {
    val hasAnyAction: Boolean
        get() = canMove ||
            canMoveToTrash ||
            canRestoreFromTrash ||
            canDeletePermanently ||
            canWearOrAdd ||
            canDetach ||
            canShare
}

/**
 * Pure, testable UI rules for `InventoryScreen` search, tabs, recent/type/permission filter chips,
 * primary item taps, sharing/giving guards, and long-press organization actions.
 */
object InventoryActionLogic {
    const val ASSET_TEXTURE = 0
    const val ASSET_SOUND = 1
    const val ASSET_LANDMARK = 3
    const val ASSET_CLOTHING = 5
    const val ASSET_OBJECT = 6
    const val ASSET_NOTECARD = 7
    const val ASSET_SCRIPT = 10
    const val ASSET_BODY_PART = 13
    const val ASSET_ANIMATION = 20
    const val ASSET_GESTURE = 21
    const val ASSET_LINK = 24
    const val ASSET_LINK_FOLDER = 25
    const val ASSET_MESH = 49
    const val ASSET_SETTINGS = 56
    const val ASSET_MATERIAL = 57
    const val ATTACHMENT_ADD_FLAG = 0x80

    val ASSET_TYPE_FILTER_CHIPS: List<AssetTypeFilterChip> = listOf(
        AssetTypeFilterChip("Clothing", ASSET_CLOTHING),
        AssetTypeFilterChip("Object", ASSET_OBJECT),
        AssetTypeFilterChip("Landmark", ASSET_LANDMARK),
        AssetTypeFilterChip("Notecard", ASSET_NOTECARD),
        AssetTypeFilterChip("Texture", ASSET_TEXTURE),
        AssetTypeFilterChip("Animation", ASSET_ANIMATION),
        AssetTypeFilterChip("Gesture", ASSET_GESTURE),
        AssetTypeFilterChip("Script", ASSET_SCRIPT),
        AssetTypeFilterChip("Sound", ASSET_SOUND),
        AssetTypeFilterChip("Settings", ASSET_SETTINGS),
    )

    fun assetTypeLabel(type: Int): String = when (type) {
        ASSET_TEXTURE -> "Texture"
        ASSET_SOUND -> "Sound"
        2 -> "Calling card"
        ASSET_LANDMARK -> "Landmark"
        ASSET_CLOTHING -> "Clothing"
        ASSET_OBJECT -> "Object"
        ASSET_NOTECARD -> "Notecard"
        ASSET_SCRIPT -> "Script"
        ASSET_BODY_PART -> "Body part"
        ASSET_ANIMATION -> "Animation"
        ASSET_GESTURE -> "Gesture"
        ASSET_LINK -> "Link"
        ASSET_LINK_FOLDER -> "Folder link"
        ASSET_MESH -> "Mesh"
        ASSET_SETTINGS -> "Settings"
        ASSET_MATERIAL -> "Material"
        else -> "Item ($type)"
    }

    /** Human-readable asset type label that unwraps `AT_LINK` items when possible. */
    fun assetTypeLabel(
        state: InventoryState,
        item: InventoryItem,
    ): String {
        val resolved = state.resolveItem(item)
        return if (item.assetType == ASSET_LINK) {
            val eff = state.effectiveAssetType(item)
            if (eff == ASSET_LINK) "Link" else "${assetTypeLabel(eff)} link"
        } else {
            assetTypeLabel(resolved.assetType)
        }
    }

    /** Returns true when [item] (or its resolved `AT_LINK` target) is a clothing or body-part wearable. */
    fun isWearable(state: InventoryState, item: InventoryItem): Boolean {
        val eff = state.effectiveAssetType(item)
        return eff == ASSET_CLOTHING || eff == ASSET_BODY_PART
    }

    /** Returns true when [item] (or its resolved `AT_LINK` target) is an attachable object or mesh. */
    fun isAttachableObject(state: InventoryState, item: InventoryItem): Boolean {
        val eff = state.effectiveAssetType(item)
        return eff == ASSET_OBJECT || eff == ASSET_MESH
    }

    /** Returns true when [item] (or its resolved `AT_LINK` target) can be worn or attached. */
    fun isWearableOrAttachable(state: InventoryState, item: InventoryItem): Boolean = isWearable(state, item) || isAttachableObject(state, item)

    /** Resolves an active [WornWearable] matching [item] or its `AT_LINK` target UUID. */
    fun findWornWearable(
        state: InventoryState,
        item: InventoryItem,
        wornWearables: Map<WearableType, List<WornWearable>>,
    ): WornWearable? {
        val targetId = state.linkTargetId(item)
        return wornWearables.values.asSequence().flatten().firstOrNull { it.itemId == targetId || it.itemId == item.id }
    }

    /** Encodes an SL attachment point ID with the `0x80` Add flag when [add] is true. */
    fun encodeAttachmentPoint(attachmentPt: Int, add: Boolean): Int {
        val basePoint = attachmentPt and 0x7F
        return if (add) basePoint or ATTACHMENT_ADD_FLAG else basePoint
    }

    /** Formats a typed [OutfitActionResult] into a clear user-facing status message. */
    fun formatOutfitActionResult(
        result: OutfitActionResult,
        successMessage: (OutfitActionResult.Success) -> String,
    ): String = when (result) {
        is OutfitActionResult.Success -> successMessage(result)

        OutfitActionResult.NotConnected -> "Not connected to Second Life. Connect first to make outfit changes."

        is OutfitActionResult.BlockedByRlva -> result.reason?.takeIf { it.isNotBlank() }
            ?: "Action is restricted by RLVa."

        is OutfitActionResult.MandatoryBodyPart -> {
            val label = result.wearableType?.label ?: "body part"
            "Cannot remove required $label without a replacement."
        }

        is OutfitActionResult.UnsupportedItem -> result.detail?.takeIf { it.isNotBlank() }
            ?: "This item type cannot be worn, attached, or rezzed."

        is OutfitActionResult.NotWorn -> result.detail?.takeIf { it.isNotBlank() }
            ?: "Item is not currently worn."

        is OutfitActionResult.Failed -> result.reason.ifBlank { "Outfit action failed." }
    }

    /** Formats a typed [SaveOutfitResult] into a clear user-facing status message. */
    fun formatSaveOutfitResult(result: SaveOutfitResult): String = when (result) {
        is SaveOutfitResult.Success -> {
            val count = result.linkedItemCount
            val itemWord = if (count == 1) "item" else "items"
            "Saved outfit \"${result.outfitName}\" ($count $itemWord)"
        }

        is SaveOutfitResult.PartialFailure -> {
            val detail = result.reason?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            "Warning: saved \"${result.outfitName}\" with ${result.linkedItemCount} linked and ${result.failedItemCount} failed; active outfit unchanged$detail"
        }

        is SaveOutfitResult.Failed -> result.reason.ifBlank { "Could not save outfit." }

        SaveOutfitResult.NotConnected -> "Not connected to Second Life. Connect first to save an outfit."
    }

    /**
     * Compact relative age label for a positive Unix-epoch [creationDateSec] (e.g. `"2h ago"`),
     * or `null` when unknown (`<= 0`).
     */
    fun formatRelativeAge(creationDateSec: Int, nowEpochSec: Long): String? {
        if (creationDateSec <= 0) return null
        val diff = (nowEpochSec - creationDateSec.toLong()).coerceAtLeast(0L)
        return when {
            diff < 60L -> "Just now"
            diff < 3_600L -> "${diff / 60L}m ago"
            diff < 86_400L -> "${diff / 3_600L}h ago"
            diff < 30L * 86_400L -> "${diff / 86_400L}d ago"
            else -> "${diff / (30L * 86_400L)}mo ago"
        }
    }

    /**
     * Gate notecard saving:
     * - New notecards require a non-blank title.
     * - Existing notecards require actual edits (`body != initialBody`).
     * - Disabled while a save is already in progress.
     */
    fun canSaveNotecard(
        isCreate: Boolean,
        title: String,
        body: String,
        initialBody: String,
        saving: Boolean,
    ): Boolean = !saving && if (isCreate) title.isNotBlank() else body != initialBody

    /** Formats a Second Life permission bitmask as `Copy · Modify · Transfer` / `No ...`. */
    fun permissionMaskSummary(mask: Long): String {
        val copy = if ((mask and InventoryItem.PERM_COPY) != 0L) "Copy" else "No Copy"
        val modify = if ((mask and InventoryItem.PERM_MODIFY) != 0L) "Modify" else "No Modify"
        val transfer = if ((mask and InventoryItem.PERM_TRANSFER) != 0L) "Transfer" else "No Transfer"
        return "$copy · $modify · $transfer"
    }

    /** Human-readable current-owner permission summary for an [InventoryItem]. */
    fun permissionSummary(item: InventoryItem): String = permissionMaskSummary(item.ownerMask)

    /** True when [item] can be offered to another resident via `Give to Resident`. */
    fun canGiveItem(item: InventoryItem): Boolean = !item.isLink && item.canTransfer

    /** True when an attachable [item] (or its link target) is tracked as currently attached or linked in Current Outfit. */
    fun isItemAttached(
        item: InventoryItem,
        state: InventoryState,
        wornAttachmentIds: Set<UUID>,
    ): Boolean {
        if (!isAttachableObject(state, item)) return false
        val targetId = state.linkTargetId(item)
        if (item.id in wornAttachmentIds || targetId in wornAttachmentIds) return true
        val cofId = state.folders.values.firstOrNull { it.typeDefault == 46 }?.id ?: return false
        return state.items[cofId].orEmpty().any { cofItem ->
            cofItem.id == item.id ||
                cofItem.id == targetId ||
                (cofItem.assetType == ASSET_LINK && (cofItem.assetId == item.id || cofItem.assetId == targetId))
        }
    }

    /**
     * Validates full parent ancestry for [path] starting from [InventoryState.rootId].
     * - Returns [path] unchanged when every segment exists and its `parentId` matches the prior segment.
     * - If an ancestor or leaf folder was moved, follows the deepest existing folder reachable from `rootId`.
     * - If folders were deleted or orphaned, truncates safely to the deepest valid ancestor (or empty list).
     */
    fun reconcileNavigationPath(state: InventoryState, path: List<UUID>): List<UUID> {
        val rootId = state.rootId ?: return emptyList()
        if (path.isEmpty()) return emptyList()

        fun isValidChain(chain: List<UUID>): Boolean {
            var expectedParent = rootId
            val visited = HashSet<UUID>(chain.size)
            for (folderId in chain) {
                if (!visited.add(folderId)) return false
                val folder = state.folders[folderId] ?: return false
                if (folder.parentId != expectedParent) return false
                expectedParent = folderId
            }
            return true
        }

        if (isValidChain(path)) return path

        for (i in path.lastIndex downTo 0) {
            val folderId = path[i]
            if (folderId !in state.folders) continue
            val candidate = state.navigationPathTo(folderId)
            if (candidate.isNotEmpty() && isValidChain(candidate)) {
                return candidate
            }
        }
        return emptyList()
    }

    private val CASE_INSENSITIVE_FOLDER_NAME_COMPARATOR: Comparator<InventoryFolder> =
        Comparator { a, b -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name) }

    private val CASE_INSENSITIVE_ITEM_NAME_COMPARATOR: Comparator<InventoryItem> =
        Comparator { a, b -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name) }

    private val NEWEST_FIRST_ITEM_COMPARATOR: Comparator<InventoryItem> =
        Comparator { a, b ->
            val byDate = b.creationDate.compareTo(a.creationDate)
            if (byDate != 0) byDate else String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name)
        }

    /** True when the UI is in direct-folder browse mode (ALL tab, blank query, and no active filters). */
    fun isBrowseMode(
        query: String,
        filter: InventoryFilterState,
        selectedAssetTypes: Set<Int> = emptySet(),
    ): Boolean = filter.tab == InventoryTab.ALL &&
        query.isBlank() &&
        !filter.hasActiveItemFilter &&
        selectedAssetTypes.isEmpty()

    /**
     * Returns direct child folders of [folderId] sorted case-insensitively without triggering a
     * full-tree `childrenByParent` index rebuild on [state].
     */
    fun directChildren(state: InventoryState, folderId: UUID): List<InventoryFolder> {
        val result = ArrayList<InventoryFolder>()
        for (folder in state.folders.values) {
            if (folder.parentId == folderId) {
                result.add(folder)
            }
        }
        if (result.size > 1) {
            result.sortWith(CASE_INSENSITIVE_FOLDER_NAME_COMPARATOR)
        }
        return result
    }

    /** Sorts [items] using zero-allocation case-insensitive comparison. */
    fun sortItemsByOrder(
        items: List<InventoryItem>,
        sortOrder: InventorySortOrder,
    ): List<InventoryItem> = when (sortOrder) {
        InventorySortOrder.NAME_ASC -> items.sortedWith(CASE_INSENSITIVE_ITEM_NAME_COMPARATOR)
        InventorySortOrder.NEWEST_FIRST -> items.sortedWith(NEWEST_FIRST_ITEM_COMPARATOR)
    }

    /** Coalescing delay for off-main-thread inventory queries during typing or background crawling. */
    fun queryCoalescingDelayMs(
        queryChanged: Boolean,
        isCrawling: Boolean,
        hasPreviousResult: Boolean,
    ): Long = when {
        queryChanged && hasPreviousResult -> 75L
        isCrawling && hasPreviousResult -> 100L
        else -> 0L
    }

    /** Runs [resolveVisibleEntries] off the main thread on [dispatcher] (defaults to [Dispatchers.Default]). */
    suspend fun resolveVisibleEntriesOffMainThread(
        state: InventoryState,
        currentFolderId: UUID,
        query: String,
        filter: InventoryFilterState,
        wornWearables: Map<WearableType, List<WornWearable>> = emptyMap(),
        wornAttachmentIds: Set<UUID> = emptySet(),
        selectedAssetTypes: Set<Int> = emptySet(),
        minCreationDateSec: Int = 0,
        sortOrder: InventorySortOrder? = null,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): InventoryVisibleEntries = withContext(dispatcher) {
        resolveVisibleEntries(
            state = state,
            currentFolderId = currentFolderId,
            query = query,
            filter = filter,
            wornWearables = wornWearables,
            wornAttachmentIds = wornAttachmentIds,
            selectedAssetTypes = selectedAssetTypes,
            minCreationDateSec = minCreationDateSec,
            sortOrder = sortOrder,
        )
    }

    /**
     * Resolves the target system folder UUID to eagerly fetch for [tab] (`INBOX` -> Received Items,
     * `WORN` -> Current Outfit), or `null` for tabs without a dedicated eager-load folder.
     */
    fun eagerLoadTargetFolderId(
        state: InventoryState,
        tab: InventoryTab,
    ): UUID? = when (tab) {
        InventoryTab.INBOX -> state.receivedItemsFolderId()
        InventoryTab.WORN -> state.currentOutfitFolderId()
        else -> null
    }

    /** Returns true when [item] matches [query], [filter.assetFilter], and [filter.permissionFilters]. */
    fun matchesFilters(
        state: InventoryState,
        item: InventoryItem,
        query: String,
        filter: InventoryFilterState,
    ): Boolean = matchesFilters(state, item, query, filter, emptySet())

    /**
     * Returns true when [item] matches [query], [filter], and optional [selectedAssetTypes],
     * resolving `AT_LINK` targets at most once per item.
     */
    fun matchesFilters(
        state: InventoryState,
        item: InventoryItem,
        query: String,
        filter: InventoryFilterState,
        selectedAssetTypes: Set<Int>,
    ): Boolean {
        val resolved = state.resolveItem(item)
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            val hitName =
                item.name.contains(trimmed, ignoreCase = true) ||
                    (resolved !== item && resolved.name.contains(trimmed, ignoreCase = true))
            val hitDesc =
                item.description.contains(trimmed, ignoreCase = true) ||
                    (resolved !== item && resolved.description.contains(trimmed, ignoreCase = true))
            if (!hitName && !hitDesc) return false
        }
        val needsAssetType = filter.assetFilter != InventoryAssetFilter.ALL || selectedAssetTypes.isNotEmpty()
        if (needsAssetType) {
            val effType = state.effectiveAssetTypeForResolved(resolved)
            val typeMatches =
                when (filter.assetFilter) {
                    InventoryAssetFilter.ALL -> true
                    InventoryAssetFilter.CLOTHING -> effType == ASSET_CLOTHING || effType == ASSET_BODY_PART
                    InventoryAssetFilter.OBJECTS -> effType == ASSET_OBJECT || effType == ASSET_MESH
                    InventoryAssetFilter.LANDMARKS -> effType == ASSET_LANDMARK
                    InventoryAssetFilter.NOTECARDS -> effType == ASSET_NOTECARD
                    InventoryAssetFilter.TEXTURES -> effType == ASSET_TEXTURE
                    InventoryAssetFilter.ANIMATIONS -> effType == ASSET_ANIMATION || effType == ASSET_GESTURE
                    InventoryAssetFilter.SETTINGS -> effType == ASSET_SETTINGS
                }
            if (!typeMatches) return false
            if (selectedAssetTypes.isNotEmpty() && effType !in selectedAssetTypes) return false
        }
        for (perm in filter.permissionFilters) {
            val ok =
                when (perm) {
                    InventoryPermissionFilter.TRANSFERABLE -> resolved.canOwnerTransfer
                    InventoryPermissionFilter.COPYABLE -> resolved.canOwnerCopy
                    InventoryPermissionFilter.MODIFIABLE -> resolved.canOwnerModify
                }
            if (!ok) return false
        }
        return true
    }

    /**
     * Collects all loaded inventory items whose effective asset type (unwrapping `AT_LINK`) is
     * [ASSET_SETTINGS], filtered by optional [query] on name or description and sorted by name.
     */
    fun collectSettingsItems(
        state: InventoryState,
        query: String = "",
        excludeTrash: Boolean = true,
    ): List<InventoryItem> {
        val trimmed = query.trim()
        return state
            .allLoadedItems(excludeTrash = excludeTrash)
            .filter { item ->
                if (state.effectiveAssetType(item) != ASSET_SETTINGS) return@filter false
                if (trimmed.isEmpty()) return@filter true
                val resolved = state.resolveItem(item)
                item.name.contains(trimmed, ignoreCase = true) ||
                    resolved.name.contains(trimmed, ignoreCase = true) ||
                    item.description.contains(trimmed, ignoreCase = true) ||
                    resolved.description.contains(trimmed, ignoreCase = true)
            }
            .sortedBy { it.name.lowercase() }
    }

    /**
     * Resolves the [EnvironmentSettingsKind] for an EEP Settings [InventoryItem] using a cached
     * parsed asset when available, falling back to Second Life's `II_FLAGS_SUBTYPE_MASK` (`0xFF`:
     * `0 = Sky`, `1 = Water`, `2 = Day Cycle`).
     */
    fun inferSettingsKind(
        item: InventoryItem,
        cached: ParsedEnvironmentSettings? = null,
    ): EnvironmentSettingsKind {
        if (cached != null) return cached.kind
        return when (item.flags and 0xFF) {
            1 -> EnvironmentSettingsKind.WATER
            2 -> EnvironmentSettingsKind.DAY_CYCLE
            else -> EnvironmentSettingsKind.SKY
        }
    }

    /**
     * Resolves visible folders and items:
     * - When [viewMode] is [InventoryViewMode.RECENT], shows loaded non-trashed items matching
     *   [minCreationDateSec], [selectedAssetTypes] (or [assetFilter]), and optional [query], sorted by [sortOrder].
     * - When [viewMode] is [InventoryViewMode.ALL] and [query] is blank, shows the direct children
     *   (unless type filters are active) and filtered/sorted items of [currentFolderId].
     * - When [viewMode] is [InventoryViewMode.ALL] and [query] is non-blank, searches across ALL
     *   loaded folders (unless type filters are active) and items in [state], excluding Trash by
     *   default unless [includeTrash] is true.
     */
    fun resolveVisibleEntries(
        state: InventoryState,
        currentFolderId: UUID,
        query: String,
        viewMode: InventoryViewMode = InventoryViewMode.ALL,
        selectedAssetTypes: Set<Int> = emptySet(),
        minCreationDateSec: Int = 0,
        sortOrder: InventorySortOrder = InventorySortOrder.NAME_ASC,
        assetFilter: InventoryAssetFilter? = null,
        includeTrash: Boolean = false,
    ): InventoryVisibleEntries {
        val trimmed = query.trim()
        val unloadedCount = state.unloadedFolderCount
        val effectiveAssetTypes = if (selectedAssetTypes.isNotEmpty()) {
            selectedAssetTypes
        } else {
            assetFilter?.assetTypes.orEmpty()
        }
        if (viewMode == InventoryViewMode.RECENT) {
            return InventoryVisibleEntries(
                isGlobalSearch = false,
                folders = emptyList(),
                items = state.recentItems(
                    minCreationDateSec = minCreationDateSec,
                    assetTypes = effectiveAssetTypes,
                    query = trimmed,
                    sortOrder = sortOrder,
                ),
                isRecentView = true,
                unloadedFolderCount = unloadedCount,
            )
        }
        return if (trimmed.isEmpty()) {
            InventoryVisibleEntries(
                isGlobalSearch = false,
                folders = if (effectiveAssetTypes.isEmpty()) state.children(currentFolderId) else emptyList(),
                items = state.filterAndSortItems(
                    source = state.items[currentFolderId].orEmpty(),
                    assetTypes = effectiveAssetTypes,
                    sortOrder = sortOrder,
                ),
                isRecentView = false,
                unloadedFolderCount = unloadedCount,
            )
        } else {
            InventoryVisibleEntries(
                isGlobalSearch = true,
                folders = if (effectiveAssetTypes.isEmpty()) {
                    state.searchFolders(trimmed, includeTrash = includeTrash)
                } else {
                    emptyList()
                },
                items = state.searchItems(
                    query = trimmed,
                    assetTypes = effectiveAssetTypes.ifEmpty { null },
                    includeTrash = includeTrash,
                    sortOrder = sortOrder,
                ),
                isRecentView = false,
                unloadedFolderCount = unloadedCount,
            )
        }
    }

    /**
     * Resolves visible folders and items for the active [InventoryTab], search [query], and
     * asset-type / permission [filter] chips, aligned with Official Viewer `llinventoryfilter.cpp`.
     */
    fun resolveVisibleEntries(
        state: InventoryState,
        currentFolderId: UUID,
        query: String,
        filter: InventoryFilterState,
        wornWearables: Map<WearableType, List<WornWearable>> = emptyMap(),
        wornAttachmentIds: Set<UUID> = emptySet(),
        selectedAssetTypes: Set<Int> = emptySet(),
        minCreationDateSec: Int = 0,
        sortOrder: InventorySortOrder? = null,
    ): InventoryVisibleEntries {
        val trimmed = query.trim()
        val unloadedCount = state.unloadedFolderCount
        val hasExtraTypeFilter = selectedAssetTypes.isNotEmpty()
        val hasAnyItemFilter = filter.hasActiveItemFilter || hasExtraTypeFilter

        fun List<InventoryItem>.sortedByOrder(defaultOrder: InventorySortOrder): List<InventoryItem> = sortItemsByOrder(this, sortOrder ?: defaultOrder)

        return when (filter.tab) {
            InventoryTab.ALL -> {
                if (trimmed.isEmpty() && !hasAnyItemFilter) {
                    InventoryVisibleEntries(
                        isGlobalSearch = false,
                        folders = state.children(currentFolderId),
                        items = state.items[currentFolderId].orEmpty().sortedByOrder(InventorySortOrder.NAME_ASC),
                        isRecentView = false,
                        unloadedFolderCount = unloadedCount,
                    )
                } else {
                    val matchedFolders =
                        if (trimmed.isNotEmpty() && !hasAnyItemFilter) {
                            state.searchFolders(trimmed, includeTrash = filter.includeTrash)
                        } else {
                            emptyList()
                        }
                    val sourceItems =
                        if (trimmed.isNotEmpty()) {
                            state.searchItems(
                                query = trimmed,
                                assetTypes = filter.assetFilter.assetTypes.ifEmpty { null },
                                includeTrash = filter.includeTrash,
                            )
                        } else {
                            state.allLoadedItems(excludeTrash = !filter.includeTrash)
                        }
                    val matchedItems =
                        sourceItems
                            .filter { matchesFilters(state, it, trimmed, filter, selectedAssetTypes) }
                            .sortedByOrder(InventorySortOrder.NAME_ASC)
                    InventoryVisibleEntries(
                        isGlobalSearch = true,
                        folders = matchedFolders,
                        items = matchedItems,
                        isRecentView = false,
                        unloadedFolderCount = unloadedCount,
                    )
                }
            }

            InventoryTab.RECENT -> {
                val recentItems =
                    state
                        .allLoadedItems(excludeTrash = !filter.includeTrash)
                        .filter {
                            !it.isLink &&
                                (minCreationDateSec <= 0 || it.creationDate >= minCreationDateSec) &&
                                matchesFilters(state, it, trimmed, filter, selectedAssetTypes)
                        }
                        .sortedByOrder(InventorySortOrder.NEWEST_FIRST)
                InventoryVisibleEntries(
                    isGlobalSearch = true,
                    folders = emptyList(),
                    items = recentItems,
                    isRecentView = true,
                    unloadedFolderCount = unloadedCount,
                )
            }

            InventoryTab.WORN -> {
                val seen = LinkedHashSet<UUID>()
                val wornList = ArrayList<InventoryItem>()
                // 1. Active wearables from ViewerSession.wornWearables
                for (entries in wornWearables.values) {
                    for (entry in entries) {
                        val found = state.findItem(entry.itemId)?.let { state.resolveItem(it) }
                        if (found != null && seen.add(found.id)) {
                            wornList.add(found)
                        }
                    }
                }
                // 2. Live attached items from ViewerSession.wornAttachmentIds
                for (attachmentId in wornAttachmentIds) {
                    val found = state.findItem(attachmentId)?.let { state.resolveItem(it) }
                    if (found != null && seen.add(found.id)) {
                        wornList.add(found)
                    }
                }
                // 3. Current Outfit Folder (FT_CURRENT_OUTFIT = 46) items & resolved links
                val cofId = state.currentOutfitFolderId()
                if (cofId != null) {
                    for (raw in state.items[cofId].orEmpty()) {
                        if (state.effectiveAssetType(raw) == ASSET_LINK_FOLDER) continue
                        val resolved = state.resolveItem(raw)
                        if (seen.add(resolved.id)) {
                            wornList.add(resolved)
                        }
                    }
                }
                val filteredWorn =
                    wornList
                        .filter { matchesFilters(state, it, trimmed, filter, selectedAssetTypes) }
                        .sortedByOrder(InventorySortOrder.NAME_ASC)
                InventoryVisibleEntries(
                    isGlobalSearch = true,
                    folders = emptyList(),
                    items = filteredWorn,
                    isRecentView = false,
                    unloadedFolderCount = unloadedCount,
                )
            }

            InventoryTab.INBOX -> {
                val inboxId = state.receivedItemsFolderId()
                if (inboxId == null) {
                    InventoryVisibleEntries(
                        isGlobalSearch = false,
                        folders = emptyList(),
                        items = emptyList(),
                        isRecentView = false,
                        unloadedFolderCount = unloadedCount,
                    )
                } else {
                    val inboxFolders =
                        if (!hasAnyItemFilter) {
                            state.children(inboxId).filter { f ->
                                trimmed.isEmpty() || f.name.contains(trimmed, ignoreCase = true)
                            }
                        } else {
                            emptyList()
                        }
                    val inboxItems =
                        state.items[inboxId]
                            .orEmpty()
                            .filter { matchesFilters(state, it, trimmed, filter, selectedAssetTypes) }
                            .sortedByOrder(InventorySortOrder.NEWEST_FIRST)
                    InventoryVisibleEntries(
                        isGlobalSearch = false,
                        folders = inboxFolders,
                        items = inboxItems,
                        isRecentView = false,
                        unloadedFolderCount = unloadedCount,
                    )
                }
            }
        }
    }

    /** Primary single-tap behavior on an [InventoryItem]. */
    fun primaryTapDecision(item: InventoryItem): InventoryPrimaryTapDecision = primaryTapDecisionForType(item.assetType)

    /** Primary single-tap behavior on an [InventoryItem], following loaded `AT_LINK` and `AT_LINK_FOLDER` targets. */
    fun primaryTapDecision(state: InventoryState, item: InventoryItem): InventoryPrimaryTapDecision {
        if (state.isItemInTrash(item)) {
            return InventoryPrimaryTapDecision.OPEN_ACTION_SHEET
        }
        if (state.resolveLinkedFolderId(item) != null) {
            return InventoryPrimaryTapDecision.OPEN_LINKED_FOLDER
        }
        return primaryTapDecisionForType(state.resolveItem(item).assetType)
    }

    private fun primaryTapDecisionForType(assetType: Int): InventoryPrimaryTapDecision = when (assetType) {
        ASSET_LANDMARK -> InventoryPrimaryTapDecision.OPEN_LANDMARK_TELEPORT_CONFIRM
        ASSET_NOTECARD -> InventoryPrimaryTapDecision.OPEN_NOTECARD_READER
        ASSET_TEXTURE -> InventoryPrimaryTapDecision.OPEN_TEXTURE_PREVIEW
        ASSET_SCRIPT -> InventoryPrimaryTapDecision.OPEN_SCRIPT_EDITOR
        else -> InventoryPrimaryTapDecision.OPEN_ACTION_SHEET
    }

    /**
     * Computes which organization, sharing, and properties actions are permitted for [target]:
     * - Protected system folders (`typeDefault != -1 && typeDefault != 47`, or `rootId`) can NEVER
     *   be renamed, moved, deleted, or shared.
     * - Items require `PERM_TRANSFER` (`0x00002000L`) and must not be links or in Trash to share;
     *   no-copy transferable items flag [InventoryActionCapabilities.requiresNoCopyTransferConfirm].
     * - Deleting user folders or items moves them to Trash first when Trash exists and they are not
     *   already in Trash; permanent deletion is only offered (with confirmation) once in Trash or
     *   when the grid has no Trash folder.
     * - Giving an item to another resident requires transfer permission (`PERM_TRANSFER = 0x2000L`),
     *   excludes links, and excludes items in Trash.
     */
    fun capabilitiesFor(
        state: InventoryState,
        target: InventoryTarget,
    ): InventoryActionCapabilities {
        val trashId = state.trashFolderId()
        return when (target) {
            is InventoryTarget.Folder -> {
                val folder = target.folder
                val protected = state.isProtectedFolder(folder.id)
                val isTrashRoot = folder.typeDefault == 14 || (trashId != null && folder.id == trashId)
                val inTrash = state.isFolderInTrash(folder.id)
                val inTrashSubtree = isTrashRoot || inTrash
                val inCurrentOutfit = state.isCurrentOutfitFolder(folder.id)
                var hasUnshareableDescendant = false
                var hasNoCopyDescendant = false
                if (!protected && !inTrash && !isTrashRoot && !inCurrentOutfit) {
                    val subtreeIds = state.subtreeFolderIds(folder.id)
                    for (fid in subtreeIds) {
                        val folderItems = state.items[fid] ?: continue
                        for (item in folderItems) {
                            if (item.isLink || !item.canOwnerTransfer) {
                                hasUnshareableDescendant = true
                                break
                            }
                            if (!item.canOwnerCopy) {
                                hasNoCopyDescendant = true
                            }
                        }
                        if (hasUnshareableDescendant) break
                    }
                }
                val canShareFolder = !protected && !inTrash && !isTrashRoot && !inCurrentOutfit && !hasUnshareableDescendant
                InventoryActionCapabilities(
                    isProtectedSystemFolder = protected,
                    isTrashRootFolder = isTrashRoot,
                    canCreateSubfolder = !inTrashSubtree && !inCurrentOutfit,
                    canRename = !protected && !inCurrentOutfit,
                    canMove = !protected && !inCurrentOutfit,
                    canCopy = false,
                    canCreateLink = false,
                    canRestoreFromTrash = !protected && !inCurrentOutfit && inTrash,
                    canMoveToTrash = !protected && !inCurrentOutfit && trashId != null && !inTrash && !isTrashRoot,
                    canDeletePermanentlyWithConfirm = !protected && !inCurrentOutfit && (inTrash || trashId == null),
                    canEmptyTrashWithConfirm = isTrashRoot,
                    canShare = canShareFolder,
                    requiresNoCopyTransferConfirm = canShareFolder && hasNoCopyDescendant,
                    canViewProperties = false,
                    canUseItemActions = false,
                )
            }

            is InventoryTarget.Item -> {
                val item = target.item
                val inTrash = state.isItemInTrash(item)
                val resolvedInTrash = state.isItemInTrash(state.resolveItem(item))
                val inCurrentOutfit = state.isItemInCurrentOutfit(item)
                val transferable = !inCurrentOutfit && !inTrash && !item.isLink && item.canOwnerTransfer
                InventoryActionCapabilities(
                    isProtectedSystemFolder = false,
                    isTrashRootFolder = false,
                    canCreateSubfolder = !inCurrentOutfit && (trashId == null || !state.isInSubtree(item.parentId, trashId)),
                    canRename = !inCurrentOutfit,
                    canMove = !inCurrentOutfit,
                    canCopy = !inCurrentOutfit && !inTrash && !item.isLink && item.canOwnerCopy,
                    canCreateLink = !inCurrentOutfit && !inTrash && !item.isLink,
                    canRestoreFromTrash = !inCurrentOutfit && inTrash,
                    canMoveToTrash = !inCurrentOutfit && trashId != null && !inTrash,
                    canDeletePermanentlyWithConfirm = !inCurrentOutfit && (inTrash || trashId == null),
                    canEmptyTrashWithConfirm = false,
                    canShare = transferable,
                    requiresNoCopyTransferConfirm = transferable && !item.canOwnerCopy,
                    canViewProperties = true,
                    canUseItemActions = !inTrash && !resolvedInTrash,
                )
            }
        }
    }

    /** Folder type constants for Trash (`FT_TRASH`) and Lost And Found (`FT_LOST_AND_FOUND`). */
    const val FOLDER_TYPE_TRASH = 14
    const val FOLDER_TYPE_LOST_AND_FOUND = 16

    /**
     * Returns true when [folder] is a protected system folder, root folder, Trash root,
     * Lost and Found root, or inside Current Outfit and must never be bulk-deleted or moved.
     */
    fun isProtectedForBulkDelete(state: InventoryState, folder: InventoryFolder): Boolean {
        val trashId = state.trashFolderId()
        return state.isProtectedFolder(folder.id) ||
            state.isCurrentOutfitFolder(folder.id) ||
            folder.id == state.rootId ||
            folder.id == trashId ||
            folder.typeDefault == FOLDER_TYPE_TRASH ||
            folder.typeDefault == FOLDER_TYPE_LOST_AND_FOUND
    }

    /**
     * Resolves [selectedIds] to concrete [InventoryTarget]s present in [state], preserving order.
     */
    fun resolveSelectedTargets(
        state: InventoryState,
        selectedIds: Set<UUID>,
    ): List<InventoryTarget> {
        if (selectedIds.isEmpty()) return emptyList()
        val targets = ArrayList<InventoryTarget>(selectedIds.size)
        for (id in selectedIds) {
            val folder = state.folders[id]
            if (folder != null) {
                targets.add(InventoryTarget.Folder(folder))
                continue
            }
            val item = state.findItem(id)
            if (item != null) {
                targets.add(InventoryTarget.Item(item))
            }
        }
        return targets
    }

    /**
     * Computes the intersection of allowed bulk actions for [targets]:
     * - [InventoryBulkCapabilities.canMove]: every selected target can be moved (excludes protected system folders).
     * - [InventoryBulkCapabilities.canMoveToTrash]: every selected target can move to Trash (excludes protected
     *   system folders, Trash/Lost and Found roots, and entries already in Trash).
     * - [InventoryBulkCapabilities.canWearOrAdd]: every selected target is a non-trashed wearable or attachable item.
     * - [InventoryBulkCapabilities.canDetach]: every selected target is a currently worn (non-mandatory body part)
     *   or attached item.
     * - [InventoryBulkCapabilities.canShare]: every selected target can be shared (transferable non-link items
     *   or non-protected folders outside Trash).
     */
    fun bulkCapabilitiesFor(
        state: InventoryState,
        targets: List<InventoryTarget>,
        wornWearables: Map<WearableType, List<WornWearable>> = emptyMap(),
        wornAttachmentIds: Set<UUID> = emptySet(),
    ): InventoryBulkCapabilities {
        if (targets.isEmpty()) return InventoryBulkCapabilities()

        var canMove = true
        var canMoveToTrash = true
        var canRestoreFromTrash = true
        var canDeletePermanently = true
        var canWearOrAdd = true
        var canDetach = true
        var canShare = true
        var requiresNoCopy = false
        var hasProtected = false

        for (target in targets) {
            val caps = capabilitiesFor(state, target)
            if (caps.isProtectedSystemFolder || caps.isTrashRootFolder) {
                hasProtected = true
            }
            if (target is InventoryTarget.Folder && isProtectedForBulkDelete(state, target.folder)) {
                hasProtected = true
                canMove = false
                canMoveToTrash = false
                canRestoreFromTrash = false
                canDeletePermanently = false
                canShare = false
            }
            if (!caps.canMove) canMove = false
            if (!caps.canMoveToTrash) canMoveToTrash = false
            if (!caps.canRestoreFromTrash) canRestoreFromTrash = false
            if (!caps.canDeletePermanentlyWithConfirm) canDeletePermanently = false
            if (!caps.canShare) canShare = false
            if (caps.requiresNoCopyTransferConfirm) requiresNoCopy = true

            when (target) {
                is InventoryTarget.Folder -> {
                    canWearOrAdd = false
                    canDetach = false
                }

                is InventoryTarget.Item -> {
                    val item = target.item
                    val inTrash = state.isItemInTrash(item)
                    if (inTrash || !isWearableOrAttachable(state, item)) {
                        canWearOrAdd = false
                    }
                    val worn = findWornWearable(state, item, wornWearables)
                    val attached = isItemAttached(item, state, wornAttachmentIds)
                    val detachableWearable = worn != null && !worn.wearableType.isBodyPart
                    if (!detachableWearable && !attached) {
                        canDetach = false
                    }
                }
            }
        }

        return InventoryBulkCapabilities(
            selectedCount = targets.size,
            canMove = canMove,
            canMoveToTrash = canMoveToTrash,
            canRestoreFromTrash = canRestoreFromTrash,
            canDeletePermanently = canDeletePermanently,
            canWearOrAdd = canWearOrAdd,
            canDetach = canDetach,
            canShare = canShare,
            requiresNoCopyTransferConfirm = canShare && requiresNoCopy,
            hasProtectedSelection = hasProtected,
        )
    }

    /**
     * Eligible destination folders when bulk-moving [targets]: excludes Trash and its descendants,
     * and excludes every selected folder and its descendants to prevent cycles.
     */
    fun eligibleBulkMoveTargets(
        state: InventoryState,
        targets: List<InventoryTarget>,
    ): List<InventoryFolder> {
        val movingFolderIds = targets.mapNotNull { (it as? InventoryTarget.Folder)?.folder?.id }
        val base = state.eligibleMoveTargets(movingFolderId = null)
        if (movingFolderIds.isEmpty()) return base
        return base.filter { candidate ->
            movingFolderIds.none { movingId -> state.isInSubtree(candidate.id, movingId) }
        }
    }

    /**
     * Formats a concise completion summary for bulk operations, reporting both succeeded and failed
     * counts when partial failures occur.
     */
    fun formatBulkActionSummary(
        actionPastTense: String,
        succeeded: Int,
        failed: Int,
    ): String {
        val noun = if (succeeded == 1) "item" else "items"
        return when {
            failed == 0 && succeeded > 0 -> "$actionPastTense $succeeded $noun."
            succeeded > 0 && failed > 0 -> "$actionPastTense $succeeded $noun ($failed failed)."
            failed > 0 -> "Failed for $failed ${if (failed == 1) "item" else "items"}."
            else -> "No items were changed."
        }
    }

    /**
     * Resolve the active base outfit folder UUID from Current Outfit Folder `AT_LINK_FOLDER`
     * entries using [InventoryState.resolveLinkedFolderId].
     */
    fun resolveActiveBaseOutfitFolderId(
        state: InventoryState,
        cofId: UUID?,
    ): UUID? {
        if (cofId == null) return null
        val cofItems = state.items[cofId].orEmpty()
        for (item in cofItems) {
            if (item.assetType != ASSET_LINK_FOLDER) continue
            val resolved = state.resolveLinkedFolderId(item)
            if (resolved != null) return resolved
        }
        return null
    }

    /**
     * Filter saved outfit [folders] by case-insensitive substring [query] against the folder name
     * or any already-loaded child item name (without crawling unloaded folders).
     */
    fun filterSavedOutfits(
        folders: List<InventoryFolder>,
        state: InventoryState,
        query: String,
    ): List<InventoryFolder> {
        val needle = query.trim()
        if (needle.isEmpty()) return folders
        return folders.filter { folder ->
            if (folder.name.contains(needle, ignoreCase = true)) {
                true
            } else {
                val children = state.items[folder.id].orEmpty()
                children.any { child ->
                    if (child.assetType == ASSET_LINK_FOLDER) {
                        false
                    } else {
                        child.name.contains(needle, ignoreCase = true) ||
                            state.resolveItem(child).name.contains(needle, ignoreCase = true)
                    }
                }
            }
        }
    }

    /**
     * Filter currently worn [wearables] by case-insensitive substring [query] against item name
     * or wearable slot label.
     */
    fun filterWornWearables(
        wearables: List<WornWearable>,
        query: String,
    ): List<WornWearable> {
        val needle = query.trim()
        if (needle.isEmpty()) return wearables
        return wearables.filter { worn ->
            worn.name.contains(needle, ignoreCase = true) ||
                worn.wearableType.label.contains(needle, ignoreCase = true)
        }
    }

    /**
     * Filter currently worn [attachments] by case-insensitive substring [query] against item name
     * or resolved attachment slot label.
     */
    fun filterWornAttachments(
        attachments: List<InventoryItem>,
        query: String,
        slotLabelFor: (InventoryItem) -> String,
    ): List<InventoryItem> {
        val needle = query.trim()
        if (needle.isEmpty()) return attachments
        return attachments.filter { item ->
            item.name.contains(needle, ignoreCase = true) ||
                slotLabelFor(item).contains(needle, ignoreCase = true)
        }
    }

    /**
     * Resolve a concise human-readable type or wearable slot label for an item inside a saved
     * outfit folder (e.g., `"Shirt"`, `"Shape"`, `"Object link"`).
     */
    fun resolveOutfitContentLabel(
        state: InventoryState,
        item: InventoryItem,
    ): String {
        val wearableType = state.resolveWearableType(item)
        if (wearableType != null) return wearableType.label
        return assetTypeLabel(state, item)
    }

    /** Compute the minimal link diff to reconcile an existing outfit folder with [desiredTargetIds]. */
    fun computeOutfitLinkDiff(
        existingItems: List<InventoryItem>,
        desiredTargetIds: Collection<UUID>,
    ): OutfitLinkDiff = coreComputeOutfitLinkDiff(existingItems, desiredTargetIds)
}
