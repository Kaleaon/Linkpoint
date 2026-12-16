package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalCrtEffectsEnabled
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ChamferedCornerShape
import app.linkpoint.viewer.ui.components.themedLiquidGlass

/**
 * Non-blocking, pointer-transparent CRT phosphor scanline and subtle vignette overlay
 * used by [PipBoyConsoleShell] and Appearance Studio live previews when [enabled] is true.
 * Uses strictly low-opacity drawing so text readability and WCAG AA contrast remain crisp.
 */
@Composable
fun CrtScanlineOverlay(
    modifier: Modifier = Modifier,
    enabled: Boolean = LocalCrtEffectsEnabled.current,
) {
    if (!enabled) return
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val isLight = lp.isLight
    val lineColor = if (isLight) {
        cs.primary.copy(alpha = 0.045f)
    } else {
        lp.overlayScrim.copy(alpha = 0.14f)
    }
    val glowColor = cs.primary.copy(alpha = if (isLight) 0.03f else 0.045f)
    val vignetteEdge = if (isLight) cs.onSurface.copy(alpha = 0.06f) else lp.overlayScrim.copy(alpha = 0.22f)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .testTag("pipboy_crt_scanline_overlay"),
    ) {
        val stepPx = 3.dp.toPx().coerceAtLeast(3f)
        val strokePx = 1.dp.toPx().coerceAtLeast(1f)
        var y = 0f
        while (y < size.height) {
            drawLine(
                color = lineColor,
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = strokePx,
            )
            y += stepPx
        }
        // Subtle phosphor glow + soft CRT bezel vignette at corners
        val radius = maxOf(size.width, size.height) * 0.78f
        if (radius > 1f) {
            drawRect(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to glowColor,
                        0.68f to Color.Transparent,
                        1.0f to vignetteEdge,
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.45f),
                    radius = radius,
                ),
            )
        }
    }
}

/**
 * 9. Pip-Boy: authentic wrist-console CRT shell with notched top category tabs,
 * monospace bracketed headers, bottom segmented telemetry bar, and optional CRT scanline overlay.
 */
