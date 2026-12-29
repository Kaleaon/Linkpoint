package app.linkpoint.viewer.ui.components

import android.annotation.SuppressLint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.CardStyle
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.HeadStyle
import app.linkpoint.viewer.theme.LayoutPack
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointColors
import app.linkpoint.viewer.theme.LocalFocusRingShape
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.LocalLinkpointMotion
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.ResolvedLook
import app.linkpoint.viewer.theme.ShadowPolicy
import app.linkpoint.viewer.theme.SurfaceTreatment
import app.linkpoint.viewer.theme.linkpointFocusRingIndicator

/**
 * Computes a WCAG 2.2 AA (>= 4.5:1) foreground color on top of an active [accent] fill
 * (shared by [ThemedHudChip] and [ThemedToolPanel] sweep headers), preferring the matched
 * semantic on-colour for both Material [ColorScheme] and [LinkpointColors] accent slots.
 */
internal fun activeAccentForeground(
    accent: Color,
    colorScheme: ColorScheme,
    extra: LinkpointColors? = null,
): Color {
    val preferred = when {
        accent == colorScheme.primary -> colorScheme.onPrimary
        accent == colorScheme.secondary -> colorScheme.onSecondary
        accent == colorScheme.tertiary -> colorScheme.onTertiary
        accent == colorScheme.error -> colorScheme.onError
        extra != null && accent == extra.ok -> extra.onOk
        extra != null && accent == extra.warn -> extra.onWarn
        extra != null && accent == extra.info -> extra.onInfo
        extra != null && accent == extra.badge -> extra.onBadge
        else -> colorScheme.onPrimary
    }
    return ColorContrast.bestOnColor(
        container = accent,
        preferred = preferred,
        alternate = colorScheme.onSurface,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
}

/**
 * Computes the header title/icon foreground and effective header container background for
 * [ThemedToolPanel] across all 17 layout packs by delegating to [LookResolver.headerColorsFor].
 */
internal fun panelHeaderColors(
    navChrome: NavChrome,
    accentColor: Color,
    colorScheme: ColorScheme,
    extra: LinkpointColors? = null,
): Pair<Color, Color> {
    val pack = LayoutPacks.ALL.firstOrNull { it.navChrome == navChrome } ?: LayoutPacks.DEFAULT
    return LookResolver.headerColorsFor(pack, accentColor, colorScheme, extra)
}

internal enum class PanelSpineStyle { NONE, LCARS_ELBOW, ART_DECO_RULE }

internal enum class PanelLeadingBadge {
    NONE,
    ORBITAL_DOT,
    STARGATE_CHEVRON,
    WINAMP_BAR,
    MAC_AQUA_TRAFFIC_LIGHTS,
    M3_PILL,
    PSP_DOT,
}

internal enum class PanelDividerStyle { NONE, SINGLE, DOUBLE_EDITORIAL }

internal enum class PanelSubtitlePlacement { IN_HEADER, BELOW_HEADER }

internal enum class PanelCloseStyle { ICON_BUTTON, BEVELED_SQUARE }

internal data class ChromeElevation(
    val tonal: Dp,
    val shadow: Dp,
)

/**
 * Resolves surface tonal and drop-shadow elevation from a canonical [ShadowPolicy]:
 * - [ShadowPolicy.NONE]: flat chrome with zero tonal/drop shadow.
 * - [ShadowPolicy.BEVEL]: zero tonal tint with a crisp offset shadow paired with a raised 3D bevel frame.
 * - [ShadowPolicy.ELEVATED]: layered tonal and drop-shadow elevation.
 */
internal fun chromeElevationFor(
    shadowPolicy: ShadowPolicy,
    elevatedShadow: Dp,
    bevelShadow: Dp,
    isTransparentSurface: Boolean = false,
): ChromeElevation {
    val base = when (shadowPolicy) {
        ShadowPolicy.NONE -> ChromeElevation(tonal = 0.dp, shadow = 0.dp)
        ShadowPolicy.BEVEL -> ChromeElevation(tonal = 0.dp, shadow = bevelShadow)
        ShadowPolicy.ELEVATED -> ChromeElevation(tonal = 6.dp, shadow = elevatedShadow)
    }
    return if (isTransparentSurface) base.copy(shadow = 0.dp) else base
}

/**
 * Resolved per-[NavChrome] visual tokens for [ThemedToolPanel], mirroring the
 * single-skeleton token pattern of [ThemedHudChip] across all 17 layout packs.
 */
internal data class PanelChromeStyle(
    val shape: Shape,
    val containerColor: Color,
    val border: BorderStroke?,
    val shadowPolicy: ShadowPolicy,
    val elevatedChrome: Boolean,
    val outerPadding: Dp = 0.dp,
    val topStripHeight: Dp = 0.dp,
    val spine: PanelSpineStyle = PanelSpineStyle.NONE,
    val leadingBadge: PanelLeadingBadge = PanelLeadingBadge.NONE,
    val headerBackground: Color = Color.Transparent,
    val useMacAquaPinstripeHeader: Boolean = false,
    val headerPadding: PaddingValues,
    val headerSpacing: Dp = 0.dp,
    val titleStyle: TextStyle,
    val titleColor: Color,
    val formatTitle: (String) -> String = { it },
    val subtitlePlacement: PanelSubtitlePlacement = PanelSubtitlePlacement.IN_HEADER,
    val subtitleStyle: TextStyle,
    val subtitleColor: Color,
    val formatSubtitle: (String) -> String = { it },
    val subtitleSingleLine: Boolean = false,
    val subtitleBelowPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
    val divider: PanelDividerStyle = PanelDividerStyle.SINGLE,
    val dividerThickness: Dp = 1.dp,
    val dividerColor: Color = Color.Transparent,
    val closeStyle: PanelCloseStyle = PanelCloseStyle.ICON_BUTTON,
    val closeIconTint: Color,
    val closeIconSize: Dp? = null,
    val bodyPadding: PaddingValues,
    val bodySpacing: Dp,
)

internal fun resolveLookOrDefault(
    pack: LayoutPack,
    colorScheme: ColorScheme,
    extra: LinkpointColors?,
    resolvedLook: ResolvedLook?,
): ResolvedLook = resolvedLook ?: LookResolver.resolve(
    layout = pack,
    colorScheme = colorScheme,
    extra = extra ?: LinkpointColors(
        ok = colorScheme.primary,
        warn = colorScheme.tertiary,
        info = colorScheme.secondary,
        sky1 = colorScheme.primary,
        sky2 = colorScheme.secondary,
        ground = colorScheme.surface,
        ground2 = colorScheme.background,
        badge = colorScheme.primary,
        onBadge = colorScheme.onPrimary,
    ),
)

internal fun panelChromeStyle(
    pack: LayoutPack,
    accentColor: Color,
    colorScheme: ColorScheme,
    typography: Typography,
    extra: LinkpointColors? = null,
    resolvedLook: ResolvedLook? = null,
): PanelChromeStyle {
    val look = pack.look
    val resolved = resolveLookOrDefault(pack, colorScheme, extra, resolvedLook)
    val (headerFg, _) = LookResolver.headerColorsFor(pack, accentColor, colorScheme, extra)

    val shape: Shape = resolved.panelShape
    val containerColor = resolveChromeSurfaceContainerColor(
        pack = pack,
        fallbackContainerColor = resolved.panelSurface,
    )
    val border: BorderStroke? = when {
        pack.navChrome == NavChrome.WINAMP_CLASSIC ||
            pack.navChrome == NavChrome.WIN95_CLASSIC -> null

        pack.navChrome == NavChrome.LIQUID_GLASS || look.card == CardStyle.FROSTED ->
            BorderStroke(1.dp, colorScheme.outlineVariant)

        (look.card == CardStyle.BOX || look.card == CardStyle.CRT) && pack.uppercaseHeaders ->
            BorderStroke(pack.borderWidth.coerceAtLeast(1.dp), accentColor.copy(alpha = 0.78f))

        look.card == CardStyle.CHAMFER -> BorderStroke(1.25.dp, accentColor.copy(alpha = 0.65f))

        look.card == CardStyle.BEVEL || look.card == CardStyle.GLOSS -> resolved.panelBorder

        else -> resolved.panelBorder
    }
    val shadowPolicy = resolved.shadowPolicy
    val elevatedChrome = resolved.elevatedChrome

    // Structural pack-specific decorators kept as compact slots rather than per-screen switches
    val isBeveled = pack.navChrome == NavChrome.WINAMP_CLASSIC || pack.navChrome == NavChrome.WIN95_CLASSIC
    val spine = when {
        look.card == CardStyle.CAP -> PanelSpineStyle.LCARS_ELBOW
        pack.navChrome == NavChrome.LEFT_RAIL -> PanelSpineStyle.ART_DECO_RULE
        else -> PanelSpineStyle.NONE
    }
    val leadingBadge = when (pack.navChrome) {
        NavChrome.ORBITAL_HUD -> PanelLeadingBadge.ORBITAL_DOT
        NavChrome.STARGATE_COMMAND -> PanelLeadingBadge.STARGATE_CHEVRON
        NavChrome.WINAMP_CLASSIC -> PanelLeadingBadge.WINAMP_BAR
        NavChrome.MAC_AQUA -> PanelLeadingBadge.MAC_AQUA_TRAFFIC_LIGHTS
        NavChrome.M3_EXPRESSIVE -> PanelLeadingBadge.M3_PILL
        NavChrome.PSP_XMB -> PanelLeadingBadge.PSP_DOT
        else -> PanelLeadingBadge.NONE
    }
    val topStripHeight = when (pack.navChrome) {
        NavChrome.TOP_PIVOT -> 4.dp
        NavChrome.PIP_BOY -> 2.dp
        else -> 0.dp
    }
    val closeStyle = if (isBeveled) PanelCloseStyle.BEVELED_SQUARE else PanelCloseStyle.ICON_BUTTON
    val closeIconSize: Dp? = when {
        isBeveled -> 13.dp

        look.card in setOf(CardStyle.CAP, CardStyle.BOX, CardStyle.CRT, CardStyle.RULE, CardStyle.CHAMFER) ||
            pack.navChrome == NavChrome.MAC_AQUA -> 18.dp

        else -> null
    }
    val divider = when {
        look.head == HeadStyle.EDITORIAL -> PanelDividerStyle.DOUBLE_EDITORIAL
        look.head == HeadStyle.SWEEP && look.card != CardStyle.CHAMFER -> PanelDividerStyle.NONE
        look.head == HeadStyle.TITLEBAR -> PanelDividerStyle.NONE
        look.card == CardStyle.FLAT -> PanelDividerStyle.NONE
        else -> PanelDividerStyle.SINGLE
    }
    val subtitlePlacement = when {
        look.card == CardStyle.CAP || pack.navChrome == NavChrome.WINAMP_CLASSIC -> PanelSubtitlePlacement.BELOW_HEADER
        (look.card == CardStyle.BOX || look.card == CardStyle.CRT) && pack.uppercaseHeaders -> PanelSubtitlePlacement.BELOW_HEADER
        else -> PanelSubtitlePlacement.IN_HEADER
    }
    val headerBackground = when {
        (look.head == HeadStyle.SWEEP && look.card != CardStyle.CHAMFER) ||
            look.head == HeadStyle.TITLEBAR -> accentColor

        look.card == CardStyle.CHAMFER -> accentColor.copy(alpha = 0.14f)

        (look.card == CardStyle.BOX || look.card == CardStyle.CRT) && pack.uppercaseHeaders && !isBeveled -> accentColor.copy(alpha = 0.14f)

        pack.navChrome == NavChrome.WINAMP_CLASSIC -> colorScheme.surfaceContainerHighest

        pack.navChrome == NavChrome.ORBITAL_HUD -> accentColor.copy(alpha = 0.10f)

        else -> Color.Transparent
    }
    val titleStyle = when (look.head) {
        HeadStyle.SWEEP -> typography.labelLarge.copy(
            letterSpacing = if (look.card == CardStyle.CAP) 1.6.sp else pack.headerLetterSpacing.sp,
            fontWeight = FontWeight.Bold,
        )

        HeadStyle.TITLEBAR -> typography.labelLarge.copy(
            fontWeight = FontWeight.Bold,
            letterSpacing = pack.headerLetterSpacing.sp,
        )

        HeadStyle.PIVOT -> if (look.card == CardStyle.FLAT) {
            typography.headlineSmall.copy(fontWeight = FontWeight.Light)
        } else {
            typography.titleMedium
        }

        HeadStyle.EDITORIAL -> typography.titleLarge

        HeadStyle.RULE -> typography.labelLarge.copy(letterSpacing = 1.5.sp)

        HeadStyle.STACK -> when {
            pack.navChrome == NavChrome.WINAMP_CLASSIC -> typography.labelMedium.copy(fontWeight = FontWeight.Black, letterSpacing = 1.2.sp)

            (look.card == CardStyle.BOX || look.card == CardStyle.CRT) && pack.uppercaseHeaders ->
                typography.labelLarge.copy(letterSpacing = 1.1.sp)

            look.card == CardStyle.TONAL -> typography.titleMedium.copy(fontWeight = FontWeight.Bold)

            pack.navChrome == NavChrome.ORBITAL_HUD -> typography.titleSmall.copy(letterSpacing = 1.1.sp)

            pack.navChrome == NavChrome.COMPACT_DOCK || pack.navChrome == NavChrome.MAC_AQUA -> typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)

            else -> typography.titleMedium
        }
    }
    val formatTitle: (String) -> String = when {
        look.card == CardStyle.FLAT -> { s -> s.lowercase() }
        pack.navChrome == NavChrome.LEFT_RAIL -> { s -> "◆ ${s.uppercase()}" }
        (look.card == CardStyle.BOX || look.card == CardStyle.CRT) && pack.uppercaseHeaders && !isBeveled -> { s -> "[ ${s.uppercase()} ]" }
        pack.uppercaseHeaders -> { s -> s.uppercase() }
        else -> { s -> s }
    }
    val formatSubtitle: (String) -> String = when {
        (look.card == CardStyle.BOX || look.card == CardStyle.CRT) && pack.uppercaseHeaders && !isBeveled -> { s -> "// $s" }
        pack.uppercaseHeaders -> { s -> s.uppercase() }
        else -> { s -> s }
    }
    val subtitleColor = when {
        look.card == CardStyle.CAP || pack.navChrome == NavChrome.WINAMP_CLASSIC -> colorScheme.secondary

        look.card == CardStyle.FLAT -> ColorContrast.ensureMinContrast(accentColor, colorScheme.surface, ColorContrast.WCAG_AA_TEXT)

        look.head == HeadStyle.TITLEBAR -> headerFg

        pack.navChrome == NavChrome.ORBITAL_HUD -> {
            val orbitalHeaderBg = ColorContrast.blend(colorScheme.surfaceContainerHigh, accentColor, 0.10f)
            ColorContrast.ensureMinContrast(accentColor, orbitalHeaderBg, ColorContrast.WCAG_AA_TEXT)
        }

        else -> colorScheme.onSurfaceVariant
    }
    val closeIconTint = when {
        isBeveled -> colorScheme.onSurface

        look.head == HeadStyle.SWEEP || look.head == HeadStyle.TITLEBAR ||
            ((look.card == CardStyle.BOX || look.card == CardStyle.CRT) && pack.uppercaseHeaders) ||
            look.card == CardStyle.FLAT || look.head == HeadStyle.EDITORIAL -> headerFg

        pack.navChrome == NavChrome.ORBITAL_HUD -> subtitleColor

        else -> colorScheme.onSurfaceVariant
    }
    val bodyPad = pack.spacingUnit.coerceIn(8.dp, 16.dp)
    val bodyGap = resolved.look.gap.coerceIn(6.dp, 14.dp)
    val resolvedDivider = resolveThemedDividerStyle(
        look = resolved,
        style = when (divider) {
            PanelDividerStyle.DOUBLE_EDITORIAL -> ThemedDividerStyle.DOUBLE_EDITORIAL
            else -> ThemedDividerStyle.SINGLE
        },
        surfaceColor = containerColor,
    )

    return PanelChromeStyle(
        shape = shape,
        containerColor = containerColor,
        border = border,
        shadowPolicy = shadowPolicy,
        elevatedChrome = elevatedChrome,
        outerPadding = if (pack.navChrome == NavChrome.WIN95_CLASSIC) 3.dp else 0.dp,
        topStripHeight = topStripHeight,
        spine = spine,
        leadingBadge = leadingBadge,
        headerBackground = headerBackground,
        useMacAquaPinstripeHeader = pack.navChrome == NavChrome.MAC_AQUA,
        headerPadding = when {
            pack.navChrome == NavChrome.WIN95_CLASSIC -> PaddingValues(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)

            pack.navChrome == NavChrome.WINAMP_CLASSIC -> PaddingValues(horizontal = 8.dp, vertical = 5.dp)

            look.card == CardStyle.CAP -> PaddingValues(horizontal = 12.dp, vertical = 6.dp)

            look.card in setOf(
                CardStyle.SOFT,
                CardStyle.BEVEL,
                CardStyle.GLOSS,
                CardStyle.FROSTED,
                CardStyle.TONAL,
            ) || pack.navChrome == NavChrome.BOTTOM_DOCK ->
                PaddingValues(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp)

            else -> PaddingValues(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 6.dp)
        },
        headerSpacing = if (leadingBadge != PanelLeadingBadge.NONE || pack.navChrome == NavChrome.WIN95_CLASSIC) 8.dp else 0.dp,
        titleStyle = titleStyle,
        titleColor = headerFg,
        formatTitle = formatTitle,
        subtitlePlacement = subtitlePlacement,
        subtitleStyle = typography.labelSmall.copy(
            letterSpacing = if (look.card == CardStyle.CAP) 1.2.sp else typography.labelSmall.letterSpacing,
        ),
        subtitleColor = subtitleColor,
        formatSubtitle = formatSubtitle,
        subtitleSingleLine = pack.navChrome == NavChrome.WIN95_CLASSIC || pack.navChrome == NavChrome.MAC_AQUA,
        subtitleBelowPadding = PaddingValues(horizontal = bodyPad, vertical = 4.dp),
        divider = divider,
        dividerThickness = if (look.card == CardStyle.CHAMFER) 1.25.dp else resolvedDivider.thickness,
        dividerColor = resolvedDivider.color,
        closeStyle = closeStyle,
        closeIconTint = closeIconTint,
        closeIconSize = closeIconSize,
        bodyPadding = PaddingValues(bodyPad),
        bodySpacing = bodyGap,
    )
}

