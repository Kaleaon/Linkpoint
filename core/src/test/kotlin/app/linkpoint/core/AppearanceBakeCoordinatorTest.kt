package app.linkpoint.core

import app.linkpoint.core.appearance.AppearanceBakeCoordinator
import app.linkpoint.core.inventory.AisClient
import app.linkpoint.core.inventory.AisHttpResponse
import app.linkpoint.core.inventory.FakeAisTransport
import app.linkpoint.core.inventory.InventoryFetchException
import app.linkpoint.core.inventory.InventoryRepository
import app.linkpoint.core.inventory.UdpInventoryDataSource
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.ShapeSaveResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.UdpAssetUploader
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class AppearanceBakeCoordinatorTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000048")
    private val clothingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000005")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000099")
    private val receivedFolderId = UUID.fromString("00000000-0000-4000-8000-000000000050")

    private val shirtItemId = UUID.fromString("11111111-0000-4000-8000-000000000005")
    private val shirtAssetId = UUID.fromString("22222222-0000-4000-8000-000000000005")
    private val pantsItemId = UUID.fromString("11111111-0000-4000-8000-000000000006")
    private val pantsAssetId = UUID.fromString("22222222-0000-4000-8000-000000000006")
    private val jacketItemId = UUID.fromString("11111111-0000-4000-8000-000000000007")
    private val jacketAssetId = UUID.fromString("22222222-0000-4000-8000-000000000007")
    private val socksItemId = UUID.fromString("11111111-0000-4000-8000-000000000008")
    private val socksAssetId = UUID.fromString("22222222-0000-4000-8000-000000000008")
    private val cofSocksLinkId = UUID.fromString("33333333-0000-4000-8000-000000000008")

    private fun skeleton(initialCofVersion: Int = 1) = listOf(
        InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
        InventoryFolder(clothingFolderId, rootId, "Clothing", 5, 1),
        InventoryFolder(cofId, rootId, "Current Outfit", 46, initialCofVersion),
        InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
        InventoryFolder(outfitFolderId, myOutfitsId, "SSA Outfit", -1, 1),
        InventoryFolder(receivedFolderId, rootId, "Received Items", 50, 1),
    )

    private fun buildLogin(sim: FakeSim, initialCofVersion: Int = 1) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 101,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Bake",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = skeleton(initialCofVersion),
        mfaHash = null,
        raw = emptyMap(),
    )

    /**
     * Answers a single UDP wearable persistence sequence (`CreateInventoryItem` when [createdItemId]
     * is non-null, `AssetUploadRequest` inline or outbound Xfer, and `UpdateInventoryItem`) on [sim]
     * with `AssetUploadComplete` and `UpdateCreateInventoryItem` acknowledgements.
     */
    private fun launchUdpUploadResponder(
        sim: FakeSim,
        scope: CoroutineScope,
        secureSessionId: UUID = Messages.NULL_UUID,
        xferId: Long = 0x51500001L,
        createdItemId: UUID? = null,
    ): Job = scope.launch {
        if (createdItemId != null) {
            val createBody = sim.awaitPacket(Msg.CreateInventoryItem, timeoutMs = 4_000)
            val created = parseCreateInventoryItem(createBody)
            sim.inject(
                encodeUpdateCreateInventoryItem(
                    agentId = sim.agent,
                    transactionId = created.transactionId,
                    callbackId = created.callbackId,
                    item = InventoryItem(
                        id = createdItemId,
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
                        nextOwnerMask = created.nextOwnerMask,
                    ),
                ),
            )
        }
        val uploadReq = sim.awaitPacket(Msg.AssetUploadRequest, timeoutMs = 4_000)
        val r = WireReader(uploadReq)
        val txId = r.uuid()
        val assetType = r.u8()
        r.bool() // tempfile
        r.bool() // storeLocal
        val inlineData = r.bin2()
        val derivedAssetId = UdpAssetUploader.deriveAssetId(txId, secureSessionId)
        if (inlineData.isEmpty()) {
            val reqXfer = WireWriter()
                .u64(xferId)
                .str1("")
                .u8(0)
                .bool(false)
                .bool(false)
                .uuid(derivedAssetId)
                .s16(assetType)
                .toByteArray()
            sim.inject(Outgoing(Msg.RequestXfer, reqXfer, true))

            var seenChunks = 0
            while (true) {
                val pkt =
                    sim.awaitState(timeoutMs = 4_000) {
                        sim.packets.filter { it.first == Msg.SendXferPacket }.getOrNull(seenChunks)
                    }
                seenChunks++
                val pr = WireReader(pkt.second)
                val id = pr.u64()
                val packetNum = pr.u32().toInt()
                pr.bin2() // chunk data
                sim.inject(Outgoing(Msg.ConfirmXferPacket, WireWriter().u64(id).u32(packetNum.toLong() and 0xFFFFFFFFL).toByteArray(), true))
                if ((packetNum and 0x80000000.toInt()) != 0) break
            }
        }
        val complete = WireWriter()
            .uuid(derivedAssetId)
            .u8(assetType)
            .bool(true)
            .toByteArray()
        sim.inject(Outgoing(Msg.AssetUploadComplete, complete, true))
        val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem, timeoutMs = 4_000)
        sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updateBody, derivedAssetId))
    }

    /**
     * Deliver the simulator's initial `AgentWearablesUpdate` (shape only) and wait until it is
     * applied. `ViewerSession.wearItem`/`wearOutfitFolder` refuse to run before this sync
     * (they would transmit `AgentIsNowWearing` without knowing the mandatory body parts), and
     * FakeSim does not answer `AgentWearablesRequest`, so tests that wear items must seed it.
     */
    private suspend fun syncInitialWearables(sim: FakeSim, session: ViewerSession) {
        val shapeItemId = UUID.fromString("44444444-0000-4000-8000-000000000001")
        val shapeAssetId = UUID.fromString("55555555-0000-4000-8000-000000000001")
        sim.inject(
            Outgoing(
                Msg.AgentWearablesUpdate,
                WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .u32(1L)
                    .u8(1)
                    .uuid(shapeItemId)
                    .uuid(shapeAssetId)
                    .u8(WearableType.SHAPE.code)
                    .toByteArray(),
                true,
            ),
        )
        val _ = session.wornWearables.awaitStateValue(timeoutMs = 4_000) { it[WearableType.SHAPE] }
    }

    /** Minimal valid TextureEntry binary payload setting the default texture to [textureId]. */
    private fun minimalTextureEntry(textureId: UUID): ByteArray {
        val out = ByteArrayOutputStream()
        val bb = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
        bb.putLong(textureId.mostSignificantBits)
        bb.putLong(textureId.leastSignificantBits)
        out.write(bb.array())
        // Zero-terminated face overrides for texture, color (4), repeatU (4), repeatV (4), offsetU (2), offsetV (2), rot (2), material (1), media (1), glow (1)
        out.write(0)
        out.write(ByteArray(4))
        out.write(0)
        out.write(ByteArray(4))
        out.write(0)
        out.write(ByteArray(4))
        out.write(0)
        out.write(ByteArray(2))
        out.write(0)
        out.write(ByteArray(2))
        out.write(0)
        out.write(ByteArray(2))
        out.write(0)
        out.write(0)
        out.write(0)
        out.write(0)
        out.write(0)
        out.write(0)
        out.write(0)
        return out.toByteArray()
    }

    /** Build an inbound `AvatarAppearance` (Low 158) UDP message for [avatarId]. */
    private fun buildAvatarAppearancePacket(
        avatarId: UUID,
        textureId: UUID,
        cofVersion: Int,
        appearanceVersion: Int = 1,
    ): Outgoing {
        val out = ByteArrayOutputStream()
        // Sender block: ID (16), IsTrial (1)
        val sender = ByteBuffer.allocate(17).order(ByteOrder.BIG_ENDIAN)
        sender.putLong(avatarId.mostSignificantBits)
        sender.putLong(avatarId.leastSignificantBits)
        sender.put(0)
        out.write(sender.array())
        // ObjectData block: TextureEntry (u16 LE len + bytes)
        val te = minimalTextureEntry(textureId)
        out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(te.size.toShort()).array())
        out.write(te)
        // VisualParam block: count=0
        out.write(0)
        // AppearanceData block: count=1, AppearanceVersion (u8), CofVersion (s32 LE), Flags (u32 LE)
        out.write(1)
        val appData = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        appData.put(appearanceVersion.toByte())
        appData.putInt(cofVersion)
        appData.putInt(0)
        out.write(appData.array())
        // AppearanceHover block: count=1, HoverHeight (3x f32 LE)
        out.write(1)
        val hover = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        hover.putFloat(0f)
        hover.putFloat(0f)
        hover.putFloat(0f)
        out.write(hover.array())
        return Outgoing(Msg.AvatarAppearance, out.toByteArray(), reliable = false)
    }

    @Test
    fun capsWantedIncludesSsaCapabilitiesAndStartCapsConfiguresCoordinator() = runBlocking {
        assertTrue("Caps.WANTED must include UpdateAvatarAppearance", "UpdateAvatarAppearance" in Caps.WANTED)
        assertTrue("Caps.WANTED must include UploadBakedTexture", "UploadBakedTexture" in Caps.WANTED)

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance",
                                "UploadBakedTexture" to "http://sim.test/caps/upload-baked",
                                "SimulatorFeatures" to "http://sim.test/caps/sim-features",
                                "FetchInventoryDescendents2" to "http://sim.test/inv",
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/caps/sim-features" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "CentralBakeVersion" to 1,
                                "AppearanceServiceURL" to "https://appearance.agni.lindenlab.com/",
                            ),
                        ).toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope, appearanceBakeDebounceMs = 20L, appearanceBakeRetryBaseDelayMs = 10L)
            try {
                session.connect(buildLogin(sim))
                val config =
                    session.appearanceBakeCoordinator.regionConfig.awaitState(timeoutMs = 4_000) {
                        it.updateAvatarAppearanceUrl != null && it.centralBakeVersion != null
                    }
                assertEquals("http://sim.test/caps/update-appearance", config.updateAvatarAppearanceUrl)
                assertEquals(1, config.centralBakeVersion)
                assertEquals("https://appearance.agni.lindenlab.com/", config.appearanceServiceUrl)
                assertTrue(config.isSsaEnabled)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun fetchInventoryFolderPersistsRequestedFolderVersionForCof() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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
                        Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                    )

                    "http://sim.test/inv" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to cofId,
                                        "version" to 42,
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
            val session = createTestViewerSession(http, scope)
            try {
                session.connect(buildLogin(sim, initialCofVersion = 1))
                val _ = session.capabilities.awaitStateValue(timeoutMs = 4_000) { it["FetchInventoryDescendents2"] }
                assertEquals(1, session.inventory.value.folders[cofId]?.version)

                session.fetchInventoryFolder(cofId)
                assertEquals(42, session.inventory.value.folders[cofId]?.version)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun aisClientParsesCategoryVersionsAndRepositoryMarksUdpFallback() = runBlocking {
        val cofStr = cofId.toString()
        val jsonTransport = FakeAisTransport { method, _, _, _ ->
            when (method) {
                "POST" -> AisHttpResponse(
                    200,
                    """{"_embedded":{"links":[{"item_id":"aaaa1111-0000-4000-8000-000000000001"}]},"_categories_versions":{"$cofStr":17}}""",
                )

                "DELETE" -> AisHttpResponse(
                    200,
                    """{"_categories_versions":{"$cofStr":18}}""",
                )

                else -> AisHttpResponse(404, "")
            }
        }
        val aisClient = AisClient(jsonTransport, "http://sim.test/ais")
        val linkRes = aisClient.createLinkWithVersions(cofStr, shirtItemId.toString(), name = "Shirt")
        assertTrue(linkRes.usedAis)
        assertEquals("aaaa1111-0000-4000-8000-000000000001", linkRes.value)
        assertEquals(17, linkRes.categoryVersions[cofStr])

        val delRes = aisClient.deleteItemWithVersions("aaaa1111-0000-4000-8000-000000000001")
        assertTrue(delRes.usedAis)
        assertTrue(delRes.value)
        assertEquals(18, delRes.categoryVersions[cofStr])

        // LLSD XML category version parsing
        val llsdVersions = aisClient.extractCategoryVersions(
            Llsd.toXml(mapOf("_categories_versions" to mapOf(cofStr to 23))),
        )
        assertEquals(23, llsdVersions[cofStr])

        // UDP fallback marks usedAis = false
        val udpRepo = InventoryRepository(null, UdpInventoryDataSource())
        val udpLink = udpRepo.createLinkWithVersions(cofStr, shirtItemId.toString(), name = "Shirt")
        assertFalse(udpLink.usedAis)
        assertTrue(udpLink.categoryVersions.isEmpty())
        val udpDel = udpRepo.deleteItemWithVersions(shirtItemId.toString())
        assertFalse(udpDel.usedAis)
        assertTrue(udpDel.categoryVersions.isEmpty())
    }

    @Test
    fun allWearAndTakeOffPathsCompleteCofMutationsBeforePostingUpdateAvatarAppearance() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val cofVersionCounter = AtomicInteger(10)
            val events = CopyOnWriteArrayList<String>()
            val eventSignal = TestSignal()
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                                "FetchInventoryDescendents2" to "http://sim.test/inv",
                                "InventoryAPIv3" to "http://sim.test/ais",
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance",
                                "SimulatorFeatures" to mapOf("CentralBakeVersion" to 1),
                            ),
                        ).toByteArray(),
                    )

                    url == "http://sim.test/inv" -> {
                        val req = Llsd.parseXml(body ?: ByteArray(0)).asLlsdMap()!!
                        val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                        val items = when (folderId) {
                            cofId -> listOf(
                                mapOf(
                                    "item_id" to cofSocksLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Warm Socks",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SOCKS.code,
                                    "desc" to "",
                                    "linked_id" to socksItemId,
                                ),
                            )

                            outfitFolderId -> listOf(
                                mapOf(
                                    "item_id" to jacketItemId,
                                    "parent_id" to outfitFolderId,
                                    "name" to "SSA Jacket",
                                    "type" to 5,
                                    "inv_type" to 18,
                                    "flags" to WearableType.JACKET.code,
                                    "desc" to "",
                                    "asset_id" to jacketAssetId,
                                ),
                            )

                            receivedFolderId -> listOf(
                                mapOf(
                                    "item_id" to pantsItemId,
                                    "parent_id" to receivedFolderId,
                                    "name" to "SSA Pants",
                                    "type" to 5,
                                    "inv_type" to 18,
                                    "flags" to WearableType.PANTS.code,
                                    "desc" to "",
                                    "asset_id" to pantsAssetId,
                                ),
                            )

                            else -> emptyList()
                        }
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to folderId,
                                            "version" to if (folderId == cofId) cofVersionCounter.get() else 1,
                                            "categories" to emptyList<Any>(),
                                            "items" to items,
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    url.startsWith("http://sim.test/ais/category/") && method == "POST" -> {
                        delay(40) // Deliberate latency so any race would fire UpdateAvatarAppearance prematurely
                        val nextVer = cofVersionCounter.incrementAndGet()
                        val newLinkId = UUID.randomUUID().toString()
                        events += "AIS_POST:$nextVer"
                        eventSignal.signal()
                        HttpResponse(
                            200,
                            """{"_embedded":{"links":[{"item_id":"$newLinkId"}]},"_categories_versions":{"$cofId":$nextVer}}""".toByteArray(),
                        )
                    }

                    url.startsWith("http://sim.test/ais/item/") && method == "DELETE" -> {
                        delay(40)
                        val nextVer = cofVersionCounter.incrementAndGet()
                        events += "AIS_DELETE:$nextVer"
                        eventSignal.signal()
                        HttpResponse(200, """{"_categories_versions":{"$cofId":$nextVer}}""".toByteArray())
                    }

                    url == "http://sim.test/caps/update-appearance" && method == "POST" -> {
                        val parsed = Llsd.parseXml(body ?: ByteArray(0)).asLlsdMap()!!
                        val ver = (parsed["cof_version"] as Number).toInt()
                        events += "BAKE:$ver"
                        eventSignal.signal()
                        HttpResponse(200, Llsd.toXml(mapOf("success" to true, "cof_version" to ver)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope, appearanceBakeDebounceMs = 30L, appearanceBakeRetryBaseDelayMs = 10L)
            try {
                session.connect(buildLogin(sim, initialCofVersion = 10))
                val _ = session.appearanceBakeCoordinator.regionConfig.awaitState(timeoutMs = 4_000) { it.isSsaEnabled }
                val _ = session.capabilities.awaitStateValue(timeoutMs = 4_000) { it["FetchInventoryDescendents2"] }
                session.fetchInventoryFolder(cofId)
                session.fetchInventoryFolder(receivedFolderId)
                syncInitialWearables(sim, session)

                // 1. wearItem
                val shirt = InventoryItem(shirtItemId, clothingFolderId, "SSA Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))
                val _ = eventSignal.awaitValue(timeoutMs = 4_000) { events.firstOrNull { it == "BAKE:11" } }
                assertEquals(listOf("AIS_POST:11", "BAKE:11"), events.toList())
                events.clear()

                // 2. takeOffWearable
                assertTrue(session.takeOffWearable(WearableType.SHIRT))
                val _ = eventSignal.awaitValue(timeoutMs = 4_000) { events.firstOrNull { it == "BAKE:12" } }
                assertEquals(listOf("AIS_DELETE:12", "BAKE:12"), events.toList())
                events.clear()

                // 3. takeOffWearableItem (COF-only link path for socks)
                assertTrue(session.takeOffWearableItem(cofSocksLinkId))
                val _ = eventSignal.awaitValue(timeoutMs = 4_000) { events.firstOrNull { it == "BAKE:13" } }
                assertEquals(listOf("AIS_DELETE:13", "BAKE:13"), events.toList())
                events.clear()

                // 4. wearOutfitFolder
                assertTrue(session.wearOutfitFolder(outfitFolderId, replace = true))
                val _ = eventSignal.awaitValue(timeoutMs = 4_000) { events.firstOrNull { it.startsWith("BAKE:") } }
                val outfitBakeIdx = events.indexOfLast { it.startsWith("BAKE:") }
                val lastAisIdx = events.indexOfLast { it.startsWith("AIS_") }
                assertTrue("All AIS COF mutations must complete before BAKE: $events", lastAisIdx in 0 until outfitBakeIdx)
                assertEquals("BAKE:${cofVersionCounter.get()}", events[outfitBakeIdx])
                events.clear()

                // 5. wearFolderOutfitItems
                assertEquals(1, session.wearFolderOutfitItems(receivedFolderId))
                val _ = eventSignal.awaitValue(timeoutMs = 4_000) { events.firstOrNull { it.startsWith("BAKE:") } }
                val expectedVer = cofVersionCounter.get()
                assertEquals(listOf("AIS_POST:$expectedVer", "BAKE:$expectedVer"), events.toList())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun rapidConsecutiveMutationsCoalesceIntoSingleBakeRequest() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val cofVersionCounter = AtomicInteger(20)
            val bakeVersions = CopyOnWriteArrayList<Int>()
            val bakeSignal = TestSignal()
            val aisCalls = AtomicInteger(0)
            val releaseFirstAis = CompletableDeferred<Unit>()
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                                "FetchInventoryDescendents2" to "http://sim.test/inv",
                                "InventoryAPIv3" to "http://sim.test/ais",
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance",
                                "SimulatorFeatures" to mapOf("CentralBakeVersion" to 1),
                            ),
                        ).toByteArray(),
                    )

                    url == "http://sim.test/inv" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to cofId,
                                        "version" to cofVersionCounter.get(),
                                        "categories" to emptyList<Any>(),
                                        "items" to emptyList<Any>(),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )

                    url.startsWith("http://sim.test/ais/category/") && method == "POST" -> {
                        // Hold the first AIS mutation in flight until all three rapid wearItem() calls are queued.
                        releaseFirstAis.await()
                        aisCalls.incrementAndGet()
                        val nextVer = cofVersionCounter.incrementAndGet()
                        HttpResponse(
                            200,
                            """{"_embedded":{"links":[{"item_id":"${UUID.randomUUID()}"}]},"_categories_versions":{"$cofId":$nextVer}}""".toByteArray(),
                        )
                    }

                    url == "http://sim.test/caps/update-appearance" && method == "POST" -> {
                        val parsed = Llsd.parseXml(body ?: ByteArray(0)).asLlsdMap()!!
                        val ver = (parsed["cof_version"] as Number).toInt()
                        bakeVersions += ver
                        bakeSignal.signal()
                        HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope, appearanceBakeDebounceMs = 120L, appearanceBakeRetryBaseDelayMs = 10L).apply {
                udpFolderFetchTimeoutMs = 10L
            }
            try {
                session.connect(buildLogin(sim, initialCofVersion = 20))
                val _ = session.appearanceBakeCoordinator.regionConfig.awaitState(timeoutMs = 4_000) { it.isSsaEnabled }
                syncInitialWearables(sim, session)

                val shirt = InventoryItem(shirtItemId, clothingFolderId, "Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                val pants = InventoryItem(pantsItemId, clothingFolderId, "Pants", 5, 18, "", pantsAssetId, flags = WearableType.PANTS.code)
                val jacket = InventoryItem(jacketItemId, clothingFolderId, "Jacket", 5, 18, "", jacketAssetId, flags = WearableType.JACKET.code)

                assertTrue(session.wearItem(shirt))
                assertTrue(session.wearItem(pants))
                assertTrue(session.wearItem(jacket))
                val _ = releaseFirstAis.complete(Unit)

                val _ = bakeSignal.awaitValue(timeoutMs = 4_000) { bakeVersions.firstOrNull() }
                delay(200)
                assertEquals(3, aisCalls.get())
                assertEquals(listOf(23), bakeVersions.toList())
            } finally {
                val _ = releaseFirstAis.complete(Unit)
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun versionMismatchAnd5xxTriggerCofRefreshAndBoundedRetry() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val currentVersion = AtomicInteger(5)
        val refreshCount = AtomicInteger(0)
        val postedVersions = CopyOnWriteArrayList<Int>()
        val postSignal = TestSignal()
        val attemptCounter = AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val parsed = Llsd.parseXml(body).asLlsdMap()!!
                val ver = (parsed["cof_version"] as Number).toInt()
                postedVersions += ver
                postSignal.signal()
                return when (attemptCounter.incrementAndGet()) {
                    1 -> HttpResponse(503, ByteArray(0))

                    2 -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("success" to false, "expected" to 8, "error" to "cof_version mismatch")).toByteArray(),
                    )

                    else -> HttpResponse(200, Llsd.toXml(mapOf("success" to true, "cof_version" to ver)).toByteArray())
                }
            }
        }

        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { currentVersion.get() },
            refreshCof = {
                val n = refreshCount.incrementAndGet()
                val updated = if (n == 1) 6 else 8
                currentVersion.set(updated)
                updated
            },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 10L,
            retryBaseDelayMs = 10L,
            maxRetries = 3,
        )
        try {
            coordinator.configureRegion("http://sim.test/caps/update-appearance", centralBakeVersion = 1)
            coordinator.requestSync(isRebake = false, immediate = true)
            postSignal.awaitCondition(timeoutMs = 4_000) { postedVersions.size == 3 }
            assertEquals(listOf(5, 6, 8), postedVersions.toList())
            assertEquals(2, refreshCount.get())
        } finally {
            coordinator.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun persistent5xxStopsAtBoundedMaxRetriesAndRegionSwitchCancelsInFlightRetry() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val region1Posts = AtomicInteger(0)
        val region1Signal = TestSignal()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url == "http://region1.test/caps/update-appearance") {
                    region1Posts.incrementAndGet()
                    region1Signal.signal()
                }
                return HttpResponse(503, ByteArray(0))
            }
        }

        val bounded = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 3 },
            refreshCof = { 3 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 0L,
            retryBaseDelayMs = 10L,
            maxRetries = 2,
        )
        bounded.configureRegion("http://region1.test/caps/update-appearance", centralBakeVersion = 1)
        bounded.requestSync(isRebake = false, immediate = true)
        region1Signal.awaitCondition(timeoutMs = 4_000) { region1Posts.get() == 3 }
        delay(80)
        assertEquals("Should stop after 1 initial + 2 retries", 3, region1Posts.get())

        // Now verify region switch cancels in-flight retry backoff before stale cap URL is hit again
        region1Posts.set(0)
        val slowRetry = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 3 },
            refreshCof = { 3 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 0L,
            retryBaseDelayMs = 300L,
            maxRetries = 3,
        )
        try {
            slowRetry.configureRegion("http://region1.test/caps/update-appearance", centralBakeVersion = 1)
            slowRetry.requestSync(isRebake = false, immediate = true)
            region1Signal.awaitCondition(timeoutMs = 4_000) { region1Posts.get() == 1 }

            // Switch regions while retry backoff is sleeping
            slowRetry.onRegionChanging()
            slowRetry.configureRegion("http://region2.test/caps/update-appearance", centralBakeVersion = 1)
            delay(450)
            assertEquals("Stale region1 cap URL must never be retried after region switch", 1, region1Posts.get())
        } finally {
            bounded.onDisconnected()
            slowRetry.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun nonSsaAndCentralBakeVersionZeroFallBackToLegacyUdpAndRebakePaths() = runBlocking {
        // 1. Region without UpdateAvatarAppearance cap -> legacy UDP AgentSetAppearance & rebake
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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
                        Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope, appearanceBakeDebounceMs = 20L, appearanceBakeRetryBaseDelayMs = 10L)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(timeoutMs = 4_000) { it["FetchInventoryDescendents2"] }
                assertFalse(session.appearanceBakeCoordinator.isSsaEnabled)

                sim.received.clear()
                session.rebakeAvatarTextures()
                val _ = sim.awaitState(timeoutMs = 4_000) { sim.received.firstOrNull { it == Msg.AgentSetAppearance } }
                assertTrue(sim.received.contains(Msg.AgentWearablesRequest))
                assertTrue(sim.received.contains(Msg.AgentSetAppearance))
            } finally {
                session.logout()
                scope.cancel()
            }
        }

        // 2. Region WITH UpdateAvatarAppearance cap, but CentralBakeVersion == 0 -> legacy UDP fallback
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val ssaPosts = AtomicInteger(0)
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
                        Llsd.toXml(
                            mapOf(
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance",
                                "SimulatorFeatures" to mapOf("CentralBakeVersion" to 0),
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/caps/update-appearance" -> {
                        ssaPosts.incrementAndGet()
                        HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope, appearanceBakeDebounceMs = 20L, appearanceBakeRetryBaseDelayMs = 10L)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(timeoutMs = 4_000) { it["UpdateAvatarAppearance"] }
                assertFalse(session.appearanceBakeCoordinator.isSsaEnabled)

                sim.received.clear()
                session.syncAppearanceToGrid()
                val _ = sim.awaitState(timeoutMs = 4_000) { sim.received.firstOrNull { it == Msg.AgentSetAppearance } }
                assertEquals(0, ssaPosts.get())
            } finally {
                session.logout()
                scope.cancel()
            }
        }

        // 3. SSA-enabled region: rebakeAvatarTextures POSTs UpdateAvatarAppearance instead of legacy UDP
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val ssaVersions = CopyOnWriteArrayList<Int>()
            val ssaSignal = TestSignal()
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
                        Llsd.toXml(
                            mapOf(
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance",
                                "SimulatorFeatures" to mapOf("CentralBakeVersion" to 1),
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/caps/update-appearance" -> {
                        val parsed = Llsd.parseXml(body).asLlsdMap()!!
                        ssaVersions += (parsed["cof_version"] as Number).toInt()
                        ssaSignal.signal()
                        HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope, appearanceBakeDebounceMs = 20L, appearanceBakeRetryBaseDelayMs = 10L)
            try {
                session.connect(buildLogin(sim, initialCofVersion = 9))
                val _ = session.appearanceBakeCoordinator.regionConfig.awaitState(timeoutMs = 4_000) { it.isSsaEnabled }

                sim.received.clear()
                session.rebakeAvatarTextures()
                val _ = ssaSignal.awaitValue(timeoutMs = 4_000) { ssaVersions.firstOrNull() }
                assertEquals(listOf(9), ssaVersions.toList())
                assertFalse(sim.received.contains(Msg.AgentSetAppearance))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun udpCofFallbackRefreshesCofVersionBeforeUpdateAvatarAppearance() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val invFetches = AtomicInteger(0)
            val ssaVersions = CopyOnWriteArrayList<Int>()
            val ssaSignal = TestSignal()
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
                        Llsd.toXml(
                            mapOf(
                                // No InventoryAPIv3 -> UDP link fallback!
                                "FetchInventoryDescendents2" to "http://sim.test/inv",
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance",
                                "SimulatorFeatures" to mapOf("CentralBakeVersion" to 1),
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/inv" -> {
                        invFetches.incrementAndGet()
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to cofId,
                                            "version" to 15,
                                            "categories" to emptyList<Any>(),
                                            "items" to emptyList<Any>(),
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    "http://sim.test/caps/update-appearance" -> {
                        val parsed = Llsd.parseXml(body).asLlsdMap()!!
                        ssaVersions += (parsed["cof_version"] as Number).toInt()
                        ssaSignal.signal()
                        HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope, appearanceBakeDebounceMs = 20L, appearanceBakeRetryBaseDelayMs = 10L)
            try {
                session.connect(buildLogin(sim, initialCofVersion = 14))
                val _ = session.appearanceBakeCoordinator.regionConfig.awaitState(timeoutMs = 4_000) { it.isSsaEnabled }
                syncInitialWearables(sim, session)

                val shirt = InventoryItem(shirtItemId, clothingFolderId, "UDP Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))
                val _ = ssaSignal.awaitValue(timeoutMs = 4_000) { ssaVersions.firstOrNull() }
                assertTrue("COF should be refreshed via FetchInventoryDescendents2 after UDP link fallback", invFetches.get() >= 1)
                assertEquals(listOf(15), ssaVersions.toList())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun incomingAvatarAppearanceDropsStaleLowerCofVersionForSelfIdAndResetsOnTeardown() = runBlocking {
        val texNew = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000005")
        val texOld = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000003")
        val texEqual = UUID.fromString("cccccccc-0000-4000-8000-000000000005")
        val otherAvatar = UUID.fromString("dddddddd-0000-4000-8000-000000000001")

        // Direct SceneStore unit check
        val store = SceneStore()
        val selfUuid = UUID.randomUUID()
        assertTrue(store.applyAvatarAppearance(selfUuid, minimalTextureEntry(texNew), ByteArray(0), 1, 5, Vec3.ZERO, enforceMonotonicCofVersion = true))
        val revAfter5 = store.avatarAppearance(selfUuid)!!.revision
        assertFalse(store.applyAvatarAppearance(selfUuid, minimalTextureEntry(texOld), ByteArray(0), 1, 3, Vec3.ZERO, enforceMonotonicCofVersion = true))
        assertEquals(5, store.avatarAppearance(selfUuid)!!.cofVersion)
        assertEquals(texNew, store.avatarAppearance(selfUuid)!!.textures?.default?.textureId)
        assertEquals(revAfter5, store.avatarAppearance(selfUuid)!!.revision)

        // End-to-end ViewerSession Incoming.AvatarAppearance + disconnect watermark reset
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val session = createTestViewerSession(http, scope)
            try {
                session.connect(buildLogin(sim))
                val myId = session.selfId!!

                // 1. Apply cofVersion = 5
                sim.inject(buildAvatarAppearancePacket(myId, texNew, cofVersion = 5))
                val _ = session.scene.awaitSceneValue(timeoutMs = 4_000) { it.avatarAppearance(myId)?.takeIf { app -> app.cofVersion == 5 } }
                val rev5 = session.scene.avatarAppearance(myId)!!.revision
                assertEquals(texNew, session.scene.avatarAppearance(myId)!!.textures?.default?.textureId)

                // 2. Out-of-order cofVersion = 3 must be dropped without rolling back textures
                sim.inject(buildAvatarAppearancePacket(myId, texOld, cofVersion = 3))
                delay(100)
                assertEquals(5, session.scene.avatarAppearance(myId)!!.cofVersion)
                assertEquals(texNew, session.scene.avatarAppearance(myId)!!.textures?.default?.textureId)
                assertEquals(rev5, session.scene.avatarAppearance(myId)!!.revision)

                // 3. Equal cofVersion = 5 must still be accepted
                sim.inject(buildAvatarAppearancePacket(myId, texEqual, cofVersion = 5))
                val _ = session.scene.awaitSceneValue(timeoutMs = 4_000) { it.avatarAppearance(myId)?.takeIf { app -> app.textures?.default?.textureId == texEqual } }

                // 4. Non-self avatar with lower cofVersion is not blocked by self watermark
                sim.inject(buildAvatarAppearancePacket(otherAvatar, texNew, cofVersion = 4))
                val _ = session.scene.awaitSceneValue(timeoutMs = 4_000) { it.avatarAppearance(otherAvatar)?.takeIf { app -> app.cofVersion == 4 } }
                sim.inject(buildAvatarAppearancePacket(otherAvatar, texOld, cofVersion = 2))
                val _ = session.scene.awaitSceneValue(timeoutMs = 4_000) { it.avatarAppearance(otherAvatar)?.takeIf { app -> app.cofVersion == 2 } }

                // 5. Disconnect resets selfId cofVersion watermark so a new session accepts cofVersion = 1
                session.logout()
                val _ = session.state.awaitState(timeoutMs = 4_000) { it == app.linkpoint.core.model.ConnectionState.DISCONNECTED }
                session.connect(buildLogin(sim))
                sim.inject(buildAvatarAppearancePacket(myId, texOld, cofVersion = 1))
                val freshState = session.scene.awaitSceneValue(timeoutMs = 4_000) { it.avatarAppearance(myId)?.takeIf { app -> app.cofVersion == 1 } }
                assertNotNull(freshState)
                assertEquals(texOld, freshState.textures?.default?.textureId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun singleBakeForSaveWornShapeAsSaveWearableAsCopyDetachAndRlvaSharedAttachDetach() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val cofVersionCounter = AtomicInteger(30)
            val bakePosts = CopyOnWriteArrayList<Int>()
            val bakePostsSignal = TestSignal()
            val bodyPartsFolderId = UUID.fromString("00000000-0000-4000-8000-000000000013")
            val rlvRootId = UUID.fromString("00000000-0000-4000-8000-000000000199")
            val rlvSubFolderId = UUID.fromString("00000000-0000-4000-8000-000000000200")
            val rlvShirtItemId = UUID.fromString("11111111-0000-4000-8000-000000000201")
            val rlvShirtAssetId = UUID.fromString("22222222-0000-4000-8000-000000000201")
            val attachItemId = UUID.fromString("11111111-0000-4000-8000-000000000202")
            val attachCofLinkId = UUID.fromString("33333333-0000-4000-8000-000000000202")
            val createdShapeItemId = UUID.fromString("11111111-0000-4000-8000-000000000203")
            val createdShapeAssetId = UUID.fromString("22222222-0000-4000-8000-000000000203")
            val copyShirtItemId = UUID.fromString("11111111-0000-4000-8000-000000000204")
            val copyShirtAssetId = UUID.fromString("22222222-0000-4000-8000-000000000204")

            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                    url.startsWith("http://sim.test/viewer-asset") -> HttpResponse(
                        200,
                        app.linkpoint.core.scene.LLWearable.createDefault(WearableType.SHAPE, "Baseline Shape").serializeBytes(),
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
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                                "FetchInventoryDescendents2" to "http://sim.test/inv",
                                "InventoryAPIv3" to "http://sim.test/ais",
                                "ViewerAsset" to "http://sim.test/viewer-asset",
                                "NewFileAgentInventory" to "http://sim.test/new-file-agent-inv",
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance",
                                "SimulatorFeatures" to mapOf("CentralBakeVersion" to 1),
                            ),
                        ).toByteArray(),
                    )

                    url == "http://sim.test/inv" -> {
                        val req = Llsd.parseXml(body ?: ByteArray(0)).asLlsdMap()!!
                        val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                        val items = when (folderId) {
                            cofId -> listOf(
                                mapOf(
                                    "item_id" to attachCofLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Mesh Ring",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "desc" to "",
                                    "linked_id" to attachItemId,
                                ),
                            )

                            bodyPartsFolderId -> listOf(
                                mapOf(
                                    "item_id" to createdShapeItemId,
                                    "parent_id" to bodyPartsFolderId,
                                    "name" to "Unified Shape",
                                    "type" to 13,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHAPE.code,
                                    "desc" to "",
                                    "asset_id" to createdShapeAssetId,
                                ),
                            )

                            rlvSubFolderId -> listOf(
                                mapOf(
                                    "item_id" to rlvShirtItemId,
                                    "parent_id" to rlvSubFolderId,
                                    "name" to "RLV Shirt",
                                    "type" to 5,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "desc" to "",
                                    "asset_id" to rlvShirtAssetId,
                                ),
                            )

                            else -> emptyList()
                        }
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to folderId,
                                            "version" to if (folderId == cofId) cofVersionCounter.get() else 1,
                                            "categories" to emptyList<Any>(),
                                            "items" to items,
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    url == "http://sim.test/new-file-agent-inv" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "upload",
                                "uploader" to "http://sim.test/upload-copy",
                                "upload_price" to 0,
                            ),
                        ).toByteArray(),
                    )

                    url == "http://sim.test/upload-copy" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "complete",
                                "new_asset" to copyShirtAssetId,
                                "new_inventory_item" to copyShirtItemId,
                            ),
                        ).toByteArray(),
                    )

                    url.startsWith("http://sim.test/ais/category/") && method == "POST" -> {
                        val nextVer = cofVersionCounter.incrementAndGet()
                        HttpResponse(
                            200,
                            """{"_embedded":{"links":[{"item_id":"${UUID.randomUUID()}"}]},"_categories_versions":{"$cofId":$nextVer}}""".toByteArray(),
                        )
                    }

                    url.startsWith("http://sim.test/ais/item/") && method == "DELETE" -> {
                        val nextVer = cofVersionCounter.incrementAndGet()
                        HttpResponse(200, """{"_categories_versions":{"$cofId":$nextVer}}""".toByteArray())
                    }

                    url == "http://sim.test/caps/update-appearance" && method == "POST" -> {
                        val parsed = Llsd.parseXml(body ?: ByteArray(0)).asLlsdMap()!!
                        val ver = (parsed["cof_version"] as Number).toInt()
                        bakePosts += ver
                        bakePostsSignal.signal()
                        HttpResponse(200, Llsd.toXml(mapOf("success" to true, "cof_version" to ver)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val login = buildLogin(sim, initialCofVersion = 30).copy(
                inventorySkeleton = skeleton(30) + listOf(
                    InventoryFolder(bodyPartsFolderId, rootId, "Body Parts", 13, 1),
                    InventoryFolder(rlvRootId, rootId, "#RLV", -1, 1),
                    InventoryFolder(rlvSubFolderId, rlvRootId, "outfit", -1, 1),
                ),
            )
            val session = createTestViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 20L,
                appearanceBakeRetryBaseDelayMs = 10L,
            )
            try {
                session.connect(login)
                val _ = session.appearanceBakeCoordinator.regionConfig.awaitState(timeoutMs = 4_000) { it.isSsaEnabled }
                syncInitialWearables(sim, session)
                session.fetchInventoryFolder(cofId)
                session.setRlvaEnabled(true)

                // 1. saveWornShapeAs -> 1 bake
                bakePosts.clear()
                sim.packets.clear()
                val shapeUploadResponder = launchUdpUploadResponder(
                    sim = sim,
                    scope = scope,
                    createdItemId = UUID.randomUUID(),
                )
                val shapeResult = session.saveWornShapeAs(
                    name = "Unified Shape",
                    visualParams = VisualParams.defaultParams(),
                )
                shapeUploadResponder.join()
                assertTrue("saveWornShapeAs must succeed: $shapeResult", shapeResult is ShapeSaveResult.Success)
                bakePostsSignal.awaitCondition(timeoutMs = 4_000) { bakePosts.isNotEmpty() }
                delay(80)
                assertEquals("saveWornShapeAs must emit exactly 1 SSA bake", 1, bakePosts.size)

                // 2. saveWearableAsCopy -> 1 bake
                bakePosts.clear()
                sim.packets.clear()
                val shirtUploadResponder = launchUdpUploadResponder(
                    sim = sim,
                    scope = scope,
                    xferId = 0x51500002L,
                    createdItemId = copyShirtItemId,
                )
                val shirtWearable = LLWearable(
                    version = 22,
                    name = "Copied Shirt",
                    typeCode = WearableType.SHIRT.code,
                )
                val savedCopy = session.saveWearableAsCopy(
                    wearableType = WearableType.SHIRT,
                    wearable = shirtWearable,
                    newName = "Copied Shirt",
                    targetFolderId = clothingFolderId,
                )
                shirtUploadResponder.join()
                assertEquals(copyShirtItemId, savedCopy.itemId)
                delay(80)
                assertEquals("saveWearableAsCopy must emit exactly 1 SSA bake", 1, bakePosts.size)

                // 3. detachInventoryItem -> 1 bake
                bakePosts.clear()
                assertTrue(session.detachInventoryItem(attachItemId))
                bakePostsSignal.awaitCondition(timeoutMs = 4_000) { bakePosts.isNotEmpty() }
                delay(80)
                assertEquals("detachInventoryItemInternal must emit exactly 1 SSA bake", 1, bakePosts.size)

                // 4. RLVa shared attach (dispatchRlvaSharedAttach) -> 1 bake
                bakePosts.clear()
                val rlvSenderId = UUID.randomUUID()
                val attachCmd = "@attachover:outfit=force"
                sim.inject(
                    Outgoing(
                        Msg.ChatFromSimulator,
                        WireWriter()
                            .str1("RLV Object")
                            .uuid(rlvSenderId)
                            .uuid(sim.agent)
                            .u8(2) // ChatSourceType.Object
                            .u8(8) // ChatType.OwnerSay
                            .u8(1) // audible
                            .vec3(128f, 128f, 25f)
                            .str2(attachCmd)
                            .toByteArray(),
                        true,
                    ),
                )
                bakePostsSignal.awaitCondition(timeoutMs = 4_000) { bakePosts.isNotEmpty() }
                delay(100)
                assertEquals("dispatchRlvaSharedAttach must emit exactly 1 SSA bake", 1, bakePosts.size)

                // 5. RLVa shared detach (dispatchRlvaSharedDetach) -> 1 bake
                bakePosts.clear()
                val detachCmd = "@detach:outfit=force"
                sim.inject(
                    Outgoing(
                        Msg.ChatFromSimulator,
                        WireWriter()
                            .str1("RLV Object")
                            .uuid(rlvSenderId)
                            .uuid(sim.agent)
                            .u8(2)
                            .u8(8)
                            .u8(1)
                            .vec3(128f, 128f, 25f)
                            .str2(detachCmd)
                            .toByteArray(),
                        true,
                    ),
                )
                bakePostsSignal.awaitCondition(timeoutMs = 4_000) { bakePosts.isNotEmpty() }
                delay(100)
                assertEquals("dispatchRlvaSharedDetach must emit exactly 1 SSA bake", 1, bakePosts.size)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun centralBakeVersionZeroDisablesSsaAcrossAllViewerSessionDecisionPoints() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val ssaPosts = AtomicInteger(0)
            val copyShirtItemId = UUID.randomUUID()
            val copyShirtAssetId = UUID.randomUUID()
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                    url.startsWith("http://sim.test/viewer-asset") -> HttpResponse(
                        200,
                        LLWearable.createDefault(WearableType.SHAPE, "Initial Shape").serializeBytes(),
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
                                "FetchInventoryDescendents2" to "http://sim.test/inv",
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance",
                                "NewFileAgentInventory" to "http://sim.test/new-file-agent-inv",
                                "ViewerAsset" to "http://sim.test/viewer-asset",
                                "FetchInventory2" to "http://sim.test/fetch-inv2",
                                "SimulatorFeatures" to mapOf("CentralBakeVersion" to 0),
                            ),
                        ).toByteArray(),
                    )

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

                    "http://sim.test/fetch-inv2" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "items" to listOf(
                                    mapOf(
                                        "item_id" to UUID.fromString("44444444-0000-4000-8000-000000000001"),
                                        "parent_id" to UUID.fromString("22222222-0000-4000-8000-000000000001"),
                                        "name" to "OpenSim Shape",
                                        "type" to 13,
                                        "inv_type" to 18,
                                        "desc" to "Authoritative OpenSim shape",
                                        "asset_id" to UUID.fromString("55555555-0000-4000-8000-000000000001"),
                                        "flags" to WearableType.SHAPE.code,
                                        "permissions" to mapOf(
                                            "creator_id" to sim.agent,
                                            "owner_id" to sim.agent,
                                            "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                            "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                        ),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/new-file-agent-inv" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "upload",
                                "uploader" to "http://sim.test/upload-copy",
                                "upload_price" to 0,
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/upload-copy" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "complete",
                                "new_asset" to copyShirtAssetId,
                                "new_inventory_item" to copyShirtItemId,
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/caps/update-appearance" -> {
                        ssaPosts.incrementAndGet()
                        HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val session = createTestViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 15L,
                appearanceBakeRetryBaseDelayMs = 10L,
            ).apply {
                udpFolderFetchTimeoutMs = 10L
            }
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(timeoutMs = 4_000) { it["UpdateAvatarAppearance"] }
                assertFalse(session.appearanceBakeCoordinator.isSsaEnabled)

                // 1. AgentWearablesUpdate handler falls back to legacy UDP AgentSetAppearance
                sim.received.clear()
                syncInitialWearables(sim, session)
                val _ = sim.awaitState(timeoutMs = 4_000) { sim.received.firstOrNull { it == Msg.AgentSetAppearance } }
                assertEquals(0, ssaPosts.get())

                // 2. requestServerSideBake() returns false with zero SSA HTTP requests
                assertFalse(session.requestServerSideBake())
                assertEquals(0, ssaPosts.get())

                // 3. saveAndSyncShape() falls back to legacy UDP AgentSetAppearance
                sim.received.clear()
                sim.packets.clear()
                val shapeUploadResponder = launchUdpUploadResponder(sim, scope)
                val shapeOk = session.saveAndSyncShape(VisualParams.defaultParams())
                shapeUploadResponder.join()
                assertTrue(shapeOk)
                val _ = sim.awaitState(timeoutMs = 4_000) { sim.received.firstOrNull { it == Msg.AgentSetAppearance } }
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Succeeded)
                assertEquals(0, ssaPosts.get())

                // 4. syncAvatarAppearance() falls back to legacy UDP AgentSetAppearance
                sim.received.clear()
                session.syncAvatarAppearance(VisualParams.defaultParams())
                val _ = sim.awaitState(timeoutMs = 4_000) { sim.received.firstOrNull { it == Msg.AgentSetAppearance } }
                assertEquals(0, ssaPosts.get())

                // 5. saveWearableAsCopy() -> syncWearableAppearanceToGrid() falls back to legacy UDP AgentSetAppearance
                sim.received.clear()
                sim.packets.clear()
                val shirtUploadResponder = launchUdpUploadResponder(
                    sim = sim,
                    scope = scope,
                    xferId = 0x51500003L,
                    createdItemId = copyShirtItemId,
                )
                val saved = session.saveWearableAsCopy(
                    wearableType = WearableType.SHIRT,
                    wearable = LLWearable(version = 22, name = "OpenSim Shirt", typeCode = WearableType.SHIRT.code),
                    newName = "OpenSim Shirt",
                    targetFolderId = clothingFolderId,
                )
                shirtUploadResponder.join()
                assertEquals(copyShirtItemId, saved.itemId)
                val _ = sim.awaitState(timeoutMs = 4_000) { sim.received.firstOrNull { it == Msg.AgentSetAppearance } }
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Succeeded)
                assertEquals(0, ssaPosts.get())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun eventQueueMaxFailuresRecoveryRefreshesAppearanceBakeCoordinatorRegionConfig() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val seedCall = AtomicInteger(0)
            val bakeUrls = CopyOnWriteArrayList<String>()
            val triggerFirstEqFailure = CompletableDeferred<Unit>()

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
                    "http://sim.test/seed" -> {
                        val n = seedCall.incrementAndGet()
                        val capsMap = if (n == 1) {
                            mapOf(
                                "EventQueueGet" to "http://sim.test/eq-v1",
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance-v1",
                                "SimulatorFeatures" to mapOf("CentralBakeVersion" to 1),
                            )
                        } else {
                            mapOf(
                                "EventQueueGet" to "http://sim.test/eq-v2",
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance-v2",
                                "SimulatorFeatures" to mapOf("CentralBakeVersion" to 1),
                            )
                        }
                        HttpResponse(200, Llsd.toXml(capsMap).toByteArray())
                    }

                    "http://sim.test/eq-v1" -> {
                        triggerFirstEqFailure.await()
                        HttpResponse(500, ByteArray(0))
                    }

                    "http://sim.test/eq-v2" -> {
                        awaitCancellation()
                    }

                    "http://sim.test/caps/update-appearance-v1",
                    "http://sim.test/caps/update-appearance-v2",
                    -> {
                        bakeUrls += url
                        HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val session = createTestViewerSession(
                http,
                scope,
                eventQueueBaseBackoffMs = 0L,
                appearanceBakeDebounceMs = 10L,
                appearanceBakeRetryBaseDelayMs = 10L,
            )
            try {
                session.connect(buildLogin(sim, initialCofVersion = 4))
                val _ =
                    session.appearanceBakeCoordinator.regionConfig.awaitState(timeoutMs = 4_000) {
                        it.updateAvatarAppearanceUrl == "http://sim.test/caps/update-appearance-v1"
                    }

                // Allow MAX_FAILURES recovery to re-fetch fresh capabilities from the seed.
                ViewerSession::class.java.getDeclaredField("seedCapabilityConsumed").apply {
                    isAccessible = true
                    setBoolean(session, false)
                }
                val _ = triggerFirstEqFailure.complete(Unit)

                val refreshedConfig =
                    session.appearanceBakeCoordinator.regionConfig.awaitState(timeoutMs = 5_000L) {
                        it.updateAvatarAppearanceUrl == "http://sim.test/caps/update-appearance-v2"
                    }
                assertEquals("http://sim.test/caps/update-appearance-v2", refreshedConfig.updateAvatarAppearanceUrl)
                assertEquals(1, refreshedConfig.centralBakeVersion)
                assertTrue(session.appearanceBakeCoordinator.isSsaEnabled)

                assertTrue(session.requestServerSideBake())
                assertEquals(listOf("http://sim.test/caps/update-appearance-v2"), bakeUrls.toList())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun requestBakeAndAwaitSerializesWithCofMutationAndRefreshesCofWithoutDeadlock() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cofVersion = AtomicInteger(10)
        val events = CopyOnWriteArrayList<String>()
        val mutationStarted = CompletableDeferred<Unit>()
        val allowMutationFinish = CompletableDeferred<Unit>()
        val attempts = AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val ver = (Llsd.parseXml(body).asLlsdMap()!!["cof_version"] as Number).toInt()
                events += "BAKE:$ver"
                return if (attempts.incrementAndGet() == 1) {
                    HttpResponse(200, Llsd.toXml(mapOf("success" to false, "expected" to 12, "error" to "cof_version mismatch")).toByteArray())
                } else {
                    HttpResponse(200, Llsd.toXml(mapOf("success" to true, "cof_version" to ver)).toByteArray())
                }
            }
        }

        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { cofVersion.get() },
            refreshCof = {
                events += "REFRESH_COF"
                cofVersion.set(12)
                12
            },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 20L,
            retryBaseDelayMs = 5L,
            maxRetries = 2,
        )
        try {
            coordinator.configureRegion("http://sim.test/caps/update-appearance", centralBakeVersion = 1)
            coordinator.enqueueCofMutationAndSync(triggerSync = false) {
                events += "MUTATION_START"
                mutationStarted.complete(Unit)
                allowMutationFinish.await()
                cofVersion.set(11)
                events += "MUTATION_END"
            }
            mutationStarted.await()

            val bakeTask = async {
                coordinator.requestBakeAndAwait(emitBakeState = false)
            }
            delay(30)
            assertEquals("Bake must wait for in-flight COF mutation lock", listOf("MUTATION_START"), events.toList())
            allowMutationFinish.complete(Unit)

            assertTrue("requestBakeAndAwait must succeed after mismatch refresh", bakeTask.await())
            assertEquals(listOf("MUTATION_START", "MUTATION_END", "BAKE:11", "REFRESH_COF", "BAKE:12"), events.toList())

            // CentralBakeVersion == 0 disables requestBakeAndAwait immediately
            coordinator.configureRegion("http://sim.test/caps/update-appearance", centralBakeVersion = 0)
            assertFalse(coordinator.requestBakeAndAwait(emitBakeState = false))
        } finally {
            coordinator.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun immediateLegacySyncCancelsPendingDebouncedLegacyBake() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val legacyCalls = CopyOnWriteArrayList<Pair<Boolean, Set<Int>>>()
        val http = object : Http {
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
        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 1 },
            refreshCof = { 1 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 80L,
            onLegacyAppearanceWithIndices = { isRebake, indices ->
                legacyCalls += isRebake to indices
            },
        )
        try {
            coordinator.configureRegion(updateAvatarAppearanceUrl = null, centralBakeVersion = 0)
            // Schedule a debounced non-forced legacy bake (as wearItem does)
            coordinator.enqueueCofMutationAndSync(triggerSync = true) {}
            // Immediately dispatch a forced rebake (as RebakeAvatarTextures does) before debounce elapses
            coordinator.requestSync(isRebake = false, immediate = true, forcedRebakeIndices = setOf(0))

            // Wait longer than debounceMs to ensure the superseded debounced job never fires
            delay(180L)

            assertEquals(
                "Immediate legacy sync must cancel pending debounced bake so it cannot clobber forcedRebakeIndices",
                listOf(false to setOf(0)),
                legacyCalls.toList(),
            )
        } finally {
            coordinator.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun legacyEnqueueCofMutationRunsAppearanceSyncStrictlyAfterMutationCompletes() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val events = CopyOnWriteArrayList<String>()
        val eventsSignal = TestSignal()
        val http = object : Http {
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
        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 1 },
            refreshCof = { 1 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 20L,
            onLegacyAppearanceWithIndices = { _, _ ->
                events += "LEGACY_APPEARANCE"
                eventsSignal.signal()
            },
        )
        try {
            coordinator.configureRegion(updateAvatarAppearanceUrl = null, centralBakeVersion = 0)
            coordinator.enqueueCofMutationAndSync(triggerSync = true) {
                delay(120L)
                events += "COF_MUTATION_DONE"
                eventsSignal.signal()
            }

            eventsSignal.awaitCondition(timeoutMs = 3_000L, what = "2 appearance sync events") {
                events.size >= 2
            }

            assertEquals(
                "Legacy appearance sync must run strictly after enqueued COF mutation finishes",
                listOf("COF_MUTATION_DONE", "LEGACY_APPEARANCE"),
                events.toList(),
            )
        } finally {
            coordinator.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun requestLegacySyncIfNotSsaSkipsWhenSsaEnabledAndDispatchesWhenDisabled() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ssaPosts = AtomicInteger(0)
        val legacyCalls = CopyOnWriteArrayList<Pair<Boolean, Set<Int>>>()
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                ssaPosts.incrementAndGet()
                return HttpResponse(200, Llsd.toXml(mapOf("success" to true, "cof_version" to 1)).toByteArray())
            }
        }
        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 1 },
            refreshCof = { 1 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 20L,
            onLegacyAppearanceWithIndices = { isRebake, indices ->
                legacyCalls += isRebake to indices
            },
        )
        try {
            // When SSA is enabled, requestLegacySyncIfNotSsa must trigger neither SSA nor legacy sync.
            coordinator.configureRegion(updateAvatarAppearanceUrl = "http://sim.test/caps/update-appearance", centralBakeVersion = 1)
            coordinator.requestLegacySyncIfNotSsa()
            delay(80L)
            assertEquals("SSA bake must not run on legacy-only sync", 0, ssaPosts.get())
            assertTrue("Legacy sync must not run while SSA is enabled", legacyCalls.isEmpty())

            // When SSA is disabled, requestLegacySyncIfNotSsa dispatches immediately.
            coordinator.configureRegion(updateAvatarAppearanceUrl = null, centralBakeVersion = 0)
            coordinator.requestLegacySyncIfNotSsa()
            assertEquals(listOf(false to emptySet<Int>()), legacyCalls.toList())
            assertEquals(0, ssaPosts.get())
        } finally {
            coordinator.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun onRegionChangingAndDisconnectCancelInFlightBakeAndEmitIdle() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val states = CopyOnWriteArrayList<AppearanceSyncState>()
        val postStarted = CompletableDeferred<Unit>()
        val postCancelled = CompletableDeferred<Unit>()
        val holdPost = CompletableDeferred<Unit>()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                postStarted.complete(Unit)
                try {
                    holdPost.await()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    postCancelled.complete(Unit)
                    throw e
                }
                return HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
            }
        }
        val stateSignal = TestSignal()
        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 5 },
            refreshCof = { 5 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 0L,
            onBakeState = {
                states += it
                stateSignal.signal()
            },
        )
        try {
            coordinator.configureRegion("http://sim.test/caps/update-appearance", centralBakeVersion = 1)
            coordinator.requestSync(isRebake = false, immediate = true)
            postStarted.await()
            val _ = stateSignal.awaitValue(what = "Baking state") { states.lastOrNull()?.takeIf { it is AppearanceSyncState.Baking } }

            coordinator.onRegionChanging()
            postCancelled.await()
            val _ = stateSignal.awaitValue(what = "Idle state after region change") { states.lastOrNull()?.takeIf { it == AppearanceSyncState.Idle } }
            assertEquals(AppearanceSyncState.Idle, states.last())

            // Verify executeSsaBake invoked directly via requestBakeAndAwait emits Idle on region change.
            val directStates = CopyOnWriteArrayList<AppearanceSyncState>()
            val directStateSignal = TestSignal()
            val directPostStarted = CompletableDeferred<Unit>()
            val allowDirectPost = CompletableDeferred<Unit>()
            val directHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    directPostStarted.complete(Unit)
                    allowDirectPost.await()
                    return HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                }
            }
            val directCoordinator = AppearanceBakeCoordinator(
                http = directHttp,
                scope = scope,
                cofVersionProvider = { 5 },
                refreshCof = { 5 },
                sendLegacyAppearance = {},
                isConnected = { true },
                debounceMs = 0L,
                onBakeState = {
                    directStates += it
                    directStateSignal.signal()
                },
            )
            directCoordinator.configureRegion("http://sim.test/caps/update-appearance", centralBakeVersion = 1)
            val directBake = async { directCoordinator.requestBakeAndAwait(emitBakeState = true) }
            directPostStarted.await()
            val _ = directStateSignal.awaitValue(what = "direct Baking state") { directStates.lastOrNull()?.takeIf { it is AppearanceSyncState.Baking } }
            directCoordinator.onRegionChanging()
            allowDirectPost.complete(Unit)
            assertFalse(directBake.await())
            assertEquals(AppearanceSyncState.Idle, directStates.last())

            // Verify onDisconnected also emits Idle.
            directStates.clear()
            directCoordinator.onDisconnected()
            assertEquals(listOf<AppearanceSyncState>(AppearanceSyncState.Idle), directStates.toList())
        } finally {
            coordinator.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun optimisticLocalAppearanceUpdatesAllowNonSsaCofVersionZeroServerPacket() = runBlocking {
        val localParams = VisualParams.defaultParams().also { it[33] = 200.toByte() }
        val serverTextureId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001")
        val applyLocalMethod = ViewerSession::class.java.getDeclaredMethod("applyLocalVisualParams", ByteArray::class.java).apply {
            isAccessible = true
        }

        val paths = listOf<Pair<String, suspend (FakeSim, ViewerSession, CoroutineScope) -> Unit>>(
            "syncAvatarAppearance" to { _, session, _ ->
                session.syncAvatarAppearance(localParams)
            },
            "applyLocalVisualParams" to { _, session, _ ->
                applyLocalMethod.invoke(session, localParams)
            },
            "saveAndSyncShape" to { sim, session, scope ->
                val responder = launchUdpUploadResponder(sim, scope)
                try {
                    session.saveAndSyncShape(localParams)
                } finally {
                    responder.cancel()
                }
            },
        )

        for ((label, triggerOptimistic) in paths) {
            FakeSim().use { sim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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
                        "http://sim.test/seed" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                        else -> HttpResponse(404, ByteArray(0))
                    }
                }
                val session = createTestViewerSession(http, scope)
                try {
                    session.connect(buildLogin(sim))
                    if (label == "saveAndSyncShape") {
                        syncInitialWearables(sim, session)
                    }
                    // No server AvatarAppearance has arrived yet.
                    assertEquals("$label: preconditions require no prior avatar appearance", null, session.scene.avatarAppearance(sim.agent))

                    triggerOptimistic(sim, session, scope)

                    val localState = session.scene.avatarAppearance(sim.agent)
                    assertNotNull("$label: optimistic update must populate local avatar appearance", localState)
                    assertEquals("$label: optimistic update must default cofVersion to 0", 0, localState!!.cofVersion)
                    assertFalse("$label: optimistic update must be non-authoritative", localState.authoritativeTexturesReceived)
                    assertFalse("$label: optimistic update must not mark server visual params received", localState.serverVisualParamsReceived)

                    // Inject a non-SSA server AvatarAppearance packet with cofVersion = 0.
                    sim.inject(buildAvatarAppearancePacket(avatarId = sim.agent, textureId = serverTextureId, cofVersion = 0))
                    val applied = session.scene.awaitSceneValue(what = "server cofVersion=0 appearance") { scene ->
                        scene.avatarAppearance(sim.agent)?.takeIf {
                            it.textures?.default?.textureId == serverTextureId
                        }
                    }
                    assertEquals("$label: server cofVersion=0 must apply cleanly", 0, applied.cofVersion)
                    assertTrue("$label: server packet must mark authoritative textures received", applied.authoritativeTexturesReceived)
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun requestSyncRacingWithMutationCompletionNeverDropsDeferredBake() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val bakeCount = AtomicInteger(0)
        val bakeSignal = TestSignal()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                bakeCount.incrementAndGet()
                bakeSignal.signal()
                return HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
            }
        }
        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 1 },
            refreshCof = { 1 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 0L,
            retryBaseDelayMs = 5L,
        )
        try {
            coordinator.configureRegion("http://sim.test/caps/update-appearance", centralBakeVersion = 1)
            repeat(200) { iter ->
                val before = bakeCount.get()
                val started = CompletableDeferred<Unit>()
                val gate = CompletableDeferred<Unit>()
                val finished = CompletableDeferred<Unit>()

                if (iter % 2 == 0) {
                    coordinator.enqueueCofMutationAndSync(triggerSync = false) {
                        started.complete(Unit)
                        gate.await()
                        finished.complete(Unit)
                    }
                } else {
                    val _ = scope.launch {
                        coordinator.runCofMutationAndSync(triggerSync = false) {
                            started.complete(Unit)
                            gate.await()
                            finished.complete(Unit)
                        }
                    }
                }
                started.await()

                val releaseJob = scope.launch { gate.complete(Unit) }
                val syncJob = scope.launch { coordinator.requestSync(isRebake = false, immediate = true) }
                releaseJob.join()
                syncJob.join()
                finished.await()

                val _ = bakeSignal.awaitValue(timeoutMs = 2_000L, what = "deferred bake after mutation") {
                    bakeCount.get().takeIf { it > before }
                }
            }
        } finally {
            coordinator.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun debouncedBakeJobRacingWithMutationCompletionNeverDropsDeferredBake() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val bakeCount = AtomicInteger(0)
        val bakeSignal = TestSignal()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                bakeCount.incrementAndGet()
                bakeSignal.signal()
                return HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
            }
        }
        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 1 },
            refreshCof = { 1 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 1L,
            retryBaseDelayMs = 5L,
        )
        try {
            coordinator.configureRegion("http://sim.test/caps/update-appearance", centralBakeVersion = 1)
            repeat(150) { iter ->
                val before = bakeCount.get()
                val finished = CompletableDeferred<Unit>()
                coordinator.requestSync(isRebake = false, immediate = false)
                if (iter % 2 == 0) {
                    coordinator.enqueueCofMutationAndSync(triggerSync = false) {
                        delay((iter % 3).toLong())
                        finished.complete(Unit)
                    }
                } else {
                    val _ = scope.launch {
                        coordinator.runCofMutationAndSync(triggerSync = false) {
                            delay((iter % 3).toLong())
                            finished.complete(Unit)
                        }
                    }
                }
                finished.await()
                val _ = bakeSignal.awaitValue(timeoutMs = 2_000L, what = "debounced bake after mutation") {
                    bakeCount.get().takeIf { it > before }
                }
            }
        } finally {
            coordinator.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun refreshCofForcesFreshFetchWhenAnotherCofFetchIsInFlight() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val invFetchCount = AtomicInteger(0)
            val bakeAttempts = AtomicInteger(0)
            val postedVersions = CopyOnWriteArrayList<Int>()
            val postSignal = TestSignal()
            val firstFetchStarted = CompletableDeferred<Unit>()
            val releaseFirstFetch = CompletableDeferred<Unit>()
            val failingFetchStarted = CompletableDeferred<Unit>()
            val releaseFailingFetch = CompletableDeferred<Unit>()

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
                        Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/inv",
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance",
                                "SimulatorFeatures" to mapOf("CentralBakeVersion" to 1),
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/inv" -> {
                        val version = when (invFetchCount.incrementAndGet()) {
                            1 -> {
                                firstFetchStarted.complete(Unit)
                                releaseFirstFetch.await()
                                10
                            }

                            2 -> 12

                            3 -> {
                                failingFetchStarted.complete(Unit)
                                releaseFailingFetch.await()
                                throw java.io.IOException("transient COF fetch failure")
                            }

                            else -> 14
                        }
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to cofId,
                                            "version" to version,
                                            "categories" to emptyList<Any>(),
                                            "items" to emptyList<Any>(),
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    "http://sim.test/caps/update-appearance" -> {
                        val parsed = Llsd.parseXml(body).asLlsdMap()!!
                        val ver = (parsed["cof_version"] as Number).toInt()
                        postedVersions += ver
                        postSignal.signal()
                        when (bakeAttempts.incrementAndGet()) {
                            1 -> HttpResponse(
                                200,
                                Llsd.toXml(mapOf("success" to false, "expected" to 12, "error" to "cof_version mismatch")).toByteArray(),
                            )

                            2 -> HttpResponse(
                                200,
                                Llsd.toXml(mapOf("success" to true, "cof_version" to ver)).toByteArray(),
                            )

                            3 -> HttpResponse(
                                200,
                                Llsd.toXml(mapOf("success" to false, "expected" to 14, "error" to "cof_version mismatch")).toByteArray(),
                            )

                            else -> HttpResponse(
                                200,
                                Llsd.toXml(mapOf("success" to true, "cof_version" to ver)).toByteArray(),
                            )
                        }
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val session = createTestViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 10L,
                appearanceBakeRetryBaseDelayMs = 5L,
            )
            session.inventoryHttpFetchMaxAttempts = 1
            try {
                session.connect(buildLogin(sim, initialCofVersion = 10))
                val _ = session.appearanceBakeCoordinator.regionConfig.awaitState(what = "SSA enabled") { it.isSsaEnabled }
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                // 1. In-flight COF fetch returns stale version 10; refreshCof must force a fresh fetch for version 12.
                val inFlightStale = async { session.fetchInventoryFolder(cofId) }
                firstFetchStarted.await()

                val bake1 = async { session.requestServerSideBake() }
                val _ = postSignal.awaitValue(what = "first bake posted") { postedVersions.takeIf { it.size >= 1 } }
                delay(30)
                releaseFirstFetch.complete(Unit)

                inFlightStale.await()
                assertTrue("SSA bake must succeed after forced COF refresh", bake1.await())
                assertEquals("refreshCof must trigger a fresh simulator fetch after the in-flight fetch settles", 2, invFetchCount.get())
                assertEquals(listOf(10, 12), postedVersions.toList())
                assertEquals(12, session.inventory.value.folders[cofId]?.version)

                // 2. Prior in-flight COF fetch fails with IOException; refreshCof must ignore that failure and force a fresh fetch for version 14.
                val inFlightFailing = async { runCatching { session.fetchInventoryFolder(cofId) } }
                failingFetchStarted.await()

                val bake2 = async { session.requestServerSideBake() }
                val _ = postSignal.awaitValue(what = "third bake posted") { postedVersions.takeIf { it.size >= 3 } }
                delay(30)
                releaseFailingFetch.complete(Unit)

                assertTrue("Prior in-flight fetch should report its IOException to its own caller", inFlightFailing.await().isFailure)
                assertTrue("SSA bake must succeed after ignoring prior fetch failure and forcing fresh COF fetch", bake2.await())
                assertEquals("refreshCof must start a fresh fetch after the failing in-flight fetch settles", 4, invFetchCount.get())
                assertEquals(listOf(10, 12, 12, 14), postedVersions.toList())
                assertEquals(14, session.inventory.value.folders[cofId]?.version)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun capabilitiesPublishedBeforeSsaRegionConfigSignalsReadiness() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val httpFetchCount = AtomicInteger(0)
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
                        Llsd.toXml(
                            mapOf(
                                "UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance",
                                "FetchInventoryDescendents2" to "http://sim.test/caps/fetch-inv",
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/caps/fetch-inv" -> {
                        httpFetchCount.incrementAndGet()
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to cofId,
                                            "version" to 1,
                                            "descendents" to 0,
                                            "categories" to emptyList<Any>(),
                                            "items" to emptyList<Any>(),
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val session = createTestViewerSession(
                http,
                scope,
            )
            val capObservedOnSsaSignal = CompletableDeferred<Pair<String?, String?>>()
            val observerJob = scope.launch(Dispatchers.Unconfined) {
                session.appearanceBakeCoordinator.regionConfig.collect { cfg ->
                    if (cfg.isSsaEnabled && !capObservedOnSsaSignal.isCompleted) {
                        val _ = capObservedOnSsaSignal.complete(
                            session.capabilities.value["FetchInventoryDescendents2"] to
                                session.gridCapabilityProfile.value.capabilities["FetchInventoryDescendents2"],
                        )
                    }
                }
            }
            try {
                session.connect(buildLogin(sim, initialCofVersion = 1))
                val (capUrl, profileCapUrl) = capObservedOnSsaSignal.await()
                assertEquals(
                    "FetchInventoryDescendents2 must be published in capabilities before SSA readiness",
                    "http://sim.test/caps/fetch-inv",
                    capUrl,
                )
                assertEquals(
                    "FetchInventoryDescendents2 must be published in gridCapabilityProfile before SSA readiness",
                    "http://sim.test/caps/fetch-inv",
                    profileCapUrl,
                )
                session.fetchInventoryFolder(cofId)
                assertEquals("fetchInventoryFolder must use HTTP FetchInventoryDescendents2", 1, httpFetchCount.get())
                assertTrue(
                    "fetchInventoryFolder must not fall back to UDP FetchInventoryDescendents",
                    sim.packets.none { it.first == Msg.FetchInventoryDescendents },
                )
            } finally {
                observerJob.cancel()
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun completeTeleportRunsBeforeMovementDoneAndEarlyWearablesUpdateTriggersLegacySync() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = if (url == "http://sim.test/seed") {
                    HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                } else {
                    HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(
                http,
                scope,
            )
            // Send an unsolicited AgentWearablesUpdate as soon as CompleteAgentMovement is received
            // (before connect() has transitioned _state to ConnectionState.CONNECTED).
            val earlyUpdateSent = CompletableDeferred<Unit>()
            val watcher = scope.launch {
                val _ = sim.awaitPacket(Msg.CompleteAgentMovement, timeoutMs = 4_000)
                sim.inject(
                    Outgoing(
                        Msg.AgentWearablesUpdate,
                        WireWriter()
                            .uuid(sim.agent)
                            .uuid(UUID.randomUUID())
                            .u32(1)
                            .u8(0)
                            .toByteArray(),
                        true,
                    ),
                )
                val _ = earlyUpdateSent.complete(Unit)
            }
            try {
                session.connect(buildLogin(sim, initialCofVersion = 1))
                // Immediately after connect() returns, teleportProtocolStage must already be IDLE
                // and setting a new teleport stage must NOT be overwritten by AgentMovementComplete.
                val stageField = ViewerSession::class.java.getDeclaredField("teleportProtocolStage")
                stageField.isAccessible = true
                val stageValues = stageField.type.enumConstants.orEmpty().map { it as Enum<*> }
                val idleStage = stageValues.first { it.name == "IDLE" }
                val awaitingStart = stageValues.first { it.name == "AWAITING_TELEPORT_START" }
                assertEquals("teleportProtocolStage must be IDLE when connect() returns", idleStage, stageField.get(session))
                stageField.set(session, awaitingStart)
                delay(50)
                assertEquals(
                    "Post-connect teleportProtocolStage must not be clobbered by AgentMovementComplete",
                    awaitingStart,
                    stageField.get(session),
                )

                earlyUpdateSent.await()
                val _ = sim.awaitPacket(Msg.AgentSetAppearance, timeoutMs = 4_000)
            } finally {
                watcher.cancel()
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun onCancelLegacyBakeInvokedOnAllBakeCancellationPaths() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val cancelCalls = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))
        }
        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 1 },
            refreshCof = { 1 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 500L,
            awaitCofBeforeLegacySync = { true },
            onCancelLegacyBake = { cancelCalls.incrementAndGet() },
        )
        try {
            // 1. enqueueCofMutationAndSync with triggerSync = false must not cancel legacy bake.
            val noSyncDone = CompletableDeferred<Unit>()
            coordinator.enqueueCofMutationAndSync(triggerSync = false) {
                val _ = noSyncDone.complete(Unit)
            }
            noSyncDone.await()
            assertEquals(0, cancelCalls.get())

            // 2. enqueueCofMutationAndSync with triggerSync = true cancels legacy bake;
            //    deferred requestSync while mutation is active also cancels legacy bake.
            val mutationStarted = CompletableDeferred<Unit>()
            val releaseMutation = CompletableDeferred<Unit>()
            coordinator.enqueueCofMutationAndSync(triggerSync = true) {
                val _ = mutationStarted.complete(Unit)
                releaseMutation.await()
            }
            mutationStarted.await()
            assertEquals("enqueueCofMutationAndSync(triggerSync=true) must invoke onCancelLegacyBake", 1, cancelCalls.get())

            coordinator.requestSync(isRebake = false, immediate = false)
            assertEquals("deferred requestSync must invoke onCancelLegacyBake", 2, cancelCalls.get())

            val _ = releaseMutation.complete(Unit)

            // 3. runCofMutationAndSync with triggerSync = true cancels legacy bake (and false does not).
            coordinator.runCofMutationAndSync(triggerSync = false) { Unit }
            assertEquals(2, cancelCalls.get())
            coordinator.runCofMutationAndSync(triggerSync = true) { Unit }
            assertEquals("runCofMutationAndSync(triggerSync=true) must invoke onCancelLegacyBake", 3, cancelCalls.get())

            // 4. onRegionChanging cancels legacy bake.
            val _ = coordinator.onRegionChanging()
            assertEquals("onRegionChanging must invoke onCancelLegacyBake", 4, cancelCalls.get())

            // 5. configureRegion cancels legacy bake only when SSA is enabled or URL changes.
            val _ = coordinator.configureRegion(updateAvatarAppearanceUrl = null)
            assertEquals("configureRegion(null) on unconfigured region must not invoke onCancelLegacyBake", 4, cancelCalls.get())
            val _ = coordinator.configureRegion(updateAvatarAppearanceUrl = "http://sim.test/caps/ssa")
            assertEquals("configureRegion(ssa) must invoke onCancelLegacyBake", 5, cancelCalls.get())
            val _ = coordinator.configureRegion(updateAvatarAppearanceUrl = null)
            assertEquals("configureRegion(urlChanged to null) must invoke onCancelLegacyBake", 6, cancelCalls.get())

            // 6. onDisconnected cancels legacy bake.
            coordinator.onDisconnected()
            assertEquals("onDisconnected must invoke onCancelLegacyBake", 7, cancelCalls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun requestLegacySyncIfNotSsaDefersBeforeConfigureRegionAndFlushesCoalescedOnNonSsa() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val legacyCalls = CopyOnWriteArrayList<Pair<Boolean, Set<Int>>>()
        val cancelCalls = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))
        }
        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 1 },
            refreshCof = { 1 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 20L,
            onLegacyAppearanceWithIndices = { isRebake, indices ->
                legacyCalls += isRebake to indices
            },
            onCancelLegacyBake = { cancelCalls.incrementAndGet() },
        )
        try {
            // Before configureRegion, requestLegacySyncIfNotSsa must defer and coalesce.
            coordinator.requestLegacySyncIfNotSsa(isRebake = false, forcedRebakeIndices = setOf(0))
            coordinator.requestLegacySyncIfNotSsa(isRebake = true, forcedRebakeIndices = setOf(2))
            assertTrue("Deferred legacy sync must not dispatch before configureRegion", legacyCalls.isEmpty())

            // Confirming non-SSA must flush once with coalesced flags without cancelling legacy bake.
            val _ = coordinator.configureRegion(updateAvatarAppearanceUrl = null)
            assertEquals(0, cancelCalls.get())
            assertEquals(listOf(true to setOf(0, 2)), legacyCalls.toList())
        } finally {
            coordinator.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun requestLegacySyncIfNotSsaDiscardedWhenConfigureRegionEnablesSsa() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val legacyCalls = CopyOnWriteArrayList<Pair<Boolean, Set<Int>>>()
        val ssaPosts = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                ssaPosts.incrementAndGet()
                return HttpResponse(200, Llsd.toXml(mapOf("success" to true, "cof_version" to 1)).toByteArray())
            }
        }
        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 1 },
            refreshCof = { 1 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 20L,
            onLegacyAppearanceWithIndices = { isRebake, indices ->
                legacyCalls += isRebake to indices
            },
        )
        try {
            coordinator.requestLegacySyncIfNotSsa(isRebake = false, forcedRebakeIndices = setOf(1))
            assertTrue(legacyCalls.isEmpty())

            val _ = coordinator.configureRegion(
                updateAvatarAppearanceUrl = "http://sim.test/caps/update-appearance",
                centralBakeVersion = 1,
            )
            delay(80L)
            assertTrue("Queued legacy sync must be discarded when SSA is enabled", legacyCalls.isEmpty())
            assertEquals(0, ssaPosts.get())
        } finally {
            coordinator.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun asyncCentralBakeVersionZeroCancelsSsaAndFlushesDeferredLegacySync() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val legacyCalls = CopyOnWriteArrayList<Pair<Boolean, Set<Int>>>()
        val ssaStarted = CompletableDeferred<Unit>()
        val ssaCancelled = CompletableDeferred<Unit>()
        val states = CopyOnWriteArrayList<AppearanceSyncState>()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val _ = ssaStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    val _ = ssaCancelled.complete(Unit)
                }
            }
        }
        val coordinator = AppearanceBakeCoordinator(
            http = http,
            scope = scope,
            cofVersionProvider = { 1 },
            refreshCof = { 1 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 10L,
            onLegacyAppearanceWithIndices = { isRebake, indices ->
                legacyCalls += isRebake to indices
            },
            onBakeState = { states += it },
        )
        try {
            // Early wearables update arrives before configureRegion.
            coordinator.requestLegacySyncIfNotSsa(isRebake = false, forcedRebakeIndices = setOf(3))
            assertTrue(legacyCalls.isEmpty())

            // Seed caps advertise UpdateAvatarAppearance without inline SimulatorFeatures.
            val gen = coordinator.configureRegion(
                updateAvatarAppearanceUrl = "http://sim.test/caps/update-appearance",
                centralBakeVersion = null,
            )
            assertTrue(legacyCalls.isEmpty())

            // Start an SSA bake that blocks in flight.
            coordinator.requestSync(isRebake = false, immediate = true)
            ssaStarted.await()

            // Async SimulatorFeatures arrives with CentralBakeVersion == 0.
            coordinator.updateSimulatorFeatures(
                generation = gen,
                centralBakeVersion = 0,
                appearanceServiceUrl = null,
            )
            ssaCancelled.await()
            assertFalse(coordinator.isSsaEnabled)
            assertEquals(listOf(false to setOf(3)), legacyCalls.toList())
        } finally {
            coordinator.onDisconnected()
            scope.cancel()
        }
    }

    @Test
    fun nonSsaLoginWithEarlyWearablesUpdateCompletesLegacyBakeAndReachesSucceeded() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val releaseSeed = CompletableDeferred<Unit>()
            val seedRequested = CompletableDeferred<Unit>()
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    if (url == "http://sim.test/seed") {
                        val _ = seedRequested.complete(Unit)
                        releaseSeed.await()
                        // Non-SSA region: no UpdateAvatarAppearance cap.
                        return HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                    }
                    return HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                appearanceBakeDebounceMs = 10L,
            )
            val responder = scope.launch {
                val cachedReq = sim.awaitPacket(Msg.AgentCachedTexture, timeoutMs = 4_000)
                val r = WireReader(cachedReq)
                val aId = r.uuid()
                val sId = r.uuid()
                val serial = r.s32()
                val count = r.u8()
                val entries = (0 until count).map {
                    r.uuid()
                    val texIdx = r.u8()
                    Incoming.CachedTextureEntry(
                        textureIndex = texIdx,
                        textureId = UUID.randomUUID(),
                        hostName = "sim.test",
                    )
                }
                sim.inject(Messages.agentCachedTextureResponse(aId, sId, serial, entries))
            }
            try {
                session.connect(buildLogin(sim))
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest, timeoutMs = 4_000)
                seedRequested.await()

                // Deliver AgentWearablesUpdate BEFORE startCaps finishes.
                val wearablesBody = WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .u32(1L)
                    .u8(1)
                    .uuid(shirtItemId)
                    .uuid(shirtAssetId)
                    .u8(WearableType.SHIRT.code and 0xFF)
                    .toByteArray()
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesBody, true))
                delay(80L)
                assertEquals(
                    "Legacy bake must wait until capabilities resolve",
                    AppearanceSyncState.Idle,
                    session.appearanceSyncState.value,
                )
                assertFalse(
                    "AgentSetAppearance must not be sent before capabilities resolve",
                    sim.received.any { it == Msg.AgentSetAppearance },
                )

                // Now let startCaps complete with non-SSA capabilities.
                val _ = releaseSeed.complete(Unit)
                val _ = sim.awaitPacket(Msg.AgentSetAppearance, timeoutMs = 5_000)
                val finalState = session.appearanceSyncState.awaitState(
                    timeoutMs = 3_000L,
                    what = "Succeeded state after deferred legacy bake",
                ) { it is AppearanceSyncState.Succeeded }
                assertTrue(
                    "Expected Succeeded state after deferred legacy bake, got $finalState",
                    finalState is AppearanceSyncState.Succeeded,
                )
            } finally {
                responder.cancel()
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun ssaLoginWithEarlyWearablesUpdateStartsZeroLegacyBakesAndStaysIdle() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val releaseSeed = CompletableDeferred<Unit>()
            val seedRequested = CompletableDeferred<Unit>()
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    if (url == "http://sim.test/seed") {
                        val _ = seedRequested.complete(Unit)
                        releaseSeed.await()
                        return HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf("UpdateAvatarAppearance" to "http://sim.test/caps/update-appearance"),
                            ).toByteArray(),
                        )
                    }
                    return HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                appearanceBakeDebounceMs = 10L,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest, timeoutMs = 4_000)
                seedRequested.await()

                val wearablesBody = WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .u32(1L)
                    .u8(1)
                    .uuid(shirtItemId)
                    .uuid(shirtAssetId)
                    .u8(WearableType.SHIRT.code and 0xFF)
                    .toByteArray()
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesBody, true))
                delay(50L)

                // Release SSA capabilities: deferred legacy sync must be discarded.
                val _ = releaseSeed.complete(Unit)
                val _ = session.appearanceBakeCoordinator.regionConfig.awaitState(
                    timeoutMs = 3_000L,
                    what = "SSA region config",
                ) { it.isSsaEnabled }
                delay(120L)
                assertTrue(session.appearanceBakeCoordinator.isSsaEnabled)
                assertEquals(AppearanceSyncState.Idle, session.appearanceSyncState.value)
                assertFalse("SSA login must start zero legacy bakes (no AgentCachedTexture)", sim.received.any { it == Msg.AgentCachedTexture })
                assertFalse("SSA login must start zero legacy bakes (no AgentSetAppearance)", sim.received.any { it == Msg.AgentSetAppearance })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun seedlessLoginConfiguresNonSsaAndCompletesInitialLegacyBake() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                appearanceBakeDebounceMs = 10L,
            )
            val responder = scope.launch {
                val cachedReq = sim.awaitPacket(Msg.AgentCachedTexture, timeoutMs = 4_000)
                val r = WireReader(cachedReq)
                val aId = r.uuid()
                val sId = r.uuid()
                val serial = r.s32()
                val count = r.u8()
                val entries = (0 until count).map {
                    r.uuid()
                    val texIdx = r.u8()
                    Incoming.CachedTextureEntry(
                        textureIndex = texIdx,
                        textureId = UUID.randomUUID(),
                        hostName = "sim.test",
                    )
                }
                sim.inject(Messages.agentCachedTextureResponse(aId, sId, serial, entries))
            }
            try {
                session.connect(buildLogin(sim).copy(seedCapability = ""))
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest, timeoutMs = 4_000)
                assertTrue(
                    "Blank seed must configure coordinator as resolved non-SSA",
                    session.appearanceBakeCoordinator.isRegionConfigured && !session.appearanceBakeCoordinator.isSsaEnabled,
                )
                val wearablesBody = WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .u32(1L)
                    .u8(1)
                    .uuid(shirtItemId)
                    .uuid(shirtAssetId)
                    .u8(WearableType.SHIRT.code and 0xFF)
                    .toByteArray()
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesBody, true))
                val _ = sim.awaitPacket(Msg.AgentSetAppearance, timeoutMs = 5_000)
                val finalState = session.appearanceSyncState.awaitState(
                    timeoutMs = 3_000L,
                    what = "Succeeded state on seedless login",
                ) { it is AppearanceSyncState.Succeeded }
                assertTrue(
                    "Expected Succeeded state on seedless login, got $finalState",
                    finalState is AppearanceSyncState.Succeeded,
                )
            } finally {
                responder.cancel()
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun cancelledScheduleLegacyBakeResetsStateToIdleUnlessSuperseded() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
            }
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                appearanceBakeDebounceMs = 10L,
            )
            try {
                session.connect(buildLogin(sim).copy(seedCapability = ""))
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest, timeoutMs = 4_000)
                assertTrue(session.appearanceBakeCoordinator.isRegionConfigured)
                // Populate worn wearables so scheduleLegacyBake enters performLegacyBake (which waits on AgentCachedTextureResponse).
                val wearablesBody = WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .u32(1L)
                    .u8(1)
                    .uuid(shirtItemId)
                    .uuid(shirtAssetId)
                    .u8(WearableType.SHIRT.code and 0xFF)
                    .toByteArray()
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesBody, true))
                val _ = sim.awaitPacket(Msg.AgentCachedTexture, timeoutMs = 4_000)
                val bakingState = session.appearanceSyncState.awaitState(
                    timeoutMs = 3_000L,
                    what = "Baking state while waiting for AgentCachedTextureResponse",
                ) { it is AppearanceSyncState.Baking }
                assertTrue(
                    "Expected Baking state while waiting for AgentCachedTextureResponse, got $bakingState",
                    bakingState is AppearanceSyncState.Baking,
                )

                // 1. Superseding with a newer legacy bake must NOT reset state to Idle while the newer job takes over.
                session.syncAppearanceToGrid()
                delay(100L)
                assertTrue(
                    "Superseded bake must keep Baking state for the replacement job, got ${session.appearanceSyncState.value}",
                    session.appearanceSyncState.value is AppearanceSyncState.Baking,
                )

                // 2. Cancelling the active legacy bake without a replacement (via configureRegion(ssaUrl)) must reset to Idle.
                val _ = session.appearanceBakeCoordinator.configureRegion("http://sim.test/caps/update-appearance", centralBakeVersion = 1)
                val idleState = session.appearanceSyncState.awaitState(
                    timeoutMs = 3_000L,
                    what = "Idle state after legacy bake cancellation",
                ) { it == AppearanceSyncState.Idle }
                assertEquals(
                    "Cancelled scheduleLegacyBake with no replacement must reset to Idle",
                    AppearanceSyncState.Idle,
                    idleState,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun teleportFromSsaToNonSsaCancelsSsaAndAllowsDestinationLegacyBake() = runBlocking {
        FakeSim().use { ssaSim ->
            FakeSim().use { legacySim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val ssaBakeStarted = CompletableDeferred<Unit>()
                val ssaBakeCancelled = CompletableDeferred<Unit>()
                val releaseDestSeed = CompletableDeferred<Unit>()
                val destSeedRequested = CompletableDeferred<Unit>()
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
                            Llsd.toXml(mapOf("UpdateAvatarAppearance" to "http://sim.test/caps/ssa")).toByteArray(),
                        )

                        "http://sim.test/caps/ssa" -> {
                            val _ = ssaBakeStarted.complete(Unit)
                            try {
                                awaitCancellation()
                            } finally {
                                val _ = ssaBakeCancelled.complete(Unit)
                            }
                        }

                        "http://legacy.test/seed" -> {
                            val _ = destSeedRequested.complete(Unit)
                            releaseDestSeed.await()
                            HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }
                val session = createTestViewerSession(
                    http = http,
                    scope = scope,
                    appearanceBakeDebounceMs = 10L,
                )
                val legacyResponder = scope.launch {
                    val cachedReq = legacySim.awaitPacket(Msg.AgentCachedTexture, timeoutMs = 5_000)
                    val r = WireReader(cachedReq)
                    val aId = r.uuid()
                    val sId = r.uuid()
                    val serial = r.s32()
                    val count = r.u8()
                    val entries = (0 until count).map {
                        r.uuid()
                        val texIdx = r.u8()
                        Incoming.CachedTextureEntry(
                            textureIndex = texIdx,
                            textureId = UUID.randomUUID(),
                            hostName = "legacy.test",
                        )
                    }
                    legacySim.inject(Messages.agentCachedTextureResponse(aId, sId, serial, entries))
                }
                try {
                    session.connect(buildLogin(ssaSim))
                    val _ = session.appearanceBakeCoordinator.regionConfig.awaitState(
                        timeoutMs = 3_000L,
                        what = "origin SSA region config",
                    ) { it.isSsaEnabled }
                    assertTrue(session.appearanceBakeCoordinator.isSsaEnabled)

                    // Start an in-flight SSA bake on the origin region.
                    session.syncAppearanceToGrid()
                    ssaBakeStarted.await()

                    // Teleport to the non-SSA destination simulator.
                    session.enterSimulator(
                        ip = "127.0.0.1",
                        port = legacySim.socket.localPort,
                        seedCapability = "http://legacy.test/seed",
                    )
                    ssaBakeCancelled.await()
                    destSeedRequested.await()
                    assertEquals(AppearanceSyncState.Idle, session.appearanceSyncState.value)

                    // Wearables update arrives on destination region before destination caps finish.
                    val wearablesBody = WireWriter()
                        .uuid(ssaSim.agent)
                        .uuid(UUID.randomUUID())
                        .u32(2L)
                        .u8(1)
                        .uuid(shirtItemId)
                        .uuid(shirtAssetId)
                        .u8(WearableType.SHIRT.code and 0xFF)
                        .toByteArray()
                    legacySim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesBody, true))
                    delay(60L)
                    assertEquals(AppearanceSyncState.Idle, session.appearanceSyncState.value)

                    // Release destination non-SSA caps -> legacy bake runs and succeeds.
                    val _ = releaseDestSeed.complete(Unit)
                    val _ = legacySim.awaitPacket(Msg.AgentSetAppearance, timeoutMs = 5_000)
                    val finalState = session.appearanceSyncState.awaitState(
                        timeoutMs = 3_000L,
                        what = "Succeeded on non-SSA destination region",
                    ) { it is AppearanceSyncState.Succeeded }
                    assertTrue(
                        "Expected Succeeded on non-SSA destination region, got $finalState",
                        finalState is AppearanceSyncState.Succeeded,
                    )
                } finally {
                    legacyResponder.cancel()
                    session.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun refreshCofInventoryFetchExceptionLogsStructuredSsaBakeTelemetry(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // 1. resolveInitialCofVersion logs InventoryFetchException through onBakeEvent.
            val initialEvents = CopyOnWriteArrayList<String>()
            val initialHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(
                    200,
                    Llsd.toXml(mapOf("success" to true, "cof_version" to 0)).toByteArray(),
                )
            }
            val initialCoordinator = AppearanceBakeCoordinator(
                http = initialHttp,
                scope = scope,
                cofVersionProvider = { null },
                refreshCof = {
                    throw InventoryFetchException(
                        message = "FetchInventoryDescendents2 failed with HTTP 503",
                        statusCode = 503,
                        retryable = true,
                    )
                },
                sendLegacyAppearance = {},
                isConnected = { true },
                debounceMs = 0L,
                retryBaseDelayMs = 0L,
                onBakeEvent = { initialEvents += it },
            )
            val _ = initialCoordinator.configureRegion("http://sim.test/caps/update-appearance")
            val initialOk = initialCoordinator.requestBakeAndAwait(emitBakeState = false)
            assertTrue(initialOk)
            assertTrue(
                "Expected resolveInitialCofVersion InventoryFetchException telemetry, got: $initialEvents",
                initialEvents.any {
                    "resolveInitialCofVersion" in it && "HTTP 503" in it && "retryable=true" in it
                },
            )

            // 2. refreshCofAndReconcile logs InventoryFetchException through onBakeEvent during SSA retry.
            val reconcileEvents = CopyOnWriteArrayList<String>()
            val bakeAttempts = AtomicInteger(0)
            val reconcileHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = if (bakeAttempts.incrementAndGet() == 1) {
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("success" to false, "expected" to 3, "error" to "stale cof_version")).toByteArray(),
                    )
                } else {
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("success" to true, "cof_version" to 3)).toByteArray(),
                    )
                }
            }
            val reconcileCoordinator = AppearanceBakeCoordinator(
                http = reconcileHttp,
                scope = scope,
                cofVersionProvider = { 1 },
                refreshCof = {
                    throw InventoryFetchException(
                        message = "FetchInventoryDescendents2 failed with HTTP 403",
                        statusCode = 403,
                        retryable = false,
                    )
                },
                sendLegacyAppearance = {},
                isConnected = { true },
                debounceMs = 0L,
                retryBaseDelayMs = 0L,
                onBakeEvent = { reconcileEvents += it },
            )
            val _ = reconcileCoordinator.configureRegion("http://sim.test/caps/update-appearance")
            val reconcileOk = reconcileCoordinator.requestBakeAndAwait(emitBakeState = false)
            assertTrue(reconcileOk)
            assertTrue(
                "Expected refreshCofAndReconcile InventoryFetchException telemetry, got: $reconcileEvents",
                reconcileEvents.any {
                    "refreshCofAndReconcile" in it && "HTTP 403" in it && "retryable=false" in it
                },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellingInFlightBackgroundSsaBakeViaRequestBakeAndAwaitEmitsNoStaleCallbacks(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val states = CopyOnWriteArrayList<AppearanceSyncState>()
            val firstBakeStarted = CompletableDeferred<Unit>()
            val firstBakeCancelled = CompletableDeferred<Unit>()
            val requestCount = AtomicInteger(0)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    val call = requestCount.incrementAndGet()
                    if (call == 1) {
                        firstBakeStarted.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            firstBakeCancelled.complete(Unit)
                        }
                    }
                    return HttpResponse(
                        200,
                        Llsd.toXml(mapOf("success" to true, "cof_version" to 2)).toByteArray(),
                    )
                }
            }
            val coordinator = AppearanceBakeCoordinator(
                http = http,
                scope = scope,
                cofVersionProvider = { 2 },
                refreshCof = { 2 },
                sendLegacyAppearance = {},
                isConnected = { true },
                debounceMs = 0L,
                retryBaseDelayMs = 0L,
                onBakeState = { states += it },
            )
            val _ = coordinator.configureRegion("http://sim.test/caps/update-appearance")

            coordinator.requestSync(immediate = true)
            firstBakeStarted.await()
            assertEquals(1, states.size)
            assertTrue(states[0] is AppearanceSyncState.Baking)

            val explicitOk = coordinator.requestBakeAndAwait(emitBakeState = false)
            firstBakeCancelled.await()
            assertTrue("Explicit requestBakeAndAwait must succeed", explicitOk)
            assertEquals(
                "Cancelled background bake must not emit Idle, Succeeded, or Failed after requestBakeAndAwait",
                1,
                states.size,
            )
            assertTrue(states[0] is AppearanceSyncState.Baking)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun supersedingBackgroundSsaBakeEmitsNoIntermediateIdleFlash(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val states = CopyOnWriteArrayList<AppearanceSyncState>()
            val firstBakeStarted = CompletableDeferred<Unit>()
            val secondBakeFinished = CompletableDeferred<Unit>()
            val requestCount = AtomicInteger(0)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    val call = requestCount.incrementAndGet()
                    if (call == 1) {
                        firstBakeStarted.complete(Unit)
                        awaitCancellation()
                    }
                    return HttpResponse(
                        200,
                        Llsd.toXml(mapOf("success" to true, "cof_version" to 3)).toByteArray(),
                    )
                }
            }
            val coordinator = AppearanceBakeCoordinator(
                http = http,
                scope = scope,
                cofVersionProvider = { 3 },
                refreshCof = { 3 },
                sendLegacyAppearance = {},
                isConnected = { true },
                debounceMs = 0L,
                retryBaseDelayMs = 0L,
                onBakeState = { state ->
                    states += state
                    if (state is AppearanceSyncState.Succeeded) {
                        secondBakeFinished.complete(Unit)
                    }
                },
            )
            val _ = coordinator.configureRegion("http://sim.test/caps/update-appearance")

            coordinator.requestSync(immediate = true)
            firstBakeStarted.await()

            // Superseding background bake cancels the first bake without flashing Idle.
            coordinator.requestSync(immediate = true)
            secondBakeFinished.await()

            assertFalse(
                "Superseding background bake must not emit intermediate Idle, got: $states",
                states.any { it is AppearanceSyncState.Idle },
            )
            assertEquals(
                "Only the superseding bake should emit Succeeded, got: $states",
                1,
                states.count { it is AppearanceSyncState.Succeeded },
            )
            assertTrue(states.last() is AppearanceSyncState.Succeeded)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun uncontestedBackgroundSsaBakeEmitsLifecycleAndResetsToIdleWhenCancelledWithoutReplacement(): Unit = runBlocking {
        // 1. Uncontested success emits Baking -> Succeeded.
        val successScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val states = CopyOnWriteArrayList<AppearanceSyncState>()
            val done = CompletableDeferred<Unit>()
            val coordinator = AppearanceBakeCoordinator(
                http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = HttpResponse(200, Llsd.toXml(mapOf("success" to true, "cof_version" to 1)).toByteArray())
                },
                scope = successScope,
                cofVersionProvider = { 1 },
                refreshCof = { 1 },
                sendLegacyAppearance = {},
                isConnected = { true },
                debounceMs = 0L,
                retryBaseDelayMs = 0L,
                onBakeState = {
                    states += it
                    if (it is AppearanceSyncState.Succeeded) done.complete(Unit)
                },
            )
            val _ = coordinator.configureRegion("http://sim.test/caps/update-appearance")
            coordinator.requestSync(immediate = true)
            done.await()
            assertEquals(2, states.size)
            assertTrue(states[0] is AppearanceSyncState.Baking)
            assertTrue(states[1] is AppearanceSyncState.Succeeded)
        } finally {
            successScope.cancel()
        }

        // 2. Uncontested failure emits Baking -> Failed.
        val failScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val states = CopyOnWriteArrayList<AppearanceSyncState>()
            val done = CompletableDeferred<Unit>()
            val coordinator = AppearanceBakeCoordinator(
                http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = HttpResponse(400, ByteArray(0))
                },
                scope = failScope,
                cofVersionProvider = { 1 },
                refreshCof = { 1 },
                sendLegacyAppearance = {},
                isConnected = { true },
                debounceMs = 0L,
                retryBaseDelayMs = 0L,
                onBakeState = {
                    states += it
                    if (it is AppearanceSyncState.Failed) done.complete(Unit)
                },
            )
            val _ = coordinator.configureRegion("http://sim.test/caps/update-appearance")
            coordinator.requestSync(immediate = true)
            done.await()
            assertEquals(2, states.size)
            assertTrue(states[0] is AppearanceSyncState.Baking)
            assertTrue(states[1] is AppearanceSyncState.Failed)
        } finally {
            failScope.cancel()
        }

        // 3. Cancellation without replacement (scope cancelled) resets Baking -> Idle.
        val cancelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val cancelStates = CopyOnWriteArrayList<AppearanceSyncState>()
        val bakeStarted = CompletableDeferred<Unit>()
        val idleEmitted = CompletableDeferred<Unit>()
        val coordinator = AppearanceBakeCoordinator(
            http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    bakeStarted.complete(Unit)
                    awaitCancellation()
                }
            },
            scope = cancelScope,
            cofVersionProvider = { 1 },
            refreshCof = { 1 },
            sendLegacyAppearance = {},
            isConnected = { true },
            debounceMs = 0L,
            retryBaseDelayMs = 0L,
            onBakeState = {
                cancelStates += it
                if (it is AppearanceSyncState.Idle) idleEmitted.complete(Unit)
            },
        )
        val _ = coordinator.configureRegion("http://sim.test/caps/update-appearance")
        coordinator.requestSync(immediate = true)
        bakeStarted.await()
        cancelScope.cancel()
        idleEmitted.await()
        assertEquals(2, cancelStates.size)
        assertTrue(cancelStates[0] is AppearanceSyncState.Baking)
        assertTrue(cancelStates[1] is AppearanceSyncState.Idle)
    }
}
