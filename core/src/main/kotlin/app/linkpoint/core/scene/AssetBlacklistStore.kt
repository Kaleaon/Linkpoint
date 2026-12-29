package app.linkpoint.core.scene

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Asset category for entries in [AssetBlacklistStore], aligned with Firestorm's
 * `FSAssetBlacklist` (`Object`, `Avatar`, `Texture`, `Sound`).
 */
enum class AssetBlacklistType(
    val wireKey: String,
    val label: String,
) {
    OBJECT("object", "Object"),
    AVATAR("avatar", "Avatar"),
    TEXTURE("texture", "Texture"),
    SOUND("sound", "Sound"),
    ;

    companion object {
        fun byWireKey(key: String?): AssetBlacklistType = entries.firstOrNull {
            it.wireKey.equals(key?.trim(), ignoreCase = true) ||
                it.name.equals(key?.trim(), ignoreCase = true)
        } ?: OBJECT
    }
}

/**
 * Single temporary or permanent Asset Blacklist entry.
 */
data class AssetBlacklistEntry(
    val id: UUID,
    val name: String,
    val type: AssetBlacklistType,
    val regionName: String,
    val timestampMs: Long,
)

/**
 * Immutable snapshot of temporary (session-only) and permanent (persisted) blacklist entries,
 * with precomputed UUID lookup sets for lock-free per-frame culling and hit testing.
 */
data class AssetBlacklistSnapshot(
    val temporaryEntries: List<AssetBlacklistEntry> = emptyList(),
    val permanentEntries: List<AssetBlacklistEntry> = emptyList(),
) {
    val temporaryIds: Set<UUID> = if (temporaryEntries.isEmpty()) emptySet() else temporaryEntries.mapTo(HashSet(temporaryEntries.size)) { it.id }
    val permanentIds: Set<UUID> = if (permanentEntries.isEmpty()) emptySet() else permanentEntries.mapTo(HashSet(permanentEntries.size)) { it.id }
    val allIds: Set<UUID> = when {
        temporaryIds.isEmpty() -> permanentIds

        permanentIds.isEmpty() -> temporaryIds

        else -> HashSet<UUID>(temporaryIds.size + permanentIds.size).apply {
            addAll(temporaryIds)
            addAll(permanentIds)
        }
    }

    /** UUIDs of derendered objects and avatars (used for scene culling, rendering, particles, and picking). */
    val objectAndAvatarIds: Set<UUID> = buildSet {
        for (e in temporaryEntries) {
            if (e.type == AssetBlacklistType.OBJECT || e.type == AssetBlacklistType.AVATAR) add(e.id)
        }
        for (e in permanentEntries) {
            if (e.type == AssetBlacklistType.OBJECT || e.type == AssetBlacklistType.AVATAR) add(e.id)
        }
    }

    /** UUIDs of blacklisted textures (used to suppress matching particle/surface textures). */
    val textureIds: Set<UUID> = buildSet {
        for (e in temporaryEntries) {
            if (e.type == AssetBlacklistType.TEXTURE) add(e.id)
        }
        for (e in permanentEntries) {
            if (e.type == AssetBlacklistType.TEXTURE) add(e.id)
        }
    }

    /** UUIDs of blacklisted sounds. */
    val soundIds: Set<UUID> = buildSet {
        for (e in temporaryEntries) {
            if (e.type == AssetBlacklistType.SOUND) add(e.id)
        }
        for (e in permanentEntries) {
            if (e.type == AssetBlacklistType.SOUND) add(e.id)
        }
    }

    val allEntries: List<AssetBlacklistEntry> get() = temporaryEntries + permanentEntries
    val isEmpty: Boolean get() = temporaryEntries.isEmpty() && permanentEntries.isEmpty()

    operator fun contains(id: UUID): Boolean = id in allIds
    fun isTemporary(id: UUID): Boolean = id in temporaryIds
    fun isPermanent(id: UUID): Boolean = id in permanentIds

    companion object {
        val EMPTY = AssetBlacklistSnapshot()
    }
}

