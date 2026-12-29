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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTargetModifierNode
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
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
import app.linkpoint.core.model.ChatUnreadState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.layout.LpLayoutModel
import app.linkpoint.viewer.layout.LpPackGeometry
import app.linkpoint.viewer.theme.DEFAULT_FOCUS_HALO_WIDTH
import app.linkpoint.viewer.theme.DEFAULT_FOCUS_RING_WIDTH
import app.linkpoint.viewer.theme.LayoutPack
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LocalLargeTypeEnabled
import app.linkpoint.viewer.theme.LocalLinkpointColorScheme
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.LocalLinkpointShapes
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.ResolvedLook
import app.linkpoint.viewer.theme.ShadowPolicy
import app.linkpoint.viewer.theme.effectiveFontScale
import app.linkpoint.viewer.theme.linkpointFocusRingIndicator
import app.linkpoint.viewer.ui.components.audioSelectable
import app.linkpoint.viewer.ui.components.chromeSurfaceUsesShaderBackdrop
import app.linkpoint.viewer.ui.components.resolveChromeSurfaceContainerColor
import app.linkpoint.viewer.ui.components.themedChromeSurfaceDecoration
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal const val SHELL_LARGE_FONT_SCALE_THRESHOLD: Float = 1.3f
internal val SHELL_COMPACT_SCROLL_WIDTH_THRESHOLD: Dp = 360.dp
internal val SHELL_ADAPTIVE_RAIL_MAX_WIDTH: Dp = 148.dp
internal const val SHELL_ADAPTIVE_RAIL_MAX_VIEWPORT_FRACTION: Float = 0.35f
internal val SHELL_PACK_RAIL_MIN_WIDTH: Dp = 68.dp
internal val SHELL_PACK_RAIL_MAX_BASE_WIDTH: Dp = 120.dp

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
 * Maps a layout pack's declared [LpPackGeometry.dockRailWidthDp] into the wide navigation rail
 * band while preserving exact standards contracts (such as LCARS `76.dp`) verbatim and keeping
 * desktop side-dock budgets (`260dp-328dp`) within `[SHELL_PACK_RAIL_MIN_WIDTH, SHELL_PACK_RAIL_MAX_BASE_WIDTH]`.
 */
internal fun resolvePackRailBaseWidth(packGeometry: LpPackGeometry): Dp {
    val declared = packGeometry.dockRailWidthDp
    if (declared <= SHELL_ADAPTIVE_RAIL_MAX_WIDTH.value.toInt()) {
        return declared.dp.coerceIn(SHELL_PACK_RAIL_MIN_WIDTH, SHELL_ADAPTIVE_RAIL_MAX_WIDTH)
    }
    return (declared / 3f).roundToInt().dp.coerceIn(
        SHELL_PACK_RAIL_MIN_WIDTH,
        SHELL_PACK_RAIL_MAX_BASE_WIDTH,
    )
}

/**
 * Resolves the adaptive wide navigation rail width for [packGeometry], honoring both the pack's
 * geometry contract and font-scale / viewport caps via [rememberAdaptiveRailWidth].
 */
@Composable
internal fun rememberPackRailWidth(
    packGeometry: LpPackGeometry,
    maxWidth: Dp = SHELL_ADAPTIVE_RAIL_MAX_WIDTH,
    maxViewportFraction: Float = SHELL_ADAPTIVE_RAIL_MAX_VIEWPORT_FRACTION,
): Dp = rememberAdaptiveRailWidth(
    baseWidth = resolvePackRailBaseWidth(packGeometry),
    maxWidth = maxWidth,
    maxViewportFraction = maxViewportFraction,
)

/**
 * Resolves shell chrome elevation from [shadowPolicy] and [cardElevation].
 * Flat (`ShadowPolicy.NONE`) and beveled (`ShadowPolicy.BEVEL`) packs suppress drop shadows (`0.dp`),
 * while elevated packs apply their resolved [cardElevation].
 */
internal fun resolveShellChromeElevation(
    shadowPolicy: ShadowPolicy,
    cardElevation: Dp,
): Dp = when (shadowPolicy) {
    ShadowPolicy.NONE -> 0.dp
    ShadowPolicy.BEVEL -> 0.dp
    ShadowPolicy.ELEVATED -> cardElevation
}

