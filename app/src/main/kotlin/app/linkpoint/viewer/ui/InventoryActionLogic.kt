package app.linkpoint.viewer.ui

import android.content.Context
import androidx.annotation.StringRes
import app.linkpoint.core.env.EnvironmentSettingsKind
import app.linkpoint.core.env.ParsedEnvironmentSettings
import app.linkpoint.core.inventory.NotecardParser
import app.linkpoint.core.model.BulkInventoryResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventorySortOrder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.OutfitLinkDiff
import app.linkpoint.core.model.PreparedInventoryQuery
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.LocaleFormatters
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.PriorityQueue
import java.util.UUID
import app.linkpoint.core.model.computeOutfitLinkDiff as coreComputeOutfitLinkDiff

/** Typed, `@StringRes`-backed reasons why an inventory folder or item cannot be shared. */
enum class InventoryShareBlockedReason(
    @param:StringRes val messageResId: Int,
) {
    LIBRARY_FOLDER(R.string.inventory_share_blocked_library_folder),
    SYSTEM_FOLDER(R.string.inventory_share_blocked_system_folder),
    TRASH_FOLDER(R.string.inventory_share_blocked_trash_folder),
    CURRENT_OUTFIT_FOLDER(R.string.inventory_share_blocked_current_outfit_folder),
    FOLDER_CONTAINS_LINKS(R.string.inventory_share_blocked_folder_contains_links),
    FOLDER_CONTAINS_NON_TRANSFERABLE(R.string.inventory_share_blocked_folder_contains_non_transferable),
    FOLDER_CANNOT_BE_SHARED(R.string.inventory_share_blocked_folder_generic),
    LIBRARY_ITEM(R.string.inventory_share_blocked_library_item),
    CURRENT_OUTFIT_ITEM(R.string.inventory_share_blocked_current_outfit_item),
    TRASH_ITEM(R.string.inventory_share_blocked_trash_item),
    LINK_ITEM(R.string.inventory_share_blocked_link_item),
    NON_TRANSFERABLE_ITEM(R.string.inventory_share_blocked_non_transferable_item),
    ITEM_CANNOT_BE_SHARED(R.string.inventory_share_blocked_item_generic),
    RLVA_RESTRICTED(R.string.inventory_share_blocked_rlva),
}

/** Typed user-facing outfit action feedback that can be tested on JVM or resolved via Android [Context]. */
sealed interface OutfitActionFeedback {
    data class Text(val message: String) : OutfitActionFeedback

    data class Resource(
        @param:StringRes val resId: Int,
        val formatArgs: List<Any> = emptyList(),
    ) : OutfitActionFeedback

    fun resolve(context: Context): String = when (this) {
        is Text -> message

        is Resource -> if (formatArgs.isEmpty()) {
            context.getString(resId)
        } else {
            context.getString(resId, *formatArgs.toTypedArray())
        }
    }
}

/**
 * Pure routed outcome for an [OutfitActionResult], pairing the resolved [feedback]
 * with [isError] (`!result.isSuccess`) so callers can dispatch to notice vs. error banners.
 */
data class OutfitActionOutcome(
    val feedback: OutfitActionFeedback,
    val isError: Boolean,
)

/**
 * Resolved user-facing message paired with [isError] (`!result.isSuccess`) for UI dispatch.
 */
data class FormattedOutfitActionOutcome(
    val message: String,
    val isError: Boolean,
)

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
    OPEN_SOUND_PREVIEW,
    OPEN_ANIMATION_PREVIEW,
    OPEN_ACTION_SHEET,
}

enum class InventoryViewMode(val label: String, @param:StringRes val labelRes: Int) {
    ALL("All", labelRes = R.string.enum_inventory_view_mode_all),
    RECENT("Recent", labelRes = R.string.enum_inventory_view_mode_recent),
}

enum class InventoryLayoutMode(val prefValue: String) {
    LIST("list"),
    GRID("grid"),
    ;

    companion object {
        fun fromPrefValue(value: String?): InventoryLayoutMode = entries.firstOrNull { it.prefValue.equals(value, ignoreCase = true) } ?: LIST
    }
}

