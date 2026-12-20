package app.linkpoint.viewer.world.shared

import app.linkpoint.core.diagnostics.FramePerformanceTelemetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FramePacingTelemetryTest {

    @Test
    fun `empty telemetry returns zeroes and unmeasured PSS sentinel`() {
        val telemetry = FramePacingTelemetry(windowSize = 32)
        val snap = telemetry.snapshot(nowNanos = 1_000_000_000L)

        assertEquals(0, snap.sampleCount)
        assertEquals(0f, snap.p50FrameMs, 1e-4f)
        assertEquals(0f, snap.p95FrameMs, 1e-4f)
        assertEquals(0f, snap.p99FrameMs, 1e-4f)
        assertEquals(0f, snap.cpuFrameMs, 1e-4f)
        assertEquals(0f, snap.gpuFrameMs, 1e-4f)
        assertEquals(0, snap.jankFrames)
        assertEquals(0f, snap.jankPercent, 1e-4f)
        assertEquals(0f, snap.uiToSwapMs, 1e-4f)
        assertFalse(snap.frameMetricsActive)
        assertEquals(0f, snap.syncPhaseMs, 1e-4f)
        assertEquals(0f, snap.avatarSkinPhaseMs, 1e-4f)
        assertEquals(0f, snap.uiPhaseMs, 1e-4f)
        assertEquals(0f, snap.swapPhaseMs, 1e-4f)
        assertEquals(0, snap.drawCalls)
        assertEquals(0, snap.triangleCount)
        assertEquals(0f, snap.kTris, 1e-4f)
        assertEquals(0, snap.trackedGpuMemoryMb)
        assertEquals(FramePerformanceTelemetry.UNMEASURED_PSS_MB, snap.nativePssMb)
        assertEquals(FramePerformanceTelemetry.UNMEASURED_PSS_MB, snap.graphicsPssMb)
        assertEquals(FramePerformanceTelemetry.UNMEASURED_PSS_MB, snap.totalPssMb)
    }

    @Test
    fun `render loop fallback computes exact p50 p95 p99 percentiles and jank counts`() {
        val telemetry = FramePacingTelemetry(windowSize = 100)
        // Feed 100 frames with durations 1ms..100ms; frames > 20ms count as deadline missed (80 jank).
        for (i in 1..100) {
            val durNs = i * 1_000_000L
            telemetry.recordRenderLoopFrame(
                frameDurationNanos = durNs,
                deadlineMissed = i > 20,
                syncNanos = 2_000_000L,
                avatarSkinNanos = 3_000_000L,
                uiNanos = 1_000_000L,
                swapNanos = 4_000_000L,
                drawCalls = 420,
                triangleCount = 185_500,
                textureBytes = 64L * 1024L * 1024L,
                geometryBytes = 24L * 1024L * 1024L,
                shadowBufferBytes = 12L * 1024L * 1024L,
                cpuWorkNanos = 6_000_000L,
                gpuWaitNanos = 4_000_000L,
            )
        }

        val snap = telemetry.snapshot(nowNanos = 5_000_000_000L)
        assertFalse(snap.frameMetricsActive)
        assertEquals(100, snap.sampleCount)
        assertEquals(50f, snap.p50FrameMs, 0.01f)
        assertEquals(95f, snap.p95FrameMs, 0.01f)
        assertEquals(99f, snap.p99FrameMs, 0.01f)
        assertEquals(6.0f, snap.cpuFrameMs, 0.01f)
        assertEquals(4.0f, snap.gpuFrameMs, 0.01f)
        assertEquals(80, snap.jankFrames)
        assertEquals(80.0f, snap.jankPercent, 0.01f)
        assertEquals(2.0f, snap.syncPhaseMs, 0.01f)
        assertEquals(3.0f, snap.avatarSkinPhaseMs, 0.01f)
        assertEquals(1.0f, snap.uiPhaseMs, 0.01f)
        assertEquals(4.0f, snap.swapPhaseMs, 0.01f)
        assertEquals(420, snap.drawCalls)
        assertEquals(185_500, snap.triangleCount)
        assertEquals(185.5f, snap.kTris, 0.01f)
        assertEquals(64, snap.textureMemoryMb)
        assertEquals(24, snap.geometryMemoryMb)
        assertEquals(12, snap.shadowBufferMemoryMb)
        assertEquals(100, snap.trackedGpuMemoryMb)
    }

    @Test
    fun `ring buffer wraparound evicts old spikes from rolling window`() {
        val telemetry = FramePacingTelemetry(windowSize = 20)
        // First 20 frames have 50ms spikes.
        repeat(20) {
            telemetry.recordRenderLoopFrame(
                frameDurationNanos = 50_000_000L,
                deadlineMissed = true,
                syncNanos = 10_000_000L,
                avatarSkinNanos = 5_000_000L,
                uiNanos = 2_000_000L,
                swapNanos = 8_000_000L,
                drawCalls = 100,
                triangleCount = 50_000,
                textureBytes = 0L,
                geometryBytes = 0L,
                shadowBufferBytes = 0L,
            )
        }
        assertEquals(50f, telemetry.snapshot().p99FrameMs, 0.01f)
        assertEquals(20, telemetry.snapshot().jankFrames)

        // Next 20 frames are smooth 16ms frames -> completely overwrite the ring buffer.
        repeat(20) {
            telemetry.recordRenderLoopFrame(
                frameDurationNanos = 16_000_000L,
                deadlineMissed = false,
                syncNanos = 1_500_000L,
                avatarSkinNanos = 1_000_000L,
                uiNanos = 500_000L,
                swapNanos = 2_000_000L,
                drawCalls = 120,
                triangleCount = 60_000,
                textureBytes = 0L,
                geometryBytes = 0L,
                shadowBufferBytes = 0L,
            )
        }
        val snap = telemetry.snapshot()
        assertEquals(20, snap.sampleCount)
        assertEquals(16f, snap.p50FrameMs, 0.01f)
        assertEquals(16f, snap.p99FrameMs, 0.01f)
        assertEquals(0, snap.jankFrames)
        assertEquals(1.5f, snap.syncPhaseMs, 0.01f)
        assertEquals(1.0f, snap.avatarSkinPhaseMs, 0.01f)
        assertEquals(0.5f, snap.uiPhaseMs, 0.01f)
        assertEquals(2.0f, snap.swapPhaseMs, 0.01f)
    }

    @Test
    fun `frame metrics overrides render loop fallback when fresh and falls back when stale`() {
        val staleTimeoutNs = 2_000_000_000L
        val telemetry = FramePacingTelemetry(windowSize = 20, frameMetricsStaleTimeoutNanos = staleTimeoutNs)

        // Populate render loop fallback with 20ms frames.
        repeat(10) {
            telemetry.recordRenderLoopFrame(
                frameDurationNanos = 20_000_000L,
                deadlineMissed = false,
                syncNanos = 2_000_000L,
                avatarSkinNanos = 1_000_000L,
                uiNanos = 500_000L,
                swapNanos = 1_500_000L,
                drawCalls = 50,
                triangleCount = 12_000,
                textureBytes = 10L * 1024L * 1024L,
                geometryBytes = 5L * 1024L * 1024L,
                shadowBufferBytes = 1L * 1024L * 1024L,
            )
        }

        // Feed fresh FrameMetrics samples at t = 10s with 12ms frames and 9ms UI-to-swap.
        val sampleTimeNs = 10_000_000_000L
        repeat(5) { idx ->
            telemetry.recordFrameMetricsSample(
                totalDurationNanos = if (idx == 4) 30_000_000L else 12_000_000L,
                uiToSwapNanos = 9_000_000L,
                jank = idx == 4,
                sampleTimestampNanos = sampleTimeNs,
            )
        }

        // Within stale timeout (t = 11s): FrameMetrics is active.
        val freshSnap = telemetry.snapshot(nowNanos = sampleTimeNs + 1_000_000_000L)
        assertTrue(freshSnap.frameMetricsActive)
        assertEquals(5, freshSnap.sampleCount)
        assertEquals(12f, freshSnap.p50FrameMs, 0.01f)
        assertEquals(30f, freshSnap.p99FrameMs, 0.01f)
        assertEquals(1, freshSnap.jankFrames)
        assertEquals(9f, freshSnap.uiToSwapMs, 0.01f)

        // Past stale timeout (t = 13s): automatically falls back to render-loop timestamps.
        val staleSnap = telemetry.snapshot(nowNanos = sampleTimeNs + staleTimeoutNs + 1_000_000L)
        assertFalse(staleSnap.frameMetricsActive)
        assertEquals(10, staleSnap.sampleCount)
        assertEquals(20f, staleSnap.p50FrameMs, 0.01f)
        assertEquals(0f, staleSnap.uiToSwapMs, 0.01f)
    }

    @Test
    fun `skipped frames increment jank and PSS updates convert KiB to MB`() {
        val telemetry = FramePacingTelemetry(windowSize = 20)
        telemetry.recordSkippedFrame(targetFrameIntervalNanos = 16_666_667L, workNanos = 4_000_000L)
        telemetry.updateProcessMemoryPssKb(
            nativePssKb = 128 * 1024,
            graphicsPssKb = 96 * 1024,
            totalPssKb = 320 * 1024,
        )

        val diag = telemetry.toDiagnosticsTelemetry(
            fps = 58,
            targetFps = 60,
            meanFrameMs = 17.2f,
            nowNanos = 1_000_000_000L,
        )
        assertEquals(1, diag.sampleCount)
        assertEquals(1, diag.jankFrames)
        assertEquals(100f, diag.jankPercent, 0.01f)
        assertEquals(4.0f, diag.cpuFrameMs, 0.01f)
        assertEquals(0f, diag.gpuFrameMs, 0.01f)
        assertEquals(FramePerformanceTelemetry.SOURCE_RENDER_LOOP_FALLBACK, diag.source)
        assertEquals(128, diag.nativePssMb)
        assertEquals(96, diag.graphicsPssMb)
        assertEquals(320, diag.totalPssMb)

        // Resetting window clears frame samples but preserves latest PSS sample.
        telemetry.resetWindow()
        val afterReset = telemetry.snapshot()
        assertEquals(0, afterReset.sampleCount)
        assertEquals(0f, afterReset.jankPercent, 1e-4f)
        assertEquals(0f, afterReset.cpuFrameMs, 1e-4f)
        assertEquals(0f, afterReset.gpuFrameMs, 1e-4f)
        assertEquals(128, afterReset.nativePssMb)
        assertEquals(96, afterReset.graphicsPssMb)
    }

    @Test
    fun `frame metrics API 31 GPU duration derives CPU split and falls back to render loop when unmeasured`() {
        val staleTimeoutNs = 2_000_000_000L
        val telemetry = FramePacingTelemetry(windowSize = 20, frameMetricsStaleTimeoutNanos = staleTimeoutNs)

        // Populate render loop fallback with 7ms CPU / 5ms GPU.
        repeat(4) {
            telemetry.recordRenderLoopFrame(
                frameDurationNanos = 12_000_000L,
                deadlineMissed = false,
                syncNanos = 1_000_000L,
                avatarSkinNanos = 1_000_000L,
                uiNanos = 500_000L,
                swapNanos = 1_000_000L,
                drawCalls = 100,
                triangleCount = 20_000,
                textureBytes = 0L,
                geometryBytes = 0L,
                shadowBufferBytes = 0L,
                cpuWorkNanos = 7_000_000L,
                gpuWaitNanos = 5_000_000L,
            )
        }

        // Verify WindowFrameMetricsBridge helper clamping (GPU > total clamps CPU to 0).
        assertEquals(
            6_000_000L,
            WindowFrameMetricsBridge.deriveCpuDurationNanos(
                totalDurationNanos = 15_000_000L,
                gpuDurationNanos = 9_000_000L,
            ),
        )
        assertEquals(
            0L,
            WindowFrameMetricsBridge.deriveCpuDurationNanos(
                totalDurationNanos = 10_000_000L,
                gpuDurationNanos = 14_000_000L,
            ),
        )
        assertEquals(
            FramePacingTelemetry.UNMEASURED_DURATION_NS,
            WindowFrameMetricsBridge.sanitizeGpuDurationNanos(-1L),
        )

        // FrameMetrics sample without GPU_DURATION (API 29-30) falls back to render-loop CPU/GPU split.
        val t0 = 10_000_000_000L
        telemetry.recordFrameMetricsSample(
            totalDurationNanos = 16_000_000L,
            uiToSwapNanos = 11_000_000L,
            jank = false,
            sampleTimestampNanos = t0,
        )
        val preS = telemetry.snapshot(nowNanos = t0 + 100_000_000L)
        assertTrue(preS.frameMetricsActive)
        assertEquals(7.0f, preS.cpuFrameMs, 0.01f)
        assertEquals(5.0f, preS.gpuFrameMs, 0.01f)
        assertEquals(0f, preS.jankPercent, 0.01f)

        // FrameMetrics sample with API 31+ GPU_DURATION overrides CPU/GPU split and computes jankPercent.
        telemetry.resetWindow()
        val sampleTs = 20_000_000_000L
        repeat(4) { idx ->
            val totalNs = 16_000_000L
            val gpuNs = 10_000_000L
            val cpuNs = WindowFrameMetricsBridge.deriveCpuDurationNanos(totalNs, gpuNs)
            telemetry.recordFrameMetricsSample(
                totalDurationNanos = totalNs,
                uiToSwapNanos = 8_000_000L,
                jank = idx == 0,
                sampleTimestampNanos = sampleTs,
                cpuDurationNanos = cpuNs,
                gpuDurationNanos = gpuNs,
            )
        }
        val api31Snap = telemetry.snapshot(nowNanos = sampleTs + 500_000_000L)
        assertTrue(api31Snap.frameMetricsActive)
        assertEquals(6.0f, api31Snap.cpuFrameMs, 0.01f)
        assertEquals(10.0f, api31Snap.gpuFrameMs, 0.01f)
        assertEquals(25.0f, api31Snap.jankPercent, 0.01f)

        val diag = telemetry.toDiagnosticsTelemetry(
            fps = 60,
            targetFps = 60,
            meanFrameMs = 16.0f,
            nowNanos = sampleTs + 500_000_000L,
        )
        assertEquals(6.0f, diag.cpuFrameMs, 0.01f)
        assertEquals(10.0f, diag.gpuFrameMs, 0.01f)
        assertEquals(25.0f, diag.jankPercent, 0.01f)
    }
}
