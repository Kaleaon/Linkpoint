package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.HudPick
import app.linkpoint.core.scene.Vec3
import java.util.UUID

/** Stable identity key for a worn HUD across region transitions where simulator local IDs change. */
sealed interface HudStableKey {
    data class AttachItem(val attachItemId: UUID) : HudStableKey
    data class ObjectUuid(val fullId: UUID) : HudStableKey
    data class Local(val localId: Long) : HudStableKey

    val isDurable: Boolean
        get() = this is AttachItem || this is ObjectUuid
}

/**
 * Persisted per-HUD layout transform and manual-hide override for a durable [HudStableKey]
 * ([HudStableKey.AttachItem] or [HudStableKey.ObjectUuid]).
 */
data class PersistedHudEntry(
    val key: HudStableKey,
    val scaleFactor: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val hidden: Boolean = false,
)

/** Identity metadata for a worn HUD root prim in the current region. */
data class WornHudIdentity(
    val localId: Long,
    val attachItemId: UUID? = null,
    val fullId: UUID? = null,
) {
    fun stableKey(): HudStableKey = when {
        attachItemId != null && attachItemId != ZERO_UUID -> HudStableKey.AttachItem(attachItemId)
        fullId != null && fullId != ZERO_UUID -> HudStableKey.ObjectUuid(fullId)
        else -> HudStableKey.Local(localId)
    }

    private companion object {
        val ZERO_UUID = UUID(0L, 0L)
    }
}

/** Per-HUD layout transform (effective scale factor, pan offsets, and viewport edge padding). */
data class HudLayoutTransform(
    val scaleFactor: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val paddingH: Float = 0f,
    val paddingTop: Float = 0f,
    val paddingBottom: Float = 0f,
)

/** Result of hit-testing a visible HUD prim at a screen coordinate. */
data class HudPickHit(
    val hudRootId: Long,
    val point: AttachmentPoint,
    val pick: HudPick,
    val position: Vec3,
)

/**
 * Thread-safe multi-HUD visibility and per-HUD layout transform state shared between
 * `WorldRenderer` (Filament) and `GlesWorldRenderer` (GLES).
 *
 * - Maintains an ordered set of visible HUD root local IDs (`visibleHudIds`).
 * - Stores independent [HudLayoutTransform] overrides and manual-hide choices keyed by
 *   [HudStableKey] so preferences survive teleports and region crossings when simulator
 *   local IDs change.
 * - Tracks `activeEditHudId` for Adjust HUD mode (falls back to the topmost visible HUD).
 * - Auto-displays all newly worn non-hidden HUDs (including multiple HUDs at login) while
 *   respecting manual hides for already-worn HUDs and removing detached HUDs automatically.
 */
