package app.linkpoint.viewer.calendar

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import app.linkpoint.viewer.notifications.EventReminderReceiver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Lead-time options offered when scheduling a local event teleport reminder. */
enum class ReminderLeadTime(val minutes: Int) {
    MINUTES_15(15),
    MINUTES_30(30),
    HOUR_1(60),
    ;

    companion object {
        fun fromMinutes(minutes: Int): ReminderLeadTime = entries.firstOrNull { it.minutes == minutes } ?: MINUTES_15
    }
}

/** Persisted local teleport reminder for a Second Life event. */
data class ScheduledEventReminder(
    val id: String,
    val title: String,
    val regionName: String,
    val localX: Int,
    val localY: Int,
    val localZ: Int,
    val slurl: String,
    val startTimeUtcMs: Long,
    val endTimeUtcMs: Long,
    val leadTimeMinutes: Int,
    val triggerAtUtcMs: Long,
    val description: String = "",
    val rawLocation: String = "",
    val numericId: Int = 0,
    val deliveredAtUtcMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("regionName", regionName)
        put("localX", localX)
        put("localY", localY)
        put("localZ", localZ)
        put("slurl", slurl)
        put("startTimeUtcMs", startTimeUtcMs)
        put("endTimeUtcMs", endTimeUtcMs)
        put("leadTimeMinutes", leadTimeMinutes)
        put("triggerAtUtcMs", triggerAtUtcMs)
        put("description", description)
        put("rawLocation", rawLocation)
        put("numericId", numericId)
        put("deliveredAtUtcMs", deliveredAtUtcMs)
    }

    companion object {
        private const val MIN_DURATION_MS = 60_000L

        fun fromJson(obj: JSONObject): ScheduledEventReminder? {
            val id = obj.optString("id", "").trim()
            val title = obj.optString("title", "").trim()
            val startTimeUtcMs = obj.optLong("startTimeUtcMs", 0L)
            if (id.isEmpty() || title.isEmpty() || startTimeUtcMs <= 0L) return null
            val endTimeUtcMs = obj.optLong("endTimeUtcMs", startTimeUtcMs + 60L * 60_000L)
                .coerceAtLeast(startTimeUtcMs + MIN_DURATION_MS)
            val leadMinutes = obj.optInt("leadTimeMinutes", ReminderLeadTime.MINUTES_15.minutes)
                .coerceAtLeast(1)
            val triggerAt = obj.optLong("triggerAtUtcMs", startTimeUtcMs - leadMinutes * 60_000L)
            return ScheduledEventReminder(
                id = id,
                title = title,
                regionName = obj.optString("regionName", ""),
                localX = obj.optInt("localX", 128),
                localY = obj.optInt("localY", 128),
                localZ = obj.optInt("localZ", 25),
                slurl = obj.optString("slurl", ""),
                startTimeUtcMs = startTimeUtcMs,
                endTimeUtcMs = endTimeUtcMs,
                leadTimeMinutes = leadMinutes,
                triggerAtUtcMs = triggerAt,
                description = obj.optString("description", ""),
                rawLocation = obj.optString("rawLocation", ""),
                numericId = obj.optInt("numericId", 0).coerceAtLeast(0),
                deliveredAtUtcMs = obj.optLong("deliveredAtUtcMs", 0L).coerceAtLeast(0L),
            )
        }

        fun fromDraft(
            draft: CalendarEventDraft,
            leadTime: ReminderLeadTime,
            nowMs: Long = System.currentTimeMillis(),
        ): ScheduledEventReminder {
            val desiredTrigger = draft.startTimeUtcMs - leadTime.minutes * 60_000L
            val triggerAt = desiredTrigger.coerceAtLeast(nowMs + 5_000L)
            return ScheduledEventReminder(
                id = draft.id,
                title = draft.title,
                regionName = draft.regionName,
                localX = draft.localX,
                localY = draft.localY,
                localZ = draft.localZ,
                slurl = draft.slurl,
                startTimeUtcMs = draft.startTimeUtcMs,
                endTimeUtcMs = draft.endTimeUtcMs.coerceAtLeast(draft.startTimeUtcMs + MIN_DURATION_MS),
                leadTimeMinutes = leadTime.minutes,
                triggerAtUtcMs = triggerAt,
                description = draft.description,
                rawLocation = draft.rawLocation,
            )
        }
    }
}

