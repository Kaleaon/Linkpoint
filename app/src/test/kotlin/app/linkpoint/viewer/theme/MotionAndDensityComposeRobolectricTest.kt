package app.linkpoint.viewer.theme

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class MotionAndDensityComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun linkpointThemeProvidesLocalLinkpointMotionAndHonorsReduceMotionAndPowerSuspension() {
        var activePack by mutableStateOf(LayoutPacks.M3_EXPRESSIVE)
        var reduceMotion by mutableStateOf(false)
        var effectsState by mutableStateOf<UiEffectsState?>(null)
        var observedMotion: ResolvedMotionTokens? = null
        var observedDensity: ResolvedDensityTokens? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides reduceMotion) {
                LinkpointTheme(
                    palette = Palettes.ALL.first(),
                    layout = activePack,
                    uiEffectsState = effectsState,
                ) {
                    observedMotion = LocalLinkpointMotion.current
                    observedDensity = LocalLinkpointLook.current.densityTokens
                }
            }
        }

        composeRule.waitForIdle()
        // Material 3 (Comfortable, Standard)
        assertEquals(MotionProfile.STANDARD, observedMotion?.effectiveProfile)
        assertFalse(observedMotion?.isExpressiveActive ?: true)
        assertFalse(observedMotion?.isMotionCollapsed ?: true)
        assertEquals(DensityProfile.COMFORTABLE, observedDensity?.densityProfile)

        // Switch to Cyberpunk (Compact, Expressive)
        activePack = LayoutPacks.CYBERPUNK
        composeRule.waitForIdle()
        assertEquals(MotionProfile.EXPRESSIVE, observedMotion?.effectiveProfile)
        assertTrue(observedMotion?.isExpressiveActive ?: false)
        assertTrue(observedMotion?.isSpringSettle ?: false)
        assertEquals(DensityProfile.COMPACT, observedDensity?.densityProfile)

        // Enable in-app Reduce Motion: collapses motion to 0ms while keeping Compact density intact
        reduceMotion = true
        composeRule.waitForIdle()
        assertTrue(observedMotion?.isMotionCollapsed ?: false)
        assertEquals(0, observedMotion?.settleDurationMs)
        assertEquals(DensityProfile.COMPACT, observedDensity?.densityProfile)

        // Disable Reduce Motion, enable Battery Saver power suspension: also collapses motion to 0ms
        reduceMotion = false
        effectsState = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            appBatterySaver = true,
            motionProfile = MotionProfile.EXPRESSIVE,
        )
        composeRule.waitForIdle()
        assertTrue(observedMotion?.isMotionCollapsed ?: false)
        assertEquals(0, observedMotion?.settleDurationMs)
        assertEquals(DensityProfile.COMPACT, observedDensity?.densityProfile)
    }

    @Test
    fun themedControlsScalePaddingMonotonicallyPreserveOverridesAndKeep48DpFloor() {
        var activePack by mutableStateOf(LayoutPacks.CYBERPUNK) // COMPACT
        var largeType by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
                largeTypeEnabled = largeType,
            ) {
                Column {
                    ThemedButton(
                        onClick = {},
                        modifier = Modifier.testTag("default_btn"),
                    ) {
                        Spacer(Modifier.width(40.dp))
                        Text("Teleport")
                    }
                    ThemedButton(
                        onClick = {},
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        modifier = Modifier.testTag("override_btn"),
                    ) {
                        Spacer(Modifier.width(60.dp))
                        Text("Teleport")
                    }
                    ThemedDropdownMenuItem(
                        text = { Text("Home") },
                        onClick = {},
                        modifier = Modifier.testTag("menu_item"),
                    )
                    ThemedClickableSurface(
                        onClick = {},
                        modifier = Modifier.testTag("clickable_surface"),
                    ) {
                        Text("Row")
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val compactBtnBounds = composeRule.onNodeWithTag("default_btn").getUnclippedBoundsInRoot()
        val compactOverrideBounds = composeRule.onNodeWithTag("override_btn").getUnclippedBoundsInRoot()
        val compactMenuBounds = composeRule.onNodeWithTag("menu_item").getUnclippedBoundsInRoot()
        val compactSurfaceBounds = composeRule.onNodeWithTag("clickable_surface").getUnclippedBoundsInRoot()

        assertTrue("Compact button height >= 48dp", compactBtnBounds.height >= 48.dp)
        assertTrue("Compact menu item height >= 48dp", compactMenuBounds.height >= 48.dp)
        assertTrue("Compact clickable surface height >= 48dp", compactSurfaceBounds.height >= 48.dp)
        assertTrue("Compact clickable surface width >= 48dp", compactSurfaceBounds.width >= 48.dp)

        // Switch to STANDARD pack
        activePack = LayoutPacks.TERMINAL
        composeRule.waitForIdle()
        val standardBtnBounds = composeRule.onNodeWithTag("default_btn").getUnclippedBoundsInRoot()
        val standardOverrideBounds = composeRule.onNodeWithTag("override_btn").getUnclippedBoundsInRoot()
        assertTrue(
            "Standard default button width (${standardBtnBounds.width}) should exceed compact (${compactBtnBounds.width})",
            standardBtnBounds.width > compactBtnBounds.width,
        )
        assertEquals(
            "Explicit contentPadding override should stay stable across density changes",
            compactOverrideBounds.width,
            standardOverrideBounds.width,
        )

        // Switch to COMFORTABLE pack + Large Type
        activePack = LayoutPacks.M3_EXPRESSIVE
        largeType = true
        composeRule.waitForIdle()
        val comfortableBtnBounds = composeRule.onNodeWithTag("default_btn").getUnclippedBoundsInRoot()
        val comfortableMenuBounds = composeRule.onNodeWithTag("menu_item").getUnclippedBoundsInRoot()
        assertTrue(
            "Comfortable default button width (${comfortableBtnBounds.width}) should exceed standard (${standardBtnBounds.width})",
            comfortableBtnBounds.width > standardBtnBounds.width,
        )
        assertTrue("Comfortable Large Type button height >= 48dp", comfortableBtnBounds.height >= 48.dp)
        assertTrue("Comfortable Large Type menu item height >= 48dp", comfortableMenuBounds.height >= 48.dp)
    }
}
