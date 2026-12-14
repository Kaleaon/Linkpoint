package app.linkpoint.viewer.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import kotlinx.coroutines.launch
import java.util.UUID

internal const val SHELL_LARGE_FONT_SCALE_THRESHOLD: Float = 1.3f
internal val SHELL_COMPACT_SCROLL_WIDTH_THRESHOLD: Dp = 360.dp
internal val SHELL_ADAPTIVE_RAIL_MAX_WIDTH: Dp = 148.dp
internal const val SHELL_ADAPTIVE_RAIL_MAX_VIEWPORT_FRACTION: Float = 0.35f

/**
 * Shared responsive scaling policy matching [shouldCollapseHeaderActions] in `Root.kt`.
 * Enables horizontal scrolling on compact bottom bars and segmented sub-view bars when
 * Android font scale exceeds `1.3f` or the viewport width is below `360.dp`.
 */
internal fun shouldScrollCompactNavBar(
    windowWidthDp: Dp,
    fontScale: Float,
): Boolean = fontScale > SHELL_LARGE_FONT_SCALE_THRESHOLD || windowWidthDp < SHELL_COMPACT_SCROLL_WIDTH_THRESHOLD

internal fun shouldScrollCompactNavBar(
    screenWidthDp: Int,
    fontScale: Float,
): Boolean = shouldScrollCompactNavBar(windowWidthDp = screenWidthDp.dp, fontScale = fontScale)

@Composable
internal fun rememberWindowWidthDp(): Dp {
    val density = LocalDensity.current
    val containerWidthPx = LocalWindowInfo.current.containerSize.width
    return with(density) { containerWidthPx.toDp() }
}

@Composable
internal fun rememberShouldScrollCompactNavBar(): Boolean {
    val density = LocalDensity.current
    val windowWidthDp = rememberWindowWidthDp()
    return shouldScrollCompactNavBar(windowWidthDp = windowWidthDp, fontScale = density.fontScale)
}

/**
 * Scales a side navigation rail's [baseWidth] proportionally with [fontScale] (for `fontScale > 1f`),
 * capped at the lesser of [maxWidth] (`148.dp`) and `windowWidthDp * maxViewportFraction` (`35%`),
 * while preserving [baseWidth] at default `1.0f` font scale.
 */
internal fun computeAdaptiveRailWidth(
    baseWidth: Dp,
    fontScale: Float,
    windowWidthDp: Dp,
    maxWidth: Dp = SHELL_ADAPTIVE_RAIL_MAX_WIDTH,
    maxViewportFraction: Float = SHELL_ADAPTIVE_RAIL_MAX_VIEWPORT_FRACTION,
): Dp {
    val effectiveScale = fontScale.coerceAtLeast(1f)
    val scaled = baseWidth * effectiveScale
    val viewportCap = if (windowWidthDp > 0.dp) windowWidthDp * maxViewportFraction else maxWidth
    val cap = minOf(maxWidth, viewportCap).coerceAtLeast(baseWidth)
    return scaled.coerceIn(baseWidth, cap)
}

@Composable
internal fun rememberAdaptiveRailWidth(
    baseWidth: Dp,
    maxWidth: Dp = SHELL_ADAPTIVE_RAIL_MAX_WIDTH,
    maxViewportFraction: Float = SHELL_ADAPTIVE_RAIL_MAX_VIEWPORT_FRACTION,
): Dp {
    val density = LocalDensity.current
    val windowWidthDp = rememberWindowWidthDp()
    return computeAdaptiveRailWidth(
        baseWidth = baseWidth,
        fontScale = density.fontScale,
        windowWidthDp = windowWidthDp,
        maxWidth = maxWidth,
        maxViewportFraction = maxViewportFraction,
    )
}

/**
 * Scope provided to callers of the container-form [AdaptiveCompactNavBar] overload, allowing
 * standard `forEach` item loops while inheriting adaptive scrolling and bring-into-view behavior.
 */
internal interface AdaptiveCompactNavBarScope : RowScope {
    val isScrollable: Boolean

    fun Modifier.adaptiveItemModifier(
        selected: Boolean,
        minScrollItemWidth: Dp = 48.dp,
    ): Modifier
}

