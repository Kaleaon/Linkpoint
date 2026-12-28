package app.linkpoint.viewer

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.linkpoint.core.tools.PresenceAutoReplyDecision
import app.linkpoint.core.tools.PresenceAutoReplyMode
import app.linkpoint.core.tools.PresenceNoticeFormatter
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.tools.PresenceTransitionReason

@StringRes
fun PresenceStatus.labelRes(): Int = when (this) {
    PresenceStatus.ONLINE -> R.string.presence_status_online
    PresenceStatus.AWAY -> R.string.presence_status_away
    PresenceStatus.BUSY -> R.string.social_presence_status_busy_dnd
}

@StringRes
fun PresenceStatus.shortLabelRes(): Int = when (this) {
    PresenceStatus.ONLINE -> R.string.presence_status_online
    PresenceStatus.AWAY -> R.string.presence_status_away
    PresenceStatus.BUSY -> R.string.presence_status_busy
}

@StringRes
fun PresenceAutoReplyMode.labelRes(): Int = when (this) {
    PresenceAutoReplyMode.MUTED -> R.string.social_presence_auto_reply_mode_muted
    PresenceAutoReplyMode.BUSY -> R.string.presence_status_busy
    PresenceAutoReplyMode.AWAY -> R.string.presence_status_away
    PresenceAutoReplyMode.AUTO_RESPONSE -> R.string.social_presence_auto_reply_mode_auto_response
    PresenceAutoReplyMode.NON_FRIEND -> R.string.social_presence_auto_reply_mode_non_friend
}

@Composable
fun PresenceStatus.localizedLabel(): String = stringResource(labelRes())

@Composable
fun PresenceStatus.localizedShortLabel(): String = stringResource(shortLabelRes())

@Composable
fun PresenceAutoReplyMode.localizedLabel(): String = stringResource(labelRes())

fun PresenceStatus.localizedLabel(context: Context): String = context.getString(labelRes())

fun PresenceStatus.localizedShortLabel(context: Context): String = context.getString(shortLabelRes())

fun PresenceAutoReplyMode.localizedLabel(context: Context): String = context.getString(labelRes())

/**
 * Android-backed [PresenceNoticeFormatter] that resolves status transition notices, local
 * IM auto-reply echo formatting, and fallback self-sender labels via [LocalizedContextProvider].
 */
class AndroidPresenceNoticeFormatter(
    private val context: Context,
) : PresenceNoticeFormatter {
    private fun localizedContext(): Context = LocalizedContextProvider.wrap(context)

    override fun formatStatusTransition(
        status: PresenceStatus,
        reason: PresenceTransitionReason,
    ): String = runCatching {
        val localized = localizedContext()
        when (reason) {
            PresenceTransitionReason.MANUAL -> localized.getString(
                R.string.social_presence_notice_status_set,
                status.localizedLabel(localized),
            )

            PresenceTransitionReason.AUTO_AWAY_INACTIVITY -> localized.getString(
                R.string.social_presence_notice_auto_away_inactivity,
            )

            PresenceTransitionReason.AUTO_AWAY_BACKGROUND -> localized.getString(
                R.string.social_presence_notice_auto_away_background,
            )

            PresenceTransitionReason.AUTO_RESTORE_ONLINE -> localized.getString(
                R.string.social_presence_notice_auto_restore_online,
            )
        }
    }.getOrElse { PresenceNoticeFormatter.Default.formatStatusTransition(status, reason) }

    override fun formatAutoReplyEcho(decision: PresenceAutoReplyDecision): String = runCatching {
        val localized = localizedContext()
        localized.getString(
            R.string.social_presence_auto_reply_echo_format,
            decision.mode.localizedLabel(localized),
            decision.message,
        )
    }.getOrElse { PresenceNoticeFormatter.Default.formatAutoReplyEcho(decision) }

    override fun fallbackSelfSenderName(): String = runCatching {
        localizedContext().getString(R.string.social_chat_group_roster_status_you)
    }.getOrElse { PresenceNoticeFormatter.Default.fallbackSelfSenderName() }
}