@Composable
internal fun ToolPanelCloseButton(
    onClose: () -> Unit,
    contentDescription: String,
    closeStyle: PanelCloseStyle,
    tint: Color,
    iconSize: Dp?,
    closeTestTag: String? = null,
    playInteractionSound: Boolean = true,
    closeEnabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val performUiAudio = rememberUiAudioPerformer()
    val effectiveTint = if (closeEnabled) tint else tint.copy(alpha = ThemedControlStateTokens.DISABLED_ALPHA)
    val handleClose = {
        if (closeEnabled) {
            if (playInteractionSound) {
                performUiAudio(UiInteractionSound.BUTTON_TAP)
            }
            onClose()
        }
    }
    val tagModifier = Modifier
        .testTag("tool_panel_close")
        .then(if (closeTestTag != null) Modifier.testTag(closeTestTag) else Modifier)
    when (closeStyle) {
        PanelCloseStyle.ICON_BUTTON -> ThemedIconButton(
            onClick = handleClose,
            enabled = closeEnabled,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .minimumInteractiveComponentSize()
                .then(tagModifier),
            playInteractionSound = false,
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = contentDescription,
                tint = effectiveTint,
                modifier = if (iconSize != null) Modifier.size(iconSize) else Modifier,
            )
        }

        PanelCloseStyle.BEVELED_SQUARE -> {
            val interactionSource = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .linkpointFocusRingIndicator(interactionSource, shape = RectangleShape)
                    .audioClickable(
                        interactionSource = interactionSource,
                        indication = ripple(bounded = false),
                        enabled = closeEnabled,
                        role = Role.Button,
                        sound = null,
                        onClick = handleClose,
                    )
                    .then(tagModifier),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .themedEnabledState(closeEnabled)
                        .bevel3DFrame(raised = true, thickness = 1.5.dp)
                        .background(cs.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = contentDescription,
                        tint = tint,
                        modifier = Modifier.size(iconSize ?: 13.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun PanelSpineDecoration(
    spine: PanelSpineStyle,
    accentColor: Color,
) {
    val cs = MaterialTheme.colorScheme
    when (spine) {
        PanelSpineStyle.NONE -> Unit

        PanelSpineStyle.LCARS_ELBOW -> Column(
            modifier = Modifier
                .width(14.dp)
                .fillMaxHeight()
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1.4f)
                    .clip(RoundedCornerShape(topStart = 20.dp))
                    .background(accentColor),
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(0.6f)
                    .background(cs.secondary),
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(0.8f)
                    .clip(RoundedCornerShape(bottomStart = 20.dp))
                    .background(cs.tertiary),
            )
        }

        PanelSpineStyle.ART_DECO_RULE -> Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(accentColor),
        )
    }
}

@Composable
internal fun PanelSpineContainer(
    spine: PanelSpineStyle,
    accentColor: Color,
    modifier: Modifier = Modifier,
    fillHeight: Boolean = false,
    content: @Composable (Modifier) -> Unit,
) {
    if (spine != PanelSpineStyle.NONE) {
        val spineRowModifier = if (fillHeight) {
            modifier.fillMaxSize()
        } else {
            modifier.fillMaxWidth().height(IntrinsicSize.Min)
        }
        Row(modifier = spineRowModifier) {
            PanelSpineDecoration(spine = spine, accentColor = accentColor)
            content(if (fillHeight) Modifier.weight(1f).fillMaxHeight() else Modifier.weight(1f))
        }
    } else {
        content(if (fillHeight) modifier.fillMaxSize() else modifier.fillMaxWidth())
    }
}

internal enum class ChromeSurfaceDecorationKind {
    FROSTED,
    GLOSS,
    BEVEL,
    STANDARD,
}

internal fun resolveChromeSurfaceDecorationKind(
    pack: LayoutPack,
    hasContainerColorOverride: Boolean = false,
): ChromeSurfaceDecorationKind = when (LookResolver.surfaceTreatmentFor(pack)) {
    SurfaceTreatment.FROSTED -> if (hasContainerColorOverride) {
        ChromeSurfaceDecorationKind.STANDARD
    } else {
        ChromeSurfaceDecorationKind.FROSTED
    }

    SurfaceTreatment.GLOSS -> ChromeSurfaceDecorationKind.GLOSS

    SurfaceTreatment.BEVEL -> ChromeSurfaceDecorationKind.BEVEL

    SurfaceTreatment.STANDARD -> ChromeSurfaceDecorationKind.STANDARD
}

/**
 * Returns `true` when [SurfaceTreatment] attaches an `onDrawBehind` shader (`FROSTED` or `GLOSS`)
 * that paints its own backdrop fill, requiring the outer `Surface` or `.background()` to remain
 * [Color.Transparent] with zero drop shadow so the shader is neither occluded nor bled through.
 */
internal fun SurfaceTreatment.usesShaderBackdrop(): Boolean = this == SurfaceTreatment.FROSTED || this == SurfaceTreatment.GLOSS

/**
 * Shared shader-backdrop policy for chrome surfaces decorated by [themedChromeSurfaceDecoration].
 * Keyed on [resolveChromeSurfaceDecorationKind] (which delegates to [LookResolver.surfaceTreatmentFor]),
 * returning `true` when an `onDrawBehind` shader owns the container fill.
 *
 * When [hasContainerColorOverride] is `true` on a [SurfaceTreatment.FROSTED] pack, the frosted
 * shader is disabled so the caller's opaque container color owns the fill (`false`).
 */
internal fun chromeSurfaceUsesShaderBackdrop(
    pack: LayoutPack,
    hasContainerColorOverride: Boolean = false,
): Boolean = when (resolveChromeSurfaceDecorationKind(pack, hasContainerColorOverride)) {
    ChromeSurfaceDecorationKind.FROSTED,
    ChromeSurfaceDecorationKind.GLOSS,
    -> true

    ChromeSurfaceDecorationKind.BEVEL,
    ChromeSurfaceDecorationKind.STANDARD,
    -> false
}

/**
 * Resolves the `Surface` container color for a chrome surface using [chromeSurfaceUsesShaderBackdrop],
 * returning [Color.Transparent] whenever an `onDrawBehind` shader owns the container fill and
 * falling back to [fallbackContainerColor] otherwise.
 */
internal fun resolveChromeSurfaceContainerColor(
    pack: LayoutPack,
    fallbackContainerColor: Color,
    hasContainerColorOverride: Boolean = false,
): Color = if (chromeSurfaceUsesShaderBackdrop(pack, hasContainerColorOverride)) {
    Color.Transparent
} else {
    fallbackContainerColor
}

internal fun Modifier.themedChromeSurfaceDecoration(
    pack: LayoutPack,
    accentColor: Color,
    colorScheme: ColorScheme,
    glassAlpha: Float = 0.82f,
    containerColorOverride: Color? = null,
    bottomCornerRadius: Dp? = null,
): Modifier {
    val treatmentModifier = when (LookResolver.surfaceTreatmentFor(pack)) {
        SurfaceTreatment.FROSTED -> if (containerColorOverride == null) {
            themedLiquidGlass(
                cornerRadius = pack.cornerLarge,
                alpha = glassAlpha,
                refractionStrength = 0.95f,
                bottomCornerRadius = bottomCornerRadius ?: pack.cornerLarge,
            )
        } else {
            this
        }

        SurfaceTreatment.GLOSS -> {
            val glossCornerRadius = if (pack.cornerLarge > 0.dp) pack.cornerLarge else 14.dp
            frutigerAeroGloss(
                cornerRadius = glossCornerRadius,
                tint = containerColorOverride ?: colorScheme.surfaceContainerHigh,
                bottomCornerRadius = bottomCornerRadius ?: glossCornerRadius,
            )
        }

        SurfaceTreatment.BEVEL -> bevel3DFrame(raised = true, thickness = 2.dp)

        SurfaceTreatment.STANDARD -> this
    }
    return if (pack.navChrome == NavChrome.PIP_BOY) {
        treatmentModifier.pipBoyCornerBrackets(color = accentColor)
    } else {
        treatmentModifier
    }
}

@Composable
internal fun PanelLeadingDecoration(
    badge: PanelLeadingBadge,
    accentColor: Color,
) {
    when (badge) {
        PanelLeadingBadge.NONE -> Unit

        PanelLeadingBadge.ORBITAL_DOT -> Box(
            Modifier
                .size(width = 10.dp, height = 10.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(accentColor),
        )

        PanelLeadingBadge.STARGATE_CHEVRON -> Box(
            Modifier
                .size(width = 14.dp, height = 6.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(accentColor),
        )

        PanelLeadingBadge.WINAMP_BAR -> Box(
            Modifier
                .width(12.dp)
                .height(4.dp)
                .background(accentColor.copy(alpha = 0.7f)),
        )

        PanelLeadingBadge.MAC_AQUA_TRAFFIC_LIGHTS -> MacAquaTrafficLights()

        PanelLeadingBadge.M3_PILL -> {
            Box(
                Modifier
                    .width(4.dp)
                    .height(22.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(accentColor),
            )
            Spacer(Modifier.width(10.dp))
        }

        PanelLeadingBadge.PSP_DOT -> {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(accentColor),
            )
            Spacer(Modifier.width(8.dp))
        }
    }
}

@Composable
internal fun PanelDividerRule(style: PanelChromeStyle) {
    when (style.divider) {
        PanelDividerStyle.NONE -> Unit

        PanelDividerStyle.SINGLE -> ThemedHorizontalDivider(
            thickness = style.dividerThickness,
            color = style.dividerColor,
        )

        PanelDividerStyle.DOUBLE_EDITORIAL -> ThemedHorizontalDivider(
            style = ThemedDividerStyle.DOUBLE_EDITORIAL,
        )
    }
}

/**
 * Optional ambient [FocusRequester] provided by a non-modal drawer host (such as `WorldScreen`)
 * so the outer [ThemedToolPanel] heading automatically receives initial focus on open, while
 * nested panels inside `content` reset it to `null` to avoid focus collisions.
 */
val LocalPanelHeaderFocusRequester = staticCompositionLocalOf<FocusRequester?> { null }

/**
 * Computes WCAG 2.2 AA (>= 4.5:1) content foreground and opaque reference background for
 * [ThemedHudSurface] across all 17 [LayoutPack] styles, supporting both default pack surfaces
 * and semantic container overrides (e.g. warning/error strips).
 */
internal fun hudSurfaceColors(
    pack: LayoutPack,
    accentColor: Color,
    colorScheme: ColorScheme,
    typography: Typography,
    extra: LinkpointColors? = null,
    containerColorOverride: Color? = null,
    contentColorOverride: Color? = null,
    resolvedLook: ResolvedLook? = null,
): Pair<Color, Color> {
    val resolved = resolveLookOrDefault(pack, colorScheme, extra, resolvedLook)
    val refBg = when {
        containerColorOverride != null -> containerColorOverride.copy(alpha = 1f)
        pack.navChrome == NavChrome.LCARS_SPLIT_FRAME -> colorScheme.background
        pack.navChrome == NavChrome.BOTTOM_TERMINAL || pack.navChrome == NavChrome.PIP_BOY -> colorScheme.background
        pack.navChrome == NavChrome.LIQUID_GLASS -> colorScheme.surfaceContainerHigh
        else -> resolved.panelSurface.copy(alpha = 1f)
    }
    val preferredFg = contentColorOverride ?: colorScheme.onSurface
    val fg = ColorContrast.bestOnColor(
        container = refBg,
        preferred = preferredFg,
        alternate = colorScheme.onSurface,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    return fg to refBg
}

/**
 * Compact theme-adapted HUD surface container for lightweight cards, telemetry strips, and
 * persistent viewport overlays that reuse [panelChromeStyle] tokens (shape, container color,
 * border, elevation, and pack decorators) without a full [ThemedToolPanel] header bar.
 */
@Composable
fun ThemedHudSurface(
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    containerColorOverride: Color? = null,
    contentColorOverride: Color? = null,
    borderOverride: BorderStroke? = null,
    showTopStrip: Boolean = false,
    content: @Composable () -> Unit,
) {
    val pack = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val resolvedLook = LocalLinkpointLook.current
    val style = panelChromeStyle(
        pack = pack,
        accentColor = accentColor,
        colorScheme = cs,
        typography = MaterialTheme.typography,
        extra = lp,
        resolvedLook = resolvedLook,
    )
    val (contentColor, _) = hudSurfaceColors(
        pack = pack,
        accentColor = accentColor,
        colorScheme = cs,
        typography = MaterialTheme.typography,
        extra = lp,
        containerColorOverride = containerColorOverride,
        contentColorOverride = contentColorOverride,
        resolvedLook = resolvedLook,
    )
    val effectiveContainerColor = resolveChromeSurfaceContainerColor(
        pack = pack,
        fallbackContainerColor = containerColorOverride ?: style.containerColor,
        hasContainerColorOverride = containerColorOverride != null,
    )
    val effectiveBorder = borderOverride ?: style.border
    val surfaceModifier = modifier.themedChromeSurfaceDecoration(
        pack = pack,
        accentColor = accentColor,
        colorScheme = cs,
        glassAlpha = 0.82f,
        containerColorOverride = containerColorOverride,
    )

    val elevation = chromeElevationFor(
        shadowPolicy = style.shadowPolicy,
        elevatedShadow = 8.dp,
        bevelShadow = 2.dp,
        isTransparentSurface = effectiveContainerColor == Color.Transparent,
    )

    Surface(
        modifier = surfaceModifier,
        shape = style.shape,
        color = effectiveContainerColor,
        contentColor = contentColor,
        border = effectiveBorder,
        tonalElevation = elevation.tonal,
        shadowElevation = elevation.shadow,
    ) {
        if (showTopStrip && style.topStripHeight > 0.dp) {
            Column {
                Box(Modifier.fillMaxWidth().height(style.topStripHeight).background(accentColor))
                content()
            }
        } else {
            content()
        }
    }
}

/**
 * Shared theme-aware tool chrome so every floating panel, drawer, sheet, pill, and HUD widget
 * adapts natively to all 17 Linkpoint Layout Packs and all Ktheme palettes without a single hardcoded color.
 */
@Composable
fun ThemedToolPanel(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    onClose: (() -> Unit)? = null,
    closeTestTag: String? = null,
    closeContentDescription: String? = null,
    closeEnabled: Boolean = true,
    showBody: Boolean = true,
    collapsible: Boolean = false,
    expanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null,
    collapseToggleTestTag: String? = null,
    headerActions: (@Composable () -> Unit)? = null,
    headerFocusRequester: FocusRequester? = LocalPanelHeaderFocusRequester.current,
    scrollableBody: Boolean = false,
    embeddedInSheet: Boolean = false,
    playCloseSound: Boolean = !embeddedInSheet && !LocalModalTransitionAudioActive.current,
    playToggleSound: Boolean = true,
    fillHeight: Boolean = false,
    bodyPaddingOverride: PaddingValues? = null,
    bodySpacingOverride: Dp? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pack = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val resolvedLook = LocalLinkpointLook.current
    val style = panelChromeStyle(
        pack = pack,
        accentColor = accentColor,
        colorScheme = cs,
        typography = MaterialTheme.typography,
        extra = lp,
        resolvedLook = resolvedLook,
    )
    val resolvedCloseContentDescription = closeContentDescription ?: stringResource(R.string.shell_chrome_close_named_cd, title)
    val effectiveShowBody = showBody && (!collapsible || expanded)
    val reducedMotion = rememberReducedMotionEnabled()
    val modalTransitionCloseAudio = LocalModalTransitionCloseAudio.current
    val resolvedOnClose: (() -> Unit)? = onClose?.let { closeCallback ->
        {
            if (closeEnabled) {
                modalTransitionCloseAudio?.invoke()
                closeCallback()
            }
        }
    }

    val baseSurfaceModifier = modifier.semantics { paneTitle = title }
    val surfaceModifier = baseSurfaceModifier.themedChromeSurfaceDecoration(
        pack = pack,
        accentColor = accentColor,
        colorScheme = cs,
        glassAlpha = 0.82f,
    )

    val panelColumn: @Composable (Modifier) -> Unit = { colModifier ->
        Column(
            modifier = colModifier.then(
                if (!embeddedInSheet && style.outerPadding > 0.dp) Modifier.padding(style.outerPadding) else Modifier,
            ),
        ) {
            PanelChromeHeader(
                title = title,
                style = style,
                accentColor = accentColor,
                titleModifier = Modifier.then(
                    if (headerFocusRequester != null) {
                        Modifier.linkpointFocusableHeader(headerFocusRequester)
                    } else {
                        Modifier.semantics { heading() }
                    },
                ),
                subtitle = subtitle,
                onClose = resolvedOnClose,
                closeTestTag = closeTestTag,
                closeContentDescription = resolvedCloseContentDescription,
                closeEnabled = closeEnabled,
                playCloseSound = playCloseSound,
                playToggleSound = playToggleSound,
                showDividerAndBelowSubtitle = effectiveShowBody,
                collapsible = collapsible,
                expanded = expanded,
                onToggleExpanded = onToggleExpanded,
                collapseToggleTestTag = collapseToggleTestTag,
                headerActions = headerActions,
            )
            val maxMeasure = resolvedLook.measure
            if (collapsible && !fillHeight) {
                val themeMotion = LocalLinkpointMotion.current
                val effectiveMotion = if (reducedMotion && !themeMotion.isMotionCollapsed) {
                    themeMotion.collapsed()
                } else {
                    themeMotion
                }
                AnimatedVisibility(
                    visible = effectiveShowBody,
                    enter = effectiveMotion.expandEnterTransition(),
                    exit = effectiveMotion.shrinkExitTransition(),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Column(
                            modifier = Modifier
                                .then(if (maxMeasure != null) Modifier.widthIn(max = maxMeasure) else Modifier)
                                .fillMaxWidth()
                                .then(
                                    if (scrollableBody) {
                                        Modifier.verticalScroll(rememberScrollState())
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(bodyPaddingOverride ?: style.bodyPadding),
                            verticalArrangement = Arrangement.spacedBy(bodySpacingOverride ?: style.bodySpacing),
                        ) {
                            CompositionLocalProvider(LocalPanelHeaderFocusRequester provides null) {
                                content()
                            }
                        }
                    }
                }
            } else if (effectiveShowBody) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            when {
                                fillHeight -> Modifier.weight(1f)
                                scrollableBody -> Modifier.weight(1f, fill = false)
                                else -> Modifier
                            },
                        ),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .then(if (maxMeasure != null) Modifier.widthIn(max = maxMeasure) else Modifier)
                            .fillMaxWidth()
                            .then(if (scrollableBody) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                            .padding(bodyPaddingOverride ?: style.bodyPadding),
                        verticalArrangement = Arrangement.spacedBy(bodySpacingOverride ?: style.bodySpacing),
                    ) {
                        CompositionLocalProvider(LocalPanelHeaderFocusRequester provides null) {
                            content()
                        }
                    }
                }
            }
        }
    }

    if (embeddedInSheet) {
        PanelSpineContainer(
            spine = style.spine,
            accentColor = accentColor,
            modifier = baseSurfaceModifier,
            fillHeight = fillHeight,
            content = panelColumn,
        )
    } else {
        val elevation = chromeElevationFor(
            shadowPolicy = style.shadowPolicy,
            elevatedShadow = 8.dp,
            bevelShadow = 2.dp,
            isTransparentSurface = style.containerColor == Color.Transparent,
        )
        Surface(
            modifier = surfaceModifier,
            shape = style.shape,
            color = style.containerColor,
            border = style.border,
            tonalElevation = elevation.tonal,
            shadowElevation = elevation.shadow,
        ) {
            PanelSpineContainer(
                spine = style.spine,
                accentColor = accentColor,
                fillHeight = fillHeight,
                content = panelColumn,
            )
        }
    }
}

@SuppressLint("ModifierParameter")
@Composable
internal fun PanelChromeHeader(
    title: String,
    style: PanelChromeStyle,
    accentColor: Color,
    modifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
    subtitle: String? = null,
    onClose: (() -> Unit)? = null,
    closeTestTag: String? = null,
    closeContentDescription: String = stringResource(R.string.shell_chrome_close_named_cd, title),
    closeEnabled: Boolean = true,
    playCloseSound: Boolean = true,
    playToggleSound: Boolean = true,
    showDividerAndBelowSubtitle: Boolean = true,
    collapsible: Boolean = false,
    expanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null,
    collapseToggleTestTag: String? = null,
    headerActions: (@Composable () -> Unit)? = null,
    topStripHeightOverride: Dp? = null,
    topStripTestTag: String? = null,
    leadingHeaderContent: (@Composable () -> Unit)? = null,
) {
    val isCollapsible = collapsible && onToggleExpanded != null
    val toggleLabel = if (isCollapsible) {
        if (expanded) {
            stringResource(R.string.settings_panel_collapse_cd, title)
        } else {
            stringResource(R.string.settings_panel_expand_cd, title)
        }
    } else {
        null
    }
    val toggleStateDesc = if (isCollapsible) {
        if (expanded) {
            stringResource(R.string.settings_panel_state_expanded)
        } else {
            stringResource(R.string.settings_panel_state_collapsed)
        }
    } else {
        null
    }
    val interactiveHeaderModifier = if (isCollapsible) {
        Modifier
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(
                role = Role.Button,
                onClickLabel = toggleLabel,
                sound = if (playToggleSound) {
                    if (!expanded) UiInteractionSound.TOGGLE_ON else UiInteractionSound.TOGGLE_OFF
                } else {
                    null
                },
                onClick = onToggleExpanded,
            )
            .semantics {
                stateDescription = toggleStateDesc.orEmpty()
            }
            .let { base ->
                if (collapseToggleTestTag != null) base.testTag(collapseToggleTestTag) else base
            }
    } else {
        Modifier
    }
    val effectiveTopStripHeight = topStripHeightOverride ?: style.topStripHeight
    if (effectiveTopStripHeight > 0.dp) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(effectiveTopStripHeight)
                .background(accentColor)
                .then(if (topStripTestTag != null) Modifier.testTag(topStripTestTag) else Modifier),
        )
    }
    val headerBgModifier = when {
        style.useMacAquaPinstripeHeader -> Modifier.macAquaPinstripe()
        style.headerBackground != Color.Transparent -> Modifier.background(style.headerBackground)
        else -> Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(headerBgModifier)
            .then(interactiveHeaderModifier)
            .padding(style.headerPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (style.headerSpacing > 0.dp) {
            Arrangement.spacedBy(style.headerSpacing)
        } else {
            Arrangement.Start
        },
    ) {
        if (leadingHeaderContent != null) {
            leadingHeaderContent()
        } else {
            PanelLeadingDecoration(
                badge = style.leadingBadge,
                accentColor = accentColor,
            )
        }
        val showSubtitleInHeader = !subtitle.isNullOrBlank() && (
            style.subtitlePlacement == PanelSubtitlePlacement.IN_HEADER ||
                (isCollapsible && !showDividerAndBelowSubtitle && style.subtitlePlacement == PanelSubtitlePlacement.BELOW_HEADER)
            )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = style.formatTitle(title),
                style = style.titleStyle,
                color = style.titleColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = titleModifier,
            )
            if (showSubtitleInHeader) {
                Text(
                    text = style.formatSubtitle(subtitle.orEmpty()),
                    style = style.subtitleStyle,
                    color = style.subtitleColor,
                    maxLines = if (style.subtitleSingleLine) 1 else Int.MAX_VALUE,
                    overflow = if (style.subtitleSingleLine) TextOverflow.Ellipsis else TextOverflow.Clip,
                )
            }
        }
        if (headerActions != null) {
            CompositionLocalProvider(LocalContentColor provides style.closeIconTint) {
                headerActions()
            }
        }
        if (isCollapsible) {
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = style.closeIconTint,
                modifier = Modifier.size(20.dp),
            )
        }
        if (onClose != null) {
            ToolPanelCloseButton(
                onClose = onClose,
                contentDescription = closeContentDescription,
                closeStyle = style.closeStyle,
                tint = style.closeIconTint,
                iconSize = style.closeIconSize,
                closeTestTag = closeTestTag,
                playInteractionSound = playCloseSound,
                closeEnabled = closeEnabled,
            )
        }
    }
    if (showDividerAndBelowSubtitle) {
        PanelDividerRule(style)
        if (!subtitle.isNullOrBlank() && style.subtitlePlacement == PanelSubtitlePlacement.BELOW_HEADER) {
            Text(
                text = style.formatSubtitle(subtitle),
                style = style.subtitleStyle,
                color = style.subtitleColor,
                modifier = Modifier.padding(style.subtitleBelowPadding),
            )
        }
    }
}

