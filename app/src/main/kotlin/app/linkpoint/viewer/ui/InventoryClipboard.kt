package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.R
import kotlinx.coroutines.CancellationException
import java.util.UUID

/**
 * Session-scoped inventory clipboard snapshot: the item a resident chose
 * with Copy, held only for the current login session (never persisted).
 * Mirrors the Apple shell's clipboard contract so both shells gate Paste
 * and Paste as Link identically.
 */
data class InventoryClipboardItem(
    val itemId: UUID,
    val assetType: Int,
    val invType: Int,
    val name: String,
    val description: String,
    val canOwnerCopy: Boolean,
    val assetId: UUID? = null,
    val gridCacheKey: String? = null,
    val agentId: UUID? = null,
) {
    val isLink: Boolean
        get() = assetType == InventoryActionLogic.ASSET_LINK ||
            assetType == InventoryActionLogic.ASSET_LINK_FOLDER

    /**
     * Duplication via a copy request is allowed only when the owner has
     * copy permission and the copied entry is not an inventory link.
     */
    val canPasteCopy: Boolean
        get() = canOwnerCopy && !isLink

    companion object {
        fun from(
            item: InventoryItem,
            gridCacheKey: String? = null,
            agentId: UUID? = null,
        ): InventoryClipboardItem = InventoryClipboardItem(
            itemId = item.id,
            assetType = item.assetType,
            invType = item.invType,
            name = item.name,
            description = item.description,
            canOwnerCopy = item.canOwnerCopy,
            assetId = item.assetId,
            gridCacheKey = gridCacheKey,
            agentId = agentId,
        )
    }
}

/** Payload for creating an `AT_LINK` entry from a clipboard item. */
data class InventoryPasteLinkPayload(
    val targetId: UUID,
    val assetType: Int,
    val invType: Int,
    val name: String,
    val description: String,
)

/** Result of executing a single or bulk Paste as Link batch into a destination folder. */
data class InventoryPasteLinkBatchResult(
    val succeededPayloads: List<InventoryPasteLinkPayload>,
    val failedPayloads: List<Pair<InventoryPasteLinkPayload, Exception>>,
) {
    val succeededCount: Int get() = succeededPayloads.size
    val failedCount: Int get() = failedPayloads.size
    val totalCount: Int get() = succeededCount + failedCount
    val hasFailures: Boolean get() = failedPayloads.isNotEmpty()
    val allFailed: Boolean get() = succeededPayloads.isEmpty() && failedPayloads.isNotEmpty()
}

/**
 * Outcome of executing a batch clipboard paste or paste-as-link operation.
 *
 * [succeeded] holds the entries/payloads that completed without throwing;
 * [failures] pairs each failed entry/payload with its exception;
 * [prunedClipboard] is the clipboard after removing any entries whose backing
 * item is missing or no longer copyable.
 */
data class InventoryClipboardBatchResult<T>(
    val succeeded: List<T>,
    val failures: List<Pair<T, Exception>>,
    val prunedClipboard: List<InventoryClipboardItem>,
)

/**
 * Pure gates for the session inventory clipboard. Host/UI wiring owns the
 * clipboard state itself (cleared on logout, and when the copied item or
 * an ancestor folder is deleted); this policy only decides what may be
 * copied and where it may be pasted.
 */
object InventoryClipboardPolicy {
    private val ZERO_UUID = UUID(0L, 0L)

    /**
     * Copy captures any item outside Trash and Current Outfit, links
     * included: a link cannot be paste-copied, but Paste as Link unwraps
     * it to the original item.
     */
    fun canCopyToClipboard(state: InventoryState, item: InventoryItem): Boolean = !state.isItemInTrash(item) && !state.isItemInCurrentOutfit(item)

    /**
     * A folder may receive a paste only when it exists and is outside
     * Trash (root included), Current Outfit, and the Library.
     */
    fun canReceivePaste(state: InventoryState, folderId: UUID): Boolean {
        val folder = state.folders[folderId] ?: return false
        val trashId = state.trashFolderId()
        val isTrashRoot = folder.typeDefault == 14 || (trashId != null && folderId == trashId)
        return !isTrashRoot &&
            !state.isFolderInTrash(folderId) &&
            !state.isCurrentOutfitFolder(folderId) &&
            !state.isLibraryFolder(folderId)
    }

