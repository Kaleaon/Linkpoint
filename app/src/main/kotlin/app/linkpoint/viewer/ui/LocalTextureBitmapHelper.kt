package app.linkpoint.viewer.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import app.linkpoint.core.image.LocalTextureEntry
import app.linkpoint.core.image.LocalTextureRegistry
import app.linkpoint.core.image.TextureData
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Android bitmap preparation helpers for CameraX texture capture and session-scoped Local Textures.
 *
 * Enforces tier-scoped power-of-two dimension caps (`<= registry.maxDimension`) and bounded input
 * stream limits before GPU upload or lazy JPEG2000/PNG encoding.
 */
internal object LocalTextureBitmapHelper {

    /** Maximum raw input stream size accepted on standard/high-end devices (32 MiB). */
    const val MAX_INPUT_STREAM_BYTES: Long = 32L * 1024L * 1024L

    /** Maximum raw input stream size accepted on constrained devices (16 MiB). */
    const val CONSTRAINED_MAX_INPUT_STREAM_BYTES: Long = 16L * 1024L * 1024L

    /** Resolve the bounded input stream limit for the active [maxDimension] tier cap. */
    fun maxInputBytesForDimension(maxDimension: Int): Long = if (maxDimension <= 256) {
        CONSTRAINED_MAX_INPUT_STREAM_BYTES
    } else {
        MAX_INPUT_STREAM_BYTES
    }

