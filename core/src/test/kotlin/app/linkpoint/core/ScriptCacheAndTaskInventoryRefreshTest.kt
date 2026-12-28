package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ScriptCacheAndTaskInventoryRefreshTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun login(
        sim: FakeSim,
        seedCapability: String = "",
        inventoryRootId: String? = null,
        inventorySkeleton: List<InventoryFolder> = emptyList(),
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedCapability,
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = inventoryRootId,
        inventorySkeleton = inventorySkeleton,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun parseRequestTaskInventoryLocalId(body: ByteArray): Long {
        val r = WireReader(body)
        val _ = r.uuid() // agentId
        val _ = r.uuid() // sessionId
        return r.u32()
    }

    private fun stubHttp(
        onGet: suspend (String) -> HttpResponse = { HttpResponse(404, ByteArray(0)) },
        onPost: suspend (String, ByteArray) -> HttpResponse = { _, _ -> HttpResponse(404, ByteArray(0)) },
    ): Http = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = onGet(url)

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = onPost(url, body)
    }

    @Test
    fun createTaskScriptDelaysRequestTaskInventoryUntilAfterDelayWhileConnected() = runBlocking {
        FakeSim().use { sim ->
            val scheduler = TestCoroutineScheduler()
            val sc = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
            val session = createTestViewerSession(http = stubHttp(), scope = sc)
            try {
                session.connect(login(sim))
                val _ = session.region.awaitState(what = "region connected") { it != null }
                sim.packets.clear()

                val localId = 4242L
                session.createTaskScript(localId = localId, name = "DoorScript")

                val _ = sim.awaitState(what = "RezScript received") { f ->
                    f.packets.firstOrNull { it.first == Msg.RezScript }
                }
                assertEquals(
                    "RequestTaskInventory must not be sent immediately after RezScript",
                    0,
                    sim.packets.count { it.first == Msg.RequestTaskInventory },
                )

                scheduler.advanceTimeBy(ViewerSession.TASK_INVENTORY_REFRESH_DELAY_MS - 1L)
                scheduler.runCurrent()
                assertEquals(
                    "RequestTaskInventory must still be pending before the 250 ms delay elapses",
                    0,
                    sim.packets.count { it.first == Msg.RequestTaskInventory },
                )

                scheduler.advanceTimeBy(1L)
                scheduler.runCurrent()
                val reqPkt = sim.awaitState(what = "delayed RequestTaskInventory") { f ->
                    f.packets.firstOrNull { it.first == Msg.RequestTaskInventory }
                }
                assertEquals(localId, parseRequestTaskInventoryLocalId(reqPkt.second))
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun createTaskScriptSkipsDelayedRefreshAfterDisconnectOrCircuitSwitch() = runBlocking {
        // 1. Disconnecting before the delay elapses must prevent RequestTaskInventory.
        FakeSim().use { sim ->
            val scheduler = TestCoroutineScheduler()
            val sc = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
            val session = createTestViewerSession(http = stubHttp(), scope = sc)
            try {
                session.connect(login(sim))
                val _ = session.region.awaitState(what = "region connected") { it != null }
                sim.packets.clear()

                session.createTaskScript(localId = 101L)
                val _ = sim.awaitState(what = "RezScript before logout") { f ->
                    f.packets.firstOrNull { it.first == Msg.RezScript }
                }

                session.logout()
                scheduler.advanceTimeBy(ViewerSession.TASK_INVENTORY_REFRESH_DELAY_MS + 100L)
                scheduler.runCurrent()
                assertEquals(
                    "RequestTaskInventory must not be sent after disconnect",
                    0,
                    sim.packets.count { it.first == Msg.RequestTaskInventory },
                )
            } finally {
                sc.cancel()
            }
        }

        // 2. Switching circuits before the delay elapses must prevent RequestTaskInventory on the old circuit.
        FakeSim().use { sim ->
            val scheduler = TestCoroutineScheduler()
            val sc = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
            val session = createTestViewerSession(http = stubHttp(), scope = sc)
            val replacementCircuit = Circuit(
                sc,
                InetSocketAddress("127.0.0.1", sim.socket.localPort),
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login(sim))
                val _ = session.region.awaitState(what = "region connected") { it != null }
                sim.packets.clear()

                session.createTaskScript(localId = 202L)
                val _ = sim.awaitState(what = "RezScript before circuit swap") { f ->
                    f.packets.firstOrNull { it.first == Msg.RezScript }
                }

                val originalCircuit = session.circuit
                session.circuit = replacementCircuit
                scheduler.advanceTimeBy(ViewerSession.TASK_INVENTORY_REFRESH_DELAY_MS + 100L)
                scheduler.runCurrent()
                assertEquals(
                    "RequestTaskInventory must not be sent after circuit switches",
                    0,
                    sim.packets.count { it.first == Msg.RequestTaskInventory },
                )
                session.circuit = originalCircuit
            } finally {
                replacementCircuit.close()
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun saveTaskScriptMaskedNewAssetSchedulesTaskInventoryRefreshWithoutCaching() = runBlocking {
        val taskId = UUID.fromString("aaaaaaaa-1111-4222-8333-aaaaaaaaaaaa")
        val itemId = UUID.fromString("bbbbbbbb-1111-4222-8333-bbbbbbbbbbbb")
        val oldAssetId = UUID.fromString("cccccccc-1111-4222-8333-cccccccccccc")
        val localId = 7331L
        val updateCap = "http://fake.local/cap/update-script-task"
        val uploaderUrl = "http://fake.local/upload/task-script-masked"
        val diskCache = DiskByteCache(tempFolder.newFolder("masked_task_cache"), initialMaxBytes = 1024L * 1024L)

        val http = stubHttp(
            onPost = { url, _ ->
                when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("UpdateScriptTask" to updateCap)).toByteArray(),
                    )

                    updateCap -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to uploaderUrl, "state" to "upload")).toByteArray(),
                    )

                    uploaderUrl -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "complete",
                                "compiled" to true,
                                "errors" to emptyList<String>(),
                                "new_asset" to Messages.NULL_UUID,
                            ),
                        ).toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            },
        )

        FakeSim().use { sim ->
            val scheduler = TestCoroutineScheduler()
            val sc = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
            val session = createTestViewerSession(
                http = http,
                scope = sc,
                assetDiskCache = diskCache,
            )
            try {
                session.connect(login(sim, seedCapability = "http://127.0.0.1/seed"))
                val _ = session.capabilities.awaitState(what = "UpdateScriptTask cap") {
                    it["UpdateScriptTask"] == updateCap
                }
                session.scene.putForTest(SimObject(localId = localId, fullId = taskId))
                sim.packets.clear()

                val res = session.saveTaskScript(
                    taskId = taskId,
                    itemId = itemId,
                    source = "default { state_entry() { llOwnerSay(\"masked\"); } }",
                )
                assertTrue(res.success)
                assertTrue(res.compiled)
                assertNull("Masked NULL_UUID must be normalized to null", res.newAssetId)
                assertNull(
                    "Masked NULL_UUID must never be written to assetDiskCache",
                    diskCache.get("${ViewerSession.LSL_SCRIPT_CACHE_KEY_PREFIX}${Messages.NULL_UUID}"),
                )
                assertEquals(
                    "Refresh should be delayed, not immediate",
                    0,
                    sim.packets.count { it.first == Msg.RequestTaskInventory },
                )

                scheduler.advanceTimeBy(ViewerSession.TASK_INVENTORY_REFRESH_DELAY_MS)
                scheduler.runCurrent()

                val reqPkt = sim.awaitState(what = "fallback RequestTaskInventory") { f ->
                    f.packets.firstOrNull { it.first == Msg.RequestTaskInventory }
                }
                assertEquals(localId, parseRequestTaskInventoryLocalId(reqPkt.second))
                assertNull(
                    "Old assetId should not be cached under new key",
                    diskCache.get("${ViewerSession.LSL_SCRIPT_CACHE_KEY_PREFIX}$oldAssetId"),
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun saveTaskScriptFailureWithMissingNewAssetDoesNotScheduleRefresh() = runBlocking {
        val taskId = UUID.fromString("aaaaaaaa-2222-4222-8333-aaaaaaaaaaaa")
        val itemId = UUID.fromString("bbbbbbbb-2222-4222-8333-bbbbbbbbbbbb")
        val localId = 8442L
        val updateCap = "http://fake.local/cap/update-script-task"
        val uploaderUrl = "http://fake.local/upload/task-script-failed"

        val http = stubHttp(
            onPost = { url, _ ->
                when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("UpdateScriptTask" to updateCap)).toByteArray(),
                    )

                    updateCap -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to uploaderUrl, "state" to "upload")).toByteArray(),
                    )

                    uploaderUrl -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "error",
                                "compiled" to false,
                                "errors" to listOf("Syntax error"),
                            ),
                        ).toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            },
        )

        FakeSim().use { sim ->
            val scheduler = TestCoroutineScheduler()
            val sc = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
            val session = createTestViewerSession(http = http, scope = sc)
            try {
                session.connect(login(sim, seedCapability = "http://127.0.0.1/seed"))
                val _ = session.capabilities.awaitState(what = "UpdateScriptTask cap") {
                    it["UpdateScriptTask"] == updateCap
                }
                session.scene.putForTest(SimObject(localId = localId, fullId = taskId))
                sim.packets.clear()

                val res = session.saveTaskScript(
                    taskId = taskId,
                    itemId = itemId,
                    source = "broken lsl",
                )
                assertFalse(res.success)
                assertFalse(res.compiled)
                assertNull(res.newAssetId)

                scheduler.advanceTimeBy(ViewerSession.TASK_INVENTORY_REFRESH_DELAY_MS + 100L)
                scheduler.runCurrent()
                assertEquals(
                    "Failed save must not schedule RequestTaskInventory",
                    0,
                    sim.packets.count { it.first == Msg.RequestTaskInventory },
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun saveTaskScriptAndSaveAgentScriptPopulateSharedCacheKeyForImmediateFetchAssetTextHit() = runBlocking {
        val taskId = UUID.fromString("dddddddd-1111-4222-8333-dddddddddddd")
        val taskScriptItemId = UUID.fromString("dddddddd-2222-4222-8333-dddddddddddd")
        val taskScriptNewAsset = UUID.fromString("dddddddd-3333-4222-8333-dddddddddddd")
        val agentScriptItemId = UUID.fromString("eeeeeeee-1111-4222-8333-eeeeeeeeeeee")
        val agentScriptOldAsset = UUID.fromString("eeeeeeee-2222-4222-8333-eeeeeeeeeeee")
        val agentScriptNewAsset = UUID.fromString("eeeeeeee-3333-4222-8333-eeeeeeeeeeee")
        val scriptsFolderId = UUID.fromString("ffffffff-1111-4222-8333-ffffffffffff")
        val rootFolderId = UUID.fromString("ffffffff-0000-4222-8333-ffffffffffff")

        val updateTaskCap = "http://fake.local/cap/update-script-task"
        val updateAgentCap = "http://fake.local/cap/update-script-agent"
        val viewerAssetCap = "http://fake.local/cap/viewer-asset"
        val fetchDescCap = "http://fake.local/cap/fetch-desc"
        val taskUploaderUrl = "http://fake.local/upload/task-script"
        val agentUploaderUrl = "http://fake.local/upload/agent-script"

        val taskSource = "default { state_entry() { llSay(0, \"Task cached!\"); } }"
        val agentSource = "default { state_entry() { llSay(0, \"Agent cached!\"); } }"
        val viewerAssetGets = AtomicInteger(0)
        val diskCache = DiskByteCache(tempFolder.newFolder("shared_script_cache"), initialMaxBytes = 1024L * 1024L)

        var agentReturnAsset: UUID = agentScriptNewAsset

        val http = stubHttp(
            onGet = { url ->
                if (url.startsWith(viewerAssetCap)) {
                    val _ = viewerAssetGets.incrementAndGet()
                }
                HttpResponse(500, "unexpected network fetch".toByteArray())
            },
            onPost = { url, _ ->
                when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "UpdateScriptTask" to updateTaskCap,
                                "UpdateScriptAgent" to updateAgentCap,
                                "ViewerAsset" to viewerAssetCap,
                                "FetchInventoryDescendents2" to fetchDescCap,
                            ),
                        ).toByteArray(),
                    )

                    fetchDescCap -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to scriptsFolderId,
                                        "items" to listOf(
                                            mapOf(
                                                "item_id" to agentScriptItemId,
                                                "parent_id" to scriptsFolderId,
                                                "name" to "MyAgentScript",
                                                "type" to 10,
                                                "inv_type" to 10,
                                                "asset_id" to agentScriptOldAsset,
                                                "permissions" to mapOf(
                                                    "owner_mask" to 0x7fffffff,
                                                    "base_mask" to 0x7fffffff,
                                                    "group_mask" to 0,
                                                    "everyone_mask" to 0,
                                                    "next_owner_mask" to 0x7fffffff,
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )

                    updateTaskCap -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to taskUploaderUrl, "state" to "upload")).toByteArray(),
                    )

                    taskUploaderUrl -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "complete",
                                "compiled" to true,
                                "errors" to emptyList<String>(),
                                "new_asset" to taskScriptNewAsset,
                            ),
                        ).toByteArray(),
                    )

                    updateAgentCap -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to agentUploaderUrl, "state" to "upload")).toByteArray(),
                    )

                    agentUploaderUrl -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "complete",
                                "compiled" to true,
                                "errors" to emptyList<String>(),
                                "new_asset" to agentReturnAsset,
                            ),
                        ).toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            },
        )

        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(
                http = http,
                scope = sc,
                assetDiskCache = diskCache,
            )
            try {
                val loginRes = login(
                    sim = sim,
                    seedCapability = "http://127.0.0.1/seed",
                    inventoryRootId = rootFolderId.toString(),
                    inventorySkeleton = listOf(
                        InventoryFolder(rootFolderId, Messages.NULL_UUID, "My Inventory", 8, 1),
                        InventoryFolder(scriptsFolderId, rootFolderId, "Scripts", 10, 1),
                    ),
                )
                session.connect(loginRes)
                val _ = session.capabilities.awaitState(what = "script caps ready") {
                    it["UpdateScriptTask"] == updateTaskCap &&
                        it["UpdateScriptAgent"] == updateAgentCap &&
                        it["ViewerAsset"] == viewerAssetCap
                }
                session.fetchInventoryFolder(scriptsFolderId)

                // 1. saveTaskScript writes under lsltext_id_<newAssetId> and fetchAssetText hits disk cache.
                val taskRes = session.saveTaskScript(
                    taskId = taskId,
                    itemId = taskScriptItemId,
                    source = taskSource,
                )
                assertEquals(taskScriptNewAsset, taskRes.newAssetId)
                assertNotNull(diskCache.get("lsltext_id_$taskScriptNewAsset"))
                assertNull(diskCache.get("lsltext_$taskScriptNewAsset"))
                assertEquals(taskSource, session.fetchAssetText(taskScriptNewAsset, 10))
                assertEquals("fetchAssetText after saveTaskScript must make 0 HTTP requests", 0, viewerAssetGets.get())

                // 2. saveAgentScript writes under lsltext_id_<newAssetId> and fetchAssetText hits disk cache.
                val agentRes = session.saveAgentScript(
                    itemId = agentScriptItemId,
                    source = agentSource,
                )
                assertEquals(agentScriptNewAsset, agentRes.newAssetId)
                assertNotNull(diskCache.get("lsltext_id_$agentScriptNewAsset"))
                assertNull(diskCache.get("lsltext_$agentScriptNewAsset"))
                assertEquals(agentSource, session.fetchAssetText(agentScriptNewAsset, 10))
                assertEquals("fetchAssetText after saveAgentScript must make 0 HTTP requests", 0, viewerAssetGets.get())

                // 3. saveAgentScript with NULL_UUID does not cache or overwrite item.assetId.
                agentReturnAsset = Messages.NULL_UUID
                val maskedAgentRes = session.saveAgentScript(
                    itemId = agentScriptItemId,
                    source = "default { state_entry() {} }",
                )
                assertNull("NULL_UUID must be normalized to null in saveAgentScript", maskedAgentRes.newAssetId)
                assertNull(diskCache.get("lsltext_id_${Messages.NULL_UUID}"))
                assertEquals(
                    "Existing inventory item assetId must remain intact when new_asset is NULL_UUID",
                    agentScriptNewAsset,
                    session.inventory.value.findItem(agentScriptItemId)?.assetId,
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun saveScriptPreservesAssetDiskCacheDirGenerationGuard() = runBlocking {
        val taskId = UUID.fromString("12121212-1111-4222-8333-121212121212")
        val itemId = UUID.fromString("12121212-2222-4222-8333-121212121212")
        val newAssetId = UUID.fromString("12121212-3333-4222-8333-121212121212")
        val updateTaskCap = "http://fake.local/cap/update-script-task"
        val uploaderUrl = "http://fake.local/upload/task-script-gen-guard"
        val diskCache = DiskByteCache(tempFolder.newFolder("dir_gen_guard_cache"), initialMaxBytes = 1024L * 1024L)

        val http = stubHttp(
            onPost = { url, _ ->
                when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("UpdateScriptTask" to updateTaskCap)).toByteArray(),
                    )

                    updateTaskCap -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to uploaderUrl, "state" to "upload")).toByteArray(),
                    )

                    uploaderUrl -> {
                        // Simulate a cache clear / grid switch while the upload is in flight.
                        diskCache.clear()
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "state" to "complete",
                                    "compiled" to true,
                                    "errors" to emptyList<String>(),
                                    "new_asset" to newAssetId,
                                ),
                            ).toByteArray(),
                        )
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            },
        )

        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(
                http = http,
                scope = sc,
                assetDiskCache = diskCache,
            )
            try {
                session.connect(login(sim, seedCapability = "http://127.0.0.1/seed"))
                val _ = session.capabilities.awaitState(what = "UpdateScriptTask cap") {
                    it["UpdateScriptTask"] == updateTaskCap
                }

                val res = session.saveTaskScript(
                    taskId = taskId,
                    itemId = itemId,
                    source = "default { state_entry() { llSay(0, \"stale\"); } }",
                )
                assertEquals(newAssetId, res.newAssetId)
                assertNull(
                    "Stale script entry must not be written after assetDiskCache dirGeneration changes",
                    diskCache.get("lsltext_id_$newAssetId"),
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }
}
