package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.RecentInteractionSource
import app.linkpoint.core.RecentPerson
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.core.tools.ContactSets
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedContentColumn
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointExpandableState
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.UUID

/** Source filter options for [RecentPeopleScreen]. */
enum class RecentPeopleFilter(@param:StringRes val labelRes: Int) {
    ALL(R.string.social_recent_filter_all),
    CHAT(R.string.social_recent_filter_chat),
    IM(R.string.social_recent_filter_im),
    NEARBY(R.string.social_recent_filter_nearby),
}

/** Sort modes for [RecentPeopleScreen]. */
enum class RecentPeopleSort(@param:StringRes val labelRes: Int) {
    MOST_RECENT(R.string.social_recent_sort_most_recent),
    NAME(R.string.social_recent_sort_name),
}

/** Pure-Kotlin filtering, sorting, and formatting helpers for [RecentPeopleScreen]. */
internal object RecentPeopleFilterSortLogic {
    fun filterAndSort(
        people: List<RecentPerson>,
        query: String,
        filter: RecentPeopleFilter,
        sort: RecentPeopleSort,
        knownNames: Map<UUID, String> = emptyMap(),
        contactSetState: ContactSetState = ContactSetState.EMPTY,
        mutedIds: Set<UUID> = emptySet(),
        locale: Locale = Locale.getDefault(),
    ): List<RecentPerson> {
        val needle = query.trim().lowercase(locale)
        val filtered = people.filter { person ->
            val matchesSource = when (filter) {
                RecentPeopleFilter.ALL -> true

                RecentPeopleFilter.CHAT -> person.source == RecentInteractionSource.LOCAL_CHAT

                RecentPeopleFilter.IM -> person.source == RecentInteractionSource.IM

                RecentPeopleFilter.NEARBY ->
                    person.source == RecentInteractionSource.NEARBY ||
                        person.source == RecentInteractionSource.LEFT_REGION
            }
            if (!matchesSource) return@filter false
            if (needle.isEmpty()) return@filter true
            val baseName = resolveRawName(person, knownNames)
            val resolvedAlias = ContactSets.resolve(
                state = contactSetState,
                residentId = person.id,
                isBlocked = person.id in mutedIds,
            ).displayName(baseName)
            resolvedAlias.lowercase(locale).contains(needle) ||
                (baseName?.lowercase(locale)?.contains(needle) == true)
        }
        return when (sort) {
            RecentPeopleSort.MOST_RECENT -> filtered.sortedWith(
                compareByDescending<RecentPerson> { it.lastSeenAtMs }
                    .thenBy { it.id.toString() },
            )

            RecentPeopleSort.NAME -> {
                val cmp = LocaleFormatters.stringComparator(locale = locale)
                filtered.sortedWith(
                    compareBy<RecentPerson, String>(cmp) { person ->
                        val baseName = resolveRawName(person, knownNames)
                        ContactSets.resolve(
                            state = contactSetState,
                            residentId = person.id,
                            isBlocked = person.id in mutedIds,
                        ).displayName(baseName)
                    }.thenByDescending { it.lastSeenAtMs }
                        .thenBy { it.id.toString() },
                )
            }
        }
    }

    fun resolveRawName(person: RecentPerson, knownNames: Map<UUID, String>): String? = knownNames[person.id]?.trim()?.takeIf { it.isNotEmpty() }
        ?: person.name?.trim()?.takeIf { it.isNotEmpty() }

    fun initialsFor(displayName: String): String {
        val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty() || displayName == "—") return "?"
        return if (parts.size == 1) {
            parts[0].take(2).uppercase(Locale.ROOT)
        } else {
            "${parts[0].first()}${parts[1].first()}".uppercase(Locale.ROOT)
        }
    }

    @StringRes
    fun sourceLabelRes(source: RecentInteractionSource): Int = when (source) {
        RecentInteractionSource.LOCAL_CHAT -> R.string.social_recent_source_local_chat
        RecentInteractionSource.IM -> R.string.social_recent_source_im
        RecentInteractionSource.NEARBY -> R.string.social_recent_source_nearby
        RecentInteractionSource.LEFT_REGION -> R.string.social_recent_source_left_region
    }
}

