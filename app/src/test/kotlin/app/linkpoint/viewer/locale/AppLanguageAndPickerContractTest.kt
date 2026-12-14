package app.linkpoint.viewer.locale

import android.content.SharedPreferences
import app.linkpoint.viewer.LoginFormDraft
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.ui.resolveRestoredDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Behavioral and structural contract tests for the top-bar language pill, shared
 * [LanguagePickerSheet], `SettingsScreen` Language panel, `android:localeConfig`,
 * and `LoginScreen` localization.
 */
class AppLanguageAndPickerContractTest {

    private fun readAppFile(relPath: String): String = listOf(File(relPath), File("app", relPath)).first { it.exists() }.readText()

    @Test
    fun normalizeTagAndLookupHandleCanonicalAndRegionalTags() {
        assertEquals("", AppLanguages.normalizeTag(null))
        assertEquals("", AppLanguages.normalizeTag(""))
        assertEquals("", AppLanguages.normalizeTag("   "))
        assertEquals("en", AppLanguages.normalizeTag("en-US"))
        assertEquals("es", AppLanguages.normalizeTag("es-MX"))
        assertEquals("it", AppLanguages.normalizeTag("it-IT"))
        assertEquals("pt-BR", AppLanguages.normalizeTag("pt"))
        assertEquals("pt-BR", AppLanguages.normalizeTag("pt_BR"))
        assertEquals("pt-BR", AppLanguages.normalizeTag("pt-BR"))
        assertEquals("ru", AppLanguages.normalizeTag("ru-RU"))
        assertEquals("zh-CN", AppLanguages.normalizeTag("zh"))
        assertEquals("zh-CN", AppLanguages.normalizeTag("zh-CN"))
        assertEquals("zh-CN", AppLanguages.normalizeTag("zh-Hans"))
        assertEquals("zh-CN", AppLanguages.normalizeTag("zh-Hans-CN"))
        assertEquals("ar", AppLanguages.normalizeTag("ar-SA"))
        assertEquals("", AppLanguages.normalizeTag("xx-UNKNOWN"))
    }

    @Test
    fun nativeAutonymsAndPillCodesArePreservedAndRtlIsDetected() {
        val expectedAutonyms = mapOf(
            "en" to ("EN" to "English"),
            "es" to ("ES" to "Español"),
            "fr" to ("FR" to "Français"),
            "de" to ("DE" to "Deutsch"),
            "it" to ("IT" to "Italiano"),
            "pt-BR" to ("PT" to "Português"),
            "ru" to ("RU" to "Русский"),
            "ja" to ("JA" to "日本語"),
            "ko" to ("KO" to "한국어"),
            "zh-CN" to ("ZH" to "简体中文"),
            "ar" to ("AR" to "العربية"),
        )
        assertEquals(11, AppLanguages.ALL.size)
        assertEquals(expectedAutonyms.size, AppLanguages.ALL.size)
        for ((tag, pair) in expectedAutonyms) {
            val lang = AppLanguages.byTag(tag)!!
            assertEquals(tag, lang.tag)
            assertEquals(pair.first, lang.shortCode)
            assertEquals(pair.second, lang.nativeName)
            assertEquals(pair.first, AppLanguages.pillCode(tag, Locale.US))
        }
        assertTrue(AppLanguages.isRtl("ar", Locale.US))
        assertFalse(AppLanguages.isRtl("en", Locale.US))
        assertFalse(AppLanguages.isRtl("it", Locale.US))
        assertFalse(AppLanguages.isRtl("ru", Locale.US))
        assertFalse(AppLanguages.isRtl("ja", Locale.US))
        assertEquals("FR", AppLanguages.pillCode("", Locale.FRANCE))
        assertEquals("IT", AppLanguages.pillCode("", Locale.ITALY))
    }

