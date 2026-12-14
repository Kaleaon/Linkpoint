package app.linkpoint.viewer.voice

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.VoiceCallAcceptActivity
import org.junit.Assert.assertEquals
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
}
