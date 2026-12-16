package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryItemPropertiesUpdate
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.sim.LocalGridServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.UUID

class InventoryLibraryTest {

    private fun baseLoginMap(agentId: UUID, rootId: UUID): MutableMap<String, Any?> = linkedMapOf(
        "login" to "true",
        "agent_id" to agentId.toString(),
        "session_id" to UUID.randomUUID().toString(),
        "secure_session_id" to UUID.randomUUID().toString(),
        "first_name" to "Ada",
        "last_name" to "Resident",
        "sim_ip" to "127.0.0.1",
        "sim_port" to 19001,
        "circuit_code" to 42,
        "region_x" to 256000,
        "region_y" to 256000,
        "inventory-root" to listOf(mapOf("folder_id" to rootId.toString())),
        "inventory-skeleton" to listOf(
            mapOf(
                "folder_id" to rootId.toString(),
                "parent_id" to UUID(0, 0).toString(),
                "name" to "My Inventory",
                "type_default" to 8,
                "version" to 1,
            ),
        ),
    )

    @Test
    fun loginParseResultPopulatesLibraryRootOwnerAndSkeletonForStandardListAndOpenSimString() {
        val agentId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")
        val libSubId = UUID.randomUUID()

        val standardMap = baseLoginMap(agentId, rootId).apply {
            put("inventory-lib-root", listOf(mapOf("folder_id" to libRootId.toString())))
            put("inventory-lib-owner", listOf(mapOf("agent_id" to libOwnerId.toString())))
            put(
                "inventory-skel-lib",
                listOf(
                    mapOf(
                        "folder_id" to libRootId.toString(),
                        "parent_id" to UUID(0, 0).toString(),
                        "name" to "Library",
                        "type_default" to 8,
                        "version" to 1,
                    ),
                    mapOf(
                        "folder_id" to libSubId.toString(),
                        "parent_id" to libRootId.toString(),
                        "name" to "Clothing",
                        "type_default" to 5,
                        "version" to 1,
                    ),
                ),
            )
        }
        val standard = LoginClient.parseResult(standardMap)
        assertEquals(libRootId.toString(), standard.libraryRootId)
        assertEquals(libOwnerId.toString(), standard.libraryOwnerId)
        assertEquals(2, standard.librarySkeleton.size)
        assertEquals("Library", standard.librarySkeleton.first().name)
        assertEquals(libRootId, standard.librarySkeleton.last().parentId)

        // OpenSim compatibility: inventory-lib-owner sent as a plain string UUID.
        val openSimMap = baseLoginMap(agentId, rootId).apply {
            put("inventory-lib-root", libRootId.toString())
            put("inventory-lib-owner", libOwnerId.toString())
            put(
                "inventory-skel-lib",
                listOf(
                    mapOf(
                        "folder_id" to libRootId.toString(),
                        "parent_id" to UUID(0, 0).toString(),
                        "name" to "Library",
                        "type_default" to 8,
                        "version" to 1,
                    ),
                ),
            )
        }
        val openSim = LoginClient.parseResult(openSimMap)
        assertEquals(libRootId.toString(), openSim.libraryRootId)
        assertEquals(libOwnerId.toString(), openSim.libraryOwnerId)
        assertEquals(1, openSim.librarySkeleton.size)
    }

    @Test
    fun loginParseResultLeavesLibraryNullAndEmptyWhenAbsent() {
        val agentId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val parsed = LoginClient.parseResult(baseLoginMap(agentId, rootId))

        assertEquals(rootId.toString(), parsed.inventoryRootId)
        assertNull(parsed.libraryRootId)
        assertNull(parsed.libraryOwnerId)
        assertTrue(parsed.librarySkeleton.isEmpty())
    }

    @Test
    fun capsWantedIncludesLibraryFetchCaps() {
        assertTrue("FetchLib2" in Caps.WANTED)
        assertTrue("FetchLibDescendents2" in Caps.WANTED)
    }

    @Test
    fun inventoryStateIsolatesLibraryFromPersonalQueriesCountsAndDestinations() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000002")
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
        val libClothingId = UUID.fromString("00000000-0000-4000-8000-000000000105")
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

