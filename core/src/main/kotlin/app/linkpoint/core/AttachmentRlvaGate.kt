package app.linkpoint.core

import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.tools.RlvaEngine
import java.util.UUID

/**
 * Unified RLVa attachment policy gate for [ViewerSession].
 *
 * Resolves all object identity aliases (`fullId`, `attachItemId`, inventory `itemId`, COF link
 * targets, and linkset root/child prims via [SceneStore]) and attachment point aliases via
 * [WornAttachmentTracker] without performing any network round-trips.
 *
 * Preserves the opt-in guarantee: when [RlvaEngine.enabled] is `false`, every gate returns
 * [Decision.Allowed] immediately with zero scene or inventory traversal.
 */
internal class AttachmentRlvaGate(
    private val rlva: RlvaEngine,
    private val wornAttachmentTracker: WornAttachmentTracker,
    private val scene: SceneStore,
    private val selfIdProvider: () -> UUID?,
    private val inventoryProvider: () -> InventoryState,
    private val attachedItemIdsProvider: () -> Set<UUID>,
    private val objectNameProvider: (UUID) -> String? = { null },
    private val expandAttachmentItemIds: (Set<UUID>) -> Set<UUID> = { it },
) {
    sealed class Decision {
        data object Allowed : Decision()
        data class Blocked(
            val reason: String,
            val typedReason: SessionNoticeReason,
        ) : Decision()

        val isAllowed: Boolean get() = this is Allowed
    }

    /**
     * Evaluate whether attaching (or replacing when [add] is `false`) an object at [attachmentPt]
     * is permitted by RLVa (`@addattach`, `@attach:<point>`, `@defaultwear`, `@remattach`,
     * `@detach:<point>`, and per-object `@detach=n` self-locks on displaced attachments).
     *
     * When [ignoreGlobalAddAttach] is `true`, global manual `@addattach=n` and `@defaultwear=n`
     * locks are bypassed while per-point `@addattach:<point>=n` and `@attach:<point>=n` locks
     * remain enforced.
     */
    fun canAttach(
        attachmentPt: Int,
        add: Boolean,
        excludeItemIds: Set<UUID> = emptySet(),
        ignoreGlobalRemAttach: Boolean = false,
        ignoreGlobalAddAttach: Boolean = false,
    ): Decision {
        if (!rlva.enabled) return Decision.Allowed
        val basePt = attachmentPt and ATTACHMENT_POINT_MASK
        if (basePt == 0 && !ignoreGlobalAddAttach && !rlva.canDefaultWear()) {
            return Decision.Blocked(
                reason = "Attaching to default point is restricted by RLVa",
                typedReason = SessionNoticeReason.RlvaAttachDefaultPointRestricted,
            )
        }
        val canonicalPoint = if (basePt > 0) WornAttachmentTracker.canonicalNameForPointId(basePt).orEmpty() else ""
        val candidates = if (basePt > 0) {
            WornAttachmentTracker.rlvaCandidateNames(canonicalPoint, basePt)
        } else {
            emptyList()
        }
        if (!ignoreGlobalAddAttach && !rlva.canAddAttach()) {
            return Decision.Blocked(
                reason = "Attaching objects is restricted by RLVa",
                typedReason = SessionNoticeReason.RlvaAttachObjectsRestricted,
            )
        }
        if (candidates.any { !rlva.canAddAttachPoint(it) }) {
            val label = canonicalPoint.ifEmpty { "attachment point #$basePt" }
            return Decision.Blocked(
                reason = "Attaching to $label is restricted by RLVa",
                typedReason = SessionNoticeReason.RlvaAttachPointRestricted(label),
            )
        }
        if (!add) {
            if (!ignoreGlobalRemAttach && !rlva.canRemoveAttach()) {
                return Decision.Blocked(
                    reason = "Replacing attachments is restricted by RLVa",
                    typedReason = SessionNoticeReason.RlvaReplaceAttachmentsRestricted,
                )
            }
            val expandedExclude = expandAttachmentItemIds(excludeItemIds)
            if (basePt > 0) {
                if (candidates.any { !rlva.canDetachPoint(it) }) {
                    val label = canonicalPoint.ifEmpty { "attachment point #$basePt" }
                    return Decision.Blocked(
                        reason = "Replacing attachment on $label is restricted by RLVa",
                        typedReason = SessionNoticeReason.RlvaReplaceAttachmentOnPointRestricted(label),
                    )
                }
                val displacedIds = wornAttachmentTracker.itemIdsAtPoint(basePt, scene, selfIdProvider())
                for (displacedId in displacedIds) {
                    if (displacedId in expandedExclude) continue
                    val objectIds = collectObjectIdsForItem(displacedId, displacedId, includeNameFallback = false)
                    if (rlva.isAnyObjectDetachLocked(objectIds)) {
                        val label = canonicalPoint.ifEmpty { "attachment point #$basePt" }
                        return Decision.Blocked(
                            reason = "Replacing locked attachment on $label is restricted by RLVa",
                            typedReason = SessionNoticeReason.RlvaReplaceLockedAttachmentOnPointRestricted(label),
                        )
                    }
                }
                val selfLocalId = selfIdProvider()?.let { scene.findByFullId(it)?.localId }
                if (selfLocalId != null) {
                    val allRoots = selfAttachmentRoots(selfLocalId)
                    for (root in allRoots) {
                        if (root.attachmentPoint != basePt) continue
                        val rootIds = collectObjectIdsForSceneRoot(root)
                        if (rootIds.any { it in expandedExclude }) continue
                        if (rlva.isAnyObjectDetachLocked(rootIds)) {
                            val label = canonicalPoint.ifEmpty { "attachment point #$basePt" }
                            return Decision.Blocked(
                                reason = "Replacing locked attachment on $label is restricted by RLVa",
                                typedReason = SessionNoticeReason.RlvaReplaceLockedAttachmentOnPointRestricted(label),
                            )
                        }
                    }
                }
            } else {
                // Default-point (0) replace: target point cannot be resolved locally.
                // Block if any worn attachment holds a self-lock or point lock that could be displaced.
                if (hasUnresolvableReplaceLock(expandedExclude)) {
                    return Decision.Blocked(
                        reason = "Replacing at default point is restricted by RLVa",
                        typedReason = SessionNoticeReason.RlvaReplaceDefaultPointRestricted,
                    )
                }
            }
        }
        return Decision.Allowed
    }

    /**
     * Evaluate whether attaching (or replacing when [add] is `false`) an inventory attachment item
     * identified by [itemId] / [targetId] at [attachmentPt] is permitted by RLVa.
     *
     * When the requested [attachmentPt] masks to `0`, resolves any known attachment point from
     * [WornAttachmentTracker] and live [SceneStore] roots before evaluating `@defaultwear=n`,
     * per-point `@addattach:<point>=n` / `@attach:<point>=n`, per-point `@detach:<point>=n`,
     * and displaced-item locks. Excludes the target item's own identity aliases from displaced-item
     * replace checks.
     */
    fun canAttachInventoryItem(
        itemId: UUID,
        targetId: UUID,
        attachmentPt: Int = 0,
        add: Boolean,
        excludeItemIds: Set<UUID> = emptySet(),
        ignoreGlobalRemAttach: Boolean = false,
    ): Decision {
        if (!rlva.enabled) return Decision.Allowed
        val seedIds = listOf(targetId, itemId)
        val itemAliases = collectObjectIdsForItems(seedIds, includeNameFallback = false)
        val effectiveExclude = if (excludeItemIds.isEmpty()) itemAliases else itemAliases + excludeItemIds
        val basePt = attachmentPt and ATTACHMENT_POINT_MASK
        val resolvedPt = if (basePt > 0) {
            basePt
        } else {
            resolveKnownPointIdForItems(seedIds, itemAliases) ?: 0
        }
        return canAttach(
            attachmentPt = resolvedPt,
            add = add,
            excludeItemIds = effectiveExclude,
            ignoreGlobalRemAttach = ignoreGlobalRemAttach,
        )
    }

    /**
     * Evaluate whether attaching (or replacing when [add] is `false`) a rezzed world object
     * identified by [localId] / [worldObj] at [attachmentPt] is permitted by RLVa.
     *
     * When the requested [attachmentPt] masks to `0`, resolves any known attachment point from
     * [SimObject.attachmentPoint], [WornAttachmentTracker], and live [SceneStore] roots before
     * evaluating locks. Excludes the object's own identity aliases from displaced-item replace checks.
     */
    fun canAttachWorldObject(
        localId: Long,
        worldObj: SimObject? = null,
        attachmentPt: Int = 0,
        add: Boolean,
        ignoreGlobalRemAttach: Boolean = false,
    ): Decision {
        if (!rlva.enabled) return Decision.Allowed
        val obj = worldObj ?: scene.get(localId)
        val root = obj?.let { scene.attachmentRoot(it) } ?: obj
        val objectIds = collectObjectIdsForSceneObject(obj, root)
        val basePt = attachmentPt and ATTACHMENT_POINT_MASK
        val resolvedPt = if (basePt > 0) {
            basePt
        } else {
            val selfId = selfIdProvider()
            root?.attachmentPoint?.takeIf { it > 0 }
                ?: obj?.attachmentPoint?.takeIf { it > 0 }
                ?: root?.attachItemId?.let { wornAttachmentTracker.resolvePointId(it, scene, selfId) }?.takeIf { it > 0 }
                ?: obj?.attachItemId?.let { wornAttachmentTracker.resolvePointId(it, scene, selfId) }?.takeIf { it > 0 }
                ?: resolveKnownPointIdForItems(emptyList(), objectIds)
                ?: 0
        }
        return canAttach(
            attachmentPt = resolvedPt,
            add = add,
            excludeItemIds = objectIds,
            ignoreGlobalRemAttach = ignoreGlobalRemAttach,
        )
    }

    /**
     * Evaluate whether detaching an attachment identified by inventory [itemId] / [targetId] is
     * permitted by global `@remattach=n` (unless [ignoreGlobalRemAttach] is true), per-object
     * `@detach=n` self-locks, and per-point `@remattach:<point>=n` / `@detach:<point>=n` locks.
     */
    fun canDetachInventoryItem(
        itemId: UUID,
        targetId: UUID,
        rawPointName: String = "",
        ignoreGlobalRemAttach: Boolean = false,
    ): Decision {
        if (!rlva.enabled) return Decision.Allowed
        if (!ignoreGlobalRemAttach && !rlva.canRemoveAttach()) {
            return Decision.Blocked(
                reason = "Detaching is restricted by RLVa",
                typedReason = SessionNoticeReason.RlvaDetachRestricted,
            )
        }
        val objectIds = collectObjectIdsForItem(itemId, targetId, includeNameFallback = false)
        if (rlva.isAnyObjectDetachLocked(objectIds)) {
            return Decision.Blocked(
                reason = "Detaching this locked attachment is restricted by RLVa",
                typedReason = SessionNoticeReason.RlvaDetachLockedAttachmentRestricted,
            )
        }
        val selfId = selfIdProvider()
        val resolvedPointId =
            wornAttachmentTracker.resolvePointId(targetId, scene, selfId)
                ?: wornAttachmentTracker.resolvePointId(itemId, scene, selfId)
                ?: findLiveAttachmentPointId(objectIds)
        val effectivePointName = rawPointName.trim().ifEmpty {
            resolvedPointId?.let(WornAttachmentTracker::canonicalNameForPointId).orEmpty()
        }
        val candidates = WornAttachmentTracker.rlvaCandidateNames(effectivePointName, resolvedPointId)
        if (candidates.any { !rlva.canDetachPoint(it) }) {
            val normalizedPoint = WornAttachmentTracker.normalizePointName(effectivePointName)
            return if (normalizedPoint.isNotEmpty()) {
                Decision.Blocked(
                    reason = "Detaching from $normalizedPoint is restricted by RLVa",
                    typedReason = SessionNoticeReason.RlvaDetachPointRestricted(normalizedPoint),
                )
            } else {
                Decision.Blocked(
                    reason = "Detaching is restricted by RLVa",
                    typedReason = SessionNoticeReason.RlvaDetachRestricted,
                )
            }
        }
        return Decision.Allowed
    }

    /**
     * Evaluate whether detaching a scene attachment by [localId] (resolving linkset children to
     * their attachment root) is permitted by global `@remattach=n`, per-object `@detach=n`
     * self-locks, and per-point `@remattach:<point>=n` / `@detach:<point>=n` locks.
     */
    fun canDetachSceneObject(
        localId: Long,
        rawPointName: String = "",
    ): Decision {
        if (!rlva.enabled) return Decision.Allowed
        if (!rlva.canRemoveAttach()) {
            return Decision.Blocked(
                reason = "Detaching is restricted by RLVa",
                typedReason = SessionNoticeReason.RlvaDetachRestricted,
            )
        }
        val obj = scene.get(localId)
        val root = obj?.let { scene.attachmentRoot(it) } ?: obj
        val objectIds = collectObjectIdsForSceneObject(obj, root)
        if (rlva.isAnyObjectDetachLocked(objectIds)) {
            return Decision.Blocked(
                reason = "Detaching this locked attachment is restricted by RLVa",
                typedReason = SessionNoticeReason.RlvaDetachLockedAttachmentRestricted,
            )
        }
        val selfId = selfIdProvider()
        val resolvedPointId =
            root?.attachmentPoint?.takeIf { it > 0 }
                ?: obj?.attachmentPoint?.takeIf { it > 0 }
                ?: root?.attachItemId?.let { wornAttachmentTracker.resolvePointId(it, scene, selfId) }
                ?: obj?.attachItemId?.let { wornAttachmentTracker.resolvePointId(it, scene, selfId) }
        val effectivePointName = rawPointName.trim().ifEmpty {
            resolvedPointId?.let(WornAttachmentTracker::canonicalNameForPointId).orEmpty()
        }
        val candidates = WornAttachmentTracker.rlvaCandidateNames(effectivePointName, resolvedPointId)
        if (candidates.any { !rlva.canDetachPoint(it) }) {
            val normalizedPoint = WornAttachmentTracker.normalizePointName(effectivePointName)
            return if (normalizedPoint.isNotEmpty()) {
                Decision.Blocked(
                    reason = "Detaching from $normalizedPoint is restricted by RLVa",
                    typedReason = SessionNoticeReason.RlvaDetachPointRestricted(normalizedPoint),
                )
            } else {
                Decision.Blocked(
                    reason = "Detaching is restricted by RLVa",
                    typedReason = SessionNoticeReason.RlvaDetachRestricted,
                )
            }
        }
        return Decision.Allowed
    }

    /**
     * Early-abort check for `detachAllAttachmentsResult`: aborts only on global `@remattach=n`,
     * never on per-object `@detach=n` self-locks.
     */
    fun canDetachAllGlobal(): Decision {
        if (!rlva.enabled) return Decision.Allowed
        return if (rlva.canRemoveAttach()) {
            Decision.Allowed
        } else {
            Decision.Blocked(
                reason = "Detaching is restricted by RLVa",
                typedReason = SessionNoticeReason.RlvaDetachRestricted,
            )
        }
    }

    /**
     * Evaluate whether `#RLV` forced attach of an attachment item in [folderPath] identified by
     * [itemIds] is permitted. Resolves any known attachment point internally before enforcing
     * folder locks, per-point `@addattach:<point>` / `@attach:<point>`, and item/point locks on
     * replace while allowing scripted `#RLV` actions under global manual `@addattach=n`,
     * `@defaultwear=n`, and `@remattach=n`.
     */
    fun canAttachSharedItem(
        folderPath: String,
        itemIds: Collection<UUID>,
        replaceExisting: Boolean,
    ): Decision {
        if (!rlva.enabled) return Decision.Allowed
        if (!rlva.canAttachSharedFolder(folderPath)) {
            return Decision.Blocked(
                reason = "Attaching from #RLV/$folderPath is restricted by RLVa",
                typedReason = SessionNoticeReason.RlvaAttachSharedFolderRestricted(folderPath),
            )
        }
        val objectIds = collectObjectIdsForItems(itemIds, includeNameFallback = false)
        val resolvedPt = resolveKnownPointIdForItems(itemIds, objectIds) ?: 0
        return canAttach(
            attachmentPt = resolvedPt,
            add = !replaceExisting,
            excludeItemIds = objectIds,
            ignoreGlobalRemAttach = true,
            ignoreGlobalAddAttach = true,
        )
    }

    /**
     * Evaluate whether `#RLV` forced detach of an attachment item in [folderPath] is permitted.
     * Enforces folder locks (`@sharedunwear`, `@detach:<folder>`), per-object `@detach=n`
     * self-locks, and per-point `@remattach:<point>=n` / `@detach:<point>=n` locks while allowing
     * scripted `#RLV` detach under global manual `@remattach=n`.
     */
    fun canDetachSharedItem(
        folderPath: String,
        itemId: UUID,
        targetId: UUID,
    ): Decision {
        if (!rlva.enabled) return Decision.Allowed
        if (!rlva.canDetachSharedFolder(folderPath)) {
            return Decision.Blocked(
                reason = "Detaching from #RLV/$folderPath is restricted by RLVa",
                typedReason = SessionNoticeReason.RlvaDetachSharedFolderRestricted(folderPath),
            )
        }
        return canDetachInventoryItem(
            itemId = itemId,
            targetId = targetId,
            rawPointName = "",
            ignoreGlobalRemAttach = true,
        )
    }

    /**
     * Collect all object identity aliases associated with inventory [itemId] / [targetId]
     * (expanded COF link IDs, live `SimObject` matched by `attachItemId` or `fullId`, linkset
     * root/child prims, and optional object-properties name match fallback).
     */
    fun collectObjectIdsForItem(
        itemId: UUID,
        targetId: UUID,
        includeNameFallback: Boolean = false,
    ): Set<UUID> = collectObjectIdsForItems(listOf(targetId, itemId), includeNameFallback = includeNameFallback)

    private fun collectObjectIdsForItems(
        itemIds: Collection<UUID>,
        includeNameFallback: Boolean = false,
    ): Set<UUID> {
        val seedIds = LinkedHashSet<UUID>()
        seedIds.addAll(itemIds)
        if (seedIds.isEmpty()) return emptySet()
        val out = LinkedHashSet<UUID>()
        out.addAll(seedIds)
        out.addAll(expandAttachmentItemIds(seedIds))

        val selfLocalId = selfIdProvider()?.let { scene.findByFullId(it)?.localId }
        val matchedRoots = LinkedHashSet<Long>()

        fun addSceneObject(obj: SimObject) {
            obj.fullId?.let { out += it }
            obj.attachItemId?.let { out += it }
            val root = scene.attachmentRoot(obj) ?: obj
            root.fullId?.let { out += it }
            root.attachItemId?.let { out += it }
            matchedRoots += root.localId
        }

        for (id in seedIds) {
            scene.findByAttachItemId(id, ownerLocalId = selfLocalId)?.let(::addSceneObject)
            scene.findByFullId(id)?.let(::addSceneObject)
        }

        if (selfLocalId != null) {
            val inv = if (includeNameFallback) inventoryProvider() else null
            val itemName = if (inv != null) {
                seedIds.firstNotNullOfOrNull { id -> inv.findItem(id)?.name?.takeIf { it.isNotBlank() } }
            } else {
                null
            }
            val attachedObjs = scene.bodyAttachmentsOf(selfLocalId) + scene.wornHudCandidates(selfLocalId).flatMap(scene::members)
            for (obj in attachedObjs) {
                val fullId = obj.fullId
                val attachItemId = obj.attachItemId
                val rootLocalId = (scene.attachmentRoot(obj) ?: obj).localId
                val idMatches =
                    (attachItemId != null && attachItemId in out) ||
                        (fullId != null && fullId in out) ||
                        rootLocalId in matchedRoots
                val nameMatches =
                    includeNameFallback &&
                        itemName != null &&
                        fullId != null &&
                        objectNameProvider(fullId)?.equals(itemName, ignoreCase = true) == true
                if (idMatches || nameMatches) {
                    addSceneObject(obj)
                }
            }
            // Second pass to capture any sibling child prims whose root was added in the first pass.
            if (matchedRoots.isNotEmpty()) {
                for (obj in attachedObjs) {
                    val rootLocalId = (scene.attachmentRoot(obj) ?: obj).localId
                    if (rootLocalId in matchedRoots) {
                        obj.fullId?.let { out += it }
                        obj.attachItemId?.let { out += it }
                    }
                }
            }
        }
        return out
    }

    private fun resolveKnownPointIdForItems(
        itemIds: Collection<UUID>,
        objectIds: Set<UUID>,
    ): Int? {
        val selfId = selfIdProvider()
        for (id in itemIds) {
            wornAttachmentTracker.resolvePointId(id, scene, selfId)?.takeIf { it > 0 }?.let { return it }
        }
        for (id in objectIds) {
            if (id in itemIds) continue
            wornAttachmentTracker.resolvePointId(id, scene, selfId)?.takeIf { it > 0 }?.let { return it }
        }
        return findLiveAttachmentPointId(objectIds)
    }

    /** Collect all object identity aliases for a scene object and its attachment linkset. */
    fun collectObjectIdsForSceneObject(
        obj: SimObject?,
        root: SimObject?,
    ): Set<UUID> {
        val out = LinkedHashSet<UUID>()
        obj?.fullId?.let { out += it }
        obj?.attachItemId?.let { out += it }
        root?.fullId?.let { out += it }
        root?.attachItemId?.let { out += it }
        val attachItemId = root?.attachItemId ?: obj?.attachItemId
        if (attachItemId != null) {
            out.addAll(expandAttachmentItemIds(setOf(attachItemId)))
        }
        val targetRoot = root ?: obj
        if (targetRoot != null) {
            out.addAll(collectObjectIdsForSceneRoot(targetRoot))
        }
        return out
    }

    /** Release all RLVa restrictions owned by any identity alias of a detached item. */
    fun releaseDetachedItem(
        itemId: UUID,
        targetId: UUID,
        sceneObj: SimObject? = null,
        rootObj: SimObject? = null,
    ) {
        val ids = LinkedHashSet<UUID>()
        ids.addAll(collectObjectIdsForItem(itemId, targetId, includeNameFallback = true))
        if (sceneObj != null || rootObj != null) {
            ids.addAll(collectObjectIdsForSceneObject(sceneObj, rootObj))
        }
        for (id in ids) {
            rlva.releaseObject(id)
        }
    }

    /** Release all RLVa restrictions owned by any identity alias of a detached scene object. */
    fun releaseDetachedSceneObject(
        obj: SimObject?,
        root: SimObject?,
    ) {
        val ids = collectObjectIdsForSceneObject(obj, root)
        for (id in ids) {
            rlva.releaseObject(id)
        }
    }

    private fun hasUnresolvableReplaceLock(excludedIds: Set<UUID>): Boolean {
        val selfLockedIds = rlva.selfDetachLockedObjectIds()
        if (selfLockedIds.any { it !in excludedIds }) {
            return true
        }
        val selfId = selfIdProvider()
        val selfLocalId = selfId?.let { scene.findByFullId(it)?.localId }
        var hasUnknownPointWornAttachment = false
        val seenItemIds = HashSet<UUID>()

        if (selfLocalId != null) {
            for (root in selfAttachmentRoots(selfLocalId)) {
                val rootIds = collectObjectIdsForSceneRoot(root)
                if (rootIds.any { it in excludedIds }) continue
                root.attachItemId?.let { seenItemIds += it }
                if (rlva.isAnyObjectDetachLocked(rootIds)) return true
                val pt = root.attachmentPoint
                if (pt > 0) {
                    val candidates = WornAttachmentTracker.rlvaCandidateNames("", pt)
                    if (candidates.any { !rlva.canDetachPoint(it) }) return true
                } else {
                    hasUnknownPointWornAttachment = true
                }
            }
        }

        for (attachedId in attachedItemIdsProvider()) {
            if (attachedId in excludedIds || attachedId in seenItemIds) continue
            val ids = collectObjectIdsForItem(attachedId, attachedId, includeNameFallback = false)
            if (ids.any { it in excludedIds }) continue
            if (rlva.isAnyObjectDetachLocked(ids)) return true
            val pt = wornAttachmentTracker.resolvePointId(attachedId, scene, selfId)
            if (pt != null && pt > 0) {
                val candidates = WornAttachmentTracker.rlvaCandidateNames("", pt)
                if (candidates.any { !rlva.canDetachPoint(it) }) return true
            } else {
                hasUnknownPointWornAttachment = true
            }
        }

        if (hasUnknownPointWornAttachment && rlva.hasAnyPointDetachLock(WornAttachmentTracker::isKnownPointName)) {
            return true
        }
        return false
    }

    private fun selfAttachmentRoots(selfLocalId: Long): List<SimObject> {
        val out = ArrayList<SimObject>()
        val seen = HashSet<Long>()
        for (hud in scene.wornHudCandidates(selfLocalId)) {
            if (hud.parentId == selfLocalId && seen.add(hud.localId)) {
                out += hud
            }
        }
        for (obj in scene.bodyAttachmentsOf(selfLocalId)) {
            if (obj.parentId == selfLocalId && obj.attachmentPoint > 0 && seen.add(obj.localId)) {
                out += obj
            }
        }
        return out
    }

    private fun collectObjectIdsForSceneRoot(
        root: SimObject,
    ): Set<UUID> {
        if (root.isAvatar) return emptySet()
        val out = LinkedHashSet<UUID>()
        for (obj in scene.members(root)) {
            obj.fullId?.let { out += it }
            obj.attachItemId?.let {
                out += it
                out.addAll(expandAttachmentItemIds(setOf(it)))
            }
        }
        return out
    }

    private fun findLiveAttachmentPointId(objectIds: Set<UUID>): Int? {
        val selfLocalId = selfIdProvider()?.let { scene.findByFullId(it)?.localId }
        for (id in objectIds) {
            val obj = scene.findByAttachItemId(id, ownerLocalId = selfLocalId) ?: scene.findByFullId(id) ?: continue
            val root = scene.attachmentRoot(obj) ?: obj
            if (root.attachmentPoint > 0) return root.attachmentPoint
            if (obj.attachmentPoint > 0) return obj.attachmentPoint
        }
        return null
    }

    companion object {
        private const val ATTACHMENT_POINT_MASK = 0x7F
    }
}
