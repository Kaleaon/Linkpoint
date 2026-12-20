package app.linkpoint.core

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.AvatarPrefetchHooks
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class BackgroundPowerProfileTest {
    private class ScriptedCaps {
        val queues = ScriptedEventQueues()

        fun queue(sim: String) = queues.queue(sim)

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

    private fun loginResult(sim: FakeSim, seedCap: String = "") = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedCap,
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

    private fun decodeThrottleBps(body: ByteArray): List<Float> {
        val r = WireReader(body)
        val _ = r.uuid() // AgentID
        val _ = r.uuid() // SessionID
        val _ = r.u32() // CircuitCode
        val _ = r.u32() // GenCounter
        val raw = r.bin1()
        val tr = WireReader(raw)
        return List(7) { tr.f32() }
    }

    private fun decodeAgentUpdateFarMeters(body: ByteArray): Float {
        val r = WireReader(body)
        val _ = r.uuid() // AgentID
        val _ = r.uuid() // SessionID
        val _ = r.vec3() // BodyRotation
        val _ = r.vec3() // HeadRotation
        val _ = r.u8() // State
        val _ = r.vec3() // CameraCenter
        val _ = r.vec3() // CameraAtAxis
        val _ = r.vec3() // CameraLeftAxis
        val _ = r.vec3() // CameraUpAxis
        return r.f32() // Far
    }

    private fun regionHandshakeBody(regionName: String): ByteArray = WireWriter()
        .u32(0)
        .u8(13)
        .str1(regionName)
        .uuid(UUID.randomUUID())
        .bool(false)
        .f32(20f)
        .f32(1f)
        .uuid(UUID.randomUUID())
        .also { w ->
            repeat(4) { val _ = w.uuid(UUID(0, 0)) }
            repeat(4) { val _ = w.uuid(UUID(9, it.toLong())) }
            repeat(4) { val _ = w.f32(10f + it) }
            repeat(4) { val _ = w.f32(40f) }
        }
        .toByteArray()

    @Test
    fun profileConstantsAndFarClamping() {
        val fg = BackgroundPowerProfile.FOREGROUND
        val bg = BackgroundPowerProfile.BACKGROUND_PAUSED

        assertFalse(fg.isBackgroundPaused)
        assertTrue(bg.isBackgroundPaused)
        assertEquals(Messages.DEFAULT_THROTTLE, fg.throttleBps)
        assertEquals(Messages.BACKGROUND_THROTTLE, bg.throttleBps)
        assertEquals(7, Messages.BACKGROUND_THROTTLE.size)
        assertTrue(
            "BACKGROUND_THROTTLE aggregate must be well below DEFAULT_THROTTLE",
            Messages.BACKGROUND_THROTTLE.sum() < Messages.DEFAULT_THROTTLE.sum() * 0.1f,
        )
        assertTrue(
            "BACKGROUND_THROTTLE must keep non-zero resend and task budgets for reliable control/chat/IM",
            Messages.BACKGROUND_THROTTLE[0] > 0f && Messages.BACKGROUND_THROTTLE[4] > 0f,
        )

        assertNull(fg.maxFarMeters)
        assertEquals(BackgroundPowerProfile.BACKGROUND_MAX_FAR_METERS, bg.maxFarMeters)
        assertTrue(fg.avatarPrefetchEnabled)
        assertFalse(bg.avatarPrefetchEnabled)
        assertTrue(fg.aoStandCycleEnabled)
        assertFalse(bg.aoStandCycleEnabled)
        assertTrue(fg.spatialAudioTickEnabled)
        assertFalse(bg.spatialAudioTickEnabled)

        assertEquals(256f, fg.clampFarMeters(256f), 0.001f)
        assertEquals(BackgroundPowerProfile.BACKGROUND_MAX_FAR_METERS, bg.clampFarMeters(256f), 0.001f)
        assertEquals(16f, bg.clampFarMeters(16f), 0.001f)
        assertEquals(fg, BackgroundPowerProfile.forPausedState(false))
        assertEquals(bg, BackgroundPowerProfile.forPausedState(true))

        assertEquals(BackgroundPowerProfile.FOREGROUND_IDLE_AGENT_UPDATE_INTERVAL_MS, fg.idleAgentUpdateIntervalMs)
        assertEquals(BackgroundPowerProfile.BACKGROUND_IDLE_AGENT_UPDATE_INTERVAL_MS, bg.idleAgentUpdateIntervalMs)
        assertTrue(
            "Paused AgentUpdate interval must be in 20..30s to allow cellular radio dormancy",
            bg.idleAgentUpdateIntervalMs in 20_000L..30_000L,
        )
        assertEquals(BackgroundPowerProfile.FOREGROUND_WATCHDOG_INTERVAL_MS, fg.watchdogIntervalMs)
        assertEquals(BackgroundPowerProfile.BACKGROUND_WATCHDOG_INTERVAL_MS, bg.watchdogIntervalMs)
        assertTrue(
            "Paused watchdog interval must be in 20..30s",
            bg.watchdogIntervalMs in 20_000L..30_000L,
        )
        assertEquals(BackgroundPowerProfile.FOREGROUND_CIRCUIT_PING_SILENCE_MS, fg.circuitPingSilenceMs)
        assertEquals(BackgroundPowerProfile.BACKGROUND_CIRCUIT_PING_SILENCE_MS, bg.circuitPingSilenceMs)
        assertTrue(
            "Paused Circuit ping silence must be in 20..30s and allow 3x5s ping retries before 60s silenceTimeoutMs",
            bg.circuitPingSilenceMs in 20_000L..30_000L && bg.circuitPingSilenceMs + 15_000L < 60_000L,
        )
    }

    @Test
    fun defaultPausedIntervalsAdaptToPowerProfileAndSkipPeriodicChildAgentUpdates(): Unit = runBlocking {
        FakeSim("RootDefaultPowerSim", 1000, 1001).use { root ->
            FakeSim("ChildDefaultPowerSim", 1001, 1001).use { child ->
                val caps = ScriptedCaps()
                val fakeMono = FakeMonotonicClock(5_000L)
                val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val createdCircuits = ConcurrentHashMap<Int, app.linkpoint.core.net.Circuit>()
                val session = ViewerSession(
                    http = caps.http(),
                    scope = sc,
                    circuitFactory = { s, h, p ->
                        app.linkpoint.core.net.Circuit(
                            scope = s,
                            remote = java.net.InetSocketAddress(java.net.InetAddress.getByName(h), p),
                            resendIntervalMs = 60_000L,
                            ackIntervalMs = 20L,
                            monotonicClock = fakeMono::get,
                            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                        ).also { createdCircuits[p] = it }
                    },
                    monotonicClock = fakeMono::get,
                    backgroundPauseDelayMs = 10_000L,
                    backgroundPauseDelay = fakeMono::awaitDelay,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    logoutTimeoutMs = DEFAULT_TEST_LOGOUT_TIMEOUT_MS,
                )
                try {
                    session.connect(loginResult(root, caps.seed("root")))
                    assertEquals(ConnectionState.CONNECTED, session.state.value)

                    caps.queue("root").add(
                        mapOf(
                            "message" to "EnableSimulator",
                            "body" to mapOf(
                                "SimulatorInfo" to listOf(
                                    mapOf(
                                        "Handle" to ByteArray(8),
                                        "IP" to byteArrayOf(127, 0, 0, 1),
                                        "Port" to child.socket.localPort,
                                    ),
                                ),
                            ),
                        ),
                    )
                    val _ = child.awaitPacket(Msg.UseCircuitCode)

                    val rootCircuit = createdCircuits.getValue(root.socket.localPort)
                    val childCircuit = createdCircuits.getValue(child.socket.localPort)

                    assertEquals(BackgroundPowerProfile.FOREGROUND_IDLE_AGENT_UPDATE_INTERVAL_MS, session.idleAgentUpdateIntervalMs())
                    assertEquals(BackgroundPowerProfile.FOREGROUND_WATCHDOG_INTERVAL_MS, session.activeWatchdogIntervalMs())
                    assertEquals(BackgroundPowerProfile.FOREGROUND_CIRCUIT_PING_SILENCE_MS, rootCircuit.currentPingSilenceMs)
                    assertEquals(BackgroundPowerProfile.FOREGROUND_CIRCUIT_PING_SILENCE_MS, childCircuit.currentPingSilenceMs)

                    // Transition to background pause -> default intervals adapt to BACKGROUND_PAUSED (25s).
                    session.setForeground(false)
                    fakeMono.awaitWaiter()
                    fakeMono.advanceBy(10_000L)
                    val _ = session.powerProfile.awaitState(what = "background power profile") { it.isBackgroundPaused }

                    assertEquals(BackgroundPowerProfile.BACKGROUND_IDLE_AGENT_UPDATE_INTERVAL_MS, session.idleAgentUpdateIntervalMs())
                    assertEquals(BackgroundPowerProfile.BACKGROUND_WATCHDOG_INTERVAL_MS, session.activeWatchdogIntervalMs())
                    assertEquals(BackgroundPowerProfile.BACKGROUND_CIRCUIT_PING_SILENCE_MS, rootCircuit.currentPingSilenceMs)
                    assertEquals(BackgroundPowerProfile.BACKGROUND_CIRCUIT_PING_SILENCE_MS, childCircuit.currentPingSilenceMs)

                    // Returning to foreground immediately restores foreground intervals on session and circuits.
                    session.setForeground(true)
                    val _ = session.powerProfile.awaitState(what = "foreground power profile") { !it.isBackgroundPaused }
                    assertEquals(BackgroundPowerProfile.FOREGROUND_IDLE_AGENT_UPDATE_INTERVAL_MS, session.idleAgentUpdateIntervalMs())
                    assertEquals(BackgroundPowerProfile.FOREGROUND_WATCHDOG_INTERVAL_MS, session.activeWatchdogIntervalMs())
                    assertEquals(BackgroundPowerProfile.FOREGROUND_CIRCUIT_PING_SILENCE_MS, rootCircuit.currentPingSilenceMs)
                    assertEquals(BackgroundPowerProfile.FOREGROUND_CIRCUIT_PING_SILENCE_MS, childCircuit.currentPingSilenceMs)
                } finally {
                    session.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun pausedPeriodicAgentUpdatesTargetOnlyRootCircuitAndResumeRestoresChildBroadcasts(): Unit = runBlocking {
        FakeSim("RootPausedOnlySim", 1000, 1001).use { root ->
            FakeSim("ChildPausedOnlySim", 1001, 1001).use { child ->
                val caps = ScriptedCaps()
                val fakeMono = FakeMonotonicClock(5_000L)
                val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = ViewerSession(
                    http = caps.http(),
                    scope = sc,
                    monotonicClock = fakeMono::get,
                    backgroundPauseDelayMs = 10_000L,
                    backgroundPauseDelay = fakeMono::awaitDelay,
                    foregroundIdleUpdateIntervalMs = 80L,
                    backgroundIdleUpdateIntervalMs = 80L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    logoutTimeoutMs = DEFAULT_TEST_LOGOUT_TIMEOUT_MS,
                )
                try {
                    session.connect(loginResult(root, caps.seed("root")))
                    assertEquals(ConnectionState.CONNECTED, session.state.value)

                    caps.queue("root").add(
                        mapOf(
                            "message" to "EnableSimulator",
                            "body" to mapOf(
                                "SimulatorInfo" to listOf(
                                    mapOf(
                                        "Handle" to ByteArray(8),
                                        "IP" to byteArrayOf(127, 0, 0, 1),
                                        "Port" to child.socket.localPort,
                                    ),
                                ),
                            ),
                        ),
                    )
                    val _ = child.awaitPacket(Msg.UseCircuitCode)

                    // Enter background pause and wait for the one-shot pause transition AgentUpdate on child.
                    child.agentUpdates.clear()
                    session.setForeground(false)
                    fakeMono.awaitWaiter()
                    fakeMono.advanceBy(10_000L)
                    val _ = session.agentPaused.awaitState(what = "agentPaused true") { it }
                    val _ = child.awaitState(what = "initial paused child Far clamp") { sim ->
                        sim.agentUpdates
                            .map(::decodeAgentUpdateFarMeters)
                            .lastOrNull { abs(it - BackgroundPowerProfile.BACKGROUND_MAX_FAR_METERS) < 0.1f }
                    }

                    // Clear both buffers and verify periodic paused AgentUpdates go ONLY to root, never child.
                    root.agentUpdates.clear()
                    child.agentUpdates.clear()
                    root.awaitCondition(what = "three paused periodic AgentUpdates on root") { it.agentUpdates.size >= 3 }
                    assertEquals(
                        "Paused periodic AgentUpdate ticks must skip child circuits",
                        0,
                        child.agentUpdates.size,
                    )

                    // Resuming to foreground immediately restores child AgentUpdate broadcasts.
                    session.setForeground(true)
                    child.awaitCondition(what = "resumed child AgentUpdate") { it.agentUpdates.isNotEmpty() }
                } finally {
                    session.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun pauseResumeHandshakesAndRebindEnforceBackgroundThrottleAndClampedFarAcrossRootAndChild(): Unit = runBlocking {
        FakeSim("RootPowerSim", 1000, 1001).use { root ->
            FakeSim("ChildPowerSim", 1001, 1001).use { child ->
                val caps = ScriptedCaps()
                val fakeMono = FakeMonotonicClock(5_000L)
                val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = ViewerSession(
                    http = caps.http(),
                    scope = sc,
                    monotonicClock = fakeMono::get,
                    backgroundPauseDelayMs = 10_000L,
                    backgroundPauseDelay = fakeMono::awaitDelay,
                    foregroundIdleUpdateIntervalMs = 1_000L,
                    backgroundIdleUpdateIntervalMs = 2_000L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                try {
                    session.connect(loginResult(root, caps.seed("root")))
                    assertEquals(ConnectionState.CONNECTED, session.state.value)
                    assertEquals(BackgroundPowerProfile.FOREGROUND, session.powerProfile.value)

                    // Configure foreground draw distance above background ceiling.
                    session.updateDrawDistance(256f)
                    assertEquals(256f, session.configuredDrawDistanceMeters, 0.01f)

                    // Connect child simulator via EnableSimulator.
                    caps.queue("root").add(
                        mapOf(
                            "message" to "EnableSimulator",
                            "body" to mapOf(
                                "SimulatorInfo" to listOf(
                                    mapOf(
                                        "Handle" to ByteArray(8),
                                        "IP" to byteArrayOf(127, 0, 0, 1),
                                        "Port" to child.socket.localPort,
                                    ),
                                ),
                            ),
                        ),
                    )
                    val _ = child.awaitPacket(Msg.UseCircuitCode)

                    // Clear prior packets before transitioning to background pause.
                    root.packets.clear()
                    root.agentUpdates.clear()
                    child.packets.clear()
                    child.agentUpdates.clear()

                    // Background past debounce delay -> AgentPause + BACKGROUND_THROTTLE + clamped Far on root and child.
                    session.setForeground(false)
                    fakeMono.awaitWaiter()
                    fakeMono.advanceBy(10_000L)
                    val _ = session.powerProfile.awaitState(what = "background power profile") { it.isBackgroundPaused }
                    assertEquals(BackgroundPowerProfile.BACKGROUND_PAUSED, session.powerProfile.value)
                    assertEquals(
                        "configured drawDistanceMeters must not be mutated during background pause",
                        256f,
                        session.configuredDrawDistanceMeters,
                        0.01f,
                    )

                    val rootPauseThrottle = root.awaitState(what = "root BACKGROUND_THROTTLE") { sim ->
                        sim.packets
                            .filter { it.first == Msg.AgentThrottle }
                            .map { decodeThrottleBps(it.second) }
                            .lastOrNull { it == Messages.BACKGROUND_THROTTLE }
                    }
                    assertEquals(Messages.BACKGROUND_THROTTLE, rootPauseThrottle)

                    val childPauseThrottle = child.awaitState(what = "child BACKGROUND_THROTTLE") { sim ->
                        sim.packets
                            .filter { it.first == Msg.AgentThrottle }
                            .map { decodeThrottleBps(it.second) }
                            .lastOrNull { it == Messages.BACKGROUND_THROTTLE }
                    }
                    assertEquals(Messages.BACKGROUND_THROTTLE, childPauseThrottle)

                    val rootPauseFar = root.awaitState(what = "root clamped AgentUpdate") { sim ->
                        sim.agentUpdates
                            .map(::decodeAgentUpdateFarMeters)
                            .lastOrNull { abs(it - BackgroundPowerProfile.BACKGROUND_MAX_FAR_METERS) < 0.1f }
                    }
                    assertEquals(BackgroundPowerProfile.BACKGROUND_MAX_FAR_METERS, rootPauseFar, 0.1f)

                    val childPauseFar = child.awaitState(what = "child clamped AgentUpdate") { sim ->
                        sim.agentUpdates
                            .map(::decodeAgentUpdateFarMeters)
                            .lastOrNull { abs(it - BackgroundPowerProfile.BACKGROUND_MAX_FAR_METERS) < 0.1f }
                    }
                    assertEquals(BackgroundPowerProfile.BACKGROUND_MAX_FAR_METERS, childPauseFar, 0.1f)

                    // Child & root RegionHandshake while background-paused must keep BACKGROUND_THROTTLE and clamped Far.
                    root.packets.clear()
                    child.packets.clear()
                    child.agentUpdates.clear()
                    root.inject(Outgoing(Msg.RegionHandshake, regionHandshakeBody("RootPowerSim"), true))
                    child.inject(Outgoing(Msg.RegionHandshake, regionHandshakeBody("ChildPowerSim"), true))

                    val rootHandshakeThrottle = root.awaitState(what = "root paused RegionHandshake throttle") { sim ->
                        sim.packets
                            .filter { it.first == Msg.AgentThrottle }
                            .map { decodeThrottleBps(it.second) }
                            .lastOrNull()
                    }
                    assertEquals(Messages.BACKGROUND_THROTTLE, rootHandshakeThrottle)

                    val childHandshakeThrottle = child.awaitState(what = "child paused RegionHandshake throttle") { sim ->
                        sim.packets
                            .filter { it.first == Msg.AgentThrottle }
                            .map { decodeThrottleBps(it.second) }
                            .lastOrNull()
                    }
                    assertEquals(Messages.BACKGROUND_THROTTLE, childHandshakeThrottle)

                    val childHandshakeFar = child.awaitState(what = "child paused RegionHandshake far") { sim ->
                        sim.agentUpdates.map(::decodeAgentUpdateFarMeters).lastOrNull()
                    }
                    assertEquals(BackgroundPowerProfile.BACKGROUND_MAX_FAR_METERS, childHandshakeFar, 0.1f)

                    // rebindActiveTransport() while background-paused must preserve BACKGROUND_THROTTLE and clamped Far.
                    root.packets.clear()
                    root.agentUpdates.clear()
                    child.packets.clear()
                    child.agentUpdates.clear()
                    assertTrue(session.rebindActiveTransport())
                    assertTrue(session.agentPaused.value)

                    val rootRebindThrottle = root.awaitState(what = "root paused rebind throttle") { sim ->
                        sim.packets
                            .filter { it.first == Msg.AgentThrottle }
                            .map { decodeThrottleBps(it.second) }
                            .lastOrNull()
                    }
                    assertEquals(Messages.BACKGROUND_THROTTLE, rootRebindThrottle)

                    val childRebindThrottle = child.awaitState(what = "child paused rebind throttle") { sim ->
                        sim.packets
                            .filter { it.first == Msg.AgentThrottle }
                            .map { decodeThrottleBps(it.second) }
                            .lastOrNull()
                    }
                    assertEquals(Messages.BACKGROUND_THROTTLE, childRebindThrottle)

                    val rootRebindFar = root.awaitState(what = "root paused rebind far") { sim ->
                        sim.agentUpdates.map(::decodeAgentUpdateFarMeters).lastOrNull()
                    }
                    assertEquals(BackgroundPowerProfile.BACKGROUND_MAX_FAR_METERS, rootRebindFar, 0.1f)

                    val childRebindFar = child.awaitState(what = "child paused rebind far") { sim ->
                        sim.agentUpdates.map(::decodeAgentUpdateFarMeters).lastOrNull()
                    }
                    assertEquals(BackgroundPowerProfile.BACKGROUND_MAX_FAR_METERS, childRebindFar, 0.1f)

                    // Returning to foreground restores DEFAULT_THROTTLE and original 256m drawDistanceMeters on root and child.
                    root.packets.clear()
                    root.agentUpdates.clear()
                    child.packets.clear()
                    child.agentUpdates.clear()
                    session.setForeground(true)
                    assertEquals(BackgroundPowerProfile.FOREGROUND, session.powerProfile.value)

                    val _ = root.awaitPacket(Msg.AgentResume)
                    val rootResumeThrottle = root.awaitState(what = "root DEFAULT_THROTTLE on resume") { sim ->
                        sim.packets
                            .filter { it.first == Msg.AgentThrottle }
                            .map { decodeThrottleBps(it.second) }
                            .lastOrNull { it == Messages.DEFAULT_THROTTLE }
                    }
                    assertEquals(Messages.DEFAULT_THROTTLE, rootResumeThrottle)

                    val childResumeThrottle = child.awaitState(what = "child DEFAULT_THROTTLE on resume") { sim ->
                        sim.packets
                            .filter { it.first == Msg.AgentThrottle }
                            .map { decodeThrottleBps(it.second) }
                            .lastOrNull { it == Messages.DEFAULT_THROTTLE }
                    }
                    assertEquals(Messages.DEFAULT_THROTTLE, childResumeThrottle)

                    val rootResumeFar = root.awaitState(what = "root restored 256m far") { sim ->
                        sim.agentUpdates
                            .map(::decodeAgentUpdateFarMeters)
                            .lastOrNull { abs(it - 256f) < 0.1f }
                    }
                    assertEquals(256f, rootResumeFar, 0.1f)

                    val childResumeFar = child.awaitState(what = "child restored 256m far") { sim ->
                        sim.agentUpdates
                            .map(::decodeAgentUpdateFarMeters)
                            .lastOrNull { abs(it - 256f) < 0.1f }
                    }
                    assertEquals(256f, childResumeFar, 0.1f)
                } finally {
                    session.logout()
                    sc.cancel()
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun avatarPrefetcherSuspendsWhileDisabledAndRunsSingleCatchUpPassOnResumeIfSceneChanged(): Unit = runBlocking {
        val tempDir = Files.createTempDirectory("prefetch-power-test").toFile()
        // Virtual-time dispatcher for the prefetcher loop (injected via the engine's
        // ioDispatcher): its only timer is the poll interval, so advancing virtual time
        // proves the paused loop issues zero wakeups with no wall-clock sleep or polling.
        val scheduler = TestCoroutineScheduler()
        val sc = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        try {
            val manager = AssetCacheManager(
                initialRootDir = tempDir,
                initialTotalLimitBytes = 16L * 1024L * 1024L,
                freeSpaceProvider = { 2L * 1024L * 1024L * 1024L },
            )
            val engine = BackgroundAssetCacheEngine(
                cacheManager = manager,
                scope = sc,
                sweepIntervalMs = 60_000L,
                ioDispatcher = StandardTestDispatcher(scheduler),
            )
            val scene = SceneStore()
            val avatarId = UUID.randomUUID()
            val tex1 = UUID.randomUUID()
            val tex2 = UUID.randomUUID()

            fun avatarTextureEntry(vararg slots: Pair<Int, UUID>): TextureEntry = TextureEntry.parse(
                TextureEntry(
                    default = FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    faces = slots.toMap().mapValues { (_, id) ->
                        FaceAppearance(id, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
                    },
                ).serialize(),
            )!!

            scene.putForTest(
                SimObject(
                    localId = 1L,
                    fullId = avatarId,
                    pcode = PCode.AVATAR,
                    position = Vec3(128f, 128f, 25f),
                    textures = avatarTextureEntry(AvatarTextureSlots.HEAD_BAKED to tex1),
                ),
            )

            val enabled = MutableStateFlow(true)
            val scenePolls = AtomicInteger(0)
            val textureRequests = AtomicInteger(0)
            val hooks = AvatarPrefetchHooks(
                requestMesh = {},
                requestMaterial = {},
                requestTexture = { textureRequests.incrementAndGet() },
                requestSculpt = {},
                requestAnim = {},
            )

            engine.startAvatarPrefetcher(
                sceneProvider = {
                    scenePolls.incrementAndGet()
                    scene
                },
                selfIdProvider = { avatarId },
                hooks = hooks,
                pollIntervalMs = 30L,
                enabled = enabled,
            )

            // Initial foreground prefetch pass runs with no virtual-time advance.
            scheduler.runCurrent()
            assertEquals("initial foreground pass should prefetch tex1", 1, textureRequests.get())

            // Disable prefetcher -> zero polls and zero requests while paused.
            enabled.value = false
            scheduler.runCurrent()
            val pollsWhenPaused = scenePolls.get()
            val requestsWhenPaused = textureRequests.get()

            // Advance scene structuralVersion twice while paused.
            scene.putForTest(
                SimObject(
                    localId = 2L,
                    fullId = UUID.randomUUID(),
                    pcode = PCode.AVATAR,
                    position = Vec3(130f, 128f, 25f),
                    textures = avatarTextureEntry(AvatarTextureSlots.UPPER_BAKED to tex2),
                ),
            )
            scene.putForTest(
                SimObject(
                    localId = 3L,
                    fullId = UUID.randomUUID(),
                    pcode = PCode.AVATAR,
                    position = Vec3(131f, 128f, 25f),
                    textures = avatarTextureEntry(AvatarTextureSlots.UPPER_BAKED to tex2),
                ),
            )

            scheduler.advanceTimeBy(180L) // 6x pollIntervalMs of virtual time.
            scheduler.runCurrent()
            assertEquals("paused prefetcher must issue zero polling wakeups", pollsWhenPaused, scenePolls.get())
            assertEquals("paused prefetcher must issue zero prefetch requests", requestsWhenPaused, textureRequests.get())

            // Resume -> runs a single catch-up pass immediately (warming tex1 + tex2 once).
            enabled.value = true
            scheduler.runCurrent()
            assertEquals(
                "resuming after structuralVersion change should run a single catch-up pass (2 distinct textures)",
                requestsWhenPaused + 2,
                textureRequests.get(),
            )

            // Pause and resume WITHOUT changing structuralVersion -> zero extra prefetch requests.
            val requestsAfterCatchUp = textureRequests.get()
            enabled.value = false
            scheduler.runCurrent()
            enabled.value = true
            scheduler.runCurrent()
            scheduler.advanceTimeBy(120L)
            scheduler.runCurrent()
            assertEquals(
                "resuming without structuralVersion change must not run a redundant prefetch pass",
                requestsAfterCatchUp,
                textureRequests.get(),
            )

            engine.stop()
        } finally {
            sc.cancel()
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun maxPendingWriteBytesTriggersSyncPutImmediateFallbackWithoutDroppingWrites(): Unit = runBlocking {
        val tempDir = Files.createTempDirectory("write-behind-cap-test").toFile()
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val writerPaused = CountDownLatch(1)
        val allowWriterResume = CountDownLatch(1)
        val backgroundDiskKeys = ConcurrentHashMap.newKeySet<String>()
        try {
            val manager = AssetCacheManager(
                initialRootDir = tempDir,
                initialTotalLimitBytes = 16L * 1024L * 1024L,
                freeSpaceProvider = { 2L * 1024L * 1024L * 1024L },
            )
            val engine = BackgroundAssetCacheEngine(
                cacheManager = manager,
                scope = sc,
                ioDispatcher = Dispatchers.Default,
                sweepIntervalMs = 60_000L,
                maxPendingWriteBytes = 4_096L,
            )
            engine.beforeDiskWrite = { bucket, key ->
                if (bucket == CacheBucket.TEXTURES) {
                    val _ = backgroundDiskKeys.add(key)
                    if (key == "first") {
                        writerPaused.countDown()
                        val _ = allowWriterResume.await(5, TimeUnit.SECONDS)
                    }
                }
            }
            engine.start()

            val firstPayload = ByteArray(3_000) { 0x11 }
            val secondPayload = ByteArray(3_000) { 0x22 }

            // First write fits within the 4 KiB write-behind budget and pauses in the background writer.
            manager.textures.put("first", firstPayload)
            assertTrue("Background writer should pick up first write", writerPaused.await(5, TimeUnit.SECONDS))

            // Second write would exceed 4 KiB pending write-behind bytes -> must fall back to sync putImmediate.
            manager.textures.put("second", secondPayload)
            assertEquals("Only the first write should remain pending in background queue", 1, engine.telemetry.value.pendingWrites)
            assertFalse("Second write must bypass background writer via sync putImmediate", backgroundDiskKeys.contains("second"))
            assertArrayEquals("Sync fallback write must be immediately readable", secondPayload, manager.textures.get("second"))

            allowWriterResume.countDown()
            engine.flushPendingWrites()

            assertArrayEquals("First write must still flush cleanly", firstPayload, manager.textures.get("first"))
            assertArrayEquals("Second write must remain persisted on disk", secondPayload, manager.textures.get("second"))
            engine.stop()
        } finally {
            allowWriterResume.countDown()
            sc.cancel()
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun trimMemoryAggressiveDrainsQueuedWriteBehindCopies(): Unit = runBlocking {
        val tempDir = Files.createTempDirectory("write-behind-trim-test").toFile()
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val writerPaused = CountDownLatch(1)
        val allowWriterResume = CountDownLatch(1)
        val diskWriteKeys = ConcurrentHashMap.newKeySet<String>()
        try {
            val manager = AssetCacheManager(
                initialRootDir = tempDir,
                initialTotalLimitBytes = 16L * 1024L * 1024L,
                freeSpaceProvider = { 2L * 1024L * 1024L * 1024L },
            )
            val engine = BackgroundAssetCacheEngine(
                cacheManager = manager,
                scope = sc,
                ioDispatcher = Dispatchers.Default,
                sweepIntervalMs = 60_000L,
                maxPendingWriteBytes = 1024L * 1024L,
            )
            engine.beforeDiskWrite = { bucket, key ->
                if (bucket == CacheBucket.TEXTURES) {
                    val _ = diskWriteKeys.add(key)
                    if (key == "inflight") {
                        writerPaused.countDown()
                        val _ = allowWriterResume.await(5, TimeUnit.SECONDS)
                    }
                }
            }
            engine.start()

            manager.textures.put("inflight", ByteArray(1_024) { 0x01 })
            assertTrue("Background writer should pause on inflight write", writerPaused.await(5, TimeUnit.SECONDS))

            val queuedPayload = ByteArray(1_024) { 0x02 }
            manager.textures.put("queued_1", queuedPayload)
            manager.textures.put("queued_2", queuedPayload)
            manager.textures.put("queued_3", queuedPayload)
            assertEquals(4, engine.telemetry.value.pendingWrites)

            // Non-aggressive trim preserves queued write-behind entries.
            engine.trimMemory(aggressive = false)
            assertEquals(4, engine.telemetry.value.pendingWrites)
            assertArrayEquals(queuedPayload, manager.textures.get("queued_1"))

            // Aggressive trim clears pendingWrites and drains writeQueue entries.
            engine.trimMemory(aggressive = true)
            assertEquals(0, engine.telemetry.value.pendingWrites)
            assertNull(manager.textures.get("queued_1"))
            assertNull(manager.textures.get("queued_2"))
            assertNull(manager.textures.get("queued_3"))

            allowWriterResume.countDown()

            // A fresh write after aggressive trim still flushes normally while drained items never hit disk.
            val afterTrimPayload = ByteArray(512) { 0x33 }
            manager.textures.put("after_trim", afterTrimPayload)
            engine.flushPendingWrites()

            assertArrayEquals(afterTrimPayload, manager.textures.get("after_trim"))
            assertFalse("Drained queued_1 must not reach disk writer", diskWriteKeys.contains("queued_1"))
            assertFalse("Drained queued_2 must not reach disk writer", diskWriteKeys.contains("queued_2"))
            assertFalse("Drained queued_3 must not reach disk writer", diskWriteKeys.contains("queued_3"))
            assertNull(manager.textures.get("queued_1"))
            assertNull(manager.textures.get("queued_2"))
            assertNull(manager.textures.get("queued_3"))

            engine.stop()
        } finally {
            allowWriterResume.countDown()
            sc.cancel()
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun startAvatarPrefetcherRespectsMaxAvatarsCap(): Unit = runBlocking {
        val tempDir = Files.createTempDirectory("prefetch-cap-test").toFile()
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = AssetCacheManager(
                initialRootDir = tempDir,
                initialTotalLimitBytes = 16L * 1024L * 1024L,
                freeSpaceProvider = { 2L * 1024L * 1024L * 1024L },
            )
            val engine = BackgroundAssetCacheEngine(
                cacheManager = manager,
                scope = sc,
                ioDispatcher = Dispatchers.Default,
                sweepIntervalMs = 60_000L,
            )

            fun avatarTextureEntry(slot: Int, textureId: UUID): TextureEntry = TextureEntry.parse(
                TextureEntry(
                    default = FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    faces = mapOf(
                        slot to FaceAppearance(textureId, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    ),
                ).serialize(),
            )!!

            val scene = SceneStore()
            val selfId = UUID.randomUUID()
            val avatarTextures = List(12) { UUID.randomUUID() }

            scene.putForTest(
                SimObject(
                    localId = 1L,
                    fullId = selfId,
                    pcode = PCode.AVATAR,
                    position = Vec3(128f, 128f, 25f),
                    textures = avatarTextureEntry(AvatarTextureSlots.HEAD_BAKED, avatarTextures[0]),
                ),
            )
            for (i in 1 until avatarTextures.size) {
                scene.putForTest(
                    SimObject(
                        localId = (i + 1).toLong(),
                        fullId = UUID.randomUUID(),
                        pcode = PCode.AVATAR,
                        position = Vec3(128f + i * 2f, 128f, 25f),
                        textures = avatarTextureEntry(AvatarTextureSlots.HEAD_BAKED, avatarTextures[i]),
                    ),
                )
            }

            val requestedTextures = ConcurrentHashMap.newKeySet<UUID>()
            engine.startAvatarPrefetcher(
                sceneProvider = { scene },
                selfIdProvider = { selfId },
                hooks = AvatarPrefetchHooks(
                    requestTexture = { val _ = requestedTextures.add(it) },
                ),
                pollIntervalMs = 60_000L,
                enabled = MutableStateFlow(true),
                maxAvatars = 4,
            )

            val _ = withTimeout(5_000L) {
                engine.telemetry.first { it.avatarAssetsPrefetched > 0L }
            }

            assertEquals("Prefetch pass must cap requests to maxAvatars=4", 4, requestedTextures.size)
            for (i in 0 until 4) {
                assertTrue("Expected self/nearest avatar #$i texture to be prefetched", requestedTextures.contains(avatarTextures[i]))
            }
            for (i in 4 until avatarTextures.size) {
                assertFalse("Farther avatar #$i texture must not be prefetched beyond cap", requestedTextures.contains(avatarTextures[i]))
            }

            engine.stop()
        } finally {
            sc.cancel()
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun startAvatarPrefetcherZeroCapSkipsWorkAndNonZeroWarmsBodyLinksetsOnly(): Unit = runBlocking {
        val tempDir = Files.createTempDirectory("prefetch-zero-cap-test").toFile()
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = AssetCacheManager(
                initialRootDir = tempDir,
                initialTotalLimitBytes = 16L * 1024L * 1024L,
                freeSpaceProvider = { 2L * 1024L * 1024L * 1024L },
            )
            val engine = BackgroundAssetCacheEngine(
                cacheManager = manager,
                scope = sc,
                ioDispatcher = Dispatchers.Default,
                sweepIntervalMs = 60_000L,
            )

            val scene = SceneStore()
            val selfId = UUID.randomUUID()
            val selfRootMesh = UUID.randomUUID()
            val selfChildMesh = UUID.randomUUID()
            val hudMesh = UUID.randomUUID()
            val nearMesh = UUID.randomUUID()
            val farMesh = UUID.randomUUID()

            scene.putForTest(
                SimObject(
                    localId = 1L,
                    fullId = selfId,
                    pcode = PCode.AVATAR,
                    position = Vec3(128f, 128f, 25f),
                ),
            )
            scene.putForTest(
                SimObject(
                    localId = 2L,
                    fullId = UUID.randomUUID(),
                    pcode = PCode.AVATAR,
                    position = Vec3(132f, 128f, 25f),
                ),
            )
            scene.putForTest(
                SimObject(
                    localId = 3L,
                    fullId = UUID.randomUUID(),
                    pcode = PCode.AVATAR,
                    position = Vec3(160f, 128f, 25f),
                ),
            )
            scene.putForTest(
                SimObject(
                    localId = 10L,
                    fullId = UUID.randomUUID(),
                    parentId = 1L,
                    attachmentPoint = 1,
                    sculpt = SculptInfo(selfRootMesh, 5),
                ),
            )
            scene.putForTest(
                SimObject(
                    localId = 11L,
                    fullId = UUID.randomUUID(),
                    parentId = 10L,
                    sculpt = SculptInfo(selfChildMesh, 5),
                ),
            )
            scene.putForTest(
                SimObject(
                    localId = 12L,
                    fullId = UUID.randomUUID(),
                    parentId = 1L,
                    attachmentPoint = 35,
                    sculpt = SculptInfo(hudMesh, 5),
                ),
            )
            scene.putForTest(
                SimObject(
                    localId = 20L,
                    fullId = UUID.randomUUID(),
                    parentId = 2L,
                    attachmentPoint = 2,
                    sculpt = SculptInfo(nearMesh, 5),
                ),
            )
            scene.putForTest(
                SimObject(
                    localId = 30L,
                    fullId = UUID.randomUUID(),
                    parentId = 3L,
                    attachmentPoint = 2,
                    sculpt = SculptInfo(farMesh, 5),
                ),
            )

            // Direct zero-cap call must return 0 without touching hooks or telemetry.
            val zeroMeshes = ConcurrentHashMap.newKeySet<UUID>()
            assertEquals(
                0,
                engine.prefetchAvatarAssets(
                    scene = scene,
                    selfId = selfId,
                    hooks = AvatarPrefetchHooks(requestMesh = { val _ = zeroMeshes.add(it) }),
                    maxAvatars = 0,
                ),
            )
            assertTrue(zeroMeshes.isEmpty())
            assertEquals(0L, engine.telemetry.value.avatarAssetsPrefetched)

            val requestedMeshes = ConcurrentHashMap.newKeySet<UUID>()
            engine.startAvatarPrefetcher(
                sceneProvider = { scene },
                selfIdProvider = { selfId },
                hooks = AvatarPrefetchHooks(
                    requestMesh = { val _ = requestedMeshes.add(it) },
                ),
                pollIntervalMs = 60_000L,
                enabled = MutableStateFlow(true),
                maxAvatars = 2,
            )

            val _ = withTimeout(5_000L) {
                engine.telemetry.first { it.avatarAssetsPrefetched >= 3L }
            }

            assertEquals(setOf(selfRootMesh, selfChildMesh, nearMesh), requestedMeshes)
            assertFalse("HUD attachment must not be prefetched", requestedMeshes.contains(hudMesh))
            assertFalse("Far avatar beyond maxAvatars=2 must not be prefetched", requestedMeshes.contains(farMesh))

            engine.stop()
        } finally {
            sc.cancel()
            val _ = tempDir.deleteRecursively()
        }
    }
}
