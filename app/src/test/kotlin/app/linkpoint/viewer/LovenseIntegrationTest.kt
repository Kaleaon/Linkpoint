package app.linkpoint.viewer

import android.content.SharedPreferences
import app.linkpoint.viewer.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class LovenseIntegrationTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) removals += key
            }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) map.clear()
                for (k in removals) map.remove(k)
                for ((k, v) in pending) {
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }
    }

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile
        }
        error("Repository root not found")
    }

    @Test
    fun androidManifestRemainsFreeOfBluetoothAndLocationPermissions() {
        val manifest = File(repoRoot(), "app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.INTERNET"))
        assertTrue(manifest.contains("""android:networkSecurityConfig="@xml/network_security_config""""))
        assertFalse(manifest.contains("""android:usesCleartextTraffic="true""""))
        assertFalse("Manifest must not request BLUETOOTH_SCAN", manifest.contains("BLUETOOTH_SCAN"))
        assertFalse("Manifest must not request BLUETOOTH_CONNECT", manifest.contains("BLUETOOTH_CONNECT"))
        assertFalse("Manifest must not request ACCESS_FINE_LOCATION", manifest.contains("ACCESS_FINE_LOCATION"))
        assertFalse("Manifest must not request ACCESS_COARSE_LOCATION", manifest.contains("ACCESS_COARSE_LOCATION"))
    }

    @Test
    fun prefsDefaultsToDisabledAndPersistsLovenseConfigAndTrustedOwners() {
        val prefs = Prefs(InMemorySharedPreferences())
        val initial = prefs.loadLovenseConfig()
        assertFalse("Lovense must default to disabled", initial.enabled)
        assertEquals("127.0.0.1", initial.host)
        assertEquals(20010, initial.httpPort)
        assertEquals(30010, initial.httpsPort)
        assertFalse(initial.useHttps)
        assertEquals(20, initial.intensityCap)
        assertTrue(initial.trustedOwners.isEmpty())

        val ownerA = UUID.randomUUID()
        val ownerB = UUID.randomUUID()
        prefs.lovenseEnabled = true
        prefs.lovenseHost = "192.168.1.42"
        prefs.lovenseHttpPort = 20011
        prefs.lovenseHttpsPort = 30011
        prefs.lovenseUseHttps = true
        prefs.lovenseIntensityCap = 99 // should clamp to 20
        prefs.saveLovenseTrustedOwners(setOf(ownerA, ownerB))

        val loaded = prefs.loadLovenseConfig()
        assertTrue(loaded.enabled)
        assertEquals("192.168.1.42", loaded.host)
        assertEquals(20011, loaded.httpPort)
        assertEquals(30011, loaded.httpsPort)
        assertTrue(loaded.useHttps)
        assertEquals(20, loaded.intensityCap)
        assertEquals(setOf(ownerA, ownerB), loaded.trustedOwners)

        prefs.lovenseIntensityCap = 0 // should clamp to 1
        assertEquals(1, prefs.lovenseIntensityCap)
    }

    @Test
    fun uiScreensExposeLovenseSettingsHudBadgeAndPanicStopSheet() {
        val root = repoRoot()
        val worldScreen = File(root, "app/src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()
        val moreScreens = File(root, "app/src/main/kotlin/app/linkpoint/viewer/ui/SettingsScreen.kt").readText()
        val socialUi = File(root, "app/src/main/kotlin/app/linkpoint/viewer/ui/SocialAndRlvaUi.kt").readText()

        assertTrue(worldScreen.contains("LOVENSE_CONTROL"))
        assertTrue(worldScreen.contains("world_lovense_badge"))
        assertTrue(worldScreen.contains("world_lovense_panic_stop_chip"))
        assertTrue(worldScreen.contains("LovenseControlSheet("))

        assertTrue(moreScreens.contains("settings_lovense_toggle"))
        assertTrue(moreScreens.contains("settings_lovense_discover_button"))
        assertTrue(moreScreens.contains("settings_lovense_test_pulse_button"))

        assertTrue(socialUi.contains("fun LovenseControlSheet("))
        assertTrue(socialUi.contains("fun LovenseConsentBanner("))
        assertTrue(socialUi.contains("lovense_panic_stop_button"))
        assertTrue(socialUi.contains("lovense_resume_button"))
    }
}