@Composable
private fun formatRecentRelativeTime(lastSeenAtMs: Long, nowMs: Long): String {
    if (lastSeenAtMs <= 0L) return "—"
    val deltaSec = ((nowMs - lastSeenAtMs).coerceAtLeast(0L)) / 1_000L
    return when {
        deltaSec < 60L -> stringResource(R.string.social_recent_time_just_now)
        deltaSec < 3_600L -> stringResource(R.string.social_recent_time_minutes_ago, (deltaSec / 60L).toInt())
        deltaSec < 86_400L -> stringResource(R.string.social_recent_time_hours_ago, (deltaSec / 3_600L).toInt())
        else -> stringResource(R.string.social_recent_time_days_ago, (deltaSec / 86_400L).toInt())
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun RecentPeopleScreen(host: ViewerHost) {
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val recentPeople by host.session.recentPeople.collectAsState()
    val friends by host.session.friends.collectAsState()
    val nearby by host.session.nearby.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    val contacts by host.contacts.collectAsState()
    val contactSetState by host.contactSetState.collectAsState()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(RecentPeopleFilter.ALL) }
    var sortOrder by rememberSaveable { mutableStateOf(RecentPeopleSort.MOST_RECENT) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var confirmClearRecent by remember { mutableStateOf(false) }
    var selectedPersonId by remember { mutableStateOf<UUID?>(null) }
    var profileOf by remember { mutableStateOf<Pair<UUID, String>?>(null) }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(recentPeople.isNotEmpty()) {
        if (recentPeople.isNotEmpty()) {
            while (true) {
                delay(30_000L)
                nowMs = System.currentTimeMillis()
            }
        }
    }

    val friendIds = remember(friends) { friends.mapTo(HashSet()) { it.id } }
    val nearbyIds = remember(nearby) { nearby.mapTo(HashSet()) { it.id } }
    val savedContactIds = remember(contacts) { contacts.mapTo(HashSet()) { it.id } }

    val selectedPerson = remember(recentPeople, selectedPersonId) {
        selectedPersonId?.let { id -> recentPeople.firstOrNull { it.id == id } }
    }
    LaunchedEffect(recentPeople, selectedPersonId) {
        if (selectedPersonId != null && recentPeople.none { it.id == selectedPersonId }) {
            selectedPersonId = null
        }
    }

    profileOf?.let { (id, name) ->
        ProfileDialog(host, id, name) { profileOf = null }
    }

    if (confirmClearRecent) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.social_recent_clear_confirm_title),
            message = stringResource(R.string.social_recent_clear_confirm_message),
            confirmLabel = stringResource(R.string.social_recent_clear_confirm_action),
            confirmTestTag = "recent_people_clear_confirm_btn",
            dismissTestTag = "recent_people_clear_dismiss_btn",
            onDismiss = { confirmClearRecent = false },
            onConfirm = {
                confirmClearRecent = false
                selectedPersonId = null
                host.clearRecentPeople()
            },
        )
    }

    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    val visibleRecent = remember(
        recentPeople,
        searchQuery,
        filter,
        sortOrder,
        knownNames,
        contactSetState,
        mutedIds,
        activeLocaleTags,
        defaultLocale,
    ) {
        RecentPeopleFilterSortLogic.filterAndSort(
            people = recentPeople,
            query = searchQuery,
            filter = filter,
            sort = sortOrder,
            knownNames = knownNames,
            contactSetState = contactSetState,
            mutedIds = mutedIds,
            locale = defaultLocale,
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .testTag("recent_people_screen"),
    ) {
        val isExpanded = maxWidth >= 600.dp
        val cs = MaterialTheme.colorScheme

        val listContent: @Composable (Modifier) -> Unit = { listMod ->
            Column(listMod) {
                RecentPeopleControlsHeader(
                    host = host,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    filter = filter,
                    onFilterChange = { filter = it },
                    sortOrder = sortOrder,
                    sortMenuExpanded = sortMenuExpanded,
                    onSortMenuExpandedChange = { sortMenuExpanded = it },
                    onSortOrderChange = {
                        sortOrder = it
                        sortMenuExpanded = false
                    },
                    canClear = recentPeople.isNotEmpty(),
                    onRequestClear = { confirmClearRecent = true },
                )
                HorizontalDivider(color = cs.outlineVariant)
                if (visibleRecent.isEmpty()) {
                    val isFilteredEmpty = recentPeople.isNotEmpty()
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LinkpointStateBlock(
                            message = stringResource(
                                if (isFilteredEmpty) {
                                    R.string.social_recent_filtered_empty
                                } else {
                                    R.string.social_recent_empty
                                },
                            ),
                            actionLabel = if (isFilteredEmpty) {
                                stringResource(R.string.social_recent_reset_filters)
                            } else {
                                null
                            },
                            onAction = if (isFilteredEmpty) {
                                {
                                    searchQuery = ""
                                    filter = RecentPeopleFilter.ALL
                                }
                            } else {
                                null
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("recent_people_empty_state"),
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("recent_people_list"),
                    ) {
                        items(visibleRecent, key = { it.id }) { person ->
                            val rawName = RecentPeopleFilterSortLogic.resolveRawName(person, knownNames)
                            val isFriend = person.id in friendIds
                            val isBlocked = person.id in mutedIds
                            val displayName = ContactSets.resolve(
                                state = contactSetState,
                                residentId = person.id,
                                isBlocked = isBlocked,
                            ).displayName(rawName)
                            val sourceText = stringResource(RecentPeopleFilterSortLogic.sourceLabelRes(person.source))
                            val relativeText = formatRecentRelativeTime(person.lastSeenAtMs, nowMs)
                            RecentPersonRow(
                                person = person,
                                displayName = displayName,
                                subtitle = "$sourceText · $relativeText",
                                isFriend = isFriend,
                                isBlocked = isBlocked,
                                isSelected = selectedPersonId == person.id,
                                onSelect = { selectedPersonId = person.id },
                                onMessage = { host.imTarget.value = person.id to (rawName ?: "") },
                                onOpenProfile = { profileOf = person.id to (rawName ?: "") },
                            )
                            HorizontalDivider(color = cs.outlineVariant)
                        }
                    }
                }
            }
        }

        if (isExpanded) {
            val activePerson = selectedPerson
            if (activePerson != null) {
                Row(Modifier.fillMaxSize()) {
                    listContent(Modifier.weight(1f).fillMaxHeight())
                    Box(
                        modifier = Modifier
                            .weight(0.95f)
                            .fillMaxHeight()
                            .padding(10.dp),
                    ) {
                        RecentPersonDetailPanel(
                            host = host,
                            person = activePerson,
                            rawName = RecentPeopleFilterSortLogic.resolveRawName(activePerson, knownNames),
                            contactSetState = contactSetState,
                            isFriend = activePerson.id in friendIds,
                            isNearby = activePerson.id in nearbyIds,
                            isBlocked = activePerson.id in mutedIds,
                            isSavedContact = activePerson.id.toString() in savedContactIds,
                            isConnected = isConnected,
                            nowMs = nowMs,
                            onClose = { selectedPersonId = null },
                            onOpenProfile = { id, name -> profileOf = id to name },
                        )
                    }
                }
            } else {
                ResponsiveScreenContainer(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: listContent applies densityTokens screen padding
                ) {
                    listContent(Modifier.fillMaxSize())
                }
            }
        } else {
            listContent(Modifier.fillMaxSize())
            selectedPerson?.let { activePerson ->
                val rawName = RecentPeopleFilterSortLogic.resolveRawName(activePerson, knownNames)
                val paneTitle = ContactSets.resolve(
                    state = contactSetState,
                    residentId = activePerson.id,
                    isBlocked = activePerson.id in mutedIds,
                ).displayName(rawName)
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ThemedBottomSheet(
                    onDismissRequest = { selectedPersonId = null },
                    paneTitleText = paneTitle,
                    sheetState = sheetState,
                    delegateHeaderFocus = true,
                ) {
                    RecentPersonDetailPanel(
                        host = host,
                        person = activePerson,
                        rawName = rawName,
                        contactSetState = contactSetState,
                        isFriend = activePerson.id in friendIds,
                        isNearby = activePerson.id in nearbyIds,
                        isBlocked = activePerson.id in mutedIds,
                        isSavedContact = activePerson.id.toString() in savedContactIds,
                        isConnected = isConnected,
                        nowMs = nowMs,
                        onClose = { selectedPersonId = null },
                        onOpenProfile = { id, name -> profileOf = id to name },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecentPeopleControlsHeader(
    host: ViewerHost,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    filter: RecentPeopleFilter,
    onFilterChange: (RecentPeopleFilter) -> Unit,
    sortOrder: RecentPeopleSort,
    sortMenuExpanded: Boolean,
    onSortMenuExpandedChange: (Boolean) -> Unit,
    onSortOrderChange: (RecentPeopleSort) -> Unit,
    canClear: Boolean,
    onRequestClear: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val searchPlaceholder = stringResource(R.string.social_recent_search_placeholder)
        ThemedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            placeholder = { Text(searchPlaceholder) },
            accessibilityLabel = searchPlaceholder,
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    ThemedIconButton(
                        onClick = { onSearchQueryChange("") },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("recent_people_search_clear_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = stringResource(R.string.social_people_friends_search_clear),
                        )
                    }
                }
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .worldTextInputFocus(host.worldInput)
                .testTag("recent_people_search_input"),
        )
        ThemedFlowActionRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalSpacing = 6.dp,
            verticalSpacing = 6.dp,
        ) {
            FlowRow(
                modifier = Modifier
                    .selectableGroup()
                    .testTag("recent_people_filter_group"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (option in RecentPeopleFilter.entries) {
                    ThemedChip(
                        onClick = { onFilterChange(option) },
                        selected = filter == option,
                        label = { Text(stringResource(option.labelRes)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("recent_people_filter_${option.name.lowercase(Locale.ROOT)}"),
                    )
                }
            }
            Box {
                val activeSortName = stringResource(sortOrder.labelRes)
                ThemedChip(
                    onClick = { onSortMenuExpandedChange(true) },
                    label = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(stringResource(R.string.social_recent_sort_label, activeSortName))
                            Icon(
                                imageVector = Icons.Filled.ArrowDropDown,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.DropdownList }
                        .linkpointExpandableState(
                            expanded = sortMenuExpanded,
                            expandedStateLabel = stringResource(R.string.a11y_state_expanded),
                            collapsedStateLabel = stringResource(R.string.a11y_state_collapsed),
                        )
                        .testTag("recent_people_sort_button"),
                )
                ThemedDropdownMenu(
                    expanded = sortMenuExpanded,
                    onDismissRequest = { onSortMenuExpandedChange(false) },
                ) {
                    for (option in RecentPeopleSort.entries) {
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(option.labelRes)) },
                            leadingIcon = if (sortOrder == option) {
                                { Icon(Icons.Filled.Check, contentDescription = null) }
                            } else {
                                null
                            },
                            selected = sortOrder == option,
                            onClick = { onSortOrderChange(option) },
                            modifier = Modifier
                                .testTag("recent_people_sort_option_${option.name.lowercase(Locale.ROOT)}"),
                        )
                    }
                }
            }
            ThemedButton(
                onClick = onRequestClear,
                enabled = canClear,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("recent_people_clear_button"),
            ) {
                Text(stringResource(R.string.social_recent_clear))
            }
        }
    }
}

@Composable
private fun RecentPersonRow(
    person: RecentPerson,
    displayName: String,
    subtitle: String,
    isFriend: Boolean,
    isBlocked: Boolean,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onMessage: () -> Unit,
    onOpenProfile: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val badgeShape = look.chipShape
    val rowBg = if (isSelected) cs.surfaceContainerLow else cs.surface
    val avatarBg = when {
        isBlocked -> cs.subtleContainerTint(ContainerTone.ERROR)
        isSelected || isFriend -> cs.subtleContainerTint(ContainerTone.PRIMARY, alpha = 0.20f)
        else -> cs.surfaceContainerHigh
    }
    val avatarBorder = when {
        isBlocked -> cs.error.copy(alpha = 0.45f)
        isSelected || isFriend -> cs.primary.copy(alpha = 0.45f)
        else -> cs.outlineVariant
    }
    val avatarTextColor = when {
        isBlocked -> cs.error
        isSelected || isFriend -> cs.primary
        else -> cs.onSurfaceVariant
    }

    val statusText = when {
        isBlocked -> stringResource(R.string.social_recent_status_blocked)
        isFriend -> stringResource(R.string.social_recent_status_friend)
        else -> stringResource(R.string.social_recent_status_non_friend)
    }
    val statusBg = when {
        isBlocked -> cs.subtleContainerTint(ContainerTone.ERROR)
        isFriend -> cs.subtleContainerTint(ContainerTone.PRIMARY, alpha = 0.18f)
        else -> cs.surfaceContainerHigh
    }
    val statusBorder = when {
        isBlocked -> cs.error.copy(alpha = 0.4f)
        isFriend -> cs.primary.copy(alpha = 0.4f)
        else -> cs.outlineVariant
    }
    val statusContentColor = when {
        isBlocked -> cs.error
        isFriend -> cs.primary
        else -> cs.onSurfaceVariant
    }

    val density = LocalLinkpointLook.current.densityTokens
    Surface(
        color = rowBg,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 68.dp)
            .audioClickable(role = Role.Button, onClick = onSelect)
            .semantics { selected = isSelected }
            .testTag("recent_person_row_${person.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = density.screenPadding,
                    end = density.rowVerticalPadding / 2,
                    top = density.rowVerticalPadding,
                    bottom = density.rowVerticalPadding,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(badgeShape)
                    .background(avatarBg)
                    .border(BorderStroke(1.dp, avatarBorder), badgeShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = RecentPeopleFilterSortLogic.initialsFor(displayName),
                    style = MaterialTheme.typography.titleSmall,
                    color = avatarTextColor,
                    maxLines = 1,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
                ) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        color = statusBg,
                        shape = badgeShape,
                        border = BorderStroke(1.dp, statusBorder),
                        modifier = Modifier.testTag("recent_person_status_${person.id}"),
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = statusContentColor,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                ThemedIconButton(
                    onClick = onMessage,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("recent_person_im_${person.id}"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Chat,
                        contentDescription = stringResource(R.string.social_contacts_send_im_cd, displayName),
                    )
                }
                ThemedIconButton(
                    onClick = onOpenProfile,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("recent_person_profile_${person.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Person,
                        contentDescription = stringResource(R.string.social_contacts_open_profile_cd, displayName),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecentPersonDetailPanel(
    host: ViewerHost,
    person: RecentPerson,
    rawName: String?,
    contactSetState: ContactSetState,
    isFriend: Boolean,
    isNearby: Boolean,
    isBlocked: Boolean,
    isSavedContact: Boolean,
    isConnected: Boolean,
    nowMs: Long,
    onClose: () -> Unit,
    onOpenProfile: (UUID, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val displayName = ContactSets.resolve(
        state = contactSetState,
        residentId = person.id,
        isBlocked = isBlocked,
    ).displayName(rawName)
    val sourceText = stringResource(RecentPeopleFilterSortLogic.sourceLabelRes(person.source))
    val relativeText = formatRecentRelativeTime(person.lastSeenAtMs, nowMs)
    val leftRegionLabel = stringResource(R.string.social_recent_source_left_region)
    val blockedLabel = stringResource(R.string.social_recent_status_blocked)
    val detailSubtitle = buildList {
        add(sourceText)
        add(relativeText)
        if (!isNearby && person.source != RecentInteractionSource.LEFT_REGION) {
            add(leftRegionLabel)
        }
        if (isBlocked) {
            add(blockedLabel)
        }
    }.joinToString(" · ")

    ThemedToolPanel(
        title = displayName,
        subtitle = detailSubtitle,
        onClose = onClose,
        modifier = modifier
            .fillMaxWidth()
            .testTag("recent_person_detail_sheet"),
    ) {
        ThemedContentColumn(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalSpacing = 10.dp,
        ) {
            var pendingTeleportPrompt by remember(person.id) { mutableStateOf<PendingTeleportPrompt?>(null) }
            pendingTeleportPrompt?.let { prompt ->
                HostTeleportMessageDialog(
                    host = host,
                    prompt = prompt,
                    onConfirm = { msg ->
                        pendingTeleportPrompt = null
                        val _ = runConnectedSessionAction(host.session) {
                            host.session.offerTeleport(prompt.targetId, msg)
                        }
                    },
                    onDismiss = { pendingTeleportPrompt = null },
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val messageLabel = stringResource(R.string.social_people_message)
                ThemedHudChip(
                    label = messageLabel,
                    icon = Icons.AutoMirrored.Filled.Chat,
                    active = true,
                    enabled = person.id != host.session.selfId,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        messageLabel,
                        displayName,
                        "resident",
                    ),
                    onClick = {
                        onClose()
                        host.imTarget.value = person.id to (rawName ?: "")
                    },
                    modifier = Modifier.testTag("recent_detail_im_${person.id}"),
                )
                val profileLabel = stringResource(R.string.social_people_profile)
                ThemedHudChip(
                    label = profileLabel,
                    icon = Icons.Filled.Person,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        profileLabel,
                        displayName,
                        "resident",
                    ),
                    onClick = { onOpenProfile(person.id, rawName ?: "") },
                    modifier = Modifier.testTag("recent_detail_profile_${person.id}"),
                )
                if (!isFriend && person.id != host.session.selfId) {
                    val addFriendLabel = stringResource(R.string.social_profile_extras_add_friend)
                    ThemedHudChip(
                        label = addFriendLabel,
                        icon = Icons.Filled.PersonAdd,
                        enabled = isConnected,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            addFriendLabel,
                            displayName,
                            "resident",
                        ),
                        onClick = {
                            val _ = runConnectedSessionAction(host.session) {
                                host.session.sendFriendRequest(person.id)
                            }
                        },
                        modifier = Modifier.testTag("recent_detail_add_friend_${person.id}"),
                    )
                }
                val offerTpLabel = stringResource(R.string.social_people_offer_teleport)
                ThemedHudChip(
                    label = offerTpLabel,
                    icon = Icons.Filled.Place,
                    enabled = isConnected && person.id != host.session.selfId,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        offerTpLabel,
                        displayName,
                        "resident",
                    ),
                    onClick = {
                        pendingTeleportPrompt = PendingTeleportPrompt(
                            targetId = person.id,
                            recipientName = displayName,
                            mode = TeleportMessageMode.OFFER,
                            isFriend = isFriend,
                        )
                    },
                    modifier = Modifier.testTag("recent_detail_offer_tp_${person.id}"),
                )
                val saveContactLabel = stringResource(
                    if (isSavedContact) R.string.social_people_saved_contact else R.string.social_people_save_contact,
                )
                ThemedHudChip(
                    label = saveContactLabel,
                    icon = Icons.Filled.BookmarkAdd,
                    enabled = !isSavedContact && !rawName.isNullOrBlank(),
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        saveContactLabel,
                        displayName,
                        "resident",
                    ),
                    onClick = {
                        val name = rawName ?: return@ThemedHudChip
                        val now = System.currentTimeMillis()
                        host.saveContact(Contact(person.id.toString(), name, savedAt = now, updatedAt = now))
                    },
                    modifier = Modifier.testTag("recent_detail_save_contact_${person.id}"),
                )
                val blockLabel = stringResource(
                    if (isBlocked) R.string.chat_action_unblock else R.string.chat_action_block,
                )
                ThemedHudChip(
                    label = blockLabel,
                    icon = Icons.Filled.Block,
                    accent = if (isBlocked) cs.primary else cs.error,
                    checked = isBlocked,
                    enabled = isConnected && person.id != host.session.selfId,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        blockLabel,
                        displayName,
                        "resident",
                    ),
                    onClick = {
                        val label = rawName.orEmpty()
                        val _ = runConnectedSessionAction(host.session) {
                            if (isBlocked) {
                                host.session.unmuteEntity(person.id, label)
                            } else {
                                host.session.muteEntity(person.id, label, isObject = false)
                            }
                        }
                    },
                    modifier = Modifier.testTag("recent_detail_block_${person.id}"),
                )
                val reportLabel = stringResource(R.string.report_abuse_title)
                ThemedHudChip(
                    label = reportLabel,
                    icon = Icons.Filled.Flag,
                    accent = cs.error,
                    enabled = person.id != host.session.selfId,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        reportLabel,
                        displayName,
                        "resident",
                    ),
                    onClick = {
                        host.openAbuseReport(
                            ViewerHost.AbuseReportTarget(
                                abuserId = person.id,
                                abuserName = rawName,
                            ),
                        )
                    },
                    modifier = Modifier.testTag("recent_detail_report_abuse_${person.id}"),
                )
            }
        }
    }
}