/**
 * App-private [SharedPreferences] store for [ScheduledEventReminder] records with a shared
 * process-wide [StateFlow] so Event Inspector, Group Notices, and CalendarScreen stay in sync.
 */
object EventReminderStore {
    internal const val PREFS_NAME = "linkpoint_event_reminders"
    internal const val KEY_REMINDERS_JSON = "scheduled_reminders_v1"
    internal const val KEY_NEXT_NUMERIC_ID = "next_numeric_id_v1"

    private val lock = Any()
    private val _reminders = MutableStateFlow<List<ScheduledEventReminder>>(emptyList())

    /** Returns the live [StateFlow] of persisted upcoming reminders, refreshed from disk. */
    fun observe(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): StateFlow<List<ScheduledEventReminder>> {
        val _ = pruneExpired(context, nowMs)
        return _reminders.asStateFlow()
    }

    /** Loads all persisted reminders sorted by [ScheduledEventReminder.startTimeUtcMs]. */
    fun loadAll(context: Context): List<ScheduledEventReminder> = synchronized(lock) {
        val loaded = readFromPrefs(prefs(context))
        _reminders.value = loaded
        loaded
    }

    fun findById(context: Context, reminderId: String): ScheduledEventReminder? = loadAll(context).firstOrNull { it.id == reminderId }

    fun upsert(context: Context, reminder: ScheduledEventReminder): List<ScheduledEventReminder> = synchronized(lock) {
        upsertInternal(prefs(context), reminder).first
    }

    internal fun upsertAndReturn(context: Context, reminder: ScheduledEventReminder): ScheduledEventReminder = synchronized(lock) {
        upsertInternal(prefs(context), reminder).second
    }

    fun markDelivered(
        context: Context,
        reminderId: String,
        deliveredAtUtcMs: Long = System.currentTimeMillis(),
    ): ScheduledEventReminder? = synchronized(lock) {
        val sp = prefs(context)
        val current = readFromPrefs(sp)
        val target = current.firstOrNull { it.id == reminderId } ?: return@synchronized null
        val updatedItem = target.copy(deliveredAtUtcMs = deliveredAtUtcMs.coerceAtLeast(1L))
        val updatedList = current.map { if (it.id == reminderId) updatedItem else it }
        writeToPrefs(sp, updatedList)
        _reminders.value = updatedList
        updatedItem
    }

    fun remove(context: Context, reminderId: String): List<ScheduledEventReminder> = synchronized(lock) {
        val sp = prefs(context)
        val updated = readFromPrefs(sp).filterNot { it.id == reminderId }
        writeToPrefs(sp, updated)
        _reminders.value = updated
        updated
    }

    /**
     * Removes reminders whose events have already ended (`endTimeUtcMs <= nowMs`).
     * Returns the remaining active reminders.
     */
    fun pruneExpired(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): List<ScheduledEventReminder> = synchronized(lock) {
        val sp = prefs(context)
        val current = readFromPrefs(sp)
        val active = current.filter { it.endTimeUtcMs > nowMs }
        if (active.size != current.size) {
            writeToPrefs(sp, active)
        }
        _reminders.value = active
        active
    }

    internal fun clearAllForTesting(context: Context) {
        synchronized(lock) {
            prefs(context).edit { clear() }
            _reminders.value = emptyList()
        }
    }

