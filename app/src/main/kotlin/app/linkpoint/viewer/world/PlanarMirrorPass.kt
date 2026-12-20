package app.linkpoint.viewer.world

import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.PlanarMirrorMath
import app.linkpoint.core.scene.ResolvedPlanarMirror
import app.linkpoint.core.scene.WaterRenderLayers
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.View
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
    textureDestroyer: FilamentTextureDestroyer? = null,
) {
    private val cameraEntity: Int = EntityManager.get().create()
    private val camera: Camera = engine.createCamera(cameraEntity)
    private val view: View = engine.createView()
    private val target = OffscreenRenderTarget2D(engine, view, textureDestroyer)
    private val standardProjMatrixBuf = DoubleArray(16)
    private val obliqueProjMatrixBuf = DoubleArray(16)
    private val projMatrixBuf = DoubleArray(16)
    private val viewMatrixBuf = DoubleArray(16)
    private val mirrorMatrixBuf = FloatArray(16)

    /** Sampleable offscreen linear mirror reflection texture, or `null` before first [render]. */
    val texture: Texture? get() = target.texture

    /** True once an offscreen target is currently allocated. */
    val isReady: Boolean get() = target.isReady

    /** True once [resize] has recorded a valid positive viewport dimension. */
    val hasViewportSize: Boolean get() = target.hasViewportSize

    init {
        view.scene = scene
        view.camera = camera
        // Keep the mirror capture camera fixed at Linkpoint's calibrated 1.0 exposure baseline
        // so uMirrorMap stores scene-referred linear radiance; prim_mirror.mat applies the main
        // camera exposure once via getExposure() when compositing postLightingColor.
        camera.setExposure(
            FilamentRenderPolicy.DEFAULT_CAMERA_APERTURE_FSTOP,
            FilamentRenderPolicy.BASELINE_CAMERA_SHUTTER_SPEED_SECONDS,
            FilamentRenderPolicy.BASELINE_CAMERA_SENSITIVITY_ISO,
        )
        // Render default world geometry, water, and non-shadow-casting effects/sky,
        // but exclude MIRROR_LAYER so planar mirrors never reflect themselves and
        // SCREEN_OVERLAY_LAYER so mono screen-space god rays never stamp onto mirrors.
        view.setLayerEnabled(WaterRenderLayers.WATER_LAYER, true)
        view.setLayerEnabled(WaterRenderLayers.MIRROR_LAYER, false)
        view.setLayerEnabled(WaterRenderLayers.NON_CASTER_LAYER, true)
        view.setLayerEnabled(WaterRenderLayers.SCREEN_OVERLAY_LAYER, false)
        view.isPostProcessingEnabled = false
        view.isShadowingEnabled = false
        view.isScreenSpaceRefractionEnabled = false
        view.antiAliasing = View.AntiAliasing.NONE
        view.dithering = View.Dithering.NONE
    }

    /**
     * Record the half-resolution (capped at 512 px) target size without allocating GPU textures.
     * Callers MUST unbind [texture] via `materials.bindPlanarMirrorMap(null, null)` before calling
     * [resize].
     */
    fun resize(viewportWidth: Int, viewportHeight: Int) {
        val (w, h) = PlanarMirrorMath.resolveMirrorTargetSize(viewportWidth, viewportHeight)
        target.setRequestedSize(w, h)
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
        if (!target.ensureTarget()) return null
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
        target.destroyTarget()
    }

    /**
     * Destroy the render target, textures, view, and camera. Call AFTER [Materials.destroy] so no
     * live `MaterialInstance` still references [texture].
     */
    fun destroy() {
        target.destroyTarget()
        engine.destroyView(view)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
    }

    companion object {
        private const val MIN_MIRROR_NEAR: Float = 0.05f
    }
}

/**
 * Scopes planar mirror reflection texture binding to mono camera passes so non-mono
 * renders (360° panorama cubemap captures and stereoscopic dual-eye previews) unbind
 * any stale mono mirror reflection map and fall back to glossy metallic IBL instead of
 * projecting a frozen mono frame.
 */
internal object PlanarMirrorPassScope {
    inline fun renderPanoramaPass(
        unbindPlanarMirror: () -> Unit,
        renderPanoramaView: () -> Unit,
    ) {
        unbindPlanarMirror()
        renderPanoramaView()
    }

    inline fun renderStereoPass(
        unbindPlanarMirror: () -> Unit,
        renderStereoEyes: () -> Unit,
    ) {
        unbindPlanarMirror()
        renderStereoEyes()
    }
}
