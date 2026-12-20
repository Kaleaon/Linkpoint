package app.linkpoint.viewer.world

import android.os.Build
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.shared.BackgroundFramePrepWorker
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class RenderPerformanceHintControllerTest {

    private data class RecordedWorkDuration(
        val totalDurationNanos: Long,
        val cpuDurationNanos: Long,
        val gpuDurationNanos: Long,
        val workPeriodStartTimestampNanos: Long,
    )

    private class FakeHintSession(
        var failReport: Boolean = false,
        var failWorkDuration: Boolean = false,
        var failUpdate: Boolean = false,
        var failSetThreads: Boolean = false,
        var failSetPreferPowerEfficiency: Boolean = false,
        var failClose: Boolean = false,
    ) : PerformanceHintSessionAdapter {
        val reportedDurations = mutableListOf<Long>()
        val reportedWorkDurations = mutableListOf<RecordedWorkDuration>()
        val updatedTargets = mutableListOf<Long>()
        val setThreadsCalls = mutableListOf<IntArray>()
        var setThreadsAttempts = 0
        val preferPowerEfficiencyCalls = mutableListOf<Boolean>()
        var closeCount = 0

        override fun reportActualWorkDuration(actualDurationNanos: Long) {
            if (failReport) throw IllegalStateException("report failed")
            reportedDurations += actualDurationNanos
        }

        override fun reportActualWorkDuration(
            totalDurationNanos: Long,
            cpuDurationNanos: Long,
            gpuDurationNanos: Long,
            workPeriodStartTimestampNanos: Long,
        ) {
            if (failWorkDuration) throw IllegalStateException("workDuration report failed")
            reportedWorkDurations += RecordedWorkDuration(
                totalDurationNanos = totalDurationNanos,
                cpuDurationNanos = cpuDurationNanos,
                gpuDurationNanos = gpuDurationNanos,
                workPeriodStartTimestampNanos = workPeriodStartTimestampNanos,
            )
        }

        override fun updateTargetWorkDuration(targetDurationNanos: Long) {
            if (failUpdate) throw IllegalStateException("update failed")
            updatedTargets += targetDurationNanos
        }

        override fun setThreads(tids: IntArray) {
            setThreadsAttempts++
            if (failSetThreads) throw IllegalStateException("setThreads failed")
            setThreadsCalls += tids.copyOf()
        }

        override fun setPreferPowerEfficiency(enabled: Boolean) {
            if (failSetPreferPowerEfficiency) throw IllegalStateException("setPreferPowerEfficiency failed")
            preferPowerEfficiencyCalls += enabled
        }

        override fun close() {
            closeCount++
            if (failClose) throw IllegalStateException("close failed")
        }
    }

    @Test
    fun `lifecycle creates session on API 31+, reports work duration, updates target duration, and closes cleanly`() {
        val fakeSession = FakeHintSession()
        var createdTids: IntArray? = null
        var createdTargetNs = -1L
        var createCalls = 0

        val controller = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.S,
            sessionFactory = { tids, targetNs ->
                createCalls++
                createdTids = tids
                createdTargetNs = targetNs
                fakeSession
            },
            tidProvider = { 4242 },
        )

        assertFalse(controller.isActive)

        // First targetFps creates the session bound to render thread TID.
        controller.updateTargetFps(60f)
        assertTrue(controller.isActive)
        assertEquals(1, createCalls)
        assertArrayEquals(intArrayOf(4242), createdTids)
        assertEquals(16_666_666L, createdTargetNs)
        assertTrue(fakeSession.updatedTargets.isEmpty())

        // Redundant same targetFps does not call updateTargetWorkDuration.
        controller.updateTargetFps(60f)
        assertTrue(fakeSession.updatedTargets.isEmpty())

        // Report valid frame work durations; non-positive durations are ignored.
        controller.reportActualWorkDuration(0L)
        controller.reportActualWorkDuration(-100L)
        controller.reportActualWorkDuration(9_500_000L)
        controller.reportActualWorkDuration(11_200_000L)
        assertEquals(listOf(9_500_000L, 11_200_000L), fakeSession.reportedDurations)

        // Changing targetFps (e.g., thermal step-down 60 -> 30 FPS) updates target work duration.
        controller.updateTargetFps(30f)
        assertEquals(listOf(33_333_333L), fakeSession.updatedTargets)

        // Switching to 120 FPS updates target work duration again.
        controller.updateTargetFps(120f)
        assertEquals(listOf(33_333_333L, 8_333_333L), fakeSession.updatedTargets)

        // Closing closes the session once and makes subsequent operations no-ops.
        controller.close()
        assertFalse(controller.isActive)
        assertEquals(1, fakeSession.closeCount)

        controller.close()
        assertEquals(1, fakeSession.closeCount)

        controller.updateTargetFps(60f)
        controller.reportActualWorkDuration(5_000_000L)
        assertEquals(listOf(9_500_000L, 11_200_000L), fakeSession.reportedDurations)
        assertEquals(listOf(33_333_333L, 8_333_333L), fakeSession.updatedTargets)
    }

    @Test
    fun `API 35+ reports structured WorkDuration with CPU, GPU, total, and start timestamp and updates threads`() {
        val fakeSession = FakeHintSession()
        var createdTids: IntArray? = null
        val controller = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            sessionFactory = { tids, _ ->
                createdTids = tids
                fakeSession
            },
            tidProvider = { 1001 },
        )

        controller.updateTargetFps(60f)
        assertArrayEquals(intArrayOf(1001), createdTids)

        // Register worker thread TID: invokes setThreads with [primaryTid, workerTid].
        controller.registerWorkerThread(2002)
        assertEquals(1, fakeSession.setThreadsCalls.size)
        assertArrayEquals(intArrayOf(1001, 2002), fakeSession.setThreadsCalls[0])

        // Duplicate worker TID, primary TID, and non-positive TIDs do not trigger redundant setThreads.
        controller.registerWorkerThread(2002)
        controller.registerWorkerThread(1001)
        controller.registerWorkerThread(0)
        controller.registerWorkerThread(-5)
        assertEquals(1, fakeSession.setThreadsCalls.size)

        // Report structured CPU/GPU/total WorkDuration.
        controller.reportActualWorkDuration(
            totalDurationNanos = 21_000_000L,
            cpuDurationNanos = 6_000_000L,
            gpuDurationNanos = 15_000_000L,
            workPeriodStartTimestampNanos = 999_000_000L,
            targetFps = 60f,
        )
        assertTrue(fakeSession.reportedDurations.isEmpty())
        assertEquals(
            listOf(
                RecordedWorkDuration(
                    totalDurationNanos = 21_000_000L,
                    cpuDurationNanos = 6_000_000L,
                    gpuDurationNanos = 15_000_000L,
                    workPeriodStartTimestampNanos = 999_000_000L,
                ),
            ),
            fakeSession.reportedWorkDurations,
        )

        // Non-positive total duration is ignored.
        controller.reportActualWorkDuration(
            totalDurationNanos = 0L,
            cpuDurationNanos = 5_000_000L,
            gpuDurationNanos = 0L,
            workPeriodStartTimestampNanos = 1_000_000_000L,
        )
        assertEquals(1, fakeSession.reportedWorkDurations.size)
    }

    @Test
    fun `API 34 updates threads via setThreads and falls back to Long reportActualWorkDuration`() {
        val fakeSession = FakeHintSession()
        var createdTids: IntArray? = null
        val controller = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            sessionFactory = { tids, _ ->
                createdTids = tids
                fakeSession
            },
            tidProvider = { 3001 },
        )

        // Pre-registering a worker TID before session creation includes it in the initial session.
        controller.registerWorkerThread(3002)
        controller.updateTargetFps(60f)
        assertArrayEquals(intArrayOf(3001, 3002), createdTids)
        assertTrue(fakeSession.setThreadsCalls.isEmpty())

        // Registering another worker TID updates the active session via setThreads.
        controller.registerWorkerThread(3003)
        assertEquals(1, fakeSession.setThreadsCalls.size)
        assertArrayEquals(intArrayOf(3001, 3002, 3003), fakeSession.setThreadsCalls[0])

        // Structured report falls back to total Long duration on API 34 (WorkDuration is API 35+).
        controller.reportActualWorkDuration(
            totalDurationNanos = 22_000_000L,
            cpuDurationNanos = 5_000_000L,
            gpuDurationNanos = 17_000_000L,
            workPeriodStartTimestampNanos = 500_000L,
        )
        assertTrue(fakeSession.reportedWorkDurations.isEmpty())
        assertEquals(listOf(22_000_000L), fakeSession.reportedDurations)
    }

    @Test
    fun `API 31 to 33 reports inflated total duration via Long overload and skips setThreads safely`() {
        for (api in Build.VERSION_CODES.S..Build.VERSION_CODES.TIRAMISU) {
            val fakeSession = FakeHintSession()
            val controller = RenderPerformanceHintController(
                sdkInt = api,
                sessionFactory = { _, _ -> fakeSession },
                tidProvider = { 4100 },
            )
            controller.updateTargetFps(60f)
            controller.registerWorkerThread(4101)
            assertTrue("API $api must not invoke setThreads", fakeSession.setThreadsCalls.isEmpty())

            controller.reportActualWorkDuration(
                totalDurationNanos = 25_000_000L,
                cpuDurationNanos = 4_000_000L,
                gpuDurationNanos = 21_000_000L,
                workPeriodStartTimestampNanos = 123_456L,
            )
            assertTrue(fakeSession.reportedWorkDurations.isEmpty())
            assertEquals(listOf(25_000_000L), fakeSession.reportedDurations)
            controller.close()
        }
    }

    @Test
    fun `no-ops cleanly on API 26 to 30 without invoking session factory`() {
        var createCalls = 0
        for (api in 26..30) {
            val controller = RenderPerformanceHintController(
                sdkInt = api,
                sessionFactory = { _, _ ->
                    createCalls++
                    FakeHintSession()
                },
                tidProvider = { 1001 },
            )
            controller.registerWorkerThread(1002)
            controller.updateTargetFps(60f)
            controller.reportActualWorkDuration(12_000_000L, targetFps = 60f)
            controller.reportActualWorkDuration(
                totalDurationNanos = 20_000_000L,
                cpuDurationNanos = 5_000_000L,
                gpuDurationNanos = 15_000_000L,
                workPeriodStartTimestampNanos = 100_000L,
                targetFps = 60f,
            )
            controller.updateTargetFps(30f)
            controller.close()
            assertFalse(controller.isActive)
        }
        assertEquals(0, createCalls)
    }

    @Test
    fun `swallows platform exceptions from session factory, report, WorkDuration, setThreads, update, and close`() {
        val throwingSession = FakeHintSession(
            failReport = true,
            failWorkDuration = true,
            failUpdate = true,
            failSetThreads = true,
            failSetPreferPowerEfficiency = true,
            failClose = true,
        )
        val controller = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            sessionFactory = { _, _ -> throwingSession },
            tidProvider = { 777 },
        )

        controller.updateTargetFps(60f)
        assertTrue(controller.isActive)
        controller.registerWorkerThread(778)
        controller.setPreferPowerEfficiency(true)
        controller.setPreferPowerEfficiency(false)
        controller.reportActualWorkDuration(8_000_000L)
        controller.reportActualWorkDuration(
            totalDurationNanos = 20_000_000L,
            cpuDurationNanos = 6_000_000L,
            gpuDurationNanos = 14_000_000L,
            workPeriodStartTimestampNanos = 123_456L,
        )
        controller.updateTargetFps(30f)
        controller.close()
        assertFalse(controller.isActive)

        // Factory throwing or returning null leaves controller inactive without throwing.
        val nullController = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.S,
            sessionFactory = { _, _ -> throw UnsupportedOperationException("no ADPF") },
            tidProvider = { 777 },
        )
        nullController.updateTargetFps(60f)
        nullController.registerWorkerThread(778)
        nullController.reportActualWorkDuration(8_000_000L)
        nullController.close()
        assertFalse(nullController.isActive)
    }

    @Test
    fun `BackgroundFramePrepWorker reports worker TID on startup and registers it with ADPF controller`() {
        val fakeSession = FakeHintSession()
        val controller = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            sessionFactory = { _, _ -> fakeSession },
            tidProvider = { 9001 },
        )
        controller.updateTargetFps(60f)

        val startedLatch = CountDownLatch(1)
        val callbackThreadName = AtomicReference<String?>(null)
        val worker = BackgroundFramePrepWorker(
            threadName = "test-adpf-prep-worker",
            tidProvider = { 9002 },
            onWorkerThreadStarted = { tid ->
                callbackThreadName.set(Thread.currentThread().name)
                controller.registerWorkerThread(tid)
                startedLatch.countDown()
            },
        )
        try {
            worker.schedule(
                scene = SceneStore(),
                camPos = Vec3(128f, 128f, 30f),
                drawDistanceMeters = 128f,
                culler = null,
                filter = RenderDebugFilter(),
                selfLocalId = null,
                isMouselook = false,
                waterHiddenLocalIds = emptySet(),
                isJellyDolledSnapshot = emptySet(),
            )
            assertTrue("Expected worker startup callback to fire", startedLatch.await(5, TimeUnit.SECONDS))
            assertEquals("test-adpf-prep-worker", callbackThreadName.get())
            assertEquals(1, fakeSession.setThreadsCalls.size)
            assertArrayEquals(intArrayOf(9001, 9002), fakeSession.setThreadsCalls[0])
        } finally {
            worker.shutdown()
            controller.close()
        }
    }

    @Test
    fun `transient setThreads failure recovers on duplicate registerWorkerThread without redundant calls after sync`() {
        val fakeSession = FakeHintSession(failSetThreads = true)
        val controller = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            sessionFactory = { _, _ -> fakeSession },
            tidProvider = { 5001 },
        )
        controller.updateTargetFps(60f)

        controller.registerWorkerThread(5002)
        assertEquals(1, fakeSession.setThreadsAttempts)
        assertTrue(fakeSession.setThreadsCalls.isEmpty())

        // Once platform recovers, duplicate registerWorkerThread retries and syncs.
        fakeSession.failSetThreads = false
        controller.registerWorkerThread(5002)
        assertEquals(2, fakeSession.setThreadsAttempts)
        assertEquals(1, fakeSession.setThreadsCalls.size)
        assertArrayEquals(intArrayOf(5001, 5002), fakeSession.setThreadsCalls[0])

        // Subsequent calls do not invoke setThreads redundantly.
        controller.registerWorkerThread(5002)
        controller.updateTargetFps(60f)
        controller.reportActualWorkDuration(8_000_000L)
        assertEquals(2, fakeSession.setThreadsAttempts)
        assertEquals(1, fakeSession.setThreadsCalls.size)
    }

    @Test
    fun `transient setThreads failure recovers on updateTargetFps without redundant calls after sync`() {
        val fakeSession = FakeHintSession(failSetThreads = true)
        val controller = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            sessionFactory = { _, _ -> fakeSession },
            tidProvider = { 6001 },
        )
        controller.updateTargetFps(60f)

        controller.registerWorkerThread(6002)
        assertEquals(1, fakeSession.setThreadsAttempts)
        assertTrue(fakeSession.setThreadsCalls.isEmpty())

        // Even an unchanged targetFps retries pending worker TIDs.
        fakeSession.failSetThreads = false
        controller.updateTargetFps(60f)
        assertEquals(2, fakeSession.setThreadsAttempts)
        assertEquals(1, fakeSession.setThreadsCalls.size)
        assertArrayEquals(intArrayOf(6001, 6002), fakeSession.setThreadsCalls[0])

        // Subsequent calls do not invoke setThreads redundantly.
        controller.updateTargetFps(30f)
        controller.reportActualWorkDuration(9_000_000L)
        assertEquals(2, fakeSession.setThreadsAttempts)
        assertEquals(1, fakeSession.setThreadsCalls.size)
    }

    @Test
    fun `transient setThreads failure recovers on both reportActualWorkDuration overloads`() {
        // 1. Long overload recovery.
        val longSession = FakeHintSession(failSetThreads = true)
        val longController = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            sessionFactory = { _, _ -> longSession },
            tidProvider = { 7001 },
        )
        longController.updateTargetFps(60f)
        longController.registerWorkerThread(7002)
        assertEquals(1, longSession.setThreadsAttempts)
        assertTrue(longSession.setThreadsCalls.isEmpty())

        longSession.failSetThreads = false
        longController.reportActualWorkDuration(7_000_000L)
        assertEquals(2, longSession.setThreadsAttempts)
        assertEquals(1, longSession.setThreadsCalls.size)
        assertArrayEquals(intArrayOf(7001, 7002), longSession.setThreadsCalls[0])
        assertEquals(listOf(7_000_000L), longSession.reportedDurations)

        // Steady-state frame reports do not re-invoke setThreads.
        longController.reportActualWorkDuration(7_500_000L)
        assertEquals(2, longSession.setThreadsAttempts)
        assertEquals(1, longSession.setThreadsCalls.size)

        // 2. Structured WorkDuration overload recovery.
        val structuredSession = FakeHintSession(failSetThreads = true)
        val structuredController = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            sessionFactory = { _, _ -> structuredSession },
            tidProvider = { 7101 },
        )
        structuredController.updateTargetFps(60f)
        structuredController.registerWorkerThread(7102)
        assertEquals(1, structuredSession.setThreadsAttempts)
        assertTrue(structuredSession.setThreadsCalls.isEmpty())

        structuredSession.failSetThreads = false
        structuredController.reportActualWorkDuration(
            totalDurationNanos = 8_000_000L,
            cpuDurationNanos = 8_000_000L,
            gpuDurationNanos = 0L,
            workPeriodStartTimestampNanos = 1_000_000L,
        )
        assertEquals(2, structuredSession.setThreadsAttempts)
        assertEquals(1, structuredSession.setThreadsCalls.size)
        assertArrayEquals(intArrayOf(7101, 7102), structuredSession.setThreadsCalls[0])
        assertEquals(1, structuredSession.reportedWorkDurations.size)

        // Steady-state structured reports do not re-invoke setThreads.
        structuredController.reportActualWorkDuration(
            totalDurationNanos = 8_500_000L,
            cpuDurationNanos = 8_500_000L,
            gpuDurationNanos = 0L,
            workPeriodStartTimestampNanos = 2_000_000L,
        )
        assertEquals(2, structuredSession.setThreadsAttempts)
        assertEquals(1, structuredSession.setThreadsCalls.size)
    }

    @Test
    fun `persistent setThreads failure caps per-frame retries during reportActualWorkDuration`() {
        val brokenSession = FakeHintSession(failSetThreads = true)
        val controller = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            sessionFactory = { _, _ -> brokenSession },
            tidProvider = { 8001 },
        )
        controller.updateTargetFps(60f)
        controller.registerWorkerThread(8002)
        assertEquals(1, brokenSession.setThreadsAttempts)

        // Simulate 120 frames of persistent setThreads failure: retries must be capped.
        repeat(120) { frame ->
            controller.reportActualWorkDuration(
                totalDurationNanos = 6_000_000L,
                cpuDurationNanos = 6_000_000L,
                gpuDurationNanos = 0L,
                workPeriodStartTimestampNanos = (frame + 1) * 16_666_667L,
            )
        }
        assertEquals(
            1 + RenderPerformanceHintController.MAX_FRAME_SET_THREADS_RETRIES,
            brokenSession.setThreadsAttempts,
        )
        assertTrue(brokenSession.setThreadsCalls.isEmpty())
        assertEquals(120, brokenSession.reportedWorkDurations.size)

        // Explicit updateTargetFps can still recover if the OEM session becomes healthy later.
        brokenSession.failSetThreads = false
        controller.updateTargetFps(30f)
        assertEquals(1, brokenSession.setThreadsCalls.size)
        assertArrayEquals(intArrayOf(8001, 8002), brokenSession.setThreadsCalls[0])
    }

    @Test
    fun `API 35+ setPreferPowerEfficiency deduplicates transitions and caches pre-session flag`() {
        // 1. Active session deduplicates unchanged values and toggles cleanly.
        val activeSession = FakeHintSession()
        val activeController = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            sessionFactory = { _, _ -> activeSession },
            tidProvider = { 5001 },
        )
        activeController.updateTargetFps(60f)
        assertTrue("New session starts with default false without redundant binder call", activeSession.preferPowerEfficiencyCalls.isEmpty())

        activeController.setPreferPowerEfficiency(false)
        assertTrue("Redundant false must be skipped", activeSession.preferPowerEfficiencyCalls.isEmpty())

        activeController.setPreferPowerEfficiency(true)
        activeController.setPreferPowerEfficiency(true)
        assertEquals(listOf(true), activeSession.preferPowerEfficiencyCalls)

        activeController.setPreferPowerEfficiency(false)
        activeController.setPreferPowerEfficiency(false)
        assertEquals(listOf(true, false), activeSession.preferPowerEfficiencyCalls)

        activeController.close()
        activeController.setPreferPowerEfficiency(true)
        assertEquals("Closed controller must ignore setPreferPowerEfficiency", listOf(true, false), activeSession.preferPowerEfficiencyCalls)

        // 2. Pre-session caching applies desired true flag immediately when session is first created.
        val cachedSession = FakeHintSession()
        val cachedController = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            sessionFactory = { _, _ -> cachedSession },
            tidProvider = { 5002 },
        )
        cachedController.setPreferPowerEfficiency(true)
        assertTrue(cachedSession.preferPowerEfficiencyCalls.isEmpty())

        cachedController.updateTargetFps(30f)
        assertEquals(listOf(true), cachedSession.preferPowerEfficiencyCalls)

        cachedController.setPreferPowerEfficiency(true)
        assertEquals("Already-applied cached flag must be deduplicated", listOf(true), cachedSession.preferPowerEfficiencyCalls)

        cachedController.setPreferPowerEfficiency(false)
        assertEquals(listOf(true, false), cachedSession.preferPowerEfficiencyCalls)
        cachedController.close()
    }

    @Test
    fun `setPreferPowerEfficiency retries after transient platform failure on API 35+`() {
        val flakySession = FakeHintSession(failSetPreferPowerEfficiency = true)
        val controller = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            sessionFactory = { _, _ -> flakySession },
            tidProvider = { 5101 },
        )
        controller.setPreferPowerEfficiency(true)
        controller.updateTargetFps(30f)
        assertTrue(controller.isActive)
        assertTrue("Failed initial apply must not record success", flakySession.preferPowerEfficiencyCalls.isEmpty())

        // Once platform recovers, repeating setPreferPowerEfficiency(true) succeeds.
        flakySession.failSetPreferPowerEfficiency = false
        controller.setPreferPowerEfficiency(true)
        assertEquals(listOf(true), flakySession.preferPowerEfficiencyCalls)
        controller.close()
    }

    @Test
    fun `setPreferPowerEfficiency is a strict no-op on API 34 and below`() {
        for (api in 26..Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fakeSession = FakeHintSession()
            val controller = RenderPerformanceHintController(
                sdkInt = api,
                sessionFactory = { _, _ -> fakeSession },
                tidProvider = { 5200 + api },
            )
            controller.setPreferPowerEfficiency(true)
            controller.updateTargetFps(60f)
            controller.setPreferPowerEfficiency(true)
            controller.setPreferPowerEfficiency(false)
            assertTrue(
                "API $api must never invoke setPreferPowerEfficiency",
                fakeSession.preferPowerEfficiencyCalls.isEmpty(),
            )
            controller.close()
        }
    }
}
