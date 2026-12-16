package app.linkpoint.viewer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalGlassEffectsEnabled
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.MacAquaTrafficLights
import app.linkpoint.viewer.ui.components.WinampEqVisualizer
import app.linkpoint.viewer.ui.components.XmbSilkWaveBackdrop
import app.linkpoint.viewer.ui.components.bevel3DFrame
import app.linkpoint.viewer.ui.components.frutigerAeroGloss
import app.linkpoint.viewer.ui.components.macAquaGel
import app.linkpoint.viewer.ui.components.macAquaPinstripe
import app.linkpoint.viewer.ui.components.themedLiquidGlass

/**
 * 13. Winamp Classic: brushed gunmetal 3D beveled chassis, miniature grooved titlebar,
 * sunken LED digital readout with live 8-band spectrum EQ visualizer, and beveled transport dock.
 */
@Composable
internal fun WinampClassicShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.surface)
            .testTag("shell_winamp_root"),
    ) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 90.dp,
                modifier = Modifier
                    .fillMaxHeight()
                    .background(cs.surfaceContainerHigh)
                    .bevel3DFrame(sunken = false, doubleBevel = false)
                    .testTag("shell_winamp_rail"),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.shell_classic_app_playlist),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = cs.primary,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                )
                NavDestination.ALL_ITEMS.forEach { dest ->
                    val active = state.isDestinationActive(dest)
                    WinampTransportTabButton(
                        destination = dest,
                        active = active,
                        badgeCount = state.badgeCount(dest),
                        onClick = { state.onSelectDestination(dest) },
                        useRailLabel = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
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
                    modifier = Modifier
                        .background(cs.surfaceContainerHigh)
                        .bevel3DFrame(sunken = false, doubleBevel = false),
                ) {
                    // Miniature grooved Winamp titlebar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 22.dp)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        WinampGripLines(
                            color = cs.primary.copy(alpha = 0.55f),
                            modifier = Modifier.weight(1f).height(8.dp),
                        )
                        Text(
                            text = stringResource(R.string.shell_classic_app_linkpoint_winamp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurface,
                            maxLines = 1,
                        )
                        WinampGripLines(
                            color = cs.primary.copy(alpha = 0.55f),
                            modifier = Modifier.weight(1f).height(8.dp),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            listOf("-", "^", "x").forEach { glyph ->
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 14.dp, minHeight = 14.dp)
                                        .background(cs.surface)
                                        .bevel3DFrame(sunken = false, doubleBevel = false)
                                        .padding(horizontal = 2.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = glyph,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurface,
                                    )
                                }
                            }
                        }
                    }

                    // Sunken LED digital readout strip with live 8-band EQ visualizer
                    ShellHeaderRow(
                        state = state,
                        titleText = state.title.uppercase(),
                        subtitleText = if (state.subtitle.isNotBlank()) "128KBPS · ${state.subtitle.uppercase()}" else "44KHZ · STEREO · ONLINE",
                        titleStyle = MaterialTheme.typography.labelMedium,
                        titleColor = cs.primary,
                        titleFontWeight = FontWeight.Bold,
                        subtitleColor = lp.ok,
                        leadingContent = {
                            WinampEqVisualizer(
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .width(52.dp)
                                    .height(26.dp),
                                active = true,
                            )
                        },
                        modifier = Modifier
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                            .background(cs.background)
                            .bevel3DFrame(sunken = true, doubleBevel = false)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            },
            bottomBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cs.surfaceContainerHigh)
                        .bevel3DFrame(sunken = false, doubleBevel = false)
                        .navigationBarsPadding()
                        .testTag("shell_winamp_dock"),
                ) {
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        scrollHorizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) { dest, itemModifier, isScrollable ->
                        WinampTransportTabButton(
                            destination = dest,
                            active = state.selectedDestination.compactSelection() == dest,
                            badgeCount = state.badgeCount(dest),
                            onClick = { state.onSelectDestination(dest) },
                            isScrollable = isScrollable,
                            modifier = itemModifier,
                        )
                    }
                }
            },
            content = content,
        )
    }
}

