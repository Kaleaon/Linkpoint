package app.linkpoint.viewer

import android.content.Intent
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.model.ParcelDirectoryInfo
import app.linkpoint.core.tools.PairingPayload
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.core.tools.ViewerAgentVerb
import app.linkpoint.core.tools.ViewerGroupVerb
import app.linkpoint.core.tools.ViewerUriAction
import java.util.UUID

/** Pending `secondlife:///app/chat/<channel>/<message>` command awaiting explicit user confirmation. */
data class PendingChatCommand(
    val channel: Int,
    val message: String,
)

/** Pending `linkpoint://routine/<id>` trigger awaiting explicit user confirmation. */
data class PendingRoutineTrigger(
    val routineId: String,
    val sourceLabel: String,
    val routineName: String? = null,
    val routineSummary: String? = null,
    val stepSummaries: List<String> = emptyList(),
)

/** Loading/loaded/error state for the in-app Group Inspector opened from a viewer URI. */
sealed class UriGroupInspectorState {
    data class Loading(
        val groupId: UUID,
    ) : UriGroupInspectorState()

    data class Loaded(
        val profile: GroupProfile,
    ) : UriGroupInspectorState()

    data class Error(
        val groupId: UUID,
        val message: String,
    ) : UriGroupInspectorState()
}

/** Loading/loaded/error state for the in-app Parcel Inspector opened from a viewer URI. */
sealed class UriParcelInspectorState {
    data class Loading(
        val parcelId: UUID,
    ) : UriParcelInspectorState()

    data class Loaded(
        val info: ParcelDirectoryInfo,
    ) : UriParcelInspectorState()

    data class Error(
        val parcelId: UUID,
        val message: String,
    ) : UriParcelInspectorState()
}

/** Side-effect sink invoked by [ViewerUriRouter] so routing logic stays unit-testable on the JVM. */
interface ViewerUriRouteTarget {
    val isConnected: Boolean
    val customGrids: List<Grid>

    fun onDisconnectedTeleport(
        destination: SlurlDestination,
        resolvedGridKey: String?,
    )

    fun onConfirmTeleport(destination: SlurlDestination)

    fun onOpenWorldMap(destination: SlurlDestination)

    fun onOpenProfile(agentId: UUID)

    fun onOpenIm(agentId: UUID)

    fun onOpenGroupProfile(groupId: UUID)

    fun onOpenGroupChat(groupId: UUID)

    fun onOpenParcelInfo(parcelId: UUID)

    fun onConfirmChatCommand(
        channel: Int,
        message: String,
    )

    fun onOpenWebUrlCaution(
        url: String,
        host: String,
        sourceLabel: String?,
    )

    fun onLocalRegionPairing(payload: PairingPayload.LocalRegion) = Unit

    fun onRunRoutineTrigger(
        payload: PairingPayload.RoutineTrigger,
        sourceLabel: String? = null,
    ) = Unit

    fun onRecordBreadcrumb(
        category: String,
        message: String,
    )
}

/**
 * Central URI dispatcher used by both external `ACTION_VIEW` intents (`ViewerHost.handleExternalSlurl`)
 * and inline links tapped in chat, the mini-feed, and group notices.
 */
