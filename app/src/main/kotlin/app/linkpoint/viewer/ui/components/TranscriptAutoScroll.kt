package app.linkpoint.viewer.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Lightweight descriptor of a single item in a live chat transcript.
 *
 * Tracking arrivals by stable [id] rather than list size ensures capped feeds
 * (such as `WorldChatMiniFeed` at its 12-line cap) accurately detect incoming messages
 * and outgoing overrides even when `items.size` stays constant.
 */
data class TranscriptScrollItem(
    val id: Any,
    val isOutgoing: Boolean = false,
)

/**
 * Pure boundary predicate determining whether a `LazyColumn` viewport is attached to the bottom.
 *
 * Call from inside `derivedStateOf` so scroll-offset reads never trigger full transcript
 * recompositions on every scroll frame.
 */
internal fun computeIsAtBottom(
    totalItemsCount: Int,
    lastVisibleItemIndex: Int?,
    lastVisibleItemEndOffset: Int?,
    viewportEndOffset: Int,
    canScrollForward: Boolean,
    bottomTolerancePx: Int = 4,
): Boolean {
    if (totalItemsCount <= 0 || lastVisibleItemIndex == null || lastVisibleItemEndOffset == null) {
        return true
    }
    if (!canScrollForward) return true
    return lastVisibleItemIndex >= totalItemsCount - 1 &&
        lastVisibleItemEndOffset <= viewportEndOffset + bottomTolerancePx
}

internal fun computeIsAtBottom(
    layoutInfo: LazyListLayoutInfo,
    canScrollForward: Boolean,
    bottomTolerancePx: Int = 4,
): Boolean {
    val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()
    return computeIsAtBottom(
        totalItemsCount = layoutInfo.totalItemsCount,
        lastVisibleItemIndex = lastVisible?.index,
        lastVisibleItemEndOffset = lastVisible?.let { it.offset + it.size },
        viewportEndOffset = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding,
        canScrollForward = canScrollForward,
        bottomTolerancePx = bottomTolerancePx,
    )
}

/**
 * Reusable scroll-attachment and unread-counter state holder for live chat transcripts.
 *
 * Pure-Kotlin transitions allow deterministic JVM unit testing without an Android runtime,
 * while Compose-backed state fields keep recompositions scoped only to readers of
 * [isAtBottom], [unreadBelowCount], or [showJumpPill].
 */
@Stable
class TranscriptAutoScrollState(
    initialAtBottom: Boolean = true,
) {
    var isAtBottom: Boolean by mutableStateOf(initialAtBottom)
        private set

    var unreadBelowCount: Int by mutableIntStateOf(0)
        private set

    val showJumpPill: Boolean
        get() = !isAtBottom

    internal var lastSeenNewestId: Any? = null
        private set

    internal var lastHandledItemCount: Int = 0
        private set

    internal var isProgrammaticScrollInProgress: Boolean = false

    private var knownItemIds: Set<Any> = emptySet()

    /**
     * Updates bottom-attachment state from the list viewport.
     * Reaching the bottom automatically clears [unreadBelowCount].
     */
    fun onAtBottomChanged(atBottom: Boolean) {
        isAtBottom = atBottom
        if (atBottom) {
            unreadBelowCount = 0
        }
    }

    /**
     * Processes an updated transcript snapshot and returns `true` when the list should
     * scroll to the newest item.
     *
     * Rules:
     * - Empty list resets tracking and keeps bottom-attachment pinned.
     * - Initial non-empty snapshot scrolls to bottom when [isAtBottom] is true.
     * - Subsequent arrivals scroll to bottom when [isAtBottom] is true OR when any newly
     *   arrived item is outgoing (sent or queued by the local user).
     * - Otherwise the viewport stays anchored and [unreadBelowCount] increments by the
     *   number of newly arrived items after [lastSeenNewestId].
     */
    fun onItemsUpdated(items: List<TranscriptScrollItem>): Boolean {
        if (items.isEmpty()) {
            lastSeenNewestId = null
            lastHandledItemCount = 0
            knownItemIds = emptySet()
            unreadBelowCount = 0
            isAtBottom = true
            return false
        }

        val newest = items.last()
        val previousNewestId = lastSeenNewestId
        val previousKnownIds = knownItemIds

        lastSeenNewestId = newest.id
        lastHandledItemCount = items.size
        knownItemIds = items.mapTo(HashSet(items.size)) { it.id }

        if (previousNewestId == null) {
            unreadBelowCount = 0
            return isAtBottom
        }

        val lastIndex = items.indexOfLast { it.id == previousNewestId }
        val newlyAppended = if (lastIndex >= 0) {
            items.subList(lastIndex + 1, items.size)
        } else {
            // The previous newest ID was evicted (e.g. >12 messages arrived in a 12-line capped feed).
            items
        }
        val hasMidListOutgoing = items.any { it.isOutgoing && it.id !in previousKnownIds }

        if (newlyAppended.isEmpty()) {
            if (hasMidListOutgoing) {
                isAtBottom = true
                unreadBelowCount = 0
                return true
            }
            return false
        }

        val hasNewOutgoing = hasMidListOutgoing || newlyAppended.any { it.isOutgoing }
        return if (isAtBottom || hasNewOutgoing) {
            isAtBottom = true
            unreadBelowCount = 0
            true
        } else {
            unreadBelowCount += newlyAppended.size
            false
        }
    }

    /**
     * Gates IME (soft keyboard) open/close auto-scroll so keyboard toggles only scroll
     * when the user is already attached to the bottom.
     */
    fun shouldScrollOnImeToggle(): Boolean = isAtBottom

    /**
     * Re-pins to the bottom and clears [unreadBelowCount] when the user taps the jump pill.
     */
    fun onJumpToBottom() {
        isAtBottom = true
        unreadBelowCount = 0
    }
}

