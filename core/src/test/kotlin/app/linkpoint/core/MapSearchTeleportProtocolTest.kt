package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.model.EventDirectoryInfo
import app.linkpoint.core.model.ParcelDirectoryInfo
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.sim.LocalGridServer
import app.linkpoint.core.tools.MapTiles
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.file.Files
import java.util.UUID

class MapSearchTeleportProtocolTest {

    @Test
    fun mapTilesUrlIsGridAwareAndNeverFallsBackToSecondLife() {
        assertNull(MapTiles.tileUrl(1000, 1000, null))
        assertNull(MapTiles.tileUrl(1000, 1000, ""))
        assertNull(MapTiles.tileUrl(1000, 1000, "   "))
        assertNull(MapTiles.tileUrl(1000, 1000, "javascript:alert(1)"))
        assertNull(MapTiles.tileUrl(1000, 1000, "https://user:pass@example.com/map"))
        assertNull(MapTiles.tileUrl(-1, 1000, "https://map.example.org"))

        assertEquals(
            "https://map.example.org/map-1-1000-1001-objects.jpg",
            MapTiles.tileUrl(1000, 1001, "https://map.example.org/"),
        )
        assertEquals(
            "http://127.0.0.1:19000/map/map-2-1000-1000-objects.jpg",
            MapTiles.tileUrl(1001, 1001, "http://127.0.0.1:19000/map", zoomLevel = 2),
        )
    }

    @Test
    fun mapTilesCoordinateMathAndOnlineStatus() {
        val handle = MapTiles.regionHandle(1000, 1000)
        assertEquals(handle, MapTiles.globalToRegionHandle(256_128.0, 256_064.0))
        assertEquals(128f, MapTiles.globalToLocal(256_128.0), 0.01f)
        assertEquals(1f, MapTiles.globalToLocal(256_000.0), 0.01f)
        assertEquals(254f, MapTiles.globalToLocal(256_255.0), 0.01f)

        assertTrue(MapTiles.isBlockOnline(MapBlockInfo(1000, 1000, "Ahern", access = 13, regionFlags = 0L, waterHeight = 20, agents = 5, mapImageId = Messages.NULL_UUID)))
        assertFalse(MapTiles.isBlockOnline(MapBlockInfo(1000, 1000, "OfflineSim", access = 254, regionFlags = 0L, waterHeight = 20, agents = 0, mapImageId = Messages.NULL_UUID)))
        assertFalse(MapTiles.isBlockOnline(MapBlockInfo(1000, 1000, "", access = 255, regionFlags = 0L, waterHeight = 20, agents = 0, mapImageId = Messages.NULL_UUID)))
        assertFalse(MapTiles.isBlockOnline(null))
    }

    @Test
    fun regionHealthVerdictNeedsFreshHeldMapBlock() {
        fun block(access: Int, name: String = "Ahern") = MapBlockInfo(1000, 1000, name, access = access, regionFlags = 0L, waterHeight = 20, agents = 5, mapImageId = Messages.NULL_UUID)
        val now = 1_000_000L
        // No held data, or no fetch timestamp: unknown, no badge.
        assertEquals(MapTiles.RegionHealth.UNKNOWN, MapTiles.regionHealth(null, now, now))
        assertEquals(MapTiles.RegionHealth.UNKNOWN, MapTiles.regionHealth(block(13), 0L, now))
        // Fresh held data: online / offline verdicts, badge shown.
        assertEquals(MapTiles.RegionHealth.ONLINE, MapTiles.regionHealth(block(13), now, now))
        assertEquals(MapTiles.RegionHealth.OFFLINE, MapTiles.regionHealth(block(254), now, now))
        assertTrue(MapTiles.showsDestinationBadge(MapTiles.RegionHealth.ONLINE))
        assertTrue(MapTiles.showsDestinationBadge(MapTiles.RegionHealth.OFFLINE))
        assertFalse(MapTiles.showsDestinationBadge(MapTiles.RegionHealth.UNKNOWN))
        // Water/nonexistent is not an offline verdict.
        assertEquals(MapTiles.RegionHealth.UNKNOWN, MapTiles.regionHealth(block(255, ""), now, now))
        // Stale held data (>120 s) decays to unknown; boundary stays fresh.
        assertEquals(
            MapTiles.RegionHealth.ONLINE,
            MapTiles.regionHealth(block(13), now - MapTiles.REGION_HEALTH_FRESHNESS_MS, now),
        )
        assertEquals(
            MapTiles.RegionHealth.UNKNOWN,
            MapTiles.regionHealth(block(13), now - MapTiles.REGION_HEALTH_FRESHNESS_MS - 1L, now),
        )
    }

