package app.linkpoint.viewer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.RingtoneManager
import android.net.Uri
import android.os.LocaleList
import androidx.glance.ExperimentalGlanceApi
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTierThresholds
import app.linkpoint.viewer.calendar.EventReminderStore
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.locale.AppLocaleController
import app.linkpoint.viewer.notifications.ChatDirectReplyReceiver
import app.linkpoint.viewer.notifications.EventReminderBootReceiver
import app.linkpoint.viewer.notifications.EventReminderReceiver
import app.linkpoint.viewer.notifications.McpApprovalActionReceiver
import app.linkpoint.viewer.tiles.LinkpointAwayTileService
import app.linkpoint.viewer.tiles.LinkpointVoiceMuteTileService
import app.linkpoint.viewer.voice.VoiceCallActionReceiver
import app.linkpoint.viewer.voice.VoiceCallNotifications
import app.linkpoint.viewer.widgets.PresenceGlanceWidgetReceiver
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * Robolectric [LinkpointApp] subclass that tracks lazy `installNativeJ2kDecoder()` invocations
 * while keeping [LinkpointApp.onCreate] lightweight (matching production behavior without `.so` loads).
 */
class LazyTrackingLinkpointApp : LinkpointApp() {
    val j2kInstallCalls = AtomicInteger(0)

    override fun probeDeviceHardwareProfile(): DeviceHardwareProfile = DeviceHardwareProfile(
        isLowRamDevice = false,
        totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
        memoryClassMb = 256,
        largeMemoryClassMb = 512,
        maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
    )

    override fun initNativeGraphics() {
        // Native Android .so libraries are not loaded on the host JVM.
    }

    override fun installNativeJ2kDecoder(): Boolean {
        val _ = j2kInstallCalls.incrementAndGet()
        return false
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LazyTrackingLinkpointApp::class)
class LazyViewerHostAndBootReceiverRobolectricTest {

    private lateinit var app: LazyTrackingLinkpointApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        EventReminderStore.clearAllForTesting(app)
    }

    @After
    fun tearDown() {
        EventReminderStore.clearAllForTesting(app)
    }

    @Test
    fun onCreateLeavesHostUninitializedAndSkipsNativeJ2kDecoder() {
        assertNull("LinkpointApp.onCreate() must not eagerly construct ViewerHost", app.hostOrNull)
        assertEquals(
            "LinkpointApp.onCreate() must not eagerly load NativeJ2kDecoder",
            0,
            app.j2kInstallCalls.get(),
        )
        assertNotNull("Lightweight bugReporter must still initialize in onCreate()", app.bugReporter)
    }

    @Test
    fun eventReminderReceiversDoNotInitializeViewerHostOrNativeJ2k() {
        val nowMs = System.currentTimeMillis()
        val dueReminder = ScheduledEventReminder(
            id = "lazy_boot_1",
            title = "Quiet Harbor Concert",
            regionName = "Quiet Harbor",
            localX = 128,
            localY = 128,
            localZ = 25,
            slurl = "secondlife://Quiet%20Harbor/128/128/25",
            startTimeUtcMs = nowMs + 15L * 60_000L,
            endTimeUtcMs = nowMs + 75L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs - 1_000L,
        )
        val _ = EventReminderStore.upsert(app, dueReminder)

        EventReminderBootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        EventReminderBootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        kotlinx.coroutines.runBlocking { EventReminderBootReceiver.awaitPendingWorkForTesting() }
        val fireIntent = Intent(app, EventReminderReceiver::class.java).apply {
            action = EventReminderReceiver.ACTION_FIRE_REMINDER
            putExtra(EventReminderReceiver.EXTRA_REMINDER_ID, dueReminder.id)
        }
        EventReminderReceiver().onReceive(app, fireIntent)
        kotlinx.coroutines.runBlocking { EventReminderReceiver.awaitPendingWorkForTesting() }

        assertNull("Event reminder receivers must not initialize ViewerHost", app.hostOrNull)
        assertEquals(0, app.j2kInstallCalls.get())
    }

