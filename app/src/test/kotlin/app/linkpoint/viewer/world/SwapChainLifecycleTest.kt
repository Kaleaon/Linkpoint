package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    fun `surfaceDestroyed destroys SwapChain synchronously and flushes before and after destroySwapChain`() {
        val events = mutableListOf<String>()
        val flushTimeouts = mutableListOf<Long>()
        val destroyed = mutableListOf<FakeSwapChain>()
        var scheduledCount = 0

        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { timeoutNs ->
                events += "flush:$timeoutNs"
                flushTimeouts += timeoutNs
                true
            },
            destroySwapChain = {
                events += "destroy:${it.id}"
                destroyed += it
            },
            scheduleDeferredDrain = { scheduledCount++ },
        )

        val sc = coordinator.onSurfaceCreated { FakeSwapChain("win-1") }
        assertSame(sc, coordinator.windowSwapChain)

        val destroyedSync = coordinator.onSurfaceDestroyed()
        assertTrue("Normal surfaceDestroyed should destroy SwapChain synchronously", destroyedSync)
        assertNull("windowSwapChain must be cleared immediately", coordinator.windowSwapChain)
        assertEquals(listOf(sc), destroyed)
        val expectedTimeout = SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS
        assertEquals(listOf(expectedTimeout, expectedTimeout), flushTimeouts)
        assertEquals(
            listOf("flush:$expectedTimeout", "destroy:win-1", "flush:$expectedTimeout"),
            events,
        )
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
        assertNull(
            "Headless SwapChain must not be created while window SwapChain is active",
            coordinator.ensureHeadlessSwapChain { FakeSwapChain("headless-should-not-exist") },
        )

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
    fun `drainPending flushes after destroying queued SwapChains`() {
        var backendDrained = false
        val events = mutableListOf<String>()

        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { timeoutNs ->
                events += "flush:$timeoutNs"
                backendDrained
            },
            destroySwapChain = { events += "destroy:${it.id}" },
        )

        coordinator.onSurfaceCreated { FakeSwapChain("win-queued") }
        assertFalse(coordinator.onSurfaceDestroyed())
        events.clear()

        backendDrained = true
        val probeTimeout = SwapChainLifecycleCoordinator.DEFAULT_PROBE_FLUSH_TIMEOUT_NS
        assertEquals(1, coordinator.drainPending())
        assertEquals(
            listOf("flush:$probeTimeout", "destroy:win-queued", "flush:$probeTimeout"),
            events,
        )
    }

    @Test
    fun `default surfaceDestroyed flush timeout stays well below Android 5s input ANR threshold`() {
        assertTrue(
            "surfaceDestroyed flush budget must be positive",
            SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS > 0L,
        )
        assertTrue(
            "combined pre+post surfaceDestroyed flush budget must stay strictly below 2.5s (half of 5s ANR limit)",
            SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS * 2L <= 2_500_000_000L,
        )
    }

    @Test
    fun `worldRenderer guards attach teardown, surfaceChanged dimensions, and windowed doFrame surface readiness`() {
        val src = readWorldFile("WorldRenderer.kt")

        val attachStart = src.indexOf("override fun attach(")
        val attachEnd = src.indexOf("private fun dispatchViewportTap(", startIndex = attachStart)
        assertTrue("attach() located", attachStart in 0 until attachEnd)
        val attachBody = src.substring(attachStart, attachEnd)
        assertTrue(
            "attach() delegates surface replacement and callback deduplication to SurfaceCallbackPolicy.attach",
            attachBody.contains("SurfaceCallbackPolicy.attach("),
        )
        assertTrue(
            "attach() resets surfaceFrameRateApplier when detaching previous surface",
            attachBody.contains("surfaceFrameRateApplier.reset()"),
        )
        assertTrue(
            "attach() tears down previous surface SwapChain via swapChainCoordinator.onSurfaceDestroyed()",
            attachBody.contains("swapChainCoordinator.onSurfaceDestroyed()"),
        )
        assertTrue(
            "attach() resets viewport dimensions when detaching previous surface",
            attachBody.contains("viewportWidth = 0") && attachBody.contains("viewportHeight = 0"),
        )

        val changedStart = src.indexOf("override fun surfaceChanged(")
        val destroyedStart = src.indexOf("override fun surfaceDestroyed(")
        assertTrue("surfaceChanged() located", changedStart in 0 until destroyedStart)
        val changedBody = src.substring(changedStart, destroyedStart)
        val nonPositiveGuardAt = changedBody.indexOf("if (width <= 0 || height <= 0)")
        val viewportAssignAt = changedBody.indexOf("view.viewport = Viewport(0, 0, width, height)")
        assertTrue(
            "surfaceChanged guards non-positive dimensions before configuring Filament viewport",
            nonPositiveGuardAt in 0 until viewportAssignAt,
        )
        val nonPositiveGuardBody = changedBody.substring(nonPositiveGuardAt, viewportAssignAt)
        assertTrue(
            "surfaceChanged clears viewportWidth and viewportHeight when dimensions are non-positive",
            nonPositiveGuardBody.contains("viewportWidth = 0") &&
                nonPositiveGuardBody.contains("viewportHeight = 0"),
        )

        val doFrameStart = src.indexOf("override fun doFrame(")
        val doFrameEnd = src.indexOf("// ---- per-frame update", startIndex = doFrameStart)
        assertTrue("doFrame() located", doFrameStart in 0 until doFrameEnd)
        val doFrameBody = src.substring(doFrameStart, doFrameEnd)
        val visibilityCheckAt = doFrameBody.indexOf("it.isVisible")
        val validCheckAt = doFrameBody.indexOf("it.holder.surface?.isValid == true")
        val viewportCheckAt = doFrameBody.indexOf("viewportWidth <= 0 || viewportHeight <= 0")
        val beginFrameAt = doFrameBody.indexOf("if (renderer.beginFrame(sc, frameTimeNanos))")
        assertTrue(
            "doFrame checks attachedSurface visibility before renderer.beginFrame(sc, ...)",
            visibilityCheckAt in 0 until beginFrameAt,
        )
        assertTrue(
            "doFrame checks attachedSurface.holder.surface?.isValid before renderer.beginFrame(sc, ...)",
            validCheckAt in 0 until beginFrameAt,
        )
        assertTrue(
            "doFrame checks positive viewportWidth/viewportHeight before renderer.beginFrame(sc, ...)",
            viewportCheckAt in 0 until beginFrameAt,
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
            doFrameBody.contains("framePacing.recordSkippedFrame("),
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

    @Test
    fun `stale surfaceCreated, surfaceChanged, and surfaceDestroyed from replaced holder leave active SwapChain and viewport intact`() {
        class FakeHolder(val name: String) {
            var callbackCount: Int = 0
        }
        class FakeSurfaceView(val holder: FakeHolder)

        val destroyedSwapChains = mutableListOf<FakeSwapChain>()
        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { true },
            destroySwapChain = { destroyedSwapChains += it },
        )

        var attachedSurface: FakeSurfaceView? = null
        var destroyed = false
        var viewportWidth = 0
        var viewportHeight = 0
        var swapChainSeq = 0

        fun attach(sv: FakeSurfaceView) {
            SurfaceCallbackPolicy.attach(
                previousSurface = attachedSurface,
                newSurface = sv,
                holderOf = { it.holder },
                removeCallback = { h -> if (h.callbackCount > 0) h.callbackCount-- },
                addCallback = { h -> h.callbackCount++ },
                onReplaceSurface = {
                    val _ = coordinator.onSurfaceDestroyed()
                    viewportWidth = 0
                    viewportHeight = 0
                },
                onAttachSurface = { next -> attachedSurface = next },
            )
        }

        fun surfaceCreated(holder: FakeHolder) {
            if (!SurfaceCallbackPolicy.shouldHandleCallback(destroyed, holder, attachedSurface?.holder)) return
            val _ = coordinator.onSurfaceCreated { FakeSwapChain("${holder.name}-${++swapChainSeq}") }
        }

        fun surfaceChanged(holder: FakeHolder, width: Int, height: Int) {
            if (!SurfaceCallbackPolicy.shouldHandleCallback(destroyed, holder, attachedSurface?.holder)) return
            if (width <= 0 || height <= 0) {
                viewportWidth = 0
                viewportHeight = 0
                return
            }
            viewportWidth = width
            viewportHeight = height
        }

        fun surfaceDestroyed(holder: FakeHolder) {
            if (!SurfaceCallbackPolicy.shouldHandleCallback(destroyed, holder, attachedSurface?.holder)) return
            val _ = coordinator.onSurfaceDestroyed()
        }

        val holderA = FakeHolder("A")
        val holderB = FakeHolder("B")
        val viewA = FakeSurfaceView(holderA)
        val viewB = FakeSurfaceView(holderB)

        attach(viewA)
        surfaceCreated(holderA)
        surfaceChanged(holderA, 1080, 1920)
        val scA = coordinator.windowSwapChain!!
        assertEquals(1, holderA.callbackCount)
        assertEquals(1080, viewportWidth)
        assertEquals(1920, viewportHeight)

        // Repeated attach with the same view must not tear down the active SwapChain or duplicate callbacks.
        attach(viewA)
        assertSame(scA, coordinator.windowSwapChain)
        assertEquals(1, holderA.callbackCount)
        assertTrue(destroyedSwapChains.isEmpty())
        assertEquals(1080, viewportWidth)
        assertEquals(1920, viewportHeight)

        // Compose replaces viewA with viewB: old callback is removed and old SwapChain is torn down.
        attach(viewB)
        assertEquals(0, holderA.callbackCount)
        assertEquals(1, holderB.callbackCount)
        assertNull(coordinator.windowSwapChain)
        assertEquals(listOf(scA), destroyedSwapChains)
        assertEquals(0, viewportWidth)
        assertEquals(0, viewportHeight)

        // Active holderB creates and sizes its SwapChain.
        surfaceCreated(holderB)
        surfaceChanged(holderB, 1440, 2560)
        val scB = coordinator.windowSwapChain!!
        assertEquals("B-2", scB.id)
        assertEquals(1440, viewportWidth)
        assertEquals(2560, viewportHeight)

        // Stale surfaceCreated, surfaceChanged, and surfaceDestroyed from holderA are all ignored.
        surfaceCreated(holderA)
        assertSame(scB, coordinator.windowSwapChain)
        assertEquals(listOf(scA), destroyedSwapChains)

        surfaceChanged(holderA, 640, 480)
        assertEquals(1440, viewportWidth)
        assertEquals(2560, viewportHeight)

        surfaceDestroyed(holderA)
        assertSame(scB, coordinator.windowSwapChain)
        assertEquals(listOf(scA), destroyedSwapChains)

        // After destroy() clears attachedSurface and marks destroyed=true, callbacks from holderB are ignored.
        destroyed = true
        attachedSurface = null
        surfaceCreated(holderB)
        surfaceChanged(holderB, 800, 600)
        surfaceDestroyed(holderB)
        assertSame(scB, coordinator.windowSwapChain)
        assertEquals(1440, viewportWidth)
        assertEquals(2560, viewportHeight)
        assertEquals(listOf(scA), destroyedSwapChains)
    }

    @Test
    fun `externalSwapChain creation, synchronous teardown, and bounded pre-post flush`() {
        val events = mutableListOf<String>()
        val destroyed = mutableListOf<FakeSwapChain>()
        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { timeoutNs ->
                events += "flush:$timeoutNs"
                true
            },
            destroySwapChain = {
                events += "destroy:${it.id}"
                destroyed += it
            },
        )

        val win = coordinator.onSurfaceCreated { FakeSwapChain("win-1") }
        val ext = coordinator.onExternalSurfaceCreated { FakeSwapChain("ext-1") }
        assertSame(win, coordinator.windowSwapChain)
        assertSame(ext, coordinator.externalSwapChain)

        val destroyedSync = coordinator.onExternalSurfaceDestroyed()
        assertTrue("Normal external surface teardown should complete synchronously", destroyedSync)
        assertNull("externalSwapChain must be cleared immediately", coordinator.externalSwapChain)
        assertSame("Primary windowSwapChain must remain untouched", win, coordinator.windowSwapChain)
        assertEquals(listOf(ext), destroyed)
        val expectedTimeout = SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS
        assertEquals(
            listOf("flush:$expectedTimeout", "destroy:ext-1", "flush:$expectedTimeout"),
            events,
        )
    }

    @Test
    fun `externalSwapChain defers teardown on stalled backend and suppresses headless warmup while active`() {
        var backendDrained = false
        val destroyed = mutableListOf<FakeSwapChain>()
        val scheduledDelays = mutableListOf<Long>()

        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { backendDrained },
            destroySwapChain = { destroyed += it },
            scheduleDeferredDrain = { scheduledDelays += it },
        )

        val ext1 = coordinator.onExternalSurfaceCreated { FakeSwapChain("ext-stalled") }
        assertNull(
            "Headless SwapChain must not be created while externalSwapChain is active",
            coordinator.ensureHeadlessSwapChain { FakeSwapChain("headless-should-not-exist") },
        )

        assertFalse("Stalled backend must defer externalSwapChain destruction", coordinator.onExternalSurfaceDestroyed())
        assertNull(coordinator.externalSwapChain)
        assertEquals(1, coordinator.pendingDestroyCount)
        assertEquals(listOf(SwapChainLifecycleCoordinator.DEFAULT_RETRY_DELAY_MS), scheduledDelays)
        assertTrue(destroyed.isEmpty())

        // Reconnect external display before backend finishes draining ext1, then destroyAll().
        val ext2 = coordinator.onExternalSurfaceCreated { FakeSwapChain("ext-live") }
        assertSame(ext2, coordinator.externalSwapChain)
        assertEquals(1, coordinator.pendingDestroyCount)

        backendDrained = true
        assertEquals(1, coordinator.drainPending())
        assertEquals(listOf(ext1), destroyed)
        assertSame(ext2, coordinator.externalSwapChain)

        coordinator.destroyAll()
        assertNull(coordinator.externalSwapChain)
        assertEquals(listOf(ext1, ext2), destroyed)
    }

    @Test
    fun `destroying non-matching SwapChain preserves firstFrameCallbackSwapChain`() {
        val events = mutableListOf<String>()
        val tracker = FirstFrameSwapChainCallbackTracker<FakeSwapChain>(
            attachCallback = { events += "attach:${it.id}" },
            detachCallback = { events += "detach:${it.id}" },
            cancelPendingRunnable = { events += "cancel" },
        )
        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { true },
            destroySwapChain = { sc ->
                val _ = tracker.clearIfMatches(sc)
                events += "destroy:${sc.id}"
            },
        )

        val win = coordinator.onSurfaceCreated { FakeSwapChain("win-1") }
        val ext = coordinator.onExternalSurfaceCreated { FakeSwapChain("ext-1") }
        tracker.attachIfNeeded(win)
        assertSame(win, tracker.activeSwapChain)
        events.clear()

        // Destroying the external SwapChain must NOT clear the callback registered on primary window SwapChain.
        assertTrue(coordinator.onExternalSurfaceDestroyed())
        assertSame("Primary window first-frame callback must stay intact", win, tracker.activeSwapChain)
        assertEquals(listOf("destroy:ext-1"), events)

        // Conversely, registering callback on external SwapChain and destroying primary window preserves external callback.
        val ext2 = coordinator.onExternalSurfaceCreated { FakeSwapChain("ext-2") }
        tracker.attachIfNeeded(ext2)
        assertSame(ext2, tracker.activeSwapChain)
        events.clear()

        assertTrue(coordinator.onSurfaceDestroyed())
        assertSame("External first-frame callback must stay intact when primary is destroyed", ext2, tracker.activeSwapChain)
        assertEquals(listOf("destroy:win-1"), events)
    }

    @Test
    fun `destroying matching SwapChain clears first-frame callback before native destruction on every retirement path`() {
        var backendDrained = true
        val events = mutableListOf<String>()
        val tracker = FirstFrameSwapChainCallbackTracker<FakeSwapChain>(
            attachCallback = { events += "attach:${it.id}" },
            detachCallback = { events += "detach:${it.id}" },
            cancelPendingRunnable = { events += "cancel" },
        )
        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { backendDrained },
            destroySwapChain = { sc ->
                val _ = tracker.clearIfMatches(sc)
                events += "destroy:${sc.id}"
            },
        )

        // 1. Synchronous primary teardown (surfaceDestroyed / attach onReplaceSurface)
        val win1 = coordinator.onSurfaceCreated { FakeSwapChain("win-1") }
        tracker.attachIfNeeded(win1)
        events.clear()
        assertTrue(coordinator.onSurfaceDestroyed())
        assertNull(tracker.activeSwapChain)
        assertEquals(listOf("cancel", "detach:win-1", "destroy:win-1"), events)

        // 2. Synchronous external teardown (detachExternalDisplay / externalSurfaceCallback.surfaceDestroyed)
        val ext1 = coordinator.onExternalSurfaceCreated { FakeSwapChain("ext-1") }
        tracker.attachIfNeeded(ext1)
        events.clear()
        assertTrue(coordinator.onExternalSurfaceDestroyed())
        assertNull(tracker.activeSwapChain)
        assertEquals(listOf("cancel", "detach:ext-1", "destroy:ext-1"), events)

        // 3. Replacement on external surfaceCreated / attachExternalDisplay
        val ext2 = coordinator.onExternalSurfaceCreated { FakeSwapChain("ext-2") }
        tracker.attachIfNeeded(ext2)
        events.clear()
        val ext3 = coordinator.onExternalSurfaceCreated { FakeSwapChain("ext-3") }
        assertNull(tracker.activeSwapChain)
        assertEquals(listOf("cancel", "detach:ext-2", "destroy:ext-2"), events)

        // 4. Deferred teardown via drainPending when backend is stalled
        tracker.attachIfNeeded(ext3)
        backendDrained = false
        events.clear()
        assertFalse(coordinator.onExternalSurfaceDestroyed())
        assertSame("Callback remains attached until native SwapChain is actually destroyed", ext3, tracker.activeSwapChain)
        assertTrue(events.isEmpty())

        backendDrained = true
        assertEquals(1, coordinator.drainPending())
        assertNull(tracker.activeSwapChain)
        assertEquals(listOf("cancel", "detach:ext-3", "destroy:ext-3"), events)

        // 5. Final teardown via destroyAll()
        val win2 = coordinator.onSurfaceCreated { FakeSwapChain("win-2") }
        tracker.attachIfNeeded(win2)
        events.clear()
        coordinator.destroyAll()
        assertNull(tracker.activeSwapChain)
        assertEquals(listOf("cancel", "detach:win-2", "destroy:win-2"), events)
    }

    @Test
    fun `shouldRunHeadlessBackgroundWarmup suppresses pbuffer creation while a visible surface is attached`() {
        assertFalse(
            "Visible attached surface awaiting surfaceCreated must not spin up a headless SwapChain",
            shouldRunHeadlessBackgroundWarmup(
                backgroundWarmupEnabled = true,
                effectiveBatterySaver = false,
                hasVisibleAttachedSurface = true,
            ),
        )
        assertTrue(
            "Background warmup should run when enabled, not in battery saver, and no visible surface is attached",
            shouldRunHeadlessBackgroundWarmup(
                backgroundWarmupEnabled = true,
                effectiveBatterySaver = false,
                hasVisibleAttachedSurface = false,
            ),
        )
        assertFalse(
            "Background warmup must stay disabled when backgroundWarmupEnabled is false",
            shouldRunHeadlessBackgroundWarmup(
                backgroundWarmupEnabled = false,
                effectiveBatterySaver = false,
                hasVisibleAttachedSurface = false,
            ),
        )
        assertFalse(
            "Background warmup must stay disabled under battery saver",
            shouldRunHeadlessBackgroundWarmup(
                backgroundWarmupEnabled = true,
                effectiveBatterySaver = true,
                hasVisibleAttachedSurface = false,
            ),
        )
    }

    @Test
    fun `hasAnySwapChain reflects active window, external, headless, and pending-destroy SwapChains`() {
        var backendDrained = true
        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { backendDrained },
            destroySwapChain = {},
        )

        assertFalse("Fresh coordinator should report no SwapChains", coordinator.hasAnySwapChain)

        val _ = coordinator.onSurfaceCreated { FakeSwapChain("win-1") }
        assertTrue("Active window SwapChain must set hasAnySwapChain", coordinator.hasAnySwapChain)

        assertTrue(coordinator.onSurfaceDestroyed())
        assertFalse("Synchronous teardown should clear hasAnySwapChain", coordinator.hasAnySwapChain)

        val _ = coordinator.ensureHeadlessSwapChain { FakeSwapChain("headless-1") }
        assertTrue("Active headless SwapChain must set hasAnySwapChain", coordinator.hasAnySwapChain)

        backendDrained = false
        assertFalse(coordinator.retireHeadlessSwapChain())
        assertTrue("Deferred pending-destroy SwapChain must keep hasAnySwapChain true", coordinator.hasAnySwapChain)

        coordinator.destroyAll()
        assertFalse("destroyAll must clear hasAnySwapChain", coordinator.hasAnySwapChain)
    }

    @Test
    fun `abandonAll cancels scheduled drains and clears SwapChains without calling destroySwapChain`() {
        var cancelCalls = 0
        val destroyed = mutableListOf<FakeSwapChain>()
        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { false },
            destroySwapChain = { destroyed += it },
            cancelDeferredDrain = { cancelCalls++ },
        )

        val _ = coordinator.onSurfaceCreated { FakeSwapChain("win-pending") }
        assertFalse(coordinator.onSurfaceDestroyed())
        val _ = coordinator.onExternalSurfaceCreated { FakeSwapChain("ext-live") }
        val _ = coordinator.onSurfaceCreated { FakeSwapChain("win-live") }
        assertTrue(coordinator.hasAnySwapChain)
        assertEquals(1, coordinator.pendingDestroyCount)

        coordinator.abandonAll()

        assertEquals(1, cancelCalls)
        assertNull(coordinator.windowSwapChain)
        assertNull(coordinator.externalSwapChain)
        assertNull(coordinator.headlessSwapChain)
        assertEquals(0, coordinator.pendingDestroyCount)
        assertFalse(coordinator.hasAnySwapChain)
        assertTrue("abandonAll must never call destroySwapChain on a wedged backend", destroyed.isEmpty())
    }

    @Test
    fun `finishFilamentEngineDestroyBounded runs full synchronous teardown when backend flushes cleanly`() {
        val events = mutableListOf<String>()
        val completed = finishFilamentEngineDestroyBounded(
            initialBackendFlushed = true,
            hasAnySwapChain = true,
            flushAllTextures = { events += "flushAllTextures" },
            destroyAllSwapChains = { events += "destroyAllSwapChains" },
            abandonAllSwapChains = { events += "abandonAllSwapChains" },
            flushAfterSwapChainDestroy = {
                events += "flushAfterSwapChainDestroy"
                true
            },
            releaseScratchBuffers = { events += "releaseScratchBuffers" },
            destroyEngineAndCoreHandles = { events += "destroyEngineAndCoreHandles" },
            onAbandonStalledBackend = { stage -> events += "abandon:$stage" },
        )

        assertTrue("Healthy backend must complete full teardown", completed)
        assertEquals(
            listOf(
                "flushAllTextures",
                "destroyAllSwapChains",
                "flushAfterSwapChainDestroy",
                "releaseScratchBuffers",
                "destroyEngineAndCoreHandles",
            ),
            events,
        )
    }

    @Test
    fun `finishFilamentEngineDestroyBounded abandons SwapChains and skips blocking destroy calls on initial flush timeout`() {
        val events = mutableListOf<String>()
        val completed = finishFilamentEngineDestroyBounded(
            initialBackendFlushed = false,
            hasAnySwapChain = true,
            flushAllTextures = { events += "flushAllTextures" },
            destroyAllSwapChains = { events += "destroyAllSwapChains" },
            abandonAllSwapChains = { events += "abandonAllSwapChains" },
            flushAfterSwapChainDestroy = {
                events += "flushAfterSwapChainDestroy"
                true
            },
            releaseScratchBuffers = { events += "releaseScratchBuffers" },
            destroyEngineAndCoreHandles = { events += "destroyEngineAndCoreHandles" },
            onAbandonStalledBackend = { stage -> events += "abandon:$stage" },
        )

        assertFalse("Timed-out backend must abandon synchronous teardown instead of wedging", completed)
        assertEquals(
            listOf(
                "abandonAllSwapChains",
                "releaseScratchBuffers",
                "abandon:initial-flush-timeout",
            ),
            events,
        )
    }

    @Test
    fun `finishFilamentEngineDestroyBounded skips engine destroy when post-swapchain flush times out`() {
        val events = mutableListOf<String>()
        val completed = finishFilamentEngineDestroyBounded(
            initialBackendFlushed = true,
            hasAnySwapChain = true,
            flushAllTextures = { events += "flushAllTextures" },
            destroyAllSwapChains = { events += "destroyAllSwapChains" },
            abandonAllSwapChains = { events += "abandonAllSwapChains" },
            flushAfterSwapChainDestroy = {
                events += "flushAfterSwapChainDestroy"
                false
            },
            releaseScratchBuffers = { events += "releaseScratchBuffers" },
            destroyEngineAndCoreHandles = { events += "destroyEngineAndCoreHandles" },
            onAbandonStalledBackend = { stage -> events += "abandon:$stage" },
        )

        assertFalse("Post-swapchain flush timeout must skip blocking engine.destroy()", completed)
        assertEquals(
            listOf(
                "flushAllTextures",
                "destroyAllSwapChains",
                "flushAfterSwapChainDestroy",
                "releaseScratchBuffers",
                "abandon:swapchain-flush-timeout",
            ),
            events,
        )
    }

    @Test
    fun `software GLES defers SwapChain creation until surfaceChanged caps dimensions`() {
        assertTrue(
            "Software OpenGL ES must defer SwapChain creation until surfaceChanged checks fixed-size cap",
            shouldDeferSwapChainCreationUntilSurfaceChanged(postProcessingSupported = false),
        )
        assertFalse(
            "Hardware GPU / Vulkan keeps eager SwapChain creation in surfaceCreated",
            shouldDeferSwapChainCreationUntilSurfaceChanged(postProcessingSupported = true),
        )
        assertEquals(
            480 to 480,
            resolveSoftwareGlFixedSurfaceSize(
                width = 512,
                height = 512,
                postProcessingSupported = false,
                maxDimension = 480,
            ),
        )
        assertEquals(
            216 to 480,
            resolveSoftwareGlFixedSurfaceSize(
                width = 1080,
                height = 2400,
                postProcessingSupported = false,
                maxDimension = 480,
            ),
        )
        assertNull(
            "Already-capped software GLES surface must not re-trigger setFixedSize",
            resolveSoftwareGlFixedSurfaceSize(
                width = 480,
                height = 480,
                postProcessingSupported = false,
                maxDimension = 480,
            ),
        )
        assertNull(
            "Hardware GPU / Vulkan must keep native surface dimensions",
            resolveSoftwareGlFixedSurfaceSize(
                width = 1080,
                height = 2400,
                postProcessingSupported = true,
                maxDimension = 480,
            ),
        )
    }

    @Test
    fun `software GLES skips native SwapChain frame-completed callback and defers SwapChain until capped surfaceChanged`() {
        assertFalse(
            "Software OpenGL ES must avoid native SwapChain.setFrameCompletedCallback EGLSync waits",
            shouldUseNativeFirstFrameCallback(postProcessingSupported = false),
        )
        assertTrue(
            "Hardware GPU / Vulkan keeps native SwapChain.setFrameCompletedCallback",
            shouldUseNativeFirstFrameCallback(postProcessingSupported = true),
        )

        val events = mutableListOf<String>()
        val coordinator = SwapChainLifecycleCoordinator<FakeSwapChain>(
            flushAndWait = { true },
            destroySwapChain = { events += "destroy:${it.id}" },
        )

        fun simulateSurfaceCreated(postProcessingSupported: Boolean) {
            if (!shouldDeferSwapChainCreationUntilSurfaceChanged(postProcessingSupported)) {
                val _ = coordinator.onSurfaceCreated {
                    events += "createSwapChain"
                    FakeSwapChain("eager")
                }
            }
        }

        fun simulateSurfaceChanged(width: Int, height: Int, postProcessingSupported: Boolean) {
            val capped = resolveSoftwareGlFixedSurfaceSize(
                width = width,
                height = height,
                postProcessingSupported = postProcessingSupported,
                maxDimension = 480,
            )
            if (capped != null) {
                events += "setFixedSize:${capped.first}x${capped.second}"
                return
            }
            if (coordinator.windowSwapChain == null) {
                val _ = coordinator.onSurfaceCreated {
                    events += "createSwapChain:${width}x$height"
                    FakeSwapChain("deferred-${width}x$height")
                }
            }
            events += "viewport:${width}x$height"
        }

        // Software GLES path: 512x512 caps to 480x480 BEFORE any SwapChain is created.
        simulateSurfaceCreated(postProcessingSupported = false)
        assertNull("Software GLES must not create SwapChain during surfaceCreated", coordinator.windowSwapChain)
        simulateSurfaceChanged(512, 512, postProcessingSupported = false)
        assertNull("Software GLES must not create SwapChain before setFixedSize completes", coordinator.windowSwapChain)
        simulateSurfaceChanged(480, 480, postProcessingSupported = false)
        assertNotNull("Software GLES creates SwapChain once capped surfaceChanged arrives", coordinator.windowSwapChain)
        // Follow-up surfaceChanged at the same size must reuse the existing SwapChain.
        simulateSurfaceChanged(480, 480, postProcessingSupported = false)
        assertEquals(
            listOf(
                "setFixedSize:480x480",
                "createSwapChain:480x480",
                "viewport:480x480",
                "viewport:480x480",
            ),
            events,
        )
    }

    @Test
    fun `runBoundedCloseAction returns true on fast completion and false on hung close without blocking`() {
        var ran = false
        var timedOut = false
        val fastOk = runBoundedCloseAction(
            timeoutMs = 1_000L,
            threadName = "test-fast-close",
            action = { ran = true },
            onTimeout = { timedOut = true },
        )
        assertTrue("Fast close action must complete within timeout", fastOk)
        assertTrue("Fast close action must have executed", ran)
        assertFalse("Fast close action must not invoke onTimeout", timedOut)

        val unblock = java.util.concurrent.CountDownLatch(1)
        var hungTimedOut = false
        val startMs = System.currentTimeMillis()
        try {
            val hungOk = runBoundedCloseAction(
                timeoutMs = 100L,
                threadName = "test-hung-close",
                action = {
                    val _ = unblock.await(10L, java.util.concurrent.TimeUnit.SECONDS)
                },
                onTimeout = { hungTimedOut = true },
            )
            val elapsedMs = System.currentTimeMillis() - startMs
            assertFalse("Hung close action must return false on timeout", hungOk)
            assertTrue("Hung close action must invoke onTimeout", hungTimedOut)
            assertTrue("Bounded close must return promptly instead of hanging (elapsed=${elapsedMs}ms)", elapsedMs < 2_000L)
        } finally {
            unblock.countDown()
        }
    }

    @Test
    fun `selectFilamentFaceShader routes opaque masked and blended faces to unlit counterparts when allowLit is false`() {
        val opaque = AlphaResolver.resolve(hud = false, isInvisibleTexture = false, faceAlpha = 1f)
        val masked = AlphaResolver.resolve(
            hud = false,
            isInvisibleTexture = false,
            faceAlpha = 1f,
            pbrAlphaMode = AlphaMode.MASK,
            pbrAlphaCutoff = 0.5f,
        )
        val blended = AlphaResolver.resolve(hud = false, isInvisibleTexture = false, faceAlpha = 0.5f)
        val hidden = AlphaResolver.resolve(hud = false, isInvisibleTexture = true, faceAlpha = 1f)

        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.OPAQUE_LIT,
            WorldRenderOptimization.selectFilamentFaceShader(opaque, fullbright = false, allowLit = true),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE,
            WorldRenderOptimization.selectFilamentFaceShader(opaque, fullbright = false, allowLit = false),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.MASKED_LIT,
            WorldRenderOptimization.selectFilamentFaceShader(masked, fullbright = false, allowLit = true),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_MASK,
            WorldRenderOptimization.selectFilamentFaceShader(masked, fullbright = false, allowLit = false),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.BLEND_LIT,
            WorldRenderOptimization.selectFilamentFaceShader(blended, fullbright = false, allowLitBlend = true, allowLit = true),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_BLEND,
            WorldRenderOptimization.selectFilamentFaceShader(blended, fullbright = false, allowLitBlend = true, allowLit = false),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.HIDDEN,
            WorldRenderOptimization.selectFilamentFaceShader(hidden, fullbright = false, allowLit = false),
        )
    }

    @Test
    fun `selectFilamentFaceShader preserves fullbright and HUD routing regardless of allowLit`() {
        val opaque = AlphaResolver.resolve(hud = false, isInvisibleTexture = false, faceAlpha = 1f)
        val masked = AlphaResolver.resolve(
            hud = false,
            isInvisibleTexture = false,
            faceAlpha = 1f,
            pbrAlphaMode = AlphaMode.MASK,
            pbrAlphaCutoff = 0.5f,
        )
        val blended = AlphaResolver.resolve(hud = false, isInvisibleTexture = false, faceAlpha = 0.5f)

        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE,
            WorldRenderOptimization.selectFilamentFaceShader(opaque, fullbright = true, allowLit = true),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE,
            WorldRenderOptimization.selectFilamentFaceShader(opaque, fullbright = true, allowLit = false),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_MASK,
            WorldRenderOptimization.selectFilamentFaceShader(masked, fullbright = true, allowLit = false),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_BLEND,
            WorldRenderOptimization.selectFilamentFaceShader(blended, fullbright = false, allowLitBlend = false, allowLit = true),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_OPAQUE,
            WorldRenderOptimization.selectFilamentFaceShader(opaque, fullbright = false, hud = true, allowLit = false),
        )
        assertEquals(
            WorldRenderOptimization.FilamentFaceShader.UNLIT_BLEND,
            WorldRenderOptimization.selectFilamentFaceShader(blended, fullbright = false, hud = true, allowLit = false),
        )
    }
}
