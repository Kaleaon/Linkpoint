package app.linkpoint.viewer.ui.poser

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import app.linkpoint.core.scene.BonePositionOffset
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.FaceBlendshapeRetargeter
import app.linkpoint.core.scene.FaceCaptureFrame
import app.linkpoint.core.scene.FaceRetargetOptions
import app.linkpoint.core.scene.LiveFacialOverride
import app.linkpoint.viewer.PrivacyShieldState
import app.linkpoint.viewer.world.DevicePowerState
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Reason why live camera facial puppeteering is currently paused or stopped. */
enum class LiveFacePauseReason {
    NONE,
    SEVERE_THERMAL,
    BATTERY_SAVER,
    PRIVACY_SHIELD,
    FREEZE_FRAME,
    BACKGROUNDED,
    DISCONNECTED,
    CAMERA_PERMISSION_DENIED,
    CAMERA_ERROR,
}

/** UI-facing status snapshot for [LiveFacePuppeteerController]. */
data class LiveFacePuppeteerState(
    val userRequested: Boolean = false,
    val cameraActive: Boolean = false,
    val faceDetected: Boolean = false,
    val throttledCadence: Boolean = false,
    val pauseReason: LiveFacePauseReason = LiveFacePauseReason.NONE,
    val mirrorCamera: Boolean = true,
) {
    /** True while on-device CameraX + MediaPipe live face inference is actively running. */
    val isStreaming: Boolean
        get() = userRequested && cameraActive && pauseReason == LiveFacePauseReason.NONE
}

/**
 * Runtime environmental conditions observed by [LiveFacePuppeteerController] to enforce thermal,
 * battery saver, Privacy Shield, freeze-frame, foreground, and session guardrails.
 */
data class LiveFaceGuardrailConditions(
    val powerState: DevicePowerState = DevicePowerState(),
    val privacyShield: PrivacyShieldState = PrivacyShieldState(),
    val freezeFrameEnabled: Boolean = false,
    val inForeground: Boolean = true,
    val sessionConnected: Boolean = true,
) {
    /** Non-[LiveFacePauseReason.NONE] reason requiring immediate camera shutdown, if any. */
    fun hardStopReason(): LiveFacePauseReason = when {
        !sessionConnected -> LiveFacePauseReason.DISCONNECTED
        !inForeground -> LiveFacePauseReason.BACKGROUNDED
        privacyShield.isActive -> LiveFacePauseReason.PRIVACY_SHIELD
        powerState.isSevereThermal -> LiveFacePauseReason.SEVERE_THERMAL
        powerState.osPowerSaveMode || powerState.appBatterySaver -> LiveFacePauseReason.BATTERY_SAVER
        freezeFrameEnabled -> LiveFacePauseReason.FREEZE_FRAME
        else -> LiveFacePauseReason.NONE
    }

    /** True when moderate thermal pressure warrants throttling inference cadence. */
    val shouldThrottleCadence: Boolean
        get() = powerState.thermalThrottling || powerState.isThermalPreThrottle
}

/** Handle representing an active on-device CameraX + [FaceLandmarker] streaming session. */
interface LiveFaceCameraSession {
    fun close()
}

/** Factory for binding a [LiveFaceCameraSession]. Injectable for pure-JVM unit tests. */
fun interface LiveFaceCameraSessionFactory {
    fun start(
        useFrontCamera: Boolean,
        onFrame: (FaceCaptureFrame?) -> Unit,
        onError: (Throwable) -> Unit,
        shouldProcessFrame: () -> Boolean,
    ): LiveFaceCameraSession
}

/**
 * Production CameraX + MediaPipe [FaceLandmarker] (synchronous `RunningMode.VIDEO`) session that runs
 * strictly on device with zero disk caching or network transmission.
 */
