package app.linkpoint.viewer

import kotlin.math.roundToLong

/**
 * Snapshot of live GPU cache residency and pending trim state exposed by `WorldRenderer` and
 * `GlesWorldRenderer` for on-device memory soak and trim verification.
 */
data class RendererMemoryResidency(
    val gpuTextureBytes: Long,
    val gpuGeometryBytes: Long,
    val pendingTrim: Boolean,
    val drawnCount: Int,
) {
    val totalGpuBytes: Long
        get() = (gpuTextureBytes.coerceAtLeast(0L) + gpuGeometryBytes.coerceAtLeast(0L))
}

/**
 * Single memory sample collected after a region teleport settles or after a trim stage drains.
 *
 * PSS values mirror `android.os.Debug.MemoryInfo`:
 * - [dalvikPssKb] -> `MemoryInfo.dalvikPss`
 * - [nativePssKb] -> `MemoryInfo.nativePss`
 * - [graphicsPssKb] -> `MemoryInfo.getMemoryStat("summary.graphics")`
 * - [totalPssKb] -> `MemoryInfo.totalPss`
 */
data class PssMemorySample(
    val label: String,
    val cycleIndex: Int,
    val dalvikPssKb: Int,
    val nativePssKb: Int,
    val graphicsPssKb: Int,
    val totalPssKb: Int,
    val gpuTextureBytes: Long = 0L,
    val gpuGeometryBytes: Long = 0L,
    val sharedPoolBytes: Long = 0L,
    val activeDrawnCount: Int = 0,
    val timestampMs: Long = 0L,
) {
    val nativeAndGraphicsPssKb: Int
        get() = nativePssKb.coerceAtLeast(0) + graphicsPssKb.coerceAtLeast(0)

    val totalTrackedCacheBytes: Long
        get() = gpuTextureBytes.coerceAtLeast(0L) +
            gpuGeometryBytes.coerceAtLeast(0L) +
            sharedPoolBytes.coerceAtLeast(0L)
}

/**
 * Bounded PSS soak ceilings derived from [MemoryBudgetProfile] with explicit headroom for
 * Android ART/framework overhead and SwiftShader software GPU driver allocations on API 34 ATD.
 */
data class MemorySoakBudgetCeiling(
    val maxTotalPssKb: Long,
    val maxNativeAndGraphicsPssKb: Long,
    val maxPostWarmupSlopeKbPerCycle: Double,
    val maxPostWarmupMedianGrowthKb: Long,
    val warmupCycles: Int = DEFAULT_WARMUP_CYCLES,
) {
    companion object {
        const val DEFAULT_WARMUP_CYCLES: Int = 2
        private const val KIB: Long = 1024L

        // Loopback multi-region soak grids exercise ~8 objects per region rather than saturating
        // 100% of every theoretical cache simultaneously. Scaling profile cache ceilings by 50%
        // plus calibrated process/driver overhead keeps total ceilings well below 800 MiB while
        // preserving headroom above observed API 34 ATD SwiftShader baselines (~420-435 MiB).
        private const val LOOPBACK_CACHE_UTILIZATION_NUMERATOR: Long = 1L
        private const val LOOPBACK_CACHE_UTILIZATION_DENOMINATOR: Long = 2L
        const val LOOPBACK_RUNTIME_OVERHEAD_KB: Long = 224L * KIB
        const val LOOPBACK_NATIVE_GRAPHICS_OVERHEAD_KB: Long = 160L * KIB

        // Bounded post-warmup plateau tolerances designed to absorb GC jitter and SwiftShader
        // allocation granularity while failing fast on sustained per-teleport leaks.
        const val DEFAULT_MAX_SLOPE_KB_PER_CYCLE: Double = 1_024.0
        const val DEFAULT_MAX_MEDIAN_GROWTH_KB: Long = 12L * KIB

        fun fromProfile(
            profile: MemoryBudgetProfile,
            warmupCycles: Int = DEFAULT_WARMUP_CYCLES,
            maxPostWarmupSlopeKbPerCycle: Double = DEFAULT_MAX_SLOPE_KB_PER_CYCLE,
            maxPostWarmupMedianGrowthKb: Long = DEFAULT_MAX_MEDIAN_GROWTH_KB,
        ): MemorySoakBudgetCeiling {
            val scaledJvmCacheKb =
                (profile.totalJvmHeapCacheBytes / KIB) * LOOPBACK_CACHE_UTILIZATION_NUMERATOR / LOOPBACK_CACHE_UTILIZATION_DENOMINATOR
            val rawNativeAndGpuKb = (
                profile.totalNativeStagingPoolBytes +
                    profile.gpuTextureBudgetBytes +
                    profile.totalGpuGeometryCacheBytes
                ) / KIB
            val scaledNativeAndGpuKb =
                rawNativeAndGpuKb * LOOPBACK_CACHE_UTILIZATION_NUMERATOR / LOOPBACK_CACHE_UTILIZATION_DENOMINATOR

            val nativeAndGraphicsCeilingKb = (
                scaledNativeAndGpuKb + LOOPBACK_NATIVE_GRAPHICS_OVERHEAD_KB
                ).coerceAtLeast(256L * KIB)

            val totalCeilingKb = (
                scaledJvmCacheKb + scaledNativeAndGpuKb + LOOPBACK_RUNTIME_OVERHEAD_KB
                ).coerceAtLeast(nativeAndGraphicsCeilingKb + 128L * KIB)

            val effectiveSlope = if (maxPostWarmupSlopeKbPerCycle.isFinite()) {
                maxPostWarmupSlopeKbPerCycle.coerceAtLeast(0.0)
            } else {
                DEFAULT_MAX_SLOPE_KB_PER_CYCLE
            }

            return MemorySoakBudgetCeiling(
                maxTotalPssKb = totalCeilingKb,
                maxNativeAndGraphicsPssKb = nativeAndGraphicsCeilingKb,
                maxPostWarmupSlopeKbPerCycle = effectiveSlope,
                maxPostWarmupMedianGrowthKb = maxPostWarmupMedianGrowthKb.coerceAtLeast(0L),
                warmupCycles = warmupCycles.coerceAtLeast(0),
            )
        }
    }
}

