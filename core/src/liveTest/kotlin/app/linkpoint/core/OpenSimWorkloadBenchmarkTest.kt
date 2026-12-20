package app.linkpoint.core

import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Sculpt
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * End-to-end live benchmark runner for the four deterministic self-contained OAR reference workload profiles:
 *   - `sparse-baseline`
 *   - `dense-pbr`
 *   - `crowded-avatars`
 *   - `teleport-churn`
 *
 * Kept in a dedicated sibling test class alongside [OpenSimLiveTest] so protocol latency changes in
 * [OpenSimLiveTest] do not conflict with workload benchmarking.
 *
 * Skipped unless `OPENSIM_LOGIN_URL` and `OPENSIM_WORKLOAD_PROFILE` are set (invoked by
 * `tools/opensim/live.py --profile <name>`).
 */
class OpenSimWorkloadBenchmarkTest {
    @Serializable
    data class WorkloadBenchmarkReport(
        val profile: String,
        val seed: Long,
        val regions: List<String>,
        val accountsProvisioned: Int,
        val accountsConnected: Int,
        val loginDurationMs: Long,
        val streamSettleDurationMs: Long,
        val sceneObjectsTotal: Int,
        val avatarObjectsCount: Int,
        val nonAvatarObjectsCount: Int,
        val rootObjectsCount: Int,
        val childObjectsCount: Int,
        val animeshObjectsCount: Int,
        val pbrMaterialObjectsCount: Int,
        val primGeometryBuildMs: Long,
        val primTriangles: Long,
        val primGeometryFailures: Int,
        val texturesRequested: Int,
        val texturesDecoded: Int,
        val texturesFailed: Int,
        val texture404Count: Int,
        val textureDecodeTotalMs: Long,
        val meshesRequested: Int,
        val meshesDecoded: Int,
        val meshesFailed: Int,
        val mesh404Count: Int,
        val meshDecodeTotalMs: Long,
        val meshTriangles: Long,
        val riggedMeshesDecoded: Int,
        val multiLodVerifiedCount: Int,
        val sculptsRequested: Int,
        val sculptsDecoded: Int,
        val sculptsFailed: Int,
        val sculpt404Count: Int,
        val sculptDecodeTotalMs: Long,
        val materialsRequested: Int,
        val materialsDecoded: Int,
        val materialsFailed: Int,
        val material404Count: Int,
        val teleportCyclesCompleted: Int,
        val teleportCount: Int,
        val teleportTotalDurationMs: Long,
        val teleportAvgDurationMs: Long,
        val teleportTextureFetches: Int,
        val teleportDistinctTexturesSeen: Int,
        val teleportCacheEvictions: Int,
        val totalAsset404Count: Int,
        val heapUsedBeforeMb: Double,
        val heapUsedAfterMb: Double,
        val heapDeltaMb: Double,
    )

    private data class ProfilePerformanceBounds(
        val maxLoginDurationMs: Long,
        val maxStreamSettleDurationMs: Long,
        val maxPrimGeometryBuildMs: Long,
        val maxTextureDecodeTotalMs: Long,
        val maxMeshDecodeTotalMs: Long,
        val maxSculptDecodeTotalMs: Long,
        val maxTeleportAvgDurationMs: Long,
        val maxHeapDeltaMb: Double,
    )

