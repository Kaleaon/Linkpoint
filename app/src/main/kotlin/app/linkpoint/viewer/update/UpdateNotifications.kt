package app.linkpoint.viewer.update

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.Prefs

/**
 * Abstraction for posting and cancelling update-ready notifications so [UpdateController]
 * can be unit-tested without Android system services.
 */
interface UpdateNotificationPoster {
    fun postReadyToInstall(release: ReleaseInfo)
    fun cancel()
}

/**
 * Channel, notification ID, and [MainActivity] deep-link intent contract for completed
 * self-update downloads waiting for the user to bring Linkpoint back to the foreground.
 */
object UpdateNotifications {
    const val CHANNEL_ID = "app_updates"
    const val DEFAULT_CHANNEL_REVISION = Prefs.DEFAULT_APP_UPDATES_CHANNEL_REVISION

    /** Returns the versioned app updates channel ID (`app_updates_v<revision>`). */
    fun channelId(revision: Int = DEFAULT_CHANNEL_REVISION): String = "${CHANNEL_ID}_v${revision.coerceAtLeast(DEFAULT_CHANNEL_REVISION)}"

    /** Dedicated ID well outside ViewerService (1), chat/alerts (2000..3023), and voice (4101..5200). */
    const val NOTIFICATION_ID = 5301
    internal const val REQUEST_CODE_INSTALL = 5301

    @Volatile
    internal var activeRelease: ReleaseInfo? = null

    const val ACTION_INSTALL_READY_UPDATE = "app.linkpoint.viewer.action.INSTALL_READY_UPDATE"
    const val EXTRA_INSTALL_READY_UPDATE = "app.linkpoint.extra.INSTALL_READY_UPDATE"

    fun buildInstallIntent(context: Context): Intent = Intent(context, MainActivity::class.java).apply {
        action = ACTION_INSTALL_READY_UPDATE
        putExtra(EXTRA_INSTALL_READY_UPDATE, true)
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

    fun buildInstallPendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_CODE_INSTALL,
        buildInstallIntent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun buildChannelSettingsIntent(
        packageName: String,
        revision: Int = DEFAULT_CHANNEL_REVISION,
    ): Intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        putExtra(Settings.EXTRA_CHANNEL_ID, channelId(revision))
    }

    fun isInstallReadyIntent(intent: Intent?): Boolean = intent != null && (
        intent.action == ACTION_INSTALL_READY_UPDATE ||
            intent.getBooleanExtra(EXTRA_INSTALL_READY_UPDATE, false)
        )

    fun clearFromIntent(intent: Intent) {
        intent.removeExtra(EXTRA_INSTALL_READY_UPDATE)
        if (intent.action == ACTION_INSTALL_READY_UPDATE) {
            intent.action = null
        }
    }

    fun canPostNotifications(context: Context): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.checkSelfPermission(
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

    fun ensureChannel(
        context: Context,
        revision: Int? = null,
        toneUri: String? = null,
        onRevisionUpdated: (Int) -> Unit = {},
    ) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val localized = LocalizedContextProvider.wrap(context)
        val resolvedRevision = (
            revision ?: runCatching { Prefs(context).appUpdatesChannelRevision }
                .getOrDefault(DEFAULT_CHANNEL_REVISION)
            ).coerceAtLeast(DEFAULT_CHANNEL_REVISION)
        val resolvedToneUri = if (revision != null) {
            toneUri
        } else {
            toneUri ?: runCatching { Prefs(context).appUpdatesToneUri }.getOrNull()
        }
        val _ = runCatching { nm.deleteNotificationChannel(CHANNEL_ID) }
        if (!currentChannelSoundMatches(context, resolvedRevision, resolvedToneUri)) {
            val nextRevision = resolvedRevision + 1
            val _ = runCatching { Prefs(context).appUpdatesChannelRevision = nextRevision }
            val _ = rotateChannel(
                context = context,
                previousRevision = resolvedRevision,
                newRevision = nextRevision,
                toneUri = resolvedToneUri,
            )
            (context.applicationContext as? LinkpointApp)?.hostOrNull?.syncAppUpdatesChannelRevision(nextRevision)
            onRevisionUpdated(nextRevision)
            return
        }
        val channel = createUpdateChannel(
            localized = localized,
            channelId = channelId(resolvedRevision),
            toneUri = resolvedToneUri,
            priorChannel = null,
        )
        nm.createNotificationChannel(channel)
    }

