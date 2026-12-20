package app.linkpoint.viewer.data

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import app.linkpoint.viewer.AppVersion
import app.linkpoint.viewer.NotificationChannelSoundReconciler
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * Custom [BackupAgent] for Android Auto Backup and Device-to-Device Transfer.
 *
 * Security invariant: `linkpoint.xml` is never backed up directly because [SecretStore] stores
 * Android Keystore-encrypted blobs in that file. Instead, [onFullBackup] exports only keys
 * allowlisted by [PrefsKeyRegistry] via [SettingsBackupCodec.encode] into a temporary staged JSON
 * file ([STAGED_BACKUP_FILE_NAME]) under private storage and deletes it immediately after backup.
 *
 * [onRestoreFinished] fail-closed validates the restored JSON via [SettingsBackupCodec.decode],
 * hydrates [Prefs] across allowlisted categories while preserving `locale_prefs.xml`, and deletes
 * the staged file even when decoding fails.
 */
open class LinkpointBackupAgent : BackupAgent() {

    override fun onBackup(
        oldState: ParcelFileDescriptor?,
        data: BackupDataOutput?,
        newState: ParcelFileDescriptor?,
    ) {
        // Full backup (onFullBackup) is used exclusively; key-value backup is not used.
    }

    override fun onRestore(
        data: BackupDataInput?,
        appVersionCode: Int,
        newState: ParcelFileDescriptor?,
    ) {
        // Full restore (onRestoreFinished) is used exclusively; key-value restore is not used.
    }

    @Throws(IOException::class)
    override fun onFullBackup(data: FullBackupDataOutput) {
        val stagedFile = stagedBackupFile(this)
        deleteStagedFileQuietly(stagedFile)
        try {
            val prefs = Prefs(this)
            if (prefs.autoBackupSettingsEnabled) {
                val document = prefs.exportSettingsBackup(
                    appVersion = AppVersion.read(this).versionName,
                    categories = SettingsCategory.entries.toSet(),
                )
                val encodedBytes = SettingsBackupCodec.encode(document).toByteArray(Charsets.UTF_8)
                if (encodedBytes.size.toLong() <= MAX_BACKUP_BYTES) {
                    stagedFile.parentFile?.let { parent ->
                        if (!parent.exists()) {
                            val _ = parent.mkdirs()
                        }
                    }
                    stagedFile.writeBytes(encodedBytes)
                } else {
                    Log.w(
                        TAG,
                        "Skipping staged Auto Backup settings payload: ${encodedBytes.size} bytes exceeds limit $MAX_BACKUP_BYTES",
                    )
                }
            }
            performSuperFullBackup(data)
        } finally {
            deleteStagedFileQuietly(stagedFile)
        }
    }

    override fun onRestoreFinished() {
        super.onRestoreFinished()
        val stagedFile = stagedBackupFile(this)
        if (!stagedFile.isFile) return
        try {
            val rawBytes = readBoundedFileBytes(stagedFile, MAX_BACKUP_BYTES)
            if (rawBytes == null) {
                Log.w(TAG, "Ignoring restored Auto Backup settings: file exceeds $MAX_BACKUP_BYTES bytes")
                return
            }
            val rawJson = rawBytes.toString(Charsets.UTF_8)
            when (val parsed = SettingsBackupCodec.decode(rawJson)) {
                is SettingsBackupParseResult.Failure -> {
                    Log.w(
                        TAG,
                        "Ignoring invalid restored Auto Backup settings (${parsed.error}): ${parsed.detail}",
                    )
                }

                is SettingsBackupParseResult.Success -> {
                    val prefs = Prefs(this)
                    val documentToApply = stripLocaleKeysIfLocalePrefsRestored(prefs, parsed.document)
                    val _ = prefs.importSettingsBackup(
                        document = documentToApply,
                        selectedCategories = SettingsCategory.entries.toSet(),
                        commit = true,
                    )
                    reconcileNotificationChannelSoundsSafe(prefs)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to hydrate restored Auto Backup settings; failing closed", e)
        } finally {
            deleteStagedFileQuietly(stagedFile)
        }
    }

    private fun reconcileNotificationChannelSoundsSafe(prefs: Prefs) {
        try {
            reconcileRestoredNotificationChannels(prefs)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to reconcile notification channel sounds during Auto Backup restore", e)
        }
    }

    /** Seam allowing unit/Robolectric tests to observe or fault-inject restore-time reconciliation. */
    internal open fun reconcileRestoredNotificationChannels(prefs: Prefs) {
        val _ = NotificationChannelSoundReconciler.reconcileAll(
            context = this,
            prefs = prefs,
        )
    }

    /** Seam allowing unit/Robolectric tests to observe the staged file during [onFullBackup]. */
    @Throws(IOException::class)
    internal open fun performSuperFullBackup(data: FullBackupDataOutput) {
        super.onFullBackup(data)
    }

    private fun stripLocaleKeysIfLocalePrefsRestored(
        prefs: Prefs,
        document: SettingsBackupDocument,
    ): SettingsBackupDocument {
        if (prefs.localeSp === prefs.sp || !prefs.localeSp.contains(Prefs.KEY_APP_LANGUAGE_TAG)) {
            return document
        }
        val appearance = document.categories[SettingsCategory.APPEARANCE_UI] ?: return document
        if (Prefs.KEY_APP_LANGUAGE_TAG !in appearance && Prefs.KEY_APP_LOCALE_TAGS !in appearance) {
            return document
        }
        val filteredAppearance = appearance.filterKeys { key ->
            key != Prefs.KEY_APP_LANGUAGE_TAG && key != Prefs.KEY_APP_LOCALE_TAGS
        }
        val updatedCategories = LinkedHashMap(document.categories)
        updatedCategories[SettingsCategory.APPEARANCE_UI] = filteredAppearance
        return document.copy(categories = updatedCategories)
    }

    private fun readBoundedFileBytes(file: File, maxBytes: Long): ByteArray? {
        if (file.length() > maxBytes) return null
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) return null
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    private fun deleteStagedFileQuietly(file: File) {
        if (file.exists()) {
            val _ = runCatching { file.delete() }
        }
    }

    companion object {
        private const val TAG = "LinkpointBackupAgent"

        /** Dedicated staged JSON filename under [Context.getFilesDir] (`domain="file"`). */
        const val STAGED_BACKUP_FILE_NAME: String = "auto_backup_settings.json"

        /** Maximum accepted staged backup size (2 MiB, matching SAF restore). */
        const val MAX_BACKUP_BYTES: Long = SettingsBackupCodec.MAX_BACKUP_FILE_BYTES

        fun stagedBackupFile(context: Context): File = File(context.filesDir, STAGED_BACKUP_FILE_NAME)
    }
}
