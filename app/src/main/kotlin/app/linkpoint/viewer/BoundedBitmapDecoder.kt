package app.linkpoint.viewer

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Shared two-pass [BitmapFactory] decoder that reads image bounds with `inJustDecodeBounds = true`,
 * computes a power-of-two [BitmapFactory.Options.inSampleSize] for a requested pixel bound, and
 * decodes from a [ByteArray], [File], or [Uri] without allocating a full-resolution bitmap.
 */
object BoundedBitmapDecoder {

    /**
     * Computes a power-of-two `inSampleSize` (>= 1) for a source image of [srcWidth] x [srcHeight].
     *
     * When [preserveMinimumResolution] is `false` (default, suitable for bounded UI previews),
     * returns the smallest power of two so both decoded edges fit within [maxWidthPx] x [maxHeightPx].
     * When [preserveMinimumResolution] is `true` (suitable when a downstream resizer performs exact
     * scaling), returns the largest power of two that keeps at least one edge `>=` its target bound
     * whenever the source exceeds the target.
     */
    fun computeInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        maxWidthPx: Int,
        maxHeightPx: Int = maxWidthPx,
        preserveMinimumResolution: Boolean = false,
    ): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || maxWidthPx <= 0 || maxHeightPx <= 0) return 1
        var sampleSize = 1
        if (preserveMinimumResolution) {
            while (
                sampleSize <= Int.MAX_VALUE / 2 &&
                (srcWidth / (sampleSize * 2) >= maxWidthPx || srcHeight / (sampleSize * 2) >= maxHeightPx)
            ) {
                sampleSize *= 2
            }
        } else {
            while (
                sampleSize <= Int.MAX_VALUE / 2 &&
                (srcWidth / sampleSize > maxWidthPx || srcHeight / sampleSize > maxHeightPx)
            ) {
                sampleSize *= 2
            }
        }
        return sampleSize
    }

    /** Two-pass subsampled decode from an in-memory encoded image [bytes] buffer. */
    fun decodeByteArray(
        bytes: ByteArray,
        maxEdgePx: Int,
        preferredConfig: Bitmap.Config = Bitmap.Config.ARGB_8888,
        preserveMinimumResolution: Boolean = false,
    ): Bitmap? = decodeByteArray(
        bytes = bytes,
        maxWidthPx = maxEdgePx,
        maxHeightPx = maxEdgePx,
        preferredConfig = preferredConfig,
        preserveMinimumResolution = preserveMinimumResolution,
    )

    /** Two-pass subsampled decode from [bytes] bounded by [maxWidthPx] x [maxHeightPx]. */
    fun decodeByteArray(
        bytes: ByteArray,
        maxWidthPx: Int,
        maxHeightPx: Int,
        preferredConfig: Bitmap.Config = Bitmap.Config.ARGB_8888,
        preserveMinimumResolution: Boolean = false,
    ): Bitmap? {
        if (bytes.isEmpty() || maxWidthPx <= 0 || maxHeightPx <= 0) return null
        return runCatching {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val _ = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) return@runCatching null
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(
                    srcWidth = srcW,
                    srcHeight = srcH,
                    maxWidthPx = maxWidthPx,
                    maxHeightPx = maxHeightPx,
                    preserveMinimumResolution = preserveMinimumResolution,
                )
                inPreferredConfig = preferredConfig
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        }.getOrNull()
    }

    /** Two-pass subsampled decode directly from an encoded image [file] on disk. */
    fun decodeFile(
        file: File,
        maxEdgePx: Int,
        preferredConfig: Bitmap.Config = Bitmap.Config.ARGB_8888,
        preserveMinimumResolution: Boolean = false,
    ): Bitmap? = decodeFile(
        file = file,
        maxWidthPx = maxEdgePx,
        maxHeightPx = maxEdgePx,
        preferredConfig = preferredConfig,
        preserveMinimumResolution = preserveMinimumResolution,
    )

    /** Two-pass subsampled decode directly from [file] bounded by [maxWidthPx] x [maxHeightPx]. */
    fun decodeFile(
        file: File,
        maxWidthPx: Int,
        maxHeightPx: Int,
        preferredConfig: Bitmap.Config = Bitmap.Config.ARGB_8888,
        preserveMinimumResolution: Boolean = false,
    ): Bitmap? {
        if (!file.exists() || !file.isFile || maxWidthPx <= 0 || maxHeightPx <= 0) return null
        return runCatching {
            val path = file.absolutePath
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val _ = BitmapFactory.decodeFile(path, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) return@runCatching null
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(
                    srcWidth = srcW,
                    srcHeight = srcH,
                    maxWidthPx = maxWidthPx,
                    maxHeightPx = maxHeightPx,
                    preserveMinimumResolution = preserveMinimumResolution,
                )
                inPreferredConfig = preferredConfig
            }
            BitmapFactory.decodeFile(path, decodeOpts)
        }.getOrNull()
    }

    private inline fun <T> withUriInputStream(
        contentResolver: ContentResolver,
        uri: Uri,
        block: (InputStream) -> T,
    ): T? = try {
        contentResolver.openInputStream(uri)?.use(block)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Two-pass subsampled decode from a content [uri] via [ContentResolver.openInputStream]. */
    fun decodeUri(
        contentResolver: ContentResolver,
        uri: Uri,
        maxEdgePx: Int,
        preferredConfig: Bitmap.Config = Bitmap.Config.ARGB_8888,
        preserveMinimumResolution: Boolean = false,
    ): Bitmap? = decodeUri(
        contentResolver = contentResolver,
        uri = uri,
        maxWidthPx = maxEdgePx,
        maxHeightPx = maxEdgePx,
        preferredConfig = preferredConfig,
        preserveMinimumResolution = preserveMinimumResolution,
    )

    /** Two-pass subsampled decode from a content [uri] bounded by [maxWidthPx] x [maxHeightPx]. */
    fun decodeUri(
        contentResolver: ContentResolver,
        uri: Uri,
        maxWidthPx: Int,
        maxHeightPx: Int,
        preferredConfig: Bitmap.Config = Bitmap.Config.ARGB_8888,
        preserveMinimumResolution: Boolean = false,
    ): Bitmap? {
        if (maxWidthPx <= 0 || maxHeightPx <= 0) return null
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsRead = withUriInputStream(contentResolver, uri) { input ->
            val _ = BitmapFactory.decodeStream(input, null, boundsOpts)
            true
        }
        if (boundsRead != true) return null
        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) return null
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(
                srcWidth = srcW,
                srcHeight = srcH,
                maxWidthPx = maxWidthPx,
                maxHeightPx = maxHeightPx,
                preserveMinimumResolution = preserveMinimumResolution,
            )
            inPreferredConfig = preferredConfig
        }
        return withUriInputStream(contentResolver, uri) { input ->
            BitmapFactory.decodeStream(input, null, decodeOpts)
        }
    }
}
