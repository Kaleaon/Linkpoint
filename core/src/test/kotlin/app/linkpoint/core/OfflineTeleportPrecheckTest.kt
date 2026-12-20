package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.TeleportMessages
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.tools.MapTiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class OfflineTeleportPrecheckTest {

    private val noopHttp = object : Http {
        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(200, ByteArray(0))

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(200, ByteArray(0))
    }

    private fun buildLogin(sim: FakeSim): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
        regionX = sim.gridX * 256,
        regionY = sim.gridY * 256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun teleportByNameFailsImmediatelyWithCodeNoHostWhenResolvedBlockIsOffline() = runBlocking {
        FakeSim(regionName = "OriginSim", gridX = 1000, gridY = 1000).use { sim ->
            sim.knownRegions += Triple("DownSim", 1005, 1005)
            sim.regionAccessByName["DownSim"] = 254

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val settleDelayCalls = AtomicInteger(0)
            val session = createTestViewerSession(
                http = noopHttp,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                settleDelay = { settleDelayCalls.incrementAndGet() },
            )
            try {
                session.connect(buildLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                session.teleport("DownSim", 128f, 128f, 30f)

                val tp = session.teleportSession.value
                assertNotNull("Failed teleport session must be populated", tp)
                assertEquals(TeleportPhase.FAILED, tp?.phase)
                assertEquals(TeleportMessages.CODE_NO_HOST, tp?.reasonCode)
                assertEquals("Offline region must not run settleChildren()", 0, settleDelayCalls.get())
                assertFalse(
                    "Offline region must not dispatch TeleportLocationRequest",
                    sim.received.contains(Msg.TeleportLocationRequest),
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun teleportByNameSendsTeleportLocationRequestWhenResolvedBlockIsOnline() = runBlocking {
        FakeSim(regionName = "OriginSim", gridX = 1000, gridY = 1000).use { sim ->
            sim.knownRegions += Triple("OnlineSim", 1006, 1006)
            sim.regionAccessByName["OnlineSim"] = 13

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val settleDelayCalls = AtomicInteger(0)
            val session = createTestViewerSession(
                http = noopHttp,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                settleDelay = { settleDelayCalls.incrementAndGet() },
            )
            try {
                session.connect(buildLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val expectedHandle = MapTiles.regionHandle(1006, 1006)
                val tpDeferred = scope.async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) {
                        sim.teleportRequestEvents.first { it == expectedHandle }
                    }
                }
                session.teleport("OnlineSim", 128f, 128f, 30f)

                val sentHandle = tpDeferred.await()
                assertEquals(expectedHandle, sentHandle)
                assertTrue("Online region teleport must run settleChildren()", settleDelayCalls.get() > 0)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun teleportByRegionHandleFailsImmediatelyForFreshOfflineBlockWithoutSettlingOrSending() = runBlocking {
        FakeSim(regionName = "OriginSim", gridX = 1000, gridY = 1000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val fakeNow = AtomicLong(1_000_000L)
            val settleDelayCalls = AtomicInteger(0)
            val session = createTestViewerSession(
                http = noopHttp,
                scope = scope,
                clock = { fakeNow.get() },
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                settleDelay = { settleDelayCalls.incrementAndGet() },
            )
            try {
                session.connect(buildLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val offlineBlock = MapBlockInfo(
                    x = 1010,
                    y = 1012,
                    name = "OfflineRegion",
                    access = 254,
                    regionFlags = 0L,
                    waterHeight = 20,
                    agents = 0,
                    mapImageId = Messages.NULL_UUID,
                )
                sim.pushMapBlocks(offlineBlock)
                withTimeout(5_000L) {
                    session.mapBlocks.first { (1010 to 1012) in it }
                }

                val offlineHandle = MapTiles.regionHandle(1010, 1012)
                val started = session.teleportByRegionHandle(
                    regionHandle = offlineHandle,
                    x = 64f,
                    y = 96f,
                    z = 25f,
                    destinationLabel = "OfflineRegion (64, 96, 25)",
                )

                assertFalse("Fresh offline region handle must return false", started)
                val tp = session.teleportSession.value
                assertNotNull(tp)
                assertEquals("OfflineRegion (64, 96, 25)", tp?.destination)
                assertEquals(TeleportPhase.FAILED, tp?.phase)
                assertEquals(TeleportMessages.CODE_NO_HOST, tp?.reasonCode)

                delay(150)
                assertEquals("Fresh offline handle must not run settleChildren()", 0, settleDelayCalls.get())
                assertFalse(
                    "Fresh offline handle must not send TeleportLocationRequest",
                    sim.received.contains(Msg.TeleportLocationRequest),
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun teleportByRegionHandleSendsNormallyForOnlineBlock() = runBlocking {
        assertHandleTeleportDispatches(
            targetX = 1020,
            targetY = 1020,
            blockToPush = MapBlockInfo(1020, 1020, "OnlineRegion", access = 13, regionFlags = 0L, waterHeight = 20, agents = 3, mapImageId = Messages.NULL_UUID),
            advanceClockMs = 0L,
        )
    }

    @Test
    fun teleportByRegionHandleSendsNormallyForMissingBlock() = runBlocking {
        assertHandleTeleportDispatches(
            targetX = 1099,
            targetY = 1099,
            blockToPush = null,
            advanceClockMs = 0L,
        )
    }

    @Test
    fun teleportByRegionHandleSendsNormallyForStaleOfflineBlock() = runBlocking {
        assertHandleTeleportDispatches(
            targetX = 1021,
            targetY = 1021,
            blockToPush = MapBlockInfo(1021, 1021, "StaleOfflineRegion", access = 254, regionFlags = 0L, waterHeight = 20, agents = 0, mapImageId = Messages.NULL_UUID),
            advanceClockMs = MapTiles.REGION_HEALTH_FRESHNESS_MS + 1L,
        )
    }

    private suspend fun assertHandleTeleportDispatches(
        targetX: Int,
        targetY: Int,
        blockToPush: MapBlockInfo?,
        advanceClockMs: Long,
    ) {
        FakeSim(regionName = "OriginSim", gridX = 1000, gridY = 1000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val fakeNow = AtomicLong(2_000_000L)
            val settleDelayCalls = AtomicInteger(0)
            val session = createTestViewerSession(
                http = noopHttp,
                scope = scope,
                clock = { fakeNow.get() },
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                settleDelay = { settleDelayCalls.incrementAndGet() },
            )
            try {
                session.connect(buildLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                if (blockToPush != null) {
                    sim.pushMapBlocks(blockToPush)
                    withTimeout(5_000L) {
                        session.mapBlocks.first { (blockToPush.x to blockToPush.y) in it }
                    }
                }
                if (advanceClockMs > 0L) {
                    val _ = fakeNow.addAndGet(advanceClockMs)
                }

                val targetHandle = MapTiles.regionHandle(targetX, targetY)
                val tpDeferred = scope.async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) {
                        sim.teleportRequestEvents.first { it == targetHandle }
                    }
                }
                assertTrue(
                    session.teleportByRegionHandle(targetHandle, 128f, 128f, 30f, "TargetRegion"),
                )
                assertEquals(targetHandle, tpDeferred.await())
                assertTrue("Normal teleport must invoke settleChildren()", settleDelayCalls.get() > 0)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
