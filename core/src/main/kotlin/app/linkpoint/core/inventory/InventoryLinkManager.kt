package app.linkpoint.core.inventory

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableLayerOrderCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import java.util.UUID

/** Scope filter for the Broken Links view in Link Manager. */
enum class BrokenLinkScope {
    MY_OUTFITS,
    ALL_INVENTORY,
}

/** Classification of why an inventory link is considered broken. */
enum class BrokenLinkReason {
    NULL_OR_ZERO_TARGET,
    SELF_OR_CYCLE,
    TARGET_MISSING,
}

/** A reverse-link match pointing to a target item or folder UUID. */
data class LinkMatch(
    val linkItem: InventoryItem,
    val parentFolderId: UUID,
    val parentFolderName: String,
    val folderBreadcrumb: String,
    val isInCurrentOutfit: Boolean,
    val isInLibrary: Boolean,
    val isInMyOutfits: Boolean,
    val preservesWearableLayerOrder: Boolean,
) {
    /** True when this link can be safely replaced or deleted in bulk operations. */
    val isMutableInBulk: Boolean
        get() = !isInCurrentOutfit && !isInLibrary
}

/** A confirmed dangling `AT_LINK` or `AT_LINK_FOLDER` entry. */
data class BrokenLinkEntry(
    val linkItem: InventoryItem,
    val missingTargetId: UUID?,
    val isFolderLink: Boolean,
    val parentFolderId: UUID,
    val parentFolderName: String,
    val folderBreadcrumb: String,
    val isInCurrentOutfit: Boolean,
    val isInLibrary: Boolean,
    val isInMyOutfits: Boolean,
    val reason: BrokenLinkReason,
) {
    /** True when this broken link can be safely deleted in bulk operations. */
    val isDeletableInBulk: Boolean
        get() = !isInCurrentOutfit && !isInLibrary
}

/** Incremental progress snapshot emitted between folder batch chunks. */
data class LinkBulkProgress(
    val completedFolders: Int,
    val totalFolders: Int,
    val succeededCount: Int,
    val skippedCount: Int,
    val failedCount: Int,
    val currentFolderName: String? = null,
)

/** Structured failure kind for a bulk inventory link operation. */
enum class LinkBulkFailureKind {
    PARTIAL_CREATE,
    CREATE_FAILED,
    PARTIAL_DELETE,
    REMOVE_OLD_FAILED,
    DELETE_FAILED,
    UNEXPECTED_DELETE_FAILED,
    UNEXPECTED_REPLACE_FAILED,
}

/**
 * Pure-JVM typed failure entry for [LinkBulkOperationResult], formatted to localized Android
 * string resources in `:app` while preserving raw English [debugMessage] for telemetry/logs.
 */
data class LinkBulkOperationError(
    val kind: LinkBulkFailureKind,
    val folderId: UUID? = null,
    val folderName: String? = null,
    val detail: String? = null,
) {
    /** Raw English diagnostic message preserved for telemetry logs and bug reports. */
    val debugMessage: String
        get() {
            val target = folderName ?: folderId?.toString()
            return detail?.takeIf { it.isNotBlank() } ?: when (kind) {
                LinkBulkFailureKind.PARTIAL_CREATE -> "Partial link creation failure in ${target ?: "folder"}"
                LinkBulkFailureKind.CREATE_FAILED -> "Could not create replacement links in ${target ?: "folder"}"
                LinkBulkFailureKind.PARTIAL_DELETE -> "Partial link delete failure in ${target ?: "folder"}"
                LinkBulkFailureKind.REMOVE_OLD_FAILED -> "Could not remove old links in ${target ?: "folder"}"
                LinkBulkFailureKind.DELETE_FAILED -> "Could not delete links in ${target ?: "folder"}"
                LinkBulkFailureKind.UNEXPECTED_DELETE_FAILED -> "Link deletion failed"
                LinkBulkFailureKind.UNEXPECTED_REPLACE_FAILED -> "Link replacement failed"
            }
        }
}

/** Exact terminal outcome for a bulk link replace or delete operation. */
data class LinkBulkOperationResult(
    val succeededCount: Int,
    val skippedCount: Int,
    val failedCount: Int,
    val cancelled: Boolean,
    val affectedFolderIds: Set<UUID>,
    val errors: List<LinkBulkOperationError> = emptyList(),
)

