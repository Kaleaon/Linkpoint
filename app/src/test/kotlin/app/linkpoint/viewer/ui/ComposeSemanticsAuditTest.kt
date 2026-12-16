package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ThemedTextFieldSourceScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guard for WCAG 2.2 SC 3.3.2 & SC 4.1.2 Compose accessibility semantics across
 * `app/src/main/kotlin/app/linkpoint/viewer/ui/`.
 *
 * Ensures `compose-controls-missing-semantics` remains at 0 across all 5 categories:
 * 1. Switches without toggleable row delegation or explicit semantics
 * 2. Sliders without explicit semantics
 * 3. Interactive `pointerInput` gesture handlers without non-pointer semantics / customActions
 * 4. `.clickable` layout containers missing an explicit `role =`
 * 5. `ThemedTextField` inputs missing `label`, `accessibilityLabel`, and `contentDescription`
 */
class ComposeSemanticsAuditTest {
    private fun resolveUiRoot(): File {
        val direct = File("src/main/kotlin/app/linkpoint/viewer/ui")
        if (direct.exists()) return direct
        return File("app/src/main/kotlin/app/linkpoint/viewer/ui")
    }

    @Test
    fun worldMapCanvasSemanticsExposeDescriptionStateAndNonPointerActions() {
        assertEquals(100, MapScreenAccessibility.formatWorldMapZoomPercent(WorldMapViewport.DEFAULT_TILE_SIZE_PX))
        assertEquals(125, MapScreenAccessibility.formatWorldMapZoomPercent(WorldMapViewport.DEFAULT_TILE_SIZE_PX * 1.25f))
        assertEquals(1, MapScreenAccessibility.formatWorldMapZoomPercent(0f))

        val invoked = mutableListOf<String>()
        val cfg = SemanticsConfiguration().apply(
            MapScreenAccessibility.buildWorldMapCanvasSemantics(
                canvasDescription = "World map",
                canvasState = "Ahern · 100% zoom",
                panNorthLabel = "Pan north",
                panSouthLabel = "Pan south",
                panEastLabel = "Pan east",
                panWestLabel = "Pan west",
                zoomInLabel = "Zoom in",
                zoomOutLabel = "Zoom out",
                recenterLabel = "Recenter map",
                onPanNorth = { invoked += "north" },
                onPanSouth = { invoked += "south" },
                onPanEast = { invoked += "east" },
                onPanWest = { invoked += "west" },
                onZoomIn = { invoked += "zoom_in" },
                onZoomOut = { invoked += "zoom_out" },
                onRecenter = { invoked += "recenter" },
            ),
        )

        assertEquals(listOf("World map"), cfg[SemanticsProperties.ContentDescription])
        assertEquals("Ahern · 100% zoom", cfg[SemanticsProperties.StateDescription])
        val actions = cfg[SemanticsActions.CustomActions]
        assertEquals(
            listOf("Pan north", "Pan south", "Pan east", "Pan west", "Zoom in", "Zoom out", "Recenter map"),
            actions.map { it.label },
        )
        actions.forEach { action ->
            assertTrue("Expected custom action '${action.label}' to return true", action.action())
        }
        assertEquals(
            listOf("north", "south", "east", "west", "zoom_in", "zoom_out", "recenter"),
            invoked,
        )
    }

    @Test
    fun sharedMediaScrubberSemanticsExposeLabelAndTimestampState() {
        val cfg = SemanticsConfiguration().apply(
            AccessibleControlsDefaults.buildSliderSemantics(
                label = "Media playback position",
                formattedState = "01:15 of 03:40",
            ),
        )
        assertEquals(listOf("Media playback position"), cfg[SemanticsProperties.ContentDescription])
        assertEquals("01:15 of 03:40", cfg[SemanticsProperties.StateDescription])
    }

    @Test
    fun zeroComposeControlsMissingSemanticsAcrossAllFourCategories() {
        val uiRoot = resolveUiRoot()
        assertTrue("UI root must exist: ${uiRoot.absolutePath}", uiRoot.isDirectory)

        val ktFiles = uiRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.relativeTo(uiRoot).path }
            .toList()

        val violations = mutableListOf<String>()
        val switchRegex = Regex("""\b(ThemedSwitch|SkinSwitch|Switch)\s*\(""")
        val sliderRegex = Regex("""\b(ThemedSlider|SkinSlider|Slider)\s*\(""")
        val clickableRegex = Regex("""\.clickable\s*[\(\{]""")
        val interactiveGestureRegex = Regex("""detect(Transform|Tap|Drag|HorizontalDrag|VerticalDrag)Gestures""")

        for (file in ktFiles) {
            val relPath = file.relativeTo(uiRoot).path.replace('\\', '/')
            val isComponentHelper = relPath.startsWith("components/")
            val lines = file.readLines()

            for (idx in lines.indices) {
                val lineNum = idx + 1
                val line = lines[idx]

                if (!isComponentHelper && switchRegex.containsMatchIn(line)) {
                    val window = lines.subList(maxOf(0, idx - 15), minOf(lines.size, idx + 12)).joinToString("\n")
                    val hasSemantics = "onCheckedChange = null" in window ||
                        "toggleable(" in window ||
                        "semantics" in window ||
                        "contentDescription" in window
                    if (!hasSemantics) {
                        violations += "[Switch] $relPath:$lineNum: ${line.trim()}"
                    }
                }

                if (!isComponentHelper && sliderRegex.containsMatchIn(line)) {
                    val window = lines.subList(maxOf(0, idx - 5), minOf(lines.size, idx + 30)).joinToString("\n")
                    val hasSemantics = "semantics" in window || "contentDescription" in window
                    if (!hasSemantics) {
                        violations += "[Slider] $relPath:$lineNum: ${line.trim()}"
                    }
                }

                if (!isComponentHelper && ".pointerInput(" in line) {
                    val gestureWindow = lines.subList(idx, minOf(lines.size, idx + 8)).joinToString("\n")
                    if (interactiveGestureRegex.containsMatchIn(gestureWindow)) {
                        val semWindow = lines.subList(maxOf(0, idx - 35), minOf(lines.size, idx + 45)).joinToString("\n")
                        val hasSemantics = "semantics" in semWindow ||
                            "customActions" in semWindow ||
                            "buildRadarCanvasSemantics" in semWindow ||
                            "buildWorldMapCanvasSemantics" in semWindow
                        if (!hasSemantics) {
                            violations += "[PointerInput] $relPath:$lineNum: ${line.trim()}"
                        }
                    }
                }

                if (!isComponentHelper && clickableRegex.containsMatchIn(line)) {
                    val block = lines.subList(idx, minOf(lines.size, idx + 10)).joinToString("\n")
                    val hasRole = "role =" in block || "role=" in block
                    if (!hasRole) {
                        violations += "[ClickableRole] $relPath:$lineNum: ${line.trim()}"
                    }
                }
            }

            val (_, textFieldLabelViolations) =
                ThemedTextFieldSourceScanner.scanLabelViolations(relPath, lines.joinToString("\n"))
            textFieldLabelViolations.forEach { detail ->
                violations += "[TextFieldLabel] $detail"
            }
        }

        assertEquals(
            "Expected 0 Compose controls missing accessibility semantics, found:\n${violations.joinToString("\n")}",
            emptyList<String>(),
            violations,
        )
    }
}
