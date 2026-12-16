package app.linkpoint.viewer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BackupRestoreResetUiContractTest {
    private fun resolveAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun settingsScreenMountsBackupRestoreResetPanelAndUsesRequiredControlsAndTags() {
        val moreScreensSrc = resolveAppSource("app/linkpoint/viewer/ui/SettingsScreen.kt")
        assertTrue(
            "SettingsScreen must mount BackupRestoreResetSection",
            moreScreensSrc.contains("BackupRestoreResetSection("),
        )

        val sectionSrc = resolveAppSource("app/linkpoint/viewer/ui/BackupRestoreResetSection.kt")
        val requiredTokens = listOf(
            "ActivityResultContracts.CreateDocument(",
            "ActivityResultContracts.OpenDocument()",
            "SafDocumentReader.readDocument(",
            "ThemedToolPanel(",
            "ThemedButton(",
            "ThemedCheckboxRow(",
            "ConfirmDestructiveDialog(",
            "showUndoSnackbar(",
            "settings_backup_restore_reset_panel",
            "settings_backup_export_button",
            "settings_backup_restore_button",
            "settings_backup_reset_button",
            "settings_backup_restore_preview_sheet",
            "settings_backup_restore_confirm_button",
            "settings_backup_reset_sheet",
            "settings_backup_reset_confirm_dialog",
        )
        for (token in requiredTokens) {
            assertTrue(
                "BackupRestoreResetSection.kt must contain '$token'",
                sectionSrc.contains(token),
            )
        }
        val unboundedReadToken = "read" + "Text()"
        assertFalse(
            "BackupRestoreResetSection.kt must not call unbounded stream $unboundedReadToken",
            unboundedReadToken in sectionSrc,
        )
    }

    @Test
    fun viewerHostImplementsReloadPreferencesFromStoreAcrossAllLiveSubsystems() {
        val hostSrc = resolveAppSource("app/linkpoint/viewer/ViewerHost.kt") +
            "\n" + resolveAppSource("app/linkpoint/viewer/ViewerHostSettingsBackupController.kt")
        assertTrue(
            "ViewerHost must define reloadPreferencesFromStore()",
            hostSrc.contains("fun reloadPreferencesFromStore()"),
        )
        val requiredResyncCalls = listOf(
            "worldInput.updateConfig(",
            "session.setDisplayNameFormat(prefs.displayNameFormat)",
            "caches.setTotalLimitMb(",
            "caches.setDiskSpacePolicy(",
            "caches.setBucketEnabled(",
            "bugReporter.reloadPreferences()",
            "layoutPackController.reloadFromStore(",
            "mcpPolicy.reloadPersistedPermissions(",
            "assetBlacklistStore.loadPermanent(",
            "audioSettings.value = AudioSettings.load(prefs)",
            "fun exportSettingsBackupJson(",
            "fun importSettingsBackup(",
            "fun resetSettingsCategories(",
            "fun restoreSettingsRollback(",
        )
        for (token in requiredResyncCalls) {
            assertTrue(
                "ViewerHost.kt reload/backup wiring must contain '$token'",
                hostSrc.contains(token),
            )
        }
    }
}