    /**
     * Rotates the app updates Android `NotificationChannel` from [previousRevision] to
     * [newRevision] with [toneUri] and `USAGE_NOTIFICATION`, preserving user OS customizations
     * and deleting the superseded channel ID.
     */
    fun rotateChannel(
        context: Context,
        previousRevision: Int,
        newRevision: Int,
        toneUri: String?,
    ): String {
        val localized = LocalizedContextProvider.wrap(context)
        val nm = localized.getSystemService(NotificationManager::class.java)
            ?: return channelId(newRevision)
        val priorId = channelId(previousRevision)
        val nextId = channelId(newRevision)
        val priorChannel = runCatching {
            nm.getNotificationChannel(priorId) ?: nm.getNotificationChannel(CHANNEL_ID)
        }.getOrNull()
        nm.createNotificationChannel(
            createUpdateChannel(
                localized = localized,
                channelId = nextId,
                toneUri = toneUri,
                priorChannel = priorChannel,
            ),
        )
        if (priorId != nextId) {
            val _ = runCatching { nm.deleteNotificationChannel(priorId) }
        }
        val _ = runCatching { nm.deleteNotificationChannel(CHANNEL_ID) }
        return nextId
    }

    /**
     * Returns `true` when the active app updates `NotificationChannel` at [revision]
     * already matches the expected notification sound for [expectedToneUri] (or when OS channel
     * inspection is unavailable).
     */
    fun currentChannelSoundMatches(
        context: Context,
        revision: Int,
        expectedToneUri: String?,
    ): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return true
        val existing = runCatching { nm.getNotificationChannel(channelId(revision)) }.getOrNull() ?: return true
        if (!Prefs.isSilentNotificationTone(expectedToneUri)) {
            val expectedRawUri = Prefs.normalizeNotificationToneUri(expectedToneUri)?.let { raw ->
                runCatching { raw.toUri() }.getOrNull()
            }
            if (expectedRawUri != null && existing.sound == expectedRawUri) {
                return true
            }
        }
        val expectedSound = resolveNotificationSoundUri(context, expectedToneUri)
        return existing.sound == expectedSound
    }

    private fun createUpdateChannel(
        localized: Context,
        channelId: String,
        toneUri: String?,
        priorChannel: NotificationChannel?,
    ): NotificationChannel {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val importance = priorChannel?.importance ?: NotificationManager.IMPORTANCE_HIGH
        return NotificationChannel(
            channelId,
            localized.getString(R.string.notif_channel_app_updates_name),
            importance,
        ).apply {
            description = localized.getString(R.string.notif_channel_app_updates_desc)
            if (priorChannel != null) {
                val shouldVibrate = priorChannel.shouldVibrate()
                enableVibration(shouldVibrate)
                val pattern = priorChannel.vibrationPattern
                if (shouldVibrate && pattern != null && pattern.isNotEmpty()) {
                    vibrationPattern = pattern.copyOf()
                }
                lightColor = priorChannel.lightColor
                enableLights(priorChannel.shouldShowLights())
                lockscreenVisibility = priorChannel.lockscreenVisibility
                setShowBadge(priorChannel.canShowBadge())
                setBypassDnd(priorChannel.canBypassDnd())
            }
            if (Prefs.isSilentNotificationTone(toneUri)) {
                setSound(null, null)
            } else {
                setSound(resolveNotificationSoundUri(localized, toneUri), audioAttributes)
            }
        }
    }

    internal fun resolveNotificationSoundUri(
        context: Context,
        toneUri: String?,
    ): Uri? {
        if (Prefs.isSilentNotificationTone(toneUri)) return null
        val defaultUri = runCatching {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        }.getOrNull() ?: Settings.System.DEFAULT_NOTIFICATION_URI
        val normalized = Prefs.normalizeNotificationToneUri(toneUri) ?: return defaultUri
        val parsed = runCatching { normalized.toUri() }.getOrNull() ?: return defaultUri
        val playable = runCatching { RingtoneManager.getRingtone(context, parsed) != null }.getOrDefault(false)
        return if (playable) parsed else defaultUri
    }

    internal fun buildNotification(
        context: Context,
        release: ReleaseInfo,
        channelRevision: Int? = null,
        onlyAlertOnce: Boolean = false,
    ): Notification {
        val localized = LocalizedContextProvider.wrap(context)
        val activeChannelId = channelId(
            channelRevision ?: runCatching { Prefs(context).appUpdatesChannelRevision }
                .getOrDefault(DEFAULT_CHANNEL_REVISION),
        )
        return NotificationCompat.Builder(localized, activeChannelId)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(localized.getString(R.string.shell_update_ready_title))
            .setContentText(localized.getString(R.string.shell_update_notification_body, release.tag))
            .setContentIntent(buildInstallPendingIntent(context))
            .setAutoCancel(true)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
    }

    fun refreshActiveNotification(context: Context) {
        val release = activeRelease ?: return
        if (!canPostNotifications(context)) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val activeNotifications = try {
            nm.activeNotifications
        } catch (_: Exception) {
            // Ignore getActiveNotifications() security or binder failures on restricted OEM ROMs.
            return
        }
        val isActive = activeNotifications?.any { it.id == NOTIFICATION_ID } == true
        if (!isActive) {
            activeRelease = null
            return
        }
        val resolvedRevision = runCatching { Prefs(context).appUpdatesChannelRevision }
            .getOrDefault(DEFAULT_CHANNEL_REVISION)
            .coerceAtLeast(DEFAULT_CHANNEL_REVISION)
        val resolvedToneUri = runCatching { Prefs(context).appUpdatesToneUri }.getOrNull()
        var activeRevision = resolvedRevision
        ensureChannel(
            context = context,
            revision = resolvedRevision,
            toneUri = resolvedToneUri,
            onRevisionUpdated = { activeRevision = it },
        )
        val notification = buildNotification(
            context = context,
            release = release,
            channelRevision = activeRevision,
            onlyAlertOnce = true,
        )
        try {
            nm.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Permission was revoked between check and notify; fall back silently.
        }
    }
}

