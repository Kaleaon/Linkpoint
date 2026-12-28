package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CornerBasedShape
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
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.viewer.theme.CardStyle
import app.linkpoint.viewer.theme.LayoutPack
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.SyncDialogWindowSystemBars
import app.linkpoint.viewer.ui.safeAreaChromePadding
import app.linkpoint.viewer.ui.safeBottomBarPadding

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
 * Semantic overlay archetype controlling responsive tablet and desktop presentation breakpoints
 * for [ThemedBottomSheet].
 */
enum class AdaptiveSheetArchetype {
    /** Always presents as a modal bottom sheet across all window sizes. */
    DEFAULT,

    /**
     * `content-reader-sheet` (e.g. Notecard reader): bottom sheet `< 600.dp`, `480.dp` trailing
     * side sheet `600..1023.dp`, `560.dp` centered modal `>= 1024.dp`.
     */
    CONTENT_READER,

    /**
     * `creative-studio-sheet` (e.g. Theme Studio): bottom sheet `< 600.dp`, `720.dp` two-column
     * trailing sheet `600..1023.dp`, `860.dp` centered wide modal `>= 1024.dp`.
     */
    CREATIVE_STUDIO,
}

/** Resolved adaptive surface presentation for [ThemedBottomSheet]. */
enum class AdaptiveSheetPresentation {
    BOTTOM_SHEET,
    TRAILING_SIDE_SHEET,
    CENTERED_MODAL,
}

/** Resolved breakpoint specification provided to sheet content via [LocalAdaptiveSheetSpec]. */
data class AdaptiveSheetSpec(
    val presentation: AdaptiveSheetPresentation,
    val maxWidth: Dp,
    val twoColumn: Boolean = false,
)

internal val ADAPTIVE_SHEET_TABLET_MIN_WIDTH_DP: Dp = 600.dp
internal val ADAPTIVE_SHEET_DESKTOP_MIN_WIDTH_DP: Dp = 1024.dp

/** Current [AdaptiveSheetSpec] exposed to [ThemedBottomSheet] content. */
val LocalAdaptiveSheetSpec = compositionLocalOf {
    AdaptiveSheetSpec(
        presentation = AdaptiveSheetPresentation.BOTTOM_SHEET,
        maxWidth = Dp.Unspecified,
        twoColumn = false,
    )
}

/**
 * Pure breakpoint resolver mapping [windowWidthDp] and [archetype] to an [AdaptiveSheetSpec].
 */
