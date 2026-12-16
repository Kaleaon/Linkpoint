package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.CardStyle
import app.linkpoint.viewer.theme.LayoutPack
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.SyncDialogWindowSystemBars

/**
 * Semantic drag-handle geometry per [LayoutPack] so bottom sheets replace the stock Material 3
 * pill with a pack-native drag indicator.
 */
enum class SheetDragHandleStyle {
    ROUNDED_PILL,
    SHARP_BAR,
    CHAMFERED_BAR,
    LCARS_DUAL_CAPSULE,
    TERMINAL_RULE,
}

/**
 * Pure, JVM-testable resolver for pack-matched top sheet corner geometry across all 21 packs.
 */
internal fun sheetTopShapeFor(pack: LayoutPack): Shape = when (pack.look.card) {
    CardStyle.FLAT -> RectangleShape

    CardStyle.CAP -> RoundedCornerShape(
        topStart = 24.dp,
        topEnd = 10.dp,
        bottomStart = 0.dp,
        bottomEnd = 0.dp,
    )

    CardStyle.CHAMFER -> CutCornerShape(
        topStart = 8.dp,
        topEnd = 8.dp,
        bottomStart = 0.dp,
        bottomEnd = 0.dp,
    )

    CardStyle.BOX -> if (pack.cornerSmall == 0.dp) {
        RectangleShape
    } else {
        RoundedCornerShape(
            topStart = pack.cornerMedium,
            topEnd = pack.cornerMedium,
            bottomStart = 0.dp,
            bottomEnd = 0.dp,
        )
    }

    CardStyle.RULE, CardStyle.QUIET -> RoundedCornerShape(
        topStart = pack.cornerMedium,
        topEnd = pack.cornerMedium,
        bottomStart = 0.dp,
        bottomEnd = 0.dp,
    )

    CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED, CardStyle.TONAL -> RoundedCornerShape(
        topStart = pack.cornerLarge,
        topEnd = pack.cornerLarge,
        bottomStart = 0.dp,
        bottomEnd = 0.dp,
    )
}

/**
 * Pure, JVM-testable resolver for the pack-native drag handle indicator across all 21 packs.
 */
internal fun sheetDragHandleStyleFor(pack: LayoutPack): SheetDragHandleStyle = when (pack.look.card) {
    CardStyle.CAP -> SheetDragHandleStyle.LCARS_DUAL_CAPSULE

    CardStyle.CHAMFER -> SheetDragHandleStyle.CHAMFERED_BAR

    CardStyle.FLAT -> SheetDragHandleStyle.SHARP_BAR

    CardStyle.BOX -> when {
        pack.navChrome == NavChrome.PIP_BOY || pack.navChrome == NavChrome.BOTTOM_TERMINAL ->
            SheetDragHandleStyle.TERMINAL_RULE

        pack.cornerSmall == 0.dp -> SheetDragHandleStyle.SHARP_BAR

        else -> SheetDragHandleStyle.ROUNDED_PILL
    }

    CardStyle.RULE, CardStyle.QUIET -> if (pack.isSharpCorners) {
        SheetDragHandleStyle.SHARP_BAR
    } else {
        SheetDragHandleStyle.ROUNDED_PILL
    }

    CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED, CardStyle.TONAL ->
        SheetDragHandleStyle.ROUNDED_PILL
}

/**
 * Renders the pack-native drag indicator bar inside [ThemedBottomSheet].
 */
