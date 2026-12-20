package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.sim.LocalGridServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class InventoryBatchFetchTest {

    private suspend fun awaitCapabilities(session: ViewerSession) {
        val _ = session.capabilities.awaitState(timeoutMs = 5_000L, what = "FetchInventoryDescendents2 capability") {
            "FetchInventoryDescendents2" in it
        }
    }

    @Test
    fun `50-folder depth-3 RLV tree hydrates in 5 or fewer POST requests instead of 50`(): Unit = runBlocking {
        // Build a 50-folder #RLV tree of depth 3:
        // Depth 0: #RLV (1)
        // Depth 1: 4 top categories (4)
        // Depth 2: 3 subcategories per top category (12)
        // Depth 3: 33 leaf folders across the 12 subcategories (33)
        // Total: 1 + 4 + 12 + 33 = 50 folders.
        val rlvRootId = UUID(0, 5000)
        val cofId = UUID(0, 5999)
        val allTreeIds = LinkedHashSet<UUID>()
        val extraFolders = ArrayList<MockGrid.MockInventoryFolderSpec>()
        extraFolders += MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = ViewerSession.FT_CURRENT_OUTFIT)
        extraFolders += MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1)
        allTreeIds += rlvRootId

        var nextId = 5001L
        val depth1Ids = (1..4).map { idx ->
            val id = UUID(0, nextId++)
            allTreeIds += id
            extraFolders += MockGrid.MockInventoryFolderSpec(id, rlvRootId, "Cat$idx", typeDefault = -1)
            id
        }
        val depth2Ids = depth1Ids.flatMapIndexed { cIdx, parentId ->
            (1..3).map { sIdx ->
                val id = UUID(0, nextId++)
                allTreeIds += id
                extraFolders += MockGrid.MockInventoryFolderSpec(id, parentId, "Sub${cIdx + 1}_$sIdx", typeDefault = -1)
                id
            }
        }
        val extraItems = HashMap<UUID, List<MockGrid.MockInventoryItemSpec>>()
        for (leafIdx in 0 until 33) {
            val parentId = depth2Ids[leafIdx % depth2Ids.size]
            val id = UUID(0, nextId++)
            allTreeIds += id
            extraFolders += MockGrid.MockInventoryFolderSpec(id, parentId, "Leaf$leafIdx", typeDefault = -1)
            extraItems[id] = listOf(
                MockGrid.MockInventoryItemSpec(UUID(0, 8000L + leafIdx), id, "Item$leafIdx", assetType = 6, invType = 6),
            )
        }
        assertEquals(50, allTreeIds.size)

        val grid = MockGrid().apply {
            extraSkeletonFolders += extraFolders
            extraFolderItems.putAll(extraItems)
        }

        grid.start().use {
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-bfs-50"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                awaitCapabilities(session)
                session.setRlvaEnabled(true)
                // Preload COF so the measurement isolates the 50-folder #RLV subtree hydration.
                session.fetchInventoryFolder(cofId)
                grid.inventoryFetchBatchRequests.clear()

                val relayId = UUID(0, 9901)
                grid.sendOwnerSay(relayId, "Relay", "@getinvworn=150")

                grid.awaitCondition(timeoutMs = 5_000L, what = "@getinvworn reply on channel 150") {
                    it.chatMessagesWithChannel.any { msg -> msg.first == 150 }
                }

                val postCount = grid.inventoryFetchBatchRequests.size
                assertTrue(
                    "Expected 50-folder depth-3 #RLV hydration in <= 5 POSTs, got $postCount (batches=${grid.inventoryFetchBatchRequests.map { it.size }})",
                    postCount in 1..5,
                )
                assertTrue(
                    "Every batch must respect INVENTORY_FETCH_BATCH_SIZE (${ViewerSession.INVENTORY_FETCH_BATCH_SIZE})",
                    grid.inventoryFetchBatchRequests.all { it.size <= ViewerSession.INVENTORY_FETCH_BATCH_SIZE },
                )
                val loaded = session.inventory.value.loaded
                assertTrue("All 50 #RLV tree folders must be loaded", allTreeIds.all { it in loaded })

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `single-folder server response triggers automatic per-folder fallback without throwing`(): Unit = runBlocking {
        val f1 = UUID(0, 6101)
        val f2 = UUID(0, 6102)
        val f3 = UUID(0, 6103)
        val f4 = UUID(0, 6104)
        val grid = MockGrid().apply {
            // Simulate an older OpenSim simulator that only returns the first folder per POST.
            maxInventoryFoldersPerResponse = 1
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(f1, MockGrid.INV_ROOT, "One"),
                MockGrid.MockInventoryFolderSpec(f2, MockGrid.INV_ROOT, "Two"),
                MockGrid.MockInventoryFolderSpec(f3, MockGrid.INV_ROOT, "Three"),
                MockGrid.MockInventoryFolderSpec(f4, MockGrid.INV_ROOT, "Four"),
            )
            extraFolderItems[f1] = listOf(MockGrid.MockInventoryItemSpec(UUID(0, 6201), f1, "Item1", 7))
            extraFolderItems[f2] = listOf(MockGrid.MockInventoryItemSpec(UUID(0, 6202), f2, "Item2", 7))
            extraFolderItems[f3] = listOf(MockGrid.MockInventoryItemSpec(UUID(0, 6203), f3, "Item3", 7))
            extraFolderItems[f4] = listOf(MockGrid.MockInventoryItemSpec(UUID(0, 6204), f4, "Item4", 7))
        }

        grid.start().use {
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "single-folder-fallback"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                awaitCapabilities(session)
                grid.inventoryFetchBatchRequests.clear()

                // Pass a duplicate ID as well to verify deduplication.
                session.fetchInventoryFolders(listOf(f1, f2, f1, f3, f4))

                val inv = session.inventory.value
                assertTrue(listOf(f1, f2, f3, f4).all { it in inv.loaded })
                assertEquals(listOf("Item1"), inv.items[f1].orEmpty().map { it.name })
                assertEquals(listOf("Item2"), inv.items[f2].orEmpty().map { it.name })
                assertEquals(listOf("Item3"), inv.items[f3].orEmpty().map { it.name })
                assertEquals(listOf("Item4"), inv.items[f4].orEmpty().map { it.name })

                // First POST asks for all 4 deduplicated folders; f1 succeeds and only f2, f3, f4 retry concurrently.
                assertEquals(4, grid.inventoryFetchBatchRequests.size)
                assertEquals(listOf(f1, f2, f3, f4), grid.inventoryFetchBatchRequests[0])
                assertEquals(
                    setOf(listOf(f2), listOf(f3), listOf(f4)),
                    grid.inventoryFetchBatchRequests.drop(1).toSet(),
                )

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `wearOutfitFolder batches unloaded outfit and COF into 1 POST request`(): Unit = runBlocking {
        val cofId = UUID(0, 6301)
        val myOutfitsId = UUID(0, 6302)
        val outfitId = UUID(0, 6303)
        val shirtId = UUID(0, 6304)

        val grid = MockGrid().apply {
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = ViewerSession.FT_CURRENT_OUTFIT),
                MockGrid.MockInventoryFolderSpec(myOutfitsId, MockGrid.INV_ROOT, "My Outfits", typeDefault = 48),
                MockGrid.MockInventoryFolderSpec(outfitId, myOutfitsId, "Formal", typeDefault = 47),
            )
            extraFolderItems[outfitId] = listOf(
                MockGrid.MockInventoryItemSpec(shirtId, outfitId, "Dress Shirt", assetType = 5, invType = 18, flags = 4),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "wear-outfit-batch"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                awaitCapabilities(session)
                grid.awaitCondition(timeoutMs = 3_000L, what = "AgentWearablesRequest") {
                    Msg.AgentWearablesRequest in it.packetsReceived
                }
                delay(50)
                grid.inventoryFetchBatchRequests.clear()

                assertTrue(session.wearOutfitFolder(outfitId, replace = true))

                assertEquals(
                    "wearOutfitFolder with unloaded outfit + COF must issue 1 batched POST",
                    1,
                    grid.inventoryFetchBatchRequests.size,
                )
                assertEquals(listOf(outfitId, cofId), grid.inventoryFetchBatchRequests.single())
                assertTrue(outfitId in session.inventory.value.loaded)
                assertTrue(cofId in session.inventory.value.loaded)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `LocalGridServer returns all requested folders in a single multi-folder POST`(): Unit = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-inv-batch").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val login = LoginClient.login(
                http,
                LoginRequest(Grid("local", "Local Region", server.endpoint.loginUrl), "Batch Resident", "local", deviceId = "local-batch-test"),
            )
            val postCounts = CopyOnWriteArrayList<Int>()
            val countingHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = http.get(url, headers, timeoutMs, maxResponseBytes)

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    if (url.contains("/inv")) {
                        val req = Llsd.parseXml(body) as? Map<*, *>
                        val count = (req?.get("folders") as? List<*>)?.size ?: 0
                        postCounts += count
                    }
                    return http.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                }
            }

            val session = ViewerSession(countingHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            session.connect(login)
            awaitCapabilities(session)

            val objectsId = session.inventory.value.folders.values.first { it.name == "Objects" }.id
            val notecardsId = session.inventory.value.folders.values.first { it.name == "Notecards" }.id
            val texturesId = session.inventory.value.folders.values.first { it.name == "Textures" }.id

            session.fetchInventoryFolders(listOf(objectsId, notecardsId, texturesId))

            assertEquals("Expected 1 batched POST to LocalGridServer", listOf(3), postCounts)
            val inv = session.inventory.value
            assertTrue(objectsId in inv.loaded)
            assertTrue(notecardsId in inv.loaded)
            assertTrue(texturesId in inv.loaded)
            assertEquals(listOf("Starter cube"), inv.items[objectsId].orEmpty().map { it.name })
            assertEquals(listOf("Welcome"), inv.items[notecardsId].orEmpty().map { it.name })
            assertEquals(listOf("Local texture"), inv.items[texturesId].orEmpty().map { it.name })

            session.logout()
        } finally {
            scope.cancel()
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `malformed item in one folder does not discard valid folders in the same batch`(): Unit = runBlocking {
        val folderA = UUID(0, 6401)
        val folderB = UUID(0, 6402)
        val goodItemA = UUID(0, 6411)
        val goodItemB = UUID(0, 6412)
        val grid = MockGrid().apply {
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(folderA, MockGrid.INV_ROOT, "FolderA"),
                MockGrid.MockInventoryFolderSpec(folderB, MockGrid.INV_ROOT, "FolderB"),
            )
        }
        grid.start().use {
            val baseHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    baseHttp,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "batch-malformed"),
                )
                val interceptHttp = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = baseHttp.get(url, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.endsWith("/inv")) {
                            val response = mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to folderA,
                                        "categories" to emptyList<Any>(),
                                        "items" to listOf(
                                            mapOf("parent_id" to folderA, "name" to "Corrupt Missing ID", "type" to 7),
                                            mapOf("item_id" to goodItemA, "parent_id" to folderA, "name" to "Valid A", "type" to 7),
                                        ),
                                    ),
                                    mapOf(
                                        "folder_id" to folderB,
                                        "categories" to emptyList<Any>(),
                                        "items" to listOf(
                                            mapOf("item_id" to goodItemB, "parent_id" to folderB, "name" to "Valid B", "type" to 6),
                                        ),
                                    ),
                                ),
                            )
                            return HttpResponse(200, Llsd.toXml(response).toByteArray())
                        }
                        return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(interceptHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                awaitCapabilities(session)

                session.fetchInventoryFolders(listOf(folderA, folderB))

                val inv = session.inventory.value
                assertTrue(folderA in inv.loaded)
                assertTrue(folderB in inv.loaded)
                assertEquals(listOf("Valid A"), inv.items[folderA].orEmpty().map { it.name })
                assertEquals(listOf("Valid B"), inv.items[folderB].orEmpty().map { it.name })

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `startInventoryCrawl retries omitted folders from partial responses and stops at retry limit or bad_folders`(): Unit = runBlocking {
        val transientOmittedId = UUID(0, 6501)
        val persistentOmittedId = UUID(0, 6502)
        val badFolderId = UUID(0, 6503)
        val okFolderId = UUID(0, 6504)
        val transientItemId = UUID(0, 6511)
        val okItemId = UUID(0, 6514)

        val grid = MockGrid().apply {
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(okFolderId, MockGrid.INV_ROOT, "OkFolder"),
                MockGrid.MockInventoryFolderSpec(transientOmittedId, MockGrid.INV_ROOT, "TransientOmitted"),
                MockGrid.MockInventoryFolderSpec(persistentOmittedId, MockGrid.INV_ROOT, "PersistentOmitted"),
                MockGrid.MockInventoryFolderSpec(badFolderId, MockGrid.INV_ROOT, "BadFolder"),
            )
        }
        grid.start().use {
            val baseHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    baseHttp,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "crawl-retry-bad"),
                )
                val requestCounts = ConcurrentHashMap<UUID, AtomicInteger>()
                val interceptHttp = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = baseHttp.get(url, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.endsWith("/inv")) {
                            val req = Llsd.parseXml(body) as? Map<*, *>
                            val requested = (req?.get("folders") as? List<*>).orEmpty().mapNotNull { entry ->
                                val fm = entry as? Map<*, *>
                                when (val raw = fm?.get("folder_id")) {
                                    is UUID -> raw
                                    is String -> runCatching { UUID.fromString(raw) }.getOrNull()
                                    else -> null
                                }
                            }
                            val foldersOut = ArrayList<Map<String, Any>>()
                            val badOut = ArrayList<Map<String, Any>>()
                            for (fid in requested) {
                                val attempt = requestCounts.computeIfAbsent(fid) { AtomicInteger(0) }.incrementAndGet()
                                when (fid) {
                                    badFolderId -> {
                                        badOut += mapOf("folder_id" to fid, "error" to "Folder not found")
                                    }

                                    persistentOmittedId -> {
                                        // Always omitted from partial batch responses.
                                    }

                                    transientOmittedId -> {
                                        // Omitted on first attempt, returned on second attempt.
                                        if (attempt >= 2) {
                                            foldersOut += mapOf(
                                                "folder_id" to fid,
                                                "version" to 2,
                                                "descendents" to 1,
                                                "categories" to emptyList<Any>(),
                                                "items" to listOf(
                                                    mapOf("item_id" to transientItemId, "parent_id" to fid, "name" to "Recovered Note", "type" to 7),
                                                ),
                                            )
                                        }
                                    }

                                    okFolderId -> {
                                        foldersOut += mapOf(
                                            "folder_id" to fid,
                                            "version" to 1,
                                            "descendents" to 1,
                                            "categories" to emptyList<Any>(),
                                            "items" to listOf(
                                                mapOf("item_id" to okItemId, "parent_id" to fid, "name" to "Ok Note", "type" to 7),
                                            ),
                                        )
                                    }

                                    MockGrid.INV_ROOT -> {
                                        foldersOut += mapOf(
                                            "folder_id" to fid,
                                            "version" to 1,
                                            "descendents" to 4,
                                            "categories" to listOf(
                                                mapOf("category_id" to okFolderId, "parent_id" to fid, "name" to "OkFolder", "type_default" to -1),
                                                mapOf("category_id" to transientOmittedId, "parent_id" to fid, "name" to "TransientOmitted", "type_default" to -1),
                                                mapOf("category_id" to persistentOmittedId, "parent_id" to fid, "name" to "PersistentOmitted", "type_default" to -1),
                                                mapOf("category_id" to badFolderId, "parent_id" to fid, "name" to "BadFolder", "type_default" to -1),
                                            ),
                                            "items" to emptyList<Any>(),
                                        )
                                    }

                                    else -> {
                                        foldersOut += mapOf(
                                            "folder_id" to fid,
                                            "version" to 1,
                                            "descendents" to 0,
                                            "categories" to emptyList<Any>(),
                                            "items" to emptyList<Any>(),
                                        )
                                    }
                                }
                            }
                            val payload = buildMap<String, Any> {
                                put("folders", foldersOut)
                                if (badOut.isNotEmpty()) {
                                    put("bad_folders", badOut)
                                }
                            }
                            return HttpResponse(200, Llsd.toXml(payload).toByteArray())
                        }
                        return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }

                val session = ViewerSession(interceptHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                awaitCapabilities(session)

                session.startInventoryCrawl(batchSize = 8, maxConcurrentBatches = 2, batchDelayMs = 10L)
                val _ = session.inventoryCrawlProgress.awaitState(timeoutMs = 6_000L, what = "inventory crawl completion") { progress ->
                    !progress.isCrawling &&
                        transientOmittedId in session.inventory.value.loaded &&
                        (requestCounts[persistentOmittedId]?.get() ?: 0) >= ViewerSession.MAX_INVENTORY_CRAWL_ATTEMPTS
                }

                assertFalse("Crawler must finish once retry limits and bad_folders settle", session.inventoryCrawlProgress.value.isCrawling)
                assertTrue("Normal folder must be loaded", okFolderId in session.inventory.value.loaded)
                assertTrue("Transiently omitted folder must be retried and loaded", transientOmittedId in session.inventory.value.loaded)
                assertEquals(listOf("Recovered Note"), session.inventory.value.items[transientOmittedId].orEmpty().map { it.name })
                assertEquals("Transiently omitted folder should be requested twice", 2, requestCounts[transientOmittedId]?.get())
                assertEquals(
                    "Persistently omitted folder must stop after MAX_INVENTORY_CRAWL_ATTEMPTS",
                    ViewerSession.MAX_INVENTORY_CRAWL_ATTEMPTS,
                    requestCounts[persistentOmittedId]?.get(),
                )
                assertFalse("Persistently omitted folder must remain unloaded", persistentOmittedId in session.inventory.value.loaded)
                assertEquals("bad_folders entry must not be retried", 1, requestCounts[badFolderId]?.get())
                assertFalse("bad_folders entry must remain unloaded", badFolderId in session.inventory.value.loaded)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `concurrent fetchInventoryFolder and fetchInventoryFoldersBatch issue only one fetch`(): Unit = runBlocking {
        val folderA = UUID(0, 6601)
        val folderB = UUID(0, 6602)
        val itemA = UUID(0, 6611)
        val itemB = UUID(0, 6612)

        val grid = MockGrid().apply {
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(folderA, MockGrid.INV_ROOT, "ConcurrentA"),
                MockGrid.MockInventoryFolderSpec(folderB, MockGrid.INV_ROOT, "ConcurrentB"),
            )
        }
        grid.start().use {
            val baseHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    baseHttp,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "concurrent-inflight"),
                )
                val firstRequestStarted = CompletableDeferred<Unit>()
                val releaseFirstRequest = CompletableDeferred<Unit>()
                val secondRequestStarted = CompletableDeferred<Unit>()
                val releaseSecondRequest = CompletableDeferred<Unit>()
                val folderRequestCounts = ConcurrentHashMap<UUID, AtomicInteger>()

                val interceptHttp = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = baseHttp.get(url, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.endsWith("/inv")) {
                            val req = Llsd.parseXml(body) as? Map<*, *>
                            val requested = (req?.get("folders") as? List<*>).orEmpty().mapNotNull { entry ->
                                val fm = entry as? Map<*, *>
                                when (val raw = fm?.get("folder_id")) {
                                    is UUID -> raw
                                    is String -> runCatching { UUID.fromString(raw) }.getOrNull()
                                    else -> null
                                }
                            }
                            for (fid in requested) {
                                folderRequestCounts.computeIfAbsent(fid) { AtomicInteger(0) }.incrementAndGet()
                            }
                            if (folderA in requested) {
                                firstRequestStarted.complete(Unit)
                                releaseFirstRequest.await()
                            }
                            if (folderB in requested) {
                                secondRequestStarted.complete(Unit)
                                releaseSecondRequest.await()
                            }
                            val foldersOut = requested.map { fid ->
                                val itemId = if (fid == folderA) itemA else itemB
                                mapOf(
                                    "folder_id" to fid,
                                    "version" to 1,
                                    "descendents" to 1,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf("item_id" to itemId, "parent_id" to fid, "name" to "Item-$fid", "type" to 7),
                                    ),
                                )
                            }
                            return HttpResponse(200, Llsd.toXml(mapOf("folders" to foldersOut)).toByteArray())
                        }
                        return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }

                val session = ViewerSession(interceptHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                awaitCapabilities(session)

                // Case 1: batch starts first, manual fetchInventoryFolder joins in-flight batch
                val batchJob = async { session.fetchInventoryFoldersBatch(listOf(folderA), requireAllRequested = false) }
                firstRequestStarted.await()
                val manualJob = async { session.fetchInventoryFolder(folderA) }
                delay(50)
                releaseFirstRequest.complete(Unit)
                val batchResult = batchJob.await()
                manualJob.await()
                assertTrue(folderA in batchResult.loadedIds)
                assertEquals("Batch + manual for folderA must issue only 1 fetch", 1, folderRequestCounts[folderA]?.get())
                assertTrue(folderA in session.inventory.value.loaded)

                // Case 2: manual fetchInventoryFolder starts first, batch joins in-flight manual fetch
                val manualJob2 = async { session.fetchInventoryFolder(folderB) }
                secondRequestStarted.await()
                val batchJob2 = async { session.fetchInventoryFoldersBatch(listOf(folderB), requireAllRequested = false) }
                delay(50)
                releaseSecondRequest.complete(Unit)
                manualJob2.await()
                val batchResult2 = batchJob2.await()
                assertTrue(folderB in batchResult2.loadedIds)
                assertEquals("Manual + batch for folderB must issue only 1 fetch", 1, folderRequestCounts[folderB]?.get())
                assertTrue(folderB in session.inventory.value.loaded)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `multi-chunk fetchInventoryFolders and fetchInventoryFoldersBatch bound concurrency to INVENTORY_FETCH_CONCURRENCY`(): Unit = runBlocking {
        val folderCount = ViewerSession.INVENTORY_FETCH_BATCH_SIZE * (ViewerSession.INVENTORY_FETCH_CONCURRENCY + 1)
        val groupA = (0 until folderCount).map { idx -> UUID(0, 7000L + idx) }
        val groupB = (0 until folderCount).map { idx -> UUID(0, 7200L + idx) }
        val grid = MockGrid().apply {
            extraSkeletonFolders += (groupA + groupB).mapIndexed { idx, id ->
                MockGrid.MockInventoryFolderSpec(id, MockGrid.INV_ROOT, "ConcFolder$idx")
            }
        }
        grid.start().use {
            val baseHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    baseHttp,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "bounded-concurrency"),
                )
                val inFlight = AtomicInteger(0)
                val maxInFlight = AtomicInteger(0)
                var barrierReached = CompletableDeferred<Unit>()
                var releaseBarrier = CompletableDeferred<Unit>()

                val interceptHttp = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = baseHttp.get(url, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.endsWith("/inv")) {
                            val current = inFlight.incrementAndGet()
                            maxInFlight.accumulateAndGet(current, ::maxOf)
                            try {
                                if (current >= ViewerSession.INVENTORY_FETCH_CONCURRENCY) {
                                    val _ = barrierReached.complete(Unit)
                                }
                                withTimeout(2_000L) { releaseBarrier.await() }
                                return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                            } finally {
                                val _ = inFlight.decrementAndGet()
                            }
                        }
                        return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }

                val session = ViewerSession(interceptHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                awaitCapabilities(session)

                // 1. fetchInventoryFolders across 5 chunks (60 folders)
                val fetchJob = async { session.fetchInventoryFolders(groupA) }
                withTimeout(2_000L) { barrierReached.await() }
                delay(40)
                assertEquals(
                    "fetchInventoryFolders must reach and never exceed INVENTORY_FETCH_CONCURRENCY",
                    ViewerSession.INVENTORY_FETCH_CONCURRENCY,
                    maxInFlight.get(),
                )
                val _ = releaseBarrier.complete(Unit)
                fetchJob.await()
                assertEquals(ViewerSession.INVENTORY_FETCH_CONCURRENCY, maxInFlight.get())
                assertTrue(groupA.all { it in session.inventory.value.loaded })

                // 2. fetchInventoryFoldersBatch(requireAllRequested = false) across 5 chunks (60 folders)
                maxInFlight.set(0)
                barrierReached = CompletableDeferred()
                releaseBarrier = CompletableDeferred()
                val batchJob = async { session.fetchInventoryFoldersBatch(groupB, requireAllRequested = false) }
                withTimeout(2_000L) { barrierReached.await() }
                delay(40)
                assertEquals(
                    "fetchInventoryFoldersBatch must reach and never exceed INVENTORY_FETCH_CONCURRENCY",
                    ViewerSession.INVENTORY_FETCH_CONCURRENCY,
                    maxInFlight.get(),
                )
                val _ = releaseBarrier.complete(Unit)
                val batchResult = batchJob.await()
                assertEquals(ViewerSession.INVENTORY_FETCH_CONCURRENCY, maxInFlight.get())
                assertEquals(groupB.toSet(), batchResult.loadedIds)
                assertTrue(groupB.all { it in session.inventory.value.loaded })

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `multi-chunk and omitted-folder retry loads emit a single inventory state update`(): Unit = runBlocking {
        val directIds = (0 until 48).map { idx -> UUID(0, 7400L + idx) }
        val retryGroupIds = (0 until 16).map { idx -> UUID(0, 7500L + idx) }
        val omitFirstAttempt = retryGroupIds.take(4).toSet()
        val bestEffortIds = (0 until 48).map { idx -> UUID(0, 7600L + idx) }

        val grid = MockGrid().apply {
            extraSkeletonFolders += (directIds + retryGroupIds + bestEffortIds).mapIndexed { idx, id ->
                MockGrid.MockInventoryFolderSpec(id, MockGrid.INV_ROOT, "EmitFolder$idx")
            }
        }
        grid.start().use {
            val baseHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    baseHttp,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "single-commit-emit"),
                )
                val attempts = ConcurrentHashMap<UUID, AtomicInteger>()
                val interceptHttp = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = baseHttp.get(url, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.endsWith("/inv")) {
                            val req = Llsd.parseXml(body) as? Map<*, *>
                            val requested = (req?.get("folders") as? List<*>).orEmpty().mapNotNull { entry ->
                                val fm = entry as? Map<*, *>
                                when (val raw = fm?.get("folder_id")) {
                                    is UUID -> raw
                                    is String -> runCatching { UUID.fromString(raw) }.getOrNull()
                                    else -> null
                                }
                            }
                            if (requested.any { it in omitFirstAttempt }) {
                                val foldersOut = requested.mapNotNull { fid ->
                                    val attempt = attempts.computeIfAbsent(fid) { AtomicInteger(0) }.incrementAndGet()
                                    if (fid in omitFirstAttempt && attempt == 1) {
                                        null
                                    } else {
                                        mapOf(
                                            "folder_id" to fid,
                                            "version" to 1,
                                            "descendents" to 0,
                                            "categories" to emptyList<Any>(),
                                            "items" to emptyList<Any>(),
                                        )
                                    }
                                }
                                return HttpResponse(200, Llsd.toXml(mapOf("folders" to foldersOut)).toByteArray())
                            }
                        }
                        return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }

                val session = ViewerSession(interceptHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                awaitCapabilities(session)
                // Let initial post-login UDP/capability inventory settles finish before counting emissions.
                delay(100)

                // 1. Multi-chunk fetchInventoryFolders (4 chunks -> 1 emission)
                val directEmissions = AtomicInteger(0)
                val directCollector = launch(Dispatchers.Unconfined) {
                    session.inventory.drop(1).collect { val _ = directEmissions.incrementAndGet() }
                }
                session.fetchInventoryFolders(directIds)
                directCollector.cancel()
                assertEquals("4-chunk fetchInventoryFolders must commit in 1 _inventory emission", 1, directEmissions.get())
                assertTrue(directIds.all { it in session.inventory.value.loaded })

                // 2. Multi-chunk + omitted-folder retries (2 chunks + 4 concurrent retries -> 1 emission)
                val retryEmissions = AtomicInteger(0)
                val retryCollector = launch(Dispatchers.Unconfined) {
                    session.inventory.drop(1).collect { val _ = retryEmissions.incrementAndGet() }
                }
                session.fetchInventoryFolders(retryGroupIds)
                retryCollector.cancel()
                assertEquals("Multi-chunk + retry fetchInventoryFolders must commit in 1 _inventory emission", 1, retryEmissions.get())
                assertTrue(retryGroupIds.all { it in session.inventory.value.loaded })
                assertTrue(omitFirstAttempt.all { attempts[it]?.get() == 2 })

                // 3. Multi-chunk fetchInventoryFoldersBatch(requireAllRequested = false) (4 chunks -> 1 emission)
                val batchEmissions = AtomicInteger(0)
                val batchCollector = launch(Dispatchers.Unconfined) {
                    session.inventory.drop(1).collect { val _ = batchEmissions.incrementAndGet() }
                }
                val batchResult = session.fetchInventoryFoldersBatch(bestEffortIds, requireAllRequested = false)
                batchCollector.cancel()
                assertEquals("4-chunk fetchInventoryFoldersBatch must commit in 1 _inventory emission", 1, batchEmissions.get())
                assertEquals(bestEffortIds.toSet(), batchResult.loadedIds)
                assertTrue(bestEffortIds.all { it in session.inventory.value.loaded })

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `fetchInventoryFolders throws IOException on missing folder while committing already-parsed batches`(): Unit = runBlocking {
        val okFolders = (0 until 13).map { idx -> UUID(0, 7700L + idx) }
        val alwaysMissingId = UUID(0, 7798L)
        val badFolderId = UUID(0, 7799L)

        val grid = MockGrid().apply {
            extraSkeletonFolders += (okFolders + alwaysMissingId + badFolderId).mapIndexed { idx, id ->
                MockGrid.MockInventoryFolderSpec(id, MockGrid.INV_ROOT, "MissingTest$idx")
            }
        }
        grid.start().use {
            val baseHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    baseHttp,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "missing-partial-commit"),
                )
                val interceptHttp = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = baseHttp.get(url, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.endsWith("/inv")) {
                            val req = Llsd.parseXml(body) as? Map<*, *>
                            val requested = (req?.get("folders") as? List<*>).orEmpty().mapNotNull { entry ->
                                val fm = entry as? Map<*, *>
                                when (val raw = fm?.get("folder_id")) {
                                    is UUID -> raw
                                    is String -> runCatching { UUID.fromString(raw) }.getOrNull()
                                    else -> null
                                }
                            }
                            val foldersOut = ArrayList<Map<String, Any>>()
                            val badOut = ArrayList<Map<String, Any>>()
                            for (fid in requested) {
                                when (fid) {
                                    alwaysMissingId -> {
                                        // Persistently omitted from responses.
                                    }

                                    badFolderId -> {
                                        badOut += mapOf("folder_id" to fid, "error" to "Folder inaccessible")
                                    }

                                    else -> {
                                        foldersOut += mapOf(
                                            "folder_id" to fid,
                                            "version" to 1,
                                            "descendents" to 0,
                                            "categories" to emptyList<Any>(),
                                            "items" to emptyList<Any>(),
                                        )
                                    }
                                }
                            }
                            val payload = buildMap<String, Any> {
                                put("folders", foldersOut)
                                if (badOut.isNotEmpty()) {
                                    put("bad_folders", badOut)
                                }
                            }
                            return HttpResponse(200, Llsd.toXml(payload).toByteArray())
                        }
                        return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }

                val session = ViewerSession(interceptHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                awaitCapabilities(session)

                // Multi-chunk request where 1 folder is persistently omitted: must throw IOException AND commit the 13 valid folders.
                try {
                    session.fetchInventoryFolders(okFolders + alwaysMissingId)
                    fail("Expected IOException when a requested folder is persistently omitted")
                } catch (expected: IOException) {
                    assertTrue(expected.message.orEmpty().contains("did not return"))
                }
                val loadedAfterPartial = session.inventory.value.loaded
                assertTrue("Already-parsed folders must be committed before throwing", okFolders.all { it in loadedAfterPartial })
                assertFalse("Missing folder must remain unloaded", alwaysMissingId in loadedAfterPartial)

                // Single-folder request reported in bad_folders: must preserve throwOnSingleBadFolder = true error path.
                try {
                    session.fetchInventoryFolders(listOf(badFolderId))
                    fail("Expected IOException when single requested folder is in bad_folders")
                } catch (expected: IOException) {
                    assertTrue(expected.message.orEmpty().contains("Folder inaccessible"))
                }

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `parallel multi-chunk fetchInventoryFolders beats sequential 100ms RTT waterfall`(): Unit = runBlocking {
        val folderIds = (0 until 48).map { idx -> UUID(0, 7800L + idx) }
        val grid = MockGrid().apply {
            extraSkeletonFolders += folderIds.mapIndexed { idx, id ->
                MockGrid.MockInventoryFolderSpec(id, MockGrid.INV_ROOT, "BenchFolder$idx")
            }
        }
        grid.start().use {
            val baseHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    baseHttp,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rtt-bench"),
                )
                val rttMs = 100L
                val delayedHttp = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = baseHttp.get(url, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.endsWith("/inv")) {
                            delay(rttMs)
                        }
                        return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }

                val session = ViewerSession(delayedHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                awaitCapabilities(session)
                grid.inventoryFetchBatchRequests.clear()

                val startNs = System.nanoTime()
                session.fetchInventoryFolders(folderIds)
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

                assertEquals(4, grid.inventoryFetchBatchRequests.size)
                assertTrue(folderIds.all { it in session.inventory.value.loaded })
                // Sequential 4 chunks * 100 ms RTT takes >= 400 ms; 4-way parallel completes in ~1 RTT.
                assertTrue(
                    "Expected parallel 4-chunk fetch at ${rttMs}ms RTT to beat sequential 400ms floor, took ${elapsedMs}ms",
                    elapsedMs < 350L,
                )

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    private fun parseRequestedItemIds(body: ByteArray): List<UUID> {
        val req = Llsd.parseXml(body) as? Map<*, *>
        return (req?.get("items") as? List<*>).orEmpty().mapNotNull { entry ->
            val im = entry as? Map<*, *>
            when (val raw = im?.get("item_id")) {
                is UUID -> raw
                is String -> runCatching { UUID.fromString(raw) }.getOrNull()
                else -> null
            }
        }
    }

    private fun mockLlsdItemMap(itemId: UUID, parentId: UUID, name: String): Map<String, Any> = mapOf(
        "item_id" to itemId,
        "parent_id" to parentId,
        "name" to name,
        "type" to 0,
        "inv_type" to 0,
        "asset_id" to UUID(0, itemId.leastSignificantBits + 100_000L),
    )

    @Test
    fun `multi-chunk fetchInventoryItems bounds POST, library retry, and AISv3 fallback concurrency to INVENTORY_FETCH_CONCURRENCY`(): Unit = runBlocking {
        val libRootId = UUID(0, 8000L)
        val libOwnerId = UUID(0, 8001L)
        val personalChunkItems = (0 until 50 * (ViewerSession.INVENTORY_FETCH_CONCURRENCY + 1)).map { idx -> UUID(0, 8100L + idx) }
        val knownLibItems = (0 until 100).map { idx -> UUID(0, 8400L + idx) }
        val mixedPersonalItems = (0 until 150).map { idx -> UUID(0, 8600L + idx) }
        val retryLibItems = (0 until 50 * (ViewerSession.INVENTORY_FETCH_CONCURRENCY + 1)).map { idx -> UUID(0, 8800L + idx) }
        val aisFallbackItems = (0 until 20).map { idx -> UUID(0, 9100L + idx) }
        val failingBatchItem = UUID(0, 9200L)
        val okSiblingBatchItems = (0 until 50).map { idx -> UUID(0, 9201L + idx) }
        val failingAisItem = UUID(0, 9300L)
        val okSiblingAisItems = (0 until 6).map { idx -> UUID(0, 9301L + idx) }

        val grid = MockGrid()
        grid.start().use {
            val baseHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val baseLogin = LoginClient.login(
                    baseHttp,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "item-fetch-concurrency"),
                )
                val login = baseLogin.copy(
                    libraryOwnerId = libOwnerId.toString(),
                    libraryRootId = libRootId.toString(),
                    librarySkeleton = listOf(
                        app.linkpoint.core.model.InventoryFolder(
                            id = libRootId,
                            parentId = null,
                            name = "OpenSim Library",
                            typeDefault = -1,
                            version = 1,
                        ),
                    ),
                )

                val inFlight = AtomicInteger(0)
                val maxInFlight = AtomicInteger(0)
                var barrierMode = ""
                var barrierReached = CompletableDeferred<Unit>()
                var releaseBarrier = CompletableDeferred<Unit>()
                val fetchInv2Hits = AtomicInteger(0)
                val fetchLib2Hits = AtomicInteger(0)
                val aisGetHits = AtomicInteger(0)

                val knownLibSet = knownLibItems.toSet()
                val retryLibSet = retryLibItems.toSet()
                val aisSet = (aisFallbackItems + failingAisItem + okSiblingAisItems).toSet()

                val interceptHttp = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                        val aisMarker = "/ais-items/item/"
                        val markerIdx = url.indexOf(aisMarker)
                        if (markerIdx >= 0) {
                            val itemId = UUID.fromString(url.substring(markerIdx + aisMarker.length).substringBefore('?'))
                            val _ = aisGetHits.incrementAndGet()
                            val current = inFlight.incrementAndGet()
                            val _ = maxInFlight.accumulateAndGet(current, ::maxOf)
                            try {
                                if (barrierMode == "ais") {
                                    if (current >= ViewerSession.INVENTORY_FETCH_CONCURRENCY) {
                                        val _ = barrierReached.complete(Unit)
                                    }
                                    withTimeout(2_000L) { releaseBarrier.await() }
                                }
                                if (itemId == failingAisItem) {
                                    return HttpResponse(500, "ais error".toByteArray())
                                }
                                val payload = mockLlsdItemMap(itemId, MockGrid.INV_ROOT, "AisItem-$itemId")
                                return HttpResponse(200, Llsd.toXml(payload).toByteArray())
                            } finally {
                                val _ = inFlight.decrementAndGet()
                            }
                        }
                        return baseHttp.get(url, headers, timeoutMs, maxResponseBytes)
                    }

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.endsWith("/seed")) {
                            val resp = baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                            val parsed = (Llsd.parseXml(resp.body) as? Map<*, *>).orEmpty()
                            val base = url.substringBefore("/seed")
                            val extended = HashMap<String, Any>()
                            for ((k, v) in parsed) {
                                if (k is String && v != null) extended[k] = v
                            }
                            extended["FetchLib2"] = "$base/fetch-lib-item"
                            extended["InventoryAPIv3"] = "$base/ais-items"
                            return HttpResponse(200, Llsd.toXml(extended).toByteArray())
                        }
                        if (url.endsWith("/fetch-item") || url.endsWith("/fetch-lib-item")) {
                            val isLib = url.endsWith("/fetch-lib-item")
                            if (isLib) {
                                val _ = fetchLib2Hits.incrementAndGet()
                            } else {
                                val _ = fetchInv2Hits.incrementAndGet()
                            }
                            val requested = parseRequestedItemIds(body)
                            val trackInFlight = barrierMode == "post" || (barrierMode == "lib" && isLib)
                            val current = if (trackInFlight) inFlight.incrementAndGet() else 0
                            if (trackInFlight) {
                                val _ = maxInFlight.accumulateAndGet(current, ::maxOf)
                            }
                            try {
                                if (trackInFlight) {
                                    if (current >= ViewerSession.INVENTORY_FETCH_CONCURRENCY) {
                                        val _ = barrierReached.complete(Unit)
                                    }
                                    withTimeout(2_000L) { releaseBarrier.await() }
                                }
                                if (!isLib && failingBatchItem in requested) {
                                    return HttpResponse(500, "batch error".toByteArray())
                                }
                                val itemsOut = requested.mapNotNull { id ->
                                    when {
                                        id in aisSet -> null
                                        !isLib && (id in knownLibSet || id in retryLibSet) -> null
                                        isLib && id in knownLibSet -> mockLlsdItemMap(id, libRootId, "LibItem-$id")
                                        isLib && id in retryLibSet -> mockLlsdItemMap(id, libRootId, "RetryLib-$id")
                                        !isLib -> mockLlsdItemMap(id, MockGrid.INV_ROOT, "Item-$id")
                                        else -> null
                                    }
                                }
                                return HttpResponse(200, Llsd.toXml(mapOf("items" to itemsOut)).toByteArray())
                            } finally {
                                if (trackInFlight) {
                                    val _ = inFlight.decrementAndGet()
                                }
                            }
                        }
                        return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }

                val session = ViewerSession(interceptHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.capabilities.awaitState(timeoutMs = 5_000L, what = "item fetch capabilities") {
                    "FetchInventory2" in it && "FetchLib2" in it && "InventoryAPIv3" in it
                }

                // 1. Multi-chunk FetchInventory2 POSTs (5 chunks = 250 items) reach 4 in flight and never exceed 4.
                barrierMode = "post"
                maxInFlight.set(0)
                barrierReached = CompletableDeferred()
                releaseBarrier = CompletableDeferred()
                val personalJob = async { session.fetchInventoryItems(personalChunkItems) }
                withTimeout(2_000L) { barrierReached.await() }
                delay(40)
                assertEquals(
                    "Multi-chunk FetchInventory2 must reach and never exceed INVENTORY_FETCH_CONCURRENCY",
                    ViewerSession.INVENTORY_FETCH_CONCURRENCY,
                    maxInFlight.get(),
                )
                val _ = releaseBarrier.complete(Unit)
                val personalFetched = personalJob.await()
                assertEquals(ViewerSession.INVENTORY_FETCH_CONCURRENCY, maxInFlight.get())
                assertEquals(personalChunkItems.size, personalFetched.size)
                assertTrue(personalChunkItems.all { session.inventory.value.findItem(it) != null })

                // 2. Disjoint known-library (FetchLib2) + personal (FetchInventory2) chunks run concurrently within cap.
                // First seed knownLibItems into inventory so they are classified as known library items.
                barrierMode = ""
                val seededLib = session.fetchInventoryItems(knownLibItems)
                assertEquals(knownLibItems.size, seededLib.size)
                fetchInv2Hits.set(0)
                fetchLib2Hits.set(0)
                maxInFlight.set(0)
                barrierMode = "post"
                barrierReached = CompletableDeferred()
                releaseBarrier = CompletableDeferred()
                val mixedJob = async { session.fetchInventoryItems(knownLibItems + mixedPersonalItems, forceRefresh = true) }
                withTimeout(2_000L) { barrierReached.await() }
                delay(40)
                assertEquals(
                    "Disjoint FetchLib2 + FetchInventory2 chunks must share INVENTORY_FETCH_CONCURRENCY cap",
                    ViewerSession.INVENTORY_FETCH_CONCURRENCY,
                    maxInFlight.get(),
                )
                val _ = releaseBarrier.complete(Unit)
                val mixedFetched = mixedJob.await()
                assertEquals(ViewerSession.INVENTORY_FETCH_CONCURRENCY, maxInFlight.get())
                assertEquals(knownLibItems.size + mixedPersonalItems.size, mixedFetched.size)
                assertTrue("Expected FetchLib2 calls for known library chunks", fetchLib2Hits.get() >= 2)
                assertTrue("Expected FetchInventory2 calls for personal chunks", fetchInv2Hits.get() >= 3)

                // 3. Unresolved library retry chunks run concurrently under INVENTORY_FETCH_CONCURRENCY.
                fetchLib2Hits.set(0)
                maxInFlight.set(0)
                barrierMode = "lib"
                barrierReached = CompletableDeferred()
                releaseBarrier = CompletableDeferred()
                val retryJob = async { session.fetchInventoryItems(retryLibItems) }
                withTimeout(2_000L) { barrierReached.await() }
                delay(40)
                assertEquals(
                    "Unresolved library retry batches must reach and never exceed INVENTORY_FETCH_CONCURRENCY",
                    ViewerSession.INVENTORY_FETCH_CONCURRENCY,
                    maxInFlight.get(),
                )
                val _ = releaseBarrier.complete(Unit)
                val retryFetched = retryJob.await()
                assertEquals(ViewerSession.INVENTORY_FETCH_CONCURRENCY, maxInFlight.get())
                assertEquals(retryLibItems.size, retryFetched.size)
                assertEquals(ViewerSession.INVENTORY_FETCH_CONCURRENCY + 1, fetchLib2Hits.get())

                // 4. AISv3 fallback GET /item/{id} requests reach 4 in flight and never exceed 4.
                aisGetHits.set(0)
                maxInFlight.set(0)
                barrierMode = "ais"
                barrierReached = CompletableDeferred()
                releaseBarrier = CompletableDeferred()
                val aisJob = async { session.fetchInventoryItems(aisFallbackItems) }
                withTimeout(2_000L) { barrierReached.await() }
                delay(40)
                assertEquals(
                    "AISv3 fallback GETs must reach and never exceed INVENTORY_FETCH_CONCURRENCY",
                    ViewerSession.INVENTORY_FETCH_CONCURRENCY,
                    maxInFlight.get(),
                )
                val _ = releaseBarrier.complete(Unit)
                val aisFetched = aisJob.await()
                assertEquals(ViewerSession.INVENTORY_FETCH_CONCURRENCY, maxInFlight.get())
                assertEquals(aisFallbackItems.size, aisFetched.size)
                assertEquals(aisFallbackItems.size, aisGetHits.get())
                assertTrue(aisFallbackItems.all { session.inventory.value.findItem(it) != null })

                // 5. Per-chunk and per-item non-cancellation HTTP errors are isolated from sibling requests.
                barrierMode = ""
                val isolatedBatch = session.fetchInventoryItems(listOf(failingBatchItem) + okSiblingBatchItems)
                val isolatedBatchIds = isolatedBatch.map { it.id }.toSet()
                assertTrue("Sibling batch items must still succeed", okSiblingBatchItems.all { it in isolatedBatchIds })
                val isolatedAis = session.fetchInventoryItems(listOf(failingAisItem) + okSiblingAisItems)
                val isolatedAisIds = isolatedAis.map { it.id }.toSet()
                assertFalse("Failing AISv3 item must be omitted", failingAisItem in isolatedAisIds)
                assertTrue("Sibling AISv3 items must still succeed", okSiblingAisItems.all { it in isolatedAisIds })

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `multi-chunk and AISv3 fallback fetchInventoryItems emit a single inventory state update`(): Unit = runBlocking {
        val batchItems = (0 until 180).map { idx -> UUID(0, 9400L + idx) }
        val aisItems = (0 until 20).map { idx -> UUID(0, 9600L + idx) }
        val allItems = batchItems + aisItems
        val aisItemSet = aisItems.toSet()

        val grid = MockGrid()
        grid.start().use {
            val baseHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    baseHttp,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "item-single-emit"),
                )
                val interceptHttp = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                        val aisMarker = "/ais-items/item/"
                        val markerIdx = url.indexOf(aisMarker)
                        if (markerIdx >= 0) {
                            val itemId = UUID.fromString(url.substring(markerIdx + aisMarker.length).substringBefore('?'))
                            val payload = mockLlsdItemMap(itemId, MockGrid.INV_ROOT, "AisEmit-$itemId")
                            return HttpResponse(200, Llsd.toXml(payload).toByteArray())
                        }
                        return baseHttp.get(url, headers, timeoutMs, maxResponseBytes)
                    }

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.endsWith("/seed")) {
                            val resp = baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                            val parsed = (Llsd.parseXml(resp.body) as? Map<*, *>).orEmpty()
                            val base = url.substringBefore("/seed")
                            val extended = HashMap<String, Any>()
                            for ((k, v) in parsed) {
                                if (k is String && v != null) extended[k] = v
                            }
                            extended["InventoryAPIv3"] = "$base/ais-items"
                            return HttpResponse(200, Llsd.toXml(extended).toByteArray())
                        }
                        if (url.endsWith("/fetch-item")) {
                            val requested = parseRequestedItemIds(body)
                            val itemsOut = requested.mapNotNull { id ->
                                if (id in aisItemSet) null else mockLlsdItemMap(id, MockGrid.INV_ROOT, "BatchEmit-$id")
                            }
                            return HttpResponse(200, Llsd.toXml(mapOf("items" to itemsOut)).toByteArray())
                        }
                        return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }

                val session = ViewerSession(interceptHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.capabilities.awaitState(timeoutMs = 5_000L, what = "item fetch capabilities") {
                    "FetchInventory2" in it && "InventoryAPIv3" in it
                }
                delay(100)

                val emissions = AtomicInteger(0)
                val collector = launch(Dispatchers.Unconfined) {
                    session.inventory.drop(1).collect { val _ = emissions.incrementAndGet() }
                }
                val fetched = session.fetchInventoryItems(allItems)
                collector.cancel()

                assertEquals("Multi-chunk + AISv3 fetchInventoryItems must commit in 1 _inventory emission", 1, emissions.get())
                assertEquals(allItems.size, fetched.size)
                assertTrue(allItems.all { session.inventory.value.findItem(it) != null })

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `parallel multi-chunk and AISv3 fallback fetchInventoryItems beat sequential 50ms RTT waterfall`(): Unit = runBlocking {
        val batchOnlyItems = (0 until 200).map { idx -> UUID(0, 9700L + idx) }
        val aisOnlyItems = (0 until 20).map { idx -> UUID(0, 9950L + idx) }
        val combinedBatchItems = (0 until 180).map { idx -> UUID(0, 10_000L + idx) }
        val combinedAisItems = (0 until 20).map { idx -> UUID(0, 10_200L + idx) }
        val aisSet = (aisOnlyItems + combinedAisItems).toSet()

        val grid = MockGrid()
        grid.start().use {
            val baseHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    baseHttp,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "item-rtt-bench"),
                )
                val rttMs = 50L
                val inFlight = AtomicInteger(0)
                val maxInFlight = AtomicInteger(0)
                val delayedHttp = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                        val aisMarker = "/ais-items/item/"
                        val markerIdx = url.indexOf(aisMarker)
                        if (markerIdx >= 0) {
                            val itemId = UUID.fromString(url.substring(markerIdx + aisMarker.length).substringBefore('?'))
                            val cur = inFlight.incrementAndGet()
                            val _ = maxInFlight.accumulateAndGet(cur, ::maxOf)
                            try {
                                delay(rttMs)
                                val payload = mockLlsdItemMap(itemId, MockGrid.INV_ROOT, "AisBench-$itemId")
                                return HttpResponse(200, Llsd.toXml(payload).toByteArray())
                            } finally {
                                val _ = inFlight.decrementAndGet()
                            }
                        }
                        return baseHttp.get(url, headers, timeoutMs, maxResponseBytes)
                    }

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.endsWith("/seed")) {
                            val resp = baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                            val parsed = (Llsd.parseXml(resp.body) as? Map<*, *>).orEmpty()
                            val base = url.substringBefore("/seed")
                            val extended = HashMap<String, Any>()
                            for ((k, v) in parsed) {
                                if (k is String && v != null) extended[k] = v
                            }
                            extended["InventoryAPIv3"] = "$base/ais-items"
                            return HttpResponse(200, Llsd.toXml(extended).toByteArray())
                        }
                        if (url.endsWith("/fetch-item")) {
                            val requested = parseRequestedItemIds(body)
                            val cur = inFlight.incrementAndGet()
                            val _ = maxInFlight.accumulateAndGet(cur, ::maxOf)
                            try {
                                delay(rttMs)
                                val itemsOut = requested.mapNotNull { id ->
                                    if (id in aisSet) null else mockLlsdItemMap(id, MockGrid.INV_ROOT, "BatchBench-$id")
                                }
                                return HttpResponse(200, Llsd.toXml(mapOf("items" to itemsOut)).toByteArray())
                            } finally {
                                val _ = inFlight.decrementAndGet()
                            }
                        }
                        return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }

                val session = ViewerSession(delayedHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.capabilities.awaitState(timeoutMs = 5_000L, what = "item fetch capabilities") {
                    "FetchInventory2" in it && "InventoryAPIv3" in it
                }

                // 1. 4 batch chunks (200 items) at 50 ms RTT: sequential >= 200 ms, 4-way parallel ~50 ms.
                maxInFlight.set(0)
                val batchStartNs = System.nanoTime()
                val batchFetched = session.fetchInventoryItems(batchOnlyItems)
                val batchElapsedMs = (System.nanoTime() - batchStartNs) / 1_000_000L
                assertEquals(batchOnlyItems.size, batchFetched.size)
                assertEquals(ViewerSession.INVENTORY_FETCH_CONCURRENCY, maxInFlight.get())
                assertTrue(
                    "Expected 4-chunk fetch at ${rttMs}ms RTT to beat sequential 200ms floor, took ${batchElapsedMs}ms",
                    batchElapsedMs < 180L,
                )

                // 2. 20 AISv3 fallback items at 50 ms RTT: sequential >= 1000 ms, 4-way parallel ~250 ms.
                maxInFlight.set(0)
                val aisStartNs = System.nanoTime()
                val aisFetched = session.fetchInventoryItems(aisOnlyItems)
                val aisElapsedMs = (System.nanoTime() - aisStartNs) / 1_000_000L
                assertEquals(aisOnlyItems.size, aisFetched.size)
                assertEquals(ViewerSession.INVENTORY_FETCH_CONCURRENCY, maxInFlight.get())
                assertTrue(
                    "Expected 20-item AISv3 fallback at ${rttMs}ms RTT to beat sequential 1000ms floor, took ${aisElapsedMs}ms",
                    aisElapsedMs < 600L,
                )

                // 3. Combined 200-item fetch with 20 AISv3 fallback items at 50 ms RTT: sequential >= 1200 ms, 4-way parallel ~300 ms.
                maxInFlight.set(0)
                val combinedStartNs = System.nanoTime()
                val combinedFetched = session.fetchInventoryItems(combinedBatchItems + combinedAisItems)
                val combinedElapsedMs = (System.nanoTime() - combinedStartNs) / 1_000_000L
                assertEquals(200, combinedFetched.size)
                assertEquals(ViewerSession.INVENTORY_FETCH_CONCURRENCY, maxInFlight.get())
                assertTrue(
                    "Expected combined 200-item fetch with 20 AISv3 fallbacks at ${rttMs}ms RTT to complete < 650ms, took ${combinedElapsedMs}ms",
                    combinedElapsedMs < 650L,
                )

                println("BENCH_ITEM_FETCH_50MS_RTT batch4=${batchElapsedMs}ms ais20=${aisElapsedMs}ms combined200=${combinedElapsedMs}ms")
                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `fetchInventoryItems shares one AisClient across concurrent AISv3 fallback workers for HTTP 429 backoff`(): Unit = runBlocking {
        val aisItems = (0 until 8).map { idx -> UUID(0, 10_400L + idx) }
        val grid = MockGrid()
        grid.start().use {
            val baseHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    baseHttp,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "item-ais-429-shared"),
                )
                val aisAttempts = AtomicInteger(0)
                val first429ReturnedAtNs = java.util.concurrent.atomic.AtomicLong(0L)
                val post429ArrivalDeltasMs = CopyOnWriteArrayList<Long>()
                val interceptHttp = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                        val aisMarker = "/ais-items/item/"
                        val markerIdx = url.indexOf(aisMarker)
                        if (markerIdx >= 0) {
                            val itemId = UUID.fromString(url.substring(markerIdx + aisMarker.length).substringBefore('?'))
                            val attempt = aisAttempts.incrementAndGet()
                            if (attempt == 1) {
                                first429ReturnedAtNs.set(System.nanoTime())
                                return HttpResponse(429, "Too Many Requests".toByteArray())
                            }
                            if (attempt > ViewerSession.INVENTORY_FETCH_CONCURRENCY) {
                                val t429 = first429ReturnedAtNs.get()
                                if (t429 > 0L) {
                                    post429ArrivalDeltasMs += (System.nanoTime() - t429) / 1_000_000L
                                }
                            }
                            val payload = mockLlsdItemMap(itemId, MockGrid.INV_ROOT, "Ais429-$itemId")
                            return HttpResponse(200, Llsd.toXml(payload).toByteArray())
                        }
                        return baseHttp.get(url, headers, timeoutMs, maxResponseBytes)
                    }

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.endsWith("/seed")) {
                            val resp = baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                            val parsed = (Llsd.parseXml(resp.body) as? Map<*, *>).orEmpty()
                            val base = url.substringBefore("/seed")
                            val extended = HashMap<String, Any>()
                            for ((k, v) in parsed) {
                                if (k is String && v != null) extended[k] = v
                            }
                            extended["InventoryAPIv3"] = "$base/ais-items"
                            return HttpResponse(200, Llsd.toXml(extended).toByteArray())
                        }
                        if (url.endsWith("/fetch-item")) {
                            return HttpResponse(200, Llsd.toXml(mapOf("items" to emptyList<Any>())).toByteArray())
                        }
                        return baseHttp.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }

                val session = ViewerSession(interceptHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.capabilities.awaitState(timeoutMs = 5_000L, what = "item fetch capabilities") {
                    "FetchInventory2" in it && "InventoryAPIv3" in it
                }

                val fetched = session.fetchInventoryItems(aisItems)
                assertEquals(aisItems.size, fetched.size)
                assertTrue("Expected subsequent workers after 429 to be recorded", post429ArrivalDeltasMs.isNotEmpty())
                // Shared AisClient DEFAULT_BASE_BACKOFF_MS is 250ms; workers queued behind the initial wave must wait for throttleUntilMs.
                assertTrue(
                    "Expected queued workers to honor shared AisClient 429 backoff (>= 180ms), observed deltas: $post429ArrivalDeltasMs",
                    post429ArrivalDeltasMs.all { it >= 180L },
                )

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }
}