    @Test
    fun proceduralTerrainTileRendersAndEncodesValidPng() {
        val heights = FloatArray(256 * 256) { idx ->
            val x = idx % 256
            val y = idx / 256
            if (x < 64) 15f else 22f + ((x + y) % 16) * 0.5f
        }
        val argb = MapTiles.renderTerrainTileArgb(
            heights = heights,
            waterHeight = 20f,
            size = 64,
            objectFootprints = listOf(Triple(128f, 128f, 8f)),
        )
        assertEquals(64 * 64, argb.size)
        val png = MapTiles.encodePng(64, 64, argb)
        assertTrue(png.size > 64)
        // Standard PNG signature: 89 50 4E 47 0D 0A 1A 0A
        assertEquals(0x89.toByte(), png[0])
        assertEquals(0x50.toByte(), png[1])
        assertEquals(0x4E.toByte(), png[2])
        assertEquals(0x47.toByte(), png[3])
    }

    @Test
    fun loginClientParsesMapServerUrlAndRejectsInvalidSchemes() {
        fun baseMap(extra: Map<String, Any> = emptyMap()): Map<String, Any> = mapOf(
            "login" to "true",
            "agent_id" to UUID.randomUUID().toString(),
            "session_id" to UUID.randomUUID().toString(),
            "secure_session_id" to UUID.randomUUID().toString(),
            "circuit_code" to 42,
            "sim_ip" to "127.0.0.1",
            "sim_port" to 13000,
            "seed_capability" to "https://sim.example.org/seed",
            "first_name" to "Ada",
            "last_name" to "Resident",
        ) + extra

        val withMap = LoginClient.parseResult(baseMap(mapOf("map-server-url" to "https://map.example.org/tiles/")))
        assertEquals("https://map.example.org/tiles", withMap.mapServerUrl)

        val withList = LoginClient.parseResult(baseMap(mapOf("map-server-url" to listOf("http://grid.local:8002/map/"))))
        assertEquals("http://grid.local:8002/map", withList.mapServerUrl)

        val withoutMap = LoginClient.parseResult(baseMap())
        assertNull(withoutMap.mapServerUrl)

        val invalidMap = LoginClient.parseResult(baseMap(mapOf("map-server-url" to "ftp://evil.example/map")))
        assertNull(invalidMap.mapServerUrl)
    }

    @Test
    fun parcelInfoEventInfoJoinGroupAndMapBlockCodecsRoundTrip() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val parcelId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val snapshotId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        // Outgoing ParcelInfoRequest
        val parcelReq = Messages.parcelInfoRequest(agentId, sessionId, parcelId)
        assertEquals(Msg.ParcelInfoRequest, parcelReq.id)
        WireReader(parcelReq.body).let { r ->
            assertEquals(agentId, r.uuid())
            assertEquals(sessionId, r.uuid())
            assertEquals(parcelId, r.uuid())
        }

        // Incoming ParcelInfoReply
        val parcelReplyBody = WireWriter().apply {
            uuid(agentId)
            uuid(parcelId)
            uuid(ownerId)
            str1("Crystal Plaza")
            str1("A scenic courtyard")
            s32(4096)
            s32(100)
            u8(0)
            f32(256_120.5f)
            f32(256_088.25f)
            f32(28.0f)
            str1("Ahern")
            uuid(snapshotId)
            f32(12.5f)
            s32(2500)
            s32(5)
        }.toByteArray()
        val decodedParcel = Messages.parse(Msg.ParcelInfoReply, parcelReplyBody) as Incoming.ParcelInfoReply
        assertEquals(parcelId, decodedParcel.info.parcelId)
        assertEquals("Crystal Plaza", decodedParcel.info.name)
        assertEquals("Ahern", decodedParcel.info.simName)
        assertEquals(1000, decodedParcel.info.gridX)
        assertEquals(1000, decodedParcel.info.gridY)
        assertEquals(120.5f, decodedParcel.info.localX, 0.01f)
        assertEquals(88.25f, decodedParcel.info.localY, 0.01f)
        assertEquals(28.0f, decodedParcel.info.localZ, 0.01f)
        assertEquals(MapTiles.regionHandle(1000, 1000), decodedParcel.info.regionHandle)

