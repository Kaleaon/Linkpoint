package app.linkpoint.viewer.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.viewer.ChatConversationKey
import app.linkpoint.viewer.ChatNavigationStateStore
import app.linkpoint.viewer.R
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.searchHighlightColors
import app.linkpoint.viewer.theme.subtleContainerTint
import java.util.UUID

enum class TranscriptSearchField {
    SENDER,
    BODY,
}

data class SearchableTranscriptItem(
    val messageIndex: Int,
    val messageId: Any,
    val senderHeader: String,
    val displayBody: String,
)

data class TranscriptSearchMatch(
    val messageIndex: Int,
    val messageId: Any,
    val field: TranscriptSearchField,
    val occurrenceIndex: Int,
    val start: Int,
    val end: Int,
)

/**
 * Finds all non-overlapping case-insensitive substring match ranges for [query] in [text].
 * Uses literal substring search (no regex syntax).
 */
internal fun findCaseInsensitiveRanges(
    text: String,
    query: String,
): List<IntRange> {
    val needle = query.trim()
    if (needle.isEmpty() || text.isEmpty() || needle.length > text.length) return emptyList()
    val ranges = ArrayList<IntRange>()
    var startIndex = 0
    while (startIndex <= text.length - needle.length) {
        val found = text.indexOf(needle, startIndex = startIndex, ignoreCase = true)
        if (found < 0) break
        ranges.add(found until (found + needle.length))
        startIndex = found + needle.length
    }
    return ranges
}

/**
 * Computes ordered in-memory search matches across sender headers and rendered message bodies.
 */
internal fun computeTranscriptSearchMatches(
    items: List<SearchableTranscriptItem>,
    query: String,
): List<TranscriptSearchMatch> {
    val needle = query.trim()
    if (needle.isEmpty() || items.isEmpty()) return emptyList()
    val matches = ArrayList<TranscriptSearchMatch>()
    for (item in items) {
        findCaseInsensitiveRanges(item.senderHeader, needle).forEachIndexed { occurrence, range ->
            matches.add(
                TranscriptSearchMatch(
                    messageIndex = item.messageIndex,
                    messageId = item.messageId,
                    field = TranscriptSearchField.SENDER,
                    occurrenceIndex = occurrence,
                    start = range.first,
                    end = range.last + 1,
                ),
            )
        }
        findCaseInsensitiveRanges(item.displayBody, needle).forEachIndexed { occurrence, range ->
            matches.add(
                TranscriptSearchMatch(
                    messageIndex = item.messageIndex,
                    messageId = item.messageId,
                    field = TranscriptSearchField.BODY,
                    occurrenceIndex = occurrence,
                    start = range.first,
                    end = range.last + 1,
                ),
            )
        }
    }
    return matches
}

/**
 * Formats the inline match position counter (1-based), e.g. `"2 / 5"` or `"0 / 0"`.
 */
internal fun formatSearchMatchCounter(
    activeIndex: Int,
    totalMatches: Int,
): String {
    if (totalMatches <= 0 || activeIndex !in 0 until totalMatches) return "0 / 0"
    return "${activeIndex + 1} / $totalMatches"
}

/**
 * Pure-Kotlin state holder for in-thread transcript search.
 */
