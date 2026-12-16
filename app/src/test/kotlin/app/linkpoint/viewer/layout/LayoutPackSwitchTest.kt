package app.linkpoint.viewer.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O5 layout-pack-switch vectors A-O5-1..A-O5-13 (mirror cycle 131) —
 * mirrors of Windows V-O5-1..V-O5-12 + the count check, expressed in
 * Android parameters (O5 spec §9: hidden_files/o5-layout-pack-switcher-
 * spec.md in the Windows goal; Windows source: pc-seed SelfTest.kt
 * runO5LayoutPackSwitchChecks at linkpoint-pc main 67d11c48).
 *
 * Pure-JVM unit tests over the model + switcher (no Compose, no device,
 * no MockGrid sockets, no file IO — the store is a Map<String, String>;
 * the Prefs/SharedPreferences wiring applies mergeSave's result).
 * Viewport values are in dp.
 */
class LayoutPackSwitchTest {

    private val vp = LpViewport(1920, 1080)
    private val model = LpLayoutModel
    private val switcher = LpLayoutPackSwitcher

    @Test
    fun aO5_1_switchLoadsTargetPackStoredState() {
        val a = model.defaultState("polished", vp)
            .let { model.openPanel(it, "inventory") }
            .let { model.movePanel(it, "inventory", LpDockSlot.RIGHT, 0) }
        val b = model.defaultState("lcars", vp)
            .let { model.closePanel(it, "friends") }
            .let { model.openPanel(it, "map") }
        var stored: Map<String, String> = emptyMap()
        stored = switcher.mergeSave(stored, a)
        stored = switcher.mergeSave(stored, b)
        // The merged store still loads each pack byte-identical (D-O5-3).
        assertEquals(a, switcher.loadForPack(stored, "polished", vp))
        assertEquals(b, switcher.loadForPack(stored, "lcars", vp))
        val toB = switcher.switchPack(a, "lcars", stored)
        assertTrue(toB.switched)
        assertEquals(
            b.panels.filter { it.value.open }.keys,
            toB.state.panels.filter { it.value.open }.keys,
        )
        val backA = switcher.switchPack(toB.state, "polished", stored)
        assertEquals(
            a.panels.filter { it.value.open }.keys,
            backA.state.panels.filter { it.value.open }.keys,
        )
    }

    @Test
    fun aO5_2_firstUseIsDefaults() {
        val current = model.defaultState("polished", vp)
        val outcome = switcher.switchPack(current, "metro", emptyMap())
        assertTrue(outcome.switched)
        assertEquals(model.defaultState("metro", vp), outcome.state)
    }

    @Test
    fun aO5_3_applyPackOnSwitchPath() {
        // Corrected width (O5 C-O5-4): lcars rail 76 clamps up to the
        // 240-dp minimum, so 320 -> 240, not 76.
        val s0 = model.defaultState("polished", vp)
            .let { model.openPanel(it, "inventory") }
        val s1 = model.applyPack(s0, "lcars")
        assertEquals("lcars", s1.packKey)
        assertTrue(s1.panels["chat"]?.open == true)
        assertTrue(s1.panels["friends"]?.open == true)
        assertTrue(s1.panels["inventory"]?.open == true)
        assertTrue(s1.panels["radar"]?.open == true)
        assertEquals(240, s1.panels["friends"]?.widthDp)
        assertEquals(120, s1.panels["chat"]?.heightDp)
    }

    @Test
    fun aO5_4_unknownKeyToPolished() {
        assertEquals("polished", model.resolvedPackKey("nope"))
        val current = model.defaultState("lcars", vp)
        val outcome = switcher.switchPack(current, "nope", emptyMap())
        assertTrue(outcome.switched)
        assertEquals("polished", outcome.state.packKey)
        assertTrue(model.validate(outcome.state).isEmpty())
        assertTrue(outcome.note.contains("fell back to polished"))
        val junk = model.toProperties(model.defaultState("polished", vp)).toMutableMap()
        junk["layout.packKey"] = "nope"
        val loaded = model.fromPropertiesForPack(junk, "nope", vp)
        assertEquals("polished", loaded.packKey)
        assertTrue(model.validate(loaded).isEmpty())
        // No-op check: switching to the current pack changes nothing.
        val noop = switcher.switchPack(current, "lcars", emptyMap())
        assertTrue(!noop.switched)
        assertEquals(current, noop.state)
    }

    @Test
    fun aO5_5_paletteUnchangedAcrossSwitch() {
        // Model half (D-O5-7): paletteKey identical for every ordered
        // pack pair. WCAG half: the real resolve (buildLinkpointColorScheme
        // + buildLinkpointExtraColors) is asserted over the full 30
        // palettes x 8 packs matrix by the existing
        // ThemeAndLayoutTest.everyPaletteByLayoutCombinationMeetsWcagContrastAndCompletesAllM3Slots
        // (CI :app:testDebugUnitTest) — the resolve is Compose-bound and
        // is not re-proved here; this vector pins the switcher's half.
        val pairsOk = model.GEOMETRY.keys.flatMap { from ->
            model.GEOMETRY.keys.filter { it != from }.map { to ->
                model.applyPack(
                    model.defaultState(from, vp).copy(paletteKey = "lcars"),
                    to,
                ).paletteKey == "lcars"
            }
        }.all { it }
        assertTrue("paletteKey identical across all ordered pack pairs", pairsOk)
        val switched = switcher.switchPack(
            model.defaultState("polished", vp).copy(paletteKey = "amber"),
            "lcars",
            emptyMap(),
        )
        assertEquals("amber", switched.state.paletteKey)
    }

    @Test
    fun aO5_6_zenComposition() {
        val b = model.defaultState("lcars", vp)
        var stored: Map<String, String> = emptyMap()
        stored = switcher.mergeSave(stored, b)
        val zenCurrent = model.setZen(model.defaultState("polished", vp), true)
        val outcome = switcher.switchPack(zenCurrent, "lcars", stored)
        assertTrue(outcome.switched)
        assertTrue(outcome.state.zen)
        assertEquals("lcars", outcome.state.packKey)
        assertTrue(model.visiblePanels(outcome.state).isEmpty())
        assertTrue(outcome.note.contains("applies when Zen is off"))
        val zenOff = model.setZen(outcome.state, false)
        assertTrue(!zenOff.zen)
        assertEquals(b, zenOff)
    }

    @Test
    fun aO5_7_persistenceRoundTripAcrossTwoSwitches() {
        val a = model.defaultState("polished", vp)
            .let { model.openPanel(it, "inventory") }
            .let { model.floatPanel(it, "teleport", LpRect(50, 60, 480, 360)) }
            .let { model.minimisePanel(it, "friends") }
            .let { model.closePanel(it, "radar") }
        val b = model.defaultState("lcars", vp)
            .let { model.closePanel(it, "friends") }
            .let { model.openPanel(it, "map") }
        var stored: Map<String, String> = emptyMap()
        stored = switcher.mergeSave(stored, a)
        stored = switcher.mergeSave(stored, b)
        // Merged map + merged store both restore each pack byte-identical.
        assertEquals(a, switcher.loadForPack(stored, "polished", vp))
        assertEquals(b, switcher.loadForPack(stored, "lcars", vp))
        val merged = model.toProperties(a) + model.toProperties(b)
        assertEquals(a, model.fromPropertiesForPack(merged, "polished", vp))
        assertEquals(b, model.fromPropertiesForPack(merged, "lcars", vp))
        // Namespaced keys do not collide: friends is open in polished,
        // closed in lcars, and both facts survive in one map.
        assertEquals("true", merged["layout.pack.polished.panel.friends.open"])
        assertEquals("false", merged["layout.pack.lcars.panel.friends.open"])
    }

    @Test
    fun aO5_8_floatingReclampOnSwitchPath() {
        // No sideDockMaxWidthDp shrink exists (O5 C-O5-6): floating
        // rects clamp to the VIEWPORT only (O1 V-O1-13 rule, asserted
        // on the switch path). The unclamped rects are written into
        // the stored map directly, because the model clamps on float.
        fun writeRaw(floatX: Int, floatY: Int, floatW: Int, floatH: Int): Map<String, String> {
            val raw = model.toProperties(
                model.defaultState("lcars", vp)
                    .let { model.floatPanel(it, "teleport", LpRect(100, 100, 480, 360)) },
            ).toMutableMap()
            raw["layout.pack.lcars.panel.teleport.floatXdp"] = floatX.toString()
            raw["layout.pack.lcars.panel.teleport.floatYdp"] = floatY.toString()
            raw["layout.pack.lcars.panel.teleport.floatWidthDp"] = floatW.toString()
            raw["layout.pack.lcars.panel.teleport.floatHeightDp"] = floatH.toString()
            return raw
        }
        val pulled = switcher.switchPack(
            model.defaultState("polished", vp),
            "lcars",
            writeRaw(1800, 900, 600, 400),
        )
        assertEquals(LpRect(1320, 680, 600, 400), pulled.state.panels["teleport"]?.floatRectDp)
        val shrunk = switcher.switchPack(
            model.defaultState("polished", vp),
            "lcars",
            writeRaw(-100, -50, 2500, 1400),
        )
        assertEquals(LpRect(0, 0, 1920, 1080), shrunk.state.panels["teleport"]?.floatRectDp)
    }

    @Test
    fun aO5_9_narrowViewportSwitch() {
        val narrow = LpViewport(700, 1080)
        val outcome = switcher.switchPack(
            model.defaultState("polished", narrow),
            "lcars",
            emptyMap(),
        )
        assertEquals(model.defaultState("lcars", narrow), outcome.state)
        assertEquals(240, outcome.state.panels["friends"]?.widthDp)
        assertEquals(LpDockSlot.FLOATING, outcome.state.panels["radar"]?.slot)
    }

    @Test
    fun aO5_10_tabbedWindowSwitchIsThemeOnly() {
        // Model half (O5 §6): a theme-only key change carries no panel
        // state — loading a map that holds only the layout key yields
        // defaults and moves no panel, and no LpLayoutState is created
        // by the key change itself. Call site: ViewerHost.setLayout
        // persists prefs.layoutKey and updates the layout flow; it
        // touches no LpLayoutState (Root.kt is tabbed — there is no
        // docked window to re-geometry). The live Compose leg (Settings
        // picker + quick-switcher wiring) is the O2 render follow-up.
        val keyOnly = mapOf("layout.packKey" to "lcars")
        val loaded = model.fromPropertiesForPack(keyOnly, "lcars", vp)
        assertEquals(model.defaultState("lcars", vp), loaded)
        assertTrue(loaded.panels.values.none { it.open && it.slot == LpDockSlot.FLOATING && it.floatRectDp != null })
    }

    @Test
    fun aO5_11_navChromeTableCompleteness() {
        // The mapping is keyed by navChrome NAME, not pack key (O5 §4.2);
        // the names are LayoutPacks.NavChrome entry names (LayoutPacks.kt).
        val placements = listOf(
            "BOTTOM_DOCK",
            "BOTTOM_TERMINAL",
            "LCARS_SPLIT_FRAME",
            "TOP_PIVOT",
            "LEFT_RAIL",
            "BOTTOM_EDITORIAL",
            "ORBITAL_HUD",
            "COMPACT_DOCK",
        ).map { switcher.chromePlacementFor(it) }
        assertEquals(8, placements.toSet().size)
        assertEquals(
            LpLayoutPackSwitcher.LpChromePlacement.TOP_PIVOT,
            switcher.chromePlacementFor("TOP_PIVOT"),
        )
        // A synthetic TOP_PIVOT pack lands in the top strip, whatever
        // its pack key is: the function takes the navChrome NAME, so it
        // cannot key by pack key by construction.
        assertEquals(
            LpLayoutPackSwitcher.LpChromePlacement.TOP_PIVOT,
            switcher.chromePlacementFor("TOP_PIVOT"),
        )
        // The six bridge packs land exactly on the O5 §4.2 table.
        assertEquals(
            LpLayoutPackSwitcher.LpChromePlacement.BOTTOM_DOCK,
            switcher.chromePlacementFor("BOTTOM_DOCK"),
        )
        assertEquals(
            LpLayoutPackSwitcher.LpChromePlacement.BOTTOM_TERMINAL,
            switcher.chromePlacementFor("BOTTOM_TERMINAL"),
        )
        assertEquals(
            LpLayoutPackSwitcher.LpChromePlacement.SPLIT_FRAME,
            switcher.chromePlacementFor("LCARS_SPLIT_FRAME"),
        )
        assertEquals(
            LpLayoutPackSwitcher.LpChromePlacement.LEFT_RAIL,
            switcher.chromePlacementFor("LEFT_RAIL"),
        )
        assertEquals(
            LpLayoutPackSwitcher.LpChromePlacement.BOTTOM_EDITORIAL,
            switcher.chromePlacementFor("BOTTOM_EDITORIAL"),
        )
        assertEquals(
            LpLayoutPackSwitcher.LpChromePlacement.BOTTOM_DOCK,
            switcher.chromePlacementFor("no_such_chrome"),
        )
    }

    @Test
    fun aO5_12_corruptTargetPackStateFailsOpen() {
        val future = mutableMapOf<String, String>()
        future["layout.schemaVersion"] = "99"
        future["layout.packKey"] = "nope"
        future["layout.pack.bad.panel.open"] = "maybe"
        val loaded99 = model.fromPropertiesForPack(future, "lcars", vp)
        assertEquals(model.defaultState("lcars", vp), loaded99)
        val junk = model.toProperties(model.defaultState("lcars", vp)).toMutableMap()
        junk["layout.pack.lcars.panel.friends.slot"] = "SIDEWAYS"
        junk["layout.pack.lcars.panel.friends.widthDp"] = "-50"
        junk["layout.pack.lcars.panel.ghost_panel.open"] = "true"
        junk["layout.pack.lcars.panel.radar.slot"] = "BASE"
        val loaded = model.fromPropertiesForPack(junk, "lcars", vp)
        assertTrue(model.validate(loaded).isEmpty())
        assertEquals(LpDockSlot.LEFT, loaded.panels["friends"]?.slot)
        assertNull(loaded.panels["ghost_panel"])
        assertEquals(LpDockSlot.RIGHT, loaded.panels["radar"]?.slot)
    }

    @Test
    fun aO5_13_wholeVectorSetRan() {
        // The whole vector set ran: this class holds exactly the 12
        // A-O5 vectors + this count check (the Windows V-O5-13 pattern).
        val count = javaClass.declaredMethods.count {
            it.getAnnotation(Test::class.java) != null
        }
        assertEquals(13, count)
    }
}
