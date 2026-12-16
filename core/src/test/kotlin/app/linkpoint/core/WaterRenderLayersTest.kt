package app.linkpoint.core

import app.linkpoint.core.scene.WaterRenderLayers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaterRenderLayersTest {
    @Test fun waterLayerIsBitOne() {
        assertEquals(1, WaterRenderLayers.WATER_LAYER)
        assertEquals(0x02, WaterRenderLayers.WATER_LAYER_MASK)
    }

    @Test fun nonCasterLayerIsBitThree() {
        assertEquals(3, WaterRenderLayers.NON_CASTER_LAYER)
        assertEquals(0x08, WaterRenderLayers.NON_CASTER_LAYER_MASK)
    }

    @Test fun defaultLayerIsBitZero() {
        assertEquals(0x01, WaterRenderLayers.DEFAULT_LAYER_MASK)
    }

    @Test fun mainViewShowsDefaultWaterAndNonCaster() {
        assertEquals(0x0B, WaterRenderLayers.MAIN_VIEW_LAYERS)
        assertTrue(WaterRenderLayers.waterVisible(WaterRenderLayers.MAIN_VIEW_LAYERS))
        assertTrue(WaterRenderLayers.nonCasterVisible(WaterRenderLayers.MAIN_VIEW_LAYERS))
    }

    @Test fun refractionViewShowsDefaultAndNonCasterWithoutWater() {
        assertEquals(0x09, WaterRenderLayers.REFRACTION_VIEW_LAYERS)
        assertFalse(WaterRenderLayers.waterVisible(WaterRenderLayers.REFRACTION_VIEW_LAYERS))
        assertTrue(WaterRenderLayers.nonCasterVisible(WaterRenderLayers.REFRACTION_VIEW_LAYERS))
    }

    @Test fun projectorShadowViewExcludesWaterMirrorAndNonCasters() {
        assertEquals(0x01, WaterRenderLayers.PROJECTOR_SHADOW_VIEW_LAYERS)
        assertFalse(WaterRenderLayers.waterVisible(WaterRenderLayers.PROJECTOR_SHADOW_VIEW_LAYERS))
        assertFalse(WaterRenderLayers.mirrorVisible(WaterRenderLayers.PROJECTOR_SHADOW_VIEW_LAYERS))
        assertFalse(WaterRenderLayers.nonCasterVisible(WaterRenderLayers.PROJECTOR_SHADOW_VIEW_LAYERS))
    }

    @Test fun layerMaskSelectAndValues() {
        assertEquals(0x03, WaterRenderLayers.WATER_LAYER_SELECT)
        assertEquals(0x02, WaterRenderLayers.WATER_LAYER_VALUES)
        assertEquals(0x09, WaterRenderLayers.NON_CASTER_LAYER_SELECT)
        assertEquals(0x08, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
        assertEquals(0x01, WaterRenderLayers.CASTER_LAYER_VALUES)
    }

    @Test fun defaultRenderableMovesToWaterOnly() {
        assertEquals(0x02, WaterRenderLayers.waterOnlyLayerMask(0x01))
    }

    @Test fun defaultRenderableMovesToNonCasterOnly() {
        val nonCasterMask = WaterRenderLayers.nonCasterOnlyLayerMask(WaterRenderLayers.DEFAULT_LAYER_MASK)
        assertEquals(0x08, nonCasterMask)
        assertTrue(WaterRenderLayers.isOnNonCasterLayer(nonCasterMask))
        assertFalse(WaterRenderLayers.isOnWaterLayer(nonCasterMask))
        assertFalse(WaterRenderLayers.isOnMirrorLayer(nonCasterMask))
        assertTrue(nonCasterMask and WaterRenderLayers.MAIN_VIEW_LAYERS != 0)
        assertTrue(nonCasterMask and WaterRenderLayers.MAIN_VIEW_WITH_MIRROR_LAYERS != 0)
        assertTrue(nonCasterMask and WaterRenderLayers.REFRACTION_VIEW_LAYERS != 0)
        assertTrue(nonCasterMask and WaterRenderLayers.MIRROR_VIEW_LAYERS != 0)
        assertTrue(nonCasterMask and WaterRenderLayers.PROBE_CAPTURE_VIEW_LAYERS != 0)
        assertEquals(0, nonCasterMask and WaterRenderLayers.PROJECTOR_SHADOW_VIEW_LAYERS)
    }

    @Test fun waterOnlyKeepsHigherBits() {
        // Bits above 1 are untouched: 0xFF -> 0xFE (bit 0 cleared, bit 1 set).
        assertEquals(0xFE, WaterRenderLayers.waterOnlyLayerMask(0xFF))
    }

    @Test fun nonCasterOnlyKeepsUnrelatedBits() {
        // Bits other than 0 and 3 are untouched: 0xFF -> 0xFE (bit 0 cleared, bit 3 kept set).
        assertEquals(0xFE, WaterRenderLayers.nonCasterOnlyLayerMask(0xFF))
        assertEquals(0x08, WaterRenderLayers.nonCasterOnlyLayerMask(0x08))
    }

    @Test fun waterOnlyIsIdempotent() {
        assertEquals(0x02, WaterRenderLayers.waterOnlyLayerMask(0x02))
    }

    @Test fun isOnWaterLayer() {
        assertTrue(WaterRenderLayers.isOnWaterLayer(0x02))
        assertTrue(WaterRenderLayers.isOnWaterLayer(0x03))
        assertFalse(WaterRenderLayers.isOnWaterLayer(0x01))
        assertFalse(WaterRenderLayers.isOnWaterLayer(0x00))
    }

    @Test fun isOnNonCasterLayer() {
        assertTrue(WaterRenderLayers.isOnNonCasterLayer(0x08))
        assertTrue(WaterRenderLayers.isOnNonCasterLayer(0x09))
        assertFalse(WaterRenderLayers.isOnNonCasterLayer(0x01))
        assertFalse(WaterRenderLayers.isOnNonCasterLayer(0x02))
        assertFalse(WaterRenderLayers.isOnNonCasterLayer(0x04))
        assertFalse(WaterRenderLayers.isOnNonCasterLayer(0x00))
    }

    @Test fun waterVisiblePredicate() {
        assertTrue(WaterRenderLayers.waterVisible(0x02))
        assertTrue(WaterRenderLayers.waterVisible(0xFF))
        assertFalse(WaterRenderLayers.waterVisible(0x01))
        assertFalse(WaterRenderLayers.waterVisible(0x00))
    }

    @Test fun nonCasterVisiblePredicate() {
        assertTrue(WaterRenderLayers.nonCasterVisible(0x08))
        assertTrue(WaterRenderLayers.nonCasterVisible(0xFF))
        assertFalse(WaterRenderLayers.nonCasterVisible(0x01))
        assertFalse(WaterRenderLayers.nonCasterVisible(0x02))
        assertFalse(WaterRenderLayers.nonCasterVisible(0x04))
        assertFalse(WaterRenderLayers.nonCasterVisible(0x00))
    }

    @Test fun mirrorLayerIsBitTwo() {
        assertEquals(2, WaterRenderLayers.MIRROR_LAYER)
        assertEquals(0x04, WaterRenderLayers.MIRROR_LAYER_MASK)
    }

    @Test fun mainViewWithMirrorShowsDefaultWaterMirrorAndNonCaster() {
        assertEquals(0x0F, WaterRenderLayers.MAIN_VIEW_WITH_MIRROR_LAYERS)
        assertTrue(WaterRenderLayers.waterVisible(WaterRenderLayers.MAIN_VIEW_WITH_MIRROR_LAYERS))
        assertTrue(WaterRenderLayers.mirrorVisible(WaterRenderLayers.MAIN_VIEW_WITH_MIRROR_LAYERS))
        assertTrue(WaterRenderLayers.nonCasterVisible(WaterRenderLayers.MAIN_VIEW_WITH_MIRROR_LAYERS))
    }

    @Test fun mirrorAndProbeViewsExcludeMirrorLayer() {
        assertEquals(0x0B, WaterRenderLayers.MIRROR_VIEW_LAYERS)
        assertEquals(0x0B, WaterRenderLayers.PROBE_CAPTURE_VIEW_LAYERS)
        assertFalse(WaterRenderLayers.mirrorVisible(WaterRenderLayers.MIRROR_VIEW_LAYERS))
        assertFalse(WaterRenderLayers.mirrorVisible(WaterRenderLayers.PROBE_CAPTURE_VIEW_LAYERS))
        assertTrue(WaterRenderLayers.waterVisible(WaterRenderLayers.MIRROR_VIEW_LAYERS))
        assertTrue(WaterRenderLayers.nonCasterVisible(WaterRenderLayers.MIRROR_VIEW_LAYERS))
        assertTrue(WaterRenderLayers.nonCasterVisible(WaterRenderLayers.PROBE_CAPTURE_VIEW_LAYERS))
    }

    @Test fun mirrorLayerSelectValuesAndMaskTransform() {
        assertEquals(0x05, WaterRenderLayers.MIRROR_LAYER_SELECT)
        assertEquals(0x04, WaterRenderLayers.MIRROR_LAYER_VALUES)
        assertEquals(0x04, WaterRenderLayers.mirrorOnlyLayerMask(0x01))
        assertEquals(0x04, WaterRenderLayers.mirrorOnlyLayerMask(0x04))
        // Bit 0 cleared, bit 2 set, bit 1 and bits 3..7 preserved: 0xFF -> 0xFE
        assertEquals(0xFE, WaterRenderLayers.mirrorOnlyLayerMask(0xFF))
        assertTrue(WaterRenderLayers.isOnMirrorLayer(0x04))
        assertTrue(WaterRenderLayers.isOnMirrorLayer(0x07))
        assertFalse(WaterRenderLayers.isOnMirrorLayer(0x03))
    }
}
