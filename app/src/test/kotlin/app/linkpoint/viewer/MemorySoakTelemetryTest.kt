package app.linkpoint.viewer

import app.linkpoint.core.DeviceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for [MemorySoakBudgetCeiling], [MemorySoakEvaluator], and [MemorySoakReport].
 *
 * Covers both positive plateau/trim behaviors and negative regression cases (simulated GPU/native
 * leaks across teleports and bypassed trim callbacks).
 */
class MemorySoakTelemetryTest {

    private fun standardProfile(): MemoryBudgetProfile = MemoryBudgetProfile.forDevice(
        maxHeapBytes = 512L * 1024L * 1024L,
        totalDeviceRamBytes = 6L * 1024L * 1024L * 1024L,
        vramBudgetMb = 256,
        isLowRamDevice = false,
        deviceTier = DeviceTier.STANDARD,
    )

    private fun constrainedProfile(): MemoryBudgetProfile = MemoryBudgetProfile.forDevice(
        maxHeapBytes = 256L * 1024L * 1024L,
        totalDeviceRamBytes = 3L * 1024L * 1024L * 1024L,
        vramBudgetMb = 128,
        isLowRamDevice = true,
        deviceTier = DeviceTier.CONSTRAINED,
    )

    @Test
    fun ceilingDerivedFromProfileScalesWithBudgetProfile() {
        val standard = MemorySoakBudgetCeiling.fromProfile(standardProfile())
        val constrained = MemorySoakBudgetCeiling.fromProfile(constrainedProfile())

        assertTrue("Standard ceiling should exceed constrained ceiling", standard.maxTotalPssKb > constrained.maxTotalPssKb)
        assertTrue(
            "Standard native+graphics ceiling should exceed constrained ceiling",
            standard.maxNativeAndGraphicsPssKb > constrained.maxNativeAndGraphicsPssKb,
        )
        assertTrue("Total ceiling must exceed native+graphics ceiling", standard.maxTotalPssKb > standard.maxNativeAndGraphicsPssKb)
        assertTrue(
            "Loopback-calibrated 6 GiB ceiling (${standard.maxTotalPssKb}KB) must stay below 800 MiB",
            standard.maxTotalPssKb < 800L * 1024L,
        )
        assertTrue(
            "Loopback-calibrated 6 GiB ceiling (${standard.maxTotalPssKb}KB) must stay above observed ATD baseline",
            standard.maxTotalPssKb > 450L * 1024L,
        )
        assertEquals(MemorySoakBudgetCeiling.DEFAULT_WARMUP_CYCLES, standard.warmupCycles)
    }

    @Test
    fun plateauEvaluatorPassesOnNoisyBoundedPlateauAfterWarmup() {
        val ceiling = MemorySoakBudgetCeiling.fromProfile(standardProfile(), warmupCycles = 2)
        // Warmup climbs from 180MB -> 260MB, then oscillates on a bounded ~260MB plateau (GC jitter).
        val pssSeriesKb = listOf(
            180_000,
            235_000,
            262_000,
            258_000,
            264_000,
            259_000,
            263_000,
            260_000,
            265_000,
            258_000,
            262_000,
            261_000,
        )
        val samples = pssSeriesKb.mapIndexed { idx, totalKb ->
            PssMemorySample(
                label = "Soak Region %02d".format(idx),
                cycleIndex = idx,
                dalvikPssKb = 60_000,
                nativePssKb = (totalKb - 110_000),
                graphicsPssKb = 50_000,
                totalPssKb = totalKb,
                gpuTextureBytes = 24L * 1024L * 1024L,
                gpuGeometryBytes = 4L * 1024L * 1024L,
                sharedPoolBytes = 8L * 1024L * 1024L,
                activeDrawnCount = 16,
            )
        }

        val eval = MemorySoakEvaluator.evaluatePlateau(samples, ceiling)
        assertTrue("Expected bounded plateau to pass, violations=${eval.violations}", eval.passed)
        assertTrue("Violations should be empty", eval.violations.isEmpty())
        assertEquals(samples.size, eval.totalSamples)
    }

