package app.linkpoint.wear.tile

import android.content.Context
import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.ChipColors
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.wear.WearCommand
import app.linkpoint.core.wear.WearPresenceSnapshot
import app.linkpoint.wear.R
import app.linkpoint.wear.data.WearCommandResult
import app.linkpoint.wear.data.WearCommandSender
import app.linkpoint.wear.data.WearPresenceStore
import app.linkpoint.wear.locale.WearLocaleHelper
import app.linkpoint.wear.ui.WearMainActivity
import app.linkpoint.wear.ui.WearStatusPalette
import app.linkpoint.wear.ui.isolateWearDynamicName
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal const val TILE_RESOURCES_VERSION = "1"
internal const val ACTION_TOGGLE_VOICE_MUTE = "linkpoint_tile_toggle_voice_mute"
internal const val ACTION_TOGGLE_AWAY = "linkpoint_tile_toggle_away"
internal const val ACTION_REQUEST_SYNC = "linkpoint_tile_request_sync"
internal const val ACTION_CAPTURE_SNAPSHOT = "linkpoint_tile_capture_snapshot"
internal const val ACTION_OPEN_COMPANION = "linkpoint_tile_open_companion"

/** Pure, JVM-testable view model for [LinkpointTileService]. */
internal data class WearTileUiModel(
    val connected: Boolean,
    val regionName: String?,
    @param:StringRes val statusLabelRes: Int,
    @param:ColorInt val statusColorArgb: Int,
    val onlineFriendsCount: Int,
    val unreadImCount: Int,
    val voiceActive: Boolean,
    val voiceMuted: Boolean,
    val isAway: Boolean,
    @param:StringRes val voiceActionLabelRes: Int,
    @param:StringRes val awayActionLabelRes: Int,
    @param:StringRes val feedbackMessageRes: Int? = null,
    val feedbackIsError: Boolean = false,
)

internal fun mapWearTileModel(
    snapshot: WearPresenceSnapshot,
    commandResult: WearCommandResult? = null,
): WearTileUiModel {
    val norm = snapshot.normalized()
    val (feedbackMessageRes, feedbackIsError) = when (commandResult) {
        null -> null to false
        WearCommandResult.Sent -> R.string.wear_command_sent to false
        WearCommandResult.NoConnectedPhone -> R.string.wear_command_error_no_phone to true
        is WearCommandResult.Failed -> R.string.wear_command_error_failed to true
    }

    if (!norm.connected) {
        return WearTileUiModel(
            connected = false,
            regionName = null,
            statusLabelRes = R.string.wear_presence_offline,
            statusColorArgb = WearStatusPalette.statusArgb(connected = false, presenceStatus = PresenceStatus.ONLINE),
            onlineFriendsCount = 0,
            unreadImCount = 0,
            voiceActive = false,
            voiceMuted = false,
            isAway = false,
            voiceActionLabelRes = R.string.wear_voice_off,
            awayActionLabelRes = R.string.wear_action_away,
            feedbackMessageRes = feedbackMessageRes,
            feedbackIsError = feedbackIsError,
        )
    }
    val statusRes = when (norm.presenceStatus) {
        PresenceStatus.ONLINE -> R.string.wear_presence_online
        PresenceStatus.AWAY -> R.string.wear_presence_away
        PresenceStatus.BUSY -> R.string.wear_presence_busy
    }
    val voiceRes = when {
        !norm.voiceActive -> R.string.wear_voice_off
        norm.voiceMuted -> R.string.wear_voice_muted
        else -> R.string.wear_voice_live
    }
    val awayRes = if (norm.isAway) R.string.wear_action_online else R.string.wear_action_away
    return WearTileUiModel(
        connected = true,
        regionName = norm.regionName,
        statusLabelRes = statusRes,
        statusColorArgb = WearStatusPalette.statusArgb(connected = true, presenceStatus = norm.presenceStatus),
        onlineFriendsCount = norm.onlineFriendsCount,
        unreadImCount = norm.unreadImCount,
        voiceActive = norm.voiceActive,
        voiceMuted = norm.voiceMuted,
        isAway = norm.isAway,
        voiceActionLabelRes = voiceRes,
        awayActionLabelRes = awayRes,
        feedbackMessageRes = feedbackMessageRes,
        feedbackIsError = feedbackIsError,
    )
}

