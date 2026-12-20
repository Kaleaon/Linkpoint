package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class RezAndDeRezTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000077")

    private fun buildLogin(sim: FakeSim, seedUrl: String) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 88,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedUrl,
        firstName = "Rezzer",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
            InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            InventoryFolder(trashId, rootId, "Trash", 14, 1),
            InventoryFolder(outfitFolderId, rootId, "My Outfit", -1, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun parseRezObjectTxId(body: ByteArray): UUID {
        val r = WireReader(body)
        r.uuid()
        r.uuid()
        r.uuid() // AgentID, SessionID, GroupID
        r.uuid() // FromTaskID
        r.u8() // BypassRaycast
        r.vec3()
        r.vec3() // RayStart, RayEnd
        r.uuid() // RayTargetID
        r.u8()
        r.u8()
        r.u8() // RayEndIsIntersection, RezSelected, RemoveItem
        r.u32()
        r.u32()
        r.u32()
        r.u32() // ItemFlags, GroupMask, EveryoneMask, NextOwnerMask
        r.uuid()
        r.uuid()
        r.uuid()
        r.uuid()
        r.uuid() // ItemID, FolderID, CreatorID, OwnerID, GroupID
        r.u32()
        r.u32()
        r.u32()
        r.u32()
        r.u32() // Masks
        r.bool() // GroupOwned
        return r.uuid() // TransactionID
    }

    @Test
    fun rezObjectEncodesGroupIdRaycastFlagsAndUniqueTransactionId() {
        val agentId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val sessionId = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa")
        val itemId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111")
        val assetId = UUID.fromString("dddddddd-4444-4444-8444-444444444444")
        val agentGroupId = UUID.fromString("cccccccc-3333-4333-8333-333333333333")
        val itemGroupId = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222")
        val rayTargetId = UUID.fromString("eeeeeeee-5555-4555-8555-555555555555")
        val explicitTxId = UUID.fromString("ffffffff-6666-4666-8666-666666666666")

        val custom = Messages.rezObject(
            agentId = agentId,
            sessionId = sessionId,
            itemId = itemId,
            folderId = objectsId,
            assetId = assetId,
            rayStart = Vec3(100f, 100f, 25.5f),
            rayEnd = Vec3(102f, 100f, 25f),
            name = "Group Build",
            agentGroupId = agentGroupId,
            itemGroupId = itemGroupId,
            bypassRaycast = false,
            rezSelected = true,
            removeItem = true,
            rayTargetId = rayTargetId,
            rayEndIsIntersection = true,
            transactionId = explicitTxId,
        )

        val r = WireReader(custom.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(agentGroupId, r.uuid()) // AgentData.GroupID
        assertEquals(Messages.NULL_UUID, r.uuid()) // FromTaskID
        assertEquals(0, r.u8()) // BypassRaycast = false
        r.vec3()
        r.vec3()
        assertEquals(rayTargetId, r.uuid()) // RayTargetID
        assertEquals(1, r.u8()) // RayEndIsIntersection = true
        assertEquals(1, r.u8()) // RezSelected = true
        assertEquals(1, r.u8()) // RemoveItem = true
        r.u32()
        r.u32()
        r.u32()
        r.u32()
        assertEquals(itemId, r.uuid())
        assertEquals(objectsId, r.uuid())
        r.uuid()
        r.uuid() // CreatorID, OwnerID
        assertEquals(itemGroupId, r.uuid()) // InventoryData.GroupID
        r.u32()
        r.u32()
        r.u32()
        r.u32()
        r.u32()
        r.bool() // GroupOwned
        assertEquals(explicitTxId, r.uuid()) // TransactionID
        assertEquals(6, r.u8()) // Type
        assertEquals(6, r.u8()) // InvType
        r.u32() // Flags
        r.u8() // SaleType
        r.s32() // SalePrice
        assertEquals("Group Build", r.str1())
        assertEquals("", r.str1()) // Description
        r.s32() // CreationDate
        val expectedFallbackCrc = InventoryItem.computeCrc32(
            itemId = itemId,
            parentId = objectsId,
            creatorId = agentId,
            ownerId = agentId,
            lastOwnerId = Messages.NULL_UUID,
            groupId = itemGroupId,
            baseMask = 0x7FFFFFFFL,
            ownerMask = 0x7FFFFFFFL,
            everyoneMask = 0L,
            groupMask = 0L,
            nextOwnerMask = 0x7FFFFFFFL,
            assetId = assetId,
            assetType = 6,
            invType = 6,
            flags = 0,
            salePrice = 0,
            saleType = 0,
            creationDate = 0,
        )
        assertEquals(expectedFallbackCrc, r.u32())
        assertEquals(0, r.remaining)

        // Default invocations generate unique TransactionIDs that differ from assetId
        val first = Messages.rezObject(
            agentId = agentId,
            sessionId = sessionId,
            itemId = itemId,
            folderId = objectsId,
            assetId = assetId,
            rayStart = Vec3(128f, 128f, 25.5f),
            rayEnd = Vec3(130f, 128f, 25f),
            name = "Default Box",
        )
        val second = Messages.rezObject(
            agentId = agentId,
            sessionId = sessionId,
            itemId = itemId,
            folderId = objectsId,
            assetId = assetId,
            rayStart = Vec3(128f, 128f, 25.5f),
            rayEnd = Vec3(130f, 128f, 25f),
            name = "Default Box",
        )
        val tx1 = parseRezObjectTxId(first.body)
        val tx2 = parseRezObjectTxId(second.body)
        assertNotEquals(Messages.NULL_UUID, tx1)
        assertNotEquals(assetId, tx1)
        assertNotEquals(tx1, tx2)
    }

    @Test
    fun deRezObjectConstantsMatchProtocolValues() {
        assertEquals(1, Messages.DEST_TAKE_COPY)
        assertEquals(4, Messages.DEST_TAKE_TO_INVENTORY)
        assertEquals(6, Messages.DEST_TRASH)
        assertEquals(9, Messages.DEST_RETURN_TO_OWNER)

        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val folderId = UUID.randomUUID()
        val pkt = Messages.deRezObject(
            agentId = agentId,
            sessionId = sessionId,
            localIds = listOf(42L),
            destFolderId = folderId,
            groupId = groupId,
        )
        assertEquals(Msg.DeRezObject, pkt.id)
        val r = WireReader(pkt.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(groupId, r.uuid())
        assertEquals(Messages.DEST_TAKE_TO_INVENTORY, r.u8())
        assertEquals(folderId, r.uuid())
        assertNotEquals(Messages.NULL_UUID, r.uuid()) // TransactionID
        assertEquals(1, r.u8()) // PacketCount
        assertEquals(0, r.u8()) // PacketNumber
        assertEquals(1, r.u8()) // ObjectData count
        assertEquals(42L, r.u32())
        assertEquals(0, r.remaining)
    }

    @Test
    fun rezInventoryItemUnwrapsAtLinkAndForwardsActiveGroupId() = runBlocking {
        val sim = FakeSim()
        val activeGroupId = UUID.fromString("99999999-1111-4111-8111-111111111111")
        val targetItemId = UUID.fromString("33333333-4444-4555-8666-777777777777")
        val targetAssetId = UUID.fromString("44444444-5555-4666-8777-888888888888")
        val linkItemId = UUID.fromString("55555555-6666-4777-8888-999999999999")

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/fetch")).toByteArray(),
                )

                "http://sim.test/fetch" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to objectsId,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to targetItemId,
                                            "parent_id" to objectsId,
                                            "name" to "Group Parcel Box",
                                            "desc" to "Boxed gift",
                                            "type" to 6,
                                            "inv_type" to 6,
                                            "asset_id" to targetAssetId,
                                            "flags" to 0,
                                            "created_at" to 1712345678,
                                            "permissions" to mapOf(
                                                "creator_id" to sim.agent,
                                                "owner_id" to sim.agent,
                                                "group_id" to Messages.NULL_UUID,
                                                "is_owner_group" to false,
                                                "base_mask" to 0x0008C000,
                                                "owner_mask" to 0x0008C000,
                                                "group_mask" to 0,
                                                "everyone_mask" to 0,
                                                "next_owner_mask" to 0x00008000,
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
            session.fetchInventoryFolder(objectsId)
            session.activateGroup(activeGroupId)

            val linkItem = InventoryItem(
                id = linkItemId,
                parentId = outfitFolderId,
                name = "Link to Group Parcel Box",
                assetType = 24, // AT_LINK
                invType = 6,
                description = "",
                assetId = targetItemId,
            )

            // Rez via AT_LINK (covers both direct inventory rez and unpackBoxItem delegation)
            session.rezInventoryItem(linkItem)

            val rezPacketBody = sim.awaitPacket(Msg.RezObject)
            val r = WireReader(rezPacketBody)
            assertEquals(sim.agent, r.uuid())
            r.uuid() // SessionID
            assertEquals(activeGroupId, r.uuid()) // AgentData.GroupID
            assertEquals(Messages.NULL_UUID, r.uuid()) // FromTaskID
            assertEquals(1, r.u8()) // BypassRaycast
            r.vec3()
            r.vec3() // RayStart, RayEnd
            assertEquals(Messages.NULL_UUID, r.uuid()) // RayTargetID
            assertEquals(0, r.u8()) // RayEndIsIntersection
            assertEquals(0, r.u8()) // RezSelected
            assertEquals(0, r.u8()) // RemoveItem
            r.u32()
            r.u32()
            r.u32()
            r.u32() // ItemFlags + RezData masks
            // InventoryData must carry the unwrapped target item metadata, not the AT_LINK wrapper
            assertEquals(targetItemId, r.uuid())
            assertEquals(objectsId, r.uuid())
            r.uuid()
            r.uuid() // CreatorID, OwnerID
            assertEquals(Messages.NULL_UUID, r.uuid()) // InventoryData.GroupID
            r.u32()
            r.u32()
            r.u32()
            r.u32()
            r.u32() // Masks
            r.bool() // GroupOwned
            val txId = r.uuid()
            assertNotEquals(Messages.NULL_UUID, txId)
            assertNotEquals(targetAssetId, txId)
            assertEquals(6, r.u8()) // Type = ASSET_OBJECT
            assertEquals(6, r.u8()) // InvType
            r.u32()
            r.u8()
            r.s32() // Flags, SaleType, SalePrice
            assertEquals("Group Parcel Box", r.str1())
            assertEquals("Boxed gift", r.str1())
            assertEquals(1712345678, r.s32())
            val expectedCrc = InventoryItem.computeCrc32(
                itemId = targetItemId,
                parentId = objectsId,
                creatorId = sim.agent,
                ownerId = sim.agent,
                lastOwnerId = Messages.NULL_UUID,
                groupId = Messages.NULL_UUID,
                baseMask = 0x0008C000L,
                ownerMask = 0x0008C000L,
                everyoneMask = 0L,
                groupMask = 0L,
                nextOwnerMask = 0x00008000L,
                assetId = targetAssetId,
                assetType = 6,
                invType = 6,
                flags = 0,
                salePrice = 0,
                saleType = 0,
                creationDate = 1712345678,
            )
            assertEquals(expectedCrc, r.u32())
            assertEquals(0, r.remaining)
        } finally {
            try {
                session.logout()
            } catch (_: Throwable) {
            }
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun derezWrappersEmitExpectedDestinationsFoldersAndActiveGroupId() = runBlocking {
        val sim = FakeSim()
        val activeGroupId = UUID.fromString("88888888-2222-4222-8222-222222222222")
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, ""))
            session.activateGroup(activeGroupId)

            session.takeObject(101L)
            session.takeCopyObject(102L)
            session.returnObject(103L)
            session.trashObject(104L)

            val packets = sim.awaitState(what = "4 DeRezObject packets") { f ->
                val found = f.receivedPackets.filter { it.first == Msg.DeRezObject }
                if (found.size >= 4) found else null
            }

            data class DecodedDeRez(
                val groupId: UUID,
                val destination: Int,
                val destFolderId: UUID,
                val localId: Long,
            )

            val decoded = packets.take(4).map { (_, body) ->
                val r = WireReader(body)
                assertEquals(sim.agent, r.uuid())
                r.uuid() // SessionID
                val groupId = r.uuid()
                val destination = r.u8()
                val destFolderId = r.uuid()
                assertNotEquals(Messages.NULL_UUID, r.uuid()) // TransactionID
                assertEquals(1, r.u8()) // PacketCount
                assertEquals(0, r.u8()) // PacketNumber
                assertEquals(1, r.u8()) // ObjectData count
                val localId = r.u32()
                DecodedDeRez(groupId, destination, destFolderId, localId)
            }

            assertEquals(
                listOf(
                    DecodedDeRez(activeGroupId, Messages.DEST_TAKE_TO_INVENTORY, objectsId, 101L),
                    DecodedDeRez(activeGroupId, Messages.DEST_TAKE_COPY, objectsId, 102L),
                    DecodedDeRez(activeGroupId, Messages.DEST_RETURN_TO_OWNER, Messages.NULL_UUID, 103L),
                    DecodedDeRez(activeGroupId, Messages.DEST_TRASH, trashId, 104L),
                ),
                decoded,
            )
        } finally {
            try {
                session.logout()
            } catch (_: Throwable) {
            }
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun derezAndDeleteResolveChildPrimsToLinksetRootAndRejectAvatarsAndAttachments() = runBlocking {
        val sim = FakeSim()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        val notices = CopyOnWriteArrayList<ViewerNotice>()
        val noticeJob = scope.launch(Dispatchers.Unconfined) {
            session.notices.collect { notices += it }
        }
        try {
            session.connect(buildLogin(sim, ""))

            val avatarLocalId = 10L
            val attachRootLocalId = 20L
            val attachChildLocalId = 21L
            val worldRootLocalId = 500L
            val worldChildLocalId = 501L
            val worldGrandchildLocalId = 502L

            session.scene.putForTest(SimObject(localId = avatarLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
            session.scene.putForTest(
                SimObject(
                    localId = attachRootLocalId,
                    fullId = UUID.randomUUID(),
                    parentId = avatarLocalId,
                    attachmentPoint = 1,
                ),
            )
            session.scene.putForTest(
                SimObject(
                    localId = attachChildLocalId,
                    fullId = UUID.randomUUID(),
                    parentId = attachRootLocalId,
                ),
            )
            session.scene.putForTest(SimObject(localId = worldRootLocalId, fullId = UUID.randomUUID(), parentId = 0L))
            session.scene.putForTest(SimObject(localId = worldChildLocalId, fullId = UUID.randomUUID(), parentId = worldRootLocalId))
            session.scene.putForTest(SimObject(localId = worldGrandchildLocalId, fullId = UUID.randomUUID(), parentId = worldChildLocalId))

            // Avatars and worn attachments (both root and child prims) must be rejected with an error notice and zero packets.
            for (rejectedId in listOf(avatarLocalId, attachRootLocalId, attachChildLocalId)) {
                val beforeCount = notices.size
                session.takeObject(rejectedId)
                session.takeCopyObject(rejectedId)
                session.returnObject(rejectedId)
                session.trashObject(rejectedId)
                session.deleteObject(rejectedId)
                val addedErrors = notices.drop(beforeCount).filterIsInstance<ViewerNotice.Error>()
                assertEquals(
                    "All 5 derez/delete calls on localId=$rejectedId must emit ViewerNotice.Error",
                    5,
                    addedErrors.size,
                )
            }
            assertTrue(
                "No DeRezObject packets may be sent for avatar or worn attachments",
                sim.receivedPackets.none { it.first == Msg.DeRezObject },
            )
            assertTrue(
                "No ObjectDelete packets may be sent for avatar or worn attachments",
                sim.receivedPackets.none { it.first == Msg.ObjectDelete },
            )

            // Child prims of a rezzed world linkset must resolve to the linkset root localId.
            session.takeObject(worldChildLocalId)
            session.takeCopyObject(worldGrandchildLocalId)
            session.returnObject(worldChildLocalId)
            session.trashObject(worldGrandchildLocalId)
            session.deleteObject(worldChildLocalId)

            val derezPackets = sim.awaitState(what = "4 resolved DeRezObject packets") { f ->
                val found = f.receivedPackets.filter { it.first == Msg.DeRezObject }
                if (found.size >= 4) found else null
            }
            val deletePackets = sim.awaitState(what = "1 resolved ObjectDelete packet") { f ->
                val found = f.receivedPackets.filter { it.first == Msg.ObjectDelete }
                if (found.isNotEmpty()) found else null
            }

            assertEquals(4, derezPackets.size)
            for ((_, body) in derezPackets) {
                val r = WireReader(body)
                assertEquals(sim.agent, r.uuid())
                r.uuid() // SessionID
                r.uuid() // GroupID
                r.u8() // Destination
                r.uuid() // DestinationID
                r.uuid() // TransactionID
                assertEquals(1, r.u8()) // PacketCount
                assertEquals(0, r.u8()) // PacketNumber
                assertEquals(1, r.u8()) // ObjectData count
                assertEquals(worldRootLocalId, r.u32())
            }

            assertEquals(1, deletePackets.size)
            val dr = WireReader(deletePackets[0].second)
            assertEquals(sim.agent, dr.uuid())
            dr.uuid() // SessionID
            dr.u8() // Force
            assertEquals(1, dr.u8()) // ObjectData count
            assertEquals(worldRootLocalId, dr.u32())
        } finally {
            noticeJob.cancel()
            try {
                session.logout()
            } catch (_: Throwable) {
            }
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun rezRejectsUnloadedLinksAndNonRezzableItemsWithoutSendingPacket() = runBlocking {
        val sim = FakeSim()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        val errorNoticesDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            session.notices.filterIsInstance<ViewerNotice.Error>().take(2).toList()
        }
        try {
            session.connect(buildLogin(sim, ""))

            val unloadedLink = InventoryItem(
                id = UUID.fromString("66666666-1111-4111-8111-111111111111"),
                parentId = outfitFolderId,
                name = "Unloaded Crate Link",
                assetType = 24, // AT_LINK
                invType = 6,
                description = "",
                assetId = UUID.fromString("77777777-2222-4222-8222-222222222222"),
            )
            val notecard = InventoryItem(
                id = UUID.fromString("88888888-3333-4333-8333-333333333333"),
                parentId = objectsId,
                name = "Readme Notecard",
                assetType = 7, // AT_NOTECARD
                invType = 7,
                description = "",
                assetId = UUID.fromString("99999999-4444-4444-8444-444444444444"),
            )

            try {
                session.rezInventoryItem(unloadedLink)
                fail("Expected IllegalArgumentException for unloaded AT_LINK")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message.orEmpty().contains("Open the original item's folder first"))
            }
            val unloadedResult = session.rezInventoryItemResult(unloadedLink)
            assertTrue("Expected Failed for unloaded AT_LINK, got $unloadedResult", unloadedResult is OutfitActionResult.Failed)

            try {
                session.rezInventoryItem(notecard)
                fail("Expected IllegalArgumentException for non-rezzable item")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message.orEmpty().contains("cannot be rezzed in world"))
            }
            val notecardResult = session.rezInventoryItemResult(notecard)
            assertTrue("Expected UnsupportedItem for notecard, got $notecardResult", notecardResult is OutfitActionResult.UnsupportedItem)

            val errorNotices = withTimeout(5_000L) { errorNoticesDeferred.await() }
            assertEquals(2, errorNotices.size)
            assertTrue(errorNotices[0].text.contains("Open the original item's folder first"))
            assertTrue(errorNotices[1].text.contains("cannot be rezzed in world"))
            assertTrue(
                "No RezObject packet should be sent for rejected items",
                sim.receivedPackets.none { it.first == Msg.RezObject },
            )
        } finally {
            errorNoticesDeferred.cancel()
            try {
                session.logout()
            } catch (_: Throwable) {
            }
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun rezReconcilesNoCopyItemsOnSimulatorRemovalAndRetainsCopyableItems() = runBlocking {
        val sim = FakeSim()
        val copyableId = UUID.fromString("11111111-aaaa-4aaa-8aaa-111111111111")
        val copyableAssetId = UUID.fromString("11111111-bbbb-4bbb-8bbb-111111111111")
        val noCopyDirectId = UUID.fromString("22222222-aaaa-4aaa-8aaa-222222222222")
        val noCopyDirectAssetId = UUID.fromString("22222222-bbbb-4bbb-8bbb-222222222222")
        val noCopyLinkedTargetId = UUID.fromString("33333333-aaaa-4aaa-8aaa-333333333333")
        val noCopyLinkedTargetAssetId = UUID.fromString("33333333-bbbb-4bbb-8bbb-333333333333")
        val noCopyLinkId = UUID.fromString("44444444-aaaa-4aaa-8aaa-444444444444")

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/fetch")).toByteArray(),
                )

                "http://sim.test/fetch" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to objectsId,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to copyableId,
                                            "parent_id" to objectsId,
                                            "name" to "Copyable Chair",
                                            "desc" to "",
                                            "type" to 6,
                                            "inv_type" to 6,
                                            "asset_id" to copyableAssetId,
                                            "flags" to 0,
                                            "created_at" to 1712345678,
                                            "permissions" to mapOf(
                                                "creator_id" to sim.agent,
                                                "owner_id" to sim.agent,
                                                "group_id" to Messages.NULL_UUID,
                                                "is_owner_group" to false,
                                                "base_mask" to 0x0008C000,
                                                "owner_mask" to 0x0008C000, // PERM_COPY set
                                                "group_mask" to 0,
                                                "everyone_mask" to 0,
                                                "next_owner_mask" to 0x00008000,
                                            ),
                                        ),
                                        mapOf(
                                            "item_id" to noCopyDirectId,
                                            "parent_id" to objectsId,
                                            "name" to "No-Copy Vase",
                                            "desc" to "",
                                            "type" to 6,
                                            "inv_type" to 6,
                                            "asset_id" to noCopyDirectAssetId,
                                            "flags" to 0,
                                            "created_at" to 1712345678,
                                            "permissions" to mapOf(
                                                "creator_id" to sim.agent,
                                                "owner_id" to sim.agent,
                                                "group_id" to Messages.NULL_UUID,
                                                "is_owner_group" to false,
                                                "base_mask" to 0x00082000,
                                                "owner_mask" to 0x00082000, // transfer + move, no PERM_COPY
                                                "group_mask" to 0,
                                                "everyone_mask" to 0,
                                                "next_owner_mask" to 0x00002000,
                                            ),
                                        ),
                                        mapOf(
                                            "item_id" to noCopyLinkedTargetId,
                                            "parent_id" to objectsId,
                                            "name" to "No-Copy Gacha",
                                            "desc" to "",
                                            "type" to 6,
                                            "inv_type" to 6,
                                            "asset_id" to noCopyLinkedTargetAssetId,
                                            "flags" to 0,
                                            "created_at" to 1712345678,
                                            "permissions" to mapOf(
                                                "creator_id" to sim.agent,
                                                "owner_id" to sim.agent,
                                                "group_id" to Messages.NULL_UUID,
                                                "is_owner_group" to false,
                                                "base_mask" to 0x00082000,
                                                "owner_mask" to 0x00082000, // no PERM_COPY
                                                "group_mask" to 0,
                                                "everyone_mask" to 0,
                                                "next_owner_mask" to 0x00002000,
                                            ),
                                        ),
                                    ),
                                ),
                                mapOf(
                                    "folder_id" to outfitFolderId,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to noCopyLinkId,
                                            "parent_id" to outfitFolderId,
                                            "name" to "Link to No-Copy Gacha",
                                            "desc" to "",
                                            "type" to 24, // AT_LINK
                                            "inv_type" to 6,
                                            "asset_id" to noCopyLinkedTargetId,
                                            "flags" to 0,
                                            "created_at" to 1712345678,
                                            "permissions" to mapOf(
                                                "creator_id" to sim.agent,
                                                "owner_id" to sim.agent,
                                                "group_id" to Messages.NULL_UUID,
                                                "is_owner_group" to false,
                                                "base_mask" to 0x0008C000,
                                                "owner_mask" to 0x0008C000,
                                                "group_mask" to 0,
                                                "everyone_mask" to 0,
                                                "next_owner_mask" to 0x00008000,
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = buildLogin(sim, "http://sim.test/seed")
            session.connect(login)
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
            session.fetchInventoryFolder(objectsId)

            val copyableItem = session.inventory.value.findItem(copyableId)!!
            val noCopyDirectItem = session.inventory.value.findItem(noCopyDirectId)!!
            val noCopyLinkItem = session.inventory.value.findItem(noCopyLinkId)!!

            // 1. Copyable item remains in inventory after rezzing and does not mark folder stale
            val copyResult = session.rezInventoryItemResult(copyableItem)
            assertTrue(copyResult is OutfitActionResult.Success)
            assertNotNull(session.inventory.value.findItem(copyableId))
            assertTrue(objectsId in session.inventory.value.loaded)

            // 2. Direct no-copy item is retained until simulator confirms removal, and duplicate rez is guarded
            val noCopyResult = session.rezInventoryItemResult(noCopyDirectItem)
            assertTrue(noCopyResult is OutfitActionResult.Success)
            assertNotNull(
                "No-copy item must not be deleted before simulator confirmation",
                session.inventory.value.findItem(noCopyDirectId),
            )
            assertTrue(
                "Parent folder must be marked stale while no-copy rez is in flight",
                objectsId !in session.inventory.value.loaded,
            )
            val duplicateResult = session.rezInventoryItemResult(noCopyDirectItem)
            assertTrue(
                "Duplicate no-copy rez while in flight must be rejected, got $duplicateResult",
                duplicateResult is OutfitActionResult.Failed,
            )

            // Simulator confirms removal via RemoveInventoryItem -> item is removed promptly
            sim.inject(Messages.removeInventoryItem(sim.agent, UUID.fromString(login.sessionId), noCopyDirectId))
            val _ = session.inventory.awaitState(what = "noCopyDirectId removed via RemoveInventoryItem") { inv ->
                inv.findItem(noCopyDirectId) == null
            }

            // 3. Rezzing a no-copy item via a loaded AT_LINK reconciles the resolved target item, not the link
            val _ = session.rezInventoryItem(noCopyLinkItem)
            assertNotNull(session.inventory.value.findItem(noCopyLinkedTargetId))
            assertNotNull(session.inventory.value.findItem(noCopyLinkId))
            sim.inject(Messages.removeInventoryItem(sim.agent, UUID.fromString(login.sessionId), noCopyLinkedTargetId))
            val _ = session.inventory.awaitState(what = "noCopyLinkedTargetId removed via RemoveInventoryItem") { inv ->
                inv.findItem(noCopyLinkedTargetId) == null
            }
            assertNotNull(session.inventory.value.findItem(noCopyLinkId))

            val packets = sim.awaitState(what = "3 RezObject packets (duplicate blocked)") { f ->
                val found = f.receivedPackets.filter { it.first == Msg.RezObject }
                if (found.size >= 3) found else null
            }
            assertEquals(3, packets.size)
        } finally {
            try {
                session.logout()
            } catch (_: Throwable) {
            }
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun failedNoCopyRezPreservesItemAfterDelayedFolderRefreshAndAllowsRetry() = runBlocking {
        val sim = FakeSim()
        val noCopyId = UUID.fromString("55555555-aaaa-4aaa-8aaa-555555555555")
        val noCopyAssetId = UUID.fromString("55555555-bbbb-4bbb-8bbb-555555555555")
        val fetchCount = java.util.concurrent.atomic.AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/fetch")).toByteArray(),
                )

                "http://sim.test/fetch" -> {
                    fetchCount.incrementAndGet()
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to objectsId,
                                        "categories" to emptyList<Any>(),
                                        "items" to listOf(
                                            mapOf(
                                                "item_id" to noCopyId,
                                                "parent_id" to objectsId,
                                                "name" to "No-Copy Sculpture",
                                                "desc" to "",
                                                "type" to 6,
                                                "inv_type" to 6,
                                                "asset_id" to noCopyAssetId,
                                                "flags" to 0,
                                                "created_at" to 1712345678,
                                                "permissions" to mapOf(
                                                    "creator_id" to sim.agent,
                                                    "owner_id" to sim.agent,
                                                    "group_id" to Messages.NULL_UUID,
                                                    "is_owner_group" to false,
                                                    "base_mask" to 0x00082000,
                                                    "owner_mask" to 0x00082000, // no PERM_COPY
                                                    "group_mask" to 0,
                                                    "everyone_mask" to 0,
                                                    "next_owner_mask" to 0x00002000,
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        session.noCopyRezReconcileDelayMs = 150L
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
            session.fetchInventoryFolder(objectsId)
            assertEquals(1, fetchCount.get())

            val noCopyItem = session.inventory.value.findItem(noCopyId)!!
            val firstResult = session.rezInventoryItemResult(noCopyItem)
            assertTrue(firstResult is OutfitActionResult.Success)
            assertNotNull(session.inventory.value.findItem(noCopyId))
            assertTrue(objectsId !in session.inventory.value.loaded)

            // Wait for delayed reconciliation fetch to complete (simulator rejected rez, so item is still returned)
            val _ = session.inventory.awaitState(what = "parent folder reloaded after failed no-copy rez") { inv ->
                objectsId in inv.loaded && fetchCount.get() >= 2
            }
            assertNotNull(
                "Failed no-copy rez must preserve item in local inventory",
                session.inventory.value.findItem(noCopyId),
            )

            // Pending-rez guard must be cleared after reconciliation so the user can retry
            val retryResult = session.rezInventoryItemResult(noCopyItem)
            assertTrue("Expected retry to succeed after reconcile, got $retryResult", retryResult is OutfitActionResult.Success)
            val packets = sim.awaitState(what = "2 RezObject packets after retry") { f ->
                val found = f.receivedPackets.filter { it.first == Msg.RezObject }
                if (found.size >= 2) found else null
            }
            assertEquals(2, packets.size)
        } finally {
            try {
                session.logout()
            } catch (_: Throwable) {
            }
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun confirmedNoCopyRezWithoutRemovePacketRemovesItemOnDelayedFolderRefresh() = runBlocking {
        val sim = FakeSim()
        val noCopyId = UUID.fromString("66666666-aaaa-4aaa-8aaa-666666666666")
        val noCopyAssetId = UUID.fromString("66666666-bbbb-4bbb-8bbb-666666666666")
        val itemPresentOnServer = java.util.concurrent.atomic.AtomicBoolean(true)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/fetch")).toByteArray(),
                )

                "http://sim.test/fetch" -> {
                    val items = if (itemPresentOnServer.get()) {
                        listOf(
                            mapOf(
                                "item_id" to noCopyId,
                                "parent_id" to objectsId,
                                "name" to "No-Copy Lamp",
                                "desc" to "",
                                "type" to 6,
                                "inv_type" to 6,
                                "asset_id" to noCopyAssetId,
                                "flags" to 0,
                                "created_at" to 1712345678,
                                "permissions" to mapOf(
                                    "creator_id" to sim.agent,
                                    "owner_id" to sim.agent,
                                    "group_id" to Messages.NULL_UUID,
                                    "is_owner_group" to false,
                                    "base_mask" to 0x00082000,
                                    "owner_mask" to 0x00082000, // no PERM_COPY
                                    "group_mask" to 0,
                                    "everyone_mask" to 0,
                                    "next_owner_mask" to 0x00002000,
                                ),
                            ),
                        )
                    } else {
                        emptyList()
                    }
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to objectsId,
                                        "categories" to emptyList<Any>(),
                                        "items" to items,
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        session.noCopyRezReconcileDelayMs = 150L
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
            session.fetchInventoryFolder(objectsId)

            val noCopyItem = session.inventory.value.findItem(noCopyId)!!
            // Simulate server removing the item silently without sending RemoveInventoryItem
            itemPresentOnServer.set(false)
            val result = session.rezInventoryItemResult(noCopyItem)
            assertTrue(result is OutfitActionResult.Success)

            val _ = session.inventory.awaitState(what = "noCopyId removed via delayed folder refresh") { inv ->
                objectsId in inv.loaded && inv.findItem(noCopyId) == null
            }
            assertNull(session.inventory.value.findItem(noCopyId))
        } finally {
            try {
                session.logout()
            } catch (_: Throwable) {
            }
            scope.cancel()
            sim.close()
        }
    }

    private fun parseRezObjectCreatorOwnerAndCrc(body: ByteArray): Triple<UUID, UUID, Long> {
        val r = WireReader(body)
        val _ = r.uuid() // AgentID
        val _ = r.uuid() // SessionID
        val _ = r.uuid() // AgentData.GroupID
        val _ = r.uuid() // FromTaskID
        val _ = r.u8() // BypassRaycast
        val _ = r.vec3() // RayStart
        val _ = r.vec3() // RayEnd
        val _ = r.uuid() // RayTargetID
        val _ = r.u8() // RayEndIsIntersection
        val _ = r.u8() // RezSelected
        val _ = r.u8() // RemoveItem
        val _ = r.u32() // ItemFlags
        val _ = r.u32() // RezData.GroupMask
        val _ = r.u32() // RezData.EveryoneMask
        val _ = r.u32() // RezData.NextOwnerMask
        val _ = r.uuid() // ItemID
        val _ = r.uuid() // FolderID
        val creatorId = r.uuid()
        val ownerId = r.uuid()
        val _ = r.uuid() // InventoryData.GroupID
        val _ = r.u32() // BaseMask
        val _ = r.u32() // OwnerMask
        val _ = r.u32() // GroupMask
        val _ = r.u32() // EveryoneMask
        val _ = r.u32() // NextOwnerMask
        val _ = r.bool() // GroupOwned
        val _ = r.uuid() // TransactionID
        val _ = r.u8() // Type
        val _ = r.u8() // InvType
        val _ = r.u32() // Flags
        val _ = r.u8() // SaleType
        val _ = r.s32() // SalePrice
        val _ = r.str1() // Name
        val _ = r.str1() // Description
        val _ = r.s32() // CreationDate
        val crc = r.u32()
        assertEquals(0, r.remaining)
        return Triple(creatorId, ownerId, crc)
    }

    @Test
    fun rezObjectIgnoresStaleNonZeroCrc32AndRecomputesWithNullUuidSubstitution() {
        val agentId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val sessionId = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa")
        val creatorId = UUID.fromString("22222222-3333-4444-8555-666666666666")
        val ownerId = UUID.fromString("33333333-4444-4555-8666-777777777777")
        val itemId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111")
        val assetId = UUID.fromString("dddddddd-4444-4444-8444-444444444444")
        val itemGroupId = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222")
        val staleCrc = 0xDEADBEEFL

        // Non-null creator/owner with a stale non-zero crc32 must still compute fresh CRC32.
        val outExplicit = Messages.rezObject(
            agentId = agentId,
            sessionId = sessionId,
            itemId = itemId,
            folderId = objectsId,
            assetId = assetId,
            rayStart = Vec3(128f, 128f, 25.5f),
            rayEnd = Vec3(130f, 128f, 25f),
            name = "Moved Box",
            itemGroupId = itemGroupId,
            creatorId = creatorId,
            ownerId = ownerId,
            creationDate = 1712345678,
            crc32 = staleCrc,
        )
        val expectedExplicitCrc = InventoryItem.computeCrc32(
            itemId = itemId,
            parentId = objectsId,
            creatorId = creatorId,
            ownerId = ownerId,
            lastOwnerId = Messages.NULL_UUID,
            groupId = itemGroupId,
            baseMask = 0x7FFFFFFFL,
            ownerMask = 0x7FFFFFFFL,
            everyoneMask = 0L,
            groupMask = 0L,
            nextOwnerMask = 0x7FFFFFFFL,
            assetId = assetId,
            assetType = 6,
            invType = 6,
            flags = 0,
            salePrice = 0,
            saleType = 0,
            creationDate = 1712345678,
        )
        assertNotEquals(staleCrc, expectedExplicitCrc)
        val (wireCreator, wireOwner, wireCrc) = parseRezObjectCreatorOwnerAndCrc(outExplicit.body)
        assertEquals(creatorId, wireCreator)
        assertEquals(ownerId, wireOwner)
        assertEquals(expectedExplicitCrc, wireCrc)

        // NULL_UUID creator/owner with a non-zero stale crc32 must substitute agentId and recompute CRC32.
        val outNullUuids = Messages.rezObject(
            agentId = agentId,
            sessionId = sessionId,
            itemId = itemId,
            folderId = objectsId,
            assetId = assetId,
            rayStart = Vec3(128f, 128f, 25.5f),
            rayEnd = Vec3(130f, 128f, 25f),
            name = "Null Creator Box",
            itemGroupId = itemGroupId,
            creatorId = Messages.NULL_UUID,
            ownerId = Messages.NULL_UUID,
            creationDate = 1712345678,
            crc32 = staleCrc,
        )
        val expectedSubstitutedCrc = InventoryItem.computeCrc32(
            itemId = itemId,
            parentId = objectsId,
            creatorId = agentId,
            ownerId = agentId,
            lastOwnerId = Messages.NULL_UUID,
            groupId = itemGroupId,
            baseMask = 0x7FFFFFFFL,
            ownerMask = 0x7FFFFFFFL,
            everyoneMask = 0L,
            groupMask = 0L,
            nextOwnerMask = 0x7FFFFFFFL,
            assetId = assetId,
            assetType = 6,
            invType = 6,
            flags = 0,
            salePrice = 0,
            saleType = 0,
            creationDate = 1712345678,
        )
        assertNotEquals(staleCrc, expectedSubstitutedCrc)
        val (subCreator, subOwner, subCrc) = parseRezObjectCreatorOwnerAndCrc(outNullUuids.body)
        assertEquals(agentId, subCreator)
        assertEquals(agentId, subOwner)
        assertEquals(expectedSubstitutedCrc, subCrc)
    }

    @Test
    fun moveCopyAndNullUuidRezRefreshCachedCrc32AndEmitFreshWireCrc32() = runBlocking {
        val sim = FakeSim()
        val crateItemId = UUID.fromString("aaaaaaaa-1010-4010-8010-111111111111")
        val crateAssetId = UUID.fromString("bbbbbbbb-2020-4020-8020-222222222222")
        val copiedCrateId = UUID.fromString("cccccccc-3030-4030-8030-333333333333")
        val nullUuidItemId = UUID.fromString("dddddddd-4040-4040-8040-444444444444")
        val nullUuidAssetId = UUID.fromString("eeeeeeee-5050-4050-8050-555555555555")

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/fetch")).toByteArray(),
                )

                "http://sim.test/fetch" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to objectsId,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to crateItemId,
                                            "parent_id" to objectsId,
                                            "name" to "Wooden Crate",
                                            "desc" to "Original",
                                            "type" to 6,
                                            "inv_type" to 6,
                                            "asset_id" to crateAssetId,
                                            "flags" to 0,
                                            "created_at" to 1712345678,
                                            "permissions" to mapOf(
                                                "creator_id" to sim.agent,
                                                "owner_id" to sim.agent,
                                                "group_id" to Messages.NULL_UUID,
                                                "is_owner_group" to false,
                                                "base_mask" to 0x7FFFFFFF,
                                                "owner_mask" to 0x7FFFFFFF,
                                                "group_mask" to 0,
                                                "everyone_mask" to 0,
                                                "next_owner_mask" to 0x7FFFFFFF,
                                            ),
                                        ),
                                        mapOf(
                                            "item_id" to nullUuidItemId,
                                            "parent_id" to objectsId,
                                            "name" to "Legacy Box",
                                            "desc" to "Null creator/owner",
                                            "type" to 6,
                                            "inv_type" to 6,
                                            "asset_id" to nullUuidAssetId,
                                            "flags" to 0,
                                            "created_at" to 1712345679,
                                            "permissions" to mapOf(
                                                "creator_id" to Messages.NULL_UUID,
                                                "owner_id" to Messages.NULL_UUID,
                                                "group_id" to Messages.NULL_UUID,
                                                "is_owner_group" to false,
                                                "base_mask" to 0x7FFFFFFF,
                                                "owner_mask" to 0x7FFFFFFF,
                                                "group_mask" to 0,
                                                "everyone_mask" to 0,
                                                "next_owner_mask" to 0x7FFFFFFF,
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
            session.fetchInventoryFolder(objectsId)

            val originalCrate = session.inventory.value.findItem(crateItemId)!!
            val originalCrc = originalCrate.crc32
            assertEquals(originalCrate.computeCrc32(), originalCrc)

            // 1. Move item to another folder and verify cached crc32 refreshes and RezObject uses it.
            session.moveInventoryItemAsync(crateItemId, outfitFolderId, "Moved Crate")
            val movedCrate = session.inventory.value.findItem(crateItemId)!!
            assertEquals(outfitFolderId, movedCrate.parentId)
            assertEquals(movedCrate.computeCrc32(), movedCrate.crc32)
            assertNotEquals(originalCrc, movedCrate.crc32)

            sim.packets.clear()
            assertTrue(session.rezInventoryItemResult(movedCrate) is OutfitActionResult.Success)
            val movedRezPkt = sim.awaitState(what = "RezObject after move") { f ->
                f.packets.firstOrNull { it.first == Msg.RezObject }
            }
            val (_, _, movedWireCrc) = parseRezObjectCreatorOwnerAndCrc(movedRezPkt.second)
            assertEquals(movedCrate.computeCrc32(), movedWireCrc)

            // 2. Copy item back to Objects and verify copied item's cached crc32 refreshes and RezObject uses it.
            sim.packets.clear()
            val copyResponder = scope.launch {
                val copyPkt = sim.awaitState(what = "CopyInventoryItem") { f ->
                    f.packets.firstOrNull { it.first == Msg.CopyInventoryItem }
                }
                val r = WireReader(copyPkt.second)
                val _ = r.uuid() // agentId
                val _ = r.uuid() // sessionId
                val _ = r.u8() // count
                val callbackId = r.u32()
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = Messages.NULL_UUID,
                        callbackId = callbackId,
                        item = movedCrate.copy(
                            id = copiedCrateId,
                            parentId = objectsId,
                            name = "Copied Crate",
                        ).withRecomputedCrc32(),
                    ),
                )
            }
            val returnedCopyId = session.copyInventoryItemAsync(crateItemId, objectsId, "Copied Crate")
            copyResponder.join()
            assertEquals(copiedCrateId, returnedCopyId)
            val copiedCrate = session.inventory.value.findItem(copiedCrateId)!!
            assertEquals(copiedCrate.computeCrc32(), copiedCrate.crc32)
            assertNotEquals(movedCrate.crc32, copiedCrate.crc32)

            sim.packets.clear()
            assertTrue(session.rezInventoryItemResult(copiedCrate) is OutfitActionResult.Success)
            val copiedRezPkt = sim.awaitState(what = "RezObject after copy") { f ->
                f.packets.firstOrNull { it.first == Msg.RezObject }
            }
            val (_, _, copiedWireCrc) = parseRezObjectCreatorOwnerAndCrc(copiedRezPkt.second)
            assertEquals(copiedCrate.computeCrc32(), copiedWireCrc)

            // 3. Rez an item with NULL_UUID creator/owner and non-zero cached crc32.
            val nullUuidItem = session.inventory.value.findItem(nullUuidItemId)!!
            assertNotEquals(0L, nullUuidItem.crc32)
            sim.packets.clear()
            assertTrue(session.rezInventoryItemResult(nullUuidItem) is OutfitActionResult.Success)
            val nullRezPkt = sim.awaitState(what = "RezObject with null creator/owner") { f ->
                f.packets.firstOrNull { it.first == Msg.RezObject }
            }
            val (subCreator, subOwner, subWireCrc) = parseRezObjectCreatorOwnerAndCrc(nullRezPkt.second)
            assertEquals(sim.agent, subCreator)
            assertEquals(sim.agent, subOwner)
            val expectedNullSubCrc = nullUuidItem.copy(creatorId = sim.agent, ownerId = sim.agent).computeCrc32()
            assertNotEquals(nullUuidItem.crc32, expectedNullSubCrc)
            assertEquals(expectedNullSubCrc, subWireCrc)
        } finally {
            try {
                session.logout()
            } catch (_: Throwable) {
            }
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun rezInventoryItemForwardsTargetCoordinatesAndFallsBackOnNonFiniteOrDefault() = runBlocking {
        val sim = FakeSim()
        val itemId = UUID.fromString("77777777-1111-4111-8111-111111111111")
        val assetId = UUID.fromString("88888888-2222-4222-8222-222222222222")
        val targetPrimId = UUID.fromString("99999999-3333-4333-8333-333333333333")
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/fetch")).toByteArray(),
                )

                "http://sim.test/fetch" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to objectsId,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to itemId,
                                            "parent_id" to objectsId,
                                            "name" to "Dropped Crate",
                                            "desc" to "",
                                            "type" to 6,
                                            "inv_type" to 6,
                                            "asset_id" to assetId,
                                            "flags" to 0,
                                            "created_at" to 1712345678,
                                            "permissions" to mapOf(
                                                "creator_id" to sim.agent,
                                                "owner_id" to sim.agent,
                                                "group_id" to Messages.NULL_UUID,
                                                "is_owner_group" to false,
                                                "base_mask" to 0x7FFFFFFF,
                                                "owner_mask" to 0x7FFFFFFF,
                                                "group_mask" to 0,
                                                "everyone_mask" to 0,
                                                "next_owner_mask" to 0x7FFFFFFF,
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
            session.fetchInventoryFolder(objectsId)
            val crate = session.inventory.value.findItem(itemId)!!

            fun readRezRayFields(body: ByteArray): Pair<Pair<Vec3, Vec3>, Pair<UUID, Boolean>> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                r.uuid() // AgentID, SessionID, GroupID
                r.uuid() // FromTaskID
                r.u8() // BypassRaycast
                val startArr = r.vec3()
                val endArr = r.vec3()
                val start = Vec3(startArr[0], startArr[1], startArr[2])
                val end = Vec3(endArr[0], endArr[1], endArr[2])
                val target = r.uuid()
                val isIntersection = r.u8() != 0
                return (start to end) to (target to isIntersection)
            }

            // 1. Targeted prim drop forwards rayStart, rayEnd, rayTargetId, and rayEndIsIntersection.
            sim.packets.clear()
            val customStart = Vec3(120f, 118f, 34.5f)
            val customEnd = Vec3(141.25f, 132.75f, 24.5f)
            val targetedResult = session.rezInventoryItemResult(
                item = crate,
                targetPosition = customEnd,
                rayStart = customStart,
                rayTargetId = targetPrimId,
                rayEndIsIntersection = true,
            )
            assertTrue(targetedResult is OutfitActionResult.Success)
            val (targetedRays, targetedMeta) = readRezRayFields(sim.awaitPacket(Msg.RezObject))
            assertEquals(customStart, targetedRays.first)
            assertEquals(customEnd, targetedRays.second)
            assertEquals(targetPrimId, targetedMeta.first)
            assertTrue(targetedMeta.second)

            // 2. Non-finite targetPosition falls back to 2m ahead of avatar with NULL_UUID and rayEndIsIntersection=false.
            sim.packets.clear()
            val fallbackPos = session.rezInventoryItem(
                item = crate,
                targetPosition = Vec3(Float.NaN, 128f, 25f),
                rayStart = customStart,
                rayTargetId = targetPrimId,
                rayEndIsIntersection = true,
            )
            val (nonFiniteRays, nonFiniteMeta) = readRezRayFields(sim.awaitPacket(Msg.RezObject))
            assertTrue(fallbackPos.x.isFinite() && fallbackPos.y.isFinite() && fallbackPos.z.isFinite())
            assertEquals(fallbackPos, nonFiniteRays.second)
            assertNotEquals(customStart, nonFiniteRays.first)
            assertEquals(Messages.NULL_UUID, nonFiniteMeta.first)
            assertEquals(false, nonFiniteMeta.second)

            // 3. Finite targetPosition with non-finite rayStart still uses targetPosition and falls back rayStart to avatar origin.
            sim.packets.clear()
            val terrainEnd = Vec3(135f, 140f, 21f)
            val terrainPos = session.rezInventoryItem(
                item = crate,
                targetPosition = terrainEnd,
                rayStart = Vec3(Float.POSITIVE_INFINITY, 0f, 0f),
                rayTargetId = null,
                rayEndIsIntersection = true,
            )
            val (terrainRays, terrainMeta) = readRezRayFields(sim.awaitPacket(Msg.RezObject))
            assertEquals(terrainEnd, terrainPos)
            assertEquals(terrainEnd, terrainRays.second)
            assertTrue(terrainRays.first.x.isFinite() && terrainRays.first.y.isFinite() && terrainRays.first.z.isFinite())
            assertEquals(Messages.NULL_UUID, terrainMeta.first)
            assertTrue(terrainMeta.second)

            // 4. Default single-argument caller keeps exact 2m-ahead behavior.
            sim.packets.clear()
            val defaultResult = session.rezInventoryItemResult(crate)
            assertTrue(defaultResult is OutfitActionResult.Success)
            val (defaultRays, defaultMeta) = readRezRayFields(sim.awaitPacket(Msg.RezObject))
            assertEquals(fallbackPos, defaultRays.second)
            assertEquals(Messages.NULL_UUID, defaultMeta.first)
            assertEquals(false, defaultMeta.second)
        } finally {
            try {
                session.logout()
            } catch (_: Throwable) {
            }
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun rezInventoryItemAndResultBlockWhenRlvaRezRestricted() = runBlocking {
        val sim = FakeSim()
        val itemId = UUID.fromString("12345678-1111-4111-8111-111111111111")
        val assetId = UUID.fromString("12345678-2222-4222-8222-222222222222")
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = when {
                url.endsWith("/seed") -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/cap/fetch")).toByteArray(),
                )

                url.endsWith("/cap/fetch") -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to objectsId,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to itemId,
                                            "parent_id" to objectsId,
                                            "name" to "Restricted Box",
                                            "desc" to "",
                                            "type" to 6,
                                            "inv_type" to 6,
                                            "asset_id" to assetId,
                                            "flags" to 0,
                                            "created_at" to 1712345678,
                                            "permissions" to mapOf(
                                                "creator_id" to sim.agent,
                                                "owner_id" to sim.agent,
                                                "group_id" to Messages.NULL_UUID,
                                                "is_owner_group" to false,
                                                "base_mask" to 0x7FFFFFFF,
                                                "owner_mask" to 0x7FFFFFFF,
                                                "group_mask" to 0,
                                                "everyone_mask" to 0,
                                                "next_owner_mask" to 0x7FFFFFFF,
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
            session.fetchInventoryFolder(objectsId)
            val box = session.inventory.value.findItem(itemId)!!

            session.setRlvaEnabled(true)
            val controllerId = UUID.randomUUID()
            val _ = session.rlva.processCommand(controllerId, "Collar", "@rez=n")

            val noticesDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                session.notices.filterIsInstance<ViewerNotice.Error>().take(2).toList()
            }
            try {
                sim.packets.clear()
                val result = session.rezInventoryItemResult(box)
                assertTrue("Expected BlockedByRlva, got $result", result is OutfitActionResult.BlockedByRlva)

                var threw = false
                try {
                    val _ = session.rezInventoryItem(box)
                } catch (_: IllegalArgumentException) {
                    threw = true
                }
                assertTrue("Expected rezInventoryItem to throw under @rez=n", threw)
                assertTrue("No RezObject packet should be sent under @rez=n", sim.packets.none { it.first == Msg.RezObject })
                val emittedNotices = withTimeout(2_000L) { noticesDeferred.await() }
                assertEquals(
                    listOf(SessionNoticeReason.RlvaRezRestricted, SessionNoticeReason.RlvaRezRestricted),
                    emittedNotices.map { it.typedReason },
                )

                // Lifting @rez=y restores rezzing
                val _ = session.rlva.processCommand(controllerId, "Collar", "@rez=y")
                val restored = session.rezInventoryItemResult(box)
                assertTrue("Expected Success after @rez=y, got $restored", restored is OutfitActionResult.Success)
                val _ = sim.awaitPacket(Msg.RezObject)
            } finally {
                noticesDeferred.cancel()
            }
        } finally {
            try {
                session.logout()
            } catch (_: Throwable) {
            }
            scope.cancel()
            sim.close()
        }
    }
}
