package app.linkpoint.viewer.calendar

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit
import androidx.core.net.toUri
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.notifications.EventReminderBootReceiver
import app.linkpoint.viewer.notifications.EventReminderReceiver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.atomic.AtomicBoolean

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
    val gridScope: String = "",
) {
    fun toJson(): JsonObject = reminderJson.encodeToJsonElement(
        ScheduledEventReminderDto.serializer(),
        ScheduledEventReminderDto(
            id = id,
            title = title,
            regionName = regionName,
            localX = localX,
            localY = localY,
            localZ = localZ,
            slurl = slurl,
            startTimeUtcMs = startTimeUtcMs,
            endTimeUtcMs = endTimeUtcMs,
            leadTimeMinutes = leadTimeMinutes,
            triggerAtUtcMs = triggerAtUtcMs,
            description = description,
            rawLocation = rawLocation,
            numericId = numericId,
            deliveredAtUtcMs = deliveredAtUtcMs,
            gridScope = gridScope.takeIf { it.isNotBlank() },
        ),
    ).jsonObject

    companion object {
        private const val MIN_DURATION_MS = 60_000L

        internal val reminderJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        @Serializable
        private data class ScheduledEventReminderDto(
            val id: String = "",
            val title: String = "",
            val regionName: String = "",
            val localX: Int = 128,
            val localY: Int = 128,
            val localZ: Int = 25,
            val slurl: String = "",
            val startTimeUtcMs: Long = 0L,
            val endTimeUtcMs: Long? = null,
            val leadTimeMinutes: Int = ReminderLeadTime.MINUTES_15.minutes,
            val triggerAtUtcMs: Long? = null,
            val description: String = "",
            val rawLocation: String = "",
            val numericId: Int = 0,
            val deliveredAtUtcMs: Long = 0L,
            val gridScope: String? = null,
        )

        fun fromJson(obj: JsonObject): ScheduledEventReminder? {
            val dto = runCatching {
                reminderJson.decodeFromJsonElement(ScheduledEventReminderDto.serializer(), obj)
            }.getOrNull() ?: return null
            val id = dto.id.trim()
            val title = dto.title.trim()
            val startTimeUtcMs = dto.startTimeUtcMs
            if (id.isEmpty() || title.isEmpty() || startTimeUtcMs <= 0L) return null
            val endTimeUtcMs = (dto.endTimeUtcMs ?: (startTimeUtcMs + 60L * 60_000L))
                .coerceAtLeast(startTimeUtcMs + MIN_DURATION_MS)
            val leadMinutes = dto.leadTimeMinutes.coerceAtLeast(1)
            val triggerAt = dto.triggerAtUtcMs ?: (startTimeUtcMs - leadMinutes * 60_000L)
            return ScheduledEventReminder(
                id = id,
                title = title,
                regionName = dto.regionName,
                localX = dto.localX,
                localY = dto.localY,
                localZ = dto.localZ,
                slurl = dto.slurl,
                startTimeUtcMs = startTimeUtcMs,
                endTimeUtcMs = endTimeUtcMs,
                leadTimeMinutes = leadMinutes,
                triggerAtUtcMs = triggerAt,
                description = dto.description,
                rawLocation = dto.rawLocation,
                numericId = dto.numericId.coerceAtLeast(0),
                deliveredAtUtcMs = dto.deliveredAtUtcMs.coerceAtLeast(0L),
                gridScope = dto.gridScope.orEmpty().trim(),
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
                gridScope = draft.gridScope,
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
    private val bootReceiverReconciled = AtomicBoolean(false)
    private val _reminders = MutableStateFlow<List<ScheduledEventReminder>>(emptyList())
    private val scopedFlows = HashMap<String, MutableStateFlow<List<ScheduledEventReminder>>>()

    private fun normalizeScope(gridScope: String): String = gridScope.trim().takeIf { it.isNotEmpty() }?.let(GridCacheKey::sanitize) ?: GridCacheKey.DEFAULT

    private fun syncFlowsLocked(all: List<ScheduledEventReminder>) {
        _reminders.value = all
        for ((scope, flow) in scopedFlows) {
            flow.value = all.filter { it.gridScope == scope }
        }
    }

    /**
     * Reconciles [EventReminderBootReceiver] enabled state once per process so users upgrading
     * from an earlier version with persisted reminders retain boot rescheduling.
     */
    fun reconcileBootReceiverOnce(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (!bootReceiverReconciled.compareAndSet(false, true)) return
        val loaded = synchronized(lock) {
            val current = readFromPrefs(prefs(context))
            syncFlowsLocked(current)
            current
        }
        val _ = EventReminderScheduler.syncBootReceiverState(context, reminders = loaded, nowMs = nowMs)
    }

    private fun reconcileBootReceiverOnceWithLoaded(
        context: Context,
        loaded: List<ScheduledEventReminder>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (!bootReceiverReconciled.compareAndSet(false, true)) return
        val _ = EventReminderScheduler.syncBootReceiverState(context, reminders = loaded, nowMs = nowMs)
    }

    /**
     * Returns the live [StateFlow] of persisted upcoming reminders, refreshed from disk.
     * When [gridScope] is provided, migrates any legacy unscoped v1 reminders to [gridScope] on
     * first read and returns a flow filtered exclusively to that grid scope.
     */
    fun observe(
        context: Context,
        gridScope: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): StateFlow<List<ScheduledEventReminder>> {
        if (gridScope == null) {
            val _ = pruneExpired(context, nowMs)
            return _reminders.asStateFlow()
        }
        val scope = normalizeScope(gridScope)
        val (active, flow) = synchronized(lock) {
            val sp = prefs(context)
            val current = readFromPrefs(sp)
            var migrated = false
            val normalized = current.map { item ->
                if (item.gridScope.isBlank()) {
                    migrated = true
                    item.copy(gridScope = scope)
                } else {
                    item
                }
            }
            val remaining = normalized.filter { it.endTimeUtcMs > nowMs }
            if (migrated || remaining.size != current.size) {
                writeToPrefs(sp, remaining)
            }
            val scopedFlow = scopedFlows.getOrPut(scope) {
                MutableStateFlow(remaining.filter { it.gridScope == scope })
            }
            syncFlowsLocked(remaining)
            remaining to scopedFlow.asStateFlow()
        }
        reconcileBootReceiverOnceWithLoaded(context, active, nowMs)
        return flow
    }

    /** Loads all persisted reminders across all grids sorted by [ScheduledEventReminder.startTimeUtcMs]. */
    fun loadAll(context: Context): List<ScheduledEventReminder> {
        val loaded = synchronized(lock) {
            val current = readFromPrefs(prefs(context))
            syncFlowsLocked(current)
            current
        }
        reconcileBootReceiverOnceWithLoaded(context, loaded)
        return loaded
    }

    /**
     * Loads persisted reminders for [gridScope], migrating any legacy unscoped v1 reminders to
     * [gridScope] on first read.
     */
    fun loadForGrid(context: Context, gridScope: String): List<ScheduledEventReminder> {
        val scope = normalizeScope(gridScope)
        return synchronized(lock) {
            val sp = prefs(context)
            val current = readFromPrefs(sp)
            var migrated = false
            val normalized = current.map { item ->
                if (item.gridScope.isBlank()) {
                    migrated = true
                    item.copy(gridScope = scope)
                } else {
                    item
                }
            }
            if (migrated) {
                writeToPrefs(sp, normalized)
            }
            syncFlowsLocked(normalized)
            normalized.filter { it.gridScope == scope }
        }
    }

    fun findById(context: Context, reminderId: String): ScheduledEventReminder? = loadAll(context).firstOrNull { it.id == reminderId }

    fun upsert(context: Context, reminder: ScheduledEventReminder): List<ScheduledEventReminder> = synchronized(lock) {
        upsertInternal(prefs(context), reminder).first
    }

    internal fun upsertAndReturn(context: Context, reminder: ScheduledEventReminder): ScheduledEventReminder = synchronized(lock) {
        upsertInternal(prefs(context), reminder).second
    }

    internal fun upsertWithResult(
        context: Context,
        reminder: ScheduledEventReminder,
    ): Pair<List<ScheduledEventReminder>, ScheduledEventReminder> = synchronized(lock) {
        upsertInternal(prefs(context), reminder)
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
        syncFlowsLocked(updatedList)
        updatedItem
    }

    fun remove(context: Context, reminderId: String): List<ScheduledEventReminder> = synchronized(lock) {
        val sp = prefs(context)
        val updated = readFromPrefs(sp).filterNot { it.id == reminderId }
        writeToPrefs(sp, updated)
        syncFlowsLocked(updated)
        updated
    }

    /**
     * Removes all reminders belonging to any scope in [gridScopes] and returns the removed entries
     * so callers can cancel their [AlarmManager] intents and active notifications.
     */
    fun removeForGrid(
        context: Context,
        gridScopes: Set<String>,
    ): List<ScheduledEventReminder> = synchronized(lock) {
        val targets = gridScopes.mapNotNull { raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) null else normalizeScope(trimmed)
        }.toSet()
        if (targets.isEmpty()) return emptyList()
        val sp = prefs(context)
        val current = readFromPrefs(sp)
        val (removed, remaining) = current.partition { item ->
            item.gridScope.isNotBlank() && normalizeScope(item.gridScope) in targets
        }
        if (removed.isNotEmpty()) {
            writeToPrefs(sp, remaining)
            syncFlowsLocked(remaining)
        }
        removed
    }

    /**
     * Removes reminders whose events have already ended (`endTimeUtcMs <= nowMs`).
     * Returns the remaining active reminders across all grids.
     */
    fun pruneExpired(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): List<ScheduledEventReminder> {
        val active = synchronized(lock) {
            val sp = prefs(context)
            val current = readFromPrefs(sp)
            val remaining = current.filter { it.endTimeUtcMs > nowMs }
            if (remaining.size != current.size) {
                writeToPrefs(sp, remaining)
            }
            syncFlowsLocked(remaining)
            remaining
        }
        reconcileBootReceiverOnceWithLoaded(context, active, nowMs)
        return active
    }

    internal fun clearAllForTesting(context: Context) {
        synchronized(lock) {
            prefs(context).edit { clear() }
            syncFlowsLocked(emptyList())
            scopedFlows.clear()
            bootReceiverReconciled.set(false)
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
        val normalizedReminder = if (reminder.gridScope.isNotBlank()) {
            reminder.copy(gridScope = normalizeScope(reminder.gridScope))
        } else {
            reminder
        }
        val persisted = normalizedReminder.copy(numericId = assignedNumericId)
        val updated = (current.filterNot { it.id == normalizedReminder.id } + persisted).sortedBy { it.startTimeUtcMs }
        writeToPrefs(sp, updated, nextNumericId = nextId)
        syncFlowsLocked(updated)
        return updated to persisted
    }

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun readFromPrefs(sp: SharedPreferences): List<ScheduledEventReminder> {
        val raw = sp.getString(KEY_REMINDERS_JSON, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        val parsed = runCatching {
            val arr = ScheduledEventReminder.reminderJson.parseToJsonElement(raw) as? JsonArray
                ?: return emptyList()
            buildList(arr.size) {
                for (elem in arr) {
                    val obj = elem as? JsonObject ?: continue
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
        val arr = JsonArray(reminders.map { it.toJson() })
        sp.edit {
            putString(KEY_REMINDERS_JSON, ScheduledEventReminder.reminderJson.encodeToString(JsonArray.serializer(), arr))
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
        return context.checkSelfPermission(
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
            if (reminder.gridScope.isNotBlank()) {
                putExtra(EventReminderReceiver.EXTRA_GRID_SCOPE, reminder.gridScope)
            }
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
     * Synchronizes [EventReminderBootReceiver]'s enabled component state based on whether any
     * persisted reminder still has a future trigger time (`triggerAtUtcMs > nowMs`).
     *
     * Passes [PackageManager.DONT_KILL_APP] so toggling the receiver never terminates an active
     * viewer process.
     *
     * @return `true` if the boot receiver should be enabled, `false` if disabled.
     */
    fun syncBootReceiverState(
        context: Context,
        reminders: List<ScheduledEventReminder> = EventReminderStore.loadAll(context),
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val hasFutureReminder = reminders.any { it.triggerAtUtcMs > nowMs }
        val appContext = context.applicationContext ?: context
        val pm = appContext.packageManager ?: return hasFutureReminder
        val component = ComponentName(appContext, EventReminderBootReceiver::class.java)
        val desiredState = if (hasFutureReminder) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        val _ = runCatching {
            if (pm.getComponentEnabledSetting(component) != desiredState) {
                pm.setComponentEnabledSetting(component, desiredState, PackageManager.DONT_KILL_APP)
            }
        }
        return hasFutureReminder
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
        val (updated, persisted) = EventReminderStore.upsertWithResult(context, reminder)
        val _ = syncBootReceiverState(context, reminders = updated, nowMs = nowMs)
        return scheduleAlarmOnly(context, persisted, nowMs, sdkInt)
    }

    /**
     * Cancels the pending [AlarmManager] alert, dismisses any active reminder notification,
     * and deletes the reminder from [EventReminderStore].
     */
    fun cancelReminder(
        context: Context,
        reminderId: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val existing = EventReminderStore.findById(context, reminderId)
        val numericId = existing?.numericId ?: 0
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val existingPi = buildCancelPendingIntent(context, reminderId, numericId)
        if (existingPi != null) {
            alarmManager?.cancel(existingPi)
            existingPi.cancel()
        }
        EventReminderNotification.cancel(context, reminderId, numericId)
        val remaining = EventReminderStore.remove(context, reminderId)
        val _ = syncBootReceiverState(context, reminders = remaining, nowMs = nowMs)
    }

    /**
     * Cancels all pending [AlarmManager] alerts, dismisses active notifications, and removes
     * all persisted reminders belonging to [gridScope] (or any alias in [additionalScopes]).
     * Returns the number of reminders canceled.
     */
    fun cancelRemindersForGrid(
        context: Context,
        gridScope: String,
        additionalScopes: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        val targets = buildSet {
            val primary = gridScope.trim()
            if (primary.isNotEmpty()) {
                add(primary)
                add(GridCacheKey.sanitize(primary))
            }
            for (extra in additionalScopes) {
                val trimmed = extra.trim()
                if (trimmed.isNotEmpty()) {
                    add(trimmed)
                    add(GridCacheKey.sanitize(trimmed))
                }
            }
        }
        if (targets.isEmpty()) return 0
        val removed = EventReminderStore.removeForGrid(context, targets)
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        for (reminder in removed) {
            val existingPi = buildCancelPendingIntent(context, reminder.id, reminder.numericId)
            if (existingPi != null) {
                alarmManager?.cancel(existingPi)
                existingPi.cancel()
            }
            EventReminderNotification.cancel(context, reminder.id, reminder.numericId)
        }
        if (removed.isNotEmpty()) {
            val _ = syncBootReceiverState(context, nowMs = nowMs)
        }
        return removed.size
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
     * and `startTimeUtcMs > nowMs`) are delivered immediately via [EventReminderNotification.deliver]
     * (honoring `Prefs.notifyEventReminders`, Do Not Disturb, foreground status, and duplicate
     * delivery guards via [ScheduledEventReminder.deliveredAtUtcMs]), falling back to an immediate
     * catch-up alarm when notification permission is denied.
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
                        val isEnabled = runCatching { Prefs(context).notifyEventReminders }.getOrDefault(true)
                        val appHost = (context.applicationContext as? LinkpointApp)?.hostOrNull
                        val isBusy = appHost?.session?.doNotDisturb?.value == true
                        val isInForeground = appHost?.appInForeground?.value == true
                        val result = EventReminderNotification.deliver(
                            context = context,
                            reminder = reminder,
                            isEnabled = isEnabled,
                            isBusy = isBusy,
                            isInForeground = isInForeground,
                            playForegroundChime = { appHost?.playEventReminderForegroundChime() },
                        )
                        when (result) {
                            EventReminderDeliveryResult.FOREGROUND_CHIME,
                            EventReminderDeliveryResult.BACKGROUND_NOTIFICATION,
                            -> {
                                val _ = EventReminderStore.markDelivered(context, reminder.id, nowMs)
                                handledCount++
                            }

                            EventReminderDeliveryResult.PERMISSION_DENIED -> {
                                val _ = scheduleAlarmOnly(context, reminder, nowMs, sdkInt)
                                handledCount++
                            }

                            EventReminderDeliveryResult.SUPPRESSED_DISABLED,
                            EventReminderDeliveryResult.SUPPRESSED_BUSY,
                            -> {
                                // Suppressed by user preference or Do Not Disturb: skip posting and catch-up alarm.
                            }
                        }
                    }
                }
            }
        }
        val _ = syncBootReceiverState(context, reminders = active, nowMs = nowMs)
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
