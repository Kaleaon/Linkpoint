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
 * cubemap capture unbinds the refraction map and uses the analytic water
 * path (as do offscreen local reflection probe and planar mirror passes).
 */
class RefractionPass(
    private val engine: Engine,
    scene: Scene,
    camera: Camera,
    textureDestroyer: FilamentTextureDestroyer? = null,
    guardBandEnabled: Boolean = false,
) {
    private val view: View = engine.createView()
    private val target = OffscreenRenderTarget2D(engine, view, textureDestroyer, sampleableDepth = true)
    private var appliedGuardBandEnabled: Boolean = false

    /** The colour texture the pass renders into, or null before the first permitted [render]. */
    val texture: Texture? get() = target.texture

    /** The sampleable `DEPTH24` texture paired with [texture], or null when unavailable. */
    val depthTexture: Texture? get() = target.depthTexture

    /** True once an offscreen target is currently allocated (after the first permitted [render]). */
    val isReady: Boolean get() = target.isReady

    /** True once [resize] has recorded a valid positive viewport dimension. */
    val hasViewportSize: Boolean get() = target.hasViewportSize

    /** Whether Filament guard bands are currently enabled on this pass's [View]. */
    val isGuardBandEnabled: Boolean get() = appliedGuardBandEnabled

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
        view.setLayerEnabled(WaterRenderLayers.SCREEN_OVERLAY_LAYER, false)
        // Post-processing OFF (linear scene-referred offscreen HDR contract):
        // this View renders linear scene-referred radiance directly into a
        // half-res R11F_G11F_B10F target (falling back to RGBA8 on unsupported
        // GPUs) without tone mapping, sRGB OETF, dithering, or FXAA. water.mat
        // samples uRefractionMap directly in linear space and composites it
        // with linear fog, sky reflections, and GGX specular before the main
        // View applies ColorGrading, tone mapping, and OETF once per frame.
        view.isPostProcessingEnabled = false
        // Filament screen-space refraction inside this pass would schedule its
        // final blit (blitLow), which aborts on software OpenGL ES renderers
        // (Publish #646); the other offscreen passes disable it the same way.
        view.isScreenSpaceRefractionEnabled = false
        view.antiAliasing = View.AntiAliasing.NONE
        // Shadows OFF: the half-res refraction target only supplies behind-water
        // colour samples for water.mat; leaving shadowing enabled re-runs Filament's
        // full directional CSM shadow-map passes on every frame for zero visual benefit.
        view.isShadowingEnabled = false
        if (guardBandEnabled) {
            setGuardBandEnabled(true)
        }
    }

    /**
     * Synchronize Filament [View.GuardBandOptions] with the main scene [View] so High/Ultra
     * presets keep screen-space refraction framing aligned with `getNormalizedViewportCoord()`.
     */
    fun setGuardBandEnabled(enabled: Boolean) {
        if (appliedGuardBandEnabled == enabled) return
        appliedGuardBandEnabled = enabled
        val guardBand = View.GuardBandOptions()
        guardBand.enabled = enabled
        view.guardBandOptions = guardBand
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

/**
 * Scopes water refraction texture binding to main camera passes so secondary
 * offscreen renders (local reflection probes, planar mirrors) and 360° panorama
 * cubemap captures use the view-independent analytic water path instead of
 * sampling the main viewport refraction map.
 */
internal object WaterRefractionPassScope {
    inline fun renderPanoramaPass(
        unbindRefraction: () -> Unit,
        renderPanoramaView: () -> Unit,
    ) {
        unbindRefraction()
        renderPanoramaView()
    }

    inline fun renderMonoPasses(
        runRefraction: Boolean,
        unbindRefraction: () -> Unit,
        renderRefractionPass: () -> Unit,
        renderLocalProbePass: () -> Unit,
        renderPlanarMirrorPass: () -> Unit,
        bindMonoRefraction: () -> Unit,
        renderMainView: () -> Unit,
    ) {
        unbindRefraction()
        renderRefractionPass()
        renderLocalProbePass()
        renderPlanarMirrorPass()
        if (runRefraction) {
            bindMonoRefraction()
        }
        renderMainView()
    }

    inline fun renderStereoEyePass(
        runRefraction: Boolean,
        redrawRefraction: Boolean,
        unbindRefraction: () -> Unit,
        renderRefractionPass: () -> Unit,
        bindEyeRefraction: () -> Unit,
        renderEyeView: () -> Unit,
    ) {
        if (runRefraction) {
            if (redrawRefraction) {
                unbindRefraction()
                renderRefractionPass()
            }
            bindEyeRefraction()
        } else {
            unbindRefraction()
        }
        renderEyeView()
    }
}

/**
 * Tracks the active main-view guard-band state so mono and lazily created stereoscopic
 * [RefractionPass] instances stay synchronized with `view.guardBandOptions`, and notifies
 * callers to invalidate cached offscreen targets whenever the setting toggles.
 */
internal class RefractionGuardBandSync {
    var enabled: Boolean = false
        private set

    /** Updates [enabled] and returns `true` when the guard-band state changed. */
    fun update(guardBandEnabled: Boolean): Boolean {
        val changed = enabled != guardBandEnabled
        enabled = guardBandEnabled
        return changed
    }
}

/**
 * Tracks the active presentation viewport dimensions applied to mono offscreen passes
 * ([RefractionPass] and [PlanarMirrorPass]) so entering, resizing, or exiting
 * external-display-only mode unbinds and resizes offscreen targets before rendering.
 */
internal class MonoOffscreenTargetSizeCoordinator {
    var width: Int = 0
        private set
    var height: Int = 0
        private set

    fun recordSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        this.width = width
        this.height = height
    }

    fun syncIfNeeded(
        targetWidth: Int,
        targetHeight: Int,
        targetsHaveViewportSize: Boolean,
        onResize: (width: Int, height: Int) -> Unit,
    ): Boolean {
        if (targetWidth <= 0 || targetHeight <= 0) return false
        if (width == targetWidth && height == targetHeight && targetsHaveViewportSize) {
            return false
        }
        onResize(targetWidth, targetHeight)
        width = targetWidth
        height = targetHeight
        return true
    }
}
