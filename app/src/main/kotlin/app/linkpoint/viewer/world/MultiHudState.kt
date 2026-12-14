package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.HudPick
import app.linkpoint.core.scene.Vec3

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
 * - Stores independent [HudLayoutTransform] overrides per HUD local ID.
 * - Tracks `activeEditHudId` for Adjust HUD mode (falls back to the topmost visible HUD).
 * - Auto-displays all newly worn non-hidden HUDs (including multiple HUDs at login) while
 *   respecting manual hides for already-worn HUDs and removing detached HUDs automatically.
 */
class MultiHudState(
    private val minScale: Float = DEFAULT_HUD_SCALE_MIN,
    private val maxScale: Float = DEFAULT_HUD_SCALE_MAX,
    private val maxOffset: Float = DEFAULT_HUD_OFFSET_MAX,
) {
    private val lock = Any()
    private val visible = LinkedHashSet<Long>()
    private val layouts = HashMap<Long, HudLayoutTransform>()
    private var lastWornIds: Set<Long> = emptySet()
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

    /** The HUD currently targeted for layout adjustment, or topmost visible HUD, or null. */
    val displayedHudId: Long?
        get() = activeEditHudId ?: visibleHudIds.lastOrNull()

    fun transformFor(id: Long): HudLayoutTransform = synchronized(lock) {
        val raw = layouts[id] ?: HudLayoutTransform()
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
        HashMap(layouts)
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
     * - Newly worn HUDs (`id !in lastWornIds`) are auto-shown in deterministic order.
     * - Detached HUDs (`id !in wornSet`) are removed from [visibleHudIds] and [activeEditHudId].
     * - Previously worn HUDs that the resident manually hid stay hidden.
     *
     * Returns `true` if visibility or active target changed.
     */
    fun reconcileWornHuds(wornIds: List<Long>): Boolean = synchronized(lock) {
        val wornSet = wornIds.toHashSet()
        var changed = false

        // Remove any HUD that is no longer worn.
        val iter = visible.iterator()
        while (iter.hasNext()) {
            if (iter.next() !in wornSet) {
                iter.remove()
                changed = true
            }
        }
        val layoutIter = layouts.keys.iterator()
        while (layoutIter.hasNext()) {
            if (layoutIter.next() !in wornSet) {
                layoutIter.remove()
            }
        }
        if (activeEditHudId != null && activeEditHudId !in visible) {
            activeEditHudId = visible.lastOrNull()
            changed = true
        }

        // Auto-show every newly worn HUD (including multiple HUDs at login).
        for (id in wornIds) {
            if (id !in lastWornIds) {
                if (visible.add(id)) {
                    changed = true
                }
            }
        }
        if (activeEditHudId == null && visible.isNotEmpty()) {
            activeEditHudId = visible.lastOrNull()
            changed = true
        }

        lastWornIds = wornSet
        if (changed) {
            visibleHudIds = visible.toList()
            stateRevision++
        }
        changed
    }

    /** Clear worn-HUD tracking when own avatar is not yet present. */
    fun clearWornTracking() = synchronized(lock) {
        lastWornIds = emptySet()
    }

    fun setVisible(id: Long, show: Boolean): Boolean = synchronized(lock) {
        val changed = if (show) {
            val added = visible.add(id)
            if (activeEditHudId == null) activeEditHudId = id
            added
        } else {
            val removed = visible.remove(id)
            if (activeEditHudId == id) {
                activeEditHudId = visible.lastOrNull()
            }
            removed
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

    fun showAll(wornIds: List<Long>): Boolean = synchronized(lock) {
        var changed = false
        for (id in wornIds) {
            if (visible.add(id)) changed = true
        }
        if (activeEditHudId == null && visible.isNotEmpty()) {
            activeEditHudId = visible.lastOrNull()
            changed = true
        }
        if (changed) {
            visibleHudIds = visible.toList()
            stateRevision++
        }
        changed
    }

    fun hideAll(): Boolean = synchronized(lock) {
        if (visible.isEmpty() && activeEditHudId == null) return false
        visible.clear()
        activeEditHudId = null
        visibleHudIds = emptyList()
        stateRevision++
        true
    }

    /** Ensure [id] is visible and select it as the active HUD for Adjust mode. */
    fun focusForEdit(id: Long) = synchronized(lock) {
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

    /** Legacy single-HUD selector compatibility: `null` hides all; non-null shows and focuses [id]. */
    fun selectHud(id: Long?) = synchronized(lock) {
        if (id == null) {
            if (visible.isNotEmpty() || activeEditHudId != null) {
                visible.clear()
                activeEditHudId = null
                visibleHudIds = emptyList()
                stateRevision++
            }
        } else {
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
        val cur = layouts[target] ?: HudLayoutTransform()
        val next = (cur.scaleFactor + delta).coerceIn(minScale, maxScale)
        val changed = next != cur.scaleFactor
        if (changed) {
            layouts[target] = cur.copy(scaleFactor = next)
            stateRevision++
        }
        next to changed
    }

    /** Multiply scale of the active HUD by [ratio] (pinch gesture). */
    fun multiplyScale(ratio: Float) {
        synchronized(lock) {
            val target = activeEditHudId ?: visible.lastOrNull() ?: return
            val cur = layouts[target] ?: HudLayoutTransform()
            val next = (cur.scaleFactor * ratio).coerceIn(minScale, maxScale)
            if (next != cur.scaleFactor) {
                layouts[target] = cur.copy(scaleFactor = next)
                stateRevision++
            }
        }
    }

    /** Nudge offset of the active HUD by ([deltaX], [deltaY]). */
    fun nudgeOffset(deltaX: Float, deltaY: Float) {
        synchronized(lock) {
            val target = activeEditHudId ?: visible.lastOrNull() ?: return
            val cur = layouts[target] ?: HudLayoutTransform()
            val nextX = (cur.offsetX + deltaX).coerceIn(-maxOffset, maxOffset)
            val nextY = (cur.offsetY + deltaY).coerceIn(-maxOffset, maxOffset)
            if (nextX != cur.offsetX || nextY != cur.offsetY) {
                layouts[target] = cur.copy(offsetX = nextX, offsetY = nextY)
                stateRevision++
            }
        }
    }

    /** Reset only the active HUD's scale and offsets to default anchored fit. */
    fun resetActiveLayout() {
        synchronized(lock) {
            val target = activeEditHudId ?: visible.lastOrNull() ?: return
            val defaultTransform = HudLayoutTransform()
            val prev = layouts[target] ?: defaultTransform
            layouts[target] = defaultTransform
            if (prev != defaultTransform) {
                stateRevision++
            }
        }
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
            layouts.clear()
            for ((id, t) in savedLayouts) {
                layouts[id] = HudLayoutTransform(
                    scaleFactor = t.scaleFactor.coerceIn(minScale, maxScale),
                    offsetX = t.offsetX.coerceIn(-maxOffset, maxOffset),
                    offsetY = t.offsetY.coerceIn(-maxOffset, maxOffset),
                )
            }
            if (displayedHudId != null && displayedHudId !in layouts) {
                layouts[displayedHudId] = HudLayoutTransform(
                    scaleFactor = scaleFactor.coerceIn(minScale, maxScale),
                    offsetX = offsetX.coerceIn(-maxOffset, maxOffset),
                    offsetY = offsetY.coerceIn(-maxOffset, maxOffset),
                )
            }
            activeEditHudId = displayedHudId ?: visible.lastOrNull()
            visibleHudIds = visible.toList()
            lastWornIds = if (knownWornIds.isNotEmpty()) {
                (knownWornIds + visible).toHashSet()
            } else {
                visible.toHashSet()
            }
            stateRevision++
        }
    }

    companion object {
        const val DEFAULT_HUD_SCALE_MIN = 0.25f
        const val DEFAULT_HUD_SCALE_MAX = 2.5f
        const val DEFAULT_HUD_OFFSET_MAX = 1.5f
    }
}
