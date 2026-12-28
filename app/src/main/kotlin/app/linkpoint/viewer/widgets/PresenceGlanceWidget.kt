package app.linkpoint.viewer.widgets

import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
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
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.R
import app.linkpoint.viewer.SessionPresenceSnapshot
import app.linkpoint.viewer.SessionPresenceStore
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ViewerService
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.PaletteDef
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import app.linkpoint.viewer.tiles.handleAwayTileClick
import app.linkpoint.viewer.tiles.handleVoiceMuteTileClick
import app.linkpoint.viewer.ui.components.LocaleFormatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import androidx.glance.color.ColorProvider as DayNightColorProvider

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

/** Selects the localized string resource for the live voice header pill, or `null` when voice is inactive. */
@StringRes
internal fun PresenceWidgetPresentation.voiceStatusBadgeRes(): Int? = when {
    !isConnected || !isVoiceActive -> null
    isVoiceMuted -> R.string.voice_status_muted
    else -> R.string.qs_tile_voice_mic_live
}

/** Pure, JVM-testable presentation state for the expanded Voice Mute toggle chip. */
internal data class WidgetVoiceToggleModel(
    @param:StringRes val labelRes: Int,
    @param:DrawableRes val iconRes: Int,
    @param:StringRes val actionHintRes: Int,
    val isEnabled: Boolean,
    val isLive: Boolean,
)

/** Maps [PresenceWidgetPresentation] into the expanded Voice Mute toggle chip state. */
internal fun mapWidgetVoiceToggle(model: PresenceWidgetPresentation): WidgetVoiceToggleModel = when {
    !model.isConnected || !model.isVoiceActive -> WidgetVoiceToggleModel(
        labelRes = R.string.qs_tile_voice_off,
        iconRes = R.drawable.ic_qs_voice_mic_off,
        actionHintRes = R.string.qs_tile_voice_mute_label,
        isEnabled = false,
        isLive = false,
    )

    model.isVoiceMuted -> WidgetVoiceToggleModel(
        labelRes = R.string.voice_status_muted,
        iconRes = R.drawable.ic_qs_voice_mic_off,
        actionHintRes = R.string.pip_action_unmute,
        isEnabled = true,
        isLive = false,
    )

    else -> WidgetVoiceToggleModel(
        labelRes = R.string.qs_tile_voice_mic_live,
        iconRes = R.drawable.ic_qs_voice_mic,
        actionHintRes = R.string.pip_action_mute,
        isEnabled = true,
        isLive = true,
    )
}

/** Pure, JVM-testable presentation state for the expanded Away / Busy toggle chip. */
internal data class WidgetAwayToggleModel(
    @param:StringRes val labelRes: Int,
    @param:StringRes val accessibilityPrefixRes: Int,
    @param:StringRes val accessibilityStateRes: Int,
    val isActive: Boolean,
)

