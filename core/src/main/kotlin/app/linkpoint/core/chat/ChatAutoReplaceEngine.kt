package app.linkpoint.core.chat

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap

/**
 * A named priority-ordered list of auto-replace keyword-to-replacement mappings.
 *
 * Compatible with Firestorm / Official Second Life Viewer `autoreplace.xml` lists.
 */
data class AutoReplaceList(
    val name: String,
    val entries: Map<String, String> = emptyMap(),
)

/** A resolved keyword replacement match from the highest-priority matching [AutoReplaceList]. */
data class AutoReplaceMatch(
    val keyword: String,
    val replacement: String,
    val listName: String,
)

/**
 * Result of a live word-boundary replacement in a chat input field, including the original text
 * and cursor position needed for one-tap Undo.
 */
data class AutoReplaceEdit(
    val text: String,
    val cursorPosition: Int,
    val replacementStart: Int,
    val replacementEnd: Int,
    val originalKeyword: String,
    val replacementText: String,
    val listName: String,
    val originalText: String,
    val originalCursorPosition: Int,
)

/**
 * Tracks a single undone token so neither subsequent typing nor send-time expansion re-expands
 * the exact token the resident explicitly reverted.
 */
data class AutoReplaceSuppression(
    val startIndex: Int,
    val keyword: String,
) {
    fun matches(text: String, tokenStart: Int, token: String): Boolean = tokenStart == startIndex &&
        token == keyword &&
        startIndex >= 0 &&
        startIndex + keyword.length <= text.length &&
        text.regionMatches(startIndex, keyword, 0, keyword.length)
}

/** Bundled default auto-replace lists modeled on Firestorm's `app_settings/autoreplace.xml`. */
object DefaultAutoReplaceLists {
    const val ABBREVIATIONS_LIST_NAME = "Abbreviations"
    const val SPELLING_CORRECTIONS_LIST_NAME = "Spelling Corrections"

    fun defaults(): List<AutoReplaceList> = listOf(
        AutoReplaceList(
            name = ABBREVIATIONS_LIST_NAME,
            entries = linkedMapOf(
                "brb" to "be right back",
                "afk" to "away from keyboard",
                "wb" to "welcome back",
                "ty" to "thank you",
                "yw" to "you're welcome",
                "np" to "no problem",
                "imho" to "in my humble opinion",
                "imo" to "in my opinion",
                "btw" to "by the way",
                "fyi" to "for your information",
                "idk" to "I don't know",
                "omw" to "on my way",
                "gtg" to "got to go",
                "ttyl" to "talk to you later",
                "irl" to "in real life",
                "sl" to "Second Life",
                "tp" to "teleport",
                "lm" to "landmark",
            ),
        ),
        AutoReplaceList(
            name = SPELLING_CORRECTIONS_LIST_NAME,
            entries = linkedMapOf(
                "teh" to "the",
                "hte" to "the",
                "adn" to "and",
                "taht" to "that",
                "waht" to "what",
                "wiht" to "with",
                "becuase" to "because",
                "recieve" to "receive",
                "seperate" to "separate",
                "definately" to "definitely",
                "occured" to "occurred",
                "untill" to "until",
            ),
        ),
    )
}

/**
 * Firestorm-compatible chat auto-replace engine (`LLAutoReplace` / `LLAutoReplaceSettings`).
 *
 * Supports:
 * - Priority-ordered list resolution (index 0 has highest priority).
 * - Live word-boundary expansion triggered by whitespace or trailing punctuation.
 * - Firestorm punctuation-aware keyword matching (`FIRE-36304`), allowing keywords that themselves
 *   contain punctuation (e.g. `:)`, `<3`, `w/`, `etc.`, `don't`) as well as words wrapped in
 *   opening/closing punctuation (e.g. `(brb)`, `"ty"`, `brb!`).
 * - Slash-command prefix exclusion (`/me`, `/say`, `/shout`, `/whisper`, `/<channel>`) while
 *   continuing to expand regular message words typed after those prefixes.
 * - Viewer chat-bar command-line exclusion (via [isViewerCommandInput]) so commands like `tp`,
 *   `dd`, `gth`, `cao`, or `calc` are never altered.
 * - Send-time final-word expansion for the trailing token when the resident taps Send without a
 *   trailing space.
 */
