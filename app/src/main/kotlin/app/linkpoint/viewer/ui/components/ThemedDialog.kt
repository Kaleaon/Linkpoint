package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import app.linkpoint.viewer.theme.SyncDialogWindowSystemBars
import app.linkpoint.viewer.ui.safeAreaChromePadding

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
    val resolved = resolveLookOrDefault(pack, colorScheme, extra, resolvedLook)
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
 * Indicates that an enclosing modal host (such as [ThemedModalDialog]) is already emitting
 * [UiInteractionSound.DRAWER_OPEN] / [UiInteractionSound.DRAWER_CLOSE] transition audio, so
 * nested [ThemedToolPanel] close buttons suppress their default [UiInteractionSound.BUTTON_TAP].
 */
val LocalModalTransitionAudioActive = staticCompositionLocalOf { false }

/**
 * Lightweight audio-aware modal wrapper around [Dialog] for custom modal surfaces and
 * [ThemedToolPanel]-backed dialogs that preserve their own layout geometry, insets, and
 * [DialogProperties].
 *
 * Emits [UiInteractionSound.DRAWER_OPEN] once on initial entry (surviving configuration changes
 * via `rememberSaveable`) and [UiInteractionSound.DRAWER_CLOSE] once on user-initiated dismissal
 * (scrim tap, Back press, or invoking the `dismiss` lambda passed to [content]). Programmatic
 * removal from composition does not emit a close cue.
 */
