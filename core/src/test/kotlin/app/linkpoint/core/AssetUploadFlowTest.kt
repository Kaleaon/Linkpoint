package app.linkpoint.core

import app.linkpoint.core.audio.WavPcmParser
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdBinary
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshUploadEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class AssetUploadFlowTest {

    private fun buildGridMesh(cells: Int = 8): MeshUploadEncoder.ParsedModel {
        val vertsPerSide = cells + 1
        val positions = FloatArray(vertsPerSide * vertsPerSide * 3)
        val normals = FloatArray(vertsPerSide * vertsPerSide * 3)
        val uvs = FloatArray(vertsPerSide * vertsPerSide * 2)
        for (y in 0 until vertsPerSide) {
            for (x in 0 until vertsPerSide) {
                val i = y * vertsPerSide + x
                positions[i * 3] = x.toFloat() / cells
                positions[i * 3 + 1] = y.toFloat() / cells
                positions[i * 3 + 2] = kotlin.math.sin((x + y) * 0.5f) * 0.25f
                normals[i * 3 + 2] = 1f
                uvs[i * 2] = x.toFloat() / cells
                uvs[i * 2 + 1] = y.toFloat() / cells
            }
        }
        val indices = IntArray(cells * cells * 6)
        var cursor = 0
        for (y in 0 until cells) {
            for (x in 0 until cells) {
                val a = y * vertsPerSide + x
                val b = a + 1
                val c = a + vertsPerSide
                val d = c + 1
                indices[cursor++] = a
                indices[cursor++] = b
                indices[cursor++] = d
                indices[cursor++] = a
                indices[cursor++] = d
                indices[cursor++] = c
            }
        }
        return MeshUploadEncoder.ParsedModel(
            name = "TestGrid",
            submeshes = listOf(MeshUploadEncoder.SubmeshInput("GridFace", positions, normals, uvs, indices)),
        )
    }

    @Test
    fun meshUploadEncoderGeneratesAllFourLodsAndPhysicsConvexHull() {
        val model = buildGridMesh(cells = 10)
        val pkg = MeshUploadEncoder.encodeMultiLodPackage(model)

        assertEquals(200, pkg.highTriangles)
        assertTrue("medium LOD should decimate (${pkg.mediumTriangles} vs ${pkg.highTriangles})", pkg.mediumTriangles in 1 until pkg.highTriangles)
        assertTrue("low LOD should decimate (${pkg.lowTriangles} vs ${pkg.mediumTriangles})", pkg.lowTriangles in 1..pkg.mediumTriangles)
        assertTrue("lowest LOD should decimate (${pkg.lowestTriangles} vs ${pkg.lowTriangles})", pkg.lowestTriangles in 1..pkg.lowTriangles)
        assertTrue("convex hull should contain at least 4 vertices", pkg.physicsHullVertices >= 4)

        // Verify all four LOD blocks decode cleanly through LlMesh.decode
        for (lod in listOf("high_lod", "medium_lod", "low_lod", "lowest_lod")) {
            val decoded = LlMesh.decode(pkg.llMeshBytes, preferred = lod)
            assertEquals(lod, decoded.lod)
            assertEquals(1, decoded.faces.size)
            assertTrue("$lod must contain triangles", decoded.faces.first().indices.size >= 3)
        }

        // Verify physics_convex block exists in header
        val header = LlsdBinary.parse(pkg.llMeshBytes).value.asLlsdMap()!!
        val physEntry = header["physics_convex"].asLlsdMap()
        assertNotNull("physics_convex block must be present in LLMesh header", physEntry)
        assertTrue(((physEntry!!["size"] as Number).toInt()) > 0)

        // Verify asset_resources LLSD structure
        val resources = MeshUploadEncoder.buildAssetResources(model, pkg.llMeshBytes, pkg.boundsSize)
        assertEquals(1, resources["mesh_list"].asLlsdList()?.size)
        assertEquals(1, resources["instance_list"].asLlsdList()?.size)
    }

    @Test
    fun wavPcmParserNormalizesAndEnforces30SecondLimit() {
        fun makeWav(sampleRate: Int, durationSec: Float): ByteArray {
            val frames = (sampleRate * durationSec).toInt()
            val dataBytes = frames * 2
            val bb = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            bb.put("RIFF".toByteArray(Charsets.US_ASCII))
            bb.putInt(36 + dataBytes)
            bb.put("WAVE".toByteArray(Charsets.US_ASCII))
            bb.put("fmt ".toByteArray(Charsets.US_ASCII))
            bb.putInt(16)
            bb.putShort(1) // PCM
            bb.putShort(1) // mono
            bb.putInt(sampleRate)
            bb.putInt(sampleRate * 2)
            bb.putShort(2)
            bb.putShort(16)
            bb.put("data".toByteArray(Charsets.US_ASCII))
            bb.putInt(dataBytes)
            for (i in 0 until frames) bb.putShort((i % 1000).toShort())
            return bb.array()
        }

        val ok = WavPcmParser.parseAndNormalizeForSecondLife(makeWav(22050, 0.5f))
        assertEquals(0.5f, ok.durationSec, 0.01f)
        assertEquals(22050, ok.pcm16Mono44100.size)

        assertThrows(IllegalArgumentException::class.java) {
            WavPcmParser.parseAndNormalizeForSecondLife(makeWav(8000, 31.0f))
        }
    }

    @Test
    fun twoStepMeshQuoteAndConfirmUpdatesInventoryAndRefreshesBalance() = runBlocking {
        val objectsFolderId = UUID.randomUUID()
        val rootFolderId = UUID.randomUUID()
        val mintedAssetId = UUID.randomUUID()
        val mintedItemId = UUID.randomUUID()

        val step1Requests = CopyOnWriteArrayList<Map<String, Any?>>()
        val step2Payloads = CopyOnWriteArrayList<ByteArray>()
        val step2Calls = AtomicInteger(0)

        val seedUrl = "http://fake.grid/seed"
        val capUrl = "http://fake.grid/cap/new_file"
        val fetchCapUrl = "http://fake.grid/cap/fetch_inventory"
        val uploaderUrl = "http://fake.grid/cap/uploader/1"

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                seedUrl -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "NewFileAgentInventory" to capUrl,
                            "FetchInventoryDescendents2" to fetchCapUrl,
                        ),
                    ).toByteArray(Charsets.UTF_8),
                )

                fetchCapUrl -> {
                    val req = Llsd.parseXml(body).asLlsdMap().orEmpty()
                    val requested = req["folders"].asLlsdList().orEmpty()
                    val folders = requested.mapNotNull { entry ->
                        val fid = entry.asLlsdMap()?.get("folder_id") as? UUID ?: return@mapNotNull null
                        val items = if (fid == objectsFolderId && step2Calls.get() > 0) {
                            listOf(
                                mapOf(
                                    "item_id" to mintedItemId,
                                    "parent_id" to objectsFolderId,
                                    "name" to "Cyber Helmet v2",
                                    "desc" to "Test mesh",
                                    "asset_id" to mintedAssetId,
                                    "type" to 49,
                                    "inv_type" to 6,
                                ),
                            )
                        } else {
                            emptyList()
                        }
                        mapOf(
                            "folder_id" to fid,
                            "version" to 2,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("folders" to folders)).toByteArray(Charsets.UTF_8),
                    )
                }

                capUrl -> {
                    val map = Llsd.parseXml(body).asLlsdMap().orEmpty()
                    step1Requests += map
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "upload",
                                "uploader" to uploaderUrl,
                                "upload_price" to 18,
                                "resource_cost" to 2.8,
                                "mesh_streaming_cost" to 2.8,
                                "physics_cost" to 1.4,
                                "simulation_cost" to 0.5,
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )
                }

                uploaderUrl -> {
                    step2Calls.incrementAndGet()
                    step2Payloads += body.copyOf()
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "complete",
                                "new_asset" to mintedAssetId,
                                "new_inventory_item" to mintedItemId,
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                val login = LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = UUID.randomUUID().toString(),
                    circuitCode = 42,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = seedUrl,
                    firstName = "Test",
                    lastName = "Resident",
                    regionX = 256000,
                    regionY = 256256,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = rootFolderId.toString(),
                    mfaHash = null,
                    raw = emptyMap(),
                    inventorySkeleton = listOf(
                        app.linkpoint.core.model.InventoryFolder(rootFolderId, null, "My Inventory", 8, 1),
                        app.linkpoint.core.model.InventoryFolder(objectsFolderId, rootFolderId, "Objects", 6, 1),
                    ),
                )
                session.connect(login)

                // Wait until seed capability is fetched
                var waited = 0
                while (!session.hasUploadCapability() && waited < 40) {
                    delay(50)
                    waited++
                }
                assertTrue("NewFileAgentInventory capability should be loaded", session.hasUploadCapability())

                val model = buildGridMesh(cells = 4)
                val pkg = MeshUploadEncoder.encodeMultiLodPackage(model)
                val resources = MeshUploadEncoder.buildAssetResources(model, pkg.llMeshBytes, pkg.boundsSize)

                // Step 1: Request quote ONLY — must NOT invoke step 2 uploader
                val quote = session.requestMeshUploadQuote(
                    name = "Cyber Helmet v2",
                    assetResources = resources,
                    description = "Test mesh",
                )
                assertEquals(18, quote.uploadPrice)
                assertEquals(uploaderUrl, quote.uploaderUrl)
                assertEquals(3, quote.landImpact)
                assertEquals(2.8, quote.downloadCost!!, 1e-3)
                assertEquals(1.4, quote.physicsCost!!, 1e-3)
                assertEquals(0.5, quote.serverCost!!, 1e-3)
                assertEquals(0, step2Calls.get())

                // Verify step 1 request used inventory_type = object, folder_id = Objects (6), and asset_resources
                val req1 = step1Requests.single()
                assertEquals("mesh", req1["asset_type"])
                assertEquals("object", req1["inventory_type"])
                assertEquals(objectsFolderId, req1["folder_id"])
                assertNotNull("asset_resources must be included in mesh quote request", req1["asset_resources"])

                val balanceReqsBefore = sim.received.count { it == Msg.MoneyBalanceRequest }

                // Step 2: Confirm upload — must transmit encoded LLMesh bytes, update _inventory, and call refreshBalance()
                val result = session.confirmAssetUpload(quote, pkg.llMeshBytes)
                assertEquals(1, step2Calls.get())
                assertArrayEquals(pkg.llMeshBytes, step2Payloads.single())
                assertEquals(mintedAssetId, result.assetId)
                assertEquals(mintedItemId, result.inventoryItemId)

                val invItems = session.inventory.value.items[objectsFolderId].orEmpty()
                val added = invItems.firstOrNull { it.id == mintedItemId }
                assertNotNull("Confirmed upload must insert new_inventory_item into _inventory", added)
                assertEquals("Cyber Helmet v2", added!!.name)
                assertEquals(mintedAssetId, added.assetId)

                // Wait briefly for UDP MoneyBalanceRequest to arrive at FakeSim
                var balWait = 0
                while (sim.received.count { it == Msg.MoneyBalanceRequest } <= balanceReqsBefore && balWait < 20) {
                    delay(25)
                    balWait++
                }
                assertTrue(
                    "Confirmed upload must trigger refreshBalance() (MoneyBalanceRequest)",
                    sim.received.count { it == Msg.MoneyBalanceRequest } > balanceReqsBefore,
                )
            } finally {
                try {
                    session.logout()
                } catch (_: Throwable) {
                }
                scope.cancel()
            }
        }
    }

    @Test
    fun snapshotQuoteTargetsPhotoAlbumAndSendsSnapshotInventoryType() = runBlocking {
        val rootFolderId = UUID.randomUUID()
        val texturesFolderId = UUID.randomUUID()
        val photoAlbumFolderId = UUID.randomUUID()
        val mintedAssetId = UUID.randomUUID()
        val mintedItemId = UUID.randomUUID()

        val step1Requests = CopyOnWriteArrayList<Map<String, Any?>>()
        val step2Payloads = CopyOnWriteArrayList<ByteArray>()
        val step2Calls = AtomicInteger(0)

        val seedUrl = "http://fake.grid/seed"
        val capUrl = "http://fake.grid/cap/new_file"
        val fetchCapUrl = "http://fake.grid/cap/fetch_inventory"
        val uploaderUrl = "http://fake.grid/cap/uploader/snapshot-1"

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                seedUrl -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "NewFileAgentInventory" to capUrl,
                            "FetchInventoryDescendents2" to fetchCapUrl,
                        ),
                    ).toByteArray(Charsets.UTF_8),
                )

                fetchCapUrl -> {
                    val req = Llsd.parseXml(body).asLlsdMap().orEmpty()
                    val requested = req["folders"].asLlsdList().orEmpty()
                    val folders = requested.mapNotNull { entry ->
                        val fid = entry.asLlsdMap()?.get("folder_id") as? UUID ?: return@mapNotNull null
                        val items = if (fid == photoAlbumFolderId && step2Calls.get() > 0) {
                            listOf(
                                mapOf(
                                    "item_id" to mintedItemId,
                                    "parent_id" to photoAlbumFolderId,
                                    "name" to "Sunset Harbor 2026",
                                    "desc" to "Captured in Phototools",
                                    "asset_id" to mintedAssetId,
                                    "type" to 0,
                                    "inv_type" to 15,
                                ),
                            )
                        } else {
                            emptyList()
                        }
                        mapOf(
                            "folder_id" to fid,
                            "version" to 2,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("folders" to folders)).toByteArray(Charsets.UTF_8),
                    )
                }

                capUrl -> {
                    val map = Llsd.parseXml(body).asLlsdMap().orEmpty()
                    step1Requests += map
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "upload",
                                "uploader" to uploaderUrl,
                                "upload_price" to 10,
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )
                }

                uploaderUrl -> {
                    step2Calls.incrementAndGet()
                    step2Payloads += body.copyOf()
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "complete",
                                "new_asset" to mintedAssetId,
                                "new_inventory_item" to mintedItemId,
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                val login = LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = UUID.randomUUID().toString(),
                    circuitCode = 43,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = seedUrl,
                    firstName = "Photo",
                    lastName = "Resident",
                    regionX = 256000,
                    regionY = 256256,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = rootFolderId.toString(),
                    mfaHash = null,
                    raw = emptyMap(),
                    inventorySkeleton = listOf(
                        app.linkpoint.core.model.InventoryFolder(rootFolderId, null, "My Inventory", 8, 1),
                        app.linkpoint.core.model.InventoryFolder(texturesFolderId, rootFolderId, "Textures", 0, 1),
                        app.linkpoint.core.model.InventoryFolder(photoAlbumFolderId, rootFolderId, "Photo Album", 15, 1),
                    ),
                )
                session.connect(login)

                var waited = 0
                while (!session.hasUploadCapability() && waited < 40) {
                    delay(50)
                    waited++
                }
                assertTrue("NewFileAgentInventory capability should be loaded", session.hasUploadCapability())

                // Step 1: Request snapshot quote ONLY — must not call step 2 uploader
                val quote = session.requestSnapshotUploadQuote(
                    name = "Sunset Harbor 2026",
                    description = "Captured in Phototools",
                )
                assertEquals(10, quote.uploadPrice)
                assertEquals("texture", quote.assetType)
                assertEquals("snapshot", quote.inventoryType)
                assertEquals(0, quote.assetTypeCode)
                assertEquals(15, quote.invTypeCode)
                assertEquals(photoAlbumFolderId, quote.folderId)
                assertEquals(0, step2Calls.get())

                val req1 = step1Requests.single()
                assertEquals("texture", req1["asset_type"])
                assertEquals("snapshot", req1["inventory_type"])
                assertEquals(photoAlbumFolderId, req1["folder_id"])
                assertEquals("Sunset Harbor 2026", req1["name"])
                assertEquals("Captured in Phototools", req1["description"])

                // Step 2: Confirm upload with J2K codestream payload
                val j2cPayload = byteArrayOf(0xFF.toByte(), 0x4F, 0xFF.toByte(), 0x51, 0x00, 0x2F)
                val result = session.confirmAssetUpload(quote, j2cPayload)
                assertEquals(1, step2Calls.get())
                assertArrayEquals(j2cPayload, step2Payloads.single())
                assertEquals(mintedAssetId, result.assetId)
                assertEquals(photoAlbumFolderId, result.folderId)

                val photoAlbumItems = session.inventory.value.items[photoAlbumFolderId].orEmpty()
                val added = photoAlbumItems.firstOrNull { it.id == mintedItemId }
                assertNotNull("Confirmed snapshot must be inserted into Photo Album folder", added)
                assertEquals(0, added!!.assetType)
                assertEquals(15, added.invType)
                assertEquals("Sunset Harbor 2026", added.name)
            } finally {
                try {
                    session.logout()
                } catch (_: Throwable) {
                }
                scope.cancel()
            }
        }
    }
}
