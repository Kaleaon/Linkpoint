package app.linkpoint.viewer.lens

import android.graphics.Bitmap
import app.linkpoint.core.tools.PairingPayload
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.ui.qr.QrCodeCodec
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** On-device OCR engine abstraction for [VisualLensScanner]. */
fun interface VisualLensOcrEngine {
    suspend fun recognizeText(bitmap: Bitmap): String
}

/** On-device QR decoding abstraction for [VisualLensScanner]. */
fun interface VisualLensQrEngine {
    suspend fun decodeQr(bitmap: Bitmap): String?
}

/**
 * Default on-device Latin OCR engine backed by bundled ML Kit `com.google.mlkit:text-recognition`.
 * Runs strictly on-device without transmitting image pixels over the network.
 */
class MlKitVisualLensOcrEngine(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : VisualLensOcrEngine,
    Closeable {
    private val lock = Any()
    private var recognizer: TextRecognizer? = null

    private fun getOrCreateRecognizer(): TextRecognizer = synchronized(lock) {
        recognizer ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also {
            recognizer = it
        }
    }

    override suspend fun recognizeText(bitmap: Bitmap): String = withContext(ioDispatcher) {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            throw IllegalArgumentException("Cannot run OCR on a recycled or empty bitmap")
        }
        val image = InputImage.fromBitmap(bitmap, 0)
        val result = getOrCreateRecognizer().process(image).awaitCancellable()
        result.text.trim()
    }

    override fun close() {
        val current = synchronized(lock) {
            recognizer.also { recognizer = null }
        }
        val _ = runCatching { current?.close() }
    }
}

