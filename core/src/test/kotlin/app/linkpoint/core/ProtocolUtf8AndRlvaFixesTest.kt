package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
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
import app.linkpoint.core.net.truncateUtf8Bytes
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.RlvaEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Targeted regression tests covering:
 * 1. Login `AgentWearablesRequest` & `wearItem` sync guard before `Incoming.AgentWearablesUpdate`.
 * 2. Outbound `AgentIsNowWearing` only (never simulator-only `AgentWearablesUpdate`).
 * 3. UTF-8 byte-length truncation for `WireWriter.str1` across CJK and emoji strings.
 * 4. Distinct `OutfitActionResult` reasons (`BlockedByRlva` vs `Failed` vs `Success`).
 * 5. Case-insensitive RLVa rules, object kill / attachment detach lock release, per-point detach checks, and `@getinvworn`.
 */
class ProtocolUtf8AndRlvaFixesTest {

    private class MiniFakeSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val receivedIds = CopyOnWriteArrayList<Int>()
        val receivedPackets = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
        val activitySignal = TestSignal()

        @Volatile var running = true
        private var seq = 0
        private var client: java.net.SocketAddress? = null

        private val thread = Thread {
            val buf = ByteArray(4096)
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
                receivedIds += p.messageId
                receivedPackets += p.messageId to p.body
                activitySignal.signal()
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

    private fun noopHttp(): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(404, ByteArray(0))
    }

