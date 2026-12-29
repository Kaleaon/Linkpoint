package app.linkpoint.viewer.ui

import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.TeleportHistoryState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xhdpi", application = TestLinkpointApp::class)
class PlacesDrawerChromeAndSlurlValidationComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    /**
     * Drain any grid-cache switch a previous test left in flight on the shared
     * host before seeding history: the switch's `reloadGridScopedPrefs` would
     * otherwise overwrite `recentTeleportLocations` after this test sets it.
     * Its teardown is posted to Main (`withStreamingCacheResetLocked`), so
     * pump Robolectric's paused main looper while waiting on the tracked jobs.
     */
    private fun awaitGridCacheIdle(host: ViewerHost) {
        val idle = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.awaitGridCacheIdle()
            idle.complete(Unit)
        }
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            idle.isCompleted
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<T>).value = value
    }

    @Test
    fun favoritesSwitchIsScopedToFavoritesTabAndDuplicateSaveHereButtonsAreRemoved() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(host.session, "_region", RegionInfo(name = "Ahern", access = 13, handle = 1L))
        host.openPlacesDrawer(PlacesTab.FAVORITES)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    val open by host.placesDrawerOpen.collectAsState()
                    if (open) {
                        PlacesDrawer(
                            host = host,
                            onDismiss = host::closePlacesDrawer,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Single header Save Here action exists; duplicate tab buttons do not exist.
        val _ = composeRule.onNodeWithTag("places_create_landmark_here")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("places_favorites_save_here_button").assertDoesNotExist()
        composeRule.onNodeWithTag("places_landmarks_save_here_button").assertDoesNotExist()

        // Favorites tab shows the Favorites bar switch.
        val _ = composeRule.onNodeWithTag("places_favorites_bar_switch").assertIsDisplayed()

        // Switching to Landmarks hides the Favorites bar switch and shows full-width filter without duplicate Save Here.
        val _ = composeRule.onNodeWithTag("places_tab_strip")
            .performScrollToNode(hasTestTag("places_tab_landmarks"))
        val _ = composeRule.onNodeWithTag("places_tab_landmarks")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("places_favorites_bar_switch").assertDoesNotExist()
        composeRule.onNodeWithTag("places_landmarks_save_here_button").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("places_landmarks_filter").assertIsDisplayed()

        // Switching to History hides the Favorites bar switch.
        val _ = composeRule.onNodeWithTag("places_tab_strip")
            .performScrollToNode(hasTestTag("places_tab_history"))
        val _ = composeRule.onNodeWithTag("places_tab_history")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("places_favorites_bar_switch").assertDoesNotExist()

        // Switching to Destinations hides the Favorites bar switch.
        val _ = composeRule.onNodeWithTag("places_tab_strip")
            .performScrollToNode(hasTestTag("places_tab_destinations"))
        val _ = composeRule.onNodeWithTag("places_tab_destinations")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("places_favorites_bar_switch").assertDoesNotExist()
    }

    @Test
    fun allFourTabLabelsRenderWithoutEllipsisClippingAt360dpWidth() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.openPlacesDrawer(PlacesTab.FAVORITES)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    PlacesDrawer(
                        host = host,
                        onDismiss = host::closePlacesDrawer,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val expectedTabs = listOf(
            "places_tab_favorites" to app.getString(R.string.world_places_tab_favorites),
            "places_tab_landmarks" to app.getString(R.string.world_places_tab_landmarks),
            "places_tab_history" to app.getString(R.string.world_places_tab_history),
            "places_tab_destinations" to app.getString(R.string.world_places_tab_destinations),
        )
        for ((tag, label) in expectedTabs) {
            val _ = composeRule.onNodeWithTag("places_tab_strip")
                .performScrollToNode(hasTestTag(tag))
            composeRule.waitForIdle()
            val chipNode = composeRule.onNodeWithTag(tag)
            val _ = chipNode.assertIsDisplayed().assertHeightIsAtLeast(48.dp)

            val layouts = mutableListOf<TextLayoutResult>()
            val _ = composeRule.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
                    val _ = action(layouts)
                }
            assertTrue("Expected text layout result for tab '$label'", layouts.isNotEmpty())
            val layout = layouts.first()
            assertFalse(
                "Tab label '$label' must not ellipsize at 360dp viewport width " +
                    "(size=${layout.size}, lineRight=${layout.getLineRight(0)}, " +
                    "isLineEllipsized=${layout.isLineEllipsized(0)}, lineCount=${layout.lineCount})",
                layout.isLineEllipsized(0) || layout.getLineRight(0) > layout.size.width.toFloat(),
            )
        }
    }

    @Test
    fun compactInlineBackForwardButtonsRenderWithoutSeparateRowWhenHistoryAvailable() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(
            host.session,
            "_teleportHistory",
            TeleportHistoryState(
                backStack = listOf(
                    TeleportHistoryEntry("Ahern", 1L, 128f, 128f, 30f, 1000L),
                ),
                forwardStack = listOf(
                    TeleportHistoryEntry("Morris", 2L, 128f, 128f, 30f, 2000L),
                ),
            ),
        )
        host.openPlacesDrawer(PlacesTab.FAVORITES)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    PlacesDrawer(
                        host = host,
                        onDismiss = host::closePlacesDrawer,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("places_tp_back_forward_row").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("places_tp_back_button")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("places_tp_forward_button")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun invalidSlurlShowsInlineErrorKeepsDrawerOpenAndClearsOnEdit() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        host.openPlacesDrawer(PlacesTab.FAVORITES)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    val open by host.placesDrawerOpen.collectAsState()
                    if (open) {
                        PlacesDrawer(
                            host = host,
                            onDismiss = host::closePlacesDrawer,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val expectedError = app.getString(R.string.world_places_invalid_slurl)

        for (invalidInput in listOf("///", "https://example.com")) {
            composeRule.onNodeWithTag("places_slurl_input").performTextClearance()
            composeRule.onNodeWithTag("places_slurl_input").performTextInput(invalidInput)
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("places_slurl_go_button")
                .assertIsEnabled()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            assertTrue(
                "Drawer must remain open for invalid input '$invalidInput'",
                host.placesDrawerOpen.value,
            )
            val _ = composeRule.onNodeWithText(expectedError).assertIsDisplayed()
            val errorSemantic = composeRule.onNodeWithTag("places_slurl_input")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error)
            assertEquals(expectedError, errorSemantic)

            // Editing the input immediately clears the error state.
            composeRule.onNodeWithTag("places_slurl_input").performTextInput("a")
            composeRule.waitForIdle()
            composeRule.onNodeWithText(expectedError).assertDoesNotExist()
            val clearedSemantic = composeRule.onNodeWithTag("places_slurl_input")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error)
            assertNull(clearedSemantic)
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w780dp-h360dp-xhdpi", application = TestLinkpointApp::class)
    fun landscapeHistoryListAndRowsRenderWithPositiveHeightAndScrollToClearButton() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val now = System.currentTimeMillis()
        val todayEntry = TeleportHistoryEntry(
            regionName = "Ahern",
            regionHandle = 1L,
            x = 128f,
            y = 128f,
            z = 30f,
            timestampMs = now,
        )
        val earlierEntry = TeleportHistoryEntry(
            regionName = "Morris",
            regionHandle = 2L,
            x = 64f,
            y = 64f,
            z = 30f,
            timestampMs = now - 5L * 86_400_000L,
        )
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(
            host.session,
            "_teleportHistory",
            TeleportHistoryState(
                backStack = listOf(todayEntry),
                forwardStack = listOf(earlierEntry),
            ),
        )
        host.recentTeleportLocations.value = listOf(todayEntry, earlierEntry)
        host.openPlacesDrawer(PlacesTab.HISTORY)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    PlacesDrawer(
                        host = host,
                        onDismiss = host::closePlacesDrawer,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Compact landscape chrome keeps 48dp minimum touch targets intact.
        val _ = composeRule.onNodeWithTag("places_tp_back_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("places_tp_forward_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("places_slurl_go_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("places_tab_strip")
            .performScrollToNode(hasTestTag("places_tab_history"))
        val _ = composeRule.onNodeWithTag("places_tab_history")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val tabStripBounds = composeRule.onNodeWithTag("places_tab_strip")
            .fetchSemanticsNode()
            .boundsInRoot
        val listNode = composeRule.onNodeWithTag("places_history_list").assertIsDisplayed()
        val listBounds = listNode.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected places_history_list to have positive height on 360dp landscape, got ${listBounds.height}",
            listBounds.height > 0f,
        )
        assertTrue(
            "Expected places_history_list (top=${listBounds.top}) not to overlap places_tab_strip (bottom=${tabStripBounds.bottom})",
            listBounds.top >= tabStripBounds.bottom - 1f,
        )

        val searchBounds = composeRule.onNodeWithTag("places_history_search")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Expected places_history_search to have positive height, got ${searchBounds.height}",
            searchBounds.height > 0f,
        )

        val _ = composeRule.onNodeWithTag("places_history_list")
            .performScrollToNode(hasTestTag("places_history_section_today"))
        composeRule.waitForIdle()
        val sectionBounds = composeRule.onNodeWithTag("places_history_section_today")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Expected today section header to have positive height, got ${sectionBounds.height}",
            sectionBounds.height > 0f,
        )

        val todayRowTag = "places_history_copy_slurl_${todayEntry.regionName}_${todayEntry.timestampMs}"
        val _ = composeRule.onNodeWithTag("places_history_list")
            .performScrollToNode(hasTestTag(todayRowTag))
        composeRule.waitForIdle()
        val rowBounds = composeRule.onNodeWithTag(todayRowTag)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Expected history row control to have positive height, got ${rowBounds.height}",
            rowBounds.height > 0f,
        )

        val _ = composeRule.onNodeWithTag("places_history_list")
            .performScrollToNode(hasTestTag("places_clear_history"))
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("places_clear_history")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w780dp-h360dp-xhdpi", application = TestLinkpointApp::class)
    fun landscapeHistorySearchFiltersWithoutCollapsingOrLosingFocus() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val now = System.currentTimeMillis()
        val todayEntry = TeleportHistoryEntry(
            regionName = "Ahern",
            regionHandle = 1L,
            x = 128f,
            y = 128f,
            z = 30f,
            timestampMs = now,
        )
        val earlierEntry = TeleportHistoryEntry(
            regionName = "Morris",
            regionHandle = 2L,
            x = 64f,
            y = 64f,
            z = 30f,
            timestampMs = now - 5L * 86_400_000L,
        )
        awaitGridCacheIdle(host)
        // Disconnected state also displays SimulatorReconnectingBanner above the list.
        setSessionFlow(host.session, "_state", ConnectionState.DISCONNECTED)
        host.recentTeleportLocations.value = listOf(todayEntry, earlierEntry)
        host.openPlacesDrawer(PlacesTab.HISTORY)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    PlacesDrawer(
                        host = host,
                        onDismiss = host::closePlacesDrawer,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("places_reconnecting_banner").assertIsDisplayed()
        val tabStripBounds = composeRule.onNodeWithTag("places_tab_strip")
            .fetchSemanticsNode()
            .boundsInRoot
        val initialListBounds = composeRule.onNodeWithTag("places_history_list")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Expected places_history_list to remain visible with reconnecting banner on 360dp landscape, got height=${initialListBounds.height}",
            initialListBounds.height > 0f,
        )
        assertTrue(
            "Expected places_history_list (top=${initialListBounds.top}) not to overlap places_tab_strip (bottom=${tabStripBounds.bottom})",
            initialListBounds.top >= tabStripBounds.bottom - 1f,
        )

        // Filtering to a matching region keeps the list open and shows only the matching section.
        composeRule.onNodeWithTag("places_history_search").performTextInput("Morris")
        composeRule.waitForIdle()
        val filteredListBounds = composeRule.onNodeWithTag("places_history_list")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Expected places_history_list to keep positive height after filtering, got ${filteredListBounds.height}",
            filteredListBounds.height > 0f,
        )
        composeRule.onNodeWithTag("places_history_section_today").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("places_history_list")
            .performScrollToNode(hasTestTag("places_history_section_earlier"))
        val _ = composeRule.onNodeWithTag("places_history_section_earlier").assertIsDisplayed()

        // Filtering to zero matches keeps places_history_search mounted above the empty filter state.
        val _ = composeRule.onNodeWithTag("places_history_list")
            .performScrollToNode(hasTestTag("places_history_search"))
        composeRule.onNodeWithTag("places_history_search").performTextClearance()
        composeRule.onNodeWithTag("places_history_search").performTextInput("NoSuchRegionXYZ")
        composeRule.waitForIdle()

        val emptyFilterListBounds = composeRule.onNodeWithTag("places_history_list")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Expected places_history_list to keep positive height on empty filter state, got ${emptyFilterListBounds.height}",
            emptyFilterListBounds.height > 0f,
        )
        val _ = composeRule.onNodeWithTag("places_history_search").assertIsDisplayed()
        composeRule.onNodeWithTag("places_history_section_today").assertDoesNotExist()
        composeRule.onNodeWithTag("places_history_section_earlier").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("places_history_list")
            .performScrollToNode(hasTestTag("places_history_empty_state"))
        val emptyFilterMsg = app.getString(R.string.world_places_history_empty_filter)
        // The empty-filter item sits below the search field in the history
        // LazyColumn; at 360dp landscape height it is below the fold and not
        // composed until scrolled to (same reason the Earlier section above
        // needs performScrollToNode). The LinkpointStateBlock item (icon +
        // message + clear-search action) is taller than the landscape list
        // viewport, so scrollToNode only aligns the item top and can leave
        // the message itself below the fold; performScrollTo on the message
        // node scrolls the list until the message bounds are visible.
        val _ = composeRule.onNodeWithText(emptyFilterMsg)
            .performScrollTo()
            .assertIsDisplayed()
    }
}
