package app.linkpoint.core.chat

import java.util.Locale
import java.util.UUID

/**
 * Bounded sent-message history buffer for a single chat thread.
 *
 * Preserves the user's active unsent draft while cycling backward (older) and forward (newer)
 * through previously sent lines, and skips consecutive duplicate entries.
 */
class ChatInputHistoryBuffer(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive, was $maxEntries" }
    }

    private val lines = ArrayList<String>()
    private var cursor: Int? = null
    private var savedDraft: String? = null

    val size: Int
        get() = lines.size

    val isRecalling: Boolean
        get() = cursor != null

    val canRecallPrevious: Boolean
        get() = lines.isNotEmpty() && (cursor == null || cursor!! > 0)

    val canRecallNext: Boolean
        get() = cursor != null

    fun entries(): List<String> = lines.toList()

    fun record(line: String) {
        if (line.isBlank()) return
        if (lines.lastOrNull() != line) {
            lines.add(line)
            while (lines.size > maxEntries) {
                val _ = lines.removeAt(0)
            }
        }
        cancelRecall()
    }

    /**
     * Steps backward to an older sent line. When entering recall mode from an active draft,
     * [currentDraft] is preserved so stepping forward past the newest sent line restores it.
     */
    fun recallPrevious(currentDraft: String): String? {
        if (lines.isEmpty()) return null
        val current = cursor
        return when {
            current == null -> {
                savedDraft = currentDraft
                cursor = lines.lastIndex
                lines[lines.lastIndex]
            }

            current > 0 -> {
                val nextIndex = current - 1
                cursor = nextIndex
                lines[nextIndex]
            }

            else -> null
        }
    }

    /**
     * Steps forward to a newer sent line, or exits recall mode and restores the saved draft
     * when stepping past the newest sent line.
     */
    fun recallNext(): String? {
        val current = cursor ?: return null
        return if (current < lines.lastIndex) {
            val nextIndex = current + 1
            cursor = nextIndex
            lines[nextIndex]
        } else {
            val restored = savedDraft.orEmpty()
            cancelRecall()
            restored
        }
    }

    /** Exits recall mode (for example when the user manually edits the composer text). */
    fun cancelRecall() {
        cursor = null
        savedDraft = null
    }

    fun clear() {
        lines.clear()
        cancelRecall()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 50

        /**
         * Pure ring-buffer append helper for immutable `StateFlow`-backed history stores.
         * Ignores blank lines, suppresses consecutive duplicates, and evicts oldest entries
         * beyond [maxEntries].
         */
        fun appendLine(
            existing: List<String>,
            line: String,
            maxEntries: Int = DEFAULT_MAX_ENTRIES,
        ): List<String> {
            require(maxEntries > 0) { "maxEntries must be positive, was $maxEntries" }
            if (line.isBlank()) return existing
            if (existing.lastOrNull() == line) return existing
            val overflow = (existing.size + 1) - maxEntries
            return if (overflow > 0) {
                existing.drop(overflow) + line
            } else {
                existing + line
            }
        }
    }
}

/** A resident candidate eligible for `@mention` autocomplete. */
data class MentionCandidate(
    val id: UUID,
    val displayName: String,
    val distanceMeters: Double? = null,
)

/** Active `@mention` token span detected at the composer cursor. */
data class MentionQuery(
    val startIndex: Int,
    val endIndex: Int,
    val query: String,
)

/** Result of replacing an active `@mention` query with a selected resident's display name. */
data class MentionReplacement(
    val text: String,
    val cursorPosition: Int,
)

/**
 * Pure `@mention` query parser, matcher, and text replacer for chat composers.
 */
object ChatMentionMatcher {
    const val DEFAULT_MAX_RESULTS: Int = 8
    private const val MAX_QUERY_LENGTH: Int = 48
    private const val UNKNOWN_PLACEHOLDER: String = "—"

    /**
     * Extracts an active `@mention` query immediately preceding [cursorPosition] on the current line.
     *
     * Returns `null` when the selection is not collapsed (`selectionStart != cursorPosition`),
     * when no `@` token precedes the cursor on the current line, or when `@` is embedded in
     * another word (such as an email address).
     */
    fun extractMentionQuery(
        text: String,
        cursorPosition: Int,
        selectionStart: Int = cursorPosition,
    ): MentionQuery? {
        if (selectionStart != cursorPosition) return null
        val cursor = cursorPosition.coerceIn(0, text.length)
        if (cursor == 0) return null

        var index = cursor - 1
        while (index >= 0) {
            val ch = text[index]
            if (ch == '\n' || ch == '\r') return null
            if (ch == '@') {
                val precededByBoundary = index == 0 || text[index - 1].isWhitespace()
                if (!precededByBoundary) return null
                val query = text.substring(index + 1, cursor)
                if (query.length > MAX_QUERY_LENGTH) return null
                // Avoid triggering after double spaces or trailing space without any non-space query.
                if (query.startsWith(" ") || query.contains("  ")) return null
                return MentionQuery(
                    startIndex = index,
                    endIndex = cursor,
                    query = query,
                )
            }
            if (cursor - index > MAX_QUERY_LENGTH + 1) return null
            index--
        }
        return null
    }

