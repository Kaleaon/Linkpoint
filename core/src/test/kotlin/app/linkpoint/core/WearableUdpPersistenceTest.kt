package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.ShapeSaveResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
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
import app.linkpoint.core.scene.WearableSaleInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * End-to-end tests for the unified wearable UDP persistence pipeline:
 * `CreateInventoryItem` -> `AssetUploadRequest` -> `UpdateInventoryItem` ->
 * `UpdateCreateInventoryItem` / `BulkUpdateInventory` (or bounded folder-refresh fallback) ->
 * COF link sync -> appearance bake.
 */
class WearableUdpPersistenceTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val bodyPartsId = UUID.fromString("00000000-0000-4000-8000-000000000013")
    private val clothingId = UUID.fromString("00000000-0000-4000-8000-000000000005")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")

    private val shapeItemId = UUID.fromString("11111111-1111-4000-8000-000000000001")
    private val shapeAssetId = UUID.fromString("22222222-2222-4000-8000-000000000001")
    private val shirtItemId = UUID.fromString("11111111-1111-4000-8000-000000000004")
    private val shirtAssetId = UUID.fromString("22222222-2222-4000-8000-000000000004")

    private fun buildLogin(
        sim: FakeSim,
        secureSessionId: UUID = UUID.randomUUID(),
        includeCof: Boolean = true,
    ): LoginResult {
        val skeleton = buildList {
            add(InventoryFolder(rootId, Messages.NULL_UUID, "My Inventory", 8, 1))
            add(InventoryFolder(bodyPartsId, rootId, "Body Parts", 13, 1))
            add(InventoryFolder(clothingId, rootId, "Clothing", 5, 1))
            if (includeCof) {
                add(InventoryFolder(cofId, rootId, "Current Outfit", 46, 1))
            }
        }
        return LoginResult(
            agentId = sim.agent.toString(),
            sessionId = UUID.randomUUID().toString(),
            secureSessionId = secureSessionId.toString(),
            circuitCode = 202,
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
            inventorySkeleton = skeleton,
            mfaHash = null,
            raw = emptyMap(),
        )
    }

    private fun injectWornWearables(sim: FakeSim, vararg wearables: WornWearable) {
        val writer = WireWriter()
            .uuid(sim.agent)
            .uuid(UUID.randomUUID())
            .u32(1L)
            .u8(wearables.size)
        for (w in wearables) {
            writer.uuid(w.itemId).uuid(w.assetId).u8(w.wearableType.code)
        }
        sim.inject(Outgoing(Msg.AgentWearablesUpdate, writer.toByteArray(), true))
    }

    private fun makeRestrictedWearable(type: WearableType, name: String): LLWearable = LLWearable(
        version = 22,
        name = name,
        typeCode = type.code,
        permissions = WearablePermissions(
            baseMask = InventoryItem.PERM_COPY,
            ownerMask = InventoryItem.PERM_COPY,
            groupMask = InventoryItem.PERM_COPY,
            everyoneMask = InventoryItem.PERM_COPY,
            nextOwnerMask = InventoryItem.PERM_COPY,
            creatorId = UUID.fromString("aaaaaaaa-aaaa-4000-8000-0000000000aa"),
            ownerId = UUID.fromString("bbbbbbbb-bbbb-4000-8000-0000000000bb"),
            lastOwnerId = UUID.fromString("cccccccc-cccc-4000-8000-0000000000cc"),
            groupId = UUID.fromString("dddddddd-dddd-4000-8000-0000000000dd"),
        ),
        saleInfo = WearableSaleInfo(saleType = "copy", salePrice = 250),
        parameters = linkedMapOf(33 to 0.72f, 110 to 0.35f),
    )

    private fun itemToLlsd(item: InventoryItem): Map<String, Any> = mapOf(
        "item_id" to item.id,
        "parent_id" to item.parentId,
        "name" to item.name,
        "type" to item.assetType,
        "inv_type" to item.invType,
        "flags" to item.flags,
        "desc" to item.description,
        "asset_id" to (item.assetId ?: Messages.NULL_UUID),
        "permissions" to mapOf(
            "base_mask" to item.baseMask.toInt(),
            "owner_mask" to item.ownerMask.toInt(),
            "group_mask" to item.groupMask.toInt(),
            "everyone_mask" to item.everyoneMask.toInt(),
            "next_owner_mask" to item.nextOwnerMask.toInt(),
            "creator_id" to item.creatorId,
            "owner_id" to item.ownerId,
        ),
    )

    private fun buildHttp(
        folderItems: () -> Map<UUID, List<InventoryItem>>,
        viewerAssets: (String) -> HttpResponse = { HttpResponse(404, ByteArray(0)) },
        onBakePost: () -> Unit = {},
        onNewFilePost: () -> Unit = {},
        onViewerAssetGet: (String) -> Unit = {},
        onFolderFetch: (UUID) -> Unit = {},
    ): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
            if (url.startsWith("http://sim.test/viewer-asset")) {
                onViewerAssetGet(url)
                return viewerAssets(url)
            }
            return HttpResponse(404, ByteArray(0))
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
                        "FetchInventoryDescendents2" to "http://sim.test/fetch",
                        "ViewerAsset" to "http://sim.test/viewer-asset",
                        "NewFileAgentInventory" to "http://sim.test/new-file",
                        "UpdateAvatarAppearance" to "http://sim.test/bake",
                    ),
                ).toByteArray(),
            )

            "http://sim.test/fetch" -> {
                val req = Llsd.parseXml(body) as Map<*, *>
                val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                val items = folderItems()[folderId].orEmpty().map(::itemToLlsd)
                onFolderFetch(folderId)
                HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to folderId,
                                    "version" to 1,
                                    "categories" to emptyList<Any>(),
                                    "items" to items,
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )
            }

            "http://sim.test/new-file" -> {
                onNewFilePost()
                HttpResponse(500, ByteArray(0))
            }

            "http://sim.test/bake" -> {
                onBakePost()
                HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
            }

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    private suspend fun receiveUploadedPayload(
        sim: FakeSim,
        uploadBody: ByteArray,
        secureSessionId: UUID,
        xferId: Long,
    ): Pair<UUID, ByteArray> {
        val rr = WireReader(uploadBody)
        val txId = rr.uuid()
        val assetType = rr.u8()
        rr.bool()
        rr.bool()
        val inline = rr.bin2()
        val derived = UdpAssetUploader.deriveAssetId(txId, secureSessionId)
        val payload = if (inline.isNotEmpty()) {
            inline
        } else {
            sim.inject(
                Messages.requestXfer(
                    xferId = xferId,
                    filename = "",
                    filePath = 0,
                    deleteOnCompletion = false,
                    useBigPackets = true,
                    vFileId = derived,
                    vFileType = assetType,
                ),
            )
            val assembled = java.io.ByteArrayOutputStream()
            var nextPktIndex = 0
            var expectedPacketNum = 0L
            while (true) {
                val pkt = sim.awaitState(what = "SendXferPacket $nextPktIndex") { f ->
                    f.packets.filter { it.first == Msg.SendXferPacket }.getOrNull(nextPktIndex)
                }
                nextPktIndex++
                val pr = WireReader(pkt.second)
                val rxXferId = pr.u64()
                val rawPacketNum = pr.u32()
                val chunk = pr.bin2()
                if (rxXferId != xferId) continue
                val isEof = (rawPacketNum and 0x8000_0000L) != 0L
                val seq = rawPacketNum and 0x7FFF_FFFFL
                sim.inject(Messages.confirmXferPacket(xferId, seq))
                if (seq == expectedPacketNum) {
                    if (seq == 0L && chunk.size >= 4) {
                        assembled.write(chunk, 4, chunk.size - 4)
                    } else {
                        assembled.write(chunk)
                    }
                    expectedPacketNum++
                    if (isEof) break
                }
            }
            assembled.toByteArray()
        }
        sim.inject(
            Outgoing(
                Msg.AssetUploadComplete,
                WireWriter().uuid(derived).u8(assetType).bool(true).toByteArray(),
                true,
            ),
        )
        return derived to payload
    }

    @Test
    fun saveWearableAsCopyAndPublicUploadUseUnifiedUdpOrderForBodyPartAndClothingWithZeroNewFileCalls() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val newFileCalls = AtomicInteger(0)
            val events = CopyOnWriteArrayList<String>()
            val bakeSignal = TestSignal()
            val secureId = UUID.randomUUID()
            val newShirtItemId = UUID.randomUUID()
            val newEyesItemId = UUID.randomUUID()
            val baseItems = mapOf(
                clothingId to listOf(
                    InventoryItem(
                        id = shirtItemId,
                        parentId = clothingId,
                        name = "Starter Shirt",
                        assetType = 5,
                        invType = 18,
                        description = "",
                        assetId = shirtAssetId,
                        flags = WearableType.SHIRT.code,
                        baseMask = InventoryItem.PERM_ALL,
                        ownerMask = InventoryItem.PERM_ALL,
                    ),
                ),
            )
            val http = buildHttp(
                folderItems = { baseItems },
                onBakePost = {
                    events += "UpdateAvatarAppearance"
                    bakeSignal.signal()
                },
                onNewFilePost = { newFileCalls.incrementAndGet() },
            )
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                appearanceBakeDebounceMs = 15L,
            )
            try {
                session.connect(buildLogin(sim, secureId))
                val _ = session.capabilities.awaitStateValue(what = "UpdateAvatarAppearance cap") { it["UpdateAvatarAppearance"] }
                session.fetchInventoryFolder(clothingId)
                injectWornWearables(sim, WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Starter Shirt"))
                val _ = session.wornWearables.awaitStateValue(what = "worn shirt") { it[WearableType.SHIRT]?.firstOrNull()?.itemId }
                events.clear()
                sim.packets.clear()
                sim.received.clear()

                // 1. Clothing copy via saveWearableAsCopy -> CreateInventoryItem(assetType=5, invType=18, wearableType=4)
                var derivedShirtAsset: UUID? = null
                val shirtResponder = scope.launch {
                    val createPkt = sim.awaitState(what = "Msg.CreateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.CreateInventoryItem } }
                    events += "CreateInventoryItem"
                    val created = parseCreateInventoryItem(createPkt.second)
                    assertEquals(WearableType.SHIRT.code, created.wearableType)
                    assertEquals(5, created.assetType)
                    assertEquals(18, created.invType)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = created.transactionId,
                            callbackId = created.callbackId,
                            item = InventoryItem(
                                id = newShirtItemId,
                                parentId = created.folderId,
                                name = created.name,
                                assetType = created.assetType,
                                invType = created.invType,
                                description = created.description,
                                assetId = null,
                                flags = created.wearableType,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                    val uploadPkt = sim.awaitState(what = "Msg.AssetUploadRequest") { f -> f.packets.firstOrNull { it.first == Msg.AssetUploadRequest } }
                    events += "AssetUploadRequest"
                    val rr = WireReader(uploadPkt.second)
                    val txId = rr.uuid()
                    val assetType = rr.u8()
                    assertEquals(5, assetType)
                    val derived = UdpAssetUploader.deriveAssetId(txId, secureId)
                    derivedShirtAsset = derived
                    sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(derived).u8(assetType).bool(true).toByteArray(), true))
                    val updatePkt = sim.awaitState(what = "Msg.UpdateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.UpdateInventoryItem } }
                    events += "UpdateInventoryItem"
                    val upd = parseUpdateInventoryItem(updatePkt.second)
                    assertEquals(newShirtItemId, upd.itemId)
                    assertEquals(txId, upd.itemTransactionId)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = upd.headerTransactionId,
                            callbackId = upd.callbackId,
                            item = InventoryItem(
                                id = upd.itemId,
                                parentId = upd.parentId,
                                name = upd.name,
                                assetType = upd.assetType,
                                invType = upd.invType,
                                description = upd.description,
                                assetId = derived,
                                flags = upd.flags,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                }

                val savedShirt = session.saveWearableAsCopy(
                    wearableType = WearableType.SHIRT,
                    wearable = LLWearable.createDefault(WearableType.SHIRT, "Custom Shirt"),
                    newName = "Custom Shirt",
                    targetFolderId = clothingId,
                )
                shirtResponder.join()
                bakeSignal.awaitCondition(what = "UpdateAvatarAppearance") { "UpdateAvatarAppearance" in events }

                assertEquals(newShirtItemId, savedShirt.itemId)
                assertEquals(derivedShirtAsset, savedShirt.assetId)
                assertEquals(
                    listOf("CreateInventoryItem", "AssetUploadRequest", "UpdateInventoryItem", "UpdateAvatarAppearance"),
                    events,
                )
                assertTrue("COF link must be sent for saveWearableAsCopy", sim.received.any { it == Msg.LinkInventoryItem })
                assertEquals("NewFileAgentInventory must never be called", 0, newFileCalls.get())

                // 2. Public uploadWearableAsset for a body part (EYES) -> assetType=13, invType=18, wearableType=3, no COF/bake
                events.clear()
                sim.packets.clear()
                sim.received.clear()
                var derivedEyesAsset: UUID? = null
                val eyesResponder = scope.launch {
                    val createPkt = sim.awaitState(what = "Msg.CreateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.CreateInventoryItem } }
                    val created = parseCreateInventoryItem(createPkt.second)
                    assertEquals(WearableType.EYES.code, created.wearableType)
                    assertEquals(13, created.assetType)
                    assertEquals(18, created.invType)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = created.transactionId,
                            callbackId = created.callbackId,
                            item = InventoryItem(
                                id = newEyesItemId,
                                parentId = created.folderId,
                                name = created.name,
                                assetType = created.assetType,
                                invType = created.invType,
                                description = created.description,
                                assetId = null,
                                flags = created.wearableType,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                    val uploadPkt = sim.awaitState(what = "Msg.AssetUploadRequest") { f -> f.packets.firstOrNull { it.first == Msg.AssetUploadRequest } }
                    val rr = WireReader(uploadPkt.second)
                    val txId = rr.uuid()
                    val assetType = rr.u8()
                    assertEquals(13, assetType)
                    val derived = UdpAssetUploader.deriveAssetId(txId, secureId)
                    derivedEyesAsset = derived
                    sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(derived).u8(assetType).bool(true).toByteArray(), true))
                    val updatePkt = sim.awaitState(what = "Msg.UpdateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.UpdateInventoryItem } }
                    val upd = parseUpdateInventoryItem(updatePkt.second)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = upd.headerTransactionId,
                            callbackId = upd.callbackId,
                            item = InventoryItem(
                                id = upd.itemId,
                                parentId = upd.parentId,
                                name = upd.name,
                                assetType = upd.assetType,
                                invType = upd.invType,
                                description = upd.description,
                                assetId = derived,
                                flags = upd.flags,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                }

                val uploadedAssetId = session.uploadWearableAsset(
                    name = "Emerald Eyes",
                    wearable = LLWearable.createDefault(WearableType.EYES, "Emerald Eyes"),
                    targetFolderId = bodyPartsId,
                )
                eyesResponder.join()
                delay(80)

                assertEquals(derivedEyesAsset, uploadedAssetId)
                assertEquals(derivedEyesAsset, session.inventory.value.findItem(newEyesItemId)?.assetId)
                assertTrue("uploadWearableAsset must not link COF", sim.received.none { it == Msg.LinkInventoryItem })
                assertTrue("uploadWearableAsset must not trigger bake", events.none { it == "UpdateAvatarAppearance" })
                assertEquals("NewFileAgentInventory must never be called", 0, newFileCalls.get())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun bulkUpdateInventoryResolvesCreateAndUpdateByItemAssetFallback() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val secureId = UUID.randomUUID()
            val newItemId = UUID.randomUUID()
            val http = buildHttp(folderItems = { emptyMap() })
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                appearanceBakeDebounceMs = 15L,
            )
            try {
                session.connect(buildLogin(sim, secureId))
                val _ = session.capabilities.awaitStateValue(what = "UpdateAvatarAppearance cap") { it["UpdateAvatarAppearance"] }

                var derivedAsset: UUID? = null
                val responder = scope.launch {
                    val createPkt = sim.awaitState(what = "Msg.CreateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.CreateInventoryItem } }
                    val created = parseCreateInventoryItem(createPkt.second)
                    // Resolve CreateInventoryItem via BulkUpdateInventory (matching transactionId).
                    sim.inject(
                        encodeBulkUpdateInventory(
                            agentId = sim.agent,
                            transactionId = created.transactionId,
                            items = listOf(
                                InventoryItem(
                                    id = newItemId,
                                    parentId = created.folderId,
                                    name = created.name,
                                    assetType = created.assetType,
                                    invType = created.invType,
                                    description = created.description,
                                    assetId = null,
                                    flags = created.wearableType,
                                    creatorId = sim.agent,
                                    ownerId = sim.agent,
                                    baseMask = InventoryItem.PERM_ALL,
                                    ownerMask = InventoryItem.PERM_ALL,
                                ),
                            ),
                        ),
                    )
                    val uploadPkt = sim.awaitState(what = "Msg.AssetUploadRequest") { f -> f.packets.firstOrNull { it.first == Msg.AssetUploadRequest } }
                    val rr = WireReader(uploadPkt.second)
                    val txId = rr.uuid()
                    val assetType = rr.u8()
                    val derived = UdpAssetUploader.deriveAssetId(txId, secureId)
                    derivedAsset = derived
                    sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(derived).u8(assetType).bool(true).toByteArray(), true))
                    val updatePkt = sim.awaitState(what = "Msg.UpdateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.UpdateInventoryItem } }
                    val upd = parseUpdateInventoryItem(updatePkt.second)
                    // Resolve UpdateInventoryItem via BulkUpdateInventory with NULL transactionId (matching (item.id, assetId)).
                    sim.inject(
                        encodeBulkUpdateInventory(
                            agentId = sim.agent,
                            transactionId = Messages.NULL_UUID,
                            items = listOf(
                                InventoryItem(
                                    id = upd.itemId,
                                    parentId = upd.parentId,
                                    name = upd.name,
                                    assetType = upd.assetType,
                                    invType = upd.invType,
                                    description = upd.description,
                                    assetId = derived,
                                    flags = upd.flags,
                                    creatorId = sim.agent,
                                    ownerId = sim.agent,
                                    baseMask = InventoryItem.PERM_ALL,
                                    ownerMask = InventoryItem.PERM_ALL,
                                ),
                            ),
                        ),
                    )
                }

                val uploadedAssetId = session.uploadWearableAsset(
                    name = "Bulk Jacket",
                    wearable = LLWearable.createDefault(WearableType.JACKET, "Bulk Jacket"),
                    targetFolderId = clothingId,
                )
                responder.join()

                assertEquals(derivedAsset, uploadedAssetId)
                assertEquals(derivedAsset, session.inventory.value.findItem(newItemId)?.assetId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun folderRefreshFallbackResolvesCreateAndUpdateWhenLiveDeliveryDrops() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val secureId = UUID.randomUUID()
            val newItemId = UUID.randomUUID()
            val serverFolderItems = AtomicReference<List<InventoryItem>>(emptyList())
            val http = buildHttp(folderItems = { mapOf(clothingId to serverFolderItems.get()) })
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            ).apply {
                udpInventoryCreateTimeoutMs = 80L
                udpInventoryUpdateTimeoutMs = 80L
                udpInventoryFallbackPollAttempts = 3
                udpInventoryFallbackPollDelayMs = 20L
            }
            try {
                session.connect(buildLogin(sim, secureId))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                var derivedAsset: UUID? = null
                val responder = scope.launch {
                    // Drop UpdateCreateInventoryItem/BulkUpdateInventory for create, publish item to folder refresh.
                    val createPkt = sim.awaitState(what = "Msg.CreateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.CreateInventoryItem } }
                    val created = parseCreateInventoryItem(createPkt.second)
                    serverFolderItems.set(
                        listOf(
                            InventoryItem(
                                id = newItemId,
                                parentId = created.folderId,
                                name = created.name,
                                assetType = created.assetType,
                                invType = created.invType,
                                description = created.description,
                                assetId = null,
                                flags = created.wearableType,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                    // Respond to AssetUploadRequest, then drop UpdateInventoryItem ack and publish updated assetId to folder refresh.
                    val uploadPkt = sim.awaitState(what = "Msg.AssetUploadRequest") { f -> f.packets.firstOrNull { it.first == Msg.AssetUploadRequest } }
                    val rr = WireReader(uploadPkt.second)
                    val txId = rr.uuid()
                    val assetType = rr.u8()
                    val derived = UdpAssetUploader.deriveAssetId(txId, secureId)
                    derivedAsset = derived
                    sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(derived).u8(assetType).bool(true).toByteArray(), true))
                    val updatePkt = sim.awaitState(what = "Msg.UpdateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.UpdateInventoryItem } }
                    val upd = parseUpdateInventoryItem(updatePkt.second)
                    serverFolderItems.set(
                        listOf(
                            InventoryItem(
                                id = upd.itemId,
                                parentId = upd.parentId,
                                name = upd.name,
                                assetType = upd.assetType,
                                invType = upd.invType,
                                description = upd.description,
                                assetId = derived,
                                flags = upd.flags,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                }

                val uploadedAssetId = session.uploadWearableAsset(
                    name = "Fallback Pants",
                    wearable = LLWearable.createDefault(WearableType.PANTS, "Fallback Pants"),
                    targetFolderId = clothingId,
                )
                responder.join()

                assertEquals(derivedAsset, uploadedAssetId)
                assertEquals(derivedAsset, session.inventory.value.findItem(newItemId)?.assetId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun folderRefreshFallbackStopsAfterFirstMatchAndDoesNotClobberOnSubsequentEmptySnapshot() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val secureId = UUID.randomUUID()
            val newItemId = UUID.randomUUID()
            val serverFolderItems = AtomicReference<List<InventoryItem>>(emptyList())
            val createFetchCount = AtomicInteger(0)
            val updateFetchCount = AtomicInteger(0)
            val inUpdatePhase = AtomicReference(false)
            val http = buildHttp(
                folderItems = { mapOf(clothingId to serverFolderItems.get()) },
                onFolderFetch = { folderId ->
                    if (folderId == clothingId) {
                        if (inUpdatePhase.get()) {
                            updateFetchCount.incrementAndGet()
                        } else {
                            createFetchCount.incrementAndGet()
                        }
                        // Return an empty snapshot on any subsequent poll to catch non-breaking loops.
                        serverFolderItems.set(emptyList())
                    }
                },
            )
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            ).apply {
                udpInventoryCreateTimeoutMs = 80L
                udpInventoryUpdateTimeoutMs = 80L
                udpInventoryFallbackPollAttempts = 4
                udpInventoryFallbackPollDelayMs = 20L
            }
            try {
                session.connect(buildLogin(sim, secureId))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                var derivedAsset: UUID? = null
                val responder = scope.launch {
                    val createPkt = sim.awaitState(what = "Msg.CreateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.CreateInventoryItem } }
                    val created = parseCreateInventoryItem(createPkt.second)
                    serverFolderItems.set(
                        listOf(
                            InventoryItem(
                                id = newItemId,
                                parentId = created.folderId,
                                name = created.name,
                                assetType = created.assetType,
                                invType = created.invType,
                                description = created.description,
                                assetId = null,
                                flags = created.wearableType,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                    val uploadPkt = sim.awaitState(what = "Msg.AssetUploadRequest") { f -> f.packets.firstOrNull { it.first == Msg.AssetUploadRequest } }
                    val rr = WireReader(uploadPkt.second)
                    val txId = rr.uuid()
                    val assetType = rr.u8()
                    val derived = UdpAssetUploader.deriveAssetId(txId, secureId)
                    derivedAsset = derived
                    sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(derived).u8(assetType).bool(true).toByteArray(), true))
                    val updatePkt = sim.awaitState(what = "Msg.UpdateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.UpdateInventoryItem } }
                    val upd = parseUpdateInventoryItem(updatePkt.second)
                    inUpdatePhase.set(true)
                    serverFolderItems.set(
                        listOf(
                            InventoryItem(
                                id = upd.itemId,
                                parentId = upd.parentId,
                                name = upd.name,
                                assetType = upd.assetType,
                                invType = upd.invType,
                                description = upd.description,
                                assetId = derived,
                                flags = upd.flags,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                }

                val uploadedAssetId = session.uploadWearableAsset(
                    name = "Single-Poll Pants",
                    wearable = LLWearable.createDefault(WearableType.PANTS, "Single-Poll Pants"),
                    targetFolderId = clothingId,
                )
                responder.join()

                assertEquals(derivedAsset, uploadedAssetId)
                assertEquals(derivedAsset, session.inventory.value.findItem(newItemId)?.assetId)
                assertEquals("Create fallback should stop after the first matching folder fetch", 1, createFetchCount.get())
                assertEquals("Update fallback should stop after the first matching folder fetch", 1, updateFetchCount.get())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun creationTimeoutAndNullUuidReplyFailCleanlyWithoutSyntheticItemsOrBake() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val bakePosts = AtomicInteger(0)
            val existingShape = InventoryItem(
                id = shapeItemId,
                parentId = bodyPartsId,
                name = "Base Shape",
                assetType = 13,
                invType = 18,
                description = "",
                assetId = shapeAssetId,
                flags = WearableType.SHAPE.code,
                baseMask = InventoryItem.PERM_ALL,
                ownerMask = InventoryItem.PERM_ALL,
            )
            val http = buildHttp(
                folderItems = { mapOf(bodyPartsId to listOf(existingShape)) },
                viewerAssets = { HttpResponse(200, LLWearable.createDefault(WearableType.SHAPE, "Base Shape").serializeBytes()) },
                onBakePost = { bakePosts.incrementAndGet() },
            )
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                appearanceBakeDebounceMs = 15L,
            ).apply {
                udpInventoryCreateTimeoutMs = 60L
                udpInventoryFallbackPollAttempts = 1
                udpInventoryFallbackPollDelayMs = 10L
            }
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "UpdateAvatarAppearance cap") { it["UpdateAvatarAppearance"] }
                session.fetchInventoryFolder(bodyPartsId)
                injectWornWearables(sim, WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId, "Base Shape"))
                val _ = session.wornWearables.awaitStateValue(what = "worn shape") { it[WearableType.SHAPE]?.firstOrNull()?.itemId }
                bakePosts.set(0)

                // 1. Creation timeout: simulator never responds -> throws IOException, zero synthetic items, zero bake.
                try {
                    session.saveWearableAsCopy(
                        wearableType = WearableType.SHAPE,
                        wearable = LLWearable.createDefault(WearableType.SHAPE, "Timeout Shape"),
                        newName = "Timeout Shape",
                        targetFolderId = bodyPartsId,
                    )
                    fail("Expected IOException on creation timeout")
                } catch (_: IOException) {
                    // Expected.
                }
                delay(60)
                assertEquals(listOf(shapeItemId), session.inventory.value.items[bodyPartsId].orEmpty().map { it.id })
                assertEquals(shapeItemId, session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()?.itemId)
                assertEquals(0, bakePosts.get())

                // 2. NULL_UUID creation reply: simulator responds with NULL_UUID -> saveWornShapeAs fails, zero synthetic items.
                sim.packets.clear()
                val nullResponder = scope.launch {
                    val createPkt = sim.awaitState(what = "Msg.CreateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.CreateInventoryItem } }
                    val created = parseCreateInventoryItem(createPkt.second)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = created.transactionId,
                            callbackId = created.callbackId,
                            item = InventoryItem(
                                id = Messages.NULL_UUID,
                                parentId = created.folderId,
                                name = created.name,
                                assetType = created.assetType,
                                invType = created.invType,
                                description = "",
                                assetId = null,
                                flags = created.wearableType,
                            ),
                        ),
                    )
                }
                val result = session.saveWornShapeAs(
                    name = "Null UUID Shape",
                    visualParams = VisualParams.defaultParams(),
                )
                nullResponder.join()
                delay(60)

                assertTrue("Expected ShapeSaveResult.Error", result is ShapeSaveResult.Error)
                assertEquals(listOf(shapeItemId), session.inventory.value.items[bodyPartsId].orEmpty().map { it.id })
                assertEquals(shapeItemId, session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()?.itemId)
                assertEquals(0, bakePosts.get())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun updateAckTimeoutFailsCleanlyWithoutMutatingWornWearablesOrBaking() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val bakePosts = AtomicInteger(0)
            val secureId = UUID.randomUUID()
            val existingShape = InventoryItem(
                id = shapeItemId,
                parentId = bodyPartsId,
                name = "Base Shape",
                assetType = 13,
                invType = 18,
                description = "",
                assetId = shapeAssetId,
                flags = WearableType.SHAPE.code,
                baseMask = InventoryItem.PERM_ALL,
                ownerMask = InventoryItem.PERM_ALL,
            )
            val http = buildHttp(
                folderItems = { mapOf(bodyPartsId to listOf(existingShape)) },
                onBakePost = { bakePosts.incrementAndGet() },
            )
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                appearanceBakeDebounceMs = 15L,
            ).apply {
                udpInventoryUpdateTimeoutMs = 60L
                udpInventoryFallbackPollAttempts = 1
                udpInventoryFallbackPollDelayMs = 10L
            }
            try {
                session.connect(buildLogin(sim, secureId))
                val _ = session.capabilities.awaitStateValue(what = "UpdateAvatarAppearance cap") { it["UpdateAvatarAppearance"] }
                session.fetchInventoryFolder(bodyPartsId)
                injectWornWearables(sim, WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId, "Base Shape"))
                val _ = session.wornWearables.awaitStateValue(what = "worn shape") { it[WearableType.SHAPE]?.firstOrNull()?.itemId }
                bakePosts.set(0)

                val uploadResponder = scope.launch {
                    val uploadPkt = sim.awaitState(what = "Msg.AssetUploadRequest") { f -> f.packets.firstOrNull { it.first == Msg.AssetUploadRequest } }
                    val rr = WireReader(uploadPkt.second)
                    val txId = rr.uuid()
                    val assetType = rr.u8()
                    val derived = UdpAssetUploader.deriveAssetId(txId, secureId)
                    sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(derived).u8(assetType).bool(true).toByteArray(), true))
                    // Intentionally never acknowledge UpdateInventoryItem; folder refresh still returns old shapeAssetId.
                }

                try {
                    session.saveWearableInPlace(
                        WearableType.SHAPE,
                        LLWearable.createDefault(WearableType.SHAPE, "Base Shape"),
                    )
                    fail("Expected IOException when UpdateInventoryItem is never acknowledged")
                } catch (_: IOException) {
                    // Expected.
                }
                uploadResponder.join()
                delay(60)

                assertEquals(shapeAssetId, session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()?.assetId)
                assertEquals(0, bakePosts.get())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveAndSyncShapeUsesDiskCacheBeforeViewerAssetAndAbortsWhenExistingAssetMissingOrCorrupt() = runBlocking {
        val cacheDir = Files.createTempDirectory("wearable-cache-test").toFile()
        try {
            FakeSim().use { sim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val secureId = UUID.randomUUID()
                val viewerAssetCalls = AtomicInteger(0)
                val bakePosts = AtomicInteger(0)
                val viewerAssetResponse = AtomicReference(HttpResponse(404, ByteArray(0)))
                val existingShape = InventoryItem(
                    id = shapeItemId,
                    parentId = bodyPartsId,
                    name = "Cached Shape",
                    assetType = 13,
                    invType = 18,
                    description = "",
                    assetId = shapeAssetId,
                    flags = WearableType.SHAPE.code,
                    baseMask = InventoryItem.PERM_ALL,
                    ownerMask = InventoryItem.PERM_ALL,
                )
                val diskCache = DiskByteCache(cacheDir, 1024L * 1024L)
                val cachedWearable = LLWearable(
                    version = 22,
                    name = "Cached Shape",
                    typeCode = WearableType.SHAPE.code,
                    parameters = linkedMapOf(9999 to 0.875f),
                )
                diskCache.put("wearable_bodypart_$shapeAssetId", cachedWearable.serializeBytes())

                val http = buildHttp(
                    folderItems = { mapOf(bodyPartsId to listOf(existingShape)) },
                    viewerAssets = { viewerAssetResponse.get() },
                    onBakePost = { bakePosts.incrementAndGet() },
                    onViewerAssetGet = { viewerAssetCalls.incrementAndGet() },
                )
                val session = ViewerSession(
                    http = http,
                    scope = scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    assetDiskCache = diskCache,
                    appearanceBakeDebounceMs = 15L,
                )
                try {
                    session.connect(buildLogin(sim, secureId))
                    val _ = session.capabilities.awaitStateValue(what = "UpdateAvatarAppearance cap") { it["UpdateAvatarAppearance"] }
                    session.fetchInventoryFolder(bodyPartsId)
                    injectWornWearables(sim, WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId, "Cached Shape"))
                    val _ = session.wornWearables.awaitStateValue(what = "worn shape") { it[WearableType.SHAPE]?.firstOrNull()?.itemId }
                    bakePosts.set(0)

                    // 1. Disk cache hit: zero ViewerAsset HTTP calls, preserves unedited parameter 9999.
                    var uploadedPayload: ByteArray? = null
                    val responder = scope.launch {
                        val uploadPkt = sim.awaitState(what = "Msg.AssetUploadRequest") { f -> f.packets.firstOrNull { it.first == Msg.AssetUploadRequest } }
                        val (derived, payload) = receiveUploadedPayload(sim, uploadPkt.second, secureId, xferId = 0x70001L)
                        uploadedPayload = payload
                        val updatePkt = sim.awaitState(what = "Msg.UpdateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.UpdateInventoryItem } }
                        val upd = parseUpdateInventoryItem(updatePkt.second)
                        sim.inject(
                            encodeUpdateCreateInventoryItem(
                                agentId = sim.agent,
                                transactionId = upd.headerTransactionId,
                                callbackId = upd.callbackId,
                                item = existingShape.copy(assetId = derived),
                            ),
                        )
                    }

                    val okCached = session.saveAndSyncShape(VisualParams.defaultParams(), saveAsNew = false)
                    responder.join()
                    assertTrue("saveAndSyncShape must succeed from disk cache", okCached)
                    assertEquals("ViewerAsset must not be called when disk cache has wearable", 0, viewerAssetCalls.get())
                    val parsedUploaded = LLWearable.parse(uploadedPayload!!)
                    assertEquals(0.875f, parsedUploaded.parameters[9999]!!, 1e-4f)

                    // 2. Missing asset (not in cache + ViewerAsset 404): must abort cleanly with retryable Failed, zero uploads, zero bakes.
                    val missingAssetId = UUID.randomUUID()
                    injectWornWearables(sim, WornWearable(WearableType.SHAPE, shapeItemId, missingAssetId, "Missing Shape"))
                    val _ = session.wornWearables.awaitStateValue(what = "worn missing shape") { it[WearableType.SHAPE]?.firstOrNull()?.assetId?.takeIf { id -> id == missingAssetId } }
                    sim.packets.clear()
                    bakePosts.set(0)
                    viewerAssetResponse.set(HttpResponse(404, ByteArray(0)))

                    val okMissing = session.saveAndSyncShape(VisualParams.defaultParams(), saveAsNew = false)
                    delay(60)
                    assertFalse("saveAndSyncShape must abort when existing assetId cannot be fetched", okMissing)
                    val missingState = session.appearanceSyncState.value
                    assertTrue(missingState is AppearanceSyncState.Failed && missingState.retryable)
                    assertTrue("Must not upload blank wearable on 404", sim.packets.none { it.first == Msg.AssetUploadRequest })
                    assertEquals(0, bakePosts.get())

                    // 3. Corrupt asset bytes from ViewerAsset: must abort cleanly, zero uploads, zero bakes.
                    sim.packets.clear()
                    bakePosts.set(0)
                    viewerAssetResponse.set(HttpResponse(200, "NOT A VALID LLWEARABLE".toByteArray()))

                    val okCorrupt = session.saveAndSyncShape(VisualParams.defaultParams(), saveAsNew = false)
                    delay(60)
                    assertFalse("saveAndSyncShape must abort when existing asset fails to parse", okCorrupt)
                    val corruptState = session.appearanceSyncState.value
                    assertTrue(corruptState is AppearanceSyncState.Failed && corruptState.retryable)
                    assertTrue("Must not upload blank wearable on corrupt bytes", sim.packets.none { it.first == Msg.AssetUploadRequest })
                    assertEquals(0, bakePosts.get())
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun copySavesResetPermissionsAndSaleInfoAcrossAllCopySavePaths() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val secureId = UUID.randomUUID()
            val restrictedShape = makeRestrictedWearable(WearableType.SHAPE, "Creator Shape")
            val restrictedShirt = makeRestrictedWearable(WearableType.SHIRT, "Creator Shirt")
            val existingShape = InventoryItem(
                id = shapeItemId,
                parentId = bodyPartsId,
                name = "Creator Shape",
                assetType = 13,
                invType = 18,
                description = "",
                assetId = shapeAssetId,
                flags = WearableType.SHAPE.code,
                baseMask = InventoryItem.PERM_COPY,
                ownerMask = InventoryItem.PERM_COPY,
            )
            val existingShirt = InventoryItem(
                id = shirtItemId,
                parentId = clothingId,
                name = "Creator Shirt",
                assetType = 5,
                invType = 18,
                description = "",
                assetId = shirtAssetId,
                flags = WearableType.SHIRT.code,
                baseMask = InventoryItem.PERM_COPY,
                ownerMask = InventoryItem.PERM_COPY,
            )
            val http = buildHttp(
                folderItems = {
                    mapOf(
                        bodyPartsId to listOf(existingShape),
                        clothingId to listOf(existingShirt),
                    )
                },
                viewerAssets = { HttpResponse(200, restrictedShape.serializeBytes()) },
            )
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                appearanceBakeDebounceMs = 15L,
            )
            try {
                session.connect(buildLogin(sim, secureId))
                val _ = session.capabilities.awaitStateValue(what = "UpdateAvatarAppearance cap") { it["UpdateAvatarAppearance"] }
                session.fetchInventoryFolder(bodyPartsId)
                session.fetchInventoryFolder(clothingId)
                injectWornWearables(
                    sim,
                    WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId, "Creator Shape"),
                    WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Creator Shirt"),
                )
                val _ = session.wornWearables.awaitStateValue(what = "worn shirt") { it[WearableType.SHIRT]?.firstOrNull()?.itemId }

                suspend fun runCopyAndCaptureUploaded(action: suspend () -> Unit): LLWearable {
                    sim.packets.clear()
                    var capturedBytes: ByteArray? = null
                    val newItemId = UUID.randomUUID()
                    val responder = scope.launch {
                        val createPkt = sim.awaitState(what = "Msg.CreateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.CreateInventoryItem } }
                        val created = parseCreateInventoryItem(createPkt.second)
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
                                    assetId = null,
                                    flags = created.wearableType,
                                    creatorId = sim.agent,
                                    ownerId = sim.agent,
                                    baseMask = InventoryItem.PERM_ALL,
                                    ownerMask = InventoryItem.PERM_ALL,
                                ),
                            ),
                        )
                        val uploadPkt = sim.awaitState(what = "Msg.AssetUploadRequest") { f -> f.packets.firstOrNull { it.first == Msg.AssetUploadRequest } }
                        val (derived, payload) = receiveUploadedPayload(sim, uploadPkt.second, secureId, xferId = 0x70010L)
                        capturedBytes = payload
                        val updatePkt = sim.awaitState(what = "Msg.UpdateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.UpdateInventoryItem } }
                        val upd = parseUpdateInventoryItem(updatePkt.second)
                        sim.inject(
                            encodeUpdateCreateInventoryItem(
                                agentId = sim.agent,
                                transactionId = upd.headerTransactionId,
                                callbackId = upd.callbackId,
                                item = InventoryItem(
                                    id = upd.itemId,
                                    parentId = upd.parentId,
                                    name = upd.name,
                                    assetType = upd.assetType,
                                    invType = upd.invType,
                                    description = upd.description,
                                    assetId = derived,
                                    flags = upd.flags,
                                    creatorId = sim.agent,
                                    ownerId = sim.agent,
                                    baseMask = InventoryItem.PERM_ALL,
                                    ownerMask = InventoryItem.PERM_ALL,
                                ),
                            ),
                        )
                    }
                    action()
                    responder.join()
                    return LLWearable.parse(capturedBytes!!)
                }

                fun assertCopyPermissionsAndSaleReset(label: String, uploaded: LLWearable) {
                    assertEquals("$label baseMask", InventoryItem.PERM_ALL, uploaded.permissions.baseMask)
                    assertEquals("$label ownerMask", InventoryItem.PERM_ALL, uploaded.permissions.ownerMask)
                    assertEquals("$label groupMask", 0L, uploaded.permissions.groupMask)
                    assertEquals("$label everyoneMask", 0L, uploaded.permissions.everyoneMask)
                    assertEquals("$label creatorId", sim.agent, uploaded.permissions.creatorId)
                    assertEquals("$label ownerId", sim.agent, uploaded.permissions.ownerId)
                    assertEquals("$label lastOwnerId", Messages.NULL_UUID, uploaded.permissions.lastOwnerId)
                    assertEquals("$label groupId", Messages.NULL_UUID, uploaded.permissions.groupId)
                    assertEquals("$label saleInfo", WearableSaleInfo(), uploaded.saleInfo)
                }

                val uploadedSyncShape = runCopyAndCaptureUploaded {
                    assertTrue(session.saveAndSyncShape(VisualParams.defaultParams(), saveAsNew = true, newShapeName = "My Shape Copy"))
                }
                assertCopyPermissionsAndSaleReset("saveAndSyncShape(saveAsNew=true)", uploadedSyncShape)

                val uploadedWornShapeAs = runCopyAndCaptureUploaded {
                    val res = session.saveWornShapeAs(
                        name = "My Shape Copy 2",
                        visualParams = VisualParams.defaultParams(),
                    )
                    assertTrue("Expected Success", res is ShapeSaveResult.Success)
                }
                assertCopyPermissionsAndSaleReset("saveWornShapeAs", uploadedWornShapeAs)

                val uploadedWearableCopy = runCopyAndCaptureUploaded {
                    session.saveWearableAsCopy(
                        wearableType = WearableType.SHIRT,
                        wearable = restrictedShirt,
                        newName = "My Shirt Copy",
                        targetFolderId = clothingId,
                    )
                }
                assertCopyPermissionsAndSaleReset("saveWearableAsCopy", uploadedWearableCopy)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun cofSyncFailurePreventsSuccessWornMutationAndBakeAcrossAllCopySavePaths() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val secureId = UUID.randomUUID()
            val bakePosts = AtomicInteger(0)
            val existingShape = InventoryItem(
                id = shapeItemId,
                parentId = bodyPartsId,
                name = "Base Shape",
                assetType = 13,
                invType = 18,
                description = "",
                assetId = shapeAssetId,
                flags = WearableType.SHAPE.code,
                baseMask = InventoryItem.PERM_ALL,
                ownerMask = InventoryItem.PERM_ALL,
            )
            val http = buildHttp(
                folderItems = { mapOf(bodyPartsId to listOf(existingShape)) },
                viewerAssets = { HttpResponse(200, LLWearable.createDefault(WearableType.SHAPE, "Base Shape").serializeBytes()) },
                onBakePost = { bakePosts.incrementAndGet() },
            )
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                appearanceBakeDebounceMs = 15L,
            )
            try {
                // Login WITHOUT a COF folder so cofCoordinator.syncAddItems returns false.
                session.connect(buildLogin(sim, secureId, includeCof = false))
                val _ = session.capabilities.awaitStateValue(what = "UpdateAvatarAppearance cap") { it["UpdateAvatarAppearance"] }
                session.fetchInventoryFolder(bodyPartsId)
                injectWornWearables(sim, WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId, "Base Shape"))
                val _ = session.wornWearables.awaitStateValue(what = "worn shape") { it[WearableType.SHAPE]?.firstOrNull()?.itemId }
                bakePosts.set(0)

                fun launchCopyUdpResponder(): kotlinx.coroutines.Job = scope.launch {
                    val createPkt = sim.awaitState(what = "Msg.CreateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.CreateInventoryItem } }
                    val created = parseCreateInventoryItem(createPkt.second)
                    val newItemId = UUID.randomUUID()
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
                                assetId = null,
                                flags = created.wearableType,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                    val uploadPkt = sim.awaitState(what = "Msg.AssetUploadRequest") { f -> f.packets.firstOrNull { it.first == Msg.AssetUploadRequest } }
                    val (derived, _) = receiveUploadedPayload(sim, uploadPkt.second, secureId, xferId = 0x70020L)
                    val updatePkt = sim.awaitState(what = "Msg.UpdateInventoryItem") { f -> f.packets.firstOrNull { it.first == Msg.UpdateInventoryItem } }
                    val upd = parseUpdateInventoryItem(updatePkt.second)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = upd.headerTransactionId,
                            callbackId = upd.callbackId,
                            item = InventoryItem(
                                id = upd.itemId,
                                parentId = upd.parentId,
                                name = upd.name,
                                assetType = upd.assetType,
                                invType = upd.invType,
                                description = upd.description,
                                assetId = derived,
                                flags = upd.flags,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                }

                // 1. saveAndSyncShape(saveAsNew = true)
                sim.packets.clear()
                val r1 = launchCopyUdpResponder()
                val okSync = session.saveAndSyncShape(VisualParams.defaultParams(), saveAsNew = true, newShapeName = "No COF Shape 1")
                r1.join()
                delay(60)
                assertFalse("saveAndSyncShape must fail when COF sync returns false", okSync)
                val syncState = session.appearanceSyncState.value
                assertTrue(syncState is AppearanceSyncState.Failed && syncState.retryable)
                assertEquals(shapeItemId, session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()?.itemId)
                assertEquals(0, bakePosts.get())

                // 2. saveWornShapeAs
                sim.packets.clear()
                val r2 = launchCopyUdpResponder()
                val saveAsRes = session.saveWornShapeAs(
                    name = "No COF Shape 2",
                    visualParams = VisualParams.defaultParams(),
                )
                r2.join()
                delay(60)
                assertTrue("saveWornShapeAs must fail when COF sync returns false", saveAsRes is ShapeSaveResult.Error)
                assertEquals(shapeItemId, session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()?.itemId)
                assertEquals(0, bakePosts.get())

                // 3. saveWearableAsCopy
                sim.packets.clear()
                val r3 = launchCopyUdpResponder()
                try {
                    session.saveWearableAsCopy(
                        wearableType = WearableType.SHAPE,
                        wearable = LLWearable.createDefault(WearableType.SHAPE, "No COF Shape 3"),
                        newName = "No COF Shape 3",
                        targetFolderId = bodyPartsId,
                    )
                    fail("saveWearableAsCopy must throw IOException when COF sync returns false")
                } catch (_: IOException) {
                    // Expected.
                }
                r3.join()
                delay(60)
                assertEquals(shapeItemId, session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()?.itemId)
                assertEquals(0, bakePosts.get())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
