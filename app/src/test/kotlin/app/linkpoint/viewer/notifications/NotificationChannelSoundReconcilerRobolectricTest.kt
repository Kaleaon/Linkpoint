package app.linkpoint.viewer.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Color
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.viewer.AndroidBackgroundNotificationPoster
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.NotificationChannelSoundReconciler
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.backgroundNotificationChannelConfigProvider
import app.linkpoint.viewer.calendar.EventReminderNotification
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.update.AndroidUpdateNotificationPoster
import app.linkpoint.viewer.update.ReleaseInfo
import app.linkpoint.viewer.update.UpdateNotifications
import app.linkpoint.viewer.voice.VoiceCallNotifications
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class NotificationChannelSoundReconcilerRobolectricTest {

    private lateinit var app: TestLinkpointApp
    private lateinit var nm: NotificationManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        nm = app.getSystemService(NotificationManager::class.java)!!
        val _ = app.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        for (channel in nm.notificationChannels.orEmpty()) {
            nm.deleteNotificationChannel(channel.id)
        }
        VoiceCallNotifications.clearTrackedNotificationsForTest()
        UpdateNotifications.activeRelease = null
    }

    private fun defaultNotificationUri(): Uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        ?: Settings.System.DEFAULT_NOTIFICATION_URI

    private fun defaultRingtoneUri(): Uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        ?: Settings.System.DEFAULT_RINGTONE_URI

    @Test
    fun reconcileAllRotatesAll12MismatchedChannelsPreservesCustomizationsAndIsIdempotent() {
        val prefs = Prefs(app)
        val defaultNotifUri = defaultNotificationUri()
        val defaultRingUri = defaultRingtoneUri()
        val notifAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val ringAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val customPattern = longArrayOf(0L, 120L, 80L, 240L)

        // Seed all 9 BackgroundNotificationChannel v1 channels with default sound + custom OS attributes,
        // while Prefs expects Silent on every category.
        for (channel in BackgroundNotificationChannel.entries) {
            val ch = NotificationChannel(
                channel.versionedChannelId(1),
                channel.displayName,
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                enableVibration(true)
                vibrationPattern = customPattern
                lightColor = Color.GREEN
                enableLights(true)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(false)
                setBypassDnd(true)
                setAllowBubbles(false)
                setSound(defaultNotifUri, notifAttrs)
            }
            nm.createNotificationChannel(ch)
            prefs.setNotificationToneUri(channel.channelId, Prefs.NOTIFICATION_TONE_SILENT)
        }

        // Seed incoming voice call v2 (default ringtone -> Prefs expects silent)
        val incomingV2 = NotificationChannel(
            VoiceCallNotifications.incomingCallChannelId(VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION),
            "Incoming Voice Calls",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            enableVibration(true)
            vibrationPattern = customPattern
            lightColor = Color.BLUE
            enableLights(true)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
            setShowBadge(false)
            setBypassDnd(true)
            setSound(defaultRingUri, ringAttrs)
        }
        nm.createNotificationChannel(incomingV2)
        prefs.incomingVoiceCallRingtoneUri = Prefs.NOTIFICATION_TONE_SILENT

        // Seed missed voice call v1 (default notif -> Prefs expects silent)
        val missedV1 = NotificationChannel(
            VoiceCallNotifications.missedCallChannelId(VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION),
            "Missed Voice Calls",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            enableLights(true)
            lightColor = Color.CYAN
            setBypassDnd(true)
            setSound(defaultNotifUri, notifAttrs)
        }
        nm.createNotificationChannel(missedV1)
        prefs.missedVoiceCallToneUri = Prefs.NOTIFICATION_TONE_SILENT

        // Seed app updates v1 (default notif -> Prefs expects silent)
        val updatesV1 = NotificationChannel(
            UpdateNotifications.channelId(UpdateNotifications.DEFAULT_CHANNEL_REVISION),
            "App Updates",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            enableVibration(true)
            vibrationPattern = customPattern
            setBypassDnd(true)
            setShowBadge(false)
            setSound(defaultNotifUri, notifAttrs)
        }
        nm.createNotificationChannel(updatesV1)
        prefs.appUpdatesToneUri = Prefs.NOTIFICATION_TONE_SILENT

        // Run reconciliation across all 12 channels
        val firstResult = NotificationChannelSoundReconciler.reconcileAll(
            context = app,
            prefs = prefs,
        )
        assertEquals(12, firstResult.totalRotated)
        assertEquals(BackgroundNotificationChannel.entries.size, firstResult.rotatedBackgroundChannels.size)
        assertEquals(
            VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION + 1,
            firstResult.rotatedIncomingVoiceRevision,
        )
        assertEquals(
            VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION + 1,
            firstResult.rotatedMissedVoiceRevision,
        )
        assertEquals(
            UpdateNotifications.DEFAULT_CHANNEL_REVISION + 1,
            firstResult.rotatedAppUpdatesRevision,
        )

        // Verify all 9 background channels rotated v1 -> v2, deleted v1, set silent sound, and kept OS customizations
        for (channel in BackgroundNotificationChannel.entries) {
            assertEquals(2, prefs.notificationChannelRevision(channel.channelId))
            assertNull(nm.getNotificationChannel(channel.versionedChannelId(1)))
            val rotated = nm.getNotificationChannel(channel.versionedChannelId(2))
            assertNotNull("Expected rotated channel for ${channel.channelId}", rotated)
            assertNull("Expected silent sound for ${channel.channelId}", rotated!!.sound)
            assertEquals(NotificationManager.IMPORTANCE_LOW, rotated.importance)
            assertTrue(rotated.shouldVibrate())
            assertArrayEquals(customPattern, rotated.vibrationPattern)
            assertEquals(Color.GREEN, rotated.lightColor)
            assertTrue(rotated.shouldShowLights())
            assertEquals(Notification.VISIBILITY_PRIVATE, rotated.lockscreenVisibility)
            assertFalse(rotated.canShowBadge())
            assertTrue(rotated.canBypassDnd())
            assertFalse(rotated.canBubble())
        }

        // Verify incoming voice call rotated v2 -> v3
        val expectedIncomingRev = VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION + 1
        assertEquals(expectedIncomingRev, prefs.incomingVoiceCallChannelRevision)
        assertNull(nm.getNotificationChannel(VoiceCallNotifications.incomingCallChannelId(2)))
        val rotatedIncoming = nm.getNotificationChannel(VoiceCallNotifications.incomingCallChannelId(expectedIncomingRev))
        assertNotNull(rotatedIncoming)
        assertNull(rotatedIncoming!!.sound)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, rotatedIncoming.importance)
        assertArrayEquals(customPattern, rotatedIncoming.vibrationPattern)
        assertEquals(Color.BLUE, rotatedIncoming.lightColor)
        assertTrue(rotatedIncoming.canBypassDnd())

        // Verify missed voice call rotated v1 -> v2
        val expectedMissedRev = VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION + 1
        assertEquals(expectedMissedRev, prefs.missedVoiceCallChannelRevision)
        assertNull(nm.getNotificationChannel(VoiceCallNotifications.missedCallChannelId(1)))
        val rotatedMissed = nm.getNotificationChannel(VoiceCallNotifications.missedCallChannelId(expectedMissedRev))
        assertNotNull(rotatedMissed)
        assertNull(rotatedMissed!!.sound)
        assertEquals(NotificationManager.IMPORTANCE_LOW, rotatedMissed.importance)
        assertEquals(Color.CYAN, rotatedMissed.lightColor)
        assertTrue(rotatedMissed.canBypassDnd())

        // Verify app updates rotated v1 -> v2
        val expectedUpdatesRev = UpdateNotifications.DEFAULT_CHANNEL_REVISION + 1
        assertEquals(expectedUpdatesRev, prefs.appUpdatesChannelRevision)
        assertNull(nm.getNotificationChannel(UpdateNotifications.channelId(1)))
        val rotatedUpdates = nm.getNotificationChannel(UpdateNotifications.channelId(expectedUpdatesRev))
        assertNotNull(rotatedUpdates)
        assertNull(rotatedUpdates!!.sound)
        assertEquals(NotificationManager.IMPORTANCE_LOW, rotatedUpdates.importance)
        assertArrayEquals(customPattern, rotatedUpdates.vibrationPattern)
        assertFalse(rotatedUpdates.canShowBadge())
        assertTrue(rotatedUpdates.canBypassDnd())

        // Calling reconcileAll a second time performs zero rotations and zero revision increments
        val secondResult = NotificationChannelSoundReconciler.reconcileAll(
            context = app,
            prefs = prefs,
        )
        assertEquals(0, secondResult.totalRotated)
        for (channel in BackgroundNotificationChannel.entries) {
            assertEquals(2, prefs.notificationChannelRevision(channel.channelId))
            assertNotNull(nm.getNotificationChannel(channel.versionedChannelId(2)))
            assertNull(nm.getNotificationChannel(channel.versionedChannelId(3)))
        }
        assertEquals(expectedIncomingRev, prefs.incomingVoiceCallChannelRevision)
        assertEquals(expectedMissedRev, prefs.missedVoiceCallChannelRevision)
        assertEquals(expectedUpdatesRev, prefs.appUpdatesChannelRevision)
    }

    @Test
    fun ensureChannelsRegistrationReconcilesStaleSoundsOnceAndPreservesOsCustomizations() {
        val prefs = Prefs(app)
        val defaultNotifUri = defaultNotificationUri()
        val defaultRingUri = defaultRingtoneUri()
        val notifAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val ringAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        // 1. BackgroundNotificationManager / AndroidBackgroundNotificationPoster.ensureChannelsRegistered
        val stalePrivateIm = NotificationChannel(
            BackgroundNotificationChannel.PRIVATE_IM.versionedChannelId(1),
            "Private IMs",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setSound(defaultNotifUri, notifAttrs)
            setBypassDnd(true)
            setShowBadge(false)
        }
        nm.createNotificationChannel(stalePrivateIm)
        prefs.setNotificationToneUri(BackgroundNotificationChannel.PRIVATE_IM.channelId, Prefs.NOTIFICATION_TONE_SILENT)

        val updatedRevisions = LinkedHashMap<BackgroundNotificationChannel, Int>()
        val poster1 = AndroidBackgroundNotificationPoster(
            context = app,
            channelConfigProvider = backgroundNotificationChannelConfigProvider(prefs),
            onChannelRevisionUpdated = { ch, rev ->
                prefs.setNotificationChannelRevision(ch.channelId, rev)
                updatedRevisions[ch] = rev
            },
        )
        poster1.ensureChannelsRegistered()

        assertEquals(2, updatedRevisions[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(2, prefs.notificationChannelRevision(BackgroundNotificationChannel.PRIVATE_IM.channelId))
        assertNull(nm.getNotificationChannel("private_im_v1"))
        val privateImV2 = nm.getNotificationChannel("private_im_v2")
        assertNotNull(privateImV2)
        assertNull(privateImV2!!.sound)
        assertEquals(NotificationManager.IMPORTANCE_LOW, privateImV2.importance)
        assertTrue(privateImV2.canBypassDnd())
        assertFalse(privateImV2.canShowBadge())

        // Second registration on a fresh cold-start poster must not rotate again
        updatedRevisions.clear()
        val poster2 = AndroidBackgroundNotificationPoster(
            context = app,
            channelConfigProvider = backgroundNotificationChannelConfigProvider(prefs),
            onChannelRevisionUpdated = { ch, rev ->
                prefs.setNotificationChannelRevision(ch.channelId, rev)
                updatedRevisions[ch] = rev
            },
        )
        poster2.ensureChannelsRegistered()
        assertTrue("No channels should rotate when sounds already match", updatedRevisions.isEmpty())
        assertEquals(2, prefs.notificationChannelRevision(BackgroundNotificationChannel.PRIVATE_IM.channelId))
        assertNotNull(nm.getNotificationChannel("private_im_v2"))
        assertNull(nm.getNotificationChannel("private_im_v3"))

        // 2. VoiceCallNotifications.ensureChannels
        nm.createNotificationChannel(
            NotificationChannel(
                VoiceCallNotifications.incomingCallChannelId(2),
                "Incoming Voice Calls",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                setSound(defaultRingUri, ringAttrs)
                setBypassDnd(true)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                VoiceCallNotifications.missedCallChannelId(1),
                "Missed Voice Calls",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setSound(defaultNotifUri, notifAttrs)
                enableLights(true)
                lightColor = Color.MAGENTA
            },
        )
        prefs.incomingVoiceCallRingtoneUri = Prefs.NOTIFICATION_TONE_SILENT
        prefs.missedVoiceCallToneUri = Prefs.NOTIFICATION_TONE_SILENT

        var incomingCallbackRev: Int? = null
        var missedCallbackRev: Int? = null
        VoiceCallNotifications.ensureChannels(
            context = app,
            nm = nm,
            onIncomingRevisionUpdated = { incomingCallbackRev = it },
            onMissedRevisionUpdated = { missedCallbackRev = it },
        )
        assertEquals(3, incomingCallbackRev)
        assertEquals(2, missedCallbackRev)
        assertEquals(3, prefs.incomingVoiceCallChannelRevision)
        assertEquals(2, prefs.missedVoiceCallChannelRevision)
        assertNull(nm.getNotificationChannel("voice_incoming_call_v2"))
        assertNull(nm.getNotificationChannel("voice_missed_call_v1"))
        val incomingV3 = nm.getNotificationChannel("voice_incoming_call_v3")
        val missedV2 = nm.getNotificationChannel("voice_missed_call_v2")
        assertNotNull(incomingV3)
        assertNotNull(missedV2)
        assertNull(incomingV3!!.sound)
        assertTrue(incomingV3.canBypassDnd())
        assertNull(missedV2!!.sound)
        assertEquals(Color.MAGENTA, missedV2.lightColor)

        // Calling VoiceCallNotifications.ensureChannels again must be a no-op on revisions
        incomingCallbackRev = null
        missedCallbackRev = null
        VoiceCallNotifications.ensureChannels(
            context = app,
            nm = nm,
            onIncomingRevisionUpdated = { incomingCallbackRev = it },
            onMissedRevisionUpdated = { missedCallbackRev = it },
        )
        assertNull(incomingCallbackRev)
        assertNull(missedCallbackRev)
        assertEquals(3, prefs.incomingVoiceCallChannelRevision)
        assertEquals(2, prefs.missedVoiceCallChannelRevision)

        // 3. UpdateNotifications.ensureChannel
        nm.createNotificationChannel(
            NotificationChannel(
                UpdateNotifications.channelId(1),
                "App Updates",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setSound(defaultNotifUri, notifAttrs)
                setBypassDnd(true)
            },
        )
        prefs.appUpdatesToneUri = Prefs.NOTIFICATION_TONE_SILENT

        var updatesCallbackRev: Int? = null
        UpdateNotifications.ensureChannel(
            context = app,
            onRevisionUpdated = { updatesCallbackRev = it },
        )
        assertEquals(2, updatesCallbackRev)
        assertEquals(2, prefs.appUpdatesChannelRevision)
        assertNull(nm.getNotificationChannel("app_updates_v1"))
        val updatesV2 = nm.getNotificationChannel("app_updates_v2")
        assertNotNull(updatesV2)
        assertNull(updatesV2!!.sound)
        assertEquals(NotificationManager.IMPORTANCE_LOW, updatesV2.importance)
        assertTrue(updatesV2.canBypassDnd())

        // Second call must not rotate again
        updatesCallbackRev = null
        UpdateNotifications.ensureChannel(
            context = app,
            onRevisionUpdated = { updatesCallbackRev = it },
        )
        assertNull(updatesCallbackRev)
        assertEquals(2, prefs.appUpdatesChannelRevision)
        assertNotNull(nm.getNotificationChannel("app_updates_v2"))
        assertNull(nm.getNotificationChannel("app_updates_v3"))

        // 4. EventReminderNotification.ensureChannel
        prefs.setNotificationToneUri(BackgroundNotificationChannel.EVENT_REMINDERS.channelId, Prefs.NOTIFICATION_TONE_SILENT)
        val reminderChannelId = EventReminderNotification.ensureChannel(app)
        assertEquals("event_reminders_v2", reminderChannelId)
        assertEquals(2, prefs.notificationChannelRevision(BackgroundNotificationChannel.EVENT_REMINDERS.channelId))
        assertNull(nm.getNotificationChannel("event_reminders_v1"))
        assertNull(nm.getNotificationChannel("event_reminders_v2")?.sound)
        assertEquals("event_reminders_v2", EventReminderNotification.ensureChannel(app))
        assertEquals(2, prefs.notificationChannelRevision(BackgroundNotificationChannel.EVENT_REMINDERS.channelId))
    }

    @Test
    fun unplayableRestoredToneUriFallsBackToSystemDefaultAndNeverLoopsAcrossColdStarts() {
        val prefs = Prefs(app)
        val missingToneUri = "content://nonexistent.provider/missing_device_tone_42"
        val defaultNotifUri = defaultNotificationUri()
        val defaultRingUri = defaultRingtoneUri()

        // Seed existing silent channels so the unplayable URI (which resolves to system default) is a real mismatch
        nm.createNotificationChannel(
            NotificationChannel(
                BackgroundNotificationChannel.GROUP_CHAT.versionedChannelId(1),
                "Group Chat",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { setSound(null, null) },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                VoiceCallNotifications.incomingCallChannelId(2),
                "Incoming Voice Calls",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { setSound(null, null) },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                VoiceCallNotifications.missedCallChannelId(1),
                "Missed Voice Calls",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { setSound(null, null) },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                UpdateNotifications.channelId(1),
                "App Updates",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { setSound(null, null) },
        )

        prefs.setNotificationToneUri(BackgroundNotificationChannel.GROUP_CHAT.channelId, missingToneUri)
        prefs.incomingVoiceCallRingtoneUri = missingToneUri
        prefs.missedVoiceCallToneUri = missingToneUri
        prefs.appUpdatesToneUri = missingToneUri

        // Cold start 1: rotates each channel once to the system default sound
        AndroidBackgroundNotificationPoster(
            context = app,
            channelConfigProvider = backgroundNotificationChannelConfigProvider(prefs),
        ).ensureChannelsRegistered()
        VoiceCallNotifications.ensureChannels(app, nm)
        UpdateNotifications.ensureChannel(app)

        assertEquals(2, prefs.notificationChannelRevision(BackgroundNotificationChannel.GROUP_CHAT.channelId))
        assertEquals(defaultNotifUri, nm.getNotificationChannel("group_chat_v2")?.sound)
        assertEquals(3, prefs.incomingVoiceCallChannelRevision)
        assertEquals(defaultRingUri, nm.getNotificationChannel("voice_incoming_call_v3")?.sound)
        assertEquals(2, prefs.missedVoiceCallChannelRevision)
        assertEquals(defaultNotifUri, nm.getNotificationChannel("voice_missed_call_v2")?.sound)
        assertEquals(2, prefs.appUpdatesChannelRevision)
        assertEquals(defaultNotifUri, nm.getNotificationChannel("app_updates_v2")?.sound)

        // Cold start 2 & 3: zero additional rotations even though Prefs still stores the unplayable URI
        repeat(2) {
            AndroidBackgroundNotificationPoster(
                context = app,
                channelConfigProvider = backgroundNotificationChannelConfigProvider(prefs),
            ).ensureChannelsRegistered()
            VoiceCallNotifications.ensureChannels(app, nm)
            UpdateNotifications.ensureChannel(app)
            val reconcile = NotificationChannelSoundReconciler.reconcileAll(app, prefs)
            assertEquals(0, reconcile.totalRotated)
        }

        assertEquals(2, prefs.notificationChannelRevision(BackgroundNotificationChannel.GROUP_CHAT.channelId))
        assertEquals(3, prefs.incomingVoiceCallChannelRevision)
        assertEquals(2, prefs.missedVoiceCallChannelRevision)
        assertEquals(2, prefs.appUpdatesChannelRevision)
    }

    @Test
    fun coldStartNotificationPostersTargetNewlyRotatedChannelIdsAndSyncViewerHostRevisions() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val shadowNm = Shadows.shadowOf(nm)
        val prefs = Prefs(app)

        // Seed stale silent channels while Prefs expects system default sound
        nm.createNotificationChannel(
            NotificationChannel(
                VoiceCallNotifications.incomingCallChannelId(2),
                "Incoming Voice Calls",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { setSound(null, null) },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                VoiceCallNotifications.missedCallChannelId(1),
                "Missed Voice Calls",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { setSound(null, null) },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                UpdateNotifications.channelId(1),
                "App Updates",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { setSound(null, null) },
        )
        prefs.incomingVoiceCallRingtoneUri = null
        prefs.missedVoiceCallToneUri = null
        prefs.appUpdatesToneUri = null

        val call = IncomingVoiceCall(
            callId = "cold-call-1",
            sessionId = UUID.randomUUID(),
            callerId = UUID.randomUUID(),
            callerName = "Alice",
        )
        assertTrue(VoiceCallNotifications.showIncomingCall(app, call))
        val incomingNotif = shadowNm.getNotification(VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL)
        assertNotNull(incomingNotif)
        assertEquals("voice_incoming_call_v3", incomingNotif.channelId)
        assertNull(nm.getNotificationChannel("voice_incoming_call_v2"))

        assertTrue(VoiceCallNotifications.showMissedCall(app, call))
        val missedNotif = shadowNm.getNotification(
            VoiceCallNotifications.missedCallNotificationId(call.sessionId.toString()),
        )
        assertNotNull(missedNotif)
        assertEquals("voice_missed_call_v2", missedNotif.channelId)
        assertNull(nm.getNotificationChannel("voice_missed_call_v1"))

        val release = ReleaseInfo(
            tag = "v9.9.9",
            name = "Test release",
            run = 999,
            apk = null,
        )
        AndroidUpdateNotificationPoster(app).postReadyToInstall(release)
        val updateNotif = shadowNm.getNotification(UpdateNotifications.NOTIFICATION_ID)
        assertNotNull(updateNotif)
        assertEquals("app_updates_v2", updateNotif.channelId)
        assertNull(nm.getNotificationChannel("app_updates_v1"))

        // Verify ViewerHost in-memory revision StateFlows stay synced when helper callbacks rotate channels
        val host = app.host
        // Override existing OS channel sounds to silent so ViewerHost helper calls trigger reconciliation
        nm.getNotificationChannel(
            VoiceCallNotifications.incomingCallChannelId(host.incomingVoiceCallChannelRevision.value),
        )!!.setSound(null, null)
        nm.getNotificationChannel(
            VoiceCallNotifications.missedCallChannelId(host.missedVoiceCallChannelRevision.value),
        )!!.setSound(null, null)
        nm.getNotificationChannel(
            UpdateNotifications.channelId(host.appUpdatesChannelRevision.value),
        )!!.setSound(null, null)
        val priorIncomingRev = host.incomingVoiceCallChannelRevision.value
        val priorMissedRev = host.missedVoiceCallChannelRevision.value
        val priorUpdatesRev = host.appUpdatesChannelRevision.value

        VoiceCallNotifications.ensureChannels(app, nm)
        UpdateNotifications.ensureChannel(app)

        assertEquals(priorIncomingRev + 1, host.incomingVoiceCallChannelRevision.value)
        assertEquals(priorMissedRev + 1, host.missedVoiceCallChannelRevision.value)
        assertEquals(priorUpdatesRev + 1, host.appUpdatesChannelRevision.value)
    }
}