class ViewerUriRouter(
    private val target: ViewerUriRouteTarget,
) {
    fun route(
        rawUri: String,
        sourceLabel: String? = null,
    ): Boolean {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return false
        when (val pairing = PairingPayloadCodec.parse(trimmed)) {
            is PairingPayload.LocalRegion -> {
                target.onRecordBreadcrumb("pairing", "Local region pairing URI received: ${pairing.loginUrl}")
                target.onLocalRegionPairing(pairing)
                return true
            }

            is PairingPayload.Slurl -> {
                return routeAction(pairing.action, sourceLabel)
            }

            is PairingPayload.McpClient -> {
                return false
            }

            is PairingPayload.RoutineTrigger -> {
                target.onRecordBreadcrumb(
                    "routine",
                    "Routine trigger URI queued for confirmation: ${pairing.routineId}",
                )
                target.onRunRoutineTrigger(pairing, sourceLabel)
                return true
            }

            null -> Unit
        }
        val action = SlurlParser.parseAction(trimmed) ?: return false
        return routeAction(action, sourceLabel)
    }

    /**
     * Routes an incoming `ACTION_NDEF_DISCOVERED` NFC intent containing a URI NDEF record
     * through [PairingPayloadCodec] and [route] identically to `ACTION_VIEW` deep links.
     */
    fun routeNdefIntent(
        intent: Intent,
        sourceLabel: String? = null,
    ): Boolean {
        val uri = NfcPairingHelper.extractUriFromNdefIntent(intent) ?: return false
        return route(uri, sourceLabel = sourceLabel ?: "NFC")
    }

    fun routeAction(
        action: ViewerUriAction,
        sourceLabel: String? = null,
    ): Boolean {
        return when (action) {
            is ViewerUriAction.Teleport -> {
                routeLocation(action.destination)
            }

            is ViewerUriAction.WorldMap -> {
                routeWorldMap(action.destination)
            }

            is ViewerUriAction.Agent -> {
                if (!target.isConnected) return false
                target.onRecordBreadcrumb("uri", "Agent URI (${action.verb.name.lowercase()}): ${action.agentId}")
                when (action.verb) {
                    ViewerAgentVerb.ABOUT, ViewerAgentVerb.INSPECT -> target.onOpenProfile(action.agentId)
                    ViewerAgentVerb.IM -> target.onOpenIm(action.agentId)
                }
                true
            }

            is ViewerUriAction.Group -> {
                if (!target.isConnected) return false
                target.onRecordBreadcrumb("uri", "Group URI (${action.verb.name.lowercase()}): ${action.groupId}")
                when (action.verb) {
                    ViewerGroupVerb.ABOUT, ViewerGroupVerb.INSPECT -> target.onOpenGroupProfile(action.groupId)
                    ViewerGroupVerb.CHAT -> target.onOpenGroupChat(action.groupId)
                }
                true
            }

            is ViewerUriAction.Parcel -> {
                if (!target.isConnected) return false
                target.onRecordBreadcrumb("uri", "Parcel URI: ${action.parcelId}")
                target.onOpenParcelInfo(action.parcelId)
                true
            }

            is ViewerUriAction.Chat -> {
                if (!target.isConnected) return false
                target.onRecordBreadcrumb("uri", "Chat command URI queued for confirmation on ch ${action.channel}")
                target.onConfirmChatCommand(action.channel, action.message)
                true
            }

            is ViewerUriAction.WebUrl -> {
                target.onRecordBreadcrumb("uri", "Web URL caution modal opened for host: ${action.host}")
                target.onOpenWebUrlCaution(action.url, action.host, sourceLabel)
                true
            }
        }
    }

    private fun routeLocation(destination: SlurlDestination): Boolean {
        target.onRecordBreadcrumb("slurl", "SLurl received: ${destination.toDisplayLabel()}")
        if (!target.isConnected) {
            val resolvedGridKey = SlurlParser.resolveGridKey(destination.gridHost, target.customGrids)
            target.onDisconnectedTeleport(destination, resolvedGridKey)
        } else {
            target.onConfirmTeleport(destination)
        }
        return true
    }

    private fun routeWorldMap(destination: SlurlDestination): Boolean {
        target.onRecordBreadcrumb("slurl", "World map SLurl received: ${destination.toDisplayLabel()}")
        if (!target.isConnected) {
            val resolvedGridKey = SlurlParser.resolveGridKey(destination.gridHost, target.customGrids)
            target.onDisconnectedTeleport(destination, resolvedGridKey)
        } else {
            target.onOpenWorldMap(destination)
        }
        return true
    }
}
