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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
}
