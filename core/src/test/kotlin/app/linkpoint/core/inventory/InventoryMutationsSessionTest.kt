package app.linkpoint.core.inventory

import app.linkpoint.core.FakeSim
import app.linkpoint.core.TestSignal
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.awaitState
import app.linkpoint.core.awaitStateValue
import app.linkpoint.core.createTestViewerSession
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.recordIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class InventoryMutationsSessionTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val texturesId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val notecardsId = UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val landmarksId = UUID.fromString("00000000-0000-4000-8000-000000000004")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-00000000000e")
    private val userFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000aa")
    private val childFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000bb")
    private val currentOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000048")

    private val landmarkItemId = UUID.fromString("10000000-0000-4000-8000-000000000001")
    private val landmarkAssetId = UUID.fromString("20000000-0000-4000-8000-000000000001")
    private val notecardItemId = UUID.fromString("10000000-0000-4000-8000-000000000002")
    private val notecardAssetId = UUID.fromString("20000000-0000-4000-8000-000000000002")
    private val wornItemId = UUID.fromString("10000000-0000-4000-8000-000000000003")

    private data class RecordedHttpCall(
        val method: String,
        val url: String,
        val body: String?,
        val contentType: String?,
        val headers: Map<String, String>,
    )

    private fun skeletonFolders() = listOf(
        InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
        InventoryFolder(texturesId, rootId, "Textures", 0, 1),
        InventoryFolder(notecardsId, rootId, "Notecards", 7, 1),
        InventoryFolder(landmarksId, rootId, "Landmarks", 3, 1),
        InventoryFolder(trashId, rootId, "Trash", 14, 1),
        InventoryFolder(currentOutfitId, rootId, "Current Outfit", 46, 1),
        InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
        InventoryFolder(userFolderId, rootId, "Projects", -1, 1),
        InventoryFolder(childFolderId, userFolderId, "Drafts", -1, 1),
    )

    private suspend fun syncInitialWearables(sim: FakeSim, session: ViewerSession) {
        val w = WireWriter()
            .uuid(sim.agent)
            .uuid(UUID.randomUUID())
            .u32(1L)
            .u8(1)
            .uuid(UUID.fromString("10000000-0000-4000-8000-0000000000fe"))
            .uuid(UUID.fromString("20000000-0000-4000-8000-0000000000fe"))
            .u8(WearableType.SHAPE.code)
        sim.inject(Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), reliable = true))
        val _ = session.wornWearables.awaitState(what = "initial worn shape") { WearableType.SHAPE in it }
    }

    private fun buildLogin(sim: FakeSim, seedUrl: String) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedUrl,
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = skeletonFolders(),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun buildTestHttp(
        includeAis: Boolean,
        aisWebDavStatusOverride: Int? = null,
        calls: MutableList<RecordedHttpCall>,
        aisCreatedFolderId: UUID = UUID.fromString("00000000-0000-4000-8000-0000000000cc"),
        hiddenInventoryFolders: () -> Set<UUID> = { emptySet() },
    ): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs)

        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs)

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            contentType: String?,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
            return when {
                url == "http://sim.test/seed" -> {
                    val caps = LinkedHashMap<String, String>().apply {
                        put("FetchInventoryDescendents2", "http://sim.test/inv")
                        put("ViewerAsset", "http://sim.test/asset")
                        if (includeAis) put("InventoryAPIv3", "http://sim.test/ais")
                    }
                    HttpResponse(200, Llsd.toXml(caps).toByteArray())
                }

                url == "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = when (folderId) {
                        landmarksId -> listOf(
                            mapOf(
                                "item_id" to landmarkItemId,
                                "parent_id" to landmarksId,
                                "name" to "Sandbox Plaza",
                                "type" to "landmark",
                                "desc" to "Main plaza landing point",
                                "shadow_id" to shadowId(landmarkAssetId),
                            ),
                        )

                        notecardsId -> listOf(
                            mapOf(
                                "item_id" to notecardItemId,
                                "parent_id" to notecardsId,
                                "name" to "Welcome Guide",
                                "type" to 7,
                                "inv_type" to 7,
                                "desc" to "UTF-8 guide",
                                "asset_id" to notecardAssetId,
                            ),
                        )

                        currentOutfitId -> listOf(
                            mapOf(
                                "item_id" to wornItemId,
                                "parent_id" to currentOutfitId,
                                "name" to "Worn Shirt",
                                "type" to 5,
                                "inv_type" to 18,
                                "desc" to "",
                                "asset_id" to UUID.fromString("20000000-0000-4000-8000-000000000003"),
                            ),
                        )

                        else -> emptyList()
                    }
                    val categories = skeletonFolders()
                        .filter { it.parentId == folderId && it.id !in hiddenInventoryFolders() }
                        .map {
                            mapOf(
                                "category_id" to it.id,
                                "parent_id" to folderId,
                                "name" to it.name,
                                // The simulator may omit the system type from a legacy fetch response.
                                "type_default" to -1,
                                "version" to 1,
                            )
                        }
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to folderId,
                                "owner_id" to UUID.randomUUID(),
                                "version" to 1,
                                "descendents" to categories.size + items.size,
                                "categories" to categories,
                                "items" to items,
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                url.startsWith("http://sim.test/asset?notecard_id=") -> {
                    val payload = NotecardParser.encodeLindenNotecard("Hello from Second Life!\nUTF-8 symbols: Ω ≈ √ 🚀")
                    HttpResponse(200, payload)
                }

                url.startsWith("http://sim.test/ais/") -> {
                    if (aisWebDavStatusOverride != null) {
                        HttpResponse(aisWebDavStatusOverride, "Unsupported".toByteArray())
                    } else if (method == "POST") {
                        val parentFromPath = url.substringAfter("/category/").substringBefore("?")
                        val reqText = body?.toString(Charsets.UTF_8).orEmpty()
                        val respXml = if (reqText.contains("<key>links</key>") || reqText.contains("\"links\"")) {
                            val requestedLinks = (Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>)
                                ?.get("links") as? List<*>
                            val embeddedLinks = linkedMapOf<String, Map<String, Any>>()
                            if (!requestedLinks.isNullOrEmpty()) {
                                for (entry in requestedLinks) {
                                    val newLinkId = UUID.randomUUID()
                                    val linkedId = (entry as? Map<*, *>)?.get("linked_id") as? UUID
                                    val linkMap = linkedMapOf<String, Any>("item_id" to newLinkId)
                                    if (linkedId != null) {
                                        linkMap["linked_id"] = linkedId
                                    }
                                    embeddedLinks[newLinkId.toString()] = linkMap
                                }
                            } else {
                                val newLinkId = UUID.randomUUID()
                                embeddedLinks[newLinkId.toString()] = mapOf("item_id" to newLinkId)
                            }
                            Llsd.toXml(
                                mapOf(
                                    "category_id" to UUID.fromString(parentFromPath),
                                    "_embedded" to mapOf(
                                        "links" to embeddedLinks,
                                    ),
                                ),
                            )
                        } else {
                            Llsd.toXml(
                                mapOf(
                                    "category_id" to UUID.fromString(parentFromPath),
                                    "_embedded" to mapOf(
                                        "categories" to mapOf(
                                            aisCreatedFolderId.toString() to mapOf(
                                                "category_id" to aisCreatedFolderId,
                                                "name" to "AIS Created",
                                            ),
                                        ),
                                    ),
                                ),
                            )
                        }
                        HttpResponse(201, respXml.toByteArray(Charsets.UTF_8))
                    } else {
                        HttpResponse(200, Llsd.toXml(mapOf("status" to "ok")).toByteArray(Charsets.UTF_8))
                    }
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
    }

    private fun shadowId(assetId: UUID): UUID {
        val key = UUID.fromString("3c115e51-04f4-523c-9fa6-98aff1034730")
        return UUID(assetId.mostSignificantBits xor key.mostSignificantBits, assetId.leastSignificantBits xor key.leastSignificantBits)
    }

    @Test
    fun capsWantedRequestsInventoryApiV3() {
        assertTrue("Caps.WANTED must request InventoryAPIv3", "InventoryAPIv3" in Caps.WANTED)
    }

    @Test
    fun aisV3MutationsPersistOverHttpAndRefreshInventoryStateWithoutUdpPackets(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                // Fetch root, landmarks, and notecards
                session.fetchInventoryFolder(rootId)
                session.fetchInventoryFolder(landmarksId)
                session.fetchInventoryFolder(notecardsId)

                // Verify skeleton system folder typeDefault was preserved despite fetch returning -1
                assertEquals(14, session.inventory.value.folders[trashId]?.typeDefault)
                assertEquals(0, session.inventory.value.folders[texturesId]?.typeDefault)

                // Cross-folder search across loaded folders & items
                assertEquals(listOf("Drafts"), session.inventory.value.searchFolders("draft").map { it.name })
                assertEquals(listOf("Sandbox Plaza"), session.inventory.value.searchItems("plaza").map { it.name })
                assertEquals(listOf("Welcome Guide"), session.inventory.value.searchItems("UTF-8").map { it.name })
                val landmark = session.inventory.value.items[landmarksId]!!.single()
                assertEquals(3, landmark.assetType)
                assertEquals(3, landmark.invType)
                assertEquals(landmarkAssetId, landmark.assetId)

                // 1. Create folder via AISv3 POST
                val createdId = session.createInventoryFolderAsync(userFolderId, "AIS Subfolder")
                assertEquals(UUID.fromString("00000000-0000-4000-8000-0000000000cc"), createdId)
                assertEquals("AIS Subfolder", session.inventory.value.folders[createdId]?.name)
                assertEquals(userFolderId, session.inventory.value.folders[createdId]?.parentId)
                assertEquals(-1, session.inventory.value.folders[createdId]?.typeDefault)

                // 2. Rename folder & item via AISv3 PATCH
                session.renameInventoryFolderAsync(createdId, "AIS Renamed Folder")
                assertEquals("AIS Renamed Folder", session.inventory.value.folders[createdId]?.name)

                session.renameInventoryItemAsync(notecardItemId, "Updated Welcome Guide")
                assertEquals(
                    "Updated Welcome Guide",
                    session.inventory.value.items[notecardsId]?.single()?.name,
                )

                // 3. Move item to user folder via AISv3 MOVE
                session.moveInventoryItemAsync(notecardItemId, createdId)
                assertTrue(session.inventory.value.items[notecardsId].orEmpty().isEmpty())
                assertEquals(
                    listOf(notecardItemId),
                    session.inventory.value.items[createdId].orEmpty().map { it.id },
                )

                // 4. Move item & folder to Trash first, then purge Trash via AISv3 DELETE .../children
                session.trashInventoryItemAsync(landmarkItemId)
                assertTrue(session.inventory.value.isItemInTrash(session.inventory.value.items[trashId]!!.single()))

                session.trashInventoryFolderAsync(createdId)
                assertTrue(session.inventory.value.isFolderInTrash(createdId))

                session.purgeInventoryFolderAsync(trashId)
                assertNull("Purging Trash must remove trashed subfolders", session.inventory.value.folders[createdId])
                assertTrue("Purging Trash must clear Trash items", session.inventory.value.items[trashId].orEmpty().isEmpty())
                assertNotNull("Trash system folder itself must remain", session.inventory.value.folders[trashId])

                // Verify AISv3 HTTP endpoints were called with LLSD-XML and zero UDP inventory mutation packets were sent
                val aisCalls = calls.filter { it.url.startsWith("http://sim.test/ais/") }
                val createCall = aisCalls.single { it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$userFolderId?tid=") }
                assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, createCall.contentType)
                UUID.fromString(createCall.url.substringAfter("?tid="))
                val createMap = Llsd.parseXml(createCall.body!!).asLlsdMap()!!
                assertEquals("AIS Subfolder", createMap["categories"].asLlsdList()!!.single().asLlsdMap()!!["name"])

                val categoryPatches = aisCalls.filter { it.method == "PATCH" && it.url.endsWith("/category/$createdId") }
                assertEquals(2, categoryPatches.size)
                assertTrue(categoryPatches.all { it.contentType == AisClient.CONTENT_TYPE_LLSD_XML })
                assertTrue(categoryPatches.any { Llsd.parseXml(it.body!!).asLlsdMap()!!["name"] == "AIS Renamed Folder" })
                assertTrue(categoryPatches.any { Llsd.parseXml(it.body!!).asLlsdMap()!!["parent_id"] == trashId })

                val itemPatches = aisCalls.filter { it.method == "PATCH" && it.url.endsWith("/item/$notecardItemId") }
                assertEquals(2, itemPatches.size)
                assertTrue(itemPatches.all { it.contentType == AisClient.CONTENT_TYPE_LLSD_XML })
                assertTrue(itemPatches.any { Llsd.parseXml(it.body!!).asLlsdMap()!!["name"] == "Updated Welcome Guide" })
                assertTrue(itemPatches.any { Llsd.parseXml(it.body!!).asLlsdMap()!!["parent_id"] == createdId })

                assertTrue("AISv3 mutations must not send WebDAV MOVE", aisCalls.none { it.method == "MOVE" })
                assertTrue(aisCalls.any { it.method == "DELETE" && it.url.endsWith("/category/$trashId/children") })

                val udpMutationIds = setOf(
                    Msg.CreateInventoryFolder,
                    Msg.UpdateInventoryFolder,
                    Msg.MoveInventoryFolder,
                    Msg.RemoveInventoryFolder,
                    Msg.MoveInventoryItem,
                    Msg.RemoveInventoryItem,
                    Msg.PurgeInventoryDescendents,
                )
                assertTrue(
                    "AISv3 session should not send UDP mutation packets when AISv3 succeeds",
                    sim.received.none { it in udpMutationIds },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun openSimWithoutAisV3FallsBackToRealUdpPacketsAndUpdatesState(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = false, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { it.containsKey("FetchInventoryDescendents2") }
                assertNull(session.capabilities.value["InventoryAPIv3"])

                session.fetchInventoryFolder(landmarksId)
                session.fetchInventoryFolder(notecardsId)

                // Create folder -> CreateInventoryFolder UDP
                val newFolderId = session.createInventoryFolderAsync(rootId, "OpenSim Gear")
                assertEquals("OpenSim Gear", session.inventory.value.folders[newFolderId]?.name)
                val _ = sim.awaitPacket(Msg.CreateInventoryFolder)

                // Rename folder -> UpdateInventoryFolder UDP
                session.renameInventoryFolderAsync(newFolderId, "OpenSim Outfits")
                assertEquals("OpenSim Outfits", session.inventory.value.folders[newFolderId]?.name)
                val _ = sim.awaitPacket(Msg.UpdateInventoryFolder)

                // Rename item -> MoveInventoryItem UDP (in-place)
                session.renameInventoryItemAsync(notecardItemId, "OpenSim Notes")
                assertEquals("OpenSim Notes", session.inventory.value.items[notecardsId]?.single()?.name)
                val _ = sim.awaitPacket(Msg.MoveInventoryItem)

                // Move folder to Trash -> MoveInventoryFolder UDP
                session.trashInventoryFolderAsync(newFolderId)
                assertEquals(trashId, session.inventory.value.folders[newFolderId]?.parentId)
                val _ = sim.awaitPacket(Msg.MoveInventoryFolder)

                // Permanent delete of a trashed folder purges its contents before removing it.
                session.removeInventoryFolderAsync(newFolderId)
                assertNull(session.inventory.value.folders[newFolderId])
                val _ = sim.awaitPacket(Msg.RemoveInventoryFolder)
                val purgeIndex = sim.received.indexOf(Msg.PurgeInventoryDescendents)
                val removeIndex = sim.received.indexOf(Msg.RemoveInventoryFolder)
                assertTrue(purgeIndex >= 0 && removeIndex > purgeIndex)

                session.trashInventoryItemAsync(notecardItemId)
                session.removeInventoryItemAsync(notecardItemId)
                assertTrue(session.inventory.value.items[trashId].orEmpty().isEmpty())
                val _ = sim.awaitPacket(Msg.RemoveInventoryItem)

                // Empty Trash -> PurgeInventoryDescendents UDP
                session.purgeInventoryFolderAsync(trashId)
                val _ = sim.awaitPacket(Msg.PurgeInventoryDescendents)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun refreshingFolderRemovesStaleSubtreesAndTheirCachedContents(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                var hiddenFolders = emptySet<UUID>()
                val http = buildTestHttp(
                    includeAis = false,
                    calls = CopyOnWriteArrayList(),
                    hiddenInventoryFolders = { hiddenFolders },
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { it.containsKey("FetchInventoryDescendents2") }

                session.fetchInventoryFolder(rootId)
                session.fetchInventoryFolder(userFolderId)
                session.fetchInventoryFolder(childFolderId)
                assertTrue(childFolderId in session.inventory.value.loaded)

                hiddenFolders = setOf(userFolderId)
                session.fetchInventoryFolder(rootId)

                val updated = session.inventory.value
                assertNull(updated.folders[userFolderId])
                assertNull(updated.folders[childFolderId])
                assertFalse(userFolderId in updated.loaded)
                assertFalse(childFolderId in updated.loaded)
                assertFalse(childFolderId in updated.items)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveOutfitUsesTheServerAssignedFolderId(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000dd")
                val http = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                val savedId = session.saveCurrentOutfitAs("Saved Outfit")

                assertEquals(serverFolderId, savedId)
                val savedFolder = session.inventory.value.folders[savedId]
                assertNotNull(savedFolder)
                assertEquals(myOutfitsId, savedFolder?.parentId)
                assertEquals(47, savedFolder?.typeDefault)
                assertFalse("Saved outfit folder (typeDefault == 47) must be mutable", savedFolder!!.isProtectedDefault)
                assertNull(session.inventory.value.items[savedId])
                assertFalse(savedId in session.inventory.value.loaded)

                val folderPost = calls.firstOrNull {
                    it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$myOutfitsId?tid=")
                }
                assertNotNull("Expected AISv3 folder creation POST", folderPost)
                val folderPostPayload = Llsd.parseXml(folderPost!!.body.orEmpty().toByteArray()).asLlsdMap()
                val createdCategory = folderPostPayload?.get("categories").asLlsdList()?.singleOrNull().asLlsdMap()
                assertEquals(47, createdCategory?.get("folder_type"))
                assertEquals(47, createdCategory?.get("type_default"))

                val itemLinkPosts = calls.filter {
                    it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$serverFolderId?tid=")
                }
                assertEquals(1, itemLinkPosts.size)
                val itemLinkEntry = Llsd.parseXml(itemLinkPosts.single().body.orEmpty().toByteArray())
                    .asLlsdMap()?.get("links").asLlsdList()?.singleOrNull().asLlsdMap()
                assertEquals(wornItemId, itemLinkEntry?.get("linked_id"))

                val cofLinkPosts = calls.filter {
                    it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$currentOutfitId?tid=")
                }
                assertEquals(1, cofLinkPosts.size)
                val cofLinkEntry = Llsd.parseXml(cofLinkPosts.single().body.orEmpty().toByteArray())
                    .asLlsdMap()?.get("links").asLlsdList()?.singleOrNull().asLlsdMap()
                assertEquals(serverFolderId, cofLinkEntry?.get("linked_id"))
                assertEquals(25, cofLinkEntry?.get("type"))

                val cofFolderLinks = session.inventory.value.items[currentOutfitId].orEmpty()
                    .filter { it.assetType == 25 }
                assertEquals(1, cofFolderLinks.size)
                assertEquals(serverFolderId, cofFolderLinks.single().assetId)
                assertEquals("Saved Outfit", cofFolderLinks.single().name)

                assertTrue(
                    "AISv3 outfit save must not send raw UDP LinkInventoryItem packets",
                    Msg.LinkInventoryItem !in sim.received,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveOutfitFallsBackToUdpWhenAisV3Returns405Or501WithoutDuplicateLinks(): Unit = runBlocking {
        for (status in listOf(405, 501)) {
            FakeSim().use { sim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                    val http = buildTestHttp(
                        includeAis = true,
                        aisWebDavStatusOverride = status,
                        calls = calls,
                    )
                    val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                    session.connect(buildLogin(sim, "http://sim.test/seed"))
                    val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                    val savedId = session.saveCurrentOutfitAs("Fallback Outfit $status")
                    assertNotNull(savedId)
                    assertEquals(47, session.inventory.value.folders[savedId]?.typeDefault)

                    val linkPackets = sim.awaitState(what = "2 LinkInventoryItem packets") {
                        sim.packets.filter { it.first == Msg.LinkInventoryItem }
                            .takeIf { it.size >= 2 }
                    }
                    assertEquals(
                        "HTTP $status fallback must emit exactly 1 item link + 1 COF base folder link",
                        2,
                        linkPackets.size,
                    )
                    val decoded = linkPackets.map { (_, body) ->
                        val r = WireReader(body)
                        r.uuid() // agentId
                        r.uuid() // sessionId
                        r.u32() // callbackId
                        val folderId = r.uuid()
                        r.uuid() // transactionId
                        val oldItemId = r.uuid()
                        val assetType = r.s8()
                        Triple(folderId, oldItemId, assetType)
                    }
                    assertTrue(Triple(savedId!!, wornItemId, 24) in decoded)
                    assertTrue(Triple(currentOutfitId, savedId, 25) in decoded)
                } finally {
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun saveOutfitWithoutCurrentOutfitFolderSavesWornWearablesSafely(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000ee")
                val http = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                val loginWithoutCof = buildLogin(sim, "http://sim.test/seed").copy(
                    inventorySkeleton = skeletonFolders().filterNot { it.id == currentOutfitId },
                )
                session.connect(loginWithoutCof)
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                val wornShapeId = UUID.fromString("10000000-0000-4000-8000-000000000055")
                val wornShapeAssetId = UUID.fromString("20000000-0000-4000-8000-000000000055")
                val w = WireWriter()
                w.uuid(sim.agent).uuid(UUID.randomUUID()).u32(1L).u8(1)
                w.uuid(wornShapeId).uuid(wornShapeAssetId).u8(WearableType.SHAPE.code)
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), reliable = true))
                val _ = session.wornWearables.awaitState(what = "worn SHAPE") { it.containsKey(WearableType.SHAPE) }

                val savedId = session.saveCurrentOutfitAs("No COF Outfit")

                assertEquals(serverFolderId, savedId)
                assertEquals(47, session.inventory.value.folders[savedId]?.typeDefault)
                val itemLinkPosts = calls.filter {
                    it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$serverFolderId?tid=")
                }
                assertEquals(1, itemLinkPosts.size)
                val itemLinkEntry = Llsd.parseXml(itemLinkPosts.single().body.orEmpty().toByteArray())
                    .asLlsdMap()?.get("links").asLlsdList()?.singleOrNull().asLlsdMap()
                assertEquals(wornShapeId, itemLinkEntry?.get("linked_id"))
                assertTrue(
                    "Missing COF must not attempt a COF base-outfit link update",
                    calls.none { it.url.contains("/category/$currentOutfitId") },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveOutfitBatches40WornItemsIntoSingleAisPost(): Unit = runBlocking {
        val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000df")
        val targetIds = (1..40).map { UUID.fromString("30000000-0000-4000-8000-0000000000%02x".format(it)) }
        val baseOutfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000099")
        val cofItems = buildList {
            // Base-outfit folder link (AT_LINK_FOLDER = 25) must be skipped.
            add(
                mapOf(
                    "item_id" to UUID.fromString("40000000-0000-4000-8000-0000000000ff"),
                    "parent_id" to currentOutfitId,
                    "name" to "Previous Outfit",
                    "type" to 25,
                    "inv_type" to 8,
                    "desc" to "",
                    "asset_id" to baseOutfitFolderId,
                ),
            )
            // 20 direct wearable/bodypart items (type 5 / 13) + 20 link items (type 24) whose targets must be unwrapped.
            targetIds.forEachIndexed { idx, targetId ->
                if (idx < 20) {
                    val assetType = if (idx % 2 == 0) 5 else 13
                    add(
                        mapOf(
                            "item_id" to targetId,
                            "parent_id" to currentOutfitId,
                            "name" to "Wearable $idx",
                            "type" to assetType,
                            "inv_type" to 0,
                            "desc" to "Desc $idx",
                            "asset_id" to UUID.fromString("50000000-0000-4000-8000-0000000000%02x".format(idx + 1)),
                        ),
                    )
                } else {
                    add(
                        mapOf(
                            "item_id" to UUID.fromString("40000000-0000-4000-8000-0000000000%02x".format(idx + 1)),
                            "parent_id" to currentOutfitId,
                            "name" to "Attachment $idx",
                            "type" to 24,
                            "inv_type" to 6,
                            "desc" to "Attach desc $idx",
                            "asset_id" to targetId,
                        ),
                    )
                }
            }
            // Duplicate link pointing to an already-included target must be deduplicated.
            add(
                mapOf(
                    "item_id" to UUID.fromString("40000000-0000-4000-8000-0000000000fe"),
                    "parent_id" to currentOutfitId,
                    "name" to "Duplicate Wearable 0",
                    "type" to 24,
                    "inv_type" to 18,
                    "desc" to "",
                    "asset_id" to targetIds.first(),
                ),
            )
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val baseHttp = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == currentOutfitId) {
                                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to currentOutfitId,
                                            "owner_id" to sim.agent,
                                            "version" to 1,
                                            "descendents" to cofItems.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to cofItems,
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val savedId = session.saveCurrentOutfitAs("40-Item Outfit")
                assertEquals(serverFolderId, savedId)

                val itemLinkPosts = calls.filter {
                    it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$serverFolderId?tid=")
                }
                val maxAllowedPosts = (40 + AisClient.MAX_LINKS_PER_BATCH - 1) / AisClient.MAX_LINKS_PER_BATCH
                assertTrue(
                    "Expected at most $maxAllowedPosts AIS POST(s) for 40 worn items, got ${itemLinkPosts.size}",
                    itemLinkPosts.size <= maxAllowedPosts,
                )
                assertEquals("40-item outfit save must batch into exactly 1 AIS POST", 1, itemLinkPosts.size)

                val postedLinks = Llsd.parseXml(itemLinkPosts.single().body.orEmpty().toByteArray())
                    .asLlsdMap()?.get("links").asLlsdList()
                    ?.mapNotNull { it.asLlsdMap() }
                    .orEmpty()
                assertEquals(40, postedLinks.size)
                val postedTargets = postedLinks.map { it["linked_id"] as UUID }
                assertEquals("All 40 linked_ids must be unique", 40, postedTargets.toSet().size)
                assertEquals("All 40 linked_ids must match expected targets", targetIds.toSet(), postedTargets.toSet())
                assertTrue("AT_LINK_FOLDER target must be excluded", baseOutfitFolderId !in postedTargets)
                assertTrue("All links must have assetType AT_LINK (24)", postedLinks.all { it["type"] == 24 })
                // Wearables (type 5 / 13) map to inv_type 18; attachments keep inv_type 6.
                val postedByTarget = postedLinks.associateBy { it["linked_id"] as UUID }
                assertTrue(targetIds.take(20).all { postedByTarget[it]?.get("inv_type") == 18 })
                assertTrue(targetIds.drop(20).all { postedByTarget[it]?.get("inv_type") == 6 })
                assertEquals("Wearable 0", postedByTarget[targetIds.first()]?.get("name"))
                assertEquals("Desc 0", postedByTarget[targetIds.first()]?.get("desc"))

                assertTrue(
                    "System message must report exact linked item count",
                    session.chat.value.any { it.text == "Saved outfit \"40-Item Outfit\" (40 linked items)" },
                )
                assertTrue(
                    "AISv3 outfit save must not send raw UDP LinkInventoryItem packets",
                    Msg.LinkInventoryItem !in sim.received,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveOutfitChunks65WornItemsIntoTwoAisPostsWithoutDuplicates(): Unit = runBlocking {
        val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000e1")
        val cofTargetIds = (1..60).map { UUID.fromString("31000000-0000-4000-8000-0000000000%02x".format(it)) }
        val extraWearableIds = (1..5).map { UUID.fromString("32000000-0000-4000-8000-0000000000%02x".format(it)) }
        val cofItems = cofTargetIds.mapIndexed { idx, targetId ->
            mapOf(
                "item_id" to UUID.fromString("41000000-0000-4000-8000-0000000000%02x".format(idx + 1)),
                "parent_id" to currentOutfitId,
                "name" to "COF Item $idx",
                "type" to 24,
                "inv_type" to 6,
                "desc" to "",
                "asset_id" to targetId,
            )
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val baseHttp = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == currentOutfitId) {
                                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to currentOutfitId,
                                            "owner_id" to sim.agent,
                                            "version" to 1,
                                            "descendents" to cofItems.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to cofItems,
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                // Inject 5 new worn wearables + 1 duplicate whose itemId is already in cofTargetIds.
                val wearableSlots = listOf(
                    WearableType.SHAPE,
                    WearableType.SKIN,
                    WearableType.HAIR,
                    WearableType.EYES,
                    WearableType.SHIRT,
                )
                val w = WireWriter()
                w.uuid(sim.agent).uuid(UUID.randomUUID()).u32(1L).u8(extraWearableIds.size + 1)
                extraWearableIds.forEachIndexed { idx, itemId ->
                    w.uuid(itemId)
                        .uuid(UUID.fromString("52000000-0000-4000-8000-0000000000%02x".format(idx + 1)))
                        .u8(wearableSlots[idx].code)
                }
                // Duplicate wearable overlapping with cofTargetIds[0] must not be sent twice.
                w.uuid(cofTargetIds.first())
                    .uuid(UUID.fromString("52000000-0000-4000-8000-0000000000ff"))
                    .u8(WearableType.PANTS.code)
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), reliable = true))
                val _ = session.wornWearables.awaitStateValue(what = "worn SHIRT") { it[WearableType.SHIRT] }

                val savedId = session.saveCurrentOutfitAs("65-Item Outfit")
                assertEquals(serverFolderId, savedId)

                val itemLinkPosts = calls.filter {
                    it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$serverFolderId?tid=")
                }
                val expectedChunks = (65 + AisClient.MAX_LINKS_PER_BATCH - 1) / AisClient.MAX_LINKS_PER_BATCH
                assertEquals("65-item outfit save must emit exactly ceil(65 / 50) = 2 AIS POSTs", expectedChunks, itemLinkPosts.size)

                val chunkTargetLists = itemLinkPosts.map { post ->
                    Llsd.parseXml(post.body.orEmpty().toByteArray())
                        .asLlsdMap()?.get("links").asLlsdList()
                        ?.mapNotNull { it.asLlsdMap()?.get("linked_id") as? UUID }
                        .orEmpty()
                }
                assertEquals(listOf(50, 15), chunkTargetLists.map { it.size })
                val allPostedTargets = chunkTargetLists.flatten()
                assertEquals(65, allPostedTargets.size)
                assertEquals("Zero duplicate target IDs across chunks", 65, allPostedTargets.toSet().size)
                assertEquals((cofTargetIds + extraWearableIds).toSet(), allPostedTargets.toSet())
                assertEquals(
                    "Extra worn wearables must follow COF items in WearableType.code order",
                    extraWearableIds,
                    allPostedTargets.takeLast(extraWearableIds.size),
                )
                assertTrue(
                    session.chat.value.any { it.text == "Saved outfit \"65-Item Outfit\" (65 linked items)" },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveOutfitAppliesMergedCategoryVersionsOnce(): Unit = runBlocking {
        val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000e2")
        val targetIds = (1..65).map { UUID.fromString("33000000-0000-4000-8000-0000000000%02x".format(it)) }
        val cofItems = targetIds.mapIndexed { idx, targetId ->
            mapOf(
                "item_id" to UUID.fromString("43000000-0000-4000-8000-0000000000%02x".format(idx + 1)),
                "parent_id" to currentOutfitId,
                "name" to "Item $idx",
                "type" to 24,
                "inv_type" to 6,
                "desc" to "",
                "asset_id" to targetId,
            )
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                var chunkIndex = 0
                val baseHttp = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == currentOutfitId) {
                                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to currentOutfitId,
                                            "owner_id" to sim.agent,
                                            "version" to 1,
                                            "descendents" to cofItems.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to cofItems,
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }
                        if (method == "POST" && url.startsWith("http://sim.test/ais/category/$serverFolderId?tid=")) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            chunkIndex++
                            val returnedVersion = if (chunkIndex == 1) 5 else 9
                            val respXml = Llsd.toXml(
                                mapOf(
                                    "category_id" to serverFolderId,
                                    "version" to returnedVersion,
                                    "_updated_category_versions" to mapOf(
                                        serverFolderId.toString() to returnedVersion,
                                    ),
                                    "_embedded" to mapOf("links" to emptyMap<String, Any>()),
                                ),
                            )
                            return HttpResponse(201, respXml.toByteArray(Charsets.UTF_8))
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val observedVersions = CopyOnWriteArrayList<Int>()
                val versionsSignal = TestSignal()
                val collectJob = scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    session.inventory.collect { st ->
                        st.folders[serverFolderId]?.version?.let { ver ->
                            if (observedVersions.lastOrNull() != ver) {
                                observedVersions += ver
                                versionsSignal.signal()
                            }
                        }
                    }
                }
                try {
                    val savedId = session.saveCurrentOutfitAs("Versioned Outfit")
                    assertEquals(serverFolderId, savedId)
                    assertEquals(
                        "Merged highest folder version from batched AIS responses must be applied",
                        9,
                        session.inventory.value.folders[serverFolderId]?.version,
                    )
                    assertEquals(2, chunkIndex)
                    // Ensure the collector has observed the final merged version without timing races.
                    val settledVersions = versionsSignal.awaitValue(what = "observed merged version 9") {
                        observedVersions.toList().takeIf { it.lastOrNull() == 9 }
                    }
                    assertEquals(
                        "Observed versions should progress monotonically without oscillations: $settledVersions",
                        settledVersions.sorted(),
                        settledVersions,
                    )
                    assertEquals(
                        "Observed versions should end at merged version 9 without redundant state churn: $settledVersions",
                        9,
                        settledVersions.last(),
                    )
                } finally {
                    collectJob.cancel()
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun outfitFoldersAreMutableWhileSystemOutfitFoldersStayProtected(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000047")
                val http = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = outfitFolderId,
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                val createdId = session.createInventoryFolderAsync(myOutfitsId, "Evening Wear", folderType = 47)
                assertEquals(outfitFolderId, createdId)
                assertEquals(47, session.inventory.value.folders[createdId]?.typeDefault)

                // Outfit folder (typeDefault == 47) supports rename, move, trash, and permanent delete
                session.renameInventoryFolderAsync(createdId, "Formal Evening")
                assertEquals("Formal Evening", session.inventory.value.folders[createdId]?.name)

                session.moveInventoryFolderAsync(createdId, userFolderId)
                assertEquals(userFolderId, session.inventory.value.folders[createdId]?.parentId)

                session.trashInventoryFolderAsync(createdId)
                assertEquals(trashId, session.inventory.value.folders[createdId]?.parentId)

                session.removeInventoryFolderAsync(createdId)
                assertNull(session.inventory.value.folders[createdId])

                // System outfit folders (Current Outfit = 46, My Outfits = 48) remain protected
                for (sysId in listOf(currentOutfitId, myOutfitsId)) {
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking { session.renameInventoryFolderAsync(sysId, "Renamed System") }
                    }
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking { session.moveInventoryFolderAsync(sysId, userFolderId) }
                    }
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking { session.removeInventoryFolderAsync(sysId) }
                    }
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun aisV3Http405AutomaticallyFallsBackToUdpPackets(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, aisWebDavStatusOverride = 405, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                session.moveInventoryFolderAsync(childFolderId, rootId)
                assertEquals(rootId, session.inventory.value.folders[childFolderId]?.parentId)
                val _ = sim.awaitPacket(Msg.MoveInventoryFolder)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun aisV3Http415FallsBackToUdpWhileHttp400PropagatesWithoutFallback(): Unit = runBlocking {
        // HTTP 415 falls back to UDP
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, aisWebDavStatusOverride = 415, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                session.moveInventoryFolderAsync(childFolderId, rootId)
                assertEquals(rootId, session.inventory.value.folders[childFolderId]?.parentId)
                val _ = sim.awaitPacket(Msg.MoveInventoryFolder)
            } finally {
                scope.cancel()
            }
        }

        // HTTP 400 is a resource error: propagates without falling back to UDP
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, aisWebDavStatusOverride = 400, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                try {
                    session.moveInventoryFolderAsync(childFolderId, rootId)
                    fail("Expected HTTP 400 resource error to propagate without UDP fallback")
                } catch (e: AisHttpException) {
                    assertEquals(400, e.statusCode)
                }
                assertTrue("HTTP 400 must not send UDP MoveInventoryFolder", Msg.MoveInventoryFolder !in sim.received)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun protectedSystemFoldersAndCyclicMovesAreBlocked(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                val protectedIds = listOf(rootId, trashId, texturesId, notecardsId, landmarksId)
                for (pid in protectedIds) {
                    val originalName = session.inventory.value.folders[pid]!!.name
                    val originalParent = session.inventory.value.folders[pid]!!.parentId
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking { session.renameInventoryFolderAsync(pid, "Hacked") }
                    }
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking { session.moveInventoryFolderAsync(pid, userFolderId) }
                    }
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking { session.removeInventoryFolderAsync(pid) }
                    }
                    if (pid != trashId) {
                        assertThrows(IllegalArgumentException::class.java) {
                            runBlocking { session.purgeInventoryFolderAsync(pid) }
                        }
                    }
                    assertEquals(originalName, session.inventory.value.folders[pid]?.name)
                    assertEquals(originalParent, session.inventory.value.folders[pid]?.parentId)
                }

                // Moving a folder into itself or into its own child must be rejected
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.moveInventoryFolderAsync(userFolderId, userFolderId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.moveInventoryFolderAsync(userFolderId, childFolderId) }
                }
                assertEquals(rootId, session.inventory.value.folders[userFolderId]?.parentId)
                assertTrue("Blocked operations must not send AISv3 calls", calls.none { it.url.startsWith("http://sim.test/ais/") })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun landmarkTeleportAndNotecardAssetReaderWorkEndToEnd(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "ViewerAsset cap") { it.containsKey("ViewerAsset") }

                session.fetchInventoryFolder(landmarksId)
                session.fetchInventoryFolder(notecardsId)

                // 1. Notecard fetch & UTF-8 body extraction
                val notecard = session.inventory.value.items[notecardsId]!!.single()
                val text = session.fetchNotecardText(notecard)
                assertEquals("Hello from Second Life!\nUTF-8 symbols: Ω ≈ √ 🚀", text)
                assertTrue(calls.any { it.url == "http://sim.test/asset?notecard_id=$notecardAssetId" })

                // 2. Confirmed landmark teleport initiates teleport session & sends TeleportLandmarkRequest
                val landmark = session.inventory.value.items[landmarksId]!!.single()
                session.teleportToLandmark(landmark.assetId!!, landmark.name)
                val tpState = session.teleportSession.value
                assertNotNull("Teleport progress overlay state must activate", tpState)
                assertEquals("Sandbox Plaza", tpState!!.destination)
                assertEquals(TeleportPhase.INITIATING, tpState.phase)
                val sentAsset = sim.awaitState(what = "landmark request") { sim.landmarkRequests.firstOrNull() }
                assertEquals(landmarkAssetId, sentAsset)

                // 3. RLVa @tplm=n restriction blocks landmark teleport with error notice
                session.cancelTeleportSession()
                session.setRlvaEnabled(true)
                session.rlva.processCommand(UUID.randomUUID(), "Collar", "@tplm=n")
                val noticeDeferred = kotlinx.coroutines.CompletableDeferred<ViewerNotice>()
                val collectorJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    noticeDeferred.complete(session.notices.first { it is ViewerNotice.Error })
                }
                session.teleportToLandmark(landmarkAssetId, "Blocked Plaza")
                val seenNotice = kotlinx.coroutines.withTimeout(3_000) { noticeDeferred.await() }
                collectorJob.cancel()
                assertTrue(seenNotice is ViewerNotice.Error)
                assertNull(session.teleportSession.value)
            } finally {
                scope.cancel()
            }
        }
    }

    private fun encodeUpdateCreateInventoryItem(
        agentId: UUID,
        itemId: UUID,
        parentFolderId: UUID,
        callbackId: Long,
        name: String,
        assetType: Int,
        invType: Int,
        assetId: UUID,
        transactionId: UUID = Messages.NULL_UUID,
        simApproved: Boolean = true,
    ): ByteArray = WireWriter()
        .uuid(agentId)
        .bool(simApproved)
        .uuid(transactionId)
        .u8(1)
        .uuid(itemId)
        .uuid(parentFolderId)
        .u32(callbackId)
        .uuid(agentId) // CreatorID
        .uuid(agentId) // OwnerID
        .uuid(Messages.NULL_UUID) // GroupID
        .u32(0x7FFFFFFFL).u32(0x7FFFFFFFL).u32(0L).u32(0L).u32(0x7FFFFFFFL)
        .bool(false)
        .uuid(assetId)
        .u8(assetType and 0xFF)
        .u8(invType and 0xFF)
        .u32(0L)
        .u8(0)
        .s32(0)
        .str1(name)
        .str1("")
        .s32(1_765_000_000)
        .u32(0x12345678L)
        .toByteArray()

    @Test
    fun copyInventoryItemWireCodecEncodesLow269Fields() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        val destFolderId = UUID.randomUUID()

        val packet = Messages.copyInventoryItem(
            agentId = agentId,
            sessionId = sessionId,
            oldItemId = itemId,
            newFolderId = destFolderId,
            newName = "Jacket Copy",
            callbackId = 7L,
        )

        assertEquals(Msg.CopyInventoryItem, packet.id)
        val r = WireReader(packet.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(1, r.u8())
        assertEquals(7L, r.u32())
        assertEquals(agentId, r.uuid())
        assertEquals(itemId, r.uuid())
        assertEquals(destFolderId, r.uuid())
        assertEquals("Jacket Copy", r.str1())
    }

    @Test
    fun copyInventoryItemRoutesDirectlyToUdpWithoutDisablingAisV3(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverUdpCopiedId = UUID.fromString("10000000-0000-4000-8000-000000000199")
                val http = buildTestHttp(includeAis = true, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                session.fetchInventoryFolder(notecardsId)
                val responder = scope.launch {
                    val body = sim.awaitPacket(Msg.CopyInventoryItem)
                    val r = WireReader(body)
                    r.uuid() // AgentID
                    r.uuid() // SessionID
                    r.u8() // count
                    val callbackId = r.u32()
                    assertTrue("UDP CopyInventoryItem must send a non-zero callbackId", callbackId != 0L)
                    r.uuid() // OldAgentID
                    val oldItemId = r.uuid()
                    val destFolderId = r.uuid()
                    assertEquals(notecardItemId, oldItemId)
                    assertEquals(userFolderId, destFolderId)
                    sim.inject(
                        Outgoing(
                            Msg.UpdateCreateInventoryItem,
                            encodeUpdateCreateInventoryItem(
                                agentId = sim.agent,
                                itemId = serverUdpCopiedId,
                                parentFolderId = destFolderId,
                                callbackId = callbackId,
                                name = "Welcome Guide",
                                assetType = 7,
                                invType = 7,
                                assetId = notecardAssetId,
                            ),
                            reliable = true,
                        ),
                    )
                }

                val copiedId = session.copyInventoryItemAsync(notecardItemId, userFolderId)
                responder.join()

                assertEquals(serverUdpCopiedId, copiedId)
                assertNotEquals("Copied item must have a distinct UUID from original", notecardItemId, copiedId)
                assertTrue(
                    "Original item must remain in its source folder after copy",
                    session.inventory.value.items[notecardsId].orEmpty().any { it.id == notecardItemId },
                )
                val destItems = session.inventory.value.items[userFolderId].orEmpty()
                assertEquals(
                    "Destination folder must contain exactly one entry for the server-confirmed copy UUID",
                    listOf(serverUdpCopiedId),
                    destItems.map { it.id },
                )
                assertTrue(
                    "Copied item must preserve its name in the target folder",
                    destItems.any { it.id == serverUdpCopiedId && it.name == "Welcome Guide" },
                )
                assertTrue(
                    "copyInventoryItemAsync must not send WebDAV COPY over AISv3",
                    calls.none { it.method == "COPY" },
                )

                // Subsequent folder mutation must still use AISv3 without falling back to UDP
                session.renameInventoryFolderAsync(childFolderId, "Still On AIS")
                assertEquals("Still On AIS", session.inventory.value.folders[childFolderId]?.name)
                assertTrue(
                    "AISv3 must remain active after copyItem",
                    calls.any { it.method == "PATCH" && it.url.endsWith("/category/$childFolderId") },
                )
                assertTrue("AISv3 rename must not send UDP UpdateInventoryFolder", Msg.UpdateInventoryFolder !in sim.received)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun createInventoryFolderSucceedsWithoutThrowingWhenInventoryApiV3IsActive(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000ee")
                val http = buildTestHttp(includeAis = true, calls = calls, aisCreatedFolderId = serverFolderId)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                // Must not throw IllegalStateException when InventoryAPIv3 is advertised.
                val pendingId = session.createInventoryFolder(userFolderId, "Sync Created")
                assertNotNull(pendingId)
                val _ = session.inventory.awaitState(what = "serverFolderId created") { it.folders.containsKey(serverFolderId) }
                assertEquals("Sync Created", session.inventory.value.folders[serverFolderId]?.name)
                assertEquals(userFolderId, session.inventory.value.folders[serverFolderId]?.parentId)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderBatchesAisLinksParallelizesFetchesAndDeletesWithoutDuplicates(): Unit = runBlocking {
        val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000090")
        val oldBaseOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000089")
        val oldFolderLinkId = UUID.fromString("30000000-0000-4000-8000-000000000099")
        val staleAttachmentCount = 8
        val staleClothingCount = 6
        val staleAttachmentLinkIds = (1..staleAttachmentCount).map { UUID.fromString("30000000-0000-4000-8000-0000000001%02x".format(it)) }
        val staleAttachmentTargetIds = (1..staleAttachmentCount).map { UUID.fromString("40000000-0000-4000-8000-0000000001%02x".format(it)) }
        val staleClothingLinkIds = (1..staleClothingCount).map { UUID.fromString("30000000-0000-4000-8000-0000000002%02x".format(it)) }
        val staleClothingTargetIds = (1..staleClothingCount).map { UUID.fromString("40000000-0000-4000-8000-0000000002%02x".format(it)) }
        val newItemCount = 35
        val newItemIds = (1..newItemCount).map { UUID.fromString("50000000-0000-4000-8000-0000000003%02x".format(it)) }
        val newTargetIds = (1..newItemCount).map { UUID.fromString("60000000-0000-4000-8000-0000000003%02x".format(it)) }

        val foldersWithOutfit = skeletonFolders() + InventoryFolder(outfitFolderId, myOutfitsId, "Cyberpunk 35", -1, 1)

        val activeDeletes = java.util.concurrent.atomic.AtomicInteger(0)
        val peakDeletes = java.util.concurrent.atomic.AtomicInteger(0)
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs)

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                return when {
                    url == "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/inv",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(),
                    )

                    url == "http://sim.test/inv" -> {
                        val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                        val requestedIds = (req["folders"] as List<*>).map { entry ->
                            (entry as Map<*, *>)["folder_id"] as UUID
                        }
                        val folderResponses = requestedIds.map { folderId ->
                            val items = when (folderId) {
                                currentOutfitId -> buildList {
                                    add(
                                        mapOf(
                                            "item_id" to oldFolderLinkId,
                                            "parent_id" to currentOutfitId,
                                            "name" to "Old Outfit",
                                            "type" to 25,
                                            "inv_type" to 8,
                                            "asset_id" to oldBaseOutfitId,
                                        ),
                                    )
                                    for (i in 0 until staleAttachmentCount) {
                                        add(
                                            mapOf(
                                                "item_id" to staleAttachmentLinkIds[i],
                                                "parent_id" to currentOutfitId,
                                                "name" to "Old Attachment $i",
                                                "type" to 24,
                                                "inv_type" to 6,
                                                "flags" to 0,
                                                "asset_id" to staleAttachmentTargetIds[i],
                                            ),
                                        )
                                    }
                                    for (i in 0 until staleClothingCount) {
                                        add(
                                            mapOf(
                                                "item_id" to staleClothingLinkIds[i],
                                                "parent_id" to currentOutfitId,
                                                "name" to "Old Clothing $i",
                                                "type" to 24,
                                                "inv_type" to 18,
                                                "flags" to (4 + i), // Shirt, Pants, Shoes, Socks, Jacket, Gloves
                                                "asset_id" to staleClothingTargetIds[i],
                                            ),
                                        )
                                    }
                                }

                                outfitFolderId -> (0 until newItemCount).map { i ->
                                    mapOf(
                                        "item_id" to newItemIds[i],
                                        "parent_id" to outfitFolderId,
                                        "name" to "New Attachment $i",
                                        "type" to 24,
                                        "inv_type" to 6,
                                        "flags" to 0,
                                        "asset_id" to newTargetIds[i],
                                    )
                                }

                                else -> emptyList()
                            }
                            mapOf(
                                "folder_id" to folderId,
                                "owner_id" to UUID(0, 1),
                                "version" to 1,
                                "descendents" to items.size,
                                "categories" to emptyList<Any>(),
                                "items" to items,
                            )
                        }
                        val resp = mapOf("folders" to folderResponses)
                        HttpResponse(200, Llsd.toXml(resp).toByteArray())
                    }

                    method == "GET" && url.startsWith("http://sim.test/ais/item/") -> {
                        val requestedId = runCatching { UUID.fromString(url.substringAfterLast('/')) }.getOrNull()
                        val idx = newTargetIds.indexOf(requestedId)
                        if (idx >= 0) {
                            val respXml = Llsd.toXml(
                                mapOf(
                                    "item_id" to newTargetIds[idx],
                                    "parent_id" to rootId,
                                    "name" to "New Attachment $idx",
                                    "type" to 6,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to UUID.randomUUID(),
                                ),
                            )
                            HttpResponse(200, respXml.toByteArray(Charsets.UTF_8))
                        } else {
                            HttpResponse(404, ByteArray(0))
                        }
                    }

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                        val now = activeDeletes.incrementAndGet()
                        peakDeletes.accumulateAndGet(now) { prev, next -> maxOf(prev, next) }
                        delay(30)
                        activeDeletes.decrementAndGet()
                        HttpResponse(200, """{"status":"ok"}""".toByteArray())
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/$currentOutfitId?tid=") -> {
                        val linksList = Llsd.parseXml(body!!).asLlsdMap()!!["links"].asLlsdList()!!
                        val embeddedLinks = LinkedHashMap<String, Any>()
                        linksList.forEachIndexed { idx, elem ->
                            val target = elem.asLlsdMap()!!["linked_id"]
                            val createdId = UUID.fromString("70000000-0000-4000-8000-00000000%04x".format(idx + 1))
                            embeddedLinks[createdId.toString()] = mapOf(
                                "item_id" to createdId,
                                "linked_id" to target,
                            )
                        }
                        val respXml = Llsd.toXml(
                            mapOf(
                                "category_id" to currentOutfitId,
                                "_embedded" to mapOf("links" to embeddedLinks),
                            ),
                        )
                        HttpResponse(201, respXml.toByteArray(Charsets.UTF_8))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed").copy(inventorySkeleton = foldersWithOutfit))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }
                syncInitialWearables(sim, session)

                // Neither outfitFolderId nor currentOutfitId is loaded yet -> must batch into 1 POST
                assertTrue(session.wearOutfitFolder(outfitFolderId, replace = true))
                // Give any stray background coroutines (if any existed) time to run so duplicate deletes would be caught
                delay(100)

                val invCalls = calls.filter { it.url == "http://sim.test/inv" }
                assertEquals("Unloaded outfit and COF folders must batch into 1 POST", 1, invCalls.size)

                val deleteCalls = calls.filter { it.method == "DELETE" && it.url.startsWith("http://sim.test/ais/item/") }
                val expectedDeleteCount = 1 + staleAttachmentCount + staleClothingCount // 15
                assertEquals(
                    "Expected exactly $expectedDeleteCount DELETE calls with zero duplicates from detachInventoryItem",
                    expectedDeleteCount,
                    deleteCalls.size,
                )
                assertEquals(
                    "Every stale link ID must be deleted at most once",
                    expectedDeleteCount,
                    deleteCalls.map { it.url }.toSet().size,
                )
                assertTrue("Expected concurrent AIS deletes (peak=${peakDeletes.get()})", peakDeletes.get() > 1)
                assertTrue("Expected bounded delete concurrency <= 6 (peak=${peakDeletes.get()})", peakDeletes.get() <= 6)

                val postLinkCalls = calls.filter {
                    it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$currentOutfitId?tid=")
                }
                assertEquals(
                    "All 35 new item links plus AT_LINK_FOLDER must be batched into 1 POST /category/{cofId}",
                    1,
                    postLinkCalls.size,
                )
                assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, postLinkCalls.single().contentType)
                val postedLinks = Llsd.parseXml(postLinkCalls.single().body!!).asLlsdMap()!!["links"].asLlsdList()!!
                assertEquals(newItemCount + 1, postedLinks.size)

                val cofItems = session.inventory.value.items[currentOutfitId].orEmpty()
                assertEquals(newItemCount + 1, cofItems.size)
                assertTrue(cofItems.any { it.assetType == 25 && it.assetId == outfitFolderId })
                assertTrue(
                    "AISv3 outfit replacement must not send UDP LinkInventoryItem or RemoveInventoryItem",
                    sim.received.none { it == Msg.LinkInventoryItem || it == Msg.RemoveInventoryItem },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun customOutfitFoldersAreMutableWhileSystemFoldersRemainProtected(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000047")
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                val login = buildLogin(sim, "http://sim.test/seed").copy(
                    inventorySkeleton = skeletonFolders() + InventoryFolder(
                        id = outfitFolderId,
                        parentId = myOutfitsId,
                        name = "Winter Casual",
                        typeDefault = 47,
                        version = 1,
                    ),
                )
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                val state = session.inventory.value
                assertFalse("User outfit folder (typeDefault=47) must be mutable", state.isProtectedFolder(outfitFolderId))
                assertTrue("Current Outfit (46) must stay protected", state.isProtectedFolder(currentOutfitId))
                assertTrue("My Outfits (48) must stay protected", state.isProtectedFolder(myOutfitsId))

                session.renameInventoryFolderAsync(outfitFolderId, "Winter Formal")
                assertEquals("Winter Formal", session.inventory.value.folders[outfitFolderId]?.name)

                session.moveInventoryFolderAsync(outfitFolderId, userFolderId)
                assertEquals(userFolderId, session.inventory.value.folders[outfitFolderId]?.parentId)

                session.removeInventoryFolderAsync(outfitFolderId)
                assertNull(session.inventory.value.folders[outfitFolderId])
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun cachedInventoryRepositoryFallsBackPerRequestWithoutPermanentlyDisablingAis(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, aisWebDavStatusOverride = 500, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                // Consecutive HTTP 500 faults up to threshold fall back to UDP and open the circuit breaker.
                repeat(InventoryRepository.DEFAULT_FAILURE_THRESHOLD) { idx ->
                    session.renameInventoryFolderAsync(childFolderId, "Fault Rename $idx")
                }
                sim.awaitCondition(what = "UpdateInventoryFolder x ${InventoryRepository.DEFAULT_FAILURE_THRESHOLD}") {
                    sim.received.count { it == Msg.UpdateInventoryFolder } >= InventoryRepository.DEFAULT_FAILURE_THRESHOLD
                }
                val aisCountAtTrip = calls.count { it.url.startsWith("http://sim.test/ais/") }
                assertEquals(InventoryRepository.DEFAULT_FAILURE_THRESHOLD, aisCountAtTrip)

                // Subsequent mutation during cooldown goes straight to UDP without retrying AISv3.
                session.moveInventoryFolderAsync(childFolderId, rootId)
                val _ = sim.awaitPacket(Msg.MoveInventoryFolder)
                val aisCountAfterOpen = calls.count { it.url.startsWith("http://sim.test/ais/") }
                assertEquals(
                    "Cached repository must not retry AISv3 during circuit-breaker cooldown",
                    InventoryRepository.DEFAULT_FAILURE_THRESHOLD,
                    aisCountAfterOpen,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun fetchInventoryFolderFallsBackToUdpWhenCapMissingOrHttpFails(): Unit = runBlocking {
        // 1. FetchInventoryDescendents2 capability is absent -> falls back to UDP FetchInventoryDescendents
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = if (url == "http://sim.test/seed") {
                        HttpResponse(200, Llsd.toXml(emptyMap<String, String>()).toByteArray())
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                delay(150)

                val udpChildFolder = InventoryFolder(
                    id = UUID.fromString("00000000-0000-4000-8000-000000000123"),
                    parentId = userFolderId,
                    name = "UDP Subfolder",
                    typeDefault = -1,
                    version = 1,
                )
                val udpItem = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000123"),
                    parentId = userFolderId,
                    name = "UDP Notecard",
                    assetType = 7,
                    invType = 7,
                    description = "Fetched over UDP",
                    assetId = UUID.fromString("20000000-0000-4000-8000-000000000123"),
                )
                val responder = scope.launch {
                    val _ = sim.awaitPacket(Msg.FetchInventoryDescendents)
                    sim.inject(
                        Messages.inventoryDescendents(
                            folderId = userFolderId,
                            ownerId = sim.agent,
                            version = 2,
                            descendents = 2,
                            folders = listOf(udpChildFolder),
                            items = listOf(udpItem),
                        ),
                    )
                }

                session.fetchInventoryFolder(userFolderId)
                responder.join()
                assertTrue(userFolderId in session.inventory.value.loaded)
                assertEquals("UDP Subfolder", session.inventory.value.folders[udpChildFolder.id]?.name)
                assertEquals(listOf("UDP Notecard"), session.inventory.value.items[userFolderId].orEmpty().map { it.name })
            } finally {
                scope.cancel()
            }
        }

        // 2. FetchInventoryDescendents2 returns HTTP 500 -> falls back to UDP FetchInventoryDescendents
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(500, ByteArray(0))
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when (url) {
                        "http://sim.test/seed" -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                        )

                        "http://sim.test/inv" -> HttpResponse(500, "Internal Server Error".toByteArray())

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.inventoryHttpFetchRetryBaseDelayMs = 0L
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { it.containsKey("FetchInventoryDescendents2") }

                val udpItem = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000456"),
                    parentId = notecardsId,
                    name = "Fallback Note",
                    assetType = 7,
                    invType = 7,
                    description = "From UDP fallback",
                    assetId = UUID.fromString("20000000-0000-4000-8000-000000000456"),
                )
                val responder = scope.launch {
                    val _ = sim.awaitPacket(Msg.FetchInventoryDescendents)
                    sim.inject(
                        Messages.inventoryDescendents(
                            folderId = notecardsId,
                            ownerId = sim.agent,
                            version = 3,
                            descendents = 1,
                            folders = emptyList(),
                            items = listOf(udpItem),
                        ),
                    )
                }

                session.fetchInventoryFolder(notecardsId)
                responder.join()
                assertEquals(listOf("Fallback Note"), session.inventory.value.items[notecardsId].orEmpty().map { it.name })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsBatchesCofLinksIntoSingleAisPost(): Unit = runBlocking {
        val shoppingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000091")
        val itemIds = (1..5).map { UUID.fromString("50000000-0000-4000-8000-0000000004%02x".format(it)) }
        val folders = skeletonFolders() + InventoryFolder(shoppingFolderId, rootId, "New Gear", -1, 1)
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val postSignal = TestSignal()
        val baseHttp = buildTestHttp(includeAis = true, calls = calls)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url == "http://sim.test/inv") {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    if (folderId == shoppingFolderId) {
                        calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                        val items = itemIds.mapIndexed { idx, id ->
                            mapOf(
                                "item_id" to id,
                                "parent_id" to shoppingFolderId,
                                "name" to "Gear $idx",
                                "type" to 6,
                                "inv_type" to 6,
                                "flags" to 0,
                                "asset_id" to UUID.fromString("60000000-0000-4000-8000-0000000004%02x".format(idx + 1)),
                            )
                        }
                        val resp = mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to shoppingFolderId,
                                    "owner_id" to UUID(0, 1),
                                    "version" to 1,
                                    "descendents" to items.size,
                                    "categories" to emptyList<Any>(),
                                    "items" to items,
                                ),
                            ),
                        )
                        return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                    }
                }
                if (method == "POST" && url.startsWith("http://sim.test/ais/category/$currentOutfitId?tid=")) {
                    calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                    postSignal.signal()
                    return HttpResponse(201, Llsd.toXml(mapOf("_embedded" to mapOf("links" to emptyMap<String, Any>()))).toByteArray(Charsets.UTF_8))
                }
                return baseHttp.request(method, url, body, contentType, headers, timeoutMs)
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed").copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }
                session.fetchInventoryFolder(shoppingFolderId)
                session.fetchInventoryFolder(currentOutfitId)

                val count = session.wearFolderOutfitItems(shoppingFolderId)
                assertEquals(5, count)

                postSignal.awaitCondition(what = "COF link POST") {
                    calls.any { it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$currentOutfitId?tid=") }
                }
                val postCall = calls.first { it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$currentOutfitId?tid=") }
                delay(50)
                val allPosts = calls.filter { it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$currentOutfitId?tid=") }
                assertEquals("wearFolderOutfitItems must batch all 5 COF links into 1 POST", 1, allPosts.size)
                assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, postCall.contentType)
                val postedLinks = Llsd.parseXml(postCall.body!!).asLlsdMap()!!["links"].asLlsdList()!!
                assertEquals(5, postedLinks.size)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun createInventoryLinkUsesAisV3AndFallsBackToUdpAndRejectsLinks(): Unit = runBlocking {
        // 1. AISv3 path
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverLinkId = UUID.fromString("10000000-0000-4000-8000-000000000077")
                val baseHttp = buildTestHttp(includeAis = true, calls = calls)
                val http = object : Http by baseHttp {
                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (method == "POST" && url.startsWith("http://sim.test/ais/category/$userFolderId?tid=")) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            return HttpResponse(
                                201,
                                """{"_embedded":{"links":[{"item_id":"$serverLinkId","target_id":"$notecardItemId"}]}}"""
                                    .toByteArray(Charsets.UTF_8),
                            )
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                session.fetchInventoryFolder(notecardsId)
                val linkId = session.createInventoryLinkAsync(notecardItemId, userFolderId)
                assertEquals(serverLinkId, linkId)
                val createdLink = session.inventory.value.items[userFolderId].orEmpty().firstOrNull { it.id == serverLinkId }
                assertNotNull("Expected link item in destination folder", createdLink)
                assertEquals(24, createdLink!!.assetType)
                assertEquals(notecardItemId, createdLink.assetId)
                assertEquals("Welcome Guide", createdLink.name)
                assertTrue("AISv3 link creation must not send UDP LinkInventoryItem", Msg.LinkInventoryItem !in sim.received)

                // Linking to an existing link must be rejected
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.createInventoryLinkAsync(serverLinkId, rootId) }
                }
            } finally {
                scope.cancel()
            }
        }

        // 2. UDP fallback path when AISv3 returns 405 correlates UpdateCreateInventoryItem by callbackId
        FakeSim().use { sim ->
            sim.suppressLinkInventoryReply = true
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverUdpLinkId = UUID.fromString("10000000-0000-4000-8000-000000000177")
                val http = buildTestHttp(includeAis = true, aisWebDavStatusOverride = 405, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                session.fetchInventoryFolder(notecardsId)
                val responder = scope.launch {
                    val body = sim.awaitPacket(Msg.LinkInventoryItem)
                    val r = WireReader(body)
                    r.uuid() // AgentID
                    r.uuid() // SessionID
                    val callbackId = r.u32()
                    val destFolderId = r.uuid()
                    val txId = r.uuid()
                    val oldItemId = r.uuid()
                    assertTrue("UDP LinkInventoryItem must send a non-zero callbackId", callbackId != 0L)
                    assertEquals(userFolderId, destFolderId)
                    assertEquals(notecardItemId, oldItemId)
                    sim.inject(
                        Outgoing(
                            Msg.UpdateCreateInventoryItem,
                            encodeUpdateCreateInventoryItem(
                                agentId = sim.agent,
                                itemId = serverUdpLinkId,
                                parentFolderId = destFolderId,
                                callbackId = callbackId,
                                name = "Welcome Guide",
                                assetType = 24,
                                invType = 7,
                                assetId = notecardItemId,
                                transactionId = txId,
                            ),
                            reliable = true,
                        ),
                    )
                }

                val linkId = session.createInventoryLinkAsync(notecardItemId, userFolderId)
                responder.join()
                assertEquals(serverUdpLinkId, linkId)
                val destItems = session.inventory.value.items[userFolderId].orEmpty()
                assertEquals(
                    "Destination folder must contain exactly one entry for the server-confirmed link UUID",
                    listOf(serverUdpLinkId),
                    destItems.map { it.id },
                )
                assertEquals(24, destItems.single().assetType)
                assertEquals(notecardItemId, destItems.single().assetId)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun copyAndLinkFailWithoutPhantomItemsWhenAisOmitsIdOrUdpReplyTimesOut(): Unit = runBlocking {
        // 1. AIS copy omitting a new ID refreshes target folder and throws IOException with zero phantom items
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val baseHttp = buildTestHttp(includeAis = true, calls = calls)
                val http = object : Http by baseHttp {
                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (method == "COPY" && url == "http://sim.test/ais/item/$notecardItemId") {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            return HttpResponse(200, "{}".toByteArray(Charsets.UTF_8))
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                session.fetchInventoryFolder(notecardsId)

                try {
                    session.copyInventoryItemAsync(notecardItemId, userFolderId)
                    fail("Expected IOException when AIS omits copied item ID and folder refresh finds no new item")
                } catch (_: java.io.IOException) {
                    // Expected
                }
                assertTrue(
                    "Failed AIS copy must not insert phantom items into destination folder",
                    session.inventory.value.items[userFolderId].orEmpty().isEmpty(),
                )
                assertTrue(
                    "Missing AIS copy ID must trigger a forced folder refresh",
                    calls.any { it.url == "http://sim.test/inv" && it.body.orEmpty().contains(userFolderId.toString()) },
                )
            } finally {
                scope.cancel()
            }
        }

        // 2. UDP copy and link timeouts refresh target folder and throw IOException with zero phantom items
        FakeSim().use { sim ->
            sim.suppressLinkInventoryReply = true
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = false, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.udpLinkReplyTimeoutMs = 150L
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                session.fetchInventoryFolder(notecardsId)

                try {
                    session.copyInventoryItemAsync(notecardItemId, userFolderId)
                    fail("Expected IOException when UDP copy reply times out and folder refresh finds no new item")
                } catch (_: java.io.IOException) {
                    // Expected
                }
                assertTrue(
                    "Timed-out UDP copy must not insert phantom items",
                    session.inventory.value.items[userFolderId].orEmpty().isEmpty(),
                )

                try {
                    session.createInventoryLinkAsync(notecardItemId, userFolderId)
                    fail("Expected IOException when UDP link reply times out and folder refresh finds no new link")
                } catch (_: java.io.IOException) {
                    // Expected
                }
                assertTrue(
                    "Timed-out UDP link must not insert phantom items",
                    session.inventory.value.items[userFolderId].orEmpty().isEmpty(),
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun localGridServerPersistsUdpInventoryMutationsInLocalFolderTree(): Unit = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("linkpoint-local-inv-mutations").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            app.linkpoint.core.sim.LocalGridServer(
                storageFile = dir.resolve("residents.properties"),
                advertisedHost = "127.0.0.1",
                httpPort = 0,
                udpPort = 0,
            ).use { server ->
                server.start()
                val http = app.linkpoint.core.net.UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                val grid = app.linkpoint.core.login.Grid("local", "Local Region", server.endpoint.loginUrl)
                val login = app.linkpoint.core.login.LoginClient.login(
                    http,
                    app.linkpoint.core.login.LoginRequest(grid, "Ada Resident", "local", deviceId = "test-device"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.udpLinkReplyTimeoutMs = 150L
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { it.containsKey("FetchInventoryDescendents2") }

                val localRoot = session.inventory.value.rootId!!
                val notecardsFolder = session.inventory.value.folders.values.first { it.name == "Notecards" }
                session.fetchInventoryFolder(localRoot)
                session.fetchInventoryFolder(notecardsFolder.id)
                val starterNote = session.inventory.value.items[notecardsFolder.id]!!.first { it.name == "Welcome" }

                // Create, rename, move item into new folder, then re-fetch from LocalGridServer to confirm persistence.
                val createdFolderId = session.createInventoryFolderAsync(localRoot, "Local Projects")
                session.renameInventoryFolderAsync(createdFolderId, "Local Archive")
                session.moveInventoryItemAsync(starterNote.id, createdFolderId, "Archived Welcome")

                // Use a FIFO UDP chat echo on LocalGridServer's single UDP loop as a deterministic fence.
                session.sendChat("local-inv-sync-fence-1")
                val _ = session.chat.awaitState(what = "LocalGridServer sync fence 1") {
                    it.any { line -> line.text == "local-inv-sync-fence-1" }
                }
                session.fetchInventoryFolder(localRoot)
                assertEquals("Local Archive", session.inventory.value.folders[createdFolderId]?.name)
                session.fetchInventoryFolder(createdFolderId)
                assertTrue(
                    session.inventory.value.items[createdFolderId].orEmpty()
                        .any { it.id == starterNote.id && it.name == "Archived Welcome" },
                )

                // Copy and link over UDP without UpdateCreateInventoryItem reconcile real server UUIDs via forced folder refresh.
                val copiedId = session.copyInventoryItemAsync(starterNote.id, notecardsFolder.id, "Copied Welcome")
                assertNotEquals(starterNote.id, copiedId)
                assertEquals(
                    1,
                    session.inventory.value.items[notecardsFolder.id].orEmpty().count { it.id == copiedId },
                )
                val linkedId = session.createInventoryLinkAsync(starterNote.id, notecardsFolder.id, "Linked Welcome")
                assertNotEquals(starterNote.id, linkedId)
                assertNotEquals(copiedId, linkedId)
                val linkedItem = session.inventory.value.items[notecardsFolder.id].orEmpty().single { it.id == linkedId }
                assertEquals(24, linkedItem.assetType)
                assertEquals(starterNote.id, linkedItem.assetId)

                // Delete folder and confirm LocalGridServer removed it from root children.
                session.removeInventoryFolderAsync(createdFolderId)
                session.sendChat("local-inv-sync-fence-2")
                val _ = session.chat.awaitState(what = "LocalGridServer sync fence 2") {
                    it.any { line -> line.text == "local-inv-sync-fence-2" }
                }
                session.fetchInventoryFolder(localRoot)
                assertNull(session.inventory.value.folders[createdFolderId])
                session.logout()
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun wearOutfitFolderFallsBackToSequentialUdpWhenAisIsAbsentOrReturns405(): Unit = runBlocking {
        val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000092")
        val staleLinkId = UUID.fromString("30000000-0000-4000-8000-000000000501")
        val staleTargetId = UUID.fromString("40000000-0000-4000-8000-000000000501")
        val newItemIds = (1..3).map { UUID.fromString("50000000-0000-4000-8000-0000000005%02x".format(it)) }
        val newTargetIds = (1..3).map { UUID.fromString("60000000-0000-4000-8000-0000000005%02x".format(it)) }
        val folders = skeletonFolders() + InventoryFolder(outfitFolderId, myOutfitsId, "UDP Outfit", -1, 1)

        suspend fun runCase(includeAis: Boolean, aisStatusOverride: Int?): List<UUID> {
            FakeSim().use { sim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                    val baseHttp = buildTestHttp(
                        includeAis = includeAis,
                        aisWebDavStatusOverride = aisStatusOverride,
                        calls = calls,
                    )
                    val http = object : Http {
                        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                        override suspend fun request(
                            method: String,
                            url: String,
                            body: ByteArray?,
                            contentType: String?,
                            headers: Map<String, String>,
                            timeoutMs: Int,
                            maxResponseBytes: Int,
                        ): HttpResponse {
                            if (url == "http://sim.test/inv") {
                                val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                                val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                                if (folderId == currentOutfitId || folderId == outfitFolderId) {
                                    calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                    val items = if (folderId == currentOutfitId) {
                                        listOf(
                                            mapOf(
                                                "item_id" to staleLinkId,
                                                "parent_id" to currentOutfitId,
                                                "name" to "Old HUD",
                                                "type" to 24,
                                                "inv_type" to 6,
                                                "flags" to 0,
                                                "asset_id" to staleTargetId,
                                            ),
                                        )
                                    } else {
                                        newItemIds.mapIndexed { idx, id ->
                                            mapOf(
                                                "item_id" to id,
                                                "parent_id" to outfitFolderId,
                                                "name" to "New Attachment $idx",
                                                "type" to 24,
                                                "inv_type" to 6,
                                                "flags" to 0,
                                                "asset_id" to newTargetIds[idx],
                                            )
                                        }
                                    }
                                    val resp = mapOf(
                                        "folders" to listOf(
                                            mapOf(
                                                "folder_id" to folderId,
                                                "owner_id" to UUID(0, 1),
                                                "version" to 1,
                                                "descendents" to items.size,
                                                "categories" to emptyList<Any>(),
                                                "items" to items,
                                            ),
                                        ),
                                    )
                                    return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                                }
                            }
                            return baseHttp.request(method, url, body, contentType, headers, timeoutMs)
                        }
                    }
                    val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                    session.connect(buildLogin(sim, "http://sim.test/seed").copy(inventorySkeleton = folders))
                    val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { it.containsKey("FetchInventoryDescendents2") }
                    syncInitialWearables(sim, session)

                    assertTrue(session.wearOutfitFolder(outfitFolderId, replace = true))
                    val _ = sim.awaitState(what = "RemoveInventoryItem") {
                        sim.received.count { it == Msg.RemoveInventoryItem }.takeIf { it >= 1 }
                    }
                    val _ = sim.awaitState(what = "LinkInventoryItem batch") {
                        sim.received.count { it == Msg.LinkInventoryItem }.takeIf { it >= newItemIds.size + 1 }
                    }
                    assertEquals(1, sim.received.count { it == Msg.RemoveInventoryItem })
                    assertEquals(newItemIds.size + 1, sim.received.count { it == Msg.LinkInventoryItem })
                    return session.inventory.value.items[currentOutfitId].orEmpty().mapNotNull { it.assetId }
                } finally {
                    scope.cancel()
                }
            }
        }

        val expectedTargets = newTargetIds + outfitFolderId
        assertEquals(expectedTargets, runCase(includeAis = false, aisStatusOverride = null))
        assertEquals(expectedTargets, runCase(includeAis = true, aisStatusOverride = 405))
        assertEquals(expectedTargets, runCase(includeAis = true, aisStatusOverride = 501))
    }

    @Test
    fun restoreFromTrashMovesItemsToDefaultFolderAndFoldersToRootOrMyOutfits(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000047")
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                val login = buildLogin(sim, "http://sim.test/seed").copy(
                    inventorySkeleton = skeletonFolders() + InventoryFolder(
                        id = outfitFolderId,
                        parentId = myOutfitsId,
                        name = "Summer Look",
                        typeDefault = 47,
                        version = 1,
                    ),
                )
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }

                session.fetchInventoryFolder(notecardsId)

                // Restoring a non-trashed item must fail
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.restoreFromTrashAsync(notecardItemId) }
                }

                // Trash and restore notecard -> returns to Notecards (typeDefault == 7)
                session.trashInventoryItemAsync(notecardItemId)
                assertTrue(session.inventory.value.isItemInTrash(session.inventory.value.findItem(notecardItemId)!!))
                val restoredItemDest = session.restoreFromTrashAsync(notecardItemId)
                assertEquals(notecardsId, restoredItemDest)
                assertEquals(notecardsId, session.inventory.value.findItem(notecardItemId)?.parentId)
                assertFalse(session.inventory.value.isItemInTrash(session.inventory.value.findItem(notecardItemId)!!))

                // Trash and restore custom outfit folder -> returns to My Outfits (typeDefault == 48)
                session.trashInventoryFolderAsync(outfitFolderId)
                assertTrue(session.inventory.value.isFolderInTrash(outfitFolderId))
                val restoredOutfitDest = session.restoreFolderFromTrashAsync(outfitFolderId)
                assertEquals(myOutfitsId, restoredOutfitDest)
                assertEquals(myOutfitsId, session.inventory.value.folders[outfitFolderId]?.parentId)

                // Trash and restore regular folder -> returns to rootId
                session.trashInventoryFolderAsync(userFolderId)
                assertTrue(session.inventory.value.isFolderInTrash(userFolderId))
                val restoredFolderDest = session.restoreFolderFromTrashAsync(userFolderId)
                assertEquals(rootId, restoredFolderDest)
                assertEquals(rootId, session.inventory.value.folders[userFolderId]?.parentId)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultBatches35WornItemsInSingleAisPostAndUpdatesCof(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000f1")
                val wornItemIds = (1..35).map { UUID.fromString("30000000-0000-4000-8000-0000000000%02x".format(it)) }
                val cofLinkIds = (1..35).map { UUID.fromString("31000000-0000-4000-8000-0000000000%02x".format(it)) }
                val baseHttp = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == currentOutfitId) {
                                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                val items = wornItemIds.mapIndexed { idx, targetId ->
                                    mapOf(
                                        "item_id" to cofLinkIds[idx],
                                        "parent_id" to currentOutfitId,
                                        "name" to "Worn Item $idx",
                                        "type" to 24,
                                        "inv_type" to 6,
                                        "flags" to 0,
                                        "asset_id" to targetId,
                                    )
                                }
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to currentOutfitId,
                                            "owner_id" to UUID(0, 1),
                                            "version" to 1,
                                            "descendents" to items.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to items,
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }
                        if (method == "POST" && url.startsWith("http://sim.test/ais/category/$serverFolderId?tid=")) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            val parsed = Llsd.parseXml(body ?: ByteArray(0)).asLlsdMap()
                            val reqLinks = parsed?.get("links").asLlsdList().orEmpty()
                            val embeddedLinks = LinkedHashMap<String, Any>()
                            for (entry in reqLinks) {
                                val linkedId = entry.asLlsdMap()?.get("linked_id") ?: continue
                                val newLinkId = UUID.randomUUID()
                                embeddedLinks[newLinkId.toString()] = mapOf(
                                    "item_id" to newLinkId,
                                    "linked_id" to linkedId,
                                )
                            }
                            val respXml = Llsd.toXml(
                                mapOf(
                                    "category_id" to serverFolderId,
                                    "_embedded" to mapOf("links" to embeddedLinks),
                                ),
                            )
                            return HttpResponse(201, respXml.toByteArray(Charsets.UTF_8))
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val result = session.saveCurrentOutfitResult("Batched 35")

                assertTrue("Expected SaveOutfitResult.Success, got $result", result is SaveOutfitResult.Success)
                val success = result as SaveOutfitResult.Success
                assertEquals(serverFolderId, success.folderId)
                assertEquals("Batched 35", success.outfitName)
                assertEquals(35, success.linkedItemCount)
                assertEquals(0, success.unconfirmedItemCount)
                assertTrue(success.cofUpdated)

                val itemLinkPosts = calls.filter {
                    it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$serverFolderId?tid=")
                }
                assertEquals("35 worn items must be sent in a single AISv3 batch POST", 1, itemLinkPosts.size)
                val sentLinks = Llsd.parseXml(itemLinkPosts.single().body.orEmpty().toByteArray())
                    .asLlsdMap()?.get("links").asLlsdList().orEmpty()
                assertEquals(35, sentLinks.size)

                val cofLinkPosts = calls.filter {
                    it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$currentOutfitId?tid=")
                }
                assertEquals("Expected 1 COF base outfit update POST", 1, cofLinkPosts.size)
                val cofFolderLinks = session.inventory.value.items[currentOutfitId].orEmpty()
                    .filter { it.assetType == ViewerSession.AT_LINK_FOLDER }
                assertEquals(1, cofFolderLinks.size)
                assertEquals(serverFolderId, cofFolderLinks.single().assetId)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultRollsBackEmptyFolderOnTotalFailureAndPreservesCofBaseOutfit(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000f2")
                val priorOutfitId = UUID.fromString("00000000-0000-4000-8000-0000000000e2")
                val priorBaseLinkId = UUID.fromString("32000000-0000-4000-8000-0000000000e2")
                val baseHttp = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == currentOutfitId) {
                                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                val items = listOf(
                                    mapOf(
                                        "item_id" to wornItemId,
                                        "parent_id" to currentOutfitId,
                                        "name" to "Worn Shirt",
                                        "type" to 5,
                                        "inv_type" to 18,
                                        "flags" to 0,
                                        "asset_id" to UUID.fromString("20000000-0000-4000-8000-000000000003"),
                                    ),
                                    mapOf(
                                        "item_id" to priorBaseLinkId,
                                        "parent_id" to currentOutfitId,
                                        "name" to "Prior Outfit",
                                        "type" to ViewerSession.AT_LINK_FOLDER,
                                        "inv_type" to 8,
                                        "flags" to 0,
                                        "asset_id" to priorOutfitId,
                                    ),
                                )
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to currentOutfitId,
                                            "owner_id" to UUID(0, 1),
                                            "version" to 1,
                                            "descendents" to items.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to items,
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }
                        if (method == "POST" && url.startsWith("http://sim.test/ais/category/$serverFolderId?tid=")) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            return HttpResponse(403, "Forbidden".toByteArray(Charsets.UTF_8))
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val result = session.saveCurrentOutfitResult("Broken Save")

                assertTrue("Expected SaveOutfitResult.Failed, got $result", result is SaveOutfitResult.Failed)
                val failed = result as SaveOutfitResult.Failed
                assertTrue("Expected rollback to succeed", failed.rolledBack)
                val failureReason = failed.failureReason as? app.linkpoint.core.model.SessionNoticeReason.SaveOutfitAllLinksFailed
                assertNotNull("Expected SaveOutfitAllLinksFailed, got ${failed.failureReason}", failureReason)
                assertTrue(failureReason!!.detail.orEmpty().contains("403"))

                // Empty folder must be purged and deleted from server and local inventory.
                assertNull("Rolled-back folder must not remain in local inventory", session.inventory.value.folders[serverFolderId])
                assertTrue(
                    "Expected AISv3 DELETE on rolled-back folder",
                    calls.any { it.method == "DELETE" && it.url == "http://sim.test/ais/category/$serverFolderId" },
                )

                // Existing COF AT_LINK_FOLDER must be preserved and no new COF link POST sent.
                assertTrue(
                    "COF must not be updated when outfit save fails",
                    calls.none { it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$currentOutfitId?tid=") },
                )
                val cofFolderLinks = session.inventory.value.items[currentOutfitId].orEmpty()
                    .filter { it.assetType == ViewerSession.AT_LINK_FOLDER }
                assertEquals(1, cofFolderLinks.size)
                assertEquals(priorOutfitId, cofFolderLinks.single().assetId)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultAbortsWithoutCreatingFolderWhenCofFetchFails(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val calls = CopyOnWriteArrayList<RecordedHttpCall>()
            val baseHttp = buildTestHttp(
                includeAis = true,
                calls = calls,
            )
            val http = object : Http {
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
                    if (url == "http://sim.test/inv") {
                        val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                        val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                        if (folderId == currentOutfitId) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            return HttpResponse(503, "Service Unavailable".toByteArray(Charsets.UTF_8))
                        }
                    }
                    return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                }
            }
            val session = createTestViewerSession(http, scope)
            session.inventoryHttpFetchRetryBaseDelayMs = 0L
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                syncInitialWearables(sim, session)
                assertFalse(currentOutfitId in session.inventory.value.loaded)

                val notices = session.notices.recordIn(scope)
                val foldersBefore = session.inventory.value.folders.keys.toSet()
                calls.clear()

                val result = session.saveCurrentOutfitResult("Incomplete Outfit")

                assertTrue("Expected SaveOutfitResult.Failed on COF 503, got $result", result is SaveOutfitResult.Failed)
                val failed = result as SaveOutfitResult.Failed
                assertFalse("No folder was created, so rolledBack must be false", failed.rolledBack)
                assertEquals(
                    app.linkpoint.core.model.SessionNoticeReason.CofLoadFailedBeforeSave,
                    failed.failureReason,
                )
                val _ = notices.awaitState(what = "ViewerNotice.Error on COF 503") { list ->
                    list.any { it is ViewerNotice.Error }
                }
                assertTrue(
                    "Must NOT send any AIS folder creation or link POSTs when COF fails to load",
                    calls.none { it.url.startsWith("http://sim.test/ais/") },
                )
                assertTrue(
                    "Must NOT send UDP CreateInventoryFolder when COF fails to load",
                    sim.packets.none { it.first == Msg.CreateInventoryFolder },
                )
                assertTrue(
                    "Must NOT send UDP LinkInventoryItem when COF fails to load",
                    sim.packets.none { it.first == Msg.LinkInventoryItem },
                )
                assertEquals(
                    "Local inventory folders must remain unchanged",
                    foldersBefore,
                    session.inventory.value.folders.keys,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultDoesNotThrowWhenRollbackAlsoFails(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000f3")
                val baseHttp = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.startsWith("http://sim.test/ais/category/$serverFolderId")) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            return HttpResponse(403, "Forbidden".toByteArray(Charsets.UTF_8))
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val result = session.saveCurrentOutfitResult("Rollback Fails")

                assertTrue("Expected SaveOutfitResult.Failed, got $result", result is SaveOutfitResult.Failed)
                val failed = result as SaveOutfitResult.Failed
                assertFalse("Rollback failure must set rolledBack=false without throwing", failed.rolledBack)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultReportsPartialFailureWithoutUpdatingCofBaseOutfit(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000f4")
                val wornItemIds = (1..5).map { UUID.fromString("33000000-0000-4000-8000-0000000000%02x".format(it)) }
                val cofLinkIds = (1..5).map { UUID.fromString("34000000-0000-4000-8000-0000000000%02x".format(it)) }
                val baseHttp = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == currentOutfitId) {
                                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                val items = wornItemIds.mapIndexed { idx, targetId ->
                                    mapOf(
                                        "item_id" to cofLinkIds[idx],
                                        "parent_id" to currentOutfitId,
                                        "name" to "Item $idx",
                                        "type" to 24,
                                        "inv_type" to 6,
                                        "flags" to 0,
                                        "asset_id" to targetId,
                                    )
                                }
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to currentOutfitId,
                                            "owner_id" to UUID(0, 1),
                                            "version" to 1,
                                            "descendents" to items.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to items,
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }
                        if (method == "POST" && url.startsWith("http://sim.test/ais/category/$serverFolderId?tid=")) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            // Confirm only 3 of the 5 links.
                            val embeddedLinks = LinkedHashMap<String, Any>()
                            for (targetId in wornItemIds.take(3)) {
                                val newLinkId = UUID.randomUUID()
                                embeddedLinks[newLinkId.toString()] = mapOf(
                                    "item_id" to newLinkId,
                                    "linked_id" to targetId,
                                )
                            }
                            val respXml = Llsd.toXml(
                                mapOf(
                                    "category_id" to serverFolderId,
                                    "_embedded" to mapOf("links" to embeddedLinks),
                                ),
                            )
                            return HttpResponse(201, respXml.toByteArray(Charsets.UTF_8))
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val result = session.saveCurrentOutfitResult("Partial Look")

                assertTrue("Expected SaveOutfitResult.PartialFailure, got $result", result is SaveOutfitResult.PartialFailure)
                val partial = result as SaveOutfitResult.PartialFailure
                assertEquals(serverFolderId, partial.folderId)
                assertEquals("Partial Look", partial.outfitName)
                assertEquals(3, partial.linkedItemCount)
                assertEquals(2, partial.failedItemCount)
                assertNotNull("Partial folder must remain so user can inspect or delete it", session.inventory.value.folders[serverFolderId])
                assertTrue(
                    "COF base outfit must not be updated on partial failure",
                    calls.none { it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$currentOutfitId?tid=") },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultPreservesPartialUdpLinksWithoutRollingBackFolder(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000f6")
                var createdFolderId: UUID? = null
                val wornItemIds = (1..5).map { UUID.fromString("35000000-0000-4000-8000-0000000000%02x".format(it)) }
                val cofLinkIds = (1..5).map { UUID.fromString("36000000-0000-4000-8000-0000000000%02x".format(it)) }
                val baseHttp = buildTestHttp(
                    includeAis = false,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == currentOutfitId) {
                                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                val items = wornItemIds.mapIndexed { idx, targetId ->
                                    mapOf(
                                        "item_id" to cofLinkIds[idx],
                                        "parent_id" to currentOutfitId,
                                        "name" to "Item $idx",
                                        "type" to 24,
                                        "inv_type" to 6,
                                        "flags" to 0,
                                        "asset_id" to targetId,
                                    )
                                }
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to currentOutfitId,
                                            "owner_id" to UUID(0, 1),
                                            "version" to 1,
                                            "descendents" to items.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to items,
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                            if (folderId == createdFolderId) {
                                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                val reconciledLinkId = UUID.fromString("36000000-0000-4000-8000-0000000000a1")
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to folderId,
                                            "owner_id" to UUID(0, 1),
                                            "version" to 2,
                                            "descendents" to 1,
                                            "categories" to emptyList<Any>(),
                                            "items" to listOf(
                                                mapOf(
                                                    "item_id" to reconciledLinkId,
                                                    "parent_id" to folderId,
                                                    "name" to "Item 1",
                                                    "type" to 24,
                                                    "inv_type" to 6,
                                                    "flags" to 0,
                                                    "asset_id" to wornItemIds[1],
                                                ),
                                            ),
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                var linkAttempts = 0
                val purgedFolders = CopyOnWriteArrayList<UUID>()
                val removedFolders = CopyOnWriteArrayList<UUID>()
                val cofLinkedTargets = CopyOnWriteArrayList<UUID>()
                val udpSender = object : UdpInventoryPacketSender {
                    override fun createFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) {
                        createdFolderId = folderId
                    }
                    override fun updateFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) {}
                    override fun moveFolder(folderId: UUID, targetFolderId: UUID) {}
                    override fun removeFolder(folderId: UUID) {
                        removedFolders += folderId
                    }
                    override fun purgeFolder(folderId: UUID) {
                        purgedFolders += folderId
                    }
                    override fun moveItem(itemId: UUID, targetFolderId: UUID, newName: String) {}
                    override fun removeItem(itemId: UUID) {}
                    override suspend fun linkItem(
                        folderId: UUID,
                        targetId: UUID,
                        assetType: Int,
                        invType: Int,
                        name: String,
                        description: String,
                    ): String? {
                        if (folderId == currentOutfitId) {
                            cofLinkedTargets += targetId
                            return UUID.randomUUID().toString()
                        }
                        return when (linkAttempts++) {
                            0 -> UUID.randomUUID().toString()
                            1 -> null
                            2 -> UUID.randomUUID().toString()
                            else -> throw IOException("UDP link send failed")
                        }
                    }
                }
                session.setInventoryRepositoryForTest(
                    InventoryRepository(
                        aisClient = null,
                        udpDataSource = UdpInventoryDataSource(
                            packetSender = udpSender,
                            folderIdGenerator = { serverFolderId },
                        ),
                    ),
                )

                val result = session.saveCurrentOutfitResult("Partial UDP Look")

                assertTrue("Expected SaveOutfitResult.PartialFailure, got $result", result is SaveOutfitResult.PartialFailure)
                val partial = result as SaveOutfitResult.PartialFailure
                assertEquals("Partial UDP Look", partial.outfitName)
                assertEquals(3, partial.linkedItemCount)
                assertEquals(2, partial.failedItemCount)
                assertEquals("UDP link send failed", partial.reason)
                assertNotNull(
                    "Partial outfit folder must not be rolled back",
                    session.inventory.value.folders[partial.folderId],
                )
                assertTrue("Must not purge partial outfit folder", purgedFolders.isEmpty())
                assertTrue("Must not remove partial outfit folder", removedFolders.isEmpty())
                assertTrue("COF base outfit must not be updated on partial UDP failure", cofLinkedTargets.isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultAppliesVersionsAndRollsBackWhenPartialExceptionHasZeroLinks(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000f7")
                val wornItemIds = (1..3).map { UUID.fromString("37000000-0000-4000-8000-0000000000%02x".format(it)) }
                val cofLinkIds = (1..3).map { UUID.fromString("38000000-0000-4000-8000-0000000000%02x".format(it)) }
                val baseHttp = buildTestHttp(
                    includeAis = false,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == currentOutfitId) {
                                val items = wornItemIds.mapIndexed { idx, targetId ->
                                    mapOf(
                                        "item_id" to cofLinkIds[idx],
                                        "parent_id" to currentOutfitId,
                                        "name" to "Item $idx",
                                        "type" to 24,
                                        "inv_type" to 6,
                                        "flags" to 0,
                                        "asset_id" to targetId,
                                    )
                                }
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to currentOutfitId,
                                            "owner_id" to UUID(0, 1),
                                            "version" to 1,
                                            "descendents" to items.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to items,
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                val removedFolders = CopyOnWriteArrayList<UUID>()
                val fakeAis = object : AisOperations {
                    override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
                    override suspend fun moveCategory(folderId: String, targetFolderId: String): String = folderId
                    override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = serverFolderId.toString()
                    override suspend fun deleteFolder(folderId: String): Boolean {
                        removedFolders += UUID.fromString(folderId)
                        return true
                    }
                    override suspend fun deleteItem(itemId: String): Boolean = true
                    override suspend fun postInventory(folderId: String, jsonPayload: String): String = ""
                    override suspend fun purgeFolder(folderId: String): Boolean = true
                    override suspend fun createLinksWithVersions(folderId: String, links: List<AisLinkRequest>): AisMutationResult<List<String?>> = throw PartialBatchCreateLinksException(
                        partialResult = AisMutationResult(
                            value = emptyList(),
                            categoryVersions = mapOf(myOutfitsId.toString() to 7),
                            usedAis = true,
                        ),
                        firstError = AisHttpException(403, "Forbidden"),
                        failedIndices = links.indices.toSet(),
                    )
                }
                session.setInventoryRepositoryForTest(
                    InventoryRepository(
                        aisClient = fakeAis,
                        udpDataSource = UdpInventoryDataSource(),
                    ),
                )

                val result = session.saveCurrentOutfitResult("Empty Partial Look")

                assertTrue("Expected SaveOutfitResult.Failed when savedCount == 0, got $result", result is SaveOutfitResult.Failed)
                val failed = result as SaveOutfitResult.Failed
                assertTrue("Folder must still be rolled back when zero links succeeded", failed.rolledBack)
                assertEquals(7, session.inventory.value.folders[myOutfitsId]?.version)
                assertTrue("Rollback must remove created folder", serverFolderId in removedFolders)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultAcceptsEmptyBody2xxAisResponseWithoutFalseFailure(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000f5")
                val baseHttp = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (method == "POST" && url.startsWith("http://sim.test/ais/category/$serverFolderId?tid=")) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            return HttpResponse(201, ByteArray(0))
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val result = session.saveCurrentOutfitResult("Empty 2xx Outfit")

                assertTrue("Empty-body 2xx AISv3 response must succeed, got $result", result is SaveOutfitResult.Success)
                val success = result as SaveOutfitResult.Success
                assertEquals(1, success.linkedItemCount)
                assertEquals(1, success.unconfirmedItemCount)
                assertFalse("Saved folder must be marked unloaded so next open refreshes links", serverFolderId in session.inventory.value.loaded)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun deleteInventoryFolderResultRemovesMatchingCofBaseOutfitLink(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val activeOutfitFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000f6")
                val activeOutfitCofLinkId = UUID.fromString("35000000-0000-4000-8000-0000000000f6")
                val baseHttp = buildTestHttp(includeAis = true, calls = calls)
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == currentOutfitId) {
                                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                val items = listOf(
                                    mapOf(
                                        "item_id" to wornItemId,
                                        "parent_id" to currentOutfitId,
                                        "name" to "Worn Shirt",
                                        "type" to 5,
                                        "inv_type" to 18,
                                        "flags" to 0,
                                        "asset_id" to UUID.fromString("20000000-0000-4000-8000-000000000003"),
                                    ),
                                    mapOf(
                                        "item_id" to activeOutfitCofLinkId,
                                        "parent_id" to currentOutfitId,
                                        "name" to "Active Outfit",
                                        "type" to ViewerSession.AT_LINK_FOLDER,
                                        "inv_type" to 8,
                                        "flags" to 0,
                                        "asset_id" to activeOutfitFolderId,
                                    ),
                                )
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to currentOutfitId,
                                            "owner_id" to UUID(0, 1),
                                            "version" to 1,
                                            "descendents" to items.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to items,
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                val login = buildLogin(sim, "http://sim.test/seed").copy(
                    inventorySkeleton = skeletonFolders() + InventoryFolder(
                        id = activeOutfitFolderId,
                        parentId = myOutfitsId,
                        name = "Active Outfit",
                        typeDefault = 47,
                        version = 1,
                    ),
                )
                session.connect(login)
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val deleteResult = session.deleteInventoryFolderResult(activeOutfitFolderId)

                assertTrue("Expected OutfitActionResult.Success, got $deleteResult", deleteResult is OutfitActionResult.Success)
                assertNull(session.inventory.value.folders[activeOutfitFolderId])
                assertTrue(
                    "Expected AISv3 DELETE for COF AT_LINK_FOLDER item",
                    calls.any { it.method == "DELETE" && it.url == "http://sim.test/ais/item/$activeOutfitCofLinkId" },
                )
                val remainingCofFolderLinks = session.inventory.value.items[currentOutfitId].orEmpty()
                    .filter { it.assetType == ViewerSession.AT_LINK_FOLDER }
                assertTrue("Matching AT_LINK_FOLDER link must be removed from local COF state", remainingCofFolderLinks.isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun partialBatchAisCreateLinksUdpFallbackDoesNotRollbackCofFolderVersion(): Unit = runBlocking {
        val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000093")
        val outfitItemIds = (1..52).map { UUID.fromString("51000000-0000-4000-8000-0000000005%02x".format(it)) }
        val outfitTargetIds = (1..52).map { UUID.fromString("61000000-0000-4000-8000-0000000005%02x".format(it)) }
        val folders = skeletonFolders() + InventoryFolder(outfitFolderId, myOutfitsId, "Large Outfit", -1, 1)

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val baseHttp = buildTestHttp(includeAis = true, calls = calls)
                var aisCreateLinkBatchCalls = 0
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == currentOutfitId || folderId == outfitFolderId) {
                                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                val items = if (folderId == currentOutfitId) {
                                    emptyList()
                                } else {
                                    outfitItemIds.mapIndexed { idx, id ->
                                        mapOf(
                                            "item_id" to id,
                                            "parent_id" to outfitFolderId,
                                            "name" to "Outfit Piece $idx",
                                            "type" to 24,
                                            "inv_type" to 6,
                                            "flags" to 0,
                                            "asset_id" to outfitTargetIds[idx],
                                        )
                                    }
                                }
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to folderId,
                                            "owner_id" to UUID(0, 1),
                                            "version" to 1,
                                            "descendents" to items.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to items,
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }

                        if (method == "POST" && url.startsWith("http://sim.test/ais/category/$currentOutfitId")) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            aisCreateLinkBatchCalls++
                            if (aisCreateLinkBatchCalls == 1) {
                                val parsedBody = Llsd.parseXml(body ?: ByteArray(0)).asLlsdMap()!!
                                val reqLinks = parsedBody["links"].asLlsdList()!!
                                val embeddedLinks = LinkedHashMap<String, Any>()
                                for (entry in reqLinks) {
                                    val entryMap = entry.asLlsdMap()!!
                                    val targetId = entryMap["linked_id"] ?: entryMap["asset_id"]
                                    val linkId = UUID.randomUUID()
                                    embeddedLinks[linkId.toString()] = mapOf(
                                        "item_id" to linkId,
                                        "linked_id" to targetId,
                                    )
                                }
                                val respXml = Llsd.toXml(
                                    mapOf(
                                        "category_id" to currentOutfitId,
                                        "_updated_category_versions" to mapOf(currentOutfitId.toString() to 51),
                                        "_embedded" to mapOf("links" to embeddedLinks),
                                    ),
                                )
                                return HttpResponse(201, respXml.toByteArray(Charsets.UTF_8))
                            }
                            return HttpResponse(503, "Service Unavailable".toByteArray(Charsets.UTF_8))
                        }

                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }

                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed").copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it.containsKey("InventoryAPIv3") }
                syncInitialWearables(sim, session)

                // 52 items + 1 outfit folder link = 53 links total: chunk 1 (50) via AIS -> version 51,
                // chunk 2 (3) returns HTTP 503 -> falls back to UDP and increments COF version 3 times to 54.
                assertTrue(session.wearOutfitFolder(outfitFolderId, replace = true))
                sim.awaitCondition(what = "3 LinkInventoryItem packets") {
                    sim.received.count { it == Msg.LinkInventoryItem } >= 3
                }
                assertEquals(2, aisCreateLinkBatchCalls)
                assertEquals(3, sim.received.count { it == Msg.LinkInventoryItem })
                assertEquals(
                    "Post-UDP folder version (51 + 3 = 54) must not be rolled back by pre-UDP AIS categoryVersions (51)",
                    54,
                    session.inventory.value.folders[currentOutfitId]?.version,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun udpInventoryDescendentsDeduplicatesRetransmittedPacketsAndWaitsForUniqueCount(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = if (url == "http://sim.test/seed") {
                        HttpResponse(200, Llsd.toXml(emptyMap<String, String>()).toByteArray())
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                delay(150)

                val subFolder = InventoryFolder(
                    id = UUID.fromString("00000000-0000-4000-8000-000000000701"),
                    parentId = userFolderId,
                    name = "UDP Dedup Subfolder",
                    typeDefault = -1,
                    version = 1,
                )
                val firstItem = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000701"),
                    parentId = userFolderId,
                    name = "First UDP Note",
                    assetType = 7,
                    invType = 7,
                    description = "Packet 1",
                    assetId = UUID.fromString("20000000-0000-4000-8000-000000000701"),
                )
                val secondItem = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000702"),
                    parentId = userFolderId,
                    name = "Second UDP Note",
                    assetType = 7,
                    invType = 7,
                    description = "Packet 2",
                    assetId = UUID.fromString("20000000-0000-4000-8000-000000000702"),
                )

                val fetchJob = scope.launch {
                    session.fetchInventoryFolder(userFolderId)
                }
                val _ = sim.awaitPacket(Msg.FetchInventoryDescendents)

                // Packet 1 delivers 2 unique records out of 3 expected descendents.
                val packet1 = Messages.inventoryDescendents(
                    folderId = userFolderId,
                    ownerId = sim.agent,
                    version = 7,
                    descendents = 3,
                    folders = listOf(subFolder),
                    items = listOf(firstItem),
                )
                sim.inject(packet1)
                // Retransmit packet 1 twice: total raw records would be 6 >= 3, but unique records is still 2 < 3.
                sim.inject(packet1)
                sim.inject(packet1)
                delay(150)
                assertTrue("Fetch must still be waiting for the 3rd unique descendent", fetchJob.isActive)
                assertFalse("Folder must not be marked loaded before unique count reaches descendents", userFolderId in session.inventory.value.loaded)

                // Packet 2 delivers the 3rd unique record -> completes fetch.
                sim.inject(
                    Messages.inventoryDescendents(
                        folderId = userFolderId,
                        ownerId = sim.agent,
                        version = 7,
                        descendents = 3,
                        folders = emptyList(),
                        items = listOf(secondItem),
                    ),
                )
                fetchJob.join()

                val inv = session.inventory.value
                assertTrue(userFolderId in inv.loaded)
                assertEquals("UDP Dedup Subfolder", inv.folders[subFolder.id]?.name)
                assertEquals(
                    listOf("First UDP Note", "Second UDP Note"),
                    inv.items[userFolderId].orEmpty().map { it.name },
                )
                assertEquals(7, inv.folders[userFolderId]?.version)
                assertEquals(3, inv.folders[userFolderId]?.descendents)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun destinationGuardrailsRejectCurrentOutfitTrashAndMissingFoldersWithoutMutatingState(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val cofSubfolderId = UUID.fromString("00000000-0000-4000-8000-000000000146")
                val missingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000999")
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                val login = buildLogin(sim, "http://sim.test/seed").copy(
                    inventorySkeleton = skeletonFolders() + InventoryFolder(
                        id = cofSubfolderId,
                        parentId = currentOutfitId,
                        name = "Nested COF",
                        typeDefault = -1,
                        version = 1,
                    ),
                )
                session.connect(login)
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                session.fetchInventoryFolder(notecardsId)

                val beforeSnapshot = session.inventory.value
                calls.clear()

                for (badDest in listOf(currentOutfitId, cofSubfolderId, trashId, missingFolderId)) {
                    assertThrows("moveInventoryFolderAsync must reject $badDest", IllegalArgumentException::class.java) {
                        runBlocking { session.moveInventoryFolderAsync(childFolderId, badDest) }
                    }
                    assertThrows("moveInventoryItemAsync must reject $badDest", IllegalArgumentException::class.java) {
                        runBlocking { session.moveInventoryItemAsync(notecardItemId, badDest) }
                    }
                    assertThrows("copyInventoryItemAsync must reject $badDest", IllegalArgumentException::class.java) {
                        runBlocking { session.copyInventoryItemAsync(notecardItemId, badDest) }
                    }
                    assertThrows("createInventoryLinkAsync must reject $badDest", IllegalArgumentException::class.java) {
                        runBlocking { session.createInventoryLinkAsync(notecardItemId, badDest) }
                    }
                    assertThrows("moveInventoryTargetsBulkAsync must reject $badDest", IllegalArgumentException::class.java) {
                        runBlocking {
                            val _ = session.moveInventoryTargetsBulkAsync(
                                folderIds = listOf(childFolderId),
                                itemIds = listOf(notecardItemId),
                                destinationFolderId = badDest,
                            )
                        }
                    }
                }

                assertEquals("Rejected mutations must not mutate local inventory state", beforeSnapshot, session.inventory.value)
                assertTrue("Rejected mutations must not send AIS requests", calls.none { it.url.startsWith("http://sim.test/ais/") })

                // Explicit trash helpers must still move user folders and items into Trash
                session.trashInventoryItemAsync(notecardItemId)
                assertEquals(trashId, session.inventory.value.findItem(notecardItemId)?.parentId)
                session.trashInventoryFolderAsync(childFolderId)
                assertEquals(trashId, session.inventory.value.folders[childFolderId]?.parentId)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun fetchInventoryFolderViaUdpPersistsMetadataAndMarksCofVersionFresh(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = if (url == "http://sim.test/seed") {
                        HttpResponse(200, Llsd.toXml(emptyMap<String, String>()).toByteArray())
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                delay(150)

                session.appearanceBakeCoordinator.markCofVersionStale()
                assertTrue("COF version must start marked stale", session.appearanceBakeCoordinator.isCofVersionStale)

                val cofLink = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000801"),
                    parentId = currentOutfitId,
                    name = "Worn Jacket Link",
                    assetType = 24,
                    invType = 18,
                    description = "",
                    assetId = UUID.fromString("20000000-0000-4000-8000-000000000801"),
                )
                val responder = scope.launch {
                    val _ = sim.awaitPacket(Msg.FetchInventoryDescendents)
                    sim.inject(
                        Messages.inventoryDescendents(
                            folderId = currentOutfitId,
                            ownerId = sim.agent,
                            version = 19,
                            descendents = 1,
                            folders = emptyList(),
                            items = listOf(cofLink),
                        ),
                    )
                }

                session.fetchInventoryFolder(currentOutfitId)
                responder.join()

                val cofFolder = session.inventory.value.folders[currentOutfitId]
                assertNotNull(cofFolder)
                assertEquals(19, cofFolder!!.version)
                assertEquals(1, cofFolder.descendents)
                assertFalse(
                    "UDP COF fetch must trigger appearanceBakeCoordinator.markCofVersionFresh()",
                    session.appearanceBakeCoordinator.isCofVersionStale,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun copyInventoryItemAsyncRejectsNoCopyItemsLinksAndTrashedItemsWithoutMutatingState(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = false, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                val noCopyId = UUID.fromString("10000000-0000-4000-8000-000000000501")
                val linkId = UUID.fromString("10000000-0000-4000-8000-000000000502")
                val trashedCopyableId = UUID.fromString("10000000-0000-4000-8000-000000000503")
                val noCopyItem = InventoryItem(
                    id = noCopyId,
                    parentId = notecardsId,
                    name = "No-Copy Note",
                    assetType = 7,
                    invType = 7,
                    description = "",
                    assetId = UUID.randomUUID(),
                    ownerMask = InventoryPermissions.PERM_TRANSFER or InventoryPermissions.PERM_MODIFY,
                )
                val linkItem = InventoryItem(
                    id = linkId,
                    parentId = notecardsId,
                    name = "Linked Note",
                    assetType = 24,
                    invType = 7,
                    description = "",
                    assetId = noCopyId,
                )
                val trashedItem = InventoryItem(
                    id = trashedCopyableId,
                    parentId = trashId,
                    name = "Trashed Note",
                    assetType = 7,
                    invType = 7,
                    description = "",
                    assetId = UUID.randomUUID(),
                    ownerMask = InventoryPermissions.PERM_ALL,
                )

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<app.linkpoint.core.model.InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = invFlow.value.items + mapOf(
                        notecardsId to listOf(noCopyItem, linkItem),
                        trashId to listOf(trashedItem),
                    ),
                    loaded = invFlow.value.loaded + setOf(notecardsId, trashId),
                )

                val beforeSnapshot = session.inventory.value
                sim.received.clear()

                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.copyInventoryItemAsync(noCopyId, userFolderId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.copyInventoryItemAsync(linkId, userFolderId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.copyInventoryItemAsync(trashedCopyableId, userFolderId) }
                }

                assertEquals("Rejected copies must not insert local duplicates", beforeSnapshot, session.inventory.value)
                assertTrue("Rejected copies must not send CopyInventoryItem UDP", sim.received.none { it == Msg.CopyInventoryItem })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun activeItemSessionEntryPointsRejectTrashedItemsWithClearErrors(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val http = buildTestHttp(includeAis = false, calls = CopyOnWriteArrayList())
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                val trashedShirt = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000601"),
                    parentId = trashId,
                    name = "Trashed Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                )
                val trashedObject = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000602"),
                    parentId = trashId,
                    name = "Trashed Crate",
                    assetType = 6,
                    invType = 6,
                    description = "",
                    assetId = UUID.randomUUID(),
                )
                val trashedGesture = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000603"),
                    parentId = trashId,
                    name = "Trashed Wave",
                    assetType = 21,
                    invType = 20,
                    description = "",
                    assetId = UUID.randomUUID(),
                )

                val notices = session.notices.recordIn(scope)
                sim.received.clear()

                val wearRes = session.wearItemResult(trashedShirt, replace = true)
                assertTrue("wearItemResult must fail for trashed item, got $wearRes", wearRes is OutfitActionResult.Failed)
                assertTrue((wearRes as OutfitActionResult.Failed).reason.contains("Trash", ignoreCase = true))

                val attachRes = session.attachInventoryItemResult(trashedObject, attachmentPt = 0, add = true)
                assertTrue("attachInventoryItemResult must fail for trashed item, got $attachRes", attachRes is OutfitActionResult.Failed)
                assertTrue((attachRes as OutfitActionResult.Failed).reason.contains("Trash", ignoreCase = true))

                val rezRes = session.rezInventoryItemResult(trashedObject)
                assertTrue("rezInventoryItemResult must fail for trashed item, got $rezRes", rezRes is OutfitActionResult.Failed)
                assertTrue((rezRes as OutfitActionResult.Failed).reason.contains("Trash", ignoreCase = true))

                val playErr = assertThrows(IllegalArgumentException::class.java) {
                    session.playGestureItem(trashedGesture)
                }
                assertTrue(playErr.message.orEmpty().contains("Trash", ignoreCase = true))

                val activateErr = assertThrows(IllegalArgumentException::class.java) {
                    session.activateGesture(trashedGesture)
                }
                assertTrue(activateErr.message.orEmpty().contains("Trash", ignoreCase = true))

                assertTrue("activateGesture must not add trashed gesture to activeGestures", session.activeGestures.value.isEmpty())
                assertTrue(
                    "Trashed active actions must not send wear/attach/rez/gesture packets",
                    sim.received.none {
                        it == Msg.AgentIsNowWearing ||
                            it == Msg.RezSingleAttachmentFromInv ||
                            it == Msg.RezObject ||
                            it == Msg.ActivateGestures
                    },
                )
                val _ = notices.awaitState(what = "5 error notices") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().size >= 5
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun rawInventoryMutationsRejectCurrentOutfitSourcesAndDestinationsWithoutRepositoryCalls(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val cofSubfolderId = UUID.fromString("00000000-0000-4000-8000-000000000146")
                val cofItemId = UUID.fromString("10000000-0000-4000-8000-000000000701")
                val cofItem = InventoryItem(
                    id = cofItemId,
                    parentId = currentOutfitId,
                    name = "Worn Jacket",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.fromString("20000000-0000-4000-8000-000000000701"),
                    ownerMask = InventoryPermissions.PERM_ALL,
                )
                val normalItem = InventoryItem(
                    id = notecardItemId,
                    parentId = notecardsId,
                    name = "Welcome Guide",
                    assetType = 7,
                    invType = 7,
                    description = "",
                    assetId = notecardAssetId,
                    ownerMask = InventoryPermissions.PERM_ALL,
                )

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<app.linkpoint.core.model.InventoryState>
                invFlow.value = invFlow.value.copy(
                    folders = invFlow.value.folders + (cofSubfolderId to InventoryFolder(cofSubfolderId, currentOutfitId, "Nested COF", -1, 1)),
                    items = invFlow.value.items + mapOf(
                        currentOutfitId to listOf(cofItem),
                        notecardsId to listOf(normalItem),
                    ),
                    loaded = invFlow.value.loaded + setOf(currentOutfitId, cofSubfolderId, notecardsId),
                )

                val beforeSnapshot = session.inventory.value
                calls.clear()
                sim.received.clear()

                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.createInventoryFolderAsync(currentOutfitId, "Bad Subfolder") }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.createInventoryFolderAsync(cofSubfolderId, "Bad Nested Subfolder") }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    session.createInventoryFolder(currentOutfitId, "Bad Async Subfolder")
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.moveInventoryFolderAsync(userFolderId, currentOutfitId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.moveInventoryFolderAsync(cofSubfolderId, userFolderId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.renameInventoryItemAsync(cofItemId, "Renamed COF Item") }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.moveInventoryItemAsync(cofItemId, userFolderId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.moveInventoryItemAsync(notecardItemId, currentOutfitId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.copyInventoryItemAsync(cofItemId, userFolderId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.copyInventoryItemAsync(notecardItemId, currentOutfitId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.trashInventoryItemAsync(cofItemId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.createInventoryLinkAsync(cofItemId, userFolderId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.createInventoryLinkAsync(notecardItemId, currentOutfitId) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { session.removeInventoryItemAsync(cofItemId) }
                }

                assertEquals("Rejected COF mutations must not modify local inventory state", beforeSnapshot, session.inventory.value)
                assertTrue("Rejected COF mutations must not issue AIS/HTTP calls, got: $calls", calls.isEmpty())
                assertTrue(
                    "Rejected COF mutations must not issue UDP inventory mutation packets",
                    sim.received.none {
                        it == Msg.CreateInventoryFolder ||
                            it == Msg.MoveInventoryFolder ||
                            it == Msg.MoveInventoryItem ||
                            it == Msg.CopyInventoryItem ||
                            it == Msg.RemoveInventoryItem ||
                            it == Msg.UpdateInventoryItem ||
                            it == Msg.LinkInventoryItem
                    },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultRejectsCurrentOutfitAndTrashFolders(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val cofSubfolderId = UUID.fromString("00000000-0000-4000-8000-000000000246")
                val trashedOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000247")
                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<app.linkpoint.core.model.InventoryState>
                invFlow.value = invFlow.value.copy(
                    folders = invFlow.value.folders + mapOf(
                        cofSubfolderId to InventoryFolder(cofSubfolderId, currentOutfitId, "Nested COF", -1, 1),
                        trashedOutfitId to InventoryFolder(trashedOutfitId, trashId, "Trashed Outfit", 47, 1),
                    ),
                )

                val notices = session.notices.recordIn(scope)
                calls.clear()
                sim.received.clear()

                val cofRes = session.wearOutfitFolderResult(currentOutfitId, replace = true)
                assertTrue("wearOutfitFolderResult(cofId) must fail, got $cofRes", cofRes is OutfitActionResult.Failed)
                assertTrue((cofRes as OutfitActionResult.Failed).reason.contains("Current Outfit", ignoreCase = true))

                val cofSubRes = session.wearOutfitFolderResult(cofSubfolderId, replace = false)
                assertTrue("wearOutfitFolderResult(cofSubfolderId) must fail, got $cofSubRes", cofSubRes is OutfitActionResult.Failed)

                val trashRes = session.wearOutfitFolderResult(trashId, replace = true)
                assertTrue("wearOutfitFolderResult(trashId) must fail, got $trashRes", trashRes is OutfitActionResult.Failed)
                assertTrue((trashRes as OutfitActionResult.Failed).reason.contains("Trash", ignoreCase = true))

                val trashedOutfitRes = session.wearOutfitFolderResult(trashedOutfitId, replace = true)
                assertTrue("wearOutfitFolderResult(trashedOutfitId) must fail, got $trashedOutfitRes", trashedOutfitRes is OutfitActionResult.Failed)
                assertTrue((trashedOutfitRes as OutfitActionResult.Failed).reason.contains("Trash", ignoreCase = true))

                assertTrue("Rejected wearOutfitFolderResult must not issue HTTP/AIS calls", calls.isEmpty())
                assertTrue(
                    "Rejected wearOutfitFolderResult must not send appearance/attachment packets",
                    sim.received.none {
                        it == Msg.AgentIsNowWearing ||
                            it == Msg.AgentSetAppearance ||
                            it == Msg.RezSingleAttachmentFromInv
                    },
                )
                val _ = notices.awaitState(what = "4 error notices") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().size >= 4
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun activeItemSessionEntryPointsRejectLinksTargetingTrashedItems(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val http = buildTestHttp(includeAis = false, calls = CopyOnWriteArrayList())
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                val trashedShirt = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000801"),
                    parentId = trashId,
                    name = "Trashed Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                )
                val linkToTrashedShirt = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000802"),
                    parentId = userFolderId,
                    name = "Shirt Link",
                    assetType = 24,
                    invType = 18,
                    description = "",
                    assetId = trashedShirt.id,
                    flags = WearableType.SHIRT.code,
                )
                val trashedCrate = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000803"),
                    parentId = trashId,
                    name = "Trashed Crate",
                    assetType = 6,
                    invType = 6,
                    description = "",
                    assetId = UUID.randomUUID(),
                )
                val linkToTrashedCrate = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000804"),
                    parentId = userFolderId,
                    name = "Crate Link",
                    assetType = 24,
                    invType = 6,
                    description = "",
                    assetId = trashedCrate.id,
                )

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<app.linkpoint.core.model.InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = invFlow.value.items + mapOf(
                        trashId to listOf(trashedShirt, trashedCrate),
                        userFolderId to listOf(linkToTrashedShirt, linkToTrashedCrate),
                    ),
                    loaded = invFlow.value.loaded + setOf(trashId, userFolderId),
                )

                val notices = session.notices.recordIn(scope)
                sim.received.clear()

                val wearRes = session.wearItemResult(linkToTrashedShirt, replace = true)
                assertTrue("wearItemResult must fail for link targeting Trash, got $wearRes", wearRes is OutfitActionResult.Failed)

                val attachRes = session.attachInventoryItemResult(linkToTrashedCrate, attachmentPt = 0, add = true)
                assertTrue("attachInventoryItemResult must fail for link targeting Trash, got $attachRes", attachRes is OutfitActionResult.Failed)

                val rezRes = session.rezInventoryItemResult(linkToTrashedCrate)
                assertTrue("rezInventoryItemResult must fail for link targeting Trash, got $rezRes", rezRes is OutfitActionResult.Failed)

                assertTrue(
                    "Links targeting Trash must not send wear/attach/rez packets",
                    sim.received.none {
                        it == Msg.AgentIsNowWearing ||
                            it == Msg.AgentSetAppearance ||
                            it == Msg.RezSingleAttachmentFromInv ||
                            it == Msg.RezObject
                    },
                )
                val _ = notices.awaitState(what = "3 error notices") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().size >= 3
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveNotecardTextPreservesEmbeddedItemsAcrossCacheFallbackFailClosedAndCreate(): Unit = runBlocking {
        val embeddedBlock = """
            LLEmbeddedItems version 1
            {
            count 1
            {
            ext char index 0
            inv_item	0
            	{
            	item_id	11111111-2222-3333-4444-555555555555
            	name	Preserved Landmark|
            	}
            }
            }
        """.trimIndent()
        val originalAssetBytes = NotecardParser.encodeLindenNotecard(
            bodyText = "Original notecard body",
            embeddedItemsBlock = embeddedBlock.toByteArray(Charsets.UTF_8),
        )
        val uploadedPayloads = CopyOnWriteArrayList<ByteArray>()
        val newAssetId1 = UUID.fromString("30000000-0000-4000-8000-000000000001")
        val newAssetId2 = UUID.fromString("30000000-0000-4000-8000-000000000002")
        val newAssetId3 = UUID.fromString("30000000-0000-4000-8000-000000000003")
        val createdNotecardItemId = UUID.fromString("10000000-0000-4000-8000-000000000099")
        val createdInitialAssetId = UUID.fromString("20000000-0000-4000-8000-000000000099")
        var viewerAssetShouldFail = false
        val uploadAssetIds = ArrayDeque(listOf(newAssetId1, newAssetId2, newAssetId3))

        val tempDir = kotlin.io.path.createTempDirectory("notecard-cache-test").toFile()
        try {
            FakeSim().use { sim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                    val http = object : Http {
                        override suspend fun get(
                            url: String,
                            headers: Map<String, String>,
                            timeoutMs: Int,
                            maxResponseBytes: Int,
                        ): HttpResponse = request("GET", url, null, null, headers, timeoutMs)

                        override suspend fun post(
                            url: String,
                            body: ByteArray,
                            contentType: String,
                            headers: Map<String, String>,
                            timeoutMs: Int,
                            maxResponseBytes: Int,
                        ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs)

                        override suspend fun request(
                            method: String,
                            url: String,
                            body: ByteArray?,
                            contentType: String?,
                            headers: Map<String, String>,
                            timeoutMs: Int,
                            maxResponseBytes: Int,
                        ): HttpResponse {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            return when {
                                url == "http://sim.test/seed" -> HttpResponse(
                                    200,
                                    Llsd.toXml(
                                        mapOf(
                                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                                            "ViewerAsset" to "http://sim.test/asset",
                                            "UpdateNotecardAgentInventory" to "http://sim.test/update_notecard",
                                        ),
                                    ).toByteArray(),
                                )

                                url == "http://sim.test/inv" -> {
                                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                                    val items = if (folderId == notecardsId) {
                                        listOf(
                                            mapOf(
                                                "item_id" to notecardItemId,
                                                "parent_id" to notecardsId,
                                                "name" to "Welcome Guide",
                                                "type" to 7,
                                                "inv_type" to 7,
                                                "desc" to "Guide with attachment",
                                                "asset_id" to notecardAssetId,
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
                                                        "folder_id" to folderId,
                                                        "owner_id" to UUID.randomUUID(),
                                                        "version" to 1,
                                                        "descendents" to items.size,
                                                        "categories" to emptyList<Any>(),
                                                        "items" to items,
                                                    ),
                                                ),
                                            ),
                                        ).toByteArray(),
                                    )
                                }

                                url.startsWith("http://sim.test/asset?notecard_id=") -> {
                                    if (viewerAssetShouldFail) {
                                        HttpResponse(503, "Unavailable".toByteArray())
                                    } else {
                                        HttpResponse(200, originalAssetBytes)
                                    }
                                }

                                url == "http://sim.test/update_notecard" -> HttpResponse(
                                    200,
                                    Llsd.toXml(mapOf("uploader" to "http://sim.test/upload_notecard")).toByteArray(),
                                )

                                url == "http://sim.test/upload_notecard" -> {
                                    uploadedPayloads += (body ?: ByteArray(0))
                                    val minted = uploadAssetIds.removeFirst()
                                    HttpResponse(
                                        200,
                                        Llsd.toXml(
                                            mapOf(
                                                "state" to "complete",
                                                "new_asset" to minted,
                                            ),
                                        ).toByteArray(),
                                    )
                                }

                                else -> HttpResponse(404, ByteArray(0))
                            }
                        }
                    }

                    val diskCache = app.linkpoint.core.cache.DiskByteCache(tempDir, initialMaxBytes = 1024L * 1024L)
                    val session = ViewerSession(
                        http = http,
                        scope = scope,
                        assetDiskCache = diskCache,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                    )
                    session.connect(buildLogin(sim, "http://sim.test/seed"))
                    val _ = session.capabilities.awaitState(what = "notecard caps") {
                        it.containsKey("ViewerAsset") && it.containsKey("UpdateNotecardAgentInventory")
                    }
                    session.fetchInventoryFolder(notecardsId)
                    val notecard = session.inventory.value.items[notecardsId]!!.single()

                    // 1. Cache-hit path: fetchNotecard populates diskCache, then saveNotecardText without
                    // passing embeddedItemsBlock reuses the cached raw asset with zero extra ViewerAsset GETs.
                    val fetched = session.fetchNotecard(notecard)
                    assertEquals("Original notecard body", fetched.bodyText)
                    assertEquals(1, fetched.embeddedItemCount)
                    assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), fetched.embeddedItemsBlock)
                    val assetGetsAfterFetch = calls.count { it.url.startsWith("http://sim.test/asset?notecard_id=") }
                    assertEquals(1, assetGetsAfterFetch)

                    val savedId1 = session.saveNotecardText(notecard, "Edited via cache hit")
                    assertEquals(newAssetId1, savedId1)
                    assertEquals(
                        "Cache hit should avoid a second ViewerAsset GET",
                        1,
                        calls.count { it.url.startsWith("http://sim.test/asset?notecard_id=") },
                    )
                    val parsedUpload1 = NotecardParser.parse(uploadedPayloads.last())
                    assertEquals("Edited via cache hit", parsedUpload1.bodyText)
                    assertEquals(1, parsedUpload1.embeddedItemCount)
                    assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), parsedUpload1.embeddedItemsBlock)

                    // 2. ViewerAsset fallback path: uncached asset ID falls back to ViewerAsset GET before upload.
                    val uncachedAssetId = UUID.fromString("20000000-0000-4000-8000-000000000077")
                    val uncachedNotecard = notecard.copy(assetId = uncachedAssetId)
                    val savedId2 = session.saveNotecardText(uncachedNotecard, "Edited via ViewerAsset fallback")
                    assertEquals(newAssetId2, savedId2)
                    assertTrue(calls.any { it.url == "http://sim.test/asset?notecard_id=$uncachedAssetId" })
                    val parsedUpload2 = NotecardParser.parse(uploadedPayloads.last())
                    assertEquals("Edited via ViewerAsset fallback", parsedUpload2.bodyText)
                    assertEquals(1, parsedUpload2.embeddedItemCount)
                    assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), parsedUpload2.embeddedItemsBlock)

                    // 3. Fail-closed path: uncached asset whose ViewerAsset GET fails aborts with IOException
                    // and never calls UpdateNotecardAgentInventory.
                    viewerAssetShouldFail = true
                    val failingAssetId = UUID.fromString("20000000-0000-4000-8000-000000000088")
                    val updateCallsBeforeFail = calls.count { it.url == "http://sim.test/update_notecard" }
                    val failResult = runCatching {
                        session.saveNotecardText(notecard.copy(assetId = failingAssetId), "Should not overwrite")
                    }
                    assertTrue("Expected IOException when existing notecard cannot be loaded", failResult.exceptionOrNull() is java.io.IOException)
                    assertEquals(
                        "UpdateNotecardAgentInventory must not be called on fail-closed abort",
                        updateCallsBeforeFail,
                        calls.count { it.url == "http://sim.test/update_notecard" },
                    )

                    // 4. createNotecardAsync passes preserveExistingEmbeddedItems = false so it saves
                    // without attempting ViewerAsset GET even when ViewerAsset is failing.
                    val createJob = scope.launch {
                        val createPacket = sim.awaitState(what = "CreateInventoryItem packet") {
                            sim.receivedPackets.firstOrNull { it.first == Msg.CreateInventoryItem }
                        }
                        val reader = WireReader(createPacket.second)
                        val _ = reader.uuid() // agentId
                        val _ = reader.uuid() // sessionId
                        val callbackId = reader.u32()
                        val _ = reader.uuid() // folderId
                        val txId = reader.uuid()
                        sim.inject(
                            Outgoing(
                                Msg.UpdateCreateInventoryItem,
                                encodeUpdateCreateInventoryItem(
                                    agentId = sim.agent,
                                    itemId = createdNotecardItemId,
                                    parentFolderId = notecardsId,
                                    callbackId = callbackId,
                                    name = "Brand New Note",
                                    assetType = 7,
                                    invType = 7,
                                    assetId = createdInitialAssetId,
                                    transactionId = txId,
                                ),
                                reliable = true,
                            ),
                        )
                    }
                    val created = session.createNotecardAsync(
                        folderId = notecardsId,
                        name = "Brand New Note",
                        bodyText = "Fresh body",
                    )
                    createJob.join()
                    assertEquals(createdNotecardItemId, created.id)
                    assertEquals(newAssetId3, created.assetId)
                    assertFalse(
                        "createNotecardAsync must not fetch ViewerAsset for newly created notecard",
                        calls.any { it.url == "http://sim.test/asset?notecard_id=$createdInitialAssetId" },
                    )
                    val parsedUpload3 = NotecardParser.parse(uploadedPayloads.last())
                    assertEquals("Fresh body", parsedUpload3.bodyText)
                    assertEquals(0, parsedUpload3.embeddedItemCount)
                } finally {
                    scope.cancel()
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun udpMoveAndDeleteMutationsIncrementSourceAndTargetParentFolderVersions(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = false, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { it.containsKey("FetchInventoryDescendents2") }
                assertNull(session.capabilities.value["InventoryAPIv3"])

                session.fetchInventoryFolder(notecardsId)

                fun versionOf(folderId: UUID): Int = requireNotNull(session.inventory.value.folders[folderId]).version

                // 1. Move folder (childFolderId: userFolderId -> rootId) increments both source and target parents.
                val rootBeforeMove = versionOf(rootId)
                val userBeforeMove = versionOf(userFolderId)
                session.moveInventoryFolderAsync(childFolderId, rootId)
                assertEquals(userBeforeMove + 1, versionOf(userFolderId))
                assertEquals(rootBeforeMove + 1, versionOf(rootId))

                // 2. Move item across folders (notecardItemId: notecardsId -> userFolderId) increments both parents.
                val notecardsBeforeMove = versionOf(notecardsId)
                val userBeforeItemMove = versionOf(userFolderId)
                session.moveInventoryItemAsync(notecardItemId, userFolderId)
                assertEquals(notecardsBeforeMove + 1, versionOf(notecardsId))
                assertEquals(userBeforeItemMove + 1, versionOf(userFolderId))

                // 3. Same-folder item move/rename increments the folder version only once.
                val userBeforeInPlace = versionOf(userFolderId)
                session.moveInventoryItemAsync(notecardItemId, userFolderId, newName = "In-Place Renamed")
                assertEquals(userBeforeInPlace + 1, versionOf(userFolderId))

                // 4. Delete item (notecardItemId in userFolderId) increments source parent folder version.
                val userBeforeItemDelete = versionOf(userFolderId)
                session.removeInventoryItemAsync(notecardItemId)
                assertEquals(userBeforeItemDelete + 1, versionOf(userFolderId))

                // 5. Delete folder (childFolderId under rootId) increments parent folder version.
                val rootBeforeFolderDelete = versionOf(rootId)
                session.removeInventoryFolderAsync(childFolderId)
                assertEquals(rootBeforeFolderDelete + 1, versionOf(rootId))

                // 6. Deleting an uncached item completes safely without changing known folder versions.
                val userBeforeUnknownDelete = versionOf(userFolderId)
                val rootBeforeUnknownDelete = versionOf(rootId)
                session.removeInventoryItemAsync(UUID.fromString("99999999-0000-4000-8000-000000000099"))
                assertEquals(userBeforeUnknownDelete, versionOf(userFolderId))
                assertEquals(rootBeforeUnknownDelete, versionOf(rootId))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun udpInventoryPacketSenderFireAndForgetMethodsThrowWhenCircuitIsNull(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val calls = CopyOnWriteArrayList<RecordedHttpCall>()
            val http = buildTestHttp(includeAis = false, calls = calls)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)

            val senderField = ViewerSession::class.java.getDeclaredField("udpInventoryPacketSender").apply {
                isAccessible = true
            }
            val sender = senderField.get(session) as UdpInventoryPacketSender
            val expectedMessage = "Not connected to simulator circuit"
            val sampleItem = InventoryItem(
                id = notecardItemId,
                parentId = notecardsId,
                name = "Welcome Guide",
                assetType = 7,
                invType = 7,
                description = "desc",
                assetId = notecardAssetId,
            )

            fun assertThrowsNoCircuit(label: String, block: () -> Unit) {
                try {
                    block()
                    fail("Expected IllegalStateException for $label when circuit is null")
                } catch (e: IllegalStateException) {
                    assertEquals(expectedMessage, e.message)
                }
            }

            assertThrowsNoCircuit("createFolder") { sender.createFolder(childFolderId, userFolderId, "New Folder", -1) }
            assertThrowsNoCircuit("updateFolder") { sender.updateFolder(childFolderId, userFolderId, "Renamed", -1) }
            assertThrowsNoCircuit("moveFolder") { sender.moveFolder(childFolderId, rootId) }
            assertThrowsNoCircuit("removeFolder") { sender.removeFolder(childFolderId) }
            assertThrowsNoCircuit("purgeFolder") { sender.purgeFolder(childFolderId) }
            assertThrowsNoCircuit("moveItem") { sender.moveItem(notecardItemId, userFolderId, "Moved") }
            assertThrowsNoCircuit("updateItem") { sender.updateItem(sampleItem) }
            assertThrowsNoCircuit("removeItem") { sender.removeItem(notecardItemId) }

            // copyItem keeps returning null when circuit is null.
            assertNull(sender.copyItem(notecardItemId, userFolderId, "Copy"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun saveCurrentOutfitResultReturnsRolledBackFalseWhenUdpRollbackHasNullCircuit(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val serverFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000f9")
                val baseHttp = buildTestHttp(
                    includeAis = true,
                    calls = calls,
                    aisCreatedFolderId = serverFolderId,
                )
                lateinit var session: ViewerSession
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url.startsWith("http://sim.test/ais/category/$serverFolderId")) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            // Drop the UDP circuit once the outfit folder has been created so link creation and
                            // rollback fall back to UDP without an active circuit.
                            val circuitField = ViewerSession::class.java.getDeclaredField("circuit").apply {
                                isAccessible = true
                            }
                            circuitField.set(session, null)
                            throw java.io.IOException("AIS unreachable during outfit link/rollback")
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val result = session.saveCurrentOutfitResult("Null Circuit Rollback")

                assertTrue("Expected SaveOutfitResult.Failed, got $result", result is SaveOutfitResult.Failed)
                val failed = result as SaveOutfitResult.Failed
                assertFalse("Null-circuit UDP rollback must report rolledBack=false", failed.rolledBack)
                assertTrue(
                    "Local outfit folder must remain in inventory when UDP rollback fails",
                    serverFolderId in session.inventory.value.folders,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun ensurePlacesFoldersLoadedHydratesViaUdpWhenFetchInventoryDescendents2Missing(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val favoritesId = UUID.fromString("00000000-0000-4000-8000-000000000023")
                val favoriteLandmark = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000231"),
                    parentId = favoritesId,
                    name = "Favorite Plaza",
                    assetType = 3,
                    invType = 3,
                    description = "UDP favorite",
                    assetId = UUID.fromString("20000000-0000-4000-8000-000000000231"),
                )
                val landmarksItem = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-000000000232"),
                    parentId = landmarksId,
                    name = "Sandbox Landmark",
                    assetType = 3,
                    invType = 3,
                    description = "UDP landmark",
                    assetId = UUID.fromString("20000000-0000-4000-8000-000000000232"),
                )
                val itemsByFolder = mapOf(
                    favoritesId to listOf(favoriteLandmark),
                    landmarksId to listOf(landmarksItem),
                )
                val requestedFolders = CopyOnWriteArrayList<UUID>()
                val responder = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    sim.inboundPackets.collect { (msgId, body) ->
                        if (msgId != Msg.FetchInventoryDescendents) return@collect
                        val reader = WireReader(body)
                        val _ = reader.uuid() // agentId
                        val _ = reader.uuid() // sessionId
                        val folderId = reader.uuid()
                        val ownerId = reader.uuid()
                        requestedFolders += folderId
                        val items = itemsByFolder[folderId].orEmpty()
                        sim.inject(
                            Messages.inventoryDescendents(
                                folderId = folderId,
                                ownerId = ownerId,
                                version = 2,
                                descendents = items.size,
                                folders = emptyList(),
                                items = items,
                            ),
                        )
                    }
                }

                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = if (url == "http://sim.test/seed") {
                        HttpResponse(200, Llsd.toXml(emptyMap<String, String>()).toByteArray())
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }
                val login = buildLogin(sim, "http://sim.test/seed").copy(
                    inventorySkeleton = skeletonFolders() + InventoryFolder(favoritesId, rootId, "Favorites", 23, 1),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.state.awaitState(what = "connected") { it == ConnectionState.CONNECTED }

                session.ensurePlacesFoldersLoaded()

                assertTrue("Favorites folder should be loaded via UDP", favoritesId in session.inventory.value.loaded)
                assertTrue("Landmarks folder should be loaded via UDP", landmarksId in session.inventory.value.loaded)
                assertEquals(listOf("Favorite Plaza"), session.inventory.value.items[favoritesId].orEmpty().map { it.name })
                assertEquals(listOf("Sandbox Landmark"), session.inventory.value.items[landmarksId].orEmpty().map { it.name })
                assertTrue("Expected UDP FetchInventoryDescendents for Favorites", favoritesId in requestedFolders)
                assertTrue("Expected UDP FetchInventoryDescendents for Landmarks", landmarksId in requestedFolders)
                responder.cancel()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun ensureCurrentOutfitAndRlvaSharedFolderHydrateViaUdpWhenFetchInventoryDescendents2Missing(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val rlvRootId = UUID.fromString("00000000-0000-4000-8000-000000000901")
                val rlvOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000902")
                val shirtItemId = UUID.fromString("10000000-0000-4000-8000-000000000901")
                val shirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000901")
                val cofLinkItemId = UUID.fromString("10000000-0000-4000-8000-000000000902")

                val shirtItem = InventoryItem(
                    id = shirtItemId,
                    parentId = rlvOutfitsId,
                    name = "RLV Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = shirtAssetId,
                )
                val cofShirtLink = InventoryItem(
                    id = cofLinkItemId,
                    parentId = currentOutfitId,
                    name = "RLV Shirt",
                    assetType = 24, // AT_LINK
                    invType = 18,
                    description = "",
                    assetId = shirtItemId,
                )
                val foldersByParent = mapOf(
                    rlvRootId to listOf(InventoryFolder(rlvOutfitsId, rlvRootId, "Outfits", -1, 1)),
                )
                val itemsByFolder = mapOf(
                    rlvOutfitsId to listOf(shirtItem),
                    currentOutfitId to listOf(cofShirtLink),
                )
                val requestedFolders = CopyOnWriteArrayList<UUID>()
                val responder = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    sim.inboundPackets.collect { (msgId, body) ->
                        if (msgId != Msg.FetchInventoryDescendents) return@collect
                        val reader = WireReader(body)
                        val _ = reader.uuid() // agentId
                        val _ = reader.uuid() // sessionId
                        val folderId = reader.uuid()
                        val ownerId = reader.uuid()
                        requestedFolders += folderId
                        val childFolders = foldersByParent[folderId].orEmpty()
                        val items = itemsByFolder[folderId].orEmpty()
                        sim.inject(
                            Messages.inventoryDescendents(
                                folderId = folderId,
                                ownerId = ownerId,
                                version = 2,
                                descendents = childFolders.size + items.size,
                                folders = childFolders,
                                items = items,
                            ),
                        )
                    }
                }

                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = if (url == "http://sim.test/seed") {
                        HttpResponse(200, Llsd.toXml(emptyMap<String, String>()).toByteArray())
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }
                val login = buildLogin(sim, "http://sim.test/seed").copy(
                    inventorySkeleton = skeletonFolders() + InventoryFolder(rlvRootId, rootId, "#RLV", -1, 1),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.state.awaitState(what = "connected") { it == ConnectionState.CONNECTED }
                session.setRlvaEnabled(true)

                // Inject an owner-say RLVa @getinvworn:=201 command which invokes both
                // hydrateSharedFolderPath and ensureCurrentOutfitFolderLoaded.
                val relayId = UUID.randomUUID()
                sim.inject(
                    Outgoing(
                        Msg.ChatFromSimulator,
                        WireWriter()
                            .str1("Relay")
                            .uuid(relayId)
                            .uuid(sim.agent)
                            .u8(2) // object
                            .u8(8) // owner say
                            .u8(1) // audible
                            .vec3(128f, 128f, 25f)
                            .str2("@getinvworn:=201")
                            .toByteArray(),
                        reliable = true,
                    ),
                )

                val reply = sim.awaitState(timeoutMs = 5_000L, what = "RLVa ChatFromViewer on channel 201") {
                    sim.receivedPackets.asSequence()
                        .filter { it.first == Msg.ChatFromViewer }
                        .mapNotNull { (_, body) ->
                            val r = WireReader(body)
                            val _ = r.uuid() // agentId
                            val _ = r.uuid() // sessionId
                            val text = r.str2()
                            val _ = r.u8() // chatType
                            val channel = r.s32()
                            if (channel == 201) text else null
                        }
                        .firstOrNull()
                }

                assertEquals("|03,Outfits|30", reply)
                assertTrue("#RLV root should be hydrated via UDP", rlvRootId in session.inventory.value.loaded)
                assertTrue("#RLV/Outfits should be hydrated via UDP", rlvOutfitsId in session.inventory.value.loaded)
                assertTrue("Current Outfit should be hydrated via UDP", currentOutfitId in session.inventory.value.loaded)
                assertTrue(rlvRootId in requestedFolders)
                assertTrue(rlvOutfitsId in requestedFolders)
                assertTrue(currentOutfitId in requestedFolders)
                responder.cancel()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun ensureInventoryFoldersLoadedRoutesLibraryThroughFetchLibDescendents2AndRecoversFromUdpTimeout(): Unit = runBlocking {
        // 1. Library folder routes through FetchLibDescendents2 when FetchInventoryDescendents2 is absent.
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000a00")
                val libOwnerId = UUID.fromString("ba2a564a-f0f1-4b82-9c61-b7520bfcd09f")
                val libClothingId = UUID.fromString("00000000-0000-4000-8000-000000000a01")
                val libItemId = UUID.fromString("10000000-0000-4000-8000-000000000a01")
                val libAssetId = UUID.fromString("20000000-0000-4000-8000-000000000a01")
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()

                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                        calls += RecordedHttpCall("POST", url, body.decodeToString(), contentType, headers)
                        return when (url) {
                            "http://sim.test/seed" -> HttpResponse(
                                200,
                                Llsd.toXml(mapOf("FetchLibDescendents2" to "http://sim.test/fetchlib")).toByteArray(),
                            )

                            "http://sim.test/fetchlib" -> HttpResponse(
                                200,
                                Llsd.toXml(
                                    mapOf(
                                        "folders" to listOf(
                                            mapOf(
                                                "folder_id" to libClothingId,
                                                "owner_id" to libOwnerId,
                                                "version" to 2,
                                                "descendents" to 1,
                                                "categories" to emptyList<Any>(),
                                                "items" to listOf(
                                                    mapOf(
                                                        "item_id" to libItemId,
                                                        "parent_id" to libClothingId,
                                                        "name" to "Library Jacket",
                                                        "type" to 5,
                                                        "inv_type" to 18,
                                                        "desc" to "Starter library item",
                                                        "asset_id" to libAssetId,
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
                }

                val login = buildLogin(sim, "http://sim.test/seed").copy(
                    libraryRootId = libRootId.toString(),
                    libraryOwnerId = libOwnerId.toString(),
                    librarySkeleton = listOf(
                        InventoryFolder(libRootId, UUID(0, 0), "Library", 8, 1),
                        InventoryFolder(libClothingId, libRootId, "Clothing", 5, 1),
                    ),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "FetchLibDescendents2 cap") { "FetchLibDescendents2" in it }
                assertFalse("FetchInventoryDescendents2" in session.capabilities.value)

                val loaded = session.ensureInventoryFoldersLoaded(listOf(libClothingId))
                assertTrue("ensureInventoryFoldersLoaded should succeed via FetchLibDescendents2", loaded)
                assertTrue(libClothingId in session.inventory.value.loaded)
                assertEquals(listOf("Library Jacket"), session.inventory.value.items[libClothingId].orEmpty().map { it.name })
                assertTrue("Expected POST to FetchLibDescendents2", calls.any { it.url == "http://sim.test/fetchlib" })
            } finally {
                scope.cancel()
            }
        }

        // 2. When neither HTTP cap is present and UDP never replies, ensureInventoryFoldersLoaded
        // times out safely, returns false, and keeps the session connected.
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = if (url == "http://sim.test/seed") {
                        HttpResponse(200, Llsd.toXml(emptyMap<String, String>()).toByteArray())
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.udpFolderFetchTimeoutMs = 150L
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.state.awaitState(what = "connected") { it == ConnectionState.CONNECTED }

                val loaded = session.ensureInventoryFoldersLoaded(listOf(userFolderId))
                assertFalse("Timed-out UDP fallback must return false", loaded)
                assertFalse("Unanswered folder must not be marked loaded", userFolderId in session.inventory.value.loaded)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                // ensurePlacesFoldersLoaded must also recover cleanly without throwing on UDP timeout.
                session.ensurePlacesFoldersLoaded()
                assertFalse(landmarksId in session.inventory.value.loaded)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun secondLifeHttpFetchRetriesTransientErrorsAndRecovers(): Unit = runBlocking {
        // 1. Transient HTTP 500 twice then HTTP 200 succeeds on the same capability URL without UDP fallback.
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val attempts = java.util.concurrent.atomic.AtomicInteger(0)
            val recoveredItemId = UUID.fromString("10000000-0000-4000-8000-00000000a501")
            val recoveredAssetId = UUID.fromString("20000000-0000-4000-8000-00000000a501")
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when (url) {
                    "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                    )

                    "http://sim.test/inv" -> {
                        val n = attempts.incrementAndGet()
                        if (n < 3) {
                            HttpResponse(500, "Transient failure #$n".toByteArray())
                        } else {
                            val payload = mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to notecardsId,
                                        "owner_id" to sim.agent,
                                        "version" to 4,
                                        "descendents" to 1,
                                        "categories" to emptyList<Any>(),
                                        "items" to listOf(
                                            mapOf(
                                                "item_id" to recoveredItemId,
                                                "parent_id" to notecardsId,
                                                "name" to "Recovered Note",
                                                "type" to 7,
                                                "inv_type" to 7,
                                                "desc" to "Loaded after retry",
                                                "asset_id" to recoveredAssetId,
                                            ),
                                        ),
                                    ),
                                ),
                            )
                            HttpResponse(200, Llsd.toXml(payload).toByteArray())
                        }
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope)
            session.inventoryHttpFetchRetryBaseDelayMs = 0L
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"), grid = Grid.AGNI)
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
                assertFalse(session.gridCapabilityProfile.value.supportsUdpInventoryFolderFetch)

                session.fetchInventoryFolder(notecardsId)
                assertEquals(3, attempts.get())
                assertEquals(listOf("Recovered Note"), session.inventory.value.items[notecardsId].orEmpty().map { it.name })
                assertEquals(0, sim.packets.count { it.first == Msg.FetchInventoryDescendents })
            } finally {
                session.logout()
                scope.cancel()
            }
        }

        // 2. Transient IOException then HTTP 429 then HTTP 200 succeeds without UDP fallback.
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val attempts = java.util.concurrent.atomic.AtomicInteger(0)
            val recoveredItemId = UUID.fromString("10000000-0000-4000-8000-00000000a502")
            val recoveredAssetId = UUID.fromString("20000000-0000-4000-8000-00000000a502")
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when (url) {
                    "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                    )

                    "http://sim.test/inv" -> {
                        when (attempts.incrementAndGet()) {
                            1 -> throw IOException("Simulated connection reset")

                            2 -> HttpResponse(429, "Rate limited".toByteArray())

                            else -> {
                                val payload = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to userFolderId,
                                            "owner_id" to sim.agent,
                                            "version" to 2,
                                            "descendents" to 1,
                                            "categories" to emptyList<Any>(),
                                            "items" to listOf(
                                                mapOf(
                                                    "item_id" to recoveredItemId,
                                                    "parent_id" to userFolderId,
                                                    "name" to "Recovered After IO",
                                                    "type" to 7,
                                                    "inv_type" to 7,
                                                    "desc" to "Loaded after IO + 429",
                                                    "asset_id" to recoveredAssetId,
                                                ),
                                            ),
                                        ),
                                    ),
                                )
                                HttpResponse(200, Llsd.toXml(payload).toByteArray())
                            }
                        }
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope)
            session.inventoryHttpFetchRetryBaseDelayMs = 0L
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"), grid = Grid.AGNI)
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }

                session.fetchInventoryFolder(userFolderId)
                assertEquals(3, attempts.get())
                assertEquals(listOf("Recovered After IO"), session.inventory.value.items[userFolderId].orEmpty().map { it.name })
                assertEquals(0, sim.packets.count { it.first == Msg.FetchInventoryDescendents })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun secondLifeHttpFetchFailsFastWithoutUdpFallbackOnPersistent5xx4xxAndMissingCap(): Unit = runBlocking {
        // 1. Persistent HTTP 503 exhausts bounded retries, sends 0 UDP packets, throws retryable InventoryFetchException.
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val attempts = java.util.concurrent.atomic.AtomicInteger(0)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when (url) {
                    "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                    )

                    "http://sim.test/inv" -> {
                        val _ = attempts.incrementAndGet()
                        HttpResponse(503, "Service Unavailable".toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope)
            session.inventoryHttpFetchRetryBaseDelayMs = 0L
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"), grid = Grid.AGNI)
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }

                val ex = try {
                    session.fetchInventoryFolder(notecardsId)
                    null
                } catch (e: InventoryFetchException) {
                    e
                }
                assertNotNull("Expected InventoryFetchException on persistent HTTP 503", ex)
                assertEquals(503, ex!!.statusCode)
                assertTrue(ex.retryable)
                assertEquals(3, attempts.get())
                assertEquals(0, sim.packets.count { it.first == Msg.FetchInventoryDescendents })
            } finally {
                session.logout()
                scope.cancel()
            }
        }

        // 2. Non-retryable HTTP 403 makes only 1 HTTP attempt, sends 0 UDP packets, throws non-retryable InventoryFetchException.
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val attempts = java.util.concurrent.atomic.AtomicInteger(0)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when (url) {
                    "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                    )

                    "http://sim.test/inv" -> {
                        val _ = attempts.incrementAndGet()
                        HttpResponse(403, "Forbidden".toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope)
            session.inventoryHttpFetchRetryBaseDelayMs = 0L
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"), grid = Grid.AGNI)
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }

                val ex = try {
                    session.fetchInventoryFolder(notecardsId)
                    null
                } catch (e: InventoryFetchException) {
                    e
                }
                assertNotNull("Expected InventoryFetchException on HTTP 403", ex)
                assertEquals(403, ex!!.statusCode)
                assertFalse(ex.retryable)
                assertEquals("Non-retryable 403 must not retry", 1, attempts.get())
                assertEquals(0, sim.packets.count { it.first == Msg.FetchInventoryDescendents })
            } finally {
                session.logout()
                scope.cancel()
            }
        }

        // 3. Missing FetchInventoryDescendents2 on Second Life throws InventoryFetchException without UDP fallback.
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = if (url == "http://sim.test/seed") {
                    HttpResponse(200, Llsd.toXml(emptyMap<String, String>()).toByteArray())
                } else {
                    HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope)
            session.folderFetchCapWaitTimeoutMs = 50L
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"), grid = Grid.AGNI)
                val _ = session.state.awaitState(what = "connected") { it == ConnectionState.CONNECTED }

                val ex = try {
                    session.fetchInventoryFolder(userFolderId)
                    null
                } catch (e: InventoryFetchException) {
                    e
                }
                assertNotNull("Expected InventoryFetchException when cap missing on SL", ex)
                assertNull(ex!!.statusCode)
                assertFalse(ex.retryable)
                assertEquals(0, sim.packets.count { it.first == Msg.FetchInventoryDescendents })

                val batchEx = try {
                    val _ = session.fetchInventoryFoldersBatch(listOf(userFolderId), requireAllRequested = false)
                    null
                } catch (e: InventoryFetchException) {
                    e
                }
                assertNotNull("Expected InventoryFetchException from fetchInventoryFoldersBatch when cap missing on SL", batchEx)
                assertEquals(0, sim.packets.count { it.first == Msg.FetchInventoryDescendents })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun openSimAndLocalGridFallBackToUdpWhenCapMissingOrHttpRetriesExhausted(): Unit = runBlocking {
        // 1. OpenSim retries transient HTTP 500 first, then falls back to UDP FetchInventoryDescendents.
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val attempts = java.util.concurrent.atomic.AtomicInteger(0)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when (url) {
                    "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                    )

                    "http://sim.test/inv" -> {
                        val _ = attempts.incrementAndGet()
                        HttpResponse(500, "OpenSim HTTP failure".toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope)
            session.inventoryHttpFetchRetryBaseDelayMs = 0L
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"), grid = Grid.OSGRID)
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
                assertTrue(session.gridCapabilityProfile.value.supportsUdpInventoryFolderFetch)

                val udpItem = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-00000000b501"),
                    parentId = notecardsId,
                    name = "OpenSim UDP Fallback",
                    assetType = 7,
                    invType = 7,
                    description = "Loaded via UDP after HTTP retries",
                    assetId = UUID.fromString("20000000-0000-4000-8000-00000000b501"),
                )
                val responder = scope.launch {
                    val _ = sim.awaitPacket(Msg.FetchInventoryDescendents)
                    sim.inject(
                        Messages.inventoryDescendents(
                            folderId = notecardsId,
                            ownerId = sim.agent,
                            version = 2,
                            descendents = 1,
                            folders = emptyList(),
                            items = listOf(udpItem),
                        ),
                    )
                }

                session.fetchInventoryFolder(notecardsId)
                responder.join()
                assertEquals(3, attempts.get())
                assertEquals(listOf("OpenSim UDP Fallback"), session.inventory.value.items[notecardsId].orEmpty().map { it.name })
            } finally {
                session.logout()
                scope.cancel()
            }
        }

        // 2. LocalGrid falls back to UDP FetchInventoryDescendents when FetchInventoryDescendents2 is absent.
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = if (url == "http://sim.test/seed") {
                    HttpResponse(200, Llsd.toXml(emptyMap<String, String>()).toByteArray())
                } else {
                    HttpResponse(404, ByteArray(0))
                }
            }
            val session = createTestViewerSession(http, scope)
            session.folderFetchCapWaitTimeoutMs = 50L
            try {
                session.connect(buildLogin(sim, "http://sim.test/seed"), grid = Grid.LOCAL)
                val _ = session.state.awaitState(what = "connected") { it == ConnectionState.CONNECTED }
                assertTrue(session.gridCapabilityProfile.value.supportsUdpInventoryFolderFetch)

                val udpItem = InventoryItem(
                    id = UUID.fromString("10000000-0000-4000-8000-00000000b502"),
                    parentId = userFolderId,
                    name = "LocalGrid UDP Note",
                    assetType = 7,
                    invType = 7,
                    description = "Loaded via UDP on LocalGrid",
                    assetId = UUID.fromString("20000000-0000-4000-8000-00000000b502"),
                )
                val responder = scope.launch {
                    val _ = sim.awaitPacket(Msg.FetchInventoryDescendents)
                    sim.inject(
                        Messages.inventoryDescendents(
                            folderId = userFolderId,
                            ownerId = sim.agent,
                            version = 2,
                            descendents = 1,
                            folders = emptyList(),
                            items = listOf(udpItem),
                        ),
                    )
                }

                session.fetchInventoryFolder(userFolderId)
                responder.join()
                assertEquals(listOf("LocalGrid UDP Note"), session.inventory.value.items[userFolderId].orEmpty().map { it.name })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultFailsAndRollsBackOnUdpLinkRejection(): Unit = runBlocking {
        for (emptyItemsReply in listOf(false, true)) {
            FakeSim().use { sim ->
                sim.suppressLinkInventoryReply = true
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = false, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                try {
                    session.udpLinkReplyTimeoutMs = 500L
                    session.connect(buildLogin(sim, "http://sim.test/seed"))
                    val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                    val responder = scope.launch {
                        val body = sim.awaitPacket(Msg.LinkInventoryItem)
                        val r = WireReader(body)
                        r.uuid() // AgentID
                        r.uuid() // SessionID
                        val callbackId = r.u32()
                        val folderId = r.uuid()
                        val transactionId = r.uuid()
                        val oldItemId = r.uuid()
                        val assetType = r.u8()
                        val invType = r.u8()
                        val name = r.str1()
                        val replyBody = if (emptyItemsReply) {
                            WireWriter()
                                .uuid(sim.agent)
                                .bool(false)
                                .uuid(transactionId)
                                .u8(0)
                                .toByteArray()
                        } else {
                            encodeUpdateCreateInventoryItem(
                                agentId = sim.agent,
                                itemId = UUID.randomUUID(),
                                parentFolderId = folderId,
                                callbackId = callbackId,
                                name = name,
                                assetType = assetType,
                                invType = invType,
                                assetId = oldItemId,
                                transactionId = transactionId,
                                simApproved = false,
                            )
                        }
                        sim.inject(Outgoing(Msg.UpdateCreateInventoryItem, replyBody, true))
                    }

                    val result = session.saveCurrentOutfitResult("Rejected UDP Look ($emptyItemsReply)")
                    responder.join()

                    assertTrue(
                        "Expected SaveOutfitResult.Failed on simApproved=false (emptyItems=$emptyItemsReply), got $result",
                        result is SaveOutfitResult.Failed,
                    )
                    val failed = result as SaveOutfitResult.Failed
                    assertTrue("Rejected outfit folder must be rolled back", failed.rolledBack)
                    sim.awaitCondition(what = "RemoveInventoryFolder on rollback") { Msg.RemoveInventoryFolder in sim.received }
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultFailsAndRollsBackOnDroppedUdpLinkMissingFromRefresh(): Unit = runBlocking {
        FakeSim().use { sim ->
            sim.suppressLinkInventoryReply = true
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val calls = CopyOnWriteArrayList<RecordedHttpCall>()
            val http = buildTestHttp(includeAis = false, calls = calls)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.udpLinkReplyTimeoutMs = 80L
                session.connect(buildLogin(sim, "http://sim.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                val result = session.saveCurrentOutfitResult("Dropped UDP Look")

                assertTrue("Expected SaveOutfitResult.Failed when UDP reply is dropped and refresh has no link, got $result", result is SaveOutfitResult.Failed)
                val failed = result as SaveOutfitResult.Failed
                assertTrue("Timed-out outfit folder with no verified links must be rolled back", failed.rolledBack)
                sim.awaitCondition(what = "RemoveInventoryFolder on rollback") { Msg.RemoveInventoryFolder in sim.received }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceFailsAndPreservesStaleLinksOnUdpRejection(): Unit = runBlocking {
        FakeSim().use { sim ->
            sim.suppressLinkInventoryReply = true
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val staleLinkId = UUID.fromString("41000000-0000-4000-8000-000000000001")
                val staleTargetId = UUID.fromString("41000000-0000-4000-8000-000000000002")
                val baseHttp = buildTestHttp(includeAis = false, calls = calls)
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == userFolderId) {
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to userFolderId,
                                            "owner_id" to sim.agent,
                                            "version" to 1,
                                            "descendents" to 1,
                                            "categories" to emptyList<Any>(),
                                            "items" to listOf(
                                                mapOf(
                                                    "item_id" to staleLinkId,
                                                    "parent_id" to userFolderId,
                                                    "name" to "Old Pants",
                                                    "type" to 24,
                                                    "inv_type" to 18,
                                                    "flags" to 0,
                                                    "asset_id" to staleTargetId,
                                                ),
                                            ),
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                try {
                    session.udpLinkReplyTimeoutMs = 500L
                    session.connect(buildLogin(sim, "http://sim.test/seed"))
                    val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                    val responder = scope.launch {
                        val body = sim.awaitPacket(Msg.LinkInventoryItem)
                        val r = WireReader(body)
                        r.uuid()
                        r.uuid()
                        val callbackId = r.u32()
                        val folderId = r.uuid()
                        val transactionId = r.uuid()
                        val oldItemId = r.uuid()
                        val assetType = r.u8()
                        val invType = r.u8()
                        val name = r.str1()
                        sim.inject(
                            Outgoing(
                                Msg.UpdateCreateInventoryItem,
                                encodeUpdateCreateInventoryItem(
                                    agentId = sim.agent,
                                    itemId = UUID.randomUUID(),
                                    parentFolderId = folderId,
                                    callbackId = callbackId,
                                    name = name,
                                    assetType = assetType,
                                    invType = invType,
                                    assetId = oldItemId,
                                    transactionId = transactionId,
                                    simApproved = false,
                                ),
                                true,
                            ),
                        )
                    }

                    val result = session.updateCurrentOutfitInPlace(userFolderId)
                    responder.join()

                    assertTrue("Expected OutfitActionResult.Failed on UDP link rejection, got $result", result is OutfitActionResult.Failed)
                    assertTrue(
                        "Stale outfit links must NOT be removed when replacement link was rejected",
                        Msg.RemoveInventoryItem !in sim.received,
                    )
                } finally {
                    session.logout()
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceVerifiesDroppedUdpLinksViaFolderRefresh(): Unit = runBlocking {
        for (includeNewLinkInRefresh in listOf(false, true)) {
            FakeSim().use { sim ->
                sim.suppressLinkInventoryReply = true
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                    val staleLinkId = UUID.fromString("42000000-0000-4000-8000-000000000001")
                    val staleTargetId = UUID.fromString("42000000-0000-4000-8000-000000000002")
                    val newLinkId = UUID.fromString("42000000-0000-4000-8000-000000000003")
                    var userFolderFetchCount = 0
                    val baseHttp = buildTestHttp(includeAis = false, calls = calls)
                    val http = object : Http {
                        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                        override suspend fun request(
                            method: String,
                            url: String,
                            body: ByteArray?,
                            contentType: String?,
                            headers: Map<String, String>,
                            timeoutMs: Int,
                            maxResponseBytes: Int,
                        ): HttpResponse {
                            if (url == "http://sim.test/inv") {
                                val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                                val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                                if (folderId == userFolderId) {
                                    userFolderFetchCount++
                                    val items = buildList {
                                        add(
                                            mapOf(
                                                "item_id" to staleLinkId,
                                                "parent_id" to userFolderId,
                                                "name" to "Old Pants",
                                                "type" to 24,
                                                "inv_type" to 18,
                                                "flags" to 0,
                                                "asset_id" to staleTargetId,
                                            ),
                                        )
                                        if (includeNewLinkInRefresh && userFolderFetchCount >= 2) {
                                            add(
                                                mapOf(
                                                    "item_id" to newLinkId,
                                                    "parent_id" to userFolderId,
                                                    "name" to "Worn Shirt",
                                                    "type" to 24,
                                                    "inv_type" to 18,
                                                    "flags" to 0,
                                                    "asset_id" to wornItemId,
                                                ),
                                            )
                                        }
                                    }
                                    val resp = mapOf(
                                        "folders" to listOf(
                                            mapOf(
                                                "folder_id" to userFolderId,
                                                "owner_id" to sim.agent,
                                                "version" to userFolderFetchCount,
                                                "descendents" to items.size,
                                                "categories" to emptyList<Any>(),
                                                "items" to items,
                                            ),
                                        ),
                                    )
                                    return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                                }
                            }
                            return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                        }
                    }
                    val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                    try {
                        session.udpLinkReplyTimeoutMs = 80L
                        session.connect(buildLogin(sim, "http://sim.test/seed"))
                        val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                        val result = session.updateCurrentOutfitInPlace(userFolderId)

                        if (includeNewLinkInRefresh) {
                            assertTrue(
                                "Expected OutfitActionResult.Success when forced folder refresh confirms dropped UDP link, got $result",
                                result is OutfitActionResult.Success,
                            )
                            sim.awaitCondition(what = "RemoveInventoryItem for stale link") {
                                Msg.RemoveInventoryItem in sim.received
                            }
                        } else {
                            assertTrue(
                                "Expected OutfitActionResult.Failed when dropped UDP link is absent after refresh, got $result",
                                result is OutfitActionResult.Failed,
                            )
                            assertTrue(
                                "Stale outfit link must NOT be removed when replacement link is missing after refresh",
                                Msg.RemoveInventoryItem !in sim.received,
                            )
                        }
                    } finally {
                        session.logout()
                    }
                } finally {
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun createInventoryLinkWithMetadataSucceedsForUnloadedTargetAndRecordsLink(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val unloadedTargetId = UUID.fromString("10000000-0000-4000-8000-000000009901")
                val serverLinkId = UUID.fromString("10000000-0000-4000-8000-000000009902")
                val baseHttp = buildTestHttp(includeAis = true, calls = calls)
                val http = object : Http by baseHttp {
                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (method == "POST" && url.startsWith("http://sim.test/ais/category/$userFolderId?tid=")) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            return HttpResponse(
                                201,
                                """{"_embedded":{"links":[{"item_id":"$serverLinkId","linked_id":"$unloadedTargetId"}]}}"""
                                    .toByteArray(Charsets.UTF_8),
                            )
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                try {
                    session.connect(buildLogin(sim, "http://sim.test/seed"))
                    val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                    assertNull("Target must be unloaded before test", session.inventory.value.findItem(unloadedTargetId))

                    // Existing strict API must still reject unloaded targets.
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking { session.createInventoryLinkAsync(unloadedTargetId, userFolderId) }
                    }

                    val rawLongName = "   " + "A".repeat(75) + "   "
                    val expectedCleanName = "A".repeat(63)
                    val linkId = session.createInventoryLinkWithMetadataAsync(
                        targetId = unloadedTargetId,
                        targetFolderId = userFolderId,
                        invType = 18,
                        name = rawLongName,
                        description = "Unloaded wearable description",
                    )

                    assertEquals(serverLinkId, linkId)
                    val linkPost = calls.single {
                        it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$userFolderId?tid=")
                    }
                    val postedLink = Llsd.parseXml(linkPost.body!!.toByteArray()).asLlsdMap()
                        ?.get("links").asLlsdList()?.single().asLlsdMap()!!
                    assertEquals(unloadedTargetId, postedLink["linked_id"])
                    assertEquals(24, postedLink["type"])
                    assertEquals(18, postedLink["inv_type"])
                    assertEquals(expectedCleanName, postedLink["name"])
                    assertEquals("Unloaded wearable description", postedLink["desc"])

                    val recorded = session.inventory.value.items[userFolderId].orEmpty().single { it.id == serverLinkId }
                    assertEquals(24, recorded.assetType)
                    assertEquals(18, recorded.invType)
                    assertEquals(unloadedTargetId, recorded.assetId)
                    assertEquals(expectedCleanName, recorded.name)
                    assertEquals("Unloaded wearable description", recorded.description)
                } finally {
                    session.logout()
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun createInventoryLinkWithMetadataRefreshesDestinationFolderWhenServerOmitsLinkId(): Unit = runBlocking {
        FakeSim().use { sim ->
            sim.suppressLinkInventoryReply = true
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val unloadedTargetId = UUID.fromString("10000000-0000-4000-8000-000000009911")
                val refreshedLinkId = UUID.fromString("10000000-0000-4000-8000-000000009912")
                val baseHttp = buildTestHttp(includeAis = false, calls = calls)
                val http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (url == "http://sim.test/inv") {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                            val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                            if (folderId == userFolderId) {
                                calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                                val resp = mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to userFolderId,
                                            "owner_id" to sim.agent,
                                            "version" to 2,
                                            "descendents" to 1,
                                            "categories" to emptyList<Any>(),
                                            "items" to listOf(
                                                mapOf(
                                                    "item_id" to refreshedLinkId,
                                                    "parent_id" to userFolderId,
                                                    "name" to "Unloaded Link",
                                                    "type" to 24,
                                                    "inv_type" to 6,
                                                    "desc" to "Attachment link",
                                                    "asset_id" to unloadedTargetId,
                                                ),
                                            ),
                                        ),
                                    ),
                                )
                                return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                            }
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                try {
                    session.udpLinkReplyTimeoutMs = 80L
                    session.connect(buildLogin(sim, "http://sim.test/seed"))
                    val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                    val resolvedId = session.createInventoryLinkWithMetadataAsync(
                        targetId = unloadedTargetId,
                        targetFolderId = userFolderId,
                        invType = 6,
                        name = "Unloaded Link",
                        description = "Attachment link",
                    )

                    assertEquals(refreshedLinkId, resolvedId)
                    assertTrue(
                        "Missing link ID must trigger forced folder refresh",
                        calls.any { it.url == "http://sim.test/inv" && it.body.orEmpty().contains(userFolderId.toString()) },
                    )
                } finally {
                    session.logout()
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun createInventoryLinkWithMetadataEnforcesLoadedGuardrailsAndRejectsInvalidInputs(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val unloadedTargetId = UUID.fromString("10000000-0000-4000-8000-000000009921")
                val serverLinkId = UUID.fromString("10000000-0000-4000-8000-000000009922")
                val baseHttp = buildTestHttp(includeAis = true, calls = calls)
                val http = object : Http by baseHttp {
                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        if (method == "POST" && url.startsWith("http://sim.test/ais/category/$userFolderId?tid=")) {
                            calls += RecordedHttpCall(method, url, body?.toString(Charsets.UTF_8), contentType, headers)
                            return HttpResponse(
                                201,
                                """{"_embedded":{"links":[{"item_id":"$serverLinkId","linked_id":"$notecardItemId"}]}}"""
                                    .toByteArray(Charsets.UTF_8),
                            )
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                try {
                    session.connect(buildLogin(sim, "http://sim.test/seed"))
                    val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                    session.fetchInventoryFolder(notecardsId)
                    session.fetchInventoryFolder(landmarksId)
                    session.fetchInventoryFolder(currentOutfitId)
                    session.trashInventoryItemAsync(landmarkItemId)
                    val baselinePostCount = calls.count { it.method == "POST" && it.url.startsWith("http://sim.test/ais/") }

                    // 1. Pre-network rejections for unloaded targets.
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking {
                            session.createInventoryLinkWithMetadataAsync(
                                targetId = Messages.NULL_UUID,
                                targetFolderId = userFolderId,
                                invType = 7,
                                name = "Zero UUID",
                            )
                        }
                    }
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking {
                            session.createInventoryLinkWithMetadataAsync(
                                targetId = unloadedTargetId,
                                targetFolderId = userFolderId,
                                invType = 8,
                                name = "Folder link",
                                assetType = InventoryLinkScanner.ASSET_LINK_FOLDER,
                            )
                        }
                    }
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking {
                            session.createInventoryLinkWithMetadataAsync(
                                targetId = childFolderId,
                                targetFolderId = userFolderId,
                                invType = 8,
                                name = "Known folder target",
                            )
                        }
                    }
                    for (badDest in listOf(trashId, currentOutfitId, UUID.randomUUID())) {
                        assertThrows("Must reject destination $badDest", IllegalArgumentException::class.java) {
                            runBlocking {
                                session.createInventoryLinkWithMetadataAsync(
                                    targetId = unloadedTargetId,
                                    targetFolderId = badDest,
                                    invType = 7,
                                    name = "Bad dest",
                                )
                            }
                        }
                    }

                    // 2. Loaded item guardrails: Trash and Current Outfit must still be rejected.
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking {
                            session.createInventoryLinkWithMetadataAsync(
                                targetId = landmarkItemId,
                                targetFolderId = userFolderId,
                                invType = 3,
                                name = "Trashed landmark",
                            )
                        }
                    }
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking {
                            session.createInventoryLinkWithMetadataAsync(
                                targetId = wornItemId,
                                targetFolderId = userFolderId,
                                invType = 18,
                                name = "Worn shirt",
                            )
                        }
                    }
                    assertEquals(
                        "Rejected link requests must not issue AISv3 POSTs",
                        baselinePostCount,
                        calls.count { it.method == "POST" && it.url.startsWith("http://sim.test/ais/") },
                    )

                    // 3. Loaded valid target succeeds and prefers loaded invType & description.
                    val createdId = session.createInventoryLinkWithMetadataAsync(
                        targetId = notecardItemId,
                        targetFolderId = userFolderId,
                        invType = 99,
                        name = "",
                        description = "stale fallback desc",
                    )
                    assertEquals(serverLinkId, createdId)
                    val linkPost = calls.last { it.method == "POST" && it.url.startsWith("http://sim.test/ais/category/$userFolderId?tid=") }
                    val postedLink = Llsd.parseXml(linkPost.body!!.toByteArray()).asLlsdMap()
                        ?.get("links").asLlsdList()?.single().asLlsdMap()!!
                    assertEquals(7, postedLink["inv_type"])
                    assertEquals("Welcome Guide", postedLink["name"])
                    assertEquals("UTF-8 guide", postedLink["desc"])

                    // 4. Linking to an existing loaded link must still be rejected.
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking {
                            session.createInventoryLinkWithMetadataAsync(
                                targetId = serverLinkId,
                                targetFolderId = rootId,
                                invType = 7,
                                name = "Link to link",
                            )
                        }
                    }
                } finally {
                    session.logout()
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateInventoryItemThumbnailAsyncDelegatesToUpdateItemThumbnailAndPreservesStateWhenAisUnavailable(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedHttpCall>()
                val http = buildTestHttp(includeAis = true, calls = calls)
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                try {
                    session.connect(buildLogin(sim, "http://sim.test/seed"))
                    val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                    val folderId = UUID.fromString("00000000-0000-4000-8000-000000000201")
                    val itemId = UUID.fromString("00000000-0000-4000-8000-000000000202")
                    val initialThumbId = UUID.fromString("00000000-0000-4000-8000-000000000203")
                    val newThumbId = UUID.fromString("00000000-0000-4000-8000-000000000204")

                    session.applyFetchedInventoryBatchForTest(
                        folderUpdates = listOf(
                            InventoryFolder(
                                id = folderId,
                                parentId = rootId,
                                name = "Objects",
                                typeDefault = 6,
                                version = 3,
                            ),
                        ),
                        newItems = mapOf(
                            folderId to listOf(
                                InventoryItem(
                                    id = itemId,
                                    parentId = folderId,
                                    name = "Test Jacket",
                                    assetType = 5,
                                    invType = 18,
                                    description = "Jacket",
                                    assetId = UUID.fromString("00000000-0000-4000-8000-000000000205"),
                                    thumbnailId = initialThumbId,
                                ),
                            ),
                        ),
                    )

                    var itemThumbCalls = 0
                    var itemPropsCalls = 0
                    val mutatedFolders = CopyOnWriteArrayList<String>()
                    val udp = UdpInventoryDataSource()
                    val unsupportedThumbAis = object : AisOperations {
                        override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
                        override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
                        override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
                        override suspend fun deleteFolder(folderId: String): Boolean = error("unused")
                        override suspend fun deleteItem(itemId: String): Boolean = error("unused")
                        override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
                        override suspend fun updateItemThumbnailWithVersions(
                            itemId: String,
                            thumbnailId: UUID?,
                        ): AisMutationResult<String> {
                            itemThumbCalls++
                            throw AisHttpException(501, "Not Implemented")
                        }
                        override suspend fun updateItemPropertiesWithVersions(
                            itemId: String,
                            update: app.linkpoint.core.model.InventoryItemPropertiesUpdate,
                        ): AisMutationResult<String> {
                            itemPropsCalls++
                            return AisMutationResult(value = itemId, categoryVersions = emptyMap(), usedAis = true)
                        }
                    }
                    session.setInventoryRepositoryForTest(
                        InventoryRepository(
                            aisClient = unsupportedThumbAis,
                            udpDataSource = udp,
                            onUdpFolderMutated = { mutatedFolders += it },
                        ),
                    )

                    val failed = session.updateInventoryItemThumbnailAsync(itemId, newThumbId)
                    assertFalse("Expected false when AISv3 item thumbnail returns 501", failed)
                    assertEquals("Expected delegation to updateItemThumbnailWithVersions", 1, itemThumbCalls)
                    assertEquals("Must not call updateItemPropertiesWithVersions for item thumbnails", 0, itemPropsCalls)
                    assertTrue("Must not invoke UDP fallback", udp.operationLog.isEmpty())
                    assertTrue("Must not invoke onUdpFolderMutated", mutatedFolders.isEmpty())
                    assertTrue("Must not send UDP UpdateInventoryItem", Msg.UpdateInventoryItem !in sim.received)
                    assertEquals(
                        "Local item thumbnailId must remain unchanged when usedAis is false",
                        initialThumbId,
                        session.inventory.value.findItem(itemId)?.thumbnailId,
                    )
                    assertEquals(
                        "Parent folder version must remain unchanged when usedAis is false",
                        3,
                        session.inventory.value.folders[folderId]?.version,
                    )

                    // Working AISv3 updates local item thumbnailId and returns true.
                    var capturedThumb: UUID? = null
                    val workingThumbAis = object : AisOperations {
                        override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
                        override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
                        override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
                        override suspend fun deleteFolder(folderId: String): Boolean = error("unused")
                        override suspend fun deleteItem(itemId: String): Boolean = error("unused")
                        override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
                        override suspend fun updateItemThumbnailWithVersions(
                            itemId: String,
                            thumbnailId: UUID?,
                        ): AisMutationResult<String> {
                            capturedThumb = thumbnailId
                            return AisMutationResult(value = itemId, categoryVersions = emptyMap(), usedAis = true)
                        }
                    }
                    session.setInventoryRepositoryForTest(
                        InventoryRepository(
                            aisClient = workingThumbAis,
                            udpDataSource = udp,
                        ),
                    )

                    val succeeded = session.updateInventoryItemThumbnailAsync(itemId, newThumbId)
                    assertTrue("Expected true when AISv3 item thumbnail succeeds", succeeded)
                    assertEquals(newThumbId, capturedThumb)
                    assertEquals(newThumbId, session.inventory.value.findItem(itemId)?.thumbnailId)
                } finally {
                    session.logout()
                }
            } finally {
                scope.cancel()
            }
        }
    }
}
