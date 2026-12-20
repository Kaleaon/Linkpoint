package app.linkpoint.core

import app.linkpoint.core.net.Circuit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.util.Locale
import kotlin.math.ceil

@Serializable
data class OperationMetric(
    val name: String,
    val elapsedMs: Long,
    val p50Ms: Long? = null,
    val p95Ms: Long? = null,
    val budgetMs: Long? = null,
    val p50BudgetMs: Long? = null,
    val p95BudgetMs: Long? = null,
    val withinBudget: Boolean = true,
    val status: String? = null,
    val note: String? = null,
)

@Serializable
data class AssetCompletionMetric(
    val requested: Int,
    val decoded: Int,
    val failed: Int,
    val pending: Int,
    val completionRatio: Double,
    val minCompletionRatio: Double? = null,
    val withinBudget: Boolean = true,
)

@Serializable
data class BudgetViolation(
    val metric: String,
    val measured: String,
    val threshold: String,
    val message: String,
)

@Serializable
data class LiveLatencyReport(
    val suite: String,
    val testName: String,
    val timestampUtc: String,
    val enforcementMode: String,
    val status: String,
    val totalElapsedMs: Long,
    val lastPingRttMs: Long? = null,
    val packetLossRatio: Float? = null,
    val maxPingRttMs: Long? = null,
    val maxPacketLossRatio: Float? = null,
    val operations: List<OperationMetric> = emptyList(),
    val assets: AssetCompletionMetric? = null,
    val assetsByType: Map<String, AssetCompletionMetric> = emptyMap(),
    val budgetViolations: List<BudgetViolation> = emptyList(),
)

enum class BudgetEnforcementMode(val wireName: String) {
    WARN("warn"),
    STRICT("strict"),
}

