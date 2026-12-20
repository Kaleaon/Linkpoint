package app.linkpoint.core.wear

import app.linkpoint.core.tools.PresenceStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Shared Wearable Data Layer paths used by both `:app` (phone) and `:wear` (watch).
 */
object WearDataLayerPaths {
    const val PRESENCE_DATA_PATH = "/linkpoint/presence/snapshot"
    const val IM_UNREAD_DATA_PATH = "/linkpoint/im/unread"
    const val RADAR_NEARBY_DATA_PATH = "/linkpoint/radar/nearby"
    const val ROUTINES_STATE_DATA_PATH = "/linkpoint/routines/state"
    const val CAMERA_STATUS_DATA_PATH = "/linkpoint/camera/status"

    const val COMMAND_PATH_PREFIX = "/linkpoint/command/"
    const val CMD_TOGGLE_VOICE_MUTE = "${COMMAND_PATH_PREFIX}toggle_voice_mute"
    const val CMD_TOGGLE_AWAY = "${COMMAND_PATH_PREFIX}toggle_away"
    const val CMD_SET_PRESENCE = "${COMMAND_PATH_PREFIX}set_presence"
    const val CMD_TELEPORT_HOME = "${COMMAND_PATH_PREFIX}teleport_home"
    const val CMD_REQUEST_SYNC = "${COMMAND_PATH_PREFIX}request_sync"
    const val CMD_SEND_IM_REPLY = "${COMMAND_PATH_PREFIX}send_im_reply"
    const val CMD_RUN_QUICK_ROUTINE = "${COMMAND_PATH_PREFIX}run_quick_routine"
    const val CMD_STOP_QUICK_ROUTINE = "${COMMAND_PATH_PREFIX}stop_quick_routine"
    const val CMD_CAPTURE_SNAPSHOT = "${COMMAND_PATH_PREFIX}capture_snapshot"
}

/**
 * Shared Wearable `DataMap` keys for interactive companion snapshots.
 */
object WearCompanionKeys {
    const val PAYLOAD_JSON = "payload_json"
    const val UPDATED_AT_MS = "updated_at_ms"
}

/**
 * Strict bounds for synced Wear OS collections so DataItems stay small and battery-friendly.
 */
object WearSyncBounds {
    const val MAX_UNREAD_IM_THREADS = 5
    const val MAX_IM_PREVIEW_CHARS = 120
    const val MAX_IM_REPLY_CHARS = 512
    const val MAX_RADAR_AVATARS = 12
    const val MAX_QUICK_ROUTINES = 8
    const val MAX_ROUTINE_SUMMARY_CHARS = 120
    const val MAX_CAMERA_COUNTDOWN_SECONDS = 10
    const val MAX_STATUS_MESSAGE_CHARS = 160
}

/**
 * Shared Wearable `DataMap` keys for [WearPresenceSnapshot].
 */
object WearPresenceKeys {
    const val CONNECTED = "connected"
    const val REGION_NAME = "region_name"
    const val ONLINE_FRIENDS_COUNT = "online_friends_count"
    const val UNREAD_IM_COUNT = "unread_im_count"
    const val VOICE_ACTIVE = "voice_active"
    const val VOICE_MUTED = "voice_muted"
    const val PRESENCE_STATUS = "presence_status"
    const val UPDATED_AT_MS = "updated_at_ms"
    const val KEY_APP_LANGUAGE_TAG = "app_language_tag"
}

/**
 * Lightweight, immutable presence model synchronized over the Wearable Data Layer between
 * `:app` and `:wear`.
 */