class CameraXLiveFaceSessionFactory(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
) : LiveFaceCameraSessionFactory {
    private val appContext = context.applicationContext

    override fun start(
        useFrontCamera: Boolean,
        onFrame: (FaceCaptureFrame?) -> Unit,
        onError: (Throwable) -> Unit,
        shouldProcessFrame: () -> Boolean,
    ): LiveFaceCameraSession {
        val closed = AtomicBoolean(false)
        val analysisExecutor = Executors.newSingleThreadExecutor()
        val mainExecutor = ContextCompat.getMainExecutor(appContext)
        val landmarkerResult = FaceCaptureBridge.createStreamLandmarker(
            context = appContext,
        )
        val landmarker: FaceLandmarker? = landmarkerResult.getOrNull()
        if (landmarker == null) {
            analysisExecutor.shutdown()
            landmarkerResult.exceptionOrNull()?.let(onError)
            return object : LiveFaceCameraSession {
                override fun close() = Unit
            }
        }

        val lock = Any()
        var boundProvider: ProcessCameraProvider? = null
        var boundAnalysis: ImageAnalysis? = null

        val providerFuture = ProcessCameraProvider.getInstance(appContext)
        providerFuture.addListener(
            {
                if (closed.get()) return@addListener
                runCatching {
                    val cameraProvider = providerFuture.get()
                    if (closed.get()) return@runCatching
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .apply {
                            setAnalyzer(analysisExecutor) { imageProxy ->
                                if (closed.get() || !shouldProcessFrame()) {
                                    imageProxy.close()
                                } else {
                                    FaceCaptureBridge.processImageProxy(
                                        landmarker = landmarker,
                                        imageProxy = imageProxy,
                                        onFrame = { frame ->
                                            if (!closed.get()) onFrame(frame)
                                        },
                                        onError = { err ->
                                            if (!closed.get()) onError(err)
                                        },
                                    )
                                }
                            }
                        }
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
                    val _ = cameraProvider.bindToLifecycle(lifecycleOwner, selector, analysis)
                    synchronized(lock) {
                        if (closed.get()) {
                            cameraProvider.unbind(analysis)
                        } else {
                            boundProvider = cameraProvider
                            boundAnalysis = analysis
                        }
                    }
                }.onFailure { err ->
                    if (!closed.get()) onError(err)
                }
            },
            mainExecutor,
        )

        return object : LiveFaceCameraSession {
            override fun close() {
                if (!closed.compareAndSet(false, true)) return
                val providerToUnbind: ProcessCameraProvider?
                val analysisToUnbind: ImageAnalysis?
                synchronized(lock) {
                    providerToUnbind = boundProvider
                    analysisToUnbind = boundAnalysis
                    boundProvider = null
                    boundAnalysis = null
                }
                if (providerToUnbind != null && analysisToUnbind != null) {
                    val unbindAction = Runnable {
                        val _ = runCatching { providerToUnbind.unbind(analysisToUnbind) }
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        unbindAction.run()
                    } else {
                        mainExecutor.execute(unbindAction)
                    }
                }
                val _ = runCatching { landmarker.close() }
                analysisExecutor.shutdown()
            }
        }
    }
}

/**
 * Controller coordinating on-device live face puppeteering during normal world play.
 *
 * - Streams CameraX `ImageAnalysis` frames through [FaceCaptureBridge.createStreamLandmarker]
 *   (synchronous `RunningMode.VIDEO`) and retargets them via [FaceBlendshapeRetargeter.retarget] with
 *   [FaceRetargetOptions.LIVE_STREAM_SMOOTHING_ALPHA] (`0.4f`).
 * - Emits ephemeral [LiveFacialOverride]s that never touch Poser Studio's `AvatarPoseState` or
 *   `EditHistoryStack`.
 * - Enforces thermal throttling cadence, severe thermal / battery saver / Privacy Shield /
 *   freeze-frame / background / disconnect hard-stops so voice lip-sync resumes automatically.
 */
