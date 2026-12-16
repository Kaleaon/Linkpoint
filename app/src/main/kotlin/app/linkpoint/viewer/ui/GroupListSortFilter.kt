package app.linkpoint.viewer.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.viewer.R
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import java.util.Locale
import java.util.UUID

enum class GroupListSortMode {
    RECENT_ACTIVITY,
    UNREAD_FIRST,
    ALPHABETICAL,
}

/**
 * Pure filtering and sorting helper shared by `GroupsScreen`, the Roles sub-view group picker,
 * and `GroupsChat`. Preserves `ViewerSession._groups` base ordering while projecting user-selected
 * search, active-tag pinning, and sort order.
 */
object GroupListSortFilter {

    fun activityTimestampsByGroup(
        groupChat: Map<UUID, List<GroupChatEntry>>,
        groupNotices: List<GroupNotice>,
    ): Map<UUID, Long> {
        val result = HashMap<UUID, Long>(groupChat.size + 4)
        for ((groupId, entries) in groupChat) {
            var latest = 0L
            for (entry in entries) {
                if (entry.timestampMs > latest) {
                    latest = entry.timestampMs
                }
            }
            if (latest > 0L) {
                result[groupId] = latest
            }
        }
        for (notice in groupNotices) {
            val current = result[notice.groupId] ?: 0L
            if (notice.timestampMs > current) {
                result[notice.groupId] = notice.timestampMs
            }
        }
        return result
    }

    fun latestActivityTimestampMs(
        groupId: UUID,
        groupChat: Map<UUID, List<GroupChatEntry>>,
        groupNotices: List<GroupNotice>,
    ): Long {
        var latest = 0L
        groupChat[groupId]?.forEach { entry ->
            if (entry.timestampMs > latest) latest = entry.timestampMs
        }
        for (notice in groupNotices) {
            if (notice.groupId == groupId && notice.timestampMs > latest) {
                latest = notice.timestampMs
            }
        }
        return latest
    }