data class WearPresenceSnapshot(
    val connected: Boolean = false,
    val regionName: String? = null,
    val onlineFriendsCount: Int = 0,
    val unreadImCount: Int = 0,
    val voiceActive: Boolean = false,
    val voiceMuted: Boolean = false,
    val presenceStatus: PresenceStatus = PresenceStatus.ONLINE,
    val updatedAtMs: Long = 0L,
    val appLanguageTag: String = "",
) {
    val isAway: Boolean
        get() = connected && (presenceStatus == PresenceStatus.AWAY || presenceStatus == PresenceStatus.BUSY)

    fun normalized(): WearPresenceSnapshot {
        val normalizedLanguageTag = appLanguageTag.trim()
        if (!connected) {
            return OFFLINE.copy(
                updatedAtMs = updatedAtMs.coerceAtLeast(0L),
                appLanguageTag = normalizedLanguageTag,
            )
        }
        return copy(
            regionName = regionName?.trim()?.takeIf { it.isNotEmpty() },
            onlineFriendsCount = onlineFriendsCount.coerceAtLeast(0),
            unreadImCount = unreadImCount.coerceAtLeast(0),
            voiceMuted = if (voiceActive) voiceMuted else false,
            updatedAtMs = updatedAtMs.coerceAtLeast(0L),
            appLanguageTag = normalizedLanguageTag,
        )
    }

    fun toPayloadMap(): Map<String, Any> {
        val norm = normalized()
        val map = LinkedHashMap<String, Any>(9)
        map[WearPresenceKeys.CONNECTED] = norm.connected
        if (norm.regionName != null) {
            map[WearPresenceKeys.REGION_NAME] = norm.regionName
        }
        map[WearPresenceKeys.ONLINE_FRIENDS_COUNT] = norm.onlineFriendsCount
        map[WearPresenceKeys.UNREAD_IM_COUNT] = norm.unreadImCount
        map[WearPresenceKeys.VOICE_ACTIVE] = norm.voiceActive
        map[WearPresenceKeys.VOICE_MUTED] = norm.voiceMuted
        map[WearPresenceKeys.PRESENCE_STATUS] = norm.presenceStatus.name
        map[WearPresenceKeys.UPDATED_AT_MS] = norm.updatedAtMs
        map[WearPresenceKeys.KEY_APP_LANGUAGE_TAG] = norm.appLanguageTag
        return map
    }

    companion object {
        val OFFLINE = WearPresenceSnapshot(
            connected = false,
            regionName = null,
            onlineFriendsCount = 0,
            unreadImCount = 0,
            voiceActive = false,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
            updatedAtMs = 0L,
            appLanguageTag = "",
        )

        fun fromPayloadMap(map: Map<String, Any?>): WearPresenceSnapshot {
            val connected = map[WearPresenceKeys.CONNECTED] as? Boolean ?: false
            val updatedAtMs = (map[WearPresenceKeys.UPDATED_AT_MS] as? Number)?.toLong() ?: 0L
            val appLanguageTag = (map[WearPresenceKeys.KEY_APP_LANGUAGE_TAG] as? String).orEmpty().trim()
            if (!connected) {
                return OFFLINE.copy(
                    updatedAtMs = updatedAtMs.coerceAtLeast(0L),
                    appLanguageTag = appLanguageTag,
                )
            }
            return WearPresenceSnapshot(
                connected = true,
                regionName = map[WearPresenceKeys.REGION_NAME] as? String,
                onlineFriendsCount = (map[WearPresenceKeys.ONLINE_FRIENDS_COUNT] as? Number)?.toInt() ?: 0,
                unreadImCount = (map[WearPresenceKeys.UNREAD_IM_COUNT] as? Number)?.toInt() ?: 0,
                voiceActive = map[WearPresenceKeys.VOICE_ACTIVE] as? Boolean ?: false,
                voiceMuted = map[WearPresenceKeys.VOICE_MUTED] as? Boolean ?: false,
                presenceStatus = PresenceStatus.fromKey(map[WearPresenceKeys.PRESENCE_STATUS] as? String),
                updatedAtMs = updatedAtMs,
                appLanguageTag = appLanguageTag,
            ).normalized()
        }
    }
}

/**
 * Compact unread IM thread preview synced over `/linkpoint/im/unread`.
 */
data class WearImPreview(
    val peerId: String,
    val peerName: String,
    val lastMessagePreview: String,
    val unreadCount: Int = 1,
    val timestampMs: Long = 0L,
) {
    fun normalized(): WearImPreview = copy(
        peerId = peerId.trim(),
        peerName = peerName.trim().take(64),
        lastMessagePreview = lastMessagePreview.trim().take(WearSyncBounds.MAX_IM_PREVIEW_CHARS),
        unreadCount = unreadCount.coerceAtLeast(1),
        timestampMs = timestampMs.coerceAtLeast(0L),
    )
}

/**
 * Bounded list of unread IM thread previews synced from phone to watch.
 */
