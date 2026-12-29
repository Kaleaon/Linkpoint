package app.linkpoint.core.image

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Semantic usage of a texture, controlling mipmap filtering math, normal-map encoding,
 * and disk/GPU cache isolation when a single UUID is referenced in multiple material slots.
 */
enum class TextureUsage(
    /** Short identifier embedded in compressed disk-cache keys. */
    val cacheTag: String,
    /** Stable wire ID passed across JNI and stored in [CompressedTextureCacheCodec] headers. */
    val wireId: Byte,
) {
    /** sRGB color texture (lit base-color, emissive, spot-projector): sRGB-to-linear mip filtering. */
    SRGB_COLOR(cacheTag = "srgb", wireId = 0),

    /** Linear data or unlit color texture (metallic-roughness, HUD, unlit): fast linear box mips. */
    LINEAR_DATA(cacheTag = "lin", wireId = 1),

    /** Tangent-space normal map: renormalized mip vectors, routed to RG8 (opaque) or RGBA8 (alpha). */
    TANGENT_NORMAL(cacheTag = "norm", wireId = 2),

    /** Tangent-space normal map derived from diffuse luminance (`BUMP_BRIGHTNESS`): 128px max top-down normal mip chain. */
    LUMINANCE_BUMP_BRIGHTNESS(cacheTag = "lumb", wireId = 3),

    /** Tangent-space normal map derived from inverted diffuse luminance (`BUMP_DARKNESS`): 128px max top-down normal mip chain. */
    LUMINANCE_BUMP_DARKNESS(cacheTag = "lumd", wireId = 4),
    ;

    /** True when this role derives a tangent-space normal map from diffuse luminance. */
    val isLuminanceBump: Boolean
        get() = this == LUMINANCE_BUMP_BRIGHTNESS || this == LUMINANCE_BUMP_DARKNESS

    /** True when this role represents a tangent-space normal map (authored or luminance-derived). */
    val isTangentNormalMap: Boolean
        get() = this == TANGENT_NORMAL || isLuminanceBump

    companion object {
        fun fromWireId(wireId: Byte): TextureUsage? = entries.firstOrNull { it.wireId == wireId }
    }
}

/**
 * Pixel/block storage format of [TextureData.levels].
 *
 * Uncompressed [RGBA8] stores 4 bytes/texel (bottom-up for standard uploads, or top-down for
 * pre-renormalized normal mip chains). [RG8] stores 2 bytes/texel top-down (X/Y tangent normal
 * channels with Z reconstructed in the lit shader). Hardware block-compressed formats store
 * top-down 4x4 blocks ready for direct Filament `Texture.setImage(..., CompressedType)` upload
 * with a complete mip chain.
 */
enum class TexturePixelFormat(
    /** Short identifier embedded in compressed disk-cache keys. */
    val cacheTag: String,
    /** Stable wire format ID stored in [CompressedTextureCacheCodec] headers. */
    val wireId: Byte,
    /** Bytes per compressed block (0 for uncompressed per-texel formats). */
    val blockBytes: Int,
    /** Block width in texels (1 for uncompressed). */
    val blockWidth: Int,
    /** Block height in texels (1 for uncompressed). */
    val blockHeight: Int,
) {
    RGBA8(cacheTag = "rgba8", wireId = 0, blockBytes = 0, blockWidth = 1, blockHeight = 1),
    ASTC_4X4(cacheTag = "astc4x4", wireId = 1, blockBytes = 16, blockWidth = 4, blockHeight = 4),
    ETC2_EAC_RGBA8(cacheTag = "etc2rgba8", wireId = 2, blockBytes = 16, blockWidth = 4, blockHeight = 4),
    ETC2_RGB8(cacheTag = "etc2rgb8", wireId = 3, blockBytes = 8, blockWidth = 4, blockHeight = 4),
    RG8(cacheTag = "rg8", wireId = 4, blockBytes = 0, blockWidth = 1, blockHeight = 1),
    ;

    val isCompressed: Boolean get() = blockBytes > 0

    /** Exact GPU byte size of a single mip level with dimensions [width] x [height]. */
    fun mipLevelBytes(width: Int, height: Int): Long {
        val w = width.coerceAtLeast(1).toLong()
        val h = height.coerceAtLeast(1).toLong()
        if (!isCompressed) {
            val bytesPerPixel = if (this == RG8) 2L else 4L
            return w * h * bytesPerPixel
        }
        val blocksX = (w + blockWidth - 1L) / blockWidth
        val blocksY = (h + blockHeight - 1L) / blockHeight
        return blocksX * blocksY * blockBytes.toLong()
    }

    companion object {
        fun fromWireId(wireId: Byte): TexturePixelFormat? = entries.firstOrNull { it.wireId == wireId }
    }
}