object ChatAutoReplaceEngine {
    private val TRAILING_BOUNDARY_PUNCTUATION: Set<Char> = setOf(
        '.', ',', '!', '?', ';', ':', ')', ']', '}', '"', '\'', '»', '”', '’',
    )

    private val LEADING_WRAPPER_PUNCTUATION: Set<Char> = setOf(
        '(',
        '[',
        '{',
        '"',
        '\'',
        '«',
        '“',
        '‘',
    )

    private val CHAT_PREFIX_SLASH_COMMANDS: Set<String> = setOf(
        "say",
        "shout",
        "whisper",
        "me",
    )

    /**
     * Resolves [word] across [lists] in priority order (index 0 first).
     * Exact case-sensitive match mirrors Firestorm's `LLAutoReplaceSettings::replaceWord`.
     */
    fun replaceWord(
        word: String,
        lists: List<AutoReplaceList>,
    ): AutoReplaceMatch? {
        if (word.isEmpty() || lists.isEmpty()) return null
        for (list in lists) {
            val replacement = list.entries[word]
            if (replacement != null) {
                return AutoReplaceMatch(
                    keyword = word,
                    replacement = replacement,
                    listName = list.name,
                )
            }
        }
        return null
    }

    /** Returns `true` when [ch] is a whitespace or punctuation boundary that can trigger expansion. */
    fun isBoundaryChar(ch: Char): Boolean = ch.isWhitespace() || ch in TRAILING_BOUNDARY_PUNCTUATION

    /**
     * Attempts a live word-boundary replacement right before [cursorPosition] in [currentText].
     *
     * Returns `null` when:
     * - [lists] is empty,
     * - [currentText] did not grow compared to [previousText] (e.g., backspace/deletion),
     * - the character immediately before [cursorPosition] is not a word boundary,
     * - the candidate token is inside an excluded slash command or viewer command-line input,
     * - the candidate token matches [suppressed], or
     * - no list contains a matching keyword.
     */
    fun tryLiveReplace(
        previousText: String,
        currentText: String,
        cursorPosition: Int,
        lists: List<AutoReplaceList>,
        isLocalChat: Boolean = false,
        commandLineEnabled: Boolean = true,
        isViewerCommandInput: (String) -> Boolean = { false },
        suppressed: AutoReplaceSuppression? = null,
    ): AutoReplaceEdit? {
        if (lists.isEmpty()) return null
        if (currentText.length <= previousText.length) return null
        val safeCursor = cursorPosition.coerceIn(0, currentText.length)
        if (safeCursor <= 0) return null

        val triggerChar = currentText[safeCursor - 1]
        if (!isBoundaryChar(triggerChar)) return null

        if (shouldSkipWholeInput(currentText, isLocalChat, commandLineEnabled, isViewerCommandInput)) {
            return null
        }

        val tokenEndExclusive = if (triggerChar.isWhitespace()) safeCursor - 1 else safeCursor
        val tokenStart = findWhitespaceTokenStart(currentText, tokenEndExclusive)
        if (tokenStart >= tokenEndExclusive) return null

        if (isExcludedSlashCommandToken(currentText, tokenStart, tokenEndExclusive)) {
            return null
        }

        val resolved = resolveCandidateToken(
            text = currentText,
            tokenStart = tokenStart,
            tokenEndExclusive = tokenEndExclusive,
            triggeredByPunctuation = !triggerChar.isWhitespace(),
            lists = lists,
            suppressed = suppressed,
        ) ?: return null

        val replacedText = buildString(currentText.length - (resolved.end - resolved.start) + resolved.match.replacement.length) {
            append(currentText, 0, resolved.start)
            append(resolved.match.replacement)
            append(currentText, resolved.end, currentText.length)
        }
        val lengthDelta = resolved.match.replacement.length - (resolved.end - resolved.start)
        val newCursor = (safeCursor + lengthDelta).coerceIn(0, replacedText.length)

        return AutoReplaceEdit(
            text = replacedText,
            cursorPosition = newCursor,
            replacementStart = resolved.start,
            replacementEnd = resolved.start + resolved.match.replacement.length,
            originalKeyword = resolved.match.keyword,
            replacementText = resolved.match.replacement,
            listName = resolved.match.listName,
            originalText = currentText,
            originalCursorPosition = safeCursor,
        )
    }

