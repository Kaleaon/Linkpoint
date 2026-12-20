package app.linkpoint.viewer.ui.poser

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import app.linkpoint.core.scene.FaceBlendshapeRetargeter
import app.linkpoint.core.scene.FaceCaptureFrame
import app.linkpoint.core.scene.FaceHeadEulerDeg
import app.linkpoint.viewer.BoundedBitmapDecoder
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * Strictly on-device MediaPipe Tasks Vision [FaceLandmarker] bridge for Avatar Poser Studio.
 *
 * Extracts 52 ARKit-compatible blendshape weights and 3D head orientation from live CameraX
 * frames or picked portrait photos. No camera frames, bitmaps, or facial landmarks are ever
 * cached to disk or transmitted over the network.
 */
object FaceCaptureBridge {

    const val DEFAULT_MODEL_ASSET_PATH = "face_landmarker.task"
    internal const val MAX_PHOTO_FACE_EDGE_PX = 1024

    private val lastVideoTimestampMs = AtomicLong(Long.MIN_VALUE)

    /**
     * Returns a strictly monotonically increasing non-negative timestamp in milliseconds for
     * MediaPipe [RunningMode.VIDEO] frames, preventing duplicate or non-increasing timestamps
     * from being rejected by `detectForVideo`.
     */
    internal fun nextVideoTimestampMs(nowMs: Long = SystemClock.uptimeMillis()): Long {
        val clampedNow = maxOf(0L, nowMs)
        return lastVideoTimestampMs.updateAndGet { prev ->
            if (prev == Long.MIN_VALUE) {
                clampedNow
            } else {
                maxOf(clampedNow, prev + 1L)
            }
        }
    }

    internal fun resetVideoTimestampForTest() {
        lastVideoTimestampMs.set(Long.MIN_VALUE)
    }

    /** Convert a MediaPipe [FaceLandmarkerResult] into a pure-Kotlin [FaceCaptureFrame]. */
    fun mapFaceLandmarkerResult(result: FaceLandmarkerResult): FaceCaptureFrame? {
        val blendshapeFaces = result.faceBlendshapes().orElse(null)
        val firstFace = blendshapeFaces?.firstOrNull() ?: return null
        if (firstFace.isEmpty()) return null

        val weights = HashMap<String, Float>(firstFace.size)
        for (category in firstFace) {
            val name = category.categoryName()
            if (!name.isNullOrEmpty()) {
                weights[name] = category.score()
            }
        }
        if (weights.isEmpty()) return null

        val matrix = result.facialTransformationMatrixes().orElse(null)?.firstOrNull()
        val headEuler = if (matrix != null) {
            FaceBlendshapeRetargeter.extractHeadEulerDeg(matrix)
        } else {
            FaceHeadEulerDeg.ZERO
        }
        return FaceCaptureFrame(
            blendshapes = weights,
            headEulerDeg = headEuler,
        )
    }

