package app.linkpoint.viewer.voice

import android.content.pm.ServiceInfo
import android.os.Build
import app.linkpoint.viewer.ViewerService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class VoiceForegroundServiceAndCallNotificationTest {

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
}