@Stable
class TranscriptSearchState(
    initialOpen: Boolean = false,
    initialQuery: String = "",
    initialActiveMatchIndex: Int = -1,
    private val onStateChanged: ((isOpen: Boolean, query: String, activeMatchIndex: Int) -> Unit)? = null,
) {
    var isOpen: Boolean by mutableStateOf(initialOpen)
        private set

    var query: String by mutableStateOf(if (initialOpen) initialQuery else "")
        private set

    var activeMatchIndex: Int by mutableIntStateOf(
        if (initialOpen && initialQuery.isNotBlank()) initialActiveMatchIndex.coerceAtLeast(-1) else -1,
    )
        private set

    var navigationRevision: Int by mutableIntStateOf(0)
        private set

    private var lastSyncedQuery: String = if (initialOpen && initialQuery.isNotBlank() && initialActiveMatchIndex >= 0) {
        initialQuery.trim()
    } else {
        ""
    }

    private fun notifyStateChanged() {
        onStateChanged?.invoke(isOpen, query, activeMatchIndex)
    }

    fun open() {
        if (!isOpen) {
            isOpen = true
            notifyStateChanged()
        }
    }

    fun close() {
        val changed = isOpen || query.isNotEmpty() || activeMatchIndex != -1
        isOpen = false
        query = ""
        activeMatchIndex = -1
        lastSyncedQuery = ""
        if (changed) {
            notifyStateChanged()
        }
    }

    fun toggle() {
        if (isOpen) close() else open()
    }

    fun updateQuery(newQuery: String) {
        val prevQuery = query
        val prevIndex = activeMatchIndex
        query = newQuery
        if (newQuery.isBlank()) {
            activeMatchIndex = -1
            lastSyncedQuery = ""
        }
        if (query != prevQuery || activeMatchIndex != prevIndex) {
            notifyStateChanged()
        }
    }

    /**
     * Synchronizes [activeMatchIndex] with the latest computed [matches].
     * When the trimmed query changes, jumps to the newest match (`matches.lastIndex`).
     */
    fun syncMatches(matches: List<TranscriptSearchMatch>) {
        val prevIndex = activeMatchIndex
        val trimmed = query.trim()
        if (!isOpen || trimmed.isEmpty() || matches.isEmpty()) {
            activeMatchIndex = -1
            lastSyncedQuery = trimmed
            if (activeMatchIndex != prevIndex) {
                notifyStateChanged()
            }
            return
        }
        if (trimmed != lastSyncedQuery || activeMatchIndex !in matches.indices) {
            activeMatchIndex = matches.lastIndex
            lastSyncedQuery = trimmed
            navigationRevision++
            if (activeMatchIndex != prevIndex) {
                notifyStateChanged()
            }
        }
    }

    /**
     * Moves to the previous (older) match, wrapping from the first match to the last.
     */
    fun previousMatch(totalMatches: Int) {
        val prevIndex = activeMatchIndex
        if (totalMatches <= 0) {
            activeMatchIndex = -1
            if (activeMatchIndex != prevIndex) {
                notifyStateChanged()
            }
            return
        }
        activeMatchIndex = if (activeMatchIndex <= 0) {
            totalMatches - 1
        } else {
            activeMatchIndex - 1
        }
        navigationRevision++
        notifyStateChanged()
    }

    /**
     * Moves to the next (newer) match, wrapping from the last match to the first.
     */
    fun nextMatch(totalMatches: Int) {
        val prevIndex = activeMatchIndex
        if (totalMatches <= 0) {
            activeMatchIndex = -1
            if (activeMatchIndex != prevIndex) {
                notifyStateChanged()
            }
            return
        }
        activeMatchIndex = if (activeMatchIndex < 0 || activeMatchIndex >= totalMatches - 1) {
            0
        } else {
            activeMatchIndex + 1
        }
        navigationRevision++
        notifyStateChanged()
    }
}

@Composable
fun rememberTranscriptSearchState(conversationKey: Any?): TranscriptSearchState = remember(conversationKey) {
    TranscriptSearchState()
}

@Composable
fun rememberPersistedTranscriptSearchState(
    store: ChatNavigationStateStore,
    conversationKey: ChatConversationKey,
): TranscriptSearchState {
    val resetEpoch by store.resetEpoch.collectAsState()
    return remember(store, conversationKey, resetEpoch) {
        val persisted = store.transcriptSearchFor(conversationKey)
        TranscriptSearchState(
            initialOpen = persisted.isOpen,
            initialQuery = persisted.query,
            initialActiveMatchIndex = persisted.activeMatchIndex,
            onStateChanged = { isOpen, query, activeMatchIndex ->
                store.setTranscriptSearch(
                    key = conversationKey,
                    isOpen = isOpen,
                    query = query,
                    activeMatchIndex = activeMatchIndex,
                    expectedResetEpoch = resetEpoch,
                )
            },
        )
    }
}

/**
 * Hardware keyboard shortcut modifier: `Ctrl+F` opens inline search; `Escape` closes it when open.
 */
