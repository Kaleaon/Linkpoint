package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.DeterministicFaultEngine
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.mock.MockNetworkFaultProfile
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.UrlConnectionHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

/**
 * Canonical [MockGrid] network-resilience, latency, and seeded fault-profile test suite.
 *
 * Consolidates loopback baseline, deterministic burst loss, and seeded mobile network
 * impairment profiles (Wi-Fi, LTE, congested 5G) into a single event-driven suite using
 * [EventDrivenTestHarness].
 */
class MockGridNetworkResilienceTest {

    @Test
    fun defaultMockGridHasZeroImpairmentAndTightLoopbackBounds(): Unit = runBlocking {
        MockGrid().start().use { grid ->
            assertEquals(0L, grid.udpDelayMs)
            assertEquals(0L, grid.httpCapabilityDelayMs)
            assertEquals(0, grid.udpBurstDropCount)
            assertNull(grid.networkFaultProfile)
            assertEquals(0, grid.droppedUdpPacketsCount.get())
            assertEquals(0, grid.droppedDownlinkUdpPacketsCount.get())
            assertEquals(0L, grid.throttledHttpBytesTotal.get())

            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                circuitFactory = { circuitScope, host, port ->
                    Circuit(
                        scope = circuitScope,
                        remote = InetSocketAddress(EndpointPolicy.ALLOW_LOCAL.resolveAndValidate(host).first(), port),
                        pingIntervalMs = 60L,
                        pingTimeoutMs = 500L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                },
            )
            try {
                val loginStartMs = System.currentTimeMillis()
                val loginResult = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "loopback-clean"),
                )
                session.connect(loginResult)
                val _ = session.region.awaitStateValue(what = "region handshake") { it?.takeIf { r -> r.name == grid.regionName } }
                val loginToConnectedMs = System.currentTimeMillis() - loginStartMs
                assertTrue("Expected login-to-connected < 2000ms, got ${loginToConnectedMs}ms", loginToConnectedMs < 2_000L)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val circuit = requireNotNull(session.currentCircuit) { "Expected active circuit after connect" }
                awaitMeasuredPingRtt(grid, circuit, what = "StartPingCheck RTT on default MockGrid")

                assertTrue("Expected CompletePingCheck RTT >= 0ms, got ${circuit.lastPingRttMs}ms", circuit.lastPingRttMs >= 0L)
                assertTrue("Expected clean loopback RTT < 150ms, got ${circuit.lastPingRttMs}ms", circuit.lastPingRttMs < 150L)
                assertEquals("Expected zero packet loss on clean MockGrid", 0f, circuit.packetLossRatio, 0.0001f)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun fixedUdpAndHttpCapabilityDelayInjectionRespectsTightBounds(): Unit = runBlocking {
        val injectedUdpDelayMs = 45L
        val injectedHttpDelayMs = 40L
        MockGrid(
            udpDelayMs = injectedUdpDelayMs,
            httpCapabilityDelayMs = injectedHttpDelayMs,
        ).start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                circuitFactory = { circuitScope, host, port ->
                    Circuit(
                        scope = circuitScope,
                        remote = InetSocketAddress(EndpointPolicy.ALLOW_LOCAL.resolveAndValidate(host).first(), port),
                        pingIntervalMs = 60L,
                        pingTimeoutMs = 1_500L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                },
            )
            try {
                val loginResult = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "delay-test"),
                )
                session.connect(loginResult)
                val _ = session.capabilities.awaitStateValue(what = "capabilities") {
                    it.takeIf { caps -> "FetchInventoryDescendents2" in caps }
                }

                val circuit = requireNotNull(session.currentCircuit) { "Expected active circuit" }
                awaitMeasuredPingRtt(grid, circuit, what = "StartPingCheck RTT under UDP delay")

                assertTrue(
                    "Expected lastPingRttMs >= 30ms with ${injectedUdpDelayMs}ms injected UDP delay, got ${circuit.lastPingRttMs}ms",
                    circuit.lastPingRttMs >= 30L,
                )
                assertTrue(
                    "Expected lastPingRttMs < 1000ms, got ${circuit.lastPingRttMs}ms",
                    circuit.lastPingRttMs < 1_000L,
                )

                val capStartMs = System.currentTimeMillis()
                session.fetchInventoryFolder(MockGrid.INV_TEXTURES)
                val capElapsedMs = System.currentTimeMillis() - capStartMs
                assertTrue(
                    "Expected capability fetch >= 25ms with ${injectedHttpDelayMs}ms HTTP delay, got ${capElapsedMs}ms",
                    capElapsedMs >= 25L,
                )
                assertTrue(
                    "Expected capability fetch < 1000ms, got ${capElapsedMs}ms",
                    capElapsedMs < 1_000L,
                )
                assertTrue(MockGrid.INV_TEXTURES in session.inventory.value.loaded)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun deterministicBurstPacketDropRecoversReliablePacketAndReportsPacketLossRatio(): Unit = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                circuitFactory = { circuitScope, host, port ->
                    Circuit(
                        scope = circuitScope,
                        remote = InetSocketAddress(EndpointPolicy.ALLOW_LOCAL.resolveAndValidate(host).first(), port),
                        resendIntervalMs = 50L,
                        maxResends = 5,
                        ackIntervalMs = 20L,
                        pingIntervalMs = 10_000L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                },
            )
            try {
                val loginResult = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "burst-recover"),
                )
                session.connect(loginResult)
                val _ = session.region.awaitStateValue(what = "region handshake") { it?.takeIf { r -> r.name == grid.regionName } }

