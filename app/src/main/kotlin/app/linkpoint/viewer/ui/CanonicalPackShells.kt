package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.ui.components.bevel3DFrame
import app.linkpoint.viewer.ui.components.sheetTopShapeFor

/**
 * International Typographic Style shell: persistent left rail, strict 0dp corners,
 * hairline 1dp rules, and grotesque typography.
 */
@Composable
internal fun SwissGridShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val navShape = state.look.navIndicatorShape
    val spacingUnit = state.layout.spacingUnit
    val listSpacing = state.look.listSpacing
    val packGeometry = state.packGeometry
    val panelGap = packGeometry.panelGapDp.dp
    val dockBarHeight = packGeometry.dockBarHeightDp.dp
    val chromeBorder = state.look.panelBorder
    val chromeRuleWidth = resolveShellRuleWidth(state.layout.borderWidth)
    val chromeElevation = resolveShellChromeElevation(state.look.shadowPolicy, state.look.cardElevation)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_swiss_root"),
    ) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = resolvePackRailBaseWidth(packGeometry),
                modifier = Modifier
                    .fillMaxHeight()
                    .background(cs.surfaceContainerLow)
                    .shadow(chromeElevation, RectangleShape)
                    .testTag("shell_swiss_rail"),
                contentPadding = PaddingValues(vertical = (spacingUnit * 0.25f).coerceIn(0.dp, 6.dp)),
                verticalArrangement = Arrangement.spacedBy((panelGap * 0.25f).coerceIn(0.dp, 4.dp)),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(cs.primary),
                )
                Spacer(Modifier.height((spacingUnit * 0.75f).coerceIn(6.dp, 12.dp)))
                NavDestination.ALL_ITEMS.forEach { dest ->
                    val active = state.isDestinationActive(dest)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .clip(navShape)
                            .background(if (active) cs.surfaceContainerHigh else cs.surfaceContainerLow)
                            .shellTabSelectable(
                                selected = active,
                                shape = navShape,
                                onClick = { state.onSelectDestination(dest) },
                            )
                            .shellChatDropTarget(state, dest, navShape)
                            .padding(vertical = 8.dp, horizontal = 4.dp)
                            .testTag("nav_tab_${dest.testTagKey}"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ShellBadgedTabIcon(
                            destination = dest,
                            badgeCount = state.badgeCount(dest),
                            tint = if (active) cs.primary else cs.onSurfaceVariant,
                            iconSize = 20.dp,
                            active = active,
                        )
                        Text(
                            text = localizedTabLabel(dest, useRailLabel = true),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            color = if (active) cs.primary else cs.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            softWrap = true,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    HorizontalDivider(thickness = chromeRuleWidth, color = cs.outlineVariant.copy(alpha = 0.55f))
                }
            }
            VerticalDivider(thickness = chromeRuleWidth, color = cs.outlineVariant)
        }
        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    modifier = Modifier.background(cs.surface),
                ) {
                    ShellHeaderRow(
                        state = state,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        titleStyle = MaterialTheme.typography.titleLarge,
                        titleColor = cs.onSurface,
                        titleFontWeight = FontWeight.SemiBold,
                    )
                    HorizontalDivider(thickness = chromeRuleWidth, color = cs.outlineVariant)
                }
            },
            bottomBar = {
                ShellBottomBarContainer(
                    minHeight = dockBarHeight,
                    color = cs.surfaceContainerLow,
                    border = chromeBorder,
                    modifier = Modifier.testTag("shell_swiss_bar"),
                ) {
                    HorizontalDivider(thickness = chromeRuleWidth, color = cs.outlineVariant)
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        contentPadding = PaddingValues(horizontal = (spacingUnit * 0.125f).coerceIn(0.dp, 4.dp)),
                        horizontalArrangement = Arrangement.Start,
                        scrollHorizontalArrangement = Arrangement.spacedBy((listSpacing * 0.25f).coerceIn(0.dp, 4.dp)),
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        Column(
                            modifier = itemModifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                                .clip(navShape)
                                .background(if (active) cs.surfaceContainerHigh else cs.surfaceContainerLow)
                                .shellTabSelectable(
                                    selected = active,
                                    shape = navShape,
                                    onClick = { state.onSelectDestination(dest) },
                                )
                                .semantics { selected = active }
                                .testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .background(if (active) cs.primary else Color.Transparent),
                            )
                            Column(
                                modifier = Modifier.padding(
                                    vertical = 5.dp,
                                    horizontal = if (isScrollable) 10.dp else 2.dp,
                                ),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                ShellBadgedTabIcon(
                                    destination = dest,
                                    badgeCount = state.badgeCount(dest),
                                    tint = if (active) cs.primary else cs.onSurfaceVariant,
                                    iconSize = 18.dp,
                                    active = active,
                                )
                                Text(
                                    text = localizedTabLabel(dest),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                    color = if (active) cs.primary else cs.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = !isScrollable,
                                    overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            },
            content = content,
        )
    }
}

