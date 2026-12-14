package app.linkpoint.viewer.ui.components

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.GridSearchState
import app.linkpoint.core.model.GridSearchTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AsyncUiStateAndViewTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun testAsyncLoadStateAndActionFeedbackVariants() {
        val idle: AsyncLoadState<List<String>> = AsyncLoadState.Idle
        val loading: AsyncLoadState<List<String>> = AsyncLoadState.Loading("Searching…")
        val loaded: AsyncLoadState<List<String>> = AsyncLoadState.Loaded(listOf("Item"))
        val empty: AsyncLoadState<List<String>> = AsyncLoadState.Empty("Nothing here")
        val timedOut: AsyncLoadState<List<String>> = AsyncLoadState.TimedOut("Timed out")
        val error: AsyncLoadState<List<String>> = AsyncLoadState.Error("Failed")

        assertTrue(idle is AsyncLoadState.Idle)
        assertEquals("Searching…", (loading as AsyncLoadState.Loading).label)
        assertEquals(listOf("Item"), (loaded as AsyncLoadState.Loaded).data)
        assertEquals("Nothing here", (empty as AsyncLoadState.Empty).message)
        assertEquals("Timed out", (timedOut as AsyncLoadState.TimedOut).message)
        assertEquals("Failed", (error as AsyncLoadState.Error).message)

        val fbIdle: AsyncActionFeedback = AsyncActionFeedback.Idle
        val fbRunning: AsyncActionFeedback = AsyncActionFeedback.Running("Working…")
        val fbSuccess: AsyncActionFeedback = AsyncActionFeedback.Success("Saved")
        val fbError: AsyncActionFeedback = AsyncActionFeedback.Error("Could not save")

        assertTrue(fbIdle is AsyncActionFeedback.Idle)
        assertEquals("Working…", (fbRunning as AsyncActionFeedback.Running).label)
        assertEquals("Saved", (fbSuccess as AsyncActionFeedback.Success).message)
        assertEquals("Could not save", (fbError as AsyncActionFeedback.Error).message)
    }

    @Test
    fun testResolveGridSearchLoadStateAcrossAllOutcomesAndTabs() {
        val initial = GridSearchState()
        assertEquals(
            AsyncLoadState.Idle,
            resolveGridSearchLoadState(initial, GridSearchTab.PLACES, emptyList<String>()),
        )

        val searchingPeople = GridSearchState(
            tab = GridSearchTab.PEOPLE,
            query = "Alice",
            searching = true,
            hasSearched = true,
        )
        assertEquals(
            AsyncLoadState.Loading(),
            resolveGridSearchLoadState(searchingPeople, GridSearchTab.PEOPLE, emptyList<String>()),
        )
        // Other tabs remain Idle while PEOPLE is searching
        assertEquals(
            AsyncLoadState.Idle,
            resolveGridSearchLoadState(searchingPeople, GridSearchTab.PLACES, emptyList<String>()),
        )

        val timedOutPlaces = GridSearchState(
            tab = GridSearchTab.PLACES,
            query = "Sandbox",
            searching = false,
            hasSearched = true,
            timedOut = true,
        )
        assertEquals(
            AsyncLoadState.TimedOut(),
            resolveGridSearchLoadState(timedOutPlaces, GridSearchTab.PLACES, emptyList<String>()),
        )
        // Non-empty results take precedence over timeout/empty
        assertEquals(
            AsyncLoadState.Loaded(listOf("Sandbox Island")),
            resolveGridSearchLoadState(timedOutPlaces, GridSearchTab.PLACES, listOf("Sandbox Island")),
        )

        val emptyGroups = GridSearchState(
            tab = GridSearchTab.GROUPS,
            query = "NoSuchGroup",
            searching = false,
            hasSearched = true,
            timedOut = false,
        )
        assertEquals(
            AsyncLoadState.Empty(),
            resolveGridSearchLoadState(emptyGroups, GridSearchTab.GROUPS, emptyList<String>()),
        )
    }

    @Test
    fun testResolveInventoryPickerLoadState() {
        assertEquals(
            AsyncLoadState.Loading("Loading…"),
            resolveInventoryPickerLoadState(AsyncLoadState.Loading("Loading…"), emptyList<String>()),
        )
        assertEquals(
            AsyncLoadState.Error("Folder failed"),
            resolveInventoryPickerLoadState(AsyncLoadState.Error("Folder failed"), emptyList<String>()),
        )
        assertEquals(
            AsyncLoadState.TimedOut("Timed out"),
            resolveInventoryPickerLoadState(AsyncLoadState.TimedOut("Timed out"), emptyList<String>()),
        )
        assertEquals(
            AsyncLoadState.Empty(),
            resolveInventoryPickerLoadState(AsyncLoadState.Loaded(Unit), emptyList<String>()),
        )
        assertEquals(
            AsyncLoadState.Loaded(listOf("StandAnim")),
            resolveInventoryPickerLoadState(AsyncLoadState.Loaded(Unit), listOf("StandAnim")),
        )
    }

    @Test
    fun testLinkpointAsyncStateDefaultsAccessibilityAndMessageResolution() {
        assertTrue(LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET >= 48.dp)
        assertEquals(48.dp, LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET)
        assertEquals(LiveRegionMode.Polite, LinkpointAsyncStateDefaults.DEFAULT_LIVE_REGION)

        assertEquals(
            "Primary",
            LinkpointAsyncStateDefaults.resolveMessage(
                primary = "  Primary  ",
                override = "Override",
                fallback = "Fallback",
            ),
        )
        assertEquals(
            "Override",
            LinkpointAsyncStateDefaults.resolveMessage(
                primary = "   ",
                override = "Override",
                fallback = "Fallback",
            ),
        )
        assertEquals(
            "Fallback",
            LinkpointAsyncStateDefaults.resolveMessage(
                primary = null,
                override = "",
                fallback = "Fallback",
            ),
        )
    }

    @Test
    fun testAsyncStateStringsAndSixWorkflowContractAdoption() {
        val stringsXml = resolveAppFile("src/main/res/values/strings.xml").readText()
        val requiredStrings = listOf(
            "async_state_empty_default",
            "async_state_timeout_default",
            "async_state_error_default",
            "grid_search_timed_out",
            "grid_search_failed",
            "profile_picks_load_failed",
            "profile_classifieds_load_failed",
            "profile_notes_load_failed",
            "voice_moderation_mute_all_failed",
            "voice_moderation_unmute_all_failed",
            "voice_call_start_failed",
            "inventory_attach_failed",
            "inventory_takeoff_failed",
            "world_build_studio_copying_contents",
            "world_build_studio_copy_folder_create_failed",
            "world_build_studio_copy_folder_refresh_failed",
            "world_build_studio_copy_wear_failed",
            "world_ao_load_animations_failed",
            "world_ao_load_notecards_failed",
        )
        for (name in requiredStrings) {
            assertTrue("Missing string resource $name in strings.xml", stringsXml.contains("name=\"$name\""))
        }

        val asyncView = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/components/LinkpointAsyncStateView.kt").readText()
        assertTrue(asyncView.contains("linkpointPoliteStatus("))
        assertTrue(asyncView.contains("LinkpointLoadingState("))
        assertTrue(asyncView.contains("ThemedButton("))
        assertTrue(asyncView.contains("LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET"))

        val gridSearch = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/GridSearchScreen.kt").readText()
        assertTrue(gridSearch.contains("resolveGridSearchLoadState("))
        assertTrue(gridSearch.contains("LinkpointAsyncStateContainer("))
        assertTrue(gridSearch.contains("R.string.grid_search_timed_out"))

        val profileExtras = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ProfileExtrasDialog.kt").readText()
        assertTrue(profileExtras.contains("LinkpointAsyncStateContainer("))
        assertTrue(profileExtras.contains("catch (e: CancellationException)"))
        assertFalse("Legacy picksLoaded cache should be removed", profileExtras.contains("picksLoaded"))
        assertFalse("Legacy classifiedsLoaded cache should be removed", profileExtras.contains("classifiedsLoaded"))
        assertFalse("Legacy notesLoaded cache should be removed", profileExtras.contains("notesLoaded"))

        val voiceUi = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/VoiceUi.kt").readText()
        assertTrue(voiceUi.contains("LinkpointInlineStatusBanner("))
        assertTrue(voiceUi.contains("AsyncActionFeedback.Error"))
        assertFalse("VoiceUi should not swallow exceptions with empty catch", voiceUi.contains("catch (_: Exception) {}"))

        val chatScreen = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt").readText()
        assertTrue(chatScreen.contains("LinkpointInlineStatusBanner("))
        assertTrue(chatScreen.contains("R.string.voice_call_start_failed"))

        val inventoryDialogs = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/InventoryDialogs.kt").readText()
        assertTrue(inventoryDialogs.contains("actionFeedback: AsyncActionFeedback"))
        assertTrue(inventoryDialogs.contains("LinkpointInlineStatusBanner("))

        val infoScreens = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt").readText()
        assertTrue(infoScreens.contains("propertiesFeedback"))
        assertTrue(infoScreens.contains("R.string.inventory_attach_failed"))
        assertTrue(infoScreens.contains("R.string.inventory_takeoff_failed"))

        val buildStudio = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/BuildStudioSheet.kt").readText()
        assertTrue(buildStudio.contains("AsyncActionFeedback"))
        assertTrue(buildStudio.contains("LinkpointLoadingState("))
        assertTrue(buildStudio.contains("LinkpointInlineStatusBanner("))

        val worldAo = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldAoDrawer.kt").readText()
        assertTrue(worldAo.contains("resolveInventoryPickerLoadState("))
        assertTrue(worldAo.contains("LinkpointAsyncStateContainer("))
        assertTrue(worldAo.contains("R.string.world_ao_load_animations_failed"))
        assertTrue(worldAo.contains("R.string.world_ao_load_notecards_failed"))
    }
}