data class LiveLatencyBudgets(
    val enforcementMode: BudgetEnforcementMode = BudgetEnforcementMode.WARN,
    val loginMs: Long = 5_000L,
    val regionHandshakeMs: Long = 5_000L,
    val terrainCompletionMs: Long = 8_000L,
    val capabilitiesMs: Long = 5_000L,
    val objectStreamingMs: Long = 10_000L,
    val bigObjectStreamingMs: Long = 120_000L,
    val primGeometryMs: Long = 3_000L,
    val assetFetchMs: Long = 12_000L,
    val bigAssetFetchMs: Long = 300_000L,
    val getTextureMs: Long = 8_000L,
    val getTextureP50Ms: Long = 1_500L,
    val getTextureP95Ms: Long = 4_000L,
    val getMesh2Ms: Long = 8_000L,
    val getMesh2P50Ms: Long = 1_500L,
    val getMesh2P95Ms: Long = 4_000L,
    val sculptFetchMs: Long = 6_000L,
    val viewerAssetMs: Long = 6_000L,
    val eventQueueDeliveryMs: Long = 5_000L,
    val eventQueueGetP50Ms: Long = 1_500L,
    val eventQueueGetP95Ms: Long = 4_000L,
    val aisOutfitMs: Long = 5_000L,
    val ais3P50Ms: Long = 1_500L,
    val ais3P95Ms: Long = 4_000L,
    val chatEchoMs: Long = 15_000L,
    val inventoryFetchMs: Long = 5_000L,
    val localTeleportMs: Long = 5_000L,
    val interRegionTeleportMs: Long = 45_000L,
    val borderCrossingMs: Long = 12_000L,
    val maxPingRttMs: Long = 150L,
    val maxPacketLossRatio: Float = 0.01f,
    val minAssetCompletionRatio: Double = 0.90,
    val minTextureCompletionRatio: Double = minAssetCompletionRatio,
    val minMeshCompletionRatio: Double = minAssetCompletionRatio,
    val minSculptCompletionRatio: Double = minAssetCompletionRatio,
    val minViewerAssetCompletionRatio: Double = minAssetCompletionRatio,
) {
    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()): LiveLatencyBudgets {
            fun envLong(vararg keys: String, default: Long): Long {
                for (key in keys) {
                    val parsed = env[key]?.trim()?.toLongOrNull()?.takeIf { it > 0L }
                    if (parsed != null) return parsed
                }
                return default
            }

            fun envFloat(vararg keys: String, default: Float): Float {
                for (key in keys) {
                    val parsed = env[key]?.trim()?.toFloatOrNull()?.takeIf { it >= 0f }
                    if (parsed != null) return parsed
                }
                return default
            }

            fun envDouble(vararg keys: String, default: Double): Double {
                for (key in keys) {
                    val parsed = env[key]?.trim()?.toDoubleOrNull()?.takeIf { it in 0.0..1.0 }
                    if (parsed != null) return parsed
                }
                return default
            }

            val modeRaw = (env["OPENSIM_BUDGET_MODE"] ?: env["OPENSIM_LATENCY_BUDGET_MODE"])
                ?.trim()
                ?.lowercase(Locale.ROOT)
            val strictFlag = env["OPENSIM_STRICT_BUDGETS"]?.trim()?.lowercase(Locale.ROOT)
            val mode = when {
                modeRaw in setOf("strict", "fail", "error", "1", "true") || strictFlag in setOf("1", "true") ->
                    BudgetEnforcementMode.STRICT

                else -> BudgetEnforcementMode.WARN
            }

            val minAssetRatio = envDouble(
                "OPENSIM_BUDGET_MIN_ASSET_COMPLETION_RATIO",
                "OPENSIM_BUDGET_ASSET_COMPLETION_RATE",
                default = 0.90,
            )

            return LiveLatencyBudgets(
                enforcementMode = mode,
                loginMs = envLong("OPENSIM_BUDGET_LOGIN_MS", default = 5_000L),
                regionHandshakeMs = envLong("OPENSIM_BUDGET_REGION_HANDSHAKE_MS", default = 5_000L),
                terrainCompletionMs = envLong("OPENSIM_BUDGET_TERRAIN_MS", default = 8_000L),
                capabilitiesMs = envLong("OPENSIM_BUDGET_CAPABILITIES_MS", default = 5_000L),
                objectStreamingMs = envLong("OPENSIM_BUDGET_OBJECT_STREAM_MS", "OPENSIM_BUDGET_OBJECT_STREAMING_MS", default = 10_000L),
                bigObjectStreamingMs = envLong("OPENSIM_BUDGET_BIG_OBJECT_STREAM_MS", default = 120_000L),
                primGeometryMs = envLong("OPENSIM_BUDGET_PRIM_GEOMETRY_MS", default = 3_000L),
                assetFetchMs = envLong("OPENSIM_BUDGET_ASSET_FETCH_MS", "OPENSIM_BUDGET_ASSET_FETCHES_MS", default = 12_000L),
                bigAssetFetchMs = envLong("OPENSIM_BUDGET_BIG_ASSET_FETCH_MS", default = 300_000L),
                getTextureMs = envLong("OPENSIM_BUDGET_GET_TEXTURE_MS", default = 8_000L),
                getTextureP50Ms = envLong("OPENSIM_BUDGET_GET_TEXTURE_P50_MS", default = 1_500L),
                getTextureP95Ms = envLong("OPENSIM_BUDGET_GET_TEXTURE_P95_MS", default = 4_000L),
                getMesh2Ms = envLong("OPENSIM_BUDGET_GET_MESH2_MS", "OPENSIM_BUDGET_GET_MESH_MS", default = 8_000L),
                getMesh2P50Ms = envLong("OPENSIM_BUDGET_GET_MESH2_P50_MS", default = 1_500L),
                getMesh2P95Ms = envLong("OPENSIM_BUDGET_GET_MESH2_P95_MS", default = 4_000L),
                sculptFetchMs = envLong("OPENSIM_BUDGET_SCULPT_FETCH_MS", default = 6_000L),
                viewerAssetMs = envLong("OPENSIM_BUDGET_VIEWER_ASSET_MS", default = 6_000L),
                eventQueueDeliveryMs = envLong("OPENSIM_BUDGET_EVENT_QUEUE_DELIVERY_MS", "OPENSIM_BUDGET_EVENT_QUEUE_MS", default = 5_000L),
                eventQueueGetP50Ms = envLong("OPENSIM_BUDGET_EVENT_QUEUE_GET_P50_MS", default = 1_500L),
                eventQueueGetP95Ms = envLong("OPENSIM_BUDGET_EVENT_QUEUE_GET_P95_MS", default = 4_000L),
                aisOutfitMs = envLong("OPENSIM_BUDGET_AIS_OUTFIT_MS", "OPENSIM_BUDGET_AIS3_COF_MS", default = 5_000L),
                ais3P50Ms = envLong("OPENSIM_BUDGET_AIS3_P50_MS", default = 1_500L),
                ais3P95Ms = envLong("OPENSIM_BUDGET_AIS3_P95_MS", default = 4_000L),
                chatEchoMs = envLong("OPENSIM_BUDGET_CHAT_ECHO_MS", default = 15_000L),
                inventoryFetchMs = envLong("OPENSIM_BUDGET_INVENTORY_FETCH_MS", default = 5_000L),
                localTeleportMs = envLong("OPENSIM_BUDGET_LOCAL_TELEPORT_MS", default = 5_000L),
                interRegionTeleportMs = envLong("OPENSIM_BUDGET_INTER_REGION_TELEPORT_MS", default = 45_000L),
                borderCrossingMs = envLong("OPENSIM_BUDGET_BORDER_CROSSING_MS", default = 12_000L),
                maxPingRttMs = envLong("OPENSIM_BUDGET_PING_RTT_MS", default = 150L),
                maxPacketLossRatio = envFloat("OPENSIM_BUDGET_PACKET_LOSS_RATIO", default = 0.01f),
                minAssetCompletionRatio = minAssetRatio,
                minTextureCompletionRatio = envDouble("OPENSIM_BUDGET_MIN_TEXTURE_COMPLETION_RATIO", default = minAssetRatio),
                minMeshCompletionRatio = envDouble("OPENSIM_BUDGET_MIN_MESH_COMPLETION_RATIO", default = minAssetRatio),
                minSculptCompletionRatio = envDouble("OPENSIM_BUDGET_MIN_SCULPT_COMPLETION_RATIO", default = minAssetRatio),
                minViewerAssetCompletionRatio = envDouble("OPENSIM_BUDGET_MIN_VIEWER_ASSET_COMPLETION_RATIO", default = minAssetRatio),
            )
        }
    }
}

