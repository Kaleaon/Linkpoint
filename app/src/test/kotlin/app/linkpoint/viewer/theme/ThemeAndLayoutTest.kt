package app.linkpoint.viewer.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Typography
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.ui.components.activeAccentForeground
import app.linkpoint.viewer.ui.components.hudChipActiveBorderColor
import app.linkpoint.viewer.ui.components.hudChipActiveCueThickness
import app.linkpoint.viewer.ui.components.hudChipBorderColor
import app.linkpoint.viewer.ui.components.hudChipColors
import app.linkpoint.viewer.ui.components.panelChromeStyle
import app.linkpoint.viewer.ui.components.panelHeaderColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Exhaustive JVM verification of Linkpoint's orthogonal theming & layout pack matrix:
 * 62 Ktheme palettes × 21 layout packs = 1,302 combinations (43 build-time generated
 * canonical linkpoint-design palettes + 19 Android extension palettes; 13 canonical
 * layout packs + 8 Android extension layout packs).
 */
class ThemeAndLayoutTest {

    private val requiredPaletteTokens = listOf(
        "bg", "surf", "surf2", "ink", "ink2",
        "pri", "onpri", "priC", "onpriC",
        "sec", "onsec", "sec2",
        "bdg", "onbdg", "info", "outv",
        "ok", "err", "warn",
        "sky1", "sky2", "gnd", "gnd2",
    )

    private val originalPaletteKeys = setOf(
        "ink", "lcars", "metro", "aero", "navy", "paper", "deco", "noir",
        "emerald", "amber", "crimson", "nouveau", "aurora", "burgundy", "calm",
        "charcoal", "deep", "forest", "rose", "royalb", "royals", "slatec",
        "slateg", "solarpunk",
    )

    private val originalLayoutKeys = setOf(
        "polished",
        "terminal",
        "lcars",
        "metro",
        "rule_rail",
        "press",
    )

    @Test
    fun allPalettesHaveUniqueKeysPreserveOriginalsAndCompleteTokens() {
        assertEquals(45, CanonicalPalettes.ALL.size)
        assertEquals(19, AndroidExtensionPalettes.ALL.size)
        assertEquals(64, Palettes.ALL.size)
        val keys = Palettes.ALL.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(
            "All 24 original palettes must remain preserved",
            keys.toSet().containsAll(originalPaletteKeys),
        )
        assertTrue(
            "All newly added canonical palettes including lcars_blue and metro_magenta must be registered",
            keys.toSet().containsAll(
                setOf("vaporwave", "retro_os", "cassette", "bauhaus", "midcentury", "vaulttec", "lcars_blue", "metro_magenta"),
            ),
        )

        for (palette in Palettes.ALL) {
            for (token in requiredPaletteTokens) {
                assertTrue(
                    "Palette '${palette.key}' missing required token '$token'",
                    palette.c.containsKey(token),
                )
            }
            assertEquals(palette.key, Palettes.byKey(palette.key).key)
        }
        assertEquals("pipboy_green", Palettes.resolveKey("pipboy"))
        assertEquals("pipboy_green", Palettes.resolveKey("pipboy_green"))
        assertEquals("lcars_blue", Palettes.resolveKey("lcars-blue"))
        assertEquals("metro_magenta", Palettes.resolveKey("metro-magenta"))
        assertEquals("pipboy_green", Palettes.byKey("pipboy").key)
        assertEquals("lcars_blue", Palettes.byKey("lcars-blue").key)
        assertEquals("metro_magenta", Palettes.byKey("metro-magenta").key)
        assertEquals(PaletteFamily.CONSOLE_AMBER, Palettes.byKey("lcars_blue").family())
        assertEquals(PaletteFamily.TERMINAL_NEON, Palettes.byKey("metro_magenta").family())
        assertTrue("Expected all 41 hyphenated Ktheme palette aliases + pipboy", Palettes.ALIASES.size >= 42)
        for ((alias, target) in Palettes.ALIASES) {
            assertEquals("Palette alias '$alias' must resolve to '$target'", target, Palettes.resolveKey(alias))
        }
        assertEquals(Palettes.ALL.first().key, Palettes.byKey("nonexistent").key)
        assertEquals(Palettes.ALL.first().key, Palettes.byKey(null).key)
    }

    /**
     * Design D206 (W1): warn/sec2/info lifted together on 7 palettes so raw
     * warn-on-surf2 reaches >= 4.55:1, plus the D127 aero/solarpunk pri escapes
     * (pri darkened, onpri white) folded into D206. Pins the exact post-D206
     * token values from docs/index.html PALETTES so a later re-sync cannot
     * silently drift them back; the contrast asserts are the design's own bar.
     * onwarn is not expressible here: PaletteDef carries no onwarn token.
     */
    @Test
    fun d206WarnOnSurf2LiftAndPriEscapes() {
        val expected = mapOf(
            "aero" to mapOf("pri" to 0xFF12729FL, "onpri" to 0xFFFFFFFFL),
            "nouveau" to mapOf("sec2" to 0xFF8C502FL, "info" to 0xFF8C502FL, "warn" to 0xFF8C502FL),
            "calm" to mapOf("sec2" to 0xFF506E87L, "info" to 0xFF506E87L, "warn" to 0xFF506E87L),
            "forest" to mapOf("sec2" to 0xFFA4B99DL, "info" to 0xFFA4B99DL, "warn" to 0xFFA4B99DL),
            "rose" to mapOf("sec2" to 0xFFCDB0B0L, "info" to 0xFFCDB0B0L, "warn" to 0xFFCDB0B0L),
            "slatec" to mapOf("sec2" to 0xFF92BCCBL, "info" to 0xFF92BCCBL, "warn" to 0xFF92BCCBL),
            "slateg" to mapOf("sec2" to 0xFFACB7C1L, "info" to 0xFFACB7C1L, "warn" to 0xFFACB7C1L),
            "solarpunk" to mapOf("pri" to 0xFF1D7B43L, "onpri" to 0xFFFFFFFFL, "sec2" to 0xFF90630DL, "info" to 0xFF90630DL, "warn" to 0xFF90630DL),
        )
        for ((key, tokens) in expected) {
            val palette = Palettes.byKey(key)
            assertEquals(key, palette.key)
            for ((token, value) in tokens) {
                assertEquals("D206: $key $token", value, palette.c.getValue(token))
            }
        }

        // D206's own bar: the 7 lifted palettes reach warn-on-surf2 >= 4.55:1.
        val liftedKeys = listOf("nouveau", "calm", "forest", "rose", "slatec", "slateg", "solarpunk")
        for (key in liftedKeys) {
            val palette = Palettes.byKey(key)
            assertContrast(
                "D206: $key warn vs surf2",
                Color(palette.c.getValue("warn")),
                Color(palette.c.getValue("surf2")),
                4.55,
            )
        }

        // D127 pri escapes folded into D206: pri readable on bg, onpri white (pinned above).
        for (key in listOf("aero", "solarpunk")) {
            val palette = Palettes.byKey(key)
            assertContrast(
                "D206: $key pri vs bg",
                Color(palette.c.getValue("pri")),
                Color(palette.c.getValue("bg")),
                ColorContrast.WCAG_AA_TEXT,
            )
        }
    }

