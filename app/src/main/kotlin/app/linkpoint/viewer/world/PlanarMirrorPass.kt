package app.linkpoint.viewer.world

import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FilamentCameraExposurePlan
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.PlanarMirrorMath
import app.linkpoint.core.scene.ResolvedPlanarMirror
import app.linkpoint.core.scene.WaterRenderLayers
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.RenderTarget
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.View
import com.google.android.filament.Viewport
import kotlin.math.max

/**
 * Dedicated offscreen planar mirror reflection pass.
 *
 * Renders the scene from a mirrored camera pose across the nearest frustum-visible planar mirror
 * prim (`probe.isMirror == true`) into a half-resolution (capped at 512 px) `SAMPLER_2D`
 * `RenderTarget` in `R11F_G11F_B10F` format (with `RGBA8` fallback via
 * [Texture.isTextureFormatMipmappable]).
 *
 * Excludes [WaterRenderLayers.MIRROR_LAYER] so mirrors never reflect themselves or trigger a
 * read/write feedback loop. Callers MUST unbind [texture] from `Materials` before calling
 * [render], [resize], or [releaseTarget].
 */
class PlanarMirrorPass(
    private val engine: Engine,
    scene: Scene,
    private val textureDestroyer: FilamentTextureDestroyer? = null,
) {
    private val cameraEntity: Int = EntityManager.get().create()
    private val camera: Camera = engine.createCamera(cameraEntity)
    private val view: View = engine.createView()
    private var colorTexture: Texture? = null
    private var depthTexture: Texture? = null
    private var renderTarget: RenderTarget? = null
    private var requestedWidth = 0
    private var requestedHeight = 0
    private var targetWidth = 0
    private var targetHeight = 0
    private var resolvedColorFormat: Texture.InternalFormat? = null
    private val standardProjMatrixBuf = DoubleArray(16)
    private val obliqueProjMatrixBuf = DoubleArray(16)
    private val projMatrixBuf = DoubleArray(16)
    private val viewMatrixBuf = DoubleArray(16)
    private val mirrorMatrixBuf = FloatArray(16)

    /** Sampleable offscreen linear mirror reflection texture, or `null` before first [render]. */
    val texture: Texture? get() = colorTexture

    /** True once an offscreen target is currently allocated. */
    val isReady: Boolean get() = renderTarget != null

    /** True once [resize] has recorded a valid positive viewport dimension. */
    val hasViewportSize: Boolean get() = requestedWidth > 0 && requestedHeight > 0

    init {
        view.scene = scene
        view.camera = camera
        camera.setExposure(
            FilamentRenderPolicy.DEFAULT_CAMERA_APERTURE_FSTOP,
            FilamentRenderPolicy.BASELINE_CAMERA_SHUTTER_SPEED_SECONDS,
            FilamentRenderPolicy.BASELINE_CAMERA_SENSITIVITY_ISO,
        )
        // Render default world geometry, water, and non-shadow-casting effects/sky,
        // but exclude MIRROR_LAYER so planar mirrors never reflect themselves.
        view.setLayerEnabled(WaterRenderLayers.WATER_LAYER, true)
        view.setLayerEnabled(WaterRenderLayers.MIRROR_LAYER, false)
        view.setLayerEnabled(WaterRenderLayers.NON_CASTER_LAYER, true)
        view.isPostProcessingEnabled = false
        view.isShadowingEnabled = false
        view.isScreenSpaceRefractionEnabled = false
        view.antiAliasing = View.AntiAliasing.NONE
        view.dithering = View.Dithering.NONE
    }

    /**
     * Synchronize the mirror camera's Filament exposure with the main camera so reflections
     * composited through `prim_mirror.mat`'s `postLightingColor` match active adaptive exposure.
     */
    fun setExposure(aperture: Float, shutterSpeed: Float, sensitivity: Float) {
        camera.setExposure(aperture, shutterSpeed, sensitivity)
    }

    /**
     * Synchronize the mirror camera's exposure with the main camera's [FilamentCameraExposurePlan].
     */
    fun setExposure(plan: FilamentCameraExposurePlan) {
        setExposure(plan.aperture, plan.shutterSpeed, plan.sensitivity)
    }

    private fun selectColorFormat(): Texture.InternalFormat {
        resolvedColorFormat?.let { return it }
        val colorRenderableHdr = runCatching {
            Texture.isTextureFormatSupported(engine, Texture.InternalFormat.R11F_G11F_B10F) &&
                Texture.isTextureFormatMipmappable(engine, Texture.InternalFormat.R11F_G11F_B10F)
        }.getOrDefault(false)
        val format = if (colorRenderableHdr) {
            Texture.InternalFormat.R11F_G11F_B10F
        } else {
            Texture.InternalFormat.RGBA8
        }
        resolvedColorFormat = format
        return format
    }

    /**
     * Record the half-resolution (capped at 512 px) target size without allocating GPU textures.
     * Callers MUST unbind [texture] via `materials.bindPlanarMirrorMap(null, null)` before calling
     * [resize].
     */
    fun resize(viewportWidth: Int, viewportHeight: Int) {
        val (w, h) = PlanarMirrorMath.resolveMirrorTargetSize(viewportWidth, viewportHeight)
        if (w <= 0 || h <= 0) {
            requestedWidth = 0
            requestedHeight = 0
            destroyTarget()
            return
        }
        requestedWidth = w
        requestedHeight = h
        if (renderTarget != null && (w != targetWidth || h != targetHeight)) {
            destroyTarget()
        }
    }

    private fun ensureTarget(): Boolean {
        val w = requestedWidth
        val h = requestedHeight
        if (w <= 0 || h <= 0) return false
        if (renderTarget != null && w == targetWidth && h == targetHeight) return true
        destroyTarget()
        val initialFormat = selectColorFormat()
        val created = if (tryCreateTarget(w, h, initialFormat)) {
            true
        } else if (initialFormat != Texture.InternalFormat.RGBA8) {
            resolvedColorFormat = Texture.InternalFormat.RGBA8
            tryCreateTarget(w, h, Texture.InternalFormat.RGBA8)
        } else {
            false
        }
        if (created) {
            targetWidth = w
            targetHeight = h
        } else {
            targetWidth = 0
            targetHeight = 0
        }
        return created
    }

    private fun tryCreateTarget(w: Int, h: Int, colorFormat: Texture.InternalFormat): Boolean {
        var color: Texture? = null
        var depth: Texture? = null
        var target: RenderTarget? = null
        return try {
            val builtColor = Texture.Builder()
                .width(w)
                .height(h)
                .levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(colorFormat)
                .usage(Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.SAMPLEABLE)
                .build(engine)
            color = builtColor
            val builtDepth = Texture.Builder()
                .width(w)
                .height(h)
                .levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(Texture.InternalFormat.DEPTH24)
                .usage(Texture.Usage.DEPTH_ATTACHMENT)
                .build(engine)
            depth = builtDepth
            val builtTarget = RenderTarget.Builder()
                .texture(RenderTarget.AttachmentPoint.COLOR0, builtColor)
                .texture(RenderTarget.AttachmentPoint.DEPTH, builtDepth)
                .build(engine)
            target = builtTarget
            view.renderTarget = builtTarget
            view.viewport = Viewport(0, 0, w, h)
            colorTexture = builtColor
            depthTexture = builtDepth
            renderTarget = builtTarget
            true
        } catch (_: Exception) {
            target?.let {
                view.renderTarget = null
                engine.destroyRenderTarget(it)
            }
            color?.let { engine.destroyTexture(it) }
            depth?.let { engine.destroyTexture(it) }
            false
        }
    }

    /**
     * Render the reflected scene from [mainCameraPose] across [mirror] and return the column-major
     * `projection * view` matrix (`FloatArray(16)`) for `prim_mirror.mat`, or `null` if target
     * allocation failed.
     *
     * Must be called between `Renderer.beginFrame` and `Renderer.endFrame` AFTER unbinding
     * [texture] from all live material instances.
     */
    fun render(
        renderer: Renderer,
        mainCameraPose: CameraPose,
        fovYDegrees: Double,
        aspect: Double,
        mirror: ResolvedPlanarMirror,
        cameraNear: Float,
        cameraFar: Float,
    ): FloatArray? {
        if (!ensureTarget()) return null
        val reflected = PlanarMirrorMath.reflectCameraPose(
            cameraPose = mainCameraPose,
            planePoint = mirror.planePoint,
            planeNormal = mirror.planeNormal,
        )
        val clampedFov = fovYDegrees.coerceIn(10.0, 150.0)
        val clampedAspect = aspect.coerceIn(0.2, 5.0)
        val near = max(mirror.clipDistance, cameraNear).coerceAtLeast(MIN_MIRROR_NEAR)
        val far = max(cameraFar, near + 1f)
        val standardProj = PlanarMirrorMath.buildPerspectiveProjectionMatrix(
            fovYDegrees = clampedFov,
            aspect = clampedAspect,
            near = near.toDouble(),
            far = far.toDouble(),
            out = standardProjMatrixBuf,
        )
        val obliqueProj = PlanarMirrorMath.buildObliqueProjectionMatrix(
            reflectedPose = reflected,
            planePoint = mirror.planePoint,
            planeNormal = mirror.planeNormal,
            standardProjection = standardProj,
            out = obliqueProjMatrixBuf,
        )
        if (obliqueProj != null) {
            camera.setCustomProjection(
                obliqueProj,
                standardProj,
                near.toDouble(),
                far.toDouble(),
            )
        } else {
            camera.setProjection(
                clampedFov,
                clampedAspect,
                near.toDouble(),
                far.toDouble(),
                Camera.Fov.VERTICAL,
            )
        }
        camera.lookAt(
            reflected.eye.x.toDouble(),
            reflected.eye.y.toDouble(),
            reflected.eye.z.toDouble(),
            reflected.center.x.toDouble(),
            reflected.center.y.toDouble(),
            reflected.center.z.toDouble(),
            reflected.up.x.toDouble(),
            reflected.up.y.toDouble(),
            reflected.up.z.toDouble(),
        )
        renderer.render(view)
        val proj = camera.getProjectionMatrix(projMatrixBuf)
        val viewMat = camera.getViewMatrix(viewMatrixBuf)
        return ProjectorShadowPass.multiplyMatrices4x4(proj, viewMat, mirrorMatrixBuf)
    }

    /**
     * Release the offscreen color, depth, and render-target handles while preserving recorded
     * viewport dimensions for lazy reallocation. Callers MUST unbind [texture] first.
     */
    fun releaseTarget() {
        destroyTarget()
    }

    private fun destroyTarget() {
        view.renderTarget = null
        renderTarget?.let { engine.destroyRenderTarget(it) }
        renderTarget = null
        colorTexture?.let {
            if (textureDestroyer != null) {
                textureDestroyer.enqueue(it)
            } else {
                engine.destroyTexture(it)
            }
        }
        colorTexture = null
        depthTexture?.let {
            if (textureDestroyer != null) {
                textureDestroyer.enqueue(it)
            } else {
                engine.destroyTexture(it)
            }
        }
        depthTexture = null
        targetWidth = 0
        targetHeight = 0
    }

    /**
     * Destroy the render target, textures, view, and camera. Call AFTER [Materials.destroy] so no
     * live `MaterialInstance` still references [texture].
     */
    fun destroy() {
        destroyTarget()
        engine.destroyView(view)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
    }

    companion object {
        private const val MIN_MIRROR_NEAR: Float = 0.05f
    }
}