        // Outgoing EventInfoRequest
        val eventReq = Messages.eventInfoRequest(agentId, sessionId, 98765)
        assertEquals(Msg.EventInfoRequest, eventReq.id)
        WireReader(eventReq.body).let { r ->
            assertEquals(agentId, r.uuid())
            assertEquals(sessionId, r.uuid())
            assertEquals(98765L, r.u32())
        }

        // Incoming EventInfoReply
        val eventReplyBody = WireWriter().apply {
            uuid(agentId)
            u32(98765L)
            str1("DJ Nova")
            str1("Midnight Synthwave")
            str1("Live Music")
            str2("Live set under the stars")
            str1("2026-12-10 20:00")
            u32(1796932800L)
            u32(60L)
            u32(1L)
            u32(50L)
            str1("Soundstage")
            vec3d(256_192.0, 256_064.0, 34.5)
            u32(0x01L) // Moderate
        }.toByteArray()
        val decodedEvent = Messages.parse(Msg.EventInfoReply, eventReplyBody) as Incoming.EventInfoReply
        assertEquals(98765L, decodedEvent.info.eventId)
        assertEquals("Midnight Synthwave", decodedEvent.info.name)
        assertEquals("Soundstage", decodedEvent.info.simName)
        assertEquals(1000, decodedEvent.info.gridX)
        assertEquals(1000, decodedEvent.info.gridY)
        assertEquals(192f, decodedEvent.info.localX, 0.01f)
        assertEquals(64f, decodedEvent.info.localY, 0.01f)
        assertEquals(34.5f, decodedEvent.info.localZ, 0.01f)
        assertEquals("Moderate", decodedEvent.info.maturityLabel)

        // Outgoing JoinGroupRequest & Incoming JoinGroupReply
        val joinReq = Messages.joinGroupRequest(agentId, sessionId, groupId)
        assertEquals(Msg.JoinGroupRequest, joinReq.id)
        WireReader(joinReq.body).let { r ->
            assertEquals(agentId, r.uuid())
            assertEquals(sessionId, r.uuid())
            assertEquals(groupId, r.uuid())
        }
        val joinReplyBody = WireWriter().apply {
            uuid(agentId)
            uuid(groupId)
            bool(true)
        }.toByteArray()
        val decodedJoin = Messages.parse(Msg.JoinGroupReply, joinReplyBody) as Incoming.JoinGroupReply
        assertEquals(groupId, decodedJoin.groupId)
        assertTrue(decodedJoin.success)

