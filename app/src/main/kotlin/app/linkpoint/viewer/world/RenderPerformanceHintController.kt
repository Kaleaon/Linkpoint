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

    fun setPreferPowerEfficiency(enabled: Boolean) {}

    fun close()
}

/**
 * Manages an Android ADPF [PerformanceHintManager.Session] (API 31+) bound to the render thread
 * and registered background frame-prep worker TIDs so the OS scheduler can tune CPU/GPU clocks
 * smoothly from per-frame CPU, GPU, and total work durations.
 *
 * - API 35+: reports structured [WorkDuration] (CPU, GPU, total, and start timestamp), signals
 *   power-efficiency preference via [PerformanceHintManager.Session.setPreferPowerEfficiency], and
 *   updates session thread sets via [PerformanceHintManager.Session.setThreads].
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
    private var threadsDirty: Boolean = false
    private var frameSetThreadsRetryAttempts: Int = 0
    private var desiredPreferPowerEfficiency: Boolean = false
    private var appliedPreferPowerEfficiency: Boolean? = null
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
        if (threadsDirty) {
            syncThreadsLocked(existing)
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
        val added = workerTids.add(tid)
        if (!added && !threadsDirty) return
        if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            threadsDirty = true
            frameSetThreadsRetryAttempts = 0
        }
        val activeSession = session ?: return
        syncThreadsLocked(activeSession)
    }

    /**
     * Signals whether the ADPF session should prefer power efficiency over peak clock frequency
     * (API 35+).
     *
     * Caches the desired flag if called before session creation, deduplicates unchanged values,
     * swallows platform binder exceptions, and no-ops cleanly on API 34 and below.
     */
    @Synchronized
    fun setPreferPowerEfficiency(enabled: Boolean) {
        if (closed || sdkInt < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        desiredPreferPowerEfficiency = enabled
        val activeSession = session ?: return
        if (appliedPreferPowerEfficiency == enabled) return
        val updated = runCatching {
            activeSession.setPreferPowerEfficiency(enabled)
            true
        }.getOrDefault(false)
        if (updated) {
            appliedPreferPowerEfficiency = enabled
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
        if (threadsDirty) {
            syncThreadsForFrameLocked(activeSession)
        }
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
        if (threadsDirty) {
            syncThreadsForFrameLocked(activeSession)
        }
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
        threadsDirty = false
        frameSetThreadsRetryAttempts = 0
        workerTids.clear()
        desiredPreferPowerEfficiency = false
        appliedPreferPowerEfficiency = null
        if (activeSession != null) {
            val _ = runCatching { activeSession.close() }
        }
    }

    private fun syncThreadsForFrameLocked(activeSession: PerformanceHintSessionAdapter) {
        if (!threadsDirty || sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        if (frameSetThreadsRetryAttempts >= MAX_FRAME_SET_THREADS_RETRIES) return
        syncThreadsLocked(activeSession)
        if (threadsDirty) {
            frameSetThreadsRetryAttempts++
        }
    }

    private fun syncThreadsLocked(activeSession: PerformanceHintSessionAdapter) {
        if (!threadsDirty || sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val nextTids = buildActiveTidsLocked()
        if (nextTids.isEmpty() || nextTids.contentEquals(appliedTids)) {
            threadsDirty = false
            frameSetThreadsRetryAttempts = 0
            return
        }
        val updated = runCatching {
            activeSession.setThreads(nextTids)
            true
        }.getOrDefault(false)
        if (updated) {
            appliedTids = nextTids
            threadsDirty = false
            frameSetThreadsRetryAttempts = 0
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
            threadsDirty = false
            frameSetThreadsRetryAttempts = 0
            if (sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                if (desiredPreferPowerEfficiency) {
                    val updated = runCatching {
                        created.setPreferPowerEfficiency(true)
                        true
                    }.getOrDefault(false)
                    appliedPreferPowerEfficiency = updated
                } else {
                    appliedPreferPowerEfficiency = false
                }
            }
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
        internal const val MAX_FRAME_SET_THREADS_RETRIES = 3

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

                override fun setPreferPowerEfficiency(enabled: Boolean) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                        platformSession.setPreferPowerEfficiency(enabled)
                    }
                }

                override fun close() {
                    platformSession.close()
                }
            }
        }
    }
}
