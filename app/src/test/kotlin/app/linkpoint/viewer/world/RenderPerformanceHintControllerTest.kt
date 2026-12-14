package app.linkpoint.viewer.world

import android.os.Build
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderPerformanceHintControllerTest {

    private class FakeHintSession(
        var failReport: Boolean = false,
        var failUpdate: Boolean = false,
        var failClose: Boolean = false,
    ) : PerformanceHintSessionAdapter {
        val reportedDurations = mutableListOf<Long>()
        val updatedTargets = mutableListOf<Long>()
        var closeCount = 0

        override fun reportActualWorkDuration(actualDurationNanos: Long) {
            if (failReport) throw IllegalStateException("report failed")
            reportedDurations += actualDurationNanos
        }

        override fun updateTargetWorkDuration(targetDurationNanos: Long) {
            if (failUpdate) throw IllegalStateException("update failed")
            updatedTargets += targetDurationNanos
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
            controller.updateTargetFps(60f)
            controller.reportActualWorkDuration(12_000_000L, targetFps = 60f)
            controller.updateTargetFps(30f)
            controller.close()
            assertFalse(controller.isActive)
        }
        assertEquals(0, createCalls)
    }

    @Test
    fun `swallows platform exceptions from session factory, report, update, and close`() {
        val throwingSession = FakeHintSession(failReport = true, failUpdate = true, failClose = true)
        val controller = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.S,
            sessionFactory = { _, _ -> throwingSession },
            tidProvider = { 777 },
        )

        controller.updateTargetFps(60f)
        assertTrue(controller.isActive)
        controller.reportActualWorkDuration(8_000_000L)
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
        nullController.reportActualWorkDuration(8_000_000L)
        nullController.close()
        assertFalse(nullController.isActive)
    }
}
