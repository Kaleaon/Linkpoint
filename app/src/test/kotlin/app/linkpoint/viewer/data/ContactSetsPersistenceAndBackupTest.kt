package app.linkpoint.viewer.data

import android.content.SharedPreferences
import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.core.tools.ContactSets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

private class ContactSetsTestSharedPreferences : SharedPreferences {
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

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}

class ContactSetsPersistenceAndBackupTest {
    private val aliceId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val bobId = UUID.fromString("22222222-2222-2222-2222-222222222222")

    @Test
    fun perAccountIsolationKeepsAvatarsSeparate() {
        val sp = ContactSetsTestSharedPreferences()
        val prefs = Prefs(sp)

        val accountA = prefs.canonicalAccountScope("agni", "Jane Resident")
        val accountB = prefs.canonicalAccountScope("agni", "Alt Avatar")

        val stateA = ContactSets.setAlias(
            ContactSets.createSet(
                state = ContactSetState.EMPTY,
                name = "Close Friends",
                colorArgb = 0xFF2E7D32L,
                notifyPresence = true,
                memberIds = listOf(aliceId),
                id = "close",
                now = 100L,
            ),
            aliceId,
            "Bestie",
        )
        val stateB = ContactSets.createSet(
            state = ContactSetState.EMPTY,
            name = "Club Staff",
            colorArgb = 0xFF1565C0L,
            notifyPresence = false,
            memberIds = listOf(bobId),
            id = "staff",
            now = 200L,
        )

        prefs.saveContactSets(accountA, stateA)
        prefs.saveContactSets(accountB, stateB)

        assertEquals(stateA, prefs.loadContactSets(accountA))
        assertEquals(stateB, prefs.loadContactSets(accountB))

        // Removing saved account A cleans up A's Contact Sets without touching B's.
        val _ = prefs.removeSavedAccount("agni", "Jane Resident")
        assertEquals(ContactSetState.EMPTY, prefs.loadContactSets(accountA))
        assertEquals(stateB, prefs.loadContactSets(accountB))
    }

    @Test
    fun socialAoExportResetAndRestoreRoundTripsContactSets() {
        val sourceSp = ContactSetsTestSharedPreferences()
        val sourcePrefs = Prefs(sourceSp)
        val accountScope = sourcePrefs.canonicalAccountScope("agni", "Jane Resident")

        val expected = ContactSets.setAlias(
            ContactSets.createSet(
                state = ContactSetState.EMPTY,
                name = "VIP Crew",
                colorArgb = 0xFF6A1B9AL,
                notifyPresence = false,
                sortByOnline = false,
                memberIds = listOf(aliceId, bobId),
                id = "vip",
                now = 1234L,
            ),
            aliceId,
            "Captain Ali",
        )
        sourcePrefs.saveContactSets(accountScope, expected)

        val resolvedSpec = PrefsKeyRegistry.resolve("${Prefs.KEY_CONTACT_SETS_V1_PREFIX}$accountScope")
        assertNotNull(resolvedSpec)
        assertEquals(SettingsCategory.SOCIAL_AO, resolvedSpec?.category)
        assertEquals(PrefValueType.STRING, resolvedSpec?.valueType)

        // Export -> encode -> decode
        val exported = sourcePrefs.exportSettingsBackup(appVersion = "2.6.0")
        val json = SettingsBackupCodec.encode(exported)
        val parsed = SettingsBackupCodec.decode(json)
        assertTrue("Expected backup parse success, got $parsed", parsed is SettingsBackupParseResult.Success)
        val decoded = (parsed as SettingsBackupParseResult.Success).document

        // Reset SOCIAL_AO on source clears Contact Sets
        val _ = sourcePrefs.resetSettingsCategories(setOf(SettingsCategory.SOCIAL_AO))
        assertEquals(ContactSetState.EMPTY, sourcePrefs.loadContactSets(accountScope))

        // Restore into source (and into fresh target) restores Contact Sets cleanly
        val importResult = sourcePrefs.importSettingsBackup(
            document = decoded,
            selectedCategories = setOf(SettingsCategory.SOCIAL_AO),
        )
        assertTrue(importResult.appliedEntryCount >= 1)
        assertEquals(expected, sourcePrefs.loadContactSets(accountScope))
    }
}