    /**
     * Expands the final token in [text] at send time (when the resident taps Send without typing
     * a trailing space or punctuation).
     */
    fun expandFinalWordOnSend(
        text: String,
        lists: List<AutoReplaceList>,
        isLocalChat: Boolean = false,
        commandLineEnabled: Boolean = true,
        isViewerCommandInput: (String) -> Boolean = { false },
        suppressed: AutoReplaceSuppression? = null,
    ): String {
        if (text.isBlank() || lists.isEmpty()) return text
        if (shouldSkipWholeInput(text, isLocalChat, commandLineEnabled, isViewerCommandInput)) {
            return text
        }

        var tokenEndExclusive = text.length
        while (tokenEndExclusive > 0 && text[tokenEndExclusive - 1].isWhitespace()) {
            tokenEndExclusive--
        }
        if (tokenEndExclusive <= 0) return text

        val tokenStart = findWhitespaceTokenStart(text, tokenEndExclusive)
        if (tokenStart >= tokenEndExclusive) return text
        if (isExcludedSlashCommandToken(text, tokenStart, tokenEndExclusive)) {
            return text
        }

        val lastChar = text[tokenEndExclusive - 1]
        val resolved = resolveCandidateToken(
            text = text,
            tokenStart = tokenStart,
            tokenEndExclusive = tokenEndExclusive,
            triggeredByPunctuation = lastChar in TRAILING_BOUNDARY_PUNCTUATION,
            lists = lists,
            suppressed = suppressed,
        ) ?: return text

        return buildString(text.length - (resolved.end - resolved.start) + resolved.match.replacement.length) {
            append(text, 0, resolved.start)
            append(resolved.match.replacement)
            append(text, resolved.end, text.length)
        }
    }

    private data class ResolvedCandidate(
        val start: Int,
        val end: Int,
        val match: AutoReplaceMatch,
    )

