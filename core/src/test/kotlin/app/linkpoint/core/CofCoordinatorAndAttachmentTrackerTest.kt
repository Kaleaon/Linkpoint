package app.linkpoint.core

import app.linkpoint.core.inventory.AisOperations
import app.linkpoint.core.inventory.InventoryRepository
import app.linkpoint.core.inventory.UdpInventoryDataSource
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.ObjectChange
import app.linkpoint.core.scene.ObjectDecoder
import app.linkpoint.core.scene.PCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class CofCoordinatorAndAttachmentTrackerTest {

    private class FakeGridSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val events = CopyOnWriteArrayList<String>()
        val detachedAttachments = CopyOnWriteArrayList<UUID>()
        val rezzedAttachments = CopyOnWriteArrayList<UUID>()
        val appearanceCount = CopyOnWriteArrayList<Long>()
        val activitySignal = TestSignal()

        @Volatile var running = true
        private var seq = 0

        @Volatile private var client: java.net.SocketAddress? = null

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
                        events += "UDP:DETACH:$itemId"
                    }

                    Msg.RezSingleAttachmentFromInv -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val itemId = r.uuid()
                        rezzedAttachments += itemId
                        events += "UDP:ATTACH:$itemId"
                    }

                    Msg.AgentSetAppearance -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val serial = r.u32()
                        appearanceCount += serial
                        events += "UDP:APPEARANCE:$serial"
                    }

                    Msg.TransferRequest -> {
                        val r = WireReader(p.body)
                        val transferId = r.uuid()
                        val channelType = r.s32()
                        val targetType = r.s32()
                        send(
                            Messages.transferInfo(
                                transferId = transferId,
                                channelType = channelType,
                                targetType = targetType,
                                status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE,
                                size = 0,
                            ),
                        )
                    }

                    Msg.RequestImage -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val count = r.u8()
                        repeat(count) {
                            val imageId = r.uuid()
                            r.s8()
                            r.u8()
                            r.f32()
                            r.u32()
                            r.u8()
                            send(Messages.imageNotInDatabase(imageId))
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

    private fun buildLogin(
        sim: FakeGridSim,
        rootId: UUID,
        cofId: UUID,
        myOutfitsId: UUID,
        outfitFolderId: UUID,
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
            InventoryFolder(outfitFolderId, myOutfitsId, "New Outfit", -1, 1),
        ),
    )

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

    private fun stateByteForPoint(pointId: Int): Int {
        val p = pointId and 0xFF
        return ((p and 0x0F) shl 4) or ((p and 0xF0) shr 4)
    }

    private fun buildFullObjectUpdate(
        localId: Long,
        fullId: UUID,
        parentId: Long,
        attachmentPoint: Int,
        pcode: Int = PCode.PRIM,
        nameValues: String = "",
    ): ByteArray {
        val motion = if (pcode == PCode.AVATAR) {
            WireWriter()
                .f32(0f).f32(0f).f32(1f).f32(0f)
                .vec3(128f, 128f, 25f).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
                .vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
                .toByteArray()
        } else {
            WireWriter()
                .vec3(0f, 0f, 0f).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
                .vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
                .toByteArray()
        }
        val w = WireWriter().u64(0).u16(0).u8(1)
        w.u32(localId).u8(stateByteForPoint(attachmentPoint)).uuid(fullId).u32(0)
            .u8(pcode).u8(0).u8(0)
            .vec3(0.5f, 0.5f, 0.5f)
            .bin1(motion)
            .u32(parentId).u32(0)
            .u8(0x10).u8(1).u16(0).u16(0).u8(100).u8(100)
        repeat(9) { w.u8(0) }
        w.u16(0).u16(0).u16(0)
        w.bin2(ByteArray(0)).bin1(ByteArray(0))
        val nvBytes = if (nameValues.isEmpty()) ByteArray(0) else (nameValues + "\u0000").toByteArray(Charsets.UTF_8)
        w.bin2(nvBytes).bin2(ByteArray(0))
        w.str1("").bytes(ByteArray(4)).str1("").bin1(ByteArray(0)).bin1(byteArrayOf(0))
        w.uuid(UUID(0, 0)).uuid(UUID(0, 0)).f32(0f).u8(0).f32(0f).u8(0).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
        return w.toByteArray()
    }

    private fun buildCompressedObjectUpdate(
        localId: Long,
        fullId: UUID,
        parentId: Long,
        attachmentPoint: Int,
        nameValues: String,
    ): ByteArray {
        var flags = 0x100L // HasNameValues
        if (parentId != 0L) flags = flags or 0x20L
        val d = WireWriter()
            .uuid(fullId)
            .u32(localId)
            .u8(PCode.PRIM)
            .u8(stateByteForPoint(attachmentPoint))
            .u32(0).u8(0).u8(0)
            .vec3(0.5f, 0.5f, 0.5f)
            .vec3(0f, 0f, 0f)
            .vec3(0f, 0f, 0f)
            .u32(flags)
            .uuid(UUID(0, 0))
        if (parentId != 0L) d.u32(parentId)
        d.u8(0) // extra params count = 0
        d.bytes((nameValues + "\u0000").toByteArray(Charsets.UTF_8))
        d.u8(0x10).u16(0).u16(0).u8(100).u8(100)
        repeat(9) { d.u8(0) }
        d.u8(1).u16(0).u16(0).u16(0)
        d.u32(0) // teLen = 0
        return WireWriter().u64(0).u16(0).u8(1).u32(0).bin2(d.toByteArray()).toByteArray()
    }

    private fun markFolderUnloaded(session: ViewerSession, folderId: UUID) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as MutableStateFlow<InventoryState>
        val cur = flow.value
        flow.value = cur.copy(
            items = cur.items - folderId,
            loaded = cur.loaded - folderId,
        )
    }

    private fun seedFolderItems(session: ViewerSession, folderId: UUID, items: List<InventoryItem>, markLoaded: Boolean = true) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as MutableStateFlow<InventoryState>
        val cur = flow.value
        flow.value = cur.copy(
            items = cur.items + (folderId to items),
            loaded = if (markLoaded) cur.loaded + folderId else cur.loaded - folderId,
        )
    }

    @Test
    fun unloadedCofIsFetchedBeforeMutationAndAppearanceRunsAfterCofWrites(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        val shirtItem = InventoryItem(UUID.randomUUID(), rootId, "Blue Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
        val pantsItem = InventoryItem(UUID.randomUUID(), rootId, "Black Pants", 5, 18, "", UUID.randomUUID(), flags = WearableType.PANTS.code)
        val socksItem = InventoryItem(UUID.randomUUID(), outfitId, "Wool Socks", 5, 18, "", UUID.randomUUID(), flags = WearableType.SOCKS.code)
        val collarItem = InventoryItem(UUID.randomUUID(), rootId, "Gold Collar", 6, 6, "", UUID.randomUUID())

        val shirtLinkId = UUID.randomUUID()
        val pantsLinkId = UUID.randomUUID()
        val collarLinkId = UUID.randomUUID()
        val socksLinkId = UUID.randomUUID()

        val serverCofItems = CopyOnWriteArrayList<InventoryItem>(
            listOf(
                InventoryItem(pantsLinkId, cofId, pantsItem.name, ViewerSession.AT_LINK, 18, "", pantsItem.id, flags = pantsItem.flags),
                InventoryItem(collarLinkId, cofId, collarItem.name, ViewerSession.AT_LINK, 6, "", collarItem.id),
            ),
        )

        FakeGridSim().use { sim ->
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                        val caps = mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/fetch",
                            "InventoryAPIv3" to "http://sim.test/ais",
                        )
                        HttpResponse(200, Llsd.toXml(caps).toByteArray(Charsets.UTF_8))
                    }

                    url == "http://sim.test/fetch" -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        delay(40)
                        if (reqText.contains(cofId.toString())) {
                            sim.events += "HTTP:FETCH_COF"
                            HttpResponse(200, llsdFolderResponse(cofId, serverCofItems.toList()))
                        } else {
                            sim.events += "HTTP:FETCH_OTHER"
                            HttpResponse(200, llsdFolderResponse(outfitId, listOf(socksItem)))
                        }
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/$cofId?tid=") -> {
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        delay(40)
                        val assignedId = when {
                            reqText.contains(shirtItem.id.toString()) -> shirtLinkId
                            reqText.contains(socksItem.id.toString()) -> socksLinkId
                            else -> UUID.randomUUID()
                        }
                        sim.events += "HTTP:AIS_CREATE:$assignedId"
                        HttpResponse(200, """{"item_id":"$assignedId"}""".toByteArray(Charsets.UTF_8))
                    }

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                        val deletedId = url.substringAfterLast('/')
                        delay(40)
                        serverCofItems.removeIf { it.id.toString() == deletedId }
                        sim.events += "HTTP:AIS_DELETE:$deletedId"
                        HttpResponse(200, ByteArray(0))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId, myOutfitsId, outfitId))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                sim.activitySignal.awaitCondition(what = "initial connect UDP:APPEARANCE") {
                    sim.events.any { it.startsWith("UDP:APPEARANCE:") }
                }
                val appearanceCountBeforeShape = sim.events.count { it.startsWith("UDP:APPEARANCE:") }
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID())),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "SHAPE worn") { it.containsKey(WearableType.SHAPE) }
                sim.activitySignal.awaitCondition(what = "initial UDP:APPEARANCE after SHAPE wearable update") {
                    sim.events.count { it.startsWith("UDP:APPEARANCE:") } > appearanceCountBeforeShape
                }

                // 1) wearItem on unloaded COF -> fetches COF, creates link, THEN syncs appearance.
                markFolderUnloaded(session, cofId)
                sim.events.clear()
                assertTrue(session.wearItem(shirtItem))
                sim.activitySignal.awaitCondition(what = "UDP:APPEARANCE after wearItem") {
                    sim.events.any { it.startsWith("UDP:APPEARANCE:") }
                }
                val wearFetchIdx = sim.events.indexOf("HTTP:FETCH_COF")
                val wearCreateIdx = sim.events.indexOf("HTTP:AIS_CREATE:$shirtLinkId")
                val wearAppearIdx = sim.events.indexOfFirst { it.startsWith("UDP:APPEARANCE:") }
                assertTrue("wearItem must fetch unloaded COF before creating link: ${sim.events}", wearFetchIdx in 0 until wearCreateIdx)
                assertTrue("wearItem must run syncAppearanceToGrid after COF write: ${sim.events}", wearCreateIdx in 0 until wearAppearIdx)

                // Add shirt link to server COF for takeOffWearable test.
                serverCofItems += InventoryItem(shirtLinkId, cofId, shirtItem.name, ViewerSession.AT_LINK, 18, "", shirtItem.id, flags = shirtItem.flags)

                // 2) takeOffWearable on unloaded COF -> fetches COF, deletes link, THEN syncs appearance.
                markFolderUnloaded(session, cofId)
                sim.events.clear()
                assertTrue(session.takeOffWearable(WearableType.SHIRT))
                sim.activitySignal.awaitCondition(what = "UDP:APPEARANCE after takeOffWearable") {
                    sim.events.any { it.startsWith("UDP:APPEARANCE:") }
                }
                val takeOffFetchIdx = sim.events.indexOf("HTTP:FETCH_COF")
                val takeOffDelIdx = sim.events.indexOf("HTTP:AIS_DELETE:$shirtLinkId")
                val takeOffAppearIdx = sim.events.indexOfFirst { it.startsWith("UDP:APPEARANCE:") }
                assertTrue("takeOffWearable must fetch unloaded COF before deleting link: ${sim.events}", takeOffFetchIdx in 0 until takeOffDelIdx)
                assertTrue("takeOffWearable must run syncAppearanceToGrid after COF delete: ${sim.events}", takeOffDelIdx in 0 until takeOffAppearIdx)

                // 3) takeOffWearableItem on unloaded COF -> fetches COF, deletes link, THEN syncs appearance.
                val appearanceCountBeforePants = sim.events.count { it.startsWith("UDP:APPEARANCE:") }
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 10L,
                        wearables = listOf(WornWearable(WearableType.PANTS, pantsItem.id, pantsItem.assetId!!)),
                    ),
                )
                val _ =
                    session.wornWearables.awaitState(what = "PANTS worn") {
                        it[WearableType.PANTS]?.firstOrNull()?.itemId == pantsItem.id
                    }
                sim.activitySignal.awaitCondition(what = "UDP:APPEARANCE after PANTS wearable update") {
                    sim.events.count { it.startsWith("UDP:APPEARANCE:") } > appearanceCountBeforePants
                }
                markFolderUnloaded(session, cofId)
                sim.events.clear()
                assertTrue(session.takeOffWearableItem(pantsItem.id))
                sim.activitySignal.awaitCondition(what = "UDP:APPEARANCE after takeOffWearableItem") {
                    sim.events.any { it.startsWith("UDP:APPEARANCE:") }
                }
                val itemFetchIdx = sim.events.indexOf("HTTP:FETCH_COF")
                val itemDelIdx = sim.events.indexOf("HTTP:AIS_DELETE:$pantsLinkId")
                val itemAppearIdx = sim.events.indexOfFirst { it.startsWith("UDP:APPEARANCE:") }
                assertTrue("takeOffWearableItem must fetch unloaded COF before deleting link: ${sim.events}", itemFetchIdx in 0 until itemDelIdx)
                assertTrue("takeOffWearableItem must run syncAppearanceToGrid after COF delete: ${sim.events}", itemDelIdx in 0 until itemAppearIdx)

                // 4) detachInventoryItem on unloaded COF -> fetches COF, deletes attachment link, THEN syncs appearance.
                markFolderUnloaded(session, cofId)
                sim.events.clear()
                assertTrue(session.detachInventoryItem(collarItem.id))
                sim.activitySignal.awaitCondition(what = "UDP:APPEARANCE after detachInventoryItem") {
                    sim.events.any { it.startsWith("UDP:APPEARANCE:") }
                }
                val detachFetchIdx = sim.events.indexOf("HTTP:FETCH_COF")
                val detachDelIdx = sim.events.indexOf("HTTP:AIS_DELETE:$collarLinkId")
                val detachAppearIdx = sim.events.indexOfFirst { it.startsWith("UDP:APPEARANCE:") }
                assertTrue("detachInventoryItem must fetch unloaded COF before deleting link: ${sim.events}", detachFetchIdx in 0 until detachDelIdx)
                assertTrue("detachInventoryItem must run syncAppearanceToGrid after COF delete: ${sim.events}", detachDelIdx in 0 until detachAppearIdx)

                // 5) wearFolderOutfitItems on unloaded COF -> fetches COF, creates link, THEN syncs appearance.
                seedFolderItems(session, outfitId, listOf(socksItem), markLoaded = true)
                markFolderUnloaded(session, cofId)
                sim.events.clear()
                assertEquals(1, session.wearFolderOutfitItems(outfitId))
                sim.activitySignal.awaitCondition(what = "UDP:APPEARANCE after wearFolderOutfitItems") {
                    sim.events.any { it.startsWith("UDP:APPEARANCE:") }
                }
                val folderFetchIdx = sim.events.indexOf("HTTP:FETCH_COF")
                val folderCreateIdx = sim.events.indexOf("HTTP:AIS_CREATE:$socksLinkId")
                val folderAppearIdx = sim.events.indexOfFirst { it.startsWith("UDP:APPEARANCE:") }
                assertTrue("wearFolderOutfitItems must fetch unloaded COF before creating link: ${sim.events}", folderFetchIdx in 0 until folderCreateIdx)
                assertTrue("wearFolderOutfitItems must run syncAppearanceToGrid after COF write: ${sim.events}", folderCreateIdx in 0 until folderAppearIdx)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun failingCreateLinkAndDeleteItemNeverFabricateUuidOrMutateLocalCof(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        val existingShirt = InventoryItem(UUID.randomUUID(), rootId, "Existing Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
        val existingLinkId = UUID.randomUUID()
        val existingCofLink = InventoryItem(existingLinkId, cofId, existingShirt.name, ViewerSession.AT_LINK, 18, "", existingShirt.id, flags = existingShirt.flags)
        val newJacket = InventoryItem(UUID.randomUUID(), rootId, "Failing Jacket", 5, 18, "", UUID.randomUUID(), flags = WearableType.JACKET.code)

        val failCreate = AtomicBoolean(true)
        val failDelete = AtomicBoolean(true)

        FakeGridSim().use { sim ->
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    url == "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    url == "http://sim.test/fetch" -> HttpResponse(200, llsdFolderResponse(cofId, listOf(existingCofLink)))

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") ->
                        if (failCreate.get()) HttpResponse(403, "Forbidden".toByteArray()) else HttpResponse(200, """{"item_id":"${UUID.randomUUID()}"}""".toByteArray())

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") ->
                        if (failDelete.get()) HttpResponse(403, "Forbidden".toByteArray()) else HttpResponse(200, ByteArray(0))

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val notices = session.notices.recordIn(scope)
            try {
                session.connect(buildLogin(sim, rootId, cofId, myOutfitsId, outfitId))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID())),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "SHAPE worn") { it.containsKey(WearableType.SHAPE) }
                seedFolderItems(session, cofId, listOf(existingCofLink), markLoaded = true)

                // 1) Failing createLink must NOT insert a fabricated random UUID into _inventory, must mark COF stale, and emit ViewerNotice.Error.
                assertTrue(session.wearItem(newJacket))
                val _ = notices.awaitState(what = "createLink error notice") { list -> list.any { it is ViewerNotice.Error } }
                val cofAfterFailedCreate = session.inventory.value.items[cofId].orEmpty()
                assertEquals("Failing createLink must leave COF entries unchanged", listOf(existingLinkId), cofAfterFailedCreate.map { it.id })
                assertFalse("COF must be marked stale after createLink failure", cofId in session.inventory.value.loaded)

                // 2) Failing deleteItem (HTTP 500) must NOT remove local COF entry, must mark COF stale, and emit ViewerNotice.Error.
                val countBeforeDelete = notices.value.size
                seedFolderItems(session, cofId, listOf(existingCofLink), markLoaded = true)
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 12L,
                        wearables = listOf(WornWearable(WearableType.SHIRT, existingShirt.id, existingShirt.assetId!!)),
                    ),
                )
                val _ =
                    session.wornWearables.awaitState(what = "SHIRT worn") {
                        it[WearableType.SHIRT]?.firstOrNull()?.itemId == existingShirt.id
                    }
                assertTrue(session.takeOffWearable(WearableType.SHIRT))
                val _ =
                    notices.awaitState(what = "deleteItem error notice") { list ->
                        list.drop(countBeforeDelete).any { it is ViewerNotice.Error }
                    }
                val cofAfterFailedDelete = session.inventory.value.items[cofId].orEmpty()
                assertEquals("Failing deleteItem must leave COF entries unchanged", listOf(existingLinkId), cofAfterFailedDelete.map { it.id })
                assertFalse("COF must be marked stale after deleteItem failure", cofId in session.inventory.value.loaded)
            } finally {
                session.logout()
                scope.cancel()
            }
        }

        // 3) Direct CofSyncCoordinator test when deleteItem returns false (without throwing).
        val invFlow = MutableStateFlow(
            InventoryState(
                items = mapOf(cofId to listOf(existingCofLink)),
                loaded = setOf(cofId),
            ),
        )
        val failures = CopyOnWriteArrayList<String>()
        val fakeAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = false
            override suspend fun purgeFolder(folderId: String): Boolean = false
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = false
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(folderId: String, targetId: String, assetType: Int, invType: Int, name: String, description: String): String = error("unused")
        }
        val repo = InventoryRepository(fakeAis, UdpInventoryDataSource())
        val coordinator = CofSyncCoordinator(
            mutex = Mutex(),
            currentCofId = { cofId },
            inventoryFlow = invFlow,
            fetchFolder = {},
            repositoryProvider = { repo },
            onSyncFailure = { msg, _ -> failures += msg },
        )
        assertFalse(coordinator.removeLinksByIds(cofId, listOf(existingLinkId)))
        assertEquals(listOf(existingLinkId), invFlow.value.items[cofId]?.map { it.id })
        assertFalse(cofId in invFlow.value.loaded)
        assertTrue(failures.isNotEmpty())
    }

    @Test
    fun wearOutfitFolderReplaceSingleDeletesAttachmentsAndPreservesLockedWearablesAndAttachments(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val newOutfitId = UUID.randomUUID()

        val shapeId = UUID.randomUUID()
        val skinId = UUID.randomUUID()
        val lockedJacketId = UUID.randomUUID()
        val unlockedShirtId = UUID.randomUUID()
        val lockedNeckAttachId = UUID.randomUUID()
        val unlockedHandAttachId = UUID.randomUUID()

        val incomingJacketId = UUID.randomUUID()
        val incomingPantsId = UUID.randomUUID()
        val incomingRingId = UUID.randomUUID()

        val cofShapeLink = InventoryItem(UUID.randomUUID(), cofId, "Shape", ViewerSession.AT_LINK, 18, "", shapeId, flags = WearableType.SHAPE.code)
        val cofSkinLink = InventoryItem(UUID.randomUUID(), cofId, "Skin", ViewerSession.AT_LINK, 18, "", skinId, flags = WearableType.SKIN.code)
        val cofJacketLink = InventoryItem(UUID.randomUUID(), cofId, "Locked Jacket", ViewerSession.AT_LINK, 18, "", lockedJacketId, flags = WearableType.JACKET.code)
        val cofShirtLink = InventoryItem(UUID.randomUUID(), cofId, "Old Shirt", ViewerSession.AT_LINK, 18, "", unlockedShirtId, flags = WearableType.SHIRT.code)
        val cofNeckLink = InventoryItem(UUID.randomUUID(), cofId, "RLV Collar", ViewerSession.AT_LINK, 6, "", lockedNeckAttachId)
        val cofHandLink = InventoryItem(UUID.randomUUID(), cofId, "Old Purse", ViewerSession.AT_LINK, 6, "", unlockedHandAttachId)

        val incomingJacket = InventoryItem(incomingJacketId, newOutfitId, "New Jacket", 5, 18, "", UUID.randomUUID(), flags = WearableType.JACKET.code)
        val incomingPants = InventoryItem(incomingPantsId, newOutfitId, "New Pants", 5, 18, "", UUID.randomUUID(), flags = WearableType.PANTS.code)
        val incomingRing = InventoryItem(incomingRingId, newOutfitId, "New Ring", 6, 6, "", UUID.randomUUID())

        val deletedIds = CopyOnWriteArrayList<String>()

        FakeGridSim().use { sim ->
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    url == "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    url == "http://sim.test/fetch" -> {
                        val req = body?.toString(Charsets.UTF_8).orEmpty()
                        if (req.contains(cofId.toString())) {
                            HttpResponse(200, llsdFolderResponse(cofId, listOf(cofShapeLink, cofSkinLink, cofJacketLink, cofShirtLink, cofNeckLink, cofHandLink)))
                        } else {
                            HttpResponse(200, llsdFolderResponse(newOutfitId, listOf(incomingJacket, incomingPants, incomingRing)))
                        }
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") ->
                        HttpResponse(200, """{"item_id":"${UUID.randomUUID()}"}""".toByteArray(Charsets.UTF_8))

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                        deletedIds += url.substringAfterLast('/')
                        HttpResponse(200, ByteArray(0))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId, myOutfitsId, newOutfitId))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }

                // Inject avatar + worn attachments from simulator (simulating pre-login worn items).
                val avatarLocalId = 100L
                sim.inject(Outgoing(Msg.ObjectUpdate, buildFullObjectUpdate(avatarLocalId, sim.agent, 0L, 0, PCode.AVATAR), true))
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        buildFullObjectUpdate(
                            localId = 101L,
                            fullId = UUID.randomUUID(),
                            parentId = avatarLocalId,
                            attachmentPoint = 39, // Neck
                            nameValues = "AttachItemID STRING RW SV $lockedNeckAttachId",
                        ),
                        true,
                    ),
                )
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        buildFullObjectUpdate(
                            localId = 102L,
                            fullId = UUID.randomUUID(),
                            parentId = avatarLocalId,
                            attachmentPoint = 6, // Right Hand
                            nameValues = "AttachItemID STRING RW SV $unlockedHandAttachId",
                        ),
                        true,
                    ),
                )
                val _ =
                    session.scene.awaitSceneValue(what = "attachment points resolved") {
                        if (session.resolveAttachmentPointName(lockedNeckAttachId) == "neck" &&
                            session.resolveAttachmentPointName(unlockedHandAttachId) == "right hand"
                        ) {
                            true
                        } else {
                            null
                        }
                    }

                // Seed initial worn wearables.
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID()),
                            WornWearable(WearableType.SKIN, skinId, UUID.randomUUID()),
                            WornWearable(WearableType.JACKET, lockedJacketId, UUID.randomUUID()),
                            WornWearable(WearableType.SHIRT, unlockedShirtId, UUID.randomUUID()),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "4 worn wearables") { it.size == 4 }

                // Enable RLVa locks: @remoutfit:jacket=n and @detach:neck=n
                session.setRlvaEnabled(true)
                session.rlva.processCommand(UUID.randomUUID(), "RLV Collar", "@remoutfit:jacket=n,detach:neck=n")

                // Wear new outfit with replace = true (with COF unloaded initially!).
                assertTrue(session.wearOutfitFolder(newOutfitId, replace = true))
                // Wait for the simulator UDP receive thread to process the detach packet.
                sim.activitySignal.awaitCondition(what = "unlockedHandAttachId detached") {
                    unlockedHandAttachId in sim.detachedAttachments
                }

                // 1) Locked jacket is preserved (not stripped and not overwritten by incomingJacket).
                assertEquals(lockedJacketId, session.wornWearables.value[WearableType.JACKET]?.firstOrNull()?.itemId)
                // 2) Unlocked shirt is stripped, incoming pants is worn, mandatory body parts preserved.
                assertNull(session.wornWearables.value[WearableType.SHIRT])
                assertEquals(incomingPantsId, session.wornWearables.value[WearableType.PANTS]?.singleOrNull()?.itemId)
                assertEquals(shapeId, session.wornWearables.value[WearableType.SHAPE]?.singleOrNull()?.itemId)
                assertEquals(skinId, session.wornWearables.value[WearableType.SKIN]?.singleOrNull()?.itemId)

                // 3) Locked neck attachment was NOT detached and its COF link was NOT deleted.
                assertFalse("Locked neck attachment must not be detached", lockedNeckAttachId in sim.detachedAttachments)
                assertEquals(0, deletedIds.count { it == cofNeckLink.id.toString() })
                assertTrue("Locked neck attachment COF link must remain", session.inventory.value.items[cofId].orEmpty().any { it.id == cofNeckLink.id })

                // 4) Locked jacket COF link was NOT deleted.
                assertEquals(0, deletedIds.count { it == cofJacketLink.id.toString() })
                assertTrue("Locked jacket COF link must remain", session.inventory.value.items[cofId].orEmpty().any { it.id == cofJacketLink.id })

                // 5) Unlocked right-hand attachment was detached and its COF link received AT MOST ONE delete (no double-delete!).
                assertTrue("Unlocked hand attachment should be detached", unlockedHandAttachId in sim.detachedAttachments)
                assertEquals("Attachment COF link must be deleted exactly once", 1, deletedIds.count { it == cofHandLink.id.toString() })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun objectDecoderExtractsAttachItemIdAndDetachBlocksPerPointRlvaWhenCallerOmitsPointName(): Unit = runBlocking {
        val neckItemId = UUID.randomUUID()
        val hudItemId = UUID.randomUUID()
        val compressedItemId = UUID.randomUUID()

        // Verify ObjectDecoder.full extracts AttachItemID from NameValue.
        val fullBody = buildFullObjectUpdate(
            localId = 201L,
            fullId = UUID.randomUUID(),
            parentId = 99L,
            attachmentPoint = 39, // Neck
            nameValues = "Title STRING RW SV Collar\nAttachItemID STRING RW SV $neckItemId\n",
        )
        val fullObj = (ObjectDecoder.decode(Msg.ObjectUpdate, fullBody).single() as ObjectChange.Full).obj
        assertEquals(39, fullObj.attachmentPoint)
        assertEquals(neckItemId, fullObj.attachItemId)

        // Verify ObjectDecoder.compressed extracts AttachItemID from NameValue.
        val compBody = buildCompressedObjectUpdate(
            localId = 202L,
            fullId = UUID.randomUUID(),
            parentId = 99L,
            attachmentPoint = AttachmentPoint.HUD_CENTER,
            nameValues = "AttachItemID STRING RW DS $compressedItemId",
        )
        val compObj = (ObjectDecoder.decode(Msg.ObjectUpdateCompressed, compBody).single() as ObjectChange.Full).obj
        assertEquals(AttachmentPoint.HUD_CENTER, compObj.attachmentPoint)
        assertEquals(compressedItemId, compObj.attachItemId)

        // Verify ViewerSession resolves attachment point and enforces @detach:<point>=n even when callers omit attachmentPointName.
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        FakeGridSim().use { sim ->
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId, myOutfitsId, outfitId).copy(seedCapability = ""))
                seedFolderItems(session, cofId, emptyList(), markLoaded = true)

                val avatarLocalId = 300L
                sim.inject(Outgoing(Msg.ObjectUpdate, buildFullObjectUpdate(avatarLocalId, sim.agent, 0L, 0, PCode.AVATAR), true))
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        buildFullObjectUpdate(
                            localId = 301L,
                            fullId = UUID.randomUUID(),
                            parentId = avatarLocalId,
                            attachmentPoint = 39, // Neck
                            nameValues = "AttachItemID STRING RW SV $neckItemId",
                        ),
                        true,
                    ),
                )
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        buildFullObjectUpdate(
                            localId = 302L,
                            fullId = UUID.randomUUID(),
                            parentId = avatarLocalId,
                            attachmentPoint = AttachmentPoint.HUD_CENTER, // 35 ("HUD Center" / "Center")
                            nameValues = "AttachItemID STRING RW SV $hudItemId",
                        ),
                        true,
                    ),
                )
                val _ =
                    session.scene.awaitSceneValue(what = "neck and hud center attachment points") {
                        if (session.resolveAttachmentPointName(neckItemId) == "neck" &&
                            session.resolveAttachmentPointName(hudItemId) == "hud center"
                        ) {
                            true
                        } else {
                            null
                        }
                    }

                session.setRlvaEnabled(true)
                val controller = UUID.randomUUID()
                session.rlva.processCommand(controller, "RLV Collar", "@detach:neck=n,detach:center=n")

                // Calling detachInventoryItem WITHOUT attachmentPointName must still block @detach:neck=n.
                assertFalse("detachInventoryItem without point name must block @detach:neck=n", session.detachInventoryItem(neckItemId))
                assertTrue(sim.detachedAttachments.isEmpty())

                // Calling detachInventoryItem WITHOUT attachmentPointName must match AttachmentPoint alias ("center") for HUD Center (35).
                assertFalse("detachInventoryItem must match both AttachmentPoint ('center') and AttachmentPoints ('hud center')", session.detachInventoryItem(hudItemId))
                assertTrue(sim.detachedAttachments.isEmpty())

                // takeOffOrDetachItem must also block per-point RLVa lock.
                val neckInvItem = InventoryItem(neckItemId, rootId, "Collar", 6, 6, "", UUID.randomUUID())
                assertFalse("takeOffOrDetachItem must enforce @detach:neck=n", session.takeOffOrDetachItem(neckInvItem))
                assertTrue(sim.detachedAttachments.isEmpty())

                // Fallback map populated by attachInventoryItem (post-login attachment before ObjectUpdate arrives).
                val braceletItem = InventoryItem(UUID.randomUUID(), rootId, "Bracelet", 6, 6, "", UUID.randomUUID())
                assertTrue(session.attachInventoryItem(braceletItem, attachmentPt = 0x80 or 19)) // Right Forearm / R Forearm
                assertEquals("right forearm", session.resolveAttachmentPointName(braceletItem.id))
                session.rlva.processCommand(controller, "RLV Collar", "@detach:r forearm=n")
                assertFalse("Fallback attachment point must block @detach:r forearm=n", session.detachInventoryItem(braceletItem.id))

                // Lifting @detach:neck=y allows detaching neckItemId.
                session.rlva.processCommand(controller, "RLV Collar", "@detach:neck=y")
                assertTrue(session.detachInventoryItem(neckItemId))
                sim.activitySignal.awaitCondition(what = "neckItemId detached") {
                    neckItemId in sim.detachedAttachments
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun removeFolderLinksMatchingRemovesOnlyMatchingBaseOutfitFolderLinks() = runBlocking {
        val cofId = UUID.randomUUID()
        val deletedOutfitId = UUID.randomUUID()
        val otherOutfitId = UUID.randomUUID()
        val deletedFolderLinkId = UUID.randomUUID()
        val otherFolderLinkId = UUID.randomUUID()
        val wornItemLinkId = UUID.randomUUID()
        val wornItemTargetId = UUID.randomUUID()
        val deletedServerIds = CopyOnWriteArrayList<String>()

        val fakeAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = ""
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = ""
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = ""
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean {
                deletedServerIds += itemId
                return true
            }

            override suspend fun postInventory(folderId: String, jsonPayload: String): String = ""
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = ""
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = ""
            override suspend fun renameItem(itemId: String, newName: String): String = ""
            override suspend fun renameFolder(folderId: String, newName: String): String = ""
            override suspend fun purgeFolder(folderId: String): Boolean = true
        }
        val repo = InventoryRepository(fakeAis, UdpInventoryDataSource())
        val invFlow = MutableStateFlow(
            InventoryState(
                items = mapOf(
                    cofId to listOf(
                        InventoryItem(
                            id = deletedFolderLinkId,
                            parentId = cofId,
                            name = "Deleted Outfit",
                            assetType = ViewerSession.AT_LINK_FOLDER,
                            invType = 8,
                            description = "",
                            assetId = deletedOutfitId,
                        ),
                        InventoryItem(
                            id = otherFolderLinkId,
                            parentId = cofId,
                            name = "Other Outfit",
                            assetType = ViewerSession.AT_LINK_FOLDER,
                            invType = 8,
                            description = "",
                            assetId = otherOutfitId,
                        ),
                        InventoryItem(
                            id = wornItemLinkId,
                            parentId = cofId,
                            name = "Shirt",
                            assetType = ViewerSession.AT_LINK,
                            invType = 18,
                            description = "",
                            assetId = wornItemTargetId,
                        ),
                    ),
                ),
                loaded = setOf(cofId),
            ),
        )
        val coordinator = CofSyncCoordinator(
            mutex = Mutex(),
            currentCofId = { cofId },
            inventoryFlow = invFlow,
            fetchFolder = {},
            repositoryProvider = { repo },
            onSyncFailure = { _, _ -> },
        )

        assertTrue(coordinator.removeFolderLinksMatching(setOf(deletedOutfitId)))
        assertEquals(listOf(deletedFolderLinkId.toString()), deletedServerIds)
        val remainingIds = invFlow.value.items[cofId].orEmpty().map { it.id }.toSet()
        assertEquals(setOf(otherFolderLinkId, wornItemLinkId), remainingIds)
    }

    @Test
    fun failedUnloadedCofFetchAbortsMutationsWithoutLocalOrServerWrites(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val existingLinkId = UUID.randomUUID()
        val targetItem = InventoryItem(UUID.randomUUID(), rootId, "Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
        val existingLink = InventoryItem(existingLinkId, cofId, targetItem.name, ViewerSession.AT_LINK, 18, "", targetItem.id, flags = targetItem.flags)
        val newItem = InventoryItem(UUID.randomUUID(), rootId, "Jacket", 5, 18, "", UUID.randomUUID(), flags = WearableType.JACKET.code)

        val serverCalls = CopyOnWriteArrayList<String>()
        val fakeAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = false
            override suspend fun purgeFolder(folderId: String): Boolean = false
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean {
                serverCalls += "DELETE:$itemId"
                return true
            }
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(folderId: String, targetId: String, assetType: Int, invType: Int, name: String, description: String): String {
                serverCalls += "CREATE:$targetId"
                return UUID.randomUUID().toString()
            }
        }
        val repo = InventoryRepository(fakeAis, UdpInventoryDataSource())

        // Case 1: fetchFolder throws an exception.
        val invFlowThrow = MutableStateFlow(
            InventoryState(
                items = mapOf(cofId to listOf(existingLink)),
                loaded = emptySet(),
            ),
        )
        val throwFailures = CopyOnWriteArrayList<Pair<String, Throwable?>>()
        val throwingCoordinator = CofSyncCoordinator(
            mutex = Mutex(),
            currentCofId = { cofId },
            inventoryFlow = invFlowThrow,
            fetchFolder = { throw IllegalStateException("network timeout") },
            repositoryProvider = { repo },
            onSyncFailure = { msg, cause -> throwFailures += msg to cause },
        )

        assertFalse(throwingCoordinator.removeLinksByIds(cofId, listOf(existingLinkId)))
        assertFalse(throwingCoordinator.removeLinksMatching(cofId, setOf(targetItem.id)))
        assertFalse(throwingCoordinator.syncAddItems(itemsToLink = listOf(newItem), replacedItemIds = setOf(targetItem.id)))
        assertTrue("No server writes should occur when COF load fails: $serverCalls", serverCalls.isEmpty())
        assertEquals(listOf(existingLinkId), invFlowThrow.value.items[cofId]?.map { it.id })
        assertEquals(3, throwFailures.size)
        assertTrue(throwFailures.all { it.second is IllegalStateException })

        // Case 2: fetchFolder returns normally without marking cofId loaded.
        val invFlowUnloaded = MutableStateFlow(
            InventoryState(
                items = mapOf(cofId to listOf(existingLink)),
                loaded = emptySet(),
            ),
        )
        val unloadedFailures = CopyOnWriteArrayList<Pair<String, Throwable?>>()
        val silentFailCoordinator = CofSyncCoordinator(
            mutex = Mutex(),
            currentCofId = { cofId },
            inventoryFlow = invFlowUnloaded,
            fetchFolder = { /* leaves cofId unloaded */ },
            repositoryProvider = { repo },
            onSyncFailure = { msg, cause -> unloadedFailures += msg to cause },
        )

        assertFalse(silentFailCoordinator.removeLinksByIds(cofId, listOf(existingLinkId)))
        assertFalse(silentFailCoordinator.removeLinksMatching(cofId, setOf(targetItem.id)))
        assertFalse(silentFailCoordinator.syncAddItems(itemsToLink = listOf(newItem)))
        assertTrue("No server writes should occur when COF remains unloaded: $serverCalls", serverCalls.isEmpty())
        assertEquals(listOf(existingLinkId), invFlowUnloaded.value.items[cofId]?.map { it.id })
        assertEquals(3, unloadedFailures.size)
        assertTrue(unloadedFailures.all { it.second == null })
    }

    @Test
    fun brokenCofLinkWithNullAssetIdIsDeletedOnServerWhileRealItemsAreNeverDeleted(): Unit = runBlocking {
        val cofId = UUID.randomUUID()
        val brokenLinkId = UUID.randomUUID()
        val realItemId = UUID.randomUUID()
        val brokenLink = InventoryItem(brokenLinkId, cofId, "Broken Link", ViewerSession.AT_LINK, 18, "", assetId = null)
        val realItem = InventoryItem(realItemId, cofId, "Real Shirt", 5, 18, "", assetId = UUID.randomUUID())

        val deletedIds = CopyOnWriteArrayList<String>()
        val failDelete = AtomicBoolean(false)
        val fakeAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = false
            override suspend fun purgeFolder(folderId: String): Boolean = false
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean {
                deletedIds += itemId
                return !failDelete.get()
            }
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(folderId: String, targetId: String, assetType: Int, invType: Int, name: String, description: String): String = error("unused")
        }
        val repo = InventoryRepository(fakeAis, UdpInventoryDataSource())

        // 1) Broken link with null assetId is deleted on the server; real non-link item is not sent to server delete.
        val invFlow = MutableStateFlow(
            InventoryState(
                items = mapOf(cofId to listOf(brokenLink, realItem)),
                loaded = setOf(cofId),
            ),
        )
        val failures = CopyOnWriteArrayList<String>()
        val coordinator = CofSyncCoordinator(
            mutex = Mutex(),
            currentCofId = { cofId },
            inventoryFlow = invFlow,
            fetchFolder = {},
            repositoryProvider = { repo },
            onSyncFailure = { msg, _ -> failures += msg },
        )

        assertTrue(coordinator.removeLinksByIds(cofId, listOf(brokenLinkId, realItemId)))
        assertEquals(listOf(brokenLinkId.toString()), deletedIds)
        assertTrue(invFlow.value.items[cofId].orEmpty().isEmpty())
        assertTrue(failures.isEmpty())

        // 2) If server delete fails for a broken link, it stays in local COF, COF is marked stale, and failure is reported.
        deletedIds.clear()
        failDelete.set(true)
        invFlow.value = InventoryState(
            items = mapOf(cofId to listOf(brokenLink)),
            loaded = setOf(cofId),
        )
        assertFalse(coordinator.removeLinksMatching(cofId, setOf(brokenLinkId)))
        assertEquals(listOf(brokenLinkId.toString()), deletedIds)
        assertEquals(listOf(brokenLinkId), invFlow.value.items[cofId]?.map { it.id })
        assertFalse(cofId in invFlow.value.loaded)
        assertEquals(1, failures.size)
    }

    @Test
    fun failedPostCreationCofRefreshMarksCofStaleReportsFailureAndAvoidsDuplicateAlerts(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val itemA = InventoryItem(UUID.randomUUID(), rootId, "Shirt A", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
        val itemB = InventoryItem(UUID.randomUUID(), rootId, "Pants B", 5, 18, "", UUID.randomUUID(), flags = WearableType.PANTS.code)

        // 1) needsCofRefresh=true and fetchFolder throws -> marks COF stale, reports failure once, returns false.
        val emptyIdAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = false
            override suspend fun purgeFolder(folderId: String): Boolean = false
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(folderId: String, targetId: String, assetType: Int, invType: Int, name: String, description: String): String = ""
        }
        val emptyIdRepo = InventoryRepository(emptyIdAis, UdpInventoryDataSource())

        val invFlow1 = MutableStateFlow(InventoryState(items = mapOf(cofId to emptyList()), loaded = setOf(cofId)))
        val failures1 = CopyOnWriteArrayList<Pair<String, Throwable?>>()
        val coordinator1 = CofSyncCoordinator(
            mutex = Mutex(),
            currentCofId = { cofId },
            inventoryFlow = invFlow1,
            fetchFolder = { throw IllegalStateException("refresh failed") },
            repositoryProvider = { emptyIdRepo },
            onSyncFailure = { msg, cause -> failures1 += msg to cause },
            canFetchCof = { true },
        )
        assertFalse(coordinator1.syncAddItems(itemsToLink = listOf(itemA)))
        assertFalse("COF must be marked stale when post-creation refresh throws", cofId in invFlow1.value.loaded)
        assertEquals(1, failures1.size)
        assertTrue(failures1.single().second is IllegalStateException)

        // 2) needsCofRefresh=true and canFetchCof() == false -> marks COF stale, reports failure once, returns false.
        val invFlow2 = MutableStateFlow(InventoryState(items = mapOf(cofId to emptyList()), loaded = setOf(cofId)))
        val failures2 = CopyOnWriteArrayList<Pair<String, Throwable?>>()
        val coordinator2 = CofSyncCoordinator(
            mutex = Mutex(),
            currentCofId = { cofId },
            inventoryFlow = invFlow2,
            fetchFolder = { error("should not be called when canFetchCof is false") },
            repositoryProvider = { emptyIdRepo },
            onSyncFailure = { msg, cause -> failures2 += msg to cause },
            canFetchCof = { false },
        )
        assertFalse(coordinator2.syncAddItems(itemsToLink = listOf(itemA)))
        assertFalse("COF must be marked stale when post-creation refresh cannot run", cofId in invFlow2.value.loaded)
        assertEquals(1, failures2.size)
        assertNull(failures2.single().second)

        // 3) Both creation failure (invalid UUID) and refresh failure (empty ID + failing fetchFolder) -> single onSyncFailure alert.
        val mixedAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = false
            override suspend fun purgeFolder(folderId: String): Boolean = false
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(folderId: String, targetId: String, assetType: Int, invType: Int, name: String, description: String): String = if (targetId == itemA.id.toString()) "not-a-uuid" else ""
        }
        val mixedRepo = InventoryRepository(mixedAis, UdpInventoryDataSource())
        val invFlow3 = MutableStateFlow(InventoryState(items = mapOf(cofId to emptyList()), loaded = setOf(cofId)))
        val failures3 = CopyOnWriteArrayList<Pair<String, Throwable?>>()
        val coordinator3 = CofSyncCoordinator(
            mutex = Mutex(),
            currentCofId = { cofId },
            inventoryFlow = invFlow3,
            fetchFolder = { throw IllegalStateException("refresh also failed") },
            repositoryProvider = { mixedRepo },
            onSyncFailure = { msg, cause -> failures3 += msg to cause },
            canFetchCof = { true },
        )
        assertFalse(coordinator3.syncAddItems(itemsToLink = listOf(itemA, itemB)))
        assertFalse(cofId in invFlow3.value.loaded)
        assertEquals("Should emit only one onSyncFailure when both create and refresh fail", 1, failures3.size)
    }

    @Test
    fun syncAddItemsNeverCreatesSelfReferentialAtLinkFolderTargetingCof() = runBlocking {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val existingBaseOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000047")
        val existingFolderLinkId = UUID.fromString("10000000-0000-4000-8000-000000000047")
        val shirtItem = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000501"),
            parentId = rootId,
            name = "Blue Shirt",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.fromString("20000000-0000-4000-8000-000000000501"),
            flags = WearableType.SHIRT.code,
        )
        val cofFolder = InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)
        val existingFolderLink = InventoryItem(
            id = existingFolderLinkId,
            parentId = cofId,
            name = "Saved Base",
            assetType = ViewerSession.AT_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = existingBaseOutfitId,
        )

        val createdRequests = CopyOnWriteArrayList<Pair<Int, String>>()
        val deletedIds = CopyOnWriteArrayList<String>()
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = false
            override suspend fun purgeFolder(folderId: String): Boolean = false
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean {
                deletedIds += itemId
                return true
            }
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String {
                createdRequests += assetType to targetId
                return UUID.randomUUID().toString()
            }
            override suspend fun createLinks(
                folderId: String,
                links: List<app.linkpoint.core.inventory.AisLinkRequest>,
            ): List<String?> = links.map { req ->
                createLink(folderId, req.targetId, req.assetType, req.invType, req.name, req.description)
            }
        }
        val repo = InventoryRepository(ais, UdpInventoryDataSource())
        val invFlow = MutableStateFlow(
            InventoryState(
                rootId = rootId,
                folders = mapOf(
                    rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                    cofId to cofFolder,
                ),
                items = mapOf(
                    cofId to listOf(existingFolderLink),
                    rootId to listOf(shirtItem),
                ),
                loaded = setOf(cofId, rootId),
            ),
        )
        val coordinator = CofSyncCoordinator(
            mutex = Mutex(),
            currentCofId = { cofId },
            inventoryFlow = invFlow,
            fetchFolder = { error("COF already loaded") },
            repositoryProvider = { repo },
            onSyncFailure = { msg, cause -> error("Unexpected sync failure: $msg ($cause)") },
        )

        val ok = coordinator.syncAddItems(
            itemsToLink = listOf(shirtItem),
            baseOutfitFolder = cofFolder,
        )
        assertTrue(ok)
        assertTrue(
            "syncAddItems must never emit AT_LINK_FOLDER targeting cofId, got $createdRequests",
            createdRequests.none { (assetType, targetId) ->
                assetType == ViewerSession.AT_LINK_FOLDER && targetId == cofId.toString()
            },
        )
        assertTrue(
            "syncAddItems must still emit AT_LINK for normal items",
            createdRequests.any { (assetType, targetId) ->
                assetType == ViewerSession.AT_LINK && targetId == shirtItem.id.toString()
            },
        )
        assertTrue(
            "syncAddItems must not delete existing base outfit folder link when baseOutfitFolder is cofId",
            deletedIds.isEmpty(),
        )
        assertTrue(
            "Local COF must never contain an AT_LINK_FOLDER targeting cofId",
            invFlow.value.items[cofId].orEmpty().none {
                it.assetType == ViewerSession.AT_LINK_FOLDER && it.assetId == cofId
            },
        )
    }

    private companion object {
        fun simAgentWearablesUpdate(
            agentId: UUID,
            sessionId: UUID,
            serialNum: Long,
            wearables: List<WornWearable>,
        ): Outgoing {
            val w = WireWriter()
                .uuid(agentId)
                .uuid(sessionId)
                .u32(serialNum)
                .u8(wearables.size)
            for (wearable in wearables) {
                w.uuid(wearable.itemId)
                w.uuid(wearable.assetId)
                w.u8(wearable.wearableType.code)
            }
            return Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true)
        }
    }
}
