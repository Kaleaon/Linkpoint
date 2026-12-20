package app.linkpoint.viewer.world

import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kException
import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.image.J2kNativeDecoder

/**
 * JNI bridge to `liblinkpoint_j2k.so` providing fast native OpenJPEG JPEG 2000 decoding
 * with native `discardLevels` (`cp_reduce`) and pre-allocation `maxSourcePixels` enforcement.
 *
 * Gracefully degrades to unavailable on host JVM unit tests where native Android `.so`
 * libraries are not loaded, allowing [J2kDecoder] to fall back transparently to pure Kotlin.
 */
object NativeJ2kDecoder : J2kNativeDecoder {
    private const val STATUS_OK = 0
    private const val STATUS_IMAGE_TOO_LARGE = 2

    private val libraryLoaded: Boolean = runCatching {
        System.loadLibrary("linkpoint_j2k")
        true
    }.getOrDefault(false)

    val isAvailable: Boolean
        get() = libraryLoaded && runCatching { nativeIsAvailable() }.getOrDefault(false)

    /**
     * Install this native OpenJPEG backend into [J2kDecoder] when `liblinkpoint_j2k.so`
     * is available on the current runtime. Returns `true` if installed.
     */
    fun installIfAvailable(): Boolean {
        if (!isAvailable) return false
        J2kDecoder.installNativeDecoder(this)
        return true
    }

    override fun decode(
        bytes: ByteArray,
        discardLevels: Int,
        maxSourcePixels: Long,
    ): J2kImage? {
        if (!libraryLoaded || bytes.isEmpty()) return null
        val meta = IntArray(4)
        val pixels = runCatching {
            nativeDecode(
                j2kBytes = bytes,
                discardLevels = discardLevels.coerceAtLeast(0),
                maxSourcePixels = maxSourcePixels.coerceAtLeast(1L),
                outMeta = meta,
            )
        }.getOrNull()
        val status = meta[0]
        if (status == STATUS_IMAGE_TOO_LARGE) {
            throw J2kException("Image is too large")
        }
        if (status != STATUS_OK || pixels == null) return null
        val width = meta[1]
        val height = meta[2]
        val components = meta[3]
        if (width <= 0 || height <= 0 || components !in 1..4) return null
        val expectedBytes = width.toLong() * height.toLong() * components.toLong()
        if (pixels.size.toLong() != expectedBytes) return null
        return J2kImage(width = width, height = height, components = components, data = pixels)
    }

    @JvmStatic
    private external fun nativeIsAvailable(): Boolean

    @JvmStatic
    private external fun nativeDecode(
        j2kBytes: ByteArray,
        discardLevels: Int,
        maxSourcePixels: Long,
        outMeta: IntArray,
    ): ByteArray?
}