    @Test
    fun plateauEvaluatorFailsOnSimulatedUnboundedTeleportLeak() {
        val ceiling = MemorySoakBudgetCeiling.fromProfile(standardProfile(), warmupCycles = 2)
        // Simulated leak: +12 MB retained per teleport across 12 cycles.
        val samples = List(12) { idx ->
            val leakedKb = idx * 12_288
            PssMemorySample(
                label = "Soak Region %02d".format(idx),
                cycleIndex = idx,
                dalvikPssKb = 60_000,
                nativePssKb = 100_000 + leakedKb / 2,
                graphicsPssKb = 60_000 + leakedKb / 2,
                totalPssKb = 220_000 + leakedKb,
                gpuTextureBytes = (16L + idx * 8L) * 1024L * 1024L,
                gpuGeometryBytes = (4L + idx * 2L) * 1024L * 1024L,
                sharedPoolBytes = 8L * 1024L * 1024L,
                activeDrawnCount = 16,
            )
        }

        val eval = MemorySoakEvaluator.evaluatePlateau(samples, ceiling)
        assertFalse("Simulated teleport leak must fail plateau evaluation", eval.passed)
        assertTrue("Expected slope or median growth violation, got ${eval.violations}", eval.violations.isNotEmpty())
        assertTrue("Expected positive slope > limit", eval.slopeKbPerCycle > ceiling.maxPostWarmupSlopeKbPerCycle)
    }

    @Test
    fun plateauEvaluatorFailsOnModeratePerTeleportLeakUnderTightenedCeiling() {
        val ceiling = MemorySoakBudgetCeiling.fromProfile(standardProfile(), warmupCycles = 2)
        // Moderate leak: +1.5 MiB (1,536 KB) retained per teleport across 12 cycles.
        // Previously passed under the 2,048 KB/cycle ceiling; must fail under the tightened 1,024 KB/cycle ceiling.
        val samples = List(12) { idx ->
            val leakedKb = idx * 1_536
            PssMemorySample(
                label = "Soak Region %02d".format(idx),
                cycleIndex = idx,
                dalvikPssKb = 60_000,
                nativePssKb = 100_000 + leakedKb / 2,
                graphicsPssKb = 60_000 + leakedKb / 2,
                totalPssKb = 220_000 + leakedKb,
                gpuTextureBytes = (16L + idx) * 1024L * 1024L,
                gpuGeometryBytes = 4L * 1024L * 1024L,
                sharedPoolBytes = 8L * 1024L * 1024L,
                activeDrawnCount = 16,
            )
        }

        val eval = MemorySoakEvaluator.evaluatePlateau(samples, ceiling)
        assertFalse("Moderate 1.5 MiB/cycle leak must fail tightened plateau evaluation", eval.passed)
        assertTrue("Expected slope violation, got ${eval.violations}", eval.violations.any { "slope" in it })
        assertTrue(
            "Expected slope (${eval.slopeKbPerCycle}) > ceiling (${ceiling.maxPostWarmupSlopeKbPerCycle})",
            eval.slopeKbPerCycle > ceiling.maxPostWarmupSlopeKbPerCycle,
        )
    }

    @Test
    fun ceilingFromProfileHonorsOptionalSlopeAndGrowthOverrides() {
        val custom = MemorySoakBudgetCeiling.fromProfile(
            profile = standardProfile(),
            warmupCycles = 3,
            maxPostWarmupSlopeKbPerCycle = 512.0,
            maxPostWarmupMedianGrowthKb = 6L * 1024L,
        )
        assertEquals(3, custom.warmupCycles)
        assertEquals(512.0, custom.maxPostWarmupSlopeKbPerCycle, 0.001)
        assertEquals(6L * 1024L, custom.maxPostWarmupMedianGrowthKb)

        val sanitized = MemorySoakBudgetCeiling.fromProfile(
            profile = standardProfile(),
            warmupCycles = -1,
            maxPostWarmupSlopeKbPerCycle = Double.NaN,
            maxPostWarmupMedianGrowthKb = -500L,
        )
        assertEquals(0, sanitized.warmupCycles)
        assertEquals(MemorySoakBudgetCeiling.DEFAULT_MAX_SLOPE_KB_PER_CYCLE, sanitized.maxPostWarmupSlopeKbPerCycle, 0.001)
        assertEquals(0L, sanitized.maxPostWarmupMedianGrowthKb)
    }

