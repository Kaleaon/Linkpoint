package app.linkpoint.viewer.data

import android.content.SharedPreferences
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.AccountKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.DisplayNameFormat
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.tools.AoAnimEntry
import app.linkpoint.core.tools.AoProfile
import app.linkpoint.core.tools.AoSet
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.Contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

private class BackupTestSharedPreferences : SharedPreferences {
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

class SettingsBackupAndResetTest {
    private fun seedSecretsAndDeviceCompliance(sp: BackupTestSharedPreferences): Map<String, Any> {
        val pwdKey = AccountKey.passwordStorageKey("agni", "Jane Resident")
        val customPwdKey = AccountKey.passwordStorageKey("mygrid", "Jane Resident")
        val mfaKey = AccountKey.mfaStorageKey("agni", "Jane Resident")
        val customMfaKey = AccountKey.mfaStorageKey("mygrid", "Jane Resident")
        val protectedEntries = linkedMapOf<String, Any>(
            pwdKey to "ENC_PWD_BLOB_AGNI",
            customPwdKey to "ENC_PWD_BLOB_CUSTOM",
            mfaKey to "ENC_MFA_HASH_AGNI",
            customMfaKey to "ENC_MFA_HASH_CUSTOM",
            "local_grid_access_code" to "ENC_LOCAL_INVITE_12345678",
            "mcp_bearer_token" to "ENC_MCP_BEARER_SECRET",
            "mcp_relay_token" to "ENC_MCP_RELAY_SECRET",
            "device" to "11111111-2222-3333-4444-555555555555",
            "tos_accepted_agni" to true,
            "tos_accepted_aditi" to true,
            "bug_unacknowledged_crash_id" to "crash-abc-123",
            "bug_last_exit_ts" to 1730000000000L,
            "update_last_check_ms" to 1730000099999L,
            "update_skipped_tag" to "v2.1.0",
        )
        sp.data.putAll(protectedEntries)
        return protectedEntries
    }

    @Test
    fun registryMapsAllNonSecretKeysInPrefsSourceAndExcludesSecretsAndDeviceKeys() {
        val dataDirCandidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/data"),
            File("app/src/main/kotlin/app/linkpoint/viewer/data"),
        )
        val dataDir = dataDirCandidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate viewer/data directory from ${File(".").absolutePath}")
        val prefsFiles = listOf("Prefs.kt", "PrefsLovense.kt", "PrefsMcpStudio.kt")
            .map { File(dataDir, it) }
            .filter { it.isFile }
        assertTrue("Expected Prefs.kt in ${dataDir.path}", prefsFiles.any { it.name == "Prefs.kt" })
        val src = prefsFiles.joinToString("\n") { it.readText() }
        val keyRegex = Regex("""sp\.(?:getString|getBoolean|getInt|getLong|getFloat|contains)\(\s*"([^"$]+)"\s*[),]""")
        val literalKeys = keyRegex.findAll(src).map { it.groupValues[1] }.toSet()
        assertTrue("Expected to discover literal keys in Prefs.kt", literalKeys.size >= 50)

        val unmapped = literalKeys.filter { key ->
            !PrefsKeyRegistry.isExcludedKey(key) && PrefsKeyRegistry.resolve(key) == null
        }
        assertTrue("Unmapped Prefs.kt keys missing from PrefsKeyRegistry: $unmapped", unmapped.isEmpty())

        // Verify no duplicate exact keys in registry
        val exactKeys = PrefsKeyRegistry.EXACT_KEYS.map { it.key }
        assertEquals("Duplicate exact keys in PrefsKeyRegistry", exactKeys.size, exactKeys.toSet().size)
        val frameRateCapSpec = PrefsKeyRegistry.resolve("frame_rate_cap")
        assertNotNull("Expected frame_rate_cap in PrefsKeyRegistry", frameRateCapSpec)
        assertEquals(SettingsCategory.GRAPHICS_PHOTOTOOLS, frameRateCapSpec?.category)
        assertEquals(PrefValueType.STRING, frameRateCapSpec?.valueType)

        // Verify all excluded keys and prefixes resolve to null
        val forbiddenSamples = listOf(
            "pwd:abcdef",
            "pwd:custom:abcdef",
            "mfa:abcdef",
            "mfa:custom:abcdef",
            "mcp_bearer_token",
            "mcp_relay_token",
            "local_grid_access_code",
            "device",
            "tos_accepted_agni",
            "tos_accepted_custom",
            "bug_unacknowledged_crash_id",
            "bug_last_exit_ts",
            "update_last_check_ms",
            "update_skipped_tag",
            "mute_raw_agni_123",
            "mute_crc_agni_123",
            "notifications_agni_123",
        )
        for (forbidden in forbiddenSamples) {
            assertTrue("Expected '$forbidden' to be excluded", PrefsKeyRegistry.isExcludedKey(forbidden))
            assertNull("Expected '$forbidden' to resolve to null", PrefsKeyRegistry.resolve(forbidden))
        }
    }