fun resolveAdaptiveSheetSpec(
    windowWidthDp: Dp,
    archetype: AdaptiveSheetArchetype,
): AdaptiveSheetSpec = when (archetype) {
    AdaptiveSheetArchetype.DEFAULT -> AdaptiveSheetSpec(
        presentation = AdaptiveSheetPresentation.BOTTOM_SHEET,
        maxWidth = Dp.Unspecified,
        twoColumn = false,
    )

    AdaptiveSheetArchetype.CONTENT_READER -> when {
        windowWidthDp < ADAPTIVE_SHEET_TABLET_MIN_WIDTH_DP -> AdaptiveSheetSpec(
            presentation = AdaptiveSheetPresentation.BOTTOM_SHEET,
            maxWidth = Dp.Unspecified,
            twoColumn = false,
        )

        windowWidthDp < ADAPTIVE_SHEET_DESKTOP_MIN_WIDTH_DP -> AdaptiveSheetSpec(
            presentation = AdaptiveSheetPresentation.TRAILING_SIDE_SHEET,
            maxWidth = 480.dp,
            twoColumn = false,
        )

        else -> AdaptiveSheetSpec(
            presentation = AdaptiveSheetPresentation.CENTERED_MODAL,
            maxWidth = 560.dp,
            twoColumn = false,
        )
    }

    AdaptiveSheetArchetype.CREATIVE_STUDIO -> when {
        windowWidthDp < ADAPTIVE_SHEET_TABLET_MIN_WIDTH_DP -> AdaptiveSheetSpec(
            presentation = AdaptiveSheetPresentation.BOTTOM_SHEET,
            maxWidth = Dp.Unspecified,
            twoColumn = false,
        )

        windowWidthDp < ADAPTIVE_SHEET_DESKTOP_MIN_WIDTH_DP -> AdaptiveSheetSpec(
            presentation = AdaptiveSheetPresentation.TRAILING_SIDE_SHEET,
            maxWidth = 720.dp,
            twoColumn = true,
        )

        else -> AdaptiveSheetSpec(
            presentation = AdaptiveSheetPresentation.CENTERED_MODAL,
            maxWidth = 860.dp,
            twoColumn = true,
        )
    }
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

    CardStyle.BOX, CardStyle.CRT -> if (pack.cornerSmall == 0.dp) {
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

    CardStyle.BEVEL -> if (LookResolver.isSharpBevel(pack)) {
        RectangleShape
    } else {
        RoundedCornerShape(
            topStart = pack.cornerLarge,
            topEnd = pack.cornerLarge,
            bottomStart = 0.dp,
            bottomEnd = 0.dp,
        )
    }

    CardStyle.SOFT, CardStyle.GLOSS, CardStyle.FROSTED, CardStyle.TONAL -> RoundedCornerShape(
        topStart = pack.cornerLarge,
        topEnd = pack.cornerLarge,
        bottomStart = 0.dp,
        bottomEnd = 0.dp,
    )
}

/**
 * Pure, JVM-testable resolver for leading-edge sheet corner geometry (`topStart` and `bottomStart`
 * shaped, trailing `topEnd` and `bottomEnd` flat `0.dp`) used by trailing side sheets across all
 * 21 layout packs.
 */
internal fun sheetLeadingEdgeShapeFor(pack: LayoutPack): Shape = when (pack.look.card) {
    CardStyle.FLAT -> RectangleShape

    CardStyle.CAP -> RoundedCornerShape(
        topStart = 24.dp,
        topEnd = 0.dp,
        bottomEnd = 0.dp,
        bottomStart = 10.dp,
    )

    CardStyle.CHAMFER -> CutCornerShape(
        topStart = 8.dp,
        topEnd = 0.dp,
        bottomEnd = 0.dp,
        bottomStart = 8.dp,
    )

    CardStyle.BOX, CardStyle.CRT -> if (pack.cornerSmall == 0.dp) {
        RectangleShape
    } else {
        RoundedCornerShape(
            topStart = pack.cornerMedium,
            topEnd = 0.dp,
            bottomEnd = 0.dp,
            bottomStart = pack.cornerMedium,
        )
    }

    CardStyle.RULE, CardStyle.QUIET -> RoundedCornerShape(
        topStart = pack.cornerMedium,
        topEnd = 0.dp,
        bottomEnd = 0.dp,
        bottomStart = pack.cornerMedium,
    )

    CardStyle.BEVEL -> if (LookResolver.isSharpBevel(pack)) {
        RectangleShape
    } else {
        RoundedCornerShape(
            topStart = pack.cornerLarge,
            topEnd = 0.dp,
            bottomEnd = 0.dp,
            bottomStart = pack.cornerLarge,
        )
    }

    CardStyle.SOFT, CardStyle.GLOSS, CardStyle.FROSTED, CardStyle.TONAL -> RoundedCornerShape(
        topStart = pack.cornerLarge,
        topEnd = 0.dp,
        bottomEnd = 0.dp,
        bottomStart = pack.cornerLarge,
    )
}

/**
 * Pure, JVM-testable resolver selecting pack-native corner geometry for each
 * [AdaptiveSheetPresentation]:
 * - [AdaptiveSheetPresentation.BOTTOM_SHEET] -> [sheetTopShapeFor]
 * - [AdaptiveSheetPresentation.TRAILING_SIDE_SHEET] -> [sheetLeadingEdgeShapeFor]
 * - [AdaptiveSheetPresentation.CENTERED_MODAL] -> [dialogShape]
 */
internal fun adaptiveSheetShapeFor(
    pack: LayoutPack,
    presentation: AdaptiveSheetPresentation,
    dialogShape: Shape,
): Shape = when (presentation) {
    AdaptiveSheetPresentation.BOTTOM_SHEET -> sheetTopShapeFor(pack)
    AdaptiveSheetPresentation.TRAILING_SIDE_SHEET -> sheetLeadingEdgeShapeFor(pack)
    AdaptiveSheetPresentation.CENTERED_MODAL -> dialogShape
}

/**
 * Pure, JVM-testable responsive height cap for [AdaptiveSheetPresentation.CENTERED_MODAL],
 * matching [ThemedDialog]'s `680.dp` ceiling while staying within `85%` of shorter viewports.
 */
internal fun centeredModalMaxHeightFor(windowHeightDp: Dp): Dp = if (windowHeightDp > 0.dp) {
    (windowHeightDp * 0.85f).coerceAtMost(680.dp)
} else {
    680.dp
}

/**
 * Pure, JVM-testable resolver for the pack-native drag handle indicator across all 21 packs.
 */
internal fun sheetDragHandleStyleFor(pack: LayoutPack): SheetDragHandleStyle = when (pack.look.card) {
    CardStyle.CAP -> SheetDragHandleStyle.LCARS_DUAL_CAPSULE

    CardStyle.CHAMFER -> SheetDragHandleStyle.CHAMFERED_BAR

    CardStyle.FLAT -> SheetDragHandleStyle.SHARP_BAR

    CardStyle.CRT -> SheetDragHandleStyle.TERMINAL_RULE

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

    CardStyle.BEVEL -> if (LookResolver.isSharpBevel(pack)) {
        SheetDragHandleStyle.SHARP_BAR
    } else {
        SheetDragHandleStyle.ROUNDED_PILL
    }

    CardStyle.SOFT, CardStyle.GLOSS, CardStyle.FROSTED, CardStyle.TONAL ->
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
 * Pure, JVM-testable resolver for bottom-corner shader radius on [ThemedDockedSheetSurface].
 * Returns `0.dp` whenever [shape] has flat bottom edges (including [sheetTopShapeFor] on all
 * docked and modal bottom sheets) so `FROSTED` and `GLOSS` shaders never round off bottom corners.
 */
internal fun resolveSheetShaderBottomCornerRadius(
    pack: LayoutPack,
    shape: Shape = sheetTopShapeFor(pack),
): Dp {
    if (shape == RectangleShape) return 0.dp
    if (shape is CornerBasedShape) {
        val probeDensity = Density(1f)
        val probeSize = Size(1000f, 1000f)
        val bottomStartPx = shape.bottomStart.toPx(probeSize, probeDensity)
        val bottomEndPx = shape.bottomEnd.toPx(probeSize, probeDensity)
        if (bottomStartPx == 0f && bottomEndPx == 0f) return 0.dp
    }
    return if (pack.cornerLarge > 0.dp) pack.cornerLarge else 14.dp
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
    shape: Shape? = null,
    insetsModifier: Modifier? = null,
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
    val sheetShape = shape ?: sheetTopShapeFor(pack)
    val shaderBottomCornerRadius = resolveSheetShaderBottomCornerRadius(pack = pack, shape = sheetShape)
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

    val elevation = chromeElevationFor(
        shadowPolicy = tokens.panelStyle.shadowPolicy,
        elevatedShadow = 10.dp,
        bevelShadow = 2.dp,
        isTransparentSurface = tokens.surfaceColor == Color.Transparent,
    )

    Surface(
        modifier = baseSurfaceModifier,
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
                .themedChromeSurfaceDecoration(
                    pack = pack,
                    accentColor = accentColor,
                    colorScheme = cs,
                    glassAlpha = 0.88f,
                    bottomCornerRadius = shaderBottomCornerRadius,
                )
                .then(
                    insetsModifier
                        ?: if (applyNavigationBarsPadding) Modifier.safeBottomBarPadding() else Modifier,
                )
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
 * Shared layout-pack-native modal bottom sheet with [ThemedToolPanel] chrome replacing raw
 * Material 3 `ModalBottomSheet` across Linkpoint.
 *
 * Wraps [ModalBottomSheet] with a transparent outer container (`containerColor = Color.Transparent`,
 * `dragHandle = null`), renders a pack-matched top shape, contrast-verified border, pack-native
 * [ThemedSheetDragHandle], and [ThemedToolPanel] chrome while preserving `safeBottomBarPadding()`,
 * `imePadding()`, and non-blank TalkBack `paneTitle` semantics.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemedBottomSheet(
    onDismissRequest: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    subtitle: String? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    onClose: (() -> Unit)? = onDismissRequest,
    closeTestTag: String? = null,
    closeContentDescription: String? = null,
    headerActions: (@Composable () -> Unit)? = null,
    scrollableBody: Boolean = false,
    showDragHandle: Boolean = true,
    paneTitleText: String = title,
    playTransitionSound: Boolean = true,
    playHeaderCloseSound: Boolean = !playTransitionSound,
    canDismiss: Boolean = true,
    onDismissBlocked: (() -> Unit)? = null,
    headerFocusRequester: FocusRequester = remember { FocusRequester() },
    restoreFocusRequester: FocusRequester? = null,
    focusKey: Any? = Unit,
    archetype: AdaptiveSheetArchetype = AdaptiveSheetArchetype.DEFAULT,
    content: @Composable ColumnScope.() -> Unit,
) {
    ThemedBottomSheetImpl(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        title = title,
        subtitle = subtitle,
        accentColor = accentColor,
        onClose = onClose,
        closeTestTag = closeTestTag,
        closeContentDescription = closeContentDescription,
        headerActions = headerActions,
        scrollableBody = scrollableBody,
        showDragHandle = showDragHandle,
        paneTitleText = paneTitleText,
        playTransitionSound = playTransitionSound,
        playHeaderCloseSound = playHeaderCloseSound,
        canDismiss = canDismiss,
        onDismissBlocked = onDismissBlocked,
        delegateHeaderFocus = true,
        headerFocusRequester = headerFocusRequester,
        restoreFocusRequester = restoreFocusRequester,
        focusKey = focusKey,
        archetype = archetype,
        content = content,
    )
}

/**
 * Shared layout-pack-native modal bottom sheet for custom or inner-[ThemedToolPanel] layouts.
 *
 * Requires a non-null [paneTitleText] so TalkBack always announces the modal sheet pane on open.
 * Set [delegateHeaderFocus] to `true` when the sheet body binds [LocalPanelHeaderFocusRequester]
 * (for example via an inner [ThemedToolPanel] or [linkpointFocusableHeader]) so initial focus lands
 * directly on the visible heading instead of the unlabeled outer wrapper `Column`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemedBottomSheet(
    onDismissRequest: () -> Unit,
    paneTitleText: String,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    accentColor: Color = MaterialTheme.colorScheme.primary,
    showDragHandle: Boolean = true,
    playTransitionSound: Boolean = true,
    canDismiss: Boolean = true,
    onDismissBlocked: (() -> Unit)? = null,
    delegateHeaderFocus: Boolean = false,
    headerFocusRequester: FocusRequester = remember { FocusRequester() },
    restoreFocusRequester: FocusRequester? = null,
    focusKey: Any? = Unit,
    archetype: AdaptiveSheetArchetype = AdaptiveSheetArchetype.DEFAULT,
    content: @Composable ColumnScope.() -> Unit,
) {
    ThemedBottomSheetImpl(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        title = null,
        subtitle = null,
        accentColor = accentColor,
        onClose = null,
        closeTestTag = null,
        closeContentDescription = null,
        headerActions = null,
        scrollableBody = false,
        showDragHandle = showDragHandle,
        paneTitleText = paneTitleText,
        playTransitionSound = playTransitionSound,
        playHeaderCloseSound = !playTransitionSound,
        canDismiss = canDismiss,
        onDismissBlocked = onDismissBlocked,
        delegateHeaderFocus = delegateHeaderFocus,
        headerFocusRequester = headerFocusRequester,
        restoreFocusRequester = restoreFocusRequester,
        focusKey = focusKey,
        archetype = archetype,
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemedBottomSheetImpl(
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    sheetState: SheetState,
    title: String?,
    subtitle: String?,
    accentColor: Color,
    onClose: (() -> Unit)?,
    closeTestTag: String?,
    closeContentDescription: String?,
    headerActions: (@Composable () -> Unit)?,
    scrollableBody: Boolean,
    showDragHandle: Boolean,
    paneTitleText: String,
    playTransitionSound: Boolean,
    playHeaderCloseSound: Boolean,
    canDismiss: Boolean,
    onDismissBlocked: (() -> Unit)?,
    delegateHeaderFocus: Boolean,
    headerFocusRequester: FocusRequester,
    restoreFocusRequester: FocusRequester?,
    focusKey: Any?,
    archetype: AdaptiveSheetArchetype,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pack = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val resolvedLook = LocalLinkpointLook.current
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentCanDismiss by rememberUpdatedState(canDismiss)
    val currentOnDismissBlocked by rememberUpdatedState(onDismissBlocked)
    val transitionAudio = rememberModalTransitionAudioController(
        playTransitionSound = playTransitionSound,
        canDismiss = canDismiss,
    )
    val handleDismissRequest: () -> Unit = {
        if (currentCanDismiss) {
            transitionAudio.emitCloseOnce()
            currentOnDismiss()
        } else {
            currentOnDismissBlocked?.invoke()
        }
    }
    val handleClose: (() -> Unit)? = onClose?.let { closeAction ->
        {
            if (currentCanDismiss) {
                transitionAudio.emitCloseOnce()
                closeAction()
            } else {
                currentOnDismissBlocked?.invoke()
            }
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
    val density = LocalDensity.current
    val containerSize = LocalWindowInfo.current.containerSize
    val windowWidthDp = with(density) { containerSize.width.toDp() }
    val windowHeightDp = with(density) { containerSize.height.toDp() }
    val adaptiveSpec = resolveAdaptiveSheetSpec(windowWidthDp = windowWidthDp, archetype = archetype)
    val adaptiveSheetShape = adaptiveSheetShapeFor(
        pack = pack,
        presentation = adaptiveSpec.presentation,
        dialogShape = tokens.dialogShape,
    )

    val sheetSurfaceContent: @Composable (Modifier, Boolean, Modifier?) -> Unit =
        { surfaceModifier, displayDragHandle, surfaceInsetsModifier ->
            CompositionLocalProvider(LocalAdaptiveSheetSpec provides adaptiveSpec) {
                NonModalPanelFocusEffect(
                    panelFocusRequester = headerFocusRequester,
                    restoreFocusRequester = restoreFocusRequester,
                    focusKey = focusKey,
                )

                ThemedDockedSheetSurface(
                    modifier = surfaceModifier.onPreviewKeyEvent { keyEvent ->
                        if (
                            shouldDismissOverlayOnKeyEvent(
                                keyEvent.key,
                                keyEvent.type,
                                currentCanDismiss || currentOnDismissBlocked != null,
                            )
                        ) {
                            handleDismissRequest()
                            true
                        } else {
                            false
                        }
                    },
                    contentModifier = if (title == null && !delegateHeaderFocus) {
                        Modifier
                            .focusRequester(headerFocusRequester)
                            .linkpointFocusable()
                    } else {
                        Modifier
                    },
                    accentColor = accentColor,
                    paneTitleText = paneTitleText,
                    showDragHandle = displayDragHandle,
                    applyNavigationBarsPadding = true,
                    applyImePadding = true,
                    shape = adaptiveSheetShape,
                    insetsModifier = surfaceInsetsModifier,
                ) {
                    ProvideModalTransitionAudioScope(transitionAudio) {
                        if (title != null) {
                            ThemedToolPanel(
                                title = title,
                                subtitle = subtitle,
                                accentColor = accentColor,
                                onClose = handleClose,
                                playCloseSound = playHeaderCloseSound,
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
                                val maxMeasure = if (archetype == AdaptiveSheetArchetype.CREATIVE_STUDIO && adaptiveSpec.twoColumn) {
                                    null
                                } else {
                                    resolvedLook.measure
                                }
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
        }

    when (adaptiveSpec.presentation) {
        AdaptiveSheetPresentation.BOTTOM_SHEET -> {
            ModalBottomSheet(
                onDismissRequest = handleDismissRequest,
                sheetState = sheetState,
                shape = RectangleShape,
                containerColor = Color.Transparent,
                contentColor = tokens.contentColor,
                dragHandle = null,
                properties = ModalBottomSheetProperties(shouldDismissOnBackPress = canDismiss || onDismissBlocked != null),
                modifier = modifier,
            ) {
                SyncDialogWindowSystemBars()
                sheetSurfaceContent(Modifier.testTag("adaptive_bottom_sheet"), showDragHandle, null)
            }
        }

        AdaptiveSheetPresentation.TRAILING_SIDE_SHEET -> {
            ThemedModalDialog(
                onDismissRequest = handleDismissRequest,
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                    dismissOnBackPress = canDismiss || onDismissBlocked != null,
                    dismissOnClickOutside = canDismiss || onDismissBlocked != null,
                ),
                playTransitionSound = false,
                canDismiss = canDismiss,
                onDismissBlocked = onDismissBlocked,
            ) { _ ->
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(cs.scrim.copy(alpha = 0.55f))
                            .pointerInput(Unit) {
                                detectTapGestures {
                                    if (currentCanDismiss || currentOnDismissBlocked != null) {
                                        handleDismissRequest()
                                    }
                                }
                            }
                            .testTag("adaptive_trailing_side_sheet_scrim"),
                    )
                    Box(
                        modifier = modifier
                            .widthIn(max = adaptiveSpec.maxWidth)
                            .fillMaxWidth()
                            .fillMaxHeight()
                            .pointerInput(Unit) {
                                detectTapGestures {}
                            },
                    ) {
                        sheetSurfaceContent(
                            Modifier
                                .fillMaxSize()
                                .testTag("adaptive_trailing_side_sheet"),
                            false,
                            Modifier.safeAreaChromePadding(WindowInsetsSides.End + WindowInsetsSides.Vertical),
                        )
                    }
                }
            }
        }

        AdaptiveSheetPresentation.CENTERED_MODAL -> {
            val centeredMaxHeight = centeredModalMaxHeightFor(windowHeightDp)
            ThemedModalDialog(
                onDismissRequest = handleDismissRequest,
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                    dismissOnBackPress = canDismiss || onDismissBlocked != null,
                    dismissOnClickOutside = canDismiss || onDismissBlocked != null,
                ),
                playTransitionSound = false,
                canDismiss = canDismiss,
                onDismissBlocked = onDismissBlocked,
            ) { _ ->
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(cs.scrim.copy(alpha = 0.55f))
                            .pointerInput(Unit) {
                                detectTapGestures {
                                    if (currentCanDismiss || currentOnDismissBlocked != null) {
                                        handleDismissRequest()
                                    }
                                }
                            }
                            .testTag("adaptive_centered_modal_scrim"),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .safeAreaChromePadding()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = modifier
                                .widthIn(max = adaptiveSpec.maxWidth)
                                .fillMaxWidth()
                                .heightIn(max = centeredMaxHeight)
                                .pointerInput(Unit) {
                                    detectTapGestures {}
                                },
                        ) {
                            sheetSurfaceContent(
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("adaptive_centered_modal"),
                                false,
                                Modifier,
                            )
                        }
                    }
                }
            }
        }
    }
}
