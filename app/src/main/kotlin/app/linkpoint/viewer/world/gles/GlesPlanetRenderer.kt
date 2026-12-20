package app.linkpoint.viewer.world.gles

import android.content.Context
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.worlds.MoveInput
import app.linkpoint.core.worlds.PlanetMesh
import app.linkpoint.core.worlds.WorldSession
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.AdaptiveVSyncController
import app.linkpoint.viewer.world.DevicePowerDisplayMonitor
import app.linkpoint.viewer.world.DevicePowerState
import app.linkpoint.viewer.world.DisplayPowerTelemetry
import app.linkpoint.viewer.world.GeneratedPlanetMeshes
import app.linkpoint.viewer.world.PendingDeviceTierSignal
import app.linkpoint.viewer.world.PendingTrimSignal
import app.linkpoint.viewer.world.PlanetMeshLoader
import app.linkpoint.viewer.world.PlanetRenderProfile
import app.linkpoint.viewer.world.PlanetRenderSettings
import app.linkpoint.viewer.world.PlanetRenderSurface
import app.linkpoint.viewer.world.PlanetRendererConfig
import app.linkpoint.viewer.world.RenderPerformanceHintController
import app.linkpoint.viewer.world.RenderThreadTrimDispatcher
import app.linkpoint.viewer.world.ThermalHeadroomTier
import app.linkpoint.viewer.world.VSyncDecision
import app.linkpoint.viewer.world.shared.SharedFramePacingCoordinator
import app.linkpoint.viewer.world.shared.SharedSurfaceFrameRateApplier
import app.linkpoint.viewer.world.writeAvatarTransform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal interface GlesPlanetContext {
    val isInitialized: Boolean
    val hasWindowSurface: Boolean
    val supportsPresentationTime: Boolean
    val lastError: String?

    fun initialize(): Boolean

    fun attachWindowSurfaceStatus(surface: Surface): GlesEglStatus

    fun attachWindowSurface(surface: Surface): Boolean

    fun detachWindowSurface()

    fun makeCurrentWindowStatus(): GlesEglStatus

    fun makeCurrentWindow(): Boolean

    fun makeCurrentOffscreenStatus(): GlesEglStatus

    fun makeCurrentOffscreen(): Boolean

    fun setSwapInterval(interval: Int): Boolean

    fun swapBuffersStatus(presentationTimeNanos: Long? = null): GlesEglStatus

    fun destroy()
}

private class GlesContextManagerAdapter(
    private val delegate: GlesContextManager = GlesContextManager(),
) : GlesPlanetContext {
    override val isInitialized: Boolean get() = delegate.isInitialized
    override val hasWindowSurface: Boolean get() = delegate.hasWindowSurface
    override val supportsPresentationTime: Boolean get() = delegate.supportsPresentationTime
    override val lastError: String? get() = delegate.lastError

    override fun initialize(): Boolean = delegate.initialize()

    override fun attachWindowSurfaceStatus(surface: Surface): GlesEglStatus = delegate.attachWindowSurfaceStatus(surface)

    override fun attachWindowSurface(surface: Surface): Boolean = delegate.attachWindowSurface(surface)

    override fun detachWindowSurface() = delegate.detachWindowSurface()

    override fun makeCurrentWindowStatus(): GlesEglStatus = delegate.makeCurrentWindowStatus()

    override fun makeCurrentWindow(): Boolean = delegate.makeCurrentWindow()

    override fun makeCurrentOffscreenStatus(): GlesEglStatus = delegate.makeCurrentOffscreenStatus()

    override fun makeCurrentOffscreen(): Boolean = delegate.makeCurrentOffscreen()

    override fun setSwapInterval(interval: Int): Boolean = delegate.setSwapInterval(interval)

    override fun swapBuffersStatus(presentationTimeNanos: Long?): GlesEglStatus = delegate.swapBuffersStatus(presentationTimeNanos)

    override fun destroy() = delegate.destroy()
}

internal class GlesPlanetMeshBuffers(
    val vboId: Int,
    val iboId: Int,
    val indexCount: Int,
)

internal interface GlesPlanetGlOps {
    fun compileProgram(vsSrc: String, fsSrc: String): Int

    fun uploadMesh(
        positions: FloatArray,
        normals: FloatArray,
        indices: IntArray,
    ): GlesPlanetMeshBuffers

    fun deleteMeshBuffers(buffers: GlesPlanetMeshBuffers)

    fun deleteProgram(program: Int)
}

internal enum class GlesSurfaceScaleAction {
    NO_OP,
    SET_FIXED_SIZE,
    RESTORE_NATIVE,
}

/**
 * Pure-Kotlin state machine tracking native surface dimensions and active `SurfaceHolder.setFixedSize`
 * scaling for [GlesPlanetRenderer] so scaled-buffer `surfaceChanged` echoes do not overwrite native size.
 */
