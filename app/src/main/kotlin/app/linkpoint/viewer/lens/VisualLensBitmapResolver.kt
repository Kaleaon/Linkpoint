package app.linkpoint.viewer.lens

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.scene.FaceAppearance
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Resolves bitmaps for Visual Lens scanning:
 * 1. Evaluates whether a tapped prim face's [FaceAppearance] is eligible for direct texture decode
 *    or must fall back to a cropped viewport snapshot.
 * 2. Converts uncompressed RGBA8 [TextureData] (stored bottom-up by default in Second Life) into a
 *    top-down Android [Bitmap], strictly bounded by the active memory-tier `maxDimension` cap.
 * 3. Crops normalized viewport regions into newly owned [Bitmap] instances so temporary bitmaps can
 *    be recycled deterministically without affecting retained preview bitmaps.
 */
object VisualLensBitmapResolver {
    private const val UV_REPEAT_EPSILON = 0.05f
    private const val UV_OFFSET_EPSILON = 0.05f
    private const val UV_ROTATION_EPSILON = 0.05f

    /**
     * Determines whether [face] can be decoded directly via `TextureFetcher.awaitTexture` or
     * requires falling back to `SnapshotCapture.captureSurfaceBitmap`.
     */
    fun evaluatePrimFaceForTextureRead(face: FaceAppearance?): VisualLensFallbackReason {
        if (face == null) return VisualLensFallbackReason.NO_TEXTURE_ENTRY
        if (face.hasMedia) return VisualLensFallbackReason.SHARED_MEDIA_FACE
        if (!face.hasTexture) return VisualLensFallbackReason.BLANK_OR_NULL_TEXTURE
        if (hasNonStandardUvMapping(face)) return VisualLensFallbackReason.NON_STANDARD_UV
        return VisualLensFallbackReason.NONE
    }

    /**
     * Returns true when a face's UV repeat, offset, rotation, or planar projection indicates
     * tiling, sub-atlas cropping, or rotated mapping where viewport framing is more reliable than
     * decoding the raw uncropped source texture.
     */
    fun hasNonStandardUvMapping(face: FaceAppearance): Boolean {
        if (face.texGen != FaceAppearance.TEX_GEN_DEFAULT) return true
        if (abs(face.repeatU - 1f) > UV_REPEAT_EPSILON) return true
        if (abs(face.repeatV - 1f) > UV_REPEAT_EPSILON) return true
        if (abs(face.offsetU) > UV_OFFSET_EPSILON) return true
        if (abs(face.offsetV) > UV_OFFSET_EPSILON) return true
        if (abs(face.rotation) > UV_ROTATION_EPSILON) return true
        return false
    }

