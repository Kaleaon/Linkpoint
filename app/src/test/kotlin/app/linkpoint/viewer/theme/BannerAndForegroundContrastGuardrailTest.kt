package app.linkpoint.viewer.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import app.linkpoint.core.ActiveForegroundAlphaScanner
import app.linkpoint.viewer.ui.resolveProfileHeroBannerColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Exhaustive 128-mode (64 canonical palettes × standard & OLED void) contrast guardrail for:
 * - `ProfileScreen` hero banner gradient stops and opaque foregrounds (`displayName`, `statusLine`)
 * - All 8 audited UI contrast sites across `ProfileScreen`, `LoginScreen`, `GestureEditorDialog`,
 *   `WorldMapSimInfoCard`, `ChatScreen`, `ScriptDebugConsoleSheet`, and `MoreScreens`
 * - Static guardrail blocking unallowlisted `.copy(alpha = ...)` on active text and icon foregrounds.
 */
class BannerAndForegroundContrastGuardrailTest {

    private val auditedModes = listOf(
        "standard" to LayoutPacks.DEFAULT,
        "void" to LayoutPacks.LCARS,
    )

    @Test
    fun profileHeroBannerMeetsWcagAaAcrossAll128PaletteModes() {
        assertEquals(64, Palettes.ALL.size)
        val failures = mutableListOf<String>()

        for (palette in Palettes.ALL) {
            for ((modeName, layout) in auditedModes) {
                val scheme = buildLinkpointColorScheme(palette, layout)
                val banner = resolveProfileHeroBannerColors(scheme)
                val tag = "${palette.key}+$modeName"

                if (banner.displayNameColor.alpha < 1f) {
                    failures += "$tag: displayNameColor must be opaque (alpha=${banner.displayNameColor.alpha})"
                }
                if (banner.statusLineColor.alpha < 1f) {
                    failures += "$tag: statusLineColor must be opaque (alpha=${banner.statusLineColor.alpha})"
                }
                if (banner.gradientStops.size < 2) {
                    failures += "$tag: gradientStops must have at least 2 stops"
                    continue
                }

                // Sample every stop and dense interpolated points across the entire linear gradient.
                for (i in 0 until banner.gradientStops.lastIndex) {
                    val start = banner.gradientStops[i]
                    val end = banner.gradientStops[i + 1]
                    for (step in 0..4) {
                        val t = step / 4f
                        val bg = lerp(start, end, t)
                        val nameRatio = ColorContrast.contrastRatio(banner.displayNameColor, bg)
                        if (nameRatio < ColorContrast.WCAG_AA_TEXT) {
                            failures += "$tag: displayName contrast ${"%.2f".format(nameRatio)}:1 < 4.5:1 at segment $i t=$t"
                        }
                        val statusRatio = ColorContrast.contrastRatio(banner.statusLineColor, bg)
                        if (statusRatio < ColorContrast.WCAG_AA_TEXT) {
                            failures += "$tag: statusLine contrast ${"%.2f".format(statusRatio)}:1 < 4.5:1 at segment $i t=$t"
                        }
                    }
                }
            }
        }

        assertTrue(
            "ProfileScreen hero banner failed WCAG AA (4.5:1) across 128 palette modes:\n" +
                failures.joinToString("\n"),
            failures.isEmpty(),
        )
    }