    private fun buildLogin(sim: MiniFakeSim, rootId: UUID, cofId: UUID, myOutfitsId: UUID, outfitId: UUID): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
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
            InventoryFolder(outfitId, myOutfitsId, "Empty Outfit", -1, 1),
        ),
    )

    private fun simAgentWearablesUpdate(agentId: UUID, serialNum: Long, wearables: List<WornWearable>): Outgoing {
        val w = WireWriter().uuid(agentId).uuid(UUID.randomUUID()).u32(serialNum).u8(wearables.size)
        for (entry in wearables) {
            w.uuid(entry.itemId).uuid(entry.assetId).u8(entry.wearableType.code and 0xFF)
        }
        return Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true)
    }

    @Test
    fun `truncateUtf8Bytes preserves code points and surrogate pairs within 254 bytes`() {
        val cjk254 = "漢".repeat(254) // 762 UTF-8 bytes
        val truncCjk = truncateUtf8Bytes(cjk254, 254)
        assertTrue(truncCjk.toByteArray(Charsets.UTF_8).size <= 254)
        assertEquals(84, truncCjk.length) // 84 * 3 = 252 bytes
        assertEquals(truncCjk, String(truncCjk.toByteArray(Charsets.UTF_8), Charsets.UTF_8))

        val emoji254 = "🚀".repeat(254) // 1016 UTF-8 bytes, surrogate pairs
        val truncEmoji = truncateUtf8Bytes(emoji254, 254)
        assertTrue(truncEmoji.toByteArray(Charsets.UTF_8).size <= 254)
        assertEquals(63 * 2, truncEmoji.length) // 63 * 4 = 252 bytes, no split surrogate
        assertFalse(Character.isHighSurrogate(truncEmoji.last()))

        // All 4 Messages builders must encode 254-char CJK and emoji names/descriptions without throwing.
        val id = UUID.randomUUID()
        val packets = listOf(
            Messages.rezSingleAttachmentFromInv(id, id, id, name = cjk254, description = emoji254),
            Messages.rezObject(id, id, id, id, rayStart = Vec3.ZERO, rayEnd = Vec3.ZERO, name = cjk254, description = emoji254),
            Messages.createInventoryItem(id, id, id, name = cjk254, description = emoji254),
            Messages.linkInventoryItem(id, id, id, id, assetType = 24, invType = 18, name = cjk254, description = emoji254),
        )
        assertEquals(4, packets.size)
        for (pkt in packets) {
            assertTrue(pkt.body.isNotEmpty())
        }
    }

    @Test
    fun `inventory UDP packet builders truncate CJK and emoji strings by UTF-8 bytes without splitting surrogates`() {
        val cjk254 = "漢".repeat(254) // 762 UTF-8 bytes
        val emoji254 = "🚀".repeat(254) // 1016 UTF-8 bytes, surrogate pairs
        val id = UUID.randomUUID()
        val folder = InventoryFolder(id = id, parentId = id, name = emoji254, typeDefault = -1, version = 1)
        val itemCjkEmoji = InventoryItem(
            id = id,
            parentId = id,
            name = emoji254,
            assetType = 10,
            invType = 10,
            description = cjk254,
            assetId = id,
        )
        val itemEmojiCjk = itemCjkEmoji.copy(name = cjk254, description = emoji254)

        fun assertValidUtf8Within(decoded: String, maxBytes: Int) {
            val bytes = decoded.toByteArray(Charsets.UTF_8)
            assertTrue("Expected <= $maxBytes UTF-8 bytes, got ${bytes.size}", bytes.size <= maxBytes)
            assertFalse("Decoded string must not contain U+FFFD replacement char", '\uFFFD' in decoded)
            if (decoded.isNotEmpty()) {
                assertFalse("Decoded string must not end with lone high surrogate", Character.isHighSurrogate(decoded.last()))
                assertFalse("Decoded string must not start with lone low surrogate", Character.isLowSurrogate(decoded.first()))
            }
        }

        // 1. updateInventoryItem: name <= 63 bytes, description <= 127 bytes
        for (item in listOf(itemCjkEmoji, itemEmojiCjk)) {
            val pkt = Messages.updateInventoryItem(id, id, item)
            val r = WireReader(pkt.body)
            val _ = r.bytes(16 * 3 + 1 + 16 * 5 + 4 + 4 * 5 + 1 + 16 + 1 + 1 + 4 + 1 + 4)
            val decodedName = r.str1()
            val decodedDesc = r.str1()
            assertEquals(truncateUtf8Bytes(item.name, 63), decodedName)
            assertEquals(truncateUtf8Bytes(item.description, 127), decodedDesc)
            assertValidUtf8Within(decodedName, 63)
            assertValidUtf8Within(decodedDesc, 127)
        }

        // 2. inventoryDescendents: folder name <= 63 bytes, item name <= 63 bytes, item description <= 127 bytes
        val descPkt = Messages.inventoryDescendents(
            folderId = id,
            ownerId = id,
            version = 1,
            descendents = 2,
            folders = listOf(folder, folder.copy(name = cjk254)),
            items = listOf(itemCjkEmoji, itemEmojiCjk),
        )
        run {
            val r = WireReader(descPkt.body)
            val _ = r.bytes(16 + 16 + 4 + 4)
            assertEquals(2, r.u8())
            for (expectedName in listOf(emoji254, cjk254)) {
                val _ = r.bytes(16 + 16 + 1)
                val decodedFolderName = r.str1()
                assertEquals(truncateUtf8Bytes(expectedName, 63), decodedFolderName)
                assertValidUtf8Within(decodedFolderName, 63)
            }
            assertEquals(2, r.u8())
            for (item in listOf(itemCjkEmoji, itemEmojiCjk)) {
                val _ = r.bytes(16 * 5 + 4 * 5 + 1 + 16 + 1 + 1 + 4 + 1 + 4)
                val decodedName = r.str1()
                val decodedDesc = r.str1()
                val _ = r.bytes(4 + 4)
                assertEquals(truncateUtf8Bytes(item.name, 63), decodedName)
                assertEquals(truncateUtf8Bytes(item.description, 127), decodedDesc)
                assertValidUtf8Within(decodedName, 63)
                assertValidUtf8Within(decodedDesc, 127)
            }
        }

        // 3. rezScript: name <= 254 bytes, description <= 254 bytes
        for ((name, desc) in listOf(cjk254 to emoji254, emoji254 to cjk254)) {
            val pkt = Messages.rezScript(id, id, localId = 42L, name = name, description = desc)
            val r = WireReader(pkt.body)
            val _ = r.bytes(16 * 3 + 4 + 1 + 16 * 5 + 4 * 5 + 1 + 16 + 1 + 1 + 4 + 1 + 4)
            val decodedName = r.str1()
            val decodedDesc = r.str1()
            assertEquals(truncateUtf8Bytes(name, 254), decodedName)
            assertEquals(truncateUtf8Bytes(desc, 254), decodedDesc)
            assertValidUtf8Within(decodedName, 254)
            assertValidUtf8Within(decodedDesc, 254)
        }

        // 4. updateTaskInventory: name <= 254 bytes, description <= 254 bytes
        for (item in listOf(itemCjkEmoji, itemEmojiCjk)) {
            val pkt = Messages.updateTaskInventory(id, id, localId = 42L, item = item)
            val r = WireReader(pkt.body)
            val _ = r.bytes(16 * 2 + 4 + 1 + 16 * 5 + 4 * 5 + 1 + 16 + 1 + 1 + 4 + 1 + 4)
            val decodedName = r.str1()
            val decodedDesc = r.str1()
            assertEquals(truncateUtf8Bytes(item.name, 254), decodedName)
            assertEquals(truncateUtf8Bytes(item.description, 254), decodedDesc)
            assertValidUtf8Within(decodedName, 254)
            assertValidUtf8Within(decodedDesc, 254)
        }

        // 5. Four 63-byte sibling inventory builders: createInventoryFolder, updateInventoryFolder, moveInventoryItem, copyInventoryItem
        for (input in listOf(cjk254, emoji254)) {
            val expected = truncateUtf8Bytes(input, 63)

            val createFolder = Messages.createInventoryFolder(id, id, id, id, name = input)
            val rCreate = WireReader(createFolder.body)
            val _ = rCreate.bytes(16 * 4 + 1)
            val decodedCreate = rCreate.str1()
            assertEquals(expected, decodedCreate)
            assertValidUtf8Within(decodedCreate, 63)

            val updateFolder = Messages.updateInventoryFolder(id, id, id, id, name = input)
            val rUpdate = WireReader(updateFolder.body)
            val _ = rUpdate.bytes(16 * 2 + 1 + 16 * 2 + 1)
            val decodedUpdate = rUpdate.str1()
            assertEquals(expected, decodedUpdate)
            assertValidUtf8Within(decodedUpdate, 63)

            val moveItem = Messages.moveInventoryItem(id, id, id, id, newName = input)
            val rMove = WireReader(moveItem.body)
            val _ = rMove.bytes(16 * 2 + 1 + 1 + 16 * 2)
            val decodedMove = rMove.str1()
            assertEquals(expected, decodedMove)
            assertValidUtf8Within(decodedMove, 63)

            val copyItem = Messages.copyInventoryItem(id, id, id, id, newName = input)
            val rCopy = WireReader(copyItem.body)
            val _ = rCopy.bytes(16 * 2 + 1 + 4 + 16 * 3)
            val decodedCopy = rCopy.str1()
            assertEquals(expected, decodedCopy)
            assertValidUtf8Within(decodedCopy, 63)
        }

        // 6. Edge cases: empty strings produce 1-byte NUL-terminated str1; ASCII within limits is preserved identically.
        val emptyItem = itemCjkEmoji.copy(name = "", description = "")
        val emptyUpdate = Messages.updateInventoryItem(id, id, emptyItem)
        val rEmpty = WireReader(emptyUpdate.body)
        val _ = rEmpty.bytes(16 * 3 + 1 + 16 * 5 + 4 + 4 * 5 + 1 + 16 + 1 + 1 + 4 + 1 + 4)
        assertEquals(1, rEmpty.u8())
        assertEquals(0, rEmpty.u8())
        assertEquals(1, rEmpty.u8())
        assertEquals(0, rEmpty.u8())

        val asciiName63 = "a".repeat(63)
        val asciiDesc127 = "b".repeat(127)
        val asciiItem = itemCjkEmoji.copy(name = asciiName63, description = asciiDesc127)
        val asciiUpdate = Messages.updateInventoryItem(id, id, asciiItem)
        val rAscii = WireReader(asciiUpdate.body)
        val _ = rAscii.bytes(16 * 3 + 1 + 16 * 5 + 4 + 4 * 5 + 1 + 16 + 1 + 1 + 4 + 1 + 4)
        assertEquals(asciiName63, rAscii.str1())
        assertEquals(asciiDesc127, rAscii.str1())
    }

    @Test
    fun `wearItem blocks before initial wearable sync and transmits only AgentIsNowWearing after sync`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        MiniFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId, myOutfitsId, outfitId))
                sim.activitySignal.awaitCondition(what = "AgentWearablesRequest") { Msg.AgentWearablesRequest in sim.receivedIds }
                assertTrue("Login must send AgentWearablesRequest", Msg.AgentWearablesRequest in sim.receivedIds)

                // Before Incoming.AgentWearablesUpdate arrives, wearItem must NOT transmit AgentIsNowWearing.
                val shirt = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = rootId,
                    name = "New Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                )
                assertFalse("wearItem must block before initial wearable sync", session.wearItem(shirt))
                delay(100)
                assertFalse(
                    "AgentIsNowWearing must not be sent before initial wearable sync",
                    Msg.AgentIsNowWearing in sim.receivedIds,
                )
                assertTrue("Worn map must stay empty until server syncs", session.wornWearables.value.isEmpty())

                // Now deliver Incoming.AgentWearablesUpdate from simulator with existing body parts.
                val shapeId = UUID.randomUUID()
                val skinId = UUID.randomUUID()
                sim.inject(
                    simAgentWearablesUpdate(
                        sim.agent,
                        serialNum = 1L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID()),
                            WornWearable(WearableType.SKIN, skinId, UUID.randomUUID()),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "2 worn wearables") { it.size == 2 }

                // Now wearItem succeeds, keeps existing body parts intact, and sends ONLY AgentIsNowWearing.
                assertTrue(session.wearItem(shirt))
                sim.activitySignal.awaitCondition(what = "AgentIsNowWearing") { Msg.AgentIsNowWearing in sim.receivedIds }
                assertFalse(
                    "Client must never send outbound AgentWearablesUpdate",
                    Msg.AgentWearablesUpdate in sim.receivedIds,
                )
                val nowWearingBody = sim.receivedPackets.last { it.first == Msg.AgentIsNowWearing }.second
                val r = WireReader(nowWearingBody)
                r.uuid()
                r.uuid()
                val wornCodes = List(r.u8()) { r.uuid() to r.u8() }.toMap()
                assertEquals(WearableType.SHAPE.code, wornCodes[shapeId])
                assertEquals(WearableType.SKIN.code, wornCodes[skinId])
                assertEquals(WearableType.SHIRT.code, wornCodes[shirt.id])
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `wearOutfitFolderResult distinguishes RLVa blocks from non-RLVa failures`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        MiniFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId, myOutfitsId, outfitId))
                // Mark empty outfit folder as loaded
                val invField = ViewerSession::class.java.getDeclaredField("_inventory")
                invField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = invFlow.value.items + (outfitId to emptyList()) + (cofId to emptyList()),
                    loaded = invFlow.value.loaded + outfitId + cofId,
                )

                // Empty folder -> Failed (NOT BlockedByRlva!)
                val emptyRes = session.wearOutfitFolderResult(outfitId, replace = true)
                assertTrue("Empty outfit should return Failed, got $emptyRes", emptyRes is OutfitActionResult.Failed)

                // With RLVa restriction -> BlockedByRlva
                session.setRlvaEnabled(true)
                session.rlva.processCommand(UUID.randomUUID(), "Collar", "@addoutfit=n")
                val blockedRes = session.wearOutfitFolderResult(outfitId, replace = false)
                assertTrue("RLVa denial should return BlockedByRlva, got $blockedRes", blockedRes is OutfitActionResult.BlockedByRlva)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `rlva mixed-case options per-point detach checks detach release and getinvworn work`() = runBlocking {
        val rlva = RlvaEngine(enabled = true)
        val collarId = UUID.randomUUID()

        // Mixed-case rules must match case-insensitively.
        rlva.processCommand(collarId, "Collar", "@detach:Chest=n,remoutfit:Shirt=n")
        assertFalse(rlva.canDetach("Chest"))
        assertFalse(rlva.canDetach("chest"))
        assertTrue(rlva.canDetach("Left Hand"))
        assertFalse(rlva.canRemoveOutfit("Shirt"))
        assertFalse(rlva.canRemoveOutfit("shirt"))
        assertTrue(rlva.canRemoveOutfit("pants"))

        // formatSharedFolderReply respects explicit worn masks rather than hardcoding |00.
        assertEquals(
            "|12,Casual|10,Formal|30",
            rlva.formatSharedFolderReply(
                subFolderNames = listOf("Formal", "Casual"),
                includeWornState = true,
                selfWornMask = "12",
                childWornMasks = mapOf("Casual" to "10", "Formal" to "30"),
            ),
        )

        // Session-level per-point detach enforcement and detach/kill lock release.
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()
        MiniFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId, myOutfitsId, outfitId))
                session.setRlvaEnabled(true)

                val chestItem = InventoryItem(UUID.randomUUID(), rootId, "Chest Collar", 6, 6, "", UUID.randomUUID())
                val handItem = InventoryItem(UUID.randomUUID(), rootId, "Hand Watch", 6, 6, "", UUID.randomUUID())

                // Attach chestItem on Chest (point 1) and handItem on Left Hand (point 5).
                assertTrue(session.attachInventoryItem(chestItem, attachmentPt = 1))
                assertTrue(session.attachInventoryItem(handItem, attachmentPt = 5))
                assertEquals("chest", session.resolveAttachmentPointName(chestItem.id))
                assertEquals("left hand", session.resolveAttachmentPointName(handItem.id))

                // Lock Chest via mixed-case @detach:Chest=n; handItem locks @fly=n.
                session.rlva.processCommand(chestItem.id, "Chest Collar", "@detach:Chest=n")
                session.rlva.processCommand(handItem.id, "Hand Watch", "@fly=n")
                assertFalse(session.rlva.canFly())

                // Detaching chestItem without explicit point name resolves "Chest" and is blocked!
                assertFalse(session.detachInventoryItem(chestItem.id))

                // Detaching handItem succeeds and releases its @fly=n restriction!
                assertTrue(session.detachInventoryItem(handItem.id))
                assertTrue("Detaching handItem must release its RLVa restrictions", session.rlva.canFly())

                // Killing an in-world object via KillObject releases its RLVa restrictions.
                val worldLockerLocalId = 7777L
                val worldLockerFullId = UUID.randomUUID()
                session.scene.putForTest(
                    app.linkpoint.core.scene.SimObject(
                        localId = worldLockerLocalId,
                        fullId = worldLockerFullId,
                    ),
                )
                session.rlva.processCommand(worldLockerFullId, "World Locker", "@sit=n")
                assertFalse(session.rlva.canSit())

                // Inject KillObject packet for worldLockerLocalId followed by an ordered UUIDNameReply barrier
                // so we wake strictly after onMessage finishes both scene removal and RLVa release.
                sim.inject(
                    Outgoing(
                        Msg.KillObject,
                        WireWriter().u8(1).u32(worldLockerLocalId).toByteArray(),
                        true,
                    ),
                )
                val barrierId = UUID.randomUUID()
                sim.inject(
                    Outgoing(
                        Msg.UUIDNameReply,
                        WireWriter().u8(1).uuid(barrierId).str1("Sync").str1("Barrier").toByteArray(),
                        true,
                    ),
                )
                val _ = session.knownNames.awaitState(what = "KillObject barrier processed") { barrierId in it }
                assertTrue("KillObject must release RLVa restrictions owned by killed object", session.rlva.canSit())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
