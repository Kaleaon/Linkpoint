package app.linkpoint.viewer.world.shared

import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.WorldRenderEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Resolved per-frame scene culling parameters for either an active 360-degree cubemap face pass
 * or normal mono/stereo rendering.
 */
data class CubemapCullingParams(
    val pose: CameraPose,
    val camPos: Vec3,
    val camForward: Vec3,
    val viewportHeightPx: Int,
    val fovYDegrees: Float,
    val bypassBackgroundPrepCache: Boolean,
)

/**
 * Shared coordinator for 360-degree panorama cubemap frustum culling, forced scene sync
 * transitions, and post-sync rendered-frame handshakes across OpenGL ES and Filament backends.
 */
class CubemapCaptureCoordinator {
    /** Immutable per-frame snapshot captured at frame start so update and draw stay in lockstep. */
    data class FrameToken(
        val pose: CameraPose?,
        val generation: Long,
        val needsResetSync: Boolean,
    ) {
        companion object {
            val NONE = FrameToken(pose = null, generation = 0L, needsResetSync = false)
        }
    }

    /** Monotonic synchronization state observed by [awaitFaceReady] without wall-clock polling. */
    data class SyncSignal(
        val readyGeneration: Long = 0L,
        val abortedGeneration: Long = 0L,
    )

    private val lock = Any()
    private var currentPose: CameraPose? = null
    private var requestedGeneration: Long = 0L
    private var syncedGeneration: Long = 0L
    private var pendingResetSync: Boolean = false

    private val _syncSignal = MutableStateFlow(SyncSignal())
    val syncSignal: StateFlow<SyncSignal> = _syncSignal.asStateFlow()

    /**
     * Record a transition of [WorldRenderEngine.cubemapPoseOverride].
     *
     * Returns `true` if the pose changed (in which case callers must set `forceSync = true` and
     * reset frame pacing), or `false` if the requested pose matches the active pose.
     */
    fun onPoseOverrideChanged(newPose: CameraPose?): Boolean {
        val signalToEmit: SyncSignal?
        synchronized(lock) {
            if (currentPose == newPose) return false
            currentPose = newPose
            if (newPose != null) {
                requestedGeneration += 1L
                pendingResetSync = false
                signalToEmit = null
            } else {
                pendingResetSync = true
                val cur = _syncSignal.value
                signalToEmit = if (requestedGeneration > cur.abortedGeneration) {
                    cur.copy(abortedGeneration = requestedGeneration)
                } else {
                    null
                }
            }
        }
        if (signalToEmit != null) {
            _syncSignal.value = signalToEmit
        }
        return true
    }

    /**
     * Abort any in-flight [awaitFaceReady] waiter immediately when the renderer stops or is
     * destroyed so a paused surface or torn-down engine cannot hang panorama capture.
     */
    fun onLifecycleStoppedOrDestroyed() {
        val signalToEmit = synchronized(lock) {
            val cur = _syncSignal.value
            if (requestedGeneration > cur.abortedGeneration) {
                cur.copy(abortedGeneration = requestedGeneration)
            } else {
                null
            }
        }
        if (signalToEmit != null) {
            _syncSignal.value = signalToEmit
        }
    }

    /** Snapshot the active cubemap pose and generation at the start of a render frame. */
    fun beginFrame(): FrameToken = synchronized(lock) {
        FrameToken(
            pose = currentPose,
            generation = requestedGeneration,
            needsResetSync = currentPose == null && pendingResetSync,
        )
    }

    /**
     * Returns `true` when [token] still requires an immediate scene sync — either because a new
     * cubemap face has not been synced yet or because `cubemapPoseOverride` just reset to `null`.
     */
    fun needsSceneSync(token: FrameToken): Boolean = synchronized(lock) {
        if (token.pose != null) {
            token.generation == requestedGeneration && syncedGeneration < token.generation
        } else {
            token.needsResetSync || pendingResetSync
        }
    }

    /** Record that scene object culling/sync completed for [token]. */
    fun markSceneSynced(token: FrameToken) {
        synchronized(lock) {
            if (token.pose != null) {
                if (token.generation == requestedGeneration && syncedGeneration < token.generation) {
                    syncedGeneration = token.generation
                }
            } else if (currentPose == null) {
                pendingResetSync = false
            }
        }
    }

