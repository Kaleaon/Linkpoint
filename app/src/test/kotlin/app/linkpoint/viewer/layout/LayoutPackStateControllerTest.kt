package app.linkpoint.viewer.layout

import android.content.SharedPreferences
import app.linkpoint.viewer.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class LayoutTestSharedPreferences : SharedPreferences {
    val data = LinkedHashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
    override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (data[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = data.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val staged = LinkedHashMap<String, Any?>()
        private val removals = HashSet<String>()
        private var clearAll = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
            if (value == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = value
            }
        }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (values == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = values.toSet()
            }
        }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun remove(key: String): SharedPreferences.Editor = apply {
            staged.remove(key)
            removals += key
        }
        override fun clear(): SharedPreferences.Editor = apply {
            clearAll = true
            staged.clear()
            removals.clear()
        }
        override fun commit(): Boolean {
            apply()
            return true
        }
        override fun apply() {
            if (clearAll) data.clear()
            for (k in removals) data.remove(k)
            data.putAll(staged)
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}

class LayoutPackStateControllerTest {

    @Test
    fun switchPackPersistsMergeSavePerPackAndRestoresAcrossRestart() {
        val sp = LayoutTestSharedPreferences()
        val prefs = Prefs(sp)
        val viewport = LpViewport(1280, 800)

        val controller = LayoutPackStateController(
            initialPackKey = "polished",
            initialPaletteKey = "ink",
            loadOverrides = { prefs.layoutPackOverrides },
            saveOverrides = { prefs.layoutPackOverrides = it },
            initialViewport = viewport,
        )

        // Customize HUD panels in "polished": open inventory and close radar.
        controller.setPanelVisible("inventory", true)
        controller.setPanelVisible("radar", false)
        assertTrue(controller.layoutState.value.panels["inventory"]?.open == true)
        assertFalse(controller.layoutState.value.panels["radar"]?.open == true)

        // Switch to "lcars": should load lcars defaults (radar open, inventory closed).
        val toLcars = controller.switchPack("lcars", "ink")
        assertTrue(toLcars.switched)
        assertEquals("lcars", controller.layoutState.value.packKey)
        assertTrue(controller.layoutState.value.panels["radar"]?.open == true)
        assertFalse(controller.layoutState.value.panels["inventory"]?.open == true)

        // Customize "lcars": open map and close friends.
        controller.setPanelVisible("map", true)
        controller.setPanelVisible("friends", false)

        // Switch back to "polished": polished's overrides must be restored intact.
        val backToPolished = controller.switchPack("polished", "ink")
        assertTrue(backToPolished.switched)
        assertEquals("polished", controller.layoutState.value.packKey)
        assertTrue(controller.layoutState.value.panels["inventory"]?.open == true)
        assertFalse(controller.layoutState.value.panels["radar"]?.open == true)
        assertFalse(controller.layoutState.value.panels["map"]?.open == true)

        // Simulate app restart with fresh Prefs and fresh LayoutPackStateController.
        val restartedPrefs = Prefs(sp)
        val restarted = LayoutPackStateController(
            initialPackKey = "polished",
            initialPaletteKey = "ink",
            loadOverrides = { restartedPrefs.layoutPackOverrides },
            saveOverrides = { restartedPrefs.layoutPackOverrides = it },
            initialViewport = viewport,
        )
        assertTrue(restarted.layoutState.value.panels["inventory"]?.open == true)
        assertFalse(restarted.layoutState.value.panels["radar"]?.open == true)

        // Switching to "lcars" after restart restores lcars' persisted panel overrides.
        restarted.switchPack("lcars", "ink")
        assertTrue(restarted.layoutState.value.panels["map"]?.open == true)
        assertFalse(restarted.layoutState.value.panels["friends"]?.open == true)
    }

    @Test
    fun zenAndPaletteCarryAcrossSwitchAndPersist() {
        val sp = LayoutTestSharedPreferences()
        val prefs = Prefs(sp)
        val viewport = LpViewport(1280, 800)

        val controller = LayoutPackStateController(
            initialPackKey = "polished",
            initialPaletteKey = "amber",
            loadOverrides = { prefs.layoutPackOverrides },
            saveOverrides = { prefs.layoutPackOverrides = it },
            initialViewport = viewport,
        )

        controller.setZen(true)
        assertTrue(controller.layoutState.value.zen)

        val outcome = controller.switchPack("terminal", "amber")
        assertTrue(outcome.switched)
        assertEquals("terminal", controller.layoutState.value.packKey)
        assertEquals("amber", controller.layoutState.value.paletteKey)
        assertTrue(controller.layoutState.value.zen)
        assertTrue(outcome.note.contains("applies when Zen is off"))

        // Verify persisted map carries zen=true and paletteKey=amber.
        assertEquals("true", Prefs(sp).layoutPackOverrides["layout.zen"])
        assertEquals("amber", Prefs(sp).layoutPackOverrides["layout.paletteKey"])
    }

    @Test
    fun nonBridgePacksPersistIsolatedOverridesWithoutMutatingPolished() {
        val sp = LayoutTestSharedPreferences()
        val prefs = Prefs(sp)
        val viewport = LpViewport(1280, 800)

        val controller = LayoutPackStateController(
            initialPackKey = "polished",
            initialPaletteKey = "ink",
            loadOverrides = { prefs.layoutPackOverrides },
            saveOverrides = { prefs.layoutPackOverrides = it },
            initialViewport = viewport,
        )

        // Leave polished with default open panels (inventory closed, friends open, radar open).
        assertFalse(controller.layoutState.value.panels["inventory"]?.open == true)
        assertTrue(controller.layoutState.value.panels["friends"]?.open == true)

        // Switch to orbital and open inventory.
        val toOrbital = controller.switchPack("orbital", "ink")
        assertTrue(toOrbital.switched)
        assertEquals("orbital", controller.layoutState.value.packKey)
        controller.setPanelVisible("inventory", true)
        assertTrue(controller.layoutState.value.panels["inventory"]?.open == true)

        // Switch to winamp and close friends.
        val toWinamp = controller.switchPack("winamp", "ink")
        assertTrue(toWinamp.switched)
        assertEquals("winamp", controller.layoutState.value.packKey)
        assertFalse(controller.layoutState.value.panels["inventory"]?.open == true)
        controller.setPanelVisible("friends", false)
        assertFalse(controller.layoutState.value.panels["friends"]?.open == true)

        // Switch to compact and open map.
        val toCompact = controller.switchPack("compact", "ink")
        assertTrue(toCompact.switched)
        assertEquals("compact", controller.layoutState.value.packKey)
        controller.setPanelVisible("map", true)

        // Switch to stargate and close radar.
        val toStargate = controller.switchPack("stargate", "ink")
        assertTrue(toStargate.switched)
        assertEquals("stargate", controller.layoutState.value.packKey)
        controller.setPanelVisible("radar", false)

        // Verify orbital restores open inventory without affecting winamp or polished.
        val backToOrbital = controller.switchPack("orbital", "ink")
        assertTrue(backToOrbital.switched)
        assertEquals("orbital", controller.layoutState.value.packKey)
        assertTrue(controller.layoutState.value.panels["inventory"]?.open == true)
        assertTrue(controller.layoutState.value.panels["friends"]?.open == true)
        assertFalse(controller.layoutState.value.panels["map"]?.open == true)

        // Verify polished overrides remain untouched.
        val backToPolished = controller.switchPack("polished", "ink")
        assertTrue(backToPolished.switched)
        assertEquals("polished", controller.layoutState.value.packKey)
        assertFalse(controller.layoutState.value.panels["inventory"]?.open == true)
        assertTrue(controller.layoutState.value.panels["friends"]?.open == true)
        assertTrue(controller.layoutState.value.panels["radar"]?.open == true)
        assertFalse(controller.layoutState.value.panels["map"]?.open == true)

        val stored = Prefs(sp).layoutPackOverrides
        assertEquals("true", stored["layout.pack.orbital.panel.inventory.open"])
        assertEquals("false", stored["layout.pack.winamp.panel.friends.open"])
        assertEquals("true", stored["layout.pack.compact.panel.map.open"])
        assertEquals("false", stored["layout.pack.stargate.panel.radar.open"])
        assertEquals("false", stored["layout.pack.polished.panel.inventory.open"])
        assertEquals("true", stored["layout.pack.polished.panel.friends.open"])
    }

    @Test
    fun canonicalAliasResolvesToTargetPackNamespaceAndRestoresAcrossRestart() {
        val sp = LayoutTestSharedPreferences()
        val prefs = Prefs(sp)
        val viewport = LpViewport(1280, 800)

        val controller = LayoutPackStateController(
            initialPackKey = "polished",
            initialPaletteKey = "ink",
            loadOverrides = { prefs.layoutPackOverrides },
            saveOverrides = { prefs.layoutPackOverrides = it },
            initialViewport = viewport,
        )

        val outcome = controller.switchPack("modern_glass", "ink")
        assertTrue(outcome.switched)
        assertEquals("liquid_glass", controller.layoutState.value.packKey)
        assertFalse("Canonical alias must not report unknown fallback", outcome.note.contains("unknown pack"))

        controller.setPanelVisible("inventory", true)
        assertEquals("true", Prefs(sp).layoutPackOverrides["layout.pack.liquid_glass.panel.inventory.open"])

        val restarted = LayoutPackStateController(
            initialPackKey = "modern_glass",
            initialPaletteKey = "ink",
            loadOverrides = { Prefs(sp).layoutPackOverrides },
            saveOverrides = { Prefs(sp).layoutPackOverrides = it },
            initialViewport = viewport,
        )
        assertEquals("liquid_glass", restarted.layoutState.value.packKey)
        assertTrue(restarted.layoutState.value.panels["inventory"]?.open == true)
    }
}
