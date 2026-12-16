package app.linkpoint.viewer.tiles

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.PrivacyShieldState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.SessionPresenceSnapshot
import app.linkpoint.viewer.SessionPresenceStore
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ViewerService
import app.linkpoint.viewer.data.Prefs

/** Pure, JVM-testable representation of an Android Quick Settings [Tile] update. */
internal data class QuickSettingsTileModel(
    val state: Int,
    @param:StringRes val labelRes: Int,
    @param:StringRes val subtitleRes: Int,
    @param:StringRes val stateDescriptionRes: Int = subtitleRes,
    @param:DrawableRes val iconRes: Int,
)

/**
 * Maps a [SessionPresenceSnapshot] into the Quick Settings tile state for **Linkpoint Voice Mute**.
 *
 * - Disconnected -> [Tile.STATE_UNAVAILABLE] ("Offline")
 * - Connected without a live voice session -> [Tile.STATE_UNAVAILABLE] ("Voice off")
 * - Live voice session, microphone unmuted -> [Tile.STATE_ACTIVE] ("Mic live")
 * - Live voice session, microphone muted -> [Tile.STATE_INACTIVE] ("Muted")
 */
internal fun mapVoiceMuteTileState(snapshot: SessionPresenceSnapshot): QuickSettingsTileModel {
    val normalized = snapshot.normalized()
    if (!normalized.connected) {
        return QuickSettingsTileModel(
            state = Tile.STATE_UNAVAILABLE,
            labelRes = R.string.qs_tile_voice_mute_label,
            subtitleRes = R.string.presence_status_offline,
            iconRes = R.drawable.ic_qs_voice_mic_off,
        )
    }
    if (!normalized.voiceActive) {
        return QuickSettingsTileModel(
            state = Tile.STATE_UNAVAILABLE,
            labelRes = R.string.qs_tile_voice_mute_label,
            subtitleRes = R.string.qs_tile_voice_off,
            iconRes = R.drawable.ic_qs_voice_mic_off,
        )
    }
    return if (normalized.voiceMuted) {
        QuickSettingsTileModel(
            state = Tile.STATE_INACTIVE,
            labelRes = R.string.qs_tile_voice_mute_label,
            subtitleRes = R.string.voice_status_muted,
            iconRes = R.drawable.ic_qs_voice_mic_off,
        )
    } else {
        QuickSettingsTileModel(
            state = Tile.STATE_ACTIVE,
            labelRes = R.string.qs_tile_voice_mute_label,
            subtitleRes = R.string.qs_tile_voice_mic_live,
            iconRes = R.drawable.ic_qs_voice_mic,
        )
    }
}

/**
 * Maps a [SessionPresenceSnapshot] into the Quick Settings tile state for **Linkpoint Away / Busy**.
 *
 * - Disconnected -> [Tile.STATE_UNAVAILABLE] ("Offline")
 * - Connected & [PresenceStatus.ONLINE] -> [Tile.STATE_INACTIVE] ("Online")
 * - Connected & [PresenceStatus.AWAY] -> [Tile.STATE_ACTIVE] ("Away")
 * - Connected & [PresenceStatus.BUSY] -> [Tile.STATE_ACTIVE] ("Busy")
 */
internal fun mapAwayTileState(snapshot: SessionPresenceSnapshot): QuickSettingsTileModel {
    val normalized = snapshot.normalized()
    if (!normalized.connected) {
        return QuickSettingsTileModel(
            state = Tile.STATE_UNAVAILABLE,
            labelRes = R.string.qs_tile_away_label,
            subtitleRes = R.string.presence_status_offline,
            iconRes = R.drawable.ic_qs_presence_away,
        )
    }
    return when (normalized.presenceStatus) {
        PresenceStatus.ONLINE -> QuickSettingsTileModel(
            state = Tile.STATE_INACTIVE,
            labelRes = R.string.qs_tile_away_label,
            subtitleRes = R.string.presence_status_online,
            iconRes = R.drawable.ic_qs_presence_online,
        )

        PresenceStatus.AWAY -> QuickSettingsTileModel(
            state = Tile.STATE_ACTIVE,
            labelRes = R.string.qs_tile_away_label,
            subtitleRes = R.string.presence_status_away,
            iconRes = R.drawable.ic_qs_presence_away,
        )

        PresenceStatus.BUSY -> QuickSettingsTileModel(
            state = Tile.STATE_ACTIVE,
            labelRes = R.string.qs_tile_busy_label,
            subtitleRes = R.string.presence_status_busy,
            iconRes = R.drawable.ic_qs_presence_away,
        )
    }
}

