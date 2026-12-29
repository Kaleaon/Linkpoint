package app.linkpoint.viewer.voice

import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.MissedVoiceCallCallbackCoordinator
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.VoiceCallAcceptActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class VoiceCallAcceptTrampolineRobolectricTest {

    private fun ringingCall(callId: String = "call-123"): IncomingVoiceCall = IncomingVoiceCall(
        callId = callId,
        sessionId = UUID.randomUUID(),
        callerId = UUID.randomUUID(),
        callerName = "Alice Resident",
        sessionName = "Alice Resident",
        isGroupCall = false,
    )

    @Test
    fun mainActivityIgnoresExternalActionAcceptIncomingCall() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val call = ringingCall("call-protected")
        app.host.session.voice.onIncomingCallInvite(call)

        val spoofedIntent = Intent(app, MainActivity::class.java).apply {
            action = VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL
            putExtra(VoiceCallNotifications.EXTRA_CALL_ID, call.callId)
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, spoofedIntent).setup()
        try {
            assertEquals(
                "MainActivity must not accept incoming voice calls from ACTION_ACCEPT_INCOMING_CALL",
                call.callId,
                app.host.session.voice.incomingCall.value?.callId,
            )
        } finally {
            val _ = controller.pause().stop().destroy()
            val _ = app.host.session.voice.rejectIncomingCall(call.callId)
        }
    }

    @Test
    fun trampolineAcceptsMatchingCallAfterEnteringForegroundAndOpensVoiceUi() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val call = ringingCall("call-valid")
        app.host.session.voice.onIncomingCallInvite(call)

        val acceptIntent = Intent(app, VoiceCallAcceptActivity::class.java).apply {
            action = VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL
            putExtra(VoiceCallNotifications.EXTRA_CALL_ID, call.callId)
        }
        val controller = Robolectric.buildActivity(VoiceCallAcceptActivity::class.java, acceptIntent)
        val activity = controller.create().get()
        // Before onStart, trampoline has not yet entered foreground or consumed the ringing call.
        assertEquals(call.callId, app.host.session.voice.incomingCall.value?.callId)

        val _ = controller.start()
        try {
            assertTrue(activity.isFinishing)
            val nextIntent = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Trampoline must launch MainActivity for Voice UI", nextIntent)
            assertEquals(MainActivity::class.java.name, nextIntent.component?.className)
            assertEquals(VoiceCallNotifications.ACTION_OPEN_VOICE_UI, nextIntent.action)
            assertEquals("WORLD", app.host.activeAppTab.value)
        } finally {
            val _ = controller.stop().destroy()
            val _ = app.host.session.voice.rejectIncomingCall(call.callId)
        }
    }

    @Test
    fun trampolineRejectsMissingOrMismatchedCallIdWithoutDisturbingRingingCall() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val call = ringingCall("call-active")
        app.host.session.voice.onIncomingCallInvite(call)

        try {
            // Missing callId finishes immediately in onCreate and leaves ringing call untouched.
            val missingIdIntent = Intent(app, VoiceCallAcceptActivity::class.java).apply {
                action = VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL
            }
            val missingController = Robolectric.buildActivity(VoiceCallAcceptActivity::class.java, missingIdIntent)
            val missingActivity = missingController.create().get()
            assertTrue(missingActivity.isFinishing)
            assertNull(Shadows.shadowOf(missingActivity).nextStartedActivity)
            assertEquals(call.callId, app.host.session.voice.incomingCall.value?.callId)
            val _ = missingController.destroy()

            // Mismatched callId does not accept the active ringing call.
            val mismatchIntent = Intent(app, VoiceCallAcceptActivity::class.java).apply {
                action = VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL
                putExtra(VoiceCallNotifications.EXTRA_CALL_ID, "call-other")
            }
            val mismatchController = Robolectric.buildActivity(VoiceCallAcceptActivity::class.java, mismatchIntent)
            val _ = mismatchController.create().start().stop().destroy()
            assertEquals(call.callId, app.host.session.voice.incomingCall.value?.callId)
        } finally {
            val _ = app.host.session.voice.rejectIncomingCall(call.callId)
        }
    }

    @Test
    fun trampolineHandlesTimedOutCallCleanlyByOpeningVoiceUiWithoutThrowing() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertNull(app.host.session.voice.incomingCall.value)

        val timedOutIntent = Intent(app, VoiceCallAcceptActivity::class.java).apply {
            action = VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL
            putExtra(VoiceCallNotifications.EXTRA_CALL_ID, "call-timed-out")
        }
        val controller = Robolectric.buildActivity(VoiceCallAcceptActivity::class.java, timedOutIntent)
        val activity = controller.create().start().get()
        try {
            assertTrue(activity.isFinishing)
            val nextIntent = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Timed-out accept must still open Voice UI", nextIntent)
            assertEquals(MainActivity::class.java.name, nextIntent.component?.className)
            assertEquals(VoiceCallNotifications.ACTION_OPEN_VOICE_UI, nextIntent.action)
            assertEquals("WORLD", app.host.activeAppTab.value)
        } finally {
            val _ = controller.stop().destroy()
        }
    }

    @Test
    fun acceptPendingIntentRequiresNonBlankCallIdAndTargetsTrampoline() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val pendingIntent = VoiceCallNotifications.acceptIncomingCallPendingIntent(app, "call-42")
        val savedIntent = Shadows.shadowOf(pendingIntent).savedIntent
        assertEquals(VoiceCallAcceptActivity::class.java.name, savedIntent.component?.className)
        assertEquals(VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL, savedIntent.action)
        assertEquals("call-42", savedIntent.getStringExtra(VoiceCallNotifications.EXTRA_CALL_ID))

        var threw = false
        try {
            val _ = VoiceCallNotifications.acceptIncomingCallPendingIntent(app, "   ")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Blank callId must be rejected by acceptIncomingCallPendingIntent", threw)
    }

    @Test
    fun mainActivityIgnoresExternalActionCallBackMissedCall() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val call = ringingCall("missed-protected")
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val notifId = VoiceCallNotifications.missedCallNotificationId(call.sessionId.toString())
        nm.notify(notifId, VoiceCallNotifications.buildMissedCallNotification(app, call))
        app.host.activeAppTab.value = "CHAT"

        val spoofedIntent = Intent(app, MainActivity::class.java).apply {
            action = VoiceCallNotifications.ACTION_CALL_BACK_MISSED_CALL
            putExtra(VoiceCallNotifications.EXTRA_VOICE_SESSION_ID, call.sessionId.toString())
            putExtra(VoiceCallNotifications.EXTRA_VOICE_CALLER_ID, call.callerId.toString())
            putExtra(VoiceCallNotifications.EXTRA_VOICE_CALL_LABEL, call.label)
            putExtra(VoiceCallNotifications.EXTRA_VOICE_IS_GROUP_CALL, call.isGroupCall)
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, spoofedIntent).setup()
        try {
            assertEquals(
                "MainActivity must not open Voice UI or invoke callback for external ACTION_CALL_BACK_MISSED_CALL",
                "CHAT",
                app.host.activeAppTab.value,
            )
            assertNotNull(
                "MainActivity must not dismiss missed-call notification on external ACTION_CALL_BACK_MISSED_CALL",
                Shadows.shadowOf(nm).getNotification(notifId),
            )
        } finally {
            nm.cancel(notifId)
            val _ = controller.pause().stop().destroy()
        }
    }

    @Test
    fun callBackMissedCallPendingIntentTargetsTrampoline() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val call = ringingCall("missed-42")
        val pendingIntent = VoiceCallNotifications.callBackMissedCallPendingIntent(app, call)
        val savedIntent = Shadows.shadowOf(pendingIntent).savedIntent
        assertEquals(VoiceCallAcceptActivity::class.java.name, savedIntent.component?.className)
        assertEquals(VoiceCallNotifications.ACTION_CALL_BACK_MISSED_CALL, savedIntent.action)
        assertEquals(call.sessionId.toString(), savedIntent.getStringExtra(VoiceCallNotifications.EXTRA_VOICE_SESSION_ID))
        assertEquals(call.callerId.toString(), savedIntent.getStringExtra(VoiceCallNotifications.EXTRA_VOICE_CALLER_ID))
        assertEquals(call.label, savedIntent.getStringExtra(VoiceCallNotifications.EXTRA_VOICE_CALL_LABEL))
        assertEquals(call.isGroupCall, savedIntent.getBooleanExtra(VoiceCallNotifications.EXTRA_VOICE_IS_GROUP_CALL, true))
    }

    @Test
    fun trampolineDispatchesMissedCallCallbackAfterEnteringForegroundAndOpensVoiceUi() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val call = ringingCall("missed-valid")
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val notifId = VoiceCallNotifications.missedCallNotificationId(call.sessionId.toString())
        nm.notify(notifId, VoiceCallNotifications.buildMissedCallNotification(app, call))
        app.host.activeAppTab.value = "CHAT"

        val callbackIntent = Intent(app, VoiceCallAcceptActivity::class.java).apply {
            action = VoiceCallNotifications.ACTION_CALL_BACK_MISSED_CALL
            putExtra(VoiceCallNotifications.EXTRA_VOICE_SESSION_ID, call.sessionId.toString())
            putExtra(VoiceCallNotifications.EXTRA_VOICE_CALLER_ID, call.callerId.toString())
            putExtra(VoiceCallNotifications.EXTRA_VOICE_CALL_LABEL, call.label)
            putExtra(VoiceCallNotifications.EXTRA_VOICE_IS_GROUP_CALL, call.isGroupCall)
        }
        val controller = Robolectric.buildActivity(VoiceCallAcceptActivity::class.java, callbackIntent)
        val activity = controller.create().get()
        // Before onStart, trampoline has not yet entered foreground or executed callBackMissedVoiceCall.
        assertFalse(activity.isFinishing)
        assertNotNull(
            "Missed-call callback must defer until onStart for foreground service eligibility",
            Shadows.shadowOf(nm).getNotification(notifId),
        )

        val _ = controller.start()
        try {
            assertTrue(activity.isFinishing)
            assertNull(
                "Trampoline must dismiss missed-call notification after onStart dispatches callback",
                Shadows.shadowOf(nm).getNotification(notifId),
            )
            val nextIntent = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Trampoline must launch MainActivity for Voice UI", nextIntent)
            assertEquals(MainActivity::class.java.name, nextIntent.component?.className)
            assertEquals(VoiceCallNotifications.ACTION_OPEN_VOICE_UI, nextIntent.action)
            assertEquals("WORLD", app.host.activeAppTab.value)
        } finally {
            nm.cancel(notifId)
            val _ = controller.stop().destroy()
        }
    }

    @Test
    fun trampolineRejectsMalformedMissedCallCallbackWithoutLaunchingMainActivity() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.activeAppTab.value = "CHAT"

        val malformedIntent = Intent(app, VoiceCallAcceptActivity::class.java).apply {
            action = VoiceCallNotifications.ACTION_CALL_BACK_MISSED_CALL
            putExtra(VoiceCallNotifications.EXTRA_VOICE_SESSION_ID, "not-a-uuid")
        }
        val controller = Robolectric.buildActivity(VoiceCallAcceptActivity::class.java, malformedIntent)
        val activity = controller.create().get()
        try {
            assertTrue(activity.isFinishing)
            assertNull(Shadows.shadowOf(activity).nextStartedActivity)
            assertEquals("CHAT", app.host.activeAppTab.value)
        } finally {
            val _ = controller.destroy()
        }
    }

    @Test
    fun missedCallCallbackCoordinatorDefersUntilForegroundOnColdStartAndRunsImmediatelyOnWarmStart() {
        val events = mutableListOf<String>()
        val coordinator = MissedVoiceCallCallbackCoordinator(
            openVoiceCallUi = { events += "open_ui" },
            callBackMissedVoiceCall = { req -> events += "callback:${req.sessionId}" },
        )
        val coldRequest = MissedVoiceCallCallbackRequest(
            sessionId = UUID.randomUUID(),
            callerId = UUID.randomUUID(),
            label = "Alice Resident",
            isGroupCall = false,
        )
        val warmRequest = MissedVoiceCallCallbackRequest(
            sessionId = UUID.randomUUID(),
            callerId = UUID.randomUUID(),
            label = "Bob Resident",
            isGroupCall = false,
        )

        assertFalse(coordinator.onCallBackIntent(null))
        assertTrue(events.isEmpty())

        assertTrue(coordinator.onCallBackIntent(coldRequest))
        assertEquals(listOf("open_ui"), events)

        coordinator.onActivityStarted()
        assertEquals(listOf("open_ui", "callback:${coldRequest.sessionId}"), events)

        assertTrue(coordinator.onCallBackIntent(warmRequest))
        assertEquals(
            listOf("open_ui", "callback:${coldRequest.sessionId}", "open_ui", "callback:${warmRequest.sessionId}"),
            events,
        )
    }
}
