package app.linkpoint.viewer.data

import android.content.SharedPreferences
import app.linkpoint.core.scene.AssetBlacklistEntry
import app.linkpoint.core.scene.AssetBlacklistType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

private class BlacklistTestSharedPreferences : SharedPreferences {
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

class PrefsAssetBlacklistTest {

    @Test
    fun permanentBlacklistPersistsPerAccountAndGridAcrossRestart() {
        val sp = BlacklistTestSharedPreferences()
        val prefs = Prefs(sp)
        val accountAgni = "agni_Alice Resident"
        val accountAditi = "aditi_Alice Resident"

        assertTrue(prefs.loadAssetBlacklist(accountAgni).isEmpty())

        val primId = UUID.randomUUID()
        val avatarId = UUID.randomUUID()
        val texId = UUID.randomUUID()
        val soundId = UUID.randomUUID()

        val agniEntries = listOf(
            AssetBlacklistEntry(primId, "Particle Spammer", AssetBlacklistType.OBJECT, "Sandboxes", 1_700_000_000_000L),
            AssetBlacklistEntry(avatarId, "Griefer Bot", AssetBlacklistType.AVATAR, "Welcome Hub", 1_700_000_100_000L),
            AssetBlacklistEntry(texId, "Flashing Texture", AssetBlacklistType.TEXTURE, "Club Zero", 1_700_000_200_000L),
            AssetBlacklistEntry(soundId, "Loud Horn", AssetBlacklistType.SOUND, "Club Zero", 1_700_000_300_000L),
        )
        prefs.saveAssetBlacklist(accountAgni, agniEntries)

        // Simulate app restart with a fresh Prefs instance over the same SharedPreferences.
        val reloaded = Prefs(sp).loadAssetBlacklist(accountAgni)
        assertEquals(agniEntries, reloaded)

        // Different grid/account remains isolated.
        assertTrue(Prefs(sp).loadAssetBlacklist(accountAditi).isEmpty())

        // Removing an entry and saving persists the removal.
        val updated = reloaded.filterNot { it.id == primId }
        prefs.saveAssetBlacklist(accountAgni, updated)
        assertEquals(updated, Prefs(sp).loadAssetBlacklist(accountAgni))
    }
}