/**
 * Hardware-supported compressed texture target pair probed once at renderer startup.
 *
 * [opaqueFormat] is selected for textures with no alpha channel (e.g. [TexturePixelFormat.ASTC_4X4]
 * or [TexturePixelFormat.ETC2_RGB8]); [alphaFormat] is selected for textures with alpha
 * (e.g. [TexturePixelFormat.ASTC_4X4] or [TexturePixelFormat.ETC2_EAC_RGBA8]).
 */
data class TextureCompressionProfile(
    val opaqueFormat: TexturePixelFormat,
    val alphaFormat: TexturePixelFormat,
) {
    val isEnabled: Boolean get() = opaqueFormat.isCompressed || alphaFormat.isCompressed

    fun formatFor(hasAlpha: Boolean): TexturePixelFormat = if (hasAlpha) alphaFormat else opaqueFormat

    val cacheKeySuffix: String get() = "${opaqueFormat.cacheTag}_${alphaFormat.cacheTag}"

    companion object {
        val UNCOMPRESSED = TextureCompressionProfile(
            opaqueFormat = TexturePixelFormat.RGBA8,
            alphaFormat = TexturePixelFormat.RGBA8,
        )
    }
}

/**
 * Pluggable block compressor (backed by native C++/NEON `liblinkpoint_texcomp.so` on Android)
 * that converts top-down RGBA8 level-0 pixels into a full mip pyramid down to 1x1 according
 * to [TextureUsage].
 */
fun interface TextureBlockCompressor {
    /**
     * Compress or pack top-down [rgbaTopDown] (`width * height * 4` bytes) into a complete mip
     * pyramid (level 0 down to 1x1) in [format] using [usage]-appropriate mipmap filtering.
     * Returns `null` if [format] is unsupported or native compression is unavailable, allowing
     * callers to fall back cleanly.
     */
    fun compressMipChain(
        rgbaTopDown: ByteArray,
        width: Int,
        height: Int,
        format: TexturePixelFormat,
        usage: TextureUsage,
    ): List<ByteArray>?
}

/**
 * Versioned binary serializer for disk-cached pre-built mip chains (block-compressed ASTC/ETC2
 * and pre-renormalized RG8/RGBA8 tangent-space normal maps).
 *
 * Header layout (20 bytes, little-endian):
 * - `[0..3]` magic `"LPTC"` (`0x4354504C`)
 * - `[4..5]` format/encoder version (`FORMAT_VERSION`)
 * - `[6]` [TexturePixelFormat.wireId]
 * - `[7]`    flags (`bit 0 = hasAlpha`, `bit 1 = isFullyTransparent`, `bit 2 = isPreviewMip`,
 *            `bits 3..5 = TextureUsage.wireId`)
 * - `[8..11]` width
 * - `[12..15]` height
 * - `[16..19]` mip level count
 * Followed by `levelCount` entries of `[4-byte byteLength][raw mip level bytes]`.
 */
object CompressedTextureCacheCodec {
    /** Bump whenever encoder settings or binary layout change so old disk entries invalidate cleanly. */
    const val FORMAT_VERSION: Short = 3
    const val CACHE_VERSION_TAG: String = "v3"

