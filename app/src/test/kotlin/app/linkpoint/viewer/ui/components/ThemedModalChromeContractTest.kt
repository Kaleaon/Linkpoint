package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.CardStyle
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Exhaustive JVM contract tests for Linkpoint's shared [ThemedDialog] and [ThemedBottomSheet]
 * primitives:
 * 1. WCAG 2.2 AA contrast verification (`>= 4.5:1` text, `>= 3.0:1` borders and drag handles)
 *    across all 62 [Palettes.ALL] × 21 [LayoutPacks.ALL] (1,302 combinations).
 * 2. Pack-native sheet top corner geometry ([sheetTopShapeFor]) and drag-handle styling
 *    ([sheetDragHandleStyleFor]) across all 21 layout packs.
 * 3. Source-scanning guardrail preventing any raw Material 3 `AlertDialog` anywhere under
 *    `viewer/ui/` and any raw `ModalBottomSheet` outside `components/ThemedBottomSheet.kt`.
 * 4. Accessibility & composition contract verification for [ThemedDialog], [ThemedBottomSheet],
 *    and [ConfirmDestructiveDialog].
 */
class ThemedModalChromeContractTest {

    private fun resolveUiDir(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate viewer/ui directory from ${File(".").absolutePath}")
    }

    private fun listUiKotlinFiles(uiDir: File): List<Pair<String, File>> = uiDir.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .map { uiDir.toPath().relativize(it.toPath()).toString().replace('\\', '/') to it }
        .sortedBy { it.first }
        .toList()

    private fun readSourceLines(file: File): List<String> = file.readLines()

    private fun extractTopLevelCallArgs(
        lines: List<String>,
        startLine: Int,
        startCol: Int,
        maxLines: Int = 60,
    ): String {
        val topLevel = StringBuilder()
        var parenDepth = 0
        var braceDepth = 0
        var started = false
        var lineIdx = startLine
        var col = startCol
        loop@ while (lineIdx < lines.size && lineIdx < startLine + maxLines) {
            val cur = lines[lineIdx]
            while (col < cur.length) {
                val ch = cur[col]
                when (ch) {
                    '(' -> {
                        parenDepth++
                        started = true
                    }

                    ')' -> {
                        parenDepth--
                        if (started && parenDepth == 0) break@loop
                    }

                    '{' -> braceDepth++

                    '}' -> if (braceDepth > 0) braceDepth--

                    else -> {
                        if (started && parenDepth == 1 && braceDepth == 0) {
                            topLevel.append(ch)
                        }
                    }
                }
                col++
            }
            if (started && parenDepth == 1 && braceDepth == 0) {
                topLevel.append(' ')
            }
            lineIdx++
            col = 0
        }
        return topLevel.toString()
    }

    private fun assertMinContrast(label: String, fg: Color, bg: Color, minRatio: Double) {
        val actual = ColorContrast.contrastRatio(fg, bg)
        assertTrue(
            "$label contrast ${"%.2f".format(actual)}:1 < ${"%.1f".format(minRatio)}:1",
            actual >= minRatio - 0.01,
        )
    }

    @Test
    fun modalChromeTokensMeetWcagAaAcrossAll64PalettesBy21LayoutPacks() {
        assertEquals(64, Palettes.ALL.size)
        assertEquals(21, LayoutPacks.ALL.size)
        val typography = Typography()

        for (palette in Palettes.ALL) {
            for (pack in LayoutPacks.ALL) {
                val tag = "${palette.key} × ${pack.key}"
                val scheme = buildLinkpointColorScheme(palette, pack)
                val extra = buildLinkpointExtraColors(palette, pack)
                val resolved = LookResolver.resolve(pack, scheme, extra)
                val tokens = modalChromeTokens(
                    pack = pack,
                    accentColor = scheme.primary,
                    colorScheme = scheme,
                    typography = typography,
                    extra = extra,
                    resolvedLook = resolved,
                )

                // WCAG 2.2 AA text contrast >= 4.5:1
                assertMinContrast(
                    "$tag content vs surface",
                    tokens.contentColor,
                    tokens.opaqueSurfaceRef,
                    ColorContrast.WCAG_AA_TEXT,
                )
                assertMinContrast(
                    "$tag headerFg vs headerBg",
                    tokens.headerForeground,
                    tokens.headerBackgroundRef,
                    ColorContrast.WCAG_AA_TEXT,
                )
                assertMinContrast(
                    "$tag subtitle vs subtitleBg",
                    tokens.subtitleColor,
                    tokens.subtitleBackgroundRef,
                    ColorContrast.WCAG_AA_TEXT,
                )
                assertMinContrast(
                    "$tag destructiveContent vs destructiveContainer",
                    tokens.destructiveContent,
                    tokens.destructiveContainer,
                    ColorContrast.WCAG_AA_TEXT,
                )
                assertMinContrast(
                    "$tag dismissContent vs surface",
                    tokens.dismissContent,
                    tokens.opaqueSurfaceRef,
                    ColorContrast.WCAG_AA_TEXT,
                )

                // WCAG 2.2 AA non-text UI component contrast >= 3.0:1
                assertMinContrast(
                    "$tag borderColor vs surface",
                    tokens.borderColor,
                    tokens.opaqueSurfaceRef,
                    ColorContrast.WCAG_AA_CHROME,
                )
                assertMinContrast(
                    "$tag dragHandleColor vs surface",
                    tokens.dragHandleColor,
                    tokens.opaqueSurfaceRef,
                    ColorContrast.WCAG_AA_CHROME,
                )
            }
        }
    }

