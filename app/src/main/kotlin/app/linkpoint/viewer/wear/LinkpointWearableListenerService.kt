package app.linkpoint.viewer.wear

import android.content.Context
import app.linkpoint.core.mcp.QuickRoutineStatus
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.wear.WearCameraCaptureState
import app.linkpoint.core.wear.WearCameraStatusSnapshot
import app.linkpoint.core.wear.WearCommand
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.SessionPresenceSnapshot
import app.linkpoint.viewer.SessionPresenceStore
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ViewerService
import app.linkpoint.viewer.tiles.handleAwayTileClick
import app.linkpoint.viewer.tiles.handleVoiceMuteTileClick
import app.linkpoint.viewer.world.SnapshotCapture
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Result of executing a [WearCommand] on the phone viewer.
 */
internal data class WearCommandResult(
    val executed: Boolean,
    val publishedSnapshot: SessionPresenceSnapshot,
)

/**
 * Pure, JVM-testable coordinator that routes watch [WearCommand]s to [ViewerService] /
 * [ViewerHost] using the exact same guard and state-update paths as
 * `LinkpointQuickSettingsTiles`.
 */
internal object WearCommandCoordinator {
    fun execute(
        context: Context,
        command: WearCommand,
        isServiceRunning: Boolean = ViewerService.isRunning,
        hostAvailable: Boolean,
        isSessionConnected: Boolean,
        onToggleVoiceMute: () -> Unit,
        readMutedAfterToggle: () -> Boolean,
        onSetPresenceStatus: (PresenceStatus) -> Unit,
        onTeleportHome: () -> Boolean,
        onSendImReply: (peerId: String, message: String, peerName: String?) -> Boolean = { _, _, _ -> false },
        onRunQuickRoutine: (routineId: String) -> Boolean = { false },
        onStopQuickRoutine: () -> Boolean = { false },
        onCaptureSnapshot: (countdownSeconds: Int) -> Boolean = { false },
        onForceWearSync: (Context, SessionPresenceSnapshot) -> Unit = { ctx, snap ->
            val _ = WearPresencePublisher.publish(ctx, snap, forceImmediate = true)
        },
        onForceCompanionSync: (Context) -> Unit = { ctx ->
            WearCompanionPublisher.publishAllLatest(ctx, forceImmediate = true)
        },
    ): WearCommandResult {
        WearPresencePublisher.markWatchConnected()
        val current = SessionPresenceStore.readEffective(context, isServiceRunning)

        if (command is WearCommand.RequestSync) {
            val effective = if (hostAvailable && isSessionConnected) current else SessionPresenceSnapshot.OFFLINE
            if (!effective.connected && current.connected) {
                val _ = SessionPresenceStore.publish(context, SessionPresenceSnapshot.OFFLINE, forceImmediate = true)
            }
            onForceWearSync(context, effective)
            onForceCompanionSync(context)
            return WearCommandResult(executed = true, publishedSnapshot = effective)
        }

        if (!hostAvailable || !isSessionConnected || !current.connected) {
            if (current.connected) {
                val _ = SessionPresenceStore.publish(context, SessionPresenceSnapshot.OFFLINE, forceImmediate = true)
            }
            onForceWearSync(context, SessionPresenceSnapshot.OFFLINE)
            return WearCommandResult(executed = false, publishedSnapshot = SessionPresenceSnapshot.OFFLINE)
        }

        return when (command) {
            WearCommand.ToggleVoiceMute -> {
                val toggled = handleVoiceMuteTileClick(
                    snapshot = current,
                    hostAvailable = true,
                    onToggleVoiceMute = onToggleVoiceMute,
                )
                if (toggled) {
                    val updated = current.copy(voiceMuted = readMutedAfterToggle()).normalized()
                    val _ = SessionPresenceStore.publish(context, updated, forceImmediate = true)
                    WearCommandResult(executed = true, publishedSnapshot = updated)
                } else {
                    onForceWearSync(context, current)
                    WearCommandResult(executed = false, publishedSnapshot = current)
                }
            }

            WearCommand.ToggleAway -> {
                val nextStatus = handleAwayTileClick(
                    snapshot = current,
                    hostAvailable = true,
                    isSessionConnected = true,
                    onSetPresenceStatus = onSetPresenceStatus,
                )
                if (nextStatus != null) {
                    val updated = current.copy(presenceStatus = nextStatus).normalized()
                    val _ = SessionPresenceStore.publish(context, updated, forceImmediate = true)
                    WearCommandResult(executed = true, publishedSnapshot = updated)
                } else {
                    onForceWearSync(context, current)
                    WearCommandResult(executed = false, publishedSnapshot = current)
                }
            }

            is WearCommand.SetPresence -> {
                onSetPresenceStatus(command.status)
                val updated = current.copy(presenceStatus = command.status).normalized()
                val _ = SessionPresenceStore.publish(context, updated, forceImmediate = true)
                WearCommandResult(executed = true, publishedSnapshot = updated)
            }

            WearCommand.TeleportHome -> {
                val succeeded = runCatching { onTeleportHome() }.getOrDefault(false)
                if (succeeded) {
                    onForceWearSync(context, current)
                    WearCommandResult(executed = true, publishedSnapshot = current)
                } else {
                    val _ = SessionPresenceStore.publish(context, SessionPresenceSnapshot.OFFLINE, forceImmediate = true)
                    onForceWearSync(context, SessionPresenceSnapshot.OFFLINE)
                    WearCommandResult(executed = false, publishedSnapshot = SessionPresenceSnapshot.OFFLINE)
                }
            }

            is WearCommand.SendImReply -> {
                val succeeded = runCatching {
                    onSendImReply(command.peerId, command.message, command.peerName)
                }.getOrDefault(false)
                onForceWearSync(context, current)
                WearCommandResult(executed = succeeded, publishedSnapshot = current)
            }

            is WearCommand.RunQuickRoutine -> {
                val succeeded = runCatching {
                    onRunQuickRoutine(command.routineId)
                }.getOrDefault(false)
                WearCommandResult(executed = succeeded, publishedSnapshot = current)
            }

            WearCommand.StopQuickRoutine -> {
                val succeeded = runCatching { onStopQuickRoutine() }.getOrDefault(false)
                WearCommandResult(executed = succeeded, publishedSnapshot = current)
            }

            is WearCommand.CaptureSnapshot -> {
                val succeeded = runCatching {
                    onCaptureSnapshot(command.countdownSeconds)
                }.getOrDefault(false)
                WearCommandResult(executed = succeeded, publishedSnapshot = current)
            }
        }
    }