/**
 * Pure, on-demand reverse-link scanner and broken-link classifier over loaded [InventoryState]
 * entries. Intentionally does not add a persistent reverse-link map to [InventoryState].
 */
object InventoryLinkScanner {
    const val ASSET_CLOTHING: Int = 5
    const val ASSET_BODY_PART: Int = 13
    const val ASSET_LINK: Int = 24
    const val ASSET_LINK_FOLDER: Int = 25
    const val INV_TYPE_WEARABLE: Int = 18
    const val FOLDER_TYPE_MY_OUTFITS: Int = 48

    private val ZERO_UUID: UUID = UUID(0L, 0L)

    /**
     * Scan all currently loaded folders in [state] and return every `AT_LINK` or `AT_LINK_FOLDER`
     * item pointing to [targetId] (directly via `assetId`, via resolved chain target, or by exact
     * broken-link `item.id` when [targetId] is a broken link with null/zero `assetId`).
     */
    fun findAllLinks(
        state: InventoryState,
        targetId: UUID,
    ): List<LinkMatch> {
        val myOutfitsId = state.personalSystemFolderId(FOLDER_TYPE_MY_OUTFITS)
        val matches = ArrayList<LinkMatch>()
        val seenLinkIds = HashSet<UUID>()
        val breadcrumbCache = HashMap<UUID, String>()

        for ((folderId, folderItems) in state.items) {
            for (item in folderItems) {
                if (!item.isLink) continue
                val pointsToTarget = when (item.assetType) {
                    ASSET_LINK_FOLDER -> item.assetId == targetId || item.id == targetId

                    ASSET_LINK -> {
                        item.assetId == targetId ||
                            state.linkTargetId(item) == targetId ||
                            ((item.assetId == null || item.assetId == ZERO_UUID) && item.id == targetId)
                    }

                    else -> false
                }
                if (!pointsToTarget) continue
                if (!seenLinkIds.add(item.id)) continue

                val parentId = item.parentId
                val parentFolderName = state.folders[parentId]?.name?.ifBlank { "Folder" }
                    ?: state.folders[folderId]?.name?.ifBlank { "Folder" }
                    ?: "Inventory"
                val breadcrumb = breadcrumbCache.getOrPut(parentId) { folderBreadcrumb(state, parentId) }
                val inCof = state.isItemInCurrentOutfit(item)
                val inLib = state.isLibraryItem(item) || state.isLibraryFolder(parentId)
                val inMyOutfits = myOutfitsId != null && state.isInSubtree(parentId, myOutfitsId)

                matches += LinkMatch(
                    linkItem = item,
                    parentFolderId = parentId,
                    parentFolderName = parentFolderName,
                    folderBreadcrumb = breadcrumb,
                    isInCurrentOutfit = inCof,
                    isInLibrary = inLib,
                    isInMyOutfits = inMyOutfits,
                    preservesWearableLayerOrder = hasStackableWearableLayerOrder(item),
                )
            }
        }

        matches.sortWith(
            compareBy<LinkMatch>(
                { it.isInCurrentOutfit || it.isInLibrary },
                { !it.isInMyOutfits },
                { it.folderBreadcrumb.lowercase() },
                { it.linkItem.name.lowercase() },
            ),
        )
        return matches
    }

