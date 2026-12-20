package app.linkpoint.core

import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Single write coordinator for local avatar attachment state in [ViewerSession].
 *
 * Wraps `attachedItemIds`, [WornAttachmentTracker], pending unknown-point batch attachments,
 * optimistic COF tracking sets, and region-transition reconciliation epochs so all local
 * attach, detach, replace, batch outfit, RLVa, and simulator lifecycle handlers mutate
 * attachment state through one consistent path.
 */
internal class AttachmentStateReconciler(
    internal val tracker: WornAttachmentTracker = WornAttachmentTracker(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val optimisticCofDedupWindowMs: Long = DEFAULT_OPTIMISTIC_COF_DEDUP_WINDOW_MS,
    private val worldAttachMatchWindowMs: Long = DEFAULT_WORLD_ATTACH_MATCH_WINDOW_MS,
    private val onBeforePublishTransitionPrune: (Set<UUID>) -> Unit = {},
) {
    private data class PendingWorldAttach(
        val localId: Long,
        val fullId: UUID?,
        val requestedAtMs: Long,
    )

    private data class RegionTransitionState(
        val epoch: Long,
        val startedAtMs: Long,
        val priorWornIds: Set<UUID>,
        val priorHudIds: Set<UUID>,
        val priorObjectIdsByItemId: Map<UUID, Set<UUID>>,
        val priorItemIdsByObjectId: Map<UUID, UUID>,
        val priorUnmappedAttachedFullIds: Set<UUID>,
        val confirmedItemIds: MutableSet<UUID> = LinkedHashSet(),
        val confirmedFullIds: MutableSet<UUID> = LinkedHashSet(),
        val pendingAppearanceFullIds: MutableSet<UUID> = LinkedHashSet(),
        val attachedDuringTransition: MutableSet<UUID> = LinkedHashSet(),
        val detachedDuringTransition: MutableSet<UUID> = LinkedHashSet(),
        var appearanceAttachmentsReceived: Boolean = false,
    )

    data class BatchAttachPlan<T>(
        val itemsToRez: List<T>,
        val alreadyWornItems: List<T>,
    )

    data class TransitionReconcileResult(
        val completed: Boolean = false,
        val prunedItemIds: Set<UUID> = emptySet(),
        val rlvaReleaseIds: Set<UUID> = emptySet(),
    )

    private val attachedItemIds = ConcurrentHashMap.newKeySet<UUID>()
    private val pendingUnknownPointItemIds = ConcurrentHashMap.newKeySet<UUID>()
    private val _wornAttachmentIds = MutableStateFlow<Set<UUID>>(emptySet())
    private val _pendingUnknownPointIds = MutableStateFlow<Set<UUID>>(emptySet())

    /** Reactive set of inventory item IDs attached during this session. */
    val wornAttachmentIds: StateFlow<Set<UUID>> = _wornAttachmentIds

    /** Reactive set of batch/default-point items awaiting simulator point confirmation. */
    val pendingUnknownPointIds: StateFlow<Set<UUID>> = _pendingUnknownPointIds

    private val pendingWorldAttaches = CopyOnWriteArrayList<PendingWorldAttach>()
    private val pendingOptimisticCofAdds = ConcurrentHashMap.newKeySet<UUID>()
    private val recentOptimisticCofRemovals = ConcurrentHashMap<UUID, Long>()
    private val recentOptimisticDetaches = ConcurrentHashMap<UUID, Long>()

    private val transitionLock = Any()
    private var transitionEpoch: Long = 0L
    private var activeTransition: RegionTransitionState? = null
    private val _regionTransitionActive = MutableStateFlow(false)

    /** Reactive indicator of whether a region-transition attachment reconciliation window is currently active. */
    val regionTransitionActive: StateFlow<Boolean> = _regionTransitionActive

    fun syncWornAttachmentIds() {
        _wornAttachmentIds.value = attachedItemIds.toSet()
        _pendingUnknownPointIds.value = pendingUnknownPointItemIds.toSet()
    }

    private fun syncPendingUnknownPointIds() {
        _pendingUnknownPointIds.value = pendingUnknownPointItemIds.toSet()
    }

    /** Current immutable snapshot of tracked worn attachment item IDs. */
    fun snapshotAttachedItemIds(): Set<UUID> = attachedItemIds.toSet()

    /** Current immutable snapshot of batch/default-point items awaiting simulator point confirmation. */
    fun snapshotPendingUnknownPointItemIds(): Set<UUID> = pendingUnknownPointItemIds.toSet()

    /** Current region transition epoch counter (monotonically increasing per region switch). */
    fun currentTransitionEpoch(): Long = synchronized(transitionLock) { transitionEpoch }

    /** Whether a region-transition attachment reconciliation window is currently active. */
    fun hasActiveRegionTransition(): Boolean = synchronized(transitionLock) { activeTransition != null }

    /** Resolve the numeric attachment point (`1..55`) for [itemId] via live scene or fallback tracker. */
    fun resolvePointId(
        itemId: UUID,
        scene: SceneStore,
        selfId: UUID?,
    ): Int? = tracker.resolvePointId(itemId, scene, selfId)

    /** Resolve the canonical lowercase RLVa attachment point name for [itemId], or null if unknown. */
    fun resolvePointName(
        itemId: UUID,
        scene: SceneStore,
        selfId: UUID?,
    ): String? = tracker.resolvePointName(itemId, scene, selfId)

    /**
     * Resolve a known attachment point (`1..55`) for any of [itemIds] from live scene objects
     * or [WornAttachmentTracker]. Used for default-point replacements (`attachmentPt == 0 && !add`).
     */
    fun resolveKnownPointId(
        itemIds: Collection<UUID>,
        scene: SceneStore,
        selfId: UUID?,
    ): Int? {
        for (id in itemIds) {
            val pt = tracker.resolvePointId(id, scene, selfId)
            if (pt != null && pt > 0) return pt
        }
        return null
    }

    /** Return all attachment item IDs currently worn on [pointId] (`1..55`) for our own avatar. */
    fun itemIdsAtPoint(
        pointId: Int,
        scene: SceneStore,
        selfId: UUID?,
    ): Set<UUID> = tracker.itemIdsAtPoint(pointId, scene, selfId)

    /**
     * Record a local attach or replace request (inventory attach, RLVa shared attach, etc.).
     *
     * When [attachmentPt] masks (`and 0x7F`) to a positive point ID, records fallback points in
     * [WornAttachmentTracker] and clears any pending unknown-point state. When the masked point
     * is `0` (default point), registers [itemIds] in [pendingUnknownPointItemIds] until simulator
     * object updates or `AvatarAppearance` confirm the real point.
     */
    fun recordAttach(
        itemIds: Collection<UUID>,
        attachmentPt: Int,
        replacedIds: Set<UUID> = emptySet(),
        optimisticCofAddItemId: UUID? = null,
        recordReplacedOptimisticCofRemoval: Boolean = true,
    ) {
        if (replacedIds.isNotEmpty()) {
            attachedItemIds.removeAll(replacedIds)
            pendingUnknownPointItemIds.removeAll(replacedIds)
            for (replacedId in replacedIds) {
                tracker.removeFallback(replacedId)
                pendingOptimisticCofAdds.remove(replacedId)
                if (recordReplacedOptimisticCofRemoval) {
                    recordOptimisticCofRemoval(replacedId)
                }
            }
            synchronized(transitionLock) {
                val transition = activeTransition
                if (transition != null) {
                    transition.attachedDuringTransition.removeAll(replacedIds)
                    transition.detachedDuringTransition.addAll(replacedIds)
                    transition.pendingAppearanceFullIds.removeAll(replacedIds)
                }
            }
        }
        val basePt = attachmentPt and ATTACHMENT_POINT_MASK
        for (id in itemIds) {
            if (id == Messages.NULL_UUID) continue
            recentOptimisticCofRemovals.remove(id)
            recentOptimisticDetaches.remove(id)
            attachedItemIds.add(id)
            if (basePt > 0) {
                pendingUnknownPointItemIds.remove(id)
                tracker.recordFallback(id, basePt)
            } else {
                pendingUnknownPointItemIds.add(id)
            }
        }
        synchronized(transitionLock) {
            val transition = activeTransition
            if (transition != null) {
                for (id in itemIds) {
                    if (id != Messages.NULL_UUID) {
                        transition.attachedDuringTransition.add(id)
                        transition.detachedDuringTransition.remove(id)
                    }
                }
            }
        }
        if (optimisticCofAddItemId != null && optimisticCofAddItemId != Messages.NULL_UUID) {
            pendingOptimisticCofAdds.add(optimisticCofAddItemId)
        }
        syncWornAttachmentIds()
    }

    /**
     * Partition [candidates] into unworn items to rez and already-worn items to preserve,
     * deduplicating repeated target IDs within the same batch request.
     *
     * Treats a target ID as already worn only when it matches a live non-temporary self-attachment
     * in [scene] or an active entry in [attachedItemIds] (never consulting Current Outfit Folder links).
     */
    fun <T> planBatchAttach(
        candidates: List<T>,
        scene: SceneStore,
        selfId: UUID?,
        targetIdOf: (T) -> UUID,
        resolveTargetId: (UUID) -> UUID = { it },
    ): BatchAttachPlan<T> {
        if (candidates.isEmpty()) {
            return BatchAttachPlan(itemsToRez = emptyList(), alreadyWornItems = emptyList())
        }
        val wornTargetIds = HashSet<UUID>()
        for (attachedId in attachedItemIds) {
            if (attachedId == Messages.NULL_UUID) continue
            wornTargetIds += attachedId
            val resolved = resolveTargetId(attachedId)
            if (resolved != Messages.NULL_UUID) {
                wornTargetIds += resolved
            }
        }
        val selfLocalId = selfId?.let { scene.findByFullId(it)?.localId }
        if (selfLocalId != null) {
            for (root in collectSelfAttachmentRoots(scene, selfLocalId)) {
                if (root.isTemporaryOnRez) continue
                val attachItemId = root.attachItemId?.takeUnless { it == Messages.NULL_UUID } ?: continue
                wornTargetIds += attachItemId
                val resolved = resolveTargetId(attachItemId)
                if (resolved != Messages.NULL_UUID) {
                    wornTargetIds += resolved
                }
            }
        }
        val seenUnwornTargets = HashSet<UUID>()
        val seenWornTargets = HashSet<UUID>()
        val itemsToRez = ArrayList<T>(candidates.size)
        val alreadyWornItems = ArrayList<T>()
        for (candidate in candidates) {
            val targetId = targetIdOf(candidate)
            if (targetId == Messages.NULL_UUID) continue
            if (targetId in wornTargetIds) {
                if (seenWornTargets.add(targetId)) {
                    alreadyWornItems += candidate
                }
            } else if (seenUnwornTargets.add(targetId)) {
                itemsToRez += candidate
            }
        }
        return BatchAttachPlan(
            itemsToRez = itemsToRez,
            alreadyWornItems = alreadyWornItems,
        )
    }

    /**
     * Record a batch outfit attach (e.g. `RezMultipleAttachmentsFromInv` with `ATTACHMENT_ADD_FLAG`).
     * Registers [itemIds] as worn and tracks unknown-point confirmation only for items that do not
     * already have a known attachment point in [WornAttachmentTracker] or the live non-temporary [scene].
     */
    fun recordBatchPendingAttach(
        itemIds: Collection<UUID>,
        scene: SceneStore? = null,
        selfId: UUID? = null,
        resolveTargetId: (UUID) -> UUID = { it },
        optimisticCofAddItemIds: Collection<UUID> = emptyList(),
    ) {
        if (itemIds.isEmpty() && optimisticCofAddItemIds.isEmpty()) return
        for (id in itemIds) {
            if (id == Messages.NULL_UUID) continue
            recentOptimisticCofRemovals.remove(id)
            recentOptimisticDetaches.remove(id)
            attachedItemIds.add(id)
            val targetId = resolveTargetId(id).takeUnless { it == Messages.NULL_UUID } ?: id
            val hasKnownPoint = hasKnownAttachmentPoint(id, scene, selfId) ||
                (targetId != id && hasKnownAttachmentPoint(targetId, scene, selfId))
            if (hasKnownPoint) {
                pendingUnknownPointItemIds.remove(id)
            } else {
                pendingUnknownPointItemIds.add(id)
            }
        }
        synchronized(transitionLock) {
            val transition = activeTransition
            if (transition != null) {
                for (id in itemIds) {
                    if (id != Messages.NULL_UUID) {
                        transition.attachedDuringTransition.add(id)
                        transition.detachedDuringTransition.remove(id)
                    }
                }
            }
        }
        for (id in optimisticCofAddItemIds) {
            if (id != Messages.NULL_UUID) {
                pendingOptimisticCofAdds.add(id)
            }
        }
        syncWornAttachmentIds()
    }

    private fun hasKnownAttachmentPoint(
        itemId: UUID,
        scene: SceneStore?,
        selfId: UUID?,
    ): Boolean {
        val fallbackPt = tracker.fallbackPointId(itemId)
        if (fallbackPt != null && fallbackPt > 0) return true
        if (scene == null) return false
        val myLocalId = selfId?.let { scene.findByFullId(it)?.localId }
        val obj = scene.findByAttachItemId(itemId, ownerLocalId = myLocalId) ?: return false
        if (obj.isTemporaryOnRez || obj.attachmentPoint <= 0) return false
        val parentObj = if (obj.parentId != 0L) scene.get(obj.parentId) else null
        val belongsToOtherAvatar =
            parentObj != null &&
                parentObj.isAvatar &&
                myLocalId != null &&
                parentObj.localId != myLocalId
        return !belongsToOtherAvatar
    }

    /** Record a local detach (inventory detach, scene detach, detach-all, or RLVa shared detach). */
    fun recordDetach(
        idsToClear: Collection<UUID>,
        recordOptimisticCofRemoval: Boolean,
    ) {
        if (idsToClear.isEmpty()) return
        val clearSet = idsToClear.toSet()
        attachedItemIds.removeAll(clearSet)
        pendingUnknownPointItemIds.removeAll(clearSet)
        val now = clock()
        for (id in clearSet) {
            tracker.removeFallback(id)
            pendingOptimisticCofAdds.remove(id)
            recentOptimisticDetaches[id] = now
            if (recordOptimisticCofRemoval) {
                recordOptimisticCofRemoval(id)
            }
        }
        synchronized(transitionLock) {
            val transition = activeTransition
            if (transition != null) {
                transition.attachedDuringTransition.removeAll(clearSet)
                transition.detachedDuringTransition.addAll(clearSet)
                transition.pendingAppearanceFullIds.removeAll(clearSet)
            }
        }
        syncWornAttachmentIds()
    }

    /** Record an outgoing `ObjectAttach` for a rezzed world object and clean up any displaced items. */
    fun recordWorldAttach(
        localId: Long,
        fullId: UUID?,
        replacedIds: Set<UUID> = emptySet(),
    ) {
        pendingWorldAttaches.add(
            PendingWorldAttach(
                localId = localId,
                fullId = fullId,
                requestedAtMs = clock(),
            ),
        )
        if (replacedIds.isNotEmpty()) {
            recordDetach(replacedIds, recordOptimisticCofRemoval = true)
        }
    }

    fun consumePendingWorldAttach(localId: Long, fullId: UUID?): Boolean {
        if (pendingWorldAttaches.isEmpty()) return false
        val now = clock()
        val expired = pendingWorldAttaches.filter { now - it.requestedAtMs > worldAttachMatchWindowMs }
        if (expired.isNotEmpty()) pendingWorldAttaches.removeAll(expired.toSet())
        val exact = pendingWorldAttaches.firstOrNull {
            it.localId == localId || (fullId != null && it.fullId == fullId)
        } ?: return false
        return pendingWorldAttaches.remove(exact)
    }

    fun markPendingOptimisticCofAdd(itemId: UUID) {
        pendingOptimisticCofAdds.add(itemId)
    }

    fun clearPendingOptimisticCofAdd(itemId: UUID) {
        pendingOptimisticCofAdds.remove(itemId)
    }

    fun clearPendingOptimisticCofAdds(itemIds: Collection<UUID>) {
        for (id in itemIds) {
            pendingOptimisticCofAdds.remove(id)
        }
    }

    fun isPendingOptimisticCofAdd(itemId: UUID): Boolean = itemId in pendingOptimisticCofAdds

    fun recordOptimisticCofRemoval(itemId: UUID) {
        recentOptimisticCofRemovals[itemId] = clock()
    }

    fun consumeOptimisticCofRemoval(itemId: UUID): Boolean {
        val ts = recentOptimisticCofRemovals.remove(itemId) ?: return false
        return clock() - ts <= optimisticCofDedupWindowMs
    }

    /** Non-consuming check for whether [id] was recently detached locally while awaiting simulator `KillObject`. */
    fun isRecentlyDetached(id: UUID): Boolean {
        val ts = recentOptimisticDetaches[id] ?: return false
        if (clock() - ts <= optimisticCofDedupWindowMs) return true
        val _ = recentOptimisticDetaches.remove(id, ts)
        return false
    }

    /**
     * Reconcile a simulator-driven [SceneStore.AttachmentLifecycleEvent.Attached] event for the local avatar.
     * Promotes any pending unknown-point item once the simulator reports its concrete [attachmentPoint].
     */
    fun onSimulatorAttached(
        attachItemId: UUID,
        fullId: UUID?,
        attachmentPoint: Int,
        expandIds: (Set<UUID>) -> Set<UUID>,
    ) {
        if (attachItemId == Messages.NULL_UUID) return
        recentOptimisticCofRemovals.remove(attachItemId)
        recentOptimisticDetaches.remove(attachItemId)
        if (fullId != null) {
            recentOptimisticDetaches.remove(fullId)
        }
        val changed = attachedItemIds.add(attachItemId)
        val basePt = attachmentPoint and ATTACHMENT_POINT_MASK
        val expanded = expandIds(setOf(attachItemId))
        var pendingChanged = false
        if (basePt > 0) {
            pendingChanged = pendingUnknownPointItemIds.removeAll(expanded)
            tracker.recordFallback(attachItemId, basePt)
        }
        synchronized(transitionLock) {
            val transition = activeTransition
            if (transition != null) {
                transition.confirmedItemIds.addAll(expanded)
                transition.detachedDuringTransition.removeAll(expanded)
                if (fullId != null) {
                    transition.confirmedFullIds.add(fullId)
                    transition.pendingAppearanceFullIds.remove(fullId)
                }
            }
        }
        if (changed) {
            syncWornAttachmentIds()
        } else if (pendingChanged) {
            syncPendingUnknownPointIds()
        }
    }

    /** Reconcile a simulator-driven [SceneStore.AttachmentLifecycleEvent.Detached] event for the local avatar. */
    fun onSimulatorDetached(idsToClear: Set<UUID>) {
        if (idsToClear.isEmpty()) return
        val changed = attachedItemIds.removeAll(idsToClear)
        val pendingChanged = pendingUnknownPointItemIds.removeAll(idsToClear)
        for (id in idsToClear) {
            tracker.removeFallback(id)
            pendingOptimisticCofAdds.remove(id)
        }
        synchronized(transitionLock) {
            val transition = activeTransition
            if (transition != null) {
                transition.attachedDuringTransition.removeAll(idsToClear)
                transition.detachedDuringTransition.addAll(idsToClear)
                transition.pendingAppearanceFullIds.removeAll(idsToClear)
            }
        }
        if (changed) {
            syncWornAttachmentIds()
        } else if (pendingChanged) {
            syncPendingUnknownPointIds()
        }
    }

    /**
     * Start a new region-transition reconciliation epoch before [SceneStore.clear].
     * Snapshots prior worn item IDs and scene object UUIDs (so lost attachments can release
     * RLVa restrictions after reconciliation) and clears stale optimistic COF entries.
     */
    fun beginRegionTransition(
        scene: SceneStore,
        selfId: UUID?,
        expandIds: (Set<UUID>) -> Set<UUID>,
    ): Long {
        pendingOptimisticCofAdds.clear()
        recentOptimisticCofRemovals.clear()
        recentOptimisticDetaches.clear()
        pendingWorldAttaches.clear()

        val priorWorn = LinkedHashSet<UUID>(attachedItemIds)
        val priorHuds = LinkedHashSet<UUID>()
        val objectIdsByItem = LinkedHashMap<UUID, MutableSet<UUID>>()
        val unmappedFullIds = LinkedHashSet<UUID>()

        val selfLocalId = selfId?.let { scene.findByFullId(it)?.localId }
        if (selfLocalId != null) {
            val attachedRoots = collectSelfAttachmentRoots(scene, selfLocalId)
            for (root in attachedRoots) {
                val subtreeIds = collectSubtreeFullIds(scene, root)
                if (root.isTemporaryOnRez) {
                    unmappedFullIds.addAll(subtreeIds)
                    root.attachItemId?.takeUnless { it == Messages.NULL_UUID }?.let { unmappedFullIds.add(it) }
                    continue
                }
                val attachItemId = root.attachItemId?.takeUnless { it == Messages.NULL_UUID }
                if (attachItemId != null) {
                    val expanded = expandIds(setOf(attachItemId))
                    priorWorn.addAll(expanded)
                    if (AttachmentPoint.isHud(root.attachmentPoint)) {
                        priorHuds.addAll(expanded)
                    }
                    for (id in expanded) {
                        val bucket = objectIdsByItem.getOrPut(id) { LinkedHashSet() }
                        bucket.addAll(subtreeIds)
                    }
                } else {
                    unmappedFullIds.addAll(subtreeIds)
                }
            }
        }

        for (itemId in priorWorn) {
            if (itemId in priorHuds) continue
            val pointId = tracker.resolvePointId(itemId, scene, selfId)
            if (pointId != null && AttachmentPoint.isHud(pointId)) {
                priorHuds.addAll(expandIds(setOf(itemId)))
            }
        }

        val itemIdsByObject = LinkedHashMap<UUID, UUID>()
        for ((itemId, objIds) in objectIdsByItem) {
            for (objId in objIds) {
                if (objId !in itemIdsByObject) {
                    itemIdsByObject[objId] = itemId
                }
            }
        }

        return synchronized(transitionLock) {
            val nextEpoch = ++transitionEpoch
            activeTransition = RegionTransitionState(
                epoch = nextEpoch,
                startedAtMs = clock(),
                priorWornIds = priorWorn,
                priorHudIds = priorHuds,
                priorObjectIdsByItemId = objectIdsByItem.mapValues { (_, v) -> v.toSet() },
                priorItemIdsByObjectId = itemIdsByObject,
                priorUnmappedAttachedFullIds = unmappedFullIds,
            )
            _regionTransitionActive.value = true
            nextEpoch
        }
    }

    /**
     * Consume the local avatar's authoritative `Incoming.AvatarAppearance.attachments` list.
     * Updates worn trackers and, if a region transition is active and all pending appearance
     * objects and prior HUDs are resolved, completes reconciliation and prunes unconfirmed items.
     */
    fun onAvatarAppearanceAttachments(
        attachments: List<Pair<UUID, Int>>,
        scene: SceneStore,
        selfId: UUID?,
        expandIds: (Set<UUID>) -> Set<UUID>,
    ): TransitionReconcileResult {
        var wornChanged = false
        val confirmedIds = LinkedHashSet<UUID>()
        val confirmedFulls = LinkedHashSet<UUID>()
        val resolvedFulls = LinkedHashSet<UUID>()
        val pendingFulls = LinkedHashSet<UUID>()
        val selfLocalId = selfId?.let { scene.findByFullId(it)?.localId }
        val (priorWornIds, priorItemIdsByObjectId) = synchronized(transitionLock) {
            val t = activeTransition
            if (t != null) t.priorWornIds to t.priorItemIdsByObjectId else emptySet<UUID>() to emptyMap()
        }

        for ((rawId, rawPoint) in attachments) {
            if (rawId == Messages.NULL_UUID) continue
            val liveByFull = scene.findByFullId(rawId)
            val liveObj = liveByFull ?: selfLocalId?.let { scene.findByAttachItemId(rawId, ownerLocalId = it) }
            if (liveObj?.isTemporaryOnRez == true) {
                confirmedFulls.add(rawId)
                resolvedFulls.add(rawId)
                liveObj.fullId?.let {
                    confirmedFulls.add(it)
                    resolvedFulls.add(it)
                }
                liveObj.attachItemId?.takeUnless { it == Messages.NULL_UUID }?.let {
                    confirmedFulls.add(it)
                    resolvedFulls.add(it)
                }
                continue
            }
            val resolvedItemId = liveByFull?.attachItemId?.takeUnless { it == Messages.NULL_UUID }
                ?: priorItemIdsByObjectId[rawId]
                ?: rawId.takeIf {
                    it in attachedItemIds ||
                        it in priorWornIds ||
                        scene.findByAttachItemId(it, ownerLocalId = selfLocalId) != null
                }
            confirmedFulls.add(rawId)
            liveByFull?.fullId?.let { confirmedFulls.add(it) }

            if (resolvedItemId == null) {
                pendingFulls.add(rawId)
                continue
            }

            val expanded = expandIds(setOf(resolvedItemId))
            confirmedIds.addAll(expanded)
            resolvedFulls.add(rawId)
            liveByFull?.fullId?.let { resolvedFulls.add(it) }

            if (attachedItemIds.add(resolvedItemId)) {
                wornChanged = true
            }
            var pendingChanged = false
            val basePt = rawPoint and ATTACHMENT_POINT_MASK
            if (basePt > 0) {
                pendingChanged = pendingUnknownPointItemIds.removeAll(expanded)
                tracker.recordFallback(resolvedItemId, basePt)
            }
            if (pendingChanged) {
                syncPendingUnknownPointIds()
            }
        }
        if (wornChanged) {
            syncWornAttachmentIds()
        }

        val readyToComplete = synchronized(transitionLock) {
            val transition = activeTransition ?: return TransitionReconcileResult(completed = false)
            transition.confirmedItemIds.addAll(confirmedIds)
            transition.confirmedFullIds.addAll(confirmedFulls)
            transition.pendingAppearanceFullIds.removeAll(resolvedFulls)
            transition.pendingAppearanceFullIds.addAll(pendingFulls)
            transition.appearanceAttachmentsReceived = true
            if (selfLocalId != null) {
                harvestLiveSelfAttachments(scene, selfLocalId, expandIds, transition)
            }
            if (isReadyToFinalizeEarly(transition, selfLocalId, expandIds)) {
                activeTransition = null
                _regionTransitionActive.value = false
                transition
            } else {
                null
            }
        } ?: return TransitionReconcileResult(completed = false)

        return finalizeTransition(readyToComplete, scene, selfLocalId, expandIds)
    }

    /**
     * Notify the reconciler that scene objects for the local avatar have been observed in the
     * current region. Completes an active region transition once `AvatarAppearance` has arrived
     * and all pending appearance objects and prior HUDs are confirmed or detached.
     */
    fun onSceneObjectsObserved(
        scene: SceneStore,
        selfId: UUID?,
        expandIds: (Set<UUID>) -> Set<UUID>,
    ): TransitionReconcileResult {
        val selfLocalId = selfId?.let { scene.findByFullId(it)?.localId } ?: return TransitionReconcileResult(completed = false)
        val readyToComplete = synchronized(transitionLock) {
            val transition = activeTransition ?: return TransitionReconcileResult(completed = false)
            harvestLiveSelfAttachments(scene, selfLocalId, expandIds, transition)
            if (isReadyToFinalizeEarly(transition, selfLocalId, expandIds)) {
                activeTransition = null
                _regionTransitionActive.value = false
                transition
            } else {
                null
            }
        } ?: return TransitionReconcileResult(completed = false)

        return finalizeTransition(readyToComplete, scene, selfLocalId, expandIds)
    }

    /**
     * Complete an active region transition when the bounded grace window expires for [epoch].
     * Prunes any prior worn attachment not confirmed by the new simulator.
     */
    fun onTransitionGraceTimeout(
        epoch: Long,
        scene: SceneStore,
        selfId: UUID?,
        expandIds: (Set<UUID>) -> Set<UUID>,
    ): TransitionReconcileResult {
        val selfLocalId = selfId?.let { scene.findByFullId(it)?.localId }
        val readyToComplete = synchronized(transitionLock) {
            val transition = activeTransition ?: return TransitionReconcileResult(completed = false)
            if (transition.epoch != epoch) return TransitionReconcileResult(completed = false)
            if (selfLocalId != null) {
                harvestLiveSelfAttachments(scene, selfLocalId, expandIds, transition)
            }
            activeTransition = null
            _regionTransitionActive.value = false
            transition
        }
        return finalizeTransition(readyToComplete, scene, selfLocalId, expandIds)
    }

    /** Clear all tracked attachment, fallback, optimistic COF, and transition state (connect reset / teardown). */
    fun clearAll() {
        attachedItemIds.clear()
        pendingUnknownPointItemIds.clear()
        tracker.clear()
        pendingWorldAttaches.clear()
        pendingOptimisticCofAdds.clear()
        recentOptimisticCofRemovals.clear()
        recentOptimisticDetaches.clear()
        synchronized(transitionLock) {
            activeTransition = null
            _regionTransitionActive.value = false
        }
        syncWornAttachmentIds()
    }

    private fun finalizeTransition(
        transition: RegionTransitionState,
        scene: SceneStore,
        selfLocalId: Long?,
        expandIds: (Set<UUID>) -> Set<UUID>,
    ): TransitionReconcileResult {
        val survivingIds = LinkedHashSet<UUID>()
        survivingIds.addAll(expandIds(transition.confirmedItemIds))
        survivingIds.addAll(expandIds(transition.attachedDuringTransition))

        val survivingFullIds = LinkedHashSet<UUID>(transition.confirmedFullIds)
        if (selfLocalId != null) {
            for (root in collectSelfAttachmentRoots(scene, selfLocalId)) {
                survivingFullIds.addAll(collectSubtreeFullIds(scene, root))
                if (root.isTemporaryOnRez) {
                    root.attachItemId?.takeUnless { it == Messages.NULL_UUID }?.let { survivingFullIds.add(it) }
                    continue
                }
                root.attachItemId?.takeUnless { it == Messages.NULL_UUID }?.let { attachItemId ->
                    survivingIds.addAll(expandIds(setOf(attachItemId)))
                }
            }
        }

        val prunedRaw = transition.priorWornIds.filterNotTo(LinkedHashSet()) { it in survivingIds }
        val prunedExpanded = expandIds(prunedRaw).filterNotTo(LinkedHashSet()) { it in survivingIds }

        val rlvaReleaseIds = LinkedHashSet<UUID>()
        var changed = false
        var pendingChanged = false
        if (prunedExpanded.isNotEmpty()) {
            changed = attachedItemIds.removeAll(prunedExpanded)
            pendingChanged = pendingUnknownPointItemIds.removeAll(prunedExpanded)
            for (id in prunedExpanded) {
                tracker.removeFallback(id)
                pendingOptimisticCofAdds.remove(id)
                rlvaReleaseIds.add(id)
                transition.priorObjectIdsByItemId[id]?.let { objIds ->
                    for (objId in objIds) {
                        if (objId !in survivingFullIds) {
                            rlvaReleaseIds.add(objId)
                        }
                    }
                }
            }
        }

        for (unmappedFullId in transition.priorUnmappedAttachedFullIds) {
            if (unmappedFullId !in survivingFullIds && unmappedFullId !in survivingIds) {
                rlvaReleaseIds.add(unmappedFullId)
            }
        }

        if (rlvaReleaseIds.isNotEmpty()) {
            onBeforePublishTransitionPrune(rlvaReleaseIds)
        }
        if (changed) {
            syncWornAttachmentIds()
        } else if (pendingChanged) {
            syncPendingUnknownPointIds()
        }

        return TransitionReconcileResult(
            completed = true,
            prunedItemIds = prunedExpanded,
            rlvaReleaseIds = rlvaReleaseIds,
        )
    }

    private fun isReadyToFinalizeEarly(
        transition: RegionTransitionState,
        selfLocalId: Long?,
        expandIds: (Set<UUID>) -> Set<UUID>,
    ): Boolean {
        if (!transition.appearanceAttachmentsReceived || selfLocalId == null) return false
        if (transition.pendingAppearanceFullIds.isNotEmpty()) return false
        if (transition.priorHudIds.isEmpty()) return true
        val resolvedHudIds = LinkedHashSet<UUID>()
        resolvedHudIds.addAll(expandIds(transition.confirmedItemIds))
        resolvedHudIds.addAll(expandIds(transition.detachedDuringTransition))
        return transition.priorHudIds.all { it in resolvedHudIds }
    }

    private fun harvestLiveSelfAttachments(
        scene: SceneStore,
        selfLocalId: Long,
        expandIds: (Set<UUID>) -> Set<UUID>,
        transition: RegionTransitionState,
    ) {
        for (root in collectSelfAttachmentRoots(scene, selfLocalId)) {
            val subtreeFullIds = collectSubtreeFullIds(scene, root)
            transition.confirmedFullIds.addAll(subtreeFullIds)
            if (root.isTemporaryOnRez) {
                root.attachItemId?.takeUnless { it == Messages.NULL_UUID }?.let {
                    transition.confirmedFullIds.add(it)
                    transition.pendingAppearanceFullIds.remove(it)
                }
                transition.pendingAppearanceFullIds.removeAll(subtreeFullIds)
                continue
            }
            val attachItemId = root.attachItemId?.takeUnless { it == Messages.NULL_UUID } ?: continue
            transition.confirmedItemIds.addAll(expandIds(setOf(attachItemId)))
            transition.pendingAppearanceFullIds.removeAll(subtreeFullIds)
        }
    }

    private fun collectSelfAttachmentRoots(
        scene: SceneStore,
        selfLocalId: Long,
    ): List<SimObject> {
        val out = ArrayList<SimObject>()
        val seen = HashSet<Long>()
        for (hud in scene.wornHudCandidates(selfLocalId)) {
            if (hud.parentId == selfLocalId && hud.attachmentPoint > 0 && seen.add(hud.localId)) {
                out.add(hud)
            }
        }
        for (obj in scene.bodyAttachmentsOf(selfLocalId)) {
            if (obj.parentId == selfLocalId && obj.attachmentPoint > 0 && seen.add(obj.localId)) {
                out.add(obj)
            }
        }
        return out
    }

    private fun collectSubtreeFullIds(
        scene: SceneStore,
        root: SimObject,
    ): Set<UUID> {
        val out = LinkedHashSet<UUID>()
        for (member in scene.members(root)) {
            member.fullId?.let { out.add(it) }
        }
        return out
    }

    companion object {
        private const val ATTACHMENT_POINT_MASK = 0x7F
        const val DEFAULT_OPTIMISTIC_COF_DEDUP_WINDOW_MS = 10_000L
        const val DEFAULT_WORLD_ATTACH_MATCH_WINDOW_MS = 15_000L
        const val DEFAULT_REGION_TRANSITION_GRACE_MS = 5_000L
    }
}
