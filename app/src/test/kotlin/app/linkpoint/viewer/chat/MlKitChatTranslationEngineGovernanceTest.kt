package app.linkpoint.viewer.chat

import android.app.Activity
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.chat.BoundedTranslationCache
import app.linkpoint.core.chat.TranslationResult
import com.google.android.gms.tasks.OnCanceledListener
import com.google.android.gms.tasks.OnFailureListener
import com.google.android.gms.tasks.OnSuccessListener
import com.google.android.gms.tasks.Task
import com.google.mlkit.nl.translate.Translator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.Executor

private class ImmediateSuccessTask<T>(
    private val value: T,
) : Task<T>() {
    override fun isComplete(): Boolean = true
    override fun isSuccessful(): Boolean = true
    override fun isCanceled(): Boolean = false
    override fun getResult(): T = value
    override fun <X : Throwable?> getResult(p0: Class<X>): T = value
    override fun getException(): Exception? = null

    override fun addOnSuccessListener(listener: OnSuccessListener<in T>): Task<T> {
        listener.onSuccess(value)
        return this
    }

    override fun addOnSuccessListener(executor: Executor, listener: OnSuccessListener<in T>): Task<T> {
        executor.execute { listener.onSuccess(value) }
        return this
    }

    override fun addOnSuccessListener(activity: Activity, listener: OnSuccessListener<in T>): Task<T> {
        listener.onSuccess(value)
        return this
    }

    override fun addOnFailureListener(listener: OnFailureListener): Task<T> = this
    override fun addOnFailureListener(executor: Executor, listener: OnFailureListener): Task<T> = this
    override fun addOnFailureListener(activity: Activity, listener: OnFailureListener): Task<T> = this
    override fun addOnCanceledListener(listener: OnCanceledListener): Task<T> = this
}

private class FakeTranslatorHandle(
    val pair: Pair<String, String>,
) {
    var closed: Boolean = false
        private set
    var closeCount: Int = 0
        private set

    val translator: Translator = Proxy.newProxyInstance(
        Translator::class.java.classLoader,
        arrayOf(Translator::class.java),
    ) { _, method, args ->
        when (method.name) {
            "translate" -> {
                val input = args?.firstOrNull() as? String ?: ""
                ImmediateSuccessTask("[${pair.first}->${pair.second}] $input")
            }

            "downloadModelIfNeeded" -> ImmediateSuccessTask<Void?>(null)

            "close" -> {
                closed = true
                closeCount++
                null
            }

            "toString" -> "FakeTranslator(${pair.first}->${pair.second})"

            "hashCode" -> System.identityHashCode(this)

            "equals" -> false

            else -> null
        }
    } as Translator
}

