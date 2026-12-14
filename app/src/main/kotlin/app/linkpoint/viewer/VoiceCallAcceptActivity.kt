package app.linkpoint.viewer

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import app.linkpoint.viewer.voice.VoiceCallNotifications

/**
 * Non-exported trampoline activity targeted exclusively by Linkpoint's incoming voice call
 * notification Accept `PendingIntent`.
 *
 * Routing notification Accept taps through this non-exported activity prevents third-party apps
 * from invoking `ACTION_ACCEPT_INCOMING_CALL` on exported `MainActivity`, while reaching `onStart`
 * before promoting `ViewerService` preserves Android 14+ `FOREGROUND_SERVICE_MICROPHONE`
 * eligibility on both cold and warm starts.
 */
class VoiceCallAcceptActivity : Activity() {
    private var host: ViewerHost? = null
    private var coordinator: IncomingVoiceCallAcceptCoordinator? = null
    private var reportedStarted: Boolean = false
    private var launchedVoiceUi: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val resolvedHost = (application as? LinkpointApp)?.let { runCatching { it.host }.getOrNull() }
        if (resolvedHost == null) {
            finish()
            return
        }
        host = resolvedHost
        if (!handleAcceptIntent(resolvedHost, intent)) {
            finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val resolvedHost = host ?: (application as? LinkpointApp)?.let { runCatching { it.host }.getOrNull() }
        if (resolvedHost == null) {
            finish()
            return
        }
        host = resolvedHost
        if (handleAcceptIntent(resolvedHost, intent)) {
            if (reportedStarted) {
                launchVoiceUiAndFinish()
            }
        } else if (!reportedStarted) {
            finish()
        }
    }

    override fun onStart() {
        super.onStart()
        if (isFinishing) return
        val resolvedHost = host ?: run {
            finish()
            return
        }
        resolvedHost.onActivityStarted()
        reportedStarted = true
        ensureCoordinator(resolvedHost).onActivityStarted()
        launchVoiceUiAndFinish()
    }

    override fun onStop() {
        coordinator?.onActivityStopped()
        if (reportedStarted) {
            reportedStarted = false
            host?.onActivityStopped()
        }
        super.onStop()
    }

    private fun ensureCoordinator(host: ViewerHost): IncomingVoiceCallAcceptCoordinator = coordinator ?: IncomingVoiceCallAcceptCoordinator(
        dismissIncomingNotification = { callId ->
            val pending = host.session.voice.incomingCall.value
            if (pending == null || pending.callId == callId) {
                VoiceCallNotifications.dismissIncomingCall(this)
            }
        },
        openVoiceCallUi = { host.openVoiceCallUi() },
        acceptIncomingVoiceCall = { callId -> host.acceptIncomingVoiceCall(callId) },
    ).also { coordinator = it }

    private fun handleAcceptIntent(host: ViewerHost, intent: Intent?): Boolean {
        if (intent?.action != VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL) {
            return false
        }
        val callId = intent.getStringExtra(VoiceCallNotifications.EXTRA_CALL_ID)
        intent.action = null
        intent.removeExtra(VoiceCallNotifications.EXTRA_CALL_ID)
        return ensureCoordinator(host).onAcceptIntent(callId)
    }

    private fun launchVoiceUiAndFinish() {
        if (!launchedVoiceUi) {
            launchedVoiceUi = true
            startActivity(VoiceCallNotifications.openVoiceUiIntent(this))
        }
        finish()
    }
}

internal class IncomingVoiceCallAcceptCoordinator(
    private val dismissIncomingNotification: (callId: String) -> Unit,
    private val openVoiceCallUi: () -> Unit,
    private val acceptIncomingVoiceCall: (callId: String) -> Unit,
) {
    private var started: Boolean = false
    private var pendingCallId: String? = null

    fun onAcceptIntent(callId: String?): Boolean {
        val normalizedCallId = callId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        dismissIncomingNotification(normalizedCallId)
        openVoiceCallUi()
        if (started) {
            acceptIncomingVoiceCall(normalizedCallId)
        } else {
            pendingCallId = normalizedCallId
        }
        return true
    }

    fun onActivityStarted() {
        started = true
        val callId = pendingCallId ?: return
        pendingCallId = null
        acceptIncomingVoiceCall(callId)
    }

    fun onActivityStopped() {
        started = false
    }
}
