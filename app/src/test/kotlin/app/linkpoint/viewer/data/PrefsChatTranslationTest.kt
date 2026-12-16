package app.linkpoint.viewer.data

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class ChatTranslationInMemoryPrefs : SharedPreferences {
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
                val _ = removals.add(key)
            } else {
                val _ = removals.remove(key)
                staged[key] = value
            }
        }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (values == null) {
                val _ = removals.add(key)
            } else {
                val _ = removals.remove(key)
                staged[key] = values.toSet()
            }
        }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
            val _ = removals.remove(key)
            staged[key] = value
        }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
            val _ = removals.remove(key)
            staged[key] = value
        }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
            val _ = removals.remove(key)
            staged[key] = value
        }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
            val _ = removals.remove(key)
            staged[key] = value
        }

        override fun remove(key: String): SharedPreferences.Editor = apply {
            val _ = staged.remove(key)
            val _ = removals.add(key)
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
            for (k in removals) {
                val _ = data.remove(k)
            }
            data.putAll(staged)
        }
    }

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit
}

class PrefsChatTranslationTest {

    @Test
    fun translationPreferencesPersistAndNormalize() {
        val sp = ChatTranslationInMemoryPrefs()
        val prefs = Prefs(sp)

        assertFalse(prefs.chatTranslationLocalAuto)
        assertTrue(prefs.chatTranslationAutoThreadIds.isEmpty())
        assertTrue(prefs.chatTranslationWifiOnly)
        assertTrue(prefs.chatTranslationTargetLanguage.isNotBlank())

        prefs.chatTranslationTargetLanguage = "JA"
        prefs.chatTranslationLocalAuto = true
        prefs.chatTranslationAutoThreadIds = setOf("im:111", "group:222")
        prefs.chatTranslationWifiOnly = false

        val reloaded = Prefs(sp)
        assertEquals("ja", reloaded.chatTranslationTargetLanguage)
        assertTrue(reloaded.chatTranslationLocalAuto)
        assertEquals(setOf("im:111", "group:222"), reloaded.chatTranslationAutoThreadIds)
        assertFalse(reloaded.chatTranslationWifiOnly)
    }

    @Test
    fun allChatTranslationKeysRegisteredInPrefsKeyRegistry() {
        val registeredKeys = PrefsKeyRegistry.EXACT_KEYS.map { it.key }.toSet()
        assertTrue("chat_translation_target_lang" in registeredKeys)
        assertTrue("chat_translation_local_auto" in registeredKeys)
        assertTrue("chat_translation_auto_threads" in registeredKeys)
        assertTrue("chat_translation_wifi_only" in registeredKeys)
    }
}
