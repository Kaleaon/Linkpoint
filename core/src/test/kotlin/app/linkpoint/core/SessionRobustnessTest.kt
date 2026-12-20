package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.ErrorRecoveryManager
import app.linkpoint.core.net.EventQueue
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.ImDialog
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** What the session does when the network misbehaves: silent simulators, kicks, broken capabilities. */
class SessionRobustnessTest {
    private val loopback = byteArrayOf(127, 0, 0, 1)
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun login(
        port: Int,
        agent: UUID,
        seed: String = "",
    ) = LoginResult(
        agentId = agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = port,
        seedCapability = seed,
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // ---- handshakes that never finish -------------------------------------------------------

    @Test fun teleportToASilentSimulatorFailsCleanlyAndKeepsTheOldCircuit() = runBlocking {
        FakeSim("Testville").use { origin ->
            val silent = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            val sc = scope()
            val eventQueue = ScriptedEventQueue()
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            HttpResponse(
                                200,
                                Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                            )
                        }

                        url.endsWith("/eq") -> {
                            eventQueue.pollResponse()
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }
            val s =
                ViewerSession(
                    http,
                    sc,
                    handshakeTimeoutMs = 600,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            s.connect(login(origin.socket.localPort, origin.agent, "http://caps.test/seed"))
            val _ = s.region.awaitState(timeoutMs = 8_000) { it?.name == "Testville" }
            val original = s.currentCircuit

            eventQueue.enqueue(
                mapOf(
                    "message" to "TeleportFinish",
                    "body" to
                        mapOf(
                            "Info" to
                                listOf(
                                    mapOf(
                                        "SimIP" to loopback,
                                        "SimPort" to silent.localPort,
                                        "SeedCapability" to "",
                                    ),
                                ),
                        ),
                ),
            )
            val err = notices.awaitStateValue(timeoutMs = 8_000) { it.filterIsInstance<ViewerNotice.Error>().firstOrNull() }
            assertTrue(err.text, err.text.startsWith("Teleport failed:") && err.text.contains("handshake"))

            assertEquals(ConnectionState.CONNECTED, s.state.value)
            assertSame("the old circuit is restored", original, s.currentCircuit)
            assertEquals("Testville", s.region.value?.name)
            // The silent socket did receive our attempt (so we really tried), and the old simulator still hears us.
            // Other circuit traffic (e.g. RetrieveInstantMessages) can reach the
            // silent socket first, so drain datagrams until UseCircuitCode shows.
            silent.soTimeout = 500
            val seen = mutableListOf<Int>()
            val deadline = System.nanoTime() + 8_000_000_000L
            while (Msg.UseCircuitCode !in seen && System.nanoTime() < deadline) {
                val got = DatagramPacket(ByteArray(2048), 2048)
                try {
                    silent.receive(got)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                }
                seen += PacketCodec.decode(got.data, got.length).messageId
            }
            assertTrue("UseCircuitCode among $seen", Msg.UseCircuitCode in seen)
            s.sendChat("still here")
            val _ = origin.awaitChat(timeoutMs = 8_000) { it == "still here" }
            s.logout()
            silent.close()
            sc.cancel()
        }
    }

    @Test fun connectFailsWhenTheSimulatorNeverAnswersAndCanBeRetried() = runBlocking {
        val silent = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val sc = scope()
        val s =
            ViewerSession(
                noHttp,
                sc,
                handshakeTimeoutMs = 400,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
        assertThrows(
            java.io.IOException::class.java,
        ) { runBlocking { s.connect(login(silent.localPort, UUID.randomUUID())) } }
        assertEquals(ConnectionState.DISCONNECTED, s.state.value)
        assertNull(s.currentCircuit)

        FakeSim().use { sim ->
            val agentLogin = login(sim.socket.localPort, sim.agent)
            s.connect(agentLogin)
            assertEquals(ConnectionState.CONNECTED, s.state.value)
            s.logout()
        }
        silent.close()
        sc.cancel()
    }

    @Test fun connectingTwiceIsRejected() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim.socket.localPort, sim.agent))
            assertThrows(
                IllegalStateException::class.java,
            ) { runBlocking { s.connect(login(sim.socket.localPort, sim.agent)) } }
            assertEquals(ConnectionState.CONNECTED, s.state.value)
            s.logout()
            sc.cancel()
        }
    }

    // ---- the simulator goes away -------------------------------------------------------------

    @Test fun kickUserDisconnectsWithTheReason() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val notices = s.notices.recordIn(sc)
            s.connect(login(sim.socket.localPort, sim.agent))
            sim.inject(
                Outgoing(
                    Msg.KickUser,
                    WireWriter()
                        .bytes(
                            ByteArray(6),
                        ).uuid(sim.agent)
                        .uuid(UUID.randomUUID())
                        .str2("Logged in elsewhere")
                        .toByteArray(),
                    true,
                ),
            )
            val d = notices.awaitStateValue(timeoutMs = 8_000) { it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull() }
            assertEquals("Logged in elsewhere", d.reason)
            val _ = s.state.awaitState(timeoutMs = 8_000) { it == ConnectionState.DISCONNECTED }
            assertNull(s.currentCircuit)
            sc.cancel()
        }
    }

    @Test fun watchdogDisconnectsWhenTheSimulatorGoesSilent() = runBlocking {
        val sim = FakeSim()
        val sc = scope()
        val s =
            ViewerSession(
                noHttp,
                sc,
                silenceTimeoutMs = 500,
                watchdogIntervalMs = 100,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
        val notices = s.notices.recordIn(sc)
        s.connect(login(sim.socket.localPort, sim.agent))
        sim.close() // the simulator vanishes without a goodbye
        val d = notices.awaitStateValue(timeoutMs = 8_000) { it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull() }
        assertTrue(d.reason, d.reason.contains("stopped responding"))
        // The notice is emitted before teardown() flips the state, so wait
        // for the flip instead of asserting it in the same instant.
        val _ = s.state.awaitState(timeoutMs = 8_000) { it == ConnectionState.DISCONNECTED }
        sc.cancel()
    }

    @Test fun logoutWhileDisconnectedDoesNothing() = runBlocking {
        val s = ViewerSession(noHttp, scope(), endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        s.logout()
        assertEquals(ConnectionState.DISCONNECTED, s.state.value)
    }

    // ---- capabilities ------------------------------------------------------------------------

    @Test fun aBrokenSeedCapabilityIsReportedButChatKeepsWorking() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s =
                ViewerSession(
                    FakeHttp {
                            _,
                            _,
                        ->
                        HttpResponse(500, ByteArray(0))
                    },
                    sc,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val err = notices.awaitStateValue(timeoutMs = 8_000) { it.filterIsInstance<ViewerNotice.Error>().firstOrNull() }
            assertTrue(err.text, err.text.contains("capabilities"))
            assertEquals(ConnectionState.CONNECTED, s.state.value)
            s.sendChat("ping")
            val _ = sim.awaitChat(timeoutMs = 8_000) { it == "ping" }
            s.logout()
            sc.cancel()
        }
    }

    @Test fun malformedInventoryRecordsAreSkippedNotFatal() = runBlocking {
        // 2.0.36 fatal (fingerprint 5f65089e…): one inventory item without an ID threw
        // IOException out of the whole folder fetch. Bad records are dropped; good ones land.
        FakeSim().use { sim ->
            val sc = scope()
            val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
            val goodItemId = UUID.fromString("10000000-0000-4000-8000-000000000001")
            val goodChildId = UUID.fromString("00000000-0000-4000-8000-0000000000aa")
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            HttpResponse(
                                200,
                                Llsd
                                    .toXml(
                                        mapOf("FetchInventoryDescendents2" to "http://caps.test/inv"),
                                    ).toByteArray(),
                            )
                        }

                        url.endsWith("/inv") -> {
                            HttpResponse(
                                200,
                                Llsd
                                    .toXml(
                                        mapOf(
                                            "folders" to
                                                listOf(
                                                    mapOf(
                                                        "folder_id" to rootId,
                                                        "categories" to
                                                            listOf(
                                                                mapOf(
                                                                    "category_id" to goodChildId,
                                                                    "parent_id" to rootId,
                                                                    "name" to "Good Folder",
                                                                ),
                                                                mapOf(
                                                                    "parent_id" to rootId,
                                                                    "name" to "No ID Folder",
                                                                ),
                                                            ),
                                                        "items" to
                                                            listOf(
                                                                mapOf(
                                                                    "item_id" to goodItemId,
                                                                    "parent_id" to rootId,
                                                                    "name" to "Good Item",
                                                                    "type" to "notecard",
                                                                    "inv_type" to "notecard",
                                                                ),
                                                                mapOf(
                                                                    "parent_id" to rootId,
                                                                    "name" to "No ID Item",
                                                                    "type" to "notecard",
                                                                ),
                                                                mapOf(
                                                                    "item_id" to UUID.randomUUID(),
                                                                    "parent_id" to UUID.randomUUID(),
                                                                    "name" to "Wrong Parent Item",
                                                                    "type" to "notecard",
                                                                ),
                                                            ),
                                                    ),
                                                    mapOf(
                                                        "categories" to emptyList<Any>(),
                                                        "items" to emptyList<Any>(),
                                                    ),
                                                ),
                                        ),
                                    ).toByteArray(),
                            )
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }
            val recovery = ErrorRecoveryManager(BasicNetworkMonitor(initialOnline = true), sc)
            val s =
                ViewerSession(
                    http,
                    sc,
                    errorRecoveryManager = recovery,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val _ = s.capabilities.awaitStateValue(timeoutMs = 8_000) { it["FetchInventoryDescendents2"] }
            s.fetchInventoryFolder(rootId) // must not throw
            val items =
                s.inventory.value.items[rootId]
                    .orEmpty()
            assertEquals(listOf("Good Item"), items.map { it.name })
            assertEquals(goodItemId, items.single().id)
            assertEquals(
                "Good Folder",
                s.inventory.value.folders[goodChildId]
                    ?.name,
            )
            assertTrue(rootId in s.inventory.value.loaded)
            assertTrue(
                recovery.telemetryLogs.value.any { it.code == "INVENTORY_RECORD_SKIPPED" },
            )
            s.logout()
            sc.cancel()
        }
    }

    @Test fun inventoryFetchAcceptsStringUuidsAlternateKeysAndSkipsNilIds() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
            val stringChildId = UUID.fromString("00000000-0000-4000-8000-0000000000ab")
            val altItemId = UUID.fromString("10000000-0000-4000-8000-000000000002")
            val assetUuid = UUID.fromString("20000000-0000-4000-8000-000000000002")
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            HttpResponse(
                                200,
                                Llsd
                                    .toXml(
                                        mapOf("FetchInventoryDescendents2" to "http://caps.test/inv"),
                                    ).toByteArray(),
                            )
                        }

                        url.endsWith("/inv") -> {
                            HttpResponse(
                                200,
                                Llsd
                                    .toXml(
                                        mapOf(
                                            "folders" to
                                                listOf(
                                                    mapOf(
                                                        // String-encoded category_id fallback for outer folder
                                                        "category_id" to rootId.toString(),
                                                        "categories" to
                                                            listOf(
                                                                mapOf(
                                                                    "folder_id" to stringChildId.toString(),
                                                                    "parent_id" to rootId.toString(),
                                                                    "name" to "String Key Folder",
                                                                ),
                                                                mapOf(
                                                                    "category_id" to Llsd.NIL_UUID,
                                                                    "parent_id" to rootId,
                                                                    "name" to "Nil ID Folder",
                                                                ),
                                                            ),
                                                        "items" to
                                                            listOf(
                                                                mapOf(
                                                                    "id" to altItemId.toString(),
                                                                    "parent_id" to rootId.toString(),
                                                                    "name" to "Alt Key Item",
                                                                    "type" to "notecard",
                                                                    "inv_type" to "notecard",
                                                                    "linked_id" to Llsd.NIL_UUID,
                                                                    "asset_id" to assetUuid.toString(),
                                                                ),
                                                                mapOf(
                                                                    "item_id" to Llsd.NIL_UUID,
                                                                    "parent_id" to rootId,
                                                                    "name" to "Nil ID Item",
                                                                    "type" to "notecard",
                                                                ),
                                                            ),
                                                    ),
                                                ),
                                        ),
                                    ).toByteArray(),
                            )
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }
            val recovery = ErrorRecoveryManager(BasicNetworkMonitor(initialOnline = true), sc)
            val s =
                ViewerSession(
                    http,
                    sc,
                    errorRecoveryManager = recovery,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val _ = s.capabilities.awaitStateValue(timeoutMs = 8_000) { it["FetchInventoryDescendents2"] }
            s.fetchInventoryFolder(rootId)
            val items =
                s.inventory.value.items[rootId]
                    .orEmpty()
            assertEquals(listOf("Alt Key Item"), items.map { it.name })
            assertEquals(altItemId, items.single().id)
            assertEquals(assetUuid, items.single().assetId)
            assertEquals(
                "String Key Folder",
                s.inventory.value.folders[stringChildId]
                    ?.name,
            )
            assertTrue(Llsd.NIL_UUID !in s.inventory.value.folders)
            assertTrue(recovery.telemetryLogs.value.any { it.code == "INVENTORY_RECORD_SKIPPED" })
            s.logout()
            sc.cancel()
        }
    }

    @Test fun inventoryFetchHandlesBenignRecordShapesWithoutSkipAlarm() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
            val childFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000b1")
            val validItemId = UUID.fromString("10000000-0000-4000-8000-0000000000b1")
            val otherFolderItemId = UUID.fromString("10000000-0000-4000-8000-0000000000b2")
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            HttpResponse(
                                200,
                                Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://caps.test/inv")).toByteArray(),
                            )
                        }

                        url.endsWith("/inv") -> {
                            HttpResponse(
                                200,
                                Llsd.toXml(
                                    mapOf(
                                        "folders" to listOf(
                                            // Benign empty nil-UUID folder placeholder
                                            mapOf(
                                                "folder_id" to Llsd.NIL_UUID,
                                                "categories" to emptyList<Any>(),
                                                "items" to emptyList<Any>(),
                                            ),
                                            mapOf(
                                                "folder_id" to rootId,
                                                "categories" to listOf(
                                                    // Benign self-echo of the fetched root folder
                                                    mapOf(
                                                        "category_id" to rootId,
                                                        "parent_id" to Llsd.NIL_UUID,
                                                        "name" to "My Inventory",
                                                    ),
                                                    // Benign empty nil-UUID category placeholder
                                                    mapOf(
                                                        "category_id" to Llsd.NIL_UUID,
                                                        "parent_id" to rootId,
                                                        "name" to "",
                                                    ),
                                                    // Real child folder
                                                    mapOf(
                                                        "category_id" to childFolderId,
                                                        "parent_id" to rootId,
                                                        "name" to "Real Child",
                                                    ),
                                                ),
                                                "items" to listOf(
                                                    // Benign empty nil-UUID item placeholder
                                                    mapOf(
                                                        "item_id" to Llsd.NIL_UUID,
                                                        "parent_id" to rootId,
                                                        "name" to "",
                                                    ),
                                                    // Real item
                                                    mapOf(
                                                        "item_id" to validItemId,
                                                        "parent_id" to rootId,
                                                        "name" to "Valid Item",
                                                        "type" to "notecard",
                                                        "inv_type" to "notecard",
                                                    ),
                                                ),
                                            ),
                                            mapOf(
                                                "folder_id" to childFolderId,
                                                "categories" to listOf(
                                                    // Benign root folder record with zero parent UUID
                                                    mapOf(
                                                        "category_id" to rootId,
                                                        "parent_id" to Llsd.NIL_UUID,
                                                        "name" to "My Inventory",
                                                    ),
                                                ),
                                                "items" to listOf(
                                                    // Benign cross-folder item whose parent is another known folder in the batch
                                                    mapOf(
                                                        "item_id" to otherFolderItemId,
                                                        "parent_id" to rootId,
                                                        "name" to "Belongs To Root",
                                                        "type" to "notecard",
                                                    ),
                                                ),
                                            ),
                                        ),
                                    ),
                                ).toByteArray(),
                            )
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }
            val recovery = ErrorRecoveryManager(BasicNetworkMonitor(initialOnline = true), sc)
            val s = ViewerSession(
                http,
                sc,
                errorRecoveryManager = recovery,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            s.connect(
                login(sim.socket.localPort, sim.agent, "http://caps.test/seed").copy(
                    inventoryRootId = rootId.toString(),
                    inventorySkeleton = listOf(
                        app.linkpoint.core.model.InventoryFolder(
                            id = rootId,
                            parentId = null,
                            name = "My Inventory",
                            typeDefault = 8,
                            version = 1,
                        ),
                    ),
                ),
            )
            val _ = s.capabilities.awaitStateValue(timeoutMs = 8_000) { it["FetchInventoryDescendents2"] }
            val beforeFolderCount = s.inventory.value.folders.size
            s.fetchInventoryFolders(listOf(rootId, childFolderId))

            val inv = s.inventory.value
            assertEquals(beforeFolderCount + 1, inv.folders.size)
            assertEquals(rootId, inv.folders[childFolderId]?.parentId)
            assertEquals(null, inv.folders[rootId]?.parentId)
            assertEquals(1, inv.items.values.sumOf { it.size })
            assertEquals(listOf("Valid Item"), inv.items[rootId].orEmpty().map { it.name })
            assertTrue(inv.items[childFolderId].orEmpty().isEmpty())
            assertTrue(
                "Benign record shapes must not emit INVENTORY_RECORD_SKIPPED",
                recovery.telemetryLogs.value.none { it.code == "INVENTORY_RECORD_SKIPPED" },
            )
            assertTrue(
                "Benign-only batch must not emit INVENTORY_RECORD_REPAIRED",
                recovery.telemetryLogs.value.none { it.code == "INVENTORY_RECORD_REPAIRED" },
            )
            s.logout()
            sc.cancel()
        }
    }

    @Test fun inventoryFetchRepairsNilAndStaleParentRecordsWithoutDropping() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
            val knownSiblingId = UUID.fromString("00000000-0000-4000-8000-0000000000c0")
            val nilParentFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000c1")
            val selfParentFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000c2")
            val unknownParentFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000c3")
            val nestedKnownParentFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000c4")
            val nilParentItemId = UUID.fromString("10000000-0000-4000-8000-0000000000c1")
            val unknownParentUuid = UUID.fromString("99999999-0000-4000-8000-000000000099")
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            HttpResponse(
                                200,
                                Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://caps.test/inv")).toByteArray(),
                            )
                        }

                        url.endsWith("/inv") -> {
                            HttpResponse(
                                200,
                                Llsd.toXml(
                                    mapOf(
                                        "folders" to listOf(
                                            mapOf(
                                                "folder_id" to knownSiblingId,
                                                "categories" to emptyList<Any>(),
                                                "items" to emptyList<Any>(),
                                            ),
                                            mapOf(
                                                "folder_id" to rootId,
                                                "categories" to listOf(
                                                    mapOf(
                                                        "category_id" to nilParentFolderId,
                                                        "parent_id" to Llsd.NIL_UUID,
                                                        "name" to "Nil Parent Folder",
                                                    ),
                                                    mapOf(
                                                        "category_id" to selfParentFolderId,
                                                        "parent_id" to selfParentFolderId,
                                                        "name" to "Self Parent Folder",
                                                    ),
                                                    mapOf(
                                                        "category_id" to unknownParentFolderId,
                                                        "parent_id" to unknownParentUuid,
                                                        "name" to "Orphan Parent Folder",
                                                    ),
                                                    mapOf(
                                                        "category_id" to nestedKnownParentFolderId,
                                                        "parent_id" to knownSiblingId,
                                                        "name" to "Known Other Parent Folder",
                                                    ),
                                                ),
                                                "items" to listOf(
                                                    mapOf(
                                                        "item_id" to nilParentItemId,
                                                        "parent_id" to Llsd.NIL_UUID,
                                                        "name" to "Nil Parent Item",
                                                        "type" to "notecard",
                                                        "inv_type" to "notecard",
                                                    ),
                                                ),
                                            ),
                                        ),
                                    ),
                                ).toByteArray(),
                            )
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }
            val recovery = ErrorRecoveryManager(BasicNetworkMonitor(initialOnline = true), sc)
            val s = ViewerSession(
                http,
                sc,
                errorRecoveryManager = recovery,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val _ = s.capabilities.awaitStateValue(timeoutMs = 8_000) { it["FetchInventoryDescendents2"] }
            val beforeFolderCount = s.inventory.value.folders.size
            s.fetchInventoryFolders(listOf(rootId, knownSiblingId))

            val inv = s.inventory.value
            assertEquals(beforeFolderCount + 4, inv.folders.size)
            assertEquals(rootId, inv.folders[nilParentFolderId]?.parentId)
            assertEquals(rootId, inv.folders[selfParentFolderId]?.parentId)
            assertEquals(rootId, inv.folders[unknownParentFolderId]?.parentId)
            assertEquals(knownSiblingId, inv.folders[nestedKnownParentFolderId]?.parentId)
            assertEquals(1, inv.items.values.sumOf { it.size })
            val repairedItem = inv.items[rootId].orEmpty().single()
            assertEquals(nilParentItemId, repairedItem.id)
            assertEquals(rootId, repairedItem.parentId)

            assertTrue(recovery.telemetryLogs.value.none { it.code == "INVENTORY_RECORD_SKIPPED" })
            val repairedLog = recovery.telemetryLogs.value.firstOrNull { it.code == "INVENTORY_RECORD_REPAIRED" }
            assertNotNull("Expected INVENTORY_RECORD_REPAIRED telemetry entry", repairedLog)
            val details = repairedLog!!.details.orEmpty()
            assertEquals("0", details["dropped_total"])
            assertEquals("5", details["repaired_total"])
            assertEquals("1", details["repaired.category_nil_parent_reparented"])
            assertEquals("1", details["repaired.category_self_parent_reparented"])
            assertEquals("1", details["repaired.category_known_parent_preserved"])
            assertEquals("1", details["repaired.category_unknown_parent_reparented"])
            assertEquals("1", details["repaired.item_nil_parent_reparented"])
            val uuidRegex = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
            assertFalse("Telemetry message must not contain UUIDs: ${repairedLog.message}", uuidRegex.containsMatchIn(repairedLog.message))
            assertTrue(
                "Telemetry details must not contain UUIDs",
                details.values.none { uuidRegex.containsMatchIn(it) },
            )
            s.logout()
            sc.cancel()
        }
    }

    @Test fun inventoryFetchTelemetryBreaksDownDroppedRepairedAndBenignWithoutIds() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
            val repairedFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000d1")
            val repairedItemId = UUID.fromString("10000000-0000-4000-8000-0000000000d1")
            val wrongParentItemId = UUID.fromString("10000000-0000-4000-8000-0000000000d2")
            val unknownParentId = UUID.fromString("88888888-0000-4000-8000-000000000088")
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            HttpResponse(
                                200,
                                Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://caps.test/inv")).toByteArray(),
                            )
                        }

                        url.endsWith("/inv") -> {
                            HttpResponse(
                                200,
                                Llsd.toXml(
                                    mapOf(
                                        "folders" to listOf(
                                            // Dropped: non-map folder
                                            "not-a-folder-map",
                                            // Dropped: missing folder_id
                                            mapOf("categories" to emptyList<Any>(), "items" to emptyList<Any>()),
                                            // Dropped: nil folder_id with non-empty child payload
                                            mapOf(
                                                "folder_id" to Llsd.NIL_UUID,
                                                "items" to listOf(mapOf("item_id" to UUID.randomUUID(), "name" to "Lost")),
                                            ),
                                            mapOf(
                                                "folder_id" to rootId,
                                                "categories" to listOf(
                                                    // Benign: self-echo + empty nil placeholder
                                                    mapOf("category_id" to rootId, "parent_id" to Llsd.NIL_UUID, "name" to "Root"),
                                                    mapOf("category_id" to Llsd.NIL_UUID, "parent_id" to rootId, "name" to ""),
                                                    // Repaired: nil parent
                                                    mapOf("category_id" to repairedFolderId, "parent_id" to Llsd.NIL_UUID, "name" to "Repaired Folder"),
                                                    // Dropped: non-map, missing id, named nil id
                                                    42,
                                                    mapOf("parent_id" to rootId, "name" to "Missing Id Folder"),
                                                    mapOf("category_id" to Llsd.NIL_UUID, "parent_id" to rootId, "name" to "Named Nil Folder"),
                                                ),
                                                "items" to listOf(
                                                    // Benign: empty nil placeholder
                                                    mapOf("item_id" to Llsd.NIL_UUID, "parent_id" to rootId, "name" to ""),
                                                    // Repaired: nil parent
                                                    mapOf(
                                                        "item_id" to repairedItemId,
                                                        "parent_id" to Llsd.NIL_UUID,
                                                        "name" to "Repaired Item",
                                                        "type" to "notecard",
                                                    ),
                                                    // Dropped: non-map, missing id, named nil id, unknown parent mismatch
                                                    "not-an-item-map",
                                                    mapOf("parent_id" to rootId, "name" to "Missing Id Item", "type" to "notecard"),
                                                    mapOf("item_id" to Llsd.NIL_UUID, "parent_id" to rootId, "name" to "Named Nil Item", "type" to "notecard"),
                                                    mapOf(
                                                        "item_id" to wrongParentItemId,
                                                        "parent_id" to unknownParentId,
                                                        "name" to "Unknown Parent Item",
                                                        "type" to "notecard",
                                                    ),
                                                ),
                                            ),
                                        ),
                                    ),
                                ).toByteArray(),
                            )
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }
            val recovery = ErrorRecoveryManager(BasicNetworkMonitor(initialOnline = true), sc)
            val s = ViewerSession(
                http,
                sc,
                errorRecoveryManager = recovery,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val _ = s.capabilities.awaitStateValue(timeoutMs = 8_000) { it["FetchInventoryDescendents2"] }
            val beforeFolderCount = s.inventory.value.folders.size
            s.fetchInventoryFolder(rootId)

            val inv = s.inventory.value
            assertEquals(beforeFolderCount + 1, inv.folders.size)
            assertEquals("Repaired Folder", inv.folders[repairedFolderId]?.name)
            assertEquals(rootId, inv.folders[repairedFolderId]?.parentId)
            assertEquals(1, inv.items.values.sumOf { it.size })
            assertEquals(listOf("Repaired Item"), inv.items[rootId].orEmpty().map { it.name })

            val skipLog = recovery.telemetryLogs.value.firstOrNull { it.code == "INVENTORY_RECORD_SKIPPED" }
            assertNotNull("Expected INVENTORY_RECORD_SKIPPED telemetry entry", skipLog)
            val details = skipLog!!.details.orEmpty()
            assertEquals("10", details["dropped_total"])
            assertEquals("2", details["repaired_total"])
            assertEquals("3", details["benign_total"])
            assertEquals("1", details["dropped.folder_not_map"])
            assertEquals("1", details["dropped.folder_missing_id"])
            assertEquals("1", details["dropped.folder_nil_id"])
            assertEquals("1", details["dropped.category_not_map"])
            assertEquals("1", details["dropped.category_missing_id"])
            assertEquals("1", details["dropped.category_nil_id"])
            assertEquals("1", details["dropped.item_not_map"])
            assertEquals("1", details["dropped.item_missing_id"])
            assertEquals("1", details["dropped.item_nil_id"])
            assertEquals("1", details["dropped.item_parent_mismatch"])
            assertEquals("1", details["repaired.category_nil_parent_reparented"])
            assertEquals("1", details["repaired.item_nil_parent_reparented"])
            assertEquals("1", details["benign.category_self_echo"])
            assertEquals("1", details["benign.category_nil_placeholder"])
            assertEquals("1", details["benign.item_nil_placeholder"])
            assertTrue(skipLog.message.contains("dropped:"))
            assertTrue(skipLog.message.contains("repaired: 2"))
            assertTrue(skipLog.message.contains("benign: 3"))
            val uuidRegex = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
            assertFalse("Telemetry message must not contain UUIDs: ${skipLog.message}", uuidRegex.containsMatchIn(skipLog.message))
            assertTrue(
                "Telemetry details must not contain UUIDs",
                details.values.none { uuidRegex.containsMatchIn(it) },
            )
            s.logout()
            sc.cancel()
        }
    }

    @Test fun inventoryFetchWrapsMalformedXmlAsIoException() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            HttpResponse(
                                200,
                                Llsd
                                    .toXml(
                                        mapOf("FetchInventoryDescendents2" to "http://caps.test/inv"),
                                    ).toByteArray(),
                            )
                        }

                        url.endsWith("/inv") -> {
                            HttpResponse(200, "<html><body>Bad Gateway</body></html>".toByteArray())
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }
            val s = ViewerSession(http, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val _ = s.capabilities.awaitStateValue(timeoutMs = 8_000) { it["FetchInventoryDescendents2"] }
            var caught: Throwable? = null
            try {
                s.fetchInventoryFolder(rootId)
            } catch (t: Throwable) {
                caught = t
            }
            assertTrue("Expected IOException, got $caught", caught is java.io.IOException)
            assertTrue(
                "Expected invalid response message, got ${caught?.message}",
                caught?.message?.contains("invalid response") == true,
            )
            s.logout()
            sc.cancel()
        }
    }

    @Test fun aGoneEventQueueDisconnectsAndTearsDownAfterMaxRefreshes() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val seedFetches =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val http =
                FakeHttp { url, _ ->
                    if (url.endsWith("/seed")) {
                        seedFetches.incrementAndGet()
                        HttpResponse(200, Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray())
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }
            val s =
                ViewerSession(
                    http,
                    sc,
                    eventQueueBaseBackoffMs = 5L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val disconnected =
                notices.awaitStateValue(timeoutMs = 8_000) { it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull() }
            assertTrue(
                disconnected.reason,
                disconnected.reason.contains("404") || disconnected.reason.contains("event queue"),
            )
            val _ = s.state.awaitState(timeoutMs = 8_000) { it == ConnectionState.DISCONNECTED }
            assertEquals(4, seedFetches.get())
            assertTrue("capabilities must be cleared on 404 teardown", s.capabilities.value.isEmpty())
            assertNull("circuit must be torn down on 404 exhaustion", s.currentCircuit)
            sc.cancel()
        }
    }

    @Test fun aGoneSeedCapabilityDisconnectsForReloginWithoutABugReport() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val seedFetches =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val http =
                FakeHttp { url, _ ->
                    if (url.endsWith("/seed")) seedFetches.incrementAndGet()
                    HttpResponse(404, ByteArray(0)) // the whole cap set is gone server-side
                }
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http,
                    sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    eventQueueBaseBackoffMs = 5L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val d = notices.awaitStateValue(timeoutMs = 8_000) { it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull() }
            assertTrue(d.reason, d.reason.contains("capabilities expired"))
            val _ = s.state.awaitState(timeoutMs = 8_000) { it == ConnectionState.DISCONNECTED }
            // Initial fetch + bounded re-probes, not an endless retry of a dead URL.
            assertEquals(5, seedFetches.get())
            assertTrue(s.capabilities.value.isEmpty())
            assertNull("seed-gone must not raise the active-error/bug-report path", recovery.activeError.value)
            val errorNotices = notices.value.filterIsInstance<ViewerNotice.Error>()
            assertTrue(
                "seed-gone probing must only emit transientRecovery notices, got: $errorNotices",
                errorNotices.all { it.transientRecovery },
            )
            sc.cancel()
        }
    }

    @Test fun transientSeed404RecoveringOnSecondProbeKeepsSessionAndMarksNoticeTransient() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val seedFetches =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            if (seedFetches.incrementAndGet() == 1) {
                                HttpResponse(404, ByteArray(0))
                            } else {
                                HttpResponse(
                                    200,
                                    Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                                )
                            }
                        }

                        url.endsWith("/eq") -> {
                            awaitCancellation()
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http,
                    sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    eventQueueBaseBackoffMs = 5L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
                val eqUrl = s.capabilities.awaitStateValue(timeoutMs = 8_000) { it["EventQueueGet"] }
                assertEquals("http://caps.test/eq", eqUrl)
                assertEquals(2, seedFetches.get())
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertNull("recovered seed probe must not raise activeError", recovery.activeError.value)
                val errorNotices = notices.value.filterIsInstance<ViewerNotice.Error>()
                assertTrue(
                    "transient seed probe recovery must not emit reportable ViewerNotice.Error: $errorNotices",
                    errorNotices.all { it.transientRecovery },
                )
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test fun consumedSingleUseSeedReturning404DoesNotReProbeOrEmitProbeLoop() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val seedFetches =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            if (seedFetches.incrementAndGet() == 1) {
                                HttpResponse(
                                    200,
                                    Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                                )
                            } else {
                                // Second Life Agni: single-use seed returns 404 after consumption.
                                HttpResponse(404, ByteArray(0))
                            }
                        }

                        url.endsWith("/eq") -> {
                            HttpResponse(404, ByteArray(0))
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http,
                    sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    eventQueueBaseBackoffMs = 5L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val disconnected =
                notices.awaitStateValue(timeoutMs = 8_000) { it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull() }
            assertTrue(disconnected.reason, disconnected.reason.contains("capabilities expired"))
            val _ = s.state.awaitState(timeoutMs = 8_000) { it == ConnectionState.DISCONNECTED }
            assertEquals("Consumed single-use seed must not be re-probed after 404", 2, seedFetches.get())
            assertTrue(
                "Consumed single-use seed 404 must not enter seedGoneProbes loop",
                recovery.telemetryLogs.value.none { it.message.contains("Seed capability is gone (probe") },
            )
            assertTrue(
                "Consumed single-use seed disconnect must not emit ViewerNotice.Error",
                notices.value.none { it is ViewerNotice.Error },
            )
            assertNull("Consumed single-use seed disconnect must not raise activeError", recovery.activeError.value)
            sc.cancel()
        }
    }

    @Test fun aGoneExtEnvironmentIsFetchedOnceAndKeepsTheSession() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val envFetches =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            HttpResponse(
                                200,
                                Llsd
                                    .toXml(
                                        mapOf(
                                            "EventQueueGet" to "http://caps.test/eq",
                                            "ExtEnvironment" to "http://caps.test/env",
                                        ),
                                    ).toByteArray(),
                            )
                        }

                        url.endsWith("/env") -> {
                            envFetches.incrementAndGet()
                            HttpResponse(404, ByteArray(0))
                        }

                        url.endsWith("/eq") -> {
                            awaitCancellation()
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http,
                    sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    eventQueueBaseBackoffMs = 5L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val _ =
                recovery.telemetryLogs.awaitStateValue(timeoutMs = 8_000) {
                    it.firstOrNull { entry -> entry.code == "ENV_FETCH_GONE" }
                }
            delay(300)
            assertEquals("a dead ExtEnvironment URL is not retried", 1, envFetches.get())
            assertEquals(ConnectionState.CONNECTED, s.state.value)
            assertNull(recovery.activeError.value)
            s.logout()
            sc.cancel()
        }
    }

    @Test fun malformedGenericStreamingMessageDoesNotBreakSubsequentPacketDelivery() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim.socket.localPort, sim.agent))
            sim.inject(
                Outgoing(
                    Msg.GenericStreamingMessage,
                    WireWriter().u16(0x4175).bin2("{'a':u123}".toByteArray()).toByteArray(),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ChatFromSimulator,
                    WireWriter()
                        .str1("Someone")
                        .uuid(UUID.randomUUID())
                        .uuid(UUID.randomUUID())
                        .u8(1)
                        .u8(1)
                        .u8(1)
                        .vec3(0f, 0f, 0f)
                        .str2("marker-after")
                        .toByteArray(),
                    true,
                ),
            )
            val msg = s.chat.awaitStateValue(timeoutMs = 8_000) { it.firstOrNull { line -> line.text == "marker-after" } }
            assertEquals("marker-after", msg.text)
            s.logout()
            sc.cancel()
        }
    }

    @Test fun eventQueueEchoesTheLastEventIdAsAck() = runBlocking {
        val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
        val sc = scope()
        val calls =
            java.util.concurrent.atomic
                .AtomicInteger()
        val http =
            FakeHttp { _, body ->
                bodies += body
                when (calls.incrementAndGet()) {
                    1 -> {
                        HttpResponse(
                            200,
                            Llsd
                                .toXml(
                                    mapOf(
                                        "id" to 41,
                                        "events" to listOf(mapOf("message" to "Hello", "body" to mapOf("k" to 1))),
                                    ),
                                ).toByteArray(),
                        )
                    }

                    2 -> {
                        HttpResponse(200, Llsd.toXml(mapOf("id" to 42, "events" to emptyList<Any>())).toByteArray())
                    }

                    else -> {
                        HttpResponse(404, ByteArray(0))
                    }
                }
            }
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        var gone: String? = null
        EventQueue(http, "http://caps.test/eq").run(sc, { seen += it.message }, { gone = it })
        assertEquals(listOf("Hello"), seen.toList())
        assertEquals(3, bodies.size)
        assertFalse(bodies[0].contains("<integer>")) // first poll: no ack yet (undef)
        assertTrue(bodies[1].contains("<integer>41</integer>"))
        assertTrue(bodies[2].contains("<integer>42</integer>"))
        assertNotNull(gone)
        sc.cancel()
    }

    // ---- what the viewer sends ---------------------------------------------------------------

    @Test fun movementShowsUpInAgentUpdateControlFlags() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim.socket.localPort, sim.agent))

            fun flags(b: ByteArray) = ByteBuffer
                .wrap(b)
                .order(ByteOrder.LITTLE_ENDIAN)
                .getInt(109)
                .toLong() and 0xFFFFFFFFL
            s.setMovement(forward = 1, strafe = 0)
            val fwdWalk =
                sim.awaitState(timeoutMs = 8_000) {
                    sim.agentUpdates.lastOrNull()?.takeIf { flags(it) and AgentControl.AT_POS != 0L }
                }
            assertTrue(
                "Normal forward walk should not force FAST_AT",
                flags(fwdWalk) and AgentControl.FAST_AT == 0L,
            )
            assertTrue(
                "Forward walk should not set NUDGE_AT_POS",
                flags(fwdWalk) and AgentControl.NUDGE_AT_POS == 0L,
            )

            // Regression: pressing backward must send AT_NEG and NEVER NUDGE_AT_POS (0x80000) or AT_POS, even when running.
            s.setMovement(forward = -1, strafe = 0, fast = false)
            val backWalk =
                sim.awaitState(timeoutMs = 8_000) {
                    sim.agentUpdates.lastOrNull()?.takeIf { flags(it) and AgentControl.AT_NEG != 0L }
                }
            assertTrue(flags(backWalk) and AgentControl.AT_POS == 0L)
            assertTrue(flags(backWalk) and AgentControl.NUDGE_AT_POS == 0L)
            assertTrue(flags(backWalk) and AgentControl.FAST_AT == 0L)

            s.setMovement(forward = -1, strafe = 0, fast = true)
            val backRun =
                sim.awaitState(timeoutMs = 8_000) {
                    sim.agentUpdates.lastOrNull()?.takeIf {
                        (flags(it) and AgentControl.AT_NEG != 0L) && (flags(it) and AgentControl.FAST_AT != 0L)
                    }
                }
            assertTrue("Backward run must not set AT_POS", flags(backRun) and AgentControl.AT_POS == 0L)
            assertTrue(
                "Backward run must not set NUDGE_AT_POS (0x80000)",
                flags(backRun) and AgentControl.NUDGE_AT_POS == 0L,
            )

            s.setMovement(forward = 0, strafe = -1, up = 1, fly = true, fast = true)
            val last =
                sim.awaitState(timeoutMs = 8_000) {
                    sim.agentUpdates.lastOrNull()?.takeIf { flags(it) and AgentControl.FLY != 0L }
                }
            assertTrue(flags(last) and AgentControl.AT_POS == 0L)
            assertTrue(flags(last) and AgentControl.NUDGE_AT_POS == 0L)
            assertTrue("Strafing without forward must not set FAST_AT", flags(last) and AgentControl.FAST_AT == 0L)
            assertTrue(flags(last) and AgentControl.LEFT_NEG != 0L)
            assertTrue(flags(last) and AgentControl.FAST_LEFT != 0L)
            assertTrue(flags(last) and AgentControl.UP_POS != 0L)
            assertTrue(flags(last) and AgentControl.FAST_UP != 0L)
            s.setMovement(0, 0)
            val _ = sim.awaitState(timeoutMs = 8_000) { sim.agentUpdates.lastOrNull()?.takeIf { flags(it) == 0L } }
            s.logout()
            sc.cancel()
        }
    }

    private fun im(
        sim: FakeSim,
        dialog: Int,
        text: String,
        fromGroup: Boolean = false,
    ) = sim.inject(
        Outgoing(
            Msg.ImprovedInstantMessage,
            WireWriter()
                .uuid(
                    UUID(7, 7),
                ).uuid(UUID(0, 0))
                .bool(fromGroup)
                .uuid(sim.agent)
                .u32(0)
                .uuid(UUID(0, 0))
                .vec3(0f, 0f, 0f)
                .u8(0)
                .u8(dialog)
                .uuid(UUID(5, 5))
                .u32(0)
                .str1("Visiting Avatar")
                .str2(text)
                .bin2(ByteArray(0))
                .u32(0)
                .toByteArray(),
            true,
        ),
    )

    @Test fun instantMessagesAreFilteredByDialogType() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim.socket.localPort, sim.agent))
            im(sim, 0, "group spam", fromGroup = true) // group IMs are not shown as person-to-person chat
            im(sim, 38, "friend?") // friendship offer (ImDialog.FRIENDSHIP_OFFERED = 38)
            im(sim, 19, "scripted hello") // object IM
            // ImDialog.TYPING_START = 41 (updates typing state, not chat or friend offer)
            im(sim, 41, "typing indicator")
            im(sim, 0, "hello there")
            val _ = s.chat.awaitState(timeoutMs = 8_000) { it.any { line -> line.text == "hello there" } }
            val texts = s.chat.value.map { it.kind to it.text }
            assertTrue(texts.contains(ChatKind.IM to "hello there"))
            assertTrue(texts.contains(ChatKind.OBJECT_IM to "scripted hello"))
            assertTrue(texts.none { it.second == "group spam" || it.second == "typing indicator" })
            assertTrue(s.offers.value.any { it is PendingOffer.Friend })
            s.logout()
            sc.cancel()
        }
    }

    // ---- circuit -----------------------------------------------------------------------------

    @Test fun duplicateReliablePacketsAreDeliveredOnceButAckedEachTime() = runBlocking {
        val sim = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 2000 }
        val sc = scope()
        val c =
            Circuit(
                sc,
                InetSocketAddress("127.0.0.1", sim.localPort),
                ackIntervalMs = 50,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
        c.start()
        val got = c.messages.recordIn(sc)
        c.send(Messages.useCircuitCode(1, UUID.randomUUID(), UUID.randomUUID())) // makes the circuit learn our port
        val hello = DatagramPacket(ByteArray(2048), 2048)
        sim.receive(hello)

        val pkt =
            PacketCodec.encode(
                77,
                PacketFlags.RELIABLE,
                Msg.KickUser,
                WireWriter()
                    .bytes(ByteArray(6))
                    .uuid(UUID(1, 1))
                    .uuid(UUID(1, 1))
                    .str2("x")
                    .toByteArray(),
            )
        val dest = InetSocketAddress("127.0.0.1", c.localPort)
        repeat(3) { sim.send(DatagramPacket(pkt, pkt.size, dest)) }
        val _ = got.awaitState(timeoutMs = 8_000) { it.isNotEmpty() }
        delay(400)
        assertEquals("delivered once", 1, got.value.count { it.id == Msg.KickUser })

        // Every copy is acknowledged: collect packet acks until sequence 77 shows up at least once.
        var acked = 0
        val end = System.currentTimeMillis() + 2000
        while (System.currentTimeMillis() < end && acked == 0) {
            val d = DatagramPacket(ByteArray(2048), 2048)
            try {
                sim.receive(d)
            } catch (_: java.net.SocketTimeoutException) {
                break
            }
            val p = PacketCodec.decode(d.data, d.length)
            if (p.messageId ==
                Msg.PacketAck
            ) {
                val r = WireReader(p.body)
                repeat(r.u8()) { if (r.u32().toInt() == 77) acked++ }
            }
        }
        assertTrue("duplicate was never acknowledged", acked >= 1)
        c.close()
        sim.close()
        sc.cancel()
    }

    @Test fun unackedReliableMessagesAreReportedLostAfterTheLastResend() = runBlocking {
        val sim = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val sc = scope()
        val c =
            Circuit(
                sc,
                InetSocketAddress("127.0.0.1", sim.localPort),
                resendIntervalMs = 60,
                maxResends = 2,
                ackIntervalMs = 30,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
        c.start()
        val lost = sc.async(start = CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(3000) { c.lost.first() } }
        c.send(Messages.useCircuitCode(1, UUID.randomUUID(), UUID.randomUUID()))
        assertEquals(Msg.UseCircuitCode, lost.await())
        c.close()
        sim.close()
        sc.cancel()
    }

    @Test fun anAckStopsResends() = runBlocking {
        val sim = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 400 }
        val sc = scope()
        val c =
            Circuit(
                sc,
                InetSocketAddress("127.0.0.1", sim.localPort),
                resendIntervalMs = 100,
                maxResends = 5,
                ackIntervalMs = 30,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
        c.start()
        c.send(Messages.useCircuitCode(1, UUID.randomUUID(), UUID.randomUUID()))
        val first = DatagramPacket(ByteArray(2048), 2048)
        sim.receive(first)
        val seq = PacketCodec.decode(first.data, first.length).sequence
        val ack = Messages.packetAck(listOf(seq))
        val b = PacketCodec.encode(1, 0, ack.id, ack.body)
        sim.send(DatagramPacket(b, b.size, InetSocketAddress("127.0.0.1", c.localPort)))
        delay(500)
        // After the ack, nothing but our own acks/pings may arrive; in particular no resend of the original message.
        var resent = false
        while (true) {
            val d = DatagramPacket(ByteArray(2048), 2048)
            try {
                sim.receive(d)
            } catch (_: java.net.SocketTimeoutException) {
                break
            }
            val p = PacketCodec.decode(d.data, d.length)
            if (p.messageId == Msg.UseCircuitCode) resent = true
        }
        assertFalse(resent)
        c.close()
        sim.close()
        sc.cancel()
    }

    @Test fun aLocalTeleportMovesOurPositionAndTheCameraWeReport() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim.socket.localPort, sim.agent))
            assertEquals(10f, s.agentPosition.value!!.x, 0f) // from AgentMovementComplete
            sim.inject(
                Outgoing(
                    Msg.TeleportLocal,
                    WireWriter()
                        .uuid(sim.agent)
                        .u32(0)
                        .vec3(100f, 90f, 40f)
                        .vec3(1f, 0f, 0f)
                        .u32(0)
                        .toByteArray(),
                    true,
                ),
            )
            val _ = s.agentPosition.awaitState(timeoutMs = 8_000) { it?.x == 100f }
            assertEquals(
                app.linkpoint.core.scene
                    .Vec3(100f, 90f, 40f),
                s.agentPosition.value,
            )
            val _ = s.region.awaitState(timeoutMs = 8_000) { it?.name == "Testville" } // the handshake may trail connect(); the teleport must not lose it
            // The next AgentUpdate carries the new spot as camera centre (camera centre starts at byte 57: 32 ids + 2x12 rotation + 1 state).
            val _ =
                sim.awaitState(timeoutMs = 8_000) {
                    sim.agentUpdates.lastOrNull()?.takeIf {
                        ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).getFloat(57) == 100f
                    }
                }
            s.logout()
            sc.cancel()
        }
    }

    @Test fun ourPositionFollowsOurOwnAvatarInObjectUpdates() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim.socket.localPort, sim.agent))
            val me =
                app.linkpoint.core.mock.ObjectSpec(
                    77,
                    fullId = sim.agent,
                    pcode = app.linkpoint.core.scene.PCode.AVATAR,
                    position =
                    app.linkpoint.core.scene
                        .Vec3(200f, 55f, 33f),
                )
            sim.inject(
                Outgoing(
                    Msg.ObjectUpdate,
                    app.linkpoint.core.mock.ObjectPackets
                        .full(me),
                    false,
                ),
            )
            val p = s.agentPosition.awaitStateValue(timeoutMs = 8_000) { it?.takeIf { pos -> pos.x == 200f } }
            assertEquals(
                app.linkpoint.core.scene
                    .Vec3(200f, 55f, 33f),
                p,
            )
            s.logout()
            assertNull("teardown must reset agentPosition", s.agentPosition.value)
            sc.cancel()
        }
    }

    @Test fun walkingUpdatesAgentPositionWithoutEmittingRegionMetadata() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim.socket.localPort, sim.agent))
            val _ = s.region.awaitState(timeoutMs = 8_000) { it != null && it.name == "Testville" && it.handle != 0L }
            val regionEmissions = s.region.recordIn(sc)
            val posEmissions = s.agentPosition.recordIn(sc)
            val initialRegCount = regionEmissions.value.size

            s.setMovement(forward = 1, strafe = 0)
            try {
                // Step >= 0.01 m updates agentPosition
                val step1 =
                    app.linkpoint.core.mock.ObjectSpec(
                        77,
                        fullId = sim.agent,
                        pcode = app.linkpoint.core.scene.PCode.AVATAR,
                        position =
                        app.linkpoint.core.scene
                            .Vec3(120f, 80f, 25f),
                    )
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        app.linkpoint.core.mock.ObjectPackets
                            .full(step1),
                        false,
                    ),
                )
                val _ =
                    posEmissions.awaitState(timeoutMs = 8_000) {
                        it.lastOrNull() ==
                            app.linkpoint.core.scene
                                .Vec3(120f, 80f, 25f)
                    }

                val countAfterStep1 = posEmissions.value.size
                // Sub-threshold jitter (< 0.01 m) is ignored
                val jitter =
                    app.linkpoint.core.mock.ObjectSpec(
                        77,
                        fullId = sim.agent,
                        pcode = app.linkpoint.core.scene.PCode.AVATAR,
                        position =
                        app.linkpoint.core.scene
                            .Vec3(120.004f, 80.004f, 25.004f),
                    )
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        app.linkpoint.core.mock.ObjectPackets
                            .full(jitter),
                        false,
                    ),
                )
                delay(250)
                assertEquals("sub-0.01m jitter should not emit agentPosition", countAfterStep1, posEmissions.value.size)

                // Another >= 0.01 m step emits agentPosition
                val step2 =
                    app.linkpoint.core.mock.ObjectSpec(
                        77,
                        fullId = sim.agent,
                        pcode = app.linkpoint.core.scene.PCode.AVATAR,
                        position =
                        app.linkpoint.core.scene
                            .Vec3(121.5f, 80f, 25f),
                    )
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        app.linkpoint.core.mock.ObjectPackets
                            .full(step2),
                        false,
                    ),
                )
                val _ =
                    posEmissions.awaitState(timeoutMs = 8_000) {
                        it.lastOrNull() ==
                            app.linkpoint.core.scene.Vec3(
                                121.5f,
                                80f,
                                25f,
                            )
                    }

                assertEquals(
                    "region StateFlow must emit 0 updates while walking inside one region",
                    initialRegCount,
                    regionEmissions.value.size,
                )
            } finally {
                s.setMovement(0, 0)
            }
            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun slowDestinationHandshakeExceedingPingTimeoutCompletesWithoutPrematureDisconnect(): Unit = runBlocking {
        FakeSim("OriginSlowSim", 1000, 1000).use { origin ->
            FakeSim("SlowDestSim", 1001, 1000).use { destination ->
                val sc = scope()
                val monitor = BasicNetworkMonitor(initialOnline = true)
                val recovery = ErrorRecoveryManager(monitor, sc)
                val s =
                    ViewerSession(
                        http = noHttp,
                        scope = sc,
                        handshakeTimeoutMs = 5_000L,
                        silenceTimeoutMs = 4_000L,
                        watchdogIntervalMs = 60L,
                        pingIntervalMs = 80L,
                        pingTimeoutMs = 80L,
                        maxMissedPings = 2,
                        movementRetryIntervalMs = 150L,
                        networkMonitor = monitor,
                        errorRecoveryManager = recovery,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                val notices = s.notices.recordIn(sc)
                try {
                    s.connect(login(origin.socket.localPort, origin.agent))
                    val _ = s.region.awaitState(timeoutMs = 5_000) { it?.name == "OriginSlowSim" }

                    // Hold destination silent long enough for Circuit.checkPing to fire pingTimeout
                    // (2*80ms silence + 2*80ms = ~320ms) while well within handshakeTimeoutMs (5000ms).
                    destination.silent = true
                    s.onEvent(
                        app.linkpoint.core.net.SimEvent(
                            message = "CrossedRegion",
                            body =
                            mapOf(
                                "RegionData" to
                                    listOf(
                                        mapOf(
                                            "SimIP" to loopback,
                                            "SimPort" to destination.socket.localPort,
                                            "SeedCapability" to "",
                                        ),
                                    ),
                            ),
                        ),
                    )

                    destination.awaitCondition(timeoutMs = 5_000, what = "destination ping checks") {
                        it.pingChecksSeen.size >= 2
                    }
                    // Allow one more pingTimeoutMs + watchdog tick so Circuit.isTimedOut flips true.
                    delay(250)
                    assertEquals(
                        "Watchdog must not transition to RECONNECTING during active handshake",
                        ConnectionState.CONNECTED,
                        s.state.value,
                    )
                    assertTrue(
                        "No PING_TIMEOUT telemetry should fire during active handshake",
                        recovery.telemetryLogs.value.none { it.code == "PING_TIMEOUT" },
                    )

                    // Now let destination answer the next retried CompleteAgentMovement.
                    destination.silent = false
                    val _ = s.region.awaitState(timeoutMs = 5_000, what = "SlowDestSim region") {
                        it?.name == "SlowDestSim"
                    }
                    assertEquals(ConnectionState.CONNECTED, s.state.value)
                    assertEquals(destination.socket.localPort, s.currentCircuit?.remote?.port)
                    assertTrue(
                        "Slow destination handshake must not emit Disconnected",
                        notices.value.none { it is ViewerNotice.Disconnected },
                    )
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun failedTeleportRollbackRestoresSourceCircuitCodeAndConsumedSeedCapability(): Unit = runBlocking {
        FakeSim("OriginRollbackStateSim").use { origin ->
            val silent = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            val sc = scope()
            val seedFetches = java.util.concurrent.atomic.AtomicInteger(0)
            val seedRequested = kotlinx.coroutines.CompletableDeferred<Unit>()
            val http =
                FakeHttp { url, _ ->
                    if (url.endsWith("/origin/seed")) {
                        val n = seedFetches.incrementAndGet()
                        seedRequested.complete(Unit)
                        if (n == 1) {
                            // Empty capability map marks seedCapabilityConsumed = true while leaving
                            // capabilities empty so rebindActiveTransport exercises the seed guard.
                            HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                        } else {
                            HttpResponse(404, ByteArray(0))
                        }
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }
            val s =
                ViewerSession(
                    http = http,
                    scope = sc,
                    handshakeTimeoutMs = 400L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            try {
                // Connect with source circuitCode = 99 and a single-use seed capability.
                s.connect(login(origin.socket.localPort, origin.agent, "http://caps.test/origin/seed"))
                val _ = s.region.awaitState(timeoutMs = 5_000) { it?.name == "OriginRollbackStateSim" }
                kotlinx.coroutines.withTimeout(5_000) { seedRequested.await() }
                // Wait briefly for Caps.fetchWithFeatures to finish setting seedCapabilityConsumed.
                delay(100)
                assertEquals(1, seedFetches.get())
                val originalCircuit = s.currentCircuit!!

                // Trigger a teleport to a silent destination with a different circuit code (777).
                s.onEvent(
                    app.linkpoint.core.net.SimEvent(
                        message = "TeleportFinish",
                        body =
                        mapOf(
                            "Info" to
                                listOf(
                                    mapOf(
                                        "SimIP" to loopback,
                                        "SimPort" to silent.localPort,
                                        "SeedCapability" to "http://caps.test/dest/seed",
                                        "CircuitCode" to 777,
                                    ),
                                ),
                        ),
                    ),
                )

                val err =
                    notices.awaitStateValue(timeoutMs = 5_000, what = "teleport timeout error") {
                        it.filterIsInstance<ViewerNotice.Error>().firstOrNull()
                    }
                assertTrue(err.text, err.text.contains("handshake"))
                assertSame("Original circuit must be restored on rollback", originalCircuit, s.currentCircuit)
                assertEquals(ConnectionState.CONNECTED, s.state.value)

                // Rebind on the restored source circuit: UseCircuitCode must carry 99 (not 777)
                // and the already-consumed origin seed capability must NOT be re-POSTed.
                val packetsBefore = origin.packets.size
                assertTrue(s.rebindActiveTransport())
                val rebindUseCircuitBody =
                    origin.awaitState(timeoutMs = 5_000, what = "rebind UseCircuitCode") {
                        origin.packets
                            .drop(packetsBefore)
                            .firstOrNull { it.first == Msg.UseCircuitCode }
                            ?.second
                    }
                val decodedCircuitCode = WireReader(rebindUseCircuitBody).u32().toInt()
                assertEquals(
                    "Restored circuit must rebind with source circuitCode (99), not failed destination code (777)",
                    99,
                    decodedCircuitCode,
                )
                delay(150)
                assertEquals(
                    "Restored session must keep seedCapabilityConsumed=true and not re-POST origin seed",
                    1,
                    seedFetches.get(),
                )
            } finally {
                s.logout()
                silent.close()
                sc.cancel()
            }
        }
    }
}