@Composable
internal fun ThemedSheetDragHandle(
    style: SheetDragHandleStyle,
    color: Color,
    modifier: Modifier = Modifier,
    secondaryColor: Color = MaterialTheme.colorScheme.secondary,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        when (style) {
            SheetDragHandleStyle.ROUNDED_PILL -> Box(
                Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(color),
            )

            SheetDragHandleStyle.SHARP_BAR -> Box(
                Modifier
                    .width(40.dp)
                    .height(3.dp)
                    .background(color),
            )

            SheetDragHandleStyle.CHAMFERED_BAR -> Box(
                Modifier
                    .width(44.dp)
                    .height(4.dp)
                    .clip(CutCornerShape(2.dp))
                    .background(color),
            )

            SheetDragHandleStyle.LCARS_DUAL_CAPSULE -> Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .width(28.dp)
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(color),
                )
                Box(
                    Modifier
                        .width(12.dp)
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(secondaryColor),
                )
            }

            SheetDragHandleStyle.TERMINAL_RULE -> Row(
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(6.dp).height(3.dp).background(color))
                Box(Modifier.width(28.dp).height(3.dp).background(color))
                Box(Modifier.width(6.dp).height(3.dp).background(color))
            }
        }
    }
}

/**
 * Reusable layout-pack-native docked sheet surface for non-modal bottom sheet hosts
 * (such as `SystemDialogSheetHost` and `WorldScreen`'s docked tool host) and [ThemedBottomSheet].
 *
 * Applies [sheetTopShapeFor], [sheetDragHandleStyleFor], [modalChromeTokens],
 * [themedChromeSurfaceDecoration], and TalkBack `paneTitle` semantics across all 21 layout packs.
 */
@Composable
fun ThemedDockedSheetSurface(
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    paneTitleText: String? = null,
    showDragHandle: Boolean = true,
    applyNavigationBarsPadding: Boolean = true,
    applyImePadding: Boolean = true,
    dragHandle: (@Composable (SheetDragHandleStyle, Color) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pack = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val resolvedLook = LocalLinkpointLook.current
    val tokens = modalChromeTokens(
        pack = pack,
        accentColor = accentColor,
        colorScheme = cs,
        typography = MaterialTheme.typography,
        extra = lp,
        resolvedLook = resolvedLook,
    )
    val sheetShape = sheetTopShapeFor(pack)
    val dragHandleStyle = sheetDragHandleStyleFor(pack)

    val baseSurfaceModifier = modifier
        .fillMaxWidth()
        .then(
            if (!paneTitleText.isNullOrBlank()) {
                Modifier.accessibleOverlayPane(paneTitleText)
            } else {
                Modifier.semantics { isTraversalGroup = true }
            },
        )
    val decoratedSurfaceModifier = baseSurfaceModifier.themedChromeSurfaceDecoration(
        pack = pack,
        accentColor = accentColor,
        colorScheme = cs,
        glassAlpha = 0.88f,
    )

    val elevation = chromeElevationFor(
        shadowPolicy = tokens.panelStyle.shadowPolicy,
        elevatedShadow = 10.dp,
        bevelShadow = 2.dp,
    )

    Surface(
        modifier = decoratedSurfaceModifier,
        shape = sheetShape,
        color = tokens.surfaceColor,
        contentColor = tokens.contentColor,
        border = tokens.border,
        tonalElevation = elevation.tonal,
        shadowElevation = elevation.shadow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (applyNavigationBarsPadding) Modifier.navigationBarsPadding() else Modifier)
                .then(if (applyImePadding) Modifier.imePadding() else Modifier)
                .then(contentModifier),
        ) {
            if (dragHandle != null) {
                dragHandle(dragHandleStyle, tokens.dragHandleColor)
            } else if (showDragHandle) {
                ThemedSheetDragHandle(
                    style = dragHandleStyle,
                    color = tokens.dragHandleColor,
                    secondaryColor = cs.secondary,
                    modifier = Modifier.padding(
                        top = (pack.spacingUnit * 0.25f).coerceIn(0.dp, 4.dp),
                    ),
                )
            }
            content()
        }
    }
}

