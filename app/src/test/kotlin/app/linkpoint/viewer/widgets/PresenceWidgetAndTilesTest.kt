package app.linkpoint.viewer.widgets

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.service.quicksettings.Tile
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.SizeMode
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.SessionPresenceSnapshot
import app.linkpoint.viewer.SessionPresenceStore
import app.linkpoint.viewer.SessionPresenceThrottler
import app.linkpoint.viewer.ViewerService
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.tiles.handleAwayTileClick
import app.linkpoint.viewer.tiles.handleVoiceMuteTileClick
import app.linkpoint.viewer.tiles.mapAwayTileState
import app.linkpoint.viewer.tiles.mapVoiceMuteTileState
import app.linkpoint.viewer.tiles.nextAwayToggleStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class PresenceWidgetAndTilesTest {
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

    private class FakeIntent(
        private val strings: MutableMap<String, String?> = mutableMapOf(),
    ) : Intent() {
        override fun getStringExtra(name: String?): String? = strings[name]

        override fun removeExtra(name: String?) {
            strings.remove(name)
        }
    }

    @Before
    fun setUp() {
        SessionPresenceStore.resetForTesting()
        ViewerService.isRunning = false
        ViewerService.activeInstance = null
    }

    @After
    fun tearDown() {
        SessionPresenceStore.resetForTesting()
        ViewerService.isRunning = false
        ViewerService.activeInstance = null
    }

    @Test
    fun `throttler deduplicates identical snapshots and rate-limits friend count churn`() {
        val throttler = SessionPresenceThrottler(minIntervalMs = 1_000L)
        val initial = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 3,
            unreadImCount = 0,
            voiceActive = false,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
        )

        // First snapshot always emits immediately.
        assertEquals(initial, throttler.submit(initial, nowMs = 10_000L))
        // Identical duplicate is suppressed.
        assertNull(throttler.submit(initial, nowMs = 10_100L))

        // Rapid friend-count churn within 1s window is throttled, retaining only latest pending.
        assertNull(throttler.submit(initial.copy(onlineFriendsCount = 4), nowMs = 10_200L))
        assertNull(throttler.submit(initial.copy(onlineFriendsCount = 7), nowMs = 10_500L))
        assertTrue(throttler.hasPending())
        assertNull(throttler.flushIfDue(nowMs = 10_999L))

        // Once minIntervalMs elapses, flush emits the latest coalesced count (7).
        val flushed = throttler.flushIfDue(nowMs = 11_000L)
        assertEquals(7, flushed?.onlineFriendsCount)
        assertFalse(throttler.hasPending())
    }

    @Test
    fun `throttler bypasses cooldown for region change, unread IM arrival, voice mute, away, and offline`() {
        val throttler = SessionPresenceThrottler(minIntervalMs = 5_000L)
        val base = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 5,
            unreadImCount = 0,
            voiceActive = true,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
        )
        assertNotNull(throttler.submit(base, nowMs = 1_000L))

        // Region change bypasses throttle immediately.
        val moved = base.copy(regionName = "Morris")
        assertEquals(moved, throttler.submit(moved, nowMs = 1_050L))

        // Unread IM arrival bypasses throttle immediately.
        val withIm = moved.copy(unreadImCount = 2)
        assertEquals(withIm, throttler.submit(withIm, nowMs = 1_100L))

        // Voice mute toggle bypasses throttle immediately.
        val muted = withIm.copy(voiceMuted = true)
        assertEquals(muted, throttler.submit(muted, nowMs = 1_150L))

        // Away toggle bypasses throttle immediately.
        val away = muted.copy(presenceStatus = PresenceStatus.AWAY)
        assertEquals(away, throttler.submit(away, nowMs = 1_200L))

        // Disconnect bypasses throttle and normalizes to OFFLINE.
        val offline = throttler.submit(away.copy(connected = false), nowMs = 1_250L)
        assertEquals(SessionPresenceSnapshot.OFFLINE, offline)
    }

    @Test
    fun `ViewerService publishPresenceSnapshot triggers widget and tile refresh on region change and unread IM`() {
        val context = StubContext()
        var now = 1_000L
        val widgetSnapshots = mutableListOf<SessionPresenceSnapshot>()
        val tileSnapshots = mutableListOf<SessionPresenceSnapshot>()

        SessionPresenceStore.clockMs = { now }
        SessionPresenceStore.widgetRefreshDispatcher = { _, snap -> widgetSnapshots += snap }
        SessionPresenceStore.tileRefreshDispatcher = { _, snap -> tileSnapshots += snap }

        ViewerService.isRunning = true

        // Initial connected state.
        assertTrue(
            ViewerService.publishPresenceSnapshot(
                context = context,
                connectionState = ConnectionState.CONNECTED,
                regionName = "Ahern",
                onlineFriendsCount = 4,
                unreadImCount = 0,
                voiceActive = false,
                voiceMuted = false,
                presenceStatus = PresenceStatus.ONLINE,
            ),
        )
        assertEquals(1, widgetSnapshots.size)
        assertEquals("Ahern", widgetSnapshots.last().regionName)

        // Region change triggers immediate widget & tile push refresh.
        now = 1_100L
        assertTrue(
            ViewerService.publishPresenceSnapshot(
                context = context,
                connectionState = ConnectionState.CONNECTED,
                regionName = "Sandbox Cordova",
                onlineFriendsCount = 4,
                unreadImCount = 0,
                voiceActive = false,
                voiceMuted = false,
                presenceStatus = PresenceStatus.ONLINE,
            ),
        )
        assertEquals(2, widgetSnapshots.size)
        assertEquals("Sandbox Cordova", widgetSnapshots.last().regionName)
        assertEquals(2, tileSnapshots.size)

        // Unread IM arrival triggers immediate widget & tile push refresh.
        now = 1_150L
        assertTrue(
            ViewerService.publishPresenceSnapshot(
                context = context,
                connectionState = ConnectionState.CONNECTED,
                regionName = "Sandbox Cordova",
                onlineFriendsCount = 4,
                unreadImCount = 3,
                voiceActive = false,
                voiceMuted = false,
                presenceStatus = PresenceStatus.ONLINE,
            ),
        )
        assertEquals(3, widgetSnapshots.size)
        assertEquals(3, widgetSnapshots.last().unreadImCount)

        // Disconnecting pushes OFFLINE immediately.
        now = 1_200L
        ViewerService.isRunning = false
        assertTrue(
            ViewerService.publishPresenceSnapshot(
                context = context,
                connectionState = ConnectionState.DISCONNECTED,
                regionName = "Sandbox Cordova",
                onlineFriendsCount = 4,
                unreadImCount = 3,
                voiceActive = true,
                voiceMuted = false,
                presenceStatus = PresenceStatus.AWAY,
            ),
        )
        assertEquals(SessionPresenceSnapshot.OFFLINE, widgetSnapshots.last())
        assertEquals(SessionPresenceSnapshot.OFFLINE, SessionPresenceStore.snapshot.value)
    }

    @Test
    fun `throttled friend counts and cleared unread IM badges flush after cooldown and cancel on offline`() {
        val context = StubContext()
        var now = 10_000L
        val widgetSnapshots = mutableListOf<SessionPresenceSnapshot>()
        val tileSnapshots = mutableListOf<SessionPresenceSnapshot>()
        val scheduledDelays = mutableListOf<Long>()
        val scheduledTasks = mutableListOf<() -> Unit>()
        val cancelledFlags = mutableListOf<Boolean>()

        SessionPresenceStore.clockMs = { now }
        SessionPresenceStore.widgetRefreshDispatcher = { _, snap -> widgetSnapshots += snap }
        SessionPresenceStore.tileRefreshDispatcher = { _, snap -> tileSnapshots += snap }
        SessionPresenceStore.trailingFlushScheduler = { delayMs, task ->
            val index = scheduledTasks.size
            scheduledDelays += delayMs
            scheduledTasks += task
            cancelledFlags += false
            { cancelledFlags[index] = true }
        }

        val initial = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 2,
            unreadImCount = 3,
            presenceStatus = PresenceStatus.ONLINE,
        )
        assertTrue(SessionPresenceStore.publish(context, initial))
        assertEquals(1, widgetSnapshots.size)
        assertTrue(scheduledTasks.isEmpty())

        // Friend count burst and unread IM badge clearing within the 750ms cooldown are deferred.
        now = 10_200L
        assertFalse(SessionPresenceStore.publish(context, initial.copy(onlineFriendsCount = 5)))
        assertEquals(listOf(550L), scheduledDelays)
        assertEquals(1, scheduledTasks.size)

        // Subsequent deferred update coalesces into the same scheduled trailing flush.
        now = 10_400L
        assertFalse(
            SessionPresenceStore.publish(
                context,
                initial.copy(onlineFriendsCount = 8, unreadImCount = 0),
            ),
        )
        assertEquals(1, scheduledTasks.size)
        assertEquals(1, widgetSnapshots.size)

        // Advancing past cooldown and running the trailing flush delivers coalesced friends and cleared IM badge.
        now = 10_750L
        scheduledTasks[0].invoke()
        assertEquals(2, widgetSnapshots.size)
        assertEquals(2, tileSnapshots.size)
        assertEquals(8, widgetSnapshots.last().onlineFriendsCount)
        assertEquals(0, widgetSnapshots.last().unreadImCount)
        assertNull(mapWidgetPresentation(widgetSnapshots.last()).unreadImBadge)

        // Defer another update, then immediately publish OFFLINE: pending flush must be cancelled.
        now = 10_900L
        assertFalse(SessionPresenceStore.publish(context, initial.copy(onlineFriendsCount = 9, unreadImCount = 0)))
        assertEquals(2, scheduledTasks.size)
        assertFalse(cancelledFlags[1])

        now = 10_950L
        assertTrue(SessionPresenceStore.publish(context, SessionPresenceSnapshot.OFFLINE, forceImmediate = true))
        assertTrue(cancelledFlags[1])
        assertEquals(SessionPresenceSnapshot.OFFLINE, SessionPresenceStore.snapshot.value)

        // Even if the stale timer callback fires late, offline state must not be overwritten.
        now = 12_000L
        scheduledTasks[1].invoke()
        assertEquals(SessionPresenceSnapshot.OFFLINE, SessionPresenceStore.snapshot.value)
        assertEquals(SessionPresenceSnapshot.OFFLINE, widgetSnapshots.last())
    }

    @Test
    fun `readEffective hydrates offline and clears stale connected prefs after process restart`() {
        val context = StubContext()
        // Simulate persisted connected snapshot left on disk after unexpected process death.
        ViewerService.isRunning = true
        assertTrue(
            SessionPresenceStore.publish(
                context,
                SessionPresenceSnapshot(
                    connected = true,
                    regionName = "Caledon",
                    onlineFriendsCount = 6,
                    unreadImCount = 2,
                    presenceStatus = PresenceStatus.AWAY,
                ),
            ),
        )
        assertTrue(context.prefs.getBoolean("connected", false))

        // Simulate cold process restart with ViewerService not running.
        SessionPresenceStore.resetForTesting()
        ViewerService.isRunning = false

        val hydrated = SessionPresenceStore.readEffective(context, isServiceRunning = ViewerService.isRunning)
        assertEquals(SessionPresenceSnapshot.OFFLINE, hydrated)
        assertEquals(SessionPresenceSnapshot.OFFLINE, SessionPresenceStore.snapshot.value)
        assertFalse("Stale persisted connected flag must be cleared on cold offline hydration", context.prefs.getBoolean("connected", true))

        val presentation = mapWidgetPresentation(hydrated)
        assertFalse(presentation.isConnected)
        assertNull(presentation.regionName)
        assertEquals(R.string.presence_status_offline, presentation.regionFallbackRes)
        assertEquals(R.string.presence_status_offline, presentation.statusBadgeRes)
        assertNull(presentation.unreadImBadge)
    }

    @Test
    fun `ViewerService publishes offline snapshots during CONNECTING and RECONNECTING and Away tile blocks click`() {
        val context = StubContext()
        var now = 20_000L
        val widgetSnapshots = mutableListOf<SessionPresenceSnapshot>()
        SessionPresenceStore.clockMs = { now }
        SessionPresenceStore.widgetRefreshDispatcher = { _, snap -> widgetSnapshots += snap }
        SessionPresenceStore.tileRefreshDispatcher = { _, _ -> }

        ViewerService.isRunning = true

        // CONNECTING must publish OFFLINE even when ViewerService is running.
        assertTrue(
            ViewerService.publishPresenceSnapshot(
                context = context,
                connectionState = ConnectionState.CONNECTING,
                regionName = "Ahern",
                onlineFriendsCount = 3,
                unreadImCount = 1,
                voiceActive = false,
                voiceMuted = false,
                presenceStatus = PresenceStatus.ONLINE,
            ),
        )
        assertEquals(SessionPresenceSnapshot.OFFLINE, SessionPresenceStore.snapshot.value)
        assertEquals(SessionPresenceSnapshot.OFFLINE, widgetSnapshots.last())

        // CONNECTED transitions to live online snapshot.
        now = 20_100L
        assertTrue(
            ViewerService.publishPresenceSnapshot(
                context = context,
                connectionState = ConnectionState.CONNECTED,
                regionName = "Ahern",
                onlineFriendsCount = 3,
                unreadImCount = 1,
                voiceActive = false,
                voiceMuted = false,
                presenceStatus = PresenceStatus.ONLINE,
            ),
        )
        assertTrue(SessionPresenceStore.snapshot.value.connected)
        assertEquals("Ahern", SessionPresenceStore.snapshot.value.regionName)

        // RECONNECTING transitions back to OFFLINE immediately so tiles and widgets do not appear online.
        now = 20_200L
        assertTrue(
            ViewerService.publishPresenceSnapshot(
                context = context,
                connectionState = ConnectionState.RECONNECTING,
                regionName = "Ahern",
                onlineFriendsCount = 3,
                unreadImCount = 1,
                voiceActive = false,
                voiceMuted = false,
                presenceStatus = PresenceStatus.ONLINE,
            ),
        )
        assertEquals(SessionPresenceSnapshot.OFFLINE, SessionPresenceStore.snapshot.value)
        assertEquals(SessionPresenceSnapshot.OFFLINE, widgetSnapshots.last())

        // Away tile click must no-op when live session state is not CONNECTED even if a stale snapshot looks connected.
        val setStatuses = mutableListOf<PresenceStatus>()
        assertNull(
            handleAwayTileClick(
                snapshot = SessionPresenceSnapshot(connected = true, presenceStatus = PresenceStatus.ONLINE),
                isSessionConnected = false,
            ) { setStatuses += it },
        )
        assertTrue(setStatuses.isEmpty())
    }

    @Test
    fun `mapWidgetPresentation formats connected, unknown region, unread IM badge, and offline states`() {
        val offline = mapWidgetPresentation(SessionPresenceSnapshot.OFFLINE)
        assertFalse(offline.isConnected)
        assertNull(offline.regionName)
        assertEquals(R.string.presence_status_offline, offline.regionFallbackRes)
        assertEquals(R.string.presence_status_offline, offline.statusBadgeRes)
        assertNull(offline.onlineFriendsCount)
        assertNull(offline.unreadImBadge)

        val unknownRegionZeroFriends = mapWidgetPresentation(
            SessionPresenceSnapshot(
                connected = true,
                regionName = "   ",
                onlineFriendsCount = 0,
                unreadImCount = 0,
            ),
        )
        assertTrue(unknownRegionZeroFriends.isConnected)
        assertNull(unknownRegionZeroFriends.regionName)
        assertNull(unknownRegionZeroFriends.regionFallbackRes)
        assertEquals(R.string.presence_status_online, unknownRegionZeroFriends.statusBadgeRes)
        assertEquals(0, unknownRegionZeroFriends.onlineFriendsCount)
        assertNull(unknownRegionZeroFriends.unreadImBadge)

        val singleFriendAway = mapWidgetPresentation(
            SessionPresenceSnapshot(
                connected = true,
                regionName = "Ahern",
                onlineFriendsCount = 1,
                unreadImCount = 0,
                presenceStatus = PresenceStatus.AWAY,
            ),
        )
        assertTrue(singleFriendAway.isConnected)
        assertEquals("Ahern", singleFriendAway.regionName)
        assertNull(singleFriendAway.regionFallbackRes)
        assertEquals(R.string.presence_status_away, singleFriendAway.statusBadgeRes)
        assertTrue(singleFriendAway.isAway)
        assertEquals(1, singleFriendAway.onlineFriendsCount)

        val busyWithManyIms = mapWidgetPresentation(
            SessionPresenceSnapshot(
                connected = true,
                regionName = "Caledon",
                onlineFriendsCount = 12,
                unreadImCount = 142,
                presenceStatus = PresenceStatus.BUSY,
            ),
        )
        assertEquals("Caledon", busyWithManyIms.regionName)
        assertNull(busyWithManyIms.regionFallbackRes)
        assertEquals(R.string.presence_status_busy, busyWithManyIms.statusBadgeRes)
        assertTrue(busyWithManyIms.isAway)
        assertEquals(12, busyWithManyIms.onlineFriendsCount)
        assertEquals("99+", busyWithManyIms.unreadImBadge)
    }

    @Test
    fun `PresenceWidgetDestination binds localized shell tab string resources`() {
        assertEquals(R.string.tab_world, PresenceWidgetDestination.WORLD.labelRes)
        assertEquals(R.string.tab_chat, PresenceWidgetDestination.CHAT.labelRes)
        assertEquals(R.string.tab_people, PresenceWidgetDestination.PEOPLE.labelRes)
    }

    @Test
    fun `strings xml defines plural friend count and widget or tile resources`() {
        val stringsFile = resolveAppFile("src/main/res/values/strings.xml")
        assertTrue("strings.xml must exist", stringsFile.isFile)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(stringsFile)

        val pluralsNodes = doc.getElementsByTagName("plurals")
        var friendsPluralFound = false
        val quantities = mutableMapOf<String, String>()
        for (i in 0 until pluralsNodes.length) {
            val node = pluralsNodes.item(i)
            val name = node.attributes?.getNamedItem("name")?.nodeValue
            if (name == "presence_widget_friends_online") {
                friendsPluralFound = true
                val children = node.childNodes
                for (j in 0 until children.length) {
                    val item = children.item(j)
                    if (item.nodeName == "item") {
                        val qty = item.attributes?.getNamedItem("quantity")?.nodeValue ?: continue
                        quantities[qty] = item.textContent ?: ""
                    }
                }
            }
        }
        assertTrue("presence_widget_friends_online plurals must exist", friendsPluralFound)
        assertEquals("%1\$d friend online", quantities["one"])
        assertEquals("%1\$d friends online", quantities["other"])

        val stringsByName = mutableMapOf<String, String>()
        val stringNodes = doc.getElementsByTagName("string")
        for (i in 0 until stringNodes.length) {
            val node = stringNodes.item(i)
            val name = node.attributes?.getNamedItem("name")?.nodeValue ?: continue
            stringsByName[name] = node.textContent ?: ""
        }
        assertEquals("Status: %1\$s", stringsByName["presence_widget_status_badge_cd"])
        assertEquals("%1\$s unread IM", stringsByName["presence_widget_unread_im_cd_one"])
        assertEquals("%1\$s unread IMs", stringsByName["presence_widget_unread_im_cd_other"])
        assertEquals("%1\$s, %2\$s", stringsByName["presence_widget_quick_link_cd"])
        assertEquals("%1\$s, %2\$s", stringsByName["qs_tile_content_description"])
    }

    @Test
    fun `PresenceWidgetDeepLink parses and clears World, Chat, and People destinations`() {
        for (dest in PresenceWidgetDestination.entries) {
            val intent = FakeIntent(
                mutableMapOf(PresenceWidgetDeepLink.EXTRA_WIDGET_DESTINATION to dest.wireValue),
            )
            assertEquals(dest, PresenceWidgetDeepLink.parseFromIntent(intent))
            PresenceWidgetDeepLink.clearFromIntent(intent)
            assertNull(PresenceWidgetDeepLink.parseFromIntent(intent))
        }
        assertNull(PresenceWidgetDeepLink.parseFromIntent(FakeIntent(mutableMapOf())))
    }

    @Test
    fun `PresenceWidgetColors meets WCAG AA 4_5 to 1 contrast for every widget foreground and background pair`() {
        assertTrue(
            "Day surface luminance must exceed night surface luminance so widget adapts to system light/dark mode",
            ColorContrast.relativeLuminance(PresenceWidgetColors.day.surface) >
                ColorContrast.relativeLuminance(PresenceWidgetColors.night.surface),
        )
        for ((mode, palette) in listOf("Day" to PresenceWidgetColors.day, "Night" to PresenceWidgetColors.night)) {
            val pairNames = palette.contrastPairs.map { it.first }.toSet()
            assertTrue(
                "$mode: Voice live badge/toggle pair must be registered in contrastPairs",
                "Voice live badge/toggle text on voice live accent" in pairNames,
            )
            assertTrue(
                "$mode: Voice muted badge/toggle pair must be registered in contrastPairs",
                "Voice muted badge/toggle text on voice muted accent" in pairNames,
            )
            assertTrue(
                "$mode: Disabled voice toggle pair must be registered in contrastPairs",
                "Disabled voice toggle text on disabled toggle background" in pairNames,
            )
        }
        assertEquals(
            PresenceWidgetColors.day.contrastPairs.size + PresenceWidgetColors.night.contrastPairs.size,
            PresenceWidgetColors.contrastPairs.size,
        )
        for ((pairName, foreground, background) in PresenceWidgetColors.contrastPairs) {
            val ratio = ColorContrast.contrastRatio(foreground, background)
            assertTrue(
                "$pairName contrast ratio $ratio must be >= ${ColorContrast.WCAG_AA_TEXT}",
                ratio >= ColorContrast.WCAG_AA_TEXT,
            )
        }
    }

    @Test
    fun `voiceStatusBadgeRes and widget toggle models map offline, voice-off, live, muted, online, away, and busy states`() {
        val offline = mapWidgetPresentation(SessionPresenceSnapshot.OFFLINE)
        assertNull(offline.voiceStatusBadgeRes())
        val offlineVoiceToggle = mapWidgetVoiceToggle(offline)
        assertFalse(offlineVoiceToggle.isEnabled)
        assertEquals(R.string.qs_tile_voice_off, offlineVoiceToggle.labelRes)

        val voiceOff = mapWidgetPresentation(
            SessionPresenceSnapshot(connected = true, regionName = "Ahern", voiceActive = false, voiceMuted = true),
        )
        assertNull(voiceOff.voiceStatusBadgeRes())
        val voiceOffToggle = mapWidgetVoiceToggle(voiceOff)
        assertFalse(voiceOffToggle.isEnabled)
        assertFalse(voiceOffToggle.isLive)
        assertEquals(R.string.qs_tile_voice_off, voiceOffToggle.labelRes)
        assertEquals(R.drawable.ic_qs_voice_mic_off, voiceOffToggle.iconRes)

        val micLive = mapWidgetPresentation(
            SessionPresenceSnapshot(connected = true, regionName = "Ahern", voiceActive = true, voiceMuted = false),
        )
        assertEquals(R.string.qs_tile_voice_mic_live, micLive.voiceStatusBadgeRes())
        val micLiveToggle = mapWidgetVoiceToggle(micLive)
        assertTrue(micLiveToggle.isEnabled)
        assertTrue(micLiveToggle.isLive)
        assertEquals(R.string.qs_tile_voice_mic_live, micLiveToggle.labelRes)
        assertEquals(R.drawable.ic_qs_voice_mic, micLiveToggle.iconRes)
        assertEquals(R.string.pip_action_mute, micLiveToggle.actionHintRes)

        val micMuted = mapWidgetPresentation(
            SessionPresenceSnapshot(connected = true, regionName = "Ahern", voiceActive = true, voiceMuted = true),
        )
        assertEquals(R.string.voice_status_muted, micMuted.voiceStatusBadgeRes())
        val micMutedToggle = mapWidgetVoiceToggle(micMuted)
        assertTrue(micMutedToggle.isEnabled)
        assertFalse(micMutedToggle.isLive)
        assertEquals(R.string.voice_status_muted, micMutedToggle.labelRes)
        assertEquals(R.drawable.ic_qs_voice_mic_off, micMutedToggle.iconRes)
        assertEquals(R.string.pip_action_unmute, micMutedToggle.actionHintRes)

        val awayOnline = mapWidgetAwayToggle(micLive)
        assertFalse(awayOnline.isActive)
        assertEquals(R.string.presence_status_away, awayOnline.labelRes)
        assertEquals(R.string.presence_status_online, awayOnline.accessibilityStateRes)

        val awayActive = mapWidgetAwayToggle(
            mapWidgetPresentation(SessionPresenceSnapshot(connected = true, presenceStatus = PresenceStatus.AWAY)),
        )
        assertTrue(awayActive.isActive)
        assertEquals(R.string.presence_status_away, awayActive.labelRes)
        assertEquals(R.string.presence_status_away, awayActive.accessibilityStateRes)

        val busyActive = mapWidgetAwayToggle(
            mapWidgetPresentation(SessionPresenceSnapshot(connected = true, presenceStatus = PresenceStatus.BUSY)),
        )
        assertTrue(busyActive.isActive)
        assertEquals(R.string.presence_status_busy, busyActive.labelRes)
        assertEquals(R.string.qs_tile_busy_label, busyActive.accessibilityPrefixRes)
    }

    @Test
    fun `performWidgetVoiceMuteToggle toggles live voice, syncs store and tiles, and gates offline or voice-off`() {
        val context = StubContext()
        val widgetSnapshots = mutableListOf<SessionPresenceSnapshot>()
        val tileSnapshots = mutableListOf<SessionPresenceSnapshot>()
        var manualRefreshes = 0
        SessionPresenceStore.widgetRefreshDispatcher = { _, snap -> widgetSnapshots += snap }
        SessionPresenceStore.tileRefreshDispatcher = { _, snap -> tileSnapshots += snap }
        ViewerService.isRunning = true

        // Connected with active unmuted voice -> toggles to muted and publishes immediately.
        val liveVoice = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 4,
            unreadImCount = 3,
            voiceActive = true,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
        )
        assertTrue(SessionPresenceStore.publish(context, liveVoice, forceImmediate = true))
        var hostMuted = false
        var toggleCalls = 0
        assertTrue(
            performWidgetVoiceMuteToggle(
                context = context,
                isServiceRunning = true,
                hostAvailable = true,
                isSessionConnected = true,
                onToggleVoiceMute = {
                    toggleCalls++
                    hostMuted = !hostMuted
                },
                readMutedAfterToggle = { hostMuted },
                onRefreshWidget = { manualRefreshes++ },
            ),
        )
        assertEquals(1, toggleCalls)
        assertTrue(SessionPresenceStore.snapshot.value.voiceMuted)
        assertTrue(widgetSnapshots.last().voiceMuted)
        assertTrue(tileSnapshots.last().voiceMuted)

        // Connected with voice off -> no-ops on host and leaves snapshot unchanged.
        val voiceOff = liveVoice.copy(voiceActive = false, voiceMuted = false)
        assertTrue(SessionPresenceStore.publish(context, voiceOff, forceImmediate = true))
        val snapshotsBeforeVoiceOff = widgetSnapshots.size
        assertFalse(
            performWidgetVoiceMuteToggle(
                context = context,
                isServiceRunning = true,
                hostAvailable = true,
                isSessionConnected = true,
                onToggleVoiceMute = { toggleCalls++ },
                readMutedAfterToggle = { true },
                onRefreshWidget = { manualRefreshes++ },
            ),
        )
        assertEquals(1, toggleCalls)
        assertEquals(snapshotsBeforeVoiceOff, widgetSnapshots.size)
        assertEquals(1, manualRefreshes)

        // Offline (service not running) -> no-ops on host.
        ViewerService.isRunning = false
        assertFalse(
            performWidgetVoiceMuteToggle(
                context = context,
                isServiceRunning = false,
                hostAvailable = true,
                isSessionConnected = false,
                onToggleVoiceMute = { toggleCalls++ },
                readMutedAfterToggle = { true },
                onRefreshWidget = { manualRefreshes++ },
            ),
        )
        assertEquals(1, toggleCalls)
    }

    @Test
    fun `performWidgetAwayToggle toggles Online, Away, and Busy and publishes to widget and tiles`() {
        val context = StubContext()
        val widgetSnapshots = mutableListOf<SessionPresenceSnapshot>()
        val tileSnapshots = mutableListOf<SessionPresenceSnapshot>()
        SessionPresenceStore.widgetRefreshDispatcher = { _, snap -> widgetSnapshots += snap }
        SessionPresenceStore.tileRefreshDispatcher = { _, snap -> tileSnapshots += snap }
        ViewerService.isRunning = true

        val online = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 4,
            unreadImCount = 3,
            presenceStatus = PresenceStatus.ONLINE,
        )
        assertTrue(SessionPresenceStore.publish(context, online, forceImmediate = true))
        val setStatuses = mutableListOf<PresenceStatus>()

        // Online -> Away.
        assertEquals(
            PresenceStatus.AWAY,
            performWidgetAwayToggle(
                context = context,
                isServiceRunning = true,
                hostAvailable = true,
                isSessionConnected = true,
                onSetPresenceStatus = { setStatuses += it },
                onRefreshWidget = {},
            ),
        )
        assertEquals(PresenceStatus.AWAY, SessionPresenceStore.snapshot.value.presenceStatus)
        assertEquals(PresenceStatus.AWAY, widgetSnapshots.last().presenceStatus)
        assertEquals(PresenceStatus.AWAY, tileSnapshots.last().presenceStatus)

        // Away -> Online.
        assertEquals(
            PresenceStatus.ONLINE,
            performWidgetAwayToggle(
                context = context,
                isServiceRunning = true,
                hostAvailable = true,
                isSessionConnected = true,
                onSetPresenceStatus = { setStatuses += it },
                onRefreshWidget = {},
            ),
        )
        assertEquals(PresenceStatus.ONLINE, SessionPresenceStore.snapshot.value.presenceStatus)

        // Busy -> Online.
        assertTrue(SessionPresenceStore.publish(context, online.copy(presenceStatus = PresenceStatus.BUSY), forceImmediate = true))
        assertEquals(
            PresenceStatus.ONLINE,
            performWidgetAwayToggle(
                context = context,
                isServiceRunning = true,
                hostAvailable = true,
                isSessionConnected = true,
                onSetPresenceStatus = { setStatuses += it },
                onRefreshWidget = {},
            ),
        )
        assertEquals(listOf(PresenceStatus.AWAY, PresenceStatus.ONLINE, PresenceStatus.ONLINE), setStatuses)
    }

    @Test
    fun `widget toggle callbacks no-op on host and publish OFFLINE when host is missing or session is reconnecting`() {
        val context = StubContext()
        val widgetSnapshots = mutableListOf<SessionPresenceSnapshot>()
        val tileSnapshots = mutableListOf<SessionPresenceSnapshot>()
        SessionPresenceStore.widgetRefreshDispatcher = { _, snap -> widgetSnapshots += snap }
        SessionPresenceStore.tileRefreshDispatcher = { _, snap -> tileSnapshots += snap }
        ViewerService.isRunning = true

        val staleConnected = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            voiceActive = true,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
        )

        // Missing host with stale connected snapshot -> voice toggle no-ops and resets to OFFLINE.
        assertTrue(SessionPresenceStore.publish(context, staleConnected, forceImmediate = true))
        var hostCalls = 0
        assertFalse(
            performWidgetVoiceMuteToggle(
                context = context,
                isServiceRunning = true,
                hostAvailable = false,
                isSessionConnected = false,
                onToggleVoiceMute = { hostCalls++ },
                readMutedAfterToggle = { true },
                onRefreshWidget = {},
            ),
        )
        assertEquals(0, hostCalls)
        assertEquals(SessionPresenceSnapshot.OFFLINE, SessionPresenceStore.snapshot.value)
        assertEquals(SessionPresenceSnapshot.OFFLINE, widgetSnapshots.last())
        assertEquals(SessionPresenceSnapshot.OFFLINE, tileSnapshots.last())

        // Reconnecting (live session not CONNECTED) with stale connected snapshot -> Away toggle no-ops and resets to OFFLINE.
        assertTrue(SessionPresenceStore.publish(context, staleConnected, forceImmediate = true))
        assertNull(
            performWidgetAwayToggle(
                context = context,
                isServiceRunning = true,
                hostAvailable = true,
                isSessionConnected = false,
                onSetPresenceStatus = { hostCalls++ },
                onRefreshWidget = {},
            ),
        )
        assertEquals(0, hostCalls)
        assertEquals(SessionPresenceSnapshot.OFFLINE, SessionPresenceStore.snapshot.value)
        assertEquals(SessionPresenceSnapshot.OFFLINE, widgetSnapshots.last())
        assertEquals(SessionPresenceSnapshot.OFFLINE, tileSnapshots.last())
    }

    @Test
    fun `PresenceGlanceWidget uses responsive compact and expanded size buckets with 48dp minimum chip targets`() {
        val widget = PresenceGlanceWidget()
        val sizeMode = widget.sizeMode
        assertTrue("Widget must use SizeMode.Responsive", sizeMode is SizeMode.Responsive)
        val responsive = sizeMode as SizeMode.Responsive
        assertEquals(
            setOf(DpSize(250.dp, 110.dp), DpSize(250.dp, 180.dp)),
            responsive.sizes,
        )
        assertTrue(
            "Quick-launch chips must meet 48dp minimum touch target height",
            PresenceGlanceWidget.MIN_TOUCH_TARGET_HEIGHT >= 48.dp,
        )
    }

    @Test
    fun `widget accessibility helpers select localized TalkBack string resources for unread IM badges`() {
        assertEquals(R.string.presence_widget_unread_im_cd_one, unreadImAccessibilityRes("1"))
        assertEquals(R.string.presence_widget_unread_im_cd_other, unreadImAccessibilityRes("3"))
        assertEquals(R.string.presence_widget_unread_im_cd_other, unreadImAccessibilityRes("99+"))
    }

    @Test
    fun `mapVoiceMuteTileState maps offline, voice-off, live unmuted, and live muted states`() {
        val offline = mapVoiceMuteTileState(SessionPresenceSnapshot.OFFLINE)
        assertEquals(Tile.STATE_UNAVAILABLE, offline.state)
        assertEquals(R.string.qs_tile_voice_mute_label, offline.labelRes)
        assertEquals(R.string.presence_status_offline, offline.subtitleRes)
        assertEquals(R.string.presence_status_offline, offline.stateDescriptionRes)
        assertEquals(R.drawable.ic_qs_voice_mic_off, offline.iconRes)

        val voiceOff = mapVoiceMuteTileState(
            SessionPresenceSnapshot(connected = true, regionName = "Ahern", voiceActive = false),
        )
        assertEquals(Tile.STATE_UNAVAILABLE, voiceOff.state)
        assertEquals(R.string.qs_tile_voice_mute_label, voiceOff.labelRes)
        assertEquals(R.string.qs_tile_voice_off, voiceOff.subtitleRes)
        assertEquals(R.string.qs_tile_voice_off, voiceOff.stateDescriptionRes)

        val liveUnmuted = mapVoiceMuteTileState(
            SessionPresenceSnapshot(connected = true, regionName = "Ahern", voiceActive = true, voiceMuted = false),
        )
        assertEquals(Tile.STATE_ACTIVE, liveUnmuted.state)
        assertEquals(R.string.qs_tile_voice_mute_label, liveUnmuted.labelRes)
        assertEquals(R.string.qs_tile_voice_mic_live, liveUnmuted.subtitleRes)
        assertEquals(R.string.qs_tile_voice_mic_live, liveUnmuted.stateDescriptionRes)
        assertEquals(R.drawable.ic_qs_voice_mic, liveUnmuted.iconRes)

        val liveMuted = mapVoiceMuteTileState(
            SessionPresenceSnapshot(connected = true, regionName = "Ahern", voiceActive = true, voiceMuted = true),
        )
        assertEquals(Tile.STATE_INACTIVE, liveMuted.state)
        assertEquals(R.string.qs_tile_voice_mute_label, liveMuted.labelRes)
        assertEquals(R.string.voice_status_muted, liveMuted.subtitleRes)
        assertEquals(R.string.voice_status_muted, liveMuted.stateDescriptionRes)
        assertEquals(R.drawable.ic_qs_voice_mic_off, liveMuted.iconRes)
    }

    @Test
    fun `mapAwayTileState maps offline, online, away, and busy states`() {
        val offline = mapAwayTileState(SessionPresenceSnapshot.OFFLINE)
        assertEquals(Tile.STATE_UNAVAILABLE, offline.state)
        assertEquals(R.string.qs_tile_away_label, offline.labelRes)
        assertEquals(R.string.presence_status_offline, offline.subtitleRes)
        assertEquals(R.string.presence_status_offline, offline.stateDescriptionRes)

        val online = mapAwayTileState(
            SessionPresenceSnapshot(connected = true, presenceStatus = PresenceStatus.ONLINE),
        )
        assertEquals(Tile.STATE_INACTIVE, online.state)
        assertEquals(R.string.qs_tile_away_label, online.labelRes)
        assertEquals(R.string.presence_status_online, online.subtitleRes)
        assertEquals(R.string.presence_status_online, online.stateDescriptionRes)
        assertEquals(R.drawable.ic_qs_presence_online, online.iconRes)

        val away = mapAwayTileState(
            SessionPresenceSnapshot(connected = true, presenceStatus = PresenceStatus.AWAY),
        )
        assertEquals(Tile.STATE_ACTIVE, away.state)
        assertEquals(R.string.qs_tile_away_label, away.labelRes)
        assertEquals(R.string.presence_status_away, away.subtitleRes)
        assertEquals(R.string.presence_status_away, away.stateDescriptionRes)
        assertEquals(R.drawable.ic_qs_presence_away, away.iconRes)

        val busy = mapAwayTileState(
            SessionPresenceSnapshot(connected = true, presenceStatus = PresenceStatus.BUSY),
        )
        assertEquals(Tile.STATE_ACTIVE, busy.state)
        assertEquals(R.string.qs_tile_busy_label, busy.labelRes)
        assertEquals(R.string.presence_status_busy, busy.subtitleRes)
        assertEquals(R.string.presence_status_busy, busy.stateDescriptionRes)
    }

    @Test
    fun `Quick Settings click handlers toggle voice mute and away cleanly when connected and no-op when offline`() {
        var muteCalls = 0
        assertFalse(handleVoiceMuteTileClick(SessionPresenceSnapshot.OFFLINE) { muteCalls++ })
        assertFalse(
            handleVoiceMuteTileClick(
                SessionPresenceSnapshot(connected = true, voiceActive = false),
            ) { muteCalls++ },
        )
        assertEquals(0, muteCalls)

        assertTrue(
            handleVoiceMuteTileClick(
                SessionPresenceSnapshot(connected = true, voiceActive = true, voiceMuted = false),
            ) { muteCalls++ },
        )
        assertEquals(1, muteCalls)

        val setStatuses = mutableListOf<PresenceStatus>()
        assertNull(handleAwayTileClick(SessionPresenceSnapshot.OFFLINE) { setStatuses += it })
        assertTrue(setStatuses.isEmpty())

        assertEquals(
            PresenceStatus.AWAY,
            handleAwayTileClick(
                SessionPresenceSnapshot(connected = true, presenceStatus = PresenceStatus.ONLINE),
            ) { setStatuses += it },
        )
        assertEquals(
            PresenceStatus.ONLINE,
            handleAwayTileClick(
                SessionPresenceSnapshot(connected = true, presenceStatus = PresenceStatus.AWAY),
            ) { setStatuses += it },
        )
        assertEquals(PresenceStatus.ONLINE, nextAwayToggleStatus(PresenceStatus.BUSY))
        assertEquals(listOf(PresenceStatus.AWAY, PresenceStatus.ONLINE), setStatuses)
    }

    @Test
    fun `Quick Settings click handlers no-op and do not publish mutated state when host is unavailable`() {
        val context = StubContext()
        val initial = SessionPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 2,
            unreadImCount = 0,
            voiceActive = true,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
        )
        val publishedTiles = mutableListOf<SessionPresenceSnapshot>()
        SessionPresenceStore.tileRefreshDispatcher = { _, snap -> publishedTiles += snap }
        assertTrue(SessionPresenceStore.publish(context, initial, forceImmediate = true))
        assertEquals(1, publishedTiles.size)

        var muteCalls = 0
        val voiceToggled = handleVoiceMuteTileClick(initial, hostAvailable = false) { muteCalls++ }
        assertFalse(voiceToggled)
        assertEquals(0, muteCalls)

        val awayTargets = mutableListOf<PresenceStatus>()
        val nextStatus = handleAwayTileClick(initial, hostAvailable = false) { awayTargets += it }
        assertNull(nextStatus)
        assertTrue(awayTargets.isEmpty())

        assertEquals(initial, SessionPresenceStore.snapshot.value)
        assertEquals(1, publishedTiles.size)
    }

    @Test
    fun `AndroidManifest registers Glance widget receiver, both QS tiles, and push-only widget metadata`() {
        val manifestFile = resolveAppFile("src/main/AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must exist", manifestFile.isFile)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)

        val receiverNames = mutableSetOf<String>()
        val receivers = doc.getElementsByTagName("receiver")
        for (i in 0 until receivers.length) {
            receivers.item(i).attributes?.getNamedItem("android:name")?.nodeValue?.let { receiverNames += it }
        }
        assertTrue(
            "Manifest must register PresenceGlanceWidgetReceiver",
            "app.linkpoint.viewer.widgets.PresenceGlanceWidgetReceiver" in receiverNames,
        )

        val tilePermissions = mutableMapOf<String, String>()
        val services = doc.getElementsByTagName("service")
        for (i in 0 until services.length) {
            val attrs = services.item(i).attributes ?: continue
            val name = attrs.getNamedItem("android:name")?.nodeValue ?: continue
            val perm = attrs.getNamedItem("android:permission")?.nodeValue ?: ""
            tilePermissions[name] = perm
        }
        assertEquals(
            "android.permission.BIND_QUICK_SETTINGS_TILE",
            tilePermissions["app.linkpoint.viewer.tiles.LinkpointVoiceMuteTileService"],
        )
        assertEquals(
            "android.permission.BIND_QUICK_SETTINGS_TILE",
            tilePermissions["app.linkpoint.viewer.tiles.LinkpointAwayTileService"],
        )

        val widgetInfoFile = resolveAppFile("src/main/res/xml/presence_widget_info.xml")
        assertTrue("presence_widget_info.xml must exist", widgetInfoFile.isFile)
        val widgetInfoText = widgetInfoFile.readText()
        assertTrue(
            "Glance widget must be strictly push-driven (updatePeriodMillis=\"0\")",
            widgetInfoText.contains("""android:updatePeriodMillis="0""""),
        )
        assertTrue(
            "Glance widget must keep minHeight=\"110dp\" for 4x2 resizing",
            widgetInfoText.contains("""android:minHeight="110dp""""),
        )
        assertTrue(
            "Glance widget must keep minResizeHeight=\"110dp\" for 4x2 resizing",
            widgetInfoText.contains("""android:minResizeHeight="110dp""""),
        )

        val widgetInfoV31File = resolveAppFile("src/main/res/xml-v31/presence_widget_info.xml")
        assertTrue("xml-v31/presence_widget_info.xml must exist", widgetInfoV31File.isFile)
        val widgetInfoV31Text = widgetInfoV31File.readText()
        assertTrue(
            "API 31+ widget metadata must remain push-driven (updatePeriodMillis=\"0\")",
            widgetInfoV31Text.contains("""android:updatePeriodMillis="0""""),
        )
        assertTrue(
            "API 31+ widget metadata must default new placements to targetCellHeight=\"3\"",
            widgetInfoV31Text.contains("""android:targetCellHeight="3""""),
        )
        assertTrue(
            "API 31+ widget metadata must keep minHeight=\"110dp\"",
            widgetInfoV31Text.contains("""android:minHeight="110dp""""),
        )
        assertTrue(
            "API 31+ widget metadata must keep minResizeHeight=\"110dp\" for 4x2 resizing",
            widgetInfoV31Text.contains("""android:minResizeHeight="110dp""""),
        )
    }

    private fun resolveAppFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.firstOrNull { it.exists() } ?: candidates.first()
    }
}
