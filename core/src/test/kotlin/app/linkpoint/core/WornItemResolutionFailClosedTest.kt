package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.ShapeSaveResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.UdpAssetUploader
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.WearablePermissions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies on-demand authoritative worn item resolution and fail-closed permission/save guards
 * across `canModifyWearable`, `canModifyWornShape`, `fetchWornWearable`, `saveAndSyncShape`,
 * `saveWornShape`, and `saveWearableInPlace`.
 */
class WornItemResolutionFailClosedTest {

    private val rootId = UUID.fromString("10000000-0000-4000-8000-000000000001")
    private val cofId = UUID.fromString("10000000-0000-4000-8000-000000000002")
    private val bodyPartsId = UUID.fromString("10000000-0000-4000-8000-000000000003")
    private val customSubfolderId = UUID.fromString("10000000-0000-4000-8000-000000000099")
    private val creatorId = UUID.fromString("20000000-0000-4000-8000-000000000077")
    private val groupId = UUID.fromString("20000000-0000-4000-8000-000000000088")

    private val shapeItemId = UUID.fromString("30000000-0000-4000-8000-000000000001")
    private val shapeAssetId = UUID.fromString("30000000-0000-4000-8000-000000000002")
    private val shirtItemId = UUID.fromString("40000000-0000-4000-8000-000000000001")
    private val shirtAssetId = UUID.fromString("40000000-0000-4000-8000-000000000002")

    private data class ParsedUpdateInventoryItem(
        val transactionId: UUID,
        val itemId: UUID,
        val parentId: UUID,
        val callbackId: Long,
        val creatorId: UUID,
        val ownerId: UUID,
        val groupId: UUID,
        val baseMask: Long,
        val ownerMask: Long,
        val groupMask: Long,
        val everyoneMask: Long,
        val nextOwnerMask: Long,
        val groupOwned: Boolean,
        val assetType: Int,
        val invType: Int,
        val flags: Int,
        val saleType: Int,
        val salePrice: Int,
        val name: String,
        val description: String,
        val creationDate: Int,
    )

    private fun parseUpdateInventoryItem(body: ByteArray): ParsedUpdateInventoryItem {
        val r = WireReader(body)
        r.uuid() // agentId
        r.uuid() // sessionId
        val txId = r.uuid()
        r.u8() // count
        val itemId = r.uuid()
        val parentId = r.uuid()
        val callbackId = r.u32()
        val creator = r.uuid()
        val owner = r.uuid()
        val group = r.uuid()
        val baseMask = r.u32()
        val ownerMask = r.u32()
        val groupMask = r.u32()
        val everyoneMask = r.u32()
        val nextOwnerMask = r.u32()
        val groupOwned = r.bool()
        r.uuid() // transactionId in InventoryData
        val assetType = r.u8()
        val invType = r.u8()
        val flags = r.u32().toInt()
        val saleType = r.u8()
        val salePrice = r.s32()
        val name = r.str1()
        val desc = r.str1()
        val creationDate = r.s32()
        return ParsedUpdateInventoryItem(
            transactionId = txId,
            itemId = itemId,
            parentId = parentId,
            callbackId = callbackId,
            creatorId = creator,
            ownerId = owner,
            groupId = group,
            baseMask = baseMask,
            ownerMask = ownerMask,
            groupMask = groupMask,
            everyoneMask = everyoneMask,
            nextOwnerMask = nextOwnerMask,
            groupOwned = groupOwned,
            assetType = assetType,
            invType = invType,
            flags = flags,
            saleType = saleType,
            salePrice = salePrice,
            name = name,
            description = desc,
            creationDate = creationDate,
        )
    }