@Composable
fun ThemedToolPanelCollapseButton(
    collapsed: Boolean,
    onToggle: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
    playInteractionSound: Boolean = true,
    expandContentDescription: String = stringResource(R.string.world_tool_dock_expand),
    collapseContentDescription: String = stringResource(R.string.world_tool_dock_collapse),
) {
    val performUiAudio = rememberUiAudioPerformer()
    val stateLabel = stringResource(
        if (collapsed) {
            R.string.a11y_state_collapsed
        } else {
            R.string.a11y_state_expanded
        },
    )
    ThemedIconButton(
        onClick = {
            if (playInteractionSound) {
                LinkpointUiAudio.performToggle(performUiAudio, collapsed)
            }
            onToggle()
        },
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .testTag(testTag),
        playInteractionSound = false,
        stateDescription = stateLabel,
    ) {
        Icon(
            imageVector = if (collapsed) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            contentDescription = if (collapsed) {
                expandContentDescription
            } else {
                collapseContentDescription
            },
        )
    }
}

/**
 * Computes the foreground and opaque reference background for [ThemedHudChip] in both
 * active and inactive states across all 8 [NavChrome] styles.
 */
internal fun hudChipColors(
    active: Boolean,
    accent: Color,
    navChrome: NavChrome,
    colorScheme: ColorScheme,
    extra: LinkpointColors? = null,
): Pair<Color, Color> {
    if (active) {
        val bg = accent.copy(alpha = 1f)
        return activeAccentForeground(bg, colorScheme, extra) to bg
    }
    return when (navChrome) {
        NavChrome.LCARS_SPLIT_FRAME -> {
            val fg = ColorContrast.ensureMinContrast(accent, colorScheme.background, ColorContrast.WCAG_AA_TEXT)
            fg to colorScheme.background
        }

        NavChrome.BOTTOM_TERMINAL, NavChrome.PIP_BOY -> {
            val fg = ColorContrast.ensureMinContrast(accent, colorScheme.background, ColorContrast.WCAG_AA_TEXT)
            fg to colorScheme.background
        }

        NavChrome.STARGATE_COMMAND -> {
            val fg = ColorContrast.ensureMinContrast(colorScheme.onSurface, colorScheme.surfaceContainerLow, ColorContrast.WCAG_AA_TEXT)
            fg to colorScheme.surfaceContainerLow
        }

        else -> {
            val fg = ColorContrast.ensureMinContrast(colorScheme.onSurface, colorScheme.surfaceContainerHigh, ColorContrast.WCAG_AA_TEXT)
            fg to colorScheme.surfaceContainerHigh
        }
    }
}

