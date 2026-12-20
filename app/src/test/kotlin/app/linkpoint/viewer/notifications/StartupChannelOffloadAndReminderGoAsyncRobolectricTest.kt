package app.linkpoint.viewer.notifications

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.viewer.AndroidBackgroundNotificationPoster
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.BackgroundNotificationChannelConfig
import app.linkpoint.viewer.BackgroundNotificationManager
import app.linkpoint.viewer.BackgroundNotificationPoster
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.UnreadConversationSnapshot
import app.linkpoint.viewer.UnreadSummarySnapshot
import app.linkpoint.viewer.calendar.EventReminderDeliveryResult
import app.linkpoint.viewer.calendar.EventReminderNotification
import app.linkpoint.viewer.calendar.EventReminderScheduler
import app.linkpoint.viewer.calendar.EventReminderStore
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class StartupChannelOffloadAndReminderGoAsyncRobolectricTest {

    private lateinit var app: TestLinkpointApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        EventReminderStore.clearAllForTesting(app)
    }

    @After
    fun tearDown() {
        EventReminderStore.clearAllForTesting(app)
    }

    private class ThreadRecordingPoster(
        private val onEnsure: () -> Unit = {},
    ) : BackgroundNotificationPoster {
        val calls = AtomicInteger(0)
        val callerThreads = CopyOnWriteArrayList<Thread>()

        override fun ensureChannelsRegistered() {
            val _ = calls.incrementAndGet()
            val _ = callerThreads.add(Thread.currentThread())
            onEnsure()
        }

        override fun postConversation(snapshot: UnreadConversationSnapshot, onlyAlertOnce: Boolean) = Unit

        override fun postSummary(snapshot: UnreadSummarySnapshot) = Unit

        override fun cancel(notificationId: Int) = Unit
    }

    @Test
    fun backgroundNotificationManagerStartDispatchesChannelRegistrationOffCallerThread() {
        val mainThread = Thread.currentThread()
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-bg-notif-io")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val startedGate = CountDownLatch(1)
        val releaseGate = CountDownLatch(1)
        val poster = ThreadRecordingPoster(
            onEnsure = {
                startedGate.countDown()
                val _ = releaseGate.await(5, TimeUnit.SECONDS)
            },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ViewerSession(UrlConnectionHttp(), scope)
            val manager = BackgroundNotificationManager(
                session = session,
                scope = scope,
                appInForeground = MutableStateFlow(true),
                notifyPrivateIm = MutableStateFlow(true),
                notifyGroupChat = MutableStateFlow(true),
                notifyLocalChat = MutableStateFlow(false),
                notifyWorldAlerts = MutableStateFlow(true),
                poster = poster,
                ioDispatcher = ioDispatcher,
            )

            // start() must return immediately on the caller thread while IO registration is blocked.
            manager.start()
            assertTrue("Expected IO channel registration to begin", startedGate.await(5, TimeUnit.SECONDS))
            assertEquals(1, poster.calls.get())
            assertNotEquals(
                "ensureChannelsRegistered() must not run on the caller/Main thread",
                mainThread,
                poster.callerThreads.single(),
            )
            assertTrue(
                "Expected IO thread name prefix, got ${poster.callerThreads.single().name}",
                poster.callerThreads.single().name.startsWith("test-bg-notif-io"),
            )

            releaseGate.countDown()
            runBlocking { manager.awaitInitialChannelRegistration() }
        } finally {
            releaseGate.countDown()
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun backgroundNotificationManagerStartIsDeterministicWithUnconfinedDispatcher() {
        val poster = ThreadRecordingPoster()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ViewerSession(UrlConnectionHttp(), scope)
            val manager = BackgroundNotificationManager(
                session = session,
                scope = scope,
                appInForeground = MutableStateFlow(true),
                notifyPrivateIm = MutableStateFlow(true),
                notifyGroupChat = MutableStateFlow(true),
                notifyLocalChat = MutableStateFlow(false),
                notifyWorldAlerts = MutableStateFlow(true),
                poster = poster,
                ioDispatcher = Dispatchers.Unconfined,
            )

            manager.start()
            assertEquals(1, poster.calls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun androidPosterSerializesConcurrentEnsureChannelsRegisteredAndRotateChannel() {
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val inEnsure = CountDownLatch(1)
        val allowEnsureFinish = CountDownLatch(1)
        val activeSections = AtomicInteger(0)
        val maxConcurrentSections = AtomicInteger(0)
        val ensureEnteredFirst = AtomicBoolean(false)

        val poster = AndroidBackgroundNotificationPoster(
            context = app,
            channelConfigProvider = { channel ->
                val current = activeSections.incrementAndGet()
                val _ = maxConcurrentSections.accumulateAndGet(current, ::maxOf)
                try {
                    if (channel == BackgroundNotificationChannel.PRIVATE_IM && ensureEnteredFirst.compareAndSet(false, true)) {
                        inEnsure.countDown()
                        val _ = allowEnsureFinish.await(5, TimeUnit.SECONDS)
                    }
                    BackgroundNotificationChannelConfig(revision = 1)
                } finally {
                    val _ = activeSections.decrementAndGet()
                }
            },
        )

        val ensureThread = Thread({ poster.ensureChannelsRegistered() }, "test-ensure-thread")
        val rotateStarted = CountDownLatch(1)
        val rotateFinished = CountDownLatch(1)
        val rotateThread = Thread(
            {
                rotateStarted.countDown()
                poster.rotateChannel(
                    channel = BackgroundNotificationChannel.PRIVATE_IM,
                    previousRevision = 1,
                    newRevision = 2,
                    toneUri = null,
                )
                rotateFinished.countDown()
            },
            "test-rotate-thread",
        )

        ensureThread.start()
        assertTrue("ensureChannelsRegistered should enter critical section", inEnsure.await(5, TimeUnit.SECONDS))

        rotateThread.start()
        assertTrue("rotate thread should start", rotateStarted.await(5, TimeUnit.SECONDS))
        // While ensureChannelsRegistered holds channelLock, rotateChannel must remain blocked.
        assertFalse(
            "rotateChannel must wait for ensureChannelsRegistered to release channelLock",
            rotateFinished.await(150, TimeUnit.MILLISECONDS),
        )

        allowEnsureFinish.countDown()
        ensureThread.join(5_000L)
        rotateThread.join(5_000L)

        assertTrue("rotateChannel must finish after ensureChannelsRegistered completes", rotateFinished.await(5, TimeUnit.SECONDS))
        assertEquals(
            "Critical sections must never overlap",
            1,
            maxConcurrentSections.get(),
        )
        assertNotNull(nm.getNotificationChannel("private_im_v2"))
        for (channel in BackgroundNotificationChannel.entries) {
            val expectedRevision = if (channel == BackgroundNotificationChannel.PRIVATE_IM) 2 else 1
            assertNotNull(
                "Expected ${channel.versionedChannelId(expectedRevision)} to be registered",
                nm.getNotificationChannel(channel.versionedChannelId(expectedRevision)),
            )
        }
    }

    @Test
    fun viewerHostInitAndPermissionGrantRegisterAllNineChannelsOffMainThread() {
        val host = app.host
        runBlocking {
            host.backgroundNotifications.awaitInitialChannelRegistration()
        }

        val nm = app.getSystemService(NotificationManager::class.java)!!
        for (channel in BackgroundNotificationChannel.entries) {
            assertNotNull(
                "Startup IO registration must create ${channel.versionedChannelId(1)}",
                nm.getNotificationChannel(channel.versionedChannelId(1)),
            )
        }

        // Now verify onNotificationPermissionResult(true) dispatches off Main onto toneRotationDispatcher
        // without blocking Main, and registers channels on the IO dispatcher thread.
        val executionThread = AtomicReference<Thread?>(null)
        val workGate = CountDownLatch(1)
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-permission-grant-io")
        }
        val gatedDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            private val delegate = ioExecutor.asCoroutineDispatcher()
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                delegate.dispatch(context) {
                    val _ = workGate.await(5, TimeUnit.SECONDS)
                    executionThread.set(Thread.currentThread())
                    block.run()
                }
            }
        }
        val originalDispatcher = host.toneRotationDispatcher
        try {
            host.toneRotationDispatcher = gatedDispatcher
            val initialVersion = host.notificationPermissionVersion.value

            // Must return immediately on Main even though gatedDispatcher is paused.
            host.onNotificationPermissionResult(granted = true)
            assertEquals(initialVersion + 1, host.notificationPermissionVersion.value)
            assertTrue(host.hasRequestedNotificationPermission())
            assertEquals(
                "Channel registration must not have run synchronously on Main",
                null,
                executionThread.get(),
            )

            workGate.countDown()
            runBlocking { host.awaitPendingToneRotations() }
            assertTrue(
                "Expected IO thread name prefix, got ${executionThread.get()?.name}",
                executionThread.get()?.name?.startsWith("test-permission-grant-io") == true,
            )
            assertNotEquals(Looper.getMainLooper().thread, executionThread.get())
        } finally {
            workGate.countDown()
            host.toneRotationDispatcher = originalDispatcher
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun eventReminderReceiverUsesGoAsyncAndRunsFireAndSnoozeOffMainThread() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nowMs = System.currentTimeMillis()
        val reminder = ScheduledEventReminder(
            id = "go_async_fire_1",
            title = "Harbor Jazz Live",
            regionName = "Harbor Bay",
            localX = 128,
            localY = 128,
            localZ = 25,
            slurl = "secondlife://Harbor%20Bay/128/128/25",
            startTimeUtcMs = nowMs + 15L * 60_000L,
            endTimeUtcMs = nowMs + 75L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs - 1_000L,
        )
        val _ = EventReminderStore.upsert(app, reminder)

        val workerThread = AtomicReference<Thread?>(null)
        val workerStarted = CountDownLatch(1)
        val allowWorkerFinish = CountDownLatch(1)
        val goAsyncCalled = AtomicBoolean(false)
        val fireFinished = AtomicBoolean(false)
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-reminder-io")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()

        try {
            val receiver = EventReminderReceiver(
                ioDispatcher = ioDispatcher,
                timeoutMs = EventReminderReceiver.DEFAULT_TIMEOUT_MS,
                beginAsync = { r ->
                    goAsyncCalled.set(true)
                    val pending = r.goAsync()
                    val finish: () -> Unit = {
                        pending?.finish()
                        fireFinished.set(true)
                    }
                    finish
                },
                workHandler = { ctx, intent, action, reminderId ->
                    workerThread.set(Thread.currentThread())
                    workerStarted.countDown()
                    val _ = allowWorkerFinish.await(5, TimeUnit.SECONDS)
                    EventReminderReceiver.handleReminderWork(ctx, intent, action, reminderId)
                },
            )
            val fireIntent = Intent(app, EventReminderReceiver::class.java).apply {
                action = EventReminderReceiver.ACTION_FIRE_REMINDER
                putExtra(EventReminderReceiver.EXTRA_REMINDER_ID, reminder.id)
            }

            // onReceive must return immediately on Main after calling goAsync() while IO is blocked.
            receiver.onReceive(app, fireIntent)
            assertTrue("EventReminderReceiver must call goAsync()", goAsyncCalled.get())
            assertTrue("IO coroutine should have started", workerStarted.await(5, TimeUnit.SECONDS))
            assertTrue(
                "Expected IO thread name prefix, got ${workerThread.get()?.name}",
                workerThread.get()?.name?.startsWith("test-reminder-io") == true,
            )
            assertNotEquals(Looper.getMainLooper().thread, workerThread.get())
            assertFalse("pendingResult.finish() must not run before IO work completes", fireFinished.get())

            allowWorkerFinish.countDown()
            runBlocking { EventReminderReceiver.awaitPendingWorkForTesting() }

            assertTrue("pendingResult.finish() must be called after IO work completes", fireFinished.get())
            val nm = app.getSystemService(NotificationManager::class.java)!!
            assertEquals(1, shadowOf(nm).allNotifications.size)
            assertTrue(
                "Reminder should be marked delivered",
                (EventReminderStore.findById(app, reminder.id)?.deliveredAtUtcMs ?: 0L) > 0L,
            )

            // Now test ACTION_SNOOZE_REMINDER on IO thread as well.
            val snoozeThread = AtomicReference<Thread?>(null)
            val snoozeFinished = AtomicBoolean(false)
            val snoozeReceiver = EventReminderReceiver(
                ioDispatcher = ioDispatcher,
                timeoutMs = EventReminderReceiver.DEFAULT_TIMEOUT_MS,
                beginAsync = { r ->
                    val pending = r.goAsync()
                    val finish: () -> Unit = {
                        pending?.finish()
                        snoozeFinished.set(true)
                    }
                    finish
                },
                workHandler = { ctx, intent, action, reminderId ->
                    snoozeThread.set(Thread.currentThread())
                    EventReminderReceiver.handleReminderWork(ctx, intent, action, reminderId)
                },
            )
            val snoozeIntent = Intent(app, EventReminderReceiver::class.java).apply {
                action = EventReminderReceiver.ACTION_SNOOZE_REMINDER
                putExtra(EventReminderReceiver.EXTRA_REMINDER_ID, reminder.id)
            }

            snoozeReceiver.onReceive(app, snoozeIntent)
            runBlocking { EventReminderReceiver.awaitPendingWorkForTesting() }

            assertTrue(
                "Expected IO thread name prefix, got ${snoozeThread.get()?.name}",
                snoozeThread.get()?.name?.startsWith("test-reminder-io") == true,
            )
            assertTrue(snoozeFinished.get())
            val alarmManager = app.getSystemService(AlarmManager::class.java)!!
            assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)
        } finally {
            allowWorkerFinish.countDown()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun eventReminderReceiverAlwaysCallsFinishOnExceptionAndTimeout() {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-reminder-error-io")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            // 1. Exception case
            val errorFinished = AtomicBoolean(false)
            val throwingReceiver = EventReminderReceiver(
                ioDispatcher = ioDispatcher,
                timeoutMs = EventReminderReceiver.DEFAULT_TIMEOUT_MS,
                beginAsync = { r ->
                    val pending = r.goAsync()
                    val finish: () -> Unit = {
                        pending?.finish()
                        errorFinished.set(true)
                    }
                    finish
                },
                workHandler = { _, _, _, _ ->
                    throw IllegalStateException("Simulated disk I/O failure")
                },
            )
            val intent = Intent(app, EventReminderReceiver::class.java).apply {
                action = EventReminderReceiver.ACTION_FIRE_REMINDER
                putExtra(EventReminderReceiver.EXTRA_REMINDER_ID, "err_1")
            }

            throwingReceiver.onReceive(app, intent)
            runBlocking { EventReminderReceiver.awaitPendingWorkForTesting() }
            assertTrue("pendingResult.finish() must be called even when work throws", errorFinished.get())

            // 2. Bounded timeout case
            val timeoutFinished = AtomicBoolean(false)
            val slowReceiver = EventReminderReceiver(
                ioDispatcher = ioDispatcher,
                timeoutMs = 50L,
                beginAsync = { r ->
                    val pending = r.goAsync()
                    val finish: () -> Unit = {
                        pending?.finish()
                        timeoutFinished.set(true)
                    }
                    finish
                },
                workHandler = { _, _, _, _ ->
                    delay(5_000L)
                },
            )

            slowReceiver.onReceive(app, intent)
            runBlocking { EventReminderReceiver.awaitPendingWorkForTesting() }
            assertTrue("pendingResult.finish() must be called when coroutine times out", timeoutFinished.get())
        } finally {
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun eventReminderDeliverOnIoCreatesChannelOffMainAndForegroundChimeIsSafe() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nowMs = System.currentTimeMillis()
        val reminder = ScheduledEventReminder(
            id = "io_foreground_chime_1",
            title = "Art Gallery Opening",
            regionName = "Gallery Isle",
            localX = 64,
            localY = 64,
            localZ = 25,
            slurl = "secondlife://Gallery%20Isle/64/64/25",
            startTimeUtcMs = nowMs + 15L * 60_000L,
            endTimeUtcMs = nowMs + 75L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs,
        )
        val chimeCalled = AtomicBoolean(false)
        val deliverThread = AtomicReference<Thread?>(null)
        val result = runBlocking(Dispatchers.IO) {
            deliverThread.set(Thread.currentThread())
            EventReminderNotification.deliver(
                context = app,
                reminder = reminder,
                isEnabled = true,
                isBusy = false,
                isInForeground = true,
                playForegroundChime = {
                    app.host.playEventReminderForegroundChime()
                    chimeCalled.set(true)
                },
            )
        }

        assertEquals(EventReminderDeliveryResult.FOREGROUND_CHIME, result)
        assertTrue(chimeCalled.get())
        assertNotEquals(Looper.getMainLooper().thread, deliverThread.get())
        val nm = app.getSystemService(NotificationManager::class.java)!!
        assertNotNull(nm.getNotificationChannel(BackgroundNotificationChannel.EVENT_REMINDERS.versionedChannelId(1)))
    }

    @Test
    fun eventReminderBootReceiverUsesGoAsyncReschedulesOffMainAndIgnoresOtherActions() {
        val nowMs = System.currentTimeMillis()
        val expired = ScheduledEventReminder(
            id = "boot_go_async_expired",
            title = "Past Gala",
            regionName = "Old Harbor",
            localX = 128,
            localY = 128,
            localZ = 25,
            slurl = "secondlife://Old%20Harbor/128/128/25",
            startTimeUtcMs = nowMs - 3L * 60L * 60_000L,
            endTimeUtcMs = nowMs - 2L * 60L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs - 3L * 60L * 60_000L - 15L * 60_000L,
        )
        val future = ScheduledEventReminder(
            id = "boot_go_async_future",
            title = "Sunrise Concert",
            regionName = "Harbor Bay",
            localX = 128,
            localY = 128,
            localZ = 25,
            slurl = "secondlife://Harbor%20Bay/128/128/25",
            startTimeUtcMs = nowMs + 4L * 60L * 60_000L,
            endTimeUtcMs = nowMs + 5L * 60L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs + 3L * 60L * 60_000L + 45L * 60_000L,
        )
        val _ = EventReminderStore.upsert(app, expired)
        val _ = EventReminderStore.upsert(app, future)

        val workerThread = AtomicReference<Thread?>(null)
        val workerStarted = CountDownLatch(1)
        val allowWorkerFinish = CountDownLatch(1)
        val goAsyncCalled = AtomicBoolean(false)
        val bootFinished = AtomicBoolean(false)
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-boot-reminder-io")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()

        try {
            val receiver = EventReminderBootReceiver(
                ioDispatcher = ioDispatcher,
                timeoutMs = EventReminderBootReceiver.DEFAULT_TIMEOUT_MS,
                beginAsync = { r ->
                    goAsyncCalled.set(true)
                    val pending = r.goAsync()
                    val finish: () -> Unit = {
                        pending?.finish()
                        bootFinished.set(true)
                    }
                    finish
                },
                workHandler = { ctx ->
                    workerThread.set(Thread.currentThread())
                    workerStarted.countDown()
                    val _ = allowWorkerFinish.await(5, TimeUnit.SECONDS)
                    EventReminderBootReceiver.handleBootWork(ctx)
                },
            )

            // Ignored and null actions must return immediately without calling goAsync() or launching work.
            receiver.onReceive(app, null)
            receiver.onReceive(app, Intent(Intent.ACTION_AIRPLANE_MODE_CHANGED))
            assertFalse("Ignored actions must not call goAsync()", goAsyncCalled.get())
            assertEquals(0L, workerStarted.count.let { 1L - it })

            // onReceive must return immediately on Main after calling goAsync() while IO is blocked.
            receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
            assertTrue("EventReminderBootReceiver must call goAsync()", goAsyncCalled.get())
            assertTrue("IO coroutine should have started", workerStarted.await(5, TimeUnit.SECONDS))
            assertTrue(
                "Expected IO thread name prefix, got ${workerThread.get()?.name}",
                workerThread.get()?.name?.startsWith("test-boot-reminder-io") == true,
            )
            assertNotEquals(Looper.getMainLooper().thread, workerThread.get())
            assertFalse("pendingResult.finish() must not run before IO work completes", bootFinished.get())

            allowWorkerFinish.countDown()
            runBlocking { EventReminderBootReceiver.awaitPendingWorkForTesting() }

            assertTrue("pendingResult.finish() must be called after IO work completes", bootFinished.get())
            assertEquals(listOf("boot_go_async_future"), EventReminderStore.loadAll(app).map { it.id })
            val alarmManager = app.getSystemService(AlarmManager::class.java)!!
            assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)
        } finally {
            allowWorkerFinish.countDown()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun eventReminderBootReceiverAlwaysCallsFinishOnExceptionAndTimeout() {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-boot-reminder-error-io")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            // 1. Exception case
            val errorFinished = AtomicBoolean(false)
            val throwingReceiver = EventReminderBootReceiver(
                ioDispatcher = ioDispatcher,
                timeoutMs = EventReminderBootReceiver.DEFAULT_TIMEOUT_MS,
                beginAsync = { r ->
                    val pending = r.goAsync()
                    val finish: () -> Unit = {
                        pending?.finish()
                        errorFinished.set(true)
                    }
                    finish
                },
                workHandler = { _ ->
                    throw IllegalStateException("Simulated boot disk I/O failure")
                },
            )

            throwingReceiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
            runBlocking { EventReminderBootReceiver.awaitPendingWorkForTesting() }
            assertTrue("pendingResult.finish() must be called even when boot work throws", errorFinished.get())

            // 2. Bounded timeout case
            val timeoutFinished = AtomicBoolean(false)
            val slowReceiver = EventReminderBootReceiver(
                ioDispatcher = ioDispatcher,
                timeoutMs = 50L,
                beginAsync = { r ->
                    val pending = r.goAsync()
                    val finish: () -> Unit = {
                        pending?.finish()
                        timeoutFinished.set(true)
                    }
                    finish
                },
                workHandler = { _ ->
                    delay(5_000L)
                },
            )

            slowReceiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            runBlocking { EventReminderBootReceiver.awaitPendingWorkForTesting() }
            assertTrue("pendingResult.finish() must be called when boot coroutine times out", timeoutFinished.get())
        } finally {
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }
}