    @Test
    fun allLayoutPacksHaveUniqueKeysPreserveOriginalsDistinctChromeAndValidLookup() {
        assertEquals(14, CanonicalLayoutPacks.ALL.size)
        assertEquals(7, AndroidExtensionLayoutPacks.ALL.size)
        assertEquals(21, LayoutPacks.ALL.size)
        val layoutKeys = LayoutPacks.ALL.map { it.key }.toSet()
        assertEquals(21, layoutKeys.size)
        assertEquals(21, LayoutPacks.ALL.map { it.navChrome }.toSet().size)
        assertTrue(
            "All 6 original layout packs must remain preserved",
            layoutKeys.containsAll(originalLayoutKeys),
        )
        assertTrue(
            "All 8 linkpoint-design canonical non-original layout packs must be present",
            layoutKeys.containsAll(
                setOf(
                    "pipboy",
                    "stargate",
                    "liquid_glass",
                    "m3_expressive",
                    "swiss",
                    "brutalist",
                    "skeuomorph",
                    "cyberpunk",
                ),
            ),
        )
        assertTrue(
            "All 5 classic app skin layout packs must be present",
            layoutKeys.containsAll(setOf("winamp", "win95", "frutiger_aero", "psp_xmb", "mac_aqua")),
        )

        for (pack in LayoutPacks.ALL) {
            assertEquals(pack, LayoutPacks.byKey(pack.key))
            val shapes = LayoutPacks.shapesFor(pack)
            val typography = LayoutPacks.typographyFor(pack)
            assertEquals(pack.displayFontFamily, typography.headlineMedium.fontFamily)
            assertEquals(pack.bodyFontFamily, typography.bodyMedium.fontFamily)
            assertEquals(shapes.small, shapes.extraSmall)
        }
        assertEquals(LayoutPacks.RULE_RAIL, LayoutPacks.byKey("art_deco"))
        assertEquals(LayoutPacks.RULE_RAIL, LayoutPacks.byKey("art-deco"))
        assertEquals(LayoutPacks.LIQUID_GLASS, LayoutPacks.byKey("modern_glass"))
        assertEquals(LayoutPacks.LIQUID_GLASS, LayoutPacks.byKey("modern-glass"))
        assertEquals(LayoutPacks.M3_EXPRESSIVE, LayoutPacks.byKey("material3"))
        assertEquals(LayoutPacks.WIN95, LayoutPacks.byKey("retro_os"))
        assertEquals(LayoutPacks.WIN95, LayoutPacks.byKey("retro-os"))
        assertEquals(LayoutPacks.FRUTIGER_AERO, LayoutPacks.byKey("frutiger-aero"))
        assertEquals(LayoutPacks.METRO, LayoutPacks.byKey("windows-phone-metro"))
        assertEquals(LayoutPacks.TERMINAL, LayoutPacks.byKey("ink-terminal-modern"))
        // Saved user preference keys remain backward-compatible
        assertEquals("win95", LayoutPacks.resolveKey("win95"))
        assertEquals("liquid_glass", LayoutPacks.resolveKey("liquid_glass"))
        assertEquals("rule_rail", LayoutPacks.resolveKey("rule_rail"))
        assertEquals("m3_expressive", LayoutPacks.resolveKey("m3_expressive"))
        assertEquals("win95", LayoutPacks.resolveKey("retro-os"))
        assertEquals("frutiger_aero", LayoutPacks.resolveKey("frutiger-aero"))
        assertEquals("liquid_glass", LayoutPacks.resolveKey("modern-glass"))
        for ((alias, target) in LayoutPacks.ALIASES) {
            assertEquals("Layout alias '$alias' must resolve to '$target'", target, LayoutPacks.resolveKey(alias))
        }
        assertEquals(LayoutPacks.DEFAULT, LayoutPacks.byKey("unknown"))
        assertEquals(LayoutPacks.DEFAULT, LayoutPacks.byKey(null))
    }

    @Test
    fun canonicalLayoutTokenFixesAndPaletteHexReconciliation() {
        // Canonical layout token fixes
        assertEquals(0.dp, LayoutPacks.RULE_RAIL.cornerSmall)
        assertEquals(0.dp, LayoutPacks.RULE_RAIL.cornerMedium)
        assertEquals(0.dp, LayoutPacks.RULE_RAIL.cornerLarge)
        assertEquals(FontFamily.Serif, LayoutPacks.PRESS.bodyFontFamily)

        // Canonical display names for newly registered packs
        assertEquals("Swiss Grid", LayoutPacks.SWISS.name)
        assertEquals("Brutalist", LayoutPacks.BRUTALIST.name)
        assertEquals("Skeuomorph", LayoutPacks.SKEUOMORPH.name)
        assertEquals("Cyberpunk", LayoutPacks.CYBERPUNK.name)

        // Reconciled canonical hex values for previously drifted palettes
        val lcars = Palettes.byKey("lcars")
        assertEquals(0xFF000000L, lcars.c.getValue("bg"))
        assertEquals(0xFF1C132AL, lcars.c.getValue("surf"))
        assertEquals(0xFFFF9900L, lcars.c.getValue("pri"))
        assertEquals(0xFFCC6699L, lcars.c.getValue("sec"))

        val metro = Palettes.byKey("metro")
        assertEquals(0xFF000000L, metro.c.getValue("bg"))
        assertEquals(0xFF0F0F0FL, metro.c.getValue("surf"))
        assertEquals(0xFF00AEEFL, metro.c.getValue("pri"))
        assertEquals(0xFF9DB2C4L, metro.c.getValue("sec"))

        val pipboy = Palettes.byKey("pipboy_green")
        assertEquals(0xFF021207L, pipboy.c.getValue("bg"))
        assertEquals(0xFF062613L, pipboy.c.getValue("surf"))
        assertEquals(0xFF2BFF6AL, pipboy.c.getValue("pri"))
        assertEquals(0xFFA8FFBEL, pipboy.c.getValue("ink"))

        val paper = Palettes.byKey("paper")
        assertEquals(0xFFF0F0EBL, paper.c.getValue("bg"))
        assertEquals(0xFFFAF9F6L, paper.c.getValue("surf"))
        assertEquals(0xFF2C2C2CL, paper.c.getValue("pri"))
        assertEquals(0xFF2C2C2CL, paper.c.getValue("ink"))

        // Canonical family assignments for newly added palettes
        assertEquals(PaletteFamily.TERMINAL_NEON, Palettes.byKey("vaporwave").family())
        assertEquals(PaletteFamily.TERMINAL_NEON, Palettes.byKey("retro_os").family())
        assertEquals(PaletteFamily.CONSOLE_AMBER, Palettes.byKey("cassette").family())
        assertEquals(PaletteFamily.DAYLIGHT, Palettes.byKey("bauhaus").family())
        assertEquals(PaletteFamily.DAYLIGHT, Palettes.byKey("midcentury").family())
        assertEquals(PaletteFamily.CONSOLE_AMBER, Palettes.byKey("vaulttec").family())
    }

    @Test
    fun explicitM3SurfaceTokensResolveWhenDefinedAndFallbackWhenAbsent() {
        for (palette in CanonicalPalettes.ALL) {
            assertNotNull("${palette.key} missing surfaceDim", palette.surfaceDim)
            assertNotNull("${palette.key} missing surfaceContainerLowest", palette.surfaceContainerLowest)
            assertNotNull("${palette.key} missing surfaceContainerLow", palette.surfaceContainerLow)
            assertNotNull("${palette.key} missing surfaceContainer", palette.surfaceContainer)
            assertNotNull("${palette.key} missing surfaceContainerHigh", palette.surfaceContainerHigh)
            assertNotNull("${palette.key} missing surfaceContainerHighest", palette.surfaceContainerHighest)
            assertNotNull("${palette.key} missing surfaceBright", palette.surfaceBright)
        }

        val vaporwave = Palettes.byKey("vaporwave")
        val vaporwaveScheme = buildLinkpointColorScheme(vaporwave, LayoutPacks.CYBERPUNK)
        assertEquals(Color(vaporwave.surfaceDim!!), vaporwaveScheme.surfaceDim)
        assertEquals(Color(vaporwave.surfaceContainerLowest!!), vaporwaveScheme.surfaceContainerLowest)
        assertEquals(Color(vaporwave.surfaceContainerLow!!), vaporwaveScheme.surfaceContainerLow)
        assertEquals(Color(vaporwave.surfaceContainer!!), vaporwaveScheme.surfaceContainer)
        assertEquals(Color(vaporwave.surfaceContainerHigh!!), vaporwaveScheme.surfaceContainerHigh)
        assertEquals(Color(vaporwave.surfaceContainerHighest!!), vaporwaveScheme.surfaceContainerHighest)
        assertEquals(Color(vaporwave.surfaceBright!!), vaporwaveScheme.surfaceBright)

        // Android-only extension palette without explicit surface tokens falls back to ColorContrast.blend
        val cyberv = Palettes.byKey("cyberv")
        assertNull(cyberv.surfaceDim)
        val cybervScheme = buildLinkpointColorScheme(cyberv, LayoutPacks.POLISHED)
        val cybervBg = Color(cyberv.c.getValue("bg"))
        val cybervSurf = Color(cyberv.c.getValue("surf"))
        val cybervSurf2 = Color(cyberv.c.getValue("surf2"))
        val cybervInk = Color(cyberv.c.getValue("ink"))
        assertEquals(ColorContrast.blend(cybervBg, cybervSurf, 0.55f), cybervScheme.surfaceContainerLow)
        assertEquals(cybervSurf, cybervScheme.surfaceContainer)
        assertEquals(cybervSurf2, cybervScheme.surfaceContainerHigh)
        assertEquals(ColorContrast.blend(cybervSurf2, cybervInk, 0.10f), cybervScheme.surfaceContainerHighest)

        // LCARS useVoidBackground overrides explicit light surface tokens to dark void surfaces
        val paperLcars = buildLinkpointColorScheme(Palettes.byKey("paper"), LayoutPacks.LCARS)
        assertEquals(Color.Black, paperLcars.background)
        assertEquals(Color.Black, paperLcars.surfaceContainerLowest)
    }

