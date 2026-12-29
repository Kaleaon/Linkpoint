package app.linkpoint.viewer

import android.content.Context
import androidx.core.content.edit
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.viewer.tiles.requestQuickSettingsTilesRefresh
import app.linkpoint.viewer.wear.WearPresencePublisher
import app.linkpoint.viewer.widgets.PresenceGlanceWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Compact, immutable presence snapshot published by [ViewerService] into [SessionPresenceStore]
 * so the Jetpack Glance home-screen widget and Quick Settings tiles stay synchronized without
 * polling or background alarms.
 */
data class SessionPresenceSnapshot(
    val connected: Boolean = false,
    val regionName: String? = null,
    val onlineFriendsCount: Int = 0,
    val unreadImCount: Int = 0,
    val voiceActive: Boolean = false,
    val voiceMuted: Boolean = false,
    val presenceStatus: PresenceStatus = PresenceStatus.ONLINE,
) {
    val isAway: Boolean
        get() = connected && (presenceStatus == PresenceStatus.AWAY || presenceStatus == PresenceStatus.BUSY)

    fun normalized(): SessionPresenceSnapshot {
        if (!connected) return OFFLINE
        return copy(
            regionName = regionName?.trim()?.takeIf { it.isNotEmpty() },
            onlineFriendsCount = onlineFriendsCount.coerceAtLeast(0),
            unreadImCount = unreadImCount.coerceAtLeast(0),
            voiceMuted = if (voiceActive) voiceMuted else false,
        )
    }

    companion object {
        val OFFLINE = SessionPresenceSnapshot(
            connected = false,
            regionName = null,
            onlineFriendsCount = 0,
            unreadImCount = 0,
            voiceActive = false,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
        )
    }
}

/**
 * Deterministic throttler for [SessionPresenceSnapshot] updates.
 *
 * - Suppresses duplicate snapshots (no-op when identical to the last emitted snapshot).
 * - Immediately emits high-priority transitions: connection state changes, region changes,
 *   voice active/mute toggles, away/busy presence changes, and unread IM arrivals.
 * - Throttles non-urgent churn (e.g. rapid bursts of friend online/offline updates at login)
 *   to at most once per [minIntervalMs], retaining the latest pending snapshot for flushing.
 */
internal class SessionPresenceThrottler(
    private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
) {
    private var lastPublished: SessionPresenceSnapshot? = null
    private var lastPublishedAtMs: Long = Long.MIN_VALUE
    private var pendingSnapshot: SessionPresenceSnapshot? = null

    fun currentPublished(): SessionPresenceSnapshot? = lastPublished

    fun hasPending(): Boolean = pendingSnapshot != null

    /**
     * Returns the remaining milliseconds until a deferred snapshot becomes eligible to flush,
     * or `null` when no snapshot is currently pending.
     */
    fun remainingDelayMs(nowMs: Long): Long? {
        if (pendingSnapshot == null) return null
        if (lastPublishedAtMs == Long.MIN_VALUE) return 0L
        return (minIntervalMs - (nowMs - lastPublishedAtMs)).coerceIn(0L, minIntervalMs)
    }

    /**
     * Evaluates [candidate] at [nowMs]. Returns the normalized snapshot if it should be published
     * immediately, or `null` if it was deduplicated or deferred by the throttle window.
     */
    fun submit(
        candidate: SessionPresenceSnapshot,
        nowMs: Long,
        forceImmediate: Boolean = false,
    ): SessionPresenceSnapshot? {
        val normalized = candidate.normalized()
        val previous = lastPublished
        if (previous == normalized) {
            pendingSnapshot = null
            return null
        }

        val immediate = forceImmediate ||
            previous == null ||
            isImmediatePriorityChange(previous, normalized) ||
            (nowMs - lastPublishedAtMs) >= minIntervalMs

        if (immediate) {
            lastPublished = normalized
            lastPublishedAtMs = nowMs
            pendingSnapshot = null
            return normalized
        }

        pendingSnapshot = normalized
        return null
    }

    /**
     * Flushes a deferred snapshot once [minIntervalMs] has elapsed (or immediately if [force] is `true`).
     */
    fun flushIfDue(nowMs: Long, force: Boolean = false): SessionPresenceSnapshot? {
        val pending = pendingSnapshot ?: return null
        if (!force && (nowMs - lastPublishedAtMs) < minIntervalMs) {
            return null
        }
        pendingSnapshot = null
        if (pending == lastPublished) return null
        lastPublished = pending
        lastPublishedAtMs = nowMs
        return pending
    }

    fun reset() {
        lastPublished = null
        lastPublishedAtMs = Long.MIN_VALUE
        pendingSnapshot = null
    }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS: Long = 750L

        internal fun isImmediatePriorityChange(
            previous: SessionPresenceSnapshot,
            current: SessionPresenceSnapshot,
        ): Boolean = previous.connected != current.connected ||
            previous.regionName != current.regionName ||
            previous.voiceActive != current.voiceActive ||
            previous.voiceMuted != current.voiceMuted ||
            previous.presenceStatus != current.presenceStatus ||
            current.unreadImCount > previous.unreadImCount
    }
}

