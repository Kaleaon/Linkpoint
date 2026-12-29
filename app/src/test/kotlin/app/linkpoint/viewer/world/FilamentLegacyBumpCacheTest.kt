package app.linkpoint.viewer.world

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.scene.LegacySurfaceMaterial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Pure-Kotlin behavioral unit tests for [LegacyBumpCacheCore] paired with
 * [DeferredTextureDestroyQueue], verifying deferred live retirement (LRU eviction and cache flush),
 * callback-free immediate teardown destruction, and double-destroy protection.
 */
class FilamentLegacyBumpCacheTest {

    private class FakeTexture(
        val id: Int,
        var nativeHandle: Long = id.toLong(),
    ) {
        var destroyCount: Int = 0
    }

    private fun sampleDiffuse(seed: Int): TextureData {
        val w = 4
        val h = 4
        val pixels = ByteArray(w * h * 4)
        for (i in 0 until w * h) {
            val v = ((i * 17 + seed * 31) and 0xFF).toByte()
            pixels[i * 4] = v
            pixels[i * 4 + 1] = v
            pixels[i * 4 + 2] = v
            pixels[i * 4 + 3] = 0xFF.toByte()
        }
        return TextureData(width = w, height = h, hasAlpha = false, levels = listOf(pixels), isTopDown = true)
    }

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
    fun `lru eviction notifies material callback first and defers destruction for 3 frames`() {
        val events = mutableListOf<String>()
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY, destroyedOrder = destroyed)
        val diffusePool = HashMap<UUID, TextureData>()
        var nextTexId = 1

        val cache = LegacyBumpCacheCore<FakeTexture>(
            maxLuminanceEntries = 2,
            lookupDiffuse = { id -> diffusePool[id] },
            uploadNormal = { FakeTexture(nextTexId++) },
            onBeforeLiveDestroy = { tex -> events.add("rebind:${tex.id}") },
            retireLive = { tex ->
                events.add("enqueue:${tex.id}")
                val _ = queue.enqueue(tex)
            },
            destroyImmediately = { tex ->
                val _ = queue.destroyImmediately(tex)
            },
        )

        val id1 = UUID(0L, 1L)
        val id2 = UUID(0L, 2L)
        val id3 = UUID(0L, 3L)
        diffusePool[id1] = sampleDiffuse(1)
        diffusePool[id2] = sampleDiffuse(2)
        diffusePool[id3] = sampleDiffuse(3)

        val tex1 = cache.getOrCreate(LegacySurfaceMaterial.BUMP_BRIGHTNESS, id1)!!
        val tex2 = cache.getOrCreate(LegacySurfaceMaterial.BUMP_BRIGHTNESS, id2)!!
        assertEquals(2, cache.luminanceCount)
        assertEquals(0, queue.pendingCount)

        // Touch tex1 so tex2 becomes the least-recently-used entry.
        assertSame(tex1, cache.getOrCreate(LegacySurfaceMaterial.BUMP_BRIGHTNESS, id1))

        // Inserting a 3rd entry evicts tex2: onBeforeLiveDestroy runs BEFORE enqueue,
        // and native destruction is deferred for 3 completed frames.
        val tex3 = cache.getOrCreate(LegacySurfaceMaterial.BUMP_DARKNESS, id3)!!
        assertEquals(2, cache.luminanceCount)
        assertEquals(listOf("rebind:${tex2.id}", "enqueue:${tex2.id}"), events)
        assertTrue(queue.isPendingDestroy(tex2))
        assertEquals(0, tex2.destroyCount)
        assertTrue(tex2.nativeHandle != 0L)
        assertFalse(queue.isPendingDestroy(tex1))
        assertFalse(queue.isPendingDestroy(tex3))

