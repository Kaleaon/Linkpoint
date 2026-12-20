package app.linkpoint.core.image

import java.util.UUID

/**
 * GPU texture memory eviction (design §6, session 231 — Phase 4, roadmap §10).
 *
 * The official viewer does NOT evict whole textures under pressure: it raises discard levels
 * (mip shedding via `LLImageGL::scaleDown()`, driven by virtual size / on-screen state /
 * `sDesiredDiscardBias`; `llviewertexture.cpp:3035`, `llviewertexturelist.cpp:901` at cf58687).
 * The trunk uploads each texture as one immutable Filament texture with its full RGBA8 mip
 * chain, so it has no re-upload-at-lower-discard path — whole-texture eviction under a byte
 * budget is the trunk's translation, an explicit deviation from the viewer mechanism.
 * Byte accounting is exact: a texture's GPU bytes are the sum of its mip-level byte sizes
 * (the trunk's `TextureData.levels` are RGBA8, so this IS the viewer's `getMipBytes` sum).
 *
 * Policy: on upload, if the projected total exceeds the budget, evict least-recently-used
 * textures first, oldest `lastUsedFrame` first, until under budget. A texture used this frame
 * is never evicted (it is on screen now). A single texture larger than the whole budget is
 * still admitted — the viewer likewise never refuses a texture, it only sheds mips — after
 * evicting everything else eligible. The viewer keeps last-used timestamps
 * (`LLImageGL::mLastBindTime`, `LLViewerTexture::mLastReferencedTimer`) but does NOT sort by
 * them for eviction; the trunk DOES use last-used order, because whole-texture eviction has
 * no virtual-size signal to sort by instead.
 */
object TextureEviction {
    /**
     * Trunk default budget, 256 MiB. NOT a viewer value: the viewer's autodetect formula is
     * `budget = max(1024, VRAM / 2)` MB with a 768 MB floor (`llviewertexture.cpp:483`), and
     * the trunk has no GPU VRAM detection to feed it. Recorded as tunable (a `Prefs` key),
     * not hard-wired as parity.
     */
    const val DEFAULT_BUDGET_BYTES: Long = 256L * 1024 * 1024

    /** One uploaded texture as the policy sees it. */
    class Entry(val id: UUID, val bytes: Long, val lastUsedFrame: Long)

    /** One uploaded texture keyed by an arbitrary cache key (e.g. UUID + color space). */
    class KeyedEntry<K : Any>(val key: K, val bytes: Long, val lastUsedFrame: Long)

    /**
     * Victims to evict, oldest-used first, so that admitting [incomingBytes] keeps the total
     * at or under [budgetBytes]. Entries in [usedThisFrame] are never returned. Returns an
     * empty list when the projected total is already within budget. When the incoming texture
     * alone exceeds the budget, every eligible entry is returned and the texture is still
     * admitted (see the object doc).
     */
    fun selectVictims(
        entries: List<Entry>,
        incomingBytes: Long,
        budgetBytes: Long,
        usedThisFrame: Set<UUID>,
    ): List<UUID> = selectVictimsKeyed(
        entries = entries.map { KeyedEntry(it.id, it.bytes, it.lastUsedFrame) },
        incomingBytes = incomingBytes,
        budgetBytes = budgetBytes,
        usedThisFrame = usedThisFrame,
    )

    /**
     * Generic keyed variant of [selectVictims] so caches keyed by `(UUID, colorSpace)` can
     * evict individual color-space variants independently without disturbing live sibling handles.
     */
    fun <K : Any> selectVictimsKeyed(
        entries: List<KeyedEntry<K>>,
        incomingBytes: Long,
        budgetBytes: Long,
        usedThisFrame: Set<K>,
    ): List<K> {
        var over = entries.sumOf { it.bytes } + incomingBytes - budgetBytes
        if (over <= 0) return emptyList()
        val victims = ArrayList<K>()
        // sortedBy is stable: equal lastUsedFrame keeps insertion order, so the choice is deterministic.
        for (e in entries.sortedBy { it.lastUsedFrame }) {
            if (over <= 0) break
            if (e.key in usedThisFrame) continue
            victims += e.key
            over -= e.bytes
        }
        return victims
    }

    /**
     * Exact GPU bytes of an uploaded texture: sum of its mip levels when provided on CPU
     * (including pre-generated compressed ASTC/ETC2 mip chains), or the computed full mipmap
     * pyramid down to 1x1 in [TextureData.pixelFormat] when generated on GPU.
     */
    fun gpuBytes(data: TextureData): Long {
        if (data.levels.size > 1 || (data.width <= 1 && data.height <= 1)) {
            var sum = 0L
            for (level in data.levels) sum += level.size.toLong()
            return sum
        }
        return gpuBytes(data.width, data.height, data.pixelFormat)
    }

    /**
     * Exact GPU bytes of an opaque texture uploaded in `RGB565` (2 bytes per pixel) across its
     * mipmap pyramid — half the GPU memory of `RGBA8`.
     */
    fun gpuBytesRgb565(data: TextureData): Long {
        if (data.levels.size > 1 || (data.width <= 1 && data.height <= 1)) {
            var sum = 0L
            for (level in data.levels) sum += (level.size.toLong() / 2L).coerceAtLeast(2L)
            return sum
        }
        return gpuBytesRgb565(data.width, data.height)
    }