/**
 * Android [NotificationManager] implementation of [UpdateNotificationPoster].
 * Falls back silently when `POST_NOTIFICATIONS` is not granted.
 */
class AndroidUpdateNotificationPoster(
    private val context: Context,
) : UpdateNotificationPoster {

    override fun postReadyToInstall(release: ReleaseInfo) {
        if (!UpdateNotifications.canPostNotifications(context)) return
        val resolvedRevision = runCatching { Prefs(context).appUpdatesChannelRevision }
            .getOrDefault(UpdateNotifications.DEFAULT_CHANNEL_REVISION)
            .coerceAtLeast(UpdateNotifications.DEFAULT_CHANNEL_REVISION)
        val resolvedToneUri = runCatching { Prefs(context).appUpdatesToneUri }.getOrNull()
        var activeRevision = resolvedRevision
        UpdateNotifications.ensureChannel(
            context = context,
            revision = resolvedRevision,
            toneUri = resolvedToneUri,
            onRevisionUpdated = { activeRevision = it },
        )
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val notification = buildNotification(release, channelRevision = activeRevision)
        try {
            nm.notify(UpdateNotifications.NOTIFICATION_ID, notification)
            UpdateNotifications.activeRelease = release
        } catch (_: SecurityException) {
            // Permission was revoked between check and notify; fall back silently to in-app dialog.
        }
    }

    override fun cancel() {
        UpdateNotifications.activeRelease = null
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val _ = runCatching { nm.cancel(UpdateNotifications.NOTIFICATION_ID) }
    }

    internal fun buildNotification(
        release: ReleaseInfo,
        channelRevision: Int? = null,
    ): Notification = UpdateNotifications.buildNotification(
        context = context,
        release = release,
        channelRevision = channelRevision,
    )
}