/** Computes the next [PresenceStatus] when the user taps the Away / Busy Quick Settings tile. */
internal fun nextAwayToggleStatus(current: PresenceStatus): PresenceStatus = when (current) {
    PresenceStatus.ONLINE -> PresenceStatus.AWAY
    PresenceStatus.AWAY, PresenceStatus.BUSY -> PresenceStatus.ONLINE
}

/** Pure click handler for the Voice Mute tile; returns `true` if a mute toggle was dispatched. */
internal fun handleVoiceMuteTileClick(
    snapshot: SessionPresenceSnapshot,
    hostAvailable: Boolean = true,
    onToggleVoiceMute: () -> Unit,
): Boolean {
    val normalized = snapshot.normalized()
    if (!hostAvailable || !normalized.connected || !normalized.voiceActive) return false
    onToggleVoiceMute()
    return true
}

/** Pure click handler for the Away / Busy tile; returns the target [PresenceStatus] or `null` if unavailable. */
internal fun handleAwayTileClick(
    snapshot: SessionPresenceSnapshot,
    hostAvailable: Boolean = true,
    isSessionConnected: Boolean = true,
    onSetPresenceStatus: (PresenceStatus) -> Unit,
): PresenceStatus? {
    val normalized = snapshot.normalized()
    if (!hostAvailable || !normalized.connected || !isSessionConnected) return null
    val next = nextAwayToggleStatus(normalized.presenceStatus)
    onSetPresenceStatus(next)
    return next
}

/** Maps [PrivacyShieldState] into the Quick Settings tile state for **Privacy Shield**. */
internal fun mapPrivacyShieldTileState(state: PrivacyShieldState): QuickSettingsTileModel {
    val subtitleRes = when {
        state.screenRecordingActive -> R.string.qs_tile_privacy_shield_recording
        state.manualEnabled -> R.string.qs_tile_privacy_shield_on
        else -> R.string.qs_tile_privacy_shield_off
    }
    return QuickSettingsTileModel(
        state = if (state.isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE,
        labelRes = R.string.qs_tile_privacy_shield_label,
        subtitleRes = subtitleRes,
        iconRes = R.drawable.ic_qs_privacy_shield,
    )
}

/** Pure click handler for the Privacy Shield Quick Settings tile. */
internal fun handlePrivacyShieldTileClick(
    currentState: PrivacyShieldState,
    onSetManualEnabled: (Boolean) -> Unit,
): PrivacyShieldState {
    if (currentState.screenRecordingActive) return currentState
    val nextManual = !currentState.manualEnabled
    onSetManualEnabled(nextManual)
    return currentState.copy(
        manualEnabled = nextManual,
        screenshotNoticeVisible = if (nextManual) false else currentState.screenshotNoticeVisible,
    )
}

/** Requests the Android system shade to re-query all Linkpoint Quick Settings tiles. */
internal fun requestQuickSettingsTilesRefresh(context: Context) {
    val appContext = context.applicationContext ?: context
    val _ = runCatching {
        TileService.requestListeningState(
            appContext,
            ComponentName(appContext, LinkpointVoiceMuteTileService::class.java),
        )
    }
    val _ = runCatching {
        TileService.requestListeningState(
            appContext,
            ComponentName(appContext, LinkpointAwayTileService::class.java),
        )
    }
    val _ = runCatching {
        TileService.requestListeningState(
            appContext,
            ComponentName(appContext, LinkpointPrivacyShieldTileService::class.java),
        )
    }
}

private fun TileService.resolveEffectiveSnapshot(): SessionPresenceSnapshot = SessionPresenceStore.readEffective(this, ViewerService.isRunning)

private fun TileService.resolveViewerHost(): ViewerHost? = (application as? LinkpointApp)?.let { app ->
    runCatching { app.host }.getOrNull()
}

private fun Tile.applyModel(context: Context, model: QuickSettingsTileModel) {
    val localized = LocalizedContextProvider.wrap(context)
    val resolvedLabel = localized.getString(model.labelRes)
    val resolvedSubtitle = localized.getString(model.subtitleRes)
    val resolvedStateDescription = localized.getString(model.stateDescriptionRes)
    state = model.state
    label = resolvedLabel
    contentDescription = localized.getString(
        R.string.qs_tile_content_description,
        resolvedLabel,
        resolvedSubtitle,
    )
    subtitle = resolvedSubtitle
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        stateDescription = resolvedStateDescription
    }
    icon = Icon.createWithResource(localized, model.iconRes)
    updateTile()
}