    /**
     * True when [entry] was captured in the same grid cache and account scope as
     * [activeGridCacheKey] and [activeAgentId]. Cross-grid, cross-account, and
     * unscoped entries against an active session are rejected so stale UUIDs
     * can never be pasted on another grid or account.
     */
    fun matchesSessionScope(
        entry: InventoryClipboardItem,
        activeGridCacheKey: String? = null,
        activeAgentId: UUID? = null,
    ): Boolean = entry.gridCacheKey == activeGridCacheKey && entry.agentId == activeAgentId

    fun canPaste(
        state: InventoryState,
        folderId: UUID,
        clipboard: InventoryClipboardItem?,
        activeGridCacheKey: String? = null,
        activeAgentId: UUID? = null,
    ): Boolean = canReceivePaste(state, folderId) &&
        clipboard != null &&
        matchesSessionScope(clipboard, activeGridCacheKey, activeAgentId) &&
        canPasteCopyEntry(state, clipboard)

    private fun canPasteCopyEntry(
        state: InventoryState,
        entry: InventoryClipboardItem,
    ): Boolean {
        if (!entry.canPasteCopy) return false
        val item = state.findItem(entry.itemId) ?: return false
        return item.canOwnerCopy && !item.isLink && canCopyToClipboard(state, item)
    }

    fun canPasteAsLink(
        state: InventoryState,
        folderId: UUID,
        clipboard: InventoryClipboardItem?,
        activeGridCacheKey: String? = null,
        activeAgentId: UUID? = null,
    ): Boolean = canReceivePaste(state, folderId) &&
        resolvePasteLinkTarget(state, clipboard, activeGridCacheKey, activeAgentId) != null

    /**
     * Resolves the `AT_LINK` payload for pasting [clipboard] as an
     * inventory link. Unwraps any existing `AT_LINK` chain via
     * [InventoryState.linkTargetId] so links always point at the original
     * item UUID, rejects `AT_LINK_FOLDER`, cycles, and null UUIDs, rejects
     * non-link entries that no longer exist in [state], and rejects any
     * loaded item or resolved target that moved into Trash or Current Outfit.
     */
    fun resolvePasteLinkTarget(
        state: InventoryState,
        clipboard: InventoryClipboardItem?,
        activeGridCacheKey: String? = null,
        activeAgentId: UUID? = null,
    ): InventoryPasteLinkPayload? {
        if (clipboard == null) return null
        if (!matchesSessionScope(clipboard, activeGridCacheKey, activeAgentId)) return null
        if (clipboard.assetType == InventoryActionLogic.ASSET_LINK_FOLDER) return null

        val targetId: UUID
        val resolvedInvType: Int
        if (clipboard.assetType == InventoryActionLogic.ASSET_LINK) {
            val loadedItem = state.findItem(clipboard.itemId)
            if (loadedItem != null) {
                if (!canCopyToClipboard(state, loadedItem)) return null
                val unwrappedId = state.linkTargetId(loadedItem)
                if (unwrappedId == loadedItem.id || unwrappedId == ZERO_UUID) return null
                val resolvedItem = state.findItem(unwrappedId)
                if (resolvedItem != null) {
                    if (resolvedItem.isLink || !canCopyToClipboard(state, resolvedItem)) return null
                    resolvedInvType = resolvedItem.invType
                } else {
                    resolvedInvType = clipboard.invType
                }
                targetId = unwrappedId
            } else {
                val assetId = clipboard.assetId ?: return null
                if (assetId == clipboard.itemId || assetId == ZERO_UUID) return null
                val targetItem = state.findItem(assetId)
                if (targetItem != null) {
                    if (!canCopyToClipboard(state, targetItem)) return null
                    val unwrappedId = state.linkTargetId(targetItem)
                    if (unwrappedId == ZERO_UUID) return null
                    val resolvedItem = state.findItem(unwrappedId)
                    if (resolvedItem != null) {
                        if (resolvedItem.isLink || !canCopyToClipboard(state, resolvedItem)) return null
                        resolvedInvType = resolvedItem.invType
                    } else {
                        if (targetItem.isLink && unwrappedId == targetItem.id) return null
                        resolvedInvType = targetItem.invType
                    }
                    targetId = unwrappedId
                } else {
                    targetId = assetId
                    resolvedInvType = clipboard.invType
                }
            }
        } else {
            if (clipboard.itemId == ZERO_UUID) return null
            val loadedItem = state.findItem(clipboard.itemId) ?: return null
            if (loadedItem.isLink || !canCopyToClipboard(state, loadedItem)) return null
            targetId = clipboard.itemId
            resolvedInvType = loadedItem.invType
        }

        return InventoryPasteLinkPayload(
            targetId = targetId,
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = resolvedInvType,
            name = clipboard.name,
            description = clipboard.description,
        )
    }

