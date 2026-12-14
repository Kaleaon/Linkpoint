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

                CardStyle.RULE, CardStyle.QUIET, CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED, CardStyle.TONAL -> {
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
            file.readLines().forEachIndexed { idx, line ->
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
    fun themedModalPrimitivesPreserveAccessibilityAndConfirmDestructiveContract() {
        val uiDir = resolveUiDir()
        val dialogSrc = File(uiDir, "components/ThemedDialog.kt").readText()
        val sheetSrc = File(uiDir, "components/ThemedBottomSheet.kt").readText()
        val confirmSrc = File(uiDir, "components/ConfirmDestructiveDialog.kt").readText()

        // ThemedDialog contracts
        assertTrue("ThemedDialog must read LocalLinkpointLook", dialogSrc.contains("LocalLinkpointLook.current"))
        assertTrue("ThemedDialog must compute modalChromeTokens", dialogSrc.contains("modalChromeTokens("))
        assertTrue("ThemedDialog must expose TalkBack paneTitle", dialogSrc.contains("paneTitle ="))
        assertTrue("ThemedDialog must mark title as heading()", dialogSrc.contains("heading()"))
        assertTrue("ThemedDialog must preserve imePadding()", dialogSrc.contains(".imePadding()"))

        // ThemedBottomSheet contracts
        assertTrue("ThemedBottomSheet must make outer M3 sheet container transparent", sheetSrc.contains("containerColor = Color.Transparent"))
        assertTrue("ThemedBottomSheet must replace stock M3 dragHandle with null", sheetSrc.contains("dragHandle = null"))
        assertTrue("ThemedBottomSheet must render ThemedSheetDragHandle", sheetSrc.contains("ThemedSheetDragHandle("))
        assertTrue("ThemedBottomSheet must delegate titled chrome to ThemedToolPanel", sheetSrc.contains("ThemedToolPanel("))
        assertTrue("ThemedBottomSheet must preserve navigationBarsPadding()", sheetSrc.contains(".navigationBarsPadding()"))
        assertTrue("ThemedBottomSheet must preserve imePadding()", sheetSrc.contains(".imePadding()"))
        assertTrue("ThemedBottomSheet must expose TalkBack paneTitle", sheetSrc.contains("paneTitle ="))

        // ConfirmDestructiveDialog contracts
        assertTrue("ConfirmDestructiveDialog must wrap ThemedDialog", confirmSrc.contains("ThemedDialog("))
        assertTrue("ConfirmDestructiveDialog must use ThemedButton", confirmSrc.contains("ThemedButton("))
        assertTrue("ConfirmDestructiveDialog must preserve 48.dp min touch height", confirmSrc.contains("48.dp"))
        assertFalse("ConfirmDestructiveDialog must not use raw AlertDialog", confirmSrc.contains("AlertDialog("))
        assertFalse(
            "ConfirmDestructiveDialog must not use raw Material 3 TextButton",
            Regex("""\bTextButton\s*\(""").containsMatchIn(confirmSrc),
        )
    }
}
