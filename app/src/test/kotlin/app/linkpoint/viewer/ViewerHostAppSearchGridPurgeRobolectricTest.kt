package app.linkpoint.viewer

import android.content.Context
import androidx.appsearch.app.GenericDocument
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.viewer.data.FakeWebViewProfileBackend
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.search.AppSearchIndexManager
import app.linkpoint.viewer.search.AppSearchSessionBackend
import app.linkpoint.viewer.search.AppSearchStorageKind
import app.linkpoint.viewer.search.FriendIndexEntry
import app.linkpoint.viewer.search.LandmarkIndexEntry
import app.linkpoint.viewer.search.OutfitIndexEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
class ViewerHostAppSearchGridPurgeRobolectricTest {

    private class InMemorySearchBackend(
        override val storageKind: AppSearchStorageKind = AppSearchStorageKind.PLATFORM,
    ) : AppSearchSessionBackend {
        val store: LinkedHashMap<Pair<String, String>, GenericDocument> = LinkedHashMap()
        private val pauseOnRemoveNamespaces = AtomicReference<CountDownLatch?>(null)
        private val removeEntered = AtomicReference<CountDownLatch?>(null)

        fun armPauseOnNextRemoveByNamespaces(): Pair<CountDownLatch, CountDownLatch> {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            removeEntered.set(entered)
            pauseOnRemoveNamespaces.set(release)
            return entered to release
        }

        override suspend fun putDocuments(documents: List<Any>) {
            for (doc in documents) {
                val generic = GenericDocument.fromDocumentClass(doc)
                store[generic.namespace to generic.id] = generic
            }
        }

        override suspend fun removeByIds(namespace: String, ids: Set<String>) {
            for (id in ids) {
                val _ = store.remove(namespace to id)
            }
        }

        override suspend fun removeByNamespaces(namespaces: List<String>) {
            val release = pauseOnRemoveNamespaces.getAndSet(null)
            if (release != null) {
                removeEntered.getAndSet(null)?.countDown()
                val _ = release.await(10, TimeUnit.SECONDS)
            }
            val target = namespaces.toSet()
            val _ = store.entries.removeIf { it.key.first in target }
        }

        override suspend fun removeAll() {
            store.clear()
        }

        override suspend fun queryDocumentIds(namespace: String): Set<String> = store.keys
            .asSequence()
            .filter { it.first == namespace }
            .map { it.second }
            .toSet()

        override suspend fun search(
            query: String,
            namespaces: List<String>,
            limit: Int,
        ): List<GenericDocument> {
            val q = query.trim().lowercase(Locale.ROOT)
            val nsFilter = namespaces.toSet()
            return store.values
                .asSequence()
                .filter { nsFilter.isEmpty() || it.namespace in nsFilter }
                .filter { doc ->
                    if (q.isEmpty()) {
                        true
                    } else {
                        doc.propertyNames.any { prop ->
                            doc.getPropertyString(prop)?.lowercase(Locale.ROOT)?.contains(q) == true
                        }
                    }
                }
                .take(limit)
                .toList()
        }

        override fun close() {
            store.clear()
        }
    }

