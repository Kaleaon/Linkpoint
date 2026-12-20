package app.linkpoint.core

import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.mock.MockMultiRegionCatalog
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.LlMesh
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress

/**
 * Verifies deterministic multi-region teleports against [MockGrid] and [MockMultiRegionCatalog],
 * ensuring every region serves distinct texture and mesh asset IDs while preserving region 0
 * backwards compatibility.
 */
class MockGridMultiRegionTeleportTest {

    @Test
    fun catalogAssignsDistinctTextureAndMeshAssetIdsPerRegionAndPreservesLegacyRegionZero() {
        val catalog = MockMultiRegionCatalog(regionCount = 12)
        assertEquals(12, catalog.regions.size)
        val region0 = catalog.regionAt(0)
        assertEquals("Mock Isle", region0.name)
        assertEquals(MockGrid.TEX_CHECKER, region0.checkerTextureId)
        assertEquals(MockGrid.TEX_PLASMA, region0.plasmaTextureId)
        assertEquals(MockGrid.TEX_SCULPT, region0.sculptTextureId)
        assertEquals(MockGrid.MESH_PYRAMID, region0.meshAssetId)

        val seenHandles = HashSet<Long>()
        val seenMeshes = HashSet<java.util.UUID>()
        val seenTextures = HashSet<java.util.UUID>()
        for (region in catalog.regions) {
            assertTrue("Duplicate handle for ${region.name}", seenHandles.add(region.regionHandle))
            assertTrue("Duplicate mesh asset ID for ${region.name}", seenMeshes.add(region.meshAssetId))
            assertTrue("Mesh asset must be recognized by catalog", catalog.isMeshAsset(region.meshAssetId))
            for (texId in region.allTextureIds) {
                assertTrue("Duplicate texture asset ID $texId for ${region.name}", seenTextures.add(texId))
                assertNotNull("Missing fixture mapping for $texId", catalog.textureFixtureFor(texId))
            }
        }
    }