internal class GlesSurfaceScaleState {
    var nativeWidth: Int = 0
        private set
    var nativeHeight: Int = 0
        private set
    var appliedFixedWidth: Int = 0
        private set
    var appliedFixedHeight: Int = 0
        private set
    var fixedSizeApplied: Boolean = false
        private set

    fun onSurfaceChanged(width: Int, height: Int) {
        val clampedW = width.coerceAtLeast(1)
        val clampedH = height.coerceAtLeast(1)
        if (!fixedSizeApplied || clampedW != appliedFixedWidth || clampedH != appliedFixedHeight) {
            nativeWidth = clampedW
            nativeHeight = clampedH
        }
    }

    fun resolveAction(
        deviceTier: DeviceTier,
        batterySaverEnabled: Boolean,
        pictureInPictureMode: Boolean,
        thermalTier: ThermalHeadroomTier,
    ): GlesSurfaceScaleAction {
        if (nativeWidth <= 0 || nativeHeight <= 0) return GlesSurfaceScaleAction.NO_OP
        val scale = resolveGlesSurfaceScale(
            deviceTier = deviceTier,
            batterySaverEnabled = batterySaverEnabled,
            pictureInPictureMode = pictureInPictureMode,
            thermalTier = thermalTier,
        )
        if (scale >= 0.999f) {
            if (!fixedSizeApplied) return GlesSurfaceScaleAction.NO_OP
            fixedSizeApplied = false
            appliedFixedWidth = 0
            appliedFixedHeight = 0
            return GlesSurfaceScaleAction.RESTORE_NATIVE
        }
        val (targetW, targetH) = resolveGlesScaledSurfaceSize(nativeWidth, nativeHeight, scale)
        if (fixedSizeApplied && targetW == appliedFixedWidth && targetH == appliedFixedHeight) {
            return GlesSurfaceScaleAction.NO_OP
        }
        fixedSizeApplied = true
        appliedFixedWidth = targetW
        appliedFixedHeight = targetH
        return GlesSurfaceScaleAction.SET_FIXED_SIZE
    }

    fun reset() {
        nativeWidth = 0
        nativeHeight = 0
        appliedFixedWidth = 0
        appliedFixedHeight = 0
        fixedSizeApplied = false
    }
}

/**
 * Lightweight OpenGL ES 2.0/3.0 fallback planet renderer backed by [GlesContextManager].
 *
 * Renders the seeded cubesphere terrain, translucent sea sphere, and avatar marker with
 * directional sun + ambient lighting and Battery Saver / V-Sync frame pacing when Filament
 * is unavailable or OpenGL ES is selected in Settings.
 */