                val circuit = requireNotNull(session.currentCircuit) { "Expected active circuit" }
                val lostMessages = circuit.lost.recordIn(scope)

                // Drop the first 2 transmissions of ChatFromViewer; the 3rd (2nd resend) must succeed.
                grid.injectUdpBurstDrop(count = 2, messageIds = setOf(Msg.ChatFromViewer))
                session.sendChat("burst recovery payload")

                grid.awaitCondition(what = "2 burst-dropped ChatFromViewer packets") {
                    it.droppedUdpPacketsCount.get() >= 2
                }
                val echo = session.chat.awaitStateValue(what = "chat echo after burst recovery") {
                    it.firstOrNull { line -> line.text == "you said: burst recovery payload" }
                }
                assertEquals("you said: burst recovery payload", echo.text)
                assertEquals(2, grid.droppedUdpPacketsCount.get())
                assertEquals(0, grid.udpBurstDropCount)
                assertTrue("Expected packetLossRatio > 0 after 2 resends, got ${circuit.packetLossRatio}", circuit.packetLossRatio > 0f)
                assertTrue("Expected packetLossRatio <= 0.60, got ${circuit.packetLossRatio}", circuit.packetLossRatio <= 0.60f)
                assertFalse("Reliable ChatFromViewer should recover without emitting lost", Msg.ChatFromViewer in lostMessages.value)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun sustainedBurstDropExceedingMaxResendsEmitsLostAndRaisesPacketLossRatio(): Unit = runBlocking {
        MockGrid().start().use { grid ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val circuit = Circuit(
                scope = scope,
                remote = InetSocketAddress("127.0.0.1", grid.udpPort),
                resendIntervalMs = 35L,
                maxResends = 2,
                ackIntervalMs = 20L,
                pingIntervalMs = 0L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val lostMessages = circuit.lost.recordIn(scope)
            circuit.start()
            try {
                grid.injectUdpBurstDrop(count = 10, messageIds = setOf(Msg.ChatFromViewer))
                circuit.send(Outgoing(Msg.ChatFromViewer, ByteArray(4), reliable = true))

                val _ = lostMessages.awaitState(what = "ChatFromViewer emitted on circuit.lost") {
                    Msg.ChatFromViewer in it
                }
                assertTrue(
                    "Expected at least 3 dropped attempts (initial + 2 resends), got ${grid.droppedUdpPacketsCount.get()}",
                    grid.droppedUdpPacketsCount.get() >= 3,
                )
                assertTrue("Expected packetLossRatio > 0 on unrecoverable burst loss, got ${circuit.packetLossRatio}", circuit.packetLossRatio > 0f)
            } finally {
                circuit.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun deterministicFaultEngineReplaysIdenticalSequencesAcrossWifiLteAndCongested5G() {
        val profiles = listOf(
            MockNetworkFaultProfile.wifi(seed = 1001L),
            MockNetworkFaultProfile.lte(seed = 2002L),
            MockNetworkFaultProfile.congested5G(seed = 3003L),
        )

        val avgUplinkDelayByProfile = mutableMapOf<String, Double>()
        val dropCountByProfile = mutableMapOf<String, Int>()
        val avgHttpDelayByProfile = mutableMapOf<String, Double>()

        for (profile in profiles) {
            val engineA = DeterministicFaultEngine(profile)
            val engineB = DeterministicFaultEngine(profile)
            val engineDifferentSeed = DeterministicFaultEngine(profile.copy(seed = profile.seed + 99L))

            val seqA = (0 until 400).map { engineA.nextUplinkDecision(packetBytes = 1024) }
            val seqB = (0 until 400).map { engineB.nextUplinkDecision(packetBytes = 1024) }
            val seqDiff = (0 until 400).map { engineDifferentSeed.nextUplinkDecision(packetBytes = 1024) }

            assertEquals("Identical seed must replay identical uplink decisions for ${profile.name}", seqA, seqB)
            assertNotEquals("Different seed must produce a distinct sequence for ${profile.name}", seqA, seqDiff)

            val downlinkA = (0 until 400).map { engineA.nextDownlinkDecision(packetBytes = 512, messageId = Msg.ChatFromSimulator) }
            val downlinkB = (0 until 400).map { engineB.nextDownlinkDecision(packetBytes = 512, messageId = Msg.ChatFromSimulator) }
            assertEquals("Identical seed must replay identical downlink decisions for ${profile.name}", downlinkA, downlinkB)

            val httpA = (0 until 100).map { engineA.nextHttpDecision(responseBytes = 32_768).delayMs }
            val httpB = (0 until 100).map { engineB.nextHttpDecision(responseBytes = 32_768).delayMs }
            assertEquals("Identical seed must replay identical HTTP delays for ${profile.name}", httpA, httpB)

            // Verify per-stream Random independence: interleaving downlink/HTTP calls must not alter uplink decisions.
            val engineInterleaved = DeterministicFaultEngine(profile)
            val seqInterleaved = (0 until 400).map {
                val _ = engineInterleaved.nextDownlinkDecision(packetBytes = 256, messageId = Msg.ChatFromSimulator)
                val _ = engineInterleaved.nextHttpDecision(responseBytes = 4_096)
                engineInterleaved.nextUplinkDecision(packetBytes = 1024)
            }
            assertEquals("Interleaving downlink/HTTP must not perturb uplink stream for ${profile.name}", seqA, seqInterleaved)

            // Exempt handshake messages must never be dropped on downlink.
            repeat(200) {
                assertFalse(
                    "Exempt RegionHandshake must never be dropped on downlink",
                    engineA.nextDownlinkDecision(packetBytes = 256, messageId = Msg.RegionHandshake).drop,
                )
            }

            avgUplinkDelayByProfile[profile.name] = seqA.map { it.delayMs }.average()
            dropCountByProfile[profile.name] = seqA.count { it.drop } + downlinkA.count { it.drop }
            avgHttpDelayByProfile[profile.name] = httpA.average()
        }

        // Verify progressive impairment ordering across Wi-Fi -> LTE -> congested 5G.
        assertTrue(
            "Expected LTE avg delay > Wi-Fi avg delay: $avgUplinkDelayByProfile",
            avgUplinkDelayByProfile.getValue("lte") > avgUplinkDelayByProfile.getValue("wifi"),
        )
        assertTrue(
            "Expected congested-5g avg delay > LTE avg delay: $avgUplinkDelayByProfile",
            avgUplinkDelayByProfile.getValue("congested-5g") > avgUplinkDelayByProfile.getValue("lte"),
        )
        assertTrue(
            "Expected congested-5g drops > Wi-Fi drops: $dropCountByProfile",
            dropCountByProfile.getValue("congested-5g") > dropCountByProfile.getValue("wifi"),
        )
        assertTrue(
            "Expected congested-5g HTTP throttle delay > Wi-Fi HTTP throttle delay: $avgHttpDelayByProfile",
            avgHttpDelayByProfile.getValue("congested-5g") > avgHttpDelayByProfile.getValue("wifi"),
        )

        // Verify two-state Gilbert-Elliott model produces consecutive burst drops on congested 5G.
        val burstEngine = DeterministicFaultEngine(MockNetworkFaultProfile.congested5G(seed = 3003L))
        val decisions = (0 until 500).map { burstEngine.nextUplinkDecision(packetBytes = 512).drop }
        var maxRun = 0
        var currentRun = 0
        for (dropped in decisions) {
            if (dropped) {
                currentRun++
                if (currentRun > maxRun) maxRun = currentRun
            } else {
                currentRun = 0
            }
        }
        assertTrue("Expected Gilbert-Elliott burst length >= 2 on congested-5g, got $maxRun", maxRun >= 2)
    }

    @Test
    fun wifiFaultProfileSupportsLoginChatAndInventoryFetchOverLoopback(): Unit = runBlocking {
        MockGrid(
            networkFaultProfile = MockNetworkFaultProfile.wifi(seed = 101L),
        ).start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                circuitFactory = { circuitScope, host, port ->
                    Circuit(
                        scope = circuitScope,
                        remote = InetSocketAddress(EndpointPolicy.ALLOW_LOCAL.resolveAndValidate(host).first(), port),
                        resendIntervalMs = 70L,
                        maxResends = 6,
                        pingIntervalMs = 45L,
                        pingTimeoutMs = 2_000L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                },
            )
            try {
                val loginResult = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "wifi-profile"),
                )
                session.connect(loginResult)
                val _ = session.region.awaitStateValue(what = "region handshake under Wi-Fi profile") {
                    it?.takeIf { r -> r.name == grid.regionName }
                }
                val _ = session.capabilities.awaitStateValue(what = "capabilities under Wi-Fi profile") {
                    it.takeIf { caps -> "FetchInventoryDescendents2" in caps }
                }

                val circuit = requireNotNull(session.currentCircuit) { "Expected active circuit under Wi-Fi profile" }
                awaitMeasuredPingRtt(grid, circuit, what = "StartPingCheck RTT under Wi-Fi profile")
                assertTrue("Expected Wi-Fi RTT < 1000ms, got ${circuit.lastPingRttMs}ms", circuit.lastPingRttMs < 1_000L)

                session.sendChat("wifi resilience check")
                grid.awaitCondition(what = "reliable chat uplink receipt under Wi-Fi profile") {
                    "wifi resilience check" in it.chatReceived
                }

                session.fetchInventoryFolder(MockGrid.INV_TEXTURES)
                assertTrue(MockGrid.INV_TEXTURES in session.inventory.value.loaded)
                assertTrue("Expected throttled HTTP byte counter > 0", grid.throttledHttpBytesTotal.get() > 0L)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun lteFaultProfileRecoversReliableChatAndAppliesBandwidthThrottling(): Unit = runBlocking {
        MockGrid(
            networkFaultProfile = MockNetworkFaultProfile.lte(seed = 202L),
        ).start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                circuitFactory = { circuitScope, host, port ->
                    Circuit(
                        scope = circuitScope,
                        remote = InetSocketAddress(EndpointPolicy.ALLOW_LOCAL.resolveAndValidate(host).first(), port),
                        resendIntervalMs = 80L,
                        maxResends = 8,
                        ackIntervalMs = 25L,
                        pingIntervalMs = 150L,
                        pingTimeoutMs = 2_500L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                },
            )
            try {
                val loginResult = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "lte-profile"),
                )
                session.connect(loginResult)
                val _ = session.region.awaitStateValue(what = "region handshake under LTE profile") {
                    it?.takeIf { r -> r.name == grid.regionName }
                }
                val _ = session.capabilities.awaitStateValue(what = "capabilities under LTE profile") {
                    it.takeIf { caps -> "FetchInventoryDescendents2" in caps }
                }

                session.sendChat("lte resilience check")
                grid.awaitCondition(what = "reliable chat uplink receipt under LTE profile") {
                    "lte resilience check" in it.chatReceived
                }

                session.fetchInventoryFolder(MockGrid.INV_TEXTURES)
                assertTrue(MockGrid.INV_TEXTURES in session.inventory.value.loaded)
                assertTrue("Expected LTE HTTP bandwidth throttling bytes > 0", grid.throttledHttpBytesTotal.get() > 0L)
                assertTrue("Expected LTE injected HTTP delay > 0", grid.lastInjectedHttpDelayMs.get() > 0L)
                assertTrue("Expected LTE injected UDP delay > 0", grid.lastInjectedUdpDelayMs.get() > 0L)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun congested5GFaultProfileExercisesBurstLossDownlinkDropsAndBandwidthThrottling(): Unit = runBlocking {
        MockGrid(
            networkFaultProfile = MockNetworkFaultProfile.congested5G(seed = 303L),
        ).start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                circuitFactory = { circuitScope, host, port ->
                    Circuit(
                        scope = circuitScope,
                        remote = InetSocketAddress(EndpointPolicy.ALLOW_LOCAL.resolveAndValidate(host).first(), port),
                        resendIntervalMs = 90L,
                        maxResends = 10,
                        ackIntervalMs = 25L,
                        pingIntervalMs = 200L,
                        pingTimeoutMs = 4_000L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                },
            )
            try {
                val loginResult = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "5g-profile"),
                )
                session.connect(loginResult)
                val _ = session.region.awaitStateValue(what = "region handshake under congested 5G profile") {
                    it?.takeIf { r -> r.name == grid.regionName }
                }
                val _ = session.capabilities.awaitStateValue(what = "capabilities under congested 5G profile") {
                    it.takeIf { caps -> "FetchInventoryDescendents2" in caps }
                }

                // Send several reliable chat messages to exercise uplink/downlink jitter and Gilbert-Elliott bursts.
                val expectedMessages = (1..6).map { "5g burst message $it" }
                for (message in expectedMessages) {
                    session.sendChat(message)
                }
                grid.awaitCondition(what = "all 6 reliable chat uplinks received under congested 5G") {
                    expectedMessages.all { message -> message in it.chatReceived }
                }

                session.fetchInventoryFolder(MockGrid.INV_TEXTURES)
                assertTrue(MockGrid.INV_TEXTURES in session.inventory.value.loaded)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertTrue(
                    "Expected congested-5g downlink drops > 0, got ${grid.droppedDownlinkUdpPacketsCount.get()}",
                    grid.droppedDownlinkUdpPacketsCount.get() > 0,
                )
                assertTrue("Expected congested-5g HTTP throttle bytes > 0", grid.throttledHttpBytesTotal.get() > 0L)
                assertTrue("Expected congested-5g injected HTTP delay > 0", grid.lastInjectedHttpDelayMs.get() > 0L)
                assertTrue("Expected congested-5g injected UDP delay > 0", grid.lastInjectedUdpDelayMs.get() > 0L)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    /**
     * Awaits a completed `StartPingCheck` -> `CompletePingCheck` round-trip whose RTT was recorded
     * by [Circuit], waking on [MockGrid.activityVersion].
     */
    private suspend fun awaitMeasuredPingRtt(grid: MockGrid, circuit: Circuit, what: String) {
        grid.awaitCondition(what = what) {
            it.packetsReceived.contains(Msg.StartPingCheck) && circuit.lastPongAt > 0L && circuit.lastPingRttMs >= 0L
        }
    }
}
