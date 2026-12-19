package app.linkpoint.viewer.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Exhaustive JVM contract tests for Linkpoint's semantic look token architecture:
 * 1. All 17 [LayoutPack] entries declare non-null, valid [LayoutLook] tokens matching `layouts.js`.
 * 2. [LookResolver.resolve] enforces WCAG 2.2 AA contrast (>= 4.5:1 text, >= 3.0:1 chrome) across
 *    all 56 palettes × 17 layout packs (952 combinations).
 * 3. `SkinNativeControls.kt` renders skin-native indicators for all 17 packs with zero stock
 *    Material 3 fallbacks.
 * 4. Screen files under `app/src/main/kotlin/app/linkpoint/viewer/ui/` (excluding `components/`)
 *    contain zero raw Material 3 interactive control imports or call sites.
 * 5. Refactored chrome/screen files consume `LocalLinkpointLook` / `LookResolver`.
 */
class LookTokenAndControlContractTest {

    private fun resolveAppDir(): File {
        val direct = File("src/main/kotlin/app/linkpoint/viewer")
        if (direct.exists()) return File(".")
        val nested = File("app/src/main/kotlin/app/linkpoint/viewer")
        if (nested.exists()) return File("app")
        error("Could not locate app module from ${File(".").absolutePath}")
    }

    private fun readAppSource(relPath: String): String = File(resolveAppDir(), relPath).readText()

    private fun loadSkinContractsSurfaceTreatments(): Map<NavChrome, SurfaceTreatment> {
        val file = File(resolveAppDir(), "src/main/design-tokens/skin-contracts.v1.json")
        assertTrue("Expected checked-in skin-contracts.v1.json at ${file.path}", file.isFile)
        val root = JSONObject(Files.readString(file.toPath(), Charsets.UTF_8))
        val navChromeArray = root.getJSONArray("navChrome")
        val result = linkedMapOf<NavChrome, SurfaceTreatment>()
        for (i in 0 until navChromeArray.length()) {
            val entry = navChromeArray.getJSONObject(i)
            val chrome = NavChrome.valueOf(entry.getString("name"))
            val treatment = SurfaceTreatment.valueOf(entry.getString("surfaceTreatment"))
            val previous = result.put(chrome, treatment)
            assertNull("Duplicate navChrome entry '$chrome' in skin-contracts.v1.json", previous)
        }
        return result
    }

    private fun loadCanonicalShadowPolicies(): Map<String, ShadowPolicy> {
        val file = File(resolveAppDir(), "src/main/design-tokens/canonical-tokens.json")
        assertTrue("Expected checked-in canonical-tokens.json at ${file.path}", file.isFile)
        val root = JSONObject(Files.readString(file.toPath(), Charsets.UTF_8))
        val layouts = root.getJSONArray("layouts")
        val result = linkedMapOf<String, ShadowPolicy>()
        for (i in 0 until layouts.length()) {
            val entry = layouts.getJSONObject(i)
            val key = entry.getString("androidKey")
            val policy = ShadowPolicy.valueOf(entry.getString("shadowPolicy"))
            result[key] = policy
        }
        return result
    }

    @Test
    fun all21LayoutPacksProvideValidSemanticLookTokensMatchingCanonicalDefinitions() {
        assertEquals(21, LayoutPacks.ALL.size)
        for (pack in LayoutPacks.ALL) {
            assertNotNull("${pack.key} must declare LayoutLook", pack.look)
            assertTrue("${pack.key} gap must be non-negative", pack.look.gap.value >= 0f)
        }

        // Verify canonical packs match linkpoint-design layouts.js
        assertEquals(CardStyle.BOX, LayoutPacks.TERMINAL.look.card)
        assertEquals(HeadStyle.STACK, LayoutPacks.TERMINAL.look.head)
        assertEquals(SegStyle.FILL, LayoutPacks.TERMINAL.look.seg)
        assertTrue(LayoutPacks.TERMINAL.look.chips)

        assertEquals(CardStyle.BOX, LayoutPacks.PIP_BOY.look.card)
        assertEquals(HeadStyle.STACK, LayoutPacks.PIP_BOY.look.head)
        assertEquals(SegStyle.FILL, LayoutPacks.PIP_BOY.look.seg)

        assertEquals(CardStyle.RULE, LayoutPacks.SWISS.look.card)
        assertEquals(HeadStyle.STACK, LayoutPacks.SWISS.look.head)
        assertEquals(SegStyle.TEXT, LayoutPacks.SWISS.look.seg)
        assertFalse(LayoutPacks.SWISS.look.chips)
        assertEquals(16.dp, LayoutPacks.SWISS.look.gap)

        assertEquals(CardStyle.BOX, LayoutPacks.BRUTALIST.look.card)
        assertEquals(HeadStyle.STACK, LayoutPacks.BRUTALIST.look.head)
        assertEquals(SegStyle.TEXT, LayoutPacks.BRUTALIST.look.seg)
        assertFalse(LayoutPacks.BRUTALIST.look.chips)
        assertEquals(4.dp, LayoutPacks.BRUTALIST.look.gap)

        assertEquals(CardStyle.BEVEL, LayoutPacks.SKEUOMORPH.look.card)
        assertEquals(HeadStyle.STACK, LayoutPacks.SKEUOMORPH.look.head)
        assertEquals(SegStyle.FILL, LayoutPacks.SKEUOMORPH.look.seg)

        assertEquals(CardStyle.CAP, LayoutPacks.LCARS.look.card)
        assertEquals(HeadStyle.SWEEP, LayoutPacks.LCARS.look.head)
        assertEquals(SegStyle.FILL, LayoutPacks.LCARS.look.seg)
        assertTrue(LayoutPacks.LCARS.look.chips)

        assertEquals(CardStyle.FLAT, LayoutPacks.METRO.look.card)
        assertEquals(HeadStyle.PIVOT, LayoutPacks.METRO.look.head)
        assertEquals(SegStyle.PIVOT, LayoutPacks.METRO.look.seg)
        assertFalse(LayoutPacks.METRO.look.chips)
        assertTrue("Metro must use pure-black void background", LayoutPacks.METRO.useVoidBackground)

        assertEquals(CardStyle.RULE, LayoutPacks.RULE_RAIL.look.card)
        assertEquals(HeadStyle.RULE, LayoutPacks.RULE_RAIL.look.head)
        assertEquals(SegStyle.TEXT, LayoutPacks.RULE_RAIL.look.seg)
        assertFalse(LayoutPacks.RULE_RAIL.look.chips)

        assertEquals(CardStyle.QUIET, LayoutPacks.PRESS.look.card)
        assertEquals(HeadStyle.EDITORIAL, LayoutPacks.PRESS.look.head)
        assertEquals(SegStyle.TEXT, LayoutPacks.PRESS.look.seg)
        assertFalse(LayoutPacks.PRESS.look.chips)
        assertNotNull("Press editorial layout must define reading measure", LayoutPacks.PRESS.look.measure)

        assertEquals(CardStyle.GLOSS, LayoutPacks.FRUTIGER_AERO.look.card)
        assertEquals(CardStyle.FROSTED, LayoutPacks.LIQUID_GLASS.look.card)
        assertEquals(CardStyle.TONAL, LayoutPacks.M3_EXPRESSIVE.look.card)
        assertEquals(CardStyle.CHAMFER, LayoutPacks.STARGATE.look.card)
        assertEquals(CardStyle.CHAMFER, LayoutPacks.CYBERPUNK.look.card)
        assertEquals(4.dp, LayoutPacks.CYBERPUNK.look.gap)

        // Canonical retro_os resolves cleanly alongside saved win95 keys
        assertEquals(LayoutPacks.WIN95, LayoutPacks.byKey("retro_os"))
        assertEquals(LayoutPacks.WIN95, LayoutPacks.byKey("retro-os"))
        assertEquals(LayoutPacks.WIN95, LayoutPacks.byKey("win95"))
        assertTrue(LayoutPacks.isCanonical("retro_os"))
        assertTrue(LayoutPacks.isCanonical("retro-os"))
        assertTrue(LayoutPacks.isCanonical("win95"))
        assertEquals(HeadStyle.STACK, LayoutPacks.WIN95.look.head)
        assertEquals(CardStyle.BOX, LayoutPacks.WIN95.look.card)
        assertEquals(SegStyle.FILL, LayoutPacks.WIN95.look.seg)
        assertTrue(LayoutPacks.WIN95.look.chips)
        assertEquals(8.dp, LayoutPacks.WIN95.look.gap)
    }

