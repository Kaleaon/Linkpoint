package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventorySortOrder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.PreparedInventoryQuery
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.ImDialog
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Unit and wire tests for inventory recent/type filtering, creationDate sorting,
 * permission masks, and `ViewerSession.giveInventoryItem`.
 */
class InventoryGiveAndFilterTest {

    private class GiveTestSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 150 }
        val agent: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val imsReceived = CopyOnWriteArrayList<Incoming.InstantMessage>()
        val imsSignal = TestSignal()

        @Volatile private var running = true

        @Volatile private var client: SocketAddress? = null
        private var seq = 0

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
                val pkt = PacketCodec.decode(buf, dp.length)
                if (pkt.reliable) send(Messages.packetAck(listOf(pkt.sequence)))
                when (pkt.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent)
                                    .uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 30f)
                                    .vec3(1f, 0f, 0f)
                                    .u64((1000L * 256 shl 32) or (1001L * 256))
                                    .u32(0)
                                    .u16(0)
                                    .toByteArray(),
                                true,
                            ),
                        )
                        send(
                            Outgoing(
                                Msg.RegionHandshake,
                                WireWriter()
                                    .u32(0)
                                    .u8(13)
                                    .str1("Offer Region")
                                    .uuid(UUID.randomUUID())
                                    .bool(false)
                                    .f32(20f)
                                    .toByteArray(),
                                true,
                            ),
                        )
                    }

                    Msg.ImprovedInstantMessage -> {
                        val parsed = Messages.parse(Msg.ImprovedInstantMessage, pkt.body)
                        if (parsed is Incoming.InstantMessage) {
                            imsReceived += parsed
                            imsSignal.signal()
                        }
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(UUID.randomUUID()).u8(1).uuid(UUID(0, 0)).toByteArray(),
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

        fun send(msg: Outgoing) {
            val dest = client ?: return
            val encoded = PacketCodec.encode(++seq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
            val _ = runCatching { socket.send(DatagramPacket(encoded, encoded.size, dest)) }
        }

        fun injectUpdateCreateInventoryItem(
            itemId: UUID,
            parentFolderId: UUID,
            name: String,
            assetType: Int,
            ownerMask: Long,
            creationDate: Int = 1_765_000_000,
        ) {
            val body = WireWriter()
                .uuid(agent)
                .bool(true)
                .uuid(UUID.randomUUID())
                .u8(1)
                .uuid(itemId)
                .uuid(parentFolderId)
                .u32(0L)
                .uuid(UUID.randomUUID())
                .uuid(agent)
                .uuid(Messages.NULL_UUID)
                .u32(0x7FFFFFFFL).u32(ownerMask).u32(0L).u32(0L).u32(0x7FFFFFFFL)
                .bool(false)
                .uuid(UUID.randomUUID())
                .u8(assetType and 0xFF)
                .u8(assetType and 0xFF)
                .u32(0L)
                .u8(0)
                .s32(0)
                .str1(name)
                .str1("")
                .s32(creationDate)
                .u32(0x12345678L)
                .toByteArray()
            send(Outgoing(Msg.UpdateCreateInventoryItem, body, true))
        }

        override fun close() {
            running = false
            val _ = runCatching { socket.close() }
        }
    }

    private val invRoot = UUID.fromString("a0a0a0a0-0000-4000-8000-000000000000")
    private val clothingFolder = UUID.fromString("a0a0a0a0-0000-4000-8000-000000000005")
    private val landmarksFolder = UUID.fromString("a0a0a0a0-0000-4000-8000-000000000003")
    private val objectsFolder = UUID.fromString("a0a0a0a0-0000-4000-8000-000000000006")
    private val trashFolder = UUID.fromString("a0a0a0a0-0000-4000-8000-000000000014")

    private val noHttp = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
    }

    @Test
    fun inventoryStateRecentAndSearchSupportDateSortingTypeFilteringAndUnloadedCount() {
        val jacket = InventoryItem(
            id = UUID.fromString("b0000000-0000-4000-8000-000000000001"),
            parentId = clothingFolder,
            name = "Cyberpunk Jacket",
            assetType = 5,
            invType = 18,
            description = "Neon coat",
            assetId = UUID.randomUUID(),
            creationDate = 1_765_000_500,
        )
        val boots = InventoryItem(
            id = UUID.fromString("b0000000-0000-4000-8000-000000000002"),
            parentId = clothingFolder,
            name = "Alpha Boots",
            assetType = 5,
            invType = 18,
            description = "Neon footwear",
            assetId = UUID.randomUUID(),
            creationDate = 1_765_000_100,
        )
        val landmark = InventoryItem(
            id = UUID.fromString("b0000000-0000-4000-8000-000000000003"),
            parentId = landmarksFolder,
            name = "Neon Plaza",
            assetType = 3,
            invType = 3,
            description = "Downtown hangout",
            assetId = UUID.randomUUID(),
            creationDate = 1_765_000_900,
        )
        val trashedNewest = InventoryItem(
            id = UUID.fromString("b0000000-0000-4000-8000-000000000004"),
            parentId = trashFolder,
            name = "Deleted Hat",
            assetType = 5,
            invType = 18,
            description = "Neon hat",
            assetId = UUID.randomUUID(),
            creationDate = 1_765_009_999,
        )
        val state = InventoryState(
            rootId = invRoot,
            folders = listOf(
                InventoryFolder(invRoot, null, "My Inventory", 8, 1),
                InventoryFolder(clothingFolder, invRoot, "Clothing", 5, 1),
                InventoryFolder(landmarksFolder, invRoot, "Landmarks", 3, 1),
                InventoryFolder(objectsFolder, invRoot, "Objects", 6, 1),
                InventoryFolder(trashFolder, invRoot, "Trash", 14, 1),
            ).associateBy { it.id },
            items = mapOf(
                clothingFolder to listOf(boots, jacket),
                landmarksFolder to listOf(landmark),
                trashFolder to listOf(trashedNewest),
            ),
            loaded = setOf(invRoot, clothingFolder, landmarksFolder),
        )

        assertEquals(2, state.unloadedFolderCount)

        // Recent excludes Trash and orders newest first
        val recentAll = state.recentItems(minCreationDateSec = 1_765_000_200)
        assertEquals(listOf("Neon Plaza", "Cyberpunk Jacket"), recentAll.map { it.name })

        // Recent with asset-type filter
        val recentClothing = state.recentItems(minCreationDateSec = 1_765_000_000, assetTypes = setOf(5))
        assertEquals(listOf("Cyberpunk Jacket", "Alpha Boots"), recentClothing.map { it.name })

        // Recent sorted A-Z
        val recentAlpha = state.recentItems(
            minCreationDateSec = 1_765_000_000,
            assetTypes = setOf(5),
            sortOrder = InventorySortOrder.NAME_ASC,
        )
        assertEquals(listOf("Alpha Boots", "Cyberpunk Jacket"), recentAlpha.map { it.name })

        // Search with type filter and newest-first sort (excludes Trash by default)
        val searchNeonClothing = state.searchItems(
            query = "neon",
            assetTypes = setOf(5),
            sortOrder = InventorySortOrder.NEWEST_FIRST,
        )
        assertEquals(listOf("Cyberpunk Jacket", "Alpha Boots"), searchNeonClothing.map { it.name })

        // Search with includeTrash = true includes trashed items sorted newest first
        val searchNeonClothingWithTrash = state.searchItems(
            query = "neon",
            assetTypes = setOf(5),
            includeTrash = true,
            sortOrder = InventorySortOrder.NEWEST_FIRST,
        )
        assertEquals(listOf("Deleted Hat", "Cyberpunk Jacket", "Alpha Boots"), searchNeonClothingWithTrash.map { it.name })

        val searchNeonLandmark = state.searchItems(
            query = "neon",
            assetTypes = setOf(3),
            sortOrder = InventorySortOrder.NAME_ASC,
        )
        assertEquals(listOf("Neon Plaza"), searchNeonLandmark.map { it.name })
    }

    @Test
    fun inventoryItemPermissionHelpersCheckTransferAndCopyMasks() {
        val fullPerm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = objectsFolder,
            name = "Full Perm",
            assetType = 6,
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
        )
        assertTrue(fullPerm.canCopy)
        assertTrue(fullPerm.canTransfer)

        val noCopyTransfer = fullPerm.copy(ownerMask = InventoryItem.PERM_TRANSFER)
        assertFalse(noCopyTransfer.canCopy)
        assertTrue(noCopyTransfer.canTransfer)

        val noTransferCopy = fullPerm.copy(ownerMask = InventoryItem.PERM_COPY)
        assertTrue(noTransferCopy.canCopy)
        assertFalse(noTransferCopy.canTransfer)
    }

    @Test
    fun giveInventoryItemSendsOfferPacketRemovesNoCopyAndRejectsRestrictedItems() = runBlocking {
        GiveTestSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val fixedNowMs = 1_765_000_500_000L
            val session = ViewerSession(
                noHttp,
                sc,
                clock = { fixedNowMs },
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            val loginResult = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 777,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "",
                firstName = "Tester",
                lastName = "Resident",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = invRoot.toString(),
                inventorySkeleton = listOf(
                    InventoryFolder(invRoot, UUID(0, 0), "My Inventory", 8, 1),
                    InventoryFolder(landmarksFolder, invRoot, "Landmarks", 3, 1),
                    InventoryFolder(objectsFolder, invRoot, "Objects", 6, 1),
                    InventoryFolder(trashFolder, invRoot, "Trash", 14, 1),
                ),
                mfaHash = null,
                raw = emptyMap(),
            )
            session.connect(loginResult)
            assertEquals(fixedNowMs / 1000L, session.loginTimestampSec)

            val recipient = UUID.fromString("22222222-3333-4444-5555-666666666666")
            val copyableId = UUID.fromString("c0000000-0000-4000-8000-000000000001")
            val noCopyId = UUID.fromString("c0000000-0000-4000-8000-000000000002")
            val noTransferId = UUID.fromString("c0000000-0000-4000-8000-000000000003")
            val trashedId = UUID.fromString("c0000000-0000-4000-8000-000000000004")

            sim.injectUpdateCreateInventoryItem(
                itemId = copyableId,
                parentFolderId = landmarksFolder,
                name = "Welcome Hub",
                assetType = 3,
                ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
            )
            sim.injectUpdateCreateInventoryItem(
                itemId = noCopyId,
                parentFolderId = objectsFolder,
                name = "Rare Gacha Box",
                assetType = 6,
                ownerMask = InventoryItem.PERM_TRANSFER,
            )
            sim.injectUpdateCreateInventoryItem(
                itemId = noTransferId,
                parentFolderId = objectsFolder,
                name = "Bound Sword",
                assetType = 6,
                ownerMask = InventoryItem.PERM_COPY,
            )
            sim.injectUpdateCreateInventoryItem(
                itemId = trashedId,
                parentFolderId = trashFolder,
                name = "Old Box",
                assetType = 6,
                ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
            )

            val _ = session.inventory.awaitState(timeoutMs = 5_000L, what = "all 4 inventory items") { inv ->
                inv.findItem(copyableId) != null &&
                    inv.findItem(noCopyId) != null &&
                    inv.findItem(noTransferId) != null &&
                    inv.findItem(trashedId) != null
            }

            // 1. Copyable + transferable item sends INVENTORY_OFFERED with fresh random transaction UUID and stays in inventory
            val copyableItem = session.inventory.value.findItem(copyableId)!!
            session.giveInventoryItem(copyableItem, recipient)

            val firstIm = sim.imsSignal.awaitValue(timeoutMs = 5_000L, what = "copyable inventory offer IM") {
                sim.imsReceived.firstOrNull {
                    it.dialog == ImDialog.INVENTORY_OFFERED &&
                        runCatching { Messages.parseInventoryOfferBucket(it.binaryBucket).objectId }.getOrNull() == copyableId
                }
            }
            assertEquals(ImDialog.INVENTORY_OFFERED, firstIm.dialog)
            assertNotEquals("Offer transaction UUID must not reuse itemId", copyableId, firstIm.sessionId)
            assertNotEquals("Offer transaction UUID must not be null UUID", Messages.NULL_UUID, firstIm.sessionId)
            assertEquals("Welcome Hub", firstIm.message)
            assertEquals("Tester Resident", firstIm.fromName)
            assertArrayEquals(
                Messages.encodeInventoryOfferBucket(3, copyableId),
                firstIm.binaryBucket,
            )
            assertNotNull("Copyable item must remain in local inventory", session.inventory.value.findItem(copyableId))

            // 2. No-copy + transferable item sends INVENTORY_OFFERED with fresh transaction UUID and is removed from local inventory
            val noCopyItem = session.inventory.value.findItem(noCopyId)!!
            session.giveInventoryItem(noCopyItem, recipient)

            val secondIm = sim.imsSignal.awaitValue(timeoutMs = 5_000L, what = "no-copy inventory offer IM") {
                sim.imsReceived.firstOrNull {
                    it.dialog == ImDialog.INVENTORY_OFFERED &&
                        runCatching { Messages.parseInventoryOfferBucket(it.binaryBucket).objectId }.getOrNull() == noCopyId
                }
            }
            assertEquals(ImDialog.INVENTORY_OFFERED, secondIm.dialog)
            assertNotEquals("Offer transaction UUID must not reuse itemId", noCopyId, secondIm.sessionId)
            assertNotEquals("Each offer must use a fresh transaction UUID", firstIm.sessionId, secondIm.sessionId)
            assertEquals("Rare Gacha Box", secondIm.message)
            assertArrayEquals(
                Messages.encodeInventoryOfferBucket(6, noCopyId),
                secondIm.binaryBucket,
            )
            assertNull("No-copy item must be removed from local inventory after sending", session.inventory.value.findItem(noCopyId))

            // 3. No-transfer, link, trashed, and self/null recipients are rejected without sending packets
            val imCountBefore = sim.imsReceived.size
            val noTransferItem = session.inventory.value.findItem(noTransferId)!!
            assertThrows(IllegalArgumentException::class.java) {
                session.giveInventoryItem(noTransferItem, recipient)
            }
            val linkItem = copyableItem.copy(id = UUID.randomUUID(), assetType = 24)
            assertThrows(IllegalArgumentException::class.java) {
                session.giveInventoryItem(linkItem, recipient)
            }
            val trashedItem = session.inventory.value.findItem(trashedId)!!
            assertThrows(IllegalArgumentException::class.java) {
                session.giveInventoryItem(trashedItem, recipient)
            }
            assertThrows(IllegalArgumentException::class.java) {
                session.giveInventoryItem(copyableItem, sim.agent)
            }
            assertThrows(IllegalArgumentException::class.java) {
                session.giveInventoryItem(copyableItem, Messages.NULL_UUID)
            }
            assertEquals(imCountBefore, sim.imsReceived.size)

            session.logout()
            assertNull(session.loginTimestampSec)
            sc.cancel()
        }
    }

    @Test
    fun searchItemsMatchesResolvedAtLinkTargetNameAndDescriptionSafely() {
        val outfitFolder = UUID.fromString("a0a0a0a0-0000-4000-8000-000000000047")
        val targetItem = InventoryItem(
            id = UUID.fromString("b1000000-0000-4000-8000-000000000001"),
            parentId = clothingFolder,
            name = "Starlight Trenchcoat",
            assetType = 5,
            invType = 18,
            description = "Iridescent runway outerwear",
            assetId = UUID.randomUUID(),
        )
        val linkWithDifferentName = InventoryItem(
            id = UUID.fromString("b1000000-0000-4000-8000-000000000002"),
            parentId = outfitFolder,
            name = "Outfit Slot 1",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = targetItem.id,
        )
        val danglingLink = InventoryItem(
            id = UUID.fromString("b1000000-0000-4000-8000-000000000003"),
            parentId = outfitFolder,
            name = "Broken Shortcut",
            assetType = 24,
            invType = 3,
            description = "Missing target",
            assetId = UUID.fromString("b1000000-0000-4000-8000-000000009999"),
        )
        val cycleAId = UUID.fromString("b1000000-0000-4000-8000-000000000004")
        val cycleBId = UUID.fromString("b1000000-0000-4000-8000-000000000005")
        val cycleA = InventoryItem(
            id = cycleAId,
            parentId = outfitFolder,
            name = "Cycle Alpha",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = cycleBId,
        )
        val cycleB = InventoryItem(
            id = cycleBId,
            parentId = outfitFolder,
            name = "Cycle Beta",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = cycleAId,
        )

        val state = InventoryState(
            rootId = invRoot,
            folders = listOf(
                InventoryFolder(invRoot, null, "My Inventory", 8, 1),
                InventoryFolder(clothingFolder, invRoot, "Clothing", 5, 1),
                InventoryFolder(outfitFolder, invRoot, "Evening Outfit", 47, 1),
                InventoryFolder(trashFolder, invRoot, "Trash", 14, 1),
            ).associateBy { it.id },
            items = mapOf(
                clothingFolder to listOf(targetItem),
                outfitFolder to listOf(linkWithDifferentName, danglingLink, cycleA, cycleB),
            ),
            loaded = setOf(invRoot, clothingFolder, outfitFolder),
        )

        val byTargetName = state.searchItems(query = "Starlight", assetTypes = setOf(5))
        assertTrue("AT_LINK must match resolved target name", linkWithDifferentName.id in byTargetName.map { it.id })
        assertTrue("Target item itself must also match", targetItem.id in byTargetName.map { it.id })

        val byTargetDesc = state.searchItems(query = "iridescent")
        assertTrue("AT_LINK must match resolved target description", linkWithDifferentName.id in byTargetDesc.map { it.id })

        val byRawLinkName = state.searchItems(query = "Outfit Slot 1")
        assertEquals(listOf(linkWithDifferentName.id), byRawLinkName.map { it.id })

        // Missing target and cyclic links must not throw or hang.
        assertEquals(listOf(danglingLink.id), state.searchItems(query = "Broken Shortcut").map { it.id })
        assertEquals(listOf(cycleAId), state.searchItems(query = "Cycle Alpha").map { it.id })
        assertEquals(listOf(cycleBId), state.searchItems(query = "Cycle Beta").map { it.id })
    }

    @Test
    fun searchAndRecentMatchItemAssetCreatorUuidsCachedCreatorNamesLinksAndSkipZeroUuids() {
        val outfitFolder = UUID.fromString("a0a0a0a0-0000-4000-8000-00000000002e")
        val aliceCreatorId = UUID.fromString("12345678-9abc-4def-8123-456789abcdef")
        val uncachedCreatorId = UUID.fromString("fedcba98-7654-4321-8fed-cba987654321")
        val targetItemId = UUID.fromString("11111111-2222-4333-8444-555555555551")
        val targetAssetId = UUID.fromString("22222222-3333-4444-8555-666666666662")
        val linkItemId = UUID.fromString("33333333-4444-4555-8666-777777777773")
        val danglingTargetId = UUID.fromString("44444444-5555-4666-8777-888888888884")
        val danglingLinkId = UUID.fromString("55555555-6666-4777-8888-999999999995")
        val zeroUuidItemId = UUID.fromString("66666666-7777-4888-8999-aaaaaaaaaaa6")

        val jacket = InventoryItem(
            id = targetItemId,
            parentId = clothingFolder,
            name = "Velvet Coat",
            assetType = 5,
            invType = 18,
            description = "Tailored jacket",
            assetId = targetAssetId,
            creatorId = aliceCreatorId,
            creationDate = 1_765_000_800,
        )
        val jacketLink = InventoryItem(
            id = linkItemId,
            parentId = outfitFolder,
            name = "Outfit Coat Slot",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = targetItemId,
            creatorId = UUID(0L, 0L),
            creationDate = 1_765_000_850,
        )
        val danglingLink = InventoryItem(
            id = danglingLinkId,
            parentId = outfitFolder,
            name = "Missing Slot",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = danglingTargetId,
            creatorId = UUID(0L, 0L),
            creationDate = 1_765_000_860,
        )
        val zeroUuidItem = InventoryItem(
            id = zeroUuidItemId,
            parentId = objectsFolder,
            name = "Plain Cube",
            assetType = 6,
            invType = 6,
            description = "Basic prim",
            assetId = UUID(0L, 0L),
            creatorId = UUID(0L, 0L),
            creationDate = 1_765_000_700,
        )
        val uncachedCreatorItem = InventoryItem(
            id = UUID.fromString("77777777-8888-4999-8aaa-bbbbbbbbbbb7"),
            parentId = landmarksFolder,
            name = "Hidden Cove",
            assetType = 3,
            invType = 3,
            description = "Quiet beach",
            assetId = UUID.fromString("88888888-9999-4aaa-8bbb-ccccccccccc8"),
            creatorId = uncachedCreatorId,
            creationDate = 1_765_000_900,
        )

        val state = InventoryState(
            rootId = invRoot,
            folders = listOf(
                InventoryFolder(invRoot, null, "My Inventory", 8, 1),
                InventoryFolder(clothingFolder, invRoot, "Clothing", 5, 1),
                InventoryFolder(landmarksFolder, invRoot, "Landmarks", 3, 1),
                InventoryFolder(objectsFolder, invRoot, "Objects", 6, 1),
                InventoryFolder(outfitFolder, invRoot, "Evening Outfit", 47, 1),
                InventoryFolder(trashFolder, invRoot, "Trash", 14, 1),
            ).associateBy { it.id },
            items = mapOf(
                clothingFolder to listOf(jacket),
                outfitFolder to listOf(jacketLink, danglingLink),
                objectsFolder to listOf(zeroUuidItem),
                landmarksFolder to listOf(uncachedCreatorItem),
            ),
            loaded = setOf(invRoot, clothingFolder, landmarksFolder, objectsFolder, outfitFolder),
        )
        val knownNames = mapOf(aliceCreatorId to "Alice Builder")

        // Full and partial item UUID match both target item and AT_LINK pointing to it
        assertEquals(
            setOf(targetItemId, linkItemId),
            state.searchItems(query = targetItemId.toString().uppercase()).map { it.id }.toSet(),
        )
        assertEquals(
            setOf(targetItemId, linkItemId),
            state.searchItems(query = "555555555551").map { it.id }.toSet(),
        )

        // Full and partial asset UUID match both target item and AT_LINK resolving to it
        assertEquals(
            setOf(targetItemId, linkItemId),
            state.searchItems(query = targetAssetId.toString()).map { it.id }.toSet(),
        )
        assertEquals(
            setOf(targetItemId, linkItemId),
            state.searchItems(query = "666666666662").map { it.id }.toSet(),
        )

        // Raw AT_LINK item UUID and dangling AT_LINK target UUID match
        assertEquals(listOf(linkItemId), state.searchItems(query = linkItemId.toString()).map { it.id })
        assertEquals(listOf(danglingLinkId), state.searchItems(query = danglingTargetId.toString()).map { it.id })

        // Creator UUID matches both cached and uncached creators (and AT_LINK to creator's item)
        assertEquals(
            setOf(targetItemId, linkItemId),
            state.searchItems(query = aliceCreatorId.toString()).map { it.id }.toSet(),
        )
        assertEquals(
            listOf(uncachedCreatorItem.id),
            state.searchItems(query = "fedcba98-7654", knownNames = knownNames).map { it.id },
        )

        // Cached creator name matches item and AT_LINK to it via searchItems and recentItems
        assertEquals(
            setOf(targetItemId, linkItemId),
            state.searchItems(query = "alice builder", knownNames = knownNames).map { it.id }.toSet(),
        )
        assertTrue(state.searchItems(query = "alice builder").isEmpty())
        assertEquals(
            setOf(targetItemId, linkItemId),
            state.recentItems(minCreationDateSec = 1_765_000_000, query = "Builder", knownNames = knownNames).map { it.id }.toSet(),
        )
        assertEquals(
            listOf(uncachedCreatorItem.id),
            state.recentItems(minCreationDateSec = 1_765_000_000, query = uncachedCreatorId.toString()).map { it.id },
        )

        // Zero UUIDs on creatorId and assetId are excluded so "0000" does not match
        assertFalse(state.matchesSearchQuery(zeroUuidItem, "0000", knownNames))
        assertTrue(state.searchItems(query = "0000", knownNames = knownNames).isEmpty())
        assertTrue(state.recentItems(minCreationDateSec = 1_765_000_000, query = "0000", knownNames = knownNames).isEmpty())
    }

    @Test
    fun preparedInventoryQueryMatchesUuidBitsIdenticallyToToStringContains() {
        val sampleUuids = listOf(
            UUID.fromString("01234567-89ab-cdef-fedc-ba9876543210"),
            UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff"),
            UUID.fromString("12345678-1234-5678-9abc-def012345678"),
            UUID.fromString("a0b1c2d3-e4f5-6789-0123-456789abcdef"),
            UUID(Long.MIN_VALUE, Long.MAX_VALUE),
            UUID(Long.MAX_VALUE, Long.MIN_VALUE),
        )

        // Queries that must be rejected by canMatchUuid (non-hex, >36 chars, invalid hyphen spacing)
        val nonUuidQueries = listOf(
            "",
            "   ",
            "jacket",
            "01234567-89ab-cdef-fedc-ba98765432100", // 37 chars
            "0123456789abc", // 13 hex chars without hyphen (max contiguous is 12)
            "--",
            "a-b-c", // hyphen spacing 2 != 5
            "12-34-56", // hyphen spacing 3 != 5
            "1234-567-89ab", // hyphen spacing 4 != 5
            "1234-56789-a", // hyphen spacing 6 != 5
            "123456789-a", // 9 hex chars before first hyphen (max is 8)
            "a-1234567890123", // 13 hex chars after last hyphen (max is 12)
            "01234567-89ab-cdef-fedc-ba987654321g",
            "01234567_89ab",
            "\u0660\u0661\u0662\u0663", // non-ASCII digits
        )
        for (q in nonUuidQueries) {
            val prepared = PreparedInventoryQuery.from(q)
            assertFalse("Expected canMatchUuid == false for '$q'", prepared.canMatchUuid)
            for (uuid in sampleUuids) {
                assertFalse("Expected matchesUuid == false for '$q' against $uuid", prepared.matchesUuid(uuid))
                if (prepared.isNotEmpty) {
                    assertFalse(
                        "Expected canonical UUID string not to contain '$q'",
                        uuid.toString().contains(prepared.trimmed, ignoreCase = true),
                    )
                }
            }
        }

        // Queries that can match a UUID (full, uppercase, boundary hyphens, multi-hyphen, single hyphen)
        val candidateQueries = mutableListOf(
            "01234567-89ab-cdef-fedc-ba9876543210",
            "  01234567-89AB-CDEF-FEDC-BA9876543210  ",
            "01234567-",
            "-89ab-",
            "-cdef-fedc-",
            "-ba9876543210",
            "7-8",
            "b-c",
            "f-f",
            "c-b",
            "-",
            "ba9876543210",
            "ABCDEF",
            "0123",
            "1234-5678",
            "1234-5678-9abc",
            "ffff-ffff-ffff-ffff",
            "0000",
            "dead-beef",
        )
        // Also exhaustively check all boundary substrings around every hyphen and start/end of sample UUID #0
        val refStr = sampleUuids[0].toString()
        for (start in listOf(0, 7, 8, 9, 12, 13, 14, 17, 18, 19, 22, 23, 24, 34, 35)) {
            for (len in listOf(1, 2, 4, 5, 6, 9, 10, 14)) {
                if (start + len <= refStr.length) {
                    candidateQueries.add(refStr.substring(start, start + len))
                    candidateQueries.add(refStr.substring(start, start + len).uppercase())
                }
            }
        }

        for (q in candidateQueries) {
            val prepared = PreparedInventoryQuery.from(q)
            assertTrue("Expected canMatchUuid == true for '$q'", prepared.canMatchUuid)
            for (uuid in sampleUuids) {
                val expected = uuid.toString().contains(prepared.trimmed, ignoreCase = true)
                val actual = prepared.matchesUuid(uuid)
                assertEquals(
                    "Mismatch for query='$q' against uuid=$uuid",
                    expected,
                    actual,
                )
            }
        }
    }

    @Test
    fun matchesSearchQueryPreservesZeroUuidExclusionAndAtLinkSemanticsWithPreparedQuery() {
        val invRoot = UUID.fromString("10000000-0000-0000-0000-000000000001")
        val folder = UUID.fromString("10000000-0000-0000-0000-000000000002")
        val targetId = UUID.fromString("a1b2c3d4-e5f6-7890-abcd-ef0123456789")
        val targetAssetId = UUID.fromString("11223344-5566-7788-99aa-bbccddeeff00")
        val creatorId = UUID.fromString("99887766-5544-3322-1100-aabbccddeeff")
        val linkId = UUID.fromString("22222222-3333-4444-5555-666666666666")
        val danglingLinkId = UUID.fromString("33333333-4444-5555-6666-777777777777")
        val danglingTargetId = UUID.fromString("44444444-5555-6666-7777-888888888888")
        val zeroUuid = UUID(0L, 0L)

        val target = InventoryItem(
            id = targetId,
            parentId = folder,
            name = "Silk Coat",
            assetType = 5,
            invType = 18,
            description = "Tailored",
            assetId = targetAssetId,
            creatorId = creatorId,
            creationDate = 1_765_000_200,
        )
        val link = InventoryItem(
            id = linkId,
            parentId = folder,
            name = "Coat Link",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = targetId,
            creationDate = 1_765_000_210,
        )
        val danglingLink = InventoryItem(
            id = danglingLinkId,
            parentId = folder,
            name = "Broken Link",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = danglingTargetId,
            creationDate = 1_765_000_220,
        )
        val zeroItem = InventoryItem(
            id = zeroUuid,
            parentId = folder,
            name = "Blank",
            assetType = 6,
            invType = 6,
            description = "",
            assetId = zeroUuid,
            creatorId = zeroUuid,
            creationDate = 1_765_000_230,
        )
        val state = InventoryState(
            rootId = invRoot,
            folders = mapOf(
                invRoot to InventoryFolder(invRoot, null, "My Inventory", 8, 1),
                folder to InventoryFolder(folder, invRoot, "Items", 5, 1),
            ),
            items = mapOf(folder to listOf(target, link, danglingLink, zeroItem)),
            loaded = setOf(invRoot, folder),
        )
        val knownNames = mapOf(creatorId to "Zara Tailor")

        assertTrue(state.matchesSearchQuery(link, PreparedInventoryQuery.from("e5f6-7890"), knownNames))
        assertTrue(state.matchesSearchQuery(link, PreparedInventoryQuery.from("5566-7788"), knownNames))
        assertTrue(state.matchesSearchQuery(link, PreparedInventoryQuery.from("5544-3322"), knownNames))
        assertTrue(state.matchesSearchQuery(link, PreparedInventoryQuery.from("zara"), knownNames))
        assertTrue(state.matchesSearchQuery(danglingLink, PreparedInventoryQuery.from("5555-6666"), knownNames))
        assertFalse(state.matchesSearchQuery(zeroItem, PreparedInventoryQuery.from("0000"), knownNames))
        assertFalse(state.matchesSearchQuery(zeroItem, PreparedInventoryQuery.from("-"), knownNames))
    }

    @Test
    fun shareAndGiveMethodsEnforceRlvaShareRestrictionAndPerResidentExceptions() = runBlocking {
        val sim = GiveTestSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val userFolder = UUID.fromString("a0a0a0a0-0000-4000-8000-000000000099")
        val giftItemId = UUID.fromString("b0000000-0000-4000-8000-000000000099")
        val blockedRecipient = UUID.fromString("22222222-3333-4444-5555-666666666666")
        val exemptRecipient = UUID.fromString("33333333-4444-5555-6666-777777777777")
        val session = ViewerSession(noHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 42,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "",
                firstName = "Giver",
                lastName = "Tester",
                regionX = 1000 * 256,
                regionY = 1001 * 256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = invRoot.toString(),
                inventorySkeleton = listOf(
                    InventoryFolder(invRoot, null, "My Inventory", 8, 1),
                    InventoryFolder(userFolder, invRoot, "Gift Box", -1, 1),
                    InventoryFolder(trashFolder, invRoot, "Trash", 14, 1),
                ),
                mfaHash = null,
                raw = emptyMap(),
            )
            session.connect(login)
            sim.injectUpdateCreateInventoryItem(
                itemId = giftItemId,
                parentFolderId = userFolder,
                name = "Transferable Scarf",
                assetType = 5,
                ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
            )
            val _ = session.inventory.awaitState(what = "pushed gift item") { it.findItem(giftItemId) != null }
            val giftItem = session.inventory.value.findItem(giftItemId)!!

            session.setRlvaEnabled(true)
            val controller = UUID.randomUUID()
            val _ = session.rlva.processCommand(controller, "Collar", "@share=n,share:$exemptRecipient=add")

            val noticesDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                session.notices.filterIsInstance<ViewerNotice.Error>().take(5).toList()
            }
            try {
                // Blocked recipient fails across all share/give entry points with RlvaShareRestricted and no IM sent
                assertThrows(IllegalStateException::class.java) {
                    val _ = session.shareInventoryItem(giftItemId, blockedRecipient, "Blocked User")
                }
                assertThrows(IllegalStateException::class.java) {
                    session.giveInventoryItem(giftItem, blockedRecipient)
                }
                assertThrows(IllegalStateException::class.java) {
                    val _ = session.shareInventoryFolder(userFolder, blockedRecipient, "Blocked User")
                }
                var asyncFolderThrew = false
                try {
                    val _ = session.shareInventoryFolderAsync(userFolder, blockedRecipient, "Blocked User")
                } catch (_: IllegalStateException) {
                    asyncFolderThrew = true
                }
                assertTrue("Expected shareInventoryFolderAsync to fail under @share=n", asyncFolderThrew)

                var bulkThrew = false
                try {
                    val _ = session.shareInventoryTargetsBulkAsync(
                        folderIds = listOf(userFolder),
                        itemIds = listOf(giftItemId),
                        recipientId = blockedRecipient,
                        recipientName = "Blocked User",
                    )
                } catch (_: IllegalStateException) {
                    bulkThrew = true
                }
                assertTrue("Expected shareInventoryTargetsBulkAsync to fail under @share=n", bulkThrew)

                assertTrue("No inventory offer IMs should be sent to blocked recipient", sim.imsReceived.isEmpty())
                val emittedNotices = withTimeout(2_000L) { noticesDeferred.await() }
                assertEquals(5, emittedNotices.count { it.typedReason == SessionNoticeReason.RlvaShareRestricted })

                // Exempt recipient with @share:<uuid>=add succeeds
                val offerId = session.shareInventoryItem(giftItemId, exemptRecipient, "Exempt User")
                assertNotEquals(Messages.NULL_UUID, offerId)
                val offerIm = sim.imsSignal.awaitValue(timeoutMs = 5_000L, what = "exempt inventory offer IM") {
                    sim.imsReceived.firstOrNull {
                        it.dialog == ImDialog.INVENTORY_OFFERED && it.sessionId == offerId
                    }
                }
                assertEquals("Transferable Scarf", offerIm.message)
            } finally {
                noticesDeferred.cancel()
            }
        } finally {
            val _ = runCatching { session.logout() }
            scope.cancel()
            sim.close()
        }
    }
}