/**
 * Android Quick Settings tile for toggling live Second Life WebRTC voice microphone mute.
 * Renders as [Tile.STATE_UNAVAILABLE] ("Offline" or "Voice off") when no voice call is active.
 */
class LinkpointVoiceMuteTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val current = resolveEffectiveSnapshot()
        val host = resolveViewerHost()
        if (host == null) {
            syncTile()
            return
        }
        val toggled = handleVoiceMuteTileClick(current, hostAvailable = true) {
            host.toggleVoiceMute()
        }
        if (toggled) {
            val updatedMuted = host.session.voice.microphoneMuted.value
            val updated = current.copy(voiceMuted = updatedMuted)
            val _ = SessionPresenceStore.publish(this, updated, forceImmediate = true)
            qsTile?.applyModel(this, mapVoiceMuteTileState(updated))
        } else {
            syncTile()
        }
    }

    private fun syncTile() {
        val snapshot = resolveEffectiveSnapshot()
        qsTile?.applyModel(this, mapVoiceMuteTileState(snapshot))
    }
}

/**
 * Android Quick Settings tile for toggling Second Life Away / Busy presence without opening the app.
 * Renders as [Tile.STATE_UNAVAILABLE] ("Offline") when [ViewerService] is not connected.
 */
class LinkpointAwayTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val current = resolveEffectiveSnapshot()
        val host = resolveViewerHost()
        if (host == null) {
            syncTile()
            return
        }
        val liveConnected = host.session.state.value == ConnectionState.CONNECTED
        val nextStatus = handleAwayTileClick(
            snapshot = current,
            hostAvailable = true,
            isSessionConnected = liveConnected,
        ) { target ->
            host.setPresenceStatus(target)
        }
        if (nextStatus != null) {
            val updated = current.copy(presenceStatus = nextStatus)
            val _ = SessionPresenceStore.publish(this, updated, forceImmediate = true)
            qsTile?.applyModel(this, mapAwayTileState(updated))
        } else {
            if (!liveConnected && current.connected) {
                val _ = SessionPresenceStore.publish(this, SessionPresenceSnapshot.OFFLINE, forceImmediate = true)
            }
            syncTile()
        }
    }

    private fun syncTile() {
        val snapshot = resolveEffectiveSnapshot()
        qsTile?.applyModel(this, mapAwayTileState(snapshot))
    }
}

/**
 * Android Quick Settings tile for toggling Linkpoint's unified Privacy Shield from the system shade.
 */
class LinkpointPrivacyShieldTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val host = resolveViewerHost()
        val currentState = host?.privacyShieldState?.value
            ?: PrivacyShieldState(manualEnabled = Prefs(this).privacyShieldManualEnabled)
        val updatedState = handlePrivacyShieldTileClick(currentState) { enabled ->
            if (host != null) {
                host.setPrivacyShieldManualEnabled(enabled)
            } else {
                Prefs(this).privacyShieldManualEnabled = enabled
            }
        }
        qsTile?.applyModel(this, mapPrivacyShieldTileState(updatedState))
    }

    private fun syncTile() {
        val host = resolveViewerHost()
        val state = host?.privacyShieldState?.value
            ?: PrivacyShieldState(manualEnabled = Prefs(this).privacyShieldManualEnabled)
        qsTile?.applyModel(this, mapPrivacyShieldTileState(state))
    }
}
