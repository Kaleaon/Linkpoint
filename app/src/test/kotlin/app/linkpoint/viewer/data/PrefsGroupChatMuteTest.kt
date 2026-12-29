package app.linkpoint.viewer.data

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

private class GroupMuteInMemoryPrefs : SharedPreferences {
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
                val _ = removals.add(key)
            } else {
                val _ = removals.remove(key)
                staged[key] = value
            }
        }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (values == null) {
                val _ = removals.add(key)
            } else {
                val _ = removals.remove(key)
                staged[key] = values.toSet()
            }
        }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
            val _ = removals.remove(key)
            staged[key] = value
        }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
            val _ = removals.remove(key)
            staged[key] = value
        }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
            val _ = removals.remove(key)
            staged[key] = value
        }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
            val _ = removals.remove(key)
            staged[key] = value
        }

        override fun remove(key: String): SharedPreferences.Editor = apply {
            val _ = staged.remove(key)
            val _ = removals.add(key)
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
            for (k in removals) {
                val _ = data.remove(k)
            }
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

class PrefsGroupChatMuteTest {

    @Test
    fun prefsRoundTripPersistsIndefiniteAndTimedSnoozesAndPrunesExpired() {
        val sp = GroupMuteInMemoryPrefs()
        val prefs = Prefs(sp)
        val now = 1_700_000_000_000L
        val indefiniteGroup = UUID.randomUUID()
        val snoozedGroup = UUID.randomUUID()
        val expiredGroup = UUID.randomUUID()

        prefs.saveGroupChatMuteRules(
            rules = mapOf(
                indefiniteGroup to PersistedGroupSilence.Indefinite,
                snoozedGroup to PersistedGroupSilence.SnoozedUntil(now + 3_600_000L),
                expiredGroup to PersistedGroupSilence.SnoozedUntil(now - 1_000L),
            ),
            nowMs = now,
        )

        val reloaded = Prefs(sp)
        val loadedAtNow = reloaded.loadGroupChatMuteRules(nowMs = now)
        assertEquals(PersistedGroupSilence.Indefinite, loadedAtNow[indefiniteGroup])
        assertEquals(PersistedGroupSilence.SnoozedUntil(now + 3_600_000L), loadedAtNow[snoozedGroup])
        assertNull("Expired entry must be pruned on write", loadedAtNow[expiredGroup])

        // Advance wall-clock past timed snooze expiry: lazy prune on read drops timed snooze, keeps indefinite.
        val afterExpiry = reloaded.loadGroupChatMuteRules(nowMs = now + 3_600_000L)
        assertEquals(mapOf(indefiniteGroup to PersistedGroupSilence.Indefinite), afterExpiry)
        val rawStored = sp.getString("${Prefs.KEY_GROUP_CHAT_MUTE_RULES_PREFIX}${prefs.activeGridCacheKey}", null)
        assertEquals("$indefiniteGroup=indefinite", rawStored)
    }

    @Test
    fun codecIgnoresMalformedEntriesAndEmptyMapRemovesKey() {
        val validGroup = UUID.randomUUID()
        val decoded = GroupChatSilenceCodec.decode(
            "not-a-uuid=indefinite, $validGroup=indefinite, $validGroup=notanumber, =12345, ${UUID.randomUUID()}=-5",
            nowMs = 1_000L,
        )
        assertEquals(mapOf(validGroup to PersistedGroupSilence.Indefinite), decoded)

        val sp = GroupMuteInMemoryPrefs()
        val prefs = Prefs(sp)
        prefs.saveGroupChatMuteRules(mapOf(validGroup to PersistedGroupSilence.Indefinite), nowMs = 1_000L)
        val key = "${Prefs.KEY_GROUP_CHAT_MUTE_RULES_PREFIX}${prefs.activeGridCacheKey}"
        assertTrue(sp.contains(key))
        prefs.saveGroupChatMuteRules(emptyMap(), nowMs = 1_000L)
        assertFalse("Saving empty map must remove the preference key", sp.contains(key))
    }

    @Test
    fun prefsKeyRegistryResolvesGroupChatMuteKeyUnderSocialAo() {
        val key = "${Prefs.KEY_GROUP_CHAT_MUTE_RULES_PREFIX}agni"
        val resolved = PrefsKeyRegistry.resolve(key)
        assertNotNull("Per-group mute key must be allowlisted in PrefsKeyRegistry", resolved)
        assertEquals(SettingsCategory.SOCIAL_AO, resolved!!.category)
        assertEquals(PrefValueType.STRING, resolved.valueType)
    }

    @Test
    fun silenceStateEvaluatesAllFourModesAndRemainingMinutes() {
        val now = 10_000_000L
        val indefiniteId = UUID.randomUUID()
        val snoozedId = UUID.randomUUID()
        val relogId = UUID.randomUUID()
        val activeId = UUID.randomUUID()

        val state = GroupChatSilenceState(
            persisted = mapOf(
                indefiniteId to PersistedGroupSilence.Indefinite,
                snoozedId to PersistedGroupSilence.SnoozedUntil(now + 15L * 60L * 1_000L),
            ),
            untilRelog = setOf(relogId),
        )

        assertEquals(GroupSilenceRule.Indefinite, state.activeRuleFor(indefiniteId, now))
        assertEquals(GroupSilenceRule.SnoozedUntil(now + 15L * 60L * 1_000L), state.activeRuleFor(snoozedId, now))
        assertEquals(GroupSilenceRule.UntilRelog, state.activeRuleFor(relogId, now))
        assertNull(state.activeRuleFor(activeId, now))

        assertEquals(15, GroupChatSilenceState.remainingMinutes(now + 15L * 60L * 1_000L, now))
        assertEquals(1, GroupChatSilenceState.remainingMinutes(now + 1_000L, now))
        assertEquals(0, GroupChatSilenceState.remainingMinutes(now, now))

        assertFalse(state.isSilenced(snoozedId, now + 15L * 60L * 1_000L))
        assertTrue(state.isSilenced(indefiniteId, now + 15L * 60L * 1_000L))
        assertTrue(state.isSilenced(relogId, now + 15L * 60L * 1_000L))
    }
}