internal fun resolveTileCommand(clickableId: String?): WearCommand? = when (clickableId) {
    ACTION_TOGGLE_VOICE_MUTE -> WearCommand.ToggleVoiceMute
    ACTION_TOGGLE_AWAY -> WearCommand.ToggleAway
    ACTION_REQUEST_SYNC -> WearCommand.RequestSync
    ACTION_CAPTURE_SNAPSHOT -> WearCommand.CaptureSnapshot(countdownSeconds = 0)
    else -> null
}

internal fun buildLinkpointTileLayout(
    context: Context,
    model: WearTileUiModel,
    deviceParameters: DeviceParametersBuilders.DeviceParameters,
): LayoutElementBuilders.LayoutElement {
    val statusText = context.getString(model.statusLabelRes)
    val regionTitle = if (model.connected) {
        model.regionName?.let { isolateWearDynamicName(it) }
            ?: context.getString(R.string.wear_region_unknown)
    } else {
        context.getString(R.string.wear_presence_offline)
    }

    val statusColor = model.statusColorArgb

    val feedbackRes = model.feedbackMessageRes
    val metricsLine: String
    val metricsColor: Int
    if (feedbackRes != null) {
        metricsLine = context.getString(feedbackRes)
        metricsColor = if (model.feedbackIsError) {
            WearStatusPalette.ERROR_ARGB
        } else {
            WearStatusPalette.ONLINE_ARGB
        }
    } else if (model.connected) {
        val friends = context.resources.getQuantityString(
            R.plurals.wear_friends_count,
            model.onlineFriendsCount,
            model.onlineFriendsCount,
        )
        metricsLine = if (model.unreadImCount > 0) {
            val ims = context.getString(R.string.wear_unread_im_count, model.unreadImCount)
            "$friends · $ims"
        } else {
            friends
        }
        metricsColor = WearStatusPalette.TEXT_SECONDARY_ARGB
    } else {
        metricsLine = context.getString(R.string.wear_status_disconnected_hint)
        metricsColor = WearStatusPalette.TEXT_SECONDARY_ARGB
    }

    val openCompanionAction = ActionBuilders.LaunchAction.Builder()
        .setAndroidActivity(
            ActionBuilders.AndroidActivity.Builder()
                .setPackageName(context.packageName)
                .setClassName(WearMainActivity::class.java.name)
                .build(),
        )
        .build()
    val openCompanionClickable = ModifiersBuilders.Clickable.Builder()
        .setId(ACTION_OPEN_COMPANION)
        .setOnClick(openCompanionAction)
        .build()

    val bodyColumn = LayoutElementBuilders.Column.Builder()
        .setWidth(DimensionBuilders.expand())
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        .addContent(
            Text.Builder(context, statusText)
                .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                .setColor(ColorBuilders.argb(statusColor))
                .setMaxLines(1)
                .build(),
        )
        .addContent(
            LayoutElementBuilders.Box.Builder()
                .setModifiers(
                    ModifiersBuilders.Modifiers.Builder()
                        .setClickable(openCompanionClickable)
                        .build(),
                )
                .addContent(
                    Text.Builder(context, regionTitle)
                        .setTypography(Typography.TYPOGRAPHY_TITLE3)
                        .setColor(ColorBuilders.argb(WearStatusPalette.TEXT_PRIMARY_ARGB))
                        .setMaxLines(1)
                        .build(),
                )
                .build(),
        )
        .addContent(
            Text.Builder(context, metricsLine)
                .setTypography(Typography.TYPOGRAPHY_CAPTION2)
                .setColor(ColorBuilders.argb(metricsColor))
                .setMaxLines(2)
                .build(),
        )

    if (model.connected) {
        val voiceElement: LayoutElementBuilders.LayoutElement = if (model.voiceActive) {
            val voiceBg = if (model.voiceMuted) {
                WearStatusPalette.VOICE_MUTED_ARGB
            } else {
                WearStatusPalette.VOICE_LIVE_ARGB
            }
            val voiceClickable = ModifiersBuilders.Clickable.Builder()
                .setId(ACTION_TOGGLE_VOICE_MUTE)
                .setOnClick(ActionBuilders.LoadAction.Builder().build())
                .build()
            CompactChip.Builder(
                context,
                context.getString(model.voiceActionLabelRes),
                voiceClickable,
                deviceParameters,
            ).setChipColors(ChipColors(voiceBg, WearStatusPalette.TEXT_PRIMARY_ARGB))
                .build()
        } else {
            // Disabled voice pill intentionally omits any Clickable modifier so taps are ignored.
            LayoutElementBuilders.Box.Builder()
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setModifiers(
                    ModifiersBuilders.Modifiers.Builder()
                        .setBackground(
                            ModifiersBuilders.Background.Builder()
                                .setColor(ColorBuilders.argb(WearStatusPalette.CHIP_DISABLED_ARGB))
                                .setCorner(
                                    ModifiersBuilders.Corner.Builder()
                                        .setRadius(DimensionBuilders.dp(20f))
                                        .build(),
                                )
                                .build(),
                        )
                        .setPadding(
                            ModifiersBuilders.Padding.Builder()
                                .setStart(DimensionBuilders.dp(12f))
                                .setEnd(DimensionBuilders.dp(12f))
                                .setTop(DimensionBuilders.dp(8f))
                                .setBottom(DimensionBuilders.dp(8f))
                                .build(),
                        )
                        .build(),
                )
                .addContent(
                    Text.Builder(context, context.getString(model.voiceActionLabelRes))
                        .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                        .setColor(ColorBuilders.argb(WearStatusPalette.TEXT_SECONDARY_ARGB))
                        .setMaxLines(1)
                        .build(),
                )
                .build()
        }

        val awayBg = if (model.isAway) {
            WearStatusPalette.AWAY_ARGB
        } else {
            WearStatusPalette.CHIP_SURFACE_ARGB
        }
        val awayFg = if (model.isAway) {
            WearStatusPalette.TEXT_ON_AMBER_ARGB
        } else {
            WearStatusPalette.TEXT_PRIMARY_ARGB
        }

        val awayClickable = ModifiersBuilders.Clickable.Builder()
            .setId(ACTION_TOGGLE_AWAY)
            .setOnClick(ActionBuilders.LoadAction.Builder().build())
            .build()

        val buttonRow = LayoutElementBuilders.Row.Builder()
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(voiceElement)
            .addContent(
                LayoutElementBuilders.Spacer.Builder()
                    .setWidth(DimensionBuilders.dp(6f))
                    .build(),
            )
            .addContent(
                CompactChip.Builder(
                    context,
                    context.getString(model.awayActionLabelRes),
                    awayClickable,
                    deviceParameters,
                ).setChipColors(ChipColors(awayBg, awayFg))
                    .build(),
            )
            .build()

        bodyColumn
            .addContent(
                LayoutElementBuilders.Spacer.Builder()
                    .setHeight(DimensionBuilders.dp(6f))
                    .build(),
            )
            .addContent(buttonRow)
    }

    val primaryLayoutBuilder = PrimaryLayout.Builder(deviceParameters)
        .setResponsiveContentInsetEnabled(true)
        .setContent(bodyColumn.build())

    if (model.connected) {
        val shutterClickable = ModifiersBuilders.Clickable.Builder()
            .setId(ACTION_CAPTURE_SNAPSHOT)
            .setOnClick(ActionBuilders.LoadAction.Builder().build())
            .build()
        primaryLayoutBuilder.setPrimaryChipContent(
            CompactChip.Builder(
                context,
                context.getString(R.string.wear_action_shutter),
                shutterClickable,
                deviceParameters,
            ).setChipColors(ChipColors(WearStatusPalette.CHIP_SURFACE_ARGB, WearStatusPalette.TEXT_PRIMARY_ARGB))
                .build(),
        )
    } else {
        val syncClickable = ModifiersBuilders.Clickable.Builder()
            .setId(ACTION_REQUEST_SYNC)
            .setOnClick(ActionBuilders.LoadAction.Builder().build())
            .build()
        primaryLayoutBuilder.setPrimaryChipContent(
            CompactChip.Builder(
                context,
                context.getString(R.string.wear_action_sync),
                syncClickable,
                deviceParameters,
            ).setChipColors(ChipColors(WearStatusPalette.CHIP_SURFACE_ARGB, WearStatusPalette.TEXT_PRIMARY_ARGB))
                .build(),
        )
    }

    return primaryLayoutBuilder.build()
}