/**
 * Lightweight shared store backing the Jetpack Glance presence widget and Quick Settings tiles.
 *
 * Persists the latest [SessionPresenceSnapshot] into a dedicated [android.content.SharedPreferences]
 * file while keeping an in-memory [StateFlow] for fast reads. All widget and tile updates are
 * strictly push-driven from [publish].
 */
object SessionPresenceStore {
    private const val PREFS_NAME = "linkpoint_session_presence"
    private const val KEY_CONNECTED = "connected"
    private const val KEY_REGION_NAME = "region_name"
    private const val KEY_ONLINE_FRIENDS = "online_friends"
    private const val KEY_UNREAD_IM = "unread_im"
    private const val KEY_VOICE_ACTIVE = "voice_active"
    private const val KEY_VOICE_MUTED = "voice_muted"
    private const val KEY_PRESENCE_STATUS = "presence_status"

    private val lock = Any()
    private val throttler = SessionPresenceThrottler()
    private val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _snapshot = MutableStateFlow(SessionPresenceSnapshot.OFFLINE)

    private var scheduledFlushCancel: (() -> Unit)? = null
    private var flushGeneration: Long = 0L

    @Volatile
    private var hydratedFromDisk = false

    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    internal var trailingFlushScheduler: (delayMs: Long, task: () -> Unit) -> () -> Unit =
        ::defaultTrailingFlushScheduler

    internal var widgetRefreshDispatcher: (Context, SessionPresenceSnapshot) -> Unit = { context, _ ->
        PresenceGlanceWidget.pushUpdate(context)
    }

    internal var tileRefreshDispatcher: (Context, SessionPresenceSnapshot) -> Unit = { context, _ ->
        requestQuickSettingsTilesRefresh(context)
    }

    internal var wearSyncDispatcher: (Context, SessionPresenceSnapshot) -> Unit = { context, snapshot ->
        val _ = WearPresencePublisher.publish(context, snapshot)
    }

    val snapshot: StateFlow<SessionPresenceSnapshot> = _snapshot.asStateFlow()

    fun read(context: Context): SessionPresenceSnapshot {
        if (hydratedFromDisk) return _snapshot.value
        val loaded = loadFromPreferences(context)
        synchronized(lock) {
            if (!hydratedFromDisk) {
                _snapshot.value = loaded
                hydratedFromDisk = true
            }
            return _snapshot.value
        }
    }

    /**
     * Reads the effective presence snapshot gated on whether [ViewerService] is currently running.
     * Returns [SessionPresenceSnapshot.OFFLINE] when [isServiceRunning] is `false`, and clears
     * stale persisted `connected=true` preferences during cold hydration after process death.
     */
    fun readEffective(
        context: Context,
        isServiceRunning: Boolean = ViewerService.isRunning,
    ): SessionPresenceSnapshot {
        if (!isServiceRunning) {
            val shouldClearStale = synchronized(lock) {
                if (!hydratedFromDisk) {
                    _snapshot.value = SessionPresenceSnapshot.OFFLINE
                    hydratedFromDisk = true
                    true
                } else {
                    false
                }
            }
            if (shouldClearStale && loadFromPreferences(context).connected) {
                saveToPreferences(context, SessionPresenceSnapshot.OFFLINE)
            }
            return SessionPresenceSnapshot.OFFLINE
        }
        return read(context)
    }

    /**
     * Publishes [candidate] if it passes deduplication and throttling.
     * Returns `true` when the store persisted and dispatched a push refresh.
     * When throttled, schedules a cancellable trailing [flushPending] call using
     * `context.applicationContext`.
     */
    fun publish(
        context: Context,
        candidate: SessionPresenceSnapshot,
        forceImmediate: Boolean = false,
    ): Boolean {
        val nowMs = clockMs()
        var cancelPrevious: (() -> Unit)? = null
        var scheduleDelayMs: Long? = null
        var scheduleGeneration = 0L

        val accepted = synchronized(lock) {
            hydratedFromDisk = true
            val emitted = throttler.submit(
                candidate = candidate,
                nowMs = nowMs,
                forceImmediate = forceImmediate,
            )
            if (emitted != null) {
                _snapshot.value = emitted
                flushGeneration++
                cancelPrevious = scheduledFlushCancel
                scheduledFlushCancel = null
            } else if (!throttler.hasPending()) {
                flushGeneration++
                cancelPrevious = scheduledFlushCancel
                scheduledFlushCancel = null
            } else if (scheduledFlushCancel == null) {
                flushGeneration++
                scheduleGeneration = flushGeneration
                scheduleDelayMs = throttler.remainingDelayMs(nowMs)
            }
            emitted
        }

        cancelPrevious?.invoke()

        if (accepted == null) {
            val delayMs = scheduleDelayMs
            if (delayMs != null) {
                scheduleTrailingFlush(context, delayMs, scheduleGeneration)
            }
            return false
        }

        commitPublished(context, accepted)
        return true
    }

