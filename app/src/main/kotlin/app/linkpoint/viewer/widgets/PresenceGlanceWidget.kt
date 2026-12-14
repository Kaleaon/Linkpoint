package app.linkpoint.viewer.widgets

import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.R
import app.linkpoint.viewer.SessionPresenceSnapshot
import app.linkpoint.viewer.SessionPresenceStore
import app.linkpoint.viewer.ViewerService
import app.linkpoint.viewer.theme.ColorContrast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Quick-launch destinations exposed on the Linkpoint home-screen presence widget. */
enum class PresenceWidgetDestination(
    val wireValue: String,
    val tabName: String,
    @param:StringRes val labelRes: Int,
) {
    WORLD(wireValue = "world", tabName = "WORLD", labelRes = R.string.tab_world),
    CHAT(wireValue = "chat", tabName = "CHAT", labelRes = R.string.tab_chat),
    PEOPLE(wireValue = "people", tabName = "PEOPLE", labelRes = R.string.tab_people),
    ;

    companion object {
        fun fromWireValue(raw: String?): PresenceWidgetDestination? = entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
    }
}

/** Intent builder and parser for home-screen widget quick-launch deep links. */
object PresenceWidgetDeepLink {
    const val EXTRA_WIDGET_DESTINATION = "app.linkpoint.extra.WIDGET_DESTINATION"

    fun createLaunchIntent(context: Context, destination: PresenceWidgetDestination): Intent = Intent(context, MainActivity::class.java).apply {
        action = "app.linkpoint.viewer.action.WIDGET_${destination.name}"
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        putExtra(EXTRA_WIDGET_DESTINATION, destination.wireValue)
    }

    fun parseFromIntent(intent: Intent?): PresenceWidgetDestination? = PresenceWidgetDestination.fromWireValue(intent?.getStringExtra(EXTRA_WIDGET_DESTINATION))

    fun clearFromIntent(intent: Intent?) {
        intent?.removeExtra(EXTRA_WIDGET_DESTINATION)
    }
}

internal const val PRESENCE_UNKNOWN_PLACEHOLDER = "—"

/** Pure, JVM-testable view model for [PresenceGlanceWidget]. */
internal data class PresenceWidgetPresentation(
    val regionName: String?,
    @param:StringRes val regionFallbackRes: Int?,
    @param:StringRes val statusBadgeRes: Int,
    val onlineFriendsCount: Int?,
    val unreadImBadge: String?,
    val isConnected: Boolean,
    val isAway: Boolean,
    val isVoiceActive: Boolean,
    val isVoiceMuted: Boolean,
)

internal fun mapWidgetPresentation(snapshot: SessionPresenceSnapshot): PresenceWidgetPresentation {
    val normalized = snapshot.normalized()
    if (!normalized.connected) {
        return PresenceWidgetPresentation(
            regionName = null,
            regionFallbackRes = R.string.presence_status_offline,
            statusBadgeRes = R.string.presence_status_offline,
            onlineFriendsCount = null,
            unreadImBadge = null,
            isConnected = false,
            isAway = false,
            isVoiceActive = false,
            isVoiceMuted = false,
        )
    }
    val statusBadgeRes = when (normalized.presenceStatus) {
        PresenceStatus.ONLINE -> R.string.presence_status_online
        PresenceStatus.AWAY -> R.string.presence_status_away
        PresenceStatus.BUSY -> R.string.presence_status_busy
    }
    val unreadBadge = when {
        normalized.unreadImCount <= 0 -> null
        normalized.unreadImCount > 99 -> "99+"
        else -> normalized.unreadImCount.toString()
    }
    return PresenceWidgetPresentation(
        regionName = normalized.regionName,
        regionFallbackRes = null,
        statusBadgeRes = statusBadgeRes,
        onlineFriendsCount = normalized.onlineFriendsCount,
        unreadImBadge = unreadBadge,
        isConnected = true,
        isAway = normalized.isAway,
        isVoiceActive = normalized.voiceActive,
        isVoiceMuted = normalized.voiceMuted,
    )
}

/** Selects the localized TalkBack string resource for the unread IM count badge. */
@StringRes
internal fun unreadImAccessibilityRes(unreadImBadge: String): Int = if (unreadImBadge == "1") {
    R.string.presence_widget_unread_im_cd_one
} else {
    R.string.presence_widget_unread_im_cd_other
}

/**
 * Shared WCAG 2.2 AA contrast-validated color palette for [PresenceGlanceWidget].
 *
 * Every foreground/background pair is routed through [ColorContrast.ensureMinContrast] at
 * [ColorContrast.WCAG_AA_TEXT] (4.5:1) so all widget labels and status pills remain legible.
 */
