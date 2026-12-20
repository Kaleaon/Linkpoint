package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.TeleportHistoryFilter
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.TeleportPresentationMode
import app.linkpoint.core.net.*
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class TeleportSessionLifecycleTest {

    private class DummyHttp : Http {
        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(200, ByteArray(0))
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(200, ByteArray(0))
    }

    @Test
    fun manualTeleportLifecycleTransitionsThroughAllPhases() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(DummyHttp(), scope)

        assertNull(session.teleportSession.value)

        // 1. Initiating
        session.startTeleportSession("Ahern")
        var current = session.teleportSession.value
        assertNotNull(current)
        assertEquals("Ahern", current?.destination)
        assertEquals(TeleportPhase.INITIATING, current?.phase)
        assertEquals(15, current?.stepPercent)
        assertTrue(current?.statusText?.contains("Ahern") == true)

        // 2. Contacting (TeleportStart)
        session.updateTeleportProgress(TeleportPhase.CONTACTING, 40, "Contacting destination region...")
        current = session.teleportSession.value
        assertEquals(TeleportPhase.CONTACTING, current?.phase)
        assertEquals(40, current?.stepPercent)

        // 3. Preparing (TeleportProgress)
        session.updateTeleportProgress(TeleportPhase.PREPARING, 65, "Preparing avatar transfer...")
        current = session.teleportSession.value
        assertEquals(TeleportPhase.PREPARING, current?.phase)
        assertEquals(65, current?.stepPercent)

        // 4. Arriving (TeleportFinish)
        session.updateTeleportProgress(TeleportPhase.ARRIVING, 90, "Arriving at destination...")
        current = session.teleportSession.value
        assertEquals(TeleportPhase.ARRIVING, current?.phase)
        assertEquals(90, current?.stepPercent)

        // 5. Completed
        session.completeTeleportSession("Ahern")
        current = session.teleportSession.value
        assertEquals(TeleportPhase.COMPLETED, current?.phase)
        assertEquals(100, current?.stepPercent)
        assertEquals("Arrived at destination", current?.statusText)

        scope.cancel()
    }

    @Test
    fun teleportFailureTransitionsToFailedStateWithError() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(DummyHttp(), scope)

        session.startTeleportSession("Full Region")
        session.failTeleportSession("Target region is full")

        val current = session.teleportSession.value
        assertNotNull(current)
        assertEquals(TeleportPhase.FAILED, current?.phase)
        assertEquals("Target region is full", current?.error)
        assertTrue(current?.statusText?.contains("Target region is full") == true)

        // Cancel resets session
        session.cancelTeleportSession()
        assertNull(session.teleportSession.value)

        scope.cancel()
    }

    /**
     * Session 236: retrying while disconnected fails synchronously and deterministically.
     * Before the fix, retryTeleport() launched an async teleport() that threw at
     * requireConnected() before doing any work, and the async catch failed the freshly-started
     * INITIATING session before the caller could observe it — a flake (once in the session
     * 203 full run under ~94% CPU contention). Now no coroutine is launched, so the state
     * right after the call — and after a delay, proving no async work can flip it later —
     * is deterministically FAILED with the requireConnected() reason. The connected restart
     * path (INITIATING set, async work launched) is covered by the socket suite
     * (RegionSwitchTest, excluded in this sandbox).
     */
    @Test
    fun retryTeleportOnDisconnectedSessionFailsSynchronously() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(DummyHttp(), scope)

        session.startTeleportSession("Retry Target")
        session.failTeleportSession("Connection lost")
        assertEquals(TeleportPhase.FAILED, session.teleportSession.value?.phase)

        session.retryTeleport()
        val retried = session.teleportSession.value
        assertNotNull(retried)
        assertEquals("Retry Target", retried?.destination)
        assertEquals(TeleportPhase.FAILED, retried?.phase)
        assertEquals("Not connected to Second Life", retried?.error)

        // No async work was launched: the state must not move after the call returns.
        delay(300)
        val later = session.teleportSession.value
        assertEquals(TeleportPhase.FAILED, later?.phase)
        assertEquals("Not connected to Second Life", later?.error)

        scope.cancel()
    }

    /**
     * Session 236: a stale attempt's failure must not clobber a newer attempt's session.
     * Retrying while an earlier lookup is still in flight used to let the old attempt's
     * catch fail the new session; the attempt epoch makes that a no-op, while the current
     * attempt's failure still lands.
     */
    @Test
    fun staleAttemptFailureDoesNotClobberNewerSession() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(DummyHttp(), scope)

        val first = session.startTeleportSession("First Target")
        val second = session.startTeleportSession("Second Target")
        assertTrue(second.attemptId > first.attemptId)

        session.failTeleportSession("stale lookup failed", attemptId = first.attemptId)
        val kept = session.teleportSession.value
        assertNotNull(kept)
        assertEquals("Second Target", kept?.destination)
        assertEquals(TeleportPhase.INITIATING, kept?.phase)
        assertNull(kept?.error)

        session.failTeleportSession("current lookup failed", attemptId = second.attemptId)
        val failed = session.teleportSession.value
        assertEquals("Second Target", failed?.destination)
        assertEquals(TeleportPhase.FAILED, failed?.phase)
        assertEquals("current lookup failed", failed?.error)

        scope.cancel()
    }

    /**
     * Session 236: a guarded failure must not resurrect a session teardown() already
     * cleared (cancelTeleportSession nulls it) — the guard returns early on a null
     * session instead of fabricating a FAILED state. The unguarded path keeps its
     * legacy fabricate-on-null behaviour for message handlers.
     */
    @Test
    fun guardedFailureDoesNotResurrectClearedSession() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(DummyHttp(), scope)

        val started = session.startTeleportSession("Gone Target")
        session.cancelTeleportSession()
        assertNull(session.teleportSession.value)

        session.failTeleportSession("late lookup failure", attemptId = started.attemptId)
        assertNull(session.teleportSession.value)

        scope.cancel()
    }

    @Test
    fun silentLocalTeleportCompletesImmediatelyWithoutDelayAndHoverHeightClampsAndUpdatesScene() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(DummyHttp(), scope)
        try {
            val silent = session.startTeleportSession("Ahern", TeleportPresentationMode.SILENT_LOCAL)
            assertEquals(TeleportPresentationMode.SILENT_LOCAL, silent.presentationMode)
            session.completeTeleportSession("Ahern")
            delay(40)
            assertNull("SILENT_LOCAL teleport session clears immediately on arrival", session.teleportSession.value)

            val avatarId = UUID.randomUUID()
            val initialVer = session.scene.version
            val initialStructuralVer = session.scene.structuralVersion
            session.scene.setAvatarHoverHeight(avatarId, 1.25f)
            assertTrue(session.scene.version > initialVer)
            assertTrue(session.scene.structuralVersion > initialStructuralVer)
            val midHigh = session.scene.avatarAppearance(avatarId)?.hoverHeight?.z
            assertNotNull(midHigh)
            assertEquals(1.25f, midHigh!!, 1e-4f)

            session.scene.setAvatarHoverHeight(avatarId, 2.75f)
            val clampedHigh = session.scene.avatarAppearance(avatarId)?.hoverHeight?.z
            assertEquals(2.0f, clampedHigh!!, 1e-4f)

            session.scene.setAvatarHoverHeight(avatarId, -2.75f)
            val clampedLow = session.scene.avatarAppearance(avatarId)?.hoverHeight?.z
            assertEquals(-2.0f, clampedLow!!, 1e-4f)

            // Calling setLocalHoverHeight while disconnected stores override safely without throwing.
            session.setLocalHoverHeight(0.25f, syncToGrid = true)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun setLocalHoverHeightPostsAgentPreferencesNeverSendsAppearanceAndTeardownClearsOverride() = runBlocking {
        assertTrue("Caps.WANTED must request AgentPreferences", "AgentPreferences" in Caps.WANTED)

        val sim = FakeSim()
        val postedCalls = CopyOnWriteArrayList<Pair<String, String>>()
        val postSignal = TestSignal()
        val http = object : Http {
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val text = body.toString(Charsets.UTF_8)
                postedCalls += url to text
                postSignal.signal()
                return when (url) {
                    "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("AgentPreferences" to "http://sim.test/agent_prefs")).toByteArray(),
                    )

                    "http://sim.test/agent_prefs" -> HttpResponse(200, Llsd.toXml(mapOf("hover_height" to 0.25)).toByteArray())

                    else -> HttpResponse(200, ByteArray(0))
                }
            }

            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(200, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 42,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://sim.test/seed",
                firstName = "Hover",
                lastName = "Tester",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = null,
                inventorySkeleton = emptyList(),
                mfaHash = null,
                raw = emptyMap(),
            )
            session.connect(login)

            // Wait for capabilities fetch so AgentPreferences URL is populated.
            val _ = session.capabilities.awaitState(what = "AgentPreferences capability") {
                it["AgentPreferences"] != null
            }
            assertEquals("http://sim.test/agent_prefs", session.capabilities.value["AgentPreferences"])

            // Seed server VisualParams with a known byte at index 50 (Hair Sides).
            val serverParams = VisualParams.defaultParams().also { it[50] = 211.toByte() }
            session.scene.applyAvatarAppearance(
                avatarId = sim.agent,
                textureEntryBytes = ByteArray(0),
                visualParams = serverParams,
                appearanceVersion = 1,
                cofVersion = 1,
                hoverHeight = Vec3(0f, 0f, 0.05f),
            )
            val customSize = Vec3(0.52f, 0.68f, 1.94f)
            session.scene.putForTest(
                SimObject(
                    localId = 100L,
                    fullId = sim.agent,
                    pcode = PCode.AVATAR,
                    position = Vec3(128f, 128f, 25f),
                    scale = customSize,
                    rotation = Quat.IDENTITY,
                ),
            )

            // Set local hover height and verify it posts LLSD XML to AgentPreferences without sending AgentSetAppearance.
            session.setLocalHoverHeight(0.25f, syncToGrid = true)
            postSignal.awaitCondition(what = "POST to AgentPreferences capability") {
                postedCalls.any { it.first == "http://sim.test/agent_prefs" }
            }
            val prefCall = postedCalls.lastOrNull { it.first == "http://sim.test/agent_prefs" }
            assertNotNull("Expected POST to AgentPreferences capability", prefCall)
            val parsedBody = Llsd.parseXml(prefCall!!.second).asLlsdMap()
            assertNotNull("Expected LLSD map payload", parsedBody)
            assertEquals(0.25, (parsedBody!!["hover_height"] as Number).toDouble(), 1e-4)

            // Confirm byte 50 was untouched and no AgentSetAppearance UDP packet was sent.
            assertEquals(211, session.scene.avatarAppearance(sim.agent)!!.visualParams[50].toInt() and 0xFF)
            delay(80)
            assertTrue(
                "setLocalHoverHeight must never send AgentSetAppearance",
                sim.received.none { it == Msg.AgentSetAppearance },
            )

            // Verify syncAvatarAppearance encodes the bounding size computed from visualParams (overriding stale scene scale).
            session.syncAvatarAppearance(serverParams)
            val _ = sim.awaitPacket(Msg.AgentSetAppearance)
            val appearancePkt = sim.packets.lastOrNull { it.first == Msg.AgentSetAppearance }
            assertNotNull("Expected AgentSetAppearance packet", appearancePkt)
            val reader = WireReader(appearancePkt!!.second)
            reader.uuid() // AgentID
            reader.uuid() // SessionID
            reader.u32() // SerialNum
            val encodedSize = reader.vec3()
            val expectedSize = VisualParams.computeAvatarSize(serverParams)
            assertEquals(expectedSize.x, encodedSize[0], 1e-4f)
            assertEquals(expectedSize.y, encodedSize[1], 1e-4f)
            assertEquals(expectedSize.z, encodedSize[2], 1e-4f)

            // Logout (teardown) must clear localHoverHeightOverride so a new session does not inherit 0.25m.
            session.logout()
            val overrideField = ViewerSession::class.java.getDeclaredField("localHoverHeightOverride").apply {
                isAccessible = true
            }
            assertNull("teardown() must clear localHoverHeightOverride", overrideField.get(session))
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun setLocalHoverHeightClampsFullRangeAndFallsBackToAgentSetAppearanceWithoutAgentPreferencesCap() = runBlocking {
        val sim = FakeSim()
        val http = object : Http {
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                // Deliberately omit AgentPreferences capability (legacy OpenSimulator region).
                "http://sim.test/seed" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                else -> HttpResponse(200, ByteArray(0))
            }

            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(200, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 43,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://sim.test/seed",
                firstName = "Fallback",
                lastName = "Tester",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = null,
                inventorySkeleton = emptyList(),
                mfaHash = null,
                raw = emptyMap(),
            )
            session.connect(login)
            delay(80)
            assertNull("AgentPreferences must be absent in this test", session.capabilities.value["AgentPreferences"])

            fun readHoverZFromAppearancePacket(body: ByteArray): Float {
                val r = WireReader(body)
                r.uuid() // AgentID
                r.uuid() // SessionID
                r.u32() // SerialNum
                r.vec3() // Size
                val wearableCount = r.u8()
                repeat(wearableCount) {
                    r.uuid()
                    r.u8()
                }
                r.bin2() // TextureEntry
                val vpCount = r.u8()
                repeat(vpCount) { r.u8() }
                val hover = r.vec3()
                assertEquals(0f, hover[0], 1e-6f)
                assertEquals(0f, hover[1], 1e-6f)
                assertEquals(0, r.remaining)
                return hover[2]
            }

            val beforeCount = sim.packets.count { it.first == Msg.AgentSetAppearance }
            session.setLocalHoverHeight(-1.10f, syncToGrid = true)
            assertEquals(-1.10f, session.scene.avatarAppearance(sim.agent)!!.hoverHeight.z, 1e-4f)

            sim.awaitCondition(timeoutMs = 5_000L, what = "AgentSetAppearance 1") { s ->
                s.packets.count { it.first == Msg.AgentSetAppearance } > beforeCount
            }
            val pkt1 = sim.packets.last { it.first == Msg.AgentSetAppearance }
            assertEquals(-1.10f, readHoverZFromAppearancePacket(pkt1.second), 1e-4f)

            // Values beyond [-2.0f, +2.0f] must clamp to +2.0f in both SceneStore and AppearanceHover.
            val beforeCount2 = sim.packets.count { it.first == Msg.AgentSetAppearance }
            session.setLocalHoverHeight(3.25f, syncToGrid = true)
            assertEquals(2.0f, session.scene.avatarAppearance(sim.agent)!!.hoverHeight.z, 1e-4f)

            sim.awaitCondition(timeoutMs = 5_000L, what = "AgentSetAppearance 2") { s ->
                s.packets.count { it.first == Msg.AgentSetAppearance } > beforeCount2
            }
            val pkt2 = sim.packets.last { it.first == Msg.AgentSetAppearance }
            assertEquals(2.0f, readHoverZFromAppearancePacket(pkt2.second), 1e-4f)
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun nonSsaAgentSetAppearanceKeepsGridHoverIsolatedFromShapeHoverPreview() = runBlocking {
        val sim = FakeSim()
        val http = object : Http {
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                else -> HttpResponse(200, ByteArray(0))
            }

            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(200, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 44,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://sim.test/seed",
                firstName = "HoverIso",
                lastName = "Tester",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = null,
                inventorySkeleton = emptyList(),
                mfaHash = null,
                raw = emptyMap(),
            )
            session.connect(login)
            delay(80)

            val hoverSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == VisualParams.PARAM_ID_HOVER }
            val baseParams = VisualParams.defaultParams()
            val _ = session.scene.applyAvatarAppearance(
                avatarId = sim.agent,
                textureEntryBytes = ByteArray(0),
                visualParams = baseParams,
                appearanceVersion = 1,
                cofVersion = 1,
                hoverHeight = Vec3(0f, 0f, 0.25f),
                authoritative = true,
            )

            // Simulate a live Shape Hover slider preview (+1.0m in IDX_HOVER) while Grid Hover is +0.25m.
            val raisedParams = VisualParams.writeSlider(baseParams, hoverSpec, 0.75f)
            val prevHover = session.scene.avatarAppearance(sim.agent)!!.hoverHeight
            val previewHover = VisualParams.resolvePreviewHoverHeight(
                editedSpec = hoverSpec,
                visualParams = raisedParams,
                previousHoverHeight = prevHover,
                activeGridHoverZ = 0.25f,
            )
            val _ = session.scene.applyAvatarAppearance(
                avatarId = sim.agent,
                textureEntryBytes = ByteArray(0),
                visualParams = raisedParams,
                appearanceVersion = 1,
                cofVersion = 1,
                hoverHeight = previewHover,
                authoritative = false,
            )

            val beforeCount = sim.packets.count { it.first == Msg.AgentSetAppearance }
            session.syncAvatarAppearance(raisedParams)
            sim.awaitCondition(timeoutMs = 5_000L, what = "AgentSetAppearance after Shape Hover preview") { s ->
                s.packets.count { it.first == Msg.AgentSetAppearance } > beforeCount
            }
            val pkt = sim.packets.last { it.first == Msg.AgentSetAppearance }
            val r = WireReader(pkt.second)
            r.uuid() // AgentID
            r.uuid() // SessionID
            r.u32() // SerialNum
            r.vec3() // Size
            val wearableCount = r.u8()
            repeat(wearableCount) {
                r.uuid()
                r.u8()
            }
            r.bin2() // TextureEntry
            val vpCount = r.u8()
            val sentVp = ByteArray(vpCount) { r.u8().toByte() }
            val sentHover = r.vec3()

            assertEquals(
                "Non-SSA AgentSetAppearance must transmit pure Grid Hover (+0.25m), not Shape Hover",
                0.25f,
                sentHover[2],
                1e-4f,
            )
            assertEquals(
                "Non-SSA AgentSetAppearance must carry Shape Hover in visualParams[IDX_HOVER]",
                raisedParams[VisualParams.IDX_HOVER],
                sentVp[VisualParams.IDX_HOVER],
            )
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun incomingAvatarAppearanceAppliesImmediatelyAndClearsPendingHoverOverrideOnConfirmGraceAndRegionChange() = runBlocking {
        val sim = FakeSim()
        val sim2 = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var fakeClockMs = 10_000L
        val session = ViewerSession(DummyHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        session.hoverClockMs = { fakeClockMs }

        fun buildAvatarAppearancePacket(avatarId: UUID, cofVersion: Int, hoverZ: Float): Outgoing {
            val w = WireWriter()
                .uuid(avatarId)
                .u8(0) // IsTrial
                .bin2(ByteArray(0)) // TextureEntry
                .u8(0) // VisualParam count
                .u8(1) // AppearanceData count
                .u8(1) // AppearanceVersion
                .u32(cofVersion.toLong()) // CofVersion
                .u32(0L) // Flags
                .u8(1) // AppearanceHover count
                .vec3(0f, 0f, hoverZ)
            return Outgoing(Msg.AvatarAppearance, w.toByteArray(), reliable = false)
        }

        try {
            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 44,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "",
                firstName = "Sync",
                lastName = "Tester",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = null,
                inventorySkeleton = emptyList(),
                mfaHash = null,
                raw = emptyMap(),
            )
            session.connect(login)

            // 1. Without a local override (simulating 0f savedHover skipped on connect), server +0.35m applies immediately.
            assertFalse(session.hasPendingHoverHeightOverride)
            sim.inject(buildAvatarAppearancePacket(sim.agent, cofVersion = 1, hoverZ = 0.35f))
            val _ = session.scene.awaitSceneValue(timeoutMs = 5_000L, what = "cofVersion >= 1") { s ->
                s.avatarAppearance(sim.agent)?.takeIf { it.cofVersion >= 1 }
            }
            val hover1 = session.authoritativeSelfHoverHeight.awaitStateValue(timeoutMs = 5_000L, what = "authoritative hover 1") { it }
            assertEquals(0.35f, session.scene.avatarAppearance(sim.agent)!!.hoverHeight.z, 1e-4f)
            assertEquals(0.35f, hover1.second, 1e-4f)

            // 2. Pending override (+0.80m) holds against stale in-flight +0.35m within grace window, then clears on confirmation.
            session.setLocalHoverHeight(0.80f, syncToGrid = false)
            assertTrue(session.hasPendingHoverHeightOverride)
            sim.inject(buildAvatarAppearancePacket(sim.agent, cofVersion = 2, hoverZ = 0.35f))
            val _ = session.scene.awaitSceneValue(timeoutMs = 5_000L, what = "cofVersion >= 2") { s ->
                s.avatarAppearance(sim.agent)?.takeIf { it.cofVersion >= 2 }
            }
            assertTrue("Pending override should remain active on unconfirmed packet within grace window", session.hasPendingHoverHeightOverride)
            assertEquals(0.80f, session.scene.avatarAppearance(sim.agent)!!.hoverHeight.z, 1e-4f)

            // Confirming packet with +0.80m clears the pending override.
            sim.inject(buildAvatarAppearancePacket(sim.agent, cofVersion = 3, hoverZ = 0.80f))
            val _ = session.scene.awaitSceneValue(timeoutMs = 5_000L, what = "cofVersion >= 3") { s ->
                s.avatarAppearance(sim.agent)?.takeIf { it.cofVersion >= 3 }
            }
            val hover3 = session.authoritativeSelfHoverHeight.awaitStateValue(timeoutMs = 5_000L, what = "authoritative hover 3") {
                it?.takeIf { (seq, _) -> seq > hover1.first }
            }
            assertFalse("Pending override must clear once simulator confirms target Z", session.hasPendingHoverHeightOverride)
            assertEquals(0.80f, hover3.second, 1e-4f)

            // Subsequent server update (-0.45m) applies immediately.
            sim.inject(buildAvatarAppearancePacket(sim.agent, cofVersion = 4, hoverZ = -0.45f))
            val _ = session.scene.awaitSceneValue(timeoutMs = 5_000L, what = "cofVersion >= 4") { s ->
                s.avatarAppearance(sim.agent)?.takeIf { it.cofVersion >= 4 }
            }
            val hover4 = session.authoritativeSelfHoverHeight.awaitStateValue(timeoutMs = 5_000L, what = "authoritative hover 4") {
                it?.takeIf { (seq, _) -> seq > hover3.first }
            }
            assertEquals(-0.45f, session.scene.avatarAppearance(sim.agent)!!.hoverHeight.z, 1e-4f)
            assertEquals(-0.45f, hover4.second, 1e-4f)

            // 3. Pending override expires after grace window so server update (+0.15m) is not shadowed forever.
            session.setLocalHoverHeight(1.20f, syncToGrid = false)
            assertTrue(session.hasPendingHoverHeightOverride)
            fakeClockMs += ViewerSession.HOVER_OVERRIDE_GRACE_MS + 100L
            sim.inject(buildAvatarAppearancePacket(sim.agent, cofVersion = 5, hoverZ = 0.15f))
            val _ = session.scene.awaitSceneValue(timeoutMs = 5_000L, what = "cofVersion >= 5") { s ->
                s.avatarAppearance(sim.agent)?.takeIf { it.cofVersion >= 5 }
            }
            val hover5 = session.authoritativeSelfHoverHeight.awaitStateValue(timeoutMs = 5_000L, what = "authoritative hover 5") {
                it?.takeIf { (seq, _) -> seq > hover4.first }
            }
            assertFalse("Pending override must clear after grace window expires", session.hasPendingHoverHeightOverride)
            assertEquals(0.15f, session.scene.avatarAppearance(sim.agent)!!.hoverHeight.z, 1e-4f)
            assertEquals(0.15f, hover5.second, 1e-4f)

            // 4. Region change via TeleportFinish -> enterSimulator clears any active pending override.
            session.setLocalHoverHeight(0.90f, syncToGrid = false)
            assertTrue(session.hasPendingHoverHeightOverride)
            val loopback = byteArrayOf(127, 0, 0, 1)
            val tpFinishBody = WireWriter()
                .uuid(sim.agent)
                .u32(0)
                .bytes(loopback)
                .u8((sim2.socket.localPort ushr 8) and 0xFF)
                .u8(sim2.socket.localPort and 0xFF)
                .u64((3000L * 256 shl 32) or (3001L * 256))
                .str2("")
                .u8(13)
                .u32(0)
                .toByteArray()
            sim.inject(Outgoing(Msg.TeleportFinish, tpFinishBody, true))
            val _ = session.region.awaitState(timeoutMs = 5_000L, what = "region change clears pending hover") {
                !session.hasPendingHoverHeightOverride
            }
            assertFalse("enterSimulator must clear pending localHoverHeightOverride on region change", session.hasPendingHoverHeightOverride)
        } finally {
            session.logout()
            sim.close()
            sim2.close()
            scope.cancel()
        }
    }

    @Test
    fun recentTeleportFilterMatchesRegionCoordsAndDeduplicatesNearbySpots() {
        val ahernPlaza = TeleportHistoryEntry("Ahern", 100L, 128f, 128f, 30f, 1_000L)
        val ahernNearbyDup = TeleportHistoryEntry("Ahern", 100L, 128.5f, 128.4f, 30f, 2_000L)
        val ahernSkyPlatform = TeleportHistoryEntry("Ahern", 100L, 128f, 128f, 450f, 3_000L)
        val daBoom = TeleportHistoryEntry("Da Boom", 200L, 64f, 96f, 25f, 4_000L)

        val merged = TeleportHistoryFilter.mergeRecent(
            incoming = listOf(daBoom, ahernNearbyDup),
            existing = listOf(ahernSkyPlatform, ahernPlaza),
        )
        assertEquals(3, merged.size)
        assertEquals(daBoom, merged[0])
        assertEquals(ahernSkyPlatform, merged[1])
        assertEquals(ahernNearbyDup, merged[2])

        assertEquals(merged, TeleportHistoryFilter.filter(merged, "  "))
        assertEquals(listOf(ahernSkyPlatform, ahernNearbyDup), TeleportHistoryFilter.filter(merged, "ahern"))
        assertEquals(listOf(ahernSkyPlatform), TeleportHistoryFilter.filter(merged, "ahern 450"))
        assertEquals(listOf(daBoom), TeleportHistoryFilter.filter(merged, "64/96/25"))
        assertTrue(TeleportHistoryFilter.filter(merged, "nonexistent").isEmpty())
    }

    @Test
    fun teleportFromHigherCofVersionRegionAcceptsLowerCofVersionSelfAppearance() = runBlocking {
        val loopback = byteArrayOf(127, 0, 0, 1)
        val queues = java.util.concurrent.ConcurrentHashMap<String, ScriptedEventQueue>()
        fun queue(sim: String) = queues.computeIfAbsent(sim) { ScriptedEventQueue() }
        fun seed(sim: String) = "http://caps.test/$sim/seed"
        fun eq(sim: String) = "http://caps.test/$sim/eq"
        fun teleportFinishEvent(sim: FakeSim, seedUrl: String) = mapOf(
            "message" to "TeleportFinish",
            "body" to mapOf(
                "Info" to listOf(
                    mapOf("SimIP" to loopback, "SimPort" to sim.socket.localPort, "SeedCapability" to seedUrl),
                ),
            ),
        )
        fun minimalTextureEntry(textureId: UUID): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val bb = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.BIG_ENDIAN)
            bb.putLong(textureId.mostSignificantBits)
            bb.putLong(textureId.leastSignificantBits)
            out.write(bb.array())
            out.write(0)
            out.write(ByteArray(4))
            out.write(0)
            out.write(ByteArray(4))
            out.write(0)
            out.write(ByteArray(4))
            out.write(0)
            out.write(ByteArray(2))
            out.write(0)
            out.write(ByteArray(2))
            out.write(0)
            out.write(ByteArray(2))
            repeat(7) { out.write(0) }
            return out.toByteArray()
        }
        fun avatarAppearancePacket(avatarId: UUID, textureId: UUID, cofVersion: Int): Outgoing {
            val out = java.io.ByteArrayOutputStream()
            val sender = java.nio.ByteBuffer.allocate(17).order(java.nio.ByteOrder.BIG_ENDIAN)
            sender.putLong(avatarId.mostSignificantBits)
            sender.putLong(avatarId.leastSignificantBits)
            sender.put(0)
            out.write(sender.array())
            val te = minimalTextureEntry(textureId)
            out.write(java.nio.ByteBuffer.allocate(2).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort(te.size.toShort()).array())
            out.write(te)
            out.write(0) // VisualParam count = 0
            out.write(1) // AppearanceData count = 1
            val appData = java.nio.ByteBuffer.allocate(9).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            appData.put(1.toByte())
            appData.putInt(cofVersion)
            appData.putInt(0)
            out.write(appData.array())
            out.write(1) // AppearanceHover count = 1
            out.write(ByteArray(12))
            return Outgoing(Msg.AvatarAppearance, out.toByteArray(), reliable = false)
        }

        val http = FakeHttp { url, _ ->
            val simName = url.removePrefix("http://caps.test/").substringBefore('/')
            when {
                url.endsWith("/seed") -> HttpResponse(200, Llsd.toXml(mapOf("EventQueueGet" to eq(simName))).toByteArray())
                url.endsWith("/eq") -> queue(simName).pollResponse()
                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("NonSsaDest", 2000, 2001).use { destZero ->
                FakeSim("LowCofDest", 3000, 3001).use { destTwo ->
                    val sharedAgent = origin.agent
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                    val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                    try {
                        session.connect(
                            LoginResult(
                                agentId = sharedAgent.toString(),
                                sessionId = UUID.randomUUID().toString(),
                                secureSessionId = "",
                                circuitCode = 77,
                                simIp = "127.0.0.1",
                                simPort = origin.socket.localPort,
                                seedCapability = seed("origin"),
                                firstName = "Cof",
                                lastName = "Traveler",
                                regionX = origin.gridX * 256,
                                regionY = origin.gridY * 256,
                                message = "",
                                buddies = emptyList(),
                                inventoryRootId = null,
                                mfaHash = null,
                                raw = emptyMap(),
                            ),
                        )
                        val _ = session.capabilities.awaitStateValue(timeoutMs = 8_000, what = "EventQueueGet cap") { it["EventQueueGet"] }

                        val originTex = UUID.fromString("10000000-0000-4000-8000-000000000010")
                        origin.inject(avatarAppearancePacket(sharedAgent, originTex, cofVersion = 10))
                        val originState = session.scene.awaitSceneValue(timeoutMs = 8_000, what = "origin cofVersion=10 appearance") {
                            it.avatarAppearance(sharedAgent)?.takeIf { a -> a.cofVersion == 10 }
                        }
                        assertEquals(originTex, originState.textures?.default?.textureId)

                        // Teleport to a region that sends cofVersion = 0.
                        queue("origin").add(teleportFinishEvent(destZero, seed("destZero")))
                        val _ = session.region.awaitStateValue(timeoutMs = 8_000, what = "NonSsaDest region") {
                            it?.takeIf { r -> r.name == "NonSsaDest" }
                        }

                        val destZeroTex = UUID.fromString("20000000-0000-4000-8000-000000000000")
                        destZero.inject(avatarAppearancePacket(sharedAgent, destZeroTex, cofVersion = 0))
                        val destZeroState = session.scene.awaitSceneValue(timeoutMs = 8_000, what = "destZero appearance") {
                            it.avatarAppearance(sharedAgent)?.takeIf { a -> a.textures?.default?.textureId == destZeroTex }
                        }
                        assertEquals(0, destZeroState.cofVersion)

                        // Bump COF version back up to 10, then teleport to a region that sends cofVersion = 2.
                        val highTex = UUID.fromString("20000000-0000-4000-8000-000000000010")
                        destZero.inject(avatarAppearancePacket(sharedAgent, highTex, cofVersion = 10))
                        val _ = session.scene.awaitSceneValue(timeoutMs = 8_000, what = "destZero cofVersion=10 appearance") {
                            it.avatarAppearance(sharedAgent)?.takeIf { a -> a.cofVersion == 10 }
                        }

                        queue("destZero").add(teleportFinishEvent(destTwo, seed("destTwo")))
                        val _ = session.region.awaitStateValue(timeoutMs = 8_000, what = "LowCofDest region") {
                            it?.takeIf { r -> r.name == "LowCofDest" }
                        }

                        val destTwoTex = UUID.fromString("30000000-0000-4000-8000-000000000002")
                        destTwo.inject(avatarAppearancePacket(sharedAgent, destTwoTex, cofVersion = 2))
                        val destTwoState = session.scene.awaitSceneValue(timeoutMs = 8_000, what = "destTwo appearance") {
                            it.avatarAppearance(sharedAgent)?.takeIf { a -> a.textures?.default?.textureId == destTwoTex }
                        }
                        assertEquals(2, destTwoState.cofVersion)
                    } finally {
                        session.logout()
                        scope.cancel()
                    }
                }
            }
        }
    }

    @Test
    fun duplicateTeleportFinishAcrossEventQueueAndUdpEntersOnceAndKeepsProtocolStageConsistent() = runBlocking {
        val loopback = byteArrayOf(127, 0, 0, 1)
        val queues = ScriptedEventQueues()
        val seedPostCounts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        val singleUseHttp = FakeHttp { url, _ ->
            val simName = url.removePrefix("http://caps.test/").substringBefore('/')
            when {
                url.endsWith("/seed") -> {
                    val count = seedPostCounts
                        .computeIfAbsent(url) { java.util.concurrent.atomic.AtomicInteger(0) }
                        .incrementAndGet()
                    if (count == 1) {
                        HttpResponse(200, Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/$simName/eq")).toByteArray())
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }

                url.endsWith("/eq") -> queues.queue(simName).pollResponse()

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        fun udpTeleportFinish(agentId: UUID, sim: FakeSim, seedUrl: String): Outgoing {
            val handle = (sim.gridX.toLong() * 256L shl 32) or (sim.gridY.toLong() * 256L)
            val body = WireWriter()
                .uuid(agentId)
                .u32(0)
                .bytes(loopback)
                .u8((sim.socket.localPort ushr 8) and 0xFF)
                .u8(sim.socket.localPort and 0xFF)
                .u64(handle)
                .str2(seedUrl)
                .u8(13)
                .u32(0)
                .toByteArray()
            return Outgoing(Msg.TeleportFinish, body, reliable = true)
        }

        fun eqTeleportFinish(sim: FakeSim, seedUrl: String) = mapOf(
            "message" to "TeleportFinish",
            "body" to mapOf(
                "Info" to listOf(
                    mapOf("SimIP" to loopback, "SimPort" to sim.socket.localPort, "SeedCapability" to seedUrl),
                ),
            ),
        )

        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("Destination", 2000, 2001).use { dest ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val recovery = ErrorRecoveryManager(BasicNetworkMonitor(initialOnline = true), scope)
                val session = ViewerSession(
                    http = singleUseHttp,
                    scope = scope,
                    errorRecoveryManager = recovery,
                    eventQueueBaseBackoffMs = 20L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    eventQueueMinHeldPollMs = 0L,
                    arrivalGraceMs = 0L,
                )
                try {
                    session.connect(
                        LoginResult(
                            agentId = origin.agent.toString(),
                            sessionId = UUID.randomUUID().toString(),
                            secureSessionId = "",
                            circuitCode = 88,
                            simIp = "127.0.0.1",
                            simPort = origin.socket.localPort,
                            seedCapability = "http://caps.test/origin/seed",
                            firstName = "Teleport",
                            lastName = "Dedup",
                            regionX = origin.gridX * 256,
                            regionY = origin.gridY * 256,
                            message = "",
                            buddies = emptyList(),
                            inventoryRootId = null,
                            mfaHash = null,
                            raw = emptyMap(),
                        ),
                    )
                    val _ = session.region.awaitStateValue(what = "Origin region") { it?.takeIf { r -> r.name == "Origin" } }
                    val _ = session.capabilities.awaitStateValue(what = "origin EventQueueGet") {
                        it["EventQueueGet"]?.takeIf { eq -> eq == "http://caps.test/origin/eq" }
                    }

                    val destSeed = "http://caps.test/dest/seed"
                    // Deliver TeleportFinish on BOTH EventQueue and UDP for the same destination.
                    queues.queue("origin").add(eqTeleportFinish(dest, destSeed))
                    origin.inject(udpTeleportFinish(origin.agent, dest, destSeed))

                    val _ = session.region.awaitStateValue(timeoutMs = 5_000, what = "Destination region") {
                        it?.takeIf { r -> r.name == "Destination" }
                    }
                    val _ = session.capabilities.awaitStateValue(timeoutMs = 5_000, what = "dest EventQueueGet") {
                        it["EventQueueGet"]?.takeIf { eq -> eq == "http://caps.test/dest/eq" }
                    }
                    assertEquals(ViewerSession.TeleportProtocolStage.IDLE, session.currentTeleportProtocolStage)
                    val destCircuit = session.currentCircuit

                    // Populate scene and heightmap in Destination, then deliver late duplicates on both transports.
                    val markerId = UUID.randomUUID()
                    session.scene.putForTest(
                        SimObject(
                            localId = 888L,
                            fullId = markerId,
                            pcode = PCode.PRIM,
                            position = Vec3(64f, 64f, 25f),
                        ),
                    )
                    session.heightmap.put(app.linkpoint.core.terrain.TerrainPatch(0, 0, FloatArray(256) { 22f }))

                    queues.queue("dest").add(eqTeleportFinish(dest, destSeed))
                    dest.inject(udpTeleportFinish(origin.agent, dest, destSeed))
                    delay(200)

                    assertEquals("enterSimulator must run once for Destination", 1, dest.distinctClients)
                    assertEquals(1, dest.circuitCodeCount)
                    assertEquals(1, dest.received.count { it == Msg.CompleteAgentMovement })
                    assertEquals("single-use seedCapability must be POSTed once", 1, seedPostCounts[destSeed]?.get())
                    assertEquals(destCircuit, session.currentCircuit)
                    assertEquals(
                        "late duplicate TeleportFinish must keep teleportProtocolStage at IDLE",
                        ViewerSession.TeleportProtocolStage.IDLE,
                        session.currentTeleportProtocolStage,
                    )
                    assertNotNull("scene must not be cleared by duplicate TeleportFinish", session.scene.findByFullId(markerId))
                    assertEquals("heightmap must not be cleared by duplicate TeleportFinish", 1, session.heightmap.patchCount)
                    assertEquals("http://caps.test/dest/eq", session.capabilities.value["EventQueueGet"])
                    assertTrue(
                        "duplicate TeleportFinish suppression must be logged to errorRecoveryManager",
                        recovery.telemetryLogs.value.any { it.code == "REGION_HANDOFF_DUPLICATE_SUPPRESSED" },
                    )
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }
    }
}