    /**
     * Record that a frame using [token] finished rendering/presenting. Emits the face-ready signal
     * only when [token] is still the active cubemap generation and already passed [markSceneSynced].
     */
    fun markFrameRendered(token: FrameToken) {
        if (token.pose == null) return
        val signalToEmit = synchronized(lock) {
            if (token.generation != requestedGeneration) return
            if (currentPose != token.pose) return
            if (syncedGeneration < token.generation) return
            val cur = _syncSignal.value
            if (token.generation > cur.readyGeneration) {
                cur.copy(readyGeneration = token.generation)
            } else {
                null
            }
        }
        if (signalToEmit != null) {
            _syncSignal.value = signalToEmit
        }
    }

    /**
     * Suspend until at least one post-sync frame has finished rendering for the currently active
     * `cubemapPoseOverride`, or return `false` on timeout, reset, or renderer stop/destroy.
     */
    suspend fun awaitFaceReady(timeoutMs: Long = DEFAULT_FACE_READY_TIMEOUT_MS): Boolean {
        val targetGeneration = synchronized(lock) {
            if (currentPose == null || requestedGeneration <= 0L) return false
            requestedGeneration
        }
        val current = _syncSignal.value
        if (current.abortedGeneration >= targetGeneration) return false
        if (current.readyGeneration >= targetGeneration) return true

        val boundedTimeoutMs = timeoutMs.coerceAtLeast(1L)
        val result = withTimeoutOrNull(boundedTimeoutMs) {
            _syncSignal.first { signal ->
                signal.readyGeneration >= targetGeneration || signal.abortedGeneration >= targetGeneration
            }
        }
        return result != null &&
            result.readyGeneration >= targetGeneration &&
            result.abortedGeneration < targetGeneration
    }

    companion object {
        const val CUBEMAP_FOV_Y_DEGREES: Float = 90f
        const val CUBEMAP_ASPECT: Float = 1f
        const val DEFAULT_FACE_READY_TIMEOUT_MS: Long = 1_500L
        const val SCRIM_COMPOSE_DELAY_MS: Long = 32L

        /**
         * Build a 90° vertical FOV, 1:1 square [FrustumCuller] from an active cubemap face pose.
         */
        fun buildCubemapFrustumCuller(
            cubemapPose: CameraPose,
            near: Float,
            far: Float,
        ): FrustumCuller = FrustumCuller.fromCamera(
            pose = cubemapPose.copy(fovYDegrees = CUBEMAP_FOV_Y_DEGREES),
            aspect = CUBEMAP_ASPECT,
            near = near,
            far = far,
        )

        /**
         * Build the active [FrustumCuller] for a frame:
         * - When [cubemapOverride] is non-null, builds a 90° vertical FOV 1:1 square frustum from
         *   the active cubemap face pose.
         * - Otherwise preserves existing stereo or mono frustum construction.
         */
        fun buildFrustumCuller(
            cubemapOverride: CameraPose?,
            monoPose: CameraPose,
            stereoEyes: Pair<CameraPose, CameraPose>?,
            viewportWidth: Int,
            viewportHeight: Int,
            monoFovDegrees: Float,
            stereoFovDegrees: Float,
            monoAspect: Float,
            near: Float,
            far: Float,
        ): FrustumCuller = when {
            cubemapOverride != null -> buildCubemapFrustumCuller(
                cubemapPose = cubemapOverride,
                near = near,
                far = far,
            )

            stereoEyes != null -> {
                val halfW = viewportWidth / 2
                val stereoAspect = halfW.toFloat() / viewportHeight.coerceAtLeast(1)
                FrustumCuller.fromStereoEyes(
                    leftEye = stereoEyes.first.copy(fovYDegrees = stereoFovDegrees),
                    rightEye = stereoEyes.second.copy(fovYDegrees = stereoFovDegrees),
                    stereoAspect = stereoAspect,
                    near = near,
                    far = far,
                )
            }

            else -> FrustumCuller.fromCamera(
                pose = monoPose.copy(fovYDegrees = monoFovDegrees),
                aspect = monoAspect,
                near = near,
                far = far,
            )
        }

        /**
         * Resolve the active culling pose, eye position, forward vector, viewport height, vertical
         * FOV, and whether to bypass [BackgroundFramePrepWorker]'s mono-camera cache.
         */
        fun resolveCullingParams(
            cubemapOverride: CameraPose?,
            monoPose: CameraPose,
            monoCamPos: Vec3,
            stereoEyes: Pair<CameraPose, CameraPose>?,
            stereoPreviewEnabled: Boolean,
            viewportWidth: Int,
            viewportHeight: Int,
            fovDegrees: Float,
        ): CubemapCullingParams {
            if (cubemapOverride != null) {
                val squareSide = minOf(viewportWidth, viewportHeight).coerceAtLeast(1)
                return CubemapCullingParams(
                    pose = cubemapOverride,
                    camPos = cubemapOverride.eye,
                    camForward = BackgroundFramePrepWorker.cameraForwardFromPose(cubemapOverride),
                    viewportHeightPx = squareSide,
                    fovYDegrees = CUBEMAP_FOV_Y_DEGREES,
                    bypassBackgroundPrepCache = true,
                )
            }
            val cullingPose = if (stereoPreviewEnabled && viewportWidth >= 2) {
                stereoEyes?.first ?: monoPose
            } else {
                monoPose
            }
            return CubemapCullingParams(
                pose = cullingPose,
                camPos = monoCamPos,
                camForward = BackgroundFramePrepWorker.cameraForwardFromPose(cullingPose),
                viewportHeightPx = viewportHeight,
                fovYDegrees = fovDegrees,
                bypassBackgroundPrepCache = false,
            )
        }

        /**
         * Compute orthonormal camera left (`-right`) and up vectors for [pose], matching Filament's
         * `Camera.getLeftVector` / `Camera.getUpVector` convention for billboarded particles.
         */
        fun computeBillboardBasis(
            pose: CameraPose,
            outLeft: FloatArray,
            outUp: FloatArray,
        ) {
            val fwd = (pose.center - pose.eye).normalized(1e-6f, Vec3(1f, 0f, 0f))
            val right = fwd.cross(pose.up).normalized(1e-6f, Vec3(0f, 1f, 0f))
            val up = right.cross(fwd).normalized(1e-6f, Vec3(0f, 0f, 1f))
            outLeft[0] = -right.x
            outLeft[1] = -right.y
            outLeft[2] = -right.z
            outUp[0] = up.x
            outUp[1] = up.y
            outUp[2] = up.z
        }
    }
}