data class WearImUnreadSnapshot(
    val connected: Boolean = false,
    val threads: List<WearImPreview> = emptyList(),
    val updatedAtMs: Long = 0L,
) {
    fun normalized(): WearImUnreadSnapshot {
        if (!connected) {
            return EMPTY.copy(updatedAtMs = updatedAtMs.coerceAtLeast(0L))
        }
        val cleanThreads = threads.asSequence()
            .map { it.normalized() }
            .filter { it.peerId.isNotEmpty() && it.peerName.isNotEmpty() }
            .distinctBy { it.peerId }
            .sortedByDescending { it.timestampMs }
            .take(WearSyncBounds.MAX_UNREAD_IM_THREADS)
            .toList()
        return copy(
            connected = true,
            threads = cleanThreads,
            updatedAtMs = updatedAtMs.coerceAtLeast(0L),
        )
    }

    fun contentEquals(other: WearImUnreadSnapshot): Boolean {
        val a = normalized()
        val b = other.normalized()
        return a.connected == b.connected && a.threads == b.threads
    }

    fun toJsonString(): String {
        val norm = normalized()
        return buildJsonObject {
            put("connected", norm.connected)
            put("updatedAtMs", norm.updatedAtMs)
            put(
                "threads",
                buildJsonArray {
                    for (thread in norm.threads) {
                        val _ = add(
                            buildJsonObject {
                                put("peerId", thread.peerId)
                                put("peerName", thread.peerName)
                                put("preview", thread.lastMessagePreview)
                                put("unreadCount", thread.unreadCount)
                                put("timestampMs", thread.timestampMs)
                            },
                        )
                    }
                },
            )
        }.toString()
    }

    fun toPayloadBytes(): ByteArray = toJsonString().toByteArray(Charsets.UTF_8)

    companion object {
        val EMPTY = WearImUnreadSnapshot(connected = false, threads = emptyList(), updatedAtMs = 0L)

        fun fromJsonString(raw: String?): WearImUnreadSnapshot {
            if (raw.isNullOrBlank()) return EMPTY
            val obj = parseJsonObjectOrNull(raw) ?: return EMPTY
            val connected = obj.booleanField("connected") ?: false
            val updatedAtMs = obj.longField("updatedAtMs") ?: 0L
            if (!connected) {
                return EMPTY.copy(updatedAtMs = updatedAtMs.coerceAtLeast(0L))
            }
            val arr = obj.arrayField("threads") ?: JsonArray(emptyList())
            val parsed = arr.mapNotNull { elem ->
                val item = elem as? JsonObject ?: return@mapNotNull null
                val peerId = item.stringField("peerId")?.trim().orEmpty()
                val peerName = item.stringField("peerName")?.trim().orEmpty()
                if (peerId.isEmpty() || peerName.isEmpty()) return@mapNotNull null
                WearImPreview(
                    peerId = peerId,
                    peerName = peerName,
                    lastMessagePreview = item.stringField("preview").orEmpty(),
                    unreadCount = item.intField("unreadCount") ?: 1,
                    timestampMs = item.longField("timestampMs") ?: 0L,
                )
            }
            return WearImUnreadSnapshot(
                connected = true,
                threads = parsed,
                updatedAtMs = updatedAtMs,
            ).normalized()
        }

        fun fromPayloadBytes(bytes: ByteArray?): WearImUnreadSnapshot = fromJsonString(bytes?.toString(Charsets.UTF_8))
    }
}

/**
 * Compact nearby avatar entry synced over `/linkpoint/radar/nearby`.
 */
data class WearNearbyAvatar(
    val id: String,
    val displayName: String,
    val distanceMeters: Double? = null,
) {
    fun normalized(): WearNearbyAvatar = copy(
        id = id.trim(),
        displayName = displayName.trim().take(64),
        distanceMeters = distanceMeters?.takeIf { it.isFinite() && it >= 0.0 },
    )
}

/**
 * Bounded list of closest nearby avatars synced from phone to watch.
 */
