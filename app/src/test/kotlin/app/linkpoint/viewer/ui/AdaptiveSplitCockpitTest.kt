package app.linkpoint.viewer.ui

import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AdaptiveSplitCockpitTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun splitCockpitPaneIncludesAllCorePanesInTaskOrder() {
        assertEquals(
            listOf(
                SplitCockpitPane.CHAT,
                SplitCockpitPane.PEOPLE,
                SplitCockpitPane.INVENTORY,
                SplitCockpitPane.MAP,
                SplitCockpitPane.SEARCH,
                SplitCockpitPane.OUTFITS,
                SplitCockpitPane.VOICE,
                SplitCockpitPane.OBJECTS,
                SplitCockpitPane.PARCEL,
                SplitCockpitPane.SOUND,
            ),
            SplitCockpitPane.entries,
        )
        assertEquals(
            listOf(
                R.string.tab_chat,
                R.string.tab_people,
                R.string.tab_inventory,
                R.string.tab_map,
                R.string.shell_split_cockpit_pane_search,
                R.string.tab_outfits,
                R.string.shell_split_cockpit_pane_voice,
                R.string.tab_objects,
                R.string.tab_parcel,
                R.string.shell_split_cockpit_pane_sound,
            ),
            SplitCockpitPane.entries.map { it.labelRes },
        )
        assertEquals(
            listOf(
                "split_pane_tab_chat",
                "split_pane_tab_people",
                "split_pane_tab_inventory",
                "split_pane_tab_map",
                "split_pane_tab_search",
                "split_pane_tab_outfits",
                "split_pane_tab_voice",
                "split_pane_tab_objects",
                "split_pane_tab_parcel",
                "split_pane_tab_sound",
            ),
            SplitCockpitPane.entries.map { "split_pane_tab_${it.name.lowercase()}" },
        )
    }

    @Test
    fun splitCockpitEligibilityAndWeightsFollowFoldableAndTabletBreakpoints() {
        assertFalse(isSplitCockpitEligible(679.dp))
        assertFalse(isSplitCockpitEligible(839.dp))
        assertTrue(isSplitCockpitEligible(840.dp))
        assertTrue(isSplitCockpitEligible(900.dp))
        assertTrue(isSplitCockpitEligible(959.dp))
        assertTrue(isSplitCockpitEligible(960.dp))
        assertTrue(isSplitCockpitEligible(1280.dp))

        assertEquals(0.60f to 0.40f, splitCockpitWeights(840.dp))
        assertEquals(0.60f to 0.40f, splitCockpitWeights(900.dp))
        assertEquals(0.60f to 0.40f, splitCockpitWeights(959.dp))
        assertEquals(0.64f to 0.36f, splitCockpitWeights(960.dp))
        assertEquals(0.64f to 0.36f, splitCockpitWeights(1280.dp))
    }

    @Test
    fun splitCockpitPaneSubViewMappingCoversAllEightSubViewBackedPanes() {
        assertEquals(ScreenSubViewRegistry.SCREEN_CHAT, resolveSplitCockpitSubViewKey(SplitCockpitPane.CHAT))
        assertEquals(ScreenSubViewRegistry.SCREEN_PEOPLE, resolveSplitCockpitSubViewKey(SplitCockpitPane.PEOPLE))
        assertEquals(
            ScreenSubViewRegistry.SCREEN_RADAR,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.PEOPLE, PeopleHubTab.NEARBY.name),
        )
        assertEquals(
            ScreenSubViewRegistry.SCREEN_GROUPS,
            resolveSplitCockpitSubViewKey(SplitCockpitPane.PEOPLE, PeopleHubTab.GROUPS.name),
        )
        assertNull(resolveSplitCockpitSubViewKey(SplitCockpitPane.PEOPLE, PeopleHubTab.CONTACTS.name))
        assertEquals(ScreenSubViewRegistry.SCREEN_INVENTORY, resolveSplitCockpitSubViewKey(SplitCockpitPane.INVENTORY))
        assertEquals(ScreenSubViewRegistry.SCREEN_MAP, resolveSplitCockpitSubViewKey(SplitCockpitPane.MAP))
        assertEquals(ScreenSubViewRegistry.SCREEN_SEARCH, resolveSplitCockpitSubViewKey(SplitCockpitPane.SEARCH))
        assertEquals(ScreenSubViewRegistry.SCREEN_OUTFITS, resolveSplitCockpitSubViewKey(SplitCockpitPane.OUTFITS))
        assertEquals(ScreenSubViewRegistry.SCREEN_OBJECTS, resolveSplitCockpitSubViewKey(SplitCockpitPane.OBJECTS))
        assertEquals(ScreenSubViewRegistry.SCREEN_PARCEL, resolveSplitCockpitSubViewKey(SplitCockpitPane.PARCEL))
        assertNull(resolveSplitCockpitSubViewKey(SplitCockpitPane.VOICE))
        assertNull(resolveSplitCockpitSubViewKey(SplitCockpitPane.SOUND))
    }

    @Test
    fun wideRailRoutingUpdatesDockedPaneInPlaceWhileWorldSplitCockpitIsOpen() {
        val dockableCases = listOf(
            NavDestination.CHAT to SplitCockpitPane.CHAT,
            NavDestination.FRIENDS to SplitCockpitPane.PEOPLE,
            NavDestination.INVENTORY to SplitCockpitPane.INVENTORY,
            NavDestination.MAP to SplitCockpitPane.MAP,
            NavDestination.OUTFITS to SplitCockpitPane.OUTFITS,
            NavDestination.OBJECTS to SplitCockpitPane.OBJECTS,
            NavDestination.PARCEL to SplitCockpitPane.PARCEL,
        )
        for ((dest, expectedPane) in dockableCases) {
            val result = resolveShellDestinationSelection(
                tapped = dest,
                currentDestination = NavDestination.WORLD,
                currentSplitPane = SplitCockpitPane.CHAT,
                isSplitCockpitOpen = true,
            )
            assertEquals(NavDestination.WORLD, result.destination)
            assertEquals(expectedPane, result.splitPaneTab)
            assertEquals(dest, expectedPane.toDockedNavDestination())
        }

        // Non-dockable destinations still navigate full-screen even when split cockpit is open.
        for (nonDockable in listOf(NavDestination.RADAR, NavDestination.TRANSACTIONS, NavDestination.MUTE_LIST, NavDestination.MORE)) {
            val result = resolveShellDestinationSelection(
                tapped = nonDockable,
                currentDestination = NavDestination.WORLD,
                currentSplitPane = SplitCockpitPane.CHAT,
                isSplitCockpitOpen = true,
            )
            assertEquals(nonDockable, result.destination)
            assertEquals(SplitCockpitPane.CHAT, result.splitPaneTab)
        }

        // When split cockpit is closed or not on WORLD, rail taps navigate normally.
        val closedResult = resolveShellDestinationSelection(
            tapped = NavDestination.OUTFITS,
            currentDestination = NavDestination.WORLD,
            currentSplitPane = SplitCockpitPane.CHAT,
            isSplitCockpitOpen = false,
        )
        assertEquals(NavDestination.OUTFITS, closedResult.destination)
        assertEquals(SplitCockpitPane.CHAT, closedResult.splitPaneTab)
    }

    @Test
    fun cockpitOnlyToolsExposeSearchVoiceAndSound() {
        assertEquals(
            listOf(SplitCockpitPane.SEARCH, SplitCockpitPane.VOICE, SplitCockpitPane.SOUND),
            COCKPIT_ONLY_TOOLS,
        )
        assertEquals("GRID_SEARCH", SplitCockpitPane.SEARCH.toMoreSubscreenKey())
        assertEquals("SOUND", SplitCockpitPane.SOUND.toMoreSubscreenKey())
        assertNull(SplitCockpitPane.VOICE.toMoreSubscreenKey())
    }

    @Test
    fun chatTriggerRoutingStaysDockedOnlyOnWorldTabWithLargeScreen() {
        assertTrue(shouldRouteChatTriggerToDockedCockpit(NavDestination.WORLD, splitCockpitAvailable = true))
        assertFalse(shouldRouteChatTriggerToDockedCockpit(NavDestination.WORLD, splitCockpitAvailable = false))
        for (otherDest in NavDestination.entries.filter { it != NavDestination.WORLD }) {
            assertFalse(
                "Non-world destination $otherDest should route IM/group triggers to full-screen NavDestination.CHAT",
                shouldRouteChatTriggerToDockedCockpit(otherDest, splitCockpitAvailable = true),
            )
            assertFalse(
                "Non-world destination $otherDest on narrow screen should route IM/group triggers to NavDestination.CHAT",
                shouldRouteChatTriggerToDockedCockpit(otherDest, splitCockpitAvailable = false),
            )
        }
    }

    @Test
    fun splitCockpitPaneBadgeCountMapsChatAndPeopleTabs() {
        val badges = mapOf(NavDestination.CHAT to 3, NavDestination.FRIENDS to 1)
        assertEquals(3, SplitCockpitPane.CHAT.badgeCount(badges))
        assertEquals(1, SplitCockpitPane.PEOPLE.badgeCount(badges))
        assertEquals(0, SplitCockpitPane.SEARCH.badgeCount(badges))
        assertEquals(0, SplitCockpitPane.OBJECTS.badgeCount(badges))
        assertEquals(0, SplitCockpitPane.CHAT.badgeCount(emptyMap()))
    }

    @Test
    fun adaptiveSplitCockpitRendersAllCorePanesWithThemedToolPanelAndSubViewBarHost() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/AdaptiveSplitCockpit.kt")

        assertTrue(src.contains("ThemedToolPanel("))
        assertTrue(src.contains("SubViewBarHost("))
        assertTrue(src.contains("hideOnLcars = false"))
        assertTrue(src.contains("split_cockpit_tools_menu_trigger"))
        assertTrue(src.contains("split_cockpit_tools_menu"))
        assertTrue(src.contains("split_cockpit_expand_fullscreen"))
        assertTrue(src.contains("split_cockpit_collapse"))
        assertTrue(src.contains("COCKPIT_ONLY_TOOLS"))
        assertTrue(src.contains("split_pane_tab_\${pane.name.lowercase()}"))
        assertTrue(src.contains("SplitCockpitPane.CHAT -> ChatScreen(host)"))
        assertTrue(src.contains("SplitCockpitPane.PEOPLE -> PeopleHubScreen(host)"))
        assertTrue(src.contains("SplitCockpitPane.INVENTORY -> InventoryScreen(host)"))
        assertTrue(src.contains("SplitCockpitPane.MAP -> MapScreen(host)"))
        assertTrue(src.contains("SplitCockpitPane.SEARCH -> GridSearchScreen(host)"))
        assertTrue(src.contains("SplitCockpitPane.OUTFITS -> OutfitsAppearanceScreen(host)"))
        assertTrue(src.contains("SplitCockpitPane.VOICE -> Box(Modifier.fillMaxSize().padding(10.dp)) { VoiceControlsSheet(host = host) }"))
        assertTrue(src.contains("SplitCockpitPane.OBJECTS -> Box(Modifier.fillMaxSize().padding(10.dp)) { AreaSearchPanel(host = host) }"))
        assertTrue(src.contains("SplitCockpitPane.PARCEL -> ParcelAdminScreen(host)"))
        assertTrue(src.contains("SplitCockpitPane.SOUND -> SoundScreen(host)"))
    }

    @Test
    fun rootKeepsImAndGroupTriggersDockedInWorldAndPassesDockedStateThroughWorldViewport() {
        val rootSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")

        val imEffect = rootSrc.substringAfter("LaunchedEffect(imTarget)").substringBefore("val groupTarget")
        assertTrue(imEffect.contains("shouldRouteChatTriggerToDockedCockpit(destination, splitCockpitAvailable)"))
        assertTrue(imEffect.contains("resolveDeepLinkNavigation("))
        assertTrue(imEffect.contains("splitCockpitEnabled = true"))
        assertTrue(imEffect.contains("SplitCockpitPane.CHAT"))
        assertTrue(imEffect.contains("destination = nav.destination"))

        val groupEffect = rootSrc.substringAfter("LaunchedEffect(groupTarget)").substringBefore("val debugTab")
        assertTrue(groupEffect.contains("shouldRouteChatTriggerToDockedCockpit(destination, splitCockpitAvailable)"))
        assertTrue(groupEffect.contains("resolveDeepLinkNavigation("))
        assertTrue(groupEffect.contains("splitCockpitEnabled = true"))
        assertTrue(groupEffect.contains("SplitCockpitPane.CHAT"))
        assertTrue(groupEffect.contains("destination = nav.destination"))

        val viewportBlock = rootSrc.substringAfter("val worldViewport =").substringBefore("val activeContent =")
        assertTrue(viewportBlock.contains("movableContentOf"))
        assertTrue(viewportBlock.contains("isSplitCockpitDocked = isSplitCockpitDocked"))
        assertTrue(viewportBlock.contains("onOpenDockedPane ="))
        assertTrue(viewportBlock.contains("splitPaneTab = pane"))

        assertTrue(rootSrc.contains("internal fun SubViewBarHost("))
        assertTrue(rootSrc.contains("isSplitCockpitEligible(currentWindowWidthDp)"))
        assertTrue(rootSrc.contains("splitCockpitWeights(currentWindowWidthDp)"))
        assertTrue(rootSrc.contains("resolveShellDestinationSelection("))
        assertTrue(rootSrc.contains("dockedDestination ="))
    }

    @Test
    fun worldScreenRedirectsSearchAndVoiceToDockedCockpitAndClearsFloatingToolsWhenDocked() {
        val worldSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        assertTrue(worldSrc.contains("isSplitCockpitDocked: Boolean = false"))
        assertTrue(worldSrc.contains("onOpenDockedPane: ((SplitCockpitPane) -> Unit)? = null"))
        assertTrue(worldSrc.contains("LaunchedEffect(isSplitCockpitDocked)"))
        assertTrue(
            worldSrc.contains("isSplitCockpitDocked && activeTool == ActiveWorldTool.VOICE_MIXER"),
        )
        assertTrue(worldSrc.contains("onOpenDockedPane(SplitCockpitPane.VOICE)"))
        assertTrue(worldSrc.contains("onOpenDockedPane(SplitCockpitPane.OBJECTS)"))
        assertTrue(worldSrc.contains("openDocked(SplitCockpitPane.SEARCH)"))
        assertTrue(worldSrc.contains("onOpenMoreDestination(\"AREA_SEARCH\")"))
        assertTrue(worldSrc.contains("ActiveWorldTool.VOICE_MIXER -> if (!isSplitCockpitDocked)"))
    }
}