private class FakeRemoteModelBackend(
    initialModels: Set<String> = setOf("en"),
) : RemoteModelBackend {
    val downloaded = LinkedHashSet<String>(initialModels)
    val events = mutableListOf<String>()

    override suspend fun isModelDownloaded(mlKitCode: String): Boolean = mlKitCode in downloaded

    override suspend fun getDownloadedLanguageCodes(): Set<String> = downloaded.toSet()

    override suspend fun downloadModel(mlKitCode: String, requireWifi: Boolean) {
        events += "download:$mlKitCode"
        val _ = downloaded.add(mlKitCode)
    }

    override suspend fun deleteDownloadedModel(mlKitCode: String) {
        events += "delete:$mlKitCode"
        val _ = downloaded.remove(mlKitCode)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MlKitChatTranslationEngineGovernanceTest {

    @Test
    fun downloadModelEvictsLeastRecentlyUsedNonTargetPackBeforeDownloading() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryTranslationModelLruStore(
            mapOf(
                "en" to 100L,
                "es" to 200L,
                "fr" to 300L,
                "de" to 400L,
            ),
        )
        val governance = TranslationModelGovernance(
            targetLanguageProvider = { "es" },
            maxModelsProvider = { 4 },
            freeDiskBytesProvider = { 2L * AssetCacheManager.BYTES_PER_GIB },
            minFreeDiskBytesProvider = { 256L * AssetCacheManager.BYTES_PER_MIB },
            lruStore = store,
            clockMs = { 500L },
        )
        val backend = FakeRemoteModelBackend(initialModels = setOf("en", "es", "fr", "de"))
        val engine = MlKitChatTranslationEngine(
            ioDispatcher = dispatcher,
            governance = governance,
            remoteModelBackend = backend,
        )

        val result = engine.downloadModel("ja", requireWifi = true)

        assertTrue(result.isSuccess)
        // "en" (pivot) and "es" (target) are protected even though they are older; "fr" is oldest evictable.
        assertEquals(listOf("delete:fr", "download:ja"), backend.events)
        assertEquals(setOf("en", "es", "de", "ja"), backend.downloaded)
        assertEquals(500L, governance.lastUsedSnapshot()["ja"])
        assertFalse("fr" in governance.lastUsedSnapshot())
    }

    @Test
    fun downloadModelFailsWithoutCallingRemoteDownloadWhenFreeDiskBelowFloor() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val governance = TranslationModelGovernance(
            targetLanguageProvider = { "en" },
            maxModelsProvider = { 4 },
            freeDiskBytesProvider = { 100L * AssetCacheManager.BYTES_PER_MIB },
            minFreeDiskBytesProvider = { 512L * AssetCacheManager.BYTES_PER_MIB },
        )
        val backend = FakeRemoteModelBackend(initialModels = setOf("en"))
        val engine = MlKitChatTranslationEngine(
            ioDispatcher = dispatcher,
            governance = governance,
            remoteModelBackend = backend,
        )

        val result = engine.downloadModel("ja", requireWifi = true)

        assertTrue(result.isFailure)
        assertTrue(backend.events.isEmpty())
        assertFalse("ja" in backend.downloaded)
    }

    @Test
    fun clearCacheEmptiesInMemoryBoundedTranslationCache() {
        val cache = BoundedTranslationCache()
        cache.put(
            text = "Hola",
            targetLanguage = "en",
            sourceLanguageHint = "es",
            result = TranslationResult.Translated("Hello", "es", "en"),
        )
        assertEquals(1, cache.size())

        val engine = MlKitChatTranslationEngine(
            cache = cache,
            remoteModelBackend = FakeRemoteModelBackend(initialModels = setOf("en", "es")),
        )

        engine.clearCache()

        assertEquals(0, cache.size())
    }

    @Test
    fun translateEvictsAndClosesOldestTranslatorWhenExceedingMaxCachedTranslators() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeRemoteModelBackend(initialModels = setOf("en", "es", "fr", "de"))
        val created = mutableListOf<FakeTranslatorHandle>()
        val engine = MlKitChatTranslationEngine(
            cache = BoundedTranslationCache(maxEntries = 16),
            ioDispatcher = dispatcher,
            maxCachedTranslators = 2,
            remoteModelBackend = backend,
            translatorFactory = { src, dst ->
                FakeTranslatorHandle(src to dst).also { created += it }.translator
            },
        )

        val r1 = engine.translate(text = "Hola", targetLanguage = "en", sourceLanguageHint = "es")
        val r2 = engine.translate(text = "Bonjour", targetLanguage = "en", sourceLanguageHint = "fr")
        assertTrue(r1 is TranslationResult.Translated)
        assertTrue(r2 is TranslationResult.Translated)
        assertEquals(2, engine.cachedTranslatorCount())
        assertEquals(2, created.size)
        assertFalse(created[0].closed)
        assertFalse(created[1].closed)

        // Third language pair exceeds maxCachedTranslators=2 -> oldest (es->en) is evicted and closed.
        val r3 = engine.translate(text = "Hallo", targetLanguage = "en", sourceLanguageHint = "de")
        assertTrue(r3 is TranslationResult.Translated)
        assertEquals(2, engine.cachedTranslatorCount())
        assertEquals(3, created.size)
        assertTrue("Oldest translator (es->en) must be closed on LRU eviction", created[0].closed)
        assertFalse(created[1].closed)
        assertFalse(created[2].closed)
    }

    @Test
    fun trimMemoryNormalRetainsMostRecentTranslatorAndAggressiveClosesAllWithLazyRecreation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = BoundedTranslationCache(maxEntries = 16)
        val backend = FakeRemoteModelBackend(initialModels = setOf("en", "es", "fr"))
        val created = mutableListOf<FakeTranslatorHandle>()
        val engine = MlKitChatTranslationEngine(
            cache = cache,
            ioDispatcher = dispatcher,
            maxCachedTranslators = 4,
            remoteModelBackend = backend,
            translatorFactory = { src, dst ->
                FakeTranslatorHandle(src to dst).also { created += it }.translator
            },
        )

        val _ = engine.translate(text = "Hola", targetLanguage = "en", sourceLanguageHint = "es")
        val _ = engine.translate(text = "Bonjour", targetLanguage = "en", sourceLanguageHint = "fr")
        assertEquals(2, engine.cachedTranslatorCount())
        assertTrue(cache.size() > 0)

        // Normal trim clears cache and closes LRU translators down to at most 1 active pair.
        engine.trimMemory(aggressive = false)
        assertEquals(0, cache.size())
        assertEquals(1, engine.cachedTranslatorCount())
        assertTrue("LRU translator (es->en) must close on normal trim", created[0].closed)
        assertFalse("MRU translator (fr->en) must remain open on normal trim", created[1].closed)
        assertEquals(setOf("en", "es", "fr"), backend.downloaded)

        // Aggressive trim clears cache and closes all remaining cached translators without deleting packs.
        val _ = engine.translate(text = "Hola otra vez", targetLanguage = "en", sourceLanguageHint = "es")
        assertEquals(2, engine.cachedTranslatorCount())
        assertTrue(cache.size() > 0)

        engine.trimMemory(aggressive = true)
        assertEquals(0, cache.size())
        assertEquals(0, engine.cachedTranslatorCount())
        assertTrue(created.all { it.closed })
        assertEquals(setOf("en", "es", "fr"), backend.downloaded)

        // Subsequent translation lazily recreates a translator from the existing downloaded pack.
        val recreated = engine.translate(text = "Salut", targetLanguage = "en", sourceLanguageHint = "fr")
        assertTrue(recreated is TranslationResult.Translated)
        assertEquals(1, engine.cachedTranslatorCount())
        assertFalse(created.last().closed)
    }

    @Test
    fun releaseTranslatorsClearsCacheAndClosesAllTranslatorsWithoutDeletingPacks() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = BoundedTranslationCache(maxEntries = 16)
        val backend = FakeRemoteModelBackend(initialModels = setOf("en", "es", "fr"))
        val created = mutableListOf<FakeTranslatorHandle>()
        val engine = MlKitChatTranslationEngine(
            cache = cache,
            ioDispatcher = dispatcher,
            maxCachedTranslators = 4,
            remoteModelBackend = backend,
            translatorFactory = { src, dst ->
                FakeTranslatorHandle(src to dst).also { created += it }.translator
            },
        )

        val _ = engine.translate(text = "Hola", targetLanguage = "en", sourceLanguageHint = "es")
        val _ = engine.translate(text = "Bonjour", targetLanguage = "en", sourceLanguageHint = "fr")
        assertEquals(2, engine.cachedTranslatorCount())
        assertTrue(cache.size() > 0)

        engine.releaseTranslators()

        assertEquals(0, cache.size())
        assertEquals(0, engine.cachedTranslatorCount())
        assertEquals(2, created.size)
        assertTrue(created.all { it.closed })
        assertEquals(setOf("en", "es", "fr"), backend.downloaded)
    }
}