internal fun handleLinkpointTileRequest(
    context: Context,
    clickableId: String?,
    deviceConfiguration: DeviceParametersBuilders.DeviceParameters,
): ListenableFuture<TileBuilders.Tile> {
    val command = resolveTileCommand(clickableId)
        ?: return ImmediateListenableFuture(buildLinkpointTile(context, deviceConfiguration, commandResult = null))

    val future = CompletableListenableFuture<TileBuilders.Tile>()
    WearCommandSender.sendAsync(context, command) { result ->
        future.complete(buildLinkpointTile(context, deviceConfiguration, commandResult = result))
    }
    return future
}

private fun buildLinkpointTile(
    context: Context,
    deviceConfiguration: DeviceParametersBuilders.DeviceParameters,
    commandResult: WearCommandResult?,
): TileBuilders.Tile {
    val snapshot = WearPresenceStore.read(context)
    val localizedContext = WearLocaleHelper.createLocalizedContext(context, snapshot.appLanguageTag)
    val model = mapWearTileModel(snapshot, commandResult = commandResult)
    val layout = buildLinkpointTileLayout(localizedContext, model, deviceConfiguration)

    val timeline = TimelineBuilders.Timeline.Builder()
        .addTimelineEntry(
            TimelineBuilders.TimelineEntry.Builder()
                .setLayout(LayoutElementBuilders.Layout.Builder().setRoot(layout).build())
                .build(),
        )
        .build()

    return TileBuilders.Tile.Builder()
        .setResourcesVersion(TILE_RESOURCES_VERSION)
        .setTileTimeline(timeline)
        .build()
}

