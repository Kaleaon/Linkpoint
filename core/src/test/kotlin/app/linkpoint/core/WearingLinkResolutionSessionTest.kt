package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class WearingLinkResolutionSessionTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000048")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000801")
    private val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000900")
    private val libObjectsId = UUID.fromString("00000000-0000-4000-8000-000000000906")
    private val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

    private data class DecodedRezSingleAttachment(
        val itemId: UUID,
        val ownerId: UUID,
        val attachmentPt: Int,
        val itemFlags: Long,
        val groupMask: Int,
        val everyoneMask: Int,
        val nextOwnerMask: Int,
        val name: String,
        val description: String,
    )

    private fun decodeRezSingleAttachment(body: ByteArray): DecodedRezSingleAttachment {
        val r = WireReader(body)
        val _ = r.uuid() // AgentID
        val _ = r.uuid() // SessionID
        val itemId = r.uuid()
        val ownerId = r.uuid()
        val attachmentPt = r.u8()
        val itemFlags = r.u32()
        val groupMask = r.u32().toInt()
        val everyoneMask = r.u32().toInt()
        val nextOwnerMask = r.u32().toInt()
        val name = r.str1()
        val description = r.str1()
        return DecodedRezSingleAttachment(
            itemId = itemId,
            ownerId = ownerId,
            attachmentPt = attachmentPt,
            itemFlags = itemFlags,
            groupMask = groupMask,
            everyoneMask = everyoneMask,
            nextOwnerMask = nextOwnerMask,
            name = name,
            description = description,
        )
    }

    private fun decodeRezMultipleAttachments(body: ByteArray): List<UUID> {
        val r = WireReader(body)
        val _ = r.uuid() // AgentID
        val _ = r.uuid() // SessionID
        val _ = r.uuid() // CompoundMsgID
        val _ = r.u8() // TotalObjects
        val _ = r.u8() // FirstDetachAll
        val count = r.u8()
        val ids = mutableListOf<UUID>()
        repeat(count) {
            ids += r.uuid()
            val _ = r.uuid() // OwnerID
            val _ = r.u8() // AttachmentPt
            val _ = r.u32() // ItemFlags
            val _ = r.u32() // GroupMask
            val _ = r.u32() // EveryoneMask
            val _ = r.u32() // NextOwnerMask
            val _ = r.str1() // Name
            val _ = r.str1() // Description
        }
        return ids
    }

    private fun baseSkeleton(): List<InventoryFolder> = listOf(
        InventoryFolder(rootId, Messages.NULL_UUID, "My Inventory", 8, 1),
        InventoryFolder(objectsId, rootId, "Objects", 6, 1),
        InventoryFolder(trashId, rootId, "Trash", 14, 1),
        InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
        InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
        InventoryFolder(outfitFolderId, myOutfitsId, "Test Outfit", -1, 1),
    )

    private fun buildLogin(
        sim: FakeSim,
        skeleton: List<InventoryFolder> = baseSkeleton(),
        libraryRootId: String? = null,
        libraryOwnerId: String? = null,
        librarySkeleton: List<InventoryFolder> = emptyList(),
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = skeleton,
        libraryRootId = libraryRootId,
        libraryOwnerId = libraryOwnerId,
        librarySkeleton = librarySkeleton,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun llsdItem(
        id: UUID,
        parentId: UUID,
        name: String,
        type: Int,
        invType: Int,
        assetId: UUID? = UUID.randomUUID(),
        flags: Int = 0,
        ownerId: UUID = UUID(0, 1),
        groupMask: Int = 0,
        everyoneMask: Int = 0,
        nextOwnerMask: Int = 0x0008_0000,
        ownerMask: Int = 0x7FFF_FFFF,
        desc: String = "",
    ): Map<String, Any?> = buildMap {
        put("item_id", id)
        put("parent_id", parentId)
        put("name", name)
        put("desc", desc)
        put("type", type)
        put("inv_type", invType)
        put("flags", flags)
        if (assetId != null) {
            put("asset_id", assetId)
        }
        put(
            "permissions",
            mapOf(
                "owner_id" to ownerId,
                "owner_mask" to ownerMask,
                "group_mask" to groupMask,
                "everyone_mask" to everyoneMask,
                "next_owner_mask" to nextOwnerMask,
            ),
        )
    }

    private fun buildHttp(
        caps: Map<String, String>,
        folderItems: Map<UUID, List<Map<String, Any?>>>,
        fetchableItems: Map<UUID, Map<String, Any?>> = emptyMap(),
        onFetchItems: suspend (List<UUID>) -> Unit = {},
    ): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            contentType: String?,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = when (url) {
            "http://sim.test/seed" -> HttpResponse(200, Llsd.toXml(caps).toByteArray())

            "http://sim.test/inv" -> {
                val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                val requestedFolders = (req["folders"] as List<*>).map { (it as Map<*, *>)["folder_id"] as UUID }
                val responses = requestedFolders.map { fid ->
                    val items = folderItems[fid].orEmpty()
                    mapOf(
                        "folder_id" to fid,
                        "owner_id" to UUID(0, 1),
                        "version" to 1,
                        "descendents" to items.size,
                        "categories" to emptyList<Any>(),
                        "items" to items,
                    )
                }
                HttpResponse(200, Llsd.toXml(mapOf("folders" to responses)).toByteArray())
            }

            "http://sim.test/fetch_items" -> {
                val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                val reqIds = (req["items"] as List<*>).map { (it as Map<*, *>)["item_id"] as UUID }
                onFetchItems(reqIds)
                val found = reqIds.mapNotNull { fetchableItems[it] }
                HttpResponse(200, Llsd.toXml(mapOf("items" to found)).toByteArray())
            }

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    @Test
    fun attachInventoryItemResultFetchesUnloadedObjectAndMeshLinksWithRealMetadata(): Unit = runBlocking {
        val targetOwnerId = UUID.fromString("44444444-0000-4000-8000-000000000001")
        val targetMeshId = UUID.fromString("10000000-0000-4000-8000-000000000811")
        val linkMeshId = UUID.fromString("30000000-0000-4000-8000-000000000811")
        val fetchedIds = Collections.synchronizedList(mutableListOf<UUID>())

        val http = buildHttp(
            caps = mapOf(
                "FetchInventoryDescendents2" to "http://sim.test/inv",
                "FetchInventory2" to "http://sim.test/fetch_items",
            ),
            folderItems = mapOf(
                outfitFolderId to listOf(
                    llsdItem(
                        id = linkMeshId,
                        parentId = outfitFolderId,
                        name = "Mesh Link Stub",
                        type = ViewerSession.AT_LINK,
                        invType = 22,
                        assetId = targetMeshId,
                        flags = 0,
                        ownerId = Messages.NULL_UUID,
                        groupMask = 0,
                        everyoneMask = 0,
                        nextOwnerMask = 0,
                    ),
                ),
            ),
            fetchableItems = mapOf(
                targetMeshId to llsdItem(
                    id = targetMeshId,
                    parentId = objectsId,
                    name = "Real Mesh Armor",
                    type = 49,
                    invType = 22,
                    assetId = UUID.randomUUID(),
                    flags = 0x1234,
                    ownerId = targetOwnerId,
                    groupMask = 0x0000_2000,
                    everyoneMask = 0x0000_4000,
                    nextOwnerMask = 0x0008_2000,
                    desc = "Authentic mesh metadata",
                ),
            ),
            onFetchItems = { ids -> fetchedIds.addAll(ids) },
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http = http, scope = scope)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { "FetchInventory2" in it }
                session.fetchInventoryFolder(outfitFolderId)
                val meshLink = session.inventory.value.findItem(linkMeshId)!!

                val result = session.attachInventoryItemResult(meshLink, attachmentPt = 2, add = true)
                assertTrue("Expected Success while loading linked item, got $result", result is OutfitActionResult.Success)

                val body = sim.awaitPacket(Msg.RezSingleAttachmentFromInv)
                val decoded = decodeRezSingleAttachment(body)
                assertTrue("FetchInventory2 must be invoked for unloaded link", targetMeshId in fetchedIds)
                assertEquals(targetMeshId, decoded.itemId)
                assertEquals(targetOwnerId, decoded.ownerId)
                assertEquals(2 or Messages.ATTACHMENT_ADD_FLAG, decoded.attachmentPt)
                assertEquals(0x1234L, decoded.itemFlags)
                assertEquals(0x0000_2000, decoded.groupMask)
                assertEquals(0x0000_4000, decoded.everyoneMask)
                assertEquals(0x0008_2000, decoded.nextOwnerMask)
                assertEquals("Real Mesh Armor", decoded.name)
                assertEquals("Authentic mesh metadata", decoded.description)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun attachInventoryItemResultDeduplicatesConcurrentInFlightLinkFetches(): Unit = runBlocking {
        val targetId = UUID.fromString("10000000-0000-4000-8000-000000000812")
        val linkId = UUID.fromString("30000000-0000-4000-8000-000000000812")
        val fetchCount = AtomicInteger(0)
        val fetchStarted = CompletableDeferred<Unit>()
        val allowFetchFinish = CompletableDeferred<Unit>()

        val http = buildHttp(
            caps = mapOf(
                "FetchInventoryDescendents2" to "http://sim.test/inv",
                "FetchInventory2" to "http://sim.test/fetch_items",
            ),
            folderItems = mapOf(
                outfitFolderId to listOf(
                    llsdItem(
                        id = linkId,
                        parentId = outfitFolderId,
                        name = "Slow Link",
                        type = ViewerSession.AT_LINK,
                        invType = 6,
                        assetId = targetId,
                    ),
                ),
            ),
            fetchableItems = mapOf(
                targetId to llsdItem(
                    id = targetId,
                    parentId = objectsId,
                    name = "Loaded Hat",
                    type = 6,
                    invType = 6,
                ),
            ),
            onFetchItems = {
                val _ = fetchCount.incrementAndGet()
                val _ = fetchStarted.complete(Unit)
                allowFetchFinish.await()
            },
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http = http, scope = scope)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { "FetchInventory2" in it }
                session.fetchInventoryFolder(outfitFolderId)
                val link = session.inventory.value.findItem(linkId)!!

                val first = session.attachInventoryItemResult(link, attachmentPt = 0, add = true)
                assertTrue(first is OutfitActionResult.Success)
                fetchStarted.await()

                val second = session.attachInventoryItemResult(link, attachmentPt = 0, add = true)
                assertTrue(second is OutfitActionResult.Success)
                assertTrue(
                    "Expected dedup status detail, got ${(second as OutfitActionResult.Success).detail}",
                    second.detail?.contains("Already loading") == true,
                )
                assertEquals(1, fetchCount.get())

                val _ = allowFetchFinish.complete(Unit)
                val body = sim.awaitPacket(Msg.RezSingleAttachmentFromInv)
                assertEquals(targetId, decodeRezSingleAttachment(body).itemId)
                assertEquals(1, fetchCount.get())
                assertEquals(1, sim.packets.count { it.first == Msg.RezSingleAttachmentFromInv })
            } finally {
                val _ = allowFetchFinish.complete(Unit)
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun attachInventoryItemResultFailsWithoutFetchCapabilityAndSendsNoPackets(): Unit = runBlocking {
        val targetId = UUID.fromString("10000000-0000-4000-8000-000000000813")
        val linkId = UUID.fromString("30000000-0000-4000-8000-000000000813")

        val http = buildHttp(
            caps = mapOf("FetchInventoryDescendents2" to "http://sim.test/inv"),
            folderItems = mapOf(
                outfitFolderId to listOf(
                    llsdItem(
                        id = linkId,
                        parentId = outfitFolderId,
                        name = "Unloaded No-Cap Link",
                        type = ViewerSession.AT_LINK,
                        invType = 6,
                        assetId = targetId,
                    ),
                ),
            ),
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http = http, scope = scope)
            val notices = session.notices.recordIn(scope)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") {
                    "FetchInventoryDescendents2" in it
                }
                session.fetchInventoryFolder(outfitFolderId)
                val link = session.inventory.value.findItem(linkId)!!

                val result = session.attachInventoryItemResult(link, attachmentPt = 0, add = true)
                assertTrue("Expected Failed when fetch capability missing, got $result", result is OutfitActionResult.Failed)
                val _ = notices.awaitStateValue(what = "error notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Could not load linked item" in it.text }
                }
                assertEquals(0, sim.packets.count { it.first == Msg.RezSingleAttachmentFromInv })
                assertEquals(0, sim.packets.count { it.first == Msg.LinkInventoryItem })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun attachInventoryItemResultRejectsUnloadedTrashTargetAndCopiesLibraryTarget(): Unit = runBlocking {
        val trashedTargetId = UUID.fromString("10000000-0000-4000-8000-000000000814")
        val trashLinkId = UUID.fromString("30000000-0000-4000-8000-000000000814")
        val libTargetId = UUID.fromString("10000000-0000-4000-8000-000000000815")
        val libLinkId = UUID.fromString("30000000-0000-4000-8000-000000000815")
        val copiedPersonalId = UUID.fromString("20000000-0000-4000-8000-000000000815")

        val http = buildHttp(
            caps = mapOf(
                "FetchInventoryDescendents2" to "http://sim.test/inv",
                "FetchInventory2" to "http://sim.test/fetch_items",
            ),
            folderItems = mapOf(
                outfitFolderId to listOf(
                    llsdItem(
                        id = trashLinkId,
                        parentId = outfitFolderId,
                        name = "Link To Trash",
                        type = ViewerSession.AT_LINK,
                        invType = 6,
                        assetId = trashedTargetId,
                    ),
                    llsdItem(
                        id = libLinkId,
                        parentId = outfitFolderId,
                        name = "Link To Library",
                        type = ViewerSession.AT_LINK,
                        invType = 6,
                        assetId = libTargetId,
                    ),
                ),
            ),
            fetchableItems = mapOf(
                trashedTargetId to llsdItem(
                    id = trashedTargetId,
                    parentId = trashId,
                    name = "Trashed Sword",
                    type = 6,
                    invType = 6,
                ),
                libTargetId to llsdItem(
                    id = libTargetId,
                    parentId = libObjectsId,
                    name = "Library Torch",
                    type = 6,
                    invType = 6,
                    ownerId = libOwnerId,
                    ownerMask = 0x7FFF_FFFF,
                ),
            ),
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http = http, scope = scope)
            val notices = session.notices.recordIn(scope)
            try {
                val librarySkeleton = listOf(
                    InventoryFolder(libRootId, Messages.NULL_UUID, "Library", 8, 1),
                    InventoryFolder(libObjectsId, libRootId, "Objects", 6, 1),
                )
                session.connect(
                    buildLogin(
                        sim = sim,
                        libraryRootId = libRootId.toString(),
                        libraryOwnerId = libOwnerId.toString(),
                        librarySkeleton = librarySkeleton,
                    ),
                )
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { "FetchInventory2" in it }
                session.fetchInventoryFolder(outfitFolderId)

                // 1. Unloaded link pointing to Trash must be rejected after fetch with restore notice and 0 packets.
                val trashLink = session.inventory.value.findItem(trashLinkId)!!
                val trashResult = session.attachInventoryItemResult(trashLink, attachmentPt = 0, add = true)
                assertTrue(trashResult is OutfitActionResult.Success)
                val _ = notices.awaitStateValue(what = "Trash restore notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Restore \"Trashed Sword\" from Trash" in it.text }
                }
                val _ = session.isOutfitMutationBusy.awaitState(what = "mutation idle after Trash rejection") { !it }
                assertEquals(0, sim.packets.count { it.first == Msg.RezSingleAttachmentFromInv })

                // 2. Unloaded link pointing to Library must copy target to personal inventory and attach the personal copy.
                val copyResponder = scope.launch {
                    val copyBody = sim.awaitPacket(Msg.CopyInventoryItem)
                    val r = WireReader(copyBody)
                    val _ = r.uuid() // AgentID
                    val _ = r.uuid() // SessionID
                    val count = r.u8()
                    if (count > 0) {
                        val callbackId = r.u32()
                        val _ = r.uuid() // OldAgentID
                        val _ = r.uuid() // OldItemID
                        val newFolderId = r.uuid()
                        val newName = r.str1()
                        val reply = WireWriter()
                            .uuid(sim.agent)
                            .u8(1) // SimApproved
                            .uuid(UUID.randomUUID()) // TransactionID
                            .u8(1) // InventoryData count
                            .uuid(copiedPersonalId)
                            .uuid(newFolderId)
                            .u32(callbackId) // CallbackID
                            .uuid(sim.agent) // CreatorID
                            .uuid(sim.agent) // OwnerID
                            .uuid(Messages.NULL_UUID) // GroupID
                            .u32(0x7FFF_FFFFL) // BaseMask
                            .u32(0x7FFF_FFFFL) // OwnerMask
                            .u32(0L) // GroupMask
                            .u32(0L) // EveryoneMask
                            .u32(0x0008_0000L) // NextOwnerMask
                            .u8(0) // GroupOwned
                            .uuid(UUID.randomUUID()) // AssetID
                            .u8(6) // Type
                            .u8(6) // InvType
                            .u32(0L) // Flags
                            .u8(0) // SaleType
                            .u32(0L) // SalePrice
                            .str1(newName.ifBlank { "Library Torch" })
                            .str1("Copied from Library")
                            .u32(0L) // CreationDate
                            .u32(0L) // CRC
                            .toByteArray()
                        sim.inject(Outgoing(Msg.UpdateCreateInventoryItem, reply, true))
                    }
                }
                val libLink = session.inventory.value.findItem(libLinkId)!!
                val libResult = session.attachInventoryItemResult(libLink, attachmentPt = 0, add = true)
                assertTrue(libResult is OutfitActionResult.Success)
                copyResponder.join()
                val rezBody = sim.awaitPacket(Msg.RezSingleAttachmentFromInv)
                val decoded = decodeRezSingleAttachment(rezBody)
                assertEquals(copiedPersonalId, decoded.itemId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun attachAndWearRejectBrokenAndConfirmedMissingLinksWithoutPacketsOrCofSync(): Unit = runBlocking {
        val missingTargetId = UUID.fromString("10000000-0000-4000-8000-000000000816")
        val missingLinkId = UUID.fromString("30000000-0000-4000-8000-000000000816")
        val nullLinkId = UUID.fromString("30000000-0000-4000-8000-000000000817")
        val zeroLinkId = UUID.fromString("30000000-0000-4000-8000-000000000818")
        val cycleAId = UUID.fromString("30000000-0000-4000-8000-000000000819")
        val cycleBId = UUID.fromString("30000000-0000-4000-8000-00000000081a")

        val http = buildHttp(
            caps = mapOf(
                "FetchInventoryDescendents2" to "http://sim.test/inv",
                "FetchInventory2" to "http://sim.test/fetch_items",
            ),
            folderItems = mapOf(
                outfitFolderId to listOf(
                    llsdItem(missingLinkId, outfitFolderId, "Missing Link", ViewerSession.AT_LINK, 6, missingTargetId),
                    llsdItem(zeroLinkId, outfitFolderId, "Zero Link", ViewerSession.AT_LINK, 6, Messages.NULL_UUID),
                    llsdItem(cycleAId, outfitFolderId, "Cycle A", ViewerSession.AT_LINK, 6, cycleBId),
                    llsdItem(cycleBId, outfitFolderId, "Cycle B", ViewerSession.AT_LINK, 6, cycleAId),
                ),
            ),
            fetchableItems = emptyMap(),
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http = http, scope = scope)
            val notices = session.notices.recordIn(scope)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { "FetchInventory2" in it }
                session.fetchInventoryFolder(outfitFolderId)

                // Populate confirmedMissingInventoryItemIds for missingTargetId via a first fetch attempt.
                val missingLink = session.inventory.value.findItem(missingLinkId)!!
                val _ = session.attachInventoryItemResult(missingLink, attachmentPt = 0, add = true)
                val _ = notices.awaitStateValue(what = "confirmed missing notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Could not load linked item \"Missing Link\"" in it.text }
                }
                val _ = session.isOutfitMutationBusy.awaitState(what = "mutation idle after confirmed missing") { !it }

                val nullAssetLink = InventoryItem(
                    id = nullLinkId,
                    parentId = outfitFolderId,
                    name = "Null Asset Link",
                    assetType = ViewerSession.AT_LINK,
                    invType = 6,
                    description = "",
                    assetId = null,
                )
                val zeroLink = session.inventory.value.findItem(zeroLinkId)!!
                val cycleLink = session.inventory.value.findItem(cycleAId)!!

                for (broken in listOf(nullAssetLink, zeroLink, cycleLink, missingLink)) {
                    val attachRes = session.attachInventoryItemResult(broken, attachmentPt = 0, add = true)
                    assertTrue("attachInventoryItemResult must fail for ${broken.name}, got $attachRes", attachRes is OutfitActionResult.Failed)
                    val wearRes = session.wearItemResult(broken, replace = false)
                    assertTrue("wearItemResult must fail for ${broken.name}, got $wearRes", wearRes is OutfitActionResult.Failed)
                }

                assertEquals(0, sim.packets.count { it.first == Msg.RezSingleAttachmentFromInv })
                assertEquals(0, sim.packets.count { it.first == Msg.LinkInventoryItem })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearItemResultPrefetchesUnloadedAttachmentLinksForInvType6And17And22(): Unit = runBlocking {
        val objTargetId = UUID.fromString("10000000-0000-4000-8000-000000000821")
        val attTargetId = UUID.fromString("10000000-0000-4000-8000-000000000822")
        val meshTargetId = UUID.fromString("10000000-0000-4000-8000-000000000823")
        val objLinkId = UUID.fromString("30000000-0000-4000-8000-000000000821")
        val attLinkId = UUID.fromString("30000000-0000-4000-8000-000000000822")
        val meshLinkId = UUID.fromString("30000000-0000-4000-8000-000000000823")
        val fetchedIds = Collections.synchronizedList(mutableListOf<UUID>())

        val http = buildHttp(
            caps = mapOf(
                "FetchInventoryDescendents2" to "http://sim.test/inv",
                "FetchInventory2" to "http://sim.test/fetch_items",
            ),
            folderItems = mapOf(
                outfitFolderId to listOf(
                    llsdItem(objLinkId, outfitFolderId, "Object Link", ViewerSession.AT_LINK, 6, objTargetId),
                    llsdItem(attLinkId, outfitFolderId, "Attachment Link", ViewerSession.AT_LINK, 17, attTargetId),
                    llsdItem(meshLinkId, outfitFolderId, "Mesh Link", ViewerSession.AT_LINK, 22, meshTargetId),
                ),
            ),
            fetchableItems = mapOf(
                objTargetId to llsdItem(objTargetId, objectsId, "Real Object", 6, 6, flags = 11),
                attTargetId to llsdItem(attTargetId, objectsId, "Real Attachment", 6, 17, flags = 22),
                meshTargetId to llsdItem(meshTargetId, objectsId, "Real Mesh", 49, 22, flags = 33),
            ),
            onFetchItems = { ids -> fetchedIds.addAll(ids) },
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http = http, scope = scope)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { "FetchInventory2" in it }
                session.fetchInventoryFolder(outfitFolderId)

                for ((index, linkId) in listOf(objLinkId, attLinkId, meshLinkId).withIndex()) {
                    val link = session.inventory.value.findItem(linkId)!!
                    val res = session.wearItemResult(link, replace = false)
                    assertTrue("Expected Success while prefetching $linkId, got $res", res is OutfitActionResult.Success)
                    val _ = sim.awaitState(what = "RezSingleAttachmentFromInv #${index + 1}") { f ->
                        f.packets.count { it.first == Msg.RezSingleAttachmentFromInv }.takeIf { it >= index + 1 }
                    }
                    val _ = session.isOutfitMutationBusy.awaitState(what = "mutation idle after #$index") { !it }
                }

                val rezzed = sim.packets
                    .filter { it.first == Msg.RezSingleAttachmentFromInv }
                    .map { decodeRezSingleAttachment(it.second) }
                assertEquals(setOf(objTargetId, attTargetId, meshTargetId), fetchedIds.toSet())
                assertEquals(setOf(objTargetId, attTargetId, meshTargetId), rezzed.map { it.itemId }.toSet())
                assertEquals(setOf(11L, 22L, 33L), rezzed.map { it.itemFlags }.toSet())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOrAddItemsBulkAsyncBatchPrefetchesOnceAndRecordsBrokenOrTrashedInFailedIds(): Unit = runBlocking {
        val validObjTargetId = UUID.fromString("10000000-0000-4000-8000-000000000831")
        val validMeshTargetId = UUID.fromString("10000000-0000-4000-8000-000000000832")
        val trashedTargetId = UUID.fromString("10000000-0000-4000-8000-000000000833")
        val missingTargetId = UUID.fromString("10000000-0000-4000-8000-000000000834")

        val validObjLinkId = UUID.fromString("30000000-0000-4000-8000-000000000831")
        val validMeshLinkId = UUID.fromString("30000000-0000-4000-8000-000000000832")
        val trashedLinkId = UUID.fromString("30000000-0000-4000-8000-000000000833")
        val missingLinkId = UUID.fromString("30000000-0000-4000-8000-000000000834")
        val zeroLinkId = UUID.fromString("30000000-0000-4000-8000-000000000835")

        val fetchBatches = Collections.synchronizedList(mutableListOf<List<UUID>>())

        val http = buildHttp(
            caps = mapOf(
                "FetchInventoryDescendents2" to "http://sim.test/inv",
                "FetchInventory2" to "http://sim.test/fetch_items",
            ),
            folderItems = mapOf(
                outfitFolderId to listOf(
                    llsdItem(validObjLinkId, outfitFolderId, "Valid Obj Link", ViewerSession.AT_LINK, 6, validObjTargetId),
                    llsdItem(validMeshLinkId, outfitFolderId, "Valid Mesh Link", ViewerSession.AT_LINK, 22, validMeshTargetId),
                    llsdItem(trashedLinkId, outfitFolderId, "Trashed Link", ViewerSession.AT_LINK, 6, trashedTargetId),
                    llsdItem(missingLinkId, outfitFolderId, "Missing Link", ViewerSession.AT_LINK, 17, missingTargetId),
                    llsdItem(zeroLinkId, outfitFolderId, "Zero Link", ViewerSession.AT_LINK, 6, Messages.NULL_UUID),
                ),
            ),
            fetchableItems = mapOf(
                validObjTargetId to llsdItem(validObjTargetId, objectsId, "Valid Hat", 6, 6, flags = 5),
                validMeshTargetId to llsdItem(validMeshTargetId, objectsId, "Valid Boots", 49, 22, flags = 7),
                trashedTargetId to llsdItem(trashedTargetId, trashId, "Trashed Sword", 6, 6),
            ),
            onFetchItems = { ids -> fetchBatches.add(ids) },
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http = http, scope = scope)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { "FetchInventory2" in it }
                session.fetchInventoryFolder(outfitFolderId)
                val items = session.inventory.value.items[outfitFolderId]!!

                val bulkResult = session.wearOrAddItemsBulkAsync(items)

                assertEquals("Bulk wear must prefetch all unloaded links in a single batch", 1, fetchBatches.size)
                assertEquals(
                    setOf(validObjTargetId, validMeshTargetId, trashedTargetId, missingTargetId),
                    fetchBatches.single().toSet(),
                )
                assertEquals(2, bulkResult.succeeded)
                assertEquals(3, bulkResult.failed)
                assertEquals(setOf(trashedLinkId, missingLinkId, zeroLinkId), bulkResult.failedIds)

                val rezzedIds = sim.awaitState(what = "2 RezSingleAttachmentFromInv packets") { f ->
                    val pkts = f.packets.filter { it.first == Msg.RezSingleAttachmentFromInv }
                    pkts.takeIf { it.size == 2 }?.map { decodeRezSingleAttachment(it.second).itemId }
                }
                assertEquals(setOf(validObjTargetId, validMeshTargetId), rezzedIds.toSet())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun folderWearUsesSharedValidatorToSkipCyclicBrokenAndTrashedAttachmentLinks(): Unit = runBlocking {
        val validTargetId = UUID.fromString("10000000-0000-4000-8000-000000000841")
        val trashedTargetId = UUID.fromString("10000000-0000-4000-8000-000000000842")
        val validLinkId = UUID.fromString("30000000-0000-4000-8000-000000000841")
        val trashedLinkId = UUID.fromString("30000000-0000-4000-8000-000000000842")
        val zeroLinkId = UUID.fromString("30000000-0000-4000-8000-000000000843")
        val selfCycleLinkId = UUID.fromString("30000000-0000-4000-8000-000000000844")

        val http = buildHttp(
            caps = mapOf(
                "FetchInventoryDescendents2" to "http://sim.test/inv",
                "FetchInventory2" to "http://sim.test/fetch_items",
            ),
            folderItems = mapOf(
                outfitFolderId to listOf(
                    llsdItem(validLinkId, outfitFolderId, "Valid Hat Link", ViewerSession.AT_LINK, 6, validTargetId),
                    llsdItem(trashedLinkId, outfitFolderId, "Trashed Hat Link", ViewerSession.AT_LINK, 6, trashedTargetId),
                    llsdItem(zeroLinkId, outfitFolderId, "Zero Hat Link", ViewerSession.AT_LINK, 6, Messages.NULL_UUID),
                    llsdItem(selfCycleLinkId, outfitFolderId, "Self Cycle Hat Link", ViewerSession.AT_LINK, 6, selfCycleLinkId),
                ),
            ),
            fetchableItems = mapOf(
                validTargetId to llsdItem(validTargetId, objectsId, "Valid Hat", 6, 6),
                trashedTargetId to llsdItem(trashedTargetId, trashId, "Trashed Hat", 6, 6),
            ),
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http = http, scope = scope)
            val notices = session.notices.recordIn(scope)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { "FetchInventory2" in it }

                val result = session.wearOutfitFolderResult(outfitFolderId, replace = false)
                assertTrue("Expected Success for folder with 1 valid attachment, got $result", result is OutfitActionResult.Success)
                assertEquals(1, (result as OutfitActionResult.Success).itemCount)

                val _ = notices.awaitStateValue(what = "3 skipped broken outfit links notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Skipped 3 broken outfit links" in it.text }
                }
                val rezzedIds = sim.awaitState(what = "RezMultipleAttachmentsFromInv for valid hat") { f ->
                    f.packets.filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                        .takeIf { it.isNotEmpty() }
                        ?.flatMap { decodeRezMultipleAttachments(it.second) }
                }
                assertEquals(listOf(validTargetId), rezzedIds)
                assertTrue(validTargetId in session.wornAttachmentIds.value)
                assertFalse(trashedTargetId in session.wornAttachmentIds.value)
                assertFalse(selfCycleLinkId in session.wornAttachmentIds.value)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
