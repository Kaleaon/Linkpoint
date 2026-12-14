package app.linkpoint.viewer.world

import app.linkpoint.core.scene.WaterRenderLayers
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.RenderTarget
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.View
import com.google.android.filament.Viewport

/**
 * The refraction screen-sample pass (studio-plan water prims, Phase 5 track,
 * step (c)+(d)): a second Filament View rendering the same Scene from the
 * same Camera into an offscreen colour target, with the water layer
 * deselected — so the target holds the scene behind the water, which
 * water.mat will sample with the resolved R/D/P offset (see
 * [app.linkpoint.core.scene.WaterPrimRefraction]).
 *
 * The target is half the viewport size (same aspect, so the main Camera's
 * projection stays valid) with its own depth texture — the pass renders a
 * full 3D scene, so it needs depth testing, not just a colour attachment.
 * water.mat samples the texture with the resolved R/D/P offset (see
 * [app.linkpoint.core.scene.WaterPrimRefraction]); the caller binds it
 * (see [app.linkpoint.viewer.world.WorldRenderer.bindWaterRefractionMap]).
 *
 * Labelled unverified until a device/CI run proves it (repo AGENTS.md:
 * only compile-verification exists for `app/.../world/`). WorldRenderer
 * owns three instances of this class: one mono pass, and one per eye for
 * the stereoscopic preview (each rendering from its eye's pose — the pass
 * reads whatever pose the shared camera holds when it renders). The 360°
 * cubemap capture has no pass and samples the mono texture.
 */
class RefractionPass(
    private val engine: Engine,
    scene: Scene,
    camera: Camera,
) {
    private val view: View = engine.createView()
    private var colorTexture: Texture? = null
    private var depthTexture: Texture? = null
    private var renderTarget: RenderTarget? = null
    private var targetWidth = 0
    private var targetHeight = 0
    private var resolvedColorFormat: Texture.InternalFormat? = null

    /** The colour texture the pass renders into, or null before the first resize. */
    val texture: Texture? get() = colorTexture

    /** True once a target exists (i.e. after the first [resize]). */
    val isReady: Boolean get() = renderTarget != null

    init {
        view.scene = scene
        view.camera = camera
        // The refraction view sees every layer EXCEPT water: water entities
        // live on the water layer only, so deselecting that bit excludes
        // them while everything else (layer 0, the default) still renders.
        // The default visible set is layer 0 only, so this is also the
        // explicit form of the default — it survives any later main-View
        // layer changes.
        view.setLayerEnabled(WaterRenderLayers.WATER_LAYER, false)
        // Post-processing OFF (linear scene-referred offscreen HDR contract):
        // this View renders linear scene-referred radiance directly into a
        // half-res R11F_G11F_B10F target (falling back to RGBA8 on unsupported
        // GPUs) without tone mapping, sRGB OETF, dithering, or FXAA. water.mat
        // samples uRefractionMap directly in linear space and composites it
        // with linear fog, sky reflections, and GGX specular before the main
        // View applies ColorGrading, tone mapping, and OETF once per frame.
        view.isPostProcessingEnabled = false
        // Shadows OFF: the half-res refraction target only supplies behind-water
        // colour samples for water.mat; leaving shadowing enabled re-runs Filament's
        // full directional CSM shadow-map passes on every frame for zero visual benefit.
        view.isShadowingEnabled = false
    }

    private fun selectColorFormat(): Texture.InternalFormat {
        resolvedColorFormat?.let { return it }
        val format = if (Texture.isTextureFormatSupported(engine, Texture.InternalFormat.R11F_G11F_B10F)) {
            Texture.InternalFormat.R11F_G11F_B10F
        } else {
            Texture.InternalFormat.RGBA8
        }
        resolvedColorFormat = format
        return format
    }

    /**
     * (Re)create the offscreen target at half the viewport size. No-op when
     * the size is unchanged and a target already exists; safe to call before
     * the first frame (the pass simply renders nothing until then).
     */
    fun resize(viewportWidth: Int, viewportHeight: Int) {
        val w = (viewportWidth / 2).coerceAtLeast(1)
        val h = (viewportHeight / 2).coerceAtLeast(1)
        if (w == targetWidth && h == targetHeight && renderTarget != null) return
        destroyTarget()
        targetWidth = w
        targetHeight = h
        val color = Texture.Builder()
            .width(w).height(h).levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(selectColorFormat())
            .usage(Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.SAMPLEABLE)
            .build(engine)
        val depth = Texture.Builder()
            .width(w).height(h).levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.DEPTH24)
            .usage(Texture.Usage.DEPTH_ATTACHMENT)
            .build(engine)
        val target = RenderTarget.Builder()
            .texture(RenderTarget.AttachmentPoint.COLOR0, color)
            .texture(RenderTarget.AttachmentPoint.DEPTH, depth)
            .build(engine)
        view.renderTarget = target
        view.viewport = Viewport(0, 0, w, h)
        colorTexture = color
        depthTexture = depth
        renderTarget = target
    }

    /**
     * Render the behind-water scene into the target. Must be called between
     * `Renderer.beginFrame` and `endFrame`; no-op before the first [resize].
     * The caller owns the camera pose — this pass shares the main Camera, so
     * it renders whatever the main view is about to render.
     */
    fun render(renderer: Renderer) {
        if (renderTarget != null) renderer.render(view)
    }

    private fun destroyTarget() {
        view.renderTarget = null
        renderTarget?.let { engine.destroyRenderTarget(it) }
        renderTarget = null
        colorTexture?.let { engine.destroyTexture(it) }
        colorTexture = null
        depthTexture?.let { engine.destroyTexture(it) }
        depthTexture = null
    }

    fun destroy() {
        destroyTarget()
        engine.destroyView(view)
    }
}
