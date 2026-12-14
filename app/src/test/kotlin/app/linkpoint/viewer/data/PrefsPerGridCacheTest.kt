package app.linkpoint.viewer.data

import android.content.SharedPreferences
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.PersistedNotifications
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

private class PerGridTestSharedPreferences : SharedPreferences {
    val data = LinkedHashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
    override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (data[key] as? Set<String>)?.toMutableSet() ?: defValues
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
            if (value == null) removals += key else { removals -= key; staged[key] = value }
        }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (values == null) removals += key else { removals -= key; staged[key] = values.toSet() }
        }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { removals -= key; staged[key] = value }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { removals -= key; staged[key] = value }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { removals -= key; staged[key] = value }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { removals -= key; staged[key] = value }
        override fun remove(key: String): SharedPreferences.Editor = apply { staged.remove(key); removals += key }
        override fun clear(): SharedPreferences.Editor = apply { clearAll = true; staged.clear(); removals.clear() }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() {
            if (clearAll) data.clear()
            for (k in removals) data.remove(k)
            data.putAll(staged)
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}

class PrefsPerGridCacheTest {

    @Test
    fun muteListAndNotificationsAreIsolatedPerGridForSameAgentUuid() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val sharedAgentId = UUID.randomUUID()

        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
        val customGrid = Grid(
            key = "custom-testgrid-12345678",
            label = "Test OpenSim",
            loginUrl = "http://testgrid.example:8002/",
        )
        val customScope = GridCacheKey.fromGrid(customGrid)
        prefs.addCustomGrid(customGrid)

        // Save mute list and notifications on Agni.
        prefs.activeGridCacheKey = agniScope
        prefs.muteCacheStore.save(sharedAgentId, "1 $sharedAgentId AgniMuted|0\n", 111L)
        prefs.notificationStore.save(
            sharedAgentId,
            PersistedNotifications(
                items = listOf(
                    NotificationRecord(
                        id = "n1",
                        timestampMs = 1_000L,
                        category = NotificationCategory.ALERTS,
                        kind = NotificationKind.SIMULATOR_ALERT,
                        title = "Agni Alert",
                        body = "Hello from Agni",
                    ),
                ),
                doNotDisturb = false,
            ),
        )

        // Switch to OSgrid: same agent UUID must NOT see Agni's mutes or notifications.
        prefs.activeGridCacheKey = osgridScope
        assertNull(prefs.muteCacheStore.load(sharedAgentId))
        assertNull(prefs.notificationStore.load(sharedAgentId))

        // Save OSgrid-specific data for the same agent UUID.
        prefs.muteCacheStore.save(sharedAgentId, "1 $sharedAgentId OsgridMuted|0\n", 222L)
        prefs.notificationStore.save(
            sharedAgentId,
            PersistedNotifications(
                items = listOf(
                    NotificationRecord(
                        id = "n2",
                        timestampMs = 2_000L,
                        category = NotificationCategory.ALERTS,
                        kind = NotificationKind.SIMULATOR_ALERT,
                        title = "OSgrid Alert",
                        body = "Hello from OSgrid",
                    ),
                ),
                doNotDisturb = true,
            ),
        )

        // Switch to custom grid, store data, then delete custom grid and verify cleanup.
        prefs.activeGridCacheKey = customScope
        assertNull(prefs.muteCacheStore.load(sharedAgentId))
        prefs.muteCacheStore.save(sharedAgentId, "1 $sharedAgentId CustomMuted|0\n", 333L)
        assertNotNull(prefs.muteCacheStore.load(sharedAgentId))

        prefs.removeCustomGrid(customGrid.key)
        assertNull("Deleting custom grid must purge its cached mute list", prefs.loadCachedMuteList(sharedAgentId, customScope))

        // Both Agni and OSgrid retain their own isolated values.
        prefs.activeGridCacheKey = agniScope
        assertEquals(111L, prefs.muteCacheStore.load(sharedAgentId)?.crc)
        assertEquals("Agni Alert", prefs.notificationStore.load(sharedAgentId)?.items?.single()?.title)

        prefs.activeGridCacheKey = osgridScope
        assertEquals(222L, prefs.muteCacheStore.load(sharedAgentId)?.crc)
        assertEquals("OSgrid Alert", prefs.notificationStore.load(sharedAgentId)?.items?.single()?.title)
    }
}