    /**
     * Flushes any throttled trailing snapshot if its cooldown window has elapsed.
     */
    fun flushPending(context: Context, force: Boolean = false): Boolean {
        val nowMs = clockMs()
        var cancelPrevious: (() -> Unit)? = null
        var rescheduleDelayMs: Long? = null
        var scheduleGeneration = 0L

        val accepted = synchronized(lock) {
            flushGeneration++
            cancelPrevious = scheduledFlushCancel
            scheduledFlushCancel = null
            val flushed = throttler.flushIfDue(nowMs = nowMs, force = force)
            if (flushed != null) {
                _snapshot.value = flushed
            } else if (throttler.hasPending()) {
                scheduleGeneration = flushGeneration
                rescheduleDelayMs = throttler.remainingDelayMs(nowMs)
            }
            flushed
        }

        cancelPrevious?.invoke()

        if (accepted == null) {
            val delayMs = rescheduleDelayMs
            if (delayMs != null) {
                scheduleTrailingFlush(context, delayMs, scheduleGeneration)
            }
            return false
        }

        commitPublished(context, accepted)
        return true
    }

    internal fun resetForTesting() {
        val cancelPrevious = synchronized(lock) {
            flushGeneration++
            val prev = scheduledFlushCancel
            scheduledFlushCancel = null
            throttler.reset()
            _snapshot.value = SessionPresenceSnapshot.OFFLINE
            hydratedFromDisk = false
            prev
        }
        cancelPrevious?.invoke()
        clockMs = { System.currentTimeMillis() }
        trailingFlushScheduler = ::defaultTrailingFlushScheduler
        widgetRefreshDispatcher = { context, _ -> PresenceGlanceWidget.pushUpdate(context) }
        tileRefreshDispatcher = { context, _ -> requestQuickSettingsTilesRefresh(context) }
        wearSyncDispatcher = { context, snapshot -> val _ = WearPresencePublisher.publish(context, snapshot) }
    }

    private fun defaultTrailingFlushScheduler(delayMs: Long, task: () -> Unit): () -> Unit {
        val job = flushScope.launch {
            if (delayMs > 0L) {
                delay(delayMs)
            }
            task()
        }
        return { job.cancel() }
    }

    private fun scheduleTrailingFlush(context: Context, delayMs: Long, generation: Long) {
        val appContext = context.applicationContext ?: context
        var executed = false
        val handle = trailingFlushScheduler(delayMs) {
            executed = true
            val _ = flushPending(appContext, force = false)
        }
        val shouldCancel = synchronized(lock) {
            if (flushGeneration == generation && throttler.hasPending() && scheduledFlushCancel == null) {
                scheduledFlushCancel = handle
                false
            } else {
                !executed
            }
        }
        if (shouldCancel) {
            handle()
        }
    }

    private fun commitPublished(context: Context, accepted: SessionPresenceSnapshot) {
        saveToPreferences(context, accepted)
        val _ = runCatching { widgetRefreshDispatcher(context, accepted) }
        val _ = runCatching { tileRefreshDispatcher(context, accepted) }
        val _ = runCatching { wearSyncDispatcher(context, accepted) }
    }

    private fun loadFromPreferences(context: Context): SessionPresenceSnapshot {
        val prefs = runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: return SessionPresenceSnapshot.OFFLINE

        val connected = prefs.getBoolean(KEY_CONNECTED, false)
        if (!connected) return SessionPresenceSnapshot.OFFLINE
        return SessionPresenceSnapshot(
            connected = true,
            regionName = prefs.getString(KEY_REGION_NAME, null),
            onlineFriendsCount = prefs.getInt(KEY_ONLINE_FRIENDS, 0),
            unreadImCount = prefs.getInt(KEY_UNREAD_IM, 0),
            voiceActive = prefs.getBoolean(KEY_VOICE_ACTIVE, false),
            voiceMuted = prefs.getBoolean(KEY_VOICE_MUTED, false),
            presenceStatus = PresenceStatus.fromKey(prefs.getString(KEY_PRESENCE_STATUS, null)),
        ).normalized()
    }

    private fun saveToPreferences(context: Context, snapshot: SessionPresenceSnapshot) {
        val prefs = runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: return

        val _ = runCatching {
            prefs.edit {
                putBoolean(KEY_CONNECTED, snapshot.connected)
                putString(KEY_REGION_NAME, snapshot.regionName)
                putInt(KEY_ONLINE_FRIENDS, snapshot.onlineFriendsCount)
                putInt(KEY_UNREAD_IM, snapshot.unreadImCount)
                putBoolean(KEY_VOICE_ACTIVE, snapshot.voiceActive)
                putBoolean(KEY_VOICE_MUTED, snapshot.voiceMuted)
                putString(KEY_PRESENCE_STATUS, snapshot.presenceStatus.name)
            }
        }
    }
}
