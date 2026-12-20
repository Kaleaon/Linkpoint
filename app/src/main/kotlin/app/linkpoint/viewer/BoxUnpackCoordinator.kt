package app.linkpoint.viewer

import app.linkpoint.core.model.InventoryDeliveryEvent
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ui.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Progress state for the Inventory boxed-object and in-world Quick Unpacker flows. */
sealed class UnpackProgressState {
    data object Idle : UnpackProgressState()
    data class Working(val itemName: String, val stepLabel: UiText) : UnpackProgressState()
    data class Done(val itemName: String, val summary: UiText) : UnpackProgressState()
    data class Unconfirmed(
        val itemName: String,
        val reason: UiText,
        val boxLocalId: Long,
        val hasNoCopyContents: Boolean = false,
    ) : UnpackProgressState()
    data class Error(val itemName: String, val reason: UiText) : UnpackProgressState()
}

/** Typed outcome for copying a single item from an in-world object's task inventory into Inventory. */
sealed class TaskItemCopyResult {
    data class Verified(val itemName: String, val destFolderId: UUID) : TaskItemCopyResult()
    data class Unconfirmed(val itemName: String, val reason: UiText) : TaskItemCopyResult()
    data class PermissionDenied(val itemName: String, val reason: UiText) : TaskItemCopyResult()
    data class Error(val itemName: String, val reason: UiText) : TaskItemCopyResult()
}

/**
 * Narrow session boundary used by [BoxUnpackCoordinator].
 * Intentionally omits destructive object deletion so automated unpack flows can never delete resident boxes.
 */
internal interface BoxUnpackGateway {
    fun isConnected(): Boolean
    fun selfId(): UUID?
    fun activeGroupId(): UUID? = null
    fun sceneSnapshot(): List<SimObject>
    fun objectProperties(): Map<UUID, ObjectPropertiesInfo>
    fun taskInventoryStates(): Map<UUID, TaskInventoryLoadState>
    fun taskInventories(): Map<UUID, List<TaskInventoryItem>>
    val inventoryDeliveries: SharedFlow<InventoryDeliveryEvent>
    fun folderItemIds(folderId: UUID): Set<UUID>
    fun resolveInventoryItem(item: InventoryItem): InventoryItem = item
    fun isWritableUnpackParent(item: InventoryItem): Boolean = true
    fun receivedItemsOrObjectsFolderId(): UUID
    fun canRez(): Boolean = true
    fun rezInventoryItem(item: InventoryItem): Vec3
    fun inspectObject(localId: Long)
    fun requestTaskInventory(localId: Long)
    suspend fun createInventoryFolderAsync(parentId: UUID, name: String): UUID
    fun copyTaskInventoryToFolder(localId: Long, folderId: UUID, itemId: UUID)
    suspend fun fetchInventoryFolder(folderId: UUID, force: Boolean = false)
    fun takeObject(localId: Long)
    suspend fun wearFolderOutfitItemsResult(folderId: UUID): OutfitActionResult
}

internal data class BoxUnpackTiming(
    val rezPollAttempts: Int = 16,
    val rezPollDelayMs: Long = 300L,
    val taskInventoryPollAttempts: Int = 20,
    val taskInventoryPollDelayMs: Long = 350L,
    val copyItemDelayMs: Long = 60L,
    val verifyPollIntervalMs: Long = 500L,
    val verifyIdleTimeoutMs: Long = 4_000L,
    val verifyMaxTimeoutMs: Long = 30_000L,
)

internal data class BoxUnpackMessages(
    val folderCreateFailed: (boxName: String) -> UiText = { boxName ->
        UiText.StringResource(R.string.world_build_studio_copy_folder_create_failed, boxName)
    },
    val folderRefreshFailed: (boxName: String) -> UiText = { boxName ->
        UiText.StringResource(R.string.world_build_studio_copy_folder_refresh_failed, boxName)
    },
    val wearFailed: (boxName: String) -> UiText = { boxName ->
        UiText.StringResource(R.string.world_build_studio_copy_wear_failed, boxName)
    },
)

