package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.tools.ActiveGesture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class GestureCofSyncAndOutfitReconciliationTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000101")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000102")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000103")
    private val gesturesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000104")
    private val clothingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000107")
    private val savedOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000105")
    private val targetOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000106")
    private val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000000190")
    private val libraryGesturesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000191")

    private data class RecordedCall(
        val method: String,
        val url: String,
        val body: String?,
    )

    private data class RecordedLinkRequest(
        val parentFolderId: String,
        val targetId: String,
        val assetType: Int,
        val invType: Int,
        val name: String,
    )

    private fun testItem(
        id: UUID = UUID.randomUUID(),
        parentId: UUID = gesturesFolderId,
        name: String = "Item",
        assetType: Int = ViewerSession.AT_GESTURE,
        invType: Int = 20,
        description: String = "",
        assetId: UUID? = UUID.randomUUID(),
        flags: Int = 0,
    ) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = invType,
        description = description,
        assetId = assetId,
        flags = flags,
    )

    private fun testLogin(sim: FakeSim, sessionId: UUID = UUID.randomUUID()): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = sessionId.toString(),
        secureSessionId = "",
        circuitCode = 142,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Gesture",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256000,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
            InventoryFolder(gesturesFolderId, rootId, "Gestures", 21, 1),
            InventoryFolder(clothingFolderId, rootId, "Clothing", 5, 1),
            InventoryFolder(savedOutfitId, myOutfitsId, "Saved Outfit", 47, 1),
            InventoryFolder(targetOutfitId, myOutfitsId, "Target Outfit", 47, 1),
        ),
        libraryRootId = libraryRootId.toString(),
        librarySkeleton = listOf(
            InventoryFolder(libraryRootId, UUID(0, 0), "Library", 8, 1),
            InventoryFolder(libraryGesturesFolderId, libraryRootId, "Library Gestures", 21, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun testHttp(
        calls: CopyOnWriteArrayList<RecordedCall>,
        createdLinksOut: CopyOnWriteArrayList<RecordedLinkRequest> = CopyOnWriteArrayList(),
        deletedItemIdsOut: CopyOnWriteArrayList<String> = CopyOnWriteArrayList(),
        folderItems: Map<UUID, List<InventoryItem>> = emptyMap(),
    ): Http = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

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
        ): HttpResponse {
            val bodyStr = body?.toString(Charsets.UTF_8)
            calls += RecordedCall(method, url, bodyStr)
            return when {
                method == "POST" && url == "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "InventoryAPIv3" to "http://sim.test/ais",
                            "FetchInventoryDescendents2" to "http://sim.test/fetch",
                            "UpdateAvatarAppearance" to "http://sim.test/bake",
                        ),
                    ).toByteArray(),
                )

                method == "POST" && url == "http://sim.test/fetch" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                    val requested = (req?.get("folders") as? List<*>).orEmpty().mapNotNull { entry ->
                        (entry as? Map<*, *>)?.get("folder_id") as? UUID
                    }
                    val respFolders = requested.map { fid ->
                        val items = folderItems[fid].orEmpty().map { item ->
                            mapOf(
                                "item_id" to item.id,
                                "parent_id" to fid,
                                "name" to item.name,
                                "type" to item.assetType,
                                "inv_type" to item.invType,
                                "asset_id" to (item.assetId ?: Messages.NULL_UUID),
                                "flags" to item.flags,
                                "desc" to item.description,
                            )
                        }
                        mapOf(
                            "folder_id" to fid,
                            "version" to 2,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to respFolders)).toByteArray())
                }

                method == "POST" && url.startsWith("http://sim.test/ais/category/") -> {
                    val parentFolderId = url.substringAfter("http://sim.test/ais/category/").substringBefore('?')
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                    val categories = (req?.get("categories") as? List<*>).orEmpty()
                    val links = (req?.get("links") as? List<*>).orEmpty()
                    val createdCategories = categories.map { entry ->
                        val m = entry as? Map<*, *>
                        val newCatId = UUID.randomUUID()
                        mapOf(
                            "category_id" to newCatId,
                            "name" to (m?.get("name") ?: "New Outfit"),
                            "type_default" to (m?.get("type_default") ?: 47),
                            "version" to 1,
                        )
                    }
                    val createdLinks = links.map { entry ->
                        val m = entry as? Map<*, *>
                        val targetId = m?.get("linked_id")?.toString().orEmpty()
                        val assetType = (m?.get("type") as? Number)?.toInt() ?: -1
                        val invType = (m?.get("inv_type") as? Number)?.toInt() ?: -1
                        val name = m?.get("name")?.toString().orEmpty()
                        createdLinksOut += RecordedLinkRequest(
                            parentFolderId = parentFolderId,
                            targetId = targetId,
                            assetType = assetType,
                            invType = invType,
                            name = name,
                        )
                        mapOf(
                            "item_id" to UUID.randomUUID(),
                            "linked_id" to (m?.get("linked_id") ?: UUID.randomUUID()),
                            "name" to name,
                        )
                    }
                    val embedded = buildMap<String, Any> {
                        if (createdCategories.isNotEmpty()) put("categories", createdCategories)
                        if (createdLinks.isNotEmpty()) put("links", createdLinks)
                    }
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "_embedded" to embedded,
                                "_categories_state" to mapOf(parentFolderId to 3),
                            ),
                        ).toByteArray(),
                    )
                }

                method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                    val deletedId = url.substringAfter("http://sim.test/ais/item/").substringBefore('?')
                    deletedItemIdsOut += deletedId
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("_categories_state" to mapOf(cofId.toString() to 4))).toByteArray(),
                    )
                }

                method == "POST" && url == "http://sim.test/bake" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("success" to true, "cof_version" to 3)).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }
    }

    private fun decodeActivateGestureIds(sim: FakeSim): List<Pair<UUID, UUID>> = sim.packets
        .filter { (msgId, _) -> msgId == Msg.ActivateGestures }
        .flatMap { (_, body) ->
            val r = WireReader(body)
            val _ = r.uuid() // agentId
            val _ = r.uuid() // sessionId
            val _ = r.u32() // flags
            val count = r.u8()
            (0 until count).map {
                val itemId = r.uuid()
                val assetId = r.uuid()
                val _ = r.u32() // gestureFlags
                itemId to assetId
            }
        }

    private fun decodeDeactivateGestureIds(sim: FakeSim): List<UUID> = sim.packets
        .filter { (msgId, _) -> msgId == Msg.DeactivateGestures }
        .flatMap { (_, body) ->
            val r = WireReader(body)
            val _ = r.uuid() // agentId
            val _ = r.uuid() // sessionId
            val _ = r.u32() // flags
            val count = r.u8()
            (0 until count).map {
                val itemId = r.uuid()
                val _ = r.u32() // gestureFlags
                itemId
            }
        }

    private fun buildAgentWearablesUpdate(
        agentId: UUID,
        sessionId: UUID,
        wearables: List<Triple<UUID, UUID, Int>>,
    ): ByteArray {
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .u32(1L)
            .u8(wearables.size)
        for ((itemId, assetId, typeCode) in wearables) {
            w.uuid(itemId).uuid(assetId).u8(typeCode)
        }
        return w.toByteArray()
    }

    private suspend fun connectWithCapabilities(
        session: ViewerSession,
        sim: FakeSim,
        sessionId: UUID = UUID.randomUUID(),
    ) {
        session.connect(testLogin(sim, sessionId))
        val _ = sim.awaitPacket(Msg.CompleteAgentMovement)
        val _ = withTimeout(5_000L) {
            session.capabilities.first { it.containsKey("InventoryAPIv3") && it.containsKey("FetchInventoryDescendents2") }
        }
    }

    @Test
    fun activateGestureAddsCofLinkWithInvType20WithoutTriggeringAppearanceBake(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val gesture = testItem(
                    id = UUID(0x9100L, 1L),
                    parentId = gesturesFolderId,
                    name = "Wave Hello",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 1L),
                )
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val createdLinks = CopyOnWriteArrayList<RecordedLinkRequest>()
                val http = testHttp(
                    calls = calls,
                    createdLinksOut = createdLinks,
                    folderItems = mapOf(
                        cofId to emptyList(),
                        gesturesFolderId to listOf(gesture),
                    ),
                )

                val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                connectWithCapabilities(session, sim)
                session.fetchInventoryFolder(gesturesFolderId)
                session.fetchInventoryFolder(cofId)

                session.activateGesture(gesture)

                val _ = sim.awaitState(what = "ActivateGestures packet") {
                    decodeActivateGestureIds(sim).firstOrNull { it == (gesture.id to gesture.assetId) }
                }
                assertTrue(session.activeGestures.value.any { it.itemId == gesture.id })

                val cofEntries = withTimeout(5_000L) {
                    session.inventory.first { inv ->
                        inv.items[cofId].orEmpty().any {
                            it.assetType == ViewerSession.AT_LINK && it.assetId == gesture.id
                        }
                    }.items[cofId].orEmpty()
                }
                val cofLink = cofEntries.single { it.assetType == ViewerSession.AT_LINK && it.assetId == gesture.id }
                assertEquals(20, cofLink.invType)

                val recorded = createdLinks.single { it.parentFolderId == cofId.toString() && it.targetId == gesture.id.toString() }
                assertEquals(ViewerSession.AT_LINK, recorded.assetType)
                assertEquals(20, recorded.invType)
                assertEquals("Wave Hello", recorded.name)

                // Verify no appearance bake was triggered by toggling the gesture.
                delay(150L)
                assertTrue(
                    "Activating a gesture must not trigger SSA bake",
                    calls.none { it.url == "http://sim.test/bake" },
                )
                assertTrue(
                    "Activating a gesture must not send AgentSetAppearance",
                    sim.packets.none { (msgId, _) -> msgId == Msg.AgentSetAppearance },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun activateGestureSkipsCofLinkForLibraryGesture(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val libraryGesture = testItem(
                    id = UUID(0x9100L, 2L),
                    parentId = libraryGesturesFolderId,
                    name = "Library Cheer",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 2L),
                )
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val createdLinks = CopyOnWriteArrayList<RecordedLinkRequest>()
                val http = testHttp(
                    calls = calls,
                    createdLinksOut = createdLinks,
                    folderItems = mapOf(
                        cofId to emptyList(),
                        libraryGesturesFolderId to listOf(libraryGesture),
                    ),
                )

                val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                connectWithCapabilities(session, sim)
                session.fetchInventoryFolder(libraryGesturesFolderId)
                session.fetchInventoryFolder(cofId)

                session.activateGesture(libraryGesture)

                val _ = sim.awaitState(what = "ActivateGestures packet for library gesture") {
                    decodeActivateGestureIds(sim).firstOrNull { it == (libraryGesture.id to libraryGesture.assetId) }
                }
                assertTrue(session.activeGestures.value.any { it.itemId == libraryGesture.id })

                delay(150L)
                assertTrue(
                    "Library gestures must not create COF links",
                    createdLinks.none { it.parentFolderId == cofId.toString() },
                )
                assertTrue(
                    "COF must remain empty when activating a library gesture",
                    session.inventory.value.items[cofId].orEmpty().isEmpty(),
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun deactivateGestureRemovesMatchingCofLinksForTargetIdAndLinkIdWithoutBake(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val gestureA = testItem(
                    id = UUID(0x9100L, 3L),
                    parentId = gesturesFolderId,
                    name = "Clap",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 3L),
                )
                val gestureB = testItem(
                    id = UUID(0x9100L, 4L),
                    parentId = gesturesFolderId,
                    name = "Bow",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 4L),
                )
                val cofLinkA = testItem(
                    id = UUID(0x9200L, 3L),
                    parentId = cofId,
                    name = "Clap",
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = gestureA.id,
                )
                val cofLinkB = testItem(
                    id = UUID(0x9200L, 4L),
                    parentId = cofId,
                    name = "Bow",
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = gestureB.id,
                )
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val deletedIds = CopyOnWriteArrayList<String>()
                val http = testHttp(
                    calls = calls,
                    deletedItemIdsOut = deletedIds,
                    folderItems = mapOf(
                        cofId to listOf(cofLinkA, cofLinkB),
                        gesturesFolderId to listOf(gestureA, gestureB),
                    ),
                )

                val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                connectWithCapabilities(session, sim)
                session.fetchInventoryFolder(gesturesFolderId)
                session.fetchInventoryFolder(cofId)
                session._activeGestures.value = listOf(
                    ActiveGesture(itemId = gestureA.id, assetId = gestureA.assetId!!, name = gestureA.name),
                    ActiveGesture(itemId = gestureB.id, assetId = gestureB.assetId!!, name = gestureB.name),
                )

                // Deactivate gestureA by target ID and gestureB by its COF link ID.
                session.deactivateGesture(gestureA.id)
                session.deactivateGesture(cofLinkB.id)

                val _ = sim.awaitState(what = "DeactivateGestures packets") {
                    val ids = decodeDeactivateGestureIds(sim)
                    if (gestureA.id in ids && gestureB.id in ids) ids else null
                }
                assertTrue(session.activeGestures.value.isEmpty())

                val _ = withTimeout(5_000L) {
                    session.inventory.first { inv -> inv.items[cofId].orEmpty().isEmpty() }
                }
                assertTrue(cofLinkA.id.toString() in deletedIds)
                assertTrue(cofLinkB.id.toString() in deletedIds)

                delay(150L)
                assertTrue(
                    "Deactivating gestures must not trigger SSA bake",
                    calls.none { it.url == "http://sim.test/bake" },
                )
                assertTrue(
                    "Deactivating gestures must not send AgentSetAppearance",
                    sim.packets.none { (msgId, _) -> msgId == Msg.AgentSetAppearance },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultReplaceDeactivatesUnlinkedActiveGesturesAndRemovesNonIncomingCofLinks(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val unlinkedActiveGesture = testItem(
                    id = UUID(0x9100L, 10L),
                    parentId = gesturesFolderId,
                    name = "Unlinked Active",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 10L),
                )
                val linkedOldGesture = testItem(
                    id = UUID(0x9100L, 11L),
                    parentId = gesturesFolderId,
                    name = "Linked Old",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 11L),
                )
                val carriedGesture = testItem(
                    id = UUID(0x9100L, 12L),
                    parentId = gesturesFolderId,
                    name = "Carried Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 12L),
                )
                val newOutfitGesture = testItem(
                    id = UUID(0x9100L, 13L),
                    parentId = gesturesFolderId,
                    name = "Incoming Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 13L),
                )
                val linkedOldCofLink = testItem(
                    id = UUID(0x9200L, 11L),
                    parentId = cofId,
                    name = linkedOldGesture.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = linkedOldGesture.id,
                )
                val carriedCofLink = testItem(
                    id = UUID(0x9200L, 12L),
                    parentId = cofId,
                    name = carriedGesture.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = carriedGesture.id,
                )
                val targetCarriedLink = testItem(
                    id = UUID(0x9300L, 12L),
                    parentId = targetOutfitId,
                    name = carriedGesture.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = carriedGesture.id,
                )
                val targetNewLink = testItem(
                    id = UUID(0x9300L, 13L),
                    parentId = targetOutfitId,
                    name = newOutfitGesture.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = newOutfitGesture.id,
                )

                val calls = CopyOnWriteArrayList<RecordedCall>()
                val createdLinks = CopyOnWriteArrayList<RecordedLinkRequest>()
                val deletedIds = CopyOnWriteArrayList<String>()
                val http = testHttp(
                    calls = calls,
                    createdLinksOut = createdLinks,
                    deletedItemIdsOut = deletedIds,
                    folderItems = mapOf(
                        gesturesFolderId to listOf(unlinkedActiveGesture, linkedOldGesture, carriedGesture, newOutfitGesture),
                        cofId to listOf(linkedOldCofLink, carriedCofLink),
                        targetOutfitId to listOf(targetCarriedLink, targetNewLink),
                    ),
                )

                val sessionId = UUID.randomUUID()
                val baseShape = testItem(
                    id = UUID(0x9100L, 9L),
                    parentId = clothingFolderId,
                    name = "Base Shape",
                    assetType = 13,
                    invType = 18,
                    assetId = UUID(0xA100L, 9L),
                    flags = WearableType.SHAPE.code,
                )
                val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                connectWithCapabilities(session, sim, sessionId = sessionId)
                sim.inject(
                    Outgoing(
                        Msg.AgentWearablesUpdate,
                        buildAgentWearablesUpdate(
                            agentId = sim.agent,
                            sessionId = sessionId,
                            wearables = listOf(Triple(baseShape.id, baseShape.assetId!!, WearableType.SHAPE.code)),
                        ),
                        reliable = true,
                    ),
                )
                val _ = withTimeout(5_000L) {
                    session.wornWearables.first { it[WearableType.SHAPE]?.isNotEmpty() == true }
                }
                session.fetchInventoryFolder(gesturesFolderId)
                session.fetchInventoryFolder(cofId)
                session.fetchInventoryFolder(targetOutfitId)
                // Simulate pre-existing drift: unlinkedActiveGesture is active without a COF link.
                session._activeGestures.value = listOf(
                    ActiveGesture(unlinkedActiveGesture.id, unlinkedActiveGesture.assetId!!, unlinkedActiveGesture.name),
                    ActiveGesture(linkedOldGesture.id, linkedOldGesture.assetId!!, linkedOldGesture.name),
                    ActiveGesture(carriedGesture.id, carriedGesture.assetId!!, carriedGesture.name),
                )

                val result = session.wearOutfitFolderResult(targetOutfitId, replace = true)
                assertTrue("Expected outfit wear success, got $result", result is OutfitActionResult.Success)

                val deactivated = sim.awaitState(what = "DeactivateGestures for unlinked and linked old gestures") {
                    val ids = decodeDeactivateGestureIds(sim)
                    if (unlinkedActiveGesture.id in ids && linkedOldGesture.id in ids) ids else null
                }
                assertFalse("Carried gesture must not be deactivated", carriedGesture.id in deactivated)

                val activeIds = session.activeGestures.value.map { it.itemId }.toSet()
                assertEquals(setOf(carriedGesture.id, newOutfitGesture.id), activeIds)

                val _ = withTimeout(5_000L) {
                    session.inventory.first { inv ->
                        val cofTargetIds = inv.items[cofId].orEmpty()
                            .filter { it.assetType == ViewerSession.AT_LINK }
                            .mapNotNull { it.assetId }
                            .toSet()
                        cofTargetIds == setOf(carriedGesture.id, newOutfitGesture.id)
                    }
                }
                assertTrue(linkedOldCofLink.id.toString() in deletedIds)
                assertTrue(
                    createdLinks.any {
                        it.parentFolderId == cofId.toString() &&
                            it.targetId == newOutfitGesture.id.toString() &&
                            it.invType == 20
                    },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultExcludesInactiveCofGestureLinksAndAppendsUnlinkedActiveGestures(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val shirt = testItem(
                    id = UUID(0x9100L, 20L),
                    parentId = clothingFolderId,
                    name = "Blue Shirt",
                    assetType = 5,
                    invType = 18,
                    flags = 4, // SHIRT
                )
                val staleGesture = testItem(
                    id = UUID(0x9100L, 21L),
                    parentId = gesturesFolderId,
                    name = "Stale Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 21L),
                )
                val activeLinkedGesture = testItem(
                    id = UUID(0x9100L, 22L),
                    parentId = gesturesFolderId,
                    name = "Active Linked Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 22L),
                )
                val unlinkedActiveGesture = testItem(
                    id = UUID(0x9100L, 23L),
                    parentId = gesturesFolderId,
                    name = "Unlinked Active Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 23L),
                )
                val activeLibraryGesture = testItem(
                    id = UUID(0x9100L, 24L),
                    parentId = libraryGesturesFolderId,
                    name = "Active Library Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 24L),
                )
                val cofShirtLink = testItem(
                    id = UUID(0x9200L, 20L),
                    parentId = cofId,
                    name = shirt.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    assetId = shirt.id,
                    flags = 4,
                )
                val cofStaleGestureLink = testItem(
                    id = UUID(0x9200L, 21L),
                    parentId = cofId,
                    name = staleGesture.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = staleGesture.id,
                )
                val cofActiveGestureLink = testItem(
                    id = UUID(0x9200L, 22L),
                    parentId = cofId,
                    name = activeLinkedGesture.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = activeLinkedGesture.id,
                )

                val calls = CopyOnWriteArrayList<RecordedCall>()
                val createdLinks = CopyOnWriteArrayList<RecordedLinkRequest>()
                val http = testHttp(
                    calls = calls,
                    createdLinksOut = createdLinks,
                    folderItems = mapOf(
                        clothingFolderId to listOf(shirt),
                        gesturesFolderId to listOf(staleGesture, activeLinkedGesture, unlinkedActiveGesture),
                        libraryGesturesFolderId to listOf(activeLibraryGesture),
                        cofId to listOf(cofShirtLink, cofStaleGestureLink, cofActiveGestureLink),
                    ),
                )

                val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                connectWithCapabilities(session, sim)
                session.fetchInventoryFolder(clothingFolderId)
                session.fetchInventoryFolder(gesturesFolderId)
                session.fetchInventoryFolder(libraryGesturesFolderId)
                session.fetchInventoryFolder(cofId)
                session._activeGestures.value = listOf(
                    ActiveGesture(activeLinkedGesture.id, activeLinkedGesture.assetId!!, activeLinkedGesture.name),
                    ActiveGesture(unlinkedActiveGesture.id, unlinkedActiveGesture.assetId!!, unlinkedActiveGesture.name),
                    ActiveGesture(activeLibraryGesture.id, activeLibraryGesture.assetId!!, activeLibraryGesture.name),
                )

                val result = session.saveCurrentOutfitResult("Reconciled Look")
                assertTrue("Expected SaveOutfitResult.Success, got $result", result is SaveOutfitResult.Success)
                val newFolderId = (result as SaveOutfitResult.Success).folderId.toString()

                val savedFolderLinks = createdLinks.filter { it.parentFolderId == newFolderId }
                val savedTargetIds = savedFolderLinks.map { it.targetId }.toSet()
                assertEquals(
                    setOf(shirt.id.toString(), activeLinkedGesture.id.toString(), unlinkedActiveGesture.id.toString()),
                    savedTargetIds,
                )
                assertFalse("Inactive COF gesture link must be omitted", staleGesture.id.toString() in savedTargetIds)
                assertFalse("Active library gesture must be skipped", activeLibraryGesture.id.toString() in savedTargetIds)

                val activeLinkedReq = savedFolderLinks.single { it.targetId == activeLinkedGesture.id.toString() }
                assertEquals(20, activeLinkedReq.invType)
                val unlinkedReq = savedFolderLinks.single { it.targetId == unlinkedActiveGesture.id.toString() }
                assertEquals(20, unlinkedReq.invType)
                assertEquals("Unlinked Active Gesture", unlinkedReq.name)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceRemovesStaleGestureLinksAndAddsMissingActiveGestures(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val shirt = testItem(
                    id = UUID(0x9100L, 30L),
                    parentId = clothingFolderId,
                    name = "Green Shirt",
                    assetType = 5,
                    invType = 18,
                    flags = 4,
                )
                val staleGesture = testItem(
                    id = UUID(0x9100L, 31L),
                    parentId = gesturesFolderId,
                    name = "Turned Off Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 31L),
                )
                val activeLinkedGesture = testItem(
                    id = UUID(0x9100L, 32L),
                    parentId = gesturesFolderId,
                    name = "Still Active Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 32L),
                )
                val unlinkedActiveGesture = testItem(
                    id = UUID(0x9100L, 33L),
                    parentId = gesturesFolderId,
                    name = "Newly Active Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 33L),
                )
                val activeLibraryGesture = testItem(
                    id = UUID(0x9100L, 34L),
                    parentId = libraryGesturesFolderId,
                    name = "Library Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    assetId = UUID(0xA100L, 34L),
                )
                val cofShirtLink = testItem(
                    id = UUID(0x9200L, 30L),
                    parentId = cofId,
                    name = shirt.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    assetId = shirt.id,
                    flags = 4,
                )
                val cofStaleGestureLink = testItem(
                    id = UUID(0x9200L, 31L),
                    parentId = cofId,
                    name = staleGesture.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = staleGesture.id,
                )
                val cofActiveGestureLink = testItem(
                    id = UUID(0x9200L, 32L),
                    parentId = cofId,
                    name = activeLinkedGesture.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = activeLinkedGesture.id,
                )
                val savedShirtLink = testItem(
                    id = UUID(0x9400L, 30L),
                    parentId = savedOutfitId,
                    name = shirt.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    assetId = shirt.id,
                    flags = 4,
                )
                val savedStaleGestureLink = testItem(
                    id = UUID(0x9400L, 31L),
                    parentId = savedOutfitId,
                    name = staleGesture.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = staleGesture.id,
                )
                val savedActiveGestureLink = testItem(
                    id = UUID(0x9400L, 32L),
                    parentId = savedOutfitId,
                    name = activeLinkedGesture.name,
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = activeLinkedGesture.id,
                )

                val calls = CopyOnWriteArrayList<RecordedCall>()
                val createdLinks = CopyOnWriteArrayList<RecordedLinkRequest>()
                val deletedIds = CopyOnWriteArrayList<String>()
                val http = testHttp(
                    calls = calls,
                    createdLinksOut = createdLinks,
                    deletedItemIdsOut = deletedIds,
                    folderItems = mapOf(
                        clothingFolderId to listOf(shirt),
                        gesturesFolderId to listOf(staleGesture, activeLinkedGesture, unlinkedActiveGesture),
                        libraryGesturesFolderId to listOf(activeLibraryGesture),
                        cofId to listOf(cofShirtLink, cofStaleGestureLink, cofActiveGestureLink),
                        savedOutfitId to listOf(savedShirtLink, savedStaleGestureLink, savedActiveGestureLink),
                    ),
                )

                val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                connectWithCapabilities(session, sim)
                session.fetchInventoryFolder(clothingFolderId)
                session.fetchInventoryFolder(gesturesFolderId)
                session.fetchInventoryFolder(libraryGesturesFolderId)
                session.fetchInventoryFolder(cofId)
                session.fetchInventoryFolder(savedOutfitId)
                session._activeGestures.value = listOf(
                    ActiveGesture(activeLinkedGesture.id, activeLinkedGesture.assetId!!, activeLinkedGesture.name),
                    ActiveGesture(unlinkedActiveGesture.id, unlinkedActiveGesture.assetId!!, unlinkedActiveGesture.name),
                    ActiveGesture(activeLibraryGesture.id, activeLibraryGesture.assetId!!, activeLibraryGesture.name),
                )

                val result = session.updateCurrentOutfitInPlace(savedOutfitId)
                assertTrue("Expected OutfitActionResult.Success, got $result", result is OutfitActionResult.Success)

                val addedToSaved = createdLinks.filter { it.parentFolderId == savedOutfitId.toString() }
                assertEquals(1, addedToSaved.size)
                assertEquals(unlinkedActiveGesture.id.toString(), addedToSaved.single().targetId)
                assertEquals(20, addedToSaved.single().invType)
                assertEquals("Newly Active Gesture", addedToSaved.single().name)

                assertEquals(listOf(savedStaleGestureLink.id.toString()), deletedIds.toList())
            } finally {
                scope.cancel()
            }
        }
    }
}
