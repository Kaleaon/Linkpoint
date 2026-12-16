package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class InventoryLinkResolutionTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
    private val outfitId = UUID.fromString("00000000-0000-4000-8000-000000000050")
    private val targetMeshItemId = UUID.fromString("10000000-0000-4000-8000-000000000049")
    private val targetMeshAssetId = UUID.fromString("20000000-0000-4000-8000-000000000049")
    private val linkMeshItemId = UUID.fromString("30000000-0000-4000-8000-000000000049")
    private val shadowItemId = UUID.fromString("10000000-0000-4000-8000-000000000099")
    private val expectedShadowDecodedAssetId = UUID.fromString("55555555-1111-4222-8333-444444444444")
    private val shadowKey = UUID.fromString("3c115e51-04f4-523c-9fa6-98aff1034730")

    private fun xorShadow(id: UUID): UUID = UUID(
        id.mostSignificantBits xor shadowKey.mostSignificantBits,
        id.leastSignificantBits xor shadowKey.leastSignificantBits,
    )

    private fun sampleState(): InventoryState {
        val folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            InventoryFolder(outfitId, rootId, "Saved Outfit", -1, 1),
        ).associateBy { it.id }
        return InventoryState(rootId = rootId, folders = folders)
    }

    @Test
    fun unloadedZeroFlagWearableLinkDoesNotInferShapeWhileExplicitFlagsAndLoadedTargetsDo() {
        val state = sampleState()
        val unloadedZeroFlagLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000000"),
            parentId = outfitId,
            name = "Unloaded Wearable Link",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = UUID.fromString("90000000-0000-4000-8000-000000000000"),
            flags = 0,
        )

        assertEquals(5, state.effectiveAssetType(unloadedZeroFlagLink))
        assertNull(state.resolveWearableType(unloadedZeroFlagLink))

        val unloadedSkinLink = unloadedZeroFlagLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000003"),
            name = "My Skin",
            flags = WearableType.SKIN.code,
        )
        assertEquals(13, state.effectiveAssetType(unloadedSkinLink))
        assertEquals(WearableType.SKIN, state.resolveWearableType(unloadedSkinLink))

        val unloadedTattooLink = unloadedZeroFlagLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            flags = WearableType.TATTOO.code,
        )
        assertEquals(5, state.effectiveAssetType(unloadedTattooLink))
        assertEquals(WearableType.TATTOO, state.resolveWearableType(unloadedTattooLink))

        val loadedShapeTarget = InventoryItem(
            id = unloadedZeroFlagLink.assetId!!,
            parentId = objectsId,
            name = "My Shape",
            assetType = 13,
            invType = 18,
            description = "",
            assetId = UUID.fromString("91000000-0000-4000-8000-000000000000"),
            flags = 0,
        )
        val loadedState = state.copy(items = mapOf(objectsId to listOf(loadedShapeTarget)))
        assertEquals(13, loadedState.effectiveAssetType(unloadedZeroFlagLink))
        assertEquals(WearableType.SHAPE, loadedState.resolveWearableType(unloadedZeroFlagLink))

        val unloadedMeshLink = unloadedZeroFlagLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            invType = 22,
            flags = 0,
        )
        assertEquals(49, state.effectiveAssetType(unloadedMeshLink))
        assertNull(state.resolveWearableType(unloadedMeshLink))
    }

    @Test
    fun isUnresolvedAmbiguousWearableLinkIdentifiesOnlyUnloadedZeroFlagWearableLinks() {
        val state = sampleState()
        val unloadedZeroFlagLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000010"),
            parentId = outfitId,
            name = "Unloaded Zero-Flag Wearable Link",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = UUID.fromString("90000000-0000-4000-8000-000000000010"),
            flags = 0,
        )
        assertTrue(state.isUnresolvedAmbiguousWearableLink(unloadedZeroFlagLink))
        assertTrue(state.isUnresolvedAmbiguousWearableLink(unloadedZeroFlagLink.copy(flags = 0x100)))

        val unloadedSkinLink = unloadedZeroFlagLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000011"),
            flags = WearableType.SKIN.code,
        )
        assertFalse(state.isUnresolvedAmbiguousWearableLink(unloadedSkinLink))

        val unloadedMeshLink = unloadedZeroFlagLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000012"),
            invType = 22,
            flags = 0,
        )
        assertFalse(state.isUnresolvedAmbiguousWearableLink(unloadedMeshLink))

        val directShape = InventoryItem(
            id = unloadedZeroFlagLink.assetId!!,
            parentId = objectsId,
            name = "Direct Shape",
            assetType = 13,
            invType = 18,
            description = "",
            assetId = UUID.fromString("91000000-0000-4000-8000-000000000010"),
            flags = 0,
        )
        assertFalse(state.isUnresolvedAmbiguousWearableLink(directShape))

        val loadedState = state.copy(items = mapOf(objectsId to listOf(directShape)))
        assertFalse(loadedState.isUnresolvedAmbiguousWearableLink(unloadedZeroFlagLink))
    }

    @Test
    fun resolveLinkedFolderIdReturnsTargetOnlyWhenFolderExists() {
        val state = sampleState()
        val validFolderLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000025"),
            parentId = rootId,
            name = "Outfit Shortcut",
            assetType = 25,
            invType = 8,
            description = "",
            assetId = outfitId,
        )
        val missingFolderLink = validFolderLink.copy(
            assetId = UUID.fromString("99999999-0000-4000-8000-000000000025"),
        )
        val regularItemLink = validFolderLink.copy(assetType = 24)

        assertEquals(outfitId, state.resolveLinkedFolderId(validFolderLink))
        assertNull(state.resolveLinkedFolderId(missingFolderLink))
        assertNull(state.resolveLinkedFolderId(regularItemLink))
    }

    @Test
    fun resolveItemRemainsCycleSafeOnSelfAndMutualLinks() {
        val idA = UUID.fromString("30000000-0000-4000-8000-0000000000a1")
        val idB = UUID.fromString("30000000-0000-4000-8000-0000000000b2")
        val linkA = InventoryItem(idA, outfitId, "Link A", assetType = 24, invType = 6, description = "", assetId = idB)
        val linkB = InventoryItem(idB, outfitId, "Link B", assetType = 24, invType = 6, description = "", assetId = idA)
        val state = sampleState().copy(items = mapOf(outfitId to listOf(linkA, linkB)))

        assertEquals(linkA, state.resolveItem(linkA))
        assertEquals(idA, state.linkTargetId(linkA))
    }

    @Test
    fun sessionPreservesClothingZeroFlagGuardDecodesShadowIdAndUnwrapsRezLink() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val encodedShadow = xorShadow(expectedShadowDecodedAssetId)
        val skeleton = listOf(
            InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
            InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            InventoryFolder(outfitId, rootId, "Saved Outfit", -1, 1),
        )
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("GET", url, null, null, headers, timeoutMs)

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("POST", url, body, contentType, headers, timeoutMs)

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
                        objectsId -> listOf(
                            mapOf(
                                "item_id" to targetMeshItemId,
                                "parent_id" to objectsId,
                                "name" to "Mesh Crate",
                                "desc" to "Target mesh",
                                "type" to 49,
                                "inv_type" to 22,
                                "flags" to 0,
                                "asset_id" to targetMeshAssetId,
                            ),
                            mapOf(
                                "item_id" to shadowItemId,
                                "parent_id" to objectsId,
                                "name" to "Shadow Texture",
                                "desc" to "",
                                "type" to 0,
                                "inv_type" to 0,
                                "flags" to 0,
                                "asset_id" to UUID(0L, 0L),
                                "shadow_id" to encodedShadow,
                            ),
                        )

                        outfitId -> listOf(
                            mapOf(
                                "item_id" to linkMeshItemId,
                                "parent_id" to outfitId,
                                "name" to "Mesh Crate Link",
                                "desc" to "",
                                "type" to 24,
                                "inv_type" to 22,
                                "flags" to 0,
                                "linked_id" to targetMeshItemId,
                            ),
                        )

                        else -> emptyList()
                    }
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to folderId,
                                "owner_id" to sim.agent,
                                "version" to 1,
                                "descendents" to items.size,
                                "categories" to emptyList<Any>(),
                                "items" to items,
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val login = LoginResult(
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
            mfaHash = null,
            raw = emptyMap(),
        )
        val session = ViewerSession(http = http, scope = scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(login)
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2") {
                "FetchInventoryDescendents2" in it
            }

            // 1. Direct inventoryAssetId shadow_id fallback when asset_id is zero UUID or null
            assertEquals(
                expectedShadowDecodedAssetId,
                session.inventoryAssetId(mapOf("asset_id" to UUID(0L, 0L), "shadow_id" to encodedShadow)),
            )
            assertEquals(
                expectedShadowDecodedAssetId,
                session.inventoryAssetId(mapOf("asset_id" to null, "shadow_id" to encodedShadow)),
            )

            // 2. Clothing item with flags == 0 must never overwrite WearableType.SHAPE
            val clothingZeroFlags = InventoryItem(
                id = UUID.randomUUID(),
                parentId = outfitId,
                name = "Legacy Shirt",
                assetType = 5,
                invType = 18,
                description = "",
                assetId = UUID.randomUUID(),
                flags = 0,
            )
            assertEquals(WearableType.SHIRT, session.resolveWearableType(clothingZeroFlags))

            // Unloaded zero-flag wearable link (assetType == 24, invType == 18, flags == 0) must not guess SHAPE when not worn
            val unloadedZeroFlagWearableLink = InventoryItem(
                id = UUID.randomUUID(),
                parentId = outfitId,
                name = "Unloaded Wearable Link",
                assetType = 24,
                invType = 18,
                description = "",
                assetId = UUID.randomUUID(),
                flags = 0,
            )
            assertNull(session.resolveWearableType(unloadedZeroFlagWearableLink))

            // 3. Fetch folders and verify shadow_id parsed during folder fetch
            session.fetchInventoryFolder(objectsId)
            session.fetchInventoryFolder(outfitId)
            val parsedShadowItem = session.inventory.value.findItem(shadowItemId)
            assertEquals(expectedShadowDecodedAssetId, parsedShadowItem?.assetId)

            // 4. rezInventoryItem unwraps AT_LINK to target mesh item in RezObject packet
            val meshLink = session.inventory.value.findItem(linkMeshItemId)!!
            session.rezInventoryItem(meshLink)
            val body = sim.awaitPacket(Msg.RezObject)
            val r = WireReader(body)
            // AgentData: agentId (16), sessionId (16), groupId (16)
            r.uuid()
            r.uuid()
            r.uuid()
            // RezData: fromTaskId(16), bypassRaycast(1), rayStart(12), rayEnd(12), rayTargetId(16),
            // rayEndIsIntersection(1), rezSelected(1), removeItem(1), itemFlags(4), groupMask(4), everyoneMask(4), nextOwnerMask(4)
            r.uuid()
            r.u8()
            r.vec3()
            r.vec3()
            r.uuid()
            r.u8()
            r.u8()
            r.u8()
            r.u32()
            r.u32()
            r.u32()
            r.u32()
            // InventoryData: itemId, folderId, creatorId, ownerId, groupId, masks(5*4), groupOwned(1), transactionId, type(1), invType(1)
            val rezzedItemId = r.uuid()
            val rezzedFolderId = r.uuid()
            r.uuid()
            r.uuid()
            r.uuid()
            r.u32()
            r.u32()
            r.u32()
            r.u32()
            r.u32()
            r.u8()
            val rezzedTransactionId = r.uuid()
            val rezzedAssetType = r.u8()
            val rezzedInvType = r.u8()

            assertEquals(targetMeshItemId, rezzedItemId)
            assertEquals(objectsId, rezzedFolderId)
            assertNotEquals(UUID(0L, 0L), rezzedTransactionId)
            assertNotEquals(targetMeshAssetId, rezzedTransactionId)
            assertEquals(49, rezzedAssetType)
            assertEquals(22, rezzedInvType)
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }
}