fun Modifier.transcriptSearchKeyShortcuts(
    isOpen: Boolean,
    onOpen: () -> Unit,
    onClose: () -> Unit,
): Modifier = onPreviewKeyEvent { keyEvent ->
    if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    when {
        keyEvent.isCtrlPressed && keyEvent.key == Key.F -> {
            onOpen()
            true
        }

        isOpen && keyEvent.key == Key.Escape -> {
            onClose()
            true
        }

        else -> false
    }
}

/**
 * Header Search toggle button matching the 48 dp touch target and active tinted circle design.
 */
@Composable
fun TranscriptSearchHeaderButton(
    isOpen: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val stateLabel = stringResource(
        if (isOpen) {
            R.string.a11y_state_expanded
        } else {
            R.string.a11y_state_collapsed
        },
    )
    ThemedIconButton(
        onClick = onClick,
        stateDescription = stateLabel,
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .then(
                if (isOpen) {
                    Modifier
                        .clip(CircleShape)
                        .background(cs.subtleContainerTint(ContainerTone.PRIMARY))
                } else {
                    Modifier
                },
            )
            .testTag(testTag),
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = stringResource(
                if (isOpen) {
                    R.string.chat_inline_search_close_cd
                } else {
                    R.string.chat_inline_search_open_cd
                },
            ),
            tint = if (isOpen) cs.primary else cs.onSurfaceVariant,
        )
    }
}

/**
 * Builds an [AnnotatedString] with soft and active inline search highlights for plain text
 * such as sender headers or read-only message bodies.
 */
@Composable
fun buildSearchHighlightedText(
    text: String,
    searchQuery: String,
    activeOccurrenceIndex: Int?,
): AnnotatedString {
    val cs = MaterialTheme.colorScheme
    val searchHighlight = remember(
        cs.secondary,
        cs.onSecondary,
        cs.secondaryContainer,
        cs.onSecondaryContainer,
        cs.surface,
        cs.surfaceContainerLow,
        cs.surfaceContainer,
        cs.surfaceContainerHigh,
        cs.onSurface,
        cs.onSurfaceVariant,
    ) {
        cs.searchHighlightColors()
    }
    return remember(text, searchQuery, activeOccurrenceIndex, searchHighlight) {
        val ranges = findCaseInsensitiveRanges(text, searchQuery)
        if (ranges.isEmpty()) {
            AnnotatedString(text)
        } else {
            buildAnnotatedString {
                append(text)
                ranges.forEachIndexed { idx, range ->
                    val style = if (idx == activeOccurrenceIndex) {
                        SpanStyle(
                            background = searchHighlight.activeBackground,
                            color = searchHighlight.activeForeground,
                            fontWeight = FontWeight.SemiBold,
                        )
                    } else {
                        SpanStyle(
                            background = searchHighlight.inactiveBackground,
                            color = searchHighlight.inactiveForeground,
                        )
                    }
                    addStyle(style = style, start = range.first, end = range.last + 1)
                }
            }
        }
    }
}

private val INLINE_TRANSCRIPT_SEARCH_STACK_BREAKPOINT = 380.dp
private const val INLINE_TRANSCRIPT_SEARCH_STACK_FONT_SCALE = 1.3f

internal fun shouldStackInlineTranscriptSearchControls(
    maxWidth: Dp,
    fontScale: Float,
): Boolean = maxWidth < INLINE_TRANSCRIPT_SEARCH_STACK_BREAKPOINT ||
    fontScale >= INLINE_TRANSCRIPT_SEARCH_STACK_FONT_SCALE

/**
 * Collapsible inline transcript search bar rendered above a live chat transcript.
 */