/**
 * Shared layout-pack-native modal bottom sheet replacing raw Material 3 `ModalBottomSheet` across
 * Linkpoint.
 *
 * Wraps [ModalBottomSheet] with a transparent outer container (`containerColor = Color.Transparent`,
 * `dragHandle = null`), renders a pack-matched top shape, contrast-verified border, pack-native
 * [ThemedSheetDragHandle], and optional [ThemedToolPanel] chrome (when [title] is provided), while
 * preserving `navigationBarsPadding()` and `imePadding()`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemedBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    title: String? = null,
    subtitle: String? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    onClose: (() -> Unit)? = if (title != null) onDismissRequest else null,
    closeTestTag: String? = null,
    closeContentDescription: String? = null,
    headerActions: (@Composable () -> Unit)? = null,
    scrollableBody: Boolean = false,
    showDragHandle: Boolean = true,
    paneTitleText: String? = title,
    playTransitionSound: Boolean = true,
    canDismiss: Boolean = true,
    headerFocusRequester: FocusRequester = remember { FocusRequester() },
    restoreFocusRequester: FocusRequester? = null,
    focusKey: Any? = Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pack = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val resolvedLook = LocalLinkpointLook.current
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentCanDismiss by rememberUpdatedState(canDismiss)
    val performUiAudio = rememberUiAudioPerformer()
    var openCueEmitted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (playTransitionSound && !openCueEmitted) {
            openCueEmitted = true
            performUiAudio(UiInteractionSound.DRAWER_OPEN)
        }
    }
    var closeCueEmitted by remember { mutableStateOf(false) }
    val emitCloseOnce: () -> Unit = {
        if (playTransitionSound && !closeCueEmitted) {
            closeCueEmitted = true
            performUiAudio(UiInteractionSound.DRAWER_CLOSE)
        }
    }
    val handleDismissRequest: () -> Unit = {
        if (currentCanDismiss) {
            emitCloseOnce()
            currentOnDismiss()
        }
    }
    val handleClose: (() -> Unit)? = onClose?.let { closeAction ->
        {
            emitCloseOnce()
            closeAction()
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

    ModalBottomSheet(
        onDismissRequest = handleDismissRequest,
        sheetState = sheetState,
        shape = RectangleShape,
        containerColor = Color.Transparent,
        contentColor = tokens.contentColor,
        dragHandle = null,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = canDismiss),
        modifier = modifier,
    ) {
        SyncDialogWindowSystemBars()
        NonModalPanelFocusEffect(
            panelFocusRequester = headerFocusRequester,
            restoreFocusRequester = restoreFocusRequester,
            focusKey = focusKey,
        )

        ThemedDockedSheetSurface(
            modifier = Modifier.onPreviewKeyEvent { keyEvent ->
                if (shouldDismissOverlayOnKeyEvent(keyEvent.key, keyEvent.type, currentCanDismiss)) {
                    handleDismissRequest()
                    true
                } else {
                    false
                }
            },
            contentModifier = if (title == null) {
                Modifier
                    .focusRequester(headerFocusRequester)
                    .linkpointFocusable()
            } else {
                Modifier
            },
            accentColor = accentColor,
            paneTitleText = paneTitleText,
            showDragHandle = showDragHandle,
            applyNavigationBarsPadding = true,
            applyImePadding = true,
        ) {
            if (title != null) {
                ThemedToolPanel(
                    title = title,
                    subtitle = subtitle,
                    accentColor = accentColor,
                    onClose = handleClose,
                    playCloseSound = !playTransitionSound,
                    closeTestTag = closeTestTag,
                    closeContentDescription = closeContentDescription,
                    headerActions = headerActions,
                    headerFocusRequester = headerFocusRequester,
                    scrollableBody = scrollableBody,
                    embeddedInSheet = true,
                    modifier = Modifier.fillMaxWidth(),
                    content = content,
                )
            } else {
                CompositionLocalProvider(LocalPanelHeaderFocusRequester provides headerFocusRequester) {
                    val maxMeasure = resolvedLook.measure
                    if (maxMeasure != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(cs.surfaceDim.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            Column(
                                modifier = Modifier
                                    .widthIn(max = maxMeasure)
                                    .fillMaxWidth(),
                                content = content,
                            )
                        }
                    } else {
                        content()
                    }
                }
            }
        }
    }
}