class MultiHudState(
    private val minScale: Float = DEFAULT_HUD_SCALE_MIN,
    private val maxScale: Float = DEFAULT_HUD_SCALE_MAX,
    private val maxOffset: Float = DEFAULT_HUD_OFFSET_MAX,
    private val maxPersistedEntries: Int = DEFAULT_MAX_PERSISTED_ENTRIES,
) {
    private val lock = Any()
    private val visible = LinkedHashSet<Long>()
    private val layouts = HashMap<HudStableKey, HudLayoutTransform>()
    private val manuallyHiddenKeys = HashSet<HudStableKey>()
    private val durableKeyLru = LinkedHashSet<HudStableKey>()
    private var lastWornKeys: Set<HudStableKey> = emptySet()
    private val localIdToKey = HashMap<Long, HudStableKey>()
    private var globalScaleFactor: Float = 1f
    private var globalPaddingH: Float = 0f
    private var globalPaddingTop: Float = 0f
    private var globalPaddingBottom: Float = 0f

    @Volatile var visibleHudIds: List<Long> = emptyList()
        private set

    @Volatile var activeEditHudId: Long? = null
        private set

    @Volatile var stateRevision: Long = 0L
        private set

    @Volatile var durableStateRevision: Long = 0L
        private set

    /** The HUD currently targeted for layout adjustment, or topmost visible HUD, or null. */
    val displayedHudId: Long?
        get() = activeEditHudId ?: visibleHudIds.lastOrNull()

    private fun keyFor(localId: Long): HudStableKey = localIdToKey[localId] ?: HudStableKey.Local(localId)

    private fun canUpgradeKey(from: HudStableKey, to: HudStableKey): Boolean = when (from) {
        is HudStableKey.Local -> to is HudStableKey.ObjectUuid || to is HudStableKey.AttachItem
        is HudStableKey.ObjectUuid -> to is HudStableKey.AttachItem
        is HudStableKey.AttachItem -> false
    }

    private fun isDefaultTransform(t: HudLayoutTransform): Boolean = kotlin.math.abs(t.scaleFactor - 1f) < PERSIST_FLOAT_EPSILON &&
        kotlin.math.abs(t.offsetX) < PERSIST_FLOAT_EPSILON &&
        kotlin.math.abs(t.offsetY) < PERSIST_FLOAT_EPSILON

    private fun hasDurableOverrideLocked(key: HudStableKey): Boolean = key.isDurable && (key in manuallyHiddenKeys || layouts[key]?.let { !isDefaultTransform(it) } == true)

    private fun syncDurableKeyLruLocked(key: HudStableKey) {
        if (!key.isDurable) return
        durableKeyLru.remove(key)
        if (hasDurableOverrideLocked(key)) {
            durableKeyLru.add(key)
            enforceDurableLruCapLocked()
        }
    }

    private fun enforceDurableLruCapLocked() {
        val cap = maxPersistedEntries.coerceAtLeast(1)
        while (durableKeyLru.size > cap) {
            val evictCandidate = durableKeyLru.firstOrNull { it !in lastWornKeys }
                ?: durableKeyLru.firstOrNull()
                ?: break
            durableKeyLru.remove(evictCandidate)
            layouts.remove(evictCandidate)
            manuallyHiddenKeys.remove(evictCandidate)
        }
    }

    fun transformFor(id: Long): HudLayoutTransform = synchronized(lock) {
        val raw = layouts[keyFor(id)] ?: HudLayoutTransform()
        val effectiveScale = (raw.scaleFactor * globalScaleFactor).coerceIn(minScale, maxScale)
        HudLayoutTransform(
            scaleFactor = effectiveScale,
            offsetX = raw.offsetX,
            offsetY = raw.offsetY,
            paddingH = globalPaddingH,
            paddingTop = globalPaddingTop,
            paddingBottom = globalPaddingBottom,
        )
    }

    fun layoutSnapshots(): Map<Long, HudLayoutTransform> = synchronized(lock) {
        val result = HashMap<Long, HudLayoutTransform>(layouts.size)
        for ((localId, key) in localIdToKey) {
            val transform = layouts[key]
            if (transform != null) {
                result[localId] = transform
            }
        }
        for ((key, transform) in layouts) {
            if (key is HudStableKey.Local && key.localId !in result) {
                result[key.localId] = transform
            }
        }
        result
    }

    fun activeTransform(): HudLayoutTransform {
        val target = displayedHudId ?: return HudLayoutTransform(
            scaleFactor = globalScaleFactor.coerceIn(minScale, maxScale),
            paddingH = globalPaddingH,
            paddingTop = globalPaddingTop,
            paddingBottom = globalPaddingBottom,
        )
        return transformFor(target)
    }

    /**
     * Updates the global HUD scale multiplier and normalized viewport edge padding applied across
     * every visible worn HUD attachment. Returns `true` when any value changed.
     */
    fun setGlobalLayout(
        globalScale: Float,
        paddingH: Float,
        paddingTop: Float,
        paddingBottom: Float,
    ): Boolean = synchronized(lock) {
        val nextScale = if (globalScale.isFinite()) globalScale.coerceIn(minScale, maxScale) else 1f
        val nextH = if (paddingH.isFinite()) paddingH.coerceIn(0f, HudLayout.MAX_EDGE_PADDING) else 0f
        val nextTop = if (paddingTop.isFinite()) paddingTop.coerceIn(0f, HudLayout.MAX_EDGE_PADDING) else 0f
        val nextBottom = if (paddingBottom.isFinite()) paddingBottom.coerceIn(0f, HudLayout.MAX_EDGE_PADDING) else 0f
        val changed = nextScale != globalScaleFactor ||
            nextH != globalPaddingH ||
            nextTop != globalPaddingTop ||
            nextBottom != globalPaddingBottom
        if (changed) {
            globalScaleFactor = nextScale
            globalPaddingH = nextH
            globalPaddingTop = nextTop
            globalPaddingBottom = nextBottom
            stateRevision++
        }
        changed
    }

    /**
     * Reconcile the set of currently worn HUD root IDs with visibility state:
     * - Newly worn HUDs (`key !in lastWornKeys`) are auto-shown in deterministic order.
     * - Detached HUDs (`key in lastWornKeys && key !in incomingKeys`) are removed from
     *   [visibleHudIds], [activeEditHudId], saved layouts, and manual-hide memory.
     * - Previously worn HUDs that the resident manually hid stay hidden.
     *
     * Returns `true` if visibility or active target changed.
     */
    fun reconcileWornHuds(wornIds: List<Long>): Boolean = reconcileWornHuds(wornIds.map { WornHudIdentity(localId = it) })

    /**
     * Reconcile the set of currently worn HUDs (carrying stable attachment/object identity) with
     * visibility and per-HUD layout state.
     *
     * Returns `true` if visibility or active target changed.
     */
    @JvmName("reconcileWornHudIdentities")
    fun reconcileWornHuds(wornHuds: List<WornHudIdentity>): Boolean = synchronized(lock) {
        val activeLastWornKeys = HashSet(lastWornKeys)
        val nextLocalIdToKey = HashMap<Long, HudStableKey>(wornHuds.size)
        val nextKeyToLocalId = HashMap<HudStableKey, Long>(wornHuds.size)
        val incomingKeys = HashSet<HudStableKey>(wornHuds.size)
        val resolved = ArrayList<Pair<Long, HudStableKey>>(wornHuds.size)
        var durableChanged = false
        var upgradedTransformResolved = false

        for (hud in wornHuds) {
            val key = hud.stableKey()
            val prevKey = localIdToKey[hud.localId]
            if (prevKey != null && prevKey != key && canUpgradeKey(prevKey, key)) {
                val prevLayout = layouts.remove(prevKey)
                val prevWasHidden = manuallyHiddenKeys.remove(prevKey)
                if (prevKey.isDurable) {
                    durableKeyLru.remove(prevKey)
                }
                if (prevLayout != null && !isDefaultTransform(prevLayout)) {
                    layouts[key] = prevLayout
                    if (key.isDurable) {
                        durableChanged = true
                    }
                } else if (key in layouts) {
                    upgradedTransformResolved = true
                }
                if (prevWasHidden) {
                    manuallyHiddenKeys.add(key)
                    if (key.isDurable) {
                        durableChanged = true
                    }
                }
                if (key.isDurable) {
                    syncDurableKeyLruLocked(key)
                }
                if (activeLastWornKeys.remove(prevKey)) {
                    activeLastWornKeys.add(key)
                }
            } else if (key.isDurable && key in durableKeyLru) {
                // Refresh recency of actively worn durable HUDs so long-detached HUDs evict first.
                durableKeyLru.remove(key)
                durableKeyLru.add(key)
            }
            nextLocalIdToKey[hud.localId] = key
            nextKeyToLocalId.putIfAbsent(key, hud.localId)
            incomingKeys.add(key)
            resolved.add(hud.localId to key)
        }

        var changed = false

        // Rebuild visible list: drop detached HUDs (or HUDs whose upgraded key is manually hidden),
        // and remap any already-visible stable key whose localId changed in place.
        val nextVisible = LinkedHashSet<Long>(visible.size + wornHuds.size)
        var nextActive = activeEditHudId
        for (visibleId in visible) {
            val directKey = nextLocalIdToKey[visibleId]
            if (directKey != null) {
                if (directKey !in manuallyHiddenKeys) {
                    nextVisible.add(visibleId)
                } else {
                    changed = true
                }
            } else {
                val prevKey = localIdToKey[visibleId]
                val remappedLocalId = prevKey?.let { nextKeyToLocalId[it] }
                if (remappedLocalId != null && prevKey !in manuallyHiddenKeys) {
                    nextVisible.add(remappedLocalId)
                    if (nextActive == visibleId) {
                        nextActive = remappedLocalId
                    }
                    changed = true
                } else {
                    changed = true
                }
            }
        }
        if (changed) {
            visible.clear()
            visible.addAll(nextVisible)
        }

        // Prune ephemeral Local-key layouts and manual-hide memory on detach; retain durable
        // AttachItem/ObjectUuid overrides across temporary outfit swaps (bounded by durableKeyLru).
        for (prevWornKey in activeLastWornKeys) {
            if (prevWornKey !in incomingKeys && !prevWornKey.isDurable) {
                layouts.remove(prevWornKey)
                manuallyHiddenKeys.remove(prevWornKey)
            }
        }

        if (nextActive != null && nextActive !in visible) {
            nextActive = visible.lastOrNull()
        }
        if (nextActive != activeEditHudId) {
            activeEditHudId = nextActive
            changed = true
        }

        // Auto-show every newly worn HUD (including multiple HUDs at login) unless manually hidden.
        for ((localId, key) in resolved) {
            if (key !in activeLastWornKeys && key !in manuallyHiddenKeys) {
                if (visible.add(localId)) {
                    changed = true
                }
            }
        }
        if (activeEditHudId == null && visible.isNotEmpty()) {
            activeEditHudId = visible.lastOrNull()
            changed = true
        }

        localIdToKey.clear()
        localIdToKey.putAll(nextLocalIdToKey)
        lastWornKeys = incomingKeys
        enforceDurableLruCapLocked()
        if (durableChanged) {
            durableStateRevision++
        }
        if (changed) {
            visibleHudIds = visible.toList()
            stateRevision++
        } else if (upgradedTransformResolved) {
            stateRevision++
        }
        changed
    }

    /**
     * Clear active worn-HUD visibility and tracking when own avatar is not present or changes
     * regions. Preserves manually hidden HUD choices and layout overrides keyed by [HudStableKey]
     * so they survive teleports and region crossings.
     *
     * Returns `true` if visibility or active target changed.
     */
    fun clearWornTracking(): Boolean = synchronized(lock) {
        val changed = visible.isNotEmpty() || activeEditHudId != null
        visible.clear()
        activeEditHudId = null
        lastWornKeys = emptySet()
        localIdToKey.clear()
        if (changed) {
            visibleHudIds = emptyList()
            stateRevision++
        }
        changed
    }

    fun setVisible(id: Long, show: Boolean): Boolean = synchronized(lock) {
        val key = keyFor(id)
        var durableChanged = false
        val changed = if (show) {
            if (manuallyHiddenKeys.remove(key) && key.isDurable) {
                syncDurableKeyLruLocked(key)
                durableChanged = true
            }
            val added = visible.add(id)
            if (activeEditHudId == null) activeEditHudId = id
            added
        } else {
            if (manuallyHiddenKeys.add(key) && key.isDurable) {
                syncDurableKeyLruLocked(key)
                durableChanged = true
            }
            val removed = visible.remove(id)
            if (activeEditHudId == id) {
                activeEditHudId = visible.lastOrNull()
            }
            removed
        }
        if (durableChanged) {
            durableStateRevision++
        }
        if (changed) {
            visibleHudIds = visible.toList()
            stateRevision++
        }
        changed
    }

    fun toggleVisible(id: Long): Boolean = synchronized(lock) {
        setVisible(id, id !in visible)
    }

    /**
     * Raise an already-visible HUD [id] to the front (tail) of [visibleHudIds].
     *
     * Returns `true` if the visible order changed, or `false` without mutating state when [id]
     * is not currently visible or is already front-most. Leaves [manuallyHiddenKeys] and
     * [durableStateRevision] unchanged.
     */
    fun bringToFront(id: Long): Boolean = synchronized(lock) {
        if (id !in visible || visible.lastOrNull() == id) return false
        visible.remove(id)
        visible.add(id)
        visibleHudIds = visible.toList()
        stateRevision++
        true
    }

    fun showAll(wornIds: List<Long>): Boolean = synchronized(lock) {
        var changed = false
        var durableChanged = false
        for (id in wornIds) {
            val key = keyFor(id)
            if (manuallyHiddenKeys.remove(key) && key.isDurable) {
                syncDurableKeyLruLocked(key)
                durableChanged = true
            }
            if (visible.add(id)) changed = true
        }
        if (activeEditHudId == null && visible.isNotEmpty()) {
            activeEditHudId = visible.lastOrNull()
            changed = true
        }
        if (durableChanged) {
            durableStateRevision++
        }
        if (changed) {
            visibleHudIds = visible.toList()
            stateRevision++
        }
        changed
    }

    /** Snapshot of visible HUD order and active edit target for temporary suppression (e.g. snapshot capture). */
    data class HudVisibilitySnapshot(
        val visibleIds: List<Long>,
        val activeEditHudId: Long?,
    )

    /**
     * Atomically hide all currently visible HUDs without modifying [manuallyHiddenKeys], returning
     * a [HudVisibilitySnapshot] that [restoreTemporarySuppression] can restore verbatim.
     */
    fun suppressAllTemporarily(): HudVisibilitySnapshot = synchronized(lock) {
        val snapshot = HudVisibilitySnapshot(
            visibleIds = visible.toList(),
            activeEditHudId = activeEditHudId,
        )
        if (visible.isNotEmpty() || activeEditHudId != null) {
            visible.clear()
            activeEditHudId = null
            visibleHudIds = emptyList()
            stateRevision++
        }
        snapshot
    }

    /**
     * Restore the exact HUD visibility order and active HUD from a [HudVisibilitySnapshot] captured
     * by [suppressAllTemporarily], without modifying [manuallyHiddenKeys].
     *
     * Returns `true` if visibility or active target changed.
     */
    fun restoreTemporarySuppression(snapshot: HudVisibilitySnapshot): Boolean = synchronized(lock) {
        val nextVisible = LinkedHashSet<Long>(snapshot.visibleIds.size)
        val filterByWorn = lastWornKeys.isNotEmpty()
        for (id in snapshot.visibleIds) {
            if (!filterByWorn || id in localIdToKey) {
                nextVisible.add(id)
            }
        }
        val nextActive = snapshot.activeEditHudId?.takeIf { it in nextVisible } ?: nextVisible.lastOrNull()
        val prevVisibleList = visible.toList()
        val nextVisibleList = nextVisible.toList()
        val changed = prevVisibleList != nextVisibleList || activeEditHudId != nextActive
        if (changed) {
            visible.clear()
            visible.addAll(nextVisible)
            activeEditHudId = nextActive
            visibleHudIds = nextVisibleList
            stateRevision++
        }
        changed
    }

    fun hideAll(): Boolean = synchronized(lock) {
        var durableChanged = false
        for (key in lastWornKeys) {
            if (manuallyHiddenKeys.add(key) && key.isDurable) {
                syncDurableKeyLruLocked(key)
                durableChanged = true
            }
        }
        for (id in visible) {
            val key = keyFor(id)
            if (manuallyHiddenKeys.add(key) && key.isDurable) {
                syncDurableKeyLruLocked(key)
                durableChanged = true
            }
        }
        if (durableChanged) {
            durableStateRevision++
        }
        if (visible.isEmpty() && activeEditHudId == null) return false
        visible.clear()
        activeEditHudId = null
        visibleHudIds = emptyList()
        stateRevision++
        true
    }

    /** Ensure [id] is visible and select it as the active HUD for Adjust mode. */
    fun focusForEdit(id: Long, promoteToFront: Boolean = false) = synchronized(lock) {
        val key = keyFor(id)
        if (manuallyHiddenKeys.remove(key) && key.isDurable) {
            syncDurableKeyLruLocked(key)
            durableStateRevision++
        }
        var orderChanged = visible.add(id)
        if (!orderChanged && promoteToFront && visible.lastOrNull() != id) {
            visible.remove(id)
            visible.add(id)
            orderChanged = true
        }
        val activeChanged = activeEditHudId != id
        activeEditHudId = id
        if (orderChanged) {
            visibleHudIds = visible.toList()
        }
        if (orderChanged || activeChanged) {
            stateRevision++
        }
    }

    /** Legacy single-HUD selector compatibility: `null` hides all; non-null shows and focuses [id]. */
    fun selectHud(id: Long?) = synchronized(lock) {
        if (id == null) {
            var durableChanged = false
            for (key in lastWornKeys) {
                if (manuallyHiddenKeys.add(key) && key.isDurable) {
                    syncDurableKeyLruLocked(key)
                    durableChanged = true
                }
            }
            for (visibleId in visible) {
                val key = keyFor(visibleId)
                if (manuallyHiddenKeys.add(key) && key.isDurable) {
                    syncDurableKeyLruLocked(key)
                    durableChanged = true
                }
            }
            if (durableChanged) {
                durableStateRevision++
            }
            if (visible.isNotEmpty() || activeEditHudId != null) {
                visible.clear()
                activeEditHudId = null
                visibleHudIds = emptyList()
                stateRevision++
            }
        } else {
            val key = keyFor(id)
            if (manuallyHiddenKeys.remove(key) && key.isDurable) {
                syncDurableKeyLruLocked(key)
                durableStateRevision++
            }
            val added = visible.add(id)
            val activeChanged = activeEditHudId != id
            activeEditHudId = id
            if (added) {
                visibleHudIds = visible.toList()
            }
            if (added || activeChanged) {
                stateRevision++
            }
        }
    }

    /** Adjust scale of the active HUD by additive [delta]; returns new scale or null if no active HUD. */
    fun adjustScale(delta: Float): Pair<Float, Boolean>? = synchronized(lock) {
        val target = activeEditHudId ?: visible.lastOrNull() ?: return null
        val key = keyFor(target)
        val cur = layouts[key] ?: HudLayoutTransform()
        val next = (cur.scaleFactor + delta).coerceIn(minScale, maxScale)
        val changed = next != cur.scaleFactor
        if (changed) {
            val updated = cur.copy(scaleFactor = next)
            if (isDefaultTransform(updated)) {
                layouts.remove(key)
            } else {
                layouts[key] = updated
            }
            if (key.isDurable) {
                syncDurableKeyLruLocked(key)
                durableStateRevision++
            }
            stateRevision++
        }
        next to changed
    }

    /** Multiply scale of the active HUD by [ratio] (pinch gesture). */
    fun multiplyScale(ratio: Float) {
        synchronized(lock) {
            val target = activeEditHudId ?: visible.lastOrNull() ?: return
            val key = keyFor(target)
            val cur = layouts[key] ?: HudLayoutTransform()
            val next = (cur.scaleFactor * ratio).coerceIn(minScale, maxScale)
            if (next != cur.scaleFactor) {
                val updated = cur.copy(scaleFactor = next)
                if (isDefaultTransform(updated)) {
                    layouts.remove(key)
                } else {
                    layouts[key] = updated
                }
                if (key.isDurable) {
                    syncDurableKeyLruLocked(key)
                    durableStateRevision++
                }
                stateRevision++
            }
        }
    }

    /** Nudge offset of the active HUD by ([deltaX], [deltaY]). */
    fun nudgeOffset(deltaX: Float, deltaY: Float) {
        synchronized(lock) {
            val target = activeEditHudId ?: visible.lastOrNull() ?: return
            val key = keyFor(target)
            val cur = layouts[key] ?: HudLayoutTransform()
            val nextX = (cur.offsetX + deltaX).coerceIn(-maxOffset, maxOffset)
            val nextY = (cur.offsetY + deltaY).coerceIn(-maxOffset, maxOffset)
            if (nextX != cur.offsetX || nextY != cur.offsetY) {
                val updated = cur.copy(offsetX = nextX, offsetY = nextY)
                if (isDefaultTransform(updated)) {
                    layouts.remove(key)
                } else {
                    layouts[key] = updated
                }
                if (key.isDurable) {
                    syncDurableKeyLruLocked(key)
                    durableStateRevision++
                }
                stateRevision++
            }
        }
    }

    /** Reset only the active HUD's scale and offsets to default anchored fit. */
    fun resetActiveLayout() {
        synchronized(lock) {
            val target = activeEditHudId ?: visible.lastOrNull() ?: return
            val key = keyFor(target)
            val prev = layouts.remove(key)
            if (prev != null && !isDefaultTransform(prev)) {
                if (key.isDurable) {
                    syncDurableKeyLruLocked(key)
                    durableStateRevision++
                }
                stateRevision++
            }
        }
    }

    /**
     * Export all durable ([HudStableKey.AttachItem] and [HudStableKey.ObjectUuid]) non-default
     * per-HUD layout overrides and manual-hide flags in deterministic LRU order (oldest -> newest).
     * Ephemeral [HudStableKey.Local] keys are omitted.
     */
    fun exportPersistedEntries(): List<PersistedHudEntry> = synchronized(lock) {
        val result = ArrayList<PersistedHudEntry>(durableKeyLru.size)
        for (key in durableKeyLru) {
            if (!key.isDurable) continue
            val transform = layouts[key] ?: HudLayoutTransform()
            val hidden = key in manuallyHiddenKeys
            if (!hidden && isDefaultTransform(transform)) continue
            result.add(
                PersistedHudEntry(
                    key = key,
                    scaleFactor = transform.scaleFactor.coerceIn(minScale, maxScale),
                    offsetX = transform.offsetX.coerceIn(-maxOffset, maxOffset),
                    offsetY = transform.offsetY.coerceIn(-maxOffset, maxOffset),
                    hidden = hidden,
                ),
            )
        }
        result
    }

    /**
     * Hydrate durable per-HUD layout overrides and manual-hide flags loaded from `Prefs`.
     * Replaces any prior durable overrides while preserving global HUD scale/padding settings.
     *
     * Returns `true` if any persisted entries were applied or active visibility changed.
     */
    fun hydratePersistedEntries(entries: List<PersistedHudEntry>): Boolean = synchronized(lock) {
        var changed = layouts.keys.removeAll { it.isDurable }
        if (manuallyHiddenKeys.removeAll { it.isDurable }) {
            changed = true
        }
        if (durableKeyLru.isNotEmpty()) {
            durableKeyLru.clear()
            changed = true
        }
        for (entry in entries) {
            if (!entry.key.isDurable) continue
            val scale = if (entry.scaleFactor.isFinite()) {
                entry.scaleFactor.coerceIn(minScale, maxScale)
            } else {
                1f
            }
            val offsetX = if (entry.offsetX.isFinite()) {
                entry.offsetX.coerceIn(-maxOffset, maxOffset)
            } else {
                0f
            }
            val offsetY = if (entry.offsetY.isFinite()) {
                entry.offsetY.coerceIn(-maxOffset, maxOffset)
            } else {
                0f
            }
            val transform = HudLayoutTransform(
                scaleFactor = scale,
                offsetX = offsetX,
                offsetY = offsetY,
            )
            val hasCustomLayout = !isDefaultTransform(transform)
            if (!hasCustomLayout && !entry.hidden) continue
            if (hasCustomLayout) {
                layouts[entry.key] = transform
            }
            if (entry.hidden) {
                manuallyHiddenKeys.add(entry.key)
            }
            durableKeyLru.remove(entry.key)
            durableKeyLru.add(entry.key)
            changed = true
        }
        enforceDurableLruCapLocked()

        // If any currently worn HUDs are already visible, immediately apply hydrated manual hides.
        if (visible.isNotEmpty()) {
            val iterator = visible.iterator()
            var visibilityChanged = false
            while (iterator.hasNext()) {
                val id = iterator.next()
                val key = localIdToKey[id]
                if (key != null && key in manuallyHiddenKeys) {
                    iterator.remove()
                    visibilityChanged = true
                }
            }
            if (visibilityChanged) {
                if (activeEditHudId != null && activeEditHudId !in visible) {
                    activeEditHudId = visible.lastOrNull()
                }
                visibleHudIds = visible.toList()
                changed = true
            }
        }
        if (changed) {
            stateRevision++
        }
        changed
    }

    /**
     * Reset transient worn tracking and in-memory per-account overrides on logout or account/grid
     * change while leaving persisted disk entries and global HUD scale/padding settings intact.
     */
    fun resetForAccountChange(): Boolean = synchronized(lock) {
        val changed = visible.isNotEmpty() ||
            activeEditHudId != null ||
            layouts.isNotEmpty() ||
            manuallyHiddenKeys.isNotEmpty() ||
            durableKeyLru.isNotEmpty() ||
            lastWornKeys.isNotEmpty() ||
            localIdToKey.isNotEmpty()
        visible.clear()
        activeEditHudId = null
        visibleHudIds = emptyList()
        lastWornKeys = emptySet()
        localIdToKey.clear()
        layouts.clear()
        manuallyHiddenKeys.clear()
        durableKeyLru.clear()
        if (changed) {
            stateRevision++
        }
        changed
    }

    /** Restore visibility and per-HUD layout transforms across an engine swap. */
    fun restore(
        displayedHudId: Long?,
        scaleFactor: Float,
        offsetX: Float,
        offsetY: Float,
        visibleIds: List<Long> = listOfNotNull(displayedHudId),
        savedLayouts: Map<Long, HudLayoutTransform> = emptyMap(),
        knownWornIds: Collection<Long> = emptyList(),
    ) {
        synchronized(lock) {
            visible.clear()
            for (id in visibleIds) visible.add(id)
            if (displayedHudId != null) visible.add(displayedHudId)
            localIdToKey.clear()
            layouts.clear()
            for ((id, t) in savedLayouts) {
                val key = HudStableKey.Local(id)
                localIdToKey[id] = key
                layouts[key] = HudLayoutTransform(
                    scaleFactor = t.scaleFactor.coerceIn(minScale, maxScale),
                    offsetX = t.offsetX.coerceIn(-maxOffset, maxOffset),
                    offsetY = t.offsetY.coerceIn(-maxOffset, maxOffset),
                )
            }
            if (displayedHudId != null) {
                val displayedKey = HudStableKey.Local(displayedHudId)
                localIdToKey[displayedHudId] = displayedKey
                if (displayedKey !in layouts) {
                    val clampedScale = if (scaleFactor.isFinite()) scaleFactor.coerceIn(minScale, maxScale) else 1f
                    val clampedOffsetX = if (offsetX.isFinite()) offsetX.coerceIn(-maxOffset, maxOffset) else 0f
                    val clampedOffsetY = if (offsetY.isFinite()) offsetY.coerceIn(-maxOffset, maxOffset) else 0f
                    if (clampedScale != 1f || clampedOffsetX != 0f || clampedOffsetY != 0f) {
                        layouts[displayedKey] = HudLayoutTransform(
                            scaleFactor = clampedScale,
                            offsetX = clampedOffsetX,
                            offsetY = clampedOffsetY,
                        )
                    }
                }
            }
            manuallyHiddenKeys.clear()
            for (id in knownWornIds) {
                val key = HudStableKey.Local(id)
                localIdToKey[id] = key
                if (id !in visible) {
                    manuallyHiddenKeys.add(key)
                }
            }
            for (id in visible) {
                localIdToKey.putIfAbsent(id, HudStableKey.Local(id))
            }
            activeEditHudId = displayedHudId ?: visible.lastOrNull()
            visibleHudIds = visible.toList()
            val allWornIds = if (knownWornIds.isNotEmpty()) {
                (knownWornIds + visible).toHashSet()
            } else {
                visible.toHashSet()
            }
            lastWornKeys = allWornIds.mapTo(HashSet(allWornIds.size)) { HudStableKey.Local(it) }
            stateRevision++
        }
    }

    companion object {
        const val DEFAULT_HUD_SCALE_MIN = 0.25f
        const val DEFAULT_HUD_SCALE_MAX = 2.5f
        const val DEFAULT_HUD_OFFSET_MAX = 1.5f
        const val DEFAULT_MAX_PERSISTED_ENTRIES = 128
        private const val PERSIST_FLOAT_EPSILON = 1e-4f
    }
}
