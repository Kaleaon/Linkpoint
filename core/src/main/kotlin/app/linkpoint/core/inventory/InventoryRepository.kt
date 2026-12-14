package app.linkpoint.core.inventory

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryItemPropertiesUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.IOException
import java.util.EnumSet
import java.util.UUID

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
        DELETE_FOLDER,
        PURGE_FOLDER,
        MOVE_ITEM,
        RENAME_ITEM,
        UPDATE_ITEM_PROPERTIES,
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
    ): String = withFallback(
        operation = AisOperation.MOVE_CATEGORY,
        aisCall = { it.moveCategory(folderId, targetFolderId) },
        udpCall = { udpDataSource.moveFolder(folderId, targetFolderId).also { onUdpFolderMutated?.invoke(targetFolderId) } },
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

    suspend fun deleteFolder(folderId: String): Boolean = withFallback(
        operation = AisOperation.DELETE_FOLDER,
        aisCall = { it.deleteFolder(folderId) },
        udpCall = { udpDataSource.deleteFolder(folderId) },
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
    ): String = withFallback(
        operation = AisOperation.MOVE_ITEM,
        aisCall = { it.moveItem(itemId, targetFolderId, newName) },
        udpCall = { udpDataSource.moveItem(itemId, targetFolderId, newName).also { onUdpFolderMutated?.invoke(targetFolderId) } },
    )

    suspend fun copyItem(
        itemId: String,
        targetFolderId: String,
        newName: String = "",
    ): String? = udpDataSource.copyItem(itemId, targetFolderId, newName).also {
        onUdpFolderMutated?.invoke(targetFolderId)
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
    ): String = withFallback(
        operation = AisOperation.UPDATE_ITEM_PROPERTIES,
        aisCall = { it.updateItemProperties(updatedItem.id.toString(), update) },
        udpCall = {
            udpDataSource.updateItemProperties(updatedItem).also {
                onUdpFolderMutated?.invoke(updatedItem.parentId.toString())
            }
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
            val remainingOutcomes = coroutineScope {
                val semaphore = Semaphore(concurrency)
                (startIndex until itemIds.size).map { idx ->
                    async {
                        semaphore.withPermit {
                            val permit = tryAcquireAisPermit(AisOperation.DELETE_ITEM)
                            if (permit == null) {
                                DeleteItemOutcome.FallbackToUdp
                            } else {
                                executeSingleAisDelete(permit.ais, itemIds[idx], isProbe = permit.isProbe, aisDelete = aisDelete)
                            }
                        }
                    }
                }.awaitAll()
            }
            for (offset in remainingOutcomes.indices) {
                outcomes[startIndex + offset] = remainingOutcomes[offset]
            }
        }

        val mergedVersions = LinkedHashMap<String, Int>()
        val finalValues = BooleanArray(itemIds.size)
        var allUsedAis = true
        var firstPropagatedError: Throwable? = null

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
                    val deleted = udpDataSource.deleteItem(itemIds[idx])
                    if (deleted && parentFolderId != null) {
                        onUdpFolderMutated?.invoke(parentFolderId)
                    }
                    finalValues[idx] = deleted
                }

                is DeleteItemOutcome.PropagateError -> {
                    if (firstPropagatedError == null) {
                        firstPropagatedError = outcome.error
                    }
                }
            }
        }

        firstPropagatedError?.let { throw it }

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
                createLinkChunkOverUdp(folderId, chunk, createdIds)
                continue
            }

            val permit = tryAcquireAisPermit(AisOperation.CREATE_LINK)
            if (permit == null) {
                usedUdp = true
                fallbackRemainingToUdp = true
                createLinkChunkOverUdp(folderId, chunk, createdIds)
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
                        createLinkChunkOverUdp(folderId, chunk, createdIds)
                    }

                    AisErrorKind.SERVICE_FAULT -> {
                        recordServiceFault(permit.isProbe)
                        usedUdp = true
                        fallbackRemainingToUdp = true
                        createLinkChunkOverUdp(folderId, chunk, createdIds)
                    }

                    AisErrorKind.RESOURCE_ERROR -> {
                        recordReachableNonFault(permit.isProbe)
                        throw e
                    }

                    AisErrorKind.PROPAGATE -> {
                        recordPropagatedError(e, permit.isProbe)
                        throw e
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

    private fun classifyError(error: Throwable): AisErrorKind = when (error) {
        is AisCapabilityUnavailableException -> AisErrorKind.UNSUPPORTED_OPERATION

        is AisHttpException -> when (error.statusCode) {
            400, 404 -> AisErrorKind.RESOURCE_ERROR
            405, 501, 415 -> AisErrorKind.UNSUPPORTED_OPERATION
            in 500..599 -> AisErrorKind.SERVICE_FAULT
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
