package app.linkpoint.viewer.ui.poser

import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.core.scene.BodyLandmark3D
import app.linkpoint.core.scene.BodyLandmarkType
import app.linkpoint.core.scene.FaceCaptureFrame
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.CameraPermissionReason
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedInlineStatusText
import app.linkpoint.viewer.ui.rememberCameraPermissionRequester
import app.linkpoint.viewer.ui.safeLaunch
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

private const val DETECTION_ERROR_THROTTLE_MS = 2_000L

/**
 * Thread-safe, throttled reporter for live camera ML Kit / MediaPipe frame detection errors.
 * Prevents 30 fps frame failures from spamming state updates while allowing immediate reporting
 * after [reset] (called when a valid landmark or face frame arrives).
 */
internal class ThrottledDetectionErrorReporter(
    private val fallbackMessage: String,
    private val throttleMs: Long = DETECTION_ERROR_THROTTLE_MS,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val onReport: (String) -> Unit,
) {
    private val lastReportedAtMs = AtomicLong(Long.MIN_VALUE)

    fun report(error: Throwable) {
        val now = clockMs()
        while (true) {
            val prev = lastReportedAtMs.get()
            if (prev != Long.MIN_VALUE && now - prev < throttleMs) {
                return
            }
            if (lastReportedAtMs.compareAndSet(prev, now)) {
                val message = error.message?.takeIf { it.isNotBlank() } ?: fallbackMessage
                onReport(message)
                return
            }
        }
    }

    fun reset() {
        lastReportedAtMs.set(Long.MIN_VALUE)
    }
}

/** Capture pipeline mode inside [PoseCaptureDialog]. */
enum class PoseCaptureMode {
    BODY,
    FACE,
}

/**
 * Coarse detection state used to throttle live camera TalkBack announcements in
 * [PoseCaptureDialog] so consecutive frames with unchanged detection presence do not
 * chatter on every camera frame (WCAG 2.2 SC 4.1.3).
 */
internal enum class PoseCaptureLandmarkDetectionState {
    NONE,
    DETECTED,
}

internal fun resolvePoseCaptureLandmarkDetectionState(
    landmarkCount: Int,
): PoseCaptureLandmarkDetectionState = if (landmarkCount > 0) {
    PoseCaptureLandmarkDetectionState.DETECTED
} else {
    PoseCaptureLandmarkDetectionState.NONE
}

/**
 * Dialog for capturing an on-device 3D body pose (BlazePose) or 52-blendshape Bento facial
 * expression (MediaPipe Face Landmarker) from either Live Camera (front/back) or a zero-permission
 * picked photo (`ActivityResultContracts.PickVisualMedia`).
 *
 * Face capture defaults to the front camera with `mirrorCamera = true` automatically when the
 * front camera is active. When `CAMERA` permission is declined or no camera hardware is present,
 * the dialog remains fully usable with the Pick Photo workflow without crashing.
 */