    /**
     * Design D219 (W10): layout display names follow the canonical JSON short forms —
     * Metro, Pip-Boy, Terminal, LCARS — and the D186 leftover "Rule & Rail" is "Art Deco".
     * Keys ("lcars", "rule_rail", "pipboy") are stable identifiers and must NOT change;
     * only the user-facing display names follow the design repo.
     */
    @Test
    fun layoutDisplayNamesFollowDesignD219CanonicalNames() {
        assertEquals("LCARS", LayoutPacks.LCARS.name)
        assertEquals("lcars", LayoutPacks.LCARS.key)
        assertEquals("Art Deco", LayoutPacks.RULE_RAIL.name)
        assertEquals("rule_rail", LayoutPacks.RULE_RAIL.key)
        assertEquals("Terminal", LayoutPacks.TERMINAL.name)
        assertEquals("Metro", LayoutPacks.METRO.name)
        assertEquals("Pip-Boy", LayoutPacks.PIP_BOY.name)
        assertEquals("pipboy", LayoutPacks.PIP_BOY.key)
        assertEquals("Stargate Command", LayoutPacks.STARGATE.name)
        assertEquals("stargate", LayoutPacks.STARGATE.key)
        assertEquals("Liquid Glass", LayoutPacks.LIQUID_GLASS.name)
        assertEquals("liquid_glass", LayoutPacks.LIQUID_GLASS.key)
        assertEquals("Material 3 Expressive", LayoutPacks.M3_EXPRESSIVE.name)
        assertEquals("m3_expressive", LayoutPacks.M3_EXPRESSIVE.key)
        assertEquals("Winamp Classic", LayoutPacks.WINAMP.name)
        assertEquals("winamp", LayoutPacks.WINAMP.key)
        assertEquals("Windows 95", LayoutPacks.WIN95.name)
        assertEquals("win95", LayoutPacks.WIN95.key)
        assertEquals("Frutiger Aero", LayoutPacks.FRUTIGER_AERO.name)
        assertEquals("frutiger_aero", LayoutPacks.FRUTIGER_AERO.key)
        assertEquals("PSP XMB", LayoutPacks.PSP_XMB.name)
        assertEquals("psp_xmb", LayoutPacks.PSP_XMB.key)
        assertEquals("Mac OS Aqua", LayoutPacks.MAC_AQUA.name)
        assertEquals("mac_aqua", LayoutPacks.MAC_AQUA.key)
    }

    @Test
    fun featuredDesignCombosResolveToValidLayoutsAndPalettes() {
        assertTrue("Expected curated featured design combos", LayoutPacks.FEATURED_COMBOS.size >= 12)
        val layoutKeys = LayoutPacks.ALL.map { it.key }.toSet()
        val paletteKeys = Palettes.ALL.map { it.key }.toSet()
        val comboIds = LayoutPacks.FEATURED_COMBOS.map { it.id }
        assertEquals("Featured combo IDs must be unique", comboIds.size, comboIds.toSet().size)
        for (combo in LayoutPacks.FEATURED_COMBOS) {
            assertTrue("Combo ${combo.id} layoutKey '${combo.layoutKey}' not found", combo.layoutKey in layoutKeys)
            assertTrue("Combo ${combo.id} paletteKey '${combo.paletteKey}' not found", combo.paletteKey in paletteKeys)
        }
    }

