package app.linkpoint.viewer

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.viewer.audio.ParcelAudioState
import app.linkpoint.viewer.audio.StreamStatus
import app.linkpoint.viewer.data.Prefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Unit tests for [ViewerService] foreground service migration to `remoteMessaging`,
 * `START_NOT_STICKY` null/empty intent handling, non-destructive `onTimeout`,
 * safe `microphone` promotion guards, in-place notification updates, and
 * [ViewerHost] reconnect service retention.
 */
class ViewerServiceLifecycleTest {

    private class FakeIntent(
        private val fakeAction: String? = null,
        private val booleans: Map<String, Boolean> = emptyMap(),
        private val strings: Map<String, String?> = emptyMap(),
    ) : Intent() {
        override fun getAction(): String? = fakeAction

        override fun getBooleanExtra(name: String?, defaultValue: Boolean): Boolean = booleans[name] ?: defaultValue

        override fun getStringExtra(name: String?): String? = strings[name]
    }

    private class FakeViewerService(
        var fakeSdkInt: Int = Build.VERSION_CODES.VANILLA_ICE_CREAM,
        var fakeHasMicPerm: Boolean = true,
        var fakeHasLiveHost: Boolean = false,
        var fakeHostEffectiveState: ConnectionState? = null,
    ) : ViewerService() {
        val events = mutableListOf<String>()
        val startedForegroundTypes = mutableListOf<Int>()
        val stopForegroundFlags = mutableListOf<Int>()
        val inPlaceNotifications = mutableListOf<String>()
        val builtNotificationTexts = mutableListOf<String>()
        val stopSelfStartIds = mutableListOf<Int>()
        val loggedWarnings = mutableListOf<String>()
        var syncWifiLockCount = 0
        var hostLogoutCount = 0
        var onHostLogout: (() -> Unit)? = null
        val hostTimeoutCallbacks = mutableListOf<Pair<Int, Boolean>>()
        var onHostTimeout: ((Int, Boolean) -> Unit)? = null
        var releaseLocksCount = 0
        var releaseMediaSessionCount = 0
        var cancelMediaNotificationCount = 0
        var mediaPlayPauseCount = 0
        var mediaStopCount = 0
        var spokenReadoutSkipCount = 0
        var spokenReadoutToggleMuteCount = 0
        var fakeSpokenReadoutMuted = false
        var offlinePresenceCount = 0
        var scheduledFallbackDelayMs: Long? = null
        var scheduledFallbackAction: Runnable? = null
        var cancelFallbackCount = 0
        var startForegroundThrower: ((Int) -> Throwable?)? = null

        override fun currentSdkInt(): Int = fakeSdkInt

        override fun hasRecordAudioPermission(): Boolean = fakeHasMicPerm

        override fun buildNotification(
            context: Context,
            statusText: String,
            voiceActive: Boolean,
            mediaActive: Boolean,
            nowPlaying: String?,
        ): Notification {
            val formatted = formatNotificationContentText(statusText, voiceActive, mediaActive, nowPlaying)
            builtNotificationTexts += formatted
            return Notification()
        }

        override fun startForegroundCompat(notification: Notification, fgsType: Int) {
            val err = startForegroundThrower?.invoke(fgsType)
            if (err != null) throw err
            startedForegroundTypes += fgsType
            events += "startForeground:$fgsType"
        }

        override fun stopForegroundCompat(flags: Int) {
            stopForegroundFlags += flags
            events += "stopForeground:$flags"
        }

        override fun postNotificationInPlace(notification: Notification) {
            inPlaceNotifications += builtNotificationTexts.lastOrNull().orEmpty()
            events += "notifyInPlace"
        }

        override fun requestStopSelf(startId: Int) {
            stopSelfStartIds += startId
            events += "stopSelf:$startId"
        }

        override fun hasLiveHost(): Boolean = fakeHasLiveHost

        override fun invokeHostLogout() {
            hostLogoutCount++
            events += "hostLogout"
            onHostLogout?.invoke()
        }

        override fun invokeHostForegroundServiceTimeout(
            timedOutFgsTypes: Int,
            serviceStopped: Boolean,
        ) {
            hostTimeoutCallbacks += timedOutFgsTypes to serviceStopped
            events += "hostTimeout:$timedOutFgsTypes:$serviceStopped"
            onHostTimeout?.invoke(timedOutFgsTypes, serviceStopped)
        }

        override fun releaseLocks() {
            releaseLocksCount++
            events += "releaseLocks"
        }

        override fun releaseMediaSession() {
            releaseMediaSessionCount++
            events += "releaseMediaSession"
        }

        override fun cancelMediaNotification() {
            cancelMediaNotificationCount++
            events += "cancelMediaNotification"
        }

        override fun invokeMediaPlayPause() {
            mediaPlayPauseCount++
            events += "mediaPlayPause"
        }

        override fun invokeMediaStop() {
            mediaStopCount++
            events += "mediaStop"
        }

        override fun invokeSpokenReadoutSkip() {
            spokenReadoutSkipCount++
            events += "spokenReadoutSkip"
        }

        override fun invokeSpokenReadoutToggleMute(): Boolean {
            spokenReadoutToggleMuteCount++
            fakeSpokenReadoutMuted = !fakeSpokenReadoutMuted
            events += "spokenReadoutToggleMute:$fakeSpokenReadoutMuted"
            return fakeSpokenReadoutMuted
        }

        override fun publishOfflinePresence() {
            offlinePresenceCount++
            events += "publishOffline"
        }

        override fun scheduleDisconnectFallback(delayMs: Long, action: Runnable) {
            scheduledFallbackDelayMs = delayMs
            scheduledFallbackAction = action
            events += "scheduleFallback:$delayMs"
        }

        override fun cancelDisconnectFallback() {
            cancelFallbackCount++
            scheduledFallbackAction = null
            events += "cancelFallback"
        }

        override fun logWarning(message: String, error: Throwable?) {
            loggedWarnings += message
        }

        override fun syncWifiLock() {
            syncWifiLockCount++
        }

        override fun resolveHostEffectiveConnectionState(): ConnectionState? = fakeHostEffectiveState
    }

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
    fun `AndroidManifest declares remoteMessaging permission and ViewerService type without dataSync`() {
        val manifestFile = resolveAppFile("src/main/AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must exist", manifestFile.exists())

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)

        val permissions = mutableSetOf<String>()
        val permNodes = doc.getElementsByTagName("uses-permission")
        for (i in 0 until permNodes.length) {
            val name = permNodes.item(i).attributes?.getNamedItem("android:name")?.nodeValue
            if (name != null) permissions += name
        }
        assertTrue(
            "Manifest must declare FOREGROUND_SERVICE_REMOTE_MESSAGING",
            "android.permission.FOREGROUND_SERVICE_REMOTE_MESSAGING" in permissions,
        )
        assertTrue(
            "Manifest must keep FOREGROUND_SERVICE_MICROPHONE",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE" in permissions,
        )
        assertTrue(
            "Manifest must keep FOREGROUND_SERVICE_MEDIA_PLAYBACK",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" in permissions,
        )

        val serviceTypes = mutableMapOf<String, String>()
        val services = doc.getElementsByTagName("service")
        for (i in 0 until services.length) {
            val attrs = services.item(i).attributes ?: continue
            val name = attrs.getNamedItem("android:name")?.nodeValue ?: continue
            val fgsType = attrs.getNamedItem("android:foregroundServiceType")?.nodeValue ?: ""
            serviceTypes[name] = fgsType
        }

