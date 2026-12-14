package app.linkpoint.viewer.ui

import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.SegStyle
import app.linkpoint.viewer.ui.components.shouldScrollSegmentedSubViewBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Behavioral and structural contract tests verifying font-scale-adaptive shell navigation bars,
 * proportional wide-screen rail width scaling, auto-scrolling segmented sub-view bars,
 * focus/selection bring-into-view wiring, and minimum-height chrome containers (WCAG 2.2
 * SC 1.4.4 Resize Text & SC 1.4.10 Reflow).
 */
class FontScaleAdaptiveShellTest {
    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(4) {
            if (File(dir, "app/src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").exists()) return dir
            dir = dir.parentFile ?: return dir
        }
        return File(".")
    }

    private fun uiFile(relativePath: String): String = File(repoRoot(), "app/src/main/kotlin/app/linkpoint/viewer/ui/$relativePath").readText()

    private fun sliceFunction(
        src: String,
        signature: String,
    ): String {
        val start = src.indexOf(signature)
        assertTrue("Expected function $signature to exist", start >= 0)
        val bodyStart = src.indexOf('{', start)
        assertTrue("Expected opening brace for $signature", bodyStart >= 0)
        var depth = 0
        var idx = bodyStart
        while (idx < src.length) {
            when (src[idx]) {
                '{' -> depth++

                '}' -> {
                    depth--
                    if (depth == 0) return src.substring(start, idx + 1)
                }
            }
            idx++
        }
        error("Unclosed function body for $signature")
    }

    @Test
    fun shouldScrollCompactNavBar_triggersOnLargeFontOrNarrowWidth() {
        // Default layout preserved on standard viewports at <= 1.3f font scale
        assertFalse(shouldScrollCompactNavBar(windowWidthDp = 360.dp, fontScale = 1.0f))
        assertFalse(shouldScrollCompactNavBar(windowWidthDp = 412.dp, fontScale = 1.0f))
        assertFalse(shouldScrollCompactNavBar(windowWidthDp = 360.dp, fontScale = 1.3f))
        assertFalse(shouldScrollCompactNavBar(windowWidthDp = 840.dp, fontScale = 1.3f))

        // Triggers when fontScale > 1.3f
        assertTrue(shouldScrollCompactNavBar(windowWidthDp = 412.dp, fontScale = 1.31f))
        assertTrue(shouldScrollCompactNavBar(windowWidthDp = 412.dp, fontScale = 1.5f))
        assertTrue(shouldScrollCompactNavBar(windowWidthDp = 412.dp, fontScale = 2.0f))
        assertTrue(shouldScrollCompactNavBar(windowWidthDp = 840.dp, fontScale = 2.0f))

        // Triggers when windowWidthDp < 360.dp
        assertTrue(shouldScrollCompactNavBar(windowWidthDp = 359.dp, fontScale = 1.0f))
        assertTrue(shouldScrollCompactNavBar(windowWidthDp = 320.dp, fontScale = 1.0f))
        assertTrue(shouldScrollCompactNavBar(windowWidthDp = 320.dp, fontScale = 2.0f))
    }

    @Test
    fun shouldScrollCompactNavBar_sharesLargeFontThresholdWithHeaderActions() {
        val scales = listOf(0.85f, 1.0f, 1.3f, 1.31f, 1.5f, 2.0f)
        for (s in scales) {
            assertEquals(
                "Large font-scale threshold mismatch at fontScale=$s",
                shouldCollapseHeaderActions(screenWidthDp = 600, fontScale = s),
                shouldScrollCompactNavBar(screenWidthDp = 600, fontScale = s),
            )
        }
    }

    @Test
    fun computeAdaptiveRailWidth_scalesProportionallyAndRespectsCaps() {
        // Never shrinks below baseWidth at small/default font scales
        assertEquals(72.dp, computeAdaptiveRailWidth(baseWidth = 72.dp, fontScale = 0.85f, windowWidthDp = 840.dp))
        assertEquals(72.dp, computeAdaptiveRailWidth(baseWidth = 72.dp, fontScale = 1.0f, windowWidthDp = 840.dp))

        // Proportional scaling on wide screen below 148.dp cap
        assertEquals(102.dp, computeAdaptiveRailWidth(baseWidth = 68.dp, fontScale = 1.5f, windowWidthDp = 840.dp))
        assertEquals(114.dp, computeAdaptiveRailWidth(baseWidth = 76.dp, fontScale = 1.5f, windowWidthDp = 840.dp))
        assertEquals(132.dp, computeAdaptiveRailWidth(baseWidth = 88.dp, fontScale = 1.5f, windowWidthDp = 840.dp))

        // Capped at 148.dp on wide screen at 200% font scale
        assertEquals(148.dp, computeAdaptiveRailWidth(baseWidth = 88.dp, fontScale = 2.0f, windowWidthDp = 840.dp))
        assertEquals(148.dp, computeAdaptiveRailWidth(baseWidth = 96.dp, fontScale = 2.0f, windowWidthDp = 840.dp))
        assertEquals(148.dp, computeAdaptiveRailWidth(baseWidth = 124.dp, fontScale = 2.0f, windowWidthDp = 840.dp))

        // Capped at 35% of viewport width on narrow 320.dp screen (320 * 0.35 = 112.dp)
        assertEquals(112.dp, computeAdaptiveRailWidth(baseWidth = 68.dp, fontScale = 2.0f, windowWidthDp = 320.dp))
        assertEquals(112.dp, computeAdaptiveRailWidth(baseWidth = 78.dp, fontScale = 2.0f, windowWidthDp = 320.dp))

        // Base width is preserved if viewport 35% cap is narrower than baseWidth
        assertEquals(124.dp, computeAdaptiveRailWidth(baseWidth = 124.dp, fontScale = 2.0f, windowWidthDp = 320.dp))
    }

    @Test
    fun shouldScrollSegmentedSubViewBar_autoScrollsOnLargeFontOrNarrowWidthEvenForFewEntries() {
        // Default layout preserved for <= 3 entries at default scale & standard width
        assertFalse(
            shouldScrollSegmentedSubViewBar(
                entryCount = 2,
                explicitScrollable = false,
                segStyle = SegStyle.FILL,
                windowWidthDp = 412.dp,
                fontScale = 1.0f,
            ),
        )
        assertFalse(
            shouldScrollSegmentedSubViewBar(
                entryCount = 3,
                explicitScrollable = false,
                segStyle = SegStyle.TEXT,
                windowWidthDp = 360.dp,
                fontScale = 1.3f,
            ),
        )

        // Auto-scrolls at 200% font scale even for 2 or 3 entries
        assertTrue(
            shouldScrollSegmentedSubViewBar(
                entryCount = 2,
                explicitScrollable = false,
                segStyle = SegStyle.FILL,
                windowWidthDp = 412.dp,
                fontScale = 2.0f,
            ),
        )
        assertTrue(
            shouldScrollSegmentedSubViewBar(
                entryCount = 3,
                explicitScrollable = false,
                segStyle = SegStyle.TEXT,
                windowWidthDp = 412.dp,
                fontScale = 2.0f,
            ),
        )

        // Auto-scrolls on 320dp screen width even for 2 or 3 entries
        assertTrue(
            shouldScrollSegmentedSubViewBar(
                entryCount = 2,
                explicitScrollable = false,
                segStyle = SegStyle.FILL,
                windowWidthDp = 320.dp,
                fontScale = 1.0f,
            ),
        )
        assertTrue(
            shouldScrollSegmentedSubViewBar(
                entryCount = 3,
                explicitScrollable = false,
                segStyle = SegStyle.TEXT,
                windowWidthDp = 320.dp,
                fontScale = 1.0f,
            ),
        )

        // Explicit scrollable, > 3 entries, or PIVOT always scrolls
        assertTrue(
            shouldScrollSegmentedSubViewBar(
                entryCount = 2,
                explicitScrollable = true,
                segStyle = SegStyle.FILL,
                windowWidthDp = 840.dp,
                fontScale = 1.0f,
            ),
        )
        assertTrue(
            shouldScrollSegmentedSubViewBar(
                entryCount = 4,
                explicitScrollable = false,
                segStyle = SegStyle.FILL,
                windowWidthDp = 840.dp,
                fontScale = 1.0f,
            ),
        )
        assertTrue(
            shouldScrollSegmentedSubViewBar(
                entryCount = 2,
                explicitScrollable = false,
                segStyle = SegStyle.PIVOT,
                windowWidthDp = 840.dp,
                fontScale = 1.0f,
            ),
        )
    }

    @Test
    fun adaptiveCompactNavBar_wiresBringIntoViewOnSelectionAndFocusAndKeepsA11yContracts() {
        val primitives = uiFile("ShellChromePrimitives.kt")
        val navBarFn = sliceFunction(primitives, "internal fun <T> AdaptiveCompactNavBar(")

        assertTrue(navBarFn.contains("rememberShouldScrollCompactNavBar()"))
        assertTrue(navBarFn.contains("BringIntoViewRequester()"))
        assertTrue(navBarFn.contains("LaunchedEffect(isSelected, isScrollable)"))
        assertTrue(navBarFn.contains(".bringIntoViewRequester(bringIntoViewRequester)"))
        assertTrue(navBarFn.contains(".onFocusChanged"))
        assertTrue(navBarFn.contains(".selectableGroup()"))
        assertTrue(navBarFn.contains("minHeight = 48.dp"))
    }

    @Test
    fun themedSegmentedSubViewBar_wiresSharedThresholdAndBringIntoView() {
        val src = uiFile("components/ThemedSegmentedSubViewBar.kt")

        assertTrue(src.contains("rememberShouldScrollCompactNavBar()"))
        assertTrue(src.contains("BringIntoViewRequester()"))
        assertTrue(src.contains("LaunchedEffect(selected, useScroll)"))
        assertTrue(src.contains(".bringIntoViewRequester(bringIntoViewRequester)"))
        assertTrue(src.contains(".onFocusChanged"))
        assertTrue(src.contains("subview_tab_"))
    }

    @Test
    fun allCompactShellBars_adoptAdaptiveCompactNavBarAndM3ExpressiveSwitches() {
        val root = uiFile("Root.kt")
        val canonical = uiFile("CanonicalPackShells.kt")
        val design = uiFile("DesignPackShells.kt")
        val classic = uiFile("ClassicAppShells.kt")

        val expectedCompactBarShells =
            listOf(
                root to "private fun PolishedGlassShell(",
                root to "private fun TerminalWireframeShell(",
                root to "private fun MetroPivotShell(",
                root to "private fun PressEditorialShell(",
                root to "private fun OrbitalHudShell(",
                root to "private fun CompactDockShell(",
                canonical to "internal fun BrutalistShell(",
                canonical to "internal fun SkeuomorphShell(",
                design to "internal fun PipBoyConsoleShell(",
                design to "internal fun StargateCommandShell(",
                design to "internal fun LiquidGlassShell(",
                design to "internal fun M3ExpressiveShell(",
                classic to "internal fun WinampClassicShell(",
                classic to "internal fun Win95ClassicShell(",
                classic to "internal fun FrutigerAeroShell(",
                classic to "internal fun PspXmbShell(",
                classic to "internal fun MacAquaShell(",
            )

        for ((src, sig) in expectedCompactBarShells) {
            val body = sliceFunction(src, sig)
            assertTrue(
                "$sig must use AdaptiveCompactNavBar for compact/horizontal navigation",
                body.contains("AdaptiveCompactNavBar("),
            )
        }

        val m3Body = sliceFunction(design, "internal fun M3ExpressiveShell(")
        assertTrue(
            "M3ExpressiveShell must check rememberShouldScrollCompactNavBar()",
            m3Body.contains("rememberShouldScrollCompactNavBar()"),
        )
        assertTrue(
            "M3ExpressiveShell must preserve NavigationBar at default scale",
            m3Body.contains("NavigationBar("),
        )
    }

    @Test
    fun winampTitlebarAndLcarsLowerSpine_useDefaultMinSizeInsteadOfFixedHeight() {
        val classic = uiFile("ClassicAppShells.kt")
        val winamp = sliceFunction(classic, "internal fun WinampClassicShell(")
        assertFalse(
            "Winamp titlebar must not clamp text container to fixed .height(22.dp)",
            winamp.contains(".height(22.dp)"),
        )
        assertFalse(
            "Winamp titlebar button must not clamp glyph to fixed .size(14.dp)",
            winamp.contains(".size(14.dp)"),
        )
        assertTrue(
            "Winamp titlebar must use defaultMinSize(minHeight = 22.dp)",
            winamp.contains("defaultMinSize(minHeight = 22.dp)"),
        )
        assertTrue(
            "Winamp titlebar button must use defaultMinSize(minWidth = 14.dp, minHeight = 14.dp)",
            winamp.contains("defaultMinSize(minWidth = 14.dp, minHeight = 14.dp)"),
        )

        val root = uiFile("Root.kt")
        val lcars = sliceFunction(root, "private fun LcarsSplitFrameShell(")
        assertFalse(
            "LCARS lower spine fill block must not clamp text container to fixed .height(22.dp)",
            lcars.contains(".height(22.dp)"),
        )
        assertTrue(
            "LCARS lower spine fill block must use defaultMinSize(minHeight = 22.dp)",
            lcars.contains("defaultMinSize(minHeight = 22.dp)"),
        )
    }

    @Test
    fun allShellRails_useAdaptiveWidthAndAllowTwoLineWrapping() {
        val root = uiFile("Root.kt")
        val canonical = uiFile("CanonicalPackShells.kt")
        val design = uiFile("DesignPackShells.kt")
        val classic = uiFile("ClassicAppShells.kt")

        val shellsWithAdaptiveRails =
            listOf(
                root to "private fun TerminalWireframeShell(",
                root to "private fun LcarsSplitFrameShell(",
                root to "private fun RuleAndRailShell(",
                root to "private fun PressEditorialShell(",
                root to "private fun OrbitalHudShell(",
                root to "private fun CompactDockShell(",
                canonical to "internal fun SwissGridShell(",
                canonical to "internal fun BrutalistShell(",
                canonical to "internal fun SkeuomorphShell(",
                canonical to "internal fun CyberpunkShell(",
                design to "internal fun PipBoyConsoleShell(",
                design to "internal fun StargateCommandShell(",
                design to "internal fun LiquidGlassShell(",
                classic to "internal fun WinampClassicShell(",
                classic to "internal fun Win95ClassicShell(",
                classic to "internal fun FrutigerAeroShell(",
                classic to "internal fun PspXmbShell(",
                classic to "internal fun MacAquaShell(",
            )

        for ((src, sig) in shellsWithAdaptiveRails) {
            val body = sliceFunction(src, sig)
            assertTrue(
                "$sig must use baseWidth or rememberAdaptiveRailWidth for its rail",
                body.contains("baseWidth =") || body.contains("rememberAdaptiveRailWidth("),
            )
            assertTrue(
                "$sig rail labels must allow 2 lines",
                body.contains("maxLines = 2") ||
                    (sig.contains("WinampClassicShell") && sliceFunction(classic, "private fun WinampTransportTabButton(").contains("if (useRailLabel) 2 else 1")),
            )
        }

        // Material 3 NavigationRail shells natively size width and wrap labels to 2 lines
        for ((src, sig) in listOf(root to "private fun PolishedGlassShell(", design to "internal fun M3ExpressiveShell(")) {
            val body = sliceFunction(src, sig)
            assertTrue("$sig must allow maxLines = 2 on rail labels", body.contains("maxLines = 2"))
            assertTrue("$sig must enable softWrap = true on rail labels", body.contains("softWrap = true"))
        }
    }
}