    /**
     * Filters and ranks [candidates] against [query] by full-name prefix or word-boundary prefix,
     * sorted by distance ascending (unknown distances last), then match specificity, then name.
     */
    fun matchCandidates(
        query: String,
        candidates: List<MentionCandidate>,
        maxResults: Int = DEFAULT_MAX_RESULTS,
    ): List<MentionCandidate> {
        if (maxResults <= 0 || candidates.isEmpty()) return emptyList()

        val deduplicated = LinkedHashMap<UUID, MentionCandidate>(candidates.size)
        for (raw in candidates) {
            val trimmedName = raw.displayName.trim()
            if (trimmedName.isEmpty() || trimmedName == UNKNOWN_PLACEHOLDER) continue
            val sanitizedDistance = raw.distanceMeters?.takeIf { it.isFinite() && it >= 0.0 }
            val normalized = raw.copy(
                displayName = trimmedName,
                distanceMeters = sanitizedDistance,
            )
            val existing = deduplicated[normalized.id]
            if (existing == null || isCloser(normalized.distanceMeters, existing.distanceMeters)) {
                deduplicated[normalized.id] = normalized
            }
        }

        val needle = query.lowercase(Locale.ROOT)
        val ranked = ArrayList<RankedCandidate>(deduplicated.size)
        for (candidate in deduplicated.values) {
            val matchRank = computeMatchRank(candidate.displayName, needle) ?: continue
            ranked.add(
                RankedCandidate(
                    candidate = candidate,
                    matchRank = matchRank,
                    sortDistance = candidate.distanceMeters ?: Double.POSITIVE_INFINITY,
                    sortName = candidate.displayName.lowercase(Locale.ROOT),
                ),
            )
        }

        ranked.sortWith(
            compareBy<RankedCandidate>(
                { it.sortDistance },
                { it.matchRank },
                { it.sortName },
            ),
        )
        return ranked.take(maxResults).map { it.candidate }
    }

    /**
     * Replaces [query] in [text] with `@<displayName> `, avoiding duplicate trailing spaces
     * when whitespace already follows [MentionQuery.endIndex].
     */
    fun applyMention(
        text: String,
        query: MentionQuery,
        candidate: MentionCandidate,
    ): MentionReplacement {
        val safeStart = query.startIndex.coerceIn(0, text.length)
        val safeEnd = query.endIndex.coerceIn(safeStart, text.length)
        val prefix = text.substring(0, safeStart)
        val suffix = text.substring(safeEnd)
        val mentionToken = "@${candidate.displayName.trim()}"
        val hasFollowingSpace = suffix.isNotEmpty() && suffix[0] == ' '
        val insertion = if (hasFollowingSpace) mentionToken else "$mentionToken "
        val updated = prefix + insertion + suffix
        val newCursor = prefix.length + mentionToken.length + 1
        return MentionReplacement(
            text = updated,
            cursorPosition = newCursor.coerceIn(0, updated.length),
        )
    }

    /**
     * Returns whether hardware Up/Down arrow keys should cycle sent-message history.
     *
     * Plain Up/Down cycles history in single-line inputs; inside multi-line text blocks,
     * `Ctrl` must be held so plain arrows continue moving the text cursor between lines.
     */
    fun shouldHandleHistoryKey(
        text: String,
        isCtrlPressed: Boolean,
    ): Boolean = isCtrlPressed || !text.contains('\n')

    private fun isCloser(candidateDistance: Double?, existingDistance: Double?): Boolean = when {
        candidateDistance == null -> false
        existingDistance == null -> true
        else -> candidateDistance < existingDistance
    }

    private fun computeMatchRank(displayName: String, lowercaseNeedle: String): Int? {
        if (lowercaseNeedle.isEmpty()) return 0
        val lowerName = displayName.lowercase(Locale.ROOT)
        if (lowerName.startsWith(lowercaseNeedle)) return 0
        val tokens = lowerName.split(WORD_SEPARATOR_REGEX)
        for (token in tokens) {
            if (token.isNotEmpty() && token.startsWith(lowercaseNeedle)) {
                return 1
            }
        }
        return null
    }

    private data class RankedCandidate(
        val candidate: MentionCandidate,
        val matchRank: Int,
        val sortDistance: Double,
        val sortName: String,
    )

    private val WORD_SEPARATOR_REGEX = Regex("[\\s._-]+")
}
