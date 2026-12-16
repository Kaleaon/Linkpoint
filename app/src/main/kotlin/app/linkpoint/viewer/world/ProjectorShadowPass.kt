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
 * Pure-Kotlin ping-pong target manager for [ProjectorShadowPass].
 *
 * Allocates two `DEPTH24` textures and two `RenderTarget` handles on first use, probing a
 * depth-only `RenderTarget` first and falling back once to a single shared `R8` color attachment
 * if the backend rejects a color-less target. Each shadow redraw renders into the inactive back
 * target while lit materials continue sampling the front depth texture, eliminating read/write
 * feedback loops without unbinding `uProjShadowMap` before rendering.
 */
internal class ProjectorShadowPingPong<D : Any, C : Any, RT : Any> {
    internal data class WriteSlot<D : Any, RT : Any>(
        val index: Int,
        val depthTexture: D,
        val renderTarget: RT,
    )

    private var depth0: D? = null
    private var depth1: D? = null
    private var target0: RT? = null
    private var target1: RT? = null
    private var sharedFallbackColor: C? = null
    private var frontIndex: Int = -1

    /** True once both ping-pong depth textures and render targets are allocated. */
    val isAllocated: Boolean
        get() = target0 != null && target1 != null

    /** Currently sampleable front depth texture, or null before the first committed write. */
    val frontDepthTexture: D?
        get() = when (frontIndex) {
            0 -> depth0
            1 -> depth1
            else -> null
        }

    /** Shared fallback color texture (`R8`), or null when depth-only render targets succeeded. */
    val fallbackColorTexture: C?
        get() = sharedFallbackColor

    /** True if the backend rejected depth-only render targets and fell back to `R8`. */
    val usesColorFallback: Boolean
        get() = sharedFallbackColor != null

    /**
     * Lazily allocate the ping-pong `DEPTH24` textures and `RenderTarget`s.
     * Returns true if new targets were allocated during this call, or false if already allocated.
     */
    inline fun ensureAllocated(
        createDepthTexture: () -> D,
        createFallbackColorTexture: () -> C,
        buildDepthOnlyTarget: (D) -> RT,
        buildColorDepthTarget: (C, D) -> RT,
        destroyDepthTexture: (D) -> Unit,
        destroyColorTexture: (C) -> Unit,
        destroyRenderTarget: (RT) -> Unit,
    ): Boolean {
        if (isAllocated) return false
        val d0 = createDepthTexture()
        val d1 = try {
            createDepthTexture()
        } catch (t: Throwable) {
            destroyDepthTexture(d0)
            throw t
        }
        val depthOnlySuccess = runCatching {
            val rt0 = buildDepthOnlyTarget(d0)
            val rt1 = try {
                buildDepthOnlyTarget(d1)
            } catch (t: Throwable) {
                destroyRenderTarget(rt0)
                throw t
            }
            depth0 = d0
            depth1 = d1
            target0 = rt0
            target1 = rt1
            sharedFallbackColor = null
            frontIndex = -1
        }
        if (depthOnlySuccess.isSuccess) return true

        val fallbackColor = try {
            createFallbackColorTexture()
        } catch (t: Throwable) {
            destroyDepthTexture(d1)
            destroyDepthTexture(d0)
            throw t
        }
        var rt0: RT? = null
        try {
            rt0 = buildColorDepthTarget(fallbackColor, d0)
            val rt1 = buildColorDepthTarget(fallbackColor, d1)
            depth0 = d0
            depth1 = d1
            target0 = rt0
            target1 = rt1
            sharedFallbackColor = fallbackColor
            frontIndex = -1
            return true
        } catch (t: Throwable) {
            rt0?.let(destroyRenderTarget)
            destroyColorTexture(fallbackColor)
            destroyDepthTexture(d1)
            destroyDepthTexture(d0)
            throw t
        }
    }