    @Test
    fun all21LayoutPacksMatchSkinContractsSurfaceTreatmentAndShadowPolicy() {
        val expectedTreatments = loadSkinContractsSurfaceTreatments()
        assertEquals(
            "skin-contracts.v1.json must define every NavChrome value",
            NavChrome.entries.toSet(),
            expectedTreatments.keys,
        )

        val canonicalShadowPolicies = loadCanonicalShadowPolicies()
        assertEquals(14, canonicalShadowPolicies.size)

        val expectedNoneKeys = setOf(
            LayoutPacks.BRUTALIST.key,
            LayoutPacks.LCARS.key,
            LayoutPacks.METRO.key,
        )
        val expectedBevelKeys = setOf(LayoutPacks.WIN95.key)
        val palette = Palettes.ALL.first()

        assertEquals(21, LayoutPacks.ALL.size)
        for (pack in LayoutPacks.ALL) {
            val contractTreatment = expectedTreatments.getValue(pack.navChrome)
            assertEquals(
                "${pack.key} (${pack.navChrome}) surfaceTreatmentFor must match skin-contracts.v1.json",
                contractTreatment,
                LookResolver.surfaceTreatmentFor(pack),
            )

            val expectedShadowPolicy = when (pack.key) {
                in expectedNoneKeys -> ShadowPolicy.NONE
                in expectedBevelKeys -> ShadowPolicy.BEVEL
                else -> ShadowPolicy.ELEVATED
            }
            assertEquals(
                "${pack.key} shadowPolicy must match layout-schema.v3.json contract",
                expectedShadowPolicy,
                pack.shadowPolicy,
            )
            canonicalShadowPolicies[pack.key]?.let { canonicalPolicy ->
                assertEquals(
                    "${pack.key} shadowPolicy must match canonical-tokens.json",
                    canonicalPolicy,
                    pack.shadowPolicy,
                )
            }

            val scheme = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val resolved = LookResolver.resolve(pack, scheme, extra)
            assertEquals(
                "${pack.key} resolved.surfaceTreatment must match skin-contracts.v1.json",
                contractTreatment,
                resolved.surfaceTreatment,
            )
            assertEquals(
                "${pack.key} resolved.shadowPolicy must match pack.shadowPolicy",
                expectedShadowPolicy,
                resolved.shadowPolicy,
            )
            assertEquals(
                "${pack.key} resolved.elevatedChrome must derive from shadowPolicy == ELEVATED",
                expectedShadowPolicy == ShadowPolicy.ELEVATED,
                resolved.elevatedChrome,
            )
        }

        // Explicit checks for the 5 previously drifted SurfaceTreatment skins
        assertEquals(SurfaceTreatment.FROSTED, LookResolver.surfaceTreatmentFor(LayoutPacks.ORBITAL))
        assertEquals(SurfaceTreatment.FROSTED, LookResolver.surfaceTreatmentFor(LayoutPacks.PSP_XMB))
        assertEquals(SurfaceTreatment.GLOSS, LookResolver.surfaceTreatmentFor(LayoutPacks.MAC_AQUA))
        assertEquals(SurfaceTreatment.BEVEL, LookResolver.surfaceTreatmentFor(LayoutPacks.WIN95))
        assertEquals(SurfaceTreatment.BEVEL, LookResolver.surfaceTreatmentFor(LayoutPacks.WINAMP))
    }