    /**
     * Resolves a whitespace-delimited span `[tokenStart, tokenEndExclusive)` with Firestorm
     * `FIRE-36304` punctuation rules:
     * 1. Exact full token (allows punctuation-containing keywords such as `:)`, `<3`, `etc.`, `w/`).
     * 2. If triggered by trailing punctuation, strip trailing boundary punctuation and try again.
     * 3. Strip leading wrapper punctuation (e.g. `(`, `"`, `[`) on either the full or trimmed span.
     */
    private fun resolveCandidateToken(
        text: String,
        tokenStart: Int,
        tokenEndExclusive: Int,
        triggeredByPunctuation: Boolean,
        lists: List<AutoReplaceList>,
        suppressed: AutoReplaceSuppression?,
    ): ResolvedCandidate? {
        fun trySpan(start: Int, end: Int): ResolvedCandidate? {
            if (start >= end) return null
            val candidate = text.substring(start, end)
            if (suppressed != null && suppressed.matches(text, start, candidate)) {
                return null
            }
            val match = replaceWord(candidate, lists) ?: return null
            return ResolvedCandidate(start = start, end = end, match = match)
        }

        // 1. Exact full token (supports keywords containing punctuation per FIRE-36304).
        trySpan(tokenStart, tokenEndExclusive)?.let { return it }

        // 2. Strip leading wrapper punctuation on the full token (e.g. `(":) ` or `("etc. `).
        val strippedLeadingStart = stripLeadingWrappers(text, tokenStart, tokenEndExclusive)
        if (strippedLeadingStart > tokenStart) {
            trySpan(strippedLeadingStart, tokenEndExclusive)?.let { return it }
        }

        // 3. When trailing punctuation is present, strip trailing boundary punctuation and retry.
        if (triggeredByPunctuation) {
            var trimmedEnd = tokenEndExclusive
            while (trimmedEnd > tokenStart && text[trimmedEnd - 1] in TRAILING_BOUNDARY_PUNCTUATION) {
                trimmedEnd--
            }
            if (trimmedEnd < tokenEndExclusive && trimmedEnd > tokenStart) {
                trySpan(tokenStart, trimmedEnd)?.let { return it }
                val innerStart = stripLeadingWrappers(text, tokenStart, trimmedEnd)
                if (innerStart > tokenStart) {
                    trySpan(innerStart, trimmedEnd)?.let { return it }
                }
            }
        }

        return null
    }

    private fun stripLeadingWrappers(text: String, start: Int, end: Int): Int {
        var idx = start
        while (idx < end && text[idx] in LEADING_WRAPPER_PUNCTUATION) {
            idx++
        }
        return idx
    }

    private fun findWhitespaceTokenStart(text: String, endExclusive: Int): Int {
        var idx = endExclusive
        while (idx > 0 && !text[idx - 1].isWhitespace()) {
            idx--
        }
        return idx
    }

    /**
     * Returns `true` when the entire input is a non-chat viewer command (such as `/tp ...`,
     * `/gth ...`, or bare `tp ...`, `dd 128`, `calc 2+2`, `cao on`, `clrchat`).
     *
     * Chat prefixes parsed by [LocalChatCommandParser] (`/<int>`, `/say`, `/shout`, `/whisper`)
     * and `/me` emotes return `false` here so regular words typed after the prefix still expand
     * while [isExcludedSlashCommandToken] protects the prefix token itself.
     */
    private fun shouldSkipWholeInput(
        text: String,
        isLocalChat: Boolean,
        commandLineEnabled: Boolean,
        isViewerCommandInput: (String) -> Boolean,
    ): Boolean {
        val trimmed = text.trimStart()
        if (trimmed.isEmpty()) return false

        if (trimmed.startsWith("/")) {
            val spaceIdx = trimmed.indexOfFirst { it.isWhitespace() }
            if (spaceIdx < 0) {
                // Still typing the leading slash command token itself.
                return true
            }
            val cmdToken = trimmed.substring(1, spaceIdx)
            if (cmdToken.isEmpty()) return false
            if (isChatMessageSlashPrefix(cmdToken)) {
                return false
            }
            // For local chat, any other slash command (e.g. /tp, /gth, /dd) is a viewer command.
            return isLocalChat
        }

        if (isLocalChat && commandLineEnabled && isViewerCommandInput(text)) {
            return true
        }
        return false
    }

    private fun isChatMessageSlashPrefix(cmdToken: String): Boolean {
        if (cmdToken.toIntOrNull() != null) return true
        return cmdToken.lowercase() in CHAT_PREFIX_SLASH_COMMANDS
    }

    /**
     * Returns `true` when `[tokenStart, tokenEndExclusive)` is the leading `/...` command token
     * at the start of [text].
     */
    private fun isExcludedSlashCommandToken(
        text: String,
        tokenStart: Int,
        tokenEndExclusive: Int,
    ): Boolean {
        var firstNonSpace = 0
        while (firstNonSpace < text.length && text[firstNonSpace].isWhitespace()) {
            firstNonSpace++
        }
        if (firstNonSpace >= text.length || text[firstNonSpace] != '/') return false
        var firstTokenEnd = firstNonSpace
        while (firstTokenEnd < text.length && !text[firstTokenEnd].isWhitespace()) {
            firstTokenEnd++
        }
        return tokenStart <= firstTokenEnd && tokenEndExclusive <= firstTokenEnd
    }
}

