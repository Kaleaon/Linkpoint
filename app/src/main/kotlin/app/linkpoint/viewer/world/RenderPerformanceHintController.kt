package app.linkpoint.viewer.world

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.os.WorkDuration
import androidx.annotation.RequiresApi

internal interface PerformanceHintSessionAdapter {
    fun reportActualWorkDuration(actualDurationNanos: Long)

    fun reportActualWorkDuration(
        totalDurationNanos: Long,
        cpuDurationNanos: Long,
        gpuDurationNanos: Long,
        workPeriodStartTimestampNanos: Long,
    ) {
        reportActualWorkDuration(totalDurationNanos)
    }

    fun updateTargetWorkDuration(targetDurationNanos: Long)

    fun setThreads(tids: IntArray) {}

    fun close()
}

/**
 * Manages an Android ADPF [PerformanceHintManager.Session] (API 31+) bound to the render thread
 * and registered background frame-prep worker TIDs so the OS scheduler can tune CPU/GPU clocks
 * smoothly from per-frame CPU, GPU, and total work durations.
 *
 * - API 35+: reports structured [WorkDuration] (CPU, GPU, total, and start timestamp) and updates
 *   session thread sets via [PerformanceHintManager.Session.setThreads].
 * - API 34: updates session thread sets via `setThreads` and reports total effective durations via
 *   `reportActualWorkDuration(Long)`.
 * - API 31–33: reports total effective durations via `reportActualWorkDuration(Long)` and skips
 *   `setThreads` safely.
 * - API 26–30: strict no-op.
 */