@Composable
private fun WinampGripLines(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val y1 = size.height * 0.25f
        val y2 = size.height * 0.75f
        drawLine(color, Offset(0f, y1), Offset(size.width, y1), strokeWidth = 1.dp.toPx())
        drawLine(color.copy(alpha = color.alpha * 0.65f), Offset(0f, y2), Offset(size.width, y2), strokeWidth = 1.dp.toPx())
    }
}

@Composable
private fun WinampTransportTabButton(
    destination: NavDestination,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badgeCount: Int = 0,
    useRailLabel: Boolean = false,
    isScrollable: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .background(if (active) cs.background else cs.surfaceContainer)
            .bevel3DFrame(sunken = active, doubleBevel = false)
            .shellTabSelectable(selected = active, shape = RectangleShape, onClick = onClick)
            .padding(horizontal = if (isScrollable) 10.dp else 2.dp, vertical = 5.dp)
            .testTag("nav_tab_${destination.testTagKey}"),
        contentAlignment = Alignment.Center,
    ) {
        // Miniature Winamp LED power pip at top-left
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 3.dp, top = 2.dp)
                .size(width = 7.dp, height = 3.dp)
                .background(if (active) lp.ok else cs.outlineVariant.copy(alpha = 0.35f)),
        )
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ShellBadgedTabIcon(
                destination = destination,
                badgeCount = badgeCount,
                tint = if (active) cs.primary else cs.onSurfaceVariant,
                iconSize = 16.dp,
                active = active,
            )
            Text(
                text = localizedTabLabel(destination, ShellTabLabelCasing.UPPERCASE, useRailLabel = useRailLabel),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (active) cs.primary else cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = if (useRailLabel) 2 else 1,
                softWrap = useRailLabel || !isScrollable,
                overflow = if (isScrollable && !useRailLabel) TextOverflow.Clip else TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 14. Windows 95 / 98 Classic: authentic chiseled 3D beveled desktop window frame,
 * vibrant royal titlebar, and iconic bottom Start taskbar with sunken active window tabs.
 */
@Composable
internal fun Win95ClassicShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.surface)
            .testTag("shell_win95_root"),
    ) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 96.dp,
                modifier = Modifier
                    .fillMaxHeight()
                    .background(cs.surface)
                    .bevel3DFrame(sunken = false)
                    .testTag("shell_win95_rail"),
                contentPadding = PaddingValues(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                NavDestination.ALL_ITEMS.forEach { dest ->
                    val active = state.isDestinationActive(dest)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .background(if (active) cs.surfaceContainerHigh else cs.surface)
                            .bevel3DFrame(sunken = active)
                            .shellTabSelectable(
                                selected = active,
                                shape = RectangleShape,
                                onClick = { state.onSelectDestination(dest) },
                            )
                            .padding(horizontal = 6.dp, vertical = 6.dp)
                            .testTag("nav_tab_${dest.testTagKey}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ShellBadgedTabIcon(
                            destination = dest,
                            badgeCount = state.badgeCount(dest),
                            tint = if (active) cs.primary else cs.onSurface,
                            iconSize = 16.dp,
                            active = active,
                        )
                        Text(
                            text = localizedTabLabel(dest, useRailLabel = true),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            color = cs.onSurface,
                            softWrap = true,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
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
                    modifier = Modifier
                        .background(cs.surface)
                        .bevel3DFrame(sunken = false, doubleBevel = false),
                ) {
                    // Iconic Win95 vibrant titlebar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(3.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(cs.primary, cs.primary.copy(alpha = 0.85f)),
                                ),
                            )
                            .padding(start = 8.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .background(cs.surface)
                                .bevel3DFrame(sunken = false, doubleBevel = false),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = state.selectedDestination.icon,
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            ShellTitleHeading(
                                text = stringResource(R.string.shell_classic_app_linkpoint, state.title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = cs.onPrimary,
                            )
                            if (state.subtitle.isNotBlank()) {
                                Text(
                                    text = state.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onPrimary.copy(alpha = 0.85f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    // Classic beveled tool/action bar strip directly beneath titlebar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(cs.surface)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.shell_classic_app_file_view_world_help),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        HeaderActionIcons(state)
                    }
                }
            },
            bottomBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cs.surface)
                        .bevel3DFrame(sunken = false, doubleBevel = false)
                        .navigationBarsPadding()
                        .testTag("shell_win95_taskbar"),
                ) {
                    val compactTaskbarItems = NavDestination.COMPACT_ITEMS.filterNot { it == NavDestination.MORE }
                    AdaptiveCompactNavBar(
                        items = compactTaskbarItems,
                        selectedItem = state.selectedDestination.compactSelection(),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        scrollHorizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        leadingContent = {
                            // Classic Start button opening More hub
                            val startSelected = state.selectedDestination.compactSelection() == NavDestination.MORE
                            val startInteractionSource = remember { MutableInteractionSource() }
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .background(cs.surface)
                                    .bevel3DFrame(sunken = startSelected)
                                    .shellTabFocusRing(startInteractionSource, RectangleShape)
                                    .clickable(
                                        interactionSource = startInteractionSource,
                                        indication = ripple(),
                                        role = Role.Button,
                                    ) { state.onSelectDestination(NavDestination.MORE) }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                                    .testTag("win95_start_button"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.GridView,
                                    contentDescription = stringResource(R.string.shell_classic_start_menu),
                                    tint = cs.primary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = stringResource(R.string.shell_classic_start),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                )
                            }
                        },
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        Column(
                            modifier = itemModifier
                                .defaultMinSize(minHeight = 48.dp)
                                .background(if (active) cs.surfaceContainerHigh else cs.surface)
                                .bevel3DFrame(sunken = active, doubleBevel = false)
                                .shellTabSelectable(
                                    selected = active,
                                    shape = RectangleShape,
                                    onClick = { state.onSelectDestination(dest) },
                                )
                                .padding(horizontal = if (isScrollable) 10.dp else 2.dp, vertical = 4.dp)
                                .testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = state.badgeCount(dest),
                                tint = if (active) cs.primary else cs.onSurface,
                                iconSize = 16.dp,
                                active = active,
                            )
                            Text(
                                text = localizedTabLabel(dest),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                color = cs.onSurface,
                                maxLines = 1,
                                softWrap = !isScrollable,
                                overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            },
            content = content,
        )
    }
}

