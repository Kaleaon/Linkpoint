package app.linkpoint.viewer.world

import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage

/**
 * JNI bridge to `liblinkpoint_texcomp.so` providing fast C++17 / ARM NEON block compression
 * for ASTC 4x4, ETC2 EAC RGBA8, and ETC2 RGB8 mip chains, plus usage-aware sRGB and
 * renormalized tangent-space normal mip generation on background decode workers.
 *
 * Gracefully degrades to unavailable on host JVM unit tests where native Android `.so`
 * libraries are not loaded.
 */
object NativeTextureCompressor : TextureBlockCompressor {
    private val libraryLoaded: Boolean = runCatching {
        System.loadLibrary("linkpoint_texcomp")
        true
    }.getOrDefault(false)

    val isAvailable: Boolean
        get() = libraryLoaded && runCatching { nativeIsAvailable() }.getOrDefault(false)

    override fun compressMipChain(
        rgbaTopDown: ByteArray,
        width: Int,
        height: Int,
        format: TexturePixelFormat,
        usage: TextureUsage,
    ): List<ByteArray>? {
        if (!libraryLoaded || width <= 0 || height <= 0) return null
        val pixelCount = width.toLong() * height.toLong()
        if (pixelCount > Int.MAX_VALUE.toLong() / 4L) return null
        val expectedRgbaBytes = pixelCount * 4L
        if (rgbaTopDown.size.toLong() < expectedRgbaBytes) return null
        if (usage == TextureUsage.TANGENT_NORMAL) {
            if (format.isCompressed) return null
        } else if (!format.isCompressed) {
            return null
        }
        val levels = runCatching {
            nativeCompressMipChain(rgbaTopDown, width, height, format.wireId.toInt(), usage.wireId.toInt())
        }.getOrNull() ?: return null
        if (levels.isEmpty()) return null
        return levels.asList()
    }

    @JvmStatic
    private external fun nativeIsAvailable(): Boolean

    @JvmStatic
    private external fun nativeCompressMipChain(
        rgbaTopDown: ByteArray,
        width: Int,
        height: Int,
        formatWireId: Int,
        usageWireId: Int,
    ): Array<ByteArray>?
}
