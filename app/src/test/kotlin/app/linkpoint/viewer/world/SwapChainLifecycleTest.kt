package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit tests for Issue #36 (`WorldRenderer.surfaceDestroyed` -> `Engine.destroySwapChain` ANR):
 * verifies bounded-flush teardown, deferred SwapChain reclamation on stalled backends, FIFO
 * ordering across rapid surface recreations, headless warmup lifecycle, final teardown, and
 * `WorldRenderer` wiring invariants.
 */
class SwapChainLifecycleTest {

    private data class FakeSwapChain(val id: String)

    private fun readWorldFile(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world/$name"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$name not found; tried: ${candidates.joinToString()}")
        return file.readText()
    }

    @Test
    fun `surfaceDestroyed destroys SwapChain synchronously when flushAndWait succeeds within budget`() {
        val flushTimeouts = mutableListOf<Long>()
        val destroyed = mutableListOf<FakeSwapChain>()
        var scheduledCount = 0

        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { timeoutNs ->
                flushTimeouts += timeoutNs
                true
            },
            destroySwapChain = { destroyed += it },
            scheduleDeferredDrain = { scheduledCount++ },
        )

        val sc = coordinator.onSurfaceCreated { FakeSwapChain("win-1") }
        assertSame(sc, coordinator.windowSwapChain)

        val destroyedSync = coordinator.onSurfaceDestroyed()
        assertTrue("Normal surfaceDestroyed should destroy SwapChain synchronously", destroyedSync)
        assertNull("windowSwapChain must be cleared immediately", coordinator.windowSwapChain)
        assertEquals(listOf(sc), destroyed)
        assertEquals(listOf(SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS), flushTimeouts)
        assertEquals(0, coordinator.pendingDestroyCount)
        assertEquals(0, scheduledCount)
    }

    @Test
    fun `surfaceDestroyed defers destruction instead of blocking into ANR when backend is stalled`() {
        var backendDrained = false
        val destroyed = mutableListOf<FakeSwapChain>()
        val scheduledDelays = mutableListOf<Long>()
        var cancelCalls = 0

        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { backendDrained },
            destroySwapChain = { destroyed += it },
            scheduleDeferredDrain = { scheduledDelays += it },
            cancelDeferredDrain = { cancelCalls++ },
        )

        val sc = coordinator.onSurfaceCreated { FakeSwapChain("win-stalled") }
        val destroyedSync = coordinator.onSurfaceDestroyed()

        assertFalse("Stalled backend must defer SwapChain destruction rather than block indefinitely", destroyedSync)
        assertNull("windowSwapChain must be cleared immediately so no future beginFrame targets it", coordinator.windowSwapChain)
        assertTrue("destroySwapChain must not be called while backend is stalled", destroyed.isEmpty())
        assertEquals(1, coordinator.pendingDestroyCount)
        assertEquals(listOf(SwapChainLifecycleCoordinator.DEFAULT_RETRY_DELAY_MS), scheduledDelays)

        // First retry while still stalled: re-schedules without destroying.
        assertEquals(0, coordinator.drainPending())
        assertTrue(destroyed.isEmpty())
        assertEquals(1, coordinator.pendingDestroyCount)
        assertEquals(2, scheduledDelays.size)

        // Backend finishes draining: deferred SwapChain is reclaimed immediately.
        backendDrained = true
        assertEquals(1, coordinator.drainPending())
        assertEquals(listOf(sc), destroyed)
        assertEquals(0, coordinator.pendingDestroyCount)
        assertFalse(coordinator.hasPendingDestroy)
        assertEquals(1, cancelCalls)
    }

    @Test
    fun `rapid surfaceDestroyed and surfaceCreated while stalled preserves FIFO order without leaking`() {
        var backendDrained = false
        val destroyed = mutableListOf<FakeSwapChain>()
        val scheduledDelays = mutableListOf<Long>()

        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { backendDrained },
            destroySwapChain = { destroyed += it },
            scheduleDeferredDrain = { scheduledDelays += it },
        )

        val sc1 = coordinator.onSurfaceCreated { FakeSwapChain("win-1") }
        assertFalse(coordinator.onSurfaceDestroyed())
        assertEquals(1, coordinator.pendingDestroyCount)

        // User switches back to World tab before backend finished draining sc1.
        val sc2 = coordinator.onSurfaceCreated { FakeSwapChain("win-2") }
        assertSame(sc2, coordinator.windowSwapChain)
        assertEquals(1, coordinator.pendingDestroyCount)

        // User switches away again before backend drains: sc2 queues behind sc1 in FIFO order.
        assertFalse(coordinator.onSurfaceDestroyed())
        assertNull(coordinator.windowSwapChain)
        assertEquals(2, coordinator.pendingDestroyCount)
        assertTrue(destroyed.isEmpty())

        // Once backend drains, both are reclaimed in FIFO order.
        backendDrained = true
        assertEquals(2, coordinator.drainPending())
        assertEquals(listOf(sc1, sc2), destroyed)
        assertEquals(0, coordinator.pendingDestroyCount)
    }

    @Test
    fun `duplicate surfaceCreated without surfaceDestroyed retires previous window SwapChain`() {
        val destroyed = mutableListOf<FakeSwapChain>()
        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { true },
            destroySwapChain = { destroyed += it },
        )

        val sc1 = coordinator.onSurfaceCreated { FakeSwapChain("win-1") }
        val sc2 = coordinator.onSurfaceCreated { FakeSwapChain("win-2") }

        assertSame(sc2, coordinator.windowSwapChain)
        assertEquals(listOf(sc1), destroyed)
    }

    @Test
    fun `headless SwapChain is created lazily only when window SwapChain is absent and retired safely`() {
        var backendDrained = true
        val destroyed = mutableListOf<FakeSwapChain>()
        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { backendDrained },
            destroySwapChain = { destroyed += it },
        )

        val win1 = coordinator.onSurfaceCreated { FakeSwapChain("win-1") }
        assertNull("Headless SwapChain must not be created while window SwapChain is active",
            coordinator.ensureHeadlessSwapChain { FakeSwapChain("headless-should-not-exist") })

        assertTrue(coordinator.onSurfaceDestroyed())
        assertEquals(listOf(win1), destroyed)
        assertNull(coordinator.headlessSwapChain)

        val headless = coordinator.ensureHeadlessSwapChain { FakeSwapChain("headless-1") }
        assertEquals(FakeSwapChain("headless-1"), headless)
        assertSame(headless, coordinator.headlessSwapChain)

        // Returning to World tab when backend is temporarily busy defers headless destruction
        // instead of stalling surfaceCreated.
        backendDrained = false
        val win2 = coordinator.onSurfaceCreated { FakeSwapChain("win-2") }
        assertSame(win2, coordinator.windowSwapChain)
        assertNull(coordinator.headlessSwapChain)
        assertEquals(1, coordinator.pendingDestroyCount)

        backendDrained = true
        assertEquals(1, coordinator.drainPending())
        assertEquals(listOf(win1, headless), destroyed)
    }

    @Test
    fun `destroyAll cancels scheduled drains and destroys active headless, window, and pending SwapChains`() {
        var cancelCalls = 0
        val destroyed = mutableListOf<FakeSwapChain>()
        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { false },
            destroySwapChain = { destroyed += it },
            cancelDeferredDrain = { cancelCalls++ },
        )

        val sc1 = coordinator.onSurfaceCreated { FakeSwapChain("win-pending") }
        assertFalse(coordinator.onSurfaceDestroyed())
        val headless = coordinator.ensureHeadlessSwapChain { FakeSwapChain("headless-live") }!!
        val sc2 = coordinator.onSurfaceCreated { FakeSwapChain("win-live") }
        // headless was moved to pendingDestroy when sc2 was created while stalled.
        assertEquals(2, coordinator.pendingDestroyCount)

        coordinator.destroyAll()

        assertEquals(1, cancelCalls)
        assertNull(coordinator.windowSwapChain)
        assertNull(coordinator.headlessSwapChain)
        assertEquals(0, coordinator.pendingDestroyCount)
        assertEquals(setOf(sc1, headless, sc2), destroyed.toSet())
        assertEquals(3, destroyed.size)
    }

    @Test
    fun `default surfaceDestroyed flush timeout stays well below Android 5s input ANR threshold`() {
        assertTrue(
            "surfaceDestroyed flush budget must be positive",
            SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS > 0L,
        )
        assertTrue(
            "surfaceDestroyed flush budget must stay strictly below 2.5s (half of 5s ANR limit)",
            SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS <= 2_500_000_000L,
        )
    }

    @Test
    fun `worldRenderer routes surface teardown through SwapChainLifecycleCoordinator and gates update on beginFrame`() {
        val src = readWorldFile("WorldRenderer.kt")

        val destroyedStart = src.indexOf("override fun surfaceDestroyed(")
        val doFrameStart = src.indexOf("override fun doFrame(")
        assertTrue("surfaceDestroyed and doFrame located", destroyedStart in 0 until doFrameStart)
        val surfaceDestroyedBody = src.substring(destroyedStart, doFrameStart)

        assertTrue(
            "surfaceDestroyed delegates to swapChainCoordinator.onSurfaceDestroyed()",
            surfaceDestroyedBody.contains("swapChainCoordinator.onSurfaceDestroyed()"),
        )
        assertFalse(
            "surfaceDestroyed must not call unbounded engine.destroySwapChain directly",
            surfaceDestroyedBody.contains("engine.destroySwapChain("),
        )
        assertFalse(
            "surfaceDestroyed must not eagerly create headless SwapChain during teardown",
            surfaceDestroyedBody.contains("engine.createSwapChain("),
        )

        val doFrameEnd = src.indexOf("// ---- per-frame update", startIndex = doFrameStart)
        assertTrue("doFrame body located", doFrameEnd > doFrameStart)
        val doFrameBody = src.substring(doFrameStart, doFrameEnd)

        val windowBeginIdx = doFrameBody.indexOf("if (renderer.beginFrame(sc, frameTimeNanos))")
        val windowUpdateIdx = doFrameBody.indexOf("update(dt, frameTimeNanos)", startIndex = windowBeginIdx)
        val finallyEndIdx = doFrameBody.indexOf("renderer.endFrame()", startIndex = windowUpdateIdx)
        assertTrue(
            "Windowed doFrame must gate update() inside renderer.beginFrame(sc, ...) and balance with endFrame()",
            windowBeginIdx >= 0 && windowUpdateIdx > windowBeginIdx && finallyEndIdx > windowUpdateIdx,
        )
        assertTrue(
            "doFrame reports GPU backpressure when beginFrame returns false",
            doFrameBody.contains("vsyncController.recordFrameHealth(true)"),
        )

        val destroyStart = src.indexOf("override fun destroy()")
        assertTrue("destroy() located", destroyStart >= 0)
        val destroyBody = src.substring(destroyStart)
        assertTrue(
            "destroy() detaches SurfaceHolder.Callback from attachedSurface",
            destroyBody.contains("attachedSurface?.holder?.removeCallback(this)"),
        )
        assertTrue(
            "destroy() tears down all SwapChains via swapChainCoordinator.destroyAll()",
            destroyBody.contains("swapChainCoordinator.destroyAll()"),
        )
    }
}
