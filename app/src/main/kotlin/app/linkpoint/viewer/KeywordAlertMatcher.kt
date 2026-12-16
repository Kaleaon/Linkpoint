package app.linkpoint.viewer

import java.util.Locale
import java.util.regex.Pattern

/**
 * Chat channel scopes that can independently participate in custom keyword matching.
 */
enum class KeywordAlertScope {
    LOCAL_CHAT,
    PRIVATE_IM,
    GROUP_CHAT,
}

/**
 * Themed highlight accent style for matched chat messages and inline keyword spans.
 * Resolved to Material 3 / Linkpoint palette tokens in the UI layer so all dark, light, and
 * custom palette families remain legible.
 */
enum class KeywordHighlightStyle(val key: String) {
    AMBER("amber"),
    PRIMARY("primary"),
    TERTIARY("tertiary"),
    ERROR("error"),
    ;

    companion object {
        fun fromKey(raw: String?): KeywordHighlightStyle = entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: AMBER
    }
}

/**
 * Immutable user configuration for custom chat keyword alerts.
 */
data class KeywordAlertConfig(
    val enabled: Boolean = false,
    val rawKeywords: String = "",
    val includeAvatarName: Boolean = true,
    val wholeWordsOnly: Boolean = true,
    val watchLocalChat: Boolean = true,
    val watchPrivateIm: Boolean = true,
    val watchGroupChat: Boolean = true,
    val highlightStyle: KeywordHighlightStyle = KeywordHighlightStyle.AMBER,
) {
    fun isScopeEnabled(scope: KeywordAlertScope): Boolean = when (scope) {
        KeywordAlertScope.LOCAL_CHAT -> watchLocalChat
        KeywordAlertScope.PRIVATE_IM -> watchPrivateIm
        KeywordAlertScope.GROUP_CHAT -> watchGroupChat
    }
}

/**
 * Half-open `[start, end)` character span of a matched keyword in a chat message.
 */
data class KeywordMatchSpan(
    val start: Int,
    val end: Int,
    val matchedText: String,
)

/**
 * Pure-Kotlin, precompiled keyword matcher shared across chat transcript highlighting,
 * [AlertEventClassifier], [ForegroundAlertRouter], and [BackgroundNotificationManager].
 *
 * Uses a single precompiled alternation [Pattern] with escaped literal terms (no user regex
 * injection) so each message scan runs in a single linear pass with zero regex recompilation
 * during `LazyColumn` scrolling.
 */
class KeywordAlertMatcher private constructor(
    val config: KeywordAlertConfig,
    val effectiveKeywords: List<String>,
    private val pattern: Pattern?,
) {
    /** Returns `true` if keyword alerts are enabled, [scope] is watched, and [text] matches. */
    fun matches(text: String, scope: KeywordAlertScope): Boolean {
        if (!config.enabled || !config.isScopeEnabled(scope)) return false
        return matchesCompiledPattern(text)
    }

    /** Returns non-overlapping matched spans in [text] when enabled and [scope] is watched. */
    fun findMatches(text: String, scope: KeywordAlertScope): List<KeywordMatchSpan> {
        if (!config.enabled || !config.isScopeEnabled(scope)) return emptyList()
        return findMatchesCompiled(text)
    }

    /**
     * Returns non-overlapping matched spans in [text] regardless of [KeywordAlertConfig.enabled]
     * or scope toggles, used by the Settings live preview bubble.
     */
    fun findMatchesForPreview(text: String): List<KeywordMatchSpan> = findMatchesCompiled(text)

    private fun matchesCompiledPattern(text: String): Boolean {
        val compiled = pattern ?: return false
        if (text.isEmpty()) return false
        return compiled.matcher(text).find()
    }

    private fun findMatchesCompiled(text: String): List<KeywordMatchSpan> {
        val compiled = pattern ?: return emptyList()
        if (text.isEmpty()) return emptyList()
        val matcher = compiled.matcher(text)
        if (!matcher.find()) return emptyList()
        val spans = ArrayList<KeywordMatchSpan>()
        do {
            spans.add(
                KeywordMatchSpan(
                    start = matcher.start(),
                    end = matcher.end(),
                    matchedText = matcher.group(),
                ),
            )
        } while (matcher.find())
        return spans
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is KeywordAlertMatcher) return false
        return config == other.config && effectiveKeywords == other.effectiveKeywords
    }

    override fun hashCode(): Int {
        var result = config.hashCode()
        result = 31 * result + effectiveKeywords.hashCode()
        return result
    }

    companion object {
        private val KEYWORD_DELIMITERS = Regex("[,\\r\\n]+")
        private const val LEGACY_RESIDENT_SUFFIX = " resident"

        /**
         * Parses comma-separated or newline-separated keywords, trimming whitespace, ignoring
         * blank entries, and deduplicating case-insensitively while preserving order.
         */
        fun parseKeywords(raw: String): List<String> {
            if (raw.isBlank()) return emptyList()
            val seen = HashSet<String>()
            val result = ArrayList<String>()
            for (token in raw.split(KEYWORD_DELIMITERS)) {
                val trimmed = token.trim()
                if (trimmed.isEmpty()) continue
                val key = trimmed.lowercase(Locale.ROOT)
                if (seen.add(key)) {
                    result.add(trimmed)
                }
            }
            return result
        }

        /**
         * Compiles a [KeywordAlertMatcher] for [config] and the optional signed-in [avatarName].
         */
        fun compile(
            config: KeywordAlertConfig,
            avatarName: String? = null,
        ): KeywordAlertMatcher {
            val seen = HashSet<String>()
            val terms = ArrayList<String>()

            fun addTerm(raw: String?) {
                val trimmed = raw?.trim().orEmpty()
                if (trimmed.isEmpty()) return
                val key = trimmed.lowercase(Locale.ROOT)
                if (seen.add(key)) {
                    terms.add(trimmed)
                }
            }

            for (kw in parseKeywords(config.rawKeywords)) {
                addTerm(kw)
            }

            if (config.includeAvatarName) {
                val cleanAvatar = avatarName?.trim()?.takeIf { it.isNotEmpty() && it != "—" }
                if (cleanAvatar != null) {
                    addTerm(cleanAvatar)
                    if (cleanAvatar.lowercase(Locale.ROOT).endsWith(LEGACY_RESIDENT_SUFFIX)) {
                        val base = cleanAvatar.dropLast(LEGACY_RESIDENT_SUFFIX.length).trim()
                        if (base.isNotEmpty()) {
                            addTerm(base)
                        }
                    }
                }
            }

            if (terms.isEmpty()) {
                return KeywordAlertMatcher(
                    config = config,
                    effectiveKeywords = emptyList(),
                    pattern = null,
                )
            }

            // Sort longest-first so multi-word phrases win over shorter prefixes in alternation.
            val orderedForRegex = terms.sortedByDescending { it.length }
            val alternation = orderedForRegex.joinToString(separator = "|") { term ->
                val quoted = Pattern.quote(term)
                if (config.wholeWordsOnly) {
                    val startBoundary = if (isWordChar(term.first())) "(?<![\\p{L}\\p{N}_])" else ""
                    val endBoundary = if (isWordChar(term.last())) "(?![\\p{L}\\p{N}_])" else ""
                    "$startBoundary$quoted$endBoundary"
                } else {
                    quoted
                }
            }
            val compiled = Pattern.compile(
                alternation,
                Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE,
            )
            return KeywordAlertMatcher(
                config = config,
                effectiveKeywords = terms,
                pattern = compiled,
            )
        }

        private fun isWordChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_'
    }
}
