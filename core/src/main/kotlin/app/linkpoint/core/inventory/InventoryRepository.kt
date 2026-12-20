package app.linkpoint.core.inventory

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryItemPropertiesUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.io.IOException
import java.util.EnumSet
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Thrown by [InventoryRepository.deleteItemsWithVersions] / [InventoryRepository.deleteItems] when
 * one or more items in a batch succeeded (or returned updated category versions) before another
 * item failed with a non-fallback error.
 */
class PartialBatchDeleteException(
    val partialResult: AisMutationResult<List<Boolean>>,
    val firstError: Throwable,
    val failedIndices: Set<Int> = emptySet(),
) : Exception(firstError.message ?: "Partial batch delete failure", firstError)

/**
 * Thrown by [InventoryRepository.createLinksWithVersions] / [InventoryRepository.createLinks] when
 * earlier chunks created links (or returned updated category versions) before a later chunk failed
 * with a non-fallback error.
 */
class PartialBatchCreateLinksException(
    val partialResult: AisMutationResult<List<String?>>,
    val firstError: Throwable,
    val failedIndices: Set<Int> = emptySet(),
) : Exception(firstError.message ?: "Partial batch link creation failure", firstError)

class InventoryRepository(
    private val aisClient: AisOperations?,
    private val udpDataSource: UdpInventoryDataSource,
    private val onUdpFolderMutated: ((folderId: String) -> Unit)? = null,
    private val failureThreshold: Int = DEFAULT_FAILURE_THRESHOLD,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    init {
        require(failureThreshold >= 1) { "failureThreshold must be >= 1, got $failureThreshold" }
        require(cooldownMs >= 0L) { "cooldownMs must be >= 0, got $cooldownMs" }
    }

    internal enum class AisOperation {
        MOVE_CATEGORY,
        CREATE_FOLDER,
        RENAME_FOLDER,
        UPDATE_CATEGORY_THUMBNAIL,
        DELETE_FOLDER,
        PURGE_FOLDER,
        MOVE_ITEM,
        RENAME_ITEM,
        UPDATE_ITEM_PROPERTIES,
        UPDATE_ITEM_THUMBNAIL,
        DELETE_ITEM,
        CREATE_LINK,
    }

    private enum class BreakerState {
        CLOSED,
        OPEN,
    }

    private enum class AisErrorKind {
        RESOURCE_ERROR,
        UNSUPPORTED_OPERATION,
        CAPABILITY_GONE,
        SERVICE_FAULT,
        PROPAGATE,
    }

    private data class AisAttemptPermit(
        val ais: AisOperations,
        val isProbe: Boolean,
    )

    private sealed interface DeleteItemOutcome {
        data class AisSuccess(val result: AisMutationResult<Boolean>) : DeleteItemOutcome
        data object FallbackToUdp : DeleteItemOutcome
        data class PropagateError(val error: Throwable) : DeleteItemOutcome
    }

    private val breakerLock = Any()
    private var breakerState: BreakerState = BreakerState.CLOSED
    private var consecutiveServiceFaults: Int = 0
    private var openedAtMs: Long = 0L
    private var probeInFlight: Boolean = false
    private val unsupportedOperations: EnumSet<AisOperation> = EnumSet.noneOf(AisOperation::class.java)

    val isAisDisabled: Boolean
        get() = aisClient == null || synchronized(breakerLock) {
            isBreakerOpenLocked(clockMs())
        }

    val isCategoryThumbnailSupported: Boolean
        get() = aisClient != null && synchronized(breakerLock) {
            !isBreakerOpenLocked(clockMs()) && AisOperation.UPDATE_CATEGORY_THUMBNAIL !in unsupportedOperations
        }

    val isItemThumbnailSupported: Boolean
        get() = aisClient != null && synchronized(breakerLock) {
            !isBreakerOpenLocked(clockMs()) && AisOperation.UPDATE_ITEM_THUMBNAIL !in unsupportedOperations
        }

    fun resetAisFallback() {
        synchronized(breakerLock) {
            breakerState = BreakerState.CLOSED
            consecutiveServiceFaults = 0
            openedAtMs = 0L
            probeInFlight = false
            unsupportedOperations.clear()
        }
    }

    suspend fun copyCategory(
        folderId: String,
        targetFolderId: String,
    ): String = udpDataSource.copyFolder(folderId, targetFolderId)

    suspend fun moveCategory(
        folderId: String,
        targetFolderId: String,
        sourceParentFolderId: String? = null,
    ): String = withFallback(
        operation = AisOperation.MOVE_CATEGORY,
        aisCall = { it.moveCategory(folderId, targetFolderId) },
        udpCall = {
            udpDataSource.moveFolder(folderId, targetFolderId).also {
                if (sourceParentFolderId != null && sourceParentFolderId != targetFolderId) {
                    onUdpFolderMutated?.invoke(sourceParentFolderId)
                }
                onUdpFolderMutated?.invoke(targetFolderId)
            }
        },
    )

    suspend fun createFolder(
        parentId: String,
        name: String,
        folderType: Int = -1,
        preferredFolderId: UUID? = null,
    ): String = withFallback(
        operation = AisOperation.CREATE_FOLDER,
        aisCall = { it.createFolder(parentId, name, folderType) },
        udpCall = { udpDataSource.createFolder(parentId, name, folderType, preferredFolderId).also { onUdpFolderMutated?.invoke(parentId) } },
    )

    suspend fun renameFolder(
        folderId: String,
        parentId: String,
        newName: String,
        folderType: Int = -1,
    ): String = withFallback(
        operation = AisOperation.RENAME_FOLDER,
        aisCall = { it.renameFolder(folderId, newName) },
        udpCall = { udpDataSource.renameFolder(folderId, parentId, newName, folderType).also { onUdpFolderMutated?.invoke(folderId) } },
    )

    /**
     * Persists a server-synced category thumbnail (`thumbnail.asset_id`) via AISv3 `PATCH /category/{folderId}`.
     * Legacy UDP has no category thumbnail message, so when AISv3 is unavailable or unsupported on the grid
     * this returns `AisMutationResult(value = folderId, usedAis = false)` without throwing.
     */
    suspend fun updateCategoryThumbnail(
        folderId: String,
        thumbnailId: UUID?,
    ): AisMutationResult<String> = withFallback(
        operation = AisOperation.UPDATE_CATEGORY_THUMBNAIL,
        aisCall = { it.updateCategoryThumbnailWithVersions(folderId, thumbnailId) },
        udpCall = {
            AisMutationResult(value = folderId, categoryVersions = emptyMap(), usedAis = false)
        },
    )

    suspend fun deleteFolder(
        folderId: String,
        parentFolderId: String? = null,
    ): Boolean = withFallback(
        operation = AisOperation.DELETE_FOLDER,
        aisCall = { it.deleteFolder(folderId) },
        udpCall = {
            udpDataSource.deleteFolder(folderId).also { deleted ->
                if (deleted && parentFolderId != null) {
                    onUdpFolderMutated?.invoke(parentFolderId)
                }
            }
        },
    )

    suspend fun purgeFolder(folderId: String): Boolean = withFallback(
        operation = AisOperation.PURGE_FOLDER,
        aisCall = { it.purgeFolder(folderId) },
        udpCall = { udpDataSource.purgeFolder(folderId).also { if (it) onUdpFolderMutated?.invoke(folderId) } },
    )

    suspend fun moveItem(
        itemId: String,
        targetFolderId: String,
        newName: String = "",
        sourceParentFolderId: String? = null,
    ): String = withFallback(
        operation = AisOperation.MOVE_ITEM,
        aisCall = { it.moveItem(itemId, targetFolderId, newName) },
        udpCall = {
            udpDataSource.moveItem(itemId, targetFolderId, newName).also {
                if (sourceParentFolderId != null && sourceParentFolderId != targetFolderId) {
                    onUdpFolderMutated?.invoke(sourceParentFolderId)
                }
                onUdpFolderMutated?.invoke(targetFolderId)
            }
        },
    )

    suspend fun copyItem(
        itemId: String,
        targetFolderId: String,
        newName: String = "",
        oldAgentId: UUID? = null,
        notifyFolderMutated: Boolean = true,
    ): String? = udpDataSource.copyItem(itemId, targetFolderId, newName, oldAgentId).also {
        if (notifyFolderMutated) {
            onUdpFolderMutated?.invoke(targetFolderId)
        }
    }

    suspend fun renameItem(
        itemId: String,
        currentFolderId: String,
        newName: String,
    ): String = withFallback(
        operation = AisOperation.RENAME_ITEM,
        aisCall = { it.renameItem(itemId, newName) },
        udpCall = { udpDataSource.renameItem(itemId, currentFolderId, newName).also { onUdpFolderMutated?.invoke(currentFolderId) } },
    )

    suspend fun updateItemProperties(
        updatedItem: InventoryItem,
        update: InventoryItemPropertiesUpdate,
    ): String = updateItemPropertiesWithVersions(updatedItem, update).value

    suspend fun updateItemPropertiesWithVersions(
        updatedItem: InventoryItem,
        update: InventoryItemPropertiesUpdate,
    ): AisMutationResult<String> = withFallback(
        operation = AisOperation.UPDATE_ITEM_PROPERTIES,
        aisCall = { it.updateItemPropertiesWithVersions(updatedItem.id.toString(), update) },
        udpCall = {
            val id = udpDataSource.updateItemProperties(updatedItem)
            onUdpFolderMutated?.invoke(updatedItem.parentId.toString())
            AisMutationResult(value = id, categoryVersions = emptyMap(), usedAis = false)
        },
    )

    /**
     * Persists a server-synced item thumbnail (`thumbnail.asset_id`) via AISv3 `PATCH /item/{itemId}`.
     * Legacy UDP `UpdateInventoryItem` has no thumbnail field, so when AISv3 is unavailable or unsupported
     * on the grid this returns `AisMutationResult(value = itemId, usedAis = false)` without sending UDP
     * or bumping local folder versions.
     */
    suspend fun updateItemThumbnail(
        itemId: String,
        thumbnailId: UUID?,
    ): AisMutationResult<String> = withFallback(
        operation = AisOperation.UPDATE_ITEM_THUMBNAIL,
        aisCall = { it.updateItemThumbnailWithVersions(itemId, thumbnailId) },
        udpCall = {
            AisMutationResult(value = itemId, categoryVersions = emptyMap(), usedAis = false)
        },
    )

    suspend fun deleteItem(itemId: String, parentFolderId: String? = null): Boolean = deleteItemWithVersions(itemId, parentFolderId).value

    suspend fun deleteItems(
        itemIds: List<String>,
        maxConcurrency: Int = 6,
        parentFolderId: String? = null,
    ): List<Boolean> = deleteItemsBatch(
        itemIds = itemIds,
        maxConcurrency = maxConcurrency,
        parentFolderId = parentFolderId,
    ) { ais, itemId ->
        AisMutationResult(value = ais.deleteItem(itemId), categoryVersions = emptyMap(), usedAis = true)
    }.value

    suspend fun deleteItemsWithVersions(
        itemIds: List<String>,
        maxConcurrency: Int = 6,
        parentFolderId: String? = null,
    ): AisMutationResult<List<Boolean>> = deleteItemsBatch(
        itemIds = itemIds,
        maxConcurrency = maxConcurrency,
        parentFolderId = parentFolderId,
    ) { ais, itemId ->
        ais.deleteItemWithVersions(itemId)
    }

    private suspend fun deleteItemsBatch(
        itemIds: List<String>,
        maxConcurrency: Int,
        parentFolderId: String?,
        aisDelete: suspend (AisOperations, String) -> AisMutationResult<Boolean>,
    ): AisMutationResult<List<Boolean>> {
        if (itemIds.isEmpty()) return AisMutationResult(emptyList())
        val concurrency = maxConcurrency.coerceAtLeast(1)

        // If AIS is unavailable, unsupported for DELETE_ITEM, or circuit breaker is open, run directly over UDP.
        val initialPermit = tryAcquireAisPermit(AisOperation.DELETE_ITEM)
            ?: return deleteAllOverUdp(itemIds, parentFolderId)

        val outcomes = arrayOfNulls<DeleteItemOutcome>(itemIds.size)
        var startIndex = 0

        if (initialPermit.isProbe) {
            outcomes[0] = executeSingleAisDelete(initialPermit.ais, itemIds[0], isProbe = true, aisDelete = aisDelete)
            startIndex = 1
        }

        if (startIndex < itemIds.size) {
            val nextIndex = AtomicInteger(startIndex)
            val workerCount = minOf(concurrency, itemIds.size - startIndex)
            coroutineScope {
                repeat(workerCount) {
                    launch {
                        while (true) {
                            ensureActive()
                            val idx = nextIndex.getAndIncrement()
                            if (idx >= itemIds.size) break
                            val permit = tryAcquireAisPermit(AisOperation.DELETE_ITEM)
                            outcomes[idx] = if (permit == null) {
                                DeleteItemOutcome.FallbackToUdp
                            } else {
                                executeSingleAisDelete(
                                    permit.ais,
                                    itemIds[idx],
                                    isProbe = permit.isProbe,
                                    aisDelete = aisDelete,
                                )
                            }
                            yield()
                        }
                    }
                }
            }
        }

        val mergedVersions = LinkedHashMap<String, Int>()
        val finalValues = BooleanArray(itemIds.size)
        var allUsedAis = true
        var firstPropagatedError: Throwable? = null
        val failedIndices = LinkedHashSet<Int>()

        for (idx in itemIds.indices) {
            when (val outcome = outcomes[idx] ?: DeleteItemOutcome.FallbackToUdp) {
                is DeleteItemOutcome.AisSuccess -> {
                    finalValues[idx] = outcome.result.value
                    mergeCategoryVersions(mergedVersions, outcome.result.updatedCategoryVersions)
                    if (!outcome.result.usedAis) {
                        allUsedAis = false
                    }
                }

                DeleteItemOutcome.FallbackToUdp -> {
                    allUsedAis = false
                    try {
                        val deleted = udpDataSource.deleteItem(itemIds[idx])
                        if (deleted && parentFolderId != null) {
                            onUdpFolderMutated?.invoke(parentFolderId)
                        }
                        finalValues[idx] = deleted
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (firstPropagatedError == null) {
                            firstPropagatedError = e
                        }
                        failedIndices += idx
                    }
                }

                is DeleteItemOutcome.PropagateError -> {
                    if (firstPropagatedError == null) {
                        firstPropagatedError = outcome.error
                    }
                    failedIndices += idx
                }
            }
        }

        firstPropagatedError?.let { error ->
            if (finalValues.any { it } || mergedVersions.isNotEmpty()) {
                throw PartialBatchDeleteException(
                    partialResult = AisMutationResult(
                        value = finalValues.toList(),
                        categoryVersions = mergedVersions,
                        usedAis = allUsedAis,
                    ),
                    firstError = error,
                    failedIndices = failedIndices,
                )
            }
            throw error
        }

        return AisMutationResult(
            value = finalValues.toList(),
            categoryVersions = mergedVersions,
            usedAis = allUsedAis,
        )
    }

    suspend fun deleteItemWithVersions(itemId: String, parentFolderId: String? = null): AisMutationResult<Boolean> = withFallback(
        operation = AisOperation.DELETE_ITEM,
        onResourceError = { e ->
            if (e.statusCode == 404) {
                AisMutationResult(value = true, categoryVersions = emptyMap(), usedAis = true)
            } else {
                throw e
            }
        },
        aisCall = { it.deleteItemWithVersions(itemId) },
        udpCall = {
            val deleted = udpDataSource.deleteItem(itemId)
            if (deleted && parentFolderId != null) onUdpFolderMutated?.invoke(parentFolderId)
            AisMutationResult(value = deleted, categoryVersions = emptyMap(), usedAis = false)
        },
    )

    suspend fun createLink(
        folderId: String,
        targetId: String,
        assetType: Int = 24,
        invType: Int = 18,
        name: String,
        description: String = "",
    ): String? = createLinkWithVersions(folderId, targetId, assetType, invType, name, description).value

    suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> = createLinksInternal(
        folderId = folderId,
        links = links,
        aisCreateChunk = { ais, chunk ->
            AisMutationResult(
                value = ais.createLinks(folderId, chunk),
                categoryVersions = emptyMap(),
                usedAis = true,
            )
        },
    ).value

    suspend fun createLinksWithVersions(
        folderId: String,
        links: List<AisLinkRequest>,
    ): AisMutationResult<List<String?>> = createLinksInternal(
        folderId = folderId,
        links = links,
        aisCreateChunk = { ais, chunk -> ais.createLinksWithVersions(folderId, chunk) },
    )

    private suspend fun createLinksInternal(
        folderId: String,
        links: List<AisLinkRequest>,
        aisCreateChunk: suspend (AisOperations, List<AisLinkRequest>) -> AisMutationResult<List<String?>>,
    ): AisMutationResult<List<String?>> {
        if (links.isEmpty()) return AisMutationResult(emptyList())

        val batchSize = (aisClient as? AisClient)?.maxLinksPerBatch ?: AisClient.MAX_LINKS_PER_BATCH
        val chunks = links.chunked(batchSize)
        val createdIds = ArrayList<String?>(links.size)
        val mergedVersions = LinkedHashMap<String, Int>()
        var usedUdp = false
        var fallbackRemainingToUdp = false

        for (chunk in chunks) {
            if (fallbackRemainingToUdp) {
                usedUdp = true
                try {
                    createLinkChunkOverUdp(folderId, chunk, createdIds)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    throwCreateLinksError(e, createdIds, mergedVersions, usedUdp = true, totalSize = links.size)
                }
                continue
            }

            val permit = tryAcquireAisPermit(AisOperation.CREATE_LINK)
            if (permit == null) {
                usedUdp = true
                fallbackRemainingToUdp = true
                try {
                    createLinkChunkOverUdp(folderId, chunk, createdIds)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    throwCreateLinksError(e, createdIds, mergedVersions, usedUdp = true, totalSize = links.size)
                }
                continue
            }

            try {
                val chunkResult = aisCreateChunk(permit.ais, chunk)
                recordAisSuccess(permit.isProbe)
                createdIds.addAll(chunkResult.value)
                mergeCategoryVersions(mergedVersions, chunkResult.updatedCategoryVersions)
            } catch (e: CancellationException) {
                releaseProbeOnCancel(permit.isProbe)
                throw e
            } catch (e: Throwable) {
                when (classifyError(e)) {
                    AisErrorKind.UNSUPPORTED_OPERATION -> {
                        recordOperationUnsupported(AisOperation.CREATE_LINK, permit.isProbe)
                        usedUdp = true
                        fallbackRemainingToUdp = true
                        try {
                            createLinkChunkOverUdp(folderId, chunk, createdIds)
                        } catch (udpErr: CancellationException) {
                            throw udpErr
                        } catch (udpErr: Throwable) {
                            throwCreateLinksError(udpErr, createdIds, mergedVersions, usedUdp = true, totalSize = links.size)
                        }
                    }

                    AisErrorKind.CAPABILITY_GONE -> {
                        recordCapabilityGone(permit.isProbe)
                        usedUdp = true
                        fallbackRemainingToUdp = true
                        try {
                            createLinkChunkOverUdp(folderId, chunk, createdIds)
                        } catch (udpErr: CancellationException) {
                            throw udpErr
                        } catch (udpErr: Throwable) {
                            throwCreateLinksError(udpErr, createdIds, mergedVersions, usedUdp = true, totalSize = links.size)
                        }
                    }

                    AisErrorKind.SERVICE_FAULT -> {
                        recordServiceFault(permit.isProbe)
                        usedUdp = true
                        fallbackRemainingToUdp = true
                        try {
                            createLinkChunkOverUdp(folderId, chunk, createdIds)
                        } catch (udpErr: CancellationException) {
                            throw udpErr
                        } catch (udpErr: Throwable) {
                            throwCreateLinksError(udpErr, createdIds, mergedVersions, usedUdp = true, totalSize = links.size)
                        }
                    }

                    AisErrorKind.RESOURCE_ERROR -> {
                        recordReachableNonFault(permit.isProbe)
                        throwCreateLinksError(e, createdIds, mergedVersions, usedUdp = usedUdp, totalSize = links.size)
                    }

                    AisErrorKind.PROPAGATE -> {
                        recordPropagatedError(e, permit.isProbe)
                        throwCreateLinksError(e, createdIds, mergedVersions, usedUdp = usedUdp, totalSize = links.size)
                    }
                }
            }
        }

        return AisMutationResult(
            value = createdIds,
            categoryVersions = mergedVersions,
            usedAis = !usedUdp,
        )
    }

    suspend fun createLinkWithVersions(
        folderId: String,
        targetId: String,
        assetType: Int = 24,
        invType: Int = 18,
        name: String,
        description: String = "",
    ): AisMutationResult<String?> = withFallback(
        operation = AisOperation.CREATE_LINK,
        aisCall = {
            val res = it.createLinkWithVersions(folderId, targetId, assetType, invType, name, description)
            AisMutationResult(value = res.value, categoryVersions = res.categoryVersions, usedAis = res.usedAis)
        },
        udpCall = {
            val created = udpDataSource.linkItem(folderId, targetId, assetType, invType, name, description)
            onUdpFolderMutated?.invoke(folderId)
            AisMutationResult(
                value = created,
                categoryVersions = emptyMap(),
                usedAis = false,
            )
        },
    )

    private suspend fun executeSingleAisDelete(
        ais: AisOperations,
        itemId: String,
        isProbe: Boolean,
        aisDelete: suspend (AisOperations, String) -> AisMutationResult<Boolean>,
    ): DeleteItemOutcome = try {
        val result = aisDelete(ais, itemId)
        recordAisSuccess(isProbe)
        DeleteItemOutcome.AisSuccess(result)
    } catch (e: CancellationException) {
        releaseProbeOnCancel(isProbe)
        throw e
    } catch (e: Throwable) {
        when (classifyError(e)) {
            AisErrorKind.RESOURCE_ERROR -> {
                recordReachableNonFault(isProbe)
                if (e is AisHttpException && e.statusCode == 404) {
                    DeleteItemOutcome.AisSuccess(
                        AisMutationResult(value = true, categoryVersions = emptyMap(), usedAis = true),
                    )
                } else {
                    DeleteItemOutcome.PropagateError(e)
                }
            }

            AisErrorKind.UNSUPPORTED_OPERATION -> {
                recordOperationUnsupported(AisOperation.DELETE_ITEM, isProbe)
                DeleteItemOutcome.FallbackToUdp
            }

            AisErrorKind.CAPABILITY_GONE -> {
                recordCapabilityGone(isProbe)
                DeleteItemOutcome.FallbackToUdp
            }

            AisErrorKind.SERVICE_FAULT -> {
                recordServiceFault(isProbe)
                DeleteItemOutcome.FallbackToUdp
            }

            AisErrorKind.PROPAGATE -> {
                recordPropagatedError(e, isProbe)
                DeleteItemOutcome.PropagateError(e)
            }
        }
    }

    private fun deleteAllOverUdp(
        itemIds: List<String>,
        parentFolderId: String?,
    ): AisMutationResult<List<Boolean>> = AisMutationResult(
        value = itemIds.map { itemId ->
            udpDataSource.deleteItem(itemId).also { deleted ->
                if (deleted && parentFolderId != null) onUdpFolderMutated?.invoke(parentFolderId)
            }
        },
        categoryVersions = emptyMap(),
        usedAis = false,
    )

    private suspend fun createLinkChunkOverUdp(
        folderId: String,
        chunk: List<AisLinkRequest>,
        createdIds: MutableList<String?>,
    ) {
        for (req in chunk) {
            val linkId = udpDataSource.linkItem(
                folderId = folderId,
                targetId = req.targetId,
                assetType = req.assetType,
                invType = req.invType,
                name = req.name,
                description = req.description,
            )
            onUdpFolderMutated?.invoke(folderId)
            createdIds.add(linkId)
        }
    }

    private fun mergeCategoryVersions(
        target: MutableMap<String, Int>,
        incoming: Map<String, Int>,
    ) {
        for ((catId, ver) in incoming) {
            val existing = target[catId]
            if (existing == null || ver > existing) {
                target[catId] = ver
            }
        }
    }

    private fun throwCreateLinksError(
        error: Throwable,
        createdIds: List<String?>,
        mergedVersions: Map<String, Int>,
        usedUdp: Boolean,
        totalSize: Int,
    ): Nothing {
        if (createdIds.isNotEmpty() || mergedVersions.isNotEmpty()) {
            val failedIndices = (createdIds.size until totalSize).toSet()
            throw PartialBatchCreateLinksException(
                partialResult = AisMutationResult(
                    value = createdIds.toList(),
                    categoryVersions = LinkedHashMap(mergedVersions),
                    usedAis = !usedUdp,
                ),
                firstError = error,
                failedIndices = failedIndices,
            )
        }
        throw error
    }

    private fun classifyError(error: Throwable): AisErrorKind = when (error) {
        is AisCapabilityUnavailableException -> AisErrorKind.UNSUPPORTED_OPERATION

        is AisHttpException -> when (error.statusCode) {
            400, 404 -> AisErrorKind.RESOURCE_ERROR
            405, 501, 415 -> AisErrorKind.UNSUPPORTED_OPERATION
            410 -> AisErrorKind.CAPABILITY_GONE
            408, 429, in 500..599 -> AisErrorKind.SERVICE_FAULT
            else -> AisErrorKind.PROPAGATE
        }

        is IOException -> AisErrorKind.SERVICE_FAULT

        else -> AisErrorKind.PROPAGATE
    }

    private fun isBreakerOpenLocked(nowMs: Long): Boolean = breakerState == BreakerState.OPEN && (nowMs - openedAtMs) < cooldownMs

    private fun tryAcquireAisPermit(operation: AisOperation): AisAttemptPermit? {
        val ais = aisClient ?: return null
        return synchronized(breakerLock) {
            if (operation in unsupportedOperations) {
                return@synchronized null
            }
            val nowMs = clockMs()
            when (breakerState) {
                BreakerState.CLOSED -> AisAttemptPermit(ais, isProbe = false)

                BreakerState.OPEN -> {
                    if (nowMs - openedAtMs < cooldownMs) {
                        null
                    } else if (probeInFlight) {
                        null
                    } else {
                        probeInFlight = true
                        AisAttemptPermit(ais, isProbe = true)
                    }
                }
            }
        }
    }

    private fun recordAisSuccess(isProbe: Boolean) {
        synchronized(breakerLock) {
            breakerState = BreakerState.CLOSED
            consecutiveServiceFaults = 0
            openedAtMs = 0L
            if (isProbe) {
                probeInFlight = false
            }
        }
    }

    private fun recordReachableNonFault(isProbe: Boolean) {
        synchronized(breakerLock) {
            consecutiveServiceFaults = 0
            if (isProbe) {
                breakerState = BreakerState.CLOSED
                openedAtMs = 0L
                probeInFlight = false
            }
        }
    }

    private fun recordPropagatedError(error: Throwable, isProbe: Boolean) {
        if (error is AisHttpException) {
            recordReachableNonFault(isProbe)
        } else {
            releaseProbeOnCancel(isProbe)
        }
    }

    private fun recordOperationUnsupported(operation: AisOperation, isProbe: Boolean) {
        synchronized(breakerLock) {
            val _ = unsupportedOperations.add(operation)
            consecutiveServiceFaults = 0
            if (isProbe) {
                breakerState = BreakerState.CLOSED
                openedAtMs = 0L
                probeInFlight = false
            }
        }
    }

    private fun recordCapabilityGone(isProbe: Boolean) {
        synchronized(breakerLock) {
            breakerState = BreakerState.OPEN
            openedAtMs = clockMs()
            consecutiveServiceFaults = failureThreshold
            if (isProbe || probeInFlight) {
                probeInFlight = false
            }
        }
    }

    private fun recordServiceFault(isProbe: Boolean) {
        synchronized(breakerLock) {
            if (isProbe) {
                probeInFlight = false
                breakerState = BreakerState.OPEN
                openedAtMs = clockMs()
                consecutiveServiceFaults = failureThreshold
            } else {
                consecutiveServiceFaults++
                if (consecutiveServiceFaults >= failureThreshold) {
                    breakerState = BreakerState.OPEN
                    openedAtMs = clockMs()
                }
            }
        }
    }

    private fun releaseProbeOnCancel(isProbe: Boolean) {
        if (!isProbe) return
        synchronized(breakerLock) {
            probeInFlight = false
        }
    }

    private suspend inline fun <T> withFallback(
        operation: AisOperation,
        onResourceError: (AisHttpException) -> T = { throw it },
        aisCall: (AisOperations) -> T,
        udpCall: () -> T,
    ): T {
        val permit = tryAcquireAisPermit(operation) ?: return udpCall()
        return try {
            val result = aisCall(permit.ais)
            recordAisSuccess(permit.isProbe)
            result
        } catch (e: CancellationException) {
            releaseProbeOnCancel(permit.isProbe)
            throw e
        } catch (e: Throwable) {
            when (classifyError(e)) {
                AisErrorKind.RESOURCE_ERROR -> {
                    recordReachableNonFault(permit.isProbe)
                    onResourceError(e as AisHttpException)
                }

                AisErrorKind.UNSUPPORTED_OPERATION -> {
                    recordOperationUnsupported(operation, permit.isProbe)
                    udpCall()
                }

                AisErrorKind.CAPABILITY_GONE -> {
                    recordCapabilityGone(permit.isProbe)
                    udpCall()
                }

                AisErrorKind.SERVICE_FAULT -> {
                    recordServiceFault(permit.isProbe)
                    udpCall()
                }

                AisErrorKind.PROPAGATE -> {
                    recordPropagatedError(e, permit.isProbe)
                    throw e
                }
            }
        }
    }

    companion object {
        const val DEFAULT_FAILURE_THRESHOLD = 3
        const val DEFAULT_COOLDOWN_MS = 30_000L
    }
}