        val personalItem = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000001"),
            parentId = objectsId,
            name = "Starter Crate",
            assetType = 6,
            invType = 6,
            description = "",
            assetId = null,
            creationDate = 1_700_000_000,
        )
        val libraryItem = InventoryItem(
            id = UUID.fromString("20000000-0000-4000-8000-000000000001"),
            parentId = libClothingId,
            name = "Starter Jacket",
            assetType = 5,
            invType = 5,
            description = "",
            assetId = null,
            creationDate = 1_700_000_100,
            ownerId = libOwnerId,
        )

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                objectsId to InventoryFolder(objectsId, rootId, "Objects", 6, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
                libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
                libClothingId to InventoryFolder(libClothingId, libRootId, "Clothing", 5, 1),
            ),
            items = mapOf(
                objectsId to listOf(personalItem),
                libClothingId to listOf(libraryItem),
            ),
            loaded = setOf(rootId, objectsId, libClothingId),
        )

        assertTrue(state.isLibraryFolder(libRootId))
        assertTrue(state.isLibraryFolder(libClothingId))
        assertFalse(state.isLibraryFolder(rootId))
        assertFalse(state.isLibraryFolder(objectsId))

        assertTrue(state.isLibraryItem(libraryItem))
        assertFalse(state.isLibraryItem(personalItem))

        assertTrue(state.isProtectedFolder(libRootId))
        assertTrue(state.isProtectedFolder(libClothingId))
        assertNotNull(state.destinationValidationError(libClothingId))
        assertFalse(state.eligibleMoveTargets().any { it.id == libRootId || it.id == libClothingId })

        // Personal queries & counts exclude Library folders and items.
        assertEquals(3, state.personalFolderCount())
        assertEquals(2, state.loadedPersonalFolderCount())
        assertEquals(1, state.unloadedFolderCount)
        assertEquals(listOf(personalItem), state.allLoadedItems())
        assertEquals(listOf(personalItem), state.searchItems("Starter"))
        assertEquals(listOf(personalItem), state.recentItems())
        assertFalse(state.searchFolders("Clothing").any { it.id == libClothingId })

        // Library helpers see Library entries and stop breadcrumbs at libraryRootId.
        assertEquals(listOf(libraryItem), state.allLoadedLibraryItems())
        assertEquals(listOf(libClothingId), state.searchLibraryFolders("Clothing").map { it.id })
        assertEquals(listOf(libRootId, libClothingId), state.folderBreadcrumbFolders(libClothingId).map { it.id })
        assertEquals(listOf(libClothingId), state.navigationPathTo(libClothingId))
    }

    @Test
    fun localGridServerLibraryFetchHttpFallbackUdpCopyCrawlAndWriteGuards() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-library-test").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = LoginClient.login(
                http,
                LoginRequest(
                    Grid("local", "Local Region", server.endpoint.loginUrl),
                    "Lib Tester",
                    "local",
                    deviceId = "lib-test-device",
                ),
            )
            assertEquals(LocalGridServer.LIBRARY_ROOT_ID.toString(), login.libraryRootId)
            assertEquals(LocalGridServer.LIBRARY_OWNER_ID.toString(), login.libraryOwnerId)
            assertTrue(login.librarySkeleton.size >= 3)

            session.connect(login)
            val deadline = System.currentTimeMillis() + 5_000L
            while (
                System.currentTimeMillis() < deadline &&
                (session.state.value != ConnectionState.CONNECTED || "FetchLibDescendents2" !in session.capabilities.value)
            ) {
                delay(25)
            }
            assertEquals(ConnectionState.CONNECTED, session.state.value)
            assertTrue("FetchLibDescendents2" in session.capabilities.value)
            assertTrue("FetchLib2" in session.capabilities.value)

            val libRoot = requireNotNull(session.inventory.value.libraryRootId)
            val libSubfolders = session.inventory.value.children(libRoot)
            assertTrue("Expected seeded Library subfolders", libSubfolders.size >= 3)
            val clothingLib = libSubfolders.first { it.name == "Clothing" }
            val notecardsLib = libSubfolders.first { it.name == "Notecards" }
            val texturesLib = libSubfolders.first { it.name == "Textures" }

            // 1. Background crawl must skip Library folders and exclude them from InventoryCrawlProgress.
            session.startInventoryCrawl()
            val crawlDeadline = System.currentTimeMillis() + 4_000L
            while (
                System.currentTimeMillis() < crawlDeadline &&
                (session.inventoryCrawlProgress.value.totalFolders == 0 || session.inventoryCrawlProgress.value.isCrawling)
            ) {
                delay(25)
            }
            val crawlProgress = session.inventoryCrawlProgress.value
            assertEquals(session.inventory.value.personalFolderCount(), crawlProgress.totalFolders)
            assertFalse("Library root should not be auto-crawled", libRoot in session.inventory.value.loaded)
            assertFalse("Library subfolder should not be auto-crawled", clothingLib.id in session.inventory.value.loaded)
            session.stopInventoryCrawl()

            // 2. Fetch Library folder over HTTP FetchLibDescendents2.
            session.fetchInventoryFolder(clothingLib.id)
            assertTrue(clothingLib.id in session.inventory.value.loaded)
            val clothingItems = session.inventory.value.items[clothingLib.id].orEmpty()
            assertTrue("Expected Library Clothing items", clothingItems.isNotEmpty())
            val starterItem = clothingItems.first()

            // 3. Fetch Library item via FetchLib2.
            val fetchedItems = session.fetchInventoryItems(listOf(starterItem.id), forceRefresh = true)
            assertEquals(1, fetchedItems.size)
            assertEquals(starterItem.name, fetchedItems.single().name)

            // 4. Write guards reject mutations against Library folders and items.
            val personalObjects = session.inventory.value.children(requireNotNull(session.inventory.value.rootId))
                .first { it.name == "Objects" }
            assertThrowsIllegalArgument { session.createInventoryFolderAsync(clothingLib.id, "Blocked") }
            assertThrowsIllegalArgument { session.renameInventoryFolderAsync(clothingLib.id, "Blocked") }
            assertThrowsIllegalArgument { session.moveInventoryFolderAsync(clothingLib.id, personalObjects.id) }
            assertThrowsIllegalArgument { session.removeInventoryFolderAsync(clothingLib.id) }
            assertThrowsIllegalArgument { session.purgeInventoryFolderAsync(clothingLib.id) }
            assertThrowsIllegalArgument { session.renameInventoryItemAsync(starterItem.id, "Blocked") }
            assertThrowsIllegalArgument { session.moveInventoryItemAsync(starterItem.id, personalObjects.id) }
            assertThrowsIllegalArgument { session.removeInventoryItemAsync(starterItem.id) }
            assertThrowsIllegalArgument {
                session.updateInventoryItemPropertiesAsync(
                    starterItem.id,
                    InventoryItemPropertiesUpdate(description = "Blocked"),
                )
            }
            assertThrowsIllegalArgument { session.createNotecardAsync(clothingLib.id, "Blocked", "text") }

            // 5. Copy Library item into personal folder (sends oldAgentId = libraryOwnerId).
            session.copyInventoryItemAsync(starterItem.id, personalObjects.id)
            val copiedDeadline = System.currentTimeMillis() + 3_000L
            while (
                System.currentTimeMillis() < copiedDeadline &&
                session.inventory.value.items[personalObjects.id].orEmpty().none { it.name == starterItem.name }
            ) {
                delay(25)
            }
            assertTrue(
                "Copied Library item should appear in personal Objects folder",
                session.inventory.value.items[personalObjects.id].orEmpty().any { it.name == starterItem.name },
            )

            // 6. Fetch Library folder over HTTP fallback (FetchInventoryDescendents2) and UDP fallback.
            val capsField = ViewerSession::class.java.getDeclaredField("_capabilities").apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val capsFlow = capsField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>
            val originalCaps = capsFlow.value

            // Remove FetchLibDescendents2 -> falls back to FetchInventoryDescendents2 with libraryOwnerId.
            capsFlow.value = originalCaps - "FetchLibDescendents2"
            session.fetchInventoryFolder(notecardsLib.id)
            assertTrue(notecardsLib.id in session.inventory.value.loaded)
            assertTrue(
                "Expected Library Notecards items via FetchInventoryDescendents2 fallback",
                session.inventory.value.items[notecardsLib.id].orEmpty().isNotEmpty(),
            )

            // Remove both HTTP descendents caps -> falls back to UDP FetchInventoryDescendents with libraryOwnerId.
            capsFlow.value = originalCaps - "FetchLibDescendents2" - "FetchInventoryDescendents2"
            session.fetchInventoryFolder(texturesLib.id)
            assertTrue(texturesLib.id in session.inventory.value.loaded)
            assertTrue(
                "Expected Library Textures items via UDP fallback",
                session.inventory.value.items[texturesLib.id].orEmpty().isNotEmpty(),
            )
        } finally {
            session.logout()
            scope.cancel()
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun fetchLibDescendents2SendsLibraryOwnerIdInLlsdPayload() = runBlocking {
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val itemId = UUID.fromString("20000000-0000-4000-8000-000000000099")
        val fakeHttp = FakeHttp { url, body ->
            when {
                url.endsWith("/fetchlibdesc") -> {
                    val xml = Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to libRootId.toString(),
                                    "owner_id" to libOwnerId.toString(),
                                    "version" to 2,
                                    "descendents" to 1,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to itemId.toString(),
                                            "parent_id" to libRootId.toString(),
                                            "name" to "Library Guide",
                                            "type" to 7,
                                            "inv_type" to 7,
                                            "asset_id" to UUID.randomUUID().toString(),
                                            "desc" to "Read-only guide",
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    )
                    HttpResponse(200, xml.toByteArray(Charsets.UTF_8))
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(fakeHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            val stateField = ViewerSession::class.java.getDeclaredField("_state").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (stateField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<ConnectionState>).value = ConnectionState.CONNECTED

            val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>).value = InventoryState(
                rootId = rootId,
                libraryRootId = libRootId,
                libraryOwnerId = libOwnerId,
                folders = mapOf(
                    rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                    libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
                ),
            )

            val capsField = ViewerSession::class.java.getDeclaredField("_capabilities").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (capsField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>).value = mapOf(
                "FetchLibDescendents2" to "http://127.0.0.1:19999/fetchlibdesc",
                "FetchInventoryDescendents2" to "http://127.0.0.1:19999/fetchinvdesc",
            )

            session.fetchInventoryFolder(libRootId)

            val req = fakeHttp.requests.single { it.first.endsWith("/fetchlibdesc") }
            assertTrue("Payload must carry libraryOwnerId as owner_id", req.second.contains(libOwnerId.toString()))
            assertEquals(1, session.inventory.value.items[libRootId]?.size)
            assertEquals("Library Guide", session.inventory.value.items[libRootId]?.first()?.name)
        } finally {
            scope.cancel()
        }
    }

    private suspend fun assertThrowsIllegalArgument(block: suspend () -> Unit) {
        try {
            block()
            throw AssertionError("Expected IllegalArgumentException for Library write guard")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }
}