/**
 * Computes the high-contrast border / accent-bar color for an active stateful [ThemedHudChip]
 * so the non-color active indicator (`2.dp` border on framed [NavChrome] packs or `3.dp` bottom
 * bar on [NavChrome.TOP_PIVOT]) meets WCAG contrast across every palette × layout pair.
 */
internal fun hudChipActiveBorderColor(
    accent: Color,
    navChrome: NavChrome,
    colorScheme: ColorScheme,
    extra: LinkpointColors? = null,
): Color {
    val bg = accent.copy(alpha = 1f)
    return activeAccentForeground(bg, colorScheme, extra)
}

/**
 * Returns the active visual cue thickness for a stateful [ThemedHudChip] under [navChrome]:
 * `3.dp` bottom bar for [NavChrome.TOP_PIVOT], `2.dp` active border for all framed packs.
 */
internal fun hudChipActiveCueThickness(navChrome: NavChrome): Dp = if (navChrome == NavChrome.TOP_PIVOT) 3.dp else 2.dp

/**
 * Computes the WCAG 2.2 SC 1.4.11 (>= 3.0:1) border color for [ThemedHudChip] across all
 * 17 [NavChrome] styles, including [NavChrome.TOP_PIVOT] and [NavChrome.LIQUID_GLASS].
 */
