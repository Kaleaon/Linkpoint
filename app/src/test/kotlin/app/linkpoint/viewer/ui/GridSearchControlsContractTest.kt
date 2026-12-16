package app.linkpoint.viewer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GridSearchControlsContractTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun gridSearchScreenWiresKeyboardSubmitClearFiltersPaginationAndZeroResults() {
        val src = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/GridSearchScreen.kt").readText()

        // Keyboard Search IME submit and trailing Clear button
        assertTrue("Search input must configure ImeAction.Search", src.contains("ImeAction.Search"))
        assertTrue("Search input must wire KeyboardActions onSearch", src.contains("KeyboardActions("))
        assertTrue("Search input must expose trailing Clear button", src.contains("grid_search_clear"))
        assertTrue("Clear action must invoke clearGridSearch", src.contains("host.session.clearGridSearch()"))

        // Inline filter row with G, M, A maturity chips, Category chip, and Region chip
        assertTrue("Filter row must be rendered with testTag", src.contains("grid_search_filter_row"))
        assertTrue("People tab must omit unsupported directory filters", src.contains("if (tab != GridSearchTab.PEOPLE)"))
        assertTrue("General maturity chip must be wired", src.contains("grid_search_maturity_g"))
        assertTrue("Moderate maturity chip must be wired", src.contains("grid_search_maturity_m"))
        assertTrue("Adult maturity chip must be wired", src.contains("grid_search_maturity_a"))
        assertTrue("Category selector chip must be wired for Places, Events, and Classifieds", src.contains("grid_search_category_chip"))
        assertTrue("Category selector dropdown must support Events", src.contains("GridSearchCategories.EVENTS"))
        assertTrue("Region filter chip must be wired for Places", src.contains("grid_search_region_chip"))
        assertTrue("Region filter dialog must guard world text input focus", src.contains("grid_search_region_input"))

        // Advanced filter drawer restricted to Land Sales with explicit Apply/Reset actions and no duplicate quick filters
        assertTrue(
            "Advanced filter toggle/drawer must be restricted to Land Sales",
            src.contains("val supportsAdvancedFilters = tab == GridSearchTab.LAND_SALES"),
        )
        assertTrue("Land Sales drawer must expose Apply Filters button", src.contains("grid_search_filter_apply"))
        assertTrue("Land Sales drawer must expose Reset button", src.contains("grid_search_filter_reset"))
        assertFalse(
            "Filter drawer must not duplicate Maturity chips",
            src.contains("grid_search_filter_maturity_"),
        )
        assertFalse(
            "Filter drawer must not duplicate CategoryChipStrip",
            src.contains("CategoryChipStrip"),
        )

        // Single async loading surface and stationary per-item inspection / group-join spinners
        assertFalse(
            "GridSearchScreen must not stack top-level SkeletonCardList above LinkpointAsyncStateContainer",
            src.contains("SkeletonCardList"),
        )
        assertTrue(
            "Item inspections must track active item ID for inline loading feedback",
            src.contains("inspectingItemId"),
        )
        assertTrue(
            "SearchResultCard must render inline loading state",
            src.contains("grid_search_result_loading"),
        )
        assertTrue(
            "Inline spinners must use CrystalLoader",
            src.contains("CrystalLoader("),
        )
        assertFalse(
            "GridSearchScreen must not use raw CircularProgressIndicator",
            src.contains("CircularProgressIndicator"),
        )

        // Pagination footer bar
        assertTrue("Pagination bar must be rendered", src.contains("grid_search_pagination_bar"))
        assertTrue("Previous page button must be rendered", src.contains("grid_search_prev_page"))
        assertTrue("Page number indicator must be rendered", src.contains("grid_search_page_label"))
        assertTrue("Next page button must be rendered", src.contains("grid_search_next_page"))

        // Tab-specific zero-result states with Clear action
        assertTrue("Places zero-result message must be rendered", src.contains("commerce_grid_search_no_places"))
        assertTrue("Events zero-result message must be rendered", src.contains("commerce_grid_search_no_events"))
        assertTrue("Groups zero-result message must be rendered", src.contains("commerce_grid_search_no_groups"))
        assertTrue("People zero-result message must be rendered", src.contains("commerce_grid_search_no_people"))
        assertTrue("Classifieds zero-result message must be rendered", src.contains("commerce_grid_search_no_classifieds"))
        assertTrue("Zero-result view must provide Clear action button", src.contains("grid_search_empty_clear"))

        // Accessibility: no sub-48dp buttons
        assertFalse("GridSearchScreen must not use 40dp buttons", src.contains("minHeight = 40.dp"))
    }
}