    /**
     * Converts uncompressed [TexturePixelFormat.RGBA8] [data] into a top-down `ARGB_8888` [Bitmap],
     * flipping bottom-up rows when `data.isTopDown == false` and clamping the longest side to
     * [maxDimensionPx] (matching `TextureFetcher.maxDimension`).
     */
    fun textureDataToTopDownBitmap(
        data: TextureData,
        maxDimensionPx: Int,
    ): Bitmap? {
        if (data.pixelFormat != TexturePixelFormat.RGBA8) return null
        if (data.levels.isEmpty() || data.width <= 0 || data.height <= 0) return null
        val targetCap = maxDimensionPx.coerceAtLeast(1)

        var selectedLevel = -1
        for (levelIndex in data.levels.indices) {
            val raw = data.levels[levelIndex]
            val lw = data.levelWidth(levelIndex)
            val lh = data.levelHeight(levelIndex)
            val requiredBytes = lw.toLong() * lh.toLong() * 4L
            if (raw.isEmpty() || requiredBytes <= 0L || raw.size.toLong() < requiredBytes) continue
            if (selectedLevel < 0) {
                selectedLevel = levelIndex
            }
            if (max(lw, lh) <= targetCap) {
                selectedLevel = levelIndex
                break
            }
        }
        if (selectedLevel < 0) return null

        val raw = data.levels[selectedLevel]
        val lw = data.levelWidth(selectedLevel)
        val lh = data.levelHeight(selectedLevel)
        val rowBytes = lw * 4
        val totalBytes = rowBytes * lh
        val topDownBytes = flipRgbaRowsIfBottomUp(
            raw = raw,
            width = lw,
            height = lh,
            isTopDown = data.isTopDown,
        )

        var baseBitmap: Bitmap? = null
        return try {
            val bmp = createBitmap(lw, lh)
            baseBitmap = bmp
            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(topDownBytes, 0, totalBytes))
            val longest = max(lw, lh)
            if (longest > targetCap) {
                val scale = targetCap.toFloat() / longest.toFloat()
                val dstW = (lw * scale).roundToInt().coerceIn(1, targetCap)
                val dstH = (lh * scale).roundToInt().coerceIn(1, targetCap)
                val scaled = bmp.scale(dstW, dstH)
                if (scaled !== bmp && !bmp.isRecycled) {
                    bmp.recycle()
                }
                scaled
            } else {
                bmp
            }
        } catch (_: Throwable) {
            baseBitmap?.let { if (!it.isRecycled) it.recycle() }
            null
        }
    }

    /**
     * Pure-JVM RGBA8 row conversion: flips bottom-up SL texture rows (`v = 0` at row 0) to
     * top-down Android [Bitmap] row order when [isTopDown] is `false`.
     */
    internal fun flipRgbaRowsIfBottomUp(
        raw: ByteArray,
        width: Int,
        height: Int,
        isTopDown: Boolean,
    ): ByteArray {
        val rowBytes = width * 4
        val totalBytes = rowBytes * height
        if (isTopDown) {
            return if (raw.size == totalBytes) raw.copyOf() else raw.copyOf(totalBytes)
        }
        val flipped = ByteArray(totalBytes)
        for (y in 0 until height) {
            val srcOffset = (height - 1 - y) * rowBytes
            raw.copyInto(
                destination = flipped,
                destinationOffset = y * rowBytes,
                startIndex = srcOffset,
                endIndex = srcOffset + rowBytes,
            )
        }
        return flipped
    }

    /**
     * Crops [source] to [crop] and scales down to [maxDimensionPx] if larger.
     * Always returns a freshly allocated [Bitmap] distinct from [source] so callers can safely
     * recycle the returned bitmap without invalidating [source].
     */
    fun cropBitmapNormalized(
        source: Bitmap,
        crop: NormalizedCropRect,
        maxDimensionPx: Int,
    ): Bitmap? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        val cap = maxDimensionPx.coerceAtLeast(1)
        val bounds = crop.toPixelBounds(source.width, source.height)
        var cropped: Bitmap? = null
        return try {
            val sub = Bitmap.createBitmap(source, bounds.left, bounds.top, bounds.width, bounds.height)
            // Guarantee ownership: Bitmap.createBitmap may return `source` when bounds match full size.
            val owned = if (sub === source) {
                source.copy(source.config ?: Bitmap.Config.ARGB_8888, false)
            } else {
                sub
            }
            cropped = owned
            val longest = max(owned.width, owned.height)
            if (longest > cap) {
                val scale = cap.toFloat() / longest.toFloat()
                val dstW = (owned.width * scale).roundToInt().coerceIn(1, cap)
                val dstH = (owned.height * scale).roundToInt().coerceIn(1, cap)
                val scaled = owned.scale(dstW, dstH)
                if (scaled !== owned && !owned.isRecycled) {
                    owned.recycle()
                }
                scaled
            } else {
                owned
            }
        } catch (_: Throwable) {
            cropped?.let { if (it !== source && !it.isRecycled) it.recycle() }
            null
        }
    }

    /**
     * Computes an initial viewport crop box centered around the tapped screen coordinates when
     * available, falling back to [NormalizedCropRect.DEFAULT].
     */
    fun initialCropAroundTap(
        screenX: Float?,
        screenY: Float?,
        viewportWidth: Int,
        viewportHeight: Int,
    ): NormalizedCropRect {
        if (screenX == null || screenY == null || viewportWidth <= 0 || viewportHeight <= 0) {
            return NormalizedCropRect.DEFAULT
        }
        val normX = (screenX / viewportWidth.toFloat()).coerceIn(0f, 1f)
        val normY = (screenY / viewportHeight.toFloat()).coerceIn(0f, 1f)
        return NormalizedCropRect.centeredAround(centerX = normX, centerY = normY)
    }
}