    @Test
    fun viewerSessionTeleportsAcrossMultipleMockRegionsAndReceivesDistinctAssets() = runBlocking<Unit> {
        MockGrid(regionCount = 6).start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> })
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "multi-tp-test"),
                )
                val session = createTestViewerSession(http = http, scope = scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val initialRegion = session.region.awaitStateValue(what = "initial Mock Isle region") { region ->
                    region?.takeIf { it.name == "Mock Isle" }
                }
                assertEquals(grid.regionCatalog.regionAt(0).regionHandle, initialRegion.handle)

                val observedHandles = mutableListOf(initialRegion.handle)
                val observedMeshIds = mutableSetOf<java.util.UUID>()
                val observedTextureIds = mutableSetOf<java.util.UUID>()

                val targets = (1..3).map { grid.regionCatalog.regionAt(it) }
                for (target in targets) {
                    session.teleport(target.name)
                    val arrived = session.region.awaitStateValue(
                        what = "arrived at ${target.name}",
                        timeoutMs = 15_000L,
                    ) { region ->
                        region?.takeIf { it.name == target.name && it.handle == target.regionHandle }
                    }
                    assertNotEquals(observedHandles.last(), arrived.handle)
                    observedHandles += arrived.handle

                    val arrivedMeshObj = session.scene.awaitSceneValue(
                        what = "region mesh object for ${target.name}",
                        timeoutMs = 10_000L,
                    ) { scene ->
                        scene.snapshot().firstOrNull { obj -> obj.sculpt?.assetId == target.meshAssetId }
                    }
                    assertEquals(target.meshAssetId, arrivedMeshObj.sculpt?.assetId)
                    observedMeshIds += target.meshAssetId

                    val arrivedTexObj = session.scene.awaitSceneValue(
                        what = "region textured prim for ${target.name}",
                        timeoutMs = 10_000L,
                    ) { scene ->
                        scene.snapshot().firstOrNull { obj -> obj.textures?.default?.textureId == target.checkerTextureId }
                    }
                    assertEquals(target.checkerTextureId, arrivedTexObj.textures?.default?.textureId)
                    observedTextureIds += target.checkerTextureId

                    // Verify HTTP /tex and /mesh endpoints serve the region-specific UUIDs.
                    val caps = session.capabilities.awaitStateValue(what = "caps for ${target.name}") { c ->
                        c.takeIf { it["GetTexture"] != null && it["GetMesh2"] != null }
                    }
                    val texResp = http.get("${caps["GetTexture"]}?texture_id=${target.checkerTextureId}")
                    assertEquals(200, texResp.status)
                    assertTrue("Expected non-empty J2K payload", texResp.body.isNotEmpty())

                    val meshResp = http.get("${caps["GetMesh2"]}?mesh_id=${target.meshAssetId}")
                    assertEquals(200, meshResp.status)
                    assertTrue("Expected non-empty LLMesh payload", meshResp.body.isNotEmpty())
                }

                assertEquals(targets.map { it.name }, grid.teleportHistory.toList())
                assertEquals(3, observedMeshIds.size)
                assertEquals(3, observedTextureIds.size)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun multiRegionMockGridCompletesTenConsecutiveTeleportsWithDistinctAssets() = runBlocking {
        val regionCount = 12
        MockGrid(regionCount = regionCount).start().use { grid ->
            assertEquals(regionCount, grid.regions.size)

            // Every simulated region must advertise unique texture and mesh identifiers.
            val allTextureIds = grid.regions.flatMap { it.allTextureIds }
            val allMeshIds = grid.regions.map { it.meshAssetId }
            assertEquals("Expected unique texture IDs across all regions", allTextureIds.size, allTextureIds.toSet().size)
            assertEquals("Expected unique mesh IDs across all regions", allMeshIds.size, allMeshIds.toSet().size)

            val http = UrlConnectionHttp(endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                val loginResult = LoginClient.login(
                    http,
                    LoginRequest(
                        Grid("mock_multi", "Mock Multi", grid.loginUrl),
                        "Mock Resident",
                        "secret",
                        deviceId = "multi-region-tp-test",
                    ),
                )
                session.connect(loginResult)

                val initialRegion = session.region.awaitStateValue(
                    timeoutMs = 10_000L,
                    what = "initial Mock Isle region",
                ) { it?.takeIf { r -> r.name == "Mock Isle" } }
                assertEquals(grid.regions[0].regionHandle, initialRegion.handle)

                val visitedTextureIds = LinkedHashSet<String>()
                val visitedMeshIds = LinkedHashSet<String>()

                for (targetIndex in 1..10) {
                    val target = grid.regions[targetIndex]
                    session.teleport(target.name)

                    val arrived = session.region.awaitStateValue(
                        timeoutMs = 10_000L,
                        what = "arrival at ${target.name}",
                    ) { it?.takeIf { r -> r.name == target.name && r.handle == target.regionHandle } }
                    assertEquals(target.name, arrived.name)
                    assertEquals(target.regionHandle, arrived.handle)

                    // Wait for region objects to populate and confirm distinct texture/mesh endpoints serve valid payloads.
                    val _ = session.scene.awaitSceneValue(
                        timeoutMs = 10_000L,
                        what = "scene objects in ${target.name}",
                    ) { store -> if (store.get(60L) != null) true else null }

                    val texCap = session.capabilities.awaitStateValue(
                        timeoutMs = 5_000L,
                        what = "GetTexture capability in ${target.name}",
                    ) { it["GetTexture"] }
                    val meshCap = session.capabilities.awaitStateValue(
                        timeoutMs = 5_000L,
                        what = "GetMesh2 capability in ${target.name}",
                    ) { it["GetMesh2"] }

                    val texId = target.extraTextureIds.first()
                    val texResp = http.get("$texCap?texture_id=$texId")
                    assertEquals("Expected HTTP 200 for texture $texId in ${target.name}", 200, texResp.status)
                    val decodedTex = J2kDecoder.decode(texResp.body)
                    assertTrue("Expected positive decoded dimensions", decodedTex.width > 0 && decodedTex.height > 0)
                    assertTrue("Texture ID $texId must be unique across regions", visitedTextureIds.add(texId.toString()))

                    val meshId = target.meshAssetId
                    val meshResp = http.get("$meshCap?mesh_id=$meshId")
                    assertEquals("Expected HTTP 200 for mesh $meshId in ${target.name}", 200, meshResp.status)
                    val decodedMesh = LlMesh.decode(meshResp.body)
                    assertTrue("Expected non-empty decoded mesh faces", decodedMesh.faces.isNotEmpty())
                    assertTrue("Mesh ID $meshId must be unique across regions", visitedMeshIds.add(meshId.toString()))
                }

                assertEquals(10, grid.teleportsCompleted.get())
                assertEquals(10, visitedTextureIds.size)
                assertEquals(10, visitedMeshIds.size)
            } finally {
                val _ = runCatching { session.logout() }
                scope.cancel()
            }
        }
    }

    @Test
    fun departingCircuitPacketAckDoesNotHijackArrivingRegionHandshakeOrDuplicateSequences() {
        MockGrid(regionCount = 3).start().use { grid ->
            val simAddr = InetSocketAddress("127.0.0.1", grid.udpPort)
            val target = grid.regionCatalog.regionAt(1)
            val seenSequences = HashSet<Int>()

            fun sendMsg(socket: DatagramSocket, seq: Int, msg: app.linkpoint.core.net.Outgoing) {
                val flags = if (msg.reliable) PacketFlags.RELIABLE else 0
                val bytes = PacketCodec.encode(seq, flags, msg.id, msg.body)
                socket.send(DatagramPacket(bytes, bytes.size, simAddr))
            }

            fun receiveUntil(
                socket: DatagramSocket,
                requiredMessageIds: Set<Int>,
            ): Map<Int, app.linkpoint.core.net.Packet> {
                val buf = ByteArray(2048)
                val found = LinkedHashMap<Int, app.linkpoint.core.net.Packet>()
                while (!found.keys.containsAll(requiredMessageIds)) {
                    val dp = DatagramPacket(buf, buf.size)
                    socket.receive(dp)
                    val packet = PacketCodec.decode(buf, dp.length)
                    assertTrue(
                        "Duplicate MockGrid UDP sequence ${packet.sequence} on messageId=${packet.messageId}",
                        seenSequences.add(packet.sequence),
                    )
                    if (packet.messageId in requiredMessageIds && packet.messageId !in found) {
                        found[packet.messageId] = packet
                    }
                }
                return found
            }

            DatagramSocket().use { departing ->
                DatagramSocket().use { arriving ->
                    departing.soTimeout = 5_000
                    arriving.soTimeout = 5_000

                    // Connect on the departing socket (Mock Isle).
                    sendMsg(departing, 1, Messages.useCircuitCode(grid.circuitCode, grid.session, grid.agent))
                    sendMsg(departing, 2, Messages.completeAgentMovement(grid.agent, grid.session, grid.circuitCode))
                    val initial = receiveUntil(departing, setOf(Msg.AgentMovementComplete, Msg.RegionHandshake))
                    val initialHandshake = Messages.parse(Msg.RegionHandshake, initial.getValue(Msg.RegionHandshake).body) as Incoming.RegionHandshake
                    assertEquals("Mock Isle", initialHandshake.regionName)

                    // Request teleport to Mock Region 01 on the departing socket.
                    sendMsg(
                        departing,
                        3,
                        Messages.teleportLocationRequest(grid.agent, grid.session, target.regionHandle, 128f, 128f, 30f),
                    )
                    val tpReplies = receiveUntil(departing, setOf(Msg.TeleportStart, Msg.TeleportProgress, Msg.TeleportFinish))
                    val tpFinish = Messages.parse(Msg.TeleportFinish, tpReplies.getValue(Msg.TeleportFinish).body) as Incoming.TeleportFinish
                    assertEquals(target.regionHandle, tpFinish.regionHandle)

                    // Arriving socket enters Mock Region 01 while departing socket flushes late PacketAcks.
                    sendMsg(arriving, 1, Messages.useCircuitCode(grid.circuitCode, grid.session, grid.agent))
                    sendMsg(arriving, 2, Messages.completeAgentMovement(grid.agent, grid.session, grid.circuitCode))
                    val ackSeqs = tpReplies.values.map { it.sequence }
                    repeat(5) { idx ->
                        sendMsg(departing, 4 + idx, Messages.packetAck(ackSeqs))
                    }

                    val arrived = receiveUntil(arriving, setOf(Msg.AgentMovementComplete, Msg.RegionHandshake))
                    val arrivedMove = Messages.parse(
                        Msg.AgentMovementComplete,
                        arrived.getValue(Msg.AgentMovementComplete).body,
                    ) as Incoming.AgentMovementComplete
                    val arrivedHandshake = Messages.parse(
                        Msg.RegionHandshake,
                        arrived.getValue(Msg.RegionHandshake).body,
                    ) as Incoming.RegionHandshake
                    assertEquals(target.regionHandle, arrivedMove.regionHandle)
                    assertEquals(target.name, arrivedHandshake.regionName)
                }
            }
        }
    }
}
