package app.linkpoint.viewer.world.shared

import android.os.Build
import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.world.AdaptiveVSyncController
import app.linkpoint.viewer.world.DevicePowerState
import app.linkpoint.viewer.world.DisplayPowerTelemetry
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.PerformanceHintSessionAdapter
import app.linkpoint.viewer.world.RenderPerformanceHintController
import app.linkpoint.viewer.world.ThermalHeadroomPoller
import app.linkpoint.viewer.world.ThermalHeadroomTier
import app.linkpoint.viewer.world.VSyncMode
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor.BudgetTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Deterministic, simulated-clock JVM thermal soak tests for the closed-loop frame-pacing stack:
 * [SharedFramePacingCoordinator], [AdaptiveFrameGovernor], [AdaptiveVSyncController],
 * [ThermalHeadroomPoller], and [RenderPerformanceHintController].
 *
 * All scenarios use production hysteresis defaults (10 step-down / 45 step-up frames in
 * [AdaptiveFrameGovernor]; 6 behind / 90 healthy frames in [AdaptiveVSyncController]), fixed
 * pseudo-random seeds, and zero `Thread.sleep` calls so 18,000+ simulated frames execute
 * deterministically in milliseconds.
 */
class AdaptiveFrameGovernorThermalSoakTest {

    private data class RecordedAdpfWorkDuration(
        val totalDurationNanos: Long,
        val cpuDurationNanos: Long,
        val gpuDurationNanos: Long,
        val workPeriodStartTimestampNanos: Long,
    )

    private data class FrameWorkload(
        val cpuWorkNanos: Long,
        val gpuWaitNanos: Long = 0L,
        val extraFrameStallNanos: Long = 0L,
    )

    private class RecordingHintSession : PerformanceHintSessionAdapter {
        var structuredReportCount: Int = 0
            private set
        var legacyReportCount: Int = 0
            private set
        var lastStructuredReport: RecordedAdpfWorkDuration? = null
            private set
        val updatedTargetsNanos = mutableListOf<Long>()
        var closeCount: Int = 0
            private set

        override fun reportActualWorkDuration(actualDurationNanos: Long) {
            legacyReportCount++
        }

        override fun reportActualWorkDuration(
            totalDurationNanos: Long,
            cpuDurationNanos: Long,
            gpuDurationNanos: Long,
            workPeriodStartTimestampNanos: Long,
        ) {
            structuredReportCount++
            lastStructuredReport = RecordedAdpfWorkDuration(
                totalDurationNanos = totalDurationNanos,
                cpuDurationNanos = cpuDurationNanos,
                gpuDurationNanos = gpuDurationNanos,
                workPeriodStartTimestampNanos = workPeriodStartTimestampNanos,
            )
        }

        override fun updateTargetWorkDuration(targetDurationNanos: Long) {
            updatedTargetsNanos += targetDurationNanos
        }

        override fun close() {
            closeCount++
        }
    }

    private data class TierTransitionEvent(
        val renderedFrameIndex: Int,
        val elapsedMs: Long,
        val fromTier: BudgetTier,
        val toTier: BudgetTier,
    )

    private data class SoakSummary(
        val totalVsyncTicks: Int,
        val renderedFrames: Int,
        val simulatedDurationMs: Long,
        val headroomPollCount: Int,
        val tierTransitions: List<TierTransitionEvent>,
        val targetFpsTransitions: Int,
        val maxEmaFrameMs: Float,
        val minEmaFrameMs: Float,
    ) {
        val simulatedMinutes: Double
            get() = simulatedDurationMs / 60_000.0

        val tierTransitionsPerMinute: Double
            get() = if (simulatedMinutes > 0.0) tierTransitions.size / simulatedMinutes else 0.0
    }

    /**
     * Closed-loop simulated-clock harness matching production wiring in `GlesWorldRenderer` and
     * `WorldRenderer` with production hysteresis defaults.
     */
    private class SimulatedPacingHarness(
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        private val refreshRateHz: Float = AdaptiveVSyncController.DEFAULT_REFRESH_HZ,
        private val vsyncMode: VSyncMode = VSyncMode.ADAPTIVE,
        private val frameRateCap: FrameRateCap = FrameRateCap.AUTO,
        private val isCharging: Boolean = true,
        private val batteryPercent: Int = 100,
        private val headroomCurve: (elapsedMs: Long) -> Float?,
        private val osThermalThrottlingCurve: (elapsedMs: Long) -> Boolean = { false },
    ) {
        val coordinator = SharedFramePacingCoordinator(
            deviceTier = deviceTier,
            vsyncController = AdaptiveVSyncController(),
            frameGovernor = AdaptiveFrameGovernor(deviceTier = deviceTier),
        )
        val hintSession = RecordingHintSession()
        var sessionCreateCount: Int = 0
            private set
        var initialTargetDurationNanos: Long = 0L
            private set
        val performanceHintController = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            sessionFactory = { _, targetWorkDurationNanos ->
                sessionCreateCount++
                initialTargetDurationNanos = targetWorkDurationNanos
                hintSession
            },
            tidProvider = { 7001 },
        )