/** Result of evaluating post-warmup PSS stability across consecutive region teleports. */
data class MemoryPlateauEvaluation(
    val passed: Boolean,
    val totalSamples: Int,
    val warmupCycles: Int,
    val earlyWindowMedianTotalPssKb: Long,
    val lateWindowMedianTotalPssKb: Long,
    val medianGrowthKb: Long,
    val slopeKbPerCycle: Double,
    val peakTotalPssKb: Long,
    val peakNativeAndGraphicsPssKb: Long,
    val violations: List<String>,
)

/** Result of evaluating cache residency and PSS reclamation across a memory trim dispatch. */
data class MemoryTrimEvaluation(
    val stageName: String,
    val passed: Boolean,
    val preTrimSample: PssMemorySample,
    val postTrimSample: PssMemorySample,
    val cacheResidencyDeltaBytes: Long,
    val nativeAndGraphicsPssDeltaKb: Int,
    val totalPssDeltaKb: Int,
    val violations: List<String>,
)

/** Complete structured soak and trim report emitted by instrumentation runs for CI archiving. */
data class MemorySoakReport(
    val suiteName: String,
    val backend: String,
    val regionCount: Int,
    val budgetCeiling: MemorySoakBudgetCeiling,
    val teleportSamples: List<PssMemorySample>,
    val plateauEvaluation: MemoryPlateauEvaluation,
    val trimEvaluations: List<MemoryTrimEvaluation>,
) {
    fun toJson(): String {
        val sb = StringBuilder(4096)
        sb.append("{\n")
        sb.append("  \"suiteName\": ").append(jsonString(suiteName)).append(",\n")
        sb.append("  \"backend\": ").append(jsonString(backend)).append(",\n")
        sb.append("  \"regionCount\": ").append(regionCount).append(",\n")
        sb.append("  \"budgetCeiling\": {\n")
        sb.append("    \"maxTotalPssKb\": ").append(budgetCeiling.maxTotalPssKb).append(",\n")
        sb.append("    \"maxNativeAndGraphicsPssKb\": ").append(budgetCeiling.maxNativeAndGraphicsPssKb).append(",\n")
        sb.append("    \"maxPostWarmupSlopeKbPerCycle\": ").append(formatDouble(budgetCeiling.maxPostWarmupSlopeKbPerCycle)).append(",\n")
        sb.append("    \"maxPostWarmupMedianGrowthKb\": ").append(budgetCeiling.maxPostWarmupMedianGrowthKb).append(",\n")
        sb.append("    \"warmupCycles\": ").append(budgetCeiling.warmupCycles).append("\n")
        sb.append("  },\n")
        sb.append("  \"plateauEvaluation\": {\n")
        sb.append("    \"passed\": ").append(plateauEvaluation.passed).append(",\n")
        sb.append("    \"totalSamples\": ").append(plateauEvaluation.totalSamples).append(",\n")
        sb.append("    \"warmupCycles\": ").append(plateauEvaluation.warmupCycles).append(",\n")
        sb.append("    \"earlyWindowMedianTotalPssKb\": ").append(plateauEvaluation.earlyWindowMedianTotalPssKb).append(",\n")
        sb.append("    \"lateWindowMedianTotalPssKb\": ").append(plateauEvaluation.lateWindowMedianTotalPssKb).append(",\n")
        sb.append("    \"medianGrowthKb\": ").append(plateauEvaluation.medianGrowthKb).append(",\n")
        sb.append("    \"slopeKbPerCycle\": ").append(formatDouble(plateauEvaluation.slopeKbPerCycle)).append(",\n")
        sb.append("    \"peakTotalPssKb\": ").append(plateauEvaluation.peakTotalPssKb).append(",\n")
        sb.append("    \"peakNativeAndGraphicsPssKb\": ").append(plateauEvaluation.peakNativeAndGraphicsPssKb).append(",\n")
        sb.append("    \"violations\": [")
        plateauEvaluation.violations.forEachIndexed { idx, v ->
            if (idx > 0) sb.append(", ")
            sb.append(jsonString(v))
        }
        sb.append("]\n")
        sb.append("  },\n")
        sb.append("  \"teleportSamples\": [\n")
        teleportSamples.forEachIndexed { idx, sample ->
            sb.append("    ")
            appendSampleJson(sb, sample)
            if (idx + 1 < teleportSamples.size) sb.append(",")
            sb.append("\n")
        }
        sb.append("  ],\n")
        sb.append("  \"trimEvaluations\": [\n")
        trimEvaluations.forEachIndexed { idx, eval ->
            sb.append("    {\n")
            sb.append("      \"stageName\": ").append(jsonString(eval.stageName)).append(",\n")
            sb.append("      \"passed\": ").append(eval.passed).append(",\n")
            sb.append("      \"cacheResidencyDeltaBytes\": ").append(eval.cacheResidencyDeltaBytes).append(",\n")
            sb.append("      \"nativeAndGraphicsPssDeltaKb\": ").append(eval.nativeAndGraphicsPssDeltaKb).append(",\n")
            sb.append("      \"totalPssDeltaKb\": ").append(eval.totalPssDeltaKb).append(",\n")
            sb.append("      \"preTrim\": ")
            appendSampleJson(sb, eval.preTrimSample)
            sb.append(",\n")
            sb.append("      \"postTrim\": ")
            appendSampleJson(sb, eval.postTrimSample)
            sb.append(",\n")
            sb.append("      \"violations\": [")
            eval.violations.forEachIndexed { vIdx, v ->
                if (vIdx > 0) sb.append(", ")
                sb.append(jsonString(v))
            }
            sb.append("]\n")
            sb.append("    }")
            if (idx + 1 < trimEvaluations.size) sb.append(",")
            sb.append("\n")
        }
        sb.append("  ]\n")
        sb.append("}\n")
        return sb.toString()
    }

    private fun appendSampleJson(sb: StringBuilder, sample: PssMemorySample) {
        sb.append("{")
        sb.append("\"label\":").append(jsonString(sample.label)).append(",")
        sb.append("\"cycleIndex\":").append(sample.cycleIndex).append(",")
        sb.append("\"dalvikPssKb\":").append(sample.dalvikPssKb).append(",")
        sb.append("\"nativePssKb\":").append(sample.nativePssKb).append(",")
        sb.append("\"graphicsPssKb\":").append(sample.graphicsPssKb).append(",")
        sb.append("\"totalPssKb\":").append(sample.totalPssKb).append(",")
        sb.append("\"gpuTextureBytes\":").append(sample.gpuTextureBytes).append(",")
        sb.append("\"gpuGeometryBytes\":").append(sample.gpuGeometryBytes).append(",")
        sb.append("\"sharedPoolBytes\":").append(sample.sharedPoolBytes).append(",")
        sb.append("\"activeDrawnCount\":").append(sample.activeDrawnCount).append(",")
        sb.append("\"timestampMs\":").append(sample.timestampMs)
        sb.append("}")
    }

    private fun formatDouble(value: Double): String {
        if (!value.isFinite()) return "0.0"
        val scaled = (value * 100.0).roundToLong()
        val whole = scaled / 100L
        val frac = kotlin.math.abs(scaled % 100L)
        val sign = if (scaled < 0L && whole == 0L) "-" else ""
        return "$sign$whole.${frac.toString().padStart(2, '0')}"
    }

    private fun jsonString(raw: String): String {
        val out = StringBuilder(raw.length + 2)
        out.append('"')
        for (ch in raw) {
            when (ch) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> out.append(ch)
            }
        }
        out.append('"')
        return out.toString()
    }
}

