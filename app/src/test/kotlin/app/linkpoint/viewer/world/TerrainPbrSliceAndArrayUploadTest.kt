package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.model.TerrainInfo
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import com.google.android.filament.Texture
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * Behavioral unit tests for glTF 2.0 PBR terrain slice orientation, mipmap gating,
 * callback-released [NativeBufferPool] staging uploads, and batched mipmap generation.
 */
class TerrainPbrSliceAndArrayUploadTest {

    private class FakeArrayTex(
        val id: Int,
        val dim: Int,
        val mipPlan: GpuTextures.Companion.UncompressedMipPlan,
        val isSrgb: Boolean = false,
    )

    private data class QueuedUpload(
        val texture: FakeArrayTex,
        val layer: Int,
        val dim: Int,
        val buffer: ByteBuffer,
        val callbackExecutor: Executor,
        val callback: Runnable,
    )

    private fun makeRowTaggedRgba(width: Int, height: Int): ByteArray {
        val out = ByteArray(width * height * 4)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = (y * width + x) * 4
                out[i] = (y and 0xFF).toByte()
                out[i + 1] = (x and 0xFF).toByte()
                out[i + 2] = ((y * 31 + x) and 0xFF).toByte()
                out[i + 3] = 0xFF.toByte()
            }
        }
        return out
    }

    @Test
    fun resampleRgba8SliceFlips512x512FastPathTopDownAndPreservesWhenFalse() {
        val dim = TERRAIN_PBR_ARRAY_DIMENSION
        val src = makeRowTaggedRgba(dim, dim)
        val srcSnapshot = src.copyOf()

        val unflipped = resampleRgba8Slice(src, dim, dim, dstDim = dim, flipVertical = false)
        assertArrayEquals("flipVertical=false must preserve 512x512 row order", srcSnapshot, unflipped)

        val flipped = resampleRgba8Slice(src, dim, dim, dstDim = dim, flipVertical = true)
        assertNotSame("flipVertical=true must not return input array verbatim", src, flipped)
        assertArrayEquals("flipVertical=true must not mutate source buffer", srcSnapshot, src)

        val rowBytes = dim * 4
        for (dy in 0 until dim) {
            val expectedSrcRow = dim - 1 - dy
            val dstStart = dy * rowBytes
            val srcStart = expectedSrcRow * rowBytes
            // Spot-check first, middle, and last pixel of every row.
            for (x in intArrayOf(0, dim / 2, dim - 1)) {
                for (c in 0..3) {
                    assertEquals(
                        "Row $dy pixel $x channel $c mismatch",
                        srcSnapshot[srcStart + x * 4 + c],
                        flipped[dstStart + x * 4 + c],
                    )
                }
            }
        }
    }

    @Test
    fun resampleRgba8SliceFlipsNon512InputsBothUpscaleAndDownscale() {
        // Upscale 2x2 -> 4x4
        val small = makeRowTaggedRgba(2, 2)
        val upPreserved = resampleRgba8Slice(small, 2, 2, dstDim = 4, flipVertical = false)
        assertEquals(0.toByte(), upPreserved[0]) // dy=0 -> sy=0
        assertEquals(1.toByte(), upPreserved[(3 * 4) * 4]) // dy=3 -> sy=1

        val upFlipped = resampleRgba8Slice(small, 2, 2, dstDim = 4, flipVertical = true)
        assertEquals(1.toByte(), upFlipped[0]) // dy=0 -> sy=1
        assertEquals(1.toByte(), upFlipped[(1 * 4) * 4]) // dy=1 -> sy=1
        assertEquals(0.toByte(), upFlipped[(2 * 4) * 4]) // dy=2 -> sy=0
        assertEquals(0.toByte(), upFlipped[(3 * 4) * 4]) // dy=3 -> sy=0

        // Downscale 8x8 -> 4x4
        val large = makeRowTaggedRgba(8, 8)
        val downPreserved = resampleRgba8Slice(large, 8, 8, dstDim = 4, flipVertical = false)
        assertEquals(0.toByte(), downPreserved[0]) // dy=0 -> sy=0
        assertEquals(2.toByte(), downPreserved[(1 * 4) * 4]) // dy=1 -> sy=2
        assertEquals(6.toByte(), downPreserved[(3 * 4) * 4]) // dy=3 -> sy=6

        val downFlipped = resampleRgba8Slice(large, 8, 8, dstDim = 4, flipVertical = true)
        assertEquals(7.toByte(), downFlipped[0]) // dy=0 -> sy=7-0=7
        assertEquals(5.toByte(), downFlipped[(1 * 4) * 4]) // dy=1 -> sy=7-2=5
        assertEquals(3.toByte(), downFlipped[(2 * 4) * 4]) // dy=2 -> sy=7-4=3
        assertEquals(1.toByte(), downFlipped[(3 * 4) * 4]) // dy=3 -> sy=7-6=1
    }

    @Test
    fun sliceCachePassesNotIsTopDownToResampleForBottomUpAndTopDownTextureData() {
        val observedFlips = Collections.synchronizedList(mutableListOf<Pair<Boolean, Int>>())
        val doneLatch = CountDownLatch(2)
        val settledLatch = CountDownLatch(2)
        val cache = TerrainPbrSliceCache(
            onJobSettled = { settledLatch.countDown() },
            dim = 4,
            maxEntries = 8,
            resample = { srcRgba, srcW, srcH, dstDim, flipVertical ->
                observedFlips += flipVertical to srcW
                val result = resampleRgba8Slice(srcRgba, srcW, srcH, dstDim, flipVertical)
                doneLatch.countDown()
                result
            },
        )
        try {
            val bottomUpId = UUID.fromString("10000000-0000-0000-0000-000000000001")
            val topDownId = UUID.fromString("10000000-0000-0000-0000-000000000002")
            val pixels = makeRowTaggedRgba(4, 4)

            val bottomUpData = TextureData(
                width = 4,
                height = 4,
                hasAlpha = false,
                levels = listOf(pixels.copyOf()),
                pixelFormat = TexturePixelFormat.RGBA8,
                isTopDown = false,
            )
            val topDownData = TextureData(
                width = 4,
                height = 4,
                hasAlpha = false,
                levels = listOf(pixels.copyOf()),
                pixelFormat = TexturePixelFormat.RGBA8,
                isTopDown = true,
            )

            assertNull(cache.requestOrGet(bottomUpId) { bottomUpData })
            assertNull(cache.requestOrGet(topDownId) { topDownData })
            assertTrue("Slice cache coroutines must complete promptly", doneLatch.await(5, TimeUnit.SECONDS))
            // onJobSettled fires after the ready map publishes, so this
            // latch replaces polling for the published slices.
            assertTrue("Slice cache jobs must settle promptly", settledLatch.await(5, TimeUnit.SECONDS))
            val bottomUpSlice = cache.requestOrGet(bottomUpId) { bottomUpData }
            val topDownSlice = cache.requestOrGet(topDownId) { topDownData }

            assertNotNull("Bottom-up slice should be cached", bottomUpSlice)
            assertNotNull("Top-down slice should be cached", topDownSlice)

            // Bottom-up input (isTopDown=false) must be flipped so row 0 has original row 3.
            assertEquals(3.toByte(), bottomUpSlice!![0])
            assertEquals(0.toByte(), bottomUpSlice[(3 * 4) * 4])

            // Already top-down input (isTopDown=true) must keep row 0 as original row 0.
            assertEquals(0.toByte(), topDownSlice!![0])
            assertEquals(3.toByte(), topDownSlice[(3 * 4) * 4])

            assertEquals(setOf(true to 4, false to 4), observedFlips.toSet())
        } finally {
            cache.clear()
        }
    }

    @Test
    fun arrayMipPlanMatchesResolveUncompressedMipPlanForMipmappableAndNonMipmappable() {
        val mipmappable = resolveTerrainPbrArrayMipPlan(dim = TERRAIN_PBR_ARRAY_DIMENSION, supportsRgba8Mipmaps = true)
        assertEquals(
            GpuTextures.resolveUncompressedMipPlan(requestedLevels = 10, formatMipmappable = true),
            mipmappable,
        )
        assertEquals(10, mipmappable.levels)
        assertEquals(Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE, mipmappable.usage)
        assertTrue(mipmappable.generateGpuMipmaps)

        val nonMipmappable = resolveTerrainPbrArrayMipPlan(dim = TERRAIN_PBR_ARRAY_DIMENSION, supportsRgba8Mipmaps = false)
        assertEquals(
            GpuTextures.resolveUncompressedMipPlan(requestedLevels = 10, formatMipmappable = false),
            nonMipmappable,
        )
        assertEquals(1, nonMipmappable.levels)
        assertEquals(Texture.Usage.DEFAULT, nonMipmappable.usage)
        assertFalse(nonMipmappable.generateGpuMipmaps)
    }

    @Test
    fun stagingPoolBoundsAreCappedAt1MiBSlabAnd4MiBTotal() {
        val pool = createTerrainPbrStagingPool()
        assertEquals(1 * 1024 * 1024, pool.maxRetainedSlabBytes)
        assertEquals(4L * 1024L * 1024L, pool.maxTotalRetainedBytes)

        val sliceSize = TERRAIN_PBR_ARRAY_DIMENSION * TERRAIN_PBR_ARRAY_DIMENSION * 4 // 1 MiB
        val buffers = List(6) { pool.acquire(sliceSize) }
        for (buf in buffers) {
            pool.release(buf)
        }
        assertEquals("Pool must not retain more than 4 MiB total", 4L * 1024L * 1024L, pool.pooledBytes)
        assertEquals(4, pool.pooledCount)
        pool.clear()
    }

    @Test
    fun backToBackSliceUploadsAcquireDistinctDirectBuffersAndReleaseOnlyOnCallbackOrThrow() {
        val dim = 16
        val sliceBytes = dim * dim * 4
        val pool = NativeBufferPool(
            minSlabBytes = 1024,
            maxRetainedSlabBytes = 4096,
            maxTotalRetainedBytes = 16L * 1024L,
        )
        val uploads = mutableListOf<QueuedUpload>()
        var nextTexId = 1
        var shouldThrowOnNextUpload = false

        val uploader = TerrainPbrArrayUploader(
            dim = dim,
            supportsRgba8Mipmaps = true,
            stagingPool = pool,
            createTexture = { d, plan -> FakeArrayTex(nextTexId++, d, plan) },
            bindTexture = { _, _ -> },
            uploadSlice = { tex, layer, d, buf, exec, cb ->
                if (shouldThrowOnNextUpload) {
                    shouldThrowOnNextUpload = false
                    throw IllegalStateException("simulated upload failure")
                }
                uploads += QueuedUpload(tex, layer, d, buf, exec, cb)
            },
            generateMipmaps = {},
            destroyTexture = {},
        )

        val slice0 = ByteArray(sliceBytes) { 0x11 }
        val slice1 = ByteArray(sliceBytes) { 0x22 }
        val slice2 = ByteArray(sliceBytes) { 0x33 }
        val slice3 = ByteArray(sliceBytes) { 0x44 }

        // First upload lazily creates normalArrayTex (4 default slices) + uploads slot 0.
        uploader.uploadNormalSlice(0, slice0)
        uploader.uploadNormalSlice(1, slice1)
        uploader.uploadNormalSlice(2, slice2)
        uploader.uploadNormalSlice(3, slice3)

        // 4 initial solid slices + 4 layer slices = 8 concurrent in-flight uploads.
        assertEquals(8, uploads.size)
        assertEquals("No buffer may be returned to pool before completion callbacks run", 0, pool.pooledCount)

        // Every in-flight upload must own a distinct direct native-order ByteBuffer.
        val distinctIdentityBuffers = Collections.newSetFromMap(java.util.IdentityHashMap<ByteBuffer, Boolean>())
        for (u in uploads) {
            assertTrue("Staging buffer must be direct", u.buffer.isDirect)
            assertEquals(ByteOrder.nativeOrder(), u.buffer.order())
            assertEquals(0, u.buffer.position())
            assertEquals(sliceBytes, u.buffer.remaining())
            assertTrue("Concurrent uploads must not share a ByteBuffer", distinctIdentityBuffers.add(u.buffer))
        }

        // Verify the 4 layer slice payloads were not overwritten by subsequent back-to-back uploads.
        assertEquals(0x11.toByte(), uploads[4].buffer.get(0))
        assertEquals(0x22.toByte(), uploads[5].buffer.get(0))
        assertEquals(0x33.toByte(), uploads[6].buffer.get(0))
        assertEquals(0x44.toByte(), uploads[7].buffer.get(0))

        // Running completion callbacks returns buffers to the pool one by one.
        uploads[0].callbackExecutor.execute(uploads[0].callback)
        assertEquals(1, pool.pooledCount)
        uploads[1].callbackExecutor.execute(uploads[1].callback)
        assertEquals(2, pool.pooledCount)

        // Running the same callback twice must be a no-op (single-release guard).
        uploads[1].callbackExecutor.execute(uploads[1].callback)
        assertEquals(2, pool.pooledCount)

        // Release remaining in-flight buffers.
        for (i in 2 until uploads.size) {
            uploads[i].callbackExecutor.execute(uploads[i].callback)
        }
        val pooledBeforeThrow = pool.pooledCount
        assertTrue(pooledBeforeThrow > 0)

        // If uploadSlice throws, the acquired buffer must be returned to the pool immediately.
        shouldThrowOnNextUpload = true
        try {
            uploader.uploadNormalSlice(0, slice0)
            fail("Expected simulated upload failure to propagate")
        } catch (expected: IllegalStateException) {
            assertEquals("simulated upload failure", expected.message)
        }
        assertEquals(
            "Buffer acquired for failed upload must be released immediately in catch",
            pooledBeforeThrow,
            pool.pooledCount,
        )

        uploader.destroy()
        assertEquals("destroy() must clear staging pool", 0, pool.pooledCount)
        assertEquals(0L, pool.pooledBytes)
    }

    @Test
    fun updateDetailBatchesGenerateMipmapsOncePerDirtyArrayAndOmitsWhenNonMipmappable() {
        fun runScenario(supportsMipmaps: Boolean) {
            val dim = 16
            val sliceBytes = dim * dim * 4
            val pool = NativeBufferPool(
                minSlabBytes = 1024,
                maxRetainedSlabBytes = 4096,
                maxTotalRetainedBytes = 16L * 1024L,
            )
            val createdTextures = mutableListOf<FakeArrayTex>()
            val mipmapCalls = mutableListOf<FakeArrayTex>()
            val destroyedTextures = mutableListOf<FakeArrayTex>()
            val callbacks = mutableListOf<Runnable>()

            val uploader = TerrainPbrArrayUploader(
                dim = dim,
                supportsRgba8Mipmaps = supportsMipmaps,
                supportsSrgb8A8Mipmaps = supportsMipmaps,
                stagingPool = pool,
                createTexture = { d, plan ->
                    FakeArrayTex(createdTextures.size + 1, d, plan, isSrgb = false).also { createdTextures += it }
                },
                createSrgbTexture = { d, plan ->
                    FakeArrayTex(createdTextures.size + 1, d, plan, isSrgb = true).also { createdTextures += it }
                },
                bindTexture = { _, _ -> },
                uploadSlice = { _, _, _, _, _, cb -> callbacks += cb },
                generateMipmaps = { tex -> mipmapCalls += tex },
                destroyTexture = { tex -> destroyedTextures += tex },
            )

            val matIds = List(4) { i -> UUID(0L, 100L + i) }
            val detailIds = List(4) { i -> UUID(0L, 150L + i) }
            val normIds = List(4) { i -> UUID(0L, 200L + i) }
            val mrIds = List(4) { i -> UUID(0L, 300L + i) }
            val emissiveIds = List(4) { i -> UUID(0L, 400L + i) }
            val mats = matIds.indices.associate { i ->
                matIds[i] to GltfMaterial(
                    emissive = floatArrayOf(1f, 0.5f, 0.25f),
                    emissiveStrength = 2f,
                    textures = mapOf(
                        TextureSlot.BASE_COLOR to detailIds[i],
                        TextureSlot.NORMAL to normIds[i],
                        TextureSlot.METALLIC_ROUGHNESS to mrIds[i],
                        TextureSlot.EMISSIVE to emissiveIds[i],
                    ),
                )
            }
            val slices = (detailIds + normIds + mrIds + emissiveIds).associateWith { ByteArray(sliceBytes) { 0x5A } }
            val state = TerrainPbrLayerState()
            val info = TerrainInfo(
                detailTextureIds = List(4) { FaceAppearance.NULL_ID },
                startHeights = floatArrayOf(10f, 10f, 10f, 10f),
                heightRanges = floatArrayOf(40f, 40f, 40f, 40f),
                materialIds = matIds,
            )

            fun tick() {
                reconcileTerrainPbrLayers(
                    info = info,
                    state = state,
                    requestMaterial = {},
                    peekMaterial = { mats[it] },
                    resolveDetailSlice = { slices[it] },
                    resolveNormalSlice = { slices[it] },
                    resolveMrSlice = { slices[it] },
                    resolveEmissiveSlice = { slices[it] },
                    uploadDetailSlice = { slot, rgba -> uploader.uploadDetailSlice(slot, rgba) },
                    uploadNormalSlice = { slot, rgba -> uploader.uploadNormalSlice(slot, rgba) },
                    uploadMrSlice = { slot, rgba -> uploader.uploadMrSlice(slot, rgba) },
                    uploadEmissiveSlice = { slot, rgba -> uploader.uploadEmissiveSlice(slot, rgba) },
                    updateDetailUse = {},
                    updateNormalUse = {},
                    updateMrUse = {},
                    updateEmissiveUse = {},
                    updateFallbackColor = { _, _, _, _ -> },
                    updateBaseColorFactor = { _, _, _, _ -> },
                    updateEmissiveFactor = { _, _, _, _ -> },
                    updateRoughnessFactors = {},
                    updateMetallicFactors = {},
                    updateNormalScales = {},
                    updateOcclusionStrengths = {},
                    updateBaseTransform = { _, _ -> },
                    updateBaseOffsets = {},
                    updateNormalTransform = { _, _ -> },
                    updateNormalOffsets = {},
                    updateMrTransform = { _, _ -> },
                    updateMrOffsets = {},
                    updateEmissiveTransform = { _, _ -> },
                    updateEmissiveOffsets = {},
                )
                uploader.flushDirtyMipmaps()
            }

            // Frame 1: all 4 layers upload detail + normal + MR + emissive slices.
            tick()
            assertEquals(4, createdTextures.size)
            assertTrue("Detail array must be created in sRGB", uploader.detailArrayTex!!.isSrgb)
            assertFalse("Normal array must be created in linear RGBA8", uploader.normalArrayTex!!.isSrgb)
            assertFalse("MR array must be created in linear RGBA8", uploader.mrArrayTex!!.isSrgb)
            assertTrue("Emissive array must be created in sRGB", uploader.emissiveArrayTex!!.isSrgb)
            for (tex in createdTextures) {
                if (supportsMipmaps) {
                    assertEquals(Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE, tex.mipPlan.usage)
                    assertTrue(tex.mipPlan.levels > 1)
                } else {
                    assertEquals(Texture.Usage.DEFAULT, tex.mipPlan.usage)
                    assertEquals(1, tex.mipPlan.levels)
                }
            }
            if (supportsMipmaps) {
                assertEquals(
                    "4 detail + 4 normal + 4 MR + 4 emissive uploads in one frame must trigger at most 1 generateMipmaps per array",
                    4,
                    mipmapCalls.size,
                )
                assertEquals(createdTextures.toSet(), mipmapCalls.toSet())
            } else {
                assertEquals("Non-mipmappable formats must omit generateMipmaps", 0, mipmapCalls.size)
            }

            // Frame 2: steady state with no new slice uploads -> zero generateMipmaps calls.
            mipmapCalls.clear()
            tick()
            assertEquals("Clean frame must not call generateMipmaps", 0, mipmapCalls.size)

            // Complete queued callbacks so pool retains slabs, then verify destroy() clears pool & textures.
            callbacks.forEach { it.run() }
            assertTrue(pool.pooledCount > 0)
            uploader.destroy()
            assertEquals(4, destroyedTextures.size)
            assertNull(uploader.detailArrayTex)
            assertNull(uploader.normalArrayTex)
            assertNull(uploader.mrArrayTex)
            assertNull(uploader.emissiveArrayTex)
            assertEquals(0, pool.pooledCount)
            assertEquals(0L, pool.pooledBytes)
        }

        runScenario(supportsMipmaps = true)
        runScenario(supportsMipmaps = false)
    }

    @Test
    fun detailAndEmissiveArrayLifecycleUsesSrgbMipPlanDetachesAndDestroysCleanly() {
        val dim = 8
        val sliceBytes = dim * dim * 4
        val pool = NativeBufferPool(
            minSlabBytes = 256,
            maxRetainedSlabBytes = 1024,
            maxTotalRetainedBytes = 8L * 1024L,
        )
        val bindings = mutableListOf<Pair<String, FakeArrayTex>>()
        val uploads = mutableListOf<QueuedUpload>()
        val mipmapCalls = mutableListOf<FakeArrayTex>()
        val destroyed = mutableListOf<FakeArrayTex>()
        var nextId = 1

        // Linear RGBA8 mipmaps enabled, sRGB mipmaps disabled -> verifies independent mip plan gating.
        val uploader = TerrainPbrArrayUploader(
            dim = dim,
            supportsRgba8Mipmaps = true,
            supportsSrgb8A8Mipmaps = false,
            stagingPool = pool,
            createTexture = { d, plan -> FakeArrayTex(nextId++, d, plan, isSrgb = false) },
            createSrgbTexture = { d, plan -> FakeArrayTex(nextId++, d, plan, isSrgb = true) },
            bindTexture = { name, tex -> bindings += name to tex },
            uploadSlice = { tex, layer, d, buf, exec, cb ->
                uploads += QueuedUpload(tex, layer, d, buf, exec, cb)
            },
            generateMipmaps = { mipmapCalls += it },
            destroyTexture = { destroyed += it },
        )

        val detailPayload = ByteArray(sliceBytes) { 0x3A }
        val emissivePayload = ByteArray(sliceBytes) { 0x6C }
        val normalPayload = ByteArray(sliceBytes) { 0x7F }

        uploader.uploadDetailSlice(1, detailPayload)
        uploader.uploadEmissiveSlice(2, emissivePayload)
        uploader.uploadNormalSlice(0, normalPayload)

        val detailTex = uploader.detailArrayTex
        val emissiveTex = uploader.emissiveArrayTex
        val normalTex = uploader.normalArrayTex
        assertNotNull(detailTex)
        assertNotNull(emissiveTex)
        assertNotNull(normalTex)
        assertTrue(detailTex!!.isSrgb)
        assertTrue(emissiveTex!!.isSrgb)
        assertFalse(normalTex!!.isSrgb)
        assertEquals(1, detailTex.mipPlan.levels)
        assertEquals(1, emissiveTex.mipPlan.levels)
        assertTrue(normalTex.mipPlan.levels > 1)
        assertEquals(
            listOf("uDetailArray" to detailTex, "uEmissiveArray" to emissiveTex, "uNormalArray" to normalTex),
            bindings,
        )

        // Only the linear normal array may run generateMipmaps when supportsSrgb8A8Mipmaps=false.
        uploader.flushDirtyMipmaps()
        assertEquals(listOf(normalTex), mipmapCalls)

        // Verify detachArrays returns all arrays and clears internal references.
        val detached = uploader.detachArrays()
        assertEquals(detailTex, detached.detail)
        assertEquals(normalTex, detached.normal)
        assertNull(detached.mr)
        assertEquals(emissiveTex, detached.emissive)
        assertNull(uploader.detailArrayTex)
        assertNull(uploader.normalArrayTex)
        assertNull(uploader.emissiveArrayTex)

        // Re-uploading after detach creates fresh arrays, and destroy() releases them + clears pool.
        uploads.forEach { it.callbackExecutor.execute(it.callback) }
        uploader.uploadDetailSlice(0, detailPayload)
        uploader.uploadEmissiveSlice(3, emissivePayload)
        val recreatedDetail = uploader.detailArrayTex!!
        val recreatedEmissive = uploader.emissiveArrayTex!!
        assertNotSame(detailTex, recreatedDetail)
        assertNotSame(emissiveTex, recreatedEmissive)

        uploader.destroy()
        assertEquals(listOf(recreatedDetail, recreatedEmissive), destroyed)
        assertEquals(0, pool.pooledCount)
    }

    @Test
    fun reconcileTerrainPbrLayersScalesEmissiveFactorWithStrengthAndHandlesFallbackWithoutTexture() {
        val matTexturedGlowId = UUID.fromString("12121212-0000-0000-0000-000000000001")
        val matSolidGlowId = UUID.fromString("12121212-0000-0000-0000-000000000002")
        val matSanitizedGlowId = UUID.fromString("12121212-0000-0000-0000-000000000003")
        val emissiveTexId = UUID.fromString("34343434-0000-0000-0000-000000000001")
        val emissiveSlice = ByteArray(16) { 0x80.toByte() }

        // Direct unit check on resolveTerrainEmissiveFactor clamping and HDR scaling.
        assertArrayEquals(
            floatArrayOf(2.5f, 1.25f, 0.5f),
            resolveTerrainEmissiveFactor(floatArrayOf(1.0f, 0.5f, 0.2f), emissiveStrength = 2.5f),
            1e-6f,
        )
        assertArrayEquals(
            floatArrayOf(0f, 0f, 0f),
            resolveTerrainEmissiveFactor(floatArrayOf(1.0f, 1.0f, 1.0f), emissiveStrength = -3f),
            1e-6f,
        )
        assertArrayEquals(
            floatArrayOf(0f, 0.4f, 0f),
            resolveTerrainEmissiveFactor(floatArrayOf(Float.NaN, 0.4f, -0.5f), emissiveStrength = Float.POSITIVE_INFINITY),
            1e-6f,
        )

        val materials = mapOf(
            // Layer 0: HDR emissiveFactor * emissiveStrength + emissiveTexture + KHR_texture_transform.
            matTexturedGlowId to GltfMaterial(
                emissive = floatArrayOf(1.0f, 0.5f, 0.25f),
                emissiveStrength = 4.0f,
                textures = mapOf(TextureSlot.EMISSIVE to emissiveTexId),
                transforms = mapOf(TextureSlot.EMISSIVE to TextureTransform(0.25f, 0.75f, 2f, 3f, 0f)),
            ),
            // Layer 1: solid emissive factor with NO emissiveTexture -> factor stands alone, uEmissiveUse = false.
            matSolidGlowId to GltfMaterial(
                emissive = floatArrayOf(0.2f, 0.6f, 1.0f),
                emissiveStrength = 3.0f,
            ),
            // Layer 2: zero emissiveStrength silences emissiveFactor.
            matSanitizedGlowId to GltfMaterial(
                emissive = floatArrayOf(1.0f, 1.0f, 1.0f),
                emissiveStrength = 0.0f,
            ),
        )

        val state = TerrainPbrLayerState()
        val uploadedEmissiveSlots = mutableListOf<Int>()
        val lastEmissiveUse = BooleanArray(4)
        val lastEmissiveFactors = Array(4) { floatArrayOf(0f, 0f, 0f) }
        val lastEmissiveXforms = Array(4) { TerrainAffineTransform.IDENTITY }
        var emissiveOffsetUpdates = 0
        val unboundIds = mutableListOf<UUID>()

        fun tick(info: TerrainInfo) {
            reconcileTerrainPbrLayers(
                info = info,
                state = state,
                requestMaterial = {},
                peekMaterial = { materials[it] },
                resolveDetailSlice = { null },
                resolveNormalSlice = { null },
                resolveMrSlice = { null },
                resolveEmissiveSlice = { if (it == emissiveTexId) emissiveSlice else null },
                uploadDetailSlice = { _, _ -> },
                uploadNormalSlice = { _, _ -> },
                uploadMrSlice = { _, _ -> },
                uploadEmissiveSlice = { slot, _ -> uploadedEmissiveSlots += slot },
                updateDetailUse = {},
                updateNormalUse = {},
                updateMrUse = {},
                updateEmissiveUse = { it.copyInto(lastEmissiveUse) },
                updateFallbackColor = { _, _, _, _ -> },
                updateBaseColorFactor = { _, _, _, _ -> },
                updateEmissiveFactor = { slot, r, g, b -> lastEmissiveFactors[slot] = floatArrayOf(r, g, b) },
                updateRoughnessFactors = {},
                updateMetallicFactors = {},
                updateNormalScales = {},
                updateOcclusionStrengths = {},
                updateBaseTransform = { _, _ -> },
                updateBaseOffsets = {},
                updateNormalTransform = { _, _ -> },
                updateNormalOffsets = {},
                updateMrTransform = { _, _ -> },
                updateMrOffsets = {},
                updateEmissiveTransform = { slot, xf -> lastEmissiveXforms[slot] = xf },
                updateEmissiveOffsets = { emissiveOffsetUpdates++ },
                onUnbindTexture = { unboundIds += it },
            )
        }

        val info = TerrainInfo(
            detailTextureIds = List(4) { FaceAppearance.NULL_ID },
            startHeights = floatArrayOf(10f, 10f, 10f, 10f),
            heightRanges = floatArrayOf(40f, 40f, 40f, 40f),
            materialIds = listOf(matTexturedGlowId, matSolidGlowId, matSanitizedGlowId, null),
            materialTransforms = listOf(
                TextureTransform(0f, 0f, 2f, 2f, 0f),
                TextureTransform(),
                TextureTransform(),
                TextureTransform(),
            ),
        )
        tick(info)

        // Layer 0: textured emissive active with HDR factor (4, 2, 1) and composed transform.
        assertEquals(listOf(0), uploadedEmissiveSlots)
        assertTrue(lastEmissiveUse[0])
        assertArrayEquals(floatArrayOf(4.0f, 2.0f, 1.0f), lastEmissiveFactors[0], 1e-6f)
        assertEquals(4f, lastEmissiveXforms[0].m00, 1e-6f)
        assertEquals(6f, lastEmissiveXforms[0].m11, 1e-6f)
        assertEquals(0.25f, lastEmissiveXforms[0].offsetU, 1e-6f)
        assertEquals(0.75f, lastEmissiveXforms[0].offsetV, 1e-6f)
        assertEquals(1, emissiveOffsetUpdates)

        // Layer 1: no emissive texture -> uEmissiveUse = false, factor stands alone (0.6, 1.8, 3.0).
        assertFalse(lastEmissiveUse[1])
        assertArrayEquals(floatArrayOf(0.6f, 1.8f, 3.0f), lastEmissiveFactors[1], 1e-5f)

        // Layer 2: zero emissiveStrength -> (0, 0, 0).
        assertFalse(lastEmissiveUse[2])
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), lastEmissiveFactors[2], 1e-6f)

        // Layer 3: legacy layer -> (0, 0, 0) and uEmissiveUse = false.
        assertFalse(lastEmissiveUse[3])
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), lastEmissiveFactors[3], 1e-6f)

        // Active texture collector includes emissive texture UUID.
        val active = LinkedHashSet<UUID>()
        state.collectActiveTextures(active)
        assertTrue(emissiveTexId in active)

        // Switching layer 0 back to legacy unbinds emissive texture and zeroes emissive factor.
        tick(
            TerrainInfo(
                detailTextureIds = info.detailTextureIds,
                startHeights = info.startHeights,
                heightRanges = info.heightRanges,
                materialIds = listOf(null, matSolidGlowId, matSanitizedGlowId, null),
            ),
        )
        assertFalse(lastEmissiveUse[0])
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), lastEmissiveFactors[0], 1e-6f)
        assertTrue(emissiveTexId in unboundIds)
    }

    @Test
    fun resetTerrainPbrCachesResetsEmissiveAndOcclusionTransformsAndOffsetsToIdentity() {
        val matRotatedId = UUID.fromString("56565656-0000-0000-0000-000000000001")
        val matIdentityId = UUID.fromString("56565656-0000-0000-0000-000000000002")
        val emissiveTexId = UUID.fromString("56565656-0000-0000-0000-000000000010")
        val occTexId = UUID.fromString("56565656-0000-0000-0000-000000000011")
        val slice = ByteArray(16) { 0x7F }

        val materials = mapOf(
            matRotatedId to GltfMaterial(
                emissive = floatArrayOf(0.5f, 0.25f, 1.0f),
                emissiveStrength = 2.0f,
                occlusionStrength = 0.8f,
                textures = mapOf(
                    TextureSlot.EMISSIVE to emissiveTexId,
                    TextureSlot.OCCLUSION to occTexId,
                ),
                transforms = mapOf(
                    TextureSlot.EMISSIVE to TextureTransform(0.3f, 0.6f, 2f, 3f, 0f),
                    TextureSlot.OCCLUSION to TextureTransform(0.15f, 0.45f, 4f, 5f, 0f),
                ),
            ),
            matIdentityId to GltfMaterial(
                emissive = floatArrayOf(1.0f, 1.0f, 1.0f),
                occlusionStrength = 0.5f,
                textures = mapOf(
                    TextureSlot.EMISSIVE to emissiveTexId,
                    TextureSlot.OCCLUSION to occTexId,
                ),
            ),
        )

        val state = TerrainPbrLayerState()
        val gpuFloat3 = mutableMapOf<String, FloatArray>()
        val gpuFloat4 = mutableMapOf<String, FloatArray>()
        val unboundIds = mutableListOf<UUID>()

        fun tick(matId: UUID) {
            reconcileTerrainPbrLayers(
                info = TerrainInfo(
                    detailTextureIds = List(4) { FaceAppearance.NULL_ID },
                    startHeights = floatArrayOf(10f, 10f, 10f, 10f),
                    heightRanges = floatArrayOf(40f, 40f, 40f, 40f),
                    materialIds = listOf(matId, null, null, null),
                ),
                state = state,
                requestMaterial = {},
                peekMaterial = { materials[it] },
                resolveDetailSlice = { null },
                resolveNormalSlice = { null },
                resolveMrSlice = { null },
                resolveOcclusionSlice = { if (it == occTexId) slice else null },
                resolveEmissiveSlice = { if (it == emissiveTexId) slice else null },
                uploadDetailSlice = { _, _ -> },
                uploadNormalSlice = { _, _ -> },
                uploadMrSlice = { _, _ -> },
                uploadOcclusionSlice = { _, _ -> },
                uploadEmissiveSlice = { _, _ -> },
                updateDetailUse = { a -> gpuFloat4["uDetailUse"] = FloatArray(4) { if (a[it]) 1f else 0f } },
                updateNormalUse = { a -> gpuFloat4["uNormalUse"] = FloatArray(4) { if (a[it]) 1f else 0f } },
                updateMrUse = { a -> gpuFloat4["uMrUse"] = FloatArray(4) { if (a[it]) 1f else 0f } },
                updateOcclusionUse = { f -> gpuFloat4["uOcclusionUse"] = f.copyOf() },
                updateEmissiveUse = { a -> gpuFloat4["uEmissiveUse"] = FloatArray(4) { if (a[it]) 1f else 0f } },
                updateFallbackColor = { _, _, _, _ -> },
                updateBaseColorFactor = { _, _, _, _ -> },
                updateEmissiveFactor = { slot, r, g, b -> gpuFloat3["uEmissiveFactor$slot"] = floatArrayOf(r, g, b) },
                updateRoughnessFactors = {},
                updateMetallicFactors = {},
                updateNormalScales = {},
                updateOcclusionStrengths = {},
                updateBaseTransform = { _, _ -> },
                updateBaseOffsets = {},
                updateNormalTransform = { _, _ -> },
                updateNormalOffsets = {},
                updateMrTransform = { _, _ -> },
                updateMrOffsets = {},
                updateOcclusionTransform = { slot, xf ->
                    gpuFloat4["uOcclusionXform$slot"] = floatArrayOf(xf.m00, xf.m01, xf.m10, xf.m11)
                },
                updateOcclusionOffsets = { xfs ->
                    gpuFloat4["uOcclusionOffset01"] = floatArrayOf(xfs[0].offsetU, xfs[0].offsetV, xfs[1].offsetU, xfs[1].offsetV)
                    gpuFloat4["uOcclusionOffset23"] = floatArrayOf(xfs[2].offsetU, xfs[2].offsetV, xfs[3].offsetU, xfs[3].offsetV)
                },
                updateEmissiveTransform = { slot, xf ->
                    gpuFloat4["uEmissiveXform$slot"] = floatArrayOf(xf.m00, xf.m01, xf.m10, xf.m11)
                },
                updateEmissiveOffsets = { xfs ->
                    gpuFloat4["uEmissiveOffset01"] = floatArrayOf(xfs[0].offsetU, xfs[0].offsetV, xfs[1].offsetU, xfs[1].offsetV)
                    gpuFloat4["uEmissiveOffset23"] = floatArrayOf(xfs[2].offsetU, xfs[2].offsetV, xfs[3].offsetU, xfs[3].offsetV)
                },
            )
        }

        // Apply non-identity emissive and occlusion transforms to GPU uniforms.
        tick(matRotatedId)
        assertArrayEquals(floatArrayOf(2f, 0f, 0f, 3f), gpuFloat4["uEmissiveXform0"], 1e-6f)
        assertArrayEquals(floatArrayOf(0.3f, 0.6f, 0f, 0f), gpuFloat4["uEmissiveOffset01"], 1e-6f)
        assertArrayEquals(floatArrayOf(4f, 0f, 0f, 5f), gpuFloat4["uOcclusionXform0"], 1e-6f)
        assertArrayEquals(floatArrayOf(0.15f, 0.45f, 0f, 0f), gpuFloat4["uOcclusionOffset01"], 1e-6f)

        // Resetting caches must reset all transform/offset/factor/use GPU uniforms alongside pbrState.
        var sliceCacheResetCount = 0
        resetTerrainPbrCaches(
            state = state,
            onUnbindTexture = { unboundIds += it },
            resetSliceCache = { sliceCacheResetCount++ },
            isMaterialAlive = { true },
            setFloat3 = { name, x, y, z -> gpuFloat3[name] = floatArrayOf(x, y, z) },
            setFloat4 = { name, x, y, z, w -> gpuFloat4[name] = floatArrayOf(x, y, z, w) },
        )
        assertEquals(1, sliceCacheResetCount)
        assertTrue(emissiveTexId in unboundIds)
        assertTrue(occTexId in unboundIds)
        for (i in 0..3) {
            assertArrayEquals(floatArrayOf(0f, 0f, 0f), gpuFloat3["uEmissiveFactor$i"], 1e-6f)
            assertArrayEquals(floatArrayOf(1f, 0f, 0f, 1f), gpuFloat4["uEmissiveXform$i"], 1e-6f)
            assertArrayEquals(floatArrayOf(1f, 0f, 0f, 1f), gpuFloat4["uOcclusionXform$i"], 1e-6f)
        }
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), gpuFloat4["uEmissiveOffset01"], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), gpuFloat4["uEmissiveOffset23"], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), gpuFloat4["uOcclusionOffset01"], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), gpuFloat4["uOcclusionOffset23"], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), gpuFloat4["uDetailUse"], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), gpuFloat4["uNormalUse"], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), gpuFloat4["uMrUse"], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), gpuFloat4["uOcclusionUse"], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), gpuFloat4["uEmissiveUse"], 1e-6f)

        // Subsequent material with IDENTITY transforms relies on the reset GPU uniforms staying identity.
        tick(matIdentityId)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 1f), gpuFloat4["uEmissiveXform0"], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), gpuFloat4["uEmissiveOffset01"], 1e-6f)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 1f), gpuFloat4["uOcclusionXform0"], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), gpuFloat4["uOcclusionOffset01"], 1e-6f)

        // Dead material instance must skip uniform writes while still clearing state and slice cache.
        var uniformWritesWhileDead = 0
        resetTerrainPbrCaches(
            state = state,
            resetSliceCache = { sliceCacheResetCount++ },
            isMaterialAlive = { false },
            setFloat3 = { _, _, _, _ -> uniformWritesWhileDead++ },
            setFloat4 = { _, _, _, _, _ -> uniformWritesWhileDead++ },
        )
        assertEquals(2, sliceCacheResetCount)
        assertEquals(0, uniformWritesWhileDead)
        assertFalse(state.emissiveApplied[0])
        assertFalse(state.occlusionApplied[0])
    }

    @Test
    fun resolveTerrainSrgbArrayMipmappableUsesRgba8CapabilityWhenSrgb8A8Unsupported() {
        assertTrue(
            resolveTerrainSrgbArrayMipmappable(
                supportsSrgb8A8 = true,
                supportsSrgb8A8Mipmaps = true,
                supportsRgba8Mipmaps = false,
            ),
        )
        assertFalse(
            resolveTerrainSrgbArrayMipmappable(
                supportsSrgb8A8 = true,
                supportsSrgb8A8Mipmaps = false,
                supportsRgba8Mipmaps = true,
            ),
        )
        assertTrue(
            "RGBA8 fallback must use supportsRgba8Mipmaps instead of supportsSrgb8A8Mipmaps",
            resolveTerrainSrgbArrayMipmappable(
                supportsSrgb8A8 = false,
                supportsSrgb8A8Mipmaps = false,
                supportsRgba8Mipmaps = true,
            ),
        )
        assertFalse(
            resolveTerrainSrgbArrayMipmappable(
                supportsSrgb8A8 = false,
                supportsSrgb8A8Mipmaps = true,
                supportsRgba8Mipmaps = false,
            ),
        )
    }

    @Test
    fun sliceCacheEvictAllFreesUploadedSlicesAndPreservesSameFrameSharedUuids() {
        val dim = 4
        val sample = TextureData(
            width = dim,
            height = dim,
            hasAlpha = false,
            levels = listOf(ByteArray(dim * dim * 4) { 0x42 }),
            pixelFormat = TexturePixelFormat.RGBA8,
            isTopDown = true,
        )
        val cache = TerrainPbrSliceCache(
            dim = dim,
            maxEntries = 4,
            dispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        try {
            val sharedId = UUID.fromString("78787878-0000-0000-0000-000000000001")
            val uniqueIds = List(8) { i -> UUID.fromString("78787878-0000-0000-0000-00000000001$i") }
            var fetchCalls = 0
            val fetched = mutableSetOf<UUID>()

            // First batch of 4 slices (including sharedId) populates cache; reading sharedId twice in the
            // same reconcile pass hits cache both times before post-upload evictAll clears the batch.
            assertNull(
                cache.requestOrGet(sharedId) {
                    fetchCalls++
                    sample
                },
            )
            assertEquals(1, fetchCalls)
            val firstHit = cache.requestOrGet(sharedId) {
                fetchCalls++
                sample
            }
            val secondHit = cache.requestOrGet(sharedId) {
                fetchCalls++
                sample
            }
            assertNotNull(firstHit)
            assertNotNull(secondHit)
            assertEquals("Same-frame shared UUID must hit sliceCache without re-fetching", 1, fetchCalls)

            fetched += sharedId
            cache.evictAll(fetched)
            assertEquals("Post-upload evictAll must release uploaded slices", 0, cache.readyCount)

            // Process 8 more slices in batches of 4 without any eviction thrashing.
            for (batch in uniqueIds.chunked(4)) {
                val uploaded = mutableListOf<UUID>()
                for (id in batch) {
                    assertNull(cache.requestOrGet(id) { sample })
                }
                assertEquals(4, cache.readyCount)
                for (id in batch) {
                    assertNotNull(cache.requestOrGet(id) { sample })
                    uploaded += id
                }
                cache.evictAll(uploaded)
                assertEquals(0, cache.readyCount)
            }
        } finally {
            cache.clear()
        }
    }

    @Test
    fun stagingPoolBoundsScaleDownForConstrainedTierAndResizeAtRuntime() {
        val constrainedPool = createTerrainPbrStagingPool(DeviceTier.CONSTRAINED)
        val expectedConstrainedSlab = 256 * 256 * 4
        val expectedConstrainedTotal = expectedConstrainedSlab.toLong() * 4L
        assertEquals(expectedConstrainedSlab, constrainedPool.maxRetainedSlabBytes)
        assertEquals(expectedConstrainedTotal, constrainedPool.maxTotalRetainedBytes)

        // 256 KiB slices pool up to 4 slabs (1 MiB total).
        val smallBuffers = List(6) { constrainedPool.acquire(expectedConstrainedSlab) }
        smallBuffers.forEach { constrainedPool.release(it) }
        assertEquals(expectedConstrainedTotal, constrainedPool.pooledBytes)
        assertEquals(4, constrainedPool.pooledCount)

        // 1 MiB (512x512) slabs must not be retained in the constrained pool.
        val oversized = constrainedPool.acquire(1 * 1024 * 1024)
        constrainedPool.release(oversized)
        assertEquals(expectedConstrainedTotal, constrainedPool.pooledBytes)
        assertEquals(4, constrainedPool.pooledCount)

        // Runtime tier resize on TerrainPbrArrayUploader updates stagingPool bounds cleanly.
        val standardUploader = TerrainPbrArrayUploader(
            dim = TERRAIN_PBR_ARRAY_DIMENSION,
            supportsRgba8Mipmaps = false,
            stagingPool = createTerrainPbrStagingPool(DeviceTier.STANDARD),
            createTexture = { d, plan -> FakeArrayTex(1, d, plan) },
            bindTexture = { _, _ -> },
            uploadSlice = { _, _, _, _, exec, cb -> exec.execute(cb) },
            generateMipmaps = {},
            destroyTexture = {},
        )
        assertEquals(TERRAIN_PBR_STAGING_MAX_SLAB_BYTES, standardUploader.stagingPool.maxRetainedSlabBytes)
        assertEquals(TERRAIN_PBR_STAGING_MAX_TOTAL_BYTES, standardUploader.stagingPool.maxTotalRetainedBytes)

        standardUploader.updateStagingLimits(DeviceTier.CONSTRAINED)
        assertEquals(expectedConstrainedSlab, standardUploader.stagingPool.maxRetainedSlabBytes)
        assertEquals(expectedConstrainedTotal, standardUploader.stagingPool.maxTotalRetainedBytes)

        standardUploader.destroy()
        constrainedPool.clear()
    }

    @Test
    fun moderateTrimClearsCpuMrAndOcclusionSlicesAndReFetchesCompanionChannelOnPartialUpdate() {
        val dim = 2
        val sliceBytes = dim * dim * 4
        val pool = NativeBufferPool(
            minSlabBytes = 256,
            maxRetainedSlabBytes = 1024,
            maxTotalRetainedBytes = 4L * 1024L,
        )
        val uploadedPayloads = mutableListOf<ByteArray>()
        val uploader = TerrainPbrArrayUploader(
            dim = dim,
            supportsRgba8Mipmaps = false,
            stagingPool = pool,
            createTexture = { d, plan -> FakeArrayTex(1, d, plan) },
            bindTexture = { _, _ -> },
            uploadSlice = { _, _, _, buf, exec, cb ->
                val copy = ByteArray(buf.remaining())
                val _ = buf.get(copy)
                uploadedPayloads += copy
                exec.execute(cb)
            },
            generateMipmaps = {},
            destroyTexture = {},
        )

        val mrId1 = UUID.fromString("88888888-0000-0000-0000-000000000001")
        val mrId2 = UUID.fromString("88888888-0000-0000-0000-000000000002")
        val occId1 = UUID.fromString("88888888-0000-0000-0000-000000000011")
        val occId2 = UUID.fromString("88888888-0000-0000-0000-000000000012")
        val matInitialId = UUID.fromString("88888888-0000-0000-0000-000000000101")
        val matOccUpdatedId = UUID.fromString("88888888-0000-0000-0000-000000000102")
        val matMrUpdatedId = UUID.fromString("88888888-0000-0000-0000-000000000103")

        fun solidSlice(r: Int, g: Int, b: Int, a: Int): ByteArray = ByteArray(sliceBytes).also { out ->
            for (p in 0 until dim * dim) {
                out[p * 4] = r.toByte()
                out[p * 4 + 1] = g.toByte()
                out[p * 4 + 2] = b.toByte()
                out[p * 4 + 3] = a.toByte()
            }
        }

        val mrSlice1 = solidSlice(0x10, 0x20, 0x30, 0xFF)
        val mrSlice2 = solidSlice(0x40, 0x50, 0x60, 0xFF)
        val occSlice1 = solidSlice(0x70, 0x70, 0x70, 0xFF)
        val occSlice2 = solidSlice(0x90, 0x90, 0x90, 0xFF)

        val materials = mapOf(
            matInitialId to GltfMaterial(
                occlusionStrength = 0.8f,
                textures = mapOf(
                    TextureSlot.METALLIC_ROUGHNESS to mrId1,
                    TextureSlot.OCCLUSION to occId1,
                ),
            ),
            matOccUpdatedId to GltfMaterial(
                occlusionStrength = 0.8f,
                textures = mapOf(
                    TextureSlot.METALLIC_ROUGHNESS to mrId1,
                    TextureSlot.OCCLUSION to occId2,
                ),
            ),
            matMrUpdatedId to GltfMaterial(
                occlusionStrength = 0.8f,
                textures = mapOf(
                    TextureSlot.METALLIC_ROUGHNESS to mrId2,
                    TextureSlot.OCCLUSION to occId2,
                ),
            ),
        )
        val availableSlices = mutableMapOf(
            mrId1 to mrSlice1,
            occId1 to occSlice1,
        )
        val mrLookups = mutableListOf<UUID>()
        val occLookups = mutableListOf<UUID>()
        val state = TerrainPbrLayerState()

        fun tick(matId: UUID) {
            reconcileTerrainPbrLayers(
                info = TerrainInfo(
                    detailTextureIds = List(4) { FaceAppearance.NULL_ID },
                    startHeights = floatArrayOf(10f, 10f, 10f, 10f),
                    heightRanges = floatArrayOf(40f, 40f, 40f, 40f),
                    materialIds = listOf(matId, null, null, null),
                ),
                state = state,
                requestMaterial = {},
                peekMaterial = { materials[it] },
                resolveDetailSlice = { null },
                resolveNormalSlice = { null },
                resolveMrSlice = { id ->
                    mrLookups += id
                    availableSlices[id]
                },
                resolveOcclusionSlice = { id ->
                    occLookups += id
                    availableSlices[id]
                },
                uploadDetailSlice = { _, _ -> },
                uploadNormalSlice = { _, _ -> },
                uploadMrSlice = { slot, rgba -> uploader.uploadMrSlice(slot, rgba) },
                uploadOcclusionSlice = { slot, rgba -> uploader.uploadOcclusionSlice(slot, rgba) },
                updateDetailUse = {},
                updateNormalUse = {},
                updateMrUse = {},
                updateOcclusionUse = {},
                updateFallbackColor = { _, _, _, _ -> },
                updateBaseColorFactor = { _, _, _, _ -> },
                updateRoughnessFactors = {},
                updateMetallicFactors = {},
                updateNormalScales = {},
                updateOcclusionStrengths = {},
                updateBaseTransform = { _, _ -> },
                updateBaseOffsets = {},
                updateNormalTransform = { _, _ -> },
                updateNormalOffsets = {},
                updateMrTransform = { _, _ -> },
                updateMrOffsets = {},
                hasMrCompanionSlice = { slot -> uploader.hasMrRgbSlice(slot) },
                hasOcclusionCompanionSlice = { slot -> uploader.hasOccAlphaSlice(slot) },
            )
        }

        // 1. Initial upload populates both mrRgbSlices[0] and occAlphaSlices[0].
        tick(matInitialId)
        assertEquals(1, uploader.mrRgbSliceCount)
        assertEquals(1, uploader.occAlphaSliceCount)
        val initialMrTex = uploader.mrArrayTex!!

        // 2. Moderate trim frees CPU slice caches without detaching GPU mrArrayTex.
        uploader.clearCpuSlices()
        assertEquals(0, uploader.mrRgbSliceCount)
        assertEquals(0, uploader.occAlphaSliceCount)
        assertSame("Moderate trim must keep GPU mrArrayTex bound", initialMrTex, uploader.mrArrayTex)

        // 3. Steady-state tick does not re-fetch anything while slot channels are unchanged.
        mrLookups.clear()
        occLookups.clear()
        tick(matInitialId)
        assertTrue(mrLookups.isEmpty())
        assertTrue(occLookups.isEmpty())

        // 4. Updating ONLY occlusion on slot 0 after moderate trim must re-fetch companion mrId1 and composite both.
        availableSlices.clear()
        availableSlices[occId2] = occSlice2
        uploadedPayloads.clear()
        tick(matOccUpdatedId)
        assertTrue("Companion MR must be re-requested when occlusion uploads with empty mrRgbSlices", mrId1 in mrLookups)
        assertFalse("mrApplied[0] must clear while companion mrId1 re-fetches", state.mrApplied[0])
        assertTrue(state.occlusionApplied[0])

        availableSlices[mrId1] = mrSlice1
        tick(matOccUpdatedId)
        assertTrue(state.mrApplied[0])
        assertTrue(state.occlusionApplied[0])
        val compositedAfterOccUpdate = uploadedPayloads.last()
        assertEquals(0x10.toByte(), compositedAfterOccUpdate[0])
        assertEquals(0x20.toByte(), compositedAfterOccUpdate[1])
        assertEquals(0x30.toByte(), compositedAfterOccUpdate[2])
        assertEquals(0x90.toByte(), compositedAfterOccUpdate[3])

        // 5. Moderate trim again, then update ONLY MR on slot 0 -> must re-fetch companion occId2 and composite both.
        uploader.clearCpuSlices()
        assertEquals(0, uploader.mrRgbSliceCount)
        assertEquals(0, uploader.occAlphaSliceCount)
        mrLookups.clear()
        occLookups.clear()
        availableSlices.clear()
        availableSlices[mrId2] = mrSlice2
        uploadedPayloads.clear()
        tick(matMrUpdatedId)
        assertTrue("Companion occlusion must be re-requested when MR uploads with empty occAlphaSlices", occId2 in occLookups)
        assertTrue(state.mrApplied[0])
        assertFalse("occlusionApplied[0] must clear while companion occId2 re-fetches", state.occlusionApplied[0])

        availableSlices[occId2] = occSlice2
        tick(matMrUpdatedId)
        assertTrue(state.mrApplied[0])
        assertTrue(state.occlusionApplied[0])
        val compositedAfterMrUpdate = uploadedPayloads.last()
        assertEquals(0x40.toByte(), compositedAfterMrUpdate[0])
        assertEquals(0x50.toByte(), compositedAfterMrUpdate[1])
        assertEquals(0x60.toByte(), compositedAfterMrUpdate[2])
        assertEquals(0x90.toByte(), compositedAfterMrUpdate[3])

        uploader.destroy()
    }
}