data class WearRadarSnapshot(
    val connected: Boolean = false,
    val avatars: List<WearNearbyAvatar> = emptyList(),
    val totalCount: Int = 0,
    val updatedAtMs: Long = 0L,
) {
    fun normalized(): WearRadarSnapshot {
        if (!connected) {
            return EMPTY.copy(updatedAtMs = updatedAtMs.coerceAtLeast(0L))
        }
        val cleanAvatars = avatars.asSequence()
            .map { it.normalized() }
            .filter { it.id.isNotEmpty() && it.displayName.isNotEmpty() }
            .distinctBy { it.id }
            .sortedWith(
                compareBy<WearNearbyAvatar>(
                    { it.distanceMeters ?: Double.POSITIVE_INFINITY },
                    { it.displayName.lowercase() },
                ),
            )
            .take(WearSyncBounds.MAX_RADAR_AVATARS)
            .toList()
        return copy(
            connected = true,
            avatars = cleanAvatars,
            totalCount = totalCount.coerceAtLeast(cleanAvatars.size),
            updatedAtMs = updatedAtMs.coerceAtLeast(0L),
        )
    }

    fun contentEquals(other: WearRadarSnapshot): Boolean {
        val a = normalized()
        val b = other.normalized()
        return a.connected == b.connected && a.totalCount == b.totalCount && a.avatars == b.avatars
    }

    fun toJsonString(): String {
        val norm = normalized()
        return buildJsonObject {
            put("connected", norm.connected)
            put("totalCount", norm.totalCount)
            put("updatedAtMs", norm.updatedAtMs)
            put(
                "avatars",
                buildJsonArray {
                    for (avatar in norm.avatars) {
                        val _ = add(
                            buildJsonObject {
                                put("id", avatar.id)
                                put("displayName", avatar.displayName)
                                avatar.distanceMeters?.let { put("distanceMeters", it) }
                            },
                        )
                    }
                },
            )
        }.toString()
    }

    fun toPayloadBytes(): ByteArray = toJsonString().toByteArray(Charsets.UTF_8)

    companion object {
        val EMPTY = WearRadarSnapshot(connected = false, avatars = emptyList(), totalCount = 0, updatedAtMs = 0L)

        fun fromJsonString(raw: String?): WearRadarSnapshot {
            if (raw.isNullOrBlank()) return EMPTY
            val obj = parseJsonObjectOrNull(raw) ?: return EMPTY
            val connected = obj.booleanField("connected") ?: false
            val updatedAtMs = obj.longField("updatedAtMs") ?: 0L
            if (!connected) {
                return EMPTY.copy(updatedAtMs = updatedAtMs.coerceAtLeast(0L))
            }
            val arr = obj.arrayField("avatars") ?: JsonArray(emptyList())
            val parsed = arr.mapNotNull { elem ->
                val item = elem as? JsonObject ?: return@mapNotNull null
                val id = item.stringField("id")?.trim().orEmpty()
                val displayName = item.stringField("displayName")?.trim().orEmpty()
                if (id.isEmpty() || displayName.isEmpty()) return@mapNotNull null
                WearNearbyAvatar(
                    id = id,
                    displayName = displayName,
                    distanceMeters = item.doubleField("distanceMeters"),
                )
            }
            val totalCount = obj.intField("totalCount") ?: parsed.size
            return WearRadarSnapshot(
                connected = true,
                avatars = parsed,
                totalCount = totalCount,
                updatedAtMs = updatedAtMs,
            ).normalized()
        }

        fun fromPayloadBytes(bytes: ByteArray?): WearRadarSnapshot = fromJsonString(bytes?.toString(Charsets.UTF_8))
    }
}

/**
 * Compact Quick Routine catalog entry synced over `/linkpoint/routines/state`.
 */
data class WearQuickRoutineItem(
    val id: String,
    val name: String,
    val summary: String = "",
    val iconKey: String = "",
    val stepCount: Int = 0,
    val isBuiltIn: Boolean = true,
) {
    fun normalized(): WearQuickRoutineItem = copy(
        id = id.trim(),
        name = name.trim().take(64),
        summary = summary.trim().take(WearSyncBounds.MAX_ROUTINE_SUMMARY_CHARS),
        iconKey = iconKey.trim().take(32),
        stepCount = stepCount.coerceAtLeast(0),
    )
}

/**
 * Execution lifecycle state mirrored from `QuickRoutineRunner.status` to Wear OS.
 */
enum class WearRoutineRunState {
    IDLE,
    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED,
    ;

    companion object {
        fun fromKey(raw: String?): WearRoutineRunState = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: IDLE
    }
}

/**
 * Bounded Quick Routine catalog and active runner status synced from phone to watch.
 */
