package app.linkpoint.viewer.world

import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.LocalProbeCaptureScheduler
import app.linkpoint.core.scene.ReflectionProbeParams
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterRenderLayers
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Material
import com.google.android.filament.RenderTarget
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.View
import com.google.android.filament.Viewport
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/**
 * Pure-Kotlin texture-lifetime coordinator for [LocalProbeCapturePass].
 *
 * Ensures retired, released, and temporary post-prefilter probe textures route through deferred
 * destruction ([FilamentTextureDestroyer.enqueue]) during normal rendering while teardown routes
 * through immediate destruction ([FilamentTextureDestroyer.destroyImmediately]).
 */
internal object LocalProbeTextureLifecycle {
    inline fun <T : Any> retireAll(
        textures: Iterable<T>,
        retire: (T) -> Unit,
    ) {
        for (texture in textures) {
            retire(texture)
        }
    }

    inline fun <T : Any> releaseTargets(
        staging: T?,
        depth: T?,
        cached: Iterable<T>,
        prefilterSource: T? = null,
        prefilterDest: T? = null,
        retire: (T) -> Unit,
    ) {
        if (staging != null) retire(staging)
        if (prefilterSource != null && prefilterSource !== staging) retire(prefilterSource)
        if (prefilterDest != null && prefilterDest !== staging && prefilterDest !== prefilterSource) {
            retire(prefilterDest)
        }
        if (depth != null) retire(depth)
        for (texture in cached) {
            retire(texture)
        }
    }

    inline fun <T : Any> destroyImmediatelyAll(
        staging: T?,
        depth: T?,
        cached: Iterable<T>,
        prefilterSource: T? = null,
        prefilterDest: T? = null,
        destroyImmediately: (T) -> Unit,
    ) {
        if (staging != null) destroyImmediately(staging)
        if (prefilterSource != null && prefilterSource !== staging) destroyImmediately(prefilterSource)
        if (prefilterDest != null && prefilterDest !== staging && prefilterDest !== prefilterSource) {
            destroyImmediately(prefilterDest)
        }
        if (depth != null) destroyImmediately(depth)
        for (texture in cached) {
            destroyImmediately(texture)
        }
    }

    /**
     * Clean up an aborted multi-frame prefilter staging session: always defer-retire [source]
     * (which already had 6 faces rendered and mipmaps generated), and route [dest] through
     * [cleanupFailedPrefilterTarget] based on whether any prefilter render call was submitted.
     */
    inline fun <T : Any> abortPrefilterStaging(
        source: T?,
        dest: T?,
        destRenderSubmitted: Boolean,
        retire: (T) -> Unit,
        destroyImmediately: (T) -> Unit,
    ) {
        if (source != null) retire(source)
        if (dest != null && dest !== source) {
            cleanupFailedPrefilterTarget(
                destCubemap = dest,
                renderSubmitted = destRenderSubmitted,
                retire = retire,
                destroyImmediately = destroyImmediately,
            )
        }
    }

    /**
     * Promote [prefiltered] when GGX prefiltering succeeded and defer-retire the temporary
     * box-mipped [source] cubemap; otherwise fall back to promoting [source] directly.
     */
    inline fun <T : Any> promoteWithOptionalPrefilter(
        source: T,
        prefiltered: T?,
        retireSource: (T) -> Unit,
    ): T {
        if (prefiltered != null && prefiltered !== source) {
            retireSource(source)
            return prefiltered
        }
        return source
    }

    /**
     * Clean up a failed GGX prefilter destination cubemap: defer-retire it via [retire] when any
     * `renderer.render` call may have queued GPU work referencing [destCubemap], and destroy it
     * immediately via [destroyImmediately] only when no render call ran.
     */
    inline fun <T : Any> cleanupFailedPrefilterTarget(
        destCubemap: T,
        renderSubmitted: Boolean,
        retire: (T) -> Unit,
        destroyImmediately: (T) -> Unit,
    ) {
        if (renderSubmitted) {
            retire(destCubemap)
        } else {
            destroyImmediately(destCubemap)
        }
    }
}

/**
 * Ready local reflection probe output returned by [LocalProbeCapturePass.stepAndRender].
 *
 * Pairs the ready GGX-prefiltered (or hardware-mipped fallback) specular [texture] with the
 * optional 27-float 3-band diffuse irradiance [shIrradiance] derived asynchronously from the
 * probe's captured radiance (`null` while readback is still in flight or unsupported).
 */