/**
 * Serialized coordinator for both inventory-box unpacking (`unpackBoxItem`) and already-rezzed
 * in-world object unpacking (`unpackRezzedObject`).
 *
 * Guarantees single-flight execution, explicit folder-creation error handling without parent
 * fallback, full expected-count delivery verification strictly in the destination folder, and
 * non-destructive recovery via `takeObject` (never destructive deletion).
 */
internal class BoxUnpackCoordinator(
    private val scope: CoroutineScope,
    private val gateway: BoxUnpackGateway,
    private val messages: BoxUnpackMessages = BoxUnpackMessages(),
    private val timing: BoxUnpackTiming = BoxUnpackTiming(),
    private val onUnpackSucceeded: () -> Unit = {},
) {
    private val _unpackProgress = MutableStateFlow<UnpackProgressState>(UnpackProgressState.Idle)
    val unpackProgress: StateFlow<UnpackProgressState> = _unpackProgress.asStateFlow()

    private val activeJobLock = Any()
    private var activeJob: Job? = null

    fun isBusy(): Boolean = synchronized(activeJobLock) { activeJob?.isActive == true }

    fun dismiss() {
        synchronized(activeJobLock) {
            if (activeJob?.isActive == true) return
        }
        _unpackProgress.value = UnpackProgressState.Idle
    }

    fun reset() {
        val jobToCancel = synchronized(activeJobLock) {
            val current = activeJob
            activeJob = null
            current
        }
        jobToCancel?.cancel()
        _unpackProgress.value = UnpackProgressState.Idle
    }

    fun recordDelivery(itemName: String, summary: UiText) {
        synchronized(activeJobLock) {
            if (activeJob?.isActive == true) return
        }
        _unpackProgress.value = UnpackProgressState.Done(itemName, summary)
    }

    /**
     * Unpacks a boxed Inventory object (`assetType == 6`) by rezzing it briefly in front of the
     * avatar, matching only a newly rezzed object owned by the resident, fetching its task
     * inventory, copying all contents into a newly created matching folder, verifying full
     * delivery in that folder, and returning the box to Inventory via `takeObject`.
     */
    fun unpackBoxItem(item: InventoryItem) {
        val boxName = item.name.ifBlank { "Unpacked Item" }
        launchSingleFlight(
            itemName = boxName,
            initialStepLabel = UiText.StringResource(R.string.unpack_rezzing_box),
            requireCanRez = true,
        ) {
            runInventoryBoxUnpack(item, boxName)
        }
    }

    /**
     * Non-destructive in-world unpack helper for already-rezzed boxes (`WorldActionSheet` and
     * `BuildStudioSheet`). Copies all contents into a newly created matching Inventory folder,
     * verifies delivery in that folder, and leaves the rezzed box intact in-world.
     */
    fun unpackRezzedObject(
        obj: SimObject,
        displayName: String? = null,
        alsoWear: Boolean = false,
    ) {
        val objId = obj.fullId
        val boxName = displayName?.takeIf { it.isNotBlank() }
            ?: objId?.let { gateway.objectProperties()[it]?.name }?.takeIf { it.isNotBlank() }
            ?: "Unpacked Object"
        launchSingleFlight(
            itemName = boxName,
            initialStepLabel = UiText.StringResource(R.string.unpack_reading_named_box_contents, boxName),
        ) {
            runRezzedObjectUnpack(obj, boxName, alsoWear)
        }
    }

    /**
     * Copies a single item from an in-world object's task inventory into [destFolderId],
     * validating resident ownership and copy eligibility before dispatching `MoveTaskInventory`
     * and reusing [copyAndVerifyDelivery] to confirm arrival in Inventory.
     */
    suspend fun copySingleTaskItem(
        obj: SimObject,
        item: TaskInventoryItem,
        destFolderId: UUID,
    ): TaskItemCopyResult {
        check(gateway.isConnected()) { "Not connected to simulator" }
        val itemName = item.name.ifBlank { "Item" }
        val objId = obj.fullId
            ?: gateway.sceneSnapshot().firstOrNull { it.localId == obj.localId }?.fullId
        val objectProperties = objId?.let { gateway.objectProperties()[it] }
        when (
            ObjectPermissionsLogic.evaluateTaskItemCopyEligibility(
                objectProperties = objectProperties,
                objectOwnerId = obj.ownerId,
                item = item,
                agentId = gateway.selfId(),
                activeGroupId = gateway.activeGroupId(),
            )
        ) {
            ObjectPermissionsLogic.TaskItemCopyEligibility.NOT_OWNER -> {
                return TaskItemCopyResult.PermissionDenied(
                    itemName = itemName,
                    reason = UiText.StringResource(R.string.unpack_copy_no_permission, itemName),
                )
            }

            ObjectPermissionsLogic.TaskItemCopyEligibility.NO_COPY_PERMISSION -> {
                return TaskItemCopyResult.PermissionDenied(
                    itemName = itemName,
                    reason = UiText.StringResource(R.string.unpack_copy_no_copy_permission, itemName),
                )
            }

            ObjectPermissionsLogic.TaskItemCopyEligibility.ELIGIBLE -> Unit
        }

        val verification = copyAndVerifyDelivery(
            boxLocalId = obj.localId,
            destFolderId = destFolderId,
            contents = listOf(item),
            onProgress = null,
        )
        return when {
            verification.verifiedCount >= 1 -> {
                TaskItemCopyResult.Verified(itemName = itemName, destFolderId = destFolderId)
            }

            verification.fetchFailed -> {
                TaskItemCopyResult.Error(
                    itemName = itemName,
                    reason = UiText.StringResource(R.string.unpack_copy_delivery_unverified, itemName),
                )
            }

            else -> {
                TaskItemCopyResult.Unconfirmed(
                    itemName = itemName,
                    reason = UiText.StringResource(R.string.unpack_copy_not_arrived_timeout, itemName),
                )
            }
        }
    }

    private fun launchSingleFlight(
        itemName: String,
        initialStepLabel: UiText,
        requireCanRez: Boolean = false,
        block: suspend () -> Unit,
    ) {
        val jobToStart: Job = synchronized(activeJobLock) {
            if (activeJob?.isActive == true) {
                return
            }
            if (!gateway.isConnected()) {
                _unpackProgress.value = UnpackProgressState.Error(
                    itemName,
                    UiText.StringResource(R.string.unpack_not_connected),
                )
                return
            }
            if (requireCanRez && !gateway.canRez()) {
                _unpackProgress.value = UnpackProgressState.Error(
                    itemName,
                    UiText.StringResource(R.string.core_notice_rlva_rez_restricted),
                )
                return
            }
            _unpackProgress.value = UnpackProgressState.Working(itemName, initialStepLabel)
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _unpackProgress.value = UnpackProgressState.Error(
                        itemName,
                        e.message?.takeIf { it.isNotBlank() }?.let { UiText.DynamicString(it) }
                            ?: UiText.StringResource(R.string.world_action_error_request_failed),
                    )
                } finally {
                    synchronized(activeJobLock) {
                        if (activeJob === coroutineContext[Job]) {
                            activeJob = null
                        }
                    }
                }
            }
            activeJob = job
            job
        }
        val _ = jobToStart.start()
    }

    private suspend fun runInventoryBoxUnpack(item: InventoryItem, boxName: String) {
        val beforeLocalIds = gateway.sceneSnapshot().map { it.localId }.toSet()
        val selfId = gateway.selfId()
        val rezTarget = gateway.rezInventoryItem(item)

        var rezzedObj: SimObject? = null
        var boxReturned = false
        val inspectedLocalIds = HashSet<Long>()

        fun findRezzedBoxCandidate(inspectCandidates: Boolean = false): SimObject? {
            val candidates = gateway.sceneSnapshot().filter { obj ->
                obj.localId !in beforeLocalIds && !obj.isAvatar && obj.parentId == 0L
            }
            if (inspectCandidates && selfId != null) {
                val props = gateway.objectProperties()
                for (obj in candidates) {
                    val ownerMatchesOrUnknown = obj.ownerId == null || obj.ownerId == selfId
                    val needsProps = obj.fullId == null || !props.containsKey(obj.fullId)
                    if (ownerMatchesOrUnknown && needsProps && inspectedLocalIds.add(obj.localId)) {
                        val _ = runCatching { gateway.inspectObject(obj.localId) }
                    }
                }
            }
            return selectRezzedBoxCandidate(
                candidates = candidates,
                selfId = selfId,
                boxName = boxName,
                objectProperties = gateway.objectProperties(),
                rezTarget = rezTarget,
            )
        }

        suspend fun refreshNoCopySourceFolder() {
            try {
                val resolvedItem = gateway.resolveInventoryItem(item)
                if (resolvedItem.assetType != AT_LINK && !resolvedItem.canOwnerCopy && resolvedItem.parentId != ZERO_UUID) {
                    gateway.fetchInventoryFolder(resolvedItem.parentId, force = true)
                }
            } catch (err: CancellationException) {
                throw err
            } catch (_: Exception) {
                // Best-effort refresh; still surface the rez failure to the resident.
            }
        }

        fun returnBoxToInventory(localId: Long) {
            if (!boxReturned) {
                boxReturned = true
                val _ = runCatching { gateway.takeObject(localId) }
            }
        }

        try {
            for (attempt in 0 until timing.rezPollAttempts) {
                delay(timing.rezPollDelayMs)
                val matched = findRezzedBoxCandidate(inspectCandidates = true)
                if (matched != null) {
                    rezzedObj = matched
                    break
                }
            }

            val targetObj = rezzedObj
            if (targetObj == null) {
                refreshNoCopySourceFolder()
                _unpackProgress.value = UnpackProgressState.Error(
                    boxName,
                    UiText.StringResource(R.string.unpack_box_did_not_rez),
                )
                return
            }

            _unpackProgress.value = UnpackProgressState.Working(
                boxName,
                UiText.StringResource(R.string.unpack_reading_box_contents),
            )
            gateway.inspectObject(targetObj.localId)
            val loadResult = loadTaskInventory(targetObj, reuseCached = false)
            if (loadResult.failureReason != null) {
                returnBoxToInventory(targetObj.localId)
                _unpackProgress.value = UnpackProgressState.Error(
                    boxName,
                    UiText.StringResource(R.string.unpack_failed_returned, loadResult.failureReason),
                )
                return
            }

            val resolvedContents = loadResult.items
            if (resolvedContents == null) {
                returnBoxToInventory(targetObj.localId)
                _unpackProgress.value = UnpackProgressState.Error(
                    boxName,
                    UiText.StringResource(R.string.unpack_timeout_reading_returned, boxName),
                )
                return
            }

            if (resolvedContents.isEmpty()) {
                returnBoxToInventory(targetObj.localId)
                _unpackProgress.value = UnpackProgressState.Error(
                    boxName,
                    UiText.StringResource(R.string.unpack_no_copyable_returned, boxName),
                )
                return
            }

            val expectedCount = resolvedContents.size
            _unpackProgress.value = UnpackProgressState.Working(
                boxName,
                UiText.PluralResource(R.plurals.unpack_creating_folder_and_copying, expectedCount, expectedCount),
            )
            val parentId = if (gateway.isWritableUnpackParent(item)) {
                item.parentId
            } else {
                gateway.receivedItemsOrObjectsFolderId()
            }
            val destFolderId = try {
                gateway.createInventoryFolderAsync(parentId, boxName)
            } catch (err: CancellationException) {
                throw err
            } catch (_: Exception) {
                returnBoxToInventory(targetObj.localId)
                _unpackProgress.value = UnpackProgressState.Error(
                    boxName,
                    UiText.StringResource(R.string.unpack_failed_returned, messages.folderCreateFailed(boxName)),
                )
                return
            }

            val verification = copyAndVerifyDelivery(
                boxLocalId = targetObj.localId,
                destFolderId = destFolderId,
                contents = resolvedContents,
                onProgress = { verified, expected ->
                    _unpackProgress.value = UnpackProgressState.Working(
                        boxName,
                        if (verified > 0) {
                            UiText.StringResource(R.string.unpack_verifying_progress, verified, expected)
                        } else {
                            UiText.StringResource(R.string.unpack_verifying_inventory)
                        },
                    )
                },
            )

            if (verification.verifiedCount >= expectedCount) {
                _unpackProgress.value = UnpackProgressState.Working(
                    boxName,
                    UiText.StringResource(R.string.unpack_returning_box),
                )
                returnBoxToInventory(targetObj.localId)
                _unpackProgress.value = UnpackProgressState.Done(
                    boxName,
                    UiText.PluralResource(
                        R.plurals.unpack_copied_and_returned,
                        verification.verifiedCount,
                        verification.verifiedCount,
                        boxName,
                    ),
                )
                onUnpackSucceeded()
            } else {
                val hasNoCopyContents = resolvedContents.any { (it.ownerMask and InventoryItem.PERM_COPY) == 0L }
                _unpackProgress.value = UnpackProgressState.Unconfirmed(
                    itemName = boxName,
                    reason = UiText.PluralResource(
                        R.plurals.unpack_unconfirmed_timeout,
                        expectedCount,
                        verification.verifiedCount,
                        expectedCount,
                        boxName,
                    ),
                    boxLocalId = targetObj.localId,
                    hasNoCopyContents = hasNoCopyContents,
                )
            }
        } catch (err: CancellationException) {
            if (!boxReturned && gateway.isConnected()) {
                val matchedObj = rezzedObj ?: try {
                    findRezzedBoxCandidate(inspectCandidates = false)
                } catch (_: Exception) {
                    null
                }
                if (matchedObj != null) {
                    returnBoxToInventory(matchedObj.localId)
                } else {
                    withContext(NonCancellable) {
                        refreshNoCopySourceFolder()
                    }
                }
            }
            throw err
        }
    }

    private suspend fun runRezzedObjectUnpack(
        obj: SimObject,
        boxName: String,
        alsoWear: Boolean,
    ) {
        val loadResult = loadTaskInventory(obj, reuseCached = false)
        if (loadResult.failureReason != null) {
            _unpackProgress.value = UnpackProgressState.Error(boxName, UiText.DynamicString(loadResult.failureReason))
            return
        }
        val contents = loadResult.items
        if (contents == null) {
            _unpackProgress.value = UnpackProgressState.Error(
                boxName,
                UiText.StringResource(R.string.unpack_timeout_reading, boxName),
            )
            return
        }
        if (contents.isEmpty()) {
            _unpackProgress.value = UnpackProgressState.Error(
                boxName,
                UiText.StringResource(R.string.unpack_no_copyable, boxName),
            )
            return
        }

        val expectedCount = contents.size
        _unpackProgress.value = UnpackProgressState.Working(
            boxName,
            UiText.PluralResource(R.plurals.unpack_copying_to_inventory, expectedCount, expectedCount),
        )
        val parentId = gateway.receivedItemsOrObjectsFolderId()
        val destFolderId = try {
            gateway.createInventoryFolderAsync(parentId, boxName)
        } catch (err: CancellationException) {
            throw err
        } catch (_: Exception) {
            _unpackProgress.value = UnpackProgressState.Error(
                boxName,
                messages.folderCreateFailed(boxName),
            )
            return
        }

        val verification = copyAndVerifyDelivery(
            boxLocalId = obj.localId,
            destFolderId = destFolderId,
            contents = contents,
            onProgress = { verified, expected ->
                _unpackProgress.value = UnpackProgressState.Working(
                    boxName,
                    if (verified > 0) {
                        UiText.StringResource(R.string.unpack_verifying_progress, verified, expected)
                    } else {
                        UiText.StringResource(R.string.unpack_verifying_inventory)
                    },
                )
            },
        )

        if (verification.verifiedCount == 0) {
            _unpackProgress.value = UnpackProgressState.Error(
                boxName,
                if (verification.fetchFailed) {
                    messages.folderRefreshFailed(boxName)
                } else {
                    UiText.PluralResource(R.plurals.unpack_no_items_arrived, expectedCount, boxName, expectedCount)
                },
            )
            return
        }

        if (verification.verifiedCount < expectedCount) {
            _unpackProgress.value = UnpackProgressState.Error(
                boxName,
                UiText.PluralResource(
                    R.plurals.unpack_partial_timeout,
                    expectedCount,
                    verification.verifiedCount,
                    expectedCount,
                    boxName,
                ),
            )
            return
        }

        if (alsoWear) {
            val wearResult = try {
                gateway.wearFolderOutfitItemsResult(destFolderId)
            } catch (err: CancellationException) {
                throw err
            } catch (_: Exception) {
                _unpackProgress.value = UnpackProgressState.Error(
                    boxName,
                    messages.wearFailed(boxName),
                )
                return
            }
            when (wearResult) {
                is OutfitActionResult.Success -> {
                    val worn = wearResult.itemCount
                    _unpackProgress.value = UnpackProgressState.Done(
                        boxName,
                        if (worn > 0) {
                            UiText.StringResource(
                                R.string.unpack_copied_and_wearing,
                                UiText.PluralResource(
                                    R.plurals.unpack_item_count,
                                    verification.verifiedCount,
                                    verification.verifiedCount,
                                ),
                                boxName,
                                UiText.PluralResource(R.plurals.unpack_item_count, worn, worn),
                            )
                        } else {
                            UiText.PluralResource(
                                R.plurals.unpack_copied_into_folder,
                                verification.verifiedCount,
                                verification.verifiedCount,
                                boxName,
                            )
                        },
                    )
                }

                is OutfitActionResult.Failed,
                is OutfitActionResult.BlockedByRlva,
                OutfitActionResult.NotConnected,
                is OutfitActionResult.MandatoryBodyPart,
                is OutfitActionResult.UnsupportedItem,
                is OutfitActionResult.NotWorn,
                -> {
                    _unpackProgress.value = UnpackProgressState.Error(
                        boxName,
                        UiText.DynamicString(wearResult.toUserMessage()),
                    )
                    return
                }
            }
        } else {
            _unpackProgress.value = UnpackProgressState.Done(
                boxName,
                UiText.PluralResource(
                    R.plurals.unpack_copied_into_folder,
                    verification.verifiedCount,
                    verification.verifiedCount,
                    boxName,
                ),
            )
        }
        onUnpackSucceeded()
    }

    private suspend fun loadTaskInventory(
        obj: SimObject,
        reuseCached: Boolean,
    ): TaskInventoryLoadOutcome {
        var objId = obj.fullId
            ?: gateway.sceneSnapshot().firstOrNull { it.localId == obj.localId }?.fullId
        if (reuseCached && objId != null) {
            val cached = (gateway.taskInventoryStates()[objId] as? TaskInventoryLoadState.Loaded)?.items
                ?: gateway.taskInventories()[objId]?.takeIf { it.isNotEmpty() }
            if (cached != null) {
                return TaskInventoryLoadOutcome(items = cached, failureReason = null)
            }
        }
        gateway.requestTaskInventory(obj.localId)
        for (attempt in 0 until timing.taskInventoryPollAttempts) {
            delay(timing.taskInventoryPollDelayMs)
            if (objId == null) {
                objId = gateway.sceneSnapshot().firstOrNull { it.localId == obj.localId }?.fullId
            }
            val resolvedObjId = objId
            if (resolvedObjId != null) {
                when (val st = gateway.taskInventoryStates()[resolvedObjId]) {
                    is TaskInventoryLoadState.Loaded -> {
                        return TaskInventoryLoadOutcome(items = st.items, failureReason = null)
                    }

                    is TaskInventoryLoadState.Failed -> {
                        return TaskInventoryLoadOutcome(items = null, failureReason = st.reason)
                    }

                    TaskInventoryLoadState.Loading -> {
                        // Wait for the fresh RequestTaskInventory transfer to finish.
                    }

                    null -> {
                        if (reuseCached) {
                            val fetched = gateway.taskInventories()[resolvedObjId]
                            if (!fetched.isNullOrEmpty()) {
                                return TaskInventoryLoadOutcome(items = fetched, failureReason = null)
                            }
                        }
                    }
                }
            }
        }
        return TaskInventoryLoadOutcome(items = null, failureReason = null)
    }

    private suspend fun copyAndVerifyDelivery(
        boxLocalId: Long,
        destFolderId: UUID,
        contents: List<TaskInventoryItem>,
        onProgress: ((verifiedCount: Int, expectedCount: Int) -> Unit)? = null,
    ): DeliveryVerificationResult = coroutineScope {
        val expectedCount = contents.size
        val existingItemIds = gateway.folderItemIds(destFolderId)
        val deliveredIdsInDestFolder = ConcurrentHashMap.newKeySet<UUID>()

        val deliveryWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            gateway.inventoryDeliveries.collect { event ->
                for (deliveredItem in event.items) {
                    if (deliveredItem.parentId == destFolderId && deliveredItem.id !in existingItemIds) {
                        val _ = deliveredIdsInDestFolder.add(deliveredItem.id)
                    }
                }
            }
        }

        fun currentVerifiedCount(): Int {
            val folderNewIds = gateway.folderItemIds(destFolderId) - existingItemIds
            return (folderNewIds + deliveredIdsInDestFolder).size
        }

        try {
            for (entry in contents) {
                gateway.copyTaskInventoryToFolder(boxLocalId, destFolderId, entry.itemId)
                delay(timing.copyItemDelayMs)
            }

            var verifiedCount = currentVerifiedCount()
            if (verifiedCount >= expectedCount) {
                return@coroutineScope DeliveryVerificationResult(
                    verifiedCount = verifiedCount,
                    expectedCount = expectedCount,
                    fetchFailed = false,
                )
            }

            onProgress?.invoke(verifiedCount, expectedCount)

            var lastVerifiedCount = verifiedCount
            var lastFetchFailed = false
            var elapsedMs = 0L
            var idleMs = 0L

            while (elapsedMs < timing.verifyMaxTimeoutMs && idleMs < timing.verifyIdleTimeoutMs) {
                delay(timing.verifyPollIntervalMs)
                elapsedMs += timing.verifyPollIntervalMs
                try {
                    gateway.fetchInventoryFolder(destFolderId)
                    lastFetchFailed = false
                } catch (err: CancellationException) {
                    throw err
                } catch (_: Exception) {
                    lastFetchFailed = true
                }

                verifiedCount = currentVerifiedCount()
                if (verifiedCount >= expectedCount) {
                    return@coroutineScope DeliveryVerificationResult(
                        verifiedCount = verifiedCount,
                        expectedCount = expectedCount,
                        fetchFailed = false,
                    )
                }

                if (verifiedCount > lastVerifiedCount) {
                    lastVerifiedCount = verifiedCount
                    idleMs = 0L
                    onProgress?.invoke(verifiedCount, expectedCount)
                } else {
                    idleMs += timing.verifyPollIntervalMs
                }
            }

            DeliveryVerificationResult(
                verifiedCount = verifiedCount,
                expectedCount = expectedCount,
                fetchFailed = lastFetchFailed,
            )
        } finally {
            deliveryWatcher.cancel()
        }
    }

    private data class TaskInventoryLoadOutcome(
        val items: List<TaskInventoryItem>?,
        val failureReason: String?,
    )

    private data class DeliveryVerificationResult(
        val verifiedCount: Int,
        val expectedCount: Int,
        val fetchFailed: Boolean,
    )
}

