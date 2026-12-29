package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.core.image.LocalTextureRegistry
import app.linkpoint.viewer.BoundedBitmapDecoder
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import android.util.Size as AndroidSize

internal fun buildCameraCaptureResolutionSelector(
    maxDimension: Int = LocalTextureRegistry.MAX_DIMENSION,
): ResolutionSelector {
    val clampedCap = maxDimension.coerceIn(1, LocalTextureRegistry.MAX_DIMENSION)
    return ResolutionSelector.Builder()
        .setResolutionStrategy(
            ResolutionStrategy(
                AndroidSize(clampedCap, clampedCap),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
            ),
        )
        .build()
}

internal fun decodeAndCropCapturedJpeg(
    bytes: ByteArray,
    rotationDegrees: Int,
    maxDimension: Int = LocalTextureRegistry.MAX_DIMENSION,
): Bitmap {
    val clampedCap = maxDimension.coerceIn(1, LocalTextureRegistry.MAX_DIMENSION)
    val raw = BoundedBitmapDecoder.decodeByteArray(
        bytes = bytes,
        maxEdgePx = clampedCap,
        preserveMinimumResolution = true,
    ) ?: error("Failed to decode captured frame")
    return try {
        LocalTextureBitmapHelper.cropSquareAndScalePot(
            source = raw,
            rotationDegrees = rotationDegrees,
            maxDimension = clampedCap,
        )
    } finally {
        if (!raw.isRecycled) raw.recycle()
    }
}

internal interface CameraCaptureHandle {
    fun takePicture(
        onSuccess: (Bitmap) -> Unit,
        onError: (Throwable) -> Unit,
    )
}

internal typealias CameraSessionBinder = (
    previewView: PreviewView,
    lifecycleOwner: LifecycleOwner,
    useFrontCamera: Boolean,
    captureExecutor: ExecutorService,
    dialogDisposed: AtomicBoolean,
    onBound: (CameraCaptureHandle) -> Unit,
    onError: (Throwable) -> Unit,
) -> () -> Unit

private fun createDefaultCameraSessionBinder(maxDimension: Int): CameraSessionBinder = {
        previewView,
        lifecycleOwner,
        useFrontCamera,
        captureExecutor,
        dialogDisposed,
        onBound,
        onError,
    ->
    defaultCameraSessionBinder(
        previewView = previewView,
        lifecycleOwner = lifecycleOwner,
        useFrontCamera = useFrontCamera,
        captureExecutor = captureExecutor,
        dialogDisposed = dialogDisposed,
        maxDimension = maxDimension,
        onBound = onBound,
        onError = onError,
    )
}

