package app.linkpoint.viewer.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O1 layout-model vectors A-O1-1..A-O1-14 (mirror cycle 122 spec,
 * hidden_files/MIRROR-C122-ANDROID-SPEC.md §11) — mirrors of Windows
 * V-O1-1..V-O1-14, expressed in Android parameters. Pure-JVM unit tests
 * over the model (no Compose, no device, no MockGrid sockets).
 * Viewport values are in dp.
 */
class LpLayoutModelTest {

    private val vp = LpViewport(1920, 1080)
    private val model = LpLayoutModel

    @Test
    fun aO1_1_defaultStateWideAndPhone() {
        for (pack in model.GEOMETRY.keys) {
            val s = model.defaultState(pack, vp)
            assertTrue("validate empty for $pack", model.validate(s).isEmpty())
        }
        val polished = model.defaultState("polished", vp)
        assertEquals(
            setOf("world_3d", "chat", "friends", "radar"),
            polished.panels.filter { it.value.open }.keys,
        )
        val fraction = model.unobstructedFraction(polished)
        assertEquals(0.558f, fraction, 0.002f)
        assertTrue("default fraction below the 0.85 budget (G-O1-2)", fraction < 0.85f)
        // Android phone case: 390x844 is NARROW — Radar floats, Friends
        // stays LEFT at 240 dp, and the measured fraction is recorded
        // (it is NOT 0.558 and must not be asserted as such).
        val phone = LpViewport(390, 844)
        val phoneState = model.defaultState("polished", phone)
        assertTrue("phone state validates", model.validate(phoneState).isEmpty())
        assertEquals(LpDockSlot.FLOATING, phoneState.panels["radar"]?.slot)
        assertEquals(LpDockSlot.LEFT, phoneState.panels["friends"]?.slot)
        assertEquals(240, phoneState.panels["friends"]?.widthDp)
        val phoneFraction = model.unobstructedFraction(phoneState)
        println("A-O1-1 phone 390x844 measured unobstructed fraction = $phoneFraction")
        assertTrue("phone fraction below the WIDE 0.558", phoneFraction < 0.558f)
        assertTrue("phone fraction above zero", phoneFraction > 0f)
    }

    @Test
    fun aO1_2_unknownKeys() {
        val unknown = model.defaultState("no_such_pack", vp)
        assertEquals("polished", unknown.packKey)
        assertEquals(
            model.defaultState("polished", vp).panels,
            unknown.panels,
        )
        val map = model.toProperties(model.defaultState("polished", vp)).toMutableMap()
        map["layout.paletteKey"] = "no_such_palette"
        val loaded = model.fromProperties(map, vp, currentPaletteKey = "ink")
        assertEquals("ink", loaded.paletteKey)
        // Android-only packs fall back to polished until design supplies
        // their geometry (C122 §4) — the fallback is visible, not silent.
        assertEquals("polished", model.resolvedPackKey("orbital"))
        assertEquals("polished", model.resolvedPackKey("compact"))
        assertEquals("polished", model.defaultState("orbital", vp).packKey)
        assertEquals("polished", model.defaultState("compact", vp).packKey)
    }

    @Test
    fun aO1_3_closeReopenRoundTrip() {
        var s = model.defaultState("polished", vp)
        s = model.closePanel(s, "friends")
        assertEquals(LpDockSlot.HIDDEN, s.panels["friends"]?.slot)
        assertEquals(LpDockSlot.LEFT, s.panels["friends"]?.prevSlot)
        val fraction = model.unobstructedFraction(s)
        assertTrue("fraction rises past 0.69, was $fraction", fraction in 0.69f..0.71f)
        s = model.openPanel(s, "friends")
        assertEquals(LpDockSlot.LEFT, s.panels["friends"]?.slot)
        assertEquals(320, s.panels["friends"]?.widthDp)
    }

