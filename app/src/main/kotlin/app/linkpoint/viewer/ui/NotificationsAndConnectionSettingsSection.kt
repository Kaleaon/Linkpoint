package app.linkpoint.viewer.ui

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.BackgroundNotificationManager
import app.linkpoint.viewer.KeywordAlertMatcher
import app.linkpoint.viewer.KeywordHighlightStyle
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.net.CellularDataSaverMode
import app.linkpoint.viewer.net.CellularDataSaverPolicy
import app.linkpoint.viewer.net.CellularDataSaverPreset
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.KeywordAlertStyleResolver
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.ResolvedKeywordAlertStyle
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.KeywordAlertBadge
import app.linkpoint.viewer.ui.components.LinkifiedMessageText
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.voice.VoiceCallNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val SETTINGS_KEYWORD_ALERTS_PANEL_KEY = "settings_keyword_alerts_panel"
internal const val SETTINGS_NOTIFICATIONS_PANEL_KEY = "settings_notifications_panel"
internal const val SETTINGS_CONNECTION_PANEL_KEY = "settings_connection_panel"

@Composable
internal fun resolveKeywordAlertStyle(
    style: KeywordHighlightStyle,
    baseSurface: Color = MaterialTheme.colorScheme.surfaceContainer,
): ResolvedKeywordAlertStyle {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    return remember(style, cs, lp, baseSurface) {
        KeywordAlertStyleResolver.resolve(
            style = style,
            colorScheme = cs,
            linkpointColors = lp,
            baseSurface = baseSurface,
        )
    }
}

@Composable
internal fun resolveKeywordHighlightColor(style: KeywordHighlightStyle): Color = resolveKeywordAlertStyle(style).chipAccent

