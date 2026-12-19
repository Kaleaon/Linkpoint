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
        var failClose: Boolean = false,
    ) : PerformanceHintSessionAdapter {
        val reportedDurations = mutableListOf<Long>()
        val reportedWorkDurations = mutableListOf<RecordedWorkDuration>()
        val updatedTargets = mutableListOf<Long>()
        val setThreadsCalls = mutableListOf<IntArray>()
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
            if (failSetThreads) throw IllegalStateException("setThreads failed")
            setThreadsCalls += tids.copyOf()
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
}
