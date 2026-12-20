package app.linkpoint.viewer.diagnostics

import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.MemorySoakBudgetCeiling
import app.linkpoint.viewer.MemorySoakEvaluator
import java.util.Locale
import app.linkpoint.viewer.PssMemorySample as TelemetryPssMemorySample

/**
 * Snapshot of Android process PSS metrics from `android.os.Debug.MemoryInfo`, all in KiB.
 */
data class PssMemorySample(
    val dalvikPssKb: Int,
    val nativePssKb: Int,
    val summaryGraphicsKb: Int,
    val totalPssKb: Int,
) {
    val nativePlusGraphicsKb: Int
        get() = nativePssKb + summaryGraphicsKb
}

/**
 * Snapshot of active CPU/shared-pool and GPU cache residency in the viewer.
 */
data class CacheResidencySample(
    val sharedTexturePoolBytes: Long,
    val sharedGeometryPoolBytes: Long,
    val gpuVramUsedMb: Int,
    val drawnObjects: Int = 0,
    val texturesPending: Int = 0,
    val meshesPending: Int = 0,
) {
    val totalResidentBytes: Long
        get() = sharedTexturePoolBytes + sharedGeometryPoolBytes + gpuVramUsedMb.toLong() * 1024L * 1024L
}

/**
 * Per-teleport PSS and cache residency sample collected after the region settles.
 */
data class TeleportCycleSample(
    val cycleIndex: Int,
    val regionIndex: Int,
    val regionName: String,
    val isWarmup: Boolean,
    val pss: PssMemorySample,
    val cache: CacheResidencySample,
    val texturesDecoded: Int = 0,
    val meshesDecoded: Int = 0,
)

/**
 * Before/after snapshot around `LinkpointApp.onTrimMemory` / `onLowMemory` dispatch.
 */
data class TrimReclamationSample(
    val levelsDispatched: List<String>,
    val beforePss: PssMemorySample,
    val afterPss: PssMemorySample,
    val beforeCache: CacheResidencySample,
    val afterCache: CacheResidencySample,
)

/**
 * Unified PSS ceilings and trend thresholds derived from [MemoryBudgetProfile].
 */
data class PssBudgetCeilings(
    val maxTotalPssKb: Long,
    val maxPostWarmupSlopeKbPerTeleport: Double,
    val maxWindowMedianGrowthKb: Long,
    val maxHeapBytes: Long,
    val totalDeviceRamBytes: Long,
    val totalJvmHeapCacheBytes: Long,
    val totalNativeStagingPoolBytes: Long,
    val gpuTextureBudgetBytes: Long,
    val totalGpuGeometryCacheBytes: Long,
)

/**
 * Result of evaluating post-warmup PSS plateau stability and budget ceilings.
 */
data class SoakPlateauEvaluation(
    val passed: Boolean,
    val postWarmupSampleCount: Int,
    val postWarmupSlopeKbPerTeleport: Double,
    val firstHalfMedianTotalPssKb: Long,
    val secondHalfMedianTotalPssKb: Long,
    val windowMedianGrowthKb: Long,
    val peakTotalPssKb: Long,
    val failureReasons: List<String>,
)

/**
 * Result of evaluating cache residency and PSS reclamation after memory trim callbacks.
 */
data class TrimReclamationEvaluation(
    val passed: Boolean,
    val cacheBytesDelta: Long,
    val gpuVramMbDelta: Int,
    val nativePssDeltaKb: Int,
    val summaryGraphicsDeltaKb: Int,
    val totalPssDeltaKb: Int,
    val failureReasons: List<String>,
)

/**
 * Full structured summary emitted by the multi-teleport PSS soak and trim instrumentation suite.
 */
