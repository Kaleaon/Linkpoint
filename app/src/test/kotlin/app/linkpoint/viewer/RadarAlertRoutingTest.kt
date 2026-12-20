package app.linkpoint.viewer

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.RadarPresenceEvent
import app.linkpoint.core.model.RadarPresenceTransition
import app.linkpoint.core.model.RadarPresenceZone
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.viewer.audio.UiSoundCooldownBucket
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.PrefsKeyRegistry
import app.linkpoint.viewer.data.SettingsCategory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class RadarAlertRoutingTest {

    @Test
    fun classifyRadarPresenceMapsToRadarAlertsChannelAndRespectsDnd() {
        val avatarId = UUID.randomUUID()
        val event = RadarPresenceEvent(
            avatarId = avatarId,
            displayName = "Alice",
            zone = RadarPresenceZone.CHAT_RANGE,
            transition = RadarPresenceTransition.ENTER,
            distanceMeters = 14.0,
            timestampMs = 1_000L,
        )

        val classification = AlertEventClassifier.classifyRadarPresence(event)

        assertEquals(UiSoundEffect.ALERT, classification.soundEffect)
        assertEquals(AlertBackgroundChannel.RADAR_ALERTS, classification.backgroundChannel)
        assertEquals(UiSoundCooldownBucket.RADAR_ALERT, classification.cooldownBucket)
        assertEquals(avatarId, classification.senderId)
        assertTrue(classification.respectDoNotDisturb)
        assertEquals(
            BackgroundNotificationChannel.RADAR_ALERTS,
            AlertBackgroundChannel.RADAR_ALERTS.toNotificationChannel(),
        )
    }

    @Test
    fun formatterRespectsRlvaNameAndLocationRestrictionsAndAvoidsRawUuids() {
        val avatarId = UUID.randomUUID()
        val event = RadarPresenceEvent(
            avatarId = avatarId,
            displayName = "Alice",
            zone = RadarPresenceZone.CHAT_RANGE,
            transition = RadarPresenceTransition.ENTER,
            distanceMeters = 14.2,
            timestampMs = 1_000L,
        )

        assertEquals(
            "Alice entered chat range (14m)",
            RadarAlertFormatter.formatMessage(event, canShowNames = true, canShowLocation = true),
        )
        assertEquals(
            "Someone entered chat range (14m)",
            RadarAlertFormatter.formatMessage(event, canShowNames = false, canShowLocation = true),
        )
        assertEquals(
            "Alice entered chat range",
            RadarAlertFormatter.formatMessage(event, canShowNames = true, canShowLocation = false),
        )
        assertEquals(
            "Someone entered chat range",
            RadarAlertFormatter.formatMessage(event, canShowNames = false, canShowLocation = false),
        )

        val unnamed = event.copy(displayName = null)
        val formattedUnnamed = RadarAlertFormatter.formatMessage(unnamed, canShowNames = true, canShowLocation = false)
        assertEquals("A resident entered chat range", formattedUnnamed)
        assertFalse(formattedUnnamed.contains(avatarId.toString()))
    }

    @Test
    fun formatterSuppressesMutedAvatarsAndDisabledZones() {
        val alice = UUID.randomUUID()
        val event = RadarPresenceEvent(
            avatarId = alice,
            displayName = "Alice",
            zone = RadarPresenceZone.DRAW_DISTANCE,
            transition = RadarPresenceTransition.ENTER,
            distanceMeters = 55.0,
            timestampMs = 1_000L,
        )

        assertTrue(
            RadarAlertFormatter.shouldSuppress(
                event = event,
                mutedIds = setOf(alice),
                chatRangeEnabled = true,
                drawDistanceEnabled = true,
                regionEnabled = true,
            ),
        )
        assertTrue(
            RadarAlertFormatter.shouldSuppress(
                event = event,
                mutedIds = emptySet(),
                chatRangeEnabled = true,
                drawDistanceEnabled = false,
                regionEnabled = true,
            ),
        )
        assertFalse(
            RadarAlertFormatter.shouldSuppress(
                event = event,
                mutedIds = emptySet(),
                chatRangeEnabled = false,
                drawDistanceEnabled = true,
                regionEnabled = false,
            ),
        )
    }

    @Test
    fun foregroundAlertRouterPlaysChimeForEnabledRadarPresenceEventsOnly() = runTest {
        val radarEvents = MutableSharedFlow<RadarPresenceEvent>(extraBufferCapacity = 8)
        val played = mutableListOf<Pair<UiSoundEffect, AlertBackgroundChannel?>>()
        var allowSound = true

        val router = ForegroundAlertRouter(
            scope = backgroundScope,
            chat = MutableStateFlow(emptyList()),
            groupChat = MutableStateFlow(emptyMap()),
            conferenceChat = MutableStateFlow(emptyMap()),
            offers = MutableStateFlow(emptyList()),
            dialogs = MutableStateFlow(emptyList()),
            scriptPermissions = MutableStateFlow(emptyList()),
            paymentNotices = MutableStateFlow(emptyList()),
            groupNotices = MutableStateFlow(emptyList()),
            playSound = { effect, _, _, channel, _ -> played += effect to channel },
            radarPresenceEvents = radarEvents,
            shouldPlayRadarPresenceSound = { allowSound },
        )
        router.start()
        runCurrent()

        val event = RadarPresenceEvent(
            avatarId = UUID.randomUUID(),
            displayName = "Alice",
            zone = RadarPresenceZone.CHAT_RANGE,
            transition = RadarPresenceTransition.ENTER,
            distanceMeters = 12.0,
            timestampMs = 1_000L,
        )
        radarEvents.emit(event)
        runCurrent()
        assertEquals(listOf(UiSoundEffect.ALERT to AlertBackgroundChannel.RADAR_ALERTS), played)

        allowSound = false
        radarEvents.emit(event.copy(timestampMs = 2_000L))
        runCurrent()
        assertEquals(1, played.size)
    }

    @Test
    fun notificationPresentationCoordinatorEnqueuesRadarToastWithoutDoubleSound() = runTest {
        var soundCalls = 0
        var nowMs = 1_000L
        val coordinator = NotificationPresentationCoordinator(
            scope = backgroundScope,
            isDoNotDisturb = { false },
            onPlayAlertSound = { soundCalls++ },
            onMarkNotificationRead = {},
            clockMs = { nowMs },
        )

        val record = NotificationRecord(
            id = "radar_1",
            category = NotificationCategory.ALERTS,
            kind = NotificationKind.SIMULATOR_ALERT,
            title = "Radar Presence",
            body = "Alice entered chat range (14m)",
            timestampMs = nowMs,
            modal = false,
        )
        coordinator.enqueueRadarAlertToast(record)

        assertEquals(1, coordinator.activeAlertToasts.value.size)
        assertEquals(0, soundCalls)
    }

    @Test
    fun backgroundNotificationManagerPostsRadarAlertOnlyWhenEnabledAndBackgrounded() = runTest {
        val posted = mutableListOf<UnreadConversationSnapshot>()
        val poster = object : BackgroundNotificationPoster {
            override fun ensureChannelsRegistered() {}
            override fun postConversation(snapshot: UnreadConversationSnapshot, onlyAlertOnce: Boolean) {
                posted += snapshot
            }
            override fun postSummary(snapshot: UnreadSummarySnapshot) {}
            override fun cancel(notificationId: Int) {}
        }
        val appInForeground = MutableStateFlow(false)
        val notifyRadar = MutableStateFlow(false)
        val manager = BackgroundNotificationManager(
            session = ViewerSession(http = UrlConnectionHttp(), scope = backgroundScope),
            scope = backgroundScope,
            appInForeground = appInForeground,
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(false),
            notifyWorldAlerts = MutableStateFlow(true),
            poster = poster,
            notifyRadarAlerts = notifyRadar,
        )

        // Default off: suppressed
        manager.onRadarPresenceAlert("radar:1", "Alice entered chat range (14m)", 1_000L)
        assertTrue(posted.isEmpty())

        // Opt-in enabled while backgrounded: posted to RADAR_ALERTS channel
        notifyRadar.value = true
        manager.onRadarPresenceAlert("radar:2", "Alice entered chat range (14m)", 2_000L)
        assertEquals(1, posted.size)
        assertEquals(BackgroundNotificationChannel.RADAR_ALERTS, posted[0].baseChannel)
        assertEquals(BackgroundNotificationChannel.RADAR_ALERTS, posted[0].deliveryChannel)
    }

    @Test
    fun allRadarAlertKeysRegisteredUnderSocialAoInPrefsKeyRegistry() {
        val expectedKeys = listOf(
            Prefs.KEY_NOTIFY_RADAR_ALERTS,
            Prefs.KEY_RADAR_ALERT_CHAT_RANGE,
            Prefs.KEY_RADAR_ALERT_DRAW_DISTANCE,
            Prefs.KEY_RADAR_ALERT_REGION,
            Prefs.KEY_RADAR_ALERT_LOCAL_CHAT,
            Prefs.KEY_RADAR_ALERT_TOAST,
            Prefs.KEY_RADAR_ALERT_SOUND,
        )
        for (key in expectedKeys) {
            val spec = PrefsKeyRegistry.resolve(key)
            assertNotNull("Expected '$key' in PrefsKeyRegistry", spec)
            assertEquals(SettingsCategory.SOCIAL_AO, spec!!.category)
        }
    }
}