/**
 * 15. Frutiger Aero (Vista / 7 Glossy Glass): wet-glass 48% specular horizon reflection,
 * luminous aurora border aura, and glowing Aero Glass bottom taskbar.
 */
@Composable
internal fun FrutigerAeroShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val layout = LocalLinkpointLayout.current
    val look = LocalLinkpointLook.current
    val glassEnabled = LocalGlassEffectsEnabled.current
    val railContainerShape = RoundedCornerShape(layout.cornerLarge)
    val headerContainerShape = RoundedCornerShape(layout.cornerMedium)
    val tabShape = look.navIndicatorShape

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_frutiger_aero_root"),
    ) {
        if (state.isWide) {
            Box(
                modifier = Modifier
                    .safeStartRailPadding()
                    .padding(start = 8.dp, top = 8.dp, bottom = 8.dp)
                    .width(rememberAdaptiveRailWidth(86.dp))
                    .fillMaxHeight()
                    .clip(railContainerShape)
                    .frutigerAeroGloss(
                        base = cs.surfaceContainerHigh.copy(alpha = 0.86f),
                        accent = cs.primary,
                        highlight = lp.specularHighlight,
                        cornerRadius = layout.cornerLarge,
                        glassEnabled = glassEnabled,
                    )
                    .testTag("shell_frutiger_aero_rail"),
            ) {
                ScrollableShellRail(
                    modifier = Modifier.fillMaxSize(),
                    applySystemBarPadding = false,
                    contentPadding = PaddingValues(vertical = 10.dp, horizontal = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    NavDestination.ALL_ITEMS.forEach { dest ->
                        val active = state.isDestinationActive(dest)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp)
                                .clip(tabShape)
                                .then(
                                    if (active) {
                                        Modifier.frutigerAeroGloss(
                                            base = cs.primaryContainer.copy(alpha = 0.88f),
                                            accent = cs.primary,
                                            highlight = lp.specularHighlight,
                                            cornerRadius = layout.navr,
                                            glassEnabled = glassEnabled,
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .shellTabSelectable(
                                    selected = active,
                                    shape = tabShape,
                                    onClick = { state.onSelectDestination(dest) },
                                )
                                .padding(vertical = 6.dp, horizontal = 4.dp)
                                .testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = state.badgeCount(dest),
                                tint = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                iconSize = 20.dp,
                                active = active,
                            )
                            Text(
                                text = localizedTabLabel(dest, useRailLabel = true),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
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
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    ShellHeaderRow(
                        state = state,
                        titleStyle = MaterialTheme.typography.titleMedium,
                        titleFontWeight = FontWeight.SemiBold,
                        titleColor = cs.onSurface,
                        leadingContent = {
                            // Iconic glossy Vista/7 orb jewel
                            Box(
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .size(26.dp)
                                    .clip(look.badgeShape)
                                    .macAquaGel(base = cs.primary, highlight = lp.specularHighlight, cornerRadius = layout.cornerSmall)
                                    .border(1.dp, lp.specularHighlight.copy(alpha = 0.55f), look.badgeShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = state.selectedDestination.icon,
                                    contentDescription = null,
                                    tint = cs.onPrimary,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        },
                        modifier = Modifier
                            .clip(headerContainerShape)
                            .frutigerAeroGloss(
                                base = cs.surfaceContainerHigh.copy(alpha = 0.88f),
                                accent = cs.primary,
                                highlight = lp.specularHighlight,
                                cornerRadius = layout.cornerMedium,
                                glassEnabled = glassEnabled,
                            )
                            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    )
                }
            },
            bottomBar = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .clip(railContainerShape)
                        .frutigerAeroGloss(
                            base = cs.surfaceContainerHigh.copy(alpha = 0.88f),
                            accent = cs.primary,
                            highlight = lp.specularHighlight,
                            cornerRadius = layout.cornerLarge,
                            glassEnabled = glassEnabled,
                        )
                        .testTag("shell_frutiger_aero_dock"),
                ) {
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        scrollHorizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        Column(
                            modifier = itemModifier
                                .defaultMinSize(minHeight = 52.dp)
                                .clip(tabShape)
                                .then(
                                    if (active) {
                                        Modifier.frutigerAeroGloss(
                                            base = cs.primaryContainer.copy(alpha = 0.86f),
                                            accent = cs.primary,
                                            highlight = lp.specularHighlight,
                                            cornerRadius = layout.navr,
                                            glassEnabled = glassEnabled,
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .shellTabSelectable(
                                    selected = active,
                                    shape = tabShape,
                                    onClick = { state.onSelectDestination(dest) },
                                )
                                .padding(vertical = 5.dp, horizontal = if (isScrollable) 10.dp else 2.dp)
                                .testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = state.badgeCount(dest),
                                tint = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                iconSize = 18.dp,
                                active = active,
                            )
                            Text(
                                text = localizedTabLabel(dest),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = !isScrollable,
                                overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                            )
                            Box(
                                modifier = Modifier
                                    .width(if (active) 20.dp else 0.dp)
                                    .height(2.5.dp)
                                    .clip(look.badgeShape)
                                    .background(if (active) cs.primary else Color.Transparent),
                            )
                        }
                    }
                }
            },
            content = content,
        )
    }
}

/**
 * 16. PSP XMB (Cross Media Bar): serene animated silk wave ribbons drifting behind an
 * unboxed floating horizontal category crossbar with glowing active focus halo.
 */
@Composable
internal fun PspXmbShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val glassEnabled = LocalGlassEffectsEnabled.current
    val tabShape = RoundedCornerShape(layout.cornerMedium)
    val activeHaloShape = RoundedCornerShape(layout.cornerLarge)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_psp_xmb_root"),
    ) {
        // Serene PSP XMB undulating silk wave ribbon atmosphere
        XmbSilkWaveBackdrop(animate = glassEnabled)

        Row(modifier = Modifier.fillMaxSize()) {
            if (state.isWide) {
                ScrollableShellRail(
                    baseWidth = 86.dp,
                    modifier = Modifier
                        .fillMaxHeight()
                        .testTag("shell_psp_xmb_rail"),
                    contentPadding = PaddingValues(vertical = 16.dp, horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NavDestination.ALL_ITEMS.forEach { dest ->
                        val active = state.isDestinationActive(dest)
                        val tabLabel = localizedTabLabel(dest, useRailLabel = true)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp)
                                .clip(tabShape)
                                .shellTabSelectable(
                                    selected = active,
                                    shape = tabShape,
                                    onClick = { state.onSelectDestination(dest) },
                                )
                                .semantics {
                                    if (!active) {
                                        contentDescription = tabLabel
                                    }
                                }
                                .padding(vertical = 4.dp)
                                .testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = state.badgeCount(dest),
                                tint = if (active) cs.primary else cs.onSurfaceVariant,
                                iconSize = if (active) 24.dp else 19.dp,
                                active = active,
                            )
                            if (active) {
                                Text(
                                    text = tabLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.onBackground,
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
                containerColor = Color.Transparent,
                topBar = {
                    ShellTopBarFrame(
                        host = state.host,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    ) {
                        ShellHeaderRow(
                            state = state,
                            titleStyle = MaterialTheme.typography.titleMedium,
                            titleFontWeight = FontWeight.Light,
                            titleColor = cs.onBackground,
                            subtitleColor = cs.primary,
                        )
                        Spacer(Modifier.height(4.dp))
                        HorizontalDivider(thickness = 0.75.dp, color = cs.onBackground.copy(alpha = 0.16f))
                    }
                },
                bottomBar = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(cs.surfaceContainerLow)
                            .navigationBarsPadding()
                            .testTag("shell_psp_xmb_crossbar"),
                    ) {
                        HorizontalDivider(thickness = 0.75.dp, color = cs.primary.copy(alpha = 0.30f))
                        AdaptiveCompactNavBar(
                            items = NavDestination.COMPACT_ITEMS,
                            selectedItem = state.selectedDestination.compactSelection(),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            scrollHorizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) { dest, itemModifier, isScrollable ->
                            val active = state.selectedDestination.compactSelection() == dest
                            Column(
                                modifier = itemModifier
                                    .defaultMinSize(minHeight = 52.dp)
                                    .clip(tabShape)
                                    .shellTabSelectable(
                                        selected = active,
                                        shape = tabShape,
                                        onClick = { state.onSelectDestination(dest) },
                                    )
                                    .padding(vertical = 3.dp, horizontal = if (isScrollable) 10.dp else 0.dp)
                                    .testTag("nav_tab_${dest.testTagKey}"),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(if (active) 32.dp else 24.dp)
                                        .clip(activeHaloShape)
                                        .background(if (active) cs.primary.copy(alpha = 0.24f) else Color.Transparent),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    ShellBadgedTabIcon(
                                        destination = dest,
                                        badgeCount = state.badgeCount(dest),
                                        tint = if (active) cs.primary else cs.onSurfaceVariant,
                                        iconSize = if (active) 22.dp else 18.dp,
                                        active = active,
                                    )
                                }
                                Text(
                                    text = localizedTabLabel(dest),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Light,
                                    color = if (active) cs.onBackground else cs.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = !isScrollable,
                                    overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                },
                content = content,
            )
        }
    }
}

/**
 * 17. Mac OS X Aqua: Jaguar/Panther brushed horizontal pinstripe header, left-aligned
 * translucent traffic-light gel controls, and floating refractive glass Dock with active dot.
 */
@Composable
internal fun MacAquaShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val layout = LocalLinkpointLayout.current
    val look = LocalLinkpointLook.current
    val dockContainerShape = RoundedCornerShape(layout.cornerLarge)
    val tabShape = RoundedCornerShape(layout.cornerMedium)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_mac_aqua_root"),
    ) {
        if (state.isWide) {
            Box(
                modifier = Modifier
                    .safeStartRailPadding()
                    .padding(start = 10.dp, top = 10.dp, bottom = 10.dp)
                    .width(rememberAdaptiveRailWidth(84.dp))
                    .fillMaxHeight()
                    .clip(dockContainerShape)
                    .themedLiquidGlass(cornerRadius = layout.cornerLarge, alpha = 0.84f, refractionStrength = 0.85f)
                    .testTag("shell_mac_aqua_rail"),
            ) {
                ScrollableShellRail(
                    modifier = Modifier.fillMaxSize(),
                    applySystemBarPadding = false,
                    contentPadding = PaddingValues(vertical = 10.dp, horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NavDestination.ALL_ITEMS.forEach { dest ->
                        val active = state.isDestinationActive(dest)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp)
                                .clip(tabShape)
                                .then(
                                    if (active) {
                                        Modifier.macAquaGel(base = cs.primaryContainer, highlight = lp.specularHighlight, cornerRadius = layout.cornerMedium)
                                    } else {
                                        Modifier
                                    },
                                )
                                .shellTabSelectable(
                                    selected = active,
                                    shape = tabShape,
                                    onClick = { state.onSelectDestination(dest) },
                                )
                                .padding(vertical = 5.dp, horizontal = 4.dp)
                                .testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = state.badgeCount(dest),
                                tint = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                iconSize = 20.dp,
                                active = active,
                            )
                            Text(
                                text = localizedTabLabel(dest, useRailLabel = true),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                softWrap = true,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Box(
                                modifier = Modifier
                                    .size(if (active) 5.dp else 0.dp)
                                    .clip(look.badgeShape)
                                    .background(if (active) cs.primary else Color.Transparent),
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
                    modifier = Modifier.macAquaPinstripe(base = cs.surfaceContainerHigh, stripeColor = cs.onSurface),
                ) {
                    ShellHeaderRow(
                        state = state,
                        titleStyle = MaterialTheme.typography.titleMedium,
                        titleFontWeight = FontWeight.SemiBold,
                        titleColor = cs.onSurface,
                        leadingContent = {
                            Box(Modifier.padding(end = 10.dp)) {
                                MacAquaTrafficLights()
                            }
                        },
                        modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    )
                    HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant.copy(alpha = 0.7f))
                }
            },
            bottomBar = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .clip(dockContainerShape)
                        .themedLiquidGlass(cornerRadius = layout.cornerLarge, alpha = 0.86f, refractionStrength = 0.90f)
                        .testTag("shell_mac_aqua_dock"),
                ) {
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        scrollHorizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        Column(
                            modifier = itemModifier
                                .defaultMinSize(minHeight = 52.dp)
                                .clip(tabShape)
                                .then(
                                    if (active) {
                                        Modifier.macAquaGel(
                                            base = cs.primaryContainer.copy(alpha = 0.92f),
                                            highlight = lp.specularHighlight,
                                            cornerRadius = layout.cornerMedium,
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .shellTabSelectable(
                                    selected = active,
                                    shape = tabShape,
                                    onClick = { state.onSelectDestination(dest) },
                                )
                                .padding(vertical = 4.dp, horizontal = if (isScrollable) 10.dp else 2.dp)
                                .testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = state.badgeCount(dest),
                                tint = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                iconSize = 19.dp,
                                active = active,
                            )
                            Text(
                                text = localizedTabLabel(dest),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = !isScrollable,
                                overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                            )
                            // Iconic OS X Dock active indicator dot
                            Box(
                                modifier = Modifier
                                    .size(if (active) 4.dp else 0.dp)
                                    .clip(look.badgeShape)
                                    .background(if (active) cs.primary else Color.Transparent),
                            )
                        }
                    }
                }
            },
            content = content,
        )
    }
}