data class TeleportPssSoakSummary(
    val backend: String,
    val totalTeleports: Int,
    val warmupTeleports: Int,
    val ceilings: PssBudgetCeilings,
    val samples: List<TeleportCycleSample>,
    val plateau: SoakPlateauEvaluation,
    val trimSample: TrimReclamationSample?,
    val trimEvaluation: TrimReclamationEvaluation?,
) {
    val passed: Boolean
        get() = plateau.passed && (trimEvaluation?.passed ?: true)

    fun toJson(): String = buildString {
        append("{\n")
        append("  \"backend\": \"").append(escapeJson(backend)).append("\",\n")
        append("  \"passed\": ").append(passed).append(",\n")
        append("  \"totalTeleports\": ").append(totalTeleports).append(",\n")
        append("  \"warmupTeleports\": ").append(warmupTeleports).append(",\n")
        append("  \"ceilings\": {\n")
        append("    \"maxTotalPssKb\": ").append(ceilings.maxTotalPssKb).append(",\n")
        append("    \"maxPostWarmupSlopeKbPerTeleport\": ")
            .append(formatDecimal(ceilings.maxPostWarmupSlopeKbPerTeleport)).append(",\n")
        append("    \"maxWindowMedianGrowthKb\": ").append(ceilings.maxWindowMedianGrowthKb).append(",\n")
        append("    \"maxHeapBytes\": ").append(ceilings.maxHeapBytes).append(",\n")
        append("    \"totalDeviceRamBytes\": ").append(ceilings.totalDeviceRamBytes).append(",\n")
        append("    \"totalJvmHeapCacheBytes\": ").append(ceilings.totalJvmHeapCacheBytes).append(",\n")
        append("    \"totalNativeStagingPoolBytes\": ").append(ceilings.totalNativeStagingPoolBytes).append(",\n")
        append("    \"gpuTextureBudgetBytes\": ").append(ceilings.gpuTextureBudgetBytes).append(",\n")
        append("    \"totalGpuGeometryCacheBytes\": ").append(ceilings.totalGpuGeometryCacheBytes).append("\n")
        append("  },\n")
        append("  \"plateau\": {\n")
        append("    \"passed\": ").append(plateau.passed).append(",\n")
        append("    \"postWarmupSampleCount\": ").append(plateau.postWarmupSampleCount).append(",\n")
        append("    \"postWarmupSlopeKbPerTeleport\": ")
            .append(formatDecimal(plateau.postWarmupSlopeKbPerTeleport)).append(",\n")
        append("    \"firstHalfMedianTotalPssKb\": ").append(plateau.firstHalfMedianTotalPssKb).append(",\n")
        append("    \"secondHalfMedianTotalPssKb\": ").append(plateau.secondHalfMedianTotalPssKb).append(",\n")
        append("    \"windowMedianGrowthKb\": ").append(plateau.windowMedianGrowthKb).append(",\n")
        append("    \"peakTotalPssKb\": ").append(plateau.peakTotalPssKb).append(",\n")
        append("    \"failureReasons\": ").append(jsonStringArray(plateau.failureReasons)).append("\n")
        append("  },\n")
        append("  \"samples\": [\n")
        samples.forEachIndexed { idx, s ->
            append("    {\n")
            append("      \"cycleIndex\": ").append(s.cycleIndex).append(",\n")
            append("      \"regionIndex\": ").append(s.regionIndex).append(",\n")
            append("      \"regionName\": \"").append(escapeJson(s.regionName)).append("\",\n")
            append("      \"isWarmup\": ").append(s.isWarmup).append(",\n")
            append("      \"dalvikPssKb\": ").append(s.pss.dalvikPssKb).append(",\n")
            append("      \"nativePssKb\": ").append(s.pss.nativePssKb).append(",\n")
            append("      \"summaryGraphicsKb\": ").append(s.pss.summaryGraphicsKb).append(",\n")
            append("      \"totalPssKb\": ").append(s.pss.totalPssKb).append(",\n")
            append("      \"sharedTexturePoolBytes\": ").append(s.cache.sharedTexturePoolBytes).append(",\n")
            append("      \"sharedGeometryPoolBytes\": ").append(s.cache.sharedGeometryPoolBytes).append(",\n")
            append("      \"gpuVramUsedMb\": ").append(s.cache.gpuVramUsedMb).append(",\n")
            append("      \"drawnObjects\": ").append(s.cache.drawnObjects).append(",\n")
            append("      \"texturesDecoded\": ").append(s.texturesDecoded).append(",\n")
            append("      \"meshesDecoded\": ").append(s.meshesDecoded).append("\n")
            append("    }")
            if (idx < samples.lastIndex) append(",")
            append("\n")
        }
        append("  ],\n")
        if (trimSample != null && trimEvaluation != null) {
            append("  \"trim\": {\n")
            append("    \"passed\": ").append(trimEvaluation.passed).append(",\n")
            append("    \"levelsDispatched\": ").append(jsonStringArray(trimSample.levelsDispatched)).append(",\n")
            append("    \"beforePss\": ").append(pssToJson(trimSample.beforePss)).append(",\n")
            append("    \"afterPss\": ").append(pssToJson(trimSample.afterPss)).append(",\n")
            append("    \"beforeCacheResidentBytes\": ").append(trimSample.beforeCache.totalResidentBytes).append(",\n")
            append("    \"afterCacheResidentBytes\": ").append(trimSample.afterCache.totalResidentBytes).append(",\n")
            append("    \"cacheBytesDelta\": ").append(trimEvaluation.cacheBytesDelta).append(",\n")
            append("    \"gpuVramMbDelta\": ").append(trimEvaluation.gpuVramMbDelta).append(",\n")
            append("    \"nativePssDeltaKb\": ").append(trimEvaluation.nativePssDeltaKb).append(",\n")
            append("    \"summaryGraphicsDeltaKb\": ").append(trimEvaluation.summaryGraphicsDeltaKb).append(",\n")
            append("    \"totalPssDeltaKb\": ").append(trimEvaluation.totalPssDeltaKb).append(",\n")
            append("    \"failureReasons\": ").append(jsonStringArray(trimEvaluation.failureReasons)).append("\n")
            append("  }\n")
        } else {
            append("  \"trim\": null\n")
        }
        append("}")
    }
}