data class WearRoutinesSnapshot(
    val connected: Boolean = false,
    val routines: List<WearQuickRoutineItem> = emptyList(),
    val runState: WearRoutineRunState = WearRoutineRunState.IDLE,
    val activeRoutineId: String? = null,
    val activeRoutineName: String? = null,
    val stepIndex: Int = 0,
    val totalSteps: Int = 0,
    val statusMessage: String? = null,
    val updatedAtMs: Long = 0L,
) {
    fun normalized(): WearRoutinesSnapshot {
        if (!connected) {
            return EMPTY.copy(updatedAtMs = updatedAtMs.coerceAtLeast(0L))
        }
        val cleanRoutines = routines.asSequence()
            .map { it.normalized() }
            .filter { it.id.isNotEmpty() && it.name.isNotEmpty() }
            .distinctBy { it.id }
            .take(WearSyncBounds.MAX_QUICK_ROUTINES)
            .toList()
        return copy(
            connected = true,
            routines = cleanRoutines,
            activeRoutineId = activeRoutineId?.trim()?.takeIf { it.isNotEmpty() },
            activeRoutineName = activeRoutineName?.trim()?.takeIf { it.isNotEmpty() }?.take(64),
            stepIndex = stepIndex.coerceAtLeast(0),
            totalSteps = totalSteps.coerceAtLeast(0),
            statusMessage = statusMessage?.trim()?.takeIf { it.isNotEmpty() }?.take(WearSyncBounds.MAX_STATUS_MESSAGE_CHARS),
            updatedAtMs = updatedAtMs.coerceAtLeast(0L),
        )
    }

    fun contentEquals(other: WearRoutinesSnapshot): Boolean {
        val a = normalized()
        val b = other.normalized()
        return a.connected == b.connected &&
            a.routines == b.routines &&
            a.runState == b.runState &&
            a.activeRoutineId == b.activeRoutineId &&
            a.activeRoutineName == b.activeRoutineName &&
            a.stepIndex == b.stepIndex &&
            a.totalSteps == b.totalSteps &&
            a.statusMessage == b.statusMessage
    }

    fun toJsonString(): String {
        val norm = normalized()
        return buildJsonObject {
            put("connected", norm.connected)
            put("runState", norm.runState.name)
            norm.activeRoutineId?.let { put("activeRoutineId", it) }
            norm.activeRoutineName?.let { put("activeRoutineName", it) }
            put("stepIndex", norm.stepIndex)
            put("totalSteps", norm.totalSteps)
            norm.statusMessage?.let { put("statusMessage", it) }
            put("updatedAtMs", norm.updatedAtMs)
            put(
                "routines",
                buildJsonArray {
                    for (routine in norm.routines) {
                        val _ = add(
                            buildJsonObject {
                                put("id", routine.id)
                                put("name", routine.name)
                                put("summary", routine.summary)
                                put("iconKey", routine.iconKey)
                                put("stepCount", routine.stepCount)
                                put("isBuiltIn", routine.isBuiltIn)
                            },
                        )
                    }
                },
            )
        }.toString()
    }

    fun toPayloadBytes(): ByteArray = toJsonString().toByteArray(Charsets.UTF_8)

    companion object {
        val EMPTY = WearRoutinesSnapshot(connected = false, routines = emptyList(), updatedAtMs = 0L)

        fun fromJsonString(raw: String?): WearRoutinesSnapshot {
            if (raw.isNullOrBlank()) return EMPTY
            val obj = parseJsonObjectOrNull(raw) ?: return EMPTY
            val connected = obj.booleanField("connected") ?: false
            val updatedAtMs = obj.longField("updatedAtMs") ?: 0L
            if (!connected) {
                return EMPTY.copy(updatedAtMs = updatedAtMs.coerceAtLeast(0L))
            }
            val arr = obj.arrayField("routines") ?: JsonArray(emptyList())
            val parsed = arr.mapNotNull { elem ->
                val item = elem as? JsonObject ?: return@mapNotNull null
                val id = item.stringField("id")?.trim().orEmpty()
                val name = item.stringField("name")?.trim().orEmpty()
                if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
                WearQuickRoutineItem(
                    id = id,
                    name = name,
                    summary = item.stringField("summary").orEmpty(),
                    iconKey = item.stringField("iconKey").orEmpty(),
                    stepCount = item.intField("stepCount") ?: 0,
                    isBuiltIn = item.booleanField("isBuiltIn") ?: true,
                )
            }
            return WearRoutinesSnapshot(
                connected = true,
                routines = parsed,
                runState = WearRoutineRunState.fromKey(obj.stringField("runState")),
                activeRoutineId = obj.stringField("activeRoutineId"),
                activeRoutineName = obj.stringField("activeRoutineName"),
                stepIndex = obj.intField("stepIndex") ?: 0,
                totalSteps = obj.intField("totalSteps") ?: 0,
                statusMessage = obj.stringField("statusMessage"),
                updatedAtMs = updatedAtMs,
            ).normalized()
        }

        fun fromPayloadBytes(bytes: ByteArray?): WearRoutinesSnapshot = fromJsonString(bytes?.toString(Charsets.UTF_8))
    }
}

