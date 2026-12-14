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

    @Test fun defaultLayerIsBitZero() {
        assertEquals(0x01, WaterRenderLayers.DEFAULT_LAYER_MASK)
    }

    @Test fun mainViewShowsDefaultPlusWater() {
        assertEquals(0x03, WaterRenderLayers.MAIN_VIEW_LAYERS)
        assertTrue(WaterRenderLayers.waterVisible(WaterRenderLayers.MAIN_VIEW_LAYERS))
    }

    @Test fun refractionViewShowsDefaultOnly() {
        assertEquals(0x01, WaterRenderLayers.REFRACTION_VIEW_LAYERS)
        assertFalse(WaterRenderLayers.waterVisible(WaterRenderLayers.REFRACTION_VIEW_LAYERS))
    }

    @Test fun layerMaskSelectAndValues() {
        assertEquals(0x03, WaterRenderLayers.WATER_LAYER_SELECT)
        assertEquals(0x02, WaterRenderLayers.WATER_LAYER_VALUES)
    }

    @Test fun defaultRenderableMovesToWaterOnly() {
        assertEquals(0x02, WaterRenderLayers.waterOnlyLayerMask(0x01))
    }

    @Test fun waterOnlyKeepsHigherBits() {
        // Bits above 1 are untouched: 0xFF -> 0xFE (bit 0 cleared, bit 1 set).
        assertEquals(0xFE, WaterRenderLayers.waterOnlyLayerMask(0xFF))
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

    @Test fun waterVisiblePredicate() {
        assertTrue(WaterRenderLayers.waterVisible(0x02))
        assertTrue(WaterRenderLayers.waterVisible(0xFF))
        assertFalse(WaterRenderLayers.waterVisible(0x01))
        assertFalse(WaterRenderLayers.waterVisible(0x00))
    }
}
