package app.linkpoint.viewer.world

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import androidx.annotation.RequiresApi

internal interface PerformanceHintSessionAdapter {
    fun reportActualWorkDuration(actualDurationNanos: Long)

    fun updateTargetWorkDuration(targetDurationNanos: Long)

    fun close()
}

/**
 * Manages an Android ADPF [PerformanceHintManager.Session] (API 31+) bound to the render thread
 * TID so the OS scheduler can tune CPU frequencies smoothly from actual per-frame work durations.
 *
 * Completely no-ops on API 26–30 and degrades safely when the device does not expose a hint session.
 */
class RenderPerformanceHintController internal constructor(
    private val sdkInt: Int,
    private val sessionFactory: (tids: IntArray, targetWorkDurationNanos: Long) -> PerformanceHintSessionAdapter?,
    private val tidProvider: () -> Int,
) {
    private var session: PerformanceHintSessionAdapter? = null
    private var lastTargetDurationNanos: Long = 0L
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

    /** Closes the underlying hint session cleanly. Idempotent and safe to call multiple times. */
    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        val activeSession = session
        session = null
        lastTargetDurationNanos = 0L
        if (activeSession != null) {
            val _ = runCatching { activeSession.close() }
        }
    }

    private fun createSessionLocked(targetWorkDurationNanos: Long) {
        creationAttempted = true
        val tid = tidProvider()
        if (tid <= 0 || targetWorkDurationNanos <= 0L) return
        val created = runCatching {
            sessionFactory(intArrayOf(tid), targetWorkDurationNanos)
        }.getOrNull()
        if (created != null) {
            session = created
            lastTargetDurationNanos = targetWorkDurationNanos
        }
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
            return object : PerformanceHintSessionAdapter {
                override fun reportActualWorkDuration(actualDurationNanos: Long) {
                    platformSession.reportActualWorkDuration(actualDurationNanos)
                }

                override fun updateTargetWorkDuration(targetDurationNanos: Long) {
                    platformSession.updateTargetWorkDuration(targetDurationNanos)
                }

                override fun close() {
                    platformSession.close()
                }
            }
        }
    }
}