/**
 * Capture all six 90-degree cubemap faces around [origin] using [renderer]'s post-sync rendered
 * frame handshake instead of a fixed sleep.
 *
 * Preserves the WCAG 2.3.1 static scrim delay ([scrimDelayMs]) before starting face transitions,
 * always resets [WorldRenderEngine.cubemapPoseOverride] to `null` on exit, and recycles any
 * partial captures on timeout, capture failure, or coroutine cancellation.
 */
suspend fun <T> captureCubemapFaces(
    renderer: WorldRenderEngine,
    origin: Vec3,
    perFaceTimeoutMs: Long = CubemapCaptureCoordinator.DEFAULT_FACE_READY_TIMEOUT_MS,
    scrimDelayMs: Long = CubemapCaptureCoordinator.SCRIM_COMPOSE_DELAY_MS,
    delayFn: suspend (Long) -> Unit = { delay(it) },
    captureFace: suspend () -> T?,
    recycleFace: (T) -> Unit,
): List<T>? {
    val captured = ArrayList<T>(6)
    var completed = false
    try {
        if (scrimDelayMs > 0L) {
            // Allow the static scrim to compose before flipping the 6 cubemap camera directions (WCAG 2.3.1).
            delayFn(scrimDelayMs)
        }
        val poses = renderer.cameraRig.cubemapPoses(origin)
        for (pose in poses) {
            renderer.cubemapPoseOverride = pose
            val ready = renderer.awaitCubemapFaceReady(perFaceTimeoutMs)
            if (!ready) {
                return null
            }
            val face = captureFace() ?: return null
            val _ = captured.add(face)
        }
        completed = captured.size == poses.size
        return if (completed) captured else null
    } catch (e: CancellationException) {
        throw e
    } finally {
        renderer.cubemapPoseOverride = null
        if (!completed) {
            captured.forEach(recycleFace)
            captured.clear()
        }
    }
}
