package app.linkpoint.viewer.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.AccountKey
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.update.UpdateNotifications
import app.linkpoint.viewer.voice.VoiceCallNotifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class LinkpointBackupAgentRobolectricTest {

    private lateinit var app: TestLinkpointApp

    private class TestableBackupAgent(
        base: Context,
        private val onReconcileOverride: ((Prefs) -> Unit)? = null,
        private val onSuperFullBackup: (FullBackupDataOutput) -> Unit = {},
    ) : LinkpointBackupAgent() {
        init {
            attachBaseContext(base)
        }

        @Throws(IOException::class)
        override fun performSuperFullBackup(data: FullBackupDataOutput) {
            onSuperFullBackup(data)
        }

        override fun reconcileRestoredNotificationChannels(prefs: Prefs) {
            if (onReconcileOverride != null) {
                onReconcileOverride.invoke(prefs)
            } else {
                super.reconcileRestoredNotificationChannels(prefs)
            }
        }
    }

    private fun newFullBackupDataOutput(): FullBackupDataOutput = ReflectionHelpers.callConstructor(
        FullBackupDataOutput::class.java,
        ReflectionHelpers.ClassParameter.from(Long::class.javaPrimitiveType, 1024L * 1024L),
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val _ = app.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        val _ = app.getSharedPreferences(Prefs.LOCALE_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        val staged = LinkpointBackupAgent.stagedBackupFile(app)
        if (staged.exists()) {
            val _ = staged.delete()
        }
    }

    private fun seedAllSixCategoriesAndSecrets(prefs: Prefs) {
        // 1. APPEARANCE_UI
        prefs.paletteKey = "synthwave"
        prefs.customThemeJson = """{"version":1,"name":"Neon Grid"}"""
        prefs.layoutKey = "deck"
        prefs.largeTypeEnabled = true
        prefs.appLanguageTag = "ja"

        // 2. GRAPHICS_PHOTOTOOLS
        prefs.drawDistanceMeters = 192f
        prefs.shadowDetail = 2
        prefs.sp.edit()
            .putString("phototools_saved_look_presets_json", """[{"name":"Golden Hour"}]""")
            .putString("camera_rails_v1", """[{"id":"rail-1"}]""")
            .apply()

        // 3. CONTROLS_AUDIO
        prefs.masterVolume = 0.65f
        prefs.hapticFeedbackEnabled = false
        prefs.sp.edit().putFloat("hud_global_scale", 1.15f).apply()

        // 4. GRIDS_NAVIGATION
        prefs.gridKey = "osgrid"
        prefs.autoReconnect = true
        prefs.sp.edit().putString("custom_grids", """[{"key":"mygrid","name":"MyGrid"}]""").apply()

        // 5. SOCIAL_AO
        prefs.awayMessage = "Be right back"
        prefs.chatLogsEnabled = true
        prefs.sp.edit().putString(Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES, """[{"id":"r1"}]""").apply()

        // 6. ADVANCED_STORAGE
        prefs.cacheTotalLimitMb = 1024
        prefs.developerModeEnabled = true
        prefs.autoBackupSettingsEnabled = true

        // Excluded secrets, device identifiers, ToS flags, GPU caches, crash markers, mute caches
        val pwdKey = AccountKey.passwordStorageKey("agni", "Jane Resident")
        val mfaKey = AccountKey.mfaStorageKey("agni", "Jane Resident")
        val _ = prefs.sp.edit()
            .putString(pwdKey, "SECRET_KEYSTORE_PASSWORD_BLOB")
            .putString(mfaKey, "SECRET_KEYSTORE_MFA_BLOB")
            .putString("local_grid_access_code", "SECRET_LOCAL_GRID_CODE")
            .putString("mcp_bearer_token", "SECRET_MCP_BEARER")
            .putString("mcp_relay_token", "SECRET_MCP_RELAY")
            .putString("device", "device-uuid-must-not-export")
            .putBoolean("tos_accepted_agni", true)
            .putString(Prefs.KEY_CACHED_GPU_RENDERER, "Adreno 740")
            .putString(Prefs.KEY_CACHED_GPU_RENDERER_FINGERPRINT, "fp-12345")
            .putBoolean(Prefs.KEY_RENDER_ATTEMPT_MARKER, true)
            .putString("bug_unacknowledged_crash_id", "crash-999")
            .putLong("bug_last_exit_ts", 1730000000000L)
            .putString("mute_raw_agni_agent", "raw-mute-cache")
            .putInt("last_mute_crc", 42)
            .commit()
    }

    @Test
    fun onFullBackupStagesValidJsonWithAllSixCategoriesZeroSecretsAndDeletesAfterward() {
        val prefs = Prefs(app)
        seedAllSixCategoriesAndSecrets(prefs)

        var capturedJson: String? = null
        val agent = TestableBackupAgent(app) {
            val staged = LinkpointBackupAgent.stagedBackupFile(app)
            assertTrue("Staged backup file must exist during super.onFullBackup", staged.isFile)
            capturedJson = staged.readBytes().toString(Charsets.UTF_8)
        }

        agent.onFullBackup(newFullBackupDataOutput())

        assertFalse(
            "Staged backup file must be deleted after onFullBackup completes",
            LinkpointBackupAgent.stagedBackupFile(app).exists(),
        )
        val json = capturedJson
        assertNotNull("Expected staged JSON to be written during onFullBackup", json)

        // Verify zero secret / excluded values or keys appear in the serialized JSON.
        val forbiddenTokens = listOf(
            "SECRET_KEYSTORE_PASSWORD_BLOB",
            "SECRET_KEYSTORE_MFA_BLOB",
            "SECRET_LOCAL_GRID_CODE",
            "SECRET_MCP_BEARER",
            "SECRET_MCP_RELAY",
            "device-uuid-must-not-export",
            "tos_accepted_agni",
            Prefs.KEY_CACHED_GPU_RENDERER,
            Prefs.KEY_CACHED_GPU_RENDERER_FINGERPRINT,
            Prefs.KEY_RENDER_ATTEMPT_MARKER,
            "bug_unacknowledged_crash_id",
            "bug_last_exit_ts",
            "mute_raw_agni_agent",
            "last_mute_crc",
        )
        for (token in forbiddenTokens) {
            assertFalse("Staged backup JSON must not contain '$token'", json!!.contains(token))
        }
        for (excludedKey in PrefsKeyRegistry.EXCLUDED_EXACT_KEYS) {
            assertFalse("Staged backup JSON must not contain excluded key '$excludedKey'", json!!.contains("\"$excludedKey\""))
        }

        val parsed = SettingsBackupCodec.decode(json!!)
        assertTrue("Staged JSON must decode cleanly via SettingsBackupCodec", parsed is SettingsBackupParseResult.Success)
        val doc = (parsed as SettingsBackupParseResult.Success).document
        assertEquals(SettingsCategory.entries.toSet(), doc.nonEmptyCategories())
    }

    @Test
    fun onFullBackupDeletesStagedFileEvenWhenSuperThrows() {
        val prefs = Prefs(app)
        prefs.paletteKey = "synthwave"

        val agent = TestableBackupAgent(app) {
            assertTrue(LinkpointBackupAgent.stagedBackupFile(app).isFile)
            throw IOException("Simulated backup transport failure")
        }

        try {
            agent.onFullBackup(newFullBackupDataOutput())
            fail("Expected IOException from super.onFullBackup to propagate")
        } catch (_: IOException) {
            // Expected
        }

        assertFalse(
            "Staged backup file must be cleaned up even if backup fails",
            LinkpointBackupAgent.stagedBackupFile(app).exists(),
        )
    }

    @Test
    fun onFullBackupSkipsStagingWhenAutoBackupOptedOutWhileKeepingLocalPrefsIntact() {
        val prefs = Prefs(app)
        prefs.paletteKey = "phosphor"
        prefs.drawDistanceMeters = 256f
        prefs.autoBackupSettingsEnabled = false

        var stagedExistedDuringBackup = true
        val agent = TestableBackupAgent(app) {
            stagedExistedDuringBackup = LinkpointBackupAgent.stagedBackupFile(app).exists()
        }

        agent.onFullBackup(newFullBackupDataOutput())

        assertFalse("Staged backup file must not be written when opted out", stagedExistedDuringBackup)
        assertFalse(LinkpointBackupAgent.stagedBackupFile(app).exists())
        assertEquals("phosphor", prefs.paletteKey)
        assertEquals(256f, prefs.drawDistanceMeters, 0.01f)
        assertFalse(prefs.autoBackupSettingsEnabled)
    }

    @Test
    fun onRestoreFinishedHydratesCleanInstallPreservesLocalePrefsAndDeletesStagedFile() {
        // Phase 1: capture a real staged backup from a populated device.
        val sourcePrefs = Prefs(app)
        seedAllSixCategoriesAndSecrets(sourcePrefs)
        var capturedJson: String? = null
        val backupAgent = TestableBackupAgent(app) {
            capturedJson = LinkpointBackupAgent.stagedBackupFile(app).readBytes().toString(Charsets.UTF_8)
        }
        backupAgent.onFullBackup(newFullBackupDataOutput())
        assertNotNull(capturedJson)

        // Phase 2: simulate clean install where Android restored locale_prefs.xml ("es") and
        // the staged JSON file, while linkpoint.xml is completely empty.
        val linkpointSp = app.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE)
        val localeSp = app.getSharedPreferences(Prefs.LOCALE_PREFS_NAME, Context.MODE_PRIVATE)
        val _ = linkpointSp.edit().clear().commit()
        val _ = localeSp.edit().clear().putString(Prefs.KEY_APP_LANGUAGE_TAG, "es").commit()
        LinkpointBackupAgent.stagedBackupFile(app).writeBytes(capturedJson!!.toByteArray(Charsets.UTF_8))

        val restoreAgent = TestableBackupAgent(app)
        restoreAgent.onRestoreFinished()

        assertFalse(
            "Staged backup file must be removed after onRestoreFinished",
            LinkpointBackupAgent.stagedBackupFile(app).exists(),
        )

        val restoredPrefs = Prefs(app)
        // All six categories hydrated
        assertEquals("synthwave", restoredPrefs.paletteKey)
        assertEquals("""{"version":1,"name":"Neon Grid"}""", restoredPrefs.customThemeJson)
        assertEquals("deck", restoredPrefs.layoutKey)
        assertEquals(192f, restoredPrefs.drawDistanceMeters, 0.01f)
        assertEquals(2, restoredPrefs.shadowDetail)
        assertEquals(
            """[{"name":"Golden Hour"}]""",
            restoredPrefs.sp.getString("phototools_saved_look_presets_json", ""),
        )
        assertEquals(1.15f, restoredPrefs.sp.getFloat("hud_global_scale", 1.0f), 0.01f)
        assertEquals(0.65f, restoredPrefs.masterVolume, 0.01f)
        assertFalse(restoredPrefs.hapticFeedbackEnabled)
        assertEquals("osgrid", restoredPrefs.gridKey)
        assertTrue(restoredPrefs.autoReconnect)
        assertEquals("Be right back", restoredPrefs.awayMessage)
        assertTrue(restoredPrefs.chatLogsEnabled)
        assertEquals(1024, restoredPrefs.cacheTotalLimitMb)
        assertTrue(restoredPrefs.developerModeEnabled)

        // locale_prefs.xml preserved (not overwritten by "ja" from the JSON)
        assertEquals("es", localeSp.getString(Prefs.KEY_APP_LANGUAGE_TAG, ""))
        assertFalse(linkpointSp.contains(Prefs.KEY_APP_LANGUAGE_TAG))

        // Zero secrets or device keys hydrated
        assertNull(linkpointSp.getString("local_grid_access_code", null))
        assertNull(linkpointSp.getString("mcp_bearer_token", null))
        assertFalse(linkpointSp.contains("tos_accepted_agni"))
    }

    @Test
    fun onRestoreFinishedFailsClosedOnMalformedFutureTamperedAndOversizedPayloads() {
        val linkpointSp = app.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE)
        val agent = TestableBackupAgent(app)
        val stagedFile = LinkpointBackupAgent.stagedBackupFile(app)

        val invalidPayloads = listOf(
            // Malformed JSON
            "{not-valid-json",
            // Future schema version
            """{"schemaVersion":999,"exportedAtUtc":"2026-12-18T00:00:00Z","appVersion":"9.0.0","categories":{"appearance_ui":{"palette":{"type":"string","value":"synthwave"}}}}""",
            // Tampered / unknown key
            """{"schemaVersion":1,"exportedAtUtc":"2026-12-18T00:00:00Z","appVersion":"2.5.0","categories":{"appearance_ui":{"palette":{"type":"string","value":"synthwave"},"evil_unknown_key":{"type":"string","value":"pwn"}}}}""",
            // Forbidden secret key injected
            """{"schemaVersion":1,"exportedAtUtc":"2026-12-18T00:00:00Z","appVersion":"2.5.0","categories":{"advanced_storage":{"mcp_bearer_token":{"type":"string","value":"stolen"}}}}""",
        )

        for (payload in invalidPayloads) {
            val _ = linkpointSp.edit().clear().commit()
            stagedFile.writeBytes(payload.toByteArray(Charsets.UTF_8))

            agent.onRestoreFinished()

            assertFalse("Staged file must be deleted after failed restore", stagedFile.exists())
            assertTrue("Prefs must remain untouched on failed restore", linkpointSp.all.isEmpty())
        }

        // Oversized (> 2 MiB) payload
        val _ = linkpointSp.edit().clear().commit()
        val oversizedBytes = ByteArray(LinkpointBackupAgent.MAX_BACKUP_BYTES.toInt() + 1024) { ' '.code.toByte() }
        stagedFile.writeBytes(oversizedBytes)

        agent.onRestoreFinished()

        assertFalse("Oversized staged file must be deleted", stagedFile.exists())
        assertTrue("Prefs must remain untouched on oversized payload", linkpointSp.all.isEmpty())
    }

    @Test
    fun onRestoreFinishedReconcilesAll12MismatchedNotificationChannelsAndIncrementsRevisions() {
        val nm = app.getSystemService(NotificationManager::class.java)!!
        for (channel in nm.notificationChannels.orEmpty()) {
            nm.deleteNotificationChannel(channel.id)
        }

        // Phase 1: export a staged backup with silent tones across all 12 channels.
        val sourcePrefs = Prefs(app)
        for (channel in BackgroundNotificationChannel.entries) {
            sourcePrefs.setNotificationToneUri(channel.channelId, Prefs.NOTIFICATION_TONE_SILENT)
            sourcePrefs.setNotificationChannelRevision(channel.channelId, 7)
        }
        sourcePrefs.incomingVoiceCallRingtoneUri = Prefs.NOTIFICATION_TONE_SILENT
        sourcePrefs.incomingVoiceCallChannelRevision = 9
        sourcePrefs.missedVoiceCallToneUri = Prefs.NOTIFICATION_TONE_SILENT
        sourcePrefs.missedVoiceCallChannelRevision = 8
        sourcePrefs.appUpdatesToneUri = Prefs.NOTIFICATION_TONE_SILENT
        sourcePrefs.appUpdatesChannelRevision = 6

        var capturedJson: String? = null
        val backupAgent = TestableBackupAgent(app) {
            capturedJson = LinkpointBackupAgent.stagedBackupFile(app).readBytes().toString(Charsets.UTF_8)
        }
        backupAgent.onFullBackup(newFullBackupDataOutput())
        assertNotNull(capturedJson)
        assertFalse(
            "Device-local notify_channel_rev_* keys must remain excluded from Auto Backup",
            capturedJson!!.contains(Prefs.KEY_NOTIFY_REVISION_PREFIX),
        )

        // Phase 2: simulate target device with cleared prefs and pre-existing v1/v2 OS channels
        // that still have the system default sound (mismatched with restored silent prefs).
        val linkpointSp = app.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE)
        val _ = linkpointSp.edit().clear().commit()
        val defaultNotifUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: Settings.System.DEFAULT_NOTIFICATION_URI
        val defaultRingUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: Settings.System.DEFAULT_RINGTONE_URI
        val notifAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val ringAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        for (channel in BackgroundNotificationChannel.entries) {
            nm.createNotificationChannel(
                NotificationChannel(
                    channel.versionedChannelId(1),
                    channel.displayName,
                    channel.importance,
                ).apply { setSound(defaultNotifUri, notifAttrs) },
            )
        }
        nm.createNotificationChannel(
            NotificationChannel(
                VoiceCallNotifications.incomingCallChannelId(VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION),
                "Incoming Voice Calls",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { setSound(defaultRingUri, ringAttrs) },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                VoiceCallNotifications.missedCallChannelId(VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION),
                "Missed Voice Calls",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { setSound(defaultNotifUri, notifAttrs) },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                UpdateNotifications.channelId(UpdateNotifications.DEFAULT_CHANNEL_REVISION),
                "App Updates",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { setSound(defaultNotifUri, notifAttrs) },
        )

        LinkpointBackupAgent.stagedBackupFile(app).writeBytes(capturedJson.toByteArray(Charsets.UTF_8))
        val restoreAgent = TestableBackupAgent(app)
        restoreAgent.onRestoreFinished()

        assertFalse(LinkpointBackupAgent.stagedBackupFile(app).exists())
        val restoredPrefs = Prefs(app)
        for (channel in BackgroundNotificationChannel.entries) {
            assertEquals(Prefs.NOTIFICATION_TONE_SILENT, restoredPrefs.notificationToneUri(channel.channelId))
            assertEquals(2, restoredPrefs.notificationChannelRevision(channel.channelId))
            assertNull(nm.getNotificationChannel(channel.versionedChannelId(1)))
            val rotated = nm.getNotificationChannel(channel.versionedChannelId(2))
            assertNotNull("Expected rotated channel for ${channel.channelId}", rotated)
            assertNull("Expected silent sound for ${channel.channelId}", rotated!!.sound)
        }
        val expectedIncomingRev = VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION + 1
        assertEquals(Prefs.NOTIFICATION_TONE_SILENT, restoredPrefs.incomingVoiceCallRingtoneUri)
        assertEquals(expectedIncomingRev, restoredPrefs.incomingVoiceCallChannelRevision)
        assertNull(nm.getNotificationChannel(VoiceCallNotifications.incomingCallChannelId(2)))
        assertNull(nm.getNotificationChannel(VoiceCallNotifications.incomingCallChannelId(expectedIncomingRev))?.sound)

        val expectedMissedRev = VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION + 1
        assertEquals(Prefs.NOTIFICATION_TONE_SILENT, restoredPrefs.missedVoiceCallToneUri)
        assertEquals(expectedMissedRev, restoredPrefs.missedVoiceCallChannelRevision)
        assertNull(nm.getNotificationChannel(VoiceCallNotifications.missedCallChannelId(1)))
        assertNull(nm.getNotificationChannel(VoiceCallNotifications.missedCallChannelId(expectedMissedRev))?.sound)

        val expectedUpdatesRev = UpdateNotifications.DEFAULT_CHANNEL_REVISION + 1
        assertEquals(Prefs.NOTIFICATION_TONE_SILENT, restoredPrefs.appUpdatesToneUri)
        assertEquals(expectedUpdatesRev, restoredPrefs.appUpdatesChannelRevision)
        assertNull(nm.getNotificationChannel(UpdateNotifications.channelId(1)))
        assertNull(nm.getNotificationChannel(UpdateNotifications.channelId(expectedUpdatesRev))?.sound)
    }

    @Test
    fun onRestoreFinishedDoesNotCrashOrDropRestoredPrefsWhenReconciliationThrows() {
        val sourcePrefs = Prefs(app)
        sourcePrefs.paletteKey = "synthwave"
        sourcePrefs.setNotificationToneUri(BackgroundNotificationChannel.PRIVATE_IM.channelId, Prefs.NOTIFICATION_TONE_SILENT)
        var capturedJson: String? = null
        val backupAgent = TestableBackupAgent(app) {
            capturedJson = LinkpointBackupAgent.stagedBackupFile(app).readBytes().toString(Charsets.UTF_8)
        }
        backupAgent.onFullBackup(newFullBackupDataOutput())
        assertNotNull(capturedJson)

        val linkpointSp = app.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE)
        val _ = linkpointSp.edit().clear().commit()
        LinkpointBackupAgent.stagedBackupFile(app).writeBytes(capturedJson!!.toByteArray(Charsets.UTF_8))

        val restoreAgent = TestableBackupAgent(
            base = app,
            onReconcileOverride = { throw SecurityException("Simulated restricted restore NotificationManager") },
        )
        restoreAgent.onRestoreFinished()

        assertFalse("Staged file must still be deleted", LinkpointBackupAgent.stagedBackupFile(app).exists())
        val restoredPrefs = Prefs(app)
        assertEquals("synthwave", restoredPrefs.paletteKey)
        assertEquals(
            Prefs.NOTIFICATION_TONE_SILENT,
            restoredPrefs.notificationToneUri(BackgroundNotificationChannel.PRIVATE_IM.channelId),
        )
    }
}
