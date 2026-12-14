package app.linkpoint.viewer.data

import android.content.SharedPreferences
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.viewer.ui.LoginStartSelectorLogic
import app.linkpoint.viewer.ui.StartSelectionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FavoriteCacheTestSharedPreferences : SharedPreferences {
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

class CachedFavoritesAndStartSelectorTest {

    @Test
    fun codecRoundTripsEscapedNamesClampsCoordsAndFiltersInvalidEntries() {
        val items = listOf(
            CachedFavoriteLandmark("Ahern | Welcome \\ Hub", "Ahern", 128, 128, 30),
            CachedFavoriteLandmark("Caledon Oxbridge", "Caledon Oxbridge", 142, 95, 24),
            // Duplicate of first entry (case-insensitive) should be deduplicated.
            CachedFavoriteLandmark("ahern | welcome \\ hub", "ahern", 128, 128, 30),
            // Invalid region name with forbidden characters must be dropped.
            CachedFavoriteLandmark("Bad Region", "Bad<Region>&Inject", 10, 20, 30),
            // Blank name must be dropped.
            CachedFavoriteLandmark("   ", "Morris", 10, 20, 30),
            // Out-of-bounds coordinates should be clamped safely.
            CachedFavoriteLandmark("Sky Platform", "Cordova", -5, 400, 9999),
        )

        val encoded = CachedFavoriteLandmarkCodec.encode(items)
        val decoded = CachedFavoriteLandmarkCodec.decode(encoded)

        assertEquals(3, decoded.size)
        assertEquals("Ahern | Welcome \\ Hub", decoded[0].name)
        assertEquals("Ahern", decoded[0].regionName)
        assertEquals("uri:Ahern&128&128&30", decoded[0].toStartLocationUri())

        assertEquals("Caledon Oxbridge", decoded[1].name)
        assertEquals("Caledon Oxbridge (142, 95, 24)", decoded[1].coordinatesLabel())

        assertEquals("Sky Platform", decoded[2].name)
        assertEquals(0, decoded[2].x)
        assertEquals(255, decoded[2].y)
        assertEquals(4095, decoded[2].z)
    }

    @Test
    fun prefsIsolatesCachedFavoritesPerAccountAndGridAndClearsOnAccountOrGridRemoval() {
        val sp = FavoriteCacheTestSharedPreferences()
        val prefs = Prefs(sp)

        val kaleaonFavs = listOf(
            CachedFavoriteLandmark("Ahern Welcome Hub", "Ahern", 128, 128, 30),
            CachedFavoriteLandmark("Sandbox Cordova", "Cordova", 110, 120, 26),
        )
        val altFavs = listOf(
            CachedFavoriteLandmark("Builder Sandbox", "Wright Plaza", 64, 64, 25),
        )
        val customGrid = Grid(
            key = "custom-osgrid-test",
            label = "Custom Grid",
            loginUrl = "http://custom.example:8002/",
        )
        val customGridFavs = listOf(
            CachedFavoriteLandmark("Custom Plaza", "Welcome", 128, 128, 22),
        )

        prefs.addCustomGrid(customGrid)
        prefs.upsertSavedAccount(SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Kaleaon Resident"))
        prefs.upsertSavedAccount(SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alt_Builder"))
        prefs.saveCachedFavoriteLandmarks(Grid.AGNI.key, "Kaleaon Resident", kaleaonFavs)
        prefs.saveCachedFavoriteLandmarks(Grid.AGNI.key, "Alt_Builder", altFavs)
        prefs.saveCachedFavoriteLandmarks(customGrid.key, "Kaleaon Resident", customGridFavs)

        // Normalized resident names ("Kaleaon", "Kaleaon Resident", "kaleaon.resident") map to the same cache.
        assertEquals(kaleaonFavs, prefs.loadCachedFavoriteLandmarks(Grid.AGNI.key, "Kaleaon"))
        assertEquals(kaleaonFavs, prefs.loadCachedFavoriteLandmarks(Grid.AGNI.key, "kaleaon.resident"))

        // Strict isolation across residents on the same grid and across grids for the same resident.
        assertEquals(altFavs, prefs.loadCachedFavoriteLandmarks(Grid.AGNI.key, "Alt_Builder"))
        assertEquals(customGridFavs, prefs.loadCachedFavoriteLandmarks(customGrid.key, "Kaleaon Resident"))
        assertTrue(prefs.loadCachedFavoriteLandmarks(Grid.OSGRID.key, "Kaleaon Resident").isEmpty())

        // Removing a saved account removes its cached favorites without affecting other accounts.
        prefs.removeSavedAccount(Grid.AGNI.key, "Kaleaon Resident")
        assertTrue(prefs.loadCachedFavoriteLandmarks(Grid.AGNI.key, "Kaleaon Resident").isEmpty())
        assertEquals(altFavs, prefs.loadCachedFavoriteLandmarks(Grid.AGNI.key, "Alt_Builder"))

        // Removing a custom grid purges cached favorites stored under that grid.
        prefs.removeCustomGrid(customGrid.key)
        assertTrue(prefs.loadCachedFavoriteLandmarks(customGrid.key, "Kaleaon Resident").isEmpty())
    }

    @Test
    fun startSelectorLogicFormatsValidatedUrisAndLabelsForFavoritesRecentsAndCustom() {
        val favorites = LoginStartSelectorLogic.buildFavoriteOptions(
            listOf(
                CachedFavoriteLandmark("Ahern Welcome Hub", "Ahern", 128, 128, 30),
                CachedFavoriteLandmark("Bad Entry", "Invalid<Region>", 10, 10, 10),
            ),
        )
        assertEquals(1, favorites.size)
        assertEquals("uri:Ahern&128&128&30", favorites[0].startUri)
        assertEquals("uri:Ahern&128&128&30", LoginClient.normalizeStart(favorites[0].startUri))
        assertEquals("Ahern Welcome Hub", favorites[0].title)
        assertEquals("Ahern (128, 128, 30)", favorites[0].subtitle)

        val recents = LoginStartSelectorLogic.buildRecentOptions(
            listOf(
                TeleportHistoryEntry("Bellisseria Fairgrounds", 100L, 92.4f, 164.2f, 23.1f, 2000L),
                TeleportHistoryEntry("London City", 200L, 128f, 128f, 25f, 1000L),
                TeleportHistoryEntry("Bad&Injected", 300L, 10f, 10f, 10f, 500L),
            ),
        )
        assertEquals(2, recents.size)
        assertEquals("uri:Bellisseria Fairgrounds&92&164&23", recents[0].startUri)
        assertEquals("uri:London City&128&128&25", recents[1].startUri)
        assertEquals("London City (128, 128, 25)", recents[1].subtitle)

        // Favorite selected -> shows landmark name, not blank custom input.
        assertEquals(
            "Ahern Welcome Hub",
            LoginStartSelectorLogic.resolveStartLabel(
                start = "uri:Ahern&128&128&30",
                customStartMode = false,
                selectedDest = favorites[0].destination,
                selectedFavoriteName = "Ahern Welcome Hub",
                favorites = favorites,
                recents = recents,
            ),
        )
        assertEquals(
            StartSelectionKind.FAVORITE,
            LoginStartSelectorLogic.resolveSelectionKind(
                start = "uri:Ahern&128&128&30",
                customStartMode = false,
                selectedFavoriteName = "Ahern Welcome Hub",
                favorites = favorites,
                recents = recents,
            ),
        )

        // Recent selected -> shows readable region + coordinates label.
        assertEquals(
            "London City (128, 128, 25)",
            LoginStartSelectorLogic.resolveStartLabel(
                start = "uri:London City&128&128&25",
                customStartMode = false,
                selectedDest = recents[1].destination,
                selectedFavoriteName = null,
                favorites = favorites,
                recents = recents,
            ),
        )
        assertEquals(
            StartSelectionKind.RECENT,
            LoginStartSelectorLogic.resolveSelectionKind(
                start = "uri:London City&128&128&25",
                customStartMode = false,
                selectedFavoriteName = null,
                favorites = favorites,
                recents = recents,
            ),
        )

        // Standard and custom modes.
        assertEquals(
            "Last location",
            LoginStartSelectorLogic.resolveStartLabel("last", false, null, null, favorites, recents),
        )
        assertEquals(
            "Home",
            LoginStartSelectorLogic.resolveStartLabel("home", false, null, null, favorites, recents),
        )
        assertEquals(
            "Custom region or SLurl",
            LoginStartSelectorLogic.resolveStartLabel("last", true, null, null, favorites, recents),
        )
        assertEquals(
            "Morris (50, 60, 22)",
            LoginStartSelectorLogic.resolveStartLabel(
                start = "uri:Morris&50&60&22",
                customStartMode = true,
                selectedDest = SlurlDestination("Morris", 50, 60, 22),
                selectedFavoriteName = null,
                favorites = favorites,
                recents = recents,
            ),
        )
        assertNull(LoginStartSelectorLogic.normalizedUriOrNull("last"))
        assertNull(LoginStartSelectorLogic.normalizedUriOrNull("uri:Bad<Region>&1&2&3"))
    }
}
