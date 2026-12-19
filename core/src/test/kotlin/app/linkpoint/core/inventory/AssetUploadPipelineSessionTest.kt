package app.linkpoint.core.inventory

import app.linkpoint.core.FakeSim
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.awaitState
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AnimDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class AssetUploadPipelineSessionTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val texturesId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val soundsId = UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
    private val notecardsId = UUID.fromString("00000000-0000-4000-8000-000000000007")
    private val animationsId = UUID.fromString("00000000-0000-4000-8000-000000000014")

    private data class RecordedCall(
        val url: String,
        val body: ByteArray?,
    )

    private fun skeletonFolders() = listOf(
        InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
        InventoryFolder(texturesId, rootId, "Textures", 0, 1),
        InventoryFolder(soundsId, rootId, "Sounds", 1, 1),
        InventoryFolder(objectsId, rootId, "Objects", 6, 1),
        InventoryFolder(notecardsId, rootId, "Notecards", 7, 1),
        InventoryFolder(animationsId, rootId, "Animations", 20, 1),
    )

    private fun buildLogin(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Upload",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = skeletonFolders(),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun buildValidOgg(sampleRate: Int = 44_100, totalSamples: Long = 44_100L): ByteArray {
        val out = ByteArrayOutputStream()
        fun le32(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun le64(v: Long) {
            for (i in 0 until 8) out.write(((v ushr (i * 8)) and 0xFF).toInt())
        }
        // Page 0: Vorbis identification header (30 bytes)
        out.write("OggS".toByteArray(Charsets.US_ASCII))
        out.write(0) // version
        out.write(2) // BOS
        le64(totalSamples)
        le32(1) // serial
        le32(0) // page seq
        le32(0) // crc
        out.write(1) // 1 segment
        out.write(30) // 30 bytes
        out.write(1) // packet type = id
        out.write("vorbis".toByteArray(Charsets.ISO_8859_1))
        le32(0) // vorbis version
        out.write(1) // channels = mono
        le32(sampleRate)
        le32(0) // max bitrate
        le32(128_000) // nominal bitrate
        le32(0) // min bitrate
        out.write(0xB8) // blocksize
        out.write(1) // framing
        return out.toByteArray()
    }

    private fun buildHttp(
        calls: MutableList<RecordedCall>,
        step2Response: () -> Map<String, Any?>,
        fetchedFolders: MutableList<UUID>,
        serverItemsByFolder: () -> Map<UUID, List<Map<String, Any?>>> = { emptyMap() },
    ): Http = object : Http {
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
            calls += RecordedCall(url, body)
            return when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "NewFileAgentInventory" to "http://sim.test/upload",
                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/upload" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "state" to "upload",
                            "uploader" to "http://sim.test/upload/step2",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/upload/step2" -> HttpResponse(
                    200,
                    Llsd.toXml(step2Response()).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)).asLlsdMap().orEmpty()
                    val folders = req["folders"] as? List<*> ?: emptyList<Any?>()
                    val fid = (folders.firstOrNull() as? Map<*, *>)?.get("folder_id") as UUID
                    fetchedFolders += fid
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to fid,
                                        "categories" to emptyList<Any>(),
                                        "items" to serverItemsByFolder()[fid].orEmpty(),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
    }

    @Test
    fun step2ErrorAndMissingUuidsThrowIoExceptionWithoutMutatingInventory() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedCall>()
        val fetched = CopyOnWriteArrayList<UUID>()
        var nextResponse: Map<String, Any?> = mapOf(
            "state" to "error",
            "error" to mapOf("message" to "Insufficient L$ balance"),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(
            http = buildHttp(calls, { nextResponse }, fetched),
            scope = scope,
            endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            session.connect(buildLogin(sim))
            val _ = session.capabilities.awaitState(what = "NewFileAgentInventory capability") {
                it["NewFileAgentInventory"] != null
            }

            // 1. Step-2 error state throws server message
            try {
                session.uploadTexture("Broken", byteArrayOf(1, 2, 3))
                fail("Expected IOException on step-2 error")
            } catch (e: IOException) {
                assertTrue(
                    "Expected server message, got: ${e.message}",
                    e.message?.contains("Insufficient L\$ balance") == true,
                )
            }
            assertTrue(session.inventory.value.items[texturesId].orEmpty().isEmpty())
            assertTrue(fetched.isEmpty())

            // 2. Step-2 complete with missing / zero UUIDs throws IOException
            nextResponse = mapOf(
                "state" to "complete",
                "new_asset" to UUID(0L, 0L),
                "new_inventory_item" to UUID(0L, 0L),
            )
            try {
                session.uploadTexture("ZeroIds", byteArrayOf(1, 2, 3))
                fail("Expected IOException on zero UUIDs")
            } catch (e: IOException) {
                assertNotNull(e.message)
            }
            assertTrue(session.inventory.value.items[texturesId].orEmpty().isEmpty())
            assertTrue(fetched.isEmpty())
        } finally {
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun successfulUploadSyncsInventoryRoutesMeshToObjectsAndEncodesNotecardBvhAndOgg() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedCall>()
        val fetched = CopyOnWriteArrayList<UUID>()
        val assetId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
        val itemId = UUID.fromString("11111111-2222-4333-8444-555555555555")
        val serverItems = LinkedHashMap<UUID, List<Map<String, Any?>>>()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(
            http = buildHttp(
                calls = calls,
                step2Response = {
                    mapOf(
                        "state" to "complete",
                        "new_asset" to assetId,
                        "new_inventory_item" to itemId,
                    )
                },
                fetchedFolders = fetched,
                serverItemsByFolder = { serverItems },
            ),
            scope = scope,
            endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            session.connect(buildLogin(sim))
            val _ = session.capabilities.awaitState(what = "NewFileAgentInventory capability") {
                it["NewFileAgentInventory"] != null
            }

            // 1. Mesh upload routes to Objects (typeDefault == 6), inserts item, and refreshes folder
            serverItems[objectsId] = listOf(
                mapOf(
                    "item_id" to itemId,
                    "parent_id" to objectsId,
                    "name" to "Crate",
                    "type" to "mesh",
                    "inv_type" to "mesh",
                    "desc" to "Server reconciled",
                    "asset_id" to assetId,
                ),
            )
            val meshResult = session.uploadMeshModel("Crate", byteArrayOf(10, 20, 30))
            assertEquals(assetId, meshResult.assetId)
            assertEquals(itemId, meshResult.inventoryItemId)
            assertEquals(objectsId, meshResult.folderId)
            assertTrue("Expected fetchInventoryFolder on Objects", objectsId in fetched)
            val syncedMesh = session.inventory.value.items[objectsId].orEmpty().firstOrNull { it.id == itemId }
            assertNotNull(syncedMesh)
            assertEquals("Server reconciled", syncedMesh!!.description)

            // 2. Plain-text notecard gets wrapped in Linden text version 2 before step 2
            val noteResult = session.uploadNotecardAsset("Readme", "Hello Second Life".toByteArray(Charsets.UTF_8))
            assertEquals(notecardsId, noteResult.folderId)
            val noteStep2 = calls.last { it.url == "http://sim.test/upload/step2" }.body!!
            val noteText = noteStep2.toString(Charsets.UTF_8)
            assertTrue("Notecard should be wrapped in Linden v2 format", noteText.startsWith("Linden text version 2"))
            assertEquals("Hello Second Life", NotecardParser.extractBodyText(noteStep2))

            // 3. BVH animation is compiled to binary .anim v1.0 before step 2
            val bvh = """
                HIERARCHY
                ROOT hip
                {
                  OFFSET 0 0 0
                  CHANNELS 3 Zrotation Xrotation Yrotation
                }
                MOTION
                Frames: 2
                Frame Time: 0.25
                0 0 0
                0 0 45
            """.trimIndent().toByteArray(Charsets.UTF_8)
            val animResult = session.uploadAnimationAsset("Wave", bvh)
            assertEquals(animationsId, animResult.folderId)
            val animStep2 = calls.last { it.url == "http://sim.test/upload/step2" }.body!!
            val decodedAnim = AnimDecoder.decode(animStep2)
            assertEquals(1, decodedAnim.version)
            assertEquals("mPelvis", decodedAnim.joints.first().name)

            // 4. Valid 44.1 kHz Ogg succeeds; raw WAV is rejected before network call
            val oggResult = session.uploadSoundAsset("Chime", buildValidOgg())
            assertEquals(soundsId, oggResult.folderId)
            try {
                session.uploadSoundAsset("RawWav", "RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray(Charsets.US_ASCII))
                fail("Expected IllegalArgumentException for raw WAV sound upload")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message?.contains("Ogg Vorbis") == true)
            }
        } finally {
            scope.cancel()
            sim.close()
        }
    }
}