    @Test
    fun exportAndRoundTripRestorePreservesAllSixCategoriesAndNeverLeaksSecrets() {
        val sourceSp = BackupTestSharedPreferences()
        val protected = seedSecretsAndDeviceCompliance(sourceSp)
        val sourcePrefs = Prefs(sourceSp)

        // Populate settings across all 6 categories
        sourcePrefs.paletteKey = "lcars"
        sourcePrefs.layoutKey = "pipboy"
        sourcePrefs.displayNameFormat = DisplayNameFormat.LEGACY_ONLY
        sourcePrefs.drawDistanceMeters = 224f
        sourcePrefs.shadowDetail = 1
        sourcePrefs.saveCameraBookmarks(
            listOf(
                CameraBookmark(
                    id = "bm-1",
                    name = "Sunset Pier",
                    yaw = 1.25f,
                    pitch = 0.25f,
                    distance = 6.5f,
                    fovDegrees = 55f,
                ),
            ),
        )
        sourcePrefs.masterVolume = 0.45f
        sourcePrefs.voiceNoiseSuppressionLevel = 3
        val customHudLayout = HudOverlayLayoutSettings(
            globalScale = 1.35f,
            horizontalPadding = 0.08f,
            topPadding = 0.12f,
            bottomPadding = 0.16f,
        )
        sourcePrefs.hudOverlayLayoutSettings = customHudLayout
        val customGrid = Grid(
            key = "mycustomgrid",
            label = "My Custom Grid",
            loginUrl = "https://login.mycustomgrid.example/",
        )
        sourcePrefs.saveCustomGrids(listOf(customGrid))
        sourcePrefs.autoReconnect = false
        val aoSet = AoSet(
            id = "set-1",
            name = "Casual Walk",
            slots = mapOf(
                AoSlot.STAND to listOf(
                    AoAnimEntry(
                        itemId = UUID.randomUUID(),
                        assetId = UUID.randomUUID(),
                        name = "Stand 1",
                    ),
                ),
            ),
        )
        sourcePrefs.saveAoProfile("agni_jane", AoProfile(enabled = true, activeSetId = "set-1", sets = listOf(aoSet)))
        sourcePrefs.rlvaEnabled = true
        sourcePrefs.cacheTotalLimitMb = 2048
        sourcePrefs.setCacheBucketEnabled(CacheBucket.TEXTURES, false)
        sourcePrefs.developerModeEnabled = true

        val doc = sourcePrefs.exportSettingsBackup(
            appVersion = "2.5.0",
            now = Instant.parse("2026-12-13T18:30:00Z"),
        )
        val json = SettingsBackupCodec.encode(doc)

        // Ensure zero secret/device/compliance keys or values appear in exported JSON
        for ((secretKey, secretVal) in protected) {
            assertFalse("Secret key '$secretKey' leaked into backup JSON", json.contains(secretKey))
            val secretStr = secretVal.toString()
            if (secretStr.length > 5) {
                assertFalse("Secret value for '$secretKey' leaked into backup JSON", json.contains(secretStr))
            }
        }

        // Decode and verify envelope metadata
        val parsed = SettingsBackupCodec.decode(json)
        assertTrue("Expected valid backup parse, got $parsed", parsed is SettingsBackupParseResult.Success)
        val decoded = (parsed as SettingsBackupParseResult.Success).document
        assertEquals(SettingsBackupCodec.CURRENT_SCHEMA_VERSION, decoded.schemaVersion)
        assertEquals("2.5.0", decoded.appVersion)
        assertEquals("2026-12-13T18:30:00Z", decoded.exportedAtUtc)
        assertEquals(SettingsCategory.entries.toSet(), decoded.nonEmptyCategories())

        // Restore into a fresh device with its own secrets/device ID
        val targetSp = BackupTestSharedPreferences()
        val targetProtected = seedSecretsAndDeviceCompliance(targetSp)
        val targetPrefs = Prefs(targetSp)

        val importResult = targetPrefs.importSettingsBackup(decoded, SettingsCategory.entries.toSet())
        assertTrue(importResult.appliedEntryCount >= 14)

        assertEquals("lcars", targetPrefs.paletteKey)
        assertEquals("pipboy", targetPrefs.layoutKey)
        assertEquals(DisplayNameFormat.LEGACY_ONLY, targetPrefs.displayNameFormat)
        assertEquals(224f, targetPrefs.drawDistanceMeters, 0.001f)
        assertEquals(1, targetPrefs.shadowDetail)
        assertEquals("Sunset Pier", targetPrefs.loadCameraBookmarks().single().name)
        assertEquals(0.45f, targetPrefs.masterVolume, 0.001f)
        assertEquals(3, targetPrefs.voiceNoiseSuppressionLevel)
        assertEquals(customHudLayout, targetPrefs.hudOverlayLayoutSettings)
        assertEquals("mycustomgrid", targetPrefs.loadCustomGrids().single().key)
        assertFalse(targetPrefs.autoReconnect)
        assertTrue(targetPrefs.loadAoProfile("agni_jane").enabled)
        assertTrue(targetPrefs.rlvaEnabled)
        assertEquals(2048, targetPrefs.cacheTotalLimitMb)
        assertFalse(targetPrefs.isCacheBucketEnabled(CacheBucket.TEXTURES))
        assertTrue(targetPrefs.developerModeEnabled)

        // Verify target device's secrets & device ID are completely untouched
        for ((k, v) in targetProtected) {
            assertEquals("Protected key '$k' was modified during import", v, targetSp.data[k])
        }
    }

