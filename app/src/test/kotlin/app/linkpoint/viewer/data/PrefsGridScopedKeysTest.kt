package app.linkpoint.viewer.data

import android.content.SharedPreferences
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.Contacts
import app.linkpoint.core.tools.LovenseEngine
import app.linkpoint.core.tools.LovenseStandardApiClient
import app.linkpoint.core.tools.RlvaEngine
import app.linkpoint.core.tools.RlvaOwnerVerificationMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

private class GridScopedTestSharedPreferences : SharedPreferences {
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

class PrefsGridScopedKeysTest {

    @Test
    fun fiveGridScopedPrefsIsolateAcrossGridsAndEnforceRlvaAndLovenseAuthorization() {
        val sp = GridScopedTestSharedPreferences()
        val prefs = Prefs(sp)
        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
        val agentId = UUID.fromString("10000000-0000-0000-0000-000000000001")
        val trustedOwnerOnOsgrid = UUID.fromString("20000000-0000-0000-0000-000000000002")
        val objectId = UUID.fromString("30000000-0000-0000-0000-000000000003")

        val osgridContact = Contact(
            id = trustedOwnerOnOsgrid.toString(),
            name = "OpenSim Friend",
            note = "OSgrid",
            savedAt = 100L,
            updatedAt = 100L,
        )
        val agniContact = Contact(
            id = "40000000-0000-0000-0000-000000000004",
            name = "Agni Friend",
            note = "Second Life",
            savedAt = 200L,
            updatedAt = 200L,
        )

        // Configure shared global settings plus OSgrid-scoped data.
        prefs.rlvaEnabled = true
        prefs.rlvaOwnerVerificationMode = RlvaOwnerVerificationMode.TRUSTED_OWNERS
        prefs.lovenseEnabled = true
        prefs.lovenseHost = "127.0.0.1"
        prefs.lovenseHttpPort = 20010
        prefs.chatTranslationTargetLanguage = "fr"

        prefs.activeGridCacheKey = osgridScope
        prefs.saveContacts(listOf(osgridContact))
        prefs.saveRlvaTrustedOwners(setOf(trustedOwnerOnOsgrid))
        prefs.saveLovenseTrustedOwners(setOf(trustedOwnerOnOsgrid))
        prefs.chatTranslationAutoThreadIds = setOf("im:$trustedOwnerOnOsgrid")
        prefs.lastSyncedMaturityRating = "A"

        // Switch to Second Life (Agni): none of OSgrid's five keys may bleed through.
        prefs.activeGridCacheKey = agniScope
        assertTrue(prefs.loadContacts().isEmpty())
        assertTrue(prefs.loadRlvaTrustedOwners().isEmpty())
        assertTrue(prefs.loadLovenseTrustedOwners().isEmpty())
        assertTrue(prefs.loadLovenseConfig().trustedOwners.isEmpty())
        assertTrue(prefs.chatTranslationAutoThreadIds.isEmpty())
        assertEquals("", prefs.lastSyncedMaturityRating)

        // Global preferences remain shared across grids.
        assertTrue(prefs.rlvaEnabled)
        assertEquals(RlvaOwnerVerificationMode.TRUSTED_OWNERS, prefs.rlvaOwnerVerificationMode)
        assertTrue(prefs.lovenseEnabled)
        assertEquals("127.0.0.1", prefs.lovenseHost)
        assertEquals(20010, prefs.lovenseHttpPort)
        assertEquals("fr", prefs.chatTranslationTargetLanguage)

        // Save distinct Agni values and verify both grids stay isolated.
        prefs.saveContacts(listOf(agniContact))
        prefs.chatTranslationAutoThreadIds = setOf("group:50000000-0000-0000-0000-000000000005")
        prefs.lastSyncedMaturityRating = "M"

        assertEquals(listOf(osgridContact), prefs.loadContacts(osgridScope))
        assertEquals(listOf(agniContact), prefs.loadContacts(agniScope))
        assertEquals(setOf(trustedOwnerOnOsgrid), prefs.loadRlvaTrustedOwners(osgridScope))
        assertTrue(prefs.loadRlvaTrustedOwners(agniScope).isEmpty())
        assertEquals(setOf(trustedOwnerOnOsgrid), prefs.loadLovenseTrustedOwners(osgridScope))
        assertTrue(prefs.loadLovenseTrustedOwners(agniScope).isEmpty())
        assertEquals(setOf("im:$trustedOwnerOnOsgrid"), prefs.loadChatTranslationAutoThreadIds(osgridScope))
        assertEquals(setOf("group:50000000-0000-0000-0000-000000000005"), prefs.loadChatTranslationAutoThreadIds(agniScope))
        assertEquals("A", prefs.loadLastSyncedMaturityRating(osgridScope))
        assertEquals("M", prefs.loadLastSyncedMaturityRating(agniScope))

        // Verify RlvaEngine rejects OSgrid trusted owner after switching to Agni's trust list.
        val rlvaEngine = RlvaEngine(enabled = true)
        rlvaEngine.ownerVerificationMode = RlvaOwnerVerificationMode.TRUSTED_OWNERS
        rlvaEngine.setTrustedOwners(prefs.loadRlvaTrustedOwners(osgridScope))
        assertTrue(rlvaEngine.isAuthorizedOwner(trustedOwnerOnOsgrid, agentId))
        rlvaEngine.setTrustedOwners(prefs.loadRlvaTrustedOwners(agniScope))
        assertFalse(rlvaEngine.isAuthorizedOwner(trustedOwnerOnOsgrid, agentId))

        // Verify LovenseEngine approves OSgrid trusted owner on OSgrid, then requires consent on Agni.
        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, """{"code":200,"type":"ok"}""".toByteArray())

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, """{"code":200,"type":"ok"}""".toByteArray())
        }
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val lovenseEngine = LovenseEngine(LovenseStandardApiClient(fakeHttp), engineScope)
            lovenseEngine.updateConfig(prefs.loadLovenseConfig(osgridScope))
            assertTrue(
                lovenseEngine.handleOwnerSay(
                    objectId = objectId,
                    objectName = "Haptic Controller",
                    ownerId = trustedOwnerOnOsgrid,
                    ownerName = "OpenSim Friend",
                    rawMessage = """{"command":"Function","action":"Vibrate:5","timeSec":1}""",
                ),
            )
            assertTrue(
                "Trusted owner on OSgrid should be approved without prompting",
                lovenseEngine.status.value.pendingPrompts.isEmpty(),
            )

            lovenseEngine.updateConfig(prefs.loadLovenseConfig(agniScope))
            assertTrue(
                lovenseEngine.handleOwnerSay(
                    objectId = objectId,
                    objectName = "Haptic Controller",
                    ownerId = trustedOwnerOnOsgrid,
                    ownerName = "OpenSim Friend",
                    rawMessage = """{"command":"Function","action":"Vibrate:5","timeSec":1}""",
                ),
            )
            assertEquals(
                "OSgrid owner must not be trusted on Agni and must trigger consent prompt",
                1,
                lovenseEngine.status.value.pendingPrompts.size,
            )
        } finally {
            engineScope.cancel()
        }
    }

    @Test
    fun legacyUnscopedFiveKeysMigrateOnceToActiveGridAndDeleteLegacyKeys() {
        val sp = GridScopedTestSharedPreferences()
        val legacyOwner = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444")
        val legacyLovenseOwner = UUID.fromString("bbbbbbbb-1111-2222-3333-444444444444")
        val legacyContact = Contact(
            id = legacyOwner.toString(),
            name = "Legacy Contact",
            note = "Migrated",
            savedAt = 10L,
            updatedAt = 20L,
        )
        sp.data["contacts"] = Contacts.encode(listOf(legacyContact))
        sp.data["rlva_trusted_owners"] = legacyOwner.toString()
        sp.data["lovense_trusted_owners"] = legacyLovenseOwner.toString()
        sp.data["chat_translation_auto_threads"] = "im:$legacyOwner"
        sp.data["account_maturity_rating"] = "M"

        val prefs = Prefs(sp)
        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
        prefs.activeGridCacheKey = agniScope

        // Reading on the active grid migrates each legacy key once and removes the global legacy key.
        assertEquals(listOf(legacyContact), prefs.loadContacts())
        assertEquals(setOf(legacyOwner), prefs.loadRlvaTrustedOwners())
        assertEquals(setOf(legacyLovenseOwner), prefs.loadLovenseTrustedOwners())
        assertEquals(setOf("im:$legacyOwner"), prefs.chatTranslationAutoThreadIds)
        assertEquals("M", prefs.lastSyncedMaturityRating)

        assertFalse(sp.contains("contacts"))
        assertFalse(sp.contains("rlva_trusted_owners"))
        assertFalse(sp.contains("lovense_trusted_owners"))
        assertFalse(sp.contains("chat_translation_auto_threads"))
        assertFalse(sp.contains("account_maturity_rating"))

        assertTrue(sp.contains("${Prefs.KEY_CONTACTS_V2_PREFIX}$agniScope"))
        assertTrue(sp.contains("${Prefs.KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX}$agniScope"))
        assertTrue(sp.contains("${Prefs.KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX}$agniScope"))
        assertTrue(sp.contains("${Prefs.KEY_CHAT_TRANSLATION_AUTO_THREADS_V2_PREFIX}$agniScope"))
        assertTrue(sp.contains("${Prefs.KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX}$agniScope"))

        // Switching to a second grid must never inherit migrated legacy values.
        prefs.activeGridCacheKey = osgridScope
        assertTrue(prefs.loadContacts().isEmpty())
        assertTrue(prefs.loadRlvaTrustedOwners().isEmpty())
        assertTrue(prefs.loadLovenseTrustedOwners().isEmpty())
        assertTrue(prefs.chatTranslationAutoThreadIds.isEmpty())
        assertEquals("", prefs.lastSyncedMaturityRating)
    }

    @Test
    fun removeCustomGridPurgesAllFiveScopedKeysWithoutTouchingOtherGrids() {
        val sp = GridScopedTestSharedPreferences()
        val prefs = Prefs(sp)
        val customGrid = Grid(
            key = "custom-purge-five",
            label = "Purge Five Grid",
            loginUrl = "http://purgefive.example:8002/",
        )
        prefs.addCustomGrid(customGrid)
        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val customScope = GridCacheKey.fromGrid(customGrid)

        val agniOwner = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val customOwner = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val agniContact = Contact(id = agniOwner.toString(), name = "Agni User", note = "", savedAt = 1L, updatedAt = 1L)
        val customContact = Contact(id = customOwner.toString(), name = "Custom User", note = "", savedAt = 2L, updatedAt = 2L)

        prefs.saveContacts(listOf(agniContact), agniScope)
        prefs.saveRlvaTrustedOwners(setOf(agniOwner), agniScope)
        prefs.saveLovenseTrustedOwners(setOf(agniOwner), agniScope)
        prefs.saveChatTranslationAutoThreadIds(setOf("im:$agniOwner"), agniScope)
        prefs.saveLastSyncedMaturityRating("M", agniScope)

        prefs.saveContacts(listOf(customContact), customGrid.key)
        prefs.saveRlvaTrustedOwners(setOf(customOwner), customGrid.key)
        prefs.saveLovenseTrustedOwners(setOf(customOwner), customGrid.key)
        prefs.saveChatTranslationAutoThreadIds(setOf("im:$customOwner"), customGrid.key)
        prefs.saveLastSyncedMaturityRating("A", customGrid.key)

        val _ = prefs.removeCustomGrid(customGrid.key)

        assertFalse(sp.contains("${Prefs.KEY_CONTACTS_V2_PREFIX}$customScope"))
        assertFalse(sp.contains("${Prefs.KEY_RLVA_TRUSTED_OWNERS_V2_PREFIX}$customScope"))
        assertFalse(sp.contains("${Prefs.KEY_LOVENSE_TRUSTED_OWNERS_V2_PREFIX}$customScope"))
        assertFalse(sp.contains("${Prefs.KEY_CHAT_TRANSLATION_AUTO_THREADS_V2_PREFIX}$customScope"))
        assertFalse(sp.contains("${Prefs.KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX}$customScope"))
        assertTrue(prefs.loadContacts(customScope).isEmpty())
        assertTrue(prefs.loadRlvaTrustedOwners(customScope).isEmpty())
        assertTrue(prefs.loadLovenseTrustedOwners(customScope).isEmpty())
        assertTrue(prefs.loadChatTranslationAutoThreadIds(customScope).isEmpty())
        assertEquals("", prefs.loadLastSyncedMaturityRating(customScope))

        // Agni data remains completely intact.
        assertEquals(listOf(agniContact), prefs.loadContacts(agniScope))
        assertEquals(setOf(agniOwner), prefs.loadRlvaTrustedOwners(agniScope))
        assertEquals(setOf(agniOwner), prefs.loadLovenseTrustedOwners(agniScope))
        assertEquals(setOf("im:$agniOwner"), prefs.loadChatTranslationAutoThreadIds(agniScope))
        assertEquals("M", prefs.loadLastSyncedMaturityRating(agniScope))
    }

    @Test
    fun clearGridSessionCachesPurgesOnlyMaturityRatingForTargetGridAndPreservesUserAuthoredPrefs() {
        val sp = GridScopedTestSharedPreferences()
        val prefs = Prefs(sp)
        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
        val agniOwner = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val osgridOwner = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val agniContact = Contact(id = agniOwner.toString(), name = "Agni User", note = "", savedAt = 1L, updatedAt = 1L)
        val osgridContact = Contact(id = osgridOwner.toString(), name = "OSgrid User", note = "", savedAt = 2L, updatedAt = 2L)

        prefs.saveContacts(listOf(agniContact), agniScope)
        prefs.saveRlvaTrustedOwners(setOf(agniOwner), agniScope)
        prefs.saveLovenseTrustedOwners(setOf(agniOwner), agniScope)
        prefs.saveChatTranslationAutoThreadIds(setOf("im:$agniOwner"), agniScope)
        prefs.saveLastSyncedMaturityRating("A", agniScope)

        prefs.saveContacts(listOf(osgridContact), osgridScope)
        prefs.saveRlvaTrustedOwners(setOf(osgridOwner), osgridScope)
        prefs.saveLovenseTrustedOwners(setOf(osgridOwner), osgridScope)
        prefs.saveChatTranslationAutoThreadIds(setOf("im:$osgridOwner"), osgridScope)
        prefs.saveLastSyncedMaturityRating("M", osgridScope)

        prefs.clearGridSessionCaches(agniScope)

        // Target grid's ephemeral maturity rating is cleared; user-authored prefs are preserved.
        assertFalse(sp.contains("${Prefs.KEY_ACCOUNT_MATURITY_RATING_V2_PREFIX}$agniScope"))
        assertEquals("", prefs.loadLastSyncedMaturityRating(agniScope))
        assertEquals(listOf(agniContact), prefs.loadContacts(agniScope))
        assertEquals(setOf(agniOwner), prefs.loadRlvaTrustedOwners(agniScope))
        assertEquals(setOf(agniOwner), prefs.loadLovenseTrustedOwners(agniScope))
        assertEquals(setOf("im:$agniOwner"), prefs.loadChatTranslationAutoThreadIds(agniScope))

        // Other grid's maturity rating and user-authored prefs remain untouched.
        assertEquals("M", prefs.loadLastSyncedMaturityRating(osgridScope))
        assertEquals(listOf(osgridContact), prefs.loadContacts(osgridScope))
        assertEquals(setOf(osgridOwner), prefs.loadRlvaTrustedOwners(osgridScope))
        assertEquals(setOf(osgridOwner), prefs.loadLovenseTrustedOwners(osgridScope))
        assertEquals(setOf("im:$osgridOwner"), prefs.loadChatTranslationAutoThreadIds(osgridScope))
    }

    @Test
    fun automationRoutinesAndRulesMigrateFromV1IsolatePerGridAndPurgeOnCustomGridRemoval() {
        val sp = GridScopedTestSharedPreferences()
        val legacyRoutine = app.linkpoint.core.mcp.QuickRoutine(
            id = "legacy_club",
            name = "Legacy Club",
            summary = "Legacy routine",
            icon = app.linkpoint.core.mcp.QuickRoutineIcon.AUTO_AWESOME,
            steps = listOf(app.linkpoint.core.mcp.AutomationStepBuilders.aoSetStep("Dance AO")),
            isBuiltIn = false,
        )
        val legacyRule = app.linkpoint.core.mcp.AutomationRule(
            id = "legacy_rule",
            name = "Legacy Welcome",
            routineId = "legacy_club",
            triggerType = app.linkpoint.core.mcp.AutomationTriggerType.REGION_ENTER,
            matchValue = "Welcome",
            enabled = true,
        )
        sp.data[Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES] =
            app.linkpoint.core.mcp.AutomationStorageCodec.encodeCustomRoutines(listOf(legacyRoutine))
        sp.data[Prefs.KEY_AUTOMATION_RULES] =
            app.linkpoint.core.mcp.AutomationStorageCodec.encodeRules(listOf(legacyRule))

        val prefs = Prefs(sp)
        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val customGrid = Grid(
            key = "custom-auto-grid",
            label = "Custom Auto Grid",
            loginUrl = "http://auto.example:8002/",
        )
        val _ = prefs.addCustomGrid(customGrid)
        val customScope = GridCacheKey.fromGrid(customGrid)

        // First read on Agni migrates v1 legacy keys to v2 Agni keys and stamps gridScope on rules.
        prefs.activeGridCacheKey = agniScope
        assertEquals(listOf(legacyRoutine), prefs.loadCustomRoutines())
        val migratedRules = prefs.loadAutomationRules()
        assertEquals(1, migratedRules?.size)
        assertEquals(agniScope, migratedRules?.single()?.gridScope)
        assertFalse(sp.contains(Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES))
        assertFalse(sp.contains(Prefs.KEY_AUTOMATION_RULES))
        assertTrue(sp.contains("${Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES_V2_PREFIX}$agniScope"))
        assertTrue(sp.contains("${Prefs.KEY_AUTOMATION_RULES_V2_PREFIX}$agniScope"))

        // Switching to custom grid does not inherit Agni's routines or rules.
        prefs.activeGridCacheKey = customScope
        assertTrue(prefs.loadCustomRoutines().isEmpty())
        assertEquals(null, prefs.loadAutomationRules())

        // Saving custom-grid automation keeps both grids isolated.
        val customRoutine = legacyRoutine.copy(id = "custom_grid_routine", name = "OpenSim Routine")
        val customRule = legacyRule.copy(id = "custom_grid_rule", routineId = "custom_grid_routine", gridScope = customScope)
        prefs.saveCustomRoutines(listOf(customRoutine), customScope)
        prefs.saveAutomationRules(listOf(customRule), customScope)
        assertEquals(listOf(customRoutine), prefs.loadCustomRoutines(customScope))
        assertEquals(listOf(customRule), prefs.loadAutomationRules(customScope))
        assertEquals(listOf(legacyRoutine), prefs.loadCustomRoutines(agniScope))

        // Removing custom grid purges its v2 automation keys while preserving Agni's keys.
        val _ = prefs.removeCustomGrid(customGrid.key)
        assertFalse(sp.contains("${Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES_V2_PREFIX}$customScope"))
        assertFalse(sp.contains("${Prefs.KEY_AUTOMATION_RULES_V2_PREFIX}$customScope"))
        assertTrue(prefs.loadCustomRoutines(customScope).isEmpty())
        assertEquals(null, prefs.loadAutomationRules(customScope))
        assertEquals(listOf(legacyRoutine), prefs.loadCustomRoutines(agniScope))
        assertEquals(1, prefs.loadAutomationRules(agniScope)?.size)
    }
}