/**
 * Top-level Keyword Alerts panel in Settings for configuring custom chat keywords, avatar name
 * matching, whole-word boundaries, watched channel scopes, themed highlight accent, live preview,
 * and dedicated Keyword Alerts notification tone controls.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeywordAlertsSettingsPanel(
    host: ViewerHost,
    presetGroup: PaletteFamily,
    modifier: Modifier = Modifier,
    collapsible: Boolean = false,
    expanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null,
    collapseToggleTestTag: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val config by host.keywordAlertConfig.collectAsState()
    val toneUris by host.notificationToneUris.collectAsState()
    val revisions by host.notificationChannelRevisions.collectAsState()

    val channel = BackgroundNotificationChannel.KEYWORD_ALERTS
    val storedTone = toneUris[channel]
    val isSilent = Prefs.isSilentNotificationTone(storedTone)
    val defaultToneLabel = stringResource(R.string.sound_notif_tone_default)
    val silentToneLabel = stringResource(R.string.sound_notif_tone_silent)
    val resolvedToneTitle = rememberResolvedNotificationToneTitle(
        context = ctx,
        toneUri = storedTone,
        defaultLabel = defaultToneLabel,
        silentLabel = silentToneLabel,
    )

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                host.stopNotificationTonePreview()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            host.stopNotificationTonePreview()
        }
    }

    val ringtonePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val pickedUri = result.data?.let { data ->
                IntentCompat.getParcelableExtra(
                    data,
                    RingtoneManager.EXTRA_RINGTONE_PICKED_URI,
                    Uri::class.java,
                )
            }
            val mappedTone = mapPickedNotificationToneUri(
                pickedUriString = pickedUri?.toString(),
                defaultUriString = Settings.System.DEFAULT_NOTIFICATION_URI?.toString(),
            )
            host.setNotificationTone(channel, mappedTone)
        }
    }

    val keywordAlertsTitle = stringResource(R.string.settings_keyword_alerts_title)
    val pickerTitle = stringResource(R.string.sound_notif_picker_title, keywordAlertsTitle)
    val previewCd = stringResource(R.string.sound_notif_preview_cd, keywordAlertsTitle)

    fun launchTonePicker() {
        host.stopNotificationTonePreview()
        val defaultUri: Uri? = Settings.System.DEFAULT_NOTIFICATION_URI
        val existingUri: Uri? = when {
            isSilent -> null
            !storedTone.isNullOrBlank() -> runCatching { storedTone.toUri() }.getOrNull() ?: defaultUri
            else -> defaultUri
        }
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, pickerTitle)
            if (defaultUri != null) {
                putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, defaultUri)
            }
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
        }
        val _ = ringtonePickerLauncher.safeLaunch(intent)
    }

    fun previewTone() {
        val _ = host.previewNotificationTone(channel)
    }

    fun openChannelSettings() {
        val activeRevision = (revisions[channel] ?: 1).coerceAtLeast(1)
        scope.launch {
            withContext(Dispatchers.IO) {
                host.backgroundNotifications.ensureChannelsRegistered()
            }
            val _ = runCatching {
                val intent = BackgroundNotificationManager.buildChannelSettingsIntent(
                    packageName = ctx.packageName,
                    channel = channel,
                    revision = activeRevision,
                )
                if (ctx !is Activity) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
            }
        }
    }

    val panelAccent = SettingsThemeStyle.sectionAccent(SettingsSectionRole.NOTIFICATIONS, presetGroup, cs, lp)
    val highlightStyle = resolveKeywordAlertStyle(config.highlightStyle)
    val previewKeywordsFallback = stringResource(R.string.settings_keyword_alerts_input_placeholder)
    val previewMatcher = remember(config, host.session.selfName, previewKeywordsFallback) {
        val previewConfig = if (config.rawKeywords.isBlank() && !config.includeAvatarName) {
            config.copy(rawKeywords = previewKeywordsFallback)
        } else if (config.rawKeywords.isBlank() && host.session.selfName.isNullOrBlank()) {
            config.copy(rawKeywords = previewKeywordsFallback)
        } else {
            config
        }
        KeywordAlertMatcher.compile(previewConfig, host.session.selfName)
    }
    val previewBody = stringResource(R.string.settings_keyword_alerts_preview_body)
    val isPreviewMatch = remember(previewMatcher, previewBody) {
        previewMatcher.findMatchesForPreview(previewBody).isNotEmpty()
    }
    val keywordAlertStateA11y = stringResource(R.string.chat_keyword_alert_state_a11y)

    ThemedToolPanel(
        title = keywordAlertsTitle,
        subtitle = stringResource(R.string.settings_keyword_alerts_subtitle),
        accentColor = panelAccent,
        collapsible = collapsible,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        collapseToggleTestTag = collapseToggleTestTag,
        modifier = modifier.testTag(SETTINGS_KEYWORD_ALERTS_PANEL_KEY),
    ) {
        ThemedSwitchRow(
            title = stringResource(R.string.settings_keyword_alerts_enable_title),
            summary = stringResource(R.string.settings_keyword_alerts_enable_summary),
            checked = config.enabled,
            onCheckedChange = host::setKeywordAlertsEnabled,
            modifier = Modifier.testTag("settings_keyword_alerts_enabled_toggle"),
        )
        ThemedTextField(
            value = config.rawKeywords,
            onValueChange = host::setKeywordAlertsList,
            label = { Text(stringResource(R.string.settings_keyword_alerts_input_label)) },
            placeholder = { Text(previewKeywordsFallback) },
            supportingText = { Text(stringResource(R.string.settings_keyword_alerts_input_hint)) },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_keyword_alerts_input"),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.settings_keyword_alerts_include_avatar_title),
            checked = config.includeAvatarName,
            onCheckedChange = host::setKeywordAlertsIncludeAvatarName,
            modifier = Modifier.testTag("settings_keyword_alerts_avatar_name_toggle"),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.settings_keyword_alerts_whole_words_title),
            checked = config.wholeWordsOnly,
            onCheckedChange = host::setKeywordAlertsWholeWords,
            modifier = Modifier.testTag("settings_keyword_alerts_whole_words_toggle"),
        )
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_keyword_alerts_watch_channels_label),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedHudChip(
                    label = stringResource(R.string.sound_notif_channel_local_chat_title),
                    checked = config.watchLocalChat,
                    onClick = { host.setKeywordAlertsWatchLocal(!config.watchLocalChat) },
                    modifier = Modifier.testTag("settings_keyword_scope_local"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.sound_notif_channel_private_im_title),
                    checked = config.watchPrivateIm,
                    onClick = { host.setKeywordAlertsWatchPrivateIm(!config.watchPrivateIm) },
                    modifier = Modifier.testTag("settings_keyword_scope_private_im"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.sound_notif_channel_group_chat_title),
                    checked = config.watchGroupChat,
                    onClick = { host.setKeywordAlertsWatchGroup(!config.watchGroupChat) },
                    modifier = Modifier.testTag("settings_keyword_scope_group"),
                )
            }
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_keyword_alerts_highlight_style_label),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val styleOptions = listOf(
                    KeywordHighlightStyle.AMBER to R.string.settings_keyword_highlight_amber,
                    KeywordHighlightStyle.PRIMARY to R.string.settings_keyword_highlight_primary,
                    KeywordHighlightStyle.TERTIARY to R.string.settings_keyword_highlight_tertiary,
                    KeywordHighlightStyle.ERROR to R.string.settings_keyword_highlight_alert,
                )
                for ((style, labelRes) in styleOptions) {
                    ThemedHudChip(
                        label = stringResource(labelRes),
                        selected = config.highlightStyle == style,
                        accent = resolveKeywordHighlightColor(style),
                        onClick = { host.setKeywordAlertsHighlightStyle(style) },
                        modifier = Modifier.testTag("settings_keyword_highlight_${style.key}"),
                    )
                }
            }
        }
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = if (isPreviewMatch) highlightStyle.bubbleSurface else cs.surfaceContainer,
            border = BorderStroke(
                1.dp,
                if (isPreviewMatch) highlightStyle.bubbleBorder else cs.outlineVariant,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    if (isPreviewMatch) {
                        stateDescription = keywordAlertStateA11y
                    }
                }
                .testTag("settings_keyword_alerts_preview_bubble"),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_keyword_alerts_preview_sender),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isPreviewMatch) highlightStyle.bodyText else cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = "· ${stringResource(R.string.settings_keyword_alerts_preview_time)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                    if (isPreviewMatch) {
                        KeywordAlertBadge(
                            style = highlightStyle,
                            modifier = Modifier.testTag("settings_keyword_alerts_preview_badge"),
                        )
                    }
                }
                LinkifiedMessageText(
                    messageId = "settings_keyword_preview",
                    rawText = previewBody,
                    onLinkClick = {},
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isPreviewMatch) highlightStyle.bodyText else cs.onSurface,
                    keywordMatcher = previewMatcher,
                    keywordHighlightColor = highlightStyle.spanForeground,
                    keywordAlertStyle = highlightStyle,
                    ignoreKeywordScope = true,
                )
            }
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_keyword_alerts_tone_actions"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedButton(
                onClick = ::launchTonePicker,
                enabled = config.enabled,
                variant = ThemedButtonVariant.OUTLINED,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("settings_keyword_alerts_choose_tone"),
            ) {
                Column(horizontalAlignment = Alignment.Start) {
                    Text(
                        text = stringResource(R.string.sound_notif_choose_tone),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = resolvedToneTitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            ThemedButton(
                onClick = ::previewTone,
                enabled = config.enabled && !isSilent,
                variant = ThemedButtonVariant.OUTLINED,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                playInteractionSound = false,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("settings_keyword_alerts_preview_tone"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = previewCd,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.sound_notif_preview),
                )
            }
            ThemedButton(
                onClick = ::openChannelSettings,
                enabled = config.enabled,
                variant = ThemedButtonVariant.TEXT,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("settings_keyword_alerts_os_settings"),
            ) {
                Text(
                    text = stringResource(R.string.sound_notif_os_settings),
                )
            }
        }
    }
}

/**
 * Compact Notification Alerts summary card in Settings showing how many of the five unified
 * background notification categories are active, navigating directly to the
 * Notification Alerts & Tones panel in [SoundScreen], and exposing Incoming Voice Call Alerts
 * and Floating Chat Bubbles controls.
 */
