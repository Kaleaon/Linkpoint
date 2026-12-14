package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.viewer.theme.CardStyle
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.HeadStyle
import app.linkpoint.viewer.theme.LayoutPack
import app.linkpoint.viewer.theme.LinkpointColors
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.ResolvedLook

/**
 * Pure, JVM-testable WCAG 2.2 AA verified modal chrome tokens shared by [ThemedDialog] and
 * [ThemedBottomSheet] across all 21 [LayoutPack] shells and all Ktheme palettes.
 */
@Immutable
internal data class ModalChromeTokens(
    val panelStyle: PanelChromeStyle,
    val dialogShape: Shape,
    val surfaceColor: Color,
    val opaqueSurfaceRef: Color,
    val contentColor: Color,
    val headerForeground: Color,
    val headerBackgroundRef: Color,
    val subtitleColor: Color,
    val subtitleBackgroundRef: Color,
    val borderColor: Color,
    val borderWidth: Dp,
    val border: BorderStroke?,
    val dragHandleColor: Color,
    val destructiveContainer: Color,
    val destructiveContent: Color,
    val dismissContent: Color,
)

/**
 * Resolves WCAG 2.2 AA verified modal chrome tokens (`>= 4.5:1` text, `>= 3.0:1` border and
 * drag-handle contrast) from [panelChromeStyle] and [ResolvedLook] for any palette × layout pair.
 */