private fun defaultCameraSessionBinder(
    previewView: PreviewView,
    lifecycleOwner: LifecycleOwner,
    useFrontCamera: Boolean,
    captureExecutor: ExecutorService,
    dialogDisposed: AtomicBoolean,
    maxDimension: Int,
    onBound: (CameraCaptureHandle) -> Unit,
    onError: (Throwable) -> Unit,
): () -> Unit {
    val ctx = previewView.context
    val mainExecutor = ContextCompat.getMainExecutor(ctx)
    val clampedCap = maxDimension.coerceIn(1, LocalTextureRegistry.MAX_DIMENSION)
    var effectDisposed = false
    var resolvedProvider: ProcessCameraProvider? = null
    val providerFuture = ProcessCameraProvider.getInstance(ctx)
    providerFuture.addListener(
        {
            runCatching {
                val provider = providerFuture.get()
                if (effectDisposed || dialogDisposed.get()) {
                    provider.unbindAll()
                    return@runCatching
                }
                resolvedProvider = provider
                val preview = Preview.Builder().build().apply {
                    surfaceProvider = previewView.surfaceProvider
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(buildCameraCaptureResolutionSelector(clampedCap))
                    .build()
                provider.unbindAll()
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
                val selector = when {
                    provider.hasCamera(preferred) -> preferred
                    provider.hasCamera(fallback) -> fallback
                    else -> error(ctx.getString(R.string.upload_camera_unavailable))
                }
                val _ = provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                onBound(
                    object : CameraCaptureHandle {
                        override fun takePicture(
                            onSuccess: (Bitmap) -> Unit,
                            onError: (Throwable) -> Unit,
                        ) {
                            if (dialogDisposed.get() || captureExecutor.isShutdown) return
                            capture.takePicture(
                                captureExecutor,
                                object : ImageCapture.OnImageCapturedCallback() {
                                    override fun onCaptureSuccess(image: ImageProxy) {
                                        if (dialogDisposed.get()) {
                                            image.close()
                                            return
                                        }
                                        val result = runCatching {
                                            val rotation = image.imageInfo.rotationDegrees
                                            val buffer = image.planes[0].buffer
                                            val bytes = ByteArray(buffer.remaining())
                                            val _ = buffer.get(bytes)
                                            decodeAndCropCapturedJpeg(
                                                bytes = bytes,
                                                rotationDegrees = rotation,
                                                maxDimension = clampedCap,
                                            )
                                        }
                                        image.close()
                                        mainExecutor.execute {
                                            result.onSuccess(onSuccess).onFailure(onError)
                                        }
                                    }

                                    override fun onError(exception: ImageCaptureException) {
                                        mainExecutor.execute {
                                            onError(exception)
                                        }
                                    }
                                },
                            )
                        }
                    },
                )
            }.onFailure { err ->
                if (!effectDisposed && !dialogDisposed.get()) {
                    onError(err)
                }
            }
        },
        mainExecutor,
    )
    return {
        effectDisposed = true
        val _ = runCatching { resolvedProvider?.unbindAll() }
    }
}

/**
 * CameraX square-crop texture capture dialog with optional 2x2 tile-edge preview.
 *
 * Caller MUST verify/request `Manifest.permission.CAMERA` on demand before showing this dialog.
 */
@Composable
internal fun CameraTextureCaptureDialog(
    onCaptured: (bitmap: Bitmap, suggestedName: String) -> Unit,
    onDismiss: () -> Unit,
    isConfirmBusy: Boolean = false,
    restoreFocusRequester: FocusRequester? = null,
    cameraSessionBinder: CameraSessionBinder? = null,
    maxDimension: Int = LocalTextureRegistry.MAX_DIMENSION,
    initialCapturedBitmap: Bitmap? = null,
    cameraBinder: (
        (
            previewView: PreviewView,
            lifecycleOwner: LifecycleOwner,
            useFrontCamera: Boolean,
            onBound: (ImageCapture) -> Unit,
            onError: (String) -> Unit,
        ) -> Unit
    )? = null,
    onSnapAction: ((ImageCapture, onSuccess: (Bitmap) -> Unit, onFailure: (String) -> Unit) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    val clampedCap = maxDimension.coerceIn(1, LocalTextureRegistry.MAX_DIMENSION)
    val captureExecutor = remember { Executors.newSingleThreadExecutor() }
    val dialogDisposed = remember { AtomicBoolean(false) }
    val transferredBitmap = remember { AtomicReference<Bitmap?>(null) }

    var useFrontCamera by remember { mutableStateOf(false) }
    var bindRetryNonce by remember { mutableIntStateOf(0) }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var captureHandle by remember { mutableStateOf<CameraCaptureHandle?>(null) }
    var capturedBitmap by remember(initialCapturedBitmap) { mutableStateOf(initialCapturedBitmap) }
    var tilePreviewEnabled by remember { mutableStateOf(false) }
    var captureBusy by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            dialogDisposed.set(true)
            captureExecutor.shutdown()
        }
    }

    DisposableEffect(capturedBitmap) {
        val bitmap = capturedBitmap
        onDispose {
            if (bitmap != null && bitmap !== initialCapturedBitmap && transferredBitmap.get() !== bitmap && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    DisposableEffect(previewView, lifecycleOwner, useFrontCamera, clampedCap, cameraSessionBinder, cameraBinder, bindRetryNonce) {
        val activePreviewView = previewView
        if (activePreviewView == null) {
            captureHandle = null
            onDispose {}
        } else {
            val activeBinder: CameraSessionBinder = cameraSessionBinder
                ?: cameraBinder?.let { legacyBinder ->
                    { view, owner, front, executor, disposed, onBound, onError ->
                        var effectDisposed = false
                        val mainExecutor = ContextCompat.getMainExecutor(ctx)
                        legacyBinder(
                            view,
                            owner,
                            front,
                            { imageCapture ->
                                if (!effectDisposed && !disposed.get()) {
                                    onBound(
                                        object : CameraCaptureHandle {
                                            override fun takePicture(
                                                onSuccess: (Bitmap) -> Unit,
                                                onError: (Throwable) -> Unit,
                                            ) {
                                                if (disposed.get() || executor.isShutdown) return
                                                if (onSnapAction != null) {
                                                    onSnapAction(
                                                        imageCapture,
                                                        onSuccess,
                                                        { errMsg -> onError(IllegalStateException(errMsg)) },
                                                    )
                                                } else {
                                                    imageCapture.takePicture(
                                                        executor,
                                                        object : ImageCapture.OnImageCapturedCallback() {
                                                            override fun onCaptureSuccess(image: ImageProxy) {
                                                                if (disposed.get()) {
                                                                    image.close()
                                                                    return
                                                                }
                                                                val result = runCatching {
                                                                    val rotation = image.imageInfo.rotationDegrees
                                                                    val buffer = image.planes[0].buffer
                                                                    val bytes = ByteArray(buffer.remaining())
                                                                    val _ = buffer.get(bytes)
                                                                    decodeAndCropCapturedJpeg(
                                                                        bytes = bytes,
                                                                        rotationDegrees = rotation,
                                                                        maxDimension = clampedCap,
                                                                    )
                                                                }
                                                                image.close()
                                                                mainExecutor.execute {
                                                                    result.onSuccess(onSuccess).onFailure(onError)
                                                                }
                                                            }

                                                            override fun onError(exception: ImageCaptureException) {
                                                                mainExecutor.execute {
                                                                    onError(exception)
                                                                }
                                                            }
                                                        },
                                                    )
                                                }
                                            }
                                        },
                                    )
                                }
                            },
                            { errMsg ->
                                if (!effectDisposed && !disposed.get()) {
                                    onError(IllegalStateException(errMsg))
                                }
                            },
                        )
                        val unbindLegacy: () -> Unit = { effectDisposed = true }
                        unbindLegacy
                    }
                }
                ?: createDefaultCameraSessionBinder(clampedCap)
            val unbind = activeBinder(
                activePreviewView,
                lifecycleOwner,
                useFrontCamera,
                captureExecutor,
                dialogDisposed,
                { handle ->
                    captureHandle = handle
                    cameraError = null
                },
                { err ->
                    captureHandle = null
                    cameraError = err.message ?: ctx.getString(R.string.upload_camera_unavailable)
                },
            )
            onDispose {
                captureHandle = null
                unbind()
            }
        }
    }

    ThemedDialog(
        title = stringResource(R.string.upload_camera_dialog_title),
        onDismissRequest = {
            if (!isConfirmBusy) {
                onDismiss()
            }
        },
        restoreFocusRequester = restoreFocusRequester,
        dismissButton = {
            ThemedButton(
                enabled = !isConfirmBusy,
                onClick = onDismiss,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("camera_capture_cancel_btn"),
            ) {
                Text(stringResource(R.string.world_build_studio_close))
            }
        },
        confirmButton = {
            val previewBmp = capturedBitmap?.takeUnless { it.isRecycled }
            if (previewBmp != null) {
                ThemedButton(
                    enabled = !isConfirmBusy,
                    onClick = {
                        val stamp = System.currentTimeMillis() / 1000L
                        transferredBitmap.set(previewBmp)
                        onCaptured(previewBmp, "camera_texture_$stamp.png")
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("camera_capture_use_btn"),
                ) {
                    if (isConfirmBusy) {
                        CrystalLoader(
                            size = 18.dp,
                            variant = CrystalLoaderVariant.Inline,
                            modifier = Modifier.testTag("camera_capture_use_busy"),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.upload_camera_encoding))
                    } else {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.upload_camera_use_photo))
                    }
                }
            } else {
                ThemedButton(
                    enabled = captureHandle != null && !captureBusy,
                    onClick = {
                        val cap = captureHandle ?: return@ThemedButton
                        captureBusy = true
                        cameraError = null
                        cap.takePicture(
                            onSuccess = { bmp ->
                                if (dialogDisposed.get()) {
                                    if (!bmp.isRecycled) bmp.recycle()
                                    return@takePicture
                                }
                                captureBusy = false
                                capturedBitmap = bmp
                            },
                            onError = { err ->
                                if (dialogDisposed.get()) return@takePicture
                                captureBusy = false
                                cameraError = err.message ?: ctx.getString(R.string.upload_camera_unavailable)
                            },
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("camera_capture_snap_btn"),
                ) {
                    if (captureBusy) {
                        CrystalLoader(
                            size = 18.dp,
                            variant = CrystalLoaderVariant.Inline,
                            modifier = Modifier.testTag("camera_capture_snap_busy"),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.upload_camera_capturing))
                    } else {
                        Icon(Icons.Filled.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.upload_camera_snap))
                    }
                }
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().testTag("camera_capture_dialog"),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            val previewBmp = capturedBitmap?.takeUnless { it.isRecycled }
            if (previewBmp != null) {
                val imageBitmap = remember(previewBmp) { previewBmp.asImageBitmap() }
                ThemedSurface(
                    shape = MaterialTheme.shapes.medium,
                    containerColor = cs.surface,
                    contentColor = cs.onSurface,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(MaterialTheme.shapes.medium)
                        .testTag("camera_capture_preview_surface"),
                ) {
                    if (tilePreviewEnabled) {
                        Column(modifier = Modifier.fillMaxSize().testTag("camera_capture_tile_grid")) {
                            repeat(2) {
                                Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    repeat(2) {
                                        Image(
                                            bitmap = imageBitmap,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.weight(1f).fillMaxSize(),
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                ThemedFlowActionRow(
                    horizontalSpacing = density.listSpacing,
                    verticalSpacing = 6.dp,
                ) {
                    ThemedChip(
                        selected = tilePreviewEnabled,
                        onClick = { tilePreviewEnabled = !tilePreviewEnabled },
                        label = { Text(stringResource(R.string.upload_camera_tile_preview)) },
                        leadingIcon = { Icon(Icons.Filled.GridView, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("camera_capture_tile_toggle"),
                    )
                    ThemedButton(
                        enabled = !isConfirmBusy,
                        onClick = {
                            capturedBitmap = null
                            tilePreviewEnabled = false
                        },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("camera_capture_retake_btn"),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.upload_camera_retake))
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.upload_camera_frame_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(MaterialTheme.shapes.medium)
                        .background(Color.Black) // guardrail-allow-hardcoded-color: camera viewfinder backdrop stays black over the live preview in both themes
                        .testTag("camera_capture_viewfinder"),
                ) {
                    AndroidView(
                        factory = { viewCtx ->
                            PreviewView(viewCtx).also { previewView = it }
                        },
                        update = {},
                        onRelease = { releasedView ->
                            if (previewView === releasedView) {
                                previewView = null
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    // 1:1 square crop framing guide + rule-of-thirds grid overlay
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val inset = size.minDimension * 0.04f
                        val squareSize = size.minDimension - inset * 2f
                        val topLeft = Offset((size.width - squareSize) / 2f, (size.height - squareSize) / 2f)
                        drawRect(
                            color = Color.White.copy(alpha = 0.85f), // guardrail-allow-hardcoded-color: framing grid stays white over the live camera preview in both themes
                            topLeft = topLeft,
                            size = Size(squareSize, squareSize),
                            style = Stroke(width = 2.dp.toPx()),
                        )
                        val third = squareSize / 3f
                        for (i in 1..2) {
                            drawLine(
                                color = Color.White.copy(alpha = 0.35f), // guardrail-allow-hardcoded-color: framing grid stays white over the live camera preview in both themes
                                start = Offset(topLeft.x + third * i, topLeft.y),
                                end = Offset(topLeft.x + third * i, topLeft.y + squareSize),
                                strokeWidth = 1.dp.toPx(),
                            )
                            drawLine(
                                color = Color.White.copy(alpha = 0.35f), // guardrail-allow-hardcoded-color: framing grid stays white over the live camera preview in both themes
                                start = Offset(topLeft.x, topLeft.y + third * i),
                                end = Offset(topLeft.x + squareSize, topLeft.y + third * i),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    ThemedButton(
                        onClick = { useFrontCamera = !useFrontCamera },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("camera_capture_flip_btn"),
                    ) {
                        Icon(Icons.Filled.Cameraswitch, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.upload_camera_flip))
                    }
                }
            }

            cameraError?.let { err ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = err,
                        color = cs.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f).testTag("camera_capture_error"),
                    )
                    ThemedButton(
                        onClick = {
                            cameraError = null
                            bindRetryNonce++
                        },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("camera_capture_retry_btn"),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.upload_camera_retry))
                    }
                }
            }
        }
    }
}
