package app.linkpoint.core.tools

import app.linkpoint.core.model.Friend
import app.linkpoint.core.net.Messages
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID

/**
 * A named Firestorm-style Contact Set grouping friends with a shared tint color,
 * presence alert policy, and sort preference.
 */
@Serializable
data class ContactSet(
    val id: String,
    val name: String,
    /** Opaque 32-bit ARGB color (`0xFFRRGGBB`). */
    val colorArgb: Long = ContactSets.DEFAULT_COLOR_ARGB,
    /** Whether online/offline presence alerts are enabled for members of this set. */
    val notifyPresence: Boolean = true,
    /** Whether friends in this set are sorted online-first before alphabetical order. */
    val sortByOnline: Boolean = true,
    /** Canonical lowercase UUID strings of residents in this set. */
    val memberIds: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/**
 * Per-account Contact Sets store state, completely independent from off-grid [Contact] records.
 */
@Serializable
data class ContactSetState(
    val schemaVersion: Int = ContactSets.SCHEMA_VERSION,
    val sets: List<ContactSet> = emptyList(),
    /** Map from canonical lowercase resident UUID string to trimmed private alias. */
    val aliases: Map<String, String> = emptyMap(),
) {
    companion object {
        val EMPTY = ContactSetState()
    }
}

/**
 * Cross-surface resolved Contact Set attributes for a single resident.
 *
 * Resolution rules:
 * - **Color**: First matching set in [ContactSetState.sets] order provides [colorArgb].
 *   When `isBlocked` is `true`, [colorArgb] is always `null` so blocked/muted error styling
 *   is never overridden.
 * - **Presence alerts**: `true` when the resident belongs to no sets (preserving default alerts);
 *   otherwise `true` if any matching set has [ContactSet.notifyPresence] enabled, and `false`
 *   only when all matching sets disable presence alerts.
 * - **Alias**: Trimmed per-resident private alias, or `null` if unset.
 */
data class ResolvedContactSetInfo(
    val sets: List<ContactSet> = emptyList(),
    val primarySet: ContactSet? = null,
    val colorArgb: Long? = null,
    val alias: String? = null,
    val shouldNotifyPresence: Boolean = true,
) {
    val hasAlias: Boolean
        get() = !alias.isNullOrBlank()

    fun displayName(
        originalName: String?,
        fallback: String = "—",
    ): String = alias?.takeIf { it.isNotBlank() }
        ?: originalName?.trim()?.takeIf { it.isNotEmpty() }
        ?: fallback

    companion object {
        val EMPTY = ResolvedContactSetInfo()
    }
}

/**
 * Defensive codec, pure state reducer, and deterministic cross-surface resolver for Contact Sets.
 */
object ContactSets {
    const val SCHEMA_VERSION = 1
    const val MAX_SETS = 64
    const val MAX_SET_NAME_LENGTH = 48
    const val MAX_MEMBERS_PER_SET = 500
    const val MAX_ALIASES = 2000
    const val MAX_ALIAS_LENGTH = 64
    const val MAX_BATCH_TELEPORT_RECIPIENTS = 20
    const val BATCH_TELEPORT_INTERVAL_MS = 350L

    const val DEFAULT_COLOR_ARGB: Long = 0xFF2E7D32L

    /** Curated high-contrast swatch palette for Contact Sets. */
    val PALETTE_COLORS: List<Long> = listOf(
        0xFF2E7D32L, // Forest Green
        0xFF1565C0L, // Cobalt Blue
        0xFF6A1B9AL, // Royal Purple
        0xFFC62828L, // Crimson Red
        0xFFEF6C00L, // Amber Orange
        0xFF00838FL, // Deep Teal
        0xFFAD1457L, // Berry Magenta
        0xFF4E342EL, // Espresso Brown
        0xFF283593L, // Indigo
        0xFF558B2FL, // Olive Green
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * Sanitizes a stored or user-supplied ARGB color to an opaque 32-bit `0xFFRRGGBB` value.
     * Zero or negative sentinel values fall back to [DEFAULT_COLOR_ARGB].
     */
    fun sanitizeColorArgb(raw: Long): Long {
        if (raw <= 0L) return DEFAULT_COLOR_ARGB
        val rgb = raw and 0x00FFFFFFL
        return 0xFF000000L or rgb
    }

    fun normalizeUuid(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val parsed = runCatching { UUID.fromString(trimmed) }.getOrNull() ?: return null
        if (parsed == Messages.NULL_UUID) return null
        return parsed.toString().lowercase(Locale.US)
    }

    fun normalizeUuid(id: UUID?): String? {
        if (id == null || id == Messages.NULL_UUID) return null
        return id.toString().lowercase(Locale.US)
    }

    fun sanitizeSetName(raw: String?): String = raw.orEmpty()
        .replace('\n', ' ')
        .replace('\r', ' ')
        .trim()
        .take(MAX_SET_NAME_LENGTH)

    fun sanitizeAlias(raw: String?): String = raw.orEmpty()
        .replace('\n', ' ')
        .replace('\r', ' ')
        .trim()
        .take(MAX_ALIAS_LENGTH)

    fun encode(state: ContactSetState): String = json.encodeToString(ContactSetState.serializer(), state)

    /**
     * Stored JSON is untrusted: corrupt payloads return [ContactSetState.EMPTY],
     * invalid UUIDs/blank names/duplicate set IDs are dropped, and all counts/lengths/colors are clamped.
     */
    fun decode(
        text: String?,
        now: Long = System.currentTimeMillis(),
    ): ContactSetState {
        if (text.isNullOrBlank()) return ContactSetState.EMPTY
        val raw = try {
            json.decodeFromString(ContactSetState.serializer(), text)
        } catch (_: Exception) {
            return ContactSetState.EMPTY
        }
        val seenSetIds = HashSet<String>()
        val sanitizedSets = raw.sets.mapNotNull { set ->
            val cleanId = set.id.trim().take(64)
            val cleanName = sanitizeSetName(set.name)
            if (cleanId.isEmpty() || cleanName.isEmpty() || !seenSetIds.add(cleanId)) {
                return@mapNotNull null
            }
            val cleanMembers = LinkedHashSet<String>()
            for (member in set.memberIds) {
                if (cleanMembers.size >= MAX_MEMBERS_PER_SET) break
                val normalized = normalizeUuid(member) ?: continue
                cleanMembers.add(normalized)
            }
            ContactSet(
                id = cleanId,
                name = cleanName,
                colorArgb = sanitizeColorArgb(set.colorArgb),
                notifyPresence = set.notifyPresence,
                sortByOnline = set.sortByOnline,
                memberIds = cleanMembers.toList(),
                createdAt = if (set.createdAt > 0L) set.createdAt else now,
                updatedAt = if (set.updatedAt > 0L) set.updatedAt else now,
            )
        }.take(MAX_SETS)

        val sanitizedAliases = LinkedHashMap<String, String>()
        for ((rawId, rawAlias) in raw.aliases) {
            if (sanitizedAliases.size >= MAX_ALIASES) break
            val normalizedId = normalizeUuid(rawId) ?: continue
            val cleanAlias = sanitizeAlias(rawAlias)
            if (cleanAlias.isEmpty()) continue
            sanitizedAliases[normalizedId] = cleanAlias
        }

        return ContactSetState(
            schemaVersion = SCHEMA_VERSION,
            sets = sanitizedSets,
            aliases = sanitizedAliases,
        )
    }

    fun setsFor(
        state: ContactSetState,
        residentId: UUID?,
    ): List<ContactSet> {
        val key = normalizeUuid(residentId) ?: return emptyList()
        return state.sets.filter { key in it.memberIds }
    }

    fun aliasFor(
        state: ContactSetState,
        residentId: UUID?,
    ): String? {
        val key = normalizeUuid(residentId) ?: return null
        return state.aliases[key]?.takeIf { it.isNotBlank() }
    }

    fun shouldNotifyPresence(
        state: ContactSetState,
        residentId: UUID?,
    ): Boolean {
        val matching = setsFor(state, residentId)
        if (matching.isEmpty()) return true
        return matching.any { it.notifyPresence }
    }

    fun resolve(
        state: ContactSetState,
        residentId: UUID?,
        isBlocked: Boolean = false,
    ): ResolvedContactSetInfo {
        if (residentId == null || residentId == Messages.NULL_UUID) {
            return ResolvedContactSetInfo.EMPTY
        }
        val matching = setsFor(state, residentId)
        val primary = matching.firstOrNull()
        val alias = aliasFor(state, residentId)
        val shouldNotify = if (matching.isEmpty()) true else matching.any { it.notifyPresence }
        return ResolvedContactSetInfo(
            sets = matching,
            primarySet = primary,
            colorArgb = if (isBlocked) null else primary?.colorArgb,
            alias = alias,
            shouldNotifyPresence = shouldNotify,
        )
    }

    fun createSet(
        state: ContactSetState,
        name: String,
        colorArgb: Long = DEFAULT_COLOR_ARGB,
        notifyPresence: Boolean = true,
        sortByOnline: Boolean = true,
        memberIds: Collection<UUID> = emptyList(),
        id: String = UUID.randomUUID().toString(),
        now: Long = System.currentTimeMillis(),
    ): ContactSetState {
        val cleanName = sanitizeSetName(name)
        val cleanId = id.trim().take(64)
        if (cleanName.isEmpty() || cleanId.isEmpty() || state.sets.size >= MAX_SETS) return state
        if (state.sets.any { it.id == cleanId }) return state
        val normalizedMembers = memberIds.mapNotNull { normalizeUuid(it) }.distinct().take(MAX_MEMBERS_PER_SET)
        val newSet = ContactSet(
            id = cleanId,
            name = cleanName,
            colorArgb = sanitizeColorArgb(colorArgb),
            notifyPresence = notifyPresence,
            sortByOnline = sortByOnline,
            memberIds = normalizedMembers,
            createdAt = now,
            updatedAt = now,
        )
        return state.copy(sets = state.sets + newSet)
    }

    fun updateSet(
        state: ContactSetState,
        setId: String,
        name: String,
        colorArgb: Long,
        notifyPresence: Boolean,
        sortByOnline: Boolean,
        now: Long = System.currentTimeMillis(),
    ): ContactSetState {
        val cleanName = sanitizeSetName(name)
        if (cleanName.isEmpty()) return state
        val idx = state.sets.indexOfFirst { it.id == setId }
        if (idx < 0) return state
        val current = state.sets[idx]
        val updated = current.copy(
            name = cleanName,
            colorArgb = sanitizeColorArgb(colorArgb),
            notifyPresence = notifyPresence,
            sortByOnline = sortByOnline,
            updatedAt = now,
        )
        val nextSets = state.sets.toMutableList().apply { this[idx] = updated }
        return state.copy(sets = nextSets)
    }

    fun deleteSet(
        state: ContactSetState,
        setId: String,
    ): ContactSetState {
        val nextSets = state.sets.filterNot { it.id == setId }
        if (nextSets.size == state.sets.size) return state
        return state.copy(sets = nextSets)
    }

    fun setMembership(
        state: ContactSetState,
        setId: String,
        residentId: UUID,
        isMember: Boolean,
        now: Long = System.currentTimeMillis(),
    ): ContactSetState {
        val key = normalizeUuid(residentId) ?: return state
        val idx = state.sets.indexOfFirst { it.id == setId }
        if (idx < 0) return state
        val current = state.sets[idx]
        val nextMembers = if (isMember) {
            if (key in current.memberIds || current.memberIds.size >= MAX_MEMBERS_PER_SET) {
                return state
            }
            current.memberIds + key
        } else {
            if (key !in current.memberIds) return state
            current.memberIds.filterNot { it == key }
        }
        val nextSets = state.sets.toMutableList().apply {
            this[idx] = current.copy(memberIds = nextMembers, updatedAt = now)
        }
        return state.copy(sets = nextSets)
    }

    fun setMembers(
        state: ContactSetState,
        setId: String,
        memberIds: Collection<UUID>,
        now: Long = System.currentTimeMillis(),
    ): ContactSetState {
        val idx = state.sets.indexOfFirst { it.id == setId }
        if (idx < 0) return state
        val normalized = memberIds.mapNotNull { normalizeUuid(it) }.distinct().take(MAX_MEMBERS_PER_SET)
        val current = state.sets[idx]
        val nextSets = state.sets.toMutableList().apply {
            this[idx] = current.copy(memberIds = normalized, updatedAt = now)
        }
        return state.copy(sets = nextSets)
    }

    fun setAlias(
        state: ContactSetState,
        residentId: UUID,
        alias: String?,
    ): ContactSetState {
        val key = normalizeUuid(residentId) ?: return state
        val clean = sanitizeAlias(alias)
        if (clean.isEmpty()) {
            if (key !in state.aliases) return state
            val next = LinkedHashMap(state.aliases).apply { remove(key) }
            return state.copy(aliases = next)
        }
        if (key !in state.aliases && state.aliases.size >= MAX_ALIASES) return state
        if (state.aliases[key] == clean) return state
        val next = LinkedHashMap(state.aliases).apply { put(key, clean) }
        return state.copy(aliases = next)
    }

    /**
     * Returns online friends belonging to [set], excluding [selfId] and [Messages.NULL_UUID],
     * capped at [maxCount] for safe batch conference or teleport actions.
     */
    fun onlineBatchRecipients(
        set: ContactSet,
        friends: Collection<Friend>,
        selfId: UUID?,
        maxCount: Int = MAX_BATCH_TELEPORT_RECIPIENTS,
    ): List<Friend> {
        val memberKeys = set.memberIds.toHashSet()
        return friends
            .asSequence()
            .filter { f ->
                f.online == true &&
                    f.id != Messages.NULL_UUID &&
                    f.id != selfId &&
                    normalizeUuid(f.id) in memberKeys
            }
            .distinctBy { it.id }
            .take(maxCount.coerceAtLeast(0))
            .toList()
    }
}
