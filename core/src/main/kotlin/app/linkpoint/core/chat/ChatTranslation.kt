package app.linkpoint.core.chat

import java.util.Locale

/**
 * Metadata for an on-device translation language supported by ML Kit Translate (59 languages).
 */
data class ChatTranslationLanguage(
    val code: String,
    val displayName: String,
) {
    /**
     * Resolves the language name in [locale] using [Locale.forLanguageTag], falling back to
     * [displayName] if the runtime locale data lacks a localized entry for [code].
     */
    fun localizedDisplayName(locale: Locale = Locale.getDefault()): String {
        val resolved = Locale.forLanguageTag(code)
            .getDisplayLanguage(locale)
            .trim()
        if (resolved.isEmpty() || resolved.equals(code, ignoreCase = true)) {
            return displayName
        }
        return resolved.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(locale) else ch.toString()
        }
    }
}

/**
 * Reason a chat message was intentionally skipped rather than translated.
 */
enum class TranslationSkipReason {
    BLANK,
    EXCLUDED_CONTENT,
    SAME_LANGUAGE,
    UNDETERMINED_LANGUAGE,
    UNSUPPORTED_LANGUAGE,
}

/**
 * Outcome of an on-device translation request.
 */
sealed class TranslationResult {
    data class Translated(
        val translatedText: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val fromCache: Boolean = false,
    ) : TranslationResult()

    data class Skipped(
        val reason: TranslationSkipReason,
    ) : TranslationResult()

    data class ModelDownloadRequired(
        val sourceLanguage: String,
        val targetLanguage: String,
        val estimatedSizeMb: Int = DEFAULT_MODEL_SIZE_MB,
    ) : TranslationResult()

    data class Error(
        val message: String,
    ) : TranslationResult()

    companion object {
        const val DEFAULT_MODEL_SIZE_MB = 30
    }
}

/**
 * Download lifecycle state for an offline translation language pack.
 */
sealed class LanguagePackDownloadState {
    data object Idle : LanguagePackDownloadState()

    data class Downloading(
        val languageCode: String,
    ) : LanguagePackDownloadState()

    data class Downloaded(
        val languageCode: String,
    ) : LanguagePackDownloadState()

    data class Failed(
        val languageCode: String,
        val message: String,
    ) : LanguagePackDownloadState()
}

/**
 * Pure-Kotlin contract for on-device language identification, chat translation, and offline
 * language pack management. Implemented in `:app` using Google ML Kit so `:core` stays
 * free of Android dependencies.
 */
interface ChatTranslationEngine {
    /** Identifies the BCP-47 language code for [text], or `null` when undetermined or unsupported. */
    suspend fun identifyLanguage(text: String): String?

    /**
     * Translates [text] into [targetLanguage] (BCP-47 two-letter code).
     *
     * When [allowDownload] is `false` and a required offline model is not yet installed, returns
     * [TranslationResult.ModelDownloadRequired] instead of initiating a network download.
     */
    suspend fun translate(
        text: String,
        targetLanguage: String,
        sourceLanguageHint: String? = null,
        allowDownload: Boolean = false,
        requireWifi: Boolean = true,
    ): TranslationResult

    /** Returns `true` if the offline translation pack for [languageCode] is downloaded on device. */
    suspend fun isModelDownloaded(languageCode: String): Boolean

    /** Returns the set of BCP-47 language codes currently downloaded on device. */
    suspend fun listDownloadedModels(): Set<String>

    /** Downloads the offline translation pack for [languageCode], respecting [requireWifi]. */
    suspend fun downloadModel(
        languageCode: String,
        requireWifi: Boolean = true,
    ): Result<Unit>

    /** Deletes the offline translation pack for [languageCode] to reclaim storage. */
    suspend fun deleteModel(languageCode: String): Result<Unit>

    /** Clears any in-memory translation cache without deleting downloaded offline language packs. */
    fun clearCache() {}

    /**
     * Releases in-memory caches and idle native translator resources in response to memory
     * pressure without deleting downloaded offline language packs.
     */
    fun trimMemory(aggressive: Boolean = false) {}

    /**
     * Closes cached native translator instances (e.g., on session reset or disconnect) while
     * keeping downloaded offline language packs intact for lazy recreation.
     */
    fun releaseTranslators() {}

    /** Releases any native or client resources held by the engine. */
    fun close()
}

/**
 * Pure-JVM no-op implementation used as a fallback and test baseline.
 */
object NoOpChatTranslationEngine : ChatTranslationEngine {
    override suspend fun identifyLanguage(text: String): String? = null

    override suspend fun translate(
        text: String,
        targetLanguage: String,
        sourceLanguageHint: String?,
        allowDownload: Boolean,
        requireWifi: Boolean,
    ): TranslationResult = TranslationResult.Error("On-device translation is unavailable")