    @Test
    fun sheetTopShapeAndDragHandleMatchEveryLayoutPackFamily() {
        assertEquals(21, LayoutPacks.ALL.size)

        for (pack in LayoutPacks.ALL) {
            val shape = sheetTopShapeFor(pack)
            val handle = sheetDragHandleStyleFor(pack)

            when (pack.look.card) {
                CardStyle.CAP -> {
                    assertTrue("${pack.key} must use RoundedCornerShape", shape is RoundedCornerShape)
                    assertEquals("${pack.key} must use LCARS dual capsule handle", SheetDragHandleStyle.LCARS_DUAL_CAPSULE, handle)
                }

                CardStyle.CHAMFER -> {
                    assertTrue("${pack.key} must use CutCornerShape", shape is CutCornerShape)
                    assertEquals("${pack.key} must use chamfered bar handle", SheetDragHandleStyle.CHAMFERED_BAR, handle)
                }

                CardStyle.FLAT -> {
                    assertEquals("${pack.key} must use sharp RectangleShape", RectangleShape, shape)
                    assertEquals("${pack.key} must use sharp bar handle", SheetDragHandleStyle.SHARP_BAR, handle)
                }

                CardStyle.BOX -> {
                    if (pack.cornerSmall == 0.dp) {
                        assertEquals("${pack.key} (0dp BOX) must use RectangleShape", RectangleShape, shape)
                    } else {
                        assertTrue("${pack.key} (rounded BOX) must use RoundedCornerShape", shape is RoundedCornerShape)
                    }
                    if (pack.navChrome == NavChrome.PIP_BOY || pack.navChrome == NavChrome.BOTTOM_TERMINAL) {
                        assertEquals("${pack.key} must use terminal rule handle", SheetDragHandleStyle.TERMINAL_RULE, handle)
                    } else if (pack.cornerSmall == 0.dp) {
                        assertEquals("${pack.key} must use sharp bar handle", SheetDragHandleStyle.SHARP_BAR, handle)
                    } else {
                        assertEquals("${pack.key} must use rounded pill handle", SheetDragHandleStyle.ROUNDED_PILL, handle)
                    }
                }

                CardStyle.RULE, CardStyle.QUIET -> {
                    assertTrue("${pack.key} must use RoundedCornerShape", shape is RoundedCornerShape)
                    val expectedHandle = if (pack.isSharpCorners) {
                        SheetDragHandleStyle.SHARP_BAR
                    } else {
                        SheetDragHandleStyle.ROUNDED_PILL
                    }
                    assertEquals(
                        "${pack.key} drag handle must match sharp/rounded corner profile",
                        expectedHandle,
                        handle,
                    )
                }

                CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED, CardStyle.TONAL -> {
                    assertTrue("${pack.key} must use RoundedCornerShape", shape is RoundedCornerShape)
                    assertEquals("${pack.key} must use rounded pill handle", SheetDragHandleStyle.ROUNDED_PILL, handle)
                }
            }
        }
    }