    @Test
    fun offlineWidgetAndQuickSettingsTilesDoNotInitializeViewerHost() {
        val widgetUpdate = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(1))
        }
        val widgetJob = SupervisorJob()
        val widgetReceiver = object : PresenceGlanceWidgetReceiver() {
            @OptIn(ExperimentalGlanceApi::class)
            override val coroutineContext: CoroutineContext =
                Dispatchers.Default + widgetJob + CoroutineExceptionHandler { _, _ -> }
        }
        try {
            widgetReceiver.onReceive(app, widgetUpdate)

            val voiceTile = Robolectric.buildService(LinkpointVoiceMuteTileService::class.java).create().get()
            val awayTile = Robolectric.buildService(LinkpointAwayTileService::class.java).create().get()
            voiceTile.onStartListening()
            voiceTile.onClick()
            awayTile.onStartListening()
            awayTile.onClick()

            assertNull("Offline widget and Quick Settings tiles must not initialize ViewerHost", app.hostOrNull)
            assertEquals(0, app.j2kInstallCalls.get())
        } finally {
            widgetJob.cancel()
        }
    }

    @Test
    fun opportunisticReceiversLocaleRefreshAndMemoryCallbacksDoNotInitializeViewerHost() {
        LocaleRefreshCoordinator.refresh(app)
        AppLocaleController.setAppLocale(app, "fr")
        app.onConfigurationChanged(Configuration(app.resources.configuration))
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        app.onLowMemory()

        ChatDirectReplyReceiver().onReceive(app, Intent("app.linkpoint.viewer.action.DIRECT_REPLY"))
        McpApprovalActionReceiver().onReceive(
            app,
            Intent(McpApprovalNotificationActions.ACTION_DENY).apply {
                putExtra(McpApprovalNotificationActions.EXTRA_REQUEST_ID, "req-1")
                putExtra(McpApprovalNotificationActions.EXTRA_ACTION_NONCE, "nonce-1")
            },
        )
        VoiceCallActionReceiver().onReceive(
            app,
            Intent(VoiceCallNotifications.ACTION_TOGGLE_MUTE),
        )

        val voiceTrampoline = Robolectric.buildActivity(VoiceCallAcceptActivity::class.java).create()
        val shortcutTrampoline = Robolectric.buildActivity(LauncherShortcutActivity::class.java).create()
        try {
            assertTrue(voiceTrampoline.get().isFinishing)
            assertTrue(shortcutTrampoline.get().isFinishing)
        } finally {
            val _ = voiceTrampoline.destroy()
            val _ = shortcutTrampoline.destroy()
        }

        assertNull("Opportunistic callers must not initialize ViewerHost", app.hostOrNull)
        assertEquals(0, app.j2kInstallCalls.get())
    }

    @Test
    fun coldStartLocaleRefreshUpdatesLocalizedLabelsOnRotatedChannelsPreservesTonesAndAvoidsV1() {
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val prefs = Prefs(app)
        val defaultNotificationUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val customAlarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val customRingtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

        // Seed rotated _v2+ revisions and a mix of custom, silent, and default tones across all 9 categories.
        val expectedRevisions = LinkedHashMap<BackgroundNotificationChannel, Int>()
        val expectedToneUris = LinkedHashMap<BackgroundNotificationChannel, String?>()
        val expectedSounds = LinkedHashMap<BackgroundNotificationChannel, Uri?>()

        BackgroundNotificationChannel.entries.forEachIndexed { index, channel ->
            val revision = index + 2
            val (persistedTone, expectedSound) = when (index % 3) {
                0 -> customAlarmUri.toString() to customAlarmUri

                1 -> Prefs.NOTIFICATION_TONE_SILENT to null

                else -> if (index == 2) {
                    customRingtoneUri.toString() to customRingtoneUri
                } else {
                    null to defaultNotificationUri
                }
            }
            expectedRevisions[channel] = revision
            expectedToneUris[channel] = persistedTone
            expectedSounds[channel] = expectedSound
            prefs.setNotificationChannelRevision(channel.channelId, revision)
            prefs.setNotificationToneUri(channel.channelId, persistedTone)
            nm.deleteNotificationChannel(channel.versionedChannelId(1))
        }
        // Keep radar importance migration uncompleted to ensure cold-start locale refresh does not rotate it.
        prefs.notifyRadarImportanceMigrated = false

        // Pre-register the active _v2+ channels with English labels (and legacy IMPORTANCE_LOW for RADAR_ALERTS).
        val enConfig = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("en"))
        }
        val enContext = app.createConfigurationContext(enConfig)
        for (channel in BackgroundNotificationChannel.entries) {
            val revision = expectedRevisions.getValue(channel)
            val importance = if (channel == BackgroundNotificationChannel.RADAR_ALERTS) {
                NotificationManager.IMPORTANCE_LOW
            } else {
                channel.importance
            }
            val initialChannel = NotificationChannel(
                channel.versionedChannelId(revision),
                enContext.getString(channel.displayNameRes),
                importance,
            ).apply {
                description = enContext.getString(channel.descriptionRes)
                val sound = expectedSounds[channel]
                if (sound == null) {
                    setSound(null, null)
                } else {
                    setSound(sound, audioAttributes)
                }
            }
            nm.createNotificationChannel(initialChannel)
            assertNull(nm.getNotificationChannel(channel.versionedChannelId(1)))
        }

        // Trigger a cold-start locale refresh using a configuration-updated French context.
        assertNull("Precondition: ViewerHost must be uninitialized", app.hostOrNull)
        val frConfig = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("fr"))
        }
        val frContext = app.createConfigurationContext(frConfig)
        LocaleRefreshCoordinator.refresh(frContext)

        for (channel in BackgroundNotificationChannel.entries) {
            val revision = expectedRevisions.getValue(channel)
            val activeId = channel.versionedChannelId(revision)
            val v1Id = channel.versionedChannelId(1)
            assertNull(
                "Cold-start locale refresh must not create orphaned $v1Id when persisted revision is $revision",
                nm.getNotificationChannel(v1Id),
            )
            val activeChannel = nm.getNotificationChannel(activeId)
            assertNotNull("Active channel $activeId must exist after cold-start locale refresh", activeChannel)
            assertEquals(
                "Active channel $activeId must receive localized name",
                frContext.getString(channel.displayNameRes),
                activeChannel!!.name.toString(),
            )
            assertEquals(
                "Active channel $activeId must receive localized description",
                frContext.getString(channel.descriptionRes),
                activeChannel.description,
            )
            assertEquals(
                "Active channel $activeId must preserve persisted tone (${expectedToneUris[channel]})",
                expectedSounds[channel],
                activeChannel.sound,
            )
            assertEquals(
                "Cold-start locale refresh must not rotate persisted revision for ${channel.channelId}",
                revision,
                prefs.notificationChannelRevision(channel.channelId),
            )
        }

        assertEquals(
            "Cold-start locale refresh must not mark radar importance migrated outside ViewerHost",
            false,
            prefs.notifyRadarImportanceMigrated,
        )
        assertNull("Cold-start locale refresh must not initialize ViewerHost", app.hostOrNull)
        assertEquals(0, app.j2kInstallCalls.get())
    }

    @Test
    fun coldStartOnConfigurationChangedRefreshesRotatedChannelsWithoutInitializingViewerHost() {
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val prefs = Prefs(app)
        val customToneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)

        prefs.setNotificationChannelRevision(BackgroundNotificationChannel.PRIVATE_IM.channelId, 3)
        prefs.setNotificationToneUri(BackgroundNotificationChannel.PRIVATE_IM.channelId, customToneUri.toString())
        prefs.setNotificationChannelRevision(BackgroundNotificationChannel.GROUP_CHAT.channelId, 4)
        prefs.setNotificationToneUri(BackgroundNotificationChannel.GROUP_CHAT.channelId, Prefs.NOTIFICATION_TONE_SILENT)
        nm.deleteNotificationChannel(BackgroundNotificationChannel.PRIVATE_IM.versionedChannelId(1))
        nm.deleteNotificationChannel(BackgroundNotificationChannel.GROUP_CHAT.versionedChannelId(1))

        val enConfig = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("en"))
        }
        val enContext = app.createConfigurationContext(enConfig)
        nm.createNotificationChannel(
            NotificationChannel(
                BackgroundNotificationChannel.PRIVATE_IM.versionedChannelId(3),
                enContext.getString(BackgroundNotificationChannel.PRIVATE_IM.displayNameRes),
                BackgroundNotificationChannel.PRIVATE_IM.importance,
            ).apply {
                description = enContext.getString(BackgroundNotificationChannel.PRIVATE_IM.descriptionRes)
                setSound(customToneUri, audioAttributes)
            },
        )

        val frConfig = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("fr"))
        }
        val frContext = app.createConfigurationContext(frConfig)

        assertNull(app.hostOrNull)
        app.onConfigurationChanged(frConfig)

        assertNull(nm.getNotificationChannel(BackgroundNotificationChannel.PRIVATE_IM.versionedChannelId(1)))
        assertNull(nm.getNotificationChannel(BackgroundNotificationChannel.GROUP_CHAT.versionedChannelId(1)))

        val privateImV3 = nm.getNotificationChannel(BackgroundNotificationChannel.PRIVATE_IM.versionedChannelId(3))
        assertNotNull(privateImV3)
        assertEquals(frContext.getString(BackgroundNotificationChannel.PRIVATE_IM.displayNameRes), privateImV3!!.name.toString())
        assertEquals(customToneUri, privateImV3.sound)

        val groupChatV4 = nm.getNotificationChannel(BackgroundNotificationChannel.GROUP_CHAT.versionedChannelId(4))
        assertNotNull(groupChatV4)
        assertEquals(frContext.getString(BackgroundNotificationChannel.GROUP_CHAT.displayNameRes), groupChatV4!!.name.toString())
        assertNull(groupChatV4.sound)

        assertNull("Cold-start onConfigurationChanged must not initialize ViewerHost", app.hostOrNull)
        assertEquals(0, app.j2kInstallCalls.get())
    }

    @Test
    fun concurrentFirstHostAccessInitializesViewerHostAndNativeJ2kExactlyOnce() {
        assertNull(app.hostOrNull)
        val threadCount = 4
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threadCount)
        val hosts = arrayOfNulls<ViewerHost>(threadCount)
        val errors = arrayOfNulls<Throwable>(threadCount)

        for (i in 0 until threadCount) {
            Thread {
                try {
                    val _ = startGate.await(5, TimeUnit.SECONDS)
                    hosts[i] = app.host
                } catch (t: Throwable) {
                    errors[i] = t
                } finally {
                    doneGate.countDown()
                }
            }.start()
        }
        startGate.countDown()
        assertTrue("Concurrent host init threads timed out", doneGate.await(15, TimeUnit.SECONDS))

        for (i in 0 until threadCount) {
            assertNull("Unexpected error on thread $i: ${errors[i]}", errors[i])
            assertNotNull("Thread $i received null host", hosts[i])
            assertSame("All concurrent callers must receive the exact same ViewerHost", hosts[0], hosts[i])
        }
        assertSame(hosts[0], app.hostOrNull)
        assertEquals("NativeJ2kDecoder must be installed exactly once", 1, app.j2kInstallCalls.get())
        assertTrue(
            "BackgroundAssetCacheEngine should start once ViewerHost is initialized",
            hosts[0]!!.backgroundCache.telemetry.value.running,
        )
    }

    @Test
    fun mainActivityInitializesHostOnceAndReconcilesPersistedBootReceiverState() {
        val bootComponent = ComponentName(app, EventReminderBootReceiver::class.java)
        app.packageManager.setComponentEnabledSetting(
            bootComponent,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        val nowMs = System.currentTimeMillis()
        val future = ScheduledEventReminder(
            id = "main_reconcile_1",
            title = "Foreground Reconcile Event",
            regionName = "Sun Island",
            localX = 64,
            localY = 64,
            localZ = 25,
            slurl = "secondlife://Sun%20Island/64/64/25",
            startTimeUtcMs = nowMs + 2L * 60L * 60_000L,
            endTimeUtcMs = nowMs + 3L * 60L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs + 60L * 60_000L,
        )
        val _ = EventReminderStore.upsert(app, future)

        assertNull(app.hostOrNull)
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            assertNotNull("MainActivity must trigger lazy ViewerHost initialization", app.hostOrNull)
            assertEquals(1, app.j2kInstallCalls.get())
            assertEquals(
                "MainActivity must reconcile EventReminderBootReceiver for persisted future reminders",
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                app.packageManager.getComponentEnabledSetting(bootComponent),
            )
        } finally {
            val _ = controller.destroy()
        }
    }

    @Test
    fun bubbleChatActivityDoesNotInitializeHostWhenCold() {
        assertNull(app.hostOrNull)
        val controller = Robolectric.buildActivity(BubbleChatActivity::class.java).create().start()
        try {
            assertNull("Cold BubbleChatActivity must not trigger lazy ViewerHost initialization", app.hostOrNull)
            assertEquals(0, app.j2kInstallCalls.get())
        } finally {
            val _ = controller.stop().destroy()
        }
    }

    @Test
    fun viewerServiceDoesNotInitializeHostWhenColdAndResolvesWarmHost() {
        assertNull(app.hostOrNull)
        val controller = Robolectric.buildService(ViewerService::class.java).create()
        try {
            val service = controller.get()
            assertNull(service.resolveHostEffectiveConnectionState())
            assertNull("Cold ViewerService must not trigger lazy ViewerHost initialization", app.hostOrNull)
            assertEquals(0, app.j2kInstallCalls.get())

            val warmHost = app.host
            assertSame(warmHost, (service.onBind(null) as ViewerService.LocalBinder).resolveViewerHost())
            assertEquals(warmHost.effectiveConnectionState(), service.resolveHostEffectiveConnectionState())
            assertEquals(1, app.j2kInstallCalls.get())
        } finally {
            val _ = controller.destroy()
        }
    }
}
