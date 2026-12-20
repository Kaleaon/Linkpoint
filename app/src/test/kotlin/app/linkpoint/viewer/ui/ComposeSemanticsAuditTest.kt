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
 * Ensures `compose-controls-missing-semantics` remains at 0 across all 7 categories:
 * 1. Switches without toggleable row delegation or explicit semantics
 * 2. Sliders without explicit semantics
 * 3. Interactive `pointerInput` gesture handlers without non-pointer semantics / customActions
 * 4. `.clickable` layout containers missing an explicit `role =`
 * 5. `ThemedTextField` inputs missing `label`, `accessibilityLabel`, and `contentDescription`
 * 6. Stateful `ThemedIconButton` / `ThemedButton` / `ThemedDropdownMenuItem` calls conveying
 *    toggle/selection state via conditional tint, variant, or decorative `Icons.Filled.Check`
 *    without `checked`, `selected`, `stateDescription`, or `semantics`
 * 7. Interactive expandable/dropdown controls using `Icons.Filled.ExpandMore`,
 *    `Icons.Filled.ExpandLess`, or `Role.DropdownList` without `stateDescription`,
 *    `linkpointExpandableState`, `linkpointExpandableSemantics`, `ThemedExpandableRow`, or
 *    `ThemedDropdownSelector`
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
        val statefulIconButtonRegex = Regex("""\bThemedIconButton\s*\(""")
        val statefulButtonRegex = Regex("""\bThemedButton\s*\(""")
        val statefulDropdownItemRegex = Regex("""\bThemedDropdownMenuItem\s*\(""")
        val decorativeCheckIconRegex = Regex("""Icons\.Filled\.Check\b""")
        val trackedSeparateStatefulButtonFiles = setOf("EventReminderDialog.kt")

        fun collectCallBlock(lines: List<String>, startIdx: Int): String {
            var parenDepth = 0
            var braceDepth = 0
            var sawParen = false
            var sawTrailingBrace = false
            val end = minOf(lines.size, startIdx + 60)
            val collected = mutableListOf<String>()
            for (j in startIdx until end) {
                val current = lines[j]
                collected += current
                for (ch in current) {
                    when (ch) {
                        '(' -> {
                            parenDepth++
                            sawParen = true
                        }

                        ')' -> parenDepth--

                        '{' -> {
                            braceDepth++
                            if (sawParen && parenDepth <= 0) {
                                sawTrailingBrace = true
                            }
                        }

                        '}' -> braceDepth--
                    }
                }
                if (sawParen && parenDepth <= 0 && braceDepth <= 0) {
                    val nextLine = lines.getOrNull(j + 1)?.trim().orEmpty()
                    if (sawTrailingBrace || !nextLine.startsWith("{")) {
                        break
                    }
                }
            }
            return collected.joinToString("\n")
        }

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
                        // Backward window spans a full modifier chain: a canvas
                        // .semantics(properties = ...) block plus a tap
                        // .pointerInput block can sit ~75 lines above a second
                        // drag .pointerInput on the same element (minimap).
                        val semWindow = lines.subList(maxOf(0, idx - 90), minOf(lines.size, idx + 45)).joinToString("\n")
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

                if (!isComponentHelper && relPath !in trackedSeparateStatefulButtonFiles) {
                    if (statefulIconButtonRegex.find(line) != null) {
                        val block = collectCallBlock(lines, idx)
                        val conveysStateByTint = "tint = if (" in block && ".primary" in block
                        val hasStaticLabel = "contentDescription = stringResource(R.string." in block ||
                            "contentDescription = \"" in block
                        val isEnabledGatedAction = "enabled =" in block
                        val hasStateSemantics = "checked =" in block ||
                            "stateDescription =" in block ||
                            "toggleableState" in block ||
                            ".semantics" in block
                        if (conveysStateByTint && hasStaticLabel && !isEnabledGatedAction && !hasStateSemantics) {
                            violations += "[StatefulButton] $relPath:$lineNum: ${line.trim()}"
                        }
                    }

                    if (statefulButtonRegex.find(line) != null) {
                        val block = collectCallBlock(lines, idx)
                        val conveysStateByVariant = "variant = if (" in block
                        val hasDynamicLabel = "Text(\n" in block && "if (" in block && "R.string.event_action_reminder_set" in block
                        val hasStateSemantics = "checked =" in block ||
                            "selected =" in block ||
                            "stateDescription =" in block ||
                            "toggleableState" in block ||
                            ".semantics" in block
                        if (conveysStateByVariant && !hasDynamicLabel && !hasStateSemantics) {
                            violations += "[StatefulButton] $relPath:$lineNum: ${line.trim()}"
                        }
                    }

                    if (statefulDropdownItemRegex.find(line) != null) {
                        val block = collectCallBlock(lines, idx)
                        val hasDecorativeCheckIcon = decorativeCheckIconRegex.find(block) != null &&
                            "contentDescription = null" in block
                        val hasStateSemantics = "selected =" in block ||
                            "stateDescription =" in block ||
                            "toggleableState" in block ||
                            ".semantics" in block
                        if (hasDecorativeCheckIcon && !hasStateSemantics) {
                            violations += "[StatefulDropdownItem] $relPath:$lineNum: ${line.trim()}"
                        }
                    }
                }
            }

            val (_, textFieldLabelViolations) =
                ThemedTextFieldSourceScanner.scanLabelViolations(relPath, lines.joinToString("\n"))
            textFieldLabelViolations.forEach { detail ->
                violations += "[TextFieldLabel] $detail"
            }

            if (!isComponentHelper) {
                violations += scanExpandableControlViolations(relPath, lines, ::collectCallBlock)
            }
        }

        assertEquals(
            "Expected 0 Compose controls missing accessibility semantics, found:\n${violations.joinToString("\n")}",
            emptyList<String>(),
            violations,
        )
    }

    @Test
    fun category7FlagsExpandableControlsMissingStateSemanticsAndIgnoresDecorativeChevrons() {
        val missingStateFixture = """
            @Composable
            fun BrokenExpandableSection(expanded: Boolean, onToggle: () -> Unit) {
                ThemedIconButton(onClick = onToggle) {
                    Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = "Toggle details",
                    )
                }
                Surface(
                    modifier = Modifier.clickable(role = Role.DropdownList) { onToggle() },
                ) {
                    Text("Pick option")
                }
            }
        """.trimIndent().lines()

        val violations = scanExpandableControlViolations(
            relPath = "FixtureScreen.kt",
            lines = missingStateFixture,
            collectCallBlock = ::collectSourceCallBlock,
        )
        assertEquals(
            "Expected Category 7 to flag both the icon button and dropdown trigger: $violations",
            2,
            violations.size,
        )
        assertTrue(violations.all { "[ExpandableState]" in it })

        val compliantAndDecorativeFixture = """
            @Composable
            fun CompliantAndDecorativeSection(expanded: Boolean, onToggle: () -> Unit, onMore: () -> Unit) {
                ThemedIconButton(
                    onClick = onToggle,
                    stateDescription = if (expanded) "Expanded" else "Collapsed",
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = "Toggle details",
                    )
                }
                Surface(
                    modifier = Modifier
                        .linkpointExpandableSemantics(expanded = expanded, role = Role.DropdownList)
                        .clickable(role = Role.DropdownList) { onToggle() },
                ) {
                    Text("Pick option")
                }
                ThemedClickableSurface(onClick = onMore) {
                    Row {
                        Text("More actions")
                        Icon(imageVector = Icons.Filled.ExpandMore, contentDescription = null)
                    }
                }
                Row {
                    Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                    )
                }
            }
        """.trimIndent().lines()

        val compliantViolations = scanExpandableControlViolations(
            relPath = "CompliantFixture.kt",
            lines = compliantAndDecorativeFixture,
            collectCallBlock = ::collectSourceCallBlock,
        )
        assertEquals(
            "Expected 0 violations for compliant and decorative controls, got:\n${compliantViolations.joinToString("\n")}",
            emptyList<String>(),
            compliantViolations,
        )
    }

    private fun collectSourceCallBlock(lines: List<String>, startIdx: Int): String {
        var parenDepth = 0
        var braceDepth = 0
        var sawParen = false
        var sawTrailingBrace = false
        val end = minOf(lines.size, startIdx + 60)
        val collected = mutableListOf<String>()
        for (j in startIdx until end) {
            val current = lines[j]
            collected += current
            for (ch in current) {
                when (ch) {
                    '(' -> {
                        parenDepth++
                        sawParen = true
                    }

                    ')' -> parenDepth--

                    '{' -> {
                        braceDepth++
                        if (sawParen && parenDepth <= 0) {
                            sawTrailingBrace = true
                        }
                    }

                    '}' -> braceDepth--
                }
            }
            if (sawParen && parenDepth <= 0 && braceDepth <= 0) {
                val nextLine = lines.getOrNull(j + 1)?.trim().orEmpty()
                if (sawTrailingBrace || !nextLine.startsWith("{")) {
                    break
                }
            }
        }
        return collected.joinToString("\n")
    }

    private fun scanExpandableControlViolations(
        relPath: String,
        lines: List<String>,
        collectCallBlock: (List<String>, Int) -> String,
    ): List<String> {
        val violations = mutableListOf<String>()
        val triggerCallRegex = Regex("""\b(ThemedIconButton|ThemedButton|ThemedClickableSurface)\s*\(""")
        val clickableCallRegex = Regex("""\.clickable\s*[\(\{]""")
        val expandMoreRegex = Regex("""Icons\.Filled\.ExpandMore\b""")
        val expandLessRegex = Regex("""Icons\.Filled\.ExpandLess\b""")
        val dropdownRoleRegex = Regex("""Role\.DropdownList\b""")
        val conditionalExpandRegex = Regex("""\bif\s*\([^)]*\)\s*Icons\.Filled\.(ExpandLess|ExpandMore)\b""")
        val expandableContextRegex = Regex(
            """\b(expanded|isExpanded|detailsExpanded|filtersExpanded|isSelected|collapsed|DropdownMenu|ThemedDropdownMenu)\b""",
        )

        fun hasExpandableStateSemantics(snippet: String): Boolean = "stateDescription" in snippet ||
            "linkpointExpandableState" in snippet ||
            "linkpointExpandableSemantics" in snippet ||
            "ThemedExpandableRow" in snippet ||
            "ThemedDropdownSelector" in snippet

        fun isExpandableTriggerBlock(block: String, trailingContext: String): Boolean {
            if (dropdownRoleRegex.find(block) != null) return true
            if (expandLessRegex.find(block) != null) return true
            if (expandMoreRegex.find(block) != null) {
                if (conditionalExpandRegex.find(block) != null) return true
                if (expandableContextRegex.find(block) != null) return true
                if ("ThemedDropdownMenu" in trailingContext || "DropdownMenu(" in trailingContext) return true
            }
            return false
        }

        for (idx in lines.indices) {
            val line = lines[idx]
            val lineNum = idx + 1
            if (triggerCallRegex.find(line) != null) {
                val block = collectCallBlock(lines, idx)
                val blockLineCount = block.count { it == '\n' } + 1
                val trailingStart = minOf(lines.size, idx + blockLineCount)
                val trailingEnd = minOf(lines.size, trailingStart + 8)
                val trailingContext = lines.subList(trailingStart, trailingEnd).joinToString("\n")
                if (isExpandableTriggerBlock(block, trailingContext) && !hasExpandableStateSemantics(block)) {
                    violations += "[ExpandableState] $relPath:$lineNum: ${line.trim()}"
                }
            } else if (clickableCallRegex.find(line) != null) {
                val priorStart = maxOf(0, idx - 15)
                val priorContext = lines.subList(priorStart, idx).joinToString("\n")
                val forwardLines = mutableListOf<String>()
                val forwardLimit = minOf(lines.size, idx + 45)
                for (j in idx until forwardLimit) {
                    val trimmed = lines[j].trim()
                    if (j > idx && (trimmed.startsWith("@Composable") || trimmed.startsWith("private fun ") || trimmed.startsWith("internal fun ") || trimmed.startsWith("fun "))) {
                        break
                    }
                    forwardLines += lines[j]
                }
                val forwardContext = forwardLines.joinToString("\n")
                val combined = "$priorContext\n$forwardContext"
                val clickableSnippet = lines.subList(idx, minOf(lines.size, idx + 10)).joinToString("\n")
                val isRoleDropdown = dropdownRoleRegex.find(clickableSnippet) != null
                val hasExpandIconInContainer = expandLessRegex.find(forwardContext) != null ||
                    (expandMoreRegex.find(forwardContext) != null && expandableContextRegex.find(combined) != null)
                if ((isRoleDropdown || hasExpandIconInContainer) && !hasExpandableStateSemantics(combined)) {
                    violations += "[ExpandableState] $relPath:$lineNum: ${line.trim()}"
                }
            }
        }
        return violations
    }
}
