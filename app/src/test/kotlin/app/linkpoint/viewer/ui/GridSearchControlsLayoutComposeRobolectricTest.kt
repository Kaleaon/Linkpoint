package app.linkpoint.viewer.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.DensityProfile
import app.linkpoint.viewer.theme.LayoutPack
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp", application = TestLinkpointApp::class)
class GridSearchControlsLayoutComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun rectsOverlap(a: DpRect, b: DpRect): Boolean {
        val horizontalOverlap = a.left < b.right && b.left < a.right
        val verticalOverlap = a.top < b.bottom && b.top < a.bottom
        return horizontalOverlap && verticalOverlap
    }

    private fun assertStackedLandSalesLayout(
        layoutPack: LayoutPack,
        viewportWidth: Dp = 360.dp,
    ) {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SEARCH, "land_sales")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layoutPack) {
                GridSearchScreen(app.host)
            }
        }
        composeRule.waitForIdle()

        // Enter a non-empty query so the trailing clear button is shown inside grid_search_input.
        val inputNode = composeRule.onNodeWithTag("grid_search_input")
        val _ = inputNode.assertIsDisplayed()
        inputNode.performTextInput("Bay City")
        composeRule.waitForIdle()

        // Activate two Land Sales filters (land type + sort order) so Filters (2) is shown.
        val filterToggleNode = composeRule.onNodeWithTag("grid_search_filter_toggle")
        val _ = filterToggleNode.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("grid_search_filter_land_type_mainland").performClick()
        val _ = composeRule.onNodeWithTag("grid_search_filter_sort_price_asc").performClick()
        val _ = filterToggleNode.performClick()
        composeRule.waitForIdle()

        val clearNode = composeRule.onNodeWithTag("grid_search_clear")
        val submitNode = composeRule.onNodeWithTag("grid_search_submit")

        val _ = inputNode.assertIsDisplayed()
        val _ = clearNode.assertIsDisplayed()
        val _ = submitNode.assertIsDisplayed()
        val _ = filterToggleNode.assertIsDisplayed()

        val _ = submitNode.assertHeightIsAtLeast(48.dp)
        val _ = filterToggleNode.assertHeightIsAtLeast(48.dp)

        val inputBounds = inputNode.getUnclippedBoundsInRoot()
        val submitBounds = submitNode.getUnclippedBoundsInRoot()
        val filterBounds = filterToggleNode.getUnclippedBoundsInRoot()

        assertTrue(
            "Expected grid_search_input width >= 260.dp for ${layoutPack.key} (${layoutPack.densityProfile}), " +
                "actual=${inputBounds.width}",
            inputBounds.width >= 260.dp,
        )
        assertTrue(
            "Expected grid_search_submit to sit below grid_search_input " +
                "(submit.top=${submitBounds.top}, input.bottom=${inputBounds.bottom})",
            submitBounds.top >= inputBounds.bottom - 1.dp,
        )
        assertTrue(
            "Expected grid_search_filter_toggle to sit below grid_search_input " +
                "(filter.top=${filterBounds.top}, input.bottom=${inputBounds.bottom})",
            filterBounds.top >= inputBounds.bottom - 1.dp,
        )
        assertFalse(
            "Expected grid_search_submit and grid_search_filter_toggle not to overlap " +
                "(submit=$submitBounds, filter=$filterBounds)",
            rectsOverlap(submitBounds, filterBounds),
        )
        assertTrue(
            "Expected grid_search_submit right edge within viewport ($viewportWidth), actual=${submitBounds.right}",
            submitBounds.right <= viewportWidth + 1.dp,
        )
        assertTrue(
            "Expected grid_search_filter_toggle right edge within viewport ($viewportWidth), " +
                "actual=${filterBounds.right}",
            filterBounds.right <= viewportWidth + 1.dp,
        )
        assertTrue(
            "Expected grid_search_submit height >= 48.dp, actual=${submitBounds.height}",
            submitBounds.height >= 48.dp,
        )
        assertTrue(
            "Expected grid_search_filter_toggle height >= 48.dp, actual=${filterBounds.height}",
            filterBounds.height >= 48.dp,
        )
    }

    @Test
    fun shouldStackGridSearchControlsFollowsWidthAndFontScaleThresholds() {
        assertFalse(shouldStackGridSearchControls(measuredWidthDp = null, fontScale = 1.0f, supportsAdvancedFilters = false))
        assertTrue(shouldStackGridSearchControls(measuredWidthDp = null, fontScale = 1.3f, supportsAdvancedFilters = false))
        assertTrue(shouldStackGridSearchControls(measuredWidthDp = 419.dp, fontScale = 1.0f, supportsAdvancedFilters = false))
        assertFalse(shouldStackGridSearchControls(measuredWidthDp = 420.dp, fontScale = 1.0f, supportsAdvancedFilters = false))
        assertTrue(shouldStackGridSearchControls(measuredWidthDp = 479.dp, fontScale = 1.0f, supportsAdvancedFilters = true))
        assertFalse(shouldStackGridSearchControls(measuredWidthDp = 480.dp, fontScale = 1.0f, supportsAdvancedFilters = true))
        assertTrue(shouldStackGridSearchControls(measuredWidthDp = 600.dp, fontScale = 1.3f, supportsAdvancedFilters = false))
    }

    @Test
    fun narrow360dpCompactDensityStacksLandSalesControlsWithFullWidthInput() {
        val compactPack = LayoutPacks.ALL.first { it.densityProfile == DensityProfile.COMPACT }
        assertStackedLandSalesLayout(layoutPack = compactPack)
    }

    @Test
    fun narrow360dpStandardDensityStacksLandSalesControlsWithFullWidthInput() {
        val standardPack = LayoutPacks.ALL.first { it.densityProfile == DensityProfile.STANDARD }
        assertStackedLandSalesLayout(layoutPack = standardPack)
    }

    @Test
    fun narrow360dpComfortableDensityStacksLandSalesControlsWithFullWidthInput() {
        val comfortablePack = LayoutPacks.ALL.first { it.densityProfile == DensityProfile.COMFORTABLE }
        assertStackedLandSalesLayout(layoutPack = comfortablePack)
    }

    @Test
    @Config(qualifiers = "fr-w360dp-h800dp")
    fun narrow360dpFrenchComfortableDensityStacksLandSalesControlsWithoutClipping() {
        val comfortablePack = LayoutPacks.ALL.first { it.densityProfile == DensityProfile.COMFORTABLE }
        assertStackedLandSalesLayout(layoutPack = comfortablePack)
    }

    @Test
    fun narrow360dpLcarsSpinePackRendersWithoutIntrinsicMeasurementException() {
        assertStackedLandSalesLayout(layoutPack = LayoutPacks.LCARS)
    }

    @Test
    @Config(qualifiers = "w600dp-h900dp")
    fun wide600dpViewportKeepsInputAndSubmitOnSingleHorizontalRow() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SEARCH, "land_sales")

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.0f)) {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                    GridSearchScreen(app.host)
                }
            }
        }
        composeRule.waitForIdle()

        val inputBounds = composeRule.onNodeWithTag("grid_search_input").getUnclippedBoundsInRoot()
        val submitBounds = composeRule.onNodeWithTag("grid_search_submit").getUnclippedBoundsInRoot()
        val filterBounds = composeRule.onNodeWithTag("grid_search_filter_toggle").getUnclippedBoundsInRoot()

        assertTrue(
            "Expected grid_search_submit to sit to the right of grid_search_input on 600dp viewport " +
                "(input=$inputBounds, submit=$submitBounds)",
            submitBounds.left >= inputBounds.right - 1.dp,
        )
        assertTrue(
            "Expected grid_search_input and grid_search_submit to share the same horizontal row " +
                "(input=$inputBounds, submit=$submitBounds)",
            submitBounds.top < inputBounds.bottom && inputBounds.top < submitBounds.bottom,
        )
        assertTrue(
            "Expected grid_search_filter_toggle to sit to the right of grid_search_submit on 600dp viewport " +
                "(submit=$submitBounds, filter=$filterBounds)",
            filterBounds.left >= submitBounds.right - 1.dp,
        )
    }

    @Test
    @Config(qualifiers = "w600dp-h900dp")
    fun wide600dpViewportStacksControlsWhenFontScaleIsAtLeast130Percent() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SEARCH, "places")

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.3f)) {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                    GridSearchScreen(app.host)
                }
            }
        }
        composeRule.waitForIdle()

        val inputBounds = composeRule.onNodeWithTag("grid_search_input").getUnclippedBoundsInRoot()
        val submitBounds = composeRule.onNodeWithTag("grid_search_submit").getUnclippedBoundsInRoot()

        assertTrue(
            "Expected grid_search_submit to sit below grid_search_input at 1.3f font scale " +
                "(input=$inputBounds, submit=$submitBounds)",
            submitBounds.top >= inputBounds.bottom - 1.dp,
        )
    }
}
