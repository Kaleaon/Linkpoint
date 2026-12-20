package app.linkpoint.core

import app.linkpoint.core.inventory.AisClient
import app.linkpoint.core.inventory.HttpAisTransport
import app.linkpoint.core.inventory.InventoryRepository
import app.linkpoint.core.inventory.UdpInventoryDataSource
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.computeOutfitLinkDiff
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class OutfitsSearchSaveAndQuickStripTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val activeOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000004")

    private data class RecordedCall(
        val method: String,
        val url: String,
        val body: String?,
    )

    private fun testItem(
        id: UUID = UUID.randomUUID(),
        parentId: UUID = cofId,
        name: String = "Item",
        assetType: Int = 5,
        invType: Int = 18,
        description: String = "",
        assetId: UUID? = null,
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

    private fun testLogin(sim: FakeSim, sessionId: UUID = UUID.randomUUID()) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = sessionId.toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256000,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
            InventoryFolder(activeOutfitId, myOutfitsId, "Formal Evening", 47, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun testHttp(
        calls: CopyOnWriteArrayList<RecordedCall>,
        folderItems: Map<UUID, List<InventoryItem>> = emptyMap(),
        folderItemsProvider: ((UUID) -> List<InventoryItem>)? = null,
        failFetchFolder: ((UUID, Int) -> Boolean)? = null,
        failCreateLink: Boolean = false,
        createLinkStatus: Int? = null,
        idLessCreateLinkResponse: Boolean = false,
        invalidSecondLinkUuid: Boolean = false,
        createdFolderId: UUID = UUID.fromString("00000000-0000-4000-8000-0000000000f0"),
        preserveNullAssetId: Boolean = false,
    ): Http = object : Http {
        private val fetchCountByFolder = java.util.concurrent.ConcurrentHashMap<UUID, Int>()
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
                        ),
                    ).toByteArray(),
                )

                method == "POST" && url == "http://sim.test/fetch" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                    val requested = (req?.get("folders") as? List<*>).orEmpty().mapNotNull { entry ->
                        (entry as? Map<*, *>)?.get("folder_id") as? UUID
                    }
                    val shouldFail = requested.any { fid ->
                        val count = fetchCountByFolder.merge(fid, 1, Int::plus) ?: 1
                        failFetchFolder?.invoke(fid, count) == true
                    }
                    if (shouldFail) {
                        HttpResponse(503, "Service Unavailable".toByteArray())
                    } else {
                        val respFolders = requested.map { fid ->
                            val resolvedItems = folderItemsProvider?.invoke(fid) ?: folderItems[fid].orEmpty()
                            val items = resolvedItems.map { item ->
                                buildMap<String, Any> {
                                    put("item_id", item.id)
                                    put("parent_id", fid)
                                    put("name", item.name)
                                    put("type", item.assetType)
                                    put("inv_type", item.invType)
                                    if (!preserveNullAssetId || item.assetId != null) {
                                        put("asset_id", item.assetId ?: Messages.NULL_UUID)
                                    }
                                    put("flags", item.flags)
                                    put("desc", item.description)
                                }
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
                }

                method == "POST" && url.startsWith("http://sim.test/ais/category/") -> {
                    when {
                        createLinkStatus != null -> HttpResponse(createLinkStatus, "Error $createLinkStatus".toByteArray())

                        failCreateLink -> HttpResponse(403, "Forbidden".toByteArray())

                        idLessCreateLinkResponse -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("_categories_state" to mapOf(activeOutfitId.toString() to 3))).toByteArray(),
                        )

                        else -> {
                            val req = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                            if (req?.containsKey("categories") == true) {
                                val categories = (req["categories"] as? List<*>).orEmpty()
                                val firstName = (categories.firstOrNull() as? Map<*, *>)?.get("name")?.toString() ?: "New Outfit"
                                HttpResponse(
                                    201,
                                    Llsd.toXml(
                                        mapOf(
                                            "_embedded" to mapOf(
                                                "categories" to mapOf(
                                                    createdFolderId.toString() to mapOf(
                                                        "category_id" to createdFolderId,
                                                        "name" to firstName,
                                                    ),
                                                ),
                                            ),
                                        ),
                                    ).toByteArray(),
                                )
                            } else {
                                val links = (req?.get("links") as? List<*>).orEmpty()
                                val createdLinks = links.mapIndexed { index, entry ->
                                    val m = entry as? Map<*, *>
                                    val itemId: Any = if (invalidSecondLinkUuid && index == 1) {
                                        "not-a-valid-uuid"
                                    } else {
                                        UUID.randomUUID()
                                    }
                                    mapOf(
                                        "item_id" to itemId,
                                        "linked_id" to (m?.get("linked_id") ?: UUID.randomUUID()),
                                        "name" to (m?.get("name") ?: ""),
                                    )
                                }
                                HttpResponse(
                                    200,
                                    Llsd.toXml(
                                        mapOf(
                                            "_embedded" to mapOf("links" to createdLinks),
                                            "_categories_state" to mapOf(activeOutfitId.toString() to 3),
                                        ),
                                    ).toByteArray(),
                                )
                            }
                        }
                    }
                }

                method == "PATCH" && url.startsWith("http://sim.test/ais/item/") -> {
                    val itemId = url.substringAfterLast('/')
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "item_id" to itemId,
                                "_categories_state" to mapOf(activeOutfitId.toString() to 5),
                            ),
                        ).toByteArray(),
                    )
                }

                method == "DELETE" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("_categories_state" to mapOf(activeOutfitId.toString() to 4))).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }
    }

    @Test
    fun computeOutfitLinkDiffComputesStaleMissingAndDeduplicates() {
        val keepTarget = UUID.randomUUID()
        val staleTarget = UUID.randomUUID()
        val newTarget = UUID.randomUUID()
        val keepLink1 = testItem(parentId = activeOutfitId, name = "Shape", assetType = 24, assetId = keepTarget)
        val keepLinkDup = testItem(parentId = activeOutfitId, name = "Shape dup", assetType = 24, assetId = keepTarget)
        val staleLink = testItem(parentId = activeOutfitId, name = "Old Hat", assetType = 24, assetId = staleTarget)
        val folderMarker = testItem(parentId = activeOutfitId, name = "Nested", assetType = 25, assetId = UUID.randomUUID())

        val diff = computeOutfitLinkDiff(
            existingItems = listOf(keepLink1, keepLinkDup, staleLink, folderMarker),
            desiredTargetIds = listOf(keepTarget, newTarget, keepTarget),
        )

        assertEquals(listOf(keepLinkDup.id, staleLink.id), diff.staleLinkIds)
        assertEquals(listOf(newTarget), diff.missingTargetIds)
        assertFalse(diff.isEmpty)

        val identical = computeOutfitLinkDiff(
            existingItems = listOf(keepLink1),
            desiredTargetIds = listOf(keepTarget),
        )
        assertTrue(identical.isEmpty)

        val tat1Target = UUID.randomUUID()
        val tat2Target = UUID.randomUUID()
        val tat1Link = testItem(parentId = activeOutfitId, name = "Tat 1", assetType = 24, description = "@1400", assetId = tat1Target)
        val tat2Link = testItem(parentId = activeOutfitId, name = "Tat 2", assetType = 24, description = "@1401", assetId = tat2Target)
        val reorderedDiff = computeOutfitLinkDiff(
            existingItems = listOf(keepLink1, tat1Link, tat2Link),
            desiredTargetIds = listOf(keepTarget, tat2Target, tat1Target),
            desiredDescriptions = mapOf(
                tat2Target to "@1400",
                tat1Target to "@1401",
            ),
        )
        assertTrue(reorderedDiff.staleLinkIds.isEmpty())
        assertTrue(reorderedDiff.missingTargetIds.isEmpty())
        assertFalse(reorderedDiff.isEmpty)
        assertEquals(
            mapOf(tat1Link.id to "@1401", tat2Link.id to "@1400"),
            reorderedDiff.descriptionUpdates.associate { it.existingItem.id to it.newDescription },
        )
    }

    @Test
    fun computeOutfitLinkDiffNeverEmitsDescriptionUpdatesForNonLinkItems() {
        val realWearable = testItem(
            parentId = activeOutfitId,
            name = "No-Mod Tattoo",
            assetType = 5,
            description = "Creator metadata",
            assetId = UUID.randomUUID(),
        )
        val selfLinkId = UUID.randomUUID()
        val selfLink = InventoryItem(
            id = selfLinkId,
            parentId = activeOutfitId,
            name = "Self Link",
            assetType = 24,
            invType = 18,
            description = "Keep me",
            assetId = selfLinkId,
        )
        val nullTargetLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = activeOutfitId,
            name = "Null Target Link",
            assetType = 24,
            invType = 18,
            description = "Keep me too",
            assetId = null,
        )
        val realLinkTarget = UUID.randomUUID()
        val realLink = testItem(
            parentId = activeOutfitId,
            name = "Linked Tattoo",
            assetType = 24,
            description = "@1400",
            assetId = realLinkTarget,
        )

        val diff = computeOutfitLinkDiff(
            existingItems = listOf(realWearable, selfLink, nullTargetLink, realLink),
            desiredTargetIds = listOf(realWearable.id, selfLink.id, nullTargetLink.id, realLinkTarget),
            desiredDescriptions = mapOf(
                realWearable.id to "@1400",
                selfLink.id to "@1401",
                nullTargetLink.id to "@1402",
                realLinkTarget to "@1403",
            ),
        )

        assertTrue(diff.staleLinkIds.isEmpty())
        assertTrue(diff.missingTargetIds.isEmpty())
        assertEquals(1, diff.descriptionUpdates.size)
        assertEquals(realLink.id, diff.descriptionUpdates.single().existingItem.id)
        assertEquals("@1403", diff.descriptionUpdates.single().newDescription)
    }

    @Test
    fun computeOutfitLinkDiffNeverMarksNonLinkItemsStale() {
        val previewTexture = testItem(parentId = activeOutfitId, name = "Vendor Preview", assetType = 0, invType = 0, assetId = UUID.randomUUID())
        val notecard = testItem(parentId = activeOutfitId, name = "Styling Notes", assetType = 7, invType = 7, assetId = UUID.randomUUID())
        val landmark = testItem(parentId = activeOutfitId, name = "Mainstore LM", assetType = 3, invType = 3, assetId = UUID.randomUUID())
        val unwornWearable = testItem(parentId = activeOutfitId, name = "Spare Skirt", assetType = 5, invType = 18, assetId = UUID.randomUUID())
        val unwornAttachment = testItem(parentId = activeOutfitId, name = "Unworn Ring", assetType = 6, invType = 6, assetId = UUID.randomUUID())
        val wornRealWearable = testItem(parentId = activeOutfitId, name = "Worn Dress", assetType = 5, invType = 18, assetId = UUID.randomUUID())
        val wornRealAttachment = testItem(parentId = activeOutfitId, name = "Worn Hair", assetType = 6, invType = 6, assetId = UUID.randomUUID())

        val keptTarget = UUID.randomUUID()
        val staleTarget = UUID.randomUUID()
        val missingTarget = UUID.randomUUID()
        val keptLink = testItem(parentId = activeOutfitId, name = "Shape", assetType = 24, assetId = keptTarget)
        val duplicateKeptLink = testItem(parentId = activeOutfitId, name = "Shape dup", assetType = 24, assetId = keptTarget)
        val staleLink = testItem(parentId = activeOutfitId, name = "Old Boots", assetType = 24, assetId = staleTarget)

        val diff = computeOutfitLinkDiff(
            existingItems = listOf(
                previewTexture,
                notecard,
                landmark,
                unwornWearable,
                unwornAttachment,
                wornRealWearable,
                wornRealAttachment,
                keptLink,
                duplicateKeptLink,
                staleLink,
            ),
            desiredTargetIds = listOf(wornRealWearable.id, wornRealAttachment.id, keptTarget, missingTarget),
        )

        assertEquals(listOf(duplicateKeptLink.id, staleLink.id), diff.staleLinkIds)
        assertEquals(listOf(missingTarget), diff.missingTargetIds)
        assertFalse(diff.isEmpty)

        // Redundant AT_LINK alongside a worn real item: real item is protected regardless of order.
        val redundantLinkToReal = testItem(
            parentId = activeOutfitId,
            name = "Worn Dress link",
            assetType = 24,
            assetId = wornRealWearable.id,
        )
        val realFirstDiff = computeOutfitLinkDiff(
            existingItems = listOf(wornRealWearable, redundantLinkToReal),
            desiredTargetIds = listOf(wornRealWearable.id),
        )
        assertEquals(listOf(redundantLinkToReal.id), realFirstDiff.staleLinkIds)
        assertTrue(realFirstDiff.missingTargetIds.isEmpty())

        val linkFirstDiff = computeOutfitLinkDiff(
            existingItems = listOf(redundantLinkToReal, wornRealWearable),
            desiredTargetIds = listOf(wornRealWearable.id),
        )
        assertTrue(linkFirstDiff.staleLinkIds.isEmpty())
        assertTrue(linkFirstDiff.missingTargetIds.isEmpty())

        // Folder with only worn items and unworn non-link items produces an empty diff.
        val onlyNonLinksDiff = computeOutfitLinkDiff(
            existingItems = listOf(previewTexture, notecard, landmark, unwornWearable, unwornAttachment, wornRealWearable),
            desiredTargetIds = listOf(wornRealWearable.id),
        )
        assertTrue(onlyNonLinksDiff.isEmpty)
    }

    @Test
    fun updateCurrentOutfitInPlacePreservesNonLinkItemsAndDeletesOnlyStaleLinks(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val wornRealDress = testItem(
                    parentId = activeOutfitId,
                    name = "No-Copy Dress",
                    assetType = 5,
                    invType = 18,
                    assetId = UUID.randomUUID(),
                )
                val previewTexture = testItem(
                    parentId = activeOutfitId,
                    name = "Preview Photo",
                    assetType = 0,
                    invType = 0,
                    assetId = UUID.randomUUID(),
                )
                val notecard = testItem(
                    parentId = activeOutfitId,
                    name = "Readme",
                    assetType = 7,
                    invType = 7,
                    assetId = UUID.randomUUID(),
                )
                val unwornAttachment = testItem(
                    parentId = activeOutfitId,
                    name = "No-Copy Bracelet",
                    assetType = 6,
                    invType = 6,
                    assetId = UUID.randomUUID(),
                )
                val staleTarget = UUID.randomUUID()
                val newTarget = UUID.randomUUID()
                val staleLink = testItem(
                    parentId = activeOutfitId,
                    name = "Old Shoes",
                    assetType = 24,
                    invType = 18,
                    assetId = staleTarget,
                )

                val cofDressLink = testItem(parentId = cofId, name = "No-Copy Dress", assetType = 24, assetId = wornRealDress.id)
                val cofNewHatLink = testItem(parentId = cofId, name = "New Hat", assetType = 24, assetId = newTarget)
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to listOf(cofDressLink, cofNewHatLink, cofFolderLink),
                        activeOutfitId to listOf(wornRealDress, previewTexture, notecard, unwornAttachment, staleLink),
                    ),
                )
                val session = createTestViewerSession(http, scope)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                assertEquals(2, (res as OutfitActionResult.Success).itemCount)

                // Must create only the missing New Hat link and NOT duplicate the worn real dress.
                val createPosts = calls.filter { it.method == "POST" && it.url.contains("/category/$activeOutfitId") }
                assertEquals(1, createPosts.size)
                val createdBody = createPosts.single().body.orEmpty()
                assertTrue(createdBody.contains(newTarget.toString()))
                assertFalse("Must not create duplicate link for worn real item", createdBody.contains(wornRealDress.id.toString()))

                // Must delete ONLY the stale AT_LINK entry and NEVER any non-link item.
                val deletes = calls.filter { it.method == "DELETE" }
                assertEquals(1, deletes.size)
                assertTrue(deletes.single().url.contains(staleLink.id.toString()))
                for (protectedItem in listOf(wornRealDress, previewTexture, notecard, unwornAttachment)) {
                    assertTrue(
                        "Non-link item ${protectedItem.name} must never be deleted",
                        deletes.none { it.url.contains(protectedItem.id.toString()) },
                    )
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun chunkObjectDetachIdsSplitsIntoMax255Chunks() {
        assertEquals(emptyList<List<Long>>(), ViewerSession.chunkObjectDetachIds(emptyList()))
        assertEquals(listOf(listOf(1L)), ViewerSession.chunkObjectDetachIds(listOf(1L)))
        val exact255 = (1L..255L).toList()
        val exactChunks = ViewerSession.chunkObjectDetachIds(exact255)
        assertEquals(1, exactChunks.size)
        assertEquals(255, exactChunks[0].size)

        val ids260 = (1L..260L).toList()
        val chunks260 = ViewerSession.chunkObjectDetachIds(ids260)
        assertEquals(2, chunks260.size)
        assertEquals(255, chunks260[0].size)
        assertEquals(5, chunks260[1].size)
        assertEquals(ids260, chunks260.flatten())
    }

    @Test
    fun activeBaseOutfitFolderIdResolvesCofFolderLink(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val folderLink = testItem(
                    parentId = cofId,
                    name = "Formal Evening",
                    assetType = ViewerSession.AT_LINK_FOLDER,
                    invType = 8,
                    assetId = activeOutfitId,
                )
                val session = ViewerSession(
                    testHttp(calls, folderItems = mapOf(cofId to listOf(folderLink))),
                    scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                assertNull(session.activeBaseOutfitFolderId())
                session.fetchInventoryFolders(listOf(cofId))
                assertEquals(activeOutfitId, session.activeBaseOutfitFolderId())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceUpdatesDiffWithoutCreatingNewFolder(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val shapeTarget = UUID.randomUUID()
                val oldShirtTarget = UUID.randomUUID()
                val newJacketTarget = UUID.randomUUID()

                val existingShapeLink = testItem(parentId = activeOutfitId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val existingOldShirtLink = testItem(parentId = activeOutfitId, name = "Old Shirt", assetType = 24, assetId = oldShirtTarget)
                val cofShapeLink = testItem(parentId = cofId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val cofNewJacketLink = testItem(parentId = cofId, name = "New Jacket", assetType = 24, assetId = newJacketTarget)
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to listOf(cofShapeLink, cofNewJacketLink, cofFolderLink),
                        activeOutfitId to listOf(existingShapeLink, existingOldShirtLink),
                    ),
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val folderCountBefore = session.inventory.value.folders.size
                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                assertEquals(2, (res as OutfitActionResult.Success).itemCount)
                assertEquals(folderCountBefore, session.inventory.value.folders.size)

                // Must NOT create any new folder under My Outfits.
                assertTrue(
                    "Must not POST new category under My Outfits",
                    calls.none { it.method == "POST" && it.url.contains("/category/$myOutfitsId") },
                )
                // Must create only the missing New Jacket link in activeOutfitId.
                val createPosts = calls.filter { it.method == "POST" && it.url.contains("/category/$activeOutfitId") }
                assertEquals(1, createPosts.size)
                val createdBody = createPosts.single().body.orEmpty()
                assertTrue(createdBody.contains(newJacketTarget.toString()))
                assertFalse(createdBody.contains(shapeTarget.toString()))

                // Must delete only the stale Old Shirt link.
                val deletes = calls.filter { it.method == "DELETE" }
                assertEquals(1, deletes.size)
                assertTrue(deletes.single().url.contains(existingOldShirtLink.id.toString()))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlacePatchesReorderedLayerDescriptionsWithoutPostOrDelete(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val shapeTarget = UUID.randomUUID()
                val tat1Target = UUID.randomUUID()
                val tat2Target = UUID.randomUUID()
                val tat3Target = UUID.randomUUID()

                val shapeAsset = UUID.randomUUID()
                val tat1Asset = UUID.randomUUID()
                val tat2Asset = UUID.randomUUID()
                val tat3Asset = UUID.randomUUID()

                val existingShapeLink = testItem(
                    parentId = activeOutfitId,
                    name = "Shape",
                    assetType = 24,
                    invType = 18,
                    description = "Original shape",
                    assetId = shapeTarget,
                    flags = WearableType.SHAPE.code,
                )
                val existingTat1Link = testItem(
                    parentId = activeOutfitId,
                    name = "Tattoo 1",
                    assetType = 24,
                    invType = 18,
                    description = "@1400",
                    assetId = tat1Target,
                    flags = WearableType.TATTOO.code,
                )
                val existingTat2Link = testItem(
                    parentId = activeOutfitId,
                    name = "Tattoo 2",
                    assetType = 24,
                    invType = 18,
                    description = "@1401",
                    assetId = tat2Target,
                    flags = WearableType.TATTOO.code,
                )
                val existingTat3Link = testItem(
                    parentId = activeOutfitId,
                    name = "Tattoo 3",
                    assetType = 24,
                    invType = 18,
                    description = "@1402",
                    assetId = tat3Target,
                    flags = WearableType.TATTOO.code,
                )

                val cofShapeLink = testItem(
                    parentId = cofId,
                    name = "Shape",
                    assetType = 24,
                    invType = 18,
                    description = "Original shape",
                    assetId = shapeTarget,
                    flags = WearableType.SHAPE.code,
                )
                val cofTat1Link = testItem(
                    parentId = cofId,
                    name = "Tattoo 1",
                    assetType = 24,
                    invType = 18,
                    description = "@1401",
                    assetId = tat1Target,
                    flags = WearableType.TATTOO.code,
                )
                val cofTat2Link = testItem(
                    parentId = cofId,
                    name = "Tattoo 2",
                    assetType = 24,
                    invType = 18,
                    description = "@1400",
                    assetId = tat2Target,
                    flags = WearableType.TATTOO.code,
                )
                val cofTat3Link = testItem(
                    parentId = cofId,
                    name = "Tattoo 3",
                    assetType = 24,
                    invType = 18,
                    description = "@1402",
                    assetId = tat3Target,
                    flags = WearableType.TATTOO.code,
                )
                val cofFolderLink = testItem(
                    parentId = cofId,
                    name = "Formal Evening",
                    assetType = 25,
                    invType = 8,
                    assetId = activeOutfitId,
                )

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to listOf(cofShapeLink, cofTat1Link, cofTat2Link, cofTat3Link, cofFolderLink),
                        activeOutfitId to listOf(existingShapeLink, existingTat1Link, existingTat2Link, existingTat3Link),
                    ),
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                val sessionId = UUID.randomUUID()
                session.connect(testLogin(sim, sessionId = sessionId))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                // Server reports reordered tattoos: tat2 (0), tat1 (1), tat3 (2).
                sim.inject(
                    Outgoing(
                        Msg.AgentWearablesUpdate,
                        buildAgentWearablesUpdate(
                            agentId = sim.agent,
                            sessionId = sessionId,
                            wearables = listOf(
                                Triple(shapeTarget, shapeAsset, WearableType.SHAPE.code),
                                Triple(tat2Target, tat2Asset, WearableType.TATTOO.code),
                                Triple(tat1Target, tat1Asset, WearableType.TATTOO.code),
                                Triple(tat3Target, tat3Asset, WearableType.TATTOO.code),
                            ),
                        ),
                        true,
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "3 tattoos worn") { it[WearableType.TATTOO]?.size == 3 }
                calls.clear()

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)
                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                assertEquals(4, (res as OutfitActionResult.Success).itemCount)

                // Zero POST link creations and zero DELETE link removals.
                assertTrue(
                    "Must not POST any link creation calls, saw: ${calls.filter { it.method == "POST" && it.url.contains("/ais/") }}",
                    calls.none { it.method == "POST" && it.url.contains("/ais/") },
                )
                assertTrue(
                    "Must not DELETE any links, saw: ${calls.filter { it.method == "DELETE" }}",
                    calls.none { it.method == "DELETE" },
                )

                // Exactly 2 PATCH property updates for the two swapped tattoo links; tat3 and shape untouched.
                val patches = calls.filter { it.method == "PATCH" && it.url.contains("/ais/item/") }
                assertEquals(2, patches.size)
                val patchedByItemId = patches.associate { call ->
                    val itemId = call.url.substringAfterLast('/')
                    val parsed = Llsd.parseXml(call.body.orEmpty().toByteArray()) as? Map<*, *>
                    itemId to parsed?.get("desc")?.toString().orEmpty()
                }
                assertEquals("@1401", patchedByItemId[existingTat1Link.id.toString()])
                assertEquals("@1400", patchedByItemId[existingTat2Link.id.toString()])
                assertFalse("Unchanged tat3 link must not be patched", existingTat3Link.id.toString() in patchedByItemId)
                assertFalse("Non-stackable shape link must not be patched", existingShapeLink.id.toString() in patchedByItemId)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceRejectsCofTrashAndLibraryFolders(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val trashId = UUID.fromString("00000000-0000-4000-8000-000000000010")
                val trashedOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000011")
                val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000000020")
                val libraryOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000021")

                val login = testLogin(sim).copy(
                    inventorySkeleton = listOf(
                        InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                        InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                        InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
                        InventoryFolder(activeOutfitId, myOutfitsId, "Formal Evening", 47, 1),
                        InventoryFolder(trashId, rootId, "Trash", 14, 1),
                        InventoryFolder(trashedOutfitId, trashId, "Old Outfit", 47, 1),
                    ),
                    libraryRootId = libraryRootId.toString(),
                    librarySkeleton = listOf(
                        InventoryFolder(libraryRootId, UUID(0, 0), "Library", 8, 1),
                        InventoryFolder(libraryOutfitId, libraryRootId, "Starter Outfit", 47, 1),
                    ),
                )
                val session = ViewerSession(testHttp(calls), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                calls.clear()

                assertTrue(session.updateCurrentOutfitInPlace(cofId) is OutfitActionResult.Failed)
                assertTrue(session.updateCurrentOutfitInPlace(trashId) is OutfitActionResult.Failed)
                assertTrue(session.updateCurrentOutfitInPlace(trashedOutfitId) is OutfitActionResult.Failed)
                assertTrue(session.updateCurrentOutfitInPlace(libraryRootId) is OutfitActionResult.Failed)
                assertTrue(session.updateCurrentOutfitInPlace(libraryOutfitId) is OutfitActionResult.Failed)
                assertTrue("Protected folder rejections must not invoke AIS", calls.none { it.url.contains("/ais/") })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlacePreservesExistingLinksOnNetworkError(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val oldShirtTarget = UUID.randomUUID()
                val newJacketTarget = UUID.randomUUID()

                val existingOldShirtLink = testItem(parentId = activeOutfitId, name = "Old Shirt", assetType = 24, assetId = oldShirtTarget)
                val cofNewJacketLink = testItem(parentId = cofId, name = "New Jacket", assetType = 24, assetId = newJacketTarget)
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to listOf(cofNewJacketLink, cofFolderLink),
                        activeOutfitId to listOf(existingOldShirtLink),
                    ),
                    failCreateLink = true,
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected Failed on AIS 403, got $res", res is OutfitActionResult.Failed)
                assertTrue(
                    "Must NOT delete existing links via AIS when creating missing links fails",
                    calls.none { it.method == "DELETE" },
                )
                assertTrue(
                    "Must NOT delete existing links via UDP when creating missing links fails",
                    sim.packets.none { it.first == Msg.RemoveInventoryItem },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceAbortsWithoutDeletingLinksWhenCofFetchFails(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val calls = CopyOnWriteArrayList<RecordedCall>()
            val shapeTarget = UUID.randomUUID()
            val attachmentTarget = UUID.randomUUID()
            val hudTarget = UUID.randomUUID()
            val gestureTarget = UUID.randomUUID()

            val existingShapeLink = testItem(
                parentId = activeOutfitId,
                name = "Shape",
                assetType = 24,
                invType = 18,
                assetId = shapeTarget,
            )
            val existingAttachmentLink = testItem(
                parentId = activeOutfitId,
                name = "Mesh Hair",
                assetType = 24,
                invType = 6,
                assetId = attachmentTarget,
            )
            val existingHudLink = testItem(
                parentId = activeOutfitId,
                name = "AO HUD",
                assetType = 24,
                invType = 6,
                assetId = hudTarget,
            )
            val existingGestureLink = testItem(
                parentId = activeOutfitId,
                name = "Wave Gesture",
                assetType = 24,
                invType = 21,
                assetId = gestureTarget,
            )

            val http = testHttp(
                calls = calls,
                folderItems = mapOf(
                    activeOutfitId to listOf(
                        existingShapeLink,
                        existingAttachmentLink,
                        existingHudLink,
                        existingGestureLink,
                    ),
                ),
                failFetchFolder = { fid, _ -> fid == cofId },
            )
            val session = createTestViewerSession(http, scope)
            session.inventoryHttpFetchRetryBaseDelayMs = 0L
            try {
                val sessionId = UUID.randomUUID()
                session.connect(testLogin(sim, sessionId = sessionId))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                sim.inject(
                    Outgoing(
                        Msg.AgentWearablesUpdate,
                        buildAgentWearablesUpdate(
                            agentId = sim.agent,
                            sessionId = sessionId,
                            wearables = listOf(Triple(shapeTarget, UUID.randomUUID(), WearableType.SHAPE.code)),
                        ),
                        true,
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "worn SHAPE") { WearableType.SHAPE in it }
                session.fetchInventoryFolders(listOf(activeOutfitId))
                assertTrue(activeOutfitId in session.inventory.value.loaded)
                assertFalse(cofId in session.inventory.value.loaded)

                val notices = session.notices.recordIn(scope)
                calls.clear()

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected OutfitActionResult.Failed on COF 503, got $res", res is OutfitActionResult.Failed)
                val _ = notices.awaitState(what = "ViewerNotice.Error on COF 503") { list ->
                    list.any { it is ViewerNotice.Error }
                }
                assertTrue(
                    "Must NOT send any DELETE requests when COF fails to load",
                    calls.none { it.method == "DELETE" },
                )
                assertTrue(
                    "Must NOT send any AIS mutations when COF fails to load",
                    calls.none { it.url.contains("/ais/") },
                )
                assertTrue(
                    "Must NOT delete links via UDP when COF fails to load",
                    sim.packets.none { it.first == Msg.RemoveInventoryItem },
                )
                assertEquals(
                    "Existing outfit folder links must remain untouched",
                    setOf(existingShapeLink.id, existingAttachmentLink.id, existingHudLink.id, existingGestureLink.id),
                    session.inventory.value.items[activeOutfitId].orEmpty().map { it.id }.toSet(),
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlacePreservesPartialVersionsAndReportsCountsOnPartialBatchFailure(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val oldShirtTarget = UUID.randomUUID()
                val newTargets = List(4) { UUID.randomUUID() }

                val existingOldShirtLink = testItem(parentId = activeOutfitId, name = "Old Shirt", assetType = 24, assetId = oldShirtTarget)
                val cofNewLinks = newTargets.mapIndexed { idx, target ->
                    testItem(parentId = cofId, name = "New Item $idx", assetType = 24, assetId = target)
                }
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val baseHttp = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to (cofNewLinks + cofFolderLink),
                        activeOutfitId to listOf(existingOldShirtLink),
                    ),
                )
                var aisLinkPostCount = 0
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
                        if (method == "POST" && url.startsWith("http://sim.test/ais/category/$activeOutfitId")) {
                            calls += RecordedCall(method, url, body?.toString(Charsets.UTF_8))
                            return if (aisLinkPostCount++ == 0) {
                                val embeddedLinks = LinkedHashMap<String, Any>()
                                for (targetId in newTargets.take(2)) {
                                    val newLinkId = UUID.randomUUID()
                                    embeddedLinks[newLinkId.toString()] = mapOf(
                                        "item_id" to newLinkId,
                                        "linked_id" to targetId,
                                    )
                                }
                                val respXml = Llsd.toXml(
                                    mapOf(
                                        "category_id" to activeOutfitId,
                                        "_categories_versions" to mapOf(activeOutfitId.toString() to 9),
                                        "_embedded" to mapOf("links" to embeddedLinks),
                                    ),
                                )
                                HttpResponse(201, respXml.toByteArray(Charsets.UTF_8))
                            } else {
                                HttpResponse(403, "Forbidden".toByteArray(Charsets.UTF_8))
                            }
                        }
                        return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    }
                }
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                // Use maxLinksPerBatch = 2 and onFolderVersionsUpdated = null so chunk 1 succeeds with
                // updatedCategoryVersions and chunk 2 fails with 403, causing InventoryRepository to throw
                // PartialBatchCreateLinksException and verifying ViewerSession applies partial versions.
                session.setInventoryRepositoryForTest(
                    InventoryRepository(
                        aisClient = AisClient(
                            transport = HttpAisTransport(http),
                            capabilityUrl = "http://sim.test/ais",
                            maxLinksPerBatch = 2,
                            onFolderVersionsUpdated = null,
                        ),
                        udpDataSource = UdpInventoryDataSource(),
                    ),
                )

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected Failed on partial batch 403, got $res", res is OutfitActionResult.Failed)
                val failed = res as OutfitActionResult.Failed
                assertTrue(
                    "Failure reason must report accurate partial counts (2 linked, 2 failed), got: ${failed.reason}",
                    failed.reason.contains("2 linked, 2 failed"),
                )
                assertEquals(
                    "Partial folder version from PartialBatchCreateLinksException must be applied",
                    9,
                    session.inventory.value.folders[activeOutfitId]?.version,
                )
                assertTrue(
                    "Must NOT patch descriptions when link creation partially fails",
                    calls.none { it.method == "PATCH" },
                )
                assertTrue(
                    "Must NOT delete existing links via AIS when creating missing links partially fails",
                    calls.none { it.method == "DELETE" },
                )
                assertTrue(
                    "Must NOT delete existing links via UDP when creating missing links partially fails",
                    sim.packets.none { it.first == Msg.RemoveInventoryItem },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceFailsAndPreservesStaleLinksOnUdpOnlyGridWhenRefreshCannotVerify(): Unit = runBlocking {
        FakeSim().use { sim ->
            sim.suppressLinkInventoryReply = true
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val shapeTarget = UUID.randomUUID()
                val oldShirtTarget = UUID.randomUUID()
                val newJacketTarget = UUID.randomUUID()

                val existingShapeLink = testItem(parentId = activeOutfitId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val existingOldShirtLink = testItem(parentId = activeOutfitId, name = "Old Shirt", assetType = 24, assetId = oldShirtTarget)
                val cofShapeLink = testItem(parentId = cofId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val cofNewJacketLink = testItem(parentId = cofId, name = "New Jacket", assetType = 24, assetId = newJacketTarget)
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val session = ViewerSession(testHttp(calls), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.udpLinkReplyTimeoutMs = 150L
                session.udpFolderFetchTimeoutMs = 150L
                session.connect(testLogin(sim).copy(seedCapability = ""))
                session.applyFetchedInventoryBatchForTest(
                    folderUpdates = emptyList(),
                    newItems = mapOf(
                        cofId to listOf(cofShapeLink, cofNewJacketLink, cofFolderLink),
                        activeOutfitId to listOf(existingShapeLink, existingOldShirtLink),
                    ),
                )

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected Failed on UDP-only grid when folder refresh cannot verify unconfirmed link, got $res", res is OutfitActionResult.Failed)
                assertFalse("Target outfit folder must be marked unloaded when UDP refresh fails", activeOutfitId in session.inventory.value.loaded)
                assertEquals(
                    "Existing cached items must be preserved when refresh fails",
                    listOf(existingShapeLink.id, existingOldShirtLink.id),
                    session.inventory.value.items[activeOutfitId]?.map { it.id },
                )
                sim.awaitCondition(what = "UDP LinkInventoryItem") { f ->
                    f.packets.any { it.first == Msg.LinkInventoryItem }
                }
                assertEquals(1, sim.packets.count { it.first == Msg.LinkInventoryItem })
                assertEquals(
                    "Stale links must not be removed when unconfirmed UDP replacement link could not be verified",
                    0,
                    sim.packets.count { it.first == Msg.RemoveInventoryItem },
                )
                assertTrue("No HTTP AIS calls should occur on UDP-only grid", calls.isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceCompletesOnIdLess2xxAisResponse(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val shapeTarget = UUID.randomUUID()
                val oldShirtTarget = UUID.randomUUID()
                val newJacketTarget = UUID.randomUUID()

                val existingShapeLink = testItem(parentId = activeOutfitId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val existingOldShirtLink = testItem(parentId = activeOutfitId, name = "Old Shirt", assetType = 24, assetId = oldShirtTarget)
                val cofShapeLink = testItem(parentId = cofId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val cofNewJacketLink = testItem(parentId = cofId, name = "New Jacket", assetType = 24, assetId = newJacketTarget)
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to listOf(cofShapeLink, cofNewJacketLink, cofFolderLink),
                        activeOutfitId to listOf(existingShapeLink, existingOldShirtLink),
                    ),
                    idLessCreateLinkResponse = true,
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected Success on ID-less 2xx AIS response, got $res", res is OutfitActionResult.Success)
                assertEquals(2, (res as OutfitActionResult.Success).itemCount)
                assertTrue("Target outfit folder must remain loaded after in-place save refresh", activeOutfitId in session.inventory.value.loaded)
                val deletes = calls.filter { it.method == "DELETE" }
                assertEquals(1, deletes.size)
                assertTrue(deletes.single().url.contains(existingOldShirtLink.id.toString()))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceAbortsBeforeDeletesOnAis400AndPartialInvalidLinkUuids(): Unit = runBlocking {
        // 1) HTTP 400 on AIS link creation -> Failed, zero deletes.
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val oldShirtTarget = UUID.randomUUID()
                val newJacketTarget = UUID.randomUUID()

                val existingOldShirtLink = testItem(parentId = activeOutfitId, name = "Old Shirt", assetType = 24, assetId = oldShirtTarget)
                val cofNewJacketLink = testItem(parentId = cofId, name = "New Jacket", assetType = 24, assetId = newJacketTarget)
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to listOf(cofNewJacketLink, cofFolderLink),
                        activeOutfitId to listOf(existingOldShirtLink),
                    ),
                    createLinkStatus = 400,
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected Failed on AIS 400, got $res", res is OutfitActionResult.Failed)
                assertTrue("Must send zero HTTP DELETE requests on AIS 400", calls.none { it.method == "DELETE" })
                assertTrue("Must send zero UDP RemoveInventoryItem packets on AIS 400", sim.packets.none { it.first == Msg.RemoveInventoryItem })
            } finally {
                scope.cancel()
            }
        }

        // 2) Partial invalid link UUIDs in AIS 200 response -> Failed, zero deletes.
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val oldShirtTarget = UUID.randomUUID()
                val newJacketTarget = UUID.randomUUID()
                val newBootsTarget = UUID.randomUUID()

                val existingOldShirtLink = testItem(parentId = activeOutfitId, name = "Old Shirt", assetType = 24, assetId = oldShirtTarget)
                val cofNewJacketLink = testItem(parentId = cofId, name = "New Jacket", assetType = 24, assetId = newJacketTarget)
                val cofNewBootsLink = testItem(parentId = cofId, name = "New Boots", assetType = 24, assetId = newBootsTarget)
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to listOf(cofNewJacketLink, cofNewBootsLink, cofFolderLink),
                        activeOutfitId to listOf(existingOldShirtLink),
                    ),
                    invalidSecondLinkUuid = true,
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected Failed on partial invalid link UUIDs, got $res", res is OutfitActionResult.Failed)
                assertFalse("Target outfit folder should be invalidated after partial link creation", activeOutfitId in session.inventory.value.loaded)
                assertTrue("Must send zero HTTP DELETE requests on partial invalid link UUIDs", calls.none { it.method == "DELETE" })
                assertTrue("Must send zero UDP RemoveInventoryItem packets on partial invalid link UUIDs", sim.packets.none { it.first == Msg.RemoveInventoryItem })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun removeAllClothesResultPreservesBodyPartsAndRlvaLocksInSingleBatch(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val sessionId = UUID.randomUUID()
                val shapeId = UUID.randomUUID()
                val skinId = UUID.randomUUID()
                val hairId = UUID.randomUUID()
                val eyesId = UUID.randomUUID()
                val shirtId = UUID.randomUUID()
                val pantsId = UUID.randomUUID()
                val jacketId = UUID.randomUUID()

                val session = ViewerSession(testHttp(calls), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim, sessionId = sessionId))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                // Inject worn wearables via AgentWearablesUpdate.
                val wearablesPacket = buildAgentWearablesUpdate(
                    agentId = sim.agent,
                    sessionId = sessionId,
                    wearables = listOf(
                        Triple(shapeId, UUID.randomUUID(), WearableType.SHAPE.code),
                        Triple(skinId, UUID.randomUUID(), WearableType.SKIN.code),
                        Triple(hairId, UUID.randomUUID(), WearableType.HAIR.code),
                        Triple(eyesId, UUID.randomUUID(), WearableType.EYES.code),
                        Triple(shirtId, UUID.randomUUID(), WearableType.SHIRT.code),
                        Triple(pantsId, UUID.randomUUID(), WearableType.PANTS.code),
                        Triple(jacketId, UUID.randomUUID(), WearableType.JACKET.code),
                    ),
                )
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesPacket, true))
                val _ = session.wornWearables.awaitState(what = "worn JACKET") {
                    it[WearableType.JACKET]?.isNotEmpty() == true
                }

                // Lock pants via RLVa @remoutfit:pants=n.
                session.setRlvaEnabled(true)
                val rlvaOwner = UUID.randomUUID()
                val _ = session.rlva.processCommand(rlvaOwner, "RLVa Lock", "@remoutfit:pants=n")

                val packetsBefore = sim.packets.count { it.first == Msg.AgentIsNowWearing }
                val res = session.removeAllClothesResult()

                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                val ok = res as OutfitActionResult.Success
                assertEquals(2, ok.itemCount)
                assertTrue("Expected locked RLVa count in detail: ${ok.detail}", ok.detail?.contains("1 locked by RLVa") == true)

                // Mandatory body parts and RLVa-locked pants remain worn; shirt & jacket removed.
                val remaining = session.wornWearables.value
                assertEquals(shapeId, remaining[WearableType.SHAPE]?.single()?.itemId)
                assertEquals(skinId, remaining[WearableType.SKIN]?.single()?.itemId)
                assertEquals(hairId, remaining[WearableType.HAIR]?.single()?.itemId)
                assertEquals(eyesId, remaining[WearableType.EYES]?.single()?.itemId)
                assertEquals(pantsId, remaining[WearableType.PANTS]?.single()?.itemId)
                assertNull(remaining[WearableType.SHIRT])
                assertNull(remaining[WearableType.JACKET])

                // Exactly one AgentIsNowWearing packet sent.
                sim.awaitCondition(what = "AgentIsNowWearing packet") {
                    it.packets.count { p -> p.first == Msg.AgentIsNowWearing } > packetsBefore
                }
                assertEquals(1, sim.packets.count { it.first == Msg.AgentIsNowWearing } - packetsBefore)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun detachAllAttachmentsResultBatches255ObjectDetachFallsBackAndRespectsRlvaAndHuds(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val unresolvedAttachTarget = UUID.randomUUID()
                val cofUnresolvedLink = testItem(
                    parentId = cofId,
                    name = "Unresolved Necklace",
                    assetType = 24,
                    invType = 6,
                    assetId = unresolvedAttachTarget,
                )
                val http = testHttp(calls, folderItems = mapOf(cofId to listOf(cofUnresolvedLink)))
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                session.fetchInventoryFolders(listOf(cofId))

                // Populate self avatar + 260 removable body attachments + 1 RLVa-locked chest attachment + 1 HUD.
                val selfLocalId = 100L
                session.scene.putForTest(
                    SimObject(
                        localId = selfLocalId,
                        fullId = sim.agent,
                        pcode = PCode.AVATAR,
                    ),
                )
                val removableLocalIds = (1000L until 1260L).toList()
                for (lid in removableLocalIds) {
                    session.scene.putForTest(
                        SimObject(
                            localId = lid,
                            fullId = UUID.randomUUID(),
                            parentId = selfLocalId,
                            pcode = PCode.PRIM,
                            attachmentPoint = 2, // Skull
                            attachItemId = UUID.randomUUID(),
                        ),
                    )
                }
                val lockedLocalId = 2000L
                session.scene.putForTest(
                    SimObject(
                        localId = lockedLocalId,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = 1, // Chest
                        attachItemId = UUID.randomUUID(),
                    ),
                )
                val hudLocalId = 3000L
                session.scene.putForTest(
                    SimObject(
                        localId = hudLocalId,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
                        attachItemId = UUID.randomUUID(),
                    ),
                )

                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(UUID.randomUUID(), "RLVa Lock", "@detach:chest=n")

                val res = session.detachAllAttachmentsResult(includeHuds = false)

                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                val ok = res as OutfitActionResult.Success
                assertEquals(261, ok.itemCount) // 260 scene + 1 unresolved COF
                assertTrue("Expected locked RLVa count in detail: ${ok.detail}", ok.detail?.contains("1 locked by RLVa") == true)

                val detachPackets = sim.awaitState(what = "2 ObjectDetach packets") {
                    it.packets.filter { p -> p.first == Msg.ObjectDetach }.takeIf { list -> list.size == 2 }
                }
                val decodedChunks = detachPackets.map { decodeObjectDetachLocalIds(it.second) }
                assertEquals(listOf(255, 5), decodedChunks.map { it.size })
                val allSentLocalIds = decodedChunks.flatten().toSet()
                assertEquals(removableLocalIds.toSet(), allSentLocalIds)
                assertFalse("RLVa-locked attachment must not be detached", lockedLocalId in allSentLocalIds)
                assertFalse("HUD must not be detached when includeHuds=false", hudLocalId in allSentLocalIds)

                val fallbackPackets = sim.awaitState(what = "DetachAttachmentIntoInv packet") {
                    it.packets.filter { p -> p.first == Msg.DetachAttachmentIntoInv }.takeIf { list -> list.isNotEmpty() }
                }
                assertEquals(1, fallbackPackets.size)
                val fbReader = WireReader(fallbackPackets.single().second)
                assertEquals(sim.agent, fbReader.uuid())
                assertEquals(unresolvedAttachTarget, fbReader.uuid())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceRefreshesTargetFolderAtomicallyWithoutBlankingItems(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val shapeTarget = UUID.randomUUID()
                val oldShirtTarget = UUID.randomUUID()
                val newJacketTarget = UUID.randomUUID()

                val existingShapeLink = testItem(parentId = activeOutfitId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val existingOldShirtLink = testItem(parentId = activeOutfitId, name = "Old Shirt", assetType = 24, assetId = oldShirtTarget)
                val refreshedNewJacketLink = testItem(parentId = activeOutfitId, name = "New Jacket", assetType = 24, assetId = newJacketTarget)
                val cofShapeLink = testItem(parentId = cofId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val cofNewJacketLink = testItem(parentId = cofId, name = "New Jacket", assetType = 24, assetId = newJacketTarget)
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val serverFolders = java.util.concurrent.ConcurrentHashMap<UUID, List<InventoryItem>>(
                    mapOf(
                        cofId to listOf(cofShapeLink, cofNewJacketLink, cofFolderLink),
                        activeOutfitId to listOf(existingShapeLink, existingOldShirtLink),
                    ),
                )
                val http = testHttp(
                    calls = calls,
                    folderItemsProvider = { fid ->
                        if (fid == activeOutfitId && calls.any { it.method == "DELETE" }) {
                            listOf(existingShapeLink, refreshedNewJacketLink)
                        } else {
                            serverFolders[fid].orEmpty()
                        }
                    },
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                // Pre-load the expanded outfit folder as the UI would before saving.
                session.fetchInventoryFolders(listOf(cofId, activeOutfitId))
                assertTrue(activeOutfitId in session.inventory.value.loaded)
                assertEquals(2, session.inventory.value.items[activeOutfitId]?.size)

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                assertTrue("Saved folder must stay in inv.loaded after refresh", activeOutfitId in session.inventory.value.loaded)
                val refreshedItems = session.inventory.value.items[activeOutfitId].orEmpty()
                assertEquals(
                    listOf("New Jacket", "Shape"),
                    refreshedItems.map { it.name }.sorted(),
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceReturnsSuccessAndPreservesItemsOnRefreshFailure(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val shapeTarget = UUID.randomUUID()
                val oldShirtTarget = UUID.randomUUID()
                val newJacketTarget = UUID.randomUUID()

                val existingShapeLink = testItem(parentId = activeOutfitId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val existingOldShirtLink = testItem(parentId = activeOutfitId, name = "Old Shirt", assetType = 24, assetId = oldShirtTarget)
                val cofShapeLink = testItem(parentId = cofId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val cofNewJacketLink = testItem(parentId = cofId, name = "New Jacket", assetType = 24, assetId = newJacketTarget)
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to listOf(cofShapeLink, cofNewJacketLink, cofFolderLink),
                        activeOutfitId to listOf(existingShapeLink, existingOldShirtLink),
                    ),
                    // Initial load (fetch #1) succeeds; post-save refresh (fetch #2+) fails with HTTP 503.
                    failFetchFolder = { fid, count -> fid == activeOutfitId && count >= 2 },
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                session.fetchInventoryFolders(listOf(cofId, activeOutfitId))
                assertTrue(activeOutfitId in session.inventory.value.loaded)

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Non-fatal refresh failure must still return Success, got $res", res is OutfitActionResult.Success)
                assertFalse("Failed refresh must remove targetFolderId from loaded", activeOutfitId in session.inventory.value.loaded)
                assertEquals(
                    "Existing cached items must remain intact until a subsequent reload succeeds",
                    listOf("Old Shirt", "Shape"),
                    session.inventory.value.items[activeOutfitId].orEmpty().map { it.name }.sorted(),
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun detachAllAttachmentsResultDetachesReconcilerOnlyNonHudAttachments(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val reconcilerBodyId = UUID.randomUUID()
                val reconcilerUnknownPointId = UUID.randomUUID()
                val session = ViewerSession(testHttp(calls), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))

                session.attachmentStateReconciler.recordAttach(listOf(reconcilerBodyId), attachmentPt = 2) // Skull
                session.attachmentStateReconciler.recordAttach(listOf(reconcilerUnknownPointId), attachmentPt = 0) // Unknown / pending default

                val res = session.detachAllAttachmentsResult(includeHuds = false)

                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                assertEquals(2, (res as OutfitActionResult.Success).itemCount)

                val fallbackPackets = sim.awaitState(what = "2 DetachAttachmentIntoInv packets") {
                    it.packets.filter { p -> p.first == Msg.DetachAttachmentIntoInv }.takeIf { list -> list.size == 2 }
                }
                val detachedItemIds = fallbackPackets.map { pkt ->
                    val r = WireReader(pkt.second)
                    assertEquals(sim.agent, r.uuid())
                    r.uuid()
                }.toSet()
                assertEquals(setOf(reconcilerBodyId, reconcilerUnknownPointId), detachedItemIds)
                assertFalse(reconcilerBodyId in session.wornAttachmentIds.value)
                assertFalse(reconcilerUnknownPointId in session.wornAttachmentIds.value)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun detachAllAttachmentsResultBlocksReconcilerOnlyRlvaLockedAttachment(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val lockedChestId = UUID.randomUUID()
                val session = ViewerSession(testHttp(calls), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))

                session.attachmentStateReconciler.recordAttach(listOf(lockedChestId), attachmentPt = 1) // Chest
                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(UUID.randomUUID(), "RLVa Lock", "@detach:chest=n")

                val res = session.detachAllAttachmentsResult(includeHuds = false)

                assertTrue("Expected BlockedByRlva, got $res", res is OutfitActionResult.BlockedByRlva)
                assertTrue(
                    "Must not send DetachAttachmentIntoInv for RLVa-locked reconciler item",
                    sim.packets.none { it.first == Msg.DetachAttachmentIntoInv },
                )
                assertTrue("RLVa-locked item must remain in wornAttachmentIds", lockedChestId in session.wornAttachmentIds.value)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun detachAllAttachmentsResultReturnsHudSpecificNotWornWhenOnlyHudsAreWorn(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val cofHudTargetId = UUID.randomUUID()
                val cofHudLink = testItem(
                    parentId = cofId,
                    name = "COF HUD",
                    assetType = 24,
                    invType = 6,
                    assetId = cofHudTargetId,
                )
                val http = testHttp(calls, folderItems = mapOf(cofId to listOf(cofHudLink)))
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                // 0) Nothing worn -> standard NotWorn message.
                val emptyRes = session.detachAllAttachmentsResult(includeHuds = false)
                assertEquals(OutfitActionResult.NotWorn("No attachments are currently worn."), emptyRes)

                // 1) Reconciler-only HUD -> HUD-specific NotWorn, no packets, HUD stays tracked.
                val reconcilerHudId = UUID.randomUUID()
                session.attachmentStateReconciler.recordAttach(listOf(reconcilerHudId), attachmentPt = AttachmentPoint.HUD_CENTER)

                val reconcilerOnlyRes = session.detachAllAttachmentsResult(includeHuds = false)
                assertEquals(OutfitActionResult.NotWorn("Only HUD attachments are currently worn."), reconcilerOnlyRes)
                assertTrue(reconcilerHudId in session.wornAttachmentIds.value)

                // 2) Add COF HUD (tracked as HUD point) and scene HUD -> still HUD-specific NotWorn, zero detach packets.
                session.fetchInventoryFolders(listOf(cofId))
                session.attachmentStateReconciler.recordAttach(listOf(cofHudTargetId), attachmentPt = AttachmentPoint.HUD_TOP_LEFT)
                val selfLocalId = 100L
                val sceneHudItemId = UUID.randomUUID()
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = 3100L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
                        attachItemId = sceneHudItemId,
                    ),
                )

                val allHudsRes = session.detachAllAttachmentsResult(includeHuds = false)
                assertEquals(OutfitActionResult.NotWorn("Only HUD attachments are currently worn."), allHudsRes)
                assertTrue("Must not send ObjectDetach for HUDs", sim.packets.none { it.first == Msg.ObjectDetach })
                assertTrue("Must not send DetachAttachmentIntoInv for HUDs", sim.packets.none { it.first == Msg.DetachAttachmentIntoInv })
                assertTrue(reconcilerHudId in session.wornAttachmentIds.value)
                assertTrue(cofHudTargetId in session.wornAttachmentIds.value)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun detachAllAttachmentsResultDeduplicatesReconcilerAgainstSceneTempAndWearables(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val sessionId = UUID.randomUUID()
                val sceneAttachId = UUID.randomUUID()
                val tempAttachId = UUID.randomUUID()
                val wornShirtId = UUID.randomUUID()

                val session = ViewerSession(testHttp(calls), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim, sessionId = sessionId))

                // Mark a wearable as worn.
                sim.inject(
                    Outgoing(
                        Msg.AgentWearablesUpdate,
                        buildAgentWearablesUpdate(
                            agentId = sim.agent,
                            sessionId = sessionId,
                            wearables = listOf(Triple(wornShirtId, UUID.randomUUID(), WearableType.SHIRT.code)),
                        ),
                        true,
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "worn SHIRT") { it[WearableType.SHIRT]?.isNotEmpty() == true }

                val selfLocalId = 100L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = 1001L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = 2, // Skull
                        attachItemId = sceneAttachId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = 1002L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = 6, // Right Hand
                        attachItemId = tempAttachId,
                        updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                    ),
                )

                // Mirror all three IDs into attachmentStateReconciler.
                session.attachmentStateReconciler.recordAttach(listOf(sceneAttachId, tempAttachId, wornShirtId), attachmentPt = 2)

                val res = session.detachAllAttachmentsResult(includeHuds = false)

                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                assertEquals(2, (res as OutfitActionResult.Success).itemCount)
                val detachPackets = sim.awaitState(what = "1 ObjectDetach packet") {
                    it.packets.filter { p -> p.first == Msg.ObjectDetach }.takeIf { list -> list.isNotEmpty() }
                }
                assertEquals(setOf(1001L, 1002L), decodeObjectDetachLocalIds(detachPackets.single().second).toSet())
                assertTrue(
                    "Must not send DetachAttachmentIntoInv for scene, temp, or wearable items",
                    sim.packets.none { it.first == Msg.DetachAttachmentIntoInv },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultSkipsBrokenCyclicAndConfirmedMissingCofLinksAndEmitsInfoNotice(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val newFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000f1")
                val validShirtId = UUID.randomUUID()
                val unloadedValidId = UUID.randomUUID()
                val missingTargetId = UUID.randomUUID()
                val selfCycleId = UUID.randomUUID()
                val cycleAId = UUID.randomUUID()
                val cycleBId = UUID.randomUUID()

                val cofItems = listOf(
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Valid Shirt", assetType = 24, invType = 18, assetId = validShirtId),
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Unloaded Valid", assetType = 24, invType = 6, assetId = unloadedValidId),
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Null Link", assetType = 24, invType = 18, assetId = null),
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Zero Link", assetType = 24, invType = 18, assetId = Messages.NULL_UUID),
                    testItem(id = selfCycleId, parentId = cofId, name = "Self Cycle", assetType = 24, invType = 18, assetId = selfCycleId),
                    testItem(id = cycleAId, parentId = cofId, name = "Cycle A", assetType = 24, invType = 18, assetId = cycleBId),
                    testItem(id = cycleBId, parentId = cofId, name = "Cycle B", assetType = 24, invType = 18, assetId = cycleAId),
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Missing Target", assetType = 24, invType = 18, assetId = missingTargetId),
                )

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(cofId to cofItems),
                    createdFolderId = newFolderId,
                    preserveNullAssetId = true,
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                val notices = session.notices.recordIn(scope)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3") { it["InventoryAPIv3"] != null }
                session.confirmedMissingInventoryItemIds.add(missingTargetId)

                val result = session.saveCurrentOutfitResult("Resilient Look")

                assertTrue("Expected SaveOutfitResult.Success, got $result", result is SaveOutfitResult.Success)
                val success = result as SaveOutfitResult.Success
                assertEquals(newFolderId, success.folderId)
                assertEquals(2, success.linkedItemCount)
                assertEquals(6, success.skippedBrokenLinkCount)

                val linkPosts = calls.filter {
                    it.method == "POST" &&
                        it.url.startsWith("http://sim.test/ais/category/$newFolderId") &&
                        it.body?.contains("<key>links</key>") == true
                }
                assertEquals("Expected one AISv3 link batch for the new outfit folder", 1, linkPosts.size)
                val postedBody = linkPosts.single().body.orEmpty()
                assertTrue(postedBody.contains(validShirtId.toString()))
                assertTrue(postedBody.contains(unloadedValidId.toString()))
                assertFalse(postedBody.contains(Messages.NULL_UUID.toString()))
                assertFalse(postedBody.contains(selfCycleId.toString()))
                assertFalse(postedBody.contains(cycleAId.toString()))
                assertFalse(postedBody.contains(cycleBId.toString()))
                assertFalse(postedBody.contains(missingTargetId.toString()))

                val infoNotice = notices.awaitStateValue(what = "BrokenOutfitLinksSkipped info notice") { list ->
                    list.filterIsInstance<ViewerNotice.Info>()
                        .firstOrNull { it.typedReason is SessionNoticeReason.BrokenOutfitLinksSkipped }
                }
                assertEquals(
                    SessionNoticeReason.BrokenOutfitLinksSkipped(6),
                    infoNotice.typedReason,
                )
                assertTrue(
                    "Should not emit ViewerNotice.Error on clean save with skipped broken links: ${notices.value}",
                    notices.value.none { it is ViewerNotice.Error },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceSkipsBrokenCyclicAndConfirmedMissingCofLinksPreservesNonLinksAndDeletesStaleLinks(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val keptTargetId = UUID.randomUUID()
                val newTargetId = UUID.randomUUID()
                val staleLinkId = UUID.randomUUID()
                val staleTargetId = UUID.randomUUID()
                val nonLinkNoteId = UUID.randomUUID()
                val missingTargetId = UUID.randomUUID()
                val selfCycleId = UUID.randomUUID()

                val cofItems = listOf(
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Kept Shirt", assetType = 24, invType = 18, assetId = keptTargetId),
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "New Pants", assetType = 24, invType = 18, assetId = newTargetId),
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Null Link", assetType = 24, invType = 18, assetId = null),
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Zero Link", assetType = 24, invType = 18, assetId = Messages.NULL_UUID),
                    testItem(id = selfCycleId, parentId = cofId, name = "Self Cycle", assetType = 24, invType = 18, assetId = selfCycleId),
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Missing Target", assetType = 24, invType = 18, assetId = missingTargetId),
                )
                val existingOutfitItems = listOf(
                    testItem(id = UUID.randomUUID(), parentId = activeOutfitId, name = "Kept Shirt", assetType = 24, invType = 18, assetId = keptTargetId),
                    testItem(id = staleLinkId, parentId = activeOutfitId, name = "Old Hat", assetType = 24, invType = 6, assetId = staleTargetId),
                    testItem(id = nonLinkNoteId, parentId = activeOutfitId, name = "Outfit Notes", assetType = 7, invType = 7, assetId = UUID.randomUUID()),
                )

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to cofItems,
                        activeOutfitId to existingOutfitItems,
                    ),
                    preserveNullAssetId = true,
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                val notices = session.notices.recordIn(scope)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3") { it["InventoryAPIv3"] != null }
                session.confirmedMissingInventoryItemIds.add(missingTargetId)

                val result = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected OutfitActionResult.Success, got $result", result is OutfitActionResult.Success)
                val success = result as OutfitActionResult.Success
                assertEquals(2, success.itemCount)
                assertTrue(
                    "Expected skipped broken links note in update detail, got: ${success.detail}",
                    success.detail?.contains("Skipped 4 broken links") == true,
                )

                val linkPosts = calls.filter {
                    it.method == "POST" &&
                        it.url.startsWith("http://sim.test/ais/category/$activeOutfitId") &&
                        it.body?.contains("<key>links</key>") == true
                }
                assertEquals(1, linkPosts.size)
                val postedBody = linkPosts.single().body.orEmpty()
                assertTrue(postedBody.contains(newTargetId.toString()))
                assertFalse(postedBody.contains(Messages.NULL_UUID.toString()))
                assertFalse(postedBody.contains(selfCycleId.toString()))
                assertFalse(postedBody.contains(missingTargetId.toString()))

                val deletes = calls.filter { it.method == "DELETE" }
                assertTrue("Expected stale link $staleLinkId to be deleted", deletes.any { it.url.contains(staleLinkId.toString()) })
                assertTrue("Non-link item $nonLinkNoteId must be preserved", deletes.none { it.url.contains(nonLinkNoteId.toString()) })

                val infoNotice = notices.awaitStateValue(what = "BrokenOutfitLinksSkipped info notice") { list ->
                    list.filterIsInstance<ViewerNotice.Info>()
                        .firstOrNull { it.typedReason is SessionNoticeReason.BrokenOutfitLinksSkipped }
                }
                assertEquals(
                    SessionNoticeReason.BrokenOutfitLinksSkipped(4),
                    infoNotice.typedReason,
                )
                assertTrue(
                    "Should not emit ViewerNotice.Error on clean update with skipped broken links: ${notices.value}",
                    notices.value.none { it is ViewerNotice.Error },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitResultWithAllBrokenCofLinksSendsNoLinkRequestsAndReturnsCleanSuccess(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val newFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000f2")
                val missingTargetId = UUID.randomUUID()
                val selfCycleId = UUID.randomUUID()

                val cofItems = listOf(
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Null Link", assetType = 24, invType = 18, assetId = null),
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Zero Link", assetType = 24, invType = 18, assetId = Messages.NULL_UUID),
                    testItem(id = selfCycleId, parentId = cofId, name = "Self Cycle", assetType = 24, invType = 18, assetId = selfCycleId),
                    testItem(id = UUID.randomUUID(), parentId = cofId, name = "Missing Target", assetType = 24, invType = 18, assetId = missingTargetId),
                )

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(cofId to cofItems),
                    createdFolderId = newFolderId,
                    preserveNullAssetId = true,
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                val notices = session.notices.recordIn(scope)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3") { it["InventoryAPIv3"] != null }
                session.confirmedMissingInventoryItemIds.add(missingTargetId)

                val result = session.saveCurrentOutfitResult("All Broken")

                assertTrue("Expected SaveOutfitResult.Success, got $result", result is SaveOutfitResult.Success)
                val success = result as SaveOutfitResult.Success
                assertEquals(newFolderId, success.folderId)
                assertEquals(0, success.linkedItemCount)
                assertEquals(4, success.skippedBrokenLinkCount)

                val linkPosts = calls.filter {
                    it.method == "POST" &&
                        it.url.startsWith("http://sim.test/ais/category/$newFolderId") &&
                        it.body?.contains("<key>links</key>") == true
                }
                assertTrue("Must not send any AISv3 link creation requests when every COF link is broken", linkPosts.isEmpty())

                val infoNotice = notices.awaitStateValue(what = "BrokenOutfitLinksSkipped info notice") { list ->
                    list.filterIsInstance<ViewerNotice.Info>()
                        .firstOrNull { it.typedReason is SessionNoticeReason.BrokenOutfitLinksSkipped }
                }
                assertEquals(
                    SessionNoticeReason.BrokenOutfitLinksSkipped(4),
                    infoNotice.typedReason,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    private fun decodeObjectDetachLocalIds(body: ByteArray): List<Long> {
        val r = WireReader(body)
        r.uuid() // agentId
        r.uuid() // sessionId
        val count = r.u8()
        return List(count) { r.u32() }
    }

    private fun buildAgentWearablesUpdate(
        agentId: UUID,
        sessionId: UUID,
        wearables: List<Triple<UUID, UUID, Int>>,
    ): ByteArray {
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .u32(1L) // serialNum
            .u8(wearables.size)
        for ((itemId, assetId, typeCode) in wearables) {
            w.uuid(itemId).uuid(assetId).u8(typeCode)
        }
        return w.toByteArray()
    }
}
