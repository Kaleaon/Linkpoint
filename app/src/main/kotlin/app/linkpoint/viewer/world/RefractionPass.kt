package app.linkpoint.viewer.world

import app.linkpoint.core.scene.WaterRenderLayers
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.View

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
    textureDestroyer: FilamentTextureDestroyer? = null,
) {
    private val view: View = engine.createView()
    private val target = OffscreenRenderTarget2D(engine, view, textureDestroyer)

    /** The colour texture the pass renders into, or null before the first permitted [render]. */
    val texture: Texture? get() = target.texture

    /** True once an offscreen target is currently allocated (after the first permitted [render]). */
    val isReady: Boolean get() = target.isReady

    /** True once [resize] has recorded a valid positive viewport dimension. */
    val hasViewportSize: Boolean get() = target.hasViewportSize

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
        view.setLayerEnabled(WaterRenderLayers.NON_CASTER_LAYER, true)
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

    /**
     * Record the half-resolution target size for future renders without allocating GPU textures.
     * Destroys any existing target whose dimensions no longer match so the next permitted [render]
     * lazily recreates it at the updated size. Callers must unbind [texture] via
     * `bindWaterRefractionMap(null)` before calling [resize].
     *
     * Lazy target allocation in [OffscreenRenderTarget2D.ensureTarget] falls back once to
     * [Texture.InternalFormat.RGBA8] if allocating an HDR `R11F_G11F_B10F` target fails; if `RGBA8`
     * allocation also fails, it cleans up any partial resources and leaves [texture] null so
     * callers disable screen-space refraction cleanly.
     */
    fun resize(viewportWidth: Int, viewportHeight: Int) {
        if (viewportWidth <= 0 || viewportHeight <= 0) {
            target.setRequestedSize(0, 0)
            return
        }
        val w = (viewportWidth / 2).coerceAtLeast(1)
        val h = (viewportHeight / 2).coerceAtLeast(1)
        target.setRequestedSize(w, h)
    }

    /**
     * Lazily allocate the offscreen target (if [resize] recorded a valid viewport) and render the
     * behind-water scene into it. Must be called between `Renderer.beginFrame` and `endFrame`;
     * no-op before the first valid [resize]. The caller owns the camera pose — this pass shares
     * the main Camera, so it renders whatever the main view is about to render.
     */
    fun render(renderer: Renderer) {
        if (target.ensureTarget()) {
            renderer.render(view)
        }
    }

    /**
     * Release the offscreen color, depth, and render-target handles while preserving the recorded
     * viewport dimensions so a later permitted [render] can lazily reallocate them. Callers MUST
     * unbind [texture] via `bindWaterRefractionMap(null)` before calling this method.
     */
    fun releaseTarget() {
        target.destroyTarget()
    }

    fun destroy() {
        target.destroyTarget()
        engine.destroyView(view)
    }
}