    @Test
    fun lookResolverEnforcesWcagContrastAcrossAll64PalettesBy21LayoutPacks() {
        assertEquals(64, Palettes.ALL.size)
        assertEquals(21, LayoutPacks.ALL.size)
        val expectedTreatments = loadSkinContractsSurfaceTreatments()
        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val tag = "${palette.key} × ${layout.key}"
                val scheme = buildLinkpointColorScheme(palette, layout)
                val extra = buildLinkpointExtraColors(palette, layout)
                val resolved = LookResolver.resolve(layout, scheme, extra)

                assertEquals(layout.look, resolved.look)
                assertEquals(layout.key, resolved.layoutKey)
                val expectedTreatment = expectedTreatments.getValue(layout.navChrome)
                assertEquals("$tag surfaceTreatment must match skin-contracts.v1.json", expectedTreatment, resolved.surfaceTreatment)
                assertEquals("$tag shadowPolicy must match LayoutPack", layout.shadowPolicy, resolved.shadowPolicy)
                assertEquals(
                    "$tag elevatedChrome must derive from shadowPolicy == ELEVATED",
                    layout.shadowPolicy == ShadowPolicy.ELEVATED,
                    resolved.elevatedChrome,
                )
                assertNotNull("$tag controlTrackShape must be resolved", resolved.controlTrackShape)
                assertNotNull("$tag progressTrackShape must be resolved", resolved.progressTrackShape)
                assertTrue("$tag controlBorderWidth must be >= 1dp", resolved.controlBorderWidth >= 1.dp)
                assertNotNull("$tag controlThumbShape must be resolved", resolved.controlThumbShape)
                assertNotNull("$tag checkboxShape must be resolved", resolved.checkboxShape)
                assertNotNull("$tag radioShape must be resolved", resolved.radioShape)
                assertNotNull("$tag sliderTrackStyle must be resolved", resolved.sliderTrackStyle)
                assertNotNull("$tag avatarClipShape must be resolved", resolved.avatarClipShape)
                assertNotNull("$tag loginHeaderStyle must be resolved", resolved.loginHeaderStyle)
                assertNotNull("$tag previewCardChrome must be resolved", resolved.previewCardChrome)

                // Text contrast >= 4.5:1
                val cardBgRef = if (resolved.cardSurface == Color.Transparent) scheme.surface else resolved.cardSurface
                assertMinContrast("$tag cardContent vs cardSurface", resolved.cardContentColor, cardBgRef, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag headerFg vs headerBg", resolved.headerForeground, resolved.headerBackground, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag primaryButton", resolved.primaryButtonContent, resolved.primaryButtonContainer, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag tonalButton", resolved.tonalButtonContent, resolved.tonalButtonContainer, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag outlinedButton vs cardSurface", resolved.outlinedButtonContent, cardBgRef, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag textButton vs cardSurface", resolved.textButtonContent, cardBgRef, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag chipActive", resolved.chipActiveContent, resolved.chipActiveContainer, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag chipInactive", resolved.chipInactiveContent, resolved.chipInactiveContainer, ColorContrast.WCAG_AA_TEXT)
                val segActiveBgRef = if (resolved.segActiveContainer == Color.Transparent) scheme.surface else resolved.segActiveContainer
                val segInactiveBgRef = if (resolved.segInactiveContainer == Color.Transparent) scheme.surface else resolved.segInactiveContainer
                assertMinContrast("$tag segActive", resolved.segActiveContent, segActiveBgRef, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag segInactive", resolved.segInactiveContent, segInactiveBgRef, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag inputText vs inputContainer", resolved.inputTextColor, resolved.inputContainer, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag inputPlaceholder vs inputContainer", resolved.inputPlaceholderColor, resolved.inputContainer, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag controlThumbOn vs trackOn", resolved.controlThumbOn, resolved.controlTrackOn, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag controlThumbOff vs trackOff", resolved.controlThumbOff, resolved.controlTrackOff, ColorContrast.WCAG_AA_TEXT)

                // Chrome contrast >= 3.0:1
                assertMinContrast("$tag headerDivider vs cardSurface", resolved.headerDividerColor, cardBgRef, ColorContrast.WCAG_AA_CHROME)
                assertMinContrast("$tag outlinedButtonBorder vs cardSurface", resolved.outlinedButtonBorder, cardBgRef, ColorContrast.WCAG_AA_CHROME)
                assertMinContrast("$tag chipBorder vs chipInactiveContainer", resolved.chipBorderColor, resolved.chipInactiveContainer, ColorContrast.WCAG_AA_CHROME)
                assertMinContrast("$tag inputFocusedBorder vs inputContainer", resolved.inputFocusedBorder, resolved.inputContainer, ColorContrast.WCAG_AA_CHROME)
                assertMinContrast("$tag inputUnfocusedBorder vs inputContainer", resolved.inputUnfocusedBorder, resolved.inputContainer, ColorContrast.WCAG_AA_CHROME)
                assertMinContrast("$tag controlBorder vs cardSurface", resolved.controlBorder, cardBgRef, ColorContrast.WCAG_AA_CHROME)
                assertMinContrast("$tag focusRingColor vs cardSurface", resolved.focusRingColor, cardBgRef, ColorContrast.WCAG_AA_CHROME)
                assertMinContrast("$tag focusRingHaloColor vs focusRingColor", resolved.focusRingHaloColor, resolved.focusRingColor, ColorContrast.WCAG_AA_CHROME)
                assertTwoColorFocusContrast("$tag focusRing pair vs panelSurface", resolved.focusRingColor, resolved.focusRingHaloColor, resolved.panelSurface, ColorContrast.WCAG_AA_CHROME)
                assertTwoColorFocusContrast("$tag focusRing pair vs headerBackground", resolved.focusRingColor, resolved.focusRingHaloColor, resolved.headerBackground, ColorContrast.WCAG_AA_CHROME)
            }
        }
    }