/** Maps [PresenceWidgetPresentation] into the expanded Away / Busy toggle chip state. */
internal fun mapWidgetAwayToggle(model: PresenceWidgetPresentation): WidgetAwayToggleModel = when {
    model.isAway && model.statusBadgeRes == R.string.presence_status_busy -> WidgetAwayToggleModel(
        labelRes = R.string.presence_status_busy,
        accessibilityPrefixRes = R.string.qs_tile_busy_label,
        accessibilityStateRes = R.string.presence_status_busy,
        isActive = true,
    )

    model.isAway -> WidgetAwayToggleModel(
        labelRes = R.string.presence_status_away,
        accessibilityPrefixRes = R.string.qs_tile_away_label,
        accessibilityStateRes = R.string.presence_status_away,
        isActive = true,
    )

    else -> WidgetAwayToggleModel(
        labelRes = R.string.presence_status_away,
        accessibilityPrefixRes = R.string.qs_tile_away_label,
        accessibilityStateRes = R.string.presence_status_online,
        isActive = false,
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
 * Single-mode WCAG 2.2 AA contrast-validated color palette for [PresenceGlanceWidget].
 *
 * Derived from a canonical Linkpoint [PaletteDef] via [buildLinkpointColorScheme] and
 * [buildLinkpointExtraColors], with every foreground/background pair routed through
 * [ColorContrast.ensureMinContrast] at [ColorContrast.WCAG_AA_TEXT] (4.5:1).
 */
internal data class PresenceWidgetPalette(
    val surface: Color,
    val chipBackground: Color,
    val accentOnline: Color,
    val accentAway: Color,
    val accentOffline: Color,
    val accentVoiceLive: Color,
    val accentVoiceMuted: Color,
    val toggleDisabledBackground: Color,
    val unreadBadgeBackground: Color,
    val textOnSurface: Color,
    val secondaryTextOnSurface: Color,
    val textOnChip: Color,
    val textOnOnlineBadge: Color,
    val textOnAwayBadge: Color,
    val textOnOfflineBadge: Color,
    val textOnVoiceLiveBadge: Color,
    val textOnVoiceMutedBadge: Color,
    val textOnDisabledToggle: Color,
    val textOnUnreadBadge: Color,
) {
    /** Every (label, foreground, background) pair rendered in [PresenceGlanceWidget] for this mode. */
    val contrastPairs: List<Triple<String, Color, Color>> = listOf(
        Triple("Primary text on surface", textOnSurface, surface),
        Triple("Secondary text on surface", secondaryTextOnSurface, surface),
        Triple("Quick-link chip text on chip background", textOnChip, chipBackground),
        Triple("Online status badge text on online accent", textOnOnlineBadge, accentOnline),
        Triple("Away/Busy status badge text on away accent", textOnAwayBadge, accentAway),
        Triple("Offline status badge text on offline accent", textOnOfflineBadge, accentOffline),
        Triple("Voice live badge/toggle text on voice live accent", textOnVoiceLiveBadge, accentVoiceLive),
        Triple("Voice muted badge/toggle text on voice muted accent", textOnVoiceMutedBadge, accentVoiceMuted),
        Triple("Disabled voice toggle text on disabled toggle background", textOnDisabledToggle, toggleDisabledBackground),
        Triple("Unread IM text on unread badge background", textOnUnreadBadge, unreadBadgeBackground),
    )
}

/**
 * Shared day/night WCAG 2.2 AA contrast-validated color tokens for [PresenceGlanceWidget].
 *
 * Derives day and night palettes from Linkpoint's canonical light and dark palettes and exposes
 * adaptive [ColorProvider] tokens so the home-screen widget responds to system light/dark themes
 * while keeping every foreground/background pair at >= 4.5:1 contrast.
 */
internal object PresenceWidgetColors {
    private fun fromLinkpointPalette(palette: PaletteDef): PresenceWidgetPalette {
        val cs = buildLinkpointColorScheme(palette)
        val lp = buildLinkpointExtraColors(palette)
        val surface = cs.surfaceContainerLow
        val chipBackground = cs.surfaceContainerHigh
        val accentOnline = lp.ok
        val accentAway = lp.warn
        val accentOffline = cs.surfaceVariant
        val accentVoiceLive = cs.primary
        val accentVoiceMuted = cs.surfaceVariant
        val toggleDisabledBackground = cs.surfaceContainerLowest
        val unreadBadgeBackground = cs.error

        return PresenceWidgetPalette(
            surface = surface,
            chipBackground = chipBackground,
            accentOnline = accentOnline,
            accentAway = accentAway,
            accentOffline = accentOffline,
            accentVoiceLive = accentVoiceLive,
            accentVoiceMuted = accentVoiceMuted,
            toggleDisabledBackground = toggleDisabledBackground,
            unreadBadgeBackground = unreadBadgeBackground,
            textOnSurface = ColorContrast.ensureMinContrast(cs.onSurface, surface, ColorContrast.WCAG_AA_TEXT),
            secondaryTextOnSurface = ColorContrast.ensureMinContrast(cs.onSurfaceVariant, surface, ColorContrast.WCAG_AA_TEXT),
            textOnChip = ColorContrast.ensureMinContrast(cs.onSurface, chipBackground, ColorContrast.WCAG_AA_TEXT),
            textOnOnlineBadge = ColorContrast.ensureMinContrast(lp.onOk, accentOnline, ColorContrast.WCAG_AA_TEXT),
            textOnAwayBadge = ColorContrast.ensureMinContrast(lp.onWarn, accentAway, ColorContrast.WCAG_AA_TEXT),
            textOnOfflineBadge = ColorContrast.ensureMinContrast(cs.onSurface, accentOffline, ColorContrast.WCAG_AA_TEXT),
            textOnVoiceLiveBadge = ColorContrast.ensureMinContrast(cs.onPrimary, accentVoiceLive, ColorContrast.WCAG_AA_TEXT),
            textOnVoiceMutedBadge = ColorContrast.ensureMinContrast(cs.onSurface, accentVoiceMuted, ColorContrast.WCAG_AA_TEXT),
            textOnDisabledToggle = ColorContrast.ensureMinContrast(cs.onSurfaceVariant, toggleDisabledBackground, ColorContrast.WCAG_AA_TEXT),
            textOnUnreadBadge = ColorContrast.ensureMinContrast(cs.onError, unreadBadgeBackground, ColorContrast.WCAG_AA_TEXT),
        )
    }

    val day: PresenceWidgetPalette = fromLinkpointPalette(Palettes.ALL.first { it.light })
    val night: PresenceWidgetPalette = fromLinkpointPalette(Palettes.ALL.first { !it.light })

    val surface: ColorProvider = DayNightColorProvider(day = day.surface, night = night.surface)
    val chipBackground: ColorProvider = DayNightColorProvider(day = day.chipBackground, night = night.chipBackground)
    val accentOnline: ColorProvider = DayNightColorProvider(day = day.accentOnline, night = night.accentOnline)
    val accentAway: ColorProvider = DayNightColorProvider(day = day.accentAway, night = night.accentAway)
    val accentOffline: ColorProvider = DayNightColorProvider(day = day.accentOffline, night = night.accentOffline)
    val accentVoiceLive: ColorProvider = DayNightColorProvider(day = day.accentVoiceLive, night = night.accentVoiceLive)
    val accentVoiceMuted: ColorProvider = DayNightColorProvider(day = day.accentVoiceMuted, night = night.accentVoiceMuted)
    val toggleDisabledBackground: ColorProvider = DayNightColorProvider(
        day = day.toggleDisabledBackground,
        night = night.toggleDisabledBackground,
    )
    val unreadBadgeBackground: ColorProvider = DayNightColorProvider(
        day = day.unreadBadgeBackground,
        night = night.unreadBadgeBackground,
    )

    val textOnSurface: ColorProvider = DayNightColorProvider(day = day.textOnSurface, night = night.textOnSurface)
    val secondaryTextOnSurface: ColorProvider = DayNightColorProvider(
        day = day.secondaryTextOnSurface,
        night = night.secondaryTextOnSurface,
    )
    val textOnChip: ColorProvider = DayNightColorProvider(day = day.textOnChip, night = night.textOnChip)
    val textOnOnlineBadge: ColorProvider = DayNightColorProvider(
        day = day.textOnOnlineBadge,
        night = night.textOnOnlineBadge,
    )
    val textOnAwayBadge: ColorProvider = DayNightColorProvider(day = day.textOnAwayBadge, night = night.textOnAwayBadge)
    val textOnOfflineBadge: ColorProvider = DayNightColorProvider(
        day = day.textOnOfflineBadge,
        night = night.textOnOfflineBadge,
    )
    val textOnVoiceLiveBadge: ColorProvider = DayNightColorProvider(
        day = day.textOnVoiceLiveBadge,
        night = night.textOnVoiceLiveBadge,
    )
    val textOnVoiceMutedBadge: ColorProvider = DayNightColorProvider(
        day = day.textOnVoiceMutedBadge,
        night = night.textOnVoiceMutedBadge,
    )
    val textOnDisabledToggle: ColorProvider = DayNightColorProvider(
        day = day.textOnDisabledToggle,
        night = night.textOnDisabledToggle,
    )
    val textOnUnreadBadge: ColorProvider = DayNightColorProvider(
        day = day.textOnUnreadBadge,
        night = night.textOnUnreadBadge,
    )

    /** Every (label, foreground, background) pair rendered in [PresenceGlanceWidget] across day and night modes. */
    val contrastPairs: List<Triple<String, Color, Color>> =
        day.contrastPairs.map { (label, fg, bg) -> Triple("Day: $label", fg, bg) } +
            night.contrastPairs.map { (label, fg, bg) -> Triple("Night: $label", fg, bg) }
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

open class PresenceGlanceWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PresenceGlanceWidget()
}

private fun resolveWidgetViewerHost(context: Context): ViewerHost? = (context.applicationContext as? LinkpointApp)?.hostOrNull

/**
 * Pure, JVM-testable coordinator for [ToggleVoiceMuteWidgetAction].
 * Guards on live connection and active voice, publishes updated snapshots immediately to sync
 * both widgets and Quick Settings tiles, and resets stale connected snapshots to [SessionPresenceSnapshot.OFFLINE].
 */
internal fun performWidgetVoiceMuteToggle(
    context: Context,
    isServiceRunning: Boolean = ViewerService.isRunning,
    hostAvailable: Boolean,
    isSessionConnected: Boolean,
    onToggleVoiceMute: () -> Unit,
    readMutedAfterToggle: () -> Boolean,
    onRefreshWidget: (Context) -> Unit = { PresenceGlanceWidget.pushUpdate(it) },
): Boolean {
    val current = SessionPresenceStore.readEffective(context, isServiceRunning)
    if (!hostAvailable || !isSessionConnected) {
        if (current.connected) {
            val published = SessionPresenceStore.publish(context, SessionPresenceSnapshot.OFFLINE, forceImmediate = true)
            if (!published) {
                onRefreshWidget(context)
            }
        } else {
            onRefreshWidget(context)
        }
        return false
    }
    val toggled = handleVoiceMuteTileClick(
        snapshot = current,
        hostAvailable = true,
        onToggleVoiceMute = onToggleVoiceMute,
    )
    if (toggled) {
        val updated = current.copy(voiceMuted = readMutedAfterToggle())
        val published = SessionPresenceStore.publish(context, updated, forceImmediate = true)
        if (!published) {
            onRefreshWidget(context)
        }
    } else {
        onRefreshWidget(context)
    }
    return toggled
}

/**
 * Pure, JVM-testable coordinator for [ToggleAwayWidgetAction].
 * Guards on live connection, publishes updated snapshots immediately to sync both widgets and
 * Quick Settings tiles, and resets stale connected snapshots to [SessionPresenceSnapshot.OFFLINE].
 */
internal fun performWidgetAwayToggle(
    context: Context,
    isServiceRunning: Boolean = ViewerService.isRunning,
    hostAvailable: Boolean,
    isSessionConnected: Boolean,
    onSetPresenceStatus: (PresenceStatus) -> Unit,
    onRefreshWidget: (Context) -> Unit = { PresenceGlanceWidget.pushUpdate(it) },
): PresenceStatus? {
    val current = SessionPresenceStore.readEffective(context, isServiceRunning)
    val nextStatus = handleAwayTileClick(
        snapshot = current,
        hostAvailable = hostAvailable,
        isSessionConnected = isSessionConnected,
        onSetPresenceStatus = onSetPresenceStatus,
    )
    if (nextStatus != null) {
        val updated = current.copy(presenceStatus = nextStatus)
        val published = SessionPresenceStore.publish(context, updated, forceImmediate = true)
        if (!published) {
            onRefreshWidget(context)
        }
    } else if ((!hostAvailable || !isSessionConnected) && current.connected) {
        val published = SessionPresenceStore.publish(context, SessionPresenceSnapshot.OFFLINE, forceImmediate = true)
        if (!published) {
            onRefreshWidget(context)
        }
    } else {
        onRefreshWidget(context)
    }
    return nextStatus
}

/** Glance [ActionCallback] that toggles live WebRTC voice mute in place from the presence widget. */
class ToggleVoiceMuteWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val host = resolveWidgetViewerHost(context)
        val liveConnected = host?.session?.state?.value == ConnectionState.CONNECTED
        val _ = performWidgetVoiceMuteToggle(
            context = context,
            isServiceRunning = ViewerService.isRunning,
            hostAvailable = host != null,
            isSessionConnected = liveConnected,
            onToggleVoiceMute = { host?.toggleVoiceMute() },
            readMutedAfterToggle = { host?.session?.voice?.microphoneMuted?.value ?: false },
        )
    }
}