    private fun buildLogin(sim: FakeSim, secureSessionId: UUID = UUID.randomUUID()): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = secureSessionId.toString(),
        circuitCode = 77042,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Test",
        lastName = "Resident",
        regionX = sim.gridX * 256,
        regionY = sim.gridY * 256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, Messages.NULL_UUID, "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, 1),
            InventoryFolder(bodyPartsId, rootId, "Body Parts", 13, 1),
            InventoryFolder(customSubfolderId, rootId, "Custom Outfits", -1, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun injectWornWearable(sim: FakeSim, type: WearableType, itemId: UUID, assetId: UUID) {
        sim.inject(
            Outgoing(
                Msg.AgentWearablesUpdate,
                WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .u32(1L)
                    .u8(1)
                    .uuid(itemId)
                    .uuid(assetId)
                    .u8(type.code)
                    .toByteArray(),
                true,
            ),
        )
    }

    private fun launchUdpUploadResponder(sim: FakeSim, scope: CoroutineScope, secureId: UUID) = scope.launch {
        val reqBody = sim.awaitPacket(Msg.AssetUploadRequest)
        val r = WireReader(reqBody)
        val txId = r.uuid()
        val assetType = r.u8()
        val derived = UdpAssetUploader.deriveAssetId(txId, secureId)
        val reply = WireWriter().uuid(derived).u8(assetType).bool(true).toByteArray()
        sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
        val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem)
        sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updateBody, derived))
    }

    private fun llsdItemMap(
        itemId: UUID,
        parentId: UUID,
        name: String,
        assetType: Int,
        assetId: UUID,
        wearableType: WearableType,
        ownerId: UUID,
        description: String,
        baseMask: Long,
        ownerMask: Long,
        groupMask: Long = 0x2000L,
        everyoneMask: Long = 0L,
        nextOwnerMask: Long = 0x82000L,
        saleType: Int = 2,
        salePrice: Int = 250,
        creationDate: Int = 1_700_123_456,
    ): Map<String, Any?> = mapOf(
        "item_id" to itemId,
        "parent_id" to parentId,
        "name" to name,
        "type" to assetType,
        "inv_type" to 18,
        "desc" to description,
        "asset_id" to assetId,
        "flags" to wearableType.code,
        "created_at" to creationDate,
        "permissions" to mapOf(
            "creator_id" to creatorId,
            "owner_id" to ownerId,
            "last_owner_id" to creatorId,
            "group_id" to groupId,
            "is_owner_group" to false,
            "base_mask" to baseMask.toInt(),
            "owner_mask" to ownerMask.toInt(),
            "group_mask" to groupMask.toInt(),
            "everyone_mask" to everyoneMask.toInt(),
            "next_owner_mask" to nextOwnerMask.toInt(),
        ),
        "sale_info" to mapOf(
            "sale_type" to saleType,
            "sale_price" to salePrice,
        ),
    )

    @Test
    fun canModifyChecksFailClosedWhenWornItemUnloadedAndUpdateAfterFetchWornWearable() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val fetchCalls = AtomicInteger(0)
            val shapeWearable = LLWearable.createDefault(WearableType.SHAPE, "Authoritative Shape")
            val noModShirtWearable = LLWearable(
                version = 22,
                name = "Locked Shirt",
                typeCode = WearableType.SHIRT.code,
                permissions = WearablePermissions(
                    baseMask = WearablePermissions.PERM_COPY,
                    ownerMask = WearablePermissions.PERM_COPY,
                ),
            )
            val noModMask = WearablePermissions.PERM_COPY or WearablePermissions.PERM_TRANSFER

            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                    url.contains("bodypart_id=$shapeAssetId") -> HttpResponse(200, shapeWearable.serializeBytes())
                    url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, noModShirtWearable.serializeBytes())
                    else -> HttpResponse(404, ByteArray(0))
                }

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
                        Llsd.toXml(
                            mapOf(
                                "FetchInventory2" to "http://sim.test/fetch-inv2",
                                "ViewerAsset" to "http://sim.test/viewer-asset",
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/fetch-inv2" -> {
                        fetchCalls.incrementAndGet()
                        val req = Llsd.parseXml(body) as? Map<*, *>
                        val reqItems = (req?.get("items") as? List<*>)
                            ?.mapNotNull { (it as? Map<*, *>)?.get("item_id") as? UUID }
                            .orEmpty()
                        val items = buildList {
                            if (shapeItemId in reqItems) {
                                add(
                                    llsdItemMap(
                                        itemId = shapeItemId,
                                        parentId = customSubfolderId,
                                        name = "Authoritative Shape",
                                        assetType = 13,
                                        assetId = shapeAssetId,
                                        wearableType = WearableType.SHAPE,
                                        ownerId = sim.agent,
                                        description = "My real shape",
                                        baseMask = InventoryItem.PERM_ALL,
                                        ownerMask = InventoryItem.PERM_ALL,
                                    ),
                                )
                            }
                            if (shirtItemId in reqItems) {
                                add(
                                    llsdItemMap(
                                        itemId = shirtItemId,
                                        parentId = customSubfolderId,
                                        name = "Locked Shirt",
                                        assetType = 5,
                                        assetId = shirtAssetId,
                                        wearableType = WearableType.SHIRT,
                                        ownerId = sim.agent,
                                        description = "No-modify shirt",
                                        baseMask = noModMask,
                                        ownerMask = noModMask,
                                    ),
                                )
                            }
                        }
                        HttpResponse(200, Llsd.toXml(mapOf("items" to items)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }

                // Inject both a worn shape and a worn shirt without loading their inventory folders.
                sim.inject(
                    Outgoing(
                        Msg.AgentWearablesUpdate,
                        WireWriter()
                            .uuid(sim.agent)
                            .uuid(UUID.randomUUID())
                            .u32(1L)
                            .u8(2)
                            .uuid(shapeItemId)
                            .uuid(shapeAssetId)
                            .u8(WearableType.SHAPE.code)
                            .uuid(shirtItemId)
                            .uuid(shirtAssetId)
                            .u8(WearableType.SHIRT.code)
                            .toByteArray(),
                        true,
                    ),
                )
                val _ = session.wornWearables.awaitStateValue(what = "worn SHAPE") { it[WearableType.SHAPE]?.firstOrNull() }
                val _ = session.wornWearables.awaitStateValue(what = "worn SHIRT") { it[WearableType.SHIRT]?.firstOrNull() }

                // Fail closed while unloaded — zero FetchInventory2 calls during AgentWearablesUpdate.
                assertEquals(0, fetchCalls.get())
                assertNull(session.wornShapeItem())
                assertNull(session.wornShapeInventoryItem())
                assertFalse(session.canModifyWearable(WearableType.SHAPE))
                assertFalse(session.canModifyWearable(WearableType.SHIRT))
                assertFalse(session.canModifyWornShape())
                assertFalse(session.canModifyWornShape(session.inventory.value))
                assertFalse(session.canSaveWearableInPlace(WearableType.SHAPE))
                assertFalse(session.canSaveWearableInPlace(WearableType.SHIRT))

                // fetchWornWearable resolves the authoritative modifiable shape into _inventory.
                val loadedShape = session.fetchWornWearable(WearableType.SHAPE)
                assertNotNull(loadedShape)
                assertEquals(1, fetchCalls.get())
                assertNotNull(session.inventory.value.findItem(shapeItemId))
                assertTrue(session.canModifyWearable(WearableType.SHAPE))
                assertTrue(session.canModifyWornShape())
                assertTrue(session.canModifyWornShape(session.inventory.value))
                assertTrue(session.canSaveWearableInPlace(WearableType.SHAPE))

                // fetchWornWearable resolves the authoritative no-modify shirt and keeps in-place save disabled.
                val loadedShirt = session.fetchWornWearable(WearableType.SHIRT)
                assertNotNull(loadedShirt)
                assertEquals(2, fetchCalls.get())
                assertNotNull(session.inventory.value.findItem(shirtItemId))
                assertFalse(session.canModifyWearable(WearableType.SHIRT))
                assertFalse(session.canSaveWearableInPlace(WearableType.SHIRT))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun allThreeSavePathsResolveUnloadedItemsAndPreserveMetadataInUpdateInventoryItem() = runBlocking {
        val modOwnerMask = WearablePermissions.PERM_MODIFY or WearablePermissions.PERM_COPY or WearablePermissions.PERM_MOVE
        val modBaseMask = modOwnerMask or WearablePermissions.PERM_TRANSFER
        val groupMask = WearablePermissions.PERM_TRANSFER
        val everyoneMask = WearablePermissions.PERM_COPY
        val nextOwnerMask = WearablePermissions.PERM_COPY
        val expectedSaleType = 2
        val expectedSalePrice = 375
        val expectedCreationDate = 1_701_234_567

        suspend fun runCase(mode: String) {
            FakeSim().use { sim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val secureId = UUID.randomUUID()
                val fetchCalls = AtomicInteger(0)
                val isClothing = mode == "saveWearableInPlace"
                val targetItemId = if (isClothing) shirtItemId else shapeItemId
                val targetAssetId = if (isClothing) shirtAssetId else shapeAssetId
                val targetType = if (isClothing) WearableType.SHIRT else WearableType.SHAPE
                val targetAssetType = if (isClothing) 5 else 13
                val expectedDesc = "Preserved $mode description"
                val expectedName = "Preserved $mode Wearable"

                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                        url.contains("bodypart_id=$shapeAssetId") -> HttpResponse(
                            200,
                            LLWearable.createDefault(WearableType.SHAPE, expectedName).serializeBytes(),
                        )

                        else -> HttpResponse(404, ByteArray(0))
                    }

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
                            Llsd.toXml(
                                mapOf(
                                    "FetchInventory2" to "http://sim.test/fetch-inv2",
                                    "ViewerAsset" to "http://sim.test/viewer-asset",
                                ),
                            ).toByteArray(),
                        )

                        "http://sim.test/fetch-inv2" -> {
                            fetchCalls.incrementAndGet()
                            HttpResponse(
                                200,
                                Llsd.toXml(
                                    mapOf(
                                        "items" to listOf(
                                            llsdItemMap(
                                                itemId = targetItemId,
                                                parentId = customSubfolderId,
                                                name = expectedName,
                                                assetType = targetAssetType,
                                                assetId = targetAssetId,
                                                wearableType = targetType,
                                                ownerId = sim.agent,
                                                description = expectedDesc,
                                                baseMask = modBaseMask,
                                                ownerMask = modOwnerMask,
                                                groupMask = groupMask,
                                                everyoneMask = everyoneMask,
                                                nextOwnerMask = nextOwnerMask,
                                                saleType = expectedSaleType,
                                                salePrice = expectedSalePrice,
                                                creationDate = expectedCreationDate,
                                            ),
                                        ),
                                    ),
                                ).toByteArray(),
                            )
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                try {
                    session.connect(buildLogin(sim, secureId))
                    val _ = session.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }
                    injectWornWearable(sim, targetType, targetItemId, targetAssetId)
                    val _ = session.wornWearables.awaitStateValue(what = "worn $targetType") { it[targetType]?.firstOrNull() }
                    assertNull("Item must start unloaded for $mode", session.inventory.value.findItem(targetItemId))

                    val responder = launchUdpUploadResponder(sim, scope, secureId)
                    when (mode) {
                        "saveAndSyncShape" -> {
                            val ok = session.saveAndSyncShape(VisualParams.defaultParams(), saveAsNew = false)
                            assertTrue("saveAndSyncShape must succeed after fetching unloaded item", ok)
                        }

                        "saveWornShape" -> {
                            val res = session.saveWornShape(VisualParams.defaultParams())
                            assertTrue("saveWornShape must succeed after fetching unloaded item: $res", res is ShapeSaveResult.Success)
                        }

                        "saveWearableInPlace" -> {
                            val edited = LLWearable.createDefault(WearableType.SHIRT, expectedName)
                            val newAsset = session.saveWearableInPlace(WearableType.SHIRT, edited)
                            assertNotNull(newAsset)
                        }
                    }
                    responder.join()

                    assertEquals("Expected FetchInventory2 call for $mode", 1, fetchCalls.get())
                    val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                    val parsed = parseUpdateInventoryItem(updateBody)
                    assertEquals("$mode: itemId", targetItemId, parsed.itemId)
                    assertEquals("$mode: parentId must not be reparented to root", customSubfolderId, parsed.parentId)
                    assertEquals("$mode: description", expectedDesc, parsed.description)
                    assertEquals("$mode: creatorId", creatorId, parsed.creatorId)
                    assertEquals("$mode: ownerId", sim.agent, parsed.ownerId)
                    assertEquals("$mode: groupId", groupId, parsed.groupId)
                    assertEquals("$mode: baseMask", modBaseMask, parsed.baseMask)
                    assertEquals("$mode: ownerMask", modOwnerMask, parsed.ownerMask)
                    assertEquals("$mode: groupMask", groupMask, parsed.groupMask)
                    assertEquals("$mode: everyoneMask", everyoneMask, parsed.everyoneMask)
                    assertEquals("$mode: nextOwnerMask", nextOwnerMask, parsed.nextOwnerMask)
                    assertEquals("$mode: saleType", expectedSaleType, parsed.saleType)
                    assertEquals("$mode: salePrice", expectedSalePrice, parsed.salePrice)
                    assertEquals("$mode: creationDate", expectedCreationDate, parsed.creationDate)
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }

        runCase("saveAndSyncShape")
        runCase("saveWornShape")
        runCase("saveWearableInPlace")
    }

    @Test
    fun allThreeSavePathsAbortWithoutUploadWhenFetchedItemOrLoadedAssetIsNoModify() = runBlocking {
        val noModMask = WearablePermissions.PERM_COPY or WearablePermissions.PERM_TRANSFER

        suspend fun verifyNoModRejection(itemIsNoMod: Boolean) {
            FakeSim().use { sim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val itemMask = if (itemIsNoMod) noModMask else InventoryItem.PERM_ALL
                val assetPerms = if (itemIsNoMod) {
                    WearablePermissions()
                } else {
                    WearablePermissions(baseMask = noModMask, ownerMask = noModMask)
                }
                val shapeAsset = LLWearable(
                    version = 22,
                    name = "Locked Shape",
                    typeCode = WearableType.SHAPE.code,
                    permissions = assetPerms,
                )
                val shirtAsset = LLWearable(
                    version = 22,
                    name = "Locked Shirt",
                    typeCode = WearableType.SHIRT.code,
                    permissions = assetPerms,
                )

                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                        url.contains("bodypart_id=$shapeAssetId") -> HttpResponse(200, shapeAsset.serializeBytes())
                        else -> HttpResponse(404, ByteArray(0))
                    }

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
                            Llsd.toXml(
                                mapOf(
                                    "FetchInventory2" to "http://sim.test/fetch-inv2",
                                    "ViewerAsset" to "http://sim.test/viewer-asset",
                                ),
                            ).toByteArray(),
                        )

                        "http://sim.test/fetch-inv2" -> {
                            val req = Llsd.parseXml(body) as? Map<*, *>
                            val reqItems = (req?.get("items") as? List<*>)
                                ?.mapNotNull { (it as? Map<*, *>)?.get("item_id") as? UUID }
                                .orEmpty()
                            val items = buildList {
                                if (shapeItemId in reqItems) {
                                    add(
                                        llsdItemMap(
                                            itemId = shapeItemId,
                                            parentId = customSubfolderId,
                                            name = "Locked Shape",
                                            assetType = 13,
                                            assetId = shapeAssetId,
                                            wearableType = WearableType.SHAPE,
                                            ownerId = sim.agent,
                                            description = "Locked",
                                            baseMask = itemMask,
                                            ownerMask = itemMask,
                                        ),
                                    )
                                }
                                if (shirtItemId in reqItems) {
                                    add(
                                        llsdItemMap(
                                            itemId = shirtItemId,
                                            parentId = customSubfolderId,
                                            name = "Locked Shirt",
                                            assetType = 5,
                                            assetId = shirtAssetId,
                                            wearableType = WearableType.SHIRT,
                                            ownerId = sim.agent,
                                            description = "Locked",
                                            baseMask = itemMask,
                                            ownerMask = itemMask,
                                        ),
                                    )
                                }
                            }
                            HttpResponse(200, Llsd.toXml(mapOf("items" to items)).toByteArray())
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                try {
                    session.connect(buildLogin(sim))
                    val _ = session.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }
                    sim.inject(
                        Outgoing(
                            Msg.AgentWearablesUpdate,
                            WireWriter()
                                .uuid(sim.agent)
                                .uuid(UUID.randomUUID())
                                .u32(1L)
                                .u8(2)
                                .uuid(shapeItemId)
                                .uuid(shapeAssetId)
                                .u8(WearableType.SHAPE.code)
                                .uuid(shirtItemId)
                                .uuid(shirtAssetId)
                                .u8(WearableType.SHIRT.code)
                                .toByteArray(),
                            true,
                        ),
                    )
                    val _ = session.wornWearables.awaitStateValue(what = "worn SHAPE") { it[WearableType.SHAPE]?.firstOrNull() }
                    val _ = session.wornWearables.awaitStateValue(what = "worn SHIRT") { it[WearableType.SHIRT]?.firstOrNull() }

                    // 1. saveAndSyncShape rejects
                    val syncOk = session.saveAndSyncShape(VisualParams.defaultParams(), saveAsNew = false)
                    assertFalse("saveAndSyncShape must reject no-modify (itemIsNoMod=$itemIsNoMod)", syncOk)
                    val failed = session.appearanceSyncState.value as? AppearanceSyncState.Failed
                    assertNotNull(failed)
                    assertTrue(failed!!.requiresSaveAsNew)

                    // 2. saveWornShape rejects
                    val shapeRes = session.saveWornShape(VisualParams.defaultParams())
                    assertTrue("saveWornShape must return NotModifiable (itemIsNoMod=$itemIsNoMod), got $shapeRes", shapeRes is ShapeSaveResult.NotModifiable)

                    // 3. saveWearableInPlace rejects
                    try {
                        session.saveWearableInPlace(WearableType.SHIRT, shirtAsset)
                        fail("saveWearableInPlace must reject no-modify (itemIsNoMod=$itemIsNoMod)")
                    } catch (e: IllegalStateException) {
                        assertTrue(e.message.orEmpty().contains("no-modify", ignoreCase = true))
                    }

                    // Zero UDP asset uploads and zero UpdateInventoryItem packets.
                    assertFalse("Must never send AssetUploadRequest", sim.packets.any { it.first == Msg.AssetUploadRequest })
                    assertFalse("Must never send UpdateInventoryItem", sim.packets.any { it.first == Msg.UpdateInventoryItem })
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }

        verifyNoModRejection(itemIsNoMod = true)
        verifyNoModRejection(itemIsNoMod = false)
    }

    @Test
    fun allThreeSavePathsFailClosedWithoutSyntheticItemWhenFetchFailsAndPreserveSaveAsNew() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val secureId = UUID.randomUUID()
            val newItemId = UUID.randomUUID()
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                    url.contains("bodypart_id=$shapeAssetId") -> HttpResponse(
                        200,
                        LLWearable.createDefault(WearableType.SHAPE, "Existing Shape").serializeBytes(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }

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
                        Llsd.toXml(
                            mapOf(
                                "FetchInventory2" to "http://sim.test/fetch-inv2-fail",
                                "FetchInventoryDescendents2" to "http://sim.test/inv",
                                "ViewerAsset" to "http://sim.test/viewer-asset",
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/fetch-inv2-fail" -> HttpResponse(500, ByteArray(0))

                    "http://sim.test/inv" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to cofId,
                                        "version" to 1,
                                        "categories" to emptyList<Any>(),
                                        "items" to emptyList<Any>(),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, secureId))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }
                injectWornWearable(sim, WearableType.SHAPE, shapeItemId, shapeAssetId)
                val _ = session.wornWearables.awaitStateValue(what = "worn SHAPE") { it[WearableType.SHAPE]?.firstOrNull() }

                // 1. saveAndSyncShape(saveAsNew = false) fails closed with requiresSaveAsNew = true
                val syncOk = session.saveAndSyncShape(VisualParams.defaultParams(), saveAsNew = false)
                assertFalse(syncOk)
                val failed = session.appearanceSyncState.value as? AppearanceSyncState.Failed
                assertNotNull(failed)
                assertTrue("Failed state must recommend Save as New Shape", failed!!.requiresSaveAsNew)

                // 2. saveWornShape returns ShapeSaveResult.Error
                val shapeRes = session.saveWornShape(VisualParams.defaultParams())
                assertTrue("Expected ShapeSaveResult.Error, got $shapeRes", shapeRes is ShapeSaveResult.Error)

                // 3. saveWearableInPlace throws actionable IllegalStateException
                try {
                    session.saveWearableInPlace(WearableType.SHAPE, LLWearable.createDefault(WearableType.SHAPE, "Unloaded"))
                    fail("Expected saveWearableInPlace to fail closed when item cannot be fetched")
                } catch (e: IllegalStateException) {
                    assertTrue(
                        "Error message should recommend Save As Copy: ${e.message}",
                        e.message.orEmpty().contains("Save As Copy", ignoreCase = true),
                    )
                }

                // Zero UDP asset uploads and zero UpdateInventoryItem packets.
                assertFalse(sim.packets.any { it.first == Msg.AssetUploadRequest })
                assertFalse(sim.packets.any { it.first == Msg.UpdateInventoryItem })
                assertNull(session.inventory.value.findItem(shapeItemId))

                // 4. Save as New Shape still works even when the original worn item could not be fetched!
                val copyResponder = scope.launch {
                    val createBody = sim.awaitPacket(Msg.CreateInventoryItem)
                    val created = parseCreateInventoryItem(createBody)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = created.transactionId,
                            callbackId = created.callbackId,
                            item = InventoryItem(
                                id = newItemId,
                                parentId = created.folderId,
                                name = created.name,
                                assetType = created.assetType,
                                invType = created.invType,
                                description = created.description,
                                assetId = Messages.NULL_UUID,
                                flags = created.wearableType,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                                nextOwnerMask = created.nextOwnerMask,
                            ),
                        ),
                    )
                    val uploadBody = sim.awaitPacket(Msg.AssetUploadRequest)
                    val ur = WireReader(uploadBody)
                    val txId = ur.uuid()
                    val assetType = ur.u8()
                    val derivedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                    sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(derivedAsset).u8(assetType).bool(true).toByteArray(), true))
                    val updBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                    val upd = parseUpdateInventoryItem(updBody)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = upd.transactionId,
                            callbackId = upd.callbackId,
                            item = InventoryItem(
                                id = upd.itemId,
                                parentId = upd.parentId,
                                name = upd.name,
                                assetType = upd.assetType,
                                invType = upd.invType,
                                description = upd.description,
                                assetId = derivedAsset,
                                flags = upd.flags,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                    val linkBody = sim.awaitPacket(Msg.LinkInventoryItem)
                    val lr = WireReader(linkBody)
                    lr.uuid() // agentId
                    lr.uuid() // sessionId
                    val linkCb = lr.u32()
                    val linkFolder = lr.uuid()
                    val linkTx = lr.uuid()
                    val linkTarget = lr.uuid()
                    val linkAssetType = lr.u8()
                    val linkInvType = lr.u8()
                    val linkName = lr.str1()
                    val linkDesc = lr.str1()
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = linkTx,
                            callbackId = linkCb,
                            item = InventoryItem(
                                id = UUID.randomUUID(),
                                parentId = linkFolder,
                                name = linkName,
                                assetType = linkAssetType,
                                invType = linkInvType,
                                description = linkDesc,
                                assetId = linkTarget,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                }
                val saveAsNewOk = session.saveAndSyncShape(
                    visualParams = VisualParams.defaultParams(),
                    saveAsNew = true,
                    newShapeName = "Recovered Shape",
                )
                copyResponder.join()
                assertTrue("Save as New Shape must still succeed when worn item fetch fails", saveAsNewOk)
                assertEquals(newItemId, session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()?.itemId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun resolveAuthoritativeWornItemFollowsLinksViaEnsureLinkTargetsLoaded() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val secureId = UUID.randomUUID()
            val linkItemId = UUID.fromString("50000000-0000-4000-8000-000000000001")
            val fetchedIds = CopyOnWriteArrayList<UUID>()

            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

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
                        Llsd.toXml(mapOf("FetchInventory2" to "http://sim.test/fetch-inv2")).toByteArray(),
                    )

                    "http://sim.test/fetch-inv2" -> {
                        val req = Llsd.parseXml(body) as? Map<*, *>
                        val reqItems = (req?.get("items") as? List<*>)
                            ?.mapNotNull { (it as? Map<*, *>)?.get("item_id") as? UUID }
                            .orEmpty()
                        fetchedIds.addAll(reqItems)
                        val items = buildList {
                            if (linkItemId in reqItems) {
                                add(
                                    mapOf(
                                        "item_id" to linkItemId,
                                        "parent_id" to cofId,
                                        "name" to "Linked Shirt",
                                        "type" to 24, // AT_LINK
                                        "inv_type" to 18,
                                        "desc" to "",
                                        "asset_id" to shirtItemId,
                                        "flags" to WearableType.SHIRT.code,
                                        "permissions" to mapOf(
                                            "creator_id" to sim.agent,
                                            "owner_id" to sim.agent,
                                            "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                            "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                        ),
                                    ),
                                )
                            }
                            if (shirtItemId in reqItems) {
                                add(
                                    llsdItemMap(
                                        itemId = shirtItemId,
                                        parentId = customSubfolderId,
                                        name = "Target Shirt",
                                        assetType = 5,
                                        assetId = shirtAssetId,
                                        wearableType = WearableType.SHIRT,
                                        ownerId = sim.agent,
                                        description = "Real target shirt",
                                        baseMask = InventoryItem.PERM_ALL,
                                        ownerMask = InventoryItem.PERM_ALL,
                                    ),
                                )
                            }
                        }
                        HttpResponse(200, Llsd.toXml(mapOf("items" to items)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, secureId))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }
                injectWornWearable(sim, WearableType.SHIRT, linkItemId, shirtAssetId)
                val _ = session.wornWearables.awaitStateValue(what = "worn SHIRT") { it[WearableType.SHIRT]?.firstOrNull() }

                assertFalse(session.canModifyWearable(WearableType.SHIRT))
                val responder = launchUdpUploadResponder(sim, scope, secureId)
                val newAsset = session.saveWearableInPlace(
                    WearableType.SHIRT,
                    LLWearable.createDefault(WearableType.SHIRT, "Target Shirt"),
                )
                responder.join()
                assertNotNull(newAsset)
                assertTrue("Must fetch link item first", linkItemId in fetchedIds)
                assertTrue("Must fetch link target via ensureLinkTargetsLoaded", shirtItemId in fetchedIds)

                val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                val parsed = parseUpdateInventoryItem(updateBody)
                assertEquals("UpdateInventoryItem must target the resolved real item", shirtItemId, parsed.itemId)
                assertEquals("UpdateInventoryItem must preserve target parentId", customSubfolderId, parsed.parentId)
                assertEquals("Real target shirt", parsed.description)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