        assertEquals(
            "ViewerService must use remoteMessaging|microphone|mediaPlayback",
            "remoteMessaging|microphone|mediaPlayback",
            serviceTypes[".ViewerService"],
        )
        assertFalse(
            "ViewerService must not declare dataSync",
            serviceTypes[".ViewerService"].orEmpty().contains("dataSync"),
        )
        assertEquals("LocalGridService must remain unchanged", "dataSync", serviceTypes[".LocalGridService"])
        assertEquals("McpBridgeService must remain unchanged", "dataSync", serviceTypes[".McpBridgeService"])
    }

    @Test
    fun `computeForegroundServiceType uses remoteMessaging on API 34+ and 0 base on API 29-33`() {
        assertEquals(
            0,
            ViewerService.computeForegroundServiceType(
                sdkInt = Build.VERSION_CODES.Q,
                voiceActive = false,
                hasMicPerm = true,
                mediaActive = false,
                foregroundEligible = true,
            ),
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            ViewerService.computeForegroundServiceType(
                sdkInt = Build.VERSION_CODES.Q,
                voiceActive = false,
                hasMicPerm = true,
                mediaActive = true,
                foregroundEligible = true,
            ),
        )
        assertEquals(
            0,
            ViewerService.computeForegroundServiceType(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                voiceActive = false,
                hasMicPerm = true,
                mediaActive = false,
                foregroundEligible = true,
            ),
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            ViewerService.computeForegroundServiceType(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                voiceActive = false,
                hasMicPerm = true,
                mediaActive = false,
                foregroundEligible = true,
            ),
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            ViewerService.computeForegroundServiceType(
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                voiceActive = false,
                hasMicPerm = true,
                mediaActive = false,
                foregroundEligible = true,
            ),
        )
    }

    @Test
    fun `microphone and mediaPlayback types are promoted only when foreground-eligible`() {
        // Backgrounded -> neither microphone nor mediaPlayback may be promoted.
        val backgroundType = ViewerService.computeForegroundServiceType(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            voiceActive = true,
            hasMicPerm = true,
            mediaActive = true,
            foregroundEligible = false,
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            backgroundType,
        )
        assertEquals(0, backgroundType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        assertEquals(0, backgroundType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)

        // Missing RECORD_AUDIO permission -> microphone must NOT be included even in foreground.
        val noPermType = ViewerService.computeForegroundServiceType(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            voiceActive = true,
            hasMicPerm = false,
            mediaActive = false,
            foregroundEligible = true,
        )
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING, noPermType)

        // Foreground + voiceActive + RECORD_AUDIO granted -> microphone promoted.
        val foregroundMicType = ViewerService.computeForegroundServiceType(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            voiceActive = true,
            hasMicPerm = true,
            mediaActive = false,
            foregroundEligible = true,
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            foregroundMicType,
        )

        // Foreground + mediaActive -> mediaPlayback promoted.
        val foregroundMediaType = ViewerService.computeForegroundServiceType(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            voiceActive = false,
            hasMicPerm = false,
            mediaActive = true,
            foregroundEligible = true,
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            foregroundMediaType,
        )
    }

    @Test
    fun `onStartCommand returns START_NOT_STICKY and satisfies startForeground before stopping on cold inactive intents`() {
        val service = FakeViewerService()

        val nullResult = service.onStartCommand(null, 0, 7)
        assertEquals(Service.START_NOT_STICKY, nullResult)
        assertEquals(listOf(7), service.stopSelfStartIds)
        assertEquals(
            listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING),
            service.startedForegroundTypes,
        )
        assertEquals(listOf(Service.STOP_FOREGROUND_REMOVE), service.stopForegroundFlags)
        assertTrue(
            "startForeground must precede stopSelf on cold null intent",
            service.events.indexOf("startForeground:${ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING}") <
                service.events.indexOf("stopSelf:7"),
        )
        assertEquals("Null intent must not acquire Wi-Fi lock", 0, service.syncWifiLockCount)
        assertFalse(ViewerService.isRunning)

        service.events.clear()
        val emptyIntentResult = service.onStartCommand(FakeIntent(), 0, 8)
        assertEquals(Service.START_NOT_STICKY, emptyIntentResult)
        assertEquals(listOf(7, 8), service.stopSelfStartIds)
        assertEquals(2, service.startedForegroundTypes.size)
        assertTrue(
            "startForeground must precede stopSelf on cold empty intent",
            service.events.indexOf("startForeground:${ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING}") <
                service.events.indexOf("stopSelf:8"),
        )
        assertEquals("Inactive intent must not acquire Wi-Fi lock", 0, service.syncWifiLockCount)
        assertFalse(ViewerService.isRunning)
    }

    @Test
    fun `cold-start ACTION_DISCONNECT without host and inactive ACTION_TOGGLE_MASTER_MUTE call startForeground before stopSelf`() {
        val disconnectService = FakeViewerService(fakeHasLiveHost = false)
        val disconnectResult = disconnectService.onStartCommand(
            FakeIntent(fakeAction = ViewerService.ACTION_DISCONNECT),
            0,
            41,
        )
        assertEquals(Service.START_NOT_STICKY, disconnectResult)
        assertEquals(listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING), disconnectService.startedForegroundTypes)
        assertEquals(listOf(Service.STOP_FOREGROUND_REMOVE), disconnectService.stopForegroundFlags)
        assertEquals(listOf(41), disconnectService.stopSelfStartIds)
        assertTrue(
            "ACTION_DISCONNECT cold start must call startForeground before stopSelf",
            disconnectService.events.indexOf("startForeground:${ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING}") <
                disconnectService.events.indexOf("stopSelf:41"),
        )
        assertEquals(1, disconnectService.releaseLocksCount)
        assertEquals(1, disconnectService.offlinePresenceCount)
        assertFalse(ViewerService.isRunning)

        val muteService = FakeViewerService()
        val muteResult = muteService.onStartCommand(
            FakeIntent(fakeAction = ViewerService.ACTION_TOGGLE_MASTER_MUTE),
            0,
            42,
        )
        assertEquals(Service.START_NOT_STICKY, muteResult)
        assertEquals(listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING), muteService.startedForegroundTypes)
        assertEquals(listOf(Service.STOP_FOREGROUND_REMOVE), muteService.stopForegroundFlags)
        assertEquals(listOf(42), muteService.stopSelfStartIds)
        assertTrue(
            "Inactive ACTION_TOGGLE_MASTER_MUTE cold start must call startForeground before stopSelf",
            muteService.events.indexOf("startForeground:${ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING}") <
                muteService.events.indexOf("stopSelf:42"),
        )
        assertFalse(ViewerService.isRunning)
    }

    @Test
    fun `onStartCommand starts with remoteMessaging on API 35 and returns START_NOT_STICKY`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val intent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )

        val result = service.onStartCommand(intent, 0, 11)

        assertEquals(Service.START_NOT_STICKY, result)
        assertEquals(listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING), service.startedForegroundTypes)
        assertEquals(1, service.syncWifiLockCount)
        assertTrue(service.stopSelfStartIds.isEmpty())
        assertTrue(ViewerService.isRunning)
        assertEquals(service, ViewerService.activeInstance)
    }

    @Test
    fun `onTimeout logs diagnostics and releases only non-essential types without stopping remoteMessaging`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        val startIntent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_VOICE_ACTIVE to true,
                ViewerService.EXTRA_MEDIA_ACTIVE to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )
        service.onStartCommand(startIntent, 0, 15)
        val expectedInitial = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        assertEquals(expectedInitial, service.currentFgsType)

        service.onTimeout(15, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)

        assertTrue("onTimeout must log diagnostics", service.loggedWarnings.any { it.contains("onTimeout") })
        assertTrue("onTimeout must not stop remoteMessaging session", service.stopSelfStartIds.isEmpty())
        assertFalse("Timed-out microphone flag should be cleared", service.lastVoiceActive)
        assertTrue("Non-timed-out media flag should remain active", service.lastMediaActive)
        assertEquals(
            listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE to false),
            service.hostTimeoutCallbacks,
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            service.timedOutFgsTypes,
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            service.currentFgsType,
        )
        assertTrue(ViewerService.isRunning)

        // Subsequent background sync attempts with voiceActive = true must not overwrite cleared flag or re-promote microphone.
        service.updateVoiceAndMediaInInstance(
            statusText = "Connected",
            voiceActive = true,
            mediaActive = true,
            nowPlaying = "Parcel Stream",
            foregroundEligible = false,
            voiceConnecting = true,
            voiceCallLabel = "Spatial Voice",
        )
        assertFalse("Background updateVoiceAndMediaInInstance must ignore timed-out voiceActive", service.lastVoiceActive)
        assertFalse("Background updateVoiceAndMediaInInstance must ignore timed-out voiceConnecting", service.lastVoiceConnecting)
        assertEquals(null, service.lastVoiceCallLabel)
        assertTrue("Non-timed-out mediaActive must remain active", service.lastMediaActive)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            service.currentFgsType,
        )

        val updated = ViewerService.updateNotification(
            context = service,
            voiceActive = true,
            voiceConnecting = true,
            voiceCallLabel = "Spatial Voice",
            mediaActive = true,
        )
        assertTrue(updated)
        assertFalse("Background updateNotification must not re-enable timed-out voiceActive", service.lastVoiceActive)
        assertFalse("Background updateNotification must not re-enable timed-out voiceConnecting", service.lastVoiceConnecting)
        assertTrue("Non-timed-out mediaActive must stay true", service.lastMediaActive)

        // Returning to foreground clears timed-out types and allows microphone promotion again.
        ViewerService.clearTimedOutTypes()
        assertEquals(0, service.timedOutFgsTypes)
        service.updateVoiceAndMediaInInstance(
            statusText = "Connected",
            voiceActive = true,
            mediaActive = true,
            nowPlaying = "Parcel Stream",
            foregroundEligible = true,
        )
        assertTrue("Foreground return must allow voiceActive to re-enable", service.lastVoiceActive)
        assertEquals(expectedInitial, service.currentFgsType)
    }

    @Test
    fun `onTimeout for mediaPlayback invokes host callback, cancels media notification, releases MediaSession, and blocks background media sync`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        val startIntent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_VOICE_ACTIVE to true,
                ViewerService.EXTRA_MEDIA_ACTIVE to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(
                ViewerService.EXTRA_STATUS to "Connected",
                ViewerService.EXTRA_NOW_PLAYING to "SomaFM Groove Salad",
            ),
        )
        service.onStartCommand(startIntent, 0, 16)
        assertTrue(service.lastMediaActive)
        assertEquals("SomaFM Groove Salad", service.lastNowPlaying)

        service.onTimeout(16, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)

        assertTrue("Media timeout must not stop remoteMessaging session", service.stopSelfStartIds.isEmpty())
        assertFalse("Timed-out media flag must be cleared", service.lastMediaActive)
        assertEquals(null, service.lastNowPlaying)
        assertTrue("Non-timed-out voice flag must remain active", service.lastVoiceActive)
        assertEquals(1, service.cancelMediaNotificationCount)
        assertEquals(1, service.releaseMediaSessionCount)
        assertEquals(
            listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK to false),
            service.hostTimeoutCallbacks,
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            service.currentFgsType,
        )
        assertTrue(ViewerService.isRunning)

        // Subsequent background sync attempts with mediaActive = true must be ignored while backgrounded.
        service.updateVoiceAndMediaInInstance(
            statusText = "Connected",
            voiceActive = true,
            mediaActive = true,
            nowPlaying = "SomaFM Groove Salad",
            foregroundEligible = false,
        )
        assertFalse("Background updateVoiceAndMediaInInstance must ignore timed-out mediaActive", service.lastMediaActive)
        assertEquals(null, service.lastNowPlaying)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            service.currentFgsType,
        )

        val updated = ViewerService.updateNotification(
            context = service,
            mediaActive = true,
            nowPlaying = "SomaFM Groove Salad",
        )
        assertTrue(updated)
        assertFalse("Background updateNotification must ignore timed-out mediaActive", service.lastMediaActive)
        assertEquals(null, service.lastNowPlaying)

        // Returning to foreground with foregroundEligible = true clears timed-out types.
        service.updateVoiceAndMediaInInstance(
            statusText = "Connected",
            voiceActive = true,
            mediaActive = true,
            nowPlaying = "SomaFM Groove Salad",
            foregroundEligible = true,
        )
        assertEquals(0, service.timedOutFgsTypes)
        assertTrue("Foreground return must allow mediaActive to re-enable", service.lastMediaActive)
        assertEquals("SomaFM Groove Salad", service.lastNowPlaying)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            service.currentFgsType,
        )
    }

    @Test
    fun `onTimeout stops service cleanly when baseType times out, fgsType is 0, or re-promotion fails`() {
        // Case 1: baseType (remoteMessaging) times out -> must notify host before stopping foreground and stopSelf.
        val baseTimeoutService = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        baseTimeoutService.onStartCommand(
            FakeIntent(
                booleans = mapOf(
                    ViewerService.EXTRA_ACTIVE_SESSION to true,
                    ViewerService.EXTRA_MEDIA_ACTIVE to true,
                    ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
                ),
                strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
            ),
            0,
            50,
        )
        baseTimeoutService.onTimeout(50, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        assertEquals(
            listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING to true),
            baseTimeoutService.hostTimeoutCallbacks,
        )
        assertEquals(
            "Host full-stop timeout callback must run before stopForeground and stopSelf",
            listOf(
                "hostTimeout:${ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING}:true",
                "stopForeground:${Service.STOP_FOREGROUND_REMOVE}",
                "stopSelf:50",
            ),
            baseTimeoutService.events.takeLast(3),
        )
        assertEquals(listOf(Service.STOP_FOREGROUND_REMOVE), baseTimeoutService.stopForegroundFlags)
        assertEquals(listOf(50), baseTimeoutService.stopSelfStartIds)
        assertEquals(0, baseTimeoutService.currentFgsType)
        assertFalse(ViewerService.isRunning)

        // Case 2: fgsType == 0 (all-types timeout) -> must notify host and stop foreground + stopSelf even if callback throws.
        val zeroTimeoutService = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        zeroTimeoutService.onHostTimeout = { _, _ -> error("Simulated host callback failure") }
        zeroTimeoutService.onStartCommand(
            FakeIntent(
                booleans = mapOf(
                    ViewerService.EXTRA_ACTIVE_SESSION to true,
                    ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
                ),
                strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
            ),
            0,
            51,
        )
        zeroTimeoutService.onTimeout(51, 0)
        assertEquals(listOf(0 to true), zeroTimeoutService.hostTimeoutCallbacks)
        assertEquals(listOf(Service.STOP_FOREGROUND_REMOVE), zeroTimeoutService.stopForegroundFlags)
        assertEquals(listOf(51), zeroTimeoutService.stopSelfStartIds)
        assertFalse(ViewerService.isRunning)

        // Case 3: non-base type times out but applyForegroundNotification returns false -> must notify host once with serviceStopped = true and stop.
        val failedPromotionService = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        failedPromotionService.onStartCommand(
            FakeIntent(
                booleans = mapOf(
                    ViewerService.EXTRA_ACTIVE_SESSION to true,
                    ViewerService.EXTRA_VOICE_ACTIVE to true,
                    ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
                ),
                strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
            ),
            0,
            52,
        )
        failedPromotionService.startForegroundThrower = { IllegalStateException("FGS update denied") }
        failedPromotionService.onTimeout(52, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        assertEquals(
            listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE to true),
            failedPromotionService.hostTimeoutCallbacks,
        )
        assertEquals(listOf(Service.STOP_FOREGROUND_REMOVE), failedPromotionService.stopForegroundFlags)
        assertEquals(listOf(52), failedPromotionService.stopSelfStartIds)
        assertFalse(ViewerService.isRunning)
    }

    @Test
    fun `applyForegroundNotification strips only microphone on SecurityException and preserves mediaPlayback`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        service.startForegroundThrower = { fgsType ->
            if ((fgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0) {
                SecurityException("Starting FGS with type microphone requires eligible state")
            } else {
                null
            }
        }
        val intent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_VOICE_ACTIVE to true,
                ViewerService.EXTRA_MEDIA_ACTIVE to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )

        val result = service.onStartCommand(intent, 0, 22)

        val expectedPreserved = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        assertEquals(Service.START_NOT_STICKY, result)
        assertEquals(listOf(expectedPreserved), service.startedForegroundTypes)
        assertEquals(expectedPreserved, service.currentFgsType)
        assertTrue(service.stopSelfStartIds.isEmpty())
        assertTrue(ViewerService.isRunning)

        // If both microphone and mediaPlayback are rejected, fall back to baseFgsType.
        val baseFallbackService = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        baseFallbackService.startForegroundThrower = { fgsType ->
            val restrictedMask = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            if ((fgsType and restrictedMask) != 0) {
                IllegalStateException("Restricted types denied")
            } else {
                null
            }
        }
        val promoted = baseFallbackService.applyForegroundNotification(
            notification = Notification(),
            requestedFgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            baseFgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
        )
        assertTrue(promoted)
        assertEquals(
            listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING),
            baseFallbackService.startedForegroundTypes,
        )
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING, baseFallbackService.currentFgsType)
    }

    @Test
    fun `ACTION_DISCONNECT with live host keeps service and locks alive until logout finishes or timeout fires`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasLiveHost = true)
        service.onStartCommand(
            FakeIntent(
                booleans = mapOf(
                    ViewerService.EXTRA_ACTIVE_SESSION to true,
                    ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
                ),
                strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
            ),
            0,
            60,
        )
        assertTrue(ViewerService.isRunning)

        val result = service.onStartCommand(
            FakeIntent(fakeAction = ViewerService.ACTION_DISCONNECT),
            0,
            61,
        )

        assertEquals(Service.START_NOT_STICKY, result)
        assertEquals(1, service.hostLogoutCount)
        assertTrue("Service must stay running while async logout is in flight", ViewerService.isRunning)
        assertEquals("Locks must not be released before logout finishes", 0, service.releaseLocksCount)
        assertTrue("stopSelf must not be called immediately when host is live", service.stopSelfStartIds.isEmpty())
        assertTrue("stopForeground must not be called immediately when host is live", service.stopForegroundFlags.isEmpty())
        assertEquals(listOf(ViewerService.DISCONNECTING_STATUS), service.inPlaceNotifications)
        assertEquals(ViewerService.DISCONNECT_FALLBACK_TIMEOUT_MS, service.scheduledFallbackDelayMs)
        val fallback = service.scheduledFallbackAction
        assertTrue("Bounded disconnect fallback timer must be scheduled", fallback != null)

        // Simulate hung logout -> bounded fallback timer fires and cleans up locks + service.
        fallback!!.run()
        assertEquals(1, service.offlinePresenceCount)
        assertEquals(1, service.releaseLocksCount)
        assertEquals(listOf(Service.STOP_FOREGROUND_REMOVE), service.stopForegroundFlags)
        assertEquals(listOf(61), service.stopSelfStartIds)
        assertFalse(ViewerService.isRunning)
    }

    @Test
    fun `reconcileForegroundServiceOnForegroundReturn starts service when not running for CONNECTING, RECONNECTING, and CONNECTED`() {
        for ((state, expectedStatus) in listOf(
            ConnectionState.CONNECTING to "Connecting…",
            ConnectionState.RECONNECTING to "Reconnecting…",
            ConnectionState.CONNECTED to "Connected",
        )) {
            val callOrder = mutableListOf<String>()
            val reconciled = reconcileForegroundServiceOnForegroundReturn(
                connectionState = state,
                serviceRunning = false,
                onStartService = { status -> callOrder += "start:$status" },
                onSync = { status -> callOrder += "sync:$status" },
            )
            assertTrue("Expected reconcile=true for $state", reconciled)
            assertEquals(
                listOf("start:$expectedStatus", "sync:$expectedStatus"),
                callOrder,
            )
        }

        // When ViewerService is already running, onStartService must NOT be invoked.
        val runningOrder = mutableListOf<String>()
        assertTrue(
            reconcileForegroundServiceOnForegroundReturn(
                connectionState = ConnectionState.CONNECTED,
                serviceRunning = true,
                onStartService = { runningOrder += "start:$it" },
                onSync = { runningOrder += "sync:$it" },
            ),
        )
        assertEquals(listOf("sync:Connected"), runningOrder)

        // DISCONNECTED and LOGGING_OUT must neither start nor sync.
        for (inactiveState in listOf(ConnectionState.DISCONNECTED, ConnectionState.LOGGING_OUT)) {
            assertFalse(
                reconcileForegroundServiceOnForegroundReturn(
                    connectionState = inactiveState,
                    serviceRunning = false,
                    onStartService = { error("Inactive state $inactiveState must not start service") },
                    onSync = { error("Inactive state $inactiveState must not sync") },
                ),
            )
        }
    }

    @Test
    fun `resolveForegroundServiceConnectionState maps DISCONNECTED to CONNECTING during active login`() {
        val resolvedWhileWorking = resolveForegroundServiceConnectionState(
            connectionState = ConnectionState.DISCONNECTED,
            loginInProgress = true,
        )
        assertEquals(ConnectionState.CONNECTING, resolvedWhileWorking)
        assertEquals(
            ConnectionState.DISCONNECTED,
            resolveForegroundServiceConnectionState(
                connectionState = ConnectionState.DISCONNECTED,
                loginInProgress = false,
            ),
        )
        for (otherState in listOf(
            ConnectionState.CONNECTING,
            ConnectionState.RECONNECTING,
            ConnectionState.CONNECTED,
            ConnectionState.LOGGING_OUT,
        )) {
            assertEquals(
                otherState,
                resolveForegroundServiceConnectionState(otherState, loginInProgress = true),
            )
            assertEquals(
                otherState,
                resolveForegroundServiceConnectionState(otherState, loginInProgress = false),
            )
        }

        val notificationInfo = ConnectionNotificationInfo(
            connectionState = resolvedWhileWorking,
            gridName = "Second Life",
        )
        assertEquals("Linkpoint · Connecting to Second Life", notificationInfo.formatTitle())
        assertEquals("Connecting to grid…", notificationInfo.formatContentText())
    }

    @Test
    fun `resolveForegroundServiceConnectionState maps DISCONNECTED to RECONNECTING during active auto-reconnect`() {
        for (activeReconnect in listOf(
            AutoReconnectState.WaitingForNetwork(attempt = 1, maxAttempts = 10),
            AutoReconnectState.Scheduled(attempt = 2, maxAttempts = 10, delayMs = 4_000L),
            AutoReconnectState.Attempting(attempt = 2, maxAttempts = 10),
        )) {
            assertEquals(
                "Expected RECONNECTING for $activeReconnect when loginInProgress=false",
                ConnectionState.RECONNECTING,
                resolveForegroundServiceConnectionState(
                    connectionState = ConnectionState.DISCONNECTED,
                    loginInProgress = false,
                    autoReconnectState = activeReconnect,
                ),
            )
            // When both active auto-reconnect and loginInProgress are true (Attempting + LoginUi.Working),
            // RECONNECTING takes precedence so the notification title remains reconnecting.
            assertEquals(
                "Expected RECONNECTING for $activeReconnect when loginInProgress=true",
                ConnectionState.RECONNECTING,
                resolveForegroundServiceConnectionState(
                    connectionState = ConnectionState.DISCONNECTED,
                    loginInProgress = true,
                    autoReconnectState = activeReconnect,
                ),
            )
        }

        val resolvedDuringBackoff = resolveForegroundServiceConnectionState(
            connectionState = ConnectionState.DISCONNECTED,
            loginInProgress = false,
            autoReconnectActive = true,
        )
        assertEquals(ConnectionState.RECONNECTING, resolvedDuringBackoff)

        val resolvedDuringAttempt = resolveForegroundServiceConnectionState(
            connectionState = ConnectionState.DISCONNECTED,
            loginInProgress = true,
            autoReconnectActive = true,
        )
        assertEquals(ConnectionState.RECONNECTING, resolvedDuringAttempt)

        for (inactiveReconnect in listOf(
            AutoReconnectState.Idle,
            AutoReconnectState.Exhausted(attempts = 10),
        )) {
            assertEquals(
                "Expected DISCONNECTED for $inactiveReconnect when loginInProgress=false",
                ConnectionState.DISCONNECTED,
                resolveForegroundServiceConnectionState(
                    connectionState = ConnectionState.DISCONNECTED,
                    loginInProgress = false,
                    autoReconnectState = inactiveReconnect,
                ),
            )
            assertEquals(
                "Expected CONNECTING for $inactiveReconnect when loginInProgress=true",
                ConnectionState.CONNECTING,
                resolveForegroundServiceConnectionState(
                    connectionState = ConnectionState.DISCONNECTED,
                    loginInProgress = true,
                    autoReconnectState = inactiveReconnect,
                ),
            )
        }

        // LOGGING_OUT must never be remapped to RECONNECTING.
        assertEquals(
            ConnectionState.LOGGING_OUT,
            resolveForegroundServiceConnectionState(
                connectionState = ConnectionState.LOGGING_OUT,
                loginInProgress = true,
                autoReconnectActive = true,
            ),
        )

        val notificationInfo = ConnectionNotificationInfo(
            connectionState = resolvedDuringBackoff,
            gridName = "Second Life",
            statusOverride = "Waiting for network…",
        )
        assertEquals("Linkpoint · Reconnecting (Second Life)", notificationInfo.formatTitle())
        assertEquals("Waiting for network…", notificationInfo.formatContentText())
    }

    @Test
    fun `reconcileForegroundServiceOnForegroundReturn recovers service when autoReconnectActive is true`() {
        val startOrder = mutableListOf<String>()
        assertTrue(
            reconcileForegroundServiceOnForegroundReturn(
                connectionState = ConnectionState.DISCONNECTED,
                serviceRunning = false,
                loginInProgress = false,
                autoReconnectActive = true,
                onStartService = { status -> startOrder += "start:$status" },
                onSync = { status -> startOrder += "sync:$status" },
            ),
        )
        assertEquals(listOf("start:Reconnecting…", "sync:Reconnecting…"), startOrder)

        val runningOrder = mutableListOf<String>()
        assertTrue(
            reconcileForegroundServiceOnForegroundReturn(
                connectionState = ConnectionState.DISCONNECTED,
                serviceRunning = true,
                loginInProgress = true,
                autoReconnectActive = true,
                onStartService = { status -> runningOrder += "start:$status" },
                onSync = { status -> runningOrder += "sync:$status" },
            ),
        )
        assertEquals(listOf("sync:Reconnecting…"), runningOrder)
    }

    @Test
    fun `reconcileForegroundServiceOnForegroundReturn recovers service when loginInProgress is true`() {
        val startOrder = mutableListOf<String>()
        assertTrue(
            reconcileForegroundServiceOnForegroundReturn(
                connectionState = ConnectionState.DISCONNECTED,
                serviceRunning = false,
                loginInProgress = true,
                onStartService = { status -> startOrder += "start:$status" },
                onSync = { status -> startOrder += "sync:$status" },
            ),
        )
        assertEquals(listOf("start:Connecting…", "sync:Connecting…"), startOrder)

        val runningOrder = mutableListOf<String>()
        assertTrue(
            reconcileForegroundServiceOnForegroundReturn(
                connectionState = ConnectionState.DISCONNECTED,
                serviceRunning = true,
                loginInProgress = true,
                onStartService = { status -> runningOrder += "start:$status" },
                onSync = { status -> runningOrder += "sync:$status" },
            ),
        )
        assertEquals(listOf("sync:Connecting…"), runningOrder)

        assertFalse(
            reconcileForegroundServiceOnForegroundReturn(
                connectionState = ConnectionState.DISCONNECTED,
                serviceRunning = false,
                loginInProgress = false,
                onStartService = { error("Idle disconnected state must not start service") },
                onSync = { error("Idle disconnected state must not sync") },
            ),
        )
    }

    @Test
    fun `reconcileForegroundServiceOnForegroundReturn restarts service during active auto-reconnect and stays idle when inactive`() {
        for ((reconnectState, expectedStatus) in listOf(
            AutoReconnectState.WaitingForNetwork(attempt = 1, maxAttempts = 10) to "Waiting for network…",
            AutoReconnectState.Scheduled(attempt = 2, maxAttempts = 10, delayMs = 4_000L) to "Reconnecting (2/10)…",
            AutoReconnectState.Attempting(attempt = 3, maxAttempts = 10) to "Reconnecting (3/10)…",
        )) {
            val startOrder = mutableListOf<String>()
            assertTrue(
                "Expected reconcile=true for stopped service during $reconnectState",
                reconcileForegroundServiceOnForegroundReturn(
                    connectionState = ConnectionState.DISCONNECTED,
                    serviceRunning = false,
                    loginInProgress = false,
                    autoReconnectState = reconnectState,
                    onStartService = { status -> startOrder += "start:$status" },
                    onSync = { status -> startOrder += "sync:$status" },
                ),
            )
            assertEquals(
                listOf("start:$expectedStatus", "sync:$expectedStatus"),
                startOrder,
            )

            val runningOrder = mutableListOf<String>()
            assertTrue(
                "Expected reconcile=true for running service during $reconnectState",
                reconcileForegroundServiceOnForegroundReturn(
                    connectionState = ConnectionState.DISCONNECTED,
                    serviceRunning = true,
                    loginInProgress = false,
                    autoReconnectState = reconnectState,
                    onStartService = { status -> runningOrder += "start:$status" },
                    onSync = { status -> runningOrder += "sync:$status" },
                ),
            )
            assertEquals(listOf("sync:$expectedStatus"), runningOrder)
        }

        for (inactiveReconnect in listOf(
            AutoReconnectState.Idle,
            AutoReconnectState.Exhausted(attempts = 10),
        )) {
            assertFalse(
                "Expected reconcile=false for $inactiveReconnect",
                reconcileForegroundServiceOnForegroundReturn(
                    connectionState = ConnectionState.DISCONNECTED,
                    serviceRunning = false,
                    loginInProgress = false,
                    autoReconnectState = inactiveReconnect,
                    onStartService = { error("Inactive reconnect state $inactiveReconnect must not start service") },
                    onSync = { error("Inactive reconnect state $inactiveReconnect must not sync") },
                ),
            )
        }
    }

    @Test
    fun `shouldSyncForegroundServiceAtLoginStart gates foreground start vs background auto-reconnect`() {
        assertTrue(shouldSyncForegroundServiceAtLoginStart(appInForeground = true, serviceRunning = false))
        assertTrue(shouldSyncForegroundServiceAtLoginStart(appInForeground = true, serviceRunning = true))
        assertTrue(shouldSyncForegroundServiceAtLoginStart(appInForeground = false, serviceRunning = true))
        assertFalse(shouldSyncForegroundServiceAtLoginStart(appInForeground = false, serviceRunning = false))
    }

    @Test
    fun `shouldStartLocalGridForegroundService gates foreground start vs background reconnect`() {
        for (sdkInt in listOf(Build.VERSION_CODES.S, Build.VERSION_CODES.VANILLA_ICE_CREAM)) {
            assertTrue(
                shouldStartLocalGridForegroundService(
                    appInForeground = true,
                    serviceRunning = false,
                    sdkInt = sdkInt,
                ),
            )
            assertTrue(
                shouldStartLocalGridForegroundService(
                    appInForeground = true,
                    serviceRunning = true,
                    sdkInt = sdkInt,
                ),
            )
            assertTrue(
                shouldStartLocalGridForegroundService(
                    appInForeground = false,
                    serviceRunning = true,
                    sdkInt = sdkInt,
                ),
            )
            assertFalse(
                shouldStartLocalGridForegroundService(
                    appInForeground = false,
                    serviceRunning = false,
                    sdkInt = sdkInt,
                ),
            )
        }
        assertTrue(
            shouldStartLocalGridForegroundService(
                appInForeground = false,
                serviceRunning = false,
                sdkInt = Build.VERSION_CODES.Q,
            ),
        )
        assertTrue(
            shouldStartLocalGridForegroundService(
                appInForeground = false,
                serviceRunning = false,
                sdkInt = Build.VERSION_CODES.R,
            ),
        )
    }

    @Test
    fun `startLocalGridForegroundService skips background start when stopped on Android 12+ and preserves localGridEnabled`() {
        var enabledPref = true
        var shareableSetCount = 0
        var startServiceCount = 0
        val statuses = mutableListOf<LocalGridStatus>()

        startLocalGridForegroundService(
            appInForeground = false,
            serviceRunning = false,
            currentStatus = LocalGridStatus.Stopped,
            currentLocalGridEnabled = enabledPref,
            setLocalGridEnabled = { enabledPref = it },
            setLocalGridShareable = { shareableSetCount++ },
            updateStatus = { statuses += it },
            startForegroundService = { startServiceCount++ },
            sdkInt = Build.VERSION_CODES.S,
        )

        assertTrue("Background denial must keep localGridEnabled intact", enabledPref)
        assertEquals(0, shareableSetCount)
        assertEquals(0, startServiceCount)
        assertEquals(listOf(LocalGridStatus.Failed(LOCAL_GRID_BACKGROUND_START_MESSAGE)), statuses)
    }

    @Test
    fun `startLocalGridForegroundService allows background start when stopped on Android 10 and 11`() {
        for (sdkInt in listOf(Build.VERSION_CODES.Q, Build.VERSION_CODES.R)) {
            var enabledPref = false
            var shareableSetCount = 0
            var startServiceCount = 0
            val statuses = mutableListOf<LocalGridStatus>()

            startLocalGridForegroundService(
                appInForeground = false,
                serviceRunning = false,
                currentStatus = LocalGridStatus.Stopped,
                currentLocalGridEnabled = enabledPref,
                setLocalGridEnabled = { enabledPref = it },
                setLocalGridShareable = { shareableSetCount++ },
                updateStatus = { statuses += it },
                startForegroundService = { startServiceCount++ },
                sdkInt = sdkInt,
            )

            assertTrue("API $sdkInt background start should enable localGridEnabled", enabledPref)
            assertEquals("API $sdkInt should persist shareable setting", 1, shareableSetCount)
            assertEquals("API $sdkInt should invoke startForegroundService", 1, startServiceCount)
            assertEquals(listOf(LocalGridStatus.Starting), statuses)
        }
    }

    @Test
    fun `startLocalGridForegroundService allows background update when already running and clears pref on non-background error`() {
        var enabledPref = true
        var startServiceCount = 0
        val statuses = mutableListOf<LocalGridStatus>()
        val hosting = LocalGridStatus.Hosting("http://127.0.0.1:9000/login", shareable = false, inviteCode = null)

        startLocalGridForegroundService(
            appInForeground = false,
            serviceRunning = true,
            currentStatus = hosting,
            currentLocalGridEnabled = enabledPref,
            setLocalGridEnabled = { enabledPref = it },
            setLocalGridShareable = {},
            updateStatus = { statuses += it },
            startForegroundService = { startServiceCount++ },
            sdkInt = Build.VERSION_CODES.S,
        )

        assertTrue(enabledPref)
        assertEquals(1, startServiceCount)
        assertTrue("Already hosting service must not regress to Starting", statuses.isEmpty())

        startLocalGridForegroundService(
            appInForeground = true,
            serviceRunning = false,
            currentStatus = LocalGridStatus.Stopped,
            currentLocalGridEnabled = true,
            setLocalGridEnabled = { enabledPref = it },
            setLocalGridShareable = {},
            updateStatus = { statuses += it },
            startForegroundService = { throw SecurityException("denied") },
            sdkInt = Build.VERSION_CODES.S,
        )

        assertFalse("Non-background start failure should clear localGridEnabled", enabledPref)
        assertEquals(
            listOf(LocalGridStatus.Starting, LocalGridStatus.Failed("denied")),
            statuses,
        )
    }

    @Test
    fun `shouldStopForegroundServiceOnLoginAbort stops service unless reconnecting, active, or superseded`() {
        assertTrue(
            shouldStopForegroundServiceOnLoginAbort(
                connectionState = ConnectionState.DISCONNECTED,
                autoReconnectActive = false,
                replacedByNewerLogin = false,
            ),
        )
        assertFalse(
            shouldStopForegroundServiceOnLoginAbort(
                connectionState = ConnectionState.DISCONNECTED,
                autoReconnectActive = true,
                replacedByNewerLogin = false,
            ),
        )
        assertFalse(
            shouldStopForegroundServiceOnLoginAbort(
                connectionState = ConnectionState.DISCONNECTED,
                autoReconnectActive = false,
                replacedByNewerLogin = true,
            ),
        )
        for (activeState in listOf(
            ConnectionState.CONNECTING,
            ConnectionState.RECONNECTING,
            ConnectionState.CONNECTED,
            ConnectionState.LOGGING_OUT,
        )) {
            assertFalse(
                shouldStopForegroundServiceOnLoginAbort(
                    connectionState = activeState,
                    autoReconnectActive = false,
                    replacedByNewerLogin = false,
                ),
            )
        }
    }

    @Test
    fun `ViewerHost starts ViewerService eagerly at login on Main immediate and cleans up on cancel and logout`() {
        val hostSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()

        val loginFn = hostSrc.substringAfter("fun login(").substringBefore("fun cancelLogin()")
        val loginPreamble = loginFn.substringBefore("loginJob = scope.launch")
        assertTrue(
            "ViewerHost.login() must gate eager ViewerService sync with shouldSyncForegroundServiceAtLoginStart()",
            loginPreamble.contains("shouldSyncForegroundServiceAtLoginStart("),
        )
        assertTrue(
            "ViewerHost.login() must call syncForegroundService() before launching loginJob",
            loginPreamble.contains("syncForegroundService()"),
        )

        val cancelCatch = loginFn
            .substringAfter("catch (e: kotlinx.coroutines.CancellationException)")
            .substringBefore("catch (e: LoginFailure)")
        assertTrue(
            "CancellationException branch in ViewerHost.login() must check shouldStopForegroundServiceOnLoginAbort()",
            cancelCatch.contains("shouldStopForegroundServiceOnLoginAbort("),
        )
        assertTrue(
            "CancellationException branch in ViewerHost.login() must call stopSessionForegroundService()",
            cancelCatch.contains("stopSessionForegroundService()"),
        )

        val syncFn = hostSrc
            .substringAfter("private fun syncForegroundService(")
            .substringBefore("private fun stopSessionForegroundService()")
        assertTrue(
            "syncForegroundService() must resolve connecting state during LoginUi.Working",
            syncFn.contains("resolveForegroundServiceConnectionState("),
        )
        assertTrue(
            "syncForegroundService() must dispatch startForegroundService on Dispatchers.Main.immediate",
            syncFn.contains("scope.launch(Dispatchers.Main.immediate)") &&
                syncFn.contains("app.startForegroundService(intent)"),
        )

        val voiceSyncFn = hostSrc
            .substringAfter("private fun syncVoiceAndMediaForegroundService(")
            .substringBefore("private fun activeGridLabel()")
        assertTrue(
            "syncVoiceAndMediaForegroundService() must pass loginInProgress to reconcileForegroundServiceOnForegroundReturn()",
            voiceSyncFn.contains("loginInProgress = loginUi.value is LoginUi.Working"),
        )

        val logoutFn = hostSrc
            .substringAfter("fun logout()")
            .substringBefore("fun openPaymentModal(")
        assertTrue(
            "ViewerHost.logout() must cancel any in-flight loginJob",
            logoutFn.contains("loginJob?.cancel()"),
        )
        assertTrue(
            "ViewerHost.logout() must reset loginUi.value = LoginUi.Idle",
            logoutFn.contains("loginUi.value = LoginUi.Idle"),
        )
    }

    @Test
    fun `microphone promotion SecurityException falls back to remoteMessaging without crashing`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        service.startForegroundThrower = { fgsType ->
            if ((fgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0) {
                SecurityException("Starting FGS with type microphone requires eligible state")
            } else {
                null
            }
        }
        val intent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_VOICE_ACTIVE to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )

        val result = service.onStartCommand(intent, 0, 21)

        assertEquals(Service.START_NOT_STICKY, result)
        assertEquals(listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING), service.startedForegroundTypes)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING, service.currentFgsType)
        assertTrue(service.stopSelfStartIds.isEmpty())
        assertTrue(ViewerService.isRunning)
    }

    @Test
    fun `background voice or media update posts notification in place without calling startForeground`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        val startIntent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )
        service.onStartCommand(startIntent, 0, 30)
        assertEquals(1, service.startedForegroundTypes.size)

        val handled = ViewerService.syncMediaAndVoice(
            context = service,
            statusText = "Connected",
            voiceActive = true,
            mediaActive = true,
            nowPlaying = "Ambient Radio",
            foregroundEligible = false,
        )

        assertTrue(handled)
        assertEquals("Background sync must not call startForeground again", 1, service.startedForegroundTypes.size)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING, service.currentFgsType)
        assertEquals(listOf("Connected • Voice active • Ambient Radio"), service.inPlaceNotifications)
    }

    @Test
    fun `background hang up demotes microphone FGS to base remoteMessaging immediately`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        val startIntent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_VOICE_ACTIVE to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )
        service.onStartCommand(startIntent, 0, 32)
        val initialType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        assertEquals(initialType, service.currentFgsType)

        val handled = ViewerService.syncMediaAndVoice(
            context = service,
            statusText = "Connected",
            voiceActive = false,
            mediaActive = false,
            nowPlaying = null,
            foregroundEligible = false,
        )

        assertTrue(handled)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            service.currentFgsType,
        )
        assertEquals(0, service.currentFgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        assertEquals(
            listOf(initialType, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING),
            service.startedForegroundTypes,
        )
        assertTrue(service.inPlaceNotifications.isEmpty())
    }

    @Test
    fun `background recovery retains microphone FGS while voiceActive remains true and demotes on explicit hang up`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        val startIntent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_VOICE_ACTIVE to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )
        service.onStartCommand(startIntent, 0, 35)
        val initialType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        assertEquals(initialType, service.currentFgsType)

        // Background region crossing / ICE retry keeps voiceActive = true -> microphone FGS stays active.
        val keptHandled = ViewerService.syncMediaAndVoice(
            context = service,
            statusText = "Reconnecting…",
            voiceActive = true,
            voiceConnecting = true,
            mediaActive = false,
            nowPlaying = null,
            foregroundEligible = false,
        )
        assertTrue(keptHandled)
        assertEquals(initialType, service.currentFgsType)
        assertEquals(
            "Background recovery with voiceActive=true must not call startForeground or demote microphone",
            listOf(initialType),
            service.startedForegroundTypes,
        )
        assertEquals(1, service.inPlaceNotifications.size)

        // Explicit background hang-up sets voiceActive = false -> demotes microphone FGS immediately.
        val hangUpHandled = ViewerService.syncMediaAndVoice(
            context = service,
            statusText = "Connected",
            voiceActive = false,
            mediaActive = false,
            nowPlaying = null,
            foregroundEligible = false,
        )
        assertTrue(hangUpHandled)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING, service.currentFgsType)
        assertEquals(0, service.currentFgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        assertEquals(
            listOf(initialType, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING),
            service.startedForegroundTypes,
        )
    }

    @Test
    fun `background hang up retains mediaPlayback when parcel media is still playing`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        val startIntent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_VOICE_ACTIVE to true,
                ViewerService.EXTRA_MEDIA_ACTIVE to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )
        service.onStartCommand(startIntent, 0, 33)
        val initialType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        assertEquals(initialType, service.currentFgsType)

        val handled = ViewerService.syncMediaAndVoice(
            context = service,
            statusText = "Connected",
            voiceActive = false,
            mediaActive = true,
            nowPlaying = "SomaFM Groove Salad",
            foregroundEligible = false,
        )

        val expectedDemoted = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        assertTrue(handled)
        assertEquals(expectedDemoted, service.currentFgsType)
        assertEquals(0, service.currentFgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        assertEquals(listOf(initialType, expectedDemoted), service.startedForegroundTypes)
    }

    @Test
    fun `stopping parcel media in background demotes mediaPlayback FGS immediately`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        val startIntent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_MEDIA_ACTIVE to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )
        service.onStartCommand(startIntent, 0, 34)
        val initialType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        assertEquals(initialType, service.currentFgsType)

        val handled = ViewerService.syncMediaAndVoice(
            context = service,
            statusText = "Connected",
            voiceActive = false,
            mediaActive = false,
            nowPlaying = null,
            foregroundEligible = false,
        )

        assertTrue(handled)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING, service.currentFgsType)
        assertEquals(0, service.currentFgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        assertEquals(
            listOf(initialType, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING),
            service.startedForegroundTypes,
        )
    }

    @Test
    fun `background mute update while voice call remains active keeps microphone FGS and posts in place`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        val startIntent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_VOICE_ACTIVE to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )
        service.onStartCommand(startIntent, 0, 35)
        val initialType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        assertEquals(initialType, service.currentFgsType)

        val handled = ViewerService.syncMediaAndVoice(
            context = service,
            statusText = "Connected",
            voiceActive = true,
            voiceMuted = true,
            mediaActive = false,
            nowPlaying = null,
            foregroundEligible = false,
        )

        assertTrue(handled)
        assertEquals(initialType, service.currentFgsType)
        assertEquals(listOf(initialType), service.startedForegroundTypes)
        assertEquals(listOf("Connected • Voice active"), service.inPlaceNotifications)
    }

    @Test
    fun `foreground return re-syncs ViewerService and promotes deferred voice and media types`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        val startIntent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )
        service.onStartCommand(startIntent, 0, 36)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING, service.currentFgsType)

        // Voice and media became active while backgrounded -> blocked from promoting FGS.
        ViewerService.syncMediaAndVoice(
            context = service,
            statusText = "Connected",
            voiceActive = true,
            mediaActive = true,
            nowPlaying = "Ambient Radio",
            foregroundEligible = false,
        )
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING, service.currentFgsType)

        // Returning to foreground when DISCONNECTED or LOGGING_OUT must not sync.
        assertFalse(
            reconcileForegroundServiceOnForegroundReturn(app.linkpoint.core.model.ConnectionState.DISCONNECTED) {
                error("Disconnected session must not sync")
            },
        )
        assertFalse(
            reconcileForegroundServiceOnForegroundReturn(app.linkpoint.core.model.ConnectionState.LOGGING_OUT) {
                error("Logging out session must not sync")
            },
        )

        // Returning to foreground when CONNECTED promotes both MICROPHONE and MEDIA_PLAYBACK.
        val synced = reconcileForegroundServiceOnForegroundReturn(app.linkpoint.core.model.ConnectionState.CONNECTED) { statusText ->
            ViewerService.syncMediaAndVoice(
                context = service,
                statusText = statusText,
                voiceActive = true,
                mediaActive = true,
                nowPlaying = "Ambient Radio",
                foregroundEligible = true,
            )
        }
        assertTrue(synced)
        val expectedPromoted = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        assertEquals(expectedPromoted, service.currentFgsType)

        // Returning to foreground when RECONNECTING passes "Reconnecting…" status.
        val reconnectStatuses = mutableListOf<String>()
        assertTrue(
            reconcileForegroundServiceOnForegroundReturn(app.linkpoint.core.model.ConnectionState.RECONNECTING) { statusText ->
                reconnectStatuses += statusText
            },
        )
        assertEquals(listOf("Reconnecting…"), reconnectStatuses)
    }

    @Test
    fun `reactive voice and media sync demotes FGS types during DISCONNECTED auto-reconnect backoff and preserves reconnect status`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        val startIntent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_VOICE_ACTIVE to true,
                ViewerService.EXTRA_MEDIA_ACTIVE to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )
        val _ = service.onStartCommand(startIntent, 0, 37)
        val initialType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        assertEquals(initialType, service.currentFgsType)

        // Stopping voice while backgrounded during DISCONNECTED auto-reconnect backoff must demote
        // MICROPHONE immediately and preserve the formatted reconnect attempt status text.
        val scheduledBackoff = AutoReconnectState.Scheduled(attempt = 2, maxAttempts = 10, delayMs = 4_000L)
        val voiceDemoted = reconcileForegroundServiceOnForegroundReturn(
            connectionState = ConnectionState.DISCONNECTED,
            serviceRunning = ViewerService.isRunning,
            loginInProgress = false,
            autoReconnectState = scheduledBackoff,
            autoReconnectActive = isAutoReconnectStateActive(scheduledBackoff),
            onStartService = null,
            onSync = { statusText ->
                assertTrue(
                    ViewerService.syncMediaAndVoice(
                        context = service,
                        statusText = statusText,
                        voiceActive = false,
                        mediaActive = true,
                        nowPlaying = "Ambient Radio",
                        foregroundEligible = false,
                    ),
                )
            },
        )
        assertTrue(voiceDemoted)
        val expectedMediaOnly = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        assertEquals(expectedMediaOnly, service.currentFgsType)
        assertEquals(0, service.currentFgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        assertEquals("Reconnecting (2/10)…", service.lastStatusText)
        assertEquals(listOf(initialType, expectedMediaOnly), service.startedForegroundTypes)

        // Stopping parcel audio during WaitingForNetwork backoff must demote MEDIA_PLAYBACK
        // immediately and preserve "Waiting for network…".
        val waitingForNetwork = AutoReconnectState.WaitingForNetwork(attempt = 1, maxAttempts = 10)
        val mediaDemoted = reconcileForegroundServiceOnForegroundReturn(
            connectionState = ConnectionState.DISCONNECTED,
            serviceRunning = ViewerService.isRunning,
            loginInProgress = false,
            autoReconnectState = waitingForNetwork,
            autoReconnectActive = isAutoReconnectStateActive(waitingForNetwork),
            onStartService = null,
            onSync = { statusText ->
                assertTrue(
                    ViewerService.syncMediaAndVoice(
                        context = service,
                        statusText = statusText,
                        voiceActive = false,
                        mediaActive = false,
                        nowPlaying = null,
                        foregroundEligible = false,
                    ),
                )
            },
        )
        assertTrue(mediaDemoted)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING, service.currentFgsType)
        assertEquals(0, service.currentFgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        assertEquals("Waiting for network…", service.lastStatusText)
        assertEquals(
            listOf(initialType, expectedMediaOnly, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING),
            service.startedForegroundTypes,
        )

        // During raw RECONNECTING with active auto-reconnect state, detailed reconnect status text
        // must be preserved rather than overwritten with generic "Reconnecting…".
        val attempting = AutoReconnectState.Attempting(attempt = 3, maxAttempts = 10)
        val reconnectingSynced = reconcileForegroundServiceOnForegroundReturn(
            connectionState = ConnectionState.RECONNECTING,
            serviceRunning = ViewerService.isRunning,
            loginInProgress = false,
            autoReconnectState = attempting,
            autoReconnectActive = isAutoReconnectStateActive(attempting),
            onStartService = null,
            onSync = { statusText ->
                assertTrue(
                    ViewerService.syncMediaAndVoice(
                        context = service,
                        statusText = statusText,
                        voiceActive = false,
                        mediaActive = false,
                        nowPlaying = null,
                        foregroundEligible = false,
                    ),
                )
            },
        )
        assertTrue(reconnectingSynced)
        assertEquals("Reconnecting (3/10)…", service.lastStatusText)
        assertEquals("Reconnecting (3/10)…", service.inPlaceNotifications.last())
    }

    @Test
    fun `reactive voice and media sync skips disconnected sessions without auto-reconnect and never starts a stopped service`() {
        for (inactiveReconnect in listOf(
            AutoReconnectState.Idle,
            AutoReconnectState.Exhausted(attempts = 10),
        )) {
            assertFalse(
                "DISCONNECTED with $inactiveReconnect and no login must skip sync",
                reconcileForegroundServiceOnForegroundReturn(
                    connectionState = ConnectionState.DISCONNECTED,
                    serviceRunning = true,
                    loginInProgress = false,
                    autoReconnectState = inactiveReconnect,
                    autoReconnectActive = isAutoReconnectStateActive(inactiveReconnect),
                    onStartService = null,
                    onSync = { error("Disconnected session without auto-reconnect or login must not sync") },
                ),
            )
        }

        // When ViewerService is not running and startIfNotRunning=false passes onStartService=null,
        // reactive audio updates must not start the service and syncMediaAndVoice returns false.
        val stoppedService = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val scheduledBackoff = AutoReconnectState.Scheduled(attempt = 1, maxAttempts = 10, delayMs = 2_000L)
        var syncAttemptedStatus: String? = null
        var syncHandled: Boolean? = null
        val reconciled = reconcileForegroundServiceOnForegroundReturn(
            connectionState = ConnectionState.DISCONNECTED,
            serviceRunning = ViewerService.isRunning,
            loginInProgress = false,
            autoReconnectState = scheduledBackoff,
            autoReconnectActive = isAutoReconnectStateActive(scheduledBackoff),
            onStartService = null,
            onSync = { statusText ->
                syncAttemptedStatus = statusText
                syncHandled = ViewerService.syncMediaAndVoice(
                    context = stoppedService,
                    statusText = statusText,
                    voiceActive = false,
                    mediaActive = false,
                    nowPlaying = null,
                    foregroundEligible = true,
                )
            },
        )
        assertTrue(reconciled)
        assertEquals("Reconnecting (1/10)…", syncAttemptedStatus)
        assertEquals(false, syncHandled)
        assertFalse(ViewerService.isRunning)
        assertTrue(stoppedService.startedForegroundTypes.isEmpty())
    }

    @Test
    fun `in-place updateNotification updates ongoing notification to Reconnecting without startForeground`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val startIntent = FakeIntent(
            booleans = mapOf(ViewerService.EXTRA_ACTIVE_SESSION to true),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )
        service.onStartCommand(startIntent, 0, 31)
        assertEquals(1, service.startedForegroundTypes.size)

        val updated = ViewerService.updateNotification(
            context = service,
            statusText = "Reconnecting…",
        )

        assertTrue(updated)
        assertEquals(1, service.startedForegroundTypes.size)
        assertEquals(listOf("Reconnecting…"), service.inPlaceNotifications)
    }

    @Test
    fun `updateNotification syncs Wi-Fi lock after updating lastConnectionState and keeps session active while RECONNECTING`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val startIntent = FakeIntent(
            booleans = mapOf(ViewerService.EXTRA_ACTIVE_SESSION to true),
            strings = mapOf(
                ViewerService.EXTRA_STATE to ConnectionState.CONNECTED.name,
                ViewerService.EXTRA_GRID_NAME to "Second Life",
                ViewerService.EXTRA_STATUS to "Connected",
            ),
        )
        service.onStartCommand(startIntent, 0, 90)
        assertEquals(1, service.syncWifiLockCount)
        assertTrue(service.isSessionActive())

        val waitingUpdated = ViewerService.updateNotification(
            context = service,
            statusText = "Waiting for network…",
            connectionState = ConnectionState.RECONNECTING,
            gridName = "Second Life",
        )
        assertTrue(waitingUpdated)
        assertEquals(ConnectionState.RECONNECTING, service.lastConnectionState)
        assertTrue("RECONNECTING must keep ViewerService.isSessionActive() true", service.isSessionActive())
        assertEquals(2, service.syncWifiLockCount)
        val title = ConnectionNotificationInfo(
            connectionState = service.lastConnectionState,
            gridName = service.lastGridName,
            statusOverride = service.lastStatusText,
        ).formatTitle()
        assertEquals("Linkpoint · Reconnecting (Second Life)", title)

        val disconnectedUpdated = ViewerService.updateNotification(
            context = service,
            connectionState = ConnectionState.DISCONNECTED,
        )
        assertTrue(disconnectedUpdated)
        assertEquals(ConnectionState.DISCONNECTED, service.lastConnectionState)
        assertFalse("DISCONNECTED must mark ViewerService.isSessionActive() false", service.isSessionActive())
        assertEquals(3, service.syncWifiLockCount)
    }

    @Test
    fun `ACTION_TOGGLE_MASTER_MUTE and onStartCommand fallback preserve resolved RECONNECTING state`() {
        val service = FakeViewerService(
            fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            fakeHasLiveHost = true,
            fakeHostEffectiveState = ConnectionState.RECONNECTING,
        )
        service.onStartCommand(
            FakeIntent(
                booleans = mapOf(ViewerService.EXTRA_ACTIVE_SESSION to true),
                strings = mapOf(
                    ViewerService.EXTRA_STATE to ConnectionState.RECONNECTING.name,
                    ViewerService.EXTRA_GRID_NAME to "Second Life",
                    ViewerService.EXTRA_STATUS to "Reconnecting (2/10)…",
                ),
            ),
            0,
            91,
        )
        assertEquals(ConnectionState.RECONNECTING, service.lastConnectionState)
        assertTrue(service.isSessionActive())

        // Toggling master mute while host reports RECONNECTING preserves RECONNECTING.
        val muteRes1 = service.onStartCommand(
            FakeIntent(fakeAction = ViewerService.ACTION_TOGGLE_MASTER_MUTE),
            0,
            92,
        )
        assertEquals(Service.START_NOT_STICKY, muteRes1)
        assertEquals(ConnectionState.RECONNECTING, service.lastConnectionState)
        assertTrue(service.isSessionActive())
        assertTrue(service.lastMasterMuted)

        // Even if host transiently reports raw DISCONNECTED, ACTION_TOGGLE_MASTER_MUTE preserves RECONNECTING.
        service.fakeHostEffectiveState = ConnectionState.DISCONNECTED
        val muteRes2 = service.onStartCommand(
            FakeIntent(fakeAction = ViewerService.ACTION_TOGGLE_MASTER_MUTE),
            0,
            93,
        )
        assertEquals(Service.START_NOT_STICKY, muteRes2)
        assertEquals(ConnectionState.RECONNECTING, service.lastConnectionState)
        assertTrue(service.isSessionActive())
        assertFalse(service.lastMasterMuted)

        // onStartCommand without EXTRA_STATE falls back to resolved host state or preserves running state.
        service.fakeHostEffectiveState = ConnectionState.RECONNECTING
        service.onStartCommand(
            FakeIntent(
                booleans = mapOf(ViewerService.EXTRA_ACTIVE_SESSION to true),
                strings = mapOf(ViewerService.EXTRA_STATUS to "Reconnecting (3/10)…"),
            ),
            0,
            94,
        )
        assertEquals(ConnectionState.RECONNECTING, service.lastConnectionState)

        service.fakeHostEffectiveState = ConnectionState.DISCONNECTED
        service.onStartCommand(
            FakeIntent(
                booleans = mapOf(ViewerService.EXTRA_ACTIVE_SESSION to true),
                strings = mapOf(ViewerService.EXTRA_STATUS to "Reconnecting (4/10)…"),
            ),
            0,
            95,
        )
        assertEquals(ConnectionState.RECONNECTING, service.lastConnectionState)

        // Pure helper unit assertions.
        assertEquals(
            ConnectionState.RECONNECTING,
            resolveActionToggleMuteConnectionState(ConnectionState.DISCONNECTED, ConnectionState.RECONNECTING),
        )
        assertEquals(
            ConnectionState.CONNECTED,
            resolveActionToggleMuteConnectionState(ConnectionState.CONNECTED, ConnectionState.RECONNECTING),
        )
        assertEquals(
            ConnectionState.RECONNECTING,
            resolveServiceStartConnectionState(null, ConnectionState.RECONNECTING, ConnectionState.CONNECTED),
        )
        assertEquals(
            ConnectionState.RECONNECTING,
            resolveServiceStartConnectionState(null, ConnectionState.DISCONNECTED, ConnectionState.RECONNECTING),
        )
        assertEquals(
            ConnectionState.CONNECTING,
            resolveServiceStartConnectionState(ConnectionState.CONNECTING.name, ConnectionState.DISCONNECTED, ConnectionState.CONNECTED),
        )
    }

    @Test
    fun `in-place updateNotification explicitly clears stale statusText, nowPlaying, and voiceCallLabel`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val startIntent = FakeIntent(
            booleans = mapOf(ViewerService.EXTRA_ACTIVE_SESSION to true),
            strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
        )
        service.onStartCommand(startIntent, 0, 32)

        assertTrue(
            ViewerService.updateNotification(
                context = service,
                statusText = "Reconnecting…",
                mediaActive = true,
                nowPlaying = "SomaFM Groove Salad",
                voiceActive = true,
                voiceCallLabel = "Parcel Voice",
            ),
        )
        assertEquals("Reconnecting…", service.lastStatusText)
        assertEquals("SomaFM Groove Salad", service.lastNowPlaying)
        assertEquals("Parcel Voice", service.lastVoiceCallLabel)

        // Omitting optional parameters preserves cached values.
        assertTrue(
            ViewerService.updateNotification(
                context = service,
                masterMuted = true,
            ),
        )
        assertEquals("Reconnecting…", service.lastStatusText)
        assertEquals("SomaFM Groove Salad", service.lastNowPlaying)
        assertEquals("Parcel Voice", service.lastVoiceCallLabel)

        // Explicitly clearing resets statusText to DEFAULT_STATUS and clears nowPlaying and voiceCallLabel.
        assertTrue(
            ViewerService.updateNotification(
                context = service,
                clearStatusText = true,
                mediaActive = false,
                clearNowPlaying = true,
                voiceActive = false,
                clearVoiceCallLabel = true,
            ),
        )
        assertEquals(ViewerService.DEFAULT_STATUS, service.lastStatusText)
        assertEquals(null, service.lastNowPlaying)
        assertEquals(null, service.lastVoiceCallLabel)
        assertEquals("Connected", service.inPlaceNotifications.last())
    }

    @Test
    fun `ViewerService and ViewerHost sources uphold START_NOT_STICKY, reconnect continuity, and guarded starts`() {
        val serviceSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerService.kt").readText()
        val hostSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()

        assertFalse("ViewerService must never return START_STICKY", serviceSrc.contains("return START_STICKY"))
        assertFalse("ViewerService must not reference FOREGROUND_SERVICE_TYPE_DATA_SYNC", serviceSrc.contains("FOREGROUND_SERVICE_TYPE_DATA_SYNC"))
        assertTrue("ViewerService must use FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING", serviceSrc.contains("FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING"))
        assertTrue("ViewerService must return START_NOT_STICKY", serviceSrc.contains("return START_NOT_STICKY"))

        // ViewerHost keeps ViewerService alive when willAutoReconnect is true and updates in place.
        assertTrue(hostSrc.contains("val willAutoReconnect ="))
        assertTrue(hostSrc.contains("if (!willAutoReconnect)"))
        assertTrue(hostSrc.contains("ViewerService.updateNotification("))
        assertTrue(hostSrc.contains("ViewerService.syncMediaAndVoice("))
        assertTrue(hostSrc.contains("private fun startOrUpdateViewerService("))
        // Ensure scheduleAutoReconnect does not call startForegroundService directly.
        val reconnectFn = hostSrc.substringAfter("private fun scheduleAutoReconnect()").substringBefore("private fun startGroupNoticeChatLogging()")
        assertFalse(
            "scheduleAutoReconnect must not call startForegroundService directly",
            reconnectFn.contains("startForegroundService("),
        )
        assertTrue(
            "scheduleAutoReconnect must stop ViewerService after exhausting attempts",
            reconnectFn.contains("stopViewerService()"),
        )
    }

    @Test
    fun `onDestroy and ACTION_DISCONNECT release MediaSession and cancel media notification`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasLiveHost = true)
        val _ = service.onStartCommand(
            FakeIntent(
                booleans = mapOf(
                    ViewerService.EXTRA_ACTIVE_SESSION to true,
                    ViewerService.EXTRA_MEDIA_ACTIVE to true,
                    ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
                ),
                strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
            ),
            0,
            70,
        )
        assertEquals(0, service.releaseMediaSessionCount)
        assertEquals(0, service.cancelMediaNotificationCount)

        // ACTION_DISCONNECT immediately dismisses the media card and releases the MediaSession.
        val disconnectResult = service.onStartCommand(
            FakeIntent(fakeAction = ViewerService.ACTION_DISCONNECT),
            0,
            71,
        )
        assertEquals(Service.START_NOT_STICKY, disconnectResult)
        assertEquals(1, service.releaseMediaSessionCount)
        assertEquals(1, service.cancelMediaNotificationCount)

        // onDestroy always releases MediaSession and cancels media notification as a final guardrail.
        service.onDestroy()
        assertEquals(2, service.releaseMediaSessionCount)
        assertEquals(2, service.cancelMediaNotificationCount)
    }

    @Test
    fun `ACTION_MEDIA_PLAY_PAUSE and ACTION_MEDIA_STOP dispatch when active and stop safely when cold`() {
        val activeService = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasLiveHost = true)
        val _ = activeService.onStartCommand(
            FakeIntent(
                booleans = mapOf(
                    ViewerService.EXTRA_ACTIVE_SESSION to true,
                    ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
                ),
                strings = mapOf(ViewerService.EXTRA_STATUS to "Connected"),
            ),
            0,
            80,
        )

        val playPauseRes = activeService.onStartCommand(
            FakeIntent(fakeAction = ViewerService.ACTION_MEDIA_PLAY_PAUSE),
            0,
            81,
        )
        assertEquals(Service.START_NOT_STICKY, playPauseRes)
        assertEquals(1, activeService.mediaPlayPauseCount)
        assertTrue(activeService.stopSelfStartIds.isEmpty())

        val stopRes = activeService.onStartCommand(
            FakeIntent(fakeAction = ViewerService.ACTION_MEDIA_STOP),
            0,
            82,
        )
        assertEquals(Service.START_NOT_STICKY, stopRes)
        assertEquals(1, activeService.mediaStopCount)
        assertEquals(1, activeService.cancelMediaNotificationCount)
        assertTrue("Stopping parcel audio must leave ViewerService running", activeService.stopSelfStartIds.isEmpty())

        // Cold-start without active session or host must call startForeground before stopSelf.
        ViewerService.isRunning = false
        ViewerService.activeInstance = null
        val coldService = FakeViewerService(fakeHasLiveHost = false)
        val coldRes = coldService.onStartCommand(
            FakeIntent(fakeAction = ViewerService.ACTION_MEDIA_PLAY_PAUSE),
            0,
            83,
        )
        assertEquals(Service.START_NOT_STICKY, coldRes)
        assertEquals(0, coldService.mediaPlayPauseCount)
        assertEquals(listOf(83), coldService.stopSelfStartIds)
        assertTrue(
            "Cold media action must call startForeground before stopSelf",
            coldService.events.indexOf("startForeground:${ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING}") <
                coldService.events.indexOf("stopSelf:83"),
        )
    }

    @Test
    fun `spoken readout skip and mute actions dispatch when active and refresh notification`() {
        val service = FakeViewerService(fakeHasLiveHost = true)
        ViewerService.isRunning = true
        ViewerService.activeInstance = service
        service.lastSpokenReadoutActive = true
        service.lastSpokenReadoutMuted = false

        assertEquals(
            Service.START_NOT_STICKY,
            service.onStartCommand(FakeIntent(fakeAction = ViewerService.ACTION_SPOKEN_READOUT_SKIP), 0, 10),
        )
        assertEquals(1, service.spokenReadoutSkipCount)

        assertEquals(
            Service.START_NOT_STICKY,
            service.onStartCommand(FakeIntent(fakeAction = ViewerService.ACTION_SPOKEN_READOUT_TOGGLE_MUTE), 0, 11),
        )
        assertEquals(1, service.spokenReadoutToggleMuteCount)
        assertTrue(service.lastSpokenReadoutMuted)
        assertEquals(1, service.inPlaceNotifications.size)
    }

    @Test
    fun `background pause and stream reconnect retain MEDIA_PLAYBACK via mediaContinuityActive while stop or mute demotes`() {
        val service = FakeViewerService(fakeSdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, fakeHasMicPerm = true)
        val startIntent = FakeIntent(
            booleans = mapOf(
                ViewerService.EXTRA_ACTIVE_SESSION to true,
                ViewerService.EXTRA_MEDIA_ACTIVE to true,
                ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
            ),
            strings = mapOf(
                ViewerService.EXTRA_STATUS to "Connected",
                ViewerService.EXTRA_NOW_PLAYING to "SomaFM Groove Salad",
            ),
        )
        val _ = service.onStartCommand(startIntent, 0, 90)
        val expectedWithMedia = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        assertEquals(expectedWithMedia, service.currentFgsType)

        // Transient background pause (e.g., audio focus loss or lock-screen pause):
        // isAnyStreamActive is false, but mediaContinuityActive remains true.
        val pausedState = ParcelAudioState(
            music = StreamStatus.PAUSED,
            mediaContinuityActive = true,
        )
        assertFalse(pausedState.isAnyStreamActive)
        val mediaActiveDuringPause = resolveForegroundServiceMediaActive(
            mediaActive = pausedState.isAnyStreamActive,
            mediaContinuityActive = pausedState.mediaContinuityActive,
        )
        assertTrue(mediaActiveDuringPause)

        service.updateVoiceAndMediaInInstance(
            statusText = "Connected",
            voiceActive = false,
            mediaActive = mediaActiveDuringPause,
            nowPlaying = "SomaFM Groove Salad",
            foregroundEligible = false,
        )
        assertEquals(
            "Transient background pause must retain FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK",
            expectedWithMedia,
            service.currentFgsType,
        )
        assertEquals(listOf(expectedWithMedia), service.startedForegroundTypes)

        // Background stream reconnect / transient ERROR while ConnectionState.RECONNECTING:
        // continuity remains active, so MEDIA_PLAYBACK is still retained.
        val reconnectingErrorState = ParcelAudioState(
            music = StreamStatus.ERROR,
            mediaContinuityActive = true,
        )
        assertFalse(reconnectingErrorState.isAnyStreamActive)
        val mediaActiveDuringReconnect = resolveForegroundServiceMediaActive(
            mediaActive = reconnectingErrorState.isAnyStreamActive,
            mediaContinuityActive = reconnectingErrorState.mediaContinuityActive,
        )
        assertTrue(mediaActiveDuringReconnect)

        val reconnectSynced = reconcileForegroundServiceOnForegroundReturn(
            connectionState = ConnectionState.RECONNECTING,
            serviceRunning = ViewerService.isRunning,
            onStartService = null,
            onSync = { statusText ->
                assertTrue(
                    ViewerService.syncMediaAndVoice(
                        context = service,
                        statusText = statusText,
                        voiceActive = false,
                        mediaActive = mediaActiveDuringReconnect,
                        nowPlaying = "SomaFM Groove Salad",
                        foregroundEligible = false,
                    ),
                )
            },
        )
        assertTrue(reconnectSynced)
        assertEquals(
            "RECONNECTING handover must retain FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK",
            expectedWithMedia,
            service.currentFgsType,
        )
        assertEquals(listOf(expectedWithMedia), service.startedForegroundTypes)

        // Explicit stop, master mute, metered pause, or full disconnect clears mediaContinuityActive
        // and demotes FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK promptly while backgrounded.
        val stoppedOrMutedState = ParcelAudioState(
            music = StreamStatus.IDLE,
            mediaContinuityActive = false,
        )
        val mediaActiveAfterStop = resolveForegroundServiceMediaActive(
            mediaActive = stoppedOrMutedState.isAnyStreamActive,
            mediaContinuityActive = stoppedOrMutedState.mediaContinuityActive,
        )
        assertFalse(mediaActiveAfterStop)

        service.updateVoiceAndMediaInInstance(
            statusText = "Connected",
            voiceActive = false,
            mediaActive = mediaActiveAfterStop,
            nowPlaying = null,
            foregroundEligible = false,
        )
        assertEquals(
            "Explicit stop/mute must demote FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK to remoteMessaging",
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            service.currentFgsType,
        )
        assertEquals(0, service.currentFgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        assertEquals(
            listOf(expectedWithMedia, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING),
            service.startedForegroundTypes,
        )
    }

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "fr")
class ViewerServiceDisconnectingNotificationRobolectricTest {

