package app.linkpoint.core

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Messages
import java.util.UUID

/** Reason why an `AT_LINK` inventory entry cannot be resolved or equipped. */
internal enum class BrokenLinkReason {
    INVALID_TARGET_ID,
    CYCLE,
    CONFIRMED_MISSING,
}

/**
 * Typed classification of an [InventoryItem] (direct item or `AT_LINK` chain) before wearing or
 * attaching it.
 */
internal sealed interface WearingLinkResolution {
    /** Item is directly usable or its `AT_LINK` chain resolved to a loaded, non-Trash target. */
    data class Resolved(
        val originalItem: InventoryItem,
        val targetItem: InventoryItem,
        val targetId: UUID,
    ) : WearingLinkResolution

    /** Valid `AT_LINK` whose target item is not loaded in memory yet and not confirmed missing. */
    data class NeedsFetch(
        val originalItem: InventoryItem,
        val unresolvedLink: InventoryItem,
        val targetId: UUID,
    ) : WearingLinkResolution

    /** Source item, an intermediate link, or the resolved target lies inside Trash. */
    data class InTrash(
        val item: InventoryItem,
        val isLinkTarget: Boolean,
    ) : WearingLinkResolution

    /** `AT_LINK` has a null/zero target UUID, forms a cycle, or points to a confirmed-missing ID. */
    data class Broken(
        val item: InventoryItem,
        val targetId: UUID?,
        val reason: BrokenLinkReason,
    ) : WearingLinkResolution
}

/**
 * Shared link resolver and validator used across single-attach, single-wear, bulk-wear, and
 * folder-wear flows.
 *
 * Mirrors [OutfitFolderResolver] as a pure, testable collaborator decoupled from [ViewerSession].
 */
internal class WearingLinkResolver(
    private val confirmedMissingItemIds: () -> Set<UUID> = { emptySet() },
) {
    /**
     * Classify [item] against [inv] and the current confirmed-missing item ID set.
     *
     * Follows `AT_LINK` chains while detecting cycles, rejects `null` / [Messages.NULL_UUID] /
     * confirmed-missing targets, checks Trash on the source item, intermediate links, and resolved
     * target, and signals [WearingLinkResolution.NeedsFetch] when a valid target is not yet loaded.
     */
    fun resolve(item: InventoryItem, inv: InventoryState): WearingLinkResolution {
        if (inv.isItemInTrash(item)) {
            return WearingLinkResolution.InTrash(item = item, isLinkTarget = false)
        }
        if (item.assetType != ViewerSession.AT_LINK) {
            return WearingLinkResolution.Resolved(
                originalItem = item,
                targetItem = item,
                targetId = item.id,
            )
        }

        val missingIds = confirmedMissingItemIds()
        var cur = item
        val visited = HashSet<UUID>()
        while (cur.assetType == ViewerSession.AT_LINK) {
            if (!visited.add(cur.id)) {
                return WearingLinkResolution.Broken(
                    item = item,
                    targetId = null,
                    reason = BrokenLinkReason.CYCLE,
                )
            }
            if (cur.id != item.id && inv.isItemInTrash(cur)) {
                return WearingLinkResolution.InTrash(item = cur, isLinkTarget = true)
            }
            val targetId = cur.assetId
            if (targetId == null || targetId == Messages.NULL_UUID) {
                return WearingLinkResolution.Broken(
                    item = item,
                    targetId = targetId,
                    reason = BrokenLinkReason.INVALID_TARGET_ID,
                )
            }
            if (targetId in visited) {
                return WearingLinkResolution.Broken(
                    item = item,
                    targetId = targetId,
                    reason = BrokenLinkReason.CYCLE,
                )
            }
            val next = inv.findItem(targetId)
            if (next == null) {
                if (targetId in missingIds) {
                    return WearingLinkResolution.Broken(
                        item = item,
                        targetId = targetId,
                        reason = BrokenLinkReason.CONFIRMED_MISSING,
                    )
                }
                return WearingLinkResolution.NeedsFetch(
                    originalItem = item,
                    unresolvedLink = cur,
                    targetId = targetId,
                )
            }
            cur = next
        }

        if (inv.isItemInTrash(cur)) {
            return WearingLinkResolution.InTrash(item = cur, isLinkTarget = true)
        }
        return WearingLinkResolution.Resolved(
            originalItem = item,
            targetItem = cur,
            targetId = cur.id,
        )
    }
}
