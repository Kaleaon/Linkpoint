package app.linkpoint.core.model

import app.linkpoint.core.scene.Vec3
import java.util.UUID

/** Single LSL runtime warning, error, or `DEBUG_CHANNEL` message (`CHAT_TYPE_DEBUG_MSG`). */
data class ScriptDebugEntry(
    val id: Long,
    val objectId: UUID,
    val objectName: String,
    val ownerId: UUID?,
    val position: Vec3,
    val message: String,
    val timestampMs: Long,
)

/** Per-object grouping of script debug messages for tabbed inspection and world error markers. */
data class ScriptDebugObjectGroup(
    val objectId: UUID,
    val objectName: String,
    val ownerId: UUID?,
    val position: Vec3,
    val entries: List<ScriptDebugEntry>,
    val unreadCount: Int,
    val lastTimestampMs: Long,
)

/** Immutable snapshot of session-scoped script debug messages exposed by [app.linkpoint.core.ViewerSession]. */
data class ScriptDebugState(
    val entries: List<ScriptDebugEntry> = emptyList(),
    val groups: List<ScriptDebugObjectGroup> = emptyList(),
    val unreadCount: Int = 0,
)

/**
 * Thread-safe, bounded session store for `CHAT_TYPE_DEBUG_MSG` (`chatType == 6`) messages.
 *
 * Caps retained messages per offending object ([maxPerObject]) and across the whole session
 * ([maxTotal]) so runaway LSL loops cannot exhaust memory.
 */
class ScriptDebugStore(
    private val maxPerObject: Int = DEFAULT_MAX_PER_OBJECT,
    private val maxTotal: Int = DEFAULT_MAX_TOTAL,
) {
    private val lock = Any()
    private val allEntries = ArrayDeque<ScriptDebugEntry>()
    private val entriesByObject = LinkedHashMap<UUID, ArrayDeque<ScriptDebugEntry>>()
    private val unreadByObject = HashMap<UUID, Int>()

    fun record(entry: ScriptDebugEntry): ScriptDebugState = synchronized(lock) {
        val objectQueue = entriesByObject.getOrPut(entry.objectId) { ArrayDeque() }
        objectQueue.addLast(entry)
        allEntries.addLast(entry)
        val currentUnread = unreadByObject[entry.objectId] ?: 0
        unreadByObject[entry.objectId] = (currentUnread + 1).coerceAtMost(maxPerObject)

        while (objectQueue.size > maxPerObject) {
            val evicted = objectQueue.removeFirst()
            removeFromAllEntries(evicted.id)
        }
        while (allEntries.size > maxTotal) {
            val evicted = allEntries.removeFirst()
            val q = entriesByObject[evicted.objectId]
            if (q != null) {
                if (q.firstOrNull()?.id == evicted.id) {
                    q.removeFirst()
                } else {
                    q.removeAll { it.id == evicted.id }
                }
                if (q.isEmpty()) {
                    entriesByObject.remove(evicted.objectId)
                    unreadByObject.remove(evicted.objectId)
                } else {
                    val unread = unreadByObject[evicted.objectId] ?: 0
                    if (unread > q.size) {
                        unreadByObject[evicted.objectId] = q.size
                    }
                }
            }
        }
        buildSnapshotLocked()
    }

    fun markRead(objectId: UUID? = null): ScriptDebugState = synchronized(lock) {
        if (objectId == null) {
            unreadByObject.clear()
        } else {
            unreadByObject.remove(objectId)
        }
        buildSnapshotLocked()
    }

    fun clearObject(objectId: UUID): ScriptDebugState = synchronized(lock) {
        if (entriesByObject.remove(objectId) != null) {
            unreadByObject.remove(objectId)
            allEntries.removeAll { it.objectId == objectId }
        }
        buildSnapshotLocked()
    }

    fun clearAll(): ScriptDebugState = synchronized(lock) {
        allEntries.clear()
        entriesByObject.clear()
        unreadByObject.clear()
        ScriptDebugState()
    }

    fun purgeMuted(isMuted: (objectId: UUID, objectName: String, ownerId: UUID?) -> Boolean): ScriptDebugState = synchronized(lock) {
        val removedIds = HashSet<UUID>()
        for ((objectId, queue) in entriesByObject) {
            val latest = queue.lastOrNull() ?: continue
            if (isMuted(objectId, latest.objectName, latest.ownerId)) {
                removedIds += objectId
            }
        }
        if (removedIds.isNotEmpty()) {
            for (id in removedIds) {
                entriesByObject.remove(id)
                unreadByObject.remove(id)
            }
            allEntries.removeAll { it.objectId in removedIds }
        }
        buildSnapshotLocked()
    }

    fun snapshot(): ScriptDebugState = synchronized(lock) {
        buildSnapshotLocked()
    }

    private fun removeFromAllEntries(entryId: Long) {
        val idx = allEntries.indexOfFirst { it.id == entryId }
        if (idx >= 0) {
            allEntries.removeAt(idx)
        }
    }

    private fun buildSnapshotLocked(): ScriptDebugState {
        if (allEntries.isEmpty()) return ScriptDebugState()
        val groups = entriesByObject.entries
            .mapNotNull { (objectId, queue) ->
                val list = queue.toList()
                val latest = list.lastOrNull() ?: return@mapNotNull null
                val unread = (unreadByObject[objectId] ?: 0).coerceIn(0, list.size)
                ScriptDebugObjectGroup(
                    objectId = objectId,
                    objectName = latest.objectName,
                    ownerId = latest.ownerId,
                    position = latest.position,
                    entries = list,
                    unreadCount = unread,
                    lastTimestampMs = latest.timestampMs,
                )
            }
            .sortedByDescending { it.lastTimestampMs }
        val totalUnread = groups.sumOf { it.unreadCount }
        return ScriptDebugState(
            entries = allEntries.toList(),
            groups = groups,
            unreadCount = totalUnread,
        )
    }

    companion object {
        const val DEFAULT_MAX_PER_OBJECT: Int = 200
        const val DEFAULT_MAX_TOTAL: Int = 500
    }
}