    @Test
    fun noRawMaterial3AlertDialogOrModalBottomSheetRemainsOutsideThemedBottomSheet() {
        val uiDir = resolveUiDir()
        val alertDialogCallRegex = Regex("""\bAlertDialog\s*\(""")
        val alertDialogImportRegex = Regex("""^\s*import\s+androidx\.compose\.material3\.AlertDialog\b""")
        val bottomSheetCallRegex = Regex("""\bModalBottomSheet\s*\(""")
        val bottomSheetImportRegex = Regex("""^\s*import\s+androidx\.compose\.material3\.ModalBottomSheet\b""")
        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            readSourceLines(file).forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (relPath != "components/ThemedControls.kt" &&
                    (alertDialogCallRegex.containsMatchIn(line) || alertDialogImportRegex.containsMatchIn(line))
                ) {
                    violations += "$relPath:${idx + 1} (raw AlertDialog): $trimmed"
                }
                if (relPath != "components/ThemedBottomSheet.kt" &&
                    (bottomSheetCallRegex.containsMatchIn(line) || bottomSheetImportRegex.containsMatchIn(line))
                ) {
                    violations += "$relPath:${idx + 1} (raw ModalBottomSheet): $trimmed"
                }
            }
        }

        assertTrue(
            "Found forbidden raw Material 3 AlertDialog or ModalBottomSheet usage under viewer/ui/ " +
                "(use ThemedDialog or ThemedBottomSheet instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noStructuralControlOverridesPackShapeWithCircleShape() {
        val uiDir = resolveUiDir()
        val controlCallRegex = Regex(
            """(?<![A-Za-z0-9_])(ThemedButton|ThemedTextField|ThemedClickableSurface|Surface)\s*\(""",
        )
        val circleShapeArgRegex = Regex("""\bshape\s*=\s*CircleShape\b""")
        val circleShapeTokenRegex = Regex("""\bCircleShape\b""")

        // Legitimately circular visual elements (map pins, circular radar markers, radial pie menu)
        // and out-of-scope legacy surfaces. Avatars, swatches, and pack-gated decorators in
        // VoiceUi.kt, components/ThemedToolChrome.kt, and SettingsThemeStyle.kt use clip/border
        // modifiers rather than structural control shape overrides.
        val circularClickableSurfaceAllowlist = setOf(
            "MapScreen.kt",
            "WorldRadialPieMenu.kt",
        )
        val circularSurfaceAllowlist = setOf(
            "BuyLandModal.kt",
            "MapScreen.kt",
            "OutfitLookbookSheet.kt",
            "PeopleScreens.kt",
        )

        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val lines = readSourceLines(file)
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (relPath == "SnapshotPreviewSheet.kt" && circleShapeTokenRegex.find(line) != null) {
                    violations += "$relPath:${idx + 1} (CircleShape in SnapshotPreviewSheet): $trimmed"
                }
                val match = controlCallRegex.find(line) ?: return@forEachIndexed
                val controlName = match.groupValues[1]
                val topLevelArgs = extractTopLevelCallArgs(lines, idx, match.range.first)
                if (circleShapeArgRegex.find(topLevelArgs) == null) return@forEachIndexed

                val isAllowed = when (controlName) {
                    "ThemedClickableSurface" -> relPath in circularClickableSurfaceAllowlist
                    "Surface" -> relPath in circularSurfaceAllowlist
                    else -> false
                }
                if (!isAllowed) {
                    violations += "$relPath:${idx + 1} ($controlName shape = CircleShape): $trimmed"
                }
            }
        }

        assertTrue(
            "Found forbidden structural `shape = CircleShape` overrides under viewer/ui/ " +
                "(use LocalLinkpointLook.current.buttonShape / chipShape / badgeShape / inputShape / segShape " +
                "or LocalLinkpointLayout.current.dragHandleShape() instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun themedModalPrimitivesPreserveAccessibilityAndConfirmDestructiveContract() {
        val uiDir = resolveUiDir()
        fun readUiSource(relPath: String): String = File(uiDir, relPath).readText()

        val dialogSrc = readUiSource("components/ThemedDialog.kt")
        val sheetSrc = readUiSource("components/ThemedBottomSheet.kt")
        val confirmSrc = readUiSource("components/ConfirmDestructiveDialog.kt")
        val overlaySrc = readUiSource("components/AccessibleControls.kt")
        val controlsSrc = readUiSource("components/ThemedControls.kt")
        val eventReminderSrc = readUiSource("EventReminderDialog.kt")

        fun assertAllPresent(source: String, requirements: List<Pair<String, String>>) {
            for ((needle, message) in requirements) {
                assertTrue(message, source.contains(needle))
            }
        }

        // ThemedDialog & ThemedModalDialog contracts
        assertAllPresent(
            dialogSrc,
            listOf(
                "LocalLinkpointLook.current" to "ThemedDialog must read LocalLinkpointLook",
                "modalChromeTokens(" to "ThemedDialog must compute modalChromeTokens",
                "accessibleOverlayPane(" to "ThemedDialog must apply accessibleOverlayPane",
                "NonModalPanelFocusEffect(" to "ThemedDialog must run NonModalPanelFocusEffect",
                "linkpointFocusableHeader(" to "ThemedDialog must bind linkpointFocusableHeader",
                "shouldDismissOverlayOnKeyEvent(" to "ThemedDialog must handle Escape via shouldDismissOverlayOnKeyEvent",
                "ThemedFlowActionRow(" to "ThemedDialog must use ThemedFlowActionRow for wrapping footers",
                ".imePadding()" to "ThemedDialog must preserve imePadding()",
                "SyncDialogWindowSystemBars()" to "ThemedDialog.kt must sync dialog window system bars",
            ),
        )
        assertTrue(
            "Both ThemedModalDialog and ThemedDialog must invoke SyncDialogWindowSystemBars()",
            dialogSrc.split("SyncDialogWindowSystemBars()").size >= 3,
        )

        // AccessibleModalOverlayHost & ThemedAlertDialog system bar sync contracts
        assertAllPresent(
            overlaySrc,
            listOf(
                "SyncDialogWindowSystemBars()" to "AccessibleModalOverlayHost must invoke SyncDialogWindowSystemBars()",
            ),
        )
        assertAllPresent(
            controlsSrc,
            listOf(
                "SyncDialogWindowSystemBars()" to "ThemedAlertDialog must invoke SyncDialogWindowSystemBars()",
            ),
        )
        assertAllPresent(
            eventReminderSrc,
            listOf(
                "ThemedDialog(" to "EventReminderPickerDialog must use ThemedDialog instead of raw Dialog",
            ),
        )

        // ThemedBottomSheet contracts
        assertAllPresent(
            sheetSrc,
            listOf(
                "containerColor = Color.Transparent" to "ThemedBottomSheet must make outer M3 sheet container transparent",
                "dragHandle = null" to "ThemedBottomSheet must replace stock M3 dragHandle with null",
                "ThemedSheetDragHandle(" to "ThemedBottomSheet must render ThemedSheetDragHandle",
                "ThemedToolPanel(" to "ThemedBottomSheet must delegate titled chrome to ThemedToolPanel",
                ".navigationBarsPadding()" to "ThemedBottomSheet must preserve navigationBarsPadding()",
                ".imePadding()" to "ThemedBottomSheet must preserve imePadding()",
                "accessibleOverlayPane(" to "ThemedBottomSheet must apply accessibleOverlayPane",
                "isTraversalGroup = true" to "ThemedBottomSheet must set isTraversalGroup = true when paneTitleText is blank",
                "NonModalPanelFocusEffect(" to "ThemedBottomSheet must run NonModalPanelFocusEffect",
                "shouldDismissOverlayOnKeyEvent(" to "ThemedBottomSheet must handle Escape via shouldDismissOverlayOnKeyEvent",
                "LocalPanelHeaderFocusRequester" to "ThemedBottomSheet must provide LocalPanelHeaderFocusRequester when title is null",
                "SyncDialogWindowSystemBars()" to "ThemedBottomSheet must invoke SyncDialogWindowSystemBars()",
            ),
        )

        // ConfirmDestructiveDialog contracts
        assertAllPresent(
            confirmSrc,
            listOf(
                "ThemedDialog(" to "ConfirmDestructiveDialog must wrap ThemedDialog",
                "ThemedButton(" to "ConfirmDestructiveDialog must use ThemedButton",
                "48.dp" to "ConfirmDestructiveDialog must preserve 48.dp min touch height",
            ),
        )
        assertFalse("ConfirmDestructiveDialog must not use raw AlertDialog", confirmSrc.contains("AlertDialog("))
        assertFalse("ConfirmDestructiveDialog must not pin footer buttons with .weight(1f)", confirmSrc.contains(".weight(1f)"))
        assertFalse(
            "ConfirmDestructiveDialog must not use raw Material 3 TextButton",
            Regex("""\bTextButton\s*\(""").containsMatchIn(confirmSrc),
        )
    }
}