@Composable
internal fun PipBoyConsoleShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val crtEnabled = LocalCrtEffectsEnabled.current
    val presence by state.host.session.presenceConfig.collectAsState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_pipboy_root"),
    ) {
        Row(Modifier.fillMaxSize()) {
            if (state.isWide) {
                ScrollableShellRail(
                    baseWidth = 118.dp,
                    modifier = Modifier
                        .fillMaxHeight()
                        .background(cs.surface)
                        .testTag("shell_pipboy_rail"),
                    contentPadding = PaddingValues(vertical = 8.dp, horizontal = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.shell_design_pack_pip_os),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = cs.primary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                    HorizontalDivider(thickness = 1.5.dp, color = cs.primary.copy(alpha = 0.7f))
                    val tabShape = LocalLinkpointLook.current.navIndicatorShape
                    NavDestination.ALL_ITEMS.forEach { dest ->
                        val active = state.isDestinationActive(dest)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(tabShape)
                                .background(if (active) cs.primaryContainer.copy(alpha = 0.65f) else Color.Transparent)
                                .border(
                                    width = if (active) 1.5.dp else 1.dp,
                                    color = if (active) cs.primary else cs.outlineVariant,
                                    shape = tabShape,
                                )
                                .shellTabSelectable(
                                    selected = active,
                                    shape = tabShape,
                                    onClick = { state.onSelectDestination(dest) },
                                )
                                .padding(horizontal = 8.dp, vertical = 8.dp)
                                .testTag("nav_tab_${dest.testTagKey}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = state.badgeCount(dest),
                                tint = if (active) cs.primary else cs.onSurfaceVariant,
                                iconSize = 16.dp,
                                active = active,
                            )
                            Text(
                                text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE, useRailLabel = true),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) cs.primary else cs.onSurfaceVariant,
                                softWrap = true,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                }
                VerticalDivider(thickness = 1.5.dp, color = cs.primary.copy(alpha = 0.65f))
            }

            ShellScaffoldFrame(
                state = state,
                modifier = Modifier.weight(1f),
                containerColor = cs.background,
                hideBottomBarOnWide = false,
                topBar = {
                    ShellTopBarFrame(
                        host = state.host,
                        modifier = Modifier.background(cs.surface),
                    ) {
                        // Top phosphor bezel hairline + status row
                        HorizontalDivider(thickness = 1.5.dp, color = cs.primary)
                        ShellHeaderRow(
                            state = state,
                            titleText = "[ ${state.title} ]",
                            subtitleText = state.subtitle.uppercase(),
                            titleStyle = MaterialTheme.typography.titleMedium,
                            titleColor = cs.primary,
                            titleFontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
                        )
                        // Signature Pip-Boy notched top category tab bar (mobile)
                        if (!state.isWide) {
                            val borderColor = cs.primary
                            val tabBg = cs.background
                            AdaptiveCompactNavBar(
                                items = NavDestination.COMPACT_ITEMS,
                                selectedItem = state.selectedDestination.compactSelection(),
                                forceScroll = true,
                                modifier = Modifier
                                    .drawBehind {
                                        val stroke = 1.5.dp.toPx()
                                        drawLine(
                                            color = borderColor.copy(alpha = 0.75f),
                                            start = Offset(0f, size.height - stroke / 2f),
                                            end = Offset(size.width, size.height - stroke / 2f),
                                            strokeWidth = stroke,
                                        )
                                    }
                                    .testTag("shell_pipboy_top_tabs"),
                                contentPadding = PaddingValues(horizontal = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                scrollHorizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.Bottom,
                                minScrollItemWidth = 56.dp,
                            ) { dest, itemModifier, _ ->
                                val active = state.selectedDestination.compactSelection() == dest
                                Box(
                                    modifier = itemModifier
                                        .defaultMinSize(minWidth = 56.dp, minHeight = 48.dp)
                                        .drawBehind {
                                            if (active) {
                                                val s = 1.5.dp.toPx()
                                                // Fill notched tab opening into console screen
                                                drawRect(
                                                    color = tabBg,
                                                    topLeft = Offset(0f, 4.dp.toPx()),
                                                    size = Size(size.width, size.height - 4.dp.toPx()),
                                                )
                                                // Left, top, and right rising notch borders
                                                val topY = 4.dp.toPx()
                                                drawLine(borderColor, Offset(s / 2f, size.height), Offset(s / 2f, topY), s)
                                                drawLine(borderColor, Offset(0f, topY), Offset(size.width, topY), s)
                                                drawLine(borderColor, Offset(size.width - s / 2f, topY), Offset(size.width - s / 2f, size.height), s)
                                            }
                                        }
                                        .shellTabSelectable(
                                            selected = active,
                                            shape = RectangleShape,
                                            onClick = { state.onSelectDestination(dest) },
                                        )
                                        .padding(horizontal = 10.dp, vertical = 10.dp)
                                        .testTag("nav_tab_${dest.testTagKey}"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                            letterSpacing = 1.1.sp,
                                            color = if (active) cs.primary else cs.onSurfaceVariant,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                        ShellTabBadge(count = state.badgeCount(dest), destination = dest, active = active)
                                    }
                                }
                            }
                        } else {
                            HorizontalDivider(thickness = 1.5.dp, color = cs.primary.copy(alpha = 0.7f))
                        }
                    }
                },
                bottomBar = {
                    Surface(
                        color = cs.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("shell_pipboy_telemetry_bar"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding(),
                        ) {
                            HorizontalDivider(thickness = 1.5.dp, color = cs.primary.copy(alpha = 0.8f))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PipBoyTelemetryCell(
                                    label = "MOD",
                                    value = localizedTabLabel(state.selectedDestination, ShellTabLabelCasing.UPPERCASE),
                                    modifier = Modifier.weight(1f),
                                )
                                PipBoyLinkGaugeCell(
                                    statusLabel = presence.status.label.uppercase(),
                                    modifier = Modifier.weight(1.15f),
                                )
                                PipBoyTelemetryCell(
                                    label = "L$",
                                    value = state.balance.removePrefix("L$").trim().ifBlank { "—" },
                                    modifier = Modifier.weight(0.9f),
                                )
                                PipBoyTelemetryCell(
                                    label = "CRT",
                                    value = if (crtEnabled) "ON" else "OFF",
                                    modifier = Modifier.weight(0.75f),
                                )
                            }
                        }
                    }
                },
                content = content,
            )
        }
        CrtScanlineOverlay(enabled = crtEnabled)
    }
}