internal fun modalChromeTokens(
    pack: LayoutPack,
    accentColor: Color,
    colorScheme: ColorScheme,
    typography: Typography,
    extra: LinkpointColors? = null,
    resolvedLook: ResolvedLook? = null,
): ModalChromeTokens {
    val resolved = resolvedLook ?: LookResolver.resolve(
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
    val style = panelChromeStyle(
        pack = pack,
        accentColor = accentColor,
        colorScheme = colorScheme,
        typography = typography,
        extra = extra,
        resolvedLook = resolved,
    )
    val (headerFg, headerBgRef) = LookResolver.headerColorsFor(pack, accentColor, colorScheme, extra)

    val opaqueSurfaceRef = when (pack.navChrome) {
        NavChrome.BOTTOM_TERMINAL, NavChrome.PIP_BOY -> colorScheme.background
        NavChrome.LIQUID_GLASS -> colorScheme.surfaceContainerHigh
        else -> style.containerColor.copy(alpha = 1f)
    }
    val surfaceColor = if (pack.navChrome == NavChrome.LIQUID_GLASS) {
        Color.Transparent
    } else {
        opaqueSurfaceRef
    }
    val contentColor = ColorContrast.bestOnColor(
        container = opaqueSurfaceRef,
        preferred = colorScheme.onSurface,
        alternate = colorScheme.onBackground,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )

    val subtitleBgRef = when {
        style.subtitlePlacement == PanelSubtitlePlacement.BELOW_HEADER -> opaqueSurfaceRef
        style.headerBackground != Color.Transparent -> headerBgRef
        else -> opaqueSurfaceRef
    }
    val subtitleColor = ColorContrast.ensureMinContrast(
        fg = style.subtitleColor,
        bg = subtitleBgRef,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )

    val isBeveled = pack.navChrome == NavChrome.WINAMP_CLASSIC || pack.navChrome == NavChrome.WIN95_CLASSIC
    val rawBorderColor = when (pack.look.card) {
        CardStyle.CHAMFER, CardStyle.CAP -> accentColor

        CardStyle.BOX -> if (pack.uppercaseHeaders) accentColor else colorScheme.outlineVariant

        CardStyle.FLAT, CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED,
        CardStyle.RULE, CardStyle.QUIET, CardStyle.TONAL,
        -> colorScheme.outlineVariant
    }
    val borderColor = ColorContrast.ensureMinContrast(
        fg = rawBorderColor,
        bg = opaqueSurfaceRef,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )
    val borderWidth = when (pack.look.card) {
        CardStyle.CHAMFER -> 1.25.dp

        CardStyle.BOX, CardStyle.FLAT, CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS,
        CardStyle.FROSTED, CardStyle.RULE, CardStyle.QUIET, CardStyle.CAP, CardStyle.TONAL,
        -> pack.borderWidth.coerceAtLeast(1.dp)
    }
    val border: BorderStroke? = if (isBeveled) null else BorderStroke(borderWidth, borderColor)

    val rawDragHandleColor = when (pack.look.card) {
        CardStyle.CAP, CardStyle.CHAMFER -> accentColor

        CardStyle.BOX -> if (pack.uppercaseHeaders) accentColor else colorScheme.outline

        CardStyle.FLAT, CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED,
        CardStyle.RULE, CardStyle.QUIET, CardStyle.TONAL,
        -> colorScheme.outline
    }
    val dragHandleColor = ColorContrast.ensureMinContrast(
        fg = rawDragHandleColor,
        bg = opaqueSurfaceRef,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )

    val destructiveContainer = colorScheme.error
    val destructiveContent = ColorContrast.bestOnColor(
        container = destructiveContainer,
        preferred = colorScheme.onError,
        alternate = colorScheme.onSurface,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    val dismissContent = ColorContrast.ensureMinContrast(
        fg = resolved.outlinedButtonContent,
        bg = opaqueSurfaceRef,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )

    return ModalChromeTokens(
        panelStyle = style.copy(
            titleColor = headerFg,
            subtitleColor = subtitleColor,
            closeIconTint = if (style.headerBackground != Color.Transparent || style.closeStyle == PanelCloseStyle.BEVELED_SQUARE) {
                style.closeIconTint
            } else {
                ColorContrast.ensureMinContrast(
                    fg = style.closeIconTint,
                    bg = opaqueSurfaceRef,
                    minRatio = ColorContrast.WCAG_AA_CHROME,
                )
            },
        ),
        dialogShape = style.shape,
        surfaceColor = surfaceColor,
        opaqueSurfaceRef = opaqueSurfaceRef,
        contentColor = contentColor,
        headerForeground = headerFg,
        headerBackgroundRef = headerBgRef,
        subtitleColor = subtitleColor,
        subtitleBackgroundRef = subtitleBgRef,
        borderColor = borderColor,
        borderWidth = borderWidth,
        border = border,
        dragHandleColor = dragHandleColor,
        destructiveContainer = destructiveContainer,
        destructiveContent = destructiveContent,
        dismissContent = dismissContent,
    )
}

/**
 * Shared layout-pack-native modal dialog replacing raw Material 3 `AlertDialog` across Linkpoint.
 *
 * Applies [LocalLinkpointLook] and [panelChromeStyle] (shape, contrast-verified border, pack
 * decorators such as LCARS elbow spines, Win95/Winamp 3D bevels, Pip-Boy corner brackets, and
 * Liquid Glass blur), sets TalkBack `paneTitle` and `heading()` semantics, preserves `imePadding()`,
 * and guarantees >= 48dp minimum touch targets on close and footer controls.
 */
@Composable
fun ThemedDialog(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    showCloseButton: Boolean = true,
    closeTestTag: String? = null,
    closeContentDescription: String? = null,
    scrollableBody: Boolean = true,
    equalWidthButtons: Boolean = false,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false),
    playTransitionSound: Boolean = true,
    dismissButton: (@Composable RowScope.() -> Unit)? = null,
    confirmButton: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pack = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val resolvedLook = LocalLinkpointLook.current
    val performUiAudio = rememberUiAudioPerformer()
    var openCueEmitted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (playTransitionSound && !openCueEmitted) {
            openCueEmitted = true
            performUiAudio(UiInteractionSound.DRAWER_OPEN)
        }
    }
    var closeCueEmitted by remember { mutableStateOf(false) }
    val handleDismiss: () -> Unit = {
        if (playTransitionSound && !closeCueEmitted) {
            closeCueEmitted = true
            performUiAudio(UiInteractionSound.DRAWER_CLOSE)
        }
        onDismissRequest()
    }
    val tokens = modalChromeTokens(
        pack = pack,
        accentColor = accentColor,
        colorScheme = cs,
        typography = MaterialTheme.typography,
        extra = lp,
        resolvedLook = resolvedLook,
    )
    val style = tokens.panelStyle
    val resolvedCloseCd = closeContentDescription ?: "Close $title"

    Dialog(
        onDismissRequest = handleDismiss,
        properties = properties,
    ) {
        val baseModifier = modifier
            .fillMaxWidth(0.92f)
            .widthIn(max = 460.dp)
            .heightIn(max = 680.dp)
            .imePadding()
            .semantics { paneTitle = title }

        val decoratedModifier = when (pack.navChrome) {
            NavChrome.LIQUID_GLASS -> baseModifier.themedLiquidGlass(
                cornerRadius = pack.cornerLarge,
                alpha = 0.88f,
                refractionStrength = 0.95f,
            )

            NavChrome.PIP_BOY -> baseModifier.pipBoyCornerBrackets(color = accentColor)

            NavChrome.WINAMP_CLASSIC, NavChrome.WIN95_CLASSIC -> baseModifier.bevel3DFrame(raised = true, thickness = 2.dp)

            NavChrome.FRUTIGER_AERO -> baseModifier.frutigerAeroGloss(
                cornerRadius = 14.dp,
                tint = cs.surfaceContainerHigh,
            )

            else -> baseModifier
        }

        val dialogColumn: @Composable (Modifier) -> Unit = { colModifier ->
            Column(
                modifier = colModifier.then(
                    if (style.outerPadding > 0.dp) Modifier.padding(style.outerPadding) else Modifier,
                ),
            ) {
                if (style.topStripHeight > 0.dp) {
                    Box(Modifier.fillMaxWidth().height(style.topStripHeight).background(accentColor))
                }
                val headerBgModifier = when {
                    style.useMacAquaPinstripeHeader -> Modifier.macAquaPinstripe()
                    style.headerBackground != Color.Transparent -> Modifier.background(style.headerBackground)
                    else -> Modifier
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(headerBgModifier)
                        .padding(style.headerPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (style.headerSpacing > 0.dp) {
                        Arrangement.spacedBy(style.headerSpacing)
                    } else {
                        Arrangement.Start
                    },
                ) {
                    PanelLeadingDecoration(
                        badge = style.leadingBadge,
                        accentColor = accentColor,
                        onClose = if (showCloseButton) handleDismiss else null,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = style.formatTitle(title),
                            style = style.titleStyle,
                            color = style.titleColor,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (!subtitle.isNullOrBlank() && style.subtitlePlacement == PanelSubtitlePlacement.IN_HEADER) {
                            Text(
                                text = style.formatSubtitle(subtitle),
                                style = style.subtitleStyle,
                                color = style.subtitleColor,
                                maxLines = if (style.subtitleSingleLine) 1 else Int.MAX_VALUE,
                                overflow = if (style.subtitleSingleLine) TextOverflow.Ellipsis else TextOverflow.Clip,
                            )
                        }
                    }
                    if (showCloseButton) {
                        ToolPanelCloseButton(
                            onClose = handleDismiss,
                            contentDescription = resolvedCloseCd,
                            closeStyle = style.closeStyle,
                            tint = style.closeIconTint,
                            iconSize = style.closeIconSize,
                            closeTestTag = closeTestTag,
                            playInteractionSound = !playTransitionSound,
                        )
                    }
                }

                PanelDividerRule(style)

                if (!subtitle.isNullOrBlank() && style.subtitlePlacement == PanelSubtitlePlacement.BELOW_HEADER) {
                    Text(
                        text = style.formatSubtitle(subtitle),
                        style = style.subtitleStyle,
                        color = style.subtitleColor,
                        modifier = Modifier.padding(style.subtitleBelowPadding),
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .then(if (scrollableBody) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                        .padding(
                            horizontal = 16.dp,
                            vertical = if (pack.look.head == HeadStyle.SWEEP) 14.dp else 12.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(style.bodySpacing),
                ) {
                    CompositionLocalProvider(LocalPanelHeaderFocusRequester provides null) {
                        content()
                    }
                }

                if (dismissButton != null || confirmButton != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 4.dp,
                                    bottom = 16.dp,
                                ),
                            ),
                        horizontalArrangement = if (equalWidthButtons) {
                            Arrangement.spacedBy(10.dp)
                        } else {
                            Arrangement.spacedBy(8.dp, Alignment.End)
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        dismissButton?.invoke(this)
                        confirmButton?.invoke(this)
                    }
                }
            }
        }

        Surface(
            modifier = decoratedModifier,
            shape = tokens.dialogShape,
            color = tokens.surfaceColor,
            contentColor = tokens.contentColor,
            border = tokens.border,
            tonalElevation = if (style.elevatedChrome) 6.dp else 0.dp,
            shadowElevation = if (style.elevatedChrome) 12.dp else 4.dp,
        ) {
            if (style.spine != PanelSpineStyle.NONE) {
                Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    PanelSpineDecoration(spine = style.spine, accentColor = accentColor)
                    dialogColumn(Modifier.weight(1f))
                }
            } else {
                dialogColumn(Modifier.fillMaxWidth())
            }
        }
    }
}
