package app.linkpoint.viewer.world.shared

import app.linkpoint.core.diagnostics.FramePerformanceTelemetry
import java.util.Arrays
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Shared rolling-window frame pacing, subsystem phase timing, draw-load, and unified memory
 * telemetry collector used by both Filament (`WorldRenderer`) and OpenGL ES (`GlesWorldRenderer`).
 *
 * Uses pre-allocated fixed-size primitive ring buffers so hot-path per-frame recording performs
 * zero heap allocations. Prefers compositor-accurate `Window.OnFrameMetricsAvailableListener`
 * durations when active and falls back cleanly to [SharedFramePacingCoordinator] render-loop
 * timestamps when FrameMetrics callbacks are unavailable or stale (e.g. headless tests or
 * unsupported SurfaceView compositing paths).
 */
class FramePacingTelemetry(
    windowSize: Int = DEFAULT_WINDOW_SIZE,
    private val frameMetricsStaleTimeoutNanos: Long = DEFAULT_FRAME_METRICS_STALE_NS,
) {
    /** Immutable snapshot published at ~1 Hz into `WorldStats` and diagnostics exports. */
    data class Snapshot(
        val p50FrameMs: Float = 0f,
        val p95FrameMs: Float = 0f,
        val p99FrameMs: Float = 0f,
        val cpuFrameMs: Float = 0f,
        val gpuFrameMs: Float = 0f,
        val jankFrames: Int = 0,
        val sampleCount: Int = 0,
        val jankPercent: Float = 0f,
        val uiToSwapMs: Float = 0f,
        val frameMetricsActive: Boolean = false,
        val syncPhaseMs: Float = 0f,
        val avatarSkinPhaseMs: Float = 0f,
        val uiPhaseMs: Float = 0f,
        val swapPhaseMs: Float = 0f,
        val drawCalls: Int = 0,
        val triangleCount: Int = 0,
        val textureMemoryBytes: Long = 0L,
        val geometryMemoryBytes: Long = 0L,
        val shadowBufferMemoryBytes: Long = 0L,
        val trackedGpuMemoryMb: Int = 0,
        val textureMemoryMb: Int = 0,
        val geometryMemoryMb: Int = 0,
        val shadowBufferMemoryMb: Int = 0,
        val nativePssMb: Int = FramePerformanceTelemetry.UNMEASURED_PSS_MB,
        val graphicsPssMb: Int = FramePerformanceTelemetry.UNMEASURED_PSS_MB,
        val totalPssMb: Int = FramePerformanceTelemetry.UNMEASURED_PSS_MB,
    ) {
        val kTris: Float
            get() = triangleCount / 1000f
    }

    private val capacity: Int = windowSize.coerceIn(MIN_WINDOW_SIZE, MAX_WINDOW_SIZE)
    private val lock = Any()

    // Primary ring buffer populated by Android Window.OnFrameMetricsAvailableListener.
    private val fmDurationsNs = LongArray(capacity)
    private val fmCpuDurationsNs = LongArray(capacity)
    private val fmGpuDurationsNs = LongArray(capacity)
    private val fmCpuGpuMeasured = BooleanArray(capacity)
    private val fmUiToSwapNs = LongArray(capacity)
    private val fmJankFlags = BooleanArray(capacity)
    private var fmHead: Int = 0
    private var fmCount: Int = 0
    private var fmLastSampleNanos: Long = 0L

    // Fallback ring buffer populated by SharedFramePacingCoordinator on the render loop.
    private val loopDurationsNs = LongArray(capacity)
    private val loopCpuDurationsNs = LongArray(capacity)
    private val loopGpuDurationsNs = LongArray(capacity)
    private val loopJankFlags = BooleanArray(capacity)
    private var loopHead: Int = 0
    private var loopCount: Int = 0

    // Subsystem phase ring buffers populated by render-loop System.nanoTime() probes.
    private val syncPhaseNs = LongArray(capacity)
    private val avatarSkinPhaseNs = LongArray(capacity)
    private val uiPhaseNs = LongArray(capacity)
    private val swapPhaseNs = LongArray(capacity)
    private var phaseHead: Int = 0
    private var phaseCount: Int = 0

    // Pre-allocated scratch buffer for sorting percentiles with zero heap allocations.
    private val sortScratchNs = LongArray(capacity)

    // Latest draw load (zero-allocation primitive fields).
    private var latestDrawCalls: Int = 0
    private var latestTriangleCount: Int = 0

    // Latest unified GPU memory accounting (bytes).
    private var latestTextureBytes: Long = 0L
    private var latestGeometryBytes: Long = 0L
    private var latestShadowBufferBytes: Long = 0L

    // Latest throttled off-thread Debug.MemoryInfo PSS readings in KiB (-1 = unmeasured).
    private var latestNativePssKb: Int = UNMEASURED_KB
    private var latestGraphicsPssKb: Int = UNMEASURED_KB
    private var latestTotalPssKb: Int = UNMEASURED_KB

    /**
     * Records a compositor-accurate frame sample from `Window.OnFrameMetricsAvailableListener`.
     * Performs zero heap allocations.
     */
    fun recordFrameMetricsSample(
        totalDurationNanos: Long,
        uiToSwapNanos: Long,
        jank: Boolean,
        sampleTimestampNanos: Long,
        cpuDurationNanos: Long = UNMEASURED_DURATION_NS,
        gpuDurationNanos: Long = UNMEASURED_DURATION_NS,
    ) {
        if (totalDurationNanos <= 0L) return
        val safeUiToSwap = uiToSwapNanos.coerceAtLeast(0L)
        val hasGpuDuration = gpuDurationNanos >= 0L
        val safeGpu = if (hasGpuDuration) gpuDurationNanos else 0L
        val safeCpu = when {
            cpuDurationNanos >= 0L -> cpuDurationNanos
            hasGpuDuration -> (totalDurationNanos - safeGpu).coerceAtLeast(0L)
            else -> 0L
        }
        synchronized(lock) {
            fmDurationsNs[fmHead] = totalDurationNanos
            fmCpuDurationsNs[fmHead] = safeCpu
            fmGpuDurationsNs[fmHead] = safeGpu
            fmCpuGpuMeasured[fmHead] = hasGpuDuration
            fmUiToSwapNs[fmHead] = safeUiToSwap
            fmJankFlags[fmHead] = jank
            fmHead = (fmHead + 1) % capacity
            if (fmCount < capacity) {
                fmCount++
            }
            fmLastSampleNanos = sampleTimestampNanos
        }
    }

    /**
     * Records a rendered frame from the render loop along with subsystem phase timings, draw load,
     * and unified GPU memory counters. Performs zero heap allocations.
     */
    fun recordRenderLoopFrame(
        frameDurationNanos: Long,
        deadlineMissed: Boolean,
        syncNanos: Long,
        avatarSkinNanos: Long,
        uiNanos: Long,
        swapNanos: Long,
        drawCalls: Int,
        triangleCount: Int,
        textureBytes: Long,
        geometryBytes: Long,
        shadowBufferBytes: Long,
        cpuWorkNanos: Long = 0L,
        gpuWaitNanos: Long = 0L,
    ) {
        val safeDuration = frameDurationNanos.coerceAtLeast(0L)
        val safeCpu = cpuWorkNanos.coerceAtLeast(0L)
        val safeGpu = gpuWaitNanos.coerceAtLeast(0L)
        val safeSync = syncNanos.coerceAtLeast(0L)
        val safeSkin = avatarSkinNanos.coerceAtLeast(0L)
        val safeUi = uiNanos.coerceAtLeast(0L)
        val safeSwap = swapNanos.coerceAtLeast(0L)
        synchronized(lock) {
            if (safeDuration > 0L) {
                loopDurationsNs[loopHead] = safeDuration
                loopCpuDurationsNs[loopHead] = safeCpu
                loopGpuDurationsNs[loopHead] = safeGpu
                loopJankFlags[loopHead] = deadlineMissed
                loopHead = (loopHead + 1) % capacity
                if (loopCount < capacity) {
                    loopCount++
                }
            }
            syncPhaseNs[phaseHead] = safeSync
            avatarSkinPhaseNs[phaseHead] = safeSkin
            uiPhaseNs[phaseHead] = safeUi
            swapPhaseNs[phaseHead] = safeSwap
            phaseHead = (phaseHead + 1) % capacity
            if (phaseCount < capacity) {
                phaseCount++
            }
            latestDrawCalls = drawCalls.coerceAtLeast(0)
            latestTriangleCount = triangleCount.coerceAtLeast(0)
            latestTextureBytes = textureBytes.coerceAtLeast(0L)
            latestGeometryBytes = geometryBytes.coerceAtLeast(0L)
            latestShadowBufferBytes = shadowBufferBytes.coerceAtLeast(0L)
        }
    }

    /**
     * Updates tracked GPU memory residency metrics without recording a render frame duration sample
     * (e.g. immediately after a memory trim while the render loop is stopped).
     */
    fun recordGpuMemory(
        textureBytes: Long,
        geometryBytes: Long,
        shadowBufferBytes: Long,
    ) {
        synchronized(lock) {
            latestTextureBytes = textureBytes.coerceAtLeast(0L)
            latestGeometryBytes = geometryBytes.coerceAtLeast(0L)
            latestShadowBufferBytes = shadowBufferBytes.coerceAtLeast(0L)
        }
    }

    /**
     * Records a skipped frame when the backend declines `beginFrame` under GPU backpressure.
     * Always counts as a jank frame in the fallback ring buffer. Performs zero heap allocations.
     */
    fun recordSkippedFrame(
        targetFrameIntervalNanos: Long,
        workNanos: Long = 0L,
    ) {
        val safeWork = workNanos.coerceAtLeast(0L)
        val duration = maxOf(targetFrameIntervalNanos.coerceAtLeast(1L), safeWork)
        synchronized(lock) {
            loopDurationsNs[loopHead] = duration
            loopCpuDurationsNs[loopHead] = safeWork
            loopGpuDurationsNs[loopHead] = 0L
            loopJankFlags[loopHead] = true
            loopHead = (loopHead + 1) % capacity
            if (loopCount < capacity) {
                loopCount++
            }
        }
    }

    /**
     * Updates cached process PSS readings in KiB from an off-render-thread `Debug.MemoryInfo`
     * poll. Pass `-1` for any unmeasured field. Performs zero heap allocations.
     */
    fun updateProcessMemoryPssKb(
        nativePssKb: Int,
        graphicsPssKb: Int,
        totalPssKb: Int,
    ) {
        synchronized(lock) {
            latestNativePssKb = if (nativePssKb >= 0) nativePssKb else UNMEASURED_KB
            latestGraphicsPssKb = if (graphicsPssKb >= 0) graphicsPssKb else UNMEASURED_KB
            latestTotalPssKb = if (totalPssKb >= 0) totalPssKb else UNMEASURED_KB
        }
    }

    /**
     * Clears rolling frame and phase ring buffers on lifecycle transitions (`start`/`stop`),
     * preserving the latest off-thread PSS sample so memory telemetry stays available.
     */
    fun resetWindow() {
        synchronized(lock) {
            fmHead = 0
            fmCount = 0
            fmLastSampleNanos = 0L
            loopHead = 0
            loopCount = 0
            phaseHead = 0
            phaseCount = 0
            latestDrawCalls = 0
            latestTriangleCount = 0
        }
    }

    /**
     * Computes an immutable [Snapshot] of the current rolling window.
     * Pass [nowNanos] to detect whether `FrameMetrics` samples have gone stale and fall back to
     * render-loop timestamps.
     */
    fun snapshot(nowNanos: Long = System.nanoTime()): Snapshot = synchronized(lock) {
        val useFrameMetrics = fmCount > 0 &&
            (fmLastSampleNanos == 0L || nowNanos <= fmLastSampleNanos || (nowNanos - fmLastSampleNanos) <= frameMetricsStaleTimeoutNanos)

        val durations: LongArray
        val janks: BooleanArray
        val count: Int
        val uiToSwapMs: Float
        val cpuFrameMs: Float
        val gpuFrameMs: Float
        if (useFrameMetrics) {
            durations = fmDurationsNs
            janks = fmJankFlags
            count = fmCount
            uiToSwapMs = meanMs(fmUiToSwapNs, fmCount)
            var measuredCpuSumNs = 0L
            var measuredGpuSumNs = 0L
            var measuredCpuGpuCount = 0
            for (i in 0 until fmCount) {
                if (fmCpuGpuMeasured[i]) {
                    measuredCpuSumNs += fmCpuDurationsNs[i]
                    measuredGpuSumNs += fmGpuDurationsNs[i]
                    measuredCpuGpuCount++
                }
            }
            if (measuredCpuGpuCount > 0) {
                cpuFrameMs = (measuredCpuSumNs.toDouble() / (measuredCpuGpuCount.toDouble() * NANOS_PER_MS))
                    .toFloat()
                    .coerceAtLeast(0f)
                gpuFrameMs = (measuredGpuSumNs.toDouble() / (measuredCpuGpuCount.toDouble() * NANOS_PER_MS))
                    .toFloat()
                    .coerceAtLeast(0f)
            } else {
                cpuFrameMs = meanMs(loopCpuDurationsNs, loopCount)
                gpuFrameMs = meanMs(loopGpuDurationsNs, loopCount)
            }
        } else {
            durations = loopDurationsNs
            janks = loopJankFlags
            count = loopCount
            uiToSwapMs = 0f
            cpuFrameMs = meanMs(loopCpuDurationsNs, loopCount)
            gpuFrameMs = meanMs(loopGpuDurationsNs, loopCount)
        }

        val p50Ms: Float
        val p95Ms: Float
        val p99Ms: Float
        var jankCount = 0
        if (count > 0) {
            System.arraycopy(durations, 0, sortScratchNs, 0, count)
            Arrays.sort(sortScratchNs, 0, count)
            p50Ms = percentileMs(sortScratchNs, count, 0.50)
            p95Ms = percentileMs(sortScratchNs, count, 0.95)
            p99Ms = percentileMs(sortScratchNs, count, 0.99)
            for (i in 0 until count) {
                if (janks[i]) jankCount++
            }
        } else {
            p50Ms = 0f
            p95Ms = 0f
            p99Ms = 0f
        }
        val jankPercent = if (count > 0) (jankCount * 100f) / count else 0f

        val texMb = bytesToMb(latestTextureBytes)
        val geomMb = bytesToMb(latestGeometryBytes)
        val shadowMb = bytesToMb(latestShadowBufferBytes)
        val trackedGpuMb = bytesToMb(latestTextureBytes + latestGeometryBytes + latestShadowBufferBytes)

        Snapshot(
            p50FrameMs = p50Ms,
            p95FrameMs = p95Ms,
            p99FrameMs = p99Ms,
            cpuFrameMs = cpuFrameMs,
            gpuFrameMs = gpuFrameMs,
            jankFrames = jankCount,
            sampleCount = count,
            jankPercent = jankPercent,
            uiToSwapMs = uiToSwapMs,
            frameMetricsActive = useFrameMetrics,
            syncPhaseMs = meanMs(syncPhaseNs, phaseCount),
            avatarSkinPhaseMs = meanMs(avatarSkinPhaseNs, phaseCount),
            uiPhaseMs = meanMs(uiPhaseNs, phaseCount),
            swapPhaseMs = meanMs(swapPhaseNs, phaseCount),
            drawCalls = latestDrawCalls,
            triangleCount = latestTriangleCount,
            textureMemoryBytes = latestTextureBytes,
            geometryMemoryBytes = latestGeometryBytes,
            shadowBufferMemoryBytes = latestShadowBufferBytes,
            trackedGpuMemoryMb = trackedGpuMb,
            textureMemoryMb = texMb,
            geometryMemoryMb = geomMb,
            shadowBufferMemoryMb = shadowMb,
            nativePssMb = kbToMbOrUnmeasured(latestNativePssKb),
            graphicsPssMb = kbToMbOrUnmeasured(latestGraphicsPssKb),
            totalPssMb = kbToMbOrUnmeasured(latestTotalPssKb),
        )
    }

    /** Converts the current rolling telemetry into a pure-Kotlin [FramePerformanceTelemetry] for diagnostics export. */
    fun toDiagnosticsTelemetry(
        fps: Int,
        targetFps: Int,
        meanFrameMs: Float,
        nowNanos: Long = System.nanoTime(),
    ): FramePerformanceTelemetry {
        val snap = snapshot(nowNanos)
        return FramePerformanceTelemetry(
            fps = fps,
            targetFps = targetFps,
            meanFrameMs = meanFrameMs,
            cpuFrameMs = snap.cpuFrameMs,
            gpuFrameMs = snap.gpuFrameMs,
            p50FrameMs = snap.p50FrameMs,
            p95FrameMs = snap.p95FrameMs,
            p99FrameMs = snap.p99FrameMs,
            jankFrames = snap.jankFrames,
            sampleCount = snap.sampleCount,
            jankPercent = snap.jankPercent,
            uiToSwapMs = snap.uiToSwapMs,
            source = if (snap.frameMetricsActive) {
                FramePerformanceTelemetry.SOURCE_FRAME_METRICS
            } else {
                FramePerformanceTelemetry.SOURCE_RENDER_LOOP_FALLBACK
            },
            syncPhaseMs = snap.syncPhaseMs,
            avatarSkinPhaseMs = snap.avatarSkinPhaseMs,
            uiPhaseMs = snap.uiPhaseMs,
            swapPhaseMs = snap.swapPhaseMs,
            drawCalls = snap.drawCalls,
            triangleCount = snap.triangleCount,
            kTris = snap.kTris,
            textureMemoryMb = snap.textureMemoryMb,
            geometryMemoryMb = snap.geometryMemoryMb,
            shadowBufferMemoryMb = snap.shadowBufferMemoryMb,
            trackedGpuMemoryMb = snap.trackedGpuMemoryMb,
            nativePssMb = snap.nativePssMb,
            graphicsPssMb = snap.graphicsPssMb,
            totalPssMb = snap.totalPssMb,
        )
    }

    companion object {
        const val DEFAULT_WINDOW_SIZE: Int = 120
        const val MIN_WINDOW_SIZE: Int = 16
        const val MAX_WINDOW_SIZE: Int = 600
        const val DEFAULT_FRAME_METRICS_STALE_NS: Long = 3_000_000_000L
        const val UNMEASURED_KB: Int = -1
        const val UNMEASURED_DURATION_NS: Long = -1L
        private const val BYTES_PER_MB: Double = 1024.0 * 1024.0
        private const val NANOS_PER_MS: Double = 1_000_000.0

        private fun percentileMs(sortedNanos: LongArray, count: Int, quantile: Double): Float {
            if (count <= 0) return 0f
            val rank = ceil(quantile * count).toInt().coerceIn(1, count) - 1
            return (sortedNanos[rank] / NANOS_PER_MS).toFloat().coerceAtLeast(0f)
        }

        private fun meanMs(values: LongArray, count: Int): Float {
            if (count <= 0) return 0f
            var sum = 0L
            for (i in 0 until count) {
                sum += values[i]
            }
            return (sum.toDouble() / (count.toDouble() * NANOS_PER_MS)).toFloat().coerceAtLeast(0f)
        }

        private fun bytesToMb(bytes: Long): Int {
            if (bytes <= 0L) return 0
            return (bytes / BYTES_PER_MB).roundToInt()
        }

        private fun kbToMbOrUnmeasured(kb: Int): Int {
            if (kb < 0) return FramePerformanceTelemetry.UNMEASURED_PSS_MB
            return (kb / 1024.0).roundToInt()
        }
    }
}
