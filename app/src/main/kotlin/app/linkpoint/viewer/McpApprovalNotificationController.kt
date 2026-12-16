package app.linkpoint.viewer

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.linkpoint.core.mcp.McpApprovalChoice
import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.mcp.McpPolicyController
import app.linkpoint.core.mcp.McpRelayProtocol
import app.linkpoint.core.mcp.McpToolCategory
import app.linkpoint.viewer.notifications.McpApprovalActionReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Immutable presentation snapshot for the high-priority MCP approval heads-up notification.
 */
internal data class McpApprovalNotificationSnapshot(
    val pending: McpPendingApproval,
    val queueCount: Int,
    val untrustedRelayWarning: Boolean,
    val remainingMs: Long,
    val onlyAlertOnce: Boolean,
)

/**
 * Platform abstraction for posting and cancelling MCP approval notifications (testable on JVM).
 */
internal interface McpApprovalNotificationPoster {
    fun ensureChannelRegistered()
    fun postApproval(snapshot: McpApprovalNotificationSnapshot)
    fun cancelApproval()
}

/**
 * Per-process cryptographically random nonce verified with constant-time [MessageDigest.isEqual]
 * so forged or replayed intents cannot trigger MCP approval actions.
 */
internal object McpApprovalActionSecurity {
    private val processNonceBytes: ByteArray = ByteArray(32).also { bytes ->
        SecureRandom().nextBytes(bytes)
    }

    val processNonce: String = Base64.getUrlEncoder().withoutPadding().encodeToString(processNonceBytes)

    fun verifyNonce(candidate: String?, expected: String = processNonce): Boolean {
        if (candidate.isNullOrBlank() || expected.isBlank()) return false
        val expectedBytes = expected.toByteArray(Charsets.UTF_8)
        val providedBytes = candidate.trim().toByteArray(Charsets.UTF_8)
        if (providedBytes.size != expectedBytes.size) return false
        return MessageDigest.isEqual(expectedBytes, providedBytes)
    }
}

/**
 * Action contract and `PendingIntent` builders for inline MCP approval notifications.
 */
object McpApprovalNotificationActions {
    const val ACTION_APPROVE = "app.linkpoint.viewer.action.MCP_APPROVE_ONCE"
    const val ACTION_DENY = "app.linkpoint.viewer.action.MCP_DENY"
    const val ACTION_EXTEND = "app.linkpoint.viewer.action.MCP_EXTEND_APPROVAL"

    const val EXTRA_REQUEST_ID = "app.linkpoint.extra.MCP_APPROVAL_REQUEST_ID"
    const val EXTRA_ACTION_NONCE = "app.linkpoint.extra.MCP_APPROVAL_ACTION_NONCE"
    const val EXTRA_SESSION_EPOCH = "app.linkpoint.extra.MCP_APPROVAL_SESSION_EPOCH"

    internal const val REQUEST_CODE_CONTENT = 2050
    internal const val REQUEST_CODE_APPROVE = 2051
    internal const val REQUEST_CODE_DENY = 2052
    internal const val REQUEST_CODE_EXTEND = 2053

    fun buildActionIntent(
        context: Context,
        action: String,
        requestId: String,
        nonce: String = McpApprovalActionSecurity.processNonce,
        sessionEpoch: Long = 0L,
    ): Intent = Intent(context, McpApprovalActionReceiver::class.java).apply {
        this.action = action
        putExtra(EXTRA_REQUEST_ID, requestId)
        putExtra(EXTRA_ACTION_NONCE, nonce)
        putExtra(EXTRA_SESSION_EPOCH, sessionEpoch)
    }

