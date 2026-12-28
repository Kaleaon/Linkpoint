package app.linkpoint.viewer.theme

import androidx.compose.ui.graphics.Color
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.PrefsKeyRegistry
import app.linkpoint.viewer.data.SettingsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomThemeCodecTest {

    @Test
    fun editableTokensAndContrastPairsMatchUpstreamSchema() {
        assertEquals(15, CustomThemeCodec.EDITABLE_THEME_TOKENS.size)
        assertEquals(
            setOf("onerr", "onok", "onwarn", "muted"),
            CustomThemeCodec.OPTIONAL_THEME_TOKENS,
        )
        assertEquals(34, CustomThemeCodec.CUSTOM_THEME_CONTRAST_PAIRS.size)
        assertEquals(11, CustomThemeCodec.EDITABLE_THEME_TOKENS.count { !it.optional })
        assertEquals(4, CustomThemeCodec.EDITABLE_THEME_TOKENS.count { it.optional })
        assertTrue(CustomThemeCodec.EDITABLE_THEME_TOKENS.all { it.labelRes != 0 })
        assertEquals(
            CustomThemeCodec.EDITABLE_THEME_TOKENS.size,
            CustomThemeCodec.EDITABLE_THEME_TOKENS.map { it.labelRes }.toSet().size,
        )
        assertTrue(CustomThemeCodec.CUSTOM_THEME_CONTRAST_PAIRS.all { it.labelRes != 0 })
        assertEquals(
            CustomThemeCodec.CUSTOM_THEME_CONTRAST_PAIRS.size,
            CustomThemeCodec.CUSTOM_THEME_CONTRAST_PAIRS.map { it.labelRes }.toSet().size,
        )
        assertEquals(
            R.string.theme_studio_token_pri,
            CustomThemeCodec.EDITABLE_THEME_TOKENS.first { it.key == "pri" }.labelRes,
        )
    }

    @Test
    fun normalizeHexExpandsThreeDigitHexToSixDigitUppercase() {
        assertEquals("#AABBCC", CustomThemeCodec.normalizeHexColor("#abc"))
        assertEquals("#00FF88", CustomThemeCodec.normalizeHexColor("  #0f8  "))
        assertEquals("#1234AB", CustomThemeCodec.normalizeHexColor("#1234ab"))
    }

    @Test
    fun validateThemeJsonAcceptsValidV1AndNormalizesHexAndName() {
        val longName = "   " + "A".repeat(60) + "   "
        val json = """
            {
              "version": 1,
              "name": "$longName",
              "colors": {
                "pri": "#0f8",
                "sec": "#ffbd58",
                "sec2": "#00e477",
                "bg": "#0a0f0e",
                "surf": "#181d1b",
                "surf2": "#262b2a",
                "ink": "#dfe3e1",
                "ink2": "#b9cbb9",
                "ok": "#61ff97",
                "warn": "#ffba4b",
                "err": "#ffb4ab"
              }
            }
        """.trimIndent()

        val result = CustomThemeCodec.validateThemeJson(json)
        assertTrue(result.errors.joinToString(), result.valid)
        val theme = requireNotNull(result.theme)
        assertEquals(1, theme.version)
        assertTrue(theme.active)
        assertEquals("A".repeat(48), theme.name)
        assertEquals("#00FF88", theme.colors["pri"])
        assertEquals("#0A0F0E", theme.colors["bg"])
        // Optional tokens absent in v1 payload stay absent so base palette fills them at runtime.
        assertFalse(theme.colors.containsKey("onerr"))
        assertFalse(theme.colors.containsKey("onok"))
        assertFalse(theme.colors.containsKey("onwarn"))
        assertFalse(theme.colors.containsKey("muted"))
    }

    @Test
    fun validateThemeJsonRejectsMalformedOversizedUnsupportedVersionAndMissingTokens() {
        val emptyResult = CustomThemeCodec.validateThemeJson("")
        assertFalse(emptyResult.valid)
        assertEquals(listOf(ThemeValidationError.EmptyInput), emptyResult.errors)

        val arrayResult = CustomThemeCodec.validateThemeJson("[]")
        assertFalse(arrayResult.valid)
        assertEquals(listOf(ThemeValidationError.NonObjectRoot("Array")), arrayResult.errors)

        val syntaxResult = CustomThemeCodec.validateThemeJson("{not-json")
        assertFalse(syntaxResult.valid)
        assertTrue(syntaxResult.errors.single() is ThemeValidationError.InvalidJsonSyntax)

        val oversized = "{\"version\":1,\"colors\":{},\"pad\":\"${"x".repeat(CustomThemeCodec.MAX_THEME_FILE_SIZE + 2048)}\"}"
        val oversizedResult = CustomThemeCodec.validateThemeJson(oversized)
        assertFalse(oversizedResult.valid)
        val fileTooLarge = oversizedResult.errors.single() as ThemeValidationError.FileTooLarge
        assertEquals(500, fileTooLarge.maxKb)
        assertTrue(fileTooLarge.sizeKb > fileTooLarge.maxKb)

        val v2Result = CustomThemeCodec.validateThemeJson(
            """{"version":2,"colors":{"pri":"#111","sec":"#111","sec2":"#111","bg":"#111","surf":"#111","surf2":"#111","ink":"#fff","ink2":"#fff","ok":"#0f0","warn":"#ff0","err":"#f00"}}""",
        )
        assertFalse(v2Result.valid)
        assertEquals(
            listOf(ThemeValidationError.UnsupportedVersion(version = "2", supportedVersion = 1)),
            v2Result.errors,
        )

        val missingColorsResult = CustomThemeCodec.validateThemeJson("""{"version":1}""")
        assertFalse(missingColorsResult.valid)
        assertEquals(listOf(ThemeValidationError.MissingColorsObject), missingColorsResult.errors)

        val missingPriResult = CustomThemeCodec.validateThemeJson(
            """{"version":1,"colors":{"sec":"#111","sec2":"#111","bg":"#111","surf":"#111","surf2":"#111","ink":"#fff","ink2":"#fff","ok":"#0f0","warn":"#ff0","err":"#f00"}}""",
        )
        assertFalse(missingPriResult.valid)
        assertEquals(
            listOf(ThemeValidationError.MissingRequiredToken(tokenKey = "pri", labelRes = R.string.theme_studio_token_pri)),
            missingPriResult.errors,
        )

        val nonStringResult = CustomThemeCodec.validateThemeJson(
            """{"version":1,"colors":{"pri":123,"sec":"#111","sec2":"#111","bg":"#111","surf":"#111","surf2":"#111","ink":"#fff","ink2":"#fff","ok":"#0f0","warn":"#ff0","err":"#f00"}}""",
        )
        assertFalse(nonStringResult.valid)
        assertEquals(
            listOf(ThemeValidationError.NonStringToken(tokenKey = "pri", actualType = "Integer")),
            nonStringResult.errors,
        )

        val badOptionalResult = CustomThemeCodec.validateThemeJson(
            """{"version":1,"colors":{"pri":"#111","sec":"#111","sec2":"#111","bg":"#111","surf":"#111","surf2":"#111","ink":"#fff","ink2":"#fff","ok":"#0f0","warn":"#ff0","err":"#f00","muted":"not-hex"}}""",
        )
        assertFalse(badOptionalResult.valid)
        assertEquals(
            listOf(ThemeValidationError.InvalidHexColor(tokenKey = "muted", rawValue = "not-hex")),
            badOptionalResult.errors,
        )
    }

    @Test
    fun auditCustomThemeContrastFlagsAllLowContrastPairs() {
        val base = Palettes.byKey("ink")
        val fallback = CustomThemeCodec.fallbackColorsForPalette(base)
        // Set ink2 equal to surf and onwarn equal to warn -> guaranteed 1.0:1 warnings
        val lowContrastColors = fallback.toMutableMap().apply {
            put("ink2", getValue("surf"))
            put("onwarn", getValue("warn"))
        }

        val warnings = CustomThemeCodec.auditCustomThemeContrast(lowContrastColors, fallback)
        assertTrue(warnings.any { it.labelRes == R.string.theme_studio_contrast_ink2_surf && it.ratio < 1.1 })
        assertTrue(warnings.any { it.labelRes == R.string.theme_studio_contrast_onwarn_warn && it.ratio < 1.1 })
    }

    @Test
    fun jsonAndBase64UrlShareLinkRoundTrip() {
        val base = Palettes.byKey("ink")
        val theme = CustomThemeCodec.themeFromPalette(base, name = "Midnight Phosphor", active = true)
        val json = CustomThemeCodec.toJsonString(theme, pretty = true)
        val validated = CustomThemeCodec.validateThemeJson(json)
        assertTrue(validated.valid)
        assertEquals("Midnight Phosphor", validated.theme?.name)
        assertEquals(15, validated.theme?.colors?.size)

        val encoded = CustomThemeCodec.encodeSharedTheme(theme)
        assertFalse(encoded.contains('+'))
        assertFalse(encoded.contains('/'))
        assertFalse(encoded.contains('='))
        assertEquals(theme.colors, CustomThemeCodec.decodeSharedTheme(encoded)?.colors)

        val padded = when (encoded.length % 4) {
            2 -> "$encoded=="
            3 -> "$encoded="
            else -> encoded
        }
        assertEquals(theme.colors, CustomThemeCodec.decodeSharedTheme(padded)?.colors)

        val shareLink = CustomThemeCodec.encodeShareLink(theme)
        assertTrue(shareLink.startsWith(CustomThemeCodec.SHARE_LINK_PREFIX))
        val decodedFromLink = CustomThemeCodec.decodeSharedTheme(shareLink)
        assertNotNull(decodedFromLink)
        assertEquals("Midnight Phosphor", decodedFromLink?.name)
        assertNull(CustomThemeCodec.decodeSharedTheme("not-valid-base64!!!"))
    }

    @Test
    fun mergeWithPaletteRespectsOptionalTokenOverridesInThemeBuilders() {
        val base = Palettes.byKey("ink")
        val customColors = CustomThemeCodec.fallbackColorsForPalette(base).toMutableMap().apply {
            put("bg", "#0A0A0A")
            put("surf", "#141414")
            put("surf2", "#202020")
            put("err", "#FF8A80")
            put("onerr", "#1A0000")
            put("ok", "#69F0AE")
            put("onok", "#002411")
            put("warn", "#FFD54F")
            put("onwarn", "#261800")
            put("muted", "#B0C4DE")
        }
        val custom = CustomTheme(
            version = 1,
            active = true,
            name = "Custom Overrides",
            colors = customColors,
        )

        val merged = CustomThemeCodec.mergeWithPalette(base, custom)
        assertNotNull(merged.surfaceDim)
        assertNotNull(merged.surfaceContainerLowest)
        assertNotNull(merged.surfaceContainerLow)
        assertNotNull(merged.surfaceContainer)
        assertNotNull(merged.surfaceContainerHigh)
        assertNotNull(merged.surfaceContainerHighest)
        assertNotNull(merged.surfaceBright)

        val scheme = buildLinkpointColorScheme(merged, LayoutPacks.DEFAULT)
        val extra = buildLinkpointExtraColors(merged, LayoutPacks.DEFAULT)

        assertEquals(Color(0xFF0A0A0A), scheme.background)
        assertEquals(Color(0xFF141414), scheme.surface)
        assertEquals(Color(requireNotNull(merged.surfaceContainerHigh)), scheme.surfaceContainerHigh)
        assertEquals(Color(0xFF1A0000), scheme.onError)
        assertEquals(Color(0xFF002411), extra.onOk)
        assertEquals(Color(0xFF261800), extra.onWarn)
        assertEquals(Color(0xFFB0C4DE), extra.mutedOnSurface)
    }

    @Test
    fun deriveCustomSurfaceTokensHandlesLightDarkEqualSurfaceAndMissingInputs() {
        assertTrue(CustomThemeCodec.deriveCustomSurfaceTokens(emptyMap()).isEmpty())
        assertTrue(CustomThemeCodec.deriveCustomSurfaceTokens(mapOf("pri" to "#1D4ED8")).isEmpty())

        val lightDerived = CustomThemeCodec.deriveCustomSurfaceTokens(LIGHT_CUSTOM_COLORS)
        val lightLowest = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(lightDerived.getValue("surfaceContainerLowest"))),
        )
        val lightLow = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(lightDerived.getValue("surfaceContainerLow"))),
        )
        val lightDefault = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(lightDerived.getValue("surfaceContainer"))),
        )
        val lightHigh = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(lightDerived.getValue("surfaceContainerHigh"))),
        )
        val lightHighest = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(lightDerived.getValue("surfaceContainerHighest"))),
        )
        val lightBright = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(lightDerived.getValue("surfaceBright"))),
        )
        val lightDim = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(lightDerived.getValue("surfaceDim"))),
        )
        assertTrue(lightLowest >= lightLow)
        assertTrue(lightLow >= lightDefault)
        assertTrue(lightDefault >= lightHigh)
        assertTrue(lightHigh >= lightHighest)
        assertTrue(lightBright >= lightDim)
        assertTrue(
            ColorContrast.contrastRatio(
                requireNotNull(CustomThemeCodec.parseHexToColor(lightDerived.getValue("onpriC"))),
                requireNotNull(CustomThemeCodec.parseHexToColor(lightDerived.getValue("priC"))),
            ) >= ColorContrast.WCAG_AA_TEXT,
        )
        assertNotNull(lightDerived["outv"])

        val darkDerived = CustomThemeCodec.deriveCustomSurfaceTokens(DARK_CUSTOM_COLORS)
        val darkLowest = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(darkDerived.getValue("surfaceContainerLowest"))),
        )
        val darkLow = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(darkDerived.getValue("surfaceContainerLow"))),
        )
        val darkDefault = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(darkDerived.getValue("surfaceContainer"))),
        )
        val darkHigh = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(darkDerived.getValue("surfaceContainerHigh"))),
        )
        val darkHighest = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(darkDerived.getValue("surfaceContainerHighest"))),
        )
        val darkBright = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(darkDerived.getValue("surfaceBright"))),
        )
        val darkDim = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(darkDerived.getValue("surfaceDim"))),
        )
        assertTrue(darkLowest <= darkLow)
        assertTrue(darkLow <= darkDefault)
        assertTrue(darkDefault <= darkHigh)
        assertTrue(darkHigh <= darkHighest)
        assertTrue(darkDim <= darkBright)
        assertTrue(
            ColorContrast.contrastRatio(
                requireNotNull(CustomThemeCodec.parseHexToColor(darkDerived.getValue("onpriC"))),
                requireNotNull(CustomThemeCodec.parseHexToColor(darkDerived.getValue("priC"))),
            ) >= ColorContrast.WCAG_AA_TEXT,
        )

        val lightSame = CustomThemeCodec.deriveCustomSurfaceTokens(
            mapOf(
                "bg" to "#FFFFFF",
                "surf" to "#FFFFFF",
                "surf2" to "#FFFFFF",
                "pri" to "#1D4ED8",
                "ink" to "#0F172A",
                "ink2" to "#334155",
            ),
        )
        assertTrue(
            ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(lightSame.getValue("surfaceContainerLowest"))),
            ) > ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(lightSame.getValue("surfaceContainerLow"))),
            ),
        )
        assertTrue(
            ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(lightSame.getValue("surfaceContainerLow"))),
            ) > ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(lightSame.getValue("surfaceContainer"))),
            ),
        )
        assertTrue(
            ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(lightSame.getValue("surfaceContainer"))),
            ) > ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(lightSame.getValue("surfaceContainerHigh"))),
            ),
        )

        val darkSame = CustomThemeCodec.deriveCustomSurfaceTokens(
            mapOf(
                "bg" to "#0A0F14",
                "surf" to "#111827",
                "surf2" to "#111827",
                "pri" to "#38BDF8",
                "ink" to "#F8FAFC",
                "ink2" to "#CBD5E1",
            ),
        )
        assertTrue(
            ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(darkSame.getValue("surfaceContainerLowest"))),
            ) < ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(darkSame.getValue("surfaceContainerLow"))),
            ),
        )
        assertTrue(
            ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(darkSame.getValue("surfaceContainerLow"))),
            ) < ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(darkSame.getValue("surfaceContainer"))),
            ),
        )
        assertTrue(
            ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(darkSame.getValue("surfaceContainer"))),
            ) < ColorContrast.relativeLuminance(
                requireNotNull(CustomThemeCodec.parseHexToColor(darkSame.getValue("surfaceContainerHigh"))),
            ),
        )
    }

    @Test
    fun mergeWithPaletteDerivesSurfacesRecomputesContainersAndPreservesInactiveAndForceVoid() {
        val darkBase = Palettes.byKey("ink")
        assertSame(darkBase, CustomThemeCodec.mergeWithPalette(darkBase, null))
        val inactive = CustomTheme(
            version = 1,
            active = false,
            name = "Inactive",
            colors = LIGHT_CUSTOM_COLORS,
        )
        assertSame(darkBase, CustomThemeCodec.mergeWithPalette(darkBase, inactive))

        val lightOnDark = CustomThemeCodec.mergeWithPalette(
            darkBase,
            CustomTheme(
                version = 1,
                active = true,
                name = "Light Slate",
                colors = LIGHT_CUSTOM_COLORS,
            ),
        )
        assertTrue(lightOnDark.light)
        assertNotEquals(darkBase.c["priC"], lightOnDark.c["priC"])
        assertNotEquals(darkBase.c["outv"], lightOnDark.c["outv"])
        assertTrue(
            ColorContrast.relativeLuminance(Color(requireNotNull(lightOnDark.surfaceContainer))) >= 0.5,
        )
        val lightScheme = buildLinkpointColorScheme(lightOnDark, LayoutPacks.DEFAULT)
        assertEquals(Color(lightOnDark.c.getValue("priC")), lightScheme.primaryContainer)
        assertTrue(
            ColorContrast.contrastRatio(lightScheme.onPrimaryContainer, lightScheme.primaryContainer) >=
                ColorContrast.WCAG_AA_TEXT,
        )

        val lightBase = Palettes.ALL.first { it.light }
        val darkOnLight = CustomThemeCodec.mergeWithPalette(
            lightBase,
            CustomTheme(
                version = 1,
                active = true,
                name = "Dark Slate",
                colors = DARK_CUSTOM_COLORS,
            ),
        )
        assertFalse(darkOnLight.light)
        assertNotEquals(lightBase.c["priC"], darkOnLight.c["priC"])
        assertNotEquals(lightBase.c["outv"], darkOnLight.c["outv"])
        assertTrue(
            ColorContrast.relativeLuminance(Color(requireNotNull(darkOnLight.surfaceContainer))) < 0.5,
        )

        val voidLayout = LayoutPacks.ALL.first { it.useVoidBackground }
        val voidScheme = buildLinkpointColorScheme(lightOnDark, voidLayout)
        assertEquals(Color(0xFF000000), voidScheme.background)
        assertEquals(Color(0xFF0E0E14), voidScheme.surface)
    }

    @Test
    fun retroOsCustomThemePreservesLightPolarityMonotonicContainersAndEffects() {
        val retroOs = Palettes.byKey("retro_os")
        assertTrue(retroOs.light)
        assertNotNull(retroOs.effects)

        val customizedColors = CustomThemeCodec.fallbackColorsForPalette(retroOs).toMutableMap().apply {
            put("pri", "#0014A8")
        }
        val merged = CustomThemeCodec.mergeWithPalette(
            retroOs,
            CustomTheme(
                version = 1,
                active = true,
                name = "Retro OS Custom",
                colors = customizedColors,
            ),
        )
        assertTrue(merged.light)
        assertEquals(retroOs.effects, merged.effects)

        val derived = CustomThemeCodec.deriveCustomSurfaceTokens(customizedColors)
        val lowest = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(derived.getValue("surfaceContainerLowest"))),
        )
        val low = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(derived.getValue("surfaceContainerLow"))),
        )
        val defaultContainer = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(derived.getValue("surfaceContainer"))),
        )
        val high = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(derived.getValue("surfaceContainerHigh"))),
        )
        val highest = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(derived.getValue("surfaceContainerHighest"))),
        )
        val bright = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(derived.getValue("surfaceBright"))),
        )
        val dim = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(derived.getValue("surfaceDim"))),
        )
        assertTrue(lowest >= low)
        assertTrue(low >= defaultContainer)
        assertTrue(defaultContainer >= high)
        assertTrue(high >= highest)
        assertTrue(bright >= dim)

        // Switching bg to dark and ink to light flips polarity to dark with monotonic dark containers.
        val invertedColors = customizedColors.toMutableMap().apply {
            put("bg", "#0B1120")
            put("surf", "#111827")
            put("surf2", "#1F2937")
            put("ink", "#F8FAFC")
            put("ink2", "#CBD5E1")
        }
        val invertedMerged = CustomThemeCodec.mergeWithPalette(
            retroOs,
            CustomTheme(
                version = 1,
                active = true,
                name = "Retro OS Inverted",
                colors = invertedColors,
            ),
        )
        assertFalse(invertedMerged.light)
        assertEquals(retroOs.effects, invertedMerged.effects)

        val invertedDerived = CustomThemeCodec.deriveCustomSurfaceTokens(invertedColors)
        val invLowest = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(invertedDerived.getValue("surfaceContainerLowest"))),
        )
        val invLow = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(invertedDerived.getValue("surfaceContainerLow"))),
        )
        val invDefault = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(invertedDerived.getValue("surfaceContainer"))),
        )
        val invHigh = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(invertedDerived.getValue("surfaceContainerHigh"))),
        )
        val invHighest = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(invertedDerived.getValue("surfaceContainerHighest"))),
        )
        val invBright = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(invertedDerived.getValue("surfaceBright"))),
        )
        val invDim = ColorContrast.relativeLuminance(
            requireNotNull(CustomThemeCodec.parseHexToColor(invertedDerived.getValue("surfaceDim"))),
        )
        assertTrue(invLowest <= invLow)
        assertTrue(invLow <= invDefault)
        assertTrue(invDefault <= invHigh)
        assertTrue(invHigh <= invHighest)
        assertTrue(invDim <= invBright)
    }

    @Test
    fun mergeWithPalettePreservesPolarityAndEffectsAcrossAllCanonicalPalettes() {
        for (palette in Palettes.ALL) {
            val custom = CustomThemeCodec.themeFromPalette(palette, active = true)
            val merged = CustomThemeCodec.mergeWithPalette(palette, custom)
            assertEquals("Polarity mismatch for ${palette.key}", palette.light, merged.light)
            assertEquals("Effects mismatch for ${palette.key}", palette.effects, merged.effects)
        }
    }

    @Test
    fun auditCustomThemeContrastFlagsLowContrastStatusTokensOnDarkSurfaces() {
        val lowContrastDarkStatus = DARK_CUSTOM_COLORS.toMutableMap().apply {
            put("ok", "#166534")
            put("onok", "#FFFFFF")
            put("warn", "#92400E")
            put("onwarn", "#FFFFFF")
            put("err", "#991B1B")
            put("onerr", "#FFFFFF")
        }
        val warnings = CustomThemeCodec.auditCustomThemeContrast(lowContrastDarkStatus)
        val labels = warnings.map { it.labelRes }.toSet()
        val expectedStatusWarnings = setOf(
            R.string.theme_studio_contrast_ok_bg,
            R.string.theme_studio_contrast_ok_surf,
            R.string.theme_studio_contrast_ok_surf2,
            R.string.theme_studio_contrast_warn_bg,
            R.string.theme_studio_contrast_warn_surf,
            R.string.theme_studio_contrast_warn_surf2,
            R.string.theme_studio_contrast_err_bg,
            R.string.theme_studio_contrast_err_surf,
            R.string.theme_studio_contrast_err_surf2,
        )
        assertEquals(expectedStatusWarnings, labels)
        assertTrue(warnings.all { it.ratio < CustomThemeCodec.CONTRAST_AA_MIN })
    }

    @Test
    fun auditCustomThemeContrastFlagsDerivedContainerAndPrimaryContainerFailures() {
        val darkBase = Palettes.byKey("ink")
        val darkFallback = CustomThemeCodec.fallbackColorsForPalette(darkBase)
        assertTrue(
            CustomThemeCodec.auditCustomThemeContrast(LIGHT_CUSTOM_COLORS, darkFallback).isEmpty(),
        )

        val lightBase = Palettes.ALL.first { it.light }
        val lightFallback = CustomThemeCodec.fallbackColorsForPalette(lightBase)
        assertTrue(
            CustomThemeCodec.auditCustomThemeContrast(DARK_CUSTOM_COLORS, lightFallback).isEmpty(),
        )

        val failingColors = LIGHT_CUSTOM_COLORS.toMutableMap().apply {
            put("ink", "#94A3B8")
            put("ink2", "#CBD5E1")
        }
        val warnings = CustomThemeCodec.auditCustomThemeContrast(failingColors, darkFallback)
        val labels = warnings.map { it.labelRes }.toSet()
        assertTrue(R.string.theme_studio_contrast_ink_surface_container_low in labels)
        assertTrue(R.string.theme_studio_contrast_ink_surface_container in labels)
        assertTrue(R.string.theme_studio_contrast_ink_surface_container_high in labels)
        assertTrue(R.string.theme_studio_contrast_ink_pric in labels)
        assertTrue(R.string.theme_studio_contrast_ink2_surface_container_low in labels)
        assertTrue(R.string.theme_studio_contrast_ink2_surface_container in labels)
        assertTrue(R.string.theme_studio_contrast_ink2_surface_container_high in labels)
    }

    private companion object {
        val LIGHT_CUSTOM_COLORS = mapOf(
            "bg" to "#F8FAFC",
            "surf" to "#FFFFFF",
            "surf2" to "#E2E8F0",
            "ink" to "#0F172A",
            "ink2" to "#334155",
            "muted" to "#475569",
            "pri" to "#1D4ED8",
            "sec" to "#0F766E",
            "sec2" to "#7C3AED",
            "ok" to "#166534",
            "onok" to "#FFFFFF",
            "warn" to "#92400E",
            "onwarn" to "#FFFFFF",
            "err" to "#991B1B",
            "onerr" to "#FFFFFF",
        )

        val DARK_CUSTOM_COLORS = mapOf(
            "bg" to "#0B1120",
            "surf" to "#111827",
            "surf2" to "#1F2937",
            "ink" to "#F8FAFC",
            "ink2" to "#CBD5E1",
            "muted" to "#94A3B8",
            "pri" to "#38BDF8",
            "sec" to "#34D399",
            "sec2" to "#FBBF24",
            "ok" to "#4ADE80",
            "onok" to "#052E16",
            "warn" to "#FBBF24",
            "onwarn" to "#451A03",
            "err" to "#FCA5A5",
            "onerr" to "#450A0A",
        )
    }

    @Test
    fun prefsKeyRegistryRegistersCustomThemeKeyUnderAppearanceUi() {
        val spec = PrefsKeyRegistry.EXACT_KEYS.find { it.key == Prefs.KEY_CUSTOM_THEME_JSON }
        assertNotNull(spec)
        assertEquals(SettingsCategory.APPEARANCE_UI, spec?.category)
    }
}
