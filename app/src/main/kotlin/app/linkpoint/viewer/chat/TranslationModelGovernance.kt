package app.linkpoint.viewer.chat

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.chat.SupportedTranslationLanguages
import app.linkpoint.core.chat.TranslationResult
import java.io.File

/**
 * Persistence abstraction for per-language ML Kit model last-used timestamps so LRU eviction order
 * survives app restarts while remaining deterministic in pure-JVM tests.
 */
interface TranslationModelLruStore {
    fun load(): Map<String, Long>

    fun save(timestamps: Map<String, Long>)
}

class InMemoryTranslationModelLruStore(
    initial: Map<String, Long> = emptyMap(),
) : TranslationModelLruStore {
    private val map = LinkedHashMap<String, Long>(initial)

    override fun load(): Map<String, Long> = LinkedHashMap(map)

    override fun save(timestamps: Map<String, Long>) {
        map.clear()
        map.putAll(timestamps)
    }
}

class SharedPreferencesTranslationModelLruStore(
    private val prefs: SharedPreferences,
) : TranslationModelLruStore {
    override fun load(): Map<String, Long> {
        val result = LinkedHashMap<String, Long>()
        for ((key, value) in prefs.all) {
            val normalized = SupportedTranslationLanguages.normalizeCode(key)
            if (normalized != null && value is Long && value > 0L) {
                result[normalized] = value
            }
        }
        return result
    }

    override fun save(timestamps: Map<String, Long>) {
        val existingKeys = prefs.all.keys
        prefs.edit {
            for (key in existingKeys) {
                if (key !in timestamps) {
                    val _ = remove(key)
                }
            }
            for ((key, ts) in timestamps) {
                val _ = putLong(key, ts)
            }
        }
    }

    companion object {
        const val PREFS_FILE_NAME: String = "linkpoint_mlkit_translation_lru"

        fun fromContext(context: Context): SharedPreferencesTranslationModelLruStore = SharedPreferencesTranslationModelLruStore(
            context.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE),
        )
    }
}

/**
 * Coordinates storage governance for ML Kit offline translation language packs:
 * - Tracks and persists per-language last-used timestamps.
 * - Enforces free-disk-space safety floors before automatic or manual downloads.
 * - Selects least-recently-used eviction candidates when exceeding tier [maxModelsProvider] or
 *   during low-disk sweeps, while strictly protecting the user's configured target language and
 *   the bundled English pivot (`"en"`).
 * - Maintains an asynchronously refreshed storage byte snapshot so `AssetCacheManager.initialOverview()`
 *   remains zero-I/O.
 */