class LocalProbeReady(
    val texture: Texture,
    val shIrradiance: FloatArray?,
)

/**
 * Amortized local reflection probe cubemap capture pass.
 *
 * Renders the smallest camera-enclosing non-mirror reflection probe (`!probe.isMirror`) into a
 * double-buffered 64x64 7-mip `SAMPLER_CUBEMAP` (`R11F_G11F_B10F` with `RGBA8` fallback via
 * [Texture.isTextureFormatMipmappable]) at most one [Texture.CubemapFace] per frame. Once face 6
 * finishes, generates the base box mip chain via [Texture.generateMipmaps] (backed by
 * [Texture.Usage.GEN_MIPMAPPABLE]), schedules a non-blocking asynchronous 2x2 mip-5 readback to
 * derive indoor 3-band diffuse SH irradiance via [DynamicSH.projectCubemapMip], and amortizes
 * GPU GGX prefiltering across 7 subsequent frames at 1 mip level (6 face passes and at most 6
 * cached `RenderTarget` handles) per frame. Falls back safely to the hardware-mipped source
 * cubemap if the prefilter material is unavailable or fails, promotes the ready cubemap into an
 * LRU cache of up to 4 static probe cubemaps keyed by `localId`, and retires replaced/evicted/
 * temporary cubemaps through [FilamentTextureDestroyer] AFTER [IndirectLightManager] has switched
 * to the new texture.
 *
 * All methods MUST run strictly on the Filament render thread between `Renderer.beginFrame` and
 * `Renderer.endFrame`.
 */