@Composable
fun PoseCaptureDialog(
    onLandmarksCaptured: (landmarks: Map<BodyLandmarkType, BodyLandmark3D>, mirrorCamera: Boolean) -> Unit,
    onDismiss: () -> Unit,
    onFaceCaptured: ((frame: FaceCaptureFrame, mirrorCamera: Boolean) -> Unit)? = null,
    initialMode: PoseCaptureMode = PoseCaptureMode.BODY,
    hasCameraHardwareOverride: Boolean? = null,
    cameraPermissionGrantedOverride: Boolean? = null,
    hasRequestedCameraPermission: (() -> Boolean)? = null,
    markCameraPermissionRequested: (() -> Unit)? = null,
    photoPoseDetector: (suspend (Uri) -> Result<Map<BodyLandmarkType, BodyLandmark3D>>)? = null,
    photoFaceDetector: (suspend (Uri) -> Result<FaceCaptureFrame?>)? = null,
    liveFaceFrameOverride: FaceCaptureFrame? = null,
    liveCameraPreviewOverride: (@Composable (PoseCaptureMode, Boolean) -> Unit)? = null,
    onLiveCaptureCallbacksReady: (
        (
            onLandmarksDetected: (Map<BodyLandmarkType, BodyLandmark3D>) -> Unit,
            onDetectionError: (Throwable) -> Unit,
        ) -> Unit
    )? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

    val hasCameraHardware = hasCameraHardwareOverride ?: remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }

    val captureModeState = rememberSaveable(initialMode) { mutableStateOf(initialMode) }
    val useFrontCameraState = rememberSaveable(initialMode) { mutableStateOf(initialMode == PoseCaptureMode.FACE) }
    val liveCameraActive = rememberSaveable { mutableStateOf(false) }
    val processingPhoto = remember { mutableStateOf(false) }
    val statusMessage = rememberSaveable { mutableStateOf<String?>(null) }
    val latestLiveLandmarks = remember { mutableStateOf<Map<BodyLandmarkType, BodyLandmark3D>>(emptyMap()) }
    val latestLiveFace = remember(liveFaceFrameOverride) { mutableStateOf(liveFaceFrameOverride) }

    val cameraDeniedText = stringResource(R.string.world_poser_capture_camera_denied)
    val cameraUnavailableText = stringResource(R.string.world_poser_capture_camera_unavailable)
    val detectionFailedText = stringResource(R.string.world_poser_capture_detection_failed)
    val noPoseText = stringResource(R.string.world_poser_capture_no_pose)
    val noFaceText = stringResource(R.string.world_poser_capture_no_face)
    val photoPickerUnavailableText = stringResource(R.string.picker_photo_unavailable)

    val detectionErrorReporter = remember(detectionFailedText, mainExecutor) {
        ThrottledDetectionErrorReporter(
            fallbackMessage = detectionFailedText,
            onReport = { message ->
                mainExecutor.execute {
                    statusMessage.value = message
                }
            },
        )
    }

    val handleLiveLandmarks: (Map<BodyLandmarkType, BodyLandmark3D>) -> Unit = remember(mainExecutor, detectionErrorReporter) {
        { landmarks ->
            mainExecutor.execute {
                latestLiveLandmarks.value = landmarks
                if (landmarks.isNotEmpty()) {
                    detectionErrorReporter.reset()
                    statusMessage.value = null
                }
            }
        }
    }

    val handleLiveFace: (FaceCaptureFrame?) -> Unit = remember(mainExecutor, detectionErrorReporter) {
        { frame ->
            mainExecutor.execute {
                latestLiveFace.value = frame
                if (frame != null && frame.blendshapes.isNotEmpty()) {
                    detectionErrorReporter.reset()
                    statusMessage.value = null
                }
            }
        }
    }

    val handleDetectionError: (Throwable) -> Unit = remember(detectionErrorReporter) {
        { err -> detectionErrorReporter.report(err) }
    }

    if (onLiveCaptureCallbacksReady != null) {
        SideEffect {
            onLiveCaptureCallbacksReady(handleLiveLandmarks, handleDetectionError)
        }
    }

    var localCameraPermissionRequested by remember { mutableStateOf(false) }
    val cameraPermissionRequester = rememberCameraPermissionRequester(
        reason = CameraPermissionReason.POSE_CAPTURE,
        hasRequestedPermission = {
            hasRequestedCameraPermission?.invoke() ?: localCameraPermissionRequested
        },
        markPermissionRequested = {
            localCameraPermissionRequested = true
            markCameraPermissionRequested?.invoke()
        },
        checkPermissionOverride = cameraPermissionGrantedOverride?.let { granted -> { granted } },
    )

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        processingPhoto.value = true
        statusMessage.value = null
        val mode = captureModeState.value
        scope.launch {
            if (mode == PoseCaptureMode.FACE && onFaceCaptured != null) {
                val result = if (photoFaceDetector != null) {
                    photoFaceDetector(uri)
                } else {
                    FaceCaptureBridge.detectFaceFromUri(context, uri)
                }
                processingPhoto.value = false
                result.fold(
                    onSuccess = { frame ->
                        if (frame == null || frame.blendshapes.isEmpty()) {
                            statusMessage.value = noFaceText
                        } else {
                            onFaceCaptured(frame, false)
                        }
                    },
                    onFailure = { err ->
                        statusMessage.value = err.message ?: noFaceText
                    },
                )
            } else {
                val result = if (photoPoseDetector != null) {
                    photoPoseDetector(uri)
                } else {
                    PoseCaptureBridge.detectPoseFromUri(context, uri)
                }
                processingPhoto.value = false
                result.fold(
                    onSuccess = { landmarks ->
                        if (landmarks.isEmpty()) {
                            statusMessage.value = noPoseText
                        } else {
                            onLandmarksCaptured(landmarks, false)
                        }
                    },
                    onFailure = { err ->
                        statusMessage.value = err.message ?: noPoseText
                    },
                )
            }
        }
    }

    val captureMode = captureModeState.value
    val useFrontCamera = useFrontCameraState.value
    val mirrorCamera = useFrontCamera
    val isLive = liveCameraActive.value
    val isProcessing = processingPhoto.value
    val currentStatus = statusMessage.value
    val liveLandmarks = latestLiveLandmarks.value
    val liveFace = latestLiveFace.value
    val canCaptureLiveFrame = when (captureMode) {
        PoseCaptureMode.BODY -> liveLandmarks.isNotEmpty()
        PoseCaptureMode.FACE -> liveFace != null && liveFace.blendshapes.isNotEmpty() && onFaceCaptured != null
    }

    ThemedDialog(
        title = stringResource(R.string.world_poser_capture_dialog_title),
        onDismissRequest = onDismiss,
        confirmButton = {
            if (isLive) {
                ThemedButton(
                    onClick = {
                        when (captureMode) {
                            PoseCaptureMode.BODY -> {
                                if (liveLandmarks.isEmpty()) {
                                    statusMessage.value = noPoseText
                                } else {
                                    onLandmarksCaptured(liveLandmarks, mirrorCamera)
                                }
                            }

                            PoseCaptureMode.FACE -> {
                                if (liveFace == null || liveFace.blendshapes.isEmpty() || onFaceCaptured == null) {
                                    statusMessage.value = noFaceText
                                } else {
                                    onFaceCaptured(liveFace, mirrorCamera)
                                }
                            }
                        }
                    },
                    enabled = canCaptureLiveFrame,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("poser_capture_frame_button"),
                ) {
                    Text(stringResource(R.string.world_poser_capture_frame_action))
                }
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("poser_capture_cancel_button"),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    ) {
        val density = LocalLinkpointLook.current.densityTokens
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("poser_capture_dialog_body"),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Text(
                text = stringResource(R.string.world_poser_capture_dialog_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            CaptureModeAndCameraRow(
                captureMode = captureMode,
                showFaceMode = onFaceCaptured != null,
                useFrontCamera = useFrontCamera,
                onSelectMode = { nextMode ->
                    captureModeState.value = nextMode
                    useFrontCameraState.value = (nextMode == PoseCaptureMode.FACE)
                    statusMessage.value = null
                    latestLiveLandmarks.value = emptyMap()
                    latestLiveFace.value = liveFaceFrameOverride
                },
                onToggleCamera = {
                    useFrontCameraState.value = !useFrontCameraState.value
                },
            )

            if (isLive) {
                if (liveCameraPreviewOverride != null) {
                    liveCameraPreviewOverride(captureMode, useFrontCamera)
                } else {
                    key(captureMode, useFrontCamera) {
                        LiveCameraCapturePreview(
                            captureMode = captureMode,
                            useFrontCamera = useFrontCamera,
                            onLandmarksDetected = handleLiveLandmarks,
                            onFaceDetected = handleLiveFace,
                            onDetectionError = handleDetectionError,
                            onCameraError = { err ->
                                liveCameraActive.value = false
                                statusMessage.value = err.message?.takeIf { it.isNotBlank() } ?: cameraUnavailableText
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(260.dp)
                                .testTag("poser_capture_camera_preview"),
                        )
                    }
                }
                LiveCaptureHintText(
                    captureMode = captureMode,
                    liveLandmarksCount = liveLandmarks.size,
                    liveFace = liveFace,
                )
            }

            if (isProcessing) {
                LinkpointLoadingState(
                    layout = LinkpointLoadingLayout.Inline,
                    size = 18.dp,
                    label = stringResource(
                        if (captureMode == PoseCaptureMode.FACE) {
                            R.string.world_poser_capture_face_processing
                        } else {
                            R.string.world_poser_capture_processing
                        },
                    ),
                    labelStyle = MaterialTheme.typography.bodySmall,
                    labelColor = MaterialTheme.colorScheme.onSurface,
                    contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: LinkpointLoadingLayout.Inline embedded inside dialog column
                    modifier = Modifier.testTag("poser_capture_processing_indicator"),
                )
            }

            currentStatus?.let { msg ->
                ThemedInlineStatusText(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    liveRegionMode = LiveRegionMode.Assertive,
                    modifier = Modifier.testTag("poser_capture_status_message"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                ThemedButton(
                    onClick = {
                        if (!hasCameraHardware) {
                            statusMessage.value = cameraUnavailableText
                        } else {
                            cameraPermissionRequester.request(
                                onGranted = {
                                    statusMessage.value = null
                                    liveCameraActive.value = true
                                },
                                onDenied = {
                                    liveCameraActive.value = false
                                    statusMessage.value = cameraDeniedText
                                },
                            )
                        }
                    },
                    enabled = !isProcessing,
                    variant = if (isLive) ThemedButtonVariant.OUTLINED else ThemedButtonVariant.PRIMARY,
                    selected = isLive,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("poser_capture_live_camera_button"),
                ) {
                    Icon(Icons.Filled.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.world_poser_capture_camera_live))
                }
                ThemedButton(
                    onClick = {
                        liveCameraActive.value = false
                        val _ = photoPickerLauncher.safeLaunch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        ) {
                            statusMessage.value = photoPickerUnavailableText
                        }
                    },
                    enabled = !isProcessing,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("poser_capture_pick_photo_button"),
                ) {
                    Icon(Icons.Filled.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.world_poser_capture_pick_photo))
                }
            }
        }
    }
}

@Composable
private fun CaptureModeAndCameraRow(
    captureMode: PoseCaptureMode,
    showFaceMode: Boolean,
    useFrontCamera: Boolean,
    onSelectMode: (PoseCaptureMode) -> Unit,
    onToggleCamera: () -> Unit,
) {
    val density = LocalLinkpointLook.current.densityTokens
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showFaceMode) {
            Row(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                ThemedChip(
                    selected = captureMode == PoseCaptureMode.BODY,
                    onClick = { onSelectMode(PoseCaptureMode.BODY) },
                    label = { Text(stringResource(R.string.world_poser_capture_mode_body)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("poser_capture_mode_body"),
                )
                ThemedChip(
                    selected = captureMode == PoseCaptureMode.FACE,
                    onClick = { onSelectMode(PoseCaptureMode.FACE) },
                    label = { Text(stringResource(R.string.world_poser_capture_mode_face)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("poser_capture_mode_face"),
                )
            }
        }
        Spacer(Modifier.weight(1f))
        ThemedButton(
            onClick = onToggleCamera,
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("poser_capture_camera_switch_button"),
        ) {
            Icon(Icons.Filled.Cameraswitch, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(
                    if (useFrontCamera) {
                        R.string.world_poser_capture_camera_front
                    } else {
                        R.string.world_poser_capture_camera_back
                    },
                ),
            )
        }
    }
}

@Composable
private fun LiveCaptureHintText(
    captureMode: PoseCaptureMode,
    liveLandmarksCount: Int,
    liveFace: FaceCaptureFrame?,
) {
    val activeFaceCount = liveFace?.blendshapes?.count { (k, v) -> k != "_neutral" && v >= 0.05f } ?: 0
    val detectedCount = when (captureMode) {
        PoseCaptureMode.BODY -> liveLandmarksCount
        PoseCaptureMode.FACE -> activeFaceCount
    }
    val detectionState = resolvePoseCaptureLandmarkDetectionState(detectedCount)
    val latchedCount = remember(captureMode, detectionState) { detectedCount }
    val bodyHintText = stringResource(R.string.world_poser_capture_camera_hint)
    val faceHintText = stringResource(R.string.world_poser_capture_face_hint)
    val text = when (captureMode) {
        PoseCaptureMode.BODY -> {
            if (liveLandmarksCount > 0) {
                pluralStringResource(
                    R.plurals.world_poser_capture_landmarks_detected,
                    liveLandmarksCount,
                    liveLandmarksCount,
                    bodyHintText,
                )
            } else {
                bodyHintText
            }
        }

        PoseCaptureMode.FACE -> {
            if (activeFaceCount > 0) {
                pluralStringResource(
                    R.plurals.world_poser_capture_blendshapes_detected,
                    activeFaceCount,
                    activeFaceCount,
                    faceHintText,
                )
            } else {
                faceHintText
            }
        }
    }
    val announcement = when (captureMode) {
        PoseCaptureMode.BODY -> when (detectionState) {
            PoseCaptureLandmarkDetectionState.DETECTED -> pluralStringResource(
                R.plurals.world_poser_capture_landmarks_detected,
                latchedCount,
                latchedCount,
                bodyHintText,
            )

            PoseCaptureLandmarkDetectionState.NONE -> bodyHintText
        }

        PoseCaptureMode.FACE -> when (detectionState) {
            PoseCaptureLandmarkDetectionState.DETECTED -> pluralStringResource(
                R.plurals.world_poser_capture_blendshapes_detected,
                latchedCount,
                latchedCount,
                faceHintText,
            )

            PoseCaptureLandmarkDetectionState.NONE -> faceHintText
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .testTag("poser_capture_landmark_status")
            .clearAndSetSemantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = announcement
            },
    )
}

internal val LIVE_CAPTURE_ANALYSIS_TARGET_SIZE = Size(640, 480)

internal fun createLiveCaptureImageAnalysis(): ImageAnalysis {
    val resolutionSelector = ResolutionSelector.Builder()
        .setResolutionStrategy(
            ResolutionStrategy(
                LIVE_CAPTURE_ANALYSIS_TARGET_SIZE,
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
            ),
        )
        .build()
    return ImageAnalysis.Builder()
        .setResolutionSelector(resolutionSelector)
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .build()
}

@Composable
private fun LiveCameraCapturePreview(
    captureMode: PoseCaptureMode,
    useFrontCamera: Boolean,
    onLandmarksDetected: (Map<BodyLandmarkType, BodyLandmark3D>) -> Unit,
    onFaceDetected: (FaceCaptureFrame?) -> Unit,
    onDetectionError: (Throwable) -> Unit,
    onCameraError: (Throwable) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val bodyDetector = remember(captureMode) {
        if (captureMode == PoseCaptureMode.BODY) PoseCaptureBridge.createStreamDetector() else null
    }
    val faceLandmarkerResult = remember(captureMode) {
        if (captureMode == PoseCaptureMode.FACE) {
            FaceCaptureBridge.createStreamLandmarker(
                context = context,
            )
        } else {
            null
        }
    }
    val faceLandmarker = faceLandmarkerResult?.getOrNull()

    DisposableEffect(captureMode, useFrontCamera) {
        faceLandmarkerResult?.exceptionOrNull()?.let(onCameraError)
        onDispose {
            val _ = runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
            bodyDetector?.close()
            faceLandmarker?.close()
            analysisExecutor.shutdown()
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            factory = { ctx ->
                val previewView = PreviewView(ctx)
                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener(
                    {
                        runCatching {
                            val cameraProvider = providerFuture.get()
                            val preview = Preview.Builder().build().apply {
                                surfaceProvider = previewView.surfaceProvider
                            }
                            val analysis = createLiveCaptureImageAnalysis()
                                .apply {
                                    setAnalyzer(analysisExecutor) { imageProxy ->
                                        when {
                                            bodyDetector != null -> {
                                                PoseCaptureBridge.processImageProxy(
                                                    detector = bodyDetector,
                                                    imageProxy = imageProxy,
                                                    onLandmarks = onLandmarksDetected,
                                                    onError = onDetectionError,
                                                )
                                            }

                                            faceLandmarker != null -> {
                                                FaceCaptureBridge.processImageProxy(
                                                    landmarker = faceLandmarker,
                                                    imageProxy = imageProxy,
                                                    onFrame = onFaceDetected,
                                                    onError = onDetectionError,
                                                )
                                            }

                                            else -> imageProxy.close()
                                        }
                                    }
                                }
                            cameraProvider.unbindAll()
                            val preferred = if (useFrontCamera) {
                                CameraSelector.DEFAULT_FRONT_CAMERA
                            } else {
                                CameraSelector.DEFAULT_BACK_CAMERA
                            }
                            val fallback = if (useFrontCamera) {
                                CameraSelector.DEFAULT_BACK_CAMERA
                            } else {
                                CameraSelector.DEFAULT_FRONT_CAMERA
                            }
                            val selector = if (cameraProvider.hasCamera(preferred)) preferred else fallback
                            val _ = cameraProvider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                        }.onFailure(onCameraError)
                    },
                    ContextCompat.getMainExecutor(ctx),
                )
                previewView
            },
            modifier = Modifier.fillMaxWidth().height(260.dp),
        )
    }
}
