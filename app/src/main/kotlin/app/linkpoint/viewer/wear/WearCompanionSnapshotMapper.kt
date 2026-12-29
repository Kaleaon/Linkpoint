package app.linkpoint.viewer.wear

import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineStatus
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.wear.WearImPreview
import app.linkpoint.core.wear.WearImUnreadSnapshot
import app.linkpoint.core.wear.WearNearbyAvatar
import app.linkpoint.core.wear.WearQuickRoutineItem
import app.linkpoint.core.wear.WearRadarSnapshot
import app.linkpoint.core.wear.WearRoutineRunState
import app.linkpoint.core.wear.WearRoutinesSnapshot
import java.util.UUID

/**
 * Pure mappers from live phone `ViewerSession` / `QuickRoutineRunner` state into bounded
 * Wear OS companion snapshots.
 */
internal object WearCompanionSnapshotMapper {
    fun mapUnreadIms(
        connectionState: ConnectionState,
        chatEntries: List<ChatEntry>,
        unreadImCounts: Map<UUID, Int>,
        knownNameLookup: (UUID) -> String? = { null },
    ): WearImUnreadSnapshot {
        if (connectionState != ConnectionState.CONNECTED) {
            return WearImUnreadSnapshot.EMPTY
        }
        if (unreadImCounts.isEmpty()) {
            return WearImUnreadSnapshot(connected = true, threads = emptyList())
        }
        val latestBySession = HashMap<UUID, ChatEntry>()
        for (entry in chatEntries) {
            if (entry.kind != ChatKind.IM || entry.outgoing) continue
            val sid = entry.sessionId ?: continue
            if ((unreadImCounts[sid] ?: 0) <= 0) continue
            val prev = latestBySession[sid]
            if (prev == null || entry.timestampMs >= prev.timestampMs) {
                latestBySession[sid] = entry
            }
        }
        val previews = latestBySession.mapNotNull { (sessionId, entry) ->
            val peerUuid = entry.fromId ?: return@mapNotNull null
            val unread = unreadImCounts[sessionId] ?: return@mapNotNull null
            if (unread <= 0) return@mapNotNull null
            val resolvedName = entry.peerName?.trim()?.takeIf { it.isNotEmpty() }
                ?: entry.fromName.trim().takeIf { it.isNotEmpty() }
                ?: knownNameLookup(peerUuid)?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            WearImPreview(
                peerId = peerUuid.toString(),
                peerName = resolvedName,
                lastMessagePreview = entry.text,
                unreadCount = unread,
                timestampMs = entry.timestampMs,
            )
        }
        return WearImUnreadSnapshot(
            connected = true,
            threads = previews,
        ).normalized()
    }

    fun mapNearbyRadar(
        connectionState: ConnectionState,
        nearby: List<NearbyAvatar>,
        knownNameLookup: (UUID) -> String? = { null },
    ): WearRadarSnapshot {
        if (connectionState != ConnectionState.CONNECTED) {
            return WearRadarSnapshot.EMPTY
        }
        val avatars = nearby.mapNotNull { av ->
            val resolvedName = av.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: knownNameLookup(av.id)?.trim()?.takeIf { it.isNotEmpty() }
                ?: av.id.toString().take(8)
            WearNearbyAvatar(
                id = av.id.toString(),
                displayName = resolvedName,
                distanceMeters = av.distance,
            )
        }
        return WearRadarSnapshot(
            connected = true,
            avatars = avatars,
            totalCount = nearby.size,
        ).normalized()
    }

    fun mapRoutines(
        connectionState: ConnectionState,
        routines: List<QuickRoutine>,
        status: QuickRoutineStatus,
    ): WearRoutinesSnapshot {
        if (connectionState != ConnectionState.CONNECTED) {
            return WearRoutinesSnapshot.EMPTY
        }
        val items = routines.map { routine ->
            WearQuickRoutineItem(
                id = routine.id,
                name = routine.name,
                summary = routine.summary,
                iconKey = routine.icon.name,
                stepCount = routine.steps.size,
                isBuiltIn = routine.isBuiltIn,
            )
        }
        return when (status) {
            QuickRoutineStatus.Idle -> WearRoutinesSnapshot(
                connected = true,
                routines = items,
                runState = WearRoutineRunState.IDLE,
            ).normalized()

            is QuickRoutineStatus.Running -> WearRoutinesSnapshot(
                connected = true,
                routines = items,
                runState = WearRoutineRunState.RUNNING,
                activeRoutineId = status.routineId,
                activeRoutineName = status.routineName,
                stepIndex = status.stepIndex + 1,
                totalSteps = status.totalSteps,
                statusMessage = status.stepLabel,
            ).normalized()

            is QuickRoutineStatus.Completed -> WearRoutinesSnapshot(
                connected = true,
                routines = items,
                runState = WearRoutineRunState.COMPLETED,
                activeRoutineId = status.routineId,
                activeRoutineName = status.routineName,
                stepIndex = status.stepsExecuted,
                totalSteps = status.stepsExecuted,
                statusMessage = status.summary,
            ).normalized()

            is QuickRoutineStatus.Cancelled -> WearRoutinesSnapshot(
                connected = true,
                routines = items,
                runState = WearRoutineRunState.CANCELLED,
                activeRoutineId = status.routineId,
                activeRoutineName = status.routineName,
                stepIndex = status.completedSteps,
                totalSteps = status.totalSteps,
                statusMessage = status.reason,
            ).normalized()

            is QuickRoutineStatus.Failed -> WearRoutinesSnapshot(
                connected = true,
                routines = items,
                runState = WearRoutineRunState.FAILED,
                activeRoutineId = status.routineId,
                activeRoutineName = status.routineName,
                stepIndex = status.failedStepIndex + 1,
                totalSteps = status.totalSteps,
                statusMessage = status.errorMessage,
            ).normalized()
        }
    }
}
