package app.linkpoint.viewer.data

import android.content.SharedPreferences
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PersistedNotifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

private class NotificationTestSharedPreferences : SharedPreferences {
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

class PrefsNotificationStoreTest {

    @Test
    fun notificationStorePersistsPerAgentIdAndIsolatesAccounts() {
        val sp = NotificationTestSharedPreferences()
        val prefs = Prefs(sp)
        val aliceId = UUID.randomUUID()
        val bobId = UUID.randomUUID()

        assertNull(prefs.notificationStore.load(aliceId))

        val aliceState = PersistedNotifications(
            items = listOf(
                NotificationRecord(
                    id = "url:1",
                    category = NotificationCategory.LINKS,
                    kind = NotificationKind.WEB_LINK,
                    title = "Web Link Request",
                    subtitle = "Redelivery Terminal",
                    url = "https://marketplace.secondlife.com/orders",
                    host = "marketplace.secondlife.com",
                    timestampMs = 1000L,
                    status = NotificationStatus.UNREAD,
                ),
                NotificationRecord(
                    id = "alert:2",
                    category = NotificationCategory.ALERTS,
                    kind = NotificationKind.SIMULATOR_ALERT,
                    title = "Simulator Alert",
                    body = "Region restarts in 5 minutes.",
                    timestampMs = 900L,
                    status = NotificationStatus.DISMISSED,
                    resolutionSummary = "Dismissed",
                ),
            ),
            doNotDisturb = true,
        )
        prefs.notificationStore.save(aliceId, aliceState)

        // Reload via a fresh Prefs instance over the same SharedPreferences (simulating app restart).
        val reloadedAlice = Prefs(sp).notificationStore.load(aliceId)
        assertNotNull(reloadedAlice)
        assertTrue(reloadedAlice!!.doNotDisturb)
        assertEquals(2, reloadedAlice.items.size)
        assertEquals("marketplace.secondlife.com", reloadedAlice.items[0].host)
        assertEquals(NotificationStatus.DISMISSED, reloadedAlice.items[1].status)

        // Bob's account remains completely isolated.
        assertNull(Prefs(sp).notificationStore.load(bobId))
        prefs.notificationStore.save(bobId, PersistedNotifications(items = emptyList(), doNotDisturb = false))
        assertFalse(Prefs(sp).notificationStore.load(bobId)!!.doNotDisturb)
        assertTrue(Prefs(sp).notificationStore.load(aliceId)!!.doNotDisturb)
    }

    @Test
    fun notificationToneUriPersistsTriStateAndPreservesBlankAsDefault() {
        val sp = NotificationTestSharedPreferences()
        val prefs = Prefs(sp)

        // Absent entry defaults to null (System Default).
        assertNull(prefs.notificationToneUri("private_im"))
        assertFalse(Prefs.isSilentNotificationTone(prefs.notificationToneUri("private_im")))

        // Legacy blank values remain backward-compatible with Default.
        sp.data["${Prefs.KEY_NOTIFY_TONE_PREFIX}local_chat"] = "   "
        assertNull(prefs.notificationToneUri("local_chat"))

        // Silent sentinel persists and normalizes case/whitespace.
        prefs.setNotificationToneUri("private_im", " SILENT ")
        assertEquals(Prefs.NOTIFICATION_TONE_SILENT, prefs.notificationToneUri("private_im"))
        assertTrue(Prefs.isSilentNotificationTone(prefs.notificationToneUri("private_im")))
        assertEquals(Prefs.NOTIFICATION_TONE_SILENT, Prefs(sp).notificationToneUri("private_im"))

        // Custom URI persists trimmed.
        val customUri = "content://media/internal/audio/media/42"
        prefs.setNotificationToneUri("private_im", "  $customUri  ")
        assertEquals(customUri, prefs.notificationToneUri("private_im"))
        assertFalse(Prefs.isSilentNotificationTone(prefs.notificationToneUri("private_im")))

        // Clearing back to null or blank restores Default and removes the preference key.
        prefs.setNotificationToneUri("private_im", null)
        assertNull(prefs.notificationToneUri("private_im"))
        assertFalse(sp.contains("${Prefs.KEY_NOTIFY_TONE_PREFIX}private_im"))

        prefs.setNotificationToneUri("private_im", Prefs.NOTIFICATION_TONE_SILENT)
        prefs.setNotificationToneUri("private_im", "   ")
        assertNull(prefs.notificationToneUri("private_im"))
        assertFalse(sp.contains("${Prefs.KEY_NOTIFY_TONE_PREFIX}private_im"))
    }
}
