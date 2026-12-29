package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.OutfitActionResult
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

class ConcurrentOutfitSwapSerializationTest {

    private inner class FakeOutfitSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val detachedAttachments = CopyOnWriteArrayList<UUID>()
        val rezzedAttachments = CopyOnWriteArrayList<UUID>()
        val events = CopyOnWriteArrayList<String>()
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

                    Msg.DetachAttachmentIntoInv -> {
                        val r = WireReader(p.body)
                        r.uuid() // AgentID
                        val itemId = r.uuid()
                        detachedAttachments += itemId
                        events += "DETACH:$itemId"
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
                            val _ = r.str1() // Name
                            val _ = r.str1() // Description
                            rezzedAttachments += itemId
                            events += "REZ:$itemId"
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
    fun overlappingWearOutfitFolderResultSerializesMutationsAndActiveBusyState() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()
        val outfitBId = UUID.randomUUID()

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

        val shirtA = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitAId,
            name = "Outfit A Shirt",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = UUID.randomUUID(),
        )
        val attachA = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitAId,
            name = "Outfit A Hat",
            description = "",
            assetType = 6,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
        )
        val jacketB = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitBId,
            name = "Outfit B Jacket",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.JACKET.code,
            assetId = UUID.randomUUID(),
        )
        val attachB = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitBId,
            name = "Outfit B Wings",
            description = "",
            assetType = 6,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
        )

        val outfitAFetchEntered = CompletableDeferred<Unit>()
        val releaseOutfitAFetch = CompletableDeferred<Unit>()
        val outfitBFetchStarted = CompletableDeferred<Unit>()
        val orderLog = CopyOnWriteArrayList<String>()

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
                                orderLog += "FETCH_A_START"
                                val _ = outfitAFetchEntered.complete(Unit)
                                releaseOutfitAFetch.await()
                                orderLog += "FETCH_A_END"
                                HttpResponse(200, llsdFolderResponse(outfitAId, listOf(shirtA, attachA)))
                            }

                            reqText.contains(outfitBId.toString()) -> {
                                orderLog += "FETCH_B_START"
                                val _ = outfitBFetchStarted.complete(Unit)
                                HttpResponse(200, llsdFolderResponse(outfitBId, listOf(jacketB, attachB)))
                            }

                            else -> HttpResponse(200, llsdFolderResponse(cofId, listOf(cofShapeLink)))
                        }
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") -> {
                        val payload = body?.toString(Charsets.UTF_8).orEmpty()
                        if (payload.contains(shirtA.id.toString())) orderLog += "COF_ADD_SHIRT_A"
                        if (payload.contains(attachA.id.toString())) orderLog += "COF_ADD_ATTACH_A"
                        if (payload.contains(jacketB.id.toString())) orderLog += "COF_ADD_JACKET_B"
                        if (payload.contains(attachB.id.toString())) orderLog += "COF_ADD_ATTACH_B"
                        HttpResponse(200, aisCreateLinksResponse(body))
                    }

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                        orderLog += "COF_DELETE:${url.substringAfterLast('/')}"
                        HttpResponse(200, ByteArray(0))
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
                assertNull(session.activeOutfitOperationFolderId.value)

                val jobA = async { session.wearOutfitFolderResult(outfitAId, replace = true) }
                withTimeout(5_000L) { outfitAFetchEntered.await() }
                assertEquals(outfitAId, session.activeOutfitOperationFolderId.value)

                // Launch Outfit B while Outfit A is suspended mid-fetch.
                val jobB = async { session.wearOutfitFolderResult(outfitBId, replace = true) }

                // Outfit B must wait behind outfitMutationMutex and must not fetch before Outfit A finishes.
                assertFalse("Outfit B must not start fetching while Outfit A holds the mutex", outfitBFetchStarted.isCompleted)
                assertEquals(outfitAId, session.activeOutfitOperationFolderId.value)

                val _ = releaseOutfitAFetch.complete(Unit)
                val resA = withTimeout(5_000L) { jobA.await() }
                val resB = withTimeout(5_000L) { jobB.await() }

                assertTrue("Expected Outfit A to succeed, got $resA", resA is OutfitActionResult.Success)
                assertTrue("Expected Outfit B to succeed, got $resB", resB is OutfitActionResult.Success)
                assertNull("Busy folder ID must clear after completion", session.activeOutfitOperationFolderId.value)

                // Outfit A's COF adds must all precede Outfit B's folder fetch.
                val fetchBIdx = orderLog.indexOf("FETCH_B_START")
                assertTrue("Expected FETCH_B_START in orderLog=$orderLog", fetchBIdx > 0)
                val addShirtAIdx = orderLog.indexOf("COF_ADD_SHIRT_A")
                val addAttachAIdx = orderLog.indexOf("COF_ADD_ATTACH_A")
                assertTrue("Expected Shirt A COF add before Outfit B fetch, orderLog=$orderLog", addShirtAIdx in 0 until fetchBIdx)
                assertTrue("Expected Attach A COF add before Outfit B fetch, orderLog=$orderLog", addAttachAIdx in 0 until fetchBIdx)

                // Final worn wearables must reflect Outfit B cleanly with Shirt A removed.
                val finalWearables = session.wornWearables.value
                assertEquals(listOf(shapeId), finalWearables[WearableType.SHAPE]?.map { it.itemId })
                assertNull("Shirt A should have been replaced by Outfit B", finalWearables[WearableType.SHIRT])
                assertEquals(listOf(jacketB.id), finalWearables[WearableType.JACKET]?.map { it.itemId })

                // Outfit A's attachment must have been detached when Outfit B ran.
                sim.activitySignal.awaitCondition(what = "Outfit A attachment detached") {
                    attachA.id in sim.detachedAttachments
                }

                // Final COF links must contain Shape, Jacket B, Attach B, and NO Shirt A or Attach A.
                val cofTargets = session.inventory.value.items[cofId].orEmpty().map { session.inventory.value.linkTargetId(it) }.toSet()
                assertTrue(shapeId in cofTargets)
                assertTrue(jacketB.id in cofTargets)
                assertTrue(attachB.id in cofTargets)
                assertFalse("Stale Shirt A COF link must not remain", shirtA.id in cofTargets)
                assertFalse("Stale Attach A COF link must not remain", attachA.id in cofTargets)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun overlappingWearAndRemoveOutfitFolderResultMatchesSequentialExecution() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()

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
        val shirtA = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitAId,
            name = "Outfit A Shirt",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = UUID.randomUUID(),
        )
        val attachA = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitAId,
            name = "Outfit A Scarf",
            description = "",
            assetType = 6,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
        )

        val wearFetchEntered = CompletableDeferred<Unit>()
        val releaseWearFetch = CompletableDeferred<Unit>()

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
                            val _ = wearFetchEntered.complete(Unit)
                            releaseWearFetch.await()
                            HttpResponse(200, llsdFolderResponse(outfitAId, listOf(shirtA, attachA)))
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

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID())),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "worn shape") { WearableType.SHAPE in it }

                val wearJob = async { session.wearOutfitFolderResult(outfitAId, replace = true) }
                withTimeout(5_000L) { wearFetchEntered.await() }

                // Queue removeOutfitFolderResult(outfitAId) while wearOutfitFolderResult(outfitAId) is in flight.
                val removeJob = async { session.removeOutfitFolderResult(outfitAId) }

                val _ = releaseWearFetch.complete(Unit)
                val wearRes = withTimeout(5_000L) { wearJob.await() }
                val removeRes = withTimeout(5_000L) { removeJob.await() }

                assertTrue("Expected wear to succeed, got $wearRes", wearRes is OutfitActionResult.Success)
                assertTrue("Expected remove to succeed after wear, got $removeRes", removeRes is OutfitActionResult.Success)
                assertNull(session.activeOutfitOperationFolderId.value)

                // Final state must match wear-then-remove: only Shape worn, Shirt A & Attach A removed from COF.
                val finalWearables = session.wornWearables.value
                assertEquals(listOf(shapeId), finalWearables[WearableType.SHAPE]?.map { it.itemId })
                assertNull(finalWearables[WearableType.SHIRT])
                sim.activitySignal.awaitCondition(what = "Attach A detached by remove") {
                    attachA.id in sim.detachedAttachments
                }

                val cofTargets = session.inventory.value.items[cofId].orEmpty().map { session.inventory.value.linkTargetId(it) }.toSet()
                assertTrue(shapeId in cofTargets)
                assertFalse("Shirt A COF link must be removed", shirtA.id in cofTargets)
                assertFalse("Attach A COF link must be removed", attachA.id in cofTargets)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun cancelledOutfitSwapReleasesMutexAndClearsBusyState() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()
        val outfitBId = UUID.randomUUID()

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
        val jacketB = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitBId,
            name = "Outfit B Jacket",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.JACKET.code,
            assetId = UUID.randomUUID(),
        )

        val outfitAFetchEntered = CompletableDeferred<Unit>()
        val neverRelease = CompletableDeferred<Unit>()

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
                                val _ = outfitAFetchEntered.complete(Unit)
                                neverRelease.await()
                                HttpResponse(200, llsdFolderResponse(outfitAId, emptyList()))
                            }

                            reqText.contains(outfitBId.toString()) ->
                                HttpResponse(200, llsdFolderResponse(outfitBId, listOf(jacketB)))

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

                val cancelledJob = launch {
                    val _ = session.wearOutfitFolderResult(outfitAId, replace = true)
                }
                withTimeout(5_000L) { outfitAFetchEntered.await() }
                assertEquals(outfitAId, session.activeOutfitOperationFolderId.value)

                cancelledJob.cancel()
                withTimeout(5_000L) { cancelledJob.join() }
                assertNull("Busy state must clear when outfit swap is cancelled", session.activeOutfitOperationFolderId.value)

                // A subsequent outfit swap must acquire the mutex and complete cleanly.
                val resB = withTimeout(5_000L) { session.wearOutfitFolderResult(outfitBId, replace = true) }
                assertTrue("Expected Outfit B to succeed after cancelled Outfit A, got $resB", resB is OutfitActionResult.Success)
                assertNull(session.activeOutfitOperationFolderId.value)
                assertEquals(listOf(jacketB.id), session.wornWearables.value[WearableType.JACKET]?.map { it.itemId })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun disconnectWhileQueuedReturnsNotConnectedAndClearsBusyState() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitAId = UUID.randomUUID()
        val outfitBId = UUID.randomUUID()

        val outfitAFetchEntered = CompletableDeferred<Unit>()
        val releaseOutfitAFetch = CompletableDeferred<Unit>()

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
                            val _ = outfitAFetchEntered.complete(Unit)
                            releaseOutfitAFetch.await()
                            HttpResponse(200, llsdFolderResponse(outfitAId, emptyList()))
                        } else {
                            HttpResponse(200, llsdFolderResponse(cofId, emptyList()))
                        }
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") ->
                        HttpResponse(200, aisCreateLinksResponse(body))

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

                val jobA = async { session.wearOutfitFolderResult(outfitAId, replace = true) }
                withTimeout(5_000L) { outfitAFetchEntered.await() }
                assertEquals(outfitAId, session.activeOutfitOperationFolderId.value)

                val jobB = async { session.wearOutfitFolderResult(outfitBId, replace = true) }

                // Disconnect while Outfit A is suspended and Outfit B is queued behind the mutex.
                session.logout()
                val _ = releaseOutfitAFetch.complete(Unit)

                val _ = withTimeout(5_000L) { jobA.await() }
                val resB = withTimeout(5_000L) { jobB.await() }

                assertEquals("Queued call after disconnect must return NotConnected", OutfitActionResult.NotConnected, resB)
                assertNull("Busy state must be cleared after disconnect", session.activeOutfitOperationFolderId.value)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
