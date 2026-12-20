package app.linkpoint.viewer

import android.app.Notification
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ConnectionState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Behavioral unit and Robolectric host lifecycle tests for Android 15+ foreground service
 * timeout coordination between [ViewerService] and [ViewerHost]:
 * - Partial microphone/media timeouts tear down matching subsystems without stopping the service.
 * - Full service timeout marks timeout state, stops voice & media, and suppresses background
 *   `startForegroundService` calls during region-change and auto-reconnect syncs.
 * - Foreground return clears timeout guards and restarts [ViewerService] when a session is active.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ForegroundServiceTimeoutCoordinationTest {

    @Before
    fun setUp() {
        ViewerService.isRunning = false
        ViewerService.activeInstance = null
    }

    @After
    fun tearDown() {
        ViewerService.isRunning = false
        ViewerService.activeInstance = null
    }

    @Test
    fun resolveForegroundServiceTimeoutActionsMapsPartialAndFullTimeouts() {
        val micOnly = resolveForegroundServiceTimeoutActions(
            timedOutFgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            serviceStopped = false,
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
        )
        assertEquals(
            ForegroundServiceTimeoutActions(stopVoice = true, stopMedia = false, markServiceTimedOut = false),
            micOnly,
        )

        val mediaOnly = resolveForegroundServiceTimeoutActions(
            timedOutFgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            serviceStopped = false,
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
        )
        assertEquals(
            ForegroundServiceTimeoutActions(stopVoice = false, stopMedia = true, markServiceTimedOut = false),
            mediaOnly,
        )

        val combinedPartial = resolveForegroundServiceTimeoutActions(
            timedOutFgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            serviceStopped = false,
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
        )
        assertEquals(
            ForegroundServiceTimeoutActions(stopVoice = true, stopMedia = true, markServiceTimedOut = false),
            combinedPartial,
        )

        val fullStopZeroMask = resolveForegroundServiceTimeoutActions(
            timedOutFgsTypes = 0,
            serviceStopped = true,
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
        )
        assertEquals(
            ForegroundServiceTimeoutActions(stopVoice = true, stopMedia = true, markServiceTimedOut = true),
            fullStopZeroMask,
        )

        val fullStopBase = resolveForegroundServiceTimeoutActions(
            timedOutFgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            serviceStopped = true,
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
        )
        assertEquals(
            ForegroundServiceTimeoutActions(stopVoice = true, stopMedia = true, markServiceTimedOut = true),
            fullStopBase,
        )
    }

    @Test
    fun shouldStartForegroundServiceInSyncBlocksBackgroundStartsAndAllowsForegroundStarts() {
        assertFalse(
            "Background sync after timeout must never call startForegroundService",
            shouldStartForegroundServiceInSync(serviceRunning = false, foregroundEligible = false),
        )
        assertFalse(
            "Running service uses in-place updateNotification instead of startForegroundService",
            shouldStartForegroundServiceInSync(serviceRunning = true, foregroundEligible = true),
        )
        assertFalse(
            "Running service while backgrounded uses in-place updateNotification",
            shouldStartForegroundServiceInSync(serviceRunning = true, foregroundEligible = false),
        )
        assertTrue(
            "Foreground return with stopped service may restart ViewerService",
            shouldStartForegroundServiceInSync(serviceRunning = false, foregroundEligible = true),
        )
    }

    @Test
    fun backgroundRegionAndAutoReconnectSyncsDoNotStartServiceAfterTimeoutAndForegroundReturnRestartsIt() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val sessionStateField = host.session.javaClass.getDeclaredField("_state")
        sessionStateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val sessionState = sessionStateField.get(host.session) as MutableStateFlow<ConnectionState>
        var activityStarted = false
        try {
            // Simulate an active CONNECTED session while the app is backgrounded.
            sessionState.value = ConnectionState.CONNECTED

            // Drain any service intents emitted during initialization.
            val shadowApp = shadowOf(app)
            while (shadowApp.nextStartedService != null) {
                // drain
            }

            // Post a media notification so we can verify full timeout cancels MEDIA_NOTIFICATION_ID.
            val nm = app.getSystemService(NotificationManager::class.java)
            nm.notify(ViewerService.MEDIA_NOTIFICATION_ID, Notification())
            assertTrue(
                "Precondition: media notification should be posted",
                shadowOf(nm).allNotifications.isNotEmpty(),
            )

            // App is backgrounded and ViewerService stops due to an OS timeout.
            assertFalse("Host starts backgrounded before any Activity starts", host.appInForeground.value)
            ViewerService.isRunning = false
            host.onForegroundServiceTimeout(
                timedOutFgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
                serviceStopped = true,
            )
            shadowOf(app.mainLooper).idle()

            assertTrue("Full service timeout must mark foregroundServiceTimedOut", host.foregroundServiceTimedOut)
            assertEquals(
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
                host.timedOutForegroundServiceTypes,
            )
            assertNull(
                "Full timeout must cancel MEDIA_NOTIFICATION_ID",
                shadowOf(nm).getNotification(ViewerService.MEDIA_NOTIFICATION_ID),
            )

            // Region-change and auto-reconnect syncs while backgrounded must make ZERO startForegroundService calls.
            host.syncForegroundService()
            host.syncForegroundService(statusOverride = "Reconnecting (1/10)…", autoReconnectActive = true)
            host.syncForegroundService(statusOverride = "Waiting for network…", autoReconnectActive = true)
            shadowOf(app.mainLooper).idle()
            assertNull(
                "Background region-change and auto-reconnect syncs must not call startForegroundService after timeout",
                shadowApp.nextStartedService,
            )

            // Returning to foreground clears timeout guards and restarts ViewerService cleanly.
            host.onActivityStarted()
            activityStarted = true
            shadowOf(app.mainLooper).idle()

            assertFalse("Foreground return must clear foregroundServiceTimedOut", host.foregroundServiceTimedOut)
            assertEquals(0, host.timedOutForegroundServiceTypes)
            val restartedIntent = shadowApp.nextStartedService
            assertNotNull(
                "Foreground return with active session must restart ViewerService",
                restartedIntent,
            )
            assertEquals(
                ViewerService::class.java.name,
                restartedIntent.component?.className,
            )
            assertTrue(
                "Restarted ViewerService intent must carry EXTRA_FOREGROUND_ELIGIBLE = true",
                restartedIntent.getBooleanExtra(ViewerService.EXTRA_FOREGROUND_ELIGIBLE, false),
            )
        } finally {
            if (activityStarted) {
                host.onActivityStopped()
            }
            sessionState.value = ConnectionState.DISCONNECTED
            host.clearForegroundServiceTimeoutState()
            shadowOf(app.mainLooper).idle()
        }
    }

    @Test
    fun partialMediaTimeoutCancelsMediaNotificationWithoutMarkingFullServiceTimedOut() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        try {
            val nm = app.getSystemService(NotificationManager::class.java)
            nm.notify(ViewerService.MEDIA_NOTIFICATION_ID, Notification())

            host.onForegroundServiceTimeout(
                timedOutFgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                serviceStopped = false,
            )
            shadowOf(app.mainLooper).idle()

            assertFalse(
                "Partial media timeout must not mark full service as timed out",
                host.foregroundServiceTimedOut,
            )
            assertEquals(
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                host.timedOutForegroundServiceTypes,
            )
            assertNull(
                "Partial media timeout must cancel MEDIA_NOTIFICATION_ID",
                shadowOf(nm).getNotification(ViewerService.MEDIA_NOTIFICATION_ID),
            )

            host.clearForegroundServiceTimeoutState()
            assertEquals(0, host.timedOutForegroundServiceTypes)
        } finally {
            host.clearForegroundServiceTimeoutState()
            shadowOf(app.mainLooper).idle()
        }
    }
}
