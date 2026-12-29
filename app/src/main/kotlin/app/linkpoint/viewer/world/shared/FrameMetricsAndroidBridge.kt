package app.linkpoint.viewer.world.shared

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.View
import android.view.Window
import app.linkpoint.viewer.world.AdaptiveVSyncController
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Attaches Android's native [Window.OnFrameMetricsAvailableListener] (API 24+, supported on
 * `minSdk = 29`) to the host [Activity.getWindow] and feeds compositor-accurate total frame
 * durations, UI-to-swap latency, and dropped-frame jank flags into [FramePacingTelemetry].
 *
 * When no host [Window] is available (headless unit tests or non-Activity contexts), attachment
 * is a clean no-op and [FramePacingTelemetry] automatically falls back to render-loop timestamps.
 */
internal class WindowFrameMetricsBridge(
    private val telemetry: FramePacingTelemetry,
    private val targetFpsProvider: () -> Float,
) {
    private val lock = Any()
    private var attachedWindow: Window? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null

    private val listener = Window.OnFrameMetricsAvailableListener { _, frameMetrics, _ ->
        val totalDurationNs = frameMetrics.getMetric(FrameMetrics.TOTAL_DURATION)
        if (totalDurationNs <= 0L) return@OnFrameMetricsAvailableListener

        val uiToSwapNs =
            safeMetric(frameMetrics, FrameMetrics.INPUT_HANDLING_DURATION) +
                safeMetric(frameMetrics, FrameMetrics.ANIMATION_DURATION) +
                safeMetric(frameMetrics, FrameMetrics.LAYOUT_MEASURE_DURATION) +
                safeMetric(frameMetrics, FrameMetrics.DRAW_DURATION) +
                safeMetric(frameMetrics, FrameMetrics.SYNC_DURATION) +
                safeMetric(frameMetrics, FrameMetrics.COMMAND_ISSUE_DURATION) +
                safeMetric(frameMetrics, FrameMetrics.SWAP_BUFFERS_DURATION)

        val rawGpuDurationNs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            frameMetrics.getMetric(FrameMetrics.GPU_DURATION)
        } else {
            FramePacingTelemetry.UNMEASURED_DURATION_NS
        }
        val gpuDurationNs = sanitizeGpuDurationNanos(rawGpuDurationNs)
        val cpuDurationNs = deriveCpuDurationNanos(
            totalDurationNanos = totalDurationNs,
            gpuDurationNanos = gpuDurationNs,
        )

        val deadlineNs = resolveDeadlineNanos(frameMetrics)
        val isJank = totalDurationNs > deadlineNs
        telemetry.recordFrameMetricsSample(
            totalDurationNanos = totalDurationNs,
            uiToSwapNanos = uiToSwapNs,
            jank = isJank,
            sampleTimestampNanos = System.nanoTime(),
            cpuDurationNanos = cpuDurationNs,
            gpuDurationNanos = gpuDurationNs,
        )
    }

    /** Attaches the listener to the [Window] hosting [view], if resolvable. */
    fun attach(view: View?) {
        val window = resolveWindow(view?.context) ?: return
        synchronized(lock) {
            if (attachedWindow === window) return
            detachLocked()
            val thread = HandlerThread("linkpoint-frame-metrics").apply { start() }
            val h = Handler(thread.looper)
            try {
                window.addOnFrameMetricsAvailableListener(listener, h)
                attachedWindow = window
                handlerThread = thread
                handler = h
            } catch (_: Throwable) {
                val _ = thread.quitSafely()
            }
        }
    }

    /** Unregisters the listener from the current [Window] and stops the callback thread. */
    fun detach() {
        synchronized(lock) {
            detachLocked()
        }
    }

    /** Detaches and releases all resources. */
    fun destroy() {
        detach()
    }

    private fun detachLocked() {
        val win = attachedWindow
        attachedWindow = null
        if (win != null) {
            try {
                win.removeOnFrameMetricsAvailableListener(listener)
            } catch (_: IllegalArgumentException) {
                // Listener was already removed by the window.
            } catch (_: Throwable) {
                // Ignore teardown races when the activity window is already destroyed.
            }
        }
        handler = null
        val thread = handlerThread
        handlerThread = null
        if (thread != null) {
            val _ = thread.quitSafely()
        }
    }

    private fun resolveDeadlineNanos(frameMetrics: FrameMetrics): Long {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val osDeadline = frameMetrics.getMetric(FrameMetrics.DEADLINE)
            if (osDeadline > 0L) {
                return osDeadline
            }
        }
        val targetFps = targetFpsProvider().coerceIn(24f, 144f)
        val targetIntervalNs = (1_000_000_000.0 / targetFps).toLong()
        return targetIntervalNs + AdaptiveVSyncController.FRAME_PACING_TOLERANCE_NS
    }

    companion object {
        private fun safeMetric(frameMetrics: FrameMetrics, id: Int): Long = frameMetrics.getMetric(id).coerceAtLeast(0L)

        internal fun sanitizeGpuDurationNanos(rawGpuDurationNanos: Long): Long = if (rawGpuDurationNanos >= 0L) {
            rawGpuDurationNanos
        } else {
            FramePacingTelemetry.UNMEASURED_DURATION_NS
        }

        internal fun deriveCpuDurationNanos(
            totalDurationNanos: Long,
            gpuDurationNanos: Long,
        ): Long = if (gpuDurationNanos >= 0L) {
            (totalDurationNanos - gpuDurationNanos).coerceAtLeast(0L)
        } else {
            FramePacingTelemetry.UNMEASURED_DURATION_NS
        }

        internal fun resolveWindow(context: Context?): Window? {
            var current = context
            var depth = 0
            while (current != null && depth < 16) {
                if (current is Activity) {
                    return current.window
                }
                current = (current as? ContextWrapper)?.baseContext
                depth++
            }
            return null
        }
    }
}