internal fun hudChipBorderColor(
    active: Boolean,
    accent: Color,
    navChrome: NavChrome,
    colorScheme: ColorScheme,
): Color = when (navChrome) {
    NavChrome.LCARS_SPLIT_FRAME -> accent
    NavChrome.LEFT_RAIL, NavChrome.BOTTOM_EDITORIAL -> colorScheme.outlineVariant
    else -> if (active) accent else colorScheme.outlineVariant
}

/**
 * Resolves a WCAG 2.2 SC 1.4.11 (>= 3.0:1) border color for floating 3D HUD icon buttons
 * (such as [WorldZenToggleButton]) built on [hudChipBorderColor], ensuring reliable edge
 * separation against both [colorScheme.surface] and matching bright/dark 3D scene backdrops.
 */
internal fun resolveHudFloatingButtonBorderColor(
    active: Boolean,
    accent: Color,
    navChrome: NavChrome,
    colorScheme: ColorScheme,
): Color {
    val baseBorder = hudChipBorderColor(
        active = active,
        accent = accent,
        navChrome = navChrome,
        colorScheme = colorScheme,
    )
    // Extreme scene backdrop for the contrast math only (pure white/black),
    // never a rendered UI color, so no theme token applies.
    val matchingExtremeBackdrop = if (ColorContrast.relativeLuminance(colorScheme.surface) >= 0.5) {
        Color(red = 1f, green = 1f, blue = 1f)
    } else {
        Color(red = 0f, green = 0f, blue = 0f)
    }
    return ColorContrast.ensureMinContrastAgainstBoth(
        fg = baseBorder,
        bg1 = colorScheme.surface,
        bg2 = matchingExtremeBackdrop,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )
}