    /** Create a synchronous [RunningMode.VIDEO] MediaPipe [FaceLandmarker] for CameraX `ImageAnalysis`. */
    fun createStreamLandmarker(
        context: Context,
        modelAssetPath: String = DEFAULT_MODEL_ASSET_PATH,
    ): Result<FaceLandmarker> = runCatching {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(modelAssetPath)
            .build()
        val options = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.VIDEO)
            .setNumFaces(1)
            .setMinFaceDetectionConfidence(0.5f)
            .setMinFacePresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .setOutputFaceBlendshapes(true)
            .setOutputFacialTransformationMatrixes(true)
            .build()
        FaceLandmarker.createFromOptions(context, options)
    }

    /**
     * Process a single CameraX [ImageProxy] frame synchronously on-device, recycling the frame
     * bitmap and closing both `MPImage` and [imageProxy] deterministically.
     */
    fun processImageProxy(
        landmarker: FaceLandmarker,
        imageProxy: ImageProxy,
        onFrame: (FaceCaptureFrame?) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        processImageProxyInternal(
            imageProxy = imageProxy,
            onFrame = onFrame,
            onError = onError,
            detectForVideo = { bitmap, rotationDegrees, timestampMs ->
                val mpImage = BitmapImageBuilder(bitmap).build()
                try {
                    val imageProcessingOptions = ImageProcessingOptions.builder()
                        .setRotationDegrees(rotationDegrees)
                        .build()
                    mapFaceLandmarkerResult(
                        landmarker.detectForVideo(mpImage, imageProcessingOptions, timestampMs),
                    )
                } finally {
                    mpImage.close()
                }
            },
        )
    }

    internal fun processImageProxyInternal(
        imageProxy: ImageProxy,
        onFrame: (FaceCaptureFrame?) -> Unit,
        onError: (Throwable) -> Unit,
        timestampProvider: () -> Long = { nextVideoTimestampMs() },
        bitmapProvider: (ImageProxy) -> Bitmap = { it.toBitmap() },
        detectForVideo: (bitmap: Bitmap, rotationDegrees: Int, timestampMs: Long) -> FaceCaptureFrame?,
    ) {
        var bitmap: Bitmap? = null
        try {
            val frameBitmap = bitmapProvider(imageProxy)
            bitmap = frameBitmap
            val rotation = imageProxy.imageInfo.rotationDegrees
            val timestampMs = timestampProvider()
            val frame = detectForVideo(frameBitmap, rotation, timestampMs)
            onFrame(frame)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            onError(err)
        } finally {
            val toRecycle = bitmap
            if (toRecycle != null && !toRecycle.isRecycled) {
                toRecycle.recycle()
            }
            imageProxy.close()
        }
    }

    /**
     * Decode a picked photo [uri] bounded to [MAX_PHOTO_FACE_EDGE_PX], ensure `ARGB_8888`,
     * and apply EXIF orientation rotation while recycling any superseded intermediate bitmaps.
     */
    internal fun decodePhotoBitmap(
        contentResolver: ContentResolver,
        uri: Uri,
    ): Bitmap? {
        val decoded = BoundedBitmapDecoder.decodeUri(
            contentResolver = contentResolver,
            uri = uri,
            maxEdgePx = MAX_PHOTO_FACE_EDGE_PX,
            preferredConfig = Bitmap.Config.ARGB_8888,
        ) ?: return null
        var argb: Bitmap? = null
        var rotated: Bitmap? = null
        try {
            val resolvedArgb = if (decoded.config == Bitmap.Config.ARGB_8888) {
                decoded
            } else {
                decoded.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            }
            argb = resolvedArgb
            if (resolvedArgb !== decoded && !decoded.isRecycled) {
                decoded.recycle()
            }
            val rotationDegrees = PoseCaptureBridge.readExifRotationDegrees(
                contentResolver,
                uri,
            )
            val oriented = rotateIfNeeded(resolvedArgb, rotationDegrees)
            rotated = oriented
            return oriented
        } finally {
            val result = rotated
            val resolvedArgb = argb
            if (result == null) {
                if (resolvedArgb != null && resolvedArgb !== decoded && !resolvedArgb.isRecycled) {
                    resolvedArgb.recycle()
                }
                if (!decoded.isRecycled) {
                    decoded.recycle()
                }
            } else {
                if (resolvedArgb != null && resolvedArgb !== result && !resolvedArgb.isRecycled) {
                    resolvedArgb.recycle()
                }
                if (decoded !== result && !decoded.isRecycled) {
                    decoded.recycle()
                }
            }
        }
    }

    /** Detect 52 facial blendshapes and head orientation on-device from a picked photo [uri]. */
    suspend fun detectFaceFromUri(
        context: Context,
        uri: Uri,
        modelAssetPath: String = DEFAULT_MODEL_ASSET_PATH,
    ): Result<FaceCaptureFrame?> = detectFaceFromUriInternal(
        context = context,
        uri = uri,
        detectBitmap = { argb ->
            detectWithImageLandmarker(
                context = context,
                argb = argb,
                modelAssetPath = modelAssetPath,
            )
        },
    )

    internal suspend fun detectFaceFromUriInternal(
        context: Context,
        uri: Uri,
        decodeBitmap: () -> Bitmap? = {
            decodePhotoBitmap(context.contentResolver, uri)
        },
        copyToArgb8888: (Bitmap) -> Bitmap? = { it.copy(Bitmap.Config.ARGB_8888, false) },
        detectBitmap: (Bitmap) -> FaceCaptureFrame?,
    ): Result<FaceCaptureFrame?> = withContext(Dispatchers.IO) {
        try {
            val decoded = decodeBitmap()
                ?: return@withContext Result.failure(IOException())
            var argb: Bitmap? = null
            try {
                val resolvedArgb = if (decoded.config == Bitmap.Config.ARGB_8888) {
                    decoded
                } else {
                    copyToArgb8888(decoded)
                        ?: return@withContext Result.failure(IOException())
                }
                argb = resolvedArgb
                Result.success(detectBitmap(resolvedArgb))
            } finally {
                val copiedArgb = argb
                if (copiedArgb != null && copiedArgb !== decoded && !copiedArgb.isRecycled) {
                    copiedArgb.recycle()
                }
                if (!decoded.isRecycled) {
                    decoded.recycle()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    private fun detectWithImageLandmarker(
        context: Context,
        argb: Bitmap,
        modelAssetPath: String,
    ): FaceCaptureFrame? {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(modelAssetPath)
            .build()
        val options = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.IMAGE)
            .setNumFaces(1)
            .setMinFaceDetectionConfidence(0.5f)
            .setMinFacePresenceConfidence(0.5f)
            .setOutputFaceBlendshapes(true)
            .setOutputFacialTransformationMatrixes(true)
            .build()
        val landmarker = FaceLandmarker.createFromOptions(context, options)
        try {
            val mpImage = BitmapImageBuilder(argb).build()
            try {
                val result = landmarker.detect(mpImage)
                return mapFaceLandmarkerResult(result)
            } finally {
                mpImage.close()
            }
        } finally {
            landmarker.close()
        }
    }

    internal fun rotateIfNeeded(bitmap: Bitmap, rotationDegrees: Int): Bitmap {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        if (normalized == 0) return bitmap
        val matrix = Matrix().apply {
            val _ = postRotate(normalized.toFloat())
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap && !bitmap.isRecycled) {
            bitmap.recycle()
        }
        return rotated
    }
}