@Composable
internal fun NotificationsSettingsPanel(
    host: ViewerHost,
    presetGroup: PaletteFamily,
    modifier: Modifier = Modifier,
    onOpenSoundNotifications: () -> Unit = {},
    collapsible: Boolean = false,
    expanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null,
    collapseToggleTestTag: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val notifyIncomingVoiceCalls by host.notifyIncomingVoiceCalls.collectAsState()
    val notifyMissedVoiceCalls by host.notifyMissedVoiceCalls.collectAsState()
    val notifyAppUpdates by host.notifyAppUpdates.collectAsState()
    val incomingVoiceCallChannelRevision by host.incomingVoiceCallChannelRevision.collectAsState()
    val incomingVoiceCallRingtoneUri by host.incomingVoiceCallRingtoneUri.collectAsState()
    val notifyPrivateIm by host.notifyPrivateIm.collectAsState()
    val notifyGroupChat by host.notifyGroupChat.collectAsState()
    val notifyInventoryOffers by host.notifyInventoryOffers.collectAsState()
    val notifyWorldAlerts by host.notifyWorldAlerts.collectAsState()
    val notifyLocalChat by host.notifyLocalChat.collectAsState()
    val notifyRadarAlerts by host.notifyRadarAlerts.collectAsState()
    val notifyMcpApprovals by host.notifyMcpApprovals.collectAsState()
    val notifyEventReminders by host.notifyEventReminders.collectAsState()
    val radarAlertChatRange by host.radarAlertChatRange.collectAsState()
    val radarAlertDrawDistance by host.radarAlertDrawDistance.collectAsState()
    val radarAlertRegion by host.radarAlertRegion.collectAsState()
    val radarAlertLocalChat by host.radarAlertLocalChat.collectAsState()
    val radarAlertToast by host.radarAlertToast.collectAsState()
    val radarAlertSound by host.radarAlertSound.collectAsState()
    val keywordAlertConfig by host.keywordAlertConfig.collectAsState()
    val notifyChatBubbles by host.notifyChatBubbles.collectAsState()
    val permissionVersion by host.notificationPermissionVersion.collectAsState()

    var osNotificationsEnabled by remember(ctx, permissionVersion) {
        mutableStateOf(isOsNotificationsEnabled(ctx))
    }
    var postNotificationsGranted by remember(ctx, permissionVersion) {
        mutableStateOf(isPostNotificationsPermissionGranted(ctx))
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, ctx) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                osNotificationsEnabled = isOsNotificationsEnabled(ctx)
                postNotificationsGranted = isPostNotificationsPermissionGranted(ctx)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val requestNotificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        host.onNotificationPermissionResult(granted)
        osNotificationsEnabled = isOsNotificationsEnabled(ctx)
        postNotificationsGranted = isPostNotificationsPermissionGranted(ctx)
    }

    val extraChannelStates = listOf(
        notifyIncomingVoiceCalls to stringResource(R.string.sound_notif_channel_voice_incoming_call_title),
        notifyMissedVoiceCalls to stringResource(R.string.sound_notif_channel_voice_missed_call_title),
        notifyAppUpdates to stringResource(R.string.sound_notif_channel_app_updates_title),
    )
    val totalNotificationChannels = BackgroundNotificationChannel.entries.size + extraChannelStates.size
    val activeLabels = BackgroundNotificationChannel.entries.mapNotNull { channel ->
        val enabled = when (channel) {
            BackgroundNotificationChannel.PRIVATE_IM -> notifyPrivateIm
            BackgroundNotificationChannel.GROUP_CHAT -> notifyGroupChat
            BackgroundNotificationChannel.LOCAL_CHAT -> notifyLocalChat
            BackgroundNotificationChannel.INVENTORY_OFFERS -> notifyInventoryOffers
            BackgroundNotificationChannel.WORLD_ALERTS -> notifyWorldAlerts
            BackgroundNotificationChannel.RADAR_ALERTS -> notifyRadarAlerts
            BackgroundNotificationChannel.KEYWORD_ALERTS -> keywordAlertConfig.enabled
            BackgroundNotificationChannel.MCP_APPROVALS -> notifyMcpApprovals
            BackgroundNotificationChannel.EVENT_REMINDERS -> notifyEventReminders
        }
        if (!enabled) return@mapNotNull null
        when (channel) {
            BackgroundNotificationChannel.PRIVATE_IM -> stringResource(R.string.sound_notif_channel_private_im_title)
            BackgroundNotificationChannel.GROUP_CHAT -> stringResource(R.string.sound_notif_channel_group_chat_title)
            BackgroundNotificationChannel.LOCAL_CHAT -> stringResource(R.string.sound_notif_channel_local_chat_title)
            BackgroundNotificationChannel.INVENTORY_OFFERS -> stringResource(R.string.sound_notif_channel_inventory_offers_title)
            BackgroundNotificationChannel.WORLD_ALERTS -> stringResource(R.string.sound_notif_channel_world_alerts_title)
            BackgroundNotificationChannel.RADAR_ALERTS -> stringResource(R.string.sound_notif_channel_radar_alerts_title)
            BackgroundNotificationChannel.KEYWORD_ALERTS -> stringResource(R.string.sound_notif_channel_keyword_alerts_title)
            BackgroundNotificationChannel.MCP_APPROVALS -> stringResource(R.string.sound_notif_channel_mcp_approvals_title)
            BackgroundNotificationChannel.EVENT_REMINDERS -> stringResource(R.string.notif_channel_event_reminders_name)
        }
    } + extraChannelStates.mapNotNull { (enabled, label) -> if (enabled) label else null }

    val panelAccent = SettingsThemeStyle.sectionAccent(SettingsSectionRole.NOTIFICATIONS, presetGroup, cs, lp)

    fun openIncomingVoiceCallChannelSettings() {
        var effectiveRevision = incomingVoiceCallChannelRevision
            .coerceAtLeast(VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION)
        val toneUri = incomingVoiceCallRingtoneUri
        scope.launch {
            withContext(Dispatchers.IO) {
                val nm = ctx.getSystemService(NotificationManager::class.java)
                if (nm != null) {
                    VoiceCallNotifications.ensureChannels(
                        context = ctx,
                        nm = nm,
                        incomingRevision = effectiveRevision,
                        incomingToneUri = toneUri,
                        onIncomingRevisionUpdated = { effectiveRevision = it },
                    )
                }
            }
            val _ = runCatching {
                val intent = VoiceCallNotifications.buildIncomingChannelSettingsIntent(
                    packageName = ctx.packageName,
                    revision = effectiveRevision,
                )
                if (ctx !is Activity) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
            }
        }
    }

    fun openAppNotificationSettings() {
        val _ = runCatching {
            val intent = buildAppNotificationSettingsIntent(ctx.packageName)
            if (ctx !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        }
    }

    val canRequestRuntimePermission = shouldRequestRuntimeNotificationPermission(
        sdkInt = Build.VERSION.SDK_INT,
        postNotificationsGranted = postNotificationsGranted,
        alreadyRequested = host.hasRequestedNotificationPermission(),
        shouldShowRationale = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            (ctx as? Activity)?.let {
                it.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            } == true,
    )
    ThemedToolPanel(
        title = stringResource(R.string.settings_notifications_panel_title),
        subtitle = if (osNotificationsEnabled) {
            pluralStringResource(
                R.plurals.settings_notifications_panel_subtitle,
                totalNotificationChannels,
                activeLabels.size,
                totalNotificationChannels,
            )
        } else {
            stringResource(R.string.settings_notifications_panel_subtitle_blocked)
        },
        accentColor = panelAccent,
        collapsible = collapsible,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        collapseToggleTestTag = collapseToggleTestTag,
        modifier = modifier.testTag(SETTINGS_NOTIFICATIONS_PANEL_KEY),
    ) {
        if (!osNotificationsEnabled) {
            val errorColors = cs.opaqueContainerColors(ContainerTone.ERROR)
            Surface(
                shape = MaterialTheme.shapes.small,
                color = errorColors.container,
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_notifications_blocked_banner"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.NotificationsOff,
                            contentDescription = null,
                            tint = errorColors.content,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = stringResource(R.string.settings_notifications_blocked_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = errorColors.content,
                        )
                    }
                    Text(
                        text = stringResource(R.string.settings_notifications_blocked_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                    )
                    ThemedButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canRequestRuntimePermission) {
                                host.markNotificationPermissionRequested()
                                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                openAppNotificationSettings()
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
                            .testTag("settings_notifications_enable_button"),
                    ) {
                        Text(
                            stringResource(
                                if (canRequestRuntimePermission) {
                                    R.string.settings_notifications_allow_button
                                } else {
                                    R.string.settings_notifications_open_settings_button
                                },
                            ),
                        )
                    }
                }
            }
        }
        Text(
            text = if (activeLabels.isNotEmpty()) {
                stringResource(R.string.settings_notifications_summary_active, activeLabels.joinToString(", "))
            } else {
                stringResource(R.string.settings_notifications_summary_none)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurface,
        )
        Text(
            text = stringResource(R.string.settings_notifications_summary_hint),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        ThemedButton(
            onClick = {
                host.openSoundTargetKey.value = SOUND_NOTIFICATIONS_PANEL_KEY
                onOpenSoundNotifications()
            },
            modifier = Modifier.testTag("settings_open_sound_notifications_button"),
            variant = ThemedButtonVariant.TONAL,
        ) {
            Icon(
                imageVector = Icons.Filled.Notifications,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.settings_notifications_open_sound_button))
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ThemedSwitchRow(
                title = stringResource(R.string.settings_notify_incoming_voice_calls_title),
                summary = if (notifyIncomingVoiceCalls) {
                    stringResource(R.string.settings_notify_incoming_voice_calls_summary_on)
                } else {
                    stringResource(R.string.settings_notify_incoming_voice_calls_summary_off)
                },
                checked = notifyIncomingVoiceCalls,
                onCheckedChange = { host.setNotifyIncomingVoiceCalls(it) },
                modifier = Modifier.testTag("settings_notify_incoming_voice_calls_toggle"),
            )
            ThemedButton(
                onClick = ::openIncomingVoiceCallChannelSettings,
                modifier = Modifier.testTag("settings_notify_incoming_voice_calls_channel_button"),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Icon(
                    imageVector = Icons.Filled.Notifications,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    stringResource(
                        R.string.settings_notification_channel_shortcut,
                        stringResource(R.string.voice_incoming_channel),
                    ),
                )
            }
        }
        ThemedSwitchRow(
            title = stringResource(R.string.settings_notify_chat_bubbles_title),
            summary = if (notifyChatBubbles) {
                stringResource(R.string.settings_notify_chat_bubbles_summary_on)
            } else {
                stringResource(R.string.settings_notify_chat_bubbles_summary_off)
            },
            checked = notifyChatBubbles,
            onCheckedChange = { host.setNotifyChatBubbles(it) },
            modifier = Modifier.testTag("settings_notify_chat_bubbles_toggle"),
        )
        HorizontalDivider(color = cs.outlineVariant)
        Text(
            text = stringResource(R.string.radar_alerts_sheet_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = cs.primary,
        )
        ThemedSwitchRow(
            title = stringResource(R.string.radar_alert_chat_range_title),
            summary = stringResource(R.string.radar_alert_chat_range_desc),
            checked = radarAlertChatRange,
            onCheckedChange = { host.setRadarAlertChatRange(it) },
            modifier = Modifier.testTag("settings_radar_alert_chat_range_toggle"),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.radar_alert_draw_distance_title),
            summary = stringResource(R.string.radar_alert_draw_distance_desc),
            checked = radarAlertDrawDistance,
            onCheckedChange = { host.setRadarAlertDrawDistance(it) },
            modifier = Modifier.testTag("settings_radar_alert_draw_distance_toggle"),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.radar_alert_region_title),
            summary = stringResource(R.string.radar_alert_region_desc),
            checked = radarAlertRegion,
            onCheckedChange = { host.setRadarAlertRegion(it) },
            modifier = Modifier.testTag("settings_radar_alert_region_toggle"),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.radar_alert_local_chat_title),
            checked = radarAlertLocalChat,
            onCheckedChange = { host.setRadarAlertLocalChat(it) },
            modifier = Modifier.testTag("settings_radar_alert_local_chat_toggle"),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.radar_alert_toast_title),
            checked = radarAlertToast,
            onCheckedChange = { host.setRadarAlertToast(it) },
            modifier = Modifier.testTag("settings_radar_alert_toast_toggle"),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.radar_alert_sound_title),
            checked = radarAlertSound,
            onCheckedChange = { host.setRadarAlertSound(it) },
            modifier = Modifier.testTag("settings_radar_alert_sound_toggle"),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.radar_alert_background_title),
            summary = stringResource(R.string.radar_alert_background_desc),
            checked = notifyRadarAlerts,
            onCheckedChange = { host.setNotifyRadarAlerts(it) },
            modifier = Modifier.testTag("settings_radar_alert_background_toggle"),
        )
    }
}