private val ZERO_UUID: UUID = UUID(0L, 0L)
private const val AT_LINK: Int = 24

/**
 * True when [item]'s parent folder can host a newly created unpack destination folder.
 *
 * Rejects the zero UUID, read-only Library folders/items, Current Outfit Folder (COF) and its
 * descendants, and Trash and its descendants so unpacking boxes from those locations routes to
 * a writable personal folder instead of failing after the box has rezzed.
 */
internal fun isWritableUnpackParentFolder(
    inventory: InventoryState,
    item: InventoryItem,
): Boolean {
    val parentId = item.parentId
    if (parentId == ZERO_UUID) return false
    if (inventory.isLibraryItem(item)) return false
    if (inventory.isCurrentOutfitFolder(parentId)) return false
    if (inventory.isItemInTrash(item)) return false
    return true
}

/**
 * Resolves a writable personal inventory folder for unpacked box destinations, preferring
 * [preferredFallbackId] (typically `receivedItemsOrObjectsFolderId()`) when it is writable and
 * falling back to personal Received Items, personal Objects, or personal inventory root.
 */
internal fun resolvePersonalUnpackFallbackFolderId(
    inventory: InventoryState,
    preferredFallbackId: UUID,
): UUID {
    val trashId = inventory.trashFolderId()
    val preferredWritable = preferredFallbackId != ZERO_UUID &&
        !inventory.isLibraryFolder(preferredFallbackId) &&
        !inventory.isCurrentOutfitFolder(preferredFallbackId) &&
        (trashId == null || !inventory.isInSubtree(preferredFallbackId, trashId))
    if (preferredWritable) return preferredFallbackId
    return inventory.receivedItemsFolderId()
        ?: inventory.personalSystemFolderId(6)
        ?: inventory.rootId
        ?: preferredFallbackId
}
