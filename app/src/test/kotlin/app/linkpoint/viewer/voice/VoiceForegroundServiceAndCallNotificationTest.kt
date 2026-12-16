package app.linkpoint.viewer.voice

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import app.linkpoint.viewer.ViewerService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class VoiceForegroundServiceAndCallNotificationTest {

    private class FakeIntent(
        private val fakeAction: String? = null,
        private val booleanExtras: Map<String, Boolean> = emptyMap(),
        private val stringExtras: Map<String, String> = emptyMap(),
    ) : Intent() {
        override fun getAction(): String? = fakeAction

        override fun hasExtra(name: String?): Boolean = name != null && (name in booleanExtras || name in stringExtras)

        override fun getBooleanExtra(name: String?, defaultValue: Boolean): Boolean = if (name != null) booleanExtras[name] ?: defaultValue else defaultValue

        override fun getStringExtra(name: String?): String? = if (name != null) stringExtras[name] else null
    }

    private class FakeIncomingCallViewerService(
        var fakeSdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        var fakeHasMicPerm: Boolean = true,
        var fakeHasLiveHost: Boolean = true,
    ) : ViewerService() {
        data class BuiltNotificationArgs(
            val statusText: String,
            val voiceActive: Boolean,
            val mediaActive: Boolean,
            val nowPlaying: String?,
        )

        val foregroundCalls = mutableListOf<Pair<Int, Int>>()
        val inPlacePosts = mutableListOf<String>()
        val builtNotifications = mutableListOf<BuiltNotificationArgs>()
        var cancelIncomingCallCount = 0
        var stopForegroundCount = 0
        var stopSelfCount = 0
        var hostLogoutCount = 0
        var startForegroundThrower: ((Int, Int) -> Throwable?)? = null
        val loggedWarnings = mutableListOf<String>()

        override fun currentSdkInt(): Int = fakeSdkInt

        override fun hasRecordAudioPermission(): Boolean = fakeHasMicPerm

        override fun hasLiveHost(): Boolean = fakeHasLiveHost

        override fun buildNotification(
            context: Context,
            statusText: String,
            voiceActive: Boolean,
            mediaActive: Boolean,
            nowPlaying: String?,
        ): Notification {
            builtNotifications += BuiltNotificationArgs(
                statusText = statusText,
                voiceActive = voiceActive,
                mediaActive = mediaActive,
                nowPlaying = nowPlaying,
            )
            return Notification()
        }

        override fun startForegroundCompat(
            notificationId: Int,
            notification: Notification,
            fgsType: Int,
        ) {
            val err = startForegroundThrower?.invoke(notificationId, fgsType)
            if (err != null) throw err
            foregroundCalls += notificationId to fgsType
        }

        override fun stopForegroundCompat(flags: Int) {
            stopForegroundCount++
        }

        override fun postNotificationInPlace(notification: Notification) {
            inPlacePosts += lastStatusText
        }

        override fun cancelIncomingCallNotification() {
            cancelIncomingCallCount++
        }

        override fun cancelMediaNotification() = Unit

        override fun releaseMediaSession() = Unit

        override fun releaseLocks() = Unit

        override fun publishOfflinePresence() = Unit

        override fun invokeHostLogout() {
            hostLogoutCount++
        }

        override fun scheduleDisconnectFallback(delayMs: Long, action: Runnable) = Unit

        override fun cancelDisconnectFallback() = Unit

        override fun requestStopSelf(startId: Int) {
            stopSelfCount++
        }

        override fun syncWifiLock() = Unit

        override fun logWarning(message: String, error: Throwable?) {
            loggedWarnings += message
        }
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

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile
        }
        error("Repository root not found")
    }

    @Test
    fun `microphone FGS promotes on Android 14 when voice active and RECORD_AUDIO granted`() {
        val state = ViewerService.computeForegroundState(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            voiceActive = true,
            voiceConnecting = false,
            voiceMuted = false,
            voiceCallLabel = "Alice Resident",
            mediaActive = false,
            nowPlaying = null,
            statusText = null,
            hasRecordAudioPermission = true,
        )

        assertTrue(state.microphonePromoted)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            state.foregroundServiceType,
        )
        assertTrue(state.showVoiceCallActions)
        assertEquals("Mute", state.muteActionLabel)
        assertEquals("Alice Resident", state.contentTitle)
        assertEquals("Connected", state.contentText)
    }

    @Test
    fun `microphone FGS is guarded when RECORD_AUDIO permission is denied`() {
        val state = ViewerService.computeForegroundState(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            voiceActive = true,
            voiceConnecting = false,
            voiceMuted = true,
            voiceCallLabel = "Spatial Voice",
            mediaActive = false,
            nowPlaying = null,
            statusText = null,
            hasRecordAudioPermission = false,
        )

        assertFalse(state.microphonePromoted)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING, state.foregroundServiceType)
        assertEquals(0, state.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        assertTrue(state.showVoiceCallActions)
        assertEquals("Unmute", state.muteActionLabel)
        assertTrue(state.contentText.contains("Listen-only"))
    }

    @Test
    fun `microphone FGS demotes cleanly when voice call ends`() {
        val appliedTypes = mutableListOf<Int>()

        val activeType = ViewerService.resolveForegroundServiceType(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            voiceActive = true,
            mediaActive = false,
            hasRecordAudioPermission = true,
        )
        val promoted = ViewerService.applyForegroundServiceWithFallback(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            requestedFgsType = activeType,
        ) { appliedTypes += it }
        assertTrue((promoted and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0)

        val endedState = ViewerService.computeForegroundState(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            voiceActive = false,
            voiceConnecting = false,
            voiceMuted = false,
            voiceCallLabel = null,
            mediaActive = false,
            nowPlaying = null,
            statusText = "Connected",
            hasRecordAudioPermission = true,
        )
        val demoted = ViewerService.applyForegroundServiceWithFallback(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            requestedFgsType = endedState.foregroundServiceType,
        ) { appliedTypes += it }

        assertFalse(endedState.microphonePromoted)
        assertFalse(endedState.showVoiceCallActions)
        assertNull(endedState.muteActionLabel)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING, demoted)
        assertEquals(0, demoted and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        assertEquals(
            listOf(
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            ),
            appliedTypes,
        )
    }

    @Test
    fun `SecurityException on Android 14 microphone FGS falls back cleanly to non-microphone type`() {
        val startedTypes = mutableListOf<Int>()
        val requested = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE

        val applied = ViewerService.applyForegroundServiceWithFallback(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            requestedFgsType = requested,
        ) { fgsType ->
            if ((fgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0) {
                throw SecurityException("Android 14+ microphone FGS denied")
            }
            startedTypes += fgsType
        }

        val expectedFallback = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        assertEquals(expectedFallback, applied)
        assertEquals(listOf(expectedFallback), startedTypes)
    }

    @Test
    fun `action dispatcher routes Accept, Reject, Mute, and Hang Up and rejects blank Accept callId`() {
        val accepted = mutableListOf<String>()
        val rejected = mutableListOf<String?>()
        var muteToggles = 0
        var hangUps = 0
        var dismissals = 0

        val dispatcher = VoiceCallActionDispatcher(
            onAccept = { accepted += it },
            onReject = { rejected += it },
            onToggleMute = { muteToggles++ },
            onHangUp = { hangUps++ },
            onDismissIncomingNotification = { dismissals++ },
        )

        assertFalse(dispatcher.dispatch(VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL, null))
        assertFalse(dispatcher.dispatch(VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL, "   "))
        assertTrue(accepted.isEmpty())
        assertEquals(0, dismissals)

        assertTrue(dispatcher.dispatch(VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL, "call-1"))
        assertEquals(listOf("call-1"), accepted)
        assertEquals(1, dismissals)

        assertTrue(dispatcher.dispatch(VoiceCallNotifications.ACTION_REJECT_INCOMING_CALL, "call-2"))
        assertEquals(listOf("call-2"), rejected)
        assertEquals(2, dismissals)

        assertTrue(dispatcher.dispatch(VoiceCallNotifications.ACTION_TOGGLE_MUTE, null))
        assertEquals(1, muteToggles)
        assertEquals(2, dismissals)

        assertTrue(dispatcher.dispatch(VoiceCallNotifications.ACTION_HANG_UP, null))
        assertEquals(1, hangUps)
        assertEquals(2, dismissals)

        assertFalse(dispatcher.dispatch("com.example.UNKNOWN", null))
        assertFalse(dispatcher.dispatch(null, null))
    }

    @Test
    fun `AndroidManifest declares microphone FGS permissions, ViewerService type, non-exported accept trampoline, and non-exported call receiver`() {
        val manifestFile = File(repoRoot(), "app/src/main/AndroidManifest.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)

        val permissions = mutableSetOf<String>()
        val permNodes = doc.getElementsByTagName("uses-permission")
        for (i in 0 until permNodes.length) {
            val name = permNodes.item(i).attributes?.getNamedItem("android:name")?.nodeValue
            if (name != null) permissions += name
        }
        assertTrue(permissions.contains("android.permission.FOREGROUND_SERVICE"))
        assertTrue(permissions.contains("android.permission.FOREGROUND_SERVICE_MICROPHONE"))
        assertTrue(permissions.contains("android.permission.RECORD_AUDIO"))
        assertTrue(permissions.contains("android.permission.POST_NOTIFICATIONS"))

        var viewerServiceFgsTypes: String? = null
        val services = doc.getElementsByTagName("service")
        for (i in 0 until services.length) {
            val attrs = services.item(i).attributes
            if (attrs?.getNamedItem("android:name")?.nodeValue == ".ViewerService") {
                viewerServiceFgsTypes = attrs.getNamedItem("android:foregroundServiceType")?.nodeValue
            }
        }
        assertTrue(
            "ViewerService must declare microphone foregroundServiceType, found: $viewerServiceFgsTypes",
            viewerServiceFgsTypes?.split("|")?.contains("microphone") == true,
        )

        var trampolineFound = false
        var trampolineExported: String? = null
        var trampolineExcludeFromRecents: String? = null
        val activities = doc.getElementsByTagName("activity")
        for (i in 0 until activities.length) {
            val attrs = activities.item(i).attributes
            if (attrs?.getNamedItem("android:name")?.nodeValue == ".VoiceCallAcceptActivity") {
                trampolineFound = true
                trampolineExported = attrs.getNamedItem("android:exported")?.nodeValue
                trampolineExcludeFromRecents = attrs.getNamedItem("android:excludeFromRecents")?.nodeValue
            }
        }
        assertTrue("VoiceCallAcceptActivity must be declared in AndroidManifest.xml", trampolineFound)
        assertEquals("false", trampolineExported)
        assertEquals("true", trampolineExcludeFromRecents)

        var receiverFound = false
        var receiverExported: String? = null
        val receivers = doc.getElementsByTagName("receiver")
        for (i in 0 until receivers.length) {
            val attrs = receivers.item(i).attributes
            if (attrs?.getNamedItem("android:name")?.nodeValue == ".voice.VoiceCallActionReceiver") {
                receiverFound = true
                receiverExported = attrs.getNamedItem("android:exported")?.nodeValue
            }
        }
        assertTrue("VoiceCallActionReceiver must be declared in AndroidManifest.xml", receiverFound)
        assertEquals("false", receiverExported)
    }

    @Test
    fun `incoming call Accept action targets non-exported VoiceCallAcceptActivity and MainActivity ignores ACTION_ACCEPT_INCOMING_CALL`() {
        val notifSrc = File(
            repoRoot(),
            "app/src/main/kotlin/app/linkpoint/viewer/voice/VoiceCallNotifications.kt",
        ).readText()
        val mainActivitySrc = File(
            repoRoot(),
            "app/src/main/kotlin/app/linkpoint/viewer/MainActivity.kt",
        ).readText()
        val serviceSrc = File(
            repoRoot(),
            "app/src/main/kotlin/app/linkpoint/viewer/ViewerService.kt",
        ).readText()

        val acceptFn = notifSrc.substringAfter("fun acceptIncomingCallPendingIntent(")
            .substringBefore("fun actionBroadcastPendingIntent(")
        assertTrue(
            "Accept PendingIntent must target VoiceCallAcceptActivity",
            acceptFn.contains("Intent(context, VoiceCallAcceptActivity::class.java)"),
        )
        assertFalse(
            "Accept PendingIntent must not target exported MainActivity",
            acceptFn.contains("MainActivity::class.java"),
        )
        assertTrue("Accept PendingIntent must require non-blank callId", acceptFn.contains("callId: String,"))
        assertTrue("Accept PendingIntent must set ACTION_ACCEPT_INCOMING_CALL", acceptFn.contains("action = ACTION_ACCEPT_INCOMING_CALL"))
        assertTrue("Accept PendingIntent must attach EXTRA_CALL_ID", acceptFn.contains("putExtra(EXTRA_CALL_ID, normalizedCallId)"))
        assertTrue(
            "Accept PendingIntent must use SINGLE_TOP | CLEAR_TOP",
            acceptFn.contains("Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP"),
        )
        assertTrue("Accept PendingIntent must use PendingIntent.getActivity", acceptFn.contains("PendingIntent.getActivity("))

        assertFalse(
            "Exported MainActivity must not handle ACTION_ACCEPT_INCOMING_CALL",
            mainActivitySrc.contains("ACTION_ACCEPT_INCOMING_CALL"),
        )

        val buildIncomingFn = notifSrc.substringAfter("fun buildIncomingCallNotification(")
            .substringBefore("fun showIncomingCall(")
        assertTrue("Incoming call Accept action must use acceptIncomingCallPendingIntent", buildIncomingFn.contains("acceptIncomingCallPendingIntent("))
        assertTrue("Incoming call Reject action must remain on actionBroadcastPendingIntent", buildIncomingFn.contains("ACTION_REJECT_INCOMING_CALL"))
        assertTrue("Active call Mute action must remain on actionBroadcastPendingIntent", serviceSrc.contains("actionBroadcastPendingIntent(context, VoiceCallNotifications.ACTION_TOGGLE_MUTE)"))
        assertTrue("Active call Hang Up action must remain on actionBroadcastPendingIntent", serviceSrc.contains("actionBroadcastPendingIntent(context, VoiceCallNotifications.ACTION_HANG_UP)"))
    }

    @Test
    fun `voice call accept coordinator ensures foreground eligibility before accepting on cold and warm starts and rejects blank callIds`() {
        val events = mutableListOf<String>()
        val tracker = app.linkpoint.viewer.SessionLifecycleTracker(
            initialVisibleCount = 0,
            onTransition = { visible -> events += "foreground:$visible" },
        )
        val coordinator = app.linkpoint.viewer.IncomingVoiceCallAcceptCoordinator(
            dismissIncomingNotification = { callId -> events += "dismiss:$callId" },
            openVoiceCallUi = { events += "open_ui" },
            acceptIncomingVoiceCall = { callId ->
                assertTrue("appInForeground must be true before accepting voice call", tracker.appInForeground.value)
                events += "accept:$callId"
            },
        )

        // Null and blank callIds are rejected without dismissing notification or opening UI.
        assertFalse(coordinator.onAcceptIntent(null))
        assertFalse(coordinator.onAcceptIntent(""))
        assertFalse(coordinator.onAcceptIntent("   "))
        assertTrue(events.isEmpty())

        // Cold start: onCreate handles ACTION_ACCEPT_INCOMING_CALL before onStart.
        assertTrue(coordinator.onAcceptIntent("call-cold"))
        assertEquals(listOf("dismiss:call-cold", "open_ui"), events)

        // onStart runs host.onActivityStarted() first, then coordinator.onActivityStarted().
        tracker.onActivityStarted()
        coordinator.onActivityStarted()
        assertEquals(listOf("dismiss:call-cold", "open_ui", "foreground:true", "accept:call-cold"), events)

        // Warm start while already in foreground: onNewIntent accepts immediately.
        events.clear()
        assertTrue(coordinator.onAcceptIntent("call-warm"))
        assertEquals(listOf("dismiss:call-warm", "open_ui", "accept:call-warm"), events)

        // Backgrounded warm start: onStop -> onNewIntent before onStart -> onStart.
        events.clear()
        coordinator.onActivityStopped()
        tracker.onActivityStopped()
        assertTrue(coordinator.onAcceptIntent("call-bg"))
        assertEquals(listOf("foreground:false", "dismiss:call-bg", "open_ui"), events)

        tracker.onActivityStarted()
        coordinator.onActivityStarted()
        assertEquals(listOf("foreground:false", "dismiss:call-bg", "open_ui", "foreground:true", "accept:call-bg"), events)

        // Subsequent start must not replay already-consumed accept.
        events.clear()
        coordinator.onActivityStarted()
        assertTrue(events.isEmpty())
    }

    @Test
    fun `matchesIncomingCallForAccept requires non-blank exact match`() {
        assertTrue(app.linkpoint.viewer.matchesIncomingCallForAccept("call-1", "call-1"))
        assertTrue(app.linkpoint.viewer.matchesIncomingCallForAccept(" call-1 ", "call-1"))
        assertFalse(app.linkpoint.viewer.matchesIncomingCallForAccept(null, "call-1"))
        assertFalse(app.linkpoint.viewer.matchesIncomingCallForAccept("", "call-1"))
        assertFalse(app.linkpoint.viewer.matchesIncomingCallForAccept("   ", "call-1"))
        assertFalse(app.linkpoint.viewer.matchesIncomingCallForAccept("call-2", "call-1"))
        assertFalse(app.linkpoint.viewer.matchesIncomingCallForAccept("call-1", null))
        assertFalse(app.linkpoint.viewer.matchesIncomingCallForAccept(null, null))
    }

    @Test
    fun `voice call channel migration retires legacy voice_incoming_call and uses voice_incoming_call_v2 with CallStyle and FLAG_INSISTENT`() {
        assertEquals("voice_incoming_call_v2", VoiceCallNotifications.CHANNEL_INCOMING_CALL)
        assertEquals("voice_incoming_call", VoiceCallNotifications.LEGACY_CHANNEL_INCOMING_CALL)

        val steps = mutableListOf<String>()
        registerVoiceCallChannels(
            deleteLegacyChannel = { id -> steps += "delete:$id" },
            createIncomingChannel = { steps += "create:${VoiceCallNotifications.CHANNEL_INCOMING_CALL}" },
            createActiveChannel = { steps += "create:${VoiceCallNotifications.CHANNEL_ACTIVE_CALL}" },
        )
        assertEquals(
            listOf(
                "delete:voice_incoming_call",
                "create:voice_incoming_call_v2",
                "create:voice_active_call",
            ),
            steps,
        )

        // OEM deleteNotificationChannel failure must not prevent creating the new channels.
        val fallbackSteps = mutableListOf<String>()
        registerVoiceCallChannels(
            deleteLegacyChannel = { throw IllegalStateException("OEM channel deletion error") },
            createIncomingChannel = { fallbackSteps += "create:incoming" },
            createActiveChannel = { fallbackSteps += "create:active" },
        )
        assertEquals(listOf("create:incoming", "create:active"), fallbackSteps)

        val notifSrc = File(
            repoRoot(),
            "app/src/main/kotlin/app/linkpoint/viewer/voice/VoiceCallNotifications.kt",
        ).readText()
        val ensureFn = notifSrc.substringAfter("fun ensureChannels(")
            .substringBefore("fun canPostNotifications(")
        assertTrue("ensureChannels must use TYPE_RINGTONE", ensureFn.contains("RingtoneManager.TYPE_RINGTONE"))
        assertTrue(
            "ensureChannels must set USAGE_NOTIFICATION_RINGTONE",
            ensureFn.contains("AudioAttributes.USAGE_NOTIFICATION_RINGTONE"),
        )
        assertTrue(
            "ensureChannels must set CONTENT_TYPE_SONIFICATION",
            ensureFn.contains("AudioAttributes.CONTENT_TYPE_SONIFICATION"),
        )
        assertTrue("ensureChannels must enable vibration", ensureFn.contains("enableVibration(true)"))
        assertTrue("ensureChannels must set VISIBILITY_PUBLIC", ensureFn.contains("Notification.VISIBILITY_PUBLIC"))

        val buildIncomingFn = notifSrc.substringAfter("fun buildIncomingCallNotification(")
            .substringBefore("fun showIncomingCall(")
        assertTrue(
            "buildIncomingCallNotification must apply CallStyle.forIncomingCall",
            buildIncomingFn.contains("NotificationCompat.CallStyle.forIncomingCall("),
        )
        assertTrue(
            "buildIncomingCallNotification must set Notification.FLAG_INSISTENT",
            buildIncomingFn.contains("Notification.FLAG_INSISTENT"),
        )

        val manifestFile = File(repoRoot(), "app/src/main/AndroidManifest.xml")
        val manifestText = manifestFile.readText()
        assertFalse(
            "AndroidManifest must not declare USE_FULL_SCREEN_INTENT",
            manifestText.contains("USE_FULL_SCREEN_INTENT"),
        )
    }

    @Test
    fun `ViewerService hosts incoming CallStyle with currentFgsType and restores session notification on dismissal`() {
        val service = FakeIncomingCallViewerService()
        service.currentFgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        ViewerService.isRunning = true
        ViewerService.activeInstance = service

        val hosted = ViewerService.showIncomingCallNotification(Notification())
        assertTrue("Running ViewerService must host incoming CallStyle notification", hosted)
        assertTrue(service.incomingCallRinging)
        assertEquals(
            listOf(
                VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL to ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            ),
            service.foregroundCalls,
        )
        val hostedType = service.foregroundCalls.single().second
        assertEquals(0, hostedType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        assertEquals(0, hostedType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)

        // Routine status and non-voice sync updates must not overwrite the ringing call.
        assertTrue(
            ViewerService.updateNotification(
                context = service,
                statusText = "Region updated",
            ),
        )
        assertTrue(
            ViewerService.syncMediaAndVoice(
                context = service,
                statusText = "Connected",
                voiceActive = false,
                mediaActive = false,
                nowPlaying = null,
                foregroundEligible = false,
            ),
        )
        assertTrue(service.incomingCallRinging)
        assertTrue("Routine updates must not post in-place session notification while ringing", service.inPlacePosts.isEmpty())
        assertEquals(1, service.foregroundCalls.size)

        // Dismissing restores NOTIFICATION_ID with currentFgsType and cancels NOTIFICATION_ID_INCOMING_CALL.
        assertTrue(ViewerService.dismissIncomingCallNotification())
        assertFalse(service.incomingCallRinging)
        assertEquals(1, service.cancelIncomingCallCount)
        assertEquals(
            listOf(
                VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL to ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
                ViewerService.NOTIFICATION_ID to ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            ),
            service.foregroundCalls,
        )

        // Second dismiss is a clean no-op.
        assertFalse(ViewerService.dismissIncomingCallNotification())
        assertEquals(2, service.foregroundCalls.size)
    }

    @Test
    fun `ViewerService incoming call hosting returns false when unavailable or startForeground throws`() {
        // Not running / no active instance -> false.
        assertFalse(ViewerService.showIncomingCallNotification(Notification()))

        val service = FakeIncomingCallViewerService()
        service.currentFgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        service.startForegroundThrower = { _, _ -> IllegalArgumentException("CallStyle rejected") }
        ViewerService.isRunning = true
        ViewerService.activeInstance = service

        assertFalse(ViewerService.showIncomingCallNotification(Notification()))
        assertFalse(service.incomingCallRinging)
        assertTrue(service.loggedWarnings.isNotEmpty())
    }

    @Test
    fun `ViewerService preserves incomingCallRinging on syncMediaAndVoice with voiceActive and clears on disconnect and timeout`() {
        // Case 1: voiceActive sync arrives while backgrounded and ringing (e.g. spatial voice already active).
        val service1 = FakeIncomingCallViewerService()
        service1.currentFgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        ViewerService.isRunning = true
        ViewerService.activeInstance = service1
        assertTrue(ViewerService.showIncomingCallNotification(Notification()))

        assertTrue(
            ViewerService.syncMediaAndVoice(
                context = service1,
                statusText = "Connected · Voice active",
                voiceActive = true,
                mediaActive = true,
                nowPlaying = "Parcel Radio",
                foregroundEligible = false,
                voiceMuted = true,
                voiceCallLabel = "Spatial Voice",
            ),
        )
        assertTrue(service1.incomingCallRinging)
        assertEquals(0, service1.cancelIncomingCallCount)
        assertTrue(service1.inPlacePosts.isEmpty())
        assertEquals(
            listOf(
                VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL to ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            ),
            service1.foregroundCalls,
        )
        assertEquals("Connected · Voice active", service1.lastStatusText)
        assertTrue(service1.lastVoiceActive)
        assertTrue(service1.lastVoiceMuted)
        assertEquals("Spatial Voice", service1.lastVoiceCallLabel)
        assertTrue(service1.lastMediaActive)
        assertEquals("Parcel Radio", service1.lastNowPlaying)

        // Explicit dismissal restores NOTIFICATION_ID with the latest cached state.
        assertTrue(ViewerService.dismissIncomingCallNotification())
        assertFalse(service1.incomingCallRinging)
        assertEquals(1, service1.cancelIncomingCallCount)
        assertEquals(
            ViewerService.NOTIFICATION_ID to ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            service1.foregroundCalls.last(),
        )
        assertEquals(
            FakeIncomingCallViewerService.BuiltNotificationArgs(
                statusText = "Connected · Voice active",
                voiceActive = true,
                mediaActive = true,
                nowPlaying = "Parcel Radio",
            ),
            service1.builtNotifications.last(),
        )

        // Case 2: ACTION_DISCONNECT arrives while ringing.
        val service2 = FakeIncomingCallViewerService(fakeHasLiveHost = true)
        service2.currentFgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        ViewerService.isRunning = true
        ViewerService.activeInstance = service2
        assertTrue(ViewerService.showIncomingCallNotification(Notification()))

        val _ = service2.onStartCommand(FakeIntent(ViewerService.ACTION_DISCONNECT), 0, 1)
        assertFalse(service2.incomingCallRinging)
        assertEquals(1, service2.cancelIncomingCallCount)
        assertEquals(
            ViewerService.NOTIFICATION_ID to ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            service2.foregroundCalls.last(),
        )
        assertEquals(1, service2.hostLogoutCount)

        // Case 3: onTimeout stops service while ringing.
        val service3 = FakeIncomingCallViewerService()
        service3.currentFgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        ViewerService.isRunning = true
        ViewerService.activeInstance = service3
        assertTrue(ViewerService.showIncomingCallNotification(Notification()))

        service3.onTimeout(startId = 7, fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        assertFalse(service3.incomingCallRinging)
        assertEquals(1, service3.cancelIncomingCallCount)
        assertEquals(1, service3.stopForegroundCount)
        assertEquals(1, service3.stopSelfCount)
    }

    @Test
    fun `ViewerService preserves incomingCallRinging across syncMediaAndVoice, updateNotification, and onStartCommand with voiceActive`() {
        val service = FakeIncomingCallViewerService()
        val fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        service.currentFgsType = fgsType
        ViewerService.isRunning = true
        ViewerService.activeInstance = service
        assertTrue(ViewerService.showIncomingCallNotification(Notification()))

        // 1. syncMediaAndVoice with voiceActive = true and foregroundEligible = true keeps 4101 ringing.
        assertTrue(
            ViewerService.syncMediaAndVoice(
                context = service,
                statusText = "Spatial voice live",
                voiceActive = true,
                mediaActive = true,
                nowPlaying = "Ambient Stream",
                foregroundEligible = true,
                masterMuted = false,
                voiceConnecting = false,
                voiceMuted = false,
                voiceCallLabel = "Spatial Voice",
            ),
        )
        assertTrue(service.incomingCallRinging)
        assertEquals(0, service.cancelIncomingCallCount)
        assertEquals(1, service.foregroundCalls.size)
        assertTrue(service.inPlacePosts.isEmpty())
        assertEquals("Spatial voice live", service.lastStatusText)
        assertTrue(service.lastVoiceActive)
        assertTrue(service.lastMediaActive)
        assertEquals("Ambient Stream", service.lastNowPlaying)

        // 2. updateNotification with voiceActive = true keeps 4101 ringing and caches new fields.
        assertTrue(
            ViewerService.updateNotification(
                context = service,
                statusText = "Parcel changed",
                voiceActive = true,
                mediaActive = false,
                clearNowPlaying = true,
                voiceMuted = true,
                voiceCallLabel = "Spatial Voice",
            ),
        )
        assertTrue(service.incomingCallRinging)
        assertEquals(0, service.cancelIncomingCallCount)
        assertEquals(1, service.foregroundCalls.size)
        assertTrue(service.inPlacePosts.isEmpty())
        assertEquals("Parcel changed", service.lastStatusText)
        assertTrue(service.lastVoiceActive)
        assertTrue(service.lastVoiceMuted)
        assertFalse(service.lastMediaActive)
        assertNull(service.lastNowPlaying)

        // 3. onStartCommand sync intent with voiceActive = true keeps 4101 ringing and updates cached fields.
        val startResult = service.onStartCommand(
            FakeIntent(
                booleanExtras = mapOf(
                    ViewerService.EXTRA_ACTIVE_SESSION to true,
                    ViewerService.EXTRA_VOICE_ACTIVE to true,
                    ViewerService.EXTRA_VOICE_MUTED to false,
                    ViewerService.EXTRA_MEDIA_ACTIVE to true,
                    ViewerService.EXTRA_FOREGROUND_ELIGIBLE to true,
                ),
                stringExtras = mapOf(
                    ViewerService.EXTRA_STATUS to "Region sync",
                    ViewerService.EXTRA_VOICE_CALL_LABEL to "Region Voice",
                    ViewerService.EXTRA_NOW_PLAYING to "Club Stream",
                ),
            ),
            0,
            2,
        )
        assertEquals(android.app.Service.START_NOT_STICKY, startResult)
        assertTrue(service.incomingCallRinging)
        assertEquals(0, service.cancelIncomingCallCount)
        assertEquals(1, service.foregroundCalls.size)
        assertTrue(service.inPlacePosts.isEmpty())
        assertEquals("Region sync", service.lastStatusText)
        assertTrue(service.lastVoiceActive)
        assertFalse(service.lastVoiceMuted)
        assertEquals("Region Voice", service.lastVoiceCallLabel)
        assertTrue(service.lastMediaActive)
        assertEquals("Club Stream", service.lastNowPlaying)

        // 4. Subsequent drop of voiceActive/mediaActive to false while ringing updates cached fields.
        assertTrue(
            ViewerService.syncMediaAndVoice(
                context = service,
                statusText = "Connected",
                voiceActive = false,
                mediaActive = false,
                nowPlaying = null,
                foregroundEligible = false,
            ),
        )
        assertTrue(service.incomingCallRinging)
        assertEquals(0, service.cancelIncomingCallCount)
        assertEquals(1, service.foregroundCalls.size)

        // 5. Explicit dismissal restores NOTIFICATION_ID with the latest cached state.
        assertTrue(ViewerService.dismissIncomingCallNotification())
        assertFalse(service.incomingCallRinging)
        assertEquals(1, service.cancelIncomingCallCount)
        assertEquals(
            listOf(
                VoiceCallNotifications.NOTIFICATION_ID_INCOMING_CALL to fgsType,
                ViewerService.NOTIFICATION_ID to fgsType,
            ),
            service.foregroundCalls,
        )
        assertEquals(
            FakeIncomingCallViewerService.BuiltNotificationArgs(
                statusText = "Connected",
                voiceActive = false,
                mediaActive = false,
                nowPlaying = null,
            ),
            service.builtNotifications.last(),
        )
    }

    @Test
    fun `VoiceCallNotifications routes through ViewerService first and falls back to non-CallStyle notification`() {
        val events = mutableListOf<String>()

        // Service available and accepts CallStyle -> does not build or post fallback.
        val hostedResult = VoiceCallNotifications.routeIncomingCallNotification(
            isServiceAvailable = { true },
            buildCallStyle = {
                events += "buildCallStyle"
                Notification()
            },
            showInService = {
                events += "showInService"
                true
            },
            buildFallback = {
                events += "buildFallback"
                Notification()
            },
            postFallback = {
                events += "postFallback"
                true
            },
        )
        assertTrue(hostedResult)
        assertEquals(listOf("buildCallStyle", "showInService"), events)

        // Service unavailable -> directly builds and posts non-CallStyle fallback.
        events.clear()
        val unavailableResult = VoiceCallNotifications.routeIncomingCallNotification(
            isServiceAvailable = { false },
            buildCallStyle = {
                events += "buildCallStyle"
                Notification()
            },
            showInService = {
                events += "showInService"
                true
            },
            buildFallback = {
                events += "buildFallback"
                Notification()
            },
            postFallback = {
                events += "postFallback"
                true
            },
        )
        assertTrue(unavailableResult)
        assertEquals(listOf("buildFallback", "postFallback"), events)

        // Service rejects CallStyle -> falls back to non-CallStyle notification.
        events.clear()
        val rejectedResult = VoiceCallNotifications.routeIncomingCallNotification(
            isServiceAvailable = { true },
            buildCallStyle = {
                events += "buildCallStyle"
                Notification()
            },
            showInService = {
                events += "showInService"
                false
            },
            buildFallback = {
                events += "buildFallback"
                Notification()
            },
            postFallback = {
                events += "postFallback"
                true
            },
        )
        assertTrue(rejectedResult)
        assertEquals(listOf("buildCallStyle", "showInService", "buildFallback", "postFallback"), events)

        // Verify fallback builder, dismissal order, and ViewerHost failure logging contracts.
        val notifSrc = File(
            repoRoot(),
            "app/src/main/kotlin/app/linkpoint/viewer/voice/VoiceCallNotifications.kt",
        ).readText()
        val fallbackFn = notifSrc.substringAfter("fun buildIncomingCallFallbackNotification(")
            .substringBefore("internal fun routeIncomingCallNotification(")
        assertTrue("Fallback must use versioned incomingCallChannelId", fallbackFn.contains("incomingCallChannelId("))
        assertTrue("Fallback must set CATEGORY_CALL", fallbackFn.contains("NotificationCompat.CATEGORY_CALL"))
        assertTrue("Fallback must set PRIORITY_HIGH", fallbackFn.contains("NotificationCompat.PRIORITY_HIGH"))
        assertTrue("Fallback must set FLAG_INSISTENT", fallbackFn.contains("Notification.FLAG_INSISTENT"))
        assertTrue("Fallback must add Accept action", fallbackFn.contains("acceptIncomingCallPendingIntent("))
        assertTrue("Fallback must add Decline action", fallbackFn.contains("ACTION_REJECT_INCOMING_CALL"))
        assertFalse("Fallback must not apply CallStyle", fallbackFn.contains("CallStyle"))

        val dismissFn = notifSrc.substringAfter("fun dismissIncomingCall(")
            .substringBefore("fun buildIncomingCallFallbackNotification(")
        val serviceDismissIdx = dismissFn.indexOf("ViewerService.dismissIncomingCallNotification()")
        val nmCancelIdx = dismissFn.indexOf("nm.cancel(NOTIFICATION_ID_INCOMING_CALL)")
        assertTrue("dismissIncomingCall must call ViewerService.dismissIncomingCallNotification()", serviceDismissIdx >= 0)
        assertTrue("dismissIncomingCall must cancel NOTIFICATION_ID_INCOMING_CALL", nmCancelIdx >= 0)
        assertTrue(
            "dismissIncomingCall must call ViewerService.dismissIncomingCallNotification() before nm.cancel",
            serviceDismissIdx < nmCancelIdx,
        )

        val viewerHostSrc = File(
            repoRoot(),
            "app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt",
        ).readText()
        val bgBranch = viewerHostSrc.substringAfter("IncomingCallAlertMode.BACKGROUND_NOTIFICATION -> {")
            .substringBefore("IncomingCallAlertMode.NONE -> {")
        assertTrue("ViewerHost must capture showIncomingCall result", bgBranch.contains("val posted = VoiceCallNotifications.showIncomingCall("))
        assertTrue("ViewerHost must log a warning when posting fails", bgBranch.contains("Log.w("))
    }

    @Test
    fun `VoiceCallNotifications logs warning when incoming call hosting and fallback both fail`() {
        val warnings = mutableListOf<Pair<String, Throwable?>>()

        val exceptionFallbackResult = VoiceCallNotifications.routeIncomingCallNotification(
            isServiceAvailable = { true },
            buildCallStyle = { Notification() },
            showInService = { throw IllegalArgumentException("CallStyle rejected") },
            buildFallback = { Notification() },
            postFallback = { true },
            logWarning = { message, error -> warnings += message to error },
        )
        assertTrue(exceptionFallbackResult)
        assertEquals(1, warnings.size)
        assertTrue(warnings.single().second is IllegalArgumentException)

        warnings.clear()
        val dualFailureByException = VoiceCallNotifications.routeIncomingCallNotification(
            isServiceAvailable = { false },
            buildCallStyle = { Notification() },
            showInService = { true },
            buildFallback = { Notification() },
            postFallback = { throw SecurityException("Notifications blocked") },
            logWarning = { message, error -> warnings += message to error },
        )
        assertFalse(dualFailureByException)
        assertEquals(1, warnings.size)
        assertTrue(warnings.single().second is SecurityException)

        warnings.clear()
        val dualFailureByReturnFalse = VoiceCallNotifications.routeIncomingCallNotification(
            isServiceAvailable = { false },
            buildCallStyle = { Notification() },
            showInService = { true },
            buildFallback = { Notification() },
            postFallback = { false },
            logWarning = { message, error -> warnings += message to error },
        )
        assertFalse(dualFailureByReturnFalse)
        assertEquals(1, warnings.size)
        assertNull(warnings.single().second)
    }

    @Test
    fun `action dispatcher routes ACTION_TOGGLE_SPEAKER and computeForegroundState updates speaker label`() {
        var speakerToggles = 0
        val dispatcher = VoiceCallActionDispatcher(
            onAccept = {},
            onReject = {},
            onToggleMute = {},
            onToggleSpeaker = { speakerToggles++ },
            onHangUp = {},
            onDismissIncomingNotification = {},
        )

        assertTrue(dispatcher.dispatch(VoiceCallNotifications.ACTION_TOGGLE_SPEAKER, callId = null))
        assertEquals(1, speakerToggles)

        val earpieceState = ViewerService.computeForegroundState(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            voiceActive = true,
            voiceConnecting = false,
            voiceMuted = false,
            voiceSpeakerOn = false,
            voiceCallLabel = "Spatial Voice",
            mediaActive = false,
            nowPlaying = null,
            statusText = null,
            hasRecordAudioPermission = true,
        )
        assertEquals("Speaker", earpieceState.speakerActionLabel)

        val speakerState = ViewerService.computeForegroundState(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            voiceActive = true,
            voiceConnecting = false,
            voiceMuted = false,
            voiceSpeakerOn = true,
            voiceCallLabel = "Spatial Voice",
            mediaActive = false,
            nowPlaying = null,
            statusText = null,
            hasRecordAudioPermission = true,
        )
        assertEquals("Earpiece", speakerState.speakerActionLabel)

        val inactiveState = ViewerService.computeForegroundState(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            voiceActive = false,
            voiceConnecting = false,
            voiceMuted = false,
            voiceSpeakerOn = true,
            voiceCallLabel = null,
            mediaActive = false,
            nowPlaying = null,
            statusText = "Connected",
            hasRecordAudioPermission = true,
        )
        assertNull(inactiveState.speakerActionLabel)
    }
}