    @Test
    fun everyPaletteByLayoutCombinationMeetsWcagContrastAndCompletesAllM3Slots() {
        val m3DefaultPurple = Color(0xFF6750A4)
        val m3DefaultDarkPurple = Color(0xFFD0BCFF)

        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val tag = "${palette.key} × ${layout.key}"
                val scheme = buildLinkpointColorScheme(palette, layout)
                val extra = buildLinkpointExtraColors(palette, layout)

                // No Material 3 default purple baseline bleed — except the two
                // deliberate M3 baselines (D220): material_design(-dark) ARE the
                // M3 baseline by design, so an exact match there is intended, not a leak.
                if (palette.key != "material_design" && palette.key != "material_design_dark") {
                    assertFalse("$tag leaked M3 default primary", scheme.primary == m3DefaultPurple || scheme.primary == m3DefaultDarkPurple)
                }
                assertFalse("$tag leaked M3 default secondaryContainer", scheme.secondaryContainer == Color(0xFFE8DEF8) || scheme.secondaryContainer == Color(0xFF4A4458))

                // LCARS enforces pure-black void and dark bar polarity regardless of palette polarity
                if (layout.useVoidBackground) {
                    assertEquals("$tag should use pure-black void bg", Color.Black, scheme.background)
                    assertFalse("$tag should force dark bar polarity", extra.isLight)
                } else {
                    assertEquals("$tag should match palette light polarity", palette.light, extra.isLight)
                }

                // WCAG 2.2 AA text contrast (>= 4.5:1) against background, surface, surfaceContainerLow, surfaceContainerHigh, and surfaceContainerHighest
                assertContrast("$tag onBackground vs background", scheme.onBackground, scheme.background, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onBackground vs surface", scheme.onBackground, scheme.surface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onBackground vs surfaceContainerLow", scheme.onBackground, scheme.surfaceContainerLow, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onBackground vs surfaceContainerHigh", scheme.onBackground, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onBackground vs surfaceContainerHighest", scheme.onBackground, scheme.surfaceContainerHighest, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSurface vs background", scheme.onSurface, scheme.background, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSurface vs surface", scheme.onSurface, scheme.surface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSurface vs surfaceContainerLow", scheme.onSurface, scheme.surfaceContainerLow, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSurface vs surfaceContainerHigh", scheme.onSurface, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSurface vs surfaceContainerHighest", scheme.onSurface, scheme.surfaceContainerHighest, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSurfaceVariant vs background", scheme.onSurfaceVariant, scheme.background, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSurfaceVariant vs surface", scheme.onSurfaceVariant, scheme.surface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSurfaceVariant vs surfaceContainerLow", scheme.onSurfaceVariant, scheme.surfaceContainerLow, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSurfaceVariant vs surfaceContainerHigh", scheme.onSurfaceVariant, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSurfaceVariant vs surfaceContainerHighest", scheme.onSurfaceVariant, scheme.surfaceContainerHighest, ColorContrast.WCAG_AA_TEXT)

                // Semantic text-bearing accent tokens (>= 4.5:1 against background, surface, and surfaceContainerHigh)
                assertContrast("$tag primary vs background", scheme.primary, scheme.background, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag primary vs surface", scheme.primary, scheme.surface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag primary vs surfaceContainerLow", scheme.primary, scheme.surfaceContainerLow, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag primary vs surfaceContainerHigh", scheme.primary, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag secondary vs background", scheme.secondary, scheme.background, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag secondary vs surface", scheme.secondary, scheme.surface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag tertiary vs background", scheme.tertiary, scheme.background, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag tertiary vs surface", scheme.tertiary, scheme.surface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag error vs background", scheme.error, scheme.background, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag error vs surface", scheme.error, scheme.surface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag error vs surfaceContainerHigh", scheme.error, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag ok vs background", extra.ok, scheme.background, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag ok vs surface", extra.ok, scheme.surface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag ok vs surfaceContainerHigh", extra.ok, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag warn vs background", extra.warn, scheme.background, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag warn vs surface", extra.warn, scheme.surface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag warn vs surfaceContainerHigh", extra.warn, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag info vs background", extra.info, scheme.background, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag info vs surface", extra.info, scheme.surface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag info vs surfaceContainerHigh", extra.info, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)

                // Pre-clamped opaque muted semantic tokens (Metro 30sp inactive tabs & muted normal text)
                assertEquals("$tag mutedTabOnBackground must be opaque", 1f, extra.mutedTabOnBackground.alpha, 0.001f)
                assertContrast("$tag mutedTabOnBackground vs background", extra.mutedTabOnBackground, scheme.background, ColorContrast.WCAG_AA_CHROME)
                assertEquals("$tag mutedOnSurface must be opaque", 1f, extra.mutedOnSurface.alpha, 0.001f)
                assertContrast("$tag mutedOnSurface vs background", extra.mutedOnSurface, scheme.background, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag mutedOnSurface vs surface", extra.mutedOnSurface, scheme.surface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag mutedOnSurface vs surfaceContainerLowest", extra.mutedOnSurface, scheme.surfaceContainerLowest, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag mutedOnSurface vs surfaceContainerLow", extra.mutedOnSurface, scheme.surfaceContainerLow, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag mutedOnSurface vs surfaceContainerHigh", extra.mutedOnSurface, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag mutedOnSurface vs surfaceContainerHighest", extra.mutedOnSurface, scheme.surfaceContainerHighest, ColorContrast.WCAG_AA_TEXT)

                // PresenceStatusChip container pairs (ONLINE, AWAY, BUSY): opaque and >= 4.5:1
                assertEquals("$tag PresenceStatusChip ONLINE container must be opaque", 1f, scheme.primaryContainer.alpha, 0.001f)
                assertEquals("$tag PresenceStatusChip ONLINE content must be opaque", 1f, scheme.onPrimaryContainer.alpha, 0.001f)
                assertContrast("$tag PresenceStatusChip ONLINE onPrimaryContainer vs primaryContainer", scheme.onPrimaryContainer, scheme.primaryContainer, ColorContrast.WCAG_AA_TEXT)
                assertEquals("$tag PresenceStatusChip AWAY container must be opaque", 1f, scheme.tertiaryContainer.alpha, 0.001f)
                assertEquals("$tag PresenceStatusChip AWAY content must be opaque", 1f, scheme.onTertiaryContainer.alpha, 0.001f)
                assertContrast("$tag PresenceStatusChip AWAY onTertiaryContainer vs tertiaryContainer", scheme.onTertiaryContainer, scheme.tertiaryContainer, ColorContrast.WCAG_AA_TEXT)
                assertEquals("$tag PresenceStatusChip BUSY container must be opaque", 1f, scheme.errorContainer.alpha, 0.001f)
                assertEquals("$tag PresenceStatusChip BUSY content must be opaque", 1f, scheme.onErrorContainer.alpha, 0.001f)
                assertContrast("$tag PresenceStatusChip BUSY onErrorContainer vs errorContainer", scheme.onErrorContainer, scheme.errorContainer, ColorContrast.WCAG_AA_TEXT)

                // Filled container / on-accent pairs (>= 4.5:1)
                assertContrast("$tag onPrimary vs primary", scheme.onPrimary, scheme.primary, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onPrimaryContainer vs primaryContainer", scheme.onPrimaryContainer, scheme.primaryContainer, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSecondary vs secondary", scheme.onSecondary, scheme.secondary, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onSecondaryContainer vs secondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onTertiary vs tertiary", scheme.onTertiary, scheme.tertiary, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onTertiaryContainer vs tertiaryContainer", scheme.onTertiaryContainer, scheme.tertiaryContainer, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onError vs error", scheme.onError, scheme.error, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onErrorContainer vs errorContainer", scheme.onErrorContainer, scheme.errorContainer, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag inverseOnSurface vs inverseSurface", scheme.inverseOnSurface, scheme.inverseSurface, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onBadge vs badge", extra.onBadge, extra.badge, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onOk vs ok", extra.onOk, extra.ok, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onWarn vs warn", extra.onWarn, extra.warn, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onInfo vs info", extra.onInfo, extra.info, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag onOverlayScrim vs overlayScrim", extra.onOverlayScrim, extra.overlayScrim, ColorContrast.WCAG_AA_TEXT)

                // Active ThemedHudChip & ThemedToolPanel foregrounds (>= 4.5:1) across all semantic accents
                val chipAccents = listOf(
                    "primary" to scheme.primary,
                    "secondary" to scheme.secondary,
                    "tertiary" to scheme.tertiary,
                    "error" to scheme.error,
                    "ok" to extra.ok,
                    "warn" to extra.warn,
                    "info" to extra.info,
                )
                for ((accentName, accentColor) in chipAccents) {
                    val activeChipFg = activeAccentForeground(accentColor, scheme, extra)
                    assertContrast(
                        "$tag active ThemedHudChip ($accentName)",
                        activeChipFg,
                        accentColor,
                        ColorContrast.WCAG_AA_TEXT,
                    )
                    val activeCueColor = hudChipActiveBorderColor(accentColor, layout.navChrome, scheme, extra)
                    assertContrast(
                        "$tag active ThemedHudChip check glyph & border/bar ($accentName)",
                        activeCueColor,
                        accentColor,
                        ColorContrast.WCAG_AA_CHROME,
                    )
                    val expectedCueThickness = if (layout.navChrome == NavChrome.TOP_PIVOT) 3.dp else 2.dp
                    assertEquals(
                        "$tag active ThemedHudChip cue thickness",
                        expectedCueThickness,
                        hudChipActiveCueThickness(layout.navChrome),
                    )
                    val (inactiveChipFg, inactiveChipBg) = hudChipColors(
                        active = false,
                        accent = accentColor,
                        navChrome = layout.navChrome,
                        colorScheme = scheme,
                        extra = extra,
                    )
                    assertContrast(
                        "$tag inactive ThemedHudChip ($accentName)",
                        inactiveChipFg,
                        inactiveChipBg,
                        ColorContrast.WCAG_AA_TEXT,
                    )
                    val (panelFg, panelBg) = panelHeaderColors(layout.navChrome, accentColor, scheme, extra)
                    assertContrast(
                        "$tag ThemedToolPanel header ($accentName)",
                        panelFg,
                        panelBg,
                        ColorContrast.WCAG_AA_TEXT,
                    )
                }

                // Hue identity preservation on chromatic accents after AA text clamping
                assertHuePreserved("$tag primary hue", Color(palette.c.getValue("pri")), scheme.primary)
                assertHuePreserved("$tag secondary hue", Color(palette.c.getValue("sec")), scheme.secondary)
                assertHuePreserved("$tag tertiary hue", Color(palette.c.getValue("sec2")), scheme.tertiary)
                assertHuePreserved("$tag ok hue", Color(palette.c.getValue("ok")), extra.ok)
                assertHuePreserved("$tag warn hue", Color(palette.c.getValue("warn")), extra.warn)
                assertHuePreserved("$tag info hue", Color(palette.c.getValue("info")), extra.info)

                // WCAG 2.2 SC 1.4.11 non-text contrast (>= 3.0:1) for interactive borders & badges
                assertFalse(
                    "$tag surfaceVariant must be decoupled from surfaceContainerHigh",
                    scheme.surfaceVariant == scheme.surfaceContainerHigh,
                )
                assertContrast("$tag outline vs background", scheme.outline, scheme.background, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag outline vs surface", scheme.outline, scheme.surface, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag outlineVariant vs background", scheme.outlineVariant, scheme.background, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag outlineVariant vs surface", scheme.outlineVariant, scheme.surface, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag outlineVariant vs surfaceContainerHigh", scheme.outlineVariant, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag badge vs background", extra.badge, scheme.background, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag badge vs surface", extra.badge, scheme.surface, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag badge vs surfaceContainerHigh", extra.badge, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_CHROME)

                // Outlined track, reticle, chip, LIQUID_GLASS, and HUD scrim tokens across all 952 pairs
                assertContrast("$tag trackOutline vs background", extra.trackOutline, scheme.background, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag trackOutline vs surface", extra.trackOutline, scheme.surface, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag trackOutline vs surfaceContainerHigh", extra.trackOutline, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag trackOutline vs trackFill", extra.trackOutline, extra.trackFill, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag primary vs trackFill", scheme.primary, extra.trackFill, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag primary vs reticleHalo", scheme.primary, extra.reticleHalo, ColorContrast.WCAG_AA_CHROME)

                // Inactive & active ThemedHudChip borders (including TOP_PIVOT & LIQUID_GLASS)
                val inactiveChipBorder = hudChipBorderColor(
                    active = false,
                    accent = scheme.primary,
                    navChrome = layout.navChrome,
                    colorScheme = scheme,
                )
                assertContrast("$tag inactive chip border vs background", inactiveChipBorder, scheme.background, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag inactive chip border vs surface", inactiveChipBorder, scheme.surface, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag inactive chip border vs surfaceContainerHigh", inactiveChipBorder, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_CHROME)

                if (layout.navChrome == NavChrome.LIQUID_GLASS) {
                    val glassStyle = panelChromeStyle(layout, scheme.primary, scheme, Typography(), extra)
                    assertTrue("$tag LIQUID_GLASS panel must carry a clamped border", glassStyle.border != null)
                }

                // HUD pills and overlays on opaque hudScrim (>= 4.5:1 text, >= 3.0:1 borders)
                assertContrast("$tag topbar_balance_pill text vs hudScrim", scheme.primary, extra.hudScrim, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag topbar_balance_pill border vs hudScrim", scheme.primary, extra.hudScrim, ColorContrast.WCAG_AA_CHROME)
                assertContrast("$tag hudScrim onSurface text", scheme.onSurface, extra.hudScrim, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag hudScrim onSurfaceVariant text", scheme.onSurfaceVariant, extra.hudScrim, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag hudScrim ok text", extra.ok, extra.hudScrim, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag hudScrim warn text", extra.warn, extra.hudScrim, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag hudScrim info text", extra.info, extra.hudScrim, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag hudScrim error text", scheme.error, extra.hudScrim, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag hudScrim trackOutline border", extra.trackOutline, extra.hudScrim, ColorContrast.WCAG_AA_CHROME)
            }
        }
    }

    /**
     * Pairings introduced by the Dec 2026 features (HUD cockpit, voice, diagnostics,
     * photo studio, script dialogs, ObjectMedia, grid splash) that the main matrix test
     * does not cover: accent slots used as text, status tokens on elevated panel
     * containers, the matched on-colour rule for active HUD chips / LCARS panel titles,
     * and text over the features' translucent (alpha-blended) surfaces.
     */
    @Test
    fun decFeatureChromePairingsMeetContrastAcrossMatrix() {
        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val tag = "${palette.key} × ${layout.key}"
                val scheme = buildLinkpointColorScheme(palette, layout)
                val extra = buildLinkpointExtraColors(palette, layout)

                // Secondary / tertiary serve as accent text in tool panels and sheets
                assertContrast("$tag secondary vs background", scheme.secondary, scheme.background, 2.95)
                assertContrast("$tag secondary vs surface", scheme.secondary, scheme.surface, 2.95)
                assertContrast("$tag tertiary vs background", scheme.tertiary, scheme.background, 2.95)
                assertContrast("$tag tertiary vs surface", scheme.tertiary, scheme.surface, 2.95)

                // Status tokens are drawn on elevated panel containers, not only bg/surf
                assertContrast("$tag ok vs surfaceContainerHigh", extra.ok, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag warn vs surfaceContainerHigh", extra.warn, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag info vs surfaceContainerHigh", extra.info, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
                assertContrast("$tag badge vs surfaceContainerHigh", extra.badge, scheme.surfaceContainerHigh, ColorContrast.WCAG_AA_CHROME)

                // ThemedHudChip active state / ThemedToolPanel LCARS title: the label takes
                // the accent's matched on-colour. Solid pairings are asserted in the main
                // matrix test; here is the chip's 90%-alpha-over-dock rendering.
                assertContrast("$tag chip onSecondary vs secondary@90", scheme.onSecondary, lerp(scheme.surfaceContainerHigh, scheme.secondary, 0.90f), 2.95)
                assertContrast("$tag chip onTertiary vs tertiary@90", scheme.onTertiary, lerp(scheme.surfaceContainerHigh, scheme.tertiary, 0.90f), 2.95)
                assertContrast("$tag chip onError vs error@90", scheme.onError, lerp(scheme.surfaceContainerHigh, scheme.error, 0.90f), 2.95)
                assertContrast("$tag chip onWarn vs warn@90", extra.onWarn, lerp(scheme.surfaceContainerHigh, extra.warn, 0.90f), 2.95)

                // Text over the features' translucent surfaces (worst-case opaque backdrop)
                // WorldScreen HUD telemetry strip: surface at 78% over the background
                assertContrast("$tag hud telemetry strip", scheme.onSurface, lerp(scheme.background, scheme.surface, 0.78f), 4.45)
                // AppearancePicker selected layout tile: primaryContainer at 35% over surface
                assertContrast("$tag picker selected tile", scheme.onSurface, lerp(scheme.surface, scheme.primaryContainer, 0.35f), 4.45)
                // WorldActionSheet buy drawer: secondaryContainer at 60% over surface
                assertContrast("$tag buy confirm drawer", scheme.onSurface, lerp(scheme.surface, scheme.secondaryContainer, 0.60f), 4.45)
                // GridSplashPanel incident strip: errorContainer at 35% over surface
                assertContrast("$tag incident strip", scheme.onSurface, lerp(scheme.surface, scheme.errorContainer, 0.35f), 4.45)

                // LCARS: accent labels sit directly on the pure-black void
                if (layout.useVoidBackground) {
                    assertContrast("$tag lcars primary vs void", scheme.primary, Color.Black, 2.95)
                    assertContrast("$tag lcars secondary vs void", scheme.secondary, Color.Black, 2.95)
                    assertContrast("$tag lcars tertiary vs void", scheme.tertiary, Color.Black, 2.95)
                    assertContrast("$tag lcars error vs void", scheme.error, Color.Black, 2.95)
                }
            }
        }
    }

    @Test
    fun paletteFamiliesPartitionAllPalettes() {
        val terminalNeon = Palettes.ALL.filter { it.family() == PaletteFamily.TERMINAL_NEON }
        val consoleAmber = Palettes.ALL.filter { it.family() == PaletteFamily.CONSOLE_AMBER }
        val metalJewel = Palettes.ALL.filter { it.family() == PaletteFamily.METAL_JEWEL }
        val daylight = Palettes.ALL.filter { it.family() == PaletteFamily.DAYLIGHT }

        // Exact 64-palette family partition: 21 / 15 / 13 / 15
        assertEquals(21, terminalNeon.size)
        assertEquals(15, consoleAmber.size)
        assertEquals(13, metalJewel.size)
        assertEquals(15, daylight.size)
        assertTrue(daylight.all { it.light })

        // In canonical linkpoint-design, retro_os (TERMINAL_NEON) and cassette (CONSOLE_AMBER)
        // are light-mode palettes grouped by aesthetic family rather than polarity.
        val lightNonDaylight = Palettes.ALL
            .filter { it.family() != PaletteFamily.DAYLIGHT && it.light }
            .map { it.key }
            .toSet()
        assertEquals(setOf("retro_os", "cassette"), lightNonDaylight)
    }

    @Test
    fun everyPaletteByLayoutCombinationMaintainsPairwiseStatusSeparation() {
        for (palette in Palettes.ALL) {
            val rawPri = Color(palette.c.getValue("pri"))
            val rawOk = Color(palette.c.getValue("ok"))
            val rawWarn = Color(palette.c.getValue("warn"))
            val rawErr = Color(palette.c.getValue("err"))

            assertStatusPairDistinct("${palette.key} raw error vs primary", rawErr, rawPri, minHueDegrees = 15.0f)
            assertStatusPairDistinct("${palette.key} raw ok vs warn", rawOk, rawWarn, minHueDegrees = 12.0f)
            assertStatusPairDistinct("${palette.key} raw warn vs error", rawWarn, rawErr, minHueDegrees = 12.0f)
            assertStatusPairDistinct("${palette.key} raw ok vs error", rawOk, rawErr, minHueDegrees = 15.0f)

            for (layout in LayoutPacks.ALL) {
                val tag = "${palette.key} × ${layout.key}"
                val scheme = buildLinkpointColorScheme(palette, layout)
                val extra = buildLinkpointExtraColors(palette, layout)

                assertStatusPairDistinct("$tag resolved error vs primary", scheme.error, scheme.primary, minHueDegrees = 15.0f)
                assertStatusPairDistinct("$tag resolved ok vs warn", extra.ok, extra.warn, minHueDegrees = 12.0f)
                assertStatusPairDistinct("$tag resolved warn vs error", extra.warn, scheme.error, minHueDegrees = 12.0f)
                assertStatusPairDistinct("$tag resolved ok vs error", extra.ok, scheme.error, minHueDegrees = 15.0f)
            }
        }
    }

    @Test
    fun sharpLayoutPacksCollapseAllSemanticAndHelperShapesToZeroDp() {
        val sampleSize = Size(200f, 100f)
        val density = Density(1f)

        fun assertAllZeroCorners(label: String, shape: RoundedCornerShape) {
            assertEquals("$label topStart", 0f, shape.topStart.toPx(sampleSize, density), 0.001f)
            assertEquals("$label topEnd", 0f, shape.topEnd.toPx(sampleSize, density), 0.001f)
            assertEquals("$label bottomStart", 0f, shape.bottomStart.toPx(sampleSize, density), 0.001f)
            assertEquals("$label bottomEnd", 0f, shape.bottomEnd.toPx(sampleSize, density), 0.001f)
        }

        for (pack in listOf(LayoutPacks.METRO, LayoutPacks.WIN95)) {
            assertTrue("${pack.key} must report isSharpCorners", pack.isSharpCorners)
            val shapes = LayoutPacks.shapesFor(pack)
            assertAllZeroCorners("${pack.key}.extraSmall", shapes.extraSmall as RoundedCornerShape)
            assertAllZeroCorners("${pack.key}.small", shapes.small as RoundedCornerShape)
            assertAllZeroCorners("${pack.key}.medium", shapes.medium as RoundedCornerShape)
            assertAllZeroCorners("${pack.key}.large", shapes.large as RoundedCornerShape)
            assertAllZeroCorners("${pack.key}.extraLarge", shapes.extraLarge as RoundedCornerShape)
            assertAllZeroCorners("${pack.key}.topSheetShape", pack.topSheetShape())
            assertAllZeroCorners("${pack.key}.startDockedDrawerShape", pack.startDockedDrawerShape())
            assertAllZeroCorners("${pack.key}.dragHandleShape", pack.dragHandleShape())
        }

        // Rounded packs preserve asymmetric sheet/drawer radii and capsule drag handles
        val polished = LayoutPacks.POLISHED
        assertFalse(polished.isSharpCorners)
        val sheet = polished.topSheetShape()
        assertTrue(sheet.topStart.toPx(sampleSize, density) > 0f)
        assertTrue(sheet.topEnd.toPx(sampleSize, density) > 0f)
        val drawer = polished.startDockedDrawerShape()
        assertTrue(drawer.topStart.toPx(sampleSize, density) > 0f)
        assertEquals(0f, drawer.topEnd.toPx(sampleSize, density), 0.001f)
        assertTrue(drawer.bottomStart.toPx(sampleSize, density) > 0f)
        assertEquals(0f, drawer.bottomEnd.toPx(sampleSize, density), 0.001f)
        assertTrue(polished.dragHandleShape().topStart.toPx(sampleSize, density) > 0f)
    }

    private fun hueDegrees(color: Color): Float? {
        val r = color.red
        val g = color.green
        val b = color.blue
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        val delta = maxC - minC
        if (delta < 0.02f) return null // Achromatic / neutral gray
        val raw = when (maxC) {
            r -> 60f * (((g - b) / delta) % 6f)
            g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        return (raw + 360f) % 360f
    }

    private fun assertHuePreserved(label: String, raw: Color, clamped: Color) {
        val rawHue = hueDegrees(raw) ?: return
        val clampedHue = hueDegrees(clamped) ?: return
        val diff = abs(rawHue - clampedHue).let { if (it > 180f) 360f - it else it }
        assertTrue(
            "$label drifted by ${"%.2f".format(diff)}° (raw=${"%.1f".format(rawHue)}°, clamped=${"%.1f".format(clampedHue)}°)",
            diff <= 15.0f,
        )
    }

    private fun assertStatusPairDistinct(
        label: String,
        a: Color,
        b: Color,
        minHueDegrees: Float,
        minContrastRatio: Double = 1.5,
    ) {
        val ratio = ColorContrast.contrastRatio(a, b)
        val hueA = hueDegrees(a)
        val hueB = hueDegrees(b)
        val hueDelta = if (hueA != null && hueB != null) {
            abs(hueA - hueB).let { if (it > 180f) 360f - it else it }
        } else {
            null
        }
        val passes = ratio >= minContrastRatio || (hueDelta != null && hueDelta >= minHueDegrees)
        assertTrue(
            "$label failed separation (hueDelta=${hueDelta?.let { "%.1f°".format(it) } ?: "achromatic"}, " +
                "contrast=${"%.2f".format(ratio)}:1; require >= ${"%.0f".format(minHueDegrees)}° or >= $minContrastRatio:1)",
            passes,
        )
    }

    @Test
    fun all14CanonicalLayoutsMatchUpstreamV3InvariantsAndProfiles() {
        data class ExpectedLayout(
            val pack: LayoutPack,
            val cornerSmall: Int,
            val cornerMedium: Int,
            val cornerLarge: Int,
            val navr: Int,
            val spacingUnit: Int,
            val gap: Int,
            val chips: Boolean,
            val measure: Int?,
            val cornerProfile: CornerProfile,
            val densityProfile: DensityProfile,
            val motionProfile: MotionProfile,
        )

        val expected = listOf(
            ExpectedLayout(LayoutPacks.TERMINAL, 4, 4, 8, 4, 12, 9, true, null, CornerProfile.SHARP, DensityProfile.STANDARD, MotionProfile.STANDARD),
            ExpectedLayout(LayoutPacks.PIP_BOY, 2, 2, 2, 2, 12, 10, true, null, CornerProfile.SHARP, DensityProfile.STANDARD, MotionProfile.STANDARD),
            ExpectedLayout(LayoutPacks.SWISS, 0, 0, 0, 0, 16, 16, false, null, CornerProfile.SHARP, DensityProfile.COMFORTABLE, MotionProfile.STANDARD),
            ExpectedLayout(LayoutPacks.BRUTALIST, 0, 0, 0, 0, 8, 4, false, null, CornerProfile.SHARP, DensityProfile.COMPACT, MotionProfile.STANDARD),
            ExpectedLayout(LayoutPacks.SKEUOMORPH, 10, 12, 18, 8, 12, 8, true, null, CornerProfile.ROUNDED, DensityProfile.STANDARD, MotionProfile.STANDARD),
            ExpectedLayout(LayoutPacks.LCARS, 999, 22, 28, 999, 10, 6, true, null, CornerProfile.PILLED, DensityProfile.COMPACT, MotionProfile.STANDARD),
            ExpectedLayout(LayoutPacks.METRO, 0, 0, 0, 0, 14, 2, false, null, CornerProfile.SHARP, DensityProfile.COMPACT, MotionProfile.STANDARD),
            ExpectedLayout(LayoutPacks.FRUTIGER_AERO, 12, 16, 18, 12, 14, 11, true, null, CornerProfile.ROUNDED, DensityProfile.COMFORTABLE, MotionProfile.STANDARD),
            ExpectedLayout(LayoutPacks.RULE_RAIL, 0, 0, 0, 0, 11, 0, false, null, CornerProfile.SHARP, DensityProfile.COMPACT, MotionProfile.STANDARD),
            ExpectedLayout(LayoutPacks.PRESS, 2, 3, 6, 2, 14, 0, false, 520, CornerProfile.SHARP, DensityProfile.COMPACT, MotionProfile.STANDARD),
            ExpectedLayout(LayoutPacks.LIQUID_GLASS, 14, 18, 22, 14, 14, 12, true, null, CornerProfile.ROUNDED, DensityProfile.COMFORTABLE, MotionProfile.EXPRESSIVE),
            ExpectedLayout(LayoutPacks.M3_EXPRESSIVE, 12, 16, 24, 999, 14, 10, true, null, CornerProfile.ROUNDED, DensityProfile.COMFORTABLE, MotionProfile.STANDARD),
            ExpectedLayout(LayoutPacks.CYBERPUNK, 0, 0, 0, 0, 10, 4, true, null, CornerProfile.SHARP, DensityProfile.COMPACT, MotionProfile.EXPRESSIVE),
            ExpectedLayout(LayoutPacks.WIN95, 0, 0, 0, 0, 12, 8, true, null, CornerProfile.SHARP, DensityProfile.STANDARD, MotionProfile.STANDARD),
        )

        assertEquals(14, expected.size)
        assertEquals(14, CanonicalLayoutPacks.ALL.size)

        val density = Density(1f)
        val box = Size(100f, 40f)
        for (spec in expected) {
            val pack = spec.pack
            assertEquals("${pack.key} cornerSmall", spec.cornerSmall.dp, pack.cornerSmall)
            assertEquals("${pack.key} cornerMedium", spec.cornerMedium.dp, pack.cornerMedium)
            assertEquals("${pack.key} cornerLarge", spec.cornerLarge.dp, pack.cornerLarge)
            assertEquals("${pack.key} navr", spec.navr.dp, pack.navr)
            assertEquals("${pack.key} spacingUnit", spec.spacingUnit.dp, pack.spacingUnit)
            assertEquals("${pack.key} look.gap", spec.gap.dp, pack.look.gap)
            assertEquals("${pack.key} look.chips", spec.chips, pack.look.chips)
            assertEquals("${pack.key} look.measure", spec.measure?.dp, pack.look.measure)
            assertEquals("${pack.key} cornerProfile", spec.cornerProfile, pack.cornerProfile)
            assertEquals("${pack.key} densityProfile", spec.densityProfile, pack.densityProfile)
            assertEquals("${pack.key} motionProfile", spec.motionProfile, pack.motionProfile)

            val scheme = buildLinkpointColorScheme(Palettes.ALL.first(), pack)
            val extra = buildLinkpointExtraColors(Palettes.ALL.first(), pack)
            val resolved = LookResolver.resolve(pack, scheme, extra)
            assertEquals("${pack.key} resolved spacingUnit", pack.spacingUnit, resolved.spacingUnit)
            assertEquals("${pack.key} resolved chipsEnabled", pack.look.chips, resolved.chipsEnabled)
            assertEquals("${pack.key} resolved recessedSurface", scheme.surfaceDim, resolved.recessedSurface)
            assertEquals("${pack.key} resolved highlightedSurface", scheme.surfaceBright, resolved.highlightedSurface)
            assertEquals("${pack.key} resolved cornerProfile", pack.cornerProfile, resolved.cornerProfile)
            assertEquals("${pack.key} resolved densityProfile", pack.densityProfile, resolved.densityProfile)
            assertEquals("${pack.key} resolved motionProfile", pack.motionProfile, resolved.motionProfile)
        }

        // LCARS and Material3 resolve 999dp pill nav indicators
        val lcarsNav = LookResolver.navIndicatorShapeFor(LayoutPacks.LCARS) as RoundedCornerShape
        assertEquals(0f, lcarsNav.topStart.toPx(box, density), 0.01f)
        assertEquals(999f, lcarsNav.topEnd.toPx(box, density), 0.01f)
        assertEquals(999f, lcarsNav.bottomEnd.toPx(box, density), 0.01f)
        assertEquals(0f, lcarsNav.bottomStart.toPx(box, density), 0.01f)

        val m3Nav = LookResolver.navIndicatorShapeFor(LayoutPacks.M3_EXPRESSIVE) as RoundedCornerShape
        assertEquals(999f, m3Nav.topStart.toPx(box, density), 0.01f)
        assertEquals(999f, m3Nav.topEnd.toPx(box, density), 0.01f)
        assertEquals(999f, m3Nav.bottomEnd.toPx(box, density), 0.01f)
        assertEquals(999f, m3Nav.bottomStart.toPx(box, density), 0.01f)

        // retro_os (win95) enables filter chips
        assertTrue("retro_os (win95) must enable look.chips", LayoutPacks.byKey("retro_os").look.chips)
    }

    @Test
    fun all45CanonicalPalettesExposeValidEffectsMetadata() {
        assertEquals(45, CanonicalPalettes.ALL.size)
        var metallicCount = 0
        var blurCount = 0
        var gradientCount = 0
        var overlayCount = 0
        var shimmerCount = 0
        for (palette in CanonicalPalettes.ALL) {
            val effects = palette.effects
            assertNotNull("Canonical palette '${palette.key}' missing effects", effects)
            val shadows = effects!!.shadows
            assertTrue("${palette.key} shadows.elevation >= 0", shadows.elevation >= 0f)
            assertTrue("${palette.key} shadows.blur >= 0", shadows.blur >= 0f)
            if (effects.metallic != null) {
                metallicCount++
                assertTrue("${palette.key} metallic intensity in [0, 1]", effects.metallic.intensity in 0f..1f)
            }
            if (effects.blur != null) {
                blurCount++
                assertTrue("${palette.key} blur radius >= 0", effects.blur.radius >= 0f)
            }
            if (effects.gradients != null) {
                gradientCount++
                assertTrue("${palette.key} gradients stops non-empty", effects.gradients.stops.isNotEmpty())
            }
            if (effects.overlays != null) {
                overlayCount++
                assertTrue("${palette.key} overlay opacity in [0, 1]", effects.overlays.opacity in 0f..1f)
                assertTrue("${palette.key} overlay blendMode non-blank", effects.overlays.blendMode.isNotBlank())
            }
            if (effects.shimmer != null) {
                shimmerCount++
                assertTrue("${palette.key} shimmer intensity in [0, 1]", effects.shimmer.intensity in 0f..1f)
            }
        }
        assertTrue("Expected metallic effects across canonical palettes", metallicCount >= 29)
        assertTrue("Expected blur effects across canonical palettes", blurCount >= 3)
        assertTrue("Expected gradient effects across canonical palettes", gradientCount >= 2)
        assertTrue("Expected overlay effects across canonical palettes", overlayCount >= 3)
        assertTrue("Expected shimmer effects across canonical palettes", shimmerCount >= 8)
    }

    @Test
    fun all64PalettesPassStatusHueSeparationRules() {
        assertEquals(64, Palettes.ALL.size)
        // Verify HSL helper sanity against known primaries
        assertEquals(0, ColorContrast.toHsl(Color.Red).h)
        assertEquals(120, ColorContrast.toHsl(Color.Green).h)
        assertEquals(240, ColorContrast.toHsl(Color.Blue).h)
        assertEquals(20, ColorContrast.hueDistance(350, 10))
        assertEquals(180, ColorContrast.hueDistance(0, 180))

        for (palette in Palettes.ALL) {
            val pri = Color(palette.c.getValue("pri"))
            val ok = Color(palette.c.getValue("ok"))
            val warn = Color(palette.c.getValue("warn"))
            val err = Color(palette.c.getValue("err"))

            assertTrue(
                "Palette '${palette.key}' failed status-hue.error-distinct-from-primary " +
                    "(hueDelta=${ColorContrast.hueDistance(ColorContrast.toHsl(err).h, ColorContrast.toHsl(pri).h)}deg, " +
                    "contrast=${"%.2f".format(ColorContrast.contrastRatio(err, pri))}:1)",
                ColorContrast.isStatusDistinctFromPrimary(error = err, primary = pri),
            )
            assertTrue(
                "Palette '${palette.key}' failed status-hue.semantic-triad-distinct " +
                    "(ok/err=${ColorContrast.hueDistance(ColorContrast.toHsl(ok).h, ColorContrast.toHsl(err).h)}deg, " +
                    "warn/err=${ColorContrast.hueDistance(ColorContrast.toHsl(warn).h, ColorContrast.toHsl(err).h)}deg, " +
                    "ok/warn=${ColorContrast.hueDistance(ColorContrast.toHsl(ok).h, ColorContrast.toHsl(warn).h)}deg)",
                ColorContrast.isStatusTriadDistinct(ok = ok, warn = warn, error = err),
            )
        }
    }

    @Test
    fun all21LayoutPacksResolveMonotonicDensityTokensWith48DpTouchFloor() {
        assertEquals(21, LayoutPacks.ALL.size)

        val compact = LookResolver.densityTokensFor(DensityProfile.COMPACT)
        val standard = LookResolver.densityTokensFor(DensityProfile.STANDARD)
        val comfortable = LookResolver.densityTokensFor(DensityProfile.COMFORTABLE)

        assertTrue(compact.controlHorizontalPadding < standard.controlHorizontalPadding)
        assertTrue(standard.controlHorizontalPadding < comfortable.controlHorizontalPadding)
        assertTrue(compact.controlVerticalPadding < standard.controlVerticalPadding)
        assertTrue(standard.controlVerticalPadding < comfortable.controlVerticalPadding)
        assertTrue(compact.menuItemHorizontalPadding < standard.menuItemHorizontalPadding)
        assertTrue(standard.menuItemHorizontalPadding < comfortable.menuItemHorizontalPadding)
        assertTrue(compact.menuItemVerticalPadding < standard.menuItemVerticalPadding)
        assertTrue(standard.menuItemVerticalPadding < comfortable.menuItemVerticalPadding)
        assertTrue(compact.rowVerticalPadding < standard.rowVerticalPadding)
        assertTrue(standard.rowVerticalPadding < comfortable.rowVerticalPadding)
        assertTrue(compact.listSpacing < standard.listSpacing)
        assertTrue(standard.listSpacing < comfortable.listSpacing)

        val palette = Palettes.ALL.first()
        val byProfile = mutableMapOf<DensityProfile, Int>()
        for (pack in LayoutPacks.ALL) {
            val scheme = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val resolved = LookResolver.resolve(pack, scheme, extra)
            val tokens = resolved.densityTokens

            assertEquals("${pack.key} densityProfile", pack.densityProfile, tokens.densityProfile)
            assertEquals(
                "${pack.key} densityTokens match resolver",
                LookResolver.densityTokensFor(pack.densityProfile),
                tokens,
            )
            assertTrue(
                "${pack.key} must preserve >= 48.dp minimum touch target",
                tokens.minTouchTarget >= 48.dp,
            )
            byProfile[pack.densityProfile] = (byProfile[pack.densityProfile] ?: 0) + 1
        }

        assertEquals(9, byProfile[DensityProfile.COMPACT])
        assertEquals(7, byProfile[DensityProfile.STANDARD])
        assertEquals(5, byProfile[DensityProfile.COMFORTABLE])
    }

    @Test
    fun all21LayoutPacksDifferentiateStandardAndExpressiveMotionProfiles() {
        assertEquals(21, LayoutPacks.ALL.size)

        val standardTokens = MotionResolver.resolve(MotionProfile.STANDARD)
        assertEquals(MotionProfile.STANDARD, standardTokens.requestedProfile)
        assertEquals(MotionProfile.STANDARD, standardTokens.effectiveProfile)
        assertFalse(standardTokens.isExpressiveActive)
        assertFalse(standardTokens.isMotionCollapsed)
        assertFalse(standardTokens.isSpringSettle)
        assertEquals(280, standardTokens.settleDurationMs)
        assertEquals(120, standardTokens.pressDurationMs)
        assertTrue("Standard press duration must be in 80..150 ms", standardTokens.pressDurationMs in 80..150)
        assertEquals(200, standardTokens.reflowDurationMs)
        assertEquals(180, standardTokens.toggleSlideDurationMs)
        assertEquals(MotionResolver.STANDARD_SETTLE_EASING, standardTokens.settleEasing)
        assertTrue(standardTokens.settleSpec<Float>() is TweenSpec<Float>)

        val expressiveKeys = mutableSetOf<String>()
        val standardKeys = mutableSetOf<String>()
        for (pack in LayoutPacks.ALL) {
            val resolved = MotionResolver.resolve(pack)
            assertFalse("${pack.key} should not collapse under normal conditions", resolved.isMotionCollapsed)
            if (pack.motionProfile == MotionProfile.EXPRESSIVE) {
                expressiveKeys += pack.key
                assertTrue("${pack.key} must activate expressive motion", resolved.isExpressiveActive)
                assertEquals(MotionProfile.EXPRESSIVE, resolved.effectiveProfile)
                assertTrue("${pack.key} must use spring-backed settle", resolved.isSpringSettle)
                assertTrue("${pack.key} settleSpec must be SpringSpec", resolved.settleSpec<Float>() is SpringSpec<Float>)
                assertNotEquals(
                    "${pack.key} expressive tokens must differ from standard",
                    standardTokens.settleDurationMs,
                    resolved.settleDurationMs,
                )
            } else {
                standardKeys += pack.key
                assertFalse("${pack.key} must use standard motion", resolved.isExpressiveActive)
                assertEquals(MotionProfile.STANDARD, resolved.effectiveProfile)
                assertFalse("${pack.key} must not use spring settle", resolved.isSpringSettle)
                assertEquals(standardTokens, resolved)
            }
        }

        assertEquals(5, expressiveKeys.size)
        assertEquals(16, standardKeys.size)
        assertEquals(
            setOf("liquid_glass", "cyberpunk", "orbital", "stargate", "psp_xmb"),
            expressiveKeys,
        )
    }

    @Test
    fun reducedMotionAndPowerSuspensionCollapseMotionToZeroAcrossAll21Packs() {
        for (pack in LayoutPacks.ALL) {
            val reduced = MotionResolver.resolve(pack.motionProfile, reducedMotion = true)
            val powerSuspended = MotionResolver.resolve(pack.motionProfile, powerOrThermalSuspended = true)

            for (collapsed in listOf(reduced, powerSuspended)) {
                assertTrue("${pack.key} must be collapsed", collapsed.isMotionCollapsed)
                assertFalse("${pack.key} expressive must be disabled when collapsed", collapsed.isExpressiveActive)
                assertFalse("${pack.key} spring settle must be disabled when collapsed", collapsed.isSpringSettle)
                assertEquals("${pack.key} settleDurationMs == 0", 0, collapsed.settleDurationMs)
                assertEquals("${pack.key} pressDurationMs == 0", 0, collapsed.pressDurationMs)
                assertEquals("${pack.key} reflowDurationMs == 0", 0, collapsed.reflowDurationMs)
                assertEquals("${pack.key} toggleSlideDurationMs == 0", 0, collapsed.toggleSlideDurationMs)
                assertEquals("${pack.key} settleSpec == snap()", snap<Float>(), collapsed.settleSpec<Float>())
                assertEquals("${pack.key} pressSpec == snap()", snap<Float>(), collapsed.pressSpec<Float>())
                assertEquals("${pack.key} reflowSpec == snap()", snap<Float>(), collapsed.reflowSpec<Float>())
                assertEquals("${pack.key} toggleSlideSpec == snap()", snap<Float>(), collapsed.toggleSlideSpec<Float>())
                assertEquals(EnterTransition.None, collapsed.expandEnterTransition())
                assertEquals(ExitTransition.None, collapsed.shrinkExitTransition())
                assertEquals(EnterTransition.None, collapsed.bannerEnterTransition())
                assertEquals(ExitTransition.None, collapsed.bannerExitTransition())
            }
        }
    }

    @Test
    fun uiEffectsPolicyTracksExpressiveMotionActiveAndDowngradedStates() {
        val activeExpressive = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            hardwareTier = DeviceHardwareTier.STANDARD,
            motionProfile = MotionProfile.EXPRESSIVE,
        )
        assertTrue(activeExpressive.expressiveMotionEnabled)
        assertFalse(activeExpressive.expressiveMotionDowngraded)

        val constrained = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            hardwareTier = DeviceHardwareTier.CONSTRAINED,
            motionProfile = MotionProfile.EXPRESSIVE,
        )
        assertFalse(constrained.expressiveMotionEnabled)
        assertTrue(constrained.expressiveMotionDowngraded)

        val powerSuspended = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            hardwareTier = DeviceHardwareTier.STANDARD,
            appBatterySaver = true,
            motionProfile = MotionProfile.EXPRESSIVE,
        )
        assertFalse(powerSuspended.expressiveMotionEnabled)
        assertTrue(powerSuspended.expressiveMotionDowngraded)

        val reducedMotion = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            hardwareTier = DeviceHardwareTier.STANDARD,
            reducedMotion = true,
            motionProfile = MotionProfile.EXPRESSIVE,
        )
        assertFalse(reducedMotion.expressiveMotionEnabled)
        assertTrue(reducedMotion.expressiveMotionDowngraded)