@Composable
fun InlineTranscriptSearchBar(
    visible: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    activeMatchIndex: Int,
    totalMatches: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    worldInput: WorldInputController,
    testTagPrefix: String,
    modifier: Modifier = Modifier,
    showSearchOlderLogs: Boolean = false,
    onSearchOlderLogs: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val focusRequester = remember { FocusRequester() }
    val counterText = remember(activeMatchIndex, totalMatches) {
        formatSearchMatchCounter(activeMatchIndex, totalMatches)
    }
    val hasQuery = query.trim().isNotEmpty()
    val hasMatches = totalMatches > 0
    val statusAnnouncement = when {
        !visible || !hasQuery -> ""

        !hasMatches -> stringResource(R.string.chat_inline_search_no_matches_announcement)

        else -> pluralStringResource(
            R.plurals.chat_inline_search_match_announcement,
            totalMatches,
            activeMatchIndex + 1,
            totalMatches,
        )
    }

    LaunchedEffect(visible) {
        if (visible) {
            try {
                focusRequester.requestFocus()
            } catch (_: Exception) {
                // Focus target may not be attached yet in headless tests.
            }
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier,
    ) {
        val currentQuery = rememberUpdatedState(query)
        val currentOnQueryChange = rememberUpdatedState(onQueryChange)
        val currentHasQuery = rememberUpdatedState(hasQuery)
        val currentHasMatches = rememberUpdatedState(hasMatches)
        val currentOnPrevious = rememberUpdatedState(onPrevious)
        val currentWorldInput = rememberUpdatedState(worldInput)
        val currentTestTagPrefix = rememberUpdatedState(testTagPrefix)

        // Keep the input in movableContentOf so switching between single-row and stacked
        // layouts preserves BasicTextField identity, FocusRequester, and soft keyboard focus.
        val searchInputField = remember {
            movableContentOf<Modifier> { inputModifier ->
                val inputCs = MaterialTheme.colorScheme
                val inputShape = MaterialTheme.shapes.small
                val placeholderText = stringResource(R.string.chat_inline_search_placeholder)
                val queryValue = currentQuery.value
                Row(
                    modifier = inputModifier
                        .heightIn(min = 48.dp)
                        .clip(inputShape)
                        .background(inputCs.surfaceContainerHigh)
                        .border(
                            width = 1.dp,
                            color = if (currentHasQuery.value) inputCs.secondary else inputCs.outlineVariant,
                            shape = inputShape,
                        )
                        .padding(start = 12.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (queryValue.isEmpty()) {
                            Text(
                                text = placeholderText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = inputCs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = queryValue,
                            onValueChange = { currentOnQueryChange.value(it) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = inputCs.onSurface),
                            cursorBrush = SolidColor(inputCs.secondary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    if (currentHasMatches.value) currentOnPrevious.value()
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .linkpointFieldLabel(placeholderText)
                                .focusRequester(focusRequester)
                                .worldTextInputFocus(currentWorldInput.value)
                                .testTag("${currentTestTagPrefix.value}_search_input"),
                        )
                    }
                    if (queryValue.isNotEmpty()) {
                        ThemedIconButton(
                            onClick = { currentOnQueryChange.value("") },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("${currentTestTagPrefix.value}_search_clear"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Cancel,
                                contentDescription = stringResource(R.string.chat_inline_search_clear_cd),
                                tint = inputCs.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }

        Surface(
            color = cs.surfaceContainerLow,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${testTagPrefix}_search_bar"),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (statusAnnouncement.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .size(1.dp)
                            .linkpointPoliteStatus(statusAnnouncement)
                            .testTag("${testTagPrefix}_search_status_announcement"),
                    )
                }
                val bottomPadding = if (showSearchOlderLogs && onSearchOlderLogs != null) 2.dp else 6.dp
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val useStackedLayout = shouldStackInlineTranscriptSearchControls(
                        maxWidth = maxWidth,
                        fontScale = LocalDensity.current.fontScale,
                    )
                    if (useStackedLayout) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp, bottom = bottomPadding),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            searchInputField(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp),
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = counterText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 6.dp)
                                        .testTag("${testTagPrefix}_search_counter"),
                                )
                                InlineTranscriptSearchNavigationButtons(
                                    hasMatches = hasMatches,
                                    onPrevious = onPrevious,
                                    onNext = onNext,
                                    onClose = onClose,
                                    testTagPrefix = testTagPrefix,
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = bottomPadding),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            searchInputField(Modifier.weight(1f))

                            Text(
                                text = counterText,
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(horizontal = 6.dp)
                                    .testTag("${testTagPrefix}_search_counter"),
                            )

                            InlineTranscriptSearchNavigationButtons(
                                hasMatches = hasMatches,
                                onPrevious = onPrevious,
                                onNext = onNext,
                                onClose = onClose,
                                testTagPrefix = testTagPrefix,
                            )
                        }
                    }
                }

                if (showSearchOlderLogs && onSearchOlderLogs != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedButton(
                            onClick = onSearchOlderLogs,
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("${testTagPrefix}_search_older_logs"),
                        ) {
                            Text(
                                text = stringResource(R.string.chat_inline_search_older_logs),
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.primary,
                            )
                        }
                    }
                }

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }
}