/**
 * Top-level Connection & Background settings panel exposing auto-reconnect, Wi-Fi keep-awake,
 * and Android battery optimization status with ON_RESUME refresh.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConnectionSettingsPanel(
    host: ViewerHost,
    presetGroup: PaletteFamily,
    modifier: Modifier = Modifier,
    collapsible: Boolean = false,
    expanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null,
    collapseToggleTestTag: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val ctx = LocalContext.current

    val autoReconnect by host.autoReconnect.collectAsState()
    val keepWifiOn by host.keepWifiOn.collectAsState()
    val androidHandoffEnabled by host.androidHandoffEnabled.collectAsState()
    val localHandoffReleaseEnabled by host.localHandoffReleaseEnabled.collectAsState()
    val dataSaverMode by host.cellularDataSaverMode.collectAsState()
    val dataSaverPreset by host.cellularDataSaverPreset.collectAsState()
    val dataBudgetMb by host.cellularDataBudgetMb.collectAsState()
    val dataSaverActive by host.cellularDataSaverActive.collectAsState()
    val meteredSessionBytes by host.meteredSessionBytes.collectAsState()
    val budgetWarningActive by host.cellularBudgetWarningActive.collectAsState()
    var batteryComplianceState by remember(ctx) {
        mutableStateOf(readBatteryComplianceState(ctx))
    }
    var batterySettingsUnavailable by remember(ctx) { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, ctx, host) {
        host.refreshMeteredTrafficSample()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                host.refreshMeteredTrafficSample()
                batteryComplianceState = readBatteryComplianceState(ctx)
                batterySettingsUnavailable = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val panelAccent = SettingsThemeStyle.sectionAccent(SettingsSectionRole.CONNECTIVITY, presetGroup, cs, lp)
    val reconnectSubtitle = stringResource(
        if (autoReconnect) {
            R.string.settings_connection_subtitle_reconnect_on
        } else {
            R.string.settings_connection_subtitle_reconnect_off
        },
    )
    val batterySubtitle = stringResource(
        when (batteryComplianceState) {
            BatteryComplianceState.UNRESTRICTED -> R.string.settings_connection_subtitle_battery_unrestricted
            BatteryComplianceState.OPTIMIZED -> R.string.settings_connection_subtitle_battery_optimized
            BatteryComplianceState.RESTRICTED -> R.string.settings_connection_subtitle_battery_restricted
        },
    )

    ThemedToolPanel(
        title = stringResource(R.string.settings_connection_panel_title),
        subtitle = stringResource(
            R.string.settings_connection_panel_subtitle,
            reconnectSubtitle,
            batterySubtitle,
        ),
        accentColor = panelAccent,
        collapsible = collapsible,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        collapseToggleTestTag = collapseToggleTestTag,
        modifier = modifier.testTag(SETTINGS_CONNECTION_PANEL_KEY),
    ) {
        ThemedSwitchRow(
            title = stringResource(R.string.settings_connection_auto_reconnect_title),
            summary = if (autoReconnect) {
                stringResource(R.string.settings_connection_auto_reconnect_summary_on)
            } else {
                stringResource(R.string.settings_connection_auto_reconnect_summary_off)
            },
            checked = autoReconnect,
            onCheckedChange = { host.setAutoReconnect(it) },
            modifier = Modifier.testTag("settings_auto_reconnect_toggle"),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.settings_background_keep_wifi_on_title),
            summary = if (keepWifiOn) {
                stringResource(R.string.settings_background_keep_wifi_on_summary_on)
            } else {
                stringResource(R.string.settings_background_keep_wifi_on_summary_off)
            },
            checked = keepWifiOn,
            onCheckedChange = { host.setKeepWifiOn(it) },
            modifier = Modifier.testTag("settings_keep_wifi_on_toggle"),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
                .clip(MaterialTheme.shapes.small)
                .audioClickable(role = Role.Button) {
                    val outcome = openBatteryOptimizationSettings(ctx)
                    batterySettingsUnavailable = outcome == BatterySettingsLaunchOutcome.UNAVAILABLE
                }
                .padding(vertical = 6.dp)
                .testTag("settings_battery_optimization_row"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_background_battery_opt_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurface,
                )
                Text(
                    text = stringResource(
                        when (batteryComplianceState) {
                            BatteryComplianceState.UNRESTRICTED -> R.string.settings_background_battery_opt_unrestricted
                            BatteryComplianceState.OPTIMIZED -> R.string.settings_background_battery_opt_optimized
                            BatteryComplianceState.RESTRICTED -> R.string.settings_background_battery_opt_restricted
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
            val (badgeContainerColor, badgeContentColor) = when (batteryComplianceState) {
                BatteryComplianceState.UNRESTRICTED -> cs.primaryContainer to cs.onPrimaryContainer
                BatteryComplianceState.OPTIMIZED -> cs.surfaceVariant to cs.onSurfaceVariant
                BatteryComplianceState.RESTRICTED -> cs.errorContainer to cs.onErrorContainer
            }
            Surface(
                color = badgeContainerColor,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.testTag("settings_battery_optimization_badge"),
            ) {
                Text(
                    text = stringResource(
                        when (batteryComplianceState) {
                            BatteryComplianceState.UNRESTRICTED -> R.string.settings_background_battery_opt_badge_unrestricted
                            BatteryComplianceState.OPTIMIZED -> R.string.settings_background_battery_opt_badge_optimized
                            BatteryComplianceState.RESTRICTED -> R.string.settings_background_battery_opt_badge_restricted
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeContentColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        if (batterySettingsUnavailable) {
            ThemedInlineStatusBanner(
                message = stringResource(R.string.settings_background_battery_opt_unavailable),
                tone = StatusBadgeTone.WARNING,
                liveRegionMode = LiveRegionMode.Polite,
                modifier = Modifier.testTag("settings_battery_optimization_unavailable_notice"),
            )
        }
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_android_handoff_section"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_connection_handoff_section_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
            )
            ThemedSwitchRow(
                title = stringResource(R.string.settings_connection_handoff_enabled_title),
                summary = if (androidHandoffEnabled) {
                    stringResource(R.string.settings_connection_handoff_enabled_summary_on)
                } else {
                    stringResource(R.string.settings_connection_handoff_enabled_summary_off)
                },
                checked = androidHandoffEnabled,
                onCheckedChange = { host.setAndroidHandoffEnabled(it) },
                modifier = Modifier.testTag("settings_android_handoff_toggle"),
            )
            ThemedSwitchRow(
                title = stringResource(R.string.settings_connection_handoff_local_release_title),
                summary = if (localHandoffReleaseEnabled) {
                    stringResource(R.string.settings_connection_handoff_local_release_summary_on)
                } else {
                    stringResource(R.string.settings_connection_handoff_local_release_summary_off)
                },
                checked = localHandoffReleaseEnabled,
                onCheckedChange = { host.setLocalHandoffReleaseEnabled(it) },
                enabled = androidHandoffEnabled,
                modifier = Modifier.testTag("settings_local_handoff_release_toggle"),
            )
        }
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_cellular_data_saver_section"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_cellular_data_saver_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = if (dataSaverActive) cs.primaryContainer else cs.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.testTag("settings_cellular_data_saver_status_badge"),
                ) {
                    Text(
                        text = if (dataSaverActive) {
                            stringResource(R.string.settings_cellular_data_saver_badge_active)
                        } else {
                            stringResource(R.string.settings_cellular_data_saver_badge_standby)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (dataSaverActive) cs.onPrimaryContainer else cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                text = stringResource(R.string.settings_cellular_data_saver_summary),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (mode in CellularDataSaverMode.entries) {
                    val modeLabel = when (mode) {
                        CellularDataSaverMode.OFF -> stringResource(R.string.settings_cellular_data_saver_mode_off)
                        CellularDataSaverMode.AUTO_ON_METERED -> stringResource(R.string.settings_cellular_data_saver_mode_auto)
                        CellularDataSaverMode.ALWAYS_ON -> stringResource(R.string.settings_cellular_data_saver_mode_always)
                    }
                    ThemedHudChip(
                        label = modeLabel,
                        selected = dataSaverMode == mode,
                        accent = panelAccent,
                        role = Role.RadioButton,
                        onClick = { host.setCellularDataSaverMode(mode) },
                        modifier = Modifier.testTag("settings_cellular_mode_${mode.key}"),
                    )
                }
            }
            Text(
                text = stringResource(R.string.settings_cellular_data_saver_preset_title),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurface,
            )
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (preset in CellularDataSaverPreset.entries) {
                    val presetLabel = when (preset) {
                        CellularDataSaverPreset.BALANCED -> stringResource(R.string.settings_cellular_data_saver_preset_balanced)
                        CellularDataSaverPreset.STRICT -> stringResource(R.string.settings_cellular_data_saver_preset_strict)
                    }
                    ThemedHudChip(
                        label = presetLabel,
                        selected = dataSaverPreset == preset,
                        accent = panelAccent,
                        role = Role.RadioButton,
                        onClick = { host.setCellularDataSaverPreset(preset) },
                        modifier = Modifier.testTag("settings_cellular_preset_${preset.key}"),
                    )
                }
            }
            val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
            val sessionMbText = remember(meteredSessionBytes, activeLocaleTags) {
                LocaleFormatters.formatDecimal(
                    CellularDataSaverPolicy.bytesToMegabytes(meteredSessionBytes),
                    decimals = 1,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_cellular_data_saver_usage_label, sessionMbText),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_cellular_session_usage"),
                )
                ThemedButton(
                    onClick = { host.resetMeteredSessionTraffic() },
                    variant = ThemedButtonVariant.TONAL,
                    modifier = Modifier.testTag("settings_cellular_usage_reset"),
                ) {
                    Text(stringResource(R.string.settings_cellular_data_saver_usage_reset))
                }
            }
            Text(
                text = stringResource(R.string.settings_cellular_data_saver_budget_title),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurface,
            )
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (optionMb in CellularDataSaverPolicy.BUDGET_OPTIONS_MB) {
                    val budgetLabel = if (optionMb == 0) {
                        stringResource(R.string.settings_cellular_data_saver_budget_off)
                    } else {
                        stringResource(R.string.settings_cellular_data_saver_budget_mb, optionMb)
                    }
                    ThemedHudChip(
                        label = budgetLabel,
                        selected = dataBudgetMb == optionMb,
                        accent = panelAccent,
                        role = Role.RadioButton,
                        onClick = { host.setCellularDataBudgetMb(optionMb) },
                        modifier = Modifier.testTag("settings_cellular_budget_$optionMb"),
                    )
                }
            }
            if (budgetWarningActive && dataBudgetMb > 0) {
                ThemedInlineStatusBanner(
                    message = stringResource(
                        R.string.settings_cellular_data_saver_budget_warning,
                        sessionMbText,
                        dataBudgetMb,
                    ),
                    tone = StatusBadgeTone.ERROR,
                    liveRegionMode = LiveRegionMode.Assertive,
                    modifier = Modifier.testTag("settings_cellular_budget_warning"),
                )
            }
        }
    }
}

internal fun evaluateOsNotificationsEnabled(
    sdkInt: Int,
    postNotificationsGranted: Boolean,
    areNotificationsEnabled: Boolean,
): Boolean = if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
    postNotificationsGranted && areNotificationsEnabled
} else {
    areNotificationsEnabled
}

internal fun shouldRequestRuntimeNotificationPermission(
    sdkInt: Int,
    postNotificationsGranted: Boolean,
    alreadyRequested: Boolean,
    shouldShowRationale: Boolean,
): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU &&
    !postNotificationsGranted &&
    (!alreadyRequested || shouldShowRationale)

internal fun buildAppNotificationSettingsIntent(packageName: String): Intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
}

private fun isPostNotificationsPermissionGranted(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
    context.checkSelfPermission(
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED

private fun isOsNotificationsEnabled(context: Context): Boolean {
    val postGranted = isPostNotificationsPermissionGranted(context)
    val nm = context.getSystemService(NotificationManager::class.java)
    val nmEnabled = runCatching { nm?.areNotificationsEnabled() ?: true }.getOrDefault(true)
    return evaluateOsNotificationsEnabled(
        sdkInt = Build.VERSION.SDK_INT,
        postNotificationsGranted = postGranted,
        areNotificationsEnabled = nmEnabled,
    )
}

internal enum class BatteryComplianceState {
    UNRESTRICTED,
    OPTIMIZED,
    RESTRICTED,
}

internal enum class BatterySettingsLaunchOutcome {
    OPENED_BATTERY_OPTIMIZATION_LIST,
    OPENED_APP_DETAILS_FALLBACK,
    UNAVAILABLE,
}

internal fun classifyBatteryComplianceState(
    isIgnoringBatteryOptimizations: Boolean,
    isBackgroundRestricted: Boolean,
    isStandbyBucketRestricted: Boolean = false,
): BatteryComplianceState = when {
    isIgnoringBatteryOptimizations -> BatteryComplianceState.UNRESTRICTED
    isBackgroundRestricted || isStandbyBucketRestricted -> BatteryComplianceState.RESTRICTED
    else -> BatteryComplianceState.OPTIMIZED
}

internal fun readBatteryComplianceState(context: Context): BatteryComplianceState {
    val powerManager = context.getSystemService(PowerManager::class.java)
    val activityManager = context.getSystemService(ActivityManager::class.java)
    val usageStatsManager = context.getSystemService(UsageStatsManager::class.java)
    val ignoringBatteryOptimizations = runCatching {
        powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
    }.getOrDefault(false)
    val backgroundRestricted = runCatching {
        activityManager?.isBackgroundRestricted == true
    }.getOrDefault(false)
    val standbyBucketRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching {
            val bucket = usageStatsManager?.appStandbyBucket
            bucket != null && bucket >= UsageStatsManager.STANDBY_BUCKET_RESTRICTED
        }.getOrDefault(false)
    } else {
        false
    }
    return classifyBatteryComplianceState(
        isIgnoringBatteryOptimizations = ignoringBatteryOptimizations,
        isBackgroundRestricted = backgroundRestricted,
        isStandbyBucketRestricted = standbyBucketRestricted,
    )
}

internal fun buildBatteryOptimizationSettingsIntent(): Intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

internal fun launchBatterySettingsWithFallback(
    resolvePrimary: () -> Boolean,
    startPrimary: () -> Unit,
    resolveFallback: () -> Boolean,
    startFallback: () -> Unit,
): BatterySettingsLaunchOutcome {
    if (resolvePrimary() && runCatching { startPrimary() }.isSuccess) {
        return BatterySettingsLaunchOutcome.OPENED_BATTERY_OPTIMIZATION_LIST
    }
    if (resolveFallback() && runCatching { startFallback() }.isSuccess) {
        return BatterySettingsLaunchOutcome.OPENED_APP_DETAILS_FALLBACK
    }
    return BatterySettingsLaunchOutcome.UNAVAILABLE
}

/**
 * Opens Android's battery optimization list, falling back to Linkpoint's package-scoped App Info
 * screen ([Settings.ACTION_APPLICATION_DETAILS_SETTINGS]) when an OEM omits or fails to launch
 * [Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS].
 */
internal fun openBatteryOptimizationSettings(context: Context): BatterySettingsLaunchOutcome {
    val primary = buildBatteryOptimizationSettingsIntent().apply {
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val fallback = buildAppDetailsSettingsIntent(context.packageName).apply {
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return launchBatterySettingsWithFallback(
        resolvePrimary = { primary.resolveActivity(context.packageManager) != null },
        startPrimary = { context.startActivity(primary) },
        resolveFallback = { fallback.resolveActivity(context.packageManager) != null },
        startFallback = { context.startActivity(fallback) },
    )
}