    fun buildActionPendingIntent(
        context: Context,
        action: String,
        requestCode: Int,
        requestId: String,
        nonce: String = McpApprovalActionSecurity.processNonce,
        sessionEpoch: Long = 0L,
    ): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode,
        buildActionIntent(context, action, requestId, nonce, sessionEpoch),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun buildContentPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        NotificationDeepLink(destination = NotificationDestination.MCP_CONTROL_CENTER).applyToIntent(intent)
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE_CONTENT,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/**
 * Pure-Kotlin dispatcher verifying the action nonce and routing inline notification taps to
 * [McpPolicyController]. Never exposes `APPROVE_FOR_SESSION`.
 */
internal class McpApprovalActionDispatcher(
    private val expectedNonceProvider: () -> String = { McpApprovalActionSecurity.processNonce },
    private val policyControllerProvider: () -> McpPolicyController?,
) {
    fun dispatch(
        action: String?,
        requestId: String?,
        providedNonce: String?,
        providedSessionEpoch: Long? = null,
    ): Boolean {
        if (action.isNullOrBlank() || requestId.isNullOrBlank()) return false
        if (!McpApprovalActionSecurity.verifyNonce(providedNonce, expectedNonceProvider())) {
            return false
        }
        val policy = policyControllerProvider() ?: return false
        if (providedSessionEpoch != null && providedSessionEpoch != policy.currentSessionEpoch()) {
            return false
        }
        return when (action) {
            McpApprovalNotificationActions.ACTION_APPROVE ->
                policy.resolveApproval(
                    requestId = requestId,
                    choice = McpApprovalChoice.APPROVE_ONCE,
                    expectedSessionEpoch = providedSessionEpoch,
                )

            McpApprovalNotificationActions.ACTION_DENY ->
                policy.resolveApproval(
                    requestId = requestId,
                    choice = McpApprovalChoice.DENY,
                    expectedSessionEpoch = providedSessionEpoch,
                )

            McpApprovalNotificationActions.ACTION_EXTEND ->
                policy.extendApproval(
                    requestId = requestId,
                    expectedSessionEpoch = providedSessionEpoch,
                )

            else -> false
        }
    }
}

/**
 * Android [NotificationManager] poster for high-priority MCP approval heads-up notifications on
 * [BackgroundNotificationChannel.MCP_APPROVALS].
 */
internal class AndroidMcpApprovalNotificationPoster(
    private val context: Context,
    private val ensureChannels: () -> Unit,
    private val channelConfigProvider: (BackgroundNotificationChannel) -> BackgroundNotificationChannelConfig = {
        BackgroundNotificationChannelConfig()
    },
    private val nonceProvider: () -> String = { McpApprovalActionSecurity.processNonce },
) : McpApprovalNotificationPoster {

    override fun ensureChannelRegistered() {
        ensureChannels()
    }

    override fun postApproval(snapshot: McpApprovalNotificationSnapshot) {
        if (!canPostNotifications()) return
        ensureChannels()
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val notification = buildNotification(snapshot)
        try {
            nm.notify(NotificationIdAllocator.MCP_APPROVAL_NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Permission was revoked between check and notify; ignore cleanly.
        }
    }

    override fun cancelApproval() {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        try {
            nm.cancel(NotificationIdAllocator.MCP_APPROVAL_NOTIFICATION_ID)
        } catch (_: Exception) {
            // Ignore notification cancellation failures on restricted OEM ROMs.
        }
    }

    internal fun buildNotification(snapshot: McpApprovalNotificationSnapshot): Notification {
        val localized = LocalizedContextProvider.wrap(context)
        val pending = snapshot.pending
        val channelId = BackgroundNotificationChannel.MCP_APPROVALS.versionedChannelId(
            channelConfigProvider(BackgroundNotificationChannel.MCP_APPROVALS).normalizedRevision,
        )
        val title = localized.getString(R.string.settings_mcp_hud_agent_action_request)
        val summaryLine = localized.getString(
            R.string.settings_mcp_hud_wants_to_run,
            pending.clientName,
            pending.toolTitle,
            localizedCategoryLabel(localized, pending.category),
        )
        val commandPreview = if (pending.argumentsSummary.isNotBlank()) {
            localized.getString(
                R.string.mcp_approval_notif_command_preview,
                pending.toolName,
                pending.argumentsSummary,
            )
        } else {
            pending.toolName
        }
        val expandedBody = buildString {
            append(summaryLine)
            if (snapshot.untrustedRelayWarning) {
                append('\n')
                append(localized.getString(R.string.settings_mcp_hud_untrusted_relay_identity))
            }
            append('\n')
            append(commandPreview)
        }
        val nonce = nonceProvider()

        val builder = NotificationCompat.Builder(localized, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(summaryLine)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .setBigContentTitle(title)
                    .bigText(expandedBody),
            )
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setWhen(pending.expiresAtMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setTimeoutAfter(snapshot.remainingMs.coerceAtLeast(1L))
            .setNumber(snapshot.queueCount)
            .setOnlyAlertOnce(snapshot.onlyAlertOnce)
            .setAutoCancel(true)
            .setContentIntent(McpApprovalNotificationActions.buildContentPendingIntent(context))
            .addAction(
                android.R.drawable.ic_menu_send,
                localized.getString(R.string.settings_mcp_hud_approve),
                McpApprovalNotificationActions.buildActionPendingIntent(
                    context = context,
                    action = McpApprovalNotificationActions.ACTION_APPROVE,
                    requestCode = McpApprovalNotificationActions.REQUEST_CODE_APPROVE,
                    requestId = pending.id,
                    nonce = nonce,
                    sessionEpoch = pending.sessionEpoch,
                ),
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                localized.getString(R.string.settings_mcp_hud_deny),
                McpApprovalNotificationActions.buildActionPendingIntent(
                    context = context,
                    action = McpApprovalNotificationActions.ACTION_DENY,
                    requestCode = McpApprovalNotificationActions.REQUEST_CODE_DENY,
                    requestId = pending.id,
                    nonce = nonce,
                    sessionEpoch = pending.sessionEpoch,
                ),
            )

        if (snapshot.queueCount > 1) {
            val additionalQueued = snapshot.queueCount - 1
            builder.setSubText(
                localized.resources.getQuantityString(
                    R.plurals.mcp_approval_notif_queued_badge,
                    additionalQueued,
                    additionalQueued,
                ),
            )
        }

        if (pending.canExtend) {
            builder.addAction(
                android.R.drawable.ic_menu_recent_history,
                localized.getString(R.string.settings_mcp_hud_extend),
                McpApprovalNotificationActions.buildActionPendingIntent(
                    context = context,
                    action = McpApprovalNotificationActions.ACTION_EXTEND,
                    requestCode = McpApprovalNotificationActions.REQUEST_CODE_EXTEND,
                    requestId = pending.id,
                    nonce = nonce,
                    sessionEpoch = pending.sessionEpoch,
                ),
            )
        }

        return builder.build()
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return true
    }
}

internal fun localizedCategoryLabel(context: Context, category: McpToolCategory): String = when (category) {
    McpToolCategory.READ_ONLY -> context.getString(R.string.settings_mcp_category_read_only)
    McpToolCategory.APP_CONTROL -> context.getString(R.string.settings_mcp_category_app_control)
    McpToolCategory.TESTING -> context.getString(R.string.settings_mcp_category_testing)
    McpToolCategory.NAVIGATION -> context.getString(R.string.settings_mcp_category_navigation)
    McpToolCategory.SOCIAL -> context.getString(R.string.settings_mcp_category_social)
    McpToolCategory.CREATIVE -> context.getString(R.string.settings_mcp_category_creative)
    McpToolCategory.WORLD_BUILD -> context.getString(R.string.settings_mcp_category_world_build)
}

/**
 * Observes [pendingApprovals], [appInForeground], [isInPictureInPictureMode], [doNotDisturb], and
 * [notifyMcpApprovals] to post, update, or cancel the high-priority MCP approval heads-up
 * notification whenever Linkpoint is backgrounded or displayed in Picture-in-Picture mode and
 * quiet-session / channel settings permit it.
 */
internal class McpApprovalNotificationController(
    private val scope: CoroutineScope,
    private val pendingApprovals: StateFlow<List<McpPendingApproval>>,
    private val appInForeground: StateFlow<Boolean>,
    private val isInPictureInPictureMode: StateFlow<Boolean>,
    private val poster: McpApprovalNotificationPoster,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val doNotDisturb: StateFlow<Boolean> = MutableStateFlow(false),
    private val notifyMcpApprovals: StateFlow<Boolean> = MutableStateFlow(true),
) {
    private data class NotificationGateState(
        val pending: List<McpPendingApproval>,
        val inForeground: Boolean,
        val inPip: Boolean,
        val doNotDisturb: Boolean,
        val enabled: Boolean,
    )

    private var observerJob: Job? = null
    private var currentlyPosted = false
    private var lastAlertedRequestId: String? = null

    fun start() {
        if (observerJob != null) return
        poster.ensureChannelRegistered()
        observerJob = scope.launch {
            combine(
                pendingApprovals,
                appInForeground,
                isInPictureInPictureMode,
                doNotDisturb,
                notifyMcpApprovals,
            ) { pending, inForeground, inPip, dnd, enabled ->
                NotificationGateState(
                    pending = pending,
                    inForeground = inForeground,
                    inPip = inPip,
                    doNotDisturb = dnd,
                    enabled = enabled,
                )
            }.collect { state ->
                reconcile(
                    pending = state.pending,
                    inForeground = state.inForeground,
                    inPip = state.inPip,
                    doNotDisturb = state.doNotDisturb,
                    enabled = state.enabled,
                )
            }
        }
    }

    /**
     * Explicitly dismiss any posted MCP approval heads-up notification during session teardown
     * (logout, account switch, grid switch, or disconnect) while keeping observation active for
     * subsequent sessions.
     */
    fun cancelForSessionReset() {
        currentlyPosted = false
        lastAlertedRequestId = null
        poster.cancelApproval()
    }

    fun stop() {
        observerJob?.cancel()
        observerJob = null
        if (currentlyPosted) {
            currentlyPosted = false
            lastAlertedRequestId = null
            poster.cancelApproval()
        }
    }

    internal fun reconcile(
        pending: List<McpPendingApproval>,
        inForeground: Boolean,
        inPip: Boolean,
        doNotDisturb: Boolean = false,
        enabled: Boolean = true,
    ) {
        val shouldShow = pending.isNotEmpty() && (!inForeground || inPip) && !doNotDisturb && enabled
        if (!shouldShow) {
            if (currentlyPosted) {
                currentlyPosted = false
                lastAlertedRequestId = null
                poster.cancelApproval()
            }
            return
        }

        val head = pending.first()
        val onlyAlertOnce = currentlyPosted && lastAlertedRequestId == head.id
        val remainingMs = (head.expiresAtMs - clock()).coerceAtLeast(1L)
        val snapshot = McpApprovalNotificationSnapshot(
            pending = head,
            queueCount = pending.size,
            untrustedRelayWarning = McpRelayProtocol.isUntrustedRelayClientName(head.clientName),
            remainingMs = remainingMs,
            onlyAlertOnce = onlyAlertOnce,
        )
        currentlyPosted = true
        lastAlertedRequestId = head.id
        poster.postApproval(snapshot)
    }
}