@Composable
internal fun AdaptiveCompactNavBar(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.SpaceEvenly,
    scrollHorizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(4.dp),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    forceScroll: Boolean = false,
    content: @Composable AdaptiveCompactNavBarScope.() -> Unit,
) {
    val isScrollable = forceScroll || rememberShouldScrollCompactNavBar()
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (isScrollable) Modifier.horizontalScroll(scrollState) else Modifier)
            .padding(contentPadding)
            .selectableGroup(),
        horizontalArrangement = if (isScrollable) scrollHorizontalArrangement else horizontalArrangement,
        verticalAlignment = verticalAlignment,
    ) {
        val rowScope: RowScope = this
        val navScope = object : AdaptiveCompactNavBarScope, RowScope by rowScope {
            override val isScrollable: Boolean = isScrollable

            override fun Modifier.adaptiveItemModifier(
                selected: Boolean,
                minScrollItemWidth: Dp,
            ): Modifier = composed {
                val bringIntoViewRequester = remember { BringIntoViewRequester() }
                LaunchedEffect(selected, isScrollable) {
                    if (isScrollable && selected) {
                        bringIntoViewRequester.bringIntoView()
                    }
                }
                if (isScrollable) {
                    defaultMinSize(minWidth = minScrollItemWidth, minHeight = 48.dp)
                        .bringIntoViewRequester(bringIntoViewRequester)
                        .onFocusChanged { focusState ->
                            if (focusState.isFocused) {
                                scope.launch { bringIntoViewRequester.bringIntoView() }
                            }
                        }
                } else {
                    with(rowScope) {
                        weight(1f).defaultMinSize(minHeight = 48.dp)
                    }
                }
            }
        }
        navScope.content()
    }
}

/**
 * Shared compact navigation bar primitive across Linkpoint shells.
 *
 * At default font scale (`<= 1.3f`) on standard viewports (`>= 360.dp`), items occupy equal-width
 * `weight(1f)` slots preserving each shell's exact default layout. When [shouldScrollCompactNavBar]
 * triggers (or [forceScroll] is true), the bar switches to a horizontally scrollable [Row] where
 * tabs size to their intrinsic label width (minimum [minScrollItemWidth] x `48.dp`) and
 * automatically bring the selected or keyboard/TalkBack-focused tab into view.
 */
@Composable
internal fun <T> AdaptiveCompactNavBar(
    items: List<T>,
    selectedItem: T?,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.SpaceEvenly,
    scrollHorizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(4.dp),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    minScrollItemWidth: Dp = 48.dp,
    forceScroll: Boolean = false,
    leadingContent: (@Composable RowScope.() -> Unit)? = null,
    itemContent: @Composable RowScope.(item: T, itemModifier: Modifier, isScrollable: Boolean) -> Unit,
) {
    val isScrollable = forceScroll || rememberShouldScrollCompactNavBar()
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (isScrollable) Modifier.horizontalScroll(scrollState) else Modifier)
            .padding(contentPadding)
            .selectableGroup(),
        horizontalArrangement = if (isScrollable) scrollHorizontalArrangement else horizontalArrangement,
        verticalAlignment = verticalAlignment,
    ) {
        leadingContent?.invoke(this)
        items.forEach { item ->
            val isSelected = item == selectedItem
            val bringIntoViewRequester = remember { BringIntoViewRequester() }
            LaunchedEffect(isSelected, isScrollable) {
                if (isScrollable && isSelected) {
                    bringIntoViewRequester.bringIntoView()
                }
            }
            val slotModifier = if (isScrollable) {
                Modifier
                    .defaultMinSize(minWidth = minScrollItemWidth, minHeight = 48.dp)
                    .bringIntoViewRequester(bringIntoViewRequester)
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused) {
                            scope.launch { bringIntoViewRequester.bringIntoView() }
                        }
                    }
            } else {
                Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
            }
            itemContent(item, slotModifier, isScrollable)
        }
    }
}

/**
 * Shared navigation and chrome state passed from [Main] to all 17 Linkpoint layout-pack shells.
 */
internal data class ShellChromeState(
    val title: String,
    val subtitle: String,
    val balance: String,
    val selectedTab: Tab,
    val isWide: Boolean,
    val snack: SnackbarHostState,
    val host: ViewerHost,
    val tabBadges: Map<Tab, Int> = emptyMap(),
    val onSelectTab: (Tab) -> Unit,
    val onOpenBalance: () -> Unit,
    val onOpenMyProfile: () -> Unit,
    val onOpenAppearance: () -> Unit,
    val onLogout: () -> Unit,
    val selectedDestination: NavDestination = NavDestination.fromCompatTab(selectedTab),
    val onSelectDestination: (NavDestination) -> Unit = { onSelectTab(it.toCompatTab()) },
    val dockedDestination: NavDestination? = null,
) {
    fun badgeCount(tab: Tab): Int = (tabBadges[tab] ?: 0).coerceAtLeast(0)
    fun badgeCount(destination: NavDestination): Int = destination.badgeCount(tabBadges).coerceAtLeast(0)
    fun isDestinationActive(destination: NavDestination): Boolean = selectedDestination == destination || dockedDestination == destination
}

