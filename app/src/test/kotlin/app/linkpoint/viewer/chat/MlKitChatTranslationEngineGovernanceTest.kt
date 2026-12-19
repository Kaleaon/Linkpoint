package app.linkpoint.viewer.chat

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.chat.BoundedTranslationCache
import app.linkpoint.core.chat.TranslationResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
