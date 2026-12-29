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
import app.linkpoint.viewer.theme.ShadowPolicy
import app.linkpoint.viewer.theme.SurfaceTreatment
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

                // Shader-backed FROSTED and GLOSS packs must keep Surface transparent while preserving opaqueSurfaceRef
                val treatment = LookResolver.surfaceTreatmentFor(pack)
                if (treatment == SurfaceTreatment.FROSTED || treatment == SurfaceTreatment.GLOSS) {
                    assertEquals(
                        "$tag ($treatment) modal surfaceColor must be Color.Transparent",
                        Color.Transparent,
                        tokens.surfaceColor,
                    )
                } else {
                    assertEquals(
                        "$tag ($treatment) modal surfaceColor must match opaqueSurfaceRef",
                        tokens.opaqueSurfaceRef,
                        tokens.surfaceColor,
                    )
                }
                assertEquals(
                    "$tag opaqueSurfaceRef must remain fully opaque for contrast math",
                    1f,
                    tokens.opaqueSurfaceRef.alpha,
                    0.001f,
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

                CardStyle.CRT -> {
                    assertTrue("${pack.key} (CRT) must use RoundedCornerShape", shape is RoundedCornerShape)
                    assertEquals("${pack.key} (CRT) must use terminal rule handle", SheetDragHandleStyle.TERMINAL_RULE, handle)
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

                CardStyle.BEVEL -> {
                    if (pack.cornerSmall == 0.dp || pack.cornerMedium == 0.dp) {
                        assertEquals("${pack.key} (sharp BEVEL) must use RectangleShape", RectangleShape, shape)
                        assertEquals("${pack.key} (sharp BEVEL) must use sharp bar handle", SheetDragHandleStyle.SHARP_BAR, handle)
                    } else {
                        assertTrue("${pack.key} (rounded BEVEL) must use RoundedCornerShape", shape is RoundedCornerShape)
                        assertEquals("${pack.key} (rounded BEVEL) must use rounded pill handle", SheetDragHandleStyle.ROUNDED_PILL, handle)
                    }
                }

                CardStyle.SOFT, CardStyle.GLOSS, CardStyle.FROSTED, CardStyle.TONAL -> {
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
                if (alertDialogCallRegex.containsMatchIn(line) || alertDialogImportRegex.containsMatchIn(line)) {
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

        // Legitimately circular visual elements (map pins, circular radar markers)
        // and out-of-scope legacy surfaces. Avatars, swatches, and pack-gated decorators in
        // VoiceUi.kt, components/ThemedToolChrome.kt, and SettingsThemeStyle.kt use clip/border
        // modifiers rather than structural control shape overrides.
        val circularClickableSurfaceAllowlist = setOf(
            "MapScreen.kt",
        )
        val circularSurfaceAllowlist = setOf(
            "MapScreen.kt",
            "PeopleScreens.kt",
        )

        val matchedCircularClickableSurfaceFiles = mutableSetOf<String>()
        val matchedCircularSurfaceFiles = mutableSetOf<String>()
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
                    "ThemedClickableSurface" -> {
                        if (relPath in circularClickableSurfaceAllowlist) {
                            matchedCircularClickableSurfaceFiles += relPath
                            true
                        } else {
                            false
                        }
                    }

                    "Surface" -> {
                        if (relPath in circularSurfaceAllowlist) {
                            matchedCircularSurfaceFiles += relPath
                            true
                        } else {
                            false
                        }
                    }

                    else -> false
                }
                if (!isAllowed) {
                    violations += "$relPath:${idx + 1} ($controlName shape = CircleShape): $trimmed"
                }
            }
        }

        for (relPath in circularClickableSurfaceAllowlist) {
            if (relPath !in matchedCircularClickableSurfaceFiles) {
                violations += "$relPath: stale circularClickableSurfaceAllowlist entry " +
                    "(0 remaining ThemedClickableSurface shape = CircleShape calls; remove from allowlist)"
            }
        }
        for (relPath in circularSurfaceAllowlist) {
            if (relPath !in matchedCircularSurfaceFiles) {
                violations += "$relPath: stale circularSurfaceAllowlist entry " +
                    "(0 remaining Surface shape = CircleShape calls; remove from allowlist)"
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
                ".onPreviewKeyEvent" to "ThemedDialog must intercept Escape via onPreviewKeyEvent",
                "shouldRouteOverlayEscapeToDismissHandler(" to "ThemedDialog must route Escape via shouldRouteOverlayEscapeToDismissHandler",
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
                "ThemedDialog(" to "ThemedAlertDialog must delegate to ThemedDialog (which syncs dialog window system bars)",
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
                ".safeBottomBarPadding()" to "ThemedBottomSheet must preserve safeBottomBarPadding()",
                ".imePadding()" to "ThemedBottomSheet must preserve imePadding()",
                "accessibleOverlayPane(" to "ThemedBottomSheet must apply accessibleOverlayPane",
                "isTraversalGroup = true" to "ThemedBottomSheet must set isTraversalGroup = true when paneTitleText is blank",
                "NonModalPanelFocusEffect(" to "ThemedBottomSheet must run NonModalPanelFocusEffect",
                "shouldDismissOverlayOnKeyEvent(" to "ThemedBottomSheet must handle Escape via shouldDismissOverlayOnKeyEvent",
                "LocalPanelHeaderFocusRequester" to "ThemedBottomSheet must provide LocalPanelHeaderFocusRequester when title is null",
                "title: String," to "ThemedBottomSheet must expose a compile-time-safe titled overload with non-null title: String",
                "paneTitleText: String," to "ThemedBottomSheet must expose a compile-time-safe untitled overload with non-null paneTitleText: String",
                "title == null && !delegateHeaderFocus" to "ThemedBottomSheet must not bind headerFocusRequester to the outer container when delegating focus",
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

    @Test
    fun everyThemedBottomSheetCallSiteProvidesNonBlankTitleOrPaneTitleText() {
        val uiDir = resolveUiDir()
        val callRegex = Regex("""\bThemedBottomSheet\s*\(""")
        val namedTitleRegex = Regex("""\b(?:title|paneTitleText)\s*=\s*(?!null\b|""\b|"\s*")\S""")
        val violations = mutableListOf<String>()
        var totalCallSites = 0

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            if (relPath == "components/ThemedBottomSheet.kt") continue
            val content = file.readText()
            for (match in callRegex.findAll(content)) {
                totalCallSites++
                val lineNumber = content.take(match.range.first).count { it == '\n' } + 1
                var depth = 0
                var cursor = match.range.last
                while (cursor < content.length) {
                    when (content[cursor]) {
                        '(' -> depth++

                        ')' -> {
                            depth--
                            if (depth == 0) break
                        }
                    }
                    cursor++
                }
                val argsSlice = content.slice((match.range.last + 1) until cursor)
                if (!namedTitleRegex.containsMatchIn(argsSlice)) {
                    violations += "$relPath:$lineNumber omits a non-blank title or paneTitleText"
                }
            }
        }

        assertTrue("Expected at least 30 ThemedBottomSheet call sites under viewer/ui/", totalCallSites >= 30)
        assertEquals(
            "Every ThemedBottomSheet call site must provide a non-blank title or paneTitleText:\n" +
                violations.joinToString("\n"),
            true,
            violations.isEmpty(),
        )
    }

    @Test
    fun panelAndModalChromeStyleHandleWin95TitlebarBevelSkeuomorphAndPipBoyCrt() {
        val palette = Palettes.ALL.first()
        val typography = Typography()

        val win95Cs = buildLinkpointColorScheme(palette, LayoutPacks.WIN95)
        val win95Extra = buildLinkpointExtraColors(palette, LayoutPacks.WIN95)
        val win95Panel = panelChromeStyle(LayoutPacks.WIN95, win95Cs.primary, win95Cs, typography, win95Extra)
        assertEquals(RectangleShape, win95Panel.shape)
        assertEquals(win95Cs.primary, win95Panel.headerBackground)
        assertEquals(PanelDividerStyle.NONE, win95Panel.divider)
        assertEquals(PanelCloseStyle.BEVELED_SQUARE, win95Panel.closeStyle)

        val win95Modal = modalChromeTokens(LayoutPacks.WIN95, win95Cs.primary, win95Cs, typography, win95Extra)
        assertEquals(RectangleShape, win95Modal.dialogShape)
        assertEquals(RectangleShape, sheetTopShapeFor(LayoutPacks.WIN95))
        assertEquals(SheetDragHandleStyle.SHARP_BAR, sheetDragHandleStyleFor(LayoutPacks.WIN95))

        val skeuoCs = buildLinkpointColorScheme(palette, LayoutPacks.SKEUOMORPH)
        val skeuoExtra = buildLinkpointExtraColors(palette, LayoutPacks.SKEUOMORPH)
        val skeuoPanel = panelChromeStyle(LayoutPacks.SKEUOMORPH, skeuoCs.primary, skeuoCs, typography, skeuoExtra)
        assertTrue(skeuoPanel.shape is RoundedCornerShape)
        assertTrue(sheetTopShapeFor(LayoutPacks.SKEUOMORPH) is RoundedCornerShape)
        assertEquals(SheetDragHandleStyle.ROUNDED_PILL, sheetDragHandleStyleFor(LayoutPacks.SKEUOMORPH))

        val pipBoyCs = buildLinkpointColorScheme(palette, LayoutPacks.PIP_BOY)
        val pipBoyExtra = buildLinkpointExtraColors(palette, LayoutPacks.PIP_BOY)
        val pipBoyPanel = panelChromeStyle(LayoutPacks.PIP_BOY, pipBoyCs.primary, pipBoyCs, typography, pipBoyExtra)
        assertTrue(pipBoyPanel.shape is RoundedCornerShape)
        assertEquals("[ STATUS ]", pipBoyPanel.formatTitle("status"))
        assertEquals("// telemetry", pipBoyPanel.formatSubtitle("telemetry"))
        assertEquals(PanelSubtitlePlacement.BELOW_HEADER, pipBoyPanel.subtitlePlacement)

        val pipBoyModal = modalChromeTokens(LayoutPacks.PIP_BOY, pipBoyCs.primary, pipBoyCs, typography, pipBoyExtra)
        assertTrue(pipBoyModal.dialogShape is RoundedCornerShape)
        assertTrue(sheetTopShapeFor(LayoutPacks.PIP_BOY) is RoundedCornerShape)
        assertEquals(SheetDragHandleStyle.TERMINAL_RULE, sheetDragHandleStyleFor(LayoutPacks.PIP_BOY))
    }

    @Test
    fun transparentModalSurfacesZeroShadowElevationForAllShadowPolicies() {
        for (policy in ShadowPolicy.entries) {
            val dialogElevation = chromeElevationFor(
                shadowPolicy = policy,
                elevatedShadow = 12.dp,
                bevelShadow = 3.dp,
                isTransparentSurface = true,
            )
            assertEquals("Dialog $policy transparent surface must zero shadowElevation", 0.dp, dialogElevation.shadow)

            val sheetElevation = chromeElevationFor(
                shadowPolicy = policy,
                elevatedShadow = 10.dp,
                bevelShadow = 2.dp,
                isTransparentSurface = true,
            )
            assertEquals("Sheet $policy transparent surface must zero shadowElevation", 0.dp, sheetElevation.shadow)
        }
    }

    private data class RawChromeBudget(
        val rawSurface: Int,
        val hardcodedBorderStroke: Int,
    )

    private val rawSurfaceCallRegex = Regex("""(?<![A-Za-z0-9_.])Surface\s*\(""")
    private val hardcodedOneDpBorderStrokeRegex = Regex(
        """\bBorderStroke\s*\(\s*(?:width\s*=\s*)?1(?:\.0)?\.dp\b""",
    )

    private val coreThemeChromeAllowlist = setOf(
        "components/SkinNativeControls.kt",
        "components/ThemedBottomSheet.kt",
        "components/ThemedControls.kt",
        "components/ThemedDialog.kt",
        "components/ThemedToolChrome.kt",
    )

    /**
     * Migrated shell overlays (6) and post-9992110a3 screens (5) that must maintain
     * zero raw `Surface(` and zero hardcoded `BorderStroke(1.dp, ...)` usages.
     */
    private val zeroToleranceMigratedFiles = setOf(
        "components/QuickReplyToastHost.kt",
        "PrivacyShieldBanner.kt",
        "RegionRestartEvacuationUi.kt",
        "SnapshotPreviewSheet.kt",
        "NotificationCenterUi.kt",
        "PlacesDrawer.kt",
        "AutoReplaceSettingsScreen.kt",
        "InventoryLinkManagerSheet.kt",
        "qr/QrPairingSheet.kt",
        "PhototoolsDrawer.kt",
        "McpControlCenterScreen.kt",
    )

    /**
     * Per-file baseline ratchet for legacy UI files under `app/src/main/kotlin/app/linkpoint/viewer/ui/`.
     * Counts may only decrease (and entries must be removed once both counts reach 0); new files or
     * count increases fail CI.
     */
    private val legacyRawSurfaceAndBorderBaseline = mapOf(
        "AdaptiveSplitCockpit.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 0),
        "AddCustomGridDialog.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 2),
        "AnimationExplorerPanel.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "AppearancePicker.kt" to RawChromeBudget(rawSurface = 5, hardcodedBorderStroke = 2),
        "AreaSearchPanel.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 2),
        "AssetUploadPreviewCards.kt" to RawChromeBudget(rawSurface = 12, hardcodedBorderStroke = 11),
        "AvatarComplexityComponents.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 2),
        "AvatarHealthSheet.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 3),
        "BlockedListScreen.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 2),
        "BodyShapeStudio.kt" to RawChromeBudget(rawSurface = 4, hardcodedBorderStroke = 4),
        "BomLayerCards.kt" to RawChromeBudget(rawSurface = 6, hardcodedBorderStroke = 4),
        "BomLayerManagerTab.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "BugReportUi.kt" to RawChromeBudget(rawSurface = 8, hardcodedBorderStroke = 8),
        "BuildStudioAlignTab.kt" to RawChromeBudget(rawSurface = 5, hardcodedBorderStroke = 4),
        "BuildStudioSheet.kt" to RawChromeBudget(rawSurface = 18, hardcodedBorderStroke = 13),
        "BuyLandModal.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 3),
        "CacheSettingsSection.kt" to RawChromeBudget(rawSurface = 4, hardcodedBorderStroke = 3),
        "CameraTextureCaptureDialog.kt" to RawChromeBudget(rawSurface = 0, hardcodedBorderStroke = 1),
        "ChangeThumbnailSheet.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 1),
        "ChatAutoReplaceUi.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 0),
        "ChatRichContent.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "ChatScreen.kt" to RawChromeBudget(rawSurface = 8, hardcodedBorderStroke = 1),
        "ChatTranslationComponents.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 0),
        "CockpitDragAndDrop.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "ConnectedSessionActions.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "ContactSetsUi.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 2),
        "ControllerMappingDiagram.kt" to RawChromeBudget(rawSurface = 4, hardcodedBorderStroke = 1),
        "ControlsSettingsScreen.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "CustomThemeStudioSection.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 2),
        "DesignPackShells.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 0),
        "DeveloperSettingsScreen.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 1),
        "ErrorRecoveryComponents.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 2),
        "EstateAdminTabs.kt" to RawChromeBudget(rawSurface = 6, hardcodedBorderStroke = 6),
        "EstateTopObjectsSheet.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "GestureEditorDialog.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 0),
        "GraphicsSettingsSection.kt" to RawChromeBudget(rawSurface = 5, hardcodedBorderStroke = 4),
        "GridSearchScreen.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 1),
        "GridSplashPanel.kt" to RawChromeBudget(rawSurface = 8, hardcodedBorderStroke = 6),
        "GroupAdminPanels.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 2),
        "GroupLandAndMoneyTab.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 2),
        "HelpAndGridStatusScreen.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 2),
        "HudOverlayLayoutControls.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 1),
        "InboundShareDestinationSheet.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "InfoScreens.kt" to RawChromeBudget(rawSurface = 11, hardcodedBorderStroke = 8),
        "InventoryAssetPickerSheet.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 3),
        "InventoryDialogs.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 0),
        "InventoryMediaPreviewSheet.kt" to RawChromeBudget(rawSurface = 4, hardcodedBorderStroke = 5),
        "InventorySharePickerSheet.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 3),
        "InventoryShoppingToolsUi.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 1),
        "LindenPaymentModal.kt" to RawChromeBudget(rawSurface = 4, hardcodedBorderStroke = 4),
        "LindenSpendGuardrailUi.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "LocalTexturePickerSheet.kt" to RawChromeBudget(rawSurface = 0, hardcodedBorderStroke = 1),
        "LoginScreen.kt" to RawChromeBudget(rawSurface = 14, hardcodedBorderStroke = 5),
        "LslScriptEditorDialog.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "MapScreen.kt" to RawChromeBudget(rawSurface = 13, hardcodedBorderStroke = 12),
        "McpHudOverlays.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "MeshUploadDialog.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 4),
        "MoreScreens.kt" to RawChromeBudget(rawSurface = 5, hardcodedBorderStroke = 1),
        "MyEnvironmentsPickerSheet.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 0),
        "NotecardReaderSheet.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 1),
        "NotificationsAndConnectionSettingsSection.kt" to RawChromeBudget(rawSurface = 4, hardcodedBorderStroke = 2),
        "ObjectBuySheet.kt" to RawChromeBudget(rawSurface = 4, hardcodedBorderStroke = 4),
        "OfflineCompanionHubScreen.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 0),
        "OfflineOutboxUi.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 0),
        "OutfitBomDialogs.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 3),
        "OutfitLookbookSheet.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 0),
        "OutfitsAppearanceScreen.kt" to RawChromeBudget(rawSurface = 11, hardcodedBorderStroke = 12),
        "ParcelAdminScreen.kt" to RawChromeBudget(rawSurface = 12, hardcodedBorderStroke = 11),
        "PeopleScreens.kt" to RawChromeBudget(rawSurface = 10, hardcodedBorderStroke = 9),
        "PostDisconnectChatSheet.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 3),
        "PresenceAndLogsUi.kt" to RawChromeBudget(rawSurface = 4, hardcodedBorderStroke = 0),
        "ProfileExtrasDialog.kt" to RawChromeBudget(rawSurface = 5, hardcodedBorderStroke = 5),
        "ProfileExtrasSupport.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "ProfileInventoryTexturePicker.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "ProfileScreen.kt" to RawChromeBudget(rawSurface = 0, hardcodedBorderStroke = 3),
        "ProfileSocialSheets.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "QuickRoutinesSection.kt" to RawChromeBudget(rawSurface = 5, hardcodedBorderStroke = 6),
        "RecentPeopleScreen.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 2),
        "ReportAbuseDialog.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 2),
        "ResourceInfoComponents.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 2),
        "Root.kt" to RawChromeBudget(rawSurface = 11, hardcodedBorderStroke = 4),
        "RoutinesAndRulesScreen.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 3),
        "SavedOutfitContentsList.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 0),
        "ScriptDebugConsoleSheet.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "SellLandModal.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 2),
        "SettingsThemeStyle.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "SharedMediaSheet.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 2),
        "ShellChromePrimitives.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 0),
        "SoundScreen.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 0),
        "StylusHoverReticleOverlay.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "SystemDialogSheetHost.kt" to RawChromeBudget(rawSurface = 4, hardcodedBorderStroke = 5),
        "VoiceUi.kt" to RawChromeBudget(rawSurface = 8, hardcodedBorderStroke = 6),
        "WardrobeLayerPickerSheet.kt" to RawChromeBudget(rawSurface = 4, hardcodedBorderStroke = 2),
        "WorldActionSheet.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 2),
        "WorldChatBar.kt" to RawChromeBudget(rawSurface = 9, hardcodedBorderStroke = 0),
        "WorldMapLandmarksPanel.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "WorldMapSimInfoCard.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 1),
        "WorldMinimapOverlay.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 2),
        "WorldRadialPieMenu.kt" to RawChromeBudget(rawSurface = 0, hardcodedBorderStroke = 2),
        "WorldScreen.kt" to RawChromeBudget(rawSurface = 9, hardcodedBorderStroke = 8),
        "WorldTouchCockpit.kt" to RawChromeBudget(rawSurface = 4, hardcodedBorderStroke = 0),
        "WornHudPanel.kt" to RawChromeBudget(rawSurface = 0, hardcodedBorderStroke = 1),
        "components/AccessibleControls.kt" to RawChromeBudget(rawSurface = 8, hardcodedBorderStroke = 9),
        "components/KeywordAlertBadge.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        "components/ParcelAudioBar.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 0),
        "components/SafeListItem.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 0),
        "components/TeleportHistoryDropdown.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 2),
        "components/ThemedSegmentedSubViewBar.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 0),
        "components/TranscriptSearch.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 0),
        "crystal/TeleportModalSheet.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 2),
        "lens/VisualLensCropOverlay.kt" to RawChromeBudget(rawSurface = 2, hardcodedBorderStroke = 0),
        "lens/VisualLensSheet.kt" to RawChromeBudget(rawSurface = 3, hardcodedBorderStroke = 3),
    )

    private fun stripKotlinComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        var inString = false
        var inTripleString = false
        while (i < n) {
            if (inTripleString) {
                if (i + 2 < n && source[i] == '"' && source[i + 1] == '"' && source[i + 2] == '"') {
                    inTripleString = false
                    out.append("\"\"\"")
                    i += 3
                } else {
                    out.append(source[i])
                    i++
                }
            } else if (inString) {
                if (source[i] == '\\' && i + 1 < n) {
                    out.append(source[i])
                    out.append(source[i + 1])
                    i += 2
                } else if (source[i] == '"') {
                    inString = false
                    out.append('"')
                    i++
                } else {
                    out.append(source[i])
                    i++
                }
            } else {
                if (i + 2 < n && source[i] == '"' && source[i + 1] == '"' && source[i + 2] == '"') {
                    inTripleString = true
                    out.append("\"\"\"")
                    i += 3
                } else if (source[i] == '"') {
                    inString = true
                    out.append('"')
                    i++
                } else if (i + 1 < n && source[i] == '/' && source[i + 1] == '/') {
                    while (i < n && source[i] != '\n') i++
                } else if (i + 1 < n && source[i] == '/' && source[i + 1] == '*') {
                    i += 2
                    while (i + 1 < n && !(source[i] == '*' && source[i + 1] == '/')) {
                        if (source[i] == '\n') out.append('\n')
                        i++
                    }
                    i += 2
                } else {
                    out.append(source[i])
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun countRegexMatches(regex: Regex, text: String): Int {
        var count = 0
        var match = regex.find(text)
        while (match != null) {
            count++
            match = match.next()
        }
        return count
    }

    private fun evaluateRawSurfaceAndBorderRatchet(
        fileSources: Map<String, String>,
        coreChromeAllowlist: Set<String>,
        zeroToleranceFiles: Set<String>,
        legacyBaseline: Map<String, RawChromeBudget>,
    ): List<String> {
        val violations = mutableListOf<String>()
        val observed = mutableMapOf<String, RawChromeBudget>()

        for ((relPath, source) in fileSources.toSortedMap()) {
            if (relPath in coreChromeAllowlist) continue
            val stripped = stripKotlinComments(source)
            val rawSurfaceCount = countRegexMatches(rawSurfaceCallRegex, stripped)
            val borderCount = countRegexMatches(hardcodedOneDpBorderStrokeRegex, stripped)
            observed[relPath] = RawChromeBudget(rawSurfaceCount, borderCount)

            if (relPath in zeroToleranceFiles) {
                if (rawSurfaceCount > 0 || borderCount > 0) {
                    violations += "$relPath (migrated overlay/screen must have 0 raw Surface( and 0 BorderStroke(1.dp): " +
                        "found rawSurface=$rawSurfaceCount, hardcodedBorderStroke=$borderCount)"
                }
                continue
            }

            val budget = legacyBaseline[relPath] ?: RawChromeBudget(0, 0)
            if (rawSurfaceCount > budget.rawSurface) {
                violations += "$relPath raw Surface( count regressed: found $rawSurfaceCount, " +
                    "baseline max ${budget.rawSurface} (use ThemedSurface or ThemedCard)"
            }
            if (borderCount > budget.hardcodedBorderStroke) {
                violations += "$relPath hardcoded BorderStroke(1.dp) count regressed: found $borderCount, " +
                    "baseline max ${budget.hardcodedBorderStroke} (use LocalLinkpointLook.current.controlBorderWidth or ThemedSurface)"
            }
        }

        for (requiredPath in zeroToleranceFiles.sorted()) {
            if (requiredPath !in fileSources) {
                violations += "$requiredPath is listed in zeroToleranceMigratedFiles but no longer exists"
            }
        }

        for ((legacyPath, budget) in legacyBaseline.toSortedMap()) {
            val actual = observed[legacyPath]
            if (actual == null) {
                violations += "$legacyPath is in legacyRawSurfaceAndBorderBaseline but no longer exists (remove stale entry)"
            } else if (actual.rawSurface == 0 && actual.hardcodedBorderStroke == 0) {
                violations += "$legacyPath now has 0 raw Surface( and 0 BorderStroke(1.dp) " +
                    "(remove stale baseline entry $budget to tighten the ratchet)"
            }
        }

        return violations
    }

    @Test
    fun rawSurfaceAndHardcodedBorderStrokeRatchetEnforcedAcrossViewerUi() {
        val uiDir = resolveUiDir()
        val fileSources = listUiKotlinFiles(uiDir).associate { (relPath, file) ->
            relPath to readSourceLines(file).joinToString("\n")
        }

        val violations = evaluateRawSurfaceAndBorderRatchet(
            fileSources = fileSources,
            coreChromeAllowlist = coreThemeChromeAllowlist,
            zeroToleranceFiles = zeroToleranceMigratedFiles,
            legacyBaseline = legacyRawSurfaceAndBorderBaseline,
        )

        assertTrue(
            "Raw Surface( / hardcoded BorderStroke(1.dp) ratchet violations under viewer/ui/:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun rawSurfaceAndBorderRatchetRejectsRegressionsInFixtures() {
        val baseline = mapOf(
            "LegacyScreen.kt" to RawChromeBudget(rawSurface = 1, hardcodedBorderStroke = 1),
        )
        val zeroTolerance = setOf("MigratedOverlay.kt")
        val coreChrome = setOf("components/ThemedControls.kt")

        // Passing fixture: core chrome allowlisted, comments ignored, legacy within budget, migrated clean
        val cleanFixture = mapOf(
            "components/ThemedControls.kt" to "Surface(border = BorderStroke(1.dp, Color.Red)) {}",
            "MigratedOverlay.kt" to """
                // Surface(shape = RectangleShape)
                /* BorderStroke(1.dp, Color.Red) */
                ThemedSurface(border = BorderStroke(look.controlBorderWidth, cs.outline)) {}
            """.trimIndent(),
            "LegacyScreen.kt" to "Surface(border = BorderStroke(1.dp, cs.outline)) {}",
        )
        assertTrue(
            evaluateRawSurfaceAndBorderRatchet(cleanFixture, coreChrome, zeroTolerance, baseline).isEmpty(),
        )

        // Regression 1: new feature file introduces raw Surface(
        val newFileSurfaceFixture = cleanFixture + ("NewFeatureScreen.kt" to "Surface(color = cs.surface) {}")
        val newFileSurfaceViolations = evaluateRawSurfaceAndBorderRatchet(
            newFileSurfaceFixture,
            coreChrome,
            zeroTolerance,
            baseline,
        )
        assertEquals(1, newFileSurfaceViolations.size)
        assertTrue(newFileSurfaceViolations.first().startsWith("NewFeatureScreen.kt raw Surface("))

        // Regression 2: migrated overlay introduces multi-line BorderStroke(width = 1.dp, ...)
        val migratedBorderFixture = cleanFixture + (
            "MigratedOverlay.kt" to "ThemedSurface(border = BorderStroke(\n width = 1.dp,\n color = cs.outline\n)) {}"
            )
        val migratedBorderViolations = evaluateRawSurfaceAndBorderRatchet(
            migratedBorderFixture,
            coreChrome,
            zeroTolerance,
            baseline,
        )
        assertEquals(1, migratedBorderViolations.size)
        assertTrue(migratedBorderViolations.first().startsWith("MigratedOverlay.kt"))

        // Regression 3: legacy file exceeds its baseline raw Surface( count
        val legacyIncreaseFixture = cleanFixture + (
            "LegacyScreen.kt" to "Surface(border = BorderStroke(1.dp, cs.outline)) {}\nSurface() {}"
            )
        val legacyIncreaseViolations = evaluateRawSurfaceAndBorderRatchet(
            legacyIncreaseFixture,
            coreChrome,
            zeroTolerance,
            baseline,
        )
        assertEquals(1, legacyIncreaseViolations.size)
        assertTrue(legacyIncreaseViolations.first().startsWith("LegacyScreen.kt raw Surface("))
    }
}