    @Test
    fun mismatchedHeroBannerStopFailsContrastValidationOnKnownFailingPalettes() {
        val mismatchedCases = listOf(
            "royals" to LayoutPacks.LCARS,
            "amber" to LayoutPacks.DEFAULT,
        )
        for ((paletteKey, layout) in mismatchedCases) {
            val scheme = buildLinkpointColorScheme(Palettes.byKey(paletteKey), layout)
            val legacyEndStopRatio = ColorContrast.contrastRatio(
                scheme.onPrimaryContainer,
                scheme.surfaceContainerHighest,
            )
            assertTrue(
                "Expected legacy surfaceContainerHighest stop on $paletteKey to fail 4.5:1, got ${"%.2f".format(legacyEndStopRatio)}:1",
                legacyEndStopRatio < ColorContrast.WCAG_AA_TEXT,
            )

            val fixedBanner = resolveProfileHeroBannerColors(scheme)
            for (stop in fixedBanner.gradientStops) {
                val ratio = ColorContrast.contrastRatio(fixedBanner.displayNameColor, stop)
                assertTrue(
                    "Expected fixed hero banner stop on $paletteKey to meet 4.5:1, got ${"%.2f".format(ratio)}:1",
                    ratio >= ColorContrast.WCAG_AA_TEXT,
                )
            }
        }
    }

    @Test
    fun allEightAuditedUiSitesMeetWcagAaAcrossAll128PaletteModes() {
        val failures = mutableListOf<String>()

        for (palette in Palettes.ALL) {
            for ((modeName, layout) in auditedModes) {
                val cs = buildLinkpointColorScheme(palette, layout)
                val tag = "${palette.key}+$modeName"

                // 1. ProfileScreen hero banner (displayName + statusLine)
                val banner = resolveProfileHeroBannerColors(cs)
                for ((idx, stop) in banner.gradientStops.withIndex()) {
                    checkContrast(failures, "$tag ProfileScreen displayName stop[$idx]", banner.displayNameColor, stop, ColorContrast.WCAG_AA_TEXT)
                    checkContrast(failures, "$tag ProfileScreen statusLine stop[$idx]", banner.statusLineColor, stop, ColorContrast.WCAG_AA_TEXT)
                }

                // 2. LoginScreen selected favorite & recent location subtitles over selected row bg
                val loginSelectedBg = ColorContrast.blend(cs.surfaceContainerHigh, cs.primaryContainer, 0.15f)
                checkContrast(failures, "$tag LoginScreen selected subtitle", cs.onSurface, loginSelectedBg, ColorContrast.WCAG_AA_TEXT)

                // 3. GestureEditorDialog selected asset description over primaryContainer
                checkContrast(failures, "$tag GestureEditorDialog selected description", cs.onPrimaryContainer, cs.primaryContainer, ColorContrast.WCAG_AA_TEXT)

                // 4. WorldMapSimInfoCard empty map items text over card surface
                checkContrast(failures, "$tag WorldMapSimInfoCard empty items", cs.onSurfaceVariant, cs.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)

                // 5. ChatScreen historical outgoing sender header over background and historical bubble surface
                val chatHistoricalBgOnSurface = ColorContrast.blend(cs.surface, cs.primaryContainer, 0.12f)
                checkContrast(failures, "$tag ChatScreen historical outgoing header (bg)", cs.onSurfaceVariant, cs.background, ColorContrast.WCAG_AA_TEXT)
                checkContrast(failures, "$tag ChatScreen historical outgoing header (surface)", cs.onSurfaceVariant, chatHistoricalBgOnSurface, ColorContrast.WCAG_AA_TEXT)

                // 6. ScriptDebugConsoleSheet empty-state bug icon over sheet surface (3.0:1 non-text)
                checkContrast(failures, "$tag ScriptDebugConsoleSheet bug icon", cs.onSurfaceVariant, cs.surfaceContainerLow, ColorContrast.WCAG_AA_CHROME)

                // 7. MoreScreens trailing chevron icon over card surface (3.0:1 non-text)
                checkContrast(failures, "$tag MoreScreens trailing chevron", cs.onSurfaceVariant, cs.surfaceContainer, ColorContrast.WCAG_AA_CHROME)
            }
        }

        assertTrue(
            "Audited UI sites failed WCAG AA contrast across 128 palette modes:\n" +
                failures.joinToString("\n"),
            failures.isEmpty(),
        )
    }

