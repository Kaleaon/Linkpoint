package app.linkpoint.core.scene

/**
 * Filament layer assignment for the water render-target pass (studio-plan
 * water prims, Phase 5 track, step (c)+(d)).
 *
 * Filament layers are an 8-bit mask. A renderable defaults to layer 0 only
 * (mask 0x01 — RenderableManager.h: "By default, this is 0x1") and a View
 * shows only layer 0 by default (View.h: "By default, only layer 0
 * (bitmask 0x01) is visible"). So water entities live on their own layer
 * bit and both Views opt in/out explicitly:
 *
 * - the main View shows layer 0 + water + non-caster + screen overlay
 *   ([MAIN_VIEW_LAYERS]), or layer 0 + water + mirror + non-caster + screen
 *   overlay when planar mirrors are enabled ([MAIN_VIEW_WITH_MIRROR_LAYERS]);
 * - the refraction View shows layer 0 + non-caster ([REFRACTION_VIEW_LAYERS]),
 *   so the offscreen target holds the scene behind the water;
 * - the planar mirror and local probe capture Views show layer 0 + water +
 *   non-caster ([MIRROR_VIEW_LAYERS] / [PROBE_CAPTURE_VIEW_LAYERS]), excluding
 *   [MIRROR_LAYER] to prevent self-reflection and [SCREEN_OVERLAY_LAYER] so
 *   mono screen-space overlays never bake into reflections;
 * - the projector shadow View shows layer 0 only ([PROJECTOR_SHADOW_VIEW_LAYERS]),
 *   excluding water (bit 1), planar mirrors (bit 2), non-shadow-casting
 *   effects/translucent prims (bit 3), and screen overlays (bit 4).
 *
 * Bit 1 is assigned to water (region water, prim-water surfaces and finite-box
 * walls). Bit 2 is assigned to planar mirrors. Bit 3 is assigned to
 * non-shadow-casting world-space entities (sky, clouds, stars, aurora,
 * particles, weather, beacon, and translucent blend prims). Bit 4 is assigned
 * to mono screen-space overlays (radial sun/moon god rays) that depend on the
 * mono viewport projection and must stay excluded from offscreen, panorama,
 * and stereo views.
 *
 * This object is pure (no Filament dependency) so the assignment is pinned
 * by JVM unit tests ([WaterRenderLayersTest]); the app code only passes
 * these constants to the Filament builders.
 */
object WaterRenderLayers {
    /** Bit index of the water layer. */
    const val WATER_LAYER = 1

    /** Mask with only the water bit set. */
    const val WATER_LAYER_MASK = 0x02

    /** Bit index of the planar mirror layer (excluded from PlanarMirrorPass and LocalProbeCapturePass). */
    const val MIRROR_LAYER = 2

    /** Mask with only the planar mirror bit set. */
    const val MIRROR_LAYER_MASK = 0x04

    /** Bit index of the non-shadow-caster layer (sky, effects, translucent blend prims). */
    const val NON_CASTER_LAYER = 3

    /** Mask with only the non-caster bit set. */
    const val NON_CASTER_LAYER_MASK = 0x08

    /** Bit index of the mono screen-overlay layer (screen-space god rays; mono main View only). */
    const val SCREEN_OVERLAY_LAYER = 4

    /** Mask with only the screen-overlay bit set. */
    const val SCREEN_OVERLAY_LAYER_MASK = 0x10

    /** Mask with only the default layer (layer 0) set. */
    const val DEFAULT_LAYER_MASK = 0x01

    /** Layers the mono main View shows: default + water + non-caster + screen overlay. */
    const val MAIN_VIEW_LAYERS =
        DEFAULT_LAYER_MASK or WATER_LAYER_MASK or NON_CASTER_LAYER_MASK or SCREEN_OVERLAY_LAYER_MASK // 0x1B

    /** Layers the mono main View shows when planar mirrors are enabled: default + water + mirror + non-caster + screen overlay. */
    const val MAIN_VIEW_WITH_MIRROR_LAYERS =
        DEFAULT_LAYER_MASK or WATER_LAYER_MASK or MIRROR_LAYER_MASK or NON_CASTER_LAYER_MASK or SCREEN_OVERLAY_LAYER_MASK // 0x1F

    /** Layers the refraction View shows: default + non-caster — water and screen overlays excluded. */
    const val REFRACTION_VIEW_LAYERS = DEFAULT_LAYER_MASK or NON_CASTER_LAYER_MASK // 0x09

    /** Layers the planar mirror View shows: default + water + non-caster — mirror and screen-overlay layers excluded. */
    const val MIRROR_VIEW_LAYERS = DEFAULT_LAYER_MASK or WATER_LAYER_MASK or NON_CASTER_LAYER_MASK // 0x0B

    /** Layers the local probe cubemap capture View shows: default + water + non-caster — mirror and screen-overlay layers excluded. */
    const val PROBE_CAPTURE_VIEW_LAYERS = DEFAULT_LAYER_MASK or WATER_LAYER_MASK or NON_CASTER_LAYER_MASK // 0x0B

    /** Layers the projector shadow View shows: default casters only — water, mirrors, non-casters, and screen overlays excluded. */
    const val PROJECTOR_SHADOW_VIEW_LAYERS = DEFAULT_LAYER_MASK // 0x01

    /**
     * The `select` argument for `RenderableManager.Builder.layerMask` when
     * moving an entity onto the water layer: bits 0 and 1 are the ones this
     * pass owns, everything above bit 1 is left alone.
     */
    const val WATER_LAYER_SELECT = DEFAULT_LAYER_MASK or WATER_LAYER_MASK // 0x03

