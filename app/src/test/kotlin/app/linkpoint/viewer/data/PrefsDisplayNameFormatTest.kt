package app.linkpoint.viewer.data

import android.content.SharedPreferences
import app.linkpoint.core.model.AvatarName
import app.linkpoint.core.model.DisplayNameFormat
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

private class DisplayNameInMemoryPrefs : SharedPreferences {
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

class PrefsDisplayNameFormatTest {

    @Test
    fun displayNameFormatDefaultsAndPersistsAcrossRestarts() {
        val sp = DisplayNameInMemoryPrefs()
        val firstRun = Prefs(sp)
        assertEquals(DisplayNameFormat.DISPLAY_NAME_WITH_USERNAME, firstRun.displayNameFormat)

        firstRun.displayNameFormat = DisplayNameFormat.DISPLAY_NAME_ONLY
        assertEquals(DisplayNameFormat.DISPLAY_NAME_ONLY, Prefs(sp).displayNameFormat)

        firstRun.displayNameFormat = DisplayNameFormat.LEGACY_ONLY
        assertEquals(DisplayNameFormat.LEGACY_ONLY, Prefs(sp).displayNameFormat)

        sp.data["display_name_format"] = "UNKNOWN_CORRUPT_VALUE"
        assertEquals(DisplayNameFormat.DISPLAY_NAME_WITH_USERNAME, Prefs(sp).displayNameFormat)
    }

    @Test
    fun avatarNameFormatsCorrectlyForAllModes() {
        val custom = AvatarName(
            agentId = UUID.fromString("11111111-2222-3333-4444-555555555555"),
            username = "luna.stardust",
            displayName = "Luna ★",
            legacyFirstName = "Luna",
            legacyLastName = "Stardust",
            isDisplayNameDefault = false,
        )
        assertEquals("Luna ★", custom.format(DisplayNameFormat.DISPLAY_NAME_ONLY))
        assertEquals("Luna ★ (luna.stardust)", custom.format(DisplayNameFormat.DISPLAY_NAME_WITH_USERNAME))
        assertEquals("Luna Stardust", custom.format(DisplayNameFormat.LEGACY_ONLY))

        val defaultName = AvatarName(
            agentId = UUID.fromString("22222222-3333-4444-5555-666666666666"),
            username = "alex.resident",
            displayName = "Alex",
            legacyFirstName = "Alex",
            legacyLastName = "Resident",
            isDisplayNameDefault = true,
        )
        assertEquals("Alex", defaultName.format(DisplayNameFormat.DISPLAY_NAME_ONLY))
        assertEquals("Alex", defaultName.format(DisplayNameFormat.DISPLAY_NAME_WITH_USERNAME))
        assertEquals("Alex Resident", defaultName.format(DisplayNameFormat.LEGACY_ONLY))
    }
}