object TeleportPssSoakEvaluator {
    /** Calibrated loopback runtime/driver overhead allowance delegated to [MemorySoakBudgetCeiling]. */
    const val RUNTIME_DRIVER_BASELINE_KB: Long = MemorySoakBudgetCeiling.LOOPBACK_RUNTIME_OVERHEAD_KB

    /** Default maximum allowable post-warmup linear PSS slope (KiB per teleport). */
    const val DEFAULT_MAX_SLOPE_KB_PER_TELEPORT: Double = MemorySoakBudgetCeiling.DEFAULT_MAX_SLOPE_KB_PER_CYCLE

    /** Default maximum allowable growth between first-half and second-half post-warmup medians (KiB). */
    const val DEFAULT_MAX_WINDOW_MEDIAN_GROWTH_KB: Long = MemorySoakBudgetCeiling.DEFAULT_MAX_MEDIAN_GROWTH_KB

    /**
     * Bounded native-heap / Scudo / ART allocator jitter tolerance (KiB) on software GLES
     * (`summaryGraphicsKb == 0`) when caches and total PSS demonstrably drop.
     */
    const val SOFTWARE_GL_NATIVE_JITTER_TOLERANCE_KB: Int = MemorySoakEvaluator.SOFTWARE_GL_NATIVE_JITTER_TOLERANCE_KB

    /**
     * Derive unified loopback-calibrated PSS ceilings from [profile] by delegating to
     * [MemorySoakBudgetCeiling.fromProfile].
     */
    fun deriveBudgetCeilings(
        profile: MemoryBudgetProfile,
        maxSlopeKbPerTeleport: Double = DEFAULT_MAX_SLOPE_KB_PER_TELEPORT,
        maxWindowMedianGrowthKb: Long = DEFAULT_MAX_WINDOW_MEDIAN_GROWTH_KB,
    ): PssBudgetCeilings {
        val unified = MemorySoakBudgetCeiling.fromProfile(
            profile = profile,
            maxPostWarmupSlopeKbPerCycle = maxSlopeKbPerTeleport,
            maxPostWarmupMedianGrowthKb = maxWindowMedianGrowthKb,
        )
        return PssBudgetCeilings(
            maxTotalPssKb = unified.maxTotalPssKb,
            maxPostWarmupSlopeKbPerTeleport = unified.maxPostWarmupSlopeKbPerCycle,
            maxWindowMedianGrowthKb = unified.maxPostWarmupMedianGrowthKb,
            maxHeapBytes = profile.maxHeapBytes,
            totalDeviceRamBytes = profile.totalDeviceRamBytes,
            totalJvmHeapCacheBytes = profile.totalJvmHeapCacheBytes,
            totalNativeStagingPoolBytes = profile.totalNativeStagingPoolBytes,
            gpuTextureBudgetBytes = profile.gpuTextureBudgetBytes,
            totalGpuGeometryCacheBytes = profile.totalGpuGeometryCacheBytes,
        )
    }

