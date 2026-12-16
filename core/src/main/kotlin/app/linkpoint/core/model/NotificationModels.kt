package app.linkpoint.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Filter category for the persistent Notification Center drawer. */
@Serializable
enum class NotificationCategory {
    ACTIONABLE,
    LINKS,
    ALERTS,
}

/** Specific source/payload type of a unified [NotificationRecord]. */
@Serializable
enum class NotificationKind {
    SCRIPT_PERMISSION,
    EXPERIENCE_PERMISSION,
    WEB_LINK,
    OFFER,
    SCRIPT_DIALOG,
    SIMULATOR_ALERT,
    MISSED_VOICE_CALL,
    GROUP_NOTICE,
    FRIEND_PRESENCE,
}

/** Specific offer subtype for [NotificationKind.OFFER] records so resolved/dismissed history cards retain their icon. */
@Serializable
enum class NotificationOfferSubtype {
    LURE,
    TELEPORT_REQUEST,
    FRIEND,
    INVENTORY,
    GROUP_INVITATION,
    CONFERENCE_INVITATION,
}

/** Lifecycle status of a notification card in the Notification Center. */
@Serializable
enum class NotificationStatus {
    UNREAD,
    READ,
    RESOLVED,
    DISMISSED,
    EXPIRED,
}

/**
 * Unified persistent notification record for alerts, web links (`LoadURL` / `IM_GOTO_URL`),
 * offers (teleport lures, friend requests, inventory offers, group invites), script dialogs,
 * and script permission requests.
 */
@Serializable
data class NotificationRecord(
    val id: String,
    val category: NotificationCategory,
    val kind: NotificationKind,
    val title: String,
    val subtitle: String = "",
    val body: String = "",
    val timestampMs: Long,
    val status: NotificationStatus = NotificationStatus.UNREAD,
    val resolutionSummary: String? = null,
    val requiresCaution: Boolean = false,
    val modal: Boolean = false,
    /** Validated or raw URL for [NotificationKind.WEB_LINK] entries. */
    val url: String? = null,
    /** Extracted destination host for [NotificationKind.WEB_LINK] entries. */
    val host: String? = null,
    /** Optional sender/object UUID string for actions like Mute/Block or correlating live queues. */
    val senderId: String? = null,
    /** Optional sender display name for Block actions. */
    val senderName: String? = null,
    /** Whether [senderId] refers to an object (true) or resident (false). */
    val senderIsObject: Boolean = false,
    /** Correlates with [PendingOffer.id], [ScriptDialog], or [ScriptPermissionPrompt] in live session queues. */
    val referenceId: String? = null,
    /** True for notifications tied to a live simulator session channel (e.g. script dialogs/permissions). */
    val sessionBound: Boolean = false,
    /** Optional offer subtype for [NotificationKind.OFFER] entries so resolved/dismissed cards retain their original icon. */
    val offerSubtype: NotificationOfferSubtype? = null,
    /** Voice session UUID string for [NotificationKind.MISSED_VOICE_CALL] callback actions. */
    val voiceSessionId: String? = null,
    /** Whether a [NotificationKind.MISSED_VOICE_CALL] record was a group voice call (true) or P2P call (false). */
    val voiceIsGroupCall: Boolean = false,
    /** Optional group UUID string for [NotificationKind.GROUP_NOTICE] entries. */
    val groupId: String? = null,
    /** Whether a [NotificationKind.GROUP_NOTICE] entry carries an inventory attachment. */
    val hasAttachment: Boolean = false,
    /** Optional attachment display name for [NotificationKind.GROUP_NOTICE] entries. */
    val attachmentName: String? = null,
    /** Optional attachment asset type label (e.g. "Object", "Landmark") for [NotificationKind.GROUP_NOTICE] entries. */
    val attachmentTypeLabel: String? = null,
) {
    val isActive: Boolean get() = status == NotificationStatus.UNREAD || status == NotificationStatus.READ
    val isHistory: Boolean get() = !isActive

    companion object {
        const val FRIEND_PRESENCE_ONLINE = "online"
        const val FRIEND_PRESENCE_OFFLINE = "offline"
    }
}

/** Per-account persisted Notification Center snapshot. */
@Serializable
data class PersistedNotifications(
    val items: List<NotificationRecord> = emptyList(),
    val doNotDisturb: Boolean = false,
)

