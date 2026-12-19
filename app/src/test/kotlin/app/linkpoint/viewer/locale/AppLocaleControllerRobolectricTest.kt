package app.linkpoint.viewer.locale

import android.Manifest
import android.app.LocaleManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.BubbleChatActivity
import app.linkpoint.viewer.LocaleRefreshCoordinator
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupParseResult
import app.linkpoint.viewer.data.SettingsCategory
import app.linkpoint.viewer.update.AndroidUpdateNotificationPoster
import app.linkpoint.viewer.update.ReleaseInfo
import app.linkpoint.viewer.update.UpdateNotifications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class AppLocaleControllerRobolectricTest {

    private lateinit var app: TestLinkpointApp
    private lateinit var prefs: Prefs
    private lateinit var localeManager: LocaleManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        prefs = Prefs(app)
        localeManager = app.getSystemService(LocaleManager::class.java)
        LocaleRefreshCoordinator.refreshObserverForTest = null
        AppLocaleController.clearPendingConfigRefreshForTest()
        UpdateNotifications.activeRelease = null
    }

    @After
    fun tearDown() {
        LocaleRefreshCoordinator.refreshObserverForTest = null
        AppLocaleController.clearPendingConfigRefreshForTest()
        UpdateNotifications.activeRelease = null
    }

    @Test
    fun pureReconciliationCoversFirstRunMigrationAndPostMigrationAuthority() {
        val migrateStored = AppLocaleController.reconcileStartupTagInternal(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            alreadyMigrated = false,
            platformTag = "",
            storedTag = "ja-JP",
        )
        assertEquals("ja", migrateStored.effectiveTag)
        assertTrue(migrateStored.shouldWritePlatformLocale)
        assertTrue(migrateStored.markMigrated)

        val revertToSystemAfterMigration = AppLocaleController.reconcileStartupTagInternal(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            alreadyMigrated = true,
            platformTag = "",
            storedTag = "ja",
        )
        assertEquals("", revertToSystemAfterMigration.effectiveTag)
        assertFalse(revertToSystemAfterMigration.shouldWritePlatformLocale)
        assertFalse(revertToSystemAfterMigration.markMigrated)

        val platformOverridesStaleAfterMigration = AppLocaleController.reconcileStartupTagInternal(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            alreadyMigrated = true,
            platformTag = "fr-FR",
            storedTag = "ja",
        )
        assertEquals("fr", platformOverridesStaleAfterMigration.effectiveTag)
        assertFalse(platformOverridesStaleAfterMigration.shouldWritePlatformLocale)
    }

    @Test
    fun api33FirstRunMigratesStoredTagAndSetsSentinelThenPostMigrationEmptyClearsPrefs() {
        // Simulate first run on API 33+ with legacy stored tag and sentinel = false
        localeManager.applicationLocales = LocaleList.getEmptyLocaleList()
        prefs.appLocaleMigratedToPlatform = false
        prefs.appLanguageTag = "ja"

        val firstStartupTag = AppLocaleController.readInitialTag(app, prefs)
        assertEquals("ja", firstStartupTag)
        assertTrue(prefs.appLocaleMigratedToPlatform)
        assertEquals("ja", localeManager.applicationLocales.toLanguageTags())
        assertEquals("ja", prefs.appLanguageTag)

        // Now user reverts to System default in Android OS App Languages (empty LocaleManager)
        localeManager.applicationLocales = LocaleList.getEmptyLocaleList()
        // Even if stale preference still says "ja", post-migration LocaleManager is authoritative
        prefs.appLanguageTag = "ja"

        val secondStartupTag = AppLocaleController.readInitialTag(app, prefs)
        assertEquals("", secondStartupTag)
        assertEquals("", prefs.appLanguageTag)
        assertTrue(
            "Empty LocaleManager after migration must not be overwritten with stale Prefs",
            localeManager.applicationLocales.isEmpty,
        )
    }

    @Test
    fun api33NonEmptyLocaleManagerOnStartupAndConfigChangedSyncsPrefsAndHost() {
        prefs.appLocaleMigratedToPlatform = true
        prefs.appLanguageTag = ""
        localeManager.applicationLocales = LocaleList.forLanguageTags("de")

        val startupTag = AppLocaleController.readInitialTag(app, prefs)
        assertEquals("de", startupTag)
        assertEquals("de", prefs.appLanguageTag)

        // Simulate user changing OS App Language to French while app is running
        localeManager.applicationLocales = LocaleList.forLanguageTags("fr")
        val frConfig = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("fr"))
        }
        app.onConfigurationChanged(frConfig)

        assertEquals("fr", prefs.appLanguageTag)
        assertEquals("fr", app.host.appLanguageTag.value)
    }

    @Test
    fun api33LanguageSwitchDefersRefreshUntilOnConfigurationChangedAndRefreshesWithNewLocale() {
        // Start in English
        localeManager.applicationLocales = LocaleList.forLanguageTags("en")
        val enConfig = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("en"))
        }
        app.onConfigurationChanged(enConfig)

        // Post an active update-ready notification in English before switching language
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val release = ReleaseInfo(
            tag = "v2.0.0.400",
            name = "Linkpoint 2.0.0.400",
            run = 400,
            apk = null,
        )
        AndroidUpdateNotificationPoster(app).postReadyToInstall(release)

        val observedRefreshLocales = mutableListOf<String>()
        LocaleRefreshCoordinator.refreshObserverForTest = { ctx ->
            observedRefreshLocales += ctx.resources.configuration.locales.toLanguageTags()
        }

        // Switch from English to Japanese: config will change, so refresh must be deferred
        app.host.setAppLanguage("ja")
        assertEquals("ja", app.host.appLanguageTag.value)
        assertEquals("ja", prefs.appLanguageTag)
        assertEquals("ja", localeManager.applicationLocales.toLanguageTags())
        assertTrue(
            "Refresh must be deferred on API 33+ until onConfigurationChanged delivers the new locale",
            observedRefreshLocales.isEmpty(),
        )

        // Now Android delivers onConfigurationChanged with the new Japanese locale
        val jaConfig = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("ja"))
        }
        app.onConfigurationChanged(jaConfig)

        assertEquals(1, observedRefreshLocales.size)
        assertTrue(
            "Expected refresh context to carry Japanese locale, got ${observedRefreshLocales.single()}",
            observedRefreshLocales.single().startsWith("ja"),
        )

        // Verify notification channels were re-registered with Japanese strings rather than English
        val nm = app.getSystemService(NotificationManager::class.java)
        val jaContext = app.createConfigurationContext(jaConfig)
        val serviceChannel = nm.getNotificationChannel("connection")
        assertNotNull(serviceChannel)
        val expectedJaChannelName = jaContext.getString(R.string.service_channel)
        assertEquals(expectedJaChannelName, serviceChannel.name.toString())

        val expectedUpdatesChannelId = UpdateNotifications.channelId(prefs.appUpdatesChannelRevision)
        val updatesChannel = nm.getNotificationChannel(expectedUpdatesChannelId)
        assertNotNull(updatesChannel)
        assertEquals(
            jaContext.getString(R.string.notif_channel_app_updates_name),
            updatesChannel.name.toString(),
        )
        assertEquals(
            jaContext.getString(R.string.notif_channel_app_updates_desc),
            updatesChannel.description,
        )

        // Verify active ReadyToInstall notification was re-posted in Japanese with FLAG_ONLY_ALERT_ONCE
        val refreshedUpdateNotification = shadowOf(nm).getNotification(UpdateNotifications.NOTIFICATION_ID)
        assertNotNull(refreshedUpdateNotification)
        assertEquals(expectedUpdatesChannelId, refreshedUpdateNotification.channelId)
        assertEquals(
            jaContext.getString(R.string.shell_update_ready_title),
            refreshedUpdateNotification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        assertEquals(
            jaContext.getString(R.string.shell_update_notification_body, release.tag),
            refreshedUpdateNotification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        assertTrue(
            "Expected refreshed update notification to set FLAG_ONLY_ALERT_ONCE",
            (refreshedUpdateNotification.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0,
        )
    }

    @Test
    fun updateNotificationRefreshSkipsDismissedNotificationAndClearsTrackedRelease() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val release = ReleaseInfo(
            tag = "v2.0.0.401",
            name = "Linkpoint 2.0.0.401",
            run = 401,
            apk = null,
        )
        AndroidUpdateNotificationPoster(app).postReadyToInstall(release)
        assertEquals(release, UpdateNotifications.activeRelease)

        // Simulate user dismissing the notification from the shade
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.cancel(UpdateNotifications.NOTIFICATION_ID)

        val jaConfig = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("ja"))
        }
        val jaContext = app.createConfigurationContext(jaConfig)
        UpdateNotifications.refreshActiveNotification(jaContext)

        assertNull(
            "Dismissed update notification must not be re-posted on locale refresh",
            shadowOf(nm).getNotification(UpdateNotifications.NOTIFICATION_ID),
        )
        assertNull(
            "Tracked activeRelease should be cleared once notification is dismissed",
            UpdateNotifications.activeRelease,
        )
    }

    @Test
    fun api33LanguageSwitchWithoutConfigChangeRefreshesImmediatelyWithTargetLocaleContext() {
        // Start with English configuration
        val enConfig = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("en"))
        }
        app.onConfigurationChanged(enConfig)

        val observedRefreshLocales = mutableListOf<String>()
        LocaleRefreshCoordinator.refreshObserverForTest = { ctx ->
            observedRefreshLocales += ctx.resources.configuration.locales.toLanguageTags()
        }

        // Switching to "en" when config is already "en" won't fire onConfigurationChanged
        app.host.setAppLanguage("en")
        assertEquals(1, observedRefreshLocales.size)
        assertTrue(observedRefreshLocales.single().startsWith("en"))
    }

    @Test
    fun settingsImportResetAndRollbackUpdateHostLocaleManagerAndRefreshSurfaces() {
        val observedRefreshes = mutableListOf<String>()
        LocaleRefreshCoordinator.refreshObserverForTest = { ctx ->
            observedRefreshes += ctx.resources.configuration.locales.toLanguageTags()
        }

        // Start in English
        localeManager.applicationLocales = LocaleList.forLanguageTags("en")
        val enConfig = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("en"))
        }
        app.onConfigurationChanged(enConfig)
        observedRefreshes.clear()

        // 1. Import backup containing Japanese language
        val backupJson = """
            {
              "schemaVersion": 1,
              "exportedAtUtc": "2026-12-14T00:00:00Z",
              "appVersion": "2.5.0",
              "categories": {
                "appearance_ui": {
                  "app_language_tag": { "type": "string", "value": "ja" }
                }
              }
            }
        """.trimIndent()
        val parsed = SettingsBackupCodec.decode(backupJson) as SettingsBackupParseResult.Success
        val importResult = app.host.importSettingsBackup(parsed.document, setOf(SettingsCategory.APPEARANCE_UI))

        assertEquals("ja", app.host.appLanguageTag.value)
        assertEquals("ja", localeManager.applicationLocales.toLanguageTags())
        val jaConfig = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("ja"))
        }
        app.onConfigurationChanged(jaConfig)
        assertEquals(1, observedRefreshes.size)
        assertTrue(observedRefreshes.last().startsWith("ja"))

        // 2. Reset Appearance category -> reverts to System default ("")
        val resetRollback = app.host.resetSettingsCategories(setOf(SettingsCategory.APPEARANCE_UI))
        assertEquals("", app.host.appLanguageTag.value)
        assertTrue(localeManager.applicationLocales.isEmpty)
        app.onConfigurationChanged(enConfig)
        assertTrue(observedRefreshes.size >= 2)

        // 3. Undo reset -> restores Japanese ("ja")
        app.host.restoreSettingsRollback(resetRollback)
        assertEquals("ja", app.host.appLanguageTag.value)
        assertEquals("ja", localeManager.applicationLocales.toLanguageTags())
        app.onConfigurationChanged(jaConfig)
        assertTrue(observedRefreshes.size >= 3)
        assertTrue(observedRefreshes.last().startsWith("ja"))

        // 4. Undo import -> reverts to prior state ("en")
        app.host.restoreSettingsRollback(importResult.rollbackSnapshot)
        assertEquals("en", app.host.appLanguageTag.value)
        assertEquals("en", localeManager.applicationLocales.toLanguageTags())
    }

    @Test
    fun localizedContextProviderSetAppLocaleWritesCanonicalKeyAndSyncsHost() {
        val sp = app.getSharedPreferences("linkpoint", Context.MODE_PRIVATE)
        sp.edit().putString(Prefs.KEY_APP_LOCALE_TAGS, "de").commit()

        LocalizedContextProvider.setAppLocale(app, "es-MX")

        assertEquals("es", prefs.appLanguageTag)
        assertEquals("es", app.host.appLanguageTag.value)
        assertFalse(
            "Legacy app_locale_tags key must not be retained after write",
            sp.contains(Prefs.KEY_APP_LOCALE_TAGS),
        )
    }

    @Test
    fun localizedContextWrappingProducesTargetLocaleAndActivitiesUseUnifiedController() {
        val wrapped = AppLocaleController.createLocalizedContext(app, "fr")
        assertEquals("fr", wrapped.resources.configuration.locales[0].language)

        // Verify MainActivity (FragmentActivity) and BubbleChatActivity (ComponentActivity) both launch cleanly
        // and route attachBaseContext through AppLocaleController.wrapContext.
        val mainController = Robolectric.buildActivity(MainActivity::class.java).create()
        assertNotNull(mainController.get())

        val bubbleController = Robolectric.buildActivity(BubbleChatActivity::class.java).create()
        assertNotNull(bubbleController.get())

        val candidates = listOf(
            java.io.File("src/main/kotlin/app/linkpoint/viewer/BubbleChatActivity.kt"),
            java.io.File("app/src/main/kotlin/app/linkpoint/viewer/BubbleChatActivity.kt"),
        )
        val bubbleSrc = candidates.first { it.isFile }.readText()
        assertTrue(bubbleSrc.contains("class BubbleChatActivity : ComponentActivity()"))
        assertTrue(bubbleSrc.contains("override fun attachBaseContext"))
        assertTrue(bubbleSrc.contains("AppLocaleController.wrapContext"))
    }
}
