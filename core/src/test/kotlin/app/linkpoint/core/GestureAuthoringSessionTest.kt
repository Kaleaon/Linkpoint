package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.tools.GestureAsset
import app.linkpoint.core.tools.GestureAuthoringError
import app.linkpoint.core.tools.GestureAuthoringIoException
import app.linkpoint.core.tools.GestureAuthoringValidationException
import app.linkpoint.core.tools.GestureEngine
import app.linkpoint.core.tools.GestureStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class GestureAuthoringSessionTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val gesturesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000021")
    private val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000000099")
    private val libraryGesturesId = UUID.fromString("00000000-0000-4000-8000-000000000098")

    private fun buildLogin(sim: FakeSim, seedUrl: String) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 95,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedUrl,
        firstName = "Gesture",
        lastName = "Author",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
            InventoryFolder(gesturesFolderId, rootId, "Gestures", 21, 1),
        ),
        libraryRootId = libraryRootId.toString(),
        librarySkeleton = listOf(
            InventoryFolder(libraryRootId, UUID(0, 0), "Library", 8, 1),
            InventoryFolder(libraryGesturesId, libraryRootId, "Gestures", 21, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun createGestureAsyncSendsCreateInventoryItemUploadsAndActivatesWithImmediateTriggerRefresh() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cacheDir = File.createTempFile("gesture-cache", "").apply {
            val _ = delete()
            val _ = mkdirs()
        }
        val diskCache = DiskByteCache(cacheDir, 1024L * 1024L)

        val createdItemId = UUID.randomUUID()
        val uploadedAssetId = UUID.randomUUID()
        val updatedAssetId = UUID.randomUUID()
        val uploadedItemIds = mutableListOf<UUID>()
        val uploadedPayloads = mutableListOf<ByteArray>()
        val nextAssetRef = AtomicReference(uploadedAssetId)

        val http = object : Http {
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
                            "UpdateGestureAgentInventory" to "http://sim.test/update-gesture",
                            "ViewerAsset" to "http://sim.test/asset",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to gesturesFolderId,
                                "owner_id" to sim.agent,
                                "version" to 2,
                                "descendents" to 1,
                                "categories" to emptyList<Any>(),
                                "items" to listOf(
                                    mapOf(
                                        "item_id" to createdItemId,
                                        "parent_id" to gesturesFolderId,
                                        "name" to "Wave Hello",
                                        "type" to 21,
                                        "inv_type" to 20,
                                        "desc" to "Friendly wave",
                                        "asset_id" to UUID(0, 0),
                                        "permissions" to mapOf(
                                            "base_mask" to 0x7FFFFFFFL,
                                            "owner_mask" to 0x7FFFFFFFL,
                                            "next_owner_mask" to 0x7FFFFFFFL,
                                            "group_mask" to 0L,
                                            "everyone_mask" to 0L,
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                "http://sim.test/update-gesture" -> {
                    val map = Llsd.parseXml(body ?: ByteArray(0)).asLlsdMap().orEmpty()
                    val itemId = map["item_id"] as UUID
                    uploadedItemIds += itemId
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to "http://sim.test/upload-gesture")).toByteArray(),
                    )
                }

                "http://sim.test/upload-gesture" -> {
                    uploadedPayloads += (body ?: ByteArray(0))
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "complete",
                                "new_asset" to nextAssetRef.get(),
                            ),
                        ).toByteArray(),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val session = createTestViewerSession(
            http = http,
            scope = scope,
            assetDiskCache = diskCache,
        )
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "UpdateGestureAgentInventory cap") {
                "UpdateGestureAgentInventory" in it
            }

            val animId = UUID.randomUUID()
            val draft = GestureAsset(
                version = 2,
                key = GestureEngine.KEY_F2,
                mask = GestureEngine.MASK_CONTROL,
                trigger = "/wave",
                replaceWith = "waves hello",
                steps = listOf(
                    GestureStep.Animation("wave_anim", animId, stop = false),
                    GestureStep.Chat("Hello!"),
                ),
            )

            val createTask = async {
                session.createGestureAsync(
                    folderId = gesturesFolderId,
                    name = "Wave Hello",
                    asset = draft,
                    description = "Friendly wave",
                    activate = true,
                )
            }

            val pkt = sim.awaitPacket(Msg.CreateInventoryItem, timeoutMs = 3_000L)
            val r = WireReader(pkt)
            assertEquals(sim.agent, r.uuid()) // agentId
            val _ = r.uuid() // sessionId
            val _ = r.u32() // callbackId
            assertEquals(gesturesFolderId, r.uuid()) // folderId
            val _ = r.uuid() // transactionId
            val _ = r.u32() // nextOwnerMask
            assertEquals(21, r.s8()) // assetType = AT_GESTURE
            assertEquals(20, r.s8()) // invType = IT_GESTURE
            assertEquals(0, r.u8()) // wearableType
            assertEquals("Wave Hello", r.str1())
            assertEquals("Friendly wave", r.str1())

            val savedItem = createTask.await()
            assertEquals(createdItemId, savedItem.id)
            assertEquals(uploadedAssetId, savedItem.assetId)
            assertEquals(listOf(createdItemId), uploadedItemIds)
            assertEquals(1, uploadedPayloads.size)
            assertEquals(draft, GestureEngine.parseAsset(uploadedPayloads[0]))

            // Verify inventory state and disk cache updated
            val invItem = session.inventory.value.findItem(createdItemId)
            assertNotNull(invItem)
            assertEquals(uploadedAssetId, invItem!!.assetId)
            assertNotNull(diskCache.get("gesture_$uploadedAssetId"))

            // Verify active gestures refreshed immediately
            val active = session.activeGestures.value.firstOrNull { it.itemId == createdItemId }
            assertNotNull(active)
            assertEquals("/wave", active!!.trigger)
            assertEquals("waves hello", active.replaceWith)
            assertEquals(draft.steps, active.steps)
            assertEquals(GestureEngine.KEY_F2, active.key)
            assertEquals(GestureEngine.MASK_CONTROL, active.mask)
            assertTrue(active.loaded)

            // Now edit the active gesture and verify _activeGestures refreshes immediately
            nextAssetRef.set(updatedAssetId)
            val edited = draft.copy(
                key = GestureEngine.KEY_F5,
                mask = GestureEngine.MASK_SHIFT,
                trigger = "/hey",
                replaceWith = "greets warmly",
                steps = listOf(GestureStep.Chat("Hey there!")),
            )
            val newAsset = session.saveGestureAsset(savedItem, edited)
            assertEquals(updatedAssetId, newAsset)

            val refreshedActive = session.activeGestures.value.firstOrNull { it.itemId == createdItemId }
            assertNotNull(refreshedActive)
            assertEquals(updatedAssetId, refreshedActive!!.assetId)
            assertEquals("/hey", refreshedActive.trigger)
            assertEquals("greets warmly", refreshedActive.replaceWith)
            assertEquals(edited.steps, refreshedActive.steps)
            assertEquals(GestureEngine.KEY_F5, refreshedActive.key)
            assertEquals(GestureEngine.MASK_SHIFT, refreshedActive.mask)

            // Verify fetchAndParseGestureAsset / loadGestureAsset preserves key and mask on activation
            session.deactivateGesture(createdItemId)
            session.activateGesture(savedItem.copy(assetId = updatedAssetId))
            kotlinx.coroutines.withTimeout(3_000L) {
                while (session.activeGestures.value.none { it.itemId == createdItemId && it.loaded }) {
                    kotlinx.coroutines.delay(10)
                }
            }
            val hydrated = session.activeGestures.value.firstOrNull { it.itemId == createdItemId }
            assertNotNull(hydrated)
            assertTrue(hydrated!!.loaded)
            assertEquals(GestureEngine.KEY_F5, hydrated.key)
            assertEquals(GestureEngine.MASK_SHIFT, hydrated.mask)

            // Verify matchChatTrigger matches the new trigger right away
            val match = GestureEngine.matchChatTrigger("/hey friend", session.activeGestures.value)
            assertNotNull(match)
            assertEquals(createdItemId, match!!.first.itemId)
            assertEquals("greets warmly friend", match.second)
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
            val _ = cacheDir.deleteRecursively()
        }
    }

    @Test
    fun saveGestureAssetBlocksLibraryAndNoModifyGestures() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = object : Http {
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
                    Llsd.toXml(mapOf("UpdateGestureAgentInventory" to "http://sim.test/update-gesture")).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val session = createTestViewerSession(http = http, scope = scope)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "UpdateGestureAgentInventory cap") {
                "UpdateGestureAgentInventory" in it
            }

            val libraryGesture = InventoryItem(
                id = UUID.randomUUID(),
                parentId = libraryGesturesId,
                name = "Library Wave",
                assetType = 21,
                invType = 20,
                description = "",
                assetId = UUID.randomUUID(),
            )
            try {
                val _ = session.saveGestureAsset(libraryGesture, GestureAsset(trigger = "/lib"))
                fail("Expected Library gesture save to be blocked")
            } catch (e: GestureAuthoringValidationException) {
                assertEquals(GestureAuthoringError.LIBRARY_GESTURE_READ_ONLY, e.error)
                assertTrue(e.message.orEmpty().contains("Library", ignoreCase = true))
            }

            val noModGesture = InventoryItem(
                id = UUID.randomUUID(),
                parentId = gesturesFolderId,
                name = "NoMod Wave",
                assetType = 21,
                invType = 20,
                description = "",
                assetId = UUID.randomUUID(),
                ownerMask = InventoryPermissions.PERM_COPY, // no PERM_MODIFY
            )
            try {
                val _ = session.saveGestureAsset(noModGesture, GestureAsset(trigger = "/nomod"))
                fail("Expected no-modify gesture save to be blocked")
            } catch (e: GestureAuthoringValidationException) {
                assertEquals(GestureAuthoringError.NO_MODIFY_PERMISSION, e.error)
                assertEquals("NoMod Wave", e.itemName)
                assertTrue(e.message.orEmpty().contains("modify", ignoreCase = true))
            }

            // Missing capability returns typed CAPABILITY_UNAVAILABLE IOException
            val modGesture = noModGesture.copy(ownerMask = InventoryPermissions.PERM_ALL)
            try {
                val _ = session.createGestureAsync(libraryGesturesId, "Lib Create")
                fail("Expected Library folder gesture creation to be blocked")
            } catch (e: GestureAuthoringValidationException) {
                assertEquals(GestureAuthoringError.LIBRARY_FOLDER_READ_ONLY, e.error)
            }

            // HTTP 404 from step 1 returns typed UPDATE_REQUEST_HTTP_ERROR
            try {
                val _ = session.saveGestureAsset(modGesture, GestureAsset(trigger = "/http404"))
                fail("Expected HTTP 404 update request failure")
            } catch (e: GestureAuthoringIoException) {
                assertEquals(GestureAuthoringError.UPDATE_REQUEST_HTTP_ERROR, e.error)
                assertEquals(404, e.httpStatus)
            }
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun createGestureAsyncHonorsInjectableUdpTimeoutAndPollOverrides() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fetchCount = AtomicInteger(0)
        val http = object : Http {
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
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    fetchCount.incrementAndGet()
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to gesturesFolderId,
                                "owner_id" to sim.agent,
                                "version" to 1,
                                "descendents" to 0,
                                "categories" to emptyList<Any>(),
                                "items" to emptyList<Any>(),
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val session = createTestViewerSession(http = http, scope = scope).apply {
            udpInventoryCreateTimeoutMs = 40L
            udpInventoryFallbackPollAttempts = 2
            udpInventoryFallbackPollDelayMs = 15L
        }
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") {
                "FetchInventoryDescendents2" in it
            }

            try {
                withTimeout(1_000L) {
                    val _ = session.createGestureAsync(
                        folderId = gesturesFolderId,
                        name = "Timeout Wave",
                    )
                }
                fail("Expected GestureAuthoringIoException on gesture creation timeout")
            } catch (e: GestureAuthoringIoException) {
                assertEquals(GestureAuthoringError.CREATE_TIMEOUT, e.error)
                assertEquals("Timeout Wave", e.itemName)
                assertTrue(e.message.orEmpty().contains("Timed out"))
            }

            assertEquals(2, fetchCount.get())
            assertTrue(session.inventory.value.items[gesturesFolderId].orEmpty().isEmpty())
            assertTrue(session.pendingCreations.isEmpty())
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }
}
