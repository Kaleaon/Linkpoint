package app.linkpoint.viewer.locale

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class LocalePrefsBackupRobolectricTest {

    private lateinit var app: TestLinkpointApp
    private lateinit var localeManager: LocaleManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        localeManager = app.getSystemService(LocaleManager::class.java)
        app.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(Prefs.LOCALE_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun appLanguageTagPersistsInDedicatedLocalePrefsAndNeverInLinkpointPrefs() {
        val linkpointSp = app.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE)
        val localeSp = app.getSharedPreferences(Prefs.LOCALE_PREFS_NAME, Context.MODE_PRIVATE)

        val freshPrefs = Prefs(app)
        freshPrefs.appLanguageTag = "ja"

        assertEquals("ja", localeSp.getString(Prefs.KEY_APP_LANGUAGE_TAG, ""))
        assertFalse(
            "linkpoint.xml must not retain app_language_tag",
            linkpointSp.contains(Prefs.KEY_APP_LANGUAGE_TAG),
        )
        assertFalse(
            "linkpoint.xml must not retain legacy app_locale_tags",
            linkpointSp.contains(Prefs.KEY_APP_LOCALE_TAGS),
        )
        assertEquals("ja", Prefs.readAppLanguageTag(app))
        assertEquals("ja", freshPrefs.appLanguageTag)

        // Resetting to System default persists "" in locale_prefs without touching linkpoint.xml
        freshPrefs.appLanguageTag = ""
        assertTrue(localeSp.contains(Prefs.KEY_APP_LANGUAGE_TAG))
        assertEquals("", localeSp.getString(Prefs.KEY_APP_LANGUAGE_TAG, "missing"))
        assertFalse(linkpointSp.contains(Prefs.KEY_APP_LANGUAGE_TAG))
    }

    @Test
    fun firstReadMigratesExistingLocaleTagFromLinkpointToLocalePrefs() {
        val linkpointSp = app.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE)
        val localeSp = app.getSharedPreferences(Prefs.LOCALE_PREFS_NAME, Context.MODE_PRIVATE)

        // Case 1: canonical app_language_tag in linkpoint.xml migrated via Prefs.readAppLanguageTag
        linkpointSp.edit().clear().putString(Prefs.KEY_APP_LANGUAGE_TAG, "fr-FR").commit()
        localeSp.edit().clear().commit()

        assertEquals("fr", Prefs.readAppLanguageTag(app))
        assertEquals("fr", localeSp.getString(Prefs.KEY_APP_LANGUAGE_TAG, ""))
        assertFalse(linkpointSp.contains(Prefs.KEY_APP_LANGUAGE_TAG))

        // Case 2: legacy app_locale_tags in linkpoint.xml migrated via Prefs(app).appLanguageTag
        linkpointSp.edit().clear().putString(Prefs.KEY_APP_LOCALE_TAGS, "de-DE,en-US").commit()
        localeSp.edit().clear().commit()

        val migratedPrefs = Prefs(app)
        assertEquals("de", migratedPrefs.appLanguageTag)
        assertEquals("de", localeSp.getString(Prefs.KEY_APP_LANGUAGE_TAG, ""))
        assertFalse(linkpointSp.contains(Prefs.KEY_APP_LOCALE_TAGS))
    }

    @Test
    fun restoredLocalePrefsWithEmptyLinkpointMigratesTagToLocaleManagerOnFirstLaunch() {
        val linkpointSp = app.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE)
        val localeSp = app.getSharedPreferences(Prefs.LOCALE_PREFS_NAME, Context.MODE_PRIVATE)

        // Simulate Android Auto Backup / Device Transfer restore:
        // only locale_prefs.xml is restored; linkpoint.xml and LocaleManager are empty.
        linkpointSp.edit().clear().commit()
        localeSp.edit().clear().putString(Prefs.KEY_APP_LANGUAGE_TAG, "es").commit()
        localeManager.applicationLocales = LocaleList.getEmptyLocaleList()

        val restoredPrefs = Prefs(app)
        val initialTag = AppLocaleController.readInitialTag(app, restoredPrefs)

        assertEquals("es", initialTag)
        assertEquals("es", localeManager.applicationLocales.toLanguageTags())
        assertEquals("es", localeSp.getString(Prefs.KEY_APP_LANGUAGE_TAG, ""))
        assertTrue(restoredPrefs.appLocaleMigratedToPlatform)
        assertFalse(linkpointSp.contains(Prefs.KEY_APP_LANGUAGE_TAG))
    }
}