    @Test
    fun selectiveImportAppliesOnlyCheckedCategories() {
        val sourceSp = BackupTestSharedPreferences()
        val sourcePrefs = Prefs(sourceSp)
        sourcePrefs.paletteKey = "aurora"
        sourcePrefs.drawDistanceMeters = 200f
        sourcePrefs.masterVolume = 0.25f

        val doc = sourcePrefs.exportSettingsBackup(appVersion = "2.5.0")

        val targetSp = BackupTestSharedPreferences()
        val targetPrefs = Prefs(targetSp)
        targetPrefs.paletteKey = "ink"
        targetPrefs.drawDistanceMeters = 96f
        targetPrefs.masterVolume = 0.9f

        val result = targetPrefs.importSettingsBackup(
            document = doc,
            selectedCategories = setOf(SettingsCategory.APPEARANCE_UI),
        )
        assertEquals(setOf(SettingsCategory.APPEARANCE_UI), result.appliedCategories)
        assertEquals("aurora", targetPrefs.paletteKey)
        // Unchecked categories remain untouched
        assertEquals(96f, targetPrefs.drawDistanceMeters, 0.001f)
        assertEquals(0.9f, targetPrefs.masterVolume, 0.001f)
    }

    @Test
    fun scopedAndGlobalResetRestoreDefaultsPreserveSecretsAndSupportUndoRollback() {
        val sp = BackupTestSharedPreferences()
        val protected = seedSecretsAndDeviceCompliance(sp)
        val prefs = Prefs(sp)

        prefs.paletteKey = "pipboy"
        prefs.drawDistanceMeters = 240f
        prefs.masterVolume = 0.2f
        val customHudLayout = HudOverlayLayoutSettings(
            globalScale = 1.25f,
            horizontalPadding = 0.06f,
            topPadding = 0.10f,
            bottomPadding = 0.14f,
        )
        prefs.hudOverlayLayoutSettings = customHudLayout
        prefs.rlvaEnabled = true
        prefs.developerModeEnabled = true

        val defaultDrawDistance = app.linkpoint.viewer.world.WorldRenderOptimization.DEFAULT_DRAW_DISTANCE_METERS
        // Scoped reset: only Graphics & Phototools
        val scopedRollback = prefs.resetSettingsCategories(setOf(SettingsCategory.GRAPHICS_PHOTOTOOLS))
        assertEquals(defaultDrawDistance, prefs.drawDistanceMeters, 0.001f) // back to default
        assertEquals("pipboy", prefs.paletteKey) // untouched
        assertEquals(0.2f, prefs.masterVolume, 0.001f) // untouched
        assertEquals(customHudLayout, prefs.hudOverlayLayoutSettings) // untouched

        // Undo scoped reset
        prefs.restoreSettingsRollback(scopedRollback)
        assertEquals(240f, prefs.drawDistanceMeters, 0.001f)

        // Scoped reset: only Controls & Audio
        val controlsRollback = prefs.resetSettingsCategories(setOf(SettingsCategory.CONTROLS_AUDIO))
        assertEquals(1.0f, prefs.masterVolume, 0.001f)
        assertEquals(HudOverlayLayoutSettings.DEFAULT, prefs.hudOverlayLayoutSettings)
        assertEquals("pipboy", prefs.paletteKey) // untouched
        assertEquals(240f, prefs.drawDistanceMeters, 0.001f) // untouched

        // Undo Controls & Audio scoped reset
        prefs.restoreSettingsRollback(controlsRollback)
        assertEquals(0.2f, prefs.masterVolume, 0.001f)
        assertEquals(customHudLayout, prefs.hudOverlayLayoutSettings)

        // Global reset: all 6 categories
        val globalRollback = prefs.resetSettingsCategories(SettingsCategory.entries.toSet())
        assertEquals("ink", prefs.paletteKey)
        assertEquals(defaultDrawDistance, prefs.drawDistanceMeters, 0.001f)
        assertEquals(1.0f, prefs.masterVolume, 0.001f)
        assertEquals(HudOverlayLayoutSettings.DEFAULT, prefs.hudOverlayLayoutSettings)
        assertFalse(prefs.rlvaEnabled)
        assertFalse(prefs.developerModeEnabled)

        // All secrets, device ID, ToS flags, and crash/update bookkeeping remain untouched
        for ((k, v) in protected) {
            assertEquals("Protected key '$k' was altered by global reset", v, sp.data[k])
        }

        // Undo global reset restores every setting
        prefs.restoreSettingsRollback(globalRollback)
        assertEquals("pipboy", prefs.paletteKey)
        assertEquals(240f, prefs.drawDistanceMeters, 0.001f)
        assertEquals(0.2f, prefs.masterVolume, 0.001f)
        assertEquals(customHudLayout, prefs.hudOverlayLayoutSettings)
        assertTrue(prefs.rlvaEnabled)
        assertTrue(prefs.developerModeEnabled)
    }

