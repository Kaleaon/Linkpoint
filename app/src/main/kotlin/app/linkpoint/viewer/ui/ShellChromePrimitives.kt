package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.DEFAULT_FOCUS_HALO_WIDTH
import app.linkpoint.viewer.theme.DEFAULT_FOCUS_RING_WIDTH
import app.linkpoint.viewer.theme.LocalLargeTypeEnabled
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.effectiveFontScale
import app.linkpoint.viewer.theme.linkpointFocusRingIndicator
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
    largeTypeEnabled: Boolean = false,
): Boolean = effectiveFontScale(fontScale, largeTypeEnabled) > SHELL_LARGE_FONT_SCALE_THRESHOLD ||
    windowWidthDp < SHELL_COMPACT_SCROLL_WIDTH_THRESHOLD

internal fun shouldScrollCompactNavBar(
    screenWidthDp: Int,
    fontScale: Float,
    largeTypeEnabled: Boolean = false,
): Boolean = shouldScrollCompactNavBar(
    windowWidthDp = screenWidthDp.dp,
    fontScale = fontScale,
    largeTypeEnabled = largeTypeEnabled,
)

@Composable
internal fun rememberWindowWidthDp(): Dp {
    val density = LocalDensity.current
    val containerWidthPx = LocalWindowInfo.current.containerSize.width
    return with(density) { containerWidthPx.toDp() }
}

