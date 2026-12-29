package app.linkpoint.viewer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BackupRestoreResetAutoBackupToggleRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun backupSectionRendersAutoBackupOptOutToggleAndPreservesManualButtons() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setAutoBackupSettingsEnabled(true)

        composeRule.setContent {
            MaterialTheme {
                BackupRestoreResetSection(
                    host = app.host,
                    accentColor = MaterialTheme.colorScheme.primary,
                )
            }
        }

        val toggle = composeRule.onNodeWithTag("settings_backup_auto_backup_toggle")
        val _ = toggle.assertIsDisplayed()
        val _ = toggle.assertIsOn()

        // Manual SAF export, restore, and reset buttons remain available.
        val _ = composeRule.onNodeWithTag("settings_backup_export_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("settings_backup_restore_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("settings_backup_reset_button").assertIsDisplayed()

        // Opting out updates both ViewerHost state and persisted Prefs without disabling manual export.
        val _ = toggle.performClick()
        composeRule.waitForIdle()
        val _ = toggle.assertIsOff()
        assertFalse(app.host.autoBackupSettingsEnabled.value)
        assertFalse(app.host.prefs.autoBackupSettingsEnabled)
        val _ = composeRule.onNodeWithTag("settings_backup_export_button").assertIsDisplayed()

        // Opting back in re-enables automatic settings backup.
        val _ = toggle.performClick()
        composeRule.waitForIdle()
        val _ = toggle.assertIsOn()
        assertTrue(app.host.autoBackupSettingsEnabled.value)
        assertTrue(app.host.prefs.autoBackupSettingsEnabled)
    }
}