        val standardPack = UiEffectsPolicy.resolve(
            crtPreference = true,
            glassPreference = true,
            hardwareTier = DeviceHardwareTier.CONSTRAINED,
            motionProfile = MotionProfile.STANDARD,
        )
        assertFalse(standardPack.expressiveMotionEnabled)
        assertFalse(standardPack.expressiveMotionDowngraded)

        // Constrained hardware downgrades EXPRESSIVE layout packs to STANDARD non-collapsed motion
        val downgradedTokens = MotionResolver.resolve(
            layout = LayoutPacks.CYBERPUNK,
            uiEffectsState = constrained,
            reducedMotion = false,
        )
        assertFalse(downgradedTokens.isMotionCollapsed)
        assertFalse(downgradedTokens.isExpressiveActive)
        assertEquals(MotionProfile.STANDARD, downgradedTokens.effectiveProfile)
        assertEquals(MotionResolver.STANDARD_SETTLE_DURATION_MS, downgradedTokens.settleDurationMs)
    }

    private fun assertContrast(label: String, fg: Color, bg: Color, minRatio: Double) {
        val ratio = ColorContrast.contrastRatio(fg, bg)
        assertTrue(
            "$label contrast was ${"%.2f".format(ratio)} (< $minRatio)",
            ratio >= minRatio,
        )
    }
}