    /**
     * True when deleting [deletedItemId] must clear the clipboard: the
     * copied entry itself is gone, so a later paste would target a
     * deleted item.
     */
    fun shouldClearOnItemDeleted(
        clipboard: InventoryClipboardItem?,
        deletedItemId: UUID,
    ): Boolean = clipboard != null && clipboard.itemId == deletedItemId

    /**
     * True when deleting [deletedFolderId] must clear the clipboard: the
     * copied item lives in that folder's subtree (checked against the
     * pre-delete [state]).
     */
    fun shouldClearOnFolderDeleted(
        state: InventoryState,
        clipboard: InventoryClipboardItem?,
        deletedFolderId: UUID,
    ): Boolean {
        if (clipboard == null) return false
        val item = state.findItem(clipboard.itemId) ?: return false
        return state.isInSubtree(item.parentId, deletedFolderId)
    }

    /**
     * Captures a multi-selection into clipboard entries, in selection
     * order: items in Trash or Current Outfit are skipped (the same gate
     * as [canCopyToClipboard]) and duplicate item ids collapse to their
     * first occurrence, so pasting never duplicates an entry the resident
     * selected twice through overlapping views. Folders are not clipboard
     * entries; callers pass only the selected items.
     */
    fun captureSelection(
        state: InventoryState,
        items: List<InventoryItem>,
        gridCacheKey: String? = null,
        agentId: UUID? = null,
    ): List<InventoryClipboardItem> = items
        .filter { canCopyToClipboard(state, it) }
        .distinctBy { it.id }
        .map { InventoryClipboardItem.from(it, gridCacheKey = gridCacheKey, agentId = agentId) }

    /** True when at least one clipboard entry may paste-copy into [folderId]. */
    fun canPasteAny(
        state: InventoryState,
        folderId: UUID,
        clipboard: List<InventoryClipboardItem>,
        activeGridCacheKey: String? = null,
        activeAgentId: UUID? = null,
    ): Boolean = pasteCopyEntries(
        state = state,
        folderId = folderId,
        clipboard = clipboard,
        activeGridCacheKey = activeGridCacheKey,
        activeAgentId = activeAgentId,
    ).isNotEmpty()

    /**
     * The entries a Paste into [folderId] would copy: owner-copyable
     * non-links matching the active grid and account scope that still exist
     * in [state] outside Trash and Current Outfit, in clipboard order. Empty
     * when the folder cannot receive a paste at all, so callers can iterate
     * the result directly.
     */
    fun pasteCopyEntries(
        state: InventoryState,
        folderId: UUID,
        clipboard: List<InventoryClipboardItem>,
        activeGridCacheKey: String? = null,
        activeAgentId: UUID? = null,
    ): List<InventoryClipboardItem> = if (!canReceivePaste(state, folderId)) {
        emptyList()
    } else {
        clipboard.filter {
            matchesSessionScope(it, activeGridCacheKey, activeAgentId) &&
                canPasteCopyEntry(state, it)
        }
    }

    /** True when at least one clipboard entry may paste as a link into [folderId]. */
    fun canPasteAsLinkAny(
        state: InventoryState,
        folderId: UUID,
        clipboard: List<InventoryClipboardItem>,
        activeGridCacheKey: String? = null,
        activeAgentId: UUID? = null,
    ): Boolean = pasteLinkPayloads(
        state = state,
        folderId = folderId,
        clipboard = clipboard,
        activeGridCacheKey = activeGridCacheKey,
        activeAgentId = activeAgentId,
    ).isNotEmpty()

    /**
     * The link payloads a Paste as Link into [folderId] would create, in
     * clipboard order. Entries that fail session-scope validation or cannot
     * resolve (folder links, degenerate targets) are skipped, and payloads
     * dedupe by target id: copying both an item and a link to it creates one
     * link, not two. Empty when the folder cannot receive a paste at all.
     */
    fun pasteLinkPayloads(
        state: InventoryState,
        folderId: UUID,
        clipboard: List<InventoryClipboardItem>,
        activeGridCacheKey: String? = null,
        activeAgentId: UUID? = null,
    ): List<InventoryPasteLinkPayload> = if (!canReceivePaste(state, folderId)) {
        emptyList()
    } else {
        clipboard
            .mapNotNull { resolvePasteLinkTarget(state, it, activeGridCacheKey, activeAgentId) }
            .distinctBy { it.targetId }
    }

