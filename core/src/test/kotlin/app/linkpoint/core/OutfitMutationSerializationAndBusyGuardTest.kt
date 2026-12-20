package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.OutfitFolderAction
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class OutfitMutationSerializationAndBusyGuardTest {

    private inner class FakeOutfitSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val detachedAttachments = CopyOnWriteArrayList<UUID>()
        val rezzedAttachments = CopyOnWriteArrayList<UUID>()
        val agentIsNowWearingCount = AtomicInteger(0)
        val activitySignal = TestSignal()

        @Volatile var running = true
        private var seq = 0

        @Volatile private var client: SocketAddress? = null

        private val thread = Thread {
            val buf = ByteArray(8192)
            while (running) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                client = dp.socketAddress
                val p = PacketCodec.decode(buf, dp.length)
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent).uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 25f).vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1000L * 256L))
                                    .u32(0).u16(0)
                                    .toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.AgentWearablesRequest -> {
                        val r = WireReader(p.body)
                        val reqAgent = r.uuid()
                        val reqSession = r.uuid()
                        send(simAgentWearablesUpdate(reqAgent, reqSession, serialNum = 1L, wearables = emptyList()))
                    }

                    Msg.AgentIsNowWearing -> {
                        agentIsNowWearingCount.incrementAndGet()
                    }

                    Msg.DetachAttachmentIntoInv -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        val itemId = r.uuid()
                        detachedAttachments += itemId
                    }

                    Msg.RezSingleAttachmentFromInv -> {
                        val r = WireReader(p.body)
                        r.uuid() // AgentID
                        r.uuid() // SessionID
                        val itemId = r.uuid()
                        rezzedAttachments += itemId
                    }

                    Msg.RezMultipleAttachmentsFromInv -> {
                        val r = WireReader(p.body)
                        r.uuid() // AgentID
                        r.uuid() // SessionID
                        r.uuid() // CompoundMsgID
                        r.u8() // TotalObjects
                        r.u8() // FirstDetachAll
                        val count = r.u8()
                        repeat(count) {
                            val itemId = r.uuid()
                            r.uuid() // OwnerID
                            r.u8() // AttachmentPt
                            r.u32() // ItemFlags
                            r.u32() // GroupMask
                            r.u32() // EveryoneMask
                            r.u32() // NextOwnerMask
                            val _ = r.str1()
                            val _ = r.str1()
                            rezzedAttachments += itemId
                        }
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(agent).u8(1).uuid(UUID(0, 0)).toByteArray(),
                                true,
                            ),
                        )
                    }
                }
                activitySignal.signal()
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun inject(m: Outgoing) = send(m)

        @Synchronized
        private fun send(m: Outgoing, zero: Boolean = false) {
            val c = client ?: return
            val s = ++seq
            val flags = if (m.reliable) PacketFlags.RELIABLE else 0
            val bytes = if (zero) PacketCodec.encodeZeroCoded(s, flags, m.id, m.body) else PacketCodec.encode(s, flags, m.id, m.body)
            socket.send(DatagramPacket(bytes, bytes.size, c))
        }

        override fun close() {
            running = false
            socket.close()
        }
    }

    private fun fakeHttp(
        handler: suspend (method: String, url: String, contentType: String?, body: ByteArray?) -> HttpResponse,
    ): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = handler("GET", url, null, null)

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = handler("POST", url, contentType, body)

        override suspend fun delete(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = handler("DELETE", url, null, null)

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            contentType: String?,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = handler(method, url, contentType, body)
    }

    private fun simAgentWearablesUpdate(
        agentId: UUID,
        sessionId: UUID,
        serialNum: Long,
        wearables: List<WornWearable>,
    ): Outgoing {
        val w = WireWriter().uuid(agentId).uuid(sessionId).u32(serialNum).u8(wearables.size)
        for (wearable in wearables) {
            w.uuid(wearable.itemId).uuid(wearable.assetId).u8(wearable.type.code)
        }
        return Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), reliable = true)
    }

    private fun encodeOwnerSay(
        sourceId: UUID,
        ownerId: UUID,
        fromName: String,
        message: String,
    ): Outgoing = Outgoing(
        Msg.ChatFromSimulator,
        WireWriter()
            .str1(fromName)
            .uuid(sourceId)
            .uuid(ownerId)
            .u8(2) // CHAT_SOURCE_OBJECT
            .u8(8) // CHAT_TYPE_OWNER
            .u8(1) // AUDIBLE_FULLY
            .vec3(128f, 128f, 25f)
            .str2(message)
            .toByteArray(),
        true,
    )

    private fun buildLogin(
        sim: FakeOutfitSim,
        rootId: UUID,
        cofId: UUID,
        myOutfitsId: UUID,
        extraFolders: List<InventoryFolder>,
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Ava",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256000,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        mfaHash = null,
        raw = emptyMap(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, 1),
            InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
        ) + extraFolders,
    )

    private fun aisCreateFolderResponse(newFolderId: UUID, name: String): ByteArray = Llsd.toXml(
        mapOf(
            "_embedded" to mapOf(
                "categories" to mapOf(
                    newFolderId.toString() to mapOf(
                        "category_id" to newFolderId,
                        "name" to name,
                        "type_default" to 47,
                        "version" to 1,
                    ),
                ),
            ),
        ),
    ).toByteArray(Charsets.UTF_8)

    private fun aisCreateLinksResponse(requestBody: ByteArray?): ByteArray {
        val parsed = requestBody?.let { runCatching { Llsd.parseXml(it) as? Map<*, *> }.getOrNull() }
        val reqLinks = (parsed?.get("links") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        if (reqLinks.isEmpty()) {
            return """{"item_id":"${UUID.randomUUID()}"}""".toByteArray(Charsets.UTF_8)
        }
        val linkEntries = reqLinks.associate { entry ->
            val linkId = UUID.randomUUID()
            val linkedId = entry["linked_id"] ?: Messages.NULL_UUID
            linkId.toString() to mapOf(
                "item_id" to linkId,
                "linked_id" to linkedId,
            )
        }
        return Llsd.toXml(mapOf("_embedded" to mapOf("links" to linkEntries))).toByteArray(Charsets.UTF_8)
    }

    private fun llsdFolderResponse(
        folderId: UUID,
        items: List<InventoryItem>,
    ): ByteArray {
        val itemMaps = items.map { item ->
            mapOf(
                "item_id" to item.id,
                "parent_id" to folderId,
                "name" to item.name,
                "desc" to item.description,
                "type" to item.assetType,
                "inv_type" to item.invType,
                "flags" to item.flags,
                "asset_id" to (item.assetId ?: Messages.NULL_UUID),
            )
        }
        val payload = mapOf(
            "folders" to listOf(
                mapOf(
                    "folder_id" to folderId,
                    "categories" to emptyList<Any>(),
                    "items" to itemMaps,
                ),
            ),
        )
        return Llsd.toXml(payload).toByteArray(Charsets.UTF_8)
    }

    @Test
    fun concurrentSaveAndUpdateInPlaceWaitForActiveSwapAndSnapshotPostSwapState() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()
        val existingSavedId = UUID.randomUUID()
        val createdSaveFolderId = UUID.randomUUID()

        val shapeId = UUID.randomUUID()
        val oldShirtId = UUID.randomUUID()
        val cofShapeLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = cofId,
            name = "Base Shape",
            description = "",
            assetType = 24,
            invType = 18,
            flags = WearableType.SHAPE.code,
            assetId = shapeId,
        )
        val cofOldShirtLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = cofId,
            name = "Old Shirt",
            description = "",
            assetType = 24,
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = oldShirtId,
        )
        val newShirtA = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitAId,
            name = "Post Swap Shirt",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = UUID.randomUUID(),
        )
        val newAttachA = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitAId,
            name = "Post Swap Hat",
            description = "",
            assetType = 6,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
        )

        val swapFetchEntered = CompletableDeferred<Unit>()
        val releaseSwapFetch = CompletableDeferred<Unit>()
        val saveFolderCreated = CompletableDeferred<Unit>()
        val linkedTargetsByFolder = CopyOnWriteArrayList<Pair<String, String>>()

        FakeOutfitSim().use { sim ->
            val http = fakeHttp { method, url, _, body ->
                when {
                    url == "http://sim.test/seed" -> {
                        val resp = Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8)
                        HttpResponse(200, resp)
                    }

                    url == "http://sim.test/fetch" -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        when {
                            reqText.contains(outfitAId.toString()) -> {
                                val _ = swapFetchEntered.complete(Unit)
                                releaseSwapFetch.await()
                                HttpResponse(200, llsdFolderResponse(outfitAId, listOf(newShirtA, newAttachA)))
                            }

                            reqText.contains(existingSavedId.toString()) ->
                                HttpResponse(200, llsdFolderResponse(existingSavedId, emptyList()))

                            else -> HttpResponse(200, llsdFolderResponse(cofId, listOf(cofShapeLink, cofOldShirtLink)))
                        }
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") -> {
                        val targetFolder = url.substringAfter("http://sim.test/ais/category/")
                            .substringBefore("/")
                            .substringBefore("?")
                        val payload = body?.toString(Charsets.UTF_8).orEmpty()
                        if (payload.contains("<key>categories</key>")) {
                            val _ = saveFolderCreated.complete(Unit)
                            HttpResponse(200, aisCreateFolderResponse(createdSaveFolderId, "Saved Post Swap"))
                        } else {
                            linkedTargetsByFolder += targetFolder to payload
                            HttpResponse(200, aisCreateLinksResponse(body))
                        }
                    }

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") ->
                        HttpResponse(200, ByteArray(0))

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim = sim,
                        rootId = rootId,
                        cofId = cofId,
                        myOutfitsId = myOutfitsId,
                        extraFolders = listOf(
                            InventoryFolder(outfitAId, myOutfitsId, "Outfit A", 47, 1),
                            InventoryFolder(existingSavedId, myOutfitsId, "Target Saved", 47, 1),
                        ),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                session.fetchInventoryFolder(cofId)

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID()),
                            WornWearable(WearableType.SHIRT, oldShirtId, UUID.randomUUID()),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "initial wearables") { WearableType.SHIRT in it }
                assertFalse(session.isOutfitMutationBusy.value)

                val swapJob = async { session.wearOutfitFolderResult(outfitAId, replace = true) }
                withTimeout(5_000L) { swapFetchEntered.await() }
                assertTrue("isOutfitMutationBusy must be true while swap holds lock", session.isOutfitMutationBusy.value)

                // Start both saveCurrentOutfitResult and updateCurrentOutfitInPlace while swap is in flight.
                val saveJob = async { session.saveCurrentOutfitResult("Saved Post Swap") }
                val updateJob = async { session.updateCurrentOutfitInPlace(existingSavedId) }

                assertFalse("Save must wait for outfitMutationMutex before creating folder", saveFolderCreated.isCompleted)

                val _ = releaseSwapFetch.complete(Unit)
                val swapRes = withTimeout(5_000L) { swapJob.await() }
                val saveRes = withTimeout(5_000L) { saveJob.await() }
                val updateRes = withTimeout(5_000L) { updateJob.await() }

                assertTrue("Swap must succeed, got $swapRes", swapRes is OutfitActionResult.Success)
                assertTrue("Save must succeed, got $saveRes", saveRes is SaveOutfitResult.Success)
                assertTrue("Update in place must succeed, got $updateRes", updateRes is OutfitActionResult.Success)
                assertFalse("isOutfitMutationBusy must clear after queued mutations complete", session.isOutfitMutationBusy.value)
                assertNull(session.activeOutfitOperationFolderId.value)

                val savedLinksPayload = linkedTargetsByFolder
                    .filter { it.first == createdSaveFolderId.toString() }
                    .joinToString("\n") { it.second }
                assertTrue("Saved outfit must include post-swap shirt", savedLinksPayload.contains(newShirtA.id.toString()))
                assertTrue("Saved outfit must include post-swap hat", savedLinksPayload.contains(newAttachA.id.toString()))
                assertFalse("Saved outfit must not include stale pre-swap shirt", savedLinksPayload.contains(oldShirtId.toString()))

                val updatedLinksPayload = linkedTargetsByFolder
                    .filter { it.first == existingSavedId.toString() }
                    .joinToString("\n") { it.second }
                assertTrue("Updated outfit must include post-swap shirt", updatedLinksPayload.contains(newShirtA.id.toString()))
                assertTrue("Updated outfit must include post-swap hat", updatedLinksPayload.contains(newAttachA.id.toString()))
                assertFalse("Updated outfit must not include stale pre-swap shirt", updatedLinksPayload.contains(oldShirtId.toString()))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun unloadedLinkWearQueuesBehindActiveOutfitOperationInsteadOfFailingBusy() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()
        val shapeId = UUID.randomUUID()
        val queuedTargetId = UUID.randomUUID()
        val queuedLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Queued Hat Link",
            description = "",
            assetType = ViewerSession.AT_LINK,
            invType = 6,
            flags = 0,
            assetId = queuedTargetId,
        )
        val resolvedAttachment = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Resolved Sword",
            description = "",
            assetType = 6,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
        )
        val cofShapeLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = cofId,
            name = "Base Shape",
            description = "",
            assetType = 24,
            invType = 18,
            flags = WearableType.SHAPE.code,
            assetId = shapeId,
        )
        val swapFetchEntered = CompletableDeferred<Unit>()
        val releaseSwapFetch = CompletableDeferred<Unit>()

        FakeOutfitSim().use { sim ->
            val http = fakeHttp { method, url, _, body ->
                when {
                    url == "http://sim.test/seed" -> {
                        val resp = Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "FetchInventory2" to "http://sim.test/fetch_items",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8)
                        HttpResponse(200, resp)
                    }

                    url == "http://sim.test/fetch" -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        if (reqText.contains(outfitAId.toString())) {
                            val _ = swapFetchEntered.complete(Unit)
                            releaseSwapFetch.await()
                            HttpResponse(200, llsdFolderResponse(outfitAId, emptyList()))
                        } else {
                            HttpResponse(200, llsdFolderResponse(cofId, listOf(cofShapeLink)))
                        }
                    }

                    url == "http://sim.test/fetch_items" -> {
                        val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                        val reqIds = (req["items"] as List<*>).map { (it as Map<*, *>)["item_id"] as UUID }
                        val found = reqIds.filter { it == queuedTargetId }.map { id ->
                            mapOf<String, Any?>(
                                "item_id" to id,
                                "parent_id" to rootId,
                                "name" to "Queued Hat",
                                "desc" to "",
                                "type" to 6,
                                "inv_type" to 6,
                                "flags" to 7,
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf(
                                    "owner_id" to sim.agent,
                                    "owner_mask" to 0x7FFF_FFFF,
                                    "group_mask" to 0,
                                    "everyone_mask" to 0,
                                    "next_owner_mask" to 0x0008_0000,
                                ),
                            )
                        }
                        HttpResponse(200, Llsd.toXml(mapOf("items" to found)).toByteArray(Charsets.UTF_8))
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") ->
                        HttpResponse(200, aisCreateLinksResponse(body))

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") ->
                        HttpResponse(200, ByteArray(0))

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim = sim,
                        rootId = rootId,
                        cofId = cofId,
                        myOutfitsId = myOutfitsId,
                        extraFolders = listOf(InventoryFolder(outfitAId, myOutfitsId, "Outfit A", 47, 1)),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { it["FetchInventory2"] != null }
                session.fetchInventoryFolder(cofId)

                val swapJob = async { session.wearOutfitFolderResult(outfitAId, replace = true) }
                withTimeout(5_000L) { swapFetchEntered.await() }
                assertTrue(session.isOutfitMutationBusy.value)

                // The unloaded link only needs a background prefetch; its
                // mutation serializes behind the active operation, so it
                // queues with Success instead of the busy error, and nothing
                // is rezzed while the operation still holds the guard.
                val queued = session.wearItemResult(queuedLink, replace = false)
                assertTrue("Unloaded-link wear must queue behind the active operation, got $queued", queued is OutfitActionResult.Success)
                assertTrue("Queued wear must not rez while the guard is held", sim.rezzedAttachments.isEmpty())

                // A resolved item would mutate immediately, so the user
                // operation guard still fails it fast.
                val guarded = session.attachInventoryItemResult(resolvedAttachment)
                assertTrue("Resolved attach must still fail fast while locked, got $guarded", guarded is OutfitActionResult.Failed)
                assertTrue(
                    "Guard reason should indicate busy, got '${(guarded as OutfitActionResult.Failed).reason}'",
                    guarded.reason.contains("in progress", ignoreCase = true),
                )

                val _ = releaseSwapFetch.complete(Unit)
                val _ = withTimeout(5_000L) { swapJob.await() }

                // Once the active operation finishes, the queued prefetch
                // completion runs and rezzes the fetched target.
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "queued target rezzed") {
                    queuedTargetId in sim.rezzedAttachments
                }
                val _ = session.isOutfitMutationBusy.awaitState(what = "busy cleared after queued wear") { !it }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun synchronousMutationsFailFastWhenMutexIsLockedAndLeaveStateUnchanged() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()

        val shapeId = UUID.randomUUID()
        val shirt1Id = UUID.randomUUID()
        val shirt2Id = UUID.randomUUID()
        val extraJacket = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Extra Jacket",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.JACKET.code,
            assetId = UUID.randomUUID(),
        )
        val extraAttachment = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Extra Sword",
            description = "",
            assetType = 6,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
        )
        val wornShirtItem = InventoryItem(
            id = shirt1Id,
            parentId = rootId,
            name = "Shirt One",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = UUID.randomUUID(),
        )
        val cofShapeLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = cofId,
            name = "Base Shape",
            description = "",
            assetType = 24,
            invType = 18,
            flags = WearableType.SHAPE.code,
            assetId = shapeId,
        )

        val swapFetchEntered = CompletableDeferred<Unit>()
        val releaseSwapFetch = CompletableDeferred<Unit>()

        FakeOutfitSim().use { sim ->
            val http = fakeHttp { method, url, _, body ->
                when {
                    url == "http://sim.test/seed" -> {
                        val resp = Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8)
                        HttpResponse(200, resp)
                    }

                    url == "http://sim.test/fetch" -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        if (reqText.contains(outfitAId.toString())) {
                            val _ = swapFetchEntered.complete(Unit)
                            releaseSwapFetch.await()
                            HttpResponse(200, llsdFolderResponse(outfitAId, emptyList()))
                        } else {
                            HttpResponse(200, llsdFolderResponse(cofId, listOf(cofShapeLink)))
                        }
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") ->
                        HttpResponse(200, aisCreateLinksResponse(body))

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") ->
                        HttpResponse(200, ByteArray(0))

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim = sim,
                        rootId = rootId,
                        cofId = cofId,
                        myOutfitsId = myOutfitsId,
                        extraFolders = listOf(InventoryFolder(outfitAId, myOutfitsId, "Outfit A", 47, 1)),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                session.fetchInventoryFolder(cofId)

                val initialWearables = listOf(
                    WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID(), "Base Shape"),
                    WornWearable(WearableType.SHIRT, shirt1Id, UUID.randomUUID(), "Shirt One"),
                    WornWearable(WearableType.SHIRT, shirt2Id, UUID.randomUUID(), "Shirt Two"),
                )
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = initialWearables,
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "2 worn shirts") {
                    (it[WearableType.SHIRT]?.size ?: 0) == 2
                }

                val notices = CopyOnWriteArrayList<ViewerNotice>()
                val noticeJob = launch {
                    session.notices.collect { notices += it }
                }

                val wearablesSnapshotBefore = session.wornWearables.value
                val cofSnapshotBefore = session.inventory.value.items[cofId].orEmpty()

                val swapJob = async { session.wearOutfitFolderResult(outfitAId, replace = true) }
                withTimeout(5_000L) { swapFetchEntered.await() }
                assertTrue(session.isOutfitMutationBusy.value)

                val results = listOf(
                    "wearItemResult" to session.wearItemResult(extraJacket),
                    "takeOffWearableResult" to session.takeOffWearableResult(WearableType.SHIRT),
                    "takeOffWearableItemResult" to session.takeOffWearableItemResult(shirt1Id),
                    "moveWearableLayerResult" to session.moveWearableLayerResult(shirt1Id, 1),
                    "takeOffOrDetachItemResult" to session.takeOffOrDetachItemResult(wornShirtItem),
                    "removeAllClothesResult" to session.removeAllClothesResult(),
                    "attachInventoryItemResult" to session.attachInventoryItemResult(extraAttachment),
                    "detachInventoryItemResult" to session.detachInventoryItemResult(extraAttachment.id),
                    "detachAllAttachmentsResult" to session.detachAllAttachmentsResult(),
                    "detachWornObjectResult" to session.detachWornObjectResult(1001L),
                )

                for ((name, result) in results) {
                    assertTrue("$name must fail fast with Failed while locked, got $result", result is OutfitActionResult.Failed)
                    val reason = (result as OutfitActionResult.Failed).reason
                    assertTrue("$name reason should indicate busy, got '$reason'", reason.contains("in progress", ignoreCase = true))
                }

                // State must remain completely unchanged.
                yield()
                assertEquals(wearablesSnapshotBefore, session.wornWearables.value)
                assertEquals(cofSnapshotBefore, session.inventory.value.items[cofId].orEmpty())
                assertTrue("Expected busy error notices to be emitted", notices.any { it is ViewerNotice.Error && it.text.contains("in progress", ignoreCase = true) })

                val _ = releaseSwapFetch.complete(Unit)
                val _ = withTimeout(5_000L) { swapJob.await() }
                assertFalse(session.isOutfitMutationBusy.value)
                noticeJob.cancel()
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun bulkWearAndDetachAndRlvaSharedFolderSerializeWithSwapWithoutSelfRejection() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()
        val rlvRootId = UUID.randomUUID()
        val rlvSubId = UUID.randomUUID()

        val shapeId = UUID.randomUUID()
        val cofShapeLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = cofId,
            name = "Base Shape",
            description = "",
            assetType = 24,
            invType = 18,
            flags = WearableType.SHAPE.code,
            assetId = shapeId,
        )
        val outfitShirt = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitAId,
            name = "Outfit Shirt",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = UUID.randomUUID(),
        )
        val bulkJacket = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Bulk Jacket",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.JACKET.code,
            assetId = UUID.randomUUID(),
        )
        val rlvPants = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rlvSubId,
            name = "RLV Pants",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.PANTS.code,
            assetId = UUID.randomUUID(),
        )

        val swapFetchEntered = CompletableDeferred<Unit>()
        val releaseSwapFetch = CompletableDeferred<Unit>()

        FakeOutfitSim().use { sim ->
            val http = fakeHttp { method, url, _, body ->
                when {
                    url == "http://sim.test/seed" -> {
                        val resp = Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8)
                        HttpResponse(200, resp)
                    }

                    url == "http://sim.test/fetch" -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        when {
                            reqText.contains(outfitAId.toString()) -> {
                                val _ = swapFetchEntered.complete(Unit)
                                releaseSwapFetch.await()
                                HttpResponse(200, llsdFolderResponse(outfitAId, listOf(outfitShirt)))
                            }

                            reqText.contains(rlvSubId.toString()) ->
                                HttpResponse(200, llsdFolderResponse(rlvSubId, listOf(rlvPants)))

                            reqText.contains(rlvRootId.toString()) ->
                                HttpResponse(200, llsdFolderResponse(rlvRootId, emptyList()))

                            else -> HttpResponse(200, llsdFolderResponse(cofId, listOf(cofShapeLink)))
                        }
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") ->
                        HttpResponse(200, aisCreateLinksResponse(body))

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") ->
                        HttpResponse(200, ByteArray(0))

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim = sim,
                        rootId = rootId,
                        cofId = cofId,
                        myOutfitsId = myOutfitsId,
                        extraFolders = listOf(
                            InventoryFolder(outfitAId, myOutfitsId, "Outfit A", 47, 1),
                            InventoryFolder(rlvRootId, rootId, "#RLV", -1, 1),
                            InventoryFolder(rlvSubId, rlvRootId, "ExtraPants", -1, 1),
                        ),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                session.fetchInventoryFolder(cofId)
                session.setRlvaEnabled(true)

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID())),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "worn shape") { WearableType.SHAPE in it }

                // Start outfit swap and suspend mid-fetch.
                val swapJob = async { session.wearOutfitFolderResult(outfitAId, replace = true) }
                withTimeout(5_000L) { swapFetchEntered.await() }
                assertTrue(session.isOutfitMutationBusy.value)

                // Queue bulk wear and RLVa @attachover while swap holds mutex.
                val bulkWearJob = async { session.wearOrAddItemsBulkAsync(listOf(bulkJacket)) }
                sim.inject(
                    encodeOwnerSay(
                        sourceId = UUID.randomUUID(),
                        ownerId = sim.agent,
                        fromName = "RLV Relay",
                        message = "@attachover:ExtraPants=force",
                    ),
                )

                val _ = releaseSwapFetch.complete(Unit)
                val swapRes = withTimeout(5_000L) { swapJob.await() }
                val bulkRes = withTimeout(5_000L) { bulkWearJob.await() }

                assertTrue("Swap must succeed, got $swapRes", swapRes is OutfitActionResult.Success)
                assertEquals("Bulk wear must succeed without self-rejecting", 1, bulkRes.succeeded)
                assertEquals(0, bulkRes.failed)

                // Wait for RLVa shared attach to finish wearing RLV Pants after swap + bulk wear.
                val _ = session.wornWearables.awaitState(what = "RLV pants worn") {
                    it[WearableType.PANTS]?.any { w -> w.itemId == rlvPants.id } == true
                }
                assertEquals(listOf(outfitShirt.id), session.wornWearables.value[WearableType.SHIRT]?.map { it.itemId })
                assertEquals(listOf(bulkJacket.id), session.wornWearables.value[WearableType.JACKET]?.map { it.itemId })

                // Bulk detach must also work without self-rejecting and clear busy state.
                val detachRes = withTimeout(5_000L) { session.detachItemsBulkAsync(listOf(bulkJacket)) }
                assertEquals(1, detachRes.succeeded)
                assertEquals(0, detachRes.failed)
                assertNull(session.wornWearables.value[WearableType.JACKET])

                // RLVa shared detach must remove RLV Pants cleanly.
                sim.inject(
                    encodeOwnerSay(
                        sourceId = UUID.randomUUID(),
                        ownerId = sim.agent,
                        fromName = "RLV Relay",
                        message = "@detach:ExtraPants=force",
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "RLV pants detached") {
                    WearableType.PANTS !in it
                }
                val _ = session.isOutfitMutationBusy.awaitState(what = "busy cleared after RLV detach") { !it }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun isOutfitMutationBusyClearsOnCancellationAndDisconnect() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()

        val fetchEntered = CompletableDeferred<Unit>()
        val neverRelease = CompletableDeferred<Unit>()

        FakeOutfitSim().use { sim ->
            val http = fakeHttp { _, url, _, body ->
                when {
                    url == "http://sim.test/seed" -> {
                        val resp = Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8)
                        HttpResponse(200, resp)
                    }

                    url == "http://sim.test/fetch" -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        if (reqText.contains(outfitAId.toString())) {
                            val _ = fetchEntered.complete(Unit)
                            neverRelease.await()
                            HttpResponse(200, llsdFolderResponse(outfitAId, emptyList()))
                        } else {
                            HttpResponse(200, llsdFolderResponse(cofId, emptyList()))
                        }
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim = sim,
                        rootId = rootId,
                        cofId = cofId,
                        myOutfitsId = myOutfitsId,
                        extraFolders = listOf(InventoryFolder(outfitAId, myOutfitsId, "Outfit A", 47, 1)),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }

                val job = launch {
                    val _ = session.wearOutfitFolderResult(outfitAId, replace = true)
                }
                withTimeout(5_000L) { fetchEntered.await() }
                assertTrue(session.isOutfitMutationBusy.value)
                assertEquals(outfitAId, session.activeOutfitOperationFolderId.value)

                job.cancel()
                withTimeout(5_000L) { job.join() }
                assertFalse("isOutfitMutationBusy must clear on cancellation", session.isOutfitMutationBusy.value)
                assertNull(session.activeOutfitOperationFolderId.value)

                // Verify disconnect also resets busy state.
                val job2 = launch {
                    val _ = session.wearOutfitFolderResult(outfitAId, replace = true)
                }
                val _ = session.isOutfitMutationBusy.awaitState(what = "busy on second swap") { it }
                session.logout()
                assertFalse("isOutfitMutationBusy must clear on disconnect", session.isOutfitMutationBusy.value)
                assertNull(session.activeOutfitOperationFolderId.value)
                job2.cancel()
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun renameDeleteAndRemoveItemLinkRejectWhenBusyAndExposeActiveFolder() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()
        val outfitBId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()

        val shirtTargetId = UUID.randomUUID()
        val shirtLinkId = UUID.randomUUID()
        val shirtLink = InventoryItem(
            id = shirtLinkId,
            parentId = outfitBId,
            name = "Outfit Shirt",
            description = "",
            assetType = 24, // AT_LINK
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = shirtTargetId,
        )

        val wearFetchEntered = CompletableDeferred<Unit>()
        val releaseWearFetch = CompletableDeferred<Unit>()
        val renameEntered = CompletableDeferred<Unit>()
        val releaseRename = CompletableDeferred<Unit>()
        val itemDeleteEntered = CompletableDeferred<Unit>()
        val releaseItemDelete = CompletableDeferred<Unit>()
        val folderPurgeEntered = CompletableDeferred<Unit>()
        val releaseFolderPurge = CompletableDeferred<Unit>()

        FakeOutfitSim().use { sim ->
            val http = fakeHttp { method, url, _, body ->
                when {
                    url == "http://sim.test/seed" -> {
                        val resp = Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8)
                        HttpResponse(200, resp)
                    }

                    url == "http://sim.test/fetch" -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        when {
                            reqText.contains(outfitAId.toString()) -> {
                                val _ = wearFetchEntered.complete(Unit)
                                releaseWearFetch.await()
                                HttpResponse(200, llsdFolderResponse(outfitAId, emptyList()))
                            }

                            reqText.contains(outfitBId.toString()) ->
                                HttpResponse(200, llsdFolderResponse(outfitBId, listOf(shirtLink)))

                            else -> HttpResponse(200, llsdFolderResponse(cofId, emptyList()))
                        }
                    }

                    method == "PATCH" && url == "http://sim.test/ais/category/$outfitBId" -> {
                        val _ = renameEntered.complete(Unit)
                        releaseRename.await()
                        HttpResponse(200, Llsd.toXml(mapOf("category_id" to outfitBId.toString())).toByteArray(Charsets.UTF_8))
                    }

                    method == "DELETE" && url == "http://sim.test/ais/item/$shirtLinkId" -> {
                        val _ = itemDeleteEntered.complete(Unit)
                        releaseItemDelete.await()
                        HttpResponse(200, ByteArray(0))
                    }

                    method == "DELETE" && url == "http://sim.test/ais/category/$outfitBId/children" -> {
                        val _ = folderPurgeEntered.complete(Unit)
                        releaseFolderPurge.await()
                        HttpResponse(200, ByteArray(0))
                    }

                    method == "DELETE" && url == "http://sim.test/ais/category/$outfitBId" ->
                        HttpResponse(200, ByteArray(0))

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim = sim,
                        rootId = rootId,
                        cofId = cofId,
                        myOutfitsId = myOutfitsId,
                        extraFolders = listOf(
                            InventoryFolder(outfitAId, myOutfitsId, "Outfit A", 47, 1),
                            InventoryFolder(outfitBId, myOutfitsId, "Outfit B", 47, 1),
                            InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
                        ),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                session.fetchInventoryFolder(outfitBId)

                // 1. While wearOutfitFolderResult holds outfitMutationMutex, rename/delete/removeLink reject immediately.
                val wearJob = async { session.wearOutfitFolderResult(outfitAId, replace = true) }
                withTimeout(5_000L) { wearFetchEntered.await() }
                assertTrue(session.isOutfitMutationBusy.value)
                assertEquals(outfitAId, session.activeOutfitOperationFolderId.value)

                val busyRename = session.renameInventoryFolderResult(outfitBId, "Blocked Rename")
                assertTrue("Expected Failed while busy, got $busyRename", busyRename is OutfitActionResult.Failed)
                val busyDelete = session.deleteInventoryFolderResult(outfitBId)
                assertTrue("Expected Failed while busy, got $busyDelete", busyDelete is OutfitActionResult.Failed)
                val busyRemoveLink = session.removeOutfitItemLinkResult(shirtLinkId)
                assertTrue("Expected Failed while busy, got $busyRemoveLink", busyRemoveLink is OutfitActionResult.Failed)

                val _ = releaseWearFetch.complete(Unit)
                val _ = withTimeout(5_000L) { wearJob.await() }
                assertFalse(session.isOutfitMutationBusy.value)
                assertNull(session.activeOutfitOperationFolderId.value)

                // 2. renameInventoryFolderResult acquires lock, exposes busy & folderId, and blocks overlapping calls.
                val renameJob = async { session.renameInventoryFolderResult(outfitBId, "Outfit B Renamed") }
                withTimeout(5_000L) { renameEntered.await() }
                assertTrue(session.isOutfitMutationBusy.value)
                assertEquals(outfitBId, session.activeOutfitOperationFolderId.value)
                assertTrue(session.removeOutfitItemLinkResult(shirtLinkId) is OutfitActionResult.Failed)
                val _ = releaseRename.complete(Unit)
                val renameRes = withTimeout(5_000L) { renameJob.await() }
                assertTrue("Expected rename success, got $renameRes", renameRes is OutfitActionResult.Success)
                assertFalse(session.isOutfitMutationBusy.value)
                assertNull(session.activeOutfitOperationFolderId.value)
                assertEquals("Outfit B Renamed", session.inventory.value.folders[outfitBId]?.name)

                // 3. removeOutfitItemLinkResult acquires lock, resolves parent folderId when omitted, and blocks overlapping calls.
                val removeLinkJob = async { session.removeOutfitItemLinkResult(shirtLinkId) }
                withTimeout(5_000L) { itemDeleteEntered.await() }
                assertTrue(session.isOutfitMutationBusy.value)
                assertEquals(outfitBId, session.activeOutfitOperationFolderId.value)
                assertTrue(session.deleteInventoryFolderResult(outfitBId) is OutfitActionResult.Failed)
                val _ = releaseItemDelete.complete(Unit)
                val removeLinkRes = withTimeout(5_000L) { removeLinkJob.await() }
                assertTrue("Expected link removal success, got $removeLinkRes", removeLinkRes is OutfitActionResult.Success)
                assertFalse(session.isOutfitMutationBusy.value)
                assertNull(session.activeOutfitOperationFolderId.value)
                assertNull(session.inventory.value.findItem(shirtLinkId))

                // 4. deleteInventoryFolderResult acquires lock, exposes busy & folderId, and blocks overlapping calls.
                val deleteJob = async { session.deleteInventoryFolderResult(outfitBId) }
                withTimeout(5_000L) { folderPurgeEntered.await() }
                assertTrue(session.isOutfitMutationBusy.value)
                assertEquals(outfitBId, session.activeOutfitOperationFolderId.value)
                assertTrue(session.renameInventoryFolderResult(outfitBId, "Too Late") is OutfitActionResult.Failed)
                val _ = releaseFolderPurge.complete(Unit)
                val deleteRes = withTimeout(5_000L) { deleteJob.await() }
                assertTrue("Expected delete success, got $deleteRes", deleteRes is OutfitActionResult.Success)
                assertFalse(session.isOutfitMutationBusy.value)
                assertNull(session.activeOutfitOperationFolderId.value)
                assertNull(session.inventory.value.folders[outfitBId])
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun deleteInventoryFolderResultCannotOverlapWithWearOutfitFolderResultOnCofLinks() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()
        val outfitBId = UUID.randomUUID()
        val shapeId = UUID.randomUUID()
        val outfitBShirt = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitBId,
            name = "Outfit B Shirt",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = UUID.randomUUID(),
        )
        val cofShapeLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = cofId,
            name = "Shape",
            description = "",
            assetType = 24,
            invType = 18,
            flags = WearableType.SHAPE.code,
            assetId = shapeId,
        )
        val cofOutfitALinkId = UUID.randomUUID()
        val cofOutfitALink = InventoryItem(
            id = cofOutfitALinkId,
            parentId = cofId,
            name = "Outfit A",
            description = "",
            assetType = ViewerSession.AT_LINK_FOLDER,
            invType = 8,
            flags = 0,
            assetId = outfitAId,
        )

        val events = CopyOnWriteArrayList<String>()
        val deletePurgeEntered = CompletableDeferred<Unit>()
        val releaseDeletePurge = CompletableDeferred<Unit>()
        val wearFetchEntered = CompletableDeferred<Unit>()

        FakeOutfitSim().use { sim ->
            val http = fakeHttp { method, url, _, body ->
                when {
                    url == "http://sim.test/seed" -> {
                        val resp = Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8)
                        HttpResponse(200, resp)
                    }

                    url == "http://sim.test/fetch" -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        when {
                            reqText.contains(outfitBId.toString()) -> {
                                events += "wear_fetch_entered"
                                val _ = wearFetchEntered.complete(Unit)
                                HttpResponse(200, llsdFolderResponse(outfitBId, listOf(outfitBShirt)))
                            }

                            else -> HttpResponse(200, llsdFolderResponse(cofId, listOf(cofShapeLink, cofOutfitALink)))
                        }
                    }

                    method == "DELETE" && url == "http://sim.test/ais/category/$outfitAId/children" -> {
                        events += "delete_purge_entered"
                        val _ = deletePurgeEntered.complete(Unit)
                        releaseDeletePurge.await()
                        events += "delete_purge_done"
                        HttpResponse(200, ByteArray(0))
                    }

                    method == "DELETE" && url == "http://sim.test/ais/category/$outfitAId" -> {
                        events += "delete_folder_done"
                        HttpResponse(200, ByteArray(0))
                    }

                    method == "DELETE" && url == "http://sim.test/ais/item/$cofOutfitALinkId" -> {
                        events += "delete_cof_folder_link"
                        HttpResponse(200, ByteArray(0))
                    }

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") ->
                        HttpResponse(200, ByteArray(0))

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") -> {
                        events += "wear_cof_create_links"
                        HttpResponse(200, aisCreateLinksResponse(body))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim = sim,
                        rootId = rootId,
                        cofId = cofId,
                        myOutfitsId = myOutfitsId,
                        extraFolders = listOf(
                            InventoryFolder(outfitAId, myOutfitsId, "Outfit A", 47, 1),
                            InventoryFolder(outfitBId, myOutfitsId, "Outfit B", 47, 1),
                        ),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                session.fetchInventoryFolder(cofId)

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID())),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "worn shape") { WearableType.SHAPE in it }

                // Start deleteInventoryFolderResult and hold it mid-purge.
                val deleteJob = async { session.deleteInventoryFolderResult(outfitAId) }
                withTimeout(5_000L) { deletePurgeEntered.await() }
                assertTrue(session.isOutfitMutationBusy.value)
                assertEquals(outfitAId, session.activeOutfitOperationFolderId.value)

                // Launch wearOutfitFolderResult concurrently; it must wait on outfitMutationMutex
                // until deleteInventoryFolderResult finishes its purge, delete, and COF link cleanup.
                val wearJob = async { session.wearOutfitFolderResult(outfitBId, replace = true) }
                yield()
                assertFalse(
                    "wearOutfitFolderResult must not enter while deleteInventoryFolderResult holds outfitMutationMutex",
                    wearFetchEntered.isCompleted,
                )

                val _ = releaseDeletePurge.complete(Unit)
                val deleteRes = withTimeout(5_000L) { deleteJob.await() }
                val wearRes = withTimeout(5_000L) { wearJob.await() }

                assertTrue("Expected delete success, got $deleteRes", deleteRes is OutfitActionResult.Success)
                assertTrue("Expected wear success, got $wearRes", wearRes is OutfitActionResult.Success)

                val deleteCofIdx = events.indexOf("delete_cof_folder_link")
                val wearFetchIdx = events.indexOf("wear_fetch_entered")
                assertTrue("Expected COF folder link cleanup to run; events=$events", deleteCofIdx >= 0)
                assertTrue(
                    "wearOutfitFolderResult must not overlap with deleteInventoryFolderResult COF cleanup; events=$events",
                    deleteCofIdx < wearFetchIdx,
                )
                assertFalse(session.isOutfitMutationBusy.value)
                assertNull(session.activeOutfitOperationFolderId.value)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsResultSerializesBehindActiveOutfitSwapAndPreservesWearables() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()
        val unpackedFolderId = UUID.randomUUID()

        val shapeId = UUID.randomUUID()
        val cofShapeLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = cofId,
            name = "Base Shape",
            description = "",
            assetType = 24,
            invType = 18,
            flags = WearableType.SHAPE.code,
            assetId = shapeId,
        )
        val outfitAShirt = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitAId,
            name = "Outfit A Shirt",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = UUID.randomUUID(),
        )
        val unpackedJacket = InventoryItem(
            id = UUID.randomUUID(),
            parentId = unpackedFolderId,
            name = "Unpacked Jacket",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.JACKET.code,
            assetId = UUID.randomUUID(),
        )
        val unpackedHat = InventoryItem(
            id = UUID.randomUUID(),
            parentId = unpackedFolderId,
            name = "Unpacked Hat",
            description = "",
            assetType = 6,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
        )

        val swapFetchEntered = CompletableDeferred<Unit>()
        val releaseSwapFetch = CompletableDeferred<Unit>()
        val cofPosts = CopyOnWriteArrayList<String>()
        val cofPostSignal = TestSignal()

        FakeOutfitSim().use { sim ->
            val http = fakeHttp { method, url, _, body ->
                when {
                    url == "http://sim.test/seed" -> {
                        val resp = Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8)
                        HttpResponse(200, resp)
                    }

                    url == "http://sim.test/fetch" -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        when {
                            reqText.contains(outfitAId.toString()) -> {
                                val _ = swapFetchEntered.complete(Unit)
                                releaseSwapFetch.await()
                                HttpResponse(200, llsdFolderResponse(outfitAId, listOf(outfitAShirt)))
                            }

                            reqText.contains(unpackedFolderId.toString()) ->
                                HttpResponse(200, llsdFolderResponse(unpackedFolderId, listOf(unpackedJacket, unpackedHat)))

                            else -> HttpResponse(200, llsdFolderResponse(cofId, listOf(cofShapeLink)))
                        }
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") -> {
                        cofPosts += body?.toString(Charsets.UTF_8).orEmpty()
                        cofPostSignal.signal()
                        HttpResponse(200, aisCreateLinksResponse(body))
                    }

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") ->
                        HttpResponse(200, ByteArray(0))

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim = sim,
                        rootId = rootId,
                        cofId = cofId,
                        myOutfitsId = myOutfitsId,
                        extraFolders = listOf(
                            InventoryFolder(outfitAId, myOutfitsId, "Outfit A", 47, 1),
                            InventoryFolder(unpackedFolderId, rootId, "Unpacked Box", 0, 1),
                        ),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                session.fetchInventoryFolder(cofId)
                session.fetchInventoryFolder(unpackedFolderId)

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID())),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "initial shape") { WearableType.SHAPE in it }

                val swapJob = async { session.wearOutfitFolderResult(outfitAId, replace = true) }
                withTimeout(5_000L) { swapFetchEntered.await() }
                assertTrue(session.isOutfitMutationBusy.value)
                assertEquals(outfitAId, session.activeOutfitOperationFolderId.value)

                val unpackWearJob = async { session.wearFolderOutfitItemsResult(unpackedFolderId) }
                yield()
                assertFalse(
                    "wearFolderOutfitItemsResult must wait for outfitMutationMutex before wearing jacket",
                    WearableType.JACKET in session.wornWearables.value,
                )
                assertFalse(
                    "wearFolderOutfitItemsResult must wait for outfitMutationMutex before rezzing hat",
                    unpackedHat.id in sim.rezzedAttachments,
                )

                val _ = releaseSwapFetch.complete(Unit)
                val swapRes = withTimeout(5_000L) { swapJob.await() }
                val unpackWearRes = withTimeout(5_000L) { unpackWearJob.await() }

                assertTrue("Swap must succeed, got $swapRes", swapRes is OutfitActionResult.Success)
                assertTrue("Unpack wear must succeed, got $unpackWearRes", unpackWearRes is OutfitActionResult.Success)
                assertEquals(2, (unpackWearRes as OutfitActionResult.Success).itemCount)

                val finalWearables = session.wornWearables.value
                assertEquals(
                    "Swap shirt must remain worn after additive folder wear",
                    listOf(outfitAShirt.id),
                    finalWearables[WearableType.SHIRT]?.map { it.itemId },
                )
                assertEquals(
                    "Unpacked jacket must be worn after lock release",
                    listOf(unpackedJacket.id),
                    finalWearables[WearableType.JACKET]?.map { it.itemId },
                )
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "unpacked hat rezzed") {
                    unpackedHat.id in sim.rezzedAttachments
                }
                cofPostSignal.awaitCondition(timeoutMs = 5_000L, what = "COF sync POSTs completed") {
                    val combined = cofPosts.joinToString("\n")
                    combined.contains(outfitAShirt.id.toString()) &&
                        combined.contains(unpackedJacket.id.toString()) &&
                        combined.contains(unpackedHat.id.toString())
                }
                val combinedCofPosts = cofPosts.joinToString("\n")
                assertTrue("COF sync must include swap shirt", combinedCofPosts.contains(outfitAShirt.id.toString()))
                assertTrue("COF sync must include unpacked jacket", combinedCofPosts.contains(unpackedJacket.id.toString()))
                assertTrue("COF sync must include unpacked hat", combinedCofPosts.contains(unpackedHat.id.toString()))
                assertFalse(session.isOutfitMutationBusy.value)
                assertNull(session.activeOutfitOperationFolderId.value)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun legacyWearFolderOutfitItemsFailsFastWhenOutfitMutationMutexIsLocked() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()
        val unpackedFolderId = UUID.randomUUID()

        val shapeId = UUID.randomUUID()
        val cofShapeLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = cofId,
            name = "Base Shape",
            description = "",
            assetType = 24,
            invType = 18,
            flags = WearableType.SHAPE.code,
            assetId = shapeId,
        )
        val unpackedJacket = InventoryItem(
            id = UUID.randomUUID(),
            parentId = unpackedFolderId,
            name = "Busy Guard Jacket",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.JACKET.code,
            assetId = UUID.randomUUID(),
        )
        val unpackedHat = InventoryItem(
            id = UUID.randomUUID(),
            parentId = unpackedFolderId,
            name = "Busy Guard Hat",
            description = "",
            assetType = 6,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
        )

        val swapFetchEntered = CompletableDeferred<Unit>()
        val releaseSwapFetch = CompletableDeferred<Unit>()

        FakeOutfitSim().use { sim ->
            val http = fakeHttp { method, url, _, body ->
                when {
                    url == "http://sim.test/seed" -> {
                        val resp = Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8)
                        HttpResponse(200, resp)
                    }

                    url == "http://sim.test/fetch" -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        when {
                            reqText.contains(outfitAId.toString()) -> {
                                val _ = swapFetchEntered.complete(Unit)
                                releaseSwapFetch.await()
                                HttpResponse(200, llsdFolderResponse(outfitAId, emptyList()))
                            }

                            reqText.contains(unpackedFolderId.toString()) ->
                                HttpResponse(200, llsdFolderResponse(unpackedFolderId, listOf(unpackedJacket, unpackedHat)))

                            else -> HttpResponse(200, llsdFolderResponse(cofId, listOf(cofShapeLink)))
                        }
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") ->
                        HttpResponse(200, aisCreateLinksResponse(body))

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") ->
                        HttpResponse(200, ByteArray(0))

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim = sim,
                        rootId = rootId,
                        cofId = cofId,
                        myOutfitsId = myOutfitsId,
                        extraFolders = listOf(
                            InventoryFolder(outfitAId, myOutfitsId, "Outfit A", 47, 1),
                            InventoryFolder(unpackedFolderId, rootId, "Unpacked Box", 0, 1),
                        ),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                session.fetchInventoryFolder(cofId)
                session.fetchInventoryFolder(unpackedFolderId)

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID())),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "initial shape") { WearableType.SHAPE in it }

                val notices = CopyOnWriteArrayList<ViewerNotice>()
                val noticeJob = launch(start = CoroutineStart.UNDISPATCHED) { session.notices.collect { notices += it } }

                val swapJob = async { session.wearOutfitFolderResult(outfitAId, replace = true) }
                withTimeout(5_000L) { swapFetchEntered.await() }
                assertTrue(session.isOutfitMutationBusy.value)

                val wearablesBefore = session.wornWearables.value
                val wearingPacketsBefore = sim.agentIsNowWearingCount.get()
                val rezzedBefore = sim.rezzedAttachments.size

                val dispatched = session.wearFolderOutfitItems(unpackedFolderId)
                assertEquals("Legacy wearFolderOutfitItems must return 0 when locked", 0, dispatched)

                yield()
                assertEquals(wearablesBefore, session.wornWearables.value)
                assertEquals("Must not send AgentIsNowWearing while locked", wearingPacketsBefore, sim.agentIsNowWearingCount.get())
                assertEquals("Must not send RezMultipleAttachmentsFromInv while locked", rezzedBefore, sim.rezzedAttachments.size)
                assertTrue(
                    "Expected OutfitOperationInProgress error notice, got $notices",
                    notices.any { it is ViewerNotice.Error && it.typedReason == SessionNoticeReason.OutfitOperationInProgress },
                )

                val _ = releaseSwapFetch.complete(Unit)
                val _ = withTimeout(5_000L) { swapJob.await() }
                assertFalse(session.isOutfitMutationBusy.value)
                noticeJob.cancel()
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsAndResultRejectCurrentOutfitAndTrashFolders() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val trashedSubfolderId = UUID.randomUUID()

        val shapeId = UUID.randomUUID()
        val cofJacket = InventoryItem(
            id = UUID.randomUUID(),
            parentId = cofId,
            name = "COF Jacket",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.JACKET.code,
            assetId = UUID.randomUUID(),
        )
        val trashHat = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashId,
            name = "Trash Hat",
            description = "",
            assetType = 6,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
        )
        val trashedSubJacket = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashedSubfolderId,
            name = "Trashed Subfolder Jacket",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.JACKET.code,
            assetId = UUID.randomUUID(),
        )

        FakeOutfitSim().use { sim ->
            val http = fakeHttp { _, url, _, body ->
                when {
                    url == "http://sim.test/seed" -> {
                        val resp = Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8)
                        HttpResponse(200, resp)
                    }

                    url == "http://sim.test/fetch" -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        when {
                            reqText.contains(trashId.toString()) -> {
                                val payload = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to trashId,
                                            "categories" to listOf(
                                                mapOf(
                                                    "category_id" to trashedSubfolderId,
                                                    "parent_id" to trashId,
                                                    "name" to "Old Box",
                                                    "type_default" to 0,
                                                    "version" to 1,
                                                ),
                                            ),
                                            "items" to listOf(
                                                mapOf(
                                                    "item_id" to trashHat.id,
                                                    "parent_id" to trashId,
                                                    "name" to trashHat.name,
                                                    "desc" to trashHat.description,
                                                    "type" to trashHat.assetType,
                                                    "inv_type" to trashHat.invType,
                                                    "flags" to trashHat.flags,
                                                    "asset_id" to (trashHat.assetId ?: Messages.NULL_UUID),
                                                ),
                                            ),
                                        ),
                                    ),
                                )
                                HttpResponse(200, Llsd.toXml(payload).toByteArray(Charsets.UTF_8))
                            }

                            reqText.contains(trashedSubfolderId.toString()) ->
                                HttpResponse(200, llsdFolderResponse(trashedSubfolderId, listOf(trashedSubJacket)))

                            else -> HttpResponse(200, llsdFolderResponse(cofId, listOf(cofJacket)))
                        }
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim = sim,
                        rootId = rootId,
                        cofId = cofId,
                        myOutfitsId = myOutfitsId,
                        extraFolders = listOf(
                            InventoryFolder(trashId, rootId, "Trash", 14, 1),
                            InventoryFolder(trashedSubfolderId, trashId, "Old Box", 0, 1),
                        ),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] != null }
                session.fetchInventoryFolder(cofId)
                session.fetchInventoryFolder(trashId)
                session.fetchInventoryFolder(trashedSubfolderId)

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID())),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "initial shape") { WearableType.SHAPE in it }

                val notices = CopyOnWriteArrayList<ViewerNotice>()
                val noticeJob = launch(start = CoroutineStart.UNDISPATCHED) { session.notices.collect { notices += it } }

                val wearablesBefore = session.wornWearables.value
                val wearingPacketsBefore = sim.agentIsNowWearingCount.get()

                val cofResult = session.wearFolderOutfitItemsResult(cofId)
                val trashResult = session.wearFolderOutfitItemsResult(trashId)
                val trashedSubResult = session.wearFolderOutfitItemsResult(trashedSubfolderId)
                assertTrue("COF must be rejected by wearFolderOutfitItemsResult, got $cofResult", cofResult is OutfitActionResult.Failed)
                assertTrue("Trash must be rejected by wearFolderOutfitItemsResult, got $trashResult", trashResult is OutfitActionResult.Failed)
                assertTrue("Trash subfolder must be rejected by wearFolderOutfitItemsResult, got $trashedSubResult", trashedSubResult is OutfitActionResult.Failed)

                assertEquals(0, session.wearFolderOutfitItems(cofId))
                assertEquals(0, session.wearFolderOutfitItems(trashId))
                assertEquals(0, session.wearFolderOutfitItems(trashedSubfolderId))

                yield()
                val cofReasonCount = notices.count {
                    it is ViewerNotice.Error &&
                        it.typedReason == SessionNoticeReason.CurrentOutfitFolderActionDisallowed(OutfitFolderAction.WEAR)
                }
                val trashReasonCount = notices.count {
                    it is ViewerNotice.Error &&
                        it.typedReason == SessionNoticeReason.FolderInTrashBeforeOutfitAction(OutfitFolderAction.WEAR)
                }
                assertTrue("Expected CurrentOutfitFolderActionDisallowed notices (2), got $cofReasonCount", cofReasonCount >= 2)
                assertTrue("Expected FolderInTrashBeforeOutfitAction notices (4), got $trashReasonCount", trashReasonCount >= 4)
                assertEquals(wearablesBefore, session.wornWearables.value)
                assertEquals(wearingPacketsBefore, sim.agentIsNowWearingCount.get())
                assertTrue(sim.rezzedAttachments.isEmpty())
                noticeJob.cancel()
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