    @Test
    fun noUnallowlistedActiveForegroundAlphaInUiComposables() {
        val uiRoot = ActiveForegroundAlphaScanner.resolveAppUiRoot()
        val violations = ActiveForegroundAlphaScanner.scanDirectory(uiRoot)

        assertTrue(
            "Unallowlisted .copy(alpha = ...) calls found on active text/icon foreground tokens under viewer/ui/:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun scannerRejectsLowAlphaActiveForegroundTokensAndAllowsDisabledBordersDividersAndSurfaceTints() {
        val sample =
            """
            package app.linkpoint.viewer.ui
            @Composable
            fun SampleScreen(cs: ColorScheme, enabled: Boolean, isSelected: Boolean) {
                // Bad: active text and icon tokens attenuated with alpha
                Text(
                    text = "Status",
                    color = cs.onPrimaryContainer.copy(alpha = 0.85f),
                )
                Text(
                    text = "Subtitle",
                    color = if (isSelected) cs.primary.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                )
                Icon(
                    imageVector = Icons.Filled.BugReport,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant.copy(alpha = 0.65f),
                )
                // Good: opaque foregrounds
                Text(text = "Ok", color = cs.onPrimaryContainer)
                Icon(imageVector = Icons.Filled.BugReport, contentDescription = null, tint = cs.onSurfaceVariant)
                // Good: disabled states
                Text(text = "Disabled", color = if (enabled) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.38f))
                Icon(imageVector = Icons.Filled.BugReport, contentDescription = null, tint = if (enabled) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.5f))
                val colors = ButtonDefaults.buttonColors(disabledContentColor = cs.onSurface.copy(alpha = 0.38f))
                // Good: borders, dividers, and surface tints
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
                HorizontalDivider(
                    thickness = 1.dp,
                    color = cs.onBackground.copy(alpha = 0.75f),
                )
                Surface(
                    color = cs.secondary.copy(alpha = 0.20f),
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.35f)),
                ) {}
                Box(modifier = Modifier.background(cs.primaryContainer.copy(alpha = 0.15f)))
                // Good: explicit inline exemption
                Text(text = "Exempt", color = cs.onSurface.copy(alpha = 0.8f)) // guardrail-allow-foreground-alpha: intentional watermark
            }
            """.trimIndent()

        val violations = ActiveForegroundAlphaScanner.scanSource("SampleScreen.kt", sample)
        assertEquals("Expected exactly 3 active foreground alpha violations, got: $violations", 3, violations.size)
        assertEquals(7, violations[0].lineNumber)
        assertEquals(11, violations[1].lineNumber)
        assertEquals(16, violations[2].lineNumber)
    }

    @Test
    fun scannerRejectsNewForegroundAlphaAddedToAllowlistedFile() {
        val tempRoot = File.createTempFile("fg_alpha_scanner_", "")
        assertTrue(tempRoot.delete())
        assertTrue(tempRoot.mkdirs())
        try {
            val target = File(tempRoot, "ClassicAppShells.kt")
            target.writeText(
                """
                package app.linkpoint.viewer.ui
                @Composable
                fun Shell(cs: ColorScheme) {
                    Text(text = "Legacy", color = cs.onPrimary.copy(alpha = 0.85f))
                    Text(text = "Regression", color = cs.onSurfaceVariant.copy(alpha = 0.75f))
                }
                """.trimIndent(),
            )
            val violations = ActiveForegroundAlphaScanner.scanDirectory(tempRoot)
            assertEquals(2, violations.size)
        } finally {
            val _ = tempRoot.deleteRecursively()
        }
    }

    private fun checkContrast(
        failures: MutableList<String>,
        label: String,
        fg: Color,
        bg: Color,
        minRatio: Double,
    ) {
        val ratio = ColorContrast.contrastRatio(fg, bg)
        if (ratio < minRatio) {
            failures += "$label: ${"%.2f".format(ratio)}:1 < ${"%.1f".format(minRatio)}:1"
        }
    }
}
