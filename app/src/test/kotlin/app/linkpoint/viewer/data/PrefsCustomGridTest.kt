package app.linkpoint.viewer.data

import android.content.SharedPreferences
import app.linkpoint.core.login.AccountKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.tools.Contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

private class InMemorySharedPreferences : SharedPreferences {
    val data = LinkedHashMap<String, Any?>()
    val getStringCalls = LinkedHashMap<String, Int>()
    var editCalls = 0
    var applyCalls = 0

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
    override fun getString(key: String?, defValue: String?): String? {
        if (key != null) {
            getStringCalls[key] = (getStringCalls[key] ?: 0) + 1
        }
        return (data[key] as? String) ?: defValue
    }

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (data[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = data.containsKey(key)

    override fun edit(): SharedPreferences.Editor {
        editCalls++
        return object : SharedPreferences.Editor {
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
                applyCalls++
                if (clearAll) data.clear()
                for (k in removals) data.remove(k)
                data.putAll(staged)
            }
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}

class PrefsCustomGridTest {

    @Test
    fun customGridsPersistDeduplicateAndResetActiveGridOnDelete() {
        val sp = InMemorySharedPreferences()
        val prefs = Prefs(sp)

        val grid1 = Grid(
            key = LoginClient.customGridKey("http://craft.example.org:8002/", "craft"),
            label = "Craft World",
            loginUrl = "http://craft.example.org:8002/",
            gridInfoUrl = "http://craft.example.org:8002/get_grid_info",
        )
        val grid2 = Grid(
            key = LoginClient.customGridKey("http://metro.example.org:8002/", "metro"),
            label = "Metropolis",
            loginUrl = "http://metro.example.org:8002/",
        )

        prefs.addCustomGrid(grid1)
        prefs.addCustomGrid(grid2)
        prefs.gridKey = grid1.key

        // Seed scoped MFA entries to verify cleanup only touches the deleted custom grid.
        val grid1MfaKey = AccountKey.mfaStorageKey(grid1.key, "Test Resident")
        val grid2MfaKey = AccountKey.mfaStorageKey(grid2.key, "Test Resident")
        val agniMfaKey = AccountKey.mfaStorageKey(Grid.AGNI.key, "Test Resident")
        sp.edit()
            .putString(grid1MfaKey, "enc-1")
            .putString(grid2MfaKey, "enc-2")
            .putString(agniMfaKey, "enc-agni")
            .apply()

        // Reload via fresh Prefs instance over same SharedPreferences.
        val reloaded = Prefs(sp).loadCustomGrids()
        assertEquals(listOf(grid1, grid2), reloaded)

        // Updating label for same loginUrl replaces in place instead of duplicating.
        val updatedGrid1 = grid1.copy(label = "Craft World Updated")
        assertEquals(listOf(grid2, updatedGrid1), prefs.addCustomGrid(updatedGrid1))

        // Deleting a non-selected custom grid preserves current gridKey.
        prefs.removeCustomGrid(grid2.key)
        assertEquals(grid1.key, prefs.gridKey)
        assertFalse(sp.contains(grid2MfaKey))
        assertTrue(sp.contains(grid1MfaKey))

        // Deleting the currently selected custom grid resets gridKey to Agni and removes its MFA keys.
        val remaining = prefs.removeCustomGrid(grid1.key)
        assertTrue(remaining.isEmpty())
        assertEquals(Grid.AGNI.key, prefs.gridKey)
        assertFalse(sp.contains(grid1MfaKey))
        assertTrue(sp.contains(agniMfaKey))
    }

    @Test
    fun cacheLimitUpTo100GbAndSavedPasswordKeysManageCleanly() {
        val sp = InMemorySharedPreferences()
        val prefs = Prefs(sp)

        // Default is 2 GB (2048 MB), and max caps cleanly at 100 GiB (102,400 MB).
        assertEquals(2048, prefs.cacheTotalLimitMb)
        prefs.cacheTotalLimitMb = 102_400
        assertEquals(102_400, prefs.cacheTotalLimitMb)
        prefs.cacheTotalLimitMb = 500_000
        assertEquals(102_400, prefs.cacheTotalLimitMb)
        prefs.cacheTotalLimitMb = 10
        assertEquals(256, prefs.cacheTotalLimitMb)

        prefs.cacheLocationExternal = true
        assertTrue(prefs.cacheLocationExternal)

        // Verify custom grid deletion & clearAllSavedPasswords purge pwd:* without deleting mfa:*.
        val customGrid = Grid(
            key = LoginClient.customGridKey("http://examplegrid.org:8002/", "examplegrid"),
            label = "Example Grid",
            loginUrl = "http://examplegrid.org:8002/",
        )
        prefs.addCustomGrid(customGrid)
        val agniPwd = AccountKey.passwordStorageKey(Grid.AGNI.key, "Test Resident")
        val agniMfa = AccountKey.mfaStorageKey(Grid.AGNI.key, "Test Resident")
        val customPwd = AccountKey.passwordStorageKey(customGrid.key, "Test Resident")
        sp.edit()
            .putString(agniPwd, "cipher-pwd-1")
            .putString(agniMfa, "cipher-mfa-1")
            .putString(customPwd, "cipher-pwd-2")
            .apply()
        assertEquals(2, prefs.savedPasswordCount())

        prefs.removeCustomGrid(customGrid.key)
        assertFalse(sp.contains(customPwd))
        assertEquals(1, prefs.savedPasswordCount())

        prefs.clearAllSavedPasswords()
        assertEquals(0, prefs.savedPasswordCount())
        assertFalse(sp.contains(agniPwd))
        assertTrue(sp.contains(agniMfa))
    }

    @Test
    fun migratedPrefsSettersPersistAndClampValues() {
        val sp = InMemorySharedPreferences()
        val prefs = Prefs(sp)

        prefs.paletteKey = "amber"
        prefs.layoutKey = "pipboy"
        prefs.crtEffectsEnabled = false
        prefs.glassEffectsEnabled = false
        prefs.rememberedName = "Ada Lovelace"
        prefs.remember = false
        prefs.startLocation = "home"
        prefs.localGridEnabled = true
        prefs.localGridShareable = true
        prefs.masterMuted = true
        prefs.masterVolume = 1.5f
        prefs.soundOn = false
        prefs.soundVolume = -0.25f
        prefs.musicOn = false
        prefs.musicVolume = 0.42f
        prefs.mediaOn = false
        prefs.mediaVolume = 2.0f
        prefs.uiSoundsOn = false
        prefs.uiSoundsVolume = 0.35f
        prefs.earsAtCamera = false
        prefs.customMusicUrl = "  https://stream.example.org/live.mp3  "
        prefs.dynamicSkyIbl = false
        prefs.shadowDetail = 99
        prefs.glowOn = false
        prefs.mediaAutoPlayEnable = false
        prefs.mediaTentativeAutoPlay = false
        prefs.customCameraSnapRaw = "15|10|3.5|true"
        prefs.savePasswordEnabled = true
        prefs.setTosAccepted(Grid.AGNI.key, true)
        prefs.setTosAccepted("   ", true)
        prefs.rlvaEnabled = true
        prefs.vramBudgetMb = 4096
        prefs.maxAvatarComplexity = 10_000
        prefs.stereoPreviewEnabled = true
        prefs.gpuSkinningEnabled = false
        prefs.shadowResolutionScale = 3.0f
        prefs.xrIpdMm = 90f
        prefs.xrHeadTrackingEnabled = false
        prefs.inputConfigRaw = "{\"bindings\":[]}"
        prefs.bugAutoCaptureEnabled = false
        prefs.updateSkippedTag = "v2.1.0"
        prefs.updateLastCheckMs = 1_700_000_000_000L
        prefs.bugLastExitTimestampMs = 1_700_000_123_456L

        val contact = Contact(
            id = "00000000-0000-0000-0000-000000000001",
            name = "Test Resident",
            note = "Friend",
            savedAt = 100L,
            updatedAt = 200L,
        )
        prefs.saveContacts(listOf(contact))

        val firstDeviceId = prefs.deviceId
        assertTrue(firstDeviceId.isNotBlank())
        assertEquals(firstDeviceId, Prefs(sp).deviceId)

        val reloaded = Prefs(sp)
        assertEquals("amber", reloaded.paletteKey)
        assertEquals("pipboy", reloaded.layoutKey)
        assertFalse(reloaded.crtEffectsEnabled)
        assertFalse(reloaded.glassEffectsEnabled)
        assertEquals("Ada Lovelace", reloaded.rememberedName)
        assertFalse(reloaded.remember)
        assertEquals("home", reloaded.startLocation)
        assertTrue(reloaded.localGridEnabled)
        assertTrue(reloaded.localGridShareable)
        assertTrue(reloaded.masterMuted)
        assertEquals(1.0f, reloaded.masterVolume, 0.0001f)
        assertFalse(reloaded.soundOn)
        assertEquals(0.0f, reloaded.soundVolume, 0.0001f)
        assertFalse(reloaded.musicOn)
        assertEquals(0.42f, reloaded.musicVolume, 0.0001f)
        assertFalse(reloaded.mediaOn)
        assertEquals(1.0f, reloaded.mediaVolume, 0.0001f)
        assertFalse(reloaded.uiSoundsOn)
        assertEquals(0.35f, reloaded.uiSoundsVolume, 0.0001f)
        assertFalse(reloaded.earsAtCamera)
        assertEquals("https://stream.example.org/live.mp3", reloaded.customMusicUrl)
        assertFalse(reloaded.dynamicSkyIbl)
        assertEquals(2, reloaded.shadowDetail)
        assertFalse(reloaded.glowOn)
        assertFalse(reloaded.mediaAutoPlayEnable)
        assertFalse(reloaded.mediaTentativeAutoPlay)
        assertEquals("15|10|3.5|true", reloaded.customCameraSnapRaw)
        assertTrue(reloaded.savePasswordEnabled)
        assertTrue(reloaded.tosAccepted(Grid.AGNI.key))
        assertFalse(reloaded.tosAccepted("   "))
        assertTrue(reloaded.rlvaEnabled)
        assertEquals(1024, reloaded.vramBudgetMb)
        assertEquals(20_000, reloaded.maxAvatarComplexity)
        assertTrue(reloaded.stereoPreviewEnabled)
        assertFalse(reloaded.gpuSkinningEnabled)
        assertEquals(1.5f, reloaded.shadowResolutionScale, 0.0001f)
        assertEquals(74f, reloaded.xrIpdMm, 0.0001f)
        assertFalse(reloaded.xrHeadTrackingEnabled)
        assertEquals("{\"bindings\":[]}", reloaded.inputConfigRaw)
        assertFalse(reloaded.bugAutoCaptureEnabled)
        assertEquals("v2.1.0", reloaded.updateSkippedTag)
        assertEquals(1_700_000_000_000L, reloaded.updateLastCheckMs)
        assertEquals(1_700_000_123_456L, reloaded.bugLastExitTimestampMs)
        assertEquals(listOf(contact), reloaded.loadContacts())

        prefs.inputConfigRaw = null
        assertNull(reloaded.inputConfigRaw)
    }

    @Test
    fun legacyGridKeyMigratesToLocalAndPersists() {
        val sp = InMemorySharedPreferences()
        sp.data["grid"] = Grid.LEGACY_MOCK_KEY
        val prefs = Prefs(sp)

        assertEquals(Grid.LOCAL.key, prefs.gridKey)
        assertEquals(Grid.LOCAL.key, sp.data["grid"])
        assertEquals(1, sp.editCalls)
        assertEquals(1, sp.applyCalls)
    }

    @Test
    fun secretStoreRemoveWithPrefixSkipsEditWhenEmptyAndRemovesMatches() {
        val sp = InMemorySharedPreferences()
        sp.data["mfa:agni:alice"] = "enc-mfa"
        val store = SecretStore(sp)

        store.removeWithPrefix("pwd:")
        assertEquals(0, sp.editCalls)
        assertEquals(0, sp.applyCalls)
        assertTrue(sp.contains("mfa:agni:alice"))

        sp.data["pwd:agni:alice"] = "enc-pwd-1"
        sp.data["pwd:local:bob"] = "enc-pwd-2"
        store.removeWithPrefix("pwd:")

        assertEquals(1, sp.editCalls)
        assertEquals(1, sp.applyCalls)
        assertFalse(sp.contains("pwd:agni:alice"))
        assertFalse(sp.contains("pwd:local:bob"))
        assertTrue(sp.contains("mfa:agni:alice"))

        store.remove("mfa:agni:alice")
        assertFalse(sp.contains("mfa:agni:alice"))
        assertEquals(2, sp.editCalls)
        assertEquals(2, sp.applyCalls)
    }

    @Test
    fun legacyCustomGridJsonDecodesWithEmptyRecoveryDefaultsAndSanitizesUnsafeUrls() {
        // Legacy serialized JSON from before registerUrl/passwordUrl/helpUrl existed.
        val legacyJson = """
            [
              {
                "key": "custom-legacy-12345678",
                "label": "Legacy Grid",
                "loginUrl": "http://legacy.example.org:8002/",
                "splashUrl": "http://legacy.example.org/welcome",
                "destinationsUrl": "",
                "gridInfoUrl": "http://legacy.example.org:8002/get_grid_info",
                "statusApiUrl": "",
                "termsUrl": ""
              }
            ]
        """.trimIndent()
        val decodedLegacy = Grid.decodeCustomList(legacyJson)
        assertEquals(1, decodedLegacy.size)
        assertEquals("Legacy Grid", decodedLegacy[0].label)
        assertEquals("", decodedLegacy[0].registerUrl)
        assertEquals("", decodedLegacy[0].passwordUrl)
        assertEquals("", decodedLegacy[0].helpUrl)

        // New custom grid with account URLs round-trips cleanly through Prefs.
        val sp = InMemorySharedPreferences()
        val prefs = Prefs(sp)
        val withRecovery = Grid(
            key = LoginClient.customGridKey("https://modern.example.org:8002/", "modern"),
            label = "Modern Grid",
            loginUrl = "https://modern.example.org:8002/",
            registerUrl = "https://modern.example.org/signup",
            passwordUrl = "https://modern.example.org/reset",
            helpUrl = "https://modern.example.org/help",
        )
        prefs.addCustomGrid(withRecovery)
        val reloaded = Prefs(sp).loadCustomGrids()
        assertEquals(listOf(withRecovery), reloaded)

        // Stored JSON with invalid schemes for recovery URLs is stripped on decode.
        val unsafeJson = """
            [
              {
                "key": "custom-unsafe-abcdef01",
                "label": "Unsafe Grid",
                "loginUrl": "https://unsafe.example.org:8002/",
                "registerUrl": "javascript:alert(1)",
                "passwordUrl": "file:///etc/passwd",
                "helpUrl": "ftp://unsafe.example.org/help"
              }
            ]
        """.trimIndent()
        val decodedUnsafe = Grid.decodeCustomList(unsafeJson)
        assertEquals(1, decodedUnsafe.size)
        assertEquals("", decodedUnsafe[0].registerUrl)
        assertEquals("", decodedUnsafe[0].passwordUrl)
        assertEquals("", decodedUnsafe[0].helpUrl)
    }

    @Test
    fun secretStoreCachesKeyHandleAcrossCallsAndEvictsOnFailure() {
        val sp = InMemorySharedPreferences()
        val keyLoads = AtomicInteger(0)
        var failNextPutWithBrokenKey = false
        val validKey: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val brokenKey: SecretKey = SecretKeySpec(byteArrayOf(1, 2, 3), "AES")
        val store = SecretStore(sp, alias = "test_secrets") {
            keyLoads.incrementAndGet()
            if (failNextPutWithBrokenKey) brokenKey else validKey
        }

        store.put("k1", "secret-one")
        store.put("k2", "secret-two")
        assertEquals("secret-one", store.get("k1"))
        assertEquals("secret-two", store.get("k2"))
        assertEquals("SecretKey handle must be cached across repeated put/get calls", 1, keyLoads.get())

        // Corrupt ciphertext forces a decrypt failure, removing the entry and evicting the cached key.
        sp.data["k1"] = "not-valid-base64!!!"
        assertEquals("", store.get("k1"))
        assertFalse(sp.contains("k1"))

        // Next call re-fetches the key handle and recovers cleanly.
        assertEquals("secret-two", store.get("k2"))
        assertEquals("Decrypt failure must evict cached SecretKey so next call re-loads it", 2, keyLoads.get())

        // Trigger a put() failure with an invalid key size and verify eviction + recovery.
        sp.data["k3"] = "not-valid-base64!!!"
        assertEquals("", store.get("k3"))
        failNextPutWithBrokenKey = true
        store.put("k3", "will-fail")
        assertFalse(sp.contains("k3"))
        assertEquals(3, keyLoads.get())

        failNextPutWithBrokenKey = false
        store.put("k3", "recovered-secret")
        assertEquals("recovered-secret", store.get("k3"))
        assertEquals("Encrypt failure must evict cached SecretKey so next put recovers", 4, keyLoads.get())
    }

    @Test
    fun mcpTokenGenerationAndRotationAvoidRedundantDecryptReads() {
        val sp = InMemorySharedPreferences()
        val keyLoads = AtomicInteger(0)
        val validKey: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = SecretStore(sp, alias = "test_mcp_secrets") {
            keyLoads.incrementAndGet()
            validKey
        }
        val prefs = Prefs(sp = sp, secrets = store)

        // First bearer token generation: 1 miss read + 1 put, no post-put re-read.
        val bearer = prefs.mcpBearerToken
        assertTrue(bearer.length >= 22)
        assertEquals(1, sp.getStringCalls[Prefs.MCP_BEARER_TOKEN] ?: 0)
        assertEquals(1, keyLoads.get())

        // First relay token generation: reads MCP_BEARER_TOKEN once, reads MCP_RELAY_TOKEN once (miss),
        // writes relay token once, and returns generated value directly without re-reading either key.
        val relay = prefs.mcpRelayToken
        assertTrue(relay.length >= 22)
        assertNotEquals(bearer, relay)
        assertEquals(2, sp.getStringCalls[Prefs.MCP_BEARER_TOKEN] ?: 0)
        assertEquals(1, sp.getStringCalls[Prefs.MCP_RELAY_TOKEN] ?: 0)
        assertEquals(1, keyLoads.get())

        // Rotating bearer token writes directly without reading or re-decrypting MCP_BEARER_TOKEN.
        val rotatedBearer = prefs.rotateMcpBearerToken()
        assertTrue(rotatedBearer.length >= 22)
        assertNotEquals(bearer, rotatedBearer)
        assertEquals(2, sp.getStringCalls[Prefs.MCP_BEARER_TOKEN] ?: 0)

        // Rotating relay token reads MCP_BEARER_TOKEN once to ensure distinctness, writes relay token,
        // and does not re-decrypt MCP_RELAY_TOKEN.
        val rotatedRelay = prefs.rotateMcpRelayToken()
        assertTrue(rotatedRelay.length >= 22)
        assertNotEquals(relay, rotatedRelay)
        assertNotEquals(rotatedBearer, rotatedRelay)
        assertEquals(3, sp.getStringCalls[Prefs.MCP_BEARER_TOKEN] ?: 0)
        assertEquals(1, sp.getStringCalls[Prefs.MCP_RELAY_TOKEN] ?: 0)

        // A separate Prefs instance over the same SharedPreferences reads the rotated values directly.
        val separatePrefs = Prefs(sp = sp, secrets = SecretStore(sp, alias = "test_mcp_secrets") { validKey })
        assertEquals(rotatedBearer, separatePrefs.mcpBearerToken)
        assertEquals(rotatedRelay, separatePrefs.mcpRelayToken)
    }

    @Test
    fun removeCustomGridPurgesOnlyTargetGridSpendGuardrails() {
        val sp = InMemorySharedPreferences()
        val prefs = Prefs(sp)

        val grid1 = Grid(
            key = LoginClient.customGridKey("http://craft.example.org:8002/", "craft"),
            label = "Craft World",
            loginUrl = "http://craft.example.org:8002/",
        )
        val grid2 = Grid(
            key = LoginClient.customGridKey("http://metro.example.org:8002/", "metro"),
            label = "Metropolis",
            loginUrl = "http://metro.example.org:8002/",
        )
        prefs.addCustomGrid(grid1)
        prefs.addCustomGrid(grid2)

        val grid1AliceScope = prefs.canonicalAccountScope(grid1.key, "Alice Resident")
        val grid1BobScope = prefs.canonicalAccountScope(grid1.key, "Bob Resident")
        val grid2AliceScope = prefs.canonicalAccountScope(grid2.key, "Alice Resident")
        val agniAliceScope = prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")

        val grid1Config = LindenSpendGuardrailConfig(dailyCapLinden = 250, mode = SpendGuardrailMode.HARD_BLOCK)
        val grid2Config = LindenSpendGuardrailConfig(dailyCapLinden = 500, mode = SpendGuardrailMode.SOFT_WARNING)
        val agniConfig = LindenSpendGuardrailConfig(dailyCapLinden = 1000, mode = SpendGuardrailMode.HARD_BLOCK)

        prefs.saveLindenSpendGuardrails(grid1AliceScope, grid1Config)
        prefs.saveLindenSpendGuardrails(grid1BobScope, grid1Config)
        prefs.saveLindenSpendGuardrails(grid2AliceScope, grid2Config)
        prefs.saveLindenSpendGuardrails(agniAliceScope, agniConfig)

        prefs.removeCustomGrid(grid1.key)

        assertFalse(sp.contains("${Prefs.KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX}$grid1AliceScope"))
        assertFalse(sp.contains("${Prefs.KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX}$grid1BobScope"))
        assertEquals(LindenSpendGuardrailConfig(), prefs.loadLindenSpendGuardrails(grid1AliceScope))
        assertEquals(LindenSpendGuardrailConfig(), prefs.loadLindenSpendGuardrails(grid1BobScope))

        assertTrue(sp.contains("${Prefs.KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX}$grid2AliceScope"))
        assertTrue(sp.contains("${Prefs.KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX}$agniAliceScope"))
        assertEquals(grid2Config, prefs.loadLindenSpendGuardrails(grid2AliceScope))
        assertEquals(agniConfig, prefs.loadLindenSpendGuardrails(agniAliceScope))
    }

    @Test
    fun removeSavedAccountPurgesOnlyTargetAccountSpendGuardrails() {
        val sp = InMemorySharedPreferences()
        val prefs = Prefs(sp)

        val customGrid = Grid(
            key = LoginClient.customGridKey("http://craft.example.org:8002/", "craft"),
            label = "Craft World",
            loginUrl = "http://craft.example.org:8002/",
        )
        prefs.addCustomGrid(customGrid)

        prefs.upsertSavedAccount(SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident"))
        prefs.upsertSavedAccount(SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Bob Resident"))
        prefs.upsertSavedAccount(SavedAccountProfile(customGrid.key, customGrid.label, "Alice Resident"))

        val agniAliceScope = prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
        val agniBobScope = prefs.canonicalAccountScope(Grid.AGNI.key, "Bob Resident")
        val customAliceScope = prefs.canonicalAccountScope(customGrid.key, "Alice Resident")

        val aliceAgniConfig = LindenSpendGuardrailConfig(dailyCapLinden = 300, mode = SpendGuardrailMode.HARD_BLOCK)
        val bobAgniConfig = LindenSpendGuardrailConfig(dailyCapLinden = 600, mode = SpendGuardrailMode.SOFT_WARNING)
        val aliceCustomConfig = LindenSpendGuardrailConfig(dailyCapLinden = 900, mode = SpendGuardrailMode.HARD_BLOCK)

        prefs.saveLindenSpendGuardrails(agniAliceScope, aliceAgniConfig)
        prefs.saveLindenSpendGuardrails(agniBobScope, bobAgniConfig)
        prefs.saveLindenSpendGuardrails(customAliceScope, aliceCustomConfig)

        prefs.removeSavedAccount(Grid.AGNI.key, "Alice Resident")

        assertFalse(sp.contains("${Prefs.KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX}$agniAliceScope"))
        assertEquals(LindenSpendGuardrailConfig(), prefs.loadLindenSpendGuardrails(agniAliceScope))
        assertEquals(bobAgniConfig, prefs.loadLindenSpendGuardrails(agniBobScope))
        assertEquals(aliceCustomConfig, prefs.loadLindenSpendGuardrails(customAliceScope))

        prefs.removeSavedAccount(customGrid.key, "Alice Resident")

        assertFalse(sp.contains("${Prefs.KEY_LINDEN_SPEND_GUARDRAILS_V1_PREFIX}$customAliceScope"))
        assertEquals(LindenSpendGuardrailConfig(), prefs.loadLindenSpendGuardrails(customAliceScope))
        assertEquals(bobAgniConfig, prefs.loadLindenSpendGuardrails(agniBobScope))
    }
}