    @Test
    fun skinNativeControlsHaveZeroMaterial3FallbackBranches() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/SkinNativeControls.kt")
        assertFalse("SkinNativeControls must not import Material 3 Switch", src.contains("import androidx.compose.material3.Switch"))
        assertFalse("SkinNativeControls must not import Material 3 Checkbox", src.contains("import androidx.compose.material3.Checkbox"))
        assertFalse("SkinNativeControls must not import Material 3 RadioButton", src.contains("import androidx.compose.material3.RadioButton"))
        assertFalse("SkinNativeControls must not call stock Switch(", Regex("""(?<![A-Za-z0-9_])Switch\s*\(""").containsMatchIn(src))
        assertFalse("SkinNativeControls must not call stock Checkbox(", Regex("""(?<![A-Za-z0-9_])Checkbox\s*\(""").containsMatchIn(src))
        assertFalse("SkinNativeControls must not call stock RadioButton(", Regex("""(?<![A-Za-z0-9_])RadioButton\s*\(""").containsMatchIn(src))
        assertFalse("SkinSlider must not guard custom chrome behind usesCustomChrome fallback", src.contains("usesCustomChrome"))
        assertFalse("SkinNativeControls must have zero else -> fallback branches", Regex("""\belse\s*->""").containsMatchIn(src))
        assertTrue("SkinNativeControls must consume LocalLinkpointLook", src.contains("LocalLinkpointLook"))
        assertTrue("SkinNativeControls must consume resolved.controlProfile", src.contains("resolved.controlProfile"))
    }

    @Test
    fun screenFilesHaveZeroRawMaterial3ControlImportsOrCallSites() {
        val uiDir = File(resolveAppDir(), "src/main/kotlin/app/linkpoint/viewer/ui")
        val forbiddenWidgets = listOf(
            "Button",
            "FilledTonalButton",
            "OutlinedButton",
            "TextButton",
            "ElevatedButton",
            "OutlinedTextField",
            "TextField",
            "FilterChip",
            "AssistChip",
            "InputChip",
            "SuggestionChip",
            "Switch",
            "Slider",
            "Checkbox",
            "RadioButton",
            "Card",
            "PrimaryTabRow",
            "SecondaryTabRow",
            "PrimaryScrollableTabRow",
            "SecondaryScrollableTabRow",
            "TabRow",
        )
        val importPattern = Regex("""^\s*import\s+androidx\.compose\.material3\.(${forbiddenWidgets.joinToString("|")})\s*$""", RegexOption.MULTILINE)
        val callPattern = Regex("""(?<![A-Za-z0-9_.])(${forbiddenWidgets.joinToString("|")})\s*\(""")
        val allowedComponentWrapperFiles = setOf(
            "components${File.separator}ThemedControls.kt",
            "components${File.separator}SkinNativeControls.kt",
            "components${File.separator}ConfirmDestructiveDialog.kt",
        )

        val violations = mutableListOf<String>()
        uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filterNot { it.relativeTo(uiDir).path in allowedComponentWrapperFiles }
            .forEach { file ->
                val rel = file.relativeTo(uiDir).path
                val src = file.readText()
                importPattern.findAll(src).forEach { match ->
                    violations += "$rel: forbidden M3 import '${match.groupValues[1]}'"
                }
                // Strip single-line comments before checking call sites
                val codeOnly = src.lines().joinToString("\n") { line ->
                    val idx = line.indexOf("//")
                    if (idx >= 0) line.substring(0, idx) else line
                }
                callPattern.findAll(codeOnly).forEach { match ->
                    violations += "$rel: forbidden raw M3 call '${match.groupValues[1]}('"
                }
            }

        assertTrue(
            "Screen files must use themed control wrappers instead of raw Material 3 controls:\n${violations.take(25).joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun teleportHistoryDropdownGatesAnimationsOnReducedMotion() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/TeleportHistoryDropdown.kt")
        assertTrue(
            "TeleportHistoryDropdown must read rememberReducedMotionEnabled()",
            src.contains("rememberReducedMotionEnabled()"),
        )
        assertTrue(
            "TeleportHistoryDropdown must use snap() when reduced motion is enabled",
            src.contains("snap()"),
        )
        assertTrue(
            "TeleportHistoryDropdown must use EnterTransition.None when reduced motion is enabled",
            src.contains("EnterTransition.None"),
        )
        assertTrue(
            "TeleportHistoryDropdown must use ExitTransition.None when reduced motion is enabled",
            src.contains("ExitTransition.None"),
        )
    }

    @Test
    fun refactoredChromeAndScreensUseLocalLinkpointLookAndLookResolver() {
        val chrome = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedToolChrome.kt")
        assertTrue("ThemedToolChrome must use LocalLinkpointLook", chrome.contains("LocalLinkpointLook"))
        assertTrue("ThemedToolChrome must delegate to LookResolver", chrome.contains("LookResolver."))

        val more = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt")
        assertTrue("MoreScreens must use LocalLinkpointLook", more.contains("LocalLinkpointLook"))

        val chatBar = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldChatBar.kt")
        assertTrue("WorldChatBar must use LocalLinkpointLook", chatBar.contains("LocalLinkpointLook"))

        val settingsStyle = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SettingsThemeStyle.kt")
        assertTrue("SettingsThemeStyle must delegate to LookResolver", settingsStyle.contains("LookResolver."))

        val cockpit = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/AdaptiveSplitCockpit.kt")
        assertTrue("AdaptiveSplitCockpit must use LocalLinkpointLook", cockpit.contains("LocalLinkpointLook"))
        assertFalse("AdaptiveSplitCockpit must not switch on navChrome", cockpit.contains("when (pack.navChrome)"))

        val segBar = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedSegmentedSubViewBar.kt")
        assertTrue("ThemedSegmentedSubViewBar must import LocalLinkpointLook", segBar.contains("import app.linkpoint.viewer.theme.LocalLinkpointLook"))
        assertTrue("ThemedSegmentedSubViewBar must import SegStyle", segBar.contains("import app.linkpoint.viewer.theme.SegStyle"))
        assertFalse("ThemedSegmentedSubViewBar must not switch on navChrome", segBar.contains("when (navChrome)"))

        val chat = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt")
        assertTrue("ChatScreen must gate thread strips on look.chips", chat.contains("look.chips"))

        val login = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt")
        assertTrue("LoginScreen must switch on look.loginHeaderStyle", login.contains("when (look.loginHeaderStyle)"))
        assertTrue("LoginScreen must expose login_header_swiss", login.contains("login_header_swiss"))
        assertTrue("LoginScreen must expose login_header_brutalist", login.contains("login_header_brutalist"))
        assertTrue("LoginScreen must expose login_header_skeuomorph", login.contains("login_header_skeuomorph"))
        assertTrue("LoginScreen must expose login_header_cyberpunk", login.contains("login_header_cyberpunk"))

        assertTrue("MoreScreens must consume look.avatarClipShape", more.contains("look.avatarClipShape"))
        assertTrue("MoreScreens must consume look.previewCardChrome", more.contains("look.previewCardChrome"))

        val picker = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/AppearancePicker.kt")
        assertTrue("AppearancePicker must consume LocalLinkpointLook", picker.contains("LocalLinkpointLook"))
        assertTrue("AppearancePicker must consume previewCardChrome", picker.contains("previewCardChrome"))

        val controls = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/SkinNativeControls.kt")
        assertTrue("SkinNativeControls must consume resolved.controlTrackShape", controls.contains("resolved.controlTrackShape"))
        assertTrue("SkinNativeControls must consume resolved.controlThumbShape", controls.contains("resolved.controlThumbShape"))
        assertTrue("SkinNativeControls must consume resolved.checkboxShape", controls.contains("resolved.checkboxShape"))
        assertTrue("SkinNativeControls must consume resolved.radioShape", controls.contains("resolved.radioShape"))
        assertTrue("SkinNativeControls must consume resolved.sliderTrackStyle", controls.contains("resolved.sliderTrackStyle"))
    }

    @Test
    fun allTenSemanticResolvedLookTokensHaveVerifiedUiConsumers() {
        val uiDir = File(resolveAppDir(), "src/main/kotlin/app/linkpoint/viewer/ui")
        val allUiSource = uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .joinToString("\n") { it.readText() }

        val requiredTokens = listOf(
            "cardAccentBarWidth",
            "cardAccentBarColor",
            "cardTopRuleWidth",
            "cardBottomRuleWidth",
            "segShape",
            "segActiveContainer",
            "segActiveContent",
            "segInactiveContainer",
            "segInactiveContent",
            "progressTrackShape",
            "measure",
        )
        for (token in requiredTokens) {
            assertTrue(
                "ResolvedLook.$token must be consumed under viewer/ui/",
                Regex("""\.$token\b""").containsMatchIn(allUiSource),
            )
        }
    }

    @Test
    fun shellFilesContainZeroLegacyTabEntriesLoopsAndCanonicalShellsUseNavDestination() {
        val shellFiles = listOf(
            "src/main/kotlin/app/linkpoint/viewer/ui/CanonicalPackShells.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/DesignPackShells.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/ClassicAppShells.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/Root.kt",
        )
        val tabEntriesPattern = Regex("""\bTab\.entries\b""")
        for (path in shellFiles) {
            val src = readAppSource(path)
            assertFalse(
                "$path must not iterate over legacy 5-item Tab.entries; use NavDestination.ALL_ITEMS / COMPACT_ITEMS",
                tabEntriesPattern.containsMatchIn(src),
            )
            assertFalse(
                "$path must not reference removed LocalTabBadges; read state.badgeCount(dest)",
                src.contains("LocalTabBadges"),
            )
        }

        val canonical = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/CanonicalPackShells.kt")
        assertEquals(
            "CanonicalPackShells must iterate NavDestination.ALL_ITEMS across all 4 rails",
            4,
            Regex("""NavDestination\.ALL_ITEMS\.forEach""").findAll(canonical).count(),
        )
        assertEquals(
            "CanonicalPackShells must iterate NavDestination.COMPACT_ITEMS across both compact bottom bars",
            2,
            Regex("""NavDestination\.COMPACT_ITEMS\.forEach""").findAll(canonical).count(),
        )
        assertEquals(
            "All 4 compact bottom bars must highlight More via compactSelection()",
            4,
            Regex("""state\.selectedDestination\.compactSelection\(\)\s*==\s*dest""").findAll(canonical).count(),
        )
        assertEquals(
            "All 8 canonical shell nav loops must invoke state.onSelectDestination(dest)",
            8,
            Regex("""state\.onSelectDestination\(dest\)""").findAll(canonical).count(),
        )
        assertEquals(
            "All 8 canonical shell nav loops must tag items with nav_tab_\${dest.testTagKey}",
            8,
            Regex("""testTag\("nav_tab_\$\{dest\.testTagKey\}"\)""").findAll(canonical).count(),
        )
    }

    @Test
    fun all21LayoutPacksResolveExplicitControlAndChromeTokens() {
        val palette = Palettes.ALL.first()
        val resolvedByKey = LayoutPacks.ALL.associate { layout ->
            val scheme = buildLinkpointColorScheme(palette, layout)
            val extra = buildLinkpointExtraColors(palette, layout)
            layout.key to LookResolver.resolve(layout, scheme, extra)
        }
        assertEquals(21, resolvedByKey.size)

        // Swiss Grid: 0dp rectangular controls, hairline slider, Swiss login/preview chrome
        val swiss = resolvedByKey.getValue(LayoutPacks.SWISS.key)
        assertEquals(RectangleShape, swiss.controlTrackShape)
        assertEquals(RectangleShape, swiss.controlThumbShape)
        assertEquals(RectangleShape, swiss.checkboxShape)
        assertEquals(RectangleShape, swiss.radioShape)
        assertEquals(SliderTrackStyle.HAIRLINE, swiss.sliderTrackStyle)
        assertEquals(RectangleShape, swiss.avatarClipShape)
        assertEquals(LoginHeaderStyle.SWISS_GRID_RULE, swiss.loginHeaderStyle)
        assertEquals(PreviewCardChrome.SWISS_HAIRLINE, swiss.previewCardChrome)

        // Brutalist: 0dp sharp rectangular controls, sharp slider, square avatar, Brutalist chrome
        val brutalist = resolvedByKey.getValue(LayoutPacks.BRUTALIST.key)
        assertEquals(RectangleShape, brutalist.controlTrackShape)
        assertEquals(RectangleShape, brutalist.controlThumbShape)
        assertEquals(RectangleShape, brutalist.checkboxShape)
        assertEquals(RectangleShape, brutalist.radioShape)
        assertEquals(SliderTrackStyle.SHARP, brutalist.sliderTrackStyle)
        assertEquals(RectangleShape, brutalist.avatarClipShape)
        assertEquals(LoginHeaderStyle.BRUTALIST_BLOCK, brutalist.loginHeaderStyle)
        assertEquals(PreviewCardChrome.BRUTALIST_FRAME, brutalist.previewCardChrome)

        // Skeuomorph: tactile pill/circle controls, groove slider, rounded avatar, tactile chrome
        val skeuomorph = resolvedByKey.getValue(LayoutPacks.SKEUOMORPH.key)
        assertTrue(skeuomorph.controlTrackShape is RoundedCornerShape)
        assertEquals(CircleShape, skeuomorph.controlThumbShape)
        assertTrue(skeuomorph.checkboxShape is RoundedCornerShape)
        assertEquals(CircleShape, skeuomorph.radioShape)
        assertEquals(SliderTrackStyle.TACTILE_GROOVE, skeuomorph.sliderTrackStyle)
        assertTrue(skeuomorph.avatarClipShape is RoundedCornerShape)
        assertEquals(LoginHeaderStyle.SKEUOMORPH_BEZEL, skeuomorph.loginHeaderStyle)
        assertEquals(PreviewCardChrome.SKEUOMORPH_TACTILE, skeuomorph.previewCardChrome)

        // Cyberpunk: chamfered cut-corner controls & avatar, chamfered HUD slider & chrome
        val cyberpunk = resolvedByKey.getValue(LayoutPacks.CYBERPUNK.key)
        assertTrue(cyberpunk.controlTrackShape is CutCornerShape)
        assertTrue(cyberpunk.controlThumbShape is CutCornerShape)
        assertTrue(cyberpunk.checkboxShape is CutCornerShape)
        assertTrue(cyberpunk.radioShape is CutCornerShape)
        assertEquals(SliderTrackStyle.CHAMFERED, cyberpunk.sliderTrackStyle)
        assertTrue(cyberpunk.avatarClipShape is CutCornerShape)
        assertEquals(LoginHeaderStyle.CYBERPUNK_HUD, cyberpunk.loginHeaderStyle)
        assertEquals(PreviewCardChrome.CYBERPUNK_CHAMFER, cyberpunk.previewCardChrome)

        // Verify all 21 NavChrome packs resolve explicit controlProfile and non-NONE loginHeaderStyle
        for (layout in LayoutPacks.ALL) {
            val resolved = resolvedByKey.getValue(layout.key)
            assertEquals(
                "${layout.key} controlProfile must match LookResolver.controlProfileFor",
                LookResolver.controlProfileFor(layout),
                resolved.controlProfile,
            )
            assertEquals(
                "${layout.key} controlProfile.sliderTrackStyle must match resolved.sliderTrackStyle",
                resolved.sliderTrackStyle,
                resolved.controlProfile.sliderTrackStyle,
            )
            assertTrue(
                "${layout.key} must resolve an explicit non-NONE LoginHeaderStyle",
                resolved.loginHeaderStyle != LoginHeaderStyle.NONE,
            )
        }

        // Verify distinctive packs resolve non-generic PreviewCardChrome
        assertEquals(PreviewCardChrome.LCARS_CAP, resolvedByKey.getValue(LayoutPacks.LCARS.key).previewCardChrome)
        assertEquals(PreviewCardChrome.MAC_AQUA_PINSTRIPE, resolvedByKey.getValue(LayoutPacks.MAC_AQUA.key).previewCardChrome)
        assertEquals(PreviewCardChrome.CRT_TERMINAL, resolvedByKey.getValue(LayoutPacks.PIP_BOY.key).previewCardChrome)
        assertEquals(PreviewCardChrome.CRT_TERMINAL, resolvedByKey.getValue(LayoutPacks.TERMINAL.key).previewCardChrome)
        assertEquals(PreviewCardChrome.CYBERPUNK_CHAMFER, resolvedByKey.getValue(LayoutPacks.STARGATE.key).previewCardChrome)
        assertEquals(PreviewCardChrome.METRO_FLAT, resolvedByKey.getValue(LayoutPacks.METRO.key).previewCardChrome)
        assertEquals(PreviewCardChrome.SWISS_HAIRLINE, resolvedByKey.getValue(LayoutPacks.RULE_RAIL.key).previewCardChrome)

        // Spot-check preserved existing packs & v3 surface treatments
        assertEquals(SliderTrackStyle.SEGMENTED_BLOCKS, resolvedByKey.getValue(LayoutPacks.PIP_BOY.key).sliderTrackStyle)
        assertEquals(SliderTrackStyle.SEGMENTED_PILLS, resolvedByKey.getValue(LayoutPacks.LCARS.key).sliderTrackStyle)
        assertEquals(LoginHeaderStyle.DOCK_PILL, resolvedByKey.getValue(LayoutPacks.POLISHED.key).loginHeaderStyle)
        assertEquals(LoginHeaderStyle.COMPACT_STRIP, resolvedByKey.getValue(LayoutPacks.COMPACT.key).loginHeaderStyle)
        assertEquals(LoginHeaderStyle.ART_DECO_RULE, resolvedByKey.getValue(LayoutPacks.RULE_RAIL.key).loginHeaderStyle)
        assertEquals(LoginHeaderStyle.METRO_PIVOT, resolvedByKey.getValue(LayoutPacks.METRO.key).loginHeaderStyle)
        assertEquals(PreviewCardChrome.STANDARD, resolvedByKey.getValue(LayoutPacks.POLISHED.key).previewCardChrome)
        assertEquals(PreviewCardChrome.LIQUID_GLASS, resolvedByKey.getValue(LayoutPacks.LIQUID_GLASS.key).previewCardChrome)
        assertEquals(SurfaceTreatment.BEVEL, resolvedByKey.getValue(LayoutPacks.SKEUOMORPH.key).surfaceTreatment)
        assertEquals(SurfaceTreatment.GLOSS, resolvedByKey.getValue(LayoutPacks.FRUTIGER_AERO.key).surfaceTreatment)
        assertEquals(SurfaceTreatment.FROSTED, resolvedByKey.getValue(LayoutPacks.LIQUID_GLASS.key).surfaceTreatment)
        assertEquals(SurfaceTreatment.STANDARD, resolvedByKey.getValue(LayoutPacks.POLISHED.key).surfaceTreatment)
    }

    @Test
    fun sharpZeroDpCanonicalPacksResolveStrictlyToRectangleShapeAndRuleQuietCardsAreTransparent() {
        val palette = Palettes.ALL.first()
        val sharpCanonicalPacks = listOf(
            LayoutPacks.SWISS,
            LayoutPacks.RULE_RAIL,
            LayoutPacks.BRUTALIST,
            LayoutPacks.METRO,
            LayoutPacks.WIN95,
        )
        for (pack in sharpCanonicalPacks) {
            val scheme = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val resolved = LookResolver.resolve(pack, scheme, extra)
            assertEquals("${pack.key} buttonShape must be RectangleShape", RectangleShape, resolved.buttonShape)
            assertEquals("${pack.key} badgeShape must be RectangleShape", RectangleShape, resolved.badgeShape)
            assertEquals("${pack.key} inputShape must be RectangleShape", RectangleShape, resolved.inputShape)
            assertEquals("${pack.key} cardShape must be RectangleShape", RectangleShape, resolved.cardShape)
            assertEquals("${pack.key} panelShape must be RectangleShape", RectangleShape, resolved.panelShape)
            assertEquals("${pack.key} progressTrackShape must be RectangleShape", RectangleShape, resolved.progressTrackShape)
        }

        // RULE and QUIET cards must be transparent with no 4-sided border and single hairline rule
        for (pack in LayoutPacks.ALL.filter { it.look.card == CardStyle.RULE || it.look.card == CardStyle.QUIET }) {
            val scheme = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val resolved = LookResolver.resolve(pack, scheme, extra)
            assertEquals("${pack.key} cardSurface must be Transparent", Color.Transparent, resolved.cardSurface)
            assertNull("${pack.key} cardBorder must be null", resolved.cardBorder)
            if (pack.look.card == CardStyle.RULE) {
                assertEquals("${pack.key} must have 1.dp top rule", 1.dp, resolved.cardTopRuleWidth)
                assertEquals("${pack.key} must have 0.dp bottom rule", 0.dp, resolved.cardBottomRuleWidth)
            } else {
                assertEquals("${pack.key} must have 0.dp top rule", 0.dp, resolved.cardTopRuleWidth)
                assertEquals("${pack.key} must have 1.dp bottom rule", 1.dp, resolved.cardBottomRuleWidth)
            }
        }

        // List spacing must directly preserve pack density from layout.look.gap
        assertEquals(0.dp, LookResolver.listSpacingFor(LayoutPacks.RULE_RAIL))
        assertEquals(0.dp, LookResolver.listSpacingFor(LayoutPacks.PRESS))
        assertEquals(2.dp, LookResolver.listSpacingFor(LayoutPacks.METRO))
        assertEquals(4.dp, LookResolver.listSpacingFor(LayoutPacks.BRUTALIST))
        assertEquals(4.dp, LookResolver.listSpacingFor(LayoutPacks.CYBERPUNK))
        assertEquals(16.dp, LookResolver.listSpacingFor(LayoutPacks.SWISS))
    }

    @Test
    fun sharedChromeAndPackNativeControlsFollowLookTokens() {
        val shellPrimitives = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ShellChromePrimitives.kt")
        assertTrue("ShellTabBadgeImpl must read LocalLinkpointLook", shellPrimitives.contains("LocalLinkpointLook.current"))
        assertTrue("ShellTabBadgeImpl must use look.badgeShape", shellPrimitives.contains("shape = look.badgeShape"))
        assertFalse("ShellChromePrimitives must not hardcode CircleShape", shellPrimitives.contains("CircleShape"))

        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        assertTrue("WorldScreen must read LocalLinkpointLook", worldScreen.contains("LocalLinkpointLook.current"))
        assertTrue("WorldScreen must use look.buttonShape on HUD buttons", worldScreen.contains("shape = look.buttonShape"))
        assertTrue("WorldScreen must use ThemedDockedSheetSurface on docked tool host", worldScreen.contains("ThemedDockedSheetSurface("))

        val skinControls = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/SkinNativeControls.kt")
        for (prop in listOf("switchStyle", "checkboxStyle", "radioStyle", "sliderThumbStyle")) {
            assertTrue("SkinNativeControls must dispatch exhaustively on profile.$prop", skinControls.contains("when (profile.$prop)"))
        }

        val themedControls = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedControls.kt")
        val buttonBody = themedControls.substringAfter("fun ThemedButton(").substringBefore("fun ThemedTextField(")
        assertTrue("ThemedButton must apply bevel3DFrame", buttonBody.contains("bevel3DFrame("))
        assertTrue("ThemedButton must check WIN95_CLASSIC", buttonBody.contains("NavChrome.WIN95_CLASSIC"))
        assertTrue("ThemedButton must check WINAMP_CLASSIC", buttonBody.contains("NavChrome.WINAMP_CLASSIC"))
    }

    @Test
    fun all21LayoutPacksResolveProgressTrackShapeConsistentWithPackGeometry() {
        val palette = Palettes.ALL.first()
        val sharpKeys = setOf(
            LayoutPacks.METRO.key,
            LayoutPacks.SWISS.key,
            LayoutPacks.BRUTALIST.key,
            LayoutPacks.RULE_RAIL.key,
            LayoutPacks.WIN95.key,
            LayoutPacks.WINAMP.key,
        )
        val chamferKeys = setOf(
            LayoutPacks.CYBERPUNK.key,
            LayoutPacks.STARGATE.key,
        )
        for (pack in LayoutPacks.ALL) {
            val scheme = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val resolved = LookResolver.resolve(pack, scheme, extra)
            assertEquals(LookResolver.trackShapeFor(pack), resolved.progressTrackShape)
            when (pack.key) {
                in sharpKeys -> assertEquals(
                    "${pack.key} progressTrackShape must be RectangleShape",
                    RectangleShape,
                    resolved.progressTrackShape,
                )

                in chamferKeys -> assertTrue(
                    "${pack.key} progressTrackShape must be CutCornerShape",
                    resolved.progressTrackShape is CutCornerShape,
                )

                else -> assertTrue(
                    "${pack.key} progressTrackShape must be RoundedCornerShape",
                    resolved.progressTrackShape is RoundedCornerShape,
                )
            }
        }
    }

    @Test
    fun sharedTracksAndMigratedKitsUseLookTokensWithoutRawBorderedSurfaceCards() {
        val chrome = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedToolChrome.kt")
        val linearTrackBody = chrome.substringAfter("fun ThemedLinearTrack(").substringBefore("fun ThemedStackedTrack(")
        val stackedTrackBody = chrome.substringAfter("fun ThemedStackedTrack(")
        assertTrue("ThemedLinearTrack must keep shape optional", linearTrackBody.contains("shape: Shape? = null"))
        assertTrue("ThemedLinearTrack must default to progressTrackShape", linearTrackBody.contains("look.progressTrackShape"))
        assertTrue("ThemedLinearTrack must use controlBorderWidth", linearTrackBody.contains("look.controlBorderWidth"))
        assertTrue("ThemedStackedTrack must keep shape optional", stackedTrackBody.contains("shape: Shape? = null"))
        assertTrue("ThemedStackedTrack must default to progressTrackShape", stackedTrackBody.contains("look.progressTrackShape"))
        assertTrue("ThemedStackedTrack must use controlBorderWidth", stackedTrackBody.contains("look.controlBorderWidth"))

        val trackOverridePattern = Regex("""Themed(?:Linear|Stacked)Track\s*\([^)]*shape\s*=\s*MaterialTheme\.shapes\.""", RegexOption.DOT_MATCHES_ALL)
        for (path in listOf(
            "src/main/kotlin/app/linkpoint/viewer/ui/CacheSettingsSection.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/crystal/TeleportModalSheet.kt",
        )) {
            val src = readAppSource(path)
            assertFalse(
                "$path must not override ThemedLinearTrack/ThemedStackedTrack with MaterialTheme.shapes.*",
                trackOverridePattern.containsMatchIn(src),
            )
        }

        val borderedSurfacePattern = Regex("""(?<![A-Za-z0-9_])Surface\s*\([^)]*border\s*=""", RegexOption.DOT_MATCHES_ALL)
        val rawSurfacePattern = Regex("""(?<![A-Za-z0-9_])Surface\s*\(""")
        val migratedFiles = listOf(
            "src/main/kotlin/app/linkpoint/viewer/ui/components/StatePrimitives.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/components/LinkpointAsyncStateView.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/DestinationScreens.kt",
        )
        for (path in migratedFiles) {
            val src = readAppSource(path)
            assertTrue("$path must use ThemedCard", src.contains("ThemedCard("))
            assertTrue("$path must consume LocalLinkpointLook", src.contains("LocalLinkpointLook.current"))
            assertFalse(
                "$path must contain zero raw bordered Surface card calls",
                borderedSurfacePattern.containsMatchIn(src),
            )
        }
        assertFalse(
            "StatePrimitives.kt must contain zero raw Surface calls",
            rawSurfacePattern.containsMatchIn(readAppSource(migratedFiles[0])),
        )
        assertFalse(
            "LinkpointAsyncStateView.kt must contain zero raw Surface calls",
            rawSurfacePattern.containsMatchIn(readAppSource(migratedFiles[1])),
        )
        val destSrc = readAppSource(migratedFiles[2])
        assertEquals(
            "Grid Console severity counters must use look.badgeShape",
            3,
            Regex("""shape\s*=\s*look\.badgeShape""").findAll(destSrc).count(),
        )
    }

    private fun assertMinContrast(
        label: String,
        fg: androidx.compose.ui.graphics.Color,
        bg: androidx.compose.ui.graphics.Color,
        minRatio: Double,
    ) {
        val ratio = ColorContrast.contrastRatio(fg, bg)
        assertTrue(
            "$label contrast ratio ${"%.2f".format(ratio)}:1 is below ${"%.1f".format(minRatio)}:1",
            ratio >= minRatio - 0.01,
        )
    }

    private fun assertTwoColorFocusContrast(
        label: String,
        ring: androidx.compose.ui.graphics.Color,
        halo: androidx.compose.ui.graphics.Color,
        bg: androidx.compose.ui.graphics.Color,
        minRatio: Double,
    ) {
        val bestRatio = maxOf(
            ColorContrast.contrastRatio(ring, bg),
            ColorContrast.contrastRatio(halo, bg),
        )
        assertTrue(
            "$label best two-color contrast ratio ${"%.2f".format(bestRatio)}:1 is below ${"%.1f".format(minRatio)}:1",
            bestRatio >= minRatio - 0.01,
        )
    }
}
