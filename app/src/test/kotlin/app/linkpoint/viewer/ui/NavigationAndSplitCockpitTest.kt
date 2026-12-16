package app.linkpoint.viewer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NavigationAndSplitCockpitTest {

    private fun uiSource(fileName: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/$fileName"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/$fileName"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $fileName in ${candidates.map { it.absolutePath }}")
        return file.readText()
    }

    @Test
    fun navDestination_hasCanonicalTwelveItemsAndSixCompactItems() {
        assertEquals(12, NavDestination.ALL_ITEMS.size)
        assertEquals(
            listOf(
                NavDestination.CHAT,
                NavDestination.FRIENDS,
                NavDestination.RADAR,
                NavDestination.MAP,
                NavDestination.WORLD,
                NavDestination.INVENTORY,
                NavDestination.OUTFITS,
                NavDestination.OBJECTS,
                NavDestination.PARCEL,
                NavDestination.TRANSACTIONS,
                NavDestination.MUTE_LIST,
                NavDestination.MORE,
            ),
            NavDestination.ALL_ITEMS,
        )

        assertEquals(6, NavDestination.COMPACT_ITEMS.size)
        assertEquals(
            listOf(
                NavDestination.CHAT,
                NavDestination.FRIENDS,
                NavDestination.MAP,
                NavDestination.WORLD,
                NavDestination.INVENTORY,
                NavDestination.MORE,
            ),
            NavDestination.COMPACT_ITEMS,
        )

        assertEquals(5, NavDestination.COMPACT_PIVOT_ITEMS.size)
        assertEquals(
            listOf(
                NavDestination.WORLD,
                NavDestination.CHAT,
                NavDestination.RADAR,
                NavDestination.FRIENDS,
                NavDestination.INVENTORY,
            ),
            NavDestination.COMPACT_PIVOT_ITEMS,
        )
    }

    @Test
    fun navDestination_compactSelectionProjectsSecondaryDestinationsToMore() {
        NavDestination.COMPACT_ITEMS.forEach { primary ->
            assertEquals(primary, primary.compactSelection())
        }
        assertEquals(NavDestination.FRIENDS, NavDestination.RADAR.compactSelection())
        assertNull(NavDestination.RADAR.toCompatMoreSubscreen())
        assertNull(NavDestination.INVENTORY.toCompatMoreSubscreen())
        listOf(
            NavDestination.OUTFITS,
            NavDestination.OBJECTS,
            NavDestination.PARCEL,
            NavDestination.TRANSACTIONS,
            NavDestination.MUTE_LIST,
        ).forEach { secondary ->
            assertEquals(NavDestination.MORE, secondary.compactSelection())
            assertEquals("MORE", secondary.toTelemetryTabName())
            assertTrue(secondary.toCompatMoreSubscreen() != null)
        }
        assertEquals("CHAT", NavDestination.CHAT.toTelemetryTabName())
        assertEquals("PEOPLE", NavDestination.FRIENDS.toTelemetryTabName())
        assertEquals("PEOPLE", NavDestination.RADAR.toTelemetryTabName())
        assertEquals("MAP", NavDestination.MAP.toTelemetryTabName())
        assertEquals("WORLD", NavDestination.WORLD.toTelemetryTabName())
        assertEquals("MORE", NavDestination.INVENTORY.toTelemetryTabName())
        assertEquals("MORE", NavDestination.MORE.toTelemetryTabName())
        assertNull(NavDestination.WORLD.toCompatMoreSubscreen())
        assertNull(NavDestination.MORE.toCompatMoreSubscreen())
    }

    @Test
    fun navDestination_fromRouteNameResolvesCanonicalAndLegacyAliases() {
        assertEquals(NavDestination.FRIENDS, NavDestination.fromRouteName("people"))
        assertEquals(NavDestination.FRIENDS, NavDestination.fromRouteName("FRIENDS"))
        assertEquals(NavDestination.MUTE_LIST, NavDestination.fromRouteName("BLOCKED"))
        assertEquals(NavDestination.MUTE_LIST, NavDestination.fromRouteName("muted"))
        assertEquals(NavDestination.OBJECTS, NavDestination.fromRouteName("AREA_SEARCH"))
        assertEquals(NavDestination.OBJECTS, NavDestination.fromRouteName("objects"))
        assertEquals(NavDestination.TRANSACTIONS, NavDestination.fromRouteName("L$"))
        assertEquals(NavDestination.TRANSACTIONS, NavDestination.fromRouteName("wallet"))
        assertEquals(NavDestination.PARCEL, NavDestination.fromRouteName("parcel"))
        assertNull(NavDestination.fromRouteName("nonexistent_tab"))
    }

    @Test
    fun resolveDeepLinkNavigation_preservesWorldInSplitViewportAndNavigatesToChatOtherwise() {
        val tabletInWorld = resolveDeepLinkNavigation(
            currentDestination = NavDestination.WORLD,
            isSplitViewport = true,
        )
        assertEquals(NavDestination.WORLD, tabletInWorld.destination)
        assertTrue(tabletInWorld.enableSplitCockpit)
        assertEquals(SplitCockpitPane.CHAT, tabletInWorld.splitPane)
        assertTrue(tabletInWorld.exitZenMode)

        val tabletNotInWorld = resolveDeepLinkNavigation(
            currentDestination = NavDestination.PARCEL,
            isSplitViewport = true,
        )
        assertEquals(NavDestination.CHAT, tabletNotInWorld.destination)
        assertFalse(tabletNotInWorld.enableSplitCockpit)
        assertNull(tabletNotInWorld.splitPane)

        val phoneInWorld = resolveDeepLinkNavigation(
            currentDestination = NavDestination.WORLD,
            isSplitViewport = false,
        )
        assertEquals(NavDestination.CHAT, phoneInWorld.destination)
        assertFalse(phoneInWorld.enableSplitCockpit)
        assertNull(phoneInWorld.splitPane)
    }

    @Test
    fun splitCockpitPane_exposesUnifiedPeopleAndExpandedCompanionPanes() {
        assertEquals(10, SplitCockpitPane.entries.size)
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
    }

    @Test
    fun computePrimUsageFraction_handlesZeroNegativeAndOverflow() {
        assertEquals(0f, computePrimUsageFraction(10, 0), 0.0001f)
        assertEquals(0f, computePrimUsageFraction(-5, 100), 0.0001f)
        assertEquals(0.5f, computePrimUsageFraction(250, 500), 0.0001f)
        assertEquals(1f, computePrimUsageFraction(600, 500), 0.0001f)
    }

    @Test
    fun allAppShellFiles_useCanonicalNavDestinationAndScrollableRails() {
        listOf("Root.kt", "DesignPackShells.kt", "ClassicAppShells.kt").forEach { fileName ->
            val src = uiSource(fileName)
            assertTrue("$fileName must iterate NavDestination.ALL_ITEMS", src.contains("NavDestination.ALL_ITEMS"))
            assertTrue("$fileName must project compact bars with NavDestination.COMPACT_ITEMS", src.contains("NavDestination.COMPACT_ITEMS"))
            assertTrue(
                "$fileName must enable verticalScroll or ScrollableShellRail on wide rails",
                src.contains("verticalScroll(rememberScrollState())") || src.contains("ScrollableShellRail("),
            )
            assertFalse("$fileName must not iterate legacy Tab.entries in shells", src.contains("Tab.entries"))
        }
    }

    @Test
    fun parcelAdminScreen_containsPrimMeterAudioControlsAndResidentPicker() {
        val src = uiSource("ParcelAdminScreen.kt")
        assertTrue(src.contains("parcel_prim_usage_card"))
        assertTrue(src.contains("parcel_prim_usage_meter"))
        assertTrue(src.contains("computePrimUsageFraction"))
        assertTrue(src.contains("parcel_audio_stream_card"))
        assertTrue(src.contains("parcel_audio_play_stop"))
        assertTrue(src.contains("parcel_audio_volume_slider"))
        assertTrue(src.contains("host.parcelAudio"))
        assertTrue(src.contains("parcel_resident_search"))
        assertTrue(src.contains("buildResidentSuggestions"))
    }

    @Test
    fun dedicatedDestinationScreensAndDeveloperRoutesAreWired() {
        val destSrc = uiSource("DestinationScreens.kt")
        assertTrue(destSrc.contains("fun TransactionsScreen("))
        assertTrue(destSrc.contains("fun TeleportScreen("))
        assertTrue(destSrc.contains("fun OfflineGridScreen("))
        assertTrue(destSrc.contains("fun GridConsoleScreen("))

        val moreSrc = uiSource("MoreScreens.kt")
        assertTrue(moreSrc.contains("MoreScreen.TRANSACTIONS"))
        assertTrue(moreSrc.contains("MoreScreen.TELEPORT"))
        assertTrue(moreSrc.contains("MoreScreen.OFFLINE_GRID"))
        assertTrue(moreSrc.contains("MoreScreen.GRID_CONSOLE"))

        val devSrc = uiSource("DeveloperSettingsScreen.kt")
        assertTrue(devSrc.contains("dev_open_offline_grid_button"))
        assertTrue(devSrc.contains("dev_open_grid_console_button"))
    }
}