    private const val MAGIC: Int = 0x4354504C // "LPTC"
    private const val HEADER_BYTES: Int = 20
    private const val FLAG_HAS_ALPHA: Int = 1 shl 0
    private const val FLAG_FULLY_TRANSPARENT: Int = 1 shl 1
    private const val FLAG_IS_PREVIEW_MIP: Int = 1 shl 2
    private const val FLAG_USAGE_SHIFT: Int = 3
    private const val FLAG_USAGE_MASK: Int = 0x07
    private const val MAX_DIMENSION: Int = 16384
    private const val MAX_LEVELS: Int = 16

    fun isCacheableMipChain(data: TextureData): Boolean = data.pixelFormat.isCompressed ||
        data.pixelFormat == TexturePixelFormat.RG8 ||
        (data.usage.isTangentNormalMap && data.isTopDown)

    fun encode(data: TextureData): ByteArray? {
        if (!isCacheableMipChain(data) || data.levels.isEmpty()) return null
        if (data.width <= 0 || data.height <= 0 || data.levels.size > MAX_LEVELS) return null
        var payloadBytes = HEADER_BYTES
        for (level in data.levels) {
            payloadBytes += 4 + level.size
        }
        val out = ByteArray(payloadBytes)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(MAGIC)
        buf.putShort(FORMAT_VERSION)
        buf.put(data.pixelFormat.wireId)
        var flags = 0
        if (data.hasAlpha) flags = flags or FLAG_HAS_ALPHA
        if (data.isFullyTransparent) flags = flags or FLAG_FULLY_TRANSPARENT
        if (data.isPreviewMip) flags = flags or FLAG_IS_PREVIEW_MIP
        flags = flags or ((data.usage.wireId.toInt() and FLAG_USAGE_MASK) shl FLAG_USAGE_SHIFT)
        buf.put(flags.toByte())
        buf.putInt(data.width)
        buf.putInt(data.height)
        buf.putInt(data.levels.size)
        for (level in data.levels) {
            buf.putInt(level.size)
            buf.put(level)
        }
        return out
    }

    fun decode(bytes: ByteArray, targetMaxDimension: Int): TextureData? {
        if (bytes.size < HEADER_BYTES) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buf.getInt() != MAGIC) return null
        if (buf.getShort() != FORMAT_VERSION) return null
        val format = TexturePixelFormat.fromWireId(buf.get()) ?: return null
        val flags = buf.get().toInt() and 0xFF
        val usageWireId = ((flags ushr FLAG_USAGE_SHIFT) and FLAG_USAGE_MASK).toByte()
        val usage = TextureUsage.fromWireId(usageWireId) ?: return null
        val validFormatForCache = format.isCompressed ||
            format == TexturePixelFormat.RG8 ||
            (format == TexturePixelFormat.RGBA8 && usage.isTangentNormalMap)
        if (!validFormatForCache) return null
        val width = buf.getInt()
        val height = buf.getInt()
        val levelCount = buf.getInt()
        if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION) return null
        if (levelCount <= 0 || levelCount > MAX_LEVELS) return null

        val levels = ArrayList<ByteArray>(levelCount)
        var lw = width
        var lh = height
        for (i in 0 until levelCount) {
            if (buf.remaining() < 4) return null
            val len = buf.getInt()
            val expectedLen = format.mipLevelBytes(lw, lh)
            if (len <= 0 || len.toLong() != expectedLen || buf.remaining() < len) return null
            val level = ByteArray(len)
            buf.get(level)
            levels += level
            lw = (lw / 2).coerceAtLeast(1)
            lh = (lh / 2).coerceAtLeast(1)
        }
        if (buf.hasRemaining()) return null

        return TextureData(
            width = width,
            height = height,
            hasAlpha = (flags and FLAG_HAS_ALPHA) != 0,
            levels = levels,
            isFullyTransparent = (flags and FLAG_FULLY_TRANSPARENT) != 0,
            isPreviewMip = (flags and FLAG_IS_PREVIEW_MIP) != 0,
            targetMaxDimension = targetMaxDimension,
            pixelFormat = format,
            usage = usage,
            isTopDown = true,
        )
    }
}
