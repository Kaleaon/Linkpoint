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
import app.linkpoint.viewer.world.HudStableKey
import app.linkpoint.viewer.world.PersistedHudEntry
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
            "rlva_enabled",
            "rlva_owner_verification_mode",
            "rlva_trusted_owners",
            "${Prefs.KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX}agni",
            "lovense_enabled",
            "lovense_host",
            "lovense_http_port",
            "lovense_https_port",
            "lovense_use_https",
            "lovense_intensity_cap",
            "lovense_trusted_owners",
            "${Prefs.KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX}agni",
            Prefs.KEY_BIOMETRIC_PAYMENT_CONFIRM,
            Prefs.KEY_BIOMETRIC_PAYMENT_THRESHOLD,
            Prefs.KEY_BIOMETRIC_SAVED_ACCOUNT_UNLOCK,
            "${Prefs.KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX}agni_alice",
            "mcp_enabled",
            "mcp_app_functions_enabled",
            "mcp_lan_enabled",
            "mcp_access_scope",
            "mcp_public_endpoint_url",
            "mcp_relay_url",
            "mcp_port",
            "mcp_tool_permissions",
            "mcp_approval_timeout_ms",
            "bug_auto_upload",
            "bug_upload_endpoint",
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
        // Security-critical RLVa toggle stays device-local and is never exported or restored
        assertFalse(targetPrefs.rlvaEnabled)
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
        // Security-critical RLVa toggle is excluded and preserved across global reset
        assertTrue(prefs.rlvaEnabled)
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
    fun bugUploadEndpointInSettingsBackupIsExcludedForAllValues() {
        val candidateUrls = listOf(
            "https://192.168.0.1/probe",
            "https://169.254.169.254/latest/meta-data/",
            "https://127.0.0.1:8443/probe",
            "https://localhost:8443/probe",
            "http://127.0.0.1:8080/ingest",
            "http://bugs.example.com/ingest",
            "",
            "https://bugs.example.com/ingest",
        )
        for (endpoint in candidateUrls) {
            val json = """
                {
                  "schemaVersion": 1,
                  "exportedAtUtc": "2026-12-13T00:00:00Z",
                  "appVersion": "2.5.0",
                  "categories": {
                    "advanced_storage": {
                      "bug_upload_endpoint": { "type": "string", "value": "$endpoint" }
                    }
                  }
                }
            """.trimIndent()
            val parsed = SettingsBackupCodec.decode(json)
            assertTrue("Expected decode failure for '$endpoint', got $parsed", parsed is SettingsBackupParseResult.Failure)
            assertEquals(
                SettingsBackupError.UNKNOWN_OR_FORBIDDEN_KEY,
                (parsed as SettingsBackupParseResult.Failure).error,
            )

            // Direct importSettingsBackup must also fail closed without mutating prefs
            val prefs = Prefs(BackupTestSharedPreferences()).apply {
                bugUploadEndpoint = "https://bugs.example.com/original"
            }
            val craftedDoc = SettingsBackupDocument(
                schemaVersion = SettingsBackupCodec.CURRENT_SCHEMA_VERSION,
                exportedAtUtc = "2026-12-13T00:00:00Z",
                appVersion = "2.5.0",
                categories = mapOf(
                    SettingsCategory.ADVANCED_STORAGE to mapOf(
                        Prefs.KEY_BUG_UPLOAD_ENDPOINT to TypedPrefValue.StringVal(endpoint),
                    ),
                ),
            )
            val failed = runCatching {
                prefs.importSettingsBackup(craftedDoc, setOf(SettingsCategory.ADVANCED_STORAGE))
            }.isFailure
            assertTrue("Expected importSettingsBackup to reject '$endpoint'", failed)
            assertEquals("https://bugs.example.com/original", prefs.bugUploadEndpoint)
        }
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
        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val expectedRoutinesKey = "${Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES_V2_PREFIX}$agniScope"
        val expectedRulesKey = "${Prefs.KEY_AUTOMATION_RULES_V2_PREFIX}$agniScope"

        val routinesResolved = PrefsKeyRegistry.resolve(expectedRoutinesKey)
        assertNotNull(routinesResolved)
        assertEquals(SettingsCategory.SOCIAL_AO, routinesResolved!!.category)
        assertEquals(PrefValueType.STRING, routinesResolved.valueType)

        val rulesResolved = PrefsKeyRegistry.resolve(expectedRulesKey)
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
            gridScope = agniScope,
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
        assertTrue(expectedRoutinesKey in socialEntries)
        assertTrue(expectedRulesKey in socialEntries)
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
            Prefs.KEY_CHAT_TRANSLATION_AUTO_THREADS_V2_PREFIX,
        )) {
            val resolved = PrefsKeyRegistry.resolve("$prefix$agniScope")
            assertNotNull("Expected $prefix$agniScope to resolve", resolved)
            assertEquals(SettingsCategory.SOCIAL_AO, resolved!!.category)
            assertEquals(PrefValueType.STRING, resolved.valueType)
        }
        for (excludedPrefix in listOf(
            Prefs.KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX,
            Prefs.KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX,
        )) {
            assertTrue("Expected $excludedPrefix$agniScope to be excluded", PrefsKeyRegistry.isExcludedKey("$excludedPrefix$agniScope"))
            assertNull("Expected $excludedPrefix$agniScope to resolve to null", PrefsKeyRegistry.resolve("$excludedPrefix$agniScope"))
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
        val exportedSocialKeys = exported.categories[SettingsCategory.SOCIAL_AO].orEmpty().keys
        assertFalse("RLVa trusted owners must not be exported", exportedSocialKeys.any { it.startsWith(Prefs.KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX) })
        assertFalse("Lovense trusted owners must not be exported", exportedSocialKeys.any { it.startsWith(Prefs.KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX) })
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
        assertTrue(targetPrefs.loadRlvaTrustedOwners(agniScope).isEmpty())
        assertTrue(targetPrefs.loadLovenseTrustedOwners(agniScope).isEmpty())
        assertEquals(setOf("im:$agniOwner"), targetPrefs.loadChatTranslationAutoThreadIds(agniScope))
        assertEquals("M", targetPrefs.loadLastSyncedMaturityRating(agniScope))

        assertEquals(listOf(osgridContact), targetPrefs.loadContacts(osgridScope))
        assertTrue(targetPrefs.loadRlvaTrustedOwners(osgridScope).isEmpty())
        assertTrue(targetPrefs.loadLovenseTrustedOwners(osgridScope).isEmpty())
        assertEquals(setOf("im:$osgridOwner"), targetPrefs.loadChatTranslationAutoThreadIds(osgridScope))
        assertEquals("A", targetPrefs.loadLastSyncedMaturityRating(osgridScope))

        // Legacy backup files with non-security unscoped exact keys must still decode cleanly.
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
                  "chat_translation_auto_threads": { "type": "string", "value": "im:$agniOwner" }
                }
              }
            }
        """.trimIndent()
        val legacyParsed = SettingsBackupCodec.decode(legacyJson)
        assertTrue("Legacy backup with unscoped keys must decode cleanly, got $legacyParsed", legacyParsed is SettingsBackupParseResult.Success)
    }

    @Test
    fun securityCriticalControlsAreExcludedFromBackupDecodeExportAndReset() {
        val backupJson = """
            {
              "schemaVersion": 1,
              "categories": {
                "social_ao": {
                  "rlva_enabled": { "type": "boolean", "value": true },
                  "rlva_owner_verification_mode": { "type": "string", "value": "ALLOW_ALL" }
                },
                "advanced_storage": {
                  "biometric_payment_confirm_enabled": { "type": "boolean", "value": false },
                  "biometric_saved_account_unlock_enabled": { "type": "boolean", "value": false },
                  "bug_auto_upload": { "type": "boolean", "value": true },
                  "bug_upload_endpoint": { "type": "string", "value": "https://example.invalid/bug-ingest" },
                  "mcp_app_functions_enabled": { "type": "boolean", "value": true }
                }
              }
            }
        """.trimIndent()

        assertNull(PrefsKeyRegistry.resolve("biometric_payment_confirm_enabled"))
        assertNull(PrefsKeyRegistry.resolve("rlva_enabled"))
        assertNull(PrefsKeyRegistry.resolve("bug_upload_endpoint"))
        assertNull(PrefsKeyRegistry.resolve("mcp_app_functions_enabled"))
        assertTrue(PrefsKeyRegistry.isExcludedKey("external_routine_intent_enabled"))
        assertNull(PrefsKeyRegistry.resolve("external_routine_intent_enabled"))
        val decodeResult = SettingsBackupCodec.decode(backupJson)
        assertTrue("Expected failure when decoding security-critical keys, got $decodeResult", decodeResult is SettingsBackupParseResult.Failure)
        assertEquals(
            SettingsBackupError.UNKNOWN_OR_FORBIDDEN_KEY,
            (decodeResult as SettingsBackupParseResult.Failure).error,
        )

        val singleKeyPayloads = listOf(
            "social_ao" to """"rlva_trusted_owners": { "type": "string", "value": "aaaaaaaa-0000-0000-0000-000000000001" }""",
            "social_ao" to """"${Prefs.KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX}agni": { "type": "string", "value": "aaaaaaaa-0000-0000-0000-000000000001" }""",
            "social_ao" to """"lovense_enabled": { "type": "boolean", "value": true }""",
            "social_ao" to """"lovense_host": { "type": "string", "value": "192.0.2.10" }""",
            "social_ao" to """"lovense_trusted_owners": { "type": "string", "value": "aaaaaaaa-0000-0000-0000-000000000001" }""",
            "social_ao" to """"${Prefs.KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX}agni": { "type": "string", "value": "aaaaaaaa-0000-0000-0000-000000000001" }""",
            "advanced_storage" to """"biometric_payment_threshold_linden": { "type": "int", "value": 999999 }""",
            "advanced_storage" to """"${Prefs.KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX}agni_alice": { "type": "string", "value": "{}" }""",
            "advanced_storage" to """"mcp_enabled": { "type": "boolean", "value": true }""",
            "advanced_storage" to """"external_routine_intent_enabled": { "type": "boolean", "value": true }""",
            "advanced_storage" to """"mcp_lan_enabled": { "type": "boolean", "value": true }""",
            "advanced_storage" to """"mcp_access_scope": { "type": "string", "value": "REMOTE_PUBLIC" }""",
            "advanced_storage" to """"mcp_public_endpoint_url": { "type": "string", "value": "https://example.invalid/mcp" }""",
            "advanced_storage" to """"mcp_relay_url": { "type": "string", "value": "https://example.invalid/relay" }""",
            "advanced_storage" to """"mcp_tool_permissions": { "type": "string", "value": "{}" }""",
            "advanced_storage" to """"bug_auto_upload": { "type": "boolean", "value": true }""",
            "advanced_storage" to """"bug_upload_endpoint": { "type": "string", "value": "https://example.invalid/bug-ingest" }""",
        )
        for ((categoryWireKey, entryJson) in singleKeyPayloads) {
            val payload = """
                {
                  "schemaVersion": 1,
                  "categories": {
                    "$categoryWireKey": {
                      $entryJson
                    }
                  }
                }
            """.trimIndent()
            val parsed = SettingsBackupCodec.decode(payload)
            assertTrue("Expected decode failure for $entryJson, got $parsed", parsed is SettingsBackupParseResult.Failure)
            assertEquals(
                "Expected UNKNOWN_OR_FORBIDDEN_KEY for $entryJson",
                SettingsBackupError.UNKNOWN_OR_FORBIDDEN_KEY,
                (parsed as SettingsBackupParseResult.Failure).error,
            )
        }

        // Verify export omits and global reset preserves all device-local security controls
        val sp = BackupTestSharedPreferences()
        val securityEntries = linkedMapOf<String, Any>(
            "rlva_enabled" to true,
            "rlva_owner_verification_mode" to "TRUSTED_ONLY",
            "lovense_enabled" to true,
            "lovense_host" to "127.0.0.1",
            Prefs.KEY_BIOMETRIC_PAYMENT_CONFIRM to true,
            Prefs.KEY_BIOMETRIC_PAYMENT_THRESHOLD to 250,
            Prefs.KEY_BIOMETRIC_SAVED_ACCOUNT_UNLOCK to true,
            "${Prefs.KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX}agni_alice" to """{"dailyLimit":500}""",
            "mcp_enabled" to true,
            "mcp_app_functions_enabled" to true,
            "mcp_lan_enabled" to false,
            "bug_auto_upload" to false,
            "bug_upload_endpoint" to "https://bugs.example.invalid/ingest",
        )
        sp.data.putAll(securityEntries)
        val prefs = Prefs(sp)

        val exportedDoc = prefs.exportSettingsBackup(appVersion = "2.5.0")
        val exportedKeys = exportedDoc.categories.values.flatMap { it.keys }.toSet()
        for (key in securityEntries.keys) {
            assertFalse("Security key '$key' must never be exported", key in exportedKeys)
        }

        val _ = prefs.resetSettingsCategories(SettingsCategory.entries.toSet())
        for ((key, value) in securityEntries) {
            assertEquals("Security key '$key' must survive global settings reset", value, sp.data[key])
        }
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

    @Test
    fun gridsNavigationImportResetAndRollbackSynchronizeActiveGridCacheKey() {
        val customGrid = Grid(
            key = "custom:nebula.example.test",
            label = "Nebula Test Grid",
            loginUrl = "https://login.nebula.example.test/",
            destinationsUrl = "https://nebula.example.test/destinations",
        )
        val sourceSp = BackupTestSharedPreferences()
        val sourcePrefs = Prefs(sourceSp)
        val _ = sourcePrefs.addCustomGrid(customGrid)
        sourcePrefs.gridKey = customGrid.key
        val expectedCustomCacheKey = GridCacheKey.fromGrid(customGrid)

        val exported = sourcePrefs.exportSettingsBackup(
            appVersion = "2.5.0",
            categories = setOf(SettingsCategory.GRIDS_NAVIGATION),
            now = Instant.parse("2026-12-17T00:00:00Z"),
        )
        val json = SettingsBackupCodec.encode(exported)
        val parsed = SettingsBackupCodec.decode(json)
        assertTrue("Expected valid backup parse, got $parsed", parsed is SettingsBackupParseResult.Success)
        val decoded = (parsed as SettingsBackupParseResult.Success).document

        val targetSp = BackupTestSharedPreferences()
        val targetPrefs = Prefs(targetSp)
        assertEquals(GridCacheKey.fromGrid(Grid.AGNI), targetPrefs.activeGridCacheKey)

        // Connected-session guard: syncActiveGridCacheKey = false keeps activeGridCacheKey unchanged.
        val connectedImport = targetPrefs.importSettingsBackup(
            document = decoded,
            selectedCategories = setOf(SettingsCategory.GRIDS_NAVIGATION),
            syncActiveGridCacheKey = false,
        )
        assertEquals(customGrid.key, targetPrefs.gridKey)
        assertEquals(
            "Connected-session import must preserve existing activeGridCacheKey",
            GridCacheKey.fromGrid(Grid.AGNI),
            targetPrefs.activeGridCacheKey,
        )

        // Roll back to AGNI and re-import with syncActiveGridCacheKey = true (disconnected path).
        targetPrefs.restoreSettingsRollback(connectedImport.rollbackSnapshot)
        assertEquals(Grid.AGNI.key, targetPrefs.gridKey)
        assertEquals(GridCacheKey.fromGrid(Grid.AGNI), targetPrefs.activeGridCacheKey)

        val _ = targetPrefs.importSettingsBackup(
            document = decoded,
            selectedCategories = setOf(SettingsCategory.GRIDS_NAVIGATION),
        )
        assertEquals(customGrid.key, targetPrefs.gridKey)
        assertEquals(expectedCustomCacheKey, targetPrefs.activeGridCacheKey)

        // Resetting GRIDS_NAVIGATION returns gridKey and activeGridCacheKey to AGNI.
        val resetRollback = targetPrefs.resetSettingsCategories(setOf(SettingsCategory.GRIDS_NAVIGATION))
        assertEquals(Grid.AGNI.key, targetPrefs.gridKey)
        assertEquals(GridCacheKey.fromGrid(Grid.AGNI), targetPrefs.activeGridCacheKey)

        // Rolling back the reset restores the custom grid and its canonical activeGridCacheKey.
        targetPrefs.restoreSettingsRollback(resetRollback)
        assertEquals(customGrid.key, targetPrefs.gridKey)
        assertEquals(expectedCustomCacheKey, targetPrefs.activeGridCacheKey)
    }

    @Test
    fun gridsNavigationRestoreResetAndRollbackSwitchStoredGridAndPreservePerGridBuckets() {
        val sourceSp = BackupTestSharedPreferences()
        val sourcePrefs = Prefs(sourceSp)
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val customGrid = Grid(
            key = "custom:grid.example.test",
            label = "Example Custom Grid",
            loginUrl = "https://login.grid.example.test/",
            destinationsUrl = "",
        )
        val _ = sourcePrefs.addCustomGrid(customGrid)
        sourcePrefs.gridKey = Grid.OSGRID.key
        sourcePrefs.saveLastSyncedMaturityRating("A", osgridScope)
        sourcePrefs.saveLastSyncedMaturityRating("G", agniScope)

        val exported = sourcePrefs.exportSettingsBackup(
            appVersion = "2.5.0",
            categories = setOf(SettingsCategory.GRIDS_NAVIGATION),
            now = Instant.parse("2026-12-17T12:00:00Z"),
        )
        val decoded = (SettingsBackupCodec.decode(SettingsBackupCodec.encode(exported)) as SettingsBackupParseResult.Success).document

        val targetSp = BackupTestSharedPreferences()
        val targetPrefs = Prefs(targetSp)
        assertEquals(Grid.AGNI.key, targetPrefs.gridKey)
        assertEquals(agniScope, targetPrefs.activeGridCacheKey)

        val importResult = targetPrefs.importSettingsBackup(decoded, setOf(SettingsCategory.GRIDS_NAVIGATION))
        assertEquals(Grid.OSGRID.key, targetPrefs.gridKey)
        assertEquals(listOf(customGrid), targetPrefs.loadCustomGrids())
        assertEquals("A", targetPrefs.loadLastSyncedMaturityRating(osgridScope))
        assertEquals("G", targetPrefs.loadLastSyncedMaturityRating(agniScope))

        val resetRollback = targetPrefs.resetSettingsCategories(setOf(SettingsCategory.GRIDS_NAVIGATION))
        assertEquals(Grid.AGNI.key, targetPrefs.gridKey)
        assertTrue(targetPrefs.loadCustomGrids().isEmpty())

        targetPrefs.restoreSettingsRollback(resetRollback)
        assertEquals(Grid.OSGRID.key, targetPrefs.gridKey)
        assertEquals(listOf(customGrid), targetPrefs.loadCustomGrids())

        targetPrefs.restoreSettingsRollback(importResult.rollbackSnapshot)
        assertEquals(Grid.AGNI.key, targetPrefs.gridKey)
        assertTrue(targetPrefs.loadCustomGrids().isEmpty())
    }

    @Test
    fun multiHudStateIsBackedUpRestoredResetAndRolledBackUnderControlsAudio() {
        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
        val avatarId = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val hudItemA = UUID.fromString("aaaaaaaa-1111-1111-1111-111111111111")
        val hudItemB = UUID.fromString("bbbbbbbb-2222-2222-2222-222222222222")

        val expectedAgniKey = "${Prefs.KEY_MULTI_HUD_STATE_PREFIX}${agniScope}_$avatarId"
        val expectedOsgridKey = "${Prefs.KEY_MULTI_HUD_STATE_PREFIX}${osgridScope}_$avatarId"

        val multiHudResolved = PrefsKeyRegistry.resolve(expectedAgniKey)
        assertNotNull(multiHudResolved)
        assertEquals(SettingsCategory.CONTROLS_AUDIO, multiHudResolved!!.category)
        assertEquals(PrefValueType.STRING, multiHudResolved.valueType)

        val chatAiResolved = PrefsKeyRegistry.resolve("${Prefs.KEY_CHAT_AI_OPTOUT_THREADS_V1_PREFIX}$agniScope")
        assertNotNull(chatAiResolved)
        assertEquals(SettingsCategory.SOCIAL_AO, chatAiResolved!!.category)
        assertEquals(PrefValueType.STRING, chatAiResolved.valueType)

        val agniEntries = listOf(
            PersistedHudEntry(HudStableKey.AttachItem(hudItemA), scaleFactor = 1.35f, offsetX = 0.15f, offsetY = -0.05f),
        )
        val osgridEntries = listOf(
            PersistedHudEntry(HudStableKey.ObjectUuid(hudItemB), scaleFactor = 0.75f, hidden = true),
        )
        val agniOptOuts = setOf("im_$avatarId")

        val sourceSp = BackupTestSharedPreferences()
        val sourcePrefs = Prefs(sourceSp)
        sourcePrefs.saveMultiHudState(avatarId, agniEntries, agniScope)
        sourcePrefs.saveMultiHudState(avatarId, osgridEntries, osgridScope)
        sourcePrefs.saveChatAiOptOutThreadIds(agniOptOuts, agniScope)

        val exported = sourcePrefs.exportSettingsBackup(
            appVersion = "2.5.0",
            categories = setOf(SettingsCategory.CONTROLS_AUDIO),
            now = Instant.parse("2026-12-18T12:00:00Z"),
        )
        val json = SettingsBackupCodec.encode(exported)
        val decoded = (SettingsBackupCodec.decode(json) as SettingsBackupParseResult.Success).document
        val controlsEntries = decoded.categories[SettingsCategory.CONTROLS_AUDIO].orEmpty()
        assertTrue(expectedAgniKey in controlsEntries)
        assertTrue(expectedOsgridKey in controlsEntries)
        assertFalse("${Prefs.KEY_CHAT_AI_OPTOUT_THREADS_V1_PREFIX}$agniScope" in controlsEntries)

        val targetSp = BackupTestSharedPreferences()
        val targetPrefs = Prefs(targetSp)
        targetPrefs.saveChatAiOptOutThreadIds(agniOptOuts, agniScope)
        val _ = targetPrefs.importSettingsBackup(decoded, setOf(SettingsCategory.CONTROLS_AUDIO))

        assertEquals(agniEntries, targetPrefs.loadMultiHudState(avatarId, agniScope))
        assertEquals(osgridEntries, targetPrefs.loadMultiHudState(avatarId, osgridScope))

        // Scoped reset of CONTROLS_AUDIO clears multi-HUD overrides while preserving SOCIAL_AO opt-outs.
        val rollback = targetPrefs.resetSettingsCategories(setOf(SettingsCategory.CONTROLS_AUDIO))
        assertTrue(targetPrefs.loadMultiHudState(avatarId, agniScope).isEmpty())
        assertTrue(targetPrefs.loadMultiHudState(avatarId, osgridScope).isEmpty())
        assertEquals(agniOptOuts, targetPrefs.loadChatAiOptOutThreadIds(agniScope))

        // Rollback restores multi-HUD overrides across grids.
        targetPrefs.restoreSettingsRollback(rollback)
        assertEquals(agniEntries, targetPrefs.loadMultiHudState(avatarId, agniScope))
        assertEquals(osgridEntries, targetPrefs.loadMultiHudState(avatarId, osgridScope))
    }
}