        // Outgoing MapBlockRequest
        val blockReq = Messages.mapBlockRequest(agentId, sessionId, minX = 998, maxX = 1002, minY = 999, maxY = 1001)
        assertEquals(Msg.MapBlockRequest, blockReq.id)
        WireReader(blockReq.body).let { r ->
            assertEquals(agentId, r.uuid())
            assertEquals(sessionId, r.uuid())
            assertEquals(0L, r.u32()) // flags
            assertEquals(0L, r.u32()) // estateId
            assertEquals(false, r.bool()) // godlike
            assertEquals(998, r.u16())
            assertEquals(1002, r.u16())
            assertEquals(999, r.u16())
            assertEquals(1001, r.u16())
        }
    }

    @Test
    fun localGridServerServesMapServerUrlTerrainTileAndMapBlockUdpReplies() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-map").toFile()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).use { server ->
            server.start()
            val grid = Grid("local", "Linkpoint Local", server.endpoint.loginUrl)
            val login = LoginClient.login(http, LoginRequest(grid, "Mapper Resident", "local", deviceId = "dev-map"))

            // 1. Login advertises local map-server-url (never map.secondlife.com)
            val mapUrl = login.mapServerUrl
            assertNotNull("LocalGridServer must advertise map-server-url", mapUrl)
            assertTrue(mapUrl!!.startsWith("http://127.0.0.1:${server.endpoint.httpPort}/map"))
            assertFalse(mapUrl.contains("secondlife.com"))

            // 2. Tile URL for (1000, 1000) returns HTTP 200 PNG; water tile (1001, 1000) returns 404
            val tileUrl = MapTiles.tileUrl(1000, 1000, mapUrl)!!
            val tileResp = http.get(tileUrl)
            assertEquals(200, tileResp.status)
            assertTrue(tileResp.body.size > 64)
            assertEquals(0x89.toByte(), tileResp.body[0])
            assertEquals(0x50.toByte(), tileResp.body[1])

            val waterUrl = MapTiles.tileUrl(1001, 1000, mapUrl)!!
            val waterResp = http.get(waterUrl)
            assertEquals(404, waterResp.status)

            // 3. UDP MapBlockRequest reply
            DatagramSocket().use { socket ->
                socket.soTimeout = 1000
                val target = InetAddress.getByName(login.simIp)
                val agentId = UUID.fromString(login.agentId)
                val sessionId = UUID.fromString(login.sessionId)
                var seq = 1
                fun send(msg: Outgoing) {
                    val bytes = PacketCodec.encode(seq++, PacketFlags.RELIABLE, msg.id, msg.body)
                    socket.send(DatagramPacket(bytes, bytes.size, target, login.simPort))
                }
                send(Messages.useCircuitCode(login.circuitCode, sessionId, agentId))
                send(Messages.mapBlockRequest(agentId, sessionId, 999, 1001, 999, 1001))

                var gotBlock: MapBlockInfo? = null
                val buf = ByteArray(4096)
                val deadline = System.currentTimeMillis() + 2000L
                while (System.currentTimeMillis() < deadline && gotBlock == null) {
                    val dp = DatagramPacket(buf, buf.size)
                    runCatching { socket.receive(dp) }.onSuccess {
                        val pkt = PacketCodec.decode(dp.data.copyOf(dp.length))
                        if (pkt.messageId == Msg.MapBlockReply) {
                            val reply = Messages.parse(pkt.messageId, pkt.body) as? Incoming.MapBlocks
                            gotBlock = reply?.blocks?.firstOrNull { it.x == 1000 && it.y == 1000 }
                        }
                    }
                }
                assertNotNull("LocalGridServer must answer MapBlockRequest for (1000,1000)", gotBlock)
                assertEquals("Linkpoint Local", gotBlock!!.name)
                assertTrue(MapTiles.isBlockOnline(gotBlock))
            }
        }
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun parcelAndEventDirectoryInfoComputeCoordinatesCorrectly() {
        val parcel = ParcelDirectoryInfo(
            parcelId = UUID.randomUUID(),
            ownerId = UUID.randomUUID(),
            name = "Test Parcel",
            description = "Desc",
            actualArea = 512,
            billableArea = 512,
            flags = 0,
            globalX = 256_000f + 42f,
            globalY = 256_256f + 180f,
            globalZ = 24f,
            simName = "TestSim",
            snapshotId = Messages.NULL_UUID,
            dwell = 10f,
            salePrice = 0,
            auctionId = 0,
        )
        assertEquals(1000, parcel.gridX)
        assertEquals(1001, parcel.gridY)
        assertEquals(42f, parcel.localX, 0.01f)
        assertEquals(180f, parcel.localY, 0.01f)
        assertEquals(MapTiles.regionHandle(1000, 1001), parcel.regionHandle)

        val event = EventDirectoryInfo(
            eventId = 7L,
            creator = "Host",
            name = "Show",
            category = "Arts",
            description = "Desc",
            date = "Now",
            dateUtc = 0L,
            durationMinutes = 30L,
            cover = 0L,
            amount = 0L,
            simName = "TestSim",
            globalX = 256_512.0 + 100.0,
            globalY = 256_000.0 + 200.0,
            globalZ = 50.0,
            eventFlags = 0x02L,
        )
        assertEquals(1002, event.gridX)
        assertEquals(1000, event.gridY)
        assertEquals(100f, event.localX, 0.01f)
        assertEquals(200f, event.localY, 0.01f)
        assertEquals("Adult", event.maturityLabel)
    }

    @Test
    fun localGridServerSessionUpdatesTerrainVersionStateFlowAndIgnoresNonSentinelMapBlocksDuringLookup() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-session-map-race").toFile()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        try {
            LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).use { server ->
                server.start()
                val grid = Grid("local", "Linkpoint Local", server.endpoint.loginUrl)
                val login = LoginClient.login(http, LoginRequest(grid, "Terrain Watcher", "local", deviceId = "dev-terrain"))
                val session = ViewerSession(http = http, scope = scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)

                // 1. LayerData terrain patches from LocalGridServer increment terrainVersion StateFlow
                val _ = session.terrainVersion.awaitState(timeoutMs = 3_000L, what = "terrainVersion increment") { it > 0 }

                // 2. Canonical not-found sentinel (0, 0, "") fails teleport(regionName) cleanly
                val err = runCatching { session.teleport("DefinitelyMissingRegion", 128f, 128f, 25f) }.exceptionOrNull()
                assertNotNull("Expected unknown region teleport to fail", err)
                assertTrue(
                    "Expected not-found message, got: ${err?.message}",
                    err?.message?.contains("DefinitelyMissingRegion") == true,
                )

                session.logout()
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
        Unit
    }
}
