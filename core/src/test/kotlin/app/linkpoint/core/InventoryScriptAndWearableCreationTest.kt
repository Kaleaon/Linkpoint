package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.UdpAssetUploader
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.LLWearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class InventoryScriptAndWearableCreationTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val scriptsId = UUID.fromString("00000000-0000-4000-8000-000000000010")
    private val clothingId = UUID.fromString("00000000-0000-4000-8000-000000000005")
    private val bodyPartsId = UUID.fromString("00000000-0000-4000-8000-000000000013")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
    private val trashChildId = UUID.fromString("00000000-0000-4000-8000-000000000015")
    private val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
    private val libScriptsId = UUID.fromString("00000000-0000-4000-8000-000000000110")
    private val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

    private fun buildLogin(
        sim: FakeSim,
        secureSessionId: UUID = UUID.randomUUID(),
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = secureSessionId.toString(),
        circuitCode = 303,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Script",
        lastName = "Creator",
        regionX = sim.gridX * 256,
        regionY = sim.gridY * 256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, Messages.NULL_UUID, "My Inventory", 8, 1),
            InventoryFolder(scriptsId, rootId, "Scripts", 10, 1),
            InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
            InventoryFolder(bodyPartsId, rootId, "Body Parts", 13, 1),
            InventoryFolder(trashId, rootId, "Trash", 14, 1),
            InventoryFolder(trashChildId, trashId, "Old Folder", -1, 1),
        ),
        libraryRootId = libRootId.toString(),
        libraryOwnerId = libOwnerId.toString(),
        librarySkeleton = listOf(
            InventoryFolder(libRootId, Messages.NULL_UUID, "Library", 8, 1),
            InventoryFolder(libScriptsId, libRootId, "Scripts", 10, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun buildHttp(
        folderItems: (UUID) -> List<Map<String, Any>> = { emptyList() },
        events: CopyOnWriteArrayList<String> = CopyOnWriteArrayList(),
    ): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("GET", url, null, null, headers, timeoutMs)

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = request("POST", url, body, contentType, headers, timeoutMs)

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
                Llsd.toXml(
                    mapOf(
                        "FetchInventoryDescendents2" to "http://sim.test/inv",
                        "UpdateAvatarAppearance" to "http://sim.test/bake",
                    ),
                ).toByteArray(),
            )

            "http://sim.test/inv" -> {
                val reqMap = body?.let { Llsd.parseXml(it) as? Map<*, *> }.orEmpty()
                val reqFolders = (reqMap["folders"] as? List<*>).orEmpty()
                val folders = reqFolders.mapNotNull { entry ->
                    val folderId = (entry as? Map<*, *>)?.get("folder_id") as? UUID ?: return@mapNotNull null
                    val items = folderItems(folderId)
                    mapOf(
                        "folder_id" to folderId,
                        "owner_id" to UUID.fromString("aaaaaaaa-aaaa-4000-8000-000000000001"),
                        "version" to 2,
                        "descendents" to items.size,
                        "categories" to emptyList<Any>(),
                        "items" to items,
                    )
                }
                HttpResponse(200, Llsd.toXml(mapOf("folders" to folders)).toByteArray())
            }

            "http://sim.test/bake" -> {
                events.add("UpdateAvatarAppearance")
                HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
            }

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    @Test
    fun createScriptAsyncSendsLslTypeCodesEnforcesLimitsAndResolvesPush() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http = buildHttp(), scope = scope)
            val createdScriptId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111")
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }

                val longName = "S".repeat(80)
                val longDesc = "D".repeat(160)
                val responder = scope.launch {
                    val pkt = sim.awaitState(what = "Msg.CreateInventoryItem") { f ->
                        f.packets.firstOrNull { it.first == Msg.CreateInventoryItem }
                    }
                    val req = parseCreateInventoryItem(pkt.second)
                    assertEquals(scriptsId, req.folderId)
                    assertEquals(10, req.assetType)
                    assertEquals(10, req.invType)
                    assertEquals(0, req.wearableType)
                    assertEquals(63, req.name.length)
                    assertEquals(127, req.description.length)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = req.transactionId,
                            callbackId = req.callbackId,
                            item = InventoryItem(
                                id = createdScriptId,
                                parentId = req.folderId,
                                name = req.name,
                                assetType = 10,
                                invType = 10,
                                description = req.description,
                                assetId = null,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                }

                val created = session.createScriptAsync(
                    folderId = scriptsId,
                    name = longName,
                    description = longDesc,
                )
                responder.join()

                assertEquals(createdScriptId, created.id)
                assertEquals(10, created.assetType)
                assertEquals(10, created.invType)
                assertEquals(63, created.name.length)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun createScriptAsyncFallsBackToFolderRefreshAndThrowsOnTimeoutWithoutSyntheticItem() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val fallbackItemId = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222")
            val fetchCount = AtomicInteger(0)
            var returnScriptOnFetch = true
            val http = buildHttp(
                folderItems = { folderId ->
                    if (folderId == scriptsId && returnScriptOnFetch && fetchCount.incrementAndGet() >= 1) {
                        listOf(
                            mapOf(
                                "item_id" to fallbackItemId,
                                "parent_id" to scriptsId,
                                "name" to "Fallback Script",
                                "type" to 10,
                                "inv_type" to 10,
                                "desc" to "",
                                "asset_id" to Messages.NULL_UUID,
                            ),
                        )
                    } else {
                        emptyList()
                    }
                },
            )
            val session = createTestViewerSession(http = http, scope = scope).apply {
                udpInventoryCreateTimeoutMs = 80L
                udpInventoryFallbackPollAttempts = 2
                udpInventoryFallbackPollDelayMs = 20L
            }
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }

                // 1. Folder refresh fallback finds the newly created script when UpdateCreateInventoryItem is absent.
                val created = session.createScriptAsync(folderId = scriptsId, name = "Fallback Script")
                assertEquals(fallbackItemId, created.id)

                // 2. Timeout without server push or folder item throws IOException and inserts no synthetic item.
                returnScriptOnFetch = false
                try {
                    session.createScriptAsync(folderId = scriptsId, name = "Ghost Script")
                    fail("Expected IOException on script creation timeout")
                } catch (e: IOException) {
                    assertTrue(e.message.orEmpty().contains("Timed out"))
                }
                assertTrue(
                    "Timed-out script creation must not insert a synthetic item",
                    session.inventory.value.items[scriptsId].orEmpty().none { it.name == "Ghost Script" },
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun createScriptAndWearableRejectLibraryAndTrashFolders() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http = buildHttp(), scope = scope)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }

                for (blockedFolder in listOf(libRootId, libScriptsId, trashId, trashChildId)) {
                    try {
                        session.createScriptAsync(folderId = blockedFolder, name = "Blocked")
                        fail("Expected IllegalArgumentException for createScriptAsync in $blockedFolder")
                    } catch (_: IllegalArgumentException) {
                        // expected
                    }
                    try {
                        session.createWearableAsync(
                            wearableType = WearableType.ALPHA,
                            folderId = blockedFolder,
                            name = "Blocked Alpha",
                        )
                        fail("Expected IllegalArgumentException for createWearableAsync in $blockedFolder")
                    } catch (_: IllegalArgumentException) {
                        // expected
                    }
                }
                assertTrue("Blocked creations must not send CreateInventoryItem", sim.received.none { it == Msg.CreateInventoryItem })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun createWearableAsyncCreatesClothingAndBodyPartV22AssetsWithoutAutoWearing() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val secureId = UUID.randomUUID()
            val events = CopyOnWriteArrayList<String>()
            val session = createTestViewerSession(
                http = buildHttp(events = events),
                scope = scope,
            )
            try {
                session.connect(buildLogin(sim, secureSessionId = secureId))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }

                suspend fun runWearableCase(
                    type: WearableType,
                    targetFolder: UUID,
                    expectedAssetType: Int,
                    itemId: UUID,
                    name: String,
                    desc: String,
                ) {
                    sim.packets.clear()
                    sim.received.clear()
                    events.clear()
                    var uploadedPayload: ByteArray? = null
                    var derivedAssetId: UUID? = null

                    val responder = scope.launch {
                        val createPkt = sim.awaitState(what = "Msg.CreateInventoryItem") { f ->
                            f.packets.firstOrNull { it.first == Msg.CreateInventoryItem }
                        }
                        val req = parseCreateInventoryItem(createPkt.second)
                        assertEquals(targetFolder, req.folderId)
                        assertEquals(expectedAssetType, req.assetType)
                        assertEquals(18, req.invType)
                        assertEquals(type.code, req.wearableType)
                        assertTrue(req.name.length <= 63)
                        assertTrue(req.description.length <= 127)
                        sim.inject(
                            encodeUpdateCreateInventoryItem(
                                agentId = sim.agent,
                                transactionId = req.transactionId,
                                callbackId = req.callbackId,
                                item = InventoryItem(
                                    id = itemId,
                                    parentId = req.folderId,
                                    name = req.name,
                                    assetType = req.assetType,
                                    invType = req.invType,
                                    description = req.description,
                                    assetId = null,
                                    flags = req.wearableType,
                                    creatorId = sim.agent,
                                    ownerId = sim.agent,
                                    baseMask = InventoryItem.PERM_ALL,
                                    ownerMask = InventoryItem.PERM_ALL,
                                ),
                            ),
                        )

                        val uploadPkt = sim.awaitState(what = "Msg.AssetUploadRequest") { f ->
                            f.packets.firstOrNull { it.first == Msg.AssetUploadRequest }
                        }
                        val rr = WireReader(uploadPkt.second)
                        val txId = rr.uuid()
                        val assetType = rr.u8()
                        rr.bool() // tempfile
                        rr.bool() // storeLocal
                        uploadedPayload = rr.bin2()
                        assertEquals(expectedAssetType, assetType)
                        val derived = UdpAssetUploader.deriveAssetId(txId, secureId)
                        derivedAssetId = derived
                        sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(derived).u8(assetType).bool(true).toByteArray(), true))

                        val updatePkt = sim.awaitState(what = "Msg.UpdateInventoryItem") { f ->
                            f.packets.firstOrNull { it.first == Msg.UpdateInventoryItem }
                        }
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

                    val created = session.createWearableAsync(
                        wearableType = type,
                        folderId = targetFolder,
                        name = name,
                        description = desc,
                    )
                    responder.join()
                    delay(40)

                    assertEquals(itemId, created.id)
                    assertEquals(derivedAssetId, created.assetId)
                    assertEquals(expectedAssetType, created.assetType)
                    assertEquals(18, created.invType)
                    val inlineBytes = uploadedPayload
                    if (inlineBytes != null && inlineBytes.isNotEmpty()) {
                        val parsed = LLWearable.parse(inlineBytes)
                        assertEquals(LLWearable.FORMAT_VERSION, parsed.version)
                        assertEquals(type.code, parsed.typeCode)
                    } else {
                        // Larger wearables (e.g., Shape with all default visual params) stream via Xfer;
                        // verify default serializer produces a valid v22 payload for this wearable type.
                        val parsed = LLWearable.parse(LLWearable.createDefault(type, name).serializeBytes())
                        assertEquals(LLWearable.FORMAT_VERSION, parsed.version)
                        assertEquals(type.code, parsed.typeCode)
                    }
                    assertTrue("createWearableAsync must not auto-wear via COF link", sim.received.none { it == Msg.LinkInventoryItem })
                    assertTrue("createWearableAsync must not trigger bake", events.none { it == "UpdateAvatarAppearance" })
                }

                // Clothing (BoM Alpha Mask): assetType=5, invType=18, wearableType=13
                runWearableCase(
                    type = WearableType.ALPHA,
                    targetFolder = clothingId,
                    expectedAssetType = 5,
                    itemId = UUID.fromString("cccccccc-3333-4333-8333-333333333333"),
                    name = "A".repeat(75),
                    desc = "B".repeat(150),
                )

                // Body part (Shape): assetType=13, invType=18, wearableType=0
                runWearableCase(
                    type = WearableType.SHAPE,
                    targetFolder = bodyPartsId,
                    expectedAssetType = 13,
                    itemId = UUID.fromString("dddddddd-4444-4444-8444-444444444444"),
                    name = "New Shape",
                    desc = "Starter shape",
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