/**
 * Pure-JVM persistence hook for per-account Notification Center state, modeled on [MuteCacheStore].
 * Implementations live in `:app` (e.g. `Prefs`) so `:core` remains free of Android imports.
 */
interface NotificationStore {
    fun load(agentId: UUID): PersistedNotifications?
    fun save(agentId: UUID, state: PersistedNotifications)
}

/** Default in-memory [NotificationStore] so standalone [app.linkpoint.core.ViewerSession] works without Android Prefs. */
class InMemoryNotificationStore : NotificationStore {
    private val map = ConcurrentHashMap<UUID, PersistedNotifications>()
    override fun load(agentId: UUID): PersistedNotifications? = map[agentId]
    override fun save(agentId: UUID, state: PersistedNotifications) {
        map[agentId] = state
    }
}

/** JSON codec and retention helpers for [PersistedNotifications]. */
object NotificationCodec {
    const val MAX_HISTORY = 200

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(state: PersistedNotifications): String = json.encodeToString(state.copy(items = state.items.take(MAX_HISTORY)))

    fun decode(raw: String): PersistedNotifications? = if (raw.isBlank()) {
        null
    } else {
        runCatching {
            val decoded = json.decodeFromString<PersistedNotifications>(raw)
            decoded.copy(items = decoded.items.take(MAX_HISTORY))
        }.getOrNull()
    }
}

/** Result of validating an external `LoadURL` or `IM_GOTO_URL` link. */
sealed class LoadUrlValidationResult {
    data class Valid(
        val url: String,
        val scheme: String,
        val host: String,
    ) : LoadUrlValidationResult()

    data class Rejected(val reason: String) : LoadUrlValidationResult()
}

/**
 * Pure-JVM validator for `LoadURL` (`Low 194`) and `IM_GOTO_URL` (`28`) links.
 * Only `https` and `http` schemes with a non-blank host are permitted.
 */
object LoadUrlValidator {
    fun validate(rawUrl: String?): LoadUrlValidationResult {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return LoadUrlValidationResult.Rejected("Empty URL")
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) {
            return LoadUrlValidationResult.Rejected("URL contains invalid whitespace or control characters")
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return LoadUrlValidationResult.Rejected("Malformed URL")
        val scheme = uri.scheme?.lowercase()
            ?: return LoadUrlValidationResult.Rejected("Missing URL scheme")
        if (scheme != "https" && scheme != "http") {
            return LoadUrlValidationResult.Rejected("Unsupported scheme '$scheme' (only https and http are allowed)")
        }
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: return LoadUrlValidationResult.Rejected("URL must include a destination host")
        return LoadUrlValidationResult.Valid(
            url = trimmed,
            scheme = scheme,
            host = host,
        )
    }
}

/**
 * Second Life `EMeanCollisionType` values from `MeanCollisionAlert` (Low 136).
 */
enum class MeanCollisionType(val code: Int, val description: String) {
    NONE(0, "collided with you"),
    BUMP(1, "bumped into you"),
    PUSH_OBJECT(2, "pushed you with llPushObject"),
    SELECTED_OBJECT(3, "hit you with a selected object"),
    SCRIPTED_OBJECT(4, "hit you with a scripted object"),
    PHYSICAL_OBJECT(5, "hit you with a physical object"),
    UNKNOWN(-1, "collided with you"),
    ;

    companion object {
        fun fromCode(code: Int): MeanCollisionType = when (code) {
            0 -> NONE
            1 -> BUMP
            2 -> PUSH_OBJECT
            3 -> SELECTED_OBJECT
            4 -> SCRIPTED_OBJECT
            5 -> PHYSICAL_OBJECT
            else -> UNKNOWN
        }
    }
}

/** One decoded entry from a `MeanCollisionAlert` (Low 136) `MeanCollision` variable block. */
data class MeanCollisionEntry(
    val perpetratorId: UUID,
    val timeSeconds: Long,
    val magnitude: Float,
    val type: MeanCollisionType,
    val rawType: Int,
)

/** Session-level structured collision alert record stored in [app.linkpoint.core.ViewerSession.meanCollisions]. */
data class MeanCollisionEvent(
    val id: Long,
    val perpetratorId: UUID,
    val perpetratorName: String?,
    val timeSeconds: Long,
    val magnitude: Float,
    val type: MeanCollisionType,
    val rawType: Int,
    val receivedAtMs: Long,
)
