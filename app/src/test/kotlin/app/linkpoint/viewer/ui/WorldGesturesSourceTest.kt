package app.linkpoint.viewer.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guardrails for the in-world Gestures button in the 3D view: a theme-matched HUD chip in
 * WorldScreen routes to the canonical Gestures destination under More, backed by theme-matched
 * chrome across every NavChrome style.
 */
class WorldGesturesSourceTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun worldScreenHasThemedGesturesChipOpeningGesturesTool() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        assertTrue(
            "World Tools sheet must expose a Gestures deep link",
            world.contains("world_tools_more_gestures"),
        )
        assertTrue(
            "Gestures pill must carry the world_gestures_chip testTag",
            world.contains("testTag(\"world_gestures_chip\")"),
        )
        assertTrue(
            "Gestures pill must route to the canonical MoreScreen GESTURES destination",
            world.contains("onOpenMoreDestination(\"GESTURES\")"),
        )
    }

    @Test
    fun themedChromeCoversEveryNavChromeStyle() {
        val chrome = readAppSource(
            "src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedToolChrome.kt",
        )
        // ThemedHudChip + ThemedToolPanel are the theming contract for the Gestures button
        // and sheet: each of the 8 layout styles must be handled explicitly.
        for (style in listOf(
            "TOP_PIVOT",
            "LCARS_SPLIT_FRAME",
            "BOTTOM_TERMINAL",
            "BOTTOM_EDITORIAL",
            "LEFT_RAIL",
            "ORBITAL_HUD",
            "COMPACT_DOCK",
            "BOTTOM_DOCK",
        )) {
            assertTrue("Themed chrome must handle NavChrome.$style", chrome.contains("NavChrome.$style"))
        }
    }
}