    @Test
    fun `createSessionNotification renders localized disconnecting status instead of English sentinel`() {
        val context = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val expectedLocalized = context.getString(R.string.service_status_disconnecting)
        assertNotEquals(ViewerService.DISCONNECTING_STATUS, expectedLocalized)

        val notification = ViewerService.createSessionNotification(
            context = context,
            statusText = ViewerService.DISCONNECTING_STATUS,
            voiceActive = false,
            mediaActive = false,
            nowPlaying = null,
            connectionState = ConnectionState.LOGGING_OUT,
        )

        val contentText = notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        assertEquals(expectedLocalized, contentText)
    }

    @Test
    fun `startLocalGridForegroundService catches ForegroundServiceStartNotAllowedException without clearing pref`() {
        var enabledPref = true
        val statuses = mutableListOf<LocalGridStatus>()
        val rawPlatformMessage = "startForegroundService() not allowed due to mAllowStartForeground false"

        startLocalGridForegroundService(
            appInForeground = true,
            serviceRunning = false,
            currentStatus = LocalGridStatus.Stopped,
            currentLocalGridEnabled = enabledPref,
            setLocalGridEnabled = { enabledPref = it },
            setLocalGridShareable = {},
            updateStatus = { statuses += it },
            startForegroundService = { throw ForegroundServiceStartNotAllowedException(rawPlatformMessage) },
        )

        assertTrue("ForegroundServiceStartNotAllowedException must preserve localGridEnabled=true", enabledPref)
        assertEquals(
            listOf(LocalGridStatus.Starting, LocalGridStatus.Failed(LOCAL_GRID_BACKGROUND_START_MESSAGE)),
            statuses,
        )

        var originallyDisabledPref = false
        val statusesWhenDisabled = mutableListOf<LocalGridStatus>()
        startLocalGridForegroundService(
            appInForeground = true,
            serviceRunning = false,
            currentStatus = LocalGridStatus.Stopped,
            currentLocalGridEnabled = originallyDisabledPref,
            setLocalGridEnabled = { originallyDisabledPref = it },
            setLocalGridShareable = {},
            updateStatus = { statusesWhenDisabled += it },
            startForegroundService = { throw ForegroundServiceStartNotAllowedException(rawPlatformMessage) },
        )

        assertFalse(
            "ForegroundServiceStartNotAllowedException must preserve localGridEnabled=false",
            originallyDisabledPref,
        )
        assertEquals(
            listOf(LocalGridStatus.Starting, LocalGridStatus.Failed(LOCAL_GRID_BACKGROUND_START_MESSAGE)),
            statusesWhenDisabled,
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ViewerServiceColdStartHostResolutionRobolectricTest {

    private lateinit var app: TestLinkpointApp

    @Before
    fun setUp() {
        ViewerService.isRunning = false
        ViewerService.activeInstance = null
        app = ApplicationProvider.getApplicationContext()
        Prefs(app).keepWifiOn = false
    }

    @After
    fun tearDown() {
        ViewerService.isRunning = false
        ViewerService.activeInstance = null
    }

    @Test
    fun `cold ACTION_DISCONNECT leaves hostOrNull null, stops immediately without fallback timer, and skips lock allocation`() {
        assertNull(app.hostOrNull)
        val controller = Robolectric.buildService(ViewerService::class.java).create()
        try {
            val service = controller.get()
            assertFalse(service.hasLiveHost())
            assertNull(service.fallbackLockManager)

            val result = service.onStartCommand(Intent(ViewerService.ACTION_DISCONNECT), 0, 101)

            assertEquals(Service.START_NOT_STICKY, result)
            assertNull("Cold ACTION_DISCONNECT must not initialize ViewerHost", app.hostOrNull)
            assertFalse("Cold ACTION_DISCONNECT must not keep ViewerService running", ViewerService.isRunning)
            assertTrue("Cold ACTION_DISCONNECT must call stopSelf immediately", shadowOf(service).isStoppedBySelf)
            assertEquals(
                "Cold ACTION_DISCONNECT must not schedule the 5-second fallback timer",
                Duration.ZERO,
                shadowOf(Looper.getMainLooper()).nextScheduledTaskTime,
            )
            assertNull("Cold ACTION_DISCONNECT releaseLocks() must not allocate fallbackLockManager", service.fallbackLockManager)
        } finally {
            val _ = controller.destroy()
        }
        assertNull("onDestroy() must not initialize ViewerHost", app.hostOrNull)
    }

    @Test
    fun `cold media, spoken readout, and master mute actions keep hostOrNull null and stop immediately`() {
        val actions = listOf(
            ViewerService.ACTION_MEDIA_PLAY_PAUSE,
            ViewerService.ACTION_MEDIA_STOP,
            ViewerService.ACTION_SPOKEN_READOUT_SKIP,
            ViewerService.ACTION_SPOKEN_READOUT_TOGGLE_MUTE,
            ViewerService.ACTION_TOGGLE_MASTER_MUTE,
        )

        actions.forEachIndexed { index, action ->
            assertNull("Host must remain null before $action", app.hostOrNull)
            val controller = Robolectric.buildService(ViewerService::class.java).create()
            try {
                val service = controller.get()
                val result = service.onStartCommand(Intent(action), 0, 200 + index)

                assertEquals("Unexpected start result for $action", Service.START_NOT_STICKY, result)
                assertNull("Cold $action must not initialize ViewerHost", app.hostOrNull)
                assertFalse("Cold $action must leave ViewerService stopped", ViewerService.isRunning)
                assertTrue("Cold $action must call stopSelf immediately", shadowOf(service).isStoppedBySelf)
            } finally {
                val _ = controller.destroy()
            }
            assertNull("onDestroy() after $action must not initialize ViewerHost", app.hostOrNull)
        }
    }

    @Test
    fun `cold onDestroy leaves hostOrNull null and does not allocate fallbackLockManager`() {
        assertNull(app.hostOrNull)
        val controller = Robolectric.buildService(ViewerService::class.java).create()
        val service = controller.get()
        assertNull(service.fallbackLockManager)

        service.releaseLocks()
        assertNull("releaseLocks() must not lazily allocate fallbackLockManager", service.fallbackLockManager)
        assertNull(app.hostOrNull)

        val _ = controller.destroy()
        assertNull("onDestroy() must keep hostOrNull null", app.hostOrNull)
        assertNull("onDestroy() must not allocate fallbackLockManager", service.fallbackLockManager)
    }

    @Test
    fun `warm ViewerHost is resolved by hasLiveHost, LocalBinder, and ACTION_DISCONNECT`() {
        val warmHost = app.host
        val controller = Robolectric.buildService(ViewerService::class.java).create()
        try {
            val service = controller.get()
            val binder = service.onBind(null) as ViewerService.LocalBinder

            assertTrue("Warm ViewerHost must make hasLiveHost() return true", service.hasLiveHost())
            assertSame("LocalBinder must resolve the initialized ViewerHost", warmHost, binder.resolveViewerHost())
            assertEquals(warmHost.effectiveConnectionState(), service.resolveHostEffectiveConnectionState())

            val result = service.onStartCommand(Intent(ViewerService.ACTION_DISCONNECT), 0, 301)

            assertEquals(Service.START_NOT_STICKY, result)
            assertFalse("Warm ACTION_DISCONNECT must wait for async logout or fallback timer", shadowOf(service).isStoppedBySelf)
            assertTrue(
                "Warm ACTION_DISCONNECT must schedule the disconnect fallback timer",
                shadowOf(Looper.getMainLooper()).nextScheduledTaskTime > Duration.ZERO,
            )
        } finally {
            val _ = controller.destroy()
        }
    }
}