    private fun upsertInternal(
        sp: SharedPreferences,
        reminder: ScheduledEventReminder,
    ): Pair<List<ScheduledEventReminder>, ScheduledEventReminder> {
        val current = readFromPrefs(sp)
        val existing = current.firstOrNull { it.id == reminder.id }
        val maxExistingId = current.maxOfOrNull { it.numericId } ?: 0
        var nextId = maxOf(sp.getInt(KEY_NEXT_NUMERIC_ID, 1), maxExistingId + 1, 1)
        val assignedNumericId = when {
            reminder.numericId > 0 -> {
                if (reminder.numericId >= nextId) {
                    nextId = reminder.numericId + 1
                }
                reminder.numericId
            }

            existing != null && existing.numericId > 0 -> existing.numericId

            else -> {
                val allocated = nextId
                nextId = allocated + 1
                allocated
            }
        }
        val persisted = reminder.copy(numericId = assignedNumericId)
        val updated = (current.filterNot { it.id == reminder.id } + persisted).sortedBy { it.startTimeUtcMs }
        writeToPrefs(sp, updated, nextNumericId = nextId)
        _reminders.value = updated
        return updated to persisted
    }

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun readFromPrefs(sp: SharedPreferences): List<ScheduledEventReminder> {
        val raw = sp.getString(KEY_REMINDERS_JSON, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        val parsed = runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    ScheduledEventReminder.fromJson(obj)?.let { add(it) }
                }
            }.sortedBy { it.startTimeUtcMs }
        }.getOrDefault(emptyList())
        if (parsed.isEmpty()) return emptyList()

        // Backward-compatible migration: assign unique monotonic numericIds to legacy records
        // lacking a persisted numericId (or if any legacy records share a numericId).
        val maxExistingId = parsed.maxOfOrNull { it.numericId } ?: 0
        var nextId = maxOf(sp.getInt(KEY_NEXT_NUMERIC_ID, 1), maxExistingId + 1, 1)
        val seenNumericIds = HashSet<Int>(parsed.size)
        var migrated = false
        val normalized = parsed.map { item ->
            if (item.numericId > 0 && seenNumericIds.add(item.numericId)) {
                item
            } else {
                val allocated = nextId++
                val _ = seenNumericIds.add(allocated)
                migrated = true
                item.copy(numericId = allocated)
            }
        }
        if (migrated) {
            writeToPrefs(sp, normalized, nextNumericId = nextId)
        }
        return normalized
    }

    private fun writeToPrefs(
        sp: SharedPreferences,
        reminders: List<ScheduledEventReminder>,
        nextNumericId: Int? = null,
    ) {
        val arr = JSONArray()
        for (item in reminders) {
            val _ = arr.put(item.toJson())
        }
        sp.edit {
            putString(KEY_REMINDERS_JSON, arr.toString())
            if (nextNumericId != null) {
                putInt(KEY_NEXT_NUMERIC_ID, nextNumericId)
            }
        }
    }
}

/**
 * Schedules, snoozes, cancels, and boot-reschedules local event reminders via [AlarmManager].
 *
 * Uses [AlarmManager.setExactAndAllowWhileIdle] on Android 10–11 (API 29–30), where no special
 * permission is required, and on Android 12+ (API 31+) whenever [AlarmManager.canScheduleExactAlarms]
 * returns `true` (never requiring `USE_EXACT_ALARM`). Falls back to
 * [AlarmManager.setAndAllowWhileIdle] when exact alarms are unavailable or revoked concurrently.
 */
object EventReminderScheduler {
    const val SNOOZE_DURATION_MINUTES = 10
    private const val REQUEST_CODE_BASE = 600_000
    private const val REQUEST_CODE_MASK = 0x7FFF

    /** Unique data URI for reminder alarm/cancel/action intents so Android never merges distinct reminders. */
    fun reminderIntentUri(reminderId: String): Uri = "linkpoint://event-reminder/${Uri.encode(reminderId)}".toUri()

    /** Checks whether Android 13+ `POST_NOTIFICATIONS` permission is granted (always true on API < 33). */
    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Checks whether the app can schedule exact alarms across API 29–37.
     *
     * Always returns `true` below Android 12 (API 31), where exact alarms require no special
     * permission, and delegates to [AlarmManager.canScheduleExactAlarms] on API 31+.
     */
    fun canScheduleExactAlarms(context: Context): Boolean = canScheduleExactAlarms(context, Build.VERSION.SDK_INT)

    internal fun canScheduleExactAlarms(
        context: Context,
        sdkInt: Int,
    ): Boolean {
        if (sdkInt < Build.VERSION_CODES.S || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true
        }
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        return runCatching { alarmManager.canScheduleExactAlarms() }.getOrDefault(false)
    }