    /** Exact GPU bytes of a full `RGB565` mipmap pyramid from [width] x [height] down to 1x1 (2 B/px). */
    fun gpuBytesRgb565(width: Int, height: Int): Long {
        var sum = 0L
        var w = width.coerceAtLeast(1)
        var h = height.coerceAtLeast(1)
        while (true) {
            sum += w.toLong() * h.toLong() * 2L
            if (w <= 1 && h <= 1) break
            w = (w / 2).coerceAtLeast(1)
            h = (h / 2).coerceAtLeast(1)
        }
        return sum
    }

    /**
     * Exact GPU bytes of a full mipmap pyramid from [width] x [height] down to 1x1 in [format]:
     * - [TexturePixelFormat.RGBA8]: 4.0 B/px
     * - [TexturePixelFormat.RG8]: 2.0 B/px
     * - [TexturePixelFormat.ASTC_4X4]: 1.0 B/px (16 bytes per 4x4 block)
     * - [TexturePixelFormat.ETC2_EAC_RGBA8]: 1.0 B/px (16 bytes per 4x4 block)
     * - [TexturePixelFormat.ETC2_RGB8]: 0.5 B/px (8 bytes per 4x4 block)
     */
    fun gpuBytes(
        width: Int,
        height: Int,
        format: TexturePixelFormat = TexturePixelFormat.RGBA8,
    ): Long {
        var sum = 0L
        var w = width.coerceAtLeast(1)
        var h = height.coerceAtLeast(1)
        while (true) {
            sum += format.mipLevelBytes(w, h)
            if (w <= 1 && h <= 1) break
            w = (w / 2).coerceAtLeast(1)
            h = (h / 2).coerceAtLeast(1)
        }
        return sum
    }
}

/**
 * Stateful O(1) LRU tracker for GPU texture eviction keyed by an arbitrary cache key [K]
 * (e.g. `UUID` or `(UUID, TextureColorSpace)`).
 *
 * Maintains resident textures in an intrusive doubly-linked list ordered from oldest (`head`)
 * to newest (`tail`) `lastUsedFrame`, indexed by a [HashMap] for O(1) lookup, touch, resize,
 * and removal. Exact [bytesUsed] is maintained incrementally so below-budget uploads return
 * immediately in O(1) with zero allocations, and over-budget evictions walk only the oldest
 * entries from `head` in O(K + U) time (for `K` evicted victims and `U` entries used this frame).
 */
open class KeyedTextureLruTracker<K : Any> {
    private class Node<K : Any>(
        val id: K,
        var bytes: Long,
        var lastUsedFrame: Long,
        var prev: Node<K>? = null,
        var next: Node<K>? = null,
    )

    private val nodes = HashMap<K, Node<K>>()
    private var usedThisFrame = HashSet<K>()
    private var usedLastFrame = HashSet<K>()
    private var head: Node<K>? = null
    private var tail: Node<K>? = null
    private var frame: Long = 0L

    /** Exact GPU bytes currently accounted across all tracked textures. */
    var bytesUsed: Long = 0L
        private set

    /** Number of currently tracked textures. */
    val size: Int
        get() = nodes.size

    /** Number of list nodes inspected during the most recent [evictFor] call (for regression tests). */
    internal var lastEvictInspectedNodes: Int = 0
        private set

    /**
     * Rotate per-frame protection sets (moving [usedThisFrame] into [usedLastFrame] and clearing
     * the new [usedThisFrame]) and advance the monotonic frame counter.
     */
    fun beginFrame() {
        val previous = usedLastFrame
        previous.clear()
        usedLastFrame = usedThisFrame
        usedThisFrame = previous
        frame++
    }

    /**
     * Record a newly uploaded texture at the LRU tail (most recent).
     *
     * Pass [markUsedThisFrame] = `false` for background/predictive warmups (e.g. `warmPreviewMip`)
     * so they remain eligible for eviction within the same frame if foreground uploads need space.
     */
    fun recordInsert(
        id: K,
        bytes: Long,
        markUsedThisFrame: Boolean = true,
    ) {
        val safeBytes = bytes.coerceAtLeast(0L)
        val existing = nodes[id]
        if (existing != null) {
            bytesUsed = (bytesUsed - existing.bytes + safeBytes).coerceAtLeast(0L)
            existing.bytes = safeBytes
            if (existing.lastUsedFrame != frame) {
                existing.lastUsedFrame = frame
                moveToTail(existing)
            }
            if (markUsedThisFrame) usedThisFrame += id
            return
        }
        val node = Node(id = id, bytes = safeBytes, lastUsedFrame = frame)
        appendTail(node)
        nodes[id] = node
        bytesUsed += safeBytes
        if (markUsedThisFrame) usedThisFrame += id
    }