    override suspend fun isModelDownloaded(languageCode: String): Boolean = false

    override suspend fun listDownloadedModels(): Set<String> = emptySet()

    override suspend fun downloadModel(
        languageCode: String,
        requireWifi: Boolean,
    ): Result<Unit> = Result.failure(UnsupportedOperationException("On-device translation is unavailable"))

    override suspend fun deleteModel(languageCode: String): Result<Unit> = Result.success(Unit)

    override fun close() = Unit
}

/**
 * Canonical catalog of the 59 languages supported by Google ML Kit On-Device Translation.
 */
object SupportedTranslationLanguages {
    val all: List<ChatTranslationLanguage> = listOf(
        ChatTranslationLanguage("af", "Afrikaans"),
        ChatTranslationLanguage("ar", "Arabic"),
        ChatTranslationLanguage("be", "Belarusian"),
        ChatTranslationLanguage("bg", "Bulgarian"),
        ChatTranslationLanguage("bn", "Bengali"),
        ChatTranslationLanguage("ca", "Catalan"),
        ChatTranslationLanguage("cs", "Czech"),
        ChatTranslationLanguage("cy", "Welsh"),
        ChatTranslationLanguage("da", "Danish"),
        ChatTranslationLanguage("de", "German"),
        ChatTranslationLanguage("el", "Greek"),
        ChatTranslationLanguage("en", "English"),
        ChatTranslationLanguage("eo", "Esperanto"),
        ChatTranslationLanguage("es", "Spanish"),
        ChatTranslationLanguage("et", "Estonian"),
        ChatTranslationLanguage("fa", "Persian"),
        ChatTranslationLanguage("fi", "Finnish"),
        ChatTranslationLanguage("fr", "French"),
        ChatTranslationLanguage("ga", "Irish"),
        ChatTranslationLanguage("gl", "Galician"),
        ChatTranslationLanguage("gu", "Gujarati"),
        ChatTranslationLanguage("he", "Hebrew"),
        ChatTranslationLanguage("hi", "Hindi"),
        ChatTranslationLanguage("hr", "Croatian"),
        ChatTranslationLanguage("ht", "Haitian Creole"),
        ChatTranslationLanguage("hu", "Hungarian"),
        ChatTranslationLanguage("id", "Indonesian"),
        ChatTranslationLanguage("is", "Icelandic"),
        ChatTranslationLanguage("it", "Italian"),
        ChatTranslationLanguage("ja", "Japanese"),
        ChatTranslationLanguage("ka", "Georgian"),
        ChatTranslationLanguage("kn", "Kannada"),
        ChatTranslationLanguage("ko", "Korean"),
        ChatTranslationLanguage("lt", "Lithuanian"),
        ChatTranslationLanguage("lv", "Latvian"),
        ChatTranslationLanguage("mk", "Macedonian"),
        ChatTranslationLanguage("mr", "Marathi"),
        ChatTranslationLanguage("ms", "Malay"),
        ChatTranslationLanguage("mt", "Maltese"),
        ChatTranslationLanguage("nl", "Dutch"),
        ChatTranslationLanguage("no", "Norwegian"),
        ChatTranslationLanguage("pl", "Polish"),
        ChatTranslationLanguage("pt", "Portuguese"),
        ChatTranslationLanguage("ro", "Romanian"),
        ChatTranslationLanguage("ru", "Russian"),
        ChatTranslationLanguage("sk", "Slovak"),
        ChatTranslationLanguage("sl", "Slovenian"),
        ChatTranslationLanguage("sq", "Albanian"),
        ChatTranslationLanguage("sv", "Swedish"),
        ChatTranslationLanguage("sw", "Swahili"),
        ChatTranslationLanguage("ta", "Tamil"),
        ChatTranslationLanguage("te", "Telugu"),
        ChatTranslationLanguage("th", "Thai"),
        ChatTranslationLanguage("tl", "Tagalog"),
        ChatTranslationLanguage("tr", "Turkish"),
        ChatTranslationLanguage("uk", "Ukrainian"),
        ChatTranslationLanguage("ur", "Urdu"),
        ChatTranslationLanguage("vi", "Vietnamese"),
        ChatTranslationLanguage("zh", "Chinese"),
    )

    private val byCode: Map<String, ChatTranslationLanguage> = all.associateBy { it.code }

    /** Quick-access languages surfaced at the top of language pickers. */
    val quickPickCodes: List<String> = listOf("en", "es", "de", "fr", "pt", "ja", "ko", "zh", "ru", "it", "ar")

    /** Normalizes a BCP-47 tag (e.g., `"es-MX"`, `"zh-Hans"`, `"iw"`) to a supported 2-letter code, or `null`. */
    fun normalizeCode(rawTag: String?): String? {
        if (rawTag.isNullOrBlank()) return null
        val primary = rawTag.trim().lowercase().substringBefore('-').substringBefore('_')
        val mapped = when (primary) {
            "iw" -> "he"
            "in" -> "id"
            "nb", "nn" -> "no"
            "fil" -> "tl"
            else -> primary
        }
        return if (mapped in byCode) mapped else null
    }