enum class RecentTimeWindow(
    val label: String,
    val durationSeconds: Long?,
    @param:StringRes val labelRes: Int,
) {
    SINCE_LOGIN("Since login", null, labelRes = R.string.enum_recent_time_window_since_login),
    LAST_24H("24h", 86_400L, labelRes = R.string.enum_recent_time_window_last_24h),
    LAST_7D("7d", 7L * 86_400L, labelRes = R.string.enum_recent_time_window_last_7d),
    LAST_30D("30d", 30L * 86_400L, labelRes = R.string.enum_recent_time_window_last_30d),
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
    LIBRARY,
}
enum class InventoryAssetFilter(
    val label: String,
    val assetTypes: Set<Int>,
    @param:StringRes val labelRes: Int,
) {
    ALL("All", emptySet(), labelRes = R.string.enum_inventory_asset_filter_all),
    CLOTHING("Clothing", setOf(InventoryActionLogic.ASSET_CLOTHING, InventoryActionLogic.ASSET_BODY_PART), labelRes = R.string.enum_inventory_asset_filter_clothing),
    OBJECTS("Objects", setOf(InventoryActionLogic.ASSET_OBJECT, InventoryActionLogic.ASSET_MESH), labelRes = R.string.enum_inventory_asset_filter_objects),
    LANDMARKS("Landmarks", setOf(InventoryActionLogic.ASSET_LANDMARK), labelRes = R.string.enum_inventory_asset_filter_landmarks),
    NOTECARDS("Notecards", setOf(InventoryActionLogic.ASSET_NOTECARD), labelRes = R.string.enum_inventory_asset_filter_notecards),
    TEXTURES("Textures", setOf(InventoryActionLogic.ASSET_TEXTURE), labelRes = R.string.enum_inventory_asset_filter_textures),
    ANIMATIONS("Animations", setOf(InventoryActionLogic.ASSET_ANIMATION, InventoryActionLogic.ASSET_GESTURE), labelRes = R.string.enum_inventory_asset_filter_animations),
    SETTINGS("Settings", setOf(InventoryActionLogic.ASSET_SETTINGS), labelRes = R.string.enum_inventory_asset_filter_settings),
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

/**
 * Pure immutable transition state for the competing category (`assetFilter`) and extra asset-type
 * (`selectedAssetTypes`) filter chip groups in `InventoryScreen`.
 */
data class InventoryChipFilterSelection(
    val filterState: InventoryFilterState = InventoryFilterState(),
    val selectedAssetTypes: Set<Int> = emptySet(),
) {
    /**
     * Counts all active filter rules across category (`assetFilter` excluding [InventoryAssetFilter.ALL]),
     * additive extra asset types (`selectedAssetTypes`), permission toggles (`permissionFilters`),
     * and Trash inclusion (`includeTrash`).
     */
    val activeFilterCount: Int
        get() = (if (filterState.assetFilter != InventoryAssetFilter.ALL) 1 else 0) +
            selectedAssetTypes.size +
            filterState.permissionFilters.size +
            (if (filterState.includeTrash) 1 else 0)

    /** True when at least one inventory filter rule is active. */
    val hasActiveFilters: Boolean
        get() = activeFilterCount > 0

    /** Selects a category chip and clears any active extra asset-type chips. */
    fun selectAssetFilter(assetFilter: InventoryAssetFilter): InventoryChipFilterSelection = copy(
        filterState = filterState.copy(assetFilter = assetFilter),
        selectedAssetTypes = emptySet(),
    )

    /**
     * Toggles an extra asset-type chip (e.g. Gesture, Script, Sound) and resets `assetFilter`
     * to [InventoryAssetFilter.ALL] when activating it.
     */
    fun toggleExtraAssetType(assetType: Int): InventoryChipFilterSelection {
        val activating = assetType !in selectedAssetTypes
        val nextAssetTypes = if (activating) {
            selectedAssetTypes + assetType
        } else {
            selectedAssetTypes - assetType
        }
        val nextFilterState = if (activating) {
            filterState.copy(assetFilter = InventoryAssetFilter.ALL)
        } else {
            filterState
        }
        return copy(
            filterState = nextFilterState,
            selectedAssetTypes = nextAssetTypes,
        )
    }
}
data class InventoryActionCapabilities(
    val isProtectedSystemFolder: Boolean,
    val isTrashRootFolder: Boolean,
    val isLostAndFoundRootFolder: Boolean = false,
    val canCreateSubfolder: Boolean,
    val canRename: Boolean,
    val canMove: Boolean,
    val canCopy: Boolean,
    val canCreateLink: Boolean,
    val canRestoreFromTrash: Boolean,
    val canMoveToTrash: Boolean,
    val canDeletePermanentlyWithConfirm: Boolean,
    val canEmptyTrashWithConfirm: Boolean,
    val canEmptyLostAndFoundWithConfirm: Boolean = false,
    val canShare: Boolean = false,
    val requiresNoCopyTransferConfirm: Boolean = false,
    val hasUnloadedShareSubtree: Boolean = false,
    val canViewProperties: Boolean = false,
    val canUseItemActions: Boolean = false,
    val canRez: Boolean = false,
    val canFindOriginal: Boolean = false,
    val canFindAllLinks: Boolean = false,
    val canReplaceLinks: Boolean = false,
    val canCleanupBrokenLinks: Boolean = false,
)

/**
 * Pure resolution outcome for the "Find Original" action on an inventory link or outfit entry.
 */
sealed interface FindOriginalResolution {
    /** Link resolved to an existing item or folder in [InventoryState]. */
    data class Resolved(
        val targetId: UUID,
        val isFolder: Boolean,
        val isLibrary: Boolean,
        val navigationPath: List<UUID>,
    ) : FindOriginalResolution

    /** Target is not loaded yet while background folder sync/crawl is still incomplete. */
    data class NotYetLoaded(
        val targetId: UUID?,
        val isFolder: Boolean,
    ) : FindOriginalResolution

    /** Target is missing, purged, cyclic, or has no valid UUID. */
    data class Broken(
        val targetId: UUID?,
        val isFolder: Boolean,
    ) : FindOriginalResolution
}

data class InventoryVisibleEntries(
    val isGlobalSearch: Boolean,
    val folders: List<InventoryFolder>,
    val items: List<InventoryItem>,
    val isRecentView: Boolean = false,
    val unloadedFolderCount: Int = 0,
)

/**
 * Pure tab-scoped folder context for `InventoryScreen` toolbar actions, upload destination,
 * unloaded-folder refresh, and folder outfit chips.
 */
data class InventoryTabFolderContext(
    val actionFolderId: UUID?,
    val actionFolder: InventoryFolder?,
    val isTrashRoot: Boolean,
    val isLostAndFoundRoot: Boolean = false,
    val isInTrashSubtree: Boolean,
    val isInCurrentOutfitSubtree: Boolean,
    val canEmptyTrash: Boolean,
    val canEmptyLostAndFound: Boolean = false,
    val canCreateInFolder: Boolean,
    val canWearFolderOutfit: Boolean,
    val manualRefreshFolderId: UUID?,
    val unloadedRefreshFolderId: UUID?,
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

    fun retainValid(isValid: (UUID) -> Boolean): InventorySelectionState {
        if (selectedIds.isEmpty()) return this
        val pruned = selectedIds.filterTo(LinkedHashSet(selectedIds.size), isValid)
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
    val hasUnloadedShareSubtree: Boolean = false,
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
    fun isAttachableObject(state: InventoryState, item: InventoryItem): Boolean = state.isAttachableItem(item)

    /**
     * Filter Current Outfit Folder entries to worn attachable objects and meshes (`6` / `49`),
     * excluding wearables, gestures (`21`), folder links (`25`), and unresolved non-attachable links.
     */
    fun filterCofWornAttachments(
        state: InventoryState,
        cofItems: List<InventoryItem>,
        wornWearableItemIds: Set<UUID>,
        isSessionWearable: (InventoryItem) -> Boolean = { false },
    ): List<InventoryItem> = cofItems.filter { item ->
        val targetId = state.linkTargetId(item)
        state.isAttachableItem(item) &&
            item.id !in wornWearableItemIds &&
            targetId !in wornWearableItemIds &&
            (item.assetId == null || item.assetId !in wornWearableItemIds) &&
            !isWearable(state, item) &&
            !isSessionWearable(item)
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

    /** Returns true when either a session-level outfit mutation or a folder outfit swap is in progress. */
    fun isOutfitMutationBusy(
        isSessionOutfitMutationBusy: Boolean,
        activeOutfitOperationFolderId: UUID?,
    ): Boolean = isSessionOutfitMutationBusy || activeOutfitOperationFolderId != null

    /**
     * Shared UI guard for outfit and attachment mutation controls.
     * Returns true only when the session is connected, no outfit mutation is in flight,
     * and the target is not a mandatory body part.
     */
    fun canMutateOutfit(
        isConnected: Boolean,
        isOutfitMutationBusy: Boolean,
        isMandatory: Boolean = false,
    ): Boolean = isConnected && !isOutfitMutationBusy && !isMandatory

    /** Shared UI guard for taking off a worn wearable, blocking mandatory body parts even when connected and idle. */
    fun canTakeOffWearable(
        isConnected: Boolean,
        isOutfitMutationBusy: Boolean,
        isMandatory: Boolean,
    ): Boolean = canMutateOutfit(
        isConnected = isConnected,
        isOutfitMutationBusy = isOutfitMutationBusy,
        isMandatory = isMandatory,
    )

    /** Standard alpha for enabled (`1f`) vs. disabled (`0.5f`) outfit action rows. */
    fun outfitActionAlpha(enabled: Boolean): Float = if (enabled) 1f else 0.5f

    /** Encodes an SL attachment point ID with the `0x80` Add flag when [add] is true. */
    fun encodeAttachmentPoint(attachmentPt: Int, add: Boolean): Int {
        val basePoint = attachmentPt and 0x7F
        return if (add) basePoint or ATTACHMENT_ADD_FLAG else basePoint
    }

    /** Resolves a typed [OutfitActionResult] into a localized-resource or verbatim [OutfitActionFeedback]. */
    fun resolveOutfitActionResult(
        result: OutfitActionResult,
        successFeedback: (OutfitActionResult.Success) -> OutfitActionFeedback,
    ): OutfitActionFeedback = when (result) {
        is OutfitActionResult.Success -> successFeedback(result)

        OutfitActionResult.NotConnected -> OutfitActionFeedback.Resource(R.string.outfits_action_not_connected)

        is OutfitActionResult.BlockedByRlva -> result.reason?.takeIf { it.isNotBlank() }
            ?.let(OutfitActionFeedback::Text)
            ?: OutfitActionFeedback.Resource(R.string.outfits_action_blocked_by_rlva)

        is OutfitActionResult.MandatoryBodyPart -> result.wearableType?.let { wt ->
            OutfitActionFeedback.Resource(
                R.string.outfits_action_mandatory_body_part,
                listOf(wt.label),
            )
        } ?: OutfitActionFeedback.Resource(R.string.outfits_action_mandatory_body_part_generic)

        is OutfitActionResult.UnsupportedItem -> result.detail?.takeIf { it.isNotBlank() }
            ?.let(OutfitActionFeedback::Text)
            ?: OutfitActionFeedback.Resource(R.string.outfits_action_unsupported_item)

        is OutfitActionResult.NotWorn -> result.detail?.takeIf { it.isNotBlank() }
            ?.let(OutfitActionFeedback::Text)
            ?: OutfitActionFeedback.Resource(R.string.outfits_action_not_worn)

        is OutfitActionResult.Failed -> result.reason.takeIf { it.isNotBlank() }
            ?.let(OutfitActionFeedback::Text)
            ?: OutfitActionFeedback.Resource(R.string.outfits_action_failed)
    }

    /**
     * Pure outcome-routing helper pairing [resolveOutfitActionResult] with `isError = !result.isSuccess`,
     * substituting [fallbackErrorFeedback] if a failure resolves to blank text.
     */
    fun routeOutfitActionResult(
        result: OutfitActionResult,
        fallbackErrorFeedback: OutfitActionFeedback? = null,
        successFeedback: (OutfitActionResult.Success) -> OutfitActionFeedback,
    ): OutfitActionOutcome {
        val isError = !result.isSuccess
        val resolved = resolveOutfitActionResult(result, successFeedback)
        val effectiveFeedback = if (
            isError &&
            fallbackErrorFeedback != null &&
            resolved is OutfitActionFeedback.Text &&
            resolved.message.isBlank()
        ) {
            fallbackErrorFeedback
        } else {
            resolved
        }
        return OutfitActionOutcome(
            feedback = effectiveFeedback,
            isError = isError,
        )
    }

    /**
     * Applies [fallbackErrorMessage] when [isError] is true and [rawMessage] is blank.
     */
    fun resolveOutfitActionMessage(
        rawMessage: String,
        isError: Boolean,
        fallbackErrorMessage: String? = null,
    ): String = if (isError && rawMessage.isBlank() && !fallbackErrorMessage.isNullOrBlank()) {
        fallbackErrorMessage
    } else {
        rawMessage
    }

    /** Formats a typed [OutfitActionResult] into a localized user-facing status message. */
    fun formatOutfitActionResult(
        context: Context,
        result: OutfitActionResult,
        successMessage: (OutfitActionResult.Success) -> String,
    ): String = resolveOutfitActionResult(result) { ok ->
        OutfitActionFeedback.Text(successMessage(ok))
    }.resolve(context)

    /**
     * Formats a typed [OutfitActionResult] into a [FormattedOutfitActionOutcome] with
     * `isError = !result.isSuccess`, falling back to [fallbackErrorMessage] when a failure
     * formats to a blank string.
     */
    fun formatOutfitActionOutcome(
        context: Context,
        result: OutfitActionResult,
        fallbackErrorMessage: String? = null,
        successMessage: (OutfitActionResult.Success) -> String,
    ): FormattedOutfitActionOutcome {
        val outcome = routeOutfitActionResult(
            result = result,
            fallbackErrorFeedback = fallbackErrorMessage?.takeIf { it.isNotBlank() }?.let(OutfitActionFeedback::Text),
            successFeedback = { ok -> OutfitActionFeedback.Text(successMessage(ok)) },
        )
        val message = resolveOutfitActionMessage(
            rawMessage = outcome.feedback.resolve(context),
            isError = outcome.isError,
            fallbackErrorMessage = fallbackErrorMessage,
        )
        return FormattedOutfitActionOutcome(
            message = message,
            isError = outcome.isError,
        )
    }

    /** Dispatches [outcome] to [onError] when [FormattedOutfitActionOutcome.isError] is true, or [onNotice] otherwise. */
    fun dispatchOutfitActionOutcome(
        outcome: FormattedOutfitActionOutcome,
        onNotice: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (outcome.isError) {
            onError(outcome.message)
        } else {
            onNotice(outcome.message)
        }
    }

    /**
     * Resolves user-facing failure details for a [BulkInventoryResult] into deduplicated [OutfitActionFeedback] items.
     *
     * Maps typed [BulkInventoryResult.outfitFailures] through [resolveOutfitActionResult] so localized resources are
     * used when available, and falls back to non-blank [BulkInventoryResult.errors] when no outfit failures are present.
     */
    fun resolveBulkFailureDetails(result: BulkInventoryResult): List<OutfitActionFeedback> {
        val outfitFailures = result.outfitFailures.filterNot { it.isSuccess }
        if (outfitFailures.isNotEmpty()) {
            return outfitFailures
                .map { failure ->
                    resolveOutfitActionResult(failure) { ok ->
                        OutfitActionFeedback.Text(ok.toUserMessage())
                    }
                }
                .distinct()
        }
        return result.errors
            .filter { it.isNotBlank() }
            .distinct()
            .map(OutfitActionFeedback::Text)
    }

    /**
     * Formats user-facing failure details for a [BulkInventoryResult] using localized string resources when typed
     * [BulkInventoryResult.outfitFailures] are present, falling back to [BulkInventoryResult.errors] otherwise.
     */
    fun formatBulkFailureDetails(
        context: Context,
        result: BulkInventoryResult,
    ): List<String> {
        val outfitFailures = result.outfitFailures.filterNot { it.isSuccess }
        if (outfitFailures.isNotEmpty()) {
            return outfitFailures
                .map { failure ->
                    formatOutfitActionResult(context, failure) { ok -> ok.toUserMessage() }
                }
                .filter { it.isNotBlank() }
                .distinct()
        }
        return result.errors
            .filter { it.isNotBlank() }
            .distinct()
    }

    /** Formats a typed [SaveOutfitResult] into a clear user-facing status message. */
    fun formatSaveOutfitResult(result: SaveOutfitResult): UiText = when (result) {
        is SaveOutfitResult.Success -> {
            val saved = UiText.PluralResource(
                R.plurals.social_inventory_saved_outfit,
                result.linkedItemCount,
                result.outfitName,
                result.linkedItemCount,
            )
            if (result.skippedBrokenLinkCount > 0) {
                UiText.StringResource(
                    R.string.social_inventory_saved_outfit_with_note,
                    saved,
                    UiText.PluralResource(
                        R.plurals.core_notice_broken_outfit_links_skipped,
                        result.skippedBrokenLinkCount,
                        result.skippedBrokenLinkCount,
                    ),
                )
            } else {
                saved
            }
        }

        is SaveOutfitResult.PartialFailure -> {
            val detail = result.reason?.takeIf { it.isNotBlank() }
            if (detail != null) {
                UiText.PluralResource(
                    R.plurals.social_inventory_saved_outfit_partial_detail,
                    result.linkedItemCount,
                    result.outfitName,
                    result.linkedItemCount,
                    result.failedItemCount,
                    detail,
                )
            } else {
                UiText.PluralResource(
                    R.plurals.social_inventory_saved_outfit_partial,
                    result.linkedItemCount,
                    result.outfitName,
                    result.linkedItemCount,
                    result.failedItemCount,
                )
            }
        }

        is SaveOutfitResult.Failed -> result.toUiText()

        SaveOutfitResult.NotConnected -> UiText.StringResource(R.string.social_inventory_save_outfit_not_connected)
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
     * - Requires an active simulator connection ([isConnected]).
     * - Requires the UTF-8 body byte count ([byteCount]) to stay within [maxBytes] (Second Life's 65,536-byte limit).
     * - New notecards require a non-blank title.
     * - Existing notecards require actual edits (`body != initialBody` or `attachmentsChanged`).
     * - Disabled while a save is already in progress.
     */
    fun canSaveNotecard(
        isCreate: Boolean,
        title: String,
        body: String,
        initialBody: String,
        saving: Boolean,
        attachmentsChanged: Boolean = false,
        byteCount: Int = 0,
        maxBytes: Int = NotecardParser.MAX_NOTECARD_BODY_BYTES,
        isConnected: Boolean = true,
    ): Boolean = !saving &&
        isConnected &&
        byteCount <= maxBytes &&
        if (isCreate) title.isNotBlank() else (body != initialBody || attachmentsChanged)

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

    /**
     * True when [item] (resolving `AT_LINK` targets when loaded) can be edited in place:
     * - link must resolve to a concrete non-link item
     * - neither [item] nor its resolved target may live in the read-only Library
     * - neither [item] nor its resolved target may live in Trash
     * - the resolved target must grant owner modify permission (`PERM_MODIFY`)
     */
    fun canEditInventoryItem(
        state: InventoryState,
        item: InventoryItem,
    ): Boolean {
        val resolved = state.resolveItem(item)
        return !resolved.isLink &&
            !state.isLibraryItem(item) &&
            !state.isLibraryItem(resolved) &&
            !state.isItemInTrash(item) &&
            !state.isItemInTrash(resolved) &&
            resolved.canOwnerModify
    }

    /** True when an attachable [item] (or its link target) is tracked as currently attached or linked in Current Outfit. */
    fun isItemAttached(
        item: InventoryItem,
        state: InventoryState,
        wornAttachmentIds: Set<UUID>,
    ): Boolean {
        if (!isAttachableObject(state, item)) return false
        val targetId = state.linkTargetId(item)
        if (item.id in wornAttachmentIds || targetId in wornAttachmentIds) return true
        val cofId = state.currentOutfitFolderId() ?: return false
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
    fun reconcileNavigationPath(
        state: InventoryState,
        path: List<UUID>,
        rootId: UUID? = state.rootId,
    ): List<UUID> {
        val effectiveRoot = rootId ?: return emptyList()
        if (path.isEmpty()) return emptyList()

        fun isValidChain(chain: List<UUID>): Boolean {
            var expectedParent = effectiveRoot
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

    /**
     * Allocates a single-sort-pass locale-collated [Comparator] for [InventoryFolder] names
     * (`Collator.SECONDARY`, tie-broken deterministically by folder UUID).
     */
    fun folderNameComparator(
        locale: Locale = Locale.getDefault(),
    ): Comparator<InventoryFolder> {
        val nameComparator = LocaleFormatters.stringComparator(locale = locale)
        return Comparator { a, b ->
            val cmp = nameComparator.compare(a.name, b.name)
            if (cmp != 0) cmp else a.id.compareTo(b.id)
        }
    }

    /**
     * Allocates a single-sort-pass locale-collated [Comparator] for [InventoryItem] names
     * (`Collator.SECONDARY`, tie-broken deterministically by item UUID).
     */
    fun itemNameComparator(
        locale: Locale = Locale.getDefault(),
        descending: Boolean = false,
    ): Comparator<InventoryItem> {
        val nameComparator = LocaleFormatters.stringComparator(locale = locale, descending = descending)
        return Comparator { a, b ->
            val cmp = nameComparator.compare(a.name, b.name)
            if (cmp != 0) {
                cmp
            } else if (descending) {
                b.id.compareTo(a.id)
            } else {
                a.id.compareTo(b.id)
            }
        }
    }

    private fun newestFirstItemComparator(
        locale: Locale = Locale.getDefault(),
    ): Comparator<InventoryItem> {
        val nameComparator = LocaleFormatters.stringComparator(locale = locale)
        return Comparator { a, b ->
            val byDate = b.creationDate.compareTo(a.creationDate)
            if (byDate != 0) {
                byDate
            } else {
                val byName = nameComparator.compare(a.name, b.name)
                if (byName != 0) byName else a.id.compareTo(b.id)
            }
        }
    }

    /** True when the UI is in direct-folder browse mode (ALL or LIBRARY tab, blank query, and no active filters). */
    fun isBrowseMode(
        query: String,
        filter: InventoryFilterState,
        selectedAssetTypes: Set<Int> = emptySet(),
    ): Boolean = (filter.tab == InventoryTab.ALL || filter.tab == InventoryTab.LIBRARY) &&
        query.isBlank() &&
        !filter.hasActiveItemFilter &&
        selectedAssetTypes.isEmpty()

    /**
     * Returns direct child folders of [folderId] sorted by locale collation without triggering a
     * full-tree `childrenByParent` index rebuild on [state].
     */
    fun directChildren(
        state: InventoryState,
        folderId: UUID,
        locale: Locale = Locale.getDefault(),
    ): List<InventoryFolder> {
        val result = ArrayList<InventoryFolder>()
        for (folder in state.folders.values) {
            if (folder.parentId == folderId) {
                result.add(folder)
            }
        }
        if (result.size > 1) {
            result.sortWith(folderNameComparator(locale = locale))
        }
        return result
    }

    /** Sorts [items] using per-pass locale collation (`Collator.SECONDARY`). */
    fun sortItemsByOrder(
        items: List<InventoryItem>,
        sortOrder: InventorySortOrder,
        locale: Locale = Locale.getDefault(),
    ): List<InventoryItem> = when (sortOrder) {
        InventorySortOrder.NAME_ASC -> items.sortedWith(itemNameComparator(locale = locale))
        InventorySortOrder.NEWEST_FIRST -> items.sortedWith(newestFirstItemComparator(locale = locale))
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
        knownNames: Map<UUID, String> = emptyMap(),
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        locale: Locale = Locale.getDefault(),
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
            knownNames = knownNames,
            locale = locale,
        )
    }

    /**
     * Counts known Library folders (the Library root and its descendants present in [InventoryState.folders])
     * whose contents have not yet been loaded. Returns `0` when the grid provides no Library tree.
     */
    fun unloadedLibraryFolderCount(state: InventoryState): Int {
        if (state.libraryRootId == null) return 0
        return state.folders.keys.count { state.isLibraryFolder(it) && it !in state.loaded }
    }

    /**
     * Projects loaded inventory items matching [assetType], deduplicated by [InventoryItem.id]
     * and sorted by locale collation without flattening [items].
     */
    fun projectItemsByAssetType(
        items: Map<UUID, List<InventoryItem>>,
        assetType: Int,
        locale: Locale = Locale.getDefault(),
    ): List<InventoryItem> {
        if (items.isEmpty()) return emptyList()
        val seen = HashSet<UUID>()
        val matches = ArrayList<InventoryItem>()
        for (folderItems in items.values) {
            for (item in folderItems) {
                if (item.assetType == assetType && seen.add(item.id)) {
                    val _ = matches.add(item)
                }
            }
        }
        if (matches.size > 1) {
            matches.sortWith(itemNameComparator(locale = locale))
        }
        return matches
    }

    /** Runs [projectItemsByAssetType] off the main thread on [dispatcher] (defaults to [Dispatchers.Default]). */
    suspend fun projectItemsByAssetTypeOffMainThread(
        items: Map<UUID, List<InventoryItem>>,
        assetType: Int,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        locale: Locale = Locale.getDefault(),
    ): List<InventoryItem> = withContext(dispatcher) {
        projectItemsByAssetType(items = items, assetType = assetType, locale = locale)
    }

    /**
     * Selects up to [limit] inventory items ordered first by [itemNameComparator]
     * using a bounded max-heap of size [limit], avoiding full-inventory flattening and sorting.
     */
    fun selectTopAttachableItems(
        items: Map<UUID, List<InventoryItem>>,
        limit: Int = 100,
        locale: Locale = Locale.getDefault(),
    ): List<InventoryItem> {
        if (limit <= 0 || items.isEmpty()) return emptyList()
        val itemComparator = itemNameComparator(locale = locale)
        val heap = PriorityQueue(limit, itemComparator.reversed())
        var heapSize = 0
        var worst: InventoryItem? = null
        for (folderItems in items.values) {
            val folderSize = folderItems.size
            for (i in 0 until folderSize) {
                val item = folderItems[i]
                if (heapSize < limit) {
                    val _ = heap.add(item)
                    heapSize++
                    if (heapSize == limit) {
                        worst = heap.peek()
                    }
                } else {
                    val currentWorst = worst ?: continue
                    if (itemComparator.compare(item, currentWorst) < 0) {
                        val _ = heap.poll()
                        val _ = heap.add(item)
                        worst = heap.peek()
                    }
                }
            }
        }
        if (heapSize == 0) return emptyList()
        val result = ArrayList<InventoryItem>(heapSize)
        val _ = result.addAll(heap)
        if (result.size > 1) {
            result.sortWith(itemComparator)
        }
        return result
    }

    /** Runs [selectTopAttachableItems] off the main thread on [dispatcher] (defaults to [Dispatchers.Default]). */
    suspend fun selectTopAttachableItemsOffMainThread(
        items: Map<UUID, List<InventoryItem>>,
        limit: Int = 100,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        locale: Locale = Locale.getDefault(),
    ): List<InventoryItem> = withContext(dispatcher) {
        selectTopAttachableItems(items = items, limit = limit, locale = locale)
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

    /**
     * Resolves the active folder target, safety guards, toolbar/outfit capabilities, and refresh
     * targets for [tab] without relying on the `ALL` tab navigation stack when another tab is active.
     */
    fun resolveTabFolderContext(
        state: InventoryState,
        tab: InventoryTab,
        allTabFolderId: UUID?,
        visible: InventoryVisibleEntries,
    ): InventoryTabFolderContext {
        val actionFolderId: UUID? = when (tab) {
            InventoryTab.ALL -> allTabFolderId
            InventoryTab.INBOX -> state.receivedItemsFolderId()
            InventoryTab.WORN -> state.currentOutfitFolderId()
            InventoryTab.RECENT -> null
            InventoryTab.LIBRARY -> allTabFolderId?.takeIf { state.libraryRootId != null && state.isLibraryFolder(it) }
        }
        val actionFolder = actionFolderId?.let { state.folders[it] }
        val isLibraryContext = tab == InventoryTab.LIBRARY || (actionFolderId != null && state.isLibraryFolder(actionFolderId))
        val trashId = state.trashFolderId()
        val lostAndFoundId = state.lostAndFoundFolderId()
        val isTrashRoot =
            !isLibraryContext &&
                actionFolderId != null &&
                (actionFolder?.typeDefault == 14 || (trashId != null && actionFolderId == trashId))
        val isLostAndFoundRoot =
            !isLibraryContext &&
                actionFolderId != null &&
                (actionFolder?.typeDefault == FOLDER_TYPE_LOST_AND_FOUND || (lostAndFoundId != null && actionFolderId == lostAndFoundId))
        val isInTrashSubtree =
            !isLibraryContext &&
                actionFolderId != null &&
                (isTrashRoot || (trashId != null && state.isInSubtree(actionFolderId, trashId)))
        val isInCurrentOutfitSubtree =
            !isLibraryContext &&
                actionFolderId != null &&
                state.isCurrentOutfitFolder(actionFolderId)
        val isDirectFolderView = actionFolderId != null && !visible.isGlobalSearch && !visible.isRecentView
        val canEmptyTrash = !isLibraryContext && isDirectFolderView && isTrashRoot
        val canEmptyLostAndFound = !isLibraryContext && isDirectFolderView && isLostAndFoundRoot
        val canCreateInFolder = !isLibraryContext && isDirectFolderView && !isInTrashSubtree && !isInCurrentOutfitSubtree
        val canWearFolderOutfit = isDirectFolderView && !isInTrashSubtree && !isInCurrentOutfitSubtree
        val firstUnloadedPersonalFolderId = state.folders.keys.firstOrNull { !state.isLibraryFolder(it) && it !in state.loaded }
        val firstUnloadedLibraryFolderId = state.folders.keys.firstOrNull { state.isLibraryFolder(it) && it !in state.loaded }
        val manualRefreshFolderId: UUID? = when (tab) {
            InventoryTab.ALL,
            InventoryTab.INBOX,
            InventoryTab.WORN,
            InventoryTab.LIBRARY,
            -> actionFolderId

            InventoryTab.RECENT -> firstUnloadedPersonalFolderId ?: state.rootId
        }
        val unloadedRefreshFolderId: UUID? = when {
            tab == InventoryTab.LIBRARY -> when {
                actionFolderId != null && actionFolderId !in state.loaded -> actionFolderId
                else -> firstUnloadedLibraryFolderId ?: actionFolderId ?: state.libraryRootId
            }

            tab != InventoryTab.RECENT && actionFolderId != null && actionFolderId !in state.loaded -> actionFolderId

            else -> firstUnloadedPersonalFolderId ?: actionFolderId ?: state.rootId
        }
        return InventoryTabFolderContext(
            actionFolderId = actionFolderId,
            actionFolder = actionFolder,
            isTrashRoot = isTrashRoot,
            isLostAndFoundRoot = isLostAndFoundRoot,
            isInTrashSubtree = isInTrashSubtree,
            isInCurrentOutfitSubtree = isInCurrentOutfitSubtree,
            canEmptyTrash = canEmptyTrash,
            canEmptyLostAndFound = canEmptyLostAndFound,
            canCreateInFolder = canCreateInFolder,
            canWearFolderOutfit = canWearFolderOutfit,
            manualRefreshFolderId = manualRefreshFolderId,
            unloadedRefreshFolderId = unloadedRefreshFolderId,
        )
    }

    /** Returns true when [item] matches [query], [filter.assetFilter], and [filter.permissionFilters]. */
    fun matchesFilters(
        state: InventoryState,
        item: InventoryItem,
        query: String,
        filter: InventoryFilterState,
        knownNames: Map<UUID, String> = emptyMap(),
    ): Boolean = matchesFilters(state, item, PreparedInventoryQuery.from(query), filter, emptySet(), knownNames)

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
        knownNames: Map<UUID, String> = emptyMap(),
    ): Boolean = matchesFilters(state, item, PreparedInventoryQuery.from(query), filter, selectedAssetTypes, knownNames)

    /**
     * Returns true when [item] matches [preparedQuery], [filter], and optional [selectedAssetTypes],
     * resolving `AT_LINK` targets at most once per item and reusing the pre-validated query.
     */
    fun matchesFilters(
        state: InventoryState,
        item: InventoryItem,
        preparedQuery: PreparedInventoryQuery,
        filter: InventoryFilterState,
        selectedAssetTypes: Set<Int> = emptySet(),
        knownNames: Map<UUID, String> = emptyMap(),
    ): Boolean {
        val resolved = state.resolveItem(item)
        if (preparedQuery.isNotEmpty && !state.matchesSearchQuery(item, preparedQuery, knownNames, resolved)) {
            return false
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
        return matchesPermissionFilters(resolved, filter.permissionFilters)
    }

    private fun matchesPermissionFilters(
        resolved: InventoryItem,
        permissionFilters: Set<InventoryPermissionFilter>,
    ): Boolean {
        for (perm in permissionFilters) {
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

    private fun combinedAssetTypes(
        assetFilter: InventoryAssetFilter,
        selectedAssetTypes: Set<Int>,
    ): Set<Int>? = when {
        assetFilter == InventoryAssetFilter.ALL && selectedAssetTypes.isEmpty() -> null
        assetFilter == InventoryAssetFilter.ALL -> selectedAssetTypes
        selectedAssetTypes.isEmpty() -> assetFilter.assetTypes
        else -> assetFilter.assetTypes intersect selectedAssetTypes
    }

    /**
     * Collects all loaded inventory items whose effective asset type (unwrapping `AT_LINK`) is
     * [ASSET_SETTINGS], filtered by optional [query] on name or description and sorted by name.
     */
    fun collectSettingsItems(
        state: InventoryState,
        query: String = "",
        excludeTrash: Boolean = true,
        locale: Locale = Locale.getDefault(),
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
            .sortedWith(itemNameComparator(locale = locale))
    }

    /** Runs [collectSettingsItems] off the main thread on [dispatcher] (defaults to [Dispatchers.Default]). */
    suspend fun collectSettingsItemsOffMainThread(
        state: InventoryState,
        query: String = "",
        excludeTrash: Boolean = true,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        locale: Locale = Locale.getDefault(),
    ): List<InventoryItem> = withContext(dispatcher) {
        collectSettingsItems(
            state = state,
            query = query,
            excludeTrash = excludeTrash,
            locale = locale,
        )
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
        knownNames: Map<UUID, String> = emptyMap(),
        locale: Locale = Locale.getDefault(),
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
                items = sortItemsByOrder(
                    state.recentItems(
                        minCreationDateSec = minCreationDateSec,
                        assetTypes = effectiveAssetTypes,
                        query = trimmed,
                        sortOrder = sortOrder,
                        knownNames = knownNames,
                    ),
                    sortOrder = sortOrder,
                    locale = locale,
                ),
                isRecentView = true,
                unloadedFolderCount = unloadedCount,
            )
        }
        return if (trimmed.isEmpty()) {
            InventoryVisibleEntries(
                isGlobalSearch = false,
                folders = if (effectiveAssetTypes.isEmpty()) directChildren(state, currentFolderId, locale) else emptyList(),
                items = sortItemsByOrder(
                    state.filterAndSortItems(
                        source = state.items[currentFolderId].orEmpty(),
                        assetTypes = effectiveAssetTypes,
                        sortOrder = sortOrder,
                    ),
                    sortOrder = sortOrder,
                    locale = locale,
                ),
                isRecentView = false,
                unloadedFolderCount = unloadedCount,
            )
        } else {
            InventoryVisibleEntries(
                isGlobalSearch = true,
                folders = if (effectiveAssetTypes.isEmpty()) {
                    state.searchFolders(trimmed, includeTrash = includeTrash)
                        .sortedWith(folderNameComparator(locale = locale))
                } else {
                    emptyList()
                },
                items = sortItemsByOrder(
                    state.searchItems(
                        query = trimmed,
                        assetTypes = effectiveAssetTypes.ifEmpty { null },
                        includeTrash = includeTrash,
                        sortOrder = sortOrder,
                        knownNames = knownNames,
                    ),
                    sortOrder = sortOrder,
                    locale = locale,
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
        knownNames: Map<UUID, String> = emptyMap(),
        locale: Locale = Locale.getDefault(),
    ): InventoryVisibleEntries = resolveVisibleEntriesInternal(
        state = state,
        currentFolderId = currentFolderId,
        query = query,
        filter = filter,
        wornWearables = wornWearables,
        wornAttachmentIds = wornAttachmentIds,
        selectedAssetTypes = selectedAssetTypes,
        minCreationDateSec = minCreationDateSec,
        sortOrder = sortOrder,
        knownNames = knownNames,
        onSort = null,
        locale = locale,
    )

    internal fun resolveVisibleEntriesInternal(
        state: InventoryState,
        currentFolderId: UUID,
        query: String,
        filter: InventoryFilterState,
        wornWearables: Map<WearableType, List<WornWearable>> = emptyMap(),
        wornAttachmentIds: Set<UUID> = emptySet(),
        selectedAssetTypes: Set<Int> = emptySet(),
        minCreationDateSec: Int = 0,
        sortOrder: InventorySortOrder? = null,
        knownNames: Map<UUID, String> = emptyMap(),
        onSort: ((Int) -> Unit)? = null,
        locale: Locale = Locale.getDefault(),
    ): InventoryVisibleEntries {
        val preparedQuery = PreparedInventoryQuery.from(query)
        val trimmed = preparedQuery.trimmed
        val unloadedCount = state.unloadedFolderCount
        val hasExtraTypeFilter = selectedAssetTypes.isNotEmpty()
        val hasAnyItemFilter = filter.hasActiveItemFilter || hasExtraTypeFilter

        fun List<InventoryItem>.sortedByOrder(defaultOrder: InventorySortOrder): List<InventoryItem> {
            onSort?.invoke(size)
            return sortItemsByOrder(this, sortOrder ?: defaultOrder, locale = locale)
        }

        return when (filter.tab) {
            InventoryTab.ALL -> {
                if (preparedQuery.isEmpty && !hasAnyItemFilter) {
                    InventoryVisibleEntries(
                        isGlobalSearch = false,
                        folders = directChildren(state, currentFolderId, locale),
                        items = state.items[currentFolderId].orEmpty().sortedByOrder(InventorySortOrder.NAME_ASC),
                        isRecentView = false,
                        unloadedFolderCount = unloadedCount,
                    )
                } else {
                    val matchedFolders =
                        if (preparedQuery.isNotEmpty && !hasAnyItemFilter) {
                            state.searchFolders(trimmed, includeTrash = filter.includeTrash)
                                .sortedWith(folderNameComparator(locale = locale))
                        } else {
                            emptyList()
                        }
                    val activeSortOrder = sortOrder ?: InventorySortOrder.NAME_ASC
                    val matchedItems =
                        if (preparedQuery.isNotEmpty) {
                            val effectiveTypes = combinedAssetTypes(filter.assetFilter, selectedAssetTypes)
                            if (effectiveTypes != null && effectiveTypes.isEmpty()) {
                                emptyList()
                            } else {
                                val searched = state.searchItems(
                                    preparedQuery = preparedQuery,
                                    assetTypes = effectiveTypes,
                                    includeTrash = filter.includeTrash,
                                    sortOrder = activeSortOrder,
                                    knownNames = knownNames,
                                )
                                val filteredSearched = if (filter.permissionFilters.isEmpty()) {
                                    searched
                                } else {
                                    searched.filter { item ->
                                        matchesPermissionFilters(state.resolveItem(item), filter.permissionFilters)
                                    }
                                }
                                sortItemsByOrder(filteredSearched, activeSortOrder, locale = locale)
                            }
                        } else {
                            state
                                .allLoadedItems(excludeTrash = !filter.includeTrash)
                                .filter { matchesFilters(state, it, preparedQuery, filter, selectedAssetTypes, knownNames) }
                                .sortedByOrder(InventorySortOrder.NAME_ASC)
                        }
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
                                matchesFilters(state, it, preparedQuery, filter, selectedAssetTypes, knownNames)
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
                        .filter { matchesFilters(state, it, preparedQuery, filter, selectedAssetTypes, knownNames) }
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
                            directChildren(state, inboxId, locale).filter { f ->
                                trimmed.isEmpty() || f.name.contains(trimmed, ignoreCase = true)
                            }
                        } else {
                            emptyList()
                        }
                    val inboxItems =
                        state.items[inboxId]
                            .orEmpty()
                            .filter { matchesFilters(state, it, preparedQuery, filter, selectedAssetTypes, knownNames) }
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

            InventoryTab.LIBRARY -> {
                if (state.libraryRootId == null) {
                    InventoryVisibleEntries(
                        isGlobalSearch = false,
                        folders = emptyList(),
                        items = emptyList(),
                        isRecentView = false,
                        unloadedFolderCount = 0,
                    )
                } else {
                    val libraryUnloadedCount = unloadedLibraryFolderCount(state)
                    if (preparedQuery.isEmpty && !hasAnyItemFilter) {
                        InventoryVisibleEntries(
                            isGlobalSearch = false,
                            folders = directChildren(state, currentFolderId, locale),
                            items = state.items[currentFolderId].orEmpty().sortedByOrder(InventorySortOrder.NAME_ASC),
                            isRecentView = false,
                            unloadedFolderCount = libraryUnloadedCount,
                        )
                    } else {
                        val matchedFolders =
                            if (preparedQuery.isNotEmpty && !hasAnyItemFilter) {
                                state.searchLibraryFolders(trimmed)
                                    .sortedWith(folderNameComparator(locale = locale))
                            } else {
                                emptyList()
                            }
                        val matchedItems =
                            state
                                .allLoadedLibraryItems()
                                .filter { matchesFilters(state, it, preparedQuery, filter, selectedAssetTypes, knownNames) }
                                .sortedByOrder(InventorySortOrder.NAME_ASC)
                        InventoryVisibleEntries(
                            isGlobalSearch = true,
                            folders = matchedFolders,
                            items = matchedItems,
                            isRecentView = false,
                            unloadedFolderCount = libraryUnloadedCount,
                        )
                    }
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
        ASSET_SOUND -> InventoryPrimaryTapDecision.OPEN_SOUND_PREVIEW
        ASSET_ANIMATION -> InventoryPrimaryTapDecision.OPEN_ANIMATION_PREVIEW
        else -> InventoryPrimaryTapDecision.OPEN_ACTION_SHEET
    }

    /** Formats an audio duration in milliseconds as `m:ss`, or `"—"` if unknown or non-positive. */
    fun formatAudioDuration(durationMs: Long): String {
        if (durationMs <= 0L) return "—"
        val totalSeconds = ((durationMs + 500L) / 1000L).coerceAtLeast(1L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return "$minutes:${seconds.toString().padStart(2, '0')}"
    }

    /**
     * Returns `true` when [folder] can be worn, added to, or removed from the avatar's outfit.
     *
     * Excludes the Trash root folder, any folder inside Trash, and Current Outfit (or any
     * descendant of Current Outfit), while allowing both personal folders and read-only Library
     * folders.
     */
    fun canWearFolder(
        state: InventoryState,
        folder: InventoryFolder,
    ): Boolean {
        val trashId = state.trashFolderId()
        val isTrashRoot = folder.typeDefault == FOLDER_TYPE_TRASH || (trashId != null && folder.id == trashId)
        val isCurrentOutfit = folder.typeDefault == 46 || state.isCurrentOutfitFolder(folder.id)
        return !isTrashRoot &&
            !state.isFolderInTrash(folder.id) &&
            !isCurrentOutfit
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
        rlvaAllowsRez: Boolean = true,
        rlvaAllowsShare: Boolean = true,
    ): InventoryActionCapabilities {
        val trashId = state.trashFolderId()
        val lostAndFoundId = state.lostAndFoundFolderId()
        return when (target) {
            is InventoryTarget.Folder -> {
                val folder = target.folder
                if (state.isLibraryFolder(folder.id)) {
                    return InventoryActionCapabilities(
                        isProtectedSystemFolder = true,
                        isTrashRootFolder = false,
                        isLostAndFoundRootFolder = false,
                        canCreateSubfolder = false,
                        canRename = false,
                        canMove = false,
                        canCopy = false,
                        canCreateLink = false,
                        canRestoreFromTrash = false,
                        canMoveToTrash = false,
                        canDeletePermanentlyWithConfirm = false,
                        canEmptyTrashWithConfirm = false,
                        canEmptyLostAndFoundWithConfirm = false,
                        canShare = false,
                        requiresNoCopyTransferConfirm = false,
                        canViewProperties = false,
                        canUseItemActions = false,
                    )
                }
                val protected = state.isProtectedFolder(folder.id)
                val isTrashRoot = folder.typeDefault == 14 || (trashId != null && folder.id == trashId)
                val isLostAndFoundRoot =
                    folder.typeDefault == FOLDER_TYPE_LOST_AND_FOUND || (lostAndFoundId != null && folder.id == lostAndFoundId)
                val inTrash = state.isFolderInTrash(folder.id)
                val inTrashSubtree = isTrashRoot || inTrash
                val inCurrentOutfit = state.isCurrentOutfitFolder(folder.id)
                var hasUnshareableDescendant = false
                var hasNoCopyDescendant = false
                var hasUnloadedDescendant = false
                if (!protected && !inTrash && !isTrashRoot && !inCurrentOutfit) {
                    val subtreeIds = state.subtreeFolderIds(folder.id)
                    for (fid in subtreeIds) {
                        if (fid !in state.loaded) {
                            hasUnloadedDescendant = true
                        }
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
                val canShareFolder =
                    rlvaAllowsShare && !protected && !inTrash && !isTrashRoot && !inCurrentOutfit && !hasUnshareableDescendant
                InventoryActionCapabilities(
                    isProtectedSystemFolder = protected,
                    isTrashRootFolder = isTrashRoot,
                    isLostAndFoundRootFolder = isLostAndFoundRoot,
                    canCreateSubfolder = !inTrashSubtree && !inCurrentOutfit,
                    canRename = !protected && !inCurrentOutfit,
                    canMove = !protected && !inCurrentOutfit,
                    canCopy = false,
                    canCreateLink = false,
                    canRestoreFromTrash = !protected && !inCurrentOutfit && inTrash,
                    canMoveToTrash = !protected && !inCurrentOutfit && trashId != null && !inTrash && !isTrashRoot,
                    canDeletePermanentlyWithConfirm = !protected && !inCurrentOutfit && (inTrash || trashId == null),
                    canEmptyTrashWithConfirm = isTrashRoot,
                    canEmptyLostAndFoundWithConfirm = isLostAndFoundRoot,
                    canShare = canShareFolder,
                    requiresNoCopyTransferConfirm = canShareFolder && hasNoCopyDescendant,
                    hasUnloadedShareSubtree = canShareFolder && hasUnloadedDescendant,
                    canViewProperties = false,
                    canUseItemActions = false,
                    canFindAllLinks = !isTrashRoot && !isLostAndFoundRoot && !inTrash && !inCurrentOutfit && folder.id != state.rootId,
                    canReplaceLinks = false,
                    canCleanupBrokenLinks = !isTrashRoot && !isLostAndFoundRoot && !inTrash && !inCurrentOutfit,
                )
            }

            is InventoryTarget.Item -> {
                val item = target.item
                val isFolderLink = item.assetType == ASSET_LINK_FOLDER
                val effType = state.effectiveAssetType(item)
                val isRezzableType = effType == ASSET_OBJECT || effType == ASSET_MESH
                if (state.isLibraryItem(item)) {
                    return InventoryActionCapabilities(
                        isProtectedSystemFolder = false,
                        isTrashRootFolder = false,
                        canCreateSubfolder = false,
                        canRename = false,
                        canMove = false,
                        canCopy = !item.isLink,
                        canCreateLink = false,
                        canRestoreFromTrash = false,
                        canMoveToTrash = false,
                        canDeletePermanentlyWithConfirm = false,
                        canEmptyTrashWithConfirm = false,
                        canShare = false,
                        requiresNoCopyTransferConfirm = false,
                        canViewProperties = true,
                        canUseItemActions = true,
                        canRez = isRezzableType && rlvaAllowsRez,
                        canFindOriginal = item.isLink,
                        canFindAllLinks = true,
                        canReplaceLinks = !isFolderLink,
                        canCleanupBrokenLinks = false,
                    )
                }
                val inTrash = state.isItemInTrash(item)
                val inTrashOrTargetInTrash = state.isItemOrTargetInTrash(item)
                val inCurrentOutfit = state.isItemInCurrentOutfit(item)
                val transferable = rlvaAllowsShare && !inCurrentOutfit && !inTrash && !item.isLink && item.canOwnerTransfer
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
                    canUseItemActions = !inTrashOrTargetInTrash,
                    canRez = !inTrashOrTargetInTrash && isRezzableType && rlvaAllowsRez,
                    canFindOriginal = item.isLink,
                    canFindAllLinks = true,
                    canReplaceLinks = !isFolderLink,
                    canCleanupBrokenLinks = false,
                )
            }
        }
    }

    private val ZERO_UUID = UUID(0L, 0L)

    /**
     * Resolves an `ASSET_LINK` (`assetType == 24`) or `ASSET_LINK_FOLDER` (`assetType == 25`) item
     * to its original target in [state], distinguishing resolved targets, targets not yet loaded
     * while background folder sync is incomplete, and broken/purged links.
     */
    fun resolveFindOriginal(
        state: InventoryState,
        item: InventoryItem,
        isCrawlComplete: Boolean = state.unloadedFolderCount == 0 && unloadedLibraryFolderCount(state) == 0,
    ): FindOriginalResolution = when (item.assetType) {
        ASSET_LINK_FOLDER -> {
            val targetFolderId = state.resolveLinkedFolderId(item)
            if (targetFolderId != null) {
                val folder = state.folders[targetFolderId]
                val parentId = folder?.parentId
                val navPath = if (parentId == null) emptyList() else state.navigationPathTo(parentId)
                FindOriginalResolution.Resolved(
                    targetId = targetFolderId,
                    isFolder = true,
                    isLibrary = state.isLibraryFolder(targetFolderId),
                    navigationPath = navPath,
                )
            } else {
                val missingFolderId = item.assetId
                if (missingFolderId != null && missingFolderId != ZERO_UUID && !isCrawlComplete) {
                    FindOriginalResolution.NotYetLoaded(targetId = missingFolderId, isFolder = true)
                } else {
                    FindOriginalResolution.Broken(targetId = missingFolderId, isFolder = true)
                }
            }
        }

        ASSET_LINK -> {
            val resolved = state.resolveItem(item)
            if (resolved.id != item.id && resolved.assetType == ASSET_LINK_FOLDER) {
                resolveFindOriginal(state, resolved, isCrawlComplete)
            } else if (resolved.id != item.id && !resolved.isLink) {
                val isLibrary = state.isLibraryItem(resolved) || state.isLibraryFolder(resolved.parentId)
                FindOriginalResolution.Resolved(
                    targetId = resolved.id,
                    isFolder = false,
                    isLibrary = isLibrary,
                    navigationPath = state.navigationPathTo(resolved.parentId),
                )
            } else {
                val missingTargetId = resolved.assetId
                val isInvalidOrCycle = missingTargetId == null ||
                    missingTargetId == ZERO_UUID ||
                    missingTargetId == resolved.id ||
                    state.findItem(missingTargetId) != null
                if (isInvalidOrCycle || isCrawlComplete) {
                    FindOriginalResolution.Broken(targetId = missingTargetId, isFolder = false)
                } else {
                    FindOriginalResolution.NotYetLoaded(targetId = missingTargetId, isFolder = false)
                }
            }
        }

        else -> {
            val targetId = state.linkTargetId(item)
            val isLibrary = state.isLibraryItem(item) || state.isLibraryFolder(item.parentId)
            FindOriginalResolution.Resolved(
                targetId = targetId,
                isFolder = false,
                isLibrary = isLibrary,
                navigationPath = state.navigationPathTo(item.parentId),
            )
        }
    }

    /**
     * Resolves an inventory item UUID (such as a worn wearable, worn attachment, or saved outfit
     * link from `OutfitsAndWornTab`) to its reveal target in [InventoryScreen].
     */
    fun resolveRevealTargetById(
        state: InventoryState,
        itemId: UUID,
        isCrawlComplete: Boolean = state.unloadedFolderCount == 0 && unloadedLibraryFolderCount(state) == 0,
    ): FindOriginalResolution {
        if (itemId == ZERO_UUID) {
            return FindOriginalResolution.Broken(targetId = itemId, isFolder = false)
        }
        val found = state.findItem(itemId)
        if (found != null) {
            return resolveFindOriginal(state, found, isCrawlComplete)
        }
        return if (isCrawlComplete) {
            FindOriginalResolution.Broken(targetId = itemId, isFolder = false)
        } else {
            FindOriginalResolution.NotYetLoaded(targetId = itemId, isFolder = false)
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
            state.isLibraryFolder(folder.id) ||
            state.isCurrentOutfitFolder(folder.id) ||
            folder.id == state.rootId ||
            folder.id == state.libraryRootId ||
            folder.id == trashId ||
            folder.typeDefault == FOLDER_TYPE_TRASH ||
            folder.typeDefault == FOLDER_TYPE_LOST_AND_FOUND
    }

    /**
     * Resolves [selectedIds] to concrete [InventoryTarget]s present in [state], preserving order.
     */
    fun pruneSelection(
        selectionState: InventorySelectionState,
        state: InventoryState,
    ): InventorySelectionState {
        if (selectionState.selectedIds.isEmpty()) return selectionState
        return selectionState.retainValid { id ->
            id in state.folders || state.findItem(id) != null
        }
    }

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
        rlvaAllowsShare: Boolean = true,
    ): InventoryBulkCapabilities {
        if (targets.isEmpty()) return InventoryBulkCapabilities()

        var canMove = true
        var canMoveToTrash = true
        var canRestoreFromTrash = true
        var canDeletePermanently = true
        var canWearOrAdd = true
        var canDetach = true
        var canShare = rlvaAllowsShare
        var requiresNoCopy = false
        var hasUnloadedShareSubtree = false
        var hasProtected = false

        for (target in targets) {
            val caps = capabilitiesFor(state, target, rlvaAllowsShare = rlvaAllowsShare)
            if (caps.isProtectedSystemFolder || caps.isTrashRootFolder) {
                hasProtected = true
            }
            if (target is InventoryTarget.Item && state.isLibraryItem(target.item)) {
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
            if (caps.hasUnloadedShareSubtree) hasUnloadedShareSubtree = true

            when (target) {
                is InventoryTarget.Folder -> {
                    canWearOrAdd = false
                    canDetach = false
                }

                is InventoryTarget.Item -> {
                    val item = target.item
                    if (state.isItemOrTargetInTrash(item) || !isWearableOrAttachable(state, item)) {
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
            hasUnloadedShareSubtree = canShare && hasUnloadedShareSubtree,
            hasProtectedSelection = hasProtected,
        )
    }

    /**
     * Returns a typed, `@StringRes`-backed explanation when [target] cannot be shared from [state],
     * or `null` when sharing is currently permitted.
     */
    fun shareValidationError(
        state: InventoryState,
        target: InventoryTarget,
        rlvaAllowsShare: Boolean = true,
    ): InventoryShareBlockedReason? {
        if (!rlvaAllowsShare) return InventoryShareBlockedReason.RLVA_RESTRICTED
        val trashId = state.trashFolderId()
        return when (target) {
            is InventoryTarget.Folder -> {
                val folder = target.folder
                val isTrashRoot = folder.typeDefault == FOLDER_TYPE_TRASH || (trashId != null && folder.id == trashId)
                when {
                    state.isLibraryFolder(folder.id) ->
                        InventoryShareBlockedReason.LIBRARY_FOLDER

                    state.isProtectedFolder(folder.id) || isProtectedForBulkDelete(state, folder) ->
                        InventoryShareBlockedReason.SYSTEM_FOLDER

                    isTrashRoot || state.isFolderInTrash(folder.id) ->
                        InventoryShareBlockedReason.TRASH_FOLDER

                    state.isCurrentOutfitFolder(folder.id) ->
                        InventoryShareBlockedReason.CURRENT_OUTFIT_FOLDER

                    else -> {
                        for (fid in state.subtreeFolderIds(folder.id)) {
                            for (item in state.items[fid].orEmpty()) {
                                if (item.isLink) {
                                    return InventoryShareBlockedReason.FOLDER_CONTAINS_LINKS
                                }
                                if (!item.canOwnerTransfer) {
                                    return InventoryShareBlockedReason.FOLDER_CONTAINS_NON_TRANSFERABLE
                                }
                            }
                        }
                        null
                    }
                }
            }

            is InventoryTarget.Item -> {
                val item = target.item
                when {
                    state.isLibraryItem(item) -> InventoryShareBlockedReason.LIBRARY_ITEM
                    state.isItemInCurrentOutfit(item) -> InventoryShareBlockedReason.CURRENT_OUTFIT_ITEM
                    state.isItemInTrash(item) -> InventoryShareBlockedReason.TRASH_ITEM
                    item.isLink -> InventoryShareBlockedReason.LINK_ITEM
                    !item.canOwnerTransfer -> InventoryShareBlockedReason.NON_TRANSFERABLE_ITEM
                    else -> null
                }
            }
        }
    }

    /**
     * Returns a user-facing explanation when [item] cannot be attached to a group notice from
     * [state], or `null` when attaching is permitted.
     *
     * Second Life group notices require both owner Copy and owner Transfer permissions and do not
     * support inventory links, Library items, Trash items, or Current Outfit items.
     */
    fun groupNoticeAttachmentValidationError(
        state: InventoryState,
        item: InventoryItem,
    ): String? = when {
        state.isLibraryItem(item) ->
            "Library items cannot be attached to group notices. Copy the item to your inventory first."

        state.isItemInCurrentOutfit(item) ->
            "Items in Current Outfit cannot be attached to group notices."

        state.isItemInTrash(item) ->
            "Move this item out of Trash before attaching it to a group notice."

        item.isLink ->
            "Inventory links cannot be attached to group notices."

        !item.canOwnerCopy || !item.canOwnerTransfer ->
            "Group notice attachments require Copy and Transfer permissions."

        else -> null
    }

    /**
     * Returns the first typed blocking reason when [targets] cannot be bulk-shared from
     * [state], or `null` when all selected targets are shareable.
     */
    fun bulkShareValidationError(
        state: InventoryState,
        targets: List<InventoryTarget>,
        rlvaAllowsShare: Boolean = true,
    ): InventoryShareBlockedReason? {
        if (!rlvaAllowsShare) return InventoryShareBlockedReason.RLVA_RESTRICTED
        for (target in targets) {
            val reason = shareValidationError(state, target, rlvaAllowsShare = rlvaAllowsShare)
            if (reason != null) return reason
        }
        return null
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
    ): UiText = when {
        failed == 0 && succeeded > 0 -> UiText.PluralResource(
            R.plurals.social_inventory_bulk_succeeded,
            succeeded,
            actionPastTense,
            succeeded,
        )

        succeeded > 0 && failed > 0 -> UiText.PluralResource(
            R.plurals.social_inventory_bulk_partial,
            succeeded,
            actionPastTense,
            succeeded,
            failed,
        )

        failed > 0 -> UiText.PluralResource(
            R.plurals.social_inventory_bulk_failed,
            failed,
            failed,
        )

        else -> UiText.StringResource(R.string.social_inventory_bulk_none_changed)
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

    /**
     * Compute live worn status and available inline/overflow actions for an individual item entry
     * inside an expanded saved outfit folder, resolving `AT_LINK` targets via [findWornWearable]
     * and [isItemAttached].
     */
    fun resolveSavedOutfitItemActions(
        state: InventoryState,
        item: InventoryItem,
        wornWearables: Map<WearableType, List<WornWearable>>,
        wornAttachmentIds: Set<UUID>,
    ): SavedOutfitItemActionState {
        val resolved = state.resolveItem(item)
        val isTargetInTrash = state.isItemOrTargetInTrash(item, resolved)
        val resolvedName = resolved.name.ifBlank { item.name }
        val typeLabel = resolveOutfitContentLabel(state, item)
        val wornWearable = findWornWearable(state, item, wornWearables)
        val wearableType = wornWearable?.wearableType ?: state.resolveWearableType(item)
        val effectiveType = state.effectiveAssetType(item)
        val isWearableItem = isWearable(state, item) || wornWearable != null
        val isAttachmentItem = !isWearableItem && isAttachableObject(state, item)
        val isWorn = when {
            isWearableItem -> wornWearable != null
            isAttachmentItem -> isItemAttached(item, state, wornAttachmentIds)
            else -> false
        }
        val isMandatoryBodyPart =
            wearableType?.isMandatoryBodyPart == true ||
                (isWearableItem && wearableType == null && effectiveType == ASSET_BODY_PART)
        val supportsLayering = when {
            isAttachmentItem -> true
            isWearableItem -> wearableType?.allowsMultipleLayers ?: (effectiveType != ASSET_BODY_PART)
            else -> false
        }
        val canTakeOffOrDetach = isWorn && !isMandatoryBodyPart && (isWearableItem || isAttachmentItem)
        val canAdd = !isTargetInTrash && (isWearableItem || isAttachmentItem) && supportsLayering
        val canWearReplace = !isTargetInTrash && (isWearableItem || isAttachmentItem) && (!isWorn || supportsLayering)
        val primaryAction = when {
            !isWearableItem && !isAttachmentItem -> SavedOutfitItemPrimaryAction.NONE
            isWorn && isAttachmentItem -> SavedOutfitItemPrimaryAction.DETACH
            isWorn -> SavedOutfitItemPrimaryAction.TAKE_OFF
            isTargetInTrash -> SavedOutfitItemPrimaryAction.NONE
            supportsLayering -> SavedOutfitItemPrimaryAction.ADD
            else -> SavedOutfitItemPrimaryAction.WEAR
        }
        val canEditWearable = isWearableItem && wornWearable != null
        return SavedOutfitItemActionState(
            resolvedName = resolvedName,
            typeLabel = typeLabel,
            isWorn = isWorn,
            isTargetInTrash = isTargetInTrash,
            isAttachment = isAttachmentItem,
            isWearable = isWearableItem,
            isMandatoryBodyPart = isMandatoryBodyPart,
            supportsLayering = supportsLayering,
            primaryAction = primaryAction,
            canAdd = canAdd,
            canWearReplace = canWearReplace,
            canTakeOffOrDetach = canTakeOffOrDetach,
            canRemoveFromOutfit = item.assetType == ASSET_LINK,
            canEditWearable = canEditWearable,
            wornWearable = wornWearable,
        )
    }
}

enum class SavedOutfitItemPrimaryAction {
    ADD,
    WEAR,
    TAKE_OFF,
    DETACH,
    NONE,
}

data class SavedOutfitItemActionState(
    val resolvedName: String,
    val typeLabel: String,
    val isWorn: Boolean,
    val isAttachment: Boolean,
    val isWearable: Boolean,
    val isMandatoryBodyPart: Boolean,
    val supportsLayering: Boolean,
    val primaryAction: SavedOutfitItemPrimaryAction,
    val canAdd: Boolean,
    val canWearReplace: Boolean,
    val canTakeOffOrDetach: Boolean,
    val canRemoveFromOutfit: Boolean,
    val isTargetInTrash: Boolean = false,
    val canEditWearable: Boolean = false,
    val wornWearable: WornWearable? = null,
) {
    val hasOverflowActions: Boolean
        get() = canAdd || canWearReplace || isWorn || canEditWearable || canRemoveFromOutfit
}