    @Test
    fun failClosedValidationRejectsMalformedUnsupportedSchemaUnknownAndSecretKeys() {
        // Malformed JSON
        val malformed = SettingsBackupCodec.decode("{not valid json")
        assertTrue(malformed is SettingsBackupParseResult.Failure)
        assertEquals(SettingsBackupError.MALFORMED_JSON, (malformed as SettingsBackupParseResult.Failure).error)

        // Unsupported future schemaVersion
        val futureSchema = SettingsBackupCodec.decode(
            """{"schemaVersion":99,"exportedAtUtc":"2026-12-13T00:00:00Z","appVersion":"9.0","categories":{}}""",
        )
        assertTrue(futureSchema is SettingsBackupParseResult.Failure)
        assertEquals(
            SettingsBackupError.UNSUPPORTED_SCHEMA_VERSION,
            (futureSchema as SettingsBackupParseResult.Failure).error,
        )

        // Unknown category
        val unknownCat = SettingsBackupCodec.decode(
            """{"schemaVersion":1,"exportedAtUtc":"","appVersion":"","categories":{"secret_vault":{}}}""",
        )
        assertTrue(unknownCat is SettingsBackupParseResult.Failure)
        assertEquals(SettingsBackupError.UNKNOWN_CATEGORY, (unknownCat as SettingsBackupParseResult.Failure).error)

        // Secret key injected into backup JSON
        val injectedSecret = SettingsBackupCodec.decode(
            """
            {
              "schemaVersion": 1,
              "exportedAtUtc": "2026-12-13T00:00:00Z",
              "appVersion": "2.5.0",
              "categories": {
                "advanced_storage": {
                  "mcp_bearer_token": { "type": "string", "value": "stolen" }
                }
              }
            }
            """.trimIndent(),
        )
        assertTrue(injectedSecret is SettingsBackupParseResult.Failure)
        assertEquals(
            SettingsBackupError.UNKNOWN_OR_FORBIDDEN_KEY,
            (injectedSecret as SettingsBackupParseResult.Failure).error,
        )

        // Unknown arbitrary key injected into backup JSON
        val unknownKey = SettingsBackupCodec.decode(
            """
            {
              "schemaVersion": 1,
              "exportedAtUtc": "2026-12-13T00:00:00Z",
              "appVersion": "2.5.0",
              "categories": {
                "appearance_ui": {
                  "totally_unknown_pref": { "type": "string", "value": "x" }
                }
              }
            }
            """.trimIndent(),
        )
        assertTrue(unknownKey is SettingsBackupParseResult.Failure)
        assertEquals(
            SettingsBackupError.UNKNOWN_OR_FORBIDDEN_KEY,
            (unknownKey as SettingsBackupParseResult.Failure).error,
        )

        // Type mismatch (boolean passed for string key)
        val typeMismatch = SettingsBackupCodec.decode(
            """
            {
              "schemaVersion": 1,
              "exportedAtUtc": "2026-12-13T00:00:00Z",
              "appVersion": "2.5.0",
              "categories": {
                "appearance_ui": {
                  "palette": { "type": "boolean", "value": true }
                }
              }
            }
            """.trimIndent(),
        )
        assertTrue(typeMismatch is SettingsBackupParseResult.Failure)
        assertEquals(
            SettingsBackupError.TYPE_MISMATCH,
            (typeMismatch as SettingsBackupParseResult.Failure).error,
        )
    }