    fun isSupported(code: String?): Boolean = normalizeCode(code) != null

    fun displayNameFor(code: String?, locale: Locale = Locale.getDefault()): String {
        val normalized = normalizeCode(code) ?: return code?.uppercase(Locale.ROOT)?.ifBlank { "—" } ?: "—"
        return byCode[normalized]?.localizedDisplayName(locale) ?: normalized.uppercase(Locale.ROOT)
    }
}

/**
 * Protected token extracted from a chat message prior to translation so SLURLs and web URLs
 * survive on-device translation verbatim.
 */
data class ProtectedTranslationToken(
    val placeholder: String,
    val original: String,
)

data class ProtectedTranslationText(
    val sanitizedText: String,
    val tokens: List<ProtectedTranslationToken>,
)

/**
 * Pure-Kotlin guardrails enforcing what must never be translated and preserving SLURLs/URLs.
 */
object TranslationExclusionPolicy {
    private val PROTECTED_URI_REGEX = Regex(
        """(?:secondlife://|sl://|hop://|https?://)[^\s<>"'\]]+""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Returns `true` if [text] must not be translated:
     * - blank or whitespace-only
     * - system notices
     * - RLVa-restricted chat
     * - active gesture triggers
     * - slash commands (`/tp`, `/home`, `/channel`, `/123 ...`, etc.)
     * - messages containing only SLURLs/URLs or punctuation with no translatable letters
     */
    fun shouldExclude(
        text: String,
        isSystemMessage: Boolean = false,
        isRlvaRestricted: Boolean = false,
        matchesGestureTrigger: Boolean = false,
    ): Boolean {
        if (isSystemMessage || isRlvaRestricted || matchesGestureTrigger) return true
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.startsWith("/")) return true
        val withoutUrls = PROTECTED_URI_REGEX.replace(trimmed, " ").trim()
        if (withoutUrls.isEmpty()) return true
        if (withoutUrls.none { it.isLetter() }) return true
        return false
    }

    /**
     * Replaces all `secondlife://`, `sl://`, `hop://`, and `http(s)://` URIs with stable tokens
     * prior to translation so ML Kit never corrupts SLURLs or links.
     */
    fun protectUris(text: String): ProtectedTranslationText {
        val tokens = mutableListOf<ProtectedTranslationToken>()
        val sanitized = PROTECTED_URI_REGEX.replace(text) { match ->
            val placeholder = "LPURLTOKEN${tokens.size}END"
            tokens += ProtectedTranslationToken(placeholder = placeholder, original = match.value)
            placeholder
        }
        return ProtectedTranslationText(sanitizedText = sanitized, tokens = tokens)
    }

    /**
     * Restores all protected URI placeholders in [translatedText] back to their original verbatim
     * SLURLs/URLs (case-insensitive to survive ML Kit casing changes).
     */
    fun restoreUris(
        translatedText: String,
        tokens: List<ProtectedTranslationToken>,
    ): String {
        if (tokens.isEmpty()) return translatedText
        var result = translatedText
        for (token in tokens) {
            val regex = Regex(Regex.escape(token.placeholder), RegexOption.IGNORE_CASE)
            result = if (regex.containsMatchIn(result)) {
                regex.replace(result, Regex.escapeReplacement(token.original))
            } else {
                "$result ${token.original}".trim()
            }
        }
        return result
    }
}

/**
 * Thread-safe bounded LRU cache for on-device chat translations so scrolling transcripts
 * and repeated phrases never re-invoke ML Kit unnecessarily.
 */
class BoundedTranslationCache(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    data class Key(
        val text: String,
        val targetLanguage: String,
        val sourceLanguageHint: String?,
    )

    private val lock = Any()
    private val map = object : LinkedHashMap<Key, TranslationResult.Translated>(
        minOf(maxEntries, 64),
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, TranslationResult.Translated>?): Boolean = size > maxEntries
    }

    fun get(
        text: String,
        targetLanguage: String,
        sourceLanguageHint: String? = null,
    ): TranslationResult.Translated? = synchronized(lock) {
        map[Key(text, targetLanguage, sourceLanguageHint)]?.copy(fromCache = true)
    }

    fun put(
        text: String,
        targetLanguage: String,
        sourceLanguageHint: String? = null,
        result: TranslationResult.Translated,
    ) {
        synchronized(lock) {
            val _ = map.put(Key(text, targetLanguage, sourceLanguageHint), result)
        }
    }

    fun size(): Int = synchronized(lock) { map.size }

    fun clear() {
        synchronized(lock) { map.clear() }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 256
    }
}