    /**
     * Return the inactive back slot to render into. Guarantees the returned slot's depth texture
     * is never the currently sampleable [frontDepthTexture].
     */
    fun acquireWriteSlot(): WriteSlot<D, RT> {
        check(isAllocated) { "Ping-pong shadow targets must be allocated before acquiring a write slot" }
        val writeIndex = if (frontIndex == 0) 1 else 0
        val depth = checkNotNull(if (writeIndex == 0) depth0 else depth1)
        val target = checkNotNull(if (writeIndex == 0) target0 else target1)
        return WriteSlot(index = writeIndex, depthTexture = depth, renderTarget = target)
    }

    /** Promote [slot] to the active front depth texture after the shadow pass finishes rendering. */
    fun commitWriteSlot(slot: WriteSlot<D, RT>) {
        check(isAllocated && (slot.index == 0 || slot.index == 1)) {
            "Invalid ping-pong slot index ${slot.index}"
        }
        frontIndex = slot.index
    }

    /** Destroy both render targets, both depth textures, and any shared fallback color texture. */
    inline fun destroy(
        destroyRenderTarget: (RT) -> Unit,
        destroyDepthTexture: (D) -> Unit,
        destroyColorTexture: (C) -> Unit,
    ) {
        target0?.let(destroyRenderTarget)
        target0 = null
        target1?.let(destroyRenderTarget)
        target1 = null
        depth0?.let(destroyDepthTexture)
        depth0 = null
        depth1?.let(destroyDepthTexture)
        depth1 = null
        sharedFallbackColor?.let(destroyColorTexture)
        sharedFallbackColor = null
        frontIndex = -1
    }
}

/**
 * Dedicated 512x512 depth shadow-map pass for the single bound [SpotProjector].
 *
 * The bound projector's Filament light entity is suppressed in [WorldRenderer.syncLights]
 * so Filament does not double-count diffuse illumination alongside the material-side
 * `postLighting` term in `prim_lit.mat`, `prim_lit_mask.mat`, and `prim_lit_blend.mat`.
 * Because a suppressed light has no Filament shadow map, this pass renders the scene's
 * depth from the projector's frustum into double-buffered offscreen `DEPTH24` targets when
 * `effectiveSpotShadowDetail >= 2` (and Battery Saver / GPU load step-down are inactive).
 *
 * Targets are lazily allocated on first [render] so zero VRAM is consumed when shadows are
 * disabled, Battery Saver is active, or no textured spotlight is bound.
 */