/**
 * Samples process native, graphics, and total PSS via [Debug.getMemoryInfo] off the render thread
 * at a throttled cadence (at most once every [minSampleIntervalNanos], default 2 seconds) so
 * binder/procfs IPC never stalls frame pacing.
 */
internal class ThrottledPssSampler(
    private val telemetry: FramePacingTelemetry,
    private val minSampleIntervalNanos: Long = MIN_SAMPLE_INTERVAL_NS,
) {
    private val active = AtomicBoolean(false)
    private val destroyed = AtomicBoolean(false)
    private val inFlight = AtomicBoolean(false)
    private val lastRequestedNanos = AtomicLong(0L)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "linkpoint-pss-sampler").apply { isDaemon = true }
    }
    private val reusableMemoryInfo = Debug.MemoryInfo()

    fun start() {
        if (destroyed.get()) return
        active.set(true)
        lastRequestedNanos.set(0L)
    }

    fun stop() {
        active.set(false)
    }

    fun destroy() {
        active.set(false)
        if (destroyed.compareAndSet(false, true)) {
            executor.shutdownNow()
        }
    }

    /**
     * Non-blocking trigger called from the render loop. Submits an off-thread `Debug.getMemoryInfo`
     * sample only if active, idle, and at least [minSampleIntervalNanos] has elapsed since the
     * previous sample request.
     */
    fun requestSampleIfDue(nowNanos: Long) {
        if (!active.get() || destroyed.get()) return
        val last = lastRequestedNanos.get()
        if (last > 0L && nowNanos >= last && (nowNanos - last) < minSampleIntervalNanos) {
            return
        }
        if (!inFlight.compareAndSet(false, true)) return
        lastRequestedNanos.set(nowNanos)
        try {
            executor.execute {
                try {
                    if (!active.get() || destroyed.get()) return@execute
                    Debug.getMemoryInfo(reusableMemoryInfo)
                    val nativeKb = reusableMemoryInfo.nativePss
                    val graphicsKb = reusableMemoryInfo.getMemoryStat("summary.graphics")?.toIntOrNull()
                        ?: FramePacingTelemetry.UNMEASURED_KB
                    val totalKb = reusableMemoryInfo.totalPss
                    telemetry.updateProcessMemoryPssKb(
                        nativePssKb = nativeKb,
                        graphicsPssKb = graphicsKb,
                        totalPssKb = totalKb,
                    )
                } catch (_: Throwable) {
                    // Leave previous or unmeasured PSS intact if Debug.getMemoryInfo is unavailable.
                } finally {
                    inFlight.set(false)
                }
            }
        } catch (_: Throwable) {
            inFlight.set(false)
        }
    }

    companion object {
        /** At most one `Debug.MemoryInfo` poll every 2 seconds. */
        const val MIN_SAMPLE_INTERVAL_NS: Long = 2_000_000_000L
    }
}
