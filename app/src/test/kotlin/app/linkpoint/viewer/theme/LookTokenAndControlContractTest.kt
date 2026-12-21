package app.linkpoint.viewer.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButtonColors
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.ui.components.ChamferedCornerShape
import app.linkpoint.viewer.ui.components.ChromeSurfaceDecorationKind
import app.linkpoint.viewer.ui.components.ThemedDividerStyle
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.resolveChromeSurfaceDecorationKind
import app.linkpoint.viewer.ui.components.resolveSheetShaderBottomCornerRadius
import app.linkpoint.viewer.ui.components.resolveSkinSliderAlpha
import app.linkpoint.viewer.ui.components.resolveThemedCardSurfacePolicy
import app.linkpoint.viewer.ui.components.resolveThemedClickableSurfaceColors
import app.linkpoint.viewer.ui.components.resolveThemedDividerStyle
import app.linkpoint.viewer.ui.components.resolveThemedDropdownContainerStyle
import app.linkpoint.viewer.ui.components.resolveThemedDropdownSurfacePolicy
import app.linkpoint.viewer.ui.components.resolveThemedIconButtonContainerStyle
import app.linkpoint.viewer.ui.components.resolveThemedSurfacePolicy
import app.linkpoint.viewer.ui.components.resolveThemedTabRowStyle
import app.linkpoint.viewer.ui.components.sheetTopShapeFor
import app.linkpoint.viewer.ui.previewCardAppliesBackdropInsideSurfaceClip
import app.linkpoint.viewer.ui.previewCardContainerColor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

    private fun loadSkinContractsRoot(): JsonObject {
        val file = File(resolveAppDir(), "src/main/design-tokens/skin-contracts.v1.json")
        assertTrue("Expected checked-in skin-contracts.v1.json at ${file.path}", file.isFile)
        return Json.parseToJsonElement(Files.readString(file.toPath(), Charsets.UTF_8)).jsonObject
    }

    private fun loadSkinContractsSurfaceTreatments(): Map<NavChrome, SurfaceTreatment> {
        val root = loadSkinContractsRoot()
        val navChromeArray = root.getValue("navChrome").jsonArray
        val result = linkedMapOf<NavChrome, SurfaceTreatment>()
        for (elem in navChromeArray) {
            val entry = elem.jsonObject
            val chrome = NavChrome.valueOf(entry.getValue("name").jsonPrimitive.content)
            val treatment = SurfaceTreatment.valueOf(entry.getValue("surfaceTreatment").jsonPrimitive.content)
            val previous = result.put(chrome, treatment)
            assertNull("Duplicate navChrome entry '$chrome' in skin-contracts.v1.json", previous)
        }
        return result
    }

    private fun loadCanonicalShadowPolicies(): Map<String, ShadowPolicy> {
        val file = File(resolveAppDir(), "src/main/design-tokens/canonical-tokens.json")
        assertTrue("Expected checked-in canonical-tokens.json at ${file.path}", file.isFile)
        val root = Json.parseToJsonElement(Files.readString(file.toPath(), Charsets.UTF_8)).jsonObject
        val layouts = root.getValue("layouts").jsonArray
        val result = linkedMapOf<String, ShadowPolicy>()
        for (elem in layouts) {
            val entry = elem.jsonObject
            val key = entry.getValue("androidKey").jsonPrimitive.content
            val policy = ShadowPolicy.valueOf(entry.getValue("shadowPolicy").jsonPrimitive.content)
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

        assertEquals(CardStyle.CRT, LayoutPacks.PIP_BOY.look.card)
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
        assertEquals(HeadStyle.TITLEBAR, LayoutPacks.WIN95.look.head)
        assertEquals(CardStyle.BEVEL, LayoutPacks.WIN95.look.card)
        assertEquals(SegStyle.FILL, LayoutPacks.WIN95.look.seg)
        assertTrue(LayoutPacks.WIN95.look.chips)
        assertEquals(8.dp, LayoutPacks.WIN95.look.gap)
    }

    @Test
    fun sharpBevelWin95PreservesZeroDpCornersAndElevationWhileSkeuomorphStaysRounded() {
        val win95 = LayoutPacks.WIN95
        val skeuomorph = LayoutPacks.SKEUOMORPH
        val pipBoy = LayoutPacks.PIP_BOY

        assertTrue("Win95 must trigger isSharpBevel", LookResolver.isSharpBevel(win95))
        assertFalse("Skeuomorph must not trigger isSharpBevel", LookResolver.isSharpBevel(skeuomorph))
        assertFalse("Pip-Boy CRT must not trigger isSharpBevel", LookResolver.isSharpBevel(pipBoy))

        // Win95 sharp bevel: RectangleShape across all shapes and 0.dp elevation
        assertEquals(RectangleShape, LookResolver.buttonShapeFor(win95))
        assertEquals(RectangleShape, LookResolver.badgeShapeFor(win95))
        assertEquals(RectangleShape, LookResolver.cardShapeFor(win95))
        assertEquals(RectangleShape, LookResolver.panelShapeFor(win95))
        assertEquals(RectangleShape, LookResolver.inputShapeFor(win95))
        assertEquals(RectangleShape, LookResolver.trackShapeFor(win95))

        // Skeuomorph rounded bevel: RoundedCornerShape preserved across all shapes
        assertTrue(LookResolver.buttonShapeFor(skeuomorph) is RoundedCornerShape)
        assertTrue(LookResolver.badgeShapeFor(skeuomorph) is RoundedCornerShape)
        assertTrue(LookResolver.cardShapeFor(skeuomorph) is RoundedCornerShape)
        assertTrue(LookResolver.panelShapeFor(skeuomorph) is RoundedCornerShape)
        assertTrue(LookResolver.inputShapeFor(skeuomorph) is RoundedCornerShape)
        assertTrue(LookResolver.trackShapeFor(skeuomorph) is RoundedCornerShape)

        // Pip-Boy CRT: crisp 2dp RoundedCornerShape across shapes
        assertTrue(LookResolver.buttonShapeFor(pipBoy) is RoundedCornerShape)
        assertTrue(LookResolver.badgeShapeFor(pipBoy) is RoundedCornerShape)
        assertTrue(LookResolver.cardShapeFor(pipBoy) is RoundedCornerShape)
        assertTrue(LookResolver.panelShapeFor(pipBoy) is RoundedCornerShape)
        assertTrue(LookResolver.inputShapeFor(pipBoy) is RoundedCornerShape)
        assertTrue(LookResolver.trackShapeFor(pipBoy) is RoundedCornerShape)

        for (palette in Palettes.ALL) {
            val win95Cs = buildLinkpointColorScheme(palette, win95)
            val win95Extra = buildLinkpointExtraColors(palette, win95)
            val win95Look = LookResolver.resolve(win95, win95Cs, win95Extra)
            assertEquals("Win95 cardElevation must be 0.dp for ${palette.key}", 0.dp, win95Look.cardElevation)
            assertEquals(RectangleShape, win95Look.cardShape)
            assertEquals(RectangleShape, win95Look.panelShape)
            assertEquals(RectangleShape, win95Look.buttonShape)
            assertEquals(RectangleShape, win95Look.badgeShape)
            assertEquals(RectangleShape, win95Look.inputShape)
            assertEquals(RectangleShape, win95Look.tileShape)
            assertEquals(RectangleShape, win95Look.feedShape)
            val (win95HeaderFg, win95HeaderBg) = LookResolver.headerColorsFor(win95, win95Cs.primary, win95Cs, win95Extra)
            assertEquals("Win95 TITLEBAR header bg must use opaque accent", win95Cs.primary.copy(alpha = 1f), win95HeaderBg)
            assertTrue(
                "Win95 TITLEBAR header contrast must meet WCAG AA for ${palette.key}",
                ColorContrast.contrastRatio(win95HeaderFg, win95HeaderBg) >= ColorContrast.WCAG_AA_TEXT,
            )

            val skeuoCs = buildLinkpointColorScheme(palette, skeuomorph)
            val skeuoExtra = buildLinkpointExtraColors(palette, skeuomorph)
            val skeuoLook = LookResolver.resolve(skeuomorph, skeuoCs, skeuoExtra)
            assertEquals("Skeuomorph cardElevation must remain 2.dp for ${palette.key}", 2.dp, skeuoLook.cardElevation)
            assertTrue(skeuoLook.cardShape is RoundedCornerShape)
            assertTrue(skeuoLook.tileShape is RoundedCornerShape)
            assertTrue(skeuoLook.feedShape is RoundedCornerShape)

            val pipBoyCs = buildLinkpointColorScheme(palette, pipBoy)
            val pipBoyExtra = buildLinkpointExtraColors(palette, pipBoy)
            val pipBoyLook = LookResolver.resolve(pipBoy, pipBoyCs, pipBoyExtra)
            assertEquals("Pip-Boy CRT cardElevation must be 0.dp for ${palette.key}", 0.dp, pipBoyLook.cardElevation)
            assertNotNull("Pip-Boy CRT must resolve cardBorder for ${palette.key}", pipBoyLook.cardBorder)
        }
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
        assertEquals(21, canonicalShadowPolicies.size)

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

        // Explicit checks for the reconciled SurfaceTreatment skins
        assertEquals(SurfaceTreatment.FROSTED, LookResolver.surfaceTreatmentFor(LayoutPacks.POLISHED))
        assertEquals(SurfaceTreatment.FROSTED, LookResolver.surfaceTreatmentFor(LayoutPacks.ORBITAL))
        assertEquals(SurfaceTreatment.FROSTED, LookResolver.surfaceTreatmentFor(LayoutPacks.PSP_XMB))
        assertEquals(SurfaceTreatment.GLOSS, LookResolver.surfaceTreatmentFor(LayoutPacks.MAC_AQUA))
        assertEquals(SurfaceTreatment.BEVEL, LookResolver.surfaceTreatmentFor(LayoutPacks.WIN95))
        assertEquals(SurfaceTreatment.BEVEL, LookResolver.surfaceTreatmentFor(LayoutPacks.WINAMP))
    }

    @Test
    fun skinContractsAreSelfConsistentAcrossNavChromeSurfaceTreatmentsAndChromeEnums() {
        val root = loadSkinContractsRoot()

        // 1. Parse surfaceTreatments -> webCardLooks and verify unambiguous ownership
        val surfaceTreatmentsArray = root.getValue("surfaceTreatments").jsonArray
        val looksByTreatment = linkedMapOf<SurfaceTreatment, Set<String>>()
        val treatmentByLook = linkedMapOf<String, SurfaceTreatment>()
        for (stElem in surfaceTreatmentsArray) {
            val stObj = stElem.jsonObject
            val treatment = SurfaceTreatment.valueOf(stObj.getValue("name").jsonPrimitive.content)
            val webCardLooksArray = stObj.getValue("webCardLooks").jsonArray
            val looks = linkedSetOf<String>()
            for (lookElem in webCardLooksArray) {
                val cardLook = lookElem.jsonPrimitive.content
                assertTrue(
                    "Duplicate webCardLook '$cardLook' inside surfaceTreatments[$treatment]",
                    looks.add(cardLook),
                )
                val previousTreatment = treatmentByLook.put(cardLook, treatment)
                assertNull(
                    "Ambiguous webCardLook '$cardLook' mapped to both $previousTreatment and $treatment",
                    previousTreatment,
                )
            }
            val previousSet = looksByTreatment.put(treatment, looks)
            assertNull("Duplicate surfaceTreatment '$treatment' in skin-contracts.v1.json", previousSet)
        }
        assertEquals(
            "surfaceTreatments must cover every SurfaceTreatment enum entry",
            SurfaceTreatment.entries.toSet(),
            looksByTreatment.keys,
        )

        // 2. Verify every navChrome entry's webCardLook belongs to its declared surfaceTreatment
        //    and matches LayoutPack.look.card
        val packByNavChrome = LayoutPacks.ALL.associateBy { it.navChrome }
        assertEquals(
            "Expected 1:1 mapping between LayoutPacks.ALL and NavChrome.entries",
            NavChrome.entries.toSet(),
            packByNavChrome.keys,
        )
        val navChromeArray = root.getValue("navChrome").jsonArray
        val seenNavChromes = linkedSetOf<NavChrome>()
        for (navElem in navChromeArray) {
            val entry = navElem.jsonObject
            val navChrome = NavChrome.valueOf(entry.getValue("name").jsonPrimitive.content)
            val declaredTreatment = SurfaceTreatment.valueOf(entry.getValue("surfaceTreatment").jsonPrimitive.content)
            val webCardLook = entry.getValue("webCardLook").jsonPrimitive.content
            assertTrue("Duplicate navChrome entry '$navChrome' in skin-contracts.v1.json", seenNavChromes.add(navChrome))

            val allowedLooks = looksByTreatment.getValue(declaredTreatment)
            val isCanonicalMacAquaSoftCardGlossChrome =
                navChrome == NavChrome.MAC_AQUA &&
                    declaredTreatment == SurfaceTreatment.GLOSS &&
                    webCardLook == "soft"
            assertTrue(
                "navChrome '$navChrome' declares webCardLook='$webCardLook' which is not in " +
                    "surfaceTreatments[$declaredTreatment].webCardLooks=$allowedLooks",
                webCardLook in allowedLooks || isCanonicalMacAquaSoftCardGlossChrome,
            )

            val pack = packByNavChrome.getValue(navChrome)
            val packCardLook = pack.look.card.name.lowercase()
            assertEquals(
                "navChrome '$navChrome' (${pack.key}) webCardLook must match LayoutPack.look.card",
                packCardLook,
                webCardLook,
            )
            assertEquals(
                "LookResolver.surfaceTreatmentFor(${pack.key}) must match skin-contracts.v1.json",
                declaredTreatment,
                LookResolver.surfaceTreatmentFor(pack),
            )
        }
        assertEquals(NavChrome.entries.toSet(), seenNavChromes)

        // 3. Verify chromeEnums cover every Kotlin SliderTrackStyle, LoginHeaderStyle, and PreviewCardChrome entry
        val chromeEnums = root.getValue("chromeEnums").jsonObject
        fun parseEnumNames(key: String): Set<String> {
            val array = chromeEnums.getValue(key).jsonArray
            val names = linkedSetOf<String>()
            for (elem in array) {
                val name = elem.jsonObject.getValue("name").jsonPrimitive.content
                assertTrue("Duplicate $key entry '$name' in skin-contracts.v1.json", names.add(name))
            }
            return names
        }
        assertEquals(
            "skin-contracts.v1.json chromeEnums.SliderTrackStyle must match Kotlin SliderTrackStyle.entries",
            SliderTrackStyle.entries.map { it.name }.toSet(),
            parseEnumNames("SliderTrackStyle"),
        )
        assertEquals(
            "skin-contracts.v1.json chromeEnums.LoginHeaderStyle must match Kotlin LoginHeaderStyle.entries",
            LoginHeaderStyle.entries.map { it.name }.toSet(),
            parseEnumNames("LoginHeaderStyle"),
        )
        assertEquals(
            "skin-contracts.v1.json chromeEnums.PreviewCardChrome must match Kotlin PreviewCardChrome.entries",
            PreviewCardChrome.entries.map { it.name }.toSet(),
            parseEnumNames("PreviewCardChrome"),
        )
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
            "DropdownMenu",
            "Tab",
        )
        val importPattern = Regex("""^\s*import\s+androidx\.compose\.material3\.(${forbiddenWidgets.joinToString("|")})\s*$""", RegexOption.MULTILINE)
        val callPattern = Regex("""(?<![A-Za-z0-9_.])(${forbiddenWidgets.joinToString("|")})\s*\(""")
        val allowedComponentWrapperFiles = setOf(
            "components${File.separator}ThemedControls.kt",
            "components${File.separator}SkinNativeControls.kt",
        )

        val matchedWrapperFiles = mutableSetOf<String>()
        val violations = mutableListOf<String>()
        uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val rel = file.relativeTo(uiDir).path
                val isAllowedWrapper = rel in allowedComponentWrapperFiles
                val src = file.readText()
                importPattern.findAll(src).forEach { match ->
                    if (isAllowedWrapper) {
                        matchedWrapperFiles += rel
                    } else {
                        violations += "$rel: forbidden M3 import '${match.groupValues[1]}'"
                    }
                }
                // Strip single-line comments before checking call sites
                val codeOnly = src.lines().joinToString("\n") { line ->
                    val idx = line.indexOf("//")
                    if (idx >= 0) line.substring(0, idx) else line
                }
                callPattern.findAll(codeOnly).forEach { match ->
                    if (isAllowedWrapper) {
                        matchedWrapperFiles += rel
                    } else {
                        violations += "$rel: forbidden raw M3 call '${match.groupValues[1]}('"
                    }
                }
            }

        for (allowedRel in allowedComponentWrapperFiles) {
            if (allowedRel !in matchedWrapperFiles) {
                violations += "$allowedRel: stale allowedComponentWrapperFiles entry " +
                    "(0 forbidden Material 3 imports or calls; remove from allowlist)"
            }
        }

        assertTrue(
            "Screen files must use themed control wrappers instead of raw Material 3 controls:\n${violations.take(25).joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun screenFilesHaveZeroRawInteractiveSurfaceCallSites() {
        // Verify parser detects raw interactive Surface calls while ignoring non-interactive containers and comments.
        val syntheticViolations = findRawInteractiveSurfaceViolations(
            relPath = "Synthetic.kt",
            source = """
                // Surface(onClick = {})
                /* Surface(selected = true, onClick = {}) */
                Surface(
                    shape = look.panelShape,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    modifier = Modifier.clickable(onClick = {}),
                ) {}
                Surface(
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    onClick = {},
                ) {}
                Surface(selected = true, onClick = {}) {}
                Surface(checked = false, onCheckedChange = {}) {}
            """.trimIndent(),
        )
        assertEquals(
            "Expected synthetic sample to report exactly 3 raw interactive Surface violations",
            3,
            syntheticViolations.size,
        )

        val uiDir = File(resolveAppDir(), "src/main/kotlin/app/linkpoint/viewer/ui")
        val allowedWrapperFile = "components${File.separator}ThemedControls.kt"
        var allowedWrapperHitCount = 0
        val violations = mutableListOf<String>()
        uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val rel = file.relativeTo(uiDir).path
                val fileViolations = findRawInteractiveSurfaceViolations(rel, file.readText())
                if (rel == allowedWrapperFile) {
                    allowedWrapperHitCount += fileViolations.size
                } else {
                    violations += fileViolations
                }
            }

        if (allowedWrapperHitCount == 0) {
            violations += "$allowedWrapperFile: stale allowedWrapperFile entry " +
                "(0 raw interactive Surface calls; remove exemption)"
        }

        assertTrue(
            "Screen files must use ThemedClickableSurface instead of raw interactive Material 3 Surface:\n" +
                violations.take(25).joinToString("\n"),
            violations.isEmpty(),
        )
    }

    private fun findRawInteractiveSurfaceViolations(relPath: String, source: String): List<String> {
        val codeOnly = stripCommentsAndStringBodies(source)
        val surfaceCallPattern = Regex("""(?<![A-Za-z0-9_.])Surface\s*\(""")
        val interactiveArgPattern = Regex("""\b(onClick|selected|checked|onCheckedChange)\s*=""")
        val violations = mutableListOf<String>()
        var searchIndex = 0
        while (searchIndex < codeOnly.length) {
            val match = surfaceCallPattern.find(codeOnly, searchIndex) ?: break
            val argsStart = match.range.last + 1
            val topLevelArgs = StringBuilder()
            var parenDepth = 1
            var braceDepth = 0
            var bracketDepth = 0
            var i = argsStart
            while (i < codeOnly.length && parenDepth > 0) {
                val c = codeOnly[i]
                when (c) {
                    '(' -> parenDepth++

                    ')' -> parenDepth--

                    '{' -> braceDepth++

                    '}' -> if (braceDepth > 0) braceDepth--

                    '[' -> bracketDepth++

                    ']' -> if (bracketDepth > 0) bracketDepth--

                    else -> if (parenDepth == 1 && braceDepth == 0 && bracketDepth == 0) {
                        topLevelArgs.append(c)
                    }
                }
                i++
            }
            val interactiveMatch = interactiveArgPattern.find(topLevelArgs)
            if (interactiveMatch != null) {
                val lineNumber = 1 + codeOnly.take(match.range.first).count { it == '\n' }
                violations += "$relPath:$lineNumber: raw interactive Surface(${interactiveMatch.groupValues[1]} = ...)"
            }
            searchIndex = argsStart
        }
        return violations
    }

    private fun stripCommentsAndStringBodies(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            val next = if (i + 1 < n) source[i + 1] else '\u0000'
            when {
                c == '/' && next == '/' -> {
                    i += 2
                    while (i < n && source[i] != '\n') {
                        i++
                    }
                }

                c == '/' && next == '*' -> {
                    var depth = 1
                    i += 2
                    while (i < n && depth > 0) {
                        val cur = source[i]
                        val nxt = if (i + 1 < n) source[i + 1] else '\u0000'
                        when {
                            cur == '/' && nxt == '*' -> {
                                depth++
                                i += 2
                            }

                            cur == '*' && nxt == '/' -> {
                                depth--
                                i += 2
                            }

                            else -> {
                                if (cur == '\n') out.append('\n')
                                i++
                            }
                        }
                    }
                }

                c == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    out.append("\"\"")
                    i += 3
                    while (i < n) {
                        if (source[i] == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
                            i += 3
                            break
                        }
                        if (source[i] == '\n') out.append('\n')
                        i++
                    }
                }

                c == '"' -> {
                    out.append("\"\"")
                    i++
                    while (i < n) {
                        val cur = source[i]
                        if (cur == '\\' && i + 1 < n) {
                            i += 2
                        } else if (cur == '"') {
                            i++
                            break
                        } else {
                            if (cur == '\n') out.append('\n')
                            i++
                        }
                    }
                }

                c == '\'' -> {
                    out.append("''")
                    i++
                    while (i < n) {
                        val cur = source[i]
                        if (cur == '\\' && i + 1 < n) {
                            i += 2
                        } else if (cur == '\'') {
                            i++
                            break
                        } else {
                            i++
                        }
                    }
                }

                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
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
        assertEquals(SurfaceTreatment.FROSTED, resolvedByKey.getValue(LayoutPacks.POLISHED.key).surfaceTreatment)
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

        // List spacing must unify with ResolvedDensityTokens.listSpacing and scale monotonically with DensityProfile
        assertEquals(6.dp, LookResolver.listSpacingFor(LayoutPacks.CYBERPUNK))
        assertEquals(10.dp, LookResolver.listSpacingFor(LayoutPacks.TERMINAL))
        assertEquals(14.dp, LookResolver.listSpacingFor(LayoutPacks.M3_EXPRESSIVE))
        assertEquals(14.dp, LookResolver.listSpacingFor(LayoutPacks.SWISS))
        for (pack in LayoutPacks.ALL) {
            val scheme = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val resolved = LookResolver.resolve(pack, scheme, extra)
            assertEquals(
                "${pack.key} listSpacing must match densityTokens.listSpacing",
                resolved.densityTokens.listSpacing,
                resolved.listSpacing,
            )
            assertEquals(
                "${pack.key} listSpacingFor must match densityTokens.listSpacing",
                resolved.densityTokens.listSpacing,
                LookResolver.listSpacingFor(pack),
            )
        }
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
        // The All counter and the three severity counters share
        // GridConsoleSeverityToggleChip, which applies look.badgeShape
        // once for all four call sites. One findAll distinguishes both
        // counts via capture groups: group 1 is the chip's single
        // badgeShape use, group 2 is every chip occurrence (four call
        // sites plus the composable definition).
        val severityCounts = Regex("""(shape\s*=\s*look\.badgeShape)|(GridConsoleSeverityToggleChip\()""")
            .findAll(destSrc)
            .fold(0 to 0) { (badgeShapes, chipOccurrences), match ->
                if (match.groupValues[1].isNotEmpty()) {
                    (badgeShapes + 1) to chipOccurrences
                } else {
                    badgeShapes to (chipOccurrences + 1)
                }
            }
        assertEquals(
            "Grid Console counter chips must use look.badgeShape once for All plus three severity counters",
            1 to 4,
            severityCounts.first to (severityCounts.second - 1),
        )
    }

    @Test
    fun chromeSurfaceDecorationCoversAll21PacksAndSurfaceTreatments() {
        for (pack in LayoutPacks.ALL) {
            val expected = when (LookResolver.surfaceTreatmentFor(pack)) {
                SurfaceTreatment.FROSTED -> ChromeSurfaceDecorationKind.FROSTED
                SurfaceTreatment.GLOSS -> ChromeSurfaceDecorationKind.GLOSS
                SurfaceTreatment.BEVEL -> ChromeSurfaceDecorationKind.BEVEL
                SurfaceTreatment.STANDARD -> ChromeSurfaceDecorationKind.STANDARD
            }
            assertEquals(
                "${pack.key} chrome surface decoration must match LookResolver.surfaceTreatmentFor",
                expected,
                resolveChromeSurfaceDecorationKind(pack),
            )
            if (expected == ChromeSurfaceDecorationKind.FROSTED) {
                assertEquals(
                    "${pack.key} frosted decoration must yield to containerColorOverride",
                    ChromeSurfaceDecorationKind.STANDARD,
                    resolveChromeSurfaceDecorationKind(pack, hasContainerColorOverride = true),
                )
            }
        }

        // Explicit verification of the reconciled packs plus PIP_BOY
        assertEquals(ChromeSurfaceDecorationKind.FROSTED, resolveChromeSurfaceDecorationKind(LayoutPacks.POLISHED))
        assertEquals(ChromeSurfaceDecorationKind.FROSTED, resolveChromeSurfaceDecorationKind(LayoutPacks.ORBITAL))
        assertEquals(ChromeSurfaceDecorationKind.FROSTED, resolveChromeSurfaceDecorationKind(LayoutPacks.PSP_XMB))
        assertEquals(ChromeSurfaceDecorationKind.GLOSS, resolveChromeSurfaceDecorationKind(LayoutPacks.MAC_AQUA))
        assertEquals(ChromeSurfaceDecorationKind.GLOSS, resolveChromeSurfaceDecorationKind(LayoutPacks.FRUTIGER_AERO))
        assertEquals(ChromeSurfaceDecorationKind.BEVEL, resolveChromeSurfaceDecorationKind(LayoutPacks.SKEUOMORPH))
        assertEquals(ChromeSurfaceDecorationKind.BEVEL, resolveChromeSurfaceDecorationKind(LayoutPacks.WINAMP))
        assertEquals(ChromeSurfaceDecorationKind.STANDARD, resolveChromeSurfaceDecorationKind(LayoutPacks.PIP_BOY))
    }

    @Test
    fun themedTabRowStyleResolvesLookTokensAndWcagContrastAcrossAllPalettesAndPacks() {
        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val tag = "${palette.key} × ${layout.key}"
                val scheme = buildLinkpointColorScheme(palette, layout)
                val extra = buildLinkpointExtraColors(palette, layout)
                val resolved = LookResolver.resolve(layout, scheme, extra)
                val tabRowStyle = resolveThemedTabRowStyle(resolved)

                assertEquals("$tag tab containerColor must use sectionSurface", resolved.sectionSurface, tabRowStyle.containerColor)
                assertEquals("$tag tab indicatorShape must use navIndicatorShape", resolved.navIndicatorShape, tabRowStyle.indicatorShape)
                assertEquals("$tag tab dividerThickness must use controlBorderWidth", resolved.controlBorderWidth, tabRowStyle.dividerThickness)
                assertMinContrast("$tag tab selected content", tabRowStyle.contentColor, tabRowStyle.containerColor, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag tab unselected content", tabRowStyle.unselectedContentColor, tabRowStyle.containerColor, ColorContrast.WCAG_AA_TEXT)
                assertMinContrast("$tag tab divider", tabRowStyle.dividerColor, tabRowStyle.containerColor, ColorContrast.WCAG_AA_CHROME)
            }
        }
    }

    @Test
    fun themedDividerStyleResolvesPackThicknessAndWcagContrastAcrossAllPalettesAndPacks() {
        val heavyBorderPacks = setOf(
            LayoutPacks.PIP_BOY.key,
            LayoutPacks.WIN95.key,
            LayoutPacks.WINAMP.key,
        )
        val borderlessPacks = setOf(
            LayoutPacks.LCARS.key,
            LayoutPacks.METRO.key,
            LayoutPacks.PSP_XMB.key,
        )

        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val tag = "${palette.key} × ${layout.key}"
                val scheme = buildLinkpointColorScheme(palette, layout)
                val extra = buildLinkpointExtraColors(palette, layout)
                val resolved = LookResolver.resolve(layout, scheme, extra)
                val cardBgRef = if (resolved.cardSurface == Color.Transparent) scheme.surface else resolved.cardSurface

                val single = resolveThemedDividerStyle(resolved, style = ThemedDividerStyle.SINGLE)
                assertEquals("$tag SINGLE thickness must match controlBorderWidth", resolved.controlBorderWidth, single.thickness)
                assertMinContrast("$tag SINGLE divider color", single.color, cardBgRef, ColorContrast.WCAG_AA_CHROME)

                when (layout.key) {
                    in heavyBorderPacks -> assertEquals("$tag heavy pack SINGLE thickness must be 1.5.dp", 1.5.dp, single.thickness)
                    in borderlessPacks -> assertEquals("$tag borderless pack SINGLE thickness must clamp to 1.dp", 1.dp, single.thickness)
                    else -> assertEquals("$tag standard pack SINGLE thickness must be 1.dp", 1.dp, single.thickness)
                }

                val editorial = resolveThemedDividerStyle(resolved, style = ThemedDividerStyle.DOUBLE_EDITORIAL)
                assertTrue("$tag DOUBLE_EDITORIAL primary thickness must be >= 1.5.dp", editorial.thickness >= 1.5.dp)
                assertEquals("$tag DOUBLE_EDITORIAL secondary thickness must be 0.5.dp", 0.5.dp, editorial.secondaryThickness)
                assertEquals("$tag DOUBLE_EDITORIAL gap must be 2.dp", 2.dp, editorial.doubleRuleGap)
                assertMinContrast("$tag DOUBLE_EDITORIAL primary color", editorial.color, cardBgRef, ColorContrast.WCAG_AA_CHROME)
                assertMinContrast("$tag DOUBLE_EDITORIAL secondary color", editorial.secondaryColor, cardBgRef, ColorContrast.WCAG_AA_CHROME)

                val subtle = resolveThemedDividerStyle(resolved, style = ThemedDividerStyle.SUBTLE)
                assertTrue("$tag SUBTLE thickness must be >= 0.5.dp", subtle.thickness >= 0.5.dp)
                assertTrue("$tag SUBTLE thickness must be <= controlBorderWidth", subtle.thickness <= resolved.controlBorderWidth)
                assertMinContrast("$tag SUBTLE divider color", subtle.color, cardBgRef, ColorContrast.WCAG_AA_CHROME)
            }
        }
    }

    @Test
    fun densityTokensAndCheckboxShapesScaleAndMatchAcrossAll21Packs() {
        val compact = LookResolver.densityTokensFor(DensityProfile.COMPACT)
        val standard = LookResolver.densityTokensFor(DensityProfile.STANDARD)
        val comfortable = LookResolver.densityTokensFor(DensityProfile.COMFORTABLE)

        assertEquals(6.dp, compact.rowVerticalPadding)
        assertEquals(10.dp, standard.rowVerticalPadding)
        assertEquals(14.dp, comfortable.rowVerticalPadding)
        assertEquals(6.dp, compact.textButtonHorizontalPadding)
        assertEquals(8.dp, standard.textButtonHorizontalPadding)
        assertEquals(10.dp, comfortable.textButtonHorizontalPadding)
        assertTrue(
            "Compact textButtonHorizontalPadding must be smaller than controlHorizontalPadding",
            compact.textButtonHorizontalPadding < compact.controlHorizontalPadding,
        )
        assertTrue(
            "Standard textButtonHorizontalPadding must be smaller than controlHorizontalPadding",
            standard.textButtonHorizontalPadding < standard.controlHorizontalPadding,
        )
        assertTrue(
            "Comfortable textButtonHorizontalPadding must be smaller than controlHorizontalPadding",
            comfortable.textButtonHorizontalPadding < comfortable.controlHorizontalPadding,
        )
        assertEquals(48.dp, compact.minTouchTarget)
        assertEquals(48.dp, standard.minTouchTarget)
        assertEquals(48.dp, comfortable.minTouchTarget)

        val palette = Palettes.ALL.first()
        for (pack in LayoutPacks.ALL) {
            val scheme = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val resolved = LookResolver.resolve(pack, scheme, extra)
            assertEquals(LookResolver.densityTokensFor(pack), resolved.densityTokens)
            assertEquals(resolved.densityTokens.listSpacing, resolved.listSpacing)
            assertEquals(LookResolver.checkboxShapeFor(pack), resolved.checkboxShape)
            assertTrue("${pack.key} touch target floor must be >= 48.dp", resolved.densityTokens.minTouchTarget >= 48.dp)
        }
    }

    @Test
    fun themedClickableSurfaceDimsContainerContentAndBorderWhenDisabled() {
        val enabledBorder = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF336699))
        val enabledColors = resolveThemedClickableSurfaceColors(
            enabled = true,
            color = Color(0xFF222222),
            contentColor = Color(0xFFEEEEEE),
            border = enabledBorder,
        )
        assertEquals(Color(0xFF222222), enabledColors.containerColor)
        assertEquals(Color(0xFFEEEEEE), enabledColors.contentColor)
        assertEquals(enabledBorder, enabledColors.border)

        val disabledColors = resolveThemedClickableSurfaceColors(
            enabled = false,
            color = Color(0xFF222222),
            contentColor = Color(0xFFEEEEEE),
            border = enabledBorder,
        )
        assertTrue(
            "Disabled container alpha should be dimmed below enabled alpha",
            disabledColors.containerColor.alpha < enabledColors.containerColor.alpha,
        )
        assertTrue(
            "Disabled content alpha should be dimmed below enabled alpha",
            disabledColors.contentColor.alpha < enabledColors.contentColor.alpha,
        )
        val disabledBorderColor = (disabledColors.border?.brush as? androidx.compose.ui.graphics.SolidColor)?.value
        assertNotNull("Disabled border should remain a SolidColor stroke", disabledBorderColor)
        assertTrue(
            "Disabled border alpha should be dimmed below enabled alpha",
            (disabledBorderColor?.alpha ?: 1f) < 1f,
        )

        val transparentDisabled = resolveThemedClickableSurfaceColors(
            enabled = false,
            color = Color.Transparent,
            contentColor = Color(0xFFEEEEEE),
            border = null,
        )
        assertEquals(Color.Transparent, transparentDisabled.containerColor)
        assertNull(transparentDisabled.border)
    }

    @Test
    fun liveDesignPreviewCardUsesTransparentFillForAllShaderBackedChrome() {
        val opaqueSurface = Color(0xFF223344)
        val shaderBacked = setOf(
            PreviewCardChrome.LIQUID_GLASS,
            PreviewCardChrome.FRUTIGER_AERO_GLOSS,
            PreviewCardChrome.MAC_AQUA_PINSTRIPE,
        )
        for (chrome in PreviewCardChrome.entries) {
            val resolvedColor = previewCardContainerColor(chrome, opaqueSurface)
            if (chrome in shaderBacked) {
                assertEquals(
                    "$chrome must resolve Color.Transparent so shader backdrop is visible",
                    Color.Transparent,
                    resolvedColor,
                )
            } else {
                assertEquals(
                    "$chrome must preserve cardSurface",
                    opaqueSurface,
                    resolvedColor,
                )
            }
        }

        val palette = Palettes.ALL.first()
        for (pack in listOf(LayoutPacks.LIQUID_GLASS, LayoutPacks.FRUTIGER_AERO, LayoutPacks.MAC_AQUA)) {
            val scheme = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val look = LookResolver.resolve(pack, scheme, extra)
            assertEquals(
                "${pack.key} LiveDesignPreviewCard must use Color.Transparent",
                Color.Transparent,
                previewCardContainerColor(look.previewCardChrome, look.cardSurface),
            )
        }
    }

    @Test
    fun themedCardSurfacePolicyZerosShadowPreservesCallerBorderAndEnforcesFrostedRimContrast() {
        for (palette in Palettes.ALL) {
            for (pack in LayoutPacks.ALL) {
                val tag = "${palette.key} × ${pack.key}"
                val scheme = buildLinkpointColorScheme(palette, pack)
                val extra = buildLinkpointExtraColors(palette, pack)
                val look = LookResolver.resolve(pack, scheme, extra)
                val callerBorder = BorderStroke(2.dp, scheme.primary)

                val defaultPolicy = resolveThemedCardSurfacePolicy(
                    look = look,
                    colorScheme = scheme,
                    glassEnabled = true,
                    shadowElevation = 6.dp,
                )
                val explicitBorderPolicy = resolveThemedCardSurfacePolicy(
                    look = look,
                    colorScheme = scheme,
                    glassEnabled = true,
                    border = callerBorder,
                    shadowElevation = 6.dp,
                )

                val expectsShader = look.cardSurface != Color.Transparent &&
                    (look.surfaceTreatment == SurfaceTreatment.FROSTED || look.surfaceTreatment == SurfaceTreatment.GLOSS)

                assertEquals("$tag useShaderBackdrop", expectsShader, defaultPolicy.useShaderBackdrop)

                if (expectsShader) {
                    assertEquals("$tag shader card surfaceColor must be transparent", Color.Transparent, defaultPolicy.surfaceColor)
                    assertEquals("$tag shader card must zero shadowElevation", 0.dp, defaultPolicy.shadowElevation)
                    assertEquals("$tag shader card must zero tonalElevation", 0.dp, defaultPolicy.tonalElevation)
                    assertNull("$tag shader card with no caller border must not double-draw default border", defaultPolicy.surfaceBorder)
                    assertEquals("$tag shader card must preserve explicit caller border", callerBorder, explicitBorderPolicy.surfaceBorder)
                    assertEquals("$tag shader card with caller border must still zero shadowElevation", 0.dp, explicitBorderPolicy.shadowElevation)
                } else {
                    assertEquals("$tag non-shader card preserves shadowElevation", 6.dp, defaultPolicy.shadowElevation)
                    assertEquals("$tag non-shader card preserves caller border", callerBorder, explicitBorderPolicy.surfaceBorder)
                }

                // Frosted rim border color passed to liquidGlassSurface must meet WCAG 2.2 AA chrome contrast (>= 3.0:1)
                val contrastRef = if (look.cardSurface == Color.Transparent) scheme.surface else look.cardSurface.copy(alpha = 1f)
                assertMinContrast(
                    "$tag ThemedCard frostedRimBorderColor vs cardSurface",
                    defaultPolicy.frostedRimBorderColor,
                    contrastRef,
                    ColorContrast.WCAG_AA_CHROME,
                )

                // LocalGlassEffectsEnabled = false fallback must never leave a missing background
                val fallbackPolicy = resolveThemedCardSurfacePolicy(
                    look = look,
                    colorScheme = scheme,
                    glassEnabled = false,
                    shadowElevation = 4.dp,
                )
                assertFalse("$tag glassEnabled=false must disable useShaderBackdrop", fallbackPolicy.useShaderBackdrop)
                if (look.surfaceTreatment == SurfaceTreatment.FROSTED && look.cardSurface != Color.Transparent) {
                    assertEquals("$tag frosted fallback must be opaque", 1f, fallbackPolicy.surfaceColor.alpha, 0.001f)
                }
            }
        }
    }

    @Test
    fun sharedSurfaceBackdropPolicyUnifiesThemedSurfaceAndDropdownMenusAcrossAllPalettesAndPacks() {
        for (palette in Palettes.ALL) {
            for (pack in LayoutPacks.ALL) {
                val tag = "${palette.key} × ${pack.key}"
                val scheme = buildLinkpointColorScheme(palette, pack)
                val extra = buildLinkpointExtraColors(palette, pack)
                val look = LookResolver.resolve(pack, scheme, extra)
                val callerBorder = BorderStroke(2.dp, scheme.primary)
                val isShaderTreatment = look.surfaceTreatment == SurfaceTreatment.FROSTED ||
                    look.surfaceTreatment == SurfaceTreatment.GLOSS

                // 1. ThemedSurface across roles
                for (role in ThemedSurfaceRole.entries) {
                    val (style, surfacePolicy) = resolveThemedSurfacePolicy(
                        look = look,
                        colorScheme = scheme,
                        glassEnabled = true,
                        role = role,
                        shadowElevation = 6.dp,
                    )
                    val (_, explicitSurfacePolicy) = resolveThemedSurfacePolicy(
                        look = look,
                        colorScheme = scheme,
                        glassEnabled = true,
                        role = role,
                        border = callerBorder,
                        shadowElevation = 6.dp,
                    )
                    val expectsShader = style.containerColor != Color.Transparent &&
                        style.containerColor.alpha >= 0.7f &&
                        isShaderTreatment
                    assertEquals("$tag ThemedSurface($role) useShaderBackdrop", expectsShader, surfacePolicy.useShaderBackdrop)
                    if (expectsShader) {
                        assertEquals("$tag ThemedSurface($role) surfaceColor must be transparent", Color.Transparent, surfacePolicy.surfaceColor)
                        assertEquals("$tag ThemedSurface($role) tonalElevation must be 0.dp", 0.dp, surfacePolicy.tonalElevation)
                        assertEquals("$tag ThemedSurface($role) shadowElevation must be 0.dp", 0.dp, surfacePolicy.shadowElevation)
                        assertNull("$tag ThemedSurface($role) must omit default border on shader", surfacePolicy.surfaceBorder)
                        assertEquals("$tag ThemedSurface($role) must preserve caller border", callerBorder, explicitSurfacePolicy.surfaceBorder)
                        assertEquals("$tag ThemedSurface($role) caller border must still zero shadow", 0.dp, explicitSurfacePolicy.shadowElevation)
                    } else {
                        val expectedShadow = if (look.shadowPolicy == ShadowPolicy.NONE) 0.dp else 6.dp
                        assertEquals("$tag ThemedSurface($role) non-shader shadow obeys ShadowPolicy", expectedShadow, surfacePolicy.shadowElevation)
                        assertEquals("$tag ThemedSurface($role) non-shader preserves caller border", callerBorder, explicitSurfacePolicy.surfaceBorder)
                    }
                    val surfaceContrastRef = if (style.containerColor == Color.Transparent) {
                        scheme.surface
                    } else {
                        style.containerColor.copy(alpha = 1f)
                    }
                    assertMinContrast(
                        "$tag ThemedSurface($role) frostedRimBorderColor",
                        surfacePolicy.frostedRimBorderColor,
                        surfaceContrastRef,
                        ColorContrast.WCAG_AA_CHROME,
                    )

                    val (_, fallbackSurfacePolicy) = resolveThemedSurfacePolicy(
                        look = look,
                        colorScheme = scheme,
                        glassEnabled = false,
                        role = role,
                        shadowElevation = 4.dp,
                    )
                    assertFalse("$tag ThemedSurface($role) glassEnabled=false disables shader", fallbackSurfacePolicy.useShaderBackdrop)
                    if (look.surfaceTreatment == SurfaceTreatment.FROSTED &&
                        style.containerColor != Color.Transparent &&
                        style.containerColor.alpha >= 0.7f
                    ) {
                        assertEquals("$tag ThemedSurface($role) frosted fallback must be opaque", 1f, fallbackSurfacePolicy.surfaceColor.alpha, 0.001f)
                    }
                }

                // Low-alpha tinted ThemedSurface must not activate shader backdrop or force opaque alpha
                val tintedColor = scheme.primary.copy(alpha = 0.12f)
                val (_, tintedPolicy) = resolveThemedSurfacePolicy(
                    look = look,
                    colorScheme = scheme,
                    glassEnabled = true,
                    containerColor = tintedColor,
                )
                assertFalse("$tag low-alpha ThemedSurface must not activate shader backdrop", tintedPolicy.useShaderBackdrop)
                assertEquals("$tag low-alpha ThemedSurface must preserve tint alpha", tintedColor, tintedPolicy.surfaceColor)

                // 2. ThemedDropdownMenu & ThemedExposedDropdownMenu
                val (dropdownStyle, dropdownPolicy) = resolveThemedDropdownSurfacePolicy(
                    look = look,
                    colorScheme = scheme,
                    glassEnabled = true,
                    tonalElevation = 3.dp,
                    shadowElevation = 8.dp,
                )
                val (_, explicitDropdownPolicy) = resolveThemedDropdownSurfacePolicy(
                    look = look,
                    colorScheme = scheme,
                    glassEnabled = true,
                    border = callerBorder,
                    useDefaultBorder = false,
                    tonalElevation = 3.dp,
                    shadowElevation = 8.dp,
                )
                val expectsDropdownShader = dropdownStyle.containerColor != Color.Transparent && isShaderTreatment
                assertEquals("$tag Dropdown useShaderBackdrop", expectsDropdownShader, dropdownPolicy.useShaderBackdrop)
                if (expectsDropdownShader) {
                    assertEquals("$tag Dropdown shader surfaceColor must be transparent", Color.Transparent, dropdownPolicy.surfaceColor)
                    assertEquals("$tag Dropdown shader tonalElevation must be 0.dp", 0.dp, dropdownPolicy.tonalElevation)
                    assertEquals("$tag Dropdown shader shadowElevation must be 0.dp", 0.dp, dropdownPolicy.shadowElevation)
                    assertNull("$tag Dropdown shader must omit default M3 border", dropdownPolicy.surfaceBorder)
                    assertEquals("$tag Dropdown shader must preserve explicit caller border", callerBorder, explicitDropdownPolicy.surfaceBorder)
                    assertEquals("$tag Dropdown shader with caller border must zero shadow", 0.dp, explicitDropdownPolicy.shadowElevation)
                } else {
                    assertEquals("$tag Dropdown non-shader preserves shadow", 8.dp, dropdownPolicy.shadowElevation)
                    assertEquals("$tag Dropdown non-shader preserves default border", dropdownStyle.border, dropdownPolicy.surfaceBorder)
                    assertEquals("$tag Dropdown non-shader preserves caller border", callerBorder, explicitDropdownPolicy.surfaceBorder)
                }
                val dropdownContrastRef = if (dropdownStyle.containerColor == Color.Transparent) {
                    scheme.surface
                } else {
                    dropdownStyle.containerColor.copy(alpha = 1f)
                }
                assertMinContrast(
                    "$tag Dropdown frostedRimBorderColor",
                    dropdownPolicy.frostedRimBorderColor,
                    dropdownContrastRef,
                    ColorContrast.WCAG_AA_CHROME,
                )

                val (_, fallbackDropdownPolicy) = resolveThemedDropdownSurfacePolicy(
                    look = look,
                    colorScheme = scheme,
                    glassEnabled = false,
                    shadowElevation = 8.dp,
                )
                assertFalse("$tag Dropdown glassEnabled=false disables shader", fallbackDropdownPolicy.useShaderBackdrop)
                if (look.surfaceTreatment == SurfaceTreatment.FROSTED && dropdownStyle.containerColor != Color.Transparent) {
                    assertEquals("$tag Dropdown frosted fallback must be opaque", 1f, fallbackDropdownPolicy.surfaceColor.alpha, 0.001f)
                }
            }
        }
    }

    @Test
    fun bottomSheetShaderCornersStayFlatAndMacAquaPreviewClipsInsideSurfaceShape() {
        val shaderPacks = listOf(
            LayoutPacks.POLISHED,
            LayoutPacks.LIQUID_GLASS,
            LayoutPacks.MAC_AQUA,
            LayoutPacks.ORBITAL,
            LayoutPacks.PSP_XMB,
            LayoutPacks.FRUTIGER_AERO,
        )
        assertEquals(
            "Expected all six FROSTED and GLOSS packs",
            setOf(
                NavChrome.BOTTOM_DOCK,
                NavChrome.LIQUID_GLASS,
                NavChrome.MAC_AQUA,
                NavChrome.ORBITAL_HUD,
                NavChrome.PSP_XMB,
                NavChrome.FRUTIGER_AERO,
            ),
            shaderPacks.map { it.navChrome }.toSet(),
        )

        for (pack in LayoutPacks.ALL) {
            val topShape = sheetTopShapeFor(pack)
            assertEquals(
                "${pack.key} bottom sheet shader bottomCornerRadius must be 0.dp for flat bottom edges",
                0.dp,
                resolveSheetShaderBottomCornerRadius(pack, topShape),
            )
        }
        for (pack in shaderPacks) {
            val modalShape = RoundedCornerShape(pack.cornerLarge)
            assertEquals(
                "${pack.key} centered modal shape must preserve rounded bottomCornerRadius",
                pack.cornerLarge,
                resolveSheetShaderBottomCornerRadius(pack, modalShape),
            )
        }

        // LiveDesignPreviewCard must clip MAC_AQUA pinstripes inside Surface's rounded previewShape
        assertTrue(
            "MAC_AQUA_PINSTRIPE must render inside Surface clip bounds",
            previewCardAppliesBackdropInsideSurfaceClip(PreviewCardChrome.MAC_AQUA_PINSTRIPE),
        )
        assertEquals(
            "MAC_AQUA must resolve PreviewCardChrome.MAC_AQUA_PINSTRIPE",
            PreviewCardChrome.MAC_AQUA_PINSTRIPE,
            LookResolver.previewCardChromeFor(LayoutPacks.MAC_AQUA),
        )
        assertTrue(
            "MAC_AQUA previewShape must be RoundedCornerShape",
            LookResolver.cardShapeFor(LayoutPacks.MAC_AQUA) is RoundedCornerShape,
        )
    }

    @Test
    fun sliderTrackStyleMapsStargateArtDecoAndPressToPackNativeStyles() {
        assertEquals(SliderTrackStyle.CHAMFERED, LookResolver.sliderTrackStyleFor(LayoutPacks.STARGATE))
        assertEquals(SliderTrackStyle.SHARP, LookResolver.sliderTrackStyleFor(LayoutPacks.RULE_RAIL))
        assertEquals(SliderTrackStyle.HAIRLINE, LookResolver.sliderTrackStyleFor(LayoutPacks.PRESS))

        val palette = Palettes.ALL.first()
        for (pack in LayoutPacks.ALL) {
            val scheme = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val resolved = LookResolver.resolve(pack, scheme, extra)
            assertEquals(LookResolver.sliderTrackStyleFor(pack), resolved.sliderTrackStyle)
            assertEquals(resolved.sliderTrackStyle, resolved.controlProfile.sliderTrackStyle)
        }
    }

    @Test
    fun dropdownContainerStyleResolvesElevatedShadowLcarsContrastBorderAndSurfaceTreatmentAcrossAll21Packs() {
        var elevatedCount = 0
        for (pack in LayoutPacks.ALL) {
            if (pack.shadowPolicy == ShadowPolicy.ELEVATED) elevatedCount++
            for (palette in listOf(Palettes.ALL.first(), Palettes.byKey("neon_cyber"), Palettes.byKey("lcars_amber"))) {
                val tag = "${palette.key} × ${pack.key}"
                val scheme = buildLinkpointColorScheme(palette, pack)
                val extra = buildLinkpointExtraColors(palette, pack)
                val look = LookResolver.resolve(pack, scheme, extra)
                val style = resolveThemedDropdownContainerStyle(look)

                assertEquals("$tag surfaceTreatment must match look", look.surfaceTreatment, style.surfaceTreatment)
                assertEquals("$tag showCrtBrackets must match CardStyle.CRT", pack.look.card == CardStyle.CRT, style.showCrtBrackets)

                if (look.elevatedChrome) {
                    assertTrue(
                        "$tag elevated dropdown must have non-zero shadowElevation (was ${style.shadowElevation})",
                        style.shadowElevation > 0.dp,
                    )
                } else {
                    assertEquals("$tag non-elevated dropdown must have 0.dp shadowElevation", 0.dp, style.shadowElevation)
                }

                if (pack.look.card == CardStyle.CAP) {
                    assertNotNull("$tag LCARS dropdown must resolve contrast-verified fallback border", style.border)
                    val borderColor = (style.border?.brush as? SolidColor)?.value
                    assertNotNull("$tag LCARS fallback border must use SolidColor", borderColor)
                    assertMinContrast(
                        "$tag LCARS dropdown fallback border vs panelSurface",
                        borderColor!!,
                        style.containerColor,
                        ColorContrast.WCAG_AA_CHROME,
                    )
                }
            }
        }
        assertEquals("Expected 17 ShadowPolicy.ELEVATED packs", 17, elevatedCount)
    }

    @Test
    fun motionResolverHandlesReducedProfileAndPreservesReducedEffectiveProfileWhenCollapsed() {
        val directReduced = MotionResolver.resolve(MotionProfile.REDUCED)
        assertEquals(MotionProfile.REDUCED, directReduced.requestedProfile)
        assertEquals(MotionProfile.REDUCED, directReduced.effectiveProfile)
        assertTrue(directReduced.isMotionCollapsed)
        assertFalse(directReduced.isExpressiveActive)
        assertFalse(directReduced.isSpringSettle)
        assertEquals(0, directReduced.settleDurationMs)
        assertEquals(0, directReduced.pressDurationMs)
        assertEquals(0, directReduced.reflowDurationMs)
        assertEquals(0, directReduced.toggleSlideDurationMs)
        assertEquals(snap<Float>(), directReduced.settleSpec<Float>())
        assertEquals(EnterTransition.None, directReduced.expandEnterTransition())
        assertEquals(ExitTransition.None, directReduced.shrinkExitTransition())

        for (profile in MotionProfile.entries) {
            val collapsed = MotionResolver.collapsedFor(profile)
            assertEquals(profile, collapsed.requestedProfile)
            assertEquals(MotionProfile.REDUCED, collapsed.effectiveProfile)
            assertTrue(collapsed.isMotionCollapsed)
            assertEquals(0, collapsed.settleDurationMs)

            val viaReducedFlag = MotionResolver.resolve(profile, reducedMotion = true)
            assertEquals(MotionProfile.REDUCED, viaReducedFlag.effectiveProfile)
            assertTrue(viaReducedFlag.isMotionCollapsed)

            val viaPowerSuspended = MotionResolver.resolve(profile, powerOrThermalSuspended = true)
            assertEquals(MotionProfile.REDUCED, viaPowerSuspended.effectiveProfile)
            assertTrue(viaPowerSuspended.isMotionCollapsed)
        }
    }

    @Test
    fun skinSliderAlphaAndThemedIconButtonContainerStyleMatchPackContracts() {
        assertEquals(1f, resolveSkinSliderAlpha(enabled = true), 0.0001f)
        assertEquals(0.45f, resolveSkinSliderAlpha(enabled = false), 0.0001f)
        assertEquals(ChamferedCornerShape(8.dp), ChamferedCornerShape(8.dp))

        val palette = Palettes.ALL.first()
        val transparentColors = IconButtonColors(
            containerColor = Color.Transparent,
            contentColor = Color(0xFFEEEEEE),
            disabledContainerColor = Color.Transparent,
            disabledContentColor = Color(0x61EEEEEE),
        )
        for (pack in listOf(LayoutPacks.WIN95, LayoutPacks.STARGATE, LayoutPacks.CYBERPUNK, LayoutPacks.M3_EXPRESSIVE)) {
            val scheme = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val look = LookResolver.resolve(pack, scheme, extra)
            val activeStyle = resolveThemedIconButtonContainerStyle(
                look = look,
                enabled = true,
                activeContainer = true,
                baseColors = transparentColors,
                defaultColors = transparentColors,
                hasCustomColors = false,
                secondaryContainer = scheme.secondaryContainer,
                onSecondaryContainer = scheme.onSecondaryContainer,
                primary = scheme.primary,
            )
            assertEquals("${pack.key} active icon button must clip/fill with look.buttonShape", look.buttonShape, activeStyle.shape)
            assertEquals(scheme.secondaryContainer, activeStyle.containerColor)
            assertEquals(scheme.onSecondaryContainer, activeStyle.contentColor)
            assertEquals(scheme.primary, activeStyle.borderColor)
        }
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
