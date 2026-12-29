package app.linkpoint.viewer.diagnostics

import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.MemorySoakBudgetCeiling
import app.linkpoint.viewer.MemorySoakEvaluator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeleportPssSoakReportTest {

    private fun testProfile(): MemoryBudgetProfile = MemoryBudgetProfile.forDevice(
        maxHeapBytes = 512L * 1024L * 1024L,
        totalDeviceRamBytes = 6L * 1024L * 1024L * 1024L,
        vramBudgetMb = 256,
    )

    private fun sample(
        cycle: Int,
        totalPssKb: Int,
        isWarmup: Boolean = cycle < 2,
        nativePssKb: Int = totalPssKb / 2,
        graphicsKb: Int = totalPssKb / 4,
        dalvikKb: Int = totalPssKb - nativePssKb - graphicsKb,
    ): TeleportCycleSample = TeleportCycleSample(
        cycleIndex = cycle,
        regionIndex = cycle,
        regionName = "Mock Region $cycle",
        isWarmup = isWarmup,
        pss = PssMemorySample(
            dalvikPssKb = dalvikKb,
            nativePssKb = nativePssKb,
            summaryGraphicsKb = graphicsKb,
            totalPssKb = totalPssKb,
        ),
        cache = CacheResidencySample(
            sharedTexturePoolBytes = 4L * 1024L * 1024L,
            sharedGeometryPoolBytes = 1L * 1024L * 1024L,
            gpuVramUsedMb = 12,
            drawnObjects = 18,
        ),
        texturesDecoded = 8,
        meshesDecoded = 2,
    )

    @Test
    fun evaluatorDelegatesThresholdsAndLoopbackCeilingsToMemorySoakTelemetry() {
        val profile = testProfile()
        val unified = MemorySoakBudgetCeiling.fromProfile(profile)
        val ceilings = TeleportPssSoakEvaluator.deriveBudgetCeilings(profile)

        assertEquals(MemorySoakBudgetCeiling.DEFAULT_MAX_SLOPE_KB_PER_CYCLE, TeleportPssSoakEvaluator.DEFAULT_MAX_SLOPE_KB_PER_TELEPORT, 0.001)
        assertEquals(MemorySoakBudgetCeiling.DEFAULT_MAX_MEDIAN_GROWTH_KB, TeleportPssSoakEvaluator.DEFAULT_MAX_WINDOW_MEDIAN_GROWTH_KB)
        assertEquals(MemorySoakEvaluator.SOFTWARE_GL_NATIVE_JITTER_TOLERANCE_KB, TeleportPssSoakEvaluator.SOFTWARE_GL_NATIVE_JITTER_TOLERANCE_KB)
        assertEquals(unified.maxTotalPssKb, ceilings.maxTotalPssKb)
        assertEquals(unified.maxPostWarmupSlopeKbPerCycle, ceilings.maxPostWarmupSlopeKbPerTeleport, 0.001)
        assertEquals(unified.maxPostWarmupMedianGrowthKb, ceilings.maxWindowMedianGrowthKb)
        assertTrue(
            "Loopback-calibrated ceiling (${ceilings.maxTotalPssKb} KiB) must stay below 800 MiB",
            ceilings.maxTotalPssKb < 800L * 1024L,
        )

        // A moderate 1.5 MiB/teleport leak previously slipped past 4,096 KiB/teleport;
        // unified 1,024 KiB/teleport slope limit must fail it.
        val moderateLeakSamples = (0 until 12).map { idx ->
            val leakedKb = if (idx < 2) 200_000 else 210_000 + (idx - 2) * 1_536
            sample(cycle = idx, totalPssKb = leakedKb)
        }
        val eval = TeleportPssSoakEvaluator.evaluateSoakPlateau(moderateLeakSamples, ceilings)
        assertFalse("Moderate 1.5 MiB/teleport leak must fail unified slope ceiling", eval.passed)
        assertTrue(
            "Expected slope failure reason, got ${eval.failureReasons}",
            eval.failureReasons.any { it.contains("slope", ignoreCase = true) },
        )
    }

    @Test
    fun plateauWithinBudgetAndSlopeCeilingsPasses() {
        val ceilings = TeleportPssSoakEvaluator.deriveBudgetCeilings(testProfile())
        // 2 warmup cycles rising from 180 MiB to 240 MiB, followed by 10 oscillating plateau cycles.
        val pssSeriesKb = listOf(
            180_000,
            240_000,
            245_000,
            242_000,
            248_000,
            244_000,
            247_000,
            243_000,
            249_000,
            245_000,
            246_000,
            244_000,
        )
        val samples = pssSeriesKb.mapIndexed { idx, pss -> sample(cycle = idx, totalPssKb = pss) }
        val eval = TeleportPssSoakEvaluator.evaluateSoakPlateau(samples, ceilings)

        assertTrue("Expected plateau to pass, failures=${eval.failureReasons}", eval.passed)
        assertEquals(10, eval.postWarmupSampleCount)
        assertTrue("Expected near-zero slope, got ${eval.postWarmupSlopeKbPerTeleport}", eval.postWarmupSlopeKbPerTeleport < 500.0)
        assertTrue("Expected peak within ceiling", eval.peakTotalPssKb <= ceilings.maxTotalPssKb)
    }

    @Test
    fun simulatedLinearGpuLeakFailsSlopeAndWindowChecks() {
        val ceilings = TeleportPssSoakEvaluator.deriveBudgetCeilings(testProfile())
        // Simulate leaking 12 MiB (12,288 KiB) of GPU handles on every teleport after warmup.
        val samples = (0 until 12).map { idx ->
            val leakedKb = if (idx < 2) 200_000 else 210_000 + (idx - 2) * 12_288
            sample(cycle = idx, totalPssKb = leakedKb)
        }
        val eval = TeleportPssSoakEvaluator.evaluateSoakPlateau(samples, ceilings)

        assertFalse("Expected simulated linear leak to fail plateau check", eval.passed)
        assertTrue(
            "Expected slope failure reason, got ${eval.failureReasons}",
            eval.failureReasons.any { it.contains("slope", ignoreCase = true) },
        )
        assertTrue(
            "Expected median growth failure reason, got ${eval.failureReasons}",
            eval.failureReasons.any { it.contains("median", ignoreCase = true) },
        )
    }

    @Test
    fun peakPssExceedingProfileBudgetCeilingFails() {
        val ceilings = TeleportPssSoakEvaluator.deriveBudgetCeilings(testProfile())
        val overCeilingKb = (ceilings.maxTotalPssKb + 64_000L).toInt()
        val samples = (0 until 12).map { idx -> sample(cycle = idx, totalPssKb = overCeilingKb) }
        val eval = TeleportPssSoakEvaluator.evaluateSoakPlateau(samples, ceilings)

        assertFalse("Expected over-ceiling PSS to fail", eval.passed)
        assertTrue(
            "Expected budget ceiling failure reason, got ${eval.failureReasons}",
            eval.failureReasons.any { it.contains("ceiling", ignoreCase = true) },
        )
    }

    @Test
    fun trimReclamationPassesWhenCacheResidencyAndGraphicsOrNativePssDrop() {
        val beforePss = PssMemorySample(dalvikPssKb = 60_000, nativePssKb = 110_000, summaryGraphicsKb = 80_000, totalPssKb = 250_000)
        val afterPss = PssMemorySample(dalvikPssKb = 52_000, nativePssKb = 95_000, summaryGraphicsKb = 55_000, totalPssKb = 202_000)
        val beforeCache = CacheResidencySample(sharedTexturePoolBytes = 16L * 1024 * 1024, sharedGeometryPoolBytes = 4L * 1024 * 1024, gpuVramUsedMb = 24)
        val afterCache = CacheResidencySample(sharedTexturePoolBytes = 2L * 1024 * 1024, sharedGeometryPoolBytes = 0L, gpuVramUsedMb = 6)

        val eval = TeleportPssSoakEvaluator.evaluateTrimReclamation(beforePss, afterPss, beforeCache, afterCache)
        assertTrue("Expected trim reclamation to pass, failures=${eval.failureReasons}", eval.passed)
        assertTrue(eval.cacheBytesDelta < 0L)
        assertTrue(eval.nativePssDeltaKb < 0)
        assertTrue(eval.summaryGraphicsDeltaKb < 0)
    }

    @Test
    fun bypassedTrimFailsReclamationCheck() {
        val pss = PssMemorySample(dalvikPssKb = 60_000, nativePssKb = 110_000, summaryGraphicsKb = 80_000, totalPssKb = 250_000)
        val cache = CacheResidencySample(sharedTexturePoolBytes = 16L * 1024 * 1024, sharedGeometryPoolBytes = 4L * 1024 * 1024, gpuVramUsedMb = 24)

        val eval = TeleportPssSoakEvaluator.evaluateTrimReclamation(pss, pss, cache, cache)
        assertFalse("Expected bypassed trim to fail", eval.passed)
        assertEquals(2, eval.failureReasons.size)
    }

    @Test
    fun trimReclamationPassesOnSoftwareGlWhenCachesAndTotalPssDropDespiteTinyNativeJitter() {
        val beforePss = PssMemorySample(dalvikPssKb = 12_712, nativePssKb = 36_133, summaryGraphicsKb = 0, totalPssKb = 422_917)
        val afterPss = PssMemorySample(dalvikPssKb = 10_748, nativePssKb = 36_165, summaryGraphicsKb = 0, totalPssKb = 420_948)
        val beforeCache = CacheResidencySample(sharedTexturePoolBytes = 38_592L, sharedGeometryPoolBytes = 0L, gpuVramUsedMb = 21)
        val afterCache = CacheResidencySample(sharedTexturePoolBytes = 0L, sharedGeometryPoolBytes = 0L, gpuVramUsedMb = 0)

        val eval = TeleportPssSoakEvaluator.evaluateTrimReclamation(beforePss, afterPss, beforeCache, afterCache)
        assertTrue("Expected software-GL trim reclamation to pass, failures=${eval.failureReasons}", eval.passed)
        assertTrue(eval.cacheBytesDelta < 0L)
        assertTrue(eval.totalPssDeltaKb < 0)

        // Bypassed trim on software GL must still fail.
        val bypassed = TeleportPssSoakEvaluator.evaluateTrimReclamation(beforePss, beforePss, beforeCache, beforeCache)
        assertFalse("Expected bypassed software-GL trim to fail", bypassed.passed)
        assertEquals(2, bypassed.failureReasons.size)

        // Software GL with VRAM stuck must fail.
        val vramStuck = TeleportPssSoakEvaluator.evaluateTrimReclamation(
            beforePss,
            afterPss,
            beforeCache,
            afterCache.copy(gpuVramUsedMb = 21),
        )
        assertFalse("Expected software-GL trim with un-reclaimed VRAM to fail", vramStuck.passed)

        // Exact CI run 50590509526 telemetry: graphics=0, native +1,624 KB, total -571 KB, caches reclaimed.
        val ciBeforePss = PssMemorySample(dalvikPssKb = 14_200, nativePssKb = 37_098, summaryGraphicsKb = 0, totalPssKb = 433_257)
        val ciAfterPss = PssMemorySample(dalvikPssKb = 12_005, nativePssKb = 38_722, summaryGraphicsKb = 0, totalPssKb = 432_686)
        val ciEval = TeleportPssSoakEvaluator.evaluateTrimReclamation(ciBeforePss, ciAfterPss, beforeCache, afterCache)
        assertTrue("Expected software-GL trim with +1,624 KB native jitter to pass, failures=${ciEval.failureReasons}", ciEval.passed)
        assertEquals(1_624, ciEval.nativePssDeltaKb)
        assertEquals(-571, ciEval.totalPssDeltaKb)

        // Native PSS spike beyond SOFTWARE_GL_NATIVE_JITTER_TOLERANCE_KB must still fail.
        val nativeSpike = TeleportPssSoakEvaluator.evaluateTrimReclamation(
            ciBeforePss,
            ciAfterPss.copy(
                nativePssKb = ciBeforePss.nativePssKb + TeleportPssSoakEvaluator.SOFTWARE_GL_NATIVE_JITTER_TOLERANCE_KB + 1,
            ),
            beforeCache,
            afterCache,
        )
        assertFalse("Expected software-GL trim with native spike beyond tolerance to fail", nativeSpike.passed)
    }

    @Test
    fun summarySerializesStructuredJsonWithAllRequiredFields() {
        val ceilings = TeleportPssSoakEvaluator.deriveBudgetCeilings(testProfile())
        val samples = (0 until 6).map { idx -> sample(cycle = idx, totalPssKb = 220_000 + (idx % 2) * 1_000) }
        val plateau = TeleportPssSoakEvaluator.evaluateSoakPlateau(samples, ceilings)
        val trimSample = TrimReclamationSample(
            levelsDispatched = listOf("TRIM_MEMORY_UI_HIDDEN", "TRIM_MEMORY_BACKGROUND", "onLowMemory"),
            beforePss = samples.last().pss,
            afterPss = PssMemorySample(dalvikPssKb = 48_000, nativePssKb = 90_000, summaryGraphicsKb = 40_000, totalPssKb = 178_000),
            beforeCache = samples.last().cache,
            afterCache = CacheResidencySample(sharedTexturePoolBytes = 0L, sharedGeometryPoolBytes = 0L, gpuVramUsedMb = 2),
        )
        val trimEval = TeleportPssSoakEvaluator.evaluateTrimReclamation(
            beforePss = trimSample.beforePss,
            afterPss = trimSample.afterPss,
            beforeCache = trimSample.beforeCache,
            afterCache = trimSample.afterCache,
        )
        val summary = TeleportPssSoakSummary(
            backend = "filament",
            totalTeleports = 6,
            warmupTeleports = 2,
            ceilings = ceilings,
            samples = samples,
            plateau = plateau,
            trimSample = trimSample,
            trimEvaluation = trimEval,
        )

        val json = summary.toJson()
        assertTrue(json.contains("\"backend\": \"filament\""))
        assertTrue(json.contains("\"dalvikPssKb\""))
        assertTrue(json.contains("\"nativePssKb\""))
        assertTrue(json.contains("\"summaryGraphicsKb\""))
        assertTrue(json.contains("\"totalPssKb\""))
        assertTrue(json.contains("\"maxTotalPssKb\""))
        assertTrue(json.contains("\"TRIM_MEMORY_UI_HIDDEN\""))
        assertTrue(json.contains("\"onLowMemory\""))
        assertTrue(summary.passed)
    }
}