@Composable
private fun InlineTranscriptSearchNavigationButtons(
    hasMatches: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    testTagPrefix: String,
) {
    val cs = MaterialTheme.colorScheme
    ThemedIconButton(
        onClick = onPrevious,
        enabled = hasMatches,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .testTag("${testTagPrefix}_search_prev"),
    ) {
        Icon(
            imageVector = Icons.Filled.KeyboardArrowUp,
            contentDescription = stringResource(R.string.chat_inline_search_prev_cd),
        )
    }

    ThemedIconButton(
        onClick = onNext,
        enabled = hasMatches,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .testTag("${testTagPrefix}_search_next"),
    ) {
        Icon(
            imageVector = Icons.Filled.KeyboardArrowDown,
            contentDescription = stringResource(R.string.chat_inline_search_next_cd),
        )
    }

    ThemedIconButton(
        onClick = onClose,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .testTag("${testTagPrefix}_search_close"),
    ) {
        Icon(
            imageVector = Icons.Filled.Close,
            contentDescription = stringResource(R.string.chat_inline_search_close_cd),
            tint = cs.onSurfaceVariant,
        )
    }
}

/**
 * Pure-Kotlin filter predicate for 1:1 IM threads in the Messages inbox.
 */
internal fun matchesImInboxQuery(
    query: String,
    displayName: String,
    peerName: String,
    preview: String,
): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    return displayName.contains(needle, ignoreCase = true) ||
        peerName.contains(needle, ignoreCase = true) ||
        preview.contains(needle, ignoreCase = true)
}

/**
 * Pure-Kotlin filter predicate for Conference sessions in the Messages inbox.
 */
internal fun matchesConferenceInboxQuery(
    query: String,
    conference: ConferenceSession,
    knownNames: Map<UUID, String>,
    latestPreview: String?,
): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    if (conference.title.contains(needle, ignoreCase = true)) return true
    if (latestPreview != null && latestPreview.contains(needle, ignoreCase = true)) return true
    return conference.participantIds.any { pid ->
        knownNames[pid]?.contains(needle, ignoreCase = true) == true
    }
}

/**
 * Pure-Kotlin filter predicate for pending Conference invitations in the Messages inbox.
 */
internal fun matchesConferenceInviteInboxQuery(
    query: String,
    invite: PendingOffer.ConferenceInvitation,
): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    return invite.fromName.contains(needle, ignoreCase = true) ||
        invite.sessionName.contains(needle, ignoreCase = true) ||
        invite.text.contains(needle, ignoreCase = true)
}

@Composable
internal fun ImInboxFilterBar(
    query: String,
    onQueryChange: (String) -> Unit,
    worldInput: WorldInputController,
    modifier: Modifier = Modifier,
) {
    val filterLabel = stringResource(R.string.chat_im_inbox_filter_placeholder)
    ThemedTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = { Text(filterLabel) },
        accessibilityLabel = filterLabel,
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                ThemedIconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("im_inbox_search_clear"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Clear,
                        contentDescription = stringResource(R.string.chat_im_inbox_filter_clear_cd),
                    )
                }
            }
        } else {
            null
        },
        singleLine = true,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .worldTextInputFocus(worldInput)
            .testTag("im_inbox_search_input"),
    )
}

@Composable
internal fun ImInboxEmptyFilterState(
    query: String,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalLinkpointLook.current.densityTokens
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = density.screenPadding, vertical = density.sectionSpacing)
            .testTag("im_inbox_empty_filter_state"),
        verticalArrangement = Arrangement.spacedBy(density.listSpacing, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.chat_im_inbox_filter_empty, query.trim()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        ThemedButton(
            onClick = onReset,
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("im_inbox_filter_reset_button"),
        ) {
            Text(stringResource(R.string.chat_im_inbox_filter_reset))
        }
    }
}
