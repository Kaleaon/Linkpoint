package app.linkpoint.viewer.data

import java.util.UUID

/** User-selectable per-group chat silence durations. */
enum class GroupSilenceDuration(val durationMs: Long?) {
    FIFTEEN_MINUTES(15L * 60L * 1_000L),
    ONE_HOUR(60L * 60L * 1_000L),
    UNTIL_RELOG(null),
    INDEFINITE(null),
}

/** Active silence rule for a group chat (either persisted or session-only until relog). */
sealed interface GroupSilenceRule {
    data object Indefinite : GroupSilenceRule
    data class SnoozedUntil(val expiresAtMs: Long) : GroupSilenceRule
    data object UntilRelog : GroupSilenceRule
}

/** Persisted per-group silence entry stored in [Prefs]. */
sealed interface PersistedGroupSilence {
    data object Indefinite : PersistedGroupSilence
    data class SnoozedUntil(val expiresAtMs: Long) : PersistedGroupSilence

    fun toRule(): GroupSilenceRule = when (this) {
        Indefinite -> GroupSilenceRule.Indefinite
        is SnoozedUntil -> GroupSilenceRule.SnoozedUntil(expiresAtMs)
    }

    fun isActiveAt(nowMs: Long): Boolean = when (this) {
        Indefinite -> true
        is SnoozedUntil -> expiresAtMs > nowMs
    }
}

/**
 * Combined reactive state for per-group chat muting and timed snoozes.
 *
 * [persisted] entries survive app restarts via [Prefs]; [untilRelog] entries remain in memory
 * for the active session and clear automatically on disconnect or logout.
 */
data class GroupChatSilenceState(
    val persisted: Map<UUID, PersistedGroupSilence> = emptyMap(),
    val untilRelog: Set<UUID> = emptySet(),
) {
    fun activeRuleFor(groupId: UUID, nowMs: Long): GroupSilenceRule? {
        val persistedRule = persisted[groupId]
        if (persistedRule != null && persistedRule.isActiveAt(nowMs)) {
            return persistedRule.toRule()
        }
        if (groupId in untilRelog) {
            return GroupSilenceRule.UntilRelog
        }
        return null
    }

    fun isSilenced(groupId: UUID, nowMs: Long): Boolean = activeRuleFor(groupId, nowMs) != null

    fun hasExpiredPersisted(nowMs: Long): Boolean = persisted.values.any { !it.isActiveAt(nowMs) }

    fun pruneExpired(nowMs: Long): GroupChatSilenceState {
        if (!hasExpiredPersisted(nowMs)) return this
        val activePersisted = persisted.filterValues { it.isActiveAt(nowMs) }
        return copy(persisted = activePersisted)
    }

    companion object {
        /** Returns remaining snooze minutes rounded up (minimum 1 while active, 0 once expired). */
        fun remainingMinutes(expiresAtMs: Long, nowMs: Long): Int {
            val remainingMs = expiresAtMs - nowMs
            if (remainingMs <= 0L) return 0
            return ((remainingMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
        }
    }
}

/**
 * Deterministic comma-separated codec for persisted per-group silence rules.
 *
 * Wire format: `<uuid>=indefinite,<uuid>=<epochMillis>` sorted by UUID string.
 */
object GroupChatSilenceCodec {
    private const val INDEFINITE_TOKEN = "indefinite"

    fun encode(
        rules: Map<UUID, PersistedGroupSilence>,
        nowMs: Long = Long.MIN_VALUE,
    ): String {
        if (rules.isEmpty()) return ""
        return rules.entries
            .asSequence()
            .filter { (_, rule) -> rule.isActiveAt(nowMs) }
            .sortedBy { (id, _) -> id.toString() }
            .joinToString(",") { (id, rule) ->
                val valueToken = when (rule) {
                    PersistedGroupSilence.Indefinite -> INDEFINITE_TOKEN
                    is PersistedGroupSilence.SnoozedUntil -> rule.expiresAtMs.toString()
                }
                "$id=$valueToken"
            }
    }

    fun decode(
        raw: String?,
        nowMs: Long = Long.MIN_VALUE,
    ): Map<UUID, PersistedGroupSilence> {
        val text = raw.orEmpty()
        if (text.isBlank()) return emptyMap()
        val result = LinkedHashMap<UUID, PersistedGroupSilence>()
        for (token in text.split(',')) {
            val trimmed = token.trim()
            if (trimmed.isEmpty()) continue
            val sep = trimmed.indexOf('=')
            if (sep <= 0 || sep >= trimmed.lastIndex) continue
            val idPart = trimmed.substring(0, sep).trim()
            val valuePart = trimmed.substring(sep + 1).trim()
            val groupId = runCatching { UUID.fromString(idPart) }.getOrNull() ?: continue
            val rule = if (valuePart.equals(INDEFINITE_TOKEN, ignoreCase = true)) {
                PersistedGroupSilence.Indefinite
            } else {
                val expiresAtMs = valuePart.toLongOrNull() ?: continue
                if (expiresAtMs <= 0L || expiresAtMs <= nowMs) continue
                PersistedGroupSilence.SnoozedUntil(expiresAtMs)
            }
            result[groupId] = rule
        }
        return result
    }
}