internal class LocalProbeCapturePass(
    private val engine: Engine,
    scene: Scene,
    private val textureDestroyer: FilamentTextureDestroyer? = null,
    private val prefilterMaterialProvider: () -> Material? = { null },
    sharedPrefilterPass: CubemapGgxPrefilterPass? = null,
) {
    private val ownsPrefilterPass: Boolean = sharedPrefilterPass == null
    private val prefilterPass: CubemapGgxPrefilterPass = sharedPrefilterPass ?: CubemapGgxPrefilterPass(
        engine = engine,
        materialProvider = prefilterMaterialProvider,
        textureDestroyer = textureDestroyer,
    )

    private class PrefilterStagingState(
        val probeLocalId: Long,
        val sourceCubemap: Texture,
        val session: CubemapGgxPrefilterPass.PrefilterSession,
    )

    private class AsyncShReadbackJob(
        val probeLocalId: Long,
        val generation: Long,
        val isFloatFormat: Boolean,
        val faceSize: Int,
        val faceBuffers: Array<ByteBuffer>,
        val remainingFaces: AtomicInteger = AtomicInteger(LocalProbeCaptureScheduler.FACE_COUNT),
        val cancelled: AtomicBoolean = AtomicBoolean(false),
    )

    private class CompletedShResult(
        val probeLocalId: Long,
        val generation: Long,
        val shIrradiance: FloatArray,
    )

    private var activeCubemapSize: Int = DEFAULT_CUBEMAP_SIZE
    private var activeCubemapLevels: Int = DEFAULT_CUBEMAP_LEVELS
    private var activeShReadbackMipLevel: Int = computeShReadbackMipLevel(DEFAULT_CUBEMAP_LEVELS)

    private val cameraEntity: Int = EntityManager.get().create()
    private val camera: Camera = engine.createCamera(cameraEntity)
    private val view: View = engine.createView()
    private val scheduler = LocalProbeCaptureScheduler<Texture>(
        maxCachedStaticProbes = MAX_CACHED_PROBES,
        prefilterMipLevels = activeCubemapLevels,
    )

    private var depthTexture: Texture? = null
    private var stagingCubemap: Texture? = null
    private var activeFaceRenderTarget: RenderTarget? = null
    private var resolvedColorFormat: Texture.InternalFormat? = null
    private var prefilterStaging: PrefilterStagingState? = null
    private var shReadbackUnsupported: Boolean = false
    private var shReadbackGeneration: Long = 0L
    private var activeShReadbackJob: AsyncShReadbackJob? = null
    private val completedShQueue = ConcurrentLinkedQueue<CompletedShResult>()
    private val pendingShByProbe = HashMap<Long, FloatArray>()
    private val readyShByTexture = IdentityHashMap<Texture, FloatArray>()
    private val directReadbackExecutor = Executor { runnable -> runnable.run() }

    /** Active local probe cubemap face dimension (64, 128, or 256). */
    val cubemapSize: Int get() = activeCubemapSize

    /** Active local probe cubemap mip level count (7, 8, or 9). */
    val cubemapLevels: Int get() = activeCubemapLevels

    /** Active 2x2 SH readback mip level (`cubemapLevels - 2`: 5, 6, or 7). */
    val shReadbackMipLevel: Int get() = activeShReadbackMipLevel

    /** True when any replaced/evicted probe cubemaps are awaiting deferred destruction. */
    val hasPendingRetired: Boolean get() = scheduler.hasPendingRetired

    /** Number of ready probe cubemaps currently retained in the LRU cache. */
    val cachedProbeCount: Int get() = scheduler.cachedCount

    /** True when any GPU staging or cached cubemap/depth resource is currently allocated. */
    val hasAllocatedTargets: Boolean
        get() = depthTexture != null ||
            stagingCubemap != null ||
            activeFaceRenderTarget != null ||
            prefilterStaging != null ||
            scheduler.cachedCount > 0

    init {
        view.scene = scene
        view.camera = camera
        // Keep the probe capture camera fixed at Linkpoint's calibrated 1.0 exposure baseline
        // so cached cubemaps store scene-referred radiance; IndirectLightManager binds them
        // directly and Filament applies the main camera exposure once during shading.
        camera.setExposure(
            FilamentRenderPolicy.DEFAULT_CAMERA_APERTURE_FSTOP,
            FilamentRenderPolicy.BASELINE_CAMERA_SHUTTER_SPEED_SECONDS,
            FilamentRenderPolicy.BASELINE_CAMERA_SENSITIVITY_ISO,
        )
        // Include world geometry, water, and non-shadow-casting effects/sky; exclude MIRROR_LAYER
        // so probe captures never sample an unbound or stale planar mirror target, and exclude
        // SCREEN_OVERLAY_LAYER so mono screen-space god rays never bake into cubemap faces.
        view.setLayerEnabled(WaterRenderLayers.WATER_LAYER, true)
        view.setLayerEnabled(WaterRenderLayers.MIRROR_LAYER, false)
        view.setLayerEnabled(WaterRenderLayers.NON_CASTER_LAYER, true)
        view.setLayerEnabled(WaterRenderLayers.SCREEN_OVERLAY_LAYER, false)
        view.isPostProcessingEnabled = false
        view.isShadowingEnabled = false
        view.isScreenSpaceRefractionEnabled = false
        view.antiAliasing = View.AntiAliasing.NONE
        view.dithering = View.Dithering.NONE
        view.viewport = Viewport(0, 0, activeCubemapSize, activeCubemapSize)
    }

    /**
     * Resize local probe capture targets, viewport, GGX prefilter mip count, and 2x2 SH readback
     * mip level to match [size] and [levels] (e.g. 64/7, 128/8, or 256/9).
     *
     * When the resolution changes, invokes [onBeforeRelease] (so callers can detach `IndirectLight`
     * and rebind `Materials` back to `whiteCubemap`) before retiring all cached/staging/depth
     * targets via [releaseTargets]. Returns `true` if the target resolution changed.
     */
    fun updateResolution(
        size: Int,
        levels: Int,
        onBeforeRelease: () -> Unit = {},
    ): Boolean {
        val safeSize = size.coerceAtLeast(DEFAULT_CUBEMAP_SIZE)
        val safeLevels = levels.coerceAtLeast(DEFAULT_CUBEMAP_LEVELS)
        if (safeSize == activeCubemapSize && safeLevels == activeCubemapLevels) {
            return false
        }
        onBeforeRelease()
        releaseTargets()
        activeCubemapSize = safeSize
        activeCubemapLevels = safeLevels
        activeShReadbackMipLevel = computeShReadbackMipLevel(safeLevels)
        val _ = scheduler.updatePrefilterMipLevels(safeLevels)
        view.viewport = Viewport(0, 0, activeCubemapSize, activeCubemapSize)
        return true
    }

    /** Ready local cubemap for [probeLocalId], or `null` while capturing or uncached. */
    fun readyTextureFor(probeLocalId: Long): Texture? = scheduler.readyTextureFor(probeLocalId)

    /** Ready 27-float local SH irradiance for [probeLocalId], or `null` if unavailable. */
    fun readyShFor(probeLocalId: Long): FloatArray? {
        val readyTexture = scheduler.readyTextureFor(probeLocalId) ?: return null
        return readyShByTexture[readyTexture]
    }

    private fun retireTexture(texture: Texture) {
        if (textureDestroyer != null) {
            textureDestroyer.enqueue(texture)
        } else {
            engine.destroyTexture(texture)
        }
    }

    private fun destroyTextureImmediately(texture: Texture) {
        if (textureDestroyer != null) {
            textureDestroyer.destroyImmediately(texture)
        } else {
            engine.destroyTexture(texture)
        }
    }

    private fun selectColorFormat(): Texture.InternalFormat {
        resolvedColorFormat?.let { return it }
        val format = selectOffscreenHdrColorFormat(engine)
        resolvedColorFormat = format
        return format
    }

    private fun ensureDepthTexture(): Texture? {
        depthTexture?.let { return it }
        return try {
            Texture.Builder()
                .width(activeCubemapSize)
                .height(activeCubemapSize)
                .levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(Texture.InternalFormat.DEPTH24)
                .usage(Texture.Usage.DEPTH_ATTACHMENT)
                .build(engine)
                .also { depthTexture = it }
        } catch (_: Exception) {
            null
        }
    }

    private fun allocateCubemap(usage: Int = CUBEMAP_USAGE): Texture? {
        val initialFormat = selectColorFormat()
        return tryCreateCubemap(initialFormat, usage) ?: if (initialFormat != Texture.InternalFormat.RGBA8) {
            resolvedColorFormat = Texture.InternalFormat.RGBA8
            tryCreateCubemap(Texture.InternalFormat.RGBA8, usage)
        } else {
            null
        }
    }

    private fun tryCreateCubemap(
        colorFormat: Texture.InternalFormat,
        usage: Int = CUBEMAP_USAGE,
    ): Texture? = try {
        Texture.Builder()
            .width(activeCubemapSize)
            .height(activeCubemapSize)
            .levels(activeCubemapLevels)
            .sampler(Texture.Sampler.SAMPLER_CUBEMAP)
            .format(colorFormat)
            .usage(usage)
            .build(engine)
    } catch (_: Exception) {
        null
    }

    /**
     * Allocate the staging destination cubemap and [CubemapGgxPrefilterPass.PrefilterSession] once
     * when amortized GGX prefiltering begins. Subsequent frames render 1 mip level (6 faces) per
     * frame via [renderPrefilterMipLevel] using per-level cached [RenderTarget]s.
     */
    private fun beginPrefilterStaging(
        probeLocalId: Long,
        sourceCubemap: Texture,
    ): PrefilterStagingState? {
        val session = prefilterPass.beginSession(
            sourceCubemap = sourceCubemap,
            size = activeCubemapSize,
            levels = activeCubemapLevels,
            format = selectColorFormat(),
            usage = CubemapGgxPrefilterPass.OUTPUT_CUBEMAP_USAGE,
            allocateDestination = { allocateCubemap(CubemapGgxPrefilterPass.OUTPUT_CUBEMAP_USAGE) },
        ) ?: return null
        return PrefilterStagingState(
            probeLocalId = probeLocalId,
            sourceCubemap = sourceCubemap,
            session = session,
        ).also { prefilterStaging = it }
    }

    /**
     * Render all 6 faces of a single GGX prefilter [level] (`0..6`) for [state] — at most 6 GPU
     * render passes and at most 6 cached [RenderTarget] handles in this frame.
     */
    private fun renderPrefilterMipLevel(
        renderer: Renderer,
        state: PrefilterStagingState,
        level: Int,
    ): Boolean = prefilterPass.renderMipLevel(renderer, state.session, level)

    private fun releasePrefilterStagingHandle(state: PrefilterStagingState) {
        prefilterPass.finishSession(state.session)
    }

    private fun abortPrefilterStaging() {
        val state = prefilterStaging ?: return
        prefilterStaging = null
        releasePrefilterStagingHandle(state)
        LocalProbeTextureLifecycle.abortPrefilterStaging(
            source = state.sourceCubemap,
            dest = state.session.destCubemap,
            destRenderSubmitted = state.session.renderSubmitted,
            retire = ::retireTexture,
            destroyImmediately = ::destroyTextureImmediately,
        )
    }

    private fun cancelPendingShReadback() {
        activeShReadbackJob?.cancelled?.set(true)
        activeShReadbackJob = null
        shReadbackGeneration++
    }

    /**
     * Enqueues 6 tiny non-blocking asynchronous GPU pixel readbacks (2x2 texels per face from
     * [sourceCubemap] mip 5) so indoor 3-band SH irradiance is computed on the driver callback
     * without stalling the Filament render thread. Falls back cleanly to outdoor sky SH if
     * readback is unsupported or fails.
     */
    private fun enqueueAsyncShReadback(
        renderer: Renderer,
        probeLocalId: Long,
        sourceCubemap: Texture,
    ) {
        if (shReadbackUnsupported) return
        cancelPendingShReadback()
        val generation = shReadbackGeneration
        val isFloat = selectColorFormat() != Texture.InternalFormat.RGBA8
        val bytesPerPixel = if (isFloat) 16 else 4
        val faceByteSize = SH_READBACK_SIZE * SH_READBACK_SIZE * bytesPerPixel
        val faceBuffers = Array(CUBEMAP_FACES.size) {
            ByteBuffer.allocateDirect(faceByteSize).order(ByteOrder.nativeOrder())
        }
        val job = AsyncShReadbackJob(
            probeLocalId = probeLocalId,
            generation = generation,
            isFloatFormat = isFloat,
            faceSize = SH_READBACK_SIZE,
            faceBuffers = faceBuffers,
        )
        activeShReadbackJob = job
        val pixelType = if (isFloat) Texture.Type.FLOAT else Texture.Type.UBYTE

        for (faceIndex in CUBEMAP_FACES.indices) {
            val face = CUBEMAP_FACES[faceIndex]
            val target = try {
                RenderTarget.Builder()
                    .texture(RenderTarget.AttachmentPoint.COLOR0, sourceCubemap)
                    .mipLevel(RenderTarget.AttachmentPoint.COLOR0, activeShReadbackMipLevel)
                    .layer(RenderTarget.AttachmentPoint.COLOR0, face.ordinal)
                    .build(engine)
            } catch (_: Exception) {
                job.cancelled.set(true)
                activeShReadbackJob = null
                return
            }
            try {
                renderer.readRenderTargetPixels(
                    renderTarget = target,
                    xOffset = 0,
                    yOffset = 0,
                    width = SH_READBACK_SIZE,
                    height = SH_READBACK_SIZE,
                    buffer = faceBuffers[faceIndex],
                    format = Texture.Format.RGBA,
                    type = pixelType,
                    callbackExecutor = directReadbackExecutor,
                    onComplete = Runnable {
                        onShReadbackFaceCompleted(job)
                    },
                )
            } catch (_: Exception) {
                engine.destroyRenderTarget(target)
                job.cancelled.set(true)
                activeShReadbackJob = null
                shReadbackUnsupported = true
                return
            }
            engine.destroyRenderTarget(target)
        }
    }

    private fun onShReadbackFaceCompleted(job: AsyncShReadbackJob) {
        if (job.cancelled.get()) return
        if (job.remainingFaces.decrementAndGet() != 0) return
        if (job.cancelled.get()) return

        val sh = if (job.isFloatFormat) {
            val floatFaces = Array(CUBEMAP_FACES.size) { face ->
                val buf = job.faceBuffers[face].duplicate().order(ByteOrder.nativeOrder())
                buf.rewind()
                val floats = FloatArray(job.faceSize * job.faceSize * 4)
                for (i in floats.indices) {
                    floats[i] = buf.float
                }
                floats
            }
            DynamicSH.projectCubemapMip(faceSize = job.faceSize, facesLinear = floatFaces, stride = 4)
        } else {
            val byteFaces = Array(CUBEMAP_FACES.size) { face ->
                val buf = job.faceBuffers[face].duplicate()
                buf.rewind()
                val bytes = ByteArray(job.faceSize * job.faceSize * 4)
                buf.get(bytes)
                bytes
            }
            DynamicSH.projectCubemapMipRgba8(faceSize = job.faceSize, facesRgbaBytes = byteFaces)
        }

        if (sh != null && !job.cancelled.get()) {
            val _ = completedShQueue.offer(
                CompletedShResult(
                    probeLocalId = job.probeLocalId,
                    generation = job.generation,
                    shIrradiance = sh,
                ),
            )
        }
    }

    private fun drainCompletedSh() {
        while (true) {
            val completed = completedShQueue.poll() ?: break
            if (completed.generation != shReadbackGeneration) continue
            pendingShByProbe[completed.probeLocalId] = completed.shIrradiance
            val readyTex = scheduler.readyTextureFor(completed.probeLocalId)
            if (readyTex != null) {
                readyShByTexture[readyTex] = completed.shIrradiance
            }
        }
    }

    private fun attachPendingSh(probeLocalId: Long, promotedTexture: Texture) {
        val sh = pendingShByProbe.remove(probeLocalId)
        if (sh != null) {
            readyShByTexture[promotedTexture] = sh
        }
    }

    private fun readyResultFor(texture: Texture?): LocalProbeReady? {
        if (texture == null) return null
        return LocalProbeReady(texture = texture, shIrradiance = readyShByTexture[texture])
    }

    private fun destroyFaceRenderTarget() {
        view.renderTarget = null
        activeFaceRenderTarget?.let { engine.destroyRenderTarget(it) }
        activeFaceRenderTarget = null
    }

    private fun destroyStaging() {
        destroyFaceRenderTarget()
        stagingCubemap?.let { retireTexture(it) }
        stagingCubemap = null
    }

    /**
     * Advance local reflection probe capture/prefiltering by at most one cubemap face (during
     * capture) or one GGX prefilter mip level (6 face passes during prefiltering) on the current
     * frame, and return the currently ready local cubemap texture + optional 3-band SH irradiance
     * for [probeLocalId] (or `null` when outdoors or before the initial capture + prefilter completes).
     *
     * Callers MUST invoke [destroyRetired] AFTER rebinding [IndirectLightManager] so no still-bound
     * cubemap texture is destroyed while referenced by `scene.indirectLight`.
     */
    fun stepAndRender(
        renderer: Renderer,
        probeLocalId: Long?,
        probeCenter: Vec3?,
        probe: ReflectionProbeParams?,
        structuralVersion: Long,
        cameraNear: Float,
        cameraFar: Float,
        moderateLoad: Boolean,
        allowCapture: Boolean,
        allowDynamicRecapture: Boolean,
    ): LocalProbeReady? {
        drainCompletedSh()
        val action = scheduler.step(
            probeLocalId = if (probeCenter != null && probe != null) probeLocalId else null,
            isDynamic = probe?.isDynamic == true,
            structuralVersion = structuralVersion,
            moderateLoad = moderateLoad,
            allowCapture = allowCapture,
            allowDynamicRecapture = allowDynamicRecapture,
        )
        when (action) {
            is LocalProbeCaptureScheduler.StepAction.Idle -> {
                if (scheduler.stagingProbeLocalId == null) {
                    if (stagingCubemap != null) destroyStaging()
                    if (prefilterStaging != null) abortPrefilterStaging()
                }
                return readyResultFor(action.readyTexture)
            }

            is LocalProbeCaptureScheduler.StepAction.CaptureFace -> {
                if (prefilterStaging != null) {
                    abortPrefilterStaging()
                }
                val center = probeCenter ?: return readyResultFor(action.currentReadyTexture)
                val params = probe ?: return readyResultFor(action.currentReadyTexture)
                if (action.isFirstFace || stagingCubemap == null) {
                    destroyStaging()
                    stagingCubemap = allocateCubemap()
                }
                val cubemap = stagingCubemap ?: return readyResultFor(action.currentReadyTexture)
                val depth = ensureDepthTexture() ?: return readyResultFor(action.currentReadyTexture)
                val face = CUBEMAP_FACES[action.faceIndex]

                destroyFaceRenderTarget()
                val faceTarget = try {
                    RenderTarget.Builder()
                        .texture(RenderTarget.AttachmentPoint.COLOR0, cubemap)
                        .mipLevel(RenderTarget.AttachmentPoint.COLOR0, 0)
                        .layer(RenderTarget.AttachmentPoint.COLOR0, face.ordinal)
                        .texture(RenderTarget.AttachmentPoint.DEPTH, depth)
                        .build(engine)
                } catch (_: Exception) {
                    destroyStaging()
                    return readyResultFor(action.currentReadyTexture)
                }
                activeFaceRenderTarget = faceTarget
                view.renderTarget = faceTarget
                view.viewport = Viewport(0, 0, activeCubemapSize, activeCubemapSize)

                val near = max(params.clipDistance, cameraNear).coerceAtLeast(MIN_CAPTURE_NEAR)
                val far = max(cameraFar, near + 1f)
                camera.setProjection(
                    90.0,
                    1.0,
                    near.toDouble(),
                    far.toDouble(),
                    Camera.Fov.VERTICAL,
                )
                applyFaceLookAt(center, action.faceIndex)
                renderer.render(view)
                destroyFaceRenderTarget()

                val isLastFace = action.faceIndex == LocalProbeCaptureScheduler.FACE_COUNT - 1
                if (isLastFace) {
                    cubemap.generateMipmaps(engine)
                    stagingCubemap = null
                    enqueueAsyncShReadback(renderer, action.probeLocalId, cubemap)
                    val prefilterState = beginPrefilterStaging(action.probeLocalId, cubemap)
                    if (prefilterState != null) {
                        val _ = scheduler.onFaceRendered(
                            probeLocalId = action.probeLocalId,
                            faceIndex = action.faceIndex,
                            promotedTexture = null,
                        )
                        return readyResultFor(action.currentReadyTexture)
                    }
                    // Fallback: GGX prefilter material unavailable -> promote hardware-mipped source immediately.
                    val _ = scheduler.onFaceRendered(
                        probeLocalId = action.probeLocalId,
                        faceIndex = action.faceIndex,
                        promotedTexture = cubemap,
                    )
                    attachPendingSh(action.probeLocalId, cubemap)
                    return readyResultFor(scheduler.readyTextureFor(action.probeLocalId))
                } else {
                    val _ = scheduler.onFaceRendered(
                        probeLocalId = action.probeLocalId,
                        faceIndex = action.faceIndex,
                        promotedTexture = null,
                    )
                    return readyResultFor(action.currentReadyTexture)
                }
            }

            is LocalProbeCaptureScheduler.StepAction.PrefilterMip -> {
                val state = prefilterStaging
                if (state == null || state.probeLocalId != action.probeLocalId) {
                    abortPrefilterStaging()
                    return readyResultFor(action.currentReadyTexture)
                }
                val ok = renderPrefilterMipLevel(renderer, state, action.mipLevel)
                if (!ok) {
                    prefilterStaging = null
                    releasePrefilterStagingHandle(state)
                    LocalProbeTextureLifecycle.cleanupFailedPrefilterTarget(
                        destCubemap = state.session.destCubemap,
                        renderSubmitted = state.session.renderSubmitted,
                        retire = ::retireTexture,
                        destroyImmediately = ::destroyTextureImmediately,
                    )
                    val _ = scheduler.onPrefilterFallback(action.probeLocalId, state.sourceCubemap)
                    attachPendingSh(action.probeLocalId, state.sourceCubemap)
                    return readyResultFor(scheduler.readyTextureFor(action.probeLocalId))
                }

                if (action.isLastMip) {
                    prefilterStaging = null
                    releasePrefilterStagingHandle(state)
                    val promoted = LocalProbeTextureLifecycle.promoteWithOptionalPrefilter(
                        source = state.sourceCubemap,
                        prefiltered = state.session.destCubemap,
                        retireSource = ::retireTexture,
                    )
                    val _ = scheduler.onPrefilterMipRendered(
                        probeLocalId = action.probeLocalId,
                        mipLevel = action.mipLevel,
                        promotedTexture = promoted,
                    )
                    attachPendingSh(action.probeLocalId, promoted)
                    return readyResultFor(scheduler.readyTextureFor(action.probeLocalId))
                } else {
                    val _ = scheduler.onPrefilterMipRendered(
                        probeLocalId = action.probeLocalId,
                        mipLevel = action.mipLevel,
                        promotedTexture = null,
                    )
                    return readyResultFor(action.currentReadyTexture)
                }
            }
        }
    }

    private fun applyFaceLookAt(center: Vec3, faceIndex: Int) {
        val cx = center.x.toDouble()
        val cy = center.y.toDouble()
        val cz = center.z.toDouble()
        // OpenGL/Filament cubemap face orientations: +X, -X, +Y, -Y, +Z, -Z.
        when (faceIndex) {
            0 -> camera.lookAt(cx, cy, cz, cx + 1.0, cy, cz, 0.0, -1.0, 0.0)
            1 -> camera.lookAt(cx, cy, cz, cx - 1.0, cy, cz, 0.0, -1.0, 0.0)
            2 -> camera.lookAt(cx, cy, cz, cx, cy + 1.0, cz, 0.0, 0.0, 1.0)
            3 -> camera.lookAt(cx, cy, cz, cx, cy - 1.0, cz, 0.0, 0.0, -1.0)
            4 -> camera.lookAt(cx, cy, cz, cx, cy, cz + 1.0, 0.0, -1.0, 0.0)
            else -> camera.lookAt(cx, cy, cz, cx, cy, cz - 1.0, 0.0, -1.0, 0.0)
        }
    }

    /**
     * Enqueue any replaced or LRU-evicted cubemap textures for deferred destruction. Call ONLY
     * AFTER [IndirectLightManager] and [Materials] have switched away from retired textures.
     * [onBeforeRetire] is invoked with the retiring texture list (if non-empty) right before
     * enqueuing into [FilamentTextureDestroyer].
     */
    fun destroyRetired(onBeforeRetire: (List<Texture>) -> Unit = {}) {
        val retired = scheduler.drainRetired()
        if (retired.isEmpty()) return
        onBeforeRetire(retired)
        for (texture in retired) {
            readyShByTexture.remove(texture)
        }
        LocalProbeTextureLifecycle.retireAll(retired, ::retireTexture)
    }

    /**
     * Release all staging, prefilter, depth, and cached probe cubemaps to reclaim VRAM when
     * constrained, when dynamic sky IBL is disabled, or when the target cubemap resolution changes.
     * Call ONLY AFTER [IndirectLightManager] and [Materials] have detached any bound local probe.
     */
    fun releaseTargets(onBeforeRetire: () -> Unit = {}) {
        onBeforeRetire()
        cancelPendingShReadback()
        completedShQueue.clear()
        pendingShByProbe.clear()
        readyShByTexture.clear()
        destroyFaceRenderTarget()
        val staging = stagingCubemap
        stagingCubemap = null
        val prefilter = prefilterStaging
        prefilterStaging = null
        if (prefilter != null) {
            releasePrefilterStagingHandle(prefilter)
        }
        val depth = depthTexture
        depthTexture = null
        LocalProbeTextureLifecycle.releaseTargets(
            staging = staging,
            depth = depth,
            cached = scheduler.clearAll(),
            prefilterSource = prefilter?.sourceCubemap,
            prefilterDest = prefilter?.session?.destCubemap,
            retire = ::retireTexture,
        )
    }

    /**
     * Destroy all GPU targets immediately, the offscreen views, prefilter resources, and dedicated
     * cameras. Call AFTER [IndirectLightManager.destroy] so no live `IndirectLight` references a
     * cached cubemap.
     */
    fun destroy() {
        cancelPendingShReadback()
        completedShQueue.clear()
        pendingShByProbe.clear()
        readyShByTexture.clear()
        destroyFaceRenderTarget()
        val staging = stagingCubemap
        stagingCubemap = null
        val prefilter = prefilterStaging
        prefilterStaging = null
        if (prefilter != null) {
            releasePrefilterStagingHandle(prefilter)
        }
        val depth = depthTexture
        depthTexture = null
        LocalProbeTextureLifecycle.destroyImmediatelyAll(
            staging = staging,
            depth = depth,
            cached = scheduler.clearAll(),
            prefilterSource = prefilter?.sourceCubemap,
            prefilterDest = prefilter?.session?.destCubemap,
            destroyImmediately = ::destroyTextureImmediately,
        )
        if (ownsPrefilterPass) {
            prefilterPass.destroy()
        }
        engine.destroyView(view)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
    }

    companion object {
        const val DEFAULT_CUBEMAP_SIZE: Int = FilamentRenderPolicy.LOCAL_PROBE_SIZE_LOW
        const val DEFAULT_CUBEMAP_LEVELS: Int = FilamentRenderPolicy.LOCAL_PROBE_LEVELS_LOW
        const val MAX_CACHED_PROBES: Int = LocalProbeCaptureScheduler.MAX_CACHED_STATIC_PROBES
        private const val SH_READBACK_SIZE: Int = 2

        /** Computes the 2x2 SH readback mip level (`levels - 2`: 64px->5, 128px->6, 256px->7). */
        fun computeShReadbackMipLevel(levels: Int): Int = (levels - 2).coerceAtLeast(0)
        private const val MIN_CAPTURE_NEAR: Float = 0.05f

        /**
         * Immutable Filament `Texture.Usage` flags for the 7-mip local reflection probe cubemap.
         * Vulkan requires `GEN_MIPMAPPABLE` (`BLIT_SRC | BLIT_DST`) at `VkImage` creation time so
         * `Texture.generateMipmaps(engine)` can populate mip levels 1..6 for `IndirectLight`.
         */
        internal const val CUBEMAP_USAGE: Int =
            Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.SAMPLEABLE or Texture.Usage.GEN_MIPMAPPABLE

        private val CUBEMAP_FACES: Array<Texture.CubemapFace> = arrayOf(
            Texture.CubemapFace.POSITIVE_X,
            Texture.CubemapFace.NEGATIVE_X,
            Texture.CubemapFace.POSITIVE_Y,
            Texture.CubemapFace.NEGATIVE_Y,
            Texture.CubemapFace.POSITIVE_Z,
            Texture.CubemapFace.NEGATIVE_Z,
        )
    }
}