/**
 * Remote camera shutter feedback state synced over `/linkpoint/camera/status`.
 */
enum class WearCameraCaptureState {
    IDLE,
    CAPTURING,
    SAVED,
    ERROR,
    ;

    companion object {
        fun fromKey(raw: String?): WearCameraCaptureState = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: IDLE
    }
}

/**
 * Remote viewport snapshot status synced from phone to watch.
 */
data class WearCameraStatusSnapshot(
    val state: WearCameraCaptureState = WearCameraCaptureState.IDLE,
    val fileName: String? = null,
    val errorMessage: String? = null,
    val updatedAtMs: Long = 0L,
) {
    fun normalized(): WearCameraStatusSnapshot = copy(
        fileName = fileName?.trim()?.takeIf { it.isNotEmpty() }?.take(120),
        errorMessage = errorMessage?.trim()?.takeIf { it.isNotEmpty() }?.take(WearSyncBounds.MAX_STATUS_MESSAGE_CHARS),
        updatedAtMs = updatedAtMs.coerceAtLeast(0L),
    )

    fun contentEquals(other: WearCameraStatusSnapshot): Boolean {
        val a = normalized()
        val b = other.normalized()
        return a.state == b.state && a.fileName == b.fileName && a.errorMessage == b.errorMessage
    }

    fun toJsonString(): String {
        val norm = normalized()
        return buildJsonObject {
            put("state", norm.state.name)
            norm.fileName?.let { put("fileName", it) }
            norm.errorMessage?.let { put("errorMessage", it) }
            put("updatedAtMs", norm.updatedAtMs)
        }.toString()
    }

    fun toPayloadBytes(): ByteArray = toJsonString().toByteArray(Charsets.UTF_8)

    companion object {
        val IDLE = WearCameraStatusSnapshot(state = WearCameraCaptureState.IDLE, updatedAtMs = 0L)

        fun fromJsonString(raw: String?): WearCameraStatusSnapshot {
            if (raw.isNullOrBlank()) return IDLE
            val obj = parseJsonObjectOrNull(raw) ?: return IDLE
            return WearCameraStatusSnapshot(
                state = WearCameraCaptureState.fromKey(obj.stringField("state")),
                fileName = obj.stringField("fileName"),
                errorMessage = obj.stringField("errorMessage"),
                updatedAtMs = obj.longField("updatedAtMs") ?: 0L,
            ).normalized()
        }

        fun fromPayloadBytes(bytes: ByteArray?): WearCameraStatusSnapshot = fromJsonString(bytes?.toString(Charsets.UTF_8))
    }
}

/**
 * Commands sent from the Wear OS companion app or Tile to the phone's `ViewerService`
 * via the Wearable `MessageClient`.
 */
sealed class WearCommand {
    data object ToggleVoiceMute : WearCommand()

    data object ToggleAway : WearCommand()

    data class SetPresence(val status: PresenceStatus) : WearCommand()

    data object TeleportHome : WearCommand()

    data object RequestSync : WearCommand()

    data class SendImReply(
        val peerId: String,
        val message: String,
        val peerName: String? = null,
    ) : WearCommand()

    data class RunQuickRoutine(val routineId: String) : WearCommand()

    data object StopQuickRoutine : WearCommand()

    data class CaptureSnapshot(val countdownSeconds: Int = 0) : WearCommand()