    /**
     * Scan loaded personal folders in [state] and return confirmed broken `AT_LINK` and
     * `AT_LINK_FOLDER` entries matching [scope].
     *
     * Safety guardrail: when [isCrawlComplete] is `false`, an unresolved link is NEVER marked
     * broken unless its `assetId` is null, [ZERO_UUID], self-referencing, or part of a cycle.
     */
    fun findBrokenLinks(
        state: InventoryState,
        scope: BrokenLinkScope,
        isCrawlComplete: Boolean,
    ): List<BrokenLinkEntry> {
        val myOutfitsId = state.personalSystemFolderId(FOLDER_TYPE_MY_OUTFITS)
        val broken = ArrayList<BrokenLinkEntry>()
        val seenLinkIds = HashSet<UUID>()
        val breadcrumbCache = HashMap<UUID, String>()

        for ((folderId, folderItems) in state.items) {
            if (state.isLibraryFolder(folderId)) continue
            for (item in folderItems) {
                if (!item.isLink) continue
                val parentId = item.parentId
                if (state.isLibraryItem(item) || state.isLibraryFolder(parentId)) continue

                val inMyOutfits = myOutfitsId != null && state.isInSubtree(parentId, myOutfitsId)
                if (scope == BrokenLinkScope.MY_OUTFITS && !inMyOutfits) continue

                val reason = classifyBrokenLink(state, item, isCrawlComplete) ?: continue
                if (!seenLinkIds.add(item.id)) continue

                val parentFolderName = state.folders[parentId]?.name?.ifBlank { "Folder" }
                    ?: state.folders[folderId]?.name?.ifBlank { "Folder" }
                    ?: "Inventory"
                val breadcrumb = breadcrumbCache.getOrPut(parentId) { folderBreadcrumb(state, parentId) }
                val inCof = state.isItemInCurrentOutfit(item)

                broken += BrokenLinkEntry(
                    linkItem = item,
                    missingTargetId = item.assetId,
                    isFolderLink = item.assetType == ASSET_LINK_FOLDER,
                    parentFolderId = parentId,
                    parentFolderName = parentFolderName,
                    folderBreadcrumb = breadcrumb,
                    isInCurrentOutfit = inCof,
                    isInLibrary = false,
                    isInMyOutfits = inMyOutfits,
                    reason = reason,
                )
            }
        }

        broken.sortWith(
            compareBy<BrokenLinkEntry>(
                { it.isInCurrentOutfit },
                { !it.isInMyOutfits },
                { it.folderBreadcrumb.lowercase() },
                { it.linkItem.name.lowercase() },
            ),
        )
        return broken
    }

    /**
     * Build the [AisLinkRequest] for replacing [existingLink] with a link to [replacementTarget],
     * preserving `@<type_code><layer_index>` descriptions on stackable wearable links.
     */
    fun buildReplacementLinkRequest(
        existingLink: InventoryItem,
        replacementTarget: InventoryItem,
    ): AisLinkRequest {
        require(existingLink.assetType == ASSET_LINK) {
            "Cannot build an item link replacement for non-item link assetType=${existingLink.assetType}."
        }
        require(!replacementTarget.isLink) {
            "Replacement target cannot be another link."
        }
        val resolvedInvType = if (
            replacementTarget.assetType == ASSET_CLOTHING ||
            replacementTarget.assetType == ASSET_BODY_PART
        ) {
            INV_TYPE_WEARABLE
        } else {
            replacementTarget.invType
        }
        val preservedDescription = resolveReplacementDescription(existingLink, replacementTarget)
        return AisLinkRequest(
            targetId = replacementTarget.id.toString(),
            assetType = ASSET_LINK,
            invType = resolvedInvType,
            name = replacementTarget.name,
            description = preservedDescription,
        )
    }

    /** True when [link] carries a valid stackable `@<type_code><layer_index>` layer-order token. */
    fun hasStackableWearableLayerOrder(link: InventoryItem): Boolean {
        val parsed = WearableLayerOrderCodec.parse(link.description) ?: return false
        return parsed.wearableType.allowsMultipleLayers
    }

    /**
     * Resolve the description to store on the replacement link: preserves a valid stackable
     * `@<type_code><layer_index>` ordering token from [existingLink], otherwise falls back to
     * [replacementTarget]'s description.
     */
    fun resolveReplacementDescription(
        existingLink: InventoryItem,
        replacementTarget: InventoryItem,
    ): String {
        val parsed = WearableLayerOrderCodec.parse(existingLink.description)
        if (parsed != null && parsed.wearableType.allowsMultipleLayers) {
            return existingLink.description.trim()
        }
        return replacementTarget.description
    }

    /** Build a human-readable breadcrumb path (`Folder / Subfolder`) for [folderId]. */
    fun folderBreadcrumb(state: InventoryState, folderId: UUID): String {
        val parts = ArrayList<String>()
        val visited = HashSet<UUID>()
        var cur: UUID? = folderId
        while (cur != null && visited.add(cur)) {
            val folder = state.folders[cur] ?: break
            if (cur == state.rootId && parts.isNotEmpty()) break
            val name = folder.name.ifBlank { "Inventory" }
            parts.add(name)
            cur = folder.parentId
        }
        if (parts.isEmpty()) return "Inventory"
        parts.reverse()
        return parts.joinToString(" / ")
    }