/**
 * Raw web brutalism shell: 0dp sharp corners, 1dp hard-bordered boxes,
 * exposed structure, and monospace display headers.
 */
@Composable
internal fun BrutalistShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val navShape = state.look.navIndicatorShape
    val spacingUnit = state.layout.spacingUnit
    val listSpacing = state.look.listSpacing
    val packGeometry = state.packGeometry
    val panelGap = packGeometry.panelGapDp.dp
    val dockBarHeight = packGeometry.dockBarHeightDp.dp
    val chromeBorder = state.look.panelBorder
    val chromeRuleWidth = resolveShellRuleWidth(state.layout.borderWidth)
    val chromeElevation = resolveShellChromeElevation(state.look.shadowPolicy, state.look.cardElevation)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_brutalist_root"),
    ) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = resolvePackRailBaseWidth(packGeometry),
                modifier = Modifier
                    .fillMaxHeight()
                    .background(cs.surface)
                    .shadow(chromeElevation, RectangleShape)
                    .testTag("shell_brutalist_rail"),
                contentPadding = PaddingValues(vertical = (spacingUnit * 0.25f).coerceIn(0.dp, 4.dp)),
                verticalArrangement = Arrangement.spacedBy((panelGap * 0.5f).coerceIn(0.dp, 4.dp)),
            ) {
                NavDestination.ALL_ITEMS.forEach { dest ->
                    val active = state.isDestinationActive(dest)
                    ShellTabSurface(
                        selected = active,
                        shape = navShape,
                        color = if (active) cs.primary else cs.surface,
                        contentColor = if (active) cs.onPrimary else cs.onSurface,
                        border = chromeBorder ?: BorderStroke(chromeRuleWidth, cs.outline),
                        onClick = { state.onSelectDestination(dest) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .shellChatDropTarget(state, dest, navShape)
                            .testTag("nav_tab_${dest.testTagKey}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = state.badgeCount(dest),
                                tint = if (active) cs.onPrimary else cs.onSurface,
                                iconSize = 18.dp,
                                active = active,
                            )
                            Text(
                                text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE, useRailLabel = true),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                softWrap = true,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            VerticalDivider(thickness = chromeRuleWidth, color = cs.outline)
        }

        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    modifier = Modifier.background(cs.surface),
                ) {
                    ShellHeaderRow(
                        state = state,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        titleText = state.title.uppercase(),
                        subtitleText = state.subtitle.uppercase(),
                        titleStyle = MaterialTheme.typography.titleMedium,
                        titleColor = cs.onSurface,
                        titleFontWeight = FontWeight.Bold,
                    )
                    HorizontalDivider(thickness = chromeRuleWidth, color = cs.outline)
                }
            },
            bottomBar = {
                ShellBottomBarContainer(
                    minHeight = dockBarHeight,
                    color = cs.surface,
                    border = chromeBorder ?: BorderStroke(chromeRuleWidth, cs.outline),
                    modifier = Modifier.testTag("shell_brutalist_bar"),
                ) {
                    AdaptiveCompactNavBar(
                        contentPadding = PaddingValues(horizontal = (spacingUnit * 0.25f).coerceIn(0.dp, 4.dp)),
                        horizontalArrangement = Arrangement.Start,
                        scrollHorizontalArrangement = Arrangement.spacedBy((listSpacing * 0.25f).coerceIn(0.dp, 4.dp)),
                    ) {
                        val scrollableBar = isScrollable
                        NavDestination.COMPACT_ITEMS.forEach { dest ->
                            val active = state.selectedDestination.compactSelection() == dest
                            val itemModifier = Modifier.adaptiveItemModifier(selected = active)
                            ShellTabSurface(
                                selected = active,
                                shape = navShape,
                                color = if (active) cs.primary else cs.surface,
                                contentColor = if (active) cs.onPrimary else cs.onSurface,
                                border = BorderStroke(chromeRuleWidth, cs.outline),
                                onClick = { state.onSelectDestination(dest) },
                                modifier = itemModifier
                                    .defaultMinSize(minHeight = 52.dp)
                                    .semantics { selected = active }
                                    .testTag("nav_tab_${dest.testTagKey}"),
                            ) {
                                Column(
                                    modifier = Modifier.padding(
                                        vertical = 6.dp,
                                        horizontal = if (scrollableBar) 10.dp else 2.dp,
                                    ),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    ShellBadgedTabIcon(
                                        destination = dest,
                                        badgeCount = state.badgeCount(dest),
                                        tint = if (active) cs.onPrimary else cs.onSurface,
                                        iconSize = 18.dp,
                                        active = active,
                                    )
                                    Text(
                                        text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = !scrollableBar,
                                        overflow = if (scrollableBar) TextOverflow.Clip else TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            content = content,
        )
    }
}

/**
 * Tactile Skeuomorph shell: deep rounded corners, filled segmented bottom bar,
 * and soft physical surface hierarchy.
 */
@Composable
internal fun SkeuomorphShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val pack = state.layout
    val navShape = state.look.navIndicatorShape
    val spacingUnit = state.layout.spacingUnit
    val listSpacing = state.look.listSpacing
    val packGeometry = state.packGeometry
    val panelGap = packGeometry.panelGapDp.dp
    val dockBarHeight = packGeometry.dockBarHeightDp.dp
    val chromeBorder = state.look.panelBorder
    val chromeRuleWidth = resolveShellRuleWidth(state.layout.borderWidth)
    val chromeElevation = resolveShellChromeElevation(state.look.shadowPolicy, state.look.cardElevation)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_skeuomorph_root"),
    ) {
        if (state.isWide) {
            DecoratedScrollableShellRail(
                color = cs.surfaceContainerHigh,
                baseWidth = resolvePackRailBaseWidth(packGeometry),
                shape = state.look.panelShape,
                border = chromeBorder ?: BorderStroke(chromeRuleWidth, cs.outlineVariant),
                tonalElevation = chromeElevation,
                shadowElevation = chromeElevation,
                applySystemBarPadding = true,
                applySurfaceTreatment = true,
                modifier = Modifier.testTag("shell_skeuomorph_rail"),
                contentPadding = PaddingValues((spacingUnit * 0.6f).coerceIn(6.dp, 10.dp)),
                verticalArrangement = Arrangement.spacedBy((panelGap * 0.75f).coerceIn(4.dp, 8.dp)),
            ) {
                NavDestination.ALL_ITEMS.forEach { dest ->
                    val active = state.isDestinationActive(dest)
                    ShellTabSurface(
                        selected = active,
                        shape = navShape,
                        color = if (active) cs.primary else cs.surfaceContainer,
                        contentColor = if (active) cs.onPrimary else cs.onSurface,
                        border = BorderStroke(chromeRuleWidth, if (active) cs.primary else cs.outlineVariant),
                        onClick = { state.onSelectDestination(dest) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .clip(navShape)
                            .bevel3DFrame(raised = !active, thickness = 1.5.dp)
                            .shellChatDropTarget(state, dest, navShape)
                            .testTag("nav_tab_${dest.testTagKey}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = state.badgeCount(dest),
                                tint = if (active) cs.onPrimary else cs.onSurface,
                                iconSize = 18.dp,
                                active = active,
                            )
                            Text(
                                text = localizedTabLabel(dest, useRailLabel = true),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                softWrap = true,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    applySurfaceTreatment = true,
                    containerColor = cs.surfaceContainerHigh,
                    tonalElevation = chromeElevation,
                    shadowElevation = chromeElevation,
                    border = chromeBorder ?: BorderStroke(chromeRuleWidth, cs.outlineVariant.copy(alpha = 0.7f)),
                ) {
                    ShellHeaderRow(
                        state = state,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        titleStyle = MaterialTheme.typography.titleMedium,
                        titleColor = cs.onSurface,
                        titleFontWeight = FontWeight.SemiBold,
                    )
                }
            },
            bottomBar = {
                ShellBottomBarContainer(
                    minHeight = dockBarHeight,
                    color = cs.surfaceContainerHigh,
                    tonalElevation = chromeElevation,
                    shadowElevation = chromeElevation,
                    border = chromeBorder ?: BorderStroke(chromeRuleWidth, cs.outlineVariant),
                    shape = sheetTopShapeFor(pack),
                    applySurfaceTreatment = true,
                    modifier = Modifier.testTag("shell_skeuomorph_dock"),
                ) {
                    AdaptiveCompactNavBar(
                        contentPadding = PaddingValues(
                            horizontal = (spacingUnit * 0.6f).coerceIn(6.dp, 8.dp),
                            vertical = (spacingUnit * 0.45f).coerceIn(4.dp, 6.dp),
                        ),
                        horizontalArrangement = Arrangement.spacedBy((listSpacing * 0.5f).coerceIn(2.dp, 6.dp)),
                        scrollHorizontalArrangement = Arrangement.spacedBy((listSpacing * 0.6f).coerceIn(4.dp, 8.dp)),
                    ) {
                        val scrollableBar = isScrollable
                        NavDestination.COMPACT_ITEMS.forEach { dest ->
                            val active = state.selectedDestination.compactSelection() == dest
                            val itemModifier = Modifier.adaptiveItemModifier(selected = active)
                            ShellTabSurface(
                                selected = active,
                                shape = navShape,
                                color = if (active) cs.primary else cs.surfaceContainer,
                                contentColor = if (active) cs.onPrimary else cs.onSurfaceVariant,
                                border = BorderStroke(chromeRuleWidth, if (active) cs.primary else cs.outlineVariant),
                                onClick = { state.onSelectDestination(dest) },
                                modifier = itemModifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(navShape)
                                    .bevel3DFrame(raised = !active, thickness = 1.5.dp)
                                    .semantics { selected = active }
                                    .testTag("nav_tab_${dest.testTagKey}"),
                            ) {
                                Column(
                                    modifier = Modifier.padding(
                                        vertical = 6.dp,
                                        horizontal = if (scrollableBar) 10.dp else 2.dp,
                                    ),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    ShellBadgedTabIcon(
                                        destination = dest,
                                        badgeCount = state.badgeCount(dest),
                                        tint = if (active) cs.onPrimary else cs.onSurfaceVariant,
                                        iconSize = 18.dp,
                                        active = active,
                                    )
                                    Text(
                                        text = localizedTabLabel(dest),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = !scrollableBar,
                                        overflow = if (scrollableBar) TextOverflow.Clip else TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            content = content,
        )
    }
}

/**
 * Cyberpunk HUD shell: chamfered cuts, wireframe borders, monospace telemetry headers,
 * and persistent left HUD rail.
 */
@Composable
internal fun CyberpunkShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val navShape = state.look.navIndicatorShape
    val spacingUnit = state.layout.spacingUnit
    val listSpacing = state.look.listSpacing
    val packGeometry = state.packGeometry
    val panelGap = packGeometry.panelGapDp.dp
    val dockBarHeight = packGeometry.dockBarHeightDp.dp
    val chromeBorder = state.look.panelBorder
    val chromeRuleWidth = resolveShellRuleWidth(state.layout.borderWidth)
    val chromeElevation = resolveShellChromeElevation(state.look.shadowPolicy, state.look.cardElevation)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_cyberpunk_root"),
    ) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = resolvePackRailBaseWidth(packGeometry),
                modifier = Modifier
                    .fillMaxHeight()
                    .background(cs.surfaceContainerLowest)
                    .shadow(chromeElevation, RectangleShape)
                    .testTag("shell_cyberpunk_rail"),
                contentPadding = PaddingValues(
                    horizontal = (spacingUnit * 0.4f).coerceIn(4.dp, 6.dp),
                    vertical = (spacingUnit * 0.75f).coerceIn(6.dp, 10.dp),
                ),
                verticalArrangement = Arrangement.spacedBy(panelGap.coerceIn(4.dp, 8.dp)),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(cs.primary),
                )
                NavDestination.ALL_ITEMS.forEach { dest ->
                    val active = state.isDestinationActive(dest)
                    ShellTabSurface(
                        selected = active,
                        shape = navShape,
                        color = if (active) cs.primaryContainer else cs.surfaceContainer,
                        contentColor = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                        border = BorderStroke(
                            width = if (active) (chromeRuleWidth * 1.5f).coerceAtLeast(1.5.dp) else chromeRuleWidth,
                            color = if (active) cs.primary else cs.outlineVariant.copy(alpha = 0.7f),
                        ),
                        onClick = { state.onSelectDestination(dest) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .shellChatDropTarget(state, dest, navShape)
                            .testTag("nav_tab_${dest.testTagKey}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 6.dp, horizontal = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = state.badgeCount(dest),
                                tint = if (active) cs.onPrimaryContainer else cs.secondary,
                                iconSize = 18.dp,
                                active = active,
                            )
                            Text(
                                text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE, useRailLabel = true),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                softWrap = true,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            VerticalDivider(thickness = chromeRuleWidth, color = cs.primary.copy(alpha = 0.55f))
        }
        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    modifier = Modifier.background(cs.surfaceContainerLow),
                ) {
                    ShellHeaderRow(
                        state = state,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        titleText = state.title.uppercase(),
                        subtitleText = state.subtitle.uppercase(),
                        titleStyle = MaterialTheme.typography.titleMedium,
                        titleColor = cs.primary,
                        titleFontWeight = FontWeight.Bold,
                        subtitleColor = cs.secondary,
                    )
                    HorizontalDivider(thickness = chromeRuleWidth, color = cs.primary.copy(alpha = 0.65f))
                }
            },
            bottomBar = {
                ShellBottomBarContainer(
                    minHeight = dockBarHeight,
                    color = cs.surfaceContainerLowest,
                    border = chromeBorder,
                    modifier = Modifier.testTag("shell_cyberpunk_bar"),
                ) {
                    HorizontalDivider(thickness = chromeRuleWidth, color = cs.primary.copy(alpha = 0.65f))
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        contentPadding = PaddingValues(
                            horizontal = (spacingUnit * 0.4f).coerceIn(4.dp, 6.dp),
                            vertical = (spacingUnit * 0.4f).coerceIn(4.dp, 6.dp),
                        ),
                        horizontalArrangement = Arrangement.spacedBy((listSpacing * 0.5f).coerceIn(2.dp, 6.dp)),
                        scrollHorizontalArrangement = Arrangement.spacedBy((listSpacing * 0.5f).coerceIn(2.dp, 6.dp)),
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        ShellTabSurface(
                            selected = active,
                            shape = navShape,
                            color = if (active) cs.primaryContainer else cs.surfaceContainer,
                            contentColor = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            border = BorderStroke(
                                width = if (active) (chromeRuleWidth * 1.5f).coerceAtLeast(1.5.dp) else chromeRuleWidth,
                                color = if (active) cs.primary else cs.outlineVariant.copy(alpha = 0.7f),
                            ),
                            onClick = { state.onSelectDestination(dest) },
                            modifier = itemModifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                                .semantics { selected = active }
                                .testTag("nav_tab_${dest.testTagKey}"),
                        ) {
                            Column(
                                modifier = Modifier.padding(
                                    vertical = 5.dp,
                                    horizontal = if (isScrollable) 10.dp else 2.dp,
                                ),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                ShellBadgedTabIcon(
                                    destination = dest,
                                    badgeCount = state.badgeCount(dest),
                                    tint = if (active) cs.onPrimaryContainer else cs.secondary,
                                    iconSize = 18.dp,
                                    active = active,
                                )
                                Text(
                                    text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = !isScrollable,
                                    overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            },
            content = content,
        )
    }
}
