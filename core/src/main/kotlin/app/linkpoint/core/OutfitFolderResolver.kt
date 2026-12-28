package app.linkpoint.core

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Messages
import kotlinx.coroutines.CancellationException
import java.util.UUID

/**
 * Classified, deduplicated items collected from an outfit folder and its bounded subtree.
 */
internal data class ResolvedOutfitFolderContents(
    val visitedFolderIds: Set<UUID>,
    val allItems: List<InventoryItem>,
    val rawItemCount: Int,
    val wearableItems: List<Pair<WearableType, InventoryItem>>,
    val attachmentItems: List<InventoryItem>,
    val gestureItems: List<InventoryItem>,
    val truncated: Boolean = false,
)

/**
 * Bounded breadth-first resolver for outfit folders.
 *
 * Traverses direct child folders ([InventoryState.children]) and folder links
 * ([InventoryState.resolveLinkedFolderId]), batch-fetches unloaded subfolders before inspecting
 * their items, prefetches discovered `AT_LINK` targets across the traversed subtree, and classifies
 * deduplicated items into wearables, attachments, and gestures.
 */
internal class OutfitFolderResolver(
    private val inventoryProvider: () -> InventoryState,
    private val fetchFoldersBatch: suspend (List<UUID>) -> Unit,
    private val ensureLinkTargetsLoaded: suspend (Collection<InventoryItem>) -> Unit,
    private val resolveWearableSlot: (InventoryItem, InventoryState) -> WearableType? = { item, state ->
        state.resolveWearableType(item)
    },
    private val maxDepth: Int = DEFAULT_MAX_DEPTH,
    private val maxFolders: Int = DEFAULT_MAX_FOLDERS,
) {
    suspend fun resolve(rootFolderId: UUID): ResolvedOutfitFolderContents {
        val initialState = inventoryProvider()
        if (isExcludedFolder(rootFolderId, initialState)) {
            return ResolvedOutfitFolderContents(
                visitedFolderIds = emptySet(),
                allItems = emptyList(),
                rawItemCount = 0,
                wearableItems = emptyList(),
                attachmentItems = emptyList(),
                gestureItems = emptyList(),
                truncated = false,
            )
        }

        val visitedFolders = LinkedHashSet<UUID>()
        val rawItems = ArrayList<InventoryItem>()
        var frontier: List<UUID> = listOf(rootFolderId)
        visitedFolders.add(rootFolderId)
        var depth = 0
        var truncated = false

        while (frontier.isNotEmpty()) {
            val stateBeforeFetch = inventoryProvider()
            val unloaded = frontier.filter { it !in stateBeforeFetch.loaded }
            if (unloaded.isNotEmpty()) {
                try {
                    fetchFoldersBatch(unloaded)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort batch fetch for subfolders; continue with whatever loaded.
                }
            }

            val state = inventoryProvider()
            val nextFrontier = ArrayList<UUID>()

            for (folderId in frontier) {
                val folderItems = state.items[folderId].orEmpty()
                rawItems.addAll(folderItems)

                val candidateChildIds = LinkedHashSet<UUID>()
                for (childFolder in state.children(folderId)) {
                    candidateChildIds.add(childFolder.id)
                }
                for (item in folderItems) {
                    if (item.assetType == ViewerSession.AT_LINK_FOLDER) {
                        val linkedFolderId = state.resolveLinkedFolderId(item)
                        if (linkedFolderId != null) {
                            candidateChildIds.add(linkedFolderId)
                        }
                    }
                }

                for (childId in candidateChildIds) {
                    if (isExcludedFolder(childId, state)) continue
                    if (childId in visitedFolders) continue
                    if (depth >= maxDepth || visitedFolders.size >= maxFolders) {
                        truncated = true
                        continue
                    }
                    visitedFolders.add(childId)
                    nextFrontier.add(childId)
                }
            }

            frontier = nextFrontier
            depth++
        }

        val discoveredLinks = rawItems.filter { it.assetType == ViewerSession.AT_LINK }
        if (discoveredLinks.isNotEmpty()) {
            try {
                ensureLinkTargetsLoaded(discoveredLinks)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort prefetch; unresolved links are guarded during classification/application.
            }
        }

        val finalState = inventoryProvider()
        val seenTargets = HashSet<UUID>()
        val dedupedItems = ArrayList<InventoryItem>()
        val wearableItems = ArrayList<Pair<WearableType, InventoryItem>>()
        val attachmentItems = ArrayList<InventoryItem>()
        val gestureItems = ArrayList<InventoryItem>()

        for (item in rawItems) {
            if (item.assetType == ViewerSession.AT_LINK_FOLDER) continue
            val targetKey = finalState.linkTargetId(item).takeUnless { it == Messages.NULL_UUID } ?: item.id
            if (!seenTargets.add(targetKey)) continue
            dedupedItems.add(item)

            val resolved = finalState.resolveItem(item)
            val slot = resolveWearableSlot(item, finalState)
            val effType = finalState.effectiveAssetTypeForResolved(resolved)
            when {
                slot != null -> wearableItems.add(slot to item)
                effType == 6 || effType == 49 -> attachmentItems.add(item)
                effType == ViewerSession.AT_GESTURE -> gestureItems.add(item)
            }
        }

        return ResolvedOutfitFolderContents(
            visitedFolderIds = visitedFolders,
            allItems = dedupedItems,
            rawItemCount = rawItems.size,
            wearableItems = wearableItems,
            attachmentItems = attachmentItems,
            gestureItems = gestureItems,
            truncated = truncated,
        )
    }

    private fun isExcludedFolder(folderId: UUID, state: InventoryState): Boolean {
        if (folderId == Messages.NULL_UUID) return true
        val cofId = state.currentOutfitFolderId()
        if (folderId == cofId || state.isCurrentOutfitFolder(folderId)) return true
        val trashId = state.trashFolderId()
        if (state.folders[folderId]?.typeDefault == 14) return true
        if (trashId != null && state.isInSubtree(folderId, trashId)) return true
        return false
    }

    companion object {
        const val DEFAULT_MAX_DEPTH = 8
        const val DEFAULT_MAX_FOLDERS = 64
    }
}
