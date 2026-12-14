package app.linkpoint.core

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.AvatarPrefetchHooks
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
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
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
    }

    @Test
    fun pauseResumeHandshakesAndRebindEnforceBackgroundThrottleAndClampedFarAcrossRootAndChild(): Unit = runBlocking {
        FakeSim("RootPowerSim", 1000, 1001).use { root ->
            FakeSim("ChildPowerSim", 1001, 1001).use { child ->
                val caps = ScriptedCaps()
                val fakeMono = AtomicLong(5_000L)
                val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = ViewerSession(
                    http = caps.http(),
                    scope = sc,
                    monotonicClock = fakeMono::get,
                    backgroundPauseDelayMs = 10_000L,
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
                    fakeMono.addAndGet(10_000L)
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

    @Test
    fun avatarPrefetcherSuspendsWhileDisabledAndRunsSingleCatchUpPassOnResumeIfSceneChanged(): Unit = runBlocking {
        val tempDir = Files.createTempDirectory("prefetch-power-test").toFile()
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
                sweepIntervalMs = 60_000L,
                ioDispatcher = Dispatchers.Default,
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

            // Wait for initial foreground prefetch pass.
            val startDeadline = System.currentTimeMillis() + 2_000L
            while (textureRequests.get() < 1 && System.currentTimeMillis() < startDeadline) {
                delay(15L)
            }
            assertEquals("initial foreground pass should prefetch tex1", 1, textureRequests.get())

            // Disable prefetcher -> zero polls and zero requests while paused.
            enabled.value = false
            delay(60L)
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

            delay(180L) // 6x pollIntervalMs: must remain completely suspended with zero wakeups.
            assertEquals("paused prefetcher must issue zero polling wakeups", pollsWhenPaused, scenePolls.get())
            assertEquals("paused prefetcher must issue zero prefetch requests", requestsWhenPaused, textureRequests.get())

            // Resume -> runs a single catch-up pass immediately (warming tex1 + tex2 once).
            enabled.value = true
            val resumeDeadline = System.currentTimeMillis() + 2_000L
            while (textureRequests.get() <= requestsWhenPaused && System.currentTimeMillis() < resumeDeadline) {
                delay(15L)
            }
            assertEquals(
                "resuming after structuralVersion change should run a single catch-up pass (2 distinct textures)",
                requestsWhenPaused + 2,
                textureRequests.get(),
            )

            // Pause and resume WITHOUT changing structuralVersion -> zero extra prefetch requests.
            val requestsAfterCatchUp = textureRequests.get()
            enabled.value = false
            delay(50L)
            enabled.value = true
            delay(120L)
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
}
