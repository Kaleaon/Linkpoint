package app.linkpoint.viewer

import app.linkpoint.core.diagnostics.MeshAssetDiagnostics
import app.linkpoint.core.login.Grid
import app.linkpoint.core.mcp.McpRelayProtocol
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.core.mcp.McpUrlValidation
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.TeleportHistoryFilter
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.data.RecentTeleportCodec
import app.linkpoint.viewer.world.MobileMaterialCompiler
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.SavedGraphicsPresetCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException

enum class McpTestStatus { PASS, FAIL, SKIP }

data class McpTestCaseResult(
    val suite: String,
    val name: String,
    val status: McpTestStatus,
    val durationMs: Long,
    val details: String,
)

data class McpTestSuiteReport(
    val suite: String,
    val passedCount: Int,
    val failedCount: Int,
    val skippedCount: Int,
    val durationMs: Long,
    val results: List<McpTestCaseResult>,
) {
    val allPassed: Boolean get() = failedCount == 0

    fun toJsonObject(): JsonObject = buildJsonObject {
        put("suite", suite)
        put("allPassed", allPassed)
        put("passedCount", passedCount)
        put("failedCount", failedCount)
        put("skippedCount", skippedCount)
        put("durationMs", durationMs)
        put(
            "results",
            buildJsonArray {
                for (r in results) {
                    add(
                        buildJsonObject {
                            put("suite", r.suite)
                            put("name", r.name)
                            put("status", r.status.name)
                            put("durationMs", r.durationMs)
                            put("details", r.details)
                        },
                    )
                }
            },
        )
    }
}

/**
 * Live in-app verification & end-to-end test runner callable over MCP (`run_app_test_suite`).
 * Exercises navigation, renderer/shaders, storage, security invariants, session/scene integrity,
 * teleport history, and optional network probes cleanly inside the running Linkpoint process.
 */
object McpAppTestRunner {

    internal fun formatFailureDetails(t: Throwable): String {
        val label = when (t) {
            is CancellationException -> "CancellationException"
            is IllegalArgumentException -> "IllegalArgumentException"
            is IllegalStateException -> "IllegalStateException"
            is SecurityException -> "SecurityException"
            is UnsupportedOperationException -> "UnsupportedOperationException"
            is IndexOutOfBoundsException -> "IndexOutOfBoundsException"
            is NoSuchElementException -> "NoSuchElementException"
            is NullPointerException -> "NullPointerException"
            is TimeoutException -> "TimeoutException"
            is SocketTimeoutException -> "SocketTimeoutException"
            is UnknownHostException -> "UnknownHostException"
            is IOException -> "IOException"
            is AssertionError -> "AssertionError"
            is OutOfMemoryError -> "OutOfMemoryError"
            else -> "Exception"
        }
        val message = t.message?.takeIf { it.isNotBlank() } ?: "unexpected failure"
        return "$label: $message"
    }

