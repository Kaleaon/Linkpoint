package app.linkpoint.viewer.layout

import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.NavChrome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cross-layer contract tests pinning parity between Compose-bound [LayoutPacks]
 * and the pure-Kotlin [LpLayoutPackDescriptors] / [LpLayoutModel] /
 * [LpLayoutPackSwitcher] layer across all 21 registered Android layout packs.
 */
class LayoutPackGeometryContractTest {

    private val wideViewport = LpViewport(1920, 1080)
    private val phoneViewport = LpViewport(390, 844)

    @Test
    fun geometryAndDescriptorsHaveExactParityWithAll21LayoutPacks() {
        val expectedKeys = LayoutPacks.ALL.map { it.key }.toSet()
        assertEquals(21, expectedKeys.size)
        assertEquals(21, LpLayoutPackDescriptors.ALL.size)
        assertEquals(expectedKeys, LpLayoutPackDescriptors.BY_KEY.keys)
        assertEquals(expectedKeys, LpLayoutModel.GEOMETRY.keys)

        for (pack in LayoutPacks.ALL) {
            val descriptor = LpLayoutPackDescriptors.BY_KEY[pack.key]
            assertTrue("Missing descriptor for ${pack.key}", descriptor != null)
            descriptor!!
            assertEquals("navChrome parity for ${pack.key}", pack.navChrome.name, descriptor.navChromeName)
            assertEquals("densityProfile parity for ${pack.key}", pack.densityProfile.name, descriptor.densityProfile.name)
            assertEquals("spacingUnit parity for ${pack.key}", pack.spacingUnit.value.toInt(), descriptor.spacingUnitDp)
            assertEquals("gap parity for ${pack.key}", pack.look.gap.value.toInt(), descriptor.gapDp)
            assertEquals("geometry packKey for ${pack.key}", pack.key, LpLayoutModel.geometryFor(pack.key).packKey)
        }
    }

    @Test
    fun canonicalAliasesAndPackKeysResolveBeforePolishedFallback() {
        assertEquals(LayoutPacks.ALIASES, LpLayoutPackDescriptors.ALIASES)

        for (pack in LayoutPacks.ALL) {
            assertTrue("isKnownPackKey(${pack.key})", LpLayoutModel.isKnownPackKey(pack.key))
            assertEquals(pack.key, LpLayoutModel.resolvedPackKey(pack.key))
            assertEquals(pack.key, LpLayoutModel.resolvedPackKey("  ${pack.key.uppercase()}  "))
        }

        for ((alias, target) in LayoutPacks.ALIASES) {
            assertTrue("isKnownPackKey($alias)", LpLayoutModel.isKnownPackKey(alias))
            assertEquals("alias $alias -> $target", target, LpLayoutModel.resolvedPackKey(alias))
            assertEquals("geometryFor($alias)", target, LpLayoutModel.geometryFor(alias).packKey)
        }

        assertFalse(LpLayoutModel.isKnownPackKey("unknown_pack"))
        assertFalse(LpLayoutModel.isKnownPackKey(""))
        assertEquals(LpLayoutModel.DEFAULT_PACK_KEY, LpLayoutModel.resolvedPackKey("unknown_pack"))
        assertEquals(LpLayoutModel.DEFAULT_PACK_KEY, LpLayoutModel.resolvedPackKey("   "))
    }