    /**
     * Evaluate post-warmup PSS stability by delegating to [MemorySoakEvaluator.evaluatePlateau].
     */
    fun evaluateSoakPlateau(
        samples: List<TeleportCycleSample>,
        ceilings: PssBudgetCeilings,
    ): SoakPlateauEvaluation {
        val postWarmup = samples.filterNot { it.isWarmup }
        if (postWarmup.size < 4) {
            return SoakPlateauEvaluation(
                passed = false,
                postWarmupSampleCount = postWarmup.size,
                postWarmupSlopeKbPerTeleport = 0.0,
                firstHalfMedianTotalPssKb = 0L,
                secondHalfMedianTotalPssKb = 0L,
                windowMedianGrowthKb = 0L,
                peakTotalPssKb = postWarmup.maxOfOrNull { it.pss.totalPssKb.toLong() } ?: 0L,
                failureReasons = listOf("Expected at least 4 post-warmup samples, got ${postWarmup.size}"),
            )
        }

        val delegatedSamples = postWarmup.map { sample ->
            TelemetryPssMemorySample(
                label = sample.regionName,
                cycleIndex = sample.cycleIndex,
                dalvikPssKb = sample.pss.dalvikPssKb,
                nativePssKb = sample.pss.nativePssKb,
                graphicsPssKb = sample.pss.summaryGraphicsKb,
                totalPssKb = sample.pss.totalPssKb,
                gpuTextureBytes = sample.cache.gpuVramUsedMb.toLong() * 1024L * 1024L,
                sharedPoolBytes = sample.cache.sharedTexturePoolBytes + sample.cache.sharedGeometryPoolBytes,
                activeDrawnCount = sample.cache.drawnObjects,
            )
        }
        val delegatedCeiling = MemorySoakBudgetCeiling(
            maxTotalPssKb = ceilings.maxTotalPssKb,
            maxNativeAndGraphicsPssKb = Long.MAX_VALUE,
            maxPostWarmupSlopeKbPerCycle = ceilings.maxPostWarmupSlopeKbPerTeleport,
            maxPostWarmupMedianGrowthKb = ceilings.maxWindowMedianGrowthKb,
            warmupCycles = 0,
        )
        val eval = MemorySoakEvaluator.evaluatePlateau(delegatedSamples, delegatedCeiling)

        return SoakPlateauEvaluation(
            passed = eval.passed,
            postWarmupSampleCount = postWarmup.size,
            postWarmupSlopeKbPerTeleport = eval.slopeKbPerCycle,
            firstHalfMedianTotalPssKb = eval.earlyWindowMedianTotalPssKb,
            secondHalfMedianTotalPssKb = eval.lateWindowMedianTotalPssKb,
            windowMedianGrowthKb = eval.medianGrowthKb,
            peakTotalPssKb = eval.peakTotalPssKb,
            failureReasons = eval.violations,
        )
    }