/**
 * Resolves a structural chrome divider/rule stroke width from [borderWidth], falling back to
 * [fallback] when a pack declares `0.dp` panel borders.
 */
internal fun resolveShellRuleWidth(
    borderWidth: Dp,
    fallback: Dp = 1.dp,
): Dp = if (borderWidth > 0.dp) borderWidth else fallback

/**
 * Scope provided to callers of the container-form [AdaptiveCompactNavBar] overload, allowing
 * standard `forEach` item loops while inheriting adaptive scrolling and bring-into-view behavior.
 */
internal interface AdaptiveCompactNavBarScope : RowScope {
    val isScrollable: Boolean

    @Composable
    fun Modifier.adaptiveItemModifier(
        selected: Boolean,
        minScrollItemWidth: Dp = 48.dp,
    ): Modifier
}

@Composable
internal fun AdaptiveCompactNavBar(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(
        horizontal = (LocalLinkpointLayout.current.spacingUnit * 0.5f).coerceIn(4.dp, 8.dp),
        vertical = (LocalLinkpointLayout.current.spacingUnit * 0.35f).coerceIn(2.dp, 6.dp),
    ),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.SpaceEvenly,
    scrollHorizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(
        (LocalLinkpointLook.current.listSpacing * 0.5f).coerceIn(2.dp, 8.dp),
    ),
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

            @Composable
            override fun Modifier.adaptiveItemModifier(
                selected: Boolean,
                minScrollItemWidth: Dp,
            ): Modifier {
                val bringIntoViewRequester = remember { BringIntoViewRequester() }
                LaunchedEffect(selected, isScrollable) {
                    if (isScrollable && selected) {
                        bringIntoViewRequester.bringIntoView()
                    }
                }
                return if (isScrollable) {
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
    contentPadding: PaddingValues = PaddingValues(
        horizontal = (LocalLinkpointLayout.current.spacingUnit * 0.5f).coerceIn(4.dp, 8.dp),
        vertical = (LocalLinkpointLayout.current.spacingUnit * 0.35f).coerceIn(2.dp, 6.dp),
    ),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.SpaceEvenly,
    scrollHorizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(
        (LocalLinkpointLook.current.listSpacing * 0.5f).coerceIn(2.dp, 8.dp),
    ),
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
 * Attaches a Compose `dragAndDropTarget` to the persistent wide-rail [NavDestination.CHAT]
 * selector (which maps to `SplitCockpitPane.CHAT` in split-cockpit mode) so dragging an
 * inventory landmark or transferable item onto the Chat tab highlights it, switches the docked
 * pane to Chat, and hands off the dropped payload to `ChatScreen`.
 */
internal fun Modifier.shellChatDropTarget(
    state: ShellChromeState,
    destination: NavDestination,
    shape: Shape? = null,
): Modifier {
    if (!state.isWide || destination != NavDestination.CHAT) return this
    return this then ShellChatDropTargetElement(
        state = state,
        shape = shape,
    )
}

private data class ShellChatDropTargetElement(
    val state: ShellChromeState,
    val shape: Shape?,
) : ModifierNodeElement<ShellChatDropTargetNode>() {

    override fun create(): ShellChatDropTargetNode = ShellChatDropTargetNode(
        state = state,
        shape = shape,
    )

    override fun update(node: ShellChatDropTargetNode) {
        node.update(
            state = state,
            shape = shape,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "shellChatDropTarget"
        properties["state"] = state
        properties["shape"] = shape
    }
}

private class ShellChatDropTargetNode(
    private var state: ShellChromeState,
    private var shape: Shape?,
) : DelegatingNode(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    private var isHovering: Boolean = false

    init {
        val _ = delegate(
            DragAndDropTargetModifierNode(
                shouldStartDragAndDrop = InventoryDragPayload::hasInventoryMimeType,
                target = object : DragAndDropTarget {
                    override fun onEntered(event: DragAndDropEvent) {
                        setHovering(true)
                        state.onSelectDestination(NavDestination.CHAT)
                    }

                    override fun onExited(event: DragAndDropEvent) {
                        setHovering(false)
                    }

                    override fun onEnded(event: DragAndDropEvent) {
                        setHovering(false)
                    }

                    override fun onDrop(event: DragAndDropEvent): Boolean {
                        setHovering(false)
                        val payload = InventoryDragPayload.fromDragEvent(event) ?: return false
                        state.onSelectDestination(NavDestination.CHAT)
                        state.host.pendingChatDropPayload.value = payload
                        return true
                    }
                },
            ),
        )
    }

    fun update(
        state: ShellChromeState,
        shape: Shape?,
    ) {
        val shapeChanged = this.shape != shape
        this.state = state
        this.shape = shape
        if (shapeChanged && isHovering && isAttached) {
            invalidateDraw()
        }
    }

    override fun onDetach() {
        isHovering = false
    }

    private fun setHovering(hovering: Boolean) {
        if (isHovering != hovering) {
            isHovering = hovering
            if (isAttached) {
                invalidateDraw()
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!isHovering) return
        val strokeWidthPx = 2.dp.toPx()
        if (size.width <= strokeWidthPx || size.height <= strokeWidthPx) return
        val primaryColor = currentValueOf(LocalLinkpointColorScheme).primary
        val resolvedShape = shape ?: currentValueOf(LocalLinkpointShapes).medium
        val halfStroke = strokeWidthPx / 2f
        inset(halfStroke) {
            val outline = resolvedShape.createOutline(size, layoutDirection, this)
            drawOutline(
                outline = outline,
                color = primaryColor,
                style = Stroke(width = strokeWidthPx),
            )
        }
    }
}

/**
 * Shared selectable primary-tab modifier for all Linkpoint layout shells.
 *
 * Wires [Role.Tab] selection semantics, touch [ripple] feedback, and a shape-matched inset
 * focus ring via [shellTabFocusRing] so custom-shaped tabs draw a single crisp focus ring
 * matching [shape] instead of the generic `LocalIndication` fallback.
 */
@Composable
internal fun Modifier.shellTabSelectable(
    selected: Boolean,
    shape: Shape,
    onClick: () -> Unit,
    role: Role = Role.Tab,
    interactionSource: MutableInteractionSource? = null,
): Modifier {
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    return this
        .shellTabFocusRing(
            interactionSource = resolvedInteractionSource,
            shape = shape,
        )
        .audioSelectable(
            selected = selected,
            interactionSource = resolvedInteractionSource,
            indication = ripple(),
            role = role,
            sound = null,
            onClick = onClick,
        )
}

/**
 * Shared navigation and chrome state passed from [Main] to all 21 Linkpoint layout-pack shells.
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
    val layout: LayoutPack = LayoutPacks.DEFAULT,
    val look: ResolvedLook = LookResolver.default(),
    val packGeometry: LpPackGeometry = LpLayoutModel.geometryFor(layout.key),
) {
    fun badgeCount(destination: NavDestination): Int = (destinationBadges[destination] ?: 0).coerceAtLeast(0)
    fun isDestinationActive(destination: NavDestination): Boolean = selectedDestination == destination || dockedDestination == destination
}

/**
 * Derives top-level shell navigation badges directly from incremental [ChatUnreadState]
 * and pending social counts without rescanning retained chat transcripts.
 */
internal fun resolveShellDestinationBadges(
    chatUnread: ChatUnreadState,
    unreadNotices: Int,
    pendingOffersCount: Int,
): Map<NavDestination, Int> = mapOf(
    NavDestination.CHAT to chatUnread.totalCount.coerceAtLeast(0),
    NavDestination.FRIENDS to (unreadNotices.coerceAtLeast(0) + pendingOffersCount.coerceAtLeast(0)),
)

/**
 * Observes incremental session unread/social counters ([ViewerSession.chatUnreadState],
 * [ViewerSession.unreadNoticeCount], and [ViewerSession.offers]) to derive top-level shell
 * destination badge counts without subscribing to or rescanning full chat transcripts.
 */
@Composable
internal fun rememberShellDestinationBadges(session: ViewerSession): Map<NavDestination, Int> {
    val chatUnread by session.chatUnreadState.collectAsState()
    val unreadNotices by session.unreadNoticeCount.collectAsState()
    val pendingOffers by session.offers.collectAsState()
    return remember(chatUnread.totalCount, unreadNotices, pendingOffers.size) {
        resolveShellDestinationBadges(
            chatUnread = chatUnread,
            unreadNotices = unreadNotices,
            pendingOffersCount = pendingOffers.size,
        )
    }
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
@Composable
internal fun Modifier.safeAreaChromePadding(sides: WindowInsetsSides): Modifier {
    val insets = safeAreaChromeInsets().only(sides)
    return this
        .windowInsetsPadding(insets)
        .consumeWindowInsets(insets)
}

/**
 * Pads and consumes all four edges of [safeAreaChromeInsets] (system bars, display cutouts,
 * and desktop caption bars) without IME insets so drawers, overlays, and full-screen dialogs
 * stay clear of cutouts and window title bars while pairing cleanly with `.imePadding()`.
 */
@Composable
internal fun Modifier.safeAreaChromePadding(): Modifier {
    val insets = safeAreaChromeInsets()
    return this
        .windowInsetsPadding(insets)
        .consumeWindowInsets(insets)
}

/**
 * Top-bar safe-area inset modifier covering top and horizontal edges
 * (status bar, desktop caption bar, and top/side display cutouts).
 */
@Composable
internal fun Modifier.safeTopBarPadding(): Modifier = safeAreaChromePadding(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)

/**
 * Navigation-rail safe-area inset modifier covering start and vertical edges
 * (status bar, desktop caption bar, navigation bar, and start/top/bottom display cutouts).
 */
@Composable
internal fun Modifier.safeStartRailPadding(): Modifier = safeAreaChromePadding(WindowInsetsSides.Start + WindowInsetsSides.Vertical)

/**
 * Bottom-bar safe-area inset modifier covering bottom and horizontal edges
 * (navigation bar and bottom/side display cutouts).
 */
@Composable
internal fun Modifier.safeBottomBarPadding(): Modifier = safeAreaChromePadding(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)

@Composable
private fun DecoratedChromeSurface(
    color: Color,
    contentColor: Color,
    shape: Shape,
    border: BorderStroke?,
    tonalElevation: Dp,
    shadowElevation: Dp,
    applySurfaceTreatment: Boolean,
    glassAlpha: Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val pack = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val usesShaderBackdrop = applySurfaceTreatment && chromeSurfaceUsesShaderBackdrop(pack)
    val effectiveColor = if (applySurfaceTreatment) {
        resolveChromeSurfaceContainerColor(pack = pack, fallbackContainerColor = color)
    } else {
        color
    }
    val effectiveTonalElevation = if (usesShaderBackdrop) 0.dp else tonalElevation
    val effectiveShadowElevation = if (usesShaderBackdrop) 0.dp else shadowElevation
    val decoratedModifier = modifier.then(
        if (applySurfaceTreatment) {
            Modifier
                .clip(shape)
                .themedChromeSurfaceDecoration(
                    pack = pack,
                    accentColor = cs.primary,
                    colorScheme = cs,
                    glassAlpha = glassAlpha,
                )
        } else {
            Modifier
        },
    )
    Surface(
        color = effectiveColor,
        contentColor = contentColor,
        shape = shape,
        border = border,
        tonalElevation = effectiveTonalElevation,
        shadowElevation = effectiveShadowElevation,
        modifier = decoratedModifier,
        content = content,
    )
}

/**
 * Shared edge-to-edge bottom-bar container for Linkpoint layout shells.
 *
 * Draws the outer chrome background, shape, border, and elevation continuously behind the system
 * navigation bar, then applies [safeBottomBarPadding] BEFORE enforcing `heightIn(min = minHeight)`
 * on the inner content column so gesture insets never shrink the interactive bar area.
 */
@Composable
internal fun ShellBottomBarContainer(
    minHeight: Dp,
    color: Color,
    modifier: Modifier = Modifier,
    containerModifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    border: BorderStroke? = null,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = 0.dp,
    applySystemBarPadding: Boolean = true,
    applySurfaceTreatment: Boolean = false,
    glassAlpha: Float = 0.82f,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    DecoratedChromeSurface(
        color = color,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
        border = border,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
        applySurfaceTreatment = applySurfaceTreatment,
        glassAlpha = glassAlpha,
        modifier = Modifier
            .fillMaxWidth()
            .then(containerModifier),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (applySystemBarPadding) Modifier.safeBottomBarPadding() else Modifier)
                .heightIn(min = minHeight)
                .then(modifier),
            verticalArrangement = verticalArrangement,
            horizontalAlignment = horizontalAlignment,
            content = content,
        )
    }
}

/**
 * Shared wide-screen navigation rail container that wraps [ScrollableShellRail] in a [Surface]
 * decorated via [themedChromeSurfaceDecoration] while keeping [safeStartRailPadding] inside the
 * scrollable rail content so the rail surface extends continuously behind system bars and cutouts.
 */
@Composable
internal fun DecoratedScrollableShellRail(
    color: Color,
    modifier: Modifier = Modifier,
    railModifier: Modifier = Modifier,
    baseWidth: Dp? = null,
    packGeometry: LpPackGeometry? = null,
    shape: Shape = RectangleShape,
    border: BorderStroke? = null,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = 0.dp,
    applySystemBarPadding: Boolean = true,
    applySurfaceTreatment: Boolean = true,
    glassAlpha: Float = 0.82f,
    contentPadding: PaddingValues = PaddingValues(
        vertical = (LocalLinkpointLayout.current.spacingUnit * 0.5f).coerceIn(0.dp, 8.dp),
    ),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(
        (LocalLinkpointLook.current.listSpacing * 0.5f).coerceIn(0.dp, 8.dp),
    ),
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    DecoratedChromeSurface(
        color = color,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
        border = border,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
        applySurfaceTreatment = applySurfaceTreatment,
        glassAlpha = glassAlpha,
        modifier = modifier.fillMaxHeight(),
    ) {
        ScrollableShellRail(
            modifier = railModifier.fillMaxHeight(),
            baseWidth = baseWidth,
            packGeometry = packGeometry,
            applySystemBarPadding = applySystemBarPadding,
            contentPadding = contentPadding,
            verticalArrangement = verticalArrangement,
            horizontalAlignment = horizontalAlignment,
            content = content,
        )
    }
}

/**
 * Reusable vertically scrollable wide-screen navigation rail container that guarantees
 * `.verticalScroll(rememberScrollState())`, `.selectableGroup()`, and optional safe-area
 * start/vertical insets so tabs never clip or intersect cutouts or caption bars.
 */
@Composable
internal fun ScrollableShellRail(
    modifier: Modifier = Modifier,
    baseWidth: Dp? = null,
    packGeometry: LpPackGeometry? = null,
    applySystemBarPadding: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(
        vertical = (LocalLinkpointLayout.current.spacingUnit * 0.5f).coerceIn(0.dp, 8.dp),
    ),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(
        (LocalLinkpointLook.current.listSpacing * 0.5f).coerceIn(0.dp, 8.dp),
    ),
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    val resolvedBaseWidth = packGeometry?.let(::resolvePackRailBaseWidth) ?: baseWidth
    val adaptiveWidthModifier = if (resolvedBaseWidth != null) {
        Modifier.width(rememberAdaptiveRailWidth(resolvedBaseWidth))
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
    containerModifier: Modifier = Modifier,
    applyStatusBarsPadding: Boolean = true,
    applySurfaceTreatment: Boolean = false,
    containerColor: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    shape: Shape = RectangleShape,
    border: BorderStroke? = null,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = 0.dp,
    glassAlpha: Float = 0.82f,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!applySurfaceTreatment) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .then(if (applyStatusBarsPadding) Modifier.safeTopBarPadding() else Modifier),
        ) {
            ErrorRecoveryBanner(host)
            content()
        }
        return
    }
    val cs = MaterialTheme.colorScheme
    val fallbackColor = if (containerColor != Color.Unspecified) containerColor else cs.surfaceContainer
    val resolvedContentColor = if (contentColor != Color.Unspecified) contentColor else cs.onSurface
    DecoratedChromeSurface(
        color = fallbackColor,
        contentColor = resolvedContentColor,
        shape = shape,
        border = border,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
        applySurfaceTreatment = true,
        glassAlpha = glassAlpha,
        modifier = Modifier
            .fillMaxWidth()
            .then(containerModifier),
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
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = LocalLinkpointLook.current.navIndicatorShape,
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
