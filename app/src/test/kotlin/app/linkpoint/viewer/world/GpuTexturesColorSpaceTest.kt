package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.world.shared.TextureColorSpace
import com.google.android.filament.Texture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import sun.misc.Unsafe
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GpuTexturesColorSpaceTest {
    private fun opaqueRgba(width: Int, height: Int): TextureData = TextureData(
        width = width,
        height = height,
        hasAlpha = false,
        levels = listOf(ByteArray(width * height * 4) { 0xFF.toByte() }),
        isFullyTransparent = false,
        isPreviewMip = false,
    )

    @Test
    fun uncompressedInternalFormatSelectsSrgb8A8AndFallsBackToRgba8() {
        assertEquals(
            Texture.InternalFormat.SRGB8_A8,
            GpuTextures.resolveUncompressedInternalFormat(
                colorSpace = TextureColorSpace.SRGB,
                useCompactRgb565 = false,
                supportsSrgb8A8 = true,
            ),
        )
        assertEquals(
            Texture.InternalFormat.RGBA8,
            GpuTextures.resolveUncompressedInternalFormat(
                colorSpace = TextureColorSpace.SRGB,
                useCompactRgb565 = false,
                supportsSrgb8A8 = false,
            ),
        )
        assertEquals(
            Texture.InternalFormat.RGBA8,
            GpuTextures.resolveUncompressedInternalFormat(
                colorSpace = TextureColorSpace.LINEAR,
                useCompactRgb565 = false,
                supportsSrgb8A8 = true,
            ),
        )
        assertEquals(
            Texture.InternalFormat.RGB565,
            GpuTextures.resolveUncompressedInternalFormat(
                colorSpace = TextureColorSpace.SRGB,
                useCompactRgb565 = true,
                supportsSrgb8A8 = true,
            ),
        )
        assertEquals(
            Texture.InternalFormat.RGB565,
            GpuTextures.resolveUncompressedInternalFormat(
                colorSpace = TextureColorSpace.SRGB,
                useCompactRgb565 = true,
                supportsSrgb8A8 = false,
            ),
        )
        assertEquals(
            Texture.InternalFormat.RGB565,
            GpuTextures.resolveUncompressedInternalFormat(
                colorSpace = TextureColorSpace.LINEAR,
                useCompactRgb565 = true,
                supportsSrgb8A8 = true,
            ),
        )
    }

    @Test
    fun mediaInternalFormatSelectsSrgb8A8WhenSupportedAndRgba8Otherwise() {
        assertEquals(
            Texture.InternalFormat.SRGB8_A8,
            GpuTextures.resolveMediaInternalFormat(
                colorSpace = TextureColorSpace.SRGB,
                supportsSrgb8A8 = true,
            ),
        )
        assertEquals(
            Texture.InternalFormat.RGBA8,
            GpuTextures.resolveMediaInternalFormat(
                colorSpace = TextureColorSpace.SRGB,
                supportsSrgb8A8 = false,
            ),
        )
        assertEquals(
            Texture.InternalFormat.RGBA8,
            GpuTextures.resolveMediaInternalFormat(
                colorSpace = TextureColorSpace.LINEAR,
                supportsSrgb8A8 = true,
            ),
        )
        assertEquals(
            Texture.InternalFormat.RGBA8,
            GpuTextures.resolveMediaInternalFormat(
                colorSpace = TextureColorSpace.LINEAR,
                supportsSrgb8A8 = false,
            ),
        )
    }

    @Test
    fun compressedFormatsSelectSrgbVariantsWhenSupportedAndFallBackToLinear() {
        assertEquals(
            Texture.InternalFormat.SRGB8_ALPHA8_ASTC_4x4,
            GpuTextures.filamentInternalFormat(TexturePixelFormat.ASTC_4X4, TextureColorSpace.SRGB) { true },
        )
        assertEquals(
            Texture.CompressedType.SRGB8_ALPHA8_ASTC_4x4,
            GpuTextures.filamentCompressedType(TexturePixelFormat.ASTC_4X4, TextureColorSpace.SRGB) { true },
        )
        assertEquals(
            Texture.InternalFormat.RGBA_ASTC_4x4,
            GpuTextures.filamentInternalFormat(TexturePixelFormat.ASTC_4X4, TextureColorSpace.SRGB) { false },
        )
        assertEquals(
            Texture.InternalFormat.ETC2_EAC_SRGBA8,
            GpuTextures.filamentInternalFormat(TexturePixelFormat.ETC2_EAC_RGBA8, TextureColorSpace.SRGB) { true },
        )
        assertEquals(
            Texture.CompressedType.ETC2_EAC_SRGBA8,
            GpuTextures.filamentCompressedType(TexturePixelFormat.ETC2_EAC_RGBA8, TextureColorSpace.SRGB) { true },
        )
        assertEquals(
            Texture.InternalFormat.ETC2_SRGB8,
            GpuTextures.filamentInternalFormat(TexturePixelFormat.ETC2_RGB8, TextureColorSpace.SRGB) { true },
        )
        assertEquals(
            Texture.CompressedType.ETC2_SRGB8,
            GpuTextures.filamentCompressedType(TexturePixelFormat.ETC2_RGB8, TextureColorSpace.SRGB) { true },
        )
        // Normal / MR maps pass LINEAR and always get linear compressed formats.
        assertEquals(
            Texture.InternalFormat.RGBA_ASTC_4x4,
            GpuTextures.filamentInternalFormat(TexturePixelFormat.ASTC_4X4, TextureColorSpace.LINEAR) { true },
        )
    }

    @Test
    fun compactRgb565EligibilityExcludesAlphaPreviewCompressedAndNonCompactableDataMaps() {
        val opaque = opaqueRgba(64, 64)
        assertTrue(
            GpuTextures.shouldUseCompactRgb565(
                data = opaque,
                colorSpace = TextureColorSpace.LINEAR,
                preferCompactOpaqueRgb565 = true,
                allowCompactRgb565 = true,
                supportsRgb565 = true,
            ),
        )
        // sRGB uploads are eligible for RGB565 compaction when allowCompactRgb565 is true
        // (lit shaders decode sRGB in-shader via uUseTexture = 2f / uUseEmissiveMap = 2f).
        assertTrue(
            GpuTextures.shouldUseCompactRgb565(
                data = opaque,
                colorSpace = TextureColorSpace.SRGB,
                preferCompactOpaqueRgb565 = true,
                allowCompactRgb565 = true,
                supportsRgb565 = true,
            ),
        )
        // sRGB uploads that opt out (projectors, terrain details) stay SRGB8_A8/RGBA8.
        assertFalse(
            GpuTextures.shouldUseCompactRgb565(
                data = opaque,
                colorSpace = TextureColorSpace.SRGB,
                preferCompactOpaqueRgb565 = true,
                allowCompactRgb565 = false,
                supportsRgb565 = true,
            ),
        )
        // Tangent-space normal maps are always excluded even if allowCompactRgb565 were true.
        val tangentNormal = TextureData(
            width = 64,
            height = 64,
            hasAlpha = false,
            levels = opaque.levels,
            usage = TextureUsage.TANGENT_NORMAL,
        )
        assertFalse(
            GpuTextures.shouldUseCompactRgb565(
                data = tangentNormal,
                colorSpace = TextureColorSpace.LINEAR,
                preferCompactOpaqueRgb565 = true,
                allowCompactRgb565 = true,
                supportsRgb565 = true,
            ),
        )
        // Disabled in FULL/BALANCED tiers.
        assertFalse(
            GpuTextures.shouldUseCompactRgb565(
                data = opaque,
                colorSpace = TextureColorSpace.LINEAR,
                preferCompactOpaqueRgb565 = false,
                allowCompactRgb565 = true,
                supportsRgb565 = true,
            ),
        )
        // Normal maps and metallic-roughness maps pass allowCompactRgb565 = false.
        assertFalse(
            GpuTextures.shouldUseCompactRgb565(
                data = opaque,
                colorSpace = TextureColorSpace.LINEAR,
                preferCompactOpaqueRgb565 = true,
                allowCompactRgb565 = false,
                supportsRgb565 = true,
            ),
        )
        // Hardware unsupported fallback.
        assertFalse(
            GpuTextures.shouldUseCompactRgb565(
                data = opaque,
                colorSpace = TextureColorSpace.LINEAR,
                preferCompactOpaqueRgb565 = true,
                allowCompactRgb565 = true,
                supportsRgb565 = false,
            ),
        )
        // Alpha textures cannot use RGB565.
        val withAlpha = TextureData(
            width = 64,
            height = 64,
            hasAlpha = true,
            levels = opaque.levels,
            isFullyTransparent = false,
            isPreviewMip = false,
        )
        assertFalse(
            GpuTextures.shouldUseCompactRgb565(
                data = withAlpha,
                colorSpace = TextureColorSpace.LINEAR,
                preferCompactOpaqueRgb565 = true,
                allowCompactRgb565 = true,
                supportsRgb565 = true,
            ),
        )
        // Preview mips stay RGBA8/SRGB8_A8.
        val preview = TextureData(
            width = 64,
            height = 64,
            hasAlpha = false,
            levels = opaque.levels,
            isFullyTransparent = false,
            isPreviewMip = true,
        )
        assertFalse(
            GpuTextures.shouldUseCompactRgb565(
                data = preview,
                colorSpace = TextureColorSpace.LINEAR,
                preferCompactOpaqueRgb565 = true,
                allowCompactRgb565 = true,
                supportsRgb565 = true,
            ),
        )
        // Block-compressed textures already use ASTC/ETC2.
        val compressed = TextureData(
            width = 8,
            height = 8,
            hasAlpha = false,
            levels = listOf(ByteArray(64)),
            pixelFormat = TexturePixelFormat.ASTC_4X4,
        )
        assertFalse(
            GpuTextures.shouldUseCompactRgb565(
                data = compressed,
                colorSpace = TextureColorSpace.LINEAR,
                preferCompactOpaqueRgb565 = true,
                allowCompactRgb565 = true,
                supportsRgb565 = true,
            ),
        )
    }

    @Test
    fun estimateGpuBytesHalvesVramAccountingForRgb565() {
        val data = opaqueRgba(256, 256)
        val rgbaBytes = GpuTextures.estimateGpuBytes(data, useCompactRgb565 = false)
        val rgb565Bytes = GpuTextures.estimateGpuBytes(data, useCompactRgb565 = true)
        assertEquals(TextureEviction.gpuBytes(data), rgbaBytes)
        assertEquals(TextureEviction.gpuBytesRgb565(data), rgb565Bytes)
        assertEquals(rgbaBytes / 2L, rgb565Bytes)
    }

    @Test
    fun rgb565DescriptorPacksTopDownAndRecyclesPooledSlabOnCallback() {
        // 2x2 bottom-up RGBA8:
        // bottom row (y=0 in bottom-up): red (255,0,0), green (0,255,0)
        // top row (y=1 in bottom-up): blue (0,0,255), white (255,255,255)
        val bottomUp = byteArrayOf(
            0xFF.toByte(), 0x00, 0x00, 0xFF.toByte(),
            0x00, 0xFF.toByte(), 0x00, 0xFF.toByte(),
            0x00, 0x00, 0xFF.toByte(), 0xFF.toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        )
        val data = TextureData(width = 2, height = 2, hasAlpha = false, levels = listOf(bottomUp))
        val pool = NativeBufferPool(minSlabBytes = 64, maxRetainedSlabBytes = 4096, maxTotalRetainedBytes = 8192)

        val descriptor = GpuTextures.createTopDownRgb565PixelBufferDescriptor(data, pool)
        assertEquals(Texture.Format.RGB, descriptor.format)
        assertEquals(Texture.Type.USHORT_565, descriptor.type)
        val storage = (descriptor.storage as ByteBuffer).duplicate().order(ByteOrder.nativeOrder())
        assertEquals(8, storage.remaining())
        // Top-down row 0 should be blue (0x001F), white (0xFFFF)
        assertEquals(0x001F, storage.short.toInt() and 0xFFFF)
        assertEquals(0xFFFF, storage.short.toInt() and 0xFFFF)
        // Top-down row 1 should be red (0xF800), green (0x07E0)
        assertEquals(0xF800, storage.short.toInt() and 0xFFFF)
        assertEquals(0x07E0, storage.short.toInt() and 0xFFFF)

        assertEquals(0L, pool.pooledBytes)
        descriptor.callback?.run()
        assertTrue(pool.pooledBytes >= 64L)
    }

    @Test
    fun mediaClearAndSubRectDescriptorsReusePooledSlabsWithZeroDirectAllocationsAfterWarmup() {
        val pool = NativeBufferPool(minSlabBytes = 64, maxRetainedSlabBytes = 4096, maxTotalRetainedBytes = 8192)
        val clear1 = GpuTextures.createMediaClearPixelBufferDescriptor(4, 4, 0xFF112233.toInt(), pool)
        val storage1 = (clear1.storage as ByteBuffer).duplicate()
        assertEquals(4 * 4 * 4, storage1.remaining())
        assertEquals(0x11.toByte(), storage1.get(0))
        assertEquals(0x22.toByte(), storage1.get(1))
        assertEquals(0x33.toByte(), storage1.get(2))
        assertEquals(0xFF.toByte(), storage1.get(3))
        clear1.callback?.run()
        val pooledAfterClear = pool.pooledBytes
        assertTrue(pooledAfterClear >= 64L)

        // Sub-rect update borrows and returns the same pooled slab.
        val frame = MediaFrame(
            textureWidth = 4,
            textureHeight = 4,
            dirtyX = 0,
            dirtyY = 0,
            dirtyWidth = 4,
            dirtyHeight = 4,
            rgba = ByteArray(4 * 4 * 4) { it.toByte() },
        )
        val sub1 = GpuTextures.createMediaSubRectPixelBufferDescriptor(frame, pool)
        assertEquals(0L, pool.pooledBytes)
        sub1.callback?.run()
        assertEquals(pooledAfterClear, pool.pooledBytes)
    }

    @Test
    fun uncompressedMipPlanEnablesGenMipmappableOnlyWhenFormatIsMipmappable() {
        val mipmappableMulti = GpuTextures.resolveUncompressedMipPlan(
            requestedLevels = 9,
            formatMipmappable = true,
        )
        assertEquals(9, mipmappableMulti.levels)
        assertEquals(Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE, mipmappableMulti.usage)
        assertTrue(mipmappableMulti.generateGpuMipmaps)

        val nonMipmappableMulti = GpuTextures.resolveUncompressedMipPlan(
            requestedLevels = 9,
            formatMipmappable = false,
        )
        assertEquals(1, nonMipmappableMulti.levels)
        assertEquals(Texture.Usage.DEFAULT, nonMipmappableMulti.usage)
        assertFalse(nonMipmappableMulti.generateGpuMipmaps)

        val singleLevel = GpuTextures.resolveUncompressedMipPlan(
            requestedLevels = 1,
            formatMipmappable = true,
        )
        assertEquals(1, singleLevel.levels)
        assertEquals(Texture.Usage.DEFAULT, singleLevel.usage)
        assertFalse(singleLevel.generateGpuMipmaps)

        val zeroRequested = GpuTextures.resolveUncompressedMipPlan(
            requestedLevels = 0,
            formatMipmappable = true,
        )
        assertEquals(1, zeroRequested.levels)
        assertEquals(Texture.Usage.DEFAULT, zeroRequested.usage)
        assertFalse(zeroRequested.generateGpuMipmaps)
    }

    @Test
    fun gpuTexturesHasZeroUnpooledAllocateDirectCalls() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world/GpuTextures.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world/GpuTextures.kt"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate GpuTextures.kt from ${File(".").absolutePath}")
        val src = file.readText()
        assertFalse(
            "GpuTextures.kt must borrow staging buffers from uploadStagingPool instead of ByteBuffer.allocateDirect",
            src.contains("ByteBuffer.allocateDirect("),
        )
    }

    @Test
    fun filamentMediaTextureDimensionsClampToActiveTierAndHardwareLimits() {
        assertEquals(
            256 to 256,
            GpuTextures.clampMediaTextureDimensions(
                width = 2048,
                height = 1024,
                tierMaxDimension = RenderTierPolicy.forTier(DeviceTier.CONSTRAINED).maxMediaTextureDimension,
                hardwareMaxTextureSize = 2048,
            ),
        )
        assertEquals(
            1024 to 512,
            GpuTextures.clampMediaTextureDimensions(
                width = 2048,
                height = 512,
                tierMaxDimension = RenderTierPolicy.forTier(DeviceTier.STANDARD).maxMediaTextureDimension,
                hardwareMaxTextureSize = 2048,
            ),
        )
        assertEquals(
            2048 to 2048,
            GpuTextures.clampMediaTextureDimensions(
                width = 4096,
                height = 2048,
                tierMaxDimension = RenderTierPolicy.forTier(DeviceTier.HIGH_END).maxMediaTextureDimension,
                hardwareMaxTextureSize = 2048,
            ),
        )
        // Hardware ceiling wins when lower than tier ceiling.
        assertEquals(
            512 to 512,
            GpuTextures.clampMediaTextureDimensions(
                width = 1024,
                height = 1024,
                tierMaxDimension = RenderTierPolicy.forTier(DeviceTier.HIGH_END).maxMediaTextureDimension,
                hardwareMaxTextureSize = 512,
            ),
        )
    }

    @Test
    fun filamentMediaSubRectValidationRejectsOverflowingDirtyRects() {
        val valid = MediaFrame(
            textureWidth = 256,
            textureHeight = 256,
            dirtyX = 64,
            dirtyY = 64,
            dirtyWidth = 128,
            dirtyHeight = 128,
            rgba = ByteArray(128 * 128 * 4),
        )
        assertTrue(GpuTextures.mediaSubRectFitsTexture(256, 256, valid))

        val overflow = MediaFrame(
            textureWidth = 512,
            textureHeight = 512,
            dirtyX = 200,
            dirtyY = 0,
            dirtyWidth = 128,
            dirtyHeight = 128,
            rgba = ByteArray(128 * 128 * 4),
        )
        assertFalse(GpuTextures.mediaSubRectFitsTexture(256, 256, overflow))
    }

    @Test
    fun requiresShaderSrgbDecodeIsTrueForEverySrgbFallbackAndFalseForHardwareSrgbOrLinear() {
        // Compressed ASTC/ETC2 fallbacks when hardware sRGB compressed formats are unavailable.
        val astcFallback = GpuTextures.filamentInternalFormat(TexturePixelFormat.ASTC_4X4, TextureColorSpace.SRGB) { false }
        val etc2RgbaFallback = GpuTextures.filamentInternalFormat(TexturePixelFormat.ETC2_EAC_RGBA8, TextureColorSpace.SRGB) { false }
        val etc2RgbFallback = GpuTextures.filamentInternalFormat(TexturePixelFormat.ETC2_RGB8, TextureColorSpace.SRGB) { false }
        assertTrue(GpuTextures.requiresShaderSrgbDecode(TextureColorSpace.SRGB, astcFallback))
        assertTrue(GpuTextures.requiresShaderSrgbDecode(TextureColorSpace.SRGB, etc2RgbaFallback))
        assertTrue(GpuTextures.requiresShaderSrgbDecode(TextureColorSpace.SRGB, etc2RgbFallback))

        // Uncompressed RGBA8, compacted RGB565, and media RGBA8 sRGB fallbacks.
        val uncompressedRgba8Fallback = GpuTextures.resolveUncompressedInternalFormat(
            colorSpace = TextureColorSpace.SRGB,
            useCompactRgb565 = false,
            supportsSrgb8A8 = false,
        )
        val uncompressedRgb565 = GpuTextures.resolveUncompressedInternalFormat(
            colorSpace = TextureColorSpace.SRGB,
            useCompactRgb565 = true,
            supportsSrgb8A8 = true,
        )
        val mediaRgba8Fallback = GpuTextures.resolveMediaInternalFormat(
            colorSpace = TextureColorSpace.SRGB,
            supportsSrgb8A8 = false,
        )
        assertTrue(GpuTextures.requiresShaderSrgbDecode(TextureColorSpace.SRGB, uncompressedRgba8Fallback))
        assertTrue(GpuTextures.requiresShaderSrgbDecode(TextureColorSpace.SRGB, uncompressedRgb565))
        assertTrue(GpuTextures.requiresShaderSrgbDecode(TextureColorSpace.SRGB, mediaRgba8Fallback))

        // Hardware sRGB formats decode on the GPU and must keep requiresShaderSrgbDecode false.
        assertFalse(GpuTextures.requiresShaderSrgbDecode(TextureColorSpace.SRGB, Texture.InternalFormat.SRGB8_A8))
        assertFalse(GpuTextures.requiresShaderSrgbDecode(TextureColorSpace.SRGB, Texture.InternalFormat.SRGB8_ALPHA8_ASTC_4x4))
        assertFalse(GpuTextures.requiresShaderSrgbDecode(TextureColorSpace.SRGB, Texture.InternalFormat.ETC2_EAC_SRGBA8))
        assertFalse(GpuTextures.requiresShaderSrgbDecode(TextureColorSpace.SRGB, Texture.InternalFormat.ETC2_SRGB8))

        // Linear data textures (normal, metallic-roughness, occlusion, linear media) never decode sRGB.
        for (format in listOf(
            Texture.InternalFormat.RGBA8,
            Texture.InternalFormat.RGB565,
            Texture.InternalFormat.RG8,
            Texture.InternalFormat.RGBA_ASTC_4x4,
            Texture.InternalFormat.ETC2_EAC_RGBA8,
            Texture.InternalFormat.ETC2_RGB8,
        )) {
            assertFalse(GpuTextures.requiresShaderSrgbDecode(TextureColorSpace.LINEAR, format))
        }
    }

    @Test
    fun buildUploadedGpuTexturePreservesNonSquareHeightAndShaderSrgbDecodeFlag() {
        val unsafeField = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null) as Unsafe
        val dummyTexture = unsafe.allocateInstance(Texture::class.java) as Texture
        val nonSquare = TextureData(
            width = 512,
            height = 128,
            hasAlpha = true,
            levels = listOf(ByteArray(512 * 128 * 4)),
            isFullyTransparent = false,
            isPreviewMip = false,
            targetMaxDimension = 512,
            pixelFormat = TexturePixelFormat.RGBA8,
        )

        val uploaded = GpuTextures.buildUploadedGpuTexture(
            texture = dummyTexture,
            data = nonSquare,
            requiresShaderSrgbDecode = true,
        )
        assertSame(dummyTexture, uploaded.texture)
        assertEquals(512, uploaded.width)
        assertEquals(128, uploaded.height)
        assertTrue(uploaded.requiresShaderSrgbDecode)
        assertTrue(uploaded.hasAlpha)

        val srgbMediaView = GpuTextures.resolveMediaTextureView(uploaded, TextureColorSpace.SRGB)
        assertSame(uploaded, srgbMediaView)
        assertTrue(srgbMediaView.requiresShaderSrgbDecode)

        val linearMediaView = GpuTextures.resolveMediaTextureView(uploaded, TextureColorSpace.LINEAR)
        assertSame(dummyTexture, linearMediaView.texture)
        assertEquals(512, linearMediaView.width)
        assertEquals(128, linearMediaView.height)
        assertFalse(linearMediaView.requiresShaderSrgbDecode)
    }

    @Test
    fun resolveGpuMipmapSupportGatesOffMipmapsWhenBackendDisallowsGpuGeneration() {
        assertTrue(
            GpuTextures.resolveGpuMipmapSupport(
                allowGpuMipmapGeneration = true,
                formatMipmappable = true,
            ),
        )
        assertFalse(
            GpuTextures.resolveGpuMipmapSupport(
                allowGpuMipmapGeneration = true,
                formatMipmappable = false,
            ),
        )
        assertFalse(
            "Software OpenGL ES gate must disable GPU mipmap generation even when driver reports format mipmappable",
            GpuTextures.resolveGpuMipmapSupport(
                allowGpuMipmapGeneration = false,
                formatMipmappable = true,
            ),
        )
        assertFalse(
            GpuTextures.resolveGpuMipmapSupport(
                allowGpuMipmapGeneration = false,
                formatMipmappable = false,
            ),
        )

        val gatedTerrainPlan = resolveTerrainPbrArrayMipPlan(
            dim = TERRAIN_PBR_ARRAY_DIMENSION_CONSTRAINED,
            supportsRgba8Mipmaps = GpuTextures.resolveGpuMipmapSupport(
                allowGpuMipmapGeneration = false,
                formatMipmappable = true,
            ),
        )
        assertEquals(1, gatedTerrainPlan.levels)
        assertFalse(gatedTerrainPlan.generateGpuMipmaps)
        assertEquals(Texture.Usage.DEFAULT, gatedTerrainPlan.usage)
    }
}
