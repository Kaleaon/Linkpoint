package app.linkpoint.viewer.world

import app.linkpoint.viewer.data.HudOverlayLayoutSettings
import app.linkpoint.viewer.data.HudOverlayPaddingPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HudOverlayLayoutSettingsTest {

    @Test
    fun normalizationClampsScalePaddingAndNonFiniteValues() {
        val raw = HudOverlayLayoutSettings(
            globalScale = 9.9f,
            horizontalPadding = -0.5f,
            topPadding = Float.NaN,
            bottomPadding = 0.99f,
        ).normalized()

        assertEquals(HudOverlayLayoutSettings.MAX_GLOBAL_SCALE, raw.globalScale, 1e-5f)
        assertEquals(0f, raw.horizontalPadding, 1e-5f)
        assertEquals(0f, raw.topPadding, 1e-5f)
        assertEquals(HudOverlayLayoutSettings.MAX_PADDING, raw.bottomPadding, 1e-5f)
    }

    @Test
    fun presetApplicationAndMatchingWorkDeterministically() {
        assertEquals(HudOverlayPaddingPreset.NONE, HudOverlayLayoutSettings.DEFAULT.matchingPreset())
        assertTrue(HudOverlayLayoutSettings.DEFAULT.isDefault)

        val comfortable = HudOverlayLayoutSettings.DEFAULT.withPreset(HudOverlayPaddingPreset.COMFORTABLE)
        assertEquals(HudOverlayPaddingPreset.COMFORTABLE, comfortable.matchingPreset())
        assertFalse(comfortable.isDefault)
        assertTrue(comfortable.overlayExtraHorizontalInsetDp > 0)
        assertTrue(comfortable.overlayExtraTopInsetDp > 0)
        assertTrue(comfortable.overlayExtraBottomInsetDp > 0)

        val custom = comfortable.copy(topPadding = 0.26f)
        assertNull(custom.matchingPreset())
    }

    @Test
    fun multiHudStateCombinesGlobalScaleAndPaddingWithPerHudTransforms() {
        val state = MultiHudState()
        state.reconcileWornHuds(listOf(101L, 102L))
        state.focusForEdit(101L)
        state.adjustScale(0.20f) // per-HUD scale = 1.20f
        val revBefore = state.stateRevision

        assertTrue(
            state.setGlobalLayout(
                globalScale = 0.75f,
                paddingH = 0.08f,
                paddingTop = 0.12f,
                paddingBottom = 0.16f,
            ),
        )
        assertTrue("Global layout mutation must increment stateRevision", state.stateRevision > revBefore)

        // Identical values are a no-op.
        val revAfter = state.stateRevision
        assertFalse(
            state.setGlobalLayout(
                globalScale = 0.75f,
                paddingH = 0.08f,
                paddingTop = 0.12f,
                paddingBottom = 0.16f,
            ),
        )
        assertEquals(revAfter, state.stateRevision)

        val t1 = state.transformFor(101L)
        val t2 = state.transformFor(102L)
        assertEquals(0.90f, t1.scaleFactor, 1e-4f) // 1.20 * 0.75
        assertEquals(0.75f, t2.scaleFactor, 1e-4f) // 1.00 * 0.75
        assertEquals(0.08f, t1.paddingH, 1e-4f)
        assertEquals(0.12f, t1.paddingTop, 1e-4f)
        assertEquals(0.16f, t1.paddingBottom, 1e-4f)
        assertEquals(0.08f, t2.paddingH, 1e-4f)
    }
}