/**
 * Wear OS Tile showing Second Life connection status, current region, online friends count,
 * unread IM count, and one-tap buttons for Voice Mute and Away toggle.
 */
class LinkpointTileService : TileService() {
    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest,
    ): ListenableFuture<TileBuilders.Tile> = handleLinkpointTileRequest(
        context = WearLocaleHelper.createLocalizedContext(this, WearPresenceStore.read(this).appLanguageTag),
        clickableId = requestParams.currentState.lastClickableId,
        deviceConfiguration = requestParams.deviceConfiguration,
    )

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> = ImmediateListenableFuture(
        ResourceBuilders.Resources.Builder()
            .setVersion(TILE_RESOURCES_VERSION)
            .build(),
    )
}

private class ImmediateListenableFuture<T>(private val value: T) : ListenableFuture<T> {
    override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false

    override fun isCancelled(): Boolean = false

    override fun isDone(): Boolean = true

    override fun get(): T = value

    override fun get(timeout: Long, unit: TimeUnit): T = value

    override fun addListener(listener: Runnable, executor: Executor) {
        executor.execute(listener)
    }
}

private class CompletableListenableFuture<T> : ListenableFuture<T> {
    private val lock = Any()
    private val latch = CountDownLatch(1)
    private val listeners = mutableListOf<Pair<Runnable, Executor>>()

    @Volatile
    private var completed = false
    private var result: T? = null

    fun complete(value: T) {
        val toRun: List<Pair<Runnable, Executor>>
        synchronized(lock) {
            if (completed) return
            result = value
            completed = true
            toRun = listeners.toList()
            listeners.clear()
        }
        latch.countDown()
        for ((listener, executor) in toRun) {
            executor.execute(listener)
        }
    }

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false

    override fun isCancelled(): Boolean = false

    override fun isDone(): Boolean = completed

    override fun get(): T {
        latch.await()
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    override fun get(timeout: Long, unit: TimeUnit): T {
        if (!latch.await(timeout, unit)) {
            throw TimeoutException("Timed out waiting for tile request completion")
        }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    override fun addListener(listener: Runnable, executor: Executor) {
        val runNow = synchronized(lock) {
            if (completed) {
                true
            } else {
                listeners += listener to executor
                false
            }
        }
        if (runNow) {
            executor.execute(listener)
        }
    }
}