    @Test
    fun aO1_4_moveFloatDockRoundTrip() {
        var s = model.defaultState("polished", vp)
        s = model.movePanel(s, "inventory", LpDockSlot.LEFT, 0)
        assertEquals(LpDockSlot.LEFT, s.panels["inventory"]?.slot)
        s = model.floatPanel(s, "inventory", LpRect(100, 100, 480, 360))
        assertEquals(LpDockSlot.FLOATING, s.panels["inventory"]?.slot)
        assertEquals(LpRect(100, 100, 480, 360), s.panels["inventory"]?.floatRectDp)
        s = model.dockPanel(s, "inventory", LpDockSlot.RIGHT)
        assertEquals(LpDockSlot.RIGHT, s.panels["inventory"]?.slot)
        assertEquals(320, s.panels["inventory"]?.widthDp)
        assertNull("no stale float rect after docking", s.panels["inventory"]?.floatRectDp)
    }

    @Test
    fun aO1_5_minimise() {
        var s = model.defaultState("polished", vp)
        s = model.minimisePanel(s, "friends")
        assertTrue(s.panels["friends"]?.minimised == true)
        val fraction = model.unobstructedFraction(s)
        assertEquals(0.690f, fraction, 0.002f)
        val minimisedRect = model.panelRect(s, model.def("friends")!!)
        assertEquals(48, minimisedRect?.heightDp)
        s = model.unminimisePanel(s, "friends")
        val restoredRect = model.panelRect(s, model.def("friends")!!)
        assertEquals(904, restoredRect?.heightDp)
    }

    @Test
    fun aO1_6_persistenceRoundTrip() {
        val s = model.defaultState("polished", vp)
            .let { model.openPanel(it, "inventory") }
            .let { model.floatPanel(it, "teleport", LpRect(50, 60, 480, 360)) }
            .let { model.minimisePanel(it, "friends") }
            .let { model.closePanel(it, "radar") }
        val props = model.toProperties(s)
        val roundTripped = model.fromProperties(props, vp)
        assertEquals(s, roundTripped)
        // Per-pack independence: the two packs' panel-key sets are disjoint.
        val lcarsProps = model.toProperties(model.defaultState("lcars", vp))
        val polishedPanelKeys = props.keys.filter { it.startsWith("layout.pack.") }.toSet()
        val lcarsPanelKeys = lcarsProps.keys.filter { it.startsWith("layout.pack.") }.toSet()
        assertTrue(
            "polished and lcars panel keys must not collide",
            polishedPanelKeys.intersect(lcarsPanelKeys).isEmpty(),
        )
        assertEquals("lcars", model.fromProperties(lcarsProps, vp).packKey)
        // Closed panels round-trip as HIDDEN with no float rect (§7).
        assertEquals(LpDockSlot.HIDDEN, roundTripped.panels["radar"]?.slot)
        assertNull(roundTripped.panels["radar"]?.floatRectDp)
    }

    @Test
    fun aO1_7_failOpen() {
        val future = mutableMapOf<String, String>()
        future["layout.schemaVersion"] = "99"
        future["layout.packKey"] = "polished"
        val loaded99 = model.fromProperties(future, vp)
        assertEquals(model.defaultState("polished", vp), loaded99)
        val junk = model.toProperties(model.defaultState("lcars", vp)).toMutableMap()
        junk["layout.pack.lcars.panel.friends.slot"] = "SIDEWAYS"
        junk["layout.pack.lcars.panel.friends.widthDp"] = "-50"
        junk["layout.pack.lcars.panel.ghost_panel.open"] = "true"
        junk["layout.pack.lcars.panel.radar.slot"] = "BASE"
        val loaded = model.fromProperties(junk, vp)
        assertTrue(model.validate(loaded).isEmpty())
        assertEquals(LpDockSlot.LEFT, loaded.panels["friends"]?.slot)
        assertNull(loaded.panels["ghost_panel"])
        assertEquals(LpDockSlot.RIGHT, loaded.panels["radar"]?.slot)
    }

    @Test
    fun aO1_8_packSwitch() {
        val s0 = model.defaultState("polished", vp)
        val s1 = model.applyPack(s0, "lcars")
        assertEquals("lcars", s1.packKey)
        assertTrue(s1.panels["chat"]?.open == true)
        assertTrue(s1.panels["friends"]?.open == true)
        assertTrue(s1.panels["radar"]?.open == true)
        // lcars rail 76 clamps up to the 240-dp minimum (C-O5-4).
        assertEquals(240, s1.panels["friends"]?.widthDp)
        assertEquals(120, s1.panels["chat"]?.heightDp)
    }