@Composable
internal fun rememberShouldScrollCompactNavBar(): Boolean {
    val density = LocalDensity.current
    val largeTypeEnabled = LocalLargeTypeEnabled.current
    val windowWidthDp = rememberWindowWidthDp()
    return shouldScrollCompactNavBar(
        windowWidthDp = windowWidthDp,
        fontScale = density.fontScale,
        largeTypeEnabled = largeTypeEnabled,
    )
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
    largeTypeEnabled: Boolean = false,
): Dp {
    val effectiveScale = effectiveFontScale(fontScale, largeTypeEnabled).coerceAtLeast(1f)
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
    val largeTypeEnabled = LocalLargeTypeEnabled.current
    val windowWidthDp = rememberWindowWidthDp()
    return computeAdaptiveRailWidth(
        baseWidth = baseWidth,
        fontScale = density.fontScale,
        windowWidthDp = windowWidthDp,
        maxWidth = maxWidth,
        maxViewportFraction = maxViewportFraction,
        largeTypeEnabled = largeTypeEnabled,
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
 * Attaches a contrast-verified shape-matched inset focus ring ([DEFAULT_FOCUS_RING_WIDTH]
 * primary stroke + [DEFAULT_FOCUS_HALO_WIDTH] separation halo) to a primary navigation tab
 * that manages its own [interactionSource] (for example Material 3 `NavigationRailItem` and
 * `NavigationBarItem` or clickable Start controls).
 */
internal fun Modifier.shellTabFocusRing(
    interactionSource: InteractionSource,
    shape: Shape,
): Modifier = linkpointFocusRingIndicator(
    interactionSource = interactionSource,
    shape = shape,
    ringWidth = DEFAULT_FOCUS_RING_WIDTH,
    haloWidth = DEFAULT_FOCUS_HALO_WIDTH,
)

/**
 * Shared selectable primary-tab modifier for all Linkpoint layout shells.
 *
 * Wires [Role.Tab] selection semantics, touch [ripple] feedback, and a shape-matched inset
 * focus ring via [shellTabFocusRing] so custom-shaped tabs draw a single crisp focus ring
 * matching [shape] instead of the generic `LocalIndication` fallback.
 */
internal fun Modifier.shellTabSelectable(
    selected: Boolean,
    shape: Shape,
    onClick: () -> Unit,
    role: Role = Role.Tab,
    interactionSource: MutableInteractionSource? = null,
): Modifier = composed {
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    this
        .shellTabFocusRing(
            interactionSource = resolvedInteractionSource,
            shape = shape,
        )
        .selectable(
            selected = selected,
            interactionSource = resolvedInteractionSource,
            indication = ripple(),
            role = role,
            onClick = onClick,
        )
}

/**
 * Shared navigation and chrome state passed from [Main] to all 17 Linkpoint layout-pack shells.
 */
internal data class ShellChromeState(
    val title: String,
    val subtitle: String,
    val balance: String,
    val isWide: Boolean,
    val snack: SnackbarHostState,
    val host: ViewerHost,
    val destinationBadges: Map<NavDestination, Int> = emptyMap(),
    val onOpenBalance: () -> Unit,
    val onOpenMyProfile: () -> Unit,
    val onOpenAppearance: () -> Unit,
    val onLogout: () -> Unit,
    val selectedDestination: NavDestination,
    val onSelectDestination: (NavDestination) -> Unit,
    val dockedDestination: NavDestination? = null,
) {
    fun badgeCount(destination: NavDestination): Int = (destinationBadges[destination] ?: 0).coerceAtLeast(0)
    fun isDestinationActive(destination: NavDestination): Boolean = selectedDestination == destination || dockedDestination == destination
}

/**
 * Pure UI-layer tracker deriving live unread counts for [NavDestination.CHAT] from incoming non-outgoing
 * entries in [ViewerSession.chat] and [ViewerSession.groupChat] that arrive while [NavDestination.CHAT]
 * is not the active destination. Opening [NavDestination.CHAT] clears the unread counter.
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
        selectedDestination: NavDestination,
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

        if (selectedDestination == NavDestination.CHAT) {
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
 * the current unread badge count for [NavDestination.CHAT].
 */
@Composable
internal fun rememberChatUnreadCount(
    session: ViewerSession,
    selectedDestination: NavDestination,
): Int {
    val chat by session.chat.collectAsState()
    val groupChat by session.groupChat.collectAsState()
    val tracker = remember(session) { ChatUnreadBadgeTracker() }
    var unread by remember(session) { mutableIntStateOf(0) }

    LaunchedEffect(session, chat, groupChat, selectedDestination) {
        unread = tracker.update(chat = chat, groupChat = groupChat, selectedDestination = selectedDestination)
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
    destination: NavDestination,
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
            .testTag("nav_tab_badge_${destination.testTagKey}"),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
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
 * Combined non-IME safe-area [WindowInsets] covering system bars (status & navigation),
 * display cutouts (notches, punch-holes, waterfalls), and desktop/freeform window caption bars.
 *
 * Intentionally omits [WindowInsets.ime] so persistent chrome (top bars, navigation rails, and
 * `Scaffold` outer frames) remains anchored while [keyboardSafeScaffoldBody] or explicit
 * `.imePadding()` lifts text inputs above the soft keyboard.
 */
@Composable
internal fun safeAreaChromeInsets(): WindowInsets = WindowInsets.systemBars
    .union(WindowInsets.displayCutout)
    .union(WindowInsets.captionBar)

/**
 * Pads and consumes safe-area chrome insets (system bars, display cutouts, and desktop caption
 * bars) along the specified [sides]. Uses [WindowInsetsSides.Start]/[WindowInsetsSides.End]
 * rather than hardcoded left/right edges so RTL layouts mirror automatically.
 */
internal fun Modifier.safeAreaChromePadding(sides: WindowInsetsSides): Modifier = composed {
    val insets = safeAreaChromeInsets().only(sides)
    this
        .windowInsetsPadding(insets)
        .consumeWindowInsets(insets)
}

/**
 * Pads and consumes all four edges of [safeAreaChromeInsets] (system bars, display cutouts,
 * and desktop caption bars) without IME insets so drawers, overlays, and full-screen dialogs
 * stay clear of cutouts and window title bars while pairing cleanly with `.imePadding()`.
 */
internal fun Modifier.safeAreaChromePadding(): Modifier = composed {
    val insets = safeAreaChromeInsets()
    this
        .windowInsetsPadding(insets)
        .consumeWindowInsets(insets)
}

/**
 * Top-bar safe-area inset modifier covering top and horizontal edges
 * (status bar, desktop caption bar, and top/side display cutouts).
 */
internal fun Modifier.safeTopBarPadding(): Modifier = safeAreaChromePadding(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)

/**
 * Navigation-rail safe-area inset modifier covering start and vertical edges
 * (status bar, desktop caption bar, navigation bar, and start/top/bottom display cutouts).
 */
internal fun Modifier.safeStartRailPadding(): Modifier = safeAreaChromePadding(WindowInsetsSides.Start + WindowInsetsSides.Vertical)

/**
 * Bottom-bar safe-area inset modifier covering bottom and horizontal edges
 * (navigation bar and bottom/side display cutouts).
 */
internal fun Modifier.safeBottomBarPadding(): Modifier = safeAreaChromePadding(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)

/**
 * Reusable vertically scrollable wide-screen navigation rail container that guarantees
 * `.verticalScroll(rememberScrollState())`, `.selectableGroup()`, and optional safe-area
 * start/vertical insets so tabs never clip or intersect cutouts or caption bars.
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
            .then(
                if (applySystemBarPadding) {
                    Modifier.safeStartRailPadding()
                } else {
                    Modifier
                },
            )
            .then(adaptiveWidthModifier)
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
 * with top and horizontal safe-area insets (status bar, desktop caption bar, and display cutouts)
 * across all 17 shells.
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
            .then(if (applyStatusBarsPadding) Modifier.safeTopBarPadding() else Modifier),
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

/**
 * Selectable tab container with background, optional border, content color, and shape-matched
 * focus ring. Uses [Box] instead of non-clickable Material3 [Surface] so pointer events are never
 * intercepted before [shellTabSelectable].
 */
@Composable
internal fun ShellTabSurface(
    selected: Boolean,
    shape: Shape,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentColor: Color = LocalContentColor.current,
    border: BorderStroke? = null,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(color, shape)
            .then(if (border != null) Modifier.border(border, shape) else Modifier)
            .shellTabSelectable(
                selected = selected,
                shape = shape,
                onClick = onClick,
            ),
        contentAlignment = contentAlignment,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            content()
        }
    }
}