    private fun awaitGridCacheIdleBlocking(host: ViewerHost) {
        val done = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.awaitGridCacheIdle()
            done.complete(Unit)
        }
        runBlocking { withTimeout(10_000L) { done.await() } }
    }

    private fun awaitCacheOperationNotRunning(host: ViewerHost) {
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.cacheOperationState.first { it !is CacheOperationState.Running }
            }
        }
    }

    private fun switchOnIoBlocking(host: ViewerHost, grid: Grid) {
        val done = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.switchActiveGridCache(grid)
            done.complete(Unit)
        }
        runBlocking { withTimeout(10_000L) { done.await() } }
    }

    private suspend fun seedAccountDocuments(
        manager: AppSearchIndexManager,
        accountScope: String,
        label: String,
    ) {
        assertTrue(
            manager.syncLandmarks(
                accountScope,
                listOf(LandmarkIndexEntry(id = "lm_$label", name = "Landmark $label", regionName = "Region $label", x = 128, y = 128, z = 25)),
            ),
        )
        assertTrue(
            manager.syncFriends(
                accountScope,
                listOf(FriendIndexEntry(agentId = UUID.randomUUID(), displayName = "Friend $label", online = true)),
            ),
        )
        assertTrue(
            manager.syncOutfits(
                accountScope,
                listOf(OutfitIndexEntry(folderId = UUID.randomUUID(), name = "Outfit $label", itemCount = 5, pinned = true)),
            ),
        )
    }

    @Test
    fun clearActiveGridClearInactiveGridAndClearAllGridCachesPurgeAppSearch() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        app.getSharedPreferences(AppSearchIndexManager.SCOPE_REGISTRY_PREFS_NAME, Context.MODE_PRIVATE).edit { clear() }

        val originalAppSearch = host.appSearchIndexManager
        val originalWebView = host.webViewStorage.backend
        val searchBackend = InMemorySearchBackend()
        val testManager = AppSearchIndexManager(
            context = app,
            ioDispatcher = Dispatchers.IO,
            backendFactory = { searchBackend },
        )
        host.appSearchIndexManager = testManager
        host.webViewStorage.backend = FakeWebViewProfileBackend(multiProfileSupported = true)

        try {
            val customGrid = Grid(
                key = "alpha_custom",
                label = "Alpha Grid",
                loginUrl = "https://alpha.example.com:8002/",
            )
            val updatedGrids = host.prefs.addCustomGrid(customGrid)
            host.customGrids.value = updatedGrids

            switchOnIoBlocking(host, Grid.AGNI)

            val agniScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Agni", updatedGrids)
            val osgridScope = host.prefs.canonicalAccountScope(Grid.OSGRID.key, "Bob Osgrid", updatedGrids)
            val customScope = host.prefs.canonicalAccountScope(customGrid.key, "Carol Custom", updatedGrids)

            runBlocking {
                seedAccountDocuments(testManager, agniScope, "agni")
                seedAccountDocuments(testManager, osgridScope, "osgrid")
                seedAccountDocuments(testManager, customScope, "custom")
            }

            // 1. clearAllCaches() -> clearActiveGridCachesLocked() clears AGNI only.
            host.clearAllCaches()
            awaitCacheOperationNotRunning(host)
            awaitGridCacheIdleBlocking(host)

            runBlocking {
                assertTrue("Active grid AppSearch docs must be purged", testManager.search("", accountScope = agniScope).isEmpty())
                assertEquals("OSGrid AppSearch docs must remain intact", 3, testManager.search("", accountScope = osgridScope).size)
                assertEquals("Custom grid AppSearch docs must remain intact", 3, testManager.search("", accountScope = customScope).size)
            }

            // 2. clearGridCache(OSGRID) -> clearGridCacheLocked() clears inactive OSGRID only.
            host.clearGridCache(GridCacheKey.fromGrid(Grid.OSGRID))
            awaitCacheOperationNotRunning(host)
            awaitGridCacheIdleBlocking(host)

            runBlocking {
                assertTrue("Inactive OSGrid AppSearch docs must be purged", testManager.search("", accountScope = osgridScope).isEmpty())
                assertEquals("Custom grid AppSearch docs must still remain intact", 3, testManager.search("", accountScope = customScope).size)
            }

            // 3. Re-seed AGNI and call clearAllGridCaches() -> purges everything via clearAll().
            runBlocking {
                seedAccountDocuments(testManager, agniScope, "agni_reseeded")
            }
            host.clearAllGridCaches()
            awaitCacheOperationNotRunning(host)
            awaitGridCacheIdleBlocking(host)

            runBlocking {
                assertTrue("clearAllGridCaches must purge all AppSearch documents", testManager.search("").isEmpty())
            }
        } finally {
            host.appSearchIndexManager = originalAppSearch
            host.webViewStorage.backend = originalWebView
        }
    }

    @Test
    fun deleteCustomGridPurgesAppSearchTracksJobForAwaitGridCacheIdleAndSerializesWithCoordinator() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        app.getSharedPreferences(AppSearchIndexManager.SCOPE_REGISTRY_PREFS_NAME, Context.MODE_PRIVATE).edit { clear() }

        val originalAppSearch = host.appSearchIndexManager
        val originalWebView = host.webViewStorage.backend
        val searchBackend = InMemorySearchBackend()
        val testManager = AppSearchIndexManager(
            context = app,
            ioDispatcher = Dispatchers.IO,
            backendFactory = { searchBackend },
        )
        host.appSearchIndexManager = testManager
        host.webViewStorage.backend = FakeWebViewProfileBackend(multiProfileSupported = true)

        try {
            val customGrid = Grid(
                key = "beta_custom",
                label = "Beta Grid",
                loginUrl = "https://beta.example.com:8002/",
            )
            val customCacheKey = GridCacheKey.fromGrid(customGrid)
            assertTrue("Expected underscore in custom GridCacheKey, got $customCacheKey", customCacheKey.contains('_'))
            val updatedGrids = host.prefs.addCustomGrid(customGrid)
            assertTrue("Custom grid must be persisted before deletion", updatedGrids.any { it.key == customGrid.key })
            host.customGrids.value = updatedGrids
            val _ = host.prefs.upsertSavedAccount(
                SavedAccountProfile(gridKey = Grid.AGNI.key, gridLabel = Grid.AGNI.label, residentName = "Agni User"),
            )
            val _ = host.prefs.upsertSavedAccount(
                SavedAccountProfile(gridKey = customGrid.key, gridLabel = customGrid.label, residentName = "Beta User"),
            )
            host.savedAccounts.value = host.prefs.loadSavedAccounts()

            val agniScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Agni User", updatedGrids)
            val betaScope = host.prefs.canonicalAccountScope(customGrid.key, "Beta User", updatedGrids)
            runBlocking {
                seedAccountDocuments(testManager, agniScope, "agni")
                seedAccountDocuments(testManager, betaScope, "beta")
            }

            val (purgeEntered, releasePurge) = searchBackend.armPauseOnNextRemoveByNamespaces()
            host.deleteCustomGrid(customGrid.key)

            assertTrue(
                "deleteCustomGrid teardown must enter AppSearch removeByNamespaces for $customCacheKey",
                purgeEntered.await(10, TimeUnit.SECONDS),
            )
            assertTrue(
                "cacheOperationCoordinator must report Running during deleteCustomGrid teardown",
                host.cacheOperationState.value is CacheOperationState.Running,
            )
            assertFalse(
                "Concurrent cache operations must be rejected by cacheOperationCoordinator during deleteCustomGrid",
                host.cacheOperationCoordinator.tryBegin("Concurrent clear"),
            )

            val idleWait = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.awaitGridCacheIdle()
                idleWait.complete(Unit)
            }
            assertFalse(
                "awaitGridCacheIdle must wait for tracked deleteCustomGrid teardown job",
                idleWait.isCompleted,
            )

            releasePurge.countDown()
            runBlocking { withTimeout(10_000L) { idleWait.await() } }
            awaitCacheOperationNotRunning(host)

            assertTrue(
                "cacheOperationState must finish cleanly after deleteCustomGrid",
                host.cacheOperationState.value is CacheOperationState.Succeeded,
            )
            runBlocking {
                assertTrue("Deleted custom grid AppSearch docs must be purged", testManager.search("", accountScope = betaScope).isEmpty())
                assertEquals("Agni AppSearch docs must remain intact", 3, testManager.search("", accountScope = agniScope).size)
            }
        } finally {
            host.appSearchIndexManager = originalAppSearch
            host.webViewStorage.backend = originalWebView
        }
    }

    @Test
    fun deleteCustomGridWhenCacheKeyInUsePreservesOtherActiveGridAppSearchEntries() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        app.getSharedPreferences(AppSearchIndexManager.SCOPE_REGISTRY_PREFS_NAME, Context.MODE_PRIVATE).edit { clear() }

        val originalAppSearch = host.appSearchIndexManager
        val originalWebView = host.webViewStorage.backend
        val searchBackend = InMemorySearchBackend()
        val testManager = AppSearchIndexManager(
            context = app,
            ioDispatcher = Dispatchers.IO,
            backendFactory = { searchBackend },
        )
        host.appSearchIndexManager = testManager
        host.webViewStorage.backend = FakeWebViewProfileBackend(multiProfileSupported = true)

        try {
            // Custom grid pointing at AGNI's canonical login URI shares AGNI's GridCacheKey ("agni").
            val duplicateAgniGrid = Grid(
                key = "custom_agni_alias",
                label = "Custom Agni Alias",
                loginUrl = Grid.AGNI.loginUrl,
            )
            assertEquals(GridCacheKey.fromGrid(Grid.AGNI), GridCacheKey.fromGrid(duplicateAgniGrid))

            val updatedGrids = host.prefs.addCustomGrid(duplicateAgniGrid)
            host.customGrids.value = updatedGrids
            val _ = host.prefs.upsertSavedAccount(
                SavedAccountProfile(gridKey = Grid.AGNI.key, gridLabel = Grid.AGNI.label, residentName = "Shared Resident"),
            )
            val _ = host.prefs.upsertSavedAccount(
                SavedAccountProfile(gridKey = duplicateAgniGrid.key, gridLabel = duplicateAgniGrid.label, residentName = "Shared Resident"),
            )
            val _ = host.prefs.upsertSavedAccount(
                SavedAccountProfile(gridKey = duplicateAgniGrid.key, gridLabel = duplicateAgniGrid.label, residentName = "Alias Only Resident"),
            )
            host.savedAccounts.value = host.prefs.loadSavedAccounts()

            val sharedScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Shared Resident", updatedGrids)
            val aliasOnlyScope = host.prefs.canonicalAccountScope(duplicateAgniGrid.key, "Alias Only Resident", updatedGrids)

            runBlocking {
                seedAccountDocuments(testManager, sharedScope, "shared")
                seedAccountDocuments(testManager, aliasOnlyScope, "alias_only")
            }

            host.deleteCustomGrid(duplicateAgniGrid.key)
            awaitGridCacheIdleBlocking(host)
            awaitCacheOperationNotRunning(host)

            runBlocking {
                assertTrue(
                    "Exclusive account scope on deleted duplicate custom grid must be purged",
                    testManager.search("", accountScope = aliasOnlyScope).isEmpty(),
                )
                assertEquals(
                    "Shared account scope belonging to surviving AGNI grid must be preserved",
                    3,
                    testManager.search("", accountScope = sharedScope).size,
                )
            }
        } finally {
            host.appSearchIndexManager = originalAppSearch
            host.webViewStorage.backend = originalWebView
        }
    }
}
