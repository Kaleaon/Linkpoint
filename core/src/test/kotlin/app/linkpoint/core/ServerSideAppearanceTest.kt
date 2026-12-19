package app.linkpoint.core

import app.linkpoint.core.inventory.AisClient
import app.linkpoint.core.inventory.AisHttpResponse
import app.linkpoint.core.inventory.FakeAisTransport
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class ServerSideAppearanceTest {

    private fun simAgentWearablesUpdate(
        agentId: UUID,
        sessionId: UUID,
        serialNum: Long,
        wearables: List<WornWearable>,
    ): Outgoing {
        val w = WireWriter().uuid(agentId).uuid(sessionId).u32(serialNum).u8(wearables.size)
        for (entry in wearables) {
            w.uuid(entry.itemId).uuid(entry.assetId).u8(entry.wearableType.code and 0xFF)
        }
        return Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true)
    }

    private fun decodeAgentIsNowWearing(body: ByteArray): Map<Int, UUID> {
        val r = WireReader(body)
        r.uuid() // agentId
        r.uuid() // sessionId
        val count = r.u8()
        val result = LinkedHashMap<Int, UUID>(count)
        repeat(count) {
            val itemId = r.uuid()
            val wearableType = r.u8()
            result[wearableType] = itemId
        }
        return result
    }

    private fun decodeAgentSetAppearanceTextureEntry(body: ByteArray): ByteArray {
        val r = WireReader(body)
        r.uuid() // agentId
        r.uuid() // sessionId
        r.u32() // serialNum
        r.vec3() // size
        val wearableCount = r.u8()
        repeat(wearableCount) {
            r.uuid()
            r.u8()
        }
        return r.bin2()
    }

    private fun buildLogin(
        sim: FakeSim,
        rootId: UUID,
        cofId: UUID,
        cofInitialVersion: Int = 1,
        extraFolders: List<InventoryFolder> = emptyList(),
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 4242,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Bake",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256000,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, cofInitialVersion),
        ) + extraFolders,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun capsWantedIncludesUpdateAvatarAppearanceAndSeedNegotiationStoresUrl() = runBlocking {
        assertTrue("Caps.WANTED must request UpdateAvatarAppearance", "UpdateAvatarAppearance" in Caps.WANTED)
        var requestedCapNames: List<String> = emptyList()
        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                requestedCapNames = (Llsd.parseXml(body) as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
                val resp = Llsd.toXml(
                    mapOf("UpdateAvatarAppearance" to "https://sim.agni.lindenlab.com/cap/ssa-bake-123"),
                )
                return HttpResponse(200, resp.toByteArray())
            }
        }

        val caps = Caps.fetch(fakeHttp, "https://sim.agni.lindenlab.com/cap/seed")
        assertTrue("UpdateAvatarAppearance" in requestedCapNames)
        assertEquals("https://sim.agni.lindenlab.com/cap/ssa-bake-123", caps["UpdateAvatarAppearance"])
    }

    @Test
    fun fetchInventoryFolderUpdatesOwnVersionAndPreservesVersionWhenOmitted() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val childFolderId = UUID.randomUUID()
        val fetchCount = AtomicInteger(0)

        val fakeHttp = object : Http {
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
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/fetch")).toByteArray(),
                )

                "http://sim.test/fetch" -> {
                    val call = fetchCount.incrementAndGet()
                    val folderMap: Map<String, Any?> = if (call == 1) {
                        mapOf(
                            "folder_id" to cofId,
                            "version" to 9,
                            "categories" to listOf(
                                mapOf(
                                    "category_id" to childFolderId,
                                    "parent_id" to cofId,
                                    "name" to "Sub",
                                    "type_default" to -1,
                                    "version" to 4,
                                ),
                            ),
                            "items" to emptyList<Any>(),
                        )
                    } else {
                        // Second fetch omits `version` on both the fetched folder and child category.
                        mapOf(
                            "folder_id" to cofId,
                            "categories" to listOf(
                                mapOf(
                                    "category_id" to childFolderId,
                                    "parent_id" to cofId,
                                    "name" to "Sub",
                                    "type_default" to -1,
                                ),
                            ),
                            "items" to emptyList<Any>(),
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to listOf(folderMap))).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(fakeHttp, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId, cofInitialVersion = 3))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
                assertEquals(3, session.inventory.value.folders[cofId]?.version)

                // First fetch supplies version 9 -> must update COF's own version.
                session.fetchInventoryFolder(cofId)
                assertEquals(9, session.inventory.value.folders[cofId]?.version)
                assertEquals(4, session.inventory.value.folders[childFolderId]?.version)

                // Second fetch omits version -> must NOT reset known versions back to 0.
                session.fetchInventoryFolder(cofId)
                assertEquals(9, session.inventory.value.folders[cofId]?.version)
                assertEquals(4, session.inventory.value.folders[childFolderId]?.version)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun aisClientExtractsUpdatedFolderVersionsFromJsonAndLlsdXmlForLinksAndDeletes() = runBlocking {
        val cofId = "11111111-1111-4111-8111-111111111111"
        val linkId1 = "22222222-2222-4222-8222-222222222222"
        val linkId2 = "33333333-3333-4333-8333-333333333333"
        val targetId = "44444444-4444-4444-8444-444444444444"

        // 1. JSON link creation with _updated_category_versions
        val jsonCreateClient = AisClient(
            FakeAisTransport { _, _, _, _ ->
                AisHttpResponse(
                    200,
                    """
                    {
                      "_embedded": {
                        "links": [{ "item_id": "$linkId1", "target_id": "$targetId" }]
                      },
                      "_updated_category_versions": {
                        "$cofId": 12
                      }
                    }
                    """.trimIndent(),
                )
            },
            "https://sim.test/ais",
        )
        val jsonCreateResult = jsonCreateClient.createLinkWithVersions(cofId, targetId, name = "Blue Shirt")
        assertEquals(linkId1, jsonCreateResult.value)
        assertEquals(mapOf(cofId to 12), jsonCreateResult.updatedCategoryVersions)

        // 2. LLSD XML link creation with _updated_category_versions
        val xmlCreateBody = Llsd.toXml(
            mapOf(
                "_embedded" to mapOf(
                    "links" to mapOf(
                        linkId2 to mapOf("item_id" to UUID.fromString(linkId2)),
                    ),
                ),
                "_updated_category_versions" to mapOf(cofId to 13),
            ),
        )
        val xmlCreateClient = AisClient(
            FakeAisTransport { _, _, _, _ -> AisHttpResponse(200, xmlCreateBody) },
            "https://sim.test/ais",
        )
        val xmlCreateResult = xmlCreateClient.createLinkWithVersions(cofId, targetId, name = "Red Pants")
        assertEquals(linkId2, xmlCreateResult.value)
        assertEquals(mapOf(cofId to 13), xmlCreateResult.updatedCategoryVersions)

        // 3. JSON item deletion with _updated_category_versions
        val jsonDeleteClient = AisClient(
            FakeAisTransport { _, _, _, _ ->
                AisHttpResponse(200, """{"_updated_category_versions":{"$cofId":14}}""")
            },
            "https://sim.test/ais",
        )
        val jsonDeleteResult = jsonDeleteClient.deleteItemWithVersions(linkId1)
        assertTrue(jsonDeleteResult.value)
        assertEquals(mapOf(cofId to 14), jsonDeleteResult.updatedCategoryVersions)

        // 4. LLSD XML item deletion with _updated_category_versions
        val xmlDeleteBody = Llsd.toXml(mapOf("_updated_category_versions" to mapOf(cofId to 15)))
        val xmlDeleteClient = AisClient(
            FakeAisTransport { _, _, _, _ -> AisHttpResponse(200, xmlDeleteBody) },
            "https://sim.test/ais",
        )
        val xmlDeleteResult = xmlDeleteClient.deleteItemWithVersions(linkId2)
        assertTrue(xmlDeleteResult.value)
        assertEquals(mapOf(cofId to 15), xmlDeleteResult.updatedCategoryVersions)
    }

    @Test
    fun wearTakeOffAndWearOutfitFolderPostUpdatedCofVersionAndRetryOnceOnMismatch() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()
        val shapeId = UUID.randomUUID()
        val shirtId = UUID.randomUUID()
        val jacketId = UUID.randomUUID()
        val pantsId = UUID.randomUUID()

        val serverCofVersion = AtomicInteger(5)
        val rejectNextBakeAsMismatch = java.util.concurrent.atomic.AtomicBoolean(false)
        val bakePosts = CopyOnWriteArrayList<Int>()
        val bakeSignal = TestSignal()
        val fetchCofCalls = AtomicInteger(0)

        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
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
                            "UpdateAvatarAppearance" to "http://sim.test/ssa-bake",
                        ),
                    ).toByteArray(),
                )

                url == "http://sim.test/fetch" -> {
                    val req = Llsd.parseXml(body).asLlsdMap()
                    val requestedId = ((req?.get("folders") as? List<*>)?.firstOrNull().asLlsdMap()?.get("folder_id") as? UUID) ?: cofId
                    if (requestedId == cofId) {
                        fetchCofCalls.incrementAndGet()
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to cofId,
                                            "version" to serverCofVersion.get(),
                                            "categories" to emptyList<Any>(),
                                            "items" to emptyList<Any>(),
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    } else {
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to outfitId,
                                            "version" to 1,
                                            "categories" to emptyList<Any>(),
                                            "items" to listOf(
                                                mapOf(
                                                    "item_id" to jacketId,
                                                    "parent_id" to outfitId,
                                                    "name" to "Outfit Jacket",
                                                    "type" to 5,
                                                    "inv_type" to 18,
                                                    "asset_id" to UUID.randomUUID(),
                                                    "flags" to WearableType.JACKET.code,
                                                ),
                                                mapOf(
                                                    "item_id" to pantsId,
                                                    "parent_id" to outfitId,
                                                    "name" to "Outfit Pants",
                                                    "type" to 5,
                                                    "inv_type" to 18,
                                                    "asset_id" to UUID.randomUUID(),
                                                    "flags" to WearableType.PANTS.code,
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }
                }

                url.startsWith("http://sim.test/ais/category/$cofId?tid=") -> {
                    val nextVer = serverCofVersion.incrementAndGet()
                    val newLinkId = UUID.randomUUID().toString()
                    HttpResponse(
                        200,
                        """{"_embedded":{"links":[{"item_id":"$newLinkId"}]},"_updated_category_versions":{"$cofId":$nextVer}}""".toByteArray(),
                    )
                }

                url == "http://sim.test/ssa-bake" -> {
                    val map = Llsd.parseXml(body).asLlsdMap()
                    val postedVer = (map?.get("cof_version") as? Number)?.toInt() ?: -1
                    bakePosts += postedVer
                    bakeSignal.signal()
                    if (rejectNextBakeAsMismatch.compareAndSet(true, false) || postedVer != serverCofVersion.get()) {
                        HttpResponse(
                            200,
                            Llsd.toXml(mapOf("success" to false, "error" to "cof_version mismatch")).toByteArray(),
                        )
                    } else {
                        HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                    }
                }

                else -> HttpResponse(404, ByteArray(0))
            }

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                    val nextVer = serverCofVersion.incrementAndGet()
                    HttpResponse(
                        200,
                        """{"_updated_category_versions":{"$cofId":$nextVer}}""".toByteArray(),
                    )
                }

                method == "POST" -> post(url, body ?: ByteArray(0), contentType ?: "application/octet-stream", headers, timeoutMs, maxResponseBytes)

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(fakeHttp, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim,
                        rootId,
                        cofId,
                        cofInitialVersion = 5,
                        extraFolders = listOf(InventoryFolder(outfitId, rootId, "Evening Outfit", 47, 1)),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "UpdateAvatarAppearance cap") { "UpdateAvatarAppearance" in it }

                // Seed base shape so mandatory bodypart exists
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID())),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "SHAPE worn") { WearableType.SHAPE in it }

                // 1. wearItem -> AISv3 increments version to 6 -> UpdateAvatarAppearance receives cof_version=6
                val shirt = InventoryItem(shirtId, rootId, "Green Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))
                bakeSignal.awaitCondition(what = "bakePosts size >= 1") { bakePosts.size >= 1 }
                assertEquals(listOf(6), bakePosts.toList())
                assertEquals(6, session.inventory.value.folders[cofId]?.version)
                // SSA active -> syncAppearanceToGrid must NOT send AgentSetAppearance
                assertFalse("SSA grid must skip AgentSetAppearance in syncAppearanceToGrid", sim.received.any { it == Msg.AgentSetAppearance })

                // 2. takeOffWearable -> AISv3 deletes link and increments version to 7 -> UpdateAvatarAppearance receives cof_version=7
                assertTrue(session.takeOffWearable(WearableType.SHIRT))
                bakeSignal.awaitCondition(what = "bakePosts size >= 2") { bakePosts.size >= 2 }
                assertEquals(listOf(6, 7), bakePosts.toList())
                assertEquals(7, session.inventory.value.folders[cofId]?.version)

                // 3. wearOutfitFolder -> batches jacket, pants, and outfit folder links into 1 POST (version 8) and triggers ONE bake with cof_version=8
                bakePosts.clear()
                assertTrue(session.wearOutfitFolder(outfitId, replace = true))
                bakeSignal.awaitCondition(what = "outfit bakePosts size >= 1") { bakePosts.size >= 1 }
                assertEquals(1, bakePosts.size)
                assertEquals(8, bakePosts[0])
                assertEquals(8, session.inventory.value.folders[cofId]?.version)

                // 4. Version mismatch retry: simulate server drift to version 14 -> first POST fails, fetches COF, retries once with 14
                bakePosts.clear()
                val fetchesBefore = fetchCofCalls.get()
                serverCofVersion.set(14)
                rejectNextBakeAsMismatch.set(true)
                val retrySuccess = session.requestServerSideBake()
                assertTrue("Retry after COF refresh must succeed", retrySuccess)
                assertEquals("Should POST stale version then refreshed version once", listOf(8, 14), bakePosts.toList())
                assertEquals("Should fetch COF once on mismatch", fetchesBefore + 1, fetchCofCalls.get())
                assertEquals(14, session.inventory.value.folders[cofId]?.version)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun transmitWornWearablesSendsZeroAgentWearablesUpdateAndFullNullUuidAgentIsNowWearing() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val fakeHttp = object : Http {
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

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(fakeHttp, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest)
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = emptyList(),
                    ),
                )
                // Send a follow-up reliable packet on the same circuit so we deterministically know
                // the empty AgentWearablesUpdate has been processed by ViewerSession before wearItem().
                sim.inject(
                    Outgoing(
                        Msg.MoneyBalanceReply,
                        WireWriter().uuid(sim.agent).uuid(UUID(0, 0)).bool(true).s32(0).s32(0).s32(0).str1("").toByteArray(),
                        true,
                    ),
                )
                val _ = session.balance.awaitState(what = "balance sentinel after empty wearables sync") { it == 0 }
                val shirt = InventoryItem(UUID.randomUUID(), rootId, "T-Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))

                val wearingPktBody = sim.awaitPacket(Msg.AgentIsNowWearing)
                assertEquals(
                    "Client must send zero outbound AgentWearablesUpdate (Low 382) packets",
                    0,
                    sim.received.count { it == Msg.AgentWearablesUpdate },
                )

                val slots = decodeAgentIsNowWearing(wearingPktBody)
                assertEquals("AgentIsNowWearing must include all WearableType slots", WearableType.entries.size, slots.size)
                assertEquals(shirt.id, slots[WearableType.SHIRT.code])
                for (type in WearableType.entries) {
                    if (type != WearableType.SHIRT) {
                        assertEquals("Unworn slot ${type.name} must carry NULL_UUID", Messages.NULL_UUID, slots[type.code])
                    }
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun syncAppearanceToGridPreservesCachedBakedTextureEntryWhenSsaIsAbsent() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val fakeHttp = object : Http {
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

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(fakeHttp, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                assertFalse(session.capabilities.value.containsKey("UpdateAvatarAppearance"))

                val cachedBakedTe = byteArrayOf(
                    0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x08,
                    0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10,
                )
                session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = cachedBakedTe,
                    visualParams = byteArrayOf(128.toByte(), 100.toByte()),
                    appearanceVersion = 1,
                    cofVersion = 2,
                    hoverHeight = Vec3.ZERO,
                )

                session.syncAppearanceToGrid()
                val appearancePktBody = sim.awaitPacket(Msg.AgentSetAppearance)
                val sentTe = decodeAgentSetAppearanceTextureEntry(appearancePktBody)
                assertArrayEquals(
                    "Non-SSA syncAppearanceToGrid must preserve cached baked TextureEntry bytes",
                    cachedBakedTe,
                    sentTe,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun aisAddAndDeleteWithoutCofVersionRefreshCofBeforeSsaBake() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val shapeId = UUID.randomUUID()
        val shirtId = UUID.randomUUID()
        val shirtLinkId = UUID.randomUUID()

        val serverCofVersion = AtomicInteger(5)
        val serverCofItems = CopyOnWriteArrayList<Map<String, Any>>()
        val events = CopyOnWriteArrayList<String>()
        val bakePosts = CopyOnWriteArrayList<Int>()
        val bakeSignal = TestSignal()

        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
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
                            "UpdateAvatarAppearance" to "http://sim.test/ssa-bake",
                        ),
                    ).toByteArray(),
                )

                url == "http://sim.test/fetch" -> {
                    val ver = serverCofVersion.get()
                    events += "FETCH_COF:$ver"
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to cofId,
                                        "version" to ver,
                                        "categories" to emptyList<Any>(),
                                        "items" to serverCofItems.toList(),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )
                }

                url.startsWith("http://sim.test/ais/category/$cofId?tid=") -> {
                    val nextVer = serverCofVersion.incrementAndGet()
                    events += "AIS_ADD:$nextVer"
                    serverCofItems += mapOf(
                        "item_id" to shirtLinkId,
                        "parent_id" to cofId,
                        "name" to "No-Version Shirt",
                        "desc" to "",
                        "type" to ViewerSession.AT_LINK,
                        "inv_type" to 18,
                        "flags" to WearableType.SHIRT.code,
                        "asset_id" to shirtId,
                    )
                    // Omit _updated_category_versions from AISv3 response.
                    HttpResponse(
                        200,
                        """{"_embedded":{"links":[{"item_id":"$shirtLinkId"}]}}""".toByteArray(),
                    )
                }

                url == "http://sim.test/ssa-bake" -> {
                    val map = Llsd.parseXml(body).asLlsdMap()
                    val postedVer = (map?.get("cof_version") as? Number)?.toInt() ?: -1
                    events += "SSA_BAKE:$postedVer"
                    bakePosts += postedVer
                    bakeSignal.signal()
                    HttpResponse(200, Llsd.toXml(mapOf("success" to (postedVer == serverCofVersion.get()))).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                    val deletedId = url.substringAfterLast('/')
                    serverCofItems.removeIf { it["item_id"].toString() == deletedId }
                    val nextVer = serverCofVersion.incrementAndGet()
                    events += "AIS_DELETE_404:$nextVer"
                    // Return HTTP 404 (treated as idempotent AISv3 success with empty versions).
                    HttpResponse(404, ByteArray(0))
                }

                method == "POST" -> post(url, body ?: ByteArray(0), contentType ?: "application/octet-stream", headers, timeoutMs, maxResponseBytes)

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(fakeHttp, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId, cofInitialVersion = 5))
                val _ = session.capabilities.awaitState(what = "UpdateAvatarAppearance cap") { "UpdateAvatarAppearance" in it }

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID())),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "SHAPE worn") { WearableType.SHAPE in it }
                session.fetchInventoryFolder(cofId)
                events.clear()
                bakePosts.clear()

                // 1) wearItem where AISv3 omits _updated_category_versions -> must refresh COF before posting SSA bake with version 6.
                val shirt = InventoryItem(shirtId, rootId, "No-Version Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))
                bakeSignal.awaitCondition(what = "bakePosts size >= 1 after AIS add") { bakePosts.size >= 1 }
                assertEquals(listOf(6), bakePosts.toList())
                assertEquals(6, session.inventory.value.folders[cofId]?.version)
                val addIdx = events.indexOf("AIS_ADD:6")
                val addFetchIdx = events.indexOf("FETCH_COF:6")
                val addBakeIdx = events.indexOf("SSA_BAKE:6")
                assertTrue("COF refresh must occur between AIS add and SSA bake: $events", addIdx in 0 until addFetchIdx && addFetchIdx < addBakeIdx)

                // 2) takeOffWearable where AISv3 delete returns HTTP 404 (empty versions) -> must refresh COF before posting SSA bake with version 7.
                events.clear()
                bakePosts.clear()
                assertTrue(session.takeOffWearable(WearableType.SHIRT))
                bakeSignal.awaitCondition(what = "bakePosts size >= 1 after AIS 404 delete") { bakePosts.size >= 1 }
                assertEquals(listOf(7), bakePosts.toList())
                assertEquals(7, session.inventory.value.folders[cofId]?.version)
                val delIdx = events.indexOf("AIS_DELETE_404:7")
                val delFetchIdx = events.indexOf("FETCH_COF:7")
                val delBakeIdx = events.indexOf("SSA_BAKE:7")
                assertTrue("COF refresh must occur between AIS 404 delete and SSA bake: $events", delIdx in 0 until delFetchIdx && delFetchIdx < delBakeIdx)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