        private val startTimeNs = 1_000_000_000L
        var nowNs: Long = startTimeNs
            private set
        val elapsedMs: Long
            get() = (nowNs - startTimeNs) / 1_000_000L

        var headroomProviderCalls: Int = 0
            private set
        val pollTimestampsMs = mutableListOf<Long>()

        val thermalHeadroomPoller = ThermalHeadroomPoller(
            sdkInt = Build.VERSION_CODES.R,
            clockMs = { nowNs / 1_000_000L },
            headroomProvider = { forecastSeconds ->
                assertEquals(ThermalHeadroomPoller.THERMAL_HEADROOM_FORECAST_SECONDS, forecastSeconds)
                headroomProviderCalls++
                pollTimestampsMs += (nowNs / 1_000_000L)
                headroomCurve(elapsedMs)
            },
        )

        private var pendingForceSync: Boolean = true

        fun runVsyncTicks(
            vsyncTicks: Int,
            workloadForFrame: (renderedFrameIndex: Int, elapsedMs: Long, tier: BudgetTier, headroom: Float?) -> FrameWorkload,
            onRenderedFrame: (
                renderedFrameIndex: Int,
                elapsedMs: Long,
                headroom: Float?,
                frameResult: SharedFramePacingCoordinator.FrameCompletionResult,
            ) -> Unit = { _, _, _, _ -> },
        ): SoakSummary {
            val displayPeriodNs = (1_000_000_000.0 / refreshRateHz).roundToLong()
            var renderedFrames = 0
            val tierTransitions = mutableListOf<TierTransitionEvent>()
            var targetFpsTransitions = 0
            var previousTier = coordinator.currentBudget.tier
            var previousTargetFps = coordinator.currentVSyncDecision.targetFps
            var maxEmaMs = Float.NEGATIVE_INFINITY
            var minEmaMs = Float.POSITIVE_INFINITY

            repeat(vsyncTicks) { tick ->
                if (tick > 0) {
                    nowNs += displayPeriodNs
                }
                val headroom = thermalHeadroomPoller.poll()
                val osThrottling = osThermalThrottlingCurve(elapsedMs)
                val thermalThrottling = osThrottling ||
                    (headroom != null && headroom >= DevicePowerState.THERMAL_HEADROOM_CRITICAL_THRESHOLD)
                val telemetry = DisplayPowerTelemetry(
                    refreshRateHz = refreshRateHz,
                    powerState = DevicePowerState(
                        isCharging = isCharging,
                        batteryPercent = batteryPercent,
                        thermalThrottling = thermalThrottling,
                        thermalHeadroom = headroom,
                    ),
                )

                val syncResult = coordinator.syncDisplayTelemetry(
                    telemetry = telemetry,
                    vsyncMode = vsyncMode,
                    frameRateCap = frameRateCap,
                    batterySaverEnabled = false,
                    forceSync = pendingForceSync,
                )
                pendingForceSync = false

                if (syncResult.vsyncDirty) {
                    performanceHintController.updateTargetFps(syncResult.decision.targetFps)
                }
                if (syncResult.decision.targetFps != previousTargetFps) {
                    targetFpsTransitions++
                    previousTargetFps = syncResult.decision.targetFps
                }
                if (syncResult.budget.tier != previousTier) {
                    tierTransitions += TierTransitionEvent(
                        renderedFrameIndex = renderedFrames,
                        elapsedMs = elapsedMs,
                        fromTier = previousTier,
                        toTier = syncResult.budget.tier,
                    )
                    previousTier = syncResult.budget.tier
                }

                if (!coordinator.shouldRenderFrame(nowNs)) {
                    return@repeat
                }

                coordinator.lastRenderedFrameNanos = nowNs
                val decision = coordinator.currentVSyncDecision
                val workload = workloadForFrame(renderedFrames, elapsedMs, coordinator.currentBudget.tier, headroom)
                val frameTimestampNs = nowNs + workload.extraFrameStallNanos
                val frameResult = coordinator.recordRenderedFrame(
                    frameTimeNanos = frameTimestampNs,
                    workNanos = workload.cpuWorkNanos,
                    batterySaverEnabled = false,
                    thermalPressure = telemetry.powerState.thermalPressure,
                    targetFps = decision.targetFps,
                    gpuWaitNanos = workload.gpuWaitNanos,
                    displayRefreshHz = decision.displayRefreshHz,
                    swapInterval = 1,
                )
                performanceHintController.reportActualWorkDuration(
                    totalDurationNanos = frameResult.adpfTotalDurationNanos,
                    cpuDurationNanos = frameResult.adpfCpuDurationNanos,
                    gpuDurationNanos = frameResult.adpfGpuDurationNanos,
                    workPeriodStartTimestampNanos = nowNs,
                    targetFps = decision.targetFps,
                )
                if (frameResult.vsyncDirty) {
                    pendingForceSync = true
                }
                if (frameResult.budget.tier != previousTier) {
                    tierTransitions += TierTransitionEvent(
                        renderedFrameIndex = renderedFrames,
                        elapsedMs = elapsedMs,
                        fromTier = previousTier,
                        toTier = frameResult.budget.tier,
                    )
                    previousTier = frameResult.budget.tier
                }

                val emaMs = frameResult.budget.emaFrameTimeMs
                if (emaMs > maxEmaMs) maxEmaMs = emaMs
                if (emaMs < minEmaMs) minEmaMs = emaMs

                onRenderedFrame(renderedFrames, elapsedMs, headroom, frameResult)
                renderedFrames++
            }

            return SoakSummary(
                totalVsyncTicks = vsyncTicks,
                renderedFrames = renderedFrames,
                simulatedDurationMs = elapsedMs,
                headroomPollCount = headroomProviderCalls,
                tierTransitions = tierTransitions,
                targetFpsTransitions = targetFpsTransitions,
                maxEmaFrameMs = maxEmaMs,
                minEmaFrameMs = minEmaMs,
            )
        }
    }

    @Test
    fun `multi-minute thermal decay and recovery soak converges to CONSERVE and 30 FPS then restores FULL and 60 FPS`() {
        // 15-minute simulated session at 60 Hz display refresh (54,000 V-Sync ticks, 45,000+ rendered frames):
        //   0..180s   (0..3m):   cool steady state at 0.40f -> FULL @ 60 FPS
        //   180..360s (3..6m):   thermal ramp 0.40f -> 0.85f (crosses 0.75f PRE_THROTTLE) -> BALANCED @ 60 FPS
        //   360..540s (6..9m):   sustained critical heat at 0.92f (>= 0.90f THROTTLED) -> CONSERVE @ 30 FPS
        //   540..720s (9..12m):  cooldown ramp 0.92f -> 0.80f (PRE_THROTTLE) -> 0.50f (NORMAL)
        //   720..900s (12..15m): post-cooldown steady state at 0.50f -> FULL @ 60 FPS
        val totalSeconds = 900
        val totalVsyncTicks = totalSeconds * 60

        fun headroomAt(elapsedMs: Long): Float {
            val sec = elapsedMs / 1000.0
            return when {
                sec < 180.0 -> 0.40f

                sec < 360.0 -> {
                    val progress = ((sec - 180.0) / 180.0).toFloat()
                    0.40f + progress * (0.85f - 0.40f)
                }

                sec < 540.0 -> 0.92f

                sec < 630.0 -> 0.80f

                sec < 720.0 -> {
                    val progress = ((sec - 630.0) / 90.0).toFloat()
                    0.80f - progress * (0.80f - 0.50f)
                }

                else -> 0.50f
            }
        }

        val harness = SimulatedPacingHarness(
            deviceTier = DeviceTier.STANDARD,
            headroomCurve = ::headroomAt,
        )

        var sawElevatedBalanced = false
        var sawThrottledConserve30Fps = false
        var sawCooldownBalancedRecovery = false
        var sawPostCooldownFull60Fps = false
        var maxEmaDuringConservePlateau = 0f
        var maxEmaDuringPostCooldown = 0f

        val summary = harness.runVsyncTicks(
            vsyncTicks = totalVsyncTicks,
            workloadForFrame = { _, _, tier, headroom ->
                // Coupled CPU + GPU frame work: increases with heat, decreases when governor
                // steps down from FULL -> BALANCED -> CONSERVE.
                val heat = (headroom ?: 0.40f).coerceIn(0.30f, 1.0f)
                val heatSlowdown = 1.0f + ((heat - 0.40f).coerceAtLeast(0f) * 0.45f)
                val (baseCpuMs, baseGpuMs) = when (tier) {
                    BudgetTier.FULL -> 6.4f to 3.1f
                    BudgetTier.BALANCED -> 5.4f to 2.5f
                    BudgetTier.CONSERVE -> 4.6f to 2.0f
                }
                FrameWorkload(
                    cpuWorkNanos = (baseCpuMs * heatSlowdown * 1_000_000f).roundToLong(),
                    gpuWaitNanos = (baseGpuMs * heatSlowdown * 1_000_000f).roundToLong(),
                )
            },
            onRenderedFrame = { _, elapsedMs, _, frameResult ->
                val sec = elapsedMs / 1000.0
                val decision = harness.coordinator.currentVSyncDecision
                val budget = frameResult.budget
                assertTrue("EMA frame time must stay finite", budget.emaFrameTimeMs.isFinite())

                // Late ramp phase (after crossing 0.75f, before 0.90f): proactively capped at BALANCED.
                if (sec in 330.0..355.0) {
                    assertEquals("Expected BALANCED during PRE_THROTTLE plateau", BudgetTier.BALANCED, budget.tier)
                    assertEquals("Expected 60 FPS during PRE_THROTTLE plateau", 60f, decision.targetFps, 0.01f)
                    sawElevatedBalanced = true
                }

                // Sustained critical throttling plateau (after 10s poll picks up 0.92f): CONSERVE @ 30 FPS.
                if (sec in 380.0..535.0) {
                    assertEquals("Expected CONSERVE during sustained throttling", BudgetTier.CONSERVE, budget.tier)
                    assertEquals("Expected 30 FPS during sustained throttling", 30f, decision.targetFps, 0.01f)
                    assertEquals("Expected vsyncInterval=2 at 30 FPS on 60 Hz", 2, decision.vsyncInterval)
                    assertFalse("Optional post-FX should be disabled in CONSERVE", budget.allowOptionalPostFx)
                    if (budget.emaFrameTimeMs > maxEmaDuringConservePlateau) {
                        maxEmaDuringConservePlateau = budget.emaFrameTimeMs
                    }
                    sawThrottledConserve30Fps = true
                }

                // Cooldown PRE_THROTTLE plateau (0.80f): recovers CONSERVE -> BALANCED at 60 FPS.
                if (sec in 565.0..625.0) {
                    assertEquals("Expected BALANCED during 0.80f cooldown plateau", BudgetTier.BALANCED, budget.tier)
                    assertEquals("Expected 60 FPS restored once below 0.90f", 60f, decision.targetFps, 0.01f)
                    sawCooldownBalancedRecovery = true
                }

                // Post-cooldown steady state (0.50f): restores FULL @ 60 FPS cleanly.
                if (sec >= 740.0) {
                    assertEquals("Expected FULL restored after cooldown", BudgetTier.FULL, budget.tier)
                    assertEquals("Expected 60 FPS restored after cooldown", 60f, decision.targetFps, 0.01f)
                    assertTrue("Optional post-FX should re-enable in FULL", budget.allowOptionalPostFx)
                    if (budget.emaFrameTimeMs > maxEmaDuringPostCooldown) {
                        maxEmaDuringPostCooldown = budget.emaFrameTimeMs
                    }
                    sawPostCooldownFull60Fps = true
                }
            },
        )

        assertTrue(
            "Expected >= 36,000 rendered frames across 15-minute soak, got ${summary.renderedFrames}",
            summary.renderedFrames >= 36_000,
        )
        assertTrue("Never observed PRE_THROTTLE BALANCED phase", sawElevatedBalanced)
        assertTrue("Never observed sustained CONSERVE 30 FPS phase", sawThrottledConserve30Fps)
        assertTrue("Never observed cooldown BALANCED recovery", sawCooldownBalancedRecovery)
        assertTrue("Never observed post-cooldown FULL 60 FPS restoration", sawPostCooldownFull60Fps)

        assertTrue(
            "EMA frame time during CONSERVE throttling ($maxEmaDuringConservePlateau ms) must stay well within 33.33 ms budget",
            maxEmaDuringConservePlateau < 15.0f,
        )
        assertTrue(
            "EMA frame time during post-cooldown FULL ($maxEmaDuringPostCooldown ms) must stay within 16.67 ms budget",
            maxEmaDuringPostCooldown < 13.0f,
        )

        // ThermalHeadroomPoller must enforce its 10-second poll interval across the 900-second soak.
        val expectedMaxPolls = ceil(summary.simulatedDurationMs / 10_000.0).toInt() + 1
        assertTrue(
            "ThermalHeadroomPoller polled too frequently: ${summary.headroomPollCount} > $expectedMaxPolls",
            summary.headroomPollCount in 89..expectedMaxPolls,
        )

        // Exact clean tier trajectory: FULL -> BALANCED -> CONSERVE -> BALANCED -> FULL (4 transitions total).
        assertEquals(
            "Expected exactly 4 clean tier transitions across full thermal cycle, got ${summary.tierTransitions}",
            4,
            summary.tierTransitions.size,
        )
        assertEquals(
            listOf(
                BudgetTier.FULL to BudgetTier.BALANCED,
                BudgetTier.BALANCED to BudgetTier.CONSERVE,
                BudgetTier.CONSERVE to BudgetTier.BALANCED,
                BudgetTier.BALANCED to BudgetTier.FULL,
            ),
            summary.tierTransitions.map { it.fromTier to it.toTier },
        )

        // ADPF PerformanceHintController must have created one session, reported every rendered frame,
        // and updated target duration cleanly for 60 -> 30 -> 60 FPS without spamming.
        assertEquals(1, harness.sessionCreateCount)
        assertEquals(16_666_666L, harness.initialTargetDurationNanos)
        assertEquals(summary.renderedFrames, harness.hintSession.structuredReportCount)
        assertNotNull(harness.hintSession.lastStructuredReport)
        assertEquals(
            listOf(33_333_333L, 16_666_666L),
            harness.hintSession.updatedTargetsNanos,
        )

        harness.performanceHintController.close()
        assertEquals(1, harness.hintSession.closeCount)
    }

    @Test
    fun `headroom boundary noise around 0_75f enforces 10s poll cadence and prevents per-frame thrashing`() {
        // 6-minute soak at 60 Hz (21,600 rendered frames) with deterministic headroom noise
        // oscillating every frame around THERMAL_HEADROOM_WARN_THRESHOLD = 0.75f.
        val totalSeconds = 360
        val totalVsyncTicks = totalSeconds * 60
        val rng = Random(seed = 0x7500_BEEF)
        var pollIndex = 0

        val harness = SimulatedPacingHarness(
            deviceTier = DeviceTier.STANDARD,
            headroomCurve = {
                // Alternate sides of 0.75f with deterministic noise to stress boundary crossings.
                val sign = if (pollIndex % 2 == 0) 1f else -1f
                pollIndex++
                val jitter = 0.01f + rng.nextFloat() * 0.025f
                DevicePowerState.THERMAL_HEADROOM_WARN_THRESHOLD + sign * jitter
            },
        )

        val summary = harness.runVsyncTicks(
            vsyncTicks = totalVsyncTicks,
            workloadForFrame = { _, _, _, _ ->
                // Healthy 60 FPS frame work (< 13.0 ms relax threshold) so recovery is always eligible.
                FrameWorkload(cpuWorkNanos = 6_000_000L, gpuWaitNanos = 2_500_000L)
            },
            onRenderedFrame = { _, _, _, _ ->
                // Headroom around 0.75f must never trigger 30 FPS thermal protection or CONSERVE.
                assertEquals(60f, harness.coordinator.currentVSyncDecision.targetFps, 0.01f)
                assertTrue(
                    "0.75f boundary noise must not drop to CONSERVE",
                    harness.coordinator.currentBudget.tier != BudgetTier.CONSERVE,
                )
            },
        )

        assertEquals(totalVsyncTicks, summary.renderedFrames)
        assertEquals(0, summary.targetFpsTransitions)

        // Verify strict 10-second polling interval on every consecutive poll timestamp
        // (ticks 0..21,599 span 0..359,983 ms -> polls at 0s, 10s, ..., 350s = 36 polls).
        assertEquals(36, summary.headroomPollCount)
        for (i in 1 until harness.pollTimestampsMs.size) {
            val deltaMs = harness.pollTimestampsMs[i] - harness.pollTimestampsMs[i - 1]
            assertTrue(
                "ThermalHeadroomPoller violated 10s interval: deltaMs=$deltaMs at poll #$i",
                deltaMs >= ThermalHeadroomPoller.THERMAL_HEADROOM_POLL_INTERVAL_MS,
            )
        }

        // Transitions are bounded by the 10-second poll cadence (<= 6 transitions/min) with no per-frame thrashing.
        assertTrue(
            "Expected at least one FULL <-> BALANCED transition across 0.75f boundary",
            summary.tierTransitions.isNotEmpty(),
        )
        assertTrue(
            "Tier transitions per minute (${summary.tierTransitionsPerMinute}) exceeded 10s poll ceiling",
            summary.tierTransitionsPerMinute <= 6.2,
        )
        for (i in 1 until summary.tierTransitions.size) {
            val prev = summary.tierTransitions[i - 1]
            val curr = summary.tierTransitions[i]
            val frameGap = curr.renderedFrameIndex - prev.renderedFrameIndex
            assertTrue(
                "Detected rapid thrashing around 0.75f: gap=$frameGap frames between $prev and $curr",
                frameGap >= AdaptiveFrameGovernor.DEFAULT_STEP_UP_FRAMES,
            )
        }
    }

    @Test
    fun `headroom boundary noise around 0_90f stays bounded by 10s poll interval and 45-frame step-up hysteresis`() {
        // 7-minute soak at 60 Hz (25,200 V-Sync ticks, 18,000+ rendered frames) with deterministic noise
        // crossing THERMAL_HEADROOM_CRITICAL_THRESHOLD = 0.90f on every 10-second poll window.
        // Because DevicePowerState.thermalTier has no deadband at 0.90f, ThermalHeadroomPoller's
        // 10-second rate limit and AdaptiveFrameGovernor's 45-frame step-up hysteresis must bound
        // transitions to <= 6/minute with zero per-frame thrashing.
        val totalSeconds = 420
        val totalVsyncTicks = totalSeconds * 60
        val rng = Random(seed = 0x9000_CAFE)
        var pollIndex = 0

        val harness = SimulatedPacingHarness(
            deviceTier = DeviceTier.STANDARD,
            headroomCurve = {
                val sign = if (pollIndex % 2 == 0) 1f else -1f
                pollIndex++
                val jitter = 0.01f + rng.nextFloat() * 0.025f
                DevicePowerState.THERMAL_HEADROOM_CRITICAL_THRESHOLD + sign * jitter
            },
        )

        val summary = harness.runVsyncTicks(
            vsyncTicks = totalVsyncTicks,
            workloadForFrame = { _, _, tier, _ ->
                val cpuNs = if (tier == BudgetTier.CONSERVE) 5_500_000L else 6_500_000L
                FrameWorkload(cpuWorkNanos = cpuNs, gpuWaitNanos = 2_500_000L)
            },
        )

        assertTrue(
            "Expected >= 18,000 rendered frames across 7-minute 0.90f boundary soak, got ${summary.renderedFrames}",
            summary.renderedFrames >= 18_000,
        )
        assertEquals(42, summary.headroomPollCount)
        for (i in 1 until harness.pollTimestampsMs.size) {
            val deltaMs = harness.pollTimestampsMs[i] - harness.pollTimestampsMs[i - 1]
            assertTrue(
                "ThermalHeadroomPoller violated 10s interval: deltaMs=$deltaMs",
                deltaMs >= ThermalHeadroomPoller.THERMAL_HEADROOM_POLL_INTERVAL_MS,
            )
        }

        // Every CONSERVE -> BALANCED step-up must wait at least DEFAULT_STEP_UP_FRAMES (45) rendered frames.
        for (i in 1 until summary.tierTransitions.size) {
            val prev = summary.tierTransitions[i - 1]
            val curr = summary.tierTransitions[i]
            val frameGap = curr.renderedFrameIndex - prev.renderedFrameIndex
            if (prev.toTier == BudgetTier.CONSERVE && curr.toTier == BudgetTier.BALANCED) {
                assertTrue(
                    "Step-up from CONSERVE to BALANCED violated 45-frame hysteresis: gap=$frameGap",
                    frameGap >= AdaptiveFrameGovernor.DEFAULT_STEP_UP_FRAMES,
                )
            }
            assertTrue(
                "Back-to-back frame thrashing detected at 0.90f boundary: gap=$frameGap frames",
                frameGap >= AdaptiveFrameGovernor.DEFAULT_STEP_UP_FRAMES,
            )
        }

        // Rate-limited to at most 1 transition per 10-second poll window (<= 6.2/minute including boundary).
        assertTrue(
            "Tier transition rate (${summary.tierTransitionsPerMinute}/min) exceeded 10s poll ceiling",
            summary.tierTransitionsPerMinute <= 6.2,
        )
        assertTrue(
            "Target FPS transitions (${summary.targetFpsTransitions}) must stay bounded by poll count (${summary.headroomPollCount})",
            summary.targetFpsTransitions <= summary.headroomPollCount,
        )
    }

    @Test
    fun `sustained frame jitter with intermittent GPU spikes near pressure and relax ratios keeps transitions bounded`() {
        // 5.5-minute soak at 60 Hz (19,800 V-Sync ticks, 18,000+ rendered frames) under cool thermal headroom (0.45f):
        // - Baseline jitter oscillates around RELAX_RATIO (0.78 * 16.67 = 13.0 ms) and
        //   PRESSURE_RATIO (1.08 * 16.67 = 18.0 ms), with brief 2-frame GPU spikes that must be
        //   absorbed without thrashing.
        // - Every 60 seconds, a 1.5-second sustained GPU stall triggers clean step-down, followed
        //   by healthy frames that restore FULL and 60 FPS.
        val totalSeconds = 330
        val totalVsyncTicks = totalSeconds * 60
        val rng = Random(seed = 0x5914_2026)

        val harness = SimulatedPacingHarness(
            deviceTier = DeviceTier.STANDARD,
            headroomCurve = { 0.45f },
        )

        var sawSustainedStepDown = false

        val summary = harness.runVsyncTicks(
            vsyncTicks = totalVsyncTicks,
            workloadForFrame = { frameIdx, elapsedMs, tier, _ ->
                val secInMinute = (elapsedMs % 60_000L) / 1000.0
                val inSustainedBurst = secInMinute in 20.0..21.5
                val inBriefSpike = !inSustainedBurst && (frameIdx % 97 == 0 || frameIdx % 97 == 1)

                when {
                    inSustainedBurst -> {
                        // Sustained GPU stall: misses 60 Hz deadline (22 ms work > 18.67 ms threshold).
                        FrameWorkload(cpuWorkNanos = 10_000_000L, gpuWaitNanos = 12_000_000L)
                    }

                    inBriefSpike -> {
                        // Brief 2-frame spike near PRESSURE_RATIO (18.4 ms total): below 6/10-frame
                        // hysteresis thresholds so it must not thrash the governor.
                        FrameWorkload(cpuWorkNanos = 10_400_000L, gpuWaitNanos = 8_000_000L)
                    }

                    secInMinute in 21.5..35.0 -> {
                        // Post-burst recovery window: light work (< RELAX_RATIO * 16.67 ms = 13.0 ms).
                        val jitterNs = (rng.nextFloat() * 1_500_000f).roundToLong()
                        FrameWorkload(cpuWorkNanos = 6_000_000L + jitterNs, gpuWaitNanos = 2_000_000L)
                    }

                    else -> {
                        // Steady-state jitter straddling deadband between RELAX_RATIO (13.0 ms) and
                        // PRESSURE_RATIO (18.0 ms), lighter when stepped down.
                        val baseMs = if (tier == BudgetTier.FULL) 14.2f else 9.0f
                        val jitterMs = (rng.nextFloat() - 0.5f) * 3.0f
                        val totalNs = ((baseMs + jitterMs) * 1_000_000f).roundToLong()
                        FrameWorkload(cpuWorkNanos = (totalNs * 2L) / 3L, gpuWaitNanos = totalNs / 3L)
                    }
                }
            },
            onRenderedFrame = { _, _, _, frameResult ->
                if (frameResult.budget.tier != BudgetTier.FULL) {
                    sawSustainedStepDown = true
                }
            },
        )

        assertTrue(
            "Expected >= 18,000 rendered frames across 5.5-minute jitter soak, got ${summary.renderedFrames}",
            summary.renderedFrames >= 18_000,
        )
        assertTrue("Expected sustained GPU bursts to step down from FULL", sawSustainedStepDown)
        assertEquals(
            "Expected governor to finish soak cleanly recovered at FULL",
            BudgetTier.FULL,
            harness.coordinator.currentBudget.tier,
        )
        assertEquals(
            "Expected V-Sync target FPS to finish soak cleanly recovered at 60 FPS",
            60f,
            harness.coordinator.currentVSyncDecision.targetFps,
            0.01f,
        )
        assertTrue(
            "Tier transitions per minute (${summary.tierTransitionsPerMinute}) must stay strictly bounded (<= 6.0/min)",
            summary.tierTransitionsPerMinute <= 6.0,
        )
    }

    @Test
    fun `DeviceTier CONSTRAINED never exceeds BALANCED or 30 FPS under AUTO cap across full thermal cycle`() {
        // 11-minute simulated session (660s -> 39,600 V-Sync ticks at 60 Hz -> 19,800 rendered frames at 30 FPS)
        // sweeping cool (0.35f) -> elevated (0.80f) -> critical (0.95f) -> elevated (0.80f) -> cool (0.35f).
        val totalSeconds = 660
        val totalVsyncTicks = totalSeconds * 60

        fun headroomAt(elapsedMs: Long): Float {
            val sec = elapsedMs / 1000.0
            return when {
                sec < 120.0 -> 0.35f
                sec < 240.0 -> 0.80f
                sec < 420.0 -> 0.95f
                sec < 540.0 -> 0.80f
                else -> 0.35f
            }
        }

        val harness = SimulatedPacingHarness(
            deviceTier = DeviceTier.CONSTRAINED,
            frameRateCap = FrameRateCap.AUTO,
            headroomCurve = ::headroomAt,
        )

        var sawConserveDuringThrottle = false
        var sawBalancedAfterCooldown = false

        val summary = harness.runVsyncTicks(
            vsyncTicks = totalVsyncTicks,
            workloadForFrame = { _, _, _, _ ->
                // Very fast frame work (6 ms total) that would aggressively push STANDARD devices to FULL @ 60 FPS.
                FrameWorkload(cpuWorkNanos = 4_000_000L, gpuWaitNanos = 2_000_000L)
            },
            onRenderedFrame = { _, elapsedMs, _, frameResult ->
                val decision = harness.coordinator.currentVSyncDecision
                val budget = frameResult.budget
                assertTrue(
                    "DeviceTier.CONSTRAINED must never promote to BudgetTier.FULL (elapsedMs=$elapsedMs)",
                    budget.tier != BudgetTier.FULL,
                )
                assertTrue(
                    "DeviceTier.CONSTRAINED under AUTO cap must never exceed 30 FPS (got ${decision.targetFps})",
                    decision.targetFps <= 30f + 0.01f,
                )
                assertTrue("EMA frame time must remain finite", budget.emaFrameTimeMs.isFinite())

                val sec = elapsedMs / 1000.0
                if (sec in 260.0..410.0) {
                    assertEquals("Expected CONSERVE during 0.95f throttling", BudgetTier.CONSERVE, budget.tier)
                    sawConserveDuringThrottle = true
                }
                if (sec >= 580.0) {
                    assertEquals("Expected BALANCED ceiling restored after cooldown", BudgetTier.BALANCED, budget.tier)
                    sawBalancedAfterCooldown = true
                }
            },
        )

        assertTrue(
            "Expected >= 18,000 rendered frames at 30 FPS for CONSTRAINED soak, got ${summary.renderedFrames}",
            summary.renderedFrames >= 18_000,
        )
        assertTrue("Expected CONSERVE during critical thermal phase", sawConserveDuringThrottle)
        assertTrue("Expected BALANCED restoration after cooldown", sawBalancedAfterCooldown)
        assertEquals(
            "Expected exactly 2 clean tier transitions (BALANCED -> CONSERVE -> BALANCED)",
            listOf(
                BudgetTier.BALANCED to BudgetTier.CONSERVE,
                BudgetTier.CONSERVE to BudgetTier.BALANCED,
            ),
            summary.tierTransitions.map { it.fromTier to it.toTier },
        )
        assertEquals(0, summary.targetFpsTransitions)
    }

    @Test
    fun `mid-soak NaN negative infinite and throwing headroom readings preserve cached state without resetting governor`() {
        // 6-minute soak (21,600 V-Sync ticks) injecting invalid headroom spikes mid-soak during
        // both PRE_THROTTLE (0.82f) and THROTTLED (0.93f) plateaus.
        val totalSeconds = 360
        val totalVsyncTicks = totalSeconds * 60

        val harness = SimulatedPacingHarness(
            deviceTier = DeviceTier.STANDARD,
            headroomCurve = { elapsedMs ->
                val sec = elapsedMs / 1000.0
                when {
                    sec < 60.0 -> 0.40f
                    sec < 90.0 -> 0.82f
                    sec < 105.0 -> Float.NaN
                    sec < 120.0 -> -0.50f
                    sec < 135.0 -> Float.POSITIVE_INFINITY
                    sec < 150.0 -> throw IllegalStateException("simulated thermal HAL timeout")
                    sec < 190.0 -> 0.93f
                    sec < 210.0 -> Float.NaN
                    sec < 230.0 -> Float.NEGATIVE_INFINITY
                    sec < 250.0 -> -1.0f
                    else -> 0.45f
                }
            },
        )

        var verifiedInvalidDuringPreThrottle = false
        var verifiedInvalidDuringThrottled = false
        var verifiedRecoveryAfterValidCooldown = false

        val summary = harness.runVsyncTicks(
            vsyncTicks = totalVsyncTicks,
            workloadForFrame = { _, _, _, _ ->
                FrameWorkload(cpuWorkNanos = 5_500_000L, gpuWaitNanos = 2_000_000L)
            },
            onRenderedFrame = { _, elapsedMs, headroom, frameResult ->
                val sec = elapsedMs / 1000.0
                if (sec in 95.0..145.0) {
                    assertEquals(
                        "Invalid readings during PRE_THROTTLE must preserve cached 0.82f headroom",
                        0.82f,
                        headroom!!,
                        0.0001f,
                    )
                    assertEquals(ThermalHeadroomTier.PRE_THROTTLE, harness.coordinator.appliedThermalTier)
                    assertEquals(BudgetTier.BALANCED, frameResult.budget.tier)
                    verifiedInvalidDuringPreThrottle = true
                }
                if (sec in 205.0..245.0) {
                    assertEquals(
                        "Invalid readings during THROTTLED must preserve cached 0.93f headroom",
                        0.93f,
                        headroom!!,
                        0.0001f,
                    )
                    assertEquals(ThermalHeadroomTier.THROTTLED, harness.coordinator.appliedThermalTier)
                    assertEquals(BudgetTier.CONSERVE, frameResult.budget.tier)
                    assertEquals(30f, harness.coordinator.currentVSyncDecision.targetFps, 0.01f)
                    verifiedInvalidDuringThrottled = true
                }
                if (sec >= 300.0) {
                    assertEquals(0.45f, headroom!!, 0.0001f)
                    assertEquals(ThermalHeadroomTier.NORMAL, harness.coordinator.appliedThermalTier)
                    assertEquals(BudgetTier.FULL, frameResult.budget.tier)
                    assertEquals(60f, harness.coordinator.currentVSyncDecision.targetFps, 0.01f)
                    verifiedRecoveryAfterValidCooldown = true
                }
            },
        )

        assertTrue(
            "Expected >= 18,000 rendered frames across invalid-reading soak, got ${summary.renderedFrames}",
            summary.renderedFrames >= 18_000,
        )
        assertTrue("Never verified cached PRE_THROTTLE preservation during invalid readings", verifiedInvalidDuringPreThrottle)
        assertTrue("Never verified cached THROTTLED preservation during invalid readings", verifiedInvalidDuringThrottled)
        assertTrue("Never verified FULL recovery after valid cooldown resumed", verifiedRecoveryAfterValidCooldown)
        assertEquals(
            "Invalid readings must not cause extra spurious transitions",
            listOf(
                BudgetTier.FULL to BudgetTier.BALANCED,
                BudgetTier.BALANCED to BudgetTier.CONSERVE,
                BudgetTier.CONSERVE to BudgetTier.BALANCED,
                BudgetTier.BALANCED to BudgetTier.FULL,
            ),
            summary.tierTransitions.map { it.fromTier to it.toTier },
        )
    }
}
