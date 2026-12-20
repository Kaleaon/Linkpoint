package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptControlState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.FollowCamParam
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Teleport and region crossing against two loopback simulators. The viewer learns about both through the
 * event queue capability, so a scripted HTTP fake serves the seed capabilities and the event queues.
 */
class RegionSwitchTest {
    private val loopback = byteArrayOf(127, 0, 0, 1)

    /** Seed capabilities and Channel-backed event queues for any number of fake simulators, keyed by a name. */
    private class Caps {
        private val queues = ScriptedEventQueues()

        fun queue(sim: String): ScriptedEventQueue = queues.queue(sim)

        fun seed(sim: String) = "http://caps.test/$sim/seed"

        fun eq(sim: String) = "http://caps.test/$sim/eq"

        fun http() = FakeHttp { url, _ ->
            val sim = url.removePrefix("http://caps.test/").substringBefore('/')
            when {
                url.endsWith("/seed") -> {
                    HttpResponse(200, Llsd.toXml(mapOf("EventQueueGet" to eq(sim))).toByteArray())
                }

                url.endsWith("/eq") -> {
                    queue(sim).pollResponse()
                }

                else -> {
                    HttpResponse(404, ByteArray(0))
                }
            }
        }
    }

    private fun login(
        sim: FakeSim,
        seed: String,
    ) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seed,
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

    private fun simEvent(
        name: String,
        key: String,
        sim: FakeSim,
        seed: String,
    ) = mapOf(
        "message" to name,
        "body" to
            mapOf(
                key to
                    listOf(mapOf("SimIP" to loopback, "SimPort" to sim.socket.localPort, "SeedCapability" to seed)),
            ),
    )