/** Glance [ActionCallback] that toggles Away / Online presence in place from the presence widget. */
class ToggleAwayWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val host = resolveWidgetViewerHost(context)
        val liveConnected = host?.session?.state?.value == ConnectionState.CONNECTED
        val _ = performWidgetAwayToggle(
            context = context,
            isServiceRunning = ViewerService.isRunning,
            hostAvailable = host != null,
            isSessionConnected = liveConnected,
            onSetPresenceStatus = { target -> host?.setPresenceStatus(target) },
        )
    }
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
    val regionTitle = model.regionName?.let { LocaleFormatters.isolateBidi(it) }
        ?: model.regionFallbackRes?.let(context::getString)
        ?: PRESENCE_UNKNOWN_PLACEHOLDER
    val statusBadge = context.getString(model.statusBadgeRes)
    val friendsSummary = model.onlineFriendsCount?.let { count ->
        context.resources.getQuantityString(R.plurals.presence_widget_friends_online, count, count)
    } ?: PRESENCE_UNKNOWN_PLACEHOLDER
    val statusBadgeDescription = context.getString(R.string.presence_widget_status_badge_cd, statusBadge)
    val voiceBadgeRes = model.voiceStatusBadgeRes()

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
                                    color = PresenceWidgetColors.secondaryTextOnSurface,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                maxLines = 2,
                            )
                            Text(
                                text = regionTitle,
                                style = TextStyle(
                                    color = PresenceWidgetColors.textOnSurface,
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
                                    color = badgeForeground,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                maxLines = 2,
                            )
                        }
                        if (voiceBadgeRes != null) {
                            val voiceBadgeText = context.getString(voiceBadgeRes)
                            val voiceBadgeDescription = context.getString(
                                R.string.qs_tile_content_description,
                                context.getString(R.string.qs_tile_voice_mute_label),
                                voiceBadgeText,
                            )
                            val (voicePillBg, voicePillFg) = if (model.isVoiceMuted) {
                                PresenceWidgetColors.accentVoiceMuted to PresenceWidgetColors.textOnVoiceMutedBadge
                            } else {
                                PresenceWidgetColors.accentVoiceLive to PresenceWidgetColors.textOnVoiceLiveBadge
                            }
                            val voiceIconRes = if (model.isVoiceMuted) {
                                R.drawable.ic_qs_voice_mic_off
                            } else {
                                R.drawable.ic_qs_voice_mic
                            }
                            Spacer(modifier = GlanceModifier.width(6.dp))
                            Row(
                                modifier = GlanceModifier
                                    .background(voicePillBg)
                                    .cornerRadius(10.dp)
                                    .semantics { contentDescription = voiceBadgeDescription }
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.Vertical.CenterVertically,
                            ) {
                                Image(
                                    provider = ImageProvider(voiceIconRes),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(voicePillFg),
                                    modifier = GlanceModifier.size(12.dp),
                                )
                                Spacer(modifier = GlanceModifier.width(4.dp))
                                Text(
                                    text = voiceBadgeText,
                                    style = TextStyle(
                                        color = voicePillFg,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    maxLines = 1,
                                )
                            }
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
                                color = PresenceWidgetColors.secondaryTextOnSurface,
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
                                        color = PresenceWidgetColors.textOnUnreadBadge,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                    Spacer(modifier = GlanceModifier.height(if (isCompact) 6.dp else 8.dp))
                }
            }

            if (!isCompact && model.isConnected) {
                item {
                    val voiceToggle = mapWidgetVoiceToggle(model)
                    val awayToggle = mapWidgetAwayToggle(model)
                    val (voiceBg, voiceFg) = when {
                        !voiceToggle.isEnabled -> PresenceWidgetColors.toggleDisabledBackground to PresenceWidgetColors.textOnDisabledToggle
                        voiceToggle.isLive -> PresenceWidgetColors.accentVoiceLive to PresenceWidgetColors.textOnVoiceLiveBadge
                        else -> PresenceWidgetColors.accentVoiceMuted to PresenceWidgetColors.textOnVoiceMutedBadge
                    }
                    val voiceLabel = context.getString(voiceToggle.labelRes)
                    val voiceAccessibleLabel = if (voiceToggle.isEnabled) {
                        context.getString(
                            R.string.qs_tile_content_description,
                            voiceLabel,
                            context.getString(voiceToggle.actionHintRes),
                        )
                    } else {
                        context.getString(
                            R.string.qs_tile_content_description,
                            context.getString(voiceToggle.actionHintRes),
                            voiceLabel,
                        )
                    }
                    val (awayBg, awayFg) = if (awayToggle.isActive) {
                        PresenceWidgetColors.accentAway to PresenceWidgetColors.textOnAwayBadge
                    } else {
                        PresenceWidgetColors.chipBackground to PresenceWidgetColors.textOnChip
                    }
                    val awayLabel = context.getString(awayToggle.labelRes)
                    val awayAccessibleLabel = context.getString(
                        R.string.qs_tile_content_description,
                        context.getString(awayToggle.accessibilityPrefixRes),
                        context.getString(awayToggle.accessibilityStateRes),
                    )
                    Column(modifier = GlanceModifier.fillMaxWidth()) {
                        Row(
                            modifier = GlanceModifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Vertical.CenterVertically,
                        ) {
                            WidgetToggleChip(
                                label = voiceLabel,
                                accessibleLabel = voiceAccessibleLabel,
                                iconRes = voiceToggle.iconRes,
                                backgroundColor = voiceBg,
                                foregroundColor = voiceFg,
                                modifier = GlanceModifier
                                    .defaultWeight()
                                    .let { base ->
                                        if (voiceToggle.isEnabled) {
                                            base.clickable(actionRunCallback<ToggleVoiceMuteWidgetAction>())
                                        } else {
                                            base
                                        }
                                    },
                            )
                            Spacer(modifier = GlanceModifier.width(8.dp))
                            WidgetToggleChip(
                                label = awayLabel,
                                accessibleLabel = awayAccessibleLabel,
                                iconRes = R.drawable.ic_qs_presence_away,
                                backgroundColor = awayBg,
                                foregroundColor = awayFg,
                                modifier = GlanceModifier
                                    .defaultWeight()
                                    .clickable(actionRunCallback<ToggleAwayWidgetAction>()),
                            )
                        }
                        Spacer(modifier = GlanceModifier.height(8.dp))
                    }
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
private fun WidgetToggleChip(
    label: String,
    accessibleLabel: String,
    @DrawableRes iconRes: Int,
    backgroundColor: ColorProvider,
    foregroundColor: ColorProvider,
    modifier: GlanceModifier = GlanceModifier,
) {
    Box(
        modifier = modifier
            .background(backgroundColor)
            .cornerRadius(10.dp)
            .semantics { contentDescription = accessibleLabel },
        contentAlignment = Alignment.Center,
    ) {
        Spacer(modifier = GlanceModifier.height(PresenceGlanceWidget.MIN_TOUCH_TARGET_HEIGHT))
        Row(
            modifier = GlanceModifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Vertical.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(iconRes),
                contentDescription = null,
                colorFilter = ColorFilter.tint(foregroundColor),
                modifier = GlanceModifier.size(16.dp),
            )
            Spacer(modifier = GlanceModifier.width(6.dp))
            Text(
                text = label,
                style = TextStyle(
                    color = foregroundColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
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
                color = PresenceWidgetColors.textOnChip,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 2,
        )
    }
}