/** Failure reasons when importing a Firestorm `autoreplace.xml` LLSD file. */
enum class AutoReplaceImportError {
    EMPTY_INPUT,
    MALFORMED_XML,
    INVALID_SCHEMA,
    NO_VALID_LISTS,
}

/**
 * Pure-JVM structured failure reason for [AutoReplaceImportResult.Failure], mapped exhaustively
 * to localized Android string resources in `:app` without interpolating raw parser prose.
 */
sealed interface AutoReplaceImportFailureReason {
    data object EmptyInput : AutoReplaceImportFailureReason
    data object MalformedXml : AutoReplaceImportFailureReason
    data object RootElementNotMap : AutoReplaceImportFailureReason
    data object MissingExpectedKeys : AutoReplaceImportFailureReason
    data object NoValidLists : AutoReplaceImportFailureReason
}

sealed class AutoReplaceImportResult {
    data class Success(val lists: List<AutoReplaceList>) : AutoReplaceImportResult()
    data class Failure(
        val error: AutoReplaceImportError,
        val reason: AutoReplaceImportFailureReason = when (error) {
            AutoReplaceImportError.EMPTY_INPUT -> AutoReplaceImportFailureReason.EmptyInput
            AutoReplaceImportError.MALFORMED_XML -> AutoReplaceImportFailureReason.MalformedXml
            AutoReplaceImportError.INVALID_SCHEMA -> AutoReplaceImportFailureReason.MissingExpectedKeys
            AutoReplaceImportError.NO_VALID_LISTS -> AutoReplaceImportFailureReason.NoValidLists
        },
        /** Raw English diagnostic text preserved for telemetry logs and bug reports. */
        val debugMessage: String = "",
    ) : AutoReplaceImportResult()
}

/**
 * LLSD XML import/export codec compatible with Firestorm and Official Second Life Viewer
 * `autoreplace.xml` files.
 *
 * Full document schema (`Order` + `Lists`):
 * ```xml
 * <llsd><map>
 *   <key>Order</key><array><string>Abbreviations</string>...</array>
 *   <key>Lists</key><map>
 *     <key>Abbreviations</key><map><key>brb</key><string>be right back</string></map>
 *   </map>
 * </map></llsd>
 * ```
 *
 * Also accepts Firestorm single-list export schema (`Name` + `List`) on import.
 */
object AutoReplaceLlsdCodec {
    const val KEY_ORDER = "Order"
    const val KEY_LISTS = "Lists"
    const val KEY_SINGLE_NAME = "Name"
    const val KEY_SINGLE_LIST = "List"
    const val MAX_IMPORT_BYTES = 2 * 1024 * 1024 // 2 MiB safety cap

    fun exportToXml(lists: List<AutoReplaceList>): String {
        val order = ArrayList<String>(lists.size)
        val listsMap = LinkedHashMap<String, Map<String, String>>(lists.size)
        for (list in lists) {
            val cleanName = list.name.trim()
            if (cleanName.isEmpty()) continue
            if (listsMap.containsKey(cleanName)) continue
            order.add(cleanName)
            val entriesCopy = LinkedHashMap<String, String>(list.entries.size)
            for ((keyword, replacement) in list.entries) {
                if (keyword.isNotEmpty()) {
                    entriesCopy[keyword] = replacement
                }
            }
            listsMap[cleanName] = entriesCopy
        }
        val root = linkedMapOf<String, Any?>(
            KEY_ORDER to order,
            KEY_LISTS to listsMap,
        )
        return Llsd.toXml(root)
    }

