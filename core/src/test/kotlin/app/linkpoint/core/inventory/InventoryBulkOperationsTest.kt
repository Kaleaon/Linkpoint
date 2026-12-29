package app.linkpoint.core.inventory

import app.linkpoint.core.FakeSim
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.awaitStateValue
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.ImDialog
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class InventoryBulkOperationsTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val notecardsId = UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-00000000000e")
    private val destFolderId = UUID.fromString("00000000-0000-4000-8000-000000000099")
    private val parentFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000aa")
    private val childFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000bb")
    private val siblingFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000cc")
    private val trashedParentId = UUID.fromString("00000000-0000-4000-8000-0000000000dd")
    private val trashedChildId = UUID.fromString("00000000-0000-4000-8000-0000000000ee")

    private val parentCopyItemId = UUID.fromString("10000000-0000-4000-8000-000000000001")
    private val childNoCopyItemId = UUID.fromString("10000000-0000-4000-8000-000000000002")
    private val siblingItemId = UUID.fromString("10000000-0000-4000-8000-000000000003")
    private val trashedItemId = UUID.fromString("10000000-0000-4000-8000-000000000004")
    private val trashedChildItemId = UUID.fromString("10000000-0000-4000-8000-000000000005")

    private val recipientId = UUID.fromString("22222222-3333-4444-5555-666666666666")

    private fun skeletonFolders() = listOf(
        InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
        InventoryFolder(notecardsId, rootId, "Notecards", 7, 1),
        InventoryFolder(trashId, rootId, "Trash", 14, 1),
        InventoryFolder(destFolderId, rootId, "Archive", -1, 1),
        InventoryFolder(parentFolderId, rootId, "Projects", -1, 1),
        InventoryFolder(childFolderId, parentFolderId, "Drafts", -1, 1),
        InventoryFolder(siblingFolderId, rootId, "Reference", -1, 1),
        InventoryFolder(trashedParentId, trashId, "Old Projects", -1, 1),
        InventoryFolder(trashedChildId, trashedParentId, "Old Drafts", -1, 1),
    )

    private fun buildLogin(sim: FakeSim, seedUrl: String) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedUrl,
        firstName = "Bulk",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = skeletonFolders(),
        mfaHash = null,
        raw = emptyMap(),
    )

    private data class RecordedHttpCall(val method: String, val url: String, val body: String?)

    private fun buildTestHttp(calls: MutableList<RecordedHttpCall>): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs)

        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs)

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            contentType: String?,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8))
            return when {
                url == "http://sim.test/seed" -> {
                    val caps = mapOf(
                        "FetchInventoryDescendents2" to "http://sim.test/inv",
                        "InventoryAPIv3" to "http://sim.test/ais",
                    )
                    HttpResponse(200, Llsd.toXml(caps).toByteArray())
                }

                url == "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = when (folderId) {
                        parentFolderId -> listOf(
                            mapOf(
                                "item_id" to parentCopyItemId,
                                "parent_id" to parentFolderId,
                                "name" to "Design Doc",
                                "type" to 7,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf(
                                    "owner_mask" to (InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER).toInt(),
                                ),
                            ),
                        )

                        childFolderId -> listOf(
                            mapOf(
                                "item_id" to childNoCopyItemId,
                                "parent_id" to childFolderId,
                                "name" to "Unique Key",
                                "type" to 7,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf(
                                    "owner_mask" to InventoryPermissions.PERM_TRANSFER.toInt(),
                                ),
                            ),
                        )

                        siblingFolderId -> listOf(
                            mapOf(
                                "item_id" to siblingItemId,
                                "parent_id" to siblingFolderId,
                                "name" to "Loose Note",
                                "type" to 7,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf(
                                    "owner_mask" to (InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER).toInt(),
                                ),
                            ),
                        )

                        trashId -> listOf(
                            mapOf(
                                "item_id" to trashedItemId,
                                "parent_id" to trashId,
                                "name" to "Discarded Note",
                                "type" to 7,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf(
                                    "owner_mask" to (InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER).toInt(),
                                ),
                            ),
                        )

                        trashedChildId -> listOf(
                            mapOf(
                                "item_id" to trashedChildItemId,
                                "parent_id" to trashedChildId,
                                "name" to "Nested Trash Note",
                                "type" to 7,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf(
                                    "owner_mask" to (InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER).toInt(),
                                ),
                            ),
                        )

                        else -> emptyList()
                    }
                    val categories = skeletonFolders()
                        .filter { it.parentId == folderId }
                        .map {
                            mapOf(
                                "category_id" to it.id,
                                "parent_id" to folderId,
                                "name" to it.name,
                                "type_default" to it.typeDefault,
                                "version" to it.version,
                            )
                        }
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to folderId,
                                "owner_id" to UUID.randomUUID(),
                                "version" to 1,
                                "descendents" to categories.size + items.size,
                                "categories" to categories,
                                "items" to items,
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                url.startsWith("http://sim.test/ais/") -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
    }

    @Test
    fun pruneSelectedDescendantsDropsCoveredFoldersAndItemsWhilePreservingSiblingsAndUnknowns() {
        val folders = skeletonFolders().associateBy { it.id }
        val parentItem = InventoryItem(parentCopyItemId, parentFolderId, "Parent Note", 7, 7, "", UUID.randomUUID())
        val childItem = InventoryItem(childNoCopyItemId, childFolderId, "Child Note", 7, 7, "", UUID.randomUUID())
        val siblingItem = InventoryItem(siblingItemId, siblingFolderId, "Sibling Note", 7, 7, "", UUID.randomUUID())
        val unknownFolderId = UUID.fromString("99999999-0000-4000-8000-000000000001")
        val unknownItemId = UUID.fromString("99999999-0000-4000-8000-000000000002")

        val state = InventoryState(
            rootId = rootId,
            folders = folders,
            items = mapOf(
                parentFolderId to listOf(parentItem),
                childFolderId to listOf(childItem),
                siblingFolderId to listOf(siblingItem),
            ),
        )

        val (prunedFolders, prunedItems) = state.pruneSelectedDescendants(
            folderIds = listOf(childFolderId, parentFolderId, parentFolderId, unknownFolderId),
            itemIds = listOf(parentCopyItemId, childNoCopyItemId, siblingItemId, siblingItemId, unknownItemId),
        )

        assertEquals(listOf(parentFolderId, unknownFolderId), prunedFolders)
        assertEquals(listOf(siblingItemId, unknownItemId), prunedItems)
    }

    @Test
    fun pruneSelectedDescendantsIsCycleSafe() {
        val cycleA = UUID.fromString("88888888-0000-4000-8000-000000000001")
        val cycleB = UUID.fromString("88888888-0000-4000-8000-000000000002")
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                cycleA to InventoryFolder(cycleA, cycleB, "A", -1, 1),
                cycleB to InventoryFolder(cycleB, cycleA, "B", -1, 1),
            ),
        )
        val (prunedFolders, prunedItems) = state.pruneSelectedDescendants(listOf(cycleA), emptyList())
        assertEquals(listOf(cycleA), prunedFolders)
        assertTrue(prunedItems.isEmpty())

        val (cyclePairFolders, cyclePairItems) = state.pruneSelectedDescendants(listOf(cycleA, cycleB), emptyList())
        assertEquals(listOf(cycleB), cyclePairFolders)
        assertTrue(cyclePairItems.isEmpty())
    }

    @Test
    fun bulkMoveAndTrashPruneDescendantsAndKeepNestedHierarchyIntact(): Unit = runBlocking {
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = buildTestHttp(calls),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                session.fetchInventoryFolder(parentFolderId)
                session.fetchInventoryFolder(childFolderId)
                calls.clear()

                val progressEvents = mutableListOf<Pair<Int, Int>>()
                val moveResult = session.moveInventoryTargetsBulkAsync(
                    folderIds = listOf(parentFolderId, childFolderId),
                    itemIds = listOf(parentCopyItemId, childNoCopyItemId),
                    destinationFolderId = destFolderId,
                    onProgress = { done, total -> progressEvents += done to total },
                )

                assertTrue("move failed: ${moveResult.errors}", moveResult.allSucceeded)
                assertEquals(1, moveResult.succeeded)
                assertEquals(listOf(1 to 1), progressEvents)
                val aisMoves = calls.filter { it.url.startsWith("http://sim.test/ais/") }
                assertEquals("Only the top-level ancestor folder should be moved", 1, aisMoves.size)
                assertEquals(destFolderId, session.inventory.value.folders[parentFolderId]?.parentId)
                assertEquals(parentFolderId, session.inventory.value.folders[childFolderId]?.parentId)
                assertEquals(childFolderId, session.inventory.value.findItem(childNoCopyItemId)?.parentId)

                calls.clear()
                val trashResult = session.trashInventoryTargetsBulkAsync(
                    folderIds = listOf(parentFolderId, childFolderId),
                    itemIds = listOf(parentCopyItemId, childNoCopyItemId),
                )
                assertTrue(trashResult.allSucceeded)
                assertEquals(1, trashResult.succeeded)
                assertEquals(1, calls.count { it.url.startsWith("http://sim.test/ais/") })
                assertEquals(trashId, session.inventory.value.folders[parentFolderId]?.parentId)
                assertEquals(parentFolderId, session.inventory.value.folders[childFolderId]?.parentId)
                assertEquals(childFolderId, session.inventory.value.findItem(childNoCopyItemId)?.parentId)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun bulkRestoreAndPermanentDeletePruneDescendantsAndUpdateLocalState(): Unit = runBlocking {
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = buildTestHttp(calls),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                session.fetchInventoryFolder(trashId)
                session.fetchInventoryFolder(trashedChildId)
                calls.clear()

                val restoreResult = session.restoreInventoryTargetsBulkAsync(
                    folderIds = listOf(trashedParentId, trashedChildId),
                    itemIds = listOf(trashedChildItemId, trashedItemId),
                )
                assertTrue("restore failed: ${restoreResult.errors}", restoreResult.allSucceeded)
                assertEquals(2, restoreResult.succeeded)
                assertEquals(rootId, session.inventory.value.folders[trashedParentId]?.parentId)
                assertEquals(trashedParentId, session.inventory.value.folders[trashedChildId]?.parentId)
                assertEquals(notecardsId, session.inventory.value.findItem(trashedItemId)?.parentId)
                assertEquals(trashedChildId, session.inventory.value.findItem(trashedChildItemId)?.parentId)

                calls.clear()
                val deleteResult = session.deleteInventoryTargetsPermanentlyBulkAsync(
                    folderIds = listOf(trashedParentId, trashedChildId),
                    itemIds = listOf(trashedChildItemId, trashedItemId),
                )
                assertTrue(deleteResult.allSucceeded)
                assertEquals(2, deleteResult.succeeded)
                assertEquals(2, calls.count { it.method == "DELETE" && it.url.startsWith("http://sim.test/ais/") })
                assertNull(session.inventory.value.folders[trashedParentId])
                assertNull(session.inventory.value.folders[trashedChildId])
                assertNull(session.inventory.value.findItem(trashedChildItemId))
                assertNull(session.inventory.value.findItem(trashedItemId))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun shareItemAndFolderRejectSelfOrTrashAndRemoveNoCopyItemsLocally(): Unit = runBlocking {
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = buildTestHttp(calls),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                session.fetchInventoryFolder(parentFolderId)
                session.fetchInventoryFolder(childFolderId)
                session.fetchInventoryFolder(trashId)

                // Reject self-recipient and trashed item/folder
                val _ = assertThrows(IllegalArgumentException::class.java) {
                    val _ = session.shareInventoryItem(parentCopyItemId, sim.agent, "Self")
                }
                val _ = assertThrows(IllegalArgumentException::class.java) {
                    val _ = session.shareInventoryItem(trashedItemId, recipientId, "Friend")
                }
                val _ = assertThrows(IllegalArgumentException::class.java) {
                    val _ = session.shareInventoryFolder(parentFolderId, sim.agent, "Self")
                }
                val _ = assertThrows(IllegalArgumentException::class.java) {
                    val _ = session.shareInventoryFolder(trashedParentId, recipientId, "Friend")
                }

                // Bulk share of parent folder + descendants only sends one offer for parentFolderId
                // and removes the no-copy item in childFolderId while keeping the copyable item in parentFolderId.
                assertNotNull(session.inventory.value.findItem(childNoCopyItemId))
                assertNotNull(session.inventory.value.findItem(parentCopyItemId))

                val shareResult = session.shareInventoryTargetsBulkAsync(
                    folderIds = listOf(parentFolderId, childFolderId),
                    itemIds = listOf(parentCopyItemId, childNoCopyItemId),
                    recipientId = recipientId,
                    recipientName = "Friend",
                )
                assertTrue("share failed: ${shareResult.errors}", shareResult.allSucceeded)
                assertEquals(1, shareResult.succeeded)
                assertNull("No-copy descendant must be removed from local inventory", session.inventory.value.findItem(childNoCopyItemId))
                assertNotNull("Copyable descendant must remain in local inventory", session.inventory.value.findItem(parentCopyItemId))

                val offers = sim.awaitState(what = "INVENTORY_OFFERED IM") { s ->
                    val matched = s.packets.filter { (msgId, pktBody) ->
                        if (msgId != Msg.ImprovedInstantMessage) return@filter false
                        val r = WireReader(pktBody)
                        r.uuid()
                        r.uuid() // AgentData
                        r.bool() // fromGroup
                        val toId = r.uuid()
                        r.u32()
                        r.uuid()
                        r.vec3()
                        r.u8()
                        val dialog = r.u8()
                        toId == recipientId && dialog == ImDialog.INVENTORY_OFFERED
                    }
                    if (matched.isNotEmpty()) matched else null
                }
                assertEquals(1, offers.size)
                val r = WireReader(offers.single().second)
                r.uuid()
                r.uuid()
                r.bool()
                r.uuid()
                r.u32()
                r.uuid()
                r.vec3()
                r.u8()
                r.u8()
                r.uuid()
                r.u32()
                r.str1() // fromName
                assertEquals("Projects", r.str2())
                val parsedBucket = Messages.parseInventoryOfferBucket(r.bin2())
                assertEquals(8, parsedBucket.assetType)
                assertEquals(parentFolderId, parsedBucket.objectId)

                // Direct share of a single no-copy item removes it immediately
                session.fetchInventoryFolder(childFolderId, force = true)
                assertNotNull(session.inventory.value.findItem(childNoCopyItemId))
                val _ = session.shareInventoryItem(childNoCopyItemId, recipientId, "Friend")
                assertNull("Shared no-copy item must be removed from local inventory", session.inventory.value.findItem(childNoCopyItemId))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun shareInventoryFolderRejectsLinksAndNonTransferableDescendantsWithoutSendingOffer(): Unit = runBlocking {
        val linkParentId = UUID.fromString("00000000-0000-4000-8000-0000000000f1")
        val linkChildId = UUID.fromString("00000000-0000-4000-8000-0000000000f2")
        val noTransferParentId = UUID.fromString("00000000-0000-4000-8000-0000000000f3")
        val noTransferChildId = UUID.fromString("00000000-0000-4000-8000-0000000000f4")
        val linkItemId = UUID.fromString("10000000-0000-4000-8000-0000000000f1")
        val noTransferNoCopyItemId = UUID.fromString("10000000-0000-4000-8000-0000000000f2")

        val extraFolders = skeletonFolders() + listOf(
            InventoryFolder(linkParentId, rootId, "With Link", -1, 1),
            InventoryFolder(linkChildId, linkParentId, "Link Sub", -1, 1),
            InventoryFolder(noTransferParentId, rootId, "With NoTrans", -1, 1),
            InventoryFolder(noTransferChildId, noTransferParentId, "NoTrans Sub", -1, 1),
        )

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs)

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = when (folderId) {
                        linkChildId -> listOf(
                            mapOf(
                                "item_id" to linkItemId,
                                "parent_id" to linkChildId,
                                "name" to "Shortcut",
                                "type" to 24,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to parentCopyItemId,
                                "permissions" to mapOf(
                                    "owner_mask" to InventoryPermissions.PERM_TRANSFER.toInt(),
                                ),
                            ),
                        )

                        noTransferChildId -> listOf(
                            mapOf(
                                "item_id" to noTransferNoCopyItemId,
                                "parent_id" to noTransferChildId,
                                "name" to "Locked Trophy",
                                "type" to 7,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf(
                                    "owner_mask" to 0,
                                ),
                            ),
                        )

                        else -> emptyList()
                    }
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to folderId,
                                "owner_id" to UUID.randomUUID(),
                                "version" to 1,
                                "descendents" to items.size,
                                "categories" to emptyList<Map<String, Any>>(),
                                "items" to items,
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed").copy(inventorySkeleton = extraFolders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") {
                    it["FetchInventoryDescendents2"]
                }
                session.fetchInventoryFolder(linkChildId)
                session.fetchInventoryFolder(noTransferChildId)

                val _ = assertThrows(IllegalArgumentException::class.java) {
                    val _ = session.shareInventoryFolder(linkParentId, recipientId, "Friend")
                }
                val _ = assertThrows(IllegalArgumentException::class.java) {
                    val _ = session.shareInventoryFolder(noTransferParentId, recipientId, "Friend")
                }

                // Wait briefly to ensure no UDP offer packet was sent.
                delay(100)
                val offerCount = sim.packets.count { (msgId, pktBody) ->
                    if (msgId != Msg.ImprovedInstantMessage) return@count false
                    val r = WireReader(pktBody)
                    r.uuid()
                    r.uuid()
                    r.bool()
                    val toId = r.uuid()
                    r.u32()
                    r.uuid()
                    r.vec3()
                    r.u8()
                    val dialog = r.u8()
                    toId == recipientId && dialog == ImDialog.INVENTORY_OFFERED
                }
                assertEquals(0, offerCount)
                assertNotNull(session.inventory.value.findItem(linkItemId))
                assertNotNull(session.inventory.value.findItem(noTransferNoCopyItemId))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun shareInventoryFolderRejectsUnloadedSubtreeWithoutSendingOffer(): Unit = runBlocking {
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = buildTestHttp(calls),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") {
                    it["FetchInventoryDescendents2"]
                }
                // Load only the parent folder, leaving childFolderId unloaded.
                session.fetchInventoryFolder(parentFolderId)
                assertTrue(parentFolderId in session.inventory.value.loaded)
                assertFalse(childFolderId in session.inventory.value.loaded)

                val _ = assertThrows(IllegalStateException::class.java) {
                    val _ = session.shareInventoryFolder(parentFolderId, recipientId, "Friend")
                }

                delay(100)
                val offerCount = countInventoryOffersTo(sim, recipientId)
                assertEquals(0, offerCount)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun fetchInventorySubtreeAsyncIterativelyLoadsNestedAndNewlyDiscoveredSubfolders(): Unit = runBlocking {
        val topId = UUID.fromString("00000000-0000-4000-8000-0000000001a1")
        val midId = UUID.fromString("00000000-0000-4000-8000-0000000001a2")
        val discoveredLeafId = UUID.fromString("00000000-0000-4000-8000-0000000001a3")
        val leafItemId = UUID.fromString("10000000-0000-4000-8000-0000000001a3")
        val fetchedOrder = CopyOnWriteArrayList<UUID>()

        val extraFolders = skeletonFolders() + listOf(
            InventoryFolder(topId, rootId, "Top", -1, 1),
            InventoryFolder(midId, topId, "Middle", -1, 1),
        )

        val http = buildSubtreeHttp(
            knownFolders = extraFolders,
            onFolderRequest = { folderId ->
                fetchedOrder.add(folderId)
                when (folderId) {
                    midId -> Pair(
                        listOf(
                            mapOf(
                                "category_id" to discoveredLeafId,
                                "parent_id" to midId,
                                "name" to "Discovered Leaf",
                                "type_default" to -1,
                                "version" to 1,
                            ),
                        ),
                        emptyList(),
                    )

                    discoveredLeafId -> Pair(
                        emptyList(),
                        listOf(
                            mapOf(
                                "item_id" to leafItemId,
                                "parent_id" to discoveredLeafId,
                                "name" to "Deep Item",
                                "type" to 7,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf(
                                    "owner_mask" to (InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER).toInt(),
                                ),
                            ),
                        ),
                    )

                    else -> Pair(emptyList(), emptyList())
                }
            },
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed").copy(inventorySkeleton = extraFolders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") {
                    it["FetchInventoryDescendents2"]
                }

                session.fetchInventorySubtreeAsync(topId)

                val loaded = session.inventory.value.loaded
                assertTrue(topId in loaded)
                assertTrue(midId in loaded)
                assertTrue(discoveredLeafId in loaded)
                assertNotNull(session.inventory.value.findItem(leafItemId))
                assertTrue(fetchedOrder.containsAll(listOf(topId, midId, discoveredLeafId)))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun shareInventoryFolderAsyncLoadsUnloadedSubtreeValidatesAndFailsClosed(): Unit = runBlocking {
        val linkParentId = UUID.fromString("00000000-0000-4000-8000-0000000002a1")
        val linkChildId = UUID.fromString("00000000-0000-4000-8000-0000000002a2")
        val noTransParentId = UUID.fromString("00000000-0000-4000-8000-0000000002b1")
        val noTransChildId = UUID.fromString("00000000-0000-4000-8000-0000000002b2")
        val failingParentId = UUID.fromString("00000000-0000-4000-8000-0000000002c1")
        val failingChildId = UUID.fromString("00000000-0000-4000-8000-0000000002c2")
        val validParentId = UUID.fromString("00000000-0000-4000-8000-0000000002d1")
        val validChildId = UUID.fromString("00000000-0000-4000-8000-0000000002d2")

        val linkItemId = UUID.fromString("10000000-0000-4000-8000-0000000002a2")
        val noTransItemId = UUID.fromString("10000000-0000-4000-8000-0000000002b2")
        val validNoCopyItemId = UUID.fromString("10000000-0000-4000-8000-0000000002d2")

        val extraFolders = skeletonFolders() + listOf(
            InventoryFolder(linkParentId, rootId, "Unloaded Link Parent", -1, 1),
            InventoryFolder(linkChildId, linkParentId, "Unloaded Link Child", -1, 1),
            InventoryFolder(noTransParentId, rootId, "Unloaded NoTrans Parent", -1, 1),
            InventoryFolder(noTransChildId, noTransParentId, "Unloaded NoTrans Child", -1, 1),
            InventoryFolder(failingParentId, rootId, "Failing Parent", -1, 1),
            InventoryFolder(failingChildId, failingParentId, "Failing Child", -1, 1),
            InventoryFolder(validParentId, rootId, "Valid Parent", -1, 1),
            InventoryFolder(validChildId, validParentId, "Valid Child", -1, 1),
        )

        val http = buildSubtreeHttp(
            knownFolders = extraFolders,
            failingFolderIds = setOf(failingChildId),
            onFolderRequest = { folderId ->
                when (folderId) {
                    linkChildId -> Pair(
                        emptyList(),
                        listOf(
                            mapOf(
                                "item_id" to linkItemId,
                                "parent_id" to linkChildId,
                                "name" to "Nested Shortcut",
                                "type" to 24,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to parentCopyItemId,
                                "permissions" to mapOf("owner_mask" to InventoryPermissions.PERM_TRANSFER.toInt()),
                            ),
                        ),
                    )

                    noTransChildId -> Pair(
                        emptyList(),
                        listOf(
                            mapOf(
                                "item_id" to noTransItemId,
                                "parent_id" to noTransChildId,
                                "name" to "Locked Prize",
                                "type" to 7,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf("owner_mask" to InventoryPermissions.PERM_COPY.toInt()),
                            ),
                        ),
                    )

                    validChildId -> Pair(
                        emptyList(),
                        listOf(
                            mapOf(
                                "item_id" to validNoCopyItemId,
                                "parent_id" to validChildId,
                                "name" to "Rare Voucher",
                                "type" to 7,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf("owner_mask" to InventoryPermissions.PERM_TRANSFER.toInt()),
                            ),
                        ),
                    )

                    else -> Pair(emptyList(), emptyList())
                }
            },
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed").copy(inventorySkeleton = extraFolders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") {
                    it["FetchInventoryDescendents2"]
                }

                // 1. Unloaded subfolder with link is fetched and blocked.
                val _ = assertThrows(IllegalArgumentException::class.java) {
                    runBlocking {
                        val _ = session.shareInventoryFolderAsync(linkParentId, recipientId, "Friend")
                    }
                }
                // 2. Unloaded subfolder with non-transferable item is fetched and blocked.
                val _ = assertThrows(IllegalArgumentException::class.java) {
                    runBlocking {
                        val _ = session.shareInventoryFolderAsync(noTransParentId, recipientId, "Friend")
                    }
                }
                // 3. Subfolder fetch failure fails closed without sending any offer.
                val _ = assertThrows(Exception::class.java) {
                    runBlocking {
                        val _ = session.shareInventoryFolderAsync(failingParentId, recipientId, "Friend")
                    }
                }

                delay(100)
                assertEquals(0, countInventoryOffersTo(sim, recipientId))

                // 4. Bulk share with one valid unloaded folder and one invalid unloaded folder
                //    sends only the valid folder offer and reports the invalid folder as failed.
                val bulkResult = session.shareInventoryTargetsBulkAsync(
                    folderIds = listOf(validParentId, noTransParentId),
                    itemIds = emptyList(),
                    recipientId = recipientId,
                    recipientName = "Friend",
                )
                assertEquals(1, bulkResult.succeeded)
                assertEquals(1, bulkResult.failed)
                assertTrue(noTransParentId in bulkResult.failedIds)
                assertNull(
                    "No-copy item inside prefetched valid folder must be removed locally after share",
                    session.inventory.value.findItem(validNoCopyItemId),
                )

                val offers = sim.awaitState(what = "single valid INVENTORY_OFFERED IM") { s ->
                    val matched = s.packets.filter { (msgId, pktBody) ->
                        isInventoryOfferTo(msgId, pktBody, recipientId)
                    }
                    if (matched.isNotEmpty()) matched else null
                }
                assertEquals(1, offers.size)
                val r = WireReader(offers.single().second)
                r.uuid()
                r.uuid()
                r.bool()
                r.uuid()
                r.u32()
                r.uuid()
                r.vec3()
                r.u8()
                r.u8()
                r.uuid()
                r.u32()
                r.str1()
                assertEquals("Valid Parent", r.str2())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun shareInventoryFolderAndAsyncThrowIllegalStateOnDisconnectNullCircuitOrLogin(): Unit = runBlocking {
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = buildTestHttp(calls),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") {
                    it["FetchInventoryDescendents2"]
                }
                session.fetchInventorySubtreeAsync(parentFolderId)

                val circuitField = ViewerSession::class.java.getDeclaredField("circuit").apply {
                    isAccessible = true
                }
                val loginField = ViewerSession::class.java.getDeclaredField("login").apply {
                    isAccessible = true
                }
                val originalCircuit = circuitField.get(session)
                val originalLogin = loginField.get(session)

                // Null circuit during disconnect transition must throw IllegalStateException, not NPE.
                circuitField.set(session, null)
                val _ = assertThrows(IllegalStateException::class.java) {
                    val _ = session.shareInventoryFolder(parentFolderId, recipientId, "Friend")
                }
                val _ = assertThrows(IllegalStateException::class.java) {
                    runBlocking {
                        val _ = session.shareInventoryFolderAsync(parentFolderId, recipientId, "Friend")
                    }
                }

                // Restore circuit and null out login to simulate partial teardown.
                circuitField.set(session, originalCircuit)
                loginField.set(session, null)
                val _ = assertThrows(IllegalStateException::class.java) {
                    val _ = session.shareInventoryFolder(parentFolderId, recipientId, "Friend")
                }
                val _ = assertThrows(IllegalStateException::class.java) {
                    runBlocking {
                        val _ = session.shareInventoryFolderAsync(parentFolderId, recipientId, "Friend")
                    }
                }

                // Restore login before cleanup.
                loginField.set(session, originalLogin)
            } finally {
                scope.cancel()
            }
        }
    }

    private fun isInventoryOfferTo(msgId: Int, pktBody: ByteArray, targetRecipientId: UUID): Boolean {
        if (msgId != Msg.ImprovedInstantMessage) return false
        val r = WireReader(pktBody)
        r.uuid()
        r.uuid()
        r.bool()
        val toId = r.uuid()
        r.u32()
        r.uuid()
        r.vec3()
        r.u8()
        val dialog = r.u8()
        return toId == targetRecipientId && dialog == ImDialog.INVENTORY_OFFERED
    }

    private fun countInventoryOffersTo(sim: FakeSim, targetRecipientId: UUID): Int = sim.packets.count { (msgId, pktBody) -> isInventoryOfferTo(msgId, pktBody, targetRecipientId) }

    private fun buildSubtreeHttp(
        knownFolders: List<InventoryFolder> = emptyList(),
        failingFolderIds: Set<UUID> = emptySet(),
        onFolderRequest: (UUID) -> Pair<List<Map<String, Any>>, List<Map<String, Any>>>,
    ): Http = object : Http {
        private val childrenByParent = knownFolders.groupBy { it.parentId }

        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs)

        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs)

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            contentType: String?,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = when (url) {
            "http://sim.test/seed" -> HttpResponse(
                200,
                Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
            )

            "http://sim.test/inv" -> {
                val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                val requested = (req["folders"] as List<*>).map { entry ->
                    (entry as Map<*, *>)["folder_id"] as UUID
                }
                val bad = requested.filter { it in failingFolderIds }
                val good = requested.filter { it !in failingFolderIds }
                val folders = good.map { fid ->
                    val knownChildren = childrenByParent[fid].orEmpty().map { child ->
                        mapOf<String, Any>(
                            "category_id" to child.id,
                            "parent_id" to fid,
                            "name" to child.name,
                            "type_default" to child.typeDefault,
                            "version" to child.version,
                        )
                    }
                    val (extraCategories, items) = onFolderRequest(fid)
                    val categories = knownChildren + extraCategories
                    mapOf(
                        "folder_id" to fid,
                        "owner_id" to UUID.randomUUID(),
                        "version" to 1,
                        "descendents" to (categories.size + items.size),
                        "categories" to categories,
                        "items" to items,
                    )
                }
                val badFolders = bad.map { fid ->
                    mapOf(
                        "folder_id" to fid,
                        "error" to "Simulated inventory service error",
                    )
                }
                val resp = buildMap<String, Any> {
                    put("folders", folders)
                    if (badFolders.isNotEmpty()) {
                        put("bad_folders", badFolders)
                    }
                }
                HttpResponse(200, Llsd.toXml(resp).toByteArray())
            }

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    private fun buildBulkItemsHttp(
        folderItems: Map<UUID, List<UUID>>,
        includeAisCap: Boolean = true,
        onAisRequest: suspend (method: String, url: String) -> HttpResponse = { _, _ ->
            HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
        },
    ): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs)

        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs)

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            contentType: String?,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = when {
            url == "http://sim.test/seed" -> {
                val caps = LinkedHashMap<String, String>()
                caps["FetchInventoryDescendents2"] = "http://sim.test/inv"
                if (includeAisCap) {
                    caps["InventoryAPIv3"] = "http://sim.test/ais"
                }
                HttpResponse(200, Llsd.toXml(caps).toByteArray())
            }

            url == "http://sim.test/inv" -> {
                val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                val items = folderItems[folderId].orEmpty().mapIndexed { idx, itemId ->
                    mapOf(
                        "item_id" to itemId,
                        "parent_id" to folderId,
                        "name" to "Bulk Item $idx",
                        "type" to 7,
                        "inv_type" to 7,
                        "desc" to "",
                        "asset_id" to UUID.randomUUID(),
                        "permissions" to mapOf(
                            "owner_mask" to (InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER).toInt(),
                        ),
                    )
                }
                val categories = skeletonFolders()
                    .filter { it.parentId == folderId }
                    .map {
                        mapOf(
                            "category_id" to it.id,
                            "parent_id" to folderId,
                            "name" to it.name,
                            "type_default" to it.typeDefault,
                            "version" to it.version,
                        )
                    }
                val resp = mapOf(
                    "folders" to listOf(
                        mapOf(
                            "folder_id" to folderId,
                            "owner_id" to UUID.randomUUID(),
                            "version" to 1,
                            "descendents" to categories.size + items.size,
                            "categories" to categories,
                            "items" to items,
                        ),
                    ),
                )
                HttpResponse(200, Llsd.toXml(resp).toByteArray())
            }

            url.startsWith("http://sim.test/ais/") -> onAisRequest(method, url)

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    @Test
    fun bulkAisMutationsRunConcurrentlyWithBoundedConcurrencyAndSpeedup(): Unit = runBlocking {
        val itemCount = 24
        val rttMs = 50L
        val itemIds = List(itemCount) { idx ->
            UUID.fromString("30000000-0000-4000-8000-%012x".format(idx + 1))
        }
        val inFlight = AtomicInteger(0)
        val peakInFlight = AtomicInteger(0)
        val http = buildBulkItemsHttp(
            folderItems = mapOf(parentFolderId to itemIds),
            includeAisCap = true,
            onAisRequest = { _, _ ->
                val cur = inFlight.incrementAndGet()
                val _ = peakInFlight.accumulateAndGet(cur, ::maxOf)
                try {
                    delay(rttMs)
                    HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                } finally {
                    val _ = inFlight.decrementAndGet()
                }
            },
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                session.fetchInventoryFolder(parentFolderId)

                // 1. Bulk move: 24 items at 50 ms RTT -> ~4 waves (~200-250 ms) vs 1200 ms sequential
                val moveProgress = mutableListOf<Pair<Int, Int>>()
                val moveStartNs = System.nanoTime()
                val moveResult = session.moveInventoryTargetsBulkAsync(
                    folderIds = emptyList(),
                    itemIds = itemIds,
                    destinationFolderId = destFolderId,
                    onProgress = { done, total -> moveProgress += done to total },
                )
                val moveElapsedMs = (System.nanoTime() - moveStartNs) / 1_000_000L

                assertTrue("move failed: ${moveResult.errors}", moveResult.allSucceeded)
                assertEquals(itemCount, moveResult.succeeded)
                assertEquals(ViewerSession.AIS_BULK_CONCURRENCY, peakInFlight.get())
                assertEquals((1..itemCount).map { it to itemCount }, moveProgress)
                assertTrue(
                    "Expected concurrent move speedup (< 700 ms for 24x50 ms), got ${moveElapsedMs}ms",
                    moveElapsedMs < 700L,
                )
                for (id in itemIds) {
                    assertEquals(destFolderId, session.inventory.value.findItem(id)?.parentId)
                }

                // 2. Bulk trash: verify bounded concurrency = 6
                peakInFlight.set(0)
                val trashResult = session.trashInventoryTargetsBulkAsync(
                    folderIds = emptyList(),
                    itemIds = itemIds,
                )
                assertTrue("trash failed: ${trashResult.errors}", trashResult.allSucceeded)
                assertEquals(itemCount, trashResult.succeeded)
                assertEquals(ViewerSession.AIS_BULK_CONCURRENCY, peakInFlight.get())
                for (id in itemIds) {
                    assertEquals(trashId, session.inventory.value.findItem(id)?.parentId)
                }

                // 3. Bulk restore: verify bounded concurrency = 6
                peakInFlight.set(0)
                val restoreResult = session.restoreInventoryTargetsBulkAsync(
                    folderIds = emptyList(),
                    itemIds = itemIds,
                )
                assertTrue("restore failed: ${restoreResult.errors}", restoreResult.allSucceeded)
                assertEquals(itemCount, restoreResult.succeeded)
                assertEquals(ViewerSession.AIS_BULK_CONCURRENCY, peakInFlight.get())
                for (id in itemIds) {
                    assertEquals(notecardsId, session.inventory.value.findItem(id)?.parentId)
                }

                // 4. Bulk permanent delete: verify bounded concurrency = 6
                peakInFlight.set(0)
                val deleteResult = session.deleteInventoryTargetsPermanentlyBulkAsync(
                    folderIds = emptyList(),
                    itemIds = itemIds,
                )
                assertTrue("delete failed: ${deleteResult.errors}", deleteResult.allSucceeded)
                assertEquals(itemCount, deleteResult.succeeded)
                assertEquals(ViewerSession.AIS_BULK_CONCURRENCY, peakInFlight.get())
                for (id in itemIds) {
                    assertNull(session.inventory.value.findItem(id))
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun bulkMutationsThrottleSequentiallyWhenAisUnavailable(): Unit = runBlocking {
        val itemCount = 5
        val itemIds = List(itemCount) { idx ->
            UUID.fromString("31000000-0000-4000-8000-%012x".format(idx + 1))
        }
        val http = buildBulkItemsHttp(
            folderItems = mapOf(parentFolderId to itemIds),
            includeAisCap = false,
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") {
                    it["FetchInventoryDescendents2"]
                }
                session.fetchInventoryFolder(parentFolderId)

                val progress = mutableListOf<Pair<Int, Int>>()
                val startNs = System.nanoTime()
                val result = session.moveInventoryTargetsBulkAsync(
                    folderIds = emptyList(),
                    itemIds = itemIds,
                    destinationFolderId = destFolderId,
                    onProgress = { done, total -> progress += done to total },
                )
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

                assertTrue("UDP bulk move failed: ${result.errors}", result.allSucceeded)
                assertEquals(itemCount, result.succeeded)
                assertEquals((1..itemCount).map { it to itemCount }, progress)
                val expectedMinMs = (itemCount - 1) * ViewerSession.UDP_BULK_THROTTLE_MS - 25L
                assertTrue(
                    "Expected sequential UDP throttling (>= ${expectedMinMs}ms), got ${elapsedMs}ms",
                    elapsedMs >= expectedMinMs,
                )
                val udpMoves = sim.awaitState(what = "MoveInventoryItem UDP packets") { s ->
                    val matched = s.packets.filter { it.first == Msg.MoveInventoryItem }
                    if (matched.size >= itemCount) matched else null
                }
                assertEquals(itemCount, udpMoves.size)
                for (id in itemIds) {
                    assertEquals(destFolderId, session.inventory.value.findItem(id)?.parentId)
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun bulkMutationsSerializeUdpFallbackWhenAisDisablesMidBatch(): Unit = runBlocking {
        val itemCount = 12
        val itemIds = List(itemCount) { idx ->
            UUID.fromString("32000000-0000-4000-8000-%012x".format(idx + 1))
        }
        val aisAttempts = AtomicInteger(0)
        val http = buildBulkItemsHttp(
            folderItems = mapOf(parentFolderId to itemIds),
            includeAisCap = true,
            onAisRequest = { _, _ ->
                val attempt = aisAttempts.incrementAndGet()
                delay(15)
                if (attempt <= 2) {
                    HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                } else {
                    // HTTP 410 Gone classifies as CAPABILITY_GONE and immediately opens the AIS breaker.
                    HttpResponse(410, "Capability gone".toByteArray())
                }
            },
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                session.fetchInventoryFolder(parentFolderId)

                val progress = mutableListOf<Pair<Int, Int>>()
                val startNs = System.nanoTime()
                val result = session.moveInventoryTargetsBulkAsync(
                    folderIds = emptyList(),
                    itemIds = itemIds,
                    destinationFolderId = destFolderId,
                    onProgress = { done, total -> progress += done to total },
                )
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

                assertTrue("mid-batch fallback failed: ${result.errors}", result.allSucceeded)
                assertEquals(itemCount, result.succeeded)
                assertEquals((1..itemCount).map { it to itemCount }, progress)
                // Only the initial wave of <= AIS_BULK_CONCURRENCY requests should hit AIS before breaker opens.
                assertTrue(
                    "Expected AIS attempts to stop after breaker opened, got ${aisAttempts.get()}",
                    aisAttempts.get() <= ViewerSession.AIS_BULK_CONCURRENCY,
                )
                // Remaining items (>= 6) must be serialized with UDP_BULK_THROTTLE_MS pacing.
                val remainingPacedCount = itemCount - ViewerSession.AIS_BULK_CONCURRENCY
                val expectedMinMs = (remainingPacedCount - 1) * ViewerSession.UDP_BULK_THROTTLE_MS - 25L
                assertTrue(
                    "Expected mid-batch UDP fallback pacing (>= ${expectedMinMs}ms), got ${elapsedMs}ms",
                    elapsedMs >= expectedMinMs,
                )
                for (id in itemIds) {
                    assertEquals(destFolderId, session.inventory.value.findItem(id)?.parentId)
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun bulkMutationsReportPartialFailuresInInputOrderWhileCompletingSiblings(): Unit = runBlocking {
        val itemIds = List(6) { idx ->
            UUID.fromString("33000000-0000-4000-8000-%012x".format(idx + 1))
        }
        val failingFolderId = parentFolderId
        val failingItemA = itemIds[1]
        val failingItemB = itemIds[4]

        val http = buildBulkItemsHttp(
            folderItems = mapOf(notecardsId to itemIds),
            includeAisCap = true,
            onAisRequest = { _, url ->
                when {
                    url.contains(failingFolderId.toString()) -> {
                        delay(70)
                        HttpResponse(403, "Folder forbidden".toByteArray())
                    }

                    url.contains(failingItemA.toString()) -> {
                        delay(40)
                        HttpResponse(403, "Item A forbidden".toByteArray())
                    }

                    url.contains(failingItemB.toString()) -> {
                        delay(10)
                        HttpResponse(403, "Item B forbidden".toByteArray())
                    }

                    else -> {
                        delay(20)
                        HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                    }
                }
            },
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                session.fetchInventoryFolder(notecardsId)

                val progress = mutableListOf<Pair<Int, Int>>()
                val result = session.moveInventoryTargetsBulkAsync(
                    folderIds = listOf(failingFolderId, siblingFolderId),
                    itemIds = itemIds,
                    destinationFolderId = destFolderId,
                    onProgress = { done, total -> progress += done to total },
                )

                assertFalse(result.allSucceeded)
                assertEquals(5, result.succeeded)
                assertEquals(3, result.failed)
                assertEquals(
                    listOf(failingFolderId, failingItemA, failingItemB),
                    result.failedIds.toList(),
                )
                assertEquals(3, result.errors.size)
                assertEquals((1..8).map { it to 8 }, progress)
                assertEquals(destFolderId, session.inventory.value.folders[siblingFolderId]?.parentId)
                assertEquals(rootId, session.inventory.value.folders[failingFolderId]?.parentId)
                for (id in itemIds) {
                    val expectedParent = if (id == failingItemA || id == failingItemB) notecardsId else destFolderId
                    assertEquals(expectedParent, session.inventory.value.findItem(id)?.parentId)
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun bulkMutationsPropagateCancellationAndCancelSiblingTasks(): Unit = runBlocking {
        val itemCount = 18
        val itemIds = List(itemCount) { idx ->
            UUID.fromString("34000000-0000-4000-8000-%012x".format(idx + 1))
        }
        val startedCount = AtomicInteger(0)
        val inFlight = AtomicInteger(0)
        val peakInFlight = AtomicInteger(0)
        val reachedConcurrency = CompletableDeferred<Unit>()
        val http = buildBulkItemsHttp(
            folderItems = mapOf(parentFolderId to itemIds),
            includeAisCap = true,
            onAisRequest = { _, _ ->
                val _ = startedCount.incrementAndGet()
                val cur = inFlight.incrementAndGet()
                val _ = peakInFlight.accumulateAndGet(cur, ::maxOf)
                if (cur >= ViewerSession.AIS_BULK_CONCURRENCY) {
                    val _ = reachedConcurrency.complete(Unit)
                }
                try {
                    delay(5_000)
                    HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                } finally {
                    val _ = inFlight.decrementAndGet()
                }
            },
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                session.fetchInventoryFolder(parentFolderId)

                val cancelledObserved = AtomicBoolean(false)
                val job = launch(Dispatchers.Default) {
                    try {
                        val _ = session.moveInventoryTargetsBulkAsync(
                            folderIds = emptyList(),
                            itemIds = itemIds,
                            destinationFolderId = destFolderId,
                        )
                    } catch (e: CancellationException) {
                        cancelledObserved.set(true)
                        throw e
                    }
                }

                reachedConcurrency.await()
                job.cancelAndJoin()

                assertTrue("Expected CancellationException to propagate", cancelledObserved.get())
                assertEquals(ViewerSession.AIS_BULK_CONCURRENCY, peakInFlight.get())
                assertEquals(
                    "Expected no queued tasks to start after cancellation",
                    ViewerSession.AIS_BULK_CONCURRENCY,
                    startedCount.get(),
                )
            } finally {
                scope.cancel()
            }
        }
    }
}
