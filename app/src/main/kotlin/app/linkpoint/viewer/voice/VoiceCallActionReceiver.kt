package app.linkpoint.viewer.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.linkpoint.viewer.LinkpointApp

/**
 * Handles Accept, Reject, Mute/Unmute, and Hang Up actions tapped directly from Linkpoint's
 * incoming and active WebRTC voice call notifications.
 */
class VoiceCallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val callId = intent.getStringExtra(VoiceCallNotifications.EXTRA_CALL_ID)
        if (action == VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL && callId.isNullOrBlank()) {
            return
        }
        val app = context.applicationContext as? LinkpointApp
        val host = app?.let { runCatching { it.host }.getOrNull() }
        val dispatcher = VoiceCallActionDispatcher(
            onAccept = { id -> host?.acceptIncomingVoiceCall(id) },
            onReject = { id -> host?.rejectIncomingVoiceCall(id) },
            onToggleMute = { host?.toggleVoiceMute() },
            onHangUp = { host?.hangUpVoiceCall() },
            onDismissIncomingNotification = { VoiceCallNotifications.dismissIncomingCall(context) },
            onToggleSpeaker = {
                val _ = host?.toggleVoiceSpeakerphone()
            },
        )
        val _ = dispatcher.dispatch(action, callId)
    }
}
