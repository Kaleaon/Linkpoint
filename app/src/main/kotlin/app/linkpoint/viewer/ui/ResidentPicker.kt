package app.linkpoint.viewer.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.linkpoint.core.model.DirPeopleResult
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.net.Messages
import java.util.UUID

/** A resident suggestion for pickers (parcel access, etc.), merged across sources. */
data class ResidentSuggestion(
    val agentId: UUID,
    val name: String,
    val source: String,
)

/** Localized source labels for [ResidentSuggestion.source]; English defaults preserve tests. */
data class ResidentSuggestionSourceLabels(
    val directoryOnline: String = "Directory · Online",
    val directoryOffline: String = "Directory · Offline",
    val nearby: String = "Nearby",
    val friend: String = "Friend",
)

/** Production source labels from string resources (nearby/friend reuse existing keys). */
@Composable
fun residentSuggestionSourceLabels(): ResidentSuggestionSourceLabels = ResidentSuggestionSourceLabels(
    directoryOnline = stringResource(
        app.linkpoint.viewer.R.string.social_resident_source_directory_online,
    ),
    directoryOffline = stringResource(
        app.linkpoint.viewer.R.string.social_resident_source_directory_offline,
    ),
    nearby = stringResource(app.linkpoint.viewer.R.string.social_people_hub_tab_nearby),
    friend = stringResource(app.linkpoint.viewer.R.string.social_people_badge_friend),
)

/** Display name for a resident, never blank and never a raw UUID. */
fun resolveResidentDisplayName(
    primary: String?,
    fallback: String?,
    context: android.content.Context? = null,
): String = primary?.trim()?.takeIf { it.isNotEmpty() }
    ?: fallback?.trim()?.takeIf { it.isNotEmpty() }
    ?: context?.getString(app.linkpoint.viewer.R.string.social_resident_loading)
    ?: "Loading resident..."

/** Parse an advanced-entry UUID, rejecting blank/garbage/null UUID. */
fun parseFallbackUuid(raw: String?): UUID? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val parsed = runCatching { UUID.fromString(trimmed) }.getOrNull() ?: return null
    return parsed.takeIf { it != Messages.NULL_UUID }
}

/**
 * Merge directory, nearby, and friend residents into picker suggestions.
 * Blank query: nearby first, then friends. Query: directory first, then
 * nearby, then friends. Self is excluded and ids are deduplicated.
 */
fun buildResidentSuggestions(
    query: String,
    directoryPeople: List<DirPeopleResult>,
    nearbyAvatars: List<NearbyAvatar>,
    friends: List<Friend>,
    knownNames: Map<UUID, String>,
    selfId: UUID?,
    sourceLabels: ResidentSuggestionSourceLabels = ResidentSuggestionSourceLabels(),
): List<ResidentSuggestion> {
    val q = query.trim()
    val out = ArrayList<ResidentSuggestion>()
    val seen = HashSet<UUID>()
    fun add(id: UUID, name: String?, source: String) {
        if (id == selfId || id == Messages.NULL_UUID || !seen.add(id)) return
        val resolved = name?.trim().orEmpty()
        if (resolved.isEmpty()) {
            seen.remove(id)
            return
        }
        out += ResidentSuggestion(id, resolved, source)
    }
    fun matches(name: String?): Boolean = q.isEmpty() || name?.contains(q, ignoreCase = true) == true

    if (q.isNotEmpty()) {
        for (person in directoryPeople) {
            val name = "${person.firstName} ${person.lastName}".trim()
            if (matches(name)) {
                add(person.agentId, name, if (person.online) sourceLabels.directoryOnline else sourceLabels.directoryOffline)
            }
        }
    }
    val friendNames = friends.associate { it.id to it.name }
    for (avatar in nearbyAvatars) {
        val name = avatar.name?.takeIf { it.isNotBlank() }
            ?: knownNames[avatar.id]
            ?: friendNames[avatar.id]
        if (matches(name)) add(avatar.id, name, sourceLabels.nearby)
    }
    for (friend in friends) {
        val name = friend.name?.takeIf { it.isNotBlank() } ?: knownNames[friend.id]
        if (matches(name)) add(friend.id, name, sourceLabels.friend)
    }
    return out
}