    /**
     * Evaluate whether memory trim callbacks measurably reduced active cache residency and
     * graphics or native PSS.
     */
    fun evaluateTrimReclamation(
        beforePss: PssMemorySample,
        afterPss: PssMemorySample,
        beforeCache: CacheResidencySample,
        afterCache: CacheResidencySample,
    ): TrimReclamationEvaluation {
        val cacheBytesDelta = afterCache.totalResidentBytes - beforeCache.totalResidentBytes
        val vramMbDelta = afterCache.gpuVramUsedMb - beforeCache.gpuVramUsedMb
        val nativeDeltaKb = afterPss.nativePssKb - beforePss.nativePssKb
        val graphicsDeltaKb = afterPss.summaryGraphicsKb - beforePss.summaryGraphicsKb
        val totalDeltaKb = afterPss.totalPssKb - beforePss.totalPssKb

        val failures = ArrayList<String>()
        val cacheDropped = cacheBytesDelta < 0L || vramMbDelta < 0
        if (!cacheDropped) {
            failures += "Active cache residency did not decrease after trim " +
                "(before=${beforeCache.totalResidentBytes} B, after=${afterCache.totalResidentBytes} B, " +
                "vramBefore=${beforeCache.gpuVramUsedMb} MiB, vramAfter=${afterCache.gpuVramUsedMb} MiB)"
        }
        val graphicsOrNativeDropped = graphicsDeltaKb < 0 || nativeDeltaKb < 0
        val isSoftwareGl = beforePss.summaryGraphicsKb == 0 && afterPss.summaryGraphicsKb == 0
        val sharedPoolReclaimed = (beforeCache.sharedTexturePoolBytes <= 0L || afterCache.sharedTexturePoolBytes < beforeCache.sharedTexturePoolBytes) &&
            (beforeCache.sharedGeometryPoolBytes <= 0L || afterCache.sharedGeometryPoolBytes < beforeCache.sharedGeometryPoolBytes)
        val vramReclaimed = beforeCache.gpuVramUsedMb <= 0 || afterCache.gpuVramUsedMb < beforeCache.gpuVramUsedMb
        val softwareGlReclaimed = isSoftwareGl &&
            cacheDropped &&
            sharedPoolReclaimed &&
            vramReclaimed &&
            totalDeltaKb < 0 &&
            nativeDeltaKb <= SOFTWARE_GL_NATIVE_JITTER_TOLERANCE_KB
        if (!graphicsOrNativeDropped && !softwareGlReclaimed) {
            failures += "Neither summary.graphics nor nativePss decreased after trim " +
                "(native: ${beforePss.nativePssKb} -> ${afterPss.nativePssKb} KiB, " +
                "graphics: ${beforePss.summaryGraphicsKb} -> ${afterPss.summaryGraphicsKb} KiB, " +
                "total: ${beforePss.totalPssKb} -> ${afterPss.totalPssKb} KiB)"
        }

        return TrimReclamationEvaluation(
            passed = failures.isEmpty(),
            cacheBytesDelta = cacheBytesDelta,
            gpuVramMbDelta = vramMbDelta,
            nativePssDeltaKb = nativeDeltaKb,
            summaryGraphicsDeltaKb = graphicsDeltaKb,
            totalPssDeltaKb = totalDeltaKb,
            failureReasons = failures,
        )
    }

    /** Ordinary least-squares linear regression slope delegated to [MemorySoakEvaluator]. */
    internal fun ordinaryLeastSquaresSlope(values: List<Long>): Double = MemorySoakEvaluator.linearSlopeKbPerCycle(values.map { it.toDouble() })

    internal fun median(values: List<Long>): Long {
        require(values.isNotEmpty()) { "median requires a non-empty list" }
        return MemorySoakEvaluator.median(values)
    }
}

private fun formatDecimal(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

private fun escapeJson(value: String): String = buildString(value.length) {
    for (ch in value) {
        when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(ch)
        }
    }
}

private fun jsonStringArray(items: List<String>): String = items.joinToString(prefix = "[", postfix = "]", separator = ", ") { "\"${escapeJson(it)}\"" }

private fun pssToJson(pss: PssMemorySample): String = "{\"dalvikPssKb\": ${pss.dalvikPssKb}, \"nativePssKb\": ${pss.nativePssKb}, " +
    "\"summaryGraphicsKb\": ${pss.summaryGraphicsKb}, \"totalPssKb\": ${pss.totalPssKb}}"
