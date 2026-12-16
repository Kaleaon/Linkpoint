package app.linkpoint.viewer.world

import app.linkpoint.core.env.DynamicCubemap
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.LocalProbeCaptureScheduler
import app.linkpoint.core.scene.ReflectionProbeParams
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterRenderLayers
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.Material
import com.google.android.filament.RenderTarget
import com.google.android.filament.RenderableManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.VertexBuffer
import com.google.android.filament.View
import com.google.android.filament.Viewport
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
        retire: (T) -> Unit,
    ) {
        if (staging != null) retire(staging)
        if (depth != null) retire(depth)
        for (texture in cached) {
            retire(texture)
        }
    }

    inline fun <T : Any> destroyImmediatelyAll(
        staging: T?,
        depth: T?,
        cached: Iterable<T>,
        destroyImmediately: (T) -> Unit,
    ) {
        if (staging != null) destroyImmediately(staging)
        if (depth != null) destroyImmediately(depth)
        for (texture in cached) {
            destroyImmediately(texture)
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
 * Amortized local reflection probe cubemap capture pass.
 *
 * Renders the smallest camera-enclosing non-mirror reflection probe (`!probe.isMirror`) into a
 * double-buffered 64x64 7-mip `SAMPLER_CUBEMAP` (`R11F_G11F_B10F` with `RGBA8` fallback via
 * [Texture.isTextureFormatMipmappable]) at most one [Texture.CubemapFace] per frame. Once face 6
 * finishes, generates the base box mip chain via [Texture.generateMipmaps] (backed by
 * [Texture.Usage.GEN_MIPMAPPABLE]), runs a lightweight GPU GGX prefilter pass into a destination
 * cubemap across mips 0..6 (falling back safely to the hardware-mipped source cubemap if the
 * prefilter material is unavailable or fails), promotes the ready cubemap into an LRU cache of up
 * to 4 static probe cubemaps keyed by `localId`, and retires replaced/evicted/temporary cubemaps
 * through [FilamentTextureDestroyer] AFTER [IndirectLightManager] has switched to the new texture.
 *
 * All methods MUST run strictly on the Filament render thread between `Renderer.beginFrame` and
 * `Renderer.endFrame`.
 */
class LocalProbeCapturePass(
    private val engine: Engine,
    scene: Scene,
    private val textureDestroyer: FilamentTextureDestroyer? = null,
    private val prefilterMaterialProvider: () -> Material? = { null },
) {
    private class PrefilterResources(
        val scene: Scene,
        val cameraEntity: Int,
        val view: View,
        val vertexBuffer: VertexBuffer,
        val indexBuffer: IndexBuffer,
        val quadEntity: Int,
        val sampler: TextureSampler,
    )

    private val cameraEntity: Int = EntityManager.get().create()
    private val camera: Camera = engine.createCamera(cameraEntity)
    private val view: View = engine.createView()
    private val scheduler = LocalProbeCaptureScheduler<Texture>(
        maxCachedStaticProbes = MAX_CACHED_PROBES,
    )

    private var depthTexture: Texture? = null
    private var stagingCubemap: Texture? = null
    private var activeFaceRenderTarget: RenderTarget? = null
    private var resolvedColorFormat: Texture.InternalFormat? = null
    private var prefilterResources: PrefilterResources? = null
    private var prefilterInitFailed: Boolean = false

    /** Number of ready probe cubemaps currently retained in the LRU cache. */
    val cachedProbeCount: Int get() = scheduler.cachedCount

    /** True when any GPU staging or cached cubemap/depth resource is currently allocated. */
    val hasAllocatedTargets: Boolean
        get() = depthTexture != null || stagingCubemap != null || activeFaceRenderTarget != null || scheduler.cachedCount > 0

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
        // so probe captures never sample an unbound or stale planar mirror target.
        view.setLayerEnabled(WaterRenderLayers.WATER_LAYER, true)
        view.setLayerEnabled(WaterRenderLayers.MIRROR_LAYER, false)
        view.setLayerEnabled(WaterRenderLayers.NON_CASTER_LAYER, true)
        view.isPostProcessingEnabled = false
        view.isShadowingEnabled = false
        view.isScreenSpaceRefractionEnabled = false
        view.antiAliasing = View.AntiAliasing.NONE
        view.dithering = View.Dithering.NONE
        view.viewport = Viewport(0, 0, CUBEMAP_SIZE, CUBEMAP_SIZE)
    }

    /** Ready local cubemap for [probeLocalId], or `null` while capturing or uncached. */
    fun readyTextureFor(probeLocalId: Long): Texture? = scheduler.readyTextureFor(probeLocalId)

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
        val hdrMipmappable = runCatching {
            Texture.isTextureFormatSupported(engine, Texture.InternalFormat.R11F_G11F_B10F) &&
                Texture.isTextureFormatMipmappable(engine, Texture.InternalFormat.R11F_G11F_B10F)
        }.getOrDefault(false)
        val format = if (hdrMipmappable) {
            Texture.InternalFormat.R11F_G11F_B10F
        } else {
            Texture.InternalFormat.RGBA8
        }
        resolvedColorFormat = format
        return format
    }

    private fun ensureDepthTexture(): Texture? {
        depthTexture?.let { return it }
        return try {
            Texture.Builder()
                .width(CUBEMAP_SIZE)
                .height(CUBEMAP_SIZE)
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

    private fun allocateCubemap(): Texture? {
        val initialFormat = selectColorFormat()
        return tryCreateCubemap(initialFormat) ?: if (initialFormat != Texture.InternalFormat.RGBA8) {
            resolvedColorFormat = Texture.InternalFormat.RGBA8
            tryCreateCubemap(Texture.InternalFormat.RGBA8)
        } else {
            null
        }
    }

    private fun tryCreateCubemap(colorFormat: Texture.InternalFormat): Texture? = try {
        Texture.Builder()
            .width(CUBEMAP_SIZE)
            .height(CUBEMAP_SIZE)
            .levels(CUBEMAP_LEVELS)
            .sampler(Texture.Sampler.SAMPLER_CUBEMAP)
            .format(colorFormat)
            .usage(CUBEMAP_USAGE)
            .build(engine)
    } catch (_: Exception) {
        null
    }

    private fun ensurePrefilterResources(material: Material): PrefilterResources? {
        prefilterResources?.let { return it }
        if (prefilterInitFailed) return null
        var createdScene: Scene? = null
        var createdCamEntity = 0
        var createdView: View? = null
        var createdVb: VertexBuffer? = null
        var createdIb: IndexBuffer? = null
        var createdQuadEntity = 0
        return try {
            val pScene = engine.createScene().also { createdScene = it }
            val pCamEntity = EntityManager.get().create().also { createdCamEntity = it }
            val pCam = engine.createCamera(pCamEntity)
            val pView = engine.createView().also { createdView = it }
            pView.scene = pScene
            pView.camera = pCam
            pView.isPostProcessingEnabled = false
            pView.isShadowingEnabled = false
            pView.isScreenSpaceRefractionEnabled = false
            pView.antiAliasing = View.AntiAliasing.NONE
            pView.dithering = View.Dithering.NONE
            pView.isFrustumCullingEnabled = false

            // Single device-space fullscreen triangle covering NDC [-1, 1]^2 with zero diagonal seam.
            val verts = floatArrayOf(
                -1f, -1f, 0f,
                3f, -1f, 0f,
                -1f, 3f, 0f,
            )
            val vb = VertexBuffer.Builder()
                .bufferCount(1)
                .vertexCount(3)
                .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12)
                .build(engine)
                .also { createdVb = it }
            val vd = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).apply {
                for (v in verts) putFloat(v)
                flip()
            }
            vb.setBufferAt(engine, 0, vd)

            val ib = IndexBuffer.Builder()
                .indexCount(3)
                .bufferType(IndexBuffer.Builder.IndexType.USHORT)
                .build(engine)
                .also { createdIb = it }
            val id = ByteBuffer.allocateDirect(3 * 2).order(ByteOrder.nativeOrder()).apply {
                putShort(0)
                putShort(1)
                putShort(2)
                flip()
            }
            ib.setBuffer(engine, id)

            val quadEntity = EntityManager.get().create().also { createdQuadEntity = it }
            RenderableManager.Builder(1)
                .boundingBox(Box(0f, 0f, 0f, 2f, 2f, 2f))
                .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, 3)
                .material(0, material.defaultInstance)
                .culling(false)
                .castShadows(false)
                .receiveShadows(false)
                .build(engine, quadEntity)
            pScene.addEntity(quadEntity)

            val sampler = TextureSampler(
                TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR,
                TextureSampler.MagFilter.LINEAR,
                TextureSampler.WrapMode.CLAMP_TO_EDGE,
            )
            PrefilterResources(
                scene = pScene,
                cameraEntity = pCamEntity,
                view = pView,
                vertexBuffer = vb,
                indexBuffer = ib,
                quadEntity = quadEntity,
                sampler = sampler,
            ).also { prefilterResources = it }
        } catch (_: Exception) {
            prefilterInitFailed = true
            if (createdQuadEntity != 0) {
                createdScene?.remove(createdQuadEntity)
                engine.destroyEntity(createdQuadEntity)
                EntityManager.get().destroy(createdQuadEntity)
            }
            createdVb?.let { engine.destroyVertexBuffer(it) }
            createdIb?.let { engine.destroyIndexBuffer(it) }
            createdView?.let { engine.destroyView(it) }
            if (createdCamEntity != 0) {
                engine.destroyCameraComponent(createdCamEntity)
                EntityManager.get().destroy(createdCamEntity)
            }
            createdScene?.let { engine.destroyScene(it) }
            null
        }
    }

    private fun destroyPrefilterResources() {
        val res = prefilterResources ?: return
        prefilterResources = null
        res.view.renderTarget = null
        res.scene.remove(res.quadEntity)
        engine.destroyEntity(res.quadEntity)
        EntityManager.get().destroy(res.quadEntity)
        engine.destroyVertexBuffer(res.vertexBuffer)
        engine.destroyIndexBuffer(res.indexBuffer)
        engine.destroyView(res.view)
        engine.destroyCameraComponent(res.cameraEntity)
        EntityManager.get().destroy(res.cameraEntity)
        engine.destroyScene(res.scene)
    }

    /**
     * Render a GGX roughness-prefiltered cubemap from [sourceCubemap] (whose box mip chain has
     * already been generated via [Texture.generateMipmaps]). Populates mip 0 (direct copy) and
     * mips 1..6 (32x32 down to 1x1, 8,190 texels across 6 faces) using [DynamicCubemap]'s GGX
     * roughness mapping. Returns `null` if the prefilter material is unavailable or any GPU step
     * fails so callers fall back cleanly to the hardware-mipped [sourceCubemap].
     */
    private fun prefilterCubemap(
        renderer: Renderer,
        sourceCubemap: Texture,
    ): Texture? {
        val material = prefilterMaterialProvider() ?: return null
        val resources = ensurePrefilterResources(material) ?: return null
        val destCubemap = allocateCubemap() ?: return null
        val rm = engine.renderableManager
        val renderableInstance = rm.getInstance(resources.quadEntity)
        if (renderableInstance == 0) {
            destroyTextureImmediately(destCubemap)
            return null
        }

        val mi = try {
            material.createInstance()
        } catch (_: Exception) {
            destroyTextureImmediately(destCubemap)
            return null
        }

        var activeTarget: RenderTarget? = null
        var renderSubmitted = false
        return try {
            mi.setParameter("uSourceCubemap", sourceCubemap, resources.sampler)
            mi.setParameter("uSourceResolution", CUBEMAP_SIZE.toFloat())
            mi.setParameter("uMaxMipLevel", (CUBEMAP_LEVELS - 1).toFloat())
            rm.setMaterialInstanceAt(renderableInstance, 0, mi)

            for (level in 0 until CUBEMAP_LEVELS) {
                val levelSize = DynamicCubemap.mipSizeForLevel(CUBEMAP_SIZE, level)
                val roughness = DynamicCubemap.ggxPerceptualRoughnessForLevel(level, CUBEMAP_LEVELS)
                val sampleCount = DynamicCubemap.ggxSampleCountForLevel(level)
                mi.setParameter("uRoughness", roughness)
                mi.setParameter("uSampleCount", sampleCount.toFloat())
                mi.setParameter("uMipLevel", level.toFloat())
                resources.view.viewport = Viewport(0, 0, levelSize, levelSize)

                for (faceIndex in 0 until CUBEMAP_FACES.size) {
                    val face = CUBEMAP_FACES[faceIndex]
                    mi.setParameter("uFaceIndex", faceIndex.toFloat())
                    val target = RenderTarget.Builder()
                        .texture(RenderTarget.AttachmentPoint.COLOR0, destCubemap)
                        .mipLevel(RenderTarget.AttachmentPoint.COLOR0, level)
                        .layer(RenderTarget.AttachmentPoint.COLOR0, face.ordinal)
                        .build(engine)
                    activeTarget = target
                    resources.view.renderTarget = target
                    renderSubmitted = true
                    renderer.render(resources.view)
                    resources.view.renderTarget = null
                    engine.destroyRenderTarget(target)
                    activeTarget = null
                }
            }
            destCubemap
        } catch (_: Exception) {
            resources.view.renderTarget = null
            activeTarget?.let { engine.destroyRenderTarget(it) }
            LocalProbeTextureLifecycle.cleanupFailedPrefilterTarget(
                destCubemap = destCubemap,
                renderSubmitted = renderSubmitted,
                retire = ::retireTexture,
                destroyImmediately = ::destroyTextureImmediately,
            )
            null
        } finally {
            resources.view.renderTarget = null
            rm.setMaterialInstanceAt(renderableInstance, 0, material.defaultInstance)
            engine.destroyMaterialInstance(mi)
        }
    }

    private fun destroyFaceRenderTarget() {
        view.renderTarget = null
        activeFaceRenderTarget?.let { engine.destroyRenderTarget(it) }
        activeFaceRenderTarget = null
    }

    private fun destroyOrEnqueueTexture(texture: Texture) {
        if (textureDestroyer != null) {
            textureDestroyer.enqueue(texture)
        } else {
            engine.destroyTexture(texture)
        }
    }

    private fun destroyStaging() {
        destroyFaceRenderTarget()
        stagingCubemap?.let { retireTexture(it) }
        stagingCubemap = null
    }

    /**
     * Advance local reflection probe capture by at most one cubemap face on the current frame and
     * return the currently ready local cubemap texture for [probeLocalId] (or `null` when outdoors
     * or before the initial 6 faces complete).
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
    ): Texture? {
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
                if (scheduler.stagingProbeLocalId == null && stagingCubemap != null) {
                    destroyStaging()
                }
                return action.readyTexture
            }

            is LocalProbeCaptureScheduler.StepAction.CaptureFace -> {
                val center = probeCenter ?: return action.currentReadyTexture
                val params = probe ?: return action.currentReadyTexture
                if (action.isFirstFace || stagingCubemap == null) {
                    destroyStaging()
                    stagingCubemap = allocateCubemap()
                }
                val cubemap = stagingCubemap ?: return action.currentReadyTexture
                val depth = ensureDepthTexture() ?: return action.currentReadyTexture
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
                    return action.currentReadyTexture
                }
                activeFaceRenderTarget = faceTarget
                view.renderTarget = faceTarget
                view.viewport = Viewport(0, 0, CUBEMAP_SIZE, CUBEMAP_SIZE)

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
                    val prefiltered = prefilterCubemap(renderer, cubemap)
                    val promoted = LocalProbeTextureLifecycle.promoteWithOptionalPrefilter(
                        source = cubemap,
                        prefiltered = prefiltered,
                        retireSource = ::retireTexture,
                    )
                    val _ = scheduler.onFaceRendered(
                        probeLocalId = action.probeLocalId,
                        faceIndex = action.faceIndex,
                        promotedTexture = promoted,
                    )
                    return scheduler.readyTextureFor(action.probeLocalId)
                } else {
                    val _ = scheduler.onFaceRendered(
                        probeLocalId = action.probeLocalId,
                        faceIndex = action.faceIndex,
                        promotedTexture = null,
                    )
                    return action.currentReadyTexture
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
     * AFTER [IndirectLightManager] has switched `scene.indirectLight` away from retired textures.
     */
    fun destroyRetired() {
        LocalProbeTextureLifecycle.retireAll(scheduler.drainRetired(), ::retireTexture)
    }

    /**
     * Release all staging, depth, and cached probe cubemaps to reclaim VRAM when constrained or
     * when dynamic sky IBL is disabled. Call ONLY AFTER [IndirectLightManager] has restored the
     * outdoor sky cubemap (or destroyed `IndirectLight`).
     */
    fun releaseTargets() {
        destroyFaceRenderTarget()
        val staging = stagingCubemap
        stagingCubemap = null
        val depth = depthTexture
        depthTexture = null
        LocalProbeTextureLifecycle.releaseTargets(
            staging = staging,
            depth = depth,
            cached = scheduler.clearAll(),
            retire = ::retireTexture,
        )
    }

    /**
     * Destroy all GPU targets immediately, the offscreen views, prefilter resources, and dedicated
     * cameras. Call AFTER [IndirectLightManager.destroy] so no live `IndirectLight` references a
     * cached cubemap.
     */
    fun destroy() {
        destroyFaceRenderTarget()
        val staging = stagingCubemap
        stagingCubemap = null
        val depth = depthTexture
        depthTexture = null
        LocalProbeTextureLifecycle.destroyImmediatelyAll(
            staging = staging,
            depth = depth,
            cached = scheduler.clearAll(),
            destroyImmediately = ::destroyTextureImmediately,
        )
        destroyPrefilterResources()
        engine.destroyView(view)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
    }

    companion object {
        const val CUBEMAP_SIZE: Int = 64
        const val CUBEMAP_LEVELS: Int = 7
        const val MAX_CACHED_PROBES: Int = LocalProbeCaptureScheduler.MAX_CACHED_STATIC_PROBES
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