    private fun classifyBrokenLink(
        state: InventoryState,
        item: InventoryItem,
        isCrawlComplete: Boolean,
    ): BrokenLinkReason? = when (item.assetType) {
        ASSET_LINK_FOLDER -> {
            val targetFolderId = item.assetId
            when {
                targetFolderId == null || targetFolderId == ZERO_UUID -> BrokenLinkReason.NULL_OR_ZERO_TARGET
                targetFolderId in state.folders -> null
                isCrawlComplete -> BrokenLinkReason.TARGET_MISSING
                else -> null
            }
        }

        ASSET_LINK -> {
            val initialTarget = item.assetId
            if (initialTarget == null || initialTarget == ZERO_UUID) {
                return BrokenLinkReason.NULL_OR_ZERO_TARGET
            }
            if (initialTarget == item.id) {
                return BrokenLinkReason.SELF_OR_CYCLE
            }

            var cur: InventoryItem = item
            val visited = HashSet<UUID>()
            while (cur.assetType == ASSET_LINK) {
                if (!visited.add(cur.id)) {
                    return BrokenLinkReason.SELF_OR_CYCLE
                }
                val nextTargetId = cur.assetId
                if (nextTargetId == null || nextTargetId == ZERO_UUID) {
                    return BrokenLinkReason.NULL_OR_ZERO_TARGET
                }
                if (nextTargetId in visited) {
                    return BrokenLinkReason.SELF_OR_CYCLE
                }
                val next = state.findItem(nextTargetId)
                if (next == null) {
                    return if (isCrawlComplete) BrokenLinkReason.TARGET_MISSING else null
                }
                cur = next
            }

            if (cur.assetType == ASSET_LINK_FOLDER) {
                classifyBrokenLink(state, cur, isCrawlComplete)
            } else {
                null
            }
        }

        else -> null
    }
}

/**
 * Core coordinator for safe, batched, cancellable bulk link replacement and deletion backed by
 * [InventoryRepository.createLinksWithVersions] and [InventoryRepository.deleteItemsWithVersions].
 *
 * Safety rules (matching Firestorm `LLFloaterLinkReplace`):
 * 1. Always skips links inside Current Outfit Folder (`state.isItemInCurrentOutfit`) and Library.
 * 2. Creates replacement links in a folder BEFORE deleting the old links in that folder so a
 *    network failure never leaves an outfit empty.
 * 3. Checks coroutine cancellation between folder batch chunks and reports exact succeeded,
 *    skipped, and failed counts.
 */