    @Test
    fun backgroundTrimEvaluatorRequiresCacheResidencyDropWithoutRequiringPssDrop() {
        val preTrim = PssMemorySample(
            label = "pre-trim",
            cycleIndex = 10,
            dalvikPssKb = 72_000,
            nativePssKb = 140_000,
            graphicsPssKb = 95_000,
            totalPssKb = 307_000,
            gpuTextureBytes = 48L * 1024L * 1024L,
            gpuGeometryBytes = 12L * 1024L * 1024L,
            sharedPoolBytes = 16L * 1024L * 1024L,
            activeDrawnCount = 16,
        )

        val postUnchangedCache = preTrim.copy(label = "post-TRIM_MEMORY_BACKGROUND", cycleIndex = 11)
        val failedEval = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "TRIM_MEMORY_BACKGROUND",
            preTrimSample = preTrim,
            postTrimSample = postUnchangedCache,
            requireCacheResidencyDrop = true,
            requireNativeOrGraphicsPssDrop = false,
        )
        assertFalse("TRIM_MEMORY_BACKGROUND must fail when cache residency does not drop", failedEval.passed)
        assertEquals(1, failedEval.violations.size)

        val postDroppedCacheOnly = preTrim.copy(
            label = "post-TRIM_MEMORY_BACKGROUND",
            cycleIndex = 11,
            gpuTextureBytes = 12L * 1024L * 1024L,
            sharedPoolBytes = 0L,
        )
        val passedEval = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "TRIM_MEMORY_BACKGROUND",
            preTrimSample = preTrim,
            postTrimSample = postDroppedCacheOnly,
            requireCacheResidencyDrop = true,
            requireNativeOrGraphicsPssDrop = false,
        )
        assertTrue("TRIM_MEMORY_BACKGROUND should pass when cache residency drops even without PSS drop", passedEval.passed)
        assertTrue(passedEval.cacheResidencyDeltaBytes > 0L)

        // When requireNativeOrGraphicsPssDrop = true (as enforced by MultiTeleportPssSoakInstrumentationTest),
        // dropping only cache residency without native/graphics PSS reduction must fail on hardware GLES.
        val strictFailedEval = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "TRIM_MEMORY_BACKGROUND",
            preTrimSample = preTrim,
            postTrimSample = postDroppedCacheOnly,
            requireCacheResidencyDrop = true,
            requireNativeOrGraphicsPssDrop = true,
        )
        assertFalse(
            "TRIM_MEMORY_BACKGROUND with requireNativeOrGraphicsPssDrop=true must fail when PSS does not drop",
            strictFailedEval.passed,
        )
    }

    @Test
    fun backgroundTrimWithPssGateRespectsSwiftShaderNativeJitterTolerance() {
        val preTrim = PssMemorySample(
            label = "pre-trim",
            cycleIndex = 11,
            dalvikPssKb = 14_200,
            nativePssKb = 37_098,
            graphicsPssKb = 0,
            totalPssKb = 433_257,
            gpuTextureBytes = 151_360L,
            gpuGeometryBytes = 1_308L,
            sharedPoolBytes = 38_592L,
        )
        val postWithinTolerance = preTrim.copy(
            label = "post-TRIM_MEMORY_BACKGROUND",
            cycleIndex = 13,
            dalvikPssKb = 12_005,
            nativePssKb = 37_098 + 1_024,
            totalPssKb = 432_686,
            gpuTextureBytes = 0L,
            sharedPoolBytes = 0L,
        )
        val passEval = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "TRIM_MEMORY_BACKGROUND",
            preTrimSample = preTrim,
            postTrimSample = postWithinTolerance,
            requireCacheResidencyDrop = true,
            requireNativeOrGraphicsPssDrop = true,
        )
        assertTrue(
            "SwiftShader TRIM_MEMORY_BACKGROUND should accept bounded native jitter when caches and total PSS drop: ${passEval.violations}",
            passEval.passed,
        )

        val postExceedsTolerance = postWithinTolerance.copy(
            nativePssKb = preTrim.nativePssKb + MemorySoakEvaluator.SOFTWARE_GL_NATIVE_JITTER_TOLERANCE_KB + 1,
        )
        val failEval = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "TRIM_MEMORY_BACKGROUND",
            preTrimSample = preTrim,
            postTrimSample = postExceedsTolerance,
            requireCacheResidencyDrop = true,
            requireNativeOrGraphicsPssDrop = true,
        )
        assertFalse(
            "SwiftShader TRIM_MEMORY_BACKGROUND must fail when native jitter exceeds tolerance",
            failEval.passed,
        )
    }

    @Test
    fun trimEvaluatorPassesWhenCacheResidencyAndGraphicsNativePssDecrease() {
        val preTrim = PssMemorySample(
            label = "pre-trim",
            cycleIndex = 10,
            dalvikPssKb = 72_000,
            nativePssKb = 140_000,
            graphicsPssKb = 95_000,
            totalPssKb = 307_000,
            gpuTextureBytes = 48L * 1024L * 1024L,
            gpuGeometryBytes = 12L * 1024L * 1024L,
            sharedPoolBytes = 16L * 1024L * 1024L,
            activeDrawnCount = 16,
        )
        val postTrim = PssMemorySample(
            label = "post-onLowMemory",
            cycleIndex = 11,
            dalvikPssKb = 68_000,
            nativePssKb = 115_000,
            graphicsPssKb = 70_000,
            totalPssKb = 253_000,
            gpuTextureBytes = 8L * 1024L * 1024L,
            gpuGeometryBytes = 2L * 1024L * 1024L,
            sharedPoolBytes = 0L,
            activeDrawnCount = 16,
        )

        val eval = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "onLowMemory",
            preTrimSample = preTrim,
            postTrimSample = postTrim,
        )
        assertTrue("Expected trim reclamation to pass, violations=${eval.violations}", eval.passed)
        assertTrue("Expected positive cache drop", eval.cacheResidencyDeltaBytes > 0L)
        assertTrue("Expected positive native+graphics PSS drop", eval.nativeAndGraphicsPssDeltaKb > 0)
    }

    @Test
    fun trimEvaluatorFailsWhenTrimIsBypassedAndAllocationsRemainRetained() {
        val preTrim = PssMemorySample(
            label = "pre-trim",
            cycleIndex = 10,
            dalvikPssKb = 72_000,
            nativePssKb = 140_000,
            graphicsPssKb = 95_000,
            totalPssKb = 307_000,
            gpuTextureBytes = 48L * 1024L * 1024L,
            gpuGeometryBytes = 12L * 1024L * 1024L,
            sharedPoolBytes = 16L * 1024L * 1024L,
            activeDrawnCount = 16,
        )
        // Bypassed trim: neither cache residency nor graphics/native PSS decreased.
        val postBypass = preTrim.copy(
            label = "post-bypassed-trim",
            cycleIndex = 11,
            nativePssKb = 141_000,
            graphicsPssKb = 96_000,
            totalPssKb = 309_000,
        )

        val eval = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "bypassed-trim",
            preTrimSample = preTrim,
            postTrimSample = postBypass,
        )
        assertFalse("Bypassed trim must fail evaluation", eval.passed)
        assertEquals(2, eval.violations.size)
    }

    @Test
    fun trimEvaluatorPassesOnSoftwareGlWhenCachesAndTotalPssDropDespiteTinyNativeJitter() {
        // Exact telemetry observed on SwiftShader API 34 ATD (CI run 50542798506):
        // graphicsPssKb == 0, 100% of gpuTextureBytes and sharedPoolBytes reclaimed,
        // totalPssKb dropped by 1,969 KB, while nativePssKb ticked up +32 KB from allocator noise.
        val preTrim = PssMemorySample(
            label = "pre-trim",
            cycleIndex = 11,
            dalvikPssKb = 12_712,
            nativePssKb = 36_133,
            graphicsPssKb = 0,
            totalPssKb = 422_917,
            gpuTextureBytes = 173_232L,
            gpuGeometryBytes = 1_308L,
            sharedPoolBytes = 38_592L,
        )
        val postTrim = PssMemorySample(
            label = "post-onLowMemory",
            cycleIndex = 14,
            dalvikPssKb = 10_748,
            nativePssKb = 36_165,
            graphicsPssKb = 0,
            totalPssKb = 420_948,
            gpuTextureBytes = 0L,
            gpuGeometryBytes = 1_308L,
            sharedPoolBytes = 0L,
        )

        val eval = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "onLowMemory",
            preTrimSample = preTrim,
            postTrimSample = postTrim,
        )
        assertTrue("Expected software-GL trim reclamation to pass, violations=${eval.violations}", eval.passed)
        assertEquals(173_232L + 38_592L, eval.cacheResidencyDeltaBytes)
        assertEquals(1_969, eval.totalPssDeltaKb)
    }

    @Test
    fun trimEvaluatorPassesOnSoftwareGlWhenCachesAndTotalPssDropDespiteAllocatorJitterDuringOnLowMemory() {
        // Exact telemetry observed on SwiftShader API 34 ATD (CI run 50590509526, commit dd90437366):
        // graphicsPssKb == 0, cache residency dropped by 189,952 B, totalPssKb dropped by 571 KB
        // (433,257 -> 432,686 KB), while nativePssKb jittered up +1,624 KB (37,098 -> 38,722 KB).
        val preTrim = PssMemorySample(
            label = "pre-trim",
            cycleIndex = 11,
            dalvikPssKb = 14_200,
            nativePssKb = 37_098,
            graphicsPssKb = 0,
            totalPssKb = 433_257,
            gpuTextureBytes = 151_360L,
            gpuGeometryBytes = 1_308L,
            sharedPoolBytes = 38_592L,
        )
        val postTrim = PssMemorySample(
            label = "post-onLowMemory",
            cycleIndex = 14,
            dalvikPssKb = 12_005,
            nativePssKb = 38_722,
            graphicsPssKb = 0,
            totalPssKb = 432_686,
            gpuTextureBytes = 0L,
            gpuGeometryBytes = 1_308L,
            sharedPoolBytes = 0L,
        )

        val eval = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "onLowMemory",
            preTrimSample = preTrim,
            postTrimSample = postTrim,
        )
        assertTrue("Expected software-GL onLowMemory reclamation to pass, violations=${eval.violations}", eval.passed)
        assertEquals(189_952L, eval.cacheResidencyDeltaBytes)
        assertEquals(571, eval.totalPssDeltaKb)
        assertEquals(-1_624, eval.nativeAndGraphicsPssDeltaKb)
    }

    @Test
    fun trimEvaluatorFailsOnSoftwareGlWhenGpuOrSharedCacheFailsToReclaim() {
        val preTrim = PssMemorySample(
            label = "pre-trim",
            cycleIndex = 11,
            dalvikPssKb = 12_712,
            nativePssKb = 36_133,
            graphicsPssKb = 0,
            totalPssKb = 422_917,
            gpuTextureBytes = 173_232L,
            gpuGeometryBytes = 1_308L,
            sharedPoolBytes = 38_592L,
        )

        // GPU textures not reclaimed even though sharedPoolBytes and totalPssKb dropped.
        val gpuNotReclaimed = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "onLowMemory",
            preTrimSample = preTrim,
            postTrimSample = preTrim.copy(
                label = "post-gpu-stuck",
                dalvikPssKb = 10_748,
                nativePssKb = 36_165,
                totalPssKb = 420_948,
                sharedPoolBytes = 0L,
            ),
        )
        assertFalse("Software-GL trim must fail when GPU textures do not reclaim", gpuNotReclaimed.passed)

        // Shared pool not reclaimed even though GPU textures and totalPssKb dropped.
        val sharedNotReclaimed = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "onLowMemory",
            preTrimSample = preTrim,
            postTrimSample = preTrim.copy(
                label = "post-shared-stuck",
                dalvikPssKb = 10_748,
                nativePssKb = 36_165,
                totalPssKb = 420_948,
                gpuTextureBytes = 0L,
            ),
        )
        assertFalse("Software-GL trim must fail when shared pool does not reclaim", sharedNotReclaimed.passed)

        // Total PSS did not drop.
        val totalNotDropped = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "onLowMemory",
            preTrimSample = preTrim,
            postTrimSample = preTrim.copy(
                label = "post-total-flat",
                nativePssKb = 36_165,
                totalPssKb = 422_917,
                gpuTextureBytes = 0L,
                sharedPoolBytes = 0L,
            ),
        )
        assertFalse("Software-GL trim must fail when total PSS does not drop", totalNotDropped.passed)

        // Native PSS grew beyond allocator jitter tolerance.
        val nativeSpike = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "onLowMemory",
            preTrimSample = preTrim,
            postTrimSample = preTrim.copy(
                label = "post-native-spike",
                dalvikPssKb = 10_000,
                nativePssKb = 36_133 + MemorySoakEvaluator.SOFTWARE_GL_NATIVE_JITTER_TOLERANCE_KB + 1,
                totalPssKb = 420_948,
                gpuTextureBytes = 0L,
                sharedPoolBytes = 0L,
            ),
        )
        assertFalse("Software-GL trim must fail when native PSS spikes beyond jitter tolerance", nativeSpike.passed)

        // Bypassed trim on software GL.
        val bypassed = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "bypassed-onLowMemory",
            preTrimSample = preTrim,
            postTrimSample = preTrim.copy(label = "post-bypass"),
        )
        assertFalse("Bypassed software-GL trim must fail", bypassed.passed)
        assertEquals(2, bypassed.violations.size)
    }

    @Test
    fun reportToJsonEmitsStructuredFieldsForCiArchiving() {
        val ceiling = MemorySoakBudgetCeiling.fromProfile(standardProfile())
        val sample = PssMemorySample(
            label = "Soak Region 01",
            cycleIndex = 1,
            dalvikPssKb = 50_000,
            nativePssKb = 80_000,
            graphicsPssKb = 40_000,
            totalPssKb = 170_000,
            gpuTextureBytes = 10_000_000L,
            gpuGeometryBytes = 2_000_000L,
            sharedPoolBytes = 3_000_000L,
            activeDrawnCount = 12,
            timestampMs = 1_700_000_000_000L,
        )
        val plateau = MemorySoakEvaluator.evaluatePlateau(List(6) { sample.copy(cycleIndex = it) }, ceiling)
        val trim = MemorySoakEvaluator.evaluateTrimReclamation(
            stageName = "TRIM_MEMORY_BACKGROUND",
            preTrimSample = sample,
            postTrimSample = sample.copy(
                label = "post-trim",
                nativePssKb = 70_000,
                graphicsPssKb = 32_000,
                totalPssKb = 152_000,
                gpuTextureBytes = 4_000_000L,
            ),
        )
        val report = MemorySoakReport(
            suiteName = "MultiTeleportPssSoakInstrumentationTest",
            backend = "filament",
            regionCount = 10,
            budgetCeiling = ceiling,
            teleportSamples = listOf(sample),
            plateauEvaluation = plateau,
            trimEvaluations = listOf(trim),
        )
        val json = report.toJson()
        assertTrue(json.contains("\"suiteName\": \"MultiTeleportPssSoakInstrumentationTest\""))
        assertTrue(json.contains("\"backend\": \"filament\""))
        assertTrue(json.contains("\"dalvikPssKb\":50000"))
        assertTrue(json.contains("\"nativePssKb\":80000"))
        assertTrue(json.contains("\"graphicsPssKb\":40000"))
        assertTrue(json.contains("\"totalPssKb\":170000"))
        assertTrue(json.contains("\"stageName\": \"TRIM_MEMORY_BACKGROUND\""))
    }
}
