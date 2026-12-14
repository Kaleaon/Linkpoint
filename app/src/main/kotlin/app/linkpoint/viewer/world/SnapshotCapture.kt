package app.linkpoint.viewer.world

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import app.linkpoint.core.image.EquirectangularStitcher
import app.linkpoint.core.image.J2kEncodeOptions
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.viewer.ui.AssetUploadLogic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

enum class SnapshotFormat(val label: String, val mime: String, val ext: String) {
    JPEG("JPEG", "image/jpeg", "jpg"),
    PNG("PNG", "image/png", "png"),
}

enum class SnapshotResolution(val label: String, val width: Int, val height: Int) {
    NATIVE("Screen", 0, 0),
    HD_1080P("1080p", 1920, 1080),
    SQUARE_1080("1:1 Square", 1080, 1080),
    HI_RES_2K("Hi-Res 2K", 2048, 2048),
}

enum class SnapshotFramingMode(val label: String) {
    CROP("Crop"),
    FIT("Fit"),
}

data class CropRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

data class FitPlacement(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

data class SnapshotJ2kPayload(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val wasResizedForPot: Boolean,
)

data class CapturedSnapshot(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
    val thumbnailDataUri: String,
    val mimeType: String = "image/jpeg",
    val sourceLabel: String = "3D Viewport Snapshot",
)

/**
 * Captures 2D snapshots and 360-degree equirectangular panoramic snapshots (with Google Photo Sphere
 * `GPano` XMP metadata) from the Filament [SurfaceView] and saves them cleanly via [MediaStore]
 * into `Pictures/Linkpoint` (zero storage permissions required on Android 10+).
 */
object SnapshotCapture {

    private const val MAX_ENDPOINT_THUMBNAIL_RAW_BYTES = 28 * 1024
    private const val ASPECT_EPSILON = 1e-3
    private val snapshotTimestampFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)

    /** Default inventory/file name for a newly captured snapshot (`Linkpoint Snapshot yyyyMMdd_HHmmss`). */
    fun defaultSnapshotName(now: Instant = Instant.now()): String = "Linkpoint Snapshot ${now.atZone(ZoneId.systemDefault()).format(snapshotTimestampFmt)}"

    /** Resolve the pixel dimensions for [resolution] given a source viewport size. */
    fun computeTargetDimensions(
        srcWidth: Int,
        srcHeight: Int,
        resolution: SnapshotResolution,
    ): Pair<Int, Int> {
        val safeW = srcWidth.coerceAtLeast(1)
        val safeH = srcHeight.coerceAtLeast(1)
        return if (resolution == SnapshotResolution.NATIVE || resolution.width <= 0 || resolution.height <= 0) {
            safeW to safeH
        } else {
            resolution.width to resolution.height
        }
    }

    /**
     * Compute the power-of-two `.j2c` dimensions that Second Life will receive for a snapshot at
     * [resolution], clamping proportionally to [maxDimension] before snapping to power-of-two so
     * wide or tall presets retain their aspect ratio.
     */
    fun computeJ2kUploadDimensions(
        srcWidth: Int,
        srcHeight: Int,
        resolution: SnapshotResolution,
        maxDimension: Int = J2kEncoder.SL_MAX_TEXTURE_DIMENSION,
    ): Pair<Int, Int> {
        val (targetW, targetH) = computeTargetDimensions(srcWidth, srcHeight, resolution)
        val clampedMax = maxDimension.coerceIn(4, J2kEncoder.SL_MAX_TEXTURE_DIMENSION)
        val longest = max(targetW, targetH)
        val (scaledW, scaledH) = if (longest > clampedMax) {
            val scale = clampedMax.toDouble() / longest.toDouble()
            (targetW * scale).roundToInt().coerceIn(1, clampedMax) to
                (targetH * scale).roundToInt().coerceIn(1, clampedMax)
        } else {
            targetW to targetH
        }
        return J2kEncoder.computeTargetDimensions(
            width = scaledW,
            height = scaledH,
            maxDimension = clampedMax,
            resizeToPowerOfTwo = true,
        )
    }

    /**
     * Compute the largest centered crop rectangle inside `[srcWidth] x [srcHeight]` whose aspect
     * ratio matches `[targetWidth] x [targetHeight]` without stretching.
     */
    fun computeCenterCropRect(
        srcWidth: Int,
        srcHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): CropRect {
        require(srcWidth > 0 && srcHeight > 0) { "Source dimensions must be positive (${srcWidth}x$srcHeight)" }
        require(targetWidth > 0 && targetHeight > 0) { "Target dimensions must be positive (${targetWidth}x$targetHeight)" }
        val srcRatio = srcWidth.toDouble() / srcHeight.toDouble()
        val targetRatio = targetWidth.toDouble() / targetHeight.toDouble()
        if (abs(srcRatio - targetRatio) <= ASPECT_EPSILON) {
            return CropRect(left = 0, top = 0, width = srcWidth, height = srcHeight)
        }
        return if (srcRatio > targetRatio) {
            val cropW = (srcHeight * targetRatio).roundToInt().coerceIn(1, srcWidth)
            val left = ((srcWidth - cropW) / 2).coerceAtLeast(0)
            CropRect(left = left, top = 0, width = cropW, height = srcHeight)
        } else {
            val cropH = (srcWidth / targetRatio).roundToInt().coerceIn(1, srcHeight)
            val top = ((srcHeight - cropH) / 2).coerceAtLeast(0)
            CropRect(left = 0, top = top, width = srcWidth, height = cropH)
        }
    }

    /**
     * Compute the centered aspect-preserving placement for fitting `[srcWidth] x [srcHeight]`
     * inside `[targetWidth] x [targetHeight]` with letterboxing/pillarboxing.
     */
    fun computeFitPlacement(
        srcWidth: Int,
        srcHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): FitPlacement {
        require(srcWidth > 0 && srcHeight > 0) { "Source dimensions must be positive (${srcWidth}x$srcHeight)" }
        require(targetWidth > 0 && targetHeight > 0) { "Target dimensions must be positive (${targetWidth}x$targetHeight)" }
        val srcRatio = srcWidth.toDouble() / srcHeight.toDouble()
        val targetRatio = targetWidth.toDouble() / targetHeight.toDouble()
        val (fitW, fitH) = if (srcRatio > targetRatio) {
            targetWidth to (targetWidth / srcRatio).roundToInt().coerceIn(1, targetHeight)
        } else {
            (targetHeight * srcRatio).roundToInt().coerceIn(1, targetWidth) to targetHeight
        }
        val left = ((targetWidth - fitW) / 2).coerceAtLeast(0)
        val top = ((targetHeight - fitH) / 2).coerceAtLeast(0)
        return FitPlacement(left = left, top = top, width = fitW, height = fitH)
    }

    /**
     * Frame [source] into [resolution] using aspect-preserving [framingMode] (`Crop` or `Fit`).
     * Returns [source] directly when dimensions already match; callers must only recycle the
     * returned bitmap if `result !== source`.
     */
    fun frameBitmap(
        source: Bitmap,
        resolution: SnapshotResolution,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
    ): Bitmap {
        val (targetW, targetH) = computeTargetDimensions(source.width, source.height, resolution)
        return frameBitmapToDimensions(source, targetW, targetH, framingMode)
    }

    /**
     * Frame [source] to `[targetWidth] x [targetHeight]` using aspect-preserving [framingMode].
     * Recycles any intermediate cropped/scaled bitmap it allocates.
     */
    fun frameBitmapToDimensions(
        source: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
    ): Bitmap {
        val srcW = source.width
        val srcH = source.height
        if (targetWidth <= 0 || targetHeight <= 0 || (targetWidth == srcW && targetHeight == srcH)) {
            return source
        }
        return when (framingMode) {
            SnapshotFramingMode.CROP -> {
                val crop = computeCenterCropRect(srcW, srcH, targetWidth, targetHeight)
                val cropped = if (crop.left == 0 && crop.top == 0 && crop.width == srcW && crop.height == srcH) {
                    source
                } else {
                    Bitmap.createBitmap(source, crop.left, crop.top, crop.width, crop.height)
                }
                val scaled = if (cropped.width == targetWidth && cropped.height == targetHeight) {
                    cropped
                } else {
                    cropped.scale(targetWidth, targetHeight)
                }
                if (cropped !== source && cropped !== scaled && !cropped.isRecycled) {
                    cropped.recycle()
                }
                scaled
            }

            SnapshotFramingMode.FIT -> {
                val fit = computeFitPlacement(srcW, srcH, targetWidth, targetHeight)
                val scaled = if (srcW == fit.width && srcH == fit.height) {
                    source
                } else {
                    source.scale(fit.width, fit.height)
                }
                val out = createBitmap(targetWidth, targetHeight)
                val canvas = Canvas(out)
                canvas.drawColor(Color.BLACK)
                canvas.drawBitmap(scaled, fit.left.toFloat(), fit.top.toFloat(), null)
                if (scaled !== source && !scaled.isRecycled) {
                    scaled.recycle()
                }
                out
            }
        }
    }

    /**
     * Pure-JVM helper that encodes ARGB [pixels] into a power-of-two ISO 15444-1 JPEG2000 (`.j2c`)
     * codestream via [AssetUploadLogic.encodeImagePixelsToJ2c] and [J2kEncoder.encode].
     */
    fun encodeArgbPixelsToJ2c(
        pixels: IntArray,
        width: Int,
        height: Int,
        maxDimension: Int = J2kEncoder.SL_MAX_TEXTURE_DIMENSION,
    ): SnapshotJ2kPayload {
        require(width > 0 && height > 0) { "Dimensions must be positive (${width}x$height)" }
        require(pixels.size >= width * height) { "Pixel array too small: ${pixels.size} < ${width * height}" }
        val rgb = ByteArray(width * height * 3)
        var dst = 0
        val count = width * height
        for (i in 0 until count) {
            val px = pixels[i]
            rgb[dst++] = ((px ushr 16) and 0xFF).toByte()
            rgb[dst++] = ((px ushr 8) and 0xFF).toByte()
            rgb[dst++] = (px and 0xFF).toByte()
        }
        val inspection = AssetUploadLogic.encodeImagePixelsToJ2c(
            sourceBytes = rgb,
            fileName = "snapshot.j2c",
            widthPx = width,
            heightPx = height,
            components = 3,
            pixels = rgb,
            options = J2kEncodeOptions(
                maxDimension = maxDimension.coerceIn(4, J2kEncoder.SL_MAX_TEXTURE_DIMENSION),
                resizeToPowerOfTwo = true,
            ),
        )
        val encodedBytes = inspection.encodedJ2cBytes
            ?: error("JPEG2000 encoder did not produce a .j2c codestream")
        return SnapshotJ2kPayload(
            bytes = encodedBytes,
            width = inspection.encodedWidthPx,
            height = inspection.encodedHeightPx,
            wasResizedForPot = inspection.wasResizedForPot,
        )
    }

    /**
     * Frame [bitmap] with [resolution] and [framingMode], clamp proportionally within
     * [maxDimension], and encode into a power-of-two `.j2c` codestream on [Dispatchers.Default].
     */
    suspend fun encodeBitmapToJ2c(
        bitmap: Bitmap,
        resolution: SnapshotResolution,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
        maxDimension: Int = J2kEncoder.SL_MAX_TEXTURE_DIMENSION,
    ): SnapshotJ2kPayload = withContext(Dispatchers.Default) {
        require(!bitmap.isRecycled) { "Snapshot bitmap has already been recycled" }
        val (targetW, targetH) = computeTargetDimensions(bitmap.width, bitmap.height, resolution)
        val clampedMax = maxDimension.coerceIn(4, J2kEncoder.SL_MAX_TEXTURE_DIMENSION)
        val longest = max(targetW, targetH)
        val (uploadFrameW, uploadFrameH) = if (longest > clampedMax) {
            val scale = clampedMax.toDouble() / longest.toDouble()
            (targetW * scale).roundToInt().coerceIn(1, clampedMax) to
                (targetH * scale).roundToInt().coerceIn(1, clampedMax)
        } else {
            targetW to targetH
        }
        val framed = frameBitmapToDimensions(bitmap, uploadFrameW, uploadFrameH, framingMode)
        try {
            val w = framed.width
            val h = framed.height
            val pixels = IntArray(w * h)
            framed.getPixels(pixels, 0, w, 0, 0, w, h)
            encodeArgbPixelsToJ2c(pixels = pixels, width = w, height = h, maxDimension = clampedMax)
        } finally {
            if (framed !== bitmap && !framed.isRecycled) {
                framed.recycle()
            }
        }
    }

    /**
     * Decode an existing [CapturedSnapshot.jpegBytes] buffer and encode it into a power-of-two
     * `.j2c` codestream via [encodeBitmapToJ2c] and [J2kEncoder], reusing the canonical snapshot
     * encoding pipeline without introducing a duplicate capture path.
     */
    suspend fun encodeJpegBytesToJ2c(
        jpegBytes: ByteArray,
        maxDimension: Int = 512,
    ): SnapshotJ2kPayload? = withContext(Dispatchers.Default) {
        if (jpegBytes.isEmpty()) return@withContext null
        val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) ?: return@withContext null
        try {
            encodeBitmapToJ2c(
                bitmap = bmp,
                resolution = SnapshotResolution.NATIVE,
                framingMode = SnapshotFramingMode.FIT,
                maxDimension = maxDimension,
            )
        } finally {
            if (!bmp.isRecycled) {
                bmp.recycle()
            }
        }
    }

    /**
     * Save a frozen [bitmap] to `Pictures/Linkpoint` via [MediaStore] at full selected [resolution]
     * using aspect-preserving [framingMode]. Does NOT recycle [bitmap].
     */
    suspend fun saveBitmapToDevice(
        context: Context,
        bitmap: Bitmap,
        format: SnapshotFormat = SnapshotFormat.JPEG,
        resolution: SnapshotResolution = SnapshotResolution.NATIVE,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
        fileNamePrefix: String? = null,
    ): String? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        val bytes = withContext(Dispatchers.Default) {
            val framed = frameBitmap(bitmap, resolution, framingMode)
            try {
                val baos = ByteArrayOutputStream()
                val compressFormat = when (format) {
                    SnapshotFormat.JPEG -> Bitmap.CompressFormat.JPEG
                    SnapshotFormat.PNG -> Bitmap.CompressFormat.PNG
                }
                framed.compress(compressFormat, 95, baos)
                baos.toByteArray()
            } finally {
                if (framed !== bitmap && !framed.isRecycled) {
                    framed.recycle()
                }
            }
        }
        val safePrefix = sanitizeFileNamePrefix(fileNamePrefix)
        return withContext(Dispatchers.IO) {
            saveImageToMediaStore(
                context = context,
                imageBytes = bytes,
                fileName = "$safePrefix.${format.ext}",
                mimeType = format.mime,
            )
        }
    }

    internal fun sanitizeFileNamePrefix(rawName: String?): String {
        val cleaned = rawName.orEmpty()
            .trim()
            .replace(Regex("""[^A-Za-z0-9._ -]+"""), "_")
            .replace(Regex("""\s+"""), "_")
            .trim('_', '.')
            .take(63)
        return cleaned.ifBlank { "Linkpoint_${timestamp()}" }
    }

    /** Capture one RGBA bitmap from [surfaceView] using PixelCopy, with aspect-preserving framing off the main thread. */
    suspend fun captureSurfaceBitmap(
        surfaceView: SurfaceView,
        targetWidth: Int = 0,
        targetHeight: Int = 0,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
    ): Bitmap? {
        val srcW = surfaceView.width
        val srcH = surfaceView.height
        if (srcW <= 0 || srcH <= 0 || !surfaceView.holder.surface.isValid) return null
        val bmp = createBitmap(srcW, srcH)
        val ok = suspendCancellableCoroutine<Boolean> { cont ->
            try {
                PixelCopy.request(
                    surfaceView,
                    bmp,
                    { code -> cont.resume(code == PixelCopy.SUCCESS) },
                    Handler(Looper.getMainLooper()),
                )
            } catch (_: Exception) {
                cont.resume(false)
            }
        }
        if (!ok) {
            bmp.recycle()
            return null
        }
        if (targetWidth > 0 && targetHeight > 0 && (targetWidth != srcW || targetHeight != srcH)) {
            return withContext(Dispatchers.Default) {
                val framed = frameBitmapToDimensions(bmp, targetWidth, targetHeight, framingMode)
                if (framed !== bmp && !bmp.isRecycled) {
                    bmp.recycle()
                }
                framed
            }
        }
        return bmp
    }

    /** Capture a 2D snapshot as encoded image bytes ([SnapshotFormat.JPEG] or [SnapshotFormat.PNG]). */
    suspend fun capture2dBytes(
        surfaceView: SurfaceView,
        format: SnapshotFormat = SnapshotFormat.JPEG,
        resolution: SnapshotResolution = SnapshotResolution.NATIVE,
        framingMode: SnapshotFramingMode = SnapshotFramingMode.CROP,
    ): ByteArray? {
        val bmp = captureSurfaceBitmap(surfaceView, resolution.width, resolution.height, framingMode) ?: return null
        return withContext(Dispatchers.Default) {
            try {
                val baos = ByteArrayOutputStream()
                val compressFormat = when (format) {
                    SnapshotFormat.JPEG -> Bitmap.CompressFormat.JPEG
                    SnapshotFormat.PNG -> Bitmap.CompressFormat.PNG
                }
                bmp.compress(compressFormat, 95, baos)
                baos.toByteArray()
            } finally {
                bmp.recycle()
            }
        }
    }

    /**
     * Capture the live 3D viewport as both a high-resolution shareable JPEG (`<= 1280px` edge)
     * and a compact inline JPEG thumbnail data URI (`<= 28 KB` raw) suitable for bug reports.
     */
    suspend fun captureBugReportSnapshot(
        surfaceView: SurfaceView,
        maxEdgePx: Int = 1280,
        quality: Int = 82,
        thumbnailMaxEdgePx: Int = 320,
        thumbnailQuality: Int = 58,
    ): CapturedSnapshot? {
        val bmp = captureSurfaceBitmap(surfaceView) ?: return null
        return prepareSnapshotFromBitmap(
            bitmap = bmp,
            recycleSource = true,
            maxEdgePx = maxEdgePx,
            quality = quality,
            thumbnailMaxEdgePx = thumbnailMaxEdgePx,
            thumbnailQuality = thumbnailQuality,
            sourceLabel = "Live 3D Viewport",
        )
    }

    /**
     * Decode a user-selected Photo Picker (`PickVisualMedia`) URI into a shareable JPEG + compact
     * endpoint thumbnail without requiring broad storage permissions.
     */
    suspend fun loadSnapshotFromUri(
        context: Context,
        uri: Uri,
        maxEdgePx: Int = 1280,
        quality: Int = 82,
    ): CapturedSnapshot? = withContext(Dispatchers.IO) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        } ?: return@withContext null
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return@withContext null
        var sampleSize = 1
        while (maxOf(srcW / sampleSize, srcH / sampleSize) > maxEdgePx * 2) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, opts)
        } ?: return@withContext null
        prepareSnapshotFromBitmap(
            bitmap = decoded,
            recycleSource = true,
            maxEdgePx = maxEdgePx,
            quality = quality,
            sourceLabel = "Attached Image",
        )
    }

    suspend fun prepareSnapshotFromBitmap(
        bitmap: Bitmap,
        recycleSource: Boolean = false,
        maxEdgePx: Int = 1280,
        quality: Int = 82,
        thumbnailMaxEdgePx: Int = 320,
        thumbnailQuality: Int = 58,
        sourceLabel: String = "3D Viewport Snapshot",
    ): CapturedSnapshot? = withContext(Dispatchers.Default) {
        var displayBmp: Bitmap? = null
        var thumbBmp: Bitmap? = null
        try {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return@withContext null
            displayBmp = scaleDownPreservingAspect(bitmap, maxEdgePx)
            val fullBytes = compressJpeg(displayBmp, quality)

            var edge = thumbnailMaxEdgePx
            var q = thumbnailQuality
            var thumbBytes = ByteArray(0)
            while (edge >= 120) {
                val candidate = scaleDownPreservingAspect(displayBmp, edge)
                if (thumbBmp !== candidate && thumbBmp != null && thumbBmp !== displayBmp && thumbBmp !== bitmap) {
                    thumbBmp.recycle()
                }
                thumbBmp = candidate
                thumbBytes = compressJpeg(candidate, q)
                if (thumbBytes.size <= MAX_ENDPOINT_THUMBNAIL_RAW_BYTES) break
                if (q > 42) {
                    q -= 10
                } else {
                    edge = (edge * 3) / 4
                }
            }
            val thumbDataUri = if (thumbBytes.isNotEmpty()) {
                "data:image/jpeg;base64," + Base64.encodeToString(thumbBytes, Base64.NO_WRAP)
            } else {
                ""
            }
            CapturedSnapshot(
                jpegBytes = fullBytes,
                width = displayBmp.width,
                height = displayBmp.height,
                thumbnailDataUri = thumbDataUri,
                mimeType = "image/jpeg",
                sourceLabel = sourceLabel,
            )
        } finally {
            if (thumbBmp != null && thumbBmp !== displayBmp && thumbBmp !== bitmap && !thumbBmp.isRecycled) {
                thumbBmp.recycle()
            }
            if (displayBmp != null && displayBmp !== bitmap && !displayBmp.isRecycled) {
                displayBmp.recycle()
            }
            if (recycleSource && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun scaleDownPreservingAspect(src: Bitmap, maxEdgePx: Int): Bitmap {
        val w = src.width
        val h = src.height
        val longest = maxOf(w, h)
        if (maxEdgePx <= 0 || longest <= maxEdgePx) return src
        val ratio = maxEdgePx.toFloat() / longest.toFloat()
        val dstW = (w * ratio).roundToInt().coerceAtLeast(1)
        val dstH = (h * ratio).roundToInt().coerceAtLeast(1)
        return src.scale(dstW, dstH)
    }

    private fun compressJpeg(bmp: Bitmap, quality: Int): ByteArray {
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(25, 100), baos)
        return baos.toByteArray()
    }

    /** Save an already-encoded JPEG snapshot into `Pictures/Linkpoint` via MediaStore. */
    suspend fun saveJpegBytesToPictures(
        context: Context,
        jpegBytes: ByteArray,
        fileName: String = "Linkpoint_${timestamp()}.jpg",
    ): String? = saveSnapshotBytesToPictures(
        context = context,
        imageBytes = jpegBytes,
        format = SnapshotFormat.JPEG,
        fileName = fileName,
    )

    /** Save already-encoded 2D snapshot bytes ([SnapshotFormat.JPEG] or [SnapshotFormat.PNG]) into `Pictures/Linkpoint`. */
    suspend fun saveSnapshotBytesToPictures(
        context: Context,
        imageBytes: ByteArray,
        format: SnapshotFormat,
        fileName: String = "Linkpoint_${timestamp()}.${format.ext}",
    ): String? = withContext(Dispatchers.IO) {
        saveImageToMediaStore(
            context = context,
            imageBytes = imageBytes,
            fileName = fileName,
            mimeType = format.mime,
        )
    }

    /** Save a 2D JPEG or PNG snapshot to `Pictures/Linkpoint` via MediaStore. Returns display filename or null. */
    suspend fun save2dSnapshot(
        context: Context,
        surfaceView: SurfaceView,
        format: SnapshotFormat = SnapshotFormat.JPEG,
        resolution: SnapshotResolution = SnapshotResolution.NATIVE,
    ): String? {
        val bytes = capture2dBytes(surfaceView, format, resolution) ?: return null
        return withContext(Dispatchers.IO) {
            saveImageToMediaStore(
                context = context,
                imageBytes = bytes,
                fileName = "Linkpoint_${timestamp()}.${format.ext}",
                mimeType = format.mime,
            )
        }
    }

    /**
     * Stitch 6 captured square cubemap bitmaps (`+X, -X, +Y, -Y, +Z, -Z`) into a 2:1
     * equirectangular JPEG with Google Photo Sphere (`GPano`) XMP metadata and save via MediaStore.
     */
    suspend fun stitchAndSave360Panorama(
        context: Context,
        faces: Array<Bitmap>,
        outWidth: Int = 2048,
        outHeight: Int = 1024,
    ): String? = withContext(Dispatchers.Default) {
        if (faces.size != 6) return@withContext null
        try {
            val faceSize = minOf(faces[0].width, faces[0].height).coerceAtLeast(16)
            val rgbaFaces = Array(6) { idx -> bitmapCenterSquareToRgba(faces[idx], faceSize) }
            val stitchedRgba = EquirectangularStitcher.stitch(rgbaFaces.toList(), faceSize, outWidth, outHeight)
            val pixels = IntArray(outWidth * outHeight)
            var p = 0
            for (i in pixels.indices) {
                val r = stitchedRgba[p++].toInt() and 0xFF
                val g = stitchedRgba[p++].toInt() and 0xFF
                val b = stitchedRgba[p++].toInt() and 0xFF
                val a = stitchedRgba[p++].toInt() and 0xFF
                pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            val eqBmp = Bitmap.createBitmap(pixels, outWidth, outHeight, Bitmap.Config.ARGB_8888)
            val rawJpeg = ByteArrayOutputStream().use { baos ->
                eqBmp.compress(Bitmap.CompressFormat.JPEG, 92, baos)
                eqBmp.recycle()
                baos.toByteArray()
            }
            val xmp = EquirectangularStitcher.buildGpanoXmp(outWidth, outHeight)
            val taggedJpeg = EquirectangularStitcher.injectXmpIntoJpeg(rawJpeg, xmp)
            withContext(Dispatchers.IO) {
                saveImageToMediaStore(context, taggedJpeg, "Linkpoint_360_${timestamp()}.jpg", "image/jpeg")
            }
        } finally {
            for (f in faces) {
                if (!f.isRecycled) f.recycle()
            }
        }
    }

    private fun bitmapCenterSquareToRgba(bmp: Bitmap, size: Int): ByteArray {
        val x0 = ((bmp.width - size) / 2).coerceAtLeast(0)
        val y0 = ((bmp.height - size) / 2).coerceAtLeast(0)
        val pixels = IntArray(size * size)
        bmp.getPixels(pixels, 0, size, x0, y0, size, size)
        val out = ByteArray(size * size * 4)
        var dst = 0
        for (px in pixels) {
            out[dst++] = ((px ushr 16) and 0xFF).toByte()
            out[dst++] = ((px ushr 8) and 0xFF).toByte()
            out[dst++] = (px and 0xFF).toByte()
            out[dst++] = ((px ushr 24) and 0xFF).toByte()
        }
        return out
    }

    internal fun saveImageToMediaStore(
        context: Context,
        imageBytes: ByteArray,
        fileName: String,
        mimeType: String,
    ): String? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Linkpoint")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            val outputStream = resolver.openOutputStream(uri)
            if (outputStream == null) {
                deleteMediaStoreUriQuietly(resolver, uri)
                return null
            }
            outputStream.use { it.write(imageBytes) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            return fileName
        } catch (_: Exception) {
            deleteMediaStoreUriQuietly(resolver, uri)
            return null
        }
    }

    private fun deleteMediaStoreUriQuietly(
        resolver: ContentResolver,
        uri: Uri,
    ) {
        try {
            resolver.delete(uri, null, null)
        } catch (_: Exception) {
            // Best-effort cleanup so no IS_PENDING = 1 MediaStore row is orphaned.
        }
    }

    private fun timestamp(): String = Instant.now().atZone(ZoneId.systemDefault()).format(snapshotTimestampFmt)
}
