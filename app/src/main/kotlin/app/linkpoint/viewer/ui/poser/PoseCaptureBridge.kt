package app.linkpoint.viewer.ui.poser

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageProxy
import androidx.exifinterface.media.ExifInterface
import app.linkpoint.core.scene.BodyLandmark3D
import app.linkpoint.core.scene.BodyLandmarkType
import app.linkpoint.viewer.BoundedBitmapDecoder
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseDetector
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Strictly on-device ML Kit Pose Detection bridge for Avatar Poser Studio.
 *
 * Camera frames and picked photos are processed locally via ML Kit's bundled BlazePose model;
 * no camera images or pose landmarks are ever transmitted over the network.
 */
object PoseCaptureBridge {

    internal const val MAX_PHOTO_POSE_EDGE_PX = 1024

    private val MLKIT_TO_BODY_LANDMARK: Map<Int, BodyLandmarkType> = mapOf(
        PoseLandmark.NOSE to BodyLandmarkType.NOSE,
        PoseLandmark.LEFT_EYE to BodyLandmarkType.LEFT_EYE,
        PoseLandmark.RIGHT_EYE to BodyLandmarkType.RIGHT_EYE,
        PoseLandmark.LEFT_EAR to BodyLandmarkType.LEFT_EAR,
        PoseLandmark.RIGHT_EAR to BodyLandmarkType.RIGHT_EAR,
        PoseLandmark.LEFT_SHOULDER to BodyLandmarkType.LEFT_SHOULDER,
        PoseLandmark.RIGHT_SHOULDER to BodyLandmarkType.RIGHT_SHOULDER,
        PoseLandmark.LEFT_ELBOW to BodyLandmarkType.LEFT_ELBOW,
        PoseLandmark.RIGHT_ELBOW to BodyLandmarkType.RIGHT_ELBOW,
        PoseLandmark.LEFT_WRIST to BodyLandmarkType.LEFT_WRIST,
        PoseLandmark.RIGHT_WRIST to BodyLandmarkType.RIGHT_WRIST,
        PoseLandmark.LEFT_PINKY to BodyLandmarkType.LEFT_PINKY,
        PoseLandmark.RIGHT_PINKY to BodyLandmarkType.RIGHT_PINKY,
        PoseLandmark.LEFT_INDEX to BodyLandmarkType.LEFT_INDEX,
        PoseLandmark.RIGHT_INDEX to BodyLandmarkType.RIGHT_INDEX,
        PoseLandmark.LEFT_THUMB to BodyLandmarkType.LEFT_THUMB,
        PoseLandmark.RIGHT_THUMB to BodyLandmarkType.RIGHT_THUMB,
        PoseLandmark.LEFT_HIP to BodyLandmarkType.LEFT_HIP,
        PoseLandmark.RIGHT_HIP to BodyLandmarkType.RIGHT_HIP,
        PoseLandmark.LEFT_KNEE to BodyLandmarkType.LEFT_KNEE,
        PoseLandmark.RIGHT_KNEE to BodyLandmarkType.RIGHT_KNEE,
        PoseLandmark.LEFT_ANKLE to BodyLandmarkType.LEFT_ANKLE,
        PoseLandmark.RIGHT_ANKLE to BodyLandmarkType.RIGHT_ANKLE,
        PoseLandmark.LEFT_HEEL to BodyLandmarkType.LEFT_HEEL,
        PoseLandmark.RIGHT_HEEL to BodyLandmarkType.RIGHT_HEEL,
        PoseLandmark.LEFT_FOOT_INDEX to BodyLandmarkType.LEFT_FOOT_INDEX,
        PoseLandmark.RIGHT_FOOT_INDEX to BodyLandmarkType.RIGHT_FOOT_INDEX,
    )