    private fun boundsForProfile(profile: String): ProfilePerformanceBounds = when (profile) {
        "sparse-baseline" -> ProfilePerformanceBounds(
            maxLoginDurationMs = 7_500L,
            maxStreamSettleDurationMs = 16_500L,
            maxPrimGeometryBuildMs = 1_000L,
            maxTextureDecodeTotalMs = 6_000L,
            maxMeshDecodeTotalMs = 4_500L,
            maxSculptDecodeTotalMs = 2_000L,
            maxTeleportAvgDurationMs = 0L,
            maxHeapDeltaMb = 192.0,
        )

        "dense-pbr" -> ProfilePerformanceBounds(
            maxLoginDurationMs = 9_000L,
            maxStreamSettleDurationMs = 24_000L,
            maxPrimGeometryBuildMs = 2_000L,
            maxTextureDecodeTotalMs = 18_000L,
            maxMeshDecodeTotalMs = 12_000L,
            maxSculptDecodeTotalMs = 4_500L,
            maxTeleportAvgDurationMs = 0L,
            maxHeapDeltaMb = 384.0,
        )

        "crowded-avatars" -> ProfilePerformanceBounds(
            maxLoginDurationMs = 30_000L,
            maxStreamSettleDurationMs = 21_000L,
            maxPrimGeometryBuildMs = 1_500L,
            maxTextureDecodeTotalMs = 12_000L,
            maxMeshDecodeTotalMs = 9_000L,
            maxSculptDecodeTotalMs = 3_500L,
            maxTeleportAvgDurationMs = 0L,
            maxHeapDeltaMb = 384.0,
        )

        "teleport-churn" -> ProfilePerformanceBounds(
            maxLoginDurationMs = 9_000L,
            maxStreamSettleDurationMs = 19_500L,
            maxPrimGeometryBuildMs = 1_500L,
            maxTextureDecodeTotalMs = 13_500L,
            maxMeshDecodeTotalMs = 7_500L,
            maxSculptDecodeTotalMs = 3_500L,
            maxTeleportAvgDurationMs = 12_000L,
            maxHeapDeltaMb = 384.0,
        )

        else -> ProfilePerformanceBounds(
            maxLoginDurationMs = 15_000L,
            maxStreamSettleDurationMs = 30_000L,
            maxPrimGeometryBuildMs = 3_000L,
            maxTextureDecodeTotalMs = 20_000L,
            maxMeshDecodeTotalMs = 15_000L,
            maxSculptDecodeTotalMs = 6_000L,
            maxTeleportAvgDurationMs = 15_000L,
            maxHeapDeltaMb = 384.0,
        )
    }

    private data class AccountCredential(
        val name: String,
        val password: String,
    )

    private class ConnectedAccount(
        val credential: AccountCredential,
        val http: UrlConnectionHttp,
        val scope: CoroutineScope,
        val session: ViewerSession,
    )

    private val prettyJson = Json { prettyPrint = true }
    private val compactJson = Json { prettyPrint = false }