/**
 * Controller returned by [rememberTranscriptAutoScrollState] bundling the state holder
 * with a ready-to-wire [jumpToBottom] action.
 */
@Stable
class TranscriptAutoScrollController internal constructor(
    val state: TranscriptAutoScrollState,
    val jumpToBottom: () -> Unit,
) {
    val isAtBottom: Boolean
        get() = state.isAtBottom

    val unreadBelowCount: Int
        get() = state.unreadBelowCount

    val showJumpPill: Boolean
        get() = state.showJumpPill
}

/**
 * Remembers and wires a [TranscriptAutoScrollController] to [listState].
 *
 * Isolates all [LazyListState.layoutInfo] and [LazyListState.canScrollForward] reads inside
 * `derivedStateOf` and `snapshotFlow` so scrolling never triggers full transcript recompositions.
 */
@Composable
fun rememberTranscriptAutoScrollState(
    listState: LazyListState,
    items: List<TranscriptScrollItem>,
    imeOpen: Boolean = false,
    animateScroll: Boolean = true,
    conversationKey: Any? = null,
    paused: Boolean = false,
    initialAtBottom: Boolean = true,
): TranscriptAutoScrollController {
    val autoScrollState = remember(listState, conversationKey) {
        TranscriptAutoScrollState(initialAtBottom = initialAtBottom)
    }
    val reducedMotion = rememberReducedMotionEnabled()
    val coroutineScope = rememberCoroutineScope()
    val useAnimation = animateScroll && !reducedMotion

    val derivedIsAtBottom by remember(listState) {
        derivedStateOf {
            computeIsAtBottom(
                layoutInfo = listState.layoutInfo,
                canScrollForward = listState.canScrollForward,
            )
        }
    }

    val currentItems by rememberUpdatedState(items)
    val currentImeOpen by rememberUpdatedState(imeOpen)
    val currentPaused by rememberUpdatedState(paused)
    var lastHandledImeOpen by remember(listState, conversationKey) { mutableStateOf(imeOpen) }
    var wasPaused by remember(listState, conversationKey) { mutableStateOf(paused) }
    var wasAtBottomBeforePause by remember(listState, conversationKey) { mutableStateOf(true) }

    LaunchedEffect(autoScrollState, paused) {
        if (paused && !wasPaused) {
            wasAtBottomBeforePause = autoScrollState.isAtBottom
        } else if (!paused && wasPaused) {
            if (wasAtBottomBeforePause) {
                autoScrollState.onAtBottomChanged(true)
            }
        }
        wasPaused = paused
    }

    LaunchedEffect(listState, autoScrollState) {
        snapshotFlow {
            Triple(
                derivedIsAtBottom,
                listState.isScrollInProgress,
                listState.layoutInfo.totalItemsCount,
            )
        }
            .distinctUntilChanged()
            .collect { (atBottom, scrollInProgress, layoutItemCount) ->
                if (currentPaused) return@collect
                when {
                    atBottom -> autoScrollState.onAtBottomChanged(true)

                    scrollInProgress -> autoScrollState.onAtBottomChanged(false)

                    !autoScrollState.isProgrammaticScrollInProgress &&
                        layoutItemCount == autoScrollState.lastHandledItemCount &&
                        currentItems.lastOrNull()?.id == autoScrollState.lastSeenNewestId &&
                        currentImeOpen == lastHandledImeOpen -> {
                        autoScrollState.onAtBottomChanged(false)
                    }
                }
            }
    }

    val newestItemId = items.lastOrNull()?.id
    LaunchedEffect(autoScrollState, newestItemId, items.size) {
        val shouldScroll = autoScrollState.onItemsUpdated(items)
        if (!currentPaused && shouldScroll && items.isNotEmpty()) {
            val targetIndex = items.lastIndex
            autoScrollState.isProgrammaticScrollInProgress = true
            try {
                if (useAnimation) {
                    listState.animateScrollToItem(targetIndex)
                } else {
                    listState.scrollToItem(targetIndex)
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                autoScrollState.isProgrammaticScrollInProgress = false
            }
        }
    }

    LaunchedEffect(autoScrollState, imeOpen) {
        if (imeOpen != lastHandledImeOpen) {
            val shouldScroll = autoScrollState.shouldScrollOnImeToggle()
            lastHandledImeOpen = imeOpen
            if (!currentPaused && shouldScroll && items.isNotEmpty()) {
                val targetIndex = items.lastIndex
                autoScrollState.isProgrammaticScrollInProgress = true
                try {
                    if (useAnimation) {
                        listState.animateScrollToItem(targetIndex)
                    } else {
                        listState.scrollToItem(targetIndex)
                    }
                } catch (e: CancellationException) {
                    throw e
                } finally {
                    autoScrollState.isProgrammaticScrollInProgress = false
                }
            }
        }
    }

    val jumpToBottom = remember(listState, autoScrollState, items.size, useAnimation) {
        {
            autoScrollState.onJumpToBottom()
            if (items.isNotEmpty()) {
                val targetIndex = items.lastIndex
                val _ = coroutineScope.launch {
                    autoScrollState.isProgrammaticScrollInProgress = true
                    try {
                        if (useAnimation) {
                            listState.animateScrollToItem(targetIndex)
                        } else {
                            listState.scrollToItem(targetIndex)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } finally {
                        autoScrollState.isProgrammaticScrollInProgress = false
                    }
                }
            }
        }
    }

    return remember(autoScrollState, jumpToBottom) {
        TranscriptAutoScrollController(
            state = autoScrollState,
            jumpToBottom = jumpToBottom,
        )
    }
}

/**
 * Floating jump-to-bottom pill overlaid at `Alignment.BottomEnd` inside a transcript `Box`.
 *
 * Uses [ThemedButton] and (in [compact] mode) [LinkpointBadge] so it respects all 17 `NavChrome`
 * layout packs and WCAG 2.2 AA contrast, enforces a `>= 48.dp` touch target, assigns
 * `Role.Button` with a localized `contentDescription`, and announces unread arrivals politely
 * via [linkpointPoliteStatus] without interrupting ongoing message reading.
 */
@Composable
fun TranscriptJumpToBottomPill(
    visible: Boolean,
    unreadBelowCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    testTag: String = "transcript_jump_to_bottom_pill",
) {
    val reducedMotion = rememberReducedMotionEnabled()

    val pillContentDescription = if (unreadBelowCount > 0) {
        pluralStringResource(
            R.plurals.chat_jump_to_bottom_unread_cd,
            unreadBelowCount,
            unreadBelowCount,
        )
    } else {
        stringResource(R.string.chat_jump_to_bottom_cd)
    }

    if (visible && unreadBelowCount > 0) {
        Box(
            modifier = Modifier
                .size(1.dp)
                .linkpointPoliteStatus(pillContentDescription),
        )
    }

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (reducedMotion) EnterTransition.None else fadeIn() + slideInVertically { it / 2 },
        exit = if (reducedMotion) ExitTransition.None else fadeOut() + slideOutVertically { it / 2 },
    ) {
        val horizontalPadding = when {
            unreadBelowCount <= 0 -> 12.dp
            compact -> 12.dp
            else -> 16.dp
        }
        ThemedButton(
            onClick = onClick,
            variant = ThemedButtonVariant.PRIMARY,
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 10.dp),
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = pillContentDescription
                }
                .testTag(testTag),
        ) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            if (unreadBelowCount > 0) {
                Spacer(Modifier.width(6.dp))
                if (compact) {
                    LinkpointBadge(
                        count = unreadBelowCount,
                        contentDescription = pillContentDescription,
                        tag = "${testTag}_badge",
                    )
                } else {
                    Text(
                        text = pluralStringResource(
                            R.plurals.chat_jump_to_bottom_new_messages,
                            unreadBelowCount,
                            unreadBelowCount,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