    @Test
    fun defaultBackupFileNameMatchesExpectedTimestampPattern() {
        val name = SettingsBackupCodec.defaultBackupFileName(Instant.parse("2026-12-13T14:05:30Z"))
        assertEquals("linkpoint-settings-20261213-1405.json", name)
        assertNotNull(PrefsKeyRegistry.resolve("ao_profile_agni_jane"))
        assertNotNull(PrefsKeyRegistry.resolve("recent_teleports_agni"))
    }

    @Test
    fun legacyBackupWithAppLocaleTagsImportsCleanlyIntoAppLanguageTag() {
        val legacyJson = """
            {
              "schemaVersion": 1,
              "exportedAtUtc": "2026-12-13T00:00:00Z",
              "appVersion": "2.4.0",
              "categories": {
                "appearance_ui": {
                  "palette": { "type": "string", "value": "aurora" },
                  "app_locale_tags": { "type": "string", "value": "ja-JP,en-US" }
                }
              }
            }
        """.trimIndent()

        val parsed = SettingsBackupCodec.decode(legacyJson)
        assertTrue("Legacy backup with app_locale_tags must decode cleanly, got $parsed", parsed is SettingsBackupParseResult.Success)
        val doc = (parsed as SettingsBackupParseResult.Success).document

        val targetSp = BackupTestSharedPreferences()
        val targetPrefs = Prefs(targetSp)
        val result = targetPrefs.importSettingsBackup(doc, setOf(SettingsCategory.APPEARANCE_UI))

        assertEquals(setOf(SettingsCategory.APPEARANCE_UI), result.appliedCategories)
        assertEquals("aurora", targetPrefs.paletteKey)
        assertEquals("ja", targetPrefs.appLanguageTag)
        assertFalse(
            "Legacy app_locale_tags should be cleared after mapping into app_language_tag",
            targetSp.contains(Prefs.KEY_APP_LOCALE_TAGS),
        )
    }

    @Test
    fun api33LocaleMigrationSentinelIsExcludedFromBackupExportImportAndReset() {
        assertTrue(PrefsKeyRegistry.isExcludedKey(Prefs.KEY_APP_LOCALE_MIGRATED_TO_PLATFORM))
        assertNull(PrefsKeyRegistry.resolve(Prefs.KEY_APP_LOCALE_MIGRATED_TO_PLATFORM))

        val sp = BackupTestSharedPreferences()
        val prefs = Prefs(sp)
        prefs.appLocaleMigratedToPlatform = true
        prefs.appLanguageTag = "fr"

        val doc = prefs.exportSettingsBackup(appVersion = "2.5.0")
        val json = SettingsBackupCodec.encode(doc)
        assertFalse(json.contains(Prefs.KEY_APP_LOCALE_MIGRATED_TO_PLATFORM))

        val rollback = prefs.resetSettingsCategories(SettingsCategory.entries.toSet())
        assertTrue("Migration sentinel must survive global settings reset", prefs.appLocaleMigratedToPlatform)
        assertEquals("", prefs.appLanguageTag)

        prefs.restoreSettingsRollback(rollback)
        assertTrue("Migration sentinel must survive rollback restore", prefs.appLocaleMigratedToPlatform)
        assertEquals("fr", prefs.appLanguageTag)
    }