    /**
     * Compute a power-of-two [BitmapFactory.Options.inSampleSize] that subsamples a source image
     * of `(width, height)` directly toward [maxDimension] without under-sampling below it.
     */
    fun computeSubsampleSize(width: Int, height: Int, maxDimension: Int): Int {
        val target = maxDimension.coerceIn(1, LocalTextureRegistry.MAX_DIMENSION)
        var sampleSize = 1
        while ((width / (sampleSize * 2)) >= target || (height / (sampleSize * 2)) >= target) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private class BoundedInputStream(
        input: InputStream,
        private val maxBytes: Long,
    ) : FilterInputStream(input) {
        private var bytesRead: Long = 0L
        var exceededLimit: Boolean = false
            private set

        override fun read(): Int {
            if (bytesRead >= maxBytes) {
                exceededLimit = true
                throw IOException("Input stream exceeds $maxBytes byte limit")
            }
            val value = super.read()
            if (value != -1) {
                bytesRead += 1L
            }
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            val remaining = maxBytes - bytesRead
            if (remaining <= 0L) {
                exceededLimit = true
                throw IOException("Input stream exceeds $maxBytes byte limit")
            }
            val toRead = minOf(len.toLong(), remaining + 1L).toInt()
            val count = super.read(b, off, toRead)
            if (count > 0) {
                bytesRead += count.toLong()
                if (bytesRead > maxBytes) {
                    exceededLimit = true
                    throw IOException("Input stream exceeds $maxBytes byte limit")
                }
            }
            return count
        }

        override fun skip(n: Long): Long {
            if (n <= 0L) return 0L
            val remaining = maxBytes - bytesRead
            if (remaining <= 0L) {
                exceededLimit = true
                throw IOException("Input stream exceeds $maxBytes byte limit")
            }
            val skipped = super.skip(minOf(n, remaining + 1L))
            if (skipped > 0L) {
                bytesRead += skipped
                if (bytesRead > maxBytes) {
                    exceededLimit = true
                    throw IOException("Input stream exceeds $maxBytes byte limit")
                }
            }
            return skipped
        }
    }

    /**
     * Center-crop [source] to a 1:1 square (after optional [rotationDegrees]) and scale to the
     * nearest power-of-two dimension capped at [maxDimension] (`<= 1024 px`) in a single
     * [Bitmap.Config.ARGB_8888] destination bitmap allocation.
     */
    fun cropSquareAndScalePot(
        source: Bitmap,
        rotationDegrees: Int = 0,
        maxDimension: Int = LocalTextureRegistry.MAX_DIMENSION,
    ): Bitmap {
        val side = min(source.width, source.height).coerceAtLeast(1)
        val clampedCap = maxDimension.coerceIn(1, LocalTextureRegistry.MAX_DIMENSION)
        val (targetDim, _) = app.linkpoint.core.image.J2kEncoder.computeTargetDimensions(
            width = side,
            height = side,
            maxDimension = clampedCap,
            resizeToPowerOfTwo = true,
        )
        val scale = targetDim.toFloat() / side.toFloat()
        val matrix = Matrix().apply {
            val _ = postTranslate(-source.width / 2f, -source.height / 2f)
            val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
            if (normalizedRotation != 0) {
                val _ = postRotate(normalizedRotation.toFloat())
            }
            val _ = postScale(scale, scale)
            val _ = postTranslate(targetDim / 2f, targetDim / 2f)
        }
        val dst = createBitmap(targetDim, targetDim, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        Canvas(dst).drawBitmap(source, matrix, paint)
        return dst
    }

    /**
     * Resize [source] to power-of-two dimensions (`<= maxDimension` per axis) preserving aspect
     * ratio as closely as power-of-two allows, returning an ARGB_8888 bitmap.
     */
    fun scaleToPowerOfTwo(
        source: Bitmap,
        maxDimension: Int = LocalTextureRegistry.MAX_DIMENSION,
    ): Bitmap {
        val clampedCap = maxDimension.coerceIn(1, LocalTextureRegistry.MAX_DIMENSION)
        val (targetW, targetH) = app.linkpoint.core.image.J2kEncoder.computeTargetDimensions(
            width = source.width,
            height = source.height,
            maxDimension = clampedCap,
            resizeToPowerOfTwo = true,
        )
        val scaled = if (source.width == targetW && source.height == targetH) {
            source
        } else {
            source.scale(targetW, targetH, filter = true)
        }
        return if (scaled.config == Bitmap.Config.ARGB_8888) {
            if (scaled === source) scaled.copy(Bitmap.Config.ARGB_8888, false) else scaled
        } else {
            scaled.copy(Bitmap.Config.ARGB_8888, false).also {
                if (scaled !== source && !scaled.isRecycled) scaled.recycle()
            }
        }
    }

    /**
     * Convert an ARGB_8888 [bitmap] into Second Life bottom-up RGBA8 bytes (`v = 0` at row 0)
     * capped at [registry]'s active tier `maxDimension` and register it without pinning a
     * duplicate resident PNG byte array in JVM heap (PNG bytes are encoded lazily on upload).
     */
    fun registerBitmap(
        registry: LocalTextureRegistry,
        bitmap: Bitmap,
        displayName: String,
        maxDimension: Int = registry.maxDimension,
    ): Pair<LocalTextureEntry, List<java.util.UUID>> {
        val effectiveMax = maxDimension.coerceIn(1, registry.maxDimension)
        val potBitmap = scaleToPowerOfTwo(bitmap, maxDimension = effectiveMax)
        try {
            val w = potBitmap.width
            val h = potBitmap.height
            val argb = IntArray(w * h)
            potBitmap.getPixels(argb, 0, w, 0, 0, w, h)
            val rgbaBottomUp = ByteArray(w * h * 4)
            var hasAlpha = false
            for (y in 0 until h) {
                val srcRow = (h - 1 - y) * w
                val dstRow = y * w
                for (x in 0 until w) {
                    val p = argb[srcRow + x]
                    val a = (p ushr 24) and 0xFF
                    if (a < 255) hasAlpha = true
                    val outIdx = (dstRow + x) * 4
                    rgbaBottomUp[outIdx] = ((p ushr 16) and 0xFF).toByte()
                    rgbaBottomUp[outIdx + 1] = ((p ushr 8) and 0xFF).toByte()
                    rgbaBottomUp[outIdx + 2] = (p and 0xFF).toByte()
                    rgbaBottomUp[outIdx + 3] = a.toByte()
                }
            }
            return registry.register(
                displayName = displayName,
                width = w,
                height = h,
                rgbaBottomUp = rgbaBottomUp,
                hasAlpha = hasAlpha,
                pngBytes = ByteArray(0),
            )
        } finally {
            if (!potBitmap.isRecycled) potBitmap.recycle()
        }
    }

    /**
     * Decode a user-picked [uri] safely with bounded stream size and tier-aware subsampling,
     * then register it in [registry]. Returns `null` if the stream exceeds [maxInputBytes] or
     * cannot be decoded.
     */
    fun registerUri(
        context: Context,
        registry: LocalTextureRegistry,
        uri: Uri,
        displayName: String,
        maxInputBytes: Long = maxInputBytesForDimension(registry.maxDimension),
    ): Pair<LocalTextureEntry, List<java.util.UUID>>? {
        val safeMaxInputBytes = maxInputBytes.coerceAtLeast(1L)
        val resolver = context.contentResolver
        val declaredLength = runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        if (declaredLength > safeMaxInputBytes) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsExceeded = resolver.openInputStream(uri)?.use { stream ->
            val bounded = BoundedInputStream(stream, safeMaxInputBytes)
            val _ = runCatching { val _ = BitmapFactory.decodeStream(bounded, null, bounds) }
            bounded.exceededLimit
        } ?: return null
        if (boundsExceeded || bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val tierMaxDim = registry.maxDimension.coerceIn(1, LocalTextureRegistry.MAX_DIMENSION)
        val sampleSize = computeSubsampleSize(bounds.outWidth, bounds.outHeight, tierMaxDim)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var decodeExceeded = false
        val decoded = resolver.openInputStream(uri)?.use { stream ->
            val bounded = BoundedInputStream(stream, safeMaxInputBytes)
            val bmp = runCatching { BitmapFactory.decodeStream(bounded, null, decodeOpts) }.getOrNull()
            decodeExceeded = bounded.exceededLimit
            bmp
        } ?: return null
        if (decodeExceeded) {
            if (!decoded.isRecycled) decoded.recycle()
            return null
        }

        val orientationDeg = runCatching {
            resolver.openInputStream(uri)?.use { exifStream ->
                val bounded = BoundedInputStream(exifStream, safeMaxInputBytes)
                when (ExifInterface(bounded).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        }.getOrDefault(0)

        val oriented = if (orientationDeg != 0) {
            val matrix = Matrix().apply { postRotate(orientationDeg.toFloat()) }
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                if (!decoded.isRecycled) decoded.recycle()
            }
        } else {
            decoded
        }
        return try {
            registerBitmap(registry, oriented, displayName, maxDimension = tierMaxDim)
        } finally {
            if (!oriented.isRecycled) oriented.recycle()
        }
    }

    /**
     * Rasterize a small UI thumbnail directly from [entry]'s resident RGBA8 mip chain sized to
     * [targetSizePx] (intended for off-main-thread execution on `Dispatchers.Default`).
     */
    fun createThumbnailBitmap(
        entry: LocalTextureEntry,
        targetSizePx: Int,
    ): Bitmap? {
        val data = entry.textureData
        val levels = data.levels
        if (levels.isEmpty() || data.width <= 0 || data.height <= 0) return null
        val safeTarget = targetSizePx.coerceAtLeast(1)

        // Pick the smallest mip level whose longest side is >= safeTarget (or level 0 if smaller).
        var chosenIdx = 0
        var chosenW = data.width
        var chosenH = data.height
        var lw = data.width
        var lh = data.height
        for (idx in levels.indices) {
            if (max(lw, lh) >= safeTarget && levels[idx].size >= lw * lh * 4) {
                chosenIdx = idx
                chosenW = lw
                chosenH = lh
            }
            lw = max(1, lw / 2)
            lh = max(1, lh / 2)
        }
        val baseBmp = rgbaBytesToBitmap(
            rgba = levels[chosenIdx],
            width = chosenW,
            height = chosenH,
            isTopDown = data.isTopDown,
        ) ?: return null

        val maxSide = max(chosenW, chosenH)
        if (maxSide <= safeTarget) return baseBmp
        val scaledW = max(1, (chosenW * safeTarget) / maxSide)
        val scaledH = max(1, (chosenH * safeTarget) / maxSide)
        return baseBmp.scale(scaledW, scaledH, filter = true).also {
            if (!baseBmp.isRecycled) baseBmp.recycle()
        }
    }

    /**
     * Lazily encode the base RGBA8 level of [textureData] to PNG bytes when promoting a local
     * texture into Upload Studio.
     */
    fun encodeTextureDataToPngBytes(textureData: TextureData): ByteArray {
        val base = textureData.levels.firstOrNull() ?: return ByteArray(0)
        val bmp = rgbaBytesToBitmap(
            rgba = base,
            width = textureData.width,
            height = textureData.height,
            isTopDown = textureData.isTopDown,
        ) ?: return ByteArray(0)
        return try {
            encodeBitmapToPngBytes(bmp)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun rgbaBytesToBitmap(
        rgba: ByteArray,
        width: Int,
        height: Int,
        isTopDown: Boolean,
    ): Bitmap? {
        if (width <= 0 || height <= 0 || rgba.size < width * height * 4) return null
        val argb = IntArray(width * height)
        for (y in 0 until height) {
            val srcRow = if (isTopDown) y else (height - 1 - y)
            val srcBase = srcRow * width * 4
            val dstBase = y * width
            for (x in 0 until width) {
                val idx = srcBase + x * 4
                val r = rgba[idx].toInt() and 0xFF
                val g = rgba[idx + 1].toInt() and 0xFF
                val b = rgba[idx + 2].toInt() and 0xFF
                val a = rgba[idx + 3].toInt() and 0xFF
                argb[dstBase + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return createBitmap(width, height).apply {
            setPixels(argb, 0, width, 0, 0, width, height)
        }
    }

    /** Compress a prepared [bitmap] to PNG bytes for feeding into Upload Studio's J2K encoder. */
    fun encodeBitmapToPngBytes(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        val _ = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }
}