/**
 * Pure UI-layer tracker deriving live unread counts for [Tab.CHAT] from incoming non-outgoing
 * entries in [ViewerSession.chat] and [ViewerSession.groupChat] that arrive while [Tab.CHAT]
 * is not the active tab. Opening [Tab.CHAT] clears the unread counter.
 */
internal class ChatUnreadBadgeTracker {
    private var initialized: Boolean = false
    private var seenChatIds: Set<Long> = emptySet()
    private var seenGroupChatKeys: Set<Pair<UUID, Long>> = emptySet()
    var unreadCount: Int = 0
        private set

    fun update(
        chat: List<ChatEntry>,
        groupChat: Map<UUID, List<GroupChatEntry>>,
        selectedTab: Tab,
    ): Int {
        val currentChatIds = chat.mapTo(HashSet(chat.size)) { it.id }
        val currentGroupKeys = HashSet<Pair<UUID, Long>>()
        for ((groupId, entries) in groupChat) {
            for (entry in entries) {
                currentGroupKeys.add(groupId to entry.id)
            }
        }

        if (!initialized) {
            initialized = true
            seenChatIds = currentChatIds
            seenGroupChatKeys = currentGroupKeys
            unreadCount = 0
            return unreadCount
        }

        if (selectedTab == Tab.CHAT) {
            unreadCount = 0
            seenChatIds = currentChatIds
            seenGroupChatKeys = currentGroupKeys
            return unreadCount
        }

        var newlyArrived = 0
        for (entry in chat) {
            if (!entry.outgoing && entry.id !in seenChatIds) {
                newlyArrived++
            }
        }
        for ((groupId, entries) in groupChat) {
            for (entry in entries) {
                if (!entry.outgoing && (groupId to entry.id) !in seenGroupChatKeys) {
                    newlyArrived++
                }
            }
        }

        if (newlyArrived > 0) {
            unreadCount += newlyArrived
        }
        seenChatIds = currentChatIds
        seenGroupChatKeys = currentGroupKeys
        return unreadCount
    }
}

/**
 * Observes [ViewerSession.chat] and [ViewerSession.groupChat] in the UI layer and returns
 * the current unread badge count for [Tab.CHAT].
 */
@Composable
internal fun rememberChatUnreadCount(
    session: ViewerSession,
    selectedTab: Tab,
): Int {
    val chat by session.chat.collectAsState()
    val groupChat by session.groupChat.collectAsState()
    val tracker = remember(session) { ChatUnreadBadgeTracker() }
    var unread by remember(session) { mutableIntStateOf(0) }

    LaunchedEffect(session, chat, groupChat, selectedTab) {
        unread = tracker.update(chat = chat, groupChat = groupChat, selectedTab = selectedTab)
    }

    return unread
}

/**
 * Formats an unread badge count as `"1"`..`"99"` or `"99+"`, returning `null` for `<= 0`.
 */
internal fun formatShellBadgeCount(count: Int): String? = when {
    count <= 0 -> null
    count > 99 -> "99+"
    else -> count.toString()
}

/**
 * Casing transform for localized primary navigation tab labels.
 */
internal enum class ShellTabLabelCasing {
    DEFAULT,
    UPPERCASE,
    LOWERCASE,
}

/**
 * Resolves a [Tab]'s localized label from `strings_shell.xml` via `stringResource(tab.labelRes)`
 * and applies the requested [casing].
 */
@Composable
internal fun localizedTabLabel(
    tab: Tab,
    casing: ShellTabLabelCasing = ShellTabLabelCasing.DEFAULT,
): String {
    val raw = stringResource(tab.labelRes)
    return when (casing) {
        ShellTabLabelCasing.DEFAULT -> raw
        ShellTabLabelCasing.UPPERCASE -> raw.uppercase()
        ShellTabLabelCasing.LOWERCASE -> raw.lowercase()
    }
}

/**
 * Resolves a [NavDestination]'s localized label from `strings_shell.xml` and applies [casing].
 */
@Composable
internal fun localizedTabLabel(
    destination: NavDestination,
    casing: ShellTabLabelCasing = ShellTabLabelCasing.DEFAULT,
    useRailLabel: Boolean = false,
): String {
    val raw = stringResource(if (useRailLabel) destination.railLabelRes else destination.labelRes)
    return when (casing) {
        ShellTabLabelCasing.DEFAULT -> raw
        ShellTabLabelCasing.UPPERCASE -> raw.uppercase()
        ShellTabLabelCasing.LOWERCASE -> raw.lowercase()
    }
}

