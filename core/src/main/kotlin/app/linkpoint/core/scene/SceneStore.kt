package app.linkpoint.core.scene

import app.linkpoint.core.net.Received
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.exp

/**
 * The objects of the current region as the simulator described them. Pure state: it neither
 * draws nor talks to the network. [version] changes whenever the set or any object changes;
 * [structuralVersion] changes only on topology, appearance, media, override, or texture-bearing
 * updates (not texture-free motion updates); [lightVersion] changes only when light-emitting
 * objects, their light/projector properties, or their resolved world transforms change.
 */
class SceneStore(
    private val clockNanos: () -> Long = System::nanoTime,
) {
    /** Immutable per-object dead-reckoning error-smoothing state, updated on packet arrival. */
    private data class MotionState(
        val timestampNanos: Long,
        val posError: Vec3,
        val rotError: Quat,
        val hasPosError: Boolean,
        val hasRotError: Boolean,
    ) {
        val hasError: Boolean get() = hasPosError || hasRotError
    }
    enum class MotionConsumer {
        FILAMENT,
        GLES,
    }

    data class MotionDirtyBatch(
        val localIds: LongArray,
        val overflowed: Boolean,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is MotionDirtyBatch) return false
            return overflowed == other.overflowed && localIds.contentEquals(other.localIds)
        }

        override fun hashCode(): Int = 31 * localIds.contentHashCode() + overflowed.hashCode()

        companion object {
            val EMPTY = MotionDirtyBatch(LongArray(0), overflowed = false)
            val OVERFLOW = MotionDirtyBatch(LongArray(0), overflowed = true)
        }
    }

    private class BoundedMotionQueue(private val maxIds: Int) {
        private val lock = Any()
        private val ids = HashSet<Long>()
        private var overflowed = false

        fun addAll(movedIds: List<Long>) {
            if (movedIds.isEmpty()) return
            synchronized(lock) {
                if (overflowed) return
                for (i in 0 until movedIds.size) {
                    ids.add(movedIds[i])
                    if (ids.size > maxIds) {
                        ids.clear()
                        overflowed = true
                        return
                    }
                }
            }
        }

        fun drain(): MotionDirtyBatch = synchronized(lock) {
            if (overflowed) {
                overflowed = false
                ids.clear()
                return MotionDirtyBatch.OVERFLOW
            }
            if (ids.isEmpty()) return MotionDirtyBatch.EMPTY
            val out = LongArray(ids.size)
            var idx = 0
            for (id in ids) out[idx++] = id
            ids.clear()
            MotionDirtyBatch(out, overflowed = false)
        }

        fun clear() = synchronized(lock) {
            ids.clear()
            overflowed = false
        }
    }

    private data class AttachItemKey(
        val parentLocalId: Long,
        val attachItemId: java.util.UUID,
    )

    private val objects = ConcurrentHashMap<Long, SimObject>()
    private val fullIdToLocalId = ConcurrentHashMap<java.util.UUID, Long>()
    private val attachItemToLocalId = ConcurrentHashMap<AttachItemKey, Long>()
    private val avatarIds = ConcurrentHashMap.newKeySet<Long>()

    @PublishedApi internal val lightIds = ConcurrentHashMap.newKeySet<Long>()

    @PublishedApi internal val reflectionProbeIds = ConcurrentHashMap.newKeySet<Long>()
    private val particleIds = ConcurrentHashMap.newKeySet<Long>()
    private val animeshIds = ConcurrentHashMap.newKeySet<Long>()
    private val soundIds = ConcurrentHashMap.newKeySet<Long>()
    private val hoverTextIds = ConcurrentHashMap.newKeySet<Long>()
    private val childrenByParent = ConcurrentHashMap<Long, MutableSet<Long>>()
    private val worldSpatialIndex = SpatialOctree()
    private val dirtyMediaLocalIds = ConcurrentHashMap.newKeySet<Long>()
    private val dirtyWaterLocalIds = ConcurrentHashMap.newKeySet<Long>()
    private val killedFullIds = ConcurrentHashMap<java.util.UUID, Boolean>()
    private val attachmentLifecycleEvents = ConcurrentLinkedQueue<AttachmentLifecycleEvent>()
    private val motionStates = ConcurrentHashMap<Long, MotionState>()
    private val activeMovingIds = ConcurrentHashMap.newKeySet<Long>()
    private val motionQueues = Array(MotionConsumer.entries.size) { BoundedMotionQueue(MAX_DIRTY_MOTION_IDS) }

    @Volatile var version: Long = 0
        private set

    @Volatile var structuralVersion: Long = 0
        private set

    @Volatile var lightVersion: Long = 0
        private set

    private val _structuralRevision = MutableStateFlow(0L)

    /**
     * Monotonic revision counter incremented non-blockingly whenever scene topology,
     * attachments, textures, media, or PBR material overrides change.
     */
    val structuralRevision: StateFlow<Long> = _structuralRevision.asStateFlow()

    private fun bumpStructuralVersion() {
        structuralVersion++
        _structuralRevision.update { it + 1L }
    }

    val size: Int get() = objects.size
    fun get(localId: Long): SimObject? = objects[localId]

    /**
     * Allocation-free lookup using a pre-boxed [Long] key from a `List<Long>` / `Set<Long>`,
     * avoiding `Long.valueOf` boxing on hot render-loop lookups for `localId`s outside the JVM
     * `-128..127` integer cache.
     */
    @Suppress("UNCHECKED_CAST")
    fun getByBoxedKey(boxedLocalId: Any): SimObject? = (objects as Map<Any, SimObject>)[boxedLocalId]

    fun snapshot(): List<SimObject> = objects.values.toList()

    /** Iterate live scene objects without allocating a snapshot list copy. */
    fun forEachObject(action: (SimObject) -> Unit) {
        for (obj in objects.values) action(obj)
    }

    /** Objects that currently have a sound, without copying the whole scene ($O(\text{sounds})$). */
    fun withSound(): List<SimObject> {
        if (soundIds.isEmpty()) return emptyList()
        val out = ArrayList<SimObject>(soundIds.size)
        for (id in soundIds) {
            val obj = objects[id] ?: continue
            if (obj.sound != null) out += obj
        }
        return out
    }

    /** The object with this full id (e.g. our own avatar), in O(1) without scanning the whole scene. */
    fun findByFullId(id: java.util.UUID): SimObject? {
        val localId = fullIdToLocalId[id] ?: return null
        return objects[localId]?.takeIf { it.fullId == id }
    }

    /**
     * The attached object carrying this inventory [itemId] (`NameValue` `AttachItemID`).
     * When [ownerLocalId] is provided, the lookup is O(1) and scoped to that avatar so
     * attachments worn by other avatars with the same inventory UUID never collide.
     */
    fun findByAttachItemId(
        itemId: java.util.UUID,
        ownerLocalId: Long? = null,
    ): SimObject? {
        if (ownerLocalId != null) {
            val localId = attachItemToLocalId[AttachItemKey(ownerLocalId, itemId)] ?: return null
            return objects[localId]?.takeIf { it.attachItemId == itemId && it.parentId == ownerLocalId }
        }
        for ((key, localId) in attachItemToLocalId) {
            if (key.attachItemId != itemId) continue
            val obj = objects[localId]
            if (obj != null && obj.attachItemId == itemId && obj.parentId == key.parentLocalId) {
                return obj
            }
        }
        return null
    }

    /** Live avatars in the current region ($O(\text{avatars})$). */
    fun avatars(): List<SimObject> = collectBucket(avatarIds)

    /** True when the current region has at least one punctual light emitter. */
    val hasLights: Boolean get() = lightIds.isNotEmpty()

    /** Live punctual light emitters in the current region ($O(\text{lights})$). */
    fun lightObjects(): List<SimObject> = collectBucket(lightIds)

    /** Iterates live punctual light emitters without allocating a snapshot list. */
    inline fun forEachLightObject(action: (SimObject) -> Unit) {
        for (id in lightIds) {
            val obj = get(id) ?: continue
            if (obj.light != null) action(obj)
        }
    }

    /** True when the current region has at least one decoded reflection probe. */
    val hasReflectionProbes: Boolean get() = reflectionProbeIds.isNotEmpty()

    /** Live reflection probe volumes in the current region ($O(\text{probes})$). */
    fun reflectionProbeObjects(): List<SimObject> = collectBucket(reflectionProbeIds)

    /** Iterates live reflection probe objects without allocating a snapshot list. */
    inline fun forEachReflectionProbe(action: (SimObject) -> Unit) {
        for (id in reflectionProbeIds) {
            val obj = get(id) ?: continue
            if (obj.reflectionProbe != null) action(obj)
        }
    }

    /** Live particle emitters in the current region ($O(\text{emitters})$). */
    fun particleObjects(): List<SimObject> = collectBucket(particleIds)

    /** Live rezzed and non-HUD attached Animesh linkset roots ($O(\text{animesh})$). */
    fun animeshObjects(): List<SimObject> = collectBucket(animeshIds)

    /** True when [localId] is an active rezzed or non-HUD attached Animesh linkset root containing at least one mesh prim. */
    fun isIndexedAnimeshRoot(localId: Long): Boolean = animeshIds.contains(localId)

    /** Live non-avatar objects with visible hover text ($O(\text{hoverText})$). */
    fun hoverTextObjects(): List<SimObject> = collectBucket(hoverTextIds)

    /** Direct HUD attachment roots worn by [ownerLocalId] ($O(\text{worn HUDs})$). */
    fun wornHudCandidates(ownerLocalId: Long): List<SimObject> {
        val childIds = childrenByParent[ownerLocalId] ?: return emptyList()
        val out = ArrayList<SimObject>(4)
        for (cid in childIds) {
            val child = objects[cid] ?: continue
            if (AttachmentPoint.isHud(child.attachmentPoint)) out += child
        }
        return out
    }

    /**
     * Returns worn HUD attachment roots whose root or linked child prims currently appear in
     * [AvatarAppearanceState.animationSources] for [avatarFullId]. Non-HUD body attachments and
     * in-world furniture objects are excluded so furniture sit poses are never flagged as HUD AO
     * conflicts.
     */
    fun activeHudAnimationSources(avatarFullId: java.util.UUID?): List<SimObject> {
        if (avatarFullId == null) return emptyList()
        val sources = avatarAppearance(avatarFullId)?.animationSources
        if (sources.isNullOrEmpty()) return emptyList()
        val avatarObj = findByFullId(avatarFullId) ?: return emptyList()
        val hudRoots = wornHudCandidates(avatarObj.localId)
        if (hudRoots.isEmpty()) return emptyList()
        val hudRootsByFullId = HashMap<java.util.UUID, SimObject>(hudRoots.size * 2)
        for (root in hudRoots) {
            root.fullId?.let { hudRootsByFullId[it] = root }
        }
        val matched = LinkedHashMap<Long, SimObject>()
        for (sourceId in sources) {
            val direct = hudRootsByFullId[sourceId]
            if (direct != null) {
                matched[direct.localId] = direct
                continue
            }
            val obj = findByFullId(sourceId) ?: continue
            val root = attachmentRoot(obj) ?: continue
            if (root.parentId == avatarObj.localId && AttachmentPoint.isHud(root.attachmentPoint)) {
                matched[root.localId] = root
            }
        }
        return matched.values.toList()
    }

    /**
     * An in-world (non-attachment, non-self) animation source currently driving an avatar via
     * [AvatarAppearanceState.animationSources]. [simObject] is null when the simulator reported
     * [sourceId] before the corresponding object update arrived in [SceneStore].
     */
    data class WorldAnimationSource(
        val sourceId: java.util.UUID,
        val simObject: SimObject? = null,
    )

    /**
     * Returns non-attachment, in-world animation sources currently present in
     * [AvatarAppearanceState.animationSources] for [avatarFullId]. Excludes `NULL_UUID`,
     * [avatarFullId] itself, worn HUD attachments, and worn body attachments (including linked
     * child prims of attachments) so worn Bento or HUD animations do not suppress unscripted sits.
     * Any non-null UUID not yet cached in [SceneStore] and distinct from [avatarFullId] is
     * included with a null [WorldAnimationSource.simObject] so scripted poseballs are not
     * overridden before object details arrive.
     */
    fun activeWorldAnimationSources(avatarFullId: java.util.UUID?): List<WorldAnimationSource> {
        if (avatarFullId == null) return emptyList()
        val sources = avatarAppearance(avatarFullId)?.animationSources
        if (sources.isNullOrEmpty()) return emptyList()
        val matched = LinkedHashMap<java.util.UUID, WorldAnimationSource>()
        for (sourceId in sources) {
            if (sourceId == app.linkpoint.core.net.Messages.NULL_UUID) continue
            if (sourceId == avatarFullId) continue
            if (matched.containsKey(sourceId)) continue
            val obj = findByFullId(sourceId)
            if (obj == null) {
                matched[sourceId] = WorldAnimationSource(sourceId = sourceId, simObject = null)
                continue
            }
            if (obj.isAvatar) continue
            if (obj.attachmentPoint != 0 || attachmentRoot(obj) != null) continue
            matched[sourceId] = WorldAnimationSource(sourceId = sourceId, simObject = obj)
        }
        return matched.values.toList()
    }

    /**
     * Returns `true` when [avatarFullId] is currently animated by at least one foreign in-world
     * source (neither the avatar itself, `NULL_UUID`, nor any worn HUD or body attachment).
     */
    fun hasForeignSeatAnimationSource(avatarFullId: java.util.UUID?): Boolean = activeWorldAnimationSources(avatarFullId).isNotEmpty()

    /** Non-HUD body attachments (roots and linked child prims) worn by [avatarLocalId] ($O(\text{attachments})$). */
    fun bodyAttachmentsOf(avatarLocalId: Long): List<SimObject> {
        val roots = childrenByParent[avatarLocalId] ?: return emptyList()
        val out = ArrayList<SimObject>(16)
        for (rid in roots) {
            val root = objects[rid] ?: continue
            if (AttachmentPoint.isHud(root.attachmentPoint)) continue
            collectLinksetSubtree(root, out)
        }
        return out
    }

    /**
     * Collect ray-picking candidates along [ray] over `[minDistance, maxDistance]`:
     * octree-indexed world objects whose bounding spheres intersect the ray, plus non-ignored
     * avatars and their non-HUD body attachments.
     */
    fun queryPickCandidates(
        ray: Ray3,
        minDistance: Float,
        maxDistance: Float,
        ignoreLocalId: Long? = null,
    ): List<SimObject> {
        val hitIds = ArrayList<Long>(64)
        worldSpatialIndex.queryRay(
            originX = ray.origin.x,
            originY = ray.origin.y,
            originZ = ray.origin.z,
            dirX = ray.dir.x,
            dirY = ray.dir.y,
            dirZ = ray.dir.z,
            minDist = minDistance,
            maxDist = maxDistance,
            outIds = hitIds,
        )
        val out = ArrayList<SimObject>(hitIds.size + avatarIds.size * 2)
        val seenIds = if (animeshIds.isNotEmpty()) HashSet<Long>(hitIds.size + animeshIds.size * 2) else null
        for (i in 0 until hitIds.size) {
            val id = hitIds[i]
            if (id == ignoreLocalId) continue
            objects[id]?.let {
                seenIds?.add(id)
                out += it
            }
        }
        if (animeshIds.isNotEmpty() && seenIds != null) {
            for (animeshRootId in animeshIds) {
                val root = objects[animeshRootId] ?: continue
                if (attachmentRoot(root) != null) continue
                if (root.localId != ignoreLocalId && seenIds.add(root.localId)) {
                    out += root
                }
                val directChildren = childrenByParent[root.localId] ?: continue
                for (cid in directChildren) {
                    if (cid == ignoreLocalId) continue
                    val child = objects[cid] ?: continue
                    if (child.sculpt?.kind == SculptKind.MESH && seenIds.add(cid)) {
                        out += child
                    }
                    val grandChildren = childrenByParent[cid]
                    if (grandChildren != null && grandChildren.isNotEmpty()) {
                        var frontier = ArrayList<Long>(grandChildren)
                        var depth = 1
                        while (frontier.isNotEmpty() && depth++ < 8) {
                            var next: ArrayList<Long>? = null
                            for (j in 0 until frontier.size) {
                                val gcid = frontier[j]
                                if (gcid != ignoreLocalId) {
                                    val gchild = objects[gcid]
                                    if (gchild != null && gchild.sculpt?.kind == SculptKind.MESH && seenIds.add(gcid)) {
                                        out += gchild
                                    }
                                }
                                childrenByParent[gcid]?.let { kids ->
                                    if (kids.isNotEmpty()) {
                                        val dst = next ?: ArrayList<Long>().also { next = it }
                                        dst.addAll(kids)
                                    }
                                }
                            }
                            frontier = next ?: break
                        }
                    }
                }
            }
        }
        for (avatar in avatars()) {
            if (avatar.localId == ignoreLocalId) continue
            out += avatar
            out.addAll(bodyAttachmentsOf(avatar.localId))
        }
        return out
    }

    /** Query non-avatar, non-attachment world objects inside frustum and [maxDistanceMeters] via [SpatialOctree]. */
    fun queryVisibleWorldObjects(
        camX: Float,
        camY: Float,
        camZ: Float,
        maxDistanceMeters: Float,
        culler: FrustumCuller?,
        outObjects: MutableList<SimObject>,
        excludeCuller: FrustumCuller? = null,
        onCulled: (Int) -> Unit = {},
    ) {
        val visibleIds = ArrayList<Long>(512)
        worldSpatialIndex.query(
            camX = camX,
            camY = camY,
            camZ = camZ,
            maxDistanceMeters = maxDistanceMeters,
            culler = culler,
            outIds = visibleIds,
            onCulled = onCulled,
            excludeCuller = excludeCuller,
        )
        for (i in 0 until visibleIds.size) {
            objects[visibleIds[i]]?.let { outObjects += it }
        }
    }

    fun spatialIndexSize(): Int = worldSpatialIndex.size

    /** Drain objects whose `mediaVersion` changed since the last drain. */
    fun drainDirtyMediaObjects(): List<SimObject> = drainDirtyObjects(dirtyMediaLocalIds)

    /** Re-queue an object for media evaluation (e.g. when a per-sync fetch cap is reached). */
    fun requeueDirtyMedia(localId: Long) {
        if (objects.containsKey(localId)) dirtyMediaLocalIds.add(localId)
    }

    /** Mark all currently loaded objects with a `mediaVersion` as dirty (e.g. when `ObjectMedia` cap arrives). */
    fun markAllMediaDirty() {
        for (obj in objects.values) {
            if (obj.mediaVersion != null) dirtyMediaLocalIds.add(obj.localId)
        }
    }

    /** Drain objects whose water-prim marker state (`text`, `parentId`, `attachmentPoint`) changed. */
    fun drainDirtyWaterObjects(): List<SimObject> = drainDirtyObjects(dirtyWaterLocalIds)

    /** Re-queue an object for water-prim marker evaluation (e.g. when a per-sync fetch cap is reached). */
    fun requeueDirtyWater(localId: Long) {
        if (objects.containsKey(localId)) dirtyWaterLocalIds.add(localId)
    }

    /**
     * Full UUIDs removed via `KillObject` (or replaced by a different fullId), partitioned by
     * whether each object was an attached object or descendant of an attached root at removal time.
     */
    data class KilledObjectsBatch(
        val allFullIds: Set<java.util.UUID>,
        val attachedFullIds: Set<java.util.UUID>,
        val nonAttachedFullIds: Set<java.util.UUID>,
    ) {
        val isEmpty: Boolean get() = allFullIds.isEmpty()

        companion object {
            val EMPTY = KilledObjectsBatch(emptySet(), emptySet(), emptySet())
        }
    }

    /** Drain full UUIDs removed via `KillObject` (or replaced by a different fullId), classified by attachment state. */
    fun drainKilledObjects(): KilledObjectsBatch {
        if (killedFullIds.isEmpty()) return KilledObjectsBatch.EMPTY
        val all = HashSet<java.util.UUID>()
        val attached = HashSet<java.util.UUID>()
        val nonAttached = HashSet<java.util.UUID>()
        val it = killedFullIds.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val fullId = entry.key
            val isAttached = entry.value
            it.remove()
            all.add(fullId)
            if (isAttached) {
                attached.add(fullId)
            } else {
                nonAttached.add(fullId)
            }
        }
        if (all.isEmpty()) return KilledObjectsBatch.EMPTY
        return KilledObjectsBatch(
            allFullIds = all,
            attachedFullIds = attached,
            nonAttachedFullIds = nonAttached,
        )
    }

    /** Drain full UUIDs removed via `KillObject` (or replaced by a different fullId) since the last drain. */
    fun drainKilledFullIds(): Set<java.util.UUID> = drainKilledObjects().allFullIds

    /**
     * Drain simulator-driven attachment lifecycle events (attached roots gaining/updating `attachItemId`
     * and killed attachments carrying `attachItemId` and `fullId`) belonging to [ownerLocalId].
     *
     * When [ownerLocalId] is null (own avatar not yet received), events remain buffered (bounded)
     * until the own avatar arrives; once [ownerLocalId] is known, events for other avatars are discarded.
     */
    fun drainAttachmentLifecycleEvents(ownerLocalId: Long?): List<AttachmentLifecycleEvent> {
        if (ownerLocalId == null || attachmentLifecycleEvents.isEmpty()) return emptyList()
        val out = ArrayList<AttachmentLifecycleEvent>()
        while (true) {
            val ev = attachmentLifecycleEvents.poll() ?: break
            if (ev.parentId == ownerLocalId) {
                out += ev
            }
        }
        return out
    }

    private fun enqueueAttachmentLifecycleEvent(event: AttachmentLifecycleEvent) {
        if (attachmentLifecycleEvents.size >= MAX_ATTACHMENT_LIFECYCLE_EVENTS) {
            attachmentLifecycleEvents.poll()
        }
        attachmentLifecycleEvents.add(event)
    }

    /** Drain bounded moved `localId`s for [consumer] since the last drain. */
    fun drainMotionDirty(consumer: MotionConsumer): MotionDirtyBatch = motionQueues[consumer.ordinal].drain()

    /** Discard any queued moved `localId`s for [consumer] (e.g. after a full structural sync). */
    fun clearMotionDirty(consumer: MotionConsumer) {
        motionQueues[consumer.ordinal].clear()
    }

    private fun drainDirtyObjects(ids: MutableSet<Long>): List<SimObject> {
        if (ids.isEmpty()) return emptyList()
        val out = ArrayList<SimObject>()
        val it = ids.iterator()
        while (it.hasNext()) {
            val id = it.next()
            it.remove()
            objects[id]?.let { out += it }
        }
        return out
    }

    /** Update an object's [SimObject.ownerId] once learned via `ObjectPropertiesFamily`. */
    fun applyObjectOwner(fullId: java.util.UUID, ownerId: java.util.UUID) {
        val existing = findByFullId(fullId) ?: return
        if (existing.ownerId == ownerId) return
        objects.computeIfPresent(existing.localId) { _, obj -> obj.copy(ownerId = ownerId) }
        bumpStructuralVersion()
        version++
    }

    /** Apply an optimistic local edit (shape, texture entry, flags, transform) to [localId] and bump [version]. */
    fun updateObjectLocal(localId: Long, transform: (SimObject) -> SimObject) {
        var prev: SimObject? = null
        val next = objects.computeIfPresent(localId) { _, obj ->
            prev = obj
            transform(obj)
        }
        if (next != null) {
            onObjectReplaced(prev, next)
            recordMediaAndWaterDirty(prev, next)
            if (isLightRelevantReplacement(prev, next)) lightVersion++
            bumpStructuralVersion()
            version++
        }
    }

    fun clear() {
        objects.clear()
        fullIdToLocalId.clear()
        attachItemToLocalId.clear()
        avatarIds.clear()
        lightIds.clear()
        reflectionProbeIds.clear()
        particleIds.clear()
        animeshIds.clear()
        soundIds.clear()
        hoverTextIds.clear()
        childrenByParent.clear()
        worldSpatialIndex.clear()
        dirtyMediaLocalIds.clear()
        dirtyWaterLocalIds.clear()
        killedFullIds.clear()
        attachmentLifecycleEvents.clear()
        motionStates.clear()
        activeMovingIds.clear()
        for (q in motionQueues) q.clear()
        overrides.clear()
        pendingMedia.clear()
        avatarStates.clear()
        serverAvatarAnimations.clear()
        localPreviewAnimations.clear()
        recentAvatarAnimations.clear()
        objectAnimations.clear()
        _appearanceRevision.update { it + 1L }
        lightVersion++
        bumpStructuralVersion()
        version++
    }

    /** Insert or replace [obj] directly (used by offline dressing room hydration and tests). */
    fun putObject(obj: SimObject) {
        val now = clockNanos()
        val stamped = if (obj.motionTimestampNanos == 0L) obj.copy(motionTimestampNanos = now) else obj
        val prev = objects.put(stamped.localId, stamped)
        recordMotionState(prev, stamped, stamped.motionTimestampNanos)
        onObjectReplaced(prev, stamped)
        recordMediaAndWaterDirty(prev, stamped)
        if (isLightRelevantReplacement(prev, stamped)) lightVersion++
        bumpStructuralVersion()
        version++
    }

    /** Test helper: insert or replace [obj] directly and update spatial/type indices. */
    fun putForTest(obj: SimObject) = putObject(obj)

    /**
     * Per-avatar appearance and animation state, keyed by avatar full UUID.
     * Kept separate from [objects] because `AvatarAppearance` / `AvatarAnimation`
     * can arrive before or after the avatar's `ObjectUpdate`.
     */
    private val avatarStates = ConcurrentHashMap<java.util.UUID, AvatarAppearanceState>()
    private val _appearanceRevision = MutableStateFlow(0L)

    /**
     * Monotonic revision counter incremented non-blockingly whenever any avatar's appearance,
     * hover height, or animation state changes in [avatarStates].
     */
    val appearanceRevision: StateFlow<Long> = _appearanceRevision.asStateFlow()

    /** Alias of [appearanceRevision] for callers observing avatar appearance/hover updates. */
    val avatarAppearanceVersion: StateFlow<Long> = appearanceRevision

    /** Observe the latest [AvatarAppearanceState] for [avatarId], emitting on arrival, rebake, or removal. */
    fun observeAvatarAppearance(avatarId: java.util.UUID): Flow<AvatarAppearanceState?> = appearanceRevision.map { avatarStates[avatarId] }.distinctUntilChanged()

    /** The latest appearance and animation state for [avatarId], or null when none has arrived. */
    fun avatarAppearance(avatarId: java.util.UUID?): AvatarAppearanceState? = if (avatarId == null) null else avatarStates[avatarId]

    /**
     * Apply one `AvatarAppearance` (Low 158) update and bump [version].
     * When [enforceMonotonicCofVersion] is true (used for the local avatar), out-of-order packets
     * with a strictly lower [cofVersion] than the already-applied state are dropped without
     * rolling back rendered textures or bumping [version]. Returns true when applied.
     */
    fun applyAvatarAppearance(
        avatarId: java.util.UUID,
        textureEntryBytes: ByteArray,
        visualParams: ByteArray,
        appearanceVersion: Int,
        cofVersion: Int,
        hoverHeight: Vec3,
        authoritative: Boolean = true,
        enforceMonotonicCofVersion: Boolean = false,
        attachments: List<Pair<java.util.UUID, Int>>? = null,
        persistedVisualParams: ByteArray? = null,
    ): Boolean {
        val parsedTe = runCatching { TextureEntry.parse(textureEntryBytes) }.getOrNull()
        var applied = false
        avatarStates.compute(avatarId) { _, prev ->
            if (enforceMonotonicCofVersion && prev != null && prev.authoritativeAppearanceReceived && cofVersion < prev.cofVersion) {
                applied = false
                return@compute prev
            }
            applied = true
            val nextRev = (prev?.revision ?: 0L) + 1L
            val prevAuthoritativeTextures = prev?.authoritativeTexturesReceived == true
            val prevAuthoritativeAppearance = prev?.authoritativeAppearanceReceived == true
            val keepPrevAuthoritative = !authoritative && prevAuthoritativeTextures
            val mergedTe = if (keepPrevAuthoritative) {
                prev.textures
            } else {
                AvatarAppearanceResolver.mergeTextureEntries(
                    previous = prev?.textures,
                    incoming = parsedTe,
                    authoritative = authoritative,
                )
            }
            val nextPersistedParams = if (authoritative) {
                when {
                    persistedVisualParams != null && persistedVisualParams.isNotEmpty() -> persistedVisualParams.copyOf()
                    persistedVisualParams == null && visualParams.isNotEmpty() -> visualParams.copyOf()
                    else -> prev?.persistedVisualParams ?: ByteArray(0)
                }
            } else {
                prev?.persistedVisualParams ?: ByteArray(0)
            }
            val hasServerParams = (prev?.serverVisualParamsReceived == true) ||
                (authoritative && ((persistedVisualParams?.isNotEmpty() == true) || visualParams.isNotEmpty()))
            val hasAuthTextures = prevAuthoritativeTextures || (authoritative && parsedTe != null)
            val hasAuthAppearance = prevAuthoritativeAppearance || authoritative
            val nextCofVersion = if (!authoritative && prevAuthoritativeAppearance) prev.cofVersion else cofVersion
            (prev ?: AvatarAppearanceState(avatarId)).copy(
                textures = mergedTe,
                textureEntryBytes = if (textureEntryBytes.isNotEmpty() && !keepPrevAuthoritative) textureEntryBytes.copyOf() else (prev?.textureEntryBytes ?: ByteArray(0)),
                visualParams = if (visualParams.isNotEmpty()) visualParams.copyOf() else (prev?.visualParams ?: ByteArray(0)),
                persistedVisualParams = nextPersistedParams,
                appearanceVersion = appearanceVersion,
                cofVersion = nextCofVersion,
                hoverHeight = hoverHeight,
                attachments = attachments?.toList() ?: (prev?.attachments ?: emptyList()),
                revision = nextRev,
                serverVisualParamsReceived = hasServerParams,
                authoritativeTexturesReceived = hasAuthTextures,
                authoritativeAppearanceReceived = hasAuthAppearance,
            )
        }
        if (applied) {
            if (authoritative && parsedTe != null) {
                fullIdToLocalId[avatarId]?.let { localId ->
                    objects.computeIfPresent(localId) { _, obj ->
                        if (obj.isAvatar && obj.fullId == avatarId) obj.copy(textures = parsedTe) else obj
                    }
                }
            }
            _appearanceRevision.update { it + 1L }
            bumpStructuralVersion()
            version++
        }
        return applied
    }

    /**
     * Commit a newly persisted visual-parameter baseline for [avatarId] after a wearable save or
     * copy without marking textures or server appearance as authoritative, while preserving any
     * separate [previewVisualParams] for remaining unsaved dirty slots in the local 3D preview.
     */
    fun commitPersistedVisualParams(
        avatarId: java.util.UUID,
        persistedVisualParams: ByteArray,
        previewVisualParams: ByteArray = persistedVisualParams,
    ) {
        if (persistedVisualParams.isEmpty() && previewVisualParams.isEmpty()) return
        avatarStates.compute(avatarId) { _, prev ->
            val base = prev ?: AvatarAppearanceState(
                avatarId = avatarId,
                appearanceVersion = 1,
                cofVersion = 0,
                hoverHeight = Vec3.ZERO,
            )
            base.copy(
                visualParams = if (previewVisualParams.isNotEmpty()) previewVisualParams.copyOf() else base.visualParams,
                persistedVisualParams = if (persistedVisualParams.isNotEmpty()) persistedVisualParams.copyOf() else base.persistedVisualParams,
                revision = base.revision + 1L,
            )
        }
        _appearanceRevision.update { it + 1L }
        bumpStructuralVersion()
        version++
    }

    /**
     * Immediately apply a client-side hover-height Z offset (in meters, clamped to [-2.00, +2.00])
     * to [avatarId] and bump [version] so both Filament and OpenGL ES reflect the adjustment on
     * the very next frame (Aurora-Viewer quick hover-height flow).
     */
    fun setAvatarHoverHeight(avatarId: java.util.UUID, hoverZMeters: Float) {
        val clamped = if (hoverZMeters.isFinite()) hoverZMeters.coerceIn(-2.0f, 2.0f) else 0f
        var changed = false
        avatarStates.compute(avatarId) { _, prev ->
            val current = prev ?: AvatarAppearanceState(avatarId)
            if (prev != null && kotlin.math.abs(current.hoverHeight.z - clamped) < 1e-4f) {
                current
            } else {
                changed = true
                current.copy(
                    hoverHeight = Vec3(current.hoverHeight.x, current.hoverHeight.y, clamped),
                    revision = current.revision + 1L,
                )
            }
        }
        if (changed) {
            _appearanceRevision.update { it + 1L }
        }
        bumpStructuralVersion()
        version++
    }

    /**
     * Bounded recent animation history entry for an avatar, matching Firestorm's
     * `RecentAnimationList` (`animationexplorer.h` / `animationexplorer.cpp`).
     */
    data class RecentAnimationEntry(
        val animationId: java.util.UUID,
        val sequenceId: Int,
        val sourceObjectId: java.util.UUID?,
        val startedAtMs: Long,
        val active: Boolean,
    )

    private data class ServerAvatarAnimState(
        val animations: List<java.util.UUID>,
        val animationSources: List<java.util.UUID>,
        val animationSequences: List<Pair<java.util.UUID, Int>>,
        val animationEntries: List<AvatarAnimationSourceEntry>,
    )

    private data class LocalPreviewAnimState(
        val animId: java.util.UUID,
        val sequenceId: Int,
    )

    private val serverAvatarAnimations = ConcurrentHashMap<java.util.UUID, ServerAvatarAnimState>()
    private val localPreviewAnimations = ConcurrentHashMap<java.util.UUID, LocalPreviewAnimState>()
    private val recentAvatarAnimations = ConcurrentHashMap<java.util.UUID, List<RecentAnimationEntry>>()
    private val localPreviewSeqCounter = AtomicInteger(LOCAL_PREVIEW_SEQ_BASE)

    /** Apply one `AvatarAnimation` (High 20) update and bump [version] when the active animations, sequences, or sources change. */
    fun applyAvatarAnimation(
        avatarId: java.util.UUID,
        animations: List<java.util.UUID>,
        animationSources: List<java.util.UUID> = emptyList(),
        animationSequences: List<Pair<java.util.UUID, Int>> = emptyList(),
        timestampMs: Long = System.currentTimeMillis(),
        recordHistory: Boolean = true,
    ) {
        val cleanSources = animationSources.filter { it != app.linkpoint.core.net.Messages.NULL_UUID }.distinct()
        val resolvedSequences = if (animationSequences.isNotEmpty() || animations.isEmpty()) {
            animationSequences.toList()
        } else {
            animations.mapIndexed { index, id -> id to index }
        }
        val pairedEntries = animations.mapIndexed { index, animId ->
            val seqId = resolvedSequences.getOrNull(index)?.second ?: index
            val sourceId = animationSources.getOrNull(index)
                ?.takeIf { it != app.linkpoint.core.net.Messages.NULL_UUID }
            AvatarAnimationSourceEntry(
                animationId = animId,
                sequenceId = seqId,
                sourceObjectId = sourceId,
            )
        }
        val serverState = ServerAvatarAnimState(
            animations = animations.toList(),
            animationSources = cleanSources,
            animationSequences = resolvedSequences,
            animationEntries = pairedEntries,
        )
        serverAvatarAnimations[avatarId] = serverState
        if (recordHistory) {
            updateRecentAvatarAnimations(avatarId, pairedEntries, timestampMs)
        }
        recomputeAvatarAnimationState(avatarId, serverState)
    }

    /**
     * Bounded recent animation history for [avatarId] (newest-first, up to [MAX_RECENT_ANIMATION_HISTORY] entries).
     */
    fun recentAvatarAnimations(avatarId: java.util.UUID): List<RecentAnimationEntry> = recentAvatarAnimations[avatarId].orEmpty()

    /**
     * Clear recent animation history for [avatarId], or for all avatars when [avatarId] is null.
     */
    fun clearRecentAvatarAnimations(avatarId: java.util.UUID? = null) {
        if (avatarId == null) {
            recentAvatarAnimations.clear()
        } else {
            val _ = recentAvatarAnimations.remove(avatarId)
        }
        _appearanceRevision.update { it + 1L }
    }

    /**
     * Prune inactive (stopped) animation history entries while retaining currently playing
     * (`active == true`) entries so the Animation Explorer Active tab stays intact after
     * aggressive memory trims.
     */
    fun trimRecentAvatarAnimations() {
        var removedAny = false
        for (avatarId in recentAvatarAnimations.keys.toList()) {
            val _ = recentAvatarAnimations.computeIfPresent(avatarId) { _, current ->
                val activeOnly = current.filter { it.active }
                if (activeOnly.size == current.size) {
                    current
                } else {
                    removedAny = true
                    activeOnly.ifEmpty { null }
                }
            }
        }
        if (removedAny) {
            _appearanceRevision.update { it + 1L }
        }
    }

    /**
     * Optimistically mark [animationId] as stopped in both active state and recent history for [avatarId]
     * so single-item Stop / Stop & Revoke immediately updates the Animation Explorer UI before the
     * simulator's follow-up `AvatarAnimation` packet arrives.
     */
    fun markAvatarAnimationStopped(avatarId: java.util.UUID, animationId: java.util.UUID) {
        if (animationId == app.linkpoint.core.net.Messages.NULL_UUID) return
        var historyChanged = false
        recentAvatarAnimations.computeIfPresent(avatarId) { _, current ->
            var modified = false
            val updated = current.map { entry ->
                if (entry.animationId == animationId && entry.active) {
                    modified = true
                    entry.copy(active = false)
                } else {
                    entry
                }
            }
            if (modified) {
                historyChanged = true
                updated
            } else {
                current
            }
        }
        val updatedServer = serverAvatarAnimations.computeIfPresent(avatarId) { _, prev ->
            if (animationId !in prev.animations) {
                prev
            } else {
                val keptEntries = prev.animationEntries.filterNot { it.animationId == animationId }
                val keptAnims = prev.animations.filterNot { it == animationId }
                val keptSeqs = prev.animationSequences.filterNot { it.first == animationId }
                val keptSources = keptEntries.mapNotNull { it.sourceObjectId }.distinct()
                ServerAvatarAnimState(
                    animations = keptAnims,
                    animationSources = keptSources,
                    animationSequences = keptSeqs,
                    animationEntries = keptEntries,
                )
            }
        }
        if (updatedServer != null) {
            recomputeAvatarAnimationState(avatarId, updatedServer)
        }
        if (historyChanged) {
            _appearanceRevision.update { it + 1L }
        }
    }

    private fun updateRecentAvatarAnimations(
        avatarId: java.util.UUID,
        incomingEntries: List<AvatarAnimationSourceEntry>,
        timestampMs: Long,
    ) {
        val incomingByKey = LinkedHashMap<Pair<java.util.UUID, Int>, AvatarAnimationSourceEntry>(incomingEntries.size)
        for (entry in incomingEntries) {
            if (entry.animationId == app.linkpoint.core.net.Messages.NULL_UUID) continue
            incomingByKey[entry.animationId to entry.sequenceId] = entry
        }
        recentAvatarAnimations.compute(avatarId) { _, prev ->
            val existing = prev.orEmpty()
            val matchedKeys = HashSet<Pair<java.util.UUID, Int>>(incomingByKey.size)
            val updatedExisting = ArrayList<RecentAnimationEntry>(existing.size)
            for (item in existing) {
                val key = item.animationId to item.sequenceId
                val live = incomingByKey[key]
                if (live != null && matchedKeys.add(key)) {
                    updatedExisting += item.copy(
                        sourceObjectId = live.sourceObjectId ?: item.sourceObjectId,
                        active = true,
                    )
                } else if (item.active) {
                    updatedExisting += item.copy(active = false)
                } else {
                    updatedExisting += item
                }
            }
            val newlyStarted = ArrayList<RecentAnimationEntry>()
            for ((key, live) in incomingByKey) {
                if (key !in matchedKeys) {
                    newlyStarted += RecentAnimationEntry(
                        animationId = live.animationId,
                        sequenceId = live.sequenceId,
                        sourceObjectId = live.sourceObjectId,
                        startedAtMs = timestampMs,
                        active = true,
                    )
                }
            }
            // Keep newest-first ordering (newly started entries first, then prior entries) and bound to 100 entries.
            val combined = ArrayList<RecentAnimationEntry>(newlyStarted.size + updatedExisting.size)
            combined.addAll(newlyStarted.asReversed())
            combined.addAll(updatedExisting)
            if (combined.size <= MAX_RECENT_ANIMATION_HISTORY) {
                combined
            } else {
                combined.subList(0, MAX_RECENT_ANIMATION_HISTORY).toList()
            }
        }
    }

    /**
     * Overlay a local-only animation preview on [avatarId] without emitting any simulator packet.
     * The overlay stays active across incoming server `AvatarAnimation` packets until cleared via
     * [clearLocalPreviewAnimation] or [clear].
     */
    fun setLocalPreviewAnimation(avatarId: java.util.UUID, animId: java.util.UUID) {
        if (animId == app.linkpoint.core.net.Messages.NULL_UUID) return
        val seqId = localPreviewSeqCounter.getAndIncrement()
        localPreviewAnimations[avatarId] = LocalPreviewAnimState(animId, seqId)
        recomputeAvatarAnimationState(avatarId, serverAvatarAnimations[avatarId])
    }

    /** Clear any active local-only animation preview overlay for [avatarId], restoring server animations. */
    fun clearLocalPreviewAnimation(avatarId: java.util.UUID) {
        val removed = localPreviewAnimations.remove(avatarId) ?: return
        val _ = removed
        recomputeAvatarAnimationState(avatarId, serverAvatarAnimations[avatarId])
    }

    /** Active local-only preview animation UUID for [avatarId], or `null` if none is active. */
    fun localPreviewAnimation(avatarId: java.util.UUID): java.util.UUID? = localPreviewAnimations[avatarId]?.animId

    private fun recomputeAvatarAnimationState(
        avatarId: java.util.UUID,
        serverState: ServerAvatarAnimState?,
    ) {
        val baseAnims = serverState?.animations ?: emptyList()
        val baseSources = serverState?.animationSources ?: emptyList()
        val baseSequences = serverState?.animationSequences ?: emptyList()
        val baseEntries = serverState?.animationEntries ?: emptyList()
        val preview = localPreviewAnimations[avatarId]
        val effectiveAnims: List<java.util.UUID>
        val effectiveSequences: List<Pair<java.util.UUID, Int>>
        if (preview != null) {
            val previewId = preview.animId
            effectiveAnims = if (previewId in baseAnims) baseAnims else baseAnims + previewId
            effectiveSequences = baseSequences.filterNot { it.first == previewId } + (previewId to preview.sequenceId)
        } else {
            effectiveAnims = baseAnims
            effectiveSequences = baseSequences
        }
        var changed = false
        avatarStates.compute(avatarId) { _, prev ->
            if (prev != null &&
                prev.animations == effectiveAnims &&
                prev.animationSequences == effectiveSequences &&
                prev.animationSources == baseSources &&
                prev.animationEntries == baseEntries
            ) {
                prev
            } else {
                changed = true
                (prev ?: AvatarAppearanceState(avatarId)).copy(
                    animations = effectiveAnims,
                    animationSources = baseSources,
                    animationSequences = effectiveSequences,
                    animationEntries = baseEntries,
                    revision = (prev?.revision ?: 0L) + 1L,
                )
            }
        }
        if (changed) {
            _appearanceRevision.update { it + 1L }
            bumpStructuralVersion()
            version++
        }
    }

    /** Per-object animation state received via `ObjectAnimation` (High 30), keyed by object full UUID. */
    data class ObjectAnimationState(
        val objectId: java.util.UUID,
        val animations: List<java.util.UUID> = emptyList(),
        val animationSequences: List<Pair<java.util.UUID, Int>> = emptyList(),
        val revision: Long = 0L,
    )

    private val objectAnimations = ConcurrentHashMap<java.util.UUID, ObjectAnimationState>()

    /** The latest `ObjectAnimation` state for [objectId], or null when none has arrived. */
    fun objectAnimation(objectId: java.util.UUID?): ObjectAnimationState? = if (objectId == null) null else objectAnimations[objectId]

    /** Apply one `ObjectAnimation` (High 30) update and bump [version] when the active animations or sequences change. */
    fun applyObjectAnimation(
        objectId: java.util.UUID,
        animations: List<java.util.UUID>,
        animationSequences: List<Pair<java.util.UUID, Int>> = emptyList(),
    ) {
        val resolvedSequences = if (animationSequences.isNotEmpty() || animations.isEmpty()) {
            animationSequences.toList()
        } else {
            animations.mapIndexed { index, id -> id to index }
        }
        var changed = false
        objectAnimations.compute(objectId) { _, prev ->
            if (prev != null &&
                prev.animations == animations &&
                prev.animationSequences == resolvedSequences
            ) {
                prev
            } else {
                changed = true
                ObjectAnimationState(
                    objectId = objectId,
                    animations = animations.toList(),
                    animationSequences = resolvedSequences,
                    revision = (prev?.revision ?: 0L) + 1L,
                )
            }
        }
        if (changed) {
            version++
        }
    }

    /**
     * Per-face media (ObjectMedia cap response) for objects not yet known —
     * applied when the Full update arrives, like the material overrides.
     * Keyed by full id; the pending entry is applied only when its version
     * string matches the version the Full update carries, and dropped
     * otherwise (a newer fetch will come for a newer version).
     */
    private val pendingMedia = ConcurrentHashMap<java.util.UUID, PendingMedia>()

    data class PendingMedia(val entries: List<MediaEntry?>, val version: String)

    /**
     * Apply one ObjectMedia cap response (design §6, Phase 5): the object's
     * per-face media texture ids are rebuilt from [entries] — faces with media
     * keep their viewer-local id, faces gaining media get a fresh one, faces
     * with no media get the null id — and the object's media version is set to
     * [version]. Bumps [version] so the renderer re-syncs the affected faces.
     * When the object is not yet known the response is cached in [pendingMedia]
     * and applied when its Full update arrives.
     */
    fun applyObjectMedia(fullId: java.util.UUID, entries: List<MediaEntry?>, version: String) {
        val obj = findByFullId(fullId)
        if (obj == null) {
            pendingMedia[fullId] = PendingMedia(entries, version)
            return
        }
        applyMediaTo(obj, entries, version)
    }

    private fun applyMediaTo(obj: SimObject, entries: List<MediaEntry?>, versionString: String) {
        objects.computeIfPresent(obj.localId) { _, o ->
            o.copy(
                mediaTextureIds = ObjectMedia.mediaTextureIdsFor(entries, o.mediaTextureIds),
                mediaEntries = entries,
                mediaVersion = versionString,
            )
        }
        bumpStructuralVersion()
        version++
    }

    /**
     * Per-face PBR material overrides, keyed by object local id (design §6, step 3a).
     * Cached even when the object itself is not yet known — the official viewer's
     * LLGLTFOverrideCacheEntry behaviour (applyOverrideMessage caches the entry
     * before the object is found).
     */
    private val overrides = ConcurrentHashMap<Long, Map<Int, MaterialOverride>>()

    /** The per-face overrides for one object, or null when none have arrived. */
    fun overridesFor(localId: Long): Map<Int, MaterialOverride>? = overrides[localId]

    /**
     * Apply one 0x4175 override payload (LLGLTFMaterialList::applyOverrideMessage):
     * the object's face map is replaced wholesale — faces listed get their override,
     * faces not listed have any existing override nulled. Bumps [version] so the
     * renderer re-syncs and rebuilds the affected instances.
     */
    fun applyOverride(payload: OverridePayload) {
        overrides[payload.localId.toLong()] = payload.faces.toMap()
        bumpStructuralVersion()
        version++
    }

    /** Apply a raw simulator message. Returns local ids the viewer should request in full. */
    fun process(rx: Received): List<Long> {
        if (rx.id !in ObjectDecoder.MESSAGE_IDS) return emptyList()
        val now = clockNanos()
        var need: LinkedHashSet<Long>? = null
        fun addNeed(localId: Long) {
            val set = need ?: LinkedHashSet<Long>().also { need = it }
            set += localId
        }
        var structuralChanged = false
        var appearanceChanged = false
        var lightChanged = false
        for (c in ObjectDecoder.decode(rx.id, rx.body)) {
            when (c) {
                is ObjectChange.Full -> {
                    structuralChanged = true
                    val prev = objects[c.obj.localId]
                    val baseIncoming = if (
                        c.obj.attachItemId == null &&
                        prev?.attachItemId != null &&
                        prev.parentId == c.obj.parentId
                    ) {
                        c.obj.copy(attachItemId = prev.attachItemId, motionTimestampNanos = now)
                    } else {
                        c.obj.copy(motionTimestampNanos = now)
                    }
                    val existingAuthState = if (baseIncoming.isAvatar && baseIncoming.fullId != null) {
                        avatarStates[baseIncoming.fullId]?.takeIf { it.authoritativeTexturesReceived }
                    } else {
                        null
                    }
                    val incoming = if (existingAuthState != null) {
                        baseIncoming.copy(textures = existingAuthState.textures)
                    } else {
                        baseIncoming
                    }
                    objects[incoming.localId] = incoming
                    recordMotionState(prev, incoming, now)
                    onObjectReplaced(prev, incoming)
                    if (!lightChanged && isLightRelevantReplacement(prev, incoming)) {
                        lightChanged = true
                    }
                    recordMediaAndWaterDirty(prev, incoming)
                    emitAttachmentLifecycleEvents(prev, incoming)
                    if (incoming.isAvatar && incoming.fullId != null && incoming.textures != null && existingAuthState == null) {
                        val id = incoming.fullId
                        val te = incoming.textures
                        var updatedState = false
                        avatarStates.compute(id) { _, prevState ->
                            if (prevState?.authoritativeTexturesReceived == true) {
                                return@compute prevState
                            }
                            updatedState = true
                            val merged = AvatarAppearanceResolver.mergeTextureEntries(
                                previous = prevState?.textures,
                                incoming = te,
                                authoritative = false,
                            )
                            (prevState ?: AvatarAppearanceState(id)).copy(textures = merged, revision = (prevState?.revision ?: 0L) + 1L)
                        }
                        if (updatedState) appearanceChanged = true
                    }
                    // A cap response that arrived before the object did: apply it
                    // only when its version matches the one the Full update carries.
                    pendingMedia.remove(incoming.fullId)?.let { pending ->
                        if (pending.version == incoming.mediaVersion) applyMediaTo(incoming, pending.entries, pending.version)
                    }
                }

                is ObjectChange.Motion -> {
                    if (c.textures != null) structuralChanged = true
                    var prevObj: SimObject? = null
                    val updatedObj = objects.computeIfPresent(c.localId) { _, o ->
                        prevObj = o
                        val authState = if (o.isAvatar && o.fullId != null) {
                            avatarStates[o.fullId]?.takeIf { it.authoritativeTexturesReceived }
                        } else {
                            null
                        }
                        val mergedObjTe = if (o.isAvatar) {
                            when {
                                authState != null -> authState.textures
                                c.textures != null -> AvatarAppearanceResolver.mergeTextureEntries(o.textures, c.textures, authoritative = false)
                                else -> o.textures
                            }
                        } else {
                            c.textures ?: o.textures
                        }
                        val updated = o.copy(
                            attachmentPoint = if (o.isAvatar) o.attachmentPoint else c.attachmentPoint,
                            position = c.position,
                            rotation = c.rotation,
                            velocity = c.velocity,
                            acceleration = c.acceleration,
                            angularVelocity = c.angularVelocity,
                            collisionPlane = if (c.isAvatar) (c.collisionPlane ?: o.collisionPlane) else o.collisionPlane,
                            motionTimestampNanos = now,
                            textures = mergedObjTe,
                        )
                        if (updated.isAvatar && updated.fullId != null && c.textures != null && authState == null) {
                            val id = updated.fullId
                            var updatedState = false
                            avatarStates.compute(id) { _, prev ->
                                if (prev?.authoritativeTexturesReceived == true) {
                                    return@compute prev
                                }
                                updatedState = true
                                val merged = AvatarAppearanceResolver.mergeTextureEntries(
                                    previous = prev?.textures,
                                    incoming = c.textures,
                                    authoritative = false,
                                )
                                (prev ?: AvatarAppearanceState(id)).copy(textures = merged, revision = (prev?.revision ?: 0L) + 1L)
                            }
                            if (updatedState) appearanceChanged = true
                        }
                        updated
                    }
                    if (updatedObj != null) {
                        val prev = prevObj
                        if (prev != null && !prev.isAvatar && prev.attachmentPoint != updatedObj.attachmentPoint) {
                            structuralChanged = true
                            recordMediaAndWaterDirty(prev, updatedObj)
                            emitAttachmentLifecycleEvents(prev, updatedObj)
                        }
                        recordMotionState(prevObj, updatedObj, now)
                        val movedIds = ArrayList<Long>(4)
                        updateSpatialSubtree(updatedObj, movedIds)
                        for (q in motionQueues) q.addAll(movedIds)
                        if (
                            !lightChanged &&
                            lightIds.isNotEmpty() &&
                            (prev == null || prev.position != updatedObj.position || prev.rotation != updatedObj.rotation)
                        ) {
                            for (i in 0 until movedIds.size) {
                                if (movedIds[i] in lightIds) {
                                    lightChanged = true
                                    break
                                }
                            }
                        }
                    } else {
                        addNeed(c.localId) // motion for an object we never heard of: ask for it
                    }
                }

                is ObjectChange.Killed -> {
                    val existing = objects[c.localId]
                    val rootWorldTransform = existing?.let(::worldTransform)
                    val wasAttached = existing != null && isAttachedObject(existing)
                    val removed = objects.remove(c.localId)
                    motionStates.remove(c.localId)
                    activeMovingIds.remove(c.localId)
                    overrides.remove(c.localId)
                    if (removed != null) {
                        structuralChanged = true
                        val cleanup = removeObjectAndDescendants(
                            removed = removed,
                            rootWorldTransform = rootWorldTransform,
                            nowNanos = now,
                            wasAttached = wasAttached,
                        )
                        if (cleanup.appearanceChanged) appearanceChanged = true
                        if (cleanup.lightChanged) lightChanged = true
                    } else {
                        // Clean up any orphaned child entries if the root was already removed.
                        val cleanup = removeOrphanedDescendants(
                            rootLocalId = c.localId,
                            rootWorldTransform = null,
                            nowNanos = now,
                            ancestorAttached = false,
                        )
                        if (cleanup.structuralChanged) structuralChanged = true
                        if (cleanup.appearanceChanged) appearanceChanged = true
                        if (cleanup.lightChanged) lightChanged = true
                    }
                }

                is ObjectChange.NeedsFull -> {
                    for (entry in c.entries) {
                        val existing = objects[entry.localId]
                        if (existing == null || existing.crc != entry.crc) {
                            addNeed(entry.localId)
                        } else if (existing.updateFlags != entry.updateFlags) {
                            // Official probeCache semantics: CRC alone decides a
                            // cache hit; the probe's UpdateFlags are the object's
                            // current flags and are adopted, never compared -- a
                            // flag-only change must not request a full update.
                            objects[entry.localId] = existing.copy(updateFlags = entry.updateFlags)
                            structuralChanged = true
                        }
                    }
                }
            }
        }
        if (appearanceChanged) _appearanceRevision.update { it + 1L }
        if (lightChanged) lightVersion++
        if (structuralChanged) bumpStructuralVersion()
        version++
        return need?.toList() ?: emptyList()
    }

    /**
     * Region-space position and rotation of [o] at [nowNanos], using bounded dead-reckoning
     * (`p + v*dt + 0.5*a*dt^2`, angular velocity integration, clamped to [MAX_EXTRAPOLATION_SECONDS])
     * and exponential correction-error decay, composed up the linkset parent chain.
     * Returns null if a parent is unknown.
     */
    fun interpolatedWorldTransform(o: SimObject, nowNanos: Long = clockNanos()): Pair<Vec3, Quat>? {
        var (pos, rot) = interpolatedLocalTransform(o, nowNanos)
        var cur = o
        var depth = 0
        while (cur.parentId != 0L) {
            val p = objects[cur.parentId] ?: return null
            val (pPos, pRot) = interpolatedLocalTransform(p, nowNanos)
            pos = pPos + pRot.rotate(pos)
            rot = (pRot * rot).normalized()
            cur = p
            if (++depth > 8) return null
        }
        return pos to rot
    }

    /** Number of objects currently tracked in the active-mover set (moving or settling error). */
    fun activeMovingCount(): Int = activeMovingIds.size

    /**
     * Active moving object local IDs (plus their linkset descendants up to depth 8) that need
     * per-frame transform updates at [nowNanos]. Prunes settled zero-kinematic entries so static
     * objects stay out of the active set.
     */
    fun activeMovingLocalIds(nowNanos: Long = clockNanos()): LongArray {
        if (activeMovingIds.isEmpty()) return EMPTY_LONG_ARRAY
        val out = LinkedHashSet<Long>(activeMovingIds.size * 2)
        val it = activeMovingIds.iterator()
        while (it.hasNext()) {
            val id = it.next()
            val obj = objects[id]
            if (obj == null) {
                it.remove()
                motionStates.remove(id)
                continue
            }
            if (!hasActiveLocalKinematics(obj)) {
                val st = motionStates[id]
                val elapsedSec = if (st != null) ((nowNanos - st.timestampNanos) * 1e-9).toFloat() else Float.MAX_VALUE
                if (st == null || !st.hasError || elapsedSec >= ERROR_SETTLE_SECONDS) {
                    it.remove()
                    motionStates.remove(id)
                    // Include one final frame so renderers land on exact authoritative rest pose.
                    addWithDescendants(id, out)
                    continue
                }
            }
            addWithDescendants(id, out)
        }
        if (out.isEmpty()) return EMPTY_LONG_ARRAY
        val arr = LongArray(out.size)
        var idx = 0
        for (id in out) arr[idx++] = id
        return arr
    }

    private fun addWithDescendants(rootId: Long, out: MutableSet<Long>) {
        if (!out.add(rootId)) return
        val direct = childrenByParent[rootId] ?: return
        if (direct.isEmpty()) return
        var frontier = direct.toList()
        var depth = 0
        while (frontier.isNotEmpty() && depth++ < 8) {
            var next: ArrayList<Long>? = null
            for (cid in frontier) {
                if (!out.add(cid)) continue
                val grand = childrenByParent[cid]
                if (grand != null && grand.isNotEmpty()) {
                    val n = next ?: ArrayList<Long>().also { next = it }
                    n.addAll(grand)
                }
            }
            frontier = next ?: break
        }
    }

    private fun hasActiveLocalLinearKinematics(o: SimObject): Boolean = o.parentId == 0L && (
        o.velocity.dot(o.velocity) > KINEMATICS_EPS_SQ ||
            o.acceleration.dot(o.acceleration) > KINEMATICS_EPS_SQ
        )

    private fun hasActiveLocalAngularKinematics(o: SimObject): Boolean = (o.parentId == 0L || !o.isAvatar) &&
        o.angularVelocity.dot(o.angularVelocity) > KINEMATICS_EPS_SQ

    private fun hasActiveLocalKinematics(o: SimObject): Boolean = hasActiveLocalLinearKinematics(o) || hasActiveLocalAngularKinematics(o)

    private fun interpolatedLocalTransform(o: SimObject, nowNanos: Long): Pair<Vec3, Quat> {
        val st = motionStates[o.localId]
        val hasLinear = hasActiveLocalLinearKinematics(o)
        val hasAngular = hasActiveLocalAngularKinematics(o)
        if (!hasLinear && !hasAngular && (st == null || !st.hasError)) {
            return o.position to o.rotation
        }
        val ts = st?.timestampNanos ?: o.motionTimestampNanos
        val rawDt = if (ts > 0L) ((nowNanos - ts) * 1e-9).toFloat().coerceAtLeast(0f) else 0f
        val dt = rawDt.coerceAtMost(MAX_EXTRAPOLATION_SECONDS)
        val extrapPos = if (hasLinear && dt > 0f) {
            o.position + o.velocity * dt + o.acceleration * (0.5f * dt * dt)
        } else {
            o.position
        }
        val extrapRot = if (hasAngular && dt > 0f) {
            o.rotation.stepAngularVelocity(o.angularVelocity, dt)
        } else {
            o.rotation
        }
        if (st == null || !st.hasError || rawDt >= ERROR_SETTLE_SECONDS) {
            return extrapPos to extrapRot
        }
        val decay = exp((-rawDt / ERROR_DECAY_TAU_SECONDS).toDouble()).toFloat()
        val finalPos = if (st.hasPosError) extrapPos + st.posError * decay else extrapPos
        val finalRot = if (st.hasRotError) {
            (Quat.slerp(Quat.IDENTITY, st.rotError, decay) * extrapRot).normalized()
        } else {
            extrapRot
        }
        return finalPos to finalRot
    }

    private fun recordMotionState(prev: SimObject?, next: SimObject, nowNanos: Long) {
        val hasKinematics = hasActiveLocalKinematics(next)
        if (prev == null || prev.parentId != next.parentId) {
            motionStates.remove(next.localId)
            if (hasKinematics) activeMovingIds.add(next.localId) else activeMovingIds.remove(next.localId)
            return
        }
        val (predPos, predRot) = interpolatedLocalTransform(prev, nowNanos)
        val posDiff = predPos - next.position
        val posErrLen = posDiff.length()
        if (!posErrLen.isFinite() || posErrLen > MAX_SMOOTH_ERROR_METERS) {
            motionStates.remove(next.localId)
            if (hasKinematics) activeMovingIds.add(next.localId) else activeMovingIds.remove(next.localId)
            return
        }
        var rotDiff = (predRot * next.rotation.inverse()).normalized()
        if (rotDiff.w < 0f) {
            rotDiff = Quat(-rotDiff.x, -rotDiff.y, -rotDiff.z, -rotDiff.w)
        }
        val hasPosError = posErrLen > POS_ERROR_EPS
        val hasRotError = (1f - rotDiff.w) > ROT_ERROR_EPS
        if (hasPosError || hasRotError) {
            motionStates[next.localId] = MotionState(
                timestampNanos = nowNanos,
                posError = if (hasPosError) posDiff else Vec3.ZERO,
                rotError = if (hasRotError) rotDiff else Quat.IDENTITY,
                hasPosError = hasPosError,
                hasRotError = hasRotError,
            )
            activeMovingIds.add(next.localId)
        } else {
            motionStates.remove(next.localId)
            if (hasKinematics) activeMovingIds.add(next.localId) else activeMovingIds.remove(next.localId)
        }
    }

    /** Region-space position and rotation of an object, composing a linkset's parents. Null if a parent is unknown. */
    fun worldTransform(o: SimObject): Pair<Vec3, Quat>? {
        var pos = o.position
        var rot = o.rotation
        var cur = o
        var depth = 0
        while (cur.parentId != 0L) {
            val p = objects[cur.parentId] ?: return null
            pos = p.position + p.rotation.rotate(pos)
            rot = p.rotation * rot
            cur = p
            if (++depth > 8) return null
        }
        return pos to rot
    }

    /**
     * Computes the region-space position of [o], composing a linkset's parents without allocating
     * a [Pair], [Vec3], or [Quat], writing `(x, y, z)` into [out] starting at [offset].
     * Returns `true` when the parent chain resolves, or `false` if a parent is unknown or cyclic.
     */
    fun worldPosition(o: SimObject, out: FloatArray, offset: Int = 0): Boolean {
        var px = o.position.x
        var py = o.position.y
        var pz = o.position.z
        var cur = o
        var depth = 0
        while (cur.parentId != 0L) {
            val p = objects[cur.parentId] ?: return false
            val q = p.rotation
            val tx = 2f * (q.y * pz - q.z * py)
            val ty = 2f * (q.z * px - q.x * pz)
            val tz = 2f * (q.x * py - q.y * px)
            val rx = px + q.w * tx + (q.y * tz - q.z * ty)
            val ry = py + q.w * ty + (q.z * tx - q.x * tz)
            val rz = pz + q.w * tz + (q.x * ty - q.y * tx)
            px = p.position.x + rx
            py = p.position.y + ry
            pz = p.position.z + rz
            cur = p
            if (++depth > 8) return false
        }
        out[offset] = px
        out[offset + 1] = py
        out[offset + 2] = pz
        return true
    }

    /**
     * Resolves the non-avatar linkset root for [o]: for worn attachments returns the attachment
     * root (never the avatar), for world objects returns [root] when non-avatar, and returns
     * null for avatars themselves or when the parent chain is broken.
     */
    fun linksetRoot(o: SimObject): SimObject? {
        if (o.isAvatar) return null
        val resolved = attachmentRoot(o) ?: root(o) ?: return null
        return if (resolved.isAvatar) null else resolved
    }

    /**
     * Deterministic linkset membership for [o]: resolves the non-avatar linkset root via
     * [linksetRoot] (`attachmentRoot(o) ?: root(o)`) and returns the root first followed by
     * all non-avatar descendants sorted by [SimObject.localId] ascending.
     *
     * Seated avatars (and their worn attachments) are excluded from the returned list. Returns
     * `emptyList()` when [o] is an avatar, or `listOf(o)` if the parent chain is broken.
     */
    fun linksetMembers(o: SimObject): List<SimObject> {
        if (o.isAvatar) return emptyList()
        val rootObj = linksetRoot(o) ?: return listOf(o)
        val visited = HashSet<Long>()
        visited.add(rootObj.localId)
        val descendants = ArrayList<SimObject>()
        var frontier = ArrayList<Long>()
        childrenByParent[rootObj.localId]?.forEach { cid ->
            if (!visited.add(cid)) return@forEach
            val child = objects[cid] ?: return@forEach
            if (child.isAvatar) return@forEach
            descendants += child
            frontier += child.localId
        }
        var depth = 1
        while (frontier.isNotEmpty() && depth++ <= 8) {
            var next: ArrayList<Long>? = null
            for (i in 0 until frontier.size) {
                val children = childrenByParent[frontier[i]] ?: continue
                for (cid in children) {
                    if (!visited.add(cid)) continue
                    val child = objects[cid] ?: continue
                    if (child.isAvatar) continue
                    descendants += child
                    val n = next ?: ArrayList<Long>().also { next = it }
                    n += child.localId
                }
            }
            frontier = next ?: break
        }
        if (descendants.size > 1) {
            descendants.sortBy { it.localId }
        }
        val out = ArrayList<SimObject>(1 + descendants.size)
        out += rootObj
        out.addAll(descendants)
        return out
    }

    /** Every object in [root]'s linkset: the root itself plus all descendants, root first ($O(\text{members})$). */
    fun members(root: SimObject): List<SimObject> {
        val out = ArrayList<SimObject>()
        collectLinksetSubtree(root, out)
        return out
    }

    /**
     * [o]'s position and rotation in [root]'s local frame, composing the parent
     * chain from [o] up to and including [root]'s own transform — the HUD-space
     * placement [HudLayout] works in (Lumiya's DrawableHUD accumulates the same
     * chain from an identity stack). Null when the chain is broken or [o] is
     * not under [root].
     */
    fun relativeTransform(o: SimObject, root: SimObject): Pair<Vec3, Quat>? {
        var pos = o.position
        var rot = o.rotation
        var cur = o
        var depth = 0
        while (cur.localId != root.localId) {
            val p = objects[cur.parentId] ?: return null
            pos = p.position + p.rotation.rotate(pos)
            rot = p.rotation * rot
            cur = p
            if (++depth > 8) return null
        }
        return pos to rot
    }

    /** The root of the linkset an object belongs to (itself if unlinked), or null if the chain is broken. */
    fun root(o: SimObject): SimObject? {
        var cur = o
        var depth = 0
        while (cur.parentId != 0L) {
            cur = objects[cur.parentId] ?: return null
            if (++depth > 8) return null
        }
        return cur
    }

    /**
     * If [o] is attached to an avatar (either the attachment root itself or a child prim of
     * an attachment linkset), returns the attachment root (the direct child of the avatar that
     * carries [SimObject.attachmentPoint]). Returns null for avatars themselves and world objects.
     */
    fun attachmentRoot(o: SimObject): SimObject? {
        if (o.parentId == 0L) return null
        var cur = o
        var depth = 0
        while (cur.parentId != 0L) {
            val parent = objects[cur.parentId] ?: return null
            if (parent.isAvatar) return cur
            cur = parent
            if (++depth > 8) return null
        }
        return null
    }

    private fun isAttachedObject(o: SimObject): Boolean {
        if (o.isAvatar) return false
        if (o.attachmentPoint != 0) return true
        if (o.parentId == 0L) return false
        var cur = o
        var depth = 0
        while (cur.parentId != 0L) {
            val parent = objects[cur.parentId] ?: return false
            if (parent.isAvatar || parent.attachmentPoint != 0) return true
            cur = parent
            if (++depth > 8) return false
        }
        return false
    }

    private fun recordKilledFullId(fullId: java.util.UUID, isAttached: Boolean) {
        val _ = killedFullIds.merge(fullId, isAttached) { prev, next -> prev || next }
    }

    /**
     * If [o] belongs to a rezzed or non-HUD attached Animesh linkset whose root (or an
     * ancestor prim, or [o] itself) carries [SimObject.isAnimesh], returns the highest
     * non-avatar Animesh prim in its hierarchy. Returns null for avatars, HUD attachments,
     * and non-Animesh objects.
     */
    fun animeshRoot(o: SimObject): SimObject? {
        if (o.isAvatar) return null
        val attachRoot = attachmentRoot(o)
        if (attachRoot != null && AttachmentPoint.isHud(attachRoot.attachmentPoint)) return null
        var cur: SimObject? = o
        var highestAnimesh: SimObject? = null
        var hops = 0
        while (cur != null && hops++ < 8) {
            if (cur.isAvatar) break
            if (cur.isAnimesh) highestAnimesh = cur
            if (cur.parentId == 0L) break
            cur = objects[cur.parentId]
        }
        return highestAnimesh
    }

    private fun collectBucket(ids: Set<Long>): List<SimObject> {
        if (ids.isEmpty()) return emptyList()
        val out = ArrayList<SimObject>(ids.size)
        for (id in ids) {
            objects[id]?.let { out += it }
        }
        return out
    }

    private fun collectLinksetSubtree(root: SimObject, out: MutableList<SimObject>) {
        val visited = HashSet<Long>()
        if (!visited.add(root.localId)) return
        out += root
        val directChildren = childrenByParent[root.localId]
        if (directChildren == null || directChildren.isEmpty()) return
        var frontier = ArrayList<Long>(directChildren.size)
        for (cid in directChildren) {
            val child = objects[cid] ?: continue
            out += child
            frontier += child.localId
        }
        var depth = 1
        while (frontier.isNotEmpty() && depth++ <= 8) {
            var next: ArrayList<Long>? = null
            for (i in 0 until frontier.size) {
                val children = childrenByParent[frontier[i]] ?: continue
                for (cid in children) {
                    if (!visited.add(cid)) continue
                    val child = objects[cid] ?: continue
                    out += child
                    val n = next ?: ArrayList<Long>().also { next = it }
                    n += child.localId
                }
            }
            frontier = next ?: break
        }
    }

    internal fun trackedParentCountForTest(): Int = childrenByParent.size

    internal fun pendingMediaCountForTest(): Int = pendingMedia.size

    private fun removeChildLink(parentId: Long, childId: Long) {
        childrenByParent.computeIfPresent(parentId) { _, children ->
            children.remove(childId)
            if (children.isEmpty()) null else children
        }
    }

    private fun onObjectReplaced(prev: SimObject?, next: SimObject) {
        if (prev != null) {
            prev.fullId?.let { oldUuid ->
                if (next.fullId != oldUuid) fullIdToLocalId.remove(oldUuid, prev.localId)
            }
            prev.attachItemId?.let { oldAttachId ->
                if (next.attachItemId != oldAttachId || next.parentId != prev.parentId) {
                    attachItemToLocalId.remove(AttachItemKey(prev.parentId, oldAttachId), prev.localId)
                }
            }
            if (prev.parentId != 0L && prev.parentId != next.parentId) {
                removeChildLink(prev.parentId, prev.localId)
            }
        }
        next.fullId?.let { fullIdToLocalId[it] = next.localId }
        next.attachItemId?.let { attachItemToLocalId[AttachItemKey(next.parentId, it)] = next.localId }
        if (next.parentId != 0L) {
            childrenByParent.computeIfAbsent(next.parentId) { ConcurrentHashMap.newKeySet() }.add(next.localId)
        }
        if (next.isAvatar) avatarIds += next.localId else avatarIds.remove(next.localId)
        if (next.light != null) lightIds += next.localId else lightIds.remove(next.localId)
        if (next.reflectionProbe != null) reflectionProbeIds += next.localId else reflectionProbeIds.remove(next.localId)
        if (next.particles != null) particleIds += next.localId else particleIds.remove(next.localId)
        if (next.sound != null) soundIds += next.localId else soundIds.remove(next.localId)
        if (!next.isAvatar && next.hasVisibleHoverText) hoverTextIds += next.localId else hoverTextIds.remove(next.localId)
        reindexSingleAndDescendants(next)
    }

    private fun isLightRelevantReplacement(prev: SimObject?, next: SimObject): Boolean {
        if (prev?.light != next.light) return true
        if (next.light != null) {
            if (prev == null ||
                prev.lightImage != next.lightImage ||
                prev.position != next.position ||
                prev.rotation != next.rotation ||
                prev.parentId != next.parentId ||
                prev.scale != next.scale
            ) {
                return true
            }
        }
        val transformOrParentChanged = prev == null ||
            prev.position != next.position ||
            prev.rotation != next.rotation ||
            prev.parentId != next.parentId
        return transformOrParentChanged && hasLightDescendant(next.localId)
    }

    private fun hasLightDescendant(rootId: Long): Boolean {
        if (lightIds.isEmpty()) return false
        val direct = childrenByParent[rootId] ?: return false
        if (direct.isEmpty()) return false
        var frontier: ArrayList<Long>? = null
        for (cid in direct) {
            if (cid in lightIds) return true
            val grand = childrenByParent[cid]
            if (grand != null && grand.isNotEmpty()) {
                val list = frontier ?: ArrayList<Long>().also { frontier = it }
                list.addAll(grand)
            }
        }
        var current = frontier ?: return false
        var depth = 1
        while (current.isNotEmpty() && depth++ < 8) {
            var next: ArrayList<Long>? = null
            for (i in 0 until current.size) {
                val cid = current[i]
                if (cid in lightIds) return true
                val grand = childrenByParent[cid]
                if (grand != null && grand.isNotEmpty()) {
                    val list = next ?: ArrayList<Long>().also { next = it }
                    list.addAll(grand)
                }
            }
            current = next ?: break
        }
        return false
    }

    private data class DescendantCleanupResult(
        val structuralChanged: Boolean,
        val appearanceChanged: Boolean,
        val lightChanged: Boolean,
        val removedFullIds: Set<java.util.UUID> = emptySet(),
    )

    private data class DescendantFrontierEntry(
        val localId: Long,
        val parentWorldTransform: Pair<Vec3, Quat>?,
        val ancestorAttached: Boolean,
    )

    private fun removeObjectAndDescendants(
        removed: SimObject,
        rootWorldTransform: Pair<Vec3, Quat>?,
        nowNanos: Long,
        wasAttached: Boolean,
    ): DescendantCleanupResult {
        val removedLight = removed.light != null
        if (removed.parentId != 0L) {
            removeChildLink(removed.parentId, removed.localId)
        }
        val descendants = removeOrphanedDescendants(
            rootLocalId = removed.localId,
            rootWorldTransform = rootWorldTransform,
            nowNanos = nowNanos,
            ancestorAttached = wasAttached,
        )
        val removedAppearance = cleanUpRemovedObject(
            removed = removed,
            isAttached = wasAttached,
            descendantFullIds = descendants.removedFullIds,
        )
        return DescendantCleanupResult(
            structuralChanged = true,
            appearanceChanged = removedAppearance || descendants.appearanceChanged,
            lightChanged = removedLight || descendants.lightChanged,
            removedFullIds = descendants.removedFullIds,
        )
    }

    private fun removeOrphanedDescendants(
        rootLocalId: Long,
        rootWorldTransform: Pair<Vec3, Quat>?,
        nowNanos: Long,
        ancestorAttached: Boolean,
    ): DescendantCleanupResult {
        val initialChildren = childrenByParent.remove(rootLocalId)?.toList().orEmpty()
        if (initialChildren.isEmpty()) {
            return DescendantCleanupResult(
                structuralChanged = false,
                appearanceChanged = false,
                lightChanged = false,
            )
        }
        var structuralChanged = false
        var appearanceChanged = false
        var lightChanged = false
        val removedFullIds = LinkedHashSet<java.util.UUID>()
        val visited = HashSet<Long>()
        var frontier = initialChildren.map { DescendantFrontierEntry(it, rootWorldTransform, ancestorAttached) }
        var depth = 0
        while (frontier.isNotEmpty() && depth++ <= 8) {
            val next = ArrayList<DescendantFrontierEntry>()
            for (entry in frontier) {
                val cid = entry.localId
                if (!visited.add(cid)) continue
                val existing = objects[cid]
                if (existing != null && existing.isAvatar) {
                    val parentWorld = entry.parentWorldTransform
                    val (bakedPos, bakedRot) = if (parentWorld != null) {
                        val (pPos, pRot) = parentWorld
                        (pPos + pRot.rotate(existing.position)) to (pRot * existing.rotation).normalized()
                    } else {
                        existing.position to existing.rotation
                    }
                    objects[cid] = existing.copy(
                        parentId = 0L,
                        position = bakedPos,
                        rotation = bakedRot,
                        velocity = Vec3.ZERO,
                        acceleration = Vec3.ZERO,
                        angularVelocity = Vec3.ZERO,
                        motionTimestampNanos = nowNanos,
                    )
                    motionStates.remove(cid)
                    activeMovingIds.remove(cid)
                    structuralChanged = true
                    if (parentWorld == null && hasLightDescendant(cid)) {
                        lightChanged = true
                    }
                    continue
                }
                val childWorldTransform = if (entry.parentWorldTransform != null && existing != null) {
                    val (pPos, pRot) = entry.parentWorldTransform
                    (pPos + pRot.rotate(existing.position)) to (pRot * existing.rotation).normalized()
                } else {
                    null
                }
                val childObj = objects.remove(cid)
                motionStates.remove(cid)
                activeMovingIds.remove(cid)
                overrides.remove(cid)
                dirtyMediaLocalIds.remove(cid)
                dirtyWaterLocalIds.remove(cid)
                avatarIds.remove(cid)
                val removedLightId = lightIds.remove(cid)
                if (removedLightId || childObj?.light != null) {
                    lightChanged = true
                }
                reflectionProbeIds.remove(cid)
                particleIds.remove(cid)
                animeshIds.remove(cid)
                soundIds.remove(cid)
                hoverTextIds.remove(cid)
                worldSpatialIndex.remove(cid)
                structuralChanged = true
                val childAttached = entry.ancestorAttached || (childObj != null && childObj.attachmentPoint != 0)
                if (childObj != null) {
                    childObj.fullId?.let { removedFullIds.add(it) }
                    if (cleanUpRemovedObject(childObj, isAttached = childAttached)) {
                        appearanceChanged = true
                    }
                }
                childrenByParent.remove(cid)?.forEach { grandChildId ->
                    next.add(DescendantFrontierEntry(grandChildId, childWorldTransform, childAttached))
                }
            }
            frontier = next
        }
        return DescendantCleanupResult(
            structuralChanged = structuralChanged,
            appearanceChanged = appearanceChanged,
            lightChanged = lightChanged,
            removedFullIds = removedFullIds,
        )
    }

    private fun cleanUpRemovedObject(
        removed: SimObject,
        isAttached: Boolean,
        descendantFullIds: Set<java.util.UUID> = emptySet(),
    ): Boolean {
        removed.fullId?.let { fullId ->
            fullIdToLocalId.remove(fullId, removed.localId)
            pendingMedia.remove(fullId)
            objectAnimations.remove(fullId)
            recordKilledFullId(fullId, isAttached)
        }
        removed.attachItemId?.let { attachId ->
            attachItemToLocalId.remove(AttachItemKey(removed.parentId, attachId), removed.localId)
        }
        avatarIds.remove(removed.localId)
        lightIds.remove(removed.localId)
        reflectionProbeIds.remove(removed.localId)
        particleIds.remove(removed.localId)
        animeshIds.remove(removed.localId)
        soundIds.remove(removed.localId)
        hoverTextIds.remove(removed.localId)
        dirtyMediaLocalIds.remove(removed.localId)
        dirtyWaterLocalIds.remove(removed.localId)
        worldSpatialIndex.remove(removed.localId)
        val removedAttachItemId = removed.attachItemId
        if ((removedAttachItemId != null || removed.isTemporaryOnRez) && removed.parentId != 0L && removed.attachmentPoint > 0) {
            enqueueAttachmentLifecycleEvent(
                AttachmentLifecycleEvent.Detached(
                    localId = removed.localId,
                    fullId = removed.fullId,
                    parentId = removed.parentId,
                    attachmentPoint = removed.attachmentPoint,
                    attachItemId = removedAttachItemId,
                    isTemporary = removed.isTemporaryOnRez,
                    descendantFullIds = descendantFullIds,
                ),
            )
        }
        if (removed.isAvatar && removed.fullId != null) {
            serverAvatarAnimations.remove(removed.fullId)
            localPreviewAnimations.remove(removed.fullId)
            val removedRecent = recentAvatarAnimations.remove(removed.fullId) != null
            return avatarStates.remove(removed.fullId) != null || removedRecent
        }
        return false
    }

    private fun reindexSingleAndDescendants(rootObj: SimObject) {
        updateSingleSpatialAndAnimesh(rootObj, refreshAnimeshRoot = true)
        var frontier = childrenByParent[rootObj.localId]?.toList().orEmpty()
        var depth = 0
        while (frontier.isNotEmpty() && depth++ < 8) {
            val next = ArrayList<Long>()
            for (cid in frontier) {
                val child = objects[cid] ?: continue
                updateSingleSpatialAndAnimesh(child, refreshAnimeshRoot = false)
                childrenByParent[cid]?.let { next.addAll(it) }
            }
            frontier = next
        }
    }

    private fun emitAttachmentLifecycleEvents(prev: SimObject?, incoming: SimObject) {
        val prevAttachItemId = prev?.attachItemId
        if (
            prev != null &&
            (prevAttachItemId != null || prev.isTemporaryOnRez) &&
            prev.parentId != 0L &&
            prev.attachmentPoint > 0 &&
            (
                incoming.attachmentPoint == 0 ||
                    incoming.attachItemId != prevAttachItemId ||
                    incoming.parentId != prev.parentId
                )
        ) {
            enqueueAttachmentLifecycleEvent(
                AttachmentLifecycleEvent.Detached(
                    localId = prev.localId,
                    fullId = prev.fullId,
                    parentId = prev.parentId,
                    attachmentPoint = prev.attachmentPoint,
                    attachItemId = prevAttachItemId,
                    isTemporary = prev.isTemporaryOnRez,
                ),
            )
        }
        val incomingAttachItemId = incoming.attachItemId
        if (
            (incomingAttachItemId != null || incoming.isTemporaryOnRez) &&
            incoming.parentId != 0L &&
            incoming.attachmentPoint > 0 &&
            (
                prev == null ||
                    prev.attachItemId != incomingAttachItemId ||
                    prev.parentId != incoming.parentId ||
                    prev.attachmentPoint != incoming.attachmentPoint ||
                    prev.isTemporaryOnRez != incoming.isTemporaryOnRez
                )
        ) {
            enqueueAttachmentLifecycleEvent(
                AttachmentLifecycleEvent.Attached(
                    localId = incoming.localId,
                    fullId = incoming.fullId,
                    parentId = incoming.parentId,
                    attachmentPoint = incoming.attachmentPoint,
                    attachItemId = incomingAttachItemId,
                    isTemporary = incoming.isTemporaryOnRez,
                ),
            )
        }
    }

    private fun recordMediaAndWaterDirty(prev: SimObject?, next: SimObject) {
        if (prev?.fullId != null && prev.fullId != next.fullId) {
            recordKilledFullId(prev.fullId, isAttached = isAttachedObject(prev))
        }
        val mediaChanged = if (prev == null) {
            next.mediaVersion != null
        } else {
            prev.mediaVersion != next.mediaVersion || (prev.fullId != next.fullId && next.mediaVersion != null)
        }
        if (mediaChanged) {
            dirtyMediaLocalIds.add(next.localId)
        }

        val attachmentLinkChanged = prev != null && (
            prev.parentId != next.parentId ||
                prev.attachmentPoint != next.attachmentPoint ||
                prev.isAvatar != next.isAvatar
            )
        val waterChanged = if (prev == null) {
            next.text != null
        } else {
            prev.text != next.text || attachmentLinkChanged || prev.fullId != next.fullId
        }
        if (waterChanged) {
            dirtyWaterLocalIds.add(next.localId)
        }
        if (attachmentLinkChanged) {
            var frontier = childrenByParent[next.localId]?.toList().orEmpty()
            var depth = 0
            while (frontier.isNotEmpty() && depth++ < 8) {
                val nextFrontier = ArrayList<Long>()
                for (cid in frontier) {
                    val child = objects[cid] ?: continue
                    if (child.text != null) dirtyWaterLocalIds.add(cid)
                    childrenByParent[cid]?.let { nextFrontier.addAll(it) }
                }
                frontier = nextFrontier
            }
        }
    }

    private fun rawSpatialRadius(obj: SimObject): Float {
        val pad = if (
            abs(obj.params.shearX) > 1e-4f ||
            abs(obj.params.shearY) > 1e-4f ||
            abs(obj.params.radiusOffset) > 1e-4f
        ) {
            0.65f
        } else {
            0.5f
        }
        return pad * obj.scale.length()
    }

    /**
     * Compute the spatial bounding radius for [obj], expanding non-HUD Animesh roots and mesh
     * children to at least [ANIMESH_MIN_SPATIAL_RADIUS] and the maximum extent of the Animesh
     * root and its child prims.
     */
    fun spatialBoundingRadius(
        obj: SimObject,
        resolvedAnimeshRoot: SimObject? = animeshRoot(obj),
    ): Float {
        val isAnimeshAnchored = resolvedAnimeshRoot != null &&
            (resolvedAnimeshRoot.localId == obj.localId || obj.sculpt?.kind == SculptKind.MESH)
        if (!isAnimeshAnchored) {
            return rawSpatialRadius(obj).coerceAtLeast(1f)
        }
        var maxRadius = maxOf(
            ANIMESH_MIN_SPATIAL_RADIUS,
            rawSpatialRadius(resolvedAnimeshRoot),
            rawSpatialRadius(obj),
        )
        val directChildren = childrenByParent[resolvedAnimeshRoot.localId] ?: return maxRadius
        var deepFrontier: ArrayList<Long>? = null
        for (cid in directChildren) {
            val child = objects[cid] ?: continue
            val childRadius = rawSpatialRadius(child)
            if (childRadius > maxRadius) maxRadius = childRadius
            val grandChildren = childrenByParent[cid]
            if (grandChildren != null && grandChildren.isNotEmpty()) {
                val dst = deepFrontier ?: ArrayList<Long>().also { deepFrontier = it }
                dst.addAll(grandChildren)
            }
        }
        var frontier = deepFrontier
        var depth = 1
        while (frontier != null && frontier.isNotEmpty() && depth++ < 8) {
            var next: ArrayList<Long>? = null
            for (i in 0 until frontier.size) {
                val cid = frontier[i]
                val child = objects[cid] ?: continue
                val childRadius = rawSpatialRadius(child)
                if (childRadius > maxRadius) maxRadius = childRadius
                val grandChildren = childrenByParent[cid]
                if (grandChildren != null && grandChildren.isNotEmpty()) {
                    val dst = next ?: ArrayList<Long>().also { next = it }
                    dst.addAll(grandChildren)
                }
            }
            frontier = next
        }
        return maxRadius
    }

    private fun isAttachedOrHasAttachedAncestor(obj: SimObject): Boolean {
        if (obj.attachmentPoint != 0) return true
        var cur = obj
        var depth = 0
        while (cur.parentId != 0L && depth++ < 8) {
            val parent = objects[cur.parentId] ?: break
            if (parent.isAvatar || parent.attachmentPoint != 0) return true
            cur = parent
        }
        return false
    }

    private fun upsertOrRemoveSpatialEntry(obj: SimObject, resolvedAnimeshRoot: SimObject? = animeshRoot(obj)) {
        if (obj.isAvatar || isAttachedOrHasAttachedAncestor(obj)) {
            worldSpatialIndex.remove(obj.localId)
            return
        }
        val anchorObj = if (
            resolvedAnimeshRoot != null &&
            resolvedAnimeshRoot.localId != obj.localId &&
            obj.sculpt?.kind == SculptKind.MESH
        ) {
            resolvedAnimeshRoot
        } else {
            obj
        }
        val wt = worldTransform(anchorObj)
        if (wt != null) {
            val radius = spatialBoundingRadius(obj, resolvedAnimeshRoot)
            worldSpatialIndex.upsert(obj.localId, wt.first.x, wt.first.y, wt.first.z, radius)
        } else {
            worldSpatialIndex.remove(obj.localId)
        }
    }

    private fun refreshAnimeshLinksetSpatialEntries(root: SimObject) {
        if (root.isAvatar || isAttachedOrHasAttachedAncestor(root)) return
        val rootWt = worldTransform(root) ?: return
        val radius = spatialBoundingRadius(root, root)
        worldSpatialIndex.upsert(root.localId, rootWt.first.x, rootWt.first.y, rootWt.first.z, radius)
        val childIds = childrenByParent[root.localId] ?: return
        var frontier = childIds.toList()
        var depth = 0
        while (frontier.isNotEmpty() && depth++ < 8) {
            val next = ArrayList<Long>()
            for (cid in frontier) {
                val child = objects[cid] ?: continue
                if (!child.isAvatar && !isAttachedOrHasAttachedAncestor(child) && child.sculpt?.kind == SculptKind.MESH) {
                    worldSpatialIndex.upsert(child.localId, rootWt.first.x, rootWt.first.y, rootWt.first.z, radius)
                }
                childrenByParent[cid]?.let { next.addAll(it) }
            }
            frontier = next
        }
    }

    private fun updateSpatialSubtree(rootObj: SimObject, movedIdsOut: MutableList<Long>) {
        movedIdsOut += rootObj.localId
        upsertOrRemoveSpatialEntry(rootObj)
        val childIds = childrenByParent[rootObj.localId] ?: return
        var frontier = childIds.toList()
        var depth = 0
        while (frontier.isNotEmpty() && depth++ < 8) {
            val next = ArrayList<Long>()
            for (cid in frontier) {
                val child = objects[cid] ?: continue
                movedIdsOut += cid
                upsertOrRemoveSpatialEntry(child)
                childrenByParent[cid]?.let { next.addAll(it) }
            }
            frontier = next
        }
    }

    private fun hasMeshInLinkset(root: SimObject): Boolean {
        if (root.sculpt?.kind == SculptKind.MESH) return true
        var frontier = childrenByParent[root.localId]?.toList().orEmpty()
        var depth = 0
        while (frontier.isNotEmpty() && depth++ < 8) {
            val next = ArrayList<Long>()
            for (cid in frontier) {
                val child = objects[cid] ?: continue
                if (child.sculpt?.kind == SculptKind.MESH) return true
                childrenByParent[cid]?.let { next.addAll(it) }
            }
            frontier = next
        }
        return false
    }

    private fun updateSingleSpatialAndAnimesh(obj: SimObject, refreshAnimeshRoot: Boolean = true) {
        if (obj.isAvatar) {
            worldSpatialIndex.remove(obj.localId)
            animeshIds.remove(obj.localId)
            return
        }
        val attachRoot = attachmentRoot(obj)
        val root = animeshRoot(obj)
        if (root != null && root.localId == obj.localId && hasMeshInLinkset(obj)) {
            animeshIds += obj.localId
        } else {
            animeshIds.remove(obj.localId)
            if (root != null && root.localId != obj.localId) {
                if (hasMeshInLinkset(root)) {
                    animeshIds += root.localId
                } else {
                    animeshIds.remove(root.localId)
                }
            }
        }
        if (attachRoot != null) {
            worldSpatialIndex.remove(obj.localId)
            return
        }
        upsertOrRemoveSpatialEntry(obj, root)
        if (refreshAnimeshRoot && root != null && root.localId != obj.localId) {
            refreshAnimeshLinksetSpatialEntries(root)
        }
    }

    /** Simulator-driven attachment lifecycle event emitted by [SceneStore.process]. */
    sealed interface AttachmentLifecycleEvent {
        val localId: Long
        val fullId: java.util.UUID?
        val parentId: Long
        val attachmentPoint: Int
        val attachItemId: java.util.UUID?
        val isTemporary: Boolean

        data class Attached(
            override val localId: Long,
            override val fullId: java.util.UUID?,
            override val parentId: Long,
            override val attachmentPoint: Int,
            override val attachItemId: java.util.UUID?,
            override val isTemporary: Boolean = false,
        ) : AttachmentLifecycleEvent

        data class Detached(
            override val localId: Long,
            override val fullId: java.util.UUID?,
            override val parentId: Long,
            override val attachmentPoint: Int,
            override val attachItemId: java.util.UUID?,
            override val isTemporary: Boolean = false,
            val descendantFullIds: Set<java.util.UUID> = emptySet(),
        ) : AttachmentLifecycleEvent
    }

    companion object {
        const val LOCAL_PREVIEW_SEQ_BASE = 1_000_000_000
        const val MAX_RECENT_ANIMATION_HISTORY = 100
        const val MAX_DIRTY_MOTION_IDS = 2_048
        private const val MAX_ATTACHMENT_LIFECYCLE_EVENTS = 512
        const val MAX_EXTRAPOLATION_SECONDS = 0.5f
        const val ERROR_DECAY_TAU_SECONDS = 0.10f
        const val ERROR_SETTLE_SECONDS = 0.8f
        const val MAX_SMOOTH_ERROR_METERS = 5.0f
        private const val POS_ERROR_EPS = 1e-4f
        private const val ROT_ERROR_EPS = 1e-6f
        private const val KINEMATICS_EPS_SQ = 1e-6f
        private const val ANIMESH_MIN_SPATIAL_RADIUS = 2.8f
        private val EMPTY_LONG_ARRAY = LongArray(0)
    }
}