    /**
     * The `values` argument paired with [WATER_LAYER_SELECT]: bit 1 set,
     * bit 0 clear — the entity ends up on the water layer only.
     */
    const val WATER_LAYER_VALUES = WATER_LAYER_MASK // 0x02

    /**
     * The `select` argument for `RenderableManager.Builder.layerMask` when
     * moving a planar mirror entity onto [MIRROR_LAYER]: bits 0 and 2 are owned,
     * leaving water and higher bits untouched.
     */
    const val MIRROR_LAYER_SELECT = DEFAULT_LAYER_MASK or MIRROR_LAYER_MASK // 0x05

    /**
     * The `values` argument paired with [MIRROR_LAYER_SELECT]: bit 2 set,
     * bit 0 clear — the entity ends up on [MIRROR_LAYER] only.
     */
    const val MIRROR_LAYER_VALUES = MIRROR_LAYER_MASK // 0x04

    /**
     * The `select` argument for `RenderableManager.Builder.layerMask` when
     * assigning an entity to or from the non-caster layer (bits 0 and 3).
     */
    const val NON_CASTER_LAYER_SELECT = DEFAULT_LAYER_MASK or NON_CASTER_LAYER_MASK // 0x09

    /**
     * The `values` argument paired with [NON_CASTER_LAYER_SELECT]: bit 3 set,
     * bit 0 clear — the entity ends up on the non-caster layer only.
     */
    const val NON_CASTER_LAYER_VALUES = NON_CASTER_LAYER_MASK // 0x08

    /**
     * The `select` argument for `RenderableManager.Builder.layerMask` when
     * moving a screen-space overlay entity onto [SCREEN_OVERLAY_LAYER] (bits 0 and 4).
     */
    const val SCREEN_OVERLAY_LAYER_SELECT = DEFAULT_LAYER_MASK or SCREEN_OVERLAY_LAYER_MASK // 0x11

    /**
     * The `values` argument paired with [SCREEN_OVERLAY_LAYER_SELECT]: bit 4 set,
     * bit 0 clear — the entity ends up on [SCREEN_OVERLAY_LAYER] only.
     */
    const val SCREEN_OVERLAY_LAYER_VALUES = SCREEN_OVERLAY_LAYER_MASK // 0x10

    /**
     * The `values` argument paired with [NON_CASTER_LAYER_SELECT] to restore an
     * entity back to the default shadow-caster layer (bit 0 set, bit 3 clear).
     */
    const val CASTER_LAYER_VALUES = DEFAULT_LAYER_MASK // 0x01

    /**
     * The renderable mask that results from moving [mask] onto the water
     * layer only: bits 0–1 are replaced by [WATER_LAYER_VALUES], all higher
     * bits are kept. A default renderable (0x01) becomes 0x02.
     */
    fun waterOnlyLayerMask(mask: Int): Int = (mask and WATER_LAYER_SELECT.inv()) or WATER_LAYER_VALUES

    /**
     * The renderable mask that results from moving [mask] onto the mirror
     * layer only: bits 0 and 2 are replaced by [MIRROR_LAYER_VALUES], all other
     * bits are kept. A default renderable (0x01) becomes 0x04.
     */
    fun mirrorOnlyLayerMask(mask: Int): Int = (mask and MIRROR_LAYER_SELECT.inv()) or MIRROR_LAYER_VALUES

    /**
     * The renderable mask that results from moving [mask] onto the non-caster
     * layer only: bits 0 and 3 are replaced by [NON_CASTER_LAYER_VALUES], all
     * other bits are kept. A default renderable (0x01) becomes 0x08.
     */
    fun nonCasterOnlyLayerMask(mask: Int): Int = (mask and NON_CASTER_LAYER_SELECT.inv()) or NON_CASTER_LAYER_VALUES

    /**
     * The renderable mask that results from moving [mask] onto the screen-overlay
     * layer only: bits 0 and 4 are replaced by [SCREEN_OVERLAY_LAYER_VALUES], all
     * other bits are kept. A default renderable (0x01) becomes 0x10.
     */
    fun screenOverlayOnlyLayerMask(mask: Int): Int = (mask and SCREEN_OVERLAY_LAYER_SELECT.inv()) or SCREEN_OVERLAY_LAYER_VALUES

    /** True when [mask] has the water bit set. */
    fun isOnWaterLayer(mask: Int): Boolean = mask and WATER_LAYER_MASK != 0

    /** True when [mask] has the mirror bit set. */
    fun isOnMirrorLayer(mask: Int): Boolean = mask and MIRROR_LAYER_MASK != 0

    /** True when [mask] has the non-caster bit set. */
    fun isOnNonCasterLayer(mask: Int): Boolean = mask and NON_CASTER_LAYER_MASK != 0

    /** True when [mask] has the screen-overlay bit set. */
    fun isOnScreenOverlayLayer(mask: Int): Boolean = mask and SCREEN_OVERLAY_LAYER_MASK != 0

    /** True when a View showing [visibleLayers] renders the water layer. */
    fun waterVisible(visibleLayers: Int): Boolean = visibleLayers and WATER_LAYER_MASK != 0

    /** True when a View showing [visibleLayers] renders the mirror layer. */
    fun mirrorVisible(visibleLayers: Int): Boolean = visibleLayers and MIRROR_LAYER_MASK != 0

    /** True when a View showing [visibleLayers] renders the non-caster layer. */
    fun nonCasterVisible(visibleLayers: Int): Boolean = visibleLayers and NON_CASTER_LAYER_MASK != 0

    /** True when a View showing [visibleLayers] renders the screen-overlay layer. */
    fun screenOverlayVisible(visibleLayers: Int): Boolean = visibleLayers and SCREEN_OVERLAY_LAYER_MASK != 0
}