class GlesPlanetRenderer internal constructor(
    context: Context,
    private val session: WorldSession,
    settings: PlanetRenderSettings = PlanetRenderSettings.DEFAULT,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
    /** Current control intent, read each frame; pads write, renderer consumes. */
    val input: () -> MoveInput,
    private val glContext: GlesPlanetContext,
    private val glOps: GlesPlanetGlOps,
    autoLoadMeshes: Boolean,
    internal val performanceHintController: RenderPerformanceHintController = RenderPerformanceHintController.create(context),
) : PlanetRenderSurface,
    Choreographer.FrameCallback {
    constructor(
        context: Context,
        session: WorldSession,
        settings: PlanetRenderSettings = PlanetRenderSettings.DEFAULT,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        input: () -> MoveInput,
    ) : this(
        context = context,
        session = session,
        settings = settings,
        deviceTier = deviceTier,
        input = input,
        glContext = GlesContextManagerAdapter(),
        glOps = AndroidGlesPlanetGlOps,
        autoLoadMeshes = true,
    )

    @Volatile
    private var deviceTier: DeviceTier = deviceTier

    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingTrim = PendingTrimSignal()
    private val pendingDeviceTier = PendingDeviceTierSignal()
    internal val displayPowerMonitor = DevicePowerDisplayMonitor(context)
    private val vsyncController = AdaptiveVSyncController()
    private val surfaceFrameRateApplier = SharedSurfaceFrameRateApplier()
    private val presentationPacing = GlesPresentationPacingPolicy()
    private val surfaceScaleState = GlesSurfaceScaleState()

    @Volatile
    private var attachedSurface: SurfaceView? = null
    private var attachedHolder: SurfaceHolder? = null
    private var width = 1
    private var height = 1
    private var lastFrameNs = 0L
    private var lastRenderedFrameNanos = 0L
    private var appliedSwapInterval = 1

    @Volatile
    private var currentSettings: PlanetRenderSettings = settings

    @Volatile
    internal var vsyncDirty = true
        private set

    @Volatile
    internal var surfaceScaleDirty = true

    @Volatile
    private var started = false

    @Volatile
    private var destroyed = false

    @Volatile
    var pictureInPictureMode: Boolean = false
        private set

    private val trimDispatcher = RenderThreadTrimDispatcher(
        pendingTrim = pendingTrim,
        mainHandler = mainHandler,
        isStarted = { started },
        isDestroyed = { destroyed },
        onDrainStopped = { drainPendingTrimWhenStopped() },
    )

    private var appliedDisplayTelemetry: DisplayPowerTelemetry? = null
    private var activeProfile: PlanetRenderProfile = PlanetRendererConfig.resolveRenderProfile(
        deviceTier = deviceTier,
        batterySaverEnabled = settings.batterySaverEnabled,
    )
    private var currentVSyncDecision: VSyncDecision = vsyncController.resolve(
        mode = settings.vsyncMode,
        displayRefreshHz = AdaptiveVSyncController.DEFAULT_REFRESH_HZ,
        power = DevicePowerState(appBatterySaver = settings.batterySaverEnabled),
        userFrameRateCap = PlanetRendererConfig.resolveEffectiveFrameRateCap(
            userFrameRateCap = settings.frameRateCap,
            capTo30Fps = activeProfile.capTo30Fps,
        ),
    )

    private var program = 0
    private var aPosLoc = -1
    private var aNormalLoc = -1
    private var uMvpLoc = -1
    private var uModelLoc = -1
    private var uSunDirLoc = -1
    private var uColorLoc = -1
    private var uAmbientLoc = -1
    private var uUnlitLoc = -1

    private var terrainBuffers: GlesPlanetMeshBuffers? = null
    private var seaBuffers: GlesPlanetMeshBuffers? = null
    private var avatarBuffers: GlesPlanetMeshBuffers? = null
    internal var retainedMeshes: GeneratedPlanetMeshes? = null
        private set

    private val identityMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val projectionMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val viewProjMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val avatarTransform = FloatArray(16)

    private val meshScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val meshLoadJob: Job?

    init {
        displayPowerMonitor.updateAppBatterySaver(settings.batterySaverEnabled)
        displayPowerMonitor.start()
        val initialTelemetry = displayPowerMonitor.telemetry.value
        val meshResolution = PlanetRendererConfig.resolveMeshResolution(
            settings = settings,
            powerConstrained = initialTelemetry.powerState.isPowerConstrained,
            deviceTier = deviceTier,
        )
        meshLoadJob = if (autoLoadMeshes) {
            PlanetMeshLoader.launchLoad(
                scope = meshScope,
                session = session,
                terrainResolution = meshResolution.terrain,
                seaResolution = meshResolution.sea,
                isDestroyed = { destroyed },
                onReady = ::onMeshesLoaded,
            )
        } else {
            null
        }
    }

    internal fun onMeshesLoaded(meshes: GeneratedPlanetMeshes) {
        if (destroyed) return
        retainedMeshes = meshes
        if (glContext.isInitialized && glContext.hasWindowSurface) {
            when (glContext.makeCurrentWindowStatus()) {
                GlesEglStatus.OK -> {
                    ensureGlResourcesLocked()
                    uploadRetainedMeshesIfNeededLocked(forceReupload = true)
                }

                GlesEglStatus.CONTEXT_LOST -> handleContextLost()

                GlesEglStatus.SURFACE_ERROR, GlesEglStatus.NOT_READY -> Unit
            }
        }
    }

    override fun updateSettings(settings: PlanetRenderSettings) {
        if (destroyed || settings == currentSettings) return
        val vsyncChanged = settings.vsyncMode != currentSettings.vsyncMode ||
            settings.batterySaverEnabled != currentSettings.batterySaverEnabled ||
            settings.frameRateCap != currentSettings.frameRateCap
        val scaleChanged = settings.batterySaverEnabled != currentSettings.batterySaverEnabled
        currentSettings = settings
        displayPowerMonitor.updateAppBatterySaver(settings.batterySaverEnabled)
        if (vsyncChanged) {
            vsyncController.resetLoadState()
            presentationPacing.reset()
            vsyncDirty = true
        }
        if (scaleChanged) {
            surfaceScaleDirty = true
        }
    }

    override fun updatePictureInPictureMode(inPip: Boolean) {
        if (destroyed || pictureInPictureMode == inPip) return
        pictureInPictureMode = inPip
        displayPowerMonitor.updatePictureInPictureMode(inPip)
        vsyncDirty = true
        surfaceScaleDirty = true
        applySurfaceScaleIfNeeded(attachedHolder)
    }

    override fun trimMemory(tier: MemoryTrimTier) {
        trimDispatcher.requestTrim(tier)
    }

    private fun drainPendingTrimWhenStopped() {
        if (destroyed || !pendingTrim.isPending) return
        if (!glContext.isInitialized) {
            val _ = pendingTrim.consumeTier()
            return
        }
        when (glContext.makeCurrentOffscreenStatus()) {
            GlesEglStatus.OK -> {
                drainPendingTrim(fromStoppedHandler = true)
                GLES20.glFlush()
            }

            GlesEglStatus.CONTEXT_LOST -> {
                val _ = pendingTrim.consumeTier()
                handleContextLost()
            }

            GlesEglStatus.SURFACE_ERROR, GlesEglStatus.NOT_READY -> Unit
        }
    }

    private fun drainPendingTrim(fromStoppedHandler: Boolean = false) {
        if (destroyed) return
        val tier = pendingTrim.consumeTier() ?: return
        if (tier.isAggressive && (fromStoppedHandler || !started)) {
            deleteMeshBuffers(avatarBuffers)
            avatarBuffers = null
        }
        GLES20.glFlush()
    }

    override fun attachSurface(surfaceView: SurfaceView) {
        if (destroyed) return
        val previous = attachedSurface
        if (previous != null && previous !== surfaceView) {
            previous.holder.removeCallback(this)
            if (attachedHolder === previous.holder) {
                attachedHolder = null
            }
        }
        attachedSurface = surfaceView
        displayPowerMonitor.updateDisplay(surfaceView.display)
        vsyncDirty = true
        surfaceView.holder.addCallback(this)
    }

    override fun updateDisplay(display: Display?) {
        if (destroyed) return
        displayPowerMonitor.updateDisplay(display)
        if (display != null) {
            vsyncDirty = true
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (destroyed || !holder.surface.isValid) return
        when (val status = glContext.attachWindowSurfaceStatus(holder.surface)) {
            GlesEglStatus.OK -> {
                attachedHolder = holder
                started = true
                displayPowerMonitor.start(attachedSurface?.display)
                ensureGlResourcesLocked()
                uploadRetainedMeshesIfNeededLocked()
                surfaceFrameRateApplier.reset()
                presentationPacing.reset()
                vsyncDirty = true
                surfaceScaleDirty = true
            }

            GlesEglStatus.CONTEXT_LOST -> {
                handleContextLost(holder.surface)
                if (!glContext.hasWindowSurface) {
                    return
                }
                attachedHolder = holder
                started = true
                displayPowerMonitor.start(attachedSurface?.display)
                surfaceScaleDirty = true
            }

            GlesEglStatus.SURFACE_ERROR, GlesEglStatus.NOT_READY -> {
                Log.w(TAG, "GLES planet surface attach failed ($status): ${glContext.lastError}")
                return
            }
        }
        syncVSyncAndDisplayInfo()
        Choreographer.getInstance().removeFrameCallback(this)
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (destroyed) return
        surfaceScaleState.onSurfaceChanged(width, height)
        applySurfaceScaleIfNeeded(holder)
        this.width = width.coerceAtLeast(1)
        this.height = height.coerceAtLeast(1)
        Matrix.perspectiveM(
            projectionMatrix,
            0,
            60f,
            this.width.toFloat() / this.height.toFloat(),
            0.1f,
            2000f,
        )
        if (glContext.hasWindowSurface) {
            when (glContext.makeCurrentWindowStatus()) {
                GlesEglStatus.OK -> GLES20.glViewport(0, 0, this.width, this.height)
                GlesEglStatus.CONTEXT_LOST -> handleContextLost(holder.surface)
                GlesEglStatus.SURFACE_ERROR, GlesEglStatus.NOT_READY -> Unit
            }
        }
        displayPowerMonitor.updateDisplay(attachedSurface?.display)
        vsyncDirty = true
        syncVSyncAndDisplayInfo()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (destroyed) return
        started = false
        displayPowerMonitor.stop()
        Choreographer.getInstance().removeFrameCallback(this)
        surfaceScaleState.reset()
        surfaceFrameRateApplier.reset()
        presentationPacing.reset()
        appliedSwapInterval = 1
        attachedHolder = null
        glContext.detachWindowSurface()
        trimDispatcher.onStopped()
    }

    override fun applyDeviceTier(tier: DeviceTier) {
        if (destroyed) return
        pendingDeviceTier.request(tier)
    }

    private fun drainPendingDeviceTier() {
        val nextTier = pendingDeviceTier.consume() ?: return
        if (nextTier == deviceTier) return
        deviceTier = nextTier
        surfaceScaleDirty = true
        vsyncController.resetLoadState()
        vsyncDirty = true
    }

    override fun doFrame(frameTimeNs: Long) {
        if (destroyed) return
        Choreographer.getInstance().postFrameCallback(this)
        drainPendingDeviceTier()
        syncVSyncAndDisplayInfo()
        if (!AdaptiveVSyncController.shouldRenderFrame(
                frameTimeNanos = frameTimeNs,
                lastRenderedFrameNanos = lastRenderedFrameNanos,
                decision = currentVSyncDecision,
            )
        ) {
            return
        }
        if (!glContext.hasWindowSurface) return
        when (glContext.makeCurrentWindowStatus()) {
            GlesEglStatus.OK -> Unit

            GlesEglStatus.CONTEXT_LOST -> {
                handleContextLost()
                return
            }

            GlesEglStatus.SURFACE_ERROR -> {
                handleSurfaceError()
                return
            }

            GlesEglStatus.NOT_READY -> {
                presentationPacing.reset()
                return
            }
        }
        if (pendingTrim.isPending) {
            drainPendingTrim(fromStoppedHandler = false)
        }

        val workStartNs = System.nanoTime()
        lastRenderedFrameNanos = frameTimeNs
        val dt = if (lastFrameNs == 0L) 0.0 else (frameTimeNs - lastFrameNs) / 1e9
        lastFrameNs = frameTimeNs
        session.tick(input(), dt)

        ensureGlResourcesLocked()
        uploadRetainedMeshesIfNeededLocked()
        if (program == 0) return

        val st = session.state
        writeAvatarTransform(st.position, st.orientation, avatarTransform)

        val (camPos, _) = session.cameraPose()
        val look = st.position + st.up * 1.6
        Matrix.setLookAtM(
            viewMatrix,
            0,
            camPos.x.toFloat(),
            camPos.y.toFloat(),
            camPos.z.toFloat(),
            look.x.toFloat(),
            look.y.toFloat(),
            look.z.toFloat(),
            st.up.x.toFloat(),
            st.up.y.toFloat(),
            st.up.z.toFloat(),
        )
        Matrix.multiplyMM(viewProjMatrix, 0, projectionMatrix, 0, viewMatrix, 0)

        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0.35f, 0.55f, 0.85f, 1.0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_BACK)
        GLES20.glFrontFace(GLES20.GL_CCW)
        GLES20.glDisable(GLES20.GL_BLEND)

        GLES20.glUseProgram(program)
        GLES20.glUniform3f(
            uSunDirLoc,
            PlanetRendererConfig.SUN_DIRECTION[0],
            PlanetRendererConfig.SUN_DIRECTION[1],
            PlanetRendererConfig.SUN_DIRECTION[2],
        )
        GLES20.glUniform3f(
            uAmbientLoc,
            PlanetRendererConfig.AMBIENT_SH[0],
            PlanetRendererConfig.AMBIENT_SH[1],
            PlanetRendererConfig.AMBIENT_SH[2],
        )

        terrainBuffers?.let { terrain ->
            drawMesh(
                buffers = terrain,
                modelMatrix = identityMatrix,
                r = 0.32f,
                g = 0.62f,
                b = 0.30f,
                a = 1.0f,
                unlit = false,
            )
        }

        avatarBuffers?.let { avatar ->
            drawMesh(
                buffers = avatar,
                modelMatrix = avatarTransform,
                r = 0.95f,
                g = 0.55f,
                b = 0.15f,
                a = 1.0f,
                unlit = false,
            )
        }

        seaBuffers?.let { sea ->
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)
            drawMesh(
                buffers = sea,
                modelMatrix = identityMatrix,
                r = 0.10f,
                g = 0.35f,
                b = 0.75f,
                a = 0.72f,
                unlit = true,
            )
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        val telemetry = appliedDisplayTelemetry ?: displayPowerMonitor.telemetry.value
        val presentationTimeNanos = if (glContext.supportsPresentationTime) {
            presentationPacing.computePresentationTimeNanos(
                frameTimeNanos = frameTimeNs,
                decision = currentVSyncDecision,
                telemetry = telemetry,
                capturingCubemap = false,
            )
        } else {
            presentationPacing.reset()
            null
        }
        val swapStartNs = System.nanoTime()
        val workNanos = (swapStartNs - workStartNs).coerceAtLeast(0L)
        when (glContext.swapBuffersStatus(presentationTimeNanos)) {
            GlesEglStatus.OK -> {
                val swapWaitNanos = (System.nanoTime() - swapStartNs).coerceAtLeast(0L)
                val countedGpuWaitNanos = if (appliedSwapInterval <= 1) swapWaitNanos else 0L
                val totalDurationNanos = (workNanos + countedGpuWaitNanos).coerceAtLeast(1L)
                performanceHintController.reportActualWorkDuration(
                    totalDurationNanos = totalDurationNanos,
                    cpuDurationNanos = workNanos,
                    gpuDurationNanos = countedGpuWaitNanos,
                    workPeriodStartTimestampNanos = workStartNs,
                    targetFps = currentVSyncDecision.targetFps,
                )
            }

            GlesEglStatus.CONTEXT_LOST -> handleContextLost()

            GlesEglStatus.SURFACE_ERROR -> handleSurfaceError()

            GlesEglStatus.NOT_READY -> presentationPacing.reset()
        }
    }

    override fun destroy() {
        if (destroyed) return
        destroyed = true
        started = false
        trimDispatcher.cancel()
        meshLoadJob?.cancel()
        meshScope.cancel()
        displayPowerMonitor.stop()
        performanceHintController.close()
        surfaceScaleState.reset()
        surfaceFrameRateApplier.reset()
        presentationPacing.reset()
        Choreographer.getInstance().removeFrameCallback(this)
        attachedHolder?.removeCallback(this)
        attachedHolder = null
        attachedSurface?.holder?.removeCallback(this)
        attachedSurface = null
        retainedMeshes = null
        if (glContext.isInitialized && (glContext.makeCurrentOffscreen() || glContext.makeCurrentWindow())) {
            deleteMeshBuffers(terrainBuffers)
            deleteMeshBuffers(seaBuffers)
            deleteMeshBuffers(avatarBuffers)
            if (program != 0) {
                glOps.deleteProgram(program)
            }
        }
        resetGlHandles()
        glContext.destroy()
    }

    /**
     * Recover from `EGL_CONTEXT_LOST`: drop stale GL object handles without issuing `glDelete*`
     * calls against the invalidated context, destroy and recreate [glContext], re-attach a valid
     * [Surface] (or initialize the offscreen context when no valid surface exists), and re-upload
     * retained planet meshes.
     */
    internal fun handleContextLost(recoverySurface: Surface? = attachedHolder?.surface) {
        if (destroyed) return
        presentationPacing.reset()
        appliedSwapInterval = 1
        resetGlHandles()
        glContext.destroy()
        val surface =
            recoverySurface?.takeIf { it.isValid }
                ?: attachedHolder?.surface?.takeIf { it.isValid }
        if (surface != null) {
            if (glContext.attachWindowSurface(surface)) {
                ensureGlResourcesLocked()
                uploadRetainedMeshesIfNeededLocked()
                surfaceFrameRateApplier.reset()
                vsyncDirty = true
                surfaceScaleDirty = true
            } else {
                Log.w(TAG, "GLES planet context recovery surface attach failed: ${glContext.lastError}")
            }
        } else if (glContext.initialize()) {
            ensureGlResourcesLocked()
            uploadRetainedMeshesIfNeededLocked()
        } else {
            Log.w(TAG, "GLES planet context recovery offscreen init failed: ${glContext.lastError}")
        }
    }

    /**
     * Recover from `EGL_BAD_SURFACE` / `EGL_BAD_NATIVE_WINDOW`: reset pacing state, detach the
     * broken window surface while keeping the EGL context and GL resources alive on the 1x1
     * pbuffer, and attempt a single immediate re-attachment when a valid [Surface] is available.
     */
    internal fun handleSurfaceError(recoverySurface: Surface? = attachedHolder?.surface) {
        val surface =
            recoverySurface?.takeIf { it.isValid }
                ?: attachedHolder?.surface?.takeIf { it.isValid }
        val _ = GlesEglErrorPolicy.recoverWindowSurface(
            destroyed = destroyed,
            hasValidSurface = surface != null,
            resetPacing = {
                presentationPacing.reset()
                appliedSwapInterval = 1
            },
            detachWindowSurface = { glContext.detachWindowSurface() },
            attachWindowSurface = { glContext.attachWindowSurfaceStatus(checkNotNull(surface)) },
            onRecovered = {
                surfaceFrameRateApplier.reset()
                vsyncDirty = true
                surfaceScaleDirty = true
            },
            onContextLost = { handleContextLost(surface) },
            onAttachFailed = { status ->
                Log.w(TAG, "GLES planet surface error recovery attach failed ($status): ${glContext.lastError}")
            },
        )
    }

    private fun applySurfaceScaleIfNeeded(
        holder: SurfaceHolder?,
        telemetry: DisplayPowerTelemetry = displayPowerMonitor.telemetry.value,
    ) {
        if (holder == null) return
        val powerState = telemetry.powerState
        val effectiveBatterySaver = currentSettings.batterySaverEnabled || powerState.osPowerSaveMode
        when (
            surfaceScaleState.resolveAction(
                deviceTier = deviceTier,
                batterySaverEnabled = effectiveBatterySaver,
                pictureInPictureMode = pictureInPictureMode,
                thermalTier = powerState.thermalTier,
            )
        ) {
            GlesSurfaceScaleAction.NO_OP -> Unit

            GlesSurfaceScaleAction.SET_FIXED_SIZE -> holder.setFixedSize(
                surfaceScaleState.appliedFixedWidth,
                surfaceScaleState.appliedFixedHeight,
            )

            GlesSurfaceScaleAction.RESTORE_NATIVE -> holder.setSizeFromLayout()
        }
    }

    private fun syncVSyncAndDisplayInfo() {
        val telemetry = displayPowerMonitor.telemetry.value
        val telemetryChanged = telemetry != appliedDisplayTelemetry
        if (!telemetryChanged && !vsyncDirty && !surfaceScaleDirty) return
        if (telemetryChanged) {
            appliedDisplayTelemetry = telemetry
        }
        val powerState = telemetry.powerState
        val effectiveBatterySaver = currentSettings.batterySaverEnabled || powerState.osPowerSaveMode
        val profile = PlanetRendererConfig.resolveRenderProfile(
            deviceTier = deviceTier,
            batterySaverEnabled = effectiveBatterySaver,
            thermalTier = powerState.thermalTier,
            pictureInPictureMode = pictureInPictureMode,
        )
        activeProfile = profile
        if (telemetryChanged || surfaceScaleDirty) {
            surfaceScaleDirty = false
            applySurfaceScaleIfNeeded(attachedHolder, telemetry)
        }
        if (!telemetryChanged && !vsyncDirty) return
        val effectiveFrameRateCap = PlanetRendererConfig.resolveEffectiveFrameRateCap(
            userFrameRateCap = currentSettings.frameRateCap,
            capTo30Fps = profile.capTo30Fps,
        )
        val decision = vsyncController.resolve(
            mode = currentSettings.vsyncMode,
            displayRefreshHz = telemetry.refreshRateHz,
            power = powerState,
            userFrameRateCap = effectiveFrameRateCap,
        )
        val decisionChanged = decision != currentVSyncDecision || vsyncDirty
        vsyncDirty = false
        if (decisionChanged) {
            currentVSyncDecision = decision
            presentationPacing.onVSyncDecisionChanged(decision)
            val fallbackSwapInterval = GlesPresentationPacingPolicy.resolveFallbackSwapInterval(
                decision = decision,
                supportsPresentationTime = glContext.supportsPresentationTime,
            )
            if (glContext.setSwapInterval(fallbackSwapInterval)) {
                appliedSwapInterval = fallbackSwapInterval.coerceAtLeast(1)
            }
            surfaceFrameRateApplier.apply(attachedHolder?.surface, decision)
            performanceHintController.updateTargetFps(decision.targetFps)
        }
        val preferPowerEfficiency = SharedFramePacingCoordinator.resolvePreferPowerEfficiency(
            effectiveBatterySaver = effectiveBatterySaver,
            powerState = powerState,
            pictureInPictureMode = pictureInPictureMode,
        )
        performanceHintController.setPreferPowerEfficiency(preferPowerEfficiency)
    }

    private fun ensureGlResourcesLocked() {
        if (program == 0) {
            program = glOps.compileProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            if (program != 0) {
                aPosLoc = GLES20.glGetAttribLocation(program, "aPos")
                aNormalLoc = GLES20.glGetAttribLocation(program, "aNormal")
                uMvpLoc = GLES20.glGetUniformLocation(program, "uMvp")
                uModelLoc = GLES20.glGetUniformLocation(program, "uModel")
                uSunDirLoc = GLES20.glGetUniformLocation(program, "uSunDir")
                uColorLoc = GLES20.glGetUniformLocation(program, "uColor")
                uAmbientLoc = GLES20.glGetUniformLocation(program, "uAmbient")
                uUnlitLoc = GLES20.glGetUniformLocation(program, "uUnlit")
            }
        }
        if (avatarBuffers == null && program != 0) {
            val pos = floatArrayOf(
                0f, 1.7f, 0f, 0f, 0f, 0f,
                0.25f, 0.85f, 0f, -0.25f, 0.85f, 0f, 0f, 0.85f, 0.25f, 0f, 0.85f, -0.25f,
            )
            val nrm = FloatArray(pos.size) { if (it % 3 == 1) 1f else 0f }
            val idx = intArrayOf(
                0, 4, 2, 0, 3, 4, 0, 5, 3, 0, 2, 5,
                1, 2, 4, 1, 4, 3, 1, 3, 5, 1, 5, 2,
            )
            avatarBuffers = glOps.uploadMesh(pos, nrm, idx)
        }
    }

    private fun uploadRetainedMeshesIfNeededLocked(forceReupload: Boolean = false) {
        val meshes = retainedMeshes ?: return
        if (!forceReupload && terrainBuffers != null && seaBuffers != null) return
        deleteMeshBuffers(terrainBuffers)
        deleteMeshBuffers(seaBuffers)
        terrainBuffers = uploadPlanetMesh(meshes.terrain)
        seaBuffers = uploadPlanetMesh(meshes.sea)
    }

    private fun uploadPlanetMesh(mesh: PlanetMesh): GlesPlanetMeshBuffers = glOps.uploadMesh(mesh.positions, mesh.normals, mesh.indices)

    private fun drawMesh(
        buffers: GlesPlanetMeshBuffers,
        modelMatrix: FloatArray,
        r: Float,
        g: Float,
        b: Float,
        a: Float,
        unlit: Boolean,
    ) {
        Matrix.multiplyMM(mvpMatrix, 0, viewProjMatrix, 0, modelMatrix, 0)
        GLES20.glUniformMatrix4fv(uMvpLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniformMatrix4fv(uModelLoc, 1, false, modelMatrix, 0)
        GLES20.glUniform4f(uColorLoc, r, g, b, a)
        GLES20.glUniform1f(uUnlitLoc, if (unlit) 1.0f else 0.0f)

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffers.vboId)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, buffers.iboId)
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 3, GLES20.GL_FLOAT, false, VERTEX_STRIDE_BYTES, 0)
        GLES20.glEnableVertexAttribArray(aNormalLoc)
        GLES20.glVertexAttribPointer(aNormalLoc, 3, GLES20.GL_FLOAT, false, VERTEX_STRIDE_BYTES, 12)

        GLES20.glDrawElements(GLES20.GL_TRIANGLES, buffers.indexCount, GLES20.GL_UNSIGNED_SHORT, 0)

        GLES20.glDisableVertexAttribArray(aPosLoc)
        GLES20.glDisableVertexAttribArray(aNormalLoc)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun deleteMeshBuffers(buffers: GlesPlanetMeshBuffers?) {
        if (buffers == null) return
        glOps.deleteMeshBuffers(buffers)
    }

    internal fun resetGlHandles() {
        program = 0
        terrainBuffers = null
        seaBuffers = null
        avatarBuffers = null
    }

    private object AndroidGlesPlanetGlOps : GlesPlanetGlOps {
        override fun compileProgram(vsSrc: String, fsSrc: String): Int {
            val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
            if (vs == 0) return 0
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
            if (fs == 0) {
                GLES20.glDeleteShader(vs)
                return 0
            }
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
            val status = IntArray(1)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            if (status[0] == 0) {
                Log.e(TAG, "GLES planet shader link failed: ${GLES20.glGetProgramInfoLog(prog)}")
                GLES20.glDeleteProgram(prog)
                return 0
            }
            return prog
        }

        override fun uploadMesh(
            positions: FloatArray,
            normals: FloatArray,
            indices: IntArray,
        ): GlesPlanetMeshBuffers {
            val vertexCount = positions.size / 3
            val vboData = ByteBuffer.allocateDirect(vertexCount * VERTEX_STRIDE_BYTES)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            for (v in 0 until vertexCount) {
                val base = v * 3
                val _ = vboData.put(positions[base])
                val _ = vboData.put(positions[base + 1])
                val _ = vboData.put(positions[base + 2])
                val _ = vboData.put(normals[base])
                val _ = vboData.put(normals[base + 1])
                val _ = vboData.put(normals[base + 2])
            }
            val _ = vboData.position(0)

            val iboData = ByteBuffer.allocateDirect(indices.size * 2)
                .order(ByteOrder.nativeOrder())
                .asShortBuffer()
            for (index in indices) {
                val _ = iboData.put(index.toShort())
            }
            val _ = iboData.position(0)

            val ids = IntArray(2)
            GLES20.glGenBuffers(2, ids, 0)
            val vboId = ids[0]
            val iboId = ids[1]

            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vboId)
            GLES20.glBufferData(
                GLES20.GL_ARRAY_BUFFER,
                vertexCount * VERTEX_STRIDE_BYTES,
                vboData,
                GLES20.GL_STATIC_DRAW,
            )
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, iboId)
            GLES20.glBufferData(
                GLES20.GL_ELEMENT_ARRAY_BUFFER,
                indices.size * 2,
                iboData,
                GLES20.GL_STATIC_DRAW,
            )
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)

            return GlesPlanetMeshBuffers(vboId = vboId, iboId = iboId, indexCount = indices.size)
        }

        override fun deleteMeshBuffers(buffers: GlesPlanetMeshBuffers) {
            val ids = intArrayOf(buffers.vboId, buffers.iboId)
            GLES20.glDeleteBuffers(2, ids, 0)
        }

        override fun deleteProgram(program: Int) {
            GLES20.glDeleteProgram(program)
        }

        private fun compileShader(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                Log.e(TAG, "GLES planet shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
                GLES20.glDeleteShader(shader)
                return 0
            }
            return shader
        }
    }

    private companion object {
        const val TAG = "GlesPlanetRenderer"
        const val VERTEX_STRIDE_BYTES = 6 * 4

        const val VERTEX_SHADER = """
            attribute vec3 aPos;
            attribute vec3 aNormal;
            uniform mat4 uMvp;
            uniform mat4 uModel;
            varying vec3 vNormal;
            void main() {
                vNormal = normalize(mat3(uModel) * aNormal);
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """

        const val FRAGMENT_SHADER = """
            precision mediump float;
            varying vec3 vNormal;
            uniform vec3 uSunDir;
            uniform vec3 uAmbient;
            uniform vec4 uColor;
            uniform float uUnlit;
            void main() {
                if (uUnlit > 0.5) {
                    gl_FragColor = uColor;
                } else {
                    float ndl = max(dot(normalize(vNormal), normalize(uSunDir)), 0.0);
                    vec3 lit = uColor.rgb * (uAmbient + vec3(0.85, 0.82, 0.75) * ndl);
                    gl_FragColor = vec4(lit, uColor.a);
                }
            }
        """
    }
}
