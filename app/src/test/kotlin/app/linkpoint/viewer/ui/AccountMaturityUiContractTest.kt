package app.linkpoint.viewer.ui

import android.content.SharedPreferences
import app.linkpoint.viewer.data.PrefValueType
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.PrefsKeyRegistry
import app.linkpoint.viewer.data.SettingsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private class MaturityInMemoryPrefs : SharedPreferences {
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

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit
}

class AccountMaturityUiContractTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun maturityPrefKeyIsPersistedAndAllowlistedInPrefsKeyRegistry() {
        val sp = MaturityInMemoryPrefs()
        val prefs = Prefs(sp)
        assertEquals("", prefs.lastSyncedMaturityRating)

        prefs.lastSyncedMaturityRating = "M"
        val scopedKey = "${Prefs.KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX}${prefs.activeGridCacheKey}"
        assertEquals("M", Prefs(sp).lastSyncedMaturityRating)
        assertEquals("M", sp.data[scopedKey])

        assertFalse(PrefsKeyRegistry.isExcludedKey(scopedKey))
        val resolvedScoped = PrefsKeyRegistry.resolve(scopedKey)
        assertNotNull("Expected scoped maturity key in PrefsKeyRegistry", resolvedScoped)
        assertEquals(SettingsCategory.GRIDS_NAVIGATION, resolvedScoped!!.category)
        assertEquals(PrefValueType.STRING, resolvedScoped.valueType)

        assertFalse(PrefsKeyRegistry.isExcludedKey(Prefs.KEY_ACCOUNT_MATURITY_RATING))
        val resolvedLegacy = PrefsKeyRegistry.resolve(Prefs.KEY_ACCOUNT_MATURITY_RATING)
        assertNotNull("Expected KEY_ACCOUNT_MATURITY_RATING in PrefsKeyRegistry", resolvedLegacy)
        assertEquals(SettingsCategory.GRIDS_NAVIGATION, resolvedLegacy!!.category)
        assertEquals(PrefValueType.STRING, resolvedLegacy.valueType)
    }

    @Test
    fun settingsTeleportAndGridSearchWireMaturityControlsAndRecovery() {
        val moreSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt").readText() +
            "\n" +
            resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/SettingsScreen.kt").readText()
        assertTrue(moreSrc.contains("SETTINGS_MATURITY_PANEL_KEY"))
        assertTrue(moreSrc.contains("AccountMaturitySettingsPanel"))
        assertTrue(moreSrc.contains("ThemedToolPanel("))
        assertTrue(moreSrc.contains("ThemedRadioRow("))
        assertTrue(moreSrc.contains(".selectableGroup()"))

        val teleportSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/crystal/TeleportModalSheet.kt").readText()
        assertTrue(teleportSrc.contains("TeleportMessages.CODE_MATURITY_RESTRICTED"))
        assertTrue(teleportSrc.contains("teleport_maturity_raise_and_retry"))
        assertTrue(teleportSrc.contains("teleport_maturity_settings"))
        assertTrue(teleportSrc.contains("accountMaturity.canRaise"))

        val rootSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        assertTrue(rootSrc.contains("onRaiseMaturityAndRetry = { host.raiseAccountMaturityAndRetryTeleport() }"))
        assertTrue(rootSrc.contains("host.openSettingsTargetKey.value = SETTINGS_MATURITY_PANEL_KEY"))

        val searchSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/GridSearchScreen.kt").readText()
        assertTrue(searchSrc.contains("host.session.accountMaturity.collectAsState()"))
        assertTrue(searchSrc.contains("enabled = moderateAllowed"))
        assertTrue(searchSrc.contains("enabled = adultAllowed"))
        assertTrue(searchSrc.contains("LaunchedEffect(moderateAllowed, adultAllowed)"))
    }
}
