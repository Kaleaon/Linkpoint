package app.linkpoint.viewer.wear

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.QuickRoutineStatus
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.wear.WearCameraCaptureState
import app.linkpoint.core.wear.WearCameraStatusSnapshot
import app.linkpoint.core.wear.WearCommand
import app.linkpoint.core.wear.WearDataLayerPaths
import app.linkpoint.core.wear.WearImPreview
import app.linkpoint.core.wear.WearImUnreadSnapshot
import app.linkpoint.core.wear.WearNearbyAvatar
import app.linkpoint.core.wear.WearPresenceKeys
import app.linkpoint.core.wear.WearRadarSnapshot
import app.linkpoint.core.wear.WearRoutineRunState
import app.linkpoint.viewer.LocaleRefreshCoordinator
import app.linkpoint.viewer.SessionPresenceSnapshot
import app.linkpoint.viewer.SessionPresenceStore
import app.linkpoint.viewer.ViewerService
import app.linkpoint.viewer.locale.AppLocaleController
import com.google.android.gms.wearable.DataMap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

class WearDataLayerBridgeTest {
    private class InMemorySharedPreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(values)

        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = values[key] as? MutableSet<String> ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = EditorImpl()

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class EditorImpl : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.toMutableSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = null
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) values.clear()
                for ((k, v) in pending) {
                    if (v == null) values.remove(k) else values[k] = v
                }
            }
        }
    }

    private class StubContext(
        val prefs: SharedPreferences = InMemorySharedPreferences(),
    ) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    }

    private lateinit var context: StubContext

    @Before
    fun setUp() {
        context = StubContext()
        SessionPresenceStore.resetForTesting()
        SessionPresenceStore.widgetRefreshDispatcher = { _, _ -> }
        SessionPresenceStore.tileRefreshDispatcher = { _, _ -> }
        SessionPresenceStore.wearSyncDispatcher = { _, _ -> }
        WearPresencePublisher.resetForTesting()
        ViewerService.isRunning = false
        ViewerService.activeInstance = null
    }

    @After
    fun tearDown() {
        SessionPresenceStore.resetForTesting()
        WearPresencePublisher.resetForTesting()
        ViewerService.isRunning = false
        ViewerService.activeInstance = null
    }

    @Test
    fun `codec round-trips connected snapshot through DataMap`() {
        val original = SessionPresenceSnapshot(
            connected = true,
            regionName = "  Morris  ",
            onlineFriendsCount = 9,
            unreadImCount = 4,
            voiceActive = true,
            voiceMuted = true,
            presenceStatus = PresenceStatus.AWAY,
        )

        val dataMap = SessionPresenceDataMapCodec.toDataMap(original, updatedAtMs = 99_000L)
        assertEquals(99_000L, dataMap.getLong(WearPresenceKeys.UPDATED_AT_MS))

        val decoded = SessionPresenceDataMapCodec.fromDataMap(dataMap)
        assertTrue(decoded.connected)
        assertEquals("Morris", decoded.regionName)
        assertEquals(9, decoded.onlineFriendsCount)
        assertEquals(4, decoded.unreadImCount)
        assertTrue(decoded.voiceActive)
        assertTrue(decoded.voiceMuted)
        assertEquals(PresenceStatus.AWAY, decoded.presenceStatus)
    }

    @Test
    fun `codec normalizes offline DataMap payload`() {
        val dataMap = DataMap().apply {
            putBoolean(WearPresenceKeys.CONNECTED, false)
            putString(WearPresenceKeys.REGION_NAME, "ShouldBeIgnored")
            putInt(WearPresenceKeys.ONLINE_FRIENDS_COUNT, 7)
            putInt(WearPresenceKeys.UNREAD_IM_COUNT, 2)
            putBoolean(WearPresenceKeys.VOICE_ACTIVE, true)
            putBoolean(WearPresenceKeys.VOICE_MUTED, true)
            putString(WearPresenceKeys.PRESENCE_STATUS, PresenceStatus.BUSY.name)
        }

        val decoded = SessionPresenceDataMapCodec.fromDataMap(dataMap)
        assertEquals(SessionPresenceSnapshot.OFFLINE, decoded)
        assertNull(decoded.regionName)
    }

    @Test
    fun `publisher degrades cleanly when Play Services Wearable is unavailable`() {
        val published = mutableListOf<Pair<String, DataMap>>()
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { false }
        WearPresencePublisher.dataGateway = WearableDataGateway { _, path, map, _ ->
            published += path to map
        }

        val snapshot = SessionPresenceSnapshot(connected = true, regionName = "Ahern", onlineFriendsCount = 2)
        assertFalse(WearPresencePublisher.publish(context, snapshot))
        assertTrue(published.isEmpty())
    }

    @Test
    fun `publisher throttles rapid friend-count churn but immediately emits priority changes`() {
        var now = 10_000L
        val published = mutableListOf<SessionPresenceSnapshot>()
        WearPresencePublisher.clockMs = { now }
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { true }
        WearPresencePublisher.markWatchConnected()
        WearPresencePublisher.dataGateway = WearableDataGateway { _, path, map, _ ->
            assertEquals(WearDataLayerPaths.PRESENCE_DATA_PATH, path)
            published += SessionPresenceDataMapCodec.fromDataMap(map)
        }

        val initial = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 3,
            unreadImCount = 0,
            voiceActive = true,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
        )
        assertTrue(WearPresencePublisher.publish(context, initial))
        assertEquals(1, published.size)

        // Rapid friend-count churn within 1.5s throttle window is deferred.
        now += 400L
        assertFalse(WearPresencePublisher.publish(context, initial.copy(onlineFriendsCount = 4)))
        assertEquals(1, published.size)

        // Voice mute toggle is a priority change and emits immediately.
        now += 200L
        val muted = initial.copy(onlineFriendsCount = 4, voiceMuted = true)
        assertTrue(WearPresencePublisher.publish(context, muted))
        assertEquals(2, published.size)
        assertTrue(published.last().voiceMuted)

        // Friend-count churn after window elapses flushes cleanly.
        now += 500L
        assertFalse(WearPresencePublisher.publish(context, muted.copy(onlineFriendsCount = 5)))
        now += WearPresencePublisher.WEAR_MIN_INTERVAL_MS
        assertTrue(WearPresencePublisher.flushPending(context))
        assertEquals(3, published.size)
        assertEquals(5, published.last().onlineFriendsCount)
    }

    @Test
    fun `publisher schedules trailing flush so deferred non-priority updates are eventually delivered`() {
        var now = 20_000L
        val published = mutableListOf<Pair<SessionPresenceSnapshot, Boolean>>()
        val scheduledTasks = mutableListOf<Pair<Long, () -> Unit>>()
        var cancelledCount = 0

        WearPresencePublisher.clockMs = { now }
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { true }
        WearPresencePublisher.markWatchConnected()
        WearPresencePublisher.trailingFlushScheduler = { delayMs, task ->
            scheduledTasks += delayMs to task
            { cancelledCount++ }
        }
        WearPresencePublisher.dataGateway = WearableDataGateway { _, path, map, urgent ->
            assertEquals(WearDataLayerPaths.PRESENCE_DATA_PATH, path)
            published += SessionPresenceDataMapCodec.fromDataMap(map) to urgent
        }

        val initial = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 3,
            unreadImCount = 2,
        )
        assertTrue(WearPresencePublisher.publish(context, initial))
        assertEquals(1, published.size)
        assertTrue(published.last().second) // initial publish is urgent
        assertTrue(scheduledTasks.isEmpty())

        // Non-priority friend-count and read-IM update within 1.5s throttle window schedules a trailing flush.
        now += 400L
        val deferred = initial.copy(onlineFriendsCount = 6, unreadImCount = 0)
        assertFalse(WearPresencePublisher.publish(context, deferred))
        assertEquals(1, published.size)
        assertEquals(1, scheduledTasks.size)
        assertEquals(WearPresencePublisher.WEAR_MIN_INTERVAL_MS - 400L, scheduledTasks.single().first)

        // Advance clock past throttle window and run scheduled trailing flush task.
        now += scheduledTasks.single().first
        scheduledTasks.single().second.invoke()

        assertEquals(2, published.size)
        assertEquals(deferred, published.last().first)
        assertFalse(published.last().second) // trailing flush is non-urgent
        assertEquals(1, cancelledCount)
    }

    @Test
    fun `publisher forceImmediate bypasses deduplication for identical snapshots and computes urgent flag`() {
        var now = 30_000L
        val published = mutableListOf<Pair<SessionPresenceSnapshot, Boolean>>()

        WearPresencePublisher.clockMs = { now }
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { true }
        WearPresencePublisher.markWatchConnected()
        WearPresencePublisher.trailingFlushScheduler = { _, _ -> {} }
        WearPresencePublisher.dataGateway = WearableDataGateway { _, path, map, urgent ->
            assertEquals(WearDataLayerPaths.PRESENCE_DATA_PATH, path)
            published += SessionPresenceDataMapCodec.fromDataMap(map) to urgent
        }

        val snapshot = SessionPresenceSnapshot(
            connected = true,
            regionName = "Morris",
            onlineFriendsCount = 5,
            unreadImCount = 1,
        )
        assertTrue(WearPresencePublisher.publish(context, snapshot))
        assertEquals(1, published.size)
        assertTrue(published.last().second) // initial publish is urgent

        // Identical snapshot without forceImmediate is deduplicated.
        now += 100L
        assertFalse(WearPresencePublisher.publish(context, snapshot, forceImmediate = false))
        assertEquals(1, published.size)

        // Identical snapshot WITH forceImmediate (e.g., WearCommand.RequestSync) is re-dispatched as urgent.
        now += 100L
        assertTrue(WearPresencePublisher.publish(context, snapshot, forceImmediate = true))
        assertEquals(2, published.size)
        assertEquals(snapshot, published.last().first)
        assertTrue(published.last().second)

        // Non-priority update after throttle window elapses is emitted with urgent = false.
        now += WearPresencePublisher.WEAR_MIN_INTERVAL_MS
        val friendsChanged = snapshot.copy(onlineFriendsCount = 6)
        assertTrue(WearPresencePublisher.publish(context, friendsChanged, forceImmediate = false))
        assertEquals(3, published.size)
        assertEquals(friendsChanged, published.last().first)
        assertFalse(published.last().second)

        // Priority update (region change) is emitted immediately with urgent = true.
        now += 100L
        val regionChanged = friendsChanged.copy(regionName = "Ahern")
        assertTrue(WearPresencePublisher.publish(context, regionChanged, forceImmediate = false))
        assertEquals(4, published.size)
        assertEquals(regionChanged, published.last().first)
        assertTrue(published.last().second)
    }

    @Test
    fun `command coordinator dispatches voice mute, away, set presence, and teleport home`() {
        val syncedSnapshots = mutableListOf<SessionPresenceSnapshot>()
        SessionPresenceStore.wearSyncDispatcher = { _, snap -> syncedSnapshots += snap }

        val connectedVoice = SessionPresenceSnapshot(
            connected = true,
            regionName = "Help Island",
            onlineFriendsCount = 6,
            unreadImCount = 1,
            voiceActive = true,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
        )
        ViewerService.isRunning = true
        val _ = SessionPresenceStore.publish(context, connectedVoice, forceImmediate = true)
        syncedSnapshots.clear()

        var muted = false
        var currentPresence = PresenceStatus.ONLINE
        var teleportHomeCount = 0

        val muteResult = WearCommandCoordinator.execute(
            context = context,
            command = WearCommand.ToggleVoiceMute,
            isServiceRunning = true,
            hostAvailable = true,
            isSessionConnected = true,
            onToggleVoiceMute = { muted = !muted },
            readMutedAfterToggle = { muted },
            onSetPresenceStatus = { currentPresence = it },
            onTeleportHome = {
                teleportHomeCount++
                true
            },
            onForceWearSync = { _, snap -> syncedSnapshots += snap },
        )
        assertTrue(muteResult.executed)
        assertTrue(muted)
        assertTrue(muteResult.publishedSnapshot.voiceMuted)
        assertTrue(syncedSnapshots.last().voiceMuted)

        val awayResult = WearCommandCoordinator.execute(
            context = context,
            command = WearCommand.ToggleAway,
            isServiceRunning = true,
            hostAvailable = true,
            isSessionConnected = true,
            onToggleVoiceMute = { muted = !muted },
            readMutedAfterToggle = { muted },
            onSetPresenceStatus = { currentPresence = it },
            onTeleportHome = {
                teleportHomeCount++
                true
            },
            onForceWearSync = { _, snap -> syncedSnapshots += snap },
        )
        assertTrue(awayResult.executed)
        assertEquals(PresenceStatus.AWAY, currentPresence)
        assertEquals(PresenceStatus.AWAY, awayResult.publishedSnapshot.presenceStatus)

        val busyResult = WearCommandCoordinator.execute(
            context = context,
            command = WearCommand.SetPresence(PresenceStatus.BUSY),
            isServiceRunning = true,
            hostAvailable = true,
            isSessionConnected = true,
            onToggleVoiceMute = { muted = !muted },
            readMutedAfterToggle = { muted },
            onSetPresenceStatus = { currentPresence = it },
            onTeleportHome = {
                teleportHomeCount++
                true
            },
            onForceWearSync = { _, snap -> syncedSnapshots += snap },
        )
        assertTrue(busyResult.executed)
        assertEquals(PresenceStatus.BUSY, currentPresence)
        assertEquals(PresenceStatus.BUSY, busyResult.publishedSnapshot.presenceStatus)

        val tpResult = WearCommandCoordinator.execute(
            context = context,
            command = WearCommand.TeleportHome,
            isServiceRunning = true,
            hostAvailable = true,
            isSessionConnected = true,
            onToggleVoiceMute = { muted = !muted },
            readMutedAfterToggle = { muted },
            onSetPresenceStatus = { currentPresence = it },
            onTeleportHome = {
                teleportHomeCount++
                true
            },
            onForceWearSync = { _, snap -> syncedSnapshots += snap },
        )
        assertTrue(tpResult.executed)
        assertEquals(1, teleportHomeCount)
    }

    @Test
    fun `command coordinator blocks actions and syncs offline when disconnected`() {
        val forcedSyncs = mutableListOf<SessionPresenceSnapshot>()
        var teleportHomeCount = 0

        val result = WearCommandCoordinator.execute(
            context = context,
            command = WearCommand.TeleportHome,
            isServiceRunning = false,
            hostAvailable = false,
            isSessionConnected = false,
            onToggleVoiceMute = {},
            readMutedAfterToggle = { false },
            onSetPresenceStatus = {},
            onTeleportHome = {
                teleportHomeCount++
                true
            },
            onForceWearSync = { _, snap -> forcedSyncs += snap },
        )
        assertFalse(result.executed)
        assertEquals(0, teleportHomeCount)
        assertEquals(SessionPresenceSnapshot.OFFLINE, result.publishedSnapshot)
        assertEquals(listOf(SessionPresenceSnapshot.OFFLINE), forcedSyncs)
    }

    @Test
    fun `command coordinator handles TOCTOU disconnect exception during teleportHome gracefully`() {
        val forcedSyncs = mutableListOf<SessionPresenceSnapshot>()
        ViewerService.isRunning = true
        val connected = SessionPresenceSnapshot(connected = true, regionName = "Ahern", onlineFriendsCount = 2)
        val _ = SessionPresenceStore.publish(context, connected, forceImmediate = true)

        val result = WearCommandCoordinator.execute(
            context = context,
            command = WearCommand.TeleportHome,
            isServiceRunning = true,
            hostAvailable = true,
            isSessionConnected = true,
            onToggleVoiceMute = {},
            readMutedAfterToggle = { false },
            onSetPresenceStatus = {},
            onTeleportHome = { throw IllegalStateException("Session disconnected") },
            onForceWearSync = { _, snap -> forcedSyncs += snap },
        )
        assertFalse(result.executed)
        assertEquals(SessionPresenceSnapshot.OFFLINE, result.publishedSnapshot)
        assertEquals(listOf(SessionPresenceSnapshot.OFFLINE), forcedSyncs)
        assertEquals(SessionPresenceSnapshot.OFFLINE, SessionPresenceStore.read(context))
    }

    @Test
    fun `publisher suppresses DataClient IPCs and trailing flushes when no watch is connected and reuses negative cache`() {
        var now = 100_000L
        var probeCount = 0
        var scheduledFlushCount = 0
        val published = mutableListOf<Pair<SessionPresenceSnapshot, Boolean>>()

        WearPresencePublisher.clockMs = { now }
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { true }
        WearPresencePublisher.nodeProbe = WearableNodeProbe { _, onResult ->
            probeCount++
            onResult(false)
        }
        WearPresencePublisher.trailingFlushScheduler = { _, _ ->
            scheduledFlushCount++
            {}
        }
        WearPresencePublisher.dataGateway = WearableDataGateway { _, _, map, urgent ->
            published += SessionPresenceDataMapCodec.fromDataMap(map) to urgent
        }

        val initial = SessionPresenceSnapshot(connected = true, regionName = "Ahern", onlineFriendsCount = 3)
        assertFalse(WearPresencePublisher.publish(context, initial))
        assertEquals(1, probeCount)
        assertTrue(published.isEmpty())
        assertEquals(0, scheduledFlushCount)

        // Repeated publishes (including priority and forced updates) reuse the negative cache without re-probing.
        now += 60_000L
        assertFalse(WearPresencePublisher.publish(context, initial.copy(regionName = "Morris")))
        now += WearPresencePublisher.NEGATIVE_NODE_PROBE_TTL_MS - 61_000L
        assertFalse(WearPresencePublisher.publish(context, initial.copy(voiceMuted = true), forceImmediate = true))
        assertEquals(1, probeCount)
        assertTrue(published.isEmpty())
        assertEquals(0, scheduledFlushCount)

        // Once the negative-cache TTL elapses, a fresh probe is issued.
        now += 1_000L
        assertFalse(WearPresencePublisher.publish(context, initial.copy(onlineFriendsCount = 4)))
        assertEquals(2, probeCount)
        assertTrue(published.isEmpty())
        assertEquals(0, scheduledFlushCount)
    }

    @Test
    fun `publisher async node probe discovering connected watch immediately publishes latest effective snapshot`() {
        var now = 200_000L
        val probeCallbacks = mutableListOf<(Boolean) -> Unit>()
        val published = mutableListOf<Pair<SessionPresenceSnapshot, Boolean>>()

        val activeSnapshot = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 4,
            unreadImCount = 1,
        )
        ViewerService.isRunning = true
        val _ = SessionPresenceStore.publish(context, activeSnapshot, forceImmediate = true)

        WearPresencePublisher.clockMs = { now }
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { true }
        WearPresencePublisher.nodeProbe = WearableNodeProbe { _, onResult ->
            probeCallbacks += onResult
        }
        WearPresencePublisher.trailingFlushScheduler = { _, _ -> {} }
        WearPresencePublisher.dataGateway = WearableDataGateway { _, path, map, urgent ->
            assertEquals(WearDataLayerPaths.PRESENCE_DATA_PATH, path)
            published += SessionPresenceDataMapCodec.fromDataMap(map) to urgent
        }

        // First publish triggers an async probe and does not emit yet.
        assertFalse(WearPresencePublisher.publish(context, activeSnapshot))
        assertEquals(1, probeCallbacks.size)
        assertTrue(published.isEmpty())

        // Concurrent publish while probe is in flight does not fire a duplicate probe.
        now += 200L
        assertFalse(WearPresencePublisher.publish(context, activeSnapshot.copy(onlineFriendsCount = 5)))
        assertEquals(1, probeCallbacks.size)
        assertTrue(published.isEmpty())

        // Async probe discovers a watch -> immediately publishes latest effective snapshot.
        probeCallbacks.single().invoke(true)
        assertEquals(1, published.size)
        assertEquals(activeSnapshot, published.single().first)
        assertTrue(published.single().second)

        // Subsequent priority update publishes directly without re-probing.
        now += 300L
        val regionChanged = activeSnapshot.copy(regionName = "Morris")
        assertTrue(WearPresencePublisher.publish(context, regionChanged))
        assertEquals(1, probeCallbacks.size)
        assertEquals(2, published.size)
        assertEquals(regionChanged, published.last().first)
    }

    @Test
    fun `watch connect and disconnect capability transitions sync immediately and cancel trailing flushes`() {
        var now = 300_000L
        var probeCount = 0
        var cancelledCount = 0
        val scheduledTasks = mutableListOf<Pair<Long, () -> Unit>>()
        val published = mutableListOf<Pair<SessionPresenceSnapshot, Boolean>>()

        val activeSnapshot = SessionPresenceSnapshot(
            connected = true,
            regionName = "Help Island",
            onlineFriendsCount = 2,
        )
        ViewerService.isRunning = true
        val _ = SessionPresenceStore.publish(context, activeSnapshot, forceImmediate = true)

        WearPresencePublisher.clockMs = { now }
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { true }
        WearPresencePublisher.nodeProbe = WearableNodeProbe { _, onResult ->
            probeCount++
            onResult(false)
        }
        WearPresencePublisher.trailingFlushScheduler = { delayMs, task ->
            scheduledTasks += delayMs to task
            { cancelledCount++ }
        }
        WearPresencePublisher.dataGateway = WearableDataGateway { _, _, map, urgent ->
            published += SessionPresenceDataMapCodec.fromDataMap(map) to urgent
        }

        // Unrelated capability name is ignored.
        WearCommandCoordinator.onCompanionCapabilityChanged(
            context = context,
            capabilityName = "unrelated_capability",
            hasConnectedWatch = true,
        )
        assertTrue(published.isEmpty())

        // Companion capability connect triggers an immediate forced urgent sync.
        WearCommandCoordinator.onCompanionCapabilityChanged(
            context = context,
            capabilityName = WearPresencePublisher.WEAR_COMPANION_CAPABILITY,
            hasConnectedWatch = true,
        )
        assertEquals(1, published.size)
        assertEquals(activeSnapshot, published.last().first)
        assertTrue(published.last().second)

        // Schedule a trailing flush for a non-priority friend-count update.
        now += 300L
        assertFalse(WearPresencePublisher.publish(context, activeSnapshot.copy(onlineFriendsCount = 3)))
        assertEquals(1, scheduledTasks.size)
        assertEquals(0, cancelledCount)

        // Companion capability disconnect cancels pending flush, resets throttler, and suppresses further publishes.
        now += 100L
        WearCommandCoordinator.onCompanionCapabilityChanged(
            context = context,
            capabilityName = WearPresencePublisher.WEAR_COMPANION_CAPABILITY,
            hasConnectedWatch = false,
        )
        assertEquals(1, cancelledCount)

        // Running the stale trailing flush callback or publishing while disconnected is a no-op with zero probes.
        now += WearPresencePublisher.WEAR_MIN_INTERVAL_MS
        scheduledTasks.single().second.invoke()
        assertFalse(WearPresencePublisher.publish(context, activeSnapshot.copy(regionName = "Morris")))
        assertEquals(1, published.size)
        assertEquals(0, probeCount)

        // Reconnecting immediately syncs again (throttler was reset on disconnect).
        WearCommandCoordinator.onCompanionCapabilityChanged(
            context = context,
            capabilityName = WearPresencePublisher.WEAR_COMPANION_CAPABILITY,
            hasConnectedWatch = true,
        )
        assertEquals(2, published.size)
        assertEquals(activeSnapshot, published.last().first)
        assertTrue(published.last().second)
    }

    @Test
    fun `WearCommand RequestSync wakes closed negative-cached publisher and dispatches urgent reply`() {
        var now = 400_000L
        var probeCount = 0
        val published = mutableListOf<Pair<SessionPresenceSnapshot, Boolean>>()

        val activeSnapshot = SessionPresenceSnapshot(
            connected = true,
            regionName = "Sandboxes",
            onlineFriendsCount = 7,
            unreadImCount = 2,
        )
        ViewerService.isRunning = true
        val _ = SessionPresenceStore.publish(context, activeSnapshot, forceImmediate = true)

        WearPresencePublisher.clockMs = { now }
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { true }
        WearPresencePublisher.nodeProbe = WearableNodeProbe { _, onResult ->
            probeCount++
            onResult(false)
        }
        WearPresencePublisher.trailingFlushScheduler = { _, _ -> {} }
        WearPresencePublisher.dataGateway = WearableDataGateway { _, _, map, urgent ->
            published += SessionPresenceDataMapCodec.fromDataMap(map) to urgent
        }

        // Populate the negative probe cache.
        assertFalse(WearPresencePublisher.publish(context, activeSnapshot))
        assertEquals(1, probeCount)
        assertTrue(published.isEmpty())

        // Incoming RequestSync from an older watch build wakes the publisher and replies immediately as urgent.
        now += 5_000L
        val result = WearCommandCoordinator.execute(
            context = context,
            command = WearCommand.RequestSync,
            isServiceRunning = true,
            hostAvailable = true,
            isSessionConnected = true,
            onToggleVoiceMute = {},
            readMutedAfterToggle = { false },
            onSetPresenceStatus = {},
            onTeleportHome = { false },
        )
        assertTrue(result.executed)
        assertEquals(activeSnapshot, result.publishedSnapshot)
        assertEquals(1, published.size)
        assertEquals(activeSnapshot, published.single().first)
        assertTrue(published.single().second)
    }

    @Test
    fun `publisher suppresses urgent flag and widens throttle to 5s when constrained or in Battery Saver`() {
        var now = 500_000L
        val published = mutableListOf<Pair<SessionPresenceSnapshot, Boolean>>()
        val scheduledTasks = mutableListOf<Pair<Long, () -> Unit>>()

        WearPresencePublisher.clockMs = { now }
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { true }
        WearPresencePublisher.powerPolicy = WearablePowerPolicy { true }
        WearPresencePublisher.markWatchConnected()
        WearPresencePublisher.trailingFlushScheduler = { delayMs, task ->
            scheduledTasks += delayMs to task
            {}
        }
        WearPresencePublisher.dataGateway = WearableDataGateway { _, _, map, urgent ->
            published += SessionPresenceDataMapCodec.fromDataMap(map) to urgent
        }

        // Initial non-forced publish succeeds but suppresses setUrgent().
        val initial = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 3,
        )
        assertTrue(WearPresencePublisher.publish(context, initial, forceImmediate = false))
        assertEquals(1, published.size)
        assertFalse(published.last().second)

        // Priority change (region change) still emits immediately, but without setUrgent().
        now += 500L
        val regionChanged = initial.copy(regionName = "Morris")
        assertTrue(WearPresencePublisher.publish(context, regionChanged, forceImmediate = false))
        assertEquals(2, published.size)
        assertEquals(regionChanged, published.last().first)
        assertFalse(published.last().second)

        // Non-priority update after 1.5s (normal window) is still throttled under the 5s constrained window.
        now += WearPresencePublisher.WEAR_MIN_INTERVAL_MS
        val friendUpdate = regionChanged.copy(onlineFriendsCount = 4)
        assertFalse(WearPresencePublisher.publish(context, friendUpdate, forceImmediate = false))
        assertEquals(2, published.size)
        assertEquals(1, scheduledTasks.size)
        assertEquals(
            WearPresencePublisher.CONSTRAINED_WEAR_MIN_INTERVAL_MS - WearPresencePublisher.WEAR_MIN_INTERVAL_MS,
            scheduledTasks.single().first,
        )

        // Still not due just before 5s elapses.
        now += scheduledTasks.single().first - 1L
        assertFalse(WearPresencePublisher.flushPending(context))
        assertEquals(2, published.size)

        // Flushes at 5s with urgent = false.
        now += 1L
        assertTrue(WearPresencePublisher.flushPending(context))
        assertEquals(3, published.size)
        assertEquals(friendUpdate, published.last().first)
        assertFalse(published.last().second)

        // Explicit forceImmediate = true stays urgent even while constrained / in Battery Saver.
        now += 100L
        assertTrue(WearPresencePublisher.publish(context, friendUpdate, forceImmediate = true))
        assertEquals(4, published.size)
        assertEquals(friendUpdate, published.last().first)
        assertTrue(published.last().second)
    }

    @Test
    fun `companion publisher gates on watch connection, deduplicates unchanged payloads, and widens constrained intervals`() {
        var now = 10_000L
        var constrained = false
        val dispatched = mutableListOf<Triple<String, DataMap, Boolean>>()

        WearPresencePublisher.clockMs = { now }
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { true }
        WearPresencePublisher.nodeProbe = WearableNodeProbe { _, onResult -> onResult(false) }
        WearPresencePublisher.powerPolicy = WearablePowerPolicy { constrained }
        WearPresencePublisher.dataGateway = WearableDataGateway { _, path, dataMap, urgent ->
            dispatched += Triple(path, dataMap, urgent)
        }

        val imSnap = WearImUnreadSnapshot(
            connected = true,
            threads = listOf(
                WearImPreview(
                    peerId = "11111111-2222-3333-4444-555555555555",
                    peerName = "Alice",
                    lastMessagePreview = "Meet at Ahern?",
                    unreadCount = 2,
                    timestampMs = 1_000L,
                ),
            ),
        )
        val radarSnap = WearRadarSnapshot(
            connected = true,
            avatars = listOf(WearNearbyAvatar("av-1", "Bob", 12.5)),
            totalCount = 1,
        )

        // No watch connected -> no DataItems dispatched.
        assertFalse(WearCompanionPublisher.publishUnreadIms(context, imSnap))
        assertFalse(WearCompanionPublisher.publishNearbyRadar(context, radarSnap))
        assertTrue(dispatched.isEmpty())

        // Mark watch connected -> publishes each path once with urgent = false for background lists.
        WearPresencePublisher.markWatchConnected()
        assertTrue(WearCompanionPublisher.publishUnreadIms(context, imSnap))
        assertTrue(WearCompanionPublisher.publishNearbyRadar(context, radarSnap))
        assertEquals(2, dispatched.size)
        assertEquals(WearDataLayerPaths.IM_UNREAD_DATA_PATH, dispatched[0].first)
        assertFalse(dispatched[0].third)
        assertEquals(WearDataLayerPaths.RADAR_NEARBY_DATA_PATH, dispatched[1].first)
        assertFalse(dispatched[1].third)

        // Unchanged payload is skipped even after throttle window elapses.
        now += 30_000L
        assertFalse(WearCompanionPublisher.publishUnreadIms(context, imSnap.copy(updatedAtMs = now)))
        assertFalse(WearCompanionPublisher.publishNearbyRadar(context, radarSnap.copy(updatedAtMs = now)))
        assertEquals(2, dispatched.size)

        // Constrained / Battery Saver widens radar throttle from 4s to 12s.
        constrained = true
        val radarSnap2 = radarSnap.copy(avatars = listOf(WearNearbyAvatar("av-1", "Bob", 8.0)))
        assertTrue(WearCompanionPublisher.publishNearbyRadar(context, radarSnap2))
        assertEquals(3, dispatched.size)

        now += WearCompanionPublisher.RADAR_MIN_INTERVAL_MS
        val radarSnap3 = radarSnap.copy(avatars = listOf(WearNearbyAvatar("av-1", "Bob", 4.0)))
        assertFalse(WearCompanionPublisher.publishNearbyRadar(context, radarSnap3))

        now += WearCompanionPublisher.CONSTRAINED_RADAR_MIN_INTERVAL_MS
        assertTrue(WearCompanionPublisher.publishNearbyRadar(context, radarSnap3))
        assertEquals(4, dispatched.size)
        assertFalse(dispatched.last().third)

        // Camera status publishes immediately without throttle.
        val camSnap = WearCameraStatusSnapshot(state = WearCameraCaptureState.SAVED, fileName = "shot.jpg")
        assertTrue(WearCompanionPublisher.publishCameraStatus(context, camSnap))
        assertEquals(WearDataLayerPaths.CAMERA_STATUS_DATA_PATH, dispatched.last().first)
        assertEquals(
            camSnap.copy(updatedAtMs = now),
            WearCompanionDataMapCodec.cameraStatusFromDataMap(dispatched.last().second),
        )
    }

    @Test
    fun `command coordinator routes interactive commands when connected and rejects them when offline`() {
        val peerId = "11111111-2222-3333-4444-555555555555"
        val offlineSyncs = mutableListOf<SessionPresenceSnapshot>()
        var imReplies = 0
        var routinesStarted = 0
        var routinesStopped = 0
        var snapshotsCaptured = 0

        val interactiveCommands = listOf(
            WearCommand.SendImReply(peerId = peerId, message = "On my way", peerName = "Alice"),
            WearCommand.RunQuickRoutine("photo_studio"),
            WearCommand.StopQuickRoutine,
            WearCommand.CaptureSnapshot(countdownSeconds = 3),
        )

        // Disconnected: every interactive command is rejected with an offline sync.
        for (cmd in interactiveCommands) {
            val res = WearCommandCoordinator.execute(
                context = context,
                command = cmd,
                isServiceRunning = false,
                hostAvailable = false,
                isSessionConnected = false,
                onToggleVoiceMute = {},
                readMutedAfterToggle = { false },
                onSetPresenceStatus = {},
                onTeleportHome = { false },
                onSendImReply = { _, _, _ ->
                    imReplies++
                    true
                },
                onRunQuickRoutine = {
                    routinesStarted++
                    true
                },
                onStopQuickRoutine = {
                    routinesStopped++
                    true
                },
                onCaptureSnapshot = {
                    snapshotsCaptured++
                    true
                },
                onForceWearSync = { _, snap -> offlineSyncs += snap },
                onForceCompanionSync = {},
            )
            assertFalse(res.executed)
            assertEquals(SessionPresenceSnapshot.OFFLINE, res.publishedSnapshot)
        }
        assertEquals(0, imReplies)
        assertEquals(0, routinesStarted)
        assertEquals(0, routinesStopped)
        assertEquals(0, snapshotsCaptured)
        assertEquals(interactiveCommands.size, offlineSyncs.size)

        // Connected: each interactive command invokes its phone handler.
        ViewerService.isRunning = true
        val connected = SessionPresenceSnapshot(connected = true, regionName = "Ahern", onlineFriendsCount = 3)
        val _ = SessionPresenceStore.publish(context, connected, forceImmediate = true)

        var lastCountdown = -1
        var lastRoutineId: String? = null
        var lastImMessage: String? = null

        for (cmd in interactiveCommands) {
            val res = WearCommandCoordinator.execute(
                context = context,
                command = cmd,
                isServiceRunning = true,
                hostAvailable = true,
                isSessionConnected = true,
                onToggleVoiceMute = {},
                readMutedAfterToggle = { false },
                onSetPresenceStatus = {},
                onTeleportHome = { true },
                onSendImReply = { _, message, _ ->
                    imReplies++
                    lastImMessage = message
                    true
                },
                onRunQuickRoutine = { id ->
                    routinesStarted++
                    lastRoutineId = id
                    true
                },
                onStopQuickRoutine = {
                    routinesStopped++
                    true
                },
                onCaptureSnapshot = { seconds ->
                    snapshotsCaptured++
                    lastCountdown = seconds
                    true
                },
                onForceWearSync = { _, _ -> },
                onForceCompanionSync = {},
            )
            assertTrue(res.executed)
        }
        assertEquals(1, imReplies)
        assertEquals("On my way", lastImMessage)
        assertEquals(1, routinesStarted)
        assertEquals("photo_studio", lastRoutineId)
        assertEquals(1, routinesStopped)
        assertEquals(1, snapshotsCaptured)
        assertEquals(3, lastCountdown)
    }

    @Test
    fun `companion snapshot mapper builds bounded IM, radar, and routine snapshots`() {
        val peer = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val sessionId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val chat = listOf(
            ChatEntry(
                id = 1L,
                kind = ChatKind.IM,
                fromId = peer,
                fromName = "Alice",
                text = "Hey there!",
                sessionId = sessionId,
                outgoing = false,
                timestampMs = 5_000L,
                peerName = "Alice",
            ),
        )
        val ims = WearCompanionSnapshotMapper.mapUnreadIms(
            connectionState = ConnectionState.CONNECTED,
            chatEntries = chat,
            unreadImCounts = mapOf(sessionId to 2),
        )
        assertTrue(ims.connected)
        assertEquals(1, ims.threads.size)
        assertEquals("Alice", ims.threads.single().peerName)
        assertEquals(2, ims.threads.single().unreadCount)

        val radar = WearCompanionSnapshotMapper.mapNearbyRadar(
            connectionState = ConnectionState.CONNECTED,
            nearby = listOf(
                NearbyAvatar(peer, "Far", 10, 10, 20, 42.0),
                NearbyAvatar(sessionId, "Close", 10, 10, 20, 5.0),
            ),
        )
        assertEquals("Close", radar.avatars.first().displayName)
        assertEquals(2, radar.totalCount)

        val routines = WearCompanionSnapshotMapper.mapRoutines(
            connectionState = ConnectionState.CONNECTED,
            routines = BuiltInRoutines.ALL,
            status = QuickRoutineStatus.Running(
                routineId = "photo_studio",
                routineName = "Photo Studio",
                stepIndex = 1,
                totalSteps = 4,
                stepLabel = "Portrait Look",
                stepToolName = "set_cinematic_look",
            ),
        )
        assertEquals(WearRoutineRunState.RUNNING, routines.runState)
        assertEquals(2, routines.stepIndex)
        assertEquals(4, routines.totalSteps)
        assertEquals("Portrait Look", routines.statusMessage)
    }

    @Test
    fun `publisher includes stored AppLocaleController language tag in publish and flushPending DataMaps`() {
        var now = 600_000L
        val publishedMaps = mutableListOf<DataMap>()

        val _ = AppLocaleController.writeStoredTag(context, "ja")
        WearPresencePublisher.clockMs = { now }
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { true }
        WearPresencePublisher.markWatchConnected()
        WearPresencePublisher.trailingFlushScheduler = { _, _ -> {} }
        WearPresencePublisher.dataGateway = WearableDataGateway { _, path, map, _ ->
            assertEquals(WearDataLayerPaths.PRESENCE_DATA_PATH, path)
            publishedMaps += map
        }

        val initial = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 3,
        )
        assertTrue(WearPresencePublisher.publish(context, initial))
        assertEquals(1, publishedMaps.size)
        assertEquals("ja", publishedMaps.last().getString(WearPresenceKeys.KEY_APP_LANGUAGE_TAG))

        // Defer a non-priority update, change stored tag before flushPending, and verify flushPending includes latest tag.
        now += 200L
        assertFalse(WearPresencePublisher.publish(context, initial.copy(onlineFriendsCount = 4)))
        val _ = AppLocaleController.writeStoredTag(context, "de")
        now += WearPresencePublisher.WEAR_MIN_INTERVAL_MS
        assertTrue(WearPresencePublisher.flushPending(context))
        assertEquals(2, publishedMaps.size)
        assertEquals("de", publishedMaps.last().getString(WearPresenceKeys.KEY_APP_LANGUAGE_TAG))
    }

    @Test
    fun `LocaleRefreshCoordinator refresh immediately pushes updated and cleared language tags to Wear`() {
        var now = 700_000L
        val published = mutableListOf<Pair<DataMap, Boolean>>()

        ViewerService.isRunning = true
        val activeSnapshot = SessionPresenceSnapshot(
            connected = true,
            regionName = "Morris",
            onlineFriendsCount = 2,
        )
        val _ = SessionPresenceStore.publish(context, activeSnapshot, forceImmediate = true)

        WearPresencePublisher.clockMs = { now }
        WearPresencePublisher.availabilityChecker = WearableAvailabilityChecker { true }
        WearPresencePublisher.markWatchConnected()
        WearPresencePublisher.trailingFlushScheduler = { _, _ -> {} }
        WearPresencePublisher.dataGateway = WearableDataGateway { _, path, map, urgent ->
            assertEquals(WearDataLayerPaths.PRESENCE_DATA_PATH, path)
            published += map to urgent
        }

        val _ = AppLocaleController.writeStoredTag(context, "fr")
        LocaleRefreshCoordinator.refresh(context)
        assertEquals(1, published.size)
        assertEquals("fr", published.last().first.getString(WearPresenceKeys.KEY_APP_LANGUAGE_TAG))
        assertTrue(published.last().second)

        // Switching back to System default ("") must immediately push an empty tag to clear watch override.
        now += 100L
        val _ = AppLocaleController.writeStoredTag(context, "")
        LocaleRefreshCoordinator.refresh(context)
        assertEquals(2, published.size)
        assertEquals("", published.last().first.getString(WearPresenceKeys.KEY_APP_LANGUAGE_TAG))
        assertTrue(published.last().second)
    }
}
