package app.linkpoint.viewer.theme

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.viewer.ui.components.shouldScrollSegmentedSubViewBar
import app.linkpoint.viewer.ui.computeAdaptiveRailWidth
import app.linkpoint.viewer.ui.shouldCollapseHeaderActions
import app.linkpoint.viewer.ui.shouldScrollCompactNavBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies the semantic Large Type typography scale across all 19 layout packs,
 * responsive layout scale-floor behavior, and the zero sub-11sp micro-label guardrail.
 */
class TypographyScaleAndMicroLabelTest {

    @Test
    fun largeTypeScaleAppliesAcrossAllLayoutPacks() {
        assertTrue("Expected at least 19 layout packs", LayoutPacks.ALL.size >= 19)
        for (pack in LayoutPacks.ALL) {
            val large = LayoutPacks.typographyFor(pack, largeTypeEnabled = true)
            assertEquals("${pack.key} labelSmall", 14.sp, large.labelSmall.fontSize)
            assertEquals("${pack.key} bodyMedium", 18.sp, large.bodyMedium.fontSize)
            assertEquals("${pack.key} bodyLarge", 18.sp, large.bodyLarge.fontSize)
            assertEquals("${pack.key} titleLarge", 22.sp, large.titleLarge.fontSize)
            assertEquals("${pack.key} headlineLarge", 32.sp, large.headlineLarge.fontSize)
            assertEquals("${pack.key} displayLarge", 36.sp, large.displayLarge.fontSize)

            // Line heights for body and small labels stay near ~1.6x for readability.
            assertTrue(
                "${pack.key} bodyLarge lineHeight should be >= 1.55x fontSize",
                large.bodyLarge.lineHeight.value / large.bodyLarge.fontSize.value >= 1.55f,
            )
            assertTrue(
                "${pack.key} labelSmall lineHeight should be >= 1.5x fontSize",
                large.labelSmall.lineHeight.value / large.labelSmall.fontSize.value >= 1.5f,
            )

            // Pack-specific font families are preserved in Large Type mode.
            assertEquals(pack.displayFontFamily, large.headlineLarge.fontFamily)
            assertEquals(pack.bodyFontFamily, large.bodyLarge.fontFamily)
            assertEquals(pack.bodyFontFamily, large.labelSmall.fontFamily)
        }
    }

    @Test
    fun defaultTypeScalePreservesMaterial3BaselinesAcrossAllLayoutPacks() {
        for (pack in LayoutPacks.ALL) {
            val defaultType = LayoutPacks.typographyFor(pack, largeTypeEnabled = false)
            assertTrue(
                "${pack.key} default labelSmall must be >= 11.sp",
                defaultType.labelSmall.fontSize.value >= 11f,
            )
            assertEquals("${pack.key} default bodyLarge", 16.sp, defaultType.bodyLarge.fontSize)
            assertEquals(pack.displayFontFamily, defaultType.headlineMedium.fontFamily)
            assertEquals(pack.bodyFontFamily, defaultType.bodyMedium.fontFamily)
        }
    }

    @Test
    fun flagshipPacksPreserveDistinctBundledOflFontsUnderDefaultAndLargeType() {
        val flagshipExpectations = listOf(
            Triple(LayoutPacks.LCARS, PackFontRegistry.ANTONIO, PackFontRegistry.NUNITO_SANS),
            Triple(LayoutPacks.RULE_RAIL, PackFontRegistry.JOST, PackFontRegistry.JOST),
            Triple(LayoutPacks.PRESS, PackFontRegistry.JOST, PackFontRegistry.SOURCE_SERIF_4),
            Triple(LayoutPacks.PIP_BOY, PackFontRegistry.SHARE_TECH_MONO, PackFontRegistry.SHARE_TECH_MONO),
            Triple(LayoutPacks.TERMINAL, PackFontRegistry.JETBRAINS_MONO, PackFontRegistry.JETBRAINS_MONO),
        )

        for ((pack, expectedDisplay, expectedBody) in flagshipExpectations) {
            assertEquals("${pack.key} displayFontFamily", expectedDisplay, pack.displayFontFamily)
            assertEquals("${pack.key} bodyFontFamily", expectedBody, pack.bodyFontFamily)
            assertNotEquals(FontFamily.SansSerif, pack.displayFontFamily)
            assertNotEquals(FontFamily.Monospace, pack.displayFontFamily)
            assertNotEquals(FontFamily.Serif, pack.bodyFontFamily)
            assertNotEquals(FontFamily.SansSerif, pack.bodyFontFamily)
            assertNotEquals(FontFamily.Monospace, pack.bodyFontFamily)

            val defaultType = LayoutPacks.typographyFor(pack, largeTypeEnabled = false)
            val largeType = LayoutPacks.typographyFor(pack, largeTypeEnabled = true)
            assertEquals(expectedDisplay, defaultType.displayLarge.fontFamily)
            assertEquals(expectedDisplay, largeType.displayLarge.fontFamily)
            assertEquals(expectedDisplay, largeType.titleLarge.fontFamily)
            assertEquals(expectedBody, defaultType.bodyLarge.fontFamily)
            assertEquals(expectedBody, largeType.bodyLarge.fontFamily)
            assertEquals(expectedBody, largeType.labelSmall.fontFamily)
        }

        // Expressive pairs stay distinct from one another (e.g. Pip-Boy vs Terminal, LCARS vs Art Deco).
        assertNotEquals(LayoutPacks.PIP_BOY.displayFontFamily, LayoutPacks.TERMINAL.displayFontFamily)
        assertNotEquals(LayoutPacks.LCARS.displayFontFamily, LayoutPacks.RULE_RAIL.displayFontFamily)
        assertNotEquals(LayoutPacks.LCARS.displayFontFamily, LayoutPacks.LCARS.bodyFontFamily)
        assertNotEquals(LayoutPacks.PRESS.displayFontFamily, LayoutPacks.PRESS.bodyFontFamily)
    }

