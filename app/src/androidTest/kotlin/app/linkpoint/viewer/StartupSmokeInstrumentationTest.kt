package app.linkpoint.viewer

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import androidx.work.WorkManager
import app.linkpoint.viewer.chat.MlKitChatTranslationEngine
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Runtime smoke tests covering critical startup and reflection paths:
 * - [LinkpointApp] process startup and [ViewerHost] / [AutoBugReporter] initialization
 * - [MainActivity] launch and Compose login screen rendering
 * - WorkManager initialization (Room's reflectively instantiated `WorkDatabase_Impl`, issue #577)
 * - ML Kit [LanguageIdentification], [Translation], and [RemoteModelManager] client setup
 *   (registrar reflection, release 2.0.484)
 */
@RunWith(AndroidJUnit4::class)
class StartupSmokeInstrumentationTest {

    @get:Rule
    val grantNotificationPermissionRule: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            GrantPermissionRule.grant()
        }

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun linkpointAppProcessStartupInitializesCoreComponents() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue("Expected LinkpointApp application instance", context is LinkpointApp)
        val app = context as LinkpointApp
        assertNotNull("Expected AutoBugReporter to be initialized", app.bugReporter)
        assertNotNull("Expected ViewerHost to be initialized", app.host)
    }

    @Test
    fun mainActivityLaunchesToResumedAndRendersLoginScreen() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("login_grid_selector").assertExists()
            val _ = composeRule.onNodeWithTag("login_name_input").assertExists()
        }
    }

    @Test
    fun workManagerInitializesAndQueriesWorkDatabaseWithoutReflectiveStripCrash() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val workManager = WorkManager.getInstance(context)
        assertNotNull("Expected WorkManager instance", workManager)

        // Executing a read query forces Room to instantiate WorkDatabase_Impl and open SQLite.
        val workInfos = workManager
            .getWorkInfosByTag("linkpoint-startup-smoke")
            .get(10, TimeUnit.SECONDS)
        assertNotNull("Expected WorkManager query result list", workInfos)
    }

    @Test
    fun mlKitLanguageIdentificationAndTranslationClientsInitializeCleanly() {
        val languageIdentifier = LanguageIdentification.getClient(
            LanguageIdentificationOptions.Builder()
                .setConfidenceThreshold(0.5f)
                .build(),
        )
        try {
            assertNotNull("Expected ML Kit LanguageIdentifier client", languageIdentifier)
        } finally {
            languageIdentifier.close()
        }

        val translator = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.SPANISH)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build(),
        )
        try {
            assertNotNull("Expected ML Kit Translator client", translator)
        } finally {
            translator.close()
        }

        val remoteModelManager = RemoteModelManager.getInstance()
        assertNotNull("Expected ML Kit RemoteModelManager instance", remoteModelManager)

        val engine = MlKitChatTranslationEngine()
        engine.close()
    }
}