    /** Convert an ML Kit [Pose] into pure-Kotlin [BodyLandmark3D] coordinates for retargeting. */
    fun mapMlKitPose(pose: Pose): Map<BodyLandmarkType, BodyLandmark3D> {
        val out = HashMap<BodyLandmarkType, BodyLandmark3D>(MLKIT_TO_BODY_LANDMARK.size)
        for ((mlType, bodyType) in MLKIT_TO_BODY_LANDMARK) {
            val lm = pose.getPoseLandmark(mlType) ?: continue
            val pos = lm.position3D
            out[bodyType] = BodyLandmark3D(
                x = pos.x,
                y = pos.y,
                z = pos.z,
                visibility = lm.inFrameLikelihood,
            )
        }
        return out
    }

    /** Create a streaming on-device ML Kit [PoseDetector] for CameraX `ImageAnalysis`. */
    fun createStreamDetector(): PoseDetector {
        val options = PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
            .build()
        return PoseDetection.getClient(options)
    }

    /** Process a single CameraX [ImageProxy] frame on-device and always close [imageProxy]. */
    @OptIn(ExperimentalGetImage::class)
    fun processImageProxy(
        detector: PoseDetector,
        imageProxy: ImageProxy,
        onLandmarks: (Map<BodyLandmarkType, BodyLandmark3D>) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }
        val inputImage = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        val task = detector.process(inputImage)
        val _ = task.addOnSuccessListener { pose ->
            onLandmarks(mapMlKitPose(pose))
        }
        val _ = task.addOnFailureListener { err ->
            onError(err)
        }
        val _ = task.addOnCompleteListener {
            imageProxy.close()
        }
    }

    /** Map an [ExifInterface] orientation constant to clockwise rotation degrees for ML Kit. */
    internal fun exifOrientationToRotationDegrees(orientation: Int): Int = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_TRANSPOSE,
        -> 90

        ExifInterface.ORIENTATION_ROTATE_180 -> 180

        ExifInterface.ORIENTATION_ROTATE_270,
        ExifInterface.ORIENTATION_TRANSVERSE,
        -> 270

        else -> 0
    }

    /** Read EXIF orientation from [uri] and return clockwise rotation degrees (`0`, `90`, `180`, `270`). */
    internal fun readExifRotationDegrees(
        contentResolver: ContentResolver,
        uri: Uri,
    ): Int = try {
        contentResolver.openInputStream(uri)?.use { stream ->
            val exif = ExifInterface(stream)
            val orientation = exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
            exifOrientationToRotationDegrees(orientation)
        } ?: 0
    } catch (_: IOException) {
        0
    } catch (_: SecurityException) {
        0
    } catch (_: IllegalArgumentException) {
        0
    }

    /** Detect 3D body landmarks on-device from a user-selected photo [uri]. */
    suspend fun detectPoseFromUri(
        context: Context,
        uri: Uri,
    ): Result<Map<BodyLandmarkType, BodyLandmark3D>> = withContext(Dispatchers.IO) {
        try {
            val bitmap = BoundedBitmapDecoder.decodeUri(
                contentResolver = context.contentResolver,
                uri = uri,
                maxEdgePx = MAX_PHOTO_POSE_EDGE_PX,
            ) ?: return@withContext Result.failure(IOException())
            try {
                val rotationDegrees = readExifRotationDegrees(context.contentResolver, uri)
                val inputImage = InputImage.fromBitmap(bitmap, rotationDegrees)
                val options = PoseDetectorOptions.Builder()
                    .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE)
                    .build()
                val detector = PoseDetection.getClient(options)
                try {
                    val pose = suspendCancellableCoroutine<Pose> { cont ->
                        val task = detector.process(inputImage)
                        val _ = task.addOnSuccessListener { result ->
                            if (cont.isActive) cont.resume(result)
                        }
                        val _ = task.addOnFailureListener { err ->
                            if (cont.isActive) cont.resumeWithException(err)
                        }
                        val _ = task.addOnCanceledListener {
                            if (cont.isActive) cont.cancel()
                        }
                    }
                    Result.success(mapMlKitPose(pose))
                } finally {
                    detector.close()
                }
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