internal object PresenceWidgetColors {
    val surface = Color(0xFF141820)
    val chipBackground = Color(0xFF212836)
    val accentOnline = Color(0xFF2E7D32)
    val accentAway = Color(0xFF9A5800)
    val accentOffline = Color(0xFF454E5E)
    val unreadBadgeBackground = Color(0xFFD32F2F)

    private val rawTextPrimary = Color(0xFFF3F6FA)
    private val rawTextSecondary = Color(0xFFB6C0D0)

    val textOnSurface: Color =
        ColorContrast.ensureMinContrast(rawTextPrimary, surface, ColorContrast.WCAG_AA_TEXT)
    val secondaryTextOnSurface: Color =
        ColorContrast.ensureMinContrast(rawTextSecondary, surface, ColorContrast.WCAG_AA_TEXT)
    val textOnChip: Color =
        ColorContrast.ensureMinContrast(rawTextPrimary, chipBackground, ColorContrast.WCAG_AA_TEXT)
    val textOnOnlineBadge: Color =
        ColorContrast.ensureMinContrast(rawTextPrimary, accentOnline, ColorContrast.WCAG_AA_TEXT)
    val textOnAwayBadge: Color =
        ColorContrast.ensureMinContrast(rawTextPrimary, accentAway, ColorContrast.WCAG_AA_TEXT)
    val textOnOfflineBadge: Color =
        ColorContrast.ensureMinContrast(rawTextPrimary, accentOffline, ColorContrast.WCAG_AA_TEXT)
    val textOnUnreadBadge: Color =
        ColorContrast.ensureMinContrast(rawTextPrimary, unreadBadgeBackground, ColorContrast.WCAG_AA_TEXT)

    /** Every (label, foreground, background) pair rendered in [PresenceGlanceWidget]. */
    val contrastPairs: List<Triple<String, Color, Color>> = listOf(
        Triple("Primary text on surface", textOnSurface, surface),
        Triple("Secondary text on surface", secondaryTextOnSurface, surface),
        Triple("Quick-link chip text on chip background", textOnChip, chipBackground),
        Triple("Online status badge text on online accent", textOnOnlineBadge, accentOnline),
        Triple("Away/Busy status badge text on away accent", textOnAwayBadge, accentAway),
        Triple("Offline status badge text on offline accent", textOnOfflineBadge, accentOffline),
        Triple("Unread IM text on unread badge background", textOnUnreadBadge, unreadBadgeBackground),
    )
}

/**
 * Jetpack Glance home-screen widget displaying live Second Life region, online friends count,
 * unread IM badge, and quick-launch buttons into World, Chat, and People.
 *
 * Updates are strictly push-driven from [app.linkpoint.viewer.ViewerService] via [pushUpdate]
 * (`updatePeriodMillis = 0`) to avoid periodic background wakeups.
 */
class PresenceGlanceWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(COMPACT_SIZE, EXPANDED_SIZE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val localizedContext = LocalizedContextProvider.wrap(context)
        val snapshot = SessionPresenceStore.readEffective(localizedContext, ViewerService.isRunning)
        val model = mapWidgetPresentation(snapshot)
        provideContent {
            PresenceWidgetContent(context = localizedContext, model = model)
        }
    }

    companion object {
        internal val COMPACT_SIZE = DpSize(250.dp, 110.dp)
        internal val EXPANDED_SIZE = DpSize(250.dp, 180.dp)
        internal val MIN_TOUCH_TARGET_HEIGHT = 48.dp

        private val updateScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        fun pushUpdate(context: Context) {
            val appContext = context.applicationContext ?: context
            val _ = updateScope.launch {
                val _ = runCatching {
                    PresenceGlanceWidget().updateAll(appContext)
                }
            }
        }
    }
}

class PresenceGlanceWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PresenceGlanceWidget()
}