/**
 * Pure-Kotlin evaluators for post-warmup PSS plateau stability and memory-trim reclamation.
 */
object MemorySoakEvaluator {

    /**
     * Bounded native-heap / Scudo / ART allocator jitter tolerance (KiB) when `graphicsPssKb == 0`
     * on software GLES (e.g., SwiftShader) where small reclaimed texture allocations (< 1 MiB) can
     * be masked by normal multi-MiB allocator noise during `onLowMemory` / GC even though
     * GPU/shared caches and total PSS dropped.
     */
    const val SOFTWARE_GL_NATIVE_JITTER_TOLERANCE_KB: Int = 4_096

    fun evaluatePlateau(
        samples: List<PssMemorySample>,
        ceiling: MemorySoakBudgetCeiling,
    ): MemoryPlateauEvaluation {
        val violations = ArrayList<String>()
        if (samples.isEmpty()) {
            violations += "No PSS samples were recorded"
            return MemoryPlateauEvaluation(
                passed = false,
                totalSamples = 0,
                warmupCycles = ceiling.warmupCycles,
                earlyWindowMedianTotalPssKb = 0L,
                lateWindowMedianTotalPssKb = 0L,
                medianGrowthKb = 0L,
                slopeKbPerCycle = 0.0,
                peakTotalPssKb = 0L,
                peakNativeAndGraphicsPssKb = 0L,
                violations = violations,
            )
        }

        val postWarmup = if (samples.size > ceiling.warmupCycles) {
            samples.drop(ceiling.warmupCycles)
        } else {
            samples
        }
        if (postWarmup.size < 4) {
            violations += "Expected at least 4 post-warmup samples, got ${postWarmup.size}"
        }

        val peakTotal = samples.maxOf { it.totalPssKb.toLong() }
        val peakNativeGraphics = samples.maxOf { it.nativeAndGraphicsPssKb.toLong() }
        if (peakTotal > ceiling.maxTotalPssKb) {
            violations += "Peak totalPss (${peakTotal}KB) exceeded ceiling (${ceiling.maxTotalPssKb}KB)"
        }
        if (peakNativeGraphics > ceiling.maxNativeAndGraphicsPssKb) {
            violations += "Peak native+graphics PSS (${peakNativeGraphics}KB) exceeded ceiling (${ceiling.maxNativeAndGraphicsPssKb}KB)"
        }

        val windowSize = (postWarmup.size / 2).coerceAtLeast(1)
        val earlyWindow = postWarmup.take(windowSize).map { it.totalPssKb.toLong() }
        val lateWindow = postWarmup.takeLast(windowSize).map { it.totalPssKb.toLong() }
        val earlyMedian = median(earlyWindow)
        val lateMedian = median(lateWindow)
        val medianGrowth = lateMedian - earlyMedian
        val slope = linearSlopeKbPerCycle(postWarmup.map { it.totalPssKb.toDouble() })

        if (medianGrowth > ceiling.maxPostWarmupMedianGrowthKb) {
            violations += "Post-warmup median totalPss grew by ${medianGrowth}KB " +
                "(early=${earlyMedian}KB -> late=${lateMedian}KB, limit=${ceiling.maxPostWarmupMedianGrowthKb}KB)"
        }
        if (slope > ceiling.maxPostWarmupSlopeKbPerCycle) {
            violations += "Post-warmup totalPss slope (${slope.roundToLong()}KB/cycle) exceeded limit " +
                "(${ceiling.maxPostWarmupSlopeKbPerCycle.roundToLong()}KB/cycle)"
        }

        return MemoryPlateauEvaluation(
            passed = violations.isEmpty(),
            totalSamples = samples.size,
            warmupCycles = ceiling.warmupCycles,
            earlyWindowMedianTotalPssKb = earlyMedian,
            lateWindowMedianTotalPssKb = lateMedian,
            medianGrowthKb = medianGrowth,
            slopeKbPerCycle = slope,
            peakTotalPssKb = peakTotal,
            peakNativeAndGraphicsPssKb = peakNativeGraphics,
            violations = violations,
        )
    }

