package app.linkpoint.viewer.world

import app.linkpoint.core.scene.SpotProjector
import app.linkpoint.core.scene.Vec3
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
import kotlin.math.atan
import kotlin.math.max

/**
 * Pure-Kotlin dirty-state tracker for [ProjectorShadowPass] in [WorldRenderer].
 *
 * The projector depth map depends only on the bound [SpotProjector] pose/frustum and scene
 * geometry — never on the viewer camera pose. Stationary frames and pure camera-orbit frames
 * therefore skip both `ProjectorShadowPass.render` and the unbind/rebind uniform broadcasts.
 */
internal class ProjectorShadowDirtyTracker {
    var isDirty: Boolean = true
        private set
    private var lastBoundProjector: SpotProjector? = null
    private var lastShadowEnabled: Boolean = false

    /** Mark the cached projector depth map stale after any scene geometry mutation. */
    fun markGeometryDirty() {
        isDirty = true
    }

    /**
     * Reconcile the current frame's bound projector and shadow-enable gate (called from
     * `WorldRenderer.syncLights`). Marks dirty when the bound projector changes or when
     * projector shadows transition from disabled to enabled.
     */
    fun onProjectorStateUpdated(
        boundProjector: SpotProjector?,
        shadowEnabled: Boolean,
    ) {
        if (boundProjector != lastBoundProjector) {
            isDirty = true
            lastBoundProjector = boundProjector
        }
        if (shadowEnabled && !lastShadowEnabled) {
            isDirty = true
        }
        lastShadowEnabled = shadowEnabled
    }

    /**
     * Return true iff `WorldRenderer.doFrame` must unbind `uProjShadowMap`, re-render the
     * 512x512 depth target, and rebind the updated depth texture this frame.
     */
    fun shouldRenderThisFrame(
        shadowEnabled: Boolean,
        boundProjector: SpotProjector?,
        hasDepthTexture: Boolean,
    ): Boolean {
        if (!shadowEnabled || boundProjector == null) {
            isDirty = true
            return false
        }
        if (!hasDepthTexture) {
            isDirty = true
        }
        return isDirty
    }

    /** Clear the dirty flag after `ProjectorShadowPass.render` and shadow rebind succeed. */
    fun markRendered() {
        isDirty = false
    }

    /** Mark dirty when shadows are disabled or no projector is bound so re-enabling refreshes depth. */
    fun markShadowDisabled() {
        isDirty = true
    }

    fun reset() {
        isDirty = true
        lastBoundProjector = null
        lastShadowEnabled = false
    }
}

/**
 * Dedicated 512x512 depth shadow-map pass for the single bound [SpotProjector].
 *
 * The bound projector's Filament light entity is suppressed in [WorldRenderer.syncLights]
 * so Filament does not double-count diffuse illumination alongside the material-side
 * `postLighting` term in `prim_lit.mat`, `prim_lit_mask.mat`, and `prim_lit_blend.mat`.
 * Because a suppressed light has no Filament shadow map, this pass renders the scene's
 * depth from the projector's frustum into a lightweight offscreen `DEPTH24` target when
 * `effectiveSpotShadowDetail >= 2` (and Battery Saver / GPU load step-down are inactive).
 *
 * Targets are lazily allocated on first [render] so zero VRAM is consumed when shadows are
 * disabled, Battery Saver is active, or no textured spotlight is bound.
 */
