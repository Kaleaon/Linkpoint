package app.linkpoint.viewer.world

import app.linkpoint.core.scene.LocalProbeCaptureScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-Kotlin behavioral unit tests for [DeferredTextureDestroyQueue] and its interaction with
 * [TextureRebindLogic] (Issue #855: Filament 1.81 `Postcondition in handleCast:131 —
 * use-after-free of Handle with tag=FTexture`).
 */
class DeferredTextureDestroyerTest {

    private class FakeTexture(
        val id: Int,
        var nativeHandle: Long = id.toLong(),
    ) {
        var destroyCount: Int = 0
    }

    private class FakeMaterialInstance(
        var nativeHandle: Long,
        val params: MutableMap<String, Any> = LinkedHashMap(),
    )

    private data class FakeBoundSlot(
        val instance: FakeMaterialInstance,
        val textureParam: String,
        val useFlagParam: String?,
    )

    private fun newQueue(
        frameDelay: Int = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY,
        destroyedOrder: MutableList<FakeTexture> = mutableListOf(),
    ): DeferredTextureDestroyQueue<FakeTexture> = DeferredTextureDestroyQueue(
        frameDelay = frameDelay,
        isAlive = { it.nativeHandle != 0L },
        destroy = { tex ->
            tex.destroyCount++
            tex.nativeHandle = 0L
            destroyedOrder.add(tex)
        },
    )

    @Test
    fun `enqueue defers texture destruction until frameDelay completed frames`() {
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = 3, destroyedOrder = destroyed)
        val tex = FakeTexture(30184)

        assertTrue(queue.enqueue(tex))
        assertEquals(1, queue.pendingCount)
        assertTrue(queue.isPendingDestroy(tex))
        assertEquals(0, tex.destroyCount)

        // Frames 1 and 2 must NOT destroy the texture yet (in-flight frames may still reference it).
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(1, queue.pendingCount)
        assertTrue(queue.isPendingDestroy(tex))
        assertEquals(0, tex.destroyCount)

        // Frame 3 completes the delay window and destroys the texture exactly once.
        assertEquals(1, queue.onFrameCompleted())
        assertEquals(0, queue.pendingCount)
        assertFalse(queue.isPendingDestroy(tex))
        assertEquals(1, tex.destroyCount)
        assertEquals(0L, tex.nativeHandle)
        assertEquals(listOf(tex), destroyed)
    }

    @Test
    fun `enqueue guards against double-destroy for duplicate and already-destroyed textures`() {
        val queue = newQueue(frameDelay = 2)
        val liveTex = FakeTexture(100)
        val deadTex = FakeTexture(101, nativeHandle = 0L)

        assertFalse("Already-destroyed texture must not be enqueued", queue.enqueue(deadTex))
        assertEquals(0, queue.pendingCount)

        assertTrue(queue.enqueue(liveTex))
        assertFalse("Duplicate enqueue of pending texture must be ignored", queue.enqueue(liveTex))
        assertEquals(1, queue.pendingCount)

        assertEquals(0, queue.onFrameCompleted())
        assertEquals(1, queue.onFrameCompleted())
        assertEquals(1, liveTex.destroyCount)

        // Re-enqueuing after native destruction must also be a safe no-op.
        assertFalse(queue.enqueue(liveTex))
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(1, liveTex.destroyCount)
    }

    @Test
    fun `flushAll destroys all pending textures immediately and prevents double-destroy`() {
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = 3, destroyedOrder = destroyed)
        val t1 = FakeTexture(1)
        val t2 = FakeTexture(2)

        assertTrue(queue.enqueue(t1))
        assertEquals(0, queue.onFrameCompleted())
        assertTrue(queue.enqueue(t2))
        assertEquals(2, queue.pendingCount)

        assertEquals(2, queue.flushAll())
        assertEquals(0, queue.pendingCount)
        assertFalse(queue.isPendingDestroy(t1))
        assertFalse(queue.isPendingDestroy(t2))
        assertEquals(listOf(t1, t2), destroyed)
        assertEquals(1, t1.destroyCount)
        assertEquals(1, t2.destroyCount)

        // Subsequent frame completions and flushes must never destroy again.
        repeat(5) { assertEquals(0, queue.onFrameCompleted()) }
        assertEquals(0, queue.flushAll())
        assertEquals(1, t1.destroyCount)
        assertEquals(1, t2.destroyCount)
    }

    @Test
    fun `destroyImmediately cancels queued entry and destroys texture at most once`() {
        val queue = newQueue(frameDelay = 3)
        val tex = FakeTexture(42)

        assertTrue(queue.enqueue(tex))
        assertTrue(queue.isPendingDestroy(tex))

        assertTrue(queue.destroyImmediately(tex))
        assertEquals(1, tex.destroyCount)
        assertEquals(0L, tex.nativeHandle)
        assertFalse(queue.isPendingDestroy(tex))
        assertEquals(0, queue.pendingCount)

        // Calling destroyImmediately again or draining frames must never double-destroy.
        assertFalse(queue.destroyImmediately(tex))
        repeat(4) { assertEquals(0, queue.onFrameCompleted()) }
        assertEquals(1, tex.destroyCount)
    }

    @Test
    fun `interleaved enqueues across multiple frames drain strictly in retirement order`() {
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = 2, destroyedOrder = destroyed)
        val tFrame0 = FakeTexture(10)
        val tFrame1 = FakeTexture(20)
        val tFrame2 = FakeTexture(30)

        assertTrue(queue.enqueue(tFrame0)) // retires at frame 2
        assertEquals(0, queue.onFrameCompleted()) // frame 1
        assertTrue(queue.enqueue(tFrame1)) // retires at frame 3
        assertEquals(1, queue.onFrameCompleted()) // frame 2 -> destroys tFrame0
        assertEquals(listOf(tFrame0), destroyed)

        assertTrue(queue.enqueue(tFrame2)) // retires at frame 4
        assertEquals(1, queue.onFrameCompleted()) // frame 3 -> destroys tFrame1
        assertEquals(listOf(tFrame0, tFrame1), destroyed)

        assertEquals(1, queue.onFrameCompleted()) // frame 4 -> destroys tFrame2
        assertEquals(listOf(tFrame0, tFrame1, tFrame2), destroyed)
        assertEquals(0, queue.pendingCount)
    }

    @Test
    fun `rebind and deferred destroy prevents binding pending texture while preserving safe handle until delay elapses`() {
        val queue = newQueue(frameDelay = 3)
        val white = FakeTexture(1)
        val preview = FakeTexture(10)
        val full = FakeTexture(20)
        val mi = FakeMaterialInstance(
            nativeHandle = 500L,
            params = linkedMapOf("uTexture" to preview, "uUseTexture" to 1f),
        )
        val bindings = linkedMapOf(
            preview to mutableListOf(FakeBoundSlot(mi, "uTexture", "uUseTexture")),
        )

        fun validBindable(tex: FakeTexture?): FakeTexture? = tex?.takeIf {
            it.nativeHandle != 0L && !queue.isPendingDestroy(it)
        }

        // Step 1: Preview-to-full promotion rebinds MaterialInstance BEFORE enqueuing preview for deferred destroy.
        val rebound = TextureRebindLogic.rebindSlots(
            slots = bindings.remove(preview),
            hasReplacement = validBindable(full) != null,
            instanceOf = { it.instance },
            isInstanceAlive = { it.nativeHandle != 0L },
            rebindSlot = { slot -> slot.instance.params[slot.textureParam] = full },
            trackReplacement = { slot -> bindings.getOrPut(full) { mutableListOf() }.add(slot) },
            retireSlot = {},
        )
        assertEquals(1, rebound)
        assertTrue(queue.enqueue(preview))

        // While preview is pending destroy, its native handle is still alive for in-flight frames,
        // but validBindable() refuses to bind it to any new MaterialInstance.
        assertTrue(preview.nativeHandle != 0L)
        assertEquals(null, validBindable(preview))
        assertEquals(full, mi.params["uTexture"])

        // Step 2: Evict full texture before preview's 3-frame delay finishes.
        val evictedRebound = TextureRebindLogic.rebindSlots(
            slots = bindings.remove(full),
            hasReplacement = false,
            instanceOf = { it.instance },
            isInstanceAlive = { it.nativeHandle != 0L },
            rebindSlot = { slot ->
                slot.instance.params[slot.textureParam] = white
                slot.useFlagParam?.let { slot.instance.params[it] = 0f }
            },
            trackReplacement = {},
            retireSlot = {},
        )
        assertEquals(1, evictedRebound)
        assertTrue(queue.enqueue(full))
        assertEquals(white, mi.params["uTexture"])
        assertEquals(0f, mi.params["uUseTexture"])
        assertEquals(null, validBindable(full))

        // Step 3: After 3 completed frames, both textures are cleanly destroyed once each.
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(2, queue.onFrameCompleted())
        assertEquals(1, preview.destroyCount)
        assertEquals(1, full.destroyCount)
        assertEquals(0, queue.pendingCount)
    }

    @Test
    fun `zero frameDelay drains on first completed frame`() {
        val queue = newQueue(frameDelay = 0)
        val tex = FakeTexture(7)
        assertTrue(queue.enqueue(tex))
        assertEquals(0, tex.destroyCount)
        assertEquals(1, queue.onFrameCompleted())
        assertEquals(1, tex.destroyCount)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `negative frameDelay throws IllegalArgumentException`() {
        val _ = newQueue(frameDelay = -1)
    }

    @Test
    fun `retired local probe cubemaps and staging targets wait 3 frames and never double-destroy on flushAll`() {
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY, destroyedOrder = destroyed)
        val scheduler = LocalProbeCaptureScheduler<FakeTexture>(maxCachedStaticProbes = 2)

        fun captureProbe(probeLocalId: Long, structuralVersion: Long, cubemap: FakeTexture) {
            for (face in 0 until LocalProbeCaptureScheduler.FACE_COUNT) {
                val action = scheduler.step(
                    probeLocalId = probeLocalId,
                    isDynamic = false,
                    structuralVersion = structuralVersion,
                    moderateLoad = false,
                    allowCapture = true,
                    allowDynamicRecapture = true,
                )
                assertTrue(action is LocalProbeCaptureScheduler.StepAction.CaptureFace)
                val promoted = if (face == LocalProbeCaptureScheduler.FACE_COUNT - 1) cubemap else null
                val _ = scheduler.onFaceRendered(probeLocalId, face, promoted)
            }
        }

        val probe1Old = FakeTexture(1001)
        val probe1New = FakeTexture(1002)
        val abandonedStaging = FakeTexture(1003)
        val probeDepth = FakeTexture(1004)

        // Capture probe 1, then supersede it with a structural update so probe1Old is retired.
        captureProbe(probeLocalId = 1L, structuralVersion = 1L, cubemap = probe1Old)
        captureProbe(probeLocalId = 1L, structuralVersion = 2L, cubemap = probe1New)

        val retired = scheduler.drainRetired()
        assertEquals(listOf(probe1Old), retired)
        for (tex in retired) {
            assertTrue(queue.enqueue(tex))
        }
        // Abandoned staging cubemap enqueued when capture cancels mid-flight.
        assertTrue(queue.enqueue(abandonedStaging))
        assertEquals(2, queue.pendingCount)

        // Frames 1 and 2 must keep retired cubemap and staging texture alive for in-flight frames.
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, probe1Old.destroyCount)
        assertEquals(0, abandonedStaging.destroyCount)
        assertTrue(probe1Old.nativeHandle != 0L)
        assertTrue(abandonedStaging.nativeHandle != 0L)

        // Frame 3 destroys both retired textures once.
        assertEquals(2, queue.onFrameCompleted())
        assertEquals(1, probe1Old.destroyCount)
        assertEquals(1, abandonedStaging.destroyCount)
        assertEquals(listOf(probe1Old, abandonedStaging), destroyed)

        // releaseTargets() enqueues depthTexture and all remaining cached probe cubemaps.
        assertTrue(queue.enqueue(probeDepth))
        for (tex in scheduler.clearAll()) {
            assertTrue(queue.enqueue(tex))
        }
        assertEquals(2, queue.pendingCount)
        assertEquals(0, probeDepth.destroyCount)
        assertEquals(0, probe1New.destroyCount)

        // Teardown flushAll() drains remaining targets immediately and never double-destroys.
        assertEquals(2, queue.flushAll())
        assertEquals(0, queue.flushAll())
        repeat(3) { assertEquals(0, queue.onFrameCompleted()) }
        assertEquals(1, probe1Old.destroyCount)
        assertEquals(1, abandonedStaging.destroyCount)
        assertEquals(1, probeDepth.destroyCount)
        assertEquals(1, probe1New.destroyCount)
        assertEquals(0, queue.pendingCount)
    }

    @Test
    fun `resized and released planar mirror color and depth textures wait 3 frames and never double-destroy on flushAll`() {
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY, destroyedOrder = destroyed)

        val mirrorColor1 = FakeTexture(2001)
        val mirrorDepth1 = FakeTexture(2002)
        val mirrorColor2 = FakeTexture(2003)
        val mirrorDepth2 = FakeTexture(2004)

        // Frame 0: rotation/resize destroys first mirror color+depth pair via deferred queue.
        assertTrue(queue.enqueue(mirrorColor1))
        assertTrue(queue.enqueue(mirrorDepth1))
        assertEquals(2, queue.pendingCount)

        // Frame 1: rapid second resize retires second mirror pair while first pair is still in-flight.
        assertEquals(0, queue.onFrameCompleted())
        assertTrue(queue.enqueue(mirrorColor2))
        assertTrue(queue.enqueue(mirrorDepth2))
        assertEquals(4, queue.pendingCount)

        // Frame 2: neither pair has reached 3 completed frames yet.
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, mirrorColor1.destroyCount)
        assertEquals(0, mirrorDepth1.destroyCount)
        assertEquals(0, mirrorColor2.destroyCount)
        assertEquals(0, mirrorDepth2.destroyCount)

        // Frame 3: first pair reaches 3 completed frames; second pair still waits 1 more frame.
        assertEquals(2, queue.onFrameCompleted())
        assertEquals(1, mirrorColor1.destroyCount)
        assertEquals(1, mirrorDepth1.destroyCount)
        assertEquals(0, mirrorColor2.destroyCount)
        assertEquals(0, mirrorDepth2.destroyCount)
        assertEquals(listOf(mirrorColor1, mirrorDepth1), destroyed)

        // Teardown flushAll() destroys the remaining pair immediately and never double-destroys any handle.
        assertEquals(2, queue.flushAll())
        assertEquals(0, queue.flushAll())
        repeat(3) { assertEquals(0, queue.onFrameCompleted()) }
        assertEquals(1, mirrorColor1.destroyCount)
        assertEquals(1, mirrorDepth1.destroyCount)
        assertEquals(1, mirrorColor2.destroyCount)
        assertEquals(1, mirrorDepth2.destroyCount)
        assertEquals(listOf(mirrorColor1, mirrorDepth1, mirrorColor2, mirrorDepth2), destroyed)
        assertEquals(0, queue.pendingCount)
    }

    @Test
    fun `local probe retirement and GGX source cubemap defer destruction by 3 frames`() {
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = 3, destroyedOrder = destroyed)
        val scheduler = LocalProbeCaptureScheduler<FakeTexture>(maxCachedStaticProbes = 4)

        fun captureProbe(
            localId: Long,
            structuralVersion: Long,
            source: FakeTexture,
            prefiltered: FakeTexture?,
        ): FakeTexture {
            var promoted: FakeTexture? = null
            for (face in 0 until LocalProbeCaptureScheduler.FACE_COUNT) {
                val action = scheduler.step(
                    probeLocalId = localId,
                    isDynamic = false,
                    structuralVersion = structuralVersion,
                    moderateLoad = false,
                    allowCapture = true,
                    allowDynamicRecapture = true,
                )
                assertTrue(action is LocalProbeCaptureScheduler.StepAction.CaptureFace)
                if (face == LocalProbeCaptureScheduler.FACE_COUNT - 1) {
                    val chosen = LocalProbeTextureLifecycle.promoteWithOptionalPrefilter(
                        source = source,
                        prefiltered = prefiltered,
                        retireSource = { val _ = queue.enqueue(it) },
                    )
                    promoted = chosen
                    val _ = scheduler.onFaceRendered(localId, face, promotedTexture = chosen)
                } else {
                    val _ = scheduler.onFaceRendered(localId, face, promotedTexture = null)
                }
            }
            LocalProbeTextureLifecycle.retireAll(scheduler.drainRetired()) { val _ = queue.enqueue(it) }
            return promoted!!
        }

        // Capture probe 1 with GGX prefilter -> prefiltered promoted, temporary source enqueued.
        val source1 = FakeTexture(1001)
        val prefiltered1 = FakeTexture(1002)
        val promoted1 = captureProbe(1L, structuralVersion = 1L, source = source1, prefiltered = prefiltered1)
        assertSame(prefiltered1, promoted1)
        assertSame(prefiltered1, scheduler.readyTextureFor(1L))
        assertTrue(queue.isPendingDestroy(source1))
        assertFalse(queue.isPendingDestroy(prefiltered1))
        assertEquals(0, source1.destroyCount)

        // Recapture probe 1 with structuralVersion bump and prefilter unavailable -> fallback promotes source directly,
        // while old prefiltered1 is enqueued for 3-frame deferred destruction.
        val source2 = FakeTexture(1003)
        val promoted2 = captureProbe(1L, structuralVersion = 2L, source = source2, prefiltered = null)
        assertSame(source2, promoted2)
        assertSame(source2, scheduler.readyTextureFor(1L))
        assertFalse(queue.isPendingDestroy(source2))
        assertTrue(queue.isPendingDestroy(prefiltered1))
        assertEquals(2, queue.pendingCount)

        // Frames 1 and 2 keep retired probe cubemaps alive for in-flight Filament commands.
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, source1.destroyCount)
        assertEquals(0, prefiltered1.destroyCount)

        // Frame 3 destroys both retired cubemaps once each while active probe remains alive.
        assertEquals(2, queue.onFrameCompleted())
        assertEquals(listOf(source1, prefiltered1), destroyed)
        assertEquals(1, source1.destroyCount)
        assertEquals(1, prefiltered1.destroyCount)
        assertEquals(0, source2.destroyCount)
        assertTrue(source2.nativeHandle != 0L)
    }

    @Test
    fun `policy-triggered releaseTargets defers staging depth and cached probes while destroy frees immediately`() {
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = 3, destroyedOrder = destroyed)
        val scheduler = LocalProbeCaptureScheduler<FakeTexture>(maxCachedStaticProbes = 4)

        val cached1 = FakeTexture(2001)
        val cached2 = FakeTexture(2002)
        for ((id, tex) in listOf(10L to cached1, 20L to cached2)) {
            for (face in 0 until LocalProbeCaptureScheduler.FACE_COUNT) {
                val _ = scheduler.step(id, isDynamic = false, structuralVersion = 1L, moderateLoad = false, allowCapture = true, allowDynamicRecapture = true)
                val _ = scheduler.onFaceRendered(id, face, promotedTexture = if (face == 5) tex else null)
            }
        }
        val staging = FakeTexture(2003)
        val depth = FakeTexture(2004)

        // Policy-triggered releaseTargets (e.g. battery saver / thermal / dynamicSkyIbl off)
        // must defer-enqueue staging, depth, and all cached probe cubemaps.
        LocalProbeTextureLifecycle.releaseTargets(
            staging = staging,
            depth = depth,
            cached = scheduler.clearAll(),
            retire = { val _ = queue.enqueue(it) },
        )
        assertEquals(0, scheduler.cachedCount)
        assertEquals(4, queue.pendingCount)
        assertTrue(queue.isPendingDestroy(staging))
        assertTrue(queue.isPendingDestroy(depth))
        assertTrue(queue.isPendingDestroy(cached1))
        assertTrue(queue.isPendingDestroy(cached2))
        assertEquals(0, destroyed.size)

        // Still alive during frames 1 and 2; destroyed on frame 3.
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(4, queue.onFrameCompleted())
        assertEquals(listOf(staging, depth, cached1, cached2), destroyed)

        // Teardown destroyImmediatelyAll frees active targets immediately and deduplicates any queued entry.
        val teardownStaging = FakeTexture(3001)
        val teardownDepth = FakeTexture(3002)
        val teardownCached = FakeTexture(3003)
        assertTrue(queue.enqueue(teardownCached))
        LocalProbeTextureLifecycle.destroyImmediatelyAll(
            staging = teardownStaging,
            depth = teardownDepth,
            cached = listOf(teardownCached),
            destroyImmediately = { val _ = queue.destroyImmediately(it) },
        )
        assertEquals(1, teardownStaging.destroyCount)
        assertEquals(1, teardownDepth.destroyCount)
        assertEquals(1, teardownCached.destroyCount)
        assertEquals(0, queue.pendingCount)
        repeat(4) { assertEquals(0, queue.onFrameCompleted()) }
        assertEquals(1, teardownCached.destroyCount)
    }

    @Test
    fun `failed prefilter cleanup defers destCubemap by 3 frames after render submission and destroys immediately before render`() {
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY, destroyedOrder = destroyed)

        // Failure before any renderer.render call destroys destCubemap immediately.
        val preRenderDest = FakeTexture(4001)
        LocalProbeTextureLifecycle.cleanupFailedPrefilterTarget(
            destCubemap = preRenderDest,
            renderSubmitted = false,
            retire = { val _ = queue.enqueue(it) },
            destroyImmediately = { val _ = queue.destroyImmediately(it) },
        )
        assertEquals(1, preRenderDest.destroyCount)
        assertFalse(queue.isPendingDestroy(preRenderDest))
        assertEquals(0, queue.pendingCount)
        assertEquals(listOf(preRenderDest), destroyed)

        // Failure during or after a renderer.render call defers destruction by 3 frames.
        val postRenderDest = FakeTexture(4002)
        LocalProbeTextureLifecycle.cleanupFailedPrefilterTarget(
            destCubemap = postRenderDest,
            renderSubmitted = true,
            retire = { val _ = queue.enqueue(it) },
            destroyImmediately = { val _ = queue.destroyImmediately(it) },
        )
        assertEquals(0, postRenderDest.destroyCount)
        assertTrue(queue.isPendingDestroy(postRenderDest))
        assertEquals(1, queue.pendingCount)

        // Frames 1 and 2 keep postRenderDest alive for in-flight GPU work; frame 3 destroys it once.
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, postRenderDest.destroyCount)
        assertEquals(1, queue.onFrameCompleted())
        assertEquals(1, postRenderDest.destroyCount)
        assertEquals(listOf(preRenderDest, postRenderDest), destroyed)
        assertEquals(0, queue.pendingCount)
    }

    @Test
    fun `aborted multi-frame prefilter staging and releaseTargets defer source and dest cubemaps safely`() {
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY, destroyedOrder = destroyed)

        // Case 1: Prefilter aborted after mip 0..2 rendered -> both source and dest defer by 3 frames.
        val source1 = FakeTexture(5001)
        val dest1 = FakeTexture(5002)
        LocalProbeTextureLifecycle.abortPrefilterStaging(
            source = source1,
            dest = dest1,
            destRenderSubmitted = true,
            retire = { val _ = queue.enqueue(it) },
            destroyImmediately = { val _ = queue.destroyImmediately(it) },
        )
        assertEquals(0, source1.destroyCount)
        assertEquals(0, dest1.destroyCount)
        assertTrue(queue.isPendingDestroy(source1))
        assertTrue(queue.isPendingDestroy(dest1))
        assertEquals(2, queue.pendingCount)

        // Case 2: Prefilter aborted before any prefilter mip rendered -> source defers, dest frees immediately.
        val source2 = FakeTexture(5003)
        val dest2 = FakeTexture(5004)
        LocalProbeTextureLifecycle.abortPrefilterStaging(
            source = source2,
            dest = dest2,
            destRenderSubmitted = false,
            retire = { val _ = queue.enqueue(it) },
            destroyImmediately = { val _ = queue.destroyImmediately(it) },
        )
        assertEquals(0, source2.destroyCount)
        assertEquals(1, dest2.destroyCount)
        assertTrue(queue.isPendingDestroy(source2))
        assertFalse(queue.isPendingDestroy(dest2))

        // Frames 1 and 2 keep deferred cubemaps alive; frame 3 destroys all 3 deferred textures once.
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(3, queue.onFrameCompleted())
        assertEquals(1, source1.destroyCount)
        assertEquals(1, dest1.destroyCount)
        assertEquals(1, source2.destroyCount)
        assertEquals(0, queue.pendingCount)

        // Case 3: releaseTargets during active prefilter defers prefilterSource and prefilterDest too.
        val relSource = FakeTexture(5005)
        val relDest = FakeTexture(5006)
        LocalProbeTextureLifecycle.releaseTargets(
            staging = null,
            depth = null,
            cached = emptyList(),
            prefilterSource = relSource,
            prefilterDest = relDest,
            retire = { val _ = queue.enqueue(it) },
        )
        assertEquals(2, queue.pendingCount)
        assertEquals(2, queue.flushAll())
        assertEquals(1, relSource.destroyCount)
        assertEquals(1, relDest.destroyCount)
        assertEquals(0, queue.flushAll())
    }
}