    @Test fun teleportByNameMovesTheSessionToTheNewRegion() = runBlocking {
        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("Elsewhere", 2000, 2001).use { target ->
                origin.knownRegions += Triple("Elsewhere", 2000, 2001)
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s =
                    ViewerSession(
                        caps.http(),
                        scope,
                        eventQueueBaseBackoffMs = 20L,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                        arrivalGraceMs = 0L,
                    )
                val notices = s.notices.recordIn(scope)
                s.connect(login(origin, caps.seed("origin")))
                val _ = s.region.awaitStateValue(what = "Origin region") { it?.takeIf { r -> r.name == "Origin" } }
                val firstCircuit = s.currentCircuit

                s.teleport("elsewhere") // lookup is case-insensitive
                val _ = origin.awaitTeleportRequest()
                assertEquals(listOf((2000L * 256 shl 32) or (2001L * 256)), origin.teleportRequests.toList())

                // A TeleportFinish without a usable Info block must not break the session.
                caps.queue("origin").add(
                    mapOf(
                        "message" to "TeleportFinish",
                        "body" to mapOf("Info" to emptyList<Any>()),
                    ),
                )
                caps.queue("origin").add(simEvent("TeleportFinish", "Info", target, caps.seed("target")))

                val region = s.region.awaitStateValue(what = "Elsewhere region") { it?.takeIf { r -> r.name == "Elsewhere" } }
                assertEquals(
                    (2000L * 256 shl 32) or (2001L * 256),
                    s.region.awaitStateValue(what = "Elsewhere handle") {
                        it?.handle?.takeIf { h -> h != 0L }
                    },
                )
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertNotNull(region)
                assertTrue(target.received.contains(Msg.UseCircuitCode))
                assertTrue(target.received.contains(Msg.CompleteAgentMovement))
                assertNotSame(firstCircuit, s.currentCircuit)
                val _ = s.capabilities.awaitStateValue(what = "target EventQueueGet") { it["EventQueueGet"]?.takeIf { eq -> eq == caps.eq("target") } }
                val _ = s.scene.awaitObject(5) // objects streamed by the new region are kept
                val _ = notices.awaitState(what = "Teleport notice") { list -> list.any { it is ViewerNotice.Teleport } }
                assertTrue("no error notices expected: ${notices.value}", notices.value.none { it is ViewerNotice.Error })

                // Chat now goes to the new simulator, not the old one.
                s.sendChat("after the jump")
                val _ = target.awaitChat { it == "after the jump" }
                assertTrue(origin.chatSeen.isEmpty())
                s.logout()
                scope.cancel()
            }
        }
    }

    @Test fun teleportToUnknownRegionThrowsAndStaysPut() = runBlocking {
        FakeSim("Origin").use { origin ->
            val caps = Caps()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s =
                ViewerSession(
                    caps.http(),
                    scope,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            s.connect(login(origin, caps.seed("origin")))
            val ex =
                try {
                    s.teleport("Nowhere")
                    null
                } catch (e: IllegalArgumentException) {
                    e
                }
            assertNotNull(ex)
            assertTrue(ex!!.message!!.contains("Nowhere"))
            delay(50) // a stray request would have reached the fake by now
            assertTrue(origin.teleportRequests.isEmpty())
            assertEquals(ConnectionState.CONNECTED, s.state.value)
            s.logout()
            scope.cancel()
        }
    }

    @Test fun crossingIntoANeighbourSwitchesCircuitAndClearsNearby() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s =
                    ViewerSession(
                        caps.http(),
                        scope,
                        eventQueueBaseBackoffMs = 20L,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                    )
                s.connect(login(west, caps.seed("west")))
                val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }
                val _ = s.scene.awaitObject(5)

                caps.queue("west").add(simEvent("CrossedRegion", "RegionData", east, caps.seed("east")))

                val _ = s.region.awaitStateValue(what = "East region") { it?.takeIf { r -> r.name == "East" } }
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertEquals(
                    (1001L * 256 shl 32) or (1001L * 256),
                    s.region.awaitStateValue(what = "East handle") {
                        it?.handle?.takeIf { h -> h != 0L }
                    },
                )
                assertTrue(east.received.contains(Msg.UseCircuitCode))
                val _ = s.capabilities.awaitStateValue(what = "east EventQueueGet") { it["EventQueueGet"]?.takeIf { eq -> eq == caps.eq("east") } }
                s.sendChat("crossed")
                val _ = east.awaitChat { it == "crossed" }
                assertTrue(west.chatSeen.isEmpty())
                s.logout()
                scope.cancel()
            }
        }
    }

    private fun lureIm(
        sim: FakeSim,
        lureId: UUID,
    ) = sim.inject(
        Outgoing(
            Msg.ImprovedInstantMessage,
            WireWriter()
                .uuid(UUID(7, 7))
                .uuid(UUID(0, 0))
                .bool(
                    false,
                ).uuid(
                    sim.agent,
                ).u32(
                    0,
                ).uuid(
                    UUID(0, 0),
                ).vec3(
                    0f,
                    0f,
                    0f,
                ).u8(
                    0,
                ).u8(
                    22,
                ).uuid(
                    lureId,
                ).u32(0)
                .str1("Visiting Avatar")
                .str2("Join me at the beach")
                .bin2(ByteArray(0))
                .u32(0)
                .toByteArray(),
            true,
        ),
    )

    @Test fun acceptingALureSendsTheLureIdAndFollowsTheTeleport() = runBlocking {
        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("Beach", 3000, 3001).use { beach ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s =
                    ViewerSession(
                        caps.http(),
                        scope,
                        eventQueueBaseBackoffMs = 20L,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                        arrivalGraceMs = 0L,
                    )
                s.connect(login(origin, caps.seed("origin")))
                val _ = s.region.awaitStateValue(what = "Origin region") { it?.takeIf { r -> r.name == "Origin" } }

                val lureId = UUID.randomUUID()
                lureIm(origin, lureId)
                val offer =
                    s.offers.awaitStateValue(what = "Lure offer") { list ->
                        list.filterIsInstance<PendingOffer.Lure>().firstOrNull()
                    }
                assertEquals(lureId, offer.id)
                assertEquals("Join me at the beach", offer.text)
                assertEquals("Visiting Avatar", offer.fromName)
                assertTrue(
                    s.chat.value.any {
                        it.kind == ChatKind.SYSTEM &&
                            it.text.contains("offered you a teleport")
                    },
                )

                s.acceptOffer(offer)
                assertTrue("accepted offer is removed", s.offers.value.isEmpty())
                val _ = origin.awaitState(what = "lure request") { it.lureRequests.firstOrNull() }
                assertEquals(listOf(lureId), origin.lureRequests.toList())

                caps.queue("origin").add(simEvent("TeleportFinish", "Info", beach, caps.seed("beach")))
                val _ = s.region.awaitStateValue(what = "Beach region") { it?.takeIf { r -> r.name == "Beach" } }
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                s.logout()
                scope.cancel()
            }
        }
    }

    @Test fun decliningALureSendsNothingAndDropsTheOffer() = runBlocking {
        FakeSim("Origin").use { origin ->
            val caps = Caps()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s =
                ViewerSession(
                    caps.http(),
                    scope,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            s.connect(login(origin, caps.seed("origin")))
            lureIm(origin, UUID.randomUUID())
            val offer = s.offers.awaitStateValue(what = "pending offer") { it.firstOrNull() }
            s.declineOffer(offer)
            assertTrue(s.offers.value.isEmpty())
            delay(50)
            assertTrue(origin.lureRequests.isEmpty())
            s.logout()
            scope.cancel()
        }
    }

    @Test fun teleportHomeSendsAnAllZeroLandmarkAndFollowsTheTeleport() = runBlocking {
        FakeSim("Away", 1000, 1001).use { away ->
            FakeSim("Home", 500, 501).use { home ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s =
                    ViewerSession(
                        caps.http(),
                        scope,
                        eventQueueBaseBackoffMs = 20L,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                        arrivalGraceMs = 0L,
                    )
                s.connect(login(away, caps.seed("away")))
                val _ = s.region.awaitStateValue(what = "Away region") { it?.takeIf { r -> r.name == "Away" } }

                s.teleportHome()
                val _ = away.awaitState(what = "landmark request") { it.landmarkRequests.firstOrNull() }
                assertEquals(listOf(UUID(0, 0)), away.landmarkRequests.toList())

                caps.queue("away").add(simEvent("TeleportFinish", "Info", home, caps.seed("home")))
                val _ = s.region.awaitStateValue(what = "Home region") { it?.takeIf { r -> r.name == "Home" } }
                assertEquals(
                    (500L * 256 shl 32) or (501L * 256),
                    s.region.awaitStateValue(what = "Home handle") {
                        it?.handle?.takeIf { h -> h != 0L }
                    },
                )
                s.logout()
                scope.cancel()
            }
        }
    }

    @Test fun teleportFailureIsReportedAndTheSessionStaysInThePlace() = runBlocking {
        FakeSim("Origin").use { origin ->
            val caps = Caps()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s =
                ViewerSession(
                    caps.http(),
                    scope,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(scope)
            s.connect(login(origin, caps.seed("origin")))
            val _ = s.region.awaitStateValue(what = "Origin region") { it?.takeIf { r -> r.name == "Origin" } }
            origin.inject(
                Outgoing(
                    Msg.TeleportFailed,
                    WireWriter()
                        .uuid(origin.agent)
                        .str1("Region is full")
                        .u8(0)
                        .toByteArray(),
                    true,
                ),
            )
            val err = notices.awaitStateValue(what = "TeleportFailed error notice") { list -> list.filterIsInstance<ViewerNotice.Error>().firstOrNull() }
            assertTrue(err.toString(), err.toString().contains("Region is full"))
            assertEquals(ConnectionState.CONNECTED, s.state.value)
            assertEquals("Origin", s.region.value?.name)
            s.logout()
            scope.cancel()
        }
    }

    @Test fun teleportHomeAndLureRequireAConnection() {
        val s =
            ViewerSession(
                Caps().http(),
                CoroutineScope(Dispatchers.Default),
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
        assertThrows(IllegalStateException::class.java) { s.teleportHome() }
        assertThrows(
            IllegalStateException::class.java,
        ) { s.acceptOffer(PendingOffer.Lure(UUID.randomUUID(), "x", "y")) }
    }

    private fun enableSimulator(sim: FakeSim) = mapOf(
        "message" to "EnableSimulator",
        "body" to
            mapOf(
                "SimulatorInfo" to
                    listOf(mapOf("Handle" to ByteArray(8), "IP" to loopback, "Port" to sim.socket.localPort)),
            ),
    )

    @Test fun anAnnouncedNeighbourGetsACircuitAndIsPromotedOnCrossing() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s =
                    ViewerSession(
                        caps.http(),
                        scope,
                        eventQueueBaseBackoffMs = 20L,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                    )
                s.connect(login(west, caps.seed("west")))
                val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }
                assertTrue("no circuit to the neighbour before it is announced", east.received.isEmpty())

                // The grid announces the neighbour (twice, as grids do): we open exactly one child circuit.
                caps.queue("west").add(enableSimulator(east))
                caps.queue("west").add(enableSimulator(east))
                val _ = east.awaitPacket(Msg.UseCircuitCode)
                delay(300)
                assertEquals(1, east.circuitCodeCount)
                assertFalse(
                    "a child circuit is not a region entry",
                    east.received.contains(Msg.CompleteAgentMovement),
                )
                assertEquals("still in the west", "West", s.region.value?.name)

                caps.queue("west").add(simEvent("CrossedRegion", "RegionData", east, caps.seed("east")))
                val _ = s.region.awaitStateValue(what = "East region") { it?.takeIf { r -> r.name == "East" } }
                assertEquals("the crossing reused the child circuit", 1, east.circuitCodeCount)
                assertTrue(east.received.contains(Msg.CompleteAgentMovement))
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                s.sendChat("over the line")
                val _ = east.awaitChat { it == "over the line" }
                s.logout()
                scope.cancel()
            }
        }
    }

    @Test fun neighboursAreDroppedWhenTheSessionEnds() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s =
                    ViewerSession(
                        caps.http(),
                        scope,
                        eventQueueBaseBackoffMs = 20L,
                        pingIntervalMs = 100L,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                    )
                s.connect(login(west, caps.seed("west")))
                caps.queue("west").add(enableSimulator(east))
                val _ = east.awaitPacket(Msg.UseCircuitCode)
                s.logout()
                val before = east.received.size
                delay(250) // a leaked child circuit would keep acking/pinging
                assertTrue("the child circuit should be closed", east.received.size - before <= 1)
                scope.cancel()
            }
        }
    }

    @Test fun aTeleportWaitsForASilentJustOpenedNeighbourButNotForever() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val nowMs =
                    java.util.concurrent.atomic
                        .AtomicLong(10_000L)
                val waitingOnNeighbour = CompletableDeferred<Unit>()
                val releaseNeighbourWait = CompletableDeferred<Unit>()
                val s =
                    ViewerSession(
                        http = caps.http(),
                        scope = scope,
                        monotonicClock = { nowMs.get() },
                        settleDelay = { ms ->
                            if (ms == 50L) {
                                waitingOnNeighbour.complete(Unit)
                                releaseNeighbourWait.await()
                            }
                        },
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                    )
                s.connect(login(west, caps.seed("west")))
                // Advance past the arrival grace period so only the silent neighbour holds back teleport.
                nowMs.addAndGet(3_000L)
                caps.queue("west").add(enableSimulator(east))
                val _ = east.awaitPacket(Msg.UseCircuitCode)

                s.teleportHome()
                withTimeout(3_000) { waitingOnNeighbour.await() }
                assertTrue(
                    "the request is held back while the neighbour has not answered",
                    west.landmarkRequests.isEmpty(),
                )

                // Advance virtual clock past the 3 s neighbour-settle cap and release the settle loop.
                nowMs.addAndGet(3_000L)
                releaseNeighbourWait.complete(Unit)
                val _ = west.awaitState(what = "west landmark request") { it.landmarkRequests.firstOrNull() }
                s.logout()
                scope.cancel()
            }
        }
    }

    @Test fun aTeleportGoesOutPromptlyOnceTheNeighbourHasAnswered() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                east.greetsOnUseCircuitCode = true
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val nowMs =
                    java.util.concurrent.atomic
                        .AtomicLong(10_000L)
                val pollCount =
                    java.util.concurrent.atomic
                        .AtomicInteger(0)
                val s =
                    ViewerSession(
                        http = caps.http(),
                        scope = scope,
                        eventQueueBaseBackoffMs = 20L,
                        monotonicClock = { nowMs.get() },
                        settleDelay = { ms ->
                            if (ms == 50L) {
                                pollCount.incrementAndGet()
                                delay(10)
                            }
                        },
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                    )
                s.connect(login(west, caps.seed("west")))
                nowMs.addAndGet(3_000L) // past the arrival grace period, so only the neighbour matters
                caps.queue("west").add(enableSimulator(east))
                val _ = east.awaitPacket(Msg.UseCircuitCode)
                delay(150) // allow the neighbour's RegionHandshake greeting to be processed
                // Virtual clock stays frozen at openedAt: if the neighbour had not answered, the settle
                // loop would never reach maxWaitMs. Reaching landmarkRequests proves it went out promptly.
                s.teleportHome()
                val _ = west.awaitState(what = "west landmark request") { it.landmarkRequests.firstOrNull() }
                assertEquals(
                    "Neighbour already answered so settle loop should not wait on silent poll",
                    0,
                    pollCount.get(),
                )
                s.logout()
                scope.cancel()
            }
        }
    }

    @Test fun aTeleportRightAfterArrivingWaitsOutTheGracePeriod() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            val caps = Caps()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val nowMs =
                java.util.concurrent.atomic
                    .AtomicLong(10_000L)
            val graceDelayMs = CompletableDeferred<Long>()
            val releaseGrace = CompletableDeferred<Unit>()
            val s =
                ViewerSession(
                    http = caps.http(),
                    scope = scope,
                    monotonicClock = { nowMs.get() },
                    settleDelay = { ms ->
                        graceDelayMs.complete(ms)
                        releaseGrace.await()
                    },
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            s.connect(login(west, caps.seed("west")))
            s.teleportHome()
            val requestedGrace = withTimeout(3_000) { graceDelayMs.await() }
            assertEquals("Expected arrival grace wait right after arriving", 2_500L, requestedGrace)
            assertTrue(
                "held back so the new region can announce its neighbours first",
                west.landmarkRequests.isEmpty(),
            )
            releaseGrace.complete(Unit)
            val _ = west.awaitState(what = "west landmark request") { it.landmarkRequests.firstOrNull() }
            s.logout()
            scope.cancel()
        }
    }

    @Test fun aTeleportThatIsAcceptedButNeverConnectsIsRequestedAgainOnce() = runBlocking {
        FakeSim("Away", 1000, 1001).use { away ->
            FakeSim("Home", 500, 501).use { home ->
                // the first arrival is dropped, as OpenSim does into a region with a stale presence
                home.ignoreFirstClients = 1
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s =
                    ViewerSession(
                        caps.http(),
                        scope,
                        handshakeTimeoutMs = 250,
                        eventQueueBaseBackoffMs = 20L,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                        arrivalGraceMs = 0L,
                        teleportRetryDelayMs = 50L,
                    )
                val notices = s.notices.recordIn(scope)
                s.connect(login(away, caps.seed("away")))
                val _ = s.region.awaitStateValue(what = "Away region") { it?.takeIf { r -> r.name == "Away" } }

                s.teleportHome()
                val _ = away.awaitState(timeoutMs = 12_000, what = "first landmark request") { it.landmarkRequests.firstOrNull() }
                caps.queue("away").add(simEvent("TeleportFinish", "Info", home, caps.seed("home")))

                // The first arrival fails; the viewer asks for the teleport again by itself.
                val _ = away.awaitState(timeoutMs = 12_000, what = "retry landmark request") { it.landmarkRequests.takeIf { l -> l.size >= 2 } }
                assertEquals("still in the old region, still connected", "Away", s.region.value?.name)
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertTrue(
                    notices.value.filterIsInstance<ViewerNotice.Teleport>().any { it.text.contains("trying again") },
                )
                assertTrue("a retried teleport is not an error yet", notices.value.none { it is ViewerNotice.Error })
                // OpenSim reports the abandoned first attempt as failed right after the re-request: that is not the new teleport failing.
                away.inject(
                    Outgoing(
                        Msg.TeleportFailed,
                        WireWriter()
                            .uuid(away.agent)
                            .str1("Problems connecting to destination")
                            .u8(0)
                            .toByteArray(),
                        true,
                    ),
                )
                delay(100)
                assertTrue(
                    "a stale failure must not be shown as an error: ${notices.value}",
                    notices.value.none { it is ViewerNotice.Error },
                )
                // Once the new attempt has started, a failure IS the retry failing and must be reported.
                away.inject(Outgoing(Msg.TeleportStart, WireWriter().u32(0).toByteArray(), true))
                away.inject(
                    Outgoing(
                        Msg.TeleportFailed,
                        WireWriter()
                            .uuid(away.agent)
                            .str1("Region is full")
                            .u8(0)
                            .toByteArray(),
                        true,
                    ),
                )
                val genuine = notices.awaitStateValue(what = "genuine error notice") { list -> list.filterIsInstance<ViewerNotice.Error>().firstOrNull() }
                assertTrue(genuine.text, genuine.text.contains("Region is full"))

                caps.queue("away").add(simEvent("TeleportFinish", "Info", home, caps.seed("home")))
                val _ = s.region.awaitStateValue(what = "Home region") { it?.takeIf { r -> r.name == "Home" } }
                assertEquals(2, away.landmarkRequests.size)
                s.logout()
                scope.cancel()
            }
        }
    }

    @Test fun aSecondFailedArrivalIsReportedNotRetriedForever() = runBlocking {
        FakeSim("Away", 1000, 1001).use { away ->
            FakeSim("Home", 500, 501).use { home ->
                home.ignoreFirstClients = 2 // both arrivals are dropped
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s =
                    ViewerSession(
                        caps.http(),
                        scope,
                        handshakeTimeoutMs = 250,
                        eventQueueBaseBackoffMs = 20L,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                        arrivalGraceMs = 0L,
                        teleportRetryDelayMs = 50L,
                    )
                val notices = s.notices.recordIn(scope)
                s.connect(login(away, caps.seed("away")))
                val _ = s.region.awaitStateValue(what = "Away region") { it?.takeIf { r -> r.name == "Away" } }
                s.teleportHome()
                val _ = away.awaitState(timeoutMs = 12_000, what = "first landmark request") { it.landmarkRequests.firstOrNull() }
                caps.queue("away").add(simEvent("TeleportFinish", "Info", home, caps.seed("home")))
                val _ = away.awaitState(timeoutMs = 12_000, what = "retry landmark request") { it.landmarkRequests.takeIf { l -> l.size >= 2 } }
                caps.queue("away").add(simEvent("TeleportFinish", "Info", home, caps.seed("home")))
                val err = notices.awaitStateValue(timeoutMs = 12_000, what = "Teleport failed notice") { list -> list.filterIsInstance<ViewerNotice.Error>().firstOrNull() }
                assertTrue(err.text, err.text.startsWith("Teleport failed:"))
                delay(200)
                assertEquals("no third request", 2, away.landmarkRequests.size)
                assertEquals("Away", s.region.value?.name)
                s.logout()
                scope.cancel()
            }
        }
    }

    private fun controlFlagsOf(agentUpdateBody: ByteArray): Long = ByteBuffer.wrap(agentUpdateBody).order(ByteOrder.LITTLE_ENDIAN).getInt(109).toLong() and 0xFFFFFFFFL

    private fun alwaysRunFlags(sim: FakeSim): List<Boolean> = sim.packets
        .filter { it.first == Msg.SetAlwaysRun }
        .map { (_, body) ->
            val r = WireReader(body)
            r.uuid() // agentId
            r.uuid() // sessionId
            r.bool()
        }

    @Test fun eventQueueAndUdpCrossedRegionPreserveFlightWhileClearingAutoPilotAndPendingSit() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s = ViewerSession(
                    caps.http(),
                    scope,
                    eventQueueBaseBackoffMs = 20L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    eventQueueMinHeldPollMs = 0L,
                )
                try {
                    s.connect(login(west, caps.seed("west")))
                    val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }

                    // Fly with active AutoPilot and a stand-up latch before EventQueue crossing.
                    s.setAgentPositionForTest(Vec3(250f, 128f, 60f))
                    assertTrue(s.standUp())
                    s.setFlying(true)
                    assertTrue(s.startAutoPilotTo(x = 255f, y = 128f, z = 65f, label = "Border"))
                    assertTrue(s.isFlying.value)
                    assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)

                    caps.queue("west").add(simEvent("CrossedRegion", "RegionData", east, caps.seed("east")))
                    val _ = s.region.awaitStateValue(what = "East region") { it?.takeIf { r -> r.name == "East" } }

                    assertTrue("EventQueue CrossedRegion must preserve isFlying", s.isFlying.value)
                    assertTrue("EventQueue CrossedRegion must preserve locomotion.isFlying", s.locomotion.value.isFlying)
                    assertEquals("CrossedRegion must cancel active AutoPilot", AutoPilotState.Idle, s.autoPilot.value)
                    val eastFlags = east.awaitState(what = "East FLY AgentUpdate") { sim ->
                        sim.agentUpdates.lastOrNull()?.let(::controlFlagsOf)?.takeIf { f ->
                            (f and AgentControl.FLY) != 0L && (f and AgentControl.STAND_UP) == 0L
                        }
                    }
                    assertEquals(AgentControl.FLY, eastFlags)

                    // Cross back via UDP Incoming.CrossedRegion with a pending sit request and confirm flight stays active.
                    assertTrue(s.sitOn(UUID.randomUUID()))
                    val westHandle = (1000L * 256 shl 32) or (1001L * 256)
                    val udpCross = WireWriter()
                        .uuid(west.agent)
                        .uuid(UUID.randomUUID())
                        .u8(127).u8(0).u8(0).u8(1)
                        .u8((west.socket.localPort ushr 8) and 0xFF)
                        .u8(west.socket.localPort and 0xFF)
                        .u64(westHandle)
                        .str2(caps.seed("west"))
                        .vec3(250f, 128f, 60f)
                        .vec3(1f, 0f, 0f)
                    west.agentUpdates.clear()
                    east.inject(Outgoing(Msg.CrossedRegion, udpCross.toByteArray(), reliable = true))
                    val _ = s.region.awaitStateValue(what = "West region after UDP cross") { it?.takeIf { r -> r.name == "West" } }

                    assertTrue("UDP CrossedRegion must preserve isFlying", s.isFlying.value)
                    assertTrue("UDP CrossedRegion must preserve locomotion.isFlying", s.locomotion.value.isFlying)
                    val westFlags = west.awaitState(what = "West FLY AgentUpdate") { sim ->
                        sim.agentUpdates.lastOrNull()?.let(::controlFlagsOf)?.takeIf { (it and AgentControl.FLY) != 0L }
                    }
                    assertTrue((westFlags and AgentControl.FLY) != 0L)
                } finally {
                    s.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test fun remoteTeleportClearsAutoPilotFlightSitStateCameraAndLatches() = runBlocking {
        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("Destination", 2000, 2001).use { dest ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s = ViewerSession(
                    caps.http(),
                    scope,
                    eventQueueBaseBackoffMs = 20L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    eventQueueMinHeldPollMs = 0L,
                )
                try {
                    s.connect(login(origin, caps.seed("origin")))
                    val _ = s.region.awaitStateValue(what = "Origin region") { it?.takeIf { r -> r.name == "Origin" } }
                    s.setAgentPositionForTest(Vec3(128f, 128f, 30f))

                    // Phase 1: Seated with custom sitCamera -> remote teleport clears seated state and sitCamera.
                    val seatId = UUID.randomUUID()
                    assertTrue(s.sitOn(seatId))
                    val sitResp = WireWriter()
                        .uuid(seatId)
                        .bool(false)
                        .vec3(0f, 0f, 0.5f)
                        .quat(0f, 0f, 0f)
                        .vec3(0f, -2f, 1f)
                        .vec3(0f, 0f, 0.5f)
                        .bool(false)
                    origin.inject(Outgoing(Msg.AvatarSitResponse, sitResp.toByteArray(), reliable = true))
                    val _ = s.sitCamera.awaitStateValue(what = "sitCamera") { it }
                    s.scene.putForTest(
                        SimObject(
                            localId = 42L,
                            fullId = origin.agent,
                            parentId = 99L,
                            pcode = PCode.AVATAR,
                            position = Vec3(128f, 128f, 30f),
                            scale = Vec3(0.5f, 0.5f, 1.8f),
                            rotation = Quat.IDENTITY,
                        ),
                    )
                    val _ = s.isSeated.awaitState(what = "isSeated") { it }

                    caps.queue("origin").add(simEvent("TeleportFinish", "Info", dest, caps.seed("dest")))
                    val _ = s.region.awaitStateValue(what = "Destination region") { it?.takeIf { r -> r.name == "Destination" } }

                    assertFalse(s.isSeated.value)
                    assertFalse(s.isGroundSitting.value)
                    assertFalse(s.locomotion.value.isSeated)
                    assertFalse(s.locomotion.value.isGroundSitting)
                    assertNull(s.sitCamera.value)

                    // Phase 2: Airborne AutoPilot + stand-up latch -> remote teleport clears AutoPilot, flight, and latches.
                    s.setAgentPositionForTest(Vec3(128f, 128f, 30f))
                    assertTrue(s.standUp())
                    s.setFlying(true)
                    assertTrue(s.startAutoPilotTo(x = 180f, y = 180f, z = 80f, label = "Sky Goal"))
                    assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)
                    assertTrue(s.isFlying.value)

                    origin.agentUpdates.clear()
                    caps.queue("dest").add(simEvent("TeleportFinish", "Info", origin, caps.seed("origin")))
                    val _ = s.region.awaitStateValue(what = "Origin region return") { it?.takeIf { r -> r.name == "Origin" } }

                    assertEquals(AutoPilotState.Idle, s.autoPilot.value)
                    assertFalse(s.isFlying.value)
                    assertFalse(s.locomotion.value.isFlying)

                    val originFlags = origin.awaitState(what = "Origin cleared flags AgentUpdate") { sim ->
                        sim.agentUpdates.lastOrNull()?.let(::controlFlagsOf)?.takeIf { f ->
                            (f and AgentControl.FLY) == 0L &&
                                (f and AgentControl.AT_POS) == 0L &&
                                (f and AgentControl.STAND_UP) == 0L &&
                                (f and AgentControl.SIT_ON_GROUND) == 0L
                        }
                    }
                    assertEquals(0L, originFlags)
                } finally {
                    s.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test fun teleportFinishClearsManualMovementTransientSprintAndPrimaryFireWhilePreservingAlwaysRun() = runBlocking {
        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("Destination", 2000, 2001).use { dest ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s = ViewerSession(
                    caps.http(),
                    scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                try {
                    s.connect(login(origin, caps.seed("origin")))
                    val _ = s.region.awaitStateValue(what = "Origin region") { it?.takeIf { r -> r.name == "Origin" } }

                    // Phase 1: Manual flying movement with transient sprint and primary fire (AutoPilot stays Idle).
                    s.setFlying(true)
                    s.setMovement(
                        forward = 1,
                        strafe = -1,
                        up = 1,
                        turn = 1,
                        fly = true,
                        fast = true,
                        mouselook = false,
                        primaryFire = true,
                    )
                    assertEquals(AutoPilotState.Idle, s.autoPilot.value)
                    assertFalse(s.alwaysRun.value)
                    assertTrue(s.locomotion.value.isRunning)
                    val _ = origin.awaitState(what = "SetAlwaysRun(true) on origin") { alwaysRunFlags(origin).takeIf { it == listOf(true) } }
                    val _ = origin.awaitState(what = "flying sprint primaryFire AgentUpdate") {
                        origin.agentUpdates.lastOrNull()?.let(::controlFlagsOf)?.takeIf { f ->
                            (f and AgentControl.AT_POS) != 0L &&
                                (f and AgentControl.FLY) != 0L &&
                                (f and AgentControl.LBUTTON_DOWN) != 0L
                        }
                    }

                    dest.agentUpdates.clear()
                    dest.packets.clear()
                    caps.queue("origin").add(simEvent("TeleportFinish", "Info", dest, caps.seed("dest")))
                    val _ = s.region.awaitStateValue(what = "Destination region") { it?.takeIf { r -> r.name == "Destination" } }

                    assertFalse(s.isFlying.value)
                    assertFalse(s.locomotion.value.isFlying)
                    assertEquals(0, s.locomotion.value.forward)
                    assertEquals(0, s.locomotion.value.strafe)
                    assertEquals(0, s.locomotion.value.up)
                    assertEquals(0, s.locomotion.value.turn)
                    assertFalse(s.locomotion.value.isRunning)
                    assertFalse(s.alwaysRun.value)

                    val destFlags = dest.awaitState(what = "zeroed AgentUpdate on dest") {
                        dest.agentUpdates.lastOrNull()?.let(::controlFlagsOf)?.takeIf { it == 0L }
                    }
                    assertEquals(0L, destFlags)
                    // Fresh destination simulator defaults to walking; do not emit redundant SetAlwaysRun(false).
                    delay(80)
                    assertEquals(emptyList<Boolean>(), alwaysRunFlags(dest))

                    // A new transient sprint in the destination region must still emit SetAlwaysRun(true).
                    s.setMovement(forward = 1, strafe = 0, fast = true)
                    val _ = dest.awaitState(what = "SetAlwaysRun(true) on dest") { alwaysRunFlags(dest).takeIf { it == listOf(true) } }

                    // Phase 2: Persistent alwaysRun stays enabled across TeleportFinish and emits SetAlwaysRun(true) to destination.
                    s.setAlwaysRun(true)
                    s.setMovement(forward = 1, strafe = 0, fast = true)
                    origin.agentUpdates.clear()
                    origin.packets.clear()
                    caps.queue("dest").add(simEvent("TeleportFinish", "Info", origin, caps.seed("origin")))
                    val _ = s.region.awaitStateValue(what = "Origin region on return") { it?.takeIf { r -> r.name == "Origin" } }

                    assertEquals(0, s.locomotion.value.forward)
                    assertFalse(s.locomotion.value.isRunning)
                    assertTrue("TeleportFinish must preserve persistent alwaysRun", s.alwaysRun.value)
                    val returnFlags = origin.awaitState(what = "zeroed AgentUpdate on return") {
                        origin.agentUpdates.lastOrNull()?.let(::controlFlagsOf)?.takeIf { it == 0L }
                    }
                    assertEquals(0L, returnFlags)
                    val returnAlwaysRun = origin.awaitState(what = "SetAlwaysRun(true) on return") {
                        alwaysRunFlags(origin).takeIf { it == listOf(true) }
                    }
                    assertEquals(listOf(true), returnAlwaysRun)
                } finally {
                    s.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test fun crossedRegionWhileFlyingClearsManualMovementAndTransientSprintWhilePreservingFlight() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s = ViewerSession(
                    caps.http(),
                    scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                try {
                    s.connect(login(west, caps.seed("west")))
                    val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }

                    s.setFlying(true)
                    s.setMovement(
                        forward = 1,
                        strafe = 1,
                        up = 1,
                        turn = -1,
                        fly = true,
                        fast = true,
                        primaryFire = true,
                    )
                    assertEquals(AutoPilotState.Idle, s.autoPilot.value)
                    val _ = west.awaitState(what = "SetAlwaysRun(true) on west") { alwaysRunFlags(west).takeIf { it == listOf(true) } }
                    val _ = west.awaitState(what = "flying sprint AgentUpdate on west") {
                        west.agentUpdates.lastOrNull()?.let(::controlFlagsOf)?.takeIf { f ->
                            (f and AgentControl.FLY) != 0L &&
                                (f and AgentControl.AT_POS) != 0L &&
                                (f and AgentControl.LBUTTON_DOWN) != 0L
                        }
                    }

                    east.agentUpdates.clear()
                    east.packets.clear()
                    caps.queue("west").add(simEvent("CrossedRegion", "RegionData", east, caps.seed("east")))
                    val _ = s.region.awaitStateValue(what = "East region") { it?.takeIf { r -> r.name == "East" } }

                    assertTrue("CrossedRegion must preserve isFlying", s.isFlying.value)
                    assertTrue("CrossedRegion must preserve locomotion.isFlying", s.locomotion.value.isFlying)
                    assertEquals(0, s.locomotion.value.forward)
                    assertEquals(0, s.locomotion.value.strafe)
                    assertEquals(0, s.locomotion.value.up)
                    assertEquals(0, s.locomotion.value.turn)
                    assertFalse(s.locomotion.value.isRunning)
                    assertFalse(s.alwaysRun.value)

                    val eastFlags = east.awaitState(what = "FLY-only AgentUpdate on east") {
                        east.agentUpdates.lastOrNull()?.let(::controlFlagsOf)?.takeIf { it == AgentControl.FLY }
                    }
                    assertEquals(AgentControl.FLY, eastFlags)
                    // Fresh destination simulator defaults to walking; do not emit redundant SetAlwaysRun(false).
                    delay(80)
                    assertEquals(emptyList<Boolean>(), alwaysRunFlags(east))

                    // Phase 2: Persistent Always Run stays enabled across CrossedRegion and emits SetAlwaysRun(true).
                    s.setAlwaysRun(true)
                    val _ = east.awaitState(what = "SetAlwaysRun(true) on east") { alwaysRunFlags(east).takeIf { it == listOf(true) } }
                    west.agentUpdates.clear()
                    west.packets.clear()
                    caps.queue("east").add(simEvent("CrossedRegion", "RegionData", west, caps.seed("west")))
                    val _ = s.region.awaitStateValue(what = "West region on return") { it?.takeIf { r -> r.name == "West" } }

                    assertTrue("CrossedRegion must preserve persistent alwaysRun", s.alwaysRun.value)
                    val westAlwaysRun = west.awaitState(what = "SetAlwaysRun(true) on west return") {
                        alwaysRunFlags(west).takeIf { it == listOf(true) }
                    }
                    assertEquals(listOf(true), westAlwaysRun)
                } finally {
                    s.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test fun enterSimulatorTimeoutRollbackPreservesOriginAlwaysRunDeduplication() = runBlocking {
        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("Unresponsive", 2000, 2001).use { unresponsive ->
                unresponsive.silent = true
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s = ViewerSession(
                    caps.http(),
                    scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                try {
                    s.connect(login(origin, caps.seed("origin")))
                    val _ = s.region.awaitStateValue(what = "Origin region") { it?.takeIf { r -> r.name == "Origin" } }

                    // Enable persistent Always Run on origin so origin's lastSentAlwaysRun is true.
                    s.setAlwaysRun(true)
                    val _ = origin.awaitState(what = "initial SetAlwaysRun(true) on origin") {
                        alwaysRunFlags(origin).takeIf { it == listOf(true) }
                    }
                    origin.packets.clear()

                    // Attempt a simulator handoff that times out and rolls back to origin.
                    val failed = runCatching {
                        s.enterSimulator(
                            ip = "127.0.0.1",
                            port = unresponsive.socket.localPort,
                            seedCapability = caps.seed("unresponsive"),
                            timeoutMs = 150L,
                        )
                    }
                    assertTrue("Timed-out enterSimulator must fail with IOException", failed.exceptionOrNull() is java.io.IOException)
                    assertTrue("Persistent alwaysRun must remain enabled after rollback", s.alwaysRun.value)

                    // Re-asserting Always Run after rollback must NOT emit a redundant SetAlwaysRun(true) to origin.
                    s.setAlwaysRun(true)
                    delay(80)
                    assertEquals(emptyList<Boolean>(), alwaysRunFlags(origin))

                    // Disabling Always Run after rollback MUST emit SetAlwaysRun(false) to the restored origin circuit.
                    s.setAlwaysRun(false)
                    val originDisabled = origin.awaitState(what = "SetAlwaysRun(false) on restored origin") {
                        alwaysRunFlags(origin).takeIf { it == listOf(false) }
                    }
                    assertEquals(listOf(false), originDisabled)
                } finally {
                    s.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test fun eventQueueAndUdpCrossedRegionPreserveSitStateAndCameraUntilDelayedAvatarArrives() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val nowMs = AtomicLong(1_000L)
                val s = ViewerSession(
                    caps.http(),
                    scope,
                    monotonicClock = { nowMs.get() },
                    eventQueueBaseBackoffMs = 20L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    eventQueueMinHeldPollMs = 0L,
                    sitTransitionGraceMs = 3_000L,
                )
                try {
                    s.connect(login(west, caps.seed("west")))
                    val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }

                    val seatId = UUID.randomUUID()
                    val eyeOffset = Vec3(0f, -3.5f, 1.5f)
                    val atOffset = Vec3(0f, 1.2f, 0.4f)
                    assertTrue(s.sitOn(seatId))
                    val sitResp = WireWriter()
                        .uuid(seatId)
                        .bool(false)
                        .vec3(0f, 0f, 0.5f)
                        .quat(0f, 0f, 0f)
                        .vec3(eyeOffset.x, eyeOffset.y, eyeOffset.z)
                        .vec3(atOffset.x, atOffset.y, atOffset.z)
                        .bool(true)
                    west.inject(Outgoing(Msg.AvatarSitResponse, sitResp.toByteArray(), reliable = true))
                    val initialSitCam = s.sitCamera.awaitStateValue(what = "initial sitCamera") { it }
                    assertEquals(eyeOffset, initialSitCam.cameraEyeOffset)
                    assertEquals(atOffset, initialSitCam.cameraAtOffset)
                    assertTrue(initialSitCam.forceMouselook)

                    s.scene.putForTest(
                        SimObject(
                            localId = 42L,
                            fullId = west.agent,
                            parentId = 99L,
                            pcode = PCode.AVATAR,
                            position = Vec3(250f, 128f, 30f),
                            scale = Vec3(0.5f, 0.5f, 1.8f),
                            rotation = Quat.IDENTITY,
                        ),
                    )
                    s.followOwnAvatar()
                    val _ = s.isSeated.awaitState(what = "isSeated on West") { it }
                    assertTrue(s.locomotion.value.isSeated)

                    // EventQueue CrossedRegion: scene is cleared and avatar has not streamed in yet.
                    caps.queue("west").add(simEvent("CrossedRegion", "RegionData", east, caps.seed("east")))
                    val _ = s.region.awaitStateValue(what = "East region") { it?.takeIf { r -> r.name == "East" } }
                    assertNull(s.scene.findByFullId(west.agent))

                    val _ = nowMs.addAndGet(500L)
                    s.followOwnAvatar()
                    assertTrue("EventQueue CrossedRegion must preserve isSeated while scene is empty", s.isSeated.value)
                    assertTrue("EventQueue CrossedRegion must preserve locomotion.isSeated while scene is empty", s.locomotion.value.isSeated)
                    assertEquals(initialSitCam, s.sitCamera.value)

                    // Delayed parented avatar arrives in destination scene before grace expiry.
                    s.scene.putForTest(
                        SimObject(
                            localId = 142L,
                            fullId = west.agent,
                            parentId = 199L,
                            pcode = PCode.AVATAR,
                            position = Vec3(2f, 128f, 30f),
                            scale = Vec3(0.5f, 0.5f, 1.8f),
                            rotation = Quat.IDENTITY,
                        ),
                    )
                    s.followOwnAvatar()
                    val _ = nowMs.addAndGet(4_000L)
                    s.followOwnAvatar()
                    assertTrue(s.isSeated.value)
                    assertTrue(s.locomotion.value.isSeated)
                    assertEquals(initialSitCam, s.sitCamera.value)

                    // Cross back via UDP Incoming.CrossedRegion and verify the same grace-window protection.
                    val westHandle = (1000L * 256 shl 32) or (1001L * 256)
                    val udpCross = WireWriter()
                        .uuid(west.agent)
                        .uuid(UUID.randomUUID())
                        .u8(127).u8(0).u8(0).u8(1)
                        .u8((west.socket.localPort ushr 8) and 0xFF)
                        .u8(west.socket.localPort and 0xFF)
                        .u64(westHandle)
                        .str2(caps.seed("west"))
                        .vec3(250f, 128f, 30f)
                        .vec3(1f, 0f, 0f)
                    east.inject(Outgoing(Msg.CrossedRegion, udpCross.toByteArray(), reliable = true))
                    val _ = s.region.awaitStateValue(what = "West region after UDP cross") { it?.takeIf { r -> r.name == "West" } }
                    assertNull(s.scene.findByFullId(west.agent))

                    val _ = nowMs.addAndGet(500L)
                    s.followOwnAvatar()
                    assertTrue("UDP CrossedRegion must preserve isSeated while scene is empty", s.isSeated.value)
                    assertTrue("UDP CrossedRegion must preserve locomotion.isSeated while scene is empty", s.locomotion.value.isSeated)
                    assertEquals(initialSitCam, s.sitCamera.value)

                    s.scene.putForTest(
                        SimObject(
                            localId = 242L,
                            fullId = west.agent,
                            parentId = 299L,
                            pcode = PCode.AVATAR,
                            position = Vec3(250f, 128f, 30f),
                            scale = Vec3(0.5f, 0.5f, 1.8f),
                            rotation = Quat.IDENTITY,
                        ),
                    )
                    s.followOwnAvatar()
                    val _ = nowMs.addAndGet(4_000L)
                    s.followOwnAvatar()
                    assertTrue(s.isSeated.value)
                    assertTrue(s.locomotion.value.isSeated)
                    assertEquals(initialSitCam, s.sitCamera.value)
                } finally {
                    s.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test fun crossedRegionClearsSitStateAndCameraAfterGraceExpiresWhenUnseated() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val nowMs = AtomicLong(1_000L)
                val s = ViewerSession(
                    caps.http(),
                    scope,
                    monotonicClock = { nowMs.get() },
                    eventQueueBaseBackoffMs = 20L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    eventQueueMinHeldPollMs = 0L,
                    sitTransitionGraceMs = 3_000L,
                )
                try {
                    s.connect(login(west, caps.seed("west")))
                    val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }

                    val seatId = UUID.randomUUID()
                    assertTrue(s.sitOn(seatId))
                    val sitResp = WireWriter()
                        .uuid(seatId)
                        .bool(false)
                        .vec3(0f, 0f, 0.5f)
                        .quat(0f, 0f, 0f)
                        .vec3(0f, -2f, 1f)
                        .vec3(0f, 0f, 0.5f)
                        .bool(false)
                    west.inject(Outgoing(Msg.AvatarSitResponse, sitResp.toByteArray(), reliable = true))
                    val initialSitCam = s.sitCamera.awaitStateValue(what = "sitCamera") { it }
                    s.scene.putForTest(
                        SimObject(
                            localId = 42L,
                            fullId = west.agent,
                            parentId = 99L,
                            pcode = PCode.AVATAR,
                            position = Vec3(250f, 128f, 30f),
                            scale = Vec3(0.5f, 0.5f, 1.8f),
                            rotation = Quat.IDENTITY,
                        ),
                    )
                    s.followOwnAvatar()
                    val _ = s.isSeated.awaitState(what = "isSeated") { it }

                    caps.queue("west").add(simEvent("CrossedRegion", "RegionData", east, caps.seed("east")))
                    val _ = s.region.awaitStateValue(what = "East region") { it?.takeIf { r -> r.name == "East" } }

                    // Avatar arrives unparented in destination region (e.g., ejected/unseated during crossing).
                    s.scene.putForTest(
                        SimObject(
                            localId = 142L,
                            fullId = west.agent,
                            parentId = 0L,
                            pcode = PCode.AVATAR,
                            position = Vec3(2f, 128f, 30f),
                            scale = Vec3(0.5f, 0.5f, 1.8f),
                            rotation = Quat.IDENTITY,
                        ),
                    )
                    val _ = nowMs.addAndGet(500L)
                    s.followOwnAvatar()
                    assertTrue("Sit state should remain protected before grace window expires", s.isSeated.value)
                    assertEquals(initialSitCam, s.sitCamera.value)

                    // Once grace window expires, unparented avatar clears seated state and sit camera.
                    val _ = nowMs.addAndGet(3_000L)
                    s.followOwnAvatar()
                    assertFalse(s.isSeated.value)
                    assertFalse(s.isGroundSitting.value)
                    assertFalse(s.locomotion.value.isSeated)
                    assertFalse(s.locomotion.value.isGroundSitting)
                    assertNull(s.sitCamera.value)
                } finally {
                    s.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test fun standUpDuringRegionCrossingGraceWindowClearsSitStateAndCameraImmediately() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val nowMs = AtomicLong(1_000L)
                val s = ViewerSession(
                    caps.http(),
                    scope,
                    monotonicClock = { nowMs.get() },
                    eventQueueBaseBackoffMs = 20L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    eventQueueMinHeldPollMs = 0L,
                    sitTransitionGraceMs = 3_000L,
                )
                try {
                    s.connect(login(west, caps.seed("west")))
                    val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }

                    val seatId = UUID.randomUUID()
                    assertTrue(s.sitOn(seatId))
                    val sitResp = WireWriter()
                        .uuid(seatId)
                        .bool(false)
                        .vec3(0f, 0f, 0.5f)
                        .quat(0f, 0f, 0f)
                        .vec3(0f, -2f, 1f)
                        .vec3(0f, 0f, 0.5f)
                        .bool(false)
                    west.inject(Outgoing(Msg.AvatarSitResponse, sitResp.toByteArray(), reliable = true))
                    val initialSitCam = s.sitCamera.awaitStateValue(what = "sitCamera") { it }
                    s.scene.putForTest(
                        SimObject(
                            localId = 42L,
                            fullId = west.agent,
                            parentId = 99L,
                            pcode = PCode.AVATAR,
                            position = Vec3(250f, 128f, 30f),
                            scale = Vec3(0.5f, 0.5f, 1.8f),
                            rotation = Quat.IDENTITY,
                        ),
                    )
                    s.followOwnAvatar()
                    val _ = s.isSeated.awaitState(what = "isSeated") { it }

                    caps.queue("west").add(simEvent("CrossedRegion", "RegionData", east, caps.seed("east")))
                    val _ = s.region.awaitStateValue(what = "East region") { it?.takeIf { r -> r.name == "East" } }
                    assertNull(s.scene.findByFullId(west.agent))

                    val _ = nowMs.addAndGet(500L)
                    s.followOwnAvatar()
                    assertTrue(s.isSeated.value)
                    assertEquals(initialSitCam, s.sitCamera.value)

                    // User explicitly stands up during the crossing grace window.
                    assertTrue(s.standUp())
                    assertFalse(s.isSeated.value)
                    assertFalse(s.isGroundSitting.value)
                    assertFalse(s.locomotion.value.isSeated)
                    assertFalse(s.locomotion.value.isGroundSitting)
                    assertNull(s.sitCamera.value)

                    s.followOwnAvatar()
                    assertFalse(s.isSeated.value)
                    assertFalse(s.locomotion.value.isSeated)
                    assertNull(s.sitCamera.value)
                } finally {
                    s.logout()
                    scope.cancel()
                }
            }
        }
    }

    private fun controlChangeBody(vararg entries: Triple<Boolean, Long, Boolean>): ByteArray {
        val w = WireWriter().u8(entries.size)
        for ((take, mask, passOn) in entries) {
            w.bool(take).u32(mask).bool(passOn)
        }
        return w.toByteArray()
    }

    private fun setFollowCamBody(objectId: UUID, vararg props: Pair<Int, Float>): ByteArray {
        val w = WireWriter().uuid(objectId).u8(props.size)
        for ((type, value) in props) {
            w.s32(type).f32(value)
        }
        return w.toByteArray()
    }

    private fun agentUpdateControlFlags(body: ByteArray): Long = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).getInt(109).toLong() and 0xFFFFFFFFL

    @Test fun crossedRegionPreservesScriptControlsAndFireFlagsWhileTeleportClearsThem() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                FakeSim("Elsewhere", 2000, 2001).use { elsewhere ->
                    val caps = Caps()
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    val s = ViewerSession(
                        caps.http(),
                        scope,
                        eventQueueBaseBackoffMs = 20L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                        arrivalGraceMs = 0L,
                    )
                    try {
                        s.connect(login(west, caps.seed("west")))
                        val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }

                        val vehicleMask = AgentControl.AT_POS or AgentControl.YAW_POS or AgentControl.ML_LBUTTON_DOWN
                        west.inject(
                            Outgoing(
                                Msg.ScriptControlChange,
                                controlChangeBody(Triple(true, vehicleMask, false)),
                                reliable = true,
                            ),
                        )
                        val captured = s.scriptControls.awaitStateValue(what = "scriptControls captured") {
                            it.takeIf { st -> st.capturedMask == vehicleMask }
                        }
                        assertTrue(captured.hasCapturedControls)
                        assertTrue(captured.isBlocked(AgentControl.AT_POS))

                        // Hold primary fire in mouselook before crossing the region border.
                        s.setMovement(forward = 0, strafe = 0, mouselook = true, primaryFire = true)
                        val _ = west.awaitState(what = "West ML_LBUTTON_DOWN") { f ->
                            f.agentUpdates.lastOrNull()?.takeIf { agentUpdateControlFlags(it) and AgentControl.ML_LBUTTON_DOWN != 0L }
                        }

                        // Cross into East: script controls and active fire flags must survive.
                        caps.queue("west").add(simEvent("CrossedRegion", "RegionData", east, caps.seed("east")))
                        val _ = s.region.awaitStateValue(what = "East region") { it?.takeIf { r -> r.name == "East" } }

                        assertEquals(vehicleMask, s.scriptControls.value.capturedMask)
                        assertTrue(s.scriptControls.value.hasCapturedControls)
                        assertTrue(s.scriptControls.value.isBlocked(AgentControl.AT_POS))

                        // Releasing primary fire in East emits ML_LBUTTON_UP, proving primaryFireHeld survived the crossing.
                        s.setMovement(forward = 0, strafe = 0, mouselook = true, primaryFire = false)
                        val upAfterCross = east.awaitState(what = "East ML_LBUTTON_UP after crossing") { f ->
                            f.agentUpdates.lastOrNull()?.takeIf { agentUpdateControlFlags(it) and AgentControl.ML_LBUTTON_UP != 0L }
                        }
                        assertTrue(agentUpdateControlFlags(upAfterCross) and AgentControl.ML_LBUTTON_DOWN == 0L)

                        // Re-press primary fire, then teleport to Elsewhere -> controls and fire flags must clear.
                        s.setMovement(forward = 0, strafe = 0, mouselook = true, primaryFire = true)
                        val _ = east.awaitState(what = "East ML_LBUTTON_DOWN before teleport") { f ->
                            f.agentUpdates.lastOrNull()?.takeIf { agentUpdateControlFlags(it) and AgentControl.ML_LBUTTON_DOWN != 0L }
                        }

                        caps.queue("east").add(simEvent("TeleportFinish", "Info", elsewhere, caps.seed("elsewhere")))
                        val _ = s.region.awaitStateValue(what = "Elsewhere region") { it?.takeIf { r -> r.name == "Elsewhere" } }

                        assertEquals(ScriptControlState.NONE, s.scriptControls.value)
                        assertFalse(s.scriptControls.value.hasCapturedControls)

                        val beforeReleaseCount = elsewhere.agentUpdates.size
                        s.setMovement(forward = 0, strafe = 0, mouselook = true, primaryFire = false)
                        val postTeleportUpdate = elsewhere.awaitState(what = "Elsewhere AgentUpdate after teleport") { f ->
                            f.agentUpdates.getOrNull(beforeReleaseCount)
                        }
                        assertEquals(
                            "Teleport must clear primaryFireHeld so no stale ML_LBUTTON_UP is emitted",
                            0L,
                            agentUpdateControlFlags(postTeleportUpdate) and (AgentControl.ML_LBUTTON_UP or AgentControl.LBUTTON_UP),
                        )
                    } finally {
                        s.logout()
                        scope.cancel()
                    }
                }
            }
        }
    }

    @Test fun crossedRegionRetainsWornAndSeatedFollowCamSourcesAndPrunesStationaryObjects() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                FakeSim("Elsewhere", 2000, 2001).use { elsewhere ->
                    val caps = Caps()
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    val s = ViewerSession(
                        caps.http(),
                        scope,
                        eventQueueBaseBackoffMs = 20L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                        arrivalGraceMs = 0L,
                    )
                    try {
                        s.connect(login(west, caps.seed("west")))
                        val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }

                        val vehicleRootId = UUID.randomUUID()
                        val vehicleChildId = UUID.randomUUID()
                        val hudRootId = UUID.randomUUID()
                        val stationaryId = UUID.randomUUID()

                        // Populate scene: vehicle linkset (root + child), avatar seated on vehicle root, worn HUD, and stationary prim.
                        s.scene.putForTest(
                            SimObject(
                                localId = 100L,
                                fullId = vehicleRootId,
                                parentId = 0L,
                                pcode = PCode.PRIM,
                                position = Vec3(250f, 128f, 30f),
                            ),
                        )
                        s.scene.putForTest(
                            SimObject(
                                localId = 101L,
                                fullId = vehicleChildId,
                                parentId = 100L,
                                pcode = PCode.PRIM,
                                position = Vec3(0f, 0f, 0.5f),
                            ),
                        )
                        s.scene.putForTest(
                            SimObject(
                                localId = 42L,
                                fullId = west.agent,
                                parentId = 100L,
                                pcode = PCode.AVATAR,
                                position = Vec3(0f, 0f, 1f),
                                scale = Vec3(0.5f, 0.5f, 1.8f),
                                rotation = Quat.IDENTITY,
                            ),
                        )
                        s.scene.putForTest(
                            SimObject(
                                localId = 200L,
                                fullId = hudRootId,
                                parentId = 42L,
                                attachmentPoint = 31, // HUD Center 2
                                pcode = PCode.PRIM,
                            ),
                        )
                        s.scene.putForTest(
                            SimObject(
                                localId = 300L,
                                fullId = stationaryId,
                                parentId = 0L,
                                pcode = PCode.PRIM,
                                position = Vec3(120f, 120f, 25f),
                            ),
                        )
                        s.followOwnAvatar()
                        val _ = s.isSeated.awaitState(what = "isSeated on vehicle") { it }

                        // Stack three FollowCam sources: worn HUD -> seated vehicle child prim -> stationary world prim (top).
                        west.inject(
                            Outgoing(
                                Msg.SetFollowCamProperties,
                                setFollowCamBody(
                                    hudRootId,
                                    FollowCamParam.ACTIVE to 1f,
                                    FollowCamParam.DISTANCE to 6f,
                                ),
                                reliable = true,
                            ),
                        )
                        val _ = s.followCam.awaitStateValue(what = "HUD followCam") {
                            it?.takeIf { p -> p.sourceObjectId == hudRootId }
                        }

                        west.inject(
                            Outgoing(
                                Msg.SetFollowCamProperties,
                                setFollowCamBody(
                                    vehicleChildId,
                                    FollowCamParam.ACTIVE to 1f,
                                    FollowCamParam.DISTANCE to 11f,
                                ),
                                reliable = true,
                            ),
                        )
                        val _ = s.followCam.awaitStateValue(what = "Vehicle followCam") {
                            it?.takeIf { p -> p.sourceObjectId == vehicleChildId }
                        }

                        west.inject(
                            Outgoing(
                                Msg.SetFollowCamProperties,
                                setFollowCamBody(
                                    stationaryId,
                                    FollowCamParam.ACTIVE to 1f,
                                    FollowCamParam.DISTANCE to 18f,
                                ),
                                reliable = true,
                            ),
                        )
                        val _ = s.followCam.awaitStateValue(what = "Stationary followCam") {
                            it?.takeIf { p -> p.sourceObjectId == stationaryId }
                        }

                        // Cross into East: stationary FollowCam is pruned; seated vehicle child prim becomes active.
                        caps.queue("west").add(simEvent("CrossedRegion", "RegionData", east, caps.seed("east")))
                        val _ = s.region.awaitStateValue(what = "East region") { it?.takeIf { r -> r.name == "East" } }

                        val activeAfterCross = s.followCam.value
                        assertNotNull("Seated vehicle FollowCam must survive CrossedRegion", activeAfterCross)
                        assertEquals(vehicleChildId, activeAfterCross!!.sourceObjectId)
                        assertEquals(11f, activeAfterCross.distance, 1e-5f)

                        // Clearing the vehicle FollowCam in East falls back to the surviving worn HUD FollowCam.
                        east.inject(
                            Outgoing(
                                Msg.ClearFollowCamProperties,
                                WireWriter().uuid(vehicleChildId).toByteArray(),
                                reliable = true,
                            ),
                        )
                        val hudAfterVehicleClear = s.followCam.awaitStateValue(what = "HUD followCam fallback in East") {
                            it?.takeIf { p -> p.sourceObjectId == hudRootId }
                        }
                        assertEquals(6f, hudAfterVehicleClear.distance, 1e-5f)

                        // Teleport to Elsewhere: FollowCam state is completely cleared even for worn HUDs.
                        caps.queue("east").add(simEvent("TeleportFinish", "Info", elsewhere, caps.seed("elsewhere")))
                        val _ = s.region.awaitStateValue(what = "Elsewhere region") { it?.takeIf { r -> r.name == "Elsewhere" } }
                        assertNull("Teleport must clear FollowCam state", s.followCam.value)
                    } finally {
                        s.logout()
                        scope.cancel()
                    }
                }
            }
        }
    }

    private fun udpCrossedRegionPacket(
        agentId: UUID,
        sim: FakeSim,
        seed: String,
    ): Outgoing {
        val handle = (sim.gridX.toLong() * 256L shl 32) or (sim.gridY.toLong() * 256L)
        val body = WireWriter()
            .uuid(agentId)
            .uuid(UUID.randomUUID())
            .u8(127).u8(0).u8(0).u8(1)
            .u8((sim.socket.localPort ushr 8) and 0xFF)
            .u8(sim.socket.localPort and 0xFF)
            .u64(handle)
            .str2(seed)
            .vec3(2f, 128f, 30f)
            .vec3(1f, 0f, 0f)
            .toByteArray()
        return Outgoing(Msg.CrossedRegion, body, reliable = true)
    }

    @Test fun duplicateCrossedRegionAcrossEventQueueAndUdpEntersOnceAndPreservesSceneHeightmapAndCaps() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val queues = ScriptedEventQueues()
                val seedPostCounts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
                // Single-use seed_capability endpoint: returns 200 once and HTTP 404 on any re-POST,
                // matching Second Life's real single-use seed capability behavior.
                val singleUseHttp = FakeHttp { url, _ ->
                    val sim = url.removePrefix("http://caps.test/").substringBefore('/')
                    when {
                        url.endsWith("/seed") -> {
                            val count = seedPostCounts
                                .computeIfAbsent(url) { java.util.concurrent.atomic.AtomicInteger(0) }
                                .incrementAndGet()
                            if (count == 1) {
                                HttpResponse(200, Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/$sim/eq")).toByteArray())
                            } else {
                                HttpResponse(404, ByteArray(0))
                            }
                        }

                        url.endsWith("/eq") -> queues.queue(sim).pollResponse()

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val recovery = app.linkpoint.core.net.ErrorRecoveryManager(
                    app.linkpoint.core.net.BasicNetworkMonitor(initialOnline = true),
                    scope,
                )
                val s = ViewerSession(
                    singleUseHttp,
                    scope,
                    errorRecoveryManager = recovery,
                    eventQueueBaseBackoffMs = 20L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    eventQueueMinHeldPollMs = 0L,
                )
                try {
                    s.connect(login(west, "http://caps.test/west/seed"))
                    val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }
                    val _ = s.capabilities.awaitStateValue(what = "west EventQueueGet") {
                        it["EventQueueGet"]?.takeIf { eq -> eq == "http://caps.test/west/eq" }
                    }

                    val eastSeed = "http://caps.test/east/seed"
                    // Deliver CrossedRegion on BOTH EventQueue and UDP for the same (ip, port, seedCapability).
                    queues.queue("west").add(simEvent("CrossedRegion", "RegionData", east, eastSeed))
                    west.inject(udpCrossedRegionPacket(west.agent, east, eastSeed))

                    val _ = s.region.awaitStateValue(what = "East region") { it?.takeIf { r -> r.name == "East" } }
                    val _ = s.capabilities.awaitStateValue(what = "east EventQueueGet") {
                        it["EventQueueGet"]?.takeIf { eq -> eq == "http://caps.test/east/eq" }
                    }
                    val eastCircuit = s.currentCircuit
                    val _ = s.scene.awaitObject(5)

                    // Populate scene object and heightmap patch in East to prove late duplicates never wipe them.
                    val landmarkPrimId = UUID.randomUUID()
                    s.scene.putForTest(
                        SimObject(
                            localId = 777L,
                            fullId = landmarkPrimId,
                            pcode = PCode.PRIM,
                            position = Vec3(12f, 128f, 30f),
                        ),
                    )
                    s.heightmap.put(app.linkpoint.core.terrain.TerrainPatch(0, 0, FloatArray(256) { 24f }))
                    assertEquals(1, s.heightmap.patchCount)

                    // Send a late duplicate CrossedRegion via EventQueue and UDP after the crossing has finished.
                    queues.queue("east").add(simEvent("CrossedRegion", "RegionData", east, eastSeed))
                    east.inject(udpCrossedRegionPacket(west.agent, east, eastSeed))
                    delay(200)

                    assertEquals("enterSimulator must run exactly once for East", 1, east.distinctClients)
                    assertEquals(1, east.circuitCodeCount)
                    assertEquals(1, east.received.count { it == Msg.CompleteAgentMovement })
                    assertEquals("single-use seedCapability must be POSTed exactly once", 1, seedPostCounts[eastSeed]?.get())
                    assertEquals(eastCircuit, s.currentCircuit)
                    assertNotNull("scene objects must not be wiped by duplicate CrossedRegion", s.scene.findByFullId(landmarkPrimId))
                    assertEquals("heightmap must not be wiped by duplicate CrossedRegion", 1, s.heightmap.patchCount)
                    assertEquals("http://caps.test/east/eq", s.capabilities.value["EventQueueGet"])
                    assertTrue(
                        "duplicate handoff suppression must be logged to errorRecoveryManager",
                        recovery.telemetryLogs.value.any { it.code == "REGION_HANDOFF_DUPLICATE_SUPPRESSED" },
                    )
                } finally {
                    s.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test fun rapidConsecutiveCrossedRegionCancelsPriorInFlightCrossingAndEntersNewerRegion() = runBlocking {
        FakeSim("RegionA", 1000, 1001).use { regionA ->
            FakeSim("RegionB", 1001, 1001).use { regionB ->
                FakeSim("RegionC", 1002, 1001).use { regionC ->
                    // RegionB ignores handshake packets so the first crossing stays in-flight.
                    regionB.ignoreFirstClients = 10
                    val caps = Caps()
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    val s = ViewerSession(
                        caps.http(),
                        scope,
                        handshakeTimeoutMs = 10_000L,
                        eventQueueBaseBackoffMs = 20L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                        eventQueueMinHeldPollMs = 0L,
                    )
                    try {
                        s.connect(login(regionA, caps.seed("a")))
                        val _ = s.region.awaitStateValue(what = "RegionA") { it?.takeIf { r -> r.name == "RegionA" } }

                        // Cross A -> B (stalls waiting for handshake).
                        caps.queue("a").add(simEvent("CrossedRegion", "RegionData", regionB, caps.seed("b")))
                        regionB.awaitCondition(timeoutMs = 3_000, what = "RegionB in-flight attempt") {
                            it.distinctClients >= 1
                        }

                        // Immediately cross to RegionC: must cancel in-flight RegionB job and enter RegionC cleanly.
                        caps.queue("a").add(simEvent("CrossedRegion", "RegionData", regionC, caps.seed("c")))
                        val _ = s.region.awaitStateValue(timeoutMs = 5_000, what = "RegionC") {
                            it?.takeIf { r -> r.name == "RegionC" }
                        }
                        assertEquals(ConnectionState.CONNECTED, s.state.value)
                        val _ = s.capabilities.awaitStateValue(what = "RegionC EventQueueGet") {
                            it["EventQueueGet"]?.takeIf { eq -> eq == caps.eq("c") }
                        }
                        s.sendChat("arrived in C")
                        val _ = regionC.awaitChat { it == "arrived in C" }
                    } finally {
                        s.logout()
                        scope.cancel()
                    }
                }
            }
        }
    }

    @Test fun failedCrossedRegionClearsInFlightStateSoRetryToSameDestinationSucceeds() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                // Drop the first arrival so the first CrossedRegion attempt times out.
                east.ignoreFirstClients = 1
                val caps = Caps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s = ViewerSession(
                    caps.http(),
                    scope,
                    handshakeTimeoutMs = 250L,
                    eventQueueBaseBackoffMs = 20L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    eventQueueMinHeldPollMs = 0L,
                )
                val notices = s.notices.recordIn(scope)
                try {
                    s.connect(login(west, caps.seed("west")))
                    val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }

                    val eastSeed = caps.seed("east")
                    caps.queue("west").add(simEvent("CrossedRegion", "RegionData", east, eastSeed))
                    val err = notices.awaitStateValue(timeoutMs = 5_000, what = "crossing failure notice") { list ->
                        list.filterIsInstance<ViewerNotice.Error>().firstOrNull()
                    }
                    assertTrue(err.text, err.text.contains("Crossing into the next region failed"))
                    assertEquals("West", s.region.value?.name)

                    // Retrying the exact same destination (ip, port, seedCapability) must now succeed.
                    caps.queue("west").add(simEvent("CrossedRegion", "RegionData", east, eastSeed))
                    val _ = s.region.awaitStateValue(timeoutMs = 5_000, what = "East region on retry") {
                        it?.takeIf { r -> r.name == "East" }
                    }
                    assertEquals(ConnectionState.CONNECTED, s.state.value)
                } finally {
                    s.logout()
                    scope.cancel()
                }
            }
        }
    }
}