    fun onCompanionCapabilityChanged(
        context: Context,
        capabilityName: String,
        hasConnectedWatch: Boolean,
    ) {
        if (capabilityName != WearPresencePublisher.WEAR_COMPANION_CAPABILITY) return
        if (hasConnectedWatch) {
            WearPresencePublisher.markWatchConnected(context = context, forceSync = true)
        } else {
            WearPresencePublisher.markWatchDisconnected()
        }
    }
}

/**
 * Phone-side [WearableListenerService] receiving quick-control messages from the paired Wear OS
 * watch and forwarding them to the active [ViewerService] / [ViewerHost].
 */
class LinkpointWearableListenerService : WearableListenerService() {
    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        super.onCapabilityChanged(capabilityInfo)
        WearCommandCoordinator.onCompanionCapabilityChanged(
            context = this,
            capabilityName = capabilityInfo.name,
            hasConnectedWatch = capabilityInfo.nodes.isNotEmpty(),
        )
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        super.onMessageReceived(messageEvent)
        WearPresencePublisher.markWatchConnected()
        val command = WearCommand.fromPathAndPayload(messageEvent.path, messageEvent.data) ?: return
        val host = resolveViewerHost()
        val liveConnected = host?.session?.state?.value == ConnectionState.CONNECTED
        val _ = WearCommandCoordinator.execute(
            context = this,
            command = command,
            isServiceRunning = ViewerService.isRunning,
            hostAvailable = host != null,
            isSessionConnected = liveConnected,
            onToggleVoiceMute = { host?.toggleVoiceMute() },
            readMutedAfterToggle = { host?.session?.voice?.microphoneMuted?.value ?: false },
            onSetPresenceStatus = { status -> host?.setPresenceStatus(status) },
            onTeleportHome = {
                val session = host?.session
                session != null && runCatching { session.teleportHome() }.isSuccess
            },
            onSendImReply = { peerId, message, peerName ->
                val session = host?.session ?: return@execute false
                val targetUuid = runCatching { UUID.fromString(peerId) }.getOrNull() ?: return@execute false
                runCatching {
                    session.sendInstantMessage(toId = targetUuid, text = message, peerName = peerName)
                }.isSuccess
            },
            onRunQuickRoutine = { routineId ->
                val activeHost = host ?: return@execute false
                val routine = activeHost.allRoutines.value.firstOrNull { it.id == routineId }
                    ?: return@execute false
                if (activeHost.quickRoutineRunner.status.value is QuickRoutineStatus.Running) {
                    return@execute false
                }
                activeHost.startQuickRoutine(routine)
                true
            },
            onStopQuickRoutine = {
                val activeHost = host ?: return@execute false
                activeHost.stopQuickRoutine()
                true
            },
            onCaptureSnapshot = { countdownSeconds ->
                val activeHost = host ?: return@execute false
                triggerRemoteSnapshotCapture(activeHost, countdownSeconds)
                true
            },
        )
    }

    private fun triggerRemoteSnapshotCapture(host: ViewerHost, countdownSeconds: Int) {
        val appContext = applicationContext ?: this
        val _ = host.scope.launch {
            if (!host.hasActiveWorldViewport()) {
                val _ = WearCompanionPublisher.publishCameraStatus(
                    context = appContext,
                    snapshot = WearCameraStatusSnapshot(
                        state = WearCameraCaptureState.ERROR,
                        errorMessage = VIEWPORT_INACTIVE_ERROR,
                    ),
                    forceImmediate = true,
                )
                return@launch
            }
            val _ = WearCompanionPublisher.publishCameraStatus(
                context = appContext,
                snapshot = WearCameraStatusSnapshot(state = WearCameraCaptureState.CAPTURING),
                forceImmediate = true,
            )
            try {
                if (countdownSeconds > 0) {
                    delay(countdownSeconds * 1_000L)
                }
                if (!host.hasActiveWorldViewport()) {
                    val _ = WearCompanionPublisher.publishCameraStatus(
                        context = appContext,
                        snapshot = WearCameraStatusSnapshot(
                            state = WearCameraCaptureState.ERROR,
                            errorMessage = VIEWPORT_INACTIVE_ERROR,
                        ),
                        forceImmediate = true,
                    )
                    return@launch
                }
                val bundle = host.captureFullSceneForBugReport(
                    includeScene = false,
                    includeSnapshot = true,
                    resolveMissingNames = false,
                )
                val snap = bundle.snapshot
                if (snap == null || snap.jpegBytes.isEmpty()) {
                    val _ = WearCompanionPublisher.publishCameraStatus(
                        context = appContext,
                        snapshot = WearCameraStatusSnapshot(
                            state = WearCameraCaptureState.ERROR,
                            errorMessage = VIEWPORT_INACTIVE_ERROR,
                        ),
                        forceImmediate = true,
                    )
                    return@launch
                }
                val savedName = SnapshotCapture.saveJpegBytesToPictures(
                    context = appContext,
                    jpegBytes = snap.jpegBytes,
                )
                if (savedName != null) {
                    val _ = WearCompanionPublisher.publishCameraStatus(
                        context = appContext,
                        snapshot = WearCameraStatusSnapshot(
                            state = WearCameraCaptureState.SAVED,
                            fileName = savedName,
                        ),
                        forceImmediate = true,
                    )
                } else {
                    val _ = WearCompanionPublisher.publishCameraStatus(
                        context = appContext,
                        snapshot = WearCameraStatusSnapshot(
                            state = WearCameraCaptureState.ERROR,
                            errorMessage = SNAPSHOT_SAVE_FAILED_ERROR,
                        ),
                        forceImmediate = true,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val _ = WearCompanionPublisher.publishCameraStatus(
                    context = appContext,
                    snapshot = WearCameraStatusSnapshot(
                        state = WearCameraCaptureState.ERROR,
                        errorMessage = error.message ?: SNAPSHOT_SAVE_FAILED_ERROR,
                    ),
                    forceImmediate = true,
                )
            }
        }
    }

    private fun resolveViewerHost(): ViewerHost? = (application as? LinkpointApp)?.hostOrNull

    private companion object {
        const val VIEWPORT_INACTIVE_ERROR = "Open the 3D view on your phone to capture a snapshot"
        const val SNAPSHOT_SAVE_FAILED_ERROR = "Could not save snapshot on phone"
    }
}
