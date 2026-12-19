package app.linkpoint.viewer.locale

import android.content.SharedPreferences
import app.linkpoint.viewer.LoginFormDraft
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.PrefsKeyRegistry
import app.linkpoint.viewer.ui.SETTINGS_CONNECTION_PANEL_KEY
import app.linkpoint.viewer.ui.SETTINGS_MATURITY_PANEL_KEY
import app.linkpoint.viewer.ui.SETTINGS_NOTIFICATIONS_PANEL_KEY
import app.linkpoint.viewer.ui.SETTINGS_PANEL_DESCRIPTORS
import app.linkpoint.viewer.ui.resolveRestoredDestination
import app.linkpoint.viewer.ui.resolveSettingsPanelIndex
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
        val loginSrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt") +
            "\n" + readAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreenLogic.kt")
        assertTrue(loginSrc.contains("login_language_button"))
        assertTrue(loginSrc.contains("Icons.Filled.Language"))
        assertTrue(loginSrc.contains("LanguagePickerSheet(host = host"))
        assertTrue(loginSrc.contains("LoginSubmitBlocker"))

        val moreSrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/ui/SettingsScreen.kt")
        assertTrue(moreSrc.contains("item(key = \"settings_language_panel\")"))
        assertTrue(moreSrc.contains("settings_language_picker_button"))
        assertTrue(moreSrc.contains("LanguagePickerSheet(host = host"))
        val notificationsIdx = resolveSettingsPanelIndex(SETTINGS_PANEL_DESCRIPTORS, SETTINGS_NOTIFICATIONS_PANEL_KEY)
        val connectionIdx = resolveSettingsPanelIndex(SETTINGS_PANEL_DESCRIPTORS, SETTINGS_CONNECTION_PANEL_KEY)
        val maturityIdx = resolveSettingsPanelIndex(SETTINGS_PANEL_DESCRIPTORS, SETTINGS_MATURITY_PANEL_KEY)
        assertTrue(
            "SETTINGS_NOTIFICATIONS_PANEL_KEY must resolve via SETTINGS_PANEL_DESCRIPTORS",
            notificationsIdx >= 0,
        )
        assertTrue(
            "SETTINGS_CONNECTION_PANEL_KEY must resolve via SETTINGS_PANEL_DESCRIPTORS",
            connectionIdx >= 0,
        )
        assertTrue(
            "SETTINGS_MATURITY_PANEL_KEY must resolve via SETTINGS_PANEL_DESCRIPTORS",
            maturityIdx >= 0,
        )
        assertEquals(
            SETTINGS_PANEL_DESCRIPTORS.indexOfFirst { it.key == SETTINGS_NOTIFICATIONS_PANEL_KEY },
            notificationsIdx,
        )
        assertEquals(
            SETTINGS_PANEL_DESCRIPTORS.indexOfFirst { it.key == SETTINGS_CONNECTION_PANEL_KEY },
            connectionIdx,
        )
        assertEquals(
            SETTINGS_PANEL_DESCRIPTORS.indexOfFirst { it.key == SETTINGS_MATURITY_PANEL_KEY },
            maturityIdx,
        )
        assertEquals(notificationsIdx + 1, connectionIdx)
        assertEquals(connectionIdx + 1, maturityIdx)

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
        assertTrue(loginSrc.contains("AppLocaleController.resolveSystemLocale("))
        assertFalse(loginSrc.contains("configuration.locales.isEmpty"))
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
        assertTrue(pickerSrc.contains("AppLocaleController.resolveSystemLocale("))
        assertFalse(pickerSrc.contains("configuration.locales.isEmpty"))
        assertTrue(pickerSrc.contains("remember(systemLocale) { AppLanguages.systemDefaultNativeName(systemLocale) }"))
        assertTrue(pickerSrc.contains("systemLocale = systemLocale"))

        val moreSrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt") +
            "\n" + readAppFile("src/main/kotlin/app/linkpoint/viewer/ui/SettingsScreen.kt")
        assertTrue(moreSrc.contains("LocalConfiguration.current"))
        assertTrue(moreSrc.contains("AppLocaleController.resolveSystemLocale("))
        assertTrue(moreSrc.contains("AppLanguages.systemDefaultNativeName(systemLocale)"))
        assertFalse(
            "Settings language panel must pass resolved OS locale to systemDefaultNativeName",
            moreSrc.contains("systemDefaultNativeName()"),
        )

        val controllerSrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/locale/AppLocaleController.kt")
        assertFalse(
            "AppLocaleController must not cache a stale startup locale",
            controllerSrc.contains("initialSystemLocale"),
        )
        assertTrue(controllerSrc.contains("resolveSystemLocale(context)"))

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

        val bubbleActivitySrc = readAppFile("src/main/kotlin/app/linkpoint/viewer/BubbleChatActivity.kt")
        assertTrue(
            "BubbleChatActivity must read active locale via AppLocaleController.readActiveTag when host is null",
            bubbleActivitySrc.contains("AppLocaleController.readActiveTag(this@BubbleChatActivity)"),
        )
    }

    @Test
    fun api33FirstLaunchMigratesStoredLocaleOnceAndMarksFlag() {
        val written = mutableListOf<String>()
        var migrated = false

        val resolved = AppLocaleController.readInitialTagInternal(
            sdkInt = 33,
            storedTag = "fr-FR",
            migratedToPlatform = migrated,
            readPlatformTag = { "" },
            writePlatformTag = { tag ->
                written += tag
                true
            },
            markMigrated = { migrated = true },
        )

        assertEquals("fr", resolved)
        assertEquals(listOf("fr"), written)
        assertTrue(migrated)
    }

    @Test
    fun api33MigrationDoesNotMarkCompleteWhenLocaleManagerUnavailableOrWriteFails() {
        var migratedAfterNull = false
        val writeCallsAfterNull = mutableListOf<String>()
        val resolvedNull = AppLocaleController.readInitialTagInternal(
            sdkInt = 33,
            storedTag = "ar-SA",
            migratedToPlatform = false,
            readPlatformTag = { null },
            writePlatformTag = { tag ->
                writeCallsAfterNull += tag
                true
            },
            markMigrated = { migratedAfterNull = true },
        )
        assertEquals("ar", resolvedNull)
        assertTrue(writeCallsAfterNull.isEmpty())
        assertFalse(migratedAfterNull)

        var migratedAfterWriteFailure = false
        val writeCallsAfterFailure = mutableListOf<String>()
        val resolvedWriteFailure = AppLocaleController.readInitialTagInternal(
            sdkInt = 33,
            storedTag = "ar",
            migratedToPlatform = false,
            readPlatformTag = { "" },
            writePlatformTag = { tag ->
                writeCallsAfterFailure += tag
                false
            },
            markMigrated = { migratedAfterWriteFailure = true },
        )
        assertEquals("ar", resolvedWriteFailure)
        assertEquals(listOf("ar"), writeCallsAfterFailure)
        assertFalse(migratedAfterWriteFailure)
    }

    @Test
    fun api33SystemResetAfterMigrationPreservesSystemDefaultWithoutWritingBack() {
        val written = mutableListOf<String>()
        var markCalls = 0

        val resolved = AppLocaleController.readInitialTagInternal(
            sdkInt = 33,
            storedTag = "ar",
            migratedToPlatform = true,
            readPlatformTag = { "" },
            writePlatformTag = { tag ->
                written += tag
                true
            },
            markMigrated = { markCalls++ },
        )

        assertEquals("", resolved)
        assertTrue(written.isEmpty())
        assertEquals(0, markCalls)
    }

    @Test
    fun api33PlatformLocaleOverridesStoredTagAndMarksMigrated() {
        val written = mutableListOf<String>()
        var migrated = false

        val resolved = AppLocaleController.readInitialTagInternal(
            sdkInt = 33,
            storedTag = "es",
            migratedToPlatform = migrated,
            readPlatformTag = { "ja" },
            writePlatformTag = { tag ->
                written += tag
                true
            },
            markMigrated = { migrated = true },
        )

        assertEquals("ja", resolved)
        assertTrue(written.isEmpty())
        assertTrue(migrated)

        val legacyWritten = mutableListOf<String>()
        var legacyMigrated = false
        val migratedLegacy = AppLocaleController.readInitialTagInternal(
            sdkInt = 33,
            storedTag = "es",
            migratedToPlatform = legacyMigrated,
            readPlatformTag = { "zh-Hans" },
            writePlatformTag = { tag ->
                legacyWritten += tag
                true
            },
            markMigrated = { legacyMigrated = true },
        )

        assertEquals("zh-CN", migratedLegacy)
        assertEquals(listOf("zh-CN"), legacyWritten)
        assertTrue(legacyMigrated)
    }

    @Test
    fun api33FreshInstallMarksMigratedSoLaterSystemResetStaysEmpty() {
        val written = mutableListOf<String>()
        var migrated = false

        val firstLaunch = AppLocaleController.readInitialTagInternal(
            sdkInt = 33,
            storedTag = "",
            migratedToPlatform = migrated,
            readPlatformTag = { "" },
            writePlatformTag = { tag ->
                written += tag
                true
            },
            markMigrated = { migrated = true },
        )
        assertEquals("", firstLaunch)
        assertTrue(written.isEmpty())
        assertTrue(migrated)

        val afterReset = AppLocaleController.readInitialTagInternal(
            sdkInt = 33,
            storedTag = "de",
            migratedToPlatform = migrated,
            readPlatformTag = { "" },
            writePlatformTag = { tag ->
                written += tag
                true
            },
            markMigrated = { migrated = true },
        )
        assertEquals("", afterReset)
        assertTrue(written.isEmpty())
    }

    @Test
    fun api32FallsBackToStoredTagWithoutTouchingPlatformLocaleManager() {
        var markCalls = 0
        val resolved = AppLocaleController.readInitialTagInternal(
            sdkInt = 32,
            storedTag = "zh-Hans",
            migratedToPlatform = false,
            readPlatformTag = { error("LocaleManager must not be queried below API 33") },
            writePlatformTag = { error("LocaleManager must not be written below API 33") },
            markMigrated = { markCalls++ },
        )

        assertEquals("zh-CN", resolved)
        assertEquals(0, markCalls)
    }

    @Test
    fun readActiveTagClearsStaleRtlAfterApi33SystemResetAndFallsBackOnApi32() {
        val resetTag = AppLocaleController.readActiveTagInternal(
            sdkInt = 33,
            readPlatformTag = { "" },
            readStoredTag = { "ar" },
        )
        assertEquals("", resetTag)
        assertFalse(AppLanguages.isRtl(resetTag, Locale.US))

        val platformRtlTag = AppLocaleController.readActiveTagInternal(
            sdkInt = 33,
            readPlatformTag = { "ar-SA" },
            readStoredTag = { "en" },
        )
        assertEquals("ar", platformRtlTag)
        assertTrue(AppLanguages.isRtl(platformRtlTag, Locale.US))

        val nullManagerFallback = AppLocaleController.readActiveTagInternal(
            sdkInt = 33,
            readPlatformTag = { null },
            readStoredTag = { "fr-FR" },
        )
        assertEquals("fr", nullManagerFallback)

        val api32Tag = AppLocaleController.readActiveTagInternal(
            sdkInt = 32,
            readPlatformTag = { error("LocaleManager must not be queried below API 33") },
            readStoredTag = { "ar" },
        )
        assertEquals("ar", api32Tag)
        assertTrue(AppLanguages.isRtl(api32Tag, Locale.US))
    }

    @Test
    fun resolveSystemLocaleUsesLocaleManagerOnApi33AndFallsBackToSystemResourcesAndDefault() {
        val api33PlatformLocale = AppLocaleController.resolveSystemLocaleInternal(
            sdkInt = 33,
            readPlatformSystemLocale = { Locale.US },
            readSystemResourcesLocale = { error("Resources.getSystem() must not be read when LocaleManager provides a system locale") },
            fallbackLocale = { Locale.JAPAN },
        )
        assertEquals(Locale.US, api33PlatformLocale)

        val api33UnavailableManagerFallback = AppLocaleController.resolveSystemLocaleInternal(
            sdkInt = 33,
            readPlatformSystemLocale = { null },
            readSystemResourcesLocale = { Locale.FRANCE },
            fallbackLocale = { Locale.JAPAN },
        )
        assertEquals(Locale.FRANCE, api33UnavailableManagerFallback)

        val api32SystemResources = AppLocaleController.resolveSystemLocaleInternal(
            sdkInt = 32,
            readPlatformSystemLocale = { error("LocaleManager must not be queried below API 33") },
            readSystemResourcesLocale = { Locale.GERMANY },
            fallbackLocale = { Locale.JAPAN },
        )
        assertEquals(Locale.GERMANY, api32SystemResources)

        val api26SystemResources = AppLocaleController.resolveSystemLocaleInternal(
            sdkInt = 26,
            readPlatformSystemLocale = { error("LocaleManager must not be queried below API 33") },
            readSystemResourcesLocale = { Locale.ITALY },
            fallbackLocale = { Locale.JAPAN },
        )
        assertEquals(Locale.ITALY, api26SystemResources)

        val api33EmptyFallback = AppLocaleController.resolveSystemLocaleInternal(
            sdkInt = 33,
            readPlatformSystemLocale = { null },
            readSystemResourcesLocale = { null },
            fallbackLocale = { Locale.UK },
        )
        assertEquals(Locale.UK, api33EmptyFallback)

        val api32EmptyFallback = AppLocaleController.resolveSystemLocaleInternal(
            sdkInt = 32,
            readPlatformSystemLocale = { error("LocaleManager must not be queried below API 33") },
            readSystemResourcesLocale = { null },
            fallbackLocale = { Locale.CANADA_FRENCH },
        )
        assertEquals(Locale.CANADA_FRENCH, api32EmptyFallback)
    }

    @Test
    fun languageRecoveryUsesLiveSystemLocaleWhenActiveAppLanguageDiffers() {
        val liveSystemLocale = AppLocaleController.resolveSystemLocaleInternal(
            sdkInt = 33,
            readPlatformSystemLocale = { Locale.US },
            readSystemResourcesLocale = { Locale.JAPAN },
            fallbackLocale = { Locale.JAPAN },
        )
        assertEquals("English", AppLanguages.systemDefaultNativeName(liveSystemLocale))
        val (includeSystemDefault, matches) = AppLanguages.filter(
            query = "English",
            systemDefaultLabel = "システムのデフォルト",
            systemLocale = liveSystemLocale,
        )
        assertTrue(includeSystemDefault)
        assertEquals(listOf("en"), matches.map { it.tag })
    }

    @Test
    fun migrationFlagPersistsInPrefsAndIsExcludedFromBackupRegistry() {
        val sp = InMemorySharedPreferences()
        val prefs = Prefs(sp)
        assertFalse(prefs.appLocaleMigratedToPlatform)

        prefs.appLocaleMigratedToPlatform = true
        assertTrue(Prefs(sp).appLocaleMigratedToPlatform)

        assertTrue(PrefsKeyRegistry.isExcludedKey(Prefs.KEY_APP_LOCALE_MIGRATED_TO_PLATFORM))
        assertNull(PrefsKeyRegistry.resolve(Prefs.KEY_APP_LOCALE_MIGRATED_TO_PLATFORM))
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
