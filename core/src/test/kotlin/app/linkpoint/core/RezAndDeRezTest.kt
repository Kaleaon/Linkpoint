package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.util.UUID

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
}
