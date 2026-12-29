package app.linkpoint.core

import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.inventory.AisClient
import app.linkpoint.core.inventory.HttpAisTransport
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs the viewer core against a REAL OpenSim, not a fake. Skipped unless OPENSIM_LOGIN_URL is set:
 *   OPENSIM_LOGIN_URL=http://127.0.0.1:9002/ OPENSIM_USER="Linky Tester" OPENSIM_PASSWORD=testpass1 ./gradlew :core:liveTest --tests '*OpenSimLiveTest*'
 * See tools/opensim/live.py for setting the simulator up.
 */
class OpenSimLiveTest {
    private suspend fun <T> eventually(timeoutMs: Long = 30_000, what: String, f: () -> T?): T {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            f()?.let { return it }
            delay(50)
        }
        throw AssertionError("timed out waiting for $what")
    }

    private suspend fun login(http: UrlConnectionHttp, url: String): LoginResult = LoginClient.login(
        http,
        LoginRequest(
            Grid("opensim-local", "Local OpenSim", url),
            System.getenv("OPENSIM_USER") ?: "Linky Tester",
            System.getenv("OPENSIM_PASSWORD") ?: "testpass1",
            deviceId = "live-test",
        ),
    )

    /** OpenSim answers "already logged in" for about a minute after a session ended without a logout. */
    private suspend fun loginPatiently(http: UrlConnectionHttp, url: String): LoginResult {
        val end = System.currentTimeMillis() + 120_000
        while (true) {
            try {
                return login(http, url)
            } catch (e: LoginFailure) {
                if (!e.message.contains("already logged in") || System.currentTimeMillis() > end) throw e
                delay(3000)
            }
        }
    }

    @Test fun logsInAndStreamsTheRegion() = runBlocking {
        val url = System.getenv("OPENSIM_LOGIN_URL")
        assumeTrue("OPENSIM_LOGIN_URL not set", !url.isNullOrBlank())
        val recorder = LiveLatencyRecorder(suite = "OpenSimLiveTest", testName = "logsInAndStreamsTheRegion")
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val s = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            val result = recorder.measure("login", recorder.budgets.loginMs) {
                val loginResult = loginPatiently(http, url!!)
                s.connect(loginResult)
                loginResult
            }
            assertEquals(ConnectionState.CONNECTED, s.state.value)
            val region = recorder.measure("region_handshake", recorder.budgets.regionHandshakeMs) {
                eventually(what = "region handshake") { s.region.value?.takeIf { !it.name.isNullOrEmpty() } }
            }
            println("LIVE region=${region.name} grid=${region.gridX},${region.gridY} water=${region.waterHeight} terrainInfo=${region.terrain != null}")
            val _ = recorder.measure("terrain_completion", recorder.budgets.terrainCompletionMs) {
                eventually(what = "terrain") { s.heightmap.takeIf { it.isComplete } }
            }
            println("LIVE terrain complete; height at 128,128 = ${s.heightmap.at(128f, 128f)}")
            val _ = recorder.measure("capabilities", recorder.budgets.capabilitiesMs) {
                eventually(what = "capabilities") { s.capabilities.value.takeIf { it.isNotEmpty() } }
            }
            println("LIVE caps=${s.capabilities.value.keys.sorted()}")
            delay(5000)
            println("LIVE objects=${s.scene.size} avatars=${s.scene.snapshot().count { it.isAvatar }} inventoryRoot=${result.inventoryRootId}")
            val chatStartNs = System.nanoTime()
            s.sendChat("hello from Linkpoint core")
            val _ = eventually(what = "own chat echo") { s.chat.value.lastOrNull { it.text == "hello from Linkpoint core" } }
            recorder.recordOperation("chat_echo", (System.nanoTime() - chatStartNs) / 1_000_000L, recorder.budgets.chatEchoMs)
            recorder.recordCircuit(s.currentCircuit)
            s.logout()
            assertEquals(ConnectionState.DISCONNECTED, s.state.value)
        } finally {
            recorder.recordCircuit(s.currentCircuit)
            val _ = runCatching { s.logout() }
            scope.cancel()
            val _ = recorder.writeReportIfNeeded()
        }
        val _ = recorder.finishAndEnforce()
    }

    /**
     * Awaits scene objects arriving via [SceneStore.structuralRevision] and settles once no new
     * structural updates arrive within [quietWindowMs], without fixed multi-second sleeps.
     */
    private suspend fun awaitSceneSettled(
        scene: SceneStore,
        quietWindowMs: Long = 500L,
        maxWaitMs: Long = 10_000L,
    ) {
        val deadline = System.currentTimeMillis() + maxWaitMs
        val _ = scene.awaitSceneValue(timeoutMs = maxWaitMs, what = "non-avatar objects streamed") {
            it.snapshot().firstOrNull { obj -> !obj.isAvatar }
        }
        var lastRev = scene.structuralRevision.value
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            val nextRev = withTimeoutOrNull(minOf(quietWindowMs, remaining)) {
                scene.structuralRevision.first { it != lastRev }
            } ?: break
            lastRev = nextRev
        }
    }

    /** Lightweight [Http] wrapper recording per-request latency samples for live capabilities. */
    private class CapabilityTimingHttp(
        private val delegate: UrlConnectionHttp,
    ) : Http {
        val seedUrl = AtomicReference<String?>(null)
        val eventQueueUrl = AtomicReference<String?>(null)
        val getTextureUrl = AtomicReference<String?>(null)
        val getMesh2Url = AtomicReference<String?>(null)
        val ais3Url = AtomicReference<String?>(null)

        val eventQueueSamplesMs = CopyOnWriteArrayList<Long>()
        val getTextureSamplesMs = CopyOnWriteArrayList<Long>()
        val getMesh2SamplesMs = CopyOnWriteArrayList<Long>()
        val ais3SamplesMs = CopyOnWriteArrayList<Long>()

        private fun recordIfMatched(url: String, elapsedMs: Long) {
            val eq = eventQueueUrl.get()
            if (eq != null && url.startsWith(eq)) {
                eventQueueSamplesMs += elapsedMs
                return
            }
            val tex = getTextureUrl.get()
            if (tex != null && url.startsWith(tex)) {
                getTextureSamplesMs += elapsedMs
                return
            }
            val mesh = getMesh2Url.get()
            if (mesh != null && url.startsWith(mesh)) {
                getMesh2SamplesMs += elapsedMs
                return
            }
            val ais = ais3Url.get()
            if (ais != null && url.startsWith(ais)) {
                ais3SamplesMs += elapsedMs
            }
        }

        private fun captureCapabilitiesFromSeed(url: String, response: HttpResponse) {
            if (!response.ok || url != seedUrl.get()) return
            val map = runCatching { Llsd.parseXml(response.body).asLlsdMap() }.getOrNull() ?: return
            (map["EventQueueGet"] as? String)?.takeIf { it.isNotBlank() }?.let { val _ = eventQueueUrl.compareAndSet(null, it) }
            (map["GetTexture"] as? String)?.takeIf { it.isNotBlank() }?.let { val _ = getTextureUrl.compareAndSet(null, it) }
            ((map["GetMesh2"] ?: map["GetMesh"]) as? String)?.takeIf { it.isNotBlank() }?.let { val _ = getMesh2Url.compareAndSet(null, it) }
            (map["InventoryAPIv3"] as? String)?.takeIf { it.isNotBlank() }?.let { val _ = ais3Url.compareAndSet(null, it) }
        }

        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
            val startNs = System.nanoTime()
            val response = delegate.get(url, headers, timeoutMs, maxResponseBytes)
            recordIfMatched(url, (System.nanoTime() - startNs) / 1_000_000L)
            return response
        }

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            val startNs = System.nanoTime()
            val response = delegate.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            captureCapabilitiesFromSeed(url, response)
            // Exclude HTTP 499/502 idle EventQueueGet long-poll timeouts (~25-30s) from latency samples.
            if (response.ok) {
                recordIfMatched(url, elapsedMs)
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
        ): HttpResponse {
            val startNs = System.nanoTime()
            val response = delegate.put(url, body, contentType, headers, timeoutMs, maxResponseBytes)
            recordIfMatched(url, (System.nanoTime() - startNs) / 1_000_000L)
            return response
        }

        override suspend fun delete(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
            val startNs = System.nanoTime()
            val response = delegate.delete(url, headers, timeoutMs, maxResponseBytes)
            recordIfMatched(url, (System.nanoTime() - startNs) / 1_000_000L)
            return response
        }

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            contentType: String?,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            val startNs = System.nanoTime()
            val response = delegate.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
            recordIfMatched(url, (System.nanoTime() - startNs) / 1_000_000L)
            return response
        }

        override fun evictIdleConnections() = delegate.evictIdleConnections()
    }

    /** Needs content in the region, e.g. the OAR from `./gradlew :mockgrid:runOar` or any downloaded one. */
    @Test fun streamsAndDecodesRegionContent() = runBlocking {
        val url = System.getenv("OPENSIM_LOGIN_URL")
        assumeTrue("OPENSIM_LOGIN_URL not set", !url.isNullOrBlank())
        val recorder = LiveLatencyRecorder(suite = "OpenSimLiveTest", testName = "streamsAndDecodesRegionContent")
        val rawHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val http = CapabilityTimingHttp(rawHttp)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val s = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        val failures = ArrayList<String>()
        try {
            val _ = recorder.measure("login", recorder.budgets.loginMs) {
                val result = loginPatiently(rawHttp, url!!)
                http.seedUrl.set(result.seedCapability)
                s.connect(result)
                result
            }
            val caps = recorder.measure("capabilities", recorder.budgets.capabilitiesMs) {
                s.capabilities.awaitStateValue(timeoutMs = 30_000L, what = "capabilities") { it.takeIf { map -> "GetTexture" in map } }
            }
            caps["EventQueueGet"]?.let { val _ = http.eventQueueUrl.compareAndSet(null, it) }
            caps["GetTexture"]?.let { val _ = http.getTextureUrl.compareAndSet(null, it) }
            (caps["GetMesh2"] ?: caps["GetMesh"])?.let { val _ = http.getMesh2Url.compareAndSet(null, it) }
            caps["InventoryAPIv3"]?.let { val _ = http.ais3Url.compareAndSet(null, it) }

            val objStartNs = System.nanoTime()
            awaitSceneSettled(s.scene, quietWindowMs = 500L, maxWaitMs = recorder.budgets.objectStreamingMs)
            val objs = s.scene.snapshot().filter { !it.isAvatar }
            recorder.recordOperation("object_streaming", (System.nanoTime() - objStartNs) / 1_000_000L, recorder.budgets.objectStreamingMs)
            println("LIVE scene: ${objs.size} objects")
            val texIds = LinkedHashSet<java.util.UUID>()
            val geoStartNs = System.nanoTime()
            for (o in objs) {
                val kind = o.sculpt?.kind
                val te = o.textures
                te?.let { t ->
                    texIds += t.default.textureId
                    for (i in 0 until 8) texIds += t.face(i).textureId
                }
                val geo =
                    try {
                        if (o.sculpt == null) PrimVolume.build(o.params).let { "${it.faces.size} faces, ${it.faces.sumOf { f -> f.indices.size / 3 }} tris" } else "sculpt/mesh $kind ${o.sculpt.assetId}"
                    } catch (e: Exception) {
                        failures += "${o.localId}: ${e.message}"
                        "FAILED ${e.message}"
                    }
                println("LIVE  #${o.localId} pcode=${o.pcode} pos=${o.position} scale=${o.scale} parent=${o.parentId} text='${o.text}' particles=${o.particles != null} -> $geo")
            }
            recorder.recordOperation("prim_geometry", (System.nanoTime() - geoStartNs) / 1_000_000L, recorder.budgets.primGeometryMs)
            val assetStartNs = System.nanoTime()
            val texScope = CoroutineScope(SupervisorJob(scope.coroutineContext[Job]) + Dispatchers.Default)
            val textures = TextureFetcher(http, texScope, { caps["GetTexture"] })
            val wanted = texIds.filter { it != FaceAppearance.BLANK_ID && it != FaceAppearance.NULL_ID }
            val texStartNs = System.nanoTime()
            wanted.forEach { val _ = textures.request(it) }
            texScope.awaitIdle(timeoutMs = recorder.budgets.getTextureMs.coerceAtLeast(8_000L), what = "GetTexture fetches")
            val texElapsedMs = (System.nanoTime() - texStartNs) / 1_000_000L
            recorder.recordCapabilityLatency(
                capability = "GetTexture",
                elapsedMs = texElapsedMs,
                samplesMs = http.getTextureSamplesMs.toList(),
            )
            for (id in wanted) println("LIVE  texture $id -> ${textures.peek(id)?.let { "${it.width}x${it.height}, ${it.levels.size} mips" } ?: "NOT LOADED"}")

            val meshes = MeshFetcher(http, scope, { caps["GetMesh2"] ?: caps["GetMesh"] })
            val sculptScope = CoroutineScope(SupervisorJob(scope.coroutineContext[Job]) + Dispatchers.Default)
            val sculpts = SculptFetcher(http, sculptScope, { caps["GetTexture"] })
            val meshAssetIds = objs.mapNotNull { it.sculpt?.takeIf { sc -> sc.kind == SculptKind.MESH }?.assetId }.distinct()
            val sculptAssetIds = objs.mapNotNull { it.sculpt?.takeIf { sc -> sc.kind != SculptKind.MESH }?.assetId }.distinct()

            val meshStartNs = System.nanoTime()
            val meshSampleTimes = CopyOnWriteArrayList<Long>()
            val meshDeferreds = meshAssetIds.mapNotNull { id ->
                val reqStart = System.nanoTime()
                meshes.request(id)?.let { deferred ->
                    scope.async {
                        val _ = runCatching { deferred.await() }
                        meshSampleTimes += (System.nanoTime() - reqStart) / 1_000_000L
                    }
                }
            }
            val _ = withTimeoutOrNull(recorder.budgets.getMesh2Ms.coerceAtLeast(8_000L)) { meshDeferreds.awaitAll() }
            val meshElapsedMs = (System.nanoTime() - meshStartNs) / 1_000_000L
            val meshSamples = if (http.getMesh2SamplesMs.isNotEmpty()) http.getMesh2SamplesMs.toList() else meshSampleTimes.toList()
            recorder.recordCapabilityLatency(
                capability = "GetMesh2",
                elapsedMs = meshElapsedMs,
                samplesMs = meshSamples,
            )

            val sculptStartNs = System.nanoTime()
            sculptAssetIds.forEach { val _ = sculpts.request(it) }
            sculptScope.awaitIdle(timeoutMs = recorder.budgets.sculptFetchMs.coerceAtLeast(8_000L), what = "sculpt fetches")
            val sculptElapsedMs = (System.nanoTime() - sculptStartNs) / 1_000_000L
            recorder.recordOperation("sculpt_fetch", sculptElapsedMs, recorder.budgets.sculptFetchMs)

            for (o in objs) {
                val sc = o.sculpt ?: continue
                if (sc.kind == SculptKind.MESH) {
                    println("LIVE  mesh ${sc.assetId} -> ${meshes.peek(sc.assetId)?.let { m -> "${m.faces.size} faces, ${m.faces.sumOf { f -> f.indices.size / 3 }} tris" } ?: "NOT LOADED"}")
                } else {
                    println("LIVE  sculpt ${sc.assetId} -> ${sculpts.peek(sc.assetId)?.let { img -> "${Sculpt.build(img, sc.type).vertexCount} verts" } ?: "NOT LOADED"}")
                }
            }
            recorder.recordOperation("asset_fetch", (System.nanoTime() - assetStartNs) / 1_000_000L, recorder.budgets.assetFetchMs)

            // Record EventQueueGet P50/P95 samples collected during the session.
            val eqSamples = http.eventQueueSamplesMs.toList()
            if (eqSamples.isNotEmpty()) {
                recorder.recordCapabilityLatency(
                    capability = "EventQueueGet",
                    elapsedMs = eqSamples.last(),
                    samplesMs = eqSamples,
                )
            } else {
                recorder.recordUnsupportedOperation(
                    name = "event_queue_get",
                    reason = "No EventQueueGet poll completed during streamsAndDecodesRegionContent",
                    status = "NO_POLL",
                )
            }

            // Record AIS3 (InventoryAPIv3) P50/P95 when advertised, or mark UNSUPPORTED on stock OpenSim.
            val aisUrl = caps["InventoryAPIv3"]
            if (aisUrl.isNullOrBlank()) {
                recorder.recordUnsupportedOperation(
                    name = "ais3_cof",
                    reason = "InventoryAPIv3 capability not advertised by simulator",
                )
            } else {
                val rootId = s.inventory.value.rootId
                if (rootId != null) {
                    val ais = AisClient(HttpAisTransport(http), aisUrl)
                    val aisStartNs = System.nanoTime()
                    val createdFolderId = ais.createFolder(parentId = rootId.toString(), name = "LinkpointLiveAisProbe")
                    val aisElapsedMs = (System.nanoTime() - aisStartNs) / 1_000_000L
                    val _ = runCatching { ais.deleteFolder(createdFolderId) }
                    recorder.recordCapabilityLatency(
                        capability = "AIS3",
                        elapsedMs = aisElapsedMs,
                        samplesMs = http.ais3SamplesMs.toList(),
                    )
                }
            }

            val texDecoded = wanted.count { textures.peek(it) != null }
            val texFailed = wanted.count { textures.failure(it) != null }
            val meshDecoded = meshAssetIds.count { meshes.peek(it) != null }
            val meshFailed = meshAssetIds.count { meshes.failure(it) != null }
            val sculptDecoded = sculptAssetIds.count { sculpts.peek(it) != null }
            val sculptFailed = sculptAssetIds.count { sculpts.failure(it) != null }
            recorder.recordTypedAssetCompletion("get_texture", requested = wanted.size, decoded = texDecoded, failed = texFailed)
            recorder.recordTypedAssetCompletion("get_mesh2", requested = meshAssetIds.size, decoded = meshDecoded, failed = meshFailed)
            recorder.recordTypedAssetCompletion("sculpt_fetch", requested = sculptAssetIds.size, decoded = sculptDecoded, failed = sculptFailed)
            val totalRequested = wanted.size + meshAssetIds.size + sculptAssetIds.size
            val totalDecoded = texDecoded + meshDecoded + sculptDecoded
            val totalFailed = texFailed + meshFailed + sculptFailed
            recorder.recordAssetCompletion(requested = totalRequested, decoded = totalDecoded, failed = totalFailed)
            recorder.recordCircuit(s.currentCircuit)
        } finally {
            recorder.recordCircuit(s.currentCircuit)
            val _ = runCatching { s.logout() }
            scope.cancel()
            val _ = recorder.writeReportIfNeeded()
        }
        assertTrue("geometry failures: $failures", failures.isEmpty())
        val _ = recorder.finishAndEnforce()
    }

    /**
     * Big real-world content (e.g. a downloaded OAR with thousands of objects): summarise instead of listing.
     * Samples up to MESHES / TEXTURES / SCULPTS distinct assets (env vars, defaults 300 / 200 / 60).
     */
    @Test fun realWorldContentSummary() = runBlocking {
        val url = System.getenv("OPENSIM_LOGIN_URL")
        assumeTrue("OPENSIM_LOGIN_URL not set", !url.isNullOrBlank())
        assumeTrue("OPENSIM_BIG not set", System.getenv("OPENSIM_BIG") != null)
        val recorder = LiveLatencyRecorder(suite = "OpenSimLiveTest", testName = "realWorldContentSummary")
        fun lim(n: String, d: Int) = System.getenv(n)?.toIntOrNull() ?: d
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val s = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        val geoFail = ArrayList<String>()
        try {
            val _ = recorder.measure("login", recorder.budgets.loginMs) {
                val result = loginPatiently(http, url!!)
                s.connect(result)
                result
            }
            val caps = recorder.measure("capabilities", recorder.budgets.capabilitiesMs) {
                eventually(what = "capabilities") { s.capabilities.value.takeIf { "GetTexture" in it } }
            }
            // Wait for the object stream to settle.
            var last = -1
            var stable = 0
            val t0 = System.currentTimeMillis()
            while (stable < 6 && System.currentTimeMillis() - t0 < 120_000) {
                delay(1000)
                val n = s.scene.size
                if (n == last) {
                    stable++
                } else {
                    stable = 0
                    last = n
                }
            }
            val objectStreamMs = System.currentTimeMillis() - t0
            recorder.recordOperation("object_streaming", objectStreamMs, recorder.budgets.bigObjectStreamingMs)
            val objs = s.scene.snapshot().filter { !it.isAvatar }
            println("LIVE streamed ${objs.size} objects in ${objectStreamMs / 1000}s; root=${objs.count { it.parentId == 0L }} child=${objs.count { it.parentId != 0L }}")
            println("LIVE kinds: plain=${objs.count { it.sculpt == null }} mesh=${objs.count { it.sculpt?.kind == SculptKind.MESH }} sculpt=${objs.count { it.sculpt?.kind == SculptKind.SCULPT }} particles=${objs.count { it.particles != null }} text=${objs.count { !it.text.isNullOrEmpty() }} withTextures=${objs.count { it.textures != null }}")

            var tris = 0L
            val g0 = System.nanoTime()
            for (o in objs.filter { it.sculpt == null }) {
                try {
                    tris += PrimVolume.build(o.params).faces.sumOf { it.indices.size / 3 }
                } catch (e: Exception) {
                    geoFail += "${o.localId}: $e"
                }
            }
            val primGeoMs = (System.nanoTime() - g0) / 1_000_000L
            recorder.recordOperation("prim_geometry", primGeoMs, recorder.budgets.primGeometryMs)
            println("LIVE prim geometry: ${objs.count { it.sculpt == null } - geoFail.size} ok, ${geoFail.size} failed, $tris triangles, $primGeoMs ms; ${geoFail.take(3)}")

            // OARs often omit assets they reference; OPENSIM_ASSET_IDS (one id per line) restricts requests to ones the archive holds.
            val present = System.getenv("OPENSIM_ASSET_IDS")?.let { f -> java.io.File(f).readLines().map { it.trim() }.toHashSet() }
            fun java.util.UUID.held() = present == null || toString() in present
            val allMeshRefs = objs.mapNotNull { it.sculpt?.takeIf { sc -> sc.kind == SculptKind.MESH }?.assetId }.distinct()
            println("LIVE distinct mesh refs=${allMeshRefs.size}, held by archive=${allMeshRefs.count { it.held() }}")
            val meshIds = allMeshRefs.filter { it.held() }.take(lim("MESHES", 300))
            val sculptIds = objs.mapNotNull { it.sculpt?.takeIf { sc -> sc.kind == SculptKind.SCULPT }?.assetId }.distinct().filter { it.held() }.take(lim("SCULPTS", 60))
            val texIds = LinkedHashSet<java.util.UUID>()
            for (o in objs) {
                o.textures?.let { t ->
                    texIds += t.default.textureId
                    for (i in 0 until 8) texIds += t.face(i).textureId
                }
            }

            println("LIVE distinct texture refs=${texIds.size}, held by archive=${texIds.count { it.held() }}")
            val texList = texIds.filter { it != FaceAppearance.BLANK_ID && it != FaceAppearance.NULL_ID && it.held() }.take(lim("TEXTURES", 200))
            val meshes = MeshFetcher(http, scope, { caps["GetMesh2"] ?: caps["GetMesh"] })
            val sculpts = SculptFetcher(http, scope, { caps["GetTexture"] })
            val textures = TextureFetcher(http, scope, { caps["GetTexture"] })
            val a0 = System.currentTimeMillis()
            meshIds.forEach { val _ = meshes.request(it) }
            sculptIds.forEach { val _ = sculpts.request(it) }
            texList.forEach { val _ = textures.request(it) }
            fun meshesDone() = meshIds.all { meshes.peek(it) != null || meshes.failure(it) != null }
            fun sculptsDone() = sculptIds.all { sculpts.peek(it) != null || sculpts.failure(it) != null }
            fun texturesDone() = texList.all { textures.peek(it) != null || textures.failure(it) != null }
            fun done() = meshesDone() && sculptsDone() && texturesDone()
            var meshDoneAt: Long? = if (meshIds.isEmpty()) a0 else null
            var sculptDoneAt: Long? = if (sculptIds.isEmpty()) a0 else null
            var texDoneAt: Long? = if (texList.isEmpty()) a0 else null
            while (!done() && System.currentTimeMillis() - a0 < 300_000) {
                val now = System.currentTimeMillis()
                if (meshDoneAt == null && meshesDone()) meshDoneAt = now
                if (sculptDoneAt == null && sculptsDone()) sculptDoneAt = now
                if (texDoneAt == null && texturesDone()) texDoneAt = now
                delay(500)
            }
            val finishedAt = System.currentTimeMillis()
            val assetFetchMs = finishedAt - a0
            val texFetchMs = (texDoneAt ?: finishedAt) - a0
            val meshFetchMs = (meshDoneAt ?: finishedAt) - a0
            val sculptFetchMs = (sculptDoneAt ?: finishedAt) - a0
            recorder.recordOperation("get_texture", texFetchMs, maxOf(recorder.budgets.getTextureMs, recorder.budgets.bigAssetFetchMs))
            recorder.recordOperation("get_mesh2", meshFetchMs, maxOf(recorder.budgets.getMesh2Ms, recorder.budgets.bigAssetFetchMs))
            recorder.recordOperation("sculpt_fetch", sculptFetchMs, maxOf(recorder.budgets.sculptFetchMs, recorder.budgets.bigAssetFetchMs))
            recorder.recordOperation("asset_fetch", assetFetchMs, recorder.budgets.bigAssetFetchMs)
            println("LIVE assets waited ${assetFetchMs / 1000}s, finished=${done()}")
            val mOk = meshIds.count { meshes.peek(it) != null }
            val mFail = meshIds.mapNotNull { meshes.failure(it)?.toString() }
            println("LIVE meshes: requested ${meshIds.size}, decoded $mOk, failed ${mFail.size}, pending ${meshIds.size - mOk - mFail.size}; triangles=${meshIds.sumOf { meshes.peek(it)?.faces?.sumOf { f -> f.indices.size / 3 } ?: 0 }}; failures: ${mFail.groupingBy { it.take(90) }.eachCount().entries.take(5)}")
            val decoded = meshIds.mapNotNull { meshes.peek(it) }
            val rigged = decoded.filter { it.hasSkin }
            println(
                "LIVE rigged meshes: ${rigged.size} of ${decoded.size} decoded declare a rig; rig decoded for ${rigged.count { it.skin != null }}; " +
                    "weights usable on ${rigged.count { m -> m.faces.isNotEmpty() && m.faces.all { it.isRigged } }}; " +
                    "non-standard joints seen: ${rigged.flatMap { it.skin?.unknownJoints.orEmpty() }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(8)}",
            )
            println("LIVE failing mesh ids: ${meshIds.filter { meshes.failure(it) != null }}")
            println("LIVE failing texture ids: ${texList.filter { textures.failure(it) != null }}")
            val tOk = texList.count { textures.peek(it) != null }
            val tFail = texList.mapNotNull { textures.failure(it)?.toString() }
            println("LIVE textures: requested ${texList.size}, decoded $tOk, failed ${tFail.size}; sizes=${texList.mapNotNull { textures.peek(it) }.groupingBy { "${it.width}x${it.height}" }.eachCount().entries.sortedByDescending { it.value }.take(6)}; failures: ${tFail.groupingBy { it.take(90) }.eachCount().entries.take(5)}")
            val sOk = sculptIds.count { sculpts.peek(it) != null }
            val sFail = sculptIds.mapNotNull { sculpts.failure(it)?.toString() }
            println("LIVE sculpt maps: requested ${sculptIds.size}, decoded $sOk, failed ${sFail.size}; failures: ${sFail.groupingBy { it.take(90) }.eachCount().entries.take(5)}")
            recorder.recordTypedAssetCompletion("get_texture", requested = texList.size, decoded = tOk, failed = tFail.size)
            recorder.recordTypedAssetCompletion("get_mesh2", requested = meshIds.size, decoded = mOk, failed = mFail.size)
            recorder.recordTypedAssetCompletion("sculpt_fetch", requested = sculptIds.size, decoded = sOk, failed = sFail.size)
            recorder.recordAssetCompletion(
                requested = meshIds.size + texList.size + sculptIds.size,
                decoded = mOk + tOk + sOk,
                failed = mFail.size + tFail.size + sFail.size,
            )
            recorder.recordCircuit(s.currentCircuit)
        } finally {
            recorder.recordCircuit(s.currentCircuit)
            val _ = runCatching { s.logout() }
            scope.cancel()
            val _ = recorder.writeReportIfNeeded()
        }
        assertTrue("geometry failures: ${geoFail.take(5)}", geoFail.isEmpty())
        val _ = recorder.finishAndEnforce()
    }
}