class TranslationModelGovernance(
    private val targetLanguageProvider: () -> String = { ENGLISH_PIVOT_CODE },
    private val maxModelsProvider: () -> Int = { DeviceTierDefaults.STANDARD_MAX_TRANSLATION_MODELS },
    private val freeDiskBytesProvider: () -> Long = { Long.MAX_VALUE },
    private val minFreeDiskBytesProvider: () -> Long = { 0L },
    private val lruStore: TranslationModelLruStore = InMemoryTranslationModelLruStore(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val modelDirectoriesProvider: () -> List<File> = { emptyList() },
) {
    private val lock = Any()
    private val lastUsedMs = LinkedHashMap<String, Long>().apply {
        putAll(lruStore.load())
    }

    @Volatile
    private var cachedStorageBytesSnapshot: Long = 0L

    /** Returns the last asynchronously computed ML Kit language pack byte usage (zero-I/O). */
    fun cachedStorageBytes(): Long = cachedStorageBytesSnapshot

    /** Returns the normalized set of languages that must never be automatically evicted. */
    fun protectedLanguages(): Set<String> {
        val target = SupportedTranslationLanguages.normalizeCode(targetLanguageProvider()) ?: ENGLISH_PIVOT_CODE
        return setOf(ENGLISH_PIVOT_CODE, target)
    }

    /** Returns true when available free disk space meets or exceeds the configured safety floor. */
    fun hasSufficientFreeDisk(): Boolean {
        val minFree = minFreeDiskBytesProvider().coerceAtLeast(0L)
        if (minFree <= 0L) return true
        val freeDisk = freeDiskBytesProvider().coerceAtLeast(0L)
        return freeDisk >= minFree
    }

    /** Records recent usage for one or more language codes and persists LRU order. */
    fun recordUsage(vararg languageCodes: String) {
        val now = clockMs()
        synchronized(lock) {
            var changed = false
            for (raw in languageCodes) {
                val normalized = SupportedTranslationLanguages.normalizeCode(raw) ?: continue
                lastUsedMs[normalized] = now
                changed = true
            }
            if (changed) {
                lruStore.save(LinkedHashMap(lastUsedMs))
            }
        }
    }

    /** Removes a deleted language from persisted LRU timestamps. */
    fun removeUsage(languageCode: String) {
        val normalized = SupportedTranslationLanguages.normalizeCode(languageCode) ?: return
        synchronized(lock) {
            if (lastUsedMs.remove(normalized) != null) {
                lruStore.save(LinkedHashMap(lastUsedMs))
            }
        }
    }

    internal fun lastUsedSnapshot(): Map<String, Long> = synchronized(lock) {
        LinkedHashMap(lastUsedMs)
    }

    /**
     * Selects the oldest evictable language packs from [downloadedModels] to make room for
     * [incomingLanguages] without exceeding [maxModelsProvider]. Never returns `"en"`, the active
     * target language, or any language in [incomingLanguages].
     */
    fun selectEvictionCandidates(
        downloadedModels: Set<String>,
        incomingLanguages: Set<String>,
    ): List<String> {
        val cap = maxModelsProvider()
        if (cap <= 0) return emptyList()
        val normalizedDownloaded = downloadedModels.mapNotNull { SupportedTranslationLanguages.normalizeCode(it) }.toSet()
        val normalizedIncoming = incomingLanguages.mapNotNull { SupportedTranslationLanguages.normalizeCode(it) }.toSet()
        val projectedCount = (normalizedDownloaded + normalizedIncoming).size
        if (projectedCount <= cap) return emptyList()
        val toEvict = projectedCount - cap
        val protectedSet = protectedLanguages() + normalizedIncoming
        val timestamps = synchronized(lock) { LinkedHashMap(lastUsedMs) }
        return normalizedDownloaded
            .filter { it !in protectedSet }
            .sortedWith(compareBy<String>({ timestamps[it] ?: 0L }, { it }))
            .take(toEvict)
    }

    /**
     * Selects all evictable non-target, non-pivot downloaded language packs ordered oldest-first
     * for low-disk sweeps or cache clearing.
     */
    fun selectLowDiskEvictionCandidates(downloadedModels: Set<String>): List<String> {
        val normalizedDownloaded = downloadedModels.mapNotNull { SupportedTranslationLanguages.normalizeCode(it) }.toSet()
        val protectedSet = protectedLanguages()
        val timestamps = synchronized(lock) { LinkedHashMap(lastUsedMs) }
        return normalizedDownloaded
            .filter { it !in protectedSet }
            .sortedWith(compareBy<String>({ timestamps[it] ?: 0L }, { it }))
    }

    /**
     * Scans ML Kit model directories off the UI thread (falling back to an estimate based on
     * [downloadedModelCount] when directories are inaccessible) and updates [cachedStorageBytes].
     */
    fun refreshStorageSnapshot(downloadedModelCount: Int? = null): Long {
        val dirs = runCatching { modelDirectoriesProvider() }.getOrDefault(emptyList())
        var measured = 0L
        for (dir in dirs) {
            if (dir.exists()) {
                measured += computeDirectoryBytes(dir)
            }
        }
        val effective = when {
            measured > 0L -> measured

            downloadedModelCount != null && downloadedModelCount > 0 -> {
                downloadedModelCount.toLong() * ESTIMATED_BYTES_PER_PACK
            }

            else -> 0L
        }
        cachedStorageBytesSnapshot = effective
        return effective
    }

    internal fun setCachedStorageBytesForTest(bytes: Long) {
        cachedStorageBytesSnapshot = bytes.coerceAtLeast(0L)
    }

    companion object {
        const val ENGLISH_PIVOT_CODE: String = "en"
        val ESTIMATED_BYTES_PER_PACK: Long =
            TranslationResult.DEFAULT_MODEL_SIZE_MB.toLong() * AssetCacheManager.BYTES_PER_MIB

        fun defaultModelDirectories(context: Context): List<File> = listOf(
            File(context.noBackupFilesDir, "com.google.mlkit.translate.models"),
            File(context.filesDir, "com.google.mlkit.translate.models"),
        )

        private fun computeDirectoryBytes(root: File): Long {
            if (!root.exists()) return 0L
            if (root.isFile) return root.length().coerceAtLeast(0L)
            var total = 0L
            val stack = ArrayDeque<File>()
            stack.addLast(root)
            while (stack.isNotEmpty()) {
                val current = stack.removeLast()
                val children = current.listFiles() ?: continue
                for (child in children) {
                    if (child.isDirectory) {
                        stack.addLast(child)
                    } else {
                        total += child.length().coerceAtLeast(0L)
                    }
                }
            }
            return total
        }
    }
}