    @Test
    fun filterMatchesNativeScriptEnglishNameTagAndSystemDefault() {
        val (allSystem, allLangs) = AppLanguages.filter("", "System default", Locale.US)
        assertTrue(allSystem)
        assertEquals(AppLanguages.ALL.size, allLangs.size)

        val (jaSystem, jaLangs) = AppLanguages.filter("日本語", "System default", Locale.US)
        assertFalse(jaSystem)
        assertEquals(listOf("ja"), jaLangs.map { it.tag })

        val (esSystem, esLangs) = AppLanguages.filter("Spanish", "System default", Locale.US)
        assertFalse(esSystem)
        assertEquals(listOf("es"), esLangs.map { it.tag })

        val (itNativeSystem, itNativeLangs) = AppLanguages.filter("Italiano", "System default", Locale.US)
        assertFalse(itNativeSystem)
        assertEquals(listOf("it"), itNativeLangs.map { it.tag })

        val (itEnSystem, itEnLangs) = AppLanguages.filter("Italian", "System default", Locale.US)
        assertFalse(itEnSystem)
        assertEquals(listOf("it"), itEnLangs.map { it.tag })

        val (ruNativeSystem, ruNativeLangs) = AppLanguages.filter("Русский", "System default", Locale.US)
        assertFalse(ruNativeSystem)
        assertEquals(listOf("ru"), ruNativeLangs.map { it.tag })

        val (ruEnSystem, ruEnLangs) = AppLanguages.filter("Russian", "System default", Locale.US)
        assertFalse(ruEnSystem)
        assertEquals(listOf("ru"), ruEnLangs.map { it.tag })

        val (arSystem, arLangs) = AppLanguages.filter("العربية", "System default", Locale.US)
        assertFalse(arSystem)
        assertEquals(listOf("ar"), arLangs.map { it.tag })

        val (sysMatch, _) = AppLanguages.filter("system", "System default", Locale.US)
        assertTrue(sysMatch)

        val (noneSystem, noneLangs) = AppLanguages.filter("klingon", "System default", Locale.US)
        assertFalse(noneSystem)
        assertTrue(noneLangs.isEmpty())
    }

    @Test
    fun prefsPersistsAppLanguageTagAcrossInstances() {
        val sp = InMemorySharedPreferences()
        val prefs1 = Prefs(sp)
        assertEquals("", prefs1.appLanguageTag)
        prefs1.appLanguageTag = "ja"

        val prefs2 = Prefs(sp)
        assertEquals("ja", prefs2.appLanguageTag)

        prefs2.appLanguageTag = ""
        assertEquals("", Prefs(sp).appLanguageTag)
    }

    @Test
    fun manifestAndLocaleConfigDeclareAllSupportedLanguages() {
        val manifest = readAppFile("src/main/AndroidManifest.xml")
        assertTrue(
            "AndroidManifest.xml must keep android:supportsRtl=\"true\"",
            manifest.contains("android:supportsRtl=\"true\""),
        )
        val buildGradle = readAppFile("build.gradle.kts")
        assertTrue(
            "app/build.gradle.kts must enable AGP generateLocaleConfig = true",
            buildGradle.contains("generateLocaleConfig = true"),
        )
        val resourcesProps = readAppFile("src/main/res/resources.properties")
        assertTrue(
            "resources.properties must declare unqualifiedResLocale=en",
            resourcesProps.contains("unqualifiedResLocale=en"),
        )
    }

    @Test
    fun loginScreenAndSettingsScreenShareLanguagePickerAndKeepScrollIndicesAccurate() {
        val loginSrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt")
        assertTrue(loginSrc.contains("login_language_button"))
        assertTrue(loginSrc.contains("Icons.Filled.Language"))
        assertTrue(loginSrc.contains("LanguagePickerSheet(host = host"))
        assertTrue(loginSrc.contains("LoginSubmitBlocker"))

        val moreSrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt")
        assertTrue(moreSrc.contains("item(key = \"settings_language_panel\")"))
        assertTrue(moreSrc.contains("settings_language_picker_button"))
        assertTrue(moreSrc.contains("LanguagePickerSheet(host = host"))
        assertTrue(
            "SETTINGS_NOTIFICATIONS_PANEL_KEY scroll index must be updated to 4",
            moreSrc.contains("SETTINGS_NOTIFICATIONS_PANEL_KEY -> 4"),
        )
        assertTrue(
            "SETTINGS_CONNECTION_PANEL_KEY scroll index must be updated to 5",
            moreSrc.contains("SETTINGS_CONNECTION_PANEL_KEY -> 5"),
        )

        val mainActivitySrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/MainActivity.kt")
        assertTrue(mainActivitySrc.contains("override fun attachBaseContext"))
        assertTrue(mainActivitySrc.contains("AppLocaleController.wrapContext"))
    }