/** Theme-adapted compact action pill/tile for the 3D HUD cockpit and toolbars. */
internal fun hudChipUsesShaderBackdrop(
    navChrome: NavChrome,
    isActive: Boolean,
): Boolean = when {
    navChrome == NavChrome.LIQUID_GLASS && !isActive -> true
    navChrome == NavChrome.FRUTIGER_AERO && !isActive -> true
    navChrome == NavChrome.MAC_AQUA && isActive -> true
    else -> false
}

internal fun hudChipBackgroundColor(
    navChrome: NavChrome,
    isActive: Boolean,
    enabled: Boolean,
    activeBaseBg: Color,
    resolvedLook: ResolvedLook,
    colorScheme: ColorScheme,
): Color {
    if (hudChipUsesShaderBackdrop(navChrome, isActive)) return Color.Transparent
    val bg = when {
        isActive -> activeBaseBg
        resolvedLook.look.card == CardStyle.CAP -> colorScheme.background.copy(alpha = 0.85f)
        else -> resolvedLook.chipInactiveContainer.copy(alpha = 0.88f)
    }
    return if (enabled || bg == Color.Transparent) bg else bg.copy(alpha = bg.alpha * 0.38f)
}

@Composable
fun ThemedHudChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    active: Boolean = false,
    accent: Color = MaterialTheme.colorScheme.primary,
    role: Role = Role.Button,
    selected: Boolean? = null,
    checked: Boolean? = null,
    enabled: Boolean = true,
    contentDescription: String? = null,
    stateDescription: String? = null,
    accessibilityLabel: String? = null,
    playInteractionSound: Boolean = true,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    val pack = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val resolvedLook = LocalLinkpointLook.current
    val isStateful = selected != null || checked != null || role == Role.Tab || role == Role.RadioButton
    val isActive = checked ?: selected ?: active
    val showStatefulActiveCue = isStateful && isActive
    val shape: Shape = resolvedLook.chipShape
    val (fg, baseBg) = hudChipColors(
        active = isActive,
        accent = accent,
        navChrome = pack.navChrome,
        colorScheme = cs,
        extra = lp,
    )
    val activeCueColor = hudChipActiveBorderColor(
        accent = accent,
        navChrome = pack.navChrome,
        colorScheme = cs,
        extra = lp,
    )
    val effectiveBg = hudChipBackgroundColor(
        navChrome = pack.navChrome,
        isActive = isActive,
        enabled = enabled,
        activeBaseBg = baseBg,
        resolvedLook = resolvedLook,
        colorScheme = cs,
    )
    val chipBorderColor = hudChipBorderColor(
        active = isActive,
        accent = accent,
        navChrome = pack.navChrome,
        colorScheme = cs,
    )
    val border = if (showStatefulActiveCue) {
        if (pack.navChrome == NavChrome.TOP_PIVOT) {
            BorderStroke(1.dp, chipBorderColor)
        } else {
            BorderStroke(hudChipActiveCueThickness(pack.navChrome), activeCueColor)
        }
    } else {
        when {
            pack.navChrome == NavChrome.WINAMP_CLASSIC ||
                pack.navChrome == NavChrome.WIN95_CLASSIC -> null

            resolvedLook.look.card == CardStyle.CAP -> BorderStroke(1.5.dp, chipBorderColor)

            else -> BorderStroke(resolvedLook.controlBorderWidth.coerceAtLeast(0.75.dp), chipBorderColor)
        }
    }
    val densityTokens = resolvedLook.densityTokens
    val effectiveBorderColor = if (showStatefulActiveCue && pack.navChrome != NavChrome.TOP_PIVOT) {
        activeCueColor
    } else {
        chipBorderColor
    }
    val effectiveBorder = if (enabled || border == null) {
        border
    } else {
        BorderStroke(
            width = border.width,
            color = effectiveBorderColor.copy(alpha = effectiveBorderColor.alpha * 0.38f),
        )
    }
    val topPivotBarModifier = if (showStatefulActiveCue && pack.navChrome == NavChrome.TOP_PIVOT) {
        val barHeight = hudChipActiveCueThickness(NavChrome.TOP_PIVOT)
        val barColor = if (enabled) activeCueColor else activeCueColor.copy(alpha = 0.38f)
        Modifier.drawWithContent {
            drawContent()
            val px = barHeight.toPx()
            drawRect(
                color = barColor,
                topLeft = Offset(0f, size.height - px),
                size = Size(size.width, px),
            )
        }
    } else {
        Modifier
    }
    val displayLabel = when {
        pack.navChrome == NavChrome.PIP_BOY && isActive -> "> ${label.uppercase()}"
        pack.uppercaseHeaders -> label.uppercase()
        else -> label
    }
    val performHaptic = rememberHapticPerformer()
    val performUiAudio = rememberUiAudioPerformer()
    val hapticClick = {
        if (enabled) {
            performHaptic(
                if (isStateful) {
                    HapticEffect.SELECTION_TICK
                } else {
                    HapticEffect.CHIP_TAP
                },
            )
            if (playInteractionSound) {
                when {
                    checked != null -> LinkpointUiAudio.performToggle(performUiAudio, !checked)
                    role == Role.Tab -> if (!isActive) performUiAudio(UiInteractionSound.TAB_SWITCH)
                    isStateful -> performUiAudio(UiInteractionSound.SELECTION_TICK)
                    else -> performUiAudio(UiInteractionSound.BUTTON_TAP)
                }
            }
            onClick()
        }
    }
    val interactionModifier = when {
        checked != null -> Modifier.audioToggleable(
            value = checked,
            enabled = enabled,
            role = if (role == Role.Button) Role.Checkbox else role,
            sound = { null },
            onValueChange = { hapticClick() },
        )

        selected != null || role == Role.Tab || role == Role.RadioButton -> Modifier.audioSelectable(
            selected = isActive,
            enabled = enabled,
            sound = null,
            onClick = hapticClick,
            role = role,
        )

        else -> Modifier.audioClickable(
            enabled = enabled,
            sound = null,
            onClick = hapticClick,
            role = role,
        )
    }
    val effectiveContentDescription = contentDescription ?: accessibilityLabel?.takeIf { it.isNotBlank() }
    val semanticsModifier = if (effectiveContentDescription != null || stateDescription != null) {
        Modifier.semantics(mergeDescendants = true) {
            if (effectiveContentDescription != null) this.contentDescription = effectiveContentDescription
            if (stateDescription != null) this.stateDescription = stateDescription
        }
    } else {
        Modifier
    }
    val effectiveFg = if (enabled) fg else cs.onSurface.copy(alpha = 0.38f)
    val skinSurfaceModifier = when {
        pack.navChrome == NavChrome.LIQUID_GLASS && !isActive -> Modifier.themedLiquidGlass(
            cornerRadius = 999.dp,
            alpha = 0.74f,
            refractionStrength = 0.8f,
        )

        pack.navChrome == NavChrome.WINAMP_CLASSIC || pack.navChrome == NavChrome.WIN95_CLASSIC ->
            Modifier.bevel3DFrame(raised = !isActive, thickness = 1.5.dp)

        pack.navChrome == NavChrome.FRUTIGER_AERO && !isActive ->
            Modifier.frutigerAeroGloss(
                cornerRadius = 24.dp,
                tint = if (enabled) cs.surfaceContainerHigh else cs.surfaceContainerHigh.copy(alpha = 0.38f),
            )

        pack.navChrome == NavChrome.MAC_AQUA && isActive ->
            Modifier.macAquaGel(tint = if (enabled) accent else accent.copy(alpha = 0.38f), cornerRadius = 24.dp)

        else -> Modifier
    }

    CompositionLocalProvider(LocalFocusRingShape provides shape) {
        Row(
            modifier = modifier
                .then(semanticsModifier)
                .then(interactionModifier)
                .minimumInteractiveComponentSize()
                .defaultMinSize(minHeight = 36.dp)
                .then(skinSurfaceModifier)
                .clip(shape)
                .then(
                    if (effectiveBg != Color.Transparent) {
                        Modifier.background(effectiveBg, shape)
                    } else {
                        Modifier
                    },
                )
                .then(if (effectiveBorder != null) Modifier.border(effectiveBorder, shape) else Modifier)
                .then(topPivotBarModifier)
                .padding(
                    horizontal = densityTokens.menuItemHorizontalPadding,
                    vertical = densityTokens.menuItemVerticalPadding,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(
                (densityTokens.listSpacing * 0.6f).coerceAtLeast(4.dp),
                Alignment.CenterHorizontally,
            ),
        ) {
            if (pack.navChrome == NavChrome.WINAMP_CLASSIC) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(
                            if (isActive) {
                                effectiveFg
                            } else {
                                cs.outlineVariant.copy(alpha = if (enabled) 0.55f else 0.25f)
                            },
                        ),
                )
            }
            if (showStatefulActiveCue) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = effectiveFg,
                    modifier = Modifier.size(14.dp),
                )
            } else if (icon != null) {
                Icon(icon, contentDescription = null, tint = effectiveFg, modifier = Modifier.size(16.dp))
            }
            Text(
                text = displayLabel,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (isActive || pack.navChrome == NavChrome.LCARS_SPLIT_FRAME) FontWeight.Bold else FontWeight.SemiBold,
                    letterSpacing = if (pack.uppercaseHeaders) 0.9.sp else 0.sp,
                ),
                color = effectiveFg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (!accessibilityLabel.isNullOrBlank()) Modifier.clearAndSetSemantics {} else Modifier,
            )
            trailingContent?.invoke(this)
        }
    }
}

