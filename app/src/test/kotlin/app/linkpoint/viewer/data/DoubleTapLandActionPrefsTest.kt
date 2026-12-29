package app.linkpoint.viewer.data

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class DoubleTapInMemoryPrefs : SharedPreferences {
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
            removals += key
            staged.remove(key)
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

class DoubleTapLandActionPrefsTest {

    @Test
    fun doubleTapLandActionPersistsAndParsesCaseInsensitively() {
        val backing = DoubleTapInMemoryPrefs()
        val prefs = Prefs(backing)

        assertEquals(DoubleTapLandAction.DEFAULT, prefs.doubleTapLandAction)
        assertTrue(DoubleTapLandAction.LOCAL_TELEPORT.isEnabled)
        assertTrue(DoubleTapLandAction.AUTO_PILOT_WALK.isEnabled)
        assertFalse(DoubleTapLandAction.NONE.isEnabled)

        for (action in DoubleTapLandAction.entries) {
            prefs.doubleTapLandAction = action
            assertEquals(action, Prefs(backing).doubleTapLandAction)
            assertEquals(action, DoubleTapLandAction.fromKey(action.name.lowercase()))
        }

        assertEquals(DoubleTapLandAction.DEFAULT, DoubleTapLandAction.fromKey(null))
        assertEquals(DoubleTapLandAction.DEFAULT, DoubleTapLandAction.fromKey("unknown_mode"))
    }

    @Test
    fun doubleTapLandActionKeyIsRegisteredForBackupUnderControlsAudio() {
        val resolved = PrefsKeyRegistry.resolve("double_tap_land_action")
        assertNotNull("double_tap_land_action must be registered in PrefsKeyRegistry", resolved)
        assertEquals(SettingsCategory.CONTROLS_AUDIO, resolved!!.category)
        assertEquals(PrefValueType.STRING, resolved.valueType)
    }
}