        // Frames 1 and 2 keep tex2 alive for in-flight Filament backend commands.
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, tex2.destroyCount)

        // Frame 3 destroys tex2 exactly once.
        assertEquals(1, queue.onFrameCompleted())
        assertEquals(1, tex2.destroyCount)
        assertEquals(0L, tex2.nativeHandle)
        assertEquals(listOf(tex2), destroyed)
        assertEquals(0, queue.pendingCount)
    }

    @Test
    fun `clearLuminanceCache defers luminance textures after callback and preserves procedural presets`() {
        val events = mutableListOf<String>()
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY, destroyedOrder = destroyed)
        val diffusePool = HashMap<UUID, TextureData>()
        var nextTexId = 10

        val cache = LegacyBumpCacheCore<FakeTexture>(
            maxLuminanceEntries = FilamentLegacyBumpCache.MAX_LUMINANCE_ENTRIES,
            lookupDiffuse = { id -> diffusePool[id] },
            uploadNormal = { FakeTexture(nextTexId++) },
            onBeforeLiveDestroy = { tex -> events.add("rebind:${tex.id}") },
            retireLive = { tex ->
                events.add("enqueue:${tex.id}")
                val _ = queue.enqueue(tex)
            },
            destroyImmediately = { tex ->
                val _ = queue.destroyImmediately(tex)
            },
        )

        val id1 = UUID(0L, 11L)
        val id2 = UUID(0L, 12L)
        diffusePool[id1] = sampleDiffuse(11)
        diffusePool[id2] = sampleDiffuse(12)

        val procTex = cache.getOrCreate(LegacySurfaceMaterial.BUMP_BRICKS, null)!!
        val lum1 = cache.getOrCreate(LegacySurfaceMaterial.BUMP_BRIGHTNESS, id1)!!
        val lum2 = cache.getOrCreate(LegacySurfaceMaterial.BUMP_DARKNESS, id2)!!
        assertEquals(1, cache.proceduralCount)
        assertEquals(2, cache.luminanceCount)

        cache.clearLuminanceCache()

        // Luminance entries are cleared and queued for deferred destruction; procedural preset stays alive.
        assertEquals(0, cache.luminanceCount)
        assertEquals(1, cache.proceduralCount)
        assertSame(procTex, cache.getOrCreate(LegacySurfaceMaterial.BUMP_BRICKS, null))
        assertEquals(
            listOf("rebind:${lum1.id}", "enqueue:${lum1.id}", "rebind:${lum2.id}", "enqueue:${lum2.id}"),
            events,
        )
        assertTrue(queue.isPendingDestroy(lum1))
        assertTrue(queue.isPendingDestroy(lum2))
        assertFalse(queue.isPendingDestroy(procTex))
        assertEquals(0, lum1.destroyCount)
        assertEquals(0, lum2.destroyCount)
        assertEquals(0, procTex.destroyCount)

        // Frames 1 and 2 keep luminance textures alive; frame 3 destroys both once.
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(2, queue.onFrameCompleted())
        assertEquals(listOf(lum1, lum2), destroyed)
        assertEquals(1, lum1.destroyCount)
        assertEquals(1, lum2.destroyCount)
        assertEquals(0, procTex.destroyCount)
    }

    @Test
    fun `destroy skips material callbacks and destroys luminance and procedural textures immediately`() {
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY, destroyedOrder = destroyed)
        val diffusePool = HashMap<UUID, TextureData>()
        var nextTexId = 100
        var materialsDestroyed = false
        var liveCallbackCount = 0

        val cache = LegacyBumpCacheCore<FakeTexture>(
            maxLuminanceEntries = FilamentLegacyBumpCache.MAX_LUMINANCE_ENTRIES,
            lookupDiffuse = { id -> diffusePool[id] },
            uploadNormal = { FakeTexture(nextTexId++) },
            onBeforeLiveDestroy = {
                liveCallbackCount++
                check(!materialsDestroyed) { "onBeforeLiveDestroy must not be called after Materials.destroy()" }
            },
            retireLive = { tex ->
                val _ = queue.enqueue(tex)
            },
            destroyImmediately = { tex ->
                val _ = queue.destroyImmediately(tex)
            },
        )

        val id1 = UUID(0L, 101L)
        diffusePool[id1] = sampleDiffuse(101)

        val procTex = cache.getOrCreate(LegacySurfaceMaterial.BUMP_WOODGRAIN, null)!!
        val lumTex = cache.getOrCreate(LegacySurfaceMaterial.BUMP_BRIGHTNESS, id1)!!

        // Simulate WorldRenderer.destroy(): materials.destroy() runs BEFORE legacyBumpCache.destroy().
        materialsDestroyed = true
        cache.destroy()

        assertEquals(0, liveCallbackCount)
        assertEquals(0, cache.luminanceCount)
        assertEquals(0, cache.proceduralCount)
        assertEquals(0, queue.pendingCount)
        assertEquals(1, lumTex.destroyCount)
        assertEquals(1, procTex.destroyCount)
        assertEquals(0L, lumTex.nativeHandle)
        assertEquals(0L, procTex.nativeHandle)
        assertEquals(listOf(lumTex, procTex), destroyed)

        // Calling destroy() a second time is a safe no-op.
        cache.destroy()
        assertEquals(1, lumTex.destroyCount)
        assertEquals(1, procTex.destroyCount)
    }

    @Test
    fun `teardown within 3 frames of live eviction and flush never double-destroys any texture`() {
        val destroyed = mutableListOf<FakeTexture>()
        val queue = newQueue(frameDelay = DeferredTextureDestroyQueue.DEFAULT_FRAME_DELAY, destroyedOrder = destroyed)
        val diffusePool = HashMap<UUID, TextureData>()
        var nextTexId = 200
        var materialsDestroyed = false

        val cache = LegacyBumpCacheCore<FakeTexture>(
            maxLuminanceEntries = 2,
            lookupDiffuse = { id -> diffusePool[id] },
            uploadNormal = { FakeTexture(nextTexId++) },
            onBeforeLiveDestroy = {
                check(!materialsDestroyed) { "Live material callback invoked after teardown" }
            },
            retireLive = { tex ->
                val _ = queue.enqueue(tex)
            },
            destroyImmediately = { tex ->
                val _ = queue.destroyImmediately(tex)
            },
        )

        val id1 = UUID(0L, 201L)
        val id2 = UUID(0L, 202L)
        val id3 = UUID(0L, 203L)
        diffusePool[id1] = sampleDiffuse(201)
        diffusePool[id2] = sampleDiffuse(202)
        diffusePool[id3] = sampleDiffuse(203)

        val procTex = cache.getOrCreate(LegacySurfaceMaterial.BUMP_STONETILE, null)!!
        val lum1 = cache.getOrCreate(LegacySurfaceMaterial.BUMP_BRIGHTNESS, id1)!!
        val lum2 = cache.getOrCreate(LegacySurfaceMaterial.BUMP_BRIGHTNESS, id2)!!
        // Evict lum1 into the deferred queue.
        val lum3 = cache.getOrCreate(LegacySurfaceMaterial.BUMP_DARKNESS, id3)!!
        assertTrue(queue.isPendingDestroy(lum1))
        assertEquals(1, queue.pendingCount)

        // Advance only 1 frame (lum1 is still pending in the 3-frame queue), then tear down.
        assertEquals(0, queue.onFrameCompleted())
        assertEquals(0, lum1.destroyCount)

        materialsDestroyed = true
        cache.destroy()
        // Active textures (lum2, lum3, procTex) are destroyed immediately; evicted lum1 awaits flushAll().
        assertEquals(0, lum1.destroyCount)
        assertEquals(1, lum2.destroyCount)
        assertEquals(1, lum3.destroyCount)
        assertEquals(1, procTex.destroyCount)
        assertEquals(1, queue.pendingCount)

        // WorldRenderer.destroy() finishes by flushing textureDestroyer.flushAll().
        assertEquals(1, queue.flushAll())
        assertEquals(1, lum1.destroyCount)
        assertEquals(0, queue.pendingCount)

        // Repeated flushAll() and frame completions never double-destroy.
        assertEquals(0, queue.flushAll())
        repeat(4) { assertEquals(0, queue.onFrameCompleted()) }
        assertEquals(1, lum1.destroyCount)
        assertEquals(1, lum2.destroyCount)
        assertEquals(1, lum3.destroyCount)
        assertEquals(1, procTex.destroyCount)
    }

    @Test
    fun `lazy initialization guard avoids creating cache on unused flush or teardown`() {
        var initCount = 0
        val cacheLazy = lazy(LazyThreadSafetyMode.NONE) {
            initCount++
            LegacyBumpCacheCore<FakeTexture>(
                lookupDiffuse = { null },
                uploadNormal = { FakeTexture(1) },
                retireLive = {},
                destroyImmediately = {},
            )
        }

        // Guarded live flush and teardown must not initialize an unused cache.
        if (cacheLazy.isInitialized()) {
            cacheLazy.value.clearLuminanceCache()
        }
        if (cacheLazy.isInitialized()) {
            cacheLazy.value.destroy()
        }

        assertFalse(cacheLazy.isInitialized())
        assertEquals(0, initCount)
    }
}