    @Test
    fun loginFormDraftMatchesOnlySameAccountAndTracksRestorableState() {
        val emptyDraft = LoginFormDraft(accountKey = "agni|Alice Resident")
        assertFalse(emptyDraft.hasRestorableState())
        assertTrue(emptyDraft.matchesAccount("agni|Alice Resident"))
        assertFalse(emptyDraft.matchesAccount("agni|Bob Resident"))
        assertFalse(LoginFormDraft(accountKey = "").matchesAccount(""))

        val passwordDraft = LoginFormDraft(
            accountKey = "agni|Alice Resident",
            password = "secret",
            passwordVisible = true,
            passwordEditedManually = true,
        )
        assertTrue(passwordDraft.hasRestorableState())
        assertTrue(passwordDraft.matchesAccount("agni|Alice Resident"))
        assertFalse(passwordDraft.matchesAccount("osgrid|Alice Resident"))

        val unlockedDraft = LoginFormDraft(
            accountKey = "agni|Alice Resident",
            unlockedAccountKey = "agni|Alice Resident",
        )
        assertTrue(unlockedDraft.hasRestorableState())
    }

    @Test
    fun resolveRestoredDestinationParsesCustomInputAndUriStartAcrossRecreation() {
        val customDest = resolveRestoredDestination(
            customStartMode = true,
            customStartInput = "Ahern/128/128/30",
            start = "last",
        )
        assertNotNull(customDest)
        assertEquals("Ahern", customDest!!.region)
        assertEquals(128, customDest.x)
        assertEquals(128, customDest.y)
        assertEquals(30, customDest.z)

        val uriDest = resolveRestoredDestination(
            customStartMode = false,
            customStartInput = "",
            start = "uri:Morris&64&96&25",
        )
        assertNotNull(uriDest)
        assertEquals("Morris", uriDest!!.region)
        assertEquals(64, uriDest.x)
        assertEquals(96, uriDest.y)
        assertEquals(25, uriDest.z)

        assertNull(
            resolveRestoredDestination(
                customStartMode = false,
                customStartInput = "",
                start = "last",
            ),
        )
        assertNull(
            resolveRestoredDestination(
                customStartMode = true,
                customStartInput = "",
                start = "uri:Ahern&128&128&30",
            ),
        )
    }

    @Test
    fun loginScreenAndLanguagePickerObserveConfigurationLocaleAndExposeA11yAndDraftLifecycle() {
        val loginSrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt")
        assertTrue(loginSrc.contains("LocalConfiguration.current"))
        assertTrue(loginSrc.contains("configuration.locales.isEmpty"))
        assertTrue(loginSrc.contains("remember(appLanguageTag, systemLocale)"))
        assertTrue(loginSrc.contains("AppLanguages.pillCode(appLanguageTag, systemLocale)"))
        assertTrue(loginSrc.contains("R.string.shell_login_language_cd"))
        assertTrue(loginSrc.contains(".semantics { contentDescription = languageButtonCd }"))
        assertTrue(loginSrc.contains("host.currentLoginFormDraft(initialAccountKey)"))
        assertTrue(loginSrc.contains("host.updateLoginFormDraft("))
        assertTrue(loginSrc.contains("host.clearLoginFormDraft()"))
        assertTrue(loginSrc.contains("resolveRestoredDestination("))
        assertFalse(
            "Plaintext password must never be stored via rememberSaveable",
            loginSrc.contains("var password by rememberSaveable"),
        )

        val pickerSrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LanguagePicker.kt")
        assertTrue(pickerSrc.contains("LocalConfiguration.current"))
        assertTrue(pickerSrc.contains("configuration.locales.isEmpty"))
        assertTrue(pickerSrc.contains("remember(systemLocale) { AppLanguages.systemDefaultNativeName(systemLocale) }"))
        assertTrue(pickerSrc.contains("systemLocale = systemLocale"))

        val viewerHostSrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        assertTrue(viewerHostSrc.contains("private var loginFormDraft: LoginFormDraft? = null"))
        assertTrue(viewerHostSrc.contains("fun currentLoginFormDraft(accountKey: String)"))
        assertTrue(viewerHostSrc.contains("fun clearLoginFormDraft()"))
        val connectIdx = viewerHostSrc.indexOf("session.connect(result, grid)")
        val clearAfterConnectIdx = viewerHostSrc.indexOf("clearLoginFormDraft()", startIndex = connectIdx)
        assertTrue(
            "ViewerHost.login must clear LoginFormDraft after session.connect succeeds",
            connectIdx > 0 && clearAfterConnectIdx > connectIdx,
        )

        val baseStringsShell = readAppFile("src/main/res/values/strings_shell.xml")
        assertTrue(baseStringsShell.contains("name=\"shell_login_language_cd\""))
        assertTrue(baseStringsShell.contains("%1\$s"))
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var cleared = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (cleared) map.clear()
                for (r in removals) map.remove(r)
                map.putAll(pending)
            }
        }
    }
}
