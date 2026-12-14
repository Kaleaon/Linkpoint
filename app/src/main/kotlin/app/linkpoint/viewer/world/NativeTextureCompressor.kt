package app.linkpoint.viewer.world

import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TexturePixelFormat

/**
 * JNI bridge to `liblinkpoint_texcomp.so` providing fast C++17 / ARM NEON block compression
 * for ASTC 4x4, ETC2 EAC RGBA8, and ETC2 RGB8 mip chains on background decode workers.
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
    ): List<ByteArray>? {
        if (!libraryLoaded || !format.isCompressed || width <= 0 || height <= 0) return null
        val levels = runCatching {
            nativeCompressMipChain(rgbaTopDown, width, height, format.wireId.toInt())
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
    ): Array<ByteArray>?
}