/**
 * Pure-Kotlin JSON codec for persisting permanent [AssetBlacklistEntry] records per account/grid.
 */
object AssetBlacklistCodec {
    const val MAX_ENTRIES = 5_000
    private val ZERO_UUID = UUID(0L, 0L)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    private data class WireEntry(
        val id: String,
        val name: String = "",
        val type: String = AssetBlacklistType.OBJECT.wireKey,
        val regionName: String = "",
        val timestampMs: Long = 0L,
    )

    fun encode(entries: Collection<AssetBlacklistEntry>): String {
        val wire = entries.take(MAX_ENTRIES).map { e ->
            WireEntry(
                id = e.id.toString(),
                name = e.name.take(160),
                type = e.type.wireKey,
                regionName = e.regionName.take(120),
                timestampMs = e.timestampMs.coerceAtLeast(0L),
            )
        }
        return json.encodeToString(ListSerializer(WireEntry.serializer()), wire)
    }

    fun decode(raw: String?): List<AssetBlacklistEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        val parsed = try {
            json.decodeFromString(ListSerializer(WireEntry.serializer()), raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val seen = HashSet<UUID>(parsed.size)
        val out = ArrayList<AssetBlacklistEntry>(parsed.size)
        for (w in parsed) {
            if (out.size >= MAX_ENTRIES) break
            val uuid = try {
                UUID.fromString(w.id.trim())
            } catch (_: Exception) {
                continue
            }
            if (uuid == ZERO_UUID || !seen.add(uuid)) continue
            out += AssetBlacklistEntry(
                id = uuid,
                name = w.name.trim().take(160),
                type = AssetBlacklistType.byWireKey(w.type),
                regionName = w.regionName.trim().take(120),
                timestampMs = w.timestampMs.coerceAtLeast(0L),
            )
        }
        return out
    }
}

/**
 * Thread-safe store tracking temporary session-only derendered UUIDs and persisted permanent
 * Asset Blacklist entries, exposing reactive [StateFlow] updates to renderers and UI.
 *
 * Guardrails:
 * - Never allows derendering the resident's own avatar (`selfAvatarId`).
 * - Temporary entries stay in memory only and are cleared on logout or region change.
 * - Permanent entries are persisted per account/grid by the host layer.
 */
class AssetBlacklistStore(
    initialPermanent: List<AssetBlacklistEntry> = emptyList(),
) {
    private val lock = Any()
    private val temporary = LinkedHashMap<UUID, AssetBlacklistEntry>()
    private val permanent = LinkedHashMap<UUID, AssetBlacklistEntry>()

    @Volatile
    var version: Long = 0L
        private set

    private val _state: MutableStateFlow<AssetBlacklistSnapshot>

    val state: StateFlow<AssetBlacklistSnapshot>

    init {
        for (entry in initialPermanent) {
            if (entry.id != ZERO_UUID) {
                permanent[entry.id] = entry
            }
        }
        _state = MutableStateFlow(buildSnapshotLocked())
        state = _state.asStateFlow()
    }

    /** Add a session-only temporary derender entry. Returns false if rejected (self avatar or null UUID). */
    fun addTemporary(
        entry: AssetBlacklistEntry,
        selfAvatarId: UUID? = null,
    ): Boolean {
        if (!isValidTarget(entry.id, selfAvatarId)) return false
        synchronized(lock) {
            if (entry.id in permanent) return false
            temporary[entry.id] = entry
            publishLocked()
            return true
        }
    }

    /** Add or promote an entry to the permanent blacklist. Returns false if rejected (self avatar or null UUID). */
    fun addPermanent(
        entry: AssetBlacklistEntry,
        selfAvatarId: UUID? = null,
    ): Boolean {
        if (!isValidTarget(entry.id, selfAvatarId)) return false
        synchronized(lock) {
            temporary.remove(entry.id)
            permanent[entry.id] = entry
            publishLocked()
            return true
        }
    }

    /** Remove [id] from both temporary and permanent blacklists so visibility restores immediately. */
    fun remove(id: UUID): Boolean = synchronized(lock) {
        val removedTemp = temporary.remove(id) != null
        val removedPerm = permanent.remove(id) != null
        if (removedTemp || removedPerm) {
            publishLocked()
            true
        } else {
            false
        }
    }

    /** Clear all session-only temporary derenders (e.g. on logout or region change). */
    fun clearTemporary(): Boolean = synchronized(lock) {
        if (temporary.isEmpty()) return false
        temporary.clear()
        publishLocked()
        true
    }

    /** Replace the permanent blacklist entries (e.g. after switching accounts or grids). */
    fun loadPermanent(
        entries: List<AssetBlacklistEntry>,
        clearTemporary: Boolean = false,
        selfAvatarId: UUID? = null,
    ) {
        synchronized(lock) {
            permanent.clear()
            for (entry in entries) {
                if (isValidTarget(entry.id, selfAvatarId)) {
                    permanent[entry.id] = entry
                }
            }
            if (clearTemporary) {
                temporary.clear()
            } else {
                // Ensure no temporary duplicates of newly loaded permanent entries remain.
                for (id in permanent.keys) temporary.remove(id)
            }
            publishLocked()
        }
    }

    /** Clear both temporary and permanent entries. */
    fun clearAll(): Boolean = synchronized(lock) {
        if (temporary.isEmpty() && permanent.isEmpty()) return false
        temporary.clear()
        permanent.clear()
        publishLocked()
        true
    }

    fun isBlacklisted(id: UUID?): Boolean = id != null && id in _state.value.allIds

    fun isObjectDerendered(
        obj: SimObject,
        scene: SceneStore,
        selfAvatarId: UUID? = null,
    ): Boolean = isObjectDerendered(obj, scene, _state.value.objectAndAvatarIds, selfAvatarId)

    private fun buildSnapshotLocked(): AssetBlacklistSnapshot = AssetBlacklistSnapshot(
        temporaryEntries = temporary.values.sortedByDescending { it.timestampMs },
        permanentEntries = permanent.values.sortedByDescending { it.timestampMs },
    )

    private fun publishLocked() {
        version++
        _state.value = buildSnapshotLocked()
    }

    companion object {
        val ZERO_UUID: UUID = UUID(0L, 0L)
        private const val MAX_PARENT_DEPTH = 8

        fun isValidTarget(
            id: UUID?,
            selfAvatarId: UUID? = null,
        ): Boolean = id != null && id != ZERO_UUID && (selfAvatarId == null || id != selfAvatarId)

        /**
         * Pure check returning true when [obj] or any ancestor in its linkset / attachment parent
         * chain (up to root prim or wearing avatar) is present in [derenderedIds].
         *
         * Never derenders the local resident's own avatar ([selfAvatarId]).
         */
        fun isObjectDerendered(
            obj: SimObject,
            scene: SceneStore,
            derenderedIds: Set<UUID>,
            selfAvatarId: UUID? = null,
        ): Boolean {
            if (derenderedIds.isEmpty()) return false
            val selfFullId = obj.fullId
            if (obj.isAvatar && selfAvatarId != null && selfFullId == selfAvatarId) return false
            if (selfFullId != null && selfFullId != selfAvatarId && selfFullId in derenderedIds) return true

            var cur = obj
            var depth = 0
            while (cur.parentId != 0L && depth++ < MAX_PARENT_DEPTH) {
                val parent = scene.get(cur.parentId) ?: break
                val parentFullId = parent.fullId
                if (parentFullId != null && parentFullId != selfAvatarId && parentFullId in derenderedIds) {
                    return true
                }
                cur = parent
            }
            return false
        }
    }
}