    @Test
    fun sixBridgePacksPreserveExactBaselineGeometry() {
        assertEquals(
            LpPackGeometry(
                packKey = "polished",
                dockRailWidthDp = 320,
                dockBarHeightDp = 56,
                chatBarHeightDp = 120,
                toolbarHeightDp = 56,
                minimapSizeDp = 192,
                panelGapDp = 8,
                floatingDefaultWidthDp = 480,
                floatingDefaultHeightDp = 360,
                sideDockMinWidthDp = 240,
                sideDockMaxWidthDp = 480,
                zenHidesChrome = true,
                minMetadataDp = 0,
            ),
            LpLayoutModel.geometryFor("polished"),
        )
        assertEquals(
            LpPackGeometry(
                packKey = "terminal",
                dockRailWidthDp = 300,
                dockBarHeightDp = 48,
                chatBarHeightDp = 140,
                toolbarHeightDp = 48,
                minimapSizeDp = 192,
                panelGapDp = 8,
                floatingDefaultWidthDp = 480,
                floatingDefaultHeightDp = 360,
                sideDockMinWidthDp = 240,
                sideDockMaxWidthDp = 480,
                zenHidesChrome = true,
                minMetadataDp = 12,
            ),
            LpLayoutModel.geometryFor("terminal"),
        )
        assertEquals(
            LpPackGeometry(
                packKey = "lcars",
                dockRailWidthDp = 76,
                dockBarHeightDp = 48,
                chatBarHeightDp = 120,
                toolbarHeightDp = 48,
                minimapSizeDp = 192,
                panelGapDp = 4,
                floatingDefaultWidthDp = 480,
                floatingDefaultHeightDp = 360,
                sideDockMinWidthDp = 240,
                sideDockMaxWidthDp = 480,
                zenHidesChrome = true,
                minMetadataDp = 0,
            ),
            LpLayoutModel.geometryFor("lcars"),
        )
        assertEquals(
            LpPackGeometry(
                packKey = "metro",
                dockRailWidthDp = 320,
                dockBarHeightDp = 64,
                chatBarHeightDp = 120,
                toolbarHeightDp = 64,
                minimapSizeDp = 192,
                panelGapDp = 8,
                floatingDefaultWidthDp = 480,
                floatingDefaultHeightDp = 360,
                sideDockMinWidthDp = 240,
                sideDockMaxWidthDp = 480,
                zenHidesChrome = true,
                minMetadataDp = 0,
            ),
            LpLayoutModel.geometryFor("metro"),
        )
        assertEquals(
            LpPackGeometry(
                packKey = "rule_rail",
                dockRailWidthDp = 280,
                dockBarHeightDp = 56,
                chatBarHeightDp = 110,
                toolbarHeightDp = 56,
                minimapSizeDp = 192,
                panelGapDp = 6,
                floatingDefaultWidthDp = 480,
                floatingDefaultHeightDp = 360,
                sideDockMinWidthDp = 240,
                sideDockMaxWidthDp = 480,
                zenHidesChrome = true,
                minMetadataDp = 0,
            ),
            LpLayoutModel.geometryFor("rule_rail"),
        )
        assertEquals(
            LpPackGeometry(
                packKey = "press",
                dockRailWidthDp = 300,
                dockBarHeightDp = 56,
                chatBarHeightDp = 110,
                toolbarHeightDp = 56,
                minimapSizeDp = 192,
                panelGapDp = 8,
                floatingDefaultWidthDp = 480,
                floatingDefaultHeightDp = 360,
                sideDockMinWidthDp = 240,
                sideDockMaxWidthDp = 480,
                zenHidesChrome = true,
                minMetadataDp = 0,
            ),
            LpLayoutModel.geometryFor("press"),
        )
    }

    @Test
    fun fifteenNewlyCoveredPacksDeriveDistinctNonPolishedDimensionsAndGuardrails() {
        val polished = LpLayoutModel.geometryFor("polished")
        val newlyCovered = setOf(
            "pipboy", "swiss", "brutalist", "skeuomorph", "frutiger_aero",
            "liquid_glass", "m3_expressive", "cyberpunk", "win95", "orbital",
            "compact", "stargate", "winamp", "psp_xmb", "mac_aqua",
        )
        assertEquals(15, newlyCovered.size)

        for (key in newlyCovered) {
            val g = LpLayoutModel.geometryFor(key)
            assertEquals(key, g.packKey)
            assertNotEquals("Pack $key must not silently reuse polished dimensions", polished.copy(packKey = key), g)
            assertTrue("toolbarHeightDp >= 48 for $key", g.toolbarHeightDp >= LpLayoutModel.HEADER_STRIP_DP)
            assertTrue("dockBarHeightDp >= 48 for $key", g.dockBarHeightDp >= LpLayoutModel.HEADER_STRIP_DP)
            assertEquals("sideDockMinWidthDp for $key", 240, g.sideDockMinWidthDp)
            assertEquals("sideDockMaxWidthDp for $key", 480, g.sideDockMaxWidthDp)
        }
    }