class ProjectorShadowPass(
    private val engine: Engine,
    scene: Scene,
) {
    private val cameraEntity: Int = EntityManager.get().create()
    private val camera: Camera = engine.createCamera(cameraEntity)
    private val view: View = engine.createView()
    private var depthTextureBacking: Texture? = null
    private var colorTextureBacking: Texture? = null
    private var renderTarget: RenderTarget? = null
    private val projMatrixBuf = DoubleArray(16)
    private val viewMatrixBuf = DoubleArray(16)
    private val lightSpaceMatrixBuf = FloatArray(16)

    /** Sampleable 512x512 reversed-Z depth texture, or null before the first [render]. */
    val depthTexture: Texture? get() = depthTextureBacking

    /** True once the offscreen 512x512 depth target has been allocated. */
    val isReady: Boolean get() = renderTarget != null

    init {
        view.scene = scene
        view.camera = camera
        // Exclude translucent water so water surfaces do not cast opaque projector shadows.
        view.setLayerEnabled(WaterRenderLayers.WATER_LAYER, false)
        view.isPostProcessingEnabled = false
        view.isShadowingEnabled = false
        view.isScreenSpaceRefractionEnabled = false
        view.antiAliasing = View.AntiAliasing.NONE
        view.dithering = View.Dithering.NONE
    }

    private fun ensureTarget() {
        if (renderTarget != null) return
        val depth = Texture.Builder()
            .width(SHADOW_MAP_SIZE)
            .height(SHADOW_MAP_SIZE)
            .levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.DEPTH24)
            .usage(Texture.Usage.DEPTH_ATTACHMENT or Texture.Usage.SAMPLEABLE)
            .build(engine)
        val color = Texture.Builder()
            .width(SHADOW_MAP_SIZE)
            .height(SHADOW_MAP_SIZE)
            .levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.RGBA8)
            .usage(Texture.Usage.COLOR_ATTACHMENT)
            .build(engine)
        val target = RenderTarget.Builder()
            .texture(RenderTarget.AttachmentPoint.COLOR0, color)
            .texture(RenderTarget.AttachmentPoint.DEPTH, depth)
            .build(engine)
        view.renderTarget = target
        view.viewport = Viewport(0, 0, SHADOW_MAP_SIZE, SHADOW_MAP_SIZE)
        depthTextureBacking = depth
        colorTextureBacking = color
        renderTarget = target
    }

    /**
     * Render the scene depth from [projector]'s frustum into the 512x512 depth target and
     * return the column-major reversed-Z light-space (`projection * view`) matrix.
     *
     * Must be invoked between `Renderer.beginFrame` and `Renderer.endFrame` while no lit
     * material instance currently has [depthTexture] bound as `uProjShadowMap`.
     */
    fun render(renderer: Renderer, projector: SpotProjector): FloatArray {
        ensureTarget()
        val eye = projector.origin
        val center = eye + projector.axis
        val up = projector.up
        camera.lookAt(
            eye.x.toDouble(),
            eye.y.toDouble(),
            eye.z.toDouble(),
            center.x.toDouble(),
            center.y.toDouble(),
            center.z.toDouble(),
            up.x.toDouble(),
            up.y.toDouble(),
            up.z.toDouble(),
        )
        camera.setProjection(
            fovYDegreesFor(projector),
            safeAspectFor(projector),
            safeNearFor(projector),
            safeFarFor(projector),
            Camera.Fov.VERTICAL,
        )
        renderer.render(view)
        val proj = camera.getProjectionMatrix(projMatrixBuf)
        val viewMat = camera.getViewMatrix(viewMatrixBuf)
        return multiplyMatrices4x4(proj, viewMat, lightSpaceMatrixBuf)
    }

    /**
     * Destroy the render target, textures, view, and camera. Call AFTER [Materials.destroy]
     * so no live `MaterialInstance` still references [depthTexture].
     */
    fun destroy() {
        renderTarget?.let { engine.destroyRenderTarget(it) }
        renderTarget = null
        depthTextureBacking?.let { engine.destroyTexture(it) }
        depthTextureBacking = null
        colorTextureBacking?.let { engine.destroyTexture(it) }
        colorTextureBacking = null
        engine.destroyView(view)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
    }

    companion object {
        const val SHADOW_MAP_SIZE: Int = 512
        const val MIN_SHADOW_DETAIL: Int = 2

        /**
         * Gate for executing the projector depth shadow pass: runs only when a bound textured
         * spotlight is active, shadows are at spot-shadow detail (>= 2), Battery Saver is off,
         * and the GPU is not stepped down for load.
         */
        fun shouldRenderShadowMap(
            hasBoundProjector: Boolean,
            effectiveSpotShadowDetail: Int,
            batterySaverEnabled: Boolean,
            gpuOverloaded: Boolean = false,
        ): Boolean = hasBoundProjector &&
            !batterySaverEnabled &&
            !gpuOverloaded &&
            effectiveSpotShadowDetail >= MIN_SHADOW_DETAIL

        fun fovYDegreesFor(projector: SpotProjector): Double = Math.toDegrees(2.0 * atan(projector.tanHalfFov.toDouble().coerceAtLeast(1e-4)))
            .coerceIn(1.0, 179.0)

        fun safeAspectFor(projector: SpotProjector): Double = projector.aspect.toDouble().coerceIn(0.05, 20.0)

        fun safeNearFor(projector: SpotProjector): Double = projector.near.toDouble().coerceAtLeast(1e-3)

        fun safeFarFor(projector: SpotProjector): Double = maxOf(projector.far.toDouble(), safeNearFor(projector) + 0.1)

        /**
         * Column-major 4x4 matrix product `out = proj * view`, converting Filament's `DoubleArray`
         * camera matrices into the `FloatArray(16)` expected by `MaterialInstance.setParameter`.
         */
        fun multiplyMatrices4x4(
            proj: DoubleArray,
            view: DoubleArray,
            out: FloatArray = FloatArray(16),
        ): FloatArray {
            for (col in 0 until 4) {
                val vCol = col * 4
                val v0 = view[vCol]
                val v1 = view[vCol + 1]
                val v2 = view[vCol + 2]
                val v3 = view[vCol + 3]
                for (row in 0 until 4) {
                    out[vCol + row] = (
                        proj[row] * v0 +
                            proj[4 + row] * v1 +
                            proj[8 + row] * v2 +
                            proj[12 + row] * v3
                        ).toFloat()
                }
            }
            return out
        }

        /**
         * Pure-Kotlin reversed-Z infinite-far light-space matrix (`P * V`) matching Filament's
         * `Camera.setProjection` + `Camera.lookAt` for [projector].
         */
        fun buildLightSpaceMatrix(
            projector: SpotProjector,
            out: FloatArray = FloatArray(16),
        ): FloatArray {
            val f = 1.0 / projector.tanHalfFov.toDouble().coerceAtLeast(1e-4)
            val aspect = safeAspectFor(projector)
            val near = safeNearFor(projector)
            val sx = f / aspect
            val sy = f
            val r = projector.right
            val u = projector.up
            val a = projector.axis
            val o = projector.origin
            val rDotO = r.x.toDouble() * o.x + r.y.toDouble() * o.y + r.z.toDouble() * o.z
            val uDotO = u.x.toDouble() * o.x + u.y.toDouble() * o.y + u.z.toDouble() * o.z
            val aDotO = a.x.toDouble() * o.x + a.y.toDouble() * o.y + a.z.toDouble() * o.z

            out[0] = (sx * r.x).toFloat()
            out[1] = (sy * u.x).toFloat()
            out[2] = 0f
            out[3] = a.x

            out[4] = (sx * r.y).toFloat()
            out[5] = (sy * u.y).toFloat()
            out[6] = 0f
            out[7] = a.y

            out[8] = (sx * r.z).toFloat()
            out[9] = (sy * u.z).toFloat()
            out[10] = 0f
            out[11] = a.z

            out[12] = (-sx * rDotO).toFloat()
            out[13] = (-sy * uDotO).toFloat()
            out[14] = near.toFloat()
            out[15] = (-aDotO).toFloat()
            return out
        }

        /**
         * Project [worldPos] by column-major [lightSpaceMatrix] into `(u, v, ndcZ, clipW)`.
         */
        fun projectWorldPoint(lightSpaceMatrix: FloatArray, worldPos: Vec3): FloatArray {
            val cx = lightSpaceMatrix[0] * worldPos.x +
                lightSpaceMatrix[4] * worldPos.y +
                lightSpaceMatrix[8] * worldPos.z +
                lightSpaceMatrix[12]
            val cy = lightSpaceMatrix[1] * worldPos.x +
                lightSpaceMatrix[5] * worldPos.y +
                lightSpaceMatrix[9] * worldPos.z +
                lightSpaceMatrix[13]
            val cz = lightSpaceMatrix[2] * worldPos.x +
                lightSpaceMatrix[6] * worldPos.y +
                lightSpaceMatrix[10] * worldPos.z +
                lightSpaceMatrix[14]
            val cw = lightSpaceMatrix[3] * worldPos.x +
                lightSpaceMatrix[7] * worldPos.y +
                lightSpaceMatrix[11] * worldPos.z +
                lightSpaceMatrix[15]
            if (cw <= 0f) return floatArrayOf(-1f, -1f, 0f, cw)
            val ndcX = cx / cw
            val ndcY = cy / cw
            val ndcZ = cz / cw
            return floatArrayOf(ndcX * 0.5f + 0.5f, ndcY * 0.5f + 0.5f, ndcZ, cw)
        }

        /**
         * Pure-Kotlin mirror of the reversed-Z depth comparison in `prim_lit.mat` /
         * `prim_lit_mask.mat` / `prim_lit_blend.mat` for single-tap shadow visibility (`0f` = occluded,
         * `1f` = lit).
         */
        fun evaluateShadowVisibility(
            lightSpaceMatrix: FloatArray,
            worldPos: Vec3,
            surfaceNormal: Vec3,
            projectorOrigin: Vec3,
            sampledDepth: Float,
        ): Float {
            val projected = projectWorldPoint(lightSpaceMatrix, worldPos)
            val u = projected[0]
            val v = projected[1]
            val ndcZ = projected[2]
            val cw = projected[3]
            if (cw <= 0f || u < 0f || u > 1f || v < 0f || v > 1f) return 1f
            val toLight = (projectorOrigin - worldPos).normalized()
            val nl = max(surfaceNormal.dot(toLight), 0f)
            val bias = max(0.005f * (1f - nl), 0.001f) * ndcZ
            val refDepth = ndcZ + bias
            return if (refDepth >= sampledDepth) 1f else 0f
        }
    }
}