@Composable
private fun PresenceWidgetContent(
    context: Context,
    model: PresenceWidgetPresentation,
) {
    val size = LocalSize.current
    val isCompact = size.height < PresenceGlanceWidget.EXPANDED_SIZE.height
    val (badgeBackground, badgeForeground) = when {
        !model.isConnected -> PresenceWidgetColors.accentOffline to PresenceWidgetColors.textOnOfflineBadge
        model.isAway -> PresenceWidgetColors.accentAway to PresenceWidgetColors.textOnAwayBadge
        else -> PresenceWidgetColors.accentOnline to PresenceWidgetColors.textOnOnlineBadge
    }
    val regionTitle = model.regionName
        ?: model.regionFallbackRes?.let(context::getString)
        ?: PRESENCE_UNKNOWN_PLACEHOLDER
    val statusBadge = context.getString(model.statusBadgeRes)
    val friendsSummary = model.onlineFriendsCount?.let { count ->
        context.resources.getQuantityString(R.plurals.presence_widget_friends_online, count, count)
    } ?: PRESENCE_UNKNOWN_PLACEHOLDER
    val statusBadgeDescription = context.getString(R.string.presence_widget_status_badge_cd, statusBadge)

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(PresenceWidgetColors.surface)
            .cornerRadius(16.dp)
            .padding(
                horizontal = 12.dp,
                vertical = if (isCompact) 8.dp else 12.dp,
            ),
    ) {
        LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
            item {
                Column(modifier = GlanceModifier.fillMaxWidth()) {
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Vertical.CenterVertically,
                    ) {
                        Column(modifier = GlanceModifier.defaultWeight()) {
                            Text(
                                text = context.getString(R.string.app_name),
                                style = TextStyle(
                                    color = ColorProvider(PresenceWidgetColors.secondaryTextOnSurface),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                maxLines = 2,
                            )
                            Text(
                                text = regionTitle,
                                style = TextStyle(
                                    color = ColorProvider(PresenceWidgetColors.textOnSurface),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                maxLines = 2,
                            )
                        }
                        Spacer(modifier = GlanceModifier.width(8.dp))
                        Box(
                            modifier = GlanceModifier
                                .background(badgeBackground)
                                .cornerRadius(10.dp)
                                .semantics { contentDescription = statusBadgeDescription }
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = statusBadge,
                                style = TextStyle(
                                    color = ColorProvider(badgeForeground),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                maxLines = 2,
                            )
                        }
                    }
                    Spacer(modifier = GlanceModifier.height(if (isCompact) 4.dp else 6.dp))
                }
            }

            item {
                Column(modifier = GlanceModifier.fillMaxWidth()) {
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Vertical.CenterVertically,
                    ) {
                        Text(
                            text = friendsSummary,
                            modifier = GlanceModifier.defaultWeight(),
                            style = TextStyle(
                                color = ColorProvider(PresenceWidgetColors.secondaryTextOnSurface),
                                fontSize = 12.sp,
                            ),
                            maxLines = 2,
                        )
                        if (model.unreadImBadge != null) {
                            val unreadImDescription = context.getString(
                                unreadImAccessibilityRes(model.unreadImBadge),
                                model.unreadImBadge,
                            )
                            Spacer(modifier = GlanceModifier.width(8.dp))
                            Box(
                                modifier = GlanceModifier
                                    .background(PresenceWidgetColors.unreadBadgeBackground)
                                    .cornerRadius(10.dp)
                                    .semantics { contentDescription = unreadImDescription }
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = context.getString(R.string.presence_widget_unread_im_badge, model.unreadImBadge),
                                    style = TextStyle(
                                        color = ColorProvider(PresenceWidgetColors.textOnUnreadBadge),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                    Spacer(modifier = GlanceModifier.height(if (isCompact) 6.dp else 10.dp))
                }
            }

            item {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Vertical.CenterVertically,
                ) {
                    WidgetQuickLinkChip(
                        context = context,
                        destination = PresenceWidgetDestination.WORLD,
                        badge = null,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    Spacer(modifier = GlanceModifier.width(8.dp))
                    WidgetQuickLinkChip(
                        context = context,
                        destination = PresenceWidgetDestination.CHAT,
                        badge = model.unreadImBadge,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    Spacer(modifier = GlanceModifier.width(8.dp))
                    WidgetQuickLinkChip(
                        context = context,
                        destination = PresenceWidgetDestination.PEOPLE,
                        badge = null,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun WidgetQuickLinkChip(
    context: Context,
    destination: PresenceWidgetDestination,
    badge: String?,
    modifier: GlanceModifier = GlanceModifier,
) {
    val baseLabel = context.getString(destination.labelRes)
    val label = if (badge != null) {
        context.getString(R.string.presence_widget_quick_link_with_badge, baseLabel, badge)
    } else {
        baseLabel
    }
    val accessibleLabel = if (badge != null) {
        val unreadImDescription = context.getString(unreadImAccessibilityRes(badge), badge)
        context.getString(R.string.presence_widget_quick_link_cd, baseLabel, unreadImDescription)
    } else {
        baseLabel
    }
    val intent = PresenceWidgetDeepLink.createLaunchIntent(context, destination)
    Box(
        modifier = modifier
            .background(PresenceWidgetColors.chipBackground)
            .cornerRadius(10.dp)
            .clickable(actionStartActivity(intent))
            .semantics { contentDescription = accessibleLabel },
        contentAlignment = Alignment.Center,
    ) {
        Spacer(modifier = GlanceModifier.height(PresenceGlanceWidget.MIN_TOUCH_TARGET_HEIGHT))
        Text(
            text = label,
            modifier = GlanceModifier.padding(horizontal = 8.dp, vertical = 6.dp),
            style = TextStyle(
                color = ColorProvider(PresenceWidgetColors.textOnChip),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 2,
        )
    }
}