/**
 * Shared theme-adapted HUD chip for toggling global master audio mute in the 3D viewport toolbar.
 * Exposes `Role.Switch`, `"Mute world audio"`, and `"Muted"` / `"Unmuted"` `stateDescription`
 * while preserving >= 48.dp touch target height and palette-safe contrast via [ThemedHudChip].
 */
@Composable
fun AudioMuteHudChip(
    muted: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val performUiAudio = rememberUiAudioPerformer()
    ThemedHudChip(
        label = stringResource(if (muted) R.string.shell_chrome_audio_off else R.string.shell_chrome_audio_on),
        icon = if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
        active = !muted,
        accent = if (muted) cs.error else cs.primary,
        role = Role.Switch,
        checked = muted,
        contentDescription = stringResource(R.string.shell_master_audio_mute_label),
        stateDescription = AccessibleControlsDefaults.masterAudioMuteStateDescription(
            muted,
            stringResource(R.string.shell_master_audio_mute_state_muted),
            stringResource(R.string.shell_master_audio_mute_state_unmuted),
        ),
        playInteractionSound = false,
        onClick = {
            LinkpointUiAudio.performToggle(performUiAudio, muted)
            onToggle()
        },
        modifier = modifier.defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT),
    )
}

/** Theme-adapted section divider label inside tool panels and settings screens. */
@Composable
fun ThemedSectionTitle(
    title: String,
    modifier: Modifier = Modifier,
    fillMaxWidth: Boolean = false,
) {
    val pack = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val text = if (pack.uppercaseHeaders) title.uppercase() else title
    val hasDivider = pack.navChrome == NavChrome.BOTTOM_EDITORIAL || pack.navChrome == NavChrome.WIN95_CLASSIC
    Column(
        modifier = modifier
            .then(
                when {
                    fillMaxWidth -> Modifier.fillMaxWidth()
                    hasDivider -> Modifier.width(IntrinsicSize.Max)
                    else -> Modifier
                },
            )
            .semantics(mergeDescendants = true) { heading() },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (pack.navChrome) {
                NavChrome.LCARS_SPLIT_FRAME -> Box(
                    Modifier
                        .size(width = 18.dp, height = 8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(cs.secondary),
                )

                NavChrome.ORBITAL_HUD, NavChrome.PSP_XMB -> Box(
                    Modifier
                        .size(width = 8.dp, height = 8.dp)
                        .clip(CircleShape)
                        .background(cs.primary),
                )

                NavChrome.STARGATE_COMMAND -> Box(
                    Modifier
                        .size(width = 14.dp, height = 6.dp)
                        .clip(ChamferedCornerShape(2.dp))
                        .background(cs.primary),
                )

                NavChrome.LEFT_RAIL -> Text(
                    text = "◆",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                    modifier = Modifier.clearAndSetSemantics {},
                )

                NavChrome.BOTTOM_TERMINAL, NavChrome.PIP_BOY -> Text(
                    text = ">",
                    style = MaterialTheme.typography.labelLarge.copy(
                        letterSpacing = pack.headerLetterSpacing.sp,
                    ),
                    color = cs.primary,
                    modifier = Modifier.clearAndSetSemantics {},
                )

                NavChrome.WINAMP_CLASSIC -> Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(cs.primary),
                )

                else -> Unit
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge.copy(
                    letterSpacing = pack.headerLetterSpacing.sp,
                ),
                color = when (pack.navChrome) {
                    NavChrome.LCARS_SPLIT_FRAME -> cs.secondary
                    else -> cs.primary
                },
            )
        }
        if (hasDivider) {
            Spacer(Modifier.height(4.dp))
            ThemedHorizontalDivider()
        }
    }
}

