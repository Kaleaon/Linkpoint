package app.linkpoint.viewer

import android.app.NotificationManager
import android.content.Context
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.tiles.requestQuickSettingsTilesRefresh
import app.linkpoint.viewer.update.UpdateNotifications
import app.linkpoint.viewer.voice.VoiceCallNotifications
import app.linkpoint.viewer.wear.WearPresencePublisher
import app.linkpoint.viewer.widgets.PresenceGlanceWidget

/**
 * Coordinates refreshing all Android system surfaces outside the main Compose window whenever
 * the in-app language changes or the system configuration locale updates.
 */
object LocaleRefreshCoordinator {
    @Volatile
    internal var refreshObserverForTest: ((Context) -> Unit)? = null

    /**
     * Re-registers notification channels for [BackgroundNotificationManager],
     * [VoiceCallNotifications], [UpdateNotifications], [ViewerService], [LocalGridService], and
     * [McpBridgeService], refreshes any active foreground, update-ready, and parcel audio media
     * notifications, restarts active on-device voice live caption sessions with the updated app
     * locale, pushes an update to [PresenceGlanceWidget], requests a refresh for Quick Settings
     * tiles, and re-publishes dynamic launcher shortcuts.
     */
    fun refresh(context: Context) {
        refreshObserverForTest?.invoke(context)
        val appContext = context.applicationContext ?: context
        val app = appContext as? LinkpointApp
        refreshInternal(
            refreshBackgroundNotifications = {
                val manager = app?.hostOrNull?.backgroundNotifications
                if (manager != null) {
                    manager.ensureChannelsRegistered(context)
                } else {
                    val prefs = Prefs(appContext)
                    AndroidBackgroundNotificationPoster(
                        context = context,
                        channelConfigProvider = backgroundNotificationChannelConfigProvider(prefs),
                        onChannelRevisionUpdated = { channel, nextRevision ->
                            prefs.setNotificationChannelRevision(channel.channelId, nextRevision)
                        },
                    ).ensureChannelsRegistered()
                }
            },
            refreshVoiceCallNotifications = {
                val nm = context.getSystemService(NotificationManager::class.java)
                if (nm != null) {
                    val host = app?.hostOrNull
                    if (host != null) {
                        VoiceCallNotifications.ensureChannels(
                            context = context,
                            nm = nm,
                            incomingRevision = host.incomingVoiceCallChannelRevision.value,
                            incomingToneUri = host.incomingVoiceCallRingtoneUri.value,
                            missedRevision = host.missedVoiceCallChannelRevision.value,
                            missedToneUri = host.missedVoiceCallToneUri.value,
                        )
                    } else {
                        VoiceCallNotifications.ensureChannels(context, nm)
                    }
                }
                VoiceCallNotifications.refreshActiveNotifications(context)
            },
            refreshMcpApprovalNotifications = {
                val host = app?.hostOrNull
                host?.mcpApprovalNotifications?.refreshActiveNotification(context)
            },
            refreshUpdateNotifications = {
                val host = app?.hostOrNull
                if (host != null) {
                    UpdateNotifications.ensureChannel(
                        context = context,
                        revision = host.appUpdatesChannelRevision.value,
                        toneUri = host.appUpdatesToneUri.value,
                    )
                } else {
                    UpdateNotifications.ensureChannel(context)
                }
                UpdateNotifications.refreshActiveNotification(context)
            },
            refreshViewerService = {
                ViewerService.ensureNotificationChannel(context)
                ViewerService.refreshActiveNotification(context)
            },
            refreshParcelAudioMedia = {
                val host = app?.hostOrNull
                host?.refreshParcelAudioLocale(context)
            },
            refreshVoiceLiveCaptions = {
                val host = app?.hostOrNull
                host?.refreshVoiceLiveCaptionsLocale(context)
            },
            refreshLocalGridService = {
                LocalGridService.ensureNotificationChannel(context)
                LocalGridService.refreshActiveNotification(context)
            },
            refreshMcpBridgeService = {
                McpBridgeService.ensureNotificationChannel(context)
                McpBridgeService.refreshActiveNotification(context)
            },
            refreshPresenceWidget = {
                PresenceGlanceWidget.pushUpdate(context)
            },
            refreshQuickSettingsTiles = {
                requestQuickSettingsTilesRefresh(context)
            },
            refreshLauncherShortcuts = {
                val host = app?.hostOrNull
                if (host != null) {
                    LauncherShortcutPublisher.publish(
                        context = context,
                        savedAccounts = host.savedAccounts.value,
                        favoriteLandmarks = host.session.favoriteLandmarks.value,
                    )
                }
            },
            refreshPresenceConfig = {
                val host = app?.hostOrNull
                host?.refreshPresenceConfigForLocale(context)
            },
            refreshWearLocale = {
                val _ = WearPresencePublisher.publishLocaleUpdate(appContext)
            },
        )
    }

    internal fun refreshInternal(
        refreshBackgroundNotifications: () -> Unit,
        refreshVoiceCallNotifications: () -> Unit = {},
        refreshMcpApprovalNotifications: () -> Unit = {},
        refreshUpdateNotifications: () -> Unit = {},
        refreshViewerService: () -> Unit,
        refreshParcelAudioMedia: () -> Unit = {},
        refreshVoiceLiveCaptions: () -> Unit = {},
        refreshLocalGridService: () -> Unit,
        refreshMcpBridgeService: () -> Unit,
        refreshPresenceWidget: () -> Unit,
        refreshQuickSettingsTiles: () -> Unit,
        refreshLauncherShortcuts: () -> Unit = {},
        refreshPresenceConfig: () -> Unit = {},
        refreshWearLocale: () -> Unit = {},
    ) {
        val _ = runCatching { refreshBackgroundNotifications() }
        val _ = runCatching { refreshVoiceCallNotifications() }
        val _ = runCatching { refreshMcpApprovalNotifications() }
        val _ = runCatching { refreshUpdateNotifications() }
        val _ = runCatching { refreshViewerService() }
        val _ = runCatching { refreshParcelAudioMedia() }
        val _ = runCatching { refreshVoiceLiveCaptions() }
        val _ = runCatching { refreshLocalGridService() }
        val _ = runCatching { refreshMcpBridgeService() }
        val _ = runCatching { refreshPresenceWidget() }
        val _ = runCatching { refreshQuickSettingsTiles() }
        val _ = runCatching { refreshLauncherShortcuts() }
        val _ = runCatching { refreshPresenceConfig() }
        val _ = runCatching { refreshWearLocale() }
    }
}
