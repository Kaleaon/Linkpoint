package app.linkpoint.viewer

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import app.linkpoint.viewer.voice.MissedVoiceCallCallbackRequest
import app.linkpoint.viewer.voice.VoiceCallNotifications

/**
 * Non-exported trampoline activity targeted exclusively by Linkpoint's incoming voice call
 * notification Accept `PendingIntent` and missed voice call Call Back `PendingIntent`.
 *
 * Routing notification Accept and Call Back taps through this non-exported activity prevents
 * third-party apps from invoking `ACTION_ACCEPT_INCOMING_CALL` or `ACTION_CALL_BACK_MISSED_CALL`
 * on exported `MainActivity`, while reaching `onStart` before promoting `ViewerService` preserves
 * Android 14+ `FOREGROUND_SERVICE_MICROPHONE` eligibility on both cold and warm starts.
 */
class VoiceCallAcceptActivity : Activity() {
    private var host: ViewerHost? = null
    private var coordinator: IncomingVoiceCallAcceptCoordinator? = null
    private var callbackCoordinator: MissedVoiceCallCallbackCoordinator? = null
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
        if (!handleTrampolineIntent(resolvedHost, intent)) {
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
        if (handleTrampolineIntent(resolvedHost, intent)) {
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
        coordinator?.onActivityStarted()
        callbackCoordinator?.onActivityStarted()
        launchVoiceUiAndFinish()
    }

    override fun onStop() {
        coordinator?.onActivityStopped()
        callbackCoordinator?.onActivityStopped()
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

    private fun ensureCallbackCoordinator(host: ViewerHost): MissedVoiceCallCallbackCoordinator = callbackCoordinator ?: MissedVoiceCallCallbackCoordinator(
        openVoiceCallUi = { host.openVoiceCallUi() },
        callBackMissedVoiceCall = { request ->
            host.callBackMissedVoiceCall(
                sessionId = request.sessionId,
                label = request.label,
                isGroupCall = request.isGroupCall,
                targetAgentId = request.callerId,
            )
        },
    ).also { callbackCoordinator = it }

    private fun handleTrampolineIntent(host: ViewerHost, intent: Intent?): Boolean = when (intent?.action) {
        VoiceCallNotifications.ACTION_ACCEPT_INCOMING_CALL -> {
            val callId = intent.getStringExtra(VoiceCallNotifications.EXTRA_CALL_ID)
            intent.action = null
            intent.removeExtra(VoiceCallNotifications.EXTRA_CALL_ID)
            ensureCoordinator(host).onAcceptIntent(callId)
        }

        VoiceCallNotifications.ACTION_CALL_BACK_MISSED_CALL -> {
            val request = VoiceCallNotifications.parseCallBackRequest(
                sessionIdRaw = intent.getStringExtra(VoiceCallNotifications.EXTRA_VOICE_SESSION_ID),
                callerIdRaw = intent.getStringExtra(VoiceCallNotifications.EXTRA_VOICE_CALLER_ID),
                labelRaw = intent.getStringExtra(VoiceCallNotifications.EXTRA_VOICE_CALL_LABEL),
                isGroupCall = intent.getBooleanExtra(VoiceCallNotifications.EXTRA_VOICE_IS_GROUP_CALL, false),
            )
            intent.action = null
            intent.removeExtra(VoiceCallNotifications.EXTRA_VOICE_SESSION_ID)
            intent.removeExtra(VoiceCallNotifications.EXTRA_VOICE_CALLER_ID)
            intent.removeExtra(VoiceCallNotifications.EXTRA_VOICE_CALL_LABEL)
            intent.removeExtra(VoiceCallNotifications.EXTRA_VOICE_IS_GROUP_CALL)
            ensureCallbackCoordinator(host).onCallBackIntent(request)
        }

        else -> false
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

internal class MissedVoiceCallCallbackCoordinator(
    private val openVoiceCallUi: () -> Unit,
    private val callBackMissedVoiceCall: (MissedVoiceCallCallbackRequest) -> Unit,
) {
    private var started: Boolean = false
    private var pendingRequest: MissedVoiceCallCallbackRequest? = null

    fun onCallBackIntent(request: MissedVoiceCallCallbackRequest?): Boolean {
        if (request == null) return false
        openVoiceCallUi()
        if (started) {
            callBackMissedVoiceCall(request)
        } else {
            pendingRequest = request
        }
        return true
    }

    fun onActivityStarted() {
        started = true
        val request = pendingRequest ?: return
        pendingRequest = null
        callBackMissedVoiceCall(request)
    }

    fun onActivityStopped() {
        started = false
    }
}
