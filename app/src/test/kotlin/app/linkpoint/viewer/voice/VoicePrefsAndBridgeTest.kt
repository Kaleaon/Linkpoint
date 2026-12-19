package app.linkpoint.viewer.voice

import android.content.SharedPreferences
import app.linkpoint.core.voice.VoiceApmConfig
import app.linkpoint.core.voice.VoiceProcessingSettings
import app.linkpoint.viewer.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePrefsAndBridgeTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? {
            @Suppress("UNCHECKED_CAST")
            return (data[key] as? MutableSet<String>) ?: defValues
        }
        override fun getInt(key: String, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var clearAll = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply { pending[key] = values }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { pending[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { removals += key }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                data.putAll(pending)
            }
        }
    }

    @Test
    fun prefsPersistAndClampVoiceProcessingSettings() {
        val prefs = Prefs(InMemorySharedPreferences())
        assertEquals(VoiceProcessingSettings.DEFAULT, prefs.loadVoiceProcessingSettings())

        val custom = VoiceProcessingSettings(
            echoCancellation = false,
            automaticGainControl = false,
            noiseSuppressionLevel = VoiceProcessingSettings.NS_MODERATE,
        )
        prefs.saveVoiceProcessingSettings(custom)
        assertEquals(custom, prefs.loadVoiceProcessingSettings())
        assertFalse(prefs.voiceEchoCancellation)
        assertFalse(prefs.voiceAutomaticGainControl)
        assertEquals(VoiceProcessingSettings.NS_MODERATE, prefs.voiceNoiseSuppressionLevel)

        // Out-of-range noise suppression levels clamp into [NS_NONE, NS_VERY_HIGH].
        prefs.voiceNoiseSuppressionLevel = 99
        assertEquals(VoiceProcessingSettings.NS_VERY_HIGH, prefs.voiceNoiseSuppressionLevel)
        prefs.voiceNoiseSuppressionLevel = -5
        assertEquals(VoiceProcessingSettings.NS_NONE, prefs.voiceNoiseSuppressionLevel)
    }

    @Test
    fun nativeVoiceApmBridgeFallsBackGracefullyOnJvmAndEncodesAllFiveLevels() {
        assertFalse(NativeVoiceApmBridge.isAvailable())
        val factory = LinkpointAudioProcessingFactory(VoiceProcessingSettings.DEFAULT)
        assertEquals(0L, factory.createNative())
        assertFalse(factory.isNativeActive)
        assertFalse(factory.applySettings(VoiceProcessingSettings(noiseSuppressionLevel = VoiceProcessingSettings.NS_LOW)))

        assertEquals(-1, NativeVoiceApmBridge.encodeNoiseLevel(null))
        assertEquals(0, NativeVoiceApmBridge.encodeNoiseLevel(VoiceApmConfig.NoiseSuppressionLevel.LOW))
        assertEquals(1, NativeVoiceApmBridge.encodeNoiseLevel(VoiceApmConfig.NoiseSuppressionLevel.MODERATE))
        assertEquals(2, NativeVoiceApmBridge.encodeNoiseLevel(VoiceApmConfig.NoiseSuppressionLevel.HIGH))
        assertEquals(3, NativeVoiceApmBridge.encodeNoiseLevel(VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH))
        assertTrue(VoiceApmConfig.fromSettings(VoiceProcessingSettings.DEFAULT).noiseSuppressionEnabled)
    }
}