class LiveFacePuppeteerController(
    private val sessionFactory: LiveFaceCameraSessionFactory,
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private val lock = Any()
    private var activeSession: LiveFaceCameraSession? = null
    private var conditions: LiveFaceGuardrailConditions = LiveFaceGuardrailConditions()
    private var previousRotations: Map<String, BoneRotationDeg> = emptyMap()
    private var previousPositions: Map<String, BonePositionOffset> = emptyMap()
    private var lastProcessedFrameMs: Long = Long.MIN_VALUE

    private val _state = MutableStateFlow(LiveFacePuppeteerState())
    val state: StateFlow<LiveFacePuppeteerState> = _state.asStateFlow()

    private val _liveFaceOverrides = MutableStateFlow(LiveFacialOverride.EMPTY)
    val liveFaceOverrides: StateFlow<LiveFacialOverride> = _liveFaceOverrides.asStateFlow()

    /** Enable or disable live camera puppeteering in response to user HUD toggle. */
    fun setEnabled(enabled: Boolean) {
        val sessionToClose: LiveFaceCameraSession?
        synchronized(lock) {
            if (!enabled) {
                sessionToClose = stopSessionLocked(
                    userRequested = false,
                    pauseReason = LiveFacePauseReason.NONE,
                )
            } else {
                val hardStop = conditions.hardStopReason()
                if (hardStop != LiveFacePauseReason.NONE) {
                    sessionToClose = stopSessionLocked(
                        userRequested = false,
                        pauseReason = hardStop,
                    )
                } else if (activeSession != null) {
                    sessionToClose = null
                    _state.value = _state.value.copy(
                        userRequested = true,
                        cameraActive = true,
                        throttledCadence = conditions.shouldThrottleCadence,
                        pauseReason = LiveFacePauseReason.NONE,
                    )
                } else {
                    sessionToClose = null
                    startSessionLocked()
                }
            }
        }
        sessionToClose?.close()
    }

    /** Record camera permission denial so the HUD can present a brief status notice. */
    fun onCameraPermissionDenied() {
        val sessionToClose: LiveFaceCameraSession?
        synchronized(lock) {
            sessionToClose = stopSessionLocked(
                userRequested = false,
                pauseReason = LiveFacePauseReason.CAMERA_PERMISSION_DENIED,
            )
        }
        sessionToClose?.close()
    }

    /**
     * Update live thermal, battery saver, Privacy Shield, freeze-frame, foreground, and session
     * connection conditions. Immediately stops camera inference on any hard-stop guardrail.
     */
    fun updateConditions(next: LiveFaceGuardrailConditions) {
        val sessionToClose: LiveFaceCameraSession?
        synchronized(lock) {
            conditions = next
            val current = _state.value
            val hardStop = next.hardStopReason()
            if (hardStop != LiveFacePauseReason.NONE) {
                val shouldPreserveUserIntent = current.userRequested &&
                    hardStop == LiveFacePauseReason.FREEZE_FRAME
                val reportedReason = if (current.userRequested || current.cameraActive) {
                    hardStop
                } else {
                    current.pauseReason
                }
                sessionToClose = stopSessionLocked(
                    userRequested = shouldPreserveUserIntent,
                    pauseReason = reportedReason,
                )
            } else {
                sessionToClose = null
                if (current.userRequested && activeSession == null) {
                    startSessionLocked()
                } else if (activeSession != null) {
                    _state.value = current.copy(
                        throttledCadence = next.shouldThrottleCadence,
                        pauseReason = LiveFacePauseReason.NONE,
                    )
                }
            }
        }
        sessionToClose?.close()
    }

    /** Immediately release CameraX and [FaceLandmarker] when the app or world view backgrounds. */
    fun onBackgrounded() {
        updateConditions(conditions.copy(inForeground = false))
    }

    /** Immediately release CameraX and [FaceLandmarker] on session disconnect. */
    fun onSessionDisconnected() {
        updateConditions(conditions.copy(sessionConnected = false))
    }

    /** Clear any transient pause reason once the HUD has acknowledged/displayed it. */
    fun clearPauseNotice() {
        synchronized(lock) {
            val current = _state.value
            if (!current.cameraActive && current.pauseReason != LiveFacePauseReason.NONE) {
                _state.value = current.copy(pauseReason = LiveFacePauseReason.NONE)
            }
        }
    }

    /** Release all camera and landmarker resources unconditionally (e.g. on view disposal). */
    fun release() {
        val sessionToClose: LiveFaceCameraSession?
        synchronized(lock) {
            sessionToClose = stopSessionLocked(
                userRequested = false,
                pauseReason = LiveFacePauseReason.NONE,
            )
        }
        sessionToClose?.close()
    }

    /**
     * Evaluate whether an incoming CameraX frame should run MediaPipe inference now, enforcing
     * normal (~30 FPS) vs thermally throttled (~10 FPS) cadence.
     */
    internal fun shouldProcessIncomingFrame(): Boolean {
        synchronized(lock) {
            if (activeSession == null || conditions.hardStopReason() != LiveFacePauseReason.NONE) {
                return false
            }
            val nowMs = clockMs()
            val minIntervalMs = if (conditions.shouldThrottleCadence) {
                THROTTLED_MIN_FRAME_INTERVAL_MS
            } else {
                DEFAULT_MIN_FRAME_INTERVAL_MS
            }
            if (lastProcessedFrameMs != Long.MIN_VALUE && (nowMs - lastProcessedFrameMs) < minIntervalMs) {
                return false
            }
            lastProcessedFrameMs = nowMs
            return true
        }
    }

    /** Process a live [FaceCaptureFrame] emitted by [FaceCaptureBridge] with EMA smoothing. */
    internal fun onFaceFrame(frame: FaceCaptureFrame?) {
        synchronized(lock) {
            if (activeSession == null || conditions.hardStopReason() != LiveFacePauseReason.NONE) {
                return
            }
            if (frame == null || frame.blendshapes.isEmpty()) {
                if (_state.value.faceDetected) {
                    _state.value = _state.value.copy(faceDetected = false)
                }
                return
            }
            val retargeted = FaceBlendshapeRetargeter.retarget(
                frame = frame,
                currentRotations = previousRotations,
                currentPositions = previousPositions,
                options = FaceRetargetOptions(
                    mirrorCamera = _state.value.mirrorCamera,
                    smoothingAlpha = FaceRetargetOptions.LIVE_STREAM_SMOOTHING_ALPHA,
                    includeHeadRotation = true,
                ),
            )
            previousRotations = retargeted.rotations
            previousPositions = retargeted.positions
            _liveFaceOverrides.value = LiveFacialOverride.fromEulerAndOffsets(
                rotations = retargeted.rotations,
                positions = retargeted.positions,
            )
            if (!_state.value.faceDetected) {
                _state.value = _state.value.copy(faceDetected = true)
            }
        }
    }

    private fun onCameraError(@Suppress("UNUSED_PARAMETER") error: Throwable) {
        val sessionToClose: LiveFaceCameraSession?
        synchronized(lock) {
            sessionToClose = stopSessionLocked(
                userRequested = false,
                pauseReason = LiveFacePauseReason.CAMERA_ERROR,
            )
        }
        sessionToClose?.close()
    }

    private fun startSessionLocked() {
        previousRotations = emptyMap()
        previousPositions = emptyMap()
        lastProcessedFrameMs = Long.MIN_VALUE
        _state.value = _state.value.copy(
            userRequested = true,
            cameraActive = true,
            faceDetected = false,
            throttledCadence = conditions.shouldThrottleCadence,
            pauseReason = LiveFacePauseReason.NONE,
        )
        val session = runCatching {
            sessionFactory.start(
                useFrontCamera = _state.value.mirrorCamera,
                onFrame = ::onFaceFrame,
                onError = ::onCameraError,
                shouldProcessFrame = ::shouldProcessIncomingFrame,
            )
        }.getOrNull()
        if (session == null) {
            activeSession = null
            _state.value = _state.value.copy(
                userRequested = false,
                cameraActive = false,
                faceDetected = false,
                pauseReason = LiveFacePauseReason.CAMERA_ERROR,
            )
            _liveFaceOverrides.value = LiveFacialOverride.EMPTY
        } else {
            activeSession = session
        }
    }

    private fun stopSessionLocked(
        userRequested: Boolean,
        pauseReason: LiveFacePauseReason,
    ): LiveFaceCameraSession? {
        val existing = activeSession
        activeSession = null
        previousRotations = emptyMap()
        previousPositions = emptyMap()
        lastProcessedFrameMs = Long.MIN_VALUE
        _liveFaceOverrides.value = LiveFacialOverride.EMPTY
        _state.value = _state.value.copy(
            userRequested = userRequested,
            cameraActive = false,
            faceDetected = false,
            throttledCadence = conditions.shouldThrottleCadence,
            pauseReason = pauseReason,
        )
        return existing
    }

    companion object {
        /** Normal live camera inference interval (~30 FPS). */
        const val DEFAULT_MIN_FRAME_INTERVAL_MS = 33L

        /** Throttled inference interval under moderate thermal pressure (~10 FPS). */
        const val THROTTLED_MIN_FRAME_INTERVAL_MS = 100L
    }
}