    private fun parseAccounts(): List<AccountCredential> {
        val raw = System.getenv("OPENSIM_ACCOUNTS")?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            val parsed =
                raw
                    .split(';')
                    .mapNotNull { entry ->
                        val idx = entry.indexOf(':')
                        if (idx <= 0) return@mapNotNull null
                        val name = entry.substring(0, idx).trim()
                        val pass = entry.substring(idx + 1).trim()
                        if (name.isNotEmpty() && pass.isNotEmpty()) AccountCredential(name, pass) else null
                    }
            if (parsed.isNotEmpty()) return parsed
        }
        val user = System.getenv("OPENSIM_USER") ?: "Linky Tester"
        val pass = System.getenv("OPENSIM_PASSWORD") ?: "testpass1"
        return listOf(AccountCredential(user, pass))
    }

    private fun parseRegions(): List<String> {
        val raw = System.getenv("OPENSIM_REGIONS")?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            val parsed = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (parsed.isNotEmpty()) return parsed
        }
        val region = System.getenv("OPENSIM_REGION")?.trim().takeIf { !it.isNullOrEmpty() } ?: "Test Isle"
        return listOf(region)
    }

    private suspend fun <T> eventually(
        timeoutMs: Long = 30_000,
        what: String,
        f: () -> T?,
    ): T {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            f()?.let { return it }
            delay(50)
        }
        throw AssertionError("timed out waiting for $what")
    }

    private suspend fun loginPatiently(
        http: UrlConnectionHttp,
        url: String,
        account: AccountCredential,
        startRegion: String,
    ): LoginResult {
        val end = System.currentTimeMillis() + 120_000
        while (true) {
            try {
                return LoginClient.login(
                    http,
                    LoginRequest(
                        grid = Grid("opensim-local", "Local OpenSim", url),
                        username = account.name,
                        password = account.password,
                        start = "uri:$startRegion&128&128&35",
                        deviceId = "workload-bench-${account.name.replace(' ', '_')}",
                    ),
                )
            } catch (e: LoginFailure) {
                if (!e.message.contains("already logged in") || System.currentTimeMillis() > end) throw e
                delay(3_000)
            }
        }
    }

    private suspend fun settleScene(
        session: ViewerSession,
        minStableSeconds: Int = 4,
        maxWaitMs: Long = 60_000,
    ): Long {
        val t0 = System.currentTimeMillis()
        var last = -1
        var stable = 0
        while (stable < minStableSeconds && System.currentTimeMillis() - t0 < maxWaitMs) {
            delay(1_000)
            val current = session.scene.size
            if (current == last && current > 0) {
                stable++
            } else {
                stable = 0
                last = current
            }
        }
        return System.currentTimeMillis() - t0
    }

    private fun extractDistinctTextures(objs: List<SimObject>): List<UUID> {
        val ids = LinkedHashSet<UUID>()
        for (o in objs) {
            o.textures?.let { te ->
                ids += te.default.textureId
                for (i in 0 until 8) ids += te.face(i).textureId
            }
        }
        return ids.filter { it != FaceAppearance.BLANK_ID && it != FaceAppearance.NULL_ID }
    }

    private fun is404(t: Throwable?): Boolean {
        val msg = t?.message ?: return false
        return msg.contains("404")
    }

    private fun heapUsedMb(): Double {
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()).toDouble() / (1024.0 * 1024.0)
    }

    private fun round2(v: Double): Double = kotlin.math.round(v * 100.0) / 100.0

    @Test
    fun runWorkloadProfileBenchmark() = runBlocking {
        val url = System.getenv("OPENSIM_LOGIN_URL")
        val profile = System.getenv("OPENSIM_WORKLOAD_PROFILE")?.trim().orEmpty()
        assumeTrue("OPENSIM_LOGIN_URL not set", !url.isNullOrBlank())
        assumeTrue("OPENSIM_WORKLOAD_PROFILE not set", profile.isNotEmpty())

        val seed = System.getenv("OPENSIM_WORKLOAD_SEED")?.toLongOrNull() ?: 1337L
        val regions = parseRegions()
        val accounts = parseAccounts()
        val startRegion = regions.first()
        val heapBefore = heapUsedMb()
        val bounds = boundsForProfile(profile)
        val recorder = LiveLatencyRecorder(suite = "OpenSimWorkloadBenchmarkTest", testName = profile)

        val accountsToConnect =
            if (profile == "crowded-avatars") {
                accounts
            } else {
                accounts.take(1)
            }

        val connected = ArrayList<ConnectedAccount>()
        val geoFailures = ArrayList<String>()

        try {
            val loginStart = System.currentTimeMillis()
            for (account in accountsToConnect) {
                val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                val loginResult = loginPatiently(http, url!!, account, startRegion)
                session.connect(loginResult)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                val _ = eventually(what = "region handshake for ${account.name}") {
                    session.region.value?.takeIf { !it.name.isNullOrEmpty() }
                }
                connected += ConnectedAccount(account, http, scope, session)
            }
            val loginDurationMs = System.currentTimeMillis() - loginStart
            val defaultLoginBudgetMs =
                if (profile == "crowded-avatars") {
                    recorder.budgets.loginMs * accountsToConnect.size
                } else {
                    recorder.budgets.loginMs
                }
            val loginBudgetMs = maxOf(defaultLoginBudgetMs, bounds.maxLoginDurationMs)
            recorder.recordOperation("login", loginDurationMs, loginBudgetMs)

            val primary = connected.first()
            val s = primary.session
            val _ = recorder.measure("capabilities", recorder.budgets.capabilitiesMs) {
                eventually(what = "capabilities") { s.capabilities.value.takeIf { "GetTexture" in it } }
            }

            if (profile == "crowded-avatars") {
                // Wait until the primary observer sees all connected avatars in the scene.
                val _ =
                    eventually(timeoutMs = 45_000, what = "all ${connected.size} avatars visible in scene") {
                        val count = s.scene.snapshot().count { it.isAvatar }
                        count.takeIf { it >= connected.size }
                    }
            }

            val streamSettleMs = settleScene(s)
            recorder.recordOperation(
                "object_streaming",
                streamSettleMs,
                maxOf(recorder.budgets.objectStreamingMs, bounds.maxStreamSettleDurationMs),
            )
            val allObjects = s.scene.snapshot()
            val avatars = allObjects.filter { it.isAvatar }
            val nonAvatars = allObjects.filter { !it.isAvatar }
            val animeshObjects = nonAvatars.filter { it.isAnimesh }
            val pbrObjects = nonAvatars.filter { it.materialIds.isNotEmpty() }

            // Build prim geometry for all plain prims
            var primTriangles = 0L
            val geoStartNs = System.nanoTime()
            for (o in nonAvatars) {
                if (o.sculpt != null) continue
                try {
                    primTriangles += PrimVolume.build(o.params).faces.sumOf { it.indices.size / 3 }
                } catch (e: Exception) {
                    geoFailures += "${o.localId}: $e"
                }
            }
            val primGeometryBuildMs = (System.nanoTime() - geoStartNs) / 1_000_000L
            recorder.recordOperation(
                "prim_geometry",
                primGeometryBuildMs,
                maxOf(recorder.budgets.primGeometryMs, bounds.maxPrimGeometryBuildMs),
            )

            // Fetch and decode all textures, meshes, sculpts, and echoed PBR materials
            val texIds = extractDistinctTextures(nonAvatars)
            val meshIds = nonAvatars.mapNotNull { it.sculpt?.takeIf { sc -> sc.kind == SculptKind.MESH }?.assetId }.distinct()
            val sculptObjs = nonAvatars.filter { it.sculpt != null && it.sculpt.kind == SculptKind.SCULPT }
            val sculptIds = sculptObjs.map { it.sculpt!!.assetId }.distinct()
            val materialIds = nonAvatars.flatMap { it.materialIds }.distinct()

            val textures = TextureFetcher(primary.http, primary.scope, { s.capabilities.value["GetTexture"] })
            val meshes = MeshFetcher(primary.http, primary.scope, { s.capabilities.value["GetMesh2"] ?: s.capabilities.value["GetMesh"] })
            val sculpts = SculptFetcher(primary.http, primary.scope, { s.capabilities.value["GetTexture"] })
            val materials = MaterialFetcher(primary.http, primary.scope, { s.capabilities.value["ViewerAsset"] })

            val texStartMs = System.currentTimeMillis()
            texIds.forEach { val _ = textures.request(it) }
            eventually(timeoutMs = 120_000, what = "all ${texIds.size} textures decoded") {
                Unit.takeIf { texIds.all { textures.peek(it) != null || textures.failure(it) != null } }
            }
            val texDecodeMs = System.currentTimeMillis() - texStartMs
            val texBudgetMs = maxOf(recorder.budgets.getTextureMs, bounds.maxTextureDecodeTotalMs)
            recorder.recordOperation("get_texture", texDecodeMs, texBudgetMs)

            val meshStartMs = System.currentTimeMillis()
            meshIds.forEach { val _ = meshes.request(it) }
            eventually(timeoutMs = 120_000, what = "all ${meshIds.size} meshes decoded") {
                Unit.takeIf { meshIds.all { meshes.peek(it) != null || meshes.failure(it) != null } }
            }
            val meshDecodeMs = System.currentTimeMillis() - meshStartMs
            val meshBudgetMs = maxOf(recorder.budgets.getMesh2Ms, bounds.maxMeshDecodeTotalMs)
            recorder.recordOperation("get_mesh2", meshDecodeMs, meshBudgetMs)

            val sculptStartMs = System.currentTimeMillis()
            sculptIds.forEach { val _ = sculpts.request(it) }
            eventually(timeoutMs = 120_000, what = "all ${sculptIds.size} sculpts decoded") {
                Unit.takeIf { sculptIds.all { sculpts.peek(it) != null || sculpts.failure(it) != null } }
            }
            for (o in sculptObjs) {
                val sc = o.sculpt ?: continue
                val img = sculpts.peek(sc.assetId)
                if (img != null) {
                    val built = Sculpt.build(img, sc.type)
                    assertTrue("Sculpt ${sc.assetId} must produce vertices", built.vertexCount > 0)
                }
            }
            val sculptDecodeMs = System.currentTimeMillis() - sculptStartMs
            val sculptBudgetMs = maxOf(recorder.budgets.sculptFetchMs, bounds.maxSculptDecodeTotalMs)
            recorder.recordOperation("sculpt_fetch", sculptDecodeMs, sculptBudgetMs)

            var matDecodeMs = 0L
            if (materialIds.isNotEmpty()) {
                val matStartMs = System.currentTimeMillis()
                materialIds.forEach { val _ = materials.request(it) }
                eventually(timeoutMs = 60_000, what = "all ${materialIds.size} materials decoded") {
                    Unit.takeIf { materialIds.all { materials.peek(it) != null || materials.failure(it) != null } }
                }
                matDecodeMs = System.currentTimeMillis() - matStartMs
                recorder.recordOperation("viewer_asset", matDecodeMs, recorder.budgets.viewerAssetMs)
            }
            val viewerAssetBudgetMs = if (materialIds.isNotEmpty()) recorder.budgets.viewerAssetMs else 0L
            recorder.recordOperation(
                "asset_fetch",
                texDecodeMs + meshDecodeMs + sculptDecodeMs + matDecodeMs,
                maxOf(
                    recorder.budgets.assetFetchMs,
                    texBudgetMs + meshBudgetMs + sculptBudgetMs + viewerAssetBudgetMs,
                ),
            )

            val texDecoded = texIds.count { textures.peek(it) != null }
            val texFailed = texIds.count { textures.failure(it) != null }
            val tex404 = texIds.count { is404(textures.failure(it)) }

            val meshDecoded = meshIds.count { meshes.peek(it) != null }
            val meshFailed = meshIds.count { meshes.failure(it) != null }
            val mesh404 = meshIds.count { is404(meshes.failure(it)) }
            val meshTriangles =
                meshIds.sumOf { id ->
                    meshes.peek(id)?.faces?.sumOf { f -> (f.indices.size / 3).toLong() } ?: 0L
                }
            val riggedMeshesDecoded =
                meshIds.count { id ->
                    val decoded = meshes.peek(id)
                    decoded != null && decoded.hasSkin && decoded.skin != null
                }
            var multiLodVerifiedCount = 0
            if (profile == "dense-pbr") {
                for (id in meshIds) {
                    val hi = meshes.peek(id, preferredLod = "high_lod")
                    val lo = meshes.peek(id, preferredLod = "low_lod")
                    if (hi != null && lo != null && hi.lod == "high_lod" && lo.lod == "low_lod") {
                        multiLodVerifiedCount++
                    }
                }
            }

            val sculptDecoded = sculptIds.count { sculpts.peek(it) != null }
            val sculptFailed = sculptIds.count { sculpts.failure(it) != null }
            val sculpt404 = sculptIds.count { is404(sculpts.failure(it)) }

            val matDecoded = materialIds.count { materials.peek(it) != null }
            val matFailed = materialIds.count { materials.failure(it) != null }
            val mat404 = materialIds.count { is404(materials.failure(it)) }

            recorder.recordTypedAssetCompletion("get_texture", requested = texIds.size, decoded = texDecoded, failed = texFailed)
            recorder.recordTypedAssetCompletion("get_mesh2", requested = meshIds.size, decoded = meshDecoded, failed = meshFailed)
            recorder.recordTypedAssetCompletion("sculpt_fetch", requested = sculptIds.size, decoded = sculptDecoded, failed = sculptFailed)
            if (materialIds.isNotEmpty()) {
                recorder.recordTypedAssetCompletion("viewer_asset", requested = materialIds.size, decoded = matDecoded, failed = matFailed)
            }
            recorder.recordAssetCompletion(
                requested = texIds.size + meshIds.size + sculptIds.size + materialIds.size,
                decoded = texDecoded + meshDecoded + sculptDecoded + matDecoded,
                failed = texFailed + meshFailed + sculptFailed + matFailed,
            )

            // Multi-region teleport & bounded texture cache turnover benchmark
            var teleportCyclesCompleted = 0
            var teleportCount = 0
            var teleportTotalDurationMs = 0L
            val teleportDurationsMs = ArrayList<Long>()
            var teleportTextureFetches = 0
            var teleportCacheEvictions = 0
            var teleportTex404 = 0
            var teleportTexFailed = 0
            val teleportDistinctTextures = LinkedHashSet<UUID>()

            if (profile == "teleport-churn" && regions.size >= 2) {
                // Tightly bounded decoded cache (768 KB) holds ~1 region's texture set and forces
                // LRU eviction across multi-region texture sets during teleport cycles.
                val churnFetcher =
                    TextureFetcher(
                        http = primary.http,
                        scope = primary.scope,
                        capability = { s.capabilities.value["GetTexture"] },
                        maxDecodedCacheBytes = 768L * 1024L,
                    )
                val previouslyCached = LinkedHashSet<UUID>()
                val cycles = 2

                suspend fun sampleCurrentRegionTextures() {
                    val _ = settleScene(s, minStableSeconds = 3, maxWaitMs = 30_000)
                    val regionTexIds = extractDistinctTextures(s.scene.snapshot().filter { !it.isAvatar })
                    regionTexIds.forEach { val _ = churnFetcher.request(it) }
                    eventually(timeoutMs = 90_000, what = "region textures in ${s.region.value?.name}") {
                        Unit.takeIf { churnFetcher.pending == 0 }
                    }
                    teleportTextureFetches += regionTexIds.size
                    teleportDistinctTextures += regionTexIds
                    teleportTexFailed += regionTexIds.count { churnFetcher.failure(it) != null }
                    teleportTex404 += regionTexIds.count { is404(churnFetcher.failure(it)) }

                    // Count how many previously-cached textures were evicted by loading this region's textures.
                    val evictedNow = previouslyCached.count { it !in regionTexIds && churnFetcher.peek(it) == null }
                    teleportCacheEvictions += evictedNow
                    previouslyCached.clear()
                    for (id in regionTexIds) {
                        if (churnFetcher.peek(id) != null) previouslyCached += id
                    }
                }

                // Sample initial region before teleporting
                sampleCurrentRegionTextures()

                val route = regions.drop(1) + regions.first()
                repeat(cycles) {
                    for (targetRegion in route) {
                        val tpStart = System.currentTimeMillis()
                        s.teleport(targetRegion, 128f, 128f, 35f)
                        val _ =
                            eventually(timeoutMs = 60_000, what = "arrival in $targetRegion") {
                                s.region.value?.takeIf { it.name == targetRegion }
                            }
                        val _ =
                            eventually(timeoutMs = 30_000, what = "GetTexture capability in $targetRegion") {
                                s.capabilities.value.takeIf { "GetTexture" in it }
                            }
                        val tpElapsed = System.currentTimeMillis() - tpStart
                        teleportTotalDurationMs += tpElapsed
                        teleportDurationsMs += tpElapsed
                        teleportCount++
                        recorder.recordCircuit(s.currentCircuit)
                        sampleCurrentRegionTextures()
                    }
                    teleportCyclesCompleted++
                }
            }

            if (teleportCount > 0) {
                recorder.recordOperation(
                    name = "inter_region_teleport",
                    elapsedMs = teleportTotalDurationMs / teleportCount,
                    budgetMs = maxOf(recorder.budgets.interRegionTeleportMs, bounds.maxTeleportAvgDurationMs),
                    samplesMs = teleportDurationsMs,
                )
            }
            recorder.recordCircuit(s.currentCircuit)

            val heapAfter = heapUsedMb()
            val total404 = tex404 + mesh404 + sculpt404 + mat404 + teleportTex404

            val report =
                WorkloadBenchmarkReport(
                    profile = profile,
                    seed = seed,
                    regions = regions,
                    accountsProvisioned = accounts.size,
                    accountsConnected = connected.size,
                    loginDurationMs = loginDurationMs,
                    streamSettleDurationMs = streamSettleMs,
                    sceneObjectsTotal = allObjects.size,
                    avatarObjectsCount = avatars.size,
                    nonAvatarObjectsCount = nonAvatars.size,
                    rootObjectsCount = nonAvatars.count { it.parentId == 0L },
                    childObjectsCount = nonAvatars.count { it.parentId != 0L },
                    animeshObjectsCount = animeshObjects.size,
                    pbrMaterialObjectsCount = pbrObjects.size,
                    primGeometryBuildMs = primGeometryBuildMs,
                    primTriangles = primTriangles,
                    primGeometryFailures = geoFailures.size,
                    texturesRequested = texIds.size,
                    texturesDecoded = texDecoded,
                    texturesFailed = texFailed + teleportTexFailed,
                    texture404Count = tex404 + teleportTex404,
                    textureDecodeTotalMs = texDecodeMs,
                    meshesRequested = meshIds.size,
                    meshesDecoded = meshDecoded,
                    meshesFailed = meshFailed,
                    mesh404Count = mesh404,
                    meshDecodeTotalMs = meshDecodeMs,
                    meshTriangles = meshTriangles,
                    riggedMeshesDecoded = riggedMeshesDecoded,
                    multiLodVerifiedCount = multiLodVerifiedCount,
                    sculptsRequested = sculptIds.size,
                    sculptsDecoded = sculptDecoded,
                    sculptsFailed = sculptFailed,
                    sculpt404Count = sculpt404,
                    sculptDecodeTotalMs = sculptDecodeMs,
                    materialsRequested = materialIds.size,
                    materialsDecoded = matDecoded,
                    materialsFailed = matFailed,
                    material404Count = mat404,
                    teleportCyclesCompleted = teleportCyclesCompleted,
                    teleportCount = teleportCount,
                    teleportTotalDurationMs = teleportTotalDurationMs,
                    teleportAvgDurationMs = if (teleportCount > 0) teleportTotalDurationMs / teleportCount else 0L,
                    teleportTextureFetches = teleportTextureFetches,
                    teleportDistinctTexturesSeen = teleportDistinctTextures.size,
                    teleportCacheEvictions = teleportCacheEvictions,
                    totalAsset404Count = total404,
                    heapUsedBeforeMb = round2(heapBefore),
                    heapUsedAfterMb = round2(heapAfter),
                    heapDeltaMb = round2(heapAfter - heapBefore),
                )

            val reportPath = System.getenv("OPENSIM_WORKLOAD_REPORT")?.trim().orEmpty()
            if (reportPath.isNotEmpty()) {
                val file = File(reportPath)
                file.parentFile?.let { parent ->
                    if (!parent.exists()) {
                        val _ = parent.mkdirs()
                    }
                }
                file.writeText(prettyJson.encodeToString(report) + "\n")
            }

            println("LIVE_BENCHMARK_JSON ${compactJson.encodeToString(report)}")
            println(
                "LIVE_BENCHMARK profile=$profile objects=${report.sceneObjectsTotal} avatars=${report.avatarObjectsCount} " +
                    "tex=${report.texturesDecoded}/${report.texturesRequested} mesh=${report.meshesDecoded}/${report.meshesRequested} " +
                    "sculpt=${report.sculptsDecoded}/${report.sculptsRequested} 404s=${report.totalAsset404Count} " +
                    "tpCycles=${report.teleportCyclesCompleted} tpEvictions=${report.teleportCacheEvictions}",
            )

            // Universal assertions across all four canonical profiles
            assertTrue("Prim geometry failures: ${geoFailures.take(5)}", geoFailures.isEmpty())
            assertEquals("Expected zero HTTP 404 asset responses", 0, report.totalAsset404Count)
            assertEquals("Expected zero texture decode failures", 0, report.texturesFailed)
            assertEquals("Expected zero mesh decode failures", 0, report.meshesFailed)
            assertEquals("Expected zero sculpt decode failures", 0, report.sculptsFailed)
            assertTrue("Expected at least 1 avatar object in scene", report.avatarObjectsCount >= 1)

            // Explicit timing and heap delta gates across all four canonical profiles
            assertTrue(
                "[$profile] loginDurationMs ${report.loginDurationMs}ms exceeded ceiling ${bounds.maxLoginDurationMs}ms",
                report.loginDurationMs <= bounds.maxLoginDurationMs,
            )
            assertTrue(
                "[$profile] streamSettleDurationMs ${report.streamSettleDurationMs}ms exceeded ceiling ${bounds.maxStreamSettleDurationMs}ms",
                report.streamSettleDurationMs <= bounds.maxStreamSettleDurationMs,
            )
            assertTrue(
                "[$profile] primGeometryBuildMs ${report.primGeometryBuildMs}ms exceeded ceiling ${bounds.maxPrimGeometryBuildMs}ms",
                report.primGeometryBuildMs <= bounds.maxPrimGeometryBuildMs,
            )
            assertTrue(
                "[$profile] textureDecodeTotalMs ${report.textureDecodeTotalMs}ms exceeded ceiling ${bounds.maxTextureDecodeTotalMs}ms",
                report.textureDecodeTotalMs <= bounds.maxTextureDecodeTotalMs,
            )
            assertTrue(
                "[$profile] meshDecodeTotalMs ${report.meshDecodeTotalMs}ms exceeded ceiling ${bounds.maxMeshDecodeTotalMs}ms",
                report.meshDecodeTotalMs <= bounds.maxMeshDecodeTotalMs,
            )
            assertTrue(
                "[$profile] sculptDecodeTotalMs ${report.sculptDecodeTotalMs}ms exceeded ceiling ${bounds.maxSculptDecodeTotalMs}ms",
                report.sculptDecodeTotalMs <= bounds.maxSculptDecodeTotalMs,
            )
            if (report.teleportCount > 0) {
                assertTrue(
                    "[$profile] teleportAvgDurationMs ${report.teleportAvgDurationMs}ms exceeded ceiling ${bounds.maxTeleportAvgDurationMs}ms",
                    report.teleportAvgDurationMs <= bounds.maxTeleportAvgDurationMs,
                )
            }
            assertTrue(
                "[$profile] heapDeltaMb ${report.heapDeltaMb}MiB exceeded ceiling ${bounds.maxHeapDeltaMb}MiB",
                report.heapDeltaMb <= bounds.maxHeapDeltaMb,
            )

            // Profile-specific assertions
            when (profile) {
                "sparse-baseline" -> {
                    assertTrue("Expected low-object baseline scene", report.nonAvatarObjectsCount in 10..40)
                    assertTrue("Expected baseline textures decoded", report.texturesDecoded >= 3)
                }

                "dense-pbr" -> {
                    assertTrue("Expected high-density scene (>= 120 prims), got ${report.nonAvatarObjectsCount}", report.nonAvatarObjectsCount >= 120)
                    assertTrue("Expected multi-LOD meshes decoded", report.multiLodVerifiedCount >= 4)
                    assertTrue("Expected sculpt decoded", report.sculptsDecoded >= 1)
                }

                "crowded-avatars" -> {
                    assertTrue("Expected > 4 active accounts connected, got ${report.accountsConnected}", report.accountsConnected > 4)
                    assertTrue("Expected >= 5 avatar objects measured in scene, got ${report.avatarObjectsCount}", report.avatarObjectsCount >= 5)
                    assertTrue("Expected rigged meshes decoded, got ${report.riggedMeshesDecoded}", report.riggedMeshesDecoded >= 1)
                }

                "teleport-churn" -> {
                    assertTrue("Expected >= 2 teleport cycles completed", report.teleportCyclesCompleted >= 2)
                    assertTrue("Expected distinct textures across multiple regions (>= 50), got ${report.teleportDistinctTexturesSeen}", report.teleportDistinctTexturesSeen >= 50)
                    assertTrue("Expected bounded cache turnover/evictions > 0, got ${report.teleportCacheEvictions}", report.teleportCacheEvictions > 0)
                }
            }
        } finally {
            connected.firstOrNull()?.let { recorder.recordCircuit(it.session.currentCircuit) }
            for (account in connected.asReversed()) {
                val _ = runCatching { account.session.logout() }
                account.scope.cancel()
            }
            val _ = recorder.writeReportIfNeeded()
        }
        val _ = recorder.finishAndEnforce()
    }
}