/**
 * Records per-operation timings, [Circuit] RTT/packet-loss telemetry, and asset completion ratios
 * for live OpenSim test runs, enforces configurable soft-warning or strict-failure budgets, and
 * persists one structured JSON report per test under `core/build/reports/live-latency/`.
 */
class LiveLatencyRecorder(
    private val suite: String,
    private val testName: String,
    val budgets: LiveLatencyBudgets = LiveLatencyBudgets.fromEnv(),
    private val outputDir: File = resolveDefaultReportDir(),
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val clockUtc: () -> String = { Instant.now().toString() },
) {
    private val startedAtMs: Long = monotonicMs()
    private val operations = ArrayList<OperationMetric>()
    private val violations = ArrayList<BudgetViolation>()
    private var lastPingRttMs: Long? = null
    private var packetLossRatio: Float? = null
    private var assets: AssetCompletionMetric? = null
    private val assetsByType = LinkedHashMap<String, AssetCompletionMetric>()
    private var reportWritten: Boolean = false

    fun recordOperation(
        name: String,
        elapsedMs: Long,
        budgetMs: Long? = null,
        samplesMs: List<Long> = emptyList(),
        status: String? = null,
        note: String? = null,
        p50BudgetMs: Long? = null,
        p95BudgetMs: Long? = null,
    ) {
        val clampedElapsed = elapsedMs.coerceAtLeast(0L)
        val p50 = if (samplesMs.isNotEmpty()) computeP50(samplesMs) else null
        val p95 = if (samplesMs.isNotEmpty()) computeP95(samplesMs) else null
        val elapsedWithin = budgetMs == null || clampedElapsed <= budgetMs
        val p50Within = p50 == null || p50BudgetMs == null || p50 <= p50BudgetMs
        val p95Within = p95 == null || p95BudgetMs == null || p95 <= p95BudgetMs
        val within = elapsedWithin && p50Within && p95Within
        operations += OperationMetric(
            name = name,
            elapsedMs = clampedElapsed,
            p50Ms = p50,
            p95Ms = p95,
            budgetMs = budgetMs,
            p50BudgetMs = p50BudgetMs,
            p95BudgetMs = p95BudgetMs,
            withinBudget = within,
            status = status,
            note = note,
        )
        if (budgetMs != null && !elapsedWithin) {
            violations += BudgetViolation(
                metric = "operation:$name",
                measured = "${clampedElapsed}ms",
                threshold = "<=${budgetMs}ms",
                message = "Operation '$name' took ${clampedElapsed}ms (budget <= ${budgetMs}ms)",
            )
        }
        if (p50 != null && p50BudgetMs != null && !p50Within) {
            violations += BudgetViolation(
                metric = "operation:$name:p50",
                measured = "${p50}ms",
                threshold = "<=${p50BudgetMs}ms",
                message = "Operation '$name' P50 was ${p50}ms (budget <= ${p50BudgetMs}ms)",
            )
        }
        if (p95 != null && p95BudgetMs != null && !p95Within) {
            violations += BudgetViolation(
                metric = "operation:$name:p95",
                measured = "${p95}ms",
                threshold = "<=${p95BudgetMs}ms",
                message = "Operation '$name' P95 was ${p95}ms (budget <= ${p95BudgetMs}ms)",
            )
        }
    }

    /**
     * Records per-capability latency with P50 and P95 percentiles and calibrated budgets for
     * `GetTexture`, `GetMesh2`, `EventQueueGet`, and `AIS3`.
     */
    fun recordCapabilityLatency(
        capability: String,
        elapsedMs: Long,
        samplesMs: List<Long> = emptyList(),
        budgetMs: Long? = defaultBudgetForCapability(capability),
        p50BudgetMs: Long? = defaultP50BudgetForCapability(capability),
        p95BudgetMs: Long? = defaultP95BudgetForCapability(capability),
        status: String? = null,
        note: String? = null,
    ) {
        val opName = canonicalCapabilityOperationName(capability)
        val effectiveSamples = if (samplesMs.isNotEmpty()) samplesMs else listOf(elapsedMs.coerceAtLeast(0L))
        recordOperation(
            name = opName,
            elapsedMs = elapsedMs,
            budgetMs = budgetMs,
            samplesMs = effectiveSamples,
            status = status,
            note = note,
            p50BudgetMs = p50BudgetMs,
            p95BudgetMs = p95BudgetMs,
        )
    }

    private fun canonicalCapabilityOperationName(capability: String): String = when (capability.lowercase(Locale.ROOT)) {
        "gettexture", "get_texture" -> "get_texture"
        "getmesh2", "get_mesh2", "getmesh" -> "get_mesh2"
        "eventqueueget", "event_queue_get" -> "event_queue_get"
        "ais3", "ais3_cof", "inventoryapiv3" -> "ais3_cof"
        else -> capability
    }

    private fun defaultBudgetForCapability(capability: String): Long? = when (canonicalCapabilityOperationName(capability)) {
        "get_texture" -> budgets.getTextureMs
        "get_mesh2" -> budgets.getMesh2Ms
        "event_queue_get" -> budgets.eventQueueDeliveryMs
        "ais3_cof" -> budgets.aisOutfitMs
        else -> null
    }

    private fun defaultP50BudgetForCapability(capability: String): Long? = when (canonicalCapabilityOperationName(capability)) {
        "get_texture" -> budgets.getTextureP50Ms
        "get_mesh2" -> budgets.getMesh2P50Ms
        "event_queue_get" -> budgets.eventQueueGetP50Ms
        "ais3_cof" -> budgets.ais3P50Ms
        else -> null
    }

    private fun defaultP95BudgetForCapability(capability: String): Long? = when (canonicalCapabilityOperationName(capability)) {
        "get_texture" -> budgets.getTextureP95Ms
        "get_mesh2" -> budgets.getMesh2P95Ms
        "event_queue_get" -> budgets.eventQueueGetP95Ms
        "ais3_cof" -> budgets.ais3P95Ms
        else -> null
    }

    /** Records an explicitly skipped/unsupported capability operation without triggering a budget breach. */
    fun recordUnsupportedOperation(
        name: String,
        reason: String,
        status: String = "UNSUPPORTED",
    ) {
        operations += OperationMetric(
            name = name,
            elapsedMs = 0L,
            p95Ms = null,
            budgetMs = null,
            withinBudget = true,
            status = status,
            note = reason,
        )
    }

    inline fun <T> measure(
        name: String,
        budgetMs: Long? = null,
        block: () -> T,
    ): T {
        val start = System.nanoTime()
        val value = block()
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        recordOperation(name = name, elapsedMs = elapsedMs, budgetMs = budgetMs)
        return value
    }

    fun recordCircuit(circuit: Circuit?) {
        if (circuit == null) return
        recordCircuitMetrics(
            lastPingRttMs = circuit.lastPingRttMs.takeIf { it >= 0L },
            packetLossRatio = circuit.packetLossRatio,
        )
    }

    fun recordCircuitMetrics(lastPingRttMs: Long?, packetLossRatio: Float?) {
        if (lastPingRttMs != null && lastPingRttMs >= 0L) {
            this.lastPingRttMs = lastPingRttMs
        }
        if (packetLossRatio != null && packetLossRatio >= 0f) {
            val previous = this.packetLossRatio
            this.packetLossRatio = if (previous == null) packetLossRatio else maxOf(previous, packetLossRatio)
        }
    }

    fun recordAssetCompletion(
        requested: Int,
        decoded: Int,
        failed: Int,
        pending: Int = (requested - decoded - failed).coerceAtLeast(0),
        minCompletionRatio: Double = budgets.minAssetCompletionRatio,
    ) {
        val ratio = if (requested <= 0) 1.0 else decoded.toDouble() / requested.toDouble()
        val within = requested <= 0 || ratio >= minCompletionRatio
        assets = AssetCompletionMetric(
            requested = requested,
            decoded = decoded,
            failed = failed,
            pending = pending,
            completionRatio = ratio,
            minCompletionRatio = minCompletionRatio,
            withinBudget = within,
        )
        if (!within) {
            val measuredPct = String.format(Locale.ROOT, "%.1f%% (%d/%d)", ratio * 100.0, decoded, requested)
            val thresholdPct = String.format(Locale.ROOT, ">=%.1f%%", minCompletionRatio * 100.0)
            violations += BudgetViolation(
                metric = "asset_completion_ratio",
                measured = measuredPct,
                threshold = thresholdPct,
                message = "Asset completion $measuredPct below budget $thresholdPct",
            )
        }
    }

    fun recordTypedAssetCompletion(
        assetType: String,
        requested: Int,
        decoded: Int,
        failed: Int,
        pending: Int = (requested - decoded - failed).coerceAtLeast(0),
        minCompletionRatio: Double = defaultMinRatioFor(assetType),
    ) {
        val ratio = if (requested <= 0) 1.0 else decoded.toDouble() / requested.toDouble()
        val within = requested <= 0 || ratio >= minCompletionRatio
        assetsByType[assetType] = AssetCompletionMetric(
            requested = requested,
            decoded = decoded,
            failed = failed,
            pending = pending,
            completionRatio = ratio,
            minCompletionRatio = minCompletionRatio,
            withinBudget = within,
        )
        if (!within) {
            val measuredPct = String.format(Locale.ROOT, "%.1f%% (%d/%d)", ratio * 100.0, decoded, requested)
            val thresholdPct = String.format(Locale.ROOT, ">=%.1f%%", minCompletionRatio * 100.0)
            violations += BudgetViolation(
                metric = "asset_completion_ratio:$assetType",
                measured = measuredPct,
                threshold = thresholdPct,
                message = "Asset completion for '$assetType' $measuredPct below budget $thresholdPct",
            )
        }
    }

    private fun defaultMinRatioFor(assetType: String): Double = when (assetType) {
        "get_texture", "texture", "textures" -> budgets.minTextureCompletionRatio
        "get_mesh2", "mesh", "meshes" -> budgets.minMeshCompletionRatio
        "sculpt_fetch", "sculpt", "sculpts" -> budgets.minSculptCompletionRatio
        "viewer_asset", "material", "materials", "sound" -> budgets.minViewerAssetCompletionRatio
        else -> budgets.minAssetCompletionRatio
    }

    fun buildReport(): LiveLatencyReport {
        val allViolations = ArrayList(violations)
        val ping = lastPingRttMs
        if (ping != null && ping > budgets.maxPingRttMs) {
            allViolations += BudgetViolation(
                metric = "circuit.lastPingRttMs",
                measured = "${ping}ms",
                threshold = "<=${budgets.maxPingRttMs}ms",
                message = "Circuit.lastPingRttMs was ${ping}ms (budget <= ${budgets.maxPingRttMs}ms)",
            )
        }
        val loss = packetLossRatio
        if (loss != null && loss > budgets.maxPacketLossRatio) {
            val measuredPct = String.format(Locale.ROOT, "%.2f%%", loss * 100f)
            val thresholdPct = String.format(Locale.ROOT, "<=%.2f%%", budgets.maxPacketLossRatio * 100f)
            allViolations += BudgetViolation(
                metric = "circuit.packetLossRatio",
                measured = measuredPct,
                threshold = thresholdPct,
                message = "Circuit.packetLossRatio was $measuredPct (budget $thresholdPct)",
            )
        }

        val status = when {
            allViolations.isEmpty() -> "PASS"
            budgets.enforcementMode == BudgetEnforcementMode.STRICT -> "FAIL"
            else -> "WARN"
        }

        return LiveLatencyReport(
            suite = suite,
            testName = testName,
            timestampUtc = clockUtc(),
            enforcementMode = budgets.enforcementMode.wireName,
            status = status,
            totalElapsedMs = (monotonicMs() - startedAtMs).coerceAtLeast(0L),
            lastPingRttMs = ping,
            packetLossRatio = loss,
            maxPingRttMs = budgets.maxPingRttMs,
            maxPacketLossRatio = budgets.maxPacketLossRatio,
            operations = operations.toList(),
            assets = assets,
            assetsByType = assetsByType.toMap(),
            budgetViolations = allViolations,
        )
    }

    /** Writes the JSON report if it has not yet been written (safe to call from `finally`). */
    fun writeReportIfNeeded(): File? {
        if (reportWritten) return null
        return writeReport(buildReport())
    }

    /** Writes the JSON report and enforces budgets according to [LiveLatencyBudgets.enforcementMode]. */
    fun finishAndEnforce(): LiveLatencyReport {
        val report = buildReport()
        val _ = writeReport(report)
        if (report.budgetViolations.isNotEmpty()) {
            val summary = report.budgetViolations.joinToString("; ") { it.message }
            if (budgets.enforcementMode == BudgetEnforcementMode.STRICT) {
                println("LIVE BUDGET FAIL [$suite.$testName]: $summary")
                throw AssertionError(
                    "Live latency/loss budget breached in $suite.$testName (${budgets.enforcementMode.wireName} mode): $summary",
                )
            } else {
                println("LIVE BUDGET WARN [$suite.$testName]: $summary")
            }
        }
        return report
    }

    private fun writeReport(report: LiveLatencyReport): File {
        reportWritten = true
        val _ = outputDir.mkdirs()
        val safeName = sanitizeFilename("$suite-$testName") + ".json"
        val file = File(outputDir, safeName)
        file.writeText(JSON.encodeToString(report) + "\n", Charsets.UTF_8)
        return file
    }

    companion object {
        private val JSON = Json {
            prettyPrint = true
            encodeDefaults = true
        }

        fun computeP50(samplesMs: List<Long>): Long = computePercentile(samplesMs, 0.50)

        fun computeP95(samplesMs: List<Long>): Long = computePercentile(samplesMs, 0.95)

        private fun computePercentile(samplesMs: List<Long>, percentile: Double): Long {
            require(samplesMs.isNotEmpty()) { "samplesMs must not be empty" }
            val sorted = samplesMs.sorted()
            val index = (ceil(sorted.size * percentile).toInt() - 1).coerceIn(0, sorted.lastIndex)
            return sorted[index]
        }

        fun resolveDefaultReportDir(env: Map<String, String> = System.getenv()): File {
            val override = env["OPENSIM_LATENCY_REPORT_DIR"]?.trim()?.takeIf { it.isNotEmpty() }
            if (override != null) return File(override)
            val sysProp = System.getProperty("linkpoint.liveLatency.reportDir")?.trim()?.takeIf { it.isNotEmpty() }
            if (sysProp != null) return File(sysProp)
            val fromRepoRoot = File("core")
            return if (fromRepoRoot.isDirectory && File("settings.gradle.kts").isFile) {
                File("core/build/reports/live-latency")
            } else {
                File("build/reports/live-latency")
            }
        }

        private fun sanitizeFilename(raw: String): String = raw.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }
}
