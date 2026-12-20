package app.linkpoint.core

import app.linkpoint.core.chat.LocalChatCommandParser
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.EditableInventoryItemIssue
import app.linkpoint.core.model.EditableInventoryItemKind
import app.linkpoint.core.model.InventoryCreationKind
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.TrashBlockedAction
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.ActiveGesture
import app.linkpoint.core.tools.GestureAsset
import app.linkpoint.core.tools.GestureAuthoringError
import app.linkpoint.core.tools.GestureAuthoringIoException
import app.linkpoint.core.tools.GestureAuthoringValidationException
import app.linkpoint.core.tools.GestureEngine
import app.linkpoint.core.tools.GestureStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Internal domain delegate for gesture asset fetching, authoring, activation, deactivation,
 * and playback steps owned by [ViewerSession].
 */
internal class ViewerSessionGestureHandler(
    private val session: ViewerSession,
) {
    private data class PendingGestureFetch(
        val itemId: UUID,
        val assetId: UUID,
        val name: String,
    )

    private data class PendingGestureActivation(
        val originalItem: InventoryItem,
        val itemId: UUID,
        val assetId: UUID,
        val name: String,
    )

    suspend fun fetchPendingGestureAssets() {
        val pending = session._activeGestures.value
            .filter { !it.loaded && it.assetId != Messages.NULL_UUID }
            .map { PendingGestureFetch(it.itemId, it.assetId, it.name) }
        loadGestureAssetsBatch(pending)
    }

    suspend fun fetchGestureAsset(assetId: UUID): GestureAsset? {
        if (assetId == Messages.NULL_UUID) return null
        val cacheKey = "gesture_$assetId"
        return try {
            val bytes = withContext(Dispatchers.IO) { session.assetDiskCache?.get(cacheKey) } ?: run {
                val cap = session._capabilities.value["ViewerAsset"] ?: return null
                val expectedDirGen = session.assetDiskCache?.dirGeneration()
                val sep = if ('?' in cap) '&' else '?'
                val url = "${cap}${sep}gesture_id=$assetId"
                val r = session.http.get(url, mapOf("Accept" to "application/octet-stream"), 20_000)
                if (!r.ok || r.body.isEmpty()) return null
                withContext(Dispatchers.IO) {
                    session.assetDiskCache?.put(cacheKey, r.body, expectedDirGeneration = expectedDirGen)
                }
                r.body
            }
            GestureEngine.parseAsset(bytes)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun fetchAndParseGestureAsset(
        itemId: UUID,
        assetId: UUID,
        fallbackName: String = "",
    ): ActiveGesture? {
        val parsed = fetchGestureAsset(assetId) ?: return null
        return ActiveGesture(
            itemId = itemId,
            assetId = assetId,
            name = fallbackName.ifBlank { parsed.trigger.ifBlank { "Gesture" } },
            trigger = parsed.trigger,
            replaceWith = parsed.replaceWith,
            steps = parsed.steps,
            loaded = true,
            key = parsed.key,
            mask = parsed.mask,
        )
    }

    suspend fun saveGestureAsset(
        item: InventoryItem,
        asset: GestureAsset,
    ): UUID? {
        session.requireConnected()
        val resolved = session._inventory.value.resolveItem(item)
        if (session._inventory.value.isLibraryItem(resolved)) {
            val msg = "Library gestures are read-only. Copy the gesture to your inventory before editing."
            val _ = session._notices.tryEmit(
                ViewerNotice.Error(
                    text = msg,
                    typedReason = SessionNoticeReason.EditableInventoryItemError(
                        itemKind = EditableInventoryItemKind.GESTURE,
                        issue = EditableInventoryItemIssue.LIBRARY_READ_ONLY,
                    ),
                ),
            )
            throw GestureAuthoringValidationException(
                error = GestureAuthoringError.LIBRARY_GESTURE_READ_ONLY,
                message = msg,
                itemName = resolved.name,
            )
        }
        if (!resolved.canModify) {
            throw GestureAuthoringValidationException(
                error = GestureAuthoringError.NO_MODIFY_PERMISSION,
                message = "You do not have modify permission for \"${resolved.name}\".",
                itemName = resolved.name,
            )
        }
        val cap = session._capabilities.value["UpdateGestureAgentInventory"]?.takeIf { it.isNotBlank() }
            ?: throw GestureAuthoringIoException(
                error = GestureAuthoringError.CAPABILITY_UNAVAILABLE,
                message = "This region does not advertise UpdateGestureAgentInventory.",
            )
        val expectedDirGen = session.assetDiskCache?.dirGeneration()
        val reqBody = Llsd.toXml(mapOf("item_id" to resolved.id))
        val step1 = session.http.post(
            cap,
            reqBody.toByteArray(),
            "application/llsd+xml",
            mapOf("Accept" to "application/llsd+xml"),
            30_000,
        )
        if (!step1.ok) {
            throw GestureAuthoringIoException(
                error = GestureAuthoringError.UPDATE_REQUEST_HTTP_ERROR,
                message = "Gesture update request failed (HTTP ${step1.status}).",
                httpStatus = step1.status,
            )
        }
        val m1 = Llsd.parseXml(step1.body).asLlsdMap()
            ?: throw GestureAuthoringIoException(
                error = GestureAuthoringError.MALFORMED_UPDATE_RESPONSE,
                message = "Malformed UpdateGestureAgentInventory response.",
            )
        val uploader = m1["uploader"]?.toString()
        if (uploader.isNullOrBlank()) {
            val serverDetail = m1["error"].asLlsdMap()?.get("message")?.toString()
                ?: m1["state"]?.toString()
            throw GestureAuthoringIoException(
                error = GestureAuthoringError.UPLOAD_DENIED_BY_REGION,
                message = serverDetail ?: "Gesture upload denied by region.",
                detail = serverDetail,
            )
        }
        val payload = GestureEngine.serializeAsset(asset)
        val step2 = session.http.post(
            uploader,
            payload,
            "application/octet-stream",
            mapOf("Accept" to "application/llsd+xml"),
            45_000,
        )
        if (!step2.ok) {
            throw GestureAuthoringIoException(
                error = GestureAuthoringError.UPLOAD_HTTP_ERROR,
                message = "Gesture upload failed (HTTP ${step2.status}).",
                httpStatus = step2.status,
            )
        }
        val m2 = Llsd.parseXml(step2.body).asLlsdMap().orEmpty()
        val state = m2["state"]?.toString()
        if (state != null && state != "complete") {
            val serverDetail = m2["error"].asLlsdMap()?.get("message")?.toString()
            throw GestureAuthoringIoException(
                error = GestureAuthoringError.SAVE_FAILED_STATE,
                message = serverDetail ?: "Gesture save failed ($state).",
                detail = serverDetail ?: state,
            )
        }
        val newAssetId = m2["new_asset"] as? UUID
        val normalizedAsset = GestureEngine.parseAsset(payload) ?: asset
        if (newAssetId != null) {
            withContext(Dispatchers.IO) {
                session.assetDiskCache?.put("gesture_$newAssetId", payload, expectedDirGeneration = expectedDirGen)
            }
            session.updateInventoryState { st, _ ->
                val list = st.items[resolved.parentId] ?: return@updateInventoryState st
                st.copy(
                    items = st.items + (
                        resolved.parentId to list.map { cur ->
                            if (cur.id == resolved.id) cur.copy(assetId = newAssetId).withRecomputedCrc32() else cur
                        }
                        ),
                )
            }
        }
        session._activeGestures.update { list ->
            if (list.none { it.itemId == resolved.id }) {
                list
            } else {
                list.map { existing ->
                    if (existing.itemId == resolved.id) {
                        existing.copy(
                            assetId = newAssetId ?: existing.assetId,
                            name = resolved.name.ifBlank { normalizedAsset.trigger.ifBlank { existing.name } },
                            trigger = normalizedAsset.trigger,
                            replaceWith = normalizedAsset.replaceWith,
                            steps = normalizedAsset.steps,
                            loaded = true,
                            key = normalizedAsset.key,
                            mask = normalizedAsset.mask,
                        )
                    } else {
                        existing
                    }
                }
            }
        }
        return newAssetId
    }

    suspend fun createGestureAsync(
        folderId: UUID,
        name: String,
        asset: GestureAsset = GestureAsset(),
        description: String = "",
        activate: Boolean = false,
    ): InventoryItem {
        session.requireConnected()
        if (session._inventory.value.isLibraryFolder(folderId)) {
            val msg = "Cannot create gestures inside the Library."
            val _ = session._notices.tryEmit(
                ViewerNotice.Error(
                    text = msg,
                    typedReason = SessionNoticeReason.CannotCreateInLibrary(InventoryCreationKind.GESTURE),
                ),
            )
            throw GestureAuthoringValidationException(
                error = GestureAuthoringError.LIBRARY_FOLDER_READ_ONLY,
                message = msg,
            )
        }
        val cleanName = name.trim().ifBlank { "New Gesture" }.take(63)
        val cleanDesc = description.trim().take(127)
        val finalItem = session.createInventoryItemViaUdp(
            circuit = session.circuit!!,
            folderId = folderId,
            assetType = ViewerSession.AT_GESTURE,
            invType = 20,
            wearableType = 0,
            name = cleanName,
            description = cleanDesc,
            recordSyntheticItemId = true,
            rejectNullItemId = false,
        ) ?: throw GestureAuthoringIoException(
            error = GestureAuthoringError.CREATE_TIMEOUT,
            message = "Timed out waiting for simulator to create gesture \"$cleanName\". Please try again.",
            itemName = cleanName,
        )
        val newAsset = saveGestureAsset(finalItem, asset)
        val savedItem = if (newAsset != null) finalItem.copy(assetId = newAsset).withRecomputedCrc32() else finalItem
        if (activate) {
            activateGesture(savedItem)
            val normalizedAsset = GestureEngine.parseAsset(GestureEngine.serializeAsset(asset)) ?: asset
            session._activeGestures.update { list ->
                list.map { existing ->
                    if (existing.itemId == savedItem.id) {
                        existing.copy(
                            assetId = savedItem.assetId ?: existing.assetId,
                            name = savedItem.name.ifBlank { normalizedAsset.trigger.ifBlank { existing.name } },
                            trigger = normalizedAsset.trigger,
                            replaceWith = normalizedAsset.replaceWith,
                            steps = normalizedAsset.steps,
                            loaded = true,
                            key = normalizedAsset.key,
                            mask = normalizedAsset.mask,
                        )
                    } else {
                        existing
                    }
                }
            }
        }
        return savedItem
    }

    /**
     * Fetch and parse one gesture, merging it into the active list only if
     * that exact item+asset is still active. The parsed gesture is returned
     * even when it is no longer active: explicit play paths
     * ([playGesture]/[playGestureItem]) deliberately play inactive gestures,
     * while the activation path ignores the return value. Callers must not
     * treat a non-null return as proof the gesture is active.
     */
    private suspend fun loadGestureAsset(itemId: UUID, assetId: UUID, fallbackName: String = ""): ActiveGesture? {
        val updated = fetchAndParseGestureAsset(itemId, assetId, fallbackName) ?: return null
        session._activeGestures.update { list ->
            GestureEngine.mergeLoadedActiveGestures(list, listOf(updated))
        }
        return updated
    }

    private suspend fun loadGestureAssetsBatch(requests: List<PendingGestureFetch>) {
        if (requests.isEmpty()) return
        val claimed = ArrayList<PendingGestureFetch>(requests.size)
        for (req in requests) {
            if (req.assetId == Messages.NULL_UUID) continue
            if (session.gestureFetchInFlight.add(req.itemId)) {
                val _ = claimed.add(req)
            }
        }
        if (claimed.isEmpty()) return
        try {
            val loadedById = coroutineScope {
                val semaphore = Semaphore(ViewerSession.GESTURE_FETCH_CONCURRENCY)
                claimed.map { req ->
                    async {
                        semaphore.withPermit {
                            try {
                                fetchAndParseGestureAsset(req.itemId, req.assetId, req.name)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                null
                            }
                        }
                    }
                }.awaitAll()
                    .filterNotNull()
                    .associateBy { it.itemId }
            }
            if (loadedById.isNotEmpty()) {
                session._activeGestures.update { list ->
                    GestureEngine.mergeLoadedActiveGestures(list, loadedById.values)
                }
            }
        } finally {
            for (req in claimed) {
                val _ = session.gestureFetchInFlight.remove(req.itemId)
            }
        }
    }

    fun activateGesture(item: InventoryItem) {
        session.requireConnected()
        val inv = session._inventory.value
        val resolved = inv.resolveItem(item)
        if (inv.isItemInTrash(item) || inv.isItemInTrash(resolved)) {
            val msg = "Restore \"${item.name}\" from Trash before activating it."
            val _ = session._notices.tryEmit(
                ViewerNotice.Error(
                    text = msg,
                    typedReason = SessionNoticeReason.ItemInTrashBeforeAction(
                        itemName = item.name,
                        action = TrashBlockedAction.ACTIVATE_GESTURE,
                    ),
                ),
            )
            throw IllegalArgumentException(msg)
        }
        val assetId = resolved.assetId ?: return
        session.circuit!!.send(Messages.activateGestures(session.agentId, session.sessionId, listOf(resolved.id to assetId)))
        val claimedFetch = session.gestureFetchInFlight.add(resolved.id)
        session._activeGestures.update { list ->
            if (list.any { it.itemId == resolved.id }) {
                list
            } else {
                list + ActiveGesture(itemId = resolved.id, assetId = assetId, name = resolved.name)
            }
        }
        if (claimedFetch) {
            launchTrackedGestureFetchJob(
                onComplete = { val _ = session.gestureFetchInFlight.remove(resolved.id) },
            ) {
                val _ = loadGestureAsset(resolved.id, assetId, resolved.name)
            }
        }
        if (!inv.isLibraryItem(resolved)) {
            session.appearanceBakeCoordinator.enqueueCofMutationAndSync(triggerSync = false) {
                val _ = session.cofCoordinator.syncAddItems(listOf(resolved))
            }
        }
        session.system("Activated gesture \"${resolved.name}\"")
    }

    fun activateGesturesBatch(items: Collection<InventoryItem>): List<InventoryItem> {
        if (items.isEmpty()) return emptyList()
        session.requireConnected()
        val inv = session._inventory.value
        val seenIds = HashSet<UUID>()
        val validEntries = ArrayList<PendingGestureActivation>(items.size)
        for (item in items) {
            val resolved = inv.resolveItem(item)
            if (inv.isItemInTrash(item) || inv.isItemInTrash(resolved)) continue
            if (resolved.assetType == ViewerSession.AT_LINK) continue
            val assetId = resolved.assetId?.takeUnless { it == Messages.NULL_UUID } ?: continue
            if (!seenIds.add(resolved.id)) continue
            val _ = validEntries.add(
                PendingGestureActivation(
                    originalItem = item,
                    itemId = resolved.id,
                    assetId = assetId,
                    name = resolved.name,
                ),
            )
        }
        if (validEntries.isEmpty()) return emptyList()

        for (chunk in validEntries.chunked(ViewerSession.GESTURE_BATCH_SIZE)) {
            session.circuit!!.send(
                Messages.activateGestures(session.agentId, session.sessionId, chunk.map { it.itemId to it.assetId }),
            )
        }

        session._activeGestures.update { list ->
            val existingIds = list.mapTo(HashSet(list.size)) { it.itemId }
            val additions = validEntries
                .filter { existingIds.add(it.itemId) }
                .map { ActiveGesture(itemId = it.itemId, assetId = it.assetId, name = it.name) }
            if (additions.isEmpty()) list else list + additions
        }

        val toLoad = validEntries
            .filter { entry -> session._activeGestures.value.none { it.itemId == entry.itemId && it.loaded } }
            .map { PendingGestureFetch(it.itemId, it.assetId, it.name) }
        if (toLoad.isNotEmpty()) {
            launchTrackedGestureFetchJob {
                loadGestureAssetsBatch(toLoad)
            }
        }
        return validEntries.map { it.originalItem }
    }

    private fun launchTrackedGestureFetchJob(
        onComplete: () -> Unit = {},
        block: suspend CoroutineScope.() -> Unit,
    ) {
        val job = session.scope.launch(start = CoroutineStart.LAZY, block = block)
        val _ = session.gestureFetchJobs.add(job)
        val _ = job.invokeOnCompletion {
            val _ = session.gestureFetchJobs.remove(job)
            onComplete()
        }
        val _ = job.start()
    }

    fun cancelGestureFetchJobs() {
        val jobs = ArrayList(session.gestureFetchJobs)
        session.gestureFetchJobs.clear()
        jobs.forEach { it.cancel() }
    }

    fun deactivateGesture(itemId: UUID) {
        session.requireConnected()
        val invBefore = session._inventory.value
        val initialResolvedTargetId = invBefore.findItem(itemId)?.let { invBefore.linkTargetId(it) }
        val deactivateId = initialResolvedTargetId?.takeUnless { it == Messages.NULL_UUID } ?: itemId
        session.circuit!!.send(Messages.deactivateGestures(session.agentId, session.sessionId, listOf(deactivateId)))
        session._activeGestures.update { list ->
            list.filterNot { it.itemId == itemId || it.itemId == deactivateId }
        }
        session.appearanceBakeCoordinator.enqueueCofMutationAndSync(triggerSync = false) {
            val cofId = session.currentOutfitFolderId() ?: return@enqueueCofMutationAndSync
            val inv = session._inventory.value
            val currentResolvedTargetId = inv.findItem(itemId)?.let { inv.linkTargetId(it) }
            val targetOrLinkIds = buildSet {
                if (itemId != Messages.NULL_UUID) add(itemId)
                if (initialResolvedTargetId != null && initialResolvedTargetId != Messages.NULL_UUID) {
                    add(initialResolvedTargetId)
                }
                if (currentResolvedTargetId != null && currentResolvedTargetId != Messages.NULL_UUID) {
                    add(currentResolvedTargetId)
                }
            }
            if (targetOrLinkIds.isNotEmpty()) {
                val _ = session.cofCoordinator.removeLinksMatching(cofId, targetOrLinkIds)
            }
        }
    }

    fun deactivateGesturesBatch(itemIds: Collection<UUID>) {
        val uniqueIds = itemIds
            .asSequence()
            .filter { it != Messages.NULL_UUID }
            .distinct()
            .toList()
        if (uniqueIds.isEmpty()) return
        session.requireConnected()
        for (chunk in uniqueIds.chunked(ViewerSession.GESTURE_BATCH_SIZE)) {
            session.circuit!!.send(Messages.deactivateGestures(session.agentId, session.sessionId, chunk))
        }
        val removedSet = uniqueIds.toSet()
        session._activeGestures.update { list -> list.filterNot { it.itemId in removedSet } }
    }

    private fun emitGesturesDisabledNotice() {
        val _ = session._notices.tryEmit(
            ViewerNotice.Info(
                text = "Gestures are currently disabled. Enable them in Gestures to play.",
                typedReason = SessionNoticeReason.GesturesDisabled,
            ),
        )
    }

    fun playGesture(gesture: ActiveGesture) {
        if (!session.areGesturesEnabled()) {
            emitGesturesDisabledNotice()
            return
        }
        session.requireConnected()
        val _ = session.scope.launch {
            val resolved = if (gesture.loaded) {
                gesture
            } else {
                loadGestureAsset(gesture.itemId, gesture.assetId, gesture.name) ?: gesture
            }
            executeGestureSteps(resolved)
        }
    }

    fun playGestureItem(item: InventoryItem) {
        if (!session.areGesturesEnabled()) {
            emitGesturesDisabledNotice()
            return
        }
        session.requireConnected()
        val inv = session._inventory.value
        val resolved = inv.resolveItem(item)
        if (inv.isItemInTrash(item) || inv.isItemInTrash(resolved)) {
            val msg = "Restore \"${item.name}\" from Trash before playing it."
            val _ = session._notices.tryEmit(
                ViewerNotice.Error(
                    text = msg,
                    typedReason = SessionNoticeReason.ItemInTrashBeforeAction(
                        itemName = item.name,
                        action = TrashBlockedAction.PLAY_GESTURE,
                    ),
                ),
            )
            throw IllegalArgumentException(msg)
        }
        val assetId = resolved.assetId ?: return
        val existing = session._activeGestures.value.firstOrNull { it.itemId == resolved.id && it.loaded }
        if (existing != null) {
            val _ = session.scope.launch { executeGestureSteps(existing) }
        } else {
            val _ = session.scope.launch {
                val loaded = loadGestureAsset(resolved.id, assetId, resolved.name)
                if (loaded != null) {
                    executeGestureSteps(loaded)
                } else {
                    session.system("Could not load gesture \"${resolved.name}\"")
                }
            }
        }
    }

    suspend fun executeGestureSteps(
        gesture: ActiveGesture,
        localOnly: Boolean = false,
        onLocalChat: ((String) -> Unit)? = null,
        onLocalSound: ((UUID) -> Unit)? = null,
        onStopLocalPreview: (() -> Unit)? = null,
    ) {
        if (localOnly) {
            executeLocalGesturePreview(
                gesture = gesture,
                onLocalChat = onLocalChat,
                onLocalSound = onLocalSound,
                onStopLocalPreview = onStopLocalPreview,
            )
            return
        }
        if (session._state.value != ConnectionState.CONNECTED || session.circuit == null) return
        val maxWaitMs = (GestureEngine.MAX_WAIT_SECONDS * 1000f).toLong()
        val startedAnimations = LinkedHashSet<UUID>()
        try {
            for (step in gesture.steps) {
                if (session._state.value != ConnectionState.CONNECTED) break
                when (step) {
                    is GestureStep.Animation -> {
                        val circuit = session.circuit ?: break
                        if (step.assetId != UUID(0L, 0L)) {
                            circuit.send(Messages.agentAnimation(session.agentId, session.sessionId, step.assetId, start = !step.stop))
                            if (step.stop) {
                                val _ = startedAnimations.remove(step.assetId)
                            } else {
                                val _ = startedAnimations.add(step.assetId)
                            }
                        }
                    }

                    is GestureStep.Sound -> {
                        val circuit = session.circuit ?: break
                        if (step.assetId != UUID(0L, 0L)) {
                            val here = session._agentPosition.value ?: Vec3(128f, 128f, 30f)
                            val regionHandle = session._region.value?.handle ?: 0L
                            circuit.send(
                                Messages.soundTrigger(
                                    step.assetId,
                                    session.agentId,
                                    session.agentId,
                                    UUID(0L, 0L),
                                    regionHandle,
                                    here,
                                    1.0f,
                                ),
                            )
                        }
                    }

                    is GestureStep.Chat -> {
                        val circuit = session.circuit ?: break
                        val parsed = LocalChatCommandParser.parse(step.text)
                        if (parsed != null && session.rlva.canSendChat(parsed.channel)) {
                            circuit.send(
                                Messages.chatFromViewer(
                                    session.agentId,
                                    session.sessionId,
                                    parsed.message,
                                    parsed.chatType,
                                    parsed.channel,
                                ),
                            )
                        }
                    }

                    is GestureStep.Wait -> {
                        if (session.circuit == null) break
                        val delayMs = if (step.waitForTime && step.waitSeconds.isFinite() && step.waitSeconds > 0f) {
                            (step.waitSeconds * 1000f).toLong().coerceIn(0L, maxWaitMs)
                        } else {
                            0L
                        }
                        val animsToWait = if (step.waitForAnimations && startedAnimations.isNotEmpty()) {
                            startedAnimations.toSet()
                        } else {
                            emptySet()
                        }
                        if (delayMs > 0L || animsToWait.isNotEmpty()) {
                            if (!awaitGestureWait(delayMs, animsToWait)) break
                        }
                        if (animsToWait.isNotEmpty()) {
                            val _ = startedAnimations.removeAll(animsToWait)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            val circuit = session.circuit
            if (circuit != null && startedAnimations.isNotEmpty() && session._state.value == ConnectionState.CONNECTED) {
                withContext(NonCancellable) {
                    for (animId in startedAnimations) {
                        circuit.send(Messages.agentAnimation(session.agentId, session.sessionId, animId, start = false))
                    }
                }
            }
            throw e
        }
    }

    private suspend fun executeLocalGesturePreview(
        gesture: ActiveGesture,
        onLocalChat: ((String) -> Unit)?,
        onLocalSound: ((UUID) -> Unit)?,
        onStopLocalPreview: (() -> Unit)?,
    ) {
        try {
            for (step in gesture.steps) {
                when (step) {
                    is GestureStep.Animation -> {
                        // Local preview skips live AgentAnimation packets.
                    }

                    is GestureStep.Sound -> {
                        if (step.assetId != UUID(0L, 0L)) {
                            onLocalSound?.invoke(step.assetId)
                        }
                    }

                    is GestureStep.Chat -> {
                        val parsed = LocalChatCommandParser.parse(step.text)
                        val rendered = parsed?.message ?: step.text.trim()
                        if (rendered.isNotEmpty()) {
                            onLocalChat?.invoke(rendered)
                            session.system("[Gesture Preview] $rendered")
                        }
                    }

                    is GestureStep.Wait -> {
                        val delayMs = if (step.waitForTime && step.waitSeconds > 0f) {
                            (step.waitSeconds * 1000f).toLong().coerceAtMost(15_000L)
                        } else {
                            0L
                        }
                        if (delayMs > 0L) {
                            delay(delayMs)
                        }
                    }
                }
            }
        } finally {
            onStopLocalPreview?.invoke()
        }
    }

    private suspend fun awaitGestureWait(delayMs: Long, animsToWait: Set<UUID>): Boolean {
        if (session._state.value != ConnectionState.CONNECTED) return false
        coroutineScope {
            val waitJob = launch {
                if (delayMs > 0L && animsToWait.isNotEmpty()) {
                    coroutineScope {
                        val timeJob = launch { delay(delayMs) }
                        val animJob = launch { awaitGestureAnimations(animsToWait) }
                        timeJob.join()
                        animJob.join()
                    }
                } else if (delayMs > 0L) {
                    delay(delayMs)
                } else if (animsToWait.isNotEmpty()) {
                    awaitGestureAnimations(animsToWait)
                }
            }
            val disconnectJob = launch {
                val _ = session._state.first { it != ConnectionState.CONNECTED }
                waitJob.cancel()
            }
            try {
                waitJob.join()
            } finally {
                disconnectJob.cancel()
            }
        }
        return session._state.value == ConnectionState.CONNECTED
    }

    private suspend fun awaitGestureAnimations(animsToWait: Set<UUID>) {
        val totalTimeoutMs = session.gestureAnimWaitTimeoutMs.coerceAtLeast(0L)
        if (totalTimeoutMs == 0L) return
        val startAckTimeoutMs = session.gestureAnimStartAckTimeoutMs.coerceIn(0L, totalTimeoutMs)
        val _ = withTimeoutOrNull(totalTimeoutMs) {
            val started = withTimeoutOrNull(startAckTimeoutMs) {
                session._selfActiveAnimations.first { active -> animsToWait.any { it in active } }
            }
            if (started != null) {
                val _ = session._selfActiveAnimations.first { active -> animsToWait.none { it in active } }
            }
        }
    }
}