    @Test
    fun all21PacksValidateOnWideAndPhoneViewports() {
        for (pack in LayoutPacks.ALL) {
            val wide = LpLayoutModel.defaultState(pack.key, wideViewport)
            assertEquals(pack.key, wide.packKey)
            assertTrue("wide validate empty for ${pack.key}", LpLayoutModel.validate(wide).isEmpty())

            val phone = LpLayoutModel.defaultState(pack.key, phoneViewport)
            assertEquals(pack.key, phone.packKey)
            assertTrue("phone validate empty for ${pack.key}", LpLayoutModel.validate(phone).isEmpty())
            assertEquals(LpDockSlot.FLOATING, phone.panels["radar"]?.slot)
            assertEquals(LpDockSlot.LEFT, phone.panels["friends"]?.slot)
            assertEquals(240, phone.panels["friends"]?.widthDp)
        }
    }

    @Test
    fun chromePlacementCoversAll21NavChromeValuesExplicitly() {
        val allNavChromeNames = NavChrome.entries.map { it.name }.toSet()
        assertEquals(21, allNavChromeNames.size)
        assertEquals(allNavChromeNames, LpLayoutPackSwitcher.CHROME_PLACEMENTS.keys)

        assertEquals(
            LpLayoutPackSwitcher.LpChromePlacement.SPLIT_FRAME,
            LpLayoutPackSwitcher.chromePlacementFor(NavChrome.STARGATE_COMMAND.name),
        )
        assertEquals(
            LpLayoutPackSwitcher.LpChromePlacement.TOP_PIVOT,
            LpLayoutPackSwitcher.chromePlacementFor(NavChrome.PSP_XMB.name),
        )
        assertEquals(
            LpLayoutPackSwitcher.LpChromePlacement.BOTTOM_DOCK,
            LpLayoutPackSwitcher.chromePlacementFor("UNKNOWN_NAV_CHROME"),
        )
    }

    @Test
    fun switchPackFromPolishedCoversAllOther20PacksPreservingPaletteAndZen() {
        val polishedBase = LpLayoutModel.defaultState("polished", wideViewport)
            .copy(paletteKey = "amber", zen = true)

        for (pack in LayoutPacks.ALL) {
            if (pack.key == "polished") continue
            val outcome = LpLayoutPackSwitcher.switchPack(polishedBase, pack.key, emptyMap())
            assertTrue("Expected switched=true for ${pack.key}", outcome.switched)
            assertEquals(pack.key, outcome.state.packKey)
            assertEquals("amber", outcome.state.paletteKey)
            assertTrue("Zen must stay true across switch to ${pack.key}", outcome.state.zen)
            assertFalse("Known pack ${pack.key} must not report fallback", outcome.note.contains("unknown pack"))
        }
    }

    @Test
    fun isolatedPersistenceAcrossAll21Packs() {
        var stored: Map<String, String> = emptyMap()
        val expectedStates = LinkedHashMap<String, LpLayoutState>()

        for ((index, pack) in LayoutPacks.ALL.withIndex()) {
            var state = LpLayoutModel.defaultState(pack.key, wideViewport)
            if (index % 2 == 0) {
                state = LpLayoutModel.openPanel(state, "inventory")
            } else {
                state = LpLayoutModel.closePanel(state, "friends")
            }
            expectedStates[pack.key] = state
            stored = LpLayoutPackSwitcher.mergeSave(stored, state)
        }

        for ((packKey, expected) in expectedStates) {
            val loaded = LpLayoutPackSwitcher.loadForPack(stored, packKey, wideViewport)
            assertEquals("Isolated round-trip failed for $packKey", expected, loaded)
        }
    }
}