/** Default offline QR decoder backed by `zxing:core` via [QrCodeCodec.decodeQrFromBitmap]. */
class ZxingVisualLensQrEngine(
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : VisualLensQrEngine {
    override suspend fun decodeQr(bitmap: Bitmap): String? = withContext(workerDispatcher) {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            throw IllegalArgumentException("Cannot decode QR from a recycled or empty bitmap")
        }
        QrCodeCodec.decodeQrFromBitmap(bitmap)?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/**
 * Extracts and deduplicates actionable SLURLs, web links, pairing payloads, and plain QR values
 * from OCR text and decoded QR strings using [SlurlParser] and [PairingPayloadCodec].
 */
object VisualLensLinkExtractor {
    fun extractActions(
        ocrText: String,
        qrPayloads: List<String>,
    ): List<VisualLensActionItem> {
        val actions = ArrayList<VisualLensActionItem>()
        val seenUris = LinkedHashSet<String>()

        for (rawQr in qrPayloads) {
            val trimmed = rawQr.trim()
            if (trimmed.isEmpty()) continue
            val normalizedKey = trimmed.lowercase()
            if (!seenUris.add(normalizedKey)) continue

            when (val pairing = PairingPayloadCodec.parse(trimmed)) {
                is PairingPayload.Slurl -> {
                    actions += VisualLensActionItem.ViewerUri(
                        rawUri = trimmed,
                        action = pairing.action,
                        fromQr = true,
                    )
                }

                is PairingPayload.LocalRegion,
                is PairingPayload.McpClient,
                is PairingPayload.RoutineTrigger,
                -> {
                    actions += VisualLensActionItem.Pairing(
                        rawUri = trimmed,
                        payload = pairing,
                    )
                }

                null -> {
                    val parsedAction = SlurlParser.parseAction(trimmed)
                    if (parsedAction != null) {
                        actions += VisualLensActionItem.ViewerUri(
                            rawUri = trimmed,
                            action = parsedAction,
                            fromQr = true,
                        )
                    } else {
                        actions += VisualLensActionItem.PlainQr(text = trimmed)
                    }
                }
            }
        }

        if (ocrText.isNotBlank()) {
            for (inlineLink in SlurlParser.extractInlineLinks(ocrText)) {
                val normalizedKey = inlineLink.rawUri.trim().lowercase()
                if (seenUris.add(normalizedKey)) {
                    actions += VisualLensActionItem.ViewerUri(
                        rawUri = inlineLink.rawUri.trim(),
                        action = inlineLink.action,
                        fromQr = false,
                    )
                }
            }
        }

        return actions
    }
}

/**
 * Runs on-device OCR and QR decoding concurrently off the main and render threads, merging
 * recognized text, QR payloads, and parsed link actions into a single [VisualLensScanResult].
 */
class VisualLensScanner(
    private val ocrEngine: VisualLensOcrEngine,
    private val qrEngine: VisualLensQrEngine,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /**
     * Analyzes [bitmap] concurrently with [ocrEngine] and [qrEngine], reporting partial or full
     * non-cancellation engine failures in a typed [VisualLensScanOutcome].
     *
     * When [recycleBitmapOnFinish] is `true`, [bitmap] is deterministically recycled in a
     * `finally` block on normal completion, exception, or coroutine cancellation.
     */
    suspend fun analyzeBitmap(
        bitmap: Bitmap,
        sourceKind: VisualLensSourceKind,
        fallbackReason: VisualLensFallbackReason = VisualLensFallbackReason.NONE,
        recycleBitmapOnFinish: Boolean = false,
    ): VisualLensScanOutcome {
        try {
            return withContext(workerDispatcher) {
                coroutineScope {
                    val ocrDeferred = async {
                        try {
                            Result.success(ocrEngine.recognizeText(bitmap).trim())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                    }
                    val qrDeferred = async {
                        try {
                            Result.success(qrEngine.decodeQr(bitmap)?.trim()?.takeIf { it.isNotEmpty() })
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                    }

                    val ocrOutcome = ocrDeferred.await()
                    val qrOutcome = qrDeferred.await()
                    val failedEngines = buildSet {
                        if (ocrOutcome.isFailure) {
                            val _ = add(VisualLensEngineFailure.OCR)
                        }
                        if (qrOutcome.isFailure) {
                            val _ = add(VisualLensEngineFailure.QR)
                        }
                    }
                    if (
                        VisualLensEngineFailure.OCR in failedEngines &&
                        VisualLensEngineFailure.QR in failedEngines
                    ) {
                        return@coroutineScope VisualLensScanOutcome.Failure(
                            sourceKind = sourceKind,
                            fallbackReason = fallbackReason,
                            failedEngines = failedEngines,
                        )
                    }

                    val ocrText = ocrOutcome.getOrDefault("")
                    val qrPayloads = listOfNotNull(qrOutcome.getOrNull())
                    val actions = VisualLensLinkExtractor.extractActions(
                        ocrText = ocrText,
                        qrPayloads = qrPayloads,
                    )

                    val result = VisualLensScanResult(
                        extractedText = ocrText,
                        qrPayloads = qrPayloads,
                        actionItems = actions,
                        sourceKind = sourceKind,
                        fallbackReason = fallbackReason,
                    )
                    if (result.hasAnyContent) {
                        VisualLensScanOutcome.Content(
                            result = result,
                            failedEngines = failedEngines,
                        )
                    } else {
                        VisualLensScanOutcome.Empty(
                            sourceKind = sourceKind,
                            fallbackReason = fallbackReason,
                            failedEngines = failedEngines,
                        )
                    }
                }
            }
        } finally {
            if (recycleBitmapOnFinish && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }
}

private suspend fun <T> Task<T>.awaitCancellable(): T = suspendCancellableCoroutine { cont ->
    val _ = addOnSuccessListener { result ->
        if (cont.isActive) {
            cont.resume(result)
        }
    }
    val _ = addOnFailureListener { error ->
        if (cont.isActive) {
            cont.resumeWithException(error)
        }
    }
    val _ = addOnCanceledListener {
        val _ = cont.cancel()
    }
}