    @Test
    fun notificationToneUrisAreBackedUpRestoredResetAndRolledBackWhileRevisionsStayExcluded() {
        val toneResolved = PrefsKeyRegistry.resolve("${Prefs.KEY_NOTIFY_TONE_PREFIX}private_im")
        assertNotNull(toneResolved)
        assertEquals(SettingsCategory.SOCIAL_AO, toneResolved!!.category)
        assertEquals(PrefValueType.STRING, toneResolved.valueType)

        val revKey = "${Prefs.KEY_NOTIFY_REVISION_PREFIX}private_im"
        assertTrue(PrefsKeyRegistry.isExcludedKey(revKey))
        assertNull(PrefsKeyRegistry.resolve(revKey))

        val sourceSp = BackupTestSharedPreferences()
        val sourcePrefs = Prefs(sourceSp)
        sourcePrefs.setNotificationToneUri("private_im", "content://media/internal/audio/media/42")
        sourcePrefs.setNotificationToneUri("group_chat", "content://media/internal/audio/media/77")
        sourcePrefs.setNotificationChannelRevision("private_im", 5)
        sourcePrefs.setNotificationChannelRevision("group_chat", 3)

        val exported = sourcePrefs.exportSettingsBackup(
            appVersion = "2.5.0",
            categories = setOf(SettingsCategory.SOCIAL_AO),
            now = Instant.parse("2026-12-14T12:00:00Z"),
        )
        val json = SettingsBackupCodec.encode(exported)
        assertTrue(json.contains("${Prefs.KEY_NOTIFY_TONE_PREFIX}private_im"))
        assertTrue(json.contains("${Prefs.KEY_NOTIFY_TONE_PREFIX}group_chat"))
        assertFalse("Device-local revisions must never be exported", json.contains(Prefs.KEY_NOTIFY_REVISION_PREFIX))

        val decoded = (SettingsBackupCodec.decode(json) as SettingsBackupParseResult.Success).document
        val targetSp = BackupTestSharedPreferences()
        val targetPrefs = Prefs(targetSp)
        targetPrefs.setNotificationChannelRevision("private_im", 2)
        targetPrefs.setNotificationChannelRevision("group_chat", 1)

        val _ = targetPrefs.importSettingsBackup(decoded, setOf(SettingsCategory.SOCIAL_AO))
        assertEquals("content://media/internal/audio/media/42", targetPrefs.notificationToneUri("private_im"))
        assertEquals("content://media/internal/audio/media/77", targetPrefs.notificationToneUri("group_chat"))
        assertEquals(2, targetPrefs.notificationChannelRevision("private_im"))
        assertEquals(1, targetPrefs.notificationChannelRevision("group_chat"))

        // Scoped reset of SOCIAL_AO clears tone URIs while preserving device-local revisions
        val rollback = targetPrefs.resetSettingsCategories(setOf(SettingsCategory.SOCIAL_AO))
        assertNull(targetPrefs.notificationToneUri("private_im"))
        assertNull(targetPrefs.notificationToneUri("group_chat"))
        assertEquals(2, targetPrefs.notificationChannelRevision("private_im"))
        assertEquals(1, targetPrefs.notificationChannelRevision("group_chat"))

        // Undo restores custom tone URIs without overwriting device-local revisions
        targetPrefs.restoreSettingsRollback(rollback)
        assertEquals("content://media/internal/audio/media/42", targetPrefs.notificationToneUri("private_im"))
        assertEquals("content://media/internal/audio/media/77", targetPrefs.notificationToneUri("group_chat"))
        assertEquals(2, targetPrefs.notificationChannelRevision("private_im"))
        assertEquals(1, targetPrefs.notificationChannelRevision("group_chat"))
    }

    @Test
    fun automationCustomRoutinesAndRulesAreBackedUpRestoredResetAndRolledBackUnderSocialAo() {
        val routinesResolved = PrefsKeyRegistry.resolve(Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES)
        assertNotNull(routinesResolved)
        assertEquals(SettingsCategory.SOCIAL_AO, routinesResolved!!.category)
        assertEquals(PrefValueType.STRING, routinesResolved.valueType)

        val rulesResolved = PrefsKeyRegistry.resolve(Prefs.KEY_AUTOMATION_RULES)
        assertNotNull(rulesResolved)
        assertEquals(SettingsCategory.SOCIAL_AO, rulesResolved!!.category)
        assertEquals(PrefValueType.STRING, rulesResolved.valueType)

        val sourceSp = BackupTestSharedPreferences()
        val protectedEntries = seedSecretsAndDeviceCompliance(sourceSp)
        val sourcePrefs = Prefs(sourceSp)

        val customRoutine = app.linkpoint.core.mcp.QuickRoutine(
            id = "custom_club_night",
            name = "Club Night",
            summary = "Switch AO and twilight EEP",
            icon = app.linkpoint.core.mcp.QuickRoutineIcon.DARK_MODE,
            steps = listOf(
                app.linkpoint.core.mcp.AutomationStepBuilders.aoSetStep("Dance AO"),
                app.linkpoint.core.mcp.AutomationStepBuilders.eepEnvironmentStep(preset = "Night"),
            ),
            isBuiltIn = false,
        )
        val customRule = app.linkpoint.core.mcp.AutomationRule(
            id = "rule_club_enter",
            name = "Club Entry",
            triggerType = app.linkpoint.core.mcp.AutomationTriggerType.REGION_ENTER,
            matchValue = "Neon*",
            routineId = "custom_club_night",
            enabled = true,
            debounceMs = 2_000L,
            cooldownMs = 30_000L,
        )
        sourcePrefs.saveCustomRoutines(listOf(customRoutine))
        sourcePrefs.saveAutomationRules(listOf(customRule))

        val exported = sourcePrefs.exportSettingsBackup(
            appVersion = "2.5.0",
            categories = setOf(SettingsCategory.SOCIAL_AO),
            now = Instant.parse("2026-12-15T12:00:00Z"),
        )
        val json = SettingsBackupCodec.encode(exported)
        val decoded = (SettingsBackupCodec.decode(json) as SettingsBackupParseResult.Success).document
        val socialEntries = decoded.categories[SettingsCategory.SOCIAL_AO].orEmpty()
        assertTrue(Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES in socialEntries)
        assertTrue(Prefs.KEY_AUTOMATION_RULES in socialEntries)
        val allExportedKeys = decoded.categories.values.flatMap { it.keys }.toSet()
        for (secretKey in protectedEntries.keys) {
            assertFalse("Backup must not leak excluded key $secretKey", secretKey in allExportedKeys)
        }

        val targetSp = BackupTestSharedPreferences()
        val targetPrefs = Prefs(targetSp)
        val _ = targetPrefs.importSettingsBackup(decoded, setOf(SettingsCategory.SOCIAL_AO))

        assertEquals(listOf(customRoutine), targetPrefs.loadCustomRoutines())
        assertEquals(listOf(customRule), targetPrefs.loadAutomationRules())

        // Reset SOCIAL_AO clears custom routines and resets automation rules to null (defaults)
        val rollback = targetPrefs.resetSettingsCategories(setOf(SettingsCategory.SOCIAL_AO))
        assertTrue(targetPrefs.loadCustomRoutines().isEmpty())
        assertNull(targetPrefs.loadAutomationRules())

        // Rollback restores custom routines and rules
        targetPrefs.restoreSettingsRollback(rollback)
        assertEquals(listOf(customRoutine), targetPrefs.loadCustomRoutines())
        assertEquals(listOf(customRule), targetPrefs.loadAutomationRules())
    }