class RenderPerformanceHintController internal constructor(
    private val sdkInt: Int,
    private val sessionFactory: (tids: IntArray, targetWorkDurationNanos: Long) -> PerformanceHintSessionAdapter?,
    private val tidProvider: () -> Int,
) {
    private var session: PerformanceHintSessionAdapter? = null
    private var lastTargetDurationNanos: Long = 0L
    private var primaryTid: Int = 0
    private val workerTids = LinkedHashSet<Int>()
    private var appliedTids: IntArray = IntArray(0)
    private var creationAttempted: Boolean = false
    private var closed: Boolean = false

    val isActive: Boolean
        get() = !closed && session != null

    /**
     * Ensures a hint session exists (on API 31+) and updates its target work duration whenever
     * [targetFps] changes.
     */
    @Synchronized
    fun updateTargetFps(targetFps: Float) {
        if (closed || sdkInt < Build.VERSION_CODES.S) return
        val targetNanos = targetWorkDurationNanosForFps(targetFps)
        val existing = session
        if (existing == null) {
            if (!creationAttempted) {
                createSessionLocked(targetNanos)
            }
            return
        }
        if (targetNanos != lastTargetDurationNanos) {
            val updated = runCatching {
                existing.updateTargetWorkDuration(targetNanos)
                true
            }.getOrDefault(false)
            if (updated) {
                lastTargetDurationNanos = targetNanos
            }
        }
    }

    /**
     * Registers an auxiliary worker thread Linux TID (such as `BackgroundFramePrepWorker`) with
     * the ADPF hint session.
     *
     * Deduplicates TIDs, ignores non-positive values, includes pre-registered TIDs when the
     * session is later created, and updates an active session via `setThreads` on API 34+.
     */
    @Synchronized
    fun registerWorkerThread(tid: Int) {
        if (closed || sdkInt < Build.VERSION_CODES.S || tid <= 0) return
        if (!workerTids.add(tid)) return
        val activeSession = session ?: return
        if (sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val nextTids = buildActiveTidsLocked()
        if (nextTids.isEmpty() || nextTids.contentEquals(appliedTids)) return
        val updated = runCatching {
            activeSession.setThreads(nextTids)
            true
        }.getOrDefault(false)
        if (updated) {
            appliedTids = nextTids
        }
    }

    /**
     * Reports the actual CPU work duration of a rendered frame in nanoseconds.
     * Non-positive durations and unsupported API levels are safely ignored.
     */
    @Synchronized
    fun reportActualWorkDuration(actualWorkDurationNanos: Long, targetFps: Float? = null) {
        if (closed || sdkInt < Build.VERSION_CODES.S || actualWorkDurationNanos <= 0L) return
        if (session == null && !creationAttempted && targetFps != null) {
            createSessionLocked(targetWorkDurationNanosForFps(targetFps))
        }
        val activeSession = session ?: return
        val _ = runCatching {
            activeSession.reportActualWorkDuration(actualWorkDurationNanos)
        }
    }

    /**
     * Reports structured per-frame CPU, GPU, and total work durations in nanoseconds.
     *
     * On API 35+, invokes [PerformanceHintSessionAdapter.reportActualWorkDuration] with
     * [WorkDuration] fields. On API 31–34, falls back to `reportActualWorkDuration(Long)` using
     * [totalDurationNanos].
     */
    @Synchronized
    fun reportActualWorkDuration(
        totalDurationNanos: Long,
        cpuDurationNanos: Long,
        gpuDurationNanos: Long,
        workPeriodStartTimestampNanos: Long = 0L,
        targetFps: Float? = null,
    ) {
        if (closed || sdkInt < Build.VERSION_CODES.S || totalDurationNanos <= 0L) return
        if (session == null && !creationAttempted && targetFps != null) {
            createSessionLocked(targetWorkDurationNanosForFps(targetFps))
        }
        val activeSession = session ?: return
        val safeTotal = totalDurationNanos.coerceAtLeast(1L)
        if (sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val safeCpu = cpuDurationNanos.coerceAtLeast(0L)
            val safeGpu = gpuDurationNanos.coerceAtLeast(0L)
            val safeStart = workPeriodStartTimestampNanos.coerceAtLeast(0L)
            val _ = runCatching {
                activeSession.reportActualWorkDuration(
                    totalDurationNanos = safeTotal,
                    cpuDurationNanos = safeCpu,
                    gpuDurationNanos = safeGpu,
                    workPeriodStartTimestampNanos = safeStart,
                )
            }
        } else {
            val _ = runCatching {
                activeSession.reportActualWorkDuration(safeTotal)
            }
        }
    }

    /** Closes the underlying hint session cleanly. Idempotent and safe to call multiple times. */
    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        val activeSession = session
        session = null
        lastTargetDurationNanos = 0L
        primaryTid = 0
        appliedTids = IntArray(0)
        workerTids.clear()
        if (activeSession != null) {
            val _ = runCatching { activeSession.close() }
        }
    }

    private fun createSessionLocked(targetWorkDurationNanos: Long) {
        creationAttempted = true
        val tid = tidProvider()
        if (tid <= 0 || targetWorkDurationNanos <= 0L) return
        primaryTid = tid
        val tids = buildActiveTidsLocked()
        if (tids.isEmpty()) return
        val created = runCatching {
            sessionFactory(tids, targetWorkDurationNanos)
        }.getOrNull()
        if (created != null) {
            session = created
            lastTargetDurationNanos = targetWorkDurationNanos
            appliedTids = tids
        }
    }

    private fun buildActiveTidsLocked(): IntArray {
        val unique = LinkedHashSet<Int>(1 + workerTids.size)
        if (primaryTid > 0) {
            val _ = unique.add(primaryTid)
        }
        for (workerTid in workerTids) {
            if (workerTid > 0) {
                val _ = unique.add(workerTid)
            }
        }
        return unique.toIntArray()
    }

    companion object {
        fun targetWorkDurationNanosForFps(targetFps: Float): Long {
            val fps = AdaptiveVSyncController.sanitizeRefreshHz(targetFps)
            return (1_000_000_000.0 / fps).toLong().coerceAtLeast(1L)
        }

        fun create(context: Context): RenderPerformanceHintController {
            val appContext = context.applicationContext
            return RenderPerformanceHintController(
                sdkInt = Build.VERSION.SDK_INT,
                sessionFactory = { tids, targetWorkDurationNanos ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        createAndroidHintSession(appContext, tids, targetWorkDurationNanos)
                    } else {
                        null
                    }
                },
                tidProvider = { Process.myTid() },
            )
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun createAndroidHintSession(
            context: Context,
            tids: IntArray,
            targetWorkDurationNanos: Long,
        ): PerformanceHintSessionAdapter? {
            val manager = context.getSystemService(PerformanceHintManager::class.java) ?: return null
            val platformSession = manager.createHintSession(tids, targetWorkDurationNanos) ?: return null
            val reusableWorkDuration = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                WorkDuration()
            } else {
                null
            }
            return object : PerformanceHintSessionAdapter {
                override fun reportActualWorkDuration(actualDurationNanos: Long) {
                    platformSession.reportActualWorkDuration(actualDurationNanos)
                }

                override fun reportActualWorkDuration(
                    totalDurationNanos: Long,
                    cpuDurationNanos: Long,
                    gpuDurationNanos: Long,
                    workPeriodStartTimestampNanos: Long,
                ) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                        reusableWorkDuration != null &&
                        workPeriodStartTimestampNanos > 0L
                    ) {
                        reusableWorkDuration.actualTotalDurationNanos = totalDurationNanos
                        reusableWorkDuration.actualCpuDurationNanos = cpuDurationNanos
                        reusableWorkDuration.actualGpuDurationNanos = gpuDurationNanos
                        reusableWorkDuration.workPeriodStartTimestampNanos = workPeriodStartTimestampNanos
                        platformSession.reportActualWorkDuration(reusableWorkDuration)
                    } else {
                        platformSession.reportActualWorkDuration(totalDurationNanos)
                    }
                }

                override fun updateTargetWorkDuration(targetDurationNanos: Long) {
                    platformSession.updateTargetWorkDuration(targetDurationNanos)
                }

                override fun setThreads(tids: IntArray) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        platformSession.setThreads(tids)
                    }
                }

                override fun close() {
                    platformSession.close()
                }
            }
        }
    }
}