/** A single proportional segment rendered inside [ThemedStackedTrack]. */
@Immutable
data class TrackSegment(
    val fraction: Float,
    val color: Color,
)

/**
 * Theme-adapted linear progress/meter track with a recessed [LinkpointColors.trackFill]
 * interior and a [ResolvedLook.controlBorderWidth] [LinkpointColors.trackOutline] border
 * (WCAG 2.2 SC 1.4.11, G209). Defaults to [ResolvedLook.progressTrackShape].
 *
 * Exposes determinate [ProgressBarRangeInfo] semantics in `0f..1f` by default (WCAG 2.2
 * SC 4.1.2, SC 1.3.1), with optional [contentDescription] and [stateDescription]. Set
 * [decorative] to `true` to suppress progress semantics on purely ornamental bars.
 */
@Composable
fun ThemedLinearTrack(
    progress: Float,
    modifier: Modifier = Modifier,
    fillColor: Color = MaterialTheme.colorScheme.primary,
    trackFillColor: Color = LocalLinkpoint.current.trackFill,
    borderColor: Color = LocalLinkpoint.current.trackOutline,
    height: Dp = 6.dp,
    shape: Shape? = null,
    contentDescription: String? = null,
    stateDescription: String? = null,
    decorative: Boolean = false,
) {
    val look = LocalLinkpointLook.current
    val resolvedShape = shape ?: look.progressTrackShape
    val borderWidth = look.controlBorderWidth
    val clamped = if (progress.isNaN()) 0f else progress.coerceIn(0f, 1f)
    val semanticsModifier = if (decorative) {
        Modifier.clearAndSetSemantics {}
    } else {
        Modifier.semantics {
            progressBarRangeInfo = ProgressBarRangeInfo(current = clamped, range = 0f..1f)
            if (!contentDescription.isNullOrBlank()) {
                this.contentDescription = contentDescription
            }
            if (!stateDescription.isNullOrBlank()) {
                this.stateDescription = stateDescription
            }
        }
    }
    Box(
        modifier = modifier
            .then(semanticsModifier)
            .fillMaxWidth()
            .height(height)
            .clip(resolvedShape)
            .background(trackFillColor)
            .border(borderWidth, borderColor, resolvedShape),
    ) {
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction = clamped)
                    .background(fillColor),
            )
        }
    }
}

/**
 * Theme-adapted multi-segment stacked bar with a recessed [LinkpointColors.trackFill]
 * interior and a [ResolvedLook.controlBorderWidth] [LinkpointColors.trackOutline] border
 * (WCAG 2.2 SC 1.4.11, G209). Defaults to [ResolvedLook.progressTrackShape].
 */
@Composable
fun ThemedStackedTrack(
    segments: List<TrackSegment>,
    modifier: Modifier = Modifier,
    trackFillColor: Color = LocalLinkpoint.current.trackFill,
    borderColor: Color = LocalLinkpoint.current.trackOutline,
    height: Dp = 16.dp,
    shape: Shape? = null,
    minSegmentWidth: Dp = 3.dp,
) {
    val look = LocalLinkpointLook.current
    val resolvedShape = shape ?: look.progressTrackShape
    val borderWidth = look.controlBorderWidth
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(resolvedShape)
            .background(trackFillColor)
            .border(borderWidth, borderColor, resolvedShape),
    ) {
        var cursorX = 0f
        val minNonZeroPx = minSegmentWidth.toPx()
        for (segment in segments) {
            if (segment.fraction <= 0f || cursorX >= size.width) continue
            val rawW = segment.fraction.coerceIn(0f, 1f) * size.width
            val w = maxOf(minNonZeroPx, rawW).coerceAtMost(size.width - cursorX)
            if (w > 0f) {
                drawRect(
                    color = segment.color,
                    topLeft = Offset(cursorX, 0f),
                    size = Size(w, size.height),
                )
                cursorX += w
            }
        }
    }
}