    fun toPathAndPayload(): Pair<String, ByteArray> = when (this) {
        ToggleVoiceMute -> WearDataLayerPaths.CMD_TOGGLE_VOICE_MUTE to ByteArray(0)

        ToggleAway -> WearDataLayerPaths.CMD_TOGGLE_AWAY to ByteArray(0)

        is SetPresence -> WearDataLayerPaths.CMD_SET_PRESENCE to status.name.toByteArray(Charsets.UTF_8)

        TeleportHome -> WearDataLayerPaths.CMD_TELEPORT_HOME to ByteArray(0)

        RequestSync -> WearDataLayerPaths.CMD_REQUEST_SYNC to ByteArray(0)

        is SendImReply -> {
            val json = buildJsonObject {
                put("peerId", peerId.trim())
                put("message", message.trim().take(WearSyncBounds.MAX_IM_REPLY_CHARS))
                peerName?.trim()?.takeIf { it.isNotEmpty() }?.let { put("peerName", it.take(64)) }
            }.toString()
            WearDataLayerPaths.CMD_SEND_IM_REPLY to json.toByteArray(Charsets.UTF_8)
        }

        is RunQuickRoutine ->
            WearDataLayerPaths.CMD_RUN_QUICK_ROUTINE to
                routineId.trim().toByteArray(Charsets.UTF_8)

        StopQuickRoutine -> WearDataLayerPaths.CMD_STOP_QUICK_ROUTINE to ByteArray(0)

        is CaptureSnapshot -> {
            val clamped = countdownSeconds.coerceIn(0, WearSyncBounds.MAX_CAMERA_COUNTDOWN_SECONDS)
            val json = buildJsonObject {
                put("countdownSeconds", clamped)
            }.toString()
            WearDataLayerPaths.CMD_CAPTURE_SNAPSHOT to json.toByteArray(Charsets.UTF_8)
        }
    }

    companion object {
        fun fromPathAndPayload(path: String, payload: ByteArray?): WearCommand? = when (path) {
            WearDataLayerPaths.CMD_TOGGLE_VOICE_MUTE -> ToggleVoiceMute

            WearDataLayerPaths.CMD_TOGGLE_AWAY -> ToggleAway

            WearDataLayerPaths.CMD_SET_PRESENCE -> {
                val raw = payload?.toString(Charsets.UTF_8)?.trim()
                if (raw.isNullOrEmpty()) null else SetPresence(PresenceStatus.fromKey(raw))
            }

            WearDataLayerPaths.CMD_TELEPORT_HOME -> TeleportHome

            WearDataLayerPaths.CMD_REQUEST_SYNC -> RequestSync

            WearDataLayerPaths.CMD_SEND_IM_REPLY -> {
                val obj = parseJsonObjectOrNull(payload?.toString(Charsets.UTF_8)) ?: return null
                val peerId = obj.stringField("peerId")?.trim().orEmpty()
                val message = obj.stringField("message")?.trim().orEmpty()
                if (peerId.isEmpty() || message.isEmpty()) return null
                if (runCatching { UUID.fromString(peerId) }.isFailure) return null
                val peerName = obj.stringField("peerName")?.trim()?.takeIf { it.isNotEmpty() }?.take(64)
                SendImReply(
                    peerId = peerId,
                    message = message.take(WearSyncBounds.MAX_IM_REPLY_CHARS),
                    peerName = peerName,
                )
            }

            WearDataLayerPaths.CMD_RUN_QUICK_ROUTINE -> {
                val routineId = payload?.toString(Charsets.UTF_8)?.trim()
                if (routineId.isNullOrEmpty() || routineId.length > 128) null else RunQuickRoutine(routineId)
            }

            WearDataLayerPaths.CMD_STOP_QUICK_ROUTINE -> StopQuickRoutine

            WearDataLayerPaths.CMD_CAPTURE_SNAPSHOT -> {
                if (payload == null || payload.isEmpty()) {
                    CaptureSnapshot(countdownSeconds = 0)
                } else {
                    val obj = parseJsonObjectOrNull(payload.toString(Charsets.UTF_8)) ?: return null
                    val rawSeconds = obj.intField("countdownSeconds") ?: return null
                    if (rawSeconds < 0 || rawSeconds > WearSyncBounds.MAX_CAMERA_COUNTDOWN_SECONDS) {
                        null
                    } else {
                        CaptureSnapshot(countdownSeconds = rawSeconds)
                    }
                }
            }

            else -> null
        }
    }
}

private fun parseJsonObjectOrNull(raw: String?): JsonObject? {
    if (raw.isNullOrBlank()) return null
    return runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
}

private fun JsonObject.stringField(key: String): String? {
    val prim = this[key] as? JsonPrimitive ?: return null
    return if (prim.isString) prim.content else null
}

private fun JsonObject.booleanField(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

private fun JsonObject.intField(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.longField(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

private fun JsonObject.doubleField(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

private fun JsonObject.arrayField(key: String): JsonArray? = this[key] as? JsonArray