@Composable
private fun PipBoyTelemetryCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val cellShape = RoundedCornerShape(LocalLinkpointLayout.current.cornerSmall)
    Row(
        modifier = modifier
            .background(cs.primaryContainer.copy(alpha = 0.28f), cellShape)
            .border(1.dp, cs.outlineVariant, cellShape)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = cs.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PipBoyLinkGaugeCell(
    statusLabel: String,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val cellShape = RoundedCornerShape(LocalLinkpointLayout.current.cornerSmall)
    val filledBars = if (statusLabel.contains("AWAY") || statusLabel.contains("BUSY")) 5 else 8
    Column(
        modifier = modifier
            .background(cs.primaryContainer.copy(alpha = 0.28f), cellShape)
            .border(1.dp, cs.outlineVariant, cellShape)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.shell_design_pack_link),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = cs.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            for (i in 0 until 8) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(4.dp)
                        .background(
                            if (i < filledBars) cs.primary else cs.primary.copy(alpha = 0.18f),
                        ),
                )
            }
        }
    }
}

/**
 * 10. Stargate Command: angular tactical shell crowned by a 7-chevron telemetry strip
 * with active chevron lock indicator and geometric bottom/side navigation.
 */
@Composable
internal fun StargateCommandShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val activeChevronIndex = state.selectedDestination.ordinal % 7

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_stargate_root"),
    ) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 96.dp,
                modifier = Modifier
                    .fillMaxHeight()
                    .background(cs.surfaceContainerLow)
                    .testTag("shell_stargate_rail"),
                contentPadding = PaddingValues(vertical = 8.dp, horizontal = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.shell_design_pack_sgc),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp,
                    color = cs.primary,
                )
                HorizontalDivider(color = cs.primary.copy(alpha = 0.55f))
                NavDestination.ALL_ITEMS.forEach { dest ->
                    val active = state.isDestinationActive(dest)
                    val chamferShape = ChamferedCornerShape(6.dp)
                    ShellTabSurface(
                        selected = active,
                        shape = chamferShape,
                        color = if (active) cs.primaryContainer.copy(alpha = 0.72f) else cs.surfaceContainer,
                        border = BorderStroke(
                            width = if (active) 1.5.dp else 1.dp,
                            color = if (active) cs.primary else cs.outlineVariant.copy(alpha = 0.6f),
                        ),
                        onClick = { state.onSelectDestination(dest) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .testTag("nav_tab_${dest.testTagKey}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp),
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
                                text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE, useRailLabel = true),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) cs.primary else cs.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                softWrap = true,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            VerticalDivider(thickness = 1.25.dp, color = cs.primary.copy(alpha = 0.45f))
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
                    // 7-chevron telemetry strip + technical coordinate lock readout
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StargateChevronStrip(
                            activeChevron = activeChevronIndex,
                            modifier = Modifier
                                .weight(1f)
                                .height(10.dp),
                        )
                        Text(
                            text = stringResource(R.string.shell_design_pack_chv_0_locked, activeChevronIndex + 1),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            color = cs.primary,
                            maxLines = 1,
                        )
                    }
                    ShellHeaderRow(
                        state = state,
                        subtitleText = if (state.subtitle.isNotBlank()) {
                            stringResource(R.string.shell_design_pack_chevron, activeChevronIndex + 1, state.subtitle.uppercase())
                        } else {
                            ""
                        },
                        titleStyle = MaterialTheme.typography.titleMedium,
                        titleColor = cs.primary,
                        titleFontWeight = FontWeight.Bold,
                        titleLetterSpacing = 1.4.sp,
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 6.dp),
                    )
                    HorizontalDivider(thickness = 1.25.dp, color = cs.primary.copy(alpha = 0.55f))
                }
            },
            bottomBar = {
                Surface(
                    color = cs.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("shell_stargate_dock"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding(),
                    ) {
                        HorizontalDivider(thickness = 1.25.dp, color = cs.primary.copy(alpha = 0.5f))
                        AdaptiveCompactNavBar(
                            items = NavDestination.COMPACT_ITEMS,
                            selectedItem = state.selectedDestination.compactSelection(),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            scrollHorizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) { dest, itemModifier, isScrollable ->
                            val active = state.selectedDestination.compactSelection() == dest
                            val tabShape = ChamferedCornerShape(5.dp)
                            Box(
                                modifier = itemModifier
                                    .defaultMinSize(minHeight = 52.dp)
                                    .clip(tabShape)
                                    .background(if (active) cs.primaryContainer.copy(alpha = 0.65f) else Color.Transparent)
                                    .border(
                                        width = if (active) 1.25.dp else 0.75.dp,
                                        color = if (active) cs.primary else cs.outlineVariant.copy(alpha = 0.4f),
                                        shape = tabShape,
                                    )
                                    .shellTabSelectable(
                                        selected = active,
                                        shape = tabShape,
                                        onClick = { state.onSelectDestination(dest) },
                                    )
                                    .padding(vertical = 6.dp, horizontal = if (isScrollable) 10.dp else 2.dp)
                                    .testTag("nav_tab_${dest.testTagKey}"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(if (active) 18.dp else 8.dp)
                                            .height(2.5.dp)
                                            .background(if (active) cs.primary else cs.outlineVariant.copy(alpha = 0.45f)),
                                    )
                                    ShellBadgedTabIcon(
                                        destination = dest,
                                        badgeCount = state.badgeCount(dest),
                                        tint = if (active) cs.primary else cs.onSurfaceVariant,
                                        iconSize = 18.dp,
                                        active = active,
                                    )
                                    Text(
                                        text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                        color = if (active) cs.primary else cs.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = !isScrollable,
                                        overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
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

@Composable
private fun StargateChevronStrip(
    activeChevron: Int,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Canvas(modifier = modifier) {
        val count = 7
        val gap = 6.dp.toPx()
        val segWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(8f)
        for (i in 0 until count) {
            val left = i * (segWidth + gap)
            val isLocked = i == activeChevron
            val isEngaged = i < activeChevron
            val color = when {
                isLocked -> cs.primary
                isEngaged -> cs.secondary.copy(alpha = 0.7f)
                else -> cs.outlineVariant.copy(alpha = 0.45f)
            }
            val tip = 4.dp.toPx().coerceAtMost(segWidth * 0.25f)
            val path = Path().apply {
                moveTo(left + tip, 0f)
                lineTo(left + segWidth - tip, 0f)
                lineTo(left + segWidth, size.height)
                lineTo(left, size.height)
                close()
            }
            drawPath(path = path, color = color)
        }
    }
}

/**
 * 11. Liquid Glass: luminous floating frosted capsule canopy & bottom navigation island
 * backed by AGSL Fresnel refraction shaders on API 33+ (with smooth specular glass fallback
 * on API 26–32 and full support for the user's Glass Effects toggle).
 */
@Composable
internal fun LiquidGlassShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val glassContainerShape = RoundedCornerShape(layout.cornerLarge)
    val pillShape = RoundedCornerShape(layout.cornerMedium)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_liquid_glass_root"),
    ) {
        if (state.isWide) {
            Box(
                modifier = Modifier
                    .safeStartRailPadding()
                    .padding(start = 10.dp, top = 10.dp, bottom = 10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(rememberAdaptiveRailWidth(84.dp))
                        .fillMaxHeight()
                        .themedLiquidGlass(
                            cornerRadius = layout.cornerLarge,
                            alpha = 0.78f,
                            refractionStrength = 1.0f,
                        )
                        .border(1.dp, cs.outlineVariant, glassContainerShape)
                        .testTag("shell_liquid_glass_rail"),
                ) {
                    ScrollableShellRail(
                        modifier = Modifier.fillMaxSize(),
                        applySystemBarPadding = false,
                        contentPadding = PaddingValues(vertical = 12.dp, horizontal = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        NavDestination.ALL_ITEMS.forEach { dest ->
                            val active = state.isDestinationActive(dest)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 52.dp)
                                    .then(
                                        if (active) {
                                            Modifier
                                                .clip(pillShape)
                                                .background(cs.primaryContainer.copy(alpha = 0.85f))
                                                .border(
                                                    1.dp,
                                                    cs.outlineVariant,
                                                    pillShape,
                                                )
                                        } else {
                                            Modifier.clip(pillShape)
                                        },
                                    )
                                    .shellTabSelectable(
                                        selected = active,
                                        shape = pillShape,
                                        onClick = { state.onSelectDestination(dest) },
                                    )
                                    .padding(vertical = 6.dp, horizontal = 4.dp)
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
        }

        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                ShellTopBarFrame(host = state.host) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .themedLiquidGlass(
                                    cornerRadius = layout.cornerLarge,
                                    alpha = 0.80f,
                                    refractionStrength = 1.0f,
                                )
                                .border(1.dp, cs.outlineVariant, glassContainerShape)
                                .testTag("shell_liquid_glass_topbar"),
                        ) {
                            ShellHeaderRow(
                                state = state,
                                titleStyle = MaterialTheme.typography.titleMedium,
                                titleColor = cs.onSurface,
                                titleFontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            )
                        }
                    }
                }
            },
            bottomBar = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("shell_liquid_glass_dock"),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .themedLiquidGlass(
                                cornerRadius = layout.cornerLarge,
                                alpha = 0.82f,
                                refractionStrength = 1.1f,
                            )
                            .border(1.dp, cs.outlineVariant, glassContainerShape),
                    ) {
                        AdaptiveCompactNavBar(
                            items = NavDestination.COMPACT_ITEMS,
                            selectedItem = state.selectedDestination.compactSelection(),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            scrollHorizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) { dest, itemModifier, isScrollable ->
                            val active = state.selectedDestination.compactSelection() == dest
                            Column(
                                modifier = itemModifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .then(
                                        if (active) {
                                            Modifier
                                                .clip(pillShape)
                                                .background(cs.primaryContainer.copy(alpha = 0.85f))
                                                .border(
                                                    1.dp,
                                                    cs.outlineVariant,
                                                    pillShape,
                                                )
                                        } else {
                                            Modifier.clip(pillShape)
                                        },
                                    )
                                    .shellTabSelectable(
                                        selected = active,
                                        shape = pillShape,
                                        onClick = { state.onSelectDestination(dest) },
                                    )
                                    .padding(vertical = 6.dp, horizontal = if (isScrollable) 10.dp else 2.dp)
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
 * 12. Material 3 Expressive: bold tactile M3 NavigationBar/Rail with oversized pill
 * active indicators, expressive typography, and sculpted tonal surface contrast.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun M3ExpressiveShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val look = LocalLinkpointLook.current
    val tabShape = RoundedCornerShape(layout.cornerMedium)
    val bodySheetShape = RoundedCornerShape(topStart = layout.cornerLarge, topEnd = layout.cornerLarge)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.surfaceContainerLow)
            .testTag("shell_m3_expressive_root"),
    ) {
        if (state.isWide) {
            NavigationRail(
                containerColor = cs.surfaceContainer,
                contentColor = cs.onSurface,
                windowInsets = safeAreaChromeInsets().only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
                modifier = Modifier.testTag("shell_m3_expressive_rail"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(8.dp))
                    NavDestination.ALL_ITEMS.forEach { dest ->
                        val active = state.isDestinationActive(dest)
                        val interactionSource = remember { MutableInteractionSource() }
                        NavigationRailItem(
                            selected = active,
                            onClick = { state.onSelectDestination(dest) },
                            icon = {
                                ShellBadgedTabIcon(
                                    destination = dest,
                                    badgeCount = state.badgeCount(dest),
                                    tint = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                    iconSize = 24.dp,
                                    active = active,
                                )
                            },
                            label = {
                                Text(
                                    text = localizedTabLabel(dest, useRailLabel = true),
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                    softWrap = true,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = cs.onPrimaryContainer,
                                selectedTextColor = cs.primary,
                                indicatorColor = cs.primaryContainer,
                                unselectedIconColor = cs.onSurfaceVariant,
                                unselectedTextColor = cs.onSurfaceVariant,
                            ),
                            interactionSource = interactionSource,
                            modifier = Modifier
                                .shellTabFocusRing(interactionSource, tabShape)
                                .testTag("nav_tab_${dest.testTagKey}"),
                        )
                    }
                }
            }
        }

        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.surfaceContainerLow,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    modifier = Modifier.background(cs.surfaceContainerLow),
                ) {
                    TopAppBar(
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = cs.surfaceContainerLow,
                            titleContentColor = cs.onSurface,
                        ),
                        title = {
                            Column {
                                ShellTitleHeading(
                                    text = state.title,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                )
                                if (state.subtitle.isNotBlank()) {
                                    Text(
                                        text = state.subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.primary,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        },
                        actions = {
                            HeaderActionIcons(state)
                        },
                    )
                }
            },
            bottomBar = {
                if (rememberShouldScrollCompactNavBar()) {
                    Surface(
                        color = cs.surfaceContainerHigh,
                        tonalElevation = 4.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("shell_m3_expressive_dock"),
                    ) {
                        AdaptiveCompactNavBar(
                            items = NavDestination.COMPACT_ITEMS,
                            selectedItem = state.selectedDestination.compactSelection(),
                            forceScroll = true,
                            modifier = Modifier.navigationBarsPadding(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            scrollHorizontalArrangement = Arrangement.spacedBy(6.dp),
                            minScrollItemWidth = 64.dp,
                        ) { dest, itemModifier, _ ->
                            val active = state.selectedDestination.compactSelection() == dest
                            Column(
                                modifier = itemModifier
                                    .defaultMinSize(minWidth = 64.dp, minHeight = 52.dp)
                                    .clip(tabShape)
                                    .shellTabSelectable(
                                        selected = active,
                                        shape = tabShape,
                                        onClick = { state.onSelectDestination(dest) },
                                    )
                                    .semantics { selected = active }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                    .testTag("nav_tab_${dest.testTagKey}"),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(look.navIndicatorShape)
                                        .background(if (active) cs.primaryContainer else Color.Transparent)
                                        .padding(horizontal = 14.dp, vertical = 4.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    ShellBadgedTabIcon(
                                        destination = dest,
                                        badgeCount = state.badgeCount(dest),
                                        tint = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                        iconSize = 24.dp,
                                        active = active,
                                    )
                                }
                                Text(
                                    text = localizedTabLabel(dest),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) cs.primary else cs.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                } else {
                    NavigationBar(
                        containerColor = cs.surfaceContainerHigh,
                        tonalElevation = 4.dp,
                        modifier = Modifier.testTag("shell_m3_expressive_dock"),
                    ) {
                        NavDestination.COMPACT_ITEMS.forEach { dest ->
                            val active = state.selectedDestination.compactSelection() == dest
                            val interactionSource = remember { MutableInteractionSource() }
                            NavigationBarItem(
                                selected = active,
                                onClick = { state.onSelectDestination(dest) },
                                icon = {
                                    ShellBadgedTabIcon(
                                        destination = dest,
                                        badgeCount = state.badgeCount(dest),
                                        tint = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                        iconSize = 24.dp,
                                        active = active,
                                    )
                                },
                                label = {
                                    Text(
                                        text = localizedTabLabel(dest),
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = cs.onPrimaryContainer,
                                    selectedTextColor = cs.primary,
                                    indicatorColor = cs.primaryContainer,
                                    unselectedIconColor = cs.onSurfaceVariant,
                                    unselectedTextColor = cs.onSurfaceVariant,
                                ),
                                interactionSource = interactionSource,
                                modifier = Modifier
                                    .shellTabFocusRing(interactionSource, tabShape)
                                    .semantics { selected = active }
                                    .testTag("nav_tab_${dest.testTagKey}"),
                            )
                        }
                    }
                }
            },
            bodyWrapper = { pad, body ->
                Surface(
                    shape = bodySheetShape,
                    color = cs.background,
                    modifier = Modifier.keyboardSafeScaffoldBody(pad),
                ) {
                    body()
                }
            },
            content = content,
        )
    }
}