    /**
     * Executes [createLink] for each payload in [payloads], isolating non-cancellation failures
     * per payload so one failed link never cancels the remaining entries in a bulk paste.
     */
    suspend fun executePasteLinkBatch(
        payloads: List<InventoryPasteLinkPayload>,
        createLink: suspend (InventoryPasteLinkPayload) -> UUID,
    ): InventoryPasteLinkBatchResult {
        val succeeded = mutableListOf<InventoryPasteLinkPayload>()
        val failed = mutableListOf<Pair<InventoryPasteLinkPayload, Exception>>()
        for (payload in payloads) {
            try {
                val _ = createLink(payload)
                succeeded += payload
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += payload to e
            }
        }
        return InventoryPasteLinkBatchResult(
            succeededPayloads = succeeded,
            failedPayloads = failed,
        )
    }

    /**
     * Formats the completion notice for a Paste as Link batch into [folderName], or returns `null`
     * when no payloads succeeded (callers should surface an error banner in that case).
     */
    fun formatPasteLinkNotice(
        result: InventoryPasteLinkBatchResult,
        folderName: String,
    ): UiText? {
        if (result.succeededCount == 0) return null
        val folderLabel: Any = if (folderName.isBlank()) {
            UiText.StringResource(R.string.inventory_picker_root_my_inventory)
        } else {
            folderName
        }
        return when {
            !result.hasFailures && result.succeededCount == 1 -> UiText.StringResource(
                R.string.inventory_clipboard_pasted_link,
                result.succeededPayloads.single().name,
                folderLabel,
            )

            !result.hasFailures -> UiText.PluralResource(
                R.plurals.inventory_clipboard_pasted_link_many,
                result.succeededCount,
                result.succeededCount,
                folderLabel,
            )

            else -> UiText.PluralResource(
                R.plurals.inventory_clipboard_pasted_link_partial,
                result.succeededCount,
                result.succeededCount,
                result.failedCount,
                folderLabel,
            )
        }
    }

    /**
     * Clipboard after [deletedItemIds] are deleted: only the deleted
     * entries drop out, the rest stay pasteable (unlike the single-item
     * clipboard, which cleared outright).
     */
    fun pruneOnItemsDeleted(
        clipboard: List<InventoryClipboardItem>,
        deletedItemIds: Collection<UUID>,
    ): List<InventoryClipboardItem> = clipboard.filterNot { it.itemId in deletedItemIds }

    /**
     * Clipboard after [deletedFolderId] is deleted: entries whose item
     * lived in that folder's subtree (checked against the pre-delete
     * [state]) drop out, the rest stay pasteable.
     */
    fun pruneOnFolderDeleted(
        state: InventoryState,
        clipboard: List<InventoryClipboardItem>,
        deletedFolderId: UUID,
    ): List<InventoryClipboardItem> = clipboard.filterNot { shouldClearOnFolderDeleted(state, it, deletedFolderId) }

    /**
     * Executes a batch clipboard paste or paste-as-link loop with per-item
     * error isolation: a failure on one item never aborts remaining items,
     * [CancellationException] is always rethrown, and any item that is
     * missing or no longer copyable in [inventoryState] (or reported as
     * not found) is pruned from [clipboard].
     */
    suspend fun <T> executeBatchPaste(
        items: List<T>,
        itemIdOf: (T) -> UUID,
        clipboard: () -> List<InventoryClipboardItem>,
        inventoryState: () -> InventoryState,
        action: suspend (T) -> Unit,
    ): InventoryClipboardBatchResult<T> {
        val succeeded = mutableListOf<T>()
        val failures = mutableListOf<Pair<T, Exception>>()
        val staleIds = mutableSetOf<UUID>()
        for (item in items) {
            try {
                action(item)
                succeeded.add(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures.add(item to e)
                val targetId = itemIdOf(item)
                val latestInv = inventoryState()
                val latestItem = latestInv.findItem(targetId)
                val isMissingOrIneligible = latestItem == null ||
                    !canCopyToClipboard(latestInv, latestItem) ||
                    (e is IllegalArgumentException && e.message?.contains("not found", ignoreCase = true) == true)
                if (isMissingOrIneligible) {
                    staleIds.add(targetId)
                }
            }
        }
        val currentClipboard = clipboard()
        val prunedClipboard = if (staleIds.isEmpty()) {
            currentClipboard
        } else {
            currentClipboard.filterNot { entry ->
                entry.itemId in staleIds || (entry.isLink && entry.assetId in staleIds)
            }
        }
        return InventoryClipboardBatchResult(
            succeeded = succeeded,
            failures = failures,
            prunedClipboard = prunedClipboard,
        )
    }
}