    @Test
    fun aO1_9_zenRoundTrip() {
        val s = model.defaultState("polished", vp)
        val zen = model.setZen(s, true)
        assertEquals(1.0f, model.unobstructedFraction(zen), 0.0f)
        assertTrue(model.visiblePanels(zen).isEmpty())
        assertEquals(s, model.setZen(zen, false))
    }

    @Test
    fun aO1_10_registryCompleteness() {
        assertEquals(32, model.REGISTRY.size)
        val codes = model.REGISTRY.mapNotNull { it.code }.sorted()
        assertEquals(
            listOf(
                "1010", "1020", "1030", "1040", "1050", "1060",
                "2010", "2020", "2030", "2040", "2050",
                "3010", "3020", "3030", "3040",
                "4020", "4030", "5010", "5020", "5030", "5040",
            ),
            codes,
        )
        assertEquals(11, model.REGISTRY.count { it.bridgeExtra })
        assertTrue(model.REGISTRY.filter { it.bridgeExtra }.all { it.code == null })
        assertEquals(model.REGISTRY.size, model.REGISTRY.map { it.id }.toSet().size)
        assertTrue(
            model.REGISTRY.all { it.defaultSlot in it.allowedSlots },
        )
    }

    @Test
    fun aO1_11_reservedSlots() {
        assertTrue(model.REGISTRY.none { it.defaultSlot == LpDockSlot.TOP })
        assertEquals(listOf("chat"), model.REGISTRY.filter { it.defaultSlot == LpDockSlot.BOTTOM }.map { it.id })
        assertEquals(listOf("world_3d"), model.REGISTRY.filter { it.defaultSlot == LpDockSlot.BASE }.map { it.id })
        val s = model.defaultState("polished", vp)
        assertNull(model.panelRect(s, model.def("world_3d")!!))
    }

    @Test
    fun aO1_12_narrowViewport() {
        val narrow = LpViewport(700, 1080)
        assertEquals(LpViewportClass.NARROW, model.viewportClass(narrow))
        val s = model.defaultState("polished", narrow)
        assertEquals(240, s.panels["friends"]?.widthDp)
        assertEquals(LpDockSlot.FLOATING, s.panels["radar"]?.slot)
        val radarRect = s.panels["radar"]?.floatRectDp!!
        assertTrue(radarRect.xDp + radarRect.widthDp <= 700)
        assertTrue(radarRect.yDp + radarRect.heightDp <= 1080)
        // Android phone case.
        val phone = model.defaultState("polished", LpViewport(390, 844))
        assertEquals(LpViewportClass.NARROW, model.viewportClass(LpViewport(390, 844)))
        assertEquals(LpDockSlot.FLOATING, phone.panels["radar"]?.slot)
        assertEquals(LpDockSlot.LEFT, phone.panels["friends"]?.slot)
        assertEquals(240, phone.panels["friends"]?.widthDp)
    }

    @Test
    fun aO1_13_floatingClamp() {
        assertEquals(
            LpRect(1440, 720, 480, 360),
            model.clampFloatRect(LpRect(1800, 900, 480, 360), vp),
        )
        assertEquals(
            LpRect(0, 0, 1920, 1080),
            model.clampFloatRect(LpRect(-100, -50, 3000, 2000), vp),
        )
        val s = model.defaultState("polished", vp)
            .let { model.floatPanel(it, "teleport", LpRect(1800, 900, 480, 360)) }
        assertEquals(LpRect(1440, 720, 480, 360), s.panels["teleport"]?.floatRectDp)
    }

    @Test
    fun aO1_14_wholeVectorSetRan() {
        // The whole vector set ran: this class holds exactly the 14
        // A-O1 vectors (the c84 V20 / Windows V-O1-14 pattern — the
        // runner counts the methods, so a silently dropped vector fails
        // here instead of passing quietly).
        val count = javaClass.declaredMethods.count {
            it.getAnnotation(Test::class.java) != null
        }
        assertEquals(14, count)
    }
}
