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
import kotlin.math.exp

/**
 * The objects of the current region as the simulator described them. Pure state: it neither
 * draws nor talks to the network. [version] changes whenever the set or any object changes;
 * [structuralVersion] changes only on topology, appearance, media, override, or texture-bearing
 * updates (not texture-free motion updates).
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

    private val objects = ConcurrentHashMap<Long, SimObject>()
    private val fullIdToLocalId = ConcurrentHashMap<java.util.UUID, Long>()
    private val attachItemIdToLocalId = ConcurrentHashMap<java.util.UUID, Long>()
    private val avatarIds = ConcurrentHashMap.newKeySet<Long>()
    private val lightIds = ConcurrentHashMap.newKeySet<Long>()
    private val particleIds = ConcurrentHashMap.newKeySet<Long>()
    private val animeshIds = ConcurrentHashMap.newKeySet<Long>()
    private val soundIds = ConcurrentHashMap.newKeySet<Long>()
    private val hoverTextIds = ConcurrentHashMap.newKeySet<Long>()
    private val childrenByParent = ConcurrentHashMap<Long, MutableSet<Long>>()
    private val worldSpatialIndex = SpatialOctree()
    private val dirtyMediaLocalIds = ConcurrentHashMap.newKeySet<Long>()
    private val dirtyWaterLocalIds = ConcurrentHashMap.newKeySet<Long>()
    private val killedFullIds = ConcurrentHashMap.newKeySet<java.util.UUID>()
    private val attachmentLifecycleEvents = ConcurrentLinkedQueue<AttachmentLifecycleEvent>()
    private val motionStates = ConcurrentHashMap<Long, MotionState>()
    private val activeMovingIds = ConcurrentHashMap.newKeySet<Long>()
    private val motionQueues = Array(MotionConsumer.entries.size) { BoundedMotionQueue(MAX_DIRTY_MOTION_IDS) }

    @Volatile var version: Long = 0
        private set

    @Volatile var structuralVersion: Long = 0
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

    /** The attached object carrying this inventory [itemId] (`NameValue` `AttachItemID`), in O(1). */
    fun findByAttachItemId(itemId: java.util.UUID): SimObject? {
        val localId = attachItemIdToLocalId[itemId] ?: return null
        return objects[localId]?.takeIf { it.attachItemId == itemId }
    }

    /** Live avatars in the current region ($O(\text{avatars})$). */
    fun avatars(): List<SimObject> = collectBucket(avatarIds)

    /** Live punctual light emitters in the current region ($O(\text{lights})$). */
    fun lightObjects(): List<SimObject> = collectBucket(lightIds)

    /** Live particle emitters in the current region ($O(\text{emitters})$). */
    fun particleObjects(): List<SimObject> = collectBucket(particleIds)

    /** Live non-attachment Animesh objects ($O(\text{animesh})$). */
    fun animeshObjects(): List<SimObject> = collectBucket(animeshIds)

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

    /** Drain full UUIDs removed via `KillObject` (or replaced by a different fullId) since the last drain. */
    fun drainKilledFullIds(): Set<java.util.UUID> {
        if (killedFullIds.isEmpty()) return emptySet()
        val out = HashSet<java.util.UUID>()
        val it = killedFullIds.iterator()
        while (it.hasNext()) {
            out.add(it.next())
            it.remove()
        }
        return out
    }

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
            bumpStructuralVersion()
            version++
        }
    }

    fun clear() {
        objects.clear()
        fullIdToLocalId.clear()
        attachItemIdToLocalId.clear()
        avatarIds.clear()
        lightIds.clear()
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
        _appearanceRevision.update { it + 1L }
        bumpStructuralVersion()
        version++
    }

    /** Test helper: insert or replace [obj] directly and update spatial/type indices. */
    fun putForTest(obj: SimObject) {
        val now = clockNanos()
        val stamped = if (obj.motionTimestampNanos == 0L) obj.copy(motionTimestampNanos = now) else obj
        val prev = objects.put(stamped.localId, stamped)
        recordMotionState(prev, stamped, stamped.motionTimestampNanos)
        onObjectReplaced(prev, stamped)
        recordMediaAndWaterDirty(prev, stamped)
        bumpStructuralVersion()
        version++
    }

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
    ): Boolean {
        val parsedTe = runCatching { TextureEntry.parse(textureEntryBytes) }.getOrNull()
        var applied = false
        avatarStates.compute(avatarId) { _, prev ->
            if (enforceMonotonicCofVersion && prev != null && cofVersion < prev.cofVersion) {
                applied = false
                return@compute prev
            }
            applied = true
            val nextRev = (prev?.revision ?: 0L) + 1L
            val prevAuthoritativeTextures = prev?.authoritativeTexturesReceived == true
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
            val hasServerParams = (prev?.serverVisualParamsReceived == true) || (authoritative && visualParams.isNotEmpty())
            val hasAuthTextures = prevAuthoritativeTextures || (authoritative && parsedTe != null)
            (prev ?: AvatarAppearanceState(avatarId)).copy(
                textures = mergedTe,
                textureEntryBytes = if (textureEntryBytes.isNotEmpty() && !keepPrevAuthoritative) textureEntryBytes.copyOf() else (prev?.textureEntryBytes ?: ByteArray(0)),
                visualParams = if (visualParams.isNotEmpty()) visualParams.copyOf() else (prev?.visualParams ?: ByteArray(0)),
                appearanceVersion = appearanceVersion,
                cofVersion = cofVersion,
                hoverHeight = hoverHeight,
                revision = nextRev,
                serverVisualParamsReceived = hasServerParams,
                authoritativeTexturesReceived = hasAuthTextures,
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

    /** Apply one `AvatarAnimation` (High 20) update and bump [version] when the active animations or sources change. */
    fun applyAvatarAnimation(
        avatarId: java.util.UUID,
        animations: List<java.util.UUID>,
        animationSources: List<java.util.UUID> = emptyList(),
    ) {
        val cleanSources = animationSources.filter { it != app.linkpoint.core.net.Messages.NULL_UUID }.distinct()
        var changed = false
        avatarStates.compute(avatarId) { _, prev ->
            if (prev != null && prev.animations == animations && prev.animationSources == cleanSources) {
                prev
            } else {
                changed = true
                (prev ?: AvatarAppearanceState(avatarId)).copy(
                    animations = animations.toList(),
                    animationSources = cleanSources,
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
        val need = ArrayList<Long>()
        var structuralChanged = false
        var appearanceChanged = false
        for (c in ObjectDecoder.decode(rx.id, rx.body)) {
            when (c) {
                is ObjectChange.Full -> {
                    structuralChanged = true
                    val prev = objects[c.obj.localId]
                    val baseIncoming = if (
                        c.obj.attachItemId == null &&
                        prev?.attachItemId != null &&
                        prev.parentId == c.obj.parentId &&
                        prev.attachmentPoint == c.obj.attachmentPoint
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
                    recordMediaAndWaterDirty(prev, incoming)
                    val prevAttachItemId = prev?.attachItemId
                    if (
                        prev != null &&
                        prevAttachItemId != null &&
                        prev.parentId != 0L &&
                        prev.attachmentPoint > 0 &&
                        (incoming.attachItemId != prevAttachItemId || incoming.parentId != prev.parentId)
                    ) {
                        enqueueAttachmentLifecycleEvent(
                            AttachmentLifecycleEvent.Detached(
                                localId = prev.localId,
                                fullId = prev.fullId,
                                parentId = prev.parentId,
                                attachmentPoint = prev.attachmentPoint,
                                attachItemId = prevAttachItemId,
                            ),
                        )
                    }
                    val incomingAttachItemId = incoming.attachItemId
                    if (
                        incomingAttachItemId != null &&
                        incoming.parentId != 0L &&
                        incoming.attachmentPoint > 0 &&
                        (
                            prev == null ||
                                prev.attachItemId != incomingAttachItemId ||
                                prev.parentId != incoming.parentId ||
                                prev.attachmentPoint != incoming.attachmentPoint
                            )
                    ) {
                        enqueueAttachmentLifecycleEvent(
                            AttachmentLifecycleEvent.Attached(
                                localId = incoming.localId,
                                fullId = incoming.fullId,
                                parentId = incoming.parentId,
                                attachmentPoint = incoming.attachmentPoint,
                                attachItemId = incomingAttachItemId,
                            ),
                        )
                    }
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
                        recordMotionState(prevObj, updatedObj, now)
                        val movedIds = ArrayList<Long>(4)
                        updateSpatialSubtree(updatedObj, movedIds)
                        for (q in motionQueues) q.addAll(movedIds)
                    } else {
                        need.add(c.localId) // motion for an object we never heard of: ask for it
                    }
                }

                is ObjectChange.Killed -> {
                    val removed = objects.remove(c.localId)
                    motionStates.remove(c.localId)
                    activeMovingIds.remove(c.localId)
                    overrides.remove(c.localId)
                    if (removed != null) {
                        structuralChanged = true
                        onObjectRemoved(removed)
                        dirtyMediaLocalIds.remove(removed.localId)
                        dirtyWaterLocalIds.remove(removed.localId)
                        removed.fullId?.let { fullId ->
                            pendingMedia.remove(fullId)
                            killedFullIds.add(fullId)
                        }
                        val removedAttachItemId = removed.attachItemId
                        if (removedAttachItemId != null && removed.parentId != 0L && removed.attachmentPoint > 0) {
                            enqueueAttachmentLifecycleEvent(
                                AttachmentLifecycleEvent.Detached(
                                    localId = removed.localId,
                                    fullId = removed.fullId,
                                    parentId = removed.parentId,
                                    attachmentPoint = removed.attachmentPoint,
                                    attachItemId = removedAttachItemId,
                                ),
                            )
                        }
                        if (removed.isAvatar && removed.fullId != null) {
                            if (avatarStates.remove(removed.fullId) != null) {
                                appearanceChanged = true
                            }
                        }
                    }
                }

                is ObjectChange.NeedsFull -> need.addAll(c.localIds.filter { !objects.containsKey(it) })
            }
        }
        if (appearanceChanged) _appearanceRevision.update { it + 1L }
        if (structuralChanged) bumpStructuralVersion()
        version++
        return need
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
                if (next.attachItemId != oldAttachId) attachItemIdToLocalId.remove(oldAttachId, prev.localId)
            }
            if (prev.parentId != 0L && prev.parentId != next.parentId) {
                removeChildLink(prev.parentId, prev.localId)
            }
        }
        next.fullId?.let { fullIdToLocalId[it] = next.localId }
        next.attachItemId?.let { attachItemIdToLocalId[it] = next.localId }
        if (next.parentId != 0L) {
            childrenByParent.computeIfAbsent(next.parentId) { ConcurrentHashMap.newKeySet() }.add(next.localId)
        }
        if (next.isAvatar) avatarIds += next.localId else avatarIds.remove(next.localId)
        if (next.light != null) lightIds += next.localId else lightIds.remove(next.localId)
        if (next.particles != null) particleIds += next.localId else particleIds.remove(next.localId)
        if (next.sound != null) soundIds += next.localId else soundIds.remove(next.localId)
        if (!next.isAvatar && next.hasVisibleHoverText) hoverTextIds += next.localId else hoverTextIds.remove(next.localId)
        reindexSingleAndDescendants(next)
    }

    private fun onObjectRemoved(removed: SimObject) {
        removed.fullId?.let { fullIdToLocalId.remove(it, removed.localId) }
        removed.attachItemId?.let { attachItemIdToLocalId.remove(it, removed.localId) }
        avatarIds.remove(removed.localId)
        lightIds.remove(removed.localId)
        particleIds.remove(removed.localId)
        animeshIds.remove(removed.localId)
        soundIds.remove(removed.localId)
        hoverTextIds.remove(removed.localId)
        if (removed.parentId != 0L) {
            removeChildLink(removed.parentId, removed.localId)
        }
        worldSpatialIndex.remove(removed.localId)
        val initialChildren = childrenByParent.remove(removed.localId)?.toList().orEmpty()
        if (initialChildren.isEmpty()) return
        val visited = HashSet<Long>()
        var frontier = initialChildren
        var depth = 0
        while (frontier.isNotEmpty() && depth++ <= 8) {
            val next = ArrayList<Long>()
            for (cid in frontier) {
                if (!visited.add(cid)) continue
                worldSpatialIndex.remove(cid)
                animeshIds.remove(cid)
                childrenByParent[cid]?.let { next.addAll(it) }
            }
            frontier = next
        }
    }

    private fun reindexSingleAndDescendants(rootObj: SimObject) {
        updateSingleSpatialAndAnimesh(rootObj)
        var frontier = childrenByParent[rootObj.localId]?.toList().orEmpty()
        var depth = 0
        while (frontier.isNotEmpty() && depth++ < 8) {
            val next = ArrayList<Long>()
            for (cid in frontier) {
                val child = objects[cid] ?: continue
                updateSingleSpatialAndAnimesh(child)
                childrenByParent[cid]?.let { next.addAll(it) }
            }
            frontier = next
        }
    }

    private fun recordMediaAndWaterDirty(prev: SimObject?, next: SimObject) {
        if (prev?.fullId != null && prev.fullId != next.fullId) {
            killedFullIds.add(prev.fullId)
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

    private fun updateSpatialSubtree(rootObj: SimObject, movedIdsOut: MutableList<Long>) {
        movedIdsOut += rootObj.localId
        if (!rootObj.isAvatar && attachmentRoot(rootObj) == null) {
            val wt = worldTransform(rootObj)
            if (wt != null) {
                val radius = (0.5f * rootObj.scale.length()).coerceAtLeast(1f)
                worldSpatialIndex.upsert(rootObj.localId, wt.first.x, wt.first.y, wt.first.z, radius)
            }
        }
        val childIds = childrenByParent[rootObj.localId] ?: return
        var frontier = childIds.toList()
        var depth = 0
        while (frontier.isNotEmpty() && depth++ < 8) {
            val next = ArrayList<Long>()
            for (cid in frontier) {
                val child = objects[cid] ?: continue
                movedIdsOut += cid
                if (!child.isAvatar && attachmentRoot(child) == null) {
                    val wt = worldTransform(child)
                    if (wt != null) {
                        val radius = (0.5f * child.scale.length()).coerceAtLeast(1f)
                        worldSpatialIndex.upsert(child.localId, wt.first.x, wt.first.y, wt.first.z, radius)
                    }
                }
                childrenByParent[cid]?.let { next.addAll(it) }
            }
            frontier = next
        }
    }

    private fun updateSingleSpatialAndAnimesh(obj: SimObject) {
        if (obj.isAvatar) {
            worldSpatialIndex.remove(obj.localId)
            animeshIds.remove(obj.localId)
            return
        }
        val attachRoot = attachmentRoot(obj)
        if (attachRoot != null) {
            worldSpatialIndex.remove(obj.localId)
            animeshIds.remove(obj.localId)
            return
        }
        if (obj.isAnimesh && obj.sculpt?.kind == SculptKind.MESH) {
            animeshIds += obj.localId
        } else {
            animeshIds.remove(obj.localId)
        }
        val wt = worldTransform(obj)
        if (wt != null) {
            val radius = (0.5f * obj.scale.length()).coerceAtLeast(1f)
            worldSpatialIndex.upsert(obj.localId, wt.first.x, wt.first.y, wt.first.z, radius)
        } else {
            worldSpatialIndex.remove(obj.localId)
        }
    }

    /** Simulator-driven attachment lifecycle event emitted by [SceneStore.process]. */
    sealed interface AttachmentLifecycleEvent {
        val localId: Long
        val fullId: java.util.UUID?
        val parentId: Long
        val attachmentPoint: Int
        val attachItemId: java.util.UUID

        data class Attached(
            override val localId: Long,
            override val fullId: java.util.UUID?,
            override val parentId: Long,
            override val attachmentPoint: Int,
            override val attachItemId: java.util.UUID,
        ) : AttachmentLifecycleEvent

        data class Detached(
            override val localId: Long,
            override val fullId: java.util.UUID?,
            override val parentId: Long,
            override val attachmentPoint: Int,
            override val attachItemId: java.util.UUID,
        ) : AttachmentLifecycleEvent
    }

    companion object {
        const val MAX_DIRTY_MOTION_IDS = 2_048
        private const val MAX_ATTACHMENT_LIFECYCLE_EVENTS = 512
        const val MAX_EXTRAPOLATION_SECONDS = 0.5f
        const val ERROR_DECAY_TAU_SECONDS = 0.10f
        const val ERROR_SETTLE_SECONDS = 0.8f
        const val MAX_SMOOTH_ERROR_METERS = 5.0f
        private const val POS_ERROR_EPS = 1e-4f
        private const val ROT_ERROR_EPS = 1e-6f
        private const val KINEMATICS_EPS_SQ = 1e-6f
        private val EMPTY_LONG_ARRAY = LongArray(0)
    }
}