    fun filterAndSort(
        groups: List<GroupInfo>,
        query: String = "",
        sortMode: GroupListSortMode = GroupListSortMode.ALPHABETICAL,
        activeGroupId: UUID? = null,
        pinActiveGroup: Boolean = false,
        activeSessions: Set<UUID> = emptySet(),
        groupChat: Map<UUID, List<GroupChatEntry>> = emptyMap(),
        groupNotices: List<GroupNotice> = emptyList(),
        unreadChatCounts: Map<UUID, Int> = emptyMap(),
        unreadNoticeCounts: Map<UUID, Int> = emptyMap(),
    ): List<GroupInfo> {
        val normalizedQuery = query.trim()
        val filtered = if (normalizedQuery.isEmpty()) {
            groups
        } else {
            groups.filter { it.name.contains(normalizedQuery, ignoreCase = true) }
        }
        if (filtered.size <= 1) return filtered

        val activityTimestamps = if (sortMode == GroupListSortMode.ALPHABETICAL) {
            emptyMap()
        } else {
            activityTimestampsByGroup(groupChat, groupNotices)
        }

        fun unreadCount(groupId: UUID): Int {
            val chatUnread = (unreadChatCounts[groupId] ?: 0).coerceAtLeast(0)
            val noticeUnread = (unreadNoticeCounts[groupId] ?: 0).coerceAtLeast(0)
            return chatUnread + noticeUnread
        }

        val comparator = Comparator<GroupInfo> { a, b ->
            if (pinActiveGroup && activeGroupId != null) {
                val aPinned = a.id == activeGroupId
                val bPinned = b.id == activeGroupId
                if (aPinned != bPinned) {
                    return@Comparator if (aPinned) -1 else 1
                }
            }

            when (sortMode) {
                GroupListSortMode.ALPHABETICAL -> Unit

                GroupListSortMode.RECENT_ACTIVITY -> {
                    val aTs = activityTimestamps[a.id] ?: 0L
                    val bTs = activityTimestamps[b.id] ?: 0L
                    val aUnread = unreadCount(a.id)
                    val bUnread = unreadCount(b.id)
                    val aSession = a.id in activeSessions
                    val bSession = b.id in activeSessions
                    val aActive = aTs > 0L || aUnread > 0 || aSession
                    val bActive = bTs > 0L || bUnread > 0 || bSession
                    if (aActive != bActive) {
                        return@Comparator if (aActive) -1 else 1
                    }
                    if (aTs != bTs) {
                        return@Comparator bTs.compareTo(aTs)
                    }
                    val aHasUnread = aUnread > 0
                    val bHasUnread = bUnread > 0
                    if (aHasUnread != bHasUnread) {
                        return@Comparator if (aHasUnread) -1 else 1
                    }
                    if (aUnread != bUnread) {
                        return@Comparator bUnread.compareTo(aUnread)
                    }
                    if (aSession != bSession) {
                        return@Comparator if (aSession) -1 else 1
                    }
                }

                GroupListSortMode.UNREAD_FIRST -> {
                    val aUnread = unreadCount(a.id)
                    val bUnread = unreadCount(b.id)
                    val aHasUnread = aUnread > 0
                    val bHasUnread = bUnread > 0
                    if (aHasUnread != bHasUnread) {
                        return@Comparator if (aHasUnread) -1 else 1
                    }
                    if (aUnread != bUnread) {
                        return@Comparator bUnread.compareTo(aUnread)
                    }
                    val aSession = a.id in activeSessions
                    val bSession = b.id in activeSessions
                    if (aSession != bSession) {
                        return@Comparator if (aSession) -1 else 1
                    }
                    val aTs = activityTimestamps[a.id] ?: 0L
                    val bTs = activityTimestamps[b.id] ?: 0L
                    if (aTs != bTs) {
                        return@Comparator bTs.compareTo(aTs)
                    }
                }
            }

            val nameCmp = a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT))
            if (nameCmp != 0) nameCmp else a.id.toString().compareTo(b.id.toString())
        }

        return filtered.sortedWith(comparator)
    }
}

@Composable
internal fun GroupSearchAndSortControls(
    query: String,
    onQueryChange: (String) -> Unit,
    sortMode: GroupListSortMode,
    onSortModeChange: (GroupListSortMode) -> Unit,
    worldInput: WorldInputController,
    testTagPrefix: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text(stringResource(R.string.group_search_placeholder)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    ThemedIconButton(
                        onClick = { onQueryChange("") },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("${testTagPrefix}_search_clear"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = stringResource(R.string.group_search_clear_cd),
                        )
                    }
                }
            } else {
                null
            },
            singleLine = true,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .worldTextInputFocus(worldInput)
                .testTag("${testTagPrefix}_search_input"),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup()
                .testTag("${testTagPrefix}_sort_chips"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GroupListSortMode.entries.forEach { mode ->
                val labelRes = when (mode) {
                    GroupListSortMode.RECENT_ACTIVITY -> R.string.group_sort_recent_activity
                    GroupListSortMode.UNREAD_FIRST -> R.string.group_sort_unread_first
                    GroupListSortMode.ALPHABETICAL -> R.string.group_sort_alphabetical
                }
                ThemedChip(
                    selected = sortMode == mode,
                    onClick = { onSortModeChange(mode) },
                    label = { Text(stringResource(labelRes)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${testTagPrefix}_sort_chip_${mode.name.lowercase(Locale.ROOT)}"),
                )
            }
        }
    }
}

@Composable
internal fun GroupEmptyFilterState(
    query: String,
    onReset: () -> Unit,
    testTagPrefix: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp, horizontal = 12.dp)
            .testTag("${testTagPrefix}_empty_filter_state"),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.group_search_empty_title, query.trim()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        ThemedButton(
            onClick = onReset,
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("${testTagPrefix}_filter_reset_button"),
        ) {
            Text(stringResource(R.string.group_search_reset_action))
        }
    }
}