    @Test
    fun gridScopedV2KeysResolveInRegistryAndRoundTripThroughBackupAndRestore() {
        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)

        val maturityResolved = PrefsKeyRegistry.resolve("${Prefs.KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX}$agniScope")
        assertNotNull(maturityResolved)
        assertEquals(SettingsCategory.GRIDS_NAVIGATION, maturityResolved!!.category)
        assertEquals(PrefValueType.STRING, maturityResolved.valueType)

        for (prefix in listOf(
            Prefs.KEY_CONTACTS_V2_PREFIX,
            Prefs.KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX,
            Prefs.KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX,
            Prefs.KEY_CHAT_TRANSLATION_AUTO_THREADS_V2_PREFIX,
        )) {
            val resolved = PrefsKeyRegistry.resolve("$prefix$agniScope")
            assertNotNull("Expected $prefix$agniScope to resolve", resolved)
            assertEquals(SettingsCategory.SOCIAL_AO, resolved!!.category)
            assertEquals(PrefValueType.STRING, resolved.valueType)
        }

        val sourceSp = BackupTestSharedPreferences()
        val sourcePrefs = Prefs(sourceSp)
        val agniOwner = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001")
        val osgridOwner = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002")
        val agniContact = Contact(id = agniOwner.toString(), name = "Agni Contact", note = "", savedAt = 10L, updatedAt = 10L)
        val osgridContact = Contact(id = osgridOwner.toString(), name = "OSgrid Contact", note = "", savedAt = 20L, updatedAt = 20L)

        sourcePrefs.saveContacts(listOf(agniContact), agniScope)
        sourcePrefs.saveRlvaTrustedOwners(setOf(agniOwner), agniScope)
        sourcePrefs.saveLovenseTrustedOwners(setOf(agniOwner), agniScope)
        sourcePrefs.saveChatTranslationAutoThreadIds(setOf("im:$agniOwner"), agniScope)
        sourcePrefs.saveLastSyncedMaturityRating("M", agniScope)

        sourcePrefs.saveContacts(listOf(osgridContact), osgridScope)
        sourcePrefs.saveRlvaTrustedOwners(setOf(osgridOwner), osgridScope)
        sourcePrefs.saveLovenseTrustedOwners(setOf(osgridOwner), osgridScope)
        sourcePrefs.saveChatTranslationAutoThreadIds(setOf("im:$osgridOwner"), osgridScope)
        sourcePrefs.saveLastSyncedMaturityRating("A", osgridScope)

        val exported = sourcePrefs.exportSettingsBackup(
            appVersion = "2.5.0",
            categories = setOf(SettingsCategory.GRIDS_NAVIGATION, SettingsCategory.SOCIAL_AO),
            now = Instant.parse("2026-12-15T12:00:00Z"),
        )
        val json = SettingsBackupCodec.encode(exported)
        val parsed = SettingsBackupCodec.decode(json)
        assertTrue("Expected valid backup parse, got $parsed", parsed is SettingsBackupParseResult.Success)
        val decoded = (parsed as SettingsBackupParseResult.Success).document

        val targetSp = BackupTestSharedPreferences()
        val targetPrefs = Prefs(targetSp)
        val _ = targetPrefs.importSettingsBackup(
            decoded,
            setOf(SettingsCategory.GRIDS_NAVIGATION, SettingsCategory.SOCIAL_AO),
        )