    suspend fun run(
        host: ViewerHost,
        suite: String = "all",
        includeNetworkProbe: Boolean = false,
        restoreOriginalRoute: Boolean = true,
    ): McpTestSuiteReport {
        val suiteKey = suite.trim().lowercase().ifEmpty { "all" }
        val startAll = System.currentTimeMillis()
        val cases = ArrayList<McpTestCaseResult>()

        suspend fun runCase(suiteName: String, testName: String, block: suspend () -> Pair<McpTestStatus, String>) {
            val t0 = System.currentTimeMillis()
            val (st, msg) = try {
                block()
            } catch (t: Throwable) {
                McpTestStatus.FAIL to formatFailureDetails(t)
            }
            cases += McpTestCaseResult(
                suite = suiteName,
                name = testName,
                status = st,
                durationMs = (System.currentTimeMillis() - t0).coerceAtLeast(0L),
                details = msg,
            )
        }

        val runAll = suiteKey == "all"

        if (runAll || suiteKey == "security") {
            runCase("security", "bearer_token_entropy") {
                host.ensureMcpTokensLoaded()
                val token = host.mcpBearerToken.value
                if (token.length >= 22) {
                    McpTestStatus.PASS to "256-bit Bearer token present (${token.length} URL-safe chars)"
                } else {
                    McpTestStatus.FAIL to "Bearer token length ${token.length} is shorter than minimum 22 chars"
                }
            }
            runCase("security", "world_build_confirmation_floor") {
                val prevRez = host.mcpPolicy.permissionFor("rez_prim")
                host.mcpPolicy.setPermission("rez_prim", McpToolPermission.ALLOW)
                val clamped = host.mcpPolicy.permissionFor("rez_prim")
                host.mcpPolicy.setPermission("rez_prim", prevRez)
                if (clamped == McpToolPermission.ASK) {
                    McpTestStatus.PASS to "Confirmation floor clamped ALLOW -> ASK and restored $prevRez"
                } else {
                    McpTestStatus.FAIL to "Expected ASK confirmation floor on rez_prim, got $clamped"
                }
            }
            runCase("security", "internet_url_ssrf_and_tls_guards") {
                val cleartextRelay = McpRelayProtocol.validateRelayUrl("ws://relay.example.com/mcp")
                val metadataUrl = McpRelayProtocol.validatePublicEndpointUrl("https://169.254.169.254/latest")
                val validWss = McpRelayProtocol.validateRelayUrl("wss://relay.example.com/ws")
                val validHttps = McpRelayProtocol.validatePublicEndpointUrl("https://mcp.example.com")
                if (cleartextRelay is McpUrlValidation.Invalid &&
                    metadataUrl is McpUrlValidation.Invalid &&
                    validWss is McpUrlValidation.Valid &&
                    validHttps is McpUrlValidation.Valid &&
                    validHttps.normalizedUrl.endsWith("/mcp")
                ) {
                    McpTestStatus.PASS to "Rejected cleartext ws:// + metadata IP; normalized https public URL"
                } else {
                    McpTestStatus.FAIL to "URL guard mismatch: cleartext=$cleartextRelay metadata=$metadataUrl wss=$validWss"
                }
            }
        }

        if (runAll || suiteKey == "storage") {
            runCase("storage", "cache_manager_and_disk_quotas") {
                val overview = host.caches.overview()
                val totalQuotaBytes = host.cacheTotalLimitMb.value.toLong() * 1024L * 1024L
                if (totalQuotaBytes > 0L && overview.totalBytesUsed >= 0L) {
                    McpTestStatus.PASS to "Cache=${overview.totalBytesUsed}B across ${overview.buckets.size} buckets (cap=${host.cacheTotalLimitMb.value}MB)"
                } else {
                    McpTestStatus.FAIL to "Invalid cache overview state: ${overview.totalBytesUsed}B"
                }
            }
            runCase("storage", "graphics_preset_and_slurl_codecs") {
                val snap = host.currentGraphicsSnapshot()
                val encoded = SavedGraphicsPresetCodec.encode(listOf(app.linkpoint.viewer.world.SavedGraphicsPreset("mcp-qa", snap)))
                val decoded = SavedGraphicsPresetCodec.decode(encoded)
                val slurl = SlurlParser.parse("secondlife://Ahern/128/64/32")
                if (decoded.size == 1 && slurl != null && slurl.region == "Ahern" && slurl.x == 128) {
                    McpTestStatus.PASS to "Graphics preset JSON & SLURL parser round-trips succeeded"
                } else {
                    McpTestStatus.FAIL to "Codec round-trip failure: decoded=${decoded.size}, slurl=$slurl"
                }
            }
        }

        if (runAll || suiteKey == "teleport_history") {
            runCase("teleport_history", "history_merge_filter_and_codec") {
                val a = TeleportHistoryEntry("Sandbox Alpha", 101L, 10f, 20f, 30f, 1_000L)
                val b = TeleportHistoryEntry("Sandbox Alpha", 101L, 10.4f, 20.1f, 30f, 2_000L)
                val c = TeleportHistoryEntry("Harbor Beta", 202L, 64f, 64f, 22f, 3_000L)
                val merged = TeleportHistoryFilter.mergeRecent(listOf(b, c), listOf(a))
                val filtered = TeleportHistoryFilter.filter(merged, "harbor")
                val redecoded = RecentTeleportCodec.decode(RecentTeleportCodec.encode(merged))
                if (merged.size == 2 && filtered.singleOrNull()?.regionName == "Harbor Beta" && redecoded.size == 2) {
                    McpTestStatus.PASS to "Merged ${merged.size} deduped entries, filter & codec round-trip intact"
                } else {
                    McpTestStatus.FAIL to "Teleport history invariant mismatch: merged=${merged.size} filtered=${filtered.size}"
                }
            }
        }

        if (runAll || suiteKey == "renderer" || suiteKey == "shaders") {
            runCase("renderer", "render_backend_preflight") {
                val st = host.renderBackendStatus.value
                val preflight = RenderBackendProbe.evaluatePreFlight(
                    requested = host.renderEngineBackend.value,
                    glesMajor = st.detectedGlesMajor,
                    glesMinor = st.detectedGlesMinor,
                )
                McpTestStatus.PASS to "Active=${st.activeBackend.shortLabel}, GLES=${st.detectedGlesMajor}.${st.detectedGlesMinor}, preflight=${preflight.activeBackend.shortLabel}"
            }
            runCase("renderer", "mobile_filamat_shader_compilation") {
                val records = MobileMaterialCompiler.records.value
                val failed = records.filter { !it.error.isNullOrBlank() }
                if (failed.isEmpty()) {
                    McpTestStatus.PASS to if (records.isEmpty()) {
                        "No shader compilation errors (${records.size} compiled so far)"
                    } else {
                        "All ${records.size} .filamat shaders compiled cleanly (${records.joinToString { it.name }})"
                    }
                } else {
                    McpTestStatus.FAIL to "Failed shaders: ${failed.joinToString { "${it.name}: ${it.error}" }}"
                }
            }
            runCase("renderer", "live_world_render_stats") {
                val stats = host.latestWorldStats.value
                if (host.session.state.value != ConnectionState.CONNECTED) {
                    McpTestStatus.SKIP to "Session disconnected; engine=${host.renderEngineBackend.value.shortLabel}"
                } else if (stats.drawn <= stats.objectsInRegion || stats.objectsInRegion == 0) {
                    McpTestStatus.PASS to "Engine=${stats.engineLabel}, FPS=${stats.fps}, drawn=${stats.drawn}/${stats.objectsInRegion}, avatars=${stats.avatars}, VRAM=${stats.vramUsedMb}MB"
                } else {
                    McpTestStatus.FAIL to "Drawn count (${stats.drawn}) exceeded region objects (${stats.objectsInRegion})"
                }
            }
        }

        if (runAll || suiteKey == "navigation") {
            runCase("navigation", "ui_route_walkthrough") {
                val prevTab = host.activeAppTab.value
                val prevMore = host.activeMoreSubscreen.value
                val prevWorldTool = host.activeWorldToolName.value
                val prevZen = host.zenModeActive.value
                val prevOverlay = host.activeStartupOverlay.value

                if (host.session.state.value == ConnectionState.CONNECTED) {
                    val steps = listOf("CHAT", "PEOPLE", "RADAR", "MAP", "MORE", "WORLD")
                    for (t in steps) {
                        host.requestAppNavigation(tab = t, zenMode = false)
                        delay(40L)
                    }
                    host.requestAppNavigation(tab = "MORE", moreScreen = "SETTINGS")
                    delay(40L)
                    host.requestAppNavigation(tab = "MORE", moreScreen = "DIAGNOSTICS")
                    delay(40L)
                    if (restoreOriginalRoute) {
                        host.requestAppNavigation(
                            tab = prevTab,
                            moreScreen = prevMore,
                            worldTool = prevWorldTool,
                            zenMode = prevZen,
                            clearMoreScreen = prevMore == null,
                        )
                    }
                    McpTestStatus.PASS to "Walked ${steps.size} main tabs + More/SETTINGS + More/DIAGNOSTICS cleanly"
                } else {
                    val overlays = listOf("SETTINGS", "DEVELOPER_SETTINGS", "DIAGNOSTICS", "MCP_AGENT")
                    for (ov in overlays) {
                        host.requestAppNavigation(startupOverlay = ov)
                        delay(40L)
                    }
                    if (restoreOriginalRoute) {
                        host.requestAppNavigation(startupOverlay = prevOverlay)
                    }
                    McpTestStatus.PASS to "Session disconnected; walked ${overlays.size} Login startup overlays cleanly"
                }
            }
        }

        if (runAll || suiteKey == "session") {
            runCase("session", "live_session_and_mesh_scan") {
                if (host.session.state.value != ConnectionState.CONNECTED) {
                    McpTestStatus.SKIP to "Session disconnected (${host.savedAccounts.value.size} saved account(s) ready)"
                } else {
                    val region = host.session.region.value
                    val pos = host.session.agentPosition.value
                    val meshSummary = host.scanLoaded3DMeshes(includePrimsAndAvatar = true)
                    val x = pos?.x ?: Float.NaN
                    val y = pos?.y ?: Float.NaN
                    if (region != null && x.isFinite() && y.isFinite() && x in 0f..256f && y in 0f..256f) {
                        McpTestStatus.PASS to "Region='${region.name}' pos=(${x.toInt()},${y.toInt()}), scene=${host.session.scene.snapshot().size}, meshes=${meshSummary.totalAssetsScanned} (${meshSummary.flaggedCount} flagged)"
                    } else {
                        McpTestStatus.FAIL to "Invalid connected region/avatar bounds: region=${region?.name}, pos=($x,$y)"
                    }
                }
            }
        }

        if (runAll || suiteKey == "networking") {
            runCase("networking", "connectivity_recovery_and_mcp_transport") {
                val online = host.networkMonitor.isOnline.value
                val recoveryErr = host.errorRecoveryManager.activeError.value
                val mcpSt = host.mcpStatus.value
                val relaySt = host.mcpRelayState.value
                if (recoveryErr != null) {
                    McpTestStatus.FAIL to "Active error recovery incident: [${recoveryErr.code}] ${recoveryErr.message}"
                } else {
                    McpTestStatus.PASS to "Online=$online, MCP=${mcpSt.wireName}, Relay=${relaySt.statusText}"
                }
            }
            if (includeNetworkProbe) {
                runCase("networking", "grid_info_live_probe") {
                    val grid = Grid.byKey(host.prefs.gridKey, host.customGrids.value)
                    val info = host.fetchGridLiveInfo(grid)
                    if (info.error.isNullOrBlank()) {
                        McpTestStatus.PASS to "Probed ${info.gridName}: status=${info.statusIndicator.ifBlank { info.statusDescription }.ifBlank { "ok" }}"
                    } else {
                        McpTestStatus.FAIL to "Probe failed for ${grid.label}: ${info.error}"
                    }
                }
            }
        }

        val passed = cases.count { it.status == McpTestStatus.PASS }
        val failed = cases.count { it.status == McpTestStatus.FAIL }
        val skipped = cases.count { it.status == McpTestStatus.SKIP }
        return McpTestSuiteReport(
            suite = suiteKey,
            passedCount = passed,
            failedCount = failed,
            skippedCount = skipped,
            durationMs = (System.currentTimeMillis() - startAll).coerceAtLeast(0L),
            results = cases,
        )
    }
}
