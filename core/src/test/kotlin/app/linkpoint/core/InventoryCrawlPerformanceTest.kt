package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

class InventoryCrawlPerformanceTest {

    private fun buildConnectedSession(
        sim: FakeSim,
        scope: CoroutineScope,
        rootId: UUID,
        skeleton: List<InventoryFolder>,
        onFetchBatch: (List<UUID>) -> Map<String, Any?>,
    ): ViewerSession {
        val seedUrl = "http://127.0.0.1/seed"
        val fetchCapUrl = "http://127.0.0.1/cap/FetchInventoryDescendents2"
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url == seedUrl) {
                    val caps = mapOf("FetchInventoryDescendents2" to fetchCapUrl)
                    return HttpResponse(200, Llsd.toXml(caps).toByteArray())
                }
                if (url == fetchCapUrl) {
                    val req = Llsd.parseXml(body) as? Map<*, *>
                    val reqFolders = (req?.get("folders") as? List<*>)
                        .orEmpty()
                        .mapNotNull { entry ->
                            val m = entry as? Map<*, *> ?: return@mapNotNull null
                            when (val raw = m["folder_id"]) {
                                is UUID -> raw
                                is String -> runCatching { UUID.fromString(raw) }.getOrNull()
                                else -> null
                            }
                        }
                    val resp = onFetchBatch(reqFolders)
                    return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }
                return HttpResponse(404, ByteArray(0))
            }
        }
        val login = LoginResult(
            agentId = sim.agent.toString(),
            sessionId = UUID.randomUUID().toString(),
            secureSessionId = "",
            circuitCode = 42,
            simIp = "127.0.0.1",
            simPort = sim.socket.localPort,
            seedCapability = seedUrl,
            firstName = "Crawl",
            lastName = "Tester",
            regionX = 256000,
            regionY = 256256,
            message = "",
            buddies = emptyList(),
            inventoryRootId = rootId.toString(),
            inventorySkeleton = skeleton,
            mfaHash = null,
            raw = emptyMap(),
        )
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        runBlocking {
            session.connect(login)
            val _ = session.capabilities.awaitState(timeoutMs = 5_000L, what = "FetchInventoryDescendents2 cap") {
                "FetchInventoryDescendents2" in it
            }
        }
        return session
    }

    @Test
    fun `startInventoryCrawl visits Received Items, Current Outfit, normal folders, and Trash in exact priority order including mid-crawl discoveries`(): Unit = runBlocking {
        val rootId = UUID(0, 1)
        val receivedId = UUID(0, 50)
        val cofId = UUID(0, 46)
        val trashId = UUID(0, 14)
        val trashChildInitialId = UUID(0, 141)
        val trashChildDiscoveredId = UUID(0, 142)
        val normalAlphaId = UUID(0, 201)
        val normalZetaId = UUID(0, 202)
        val normalMidDiscoveredId = UUID(0, 203)
        val normalBetaId = UUID(0, 204)

        val skeleton = listOf(
            InventoryFolder(rootId, UUID(0, 0), "My Inventory", typeDefault = 8, version = 1),
            InventoryFolder(trashId, rootId, "Trash", typeDefault = 14, version = 1),
            InventoryFolder(trashChildInitialId, trashId, "AAA Trashed Early Name", typeDefault = -1, version = 1),
            InventoryFolder(normalZetaId, rootId, "zeta Folder", typeDefault = -1, version = 1),
            InventoryFolder(normalBetaId, rootId, "Beta Folder", typeDefault = -1, version = 1),
            InventoryFolder(normalAlphaId, rootId, "alpha Folder", typeDefault = -1, version = 1),
            InventoryFolder(cofId, rootId, "Current Outfit", typeDefault = 46, version = 1),
            InventoryFolder(receivedId, rootId, "Received Items", typeDefault = 50, version = 1),
        )

        val initialChildrenByParent = skeleton
            .filter { it.parentId != null }
            .groupBy { it.parentId!! }

        val visitedOrder = CopyOnWriteArrayList<UUID>()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = buildConnectedSession(sim, scope, rootId, skeleton) { requestedIds ->
                    visitedOrder.addAll(requestedIds)
                    val folderRecords = requestedIds.map { fid ->
                        val baseCategories = initialChildrenByParent[fid].orEmpty().map { child ->
                            mapOf(
                                "category_id" to child.id,
                                "parent_id" to fid,
                                "name" to child.name,
                                "type_default" to child.typeDefault,
                                "version" to child.version,
                                "descendents" to -1,
                            )
                        }
                        val discoveredCategories = when (fid) {
                            normalAlphaId -> listOf(
                                mapOf(
                                    "category_id" to normalMidDiscoveredId,
                                    "parent_id" to normalAlphaId,
                                    "name" to "aardvark Mid-Crawl",
                                    "type_default" to -1,
                                    "version" to 1,
                                    "descendents" to 0,
                                ),
                            )

                            trashId -> listOf(
                                mapOf(
                                    "category_id" to trashChildDiscoveredId,
                                    "parent_id" to trashId,
                                    "name" to "aaa Trashed Mid-Crawl",
                                    "type_default" to -1,
                                    "version" to 1,
                                    "descendents" to 0,
                                ),
                            )

                            else -> emptyList()
                        }
                        val allCategories = baseCategories + discoveredCategories
                        mapOf(
                            "folder_id" to fid,
                            "version" to 1,
                            "descendents" to allCategories.size,
                            "categories" to allCategories,
                            "items" to emptyList<Any>(),
                        )
                    }
                    mapOf("folders" to folderRecords)
                }

                // Batch size 1, concurrency 1 so exact single-folder visit order is deterministic.
                session.startInventoryCrawl(batchSize = 1, maxConcurrentBatches = 1, batchDelayMs = 0L)

                val deadline = System.currentTimeMillis() + 5_000L
                while (
                    (session.inventoryCrawlProgress.value.isCrawling || visitedOrder.size < 10) &&
                    System.currentTimeMillis() < deadline
                ) {
                    delay(10)
                }

                // Expected exact priority order:
                // 0: Received Items (typeDefault == 50)
                // 1: Current Outfit (typeDefault == 46)
                // 2: Normal folders case-insensitively:
                //    "alpha Folder" -> discovers "aardvark Mid-Crawl" (normal, priority 2) -> visited next!
                //    then "Beta Folder", "My Inventory", "zeta Folder"
                // 3: Trash (typeDefault == 14) and Trash children case-insensitively:
                //    "AAA Trashed Early Name", "Trash" -> discovers "aaa Trashed Mid-Crawl" -> visited last!
                assertEquals(
                    listOf(
                        receivedId,
                        cofId,
                        normalAlphaId,
                        normalMidDiscoveredId,
                        normalBetaId,
                        rootId,
                        normalZetaId,
                        trashChildInitialId,
                        trashId,
                        trashChildDiscoveredId,
                    ),
                    visitedOrder.toList(),
                )

                val inv = session.inventory.value
                assertTrue(normalMidDiscoveredId in inv.loaded)
                assertTrue(trashChildDiscoveredId in inv.loaded)
                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `5000-folder and 50000-item crawl and applyFetchedInventoryFolders benchmark stays fast and coalesces wave emissions`(): Unit = runBlocking {
        val folderCount = 5_000
        val itemsPerFolder = 10 // 5,000 * 10 = 50,000 items
        val rootId = UUID(0, 1)
        val trashId = UUID(0, 14)
        val cofId = UUID(0, 46)
        val receivedId = UUID(0, 50)

        val skeleton = ArrayList<InventoryFolder>(folderCount)
        skeleton.add(InventoryFolder(rootId, UUID(0, 0), "My Inventory", typeDefault = 8, version = 1))
        skeleton.add(InventoryFolder(receivedId, rootId, "Received Items", typeDefault = 50, version = 1))
        skeleton.add(InventoryFolder(cofId, rootId, "Current Outfit", typeDefault = 46, version = 1))
        skeleton.add(InventoryFolder(trashId, rootId, "Trash", typeDefault = 14, version = 1))

        val allFolderIds = ArrayList<UUID>(folderCount)
        allFolderIds.add(rootId)
        allFolderIds.add(receivedId)
        allFolderIds.add(cofId)
        allFolderIds.add(trashId)

        for (i in 4 until folderCount) {
            val fid = UUID(100, i.toLong())
            val parentId = if (i % 50 == 0) trashId else rootId
            skeleton.add(InventoryFolder(fid, parentId, "Folder_%04d".format(folderCount - i), typeDefault = -1, version = 1))
            allFolderIds.add(fid)
        }

        val childrenByParent = skeleton
            .filter { it.parentId != null }
            .groupBy { it.parentId!! }

        // Benchmark 1: Direct applyFetchedInventoryBatchForTest across 5,000 folders and 50,000 items
        // (simulating 313 wave commits of 16 folders x 10 items = 160 items each).
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = buildConnectedSession(sim, scope, rootId, skeleton) { requestedIds ->
                    val records = requestedIds.map { fid ->
                        mapOf(
                            "folder_id" to fid,
                            "version" to 1,
                            "descendents" to 0,
                            "categories" to emptyList<Any>(),
                            "items" to emptyList<Any>(),
                        )
                    }
                    mapOf("folders" to records)
                }

                // Pre-build 50,000 items grouped by folder so the benchmark isolates merge & lock time.
                val prebuiltWaves = ArrayList<Pair<List<InventoryFolder>, Map<UUID, List<InventoryItem>>>>()
                var itemSeq = 1L
                for (waveStart in 0 until folderCount step 16) {
                    val waveEnd = minOf(waveStart + 16, folderCount)
                    val waveMap = LinkedHashMap<UUID, List<InventoryItem>>(waveEnd - waveStart)
                    val waveChildren = ArrayList<InventoryFolder>()
                    for (idx in waveStart until waveEnd) {
                        val fid = allFolderIds[idx]
                        waveChildren.addAll(childrenByParent[fid].orEmpty())
                        val list = ArrayList<InventoryItem>(itemsPerFolder)
                        for (k in 0 until itemsPerFolder) {
                            list.add(
                                InventoryItem(
                                    id = UUID(200, itemSeq),
                                    parentId = fid,
                                    name = "Item_$itemSeq",
                                    assetType = 6,
                                    invType = 6,
                                    description = "",
                                    assetId = UUID(201, itemSeq),
                                    creationDate = 1_700_000_000 + (itemSeq % 10_000).toInt(),
                                ),
                            )
                            itemSeq++
                        }
                        waveMap[fid] = list
                    }
                    prebuiltWaves.add(waveChildren to waveMap)
                }

                val mergeElapsedNs = measureNanoTime {
                    for ((waveChildren, waveMap) in prebuiltWaves) {
                        session.applyFetchedInventoryBatchForTest(
                            folderUpdates = waveChildren,
                            newItems = waveMap,
                            refreshedParents = waveMap.keys,
                        )
                    }
                }
                val mergeElapsedMs = mergeElapsedNs / 1_000_000.0
                assertEquals(folderCount, session.inventory.value.folders.size)
                assertEquals(folderCount, session.inventory.value.loaded.size)
                assertEquals(folderCount * itemsPerFolder, session.inventory.value.totalLoadedItemCount())
                assertTrue(
                    "Expected 5,000-folder / 50,000-item applyFetchedInventoryFolders merges to complete under 4,000 ms, took %.2f ms".format(mergeElapsedMs),
                    mergeElapsedMs < 4_000.0,
                )

                session.logout()
            } finally {
                scope.cancel()
            }
        }

        // Benchmark 2: Full startInventoryCrawl over 5,000 folders with maxConcurrentBatches = 2,
        // verifying incremental PriorityQueue speed and wave emission coalescing (1 _inventory emission per wave).
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val batchPostCount = AtomicInteger(0)
                val session = buildConnectedSession(sim, scope, rootId, skeleton) { requestedIds ->
                    batchPostCount.incrementAndGet()
                    val records = requestedIds.map { fid ->
                        val cats = childrenByParent[fid].orEmpty().map { child ->
                            mapOf(
                                "category_id" to child.id,
                                "parent_id" to fid,
                                "name" to child.name,
                                "type_default" to child.typeDefault,
                                "version" to child.version,
                                "descendents" to -1,
                            )
                        }
                        mapOf(
                            "folder_id" to fid,
                            "version" to 1,
                            "descendents" to cats.size,
                            "categories" to cats,
                            "items" to emptyList<Any>(),
                        )
                    }
                    mapOf("folders" to records)
                }

                val inventoryEmissions = AtomicInteger(0)
                val collectorJob = scope.launch(Dispatchers.Unconfined) {
                    session.inventory.collect {
                        inventoryEmissions.incrementAndGet()
                    }
                }
                // Subtract the initial StateFlow replay emission.
                val baselineEmissions = inventoryEmissions.get()

                val crawlElapsedNs = measureNanoTime {
                    session.startInventoryCrawl(batchSize = 8, maxConcurrentBatches = 2, batchDelayMs = 0L)
                    val deadline = System.currentTimeMillis() + 20_000L
                    while (
                        (session.inventoryCrawlProgress.value.isCrawling || session.inventory.value.loaded.size < folderCount) &&
                        System.currentTimeMillis() < deadline
                    ) {
                        delay(5)
                    }
                }
                collectorJob.cancel()

                val crawlElapsedMs = crawlElapsedNs / 1_000_000.0
                val netEmissions = inventoryEmissions.get() - baselineEmissions
                val expectedWaves = (folderCount + 15) / 16 // 313 waves
                val posts = batchPostCount.get()

                assertEquals(folderCount, session.inventory.value.loaded.size)
                assertEquals("Expected 625 batch POSTs for 5,000 folders at batchSize=8", 625, posts)
                assertTrue(
                    "Expected coalesced wave commits (~$expectedWaves emissions, well below $posts batch POSTs), got $netEmissions",
                    netEmissions <= expectedWaves + 2,
                )
                assertTrue(
                    "Expected 5,000-folder crawl loop to complete under 10,000 ms, took %.2f ms".format(crawlElapsedMs),
                    crawlElapsedMs < 10_000.0,
                )

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `resolveItem, linkTargetId, isItemInTrash, isFolderInTrash, and totalLoadedItemCount use O(1) fast paths on 5000 folders and 50000 items`() {
        val rootId = UUID(0, 1)
        val trashId = UUID(0, 14)
        val folders = LinkedHashMap<UUID, InventoryFolder>(5_010)
        val items = LinkedHashMap<UUID, List<InventoryItem>>(5_010)
        folders[rootId] = InventoryFolder(rootId, UUID(0, 0), "My Inventory", typeDefault = 8, version = 1)
        folders[trashId] = InventoryFolder(trashId, rootId, "Trash", typeDefault = 14, version = 1)

        // Build a 10-level deep Trash chain and 4,990 normal folders with 50,000 direct items.
        var lastTrash = trashId
        val trashFolders = ArrayList<UUID>()
        for (d in 0 until 10) {
            val tid = UUID(14, d.toLong() + 1)
            folders[tid] = InventoryFolder(tid, lastTrash, "TrashSub_$d", typeDefault = -1, version = 1)
            trashFolders.add(tid)
            lastTrash = tid
        }

        val allItems = ArrayList<InventoryItem>(50_000)
        var seq = 0L
        for (f in 0 until 4_988) {
            val fid = UUID(30, f.toLong())
            val parent = if (f % 100 == 0) lastTrash else rootId
            folders[fid] = InventoryFolder(fid, parent, "F_$f", typeDefault = -1, version = 1)
            val list = ArrayList<InventoryItem>(10)
            for (k in 0 until 10) {
                val item = InventoryItem(
                    id = UUID(40, seq),
                    parentId = fid,
                    name = "Item_$seq",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID(41, seq),
                    flags = WearableType.SHIRT.code,
                )
                list.add(item)
                allItems.add(item)
                seq++
            }
            items[fid] = list
        }

        val inv = InventoryState(rootId = rootId, folders = folders, items = items, loaded = folders.keys)

        // Verify correctness for Trash root vs Trash descendants.
        assertFalse("Trash root itself is not 'inside' Trash", inv.isFolderInTrash(trashId))
        assertTrue("Deep Trash descendant must be in Trash", inv.isFolderInTrash(lastTrash))
        assertTrue("Item inside Trash descendant must be in Trash", inv.isItemInTrash(allItems.first()))
        assertFalse("Item in normal folder must not be in Trash", inv.isItemInTrash(allItems[10]))

        // Verify totalLoadedItemCount caches on first call and returns identical count.
        assertEquals(allItems.size, inv.totalLoadedItemCount())
        val cachedCountNs = measureNanoTime {
            repeat(1_000) {
                assertEquals(allItems.size, inv.totalLoadedItemCount())
            }
        }
        assertTrue(
            "Expected 1,000 cached totalLoadedItemCount() calls to take < 50 ms, took %.2f ms".format(cachedCountNs / 1_000_000.0),
            cachedCountNs < 50_000_000L,
        )

        // Measure 50,000 resolveItem + linkTargetId + isItemInTrash calls; without fast paths and
        // lazy trashSubtreeIds, allocating 150,000 HashSets and walking parent chains would be much slower.
        val scanNs = measureNanoTime {
            var trashedCount = 0
            for (item in allItems) {
                val resolved = inv.resolveItem(item)
                assertEquals(item.id, inv.linkTargetId(item))
                assertEquals(5, inv.effectiveAssetTypeForResolved(resolved))
                if (inv.isItemInTrash(item)) trashedCount++
            }
            assertTrue(trashedCount > 0)
        }
        val scanMs = scanNs / 1_000_000.0
        assertTrue(
            "Expected 50k resolveItem/linkTargetId/isItemInTrash calls to complete under 250 ms, took %.2f ms".format(scanMs),
            scanMs < 250.0,
        )
    }
}