        assertEquals(listOf(agniContact), targetPrefs.loadContacts(agniScope))
        assertEquals(setOf(agniOwner), targetPrefs.loadRlvaTrustedOwners(agniScope))
        assertEquals(setOf(agniOwner), targetPrefs.loadLovenseTrustedOwners(agniScope))
        assertEquals(setOf("im:$agniOwner"), targetPrefs.loadChatTranslationAutoThreadIds(agniScope))
        assertEquals("M", targetPrefs.loadLastSyncedMaturityRating(agniScope))

        assertEquals(listOf(osgridContact), targetPrefs.loadContacts(osgridScope))
        assertEquals(setOf(osgridOwner), targetPrefs.loadRlvaTrustedOwners(osgridScope))
        assertEquals(setOf(osgridOwner), targetPrefs.loadLovenseTrustedOwners(osgridScope))
        assertEquals(setOf("im:$osgridOwner"), targetPrefs.loadChatTranslationAutoThreadIds(osgridScope))
        assertEquals("A", targetPrefs.loadLastSyncedMaturityRating(osgridScope))

        // Legacy backup files with unscoped exact keys must still decode cleanly.
        val legacyJson = """
            {
              "schemaVersion": 1,
              "exportedAtUtc": "2026-12-13T00:00:00Z",
              "appVersion": "2.4.0",
              "categories": {
                "grids_navigation": {
                  "account_maturity_rating": { "type": "string", "value": "A" }
                },
                "social_ao": {
                  "contacts": { "type": "string", "value": "[]" },
                  "rlva_trusted_owners": { "type": "string", "value": "$agniOwner" },
                  "lovense_trusted_owners": { "type": "string", "value": "$osgridOwner" },
                  "chat_translation_auto_threads": { "type": "string", "value": "im:$agniOwner" }
                }
              }
            }
        """.trimIndent()
        val legacyParsed = SettingsBackupCodec.decode(legacyJson)
        assertTrue("Legacy backup with unscoped keys must decode cleanly, got $legacyParsed", legacyParsed is SettingsBackupParseResult.Success)
    }

    @Test
    fun presenceAutoAwayAndAutoResponseSettingsSurviveBackupAndRestore() {
        val sourceSp = BackupTestSharedPreferences()
        val sourcePrefs = Prefs(sourceSp)
        sourcePrefs.awayMessage = "Custom away note"
        sourcePrefs.busyMessage = "Custom busy note"
        sourcePrefs.busyAutoDeclineTp = false
        sourcePrefs.busyAutoDeclineInventory = false
        sourcePrefs.autoAwayTimeoutSeconds = 600
        sourcePrefs.autoAwayOnBackground = true
        sourcePrefs.autoResponseEnabled = true
        sourcePrefs.autoResponseMessage = "Custom standalone reply"
        sourcePrefs.autoResponseNonFriendsEnabled = true
        sourcePrefs.autoResponseNonFriendsMessage = "Custom non-friend reply"
        sourcePrefs.autoResponseMutedEnabled = true
        sourcePrefs.autoResponseMutedMessage = "Custom muted reply"

        val exported = sourcePrefs.exportSettingsBackup(
            appVersion = "2.5.0",
            categories = setOf(SettingsCategory.SOCIAL_AO),
            now = Instant.parse("2026-12-16T12:00:00Z"),
        )
        val json = SettingsBackupCodec.encode(exported)
        val parsed = SettingsBackupCodec.decode(json)
        assertTrue("Expected valid backup parse, got $parsed", parsed is SettingsBackupParseResult.Success)
        val decoded = (parsed as SettingsBackupParseResult.Success).document

        val targetSp = BackupTestSharedPreferences()
        val targetPrefs = Prefs(targetSp)
        val _ = targetPrefs.importSettingsBackup(decoded, setOf(SettingsCategory.SOCIAL_AO))

        assertEquals("Custom away note", targetPrefs.awayMessage)
        assertEquals("Custom busy note", targetPrefs.busyMessage)
        assertFalse(targetPrefs.busyAutoDeclineTp)
        assertFalse(targetPrefs.busyAutoDeclineInventory)
        assertEquals(600, targetPrefs.autoAwayTimeoutSeconds)
        assertTrue(targetPrefs.autoAwayOnBackground)
        assertTrue(targetPrefs.autoResponseEnabled)
        assertEquals("Custom standalone reply", targetPrefs.autoResponseMessage)
        assertTrue(targetPrefs.autoResponseNonFriendsEnabled)
        assertEquals("Custom non-friend reply", targetPrefs.autoResponseNonFriendsMessage)
        assertTrue(targetPrefs.autoResponseMutedEnabled)
        assertEquals("Custom muted reply", targetPrefs.autoResponseMutedMessage)
    }
}