class ProjectorShadowPass(
    private val engine: Engine,
    scene: Scene,
    private val textureDestroyer: FilamentTextureDestroyer? = null,
) {
    private val cameraEntity: Int = EntityManager.get().create()
    private val camera: Camera = engine.createCamera(cameraEntity)
    private val view: View = engine.createView()
    private val pingPong = ProjectorShadowPingPong<Texture, Texture, RenderTarget>()
    private val projMatrixBuf = DoubleArray(16)
    private val viewMatrixBuf = DoubleArray(16)
    private val lightSpaceMatrixBuf = FloatArray(16)

    /** Sampleable 512x512 reversed-Z front depth texture, or null before the first [render]. */
    val depthTexture: Texture? get() = pingPong.frontDepthTexture

    /** True once the offscreen 512x512 ping-pong depth targets have been allocated. */
    val isReady: Boolean get() = pingPong.isAllocated

    init {
        view.scene = scene
        view.camera = camera
        // Exclude translucent water and non-shadow-casting effects/blend prims from the shadow pass.
        view.setLayerEnabled(WaterRenderLayers.WATER_LAYER, false)
        view.setLayerEnabled(WaterRenderLayers.NON_CASTER_LAYER, false)
        view.isPostProcessingEnabled = false
        view.isShadowingEnabled = false
        view.isScreenSpaceRefractionEnabled = false
        view.antiAliasing = View.AntiAliasing.NONE
        view.dithering = View.Dithering.NONE
    }

    private fun ensureTarget() {
        val allocated = pingPong.ensureAllocated(
            createDepthTexture = {
                Texture.Builder()
                    .width(SHADOW_MAP_SIZE)
                    .height(SHADOW_MAP_SIZE)
                    .levels(1)
                    .sampler(Texture.Sampler.SAMPLER_2D)
                    .format(Texture.InternalFormat.DEPTH24)
                    .usage(Texture.Usage.DEPTH_ATTACHMENT or Texture.Usage.SAMPLEABLE)
                    .build(engine)
            },
            createFallbackColorTexture = {
                Texture.Builder()
                    .width(SHADOW_MAP_SIZE)
                    .height(SHADOW_MAP_SIZE)
                    .levels(1)
                    .sampler(Texture.Sampler.SAMPLER_2D)
                    .format(Texture.InternalFormat.R8)
                    .usage(Texture.Usage.COLOR_ATTACHMENT)
                    .build(engine)
            },
            buildDepthOnlyTarget = { depth ->
                RenderTarget.Builder()
                    .texture(RenderTarget.AttachmentPoint.DEPTH, depth)
                    .build(engine)
            },
            buildColorDepthTarget = { color, depth ->
                RenderTarget.Builder()
                    .texture(RenderTarget.AttachmentPoint.COLOR0, color)
                    .texture(RenderTarget.AttachmentPoint.DEPTH, depth)
                    .build(engine)
            },
            destroyDepthTexture = { engine.destroyTexture(it) },
            destroyColorTexture = { engine.destroyTexture(it) },
            destroyRenderTarget = { engine.destroyRenderTarget(it) },
        )
        if (allocated) {
            view.viewport = Viewport(0, 0, SHADOW_MAP_SIZE, SHADOW_MAP_SIZE)
        }
    }

    /**
     * Render the scene depth from [projector]'s frustum into the inactive back 512x512 depth
     * target, swap it to [depthTexture], and return the column-major reversed-Z light-space
     * (`projection * view`) matrix.
     *
     * Must be invoked between `Renderer.beginFrame` and `Renderer.endFrame`. Because the back
     * target is never the currently bound [depthTexture], lit materials may remain bound to the
     * previous front depth texture during rendering without a read/write feedback loop.
     */
    fun render(renderer: Renderer, projector: SpotProjector): FloatArray {
        ensureTarget()
        val writeSlot = pingPong.acquireWriteSlot()
        view.renderTarget = writeSlot.renderTarget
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
        pingPong.commitWriteSlot(writeSlot)
        val proj = camera.getProjectionMatrix(projMatrixBuf)
        val viewMat = camera.getViewMatrix(viewMatrixBuf)
        return multiplyMatrices4x4(proj, viewMat, lightSpaceMatrixBuf)
    }

    /**
     * Release both ping-pong render targets, both depth textures, and any fallback `R8` texture
     * while keeping [view] and [camera] alive so a subsequent [render] can lazily reallocate them.
     * Callers MUST unbind `uProjShadowMap` via [Materials.bindProjectorShadowMap] `(null, null)`
     * before calling this method so no live `MaterialInstance` samples a retired texture.
     */
    fun releaseTargets() {
        view.renderTarget = null
        val destroyTexture: (Texture) -> Unit = { tex ->
            if (textureDestroyer != null) {
                textureDestroyer.enqueue(tex)
            } else {
                engine.destroyTexture(tex)
            }
        }
        pingPong.destroy(
            destroyRenderTarget = { engine.destroyRenderTarget(it) },
            destroyDepthTexture = destroyTexture,
            destroyColorTexture = destroyTexture,
        )
    }

    /**
     * Destroy both ping-pong render targets, both depth textures, any fallback `R8` texture,
     * the view, and the camera. Call AFTER [Materials.destroy] so no live `MaterialInstance`
     * still references either depth texture.
     */
    fun destroy() {
        releaseTargets()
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