    @Test
    fun effectiveFontScaleAndResponsiveGuardsRespondToLargeTypeAtDefaultOsScale() {
        assertEquals(1.0f, effectiveFontScale(1.0f, largeTypeEnabled = false), 0.0001f)
        assertEquals(1.35f, effectiveFontScale(1.0f, largeTypeEnabled = true), 0.0001f)
        assertEquals(1.5f, effectiveFontScale(1.5f, largeTypeEnabled = true), 0.0001f)

        // At 1.0x OS fontScale on a wide viewport, Large Type enables scrolling, rail widening, and header collapse.
        assertFalse(shouldScrollCompactNavBar(windowWidthDp = 412.dp, fontScale = 1.0f, largeTypeEnabled = false))
        assertTrue(shouldScrollCompactNavBar(windowWidthDp = 412.dp, fontScale = 1.0f, largeTypeEnabled = true))

        assertFalse(shouldCollapseHeaderActions(screenWidthDp = 480, fontScale = 1.0f, largeTypeEnabled = false))
        assertTrue(shouldCollapseHeaderActions(screenWidthDp = 480, fontScale = 1.0f, largeTypeEnabled = true))

        assertFalse(
            shouldScrollSegmentedSubViewBar(
                entryCount = 2,
                explicitScrollable = false,
                segStyle = SegStyle.FILL,
                windowWidthDp = 480.dp,
                fontScale = 1.0f,
                largeTypeEnabled = false,
            ),
        )
        assertTrue(
            shouldScrollSegmentedSubViewBar(
                entryCount = 2,
                explicitScrollable = false,
                segStyle = SegStyle.FILL,
                windowWidthDp = 480.dp,
                fontScale = 1.0f,
                largeTypeEnabled = true,
            ),
        )

        val defaultRail = computeAdaptiveRailWidth(
            baseWidth = 80.dp,
            fontScale = 1.0f,
            windowWidthDp = 840.dp,
            largeTypeEnabled = false,
        )
        val largeRail = computeAdaptiveRailWidth(
            baseWidth = 80.dp,
            fontScale = 1.0f,
            windowWidthDp = 840.dp,
            largeTypeEnabled = true,
        )
        assertEquals(80.dp, defaultRail)
        assertEquals(108.dp, largeRail)
    }

    @Test
    fun noHardcodedSub11SpFontSizeLiteralsRemainInUiSources() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui"),
        )
        val uiRoot = candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate viewer/ui directory from ${File(".").absolutePath}")

        val fontSizeRegex = Regex("""fontSize\s*=\s*(\d+(?:\.\d+)?)\.sp""")
        val violations = mutableListOf<String>()

        uiRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                file.readLines().forEachIndexed { index, line ->
                    fontSizeRegex.findAll(line).forEach { match ->
                        val size = match.groupValues[1].toDouble()
                        if (size < 11.0) {
                            violations += "${file.relativeTo(uiRoot).path}:${index + 1}: ${line.trim()}"
                        }
                    }
                }
            }

        assertTrue(
            "Found hardcoded sub-11sp fontSize overrides in viewer/ui:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }
}