    fun importFromXml(xml: String): AutoReplaceImportResult {
        if (xml.isBlank()) {
            return AutoReplaceImportResult.Failure(
                error = AutoReplaceImportError.EMPTY_INPUT,
                reason = AutoReplaceImportFailureReason.EmptyInput,
                debugMessage = "Selected auto-replace XML input is empty.",
            )
        }
        val parsed = try {
            Llsd.parseXml(xml)
        } catch (e: Exception) {
            return AutoReplaceImportResult.Failure(
                error = AutoReplaceImportError.MALFORMED_XML,
                reason = AutoReplaceImportFailureReason.MalformedXml,
                debugMessage = e.message?.takeIf { it.isNotBlank() } ?: "Malformed LLSD XML",
            )
        }
        val rootMap = parsed.asLlsdMap()
            ?: return AutoReplaceImportResult.Failure(
                error = AutoReplaceImportError.INVALID_SCHEMA,
                reason = AutoReplaceImportFailureReason.RootElementNotMap,
                debugMessage = "Root LLSD element must be a <map>",
            )

        // Format 1: Firestorm full autoreplace.xml (`Lists` map + optional `Order` array)
        val rawLists = rootMap[KEY_LISTS]?.asLlsdMap()
        if (rawLists != null) {
            val parsedListsByName = LinkedHashMap<String, AutoReplaceList>()
            for ((rawName, rawEntries) in rawLists) {
                val listName = rawName.trim()
                if (listName.isEmpty()) continue
                val entriesMap = rawEntries.asLlsdMap() ?: continue
                parsedListsByName[listName] = AutoReplaceList(
                    name = listName,
                    entries = extractStringEntries(entriesMap),
                )
            }
            val ordered = ArrayList<AutoReplaceList>(parsedListsByName.size)
            val seen = HashSet<String>(parsedListsByName.size)
            val rawOrder = rootMap[KEY_ORDER]?.asLlsdList().orEmpty()
            for (item in rawOrder) {
                val name = (item as? String)?.trim().orEmpty()
                val match = parsedListsByName[name]
                if (match != null && seen.add(name)) {
                    ordered.add(match)
                }
            }
            for ((name, list) in parsedListsByName) {
                if (seen.add(name)) {
                    ordered.add(list)
                }
            }
            if (ordered.isEmpty() && rawLists.isNotEmpty()) {
                return AutoReplaceImportResult.Failure(
                    error = AutoReplaceImportError.NO_VALID_LISTS,
                    reason = AutoReplaceImportFailureReason.NoValidLists,
                    debugMessage = "No valid replacement lists were found in the XML document.",
                )
            }
            return AutoReplaceImportResult.Success(ordered)
        }

        // Format 2: Firestorm single-list export (`Name` string + `List` map)
        val singleName = (rootMap[KEY_SINGLE_NAME] as? String)?.trim()
        val singleMap = rootMap[KEY_SINGLE_LIST]?.asLlsdMap()
        if (!singleName.isNullOrEmpty() && singleMap != null) {
            return AutoReplaceImportResult.Success(
                listOf(
                    AutoReplaceList(
                        name = singleName,
                        entries = extractStringEntries(singleMap),
                    ),
                ),
            )
        }

        return AutoReplaceImportResult.Failure(
            error = AutoReplaceImportError.INVALID_SCHEMA,
            reason = AutoReplaceImportFailureReason.MissingExpectedKeys,
            debugMessage = "Expected Firestorm autoreplace.xml with 'Lists' map or single-list 'Name'/'List' keys",
        )
    }

    private fun extractStringEntries(rawMap: Map<String, Any?>): Map<String, String> {
        val entries = LinkedHashMap<String, String>(rawMap.size)
        for ((k, v) in rawMap) {
            if (k.isNotEmpty() && v is String) {
                entries[k] = v
            }
        }
        return entries
    }
}