@Composable
fun ThemedModalDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    playTransitionSound: Boolean = true,
    canDismiss: Boolean = true,
    onDismissBlocked: (() -> Unit)? = null,
    content: @Composable (dismiss: () -> Unit) -> Unit,
) {
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentCanDismiss by rememberUpdatedState(canDismiss)
    val currentOnDismissBlocked by rememberUpdatedState(onDismissBlocked)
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
        if (currentCanDismiss) {
            if (playTransitionSound && !closeCueEmitted) {
                closeCueEmitted = true
                performUiAudio(UiInteractionSound.DRAWER_CLOSE)
            }
            currentOnDismiss()
        } else {
            currentOnDismissBlocked?.invoke()
        }
    }

    Dialog(
        onDismissRequest = handleDismiss,
        properties = properties,
    ) {
        SyncDialogWindowSystemBars()
        CompositionLocalProvider(LocalModalTransitionAudioActive provides playTransitionSound) {
            content(handleDismiss)
        }
    }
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
    headerActions: (@Composable () -> Unit)? = null,
    scrollableBody: Boolean = true,
    equalWidthButtons: Boolean = false,
    maxWidth: Dp = 460.dp,
    maxHeight: Dp = 680.dp,
    widthFraction: Float = 0.92f,
    fillMaxHeight: Boolean = false,
    paneTitleText: String = title,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false),
    playTransitionSound: Boolean = true,
    canDismiss: Boolean = true,
    onDismissBlocked: (() -> Unit)? = null,
    headerFocusRequester: FocusRequester = remember { FocusRequester() },
    restoreFocusRequester: FocusRequester? = null,
    focusKey: Any? = Unit,
    dismissButton: (@Composable RowScope.() -> Unit)? = null,
    confirmButton: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pack = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val resolvedLook = LocalLinkpointLook.current
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentCanDismiss by rememberUpdatedState(canDismiss)
    val currentOnDismissBlocked by rememberUpdatedState(onDismissBlocked)
    val currentDismissOnBackPress by rememberUpdatedState(properties.dismissOnBackPress)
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
        if (currentCanDismiss) {
            if (playTransitionSound && !closeCueEmitted) {
                closeCueEmitted = true
                performUiAudio(UiInteractionSound.DRAWER_CLOSE)
            }
            currentOnDismiss()
        } else {
            currentOnDismissBlocked?.invoke()
        }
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
        SyncDialogWindowSystemBars()
        CompositionLocalProvider(LocalModalTransitionAudioActive provides playTransitionSound) {
            NonModalPanelFocusEffect(
                panelFocusRequester = headerFocusRequester,
                restoreFocusRequester = restoreFocusRequester,
                focusKey = focusKey,
            )

            val dialogMaxWidth = if (maxWidth != Dp.Unspecified) {
                resolvedLook.measure?.coerceAtMost(maxWidth) ?: maxWidth
            } else {
                Dp.Unspecified
            }
            val dialogPad = pack.spacingUnit.coerceIn(12.dp, 20.dp)
            val baseModifier = modifier
                .then(if (!properties.decorFitsSystemWindows) Modifier.safeAreaChromePadding() else Modifier)
                .fillMaxWidth(widthFraction)
                .then(if (dialogMaxWidth != Dp.Unspecified) Modifier.widthIn(max = dialogMaxWidth) else Modifier)
                .then(
                    when {
                        fillMaxHeight -> Modifier.fillMaxHeight()
                        maxHeight != Dp.Unspecified -> Modifier.heightIn(max = maxHeight)
                        else -> Modifier
                    },
                )
                .imePadding()
                .accessibleOverlayPane(paneTitleText)
                .onPreviewKeyEvent { keyEvent ->
                    if (shouldDismissOverlayOnKeyEvent(keyEvent.key, keyEvent.type, currentDismissOnBackPress)) {
                        handleDismiss()
                        true
                    } else {
                        false
                    }
                }

            val decoratedModifier = baseModifier.themedChromeSurfaceDecoration(
                pack = pack,
                accentColor = accentColor,
                colorScheme = cs,
                glassAlpha = 0.88f,
            )

            val dialogColumn: @Composable (Modifier) -> Unit = { colModifier ->
                Column(
                    modifier = colModifier.then(
                        if (style.outerPadding > 0.dp) Modifier.padding(style.outerPadding) else Modifier,
                    ),
                ) {
                    PanelChromeHeader(
                        title = title,
                        style = style,
                        accentColor = accentColor,
                        titleModifier = Modifier.linkpointFocusableHeader(headerFocusRequester),
                        subtitle = subtitle,
                        onClose = if (showCloseButton) handleDismiss else null,
                        closeTestTag = closeTestTag,
                        closeContentDescription = resolvedCloseCd,
                        playCloseSound = !playTransitionSound,
                        showDividerAndBelowSubtitle = true,
                        headerActions = headerActions,
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = fillMaxHeight)
                            .then(if (scrollableBody) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                            .padding(
                                horizontal = dialogPad,
                                vertical = if (pack.look.head == HeadStyle.SWEEP) {
                                    (dialogPad + 2.dp).coerceAtMost(18.dp)
                                } else {
                                    dialogPad
                                },
                            ),
                        verticalArrangement = Arrangement.spacedBy(style.bodySpacing),
                    ) {
                        CompositionLocalProvider(LocalPanelHeaderFocusRequester provides null) {
                            content()
                        }
                    }

                    if (dismissButton != null || confirmButton != null) {
                        val footerSpacing = if (equalWidthButtons) 10.dp else 8.dp
                        ThemedFlowActionRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(cs.surfaceDim.copy(alpha = 0.22f))
                                .padding(
                                    PaddingValues(
                                        start = dialogPad,
                                        end = dialogPad,
                                        top = (dialogPad * 0.5f).coerceAtLeast(6.dp),
                                        bottom = dialogPad,
                                    ),
                                ),
                            horizontalSpacing = footerSpacing,
                            verticalSpacing = 8.dp,
                            horizontalArrangement = Arrangement.spacedBy(footerSpacing, Alignment.End),
                        ) {
                            dismissButton?.invoke(this)
                            confirmButton?.invoke(this)
                        }
                    }
                }
            }

            val elevation = chromeElevationFor(
                shadowPolicy = style.shadowPolicy,
                elevatedShadow = 12.dp,
                bevelShadow = 3.dp,
            )
            Surface(
                modifier = decoratedModifier,
                shape = tokens.dialogShape,
                color = tokens.surfaceColor,
                contentColor = tokens.contentColor,
                border = tokens.border,
                tonalElevation = elevation.tonal,
                shadowElevation = elevation.shadow,
            ) {
                PanelSpineContainer(
                    spine = style.spine,
                    accentColor = accentColor,
                    content = dialogColumn,
                )
            }
        }
    }
}