class InventoryLinkManagerCoordinator(
    private val repository: InventoryRepository,
    private val onApplyCategoryVersions: (Map<String, Int>) -> Unit = {},
) {
    private enum class FolderStepOutcome {
        COMPLETED,
        COMPLETED_WITHOUT_TRAILING_PROGRESS,
        CANCELLED,
    }

    private class BulkOperationAccumulator {
        var succeededCount: Int = 0
        var failedCount: Int = 0
        val affectedFolderIds: LinkedHashSet<UUID> = LinkedHashSet()
        val errors: ArrayList<LinkBulkOperationError> = ArrayList()
    }

    /**
     * Replace [links] across their parent folders with new links pointing to [replacementTarget].
     * Only `AT_LINK` (`ASSET_LINK`) item links are replaced; `AT_LINK_FOLDER` and other non-item
     * links are skipped and counted in [LinkBulkOperationResult.skippedCount].
     */
    suspend fun replaceLinks(
        state: InventoryState,
        links: List<InventoryItem>,
        replacementTarget: InventoryItem,
        onProgress: (LinkBulkProgress) -> Unit = {},
    ): LinkBulkOperationResult = runBulkByFolder(
        state = state,
        links = links,
        onProgress = onProgress,
        shouldSkip = ::shouldSkipInReplace,
    ) { folderId, folderName, folderLinks ->
        val requests = folderLinks.map { existingLink ->
            InventoryLinkScanner.buildReplacementLinkRequest(existingLink, replacementTarget)
        }

        // Step 1: Create replacement links BEFORE deleting old links in this folder.
        val createdMask = BooleanArray(folderLinks.size)
        try {
            val createResult = repository.createLinksWithVersions(folderId.toString(), requests)
            if (createResult.updatedCategoryVersions.isNotEmpty()) {
                onApplyCategoryVersions(createResult.updatedCategoryVersions)
            }
            for (i in folderLinks.indices) {
                val createdId = createResult.value.getOrNull(i)
                // Over AIS, a non-blank ID confirms creation; over UDP fallback, a non-throwing
                // chunk succeeded even if the server didn't echo the ID synchronously.
                createdMask[i] = !createdId.isNullOrBlank() || !createResult.usedAis
            }
        } catch (_: CancellationException) {
            return@runBulkByFolder FolderStepOutcome.CANCELLED
        } catch (e: PartialBatchCreateLinksException) {
            val partial = e.partialResult
            if (partial.updatedCategoryVersions.isNotEmpty()) {
                onApplyCategoryVersions(partial.updatedCategoryVersions)
            }
            val limit = minOf(folderLinks.size, partial.value.size)
            for (i in 0 until limit) {
                val createdId = partial.value[i]
                createdMask[i] = !createdId.isNullOrBlank() || !partial.usedAis
            }
            errors += LinkBulkOperationError(
                kind = LinkBulkFailureKind.PARTIAL_CREATE,
                folderId = folderId,
                folderName = folderName,
                detail = e.firstError.message?.takeIf { it.isNotBlank() },
            )
        } catch (e: Exception) {
            failedCount += folderLinks.size
            errors += LinkBulkOperationError(
                kind = LinkBulkFailureKind.CREATE_FAILED,
                folderId = folderId,
                folderName = folderName,
                detail = e.message?.takeIf { it.isNotBlank() },
            )
            return@runBulkByFolder FolderStepOutcome.COMPLETED_WITHOUT_TRAILING_PROGRESS
        }

        val oldLinksToDelete = ArrayList<InventoryItem>(folderLinks.size)
        for (i in folderLinks.indices) {
            if (createdMask[i]) {
                oldLinksToDelete += folderLinks[i]
            } else {
                failedCount++
            }
        }

        if (oldLinksToDelete.isEmpty()) {
            return@runBulkByFolder FolderStepOutcome.COMPLETED
        }

        val _ = affectedFolderIds.add(folderId)
        // Step 2: Delete only old links whose replacement link was created.
        deleteFolderBatch(
            folderId = folderId,
            folderName = folderName,
            linksToDelete = oldLinksToDelete,
            failureKind = LinkBulkFailureKind.REMOVE_OLD_FAILED,
            markFolderAffectedOnDelete = false,
        )
    }

    /**
     * Delete [links] in batches grouped by parent folder, skipping Current Outfit Folder and Library.
     */
    suspend fun deleteLinks(
        state: InventoryState,
        links: List<InventoryItem>,
        onProgress: (LinkBulkProgress) -> Unit = {},
    ): LinkBulkOperationResult = runBulkByFolder(
        state = state,
        links = links,
        onProgress = onProgress,
    ) { folderId, folderName, folderLinks ->
        deleteFolderBatch(
            folderId = folderId,
            folderName = folderName,
            linksToDelete = folderLinks,
            failureKind = LinkBulkFailureKind.DELETE_FAILED,
            markFolderAffectedOnDelete = true,
        )
    }

    private suspend fun runBulkByFolder(
        state: InventoryState,
        links: List<InventoryItem>,
        onProgress: (LinkBulkProgress) -> Unit,
        shouldSkip: (InventoryState, InventoryItem) -> Boolean = ::shouldSkipInBulk,
        processFolder: suspend BulkOperationAccumulator.(
            folderId: UUID,
            folderName: String?,
            folderLinks: List<InventoryItem>,
        ) -> FolderStepOutcome,
    ): LinkBulkOperationResult {
        var skippedCount = 0
        val mutableLinks = ArrayList<InventoryItem>(links.size)
        val seenIds = HashSet<UUID>()
        for (link in links) {
            if (!seenIds.add(link.id)) continue
            if (shouldSkip(state, link)) {
                skippedCount++
            } else {
                mutableLinks += link
            }
        }

        if (mutableLinks.isEmpty()) {
            return LinkBulkOperationResult(
                succeededCount = 0,
                skippedCount = skippedCount,
                failedCount = 0,
                cancelled = false,
                affectedFolderIds = emptySet(),
            )
        }

        val byFolder = mutableLinks.groupBy { it.parentId }
        val totalFolders = byFolder.size
        var completedFolders = 0
        var cancelled = false
        val accumulator = BulkOperationAccumulator()

        for ((folderId, folderLinks) in byFolder) {
            if (!currentCoroutineContext().isActive) {
                cancelled = true
                break
            }
            val folderName = state.folders[folderId]?.name?.ifBlank { null }
            onProgress(
                LinkBulkProgress(
                    completedFolders = completedFolders,
                    totalFolders = totalFolders,
                    succeededCount = accumulator.succeededCount,
                    skippedCount = skippedCount,
                    failedCount = accumulator.failedCount,
                    currentFolderName = folderName,
                ),
            )

            when (accumulator.processFolder(folderId, folderName, folderLinks)) {
                FolderStepOutcome.CANCELLED -> {
                    cancelled = true
                    break
                }

                FolderStepOutcome.COMPLETED_WITHOUT_TRAILING_PROGRESS -> {
                    completedFolders++
                }

                FolderStepOutcome.COMPLETED -> {
                    completedFolders++
                    onProgress(
                        LinkBulkProgress(
                            completedFolders = completedFolders,
                            totalFolders = totalFolders,
                            succeededCount = accumulator.succeededCount,
                            skippedCount = skippedCount,
                            failedCount = accumulator.failedCount,
                            currentFolderName = folderName,
                        ),
                    )
                }
            }
        }

        return LinkBulkOperationResult(
            succeededCount = accumulator.succeededCount,
            skippedCount = skippedCount,
            failedCount = accumulator.failedCount,
            cancelled = cancelled,
            affectedFolderIds = accumulator.affectedFolderIds,
            errors = accumulator.errors,
        )
    }

    private suspend fun BulkOperationAccumulator.deleteFolderBatch(
        folderId: UUID,
        folderName: String?,
        linksToDelete: List<InventoryItem>,
        failureKind: LinkBulkFailureKind,
        markFolderAffectedOnDelete: Boolean,
    ): FolderStepOutcome {
        val deleteIds = linksToDelete.map { it.id.toString() }
        try {
            val deleteResult = repository.deleteItemsWithVersions(
                itemIds = deleteIds,
                parentFolderId = folderId.toString(),
            )
            if (deleteResult.updatedCategoryVersions.isNotEmpty()) {
                onApplyCategoryVersions(deleteResult.updatedCategoryVersions)
            }
            var anyDeleted = false
            for (i in linksToDelete.indices) {
                if (deleteResult.value.getOrNull(i) == true) {
                    succeededCount++
                    anyDeleted = true
                } else {
                    failedCount++
                }
            }
            if (markFolderAffectedOnDelete && anyDeleted) {
                val _ = affectedFolderIds.add(folderId)
            }
        } catch (_: CancellationException) {
            return FolderStepOutcome.CANCELLED
        } catch (e: PartialBatchDeleteException) {
            val partial = e.partialResult
            if (partial.updatedCategoryVersions.isNotEmpty()) {
                onApplyCategoryVersions(partial.updatedCategoryVersions)
            }
            var anyDeleted = false
            for (i in linksToDelete.indices) {
                if (partial.value.getOrNull(i) == true) {
                    succeededCount++
                    anyDeleted = true
                } else {
                    failedCount++
                }
            }
            if (markFolderAffectedOnDelete && anyDeleted) {
                val _ = affectedFolderIds.add(folderId)
            }
            errors += LinkBulkOperationError(
                kind = LinkBulkFailureKind.PARTIAL_DELETE,
                folderId = folderId,
                folderName = folderName,
                detail = e.firstError.message?.takeIf { it.isNotBlank() },
            )
        } catch (e: Exception) {
            failedCount += linksToDelete.size
            errors += LinkBulkOperationError(
                kind = failureKind,
                folderId = folderId,
                folderName = folderName,
                detail = e.message?.takeIf { it.isNotBlank() },
            )
        }
        return FolderStepOutcome.COMPLETED
    }

    private fun shouldSkipInReplace(state: InventoryState, link: InventoryItem): Boolean = link.assetType != InventoryLinkScanner.ASSET_LINK || shouldSkipInBulk(state, link)

    private fun shouldSkipInBulk(state: InventoryState, link: InventoryItem): Boolean = state.isItemInCurrentOutfit(link) ||
        state.isLibraryItem(link) ||
        state.isLibraryFolder(link.parentId)
}
