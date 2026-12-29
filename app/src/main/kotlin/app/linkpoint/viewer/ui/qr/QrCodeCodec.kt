package app.linkpoint.viewer.ui.qr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Immutable boolean matrix for a QR code (margin = 0; quiet zone is drawn by the UI). */
data class QrMatrix(
    val size: Int,
    private val modules: BooleanArray,
) {
    operator fun get(
        x: Int,
        y: Int,
    ): Boolean = modules[y * size + x]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrMatrix) return false
        return size == other.size && modules.contentEquals(other.modules)
    }

    override fun hashCode(): Int = 31 * size + modules.contentHashCode()
}

/**
 * Local `zxing:core` QR encoder and offline image decoder.
 *
 * Used for:
 * - Generating crisp vector-drawn QR matrices in [QrPairingSheet]
 * - Decoding saved QR screenshots selected via Android Photo Picker on non-GMS devices
 */
object QrCodeCodec {
    private const val MAX_DECODE_DIMENSION = 1600

    /** Encodes [payload] into a square [QrMatrix] with `ErrorCorrectionLevel.M` and zero margin. */
    fun encodeQrMatrix(payload: String): QrMatrix? {
        if (payload.isBlank()) return null
        return runCatching {
            val hints =
                mapOf(
                    EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                    EncodeHintType.CHARACTER_SET to Charsets.UTF_8.name(),
                    EncodeHintType.MARGIN to 0,
                )
            val bitMatrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0, hints)
            val width = bitMatrix.width
            val height = bitMatrix.height
            val size = maxOf(width, height)
            val modules = BooleanArray(size * size)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    modules[y * size + x] = bitMatrix.get(x, y)
                }
            }
            QrMatrix(size = size, modules = modules)
        }.getOrNull()
    }

    /** Decodes a QR code string from an in-memory [Bitmap], or returns `null` if none is found. */
    fun decodeQrFromBitmap(bitmap: Bitmap): String? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val source = RGBLuminanceSource(width, height, pixels)
        val hints =
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.CHARACTER_SET to Charsets.UTF_8.name(),
            )
        val reader = MultiFormatReader().apply { setHints(hints) }

        val hybridResult =
            runCatching {
                reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
            }.getOrNull()
        if (!hybridResult.isNullOrBlank()) return hybridResult

        reader.reset()
        return runCatching {
            reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(source))).text
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /**
     * Loads a downsampled bitmap from [uri] on [Dispatchers.IO] and decodes any QR code inside it.
     */
    suspend fun decodeQrFromUri(
        context: Context,
        uri: Uri,
    ): String? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val _ =
            runCatching {
                resolver.openInputStream(uri)?.use { stream ->
                    val _ = BitmapFactory.decodeStream(stream, null, bounds)
                }
            }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

        var sampleSize = 1
        while (
            bounds.outWidth / sampleSize > MAX_DECODE_DIMENSION ||
            bounds.outHeight / sampleSize > MAX_DECODE_DIMENSION
        ) {
            sampleSize *= 2
        }

        val decodeOptions =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        val bitmap =
            runCatching {
                resolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOptions)
                }
            }.getOrNull() ?: return@withContext null

        try {
            decodeQrFromBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
    }
}