/**
 * High-contrast unread count pill badge for primary navigation tabs across all 17 shells.
 * Uses [MaterialTheme.colorScheme] tokens exclusively and attaches localized unread count
 * semantics so TalkBack announces unread counts consistently with [NotificationBellButton].
 */
@Composable
internal fun ShellTabBadge(
    count: Int,
    tab: Tab,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    ShellTabBadgeImpl(
        count = count,
        testTagKey = tab.name.lowercase(),
        modifier = modifier,
        active = active,
    )
}

@Composable
internal fun ShellTabBadge(
    count: Int,
    destination: NavDestination,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    ShellTabBadgeImpl(
        count = count,
        testTagKey = destination.testTagKey,
        modifier = modifier,
        active = active,
    )
}

@Composable
private fun ShellTabBadgeImpl(
    count: Int,
    testTagKey: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    val label = formatShellBadgeCount(count) ?: return
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val unreadSemantics = pluralStringResource(R.plurals.shell_tab_unread_count, count, count)
    val containerColor = if (active) cs.primary else cs.primaryContainer
    val contentColor = if (active) cs.onPrimary else cs.onPrimaryContainer

    Surface(
        shape = look.badgeShape,
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier
            .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
            .clearAndSetSemantics { contentDescription = unreadSemantics }
            .testTag("nav_tab_badge_$testTagKey"),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 9.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

/**
 * Renders a primary navigation tab icon with an optional top-end [ShellTabBadge] overlay.
 */
@Composable
internal fun ShellBadgedTabIcon(
    tab: Tab,
    badgeCount: Int,
    tint: Color,
    modifier: Modifier = Modifier,
    iconSize: Dp = 20.dp,
    active: Boolean = false,
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = tab.icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
        if (badgeCount > 0) {
            ShellTabBadge(
                count = badgeCount,
                tab = tab,
                active = active,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 8.dp, y = (-5).dp),
            )
        }
    }
}

@Composable
internal fun ShellBadgedTabIcon(
    destination: NavDestination,
    badgeCount: Int,
    tint: Color,
    modifier: Modifier = Modifier,
    iconSize: Dp = 20.dp,
    active: Boolean = false,
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = destination.icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
        if (badgeCount > 0) {
            ShellTabBadge(
                count = badgeCount,
                destination = destination,
                active = active,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 8.dp, y = (-5).dp),
            )
        }
    }
}

/**
 * Reusable vertically scrollable wide-screen navigation rail container that guarantees
 * `.verticalScroll(rememberScrollState())`, `.selectableGroup()`, and optional system-bar
 * insets so lower tabs never clip in compact landscape viewports.
 */
@Composable
internal fun ScrollableShellRail(
    modifier: Modifier = Modifier,
    baseWidth: Dp? = null,
    applySystemBarPadding: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    val adaptiveWidthModifier = if (baseWidth != null) {
        Modifier.width(rememberAdaptiveRailWidth(baseWidth))
    } else {
        Modifier
    }
    Column(
        modifier = modifier
            .then(adaptiveWidthModifier)
            .then(
                if (applySystemBarPadding) {
                    Modifier.statusBarsPadding().navigationBarsPadding()
                } else {
                    Modifier
                },
            )
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .selectableGroup(),
        verticalArrangement = verticalArrangement,
        horizontalAlignment = horizontalAlignment,
        content = content,
    )
}

/**
 * Shared top-bar frame that anchors [ErrorRecoveryBanner] inside the `Scaffold` `topBar` slot
 * with status-bar padding across all 17 shells.
 */
@Composable
internal fun ShellTopBarFrame(
    host: ViewerHost,
    modifier: Modifier = Modifier,
    applyStatusBarsPadding: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (applyStatusBarsPadding) Modifier.statusBarsPadding() else Modifier),
    ) {
        ErrorRecoveryBanner(host)
        content()
    }
}

/**
 * Shared region title text composable that attaches `Modifier.semantics { heading() }`
 * for consistent TalkBack heading navigation across all 17 shells.
 */
@Composable
internal fun ShellTitleHeading(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleMedium,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    Text(
        text = text,
        style = style,
        color = color,
        fontWeight = fontWeight,
        letterSpacing = letterSpacing,
        maxLines = maxLines,
        overflow = overflow,
        modifier = modifier.semantics { heading() },
    )
}
