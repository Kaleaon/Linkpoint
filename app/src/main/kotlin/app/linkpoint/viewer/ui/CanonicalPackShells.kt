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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ChamferedCornerShape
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

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_swiss_root"),
    ) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 84.dp,
                modifier = Modifier
                    .fillMaxHeight()
                    .background(cs.surfaceContainerLow)
                    .testTag("shell_swiss_rail"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(cs.primary),
                )
                Spacer(Modifier.height(12.dp))
                NavDestination.ALL_ITEMS.forEach { dest ->
                    val active = state.isDestinationActive(dest)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .background(if (active) cs.surfaceContainerHigh else cs.surfaceContainerLow)
                            .shellTabSelectable(
                                selected = active,
                                shape = RectangleShape,
                                onClick = { state.onSelectDestination(dest) },
                            )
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
                    HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant.copy(alpha = 0.55f))
                }
            }
            VerticalDivider(thickness = 1.dp, color = cs.outlineVariant)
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
                    HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
                }
            },
            bottomBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cs.surfaceContainerLow)
                        .navigationBarsPadding()
                        .testTag("shell_swiss_bar"),
                ) {
                    HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        horizontalArrangement = Arrangement.Start,
                        scrollHorizontalArrangement = Arrangement.Start,
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        Column(
                            modifier = itemModifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                                .background(if (active) cs.surfaceContainerHigh else cs.surfaceContainerLow)
                                .shellTabSelectable(
                                    selected = active,
                                    shape = RectangleShape,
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

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_brutalist_root"),
    ) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 96.dp,
                modifier = Modifier
                    .fillMaxHeight()
                    .background(cs.surface)
                    .testTag("shell_brutalist_rail"),
            ) {
                NavDestination.ALL_ITEMS.forEach { dest ->
                    val active = state.isDestinationActive(dest)
                    ShellTabSurface(
                        selected = active,
                        shape = RectangleShape,
                        color = if (active) cs.primary else cs.surface,
                        contentColor = if (active) cs.onPrimary else cs.onSurface,
                        border = BorderStroke(1.dp, cs.outline),
                        onClick = { state.onSelectDestination(dest) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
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
            VerticalDivider(thickness = 1.dp, color = cs.outline)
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
                    HorizontalDivider(thickness = 1.dp, color = cs.outline)
                }
            },
            bottomBar = {
                AdaptiveCompactNavBar(
                    modifier = Modifier
                        .background(cs.surface)
                        .border(BorderStroke(1.dp, cs.outline), RectangleShape)
                        .navigationBarsPadding()
                        .testTag("shell_brutalist_bar"),
                    horizontalArrangement = Arrangement.Start,
                    scrollHorizontalArrangement = Arrangement.Start,
                ) {
                    val scrollableBar = isScrollable
                    NavDestination.COMPACT_ITEMS.forEach { dest ->
                        val active = state.selectedDestination.compactSelection() == dest
                        val itemModifier = Modifier.adaptiveItemModifier(selected = active)
                        ShellTabSurface(
                            selected = active,
                            shape = RectangleShape,
                            color = if (active) cs.primary else cs.surface,
                            contentColor = if (active) cs.onPrimary else cs.onSurface,
                            border = BorderStroke(1.dp, cs.outline),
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
    val pack = LocalLinkpointLayout.current

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_skeuomorph_root"),
    ) {
        if (state.isWide) {
            Surface(
                shape = LocalLinkpointLook.current.panelShape,
                color = cs.surfaceContainerHigh,
                border = BorderStroke(1.dp, cs.outlineVariant),
                tonalElevation = 3.dp,
                modifier = Modifier
                    .width(rememberAdaptiveRailWidth(88.dp))
                    .fillMaxHeight()
                    .testTag("shell_skeuomorph_rail"),
            ) {
                ScrollableShellRail(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    NavDestination.ALL_ITEMS.forEach { dest ->
                        val active = state.isDestinationActive(dest)
                        val tabShape = MaterialTheme.shapes.small
                        ShellTabSurface(
                            selected = active,
                            shape = tabShape,
                            color = if (active) cs.primary else cs.surfaceContainer,
                            contentColor = if (active) cs.onPrimary else cs.onSurface,
                            border = BorderStroke(1.dp, if (active) cs.primary else cs.outlineVariant),
                            onClick = { state.onSelectDestination(dest) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp)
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
        }

        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                Surface(
                    color = cs.surfaceContainerHigh,
                    tonalElevation = 2.dp,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
                ) {
                    ShellTopBarFrame(host = state.host) {
                        ShellHeaderRow(
                            state = state,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            titleStyle = MaterialTheme.typography.titleMedium,
                            titleColor = cs.onSurface,
                            titleFontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            },
            bottomBar = {
                Surface(
                    color = cs.surfaceContainerHigh,
                    tonalElevation = 4.dp,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    shape = sheetTopShapeFor(pack),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("shell_skeuomorph_dock"),
                ) {
                    AdaptiveCompactNavBar(
                        modifier = Modifier.navigationBarsPadding(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        scrollHorizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val scrollableBar = isScrollable
                        NavDestination.COMPACT_ITEMS.forEach { dest ->
                            val active = state.selectedDestination.compactSelection() == dest
                            val itemModifier = Modifier.adaptiveItemModifier(selected = active)
                            val tabShape = MaterialTheme.shapes.small
                            ShellTabSurface(
                                selected = active,
                                shape = tabShape,
                                color = if (active) cs.primary else cs.surfaceContainer,
                                contentColor = if (active) cs.onPrimary else cs.onSurfaceVariant,
                                border = BorderStroke(1.dp, if (active) cs.primary else cs.outlineVariant),
                                onClick = { state.onSelectDestination(dest) },
                                modifier = itemModifier
                                    .defaultMinSize(minHeight = 48.dp)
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
    val chamfer = ChamferedCornerShape(6.dp)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_cyberpunk_root"),
    ) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 88.dp,
                modifier = Modifier
                    .fillMaxHeight()
                    .background(cs.surfaceContainerLowest)
                    .testTag("shell_cyberpunk_rail"),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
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
                        shape = chamfer,
                        color = if (active) cs.primaryContainer else cs.surfaceContainer,
                        contentColor = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                        border = BorderStroke(
                            width = if (active) 1.5.dp else 1.dp,
                            color = if (active) cs.primary else cs.outlineVariant.copy(alpha = 0.7f),
                        ),
                        onClick = { state.onSelectDestination(dest) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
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
            VerticalDivider(thickness = 1.dp, color = cs.primary.copy(alpha = 0.55f))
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
                    HorizontalDivider(thickness = 1.dp, color = cs.primary.copy(alpha = 0.65f))
                }
            },
            bottomBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cs.surfaceContainerLowest)
                        .navigationBarsPadding()
                        .testTag("shell_cyberpunk_bar"),
                ) {
                    HorizontalDivider(thickness = 1.dp, color = cs.primary.copy(alpha = 0.65f))
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        scrollHorizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        ShellTabSurface(
                            selected = active,
                            shape = chamfer,
                            color = if (active) cs.primaryContainer else cs.surfaceContainer,
                            contentColor = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            border = BorderStroke(
                                width = if (active) 1.5.dp else 1.dp,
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