    /**
     * Evaluates whether a trim dispatch measurably reduced tracked active cache residency and
     * graphics/native PSS.
     */
    fun evaluateTrimReclamation(
        stageName: String,
        preTrimSample: PssMemorySample,
        postTrimSample: PssMemorySample,
        requireCacheResidencyDrop: Boolean = true,
        requireNativeOrGraphicsPssDrop: Boolean = true,
        minCacheDropBytes: Long = 1L,
    ): MemoryTrimEvaluation {
        val violations = ArrayList<String>()
        val cacheDelta = preTrimSample.totalTrackedCacheBytes - postTrimSample.totalTrackedCacheBytes
        val nativeGraphicsDelta = preTrimSample.nativeAndGraphicsPssKb - postTrimSample.nativeAndGraphicsPssKb
        val totalDelta = preTrimSample.totalPssKb - postTrimSample.totalPssKb

        if (requireCacheResidencyDrop && cacheDelta < minCacheDropBytes) {
            violations += "$stageName: active cache residency did not decrease " +
                "(pre=${preTrimSample.totalTrackedCacheBytes}B, post=${postTrimSample.totalTrackedCacheBytes}B)"
        }
        if (requireNativeOrGraphicsPssDrop) {
            val nativeDropped = postTrimSample.nativePssKb < preTrimSample.nativePssKb
            val graphicsDropped = postTrimSample.graphicsPssKb < preTrimSample.graphicsPssKb
            val combinedDropped = nativeGraphicsDelta > 0
            val isSoftwareGl = preTrimSample.graphicsPssKb == 0 && postTrimSample.graphicsPssKb == 0
            val gpuTexturesReclaimed = preTrimSample.gpuTextureBytes <= 0L ||
                postTrimSample.gpuTextureBytes < preTrimSample.gpuTextureBytes
            val sharedPoolReclaimed = preTrimSample.sharedPoolBytes <= 0L ||
                postTrimSample.sharedPoolBytes < preTrimSample.sharedPoolBytes
            val nativeJitterWithinTolerance = (postTrimSample.nativePssKb - preTrimSample.nativePssKb) <=
                SOFTWARE_GL_NATIVE_JITTER_TOLERANCE_KB
            val softwareGlReclaimed = isSoftwareGl &&
                cacheDelta >= minCacheDropBytes &&
                gpuTexturesReclaimed &&
                sharedPoolReclaimed &&
                totalDelta > 0 &&
                nativeJitterWithinTolerance
            if (!nativeDropped && !graphicsDropped && !combinedDropped && !softwareGlReclaimed) {
                violations += "$stageName: graphics/native PSS did not decrease " +
                    "(pre native=${preTrimSample.nativePssKb}KB graphics=${preTrimSample.graphicsPssKb}KB total=${preTrimSample.totalPssKb}KB, " +
                    "post native=${postTrimSample.nativePssKb}KB graphics=${postTrimSample.graphicsPssKb}KB total=${postTrimSample.totalPssKb}KB)"
            }
        }

        return MemoryTrimEvaluation(
            stageName = stageName,
            passed = violations.isEmpty(),
            preTrimSample = preTrimSample,
            postTrimSample = postTrimSample,
            cacheResidencyDeltaBytes = cacheDelta,
            nativeAndGraphicsPssDeltaKb = nativeGraphicsDelta,
            totalPssDeltaKb = totalDelta,
            violations = violations,
        )
    }

    internal fun median(values: List<Long>): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2L
        }
    }

    internal fun linearSlopeKbPerCycle(values: List<Double>): Double {
        val n = values.size
        if (n < 2) return 0.0
        val meanX = (n - 1) / 2.0
        val meanY = values.sum() / n.toDouble()
        var num = 0.0
        var den = 0.0
        for (i in 0 until n) {
            val dx = i.toDouble() - meanX
            val dy = values[i] - meanY
            num += dx * dy
            den += dx * dx
        }
        return if (den == 0.0) 0.0 else num / den
    }
}