    /**
     * Builds an [Intent] to open Android's Alarms & reminders settings scoped to this app's package
     * on API 31+, or [Settings.ACTION_APPLICATION_DETAILS_SETTINGS] on API < 31.
     */
    fun buildExactAlarmSettingsIntent(context: Context): Intent = buildExactAlarmSettingsIntent(context, Build.VERSION.SDK_INT)

    internal fun buildExactAlarmSettingsIntent(
        context: Context,
        sdkInt: Int,
    ): Intent {
        val packageUri = Uri.fromParts("package", context.packageName, null)
        return if (sdkInt >= Build.VERSION_CODES.S && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        }
    }

    /**
     * Opens Android's Alarms & reminders settings for this app, falling back safely to
     * [Settings.ACTION_APPLICATION_DETAILS_SETTINGS] or a no-op if the device OEM does not resolve
     * [Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM].
     *
     * @return `true` if a settings activity was launched, `false` if no settings screen could be opened.
     */
    fun openExactAlarmSettings(context: Context): Boolean = openExactAlarmSettings(context, Build.VERSION.SDK_INT)

    internal fun openExactAlarmSettings(
        context: Context,
        sdkInt: Int,
    ): Boolean {
        val primary = buildExactAlarmSettingsIntent(context, sdkInt).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartResolvedActivity(context, primary)) {
            return true
        }
        if (primary.action != Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
            val fallback = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return tryStartResolvedActivity(context, fallback)
        }
        return false
    }

    private fun tryStartResolvedActivity(context: Context, intent: Intent): Boolean {
        if (intent.resolveActivity(context.packageManager) == null) {
            return false
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /** Deterministic request code for a reminder, preferring its persisted monotonic [ScheduledEventReminder.numericId]. */
    fun alarmRequestCode(reminder: ScheduledEventReminder): Int = alarmRequestCode(reminder.id, reminder.numericId)

    /** Deterministic request code for a given reminder ID and optional persisted [numericId]. */
    fun alarmRequestCode(reminderId: String, numericId: Int = 0): Int = if (numericId > 0) {
        REQUEST_CODE_BASE + numericId
    } else {
        REQUEST_CODE_BASE + (reminderId.hashCode() and REQUEST_CODE_MASK)
    }

    /** Builds the [PendingIntent] delivered to [EventReminderReceiver] when an event alarm fires. */
    fun buildAlarmPendingIntent(
        context: Context,
        reminder: ScheduledEventReminder,
    ): PendingIntent {
        val intent = Intent(context, EventReminderReceiver::class.java).apply {
            action = EventReminderReceiver.ACTION_FIRE_REMINDER
            data = reminderIntentUri(reminder.id)
            putExtra(EventReminderReceiver.EXTRA_REMINDER_ID, reminder.id)
            putExtra(EventReminderReceiver.EXTRA_EVENT_TITLE, reminder.title)
            putExtra(EventReminderReceiver.EXTRA_REGION_NAME, reminder.regionName)
            putExtra(EventReminderReceiver.EXTRA_SLURL, reminder.slurl)
            putExtra(EventReminderReceiver.EXTRA_START_TIME_UTC_MS, reminder.startTimeUtcMs)
        }
        return PendingIntent.getBroadcast(
            context,
            alarmRequestCode(reminder),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildCancelPendingIntent(
        context: Context,
        reminderId: String,
        numericId: Int,
    ): PendingIntent? {
        val intent = Intent(context, EventReminderReceiver::class.java).apply {
            action = EventReminderReceiver.ACTION_FIRE_REMINDER
            data = reminderIntentUri(reminderId)
            putExtra(EventReminderReceiver.EXTRA_REMINDER_ID, reminderId)
        }
        return PendingIntent.getBroadcast(
            context,
            alarmRequestCode(reminderId, numericId),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Persists [reminder] and schedules its [AlarmManager] alert.
     *
     * @return `true` if exact alarm scheduling was used, `false` if inexact `setAndAllowWhileIdle` was used.
     */
    fun scheduleReminder(
        context: Context,
        reminder: ScheduledEventReminder,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = scheduleReminder(context, reminder, nowMs, Build.VERSION.SDK_INT)

    internal fun scheduleReminder(
        context: Context,
        reminder: ScheduledEventReminder,
        nowMs: Long,
        sdkInt: Int,
    ): Boolean {
        val persisted = EventReminderStore.upsertAndReturn(context, reminder)
        return scheduleAlarmOnly(context, persisted, nowMs, sdkInt)
    }

    /**
     * Cancels the pending [AlarmManager] alert, dismisses any active reminder notification,
     * and deletes the reminder from [EventReminderStore].
     */
    fun cancelReminder(context: Context, reminderId: String) {
        val existing = EventReminderStore.findById(context, reminderId)
        val numericId = existing?.numericId ?: 0
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val existingPi = buildCancelPendingIntent(context, reminderId, numericId)
        if (existingPi != null) {
            alarmManager?.cancel(existingPi)
            existingPi.cancel()
        }
        EventReminderNotification.cancel(context, reminderId, numericId)
        val _ = EventReminderStore.remove(context, reminderId)
    }

    /**
     * Snoozes a reminder by [snoozeMinutes] (default 10 minutes), rescheduling its alarm and
     * dismissing the current notification.
     */
    fun snoozeReminder(
        context: Context,
        reminderId: String,
        snoozeMinutes: Int = SNOOZE_DURATION_MINUTES,
        nowMs: Long = System.currentTimeMillis(),
    ): ScheduledEventReminder? {
        val existing = EventReminderStore.findById(context, reminderId) ?: return null
        val snoozedTriggerMs = nowMs + snoozeMinutes.coerceAtLeast(1) * 60_000L
        val updated = existing.copy(
            triggerAtUtcMs = snoozedTriggerMs,
            deliveredAtUtcMs = 0L,
        )
        EventReminderNotification.cancel(context, reminderId, existing.numericId)
        val _ = scheduleReminder(context, updated, nowMs)
        return updated
    }

    /**
     * Prunes expired reminders and reschedules all persisted future reminders after device boot
     * or app update. Overdue reminders whose events have not started yet (`triggerAtUtcMs <= nowMs`
     * and `startTimeUtcMs > nowMs`) are delivered immediately (guarded against duplicate posts via
     * [ScheduledEventReminder.deliveredAtUtcMs]), falling back to an immediate catch-up alarm when
     * notifications are unavailable.
     *
     * Returns the number of alarms rescheduled or overdue reminders delivered.
     */
    fun rescheduleAllFutureReminders(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): Int = rescheduleAllFutureReminders(context, nowMs, Build.VERSION.SDK_INT)

    internal fun rescheduleAllFutureReminders(
        context: Context,
        nowMs: Long,
        sdkInt: Int,
    ): Int {
        val active = EventReminderStore.pruneExpired(context, nowMs)
        var handledCount = 0
        for (reminder in active) {
            when {
                reminder.triggerAtUtcMs > nowMs -> {
                    val _ = scheduleAlarmOnly(context, reminder, nowMs, sdkInt)
                    handledCount++
                }

                reminder.startTimeUtcMs > nowMs -> {
                    val alreadyDelivered = reminder.deliveredAtUtcMs > 0L &&
                        reminder.deliveredAtUtcMs >= reminder.triggerAtUtcMs
                    if (!alreadyDelivered) {
                        val posted = EventReminderNotification.post(context, reminder)
                        if (posted) {
                            val _ = EventReminderStore.markDelivered(context, reminder.id, nowMs)
                        } else {
                            val _ = scheduleAlarmOnly(context, reminder, nowMs, sdkInt)
                        }
                        handledCount++
                    }
                }
            }
        }
        return handledCount
    }

    private fun scheduleAlarmOnly(
        context: Context,
        reminder: ScheduledEventReminder,
        nowMs: Long,
        sdkInt: Int,
    ): Boolean {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        val triggerAtMs = reminder.triggerAtUtcMs.coerceAtLeast(nowMs + 1_000L)
        val pi = buildAlarmPendingIntent(context, reminder)
        val useExact = canScheduleExactAlarms(context, sdkInt)
        if (useExact) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
                return true
            } catch (_: SecurityException) {
                // Fall back cleanly if exact alarm permission was revoked concurrently.
            }
        }
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
        return false
    }
}
