package app.linkpoint.core

import app.linkpoint.core.inventory.AisClient
import app.linkpoint.core.inventory.HttpAisTransport
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.*
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.UrlConnectionHttp
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Session behaviour against a REAL OpenSim: teleport, region crossing, chat echo, profile, inventory, relogin.
 * Skipped unless OPENSIM_LOGIN_URL is set. Teleport/crossing tests also need the second region ("Neighbour Isle", one
 * region east of "Test Isle") that `tools/opensim/live.py` configures (it sets OPENSIM_NEIGHBOUR), and skip without it.
 */
class OpenSimLiveSessionTest {
    private val url: String? = System.getenv("OPENSIM_LOGIN_URL")
    private val user = System.getenv("OPENSIM_USER") ?: "Linky Tester"
    private val password = System.getenv("OPENSIM_PASSWORD") ?: "testpass1"
    private val home = "Test Isle"
    private val neighbour = "Neighbour Isle"

    private suspend fun <T> eventually(timeoutMs: Long = 30_000, what: String, f: () -> T?): T {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            f()?.let { return it }
            delay(50)
        }
        throw AssertionError("timed out waiting for $what")
    }

    private suspend fun login(http: UrlConnectionHttp, pw: String = password): LoginResult = LoginClient.login(http, LoginRequest(Grid("opensim-local", "Local OpenSim", url!!), user, pw, start = "uri:$home&128&128&40", deviceId = "live-session-test"))

    /** OpenSim answers "already logged in" for about a minute after a session ended without a logout. */
    private suspend fun loginPatiently(http: UrlConnectionHttp): LoginResult {
        val end = System.currentTimeMillis() + 120_000
        while (true) {
            try {
                return login(http)
            } catch (e: LoginFailure) {
                if (!e.message.contains("already logged in") || System.currentTimeMillis() > end) throw e
                delay(3000)
            }
        }
    }

    private class Live(
        val http: UrlConnectionHttp,
        val scope: CoroutineScope,
        val s: ViewerSession,
        val notices: MutableList<ViewerNotice>,
        val loginMs: Long,
        val regionHandshakeMs: Long,
    )

    private suspend fun connected(): Live {
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val s = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        val notices = java.util.concurrent.CopyOnWriteArrayList<ViewerNotice>()
        val _ = scope.launch(start = CoroutineStart.UNDISPATCHED) { s.notices.collect { notices += it } }
        val loginStartNs = System.nanoTime()
        s.connect(loginPatiently(http))
        val loginMs = (System.nanoTime() - loginStartNs) / 1_000_000L
        val handshakeStartNs = System.nanoTime()
        val _ = eventually(what = "region handshake") { s.region.value?.takeIf { !it.name.isNullOrEmpty() } }
        val regionHandshakeMs = (System.nanoTime() - handshakeStartNs) / 1_000_000L
        return Live(http, scope, s, notices, loginMs = loginMs, regionHandshakeMs = regionHandshakeMs)
    }

    /** Runs [body] on a connected session with structured latency/packet-loss telemetry and budget enforcement. */
    private fun withLiveMetrics(
        testName: String,
        preCheck: () -> Unit = {},
        body: suspend (Live, LiveLatencyRecorder) -> Unit,
    ): Unit = runBlocking {
        assumeTrue("OPENSIM_LOGIN_URL not set", !url.isNullOrBlank())
        preCheck()
        val recorder = LiveLatencyRecorder(suite = "OpenSimLiveSessionTest", testName = testName)
        val l = connected()
        recorder.recordOperation("login", l.loginMs, recorder.budgets.loginMs)
        recorder.recordOperation("region_handshake", l.regionHandshakeMs, recorder.budgets.regionHandshakeMs)
        try {
            body(l, recorder)
            recorder.recordCircuit(l.s.currentCircuit)
        } finally {
            recorder.recordCircuit(l.s.currentCircuit)
            l.finish()
            val _ = recorder.writeReportIfNeeded()
        }
        val _ = recorder.finishAndEnforce()
    }

    private suspend fun Live.finish() {
        val leftNonHomeRegion = s.region.value?.name?.let { it != home } ?: false
        val _ = runCatching { s.logout() }
        scope.cancel()
        if (leftNonHomeRegion) {
            // OpenSim 0.9.3.0 dispatches CloseAgent to neighbouring regions asynchronously after
            // LogoutReply. Wait briefly so the stale child presence in Test Isle is torn down
            // before the next test logs back into Test Isle (otherwise Scene.AddNewAgent can fail
            // with ArgumentNullException while reusing the half-closed child presence).
            delay(2_000)
        }
    }

    /** Skips the test unless live.py (or the caller) says the second region exists: OPENSIM_NEIGHBOUR=<region name>. */
    private fun requireNeighbour() = assumeTrue("OPENSIM_NEIGHBOUR not set (no second region)", System.getenv("OPENSIM_NEIGHBOUR") == neighbour)

    @Test fun wrongPasswordIsAStructuredLoginFailure() = runBlocking {
        assumeTrue("OPENSIM_LOGIN_URL not set", !url.isNullOrBlank())
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val failure =
            try {
                val _ = login(http, "not-the-password")
                null
            } catch (e: LoginFailure) {
                e
            }
        assertNotNull("a wrong password must raise LoginFailure", failure)
        println("LIVE bad password -> code=${failure!!.code} reason=${failure.reason} message=${failure.message}")
        assertFalse(failure.mfaRequired)
    }

    @Test fun ownChatIsEchoedAndInventoryLoads() = withLiveMetrics("ownChatIsEchoedAndInventoryLoads") { l, recorder ->
        val s = l.s
        val echo = recorder.measure("chat_echo", recorder.budgets.chatEchoMs) {
            s.sendChat("live echo ${System.nanoTime()}")
            eventually(what = "own chat echoed by the simulator") { s.chat.value.lastOrNull { it.kind == ChatKind.LOCAL && it.text.startsWith("live echo") } }
        }
        assertEquals("Linky Tester", echo.fromName)

        val root = s.inventory.value.rootId
        assertNotNull(root)
        val _ = recorder.measure("capabilities", recorder.budgets.capabilitiesMs) {
            eventually(what = "capabilities") { s.capabilities.value["FetchInventoryDescendents2"] }
        }
        recorder.measure("inventory_fetch", recorder.budgets.inventoryFetchMs) {
            s.fetchInventoryFolder(root!!)
        }
        val inv = s.inventory.value
        println("LIVE inventory: ${inv.folders.size} folders, loaded=${inv.loaded.size}, items in root=${inv.items[root]?.size}")
        assertTrue(root in inv.loaded)
        assertTrue("a new account has the standard folders", inv.folders.size > 1)
    }

    /** A default OpenSim has no profile module, so it may never answer; the call must still return and leave the session usable. */
    @Test fun profileRequestReturnsWithoutBreakingTheSession() = withLiveMetrics("profileRequestReturnsWithoutBreakingTheSession") { l, recorder ->
        val profile = l.s.requestProfile(l.s.selfId!!)
        println("LIVE profile of self = ${profile ?: "no answer from this OpenSim (profile module not enabled)"}")
        // live.py enables the profile service and says so; then an answer is required, not optional.
        if (System.getenv("OPENSIM_PROFILES") == "1") assertNotNull("the profile service is enabled, so the simulator must answer", profile)
        assertEquals(ConnectionState.CONNECTED, l.s.state.value)
        val _ = recorder.measure("chat_echo", recorder.budgets.chatEchoMs) {
            l.s.sendChat("still alive after profile request")
            eventually(what = "chat echo") { l.s.chat.value.firstOrNull { it.text == "still alive after profile request" } }
        }
    }

    @Test fun teleportWithinTheRegionIsAnnounced() = withLiveMetrics("teleportWithinTheRegionIsAnnounced") { l, recorder ->
        val name = l.s.region.value!!.name!!
        recorder.measure("local_teleport", recorder.budgets.localTeleportMs) {
            l.s.teleport(name, 100f, 100f, 50f)
            val _ = eventually(what = "local teleport notice") { l.notices.filterIsInstance<ViewerNotice.Teleport>().firstOrNull { it.text.contains("within the region") } }
            val _ = eventually(what = "avatar moved") { l.s.agentPosition.value?.takeIf { it.x in 95f..105f } }
        }
        println("LIVE local teleport -> position ${l.s.agentPosition.value}")
    }

    @Test fun teleportToTheNeighbourAndBackByName() = withLiveMetrics(
        testName = "teleportToTheNeighbourAndBackByName",
        preCheck = { requireNeighbour() },
    ) { l, recorder ->
        val s = l.s
        val first = s.currentCircuit
        recorder.recordCircuit(first)
        val _ = recorder.measure("inter_region_teleport_out", recorder.budgets.interRegionTeleportMs) {
            s.teleport(neighbour, 128f, 128f, 50f)
            eventually(60_000, "arrival in $neighbour") { s.region.value?.takeIf { it.name == neighbour } }
        }
        assertNotSame("a teleport opens a new circuit", first, s.currentCircuit)
        assertEquals(ConnectionState.CONNECTED, s.state.value)
        val _ = recorder.measure("terrain_completion", recorder.budgets.terrainCompletionMs) {
            eventually(what = "terrain of the new region") { s.heightmap.takeIf { it.isComplete } }
        }
        val _ = recorder.measure("capabilities", recorder.budgets.capabilitiesMs) {
            eventually(what = "capabilities of the new region") { s.capabilities.value.takeIf { "GetTexture" in it } }
        }
        val _ = recorder.measure("chat_echo", recorder.budgets.chatEchoMs) {
            s.sendChat("hello from the neighbour")
            eventually(what = "chat echo in the new region") { s.chat.value.firstOrNull { it.text == "hello from the neighbour" } }
        }
        recorder.recordCircuit(s.currentCircuit)
        println("LIVE teleported to $neighbour at ${s.agentPosition.value}; errors=${l.notices.filterIsInstance<ViewerNotice.Error>()}")

        val _ = recorder.measure("inter_region_teleport_back", recorder.budgets.interRegionTeleportMs) {
            s.teleport(home, 128f, 128f, 50f)
            eventually(60_000, "arrival back in $home") { s.region.value?.takeIf { it.name == home } }
        }
        assertTrue("error notices: ${l.notices}", l.notices.filterIsInstance<ViewerNotice.Error>().isEmpty())
    }

    /**
     * "Teleport home" needs a home location. OpenSim's console cannot set one for a fresh account ("Unable to set home"),
     * so on such a grid the request is answered with nothing; the test is skipped then rather than failing for a grid reason.
     */
    @Test fun teleportHome() = withLiveMetrics(
        testName = "teleportHome",
        preCheck = { requireNeighbour() },
    ) { l, recorder ->
        val s = l.s
        val _ = recorder.measure("inter_region_teleport", recorder.budgets.interRegionTeleportMs) {
            s.teleport(neighbour, 128f, 128f, 50f)
            eventually(60_000, "arrival in $neighbour") { s.region.value?.takeIf { it.name == neighbour } }
        }
        recorder.recordCircuit(s.currentCircuit)
        val tpHomeStart = System.nanoTime()
        s.teleportHome()
        val end = System.currentTimeMillis() + (if (System.getenv("OPENSIM_HOME") == "1") 60_000 else 20_000)
        var arrived: RegionInfo? = null
        while (arrived == null && System.currentTimeMillis() < end) {
            arrived = s.region.value?.takeIf { it.name == home }
            delay(100)
        }
        // live.py makes the home region the default region, which gives accounts a home; then arriving there is required.
        if (System.getenv("OPENSIM_HOME") == "1") assertNotNull("the account has a home, so teleport home must arrive", arrived)
        assumeTrue("this OpenSim account has no home location set, so there is nowhere to teleport to", arrived != null)
        recorder.recordOperation("inter_region_teleport_home", (System.nanoTime() - tpHomeStart) / 1_000_000L, recorder.budgets.interRegionTeleportMs)
        assertEquals(ConnectionState.CONNECTED, s.state.value)
    }

    @Test fun walkingAcrossTheEastBorderEntersTheNeighbour() = withLiveMetrics(
        testName = "walkingAcrossTheEastBorderEntersTheNeighbour",
        preCheck = { requireNeighbour() },
    ) { l, recorder ->
        val s = l.s
        val _ = recorder.measure("local_teleport", recorder.budgets.localTeleportMs) {
            s.teleport(home, 245f, 128f, 60f)
            eventually(60_000, "avatar near the east border of $home") { s.agentPosition.value?.takeIf { s.region.value?.name == home && it.x > 240f } }
        }
        delay(3_000)
        recorder.recordCircuit(s.currentCircuit)
        s.setMovement(forward = 1, strafe = 0, yaw = 0f, fly = true) // yaw 0 faces +X (east)
        val crossed = try {
            recorder.measure("border_crossing", recorder.budgets.borderCrossingMs) {
                eventually(60_000, "crossing into $neighbour") { s.region.value?.takeIf { it.name == neighbour } }
            }
        } finally {
            s.setMovement(0, 0)
        }
        println("LIVE crossed the border into ${crossed.name}; errors=${l.notices.filterIsInstance<ViewerNotice.Error>()}")
        assertEquals(ConnectionState.CONNECTED, s.state.value)
        val _ = recorder.measure("chat_echo", recorder.budgets.chatEchoMs) {
            s.sendChat("crossed on foot")
            eventually(what = "chat echo after crossing") { s.chat.value.firstOrNull { it.text == "crossed on foot" } }
        }
    }

    @Test fun canLogOutAndInAgain() = runBlocking {
        assumeTrue("OPENSIM_LOGIN_URL not set", !url.isNullOrBlank())
        val recorder = LiveLatencyRecorder(suite = "OpenSimLiveSessionTest", testName = "canLogOutAndInAgain")
        try {
            val first = connected()
            recorder.recordOperation("login", first.loginMs, recorder.budgets.loginMs)
            recorder.recordOperation("region_handshake", first.regionHandshakeMs, recorder.budgets.regionHandshakeMs)
            recorder.recordCircuit(first.s.currentCircuit)
            first.finish()
            assertEquals(ConnectionState.DISCONNECTED, first.s.state.value)
            val again = connected() // retries while OpenSim still holds the old presence
            recorder.recordOperation("relogin", again.loginMs, recorder.budgets.loginMs)
            recorder.recordOperation("relogin_region_handshake", again.regionHandshakeMs, recorder.budgets.regionHandshakeMs)
            try {
                assertEquals(ConnectionState.CONNECTED, again.s.state.value)
                recorder.recordCircuit(again.s.currentCircuit)
            } finally {
                recorder.recordCircuit(again.s.currentCircuit)
                again.finish()
            }
        } finally {
            val _ = recorder.writeReportIfNeeded()
        }
        val _ = recorder.finishAndEnforce()
    }

    /**
     * A rigged (skinned) mesh served by a real OpenSim through GetMesh2 keeps its rig: joint names, one inverse bind matrix per
     * joint, and normalised per-vertex weights on joints the rig has. The object comes from the generated OAR.
     */
    @Test fun riggedMeshServedByOpenSimKeepsItsRig() = withLiveMetrics("riggedMeshServedByOpenSimKeepsItsRig") { l, recorder ->
        val s = l.s
        val caps = recorder.measure("capabilities", recorder.budgets.capabilitiesMs) {
            eventually(what = "capabilities") { s.capabilities.value.takeIf { "GetMesh2" in it || "GetMesh" in it } }
        }
        val obj = recorder.measure("object_streaming", recorder.budgets.objectStreamingMs) {
            eventually(what = "the rigged mesh object streamed") { s.scene.snapshot().firstOrNull { it.sculpt?.assetId == app.linkpoint.core.mock.Wire.RIGGED_LIMB_ID } }
        }
        assertEquals(app.linkpoint.core.scene.SculptKind.MESH, obj.sculpt!!.kind)
        val fetcher = app.linkpoint.core.scene.MeshFetcher(l.http, l.scope, { caps["GetMesh2"] ?: caps["GetMesh"] })
        val meshStartNs = System.nanoTime()
        val mesh = fetcher.request(obj.sculpt.assetId)!!.await().getOrThrow()
        val meshElapsedMs = (System.nanoTime() - meshStartNs) / 1_000_000L
        recorder.recordOperation("get_mesh2", meshElapsedMs, recorder.budgets.getMesh2Ms)
        recorder.recordOperation("asset_fetch", meshElapsedMs, recorder.budgets.assetFetchMs)
        recorder.recordTypedAssetCompletion("get_mesh2", requested = 1, decoded = 1, failed = 0)
        recorder.recordAssetCompletion(requested = 1, decoded = 1, failed = 0)
        val skin = mesh.skin
        assertNotNull("the rig must survive the trip through OpenSim", skin)
        println("LIVE rigged mesh: joints=${skin!!.jointNames}, faces=${mesh.faces.size}, vertices=${mesh.faces.sumOf { it.vertexCount }}, unknown joints=${skin.unknownJoints}")
        assertEquals(listOf("mShoulderLeft", "mElbowLeft", "mWristLeft", "mHandThumb1Left"), skin.jointNames)
        assertEquals(skin.jointNames.size, skin.inverseBind.size)
        val face = mesh.faces.single()
        assertTrue(face.isRigged)
        for (v in 0 until face.vertexCount) {
            val sum = (0 until 4).sumOf { face.skinWeights!![v * 4 + it].toDouble() }
            assertEquals("vertex $v weights sum to 1", 1.0, sum, 1e-4)
        }
        assertTrue("the rig is for the standard avatar skeleton", skin.unknownJoints.isEmpty())
    }

    // ---- sounds and parcel media (from the generated OAR: a looping "Speaker", a short-range "Chime", a parcel with music + media) ----

    private val toneId = java.util.UUID.fromString("a0a0a0a0-0000-4000-8000-000000000020")

    private class Recorder : app.linkpoint.core.audio.SoundBackend {
        class Play(val soundId: java.util.UUID, val loop: Boolean, val left: Float, val right: Float)
        val plays = java.util.concurrent.CopyOnWriteArrayList<Play>()
        val stops = java.util.concurrent.CopyOnWriteArrayList<Int>()
        override fun play(channel: Int, soundId: java.util.UUID, loop: Boolean, left: Float, right: Float) {
            plays += Play(soundId, loop, left, right)
        }
        override fun setVolume(channel: Int, left: Float, right: Float) {}
        override fun stop(channel: Int) {
            stops += channel
        }
    }

    @Test fun objectSoundsArriveFromOpenSimDownloadAndPlayInSpace() = withLiveMetrics("objectSoundsArriveFromOpenSimDownloadAndPlayInSpace") { l, recorder ->
        val s = l.s
        // The sound fields of a real OpenSim object update.
        val sounding = recorder.measure("object_streaming", recorder.budgets.objectStreamingMs) {
            eventually(what = "two objects with sounds") { s.scene.withSound().filter { it.sound?.soundId == toneId }.takeIf { it.size >= 2 } }
        }
        val speaker = sounding.single { it.sound!!.radius == 30f }
        val chime = sounding.single { it.sound!!.radius == 3f }
        println("LIVE sounds: ${sounding.size} objects with sounds; speaker gain=${speaker.sound!!.gain} loops=${speaker.sound.loops} radius=${speaker.sound.radius}; chime radius=${chime.sound!!.radius}")
        assertEquals(0.8f, speaker.sound.gain, 1e-5f)
        assertTrue(speaker.sound.loops)

        // The data through the real ViewerAsset capability.
        val caps = recorder.measure("capabilities", recorder.budgets.capabilitiesMs) {
            eventually(what = "ViewerAsset") { s.capabilities.value.takeIf { "ViewerAsset" in it } }
        }
        val fetcher = app.linkpoint.core.audio.SoundFetcher(l.http, l.scope, { caps["ViewerAsset"] })
        val assetStartNs = System.nanoTime()
        fetcher.request(toneId)
        val tone = eventually(what = "the sound download") { fetcher.peek(toneId) ?: fetcher.failure(toneId)?.let { throw AssertionError("sound download failed: $it") } }
        val assetElapsedMs = (System.nanoTime() - assetStartNs) / 1_000_000L
        recorder.recordOperation("viewer_asset", assetElapsedMs, recorder.budgets.viewerAssetMs)
        recorder.recordOperation("asset_fetch", assetElapsedMs, recorder.budgets.assetFetchMs)
        recorder.recordTypedAssetCompletion("viewer_asset", requested = 1, decoded = 1, failed = 0)
        recorder.recordAssetCompletion(requested = 1, decoded = 1, failed = 0)
        println("LIVE sound asset: ${tone.bytes.size} bytes, ${tone.info.channels} ch, ${tone.info.sampleRate} Hz, ${tone.info.durationMs} ms")
        assertEquals(1, tone.info.channels)
        assertEquals(44100, tone.info.sampleRate)
        assertEquals(0.5f, tone.info.durationSeconds, 0.05f)

        // Spatialised: the speaker is 6 m behind-ish of the avatar (west of it). Facing north, west is on the left.
        val backend = Recorder()
        val scene = app.linkpoint.core.audio.SoundScene(backend, fetcher)
        val here = s.agentPosition.value!!
        val facingNorth = app.linkpoint.core.audio.Listener.atYaw(here, (Math.PI / 2).toFloat())
        scene.tick(facingNorth, s.scene)
        val heard = backend.plays.singleOrNull { it.loop }
        assertNotNull("the speaker must be audible from the spawn point", heard)
        println("LIVE speaker mix from spawn facing north: left=${heard!!.left} right=${heard.right}; playing=${backend.plays.size}")
        assertTrue("west of a north-facing listener is on the left", heard.left > heard.right)
        assertTrue("the 3 m chime, 20 m away, is out of its cube", backend.plays.none { !it.loop })
        // Walk to the chime: now it is audible too.
        val chimePos = s.scene.worldTransform(chime)!!.first
        scene.tick(app.linkpoint.core.audio.Listener.atYaw(app.linkpoint.core.scene.Vec3(chimePos.x + 1f, chimePos.y, chimePos.z), 0f), s.scene)
        assertTrue("next to the chime it plays", backend.plays.any { it.left > 0f || it.right > 0f } && scene.activeChannels >= 1)
    }

    @Test fun theParcelsMusicAndMediaArriveFromOpenSim() = withLiveMetrics("theParcelsMusicAndMediaArriveFromOpenSim") { l, _ ->
        val s = l.s
        val parcel = eventually(what = "parcel properties") { s.parcel.value?.takeIf { it.name.contains("Linkpoint media") || it.musicUrl.isNotBlank() } }
        println("LIVE parcel: name='${parcel.name}' music='${parcel.musicUrl}' media='${parcel.mediaUrl}'")
        assertEquals("http://radio.test/linkpoint-stream.mp3", parcel.musicUrl)
        val media = eventually(what = "parcel media") { s.parcelMedia.value }
        println("LIVE parcel media: url='${media.url}' id=${media.mediaId} type='${media.type}' desc='${media.description}' ${media.width}x${media.height} loop=${media.loop} autoScale=${media.autoScale}")
        assertEquals("http://media.test/linkpoint-clip.mp4", media.url)
        assertEquals(java.util.UUID.fromString("a0a0a0a0-0000-4000-8000-000000000001"), media.mediaId)
        assertTrue(media.autoScale)
        // OpenSim 0.9.3 does not carry a parcel's media type / description / size / loop through an OAR (it reports "none/none",
        // which the viewer reads as "no type"); accept either so a fixed OpenSim does not fail this test.
        assertTrue("type was '${media.type}'", media.type == "" || media.type == "video/mp4")
        assertFalse("an .mp4 address is not audio-only", media.isAudioOnly)
    }

    /**
     * Measures live `EventQueueGet` delivery latency and verifies transient-error recovery by injecting
     * one synthetic HTTP 503 on the first `EventQueueGet` poll before delegating to the real OpenSim URL.
     */
    @Test fun eventQueueGetDeliversAndRecoversFromTransientError() = runBlocking {
        assumeTrue("OPENSIM_LOGIN_URL not set", !url.isNullOrBlank())
        val recorder = LiveLatencyRecorder(suite = "OpenSimLiveSessionTest", testName = "eventQueueGetDeliversAndRecoversFromTransientError")
        val delegate = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val seedUrlRef = AtomicReference<String?>(null)
        val eventQueueUrlRef = AtomicReference<String?>(null)
        val injectedFault = AtomicBoolean(false)
        val faultInjectedAtNs = AtomicLong(-1L)
        val recoveredAtNs = AtomicLong(-1L)
        val pollLatenciesMs = java.util.concurrent.CopyOnWriteArrayList<Long>()

        val instrumentedHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = delegate.get(url, headers, timeoutMs, maxResponseBytes)

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val eqUrl = eventQueueUrlRef.get()
                if (eqUrl != null && url == eqUrl) {
                    if (injectedFault.compareAndSet(false, true)) {
                        faultInjectedAtNs.set(System.nanoTime())
                        return HttpResponse(503, "transient event queue outage".toByteArray())
                    }
                    val pollStartNs = System.nanoTime()
                    val response = delegate.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                    val pollElapsedMs = (System.nanoTime() - pollStartNs) / 1_000_000L
                    if (response.ok || response.status == 499 || response.status == 502) {
                        pollLatenciesMs += pollElapsedMs
                        val _ = recoveredAtNs.compareAndSet(-1L, System.nanoTime())
                    }
                    return response
                }
                val response = delegate.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
                if (eqUrl == null && response.ok && url == seedUrlRef.get()) {
                    // Capture EventQueueGet directly from the seed-capabilities response before ViewerSession
                    // parses it and starts the first EventQueue poll, avoiding a race with the test thread
                    // (before initial simulator events such as EnableSimulator are drained and before an
                    // idle long-poll can block for OpenSim's 30s hold timeout).
                    val parsedEqUrl = runCatching {
                        Llsd.parseXml(response.body).asLlsdMap()?.get("EventQueueGet") as? String
                    }.getOrNull()
                    if (!parsedEqUrl.isNullOrBlank()) {
                        val _ = eventQueueUrlRef.compareAndSet(null, parsedEqUrl)
                    }
                }
                return response
            }

            override suspend fun put(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = delegate.put(url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override suspend fun delete(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = delegate.delete(url, headers, timeoutMs, maxResponseBytes)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = delegate.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override fun evictIdleConnections() = delegate.evictIdleConnections()
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val s = ViewerSession(
            http = instrumentedHttp,
            scope = scope,
            eventQueueBaseBackoffMs = 150L,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            val loginResult = recorder.measure("login", recorder.budgets.loginMs) {
                val r = loginPatiently(delegate)
                seedUrlRef.set(r.seedCapability)
                s.connect(r)
                r
            }
            assertEquals(ConnectionState.CONNECTED, s.state.value)
            val _ = recorder.measure("region_handshake", recorder.budgets.regionHandshakeMs) {
                eventually(what = "region handshake") { s.region.value?.takeIf { !it.name.isNullOrEmpty() } }
            }
            val eqUrl = recorder.measure("capabilities", recorder.budgets.capabilitiesMs) {
                eventually(what = "EventQueueGet capability") { s.capabilities.value["EventQueueGet"] }
            }
            val _ = eventQueueUrlRef.compareAndSet(null, eqUrl)

            // Wait for the synthetic 503 on the first EventQueueGet poll and verify the retry recovers.
            val _ = eventually(timeoutMs = 30_000, what = "EventQueueGet fault injection") {
                faultInjectedAtNs.get().takeIf { it >= 0L }
            }
            val deliveryStartNs = System.nanoTime()
            if (recoveredAtNs.get() < 0L) {
                s.teleport(home, 110f, 110f, 45f)
            }
            val recoveredNs = eventually(timeoutMs = 60_000, what = "EventQueueGet recovery and poll response") {
                recoveredAtNs.get().takeIf { it >= 0L }
            }
            val deliveryElapsedMs = (System.nanoTime() - deliveryStartNs) / 1_000_000L
            val recoveryElapsedMs = (recoveredNs - faultInjectedAtNs.get()) / 1_000_000L
            val recordedPollMs = pollLatenciesMs.firstOrNull() ?: deliveryElapsedMs
            recorder.recordOperation(
                name = "event_queue_get",
                elapsedMs = recordedPollMs,
                budgetMs = recorder.budgets.eventQueueDeliveryMs,
                samplesMs = pollLatenciesMs.toList(),
            )
            recorder.recordOperation(
                name = "event_queue_recovery",
                elapsedMs = recoveryElapsedMs,
                budgetMs = recorder.budgets.eventQueueDeliveryMs,
            )
            println("LIVE event_queue_get=${recordedPollMs}ms recovery=${recoveryElapsedMs}ms session=${loginResult.sessionId}")
            recorder.recordCircuit(s.currentCircuit)
        } finally {
            recorder.recordCircuit(s.currentCircuit)
            val _ = runCatching { s.logout() }
            scope.cancel()
            val _ = recorder.writeReportIfNeeded()
        }
        val _ = recorder.finishAndEnforce()
    }

    /**
     * Measures AIS3/COF latency when the simulator exposes `InventoryAPIv3`, or records an explicit
     * verified `UNSUPPORTED` marker on stock OpenSim 0.9.3.0 simulators that omit AIS3.
     */
    @Test fun ais3OutfitOperationsMeasureLatencyOrMarkUnsupported() = withLiveMetrics("ais3OutfitOperationsMeasureLatencyOrMarkUnsupported") { l, recorder ->
        val s = l.s
        val caps = recorder.measure("capabilities", recorder.budgets.capabilitiesMs) {
            eventually(what = "capabilities") { s.capabilities.value.takeIf { it.isNotEmpty() } }
        }
        val aisUrl = caps["InventoryAPIv3"]
        if (aisUrl.isNullOrBlank()) {
            val reason = "InventoryAPIv3 capability not advertised by simulator"
            recorder.recordUnsupportedOperation(name = "ais3_cof", reason = reason)
            println("LIVE ais3_cof=UNSUPPORTED ($reason)")
            return@withLiveMetrics
        }

        val rootId = s.inventory.value.rootId
        assertNotNull("Inventory root ID must be available for AIS3 test", rootId)
        val ais = AisClient(HttpAisTransport(l.http), aisUrl)
        val createdFolderId = recorder.measure("ais3_cof", recorder.budgets.aisOutfitMs) {
            ais.createFolder(parentId = rootId!!.toString(), name = "LinkpointLiveAisProbe")
        }
        val _ = runCatching { ais.deleteFolder(createdFolderId) }
        println("LIVE ais3_cof measured via InventoryAPIv3 (folder=$createdFolderId)")
    }
}