    /**
     * Mark [id] as used in the current frame. Relinks the node to the LRU tail only when
     * `node.lastUsedFrame != frame`, avoiding redundant relinking on repeated same-frame lookups.
     */
    fun recordTouch(id: K) {
        val node = nodes[id] ?: return
        usedThisFrame += id
        if (node.lastUsedFrame != frame) {
            node.lastUsedFrame = frame
            moveToTail(node)
        }
    }

    /** Update the accounted GPU byte size of an already-resident texture (e.g. preview-mip promotion). */
    fun recordResize(
        id: K,
        newBytes: Long,
    ) {
        val node = nodes[id] ?: return
        val safeBytes = newBytes.coerceAtLeast(0L)
        bytesUsed = (bytesUsed - node.bytes + safeBytes).coerceAtLeast(0L)
        node.bytes = safeBytes
    }

    /** Return the accounted GPU bytes for [id], or `0L` if not tracked. */
    fun bytesOf(id: K): Long = nodes[id]?.bytes ?: 0L

    /** Return `true` if [id] is currently tracked. */
    operator fun contains(id: K): Boolean = nodes.containsKey(id)

    /** Remove [id] from tracking and subtract its bytes in O(1). */
    fun remove(id: K) {
        val node = nodes.remove(id) ?: return
        unlink(node)
        usedThisFrame -= id
        usedLastFrame -= id
        bytesUsed = (bytesUsed - node.bytes).coerceAtLeast(0L)
    }

    /** Clear all tracked entries and reset [bytesUsed] to zero (preserving monotonic frame counter). */
    fun clear() {
        nodes.clear()
        usedThisFrame.clear()
        usedLastFrame.clear()
        head = null
        tail = null
        bytesUsed = 0L
    }

    /**
     * Evict oldest eligible entries from the LRU head until `bytesUsed + incomingBytes <= budgetBytes`
     * or no eligible entries remain. Returns immediately in O(1) when already within budget.
     *
     * Entries marked used in the current or previous frame, or matching [isProtected], are never
     * evicted. Each victim is removed from the tracker and its bytes subtracted before [onEvict]
     * is invoked.
     */
    fun evictFor(
        incomingBytes: Long,
        budgetBytes: Long,
        isProtected: ((K) -> Boolean)? = null,
        onEvict: (K) -> Unit,
    ) {
        lastEvictInspectedNodes = 0
        if (bytesUsed + incomingBytes <= budgetBytes) return
        var cursor = head
        while (cursor != null && bytesUsed + incomingBytes > budgetBytes) {
            val next = cursor.next
            lastEvictInspectedNodes++
            val victimId = cursor.id
            if (victimId !in usedThisFrame && victimId !in usedLastFrame && isProtected?.invoke(victimId) != true) {
                val _ = nodes.remove(victimId)
                unlink(cursor)
                bytesUsed = (bytesUsed - cursor.bytes).coerceAtLeast(0L)
                onEvict(victimId)
            }
            cursor = next
        }
    }

    /**
     * Evict oldest eligible entries from the LRU head until `bytesUsed <= targetBytes`
     * or no eligible entries remain.
     *
     * When [allowEvictUsedThisFrame] is `false`, entries marked used in the current or previous
     * frame, or matching [isProtected], are preserved. When `true` (e.g. aggressive trim while
     * backgrounded and stopped), all protection checks are bypassed so every resident entry is
     * eligible for eviction.
     */
    fun evictToBudget(
        targetBytes: Long,
        allowEvictUsedThisFrame: Boolean = false,
        isProtected: ((K) -> Boolean)? = null,
        onEvict: (K) -> Unit,
    ) {
        val safeTarget = targetBytes.coerceAtLeast(0L)
        lastEvictInspectedNodes = 0
        if (bytesUsed <= safeTarget) return
        var cursor = head
        while (cursor != null && bytesUsed > safeTarget) {
            val next = cursor.next
            lastEvictInspectedNodes++
            val victimId = cursor.id
            val protected = !allowEvictUsedThisFrame &&
                (victimId in usedThisFrame || victimId in usedLastFrame || isProtected?.invoke(victimId) == true)
            if (!protected) {
                val _ = nodes.remove(victimId)
                unlink(cursor)
                usedThisFrame -= victimId
                usedLastFrame -= victimId
                bytesUsed = (bytesUsed - cursor.bytes).coerceAtLeast(0L)
                onEvict(victimId)
            }
            cursor = next
        }
    }

    private fun appendTail(node: Node<K>) {
        val oldTail = tail
        node.prev = oldTail
        node.next = null
        if (oldTail == null) {
            head = node
        } else {
            oldTail.next = node
        }
        tail = node
    }

    private fun unlink(node: Node<K>) {
        val prev = node.prev
        val next = node.next
        if (prev == null) {
            head = next
        } else {
            prev.next = next
        }
        if (next == null) {
            tail = prev
        } else {
            next.prev = prev
        }
        node.prev = null
        node.next = null
    }

    private fun moveToTail(node: Node<K>) {
        if (node === tail) return
        unlink(node)
        appendTail(node)
    }
}

/** UUID-keyed specialization of [KeyedTextureLruTracker]. */
class TextureLruTracker : KeyedTextureLruTracker<UUID>()
